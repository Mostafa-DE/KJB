package app.lyrify.library

import app.lyrify.NormalForm
import app.lyrify.books.inAudiobooksFolder
import app.lyrify.downloads.safeStem
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.readSidecar
import app.lyrify.normalize
import app.lyrify.tags.PayloadHash
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.FileMetadata
import okio.FileSystem
import okio.HashingSource
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.use

/** What a [TagReader] made of a song file. */
sealed interface TagsRead {
    data class Read(val song: Song) : TagsRead

    /** The file is no song that can be read. */
    data object Unreadable : TagsRead

    /** No answer within the time it had. */
    data object Hung : TagsRead
}

fun interface TagReader {
    /** Reads a song file's tags into [song], the song as its file alone gives it, in [limitMs] at most. Blocking, on several threads at once. */
    fun read(path: Path, song: Song, limitMs: Long): TagsRead
}

/**
 * A file to import. Its names are text and no [Path], as Okio cuts a name at a backslash.
 */
class Picked(
    /** The folder it comes from, by any name that tells it from the others: a song and its .lrc come from the same one. */
    val from: String,
    val name: String,
    /** The folders to keep it in; none for a file picked by itself. */
    val folders: List<String> = emptyList(),
    /**
     * What tells it from every other song of the app it comes from, kept with its file here: such an app may write other
     * bytes each time it gives the same song. It counts while the file has the size it came in with. Null for a file
     * picked as it is, which is known by its audio.
     */
    val origin: String? = null,
    /** Writes the file to a path where nothing is yet, or throws an [IOException]. */
    val copyTo: suspend (Path) -> Unit,
) {
    internal val type: String get() = name.substringAfterLast('.', "").lowercase()
}

/** The phone has no room for a file ([Picked.copyTo]). */
class NoRoomException : IOException("no room")

/**
 * The songs an import added, those that were there already, and the names of the files it left out: those KJB can't play
 * here (S-7) and those that couldn't be copied. [noRoom] counts the songs, and .lrc files picked by themselves,
 * it did not get to once the phone was full, null when nobody knows how many (a folder iOS had no room to bring here, or one
 * picked after the phone was full), and [lyrics] the .lrc files that came without a new song.
 */
data class Imported(val songs: List<SongRef>, val alreadyThere: List<SongRef>, val notPlayable: List<String>, val failed: List<String>, val noRoom: Int? = 0, val lyrics: Int = 0)

/** What a delete did: the songs gone from the phone for good, and how many it couldn't delete. */
data class Deleted(val songs: List<SongRef>, val left: Int)

/**
 * The songs in [root] and every folder inside it: on the iPhone, KJB's Documents folder (design 6.4). A song's [Song.folder]
 * is relative to [root], as MediaStore's RELATIVE_PATH is to its volume, and its [SongRef.path] is [DOCUMENTS] and its path
 * relative to [root], because iOS moves the app's container on reinstall and on updates, with its names in NFC, as a copy or
 * a restore may write them in another form; [fileOf] finds the file again, as an iPhone's files answer to every form.
 * [stamp] moves when a file is added, removed or rewritten. Dot files and folders are skipped, and so is an Application
 * Support folder at the top; the walk never enters them. A file with nothing in it is no song: it may still be on its way
 * here. A song's tags are read once, and again when its path, size or date changes (the date to the millisecond, as Okio
 * gives it). Tags that can't be read are tried [TRIES] times while KJB runs, the second at the next look, and [stamp] is null
 * until then. A song has [SONG_MS], or [SHORT_MS] once [MANY_HUNG] have hung in the same scan, so many files that hang don't
 * hold the library back for minutes; one that only had the short time isn't given up, as it may be slow and no more.
 */
class FolderSource(
    private val files: FileSystem,
    private val root: Path,
    private val tags: TagReader,
    override val changes: Flow<Unit>,
    /** Where [tags] reads, [TAGS_AT_ONCE] songs at a time, and where an import copies. */
    private val reads: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(TAGS_AT_ONCE),
    /**
     * Moves an import's copy to its name in one step, false when something has that name. This one looks first and moves then,
     * so it's for a folder no one else writes to: the iPhone has its own (moveWithoutReplacing).
     */
    private val move: (part: Path, to: Path) -> Boolean = { part, to -> !files.exists(to) && files.atomicMove(part, to).let { true } },
    /** What [keepOrigin] kept with a file; null without it. */
    private val originOf: (Path) -> String? = { null },
    /** Keeps with a file, through moves and new names, what it is given: its [Picked.origin] and its size. What it can't keep is no failure. */
    private val keepOrigin: (Path, String) -> Unit = { _, _ -> },
    /** What a delete that left a song did, without its name. */
    private val log: (String) -> Unit = {},
) : LibrarySource {
    /** What [tags] made of each song in this run, by the song its file alone gives. */
    @Volatile private var tagged: Map<Song, Tagged> = emptyMap()

    /** The files that hung in this scan. */
    private val hung = atomic(0)

    private val importing = Mutex()

    override fun read(): SongsRead = try {
        val before = tagged
        hung.value = 0
        tagged = runBlocking {
            scan().mapNotNull { (path, file) ->
                val mimeType = PLAYABLE[path.type] ?: return@mapNotNull null
                val relative = path.relativeTo(root).segments.map { normalize(it, NormalForm.NFC) }
                val folder = relative.dropLast(1).joinToString("") { "$it/" }
                val song = Song(
                    ref = SongRef(DOCUMENTS + relative.joinToString("/")),
                    title = relative.last().substringBeforeLast('.'),
                    artist = null,
                    album = null,
                    albumArtist = null,
                    durationMs = 0,
                    track = null,
                    disc = null,
                    year = null,
                    genre = null,
                    folder = folder,
                    addedAt = file.createdAtMillis,
                    modifiedAt = file.lastModifiedAtMillis,
                    sizeBytes = file.size ?: 0,
                    mimeType = mimeType,
                    isAudiobook = path.type == "m4b" || inAudiobooksFolder(folder),
                )
                val last = before[song]
                song to async(reads) { if (last != null && (last.song != null || last.tries == TRIES)) last else readTags(path, song, last?.tries ?: 0) }
            }.associate { (song, read) -> song to read.await() }
        }
        SongsRead.Songs(tagged.map { (file, read) -> (read.song ?: file).let { if (it.title.isBlank()) it.copy(title = file.title) else it } })
    } catch (e: IOException) {
        SongsRead.Unavailable("unreadable: ${e::class.simpleName}")
    }

    override fun stamp(): String? = try {
        scan().joinToString("\n") { (path, file) -> "$path\t${file.size}\t${file.lastModifiedAtMillis}" }.encodeUtf8().sha256().hex()
            .takeIf { tagged.values.none { it.song == null && it.tries < TRIES } }
    } catch (e: IOException) {
        null
    }

    /** The files listed with S-7 instead of being dropped, relative to [root]: KJB can't play them here (A-12). Blocking. */
    fun notPlayable(): List<String> = try {
        scan().map { it.first }.filter { it.type in NOT_PLAYABLE }.map { it.relativeTo(root).toString() }
    } catch (e: IOException) {
        emptyList()
    }

    /**
     * The file [ref] names in today's [root], by its real path; null for a ref this source did not make (an Android path in
     * a backup), one that leads out of [root] or to a file the walk skips (refs come from backups and Huddle too, and delete
     * uses this), a folder, or a file that isn't there.
     */
    fun fileOf(ref: SongRef): Path? {
        val path = ref.path.takeIf { it.startsWith(DOCUMENTS) }?.removePrefix(DOCUMENTS) ?: return null
        return try {
            val home = files.canonicalize(root)
            files.canonicalize(root / path).takeIf {
                it.toString().startsWith("$home${Path.DIRECTORY_SEPARATOR}") && !skipped(it.relativeTo(home)) && files.metadata(it).isRegularFile
            }
        } catch (e: IOException) {
            null
        }
    }

    /**
     * Deletes the files of [songs] for good; one whose file is gone already counts as deleted. Null, with none deleted, when
     * one of them isn't the file that was listed any more: it has another size or date, or [fileOf] refuses it. One that
     * can't be deleted stays and the others go. The `.lrc` beside a song goes with it only as KJB wrote it for that song
     * ([lyricsMark]). Blocking.
     */
    fun delete(songs: List<Song>): Deleted? {
        val listed = try {
            songs.distinctBy { it.path }.map { song ->
                val file = fileOf(song.ref)
                val same = file?.let(files::metadata)?.let { it.size == song.sizeBytes && it.lastModifiedAtMillis == song.modifiedAt } ?: isGone(song.ref)
                if (!same) {
                    log("delete: none, as a song changed")
                    return null
                }
                song.ref to file
            }
        } catch (e: IOException) {
            log("delete: none, as a song can't be read (${e::class.simpleName})")
            return null
        }
        val (gone, left) = listed.partition { (ref, file) ->
            try {
                file?.let { files.delete(it, mustExist = false) }
                deleteLyrics(ref, file)
                true
            } catch (e: IOException) {
                log("delete: a song stays (${e::class.simpleName})")
                false
            }
        }
        return Deleted(gone.map { it.first }, left.size)
    }

    /** Whether nothing in [root] has [ref]'s name any more, nor the name iCloud gives a file it took off the phone. */
    private fun isGone(ref: SongRef): Boolean {
        val file = root / (ref.path.takeIf { it.startsWith(DOCUMENTS) }?.removePrefix(DOCUMENTS) ?: return false)
        return files.metadataOrNull(file) == null && !files.exists(checkNotNull(file.parent) / ".${file.name}.icloud")
    }

    /** Beside [file], or where [ref]'s was when it's gone already. */
    private fun deleteLyrics(ref: SongRef, file: Path?) {
        try {
            val song = file ?: (files.canonicalize(root) / ref.path.removePrefix(DOCUMENTS))
            val lrc = LrcFormat.sidecarPath(song.toString())?.toPath() ?: return
            if (originOf(lrc)?.let { it == lyricsMark(song, files.read(lrc) { readByteArray() }) } == true) files.delete(lrc)
        } catch (_: IOException) {
            // safe: it stays, as one KJB didn't write
        }
    }

    /**
     * The `.lrc` beside [ref]'s song, in small or capital letters, read as UTF-8 as on Android; null without one KJB reads ([fileOf],
     * [readSidecar]), and while it cannot be read (the phone is locked), so never keep a null as "no lyrics". Blocking.
     */
    fun readLrc(ref: SongRef): String? = try {
        LrcFormat.sidecarPath(ref.path)?.removeSuffix(LYRICS)?.let { name ->
            spellings(LYRICS).firstNotNullOfOrNull { type -> (name + type).takeIf { fileOf(SongRef(it)) != null }?.let { readSidecar(files, root / it.removePrefix(DOCUMENTS)) } }
        }?.decodeToString()
    } catch (_: IOException) {
        null
    }

    /**
     * Copies [picked] into [root], songs and their .lrc files, in the folders they were in, with names both phones can have
     * (I4-D5). Never over a file: a song whose name another song has becomes "Name (2).mp3", and its .lrc goes with it. A
     * song that is there already under its name ([content]) stays as it is and only gets a .lrc it lacks; one whose
     * [Picked.origin] a file here has is there already under any name, and isn't copied at all, unless that file's size has
     * changed since: another app may have cut the song in its place. A .lrc picked by itself keeps its name, so it finds its
     * song. After the first song there is no room for, only songs here by their [Picked.origin] are still told of. Songs are put
     * in one import at a time, but none waits for another's copy or for the songs it reads. [onSong] hears before each song, and at
     * the end, how many are done, of how many, and what came of them: all there is to tell once it's cancelled.
     */
    suspend fun importFiles(picked: List<Picked>, onSong: (done: Int, of: Int, soFar: Imported) -> Unit = { _, _, _ -> }): Imported = withContext(reads) {
        val (wanted, others) = picked.partition { it.type in PLAYABLE || it.type == LYRICS }
        val songs = mutableListOf<SongRef>()
        val there = mutableListOf<SongRef>()
        val failed = mutableListOf<String>()
        // Picked by itself, any file is told of; a folder may hold covers and notes, which nobody asked for.
        val notPlayable = others.filter { it.folders.isEmpty() || it.type in NOT_PLAYABLE }.map { it.name }
        var noRoom = 0
        var lyrics = 0
        fun soFar() = Imported(songs.toList(), there.toList(), notPlayable, failed.toList(), noRoom, lyrics)
        // A song and its .lrc by their name; 01.mp3 and 01.MP3 are two songs, each with a .lrc of its own if there are two.
        val groups = wanted.groupBy { file -> Triple(file.from, file.folders.map { normalize(it, NormalForm.NFC) }, normalize(file.name.substringBeforeLast('.'), NormalForm.NFC)) }.flatMap { (song, files) ->
            val types = files.groupBy { it.type }.values
            List(types.maxOf { it.size }) { at -> song to types.mapNotNull { it.getOrNull(at) } }
        }
        fun ref(at: Path) = SongRef(DOCUMENTS + at.relativeTo(root).segments.joinToString("/") { normalize(it, NormalForm.NFC) })
        val context = currentCoroutineContext()
        val origins = if (wanted.all { it.origin == null }) {
            emptyMap()
        } else {
            try {
                scan(beforeFolder = context::ensureActive).mapNotNull { (path, file) ->
                    context.ensureActive()
                    originOf(path)?.takeIf { it.endsWith(" ${file.size}") }?.let { it.substringBeforeLast(' ') to path }
                }.toMap()
            } catch (_: IOException) {
                emptyMap() // safe: each song is looked for by its audio then
            }
        }
        groups.forEachIndexed { done, (song, group) ->
            val kept = group.firstNotNullOfOrNull { it.origin }?.let(origins::get)?.takeIf(files::exists)
            if (kept == null && noRoom > 0) {
                noRoom++
                return@forEachIndexed
            }
            onSong(done, groups.size, soFar())
            if (kept != null) {
                currentCoroutineContext().ensureActive()
                there += ref(kept)
                return@forEachIndexed
            }
            val folder = song.second.fold(root) { at, name -> safeStem(name, "Music").let { at / if (at == root && it.equals(APP_DATA, ignoreCase = true)) "$it (2)" else it } }
            val base = safeStem(song.third, "Song")
            // Whole before it's in [root], so a copy cut short is never listed.
            val parts = group.associateWith { FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-import-${Random.nextLong().toULong()}.${it.type}" }
            val left = group.sortedBy { it.type == LYRICS }.toMutableList()
            val contents = mutableMapOf<Path, String>()
            try {
                for (file in left.toList()) {
                    currentCoroutineContext().ensureActive()
                    try {
                        file.copyTo(parts.getValue(file))
                        // With nothing in it, it's no song.
                        val size = files.metadata(parts.getValue(file)).size
                        if (file.type != LYRICS && size == 0L) throw IOException("${file.name} is empty")
                        // Before it's in [root], as KJB may be ended right after. One that can't be kept leaves the file without it.
                        file.origin?.let { keepOrigin(parts.getValue(file), "$it $size") }
                    } catch (e: IOException) {
                        if (e is NoRoomException) throw e
                        failed += file.name
                        left -= file
                        // Its lyrics don't come in without it, unless another song of their name does.
                        if (file.type != LYRICS && left.all { it.type == LYRICS }) throw e
                    }
                }
                val (words, music) = left.partition { it.type == LYRICS }
                fun at(name: String, file: Picked): Path = folder / "$name.${file.type}"
                /** What has [name] and [file]'s type here. */
                fun here(name: String, file: Picked): List<Path> = spellings(file.type).map { folder / "$name.$it" }.filter(files::exists)
                val context = currentCoroutineContext()
                fun read(path: Path): String = contents.getOrPut(path) { content(path) { context.ensureActive() } }
                fun same(at: Path, file: Picked): Boolean = read(at) == read(parts.getValue(file))
                /** Where [file] is already under [name]. */
                fun held(name: String, file: Picked): Path? = here(name, file).firstOrNull { same(it, file) }
                val names = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }
                fun free(): String = names.first { name -> music.all { held(name, it) != null } || left.all { file -> here(name, file).all { same(it, file) } } }
                // Reads the songs here before its turn comes, so no other import waits for that; in its turn only what came
                // since, and a .lrc, which is small.
                free()
                importing.withLock {
                    val free = free()
                    var own = free
                    val before = songs.size
                    for (file in music) {
                        // Another app may have taken the name by now.
                        val placed = names.dropWhile { it != free }.first { name ->
                            val held = held(name, file)
                            when {
                                held != null -> there += ref(held)
                                put(parts.getValue(file), at(name, file)) -> songs += ref(at(name, file))
                                else -> return@first false
                            }
                            true
                        }
                        if (file == music.first()) own = placed
                        left -= file
                    }
                    for (file in words) {
                        when {
                            held(own, file) != null -> Unit
                            here(own, file).isEmpty() && put(parts.getValue(file), at(own, file)) -> if (songs.size == before) lyrics++
                            // Its song has other lyrics here, which stay.
                            else -> failed += file.name
                        }
                        left -= file
                    }
                }
            } catch (_: NoRoomException) {
                noRoom++
            } catch (e: IOException) {
                failed += left.map { it.name }
            } finally {
                parts.values.forEach { part ->
                    try {
                        files.delete(part)
                    } catch (_: IOException) {
                        // safe: it's in the temporary folder, which iOS clears itself
                    }
                }
            }
        }
        soFar().also { onSong(groups.size, groups.size, it) }
    }

    /**
     * What tells the file at [path] from others: a song's audio, so new tags or another export of it make no difference, else
     * every byte. An m4b is an m4a by another name. [active] runs before each read, so a cancelled import can stop it there.
     */
    private fun content(path: Path, active: () -> Unit): String =
        PayloadHash.of(if (path.type == "m4b") "song.m4a" else path.name, { PayloadHash.handle(path, files) }, active = active)?.let { "${it.format} ${it.sha256}" }
            ?: PayloadHash.sound(path.name, { PayloadHash.handle(path, files) }, active)
            ?: HashingSource.sha256(files.source(path)).use { source ->
                val bytes = Buffer()
                do {
                    active()
                    bytes.clear()
                } while (source.read(bytes, READ_BYTES) != -1L)
                source.hash.hex()
            }

    /** [type] in every mix of small and capital letters, as Finder may have put a file in; all small first. */
    private fun spellings(type: String): List<String> = type.fold(listOf("")) { made, char -> made.flatMap { listOf(it + char, it + char.uppercaseChar()) } }.distinct()

    /** Moves [part] to [to]; false when something has that name. */
    private fun put(part: Path, to: Path): Boolean {
        files.createDirectories(checkNotNull(to.parent))
        return move(part, to)
    }

    /** Whether the walk leaves out what is at [relative] to [root]: a dot file or folder, or an Application Support folder at the top. */
    private fun skipped(relative: Path): Boolean = relative.segments.any { it.startsWith('.') } || relative.segments.first().equals(APP_DATA, ignoreCase = true)

    /** Every song file and not-playable file under [root] with its metadata, by path. Throws when a folder it enters can't be listed. */
    private fun scan(beforeFolder: () -> Unit = {}): List<Pair<Path, FileMetadata>> {
        fun walk(folder: Path): List<Pair<Path, FileMetadata>> {
            beforeFolder()
            return files.list(folder)
                .filterNot { skipped(it.relativeTo(root)) }
                .flatMap { path ->
                    val file = files.metadataOrNull(path)
                    when {
                        file == null -> emptyList()
                        file.isDirectory -> walk(path)
                        file.isRegularFile && file.size != 0L && (path.type in PLAYABLE || path.type in NOT_PLAYABLE) -> listOf(path to file)
                        else -> emptyList()
                    }
                }
        }
        return walk(root).sortedBy { it.first }
    }

    private fun readTags(path: Path, song: Song, tries: Int): Tagged {
        val limitMs = if (hung.value < MANY_HUNG) SONG_MS else SHORT_MS
        return when (val read = tags.read(path, song, limitMs)) {
            is TagsRead.Read -> Tagged(read.song, tries + 1)
            TagsRead.Unreadable -> Tagged(null, tries + 1)
            TagsRead.Hung -> {
                hung.incrementAndGet()
                Tagged(null, if (limitMs == SONG_MS) tries + 1 else tries)
            }
        }
    }

    /** A song with its tags, null when they couldn't be read, after [tries]. */
    private class Tagged(val song: Song?, val tries: Int)

    private val Path.type: String get() = name.substringAfterLast('.', "").lowercase()

    companion object {
        /** The time a song has to give its tags: on CI's simulator the first of a run took 302 ms, the others 1 to 13 ms. */
        internal const val SONG_MS: Long = 2_000

        /**
         * Whether [path], a song a friend's phone sent, is in [DOCUMENTS] with an ending that is not [PLAYABLE], or none, so
         * [read] never lists it. Any other file there (a picture, an .lrc) says true too.
         */
        fun notPlayable(path: String): Boolean = path.startsWith(DOCUMENTS) && !plays(path.substringAfterLast('.', ""))

        /** Whether [read] lists a file with this [ending], without its dot. */
        fun plays(ending: String): Boolean = mimeTypeOf(ending) != null

        /** The MIME type of a song file with this [ending], without its dot; null for one [read] doesn't list. */
        fun mimeTypeOf(ending: String): String? = PLAYABLE[ending.lowercase()]

        /** What [keepOrigin] keeps with the `.lrc` KJB writes beside [song]: it fits as long as the bytes and the song's name do. */
        internal fun lyricsMark(song: Path, lrc: ByteArray): String = Buffer().writeUtf8(song.name).write(lrc).sha256().hex()

        /** What AVAudioFile plays (A-12), by extension, with its MIME type as dupes/DuplicateGrouping.kt lists it. */
        private val PLAYABLE: Map<String, String> = mapOf(
            "mp3" to "audio/mpeg",
            "m4a" to "audio/mp4",
            "m4b" to "audio/mp4",
            "aac" to "audio/aac",
            "flac" to "audio/flac",
            "wav" to "audio/wav",
            "aif" to "audio/aiff",
            "aiff" to "audio/aiff",
        )

        /** The other song endings, which S-7 lists: those of backup/ImportFormats.kt's AUDIO that are not [PLAYABLE], without mp4 and 3gp, as often videos. */
        private val NOT_PLAYABLE: Set<String> = setOf("ogg", "oga", "opus", "wma", "ape", "mka", "wv", "mpc", "dsf", "alac", "amr", "mid", "midi")

        private const val LYRICS: String = "lrc"

        private const val TAGS_AT_ONCE: Int = 4

        private const val READ_BYTES: Long = 64 * 1024

        private const val TRIES: Int = 2
        private const val SHORT_MS: Long = 250
        private const val MANY_HUNG: Int = 8

        /** The files KJB reads here, by their type in lower case. */
        val READ: Set<String> = PLAYABLE.keys + NOT_PLAYABLE + LYRICS

        const val APP_DATA: String = "Application Support"

        /** Can't be an Android path, which always starts with "/". */
        internal const val DOCUMENTS: String = "kjb-docs:/"
    }
}

package app.lyrify.library

import app.lyrify.NormalForm
import app.lyrify.books.inAudiobooksFolder
import app.lyrify.lyrics.LrcFormat
import app.lyrify.lyrics.readSidecar
import app.lyrify.normalize
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.encodeUtf8
import okio.FileMetadata
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.concurrent.Volatile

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
 * The songs in [root] and every folder inside it: on the iPhone, KJB's Documents folder (design 6.4). A song's [Song.folder]
 * is relative to [root], as MediaStore's RELATIVE_PATH is to its volume, and its [SongRef.path] is [DOCUMENTS] and its path
 * relative to [root], because iOS moves the app's container on reinstall and on updates, with its names in NFC, as a copy or
 * a restore may write them in another form; [fileOf] finds the file again, as an iPhone's files answer to every form.
 * [stamp] moves when a file is added, removed or rewritten. Dot files and folders are skipped, and so is an Application
 * Support folder at the top; the walk never enters them. A song's tags are read once, and again when its path, size or date
 * changes (the date to the millisecond, as Okio gives it). Tags that can't be read are tried [TRIES] times while KJB runs,
 * the second at the next look, and [stamp] is null until then. A song has
 * [SONG_MS], or [SHORT_MS] once [MANY_HUNG] have hung in the same scan, so many files that hang don't hold the library back
 * for minutes; one that only had the short time isn't given up, as it may be slow and no more.
 */
class FolderSource(
    private val files: FileSystem,
    private val root: Path,
    private val tags: TagReader,
    override val changes: Flow<Unit>,
    /** Where [tags] reads, [TAGS_AT_ONCE] songs at a time. */
    private val reads: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(TAGS_AT_ONCE),
) : LibrarySource {
    /** What [tags] made of each song in this run, by the song its file alone gives. */
    @Volatile private var tagged: Map<Song, Tagged> = emptyMap()

    /** The files that hung in this scan. */
    private val hung = atomic(0)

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
     * a backup), one that leads out of [root] (refs come from backups and Huddle too, and delete uses this), a folder, or a
     * file that isn't there.
     */
    fun fileOf(ref: SongRef): Path? {
        val path = ref.path.takeIf { it.startsWith(DOCUMENTS) }?.removePrefix(DOCUMENTS) ?: return null
        return try {
            files.canonicalize(root / path).takeIf {
                it.toString().startsWith("${files.canonicalize(root)}${Path.DIRECTORY_SEPARATOR}") && files.metadata(it).isRegularFile
            }
        } catch (e: IOException) {
            null
        }
    }

    /**
     * The `.lrc` beside [ref]'s song, read as UTF-8 as on Android; null without one KJB reads ([fileOf], [readSidecar]), and
     * while it cannot be read (the phone is locked), so never keep a null as "no lyrics". Blocking.
     */
    fun readLrc(ref: SongRef): String? = try {
        LrcFormat.sidecarPath(ref.path)?.takeIf { fileOf(SongRef(it)) != null }
            ?.let { readSidecar(files, root / it.removePrefix(DOCUMENTS)) }?.decodeToString()
    } catch (_: IOException) {
        null
    }

    /** Every song file and not-playable file under [root] with its metadata, by path. Throws when a folder it enters can't be listed. */
    private fun scan(): List<Pair<Path, FileMetadata>> {
        fun walk(folder: Path): List<Pair<Path, FileMetadata>> = files.list(folder)
            .filterNot { it.name.startsWith('.') || (folder == root && it.name.equals(APP_DATA, ignoreCase = true)) }
            .flatMap { path ->
                val file = files.metadataOrNull(path)
                when {
                    file == null -> emptyList()
                    file.isDirectory -> walk(path)
                    file.isRegularFile && (path.type in PLAYABLE || path.type in NOT_PLAYABLE) -> listOf(path to file)
                    else -> emptyList()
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
        fun plays(ending: String): Boolean = ending.lowercase() in PLAYABLE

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

        private const val TAGS_AT_ONCE: Int = 4

        private const val TRIES: Int = 2
        private const val SHORT_MS: Long = 250
        private const val MANY_HUNG: Int = 8

        private const val APP_DATA: String = "Application Support"

        /** Can't be an Android path, which always starts with "/". */
        internal const val DOCUMENTS: String = "kjb-docs:/"
    }
}

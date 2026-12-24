package app.lyrify.library

import app.lyrify.books.inAudiobooksFolder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import okio.ByteString.Companion.encodeUtf8
import okio.FileMetadata
import okio.FileSystem
import okio.IOException
import okio.Path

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
 * relative to [root], because iOS moves the app's container on reinstall and on updates; [fileOf] finds the file again.
 * [stamp] moves when a file is added, removed or rewritten. Dot files and folders are skipped, and so is an Application
 * Support folder at the top; the walk never enters them.
 */
class FolderSource(
    private val files: FileSystem,
    private val root: Path,
    private val tags: TagReader,
    override val changes: Flow<Unit>,
    /** Where [tags] reads, [TAGS_AT_ONCE] songs at a time. */
    private val reads: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(TAGS_AT_ONCE),
) : LibrarySource {
    override fun read(): SongsRead = try {
        SongsRead.Songs(
            scan().mapNotNull { (path, file) ->
                val mimeType = PLAYABLE[path.type] ?: return@mapNotNull null
                val relative = path.relativeTo(root).segments
                val folder = relative.dropLast(1).joinToString("") { "$it/" }
                val song = Song(
                    ref = SongRef(DOCUMENTS + relative.joinToString("/")),
                    title = path.name.substringBeforeLast('.'),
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
                ((tags.read(path, song, SONG_MS) as? TagsRead.Read)?.song ?: song).let { if (it.title.isBlank()) it.copy(title = song.title) else it }
            },
        )
    } catch (e: IOException) {
        SongsRead.Unavailable("unreadable: ${e::class.simpleName}")
    }

    override fun stamp(): String? = try {
        scan().joinToString("\n") { (path, file) -> "$path\t${file.size}\t${file.lastModifiedAtMillis}" }.encodeUtf8().sha256().hex()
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

    private val Path.type: String get() = name.substringAfterLast('.', "").lowercase()

    internal companion object {
        /** The time a song has to give its tags: on CI's simulator the first of a run took 302 ms, the others 1 to 13 ms. */
        const val SONG_MS: Long = 2_000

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

        private val NOT_PLAYABLE: Set<String> = setOf("ogg", "opus")

        private const val TAGS_AT_ONCE: Int = 4

        private const val APP_DATA: String = "Application Support"

        /** Can't be an Android path, which always starts with "/". */
        private const val DOCUMENTS: String = "kjb-docs:/"
    }
}

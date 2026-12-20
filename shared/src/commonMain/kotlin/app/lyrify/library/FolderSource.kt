package app.lyrify.library

import app.lyrify.books.inAudiobooksFolder
import kotlinx.coroutines.flow.Flow
import okio.ByteString.Companion.encodeUtf8
import okio.FileMetadata
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath

/** Reads a song file's tags into [song], the song as its file alone gives it; returns [song] as it is when it can't. Blocking. */
fun interface TagReader {
    fun read(path: Path, song: Song): Song
}

/**
 * The songs in [root] and every folder inside it: on the iPhone, KJB's Documents folder (design 6.4). A song's [Song.folder]
 * is relative to [root], as MediaStore's RELATIVE_PATH is to its volume; [stamp] moves when a file is added, removed or
 * rewritten. Dot files and folders are skipped, and so is an Application Support folder at the top.
 */
class FolderSource(
    private val files: FileSystem,
    private val root: Path,
    private val tags: TagReader,
    override val changes: Flow<Unit>,
) : LibrarySource {
    override fun read(): SongsRead = try {
        SongsRead.Songs(
            scan().mapNotNull { (path, file) ->
                val mimeType = PLAYABLE[path.type] ?: return@mapNotNull null
                val folder = path.relativeTo(root).segments.dropLast(1).joinToString("") { "$it/" }
                val song = Song(
                    ref = SongRef(path.toString()),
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
                tags.read(path, song).let { if (it.title.isBlank()) it.copy(title = song.title) else it }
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

    /** The files listed with S-7 instead of being dropped: KJB can't play them here (A-12). Blocking. */
    fun notPlayable(): List<String> = try {
        scan().map { it.first }.filter { it.type in NOT_PLAYABLE }.map { it.toString() }
    } catch (e: IOException) {
        emptyList()
    }

    fun fileOf(ref: SongRef): Path? = ref.path.toPath()

    /** Every song file and not-playable file under [root] with its metadata, by path. Throws when [root] can't be listed. */
    private fun scan(): List<Pair<Path, FileMetadata>> =
        files.listRecursively(root)
            .filter { it.type in PLAYABLE || it.type in NOT_PLAYABLE }
            .filterNot { path -> path.relativeTo(root).segments.let { it.any { name -> name.startsWith('.') } || it.first() == APP_DATA } }
            .mapNotNull { path -> files.metadataOrNull(path)?.takeIf { it.isRegularFile }?.let { path to it } }
            .sortedBy { it.first }
            .toList()

    private val Path.type: String get() = name.substringAfterLast('.', "").lowercase()

    private companion object {
        /** What AVAudioFile plays (A-12), by extension, with its MIME type as dupes/DuplicateGrouping.kt lists it. */
        val PLAYABLE: Map<String, String> = mapOf(
            "mp3" to "audio/mpeg",
            "m4a" to "audio/mp4",
            "m4b" to "audio/mp4",
            "aac" to "audio/aac",
            "flac" to "audio/flac",
            "wav" to "audio/wav",
            "aif" to "audio/aiff",
            "aiff" to "audio/aiff",
        )

        val NOT_PLAYABLE: Set<String> = setOf("ogg", "opus")

        const val APP_DATA: String = "Application Support"
    }
}

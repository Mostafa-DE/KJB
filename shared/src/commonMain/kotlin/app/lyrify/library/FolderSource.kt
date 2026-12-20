package app.lyrify.library

import kotlinx.coroutines.flow.Flow
import okio.FileSystem
import okio.Path

/** Reads a song file's tags into [song], the song as its file alone gives it; returns [song] as it is when it can't. Blocking. */
fun interface TagReader {
    fun read(path: Path, song: Song): Song
}

/** The songs in [root] and every folder inside it: on the iPhone, KJB's Documents folder (design 6.4). */
class FolderSource(
    private val files: FileSystem,
    private val root: Path,
    private val tags: TagReader,
    override val changes: Flow<Unit>,
) : LibrarySource {
    override fun read(): SongsRead = SongsRead.Songs(emptyList())

    override fun stamp(): String? = null

    fun notPlayable(): List<String> = emptyList()
}

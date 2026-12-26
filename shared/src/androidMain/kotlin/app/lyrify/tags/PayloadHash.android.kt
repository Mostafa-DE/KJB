package app.lyrify.tags

import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.file.Path

// The java.nio forms :app's callers and tests use (A6b). Each opens a FileChannel at the path as it is: an okio.Path
// would read a `\` in a file name as a separator (A6b council r1).

/** [name] tells the format, where the file at [path] bears another for now. */
fun PayloadHash.of(path: Path, strict: Boolean = false, name: String = path.fileName?.toString().orEmpty(), active: () -> Unit = {}): Payload? =
    of(name, { channel(path.toFile()) }, strict, active)

fun PayloadHash.slice(path: Path, bytes: Long): PayloadSlice? = slice(path.fileName?.toString().orEmpty(), { channel(path.toFile()) }, bytes)

fun PayloadHash.fileSha256(path: Path): String = fileHash(path).second

fun PayloadHash.fileHash(path: Path): Pair<Long, String> = fileHash(channel(path.toFile()))

/** [file] opened for [PayloadHash] and [app.lyrify.lyrics.EmbeddedLyrics]. */
internal fun channel(file: File): PayloadFile {
    val input = FileInputStream(file)
    val channel = input.channel
    return object : PayloadFile {
        override fun size(): Long = channel.size()

        override fun read(at: Long, into: ByteArray, offset: Int, length: Int): Int = channel.read(ByteBuffer.wrap(into, offset, length), at)

        override fun close() = input.close()
    }
}

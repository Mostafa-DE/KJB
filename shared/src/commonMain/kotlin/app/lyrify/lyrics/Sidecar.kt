package app.lyrify.lyrics

import okio.FileSystem
import okio.Path
import okio.Source
import okio.buffer
import okio.use

/**
 * The bytes of the `.lrc` at [path] when it is a regular file of at most 1 MiB as it is looked at; null for anything else
 * (missing, a link, a folder, larger). Blocking; throws an IOException when it cannot be read. A link put there after the
 * look is followed, as KJB's folder on the iPhone is its own; Android's java.nio form (Sidecar.android.kt) refuses that too.
 */
fun readSidecar(files: FileSystem, path: Path): ByteArray? {
    val file = files.metadataOrNull(path) ?: return null
    if (!file.isRegularFile) return null
    return sidecarBytes(file.size ?: return null) { files.source(path) }
}

/** What [open] gives of a lyrics file just seen with [size] bytes: null when it is too large, or holds more by now (it is being written). Only what was read up to the first end: a file may grow past it. */
internal fun sidecarBytes(size: Long, open: () -> Source): ByteArray? {
    if (size > MAX_LRC_BYTES) return null
    return open().buffer().use { if (it.request(size + 1)) null else it.buffer.readByteArray() }
}

private const val MAX_LRC_BYTES: Long = 1024 * 1024

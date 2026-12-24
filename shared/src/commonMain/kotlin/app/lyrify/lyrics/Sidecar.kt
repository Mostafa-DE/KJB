package app.lyrify.lyrics

import okio.FileSystem
import okio.Path
import okio.Source
import okio.buffer
import okio.use

/**
 * The bytes of the `.lrc` at [path] when it is a regular file (never a link) of at most 1 MiB; null for anything else
 * (missing, a link, a folder, larger). Blocking; throws an IOException when it cannot be read. Android reads by its
 * java.nio form (Sidecar.android.kt), which also refuses a link put there after the look; this one does not, as KJB's folder on the
 * iPhone is its own.
 */
fun readSidecar(files: FileSystem, path: Path): ByteArray? {
    val file = files.metadataOrNull(path) ?: return null
    if (!file.isRegularFile) return null
    return sidecarBytes(file.size ?: return null) { files.source(path) }
}

/** What [open] gives of a lyrics file just seen with [size] bytes: null when it is too large, or holds more by now (it is being written). */
internal fun sidecarBytes(size: Long, open: () -> Source): ByteArray? {
    if (size > MAX_LRC_BYTES) return null
    return open().buffer().use { if (it.request(size + 1)) null else it.readByteArray() }
}

private const val MAX_LRC_BYTES: Long = 1024 * 1024

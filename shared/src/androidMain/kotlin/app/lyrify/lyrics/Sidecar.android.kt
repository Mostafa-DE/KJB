package app.lyrify.lyrics

import okio.source
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * [readSidecar] at a java.nio path: an okio.Path would read a `\` in a file name as a separator (PayloadHash.android.kt),
 * and only java.nio opens the file without following a link put there since it was looked at.
 */
fun readSidecar(path: Path): ByteArray? {
    val attributes = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        return null
    }
    if (!attributes.isRegularFile) return null
    return sidecarBytes(attributes.size()) { Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).source() }
}

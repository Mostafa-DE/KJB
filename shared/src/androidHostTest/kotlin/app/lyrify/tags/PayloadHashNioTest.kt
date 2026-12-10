package app.lyrify.tags

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * PayloadHashTest's backslash test, left on the JVM when the rest moved to commonTest (A6b council r2, P3-1): it pins the
 * Android java.nio forms that open a FileChannel (PayloadHash.android.kt), which an Okio path would not reach.
 */
class PayloadHashNioTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `a song whose file name holds a backslash is read at its own path (A6b council r1, Opus P2-1)`() {
        val bytes = TagFixtures.edges().getValue("id3.mp3")
        val path = File(folder.root, "AC\\DC - Thunder.mp3").apply { writeBytes(bytes) }.toPath()
        val payload = Payload(AudioFormat.MP3, "f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12")
        assertEquals(payload, PayloadHash.of(path))
        // The tag writer's read (WriteJournal's fileState): strict, so a wrong path would throw.
        assertEquals(payload, PayloadHash.of(path, strict = true))
        assertEquals(PayloadSlice(AudioFormat.MP3, "9c56a7dde5fee7ff8e89b9052843de16829688c87ab0dabba3070217a211446f", false), PayloadHash.slice(path, 100))
        assertEquals(bytes.size.toLong() to "fedfca8399d1f93c0741487d4e53f88faaa7612de8d404f7d6dda97857ebc31a", PayloadHash.fileHash(path))
        assertEquals("fedfca8399d1f93c0741487d4e53f88faaa7612de8d404f7d6dda97857ebc31a", PayloadHash.fileSha256(path))
    }
}

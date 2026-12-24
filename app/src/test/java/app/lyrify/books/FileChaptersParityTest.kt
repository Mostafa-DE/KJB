@file:OptIn(UnstableApi::class)

package app.lyrify.books

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4Box
import androidx.media3.extractor.metadata.id3.Id3Decoder
import androidx.media3.extractor.mp4.BoxParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The iPhone's chapter reader ([FileChapters]) against Media3's own readers, which Android keeps, on the device tests' books
 * with a Nero list and with ID3 chapters.
 */
class FileChaptersParityTest {
    // As LevellingTagsTest: Media3's byte reader asks Build.FINGERPRINT, null on the JVM, whether to check its bounds.
    @Before
    fun strictReads() = ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(true)

    @After
    fun defaultReads() = ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(null)

    private fun assertSame(name: String, media3: (ByteArray) -> Metadata) {
        val file = File("src/androidTest/assets/books", name)
        val entries = media3(file.readBytes()).let { found -> (0 until found.length()).map(found::get) }
        val chapters = chaptersOf(entries, 12_000)
        assertEquals(name, 3, chapters.size)
        assertEquals(name, chapters, runBlocking { FileChapters().read(file.path, 12_000) })
    }

    @Test
    fun `an MP3's ID3 chapters are the ones Media3 reads`() =
        assertSame("lantern-chap.mp3") { bytes -> checkNotNull(Id3Decoder().decode(bytes, bytes.size)) }

    @Test
    fun `an m4b's Nero chapters are the ones Media3 reads`() =
        assertSame("lantern-chpl-only.m4b") { bytes ->
            val udta = String(bytes, Charsets.ISO_8859_1).indexOf("udta") - 4
            val size = ParsableByteArray(bytes).run { position = udta; readInt() }
            BoxParser.parseUdta(Mp4Box.LeafBox(Mp4Box.TYPE_udta, ParsableByteArray(bytes.copyOfRange(udta, udta + size))), false)
        }
}

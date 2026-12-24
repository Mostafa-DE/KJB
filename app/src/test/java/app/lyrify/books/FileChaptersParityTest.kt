@file:OptIn(UnstableApi::class)

package app.lyrify.books

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.Log
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4Box
import androidx.media3.extractor.metadata.id3.Id3Decoder
import androidx.media3.extractor.mp4.BoxParser
import app.lyrify.lyrics.LyricsTagFixtures
import app.lyrify.lyrics.LyricsTagFixtures.frame
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/**
 * The iPhone's chapter reader ([FileChapters]) against Media3's own readers, which Android keeps, on the device tests' books
 * with a Nero list and with ID3 chapters, and on ID3 titles it skips.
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
    fun `an ID3 chapter's title is the first Media3 takes, past a compressed or an empty one`() {
        // The last has an encoding and no words: that one counts, as no title.
        val titles = listOf(frame("TIT2", ByteArray(20), version = 3, flags = 0x80), frame("TIT2", ByteArray(0), version = 3), frame("TIT2", byteArrayOf(0), version = 3))
        val tag = LyricsTagFixtures.mp3(*titles.mapIndexed { at, first ->
            val times = ByteBuffer.allocate(16).putInt(at * 4_000).putInt(at * 4_000 + 4_000).putInt(-1).putInt(-1).array()
            frame("CHAP", "$at".encodeToByteArray() + 0 + times + first + frame("TIT2", byteArrayOf(0) + "Lantern $at".encodeToByteArray(), version = 3), version = 3)
        }.toTypedArray(), version = 3)
        // Media3 logs that it skips the frame, by android.util.Log, which the JVM doesn't have.
        Log.setLogLevel(Log.LOG_LEVEL_OFF)
        val entries = try {
            checkNotNull(Id3Decoder().decode(tag, tag.size)).let { found -> (0 until found.length()).map(found::get) }
        } finally {
            Log.setLogLevel(Log.LOG_LEVEL_ALL)
        }
        val chapters = chaptersOf(entries, 12_000)
        assertEquals(listOf("Lantern 0", "Lantern 1", null), chapters.map { it.title })
        val file = File.createTempFile("kjb-chapters", ".mp3")
        try {
            file.writeBytes(tag)
            assertEquals(chapters, runBlocking { FileChapters().read(file.path, 12_000) })
        } finally {
            file.delete()
        }
    }

    @Test
    fun `an m4b's Nero chapters are the ones Media3 reads`() =
        assertSame("lantern-chpl-only.m4b") { bytes ->
            val udta = String(bytes, Charsets.ISO_8859_1).indexOf("udta") - 4
            val size = ParsableByteArray(bytes).run { position = udta; readInt() }
            BoxParser.parseUdta(Mp4Box.LeafBox(Mp4Box.TYPE_udta, ParsableByteArray(bytes.copyOfRange(udta, udta + size))), false)
        }
}

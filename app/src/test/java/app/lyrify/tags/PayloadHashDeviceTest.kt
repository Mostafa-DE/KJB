package app.lyrify.tags

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The audio payload hash of real encoded files, the device tests' fixtures (src/androidTest/assets/tags). */
class PayloadHashDeviceTest {
    @Test
    fun `the device fixtures, real encoded files, each have a payload of their format`() {
        val fixtures = File("src/androidTest/assets/tags")
        assertTrue("run from the app module: ${File("").absolutePath}", fixtures.isDirectory)
        val formats = fixtures.listFiles()!!.sortedBy { it.name }.associate { it.name to PayloadHash.of(it.toPath())?.format }
        assertEquals(
            mapOf(
                "harbour-lights-ape.mp3" to AudioFormat.MP3,
                "kelp-lighthouse-v24-ape.mp3" to AudioFormat.MP3,
                "lanterns-over-kelp-v24.mp3" to AudioFormat.MP3,
                "northbound-tide.m4a" to AudioFormat.M4A,
                "paper-comet-messy.ogg" to AudioFormat.OGG_VORBIS,
                "paper-comet-v23.mp3" to AudioFormat.MP3,
                "quiet-breakwater.opus" to AudioFormat.OPUS,
                "salt-clock.flac" to AudioFormat.FLAC,
            ),
            formats,
        )
    }
}

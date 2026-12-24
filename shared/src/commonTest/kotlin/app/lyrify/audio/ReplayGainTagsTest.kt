package app.lyrify.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** The values LevellingTagsTest reads on Android, here for the iPhone's regex and number parsing too, and the bounds of a gain and a peak. */
class ReplayGainTagsTest {
    private fun tags(vararg fields: Pair<String, String>): ReplayGainTags = ReplayGainTags.from(fields.map { (key, value) -> TagField(key, value, vorbis = true) })

    private fun gain(value: String): Float? = tags("REPLAYGAIN_TRACK_GAIN" to value).trackGainDb

    private fun peak(value: String): Float? = tags("REPLAYGAIN_TRACK_PEAK" to value).trackPeak

    private fun r128(value: String): Float? = tags("R128_TRACK_GAIN" to value).trackGainDb

    @Test
    fun `gains are read with a leading plus more or fewer digits leading zeros or spaces and a missing or odd dB`() {
        val read = mapOf(
            "-7.85 dB" to -7.85f, "+3.50 dB" to 3.5f, "3.5" to 3.5f, "-6" to -6f, "3.5dB" to 3.5f, "3.50 DB" to 3.5f, "-2.25 db" to -2.25f,
            " 03.50 dB" to 3.5f, "-07.850 dB" to -7.85f, "- 4.00 dB" to -4f, "0.125 dB" to 0.125f, ".5 dB" to 0.5f, "12 dB " to 12f,
        )
        read.forEach { (text, db) -> assertEquals(db, gain(text), text) }
    }

    @Test
    fun `other formatting errors drop the gain and a well-formed duplicate is read instead`() {
        for (wrong in listOf("3,50 dB", "+2,40 dB", "3.5 LU", "loud", "", " dB", "NaN", "Infinity", "1e1 dB", "3.5 dB dB", "--3.5", "+-3.5", "3.5.0", "3.5 dBFS", "-\u0667 dB")) {
            assertNull(gain(wrong), wrong)
        }
        assertEquals(-1.5f, tags("REPLAYGAIN_TRACK_GAIN" to "3,5 dB", "REPLAYGAIN_TRACK_GAIN" to "-1.50 dB").trackGainDb)
    }

    @Test
    fun `peaks are positive decimals without a unit and anything else counts as missing`() {
        val read = mapOf("0.988525" to 0.988525f, "1.000000" to 1f, "1.25" to 1.25f, "+0.5" to 0.5f, " 0.250000 " to 0.25f)
        read.forEach { (text, value) -> assertEquals(value, peak(text), text) }
        for (wrong in listOf("-0.5", "0", "0.000000", "0,5", "0.5 dB", "loud", "NaN")) assertNull(peak(wrong), wrong)
    }

    @Test
    fun `R128 values follow RFC 7845 for the song and the album`() {
        assertEquals(111 / 256f + 5f, r128("+111"))
        assertEquals(-573 / 256f + 5f, r128("-0573"))
        assertEquals(-128f + 5f, r128("-32768"))
        assertEquals(32_767 / 256f + 5f, r128("32767"))
        assertEquals(111 / 256f + 5f, tags("R128_ALBUM_GAIN" to "111").albumGainDb)
        for (wrong in listOf("1.5", " 256", "256 ", "32768", "-32769", "-000573", "0x100", "", "-", "256 dB", "Infinity")) assertNull(r128(wrong), wrong)
    }

    @Test
    fun `a reference loudness in LUFS moves ReplayGain gains to -18 LUFS and other units are not LUFS`() {
        fun read(reference: String) = tags("REPLAYGAIN_REFERENCE_LOUDNESS" to reference, "REPLAYGAIN_TRACK_GAIN" to "-2.00 dB", "REPLAYGAIN_TRACK_PEAK" to "0.500000", "REPLAYGAIN_ALBUM_GAIN" to "+1.00 dB")
        for (reference in listOf("-14.00 LUFS", "-14LUFS")) assertEquals(ReplayGainTags(trackGainDb = -6f, trackPeak = 0.5f, albumGainDb = -3f), read(reference), reference)
        assertEquals(ReplayGainTags(trackGainDb = 3f, trackPeak = 0.5f, albumGainDb = 6f), read("-23 lufs"))
        for (other in listOf("89.0 dB", "-14", "loud")) assertEquals(ReplayGainTags(trackGainDb = -2f, trackPeak = 0.5f, albumGainDb = 1f), read(other), other)
    }

    @Test
    fun `a gain and a peak past what any song has are held to the widest there are`() {
        assertEquals(133f, gain("99999 dB"))
        assertEquals(-123f, gain("-99999 dB"))
        assertEquals(133f, tags("REPLAYGAIN_ALBUM_GAIN" to "3" + "0".repeat(38), "REPLAYGAIN_REFERENCE_LOUDNESS" to "-3" + "0".repeat(38) + " LUFS").albumGainDb)
        assertEquals(0.000001f, peak("0." + "0".repeat(39) + "1"))
        assertEquals(0.000001f, tags("REPLAYGAIN_ALBUM_PEAK" to "0.0000001").albumPeak)
        // The smallest peak and the loudest gain real taggers write stay as they are.
        assertEquals(0.000031f, peak("0.000031"))
        assertEquals(64.82f, gain("+64.82 dB"))
    }

    @Test
    fun `a value of more than 64 characters is not read and costs no time`() {
        assertEquals(1.5f, gain(" ".repeat(58) + "1.5 dB"))
        assertNull(gain(" ".repeat(59) + "1.5 dB"))
        val (read, took) = measureTimedValue { gain(" ".repeat(100_000) + "x") }
        assertNull(read)
        assertTrue(took < 2.seconds, "$took")
    }
}

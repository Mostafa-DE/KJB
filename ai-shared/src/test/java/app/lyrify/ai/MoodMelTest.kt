package app.lyrify.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Keep this mood's front end against tools/mood-test/sound.py (`sound.py golden`), with the md0 mood test's fixtures:
 * the same tests that held the debug port to Essentia (lyrify-bench handoff/md0-report.md).
 */
class MoodMelTest {
    /** sound.py synthetic(): chirp 60 Hz -> 7 kHz, a 220 Hz tone, silence from 2.0 to 2.5 s; 81234 samples. */
    private fun syntheticSignal(): FloatArray {
        val n = 16000 * 5 + 1234
        val total = n.toDouble() / 16000
        return FloatArray(n) { i ->
            val t = i.toDouble() / 16000
            if (t >= 2.0 && t < 2.5) return@FloatArray 0f
            (0.3 * sin(2.0 * PI * (60.0 * t + (7000.0 - 60.0) * t * t / (2.0 * total))) + 0.1 * sin(2.0 * PI * 220.0 * t)).toFloat()
        }
    }

    private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/ai/$name")) { "missing $name" }

    private fun excerpts(): JsonObject = Json.parseToJsonElement(resource("mood_excerpts.json").reader().readText()).jsonObject

    @Test
    fun `mel bands match sound_py's (Essentia's to 1e-3 in log10) on a synthetic signal`() {
        val bytes = GZIPInputStream(resource("mood_mel_golden.f32.gz")).use { it.readBytes() }
        val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val expected = FloatArray(floats.remaining()).also { floats.get(it) }
        val x = syntheticSignal()
        val mel = MoodMel()
        assertEquals(excerpts().getValue("frames").jsonPrimitive.int, mel.frames(x.size))
        val actual = mel.compute(x, 0, x.size)
        assertEquals(319 * 96, expected.size)
        assertEquals(expected.size, actual.size)
        val maxDiff = expected.indices.maxOf { abs(expected[it] - actual[it]) }
        assertTrue("max abs diff $maxDiff", maxDiff < 1e-4)
    }

    @Test
    fun `an excerpt's mel bands are those of its samples alone, zeros around them`() {
        val x = syntheticSignal()
        val alone = x.copyOfRange(16000, 16000 + 48000)
        val inPlace = MoodMel().compute(x, 16000, 48000)
        assertEquals(MoodMel().frames(48000) * MoodMel.BANDS, inPlace.size)
        assertArrayEquals(MoodMel().compute(alone, 0, alone.size), inPlace, 0f)
    }

    @Test
    fun `excerpts sit where sound_py puts them`() {
        for (case in excerpts().getValue("cases").jsonArray.map { it.jsonObject }) {
            val samples = case.getValue("samples").jsonPrimitive.int
            val expected = case.getValue("excerpts").jsonArray.map { e -> e.jsonArray.let { it[0].jsonPrimitive.int to it[1].jsonPrimitive.int } }
            assertEquals("$samples samples", expected, MoodExcerpts.of(samples))
        }
    }

    @Test
    fun `patches are counted as Essentia's discard mode counts them`() {
        // A full 15 s excerpt: 939 frames, 14 EffNet patches, 9 MusiCNN patches.
        assertEquals(939, MoodMel().frames(240_000))
        assertEquals(14, MoodMel.patchCount(939, 128, 62))
        assertEquals(9, MoodMel.patchCount(939, 187, 93))
        assertEquals(1, MoodMel.patchCount(187, 187, 93))
        assertEquals(0, MoodMel.patchCount(186, 187, 93))
    }
}

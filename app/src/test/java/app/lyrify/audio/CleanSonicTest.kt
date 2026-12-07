@file:OptIn(UnstableApi::class)

package app.lyrify.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The player's speed stage ([CleanSonicProcessor]) against Media3 1.11.1's SonicAudioProcessor, which it forks: the same
 * bytes while it plays, at every speed and pitch, and at a drain with the pitch shifted; a drain with the pitch kept sends
 * the frames still held out as they are, never silence.
 */
class CleanSonicTest {
    /** [seconds] of music-like 16-bit PCM: a chord, a beat of clicks, and a little noise, each channel its own. */
    private fun music(seconds: Double, channels: Int, rate: Int, seed: Int = 7): ShortArray {
        val random = Random(seed)
        val frames = (seconds * rate).toInt()
        return ShortArray(frames * channels) { i ->
            val frame = i / channels
            val t = frame.toDouble() / rate
            val tone = 0.25 * sin(2 * PI * 220.0 * t) + 0.18 * sin(2 * PI * (277.18 + 3 * (i % channels)) * t) + 0.12 * sin(2 * PI * 329.63 * t)
            val beat = if (frame % (rate / 2) < 40) 0.3 * (1 - (frame % (rate / 2)) / 40.0) else 0.0
            ((tone + beat + 0.02 * (random.nextDouble() - 0.5)) * 32_767).toInt().coerceIn(-32_768, 32_767).toShort()
        }
    }

    private fun bytes(samples: ShortArray, from: Int, count: Int): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder())
        for (i in from until from + count) buffer.putShort(samples[i])
        buffer.flip()
        return buffer
    }

    /**
     * [input] through [processor] at [speed] and [pitch], configured and flushed as DefaultAudioSink does, in buffers of
     * the sizes [chunks] cycles through, then drained ([end]) as a speed change or a gapless join drains it: every byte out.
     */
    private fun run(processor: AudioProcessor, input: ShortArray, channels: Int, rate: Int, speed: Float, pitch: Float, chunks: IntArray, end: Boolean): ByteArray {
        when (processor) {
            is SonicAudioProcessor -> {
                processor.setSpeed(speed)
                processor.setPitch(pitch)
            }
            is CleanSonicProcessor -> {
                processor.setSpeed(speed)
                processor.setPitch(pitch)
            }
        }
        processor.configure(AudioFormat(rate, channels, C.ENCODING_PCM_16BIT))
        assertTrue(processor.isActive)
        processor.flush(StreamMetadata.DEFAULT)
        val out = ByteArrayOutputStream()
        fun drain() {
            val buffer = processor.output
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            out.write(bytes)
        }
        val frames = input.size / channels
        var frame = 0
        var n = 0
        while (frame < frames) {
            val count = minOf(chunks[n++ % chunks.size], frames - frame)
            processor.queueInput(bytes(input, frame * channels, count * channels))
            drain()
            frame += count
        }
        if (end) {
            processor.queueEndOfStream()
            while (!processor.isEnded) drain()
        }
        return out.toByteArray()
    }

    private val chunks = intArrayOf(1_024, 333, 4_096, 17, 2_048, 777)

    @Test
    fun `while it plays its bytes are Media3 Sonic's, at every speed and pitch the player uses, mono and stereo, 44_1 and 48 kHz`() {
        for (rate in listOf(44_100, 48_000)) {
            for (channels in listOf(1, 2)) {
                val input = music(1.5, channels, rate)
                for (pitch in listOf(1f, 1.059_463f, 0.890_899f)) {
                    for (speed in listOf(0.4f, 0.5f, 0.96f, 0.98f, 1.02f, 1.04f, 1.5f, 2f, 3f)) {
                        val media3 = run(SonicAudioProcessor(), input, channels, rate, speed, pitch, chunks, end = false)
                        val ours = run(CleanSonicProcessor(), input, channels, rate, speed, pitch, chunks, end = false)
                        assertTrue("$rate Hz $channels ch ×$speed pitch $pitch: some output", media3.isNotEmpty())
                        assertArrayEquals("$rate Hz $channels ch ×$speed pitch $pitch", media3, ours)
                    }
                }
            }
        }
    }

    @Test
    fun `its time sums are Media3 Sonic's while it plays, so the sink's place reads the same`() {
        val input = music(1.0, 2, 48_000)
        for (speed in listOf(0.96f, 1.04f, 1.5f)) {
            val media3 = SonicAudioProcessor()
            val ours = CleanSonicProcessor()
            run(media3, input, 2, 48_000, speed, 1f, chunks, end = false)
            run(ours, input, 2, 48_000, speed, 1f, chunks, end = false)
            for (us in listOf(1_000L, 250_000L, 900_000L)) {
                assertEquals("×$speed media of $us µs", media3.getMediaDuration(us), ours.getMediaDuration(us))
                assertEquals("×$speed playout of $us µs", media3.getPlayoutDuration(us), ours.getPlayoutDuration(us))
            }
        }
    }

    @Test
    fun `a drain with the pitch shifted is Media3's, its tail kept at the same pitch`() {
        for (channels in listOf(1, 2)) {
            val input = music(1.0, channels, 48_000)
            for (pitch in listOf(1.059_463f, 0.890_899f)) {
                for (speed in listOf(1f, 0.96f, 1.04f, 1.5f)) {
                    val media3 = run(SonicAudioProcessor(), input, channels, 48_000, speed, pitch, chunks, end = true)
                    val ours = run(CleanSonicProcessor(), input, channels, 48_000, speed, pitch, chunks, end = true)
                    assertArrayEquals("$channels ch ×$speed pitch $pitch", media3, ours)
                }
            }
        }
    }

    @Test
    fun `a drain with the pitch kept sends the frames still held out as they are, after the bytes Media3 sends as it plays`() {
        // camp_audio_cut_plan Cause #1B: every drain of the speed stage (a Camp correction starting or ending, a gapless
        // join) padded Media3's Sonic with silence; its last frames faded into it and the output was cut short, heard as a
        // 2 to 7 ms dropout and a click when the next stream came in at full level.
        val channels = 2
        val input = music(1.0, channels, 48_000)
        for (speed in listOf(0.96f, 0.98f, 1.02f, 1.04f, 1.5f)) {
            val steady = run(CleanSonicProcessor(), input, channels, 48_000, speed, 1f, chunks, end = false)
            val ours = run(CleanSonicProcessor(), input, channels, 48_000, speed, 1f, chunks, end = true)
            val media3 = run(SonicAudioProcessor(), input, channels, 48_000, speed, 1f, chunks, end = true)
            // Up to the drain, the same bytes; then the input frames still held, exactly as they came in: the last ones.
            assertArrayEquals("×$speed: as it played", steady, ours.copyOf(steady.size))
            val tail = ours.copyOfRange(steady.size, ours.size)
            val held = tail.size / 2
            assertTrue("×$speed: frames held at the drain: $held", held > 0 && held % channels == 0)
            val last = ByteBuffer.allocate(held * 2).order(ByteOrder.nativeOrder()).apply { for (i in input.size - held until input.size) putShort(input[i]) }.array()
            assertArrayEquals("×$speed: the frames held, as they came in", last, tail)
        }
    }

    @Test
    fun `a drained tone keeps its level to the last frame, where Media3's dips into the silence it pads with`() {
        val channels = 2
        val rate = 48_000
        // A steady 440 Hz tone at half scale: any dip in level is the drain's.
        val tone = ShortArray(rate * channels) { i -> (16_384 * sin(2 * PI * 440.0 * (i / channels) / rate)).toInt().toShort() }
        fun quietest(pcm: ByteArray, from: Int): Double {
            val samples = ByteBuffer.wrap(pcm, from, pcm.size - from).order(ByteOrder.nativeOrder()).asShortBuffer().let { b -> ShortArray(b.remaining()).also { b.get(it) } }
            // 2.5 ms: over a period of the tone, so a window's level is the tone's wherever it starts.
            val window = 120 * channels
            return (0..samples.size - window step channels).minOf { start -> sqrt((start until start + window).sumOf { samples[it].toDouble() * samples[it] } / window) }
        }
        for (speed in listOf(0.96f, 0.98f, 1.02f, 1.04f, 1.5f)) {
            val steady = run(CleanSonicProcessor(), tone, channels, rate, speed, 1f, chunks, end = false).size
            val media3 = quietest(run(SonicAudioProcessor(), tone, channels, rate, speed, 1f, chunks, end = true), steady)
            val ours = quietest(run(CleanSonicProcessor(), tone, channels, rate, speed, 1f, chunks, end = true), steady)
            // The tone's level is 11585 (half scale's RMS). Media3's speed-up drains (a correction's catch-up ending) fall to
            // silence: 0 at ×1.02, under 500 at ×1.04 in this capture.
            assertTrue("×$speed: ours at the tone's level: $ours", ours > 11_585 * 0.9)
            if (speed in 1.01f..1.05f) assertTrue("×$speed: Media3's drops out: $media3", media3 < 11_585 * 0.1)
        }
    }

    @Test
    fun `at speed 1 and pitch 1 it is inactive, as Media3's, so the sink skips it`() {
        val ours = CleanSonicProcessor()
        ours.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        assertFalse(ours.isActive)
        ours.setSpeed(1.00005f)
        assertFalse("within Media3's closeness", ours.isActive)
        ours.setSpeed(1.02f)
        assertTrue(ours.isActive)
    }
}

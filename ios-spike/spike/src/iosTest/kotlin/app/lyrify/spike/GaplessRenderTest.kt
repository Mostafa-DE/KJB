package app.lyrify.spike

import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFAudio.*
import platform.CoreAudioTypes.kAudioFormatFLAC
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.Foundation.NSError
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A-15 as far as a simulator can take it: [SpikeEngine] renders two files of one endless sine back to back offline, and
 * the joined output must show no quiet stretch at the boundary, so no gap. Encoded here by Apple's own encoders (AAC,
 * FLAC); MP3 has no encoder on Apple or legion, so MP3 albums are a phone check. Clicks by ear are a phone check too.
 */
class GaplessRenderTest {
    @Test
    fun pcmJoinsWithNoGap() = joins("wav", settings(kAudioFormatLinearPCM, 44_100.0) + (AVLinearPCMBitDepthKey to 16))

    @Test
    fun aacJoinsWithNoGap() = joins("m4a", settings(kAudioFormatMPEG4AAC, 44_100.0) + (AVEncoderBitRateKey to 192_000))

    @Test
    fun flacJoinsWithNoGap() = joins("flac", settings(kAudioFormatFLAC, 44_100.0) + (AVEncoderBitDepthHintKey to 16))

    /** design.md 6.3: a 48 kHz song after a 44.1 kHz one goes to the other node, started at the first one's last sample. */
    @Test
    fun aSampleRateChangeJoinsWithNoGap() {
        val first = tone("rate-a.wav", settings(kAudioFormatLinearPCM, 44_100.0) + (AVLinearPCMBitDepthKey to 16), 44_100.0, 0)
        val second = tone("rate-b.wav", settings(kAudioFormatLinearPCM, 48_000.0) + (AVLinearPCMBitDepthKey to 16), 48_000.0, 2 * 48_000L)
        assertNoGap("44.1 then 48 kHz", render(listOf(first, second)), maxQuiet = 48)
    }

    /** design.md 6.3: a stereo song after a mono one goes to the other node too, a channel-count change. */
    @Test
    fun aMonoToStereoChangeJoinsWithNoGap() {
        val first = tone("mono.wav", settings(kAudioFormatLinearPCM, 44_100.0, channels = 1) + (AVLinearPCMBitDepthKey to 16), 44_100.0, 0)
        val second = tone("stereo.wav", settings(kAudioFormatLinearPCM, 44_100.0) + (AVLinearPCMBitDepthKey to 16), 44_100.0, SECONDS * 44_100L)
        assertNoGap("mono then stereo", render(listOf(first, second)), maxQuiet = 48)
    }

    /** A Camp speed change while the songs play (design.md 4.1 Gapless: a rate change in flight). */
    @Test
    fun aRateChangeInFlightLeavesNoGap() {
        val settings = settings(kAudioFormatLinearPCM, 44_100.0) + (AVLinearPCMBitDepthKey to 16)
        val first = tone("speed-a.wav", settings, 44_100.0, 0)
        val second = tone("speed-b.wav", settings, 44_100.0, SECONDS * 44_100L)
        assertNoGap("rate 1.04 from 1 s", render(listOf(first, second), rateAt = OUT_RATE.toInt() to 1.04f), maxQuiet = QUIET_LIMIT)
    }

    private fun joins(extension: String, settings: Map<Any?, Any>) {
        val first = tone("a.$extension", settings, 44_100.0, 0)
        val second = tone("b.$extension", settings, 44_100.0, SECONDS * 44_100L)
        // The decoded length is the written length when the encoder's priming and padding are trimmed.
        assertEquals(SECONDS * 44_100L, open(second).length, "$extension decoded length")
        assertNoGap(extension, render(listOf(first, second)), maxQuiet = QUIET_LIMIT)
    }

    private fun tone(name: String, settings: Map<Any?, Any>, rate: Double, from: Long): NSURL {
        val url = NSURL.fileURLWithPath(NSTemporaryDirectory() + name)
        assertNull(SpikeEngine.writeTone(url, settings, from, (SECONDS * rate).toInt(), HERTZ), "writing $name")
        return url
    }

    private fun open(url: NSURL): AVAudioFile = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        AVAudioFile(forReading = url, error = error.ptr).also { assertNull(error.value, "reading ${url.lastPathComponent}") }
    }

    /** The engine's output, channel 0, rendered offline; [rateAt] sets the time-pitch rate at that output frame. */
    private fun render(urls: List<NSURL>, rateAt: Pair<Int, Float>? = null): FloatArray {
        val pending = mutableListOf<() -> Unit>()
        val engine = AVAudioEngine()
        val format = AVAudioFormat(standardFormatWithSampleRate = OUT_RATE, channels = 2u)
        // Manual mode before SpikeEngine wires its graph, so the main mixer is made in this format, not the simulator's device's.
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            assertTrue(engine.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, format, CHUNK.toUInt(), error.ptr), "manual mode")
        }
        val spike = SpikeEngine(engine, later = { pending += it })
        assertNull(spike.start(), "engine start")
        spike.play(urls, gapless = true)
        val buffer = AVAudioPCMBuffer(pCMFormat = spike.engine.manualRenderingFormat, frameCapacity = CHUNK.toUInt())
        val total = (2 * SECONDS + 1) * OUT_RATE.toInt()
        val out = FloatArray(total)
        var at = 0
        while (at < total) {
            if (rateAt != null && at >= rateAt.first) spike.setRate(rateAt.second)
            val status = memScoped {
                spike.engine.renderOffline(CHUNK.toUInt(), toBuffer = buffer, error = alloc<ObjCObjectVar<NSError?>>().ptr)
            }
            assertEquals(AVAudioEngineManualRenderingStatusSuccess, status, "render at $at")
            val samples = buffer.floatChannelData!![0]!!
            for (i in 0 until minOf(buffer.frameLength.toInt(), total - at)) out[at + i] = samples[i]
            at += buffer.frameLength.toInt()
            pending.toList().also { pending.clear() }.forEach { it() }
        }
        return out
    }

    /** Between the first and the last loud sample, no stretch of [maxQuiet] or more quiet samples: no gap. */
    private fun assertNoGap(name: String, out: FloatArray, maxQuiet: Int) {
        val first = out.indexOfFirst { abs(it) > LOUD }
        val last = out.indexOfLast { abs(it) > LOUD }
        var run = 0
        var longest = 0
        var longestAt = 0
        for (i in first..last) {
            run = if (abs(out[i]) < QUIET) run + 1 else 0
            if (run > longest) {
                longest = run
                longestAt = i
            }
        }
        val heardSeconds = (last - first).toDouble() / OUT_RATE
        println("gapless $name: heard ${heardSeconds} s, longest quiet $longest frames at ${longestAt.toDouble() / OUT_RATE} s")
        assertTrue(heardSeconds > 2 * SECONDS * 0.9, "$name: only $heardSeconds s heard")
        assertTrue(longest < maxQuiet, "$name: $longest quiet frames at ${longestAt.toDouble() / OUT_RATE} s")
    }

    private fun settings(format: UInt, rate: Double, channels: Int = 2): Map<Any?, Any> =
        mapOf(AVFormatIDKey to format.toInt(), AVSampleRateKey to rate, AVNumberOfChannelsKey to channels)

    private companion object {
        const val SECONDS = 2
        const val HERTZ = 441.0
        const val OUT_RATE = 48_000.0
        const val CHUNK = 4_096
        /** A 0.5 sine at 441 Hz stays under QUIET for about 2 samples at each zero crossing; a gap is far longer. */
        const val QUIET = 0.02f
        const val LOUD = 0.2f
        const val QUIET_LIMIT = 24
    }
}

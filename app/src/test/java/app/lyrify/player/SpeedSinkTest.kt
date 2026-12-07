@file:OptIn(UnstableApi::class)

package app.lyrify.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.test.core.app.ApplicationProvider
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.MediaSource
import app.lyrify.audio.EqSound
import app.lyrify.settings.AudioSettings
import app.lyrify.settings.Levelling
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The player's real audio sink (Media3's DefaultAudioSink, as GaplessEngine builds it: the chain, [KjbAudioProcessorChain],
 * float output off) through a Camp's speed changes, a gapless join during a correction and seeks, its PCM caught at a fake
 * output: no dropout, no click, the level held, every frame there, and its place read where the music is.
 * Media3's own processor chain, run the same way, drops out at each speed change's end.
 */
@RunWith(RobolectricTestRunner::class)
class SpeedSinkTest {
    private val levels = object : SongLevels {
        override fun albumInOrder(mediaId: String): Boolean = false
    }

    /** An output that takes PCM into a buffer of [bufferFrames] and plays it out as the test says ([playOut]), keeping what played. */
    private class FakeOutput(val rate: Int, val channels: Int, private val bufferFrames: Int) : AudioOutput {
        private val frameBytes = channels * 2

        /** Every frame written, each run between flushes (seeks) its own. */
        val runs = mutableListOf(ArrayList<Short>())
        var written = 0L
            private set
        var played = 0L
            private set

        fun playOut(frames: Long) {
            played = minOf(written, played + frames)
        }

        val queued: Long get() = written - played

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            val room = (bufferFrames - queued) * frameBytes
            val bytes = minOf(buffer.remaining().toLong(), room).toInt() / frameBytes * frameBytes
            val run = runs.last()
            val samples = buffer.duplicate().order(ByteOrder.nativeOrder())
            repeat(bytes / 2) { run += samples.getShort() }
            buffer.position(buffer.position() + bytes)
            written += bytes / frameBytes
            return !buffer.hasRemaining()
        }

        /** A seek: the sink flushes its output, or lets it go and takes it again, its place from 0. */
        fun newRun() {
            if (runs.last().isEmpty() && written == 0L) return
            runs += ArrayList<Short>()
            written = 0
            played = 0
        }

        override fun flush() = newRun()

        override fun getPositionUs(): Long = played * C.MICROS_PER_SECOND / rate

        override fun play() {}

        override fun pause() {}

        override fun stop() {}

        override fun release() {}

        override fun setVolume(volume: Float) {}

        override fun isOffloadedPlayback(): Boolean = false

        override fun getAudioSessionId(): Int = 1

        override fun getSampleRate(): Int = rate

        override fun getBufferSizeInFrames(): Long = bufferFrames.toLong()

        override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT

        override fun isStalled(): Boolean = false

        override fun addListener(listener: AudioOutput.Listener) {}

        override fun removeListener(listener: AudioOutput.Listener) {}

        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {}

        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) {}

        override fun setOffloadEndOfStream() {}

        override fun attachAuxEffect(effectId: Int) {}

        override fun setAuxEffectSendLevel(level: Float) {}

        override fun setPreferredDevice(audioDeviceInfo: android.media.AudioDeviceInfo?) {}
    }

    private class FakeProvider(val output: FakeOutput) : AudioOutputProvider {
        override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport =
            AudioOutputProvider.FormatSupport.Builder().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()

        override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig =
            AudioOutputProvider.OutputConfig.Builder()
                .setEncoding(C.ENCODING_PCM_16BIT)
                .setSampleRate(formatConfig.format.sampleRate)
                .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                .setBufferSize(BUFFER_FRAMES * 4)
                .setAudioAttributes(formatConfig.audioAttributes)
                .build()

        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput = output.also { it.newRun() }

        override fun addListener(listener: AudioOutputProvider.Listener) {}

        override fun removeListener(listener: AudioOutputProvider.Listener) {}

        override fun release() {}
    }

    private val format: Format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelCount(2).build()

    /**
     * A step of the script fed to the sink: [frames] of the song from its frame [from], at [speed]; [join] a gapless join
     * (the next song, the same format) at its start, [seek] a seek (the sink flushed) to [from].
     */
    private data class Part(val from: Long, val frames: Int, val speed: Float, val join: Boolean = false, val seek: Boolean = false)

    /** Where the place was read: the frame played out of its run, the run, and the place (µs). */
    private data class Read(val run: Int, val played: Long, val positionUs: Long)

    private class Capture(val output: FakeOutput, val reads: List<Read>, val parts: List<Part>)

    /**
     * Channel 0 a 440 Hz tone at 0.3; channel 1 the song's frame, an eighth of it in 16 bits ([marked]: a ramp that tells
     * which frame of the song plays), else a 660 Hz tone (an equalizer boosting bass would push a ramp to its limiter).
     */
    private fun sample(frame: Long, channel: Int, marked: Boolean): Short = when {
        channel == 0 -> (0.3 * 32_767 * sin(2 * PI * 440.0 * frame / RATE)).toInt().toShort()
        marked -> ((frame / 8) - 32_768).toInt().toShort()
        else -> (0.3 * 32_767 * sin(2 * PI * 660.0 * frame / RATE)).toInt().toShort()
    }

    private fun play(chain: AudioProcessorChain, parts: List<Part>, signal: (Long, Int) -> Short): Capture {
        val output = FakeOutput(RATE, 2, BUFFER_FRAMES)
        val sink = DefaultAudioSink.Builder(ApplicationProvider.getApplicationContext())
            .setAudioProcessorChain(chain)
            .setEnableFloatOutput(false)
            .setEnableAudioOutputPlaybackParameters(false)
            .setAudioOutputProvider(FakeProvider(output))
            .build()
        // Each song its own period, as the player's renderer configures the sink: the chain's stages tell a join or a speed
        // change (one stream going on) from a new stream by it (FloatStage.onFlush).
        var song = 0
        fun configure() = sink.configure(AudioSink.AudioSinkConfig.Builder(format).setMediaPeriodId(MediaSource.MediaPeriodId("song-${++song}")).build())
        configure()
        sink.play()
        val reads = mutableListOf<Read>()
        fun read() {
            reads += Read(output.runs.lastIndex, output.played, sink.getCurrentPositionUs(false))
        }
        for (part in parts) {
            if (part.seek) {
                sink.flush()
                sink.play()
            }
            if (part.join) configure()
            if (sink.playbackParameters.speed != part.speed) sink.setPlaybackParameters(PlaybackParameters(part.speed))
            var frame = 0
            while (frame < part.frames) {
                val count = minOf(CHUNK, part.frames - frame)
                val buffer = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
                for (i in 0 until count) for (ch in 0 until 2) buffer.putShort(signal(part.from + frame + i, ch))
                buffer.flip()
                val ptsUs = (part.from + frame) * C.MICROS_PER_SECOND / RATE
                while (!sink.handleBuffer(buffer, ptsUs, 1)) {
                    output.playOut(PLAY_STEP)
                    read()
                }
                // Played out as a device would, keeping its buffer about half full.
                while (output.queued > BUFFER_FRAMES / 2) {
                    output.playOut(PLAY_STEP)
                    read()
                }
                frame += count
            }
        }
        sink.playToEndOfStream()
        while (output.queued > 0) {
            output.playOut(PLAY_STEP)
            read()
        }
        sink.release()
        return Capture(output, reads, parts)
    }

    /** The Camp's speeds through a song (1, then the corrections' 1.02, 1.04, 0.98, 0.96 and back), a join mid-correction, two seeks. */
    private val script: List<Part> = run {
        val half = RATE / 2
        listOf(
            Part(0, RATE, 1f),
            Part(RATE.toLong(), half, 1.02f),
            Part(RATE + half.toLong(), half, 1f),
            Part(2L * RATE, half, 1.04f),
            Part(2L * RATE + half, half, 0.98f),
            Part(3L * RATE, half, 1f),
            Part(3L * RATE + half, half, 0.96f),
            Part(4L * RATE, half, 1.04f),
            // The next song joined gaplessly while a correction runs, the correction then ending.
            Part(4L * RATE + half, half, 1.04f, join = true),
            Part(5L * RATE, half, 1f),
            // A seek back mid-song, another forward into a correction.
            Part(2L * RATE, RATE, 1f, seek = true),
            Part(7L * RATE, half, 0.98f, seek = true),
            Part(7L * RATE + half, RATE, 1f),
        )
    }

    /** Channel [channel] of [run]. */
    private fun channel(run: List<Short>, channel: Int): ShortArray = ShortArray(run.size / 2) { run[it * 2 + channel] }

    /** The longest run of frames under [floor] in [tone]: a dropout. */
    private fun longestQuiet(tone: ShortArray, floor: Int = 200): Int {
        var longest = 0
        var now = 0
        for (s in tone) {
            now = if (abs(s.toInt()) < floor) now + 1 else 0
            longest = max(longest, now)
        }
        return longest
    }

    /** Each 5 ms of [tone] (two periods of the tone and more), a quarter of it apart: its level, and its largest step between two frames. */
    private fun windows(tone: ShortArray): List<Pair<Double, Int>> {
        val window = RATE / 200
        return (0..tone.size - window step window / 4).map { from ->
            sqrt((from until from + window).sumOf { tone[it].toDouble() * tone[it] } / window) to (from + 1 until from + window).maxOf { abs(tone[it] - tone[it - 1]) }
        }
    }

    /** A click: a step between two frames of [tone] past half again the tone's own steepest (its median over the windows). */
    private fun clicks(tone: ShortArray): Boolean = windows(tone).let { w -> w.maxOf { it.second } > 1.5 * w.map { it.second }.sorted()[w.size / 2] }

    private fun assertClean(name: String, capture: Capture) {
        for ((n, run) in capture.output.runs.withIndex()) {
            if (run.size < RATE / 10) continue
            // The stream's start (the chain's own fade in) and end (the last run's drain) are no speed change.
            val left = channel(run, 0).let { it.copyOfRange(EDGE, it.size - EDGE) }
            val w = windows(left)
            val level = w.map { it.first }.sorted()[w.size / 2]
            val slope = w.map { it.second }.sorted()[w.size / 2]
            assertTrue("$name run $n: a dropout of ${longestQuiet(left)} frames", longestQuiet(left) <= 1)
            assertTrue("$name run $n: a click, a step of ${w.maxOf { it.second }} against the tone's $slope", !clicks(left))
            assertTrue("$name run $n: the level fell to ${w.minOf { it.first }} of $level", w.minOf { it.first } > level * 0.8)
        }
    }

    private fun chain(eq: EqSound) = KjbAudioProcessorChain(AudioChain.processors({ Settings(audio = AudioSettings(levelling = Levelling.OFF)) }, levels, StreamTags()) { eq })

    @Test
    fun `the sink's PCM through speed changes, a join mid-correction and seeks has no dropout, no click and no dip in level, equalizer off or bass up`() {
        for ((name, eq) in listOf("eq off" to EqSound(), "bass +6 dB" to EqSound(enabled = true, bassBoostDb = 6f))) {
            assertClean(name, play(chain(eq), script) { frame, ch -> sample(frame, ch, marked = false) })
        }
    }

    @Test
    fun `Media3's own chain drops out where a correction's speed ends, which this sink is checked against`() {
        val capture = play(DefaultAudioSink.DefaultAudioProcessorChain(), script) { frame, ch -> sample(frame, ch, marked = false) }
        val worst = capture.output.runs.filter { it.size >= RATE / 10 }.map { channel(it, 0).let { left -> left.copyOfRange(EDGE, left.size - EDGE) } }
        assertTrue("Media3's chain has a dropout or a click: ${worst.map { longestQuiet(it) to clicks(it) }}", worst.any { longestQuiet(it) > 1 || clicks(it) })
    }

    @Test
    fun `a tone under a voice through speeds 1, 1_25, 0_8 and 1 clicks at a change in Media3's Sonic, never past half again its own steps in CleanSonic`() {
        val parts = listOf(Part(0, RATE, 1f), Part(RATE.toLong(), RATE, 1.25f), Part(2L * RATE, RATE, 0.8f), Part(3L * RATE, RATE, 1f))
        // Where each change plays out: the frames before it at their speeds.
        val changes = parts.runningFold(0.0) { out, part -> out + part.frames / part.speed }.drop(1).dropLast(1).map { it.toInt() }
        val near = RATE / 25
        // At each change, within 40 ms: the largest step between two frames, and the high band (the second difference's level
        // over 5 ms), each against the song's own away from the changes. The high band is where the click shows; the step
        // only guards against a hard pop, which 5 ms of high band could hide.
        fun measure(chain: AudioProcessorChain): List<Pair<Double, Double>> {
            // A 440 Hz tone under a voice: a 150 Hz buzz of 12 harmonics in 5 syllables a second, loud at each change.
            val song = channel(play(chain, parts) { frame, _ ->
                val t = frame.toDouble() / RATE
                val syllable = sin(PI * 5 * (t + 0.1)).let { it * it }
                (32_767 * (0.2 * sin(2 * PI * 440.0 * t) + 0.15 * syllable * (1..12).sumOf { sin(2 * PI * 150.0 * it * t) / it })).toInt().toShort()
            }.output.runs.single { it.isNotEmpty() }, 0)
            val steps = windows(song).map { it.second.toDouble() }
            val high = windows(ShortArray(song.size) { (if (it < 2) 0 else song[it] - 2 * song[it - 1] + song[it - 2]).coerceIn(-32_768, 32_767).toShort() }).map { it.first }
            // windows() steps a quarter of its 5 ms on.
            val steady = steps.indices.filter { w -> w * RATE / 800 in EDGE until song.size - EDGE && changes.none { abs(w * RATE / 800 - it) < 3 * near } }
            return changes.map { at ->
                val around = steps.indices.filter { abs(it * RATE / 800 - at) <= near }
                around.maxOf { steps[it] } / steady.maxOf { steps[it] } to around.maxOf { high[it] } / steady.maxOf { high[it] }
            }
        }
        val media3 = measure(DefaultAudioSink.DefaultAudioProcessorChain())
        val clean = measure(KjbAudioProcessorChain(emptyList()))
        val heard = "(step, high band) against the song's own at 1 to 1.25, 1.25 to 0.8, 0.8 to 1: Media3 $media3, CleanSonic $clean"
        assertTrue("Media3's Sonic clicks at a change, $heard", media3.any { (step, high) -> step > 1.5 || high > 1.5 })
        assertTrue("CleanSonic within half again, $heard", clean.all { (step, high) -> step <= 1.5 && high <= 1.5 })
    }

    @Test
    fun `every frame of the song is played, each part at its speed, none lost or doubled at a change`() {
        val capture = play(chain(EqSound()), script) { frame, ch -> sample(frame, ch, marked = true) }
        // Each run (between seeks) holds its parts' frames at their speeds, within a few pitch periods a change.
        val runs = capture.output.runs.filter { it.isNotEmpty() }
        val parts = capture.parts
        val byRun = listOf(parts.subList(0, 10), parts.subList(10, 11), parts.subList(11, parts.size))
        assertEquals(byRun.size, runs.size)
        for ((n, run) in runs.withIndex()) {
            val expected = byRun[n].sumOf { it.frames / it.speed.toDouble() }
            val changes = byRun[n].size
            assertEquals("run $n: frames", expected, (run.size / 2).toDouble(), 120.0 * changes)
        }
        // And in order: the song's frame (channel 1) never steps back by more than a pitch period's blend, nor jumps on.
        for ((n, run) in runs.withIndex()) {
            val marker = channel(run, 1)
            for (i in EDGE until marker.size - EDGE step 48) {
                val step = marker[i] - marker[i - 48]
                assertTrue("run $n at $i: the song's frame moved ${step * 8} in 48 frames", step * 8 in -40..140)
            }
        }
    }

    @Test
    fun `the sink's place only moves on between seeks and reads the song's frame playing, through speed changes and a join`() {
        val capture = play(chain(EqSound()), script) { frame, ch -> sample(frame, ch, marked = true) }
        val runs = capture.output.runs
        var last: Read? = null
        var checked = 0
        for (read in capture.reads) {
            if (last != null && last.run == read.run) assertTrue("the place went back: $last then $read", read.positionUs >= last.positionUs)
            last = read
            val run = runs[read.run]
            val at = read.played - 1
            if (at < EDGE || at >= run.size / 2 - 1) continue
            // The frame of the song playing, by its mark, as the place reads it (µs).
            val frame = (run[(at * 2 + 1).toInt()] + 32_768L) * 8
            val songUs = frame * C.MICROS_PER_SECOND / RATE
            assertEquals("run ${read.run} played $at", songUs.toDouble(), read.positionUs.toDouble(), 15_000.0)
            checked++
        }
        assertTrue("places read: $checked", checked > 100)
    }

    private companion object {
        const val RATE: Int = 48_000
        const val CHUNK: Int = 1_024
        const val BUFFER_FRAMES: Int = 8_192
        const val PLAY_STEP: Long = 480

        /** A run's first and last 50 ms: the chain's own fade in at a stream's start, and the stream's end. */
        const val EDGE: Int = RATE / 20
    }
}

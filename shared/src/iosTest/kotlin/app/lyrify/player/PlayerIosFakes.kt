@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.player

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.toKString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioEngineManualRenderingModeOffline
import platform.AVFAudio.AVAudioEngineManualRenderingStatusCannotDoInCurrentContext
import platform.AVFAudio.AVAudioEngineManualRenderingStatusSuccess
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioPCMBuffer
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.posix.getenv
import platform.posix.usleep
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The player's fixture [name] (tools/make_player_fixtures.py), its bytes the ones SHA256SUMS names. */
internal fun fixture(name: String): Path {
    val folder = assertNotNull(getenv("KJB_PLAYER_FIXTURES"), "the build names no fixtures").toKString().toPath()
    val sums = FileSystem.SYSTEM.read(folder / "SHA256SUMS") { readUtf8() }
    assertTrue("${FileSystem.SYSTEM.read(folder / name) { readByteString() }.sha256().hex()}  $name" in sums.lines(), "$name is not the fixture made")
    return folder / name
}

/** A tone of [LONG_SECONDS] made in [folder], named long-<rate>-<n>.wav: the [n]th piece of the fixtures' one tone, past SlotEngine's look-ahead. */
internal fun longSong(folder: Path, name: String): Path {
    val (rate, piece) = name.removePrefix("long-").removeSuffix(".wav").split("-").map { it.toInt() }
    val count = (LONG_SECONDS * rate).roundToInt()
    val song = folder / name
    if (FileSystem.SYSTEM.exists(song)) return song
    FileSystem.SYSTEM.createDirectories(folder)
    wav(song, rate, List(count) { OfflineOutput.LEVEL * sin(2 * PI * OfflineOutput.TONE * (piece.toLong() * count + it) / rate) })
    return song
}

internal const val LONG_SECONDS = 8.1

/** [samples] as a mono WAV file at [rate]. */
internal fun wav(at: Path, rate: Int, samples: List<Double>) = FileSystem.SYSTEM.write(at) {
    writeUtf8("RIFF").writeIntLe(36 + samples.size * 2).writeUtf8("WAVEfmt ").writeIntLe(16)
    writeShortLe(1).writeShortLe(1).writeIntLe(rate).writeIntLe(rate * 2).writeShortLe(2).writeShortLe(16)
    writeUtf8("data").writeIntLe(samples.size * 2)
    samples.forEach { writeShortLe((it * Short.MAX_VALUE).roundToInt()) }
}

/** The main queue, run until [done]; false when [within] and [turns] passed first: a runner that stalls has not had its turns. [each] runs before every turn. */
internal fun mainUntil(within: Duration = 10.seconds, turns: Int = TURNS, each: () -> Unit = {}, done: () -> Boolean): Boolean {
    val start = TimeSource.Monotonic.markNow()
    var turn = 0
    while (!done()) {
        if (turn++ > turns && start.elapsedNow() > within) return false
        each()
        NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.002))
    }
    if (start.elapsedNow() > within) println("waited ${start.elapsedNow()} in $turn turns, longer than $within")
    return true
}

/** Some 32 s of song at one block a turn: more than any test here plays. */
private const val TURNS = 3_000

/** An engine that renders by hand, [block] frames at a time, at 48 kHz in stereo, and what came out of it. */
internal class OfflineOutput(private val block: Int = 512) {
    private var format = AVAudioFormat(standardFormatWithSampleRate = RATE, channels = 2u)
    val engine = AVAudioEngine().also { assertTrue(it.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, format, block.toUInt(), null), "no manual rendering") }
    val left = mutableListOf<Float>()
    val right = mutableListOf<Float>()

    /** [blocks] of [block] frames rendered; silence while the engine does not run. */
    fun render(blocks: Int = 1) = repeat(blocks) {
        if (!engine.running) {
            repeat(block) { left += 0f; right += 0f }
            return@repeat
        }
        val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = block.toUInt())
        var status = engine.renderOffline(block.toUInt(), buffer, null)
        var again = 0
        // Apple's sample renders again after this one.
        while (status == AVAudioEngineManualRenderingStatusCannotDoInCurrentContext && again++ < 1_000) {
            usleep(1_000u)
            status = engine.renderOffline(block.toUInt(), buffer, null)
        }
        assertEquals(AVAudioEngineManualRenderingStatusSuccess, status, "render status at sample ${left.size} after $again more tries")
        if (again > 0) println("render at sample ${left.size} took $again more tries")
        val channels = assertNotNull(buffer.floatChannelData)
        val (one, two) = assertNotNull(channels[0]) to assertNotNull(channels[1])
        for (i in 0 until buffer.frameLength.toInt()) {
            left += one[i]
            right += two[i]
        }
    }

    /** The phone's output goes to [rate]: the engine stops, its nodes connected as they were, as at a configuration change. */
    fun outputAt(rate: Double) {
        engine.stop()
        format = AVAudioFormat(standardFormatWithSampleRate = rate, channels = 2u)
        assertTrue(engine.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, format, block.toUInt(), null), "no manual rendering at $rate")
        left.clear()
        right.clear()
    }

    /** One render, as an output's own thread would do meanwhile. */
    fun render1() = render()

    /** The first and last sample heard. */
    val span: IntRange get() = left.indexOfFirst { abs(it) > HEARD }..left.indexOfLast { abs(it) > HEARD }

    /** The longest run of silent samples in [range]. */
    fun silence(range: IntRange): Int {
        var run = 0
        return range.maxOf { at ->
            run = if (abs(left[at]) < 1e-3f) run + 1 else 0
            run
        }
    }

    /** What was heard, for a failure to say. */
    fun heard(): String = span.let { "heard $it, ${it.count()} samples of ${left.size}, longest silent run ${if (it.first < 0) left.size else silence(it)}" }

    /**
     * The [frames] of a song heard after an engine stopped with sound in it started again, none missing: at most [OLD_SOUND]
     * of what it held come first, then silence.
     */
    fun assertWholeAfterOldSound(frames: Int, what: String): IntRange {
        val old = left.take(OLD_SOUND).indexOfLast { abs(it) > HEARD }
        val first = left.drop(OLD_SOUND).indexOfFirst { abs(it) > HEARD }.let { if (it < 0) left.size else it + OLD_SOUND }
        val song = first..left.indexOfLast { abs(it) > HEARD }
        val spans = "$what: old sound ${0..old}, silence ${old + 1 until first}, song $song of ${left.size}, $frames expected"
        println("PROBE $mutant $spans")
        if (mutant == 0 || mutant >= 9) {
            println("PROBE $mutant samples 0..159: " + left.take(160).joinToString(" ") { "${(it * 10_000).roundToInt()}" })
            println("PROBE $mutant peaks by 128 to 7168: " + left.take(7_168).chunked(128).joinToString(" ") { "${(it.maxOf(::abs) * 10_000).roundToInt()}" })
            println("PROBE $mutant around the song's start: " + left.drop(first - 8).take(24).joinToString(" ") { "${(it * 10_000).roundToInt()}" })
        }
        assertTrue(first > OLD_SOUND + block, "no silence after the old sound, $spans")
        assertTrue(abs(song.count() - frames) <= 80, "${song.count()} samples of the song, $spans")
        return song
    }

    /** The level and phase (in samples) of the tone of [hz] in ten of its waves from [at]. */
    fun tone(at: Int, hz: Double = TONE): Pair<Double, Double> {
        val turn = 2 * PI * hz / RATE
        val waves = at until at + (10 * RATE / hz).toInt()
        val s = waves.sumOf { left[it] * sin(turn * it) }
        val c = waves.sumOf { left[it] * cos(turn * it) }
        return 2 * hypot(s, c) / waves.count() to atan2(c, s) / turn
    }

    /** [range] is the one unbroken tone of the fixtures, each sample within [off] of it, or within [offAt] about the samples [joins]. */
    fun assertOneTone(range: IntRange, off: Double = 0.01, joins: List<Int> = emptyList(), offAt: Double = off) {
        assertTrue(range.first >= 0 && range.last - range.first > 4_000, "too little was heard: $range")
        val (level, phase) = tone(range.first)
        assertEquals(LEVEL, level, 0.01, "level at ${range.first}, ${heard()}")
        val turn = 2 * PI * TONE / RATE
        fun miss(it: Pair<Int, Double>) = "sample ${it.first} expected ${LEVEL * sin(turn * (it.first + phase))} was ${left[it.first]}"
        val worst = range.map { at -> at to abs(left[at] - LEVEL * sin(turn * (at + phase))) }.filter { (at, miss) -> miss > if (joins.any { abs(at - it) <= 64 }) offAt else off }
        assertTrue(worst.isEmpty(), "${worst.size} samples off the tone in $range, first ${worst.firstOrNull()?.let(::miss)}, most ${worst.maxByOrNull { it.second }?.let(::miss)}, ${heard()}")
    }

    companion object {
        const val RATE = 48_000.0

        /** The fixtures' tone and its level. */
        const val TONE = 441.0
        const val LEVEL = 0.5
        const val HEARD = 0.01f

        /** Twice what the speed unit was seen to hold back (some 100 samples, 2 ms) when its engine was stopped mid-song. */
        const val OLD_SOUND = 200
    }
}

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

/** The main queue, run until [done]; false when [within] and [TURNS] passed first: a runner that stalls has not had its turns. [each] runs before every turn. */
internal fun mainUntil(within: Duration = 10.seconds, each: () -> Unit = {}, done: () -> Boolean): Boolean {
    val end = TimeSource.Monotonic.markNow() + within
    var turns = 0
    while (!done()) {
        if (turns++ > TURNS && end.hasPassedNow()) return false
        each()
        NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.002))
    }
    return true
}

/** Some 5 s of song at one block a turn: more than any test here plays. */
private const val TURNS = 500

/** An engine that renders by hand, at 48 kHz in stereo, and what came out of it. */
internal class OfflineOutput {
    private val format = AVAudioFormat(standardFormatWithSampleRate = RATE, channels = 2u)
    val engine = AVAudioEngine().also { assertTrue(it.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, format, BLOCK.toUInt(), null), "no manual rendering") }
    val left = mutableListOf<Float>()
    val right = mutableListOf<Float>()

    /** [blocks] of [BLOCK] frames rendered; silence while the engine does not run. */
    fun render(blocks: Int = 1) = repeat(blocks) {
        if (!engine.running) {
            repeat(BLOCK) { left += 0f; right += 0f }
            return@repeat
        }
        val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = BLOCK.toUInt())
        var status = engine.renderOffline(BLOCK.toUInt(), buffer, null)
        var again = 0
        // Apple's sample renders again after this one.
        while (status == AVAudioEngineManualRenderingStatusCannotDoInCurrentContext && again++ < 1_000) {
            usleep(1_000u)
            status = engine.renderOffline(BLOCK.toUInt(), buffer, null)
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

    /** The level and phase (in samples) of the tone of [hz] in ten of its waves from [at]. */
    fun tone(at: Int, hz: Double = TONE): Pair<Double, Double> {
        val turn = 2 * PI * hz / RATE
        val waves = at until at + (10 * RATE / hz).toInt()
        val s = waves.sumOf { left[it] * sin(turn * it) }
        val c = waves.sumOf { left[it] * cos(turn * it) }
        return 2 * hypot(s, c) / waves.count() to atan2(c, s) / turn
    }

    /** [range] is the one unbroken tone of the fixtures, each sample within [off] of it, or within [offAt] about sample [join]. */
    fun assertOneTone(range: IntRange, off: Double = 0.01, join: Int = -1, offAt: Double = off) {
        assertTrue(range.first >= 0 && range.last - range.first > 4_000, "too little was heard: $range")
        val (level, phase) = tone(range.first)
        assertEquals(LEVEL, level, 0.01, "level at ${range.first}, ${heard()}")
        val turn = 2 * PI * TONE / RATE
        fun miss(it: Pair<Int, Double>) = "sample ${it.first} expected ${LEVEL * sin(turn * (it.first + phase))} was ${left[it.first]}"
        val worst = range.map { at -> at to abs(left[at] - LEVEL * sin(turn * (at + phase))) }.filter { (at, miss) -> miss > if (abs(at - join) <= 64) offAt else off }
        assertTrue(worst.isEmpty(), "${worst.size} samples off the tone in $range, first ${worst.firstOrNull()?.let(::miss)}, most ${worst.maxByOrNull { it.second }?.let(::miss)}, ${heard()}")
    }

    companion object {
        const val RATE = 48_000.0
        const val BLOCK = 512

        /** The fixtures' tone and its level. */
        const val TONE = 441.0
        const val LEVEL = 0.5
        const val HEARD = 0.01f
    }
}

package app.lyrify.huddle

import app.lyrify.library.SongRef
import app.lyrify.settings.CampSettings
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * T-A10-1 (design.md 8.3 item 3): fixed Camp scenarios over CampFakes.kt, every decision written down and hashed. The
 * digests were made by the JVM run; an iPhone run must make the same ones. Each scenario runs twice first, so a digest
 * never holds a random id. Speeds are rounded to 1e-6, since the JVM's and Darwin's math libraries may differ in the last
 * bit.
 */
class CampTraceTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)
    private val lanternCopy = SongRef("/Music/Paper Lantern.flac")
    private val bellCopy = SongRef("/Music/Brass Bell.mp3")

    @Test
    fun `a member's follower takes the same steps as on the JVM, through a put-on, drift, a seek, a pause, a late speaker and a song's end`() {
        assertEquals(followed(), followed())
        assertEquals("3c2260f34ed01cc69aabeb6dceee211112dee54ccec43dedc1b543fc485ef506", followed().encodeUtf8().sha256().hex())
    }

    @Test
    fun `a Camp on two phones posts and plays the same as on the JVM, through joins, a skip, a pause, a play and a seek`() {
        assertEquals(camped(), camped())
        assertEquals("5e16bf671cb8abdbed3ac33f75397243720818384c8f39de7e0e465cf270a0e9", camped().encodeUtf8().sha256().hex())
    }

    /** A member's player 0.4 percent fast with reads off by up to 40 ms, stepped every STEP_MS for four and a half minutes. */
    private fun followed(): String {
        val trace = StringBuilder()
        var t = 0L
        val follower = CampFollower { t * 1_000_000 }
        val noise = Random(10)
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        var path: String? = null
        var heard = 0.0
        var speed = 1f
        var playing = false
        fun state(seq: Long, positionMs: Long, atMs: Long, playing: Boolean) =
            Message.CampState("s$seq", 0, "c".repeat(22), seq, SERVER_START_MS + atMs, positionMs, playing, lantern, "h-lantern", next = listOf(CampSong(bell, "h-bell")))
        while (t <= 270_000) {
            val state = when {
                t < 60_000 -> state(1, 60_000, 0, true)
                t < 90_000 -> state(2, 30_000, 60_000, true)
                t < 100_000 -> state(3, 60_000, 90_000, false)
                else -> state(4, 60_000, 100_000, true)
            }
            val read = heard.toLong() + noise.nextLong(-40, 41)
            val duration = if (path == bellCopy.path) bell.durationMs else lantern.durationMs
            val at = CampAt(path, read, playing, false, speed, durationMs = if (path == null) 0 else duration)
            val step = follower.step(state, SERVER_START_MS + t, if (t < 120_000) 0 else 180, at, copies::get) { _, _ -> null }
            trace.append("$t play=${step.play?.path} seek=${step.seekTo} speed=${(step.speed * 1_000_000.0).roundToLong()} playing=${step.playing} ")
            trace.append("next=${step.next?.path} filling=${step.filling} done=${step.done} dip=${step.dip} crossfade=${step.crossfade} wake=${step.wakeMs} fade=${step.fadeOutMs} held=${step.held} runsOn=${step.runsOn}\n")
            step.play?.let { path = it.path }
            (step.seekTo ?: if (step.play != null) 0 else null)?.let { heard = it.toDouble() }
            speed = step.speed
            playing = step.playing && path != null
            t += CampFollower.STEP_MS
            if (playing) heard += speed * CampFollower.STEP_MS * 1.004
            if (path == lanternCopy.path && heard >= lantern.durationMs) {
                path = bellCopy.path
                heard -= lantern.durationMs
            }
        }
        return trace.toString()
    }

    /** Wren hosts, Auk joins; each post between them and each move of their players, in order. */
    private fun camped(): String {
        var trace = ""
        runTest {
            val net = Net(this, listOf("wren", "auk"))
            val wren = net["wren"]
            val auk = net["auk"]
            wren.player.now = CampNow(lantern, "h-lantern", 60_000, true, listOf(CampSong(bell, "h-bell")))
            wren.player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
            auk.player.mine = mapOf("h-bell" to bellCopy)
            wren.camp.start(listOf("f-auk"), CampSettings(CampControl.EVERYONE))
            runCurrent()
            auk.camp.join(wren.view.campId!!)
            pass(2_000)
            auk.camp.control(CampAction.NEXT)
            pass(3_000)
            wren.camp.control(CampAction.PAUSE)
            pass(5_000)
            wren.camp.control(CampAction.PLAY)
            pass(4_000)
            auk.camp.control(CampAction.SEEK, 30_000)
            pass(30_000)
            trace = net.sent.joinToString("\n") { sent ->
                val message = sent.message
                val what = when (message) {
                    is Message.CampState -> "state ${message.seq} ${message.serverMs} ${message.positionMs} ${message.playing} ${message.hash} ${message.next.map { it.hash }} ${message.startMs} ${message.cn}"
                    is Message.CampSignal -> "signal ${message.type} ${message.hash} ${message.seq} ${message.action} ${message.positionMs}"
                    else -> message::class.simpleName
                }
                "${sent.from}>${sent.to} wake=${sent.wake} $what"
            } + listOf(wren, auk).joinToString("") { phone ->
                "\n${phone.name}: controls=${phone.player.controls} next=${phone.player.playedNext.map { it.path }} jumps=${phone.player.jumps} picks=${phone.player.picks} fetched=${phone.files.fetched.map { it.first.hash to it.second }} sent=${phone.files.sent.map { it.first.path }}"
            }
        }
        return trace
    }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }
}

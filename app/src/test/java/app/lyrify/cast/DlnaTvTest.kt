package app.lyrify.cast

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import app.lyrify.audio.FakeSlot
import app.lyrify.player.Projected
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.Inet4Address
import java.time.Duration
import kotlin.math.abs

/** [DlnaTv] with TVs of the tests' own, over real sockets on 127.0.0.1; the time is the main looper's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DlnaTvTest {
    private val thrown = mutableListOf<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, e -> thrown += e })
    private val open = mutableListOf<RoomTv>()
    private val logged = mutableListOf<String>()
    private val told = Told()
    private var rooms = 0

    /** Whichever TV is asked for: the phone has one way to all of them. */
    private val side = object : DlnaSide {
        override fun net() = open[0].net()
        override fun search(net: DlnaNet): Flow<List<DlnaDevice>> = open[0].search(net)
        override fun near() = open[0].near()
    }
    private val port = DlnaTv(side, scope, SystemClock::elapsedRealtime, logged::add)

    @After
    fun close() {
        scope.cancel()
        open.forEach(RoomTv::close)
        assertEquals("thrown", emptyList<Throwable>(), thrown)
        val log = tvLog { 0 }
        logged.distinct().forEach { line ->
            log.dlna(line)
            assertTrue("TvLog doesn't know: $line", log.text().endsWith(line.removePrefix("cast: ")))
        }
    }

    private fun room(jumps: Boolean = true, pauses: Boolean = true, volumes: Boolean = true, loudest: Int = 60, mute: Set<String>? = emptySet(), id: String = "uuid:room-${++rooms}") =
        RoomTv(SystemClock::elapsedRealtime, id, jumps, pauses, volumes, loudest, mute).also(open::add)

    private fun connected(room: RoomTv = room()): RoomTv {
        port.listen(told)
        port.connect(room.device)
        until("the connection") { told.connection.last().startsWith("connected") && told.reports.isNotEmpty() }
        return room
    }

    private fun song(uid: Long, seconds: Int = 20) = TvSong(uid, "http://127.0.0.1:1/long-random-$uid.mp3", "audio/mpeg", "Song $uid", "Wren", null, null, seconds * 1_000L)

    /** The song [uid] playing on [room], more than 2 s in. */
    private fun playing(room: RoomTv, vararg songs: TvSong, fromMs: Long = 0) {
        port.load(songs.toList(), fromMs, play = true)
        until("the music") { room.aloud && room.positionMs > fromMs + 2_000 && told.last.doing == TvDoing.PLAYING }
    }

    private fun answered(call: Long) = until("the answer to $call") { told.reports.any { it.answered >= call } || told.refused.any { it.first == call } }

    @Test
    fun `the queue plays song by song, each one heard to its end, and the TV stands idle after the last`() {
        val room = connected()
        val load = port.load(listOf(song(1, 6), song(2, 6)), 0, play = true)
        assertTrue("answered from inside the call", told.reports.none { it.answered >= load })
        until("the first") { room.aloud }
        assertEquals("one at a time", listOf("Song 1"), room.heard)
        port.append(listOf(song(3, 6), song(4, 6)))
        port.remove(listOf(3L, 1L))
        until("the end") { told.last.doing == TvDoing.IDLE }
        assertEquals(listOf("Song 1", "Song 2", "Song 4"), room.ended)
        assertEquals(room.ended, room.heard)
        assertEquals(TvIdle.FINISHED to 4L, told.last.idle to told.last.uid)
        assertEquals(listOf(1L, 2L, 4L), told.reports.filter { it.doing == TvDoing.PLAYING }.map { it.uid }.distinct())
        assertEquals("a start each", 3, room.asked.count { it == "Play" })
        val late = port.append(listOf(song(5)))
        answered(late)
        assertEquals(listOf(Triple(late, true, "the TV has run out")), told.refused)
        assertEquals(emptyList<Any>(), told.failed)
    }

    @Test
    fun `a call without a TV is refused, unchanged, and never from inside it`() {
        room()
        port.listen(told)
        val calls = listOf(port.load(listOf(song(1)), 0, true), port.append(listOf(song(2))), port.remove(listOf(1)), port.seek(1, 5), port.setPlaying(true), port.clear(), port.ask())
        assertEquals((1L..7L).toList(), calls)
        assertEquals("from inside the call", 0, told.refused.size)
        port.leave(stop = true)
        pass(1_000)
        assertEquals(calls.map { Triple(it, true, "not connected") }, told.refused)
        assertEquals("nothing to end", emptyList<String>(), told.connection)
        assertEquals(listOf(false, true), told.near)
    }

    @Test
    fun `a song handed over paused makes no sound, wherever it is moved, till Play sends it from its place`() {
        val room = connected()
        answered(port.load(listOf(song(1, 60)), 4_000, play = false))
        assertEquals(TvReport(1, TvDoing.PAUSED, 1, 4_000, 60_000), told.last)
        answered(port.seek(1, 9_000))
        pass(20_000)
        assertEquals("told", emptyList<String>(), room.asked)
        assertEquals(TvDoing.PAUSED to 9_000L, told.last.doing to told.last.positionMs)
        answered(port.setPlaying(true))
        until("the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
        assertTrue("${room.positionMs}", room.positionMs in 9_000L..39_000L)
        assertTrue("${told.last}", told.last.positionMs!! in 9_000L..39_000L)
    }

    @Test
    fun `a song moved while it stands paused stays silent, also on a TV that plays on when it is moved`() {
        val room = connected()
        room.wakes = true
        playing(room, song(1, 60))
        answered(port.setPlaying(false))
        answered(port.seek(1, 30_000))
        repeat(50) {
            pass(100)
            assertFalse("aloud by itself", room.aloud)
        }
        assertEquals(TvDoing.PAUSED to 30_000L, told.last.doing to told.last.positionMs)
        port.setPlaying(true)
        until("the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
        assertTrue("${room.positionMs}", room.positionMs in 30_000L..59_000L)
    }

    @Test
    fun `after a pause of ten minutes the song goes on where it was, also on a TV that forgot it`() {
        val room = connected()
        playing(room, song(1, 120))
        for (forgets in listOf(false, true)) {
            answered(port.setPlaying(false))
            val at = room.positionMs
            assertEquals("PAUSED_PLAYBACK" to TvDoing.PAUSED, room.stands to told.last.doing)
            if (forgets) room.forget()
            pass(600_000, step = 1_000)
            assertFalse("aloud by itself", room.aloud)
            assertEquals("forgets $forgets", TvDoing.PAUSED to 1L, told.last.doing to told.last.uid)
            port.setPlaying(true)
            until("the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
            assertTrue("forgets $forgets: from $at to ${room.positionMs}", room.positionMs in at - 1_000..at + 30_000)
        }
        assertEquals("sent once more", 2, room.asked.count { it == "SetAVTransportURI" })
    }

    @Test
    fun `a TV that can't pause, refuses to or only says it did is stopped, and Play goes on at the place`() {
        for (way in listOf("can't", "refuses", "ignores")) {
            val room = connected(room(pauses = way != "can't"))
            playing(room, song(1, 120), fromMs = 10_000)
            if (way == "refuses") room.refuses = { action, _ -> 501.takeIf { action == "Pause" } }
            if (way == "ignores") room.ignores = setOf("Pause")
            answered(port.setPlaying(false))
            val at = told.last.positionMs!!
            assertEquals(way, false to TvDoing.PAUSED, room.aloud to told.last.doing)
            assertTrue("$way: $at", at in 11_000L..60_000L)
            pass(60_000)
            assertFalse("$way: aloud by itself", room.aloud)
            assertEquals(way, TvDoing.PAUSED to at, told.last.doing to told.last.positionMs)
            port.setPlaying(true)
            until("$way: the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
            assertTrue("$way: from $at to ${room.positionMs}", room.positionMs in at - 1_000..at + 30_000)
            port.leave(stop = true)
            until("the end") { told.connection.last() == "ended true" }
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `a song the TV can't play is told as failed, and nothing goes on by itself till the next load`() {
        val room = connected()
        room.refuses = { action, title -> 716.takeIf { action == "SetAVTransportURI" && title == "Song 2" } }
        val load = port.load(listOf(song(1, 6), song(2), song(3)), 0, play = true)
        until("the failure") { told.failed.isNotEmpty() }
        assertEquals(listOf(Triple(2L, load, "DLNA_REFUSED 716")), told.failed)
        pass(5_000)
        assertEquals(TvReport(load, TvDoing.IDLE, 2, 0, 20_000, TvIdle.FAILED), told.last)
        assertEquals(listOf("Song 1"), room.heard)
        val append = port.append(listOf(song(4)))
        answered(append)
        assertEquals(listOf(append), told.refused.map { it.first })
        playing(room, song(3))
        assertEquals(listOf("Song 1", "Song 3"), room.heard)
    }

    @Test
    fun `a TV that still loads when it is told to play is told again`() {
        val room = connected()
        var times = 0
        room.refuses = { action, _ -> 701.takeIf { action == "Play" && ++times <= 3 } }
        playing(room, song(1))
        assertEquals(emptyList<Any>(), told.failed)
        assertEquals(listOf("Song 1"), room.heard)
    }

    @Test
    fun `a newer load takes the turn of one that waits at the TV, of which nothing is told`() {
        val room = connected()
        room.holds = setOf("SetAVTransportURI")
        val first = port.load(listOf(song(1)), 0, play = true)
        until("the first at the TV") { "SetAVTransportURI" in room.asked }
        val second = port.load(listOf(song(2)), 0, play = true)
        until("the second at the TV") { room.asked.count { it == "SetAVTransportURI" } == 2 }
        room.holds = emptySet()
        until("the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
        pass(3_000)
        assertEquals(listOf("Song 2") to 2L, room.heard to told.last.uid)
        assertEquals("told of $first", emptyList<Any>(), told.failed + told.refused)
        assertEquals(second, told.last.answered)
    }

    @Test
    fun `a TV that carries out the overtaken load last is given the right song once more`() {
        val room = connected()
        room.stubborn = true
        room.holds = setOf("SetAVTransportURI")
        port.load(listOf(song(1)), 0, play = true)
        until("the first at the TV") { "SetAVTransportURI" in room.asked }
        port.load(listOf(song(2)), 0, play = true)
        until("the second at the TV") { room.asked.count { it == "SetAVTransportURI" } == 2 }
        room.holds = emptySet()
        until("the wrong song") { room.title == "Song 1" }
        room.remote("Play")
        until("the right song") { room.aloud && room.title == "Song 2" }
        pass(3_000)
        assertEquals(TvDoing.PLAYING to 2L, told.last.doing to told.last.uid)
        assertFalse(told.reports.any { it.theirs })
    }

    @Test
    fun `another song picked goes to the TV at once, though it still holds the last one back, also right after a stop or a pause`() {
        for (first in listOf<() -> Long>({ 0 }, port::clear, { port.setPlaying(false) })) {
            val room = connected()
            for (held in listOf("SetAVTransportURI", "Play")) {
                room.holds = setOf(held)
                room.asked.clear()
                room.heard.clear()
                port.load(listOf(song(1)), 0, play = true)
                until("the first at the TV") { room.asked.lastOrNull() == held }
                first()
                room.asked.clear()
                port.load(listOf(song(2)), 0, play = true)
                until("$held: the second at the TV, not waiting for the first", withinMs = 15_000) { "SetAVTransportURI" in room.asked }
                room.holds = emptySet()
                until("the second") { room.aloud && room.title == "Song 2" && told.last.doing == TvDoing.PLAYING }
                val asked = room.asked.size
                pass(5_000)
                assertEquals("$held: told to it since", asked, room.asked.size)
                assertEquals(TvDoing.PLAYING to 2L, told.last.doing to told.last.uid)
                assertEquals("$held: told of the first", emptyList<Any>(), told.failed + told.refused)
            }
            port.leave(stop = true)
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `paused and played again while a song is on its way, that song plays and never the one before`() {
        val room = connected()
        playing(room, song(1, 60))
        for (held in listOf("SetAVTransportURI", "Play")) {
            room.holds = setOf(held)
            val load = port.load(listOf(song(2, 60)), 7_000, play = true)
            until("the song at the TV") { room.asked.lastOrNull() == held }
            room.heard.clear()
            answered(port.setPlaying(false))
            assertEquals(TvReport(load + 1, TvDoing.PAUSED, 2, 7_000, 60_000), told.last)
            port.setPlaying(true)
            pass(1_000)
            room.holds = emptySet()
            until("$held: the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
            pass(2_000)
            assertEquals(held, setOf("Song 2"), room.heard.toSet())
            assertTrue("$held: ${room.positionMs}", room.aloud && room.positionMs in 7_000L..50_000L)
        }
        assertEquals(emptyList<Any>(), told.failed + told.refused)
    }

    @Test
    fun `stopped or paused exactly before the next song is sent, none is sent`() {
        for (clear in listOf(false, true)) for (after in listOf(false, true)) {
            val room = connected()
            var once = true
            told.reporting = { report ->
                if (once && report.uid == 2L) {
                    once = false
                    val ask = { if (clear) port.clear() else port.setPlaying(false) }
                    // From within the word of it, or just after the port went on.
                    if (after) scope.launch { ask() } else ask()
                }
            }
            port.load(listOf(song(1, 6), song(2, 60)), 0, play = true)
            until("the answer") { !once && told.last.doing == if (clear) TvDoing.IDLE else TvDoing.PAUSED }
            pass(10_000)
            assertEquals("clear $clear, after $after", listOf("Song 1") to false, room.heard to room.aloud)
            assertEquals(1, room.asked.count { it == "SetAVTransportURI" })
            assertEquals(if (clear) TvDoing.IDLE to null else TvDoing.PAUSED to 2L, told.last.doing to told.last.uid)
            told.reporting = {}
            port.leave(stop = true)
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `left while it asks, the TV is silent also when somebody says yes after that`() {
        val room = connected()
        room.holds = setOf("Play")
        port.load(listOf(song(1, 900)), 0, play = true)
        until("the question") { port.waitsForYes.value }
        port.leave(stop = true)
        until("the end") { told.connection.last() == "ended true" }
        pass(6_000)
        assertFalse(port.waitsForYes.value)
        room.holds = emptySet()
        until("the late yes, silenced") { room.heard.isNotEmpty() && !room.aloud }
        repeat(50) {
            pass(100)
            assertFalse("aloud after it was left", room.aloud)
        }
        assertEquals(listOf("Song 1"), room.heard)
    }

    @Test
    fun `while the TV asks whether the phone may play there it is said, and the song waits for the yes`() {
        val room = connected()
        room.holds = setOf("SetAVTransportURI")
        val load = port.load(listOf(song(1)), 0, play = true)
        pass(2_000)
        assertFalse("too soon", port.waitsForYes.value)
        until("the word of it") { port.waitsForYes.value }
        assertEquals(TvReport(load, TvDoing.PAUSED, 1, 0, 20_000, willPlay = true), told.last)
        room.holds = emptySet()
        until("the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
        assertFalse(port.waitsForYes.value)
        room.holds = setOf("SetAVTransportURI")
        port.load(listOf(song(2)), 0, play = true)
        pass(5_000)
        assertFalse("only for the first song", port.waitsForYes.value)
    }

    @Test
    fun `paused or cleared while the TV asks, no song begins with a late yes`() {
        for (clear in listOf(false, true)) {
            val room = connected()
            room.holds = setOf("Play")
            port.load(listOf(song(1, 900)), 0, play = true)
            until("the question") { port.waitsForYes.value }
            answered(if (clear) port.clear() else port.setPlaying(false))
            assertFalse(port.waitsForYes.value)
            room.holds = emptySet()
            room.remote("Play")
            until("the late yes, silenced") { room.heard.isNotEmpty() && !room.aloud }
            pass(6_000)
            assertFalse("cleared $clear: aloud after nobody asked for it", room.aloud)
            assertEquals(if (clear) TvDoing.IDLE to null else TvDoing.PAUSED to 1L, told.last.doing to told.last.uid)
            port.leave(stop = true)
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `paused while the TV asks, a yes long after that is silenced too, also where the TV refuses the first Stop`() {
        val room = connected()
        room.holds = setOf("Play")
        port.load(listOf(song(1, 900)), 0, play = true)
        until("the question") { port.waitsForYes.value }
        answered(port.setPlaying(false))
        pass(45_000)
        var stops = 0
        room.refuses = { action, _ -> 701.takeIf { action == "Stop" && ++stops == 1 } }
        room.holds = emptySet()
        until("the late yes") { room.heard.isNotEmpty() }
        until("silence") { !room.aloud }
        pass(10_000)
        assertFalse("aloud after it", room.aloud)
    }

    @Test
    fun `what somebody does with the TV's remote is told, and stopped there nothing plays on`() {
        val room = connected()
        playing(room, song(1, 60), song(2))
        room.skip(40_000)
        until("the jump") { told.last.positionMs!! >= 40_000 }
        room.remote("Pause")
        until("the pause") { told.last.doing == TvDoing.PAUSED }
        room.remote("Play")
        until("the music") { told.last.doing == TvDoing.PLAYING }
        val at = room.positionMs
        room.remote("Stop")
        until("the stop") { told.last.doing != TvDoing.PLAYING }
        assertTrue("$at, ${told.last}", abs(told.last.positionMs!! - at) < 10_000)
        assertEquals("shown paused at its place", TvReport(told.last.answered, TvDoing.PAUSED, 1, told.last.positionMs, 60_000), told.last)
        val asked = room.asked.size
        pass(20_000)
        assertEquals("after the stop", listOf("Song 1") to false, room.heard to room.aloud)
        assertEquals("sent since", asked, room.asked.size)
        room.remote("Play")
        until("the song put back") { told.last.doing == TvDoing.PLAYING }
        pass(2_000)
        assertEquals(1L to true, told.last.uid to room.aloud)
        assertTrue("from where the TV has it: ${told.last}", told.last.positionMs!! < 30_000)
        assertEquals("sent since", asked, room.asked.size)
        room.skip(50_000)
        until("the next song after its end") { room.aloud && room.title == "Song 2" }
    }

    @Test
    fun `a song the TV breaks off with an error stands at its place with the reason, nothing is sent, and played on there it goes on`() {
        val room = connected()
        playing(room, song(1, 60), song(2), fromMs = 20_000)
        val asked = room.asked.size
        room.errs = true
        room.remote("Stop")
        until("the reason") { told.last.trouble != null }
        assertTrue("${told.last}", told.last.positionMs!! in 22_000L..52_000L)
        val stood = TvReport(told.last.answered, TvDoing.PAUSED, 1, told.last.positionMs, 60_000, trouble = TvTrouble.TV_STOPPED)
        pass(10_000)
        assertEquals(stood, told.last)
        assertEquals("told as failed", emptyList<Any>(), told.failed)
        room.errs = false
        room.remote("Play")
        until("the song put back") { told.last.doing == TvDoing.PLAYING }
        assertEquals(1L to null, told.last.uid to told.last.trouble)
        assertEquals("sent since", asked, room.asked.size)
        for (call in listOf({ port.setPlaying(true) }, { port.load(listOf(song(2)), 0, play = false) }, { port.clear() })) {
            room.errs = true
            room.remote("Stop")
            until("the reason again") { told.last.trouble != null }
            room.errs = false
            answered(call())
            assertEquals(null, told.last.trouble)
            playing(room, song(1, 60))
        }
    }

    @Test
    fun `a TV that doesn't say that the song plays has 40 s, told as a wait after 10, and may sound all the same till it is left`() {
        val room = connected()
        room.says = "TRANSITIONING"
        val load = port.load(listOf(song(1, 120), song(2)), 0, play = true)
        pass(8_000)
        assertEquals(TvReport(load, TvDoing.LOADING, 1, 0, 120_000, willPlay = true), told.last)
        until("the word of a wait") { told.last.doing != TvDoing.LOADING }
        assertEquals(TvReport(load, TvDoing.PAUSED, 1, 0, 120_000, willPlay = true), told.last)
        pass(20_000)
        assertEquals(null, told.last.trouble)
        until("the reason") { told.last.trouble != null }
        assertEquals(TvReport(load, TvDoing.PAUSED, 1, 0, 120_000, trouble = TvTrouble.TV_STOPPED), told.last)
        assertEquals("it isn't stopped", true to listOf("Song 1"), room.aloud to room.heard)
        port.leave(stop = true)
        until("the end") { told.connection.last() == "ended true" }
        assertFalse("plays on once it is left", room.aloud)
    }

    @Test
    fun `a song whose end the TV doesn't tell stands with its own reason, isn't stopped, and is played on once the TV tells a place again`() {
        val room = connected()
        room.tells = false
        room.says = "PLAYING"
        port.load(listOf(song(1, 12), song(2)), 0, play = true)
        until("the reason") { told.last.trouble != null }
        assertEquals(TvReport(1, TvDoing.PAUSED, 1, 12_000, 12_000, trouble = TvTrouble.NO_END), told.last)
        val asked = room.asked.size
        pass(10_000)
        assertEquals("said once, with no word of its place", TvTrouble.NO_END, told.last.trouble)
        room.tells = true
        room.says = null
        room.remote("Play")
        until("the song put back") { told.last.doing == TvDoing.PLAYING }
        assertEquals(1L to null, told.last.uid to told.last.trouble)
        assertEquals("sent since", asked, room.asked.size)
        until("the next song after its end") { room.aloud && room.title == "Song 2" }
    }

    @Test
    fun `a TV that plays each song again by itself plays the next one, and is silent after the last`() {
        val room = connected()
        room.repeats = true
        port.load(listOf(song(1, 15), song(2, 15)), 0, play = true)
        until("the end") { told.last.idle != null }
        assertEquals(TvIdle.FINISHED to 2L, told.last.idle to told.last.uid)
        assertFalse("plays the last one again", room.aloud)
        assertEquals("a start each", 2, room.asked.count { it == "Play" })
    }

    @Test
    fun `a TV that loads for 40 s in the middle of a song is said to have stopped it`() {
        val room = connected()
        playing(room, song(1, 120), song(2))
        room.says = "TRANSITIONING"
        pass(35_000)
        assertEquals(TvDoing.PAUSED to true, told.last.doing to told.last.willPlay)
        until("the reason") { told.last.trouble != null }
        assertEquals(TvTrouble.TV_STOPPED to listOf("Song 1"), told.last.trouble to room.heard)
        assertTrue("${told.last}", told.last.positionMs!! in 2_000L..60_000L)
    }

    @Test
    fun `a TV that names no song plays the queue, and one played on there by its remote is neither theirs nor left aloud`() {
        val room = connected()
        room.names = false
        port.load(listOf(song(1, 15), song(2, 60)), 0, play = true)
        until("the second") { room.title == "Song 2" && told.last.uid == 2L && told.last.doing == TvDoing.PLAYING }
        pass(12_000)
        room.remote("Stop")
        until("the stop") { told.last.doing == TvDoing.PAUSED }
        room.remote("Play")
        pass(10_000)
        assertEquals("not known to be KJB's", TvDoing.PAUSED to false, told.last.doing to told.last.theirs)
        assertTrue(room.aloud)
        port.leave(stop = true)
        until("the end") { told.connection.last() == "ended true" }
        assertFalse("plays on once it is left", room.aloud)
    }

    @Test
    fun `Play on the remote of a TV that KJB had to stop for a pause goes on with the song and the queue`() {
        val room = connected(room(pauses = false))
        playing(room, song(1, 60), song(2), fromMs = 10_000)
        answered(port.setPlaying(false))
        val at = told.last.positionMs!!
        pass(10_000)
        assertFalse("aloud by itself", room.aloud)
        room.remote("Play")
        until("the song again") { room.aloud && told.last.doing == TvDoing.PLAYING }
        assertTrue("from $at to ${room.positionMs}", room.positionMs in at - 1_000..at + 30_000)
        until("the next song after its end") { room.aloud && room.title == "Song 2" }
    }

    @Test
    fun `songs of three seconds play one after the other to the queue's end`() {
        val room = connected()
        port.load((1L..5L).map { song(it, 3) }, 0, play = true)
        until("the end") { told.last.idle != null }
        assertEquals((1..5).map { "Song $it" } to TvIdle.FINISHED, room.ended to told.last.idle)
        assertEquals(room.ended, room.heard)
    }

    @Test
    fun `Play on the remote sends nothing to a TV that was left, nor once another song or another TV was picked`() {
        for (way in listOf("left", "another song", "another TV")) {
            val room = connected(room(pauses = false))
            playing(room, song(1, 900), song(2))
            answered(port.setPlaying(false))
            pass(6_000)
            when (way) {
                "left" -> port.leave(stop = true)
                "another song" -> answered(port.load(listOf(song(3)), 0, play = false))
                else -> {
                    port.connect(room().device)
                    until("the other TV") { told.connection.last().startsWith("connected") }
                }
            }
            pass(6_000)
            val asked = room.asked.size
            room.remote("Play")
            pass(20_000)
            assertEquals("$way: sent since", asked, room.asked.size)
            assertTrue("$way: somebody else's Play", room.aloud && room.title == "Song 1")
            assertFalse("$way: taken for the song that waits", told.reports.lastOrNull()?.doing == TvDoing.PLAYING)
            port.leave(stop = true)
            if (way == "another song") until("silence once it is left") { !room.aloud }
            pass(1_000)
            open.toList().forEach(RoomTv::close)
            open.clear()
        }
    }

    @Test
    fun `a jump goes to its place, waits for a song that has not begun, and is refused where the TV can't`() {
        val room = connected()
        port.load(listOf(song(1, 900)), 0, play = true)
        answered(port.seek(1, 600_000))
        until("the place") { room.aloud && room.positionMs > 601_000 }
        answered(port.ask())
        assertTrue("${told.last} but ${room.positionMs}", abs(told.last.positionMs!! - room.positionMs) < 10_000)
        assertTrue("${room.positionMs}", room.positionMs in 601_000L..630_000L)
        answered(port.seek(9, 5_000))
        assertTrue("of another song", room.positionMs > 601_000)
        assertEquals(emptyList<Any>(), told.refused)
        port.leave(stop = true)
        pass(500)
        open.removeAt(0).close()
        val stiff = connected(room(jumps = false))
        playing(stiff, song(2, 60))
        val seek = port.seek(2, 30_000)
        until("the refusal") { told.refused.isNotEmpty() }
        assertEquals(listOf(Triple(seek, true, "NO_JUMPS")), told.refused)
        assertTrue(stiff.aloud && stiff.positionMs < 20_000)
    }

    @Test
    fun `a jump the TV refuses while it loads the song shows its place all the same, and is made once the song plays`() {
        val room = connected()
        room.says = "TRANSITIONING"
        room.refuses = { action, _ -> 701.takeIf { action == "Seek" } }
        port.load(listOf(song(1, 60)), 0, play = true)
        until("the song") { room.aloud }
        pass(1_000)
        answered(port.seek(1, 30_000))
        repeat(4) {
            pass(1_000)
            assertEquals("after $it s", TvDoing.LOADING to 30_000L, told.last.doing to told.last.positionMs)
            answered(port.ask())
        }
        assertEquals(emptyList<Any>(), told.refused)
        room.refuses = { _, _ -> null }
        room.says = null
        until("the place") { told.last.doing == TvDoing.PLAYING && room.positionMs > 30_000 }
        pass(1_000)
        assertTrue("${told.last} but ${room.positionMs}", abs(told.last.positionMs!! - room.positionMs) < 10_000)
    }

    @Test
    fun `a song started again after a pause gave it up is played on by the TV's remote like any other`() {
        val room = connected()
        room.holds = setOf("Play")
        port.load(listOf(song(1, 60)), 0, play = true)
        until("the start") { room.asked.lastOrNull() == "Play" }
        answered(port.setPlaying(false))
        room.holds = emptySet()
        pass(2_000)
        port.setPlaying(true)
        until("the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
        pass(11_000)
        room.remote("Stop")
        until("the stop") { told.last.doing == TvDoing.PAUSED }
        room.remote("Play")
        until("the song put back") { told.last.doing == TvDoing.PLAYING }
        pass(5_000)
        assertTrue("silenced as a late start", room.aloud)
    }

    @Test
    fun `after a clear the TV is silent, and its remote can't bring the song back`() {
        val room = connected()
        playing(room, song(1, 60))
        answered(port.clear())
        assertEquals(false to TvReport(2, TvDoing.IDLE, null, null), room.aloud to told.last)
        pass(20_000)
        room.remote("Play")
        pass(5_000)
        assertFalse("a song that is gone", room.aloud)
        assertEquals(null to TvDoing.IDLE, told.last.uid to told.last.doing)
        assertFalse(told.last.theirs)
    }

    @Test
    fun `taken over by somebody else the TV is theirs, and left without a word to it`() {
        val room = connected()
        playing(room, song(1, 60), song(2))
        room.take()
        until("the takeover") { told.last.theirs }
        assertEquals(null, told.last.uid)
        val asked = room.asked.size
        port.leave(stop = false)
        pass(15_000)
        assertEquals("ended true", told.connection.last())
        assertEquals("told to it since", asked, room.asked.size)
        assertTrue("theirs plays on", room.aloud && room.title == "Kit's")
    }

    @Test
    fun `without an answer for 15 s the connection is broken, and the same TV found again tells how it stands`() {
        val room = connected()
        playing(room, song(1, 600), song(2))
        room.off = true
        pass(10_000)
        assertFalse("too soon", "broken" in told.connection)
        until("the break", withinMs = 50_000) { "broken" in told.connection }
        val refused = port.setPlaying(false)
        pass(20_000)
        assertEquals(listOf(Triple(refused, true, "not connected")), told.refused)
        room.off = false
        until("the return") { told.connection.last().endsWith("true") && told.reports.isNotEmpty() }
        assertEquals("connected Wren's room 127.0.0.1 true", told.connection.last())
        assertEquals(TvDoing.PLAYING to 1L, told.last.doing to told.last.uid)
        assertTrue("${told.last} but ${room.positionMs}", abs(told.last.positionMs!! - room.positionMs) < 20_000)
        assertEquals("sent once", listOf("Song 1"), room.heard)
    }

    @Test
    fun `a song that ended in a break is finished if it was short and near the song's end, any other stands paused, and none has a next one played`() {
        for ((how, from) in listOf("Wi-Fi off" to 12_000L, "off" to 12_000L, "off" to 0L, "stopped" to 0L)) {
            val room = connected()
            playing(room, song(1, 26), song(2), fromMs = from)
            if (how == "Wi-Fi off") room.wifi.value = false else room.off = true
            until("the break") { told.connection.last() == "broken" }
            if (how == "stopped") room.remote("Stop") else until("its end") { !room.aloud }
            room.off = false
            room.wifi.value = true
            until("the return") { told.connection.last().endsWith("true") && told.reports.isNotEmpty() }
            until("$how $from: the end told") { told.last.doing == if (how == "Wi-Fi off") TvDoing.IDLE else TvDoing.PAUSED }
            pass(5_000)
            assertEquals("$how $from", if (how == "Wi-Fi off") TvDoing.IDLE to TvIdle.FINISHED else TvDoing.PAUSED to null, told.last.doing to told.last.idle)
            if (how != "Wi-Fi off") assertTrue("${told.last}", told.last.positionMs!! in from + 1_000L..26_000L)
            assertEquals(1L to listOf("Song 1"), told.last.uid to room.heard)
            port.leave(stop = true)
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `the phone's Wi-Fi gone is a break at once, and back on it the TV is looked for`() {
        val room = connected()
        playing(room, song(1, 60))
        room.wifi.value = false
        until("the break") { told.connection.last() == "broken" }
        assertEquals(listOf("broken", false), listOf(told.connection.last(), told.near.last()))
        pass(5_000)
        assertEquals("broken", told.connection.last())
        room.wifi.value = true
        until("the return") { told.connection.last().endsWith("true") }
    }

    @Test
    fun `another TV picked ends the music on the one before first, and never are both aloud`() {
        val first = connected()
        val second = room()
        playing(first, song(1, 60))
        port.connect(second.device)
        assertEquals(listOf("ended true", "connecting Wren's room"), told.connection.takeLast(2))
        until("the connection") { told.connection.last().startsWith("connected") }
        port.load(listOf(song(2)), 0, play = true)
        until("the music") {
            assertFalse("both", first.aloud && second.aloud)
            second.aloud
        }
        assertFalse(first.aloud)
    }

    @Test
    fun `left, the TV falls silent and the end is told once, after the call`() {
        val room = connected()
        playing(room, song(1, 900))
        port.leave(stop = true)
        port.leave(stop = true)
        assertFalse("from inside", "ended true" in told.connection)
        val refused = port.ask()
        until("silence") { !room.aloud }
        pass(2_000)
        assertFalse(room.aloud)
        assertEquals(1, told.connection.count { it == "ended true" })
        assertEquals(listOf(refused), told.refused.map { it.first })
    }

    @Test
    fun `a TV that doesn't answer is given up, not asked for by anybody`() {
        val room = room()
        port.listen(told)
        val device = room.device
        room.off = true
        port.connect(device)
        until("the end") { told.connection.last().startsWith("ended") }
        assertEquals(listOf("connecting Wren's room", "ended false"), told.connection)
    }

    @Test
    fun `the volume is the TV's own, also when its remote changes it`() {
        val room = connected()
        until("the volume") { told.volumes.isNotEmpty() }
        assertEquals(listOf<Float?>(0.5f), told.volumes)
        port.setVolume(0.75f)
        until("the change") { told.volumes.last() == 0.75f }
        assertEquals(45, room.volume)
        assertEquals(listOf("cast: the TV's volume is 30 of 60", "cast: volume 45 sent, 45 heard, of 60"), logged.filter { "volume" in it })
        room.volume = 15
        until("the remote's change") { told.volumes.last() == 0.25f }
        // Less than a step of the TV's own.
        port.setVolume(0.243f)
        until("the smallest step") { room.volume == 14 }
    }

    @Test
    fun `a TV whose volume doesn't move, or that has none, is told as fixed once`() {
        val room = connected()
        until("the volume") { told.volumes.isNotEmpty() }
        room.ignores = setOf("SetVolume")
        port.setVolume(0.7f)
        until("the number it has") { told.volumes.size == 2 }
        port.setVolume(0.8f)
        until("the word of it") { null in told.volumes }
        port.setVolume(0.9f)
        pass(5_000)
        assertEquals(1 to null, told.volumes.count { it == null } to told.volumes.last())
        assertEquals("asked no more", 2, room.asked.count { it == "SetVolume" })
        port.leave(stop = true)
        pass(500)
        open.removeAt(0).close()
        told.volumes.clear()
        connected(room(volumes = false))
        until("the word of it") { told.volumes.isNotEmpty() }
        pass(7_000)
        assertEquals(listOf<Float?>(null), told.volumes)
    }

    @Test
    fun `that the TV let go of for a Camp has no volume isn't told of the next TV`() {
        val first = room(volumes = false).device
        val live = MutableStateFlow(true)
        val casting = TvCasting(
            TvParts(port) { _, _ -> MutableStateFlow(FakeTvSongs()) }, FakeSlot(0, SystemClock::elapsedRealtime, { 200_000 }), { MediaItem.Builder().setMediaId("${it.uid}").build() }, { false },
            {}, {}, live, flowOf(0), {}, scope, SystemClock::elapsedRealtime, tvLog { 0 },
        )
        casting.engine.load(listOf(Projected(1, app.lyrify.library.song("Songs/Paper Lantern.mp3"))), 0, 0)
        val states = mutableListOf<TvState>()
        scope.launch(Dispatchers.Unconfined) { casting.state.collect { states += it } }
        // The Camp is known by the time the TV is picked, so it is the connection that is given up.
        pass(100)
        port.connect(first)
        until("the Camp's turn") { (casting.state.value as? TvState.Phone)?.left == TvLeft.CAMP }
        pass(2_000)
        live.value = false
        val next = room().device
        port.connect(next)
        until("the next TV and its volume") { casting.state.value is TvState.On && casting.volume.value == 0.5f }
        assertEquals("said of the next TV", listOf<TvState>(TvState.On(next.name)), states.filterIsInstance<TvState.On>())
        casting.stop()
    }

    @Test
    fun `a TV that is slow to follow keeps its volume keys`() {
        val room = connected()
        until("the volume") { told.volumes.isNotEmpty() }
        room.volumeMs = 1_000
        for (volume in 31..35) {
            port.setVolume(volume / 60f)
            until("the new volume") { told.volumes.last() == volume / 60f }
        }
        port.setVolume(36 / 60f)
        pass(700)
        port.setVolume(34 / 60f)
        until("up and down at once") { room.volume == 34 && told.volumes.last() == 34 / 60f }
        assertFalse("taken as fixed", null in told.volumes)
    }

    @Test
    fun `two quick volume keys on a TV that needs 2 s to follow aren't taken for a fixed volume`() {
        val room = connected()
        until("the volume") { told.volumes.isNotEmpty() }
        room.volumeMs = 2_000
        port.setVolume(31 / 60f)
        pass(600)
        port.setVolume(32 / 60f)
        until("the new volume") { told.volumes.last() == 32 / 60f }
        pass(6_000)
        assertEquals(32 to false, room.volume to (null in told.volumes))
        assertEquals("one line for keys pressed in one go", listOf("cast: volume 32 sent, 32 heard, of 60"), logged.filter { "sent" in it })
    }

    @Test
    fun `why a TV tells no volume is in the log, each reason once a pick, and a number it tells later counts`() {
        val room = room()
        for (pick in 1..2) {
            var code = 501
            room.refuses = { action, _ -> code.takeIf { action == "GetVolume" } }
            connected(room)
            fun reasons() = logged.filter { "tells no volume" in it }
            until("the reason") { reasons().size == 2 * pick - 1 }
            code = 402
            until("the other reason") { reasons().size == 2 * pick }
            code = 501
            pass(12_000)
            assertEquals(List(pick) { listOf(501, 402) }.flatten().map { "cast: the TV tells no volume, DLNA_REFUSED $it" }, reasons())
            room.refuses = { _, _ -> null }
            until("the volume") { told.volumes == List<Float?>(pick) { 0.5f } }
            port.leave(stop = true)
            until("the end") { told.connection.last() == "ended true" }
        }
    }

    @Test
    fun `a TV that first gives no answer to how loud it is and then refuses to say has both in the log, each once`() {
        val room = room()
        room.holds = setOf("GetVolume")
        connected(room)
        fun reasons() = logged.filter { "tells no volume" in it }
        until("no answer") { reasons().size == 1 }
        room.refuses = { action, _ -> 501.takeIf { action == "GetVolume" } }
        room.holds = emptySet()
        until("the refusal") { reasons().size == 2 }
        pass(12_000)
        assertEquals(listOf("SocketTimeoutException", "REFUSED 501").map { "cast: the TV tells no volume, DLNA_$it" }, reasons())
    }

    @Test
    fun `a volume key without an answer gives the phone its number back, and a look the one the TV went to after all`() {
        val room = connected()
        until("the volume") { told.volumes.isNotEmpty() }
        room.holds = setOf("SetVolume")
        port.setVolume(0.75f)
        until("the number before") { told.volumes.size == 2 }
        assertEquals(listOf<Float?>(0.5f, 0.5f), told.volumes)
        assertEquals("cast: volume 45 sent, none heard, of 60", logged.last { "sent" in it })
        room.holds = emptySet()
        until("the TV's own") { told.volumes.last() == 0.75f }
    }

    @Test
    fun `a TV that refuses two volume keys is told as fixed once, and isn't asked first whether it moved`() {
        val room = connected()
        until("the volume") { told.volumes.isNotEmpty() }
        room.refuses = { action, _ -> 501.takeIf { action == "SetVolume" } }
        port.setVolume(31 / 60f)
        until("the number it has") { told.volumes.size == 2 }
        port.setVolume(32 / 60f)
        until("the word of it") { told.volumes.size == 3 }
        port.setVolume(33 / 60f)
        pass(6_000)
        assertEquals(listOf(0.5f, 0.5f, null), told.volumes)
        assertEquals(listOf(31, 32).map { "cast: volume $it sent, none heard, of 60" }, logged.filter { "sent" in it })
    }

    @Test
    fun `a volume that stands for 3 s after the last of two keys is told as fixed once, and moved by the TV's remote it stays so`() {
        val room = connected()
        until("the volume") { told.volumes.isNotEmpty() }
        room.ignores = setOf("SetVolume")
        for (volume in 31..33) {
            port.setVolume(volume / 60f)
            pass(if (volume == 31) 600 else 2_500)
            assertFalse("$volume: too soon", null in told.volumes)
        }
        until("the word of it", withinMs = 5_000) { null in told.volumes }
        val asked = room.asked.size
        room.volume = 10
        pass(12_000)
        port.setVolume(0.9f)
        pass(6_000)
        assertEquals(listOf(1, asked) to null, listOf(told.volumes.count { it == null }, room.asked.size) to told.volumes.last())
    }

    @Test
    fun `a volume that follows only after 6 s is taken as fixed till it does, and then the keys work again`() {
        val room = connected()
        until("the volume") { told.volumes.isNotEmpty() }
        room.volumeMs = 6_000
        port.setVolume(31 / 60f)
        pass(600)
        port.setVolume(32 / 60f)
        until("the word of it") { null in told.volumes }
        until("the volume it went to") { told.volumes.last() == 32 / 60f }
        port.setVolume(40 / 60f)
        until("the key after that") { told.volumes.last() == 40 / 60f }
        assertEquals("fixed", 1, told.volumes.count { it == null })
    }

    @Test
    fun `a muted TV counts as volume 0, a key above 0 takes the mute off, and nothing else does`() {
        val room = room(mute = MUTE)
        room.muted = true
        connected(room)
        until("the volume") { told.volumes.isNotEmpty() }
        pass(6_000)
        assertEquals("sent as it connects", listOf<Float?>(0f) to emptyList<String>(), told.volumes to room.asked)
        assertTrue("never asked", room.muteLooks.get() > 0)
        port.setVolume(0f)
        until("volume 0") { room.volume == 0 }
        pass(6_000)
        assertEquals("by volume 0", listOf("SetVolume") to true, room.asked to room.muted)
        port.setVolume(3 / 60f)
        until("the sound") { told.volumes.last() == 3 / 60f }
        assertEquals("the volume first, so that it doesn't start loud", listOf("SetVolume", "SetVolume", "SetMute"), room.asked)
        assertEquals(false to 3, room.muted to room.volume)
        port.setVolume(4 / 60f)
        until("the next key") { told.volumes.last() == 4 / 60f }
        assertEquals("with the sound on", 1, room.asked.count { it == "SetMute" })
        room.muted = true
        until("the remote's mute") { told.volumes.last() == 0f }
        room.muted = false
        until("its end") { told.volumes.last() == 4 / 60f }
        assertEquals(listOf(true, false).map { "cast: the TV's mute is $it" }, logged.filter { "mute is" in it }.takeLast(2))
    }

    @Test
    fun `a TV's yes and no to whether it is muted are read in all of UPnP's words, and any other counts as not known`() {
        val room = room(mute = MUTE)
        connected(room)
        until("the volume") { told.volumes.isNotEmpty() }
        for ((yes, no) in listOf("1" to "0", "true" to "false", "yes" to "no", "True" to " FALSE ")) {
            room.mutedAs = { yes }
            until(yes) { told.volumes.last() == 0f }
            room.mutedAs = { no }
            until(no) { told.volumes.last() == 0.5f }
        }
        for (word in listOf("", "2", "-1", "on", "NOT_IMPLEMENTED")) {
            port.leave(stop = true)
            until("the end") { told.connection.last() == "ended true" }
            told.volumes.clear()
            room.mutedAs = { word }
            connected(room)
            until("the volume") { told.volumes.isNotEmpty() }
            assertEquals("'$word'", listOf<Float?>(0.5f), told.volumes)
        }
        assertEquals(5, logged.count { it == "cast: the TV tells no mute, DLNA_NO_XML" })
    }

    @Test
    fun `a TV that doesn't say that it knows of a mute is asked nothing of it and told nothing`() {
        for (mute in listOf(emptySet(), setOf("SetMute"), null)) {
            val room = room(mute = mute)
            room.muted = true
            connected(room)
            until("the volume") { told.volumes.isNotEmpty() }
            port.setVolume(0.75f)
            until("the change") { told.volumes.last() == 0.75f }
            pass(12_000)
            assertEquals("$mute: asked", 0, room.muteLooks.get())
            assertEquals("$mute", listOf(0.5f, 0.75f) to listOf("SetVolume"), told.volumes to room.asked)
            port.leave(stop = true)
            pass(500)
            told.volumes.clear()
            open.clear()
            room.close()
        }
    }

    @Test
    fun `a TV that refuses to say whether it is muted is asked once a connection, one with no answer or an unclear one twice, and again after a break`() {
        for ((fails, asked) in listOf("REFUSED 501" to 1, "SocketTimeoutException" to 2, "NO_XML" to 2)) {
            val room = room(mute = MUTE)
            room.muted = true
            when (fails) {
                "REFUSED 501" -> room.refuses = { action, _ -> 501.takeIf { action == "GetMute" } }
                "NO_XML" -> room.mutedAs = { "?" }
                else -> room.holds = setOf("GetMute")
            }
            connected(room)
            until("the volume") { told.volumes.isNotEmpty() }
            port.setVolume(0.75f)
            until("the change") { told.volumes.last() == 0.75f }
            until("$fails: the last one given up") { room.muteLooks.get() >= asked && !room.waitedFor }
            pass(12_000)
            assertEquals("$fails: asked", asked, room.muteLooks.get())
            assertEquals(fails, listOf(0.5f, 0.75f) to listOf("SetVolume"), told.volumes to room.asked)
            room.off = true
            until("the break") { told.connection.last() == "broken" }
            room.refuses = { _, _ -> null }
            room.holds = emptySet()
            room.mutedAs = { if (it) "1" else "0" }
            room.off = false
            until("the return") { told.connection.last().endsWith("true") }
            until("the mute") { told.volumes.last() == 0f }
            port.leave(stop = true)
            pass(500)
            told.volumes.clear()
            open.clear()
            room.close()
        }
        assertEquals("each once a pick", listOf("REFUSED 501", "SocketTimeoutException", "NO_XML").map { "cast: the TV tells no mute, DLNA_$it" }, logged.filter { "no mute" in it })
    }

    @Test
    fun `one lost or unclear answer to whether it is muted changes nothing, and the TV is asked again`() {
        for (fails in listOf("SocketTimeoutException", "NO_XML")) {
            val room = room(mute = MUTE)
            room.muted = true
            connected(room)
            until("the mute") { told.volumes == listOf<Float?>(0f) }
            if (fails == "NO_XML") room.mutedAs = { "?" } else room.holds = setOf("GetMute")
            until("the lost answer") { "cast: the TV tells no mute, DLNA_$fails" in logged }
            room.mutedAs = { if (it) "1" else "0" }
            room.holds = emptySet()
            val asked = room.muteLooks.get()
            pass(12_000)
            assertEquals(fails, listOf<Float?>(0f), told.volumes)
            assertTrue("$fails: not asked again", room.muteLooks.get() > asked)
            port.setVolume(33 / 60f)
            until("$fails: the sound by a key") { told.volumes.last() == 33 / 60f && !room.muted }
            port.leave(stop = true)
            pass(500)
            told.volumes.clear()
            open.clear()
            room.close()
        }
    }

    // TEST CHANGED: its last word no longer counts on the phone.
    @Test
    fun `once a TV no longer says whether it is muted its number counts again, and the first key above 0 ends the mute it told last`() {
        for ((fails, asks, ends) in listOf(Triple("REFUSED 501", 1, true), Triple("SocketTimeoutException", 2, true), Triple("REFUSED 501", 1, false))) {
            val room = room(mute = MUTE)
            room.muted = true
            connected(room)
            until("the mute") { told.volumes == listOf<Float?>(0f) }
            val asked = room.muteLooks.get()
            if (fails == "REFUSED 501") room.refuses = { action, _ -> 501.takeIf { action == "GetMute" || action == "SetMute" && !ends } } else room.holds = setOf("GetMute")
            until("$fails: its number") { told.volumes.last() == 0.5f }
            pass(12_000)
            assertEquals("$fails: asked", asked + asks, room.muteLooks.get())
            assertEquals(fails, listOf<Float?>(0f, 0.5f) to emptyList<String>(), told.volumes to room.asked)
            room.volume = 40
            until("$fails: its remote") { told.volumes.last() == 40 / 60f }
            port.setVolume(0f)
            until("$fails: volume 0") { told.volumes.last() == 0f && room.volume == 0 }
            pass(1_000)
            for (volume in 42..43) {
                port.setVolume(volume / 60f)
                until("$fails: key $volume") { told.volumes.last() == volume / 60f && room.volume == volume }
                pass(1_000)
            }
            assertEquals("$fails, ends $ends: by the first key above 0, once", listOf("SetVolume", "SetVolume", "SetMute", "SetVolume") to !ends, room.asked to room.muted)
            port.leave(stop = true)
            pass(500)
            told.volumes.clear()
            open.clear()
            room.close()
        }
    }

    @Test
    fun `a break doesn't bring back a mute that the TV no longer tells`() {
        val room = room(mute = MUTE)
        room.muted = true
        connected(room)
        until("the mute") { told.volumes == listOf<Float?>(0f) }
        room.refuses = { action, _ -> 501.takeIf { action == "GetMute" } }
        until("its number") { told.volumes.last() == 0.5f }
        room.off = true
        until("the break") { told.connection.last() == "broken" }
        room.off = false
        until("the return") { told.connection.last().endsWith("true") }
        pass(12_000)
        assertEquals("${told.volumes}", listOf<Float?>(0f), told.volumes.filter { it != 0.5f })
    }

    @Test
    fun `a mute that a key didn't end, pressed as the TV fails to tell of it, doesn't stay on the phone`() {
        val room = room(mute = MUTE)
        room.muted = true
        connected(room)
        until("the mute") { told.volumes == listOf<Float?>(0f) }
        room.refuses = { action, _ -> 501.takeIf { action == "SetMute" } }
        room.mutedAs = { "?" }
        until("the first failure") { logged.any { "no mute" in it } }
        room.holds = setOf("GetMute")
        val asked = room.muteLooks.get()
        until("the next question") { room.muteLooks.get() > asked }
        port.setVolume(33 / 60f)
        until("the key") { told.volumes == listOf<Float?>(0f, 0f) }
        room.holds = emptySet()
        until("the number") { told.volumes.last() == 33 / 60f }
    }

    @Test
    fun `a key on a muted TV that refuses a new volume ends the mute all the same, and the second one tells that the volume is fixed`() {
        for (ends in listOf(true, false)) {
            val room = room(mute = MUTE)
            room.muted = true
            room.refuses = { action, _ -> 501.takeIf { action == "SetVolume" || action == "SetMute" && !ends } }
            connected(room)
            until("the mute") { told.volumes.isNotEmpty() }
            port.setVolume(3 / 60f)
            until("the first key") { told.volumes.size == 2 }
            assertEquals("ends $ends", if (ends) 0.5f to false else 0f to true, told.volumes.last() to room.muted)
            port.setVolume(33 / 60f)
            until("the second key") { told.volumes.size == 3 }
            assertEquals("ends $ends: fixed", null, told.volumes.last())
            port.leave(stop = true)
            pass(500)
            told.volumes.clear()
            open.clear()
            room.close()
        }
    }

    @Test
    fun `a number read before a slow answer to the mute doesn't undo what a key did meanwhile`() {
        val room = room(mute = MUTE)
        connected(room)
        until("the volume") { told.volumes.isNotEmpty() }
        room.holds = setOf("GetMute")
        val asked = room.muteLooks.get()
        until("the question") { room.muteLooks.get() > asked }
        port.setVolume(33 / 60f)
        until("the key") { told.volumes.last() == 33 / 60f }
        room.holds = emptySet()
        until("the answer") { !room.waitedFor }
        pass(12_000)
        assertEquals(listOf<Float?>(0.5f, 33 / 60f), told.volumes)
    }

    @Test
    fun `a key above 0 on a muted TV with few steps of its own ends above 0`() {
        val room = room(loudest = 10, mute = MUTE)
        room.volume = 1
        room.muted = true
        connected(room)
        until("the mute") { told.volumes.isNotEmpty() }
        port.setVolume(1 / 20f)
        until("the sound") { !room.muted }
        pass(2_000)
        assertEquals(1 to 0.1f, room.volume to told.volumes.last())
    }

    // TEST CHANGED: the TV says 0 while it is muted, or its number.
    @Test
    fun `a TV that refuses to end its mute follows the volume, stays at 0 on the phone and isn't taken as fixed`() {
        for ((mute, zeroes) in listOf(MUTE, setOf("GetMute")).flatMap { listOf(it to true, it to false) }) {
            val room = room(mute = mute)
            room.muted = true
            room.zeroes = zeroes
            room.refuses = { action, _ -> 501.takeIf { action == "SetMute" } }
            connected(room)
            until("the volume") { told.volumes.isNotEmpty() }
            for (volume in 3..5) {
                port.setVolume(volume / 60f)
                until("key $volume") { told.volumes.size == volume - 1 }
                assertEquals("$mute", volume, room.volume)
            }
            pass(6_000)
            assertEquals("$mute, says 0 $zeroes", List<Float?>(4) { 0f }, told.volumes)
            assertEquals("$mute: once a key", if ("SetMute" in mute) 3 else 0, room.asked.count { it == "SetMute" })
            room.muted = false
            until("its remote") { told.volumes.last() == 5 / 60f }
            port.leave(stop = true)
            pass(500)
            told.volumes.clear()
            open.clear()
            room.close()
        }
    }

    @Test
    fun `a mute that comes and goes, by a key or by the TV's remote, is no proof that the volume follows`() {
        for (zeroes in listOf(true, false)) {
            val room = room(mute = MUTE)
            room.zeroes = zeroes
            connected(room)
            until("the volume") { told.volumes.isNotEmpty() }
            room.ignores = setOf("SetVolume")
            port.setVolume(0.7f)
            until("the number it has") { told.volumes.size == 2 }
            room.muted = true
            until("the mute") { told.volumes.last() == 0f }
            // The sound comes back by this key, at the loudness of before.
            port.setVolume(0.8f)
            until("the sound") { !room.muted }
            pass(6_000)
            assertEquals("says 0 $zeroes: the second key not followed", listOf(0.5f, 0.5f, 0f, null), told.volumes)
            for (muted in listOf(true, false)) {
                room.muted = muted
                pass(12_000)
                assertEquals("says 0 $zeroes: fixed, muted $muted", listOf(0.5f, 0.5f, 0f, null), told.volumes)
            }
            port.leave(stop = true)
            pass(500)
            told.volumes.clear()
            open.clear()
            room.close()
        }
    }

    @Test
    fun `two quick keys on a muted TV whose volume stands are two keys not followed`() {
        val room = room(mute = MUTE)
        room.muted = true
        room.zeroes = true
        connected(room)
        until("the volume") { told.volumes.isNotEmpty() }
        room.ignores = setOf("SetVolume")
        port.setVolume(0.7f)
        // The phone has read the answer, but not the number yet.
        until("the sound") { logged.any { it.startsWith("cast: SetMute done") } }
        port.setVolume(0.8f)
        until("the word of it") { told.volumes.size == 2 }
        assertEquals(listOf(0f, null), told.volumes)
    }

    @Test
    fun `a TV left while it gives no answer throws nothing, and the next one gets its turn`() {
        val first = connected()
        val second = room()
        playing(first, song(1, 60))
        first.off = true
        port.load(listOf(song(2)), 0, play = true)
        pass(2_500)
        port.leave(stop = true)
        pass(1_000)
        // One way to both: the second is asked where it is.
        port.connect(second.device)
        until("the next TV") { told.connection.last().startsWith("connected") }
        port.load(listOf(song(3)), 0, play = true)
        until("the music there") { second.aloud }
    }

    @Test
    fun `picked with the music paused, a TV goes on with somebody else's, unless Play is pressed, and leaving doesn't stop it`() {
        for (names in listOf(true, false)) {
            val room = room()
            room.names = names
            room.take()
            connected(room)
            answered(port.load(listOf(song(1, 60)), 5_000, play = false))
            pass(15_000)
            assertEquals("names $names", TvReport(told.last.answered, TvDoing.PAUSED, 1, 5_000, 60_000), told.last)
            assertFalse("names $names: thrown off", told.reports.any { it.theirs })
            port.leave(stop = true)
            until("the end") { told.connection.last() == "ended true" }
            pass(6_000)
            assertEquals("names $names: told to it", true to emptyList<String>(), room.aloud to room.asked)

            connected(room)
            playing(room, song(1, 60))
            assertEquals("Song 1", room.title)
            port.leave(stop = true)
            until("silence") { !room.aloud }
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `a jump and a pause soon after it, both while the song loads, leave it paused at the new place`() {
        for (apartMs in listOf(0L, 100L)) {
            val room = connected()
            room.holds = setOf("Play")
            port.load(listOf(song(1, 60)), 0, play = true)
            until("the start") { room.asked.lastOrNull() == "Play" }
            port.seek(1, 30_000)
            // The jump waits for the start by then, and is made only once the pause is answered.
            pass(apartMs)
            answered(port.setPlaying(false))
            until("the place, $apartMs ms apart") { told.last.positionMs == 30_000L }
            assertEquals(TvDoing.PAUSED, told.last.doing)
            room.holds = emptySet()
            port.setPlaying(true)
            until("the music") { room.aloud && told.last.doing == TvDoing.PLAYING }
            assertTrue("${room.positionMs}", room.positionMs >= 30_000)
            port.leave(stop = true)
            until("silence") { !room.aloud }
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `paused near a song's end, on a TV that does so late or only says it did, no next song begins`() {
        for (late in listOf(true, false)) {
            val room = connected()
            playing(room, song(1, 20), song(2))
            until("the end near") { room.positionMs >= 16_500 }
            if (late) room.holds = setOf("Pause") else room.ignores = setOf("Pause")
            val call = port.setPlaying(false)
            // Longer than KJB waits for the answer, and past the song's end.
            pass(8_000)
            room.holds = emptySet()
            answered(call)
            pass(20_000)
            assertEquals("late $late", listOf("Song 1") to false, room.heard to room.aloud)
            assertEquals("late $late", TvDoing.PAUSED to 1L, told.last.doing to told.last.uid)
            port.leave(stop = true)
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `a song picked right after a clear isn't stopped by the Stop of that, which the TV carries out late`() {
        for (loading in listOf(false, true)) {
            val room = connected()
            if (loading) {
                room.holds = setOf("SetAVTransportURI")
                port.load(listOf(song(1, 60)), 0, play = true)
                until("the address at the TV") { room.asked.lastOrNull() == "SetAVTransportURI" }
            } else {
                playing(room, song(1, 60))
            }
            room.asked.clear()
            room.slow = "Stop"
            port.clear()
            until("the Stop at the TV") { room.asked.lastOrNull() == "Stop" }
            room.holds = emptySet()
            port.load(listOf(song(2, 60)), 0, play = true)
            until("loading $loading: the new song") { room.aloud && room.title == "Song 2" && told.last.doing == TvDoing.PLAYING }
            pass(8_000)
            assertEquals("loading $loading", true to TvDoing.PLAYING, room.aloud to told.last.doing)
            assertEquals(if (loading) listOf("Song 2") else listOf("Song 1", "Song 2"), room.heard)
            port.leave(stop = true)
            until("silence") { !room.aloud }
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `a new song waits a while for the TV's answer to the pause before it, which doesn't pause that one, but not for ever`() {
        for (answers in listOf(true, false)) {
            val room = connected()
            playing(room, song(1, 60))
            room.holds = setOf("Pause")
            port.setPlaying(false)
            until("the pause at the TV") { room.asked.last() == "Pause" }
            port.load(listOf(song(2, 60)), 0, play = true)
            if (answers) {
                pass(3_000)
                room.holds = emptySet()
            }
            until("answers $answers: the new song", withinMs = 20_000) { room.aloud && room.title == "Song 2" && told.last.doing == TvDoing.PLAYING }
            pass(5_000)
            assertEquals("answers $answers", true to TvDoing.PLAYING, room.aloud to told.last.doing)
            if (!answers) {
                // Carried out only now it looks like the remote's, and is told as that.
                room.holds = emptySet()
                until("the pause so late") { !room.aloud && told.last.doing == TvDoing.PAUSED }
                port.setPlaying(true)
                until("Play") { room.aloud && told.last.doing == TvDoing.PLAYING }
                assertEquals(listOf("Song 1", "Song 2"), room.heard)
            }
            port.leave(stop = true)
            until("silence") { !room.aloud }
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `paused or cleared while the TV is still silenced for the next song, that one is never sent`() {
        for (clear in listOf(false, true)) {
            val room = connected()
            playing(room, song(1, 60))
            room.holds = setOf("Stop")
            port.load(listOf(song(2, 60)), 0, play = true)
            until("the silencing") { room.asked.last() == "Stop" }
            val call = if (clear) port.clear() else port.setPlaying(false)
            pass(500)
            room.holds = emptySet()
            answered(call)
            pass(10_000)
            assertEquals("clear $clear", listOf("Song 1") to false, room.heard to room.aloud)
            assertEquals("clear $clear", 1, room.asked.count { it == "SetAVTransportURI" })
            port.leave(stop = true)
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `paused or cleared just as the TV has taken the song, one that refuses that at first is silent all the same`() {
        for (clear in listOf(false, true)) {
            val room = connected()
            var stops = 0
            var asked = 0L
            told.reporting = {
                if (asked == 0L && room.asked.lastOrNull() == "Play") {
                    room.refuses = { action, _ -> if (action == "Pause") 501 else 701.takeIf { action == "Stop" && ++stops == 1 } }
                    asked = if (clear) port.clear() else port.setPlaying(false)
                }
            }
            port.load(listOf(song(1, 60)), 0, play = true)
            until("the start") { asked != 0L }
            answered(asked)
            assertFalse("clear $clear: said to be silent", room.aloud)
            pass(10_000)
            assertFalse("clear $clear: aloud after it", room.aloud)
            assertEquals(if (clear) TvDoing.IDLE to null else TvDoing.PAUSED to 1L, told.last.doing to told.last.uid)
            told.reporting = {}
            port.leave(stop = true)
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `a song whose place another one took, handed over paused, is silenced when the TV begins it late`() {
        val room = connected()
        room.holds = setOf("Play")
        port.load(listOf(song(1, 900)), 0, play = true)
        until("the first at the TV") { room.asked.lastOrNull() == "Play" }
        answered(port.load(listOf(song(2, 60)), 0, play = false))
        val calls = room.calls.get()
        pass(20_000)
        assertTrue("looked at like a TV that plays: ${room.calls.get() - calls}", room.calls.get() - calls > 22)
        room.holds = emptySet()
        until("the late yes") { room.heard.isNotEmpty() }
        until("silence") { !room.aloud }
        pass(10_000)
        assertEquals(false to listOf("Song 1"), room.aloud to room.heard)
        assertEquals(TvDoing.PAUSED to 2L, told.last.doing to told.last.uid)
    }

    @Test
    fun `a TV that is left goes on being told to be silent for 15 s, but another one picked waits for 5 at most`() {
        for ((other, silent) in listOf(false to true, true to true, true to false)) {
            val room = connected()
            playing(room, song(1, 120))
            room.refuses = { action, _ -> 701.takeIf { action == "Stop" } }
            val from = SystemClock.elapsedRealtime()
            if (other) {
                val next = room()
                port.connect(next.device)
                if (silent) {
                    pass(3_000)
                    assertTrue("before the first is silent", room.aloud && told.connection.last().startsWith("connecting"))
                    room.refuses = { _, _ -> null }
                }
                until("the other TV") { told.connection.last().startsWith("connected") }
                assertTrue("silent $silent: ${SystemClock.elapsedRealtime() - from}", SystemClock.elapsedRealtime() - from < 8_000)
                assertEquals("the first one", !silent, room.aloud)
                port.leave(stop = true)
            } else {
                port.leave(stop = true)
                pass(8_000)
                assertTrue(room.aloud)
                room.refuses = { _, _ -> null }
                until("silence", withinMs = 6_000) { !room.aloud }
            }
            assertTrue("${SystemClock.elapsedRealtime() - from}", SystemClock.elapsedRealtime() - from < 15_000)
            until("the end") { told.connection.last() == "ended true" }
            pass(1_000)
            open.toList().forEach(RoomTv::close)
            open.clear()
        }
    }

    @Test
    fun `the TV picked by hand in a break goes on with the song, and one that gives no answer then is looked for`() {
        for (answers in listOf(true, false)) {
            val room = connected()
            playing(room, song(1, 600))
            // Off the Wi-Fi nobody looks for it.
            room.wifi.value = false
            until("the break") { told.connection.last() == "broken" }
            room.off = !answers
            pass(3_000)
            assertEquals("broken", told.connection.last())
            port.connect(room.device)
            if (!answers) {
                pass(3_000)
                room.off = false
                room.wifi.value = true
            }
            until("answers $answers: the return") { told.connection.last().endsWith("true") && told.reports.isNotEmpty() }
            assertEquals(listOf("broken", "connected Wren's room 127.0.0.1 true"), told.connection.takeLast(2))
            until("the music") { told.last.doing == TvDoing.PLAYING }
            assertEquals("one start", listOf("Song 1") to 1L, room.heard to told.last.uid)
            port.leave(stop = true)
            until("silence") { !room.aloud }
            pass(500)
            open.remove(room)
            room.close()
        }
    }

    @Test
    fun `the TV back at another address of its own gets the song anew from its place, the old one nothing`() {
        val before = connected(room(id = "uuid:one"))
        playing(before, song(1, 600), song(2), fromMs = 60_000)
        before.off = true
        until("the break") { told.connection.last() == "broken" }
        val after = room(id = "uuid:one")
        open.reverse()
        val asked = before.asked.size
        var early = 0
        told.reporting = { if (it.doing == TvDoing.PLAYING && !after.aloud) early++ }
        // It plays from its start for a moment, till the jump.
        until("the music there, at its place") { after.aloud && after.positionMs >= 60_000 && told.last.doing == TvDoing.PLAYING }
        assertEquals("told as playing before it sounds", 0, early)
        assertEquals("connected Wren's room 127.0.0.1 true", told.connection.last())
        assertTrue("${after.positionMs}", after.positionMs in 60_000L..120_000L)
        assertEquals(listOf("Song 1") to asked, after.heard to before.asked.size)
    }

    @Test
    fun `nothing is asked of the TV once the service is gone`() {
        val room = connected()
        pass(3_000)
        scope.cancel()
        pass(1_000)
        val calls = room.calls.get()
        pass(10_000)
        assertEquals(calls, room.calls.get())
    }

    @Test
    fun `the next song of the queue is told as one that waits till it plays, so that a pause and the screen don't take it for a stop`() {
        val room = connected()
        port.load(listOf(song(1, 6), song(2, 60)), 0, play = true)
        until("the second") { told.last.uid == 2L && told.last.doing == TvDoing.PLAYING }
        assertEquals(listOf(TvDoing.PAUSED to true, TvDoing.PLAYING to true), told.reports.filter { it.uid == 2L }.map { it.doing to it.willPlay }.distinct())
        room.remote("Pause")
        until("a real pause") { told.last.doing == TvDoing.PAUSED && !told.last.willPlay }
    }

    @Test
    fun `a TV that needs 4 s for each answer isn't asked faster than it answers, and a jump and a pause wait for one look at most`() {
        val room = connected()
        playing(room, song(1, 900))
        // Slow, but in time: after 5 s DlnaPlayer takes it for no answer.
        room.answerMs = 4_000
        var asked = 0L
        fun ask(times: Int) = repeat(times) {
            asked = port.ask()
            pass(5_000)
        }
        ask(18)
        until("the answer to the last one", withinMs = 40_000) { told.reports.any { it.answered >= asked } }
        for ((word, command) in listOf("Seek" to { port.seek(1, 600_000) }, "Pause" to { port.setPlaying(false) })) {
            repeat(2) {
                val looks = room.looks.get()
                until("a look") { room.looks.get() > looks }
                port.ask()
            }
            // Well into the second look: by now two more wait, the one just asked for and the TV's next own one.
            pass(6_000)
            val looks = room.looks.get()
            room.asked.clear()
            val call = command()
            until("the $word at the TV") { word in room.asked }
            assertEquals("looks before the $word", looks, room.looks.get())
            answered(call)
        }
        assertEquals(TvDoing.PAUSED, told.last.doing)
        assertTrue("${told.last}", told.last.positionMs!! >= 600_000)
    }

    @Test
    fun `a TV that needs 300 ms for each answer jumps, pauses, follows the volume keys and goes on to the next song like any other`() {
        val room = room()
        room.answerMs = 300
        connected(room)
        playing(room, song(1, 900), song(2, 60))
        answered(port.seek(1, 600_000))
        until("the place") { room.positionMs > 602_000 }
        // A place that goes on as the song does is no news: the phone tells it when it is asked.
        answered(port.ask())
        assertTrue("${told.last} but ${room.positionMs}", abs(told.last.positionMs!! - room.positionMs) < 3_000)
        port.setVolume(31 / 60f)
        until("the first key") { room.volume == 31 }
        port.setVolume(32 / 60f)
        answered(port.setPlaying(false))
        assertEquals("PAUSED_PLAYBACK" to TvDoing.PAUSED, room.stands to told.last.doing)
        val at = room.positionMs
        pass(5_000)
        assertEquals("aloud by itself", at, room.positionMs)
        assertEquals(32 to 32 / 60f, room.volume to told.volumes.last())
        port.setPlaying(true)
        until("the music again") { room.aloud && told.last.doing == TvDoing.PLAYING }
        room.skip(890_000)
        until("the next song") { room.aloud && told.last.uid == 2L && told.last.doing == TvDoing.PLAYING }
        assertEquals(listOf("Song 1", "Song 2"), room.heard)
        assertEquals("told as failed, refused or fixed", emptyList<Any?>(), told.failed + told.refused + told.volumes.filter { it == null })
    }

    @Test
    fun `the log has no name, title or address`() {
        val room = connected()
        playing(room, song(1, 60))
        port.leave(stop = true)
        pass(1_000)
        assertTrue("$logged", logged.size > 5 && logged.all { it.startsWith("cast: ") })
        assertTrue("$logged", logged.none { line -> listOf("Wren", "Song", "127.0", "http", "random").any { it in line } })
    }

    /** Steps in a row at whose end a word was still on its way. */
    private var overdue = 0

    /** [ms] of the looper's time, a [step] at a time; after each it waits while a word is on its way, or on a busy machine it would run ahead of the answers. */
    private fun pass(ms: Long, step: Long = 100) {
        var left = ms
        while (left > 0) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(minOf(left, step)))
            left -= step
            var rounds = 0
            while (rounds++ < 3 || rounds < 500 && open.any(RoomTv::busy)) {
                Thread.sleep(2)
                shadowOf(Looper.getMainLooper()).idle()
            }
            overdue = if (rounds < 500) 0 else overdue + 1
            assertTrue("a word on its way for too long", overdue < 3)
        }
    }

    /** 20 s of real time; [withinMs] of the looper's only where the time itself is what the test asks. */
    private fun until(what: String, withinMs: Long = Long.MAX_VALUE, done: () -> Boolean) {
        val until = System.nanoTime() + 20_000_000_000
        val from = SystemClock.elapsedRealtime()
        while (!done() && System.nanoTime() < until && SystemClock.elapsedRealtime() - from < withinMs) pass(100)
        assertTrue("waited ${SystemClock.elapsedRealtime() - from} ms for $what: ${told.connection}, ${told.reports.lastOrNull()}, $logged", done())
    }

    private class Told : TvEvents {
        val near = mutableListOf<Boolean>()
        val connection = mutableListOf<String>()
        val reports = mutableListOf<TvReport>()
        val failed = mutableListOf<Triple<Long?, Long?, String?>>()
        val refused = mutableListOf<Triple<Long, Boolean, String?>>()
        val volumes = mutableListOf<Float?>()
        var reporting: (TvReport) -> Unit = {}
        val last: TvReport get() = reports.last()

        override fun onNear(near: Boolean) {
            this.near += near
        }

        override fun onConnecting(name: String?) {
            connection += "connecting $name"
        }

        override fun onConnected(name: String?, address: Inet4Address?, back: Boolean) {
            connection += "connected $name ${address?.hostAddress} $back"
            reports.clear()
        }

        override fun onBroken() {
            connection += "broken"
        }

        override fun onEnded(asked: Boolean) {
            connection += "ended $asked"
        }

        override fun onReport(report: TvReport) {
            reports += report
            reporting(report)
        }

        override fun onFailed(uid: Long?, call: Long?, code: String?) {
            failed += Triple(uid, call, code)
        }

        override fun onRefused(call: Long, unchanged: Boolean, code: String?) {
            refused += Triple(call, unchanged, code)
        }

        override fun onVolume(volume: Float?) {
            volumes += volume
        }
    }

    private companion object {
        val MUTE = setOf("GetMute", "SetMute")
    }
}

package app.lyrify.cast

import androidx.activity.ComponentActivity
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastReasonCodes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import app.lyrify.overnight.AiRunLog

/**
 * [GoogleTv] keeps [TvPort]'s promises over a stand-in for Google's library: which report answers which call, what the TV's
 * states mean, one connection from its start to its end, and the tap that starts it all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GoogleTvCallsTest {
    private val tv = FakeCast()
    private val told = Told()
    private var now = 0L
    private val logged = mutableListOf<String>()
    private val port = GoogleTv(tv, { now }, logged::add).also { it.listen(told) }

    /** Each line GoogleTv writes is one the log in Settings knows. */
    @After
    fun known() {
        assertEquals("Google's TV never waits with a song", emptyList<TvReport>(), told.reports.filter { it.doing == TvDoing.PAUSED && it.willPlay })
        val file = File.createTempFile("google", ".log")
        val log = TvLog(AiRunLog(file, { 0 }), "", CoroutineScope(Dispatchers.Unconfined)) { 0 }
        logged.forEach(log::google)
        assertEquals("$logged", emptyList<String>(), log.text().lines().filter { "another line" in it })
        file.delete()
    }

    @Test
    fun `a load is answered once the TV shows its song, not by what it still says of the song before`() {
        connect()
        val first = port.load(listOf(song(1, "a")), 0, true)
        tv.shows(PLAYING, "a", positionMs = 900)
        tv.answer()
        assertEquals(TvReport(first, TvDoing.PLAYING, 1, 900), told.reports.lastOrNull())

        val second = port.load(listOf(song(2, "b"), song(3, "c")), 5_000, false)
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_FINISHED)
        tv.answer()
        assertEquals("an old end, of before the call", first, told.reports.lastOrNull()?.answered)
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_FINISHED)
        assertEquals("told once more after the answer", TvReport(first, TvDoing.IDLE, 1, 900, idle = TvIdle.FINISHED), told.reports.lastOrNull())
        tv.shows(PAUSED, "b", positionMs = 5_000, durationMs = 60_000)
        assertEquals(TvReport(second, TvDoing.PAUSED, 2, 5_000, durationMs = 60_000), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.refused)
    }

    @Test
    fun `a paused TV asked to play is told as paused and no more till it says that it plays`() {
        connected("a")
        port.setPlaying(false)
        tv.shows(PAUSED, "a")
        tv.answer()
        port.setPlaying(true)
        tv.shows(PAUSED, "a")
        assertEquals(TvDoing.PAUSED to false, told.reports.last().let { it.doing to it.willPlay })
        tv.shows(PLAYING, "a")
        tv.answer()
        assertEquals(TvDoing.PLAYING to true, told.reports.last().let { it.doing to it.willPlay })
    }

    @Test
    fun `an answer counts only with a status of after the call`() {
        connected("a")
        val pause = port.setPlaying(false)
        val before = told.reports.size
        tv.answer()
        assertEquals("told as answered with the state of before", before, told.reports.size)
        tv.shows(PAUSED, "a")
        assertEquals(TvReport(pause, TvDoing.PAUSED, 1, 0), told.reports.lastOrNull())
    }

    @Test
    fun `a call answered before an older one waits for it`() {
        connected("a")
        val seek = port.seek(1, 30_000)
        val pause = port.setPlaying(false)
        tv.shows(PAUSED, "a")
        tv.answer(at = 1)
        assertEquals("the seek is not in it yet", seek - 1, told.reports.lastOrNull()?.answered)
        tv.shows(PAUSED, "a", positionMs = 30_000)
        tv.answer()
        assertEquals(TvReport(pause, TvDoing.PAUSED, 1, 30_000), told.reports.lastOrNull())
    }

    @Test
    fun `a call that a later one took the place of is answered with it, and not refused`() {
        connected("a")
        val first = port.seek(1, 10_000)
        val second = port.seek(1, 20_000)
        tv.answer(CastAnswer(CastStatusCodes.REPLACED))
        assertEquals(first - 1, told.reports.lastOrNull()?.answered)
        tv.shows(PLAYING, "a", positionMs = 20_000)
        tv.answer()
        assertEquals(TvReport(second, TvDoing.PLAYING, 1, 20_000), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.refused)
    }

    @Test
    fun `a refused call is told with its number and whether it surely did nothing, and the TV is asked how it stands`() {
        connected("a")
        val append = port.append(listOf(song(2, "b")))
        tv.answer(CastAnswer(CastStatusCodes.INVALID_REQUEST, MediaError.ERROR_TYPE_INVALID_REQUEST, "2001 INVALID_REQUEST"))
        assertEquals(listOf(Triple(append, true, "2001 INVALID_REQUEST")), told.refused)
        assertEquals("answered before the TV was asked", append - 1, told.reports.lastOrNull()?.answered)
        tv.answer()
        assertEquals(TvReport(append, TvDoing.PLAYING, 1, 0), told.reports.lastOrNull())

        val pause = port.setPlaying(false)
        tv.answer(CastAnswer(CastStatusCodes.TIMEOUT, code = "15"))
        assertEquals("the answer alone may be lost", Triple(pause, false, "15"), told.refused.lastOrNull())
        tv.answer()
        assertEquals(TvReport(pause, TvDoing.PLAYING, 1, 0), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.failed)
    }

    @Test
    fun `with no TV, or while the connection is broken, each call is refused unchanged, after it returned`() {
        fun calls() = listOf(
            port.load(listOf(song(1, "a")), 0, true), port.append(listOf(song(2, "b"))), port.remove(listOf(1L)), port.seek(1, 1),
            port.setPlaying(true), port.clear(), port.ask(),
        )
        val none = calls()
        assertEquals("each number greater than the one before", none.sorted().distinct(), none)
        assertEquals("told from inside the call", emptyList<Any>(), told.refused)
        tv.runPosted()
        assertEquals(none.map { Triple(it, true, "not connected") }, told.refused)

        connected("a")
        tv.told.onBroken(2016)
        told.refused.clear()
        val broken = calls()
        tv.runPosted()
        assertEquals(broken.map { Triple(it, true, "not connected") }, told.refused)
    }

    @Test
    fun `of the calls under way when the connection broke nothing is told, and the first report after the return counts`() {
        connected("a")
        val load = port.load(listOf(song(2, "b")), 0, true)
        tv.told.onBroken(2016)
        val before = told.reports.size
        tv.answer(CastAnswer(CastStatusCodes.NETWORK_ERROR))
        tv.told.onStatus()
        assertEquals("told while broken", before, told.reports.size)
        tv.told.onBack("Den", ADDRESS)
        tv.shows(PLAYING, "a", positionMs = 9_000)
        assertEquals(TvReport(load, TvDoing.PLAYING, 1, 9_000), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.refused + told.failed)
    }

    @Test
    fun `a song the TV can't load is told by its uid and its load, never as refused, nor as the song before it`() {
        connected("z")
        val load = port.load(listOf(song(5, "a"), song(6, "b")), 0, true)
        tv.told.onError(MediaError.ERROR_TYPE_LOAD_FAILED, "LOAD_FAILED")
        assertEquals("the song before it was blamed", emptyList<Any>(), told.failed)
        tv.answer(CastAnswer(CastStatusCodes.FAILED, MediaError.ERROR_TYPE_LOAD_FAILED, "2100 LOAD_FAILED"))
        assertEquals(listOf(Triple(5L, load, "2100 LOAD_FAILED")), told.failed)
        tv.status = CastStatus(IDLE, MediaStatus.IDLE_REASON_ERROR, "a")
        tv.answer()
        assertEquals(TvReport(load, TvDoing.IDLE, 5, null, idle = TvIdle.FAILED), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.refused)
    }

    @Test
    fun `a TV that stands idle for a failed song without saying more is told as that song's failure, once`() {
        connected("a")
        repeat(2) { tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_ERROR) }
        assertEquals(listOf(Triple(1L, 1L, "IDLE_REASON_ERROR")), told.failed)
    }

    @Test
    fun `an error while a new load is under way isn't put on the song that broke before it`() {
        connected("a")
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_ERROR)
        port.load(listOf(song(2, "b")), 0, true)
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 104")
        assertEquals(listOf(Triple(1L, 1L, "IDLE_REASON_ERROR")), told.failed)
    }

    @Test
    fun `a song that fails later is told by the call that handed it, and a wrong call is no song's failure`() {
        connected("a")
        val append = port.append(listOf(song(2, "b")))
        tv.answer()
        tv.told.onError(MediaError.ERROR_TYPE_INVALID_PLAYER_STATE, "INVALID_PLAYER_STATE")
        assertEquals(emptyList<Any>(), told.failed)
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_FINISHED, loading = "b")
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 104")
        tv.shows(MediaStatus.PLAYER_STATE_LOADING, "a", loading = "b")
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 104")
        assertEquals("the song before may be the broken one", List(2) { Triple(null, null, "ERROR 104") }, told.failed)
        tv.shows(IDLE, "b", idle = MediaStatus.IDLE_REASON_ERROR)
        assertEquals(Triple(2L, append, "IDLE_REASON_ERROR"), told.failed.lastOrNull())
        tv.shows(PLAYING, "a")
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 905")
        assertEquals("the song playing, or a later one", Triple(null, null, "ERROR 905"), told.failed.lastOrNull())
        tv.shows(PLAYING, "somebody's")
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 104")
        assertEquals("a song that isn't KJB's", 4, told.failed.size)
    }

    @Test
    fun `the next song is loading, plays, and the last one's end stays told when the TV has let go of the queue`() {
        connected("a", "b")
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_FINISHED, after = "b")
        assertEquals("not the last one's end", TvReport(1, TvDoing.LOADING, 2, null, willPlay = true), told.reports.lastOrNull())
        tv.shows(MediaStatus.PLAYER_STATE_LOADING, "a", loading = "b")
        assertEquals(TvReport(1, TvDoing.LOADING, 2, null, willPlay = true), told.reports.lastOrNull())
        tv.shows(MediaStatus.PLAYER_STATE_BUFFERING, "b", positionMs = 30)
        assertEquals(TvReport(1, TvDoing.LOADING, 2, 30, willPlay = true), told.reports.lastOrNull())
        tv.shows(PLAYING, "b", positionMs = 40)
        assertEquals(TvReport(1, TvDoing.PLAYING, 2, 40), told.reports.lastOrNull())
        val end = TvReport(1, TvDoing.IDLE, 2, 40, idle = TvIdle.FINISHED)
        tv.shows(IDLE, "b", idle = MediaStatus.IDLE_REASON_FINISHED)
        assertEquals("with the last place known", end, told.reports.lastOrNull())
        val ask = port.ask()
        tv.status = null
        tv.answer()
        assertEquals(end.copy(answered = ask), told.reports.lastOrNull())
    }

    @Test
    fun `whether it will play once it has loaded is what was asked for last, or what the TV did since`() {
        connect()
        port.load(listOf(song(1, "a")), 0, false)
        val waits = MediaStatus.PLAYER_STATE_BUFFERING
        tv.shows(waits, "a")
        assertEquals(false, told.reports.lastOrNull()?.willPlay)
        tv.answer()
        val play = port.setPlaying(true)
        tv.shows(waits, "a")
        assertEquals(true, told.reports.lastOrNull()?.willPlay)
        tv.answer(CastAnswer(CastStatusCodes.TIMEOUT))
        tv.shows(waits, "a")
        assertEquals("a refused call still counts", play to false, told.reports.lastOrNull()?.let { it.answered to it.willPlay })
        tv.shows(PLAYING, "a")
        tv.shows(waits, "a")
        assertEquals("the TV's remote", true, told.reports.lastOrNull()?.willPlay)
    }

    @Test
    fun `a seek goes only to the song it names, and is answered all the same`() {
        connected("a", "b")
        port.seek(1, 5_000)
        assertEquals(listOf(5_000L), tv.sought)
        tv.shows(PLAYING, "b", positionMs = 40)
        tv.answer()
        val late = port.seek(1, 6_000)
        assertEquals("sought in the next song", listOf(5_000L), tv.sought)
        tv.answer()
        assertEquals(TvReport(late, TvDoing.PLAYING, 2, 40), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.refused)
    }

    @Test
    fun `a song after the last one is refused unchanged by a TV that ran out, and taken by one that is loading`() {
        connect()
        port.load(listOf(song(1, "a")), 0, true)
        port.append(listOf(song(2, "b")))
        tv.answerAll()
        tv.runPosted()
        assertEquals("before the TV showed the song", emptyList<Any>(), told.refused)
        assertEquals(true, "append b" in tv.sent)
        tv.shows(PLAYING, "a")
        tv.answerAll()
        tv.shows(IDLE, "b", idle = MediaStatus.IDLE_REASON_FINISHED)
        val late = port.append(listOf(song(3, "c")))
        assertEquals("told from inside the call", emptyList<Any>(), told.refused)
        tv.runPosted()
        assertEquals(listOf(Triple(late, true, "the TV has run out")), told.refused)
        tv.answer()
        assertEquals(TvReport(late, TvDoing.IDLE, 2, null, idle = TvIdle.FINISHED), told.reports.lastOrNull())
    }

    @Test
    fun `the log says when the connection broke, and after how long it was back`() {
        connect()
        logged.clear()
        now = 1_000
        tv.told.onBroken(2016)
        now = 8_500
        tv.told.onBack("Den", ADDRESS)
        assertEquals(listOf("cast: connection broke, 2016", "cast: connection back after 7500 ms"), logged)
    }

    @Test
    fun `the log says when the TV is looked for after the Wi-Fi went, and when it is there again`() {
        connected("a")
        logged.clear()
        now = 1_000
        tv.told.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
        tv.told.onNear(true)
        now = 9_000
        tv.found()
        now = 9_800
        tv.told.onStarted("Den", ADDRESS)
        assertEquals(
            listOf(
                "cast: ended, 2156, reason 2, asked false", "cast: looking for the TV again",
                "cast: the TV is there again, 8000 ms after the break", "cast: connection back after 8800 ms",
            ),
            logged,
        )
    }

    @Test
    fun `an end told only after the Wi-Fi is back starts the search itself, once the library's own call is over`() {
        tv.told.onNear(true)
        connected("a")
        tv.told.onNear(false)
        tv.told.onBroken(2016)
        tv.told.onNear(true)
        tv.told.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
        assertEquals("the network has nothing more to tell", false, tv.searching)
        tv.runPosted()
        assertEquals("searched for", true, tv.searching)
    }

    @Test
    fun `a connection the library takes up again itself after it had ended it is back, and its next end is told`() {
        connected("a")
        tv.told.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
        tv.told.onNear(true)
        assertEquals(true, tv.searching)
        tv.told.onBack("Den", ADDRESS)
        assertEquals("connected Den $ADDRESS true" to false, told.connection.lastOrNull() to tv.searching)
        tv.told.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
        assertEquals("broken", told.connection.lastOrNull())
    }

    @Test
    fun `clear takes all from the TV, and leaves the connection`() {
        connected("a", "b")
        val clear = port.clear()
        assertEquals(1, tv.cleared)
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_CANCELED)
        tv.answer()
        assertEquals(TvReport(clear, TvDoing.IDLE, 1, 0, idle = TvIdle.STOPPED), told.reports.lastOrNull())
        tv.status = null
        val again = port.clear()
        assertEquals("nothing there to take", 1, tv.cleared)
        tv.answer()
        assertEquals(again, told.reports.lastOrNull()?.answered)
        assertEquals(emptyList<Boolean>(), tv.left)
    }

    @Test
    fun `why the TV is idle, in its own words`() {
        val words = mapOf(
            MediaStatus.IDLE_REASON_FINISHED to TvIdle.FINISHED, MediaStatus.IDLE_REASON_CANCELED to TvIdle.STOPPED,
            MediaStatus.IDLE_REASON_INTERRUPTED to null, MediaStatus.IDLE_REASON_ERROR to TvIdle.FAILED, MediaStatus.IDLE_REASON_NONE to null,
        )
        connected("a")
        words.forEach { (reason, idle) ->
            tv.shows(IDLE, "a", idle = reason)
            assertEquals("$reason", TvReport(1, TvDoing.IDLE, 1, 0, idle = idle), told.reports.lastOrNull())
        }
    }

    @Test
    fun `something KJB didn't hand it is told as theirs, whatever it does, and right after connecting too`() {
        connect()
        tv.shows(PLAYING, "somebody's", positionMs = 7_000)
        assertEquals(TvReport(0, TvDoing.PLAYING, null, null, theirs = true), told.reports.lastOrNull())
        load("a")
        tv.shows(IDLE, "somebody's", idle = MediaStatus.IDLE_REASON_FINISHED)
        assertEquals(TvReport(1, TvDoing.IDLE, null, null, theirs = true), told.reports.lastOrNull())
        tv.status = null
        tv.told.onStatus()
        assertEquals("nothing at all", TvReport(1, TvDoing.IDLE, null, null), told.reports.lastOrNull())
    }

    @Test
    fun `songs are taken out by the TV's own numbers, as soon as it has told them, and never the one playing`() {
        connected("a", "b", "c")
        tv.items = mapOf(11 to "a", 12 to "b")
        val out = port.remove(listOf(1, 2, 3))
        assertEquals("c has no number yet", emptyList<Any>(), tv.removed)
        tv.items = mapOf(11 to "a", 12 to "b", 13 to "c")
        tv.told.onItems()
        assertEquals(listOf(listOf(12, 13)), tv.removed)
        tv.shows(PLAYING, "a")
        tv.answer()
        assertEquals(out, told.reports.lastOrNull()?.answered)
    }

    @Test
    fun `a song the TV no longer has is no fault, and one edited goes by its old address alone`() {
        connected("a", "b", "c")
        tv.items = mapOf(11 to "a", 12 to "b", 13 to "c")
        port.remove(listOf(3))
        tv.answer()
        tv.items = mapOf(11 to "a", 12 to "b")
        val gone = port.remove(listOf(3))
        tv.answer()
        assertEquals(gone, told.reports.lastOrNull()?.answered)

        port.remove(listOf(2))
        port.append(listOf(song(2, "b2")))
        assertEquals(listOf(listOf(13), listOf(12)), tv.removed)
        assertEquals(emptyList<Any>(), told.refused)
    }

    @Test
    fun `a removal that waited takes the song at its old address, not the same one added since`() {
        connected("a", "b")
        tv.items = mapOf(11 to "a")
        port.remove(listOf(2))
        port.append(listOf(song(2, "b2")))
        tv.items = mapOf(11 to "a", 12 to "b", 13 to "b2")
        tv.told.onItems()
        assertEquals(listOf(listOf(12)), tv.removed)
    }

    @Test
    fun `a song is not gone while the TV's list is empty after the connection came back`() {
        connected("a", "b", "c")
        tv.items = mapOf(11 to "a", 12 to "b", 13 to "c")
        port.remove(listOf(3))
        tv.told.onBroken(2016)
        tv.told.onBack("Den", ADDRESS)
        tv.items = emptyMap()
        tv.sent.clear()
        port.remove(listOf(2))
        assertEquals("taken for gone", emptyList<String>(), tv.sent)
        tv.items = mapOf(11 to "a", 12 to "b")
        tv.told.onItems()
        assertEquals(listOf(listOf(13), listOf(12)), tv.removed)
    }

    @Test
    fun `a removal waits for a TV that doesn't say yet how it stands`() {
        connected("a", "b")
        tv.items = mapOf(11 to "a")
        tv.status = null
        tv.sent.clear()
        port.remove(listOf(2))
        assertEquals("taken for gone", emptyList<String>(), tv.sent)
        tv.items = mapOf(11 to "a", 12 to "b")
        tv.told.onItems()
        assertEquals(listOf(listOf(12)), tv.removed)
    }

    @Test
    fun `the song last told of stays when a removal goes to a TV that doesn't say how it stands`() {
        connected("a", "b")
        tv.items = mapOf(11 to "a", 12 to "b")
        tv.shows(PLAYING, "b")
        tv.status = null
        port.remove(listOf(1, 2))
        assertEquals(listOf(listOf(11)), tv.removed)
    }

    @Test
    fun `a song that perhaps never reached the TV holds up no removal, nor does a new load`() {
        connected("a")
        tv.items = mapOf(11 to "a")
        port.append(listOf(song(2, "b")))
        tv.answer(CastAnswer(CastStatusCodes.TIMEOUT))
        tv.answer()
        val out = port.remove(listOf(2))
        tv.answer()
        assertEquals(out, told.reports.lastOrNull()?.answered)

        port.append(listOf(song(3, "c")))
        tv.answer()
        port.remove(listOf(3))
        val load = port.load(listOf(song(4, "d")), 0, true)
        tv.shows(PLAYING, "d")
        tv.answerAll()
        assertEquals(load, told.reports.lastOrNull()?.answered)
        assertEquals(emptyList<Any>(), tv.removed)
    }

    @Test
    fun `one connection, from the TV picked to its end by the person`() {
        tv.told.onStarting("Den")
        tv.told.onStarted("Den", ADDRESS)
        tv.told.onDevice("Hall", ADDRESS)
        tv.told.onBroken(2016)
        tv.told.onBack("Hall", null)
        port.leave(stop = true)
        assertEquals(1, tv.left.size)
        tv.told.onEnded(0, CastReasonCodes.UNKNOWN_REASON)
        port.leave(stop = true)
        assertEquals("left without a connection", 1, tv.left.size)
        assertEquals(
            listOf("connecting Den", "connected Den $ADDRESS false", "connected Hall $ADDRESS true", "broken", "connected Hall null true", "ended true"),
            told.connection,
        )
    }

    @Test
    fun `another TV picked while on one ends that one first, and nothing of it is left`() {
        connected("a")
        tv.told.onStarting("Hall")
        tv.told.onStarted("Hall", ADDRESS)
        assertEquals(listOf("connecting Den", "connected Den $ADDRESS false", "ended true", "connecting Hall", "connected Hall $ADDRESS false"), told.connection)
        tv.shows(PLAYING, "a")
        assertEquals("the first TV's song", true, told.reports.lastOrNull()?.theirs)
    }

    @Test
    fun `an end is the person's when they picked something else or gave up, and nobody's else`() {
        val asked = setOf(CastReasonCodes.CASTING_ROUTE_CHANGED, CastReasonCodes.CAST_CANCELLED)
        (0..11).forEach { reason ->
            tv.told.onStarting(null)
            tv.told.onEnded(1, reason)
            assertEquals("reason $reason", "ended ${reason in asked}", told.connection.lastOrNull())
        }
    }

    @Test
    fun `an end the library calls stopped is the person's with Google's card open or closed up to 5 s before, and only then`() {
        tv.told.onNear(true)
        fun ended(music: Boolean = true, stop: () -> Unit = {}): String? {
            tv.status = null
            connect()
            if (music) load("a")
            stop()
            tv.told.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
            tv.choosing = false
            now += 60_000
            tv.runLate()
            return told.connection.lastOrNull()
        }
        fun closed(ms: Long) = ended {
            tv.told.onClosed(card = true)
            now += ms
        }
        assertEquals("nobody stopped it", "ended false", ended())
        assertEquals("a break before it is over", "broken", told.connection.dropLast(1).last())
        assertEquals("with nothing of KJB's there", "ended false", ended(music = false))
        assertEquals("nothing to wait for", "connected Den $ADDRESS false", told.connection.dropLast(1).last())
        assertEquals("the card is open", "ended true", ended { tv.choosing = true })
        assertEquals("ended true", closed(0))
        assertEquals("ended true", closed(5_000))
        assertEquals("the card was only looked at", "ended false", closed(5_001))
    }

    @Test
    fun `the list a TV was picked in has no Stop, so an end soon after it closed is not the person's`() {
        tv.told.onNear(true)
        tv.told.onStarting("Den")
        tv.told.onClosed(card = false)
        tv.told.onStarted("Den", ADDRESS)
        tv.answer()
        load("a")
        tv.told.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
        assertEquals("broken", told.connection.lastOrNull())
        tv.runLate()
        assertEquals("ended false", told.connection.lastOrNull())
    }

    @Test
    fun `a connection given up while it was coming is let go of when it comes`() {
        tv.told.onStarting("Den")
        port.leave(stop = true)
        tv.told.onStarted("Den", ADDRESS)
        assertEquals("nothing there is KJB's", listOf(false, false), tv.left)
        tv.told.onEnded(0, 0)
        assertEquals(listOf("connecting Den", "ended true"), told.connection)
    }

    @Test
    fun `a connection that comes back after it was given up is ended, as the leave had said`() {
        connected("a")
        tv.told.onBroken(2016)
        port.leave(stop = true)
        tv.told.onBack("Den", ADDRESS)
        assertEquals(listOf(true, true), tv.left)
        assertEquals("taken for a connection", "broken", told.connection.lastOrNull())
        tv.shows(PLAYING, "somebody's")
        tv.told.onBack("Den", ADDRESS)
        assertEquals("somebody else's music by then", listOf(true, true, false), tv.left)
    }

    @Test
    fun `a TV that hasn't said yet what it plays is left as it is`() {
        connect()
        port.leave(stop = true)
        assertEquals(listOf(false), tv.left)
    }

    @Test
    fun `a TV left after KJB's last song has ended is stopped, so nothing stays on it`() {
        connected("a")
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_FINISHED)
        tv.status = null
        tv.told.onStatus()
        port.leave(stop = true)
        assertEquals(listOf(true), tv.left)
    }

    @Test
    fun `a TV given up while KJB's load is under way is stopped, whatever it still shows`() {
        connect()
        tv.shows(PLAYING, "somebody's")
        port.load(listOf(song(1, "a")), 0, true)
        port.clear()
        port.leave(stop = true)
        assertEquals(listOf(true), tv.left)
    }

    @Test
    fun `a TV given up after the connection broke under KJB's load is stopped, whatever it showed`() {
        connect()
        tv.shows(PLAYING, "somebody's")
        port.load(listOf(song(1, "a")), 0, true)
        tv.told.onBroken(2016)
        tv.told.onStatus()
        port.leave(stop = true)
        tv.told.onBack("Den", ADDRESS)
        assertEquals(listOf(true, true), tv.left)
    }

    @Test
    fun `a TV given up under KJB's load is stopped once more when the connection broke and came back`() {
        connect()
        tv.shows(PLAYING, "somebody's")
        port.load(listOf(song(1, "a")), 0, true)
        port.leave(stop = true)
        tv.told.onBroken(2016)
        tv.told.onBack("Den", ADDRESS)
        assertEquals(listOf(true, true), tv.left)
    }

    @Test
    fun `a load cut off by a break makes nothing KJB's once the TV has said what it plays, nor on the next connection`() {
        connect()
        tv.shows(PLAYING, "somebody's")
        port.load(listOf(song(1, "a")), 0, true)
        tv.told.onBroken(2016)
        tv.told.onBack("Den", ADDRESS)
        tv.shows(PLAYING, "somebody's")
        port.leave(stop = true)
        assertEquals("somebody else's music", listOf(false), tv.left)
        tv.told.onEnded(0, 0)

        tv.status = null
        tv.told.onNear(true)
        connect()
        port.load(listOf(song(1, "a")), 0, true)
        tv.told.onBroken(2016)
        tv.told.onEnded(7, CastReasonCodes.NETWORK_ERROR)
        tv.runLate()
        assertEquals("ended false", told.connection.lastOrNull())
        tv.told.onStarting("Den")
        tv.told.onStarted("Den", ADDRESS)
        port.leave(stop = true)
        assertEquals("the next connection", listOf(false, false), tv.left)
    }

    @Test
    fun `once the TV is given up, what waited for a load neither goes out nor is told, nor is the load`() {
        for (answer in listOf(CastAnswer(CastStatusCodes.SUCCESS), CastAnswer(CastStatusCodes.FAILED, MediaError.ERROR_TYPE_LOAD_FAILED))) {
            connect()
            port.load(listOf(song(1, "a")), 0, true)
            port.append(listOf(song(2, "b")))
            port.leave(stop = true)
            val before = told.reports.size
            tv.answer(answer)
            tv.answerAll()
            assertEquals("sent", false, "append b" in tv.sent)
            assertEquals("told", before to emptyList<Any>(), told.reports.size to told.failed + told.refused)
            tv.told.onEnded(0, 0)
        }
    }

    @Test
    fun `a connection of an earlier run is let go of, its music left alone, and never told`() {
        tv.told.onBack("Den", ADDRESS)
        tv.told.onEnded(0, 0)
        assertEquals(listOf(false), tv.left)
        assertEquals(emptyList<String>(), told.connection)
    }

    @Test
    fun `nothing of one connection answers in the next`() {
        tv.told.onNear(true)
        connected("a")
        port.seek(1, 1_000)
        tv.told.onEnded(7, CastReasonCodes.NETWORK_ERROR)
        tv.runLate()
        assertEquals("ended false", told.connection.lastOrNull())
        tv.told.onStarting("Den")
        tv.told.onStarted("Den", ADDRESS)
        val before = told.reports.size
        tv.answer(CastAnswer(CastStatusCodes.FAILED))
        assertEquals("the seek of the connection gone", before, told.reports.size)
        assertEquals(emptyList<Any>(), told.refused)
    }

    @Test
    fun `a TV near is told at each change, at once to who listens later, and to nobody once nobody listens`() {
        tv.told.onNear(true)
        tv.told.onNear(true)
        assertEquals(listOf(false, true), told.near)
        val later = Told()
        port.listen(later)
        assertEquals(listOf(true), later.near)
        port.listen(null)
        tv.told.onNear(false)
        assertEquals(listOf(true), later.near)
    }

    @Test
    fun `the TV's volume is told as it is, and as none where it is fixed`() {
        connect()
        listOf(0.4f, 0f, null).forEach(tv.told::onVolume)
        assertEquals(listOf(0.4f, 0f, null), told.volumes)
    }

    @Test
    fun `the TV's volume is told from silent to full, and as none when it is no number`() {
        connect()
        listOf(-1f, 1.5f, Float.POSITIVE_INFINITY, Float.NaN).forEach(tv.told::onVolume)
        assertEquals(listOf(0f, 1f, 1f, null), told.volumes)
    }

    @Test
    fun `a song's place and length are told up to a day, and no length that isn't one`() {
        connected("a")
        for ((said, told) in listOf(-5L to 0L, 86_400_000L to 86_400_000L, Long.MAX_VALUE to 86_400_000L)) {
            tv.shows(PLAYING, "a", positionMs = said)
            assertEquals("a place of $said", told, this.told.reports.lastOrNull()?.positionMs)
        }
        for ((said, told) in listOf(0L to null, 1L to 1L, 86_400_000L to 86_400_000L, 86_400_001L to null, Long.MAX_VALUE to null)) {
            tv.shows(PLAYING, "a", durationMs = said)
            assertEquals("a length of $said", told, this.told.reports.lastOrNull()?.durationMs)
        }
    }

    @Test
    fun `a TV still connected when another service listens is let go of, and that one is told its end`() {
        connected("a")
        val later = Told()
        port.listen(later)
        assertEquals(listOf(true), tv.left)
        tv.told.onEnded(0, CastReasonCodes.UNKNOWN_REASON)
        assertEquals(listOf("ended true"), later.connection)
        assertEquals("the one before hears no more", "connected Den $ADDRESS false", told.connection.lastOrNull())
    }

    @Test
    fun `Google's library starts at the tap, and its list opens only once it is there, once for two taps`() = runTest {
        assertEquals("started without a tap", 0, tv.starts)
        val tap = async { port.pick(screen().get(), dark = true) }
        runCurrent()
        assertEquals(1 to 0, tv.starts to tv.chosen.size)
        assertEquals("a second tap is no failure, and waits for nothing", true, withTimeoutOrNull(1_000) { port.pick(screen().get(), dark = true) })
        assertEquals(1 to 0, tv.starts to tv.chosen.size)
        tv.started.complete(true)
        assertEquals(true, tap.await())
        assertEquals(1, tv.chosen.size)
        assertEquals("a tap with the list open", true, port.pick(screen().get(), dark = true))
        assertEquals(1 to 1, tv.starts to tv.chosen.size)
        tv.choosing = false
        assertEquals(true, port.pick(screen().get(), dark = true))
        assertEquals("opened again after it closed", 2, tv.chosen.size)
    }

    @Test
    fun `the list doesn't open over a screen that went out of sight while Google's library started`() = runTest {
        val screen = screen()
        val tap = async { port.pick(screen.get(), dark = true) }
        runCurrent()
        screen.pause().stop()
        tv.started.complete(true)
        assertEquals("the library started", true, tap.await())
        assertEquals(0, tv.chosen.size)
        screen.start().resume()
        port.pick(screen.get(), dark = true)
        assertEquals("the next tap", 1, tv.chosen.size)
    }

    @Test
    fun `a library that can't start is told as that, opens nothing, and the next tap tries again`() = runTest {
        tv.started.complete(false)
        repeat(2) { assertEquals(false, port.pick(screen().get(), dark = false)) }
        assertEquals(2 to 0, tv.starts to tv.chosen.size)
    }

    @Test
    fun `the log has each step from the tap to the TV with its time, and no name or address`() = runTest {
        now = 5_000
        tv.started.complete(true)
        port.pick(screen().get(), dark = true)
        now = 5_700
        tv.told.onSeen()
        now = 9_000
        tv.told.onStarting("Den")
        now = 9_900
        tv.told.onStarted("Den", ADDRESS)
        assertEquals(
            listOf(
                "cast: Google's library is ready, 0 ms after the tap", "cast: list of TVs open, 0 ms after the tap", "cast: first TV seen, 700 ms after the tap",
                "cast: TV picked, 4000 ms after the tap", "cast: connected, IPv4, 4900 ms after the tap",
            ),
            logged,
        )
    }

    @Test
    fun `what follows a load waits for its answer, and then goes out in its order`() {
        connect()
        tv.sent.clear()
        val load = port.load(listOf(song(1, "a")), 5_000, true)
        port.append(listOf(song(2, "b")))
        val pause = port.setPlaying(false)
        tv.shows(PLAYING, "a", positionMs = 5_000)
        assertEquals("before the load was answered", listOf("load a at 5000 playing"), tv.sent)
        tv.answer()
        assertEquals(listOf("load a at 5000 playing", "append b", "pause"), tv.sent)
        assertEquals(TvReport(load, TvDoing.PLAYING, 1, 5_000), told.reports.lastOrNull())
        tv.shows(PAUSED, "a", positionMs = 5_000)
        tv.answerAll()
        assertEquals(TvReport(pause, TvDoing.PAUSED, 1, 5_000), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.refused)
    }

    @Test
    fun `what waited for a load that failed is refused unchanged, after the song's own failure`() {
        connect()
        tv.sent.clear()
        val load = port.load(listOf(song(1, "a")), 0, true)
        val waited = listOf(port.append(listOf(song(2, "b"))), port.remove(listOf(2)), port.setPlaying(false))
        tv.answer(CastAnswer(CastStatusCodes.FAILED, MediaError.ERROR_TYPE_LOAD_FAILED, "2100 LOAD_FAILED"))
        assertEquals(listOf(Triple(1L, load, "2100 LOAD_FAILED")), told.failed)
        assertEquals(waited.map { Triple(it, true, "the load failed") }, told.refused)
        tv.answerAll()
        assertEquals(listOf("load a at 0 playing", "ask"), tv.sent)
        assertEquals(waited.last(), told.reports.lastOrNull()?.answered)
    }

    @Test
    fun `what waited for a load goes with it when the next one comes, and nothing is told of it`() {
        connect()
        tv.sent.clear()
        port.load(listOf(song(1, "a")), 0, true)
        port.append(listOf(song(2, "b")))
        val load = port.load(listOf(song(3, "c")), 0, true)
        val append = port.append(listOf(song(4, "d")))
        tv.answer(CastAnswer(CastStatusCodes.REPLACED))
        assertEquals("the second one isn't answered yet", listOf("load a at 0 playing", "load c at 0 playing"), tv.sent)
        tv.shows(PLAYING, "c")
        tv.answer()
        assertEquals(load, told.reports.lastOrNull()?.answered)
        assertEquals(listOf("load a at 0 playing", "load c at 0 playing", "append d"), tv.sent)
        tv.shows(PLAYING, "c")
        tv.answerAll()
        assertEquals(append, told.reports.lastOrNull()?.answered)
        assertEquals(emptyList<Any>(), told.refused + told.failed)
    }

    @Test
    fun `cleared while a load is under way, the TV is stopped once that is answered`() {
        connect()
        port.load(listOf(song(1, "a")), 0, true)
        port.append(listOf(song(2, "b")))
        val clear = port.clear()
        assertEquals("before there is anything to stop", 0, tv.cleared)
        tv.shows(PLAYING, "a")
        assertEquals("before the load was answered", 0, tv.cleared)
        tv.answer()
        assertEquals(1, tv.cleared)
        assertEquals("added to what goes", false, "append b" in tv.sent)
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_CANCELED)
        tv.answerAll()
        assertEquals(TvReport(clear, TvDoing.IDLE, 1, 0, idle = TvIdle.STOPPED), told.reports.lastOrNull())
        assertEquals(1, tv.cleared)
    }

    @Test
    fun `a load given up that lands all the same is stopped, its answer lost or none at all`() {
        connect()
        port.load(listOf(song(1, "a")), 0, true)
        port.clear()
        tv.answer(CastAnswer(CastStatusCodes.TIMEOUT))
        tv.answerAll()
        assertEquals("nothing there yet", 0, tv.cleared)
        tv.shows(PLAYING, "a")
        assertEquals(1, tv.cleared)
        tv.shows(PLAYING, "a")
        assertEquals("while the stop is under way", 1, tv.cleared)
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_CANCELED)
        tv.answerAll()
        assertEquals(1, tv.cleared)

        val load = port.load(listOf(song(2, "b")), 0, true)
        port.clear()
        tv.shows(PLAYING, "b")
        assertEquals("load $load may still be answered", 1, tv.cleared)
        tv.runLate()
        assertEquals(2, tv.cleared)
    }

    @Test
    fun `cleared before the TV shows the load it took, it is stopped all the same`() {
        connect()
        port.load(listOf(song(1, "a")), 0, true)
        port.clear()
        tv.answer()
        assertEquals(1, tv.cleared)
        tv.shows(PLAYING, "a")
        assertEquals("while the stop is under way", 1, tv.cleared)
    }

    @Test
    fun `a load after a clear plays on`() {
        connected("a")
        port.clear()
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_CANCELED)
        tv.answerAll()
        port.load(listOf(song(2, "b")), 0, true)
        tv.shows(PLAYING, "b")
        tv.answerAll()
        assertEquals(1, tv.cleared)
        assertEquals(TvDoing.PLAYING to 2L, told.reports.lastOrNull()?.let { it.doing to it.uid })
    }

    @Test
    fun `a seek in the song that loads goes out once it has begun`() {
        connected("a", "b")
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_FINISHED, after = "b")
        val seek = port.seek(2, 9_000)
        tv.shows(MediaStatus.PLAYER_STATE_LOADING, "a", loading = "b")
        assertEquals("before it has begun", emptyList<Long>(), tv.sought)
        assertEquals("answered without being sent", seek - 1, told.reports.lastOrNull()?.answered)
        tv.shows(PLAYING, "b", positionMs = 40)
        assertEquals(listOf(9_000L), tv.sought)
        assertEquals("told with the place of before", seek - 1, told.reports.lastOrNull()?.answered)
        tv.shows(PLAYING, "b", positionMs = 9_000)
        tv.answerAll()
        assertEquals(TvReport(seek, TvDoing.PLAYING, 2, 9_000), told.reports.lastOrNull())
    }

    @Test
    fun `a seek in a song just loaded waits till the TV shows it`() {
        connected("a")
        port.load(listOf(song(2, "b")), 0, true)
        val seek = port.seek(2, 9_000)
        tv.answer()
        assertEquals("the TV still shows the song before", emptyList<Long>(), tv.sought)
        tv.shows(PLAYING, "b")
        assertEquals(listOf(9_000L), tv.sought)
        tv.shows(PLAYING, "b", positionMs = 9_000)
        tv.answerAll()
        assertEquals(TvReport(seek, TvDoing.PLAYING, 2, 9_000), told.reports.lastOrNull())
    }

    @Test
    fun `a seek in a song that takes twelve seconds to begin goes out when it does`() {
        connected("a", "b")
        tv.shows(MediaStatus.PLAYER_STATE_LOADING, "a", loading = "b")
        val seek = port.seek(2, 1_390_000)
        tv.runLate(12_000)
        assertEquals("given up", emptyList<Any>(), told.refused)
        tv.shows(PLAYING, "b")
        assertEquals(listOf(1_390_000L), tv.sought)
        tv.shows(PLAYING, "b", positionMs = 1_390_000)
        tv.answerAll()
        assertEquals(TvReport(seek, TvDoing.PLAYING, 2, 1_390_000), told.reports.lastOrNull())
    }

    @Test
    fun `a seek waits no longer for a song that doesn't begin than the engine does`() {
        connected("a", "b")
        tv.shows(MediaStatus.PLAYER_STATE_LOADING, "a", loading = "b")
        val seek = port.seek(2, 9_000)
        tv.runLate(START_MS)
        assertEquals(listOf(Triple(seek, false, "waited in vain")), told.refused)
        tv.shows(PLAYING, "b")
        tv.answerAll()
        assertEquals("sent after it was refused", emptyList<Long>(), tv.sought)
        assertEquals(seek, told.reports.lastOrNull()?.answered)
    }

    @Test
    fun `the song that loads isn't taken out`() {
        connected("a", "b", "c")
        tv.items = mapOf(11 to "a", 12 to "b", 13 to "c")
        tv.shows(MediaStatus.PLAYER_STATE_LOADING, "a", loading = "b")
        val out = port.remove(listOf(2, 3))
        assertEquals("the one after it alone", listOf(listOf(13)), tv.removed)
        tv.shows(MediaStatus.PLAYER_STATE_LOADING, "a", loading = "b")
        tv.answerAll()
        assertEquals(TvReport(out, TvDoing.LOADING, 2, null, willPlay = true), told.reports.lastOrNull())
    }

    @Test
    fun `a song counts as gone only once the TV has told all it has, and the wait for that has an end`() {
        connected("a", "b", "c")
        tv.items = mapOf(11 to "a", 12 to "b", 13 to "c")
        port.remove(listOf(3))
        tv.shows(PLAYING, "a")
        tv.answerAll()
        // As after a break: the numbers are there, the songs behind them are asked for anew.
        tv.items = mapOf(11 to "a", 12 to null)
        tv.sent.clear()
        port.remove(listOf(2))
        assertEquals("taken for gone", emptyList<String>(), tv.sent)
        tv.items = mapOf(11 to "a", 12 to "b")
        tv.told.onItems()
        assertEquals(listOf(listOf(13), listOf(12)), tv.removed)
        tv.shows(PLAYING, "a")
        tv.answerAll()

        tv.items = mapOf(11 to "a", 12 to null)
        val vain = port.remove(listOf(2))
        tv.runLate()
        assertEquals(listOf(Triple(vain, false, "waited in vain")), told.refused)
        tv.answerAll()
        assertEquals(vain, told.reports.lastOrNull()?.answered)
    }

    @Test
    fun `a song handed over as the connection broke holds up no removal`() {
        connected("a")
        port.append(listOf(song(2, "b")))
        tv.told.onBroken(2016)
        tv.told.onBack("Den", ADDRESS)
        tv.items = mapOf(11 to "a")
        val out = port.remove(listOf(2))
        tv.answerAll()
        assertEquals(out, told.reports.lastOrNull()?.answered)
        assertEquals(emptyList<Any>(), told.refused)
        assertEquals(emptyList<Any>(), tv.removed)
    }

    @Test
    fun `a call cancelled by another phone is answered by how the TV stands then`() {
        connected("a")
        val pause = port.setPlaying(false)
        tv.answer(CastAnswer(CastStatusCodes.CANCELED))
        assertEquals("before the TV was asked", pause - 1, told.reports.lastOrNull()?.answered)
        tv.answerAll()
        assertEquals(TvReport(pause, TvDoing.PLAYING, 1, 0), told.reports.lastOrNull())

        val load = port.load(listOf(song(2, "b")), 0, true)
        tv.shows(PLAYING, "somebody's")
        tv.answer(CastAnswer(CastStatusCodes.FAILED, MediaError.ERROR_TYPE_LOAD_CANCELLED))
        tv.answerAll()
        assertEquals(TvReport(load, TvDoing.PLAYING, null, null, theirs = true), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.refused + told.failed)
    }

    @Test
    fun `how the TV stood before a call was cancelled is no answer to it`() {
        connected("a")
        val pause = port.setPlaying(false)
        tv.shows(PLAYING, "a")
        tv.answer(CastAnswer(CastStatusCodes.CANCELED))
        assertEquals("before the TV was asked again", pause - 1, told.reports.lastOrNull()?.answered)
        tv.shows(PAUSED, "a")
        assertEquals(TvReport(pause, TvDoing.PAUSED, 1, 0), told.reports.lastOrNull())
    }

    @Test
    fun `a song that breaks while the next one loads is the one told, and the TV goes on to the next`() {
        connected("a", "b")
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_ERROR, loading = "b")
        assertEquals(listOf(Triple(1L, 1L, "IDLE_REASON_ERROR")), told.failed)
        assertEquals(TvReport(1, TvDoing.LOADING, 2, null, willPlay = true), told.reports.lastOrNull())
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 104")
        assertEquals(Triple(1L, 1L, "ERROR 104"), told.failed.lastOrNull())
    }

    @Test
    fun `a broken song is told before the report of what follows, and a clear asked for then stops the TV once`() {
        connected("a", "b")
        val before = told.reports.size
        var clear = 0L
        told.failing = {
            assertEquals("after the report", before, told.reports.size)
            clear = port.clear()
        }
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_ERROR, loading = "b")
        assertEquals(1, tv.cleared)
        assertEquals("told as newer than the clear", clear - 1, told.reports.lastOrNull()?.answered)
        assertEquals(before + 1, told.reports.size)
    }

    @Test
    fun `a song that breaks on the next connection is told anew`() {
        repeat(2) {
            connected("a")
            tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_ERROR)
            tv.told.onEnded(0, 0)
        }
        assertEquals(2, told.failed.size)
    }

    @Test
    fun `a call that was wrong, or never sent, is no song's fault, and surely did nothing`() {
        connected("a")
        val load = port.load(listOf(song(2, "b")), 0, true)
        tv.answer(CastAnswer(CastStatusCodes.MEDIA_ERROR, MediaError.ERROR_TYPE_INVALID_REQUEST, "2103 INVALID_REQUEST"))
        assertEquals(listOf(Triple(load, true, "2103 INVALID_REQUEST")), told.refused)
        tv.answerAll()
        for (code in listOf(CastStatusCodes.MESSAGE_TOO_LARGE, CastStatusCodes.MESSAGE_SEND_BUFFER_TOO_FULL)) {
            val append = port.append(listOf(song(3, "c")))
            tv.answer(CastAnswer(code))
            assertEquals(Triple(append, true, "$code"), told.refused.lastOrNull())
            tv.answerAll()
        }
        assertEquals(emptyList<Any>(), told.failed)
    }

    @Test
    fun `a connection that comes about with no TV picked any more is let go of, and never told`() {
        tv.told.onStarted("Den", ADDRESS)
        assertEquals(listOf(false), tv.left)
        assertEquals(emptyList<String>(), told.connection)
    }

    @Test
    fun `somebody else's music is never stopped`() {
        connect()
        tv.shows(PLAYING, "somebody's")
        port.clear()
        assertEquals("cleared", 0, tv.cleared)
        port.leave(stop = true)
        assertEquals(listOf(false), tv.left)
        tv.told.onEnded(0, 0)

        connect()
        tv.shows(PLAYING, "somebody's")
        port.listen(null)
        port.listen(told)
        assertEquals("as another service listens", listOf(false, false), tv.left)
        tv.told.onEnded(0, 0)

        connect()
        port.leave(stop = false)
        port.listen(told)
        port.leave(stop = true)
        assertEquals("what was said first counts", listOf(false, false, false), tv.left)
    }

    @Test
    fun `a TV taken over by another app is told as theirs, and then as gone`() {
        connected("a")
        val load = port.load(listOf(song(2, "b")), 0, true)
        tv.told.onEnded(CastStatusCodes.APPLICATION_NOT_RUNNING, CastReasonCodes.RECEIVER_APP_NOT_RUNNING)
        assertEquals(TvReport(load, TvDoing.IDLE, null, null, theirs = true), told.reports.lastOrNull())
        assertEquals("ended false", told.connection.lastOrNull())

        connected("a")
        port.leave(stop = true)
        val before = told.reports.size
        tv.told.onEnded(CastStatusCodes.APPLICATION_NOT_RUNNING, CastReasonCodes.RECEIVER_APP_NOT_RUNNING)
        assertEquals("the person's own end", before to "ended true", told.reports.size to told.connection.lastOrNull())
    }

    @Test
    fun `somebody else's song of before the load is not what became of it`() {
        connect()
        val load = port.load(listOf(song(1, "a")), 0, true)
        tv.shows(PLAYING, "somebody's")
        tv.answer()
        assertEquals("before the TV was asked again", load - 1, told.reports.lastOrNull()?.answered)
        tv.answerAll()
        assertEquals(TvReport(load, TvDoing.PLAYING, null, null, theirs = true), told.reports.lastOrNull())
    }

    @Test
    fun `a song handed over again starts without the place it had before`() {
        connected("a")
        tv.shows(PLAYING, "a", positionMs = 900)
        val load = port.load(listOf(song(1, "a2")), 0, true)
        tv.shows(IDLE, "a2", idle = MediaStatus.IDLE_REASON_ERROR)
        tv.answer()
        assertEquals(TvReport(load, TvDoing.IDLE, 1, null, idle = TvIdle.FAILED), told.reports.lastOrNull())
    }

    @Test
    fun `no songs to add is answered all the same`() {
        connected("a")
        tv.sent.clear()
        val append = port.append(emptyList())
        assertEquals(listOf("ask"), tv.sent)
        tv.answerAll()
        assertEquals(append, told.reports.lastOrNull()?.answered)
    }

    @Test
    fun `of a TV given up nothing is told but its end`() {
        connected("a")
        port.leave(stop = true)
        val before = told.reports.size
        tv.shows(PAUSED, "a")
        tv.told.onVolume(0.5f)
        tv.told.onDevice("Hall", ADDRESS)
        assertEquals(before to emptyList<Float?>(), told.reports.size to told.volumes)
        assertEquals("connected Den $ADDRESS false", told.connection.lastOrNull())
    }

    @Test
    fun `a call lost as the connection breaks is not told, and one lost without that is`() {
        connected("a")
        port.setPlaying(false)
        tv.answer(CastAnswer(CastStatusCodes.DEVICE_CONNECTION_SUSPENDED))
        tv.told.onBroken(2016)
        tv.runLate()
        assertEquals(emptyList<Any>(), told.refused)
        tv.told.onBack("Den", ADDRESS)
        val play = port.setPlaying(true)
        tv.answer(CastAnswer(CastStatusCodes.DEVICE_CONNECTION_SUSPENDED), at = 1)
        tv.runLate()
        assertEquals(listOf(play to false), told.refused.map { it.first to it.second })
    }

    @Test
    fun `the TV gets the volume and the start asked for, and how it stands prints no address`() {
        connect()
        tv.sent.clear()
        port.load(listOf(song(1, "a"), song(2, "b")), 42_000, false)
        port.setVolume(0.4f)
        assertEquals(listOf("load a b at 42000 paused", "volume 0.4"), tv.sent)
        val stands = CastStatus(PLAYING, content = "http://192.0.2.1/a", loading = "http://192.0.2.1/b", after = "http://192.0.2.1/c").toString()
        assertEquals(stands, false, "192.0.2.1" in stands)
    }

    /** A screen in sight. */
    private fun screen() = Robolectric.buildActivity(ComponentActivity::class.java).setup()

    private fun connect() {
        tv.told.onStarting("Den")
        tv.told.onStarted("Den", ADDRESS)
        tv.answer()
    }

    private fun load(vararg urls: String) {
        port.load(urls.mapIndexed { index, url -> song(index + 1L, url) }, 0, true)
        tv.shows(PLAYING, urls.first())
        tv.answer()
    }

    private fun connected(vararg urls: String) {
        connect()
        load(*urls)
    }

    private fun song(uid: Long, url: String) = TvSong(uid, url, "audio/mpeg", "t", null, null, null, null)

    /** Google's side, for the tests of what stands on it too. What is put off waits for [runPosted] and [runLate], or goes to [later]. */
    internal class FakeCast(private val later: ((Long, () -> Unit) -> Unit)? = null) : CastSide {
        lateinit var told: CastTold
        var status: CastStatus? = null
        var items = emptyMap<Int, String?>()

        /** Each call it got, in its order. */
        val sent = mutableListOf<String>()
        val removed = mutableListOf<List<Int>>()
        val sought = mutableListOf<Long>()
        var cleared = 0
        val left = mutableListOf<Boolean>()
        val started = CompletableDeferred<Boolean>()
        var starts = 0
        private var picks = 0

        /** Over what each list or card opened, and whether in the dark. */
        val chosen = mutableListOf<Pair<ComponentActivity, Boolean>>()
        val loaded = mutableListOf<List<TvSong>>()
        override var choosing = false

        /** What is open is the list. */
        var list = false
        override val card get() = choosing && !list
        var searching = false
            private set

        /** It has loaded something. */
        private var served = false
        val unanswered get() = waiting.size
        private val waiting = mutableListOf<(CastAnswer) -> Unit>()
        private val posted = mutableListOf<Pair<Long, () -> Unit>>()

        fun shows(state: Int, content: String, idle: Int = 0, loading: String? = null, after: String? = null, positionMs: Long = 0, durationMs: Long = -1) {
            status = CastStatus(state, idle, content, loading, after, positionMs, durationMs)
            told.onStatus()
        }

        /** Answers the oldest call waiting, or the one [at] that place. */
        fun answer(answer: CastAnswer = CastAnswer(CastStatusCodes.SUCCESS), at: Int = 0) {
            assertEquals("a call waits for this answer", true, at in waiting.indices)
            served = served || loaded.isNotEmpty() && answer.status == CastStatusCodes.SUCCESS
            waiting.removeAt(at)(answer)
        }

        /** Answers all that wait, and what is asked because of that; the TV stands as it did. */
        fun answerAll() = repeat(20) { if (waiting.isNotEmpty()) answer() }

        fun runPosted() = runDue { it == 0L }

        /** What was put off, its time come. */
        fun runLate(ms: Long = Long.MAX_VALUE) = runDue { it in 1..ms }

        private fun runDue(due: (Long) -> Boolean) = posted.filter { due(it.first) }.also { posted -= it.toSet() }.forEach { it.second() }

        override fun listen(told: CastTold) {
            this.told = object : CastTold by told {
                override fun onStarting(name: String?, same: Boolean, own: Boolean) {
                    picks++
                    told.onStarting(name, same, own)
                }
            }
        }

        override suspend fun start(): Boolean {
            starts++
            return started.await()
        }

        override fun choose(activity: ComponentActivity, dark: Boolean) {
            chosen += activity to dark
            choosing = true
        }

        override fun load(songs: List<TvSong>, positionMs: Long, play: Boolean, answer: (CastAnswer) -> Unit) {
            loaded += songs
            sent += "load ${songs.joinToString(" ") { it.url }} at $positionMs ${if (play) "playing" else "paused"}"
            wait(answer)
        }

        override fun append(songs: List<TvSong>, answer: (CastAnswer) -> Unit) = queue("append ${songs.joinToString(" ") { it.url }}", answer)

        override fun remove(ids: List<Int>, answer: (CastAnswer) -> Unit) {
            removed += ids
            queue("remove $ids", answer)
        }

        override fun clear(answer: (CastAnswer) -> Unit) {
            cleared++
            queue("clear", answer)
        }

        override fun seek(positionMs: Long, answer: (CastAnswer) -> Unit) {
            sought += positionMs
            queue("seek $positionMs", answer)
        }

        override fun setPlaying(play: Boolean, answer: (CastAnswer) -> Unit) = queue(if (play) "play" else "pause", answer)
        override fun ask(answer: (CastAnswer) -> Unit) {
            sent += "ask"
            wait(answer)
        }

        override fun status() = status
        override fun items() = items
        override fun setVolume(volume: Float) {
            sent += "volume $volume"
        }

        /** Its end comes later, unless another TV was picked by then. */
        override fun leave(stop: Boolean) {
            left += stop
            val of = picks
            post {
                post(50) { if (picks == of) told.onEnded(CastStatusCodes.CANCELED, CastReasonCodes.CAST_CANCELLED) }
            }
        }

        override fun post(delayMs: Long, run: () -> Unit) {
            later?.invoke(delayMs, run) ?: posted.add(delayMs to run)
        }

        override fun search(on: Boolean) {
            searching = on
        }

        /** The TV searched for is there and gets connected, or is only picked so far. */
        fun found(starts: Boolean = true) {
            assertEquals("searched for", true, searching)
            searching = false
            told.onFound()
            if (starts) told.onStarting("Den", same = true, own = true)
        }

        /** A call for what it has loaded: refused before it has loaded or shown anything. */
        private fun queue(call: String, answer: (CastAnswer) -> Unit) {
            sent += call
            if (status == null && !served) post { answer(CastAnswer(CastStatusCodes.INVALID_REQUEST)) } else wait(answer)
        }

        private fun wait(answer: (CastAnswer) -> Unit) {
            waiting += answer
        }
    }

    private class Told : TvEvents {
        val near = mutableListOf<Boolean>()
        val connection = mutableListOf<String>()
        val reports = mutableListOf<TvReport>()
        val failed = mutableListOf<Triple<Long?, Long?, String?>>()
        var failing: () -> Unit = {}
        val refused = mutableListOf<Triple<Long, Boolean, String?>>()
        val volumes = mutableListOf<Float?>()

        override fun onNear(near: Boolean) {
            this.near += near
        }

        override fun onConnecting(name: String?) {
            connection += "connecting $name"
        }

        override fun onConnected(name: String?, address: Inet4Address?, back: Boolean) {
            connection += "connected $name $address $back"
        }

        override fun onBroken() {
            connection += "broken"
        }

        override fun onEnded(asked: Boolean) {
            connection += "ended $asked"
        }

        override fun onReport(report: TvReport) {
            reports += report
        }

        override fun onFailed(uid: Long?, call: Long?, code: String?) {
            failed += Triple(uid, call, code)
            failing()
        }

        override fun onRefused(call: Long, unchanged: Boolean, code: String?) {
            refused += Triple(call, unchanged, code)
        }

        override fun onVolume(volume: Float?) {
            volumes += volume
        }
    }

    private companion object {
        const val PLAYING = MediaStatus.PLAYER_STATE_PLAYING
        const val PAUSED = MediaStatus.PLAYER_STATE_PAUSED
        const val IDLE = MediaStatus.PLAYER_STATE_IDLE
        val ADDRESS = InetAddress.getByName("192.0.2.7") as Inet4Address
    }
}

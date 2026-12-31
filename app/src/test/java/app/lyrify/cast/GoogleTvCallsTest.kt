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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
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
        tv.shows(PAUSED, "b", positionMs = 5_000, durationMs = 60_000)
        assertEquals(TvReport(second, TvDoing.PAUSED, 2, 5_000, durationMs = 60_000), told.reports.lastOrNull())
        assertEquals(emptyList<Any>(), told.refused)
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
    fun `a song that fails later is told by the call that handed it, and a wrong call is no song's failure`() {
        connected("a")
        val append = port.append(listOf(song(2, "b")))
        tv.answer()
        tv.told.onError(MediaError.ERROR_TYPE_INVALID_PLAYER_STATE, "INVALID_PLAYER_STATE")
        assertEquals(emptyList<Any>(), told.failed)
        tv.shows(IDLE, "a", idle = MediaStatus.IDLE_REASON_FINISHED, loading = "b")
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 104")
        assertEquals(listOf(Triple(2L, append, "ERROR 104")), told.failed)
        tv.shows(PLAYING, "a")
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 905")
        assertEquals("the song playing, or a later one", Triple(null, null, "ERROR 905"), told.failed.lastOrNull())
        tv.shows(PLAYING, "somebody's")
        tv.told.onError(MediaError.ERROR_TYPE_ERROR, "ERROR 104")
        assertEquals("a song that isn't KJB's", 2, told.failed.size)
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
        tv.runPosted()
        assertEquals("before the load was answered", emptyList<Any>(), told.refused)
        repeat(2) { tv.answer() }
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
        tv.items = mapOf("a" to 11, "b" to 12)
        val out = port.remove(listOf(1, 2, 3))
        assertEquals("c has no number yet", emptyList<Any>(), tv.removed)
        tv.items = mapOf("a" to 11, "b" to 12, "c" to 13)
        tv.told.onItems()
        assertEquals(listOf(listOf(12, 13)), tv.removed)
        tv.shows(PLAYING, "a")
        tv.answer()
        assertEquals(out, told.reports.lastOrNull()?.answered)
    }

    @Test
    fun `a song the TV no longer has is no fault, and one edited goes by its old address alone`() {
        connected("a", "b", "c")
        tv.items = mapOf("a" to 11, "b" to 12, "c" to 13)
        port.remove(listOf(3))
        tv.answer()
        tv.items = mapOf("a" to 11, "b" to 12)
        val gone = port.remove(listOf(3))
        tv.answer()
        assertEquals(gone, told.reports.lastOrNull()?.answered)

        port.remove(listOf(2))
        port.append(listOf(song(2, "b2")))
        assertEquals(listOf(listOf(13), listOf(12)), tv.removed)
        assertEquals(emptyList<Any>(), told.refused)
    }

    @Test
    fun `a song that perhaps never reached the TV holds up no removal, nor does a new load`() {
        connected("a")
        tv.items = mapOf("a" to 11)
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
        repeat(2) { tv.answer() }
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
        assertEquals(listOf(true), tv.left)
        tv.told.onEnded(0, CastReasonCodes.UNKNOWN_REASON)
        port.leave(stop = true)
        assertEquals("left without a connection", listOf(true), tv.left)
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
    fun `an end is the person's when they stopped it, picked something else or gave up, and nobody's else`() {
        val asked = setOf(CastReasonCodes.CASTING_STOPPED, CastReasonCodes.CASTING_ROUTE_CHANGED, CastReasonCodes.CAST_CANCELLED)
        (0..11).forEach { reason ->
            tv.told.onStarting(null)
            tv.told.onEnded(1, reason)
            assertEquals("reason $reason", "ended ${reason in asked}", told.connection.lastOrNull())
        }
    }

    @Test
    fun `a connection given up while it was coming is let go of when it comes`() {
        tv.told.onStarting("Den")
        port.leave(stop = true)
        tv.told.onStarted("Den", ADDRESS)
        assertEquals(listOf(true, true), tv.left)
        tv.told.onEnded(0, 0)
        assertEquals(listOf("connecting Den", "ended true"), told.connection)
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
        connected("a")
        port.seek(1, 1_000)
        tv.told.onEnded(7, CastReasonCodes.NETWORK_ERROR)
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
        val tap = async { port.pick(ComponentActivity(), dark = true) }
        runCurrent()
        assertEquals(1 to 0, tv.starts to tv.chosen.size)
        assertEquals("a second tap is no failure", true, port.pick(ComponentActivity(), dark = true))
        assertEquals(1 to 0, tv.starts to tv.chosen.size)
        tv.started.complete(true)
        assertEquals(true, tap.await())
        assertEquals(1, tv.chosen.size)
        assertEquals("a tap with the list open", true, port.pick(ComponentActivity(), dark = true))
        assertEquals(1 to 1, tv.starts to tv.chosen.size)
        tv.choosing = false
        assertEquals(true, port.pick(ComponentActivity(), dark = true))
        assertEquals("opened again after it closed", 2, tv.chosen.size)
    }

    @Test
    fun `a library that can't start is told as that, opens nothing, and the next tap tries again`() = runTest {
        tv.started.complete(false)
        repeat(2) { assertEquals(false, port.pick(ComponentActivity(), dark = false)) }
        assertEquals(2 to 0, tv.starts to tv.chosen.size)
    }

    @Test
    fun `the log has each step from the tap to the TV with its time, and no name or address`() = runTest {
        now = 5_000
        tv.started.complete(true)
        port.pick(ComponentActivity(), dark = true)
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

    /** Google's side, for the tests of what stands on it too. */
    internal class FakeCast : CastSide {
        lateinit var told: CastTold
        var status: CastStatus? = null
        var items = emptyMap<String, Int>()
        val removed = mutableListOf<List<Int>>()
        val sought = mutableListOf<Long>()
        var cleared = 0
        val left = mutableListOf<Boolean>()
        val started = CompletableDeferred<Boolean>()
        var starts = 0

        /** Over what each list or card opened, and whether in the dark. */
        val chosen = mutableListOf<Pair<ComponentActivity, Boolean>>()
        val loaded = mutableListOf<List<TvSong>>()
        override var choosing = false
        val unanswered get() = waiting.size
        private val waiting = mutableListOf<(CastAnswer) -> Unit>()
        private val posted = mutableListOf<() -> Unit>()

        fun shows(state: Int, content: String, idle: Int = 0, loading: String? = null, after: String? = null, positionMs: Long = 0, durationMs: Long = -1) {
            status = CastStatus(state, idle, content, loading, after, positionMs, durationMs)
            told.onStatus()
        }

        /** Answers the oldest call waiting, or the one [at] that place. */
        fun answer(answer: CastAnswer = CastAnswer(CastStatusCodes.SUCCESS), at: Int = 0) = waiting.removeAt(at)(answer)

        fun runPosted() = posted.toList().also { posted.clear() }.forEach { it() }

        override fun listen(told: CastTold) {
            this.told = told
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
            wait(answer)
        }

        override fun append(songs: List<TvSong>, answer: (CastAnswer) -> Unit) = wait(answer)
        override fun remove(ids: List<Int>, answer: (CastAnswer) -> Unit) {
            removed += ids
            wait(answer)
        }

        override fun clear(answer: (CastAnswer) -> Unit) {
            cleared++
            wait(answer)
        }

        override fun seek(positionMs: Long, answer: (CastAnswer) -> Unit) {
            sought += positionMs
            wait(answer)
        }

        override fun setPlaying(play: Boolean, answer: (CastAnswer) -> Unit) = wait(answer)
        override fun ask(answer: (CastAnswer) -> Unit) = wait(answer)
        override fun status() = status
        override fun items() = items
        override fun setVolume(volume: Float) = Unit
        override fun leave(stop: Boolean) {
            left += stop
        }

        override fun post(run: () -> Unit) {
            posted += run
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

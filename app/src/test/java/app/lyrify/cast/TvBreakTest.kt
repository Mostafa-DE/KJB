package app.lyrify.cast

import androidx.media3.common.MediaItem
import app.lyrify.audio.FadeRig
import app.lyrify.audio.FakeSlot
import app.lyrify.library.song
import app.lyrify.player.Edit
import app.lyrify.player.EngineListener
import app.lyrify.player.PlaybackEngine
import app.lyrify.player.Projected
import app.lyrify.player.parkAtEnd
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastReasonCodes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.net.Inet4Address
import java.net.InetAddress

/** The phone's Wi-Fi goes while the TV plays: [GoogleTv] and [TvCasting] together, with the library's calls as a real TV showed them. */
@OptIn(ExperimentalCoroutinesApi::class)
class TvBreakTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(60)

    /** On the TV, the second song of [count] playing [from] there, or paused. [cut], the TV goes on by itself and hears nothing. */
    private class Rig(private val test: TestScope, play: Boolean = true, from: Long = 40_000, count: Int = 6) {
        private val scope = CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler))
        val phone = FakeSlot(0, { test.currentTime }, { 200_000 })
        val tv = GoogleTvCallsTest.FakeCast { ms, run ->
            scope.launch {
                delay(ms.coerceAtLeast(1))
                run()
            }
        }
        val songs = MutableStateFlow<TvSongs?>(FakeTvSongs())
        val live = MutableStateFlow(false)
        private val queue = (1L..count).map { Projected(it, song("Songs/Paper Lantern $it.mp3")) }
        private var place = 0 to 0L
        private var heard = 0
        var cut = false

        /** Each song begun since the first, and whether the one before had ended by itself. */
        val started = mutableListOf<Pair<Long, Boolean>>()
        private val port = GoogleTv(tv, { test.currentTime }) {}
        val casting: TvCasting = TvCasting(
            TvParts(port) { _, _ -> songs }, phone, { MediaItem.Builder().setMediaId("${it.uid}").build() }, { false },
            { place = engine.index to engine.positionMs }, { if (engine.loaded.isEmpty()) engine.load(queue, place.first, place.second) },
            live, flowOf(5), {}, scope, { test.currentTime }, tvLog { test.currentTime },
        )
        val engine get() = casting.engine
        val state get() = casting.state.value
        val song get() = engine.loaded[engine.index]
        val there get() = checkNotNull(tv.status).positionMs

        init {
            engine.load(queue, 1, from)
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    started += uid to natural
                }

                // As the player's service does.
                override fun onEnded() = parkAtEnd(engine, following = false)
            })
            engine.setPlayWhenReady(play)
            scope.launch {
                while (true) {
                    delay(FadeRig.STEP_MS)
                    phone.advance()
                    tv.status?.let { if (it.state == PLAYING) tv.status = it.copy(positionMs = it.positionMs + FadeRig.STEP_MS) }
                    if (!cut) hear()
                    assertFalse("two sounds at once", phone.isPlaying && tv.status?.state == PLAYING && !cut)
                }
            }
            tv.told.onNear(true)
            pick("Den")
            phone.calls.clear()
        }

        /** The TV does what it was asked since, and answers. */
        private fun hear() {
            for (call in tv.sent.drop(heard)) {
                heard++
                val load = LOAD.matchEntire(call)?.destructured?.let { (url, at, how) -> CastStatus(if (how == "playing") PLAYING else PAUSED, content = url, positionMs = at.toLong()) }
                tv.status = load ?: when (call) {
                    "play" -> tv.status?.copy(state = PLAYING)
                    "pause" -> tv.status?.copy(state = PAUSED)
                    else -> continue
                }
            }
            if (tv.unanswered == 0) return
            tv.told.onStatus()
            tv.answerAll()
        }

        fun pick(name: String) {
            cut = false
            tv.status = null
            tv.told.onStarting(name)
            tv.told.onStarted(name, HOME)
            run(3_000)
        }

        /** The phone's network goes, and its server with it. */
        fun wifiOff() {
            cut = true
            songs.value = null
            tv.told.onNear(false)
        }

        /** The phone is on its network again, with another server there. */
        fun wifiOn() {
            songs.value = FakeTvSongs()
            tv.told.onNear(true)
        }

        fun ended(status: Int = 2156, reason: Int = CastReasonCodes.CASTING_STOPPED) {
            cut = true
            tv.told.onEnded(status, reason)
        }

        fun run(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        /** The Wi-Fi goes and the library ends the connection, the [first] of the two told first: on a real TV the network's word. */
        fun lost(first: String = "the network's word") {
            if (first == "the end") ended() else wifiOff()
            run(100)
            if (first == "the end") wifiOff() else ended()
            assertEquals(TvState.Lost("Den"), state)
            before = tv.sent.size
            run(1)
        }

        /** The TV is found and its new connection comes about. */
        fun back() {
            tv.found()
            run(500)
            cut = false
            tv.told.onStarted("Den", HOME)
            run(1_000)
        }

        /** The TV goes on by itself to the song after, at [positionMs] there. */
        fun next(positionMs: Long, state: Int = PLAYING, idle: Int = MediaStatus.IDLE_REASON_NONE) {
            val url = tv.sent.takeLastWhile { !LOAD.matches(it) }.first { it.startsWith("append") }.substringAfter("append ")
            tv.status = CastStatus(state, idle, url, positionMs = positionMs)
        }

        /** The loads the TV got since the connection broke last. */
        val loads get() = tv.sent.drop(before).count(LOAD::matches)
        private var before = 0

        /** The place of the last load the TV got. */
        val loadedAt get() = tv.sent.mapNotNull(LOAD::matchEntire).last().groupValues[2].toLong()

        /** The phone stands paused on the song at [place] and stays so. */
        fun assertPaused(place: Long) {
            assertEquals(2L, song)
            assertTrue("${engine.positionMs}, not near $place", engine.positionMs in place - 300..place + 300)
            run(5_000)
            assertFalse("aloud by itself", phone.isPlaying || engine.playWhenReady)
            assertEquals("the phone was started", emptyList<String>(), phone.calls.filter { it == "play true" })
        }
    }

    @Test
    fun `the phone's Wi-Fi gone, the TV is waited for a minute, then the music stands paused at its place, that is said, and another TV picked at once doesn't play by itself`() = runTest {
        for (first in listOf("the network's word", "the end")) {
            val rig = Rig(this)
            rig.run(10_000)
            val place = rig.there
            rig.lost(first)
            rig.run(58_000)
            assertEquals(first, TvState.Lost("Den"), rig.state)
            assertFalse("searched for without a network", rig.tv.searching)
            rig.run(3_000)
            assertEquals(first, TvState.Phone(near = false, left = TvLeft.LOST), rig.state)
            rig.assertPaused(place)
            rig.wifiOn()
            assertFalse("searched for after it was given up", rig.tv.searching)
            rig.pick("Hall")
            assertEquals(TvState.On("Hall"), rig.state)
            assertEquals("the music goes over at its place", 2L, rig.song)
            assertFalse("$first first: taken for the person's own change of TVs", rig.engine.playWhenReady)
        }
    }

    @Test
    fun `an end nobody asked for with the Wi-Fi there is a lost connection too, and nothing is searched for`() = runTest {
        val rig = Rig(this)
        rig.run(10_000)
        val place = rig.there
        rig.ended(status = 2154)
        rig.run(1_900)
        assertEquals(TvState.Lost("Den"), rig.state)
        rig.run(200)
        assertEquals(TvState.Phone(near = true, left = TvLeft.LOST), rig.state)
        assertFalse(rig.tv.searching)
        rig.assertPaused(place)
    }

    @Test
    fun `the Wi-Fi back after 20 s, the same TV is found and followed at its own place, its songs handed over anew`() = runTest {
        for (first in listOf("the network's word", "the end")) {
            val rig = Rig(this)
            rig.run(10_000)
            val place = rig.there
            rig.lost(first)
            rig.run(20_000)
            assertFalse(rig.tv.searching)
            rig.wifiOn()
            assertTrue(first, rig.tv.searching)
            rig.run(1_000)
            assertEquals(TvState.Lost("Den"), rig.state)
            rig.back()
            assertEquals(first, TvState.On("Den"), rig.state)
            assertEquals(2L, rig.song)
            assertTrue("$first first: handed over at ${rig.loadedAt}, it broke at $place", rig.loadedAt in place + 21_000..place + 23_000)
            assertTrue("${rig.engine.positionMs}, the TV at ${rig.there}", rig.engine.isPlaying && rig.engine.positionMs in rig.there - 300..rig.there + 300)
            rig.run(70_000)
            assertEquals("the wait is over", TvState.On("Den"), rig.state)
            assertEquals("the phone was started", emptyList<String>(), rig.phone.calls.filter { it == "play true" })
        }
    }

    @Test
    fun `the TV gone on to the next song meanwhile is followed there`() = runTest {
        val rig = Rig(this)
        rig.lost()
        rig.run(10_000)
        rig.next(5_000)
        rig.wifiOn()
        rig.run(1_000)
        rig.back()
        assertEquals(TvState.On("Den"), rig.state)
        assertEquals(3L, rig.song)
        assertTrue("${rig.loadedAt}", rig.engine.isPlaying && rig.loadedAt in 6_000L..8_000L)
        assertEquals("the song before was far from its end", listOf(3L to false), rig.started)

        val ended = Rig(this, from = 180_000)
        ended.lost()
        ended.run(20_000)
        ended.next(2_000)
        ended.wifiOn()
        ended.back()
        assertEquals("it ended by itself while the phone was gone", listOf(3L to true), ended.started)
    }

    @Test
    fun `what a TV just come back seems to do before it has answered moves nothing`() = runTest {
        val rig = Rig(this)
        rig.run(10_000)
        val place = rig.there
        rig.lost()
        rig.run(20_000)
        rig.wifiOn()
        rig.tv.found()
        rig.tv.told.onStarted("Den", HOME)
        val stands = rig.tv.status
        rig.tv.status = null
        rig.tv.told.onStatus()
        rig.tv.status = stands
        rig.cut = false
        rig.run(1_000)
        assertTrue("${rig.loadedAt}, it broke at $place", rig.engine.isPlaying && rig.loadedAt in place + 20_000..place + 21_000)
    }

    @Test
    fun `a break told as one that ends only after the Wi-Fi is back is searched for at once`() = runTest {
        val rig = Rig(this)
        rig.wifiOff()
        rig.tv.told.onBroken(2016)
        rig.run(5_000)
        rig.wifiOn()
        rig.run(1_000)
        assertFalse("the library tries by itself still", rig.tv.searching)
        rig.ended()
        assertFalse("from inside the library's own call", rig.tv.searching)
        rig.run(1)
        assertEquals(TvState.Lost("Den") to true, rig.state to rig.tv.searching)
        rig.back()
        assertEquals(TvState.On("Den"), rig.state)
    }

    @Test
    fun `paused stays paused, before the break, by the TV's remote or on the phone meanwhile`() = runTest {
        for (how in listOf("before", "remote", "phone")) {
            val rig = Rig(this, play = how != "before")
            rig.lost()
            rig.run(5_000)
            if (how == "remote") rig.tv.status = rig.tv.status?.copy(state = PAUSED)
            if (how == "phone") rig.engine.setPlayWhenReady(false)
            val place = rig.there
            rig.wifiOn()
            rig.back()
            assertEquals(how, TvState.On("Den"), rig.state)
            assertFalse(how, rig.engine.playWhenReady)
            assertEquals(how, PAUSED, rig.tv.status?.state)
            assertTrue("$how: ${rig.loadedAt}, the TV at $place", rig.loadedAt in place..place + 1_000)
        }
    }

    @Test
    fun `a song the TV couldn't go on with while the phone was gone is nobody's fault, and the music goes on where it broke`() = runTest {
        for (how in listOf("failed", "nothing there")) {
            val rig = Rig(this)
            rig.run(10_000)
            val place = rig.there
            rig.lost()
            if (how == "failed") rig.next(0, IDLE, MediaStatus.IDLE_REASON_ERROR) else rig.tv.status = null
            rig.run(5_000)
            rig.wifiOn()
            rig.back()
            assertEquals(how, TvState.On("Den"), rig.state)
            assertEquals(how, 2L, rig.song)
            assertTrue("$how: ${rig.loadedAt}, it broke at $place", rig.engine.isPlaying && rig.loadedAt in place - 300..place + 300)
            assertEquals("$how: the songs after it", 4, rig.tv.sent.takeLastWhile { !LOAD.matches(it) }.count { it.startsWith("append") })
        }
    }

    @Test
    fun `a song that must have ended while the phone was gone is not played over`() = runTest {
        // The next one failed there, for want of the phone, or nothing is there any more.
        for (how in listOf("failed", "nothing there")) {
            val rig = Rig(this, from = 180_000)
            rig.lost()
            if (how == "failed") rig.next(0, IDLE, MediaStatus.IDLE_REASON_ERROR) else rig.tv.status = null
            rig.run(20_000)
            rig.wifiOn()
            rig.back()
            assertEquals(how, listOf(3L to true), rig.started)
            assertEquals(how, 0L to 1, rig.loadedAt to rig.loads)
            assertTrue(how, rig.state == TvState.On("Den") && rig.engine.isPlaying)
        }

        val last = Rig(this, from = 180_000, count = 2)
        last.lost()
        last.tv.status = null
        last.run(20_000)
        last.wifiOn()
        last.back()
        last.run(5_000)
        assertEquals("the queue is over: it waits at its first song", listOf(1L to false), last.started)
        assertFalse("aloud by itself", last.engine.playWhenReady || last.tv.status?.state == PLAYING || last.phone.isPlaying)
        assertEquals(0L, last.engine.positionMs)
    }

    @Test
    fun `a song that failed itself near its end while the phone was gone has not ended, and goes on where it broke`() = runTest {
        val rig = Rig(this, from = 180_000)
        val place = rig.there
        rig.lost()
        rig.tv.status = rig.tv.status?.copy(state = IDLE, idle = MediaStatus.IDLE_REASON_ERROR)
        rig.run(20_000)
        rig.wifiOn()
        rig.back()
        assertEquals("told as ended", emptyList<Pair<Long, Boolean>>(), rig.started)
        assertEquals(2L to 1, rig.song to rig.loads)
        assertTrue("${rig.loadedAt}, it broke at $place", rig.engine.isPlaying && rig.loadedAt in place - 300..place + 300)
    }

    @Test
    fun `a place sought during the break is where the music goes on, however long that was`() = runTest {
        val rig = Rig(this)
        rig.ended()
        rig.engine.seek(1, 190_000)
        rig.run(100)
        rig.wifiOff()
        rig.tv.status = null
        rig.run(20_000)
        rig.wifiOn()
        rig.back()
        assertEquals("2 at 190000", "${rig.song} at ${rig.loadedAt}")
        assertEquals(emptyList<Pair<Long, Boolean>>(), rig.started)
    }

    @Test
    fun `another song or queue chosen during the break is what plays there, once, wherever the TV is by then`() = runTest {
        val tide = (11L..13L).map { Projected(it, song("Songs/Tide Bell $it.mp3")) }
        val choices = listOf<Triple<String, PlaybackEngine.() -> Unit, String>>(
            Triple("Next", { seek(2, 0) }, "3 at 0"),
            Triple("a jump", { jump(4, 10_000) }, "5 at 10000"),
            Triple("a new queue", { load(tide, 1, 0) }, "12 at 0"),
            Triple("the song playing taken out", { apply(Edit.Remove(1)) }, "3 at 0"),
        )
        for ((what, choose, chosen) in choices) {
            val rig = Rig(this)
            rig.lost()
            rig.run(5_000)
            rig.next(5_000)
            rig.engine.choose()
            assertFalse(what, rig.phone.isPlaying)
            rig.run(5_000)
            rig.wifiOn()
            rig.back()
            rig.run(5_000)
            assertEquals(what, chosen, "${rig.tv.loaded.last().first().uid} at ${rig.loadedAt}")
            assertEquals("$what: loads", 1, rig.loads)
            assertEquals("$what: plays", listOf(rig.song to false), rig.started)
            assertTrue(what, rig.state == TvState.On("Den") && rig.engine.isPlaying)
        }
    }

    @Test
    fun `a song added or taken out after the one playing during the break changes only what comes next`() = runTest {
        val bell = Projected(20, song("Songs/Tide Bell.mp3"))
        for ((what, edit, next) in listOf(Triple("added", Edit.Insert(2, listOf(bell)), 20L), Triple("taken out", Edit.Remove(2), 4L))) {
            val rig = Rig(this)
            rig.run(10_000)
            val place = rig.there
            rig.lost()
            rig.engine.apply(edit)
            rig.run(5_000)
            rig.wifiOn()
            rig.back()
            assertEquals(what, 2L, rig.song)
            assertTrue("$what: ${rig.loadedAt}, it broke at $place", rig.loads == 1 && rig.loadedAt in place + 5_000..place + 7_000)
            assertEquals(what, emptyList<Pair<Long, Boolean>>(), rig.started)
            rig.next(100)
            rig.run(6_000)
            assertEquals("$what: what comes next", listOf(next to false), rig.started)
        }
    }

    @Test
    fun `the TV's answer before the phone's server is there, or a server that is another one again, makes one load at the TV's place`() = runTest {
        for (how in listOf("no server yet", "another server")) {
            val rig = Rig(this)
            rig.run(10_000)
            val place = rig.there
            rig.lost()
            rig.run(20_000)
            if (how == "another server") rig.wifiOn() else rig.tv.told.onNear(true)
            rig.tv.found()
            rig.tv.told.onStarted("Den", HOME)
            rig.run(500)
            rig.songs.value = null
            rig.cut = false
            rig.run(1_000)
            assertEquals("$how: with nothing to load it from", 0, rig.loads)
            rig.songs.value = FakeTvSongs(readMs = 2_000)
            rig.run(3_000)
            assertEquals(how, 2L to 1, rig.song to rig.loads)
            assertTrue("$how: ${rig.loadedAt}, it broke at $place", rig.engine.isPlaying && rig.loadedAt in place + 20_000..place + 22_000)
            rig.run(10_000)
            assertEquals("$how: the songs after it", 4, rig.tv.sent.takeLastWhile { !LOAD.matches(it) }.count { it.startsWith("append") })
            assertEquals(how, emptyList<Pair<Long, Boolean>>(), rig.started)
        }
    }

    @Test
    fun `a TV that doesn't come back is searched for till the minute is over, never without a network`() = runTest {
        val rig = Rig(this)
        rig.run(10_000)
        val place = rig.there
        rig.lost()
        rig.run(10_000)
        rig.wifiOn()
        rig.tv.told.onNear(false)
        assertFalse("without a network", rig.tv.searching)
        rig.tv.told.onNear(true)
        rig.run(49_000)
        assertEquals(TvState.Lost("Den") to true, rig.state to rig.tv.searching)
        rig.run(2_000)
        assertEquals(TvState.Phone(near = true, left = TvLeft.LOST) to false, rig.state to rig.tv.searching)
        rig.assertPaused(place)
    }

    @Test
    fun `a new connection that fails says nothing, and the TV is looked for again 5 s later, as long as the minute lasts`() = runTest {
        val rig = Rig(this)
        rig.lost()
        rig.wifiOn()
        rig.tv.found()
        rig.run(500)
        rig.ended(status = 7, reason = CastReasonCodes.NETWORK_ERROR)
        assertEquals(TvState.Lost("Den") to false, rig.state to rig.tv.searching)
        rig.run(4_900)
        assertFalse(rig.tv.searching)
        rig.run(200)
        assertTrue("tried once only", rig.tv.searching)
        rig.back()
        assertEquals(TvState.On("Den"), rig.state)

        rig.lost()
        rig.wifiOn()
        rig.tv.found()
        rig.ended(status = 7, reason = CastReasonCodes.NETWORK_ERROR)
        rig.run(60_000)
        assertEquals(TvState.Phone(near = true, left = TvLeft.LOST) to false, rig.state to rig.tv.searching)
    }

    @Test
    fun `another TV picked during the break ends it, and the same one picked by hand is the connection come back`() = runTest {
        val rig = Rig(this)
        rig.run(10_000)
        val place = rig.there
        rig.lost()
        rig.wifiOn()
        rig.pick("Hall")
        assertEquals(TvState.On("Hall") to false, rig.state to rig.tv.searching)
        assertFalse("aloud by itself", rig.engine.playWhenReady)
        assertTrue("${rig.loadedAt}, it broke at $place", rig.song == 2L && rig.loadedAt in place - 300..place + 300)

        val same = Rig(this)
        same.lost()
        same.wifiOn()
        same.tv.told.onStarting("Den", same = true)
        assertFalse("searched for on", same.tv.searching)
        same.cut = false
        same.tv.told.onStarted("Den", HOME)
        same.run(1_000)
        assertEquals(TvState.On("Den"), same.state)
        assertTrue(same.engine.isPlaying)

        // The Wi-Fi was there all along, and the new connection takes its time.
        val slow = Rig(this)
        slow.ended(status = 2154)
        slow.run(500)
        slow.tv.told.onStarting("Den", same = true)
        slow.run(3_000)
        assertEquals("given up as it was coming", TvState.Lost("Den"), slow.state)
        slow.cut = false
        slow.tv.told.onStarted("Den", HOME)
        slow.run(1_000)
        assertTrue(slow.state == TvState.On("Den") && slow.engine.isPlaying)
    }

    @Test
    fun `the same TV picked by hand with the Wi-Fi there all along, and no connection coming about, is given up at once`() = runTest {
        val rig = Rig(this)
        rig.run(10_000)
        val place = rig.there
        rig.ended(status = 2154)
        rig.run(500)
        rig.tv.told.onStarting("Den", same = true)
        rig.run(3_000)
        rig.ended(status = 7, reason = CastReasonCodes.NETWORK_ERROR)
        assertEquals(TvState.Phone(near = true, left = TvLeft.LOST) to false, rig.state to rig.tv.searching)
        rig.assertPaused(place)

        val called = Rig(this)
        called.run(10_000)
        val there = called.there
        called.ended(status = 2154)
        called.run(500)
        called.tv.told.onStarting("Den", same = true)
        called.ended(status = CastStatusCodes.CANCELED, reason = CastReasonCodes.CAST_CANCELLED)
        assertEquals("called off by the person", TvState.Phone(near = true, left = null) to false, called.state to called.tv.searching)
        called.assertPaused(there)
        assertFalse("searched for later", called.tv.searching)
    }

    @Test
    fun `the TV picked again right after it was given up as it came back is a new pick`() = runTest {
        val rig = Rig(this)
        rig.lost()
        rig.wifiOn()
        rig.tv.found()
        rig.casting.leave()
        rig.tv.status = null
        rig.tv.told.onStarting("Den", same = true)
        assertEquals(TvState.Connecting("Den"), rig.state)
        rig.cut = false
        rig.tv.told.onStarted("Den", HOME)
        rig.run(3_000)
        assertEquals(TvState.On("Den"), rig.state)
        assertFalse(rig.engine.playWhenReady)
    }

    @Test
    fun `a TV found and given up before its connection has begun stays given up, and the person's own pick right after works`() = runTest {
        for (how in listOf("the person", "the minute", "a Camp")) {
            val rig = Rig(this)
            rig.lost()
            rig.run(50_000)
            rig.wifiOn()
            rig.tv.found(starts = false)
            when (how) {
                "the person" -> rig.casting.leave()
                // To the millisecond: what the leave has put off is not done yet.
                "the minute" -> rig.run(9_999)
                else -> rig.live.value = true
            }
            val left = rig.state
            assertTrue("$how: $left", left is TvState.Phone && rig.tv.left.size == 1)
            rig.tv.told.onStarting("Den", same = true, own = true)
            assertEquals("$how: taken for a new pick", left, rig.state)
            rig.tv.told.onStarted("Den", HOME)
            assertEquals("$how: let go of", 2 to false, rig.tv.left.size to rig.tv.left.last())
            rig.run(3_000)
            assertEquals(how, left, rig.state)
            assertFalse("$how: aloud by itself", rig.phone.isPlaying || rig.engine.playWhenReady)
            assertEquals("$how: the music went over", 0, rig.loads)
            rig.live.value = false
            rig.pick("Den")
            assertEquals("$how: the person's own pick", TvState.On("Den"), rig.state)
        }

        // Picked before the end of the one given up is told.
        val rig = Rig(this)
        rig.lost()
        rig.wifiOn()
        rig.tv.found(starts = false)
        rig.casting.leave()
        rig.tv.told.onStarting("Den", same = true, own = true)
        rig.tv.told.onStarting("Den", same = true)
        assertEquals(TvState.Connecting("Den"), rig.state)
        rig.cut = false
        rig.tv.status = null
        rig.tv.told.onStarted("Den", HOME)
        rig.run(3_000)
        assertEquals(TvState.On("Den"), rig.state)
    }

    @Test
    fun `Google's list or card closed during a break is no Stop for the next one`() = runTest {
        for (card in listOf(false, true)) {
            val rig = Rig(this)
            rig.lost()
            rig.wifiOn()
            rig.tv.told.onClosed(card)
            rig.back()
            assertEquals("card $card", TvState.On("Den"), rig.state)
            rig.lost()
        }
    }

    @Test
    fun `Play during the break waits for the TV, and the music asked back ends the search and plays on the phone at Play alone`() = runTest {
        val rig = Rig(this, play = false)
        rig.lost()
        rig.wifiOn()
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertEquals(TvState.Lost("Den") to true, rig.state to rig.tv.searching)
        assertFalse("two players", rig.phone.isPlaying)
        rig.back()
        assertTrue("on the TV", rig.state == TvState.On("Den") && rig.engine.isPlaying)

        rig.phone.calls.clear()
        rig.lost()
        rig.wifiOn()
        val place = rig.engine.positionMs
        rig.casting.leave()
        assertEquals(TvState.Phone(near = true) to false, rig.state to rig.tv.searching)
        rig.assertPaused(place)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertTrue(rig.phone.isPlaying)
    }

    @Test
    fun `a Camp that begins during the break, or the service's end, ends the search, and a TV that comes then is let go of`() = runTest {
        val rig = Rig(this)
        rig.lost()
        rig.wifiOn()
        rig.live.value = true
        assertEquals(TvState.Phone(near = true, left = TvLeft.CAMP) to false, rig.state to rig.tv.searching)

        val late = Rig(this)
        late.lost()
        late.wifiOn()
        late.tv.found()
        late.live.value = true
        assertEquals("given up while it was coming", 1, late.tv.left.size)
        late.tv.told.onStarted("Den", HOME)
        assertEquals("nobody knows yet whose music is there", false, late.tv.left.last())
        assertEquals(2, late.tv.left.size)
        assertEquals(TvState.Phone(near = true, left = TvLeft.CAMP), late.state)

        val over = Rig(this)
        over.lost()
        over.wifiOn()
        over.casting.stop()
        assertFalse("searched for by nobody", over.tv.searching)
    }

    @Test
    fun `a second break after the first has a minute of its own and comes back too`() = runTest {
        val rig = Rig(this)
        rig.lost()
        rig.run(40_000)
        rig.wifiOn()
        rig.back()
        rig.run(5_000)
        val place = rig.there
        rig.lost()
        rig.run(50_000)
        assertEquals(TvState.Lost("Den"), rig.state)
        rig.wifiOn()
        rig.back()
        assertEquals(TvState.On("Den"), rig.state)
        assertTrue("${rig.loadedAt}, it broke at $place", rig.engine.isPlaying && rig.loadedAt in place + 50_000..place + 52_000)
    }

    @Test
    fun `a break before the TV has answered after the first counts the time since that one`() = runTest {
        val rig = Rig(this, from = 180_000)
        rig.lost()
        rig.run(20_000)
        rig.next(2_000)
        rig.wifiOn()
        rig.tv.found()
        rig.tv.told.onStarted("Den", HOME)
        rig.run(200)
        rig.lost()
        rig.run(1_000)
        rig.wifiOn()
        rig.back()
        assertEquals("it ended by itself meanwhile", listOf(3L to true), rig.started)
        assertTrue("${rig.loadedAt}", rig.engine.isPlaying && rig.loadedAt in 3_000L..5_000L)
    }

    @Test
    fun `Stop on Google's card is the person's, nothing is said, and another TV picked at once plays on`() = runTest {
        for (open in listOf(true, false)) {
            val rig = Rig(this)
            rig.run(10_000)
            val place = rig.there
            if (open) rig.tv.choosing = true else rig.tv.told.onClosed(card = true)
            rig.run(400)
            rig.ended()
            assertEquals("open $open", TvState.Phone(near = true), rig.state)
            rig.tv.choosing = false
            rig.pick("Hall")
            assertEquals(TvState.On("Hall"), rig.state)
            assertTrue("open $open", rig.engine.isPlaying)
            assertTrue("${rig.there}", rig.there in place..place + 5_000)
        }
    }

    @Test
    fun `Google's list has no Stop, so a connection that ends under it in a break is said as lost, and Stop on the card in a break is the person's`() = runTest {
        for (at in listOf("the list", "the list just closed", "the list, the TV picked again", "the card")) {
            val rig = Rig(this)
            rig.run(10_000)
            val again = at == "the list, the TV picked again"
            if (again) rig.ended(status = 2154) else rig.tv.told.onBroken(2016)
            rig.cut = true
            rig.run(500)
            assertEquals(at, TvState.Lost("Den"), rig.state)
            if (again) rig.tv.told.onStarting("Den", same = true)
            if (at == "the list just closed") {
                rig.tv.told.onClosed(card = false)
            } else {
                rig.tv.choosing = true
                rig.tv.list = at != "the card"
            }
            rig.ended()
            rig.run(2_100)
            assertEquals(at, TvState.Phone(near = true, left = if (at == "the card") null else TvLeft.LOST), rig.state)
        }
    }

    private companion object {
        const val PLAYING = MediaStatus.PLAYER_STATE_PLAYING
        const val PAUSED = MediaStatus.PLAYER_STATE_PAUSED
        const val IDLE = MediaStatus.PLAYER_STATE_IDLE
        val LOAD = Regex("""load (\S+).* at (\d+) (playing|paused)""")
        val HOME = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address
    }
}

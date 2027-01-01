package app.lyrify.cast

import androidx.media3.common.MediaItem
import app.lyrify.audio.FadeRig
import app.lyrify.audio.FakeSlot
import app.lyrify.library.song
import app.lyrify.player.Projected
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
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

/** Two kinds of TVs behind one port ([BothTvs]): the one picked last is asked and heard, the other one neither. */
@OptIn(ExperimentalCoroutinesApi::class)
class BothTvsTest {
    private class Rig(private val test: TestScope, withCast: Boolean = true) : TvEvents {
        val scope = CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler))
        val cast = FakeTv(scope, { test.currentTime })
        val dlna = FakeTv(scope, { test.currentTime })
        val home = MutableStateFlow(false)
        val picked = mutableListOf<DlnaDevice>()
        var made = 0
        val waits = MutableStateFlow(false)
        val both = BothTvs({ cast.takeIf { withCast } }, { made++; DlnaPort(dlna, waits) { picked += it; dlna.picked() } }, home, scope)
        val told = mutableListOf<String>()

        override fun onNear(near: Boolean) = tell("near $near")
        override fun onConnecting(name: String?) = tell("connecting $name")
        override fun onConnected(name: String?, address: Inet4Address?, back: Boolean) = tell("connected $name $back")
        override fun onBroken() = tell("broken")
        override fun onEnded(asked: Boolean) = tell("ended $asked")
        override fun onReport(report: TvReport) = tell("report ${report.answered} ${report.doing}")
        override fun onFailed(uid: Long?, call: Long?, code: String?) = tell("failed $uid $call")
        override fun onRefused(call: Long, unchanged: Boolean, code: String?) = tell("refused $call $unchanged")
        override fun onVolume(volume: Float?) = tell("volume $volume")

        private fun tell(what: String) {
            told += what
        }

        fun run(ms: Long = 2_000) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        fun pickCast() {
            cast.events.onConnecting("Hall")
            cast.events.onConnected("Hall", HOME, back = false)
        }

        fun pickDlna(connected: Boolean = true) {
            both.connect(DEN)
            dlna.events.onConnecting("Den")
            if (connected) dlna.events.onConnected("Den", HOME, back = false)
        }

        /** What was told since the last time, once. */
        fun news(): List<String> = told.toList().also { told.clear() }
    }

    // TEST CHANGED (4.7.1): whether a TV can be picked is the phone's own network's word, no longer Google's side's.
    @Test
    fun `with a Cast TV alone every call and every word goes through as it is, and nothing of DLNA is made`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        rig.home.value = true
        rig.pickCast()
        assertEquals(1L, rig.both.load(listOf(SONG), 5_000, play = true))
        rig.run()
        assertEquals(2L, rig.both.setPlaying(false))
        rig.both.setVolume(0.5f)
        rig.run()
        rig.cast.events.onVolume(0.5f)
        rig.cast.events.onFailed(1, 1, "refused")
        rig.cast.events.onRefused(2, unchanged = true, "refused")
        rig.cast.events.onBroken()
        rig.cast.events.onConnected("Hall", HOME, back = true)
        rig.both.leave(stop = true)
        rig.run()
        assertEquals(listOf("load [1] 5000 true", "play false", "volume 0.5", "leave true"), rig.cast.calls)
        assertEquals(
            listOf("near false", "near true", "connecting Hall", "connected Hall false", "report 1 LOADING", "report 1 PLAYING", "report 2 PAUSED", "volume 0.5", "failed 1 1", "refused 2 true", "broken", "connected Hall true", "ended true"),
            rig.news(),
        )
        assertEquals("a DLNA side", 0, rig.made)
    }

    @Test
    fun `a TV of the other kind picked ends the first one before anything is told of the new one, and only the new one is asked and heard`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        rig.pickCast()
        rig.news()
        rig.both.connect(DEN)
        assertEquals("ended at once, once", listOf("ended true"), rig.news())
        assertEquals("the first one's music ends", listOf("leave true"), rig.cast.calls)
        rig.dlna.events.onConnecting("Den")
        rig.dlna.events.onConnected("Den", HOME, back = false)
        rig.cast.taken()
        rig.cast.events.onVolume(0.9f)
        rig.cast.events.onBroken()
        rig.cast.events.onFailed(1, 1, "refused")
        rig.run()
        assertEquals("its own end is no news", listOf("connecting Den", "connected Den false"), rig.news())
        rig.both.load(listOf(SONG), 0, play = true)
        rig.both.setVolume(0.2f)
        rig.run()
        assertEquals(listOf("load [1] 0 true", "volume 0.2"), rig.dlna.calls)
        assertEquals(listOf("leave true"), rig.cast.calls)

        rig.news()
        rig.pickCast()
        assertEquals(listOf("ended true", "connecting Hall", "connected Hall false"), rig.news())
        assertEquals("leave true", rig.dlna.calls.last())
        assertEquals("no DLNA TV is picked any more", null, rig.both.card.value)
        rig.run()
        assertEquals(emptyList<String>(), rig.news())
    }

    @Test
    fun `volume 0 goes to no TV that is at 0 already, as a muted one counts, but to one that a key has just made louder, or that hasn't said`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        for (tv in listOf(rig.cast, rig.dlna)) {
            fun pick() = if (tv === rig.cast) rig.pickCast() else rig.pickDlna()
            fun sent(vararg volumes: Float): List<String> {
                tv.calls.clear()
                volumes.forEach(rig.both::setVolume)
                return tv.calls.toList()
            }
            pick()
            tv.events.onVolume(0f)
            assertEquals("at 0", emptyList<String>(), sent(0f, 0f))
            assertEquals("up and down at once", listOf("volume 0.05", "volume 0.0"), sent(0.05f, 0f, 0f))
            tv.events.onVolume(0.5f)
            assertEquals("it didn't follow", listOf("volume 0.0"), sent(0f))
            tv.events.onVolume(0f)
            pick()
            assertEquals("the next TV", listOf("volume 0.0"), sent(0f))
        }
    }

    @Test
    fun `a call's number is greater than every one before, whichever TV it went to, and the answers bear it`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        rig.pickCast()
        assertEquals(listOf(1L, 2L, 3L), List(3) { rig.both.ask() })
        rig.pickDlna()
        rig.news()
        assertEquals(4L, rig.both.load(listOf(SONG), 0, play = true))
        rig.dlna.next = FakeTv.Fate.REFUSED
        assertEquals(5L, rig.both.setPlaying(false))
        rig.dlna.events.onFailed(1, 1, "refused")
        rig.run()
        assertEquals(listOf("failed 1 4", "report 4 LOADING", "refused 5 true", "report 5 LOADING", "report 5 PLAYING"), rig.news())
        rig.pickCast()
        rig.news()
        assertEquals(6L, rig.both.ask())
        rig.run()
        assertEquals("report 6 IDLE", rig.news().last())
        rig.pickDlna()
        assertEquals(7L, rig.both.ask())
    }

    // TEST CHANGED (4.7.1): with Google's side too it is the phone's own network that says so.
    @Test
    fun `the phone's own network says whether a TV can be picked, with Google's side and without`() = runTest {
        for (withCast in listOf(true, false)) {
            val rig = Rig(this, withCast)
            rig.home.value = true
            rig.both.listen(rig)
            assertEquals("Google's side: $withCast", "near true", rig.news().lastOrNull())
            rig.home.value = false
            assertEquals("Google's side: $withCast", listOf("near false"), rig.news())
            rig.home.value = true
            rig.both.listen(null)
            rig.news()
            rig.both.listen(rig)
            assertEquals("told at once to a new listener", listOf("near true"), rig.news())
            assertEquals("a DLNA side before a pick", 0, rig.made)
            rig.pickDlna()
            rig.news()
            rig.dlna.events.onNear(false)
            if (withCast) rig.cast.events.onNear(false)
            assertEquals("a TV's own word", emptyList<String>(), rig.news())
        }
    }

    @Test
    fun `the card knows the DLNA TV from its pick to its end, and Stop on it is told as the person's own`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        assertEquals(null, rig.both.card.value)
        rig.pickDlna(connected = false)
        assertEquals(DlnaCard(connected = false), rig.both.card.value)
        rig.dlna.events.onConnected("Den", HOME, back = false)
        rig.dlna.events.onVolume(0.4f)
        assertEquals(DlnaCard(connected = true, volume = 0.4f), rig.both.card.value)
        rig.dlna.events.onVolume(null)
        rig.dlna.events.onBroken()
        assertEquals(DlnaCard(connected = false), rig.both.card.value)
        rig.news()
        rig.both.leaveDlna()
        rig.both.leaveDlna()
        assertEquals("left at once, once", null to listOf("leave true"), rig.both.card.value to rig.dlna.calls)
        rig.run()
        assertEquals(listOf("ended true"), rig.news())

        rig.pickDlna()
        rig.dlna.events.onEnded(asked = false)
        assertEquals("gone by itself", null, rig.both.card.value)
    }

    @Test
    fun `a DLNA TV picked again in a break is back without connecting anew, and its card goes with its end`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        rig.pickDlna()
        rig.dlna.events.onBroken()
        rig.both.connect(DEN)
        rig.dlna.events.onConnected("Den", HOME, back = true)
        assertEquals(DlnaCard(connected = true), rig.both.card.value)
        rig.dlna.events.onEnded(asked = false)
        assertEquals(null, rig.both.card.value)
        rig.pickCast()
        assertEquals("let go of, though it has ended", emptyList<String>(), rig.dlna.calls)
    }

    @Test
    fun `a DLNA TV that may be asking for a yes is told as such while it is the one picked`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        rig.pickDlna()
        assertFalse(rig.both.waitsForYes.value)
        rig.waits.value = true
        assertTrue(rig.both.waitsForYes.value)
        rig.waits.value = false
        assertFalse("answered", rig.both.waitsForYes.value)
        rig.waits.value = true
        rig.both.leaveDlna()
        assertFalse("left", rig.both.waitsForYes.value)
    }

    @Test
    fun `a TV that somebody else took is let go of as the engine says, and not stopped by its card`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        rig.pickDlna()
        rig.both.leave(stop = false)
        // What the list does once the card is gone.
        rig.both.leaveDlna()
        assertEquals(listOf("leave false"), rig.dlna.calls)
    }

    // TEST CHANGED (4.7.1): the end comes with the pick, as DlnaPort promises.
    @Test
    fun `another DLNA TV picked before the end of the one before has come keeps its card, and the end is told first`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        rig.pickDlna()
        rig.both.leave(stop = true)
        rig.news()
        rig.both.connect(DEN)
        assertEquals(listOf("ended true") to DlnaCard(), rig.news() to rig.both.card.value)
        rig.dlna.events.onConnecting("Den")
        rig.dlna.events.onConnected("Den", HOME, back = false)
        rig.run()
        assertEquals(listOf("connecting Den", "connected Den false") to DlnaCard(connected = true), rig.news() to rig.both.card.value)
    }

    @Test
    fun `a TV already let go of is not let go of again as one of the other kind is picked, so somebody else's music on it is not stopped`() = runTest {
        val rig = Rig(this)
        rig.both.listen(rig)
        rig.pickDlna()
        rig.both.leave(stop = false)
        rig.pickCast()
        assertEquals(listOf("leave false"), rig.dlna.calls)
        assertEquals(listOf("ended true", "connecting Hall", "connected Hall false"), rig.news().takeLast(3))
        rig.both.leave(stop = false)
        rig.both.connect(DEN)
        assertEquals(listOf("leave false"), rig.cast.calls)
        rig.pickCast()
        assertEquals("a new pick is one to let go of again", listOf("leave false", "leave true"), rig.dlna.calls)
    }

    /** The player's engine over both kinds, its second song playing on the phone from 40 s; no two of the three are ever aloud at once. */
    private inner class Music(test: TestScope, val rig: Rig = Rig(test), google: TvPort? = null) {
        val phone = FakeSlot(0, { test.currentTime }, { 200_000 })
        private val queue = (1L..6L).map { Projected(it, song("Songs/Paper Lantern $it.mp3")) }
        private var place = 0 to 0L
        val both = if (google == null) rig.both else BothTvs({ google }, { DlnaPort(rig.dlna, rig.waits) { rig.dlna.picked() } }, rig.home, rig.scope)
        val casting: TvCasting = TvCasting(
            TvParts(both) { _, fetched ->
                rig.cast.onFetch = fetched
                rig.dlna.onFetch = fetched
                MutableStateFlow(FakeTvSongs())
            },
            phone, { MediaItem.Builder().setMediaId("${it.uid}").build() }, { false }, ::keep, ::sync,
            MutableStateFlow(false), flowOf(5), {}, rig.scope, { test.currentTime }, tvLog { test.currentTime },
        )

        init {
            rig.scope.launch {
                while (true) {
                    delay(FadeRig.STEP_MS)
                    phone.advance()
                    assertTrue("two sounds at once", listOf(phone.isPlaying, rig.cast.aloud, rig.dlna.aloud).count { it } <= 1)
                }
            }
            casting.engine.load(queue, 1, 40_000)
            casting.engine.setPlayWhenReady(true)
            rig.run()
        }

        private fun keep() {
            place = casting.engine.run { index to positionMs }
        }

        private fun sync() {
            if (casting.engine.loaded.isEmpty()) casting.engine.load(queue, place.first, place.second)
        }
    }

    @Test
    fun `the music goes on from a TV of one kind to one of the other, both ways, the first told to stop before the second has a song`() = runTest {
        for (toDlna in listOf(true, false)) {
            val music = Music(this)
            val rig = music.rig
            val (first, second) = if (toDlna) rig.cast to rig.dlna else rig.dlna to rig.cast
            if (toDlna) rig.pickCast() else rig.pickDlna()
            rig.run(5_000)
            assertTrue("on the first TV", first.aloud)
            val place = first.positionMs
            if (toDlna) rig.pickDlna() else rig.pickCast()
            assertEquals("told to stop, with nothing given to the second one yet", listOf("leave true"), first.calls.filter { it.startsWith("leave") })
            assertEquals(emptyList<String>(), second.calls.filter { it.startsWith("load") })
            rig.run(5_000)
            val name = if (toDlna) "Den" else "Hall"
            assertEquals(TvState.On(name), music.casting.state.value)
            assertTrue("goes on by itself on $name", second.aloud)
            assertEquals(2L, second.uid)
            assertTrue("${second.positionMs} after $place", second.positionMs in place..place + 8_000)

            // All that the first one may still say.
            val asked = second.calls.toList()
            first.events.run {
                onBroken()
                onEnded(asked = false)
                onVolume(0.9f)
                onFailed(2, 1, "refused")
                onRefused(1, unchanged = false, "refused")
                onReport(TvReport(1, TvDoing.PLAYING, 5, 1_000, theirs = true))
            }
            rig.run()
            assertEquals("the first one's late words", TvState.On(name), music.casting.state.value)
            assertTrue(second.aloud && second.uid == 2L)
            assertEquals("asked of the second one because of them", asked, second.calls)
            assertEquals(null, music.casting.volume.value)
            music.casting.leave()
            rig.run()
            assertEquals(TvState.Phone(), music.casting.state.value)
            assertFalse(second.aloud || music.phone.isPlaying)
            music.casting.stop()
        }
    }

    @Test
    fun `a TV of the other kind picked while the first one is still connecting gets the music, and the first one's attempt ends`() = runTest {
        for (toDlna in listOf(true, false)) {
            val music = Music(this)
            val rig = music.rig
            val first = if (toDlna) rig.cast else rig.dlna
            if (toDlna) rig.cast.events.onConnecting("Hall") else rig.pickDlna(connected = false)
            assertTrue("the phone plays on meanwhile", music.phone.isPlaying)
            if (toDlna) rig.pickDlna() else rig.pickCast()
            assertEquals(listOf("leave true"), first.calls)
            // It got through all the same, too late.
            first.events.onConnected("Late", HOME, back = false)
            rig.run(5_000)
            assertEquals(TvState.On(if (toDlna) "Den" else "Hall"), music.casting.state.value)
            assertEquals("given to the first", emptyList<String>(), first.calls.filter { it.startsWith("load") })
            assertTrue((if (toDlna) rig.dlna else rig.cast).aloud)
            music.casting.stop()
        }
    }

    @Test
    fun `a DLNA TV stopped and picked again before its end has come gets the music`() = runTest {
        val music = Music(this)
        val rig = music.rig
        rig.pickDlna()
        rig.run(5_000)
        val states = mutableListOf<TvState>()
        val heard = rig.scope.launch { music.casting.state.collect { states += it } }
        rig.both.leaveDlna()
        rig.pickDlna()
        rig.run(5_000)
        assertEquals(listOf(TvState.On("Den"), TvState.Phone(), TvState.Connecting("Den"), TvState.On("Den")), states)
        assertEquals(2L, rig.dlna.uid)
        assertEquals(DlnaCard(connected = true), rig.both.card.value)
        heard.cancel()
        music.casting.stop()
    }

    @Test
    fun `a DLNA TV picked while a lost Cast TV is searched for ends that search`() = runTest {
        val side = GoogleTvCallsTest.FakeCast()
        val google = GoogleTv(side, { currentTime }) {}
        val music = Music(this, google = google)
        side.told.onNear(true)
        side.told.onStarting("Hall")
        side.told.onStarted("Hall", HOME)
        music.rig.run()
        side.told.onNear(false)
        side.told.onEnded(2156, CastReasonCodes.CASTING_STOPPED)
        side.told.onNear(true)
        side.runPosted()
        assertTrue("searched for", side.searching)
        assertEquals(TvState.Lost("Hall"), music.casting.state.value)
        music.both.connect(DEN)
        music.rig.dlna.events.onConnecting("Den")
        music.rig.dlna.events.onConnected("Den", HOME, back = false)
        assertFalse("still searched for", side.searching)
        side.runPosted()
        side.runLate()
        assertFalse("searched for again", side.searching)
        music.rig.run()
        assertEquals(TvState.On("Den"), music.casting.state.value)
        music.casting.stop()
    }

    @Test
    fun `a Cast TV picked while a lost DLNA TV is searched for gets the song, paused, and the lost one is let go of`() = runTest {
        val music = Music(this)
        val rig = music.rig
        rig.pickDlna()
        rig.run(5_000)
        rig.dlna.events.onBroken()
        assertEquals(TvState.Lost("Den"), music.casting.state.value)
        rig.pickCast()
        assertEquals("the search for it ends", "leave true", rig.dlna.calls.last())
        rig.dlna.events.onConnected("Den", HOME, back = true)
        rig.run(5_000)
        assertEquals(TvState.On("Hall"), music.casting.state.value)
        assertEquals(2L to false, rig.cast.uid to rig.cast.aloud)
        music.casting.stop()
    }

    private companion object {
        val HOME = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address
        val DEN = DlnaDevice(HOME, "uuid:1", "Den", null, null, DlnaService("t", placeOf("http://10.0.0.7/a", HOME)!!, null), null, null, null, 100)
        val SONG = TvSong(1, "http://phone/a", "audio/mpeg", "Paper Lantern", null, null, null, 200_000)
    }
}

package app.lyrify.cast

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import app.lyrify.audio.FadeRig
import app.lyrify.audio.FakeSlot
import app.lyrify.library.song
import app.lyrify.player.EngineListener
import app.lyrify.player.Projected
import app.lyrify.player.Repeat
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

/** The music to a TV and back: never two sounds at once, and never a sound from the phone nobody asked for. */
@OptIn(ExperimentalCoroutinesApi::class)
class TvCastingTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(60)

    private class Rig(private val test: TestScope, phoneOnly: Set<Long> = emptySet()) {
        private val scope = CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler))
        val phone = FakeSlot(0, { test.currentTime }, { 200_000 })
        val tv = FakeTv(scope, { test.currentTime })
        val server = FakeTvSongs()
        val songs = MutableStateFlow<TvSongs?>(server)
        val asked = mutableListOf<Inet4Address>()
        val live = MutableStateFlow(false)
        var awake = false
        val heard = mutableListOf<String>()
        val queue = (1L..6L).map { Projected(it, song("Songs/Paper Lantern $it.mp3")) }
        private var place = 0 to 0L
        val casting: TvCasting = TvCasting(
            TvParts(tv) { address, fetched ->
                asked += address
                tv.onFetch = fetched
                songs
            },
            phone, { MediaItem.Builder().setMediaId("${it.uid}").build() }, { it.uid in phoneOnly }, ::keep, ::sync, live, flowOf(5), { awake = it }, scope, { test.currentTime }, tvLog { test.currentTime },
        )
        val engine get() = casting.engine
        val state get() = casting.state.value

        init {
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    heard += "start $uid"
                }

                override fun onPlayingChanged(playing: Boolean) {
                    heard += "playing $playing"
                }

                override fun onEnded() {
                    heard += "ended"
                }
            })
            scope.launch {
                while (true) {
                    delay(FadeRig.STEP_MS)
                    phone.advance()
                    assertFalse("two sounds at once", phone.isPlaying && tv.aloud)
                }
            }
        }

        private fun keep() {
            place = engine.index to engine.positionMs
        }

        /** What the queue bridge does for an empty player. */
        private fun sync() {
            if (engine.loaded.isEmpty()) engine.load(queue, place.first, place.second)
        }

        /** The queue on the phone, playing the second song from 40 s. */
        fun playing(play: Boolean = true) = apply {
            engine.load(queue, 1, 40_000)
            engine.setPlayWhenReady(play)
            run(1_000)
            heard.clear()
            phone.calls.clear()
        }

        fun connect(address: Inet4Address? = HOME, back: Boolean = false, run: Boolean = true) {
            if (!back) tv.events.onConnecting(TV)
            tv.events.onConnected(TV, address, back)
            if (run) run(2_000)
        }

        fun run(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        /** On the phone at [place], paused and silent, for [left]. */
        fun assertBack(place: LongRange, left: TvLeft?) {
            assertEquals(TvState.Phone(left = left), state)
            assertEquals("the phone was started", emptyList<String>(), phone.calls.filter { it == "play true" })
            assertFalse(engine.playWhenReady || phone.isPlaying)
            assertEquals(2L, phone.uid)
            assertTrue("${engine.positionMs} not in $place", engine.positionMs in place)
            run(5_000)
            assertFalse("aloud by itself", phone.isPlaying)
        }
    }

    @Test
    fun `picked while playing, the music goes on on the TV at its place, the phone emptied and stopped, and it is one play`() = runTest {
        val rig = Rig(this).playing()
        rig.tv.events.onConnecting(TV)
        rig.run(1_000)
        assertEquals(TvState.Connecting(TV), rig.state)
        assertTrue("the phone plays on till the TV is there", rig.phone.isPlaying)
        rig.connect()
        assertEquals(TvState.On(TV), rig.state)
        assertTrue(rig.tv.aloud && rig.engine.isPlaying)
        assertEquals(2L, rig.tv.uid)
        assertTrue("${rig.tv.positionMs}", rig.tv.positionMs in 42_000L..45_000L)
        assertEquals(emptyList<Long>(), rig.phone.loaded)
        assertEquals("focus and wake lock go with it", Player.STATE_IDLE, rig.phone.playbackState)
        assertEquals("stop", rig.phone.calls.last())
        assertEquals("silent while the TV loads, no song started or ended", listOf("playing false", "playing true"), rig.heard)
    }

    @Test
    fun `picked while paused, the TV stands paused at the place, and Play plays there`() = runTest {
        val rig = Rig(this).playing(play = false)
        rig.connect()
        assertEquals(TvState.On(TV), rig.state)
        assertFalse(rig.tv.aloud)
        assertEquals(40_000, rig.tv.positionMs)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertTrue(rig.tv.aloud)
        assertFalse(rig.phone.playWhenReady)
        assertEquals(listOf("playing true"), rig.heard)
    }

    @Test
    fun `asked back, the phone stands paused at the TV's place and the TV is quiet`() = runTest {
        val rig = Rig(this).playing()
        rig.connect()
        rig.run(10_000)
        rig.heard.clear()
        val place = rig.engine.positionMs
        rig.casting.leave()
        assertEquals("leave true", rig.tv.calls.last())
        rig.assertBack(place..place, left = null)
        assertFalse(rig.tv.aloud)
        assertEquals(listOf("playing false"), rig.heard)
        assertEquals(emptyList<Long>(), rig.server.live)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertTrue(rig.phone.isPlaying)
    }

    @Test
    fun `the cast button's own stop is asked, a connection that ends by itself is not`() = runTest {
        for ((asked, left) in listOf(true to null, false to TvLeft.LOST)) {
            val rig = Rig(this).playing()
            rig.connect()
            rig.run(10_000)
            val place = rig.engine.positionMs
            rig.tv.events.onEnded(asked)
            rig.tv.fresh()
            rig.assertBack(place..place, left)
            rig.engine.setPlayWhenReady(true)
            rig.run(1_000)
            assertTrue(rig.phone.isPlaying)
        }
    }

    @Test
    fun `a TV that never connects leaves the phone playing on`() = runTest {
        val rig = Rig(this).playing()
        rig.tv.events.onConnecting(TV)
        rig.run(3_000)
        rig.tv.events.onEnded(asked = false)
        assertEquals(TvState.Phone(left = TvLeft.NOT_CONNECTED), rig.state)
        assertTrue(rig.phone.isPlaying)
        assertEquals(emptyList<String>(), rig.heard)
    }

    @Test
    fun `no address the TV could read from, at once or within 10 s, and the phone plays on`() = runTest {
        val none = Rig(this).playing()
        none.connect(address = null)
        assertEquals(TvState.Phone(left = TvLeft.NO_HOME_NETWORK), none.state)
        assertTrue(none.phone.isPlaying)

        val late = Rig(this).playing()
        late.songs.value = null
        late.connect()
        late.run(7_000)
        assertEquals(TvState.Connecting(TV), late.state)
        assertTrue(late.phone.isPlaying)
        late.run(2_000)
        assertEquals(TvState.Phone(left = TvLeft.NO_HOME_NETWORK), late.state)
        assertEquals("KJB played nothing there", "leave false", late.tv.calls.last())
        assertTrue(late.phone.isPlaying)
        assertEquals(emptyList<String>(), late.heard)
    }

    @Test
    fun `a broken connection keeps the phone silent for a minute, then it stands paused where the song was as it broke`() = runTest {
        val rig = Rig(this).playing()
        rig.connect()
        rig.run(20_000)
        val last = rig.engine.positionMs
        rig.tv.cut = true
        rig.tv.events.onBroken()
        assertEquals(TvState.Lost(TV), rig.state)
        rig.run(59_000)
        assertEquals(TvState.Lost(TV), rig.state)
        assertFalse(rig.phone.playWhenReady)
        rig.run(2_000)
        rig.assertBack(last..last, TvLeft.LOST)
    }

    @Test
    fun `a connection back in time goes on as the TV stands, the wait over`() = runTest {
        val rig = Rig(this).playing()
        rig.connect()
        rig.tv.cut = true
        rig.tv.events.onBroken()
        rig.run(30_000)
        rig.tv.cut = false
        rig.connect(back = true)
        assertEquals(TvState.On(TV), rig.state)
        assertTrue(rig.engine.isPlaying)
        assertTrue("${rig.engine.positionMs} not near ${rig.tv.positionMs}", rig.engine.positionMs - rig.tv.positionMs in -400L..400L)
        rig.run(120_000)
        assertEquals(TvState.On(TV), rig.state)
        assertEquals("the same server", 1, rig.asked.size)
    }

    @Test
    fun `picked again after a lost connection, the music goes over once more`() = runTest {
        val rig = Rig(this).playing()
        rig.connect()
        rig.tv.cut = true
        rig.tv.events.onBroken()
        rig.run(61_000)
        rig.tv.cut = false
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        rig.connect()
        assertEquals(TvState.On(TV), rig.state)
        assertTrue(rig.tv.aloud && rig.engine.isPlaying)
    }

    @Test
    fun `another phone's music on the TV is left alone, and this phone stands paused`() = runTest {
        val rig = Rig(this).playing()
        rig.connect()
        rig.run(10_000)
        val place = rig.engine.positionMs
        rig.tv.calls.clear()
        rig.tv.taken()
        rig.run(1_000)
        assertEquals("no pause, no stop: it is theirs", listOf("leave false"), rig.tv.calls)
        rig.assertBack(place..place, TvLeft.TAKEN)
    }

    @Test
    fun `another TV picked while on one takes the music on, the phone silent, but not one picked much later`() = runTest {
        for ((later, plays) in listOf(1_000L to true, 11_000L to false)) {
            val rig = Rig(this).playing()
            rig.connect()
            rig.run(10_000)
            val place = rig.engine.positionMs
            rig.tv.events.onEnded(asked = true)
            rig.tv.fresh()
            assertEquals(TvState.Phone(), rig.state)
            rig.run(later)
            rig.tv.events.onConnecting("Kit's TV")
            // Longer than the wait for another one: it is picked, it only takes its time.
            rig.run(12_000)
            rig.tv.events.onConnected("Kit's TV", HOME, back = false)
            rig.run(1_000)
            assertEquals(TvState.On("Kit's TV"), rig.state)
            assertEquals(2L, rig.tv.uid)
            assertEquals(plays, rig.tv.aloud)
            assertTrue("${rig.tv.positionMs}", rig.tv.positionMs in place..place + 1_000)
            assertEquals("the phone was started", emptyList<String>(), rig.phone.calls.filter { it == "play true" })
        }
    }

    @Test
    fun `played and paused on the phone in between, another TV picked stands paused`() = runTest {
        val rig = Rig(this).playing()
        rig.connect()
        rig.tv.events.onEnded(asked = true)
        rig.tv.fresh()
        rig.engine.setPlayWhenReady(true)
        rig.run(2_000)
        rig.engine.setPlayWhenReady(false)
        rig.connect()
        assertEquals(TvState.On(TV), rig.state)
        assertFalse(rig.tv.aloud || rig.engine.playWhenReady)
    }

    @Test
    fun `a TV that ends the connection while the music is paused there leaves it paused at its place on the phone`() = runTest {
        val rig = Rig(this).playing()
        rig.connect()
        rig.engine.setPlayWhenReady(false)
        rig.run(1_000)
        val place = rig.engine.positionMs
        rig.run(600_000)
        assertEquals("it may stand there as long as the TV lets it", TvState.On(TV), rig.state)
        rig.tv.calls.clear()
        rig.tv.events.onEnded(asked = false)
        assertEquals("nothing is asked of a TV that is gone", emptyList<String>(), rig.tv.calls)
        rig.assertBack(place..place, TvLeft.LOST)
    }

    @Test
    fun `somebody else's music on a TV picked and let go of before KJB's got there plays on`() = runTest {
        val rig = Rig(this).playing()
        rig.songs.value = null
        rig.connect()
        rig.tv.taken()
        rig.casting.leave()
        assertEquals(listOf("leave false"), rig.tv.calls)
        assertTrue(rig.phone.isPlaying)
    }

    @Test
    fun `what KJB played on a TV the last time gives it no say over the music there now`() = runTest {
        val rig = Rig(this).playing()
        rig.connect()
        rig.casting.leave()
        rig.run(1_000)
        rig.tv.calls.clear()
        rig.live.value = true
        rig.connect()
        assertEquals(listOf("leave false"), rig.tv.calls)
    }

    @Test
    fun `a connection broken before the music went over leaves it on the phone, till the TV is back or for a minute`() = runTest {
        for (back in listOf(true, false)) {
            val rig = Rig(this).playing()
            rig.songs.value = null
            rig.connect()
            rig.tv.cut = true
            rig.tv.events.onBroken()
            rig.songs.value = rig.server
            rig.run(30_000)
            assertEquals(TvState.Connecting(TV), rig.state)
            assertTrue("the phone plays on", rig.phone.isPlaying)
            if (back) {
                rig.tv.cut = false
                rig.connect(back = true)
                assertEquals(TvState.On(TV), rig.state)
                assertTrue(rig.tv.aloud)
            } else {
                rig.run(31_000)
                assertEquals(TvState.Phone(left = TvLeft.NOT_CONNECTED), rig.state)
                assertTrue(rig.phone.isPlaying)
            }
        }
    }

    @Test
    fun `a Camp and a TV exclude each other`() = runTest {
        val camp = Rig(this).playing()
        camp.live.value = true
        camp.connect()
        assertEquals(TvState.Phone(left = TvLeft.CAMP), camp.state)
        assertTrue("the Camp plays on", camp.phone.isPlaying)
        assertEquals("KJB played nothing there", listOf("leave false"), camp.tv.calls)

        val tv = Rig(this).playing()
        tv.connect()
        val place = tv.engine.positionMs
        tv.live.value = true
        tv.assertBack(place..place, TvLeft.CAMP)
        tv.engine.setPlayWhenReady(true)
        tv.run(1_000)
        assertEquals("the Camp's own music is no news of it", TvState.Phone(left = TvLeft.CAMP), tv.state)
        tv.engine.setPlayWhenReady(false)
        tv.live.value = false
        tv.engine.setPlayWhenReady(true)
        tv.run(1_000)
        assertEquals(TvState.Phone(), tv.state)
    }

    @Test
    fun `a podcast playing as the TV is picked stands paused there at its place, and plays on the phone at Play once back`() = runTest {
        val rig = Rig(this, phoneOnly = setOf(2)).playing()
        val place = rig.engine.positionMs
        rig.connect()
        assertEquals(TvState.On(TV, TvStuck(2, TvTrouble.PHONE_ONLY)), rig.state)
        assertEquals(emptyList<String>(), rig.tv.calls)
        assertEquals(place, rig.engine.positionMs)
        rig.casting.leave()
        rig.assertBack(place..place, left = null)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertTrue(rig.phone.isPlaying)
    }

    @Test
    fun `a stuck song shows in the state and goes with Next`() = runTest {
        val rig = Rig(this).playing()
        rig.tv.cantPlay = setOf(2)
        rig.connect()
        assertEquals(TvState.On(TV, TvStuck(2, TvTrouble.CANT_PLAY)), rig.state)
        rig.engine.seek(2, 0)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertEquals(TvState.On(TV), rig.state)
        assertTrue(rig.tv.aloud)
    }

    @Test
    fun `Repeat set before or on the TV holds in both places, and speed waits for the phone`() = runTest {
        val rig = Rig(this)
        rig.engine.setRepeat(Repeat.ONE)
        rig.playing().connect()
        assertEquals("the song alone", 1, rig.tv.has.size)
        rig.engine.setRepeat(Repeat.OFF)
        rig.run(1_000)
        assertEquals(5, rig.tv.has.size)
        rig.engine.setRepeat(Repeat.ALL)
        rig.run(1_000)
        assertEquals("the first song after the last", 6, rig.tv.has.size)
        assertEquals(Repeat.ALL, rig.phone.repeat)
        rig.engine.setPlaybackParameters(PlaybackParameters(1.5f))
        assertEquals(1.5f to 1f, rig.phone.playbackParameters.speed to rig.engine.playbackParameters.speed)
        rig.engine.volume = 0.3f
        assertEquals(0.3f, rig.phone.volume)
    }

    @Test
    fun `a volume that can't be moved is known as said by the TV or found by a key, also after a break, and not once it moves or on the next pick`() = runTest {
        val rig = Rig(this).playing()
        rig.tv.events.onConnecting(TV)
        rig.tv.events.onVolume(null)
        rig.connect()
        assertEquals("said before the music went over", TvState.On(TV, fixed = TvFixed.SAID), rig.state)
        rig.tv.events.onVolume(0.5f)
        assertEquals("it moves after all", TvState.On(TV), rig.state)
        rig.casting.setVolume(0.55f)
        assertEquals("a key, no answer yet", TvState.On(TV), rig.state)
        rig.tv.events.onVolume(null)
        assertEquals(TvState.On(TV, fixed = TvFixed.FOUND), rig.state)
        rig.tv.events.onBroken()
        rig.run(1_000)
        rig.connect(back = true)
        assertEquals("after a break", TvState.On(TV, fixed = TvFixed.FOUND), rig.state)
        rig.casting.leave()
        rig.run(1_000)
        rig.connect()
        assertEquals("the next pick", TvState.On(TV), rig.state)
        rig.tv.events.onVolume(null)
        assertEquals("no key since", TvState.On(TV, fixed = TvFixed.SAID), rig.state)
    }

    @Test
    fun `the phone stays awake while the TV plays or may come back, never while it is paused or the phone plays`() = runTest {
        val rig = Rig(this).playing()
        assertFalse(rig.awake)
        rig.connect()
        assertTrue(rig.awake)
        rig.engine.setPlayWhenReady(false)
        assertFalse(rig.awake)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        rig.tv.cut = true
        rig.tv.events.onBroken()
        rig.run(30_000)
        assertTrue(rig.awake)
        rig.run(31_000)
        assertEquals(TvState.Phone(left = TvLeft.LOST), rig.state)
        assertFalse(rig.awake)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertFalse("the phone's player has its own", rig.awake)
    }

    @Test
    fun `whether a TV is near is said on the phone alone, also after one was left`() = runTest {
        val rig = Rig(this).playing()
        rig.tv.events.onNear(true)
        assertEquals(TvState.Phone(near = true), rig.state)
        rig.connect()
        rig.tv.events.onNear(false)
        assertEquals(TvState.On(TV), rig.state)
        rig.casting.leave()
        assertEquals("as it was told on the TV", TvState.Phone(), rig.state)
    }

    private companion object {
        const val TV = "Rook's TV"
        val HOME = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address
    }
}

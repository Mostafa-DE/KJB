package app.lyrify.cast

import androidx.media3.common.MediaItem
import app.lyrify.audio.FadeRig
import app.lyrify.audio.FakeSlot
import app.lyrify.library.song
import app.lyrify.player.Projected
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

    /** On the TV, the second song playing from 40 s, or paused there. [cut], the TV goes on by itself and hears nothing. */
    private class Rig(private val test: TestScope, play: Boolean = true) {
        private val scope = CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler))
        val phone = FakeSlot(0, { test.currentTime }, { 200_000 })
        val tv = GoogleTvCallsTest.FakeCast()
        val songs = MutableStateFlow<TvSongs?>(FakeTvSongs())
        val live = MutableStateFlow(false)
        private val queue = (1L..6L).map { Projected(it, song("Songs/Paper Lantern $it.mp3")) }
        private var place = 0 to 0L
        private var heard = 0
        var cut = false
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
            engine.load(queue, 1, 40_000)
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
    fun `the phone's Wi-Fi gone, the music stands paused at its place, that is said, and another TV picked at once doesn't play by itself`() = runTest {
        for (first in listOf("the network's word", "the end")) {
            val rig = Rig(this)
            rig.run(10_000)
            val place = rig.there
            if (first == "the network's word") rig.wifiOff() else rig.ended()
            rig.run(100)
            if (first == "the network's word") rig.ended() else rig.wifiOff()
            assertEquals(first, TvState.Phone(near = false, left = TvLeft.LOST), rig.state)
            rig.assertPaused(place)
            rig.wifiOn()
            rig.pick("Hall")
            assertEquals(TvState.On("Hall"), rig.state)
            assertEquals("the music goes over at its place", 2L, rig.song)
            assertFalse("$first first: taken for the person's own change of TVs", rig.engine.playWhenReady)
        }
    }

    @Test
    fun `an end nobody asked for with the Wi-Fi there is a lost connection too`() = runTest {
        val rig = Rig(this)
        rig.run(10_000)
        val place = rig.there
        rig.ended(status = 2154)
        assertEquals(TvState.Phone(near = true, left = TvLeft.LOST), rig.state)
        rig.assertPaused(place)
    }

    @Test
    fun `Stop on Google's card is the person's, nothing is said, and another TV picked at once plays on`() = runTest {
        for (open in listOf(true, false)) {
            val rig = Rig(this)
            rig.run(10_000)
            val place = rig.there
            if (open) rig.tv.choosing = true else rig.tv.told.onClosed()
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

    private companion object {
        const val PLAYING = MediaStatus.PLAYER_STATE_PLAYING
        const val PAUSED = MediaStatus.PLAYER_STATE_PAUSED
        val LOAD = Regex("""load (\S+).* at (\d+) (playing|paused)""")
        val HOME = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 7)) as Inet4Address
    }
}

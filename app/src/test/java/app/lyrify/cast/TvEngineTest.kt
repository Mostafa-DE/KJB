package app.lyrify.cast

import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import app.lyrify.library.Song
import app.lyrify.library.song
import app.lyrify.player.Edit
import app.lyrify.player.EngineListener
import app.lyrify.player.PlayerYield
import app.lyrify.player.Projected
import app.lyrify.player.Repeat
import app.lyrify.player.parkAtEnd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.net.Inet4Address

/** The player on a TV that answers late, refuses, goes silent, is stopped at its remote or loses its connection. Songs are 200 s long. */
@OptIn(ExperimentalCoroutinesApi::class)
class TvEngineTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(60)

    private class Rig(private val test: TestScope, songs: Int = 8, private val phoneOnly: Set<Long> = emptySet(), lengthOf: (Long) -> Long = { 200_000 }) {
        private val scope = CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler))
        val tv = FakeTv(scope, { test.currentTime }, lengthOf)
        val server = FakeTvSongs()
        val heard = mutableListOf<String>()
        val gone = mutableListOf<TvLeft>()
        val log = tvLog { test.currentTime }
        val queue = (1L..songs).map { Projected(it, song("Songs/Paper Lantern $it.mp3")) }
        val engine = TvEngine(tv, ::itemOf, { it.uid in phoneOnly }, scope, { test.currentTime }, log, gone::add)

        init {
            engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    heard += "start $uid" + (if (lap) " lap" else "") + if (natural) " natural" else ""
                }

                override fun onSeeked(fromMs: Long, toMs: Long) {
                    heard += "seek $toMs"
                }

                override fun onStood() {
                    heard += "stood"
                }

                override fun onEnded() {
                    heard += "ended"
                }

                override fun onError(error: PlaybackException, next: Int) {
                    heard += "error"
                }
            })
            tv.onFetch = engine::fetched
            tv.listen(object : TvEvents {
                override fun onNear(near: Boolean) = Unit
                override fun onConnecting(name: String?) = Unit
                override fun onConnected(name: String?, address: Inet4Address?, back: Boolean) = Unit
                override fun onBroken() = Unit
                override fun onEnded(asked: Boolean) = Unit
                override fun onReport(report: TvReport) = engine.report(report)
                override fun onFailed(uid: Long?, call: Long?, code: String?) = engine.failed(uid, call, code)
                override fun onRefused(call: Long, unchanged: Boolean, code: String?) = engine.refused(call, code)
                override fun onVolume(volume: Float?) = Unit
            })
            engine.serve(server)
        }

        fun itemOf(item: Projected): MediaItem = MediaItem.Builder().setMediaId("${item.uid}").setMediaMetadata(MediaMetadata.Builder().setTitle(item.song.title).build()).build()

        /** The queue handed to the engine at [index], playing. */
        fun play(index: Int = 0, positionMs: Long = 0) {
            engine.setPlayWhenReady(true)
            engine.load(queue, index, positionMs)
            run(2_000)
        }

        fun run(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        /** What it was asked and what it told since the last time. */
        fun asked(): List<String> = tv.calls.toList().also { tv.calls.clear() }

        fun told(): List<String> = heard.toList().also { heard.clear() }

        val playing: Long? get() = engine.loaded.getOrNull(engine.index)
    }

    private fun Song.renamed(title: String): Song = copy(title = title)

    private fun near(expected: Long, actual: Long, within: Long = 400) = assertTrue("$actual, not near $expected", actual in expected - within..expected + within)

    @Test
    fun `the song playing goes to the TV first, then the five after it`() = runTest {
        val rig = Rig(this)
        rig.play(index = 1, positionMs = 30_000)
        assertEquals(listOf("load [2] 30000 true", "append [3]", "append [4]", "append [5]", "append [6]", "append [7]"), rig.asked())
        assertEquals(listOf("start 2"), rig.told())
        assertTrue(rig.engine.isPlaying)
        assertEquals(Player.STATE_READY, rig.engine.playbackState)
        assertEquals(200_000, rig.engine.durationMs)
        assertEquals(rig.queue.map { it.uid }, rig.engine.loaded)
        near(rig.tv.positionMs, rig.engine.positionMs, within = 100)
    }

    @Test
    fun `the place runs on between the TV's words, never past the song's length`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 100_000)
        val from = rig.engine.positionMs
        rig.run(3_000)
        assertEquals(from + 3_000, rig.engine.positionMs)
        rig.tv.silent = true
        rig.engine.seek(0, 190_000)
        rig.run(30_000)
        assertEquals(200_000, rig.engine.positionMs)
    }

    @Test
    fun `playing, loading at 0 and playing again is one start and no jump`() = runTest {
        val rig = Rig(this)
        rig.tv.silent = true
        rig.play()
        rig.told()
        rig.tv.silent = false
        listOf(TvDoing.PLAYING to 7L, TvDoing.LOADING to 0L, TvDoing.PLAYING to 0L).forEach { (doing, at) ->
            rig.tv.say(TvReport(1, doing, 1, at, 200_000, willPlay = true))
            rig.run(500)
        }
        assertEquals(emptyList<String>(), rig.told())
        assertTrue(rig.engine.isPlaying)
        assertEquals(500, rig.engine.positionMs)
    }

    @Test
    fun `at a song's end the next one is a natural start, one more goes to the TV and the song gone by is taken back`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 190_000)
        rig.asked()
        rig.told()
        rig.run(12_000)
        assertEquals(listOf("start 2 natural"), rig.told())
        assertEquals(listOf("append [7]"), rig.asked())
        assertEquals(2L, rig.playing)
        near(rig.tv.positionMs, rig.engine.positionMs)
        rig.run(6_000)
        assertEquals((2L..7L).toList(), rig.server.live.sorted())
    }

    @Test
    fun `songs that passed while the phone heard nothing are each told of once, in order`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 195_000)
        rig.told()
        rig.tv.silent = true
        rig.run(50_000)
        rig.tv.silent = false
        rig.tv.say(TvReport(rig.tv.answered, TvDoing.PLAYING, 4, 12_000, 200_000))
        assertEquals(listOf("start 2 natural", "start 3 natural", "start 4 natural"), rig.told())
        assertEquals(4L, rig.playing)
        assertEquals(12_000, rig.engine.positionMs)
    }

    @Test
    fun `what the TV said before another song was picked says nothing of it`() = runTest {
        val rig = Rig(this)
        rig.play()
        val before = rig.tv.answered
        rig.engine.seek(4, 0)
        rig.told()
        val thrown = runCatching {
            rig.tv.say(TvReport(before, TvDoing.PLAYING, 2, 50_000, 200_000))
            rig.tv.say(TvReport(before, TvDoing.IDLE, 1, 0, idle = TvIdle.FINISHED))
            rig.run(60)
            rig.tv.say(TvReport(before, TvDoing.IDLE, 1, 0, idle = TvIdle.FINISHED))
        }.exceptionOrNull()
        assertNull("the old words are passed over", thrown)
        assertEquals(5L, rig.playing)
        assertEquals(0, rig.engine.positionMs)
        rig.run(2_000)
        assertEquals(emptyList<String>(), rig.told())
        assertEquals(5L, rig.tv.uid)
        assertTrue(rig.engine.isPlaying)
    }

    @Test
    fun `Next pressed three times quickly loads the last song alone`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.asked()
        listOf(1, 2, 3).forEach { rig.engine.seek(it, 0) }
        rig.run(1_000)
        assertEquals(listOf("load [4] 0 true"), rig.asked().filter { it.startsWith("load") })
        assertEquals(4L, rig.tv.uid)
        rig.run(1_000)
        assertEquals("only what the TV has can be read", rig.tv.has.map { it.uid }.sorted(), rig.server.live.sorted())
    }

    @Test
    fun `at the queue's end it ends once, and the queue waits paused at its first song`() = runTest {
        val rig = Rig(this, songs = 2)
        rig.engine.addListener(object : EngineListener {
            override fun onEnded() = parkAtEnd(rig.engine, following = false)
        })
        rig.play(index = 1, positionMs = 195_000)
        rig.told()
        rig.run(10_000)
        assertEquals(listOf("ended", "start 1"), rig.told())
        assertFalse(rig.engine.playWhenReady)
        assertEquals(TvDoing.PAUSED, rig.tv.doing)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertTrue(rig.tv.aloud && rig.engine.isPlaying)
        assertEquals(1L, rig.tv.uid)
    }

    @Test
    fun `Repeat one is a lap at each end, and so is a queue of one on Repeat all`() = runTest {
        for ((songs, repeat) in listOf(3 to Repeat.ONE, 1 to Repeat.ALL)) {
            val rig = Rig(this, songs)
            rig.engine.setRepeat(repeat)
            rig.play(positionMs = 195_000)
            assertEquals("nothing after it", listOf("load [1] 195000 true"), rig.asked())
            rig.told()
            rig.run(8_000)
            assertEquals(listOf("start 1 lap natural"), rig.told())
            assertTrue(rig.engine.isPlaying)
        }
    }

    @Test
    fun `a next round of Repeat one that the TV refuses stands stuck, no lap told after it`() = runTest {
        for ((songs, repeat) in listOf(3 to Repeat.ONE, 1 to Repeat.ALL)) {
            val rig = Rig(this, songs)
            rig.engine.setRepeat(repeat)
            rig.play(positionMs = 195_000)
            rig.told()
            // Past the last look at the TV before the song ends: the next call is the round's load.
            rig.run(3_200)
            rig.tv.next = FakeTv.Fate.REFUSED
            rig.run(2_000)
            assertEquals(listOf("start 1 lap natural"), rig.told())
            assertEquals(TvStuck(1, TvTrouble.NO_ANSWER), rig.engine.stuck.value)
            assertFalse(rig.engine.playWhenReady)
        }
    }

    @Test
    fun `Repeat all goes round, and no song is on the TV twice`() = runTest {
        val rig = Rig(this, songs = 3)
        rig.engine.setRepeat(Repeat.ALL)
        rig.play(index = 1, positionMs = 195_000)
        assertEquals(listOf("load [2] 195000 true", "append [3]", "append [1]"), rig.asked())
        rig.run(410_000)
        assertEquals(listOf("start 2", "start 3 natural", "start 1 natural", "start 2 natural"), rig.told())
        assertEquals(listOf(2L, 3L, 1L, 2L, 3L, 1L), rig.tv.has.map { it.uid })
        // Turned off again: what comes round goes.
        rig.asked()
        rig.engine.setRepeat(Repeat.OFF)
        assertEquals(listOf("remove [1]"), rig.asked())
    }

    @Test
    fun `a pause and a seek asked before the TV answered the load reach it after`() = runTest {
        val rig = Rig(this)
        rig.engine.setPlayWhenReady(true)
        rig.engine.load(rig.queue, 0, 0)
        rig.run(60)
        rig.engine.setPlayWhenReady(false)
        rig.engine.seek(0, 90_000)
        assertFalse(rig.engine.playWhenReady)
        rig.run(2_000)
        assertFalse(rig.engine.playWhenReady)
        assertFalse(rig.tv.aloud)
        assertEquals(90_000, rig.tv.positionMs)
        assertEquals(90_000, rig.engine.positionMs)
    }

    @Test
    fun `a jump inside the song is told once and stands against the TV's older words`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.told()
        val before = rig.tv.answered
        rig.engine.seek(0, 120_000)
        rig.tv.say(TvReport(before, TvDoing.PLAYING, 1, 2_100, 200_000))
        near(120_000, rig.engine.positionMs)
        rig.run(2_000)
        near(122_000, rig.engine.positionMs)
        near(rig.tv.positionMs, rig.engine.positionMs)
        assertEquals(listOf("seek 120000"), rig.told())
    }

    @Test
    fun `the TV's own remote pauses, plays, moves in the song and stops it`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.told()
        rig.tv.remote(TvDoing.PAUSED)
        assertFalse(rig.engine.playWhenReady)
        rig.tv.remote(TvDoing.PLAYING)
        assertTrue(rig.engine.isPlaying)
        rig.tv.remote(TvDoing.PLAYING, 80_000)
        near(80_000, rig.engine.positionMs)
        assertEquals(listOf("seek 80000"), rig.told())
        rig.run(1_000)
        rig.asked()
        rig.tv.remote(TvDoing.IDLE, 0, TvIdle.STOPPED)
        assertFalse(rig.engine.playWhenReady)
        near(81_000, rig.engine.positionMs)
        assertEquals("nothing is asked of a TV somebody stopped", emptyList<String>(), rig.asked())
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertTrue(rig.tv.aloud)
        near(81_700, rig.tv.positionMs)
        assertEquals(emptyList<String>(), rig.told())
    }

    @Test
    fun `a song the TV can't play stands paused and is named, none is skipped, Play tries it again and Next goes on`() = runTest {
        val rig = Rig(this)
        rig.tv.cantPlay = setOf(1)
        rig.play()
        assertEquals(TvStuck(1, TvTrouble.CANT_PLAY), rig.engine.stuck.value)
        assertEquals(listOf("start 1"), rig.told())
        assertFalse(rig.engine.playWhenReady)
        assertNull(rig.engine.error)
        assertEquals(1L, rig.playing)
        assertEquals("nothing can be read any more", emptyList<Long>(), rig.server.live)
        rig.asked()
        rig.engine.setPlayWhenReady(true)
        assertNull(rig.engine.stuck.value)
        rig.run(2_000)
        assertEquals("load [1] 0 true", rig.asked().first())
        assertEquals("said anew", TvStuck(1, TvTrouble.CANT_PLAY, tries = 2), rig.engine.stuck.value)
        rig.engine.jump(1, 0)
        rig.run(2_000)
        assertNull(rig.engine.stuck.value)
        assertTrue(rig.engine.isPlaying)
        assertEquals(2L, rig.tv.uid)
    }

    @Test
    fun `Next off a stuck song plays on, unless the music was paused before it or since`() = runTest {
        for (paused in listOf("never", "before", "since")) {
            val rig = Rig(this)
            rig.tv.cantPlay = setOf(2)
            rig.play()
            if (paused == "before") rig.engine.setPlayWhenReady(false)
            rig.engine.seek(1, 0)
            rig.run(1_000)
            assertEquals(TvStuck(2, TvTrouble.CANT_PLAY), rig.engine.stuck.value)
            if (paused == "since") rig.engine.setPlayWhenReady(false)
            rig.engine.jump(2, 0)
            rig.run(1_000)
            assertEquals(3L, rig.tv.uid)
            assertEquals("paused $paused", paused == "never", rig.tv.aloud && rig.engine.isPlaying)
        }
    }

    @Test
    fun `a song that waits on the TV is told once a second at most, and once more as it sounds or is paused, with its place then`() = runTest {
        for (paused in listOf(false, true)) {
            val rig = Rig(this)
            rig.play()
            rig.told()
            fun say(doing: TvDoing, willPlay: Boolean, positionMs: Long) = rig.tv.say(TvReport(rig.tv.answered, doing, 1, positionMs, 200_000, willPlay = willPlay))
            say(TvDoing.PAUSED, true, 1_700)
            assertEquals("as it begins", emptyList<String>(), rig.told())
            assertTrue("shown as playing", rig.engine.playWhenReady && rig.engine.playbackState == Player.STATE_READY && !rig.engine.isPlaying)
            repeat(10) {
                rig.run(400)
                say(TvDoing.PAUSED, true, 1_700)
            }
            assertEquals("in 4 s", List(3) { "stood" }, rig.told())
            assertEquals(1_700L, rig.engine.positionMs)
            if (paused) say(TvDoing.PAUSED, false, 1_700) else say(TvDoing.PLAYING, true, 2_100)
            assertEquals("as it ends", listOf("stood"), rig.told())
            assertEquals(if (paused) 1_700L else 2_100L, rig.engine.positionMs)
            rig.run(5_000)
            if (!paused) say(TvDoing.PLAYING, true, 7_100)
            assertEquals("after it", emptyList<String>(), rig.told())
        }
    }

    @Test
    fun `a song that waited and has played for some seconds by the time the TV says so was moved by nobody`() = runTest {
        val rig = Rig(this)
        rig.play()
        fun say(doing: TvDoing, positionMs: Long) = rig.tv.say(TvReport(rig.tv.answered, doing, 1, positionMs, 200_000, willPlay = true))
        say(TvDoing.PAUSED, 0)
        rig.told()
        rig.run(5_000)
        say(TvDoing.PLAYING, 5_000)
        assertEquals(listOf("stood") to 5_000L, rig.told() to rig.engine.positionMs)
        rig.run(1_000)
        say(TvDoing.PLAYING, 60_000)
        assertEquals("by the remote", listOf("seek 60000"), rig.told())
    }

    @Test
    fun `Play pressed on a TV that stands paused is no wait, however long that takes to answer`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.engine.setPlayWhenReady(false)
        rig.run(1_000)
        rig.told()
        rig.tv.answerMs = 5_000
        rig.engine.setPlayWhenReady(true)
        repeat(4) {
            rig.run(1_000)
            rig.tv.say()
        }
        assertTrue(rig.engine.playWhenReady && !rig.engine.isPlaying)
        rig.run(5_000)
        assertTrue(rig.engine.isPlaying)
        assertEquals(emptyList<String>(), rig.told())
    }

    @Test
    fun `a song that stands on the TV for a trouble keeps its place there, nothing is sent, and played on there it goes on`() = runTest {
        for (why in listOf(TvTrouble.TV_STOPPED, TvTrouble.NO_END)) {
            val rig = Rig(this)
            rig.play()
            rig.run(5_000)
            rig.asked()
            rig.told()
            rig.tv.stuck(why)
            val at = rig.engine.positionMs
            near(6_600, at)
            repeat(3) {
                rig.run(60_000)
                rig.tv.say()
            }
            assertEquals("said once", TvStuck(1, why), rig.engine.stuck.value)
            assertEquals("$why: sent", emptyList<String>(), rig.asked())
            assertEquals("$why: told", emptyList<String>() to emptyList<TvLeft>(), rig.told() to rig.gone)
            assertEquals("$why: can be read", (1L..6L).toList(), rig.server.live)
            assertFalse(rig.engine.playWhenReady || rig.engine.isPlaying)
            assertEquals(at to Player.STATE_READY, rig.engine.positionMs to rig.engine.playbackState)
            rig.tv.silent = true
            rig.run(130_000)
            assertEquals("$why: silent while it stands, not given up", emptyList<TvLeft>() to TvStuck(1, why), rig.gone to rig.engine.stuck.value)
            rig.tv.silent = false

            rig.tv.remote(TvDoing.PLAYING)
            assertNull("$why", rig.engine.stuck.value)
            rig.run(5_000)
            assertTrue(rig.engine.isPlaying)
            near(at + 5_000, rig.engine.positionMs)
            assertEquals("$why: sent as it plays again", emptyList<String>(), rig.asked())
            rig.tv.silent = true
            rig.run(70_000)
            assertEquals("still looked after", listOf(TvLeft.LOST), rig.gone)
        }
    }

    @Test
    fun `Play sends a song that stands on the TV for a trouble anew from its place, and Next goes on unless it was paused since`() = runTest {
        for (paused in listOf(false, true)) {
            val rig = Rig(this)
            rig.play()
            rig.tv.stuck(TvTrouble.TV_STOPPED)
            rig.engine.seek(0, 40_000)
            rig.asked()
            rig.engine.setPlayWhenReady(true)
            assertNull(rig.engine.stuck.value)
            rig.run(1_000)
            assertEquals("load [1] 40000 true", rig.asked().first())
            assertTrue(rig.engine.isPlaying)
            rig.tv.stuck(TvTrouble.NO_END)
            assertEquals(TvStuck(1, TvTrouble.NO_END), rig.engine.stuck.value)
            if (paused) rig.engine.setPlayWhenReady(false)
            rig.engine.jump(1, 0)
            rig.run(1_000)
            assertNull(rig.engine.stuck.value)
            assertEquals("load [2] 0 ${!paused}", rig.asked().first())
            assertEquals("paused $paused", !paused, rig.tv.aloud && rig.engine.isPlaying)
        }
    }

    @Test
    fun `a song that came to stand on the TV before or in a break isn't sent by itself at a new address, but by Play`() = runTest {
        for ((before, gone) in listOf(true to false, true to true, false to false)) {
            val rig = Rig(this)
            rig.play()
            if (before) rig.tv.stuck(TvTrouble.TV_STOPPED)
            // The phone's network may go a moment before the connection breaks.
            if (gone) rig.engine.serve(null)
            rig.tv.cut = true
            rig.engine.broken()
            if (!gone) rig.engine.serve(null)
            if (!before) rig.tv.stuck(TvTrouble.TV_STOPPED)
            rig.run(5_000)
            rig.tv.cut = false
            rig.asked()
            rig.engine.serve(FakeTvSongs())
            rig.engine.connected(back = true)
            rig.run(30_000)
            assertEquals("before $before", TvStuck(1, TvTrouble.TV_STOPPED), rig.engine.stuck.value)
            assertEquals("before $before: sent", emptyList<String>(), rig.asked().filter { it.startsWith("load") })
            assertFalse(rig.engine.playWhenReady)
            rig.engine.setPlayWhenReady(true)
            rig.run(1_000)
            assertTrue("before $before", rig.tv.aloud && rig.engine.isPlaying)
        }
    }

    @Test
    fun `a song that stands on the TV is taken from it at a new address of the phone, keeps its reason, and Play sends it anew`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.tv.stuck(TvTrouble.TV_STOPPED)
        rig.asked()
        rig.engine.serve(FakeTvSongs())
        rig.run(1_000)
        assertEquals(listOf("clear") to emptyList<TvSong>(), rig.asked() to rig.tv.has)
        rig.run(30_000)
        assertEquals(TvStuck(1, TvTrouble.TV_STOPPED), rig.engine.stuck.value)
        assertFalse(rig.engine.playWhenReady)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertTrue(rig.tv.aloud && rig.engine.isPlaying)
        assertNull(rig.engine.stuck.value)
    }

    @Test
    fun `a song that stands and is taken from the TV isn't taken up again by what the TV said just before`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.tv.stuck(TvTrouble.TV_STOPPED)
        rig.asked()
        rig.engine.serve(FakeTvSongs())
        rig.tv.remote(TvDoing.PLAYING)
        assertEquals(TvStuck(1, TvTrouble.TV_STOPPED) to false, rig.engine.stuck.value to rig.engine.isPlaying)
        rig.run(1_000)
        assertEquals(listOf("clear") to emptyList<TvSong>(), rig.asked() to rig.tv.has)
        assertEquals(TvStuck(1, TvTrouble.TV_STOPPED), rig.engine.stuck.value)
    }

    @Test
    fun `a song the TV never asked the phone for can't be reached`() = runTest {
        val rig = Rig(this)
        rig.tv.cantPlay = setOf(1)
        rig.tv.asks = false
        rig.play()
        assertEquals(TvStuck(1, TvTrouble.CANT_REACH), rig.engine.stuck.value)
    }

    @Test
    fun `a song to come that the TV refuses is the one that stands stuck, at its turn`() = runTest {
        val rig = Rig(this)
        rig.tv.cantPlay = setOf(2)
        rig.play(positionMs = 195_000)
        rig.told()
        rig.run(10_000)
        assertEquals(TvStuck(2, TvTrouble.CANT_PLAY), rig.engine.stuck.value)
        assertEquals(listOf("start 2 natural"), rig.told())
        assertFalse(rig.engine.playWhenReady)
        assertFalse(rig.tv.aloud)
    }

    @Test
    fun `a song to come refused long before its turn doesn't touch the song playing`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.asked()
        rig.tv.fail(3)
        assertTrue(rig.engine.isPlaying)
        assertNull(rig.engine.stuck.value)
        assertEquals(listOf("remove [3, 4, 5, 6]"), rig.asked())
        rig.run(200_000)
        assertEquals("none past it", listOf(1L, 2L), rig.tv.has.map { it.uid })
        rig.tv.cantPlay = setOf(3)
        rig.told()
        rig.run(200_000)
        assertEquals(listOf("start 3 natural"), rig.told())
        assertEquals(TvStuck(3, TvTrouble.CANT_PLAY), rig.engine.stuck.value)
    }

    @Test
    fun `a TV that says nothing of the song for 20 s is no answer, and one that goes on loading can't play it`() = runTest {
        val silent = Rig(this)
        silent.tv.silent = true
        silent.play()
        silent.run(17_000)
        assertEquals(Player.STATE_BUFFERING, silent.engine.playbackState)
        assertNull(silent.engine.stuck.value)
        silent.run(2_000)
        assertEquals(TvStuck(1, TvTrouble.NO_ANSWER), silent.engine.stuck.value)

        val slow = Rig(this)
        slow.tv.loadMs = 100_000
        slow.play()
        slow.engine.fetched()
        slow.run(19_000)
        assertEquals(TvStuck(1, TvTrouble.CANT_PLAY), slow.engine.stuck.value)
        assertFalse(slow.tv.aloud)
    }

    @Test
    fun `a podcast never reaches the TV, stands paused at its kept place, and Next goes on after it`() = runTest {
        val rig = Rig(this, songs = 4, phoneOnly = setOf(2))
        rig.play(positionMs = 195_000)
        assertEquals(listOf("load [1] 195000 true"), rig.asked())
        rig.told()
        rig.run(8_000)
        assertEquals(listOf("start 2 natural"), rig.told())
        assertEquals(TvStuck(2, TvTrouble.PHONE_ONLY), rig.engine.stuck.value)
        rig.engine.seek(1, 40_000)
        rig.engine.setPlayWhenReady(true)
        rig.run(2_000)
        assertEquals("said anew", TvStuck(2, TvTrouble.PHONE_ONLY, tries = 2), rig.engine.stuck.value)
        assertFalse(rig.engine.playWhenReady)
        assertEquals(40_000, rig.engine.positionMs)
        assertEquals(emptyList<String>(), rig.asked())
        rig.engine.seek(2, 0)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertEquals(3L, rig.tv.uid)
        assertTrue(rig.tv.aloud)
        // Tapped while a song plays: that one stops.
        rig.engine.seek(1, 0)
        rig.run(1_000)
        assertFalse(rig.tv.aloud)
        assertEquals(TvStuck(2, TvTrouble.PHONE_ONLY), rig.engine.stuck.value)
    }

    @Test
    fun `an edited queue changes only what comes after the song playing`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.asked()
        rig.told()
        val added = Projected(20, song("Songs/Tide Bell.mp3"))
        rig.engine.apply(Edit.Insert(1, listOf(added)))
        assertEquals(20L, rig.engine.loaded[1])
        rig.run(1_000)
        assertEquals(listOf(1L, 20L, 2L, 3L, 4L, 5L), rig.tv.has.map { it.uid })
        rig.engine.apply(Edit.Remove(2, 2))
        rig.run(1_000)
        assertEquals(listOf(1L, 20L, 4L, 5L, 6L, 7L), rig.tv.has.map { it.uid })
        rig.engine.apply(Edit.Move(1, 3))
        rig.run(1_000)
        assertEquals(listOf(1L, 4L, 5L, 20L, 6L, 7L), rig.tv.has.map { it.uid })
        rig.asked()
        rig.engine.apply(Edit.Refresh(2, listOf(rig.engine.loaded[2].let { uid -> Projected(uid, rig.queue.first { it.uid == uid }.song.renamed("Wind Chime")) })))
        rig.run(1_000)
        assertEquals("Wind Chime", rig.tv.has.first { it.uid == 5L }.title)
        assertEquals("Wind Chime", rig.engine.items[2].mediaMetadata.title)
        assertEquals("remove [5, 20, 6, 7]", rig.asked().first())
        assertEquals(emptyList<String>(), rig.told())
        assertTrue(rig.engine.isPlaying)
        assertEquals(rig.tv.has.map { it.uid }.sorted(), rig.server.live.sorted())
    }

    @Test
    fun `the song playing goes on in place from its moved file, and not at all for new words`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 60_000)
        rig.asked()
        rig.told()
        rig.engine.apply(Edit.Refresh(0, listOf(Projected(1, rig.queue[0].song.renamed("Wind Chime")))))
        rig.run(500)
        assertEquals(emptyList<String>(), rig.asked())
        rig.engine.apply(Edit.Replace(0, Projected(1, song("Moved/Paper Lantern 1.mp3"))))
        rig.run(1_000)
        val load = rig.asked().first()
        assertTrue(load, load.startsWith("load [1] 62"))
        assertEquals(emptyList<String>(), rig.told())
        assertTrue(rig.engine.isPlaying)
    }

    @Test
    fun `a song without a file on the phone is said at once, and can be played once it has one`() = runTest {
        val rig = Rig(this)
        rig.server.missing = setOf(1)
        rig.play()
        assertEquals(emptyList<String>(), rig.asked())
        assertEquals(TvStuck(1, TvTrouble.NO_FILE), rig.engine.stuck.value)
        rig.server.missing = emptySet()
        rig.engine.apply(Edit.Replace(0, Projected(1, song("Friends/Paper Lantern 1.mp3"))))
        rig.run(1_000)
        assertNull(rig.engine.stuck.value)
        assertFalse("not aloud by itself", rig.tv.aloud)
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        assertTrue(rig.engine.isPlaying)
        assertEquals(listOf("start 1"), rig.told())
    }

    @Test
    fun `while the connection is broken the place stands where the song should have been, and the TV's word counts once it is back`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 50_000)
        rig.told()
        rig.tv.say()
        rig.run(2_000)
        val last = rig.engine.positionMs
        near(rig.tv.positionMs, last)
        rig.tv.cut = true
        rig.engine.broken()
        assertEquals(last, rig.engine.positionMs)
        assertFalse(rig.engine.isPlaying)
        assertTrue(rig.engine.playWhenReady)
        assertEquals(Player.STATE_BUFFERING, rig.engine.playbackState)
        rig.asked()
        rig.run(30_000)
        assertEquals(last, rig.engine.positionMs)
        assertEquals(emptyList<String>(), rig.asked())
        rig.tv.cut = false
        rig.engine.connected(back = true)
        rig.run(200)
        assertTrue(rig.engine.isPlaying)
        near(rig.tv.positionMs, rig.engine.positionMs, within = 100)
        assertEquals("no load: it never stopped", emptyList<String>(), rig.asked().filter { it.startsWith("load") })
    }

    @Test
    fun `a pause or another song asked while the connection is broken is made once it is back`() = runTest {
        val paused = Rig(this)
        paused.play()
        paused.tv.cut = true
        paused.engine.broken()
        paused.engine.setPlayWhenReady(false)
        paused.run(1_000)
        paused.tv.cut = false
        paused.engine.connected(back = true)
        paused.run(500)
        assertFalse(paused.tv.aloud)
        assertFalse(paused.engine.playWhenReady)

        val moved = Rig(this)
        moved.play()
        moved.tv.cut = true
        moved.engine.broken()
        moved.asked()
        moved.engine.seek(3, 0)
        moved.run(1_000)
        assertEquals("nothing is asked of a TV that isn't there", emptyList<String>(), moved.asked())
        assertFalse(moved.engine.isPlaying)
        moved.tv.cut = false
        moved.engine.connected(back = true)
        moved.run(1_000)
        assertEquals("load [4] 0 true", moved.asked().first())
        assertTrue(moved.engine.isPlaying)
    }

    /** Playing its first song from [positionMs], the connection broken for [ms] with [change] made meanwhile, and back. */
    private fun TestScope.broken(positionMs: Long, ms: Long, change: (TvEngine) -> Unit) = Rig(this).apply {
        play(positionMs = positionMs)
        tv.cut = true
        engine.broken()
        asked()
        told()
        change(engine)
        run(ms)
        assertEquals("nothing is asked of a TV that isn't there", emptyList<String>(), asked())
        tv.cut = false
        engine.connected(back = true)
        run(1_000)
    }

    @Test
    fun `a queue changed while the connection is broken is on the TV once it is back, the song playing undisturbed`() = runTest {
        val added = Projected(20, song("Songs/Tide Bell.mp3"))
        val next = broken(0, 5_000) { it.apply(Edit.Insert(1, listOf(added))) }
        assertEquals(listOf(1L, 20L, 2L, 3L, 4L, 5L), next.tv.has.map { it.uid })
        assertEquals("no load: it never stopped", emptyList<String>(), next.asked().filter { it.startsWith("load") })
        assertTrue(next.engine.isPlaying)
        next.run(200_000)
        assertEquals(20L, next.tv.uid)
        assertEquals(listOf("start 20 natural"), next.told())

        val moved = broken(0, 5_000) { it.apply(Edit.Move(1, 3)) }
        assertEquals(listOf(1L, 3L, 4L, 2L, 5L, 6L), moved.tv.has.map { it.uid })
        val alone = broken(0, 5_000) { it.setRepeat(Repeat.ONE) }
        assertEquals(listOf(1L), alone.tv.has.map { it.uid })
        val renamed = broken(0, 5_000) { it.apply(Edit.Refresh(2, listOf(Projected(3, song("Songs/Paper Lantern 3.mp3").renamed("Wind Chime"))))) }
        assertEquals("Wind Chime", renamed.tv.has.first { it.uid == 3L }.title)
    }

    @Test
    fun `the song the TV went on to while the connection was broken is the one playing, the one before it ended by itself`() = runTest {
        val added = Projected(20, song("Songs/Tide Bell.mp3"))
        val later = broken(150_000, 60_000) { it.apply(Edit.Insert(1, listOf(added))) }
        assertEquals("the one queued before it was never heard", listOf("start 2 natural"), later.told())
        assertEquals(2L, later.playing)
        assertEquals((1L..7L).toList(), later.tv.has.map { it.uid })

        val gone = broken(150_000, 60_000) { it.apply(Edit.Remove(1, 1)) }
        assertEquals("no more in the queue: the one after it plays", listOf("start 3 natural"), gone.told())
        assertEquals(3L, gone.tv.uid)
        assertTrue(gone.engine.isPlaying)
    }

    @Test
    fun `a TV idle on a song it got as the connection broke goes on where that ended or failed, and starts nothing where it was stopped`() = runTest {
        val bell = Projected(20, song("Songs/Tide Bell.mp3"))
        /** Tide Bell, queued next, reaches the TV as the connection breaks and comes up there; back, the TV tells of what came of it [meanwhile]. */
        fun back(cantPlay: Set<Long> = emptySet(), meanwhile: Rig.() -> Unit) = Rig(this, songs = 1, lengthOf = { if (it == 20L) 20_000 else 200_000 }).apply {
            tv.cantPlay = cantPlay
            play(positionMs = 190_000)
            engine.apply(Edit.Insert(1, listOf(bell)))
            run(60)
            engine.broken()
            run(100)
            assertEquals(listOf(1L, 20L), tv.has.map { it.uid })
            tv.cut = true
            meanwhile()
            assertEquals(20L to TvDoing.IDLE, tv.uid to tv.doing)
            tv.cut = false
            asked()
            told()
            engine.connected(back = true)
            assertNull("the TV's word is taken", runCatching { tv.say() }.exceptionOrNull())
            run(1_000)
        }
        val chime = Projected(21, song("Songs/Wind Chime.mp3"))
        val ended = back {
            engine.apply(Edit.Insert(2, listOf(chime)))
            run(40_000)
        }
        assertEquals(listOf("start 20 natural"), ended.told())
        assertEquals("load [20] 0 true", ended.asked().single { it.startsWith("load") })
        assertTrue(ended.engine.isPlaying && ended.tv.aloud)

        // Gone on to with the remote: the song before was left, not heard to its end.
        val left = Rig(this, songs = 1)
        left.play(positionMs = 60_000)
        left.engine.apply(Edit.Insert(1, listOf(bell)))
        left.run(60)
        left.engine.broken()
        left.run(100)
        left.engine.connected(back = true)
        left.told()
        left.tv.say(TvReport(left.tv.answered, TvDoing.IDLE, 20, null, idle = TvIdle.FINISHED))
        assertEquals(listOf("start 20"), left.told())
        left.run(1_000)
        assertEquals("load [20] 0 true", left.asked().last { it.startsWith("load") })

        val failed = back(cantPlay = setOf(20)) {
            engine.applyAll(listOf(Edit.Remove(1, 1), Edit.Insert(1, listOf(chime))))
            run(15_000)
        }
        assertNull("the song before it is not the one that failed", failed.engine.stuck.value)
        assertEquals(listOf("start 21 natural"), failed.told())
        assertTrue(failed.engine.isPlaying && failed.tv.uid == 21L)

        val again = back(cantPlay = setOf(20)) { run(15_000) }
        assertEquals(listOf("start 20 natural"), again.told())
        assertEquals("tried once more", "load [20] 0 true", again.asked().single { it.startsWith("load") })
        assertEquals("then named", TvStuck(20, TvTrouble.CANT_PLAY), again.engine.stuck.value)

        for (idle in listOf(TvIdle.STOPPED, null)) {
            val still = back {
                run(15_000)
                tv.remote(TvDoing.IDLE, idle = idle)
            }
            assertEquals("$idle", emptyList<String>(), still.told() + still.asked().filter { it.startsWith("load") })
            assertEquals("$idle", 1L, still.playing)
            near(191_700, still.engine.positionMs)
            assertNull("$idle", still.engine.stuck.value)
            assertEquals("$idle", idle == null, still.engine.playWhenReady)
            still.run(20_000)
            assertEquals("$idle", if (idle == null) TvStuck(1, TvTrouble.CANT_PLAY) else null, still.engine.stuck.value)
        }
    }

    @Test
    fun `a song taken out while the connection is broken is passed where it fails on the TV, and nothing starts where it was stopped`() = runTest {
        for (stopped in listOf(false, true)) {
            val rig = Rig(this)
            if (!stopped) rig.tv.cantPlay = setOf(2)
            rig.play(positionMs = 190_000)
            rig.tv.cut = true
            rig.engine.broken()
            rig.engine.apply(Edit.Remove(1, 1))
            rig.run(15_000)
            if (stopped) rig.tv.remote(TvDoing.IDLE, idle = TvIdle.STOPPED)
            assertEquals(2L to TvDoing.IDLE, rig.tv.uid to rig.tv.doing)
            rig.told()
            rig.tv.cut = false
            rig.engine.connected(back = true)
            val thrown = runCatching {
                if (!stopped) rig.tv.fail(2)
                rig.tv.say()
            }.exceptionOrNull()
            assertNull("the TV's word is taken", thrown)
            rig.run(1_000)
            assertNull(rig.engine.stuck.value)
            assertEquals("stopped $stopped", listOf("start 3 natural").takeUnless { stopped }.orEmpty(), rig.told())
            assertEquals("stopped $stopped", !stopped, rig.engine.isPlaying && rig.tv.uid == 3L)
            assertEquals("stopped $stopped", !stopped, rig.engine.playWhenReady)
        }
    }

    @Test
    fun `the last song taken out while the TV plays it unheard ends the queue, or waits where the song before was left, and a round goes on`() = runTest {
        /** The second song of three from [positionMs]; the connection breaks, the TV goes on to the third by itself or its remote's Next, that one is taken out, and the TV tells after [ms] how it stands. */
        fun back(repeat: Repeat = Repeat.OFF, idle: TvIdle? = null, positionMs: Long = 190_000, ms: Long = 15_000, remote: Boolean = false) =
            Rig(this, songs = 3, lengthOf = { if (it == 3L && !remote) 20_000 else 200_000 }).apply {
                engine.addListener(object : EngineListener {
                    override fun onEnded() {
                        heard += "at ${engine.positionMs}"
                        parkAtEnd(engine, following = false)
                    }
                })
                if (idle == TvIdle.FAILED) tv.cantPlay = setOf(3)
                play(index = 1, positionMs = positionMs)
                tv.cut = true
                engine.broken()
                if (remote) tv.remoteNext()
                engine.apply(Edit.Remove(2, 1))
                engine.setRepeat(repeat)
                run(ms)
                tv.cut = false
                asked()
                told()
                assertEquals(3L to if (idle == null) TvDoing.PLAYING else TvDoing.IDLE, tv.uid to tv.doing)
                engine.connected(back = true)
                tv.say()
                run(1_000)
            }
        val words = listOf(null, TvIdle.FINISHED, TvIdle.FAILED)
        val over = words.associate { "$it" to back(idle = it, ms = if (it == TvIdle.FINISHED) 40_000 else 15_000) } +
            ("left where it may have ended since" to back(positionMs = 150_000, ms = 50_000, remote = true))
        assertEquals(over.mapValues { listOf("ended", "at 200000", "start 1") }, over.mapValues { it.value.told() })
        for ((word, rig) in over) {
            assertEquals(word, "load [1] 0 false", rig.asked().single { it.startsWith("load") })
            assertFalse(word, rig.tv.aloud || rig.engine.playWhenReady)
            assertNull(word, rig.engine.stuck.value)
        }
        val on = listOf(back(Repeat.ALL), back(Repeat.ALL, positionMs = 60_000, remote = true), back(Repeat.ONE))
        assertEquals("a round goes on", listOf(listOf("start 1 natural"), listOf("start 1"), listOf("start 2")), on.map { it.told() })
        assertEquals(listOf(1L, 1L, 2L), on.map { rig -> rig.tv.uid.takeIf { rig.engine.isPlaying && rig.tv.aloud } })

        val live = Rig(this, songs = 3)
        live.play(index = 1, positionMs = 60_000)
        live.told()
        live.engine.apply(Edit.Remove(2, 1))
        live.tv.remoteNext()
        live.run(1_000)
        for (rig in listOf(back(positionMs = 60_000, remote = true), live)) {
            assertEquals("no song starts or ends", emptyList<String>(), rig.told())
            assertEquals(2L to TvDoing.PAUSED, rig.tv.uid to rig.tv.doing)
            assertFalse(rig.engine.playWhenReady)
            near(61_550, rig.engine.positionMs)
            rig.engine.setPlayWhenReady(true)
            rig.run(1_000)
            assertTrue("its Play", rig.tv.aloud && rig.tv.uid == 2L && rig.engine.isPlaying)
            near(62_500, rig.tv.positionMs)
        }

        val next = back(positionMs = 60_000, remote = true)
        next.engine.apply(Edit.Insert(2, listOf(Projected(20, song("Songs/Tide Bell.mp3")))))
        next.engine.jump(2, 0)
        val again = back(positionMs = 60_000, remote = true)
        again.tv.cut = true
        again.engine.broken()
        again.run(5_000)
        again.tv.cut = false
        again.engine.connected(back = true)
        for ((uid, rig) in listOf(20L to next, 2L to again)) {
            rig.run(1_000)
            assertEquals("waits", uid to TvDoing.PAUSED, rig.tv.uid to rig.tv.doing)
            rig.engine.setPlayWhenReady(true)
            rig.run(1_000)
            assertEquals("its Play", uid, rig.tv.uid.takeIf { rig.tv.aloud && rig.engine.isPlaying })
        }
    }

    @Test
    fun `a change of the queue the TV hadn't answered as the connection broke is made anew`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.engine.apply(Edit.Insert(1, listOf(Projected(20, song("Songs/Tide Bell.mp3")))))
        rig.run(60)
        rig.tv.cut = true
        rig.engine.broken()
        rig.run(5_000)
        rig.tv.cut = false
        rig.engine.connected(back = true)
        rig.run(2_000)
        assertEquals(listOf(1L, 20L, 2L, 3L, 4L, 5L), rig.tv.has.map { it.uid })
        assertTrue(rig.engine.isPlaying)
        near(rig.tv.positionMs, rig.engine.positionMs, within = 100)
    }

    @Test
    fun `songs the TV didn't let go of never play in place of the one queued next`() = runTest {
        for (fate in listOf(FakeTv.Fate.REFUSED, FakeTv.Fate.ANSWER_LOST)) {
            val rig = Rig(this)
            rig.play()
            rig.told()
            rig.tv.next = fate
            rig.engine.apply(Edit.Insert(1, listOf(Projected(20, song("Songs/Tide Bell.mp3")))))
            rig.run(1_000)
            assertEquals("$fate", listOf(1L), rig.tv.has.map { it.uid })
            assertTrue(rig.engine.isPlaying)
            rig.run(200_000)
            assertEquals("$fate", listOf("start 20 natural"), rig.told())
            assertEquals("$fate", listOf(20L, 2L, 3L, 4L, 5L, 6L), rig.tv.has.map { it.uid })
        }
        // The song before them failed meanwhile: a refusal told only then says nothing of the songs to come.
        val rig = Rig(this)
        rig.play()
        rig.engine.apply(Edit.Insert(1, listOf(Projected(20, song("Songs/Tide Bell.mp3")))))
        val removal = rig.tv.number
        rig.tv.fail(1)
        rig.tv.events.onRefused(removal, unchanged = true, "not sent")
        rig.engine.setPlayWhenReady(true)
        rig.run(2_000)
        assertEquals(listOf(1L, 20L, 2L, 3L, 4L, 5L), rig.tv.has.map { it.uid })
    }

    @Test
    fun `an end the TV names no song for passes none it may never have got`() = runTest {
        val rig = Rig(this, songs = 2, lengthOf = { if (it == 2L) 20_000 else 200_000 })
        rig.play(positionMs = 150_000)
        rig.engine.apply(Edit.Insert(2, listOf(Projected(20, song("Songs/Tide Bell.mp3")))))
        rig.run(60)
        rig.tv.cut = true
        rig.engine.broken()
        rig.told()
        rig.run(80_000)
        rig.tv.cut = false
        rig.engine.connected(back = true)
        rig.tv.say(TvReport(rig.tv.number, TvDoing.IDLE, null, null, idle = TvIdle.FINISHED))
        rig.run(1_000)
        assertEquals(listOf("start 2 natural", "start 20 natural"), rig.told())
        assertEquals(20L, rig.tv.uid)
        assertTrue(rig.engine.isPlaying)
    }

    @Test
    fun `a jump asked while the connection was broken is not made in the song the TV went on to`() = runTest {
        val rig = broken(150_000, 60_000) { it.seek(0, 160_000) }
        assertEquals(2L, rig.tv.uid)
        assertEquals(emptyList<String>(), rig.asked().filter { it.startsWith("seek") })
        near(rig.tv.positionMs, rig.engine.positionMs, within = 100)
    }

    @Test
    fun `at a new address on the network the song is handed over again at its place`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 50_000)
        rig.asked()
        rig.told()
        rig.engine.serve(null)
        rig.run(1_000)
        assertEquals(emptyList<String>(), rig.asked())
        val other = FakeTvSongs()
        rig.engine.serve(other)
        rig.run(1_000)
        assertTrue(rig.asked().first().startsWith("load [1] 5"))
        assertTrue(rig.engine.isPlaying)
        assertTrue(1L in other.live)
        assertEquals(emptyList<String>(), rig.told())
    }

    @Test
    fun `without an address for the songs the wait is bounded too`() = runTest {
        val rig = Rig(this)
        rig.engine.serve(null)
        rig.play()
        rig.run(20_000)
        assertEquals(TvStuck(1, TvTrouble.NO_ANSWER), rig.engine.stuck.value)
    }

    @Test
    fun `something else put on the TV is told as taken, and nothing more is asked of it`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.asked()
        rig.tv.taken()
        assertEquals(listOf(TvLeft.TAKEN), rig.gone)
        near(1_600, rig.engine.positionMs)
        rig.engine.load(emptyList(), -1, 0)
        rig.run(1_000)
        assertEquals("not even a pause: it is somebody else's", emptyList<String>(), rig.asked())
    }

    @Test
    fun `a TV silent for a minute while it should play is lost, one left paused is not`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.engine.setPlayWhenReady(false)
        rig.run(1_000)
        rig.tv.silent = true
        rig.run(600_000)
        assertEquals(emptyList<TvLeft>(), rig.gone)
        rig.tv.silent = false
        rig.engine.setPlayWhenReady(true)
        rig.run(1_000)
        rig.tv.silent = true
        rig.run(50_000)
        assertEquals(emptyList<TvLeft>(), rig.gone)
        rig.run(20_000)
        assertEquals(listOf(TvLeft.LOST), rig.gone)
    }

    @Test
    fun `Play on a paused TV that has gone silent is lost after a minute too`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.engine.setPlayWhenReady(false)
        rig.run(1_000)
        rig.tv.silent = true
        rig.run(600_000)
        rig.engine.setPlayWhenReady(true)
        rig.run(50_000)
        assertEquals(emptyList<TvLeft>(), rig.gone)
        rig.run(20_000)
        assertEquals(listOf(TvLeft.LOST), rig.gone)
    }

    @Test
    fun `a TV that stands idle on the song playing and doesn't say why has 20 s to go on`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 60_000)
        rig.tv.remote(TvDoing.IDLE)
        val place = rig.engine.positionMs
        assertFalse(rig.engine.isPlaying)
        assertEquals(Player.STATE_BUFFERING, rig.engine.playbackState)
        rig.run(19_000)
        assertNull(rig.engine.stuck.value)
        rig.run(2_000)
        assertEquals(TvStuck(1, TvTrouble.CANT_PLAY), rig.engine.stuck.value)
        assertEquals(place, rig.engine.positionMs)
    }

    @Test
    fun `a song picked with the TV's remote that it can't play is the one that is stuck`() = runTest {
        val rig = Rig(this)
        rig.tv.cantPlay = setOf(2)
        rig.play(positionMs = 60_000)
        rig.told()
        rig.tv.fail(2)
        rig.tv.say(TvReport(rig.tv.answered, TvDoing.IDLE, 2, null, idle = TvIdle.FAILED))
        rig.run(1_000)
        assertEquals(TvStuck(2, TvTrouble.CANT_PLAY), rig.engine.stuck.value)
        assertEquals(listOf("start 2"), rig.told())
    }

    @Test
    fun `a song the TV failed on and went past is the one that is stuck, whether it names it or not`() = runTest {
        for (names in listOf(true, false)) {
            val rig = Rig(this)
            rig.tv.cantPlay = setOf(2)
            rig.tv.goesOn = true
            rig.tv.names = names
            rig.play(positionMs = 196_000)
            rig.told()
            rig.run(4_000)
            assertEquals("names $names", listOf("start 2 natural"), rig.told())
            assertEquals("names $names", TvStuck(2, TvTrouble.CANT_PLAY), rig.engine.stuck.value)
            assertFalse(rig.tv.aloud)
        }
    }

    @Test
    fun `a song that failed and was passed before the TV told of either is the one that is stuck`() = runTest {
        val unnamed = Rig(this)
        unnamed.play(positionMs = 193_000)
        unnamed.told()
        unnamed.tv.events.onFailed(null, null, "one of them")
        unnamed.tv.say(TvReport(unnamed.tv.answered, TvDoing.PLAYING, 3, 500))
        assertEquals(listOf("start 2 natural"), unnamed.told())
        assertEquals(TvStuck(2, TvTrouble.CANT_PLAY), unnamed.engine.stuck.value)

        // Away from the end, as after a remote's Next.
        val named = Rig(this)
        named.tv.cantPlay = setOf(2)
        named.play(positionMs = 60_000)
        named.told()
        named.tv.fail(2)
        named.tv.say(TvReport(named.tv.answered, TvDoing.PLAYING, 3, 500))
        named.run(1_000)
        assertEquals(listOf("start 2"), named.told())
        assertEquals(TvStuck(2, TvTrouble.CANT_PLAY), named.engine.stuck.value)
        assertFalse(named.tv.aloud)
    }

    @Test
    fun `a listener that goes back to the song that ended is followed, and the TV's word on another song is over`() = runTest {
        for (on in 2L..3L) {
            val rig = Rig(this)
            rig.play(positionMs = 193_000)
            rig.engine.addListener(object : EngineListener {
                override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                    if (uid == 2L) rig.engine.seek(0, 30_000)
                }
            })
            assertNull("$on", runCatching { rig.tv.say(TvReport(rig.tv.answered, TvDoing.PLAYING, on, 5_000)) }.exceptionOrNull())
            rig.run(1_000)
            assertEquals("$on", 1L to 1L, rig.playing to rig.tv.uid)
            assertTrue("$on: ${rig.tv.positionMs}", rig.tv.positionMs in 30_000L..31_500L)
        }
    }

    @Test
    fun `a listener that takes out a song the TV has passed is followed too`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 193_000)
        rig.told()
        rig.engine.addListener(object : EngineListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                if (uid == 2L) rig.engine.apply(Edit.Remove(2, 1))
            }
        })
        assertNull("the TV's word is taken", runCatching { rig.tv.say(TvReport(rig.tv.answered, TvDoing.PLAYING, 4, 5_000)) }.exceptionOrNull())
        rig.run(1_000)
        assertEquals(listOf("start 2 natural", "start 4"), rig.told())
        assertTrue(rig.engine.isPlaying && rig.tv.uid == 4L)
    }

    @Test
    fun `a song edited while the TV plays it is let go of and comes back at its place`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 60_000)
        rig.told()
        val writer = PlayerYield(kotlin.coroutines.EmptyCoroutineContext)
        writer.attach(rig.engine) { uid -> rig.queue.first { it.uid == uid }.song.path }
        assertTrue(rig.queue[0].song.path in writer.holding())
        val place = rig.engine.positionMs
        writer.letGo()
        assertEquals(Player.STATE_IDLE, rig.engine.playbackState)
        assertEquals(emptyList<Long>(), rig.server.live)
        rig.run(1_000)
        assertFalse(rig.tv.aloud)
        writer.comeBack()
        rig.run(1_000)
        assertTrue(rig.engine.isPlaying)
        near(place + 550, rig.engine.positionMs)
        assertEquals(emptyList<String>(), rig.told().filterNot { it.startsWith("seek") })
    }

    @Test
    fun `speed and the sleep timer's fade never reach the TV`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.asked()
        rig.engine.setPlaybackParameters(PlaybackParameters(1.5f))
        rig.engine.volume = 0.2f
        rig.run(1_000)
        assertEquals(PlaybackParameters.DEFAULT, rig.engine.playbackParameters)
        assertEquals(emptyList<String>(), rig.asked())
    }

    @Test
    fun `an emptied queue quiets the TV and takes every song back`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.told()
        rig.engine.load(emptyList(), -1, 0)
        rig.run(1_000)
        assertEquals(listOf("ended"), rig.told())
        assertEquals("its remote can't start them again", emptyList<TvSong>(), rig.tv.has)
        assertEquals(emptyList<Long>(), rig.server.live)
        assertEquals(-1, rig.engine.index)
        assertEquals(Player.STATE_IDLE, rig.engine.playbackState)
    }

    @Test
    fun `a late failure of an older load says nothing of the song tried again`() = runTest {
        val rig = Rig(this)
        rig.tv.loadMs = 100_000
        rig.play()
        rig.run(19_000)
        assertEquals(1L, rig.engine.stuck.value?.uid)
        rig.tv.loadMs = 300
        rig.engine.setPlayWhenReady(true)
        rig.run(60)
        rig.tv.events.onFailed(1, 1, "late")
        rig.run(1_000)
        rig.tv.events.onFailed(1, 1, "late")
        assertNull(rig.engine.stuck.value)
        assertTrue(rig.engine.isPlaying && rig.tv.aloud)
    }

    @Test
    fun `a failure of a song the TV doesn't name leaves the one playing alone, and how the TV stands counts`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.told()
        val before = rig.tv.number
        rig.tv.events.onFailed(null, null, "one of them")
        assertEquals("the TV is asked", before + 1, rig.tv.number)
        rig.run(1_000)
        assertNull(rig.engine.stuck.value)
        assertTrue(rig.engine.isPlaying)
        assertEquals(emptyList<String>(), rig.told())

        rig.tv.events.onFailed(null, null, "one of them")
        rig.tv.remote(TvDoing.IDLE, idle = TvIdle.FAILED)
        assertEquals(TvStuck(1, TvTrouble.CANT_PLAY), rig.engine.stuck.value)

        val later = Rig(this)
        later.play()
        later.told()
        later.tv.events.onFailed(null, null, "one of them")
        later.run(15_000)
        later.tv.say(TvReport(later.tv.answered, TvDoing.PLAYING, 3, 500))
        assertEquals("Next twice on the remote", listOf("start 2", "start 3 natural"), later.told())
        assertNull(later.engine.stuck.value)
    }

    @Test
    fun `a song the TV went on to and has paused by its first word is paused, never stuck`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.told()
        rig.tv.silent = true
        rig.tv.remoteNext()
        rig.tv.remote(TvDoing.PAUSED)
        rig.tv.silent = false
        rig.tv.say()
        assertEquals(listOf("start 2"), rig.told())
        assertEquals(false to Player.STATE_READY, rig.engine.playWhenReady to rig.engine.playbackState)
        rig.run(90_000)
        assertNull(rig.engine.stuck.value)
        assertEquals(false to TvDoing.PAUSED, rig.engine.playWhenReady to rig.tv.doing)
        rig.tv.remote(TvDoing.PLAYING)
        assertTrue(rig.engine.isPlaying)
        assertEquals(emptyList<String>(), rig.told())
    }

    @Test
    fun `a song to come that failed without a name leaves Next on the remote alone, the one playing is still said`() = runTest {
        /** Where a failure without a name leaves the TV: on [next], the song before having played on till then or not. */
        fun after(playedOn: Boolean, next: Long) = Rig(this).apply {
            play(positionMs = 60_000)
            told()
            tv.events.onFailed(null, null, "one of them")
            if (playedOn) run(1_000) else tv.say()
            tv.say(TvReport(tv.answered, TvDoing.PLAYING, next, 500))
        }
        val skipped = after(playedOn = true, next = 2)
        assertNull(skipped.engine.stuck.value)
        assertEquals(listOf("start 2"), skipped.told())
        assertTrue(skipped.engine.isPlaying)
        assertEquals("passed by the TV", TvStuck(2, TvTrouble.CANT_PLAY), after(playedOn = true, next = 3).engine.stuck.value)
        assertEquals("an old word of it", TvStuck(1, TvTrouble.CANT_PLAY), after(playedOn = false, next = 2).engine.stuck.value)
    }

    @Test
    fun `a song that failed without a name is said when it is passed at its turn, not when it had begun to play`() = runTest {
        for ((doing, stuck) in listOf(TvDoing.LOADING to TvStuck(2, TvTrouble.CANT_PLAY), TvDoing.PLAYING to null)) {
            val rig = Rig(this)
            rig.play(positionMs = 193_000)
            rig.told()
            rig.tv.events.onFailed(null, null, "one of them")
            // Asked, the TV says that the song before plays on.
            rig.run(1_000)
            rig.tv.say(TvReport(rig.tv.answered, doing, 2, 0))
            rig.tv.say(TvReport(rig.tv.answered, TvDoing.PLAYING, 3, 500))
            assertEquals("$doing", stuck, rig.engine.stuck.value)
            assertEquals("$doing", listOfNotNull("start 2 natural", "start 3".takeIf { stuck == null }), rig.told())
        }
    }

    @Test
    fun `a failure without a name is not forgotten while the connection is broken`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 193_000)
        rig.told()
        rig.tv.events.onFailed(null, null, "one of them")
        rig.tv.cut = true
        rig.engine.broken()
        rig.run(15_000)
        rig.tv.cut = false
        rig.engine.connected(back = true)
        rig.tv.say(TvReport(rig.tv.answered, TvDoing.PLAYING, 3, 5_000))
        assertEquals(TvStuck(2, TvTrouble.CANT_PLAY), rig.engine.stuck.value)
        assertEquals(listOf("start 2 natural"), rig.told())
    }

    @Test
    fun `a failure without a name told while the connection is broken says nothing of the songs after it`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 60_000)
        rig.told()
        rig.tv.cut = true
        rig.engine.broken()
        rig.tv.events.onFailed(null, null, "one of them")
        rig.tv.cut = false
        rig.engine.connected(back = true)
        // The song playing may have gone on: Next on the remote is no failure.
        rig.tv.say(TvReport(rig.tv.answered, TvDoing.PLAYING, 2, 500))
        assertNull(rig.engine.stuck.value)
        assertEquals(listOf("start 2"), rig.told())
    }

    @Test
    fun `another song the TV didn't take stands stuck and the one before is off, one it took goes on though its answer was lost`() = runTest {
        val refused = Rig(this)
        refused.play()
        refused.told()
        refused.tv.next = FakeTv.Fate.REFUSED
        refused.engine.seek(1, 0)
        refused.run(1_000)
        assertEquals(TvStuck(2, TvTrouble.NO_ANSWER), refused.engine.stuck.value)
        assertEquals(listOf("start 2"), refused.told())
        assertFalse(refused.tv.aloud)
        refused.engine.setPlayWhenReady(true)
        refused.run(1_000)
        assertTrue(refused.engine.isPlaying)
        assertEquals(2L, refused.tv.uid)

        val lost = Rig(this)
        lost.play()
        lost.asked()
        lost.tv.next = FakeTv.Fate.ANSWER_LOST
        lost.engine.seek(1, 0)
        lost.run(1_000)
        assertNull(lost.engine.stuck.value)
        assertTrue(lost.engine.isPlaying)
        assertEquals(2L, lost.tv.uid)
        assertEquals(1, lost.asked().count { it.startsWith("load") })
    }

    @Test
    fun `a pause the TV refused is asked once more, one it made counts though its answer was lost`() = runTest {
        for ((fate, again, plays) in listOf(
            Triple(FakeTv.Fate.REFUSED, FakeTv.Fate.DONE, false),
            Triple(FakeTv.Fate.REFUSED, FakeTv.Fate.REFUSED, true),
            Triple(FakeTv.Fate.ANSWER_LOST, FakeTv.Fate.DONE, false),
        )) {
            val rig = Rig(this)
            rig.play()
            rig.tv.next = fate
            rig.engine.setPlayWhenReady(false)
            assertFalse(rig.engine.playWhenReady)
            rig.tv.next = again
            rig.run(500)
            assertEquals("$fate, $again", plays, rig.tv.aloud)
            assertEquals("$fate, $again", plays, rig.engine.isPlaying)
            near(rig.tv.positionMs, rig.engine.positionMs, within = 100)
        }
    }

    @Test
    fun `a pause asked as the TV went on to the next song goes out once that plays`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 197_700)
        rig.run(700)
        rig.told()
        rig.engine.setPlayWhenReady(false)
        rig.run(2_000)
        assertEquals(listOf("start 2 natural"), rig.told())
        assertEquals(2L, rig.tv.uid)
        assertFalse(rig.tv.aloud || rig.engine.playWhenReady)
        near(rig.tv.positionMs, rig.engine.positionMs)
        // Each pause has its second time.
        rig.engine.setPlayWhenReady(true)
        rig.run(500)
        rig.tv.next = FakeTv.Fate.REFUSED
        rig.engine.setPlayWhenReady(false)
        rig.run(500)
        assertFalse(rig.tv.aloud)
    }

    @Test
    fun `a song to come whose answer was lost is never on the TV twice`() = runTest {
        for (fate in listOf(FakeTv.Fate.REFUSED, FakeTv.Fate.ANSWER_LOST)) {
            val rig = Rig(this)
            rig.engine.setPlayWhenReady(true)
            rig.engine.load(rig.queue, 0, 0)
            rig.run(60)
            rig.tv.next = fate
            rig.run(2_000)
            assertTrue(rig.engine.isPlaying)
            assertEquals("$fate", listOf(1L), rig.tv.has.map { it.uid })
            rig.engine.setRepeat(Repeat.ALL)
            rig.run(1_000)
            assertEquals("$fate", (1L..6L).toList(), rig.tv.has.map { it.uid })
            // With no change after it, the next song is loaded as this one ends.
            val left = Rig(this)
            left.engine.setPlayWhenReady(true)
            left.engine.load(left.queue, 0, 195_000)
            left.run(60)
            left.tv.next = fate
            left.run(8_000)
            assertEquals("$fate", listOf("start 1", "start 2 natural"), left.told())
            assertEquals("$fate", listOf("load [1] 195000 true", "load [2] 0 true"), left.asked().filter { it.startsWith("load") })
            assertTrue("$fate", left.tv.uid == 2L && left.engine.isPlaying)
        }
    }

    @Test
    fun `a jump asked as the TV went on to the next song moves nothing there`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 197_700)
        rig.run(700)
        rig.told()
        rig.asked()
        rig.engine.seek(0, 50_000)
        rig.run(2_000)
        assertEquals(2L, rig.tv.uid)
        assertEquals(2L, rig.playing)
        near(rig.tv.positionMs, rig.engine.positionMs)
        assertEquals(listOf("seek 50000", "start 2"), rig.told())
        assertEquals(emptyList<String>(), rig.asked().filter { it.startsWith("load") })
    }

    @Test
    fun `somebody else's song on the TV just picked gives way, and is theirs once KJB's was there`() = runTest {
        val rig = Rig(this)
        rig.engine.connected(back = false)
        rig.tv.taken()
        assertFalse(rig.engine.ours)
        assertEquals(emptyList<TvLeft>(), rig.gone)
        rig.play()
        assertTrue(rig.engine.ours)
        assertTrue(rig.engine.isPlaying && rig.tv.aloud)
        rig.tv.taken()
        assertFalse(rig.engine.ours)
        assertEquals(listOf(TvLeft.TAKEN), rig.gone)
    }

    @Test
    fun `a TV that has nothing any more and doesn't say why was stopped, and a place it doesn't know is no place`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 60_000)
        rig.told()
        val place = rig.engine.positionMs
        rig.tv.say(TvReport(rig.tv.answered, TvDoing.PLAYING, 1, null))
        assertEquals(place, rig.engine.positionMs)
        rig.run(500)
        rig.tv.say(TvReport(rig.tv.answered, TvDoing.IDLE, null, null))
        assertFalse(rig.engine.playWhenReady)
        assertEquals(place + 500, rig.engine.positionMs)
        assertEquals(Player.STATE_READY, rig.engine.playbackState)
        assertEquals(emptyList<String>(), rig.told())
    }

    @Test
    fun `waiting for more of a song on the TV is neither a pause nor a jump`() = runTest {
        val rig = Rig(this)
        rig.play(positionMs = 60_000)
        rig.told()
        val place = rig.engine.positionMs
        rig.tv.say(TvReport(rig.tv.answered, TvDoing.LOADING, 1, place, willPlay = true))
        assertTrue(rig.engine.playWhenReady)
        assertFalse(rig.engine.isPlaying)
        rig.tv.silent = true
        rig.run(3_000)
        assertEquals("it stands", place, rig.engine.positionMs)
        rig.tv.silent = false
        rig.tv.say(TvReport(rig.tv.answered, TvDoing.PLAYING, 1, place))
        assertTrue(rig.engine.isPlaying)
        assertEquals(emptyList<String>(), rig.told())
    }

    @Test
    fun `another song or a pause under way as the connection broke is made once it is back`() = runTest {
        val moved = Rig(this)
        moved.play()
        moved.engine.seek(3, 0)
        moved.run(60)
        moved.tv.cut = true
        moved.engine.broken()
        moved.run(5_000)
        moved.asked()
        moved.tv.cut = false
        moved.engine.connected(back = true)
        moved.run(1_000)
        assertEquals("load [4] 0 true", moved.asked().first())
        assertEquals(4L, moved.tv.uid)
        assertTrue(moved.engine.isPlaying)

        val paused = Rig(this)
        paused.play()
        paused.engine.setPlayWhenReady(false)
        paused.tv.cut = true
        paused.engine.broken()
        paused.run(5_000)
        assertTrue("it never heard", paused.tv.aloud)
        paused.tv.cut = false
        paused.engine.connected(back = true)
        paused.run(1_000)
        assertFalse(paused.tv.aloud || paused.engine.playWhenReady)
    }

    @Test
    fun `the TV is emptied once it can be, only of what KJB gave it, and not for a new name`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.asked()
        rig.engine.connected(back = true)
        assertEquals("its name changed", emptyList<String>(), rig.asked())
        rig.tv.cut = true
        rig.engine.broken()
        rig.engine.load(emptyList(), -1, 0)
        assertEquals(emptyList<String>(), rig.asked())
        rig.tv.cut = false
        rig.engine.connected(back = true)
        assertEquals(listOf("clear"), rig.asked())
        rig.run(1_000)
        rig.engine.connected(back = true)
        assertEquals("once", emptyList<String>(), rig.asked())

        val other = Rig(this)
        other.play()
        other.tv.cut = true
        other.engine.broken()
        other.engine.load(emptyList(), -1, 0)
        other.tv.cut = false
        other.asked()
        other.engine.connected(back = false)
        assertEquals("another TV has nothing of it", emptyList<String>(), other.asked())
    }

    @Test
    fun `the song before doesn't play on while the one picked has no file yet`() = runTest {
        val rig = Rig(this)
        rig.play()
        rig.server.missing = setOf(2)
        rig.engine.seek(1, 0)
        rig.run(500)
        assertFalse(rig.tv.aloud)
        assertEquals(TvStuck(2, TvTrouble.NO_FILE), rig.engine.stuck.value)
        // Next and Play, as the message about it has them: the one after has none either, and is tried once.
        rig.server.missing = setOf(2, 3)
        rig.engine.jump(2, 0)
        rig.engine.setPlayWhenReady(true)
        rig.run(500)
        assertEquals(TvStuck(3, TvTrouble.NO_FILE), rig.engine.stuck.value)
    }

    @Test
    fun `the log ends the song playing once, when the next one fails at its turn, not before nor at an old error`() = runTest {
        val early = Rig(this)
        early.play()
        early.tv.fail(2)
        val late = Rig(this)
        late.play(positionMs = 190_000)
        late.run(5_000)
        late.tv.fail(2)
        // Of the song before, told as the next one plays already.
        val old = Rig(this)
        old.play(positionMs = 190_000)
        old.run(12_000)
        old.engine.failed(1, 1, "refused")
        assertTrue(old.playing == 2L && old.engine.isPlaying)
        for ((rig, over) in listOf(early to 0, late to 1, old to 1)) {
            val log = rig.log.text()
            assertTrue(log, "song failed" in log)
            assertEquals(log, over, log.split("song over").size - 1)
        }
    }

    @Test
    fun `the log holds no title, path or address`() = runTest {
        val rig = Rig(this)
        rig.tv.cantPlay = setOf(2)
        rig.play()
        rig.engine.seek(1, 0)
        rig.run(2_000)
        val log = rig.log.text()
        for (step in listOf("load 1: audio/mpeg", "load 1 answered", "PLAYING at", "song failed")) assertTrue("$step: $log", step in log)
        for (word in listOf("Paper", "Songs/", ".mp3", "http")) assertFalse("$word: $log", word in log)
    }
}

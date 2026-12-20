package app.lyrify.player

import app.lyrify.audio.FakeSlot
import app.lyrify.library.Song
import app.lyrify.library.song
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayCounter
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.as310
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue bridge's cases on :app's side: plays kept across a restart through :app's FakePlayLog, playback
 * resumption (Guava), and the queue's end on the engine (FakeSlot). The rest: :shared's QueueBridgeTest.
 */
class QueueBridgeServiceTest {
    private val songs: List<Song> = (1..8).map { song("Music/Harbour Glass/0$it Paper Lantern $it.mp3", album = "Harbour Glass", track = it, durationMs = 180_000L + it) }
    private val refs = songs.map { it.ref }

    private var wall = 1_000_000L

    /**
     * What the service sends on a restart: the queue loaded at its place starts a play there, paused ([PlayTracker.start]
     * with the engine's position, a Position right after the Started). The counter goes on with the play it kept, and a
     * restored song never played leaves nothing.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a queue restored after a restart goes on as the play kept before it, and one never played leaves no play`() = runTest {
        val log = FakePlayLog()
        val share = MutableStateFlow<Int?>(50)
        val started = wall
        val before = PlayTracker(PlayCounter(log, share, backgroundScope), wall = { wall })
        before.start(refs[0], 180_000, positionMs = 0, playing = true)
        for (at in 5_000L..60_000L step 5_000L) {
            wall += 5_000
            before.position(at, playing = true)
        }
        before.position(60_000, playing = false)
        runCurrent()

        // The app starts again: the player loads the song at its place, paused, then plays it to its end.
        wall += 600_000
        val after = PlayTracker(PlayCounter(log, share, backgroundScope), wall = { wall })
        after.start(refs[0], 180_000, positionMs = 60_000, playing = false)
        after.position(60_000, playing = true)
        for (at in 65_000L..175_000L step 5_000L) {
            wall += 5_000
            after.position(at, playing = true)
        }
        wall += 5_000
        // On to the next song, which the app stops before it is played: no play of it.
        after.start(refs[1], 180_000, positionMs = 0, playing = false, ended = PlayEnd.FINISHED)
        after.end()
        runCurrent()

        assertEquals(listOf(LoggedPlay(refs[0], started, 180_000, counted = true)), log.plays.as310())
    }

    // Playback resumption (a headset's or a car's play after KJB was closed)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `resumption hands over the queue once the queues and the library are read`() = runTest {
        val answer = resumption(backgroundScope, timeoutMs = 10_000, none = "none", ready = { true }) { "queue" }
        runCurrent()
        assertTrue(answer.isDone)
        assertEquals("queue", answer.get())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `resumption answers with nothing when the library cannot be read, takes too long, or the service ends`() = runTest {
        val unreadable = resumption(backgroundScope, timeoutMs = 10_000, none = "none", ready = { false }) { "queue" }
        runCurrent()
        assertTrue(unreadable.isDone)
        assertEquals("none", unreadable.get())

        val slow = resumption(backgroundScope, timeoutMs = 10_000, none = "none", ready = { awaitCancellation() }) { "queue" }
        advanceTimeBy(10_001)
        assertTrue(slow.isDone)
        assertEquals("none", slow.get())

        val service = CoroutineScope(coroutineContext + Job())
        val ended = resumption(service, timeoutMs = 10_000, none = "none", ready = { awaitCancellation() }) { "queue" }
        runCurrent()
        service.cancel()
        runCurrent()
        assertTrue(ended.isDone)
        assertEquals("none", ended.get())
    }

    // The queue's end

    @Test
    fun `the queue's end parks the player at its first song, paused, but leaves it as it is while a live Camp's follower drives it`() {
        // Camp sync (cs1 item 2): KJB 4.3 paused at a Camp's end and went back to the first song, which the follower took
        // for the member's own Pause and stepped them out of the Camp.
        val clock = { 0L }
        val following = FakeSlot(0, clock, { 180_000L })
        following.load(listOf(Projected(1, songs[0]), Projected(2, songs[1])), 1, 179_000)
        following.setPlayWhenReady(true)
        following.calls.clear()
        parkAtEnd(following, following = true)
        assertEquals(emptyList<String>(), following.calls)
        assertTrue(following.playWhenReady)
        assertEquals(1, following.index)
        val alone = FakeSlot(1, clock, { 180_000L })
        alone.load(listOf(Projected(1, songs[0]), Projected(2, songs[1])), 1, 179_000)
        alone.setPlayWhenReady(true)
        alone.calls.clear()
        parkAtEnd(alone, following = false)
        assertEquals(listOf("play false", "seek 0 0"), alone.calls)
        // cs1 item 12: the pause at the queue's end is the player's own, never the user's, so a host whose queue ran out is
        // not stepped out of its Camp; the user's own Pause still is.
        assertEquals(PausedBy.CAMP, pausedBy(alone.pausedFor))
        alone.setPlayWhenReady(true)
        alone.setPlayWhenReady(false)
        assertEquals(PausedBy.USER, pausedBy(alone.pausedFor))
    }
}

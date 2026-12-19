package app.lyrify.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sleep timer's driver on a fake player with virtual time. Its rules: :shared's SleepRulesTest. */
@OptIn(ExperimentalCoroutinesApi::class)
class SleepTest {
    // The driver, on a fake player

    private class Run(val port: FakeExtrasPort, val timer: MutableStateFlow<SleepTimer?>, val driver: SleepDriver, var stops: Int = 0, var parks: Int = 0)

    private fun TestScope.driving(timer: SleepTimer?, setup: FakeExtrasPort.() -> Unit = {}): Run {
        val port = FakeExtrasPort().apply(setup)
        val flow = MutableStateFlow(timer)
        lateinit var run: Run
        val driver = SleepDriver(port, flow, { testScheduler.currentTime }, stopped = { run.stops++ }, parked = { run.parks++ })
        run = Run(port, flow, driver)
        backgroundScope.launch { driver.run() }
        runCurrent()
        return run
    }

    @Test
    fun `by time, the driver fades the last 15 s, pauses at the end, and gives the volume back`() = runTest {
        val run = driving(sleepFor(1, now = testScheduler.currentTime))
        advanceTimeBy(45_000)
        runCurrent()
        assertEquals(1f, run.port.volume, 0.01f)
        advanceTimeBy(7_500)
        runCurrent()
        assertEquals(0.125f, run.port.volume, 0.01f)
        assertTrue(run.port.playing)
        advanceTimeBy(7_000)
        runCurrent()
        // Near silence just before the end, still playing.
        assertTrue(run.port.volume < 0.001f)
        assertTrue(run.port.playing)
        advanceTimeBy(700)
        runCurrent()
        assertFalse(run.port.playing)
        assertEquals(1f, run.port.volume, 0f)
        assertNull(run.timer.value)
        assertEquals(1, run.stops)
        // Stopped in the middle of a song: no park at a song's start.
        assertEquals(0, run.parks)
    }

    @Test
    fun `turned off in the fade, the music plays on at full volume`() = runTest {
        val run = driving(sleepFor(1, now = testScheduler.currentTime))
        advanceTimeBy(53_000)
        runCurrent()
        assertTrue(run.port.volume < 0.5f)
        run.timer.value = null
        runCurrent()
        assertEquals(1f, run.port.volume, 0f)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(run.port.playing)
        assertEquals(0, run.stops)
    }

    @Test
    fun `a new timer replaces the one running`() = runTest {
        val run = driving(sleepFor(1, now = testScheduler.currentTime))
        advanceTimeBy(30_000)
        run.timer.value = sleepFor(15, now = testScheduler.currentTime)
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(run.port.playing)
        assertEquals(1f, run.port.volume, 0f)
        assertEquals(0, run.stops)
    }

    @Test
    fun `by songs, the driver fades the last song and stops the music at the start of the next one`() = runTest {
        val run = driving(sleepAfter(2))
        run.driver.songEnded()
        assertEquals(SleepTimer.BySongs(songs = 2, left = 1), run.timer.value)
        runCurrent()
        assertTrue(run.port.playing)
        run.port.positionMs = 192_500
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(0.125f, run.port.volume, 0.01f)
        // The song ended: the next one has started, and stops there, at its start.
        run.port.index = 1
        run.port.positionMs = 120
        run.driver.songEnded()
        runCurrent()
        assertFalse(run.port.playing)
        assertEquals(1 to 0L, run.port.seeks.last())
        assertEquals(1f, run.port.volume, 0f)
        assertNull(run.timer.value)
        assertEquals(1, run.stops)
        // That song waits at its start: parked, so it does not resume at a place kept for it.
        assertEquals(1, run.parks)
    }

    @Test
    fun `End of chapter stops the music at the chapter's end, and a seek past it waits for the next chapter's`() = runTest {
        val run = driving(SleepTimer.ByChapter(endMs = 100_000, ends = listOf(100_000, 200_000)))
        run.port.positionMs = 150_000
        run.driver.seeked(150_000)
        assertEquals(200_000L, (run.timer.value as SleepTimer.ByChapter).endMs)
        run.port.positionMs = 200_000
        advanceTimeBy(1_100)
        runCurrent()
        assertFalse(run.port.playing)
        assertNull(run.timer.value)
        assertEquals(1, run.stops)
    }

    @Test
    fun `nothing left to play ends a timer by songs as when it fires, saying so, and a timer by time runs on`() = runTest {
        // The queue's last song taken out while it played: the service stopped the player first (QueueBridge).
        val songs = driving(SleepTimer.BySongs(songs = 3, left = 2)) { playing = false }
        songs.driver.queueEnded()
        runCurrent()
        assertNull(songs.timer.value)
        assertEquals(1, songs.stops)
        assertEquals(1f, songs.port.volume, 0f)
        assertEquals(0, songs.parks)

        val set = sleepFor(30, now = testScheduler.currentTime)
        val time = driving(set) { playing = false }
        time.driver.queueEnded()
        runCurrent()
        assertEquals(set, time.timer.value)
        assertEquals(0, time.stops)
    }

    @Test
    fun `the end of the queue ends a timer by songs, with no timer a song's end changes nothing`() = runTest {
        val run = driving(sleepAfter(5))
        run.driver.queueEnded()
        runCurrent()
        assertNull(run.timer.value)
        assertEquals(1f, run.port.volume, 0f)
        assertFalse(run.port.playing)
        run.port.playing = true
        run.driver.songEnded()
        runCurrent()
        assertTrue(run.port.playing)
        assertTrue(run.port.seeks.isEmpty())
    }
}

package app.lyrify.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The sleep timer's rules: by time and by songs, and the ease-out fade over the last 15 s. The driver: :app's SleepTest. */
class SleepTest {
    private val song = 200_000L

    @Test
    fun `a timer by time runs from when it is set, and the sheet's songs choices count the song playing`() {
        assertEquals(SleepTimer.ByTime(endsAt = 1_000 + 15 * 60_000, minutes = 15), sleepFor(15, now = 1_000))
        assertEquals(SleepTimer.ByTime(endsAt = 20 * 60_000, minutes = 20, custom = true), sleepFor(20, now = 0, custom = true))
        assertEquals(SleepTimer.BySongs(songs = 1, left = 1), sleepAfter(1))
        assertEquals(SleepTimer.BySongs(songs = 3, left = 3), sleepAfter(3))
        assertEquals(listOf(15, 30, 45, 60), SLEEP_MINUTES)
        assertEquals(listOf(1, 3, 5), SLEEP_SONGS)
    }

    @Test
    fun `by time, full volume until the last 15 s, then an ease-out fade to silence while playing, and the stop when the time is up`() {
        assertEquals(15_000L, SLEEP_FADE_MS)
        val timer = sleepFor(15, now = 0) as SleepTimer.ByTime
        // Well before: nothing to do until the fade starts.
        assertEquals(SleepStep(1f, stops = false, nextMs = 15 * 60_000 - SLEEP_FADE_MS), sleepStep(timer, 0, 0, song, 1f))
        assertEquals(1f, sleepStep(timer, timer.endsAt - 15_000, 0, song, 1f).volume, 0.001f)
        // Ease-out: the volume falls fast at first, then ever more gently into silence (the cube of the share left).
        assertEquals(0.421875f, sleepStep(timer, timer.endsAt - 11_250, 0, song, 1f).volume, 0.001f)
        val half = sleepStep(timer, timer.endsAt - 7_500, 0, song, 1f)
        assertEquals(0.125f, half.volume, 0.001f)
        assertFalse(half.stops)
        assertTrue(half.nextMs!! in 1..1_000)
        assertEquals(0.001f, sleepStep(timer, timer.endsAt - 1_500, 0, song, 1f).volume, 0.0001f)
        // Every step a little quieter than the one before, and each fall smaller than the last (the stop itself aside).
        val steps = (15_000L downTo 100L step 100).map { sleepStep(timer, timer.endsAt - it, 0, song, 1f).volume }
        steps.zipWithNext().forEach { (before, after) -> assertTrue(after <= before) }
        val falls = steps.zipWithNext { before, after -> before - after }
        falls.zipWithNext().forEach { (sooner, later) -> assertTrue(later <= sooner + 1e-6f) }
        // Paused in the fade: the volume holds the fade's level, so the music comes back on the curve, never at full;
        // the time runs on. Before the fade a pause changes nothing.
        assertEquals(sleepFadeVolume(5_000), sleepStep(timer, timer.endsAt - 5_000, 0, song, 1f).volume, 0f)
        assertEquals(1f, sleepStep(timer, timer.endsAt - 60_000, 0, song, 1f).volume, 0f)
        assertTrue(sleepStep(timer, timer.endsAt, 0, song, 1f).stops)
        assertTrue(sleepStep(timer, timer.endsAt + 60_000, 0, song, 1f).stops)
        assertEquals(5_000L, sleepLeftMs(timer, timer.endsAt - 5_000, 0, song, 1f))
        assertEquals(0L, sleepLeftMs(timer, timer.endsAt + 9, 0, song, 1f))
    }

    @Test
    fun `by songs, only the last song fades, over its last 15 s at the speed it plays`() {
        val three = sleepAfter(3)
        assertNull(sleepLeftMs(three, 0, 195_000, song, 1f))
        assertEquals(SleepStep(1f, stops = false, nextMs = null), sleepStep(three, 0, 195_000, song, 1f))
        val last = SleepTimer.BySongs(songs = 3, left = 1)
        assertEquals(30_000L, sleepLeftMs(last, 0, 170_000, song, 1f))
        assertEquals(1f, sleepStep(last, 0, 170_000, song, 1f).volume, 0f)
        assertEquals(1f, sleepStep(last, 0, 185_000, song, 1f).volume, 0.001f)
        assertEquals(0.125f, sleepStep(last, 0, 192_500, song, 1f).volume, 0.001f)
        // Twice as fast, 15 s of the song are 7.5 s of time.
        assertEquals(7_500L, sleepLeftMs(last, 0, 185_000, song, 2f))
        assertEquals(0.125f, sleepStep(last, 0, 185_000, song, 2f).volume, 0.001f)
        // A length not known yet: full volume, and a look again soon.
        val unknown = sleepStep(last, 0, 0, 0, 1f)
        assertEquals(1f, unknown.volume, 0f)
        assertTrue(unknown.nextMs!! in 1..1_000)
        // The end of the song is not a stop here: the song ending is ([sleepAfterSong]).
        assertFalse(sleepStep(last, 0, song, song, 1f).stops)
    }

    @Test
    fun `a song played to its end counts one, and the last one ends the timer, by time songs do not count`() {
        assertEquals(SleepTimer.BySongs(songs = 3, left = 2), sleepAfterSong(sleepAfter(3)))
        assertEquals(SleepTimer.BySongs(songs = 3, left = 1, custom = true), sleepAfterSong(SleepTimer.BySongs(3, 2, custom = true)))
        assertNull(sleepAfterSong(sleepAfter(1)))
        val byTime = sleepFor(30, now = 5)
        assertEquals(byTime, sleepAfterSong(byTime))
    }

    @Test
    fun `End of chapter fades and stops at the chapter's end at the speed it plays, and a seek moves it to the chapter landed in`() {
        val timer = SleepTimer.ByChapter(endMs = 600_000, ends = listOf(300_000, 600_000, 900_000))
        assertEquals(100_000L, sleepLeftMs(timer, 0, 500_000, 900_000, 1f))
        assertEquals(50_000L, sleepLeftMs(timer, 0, 500_000, 900_000, 2f))
        assertEquals(1f, sleepStep(timer, 0, 500_000, 900_000, 1f).volume, 0f)
        assertEquals(0.125f, sleepStep(timer, 0, 592_500, 900_000, 1f).volume, 0.001f)
        assertFalse(sleepStep(timer, 0, 592_500, 900_000, 1f).stops)
        assertTrue(sleepStep(timer, 0, 600_000, 900_000, 1f).stops)
        assertEquals(900_000L, timer.seekedTo(650_000).endMs)
        assertEquals(300_000L, timer.seekedTo(10_000).endMs)
        assertEquals(900_000L, timer.seekedTo(950_000).endMs)
        // The file played to its end: the timer is done.
        assertNull(sleepAfterSong(timer))
    }
}

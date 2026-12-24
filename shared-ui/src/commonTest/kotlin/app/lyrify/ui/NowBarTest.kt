package app.lyrify.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Now bar's rules, on both phones; another app's song and session are :app's AndroidNowBarTest. */
class NowBarTest {
    private val other = OtherNow("Harbour Glass", cover = null, paths = listOf("/music/Paper Lanterns.mp3"), app = "Samsung Music", packageName = "com.sec.android.app.music")

    /** A fake of what KJB's own player supplies (milestone P1). */
    private fun own(playing: Boolean) = OwnNow(title = "Quiet Engines", artist = "The Lamplighters", cover = null, playing = playing)

    // Own, companion or hidden

    @Test
    fun nothingLoadedAnywhereHidesTheBar() {
        assertEquals(NowBarShows.Hidden, nowBarShows(own = null, other = null, otherPlaying = false))
    }

    @Test
    fun kjbsOwnSongShowsWhileItPlaysEvenWhenAnotherAppHasASongToo() {
        assertEquals(NowBarShows.Own(own(playing = true)), nowBarShows(own(playing = true), other, otherPlaying = true))
        assertEquals(NowBarShows.Own(own(playing = true)), nowBarShows(own(playing = true), null, otherPlaying = false))
    }

    @Test
    fun anotherAppThatPlaysTakesTheBarFromKjbsPausedQueue() {
        assertEquals(NowBarShows.Companion(other, playing = true), nowBarShows(own(playing = false), other, otherPlaying = true))
    }

    @Test
    fun kjbsPausedQueueShowsWhenNoOtherAppPlays() {
        assertEquals(NowBarShows.Own(own(playing = false)), nowBarShows(own(playing = false), other, otherPlaying = false))
        assertEquals(NowBarShows.Own(own(playing = false)), nowBarShows(own(playing = false), null, otherPlaying = false))
    }

    @Test
    fun anotherAppsPausedSongShowsWhenKjbHasNothingLoaded() {
        assertEquals(NowBarShows.Companion(other, playing = false), nowBarShows(null, other, otherPlaying = false))
    }

    // The other app's progress ring

    @Test
    fun aPlayingSessionMovesOnFromItsLastReportAtItsSpeedAPausedOneStays() {
        assertEquals(13_000L, sessionPosition(positionMs = 10_000, reportedAt = 1_000, speed = 1f, playing = true, now = 4_000, durationMs = 200_000))
        assertEquals(16_000L, sessionPosition(positionMs = 10_000, reportedAt = 1_000, speed = 2f, playing = true, now = 4_000, durationMs = 200_000))
        assertEquals(10_000L, sessionPosition(positionMs = 10_000, reportedAt = 1_000, speed = 1f, playing = false, now = 4_000, durationMs = 200_000))
    }

    @Test
    fun thePositionNeverRunsPastTheSongsEndOrBeforeItsStart() {
        assertEquals(200_000L, sessionPosition(positionMs = 199_000, reportedAt = 1_000, speed = 1f, playing = true, now = 10_000, durationMs = 200_000))
        assertEquals(0L, sessionPosition(positionMs = -5, reportedAt = 0, speed = 1f, playing = false, now = 0, durationMs = 200_000))
    }

    @Test
    fun aSessionThatNeverSaidWhenItReportedItsPositionIsNotMovedOn() {
        assertEquals(10_000L, sessionPosition(positionMs = 10_000, reportedAt = 0, speed = 1f, playing = true, now = 4_000_000, durationMs = 200_000))
        assertEquals(0.05f, ringShare(sessionPosition(10_000, 0, 1f, true, 4_000_000, 200_000), 200_000), 0.0001f)
    }

    // Controlling the other app

    @Test
    fun aSessionThatEndedOrNeverSaidItsStateGivesTheBarNoPlayOrPause() {
        val toggled = mutableListOf<Boolean>()
        val companion = NowBarShows.Companion(other, playing = true)
        val known = OtherPlayback(playing = true, positionMs = 0, reportedAt = 1, speed = 1f, durationMs = 200_000)
        assertNull(barPlayPause(companion, ownPlayPause = {}, otherPlayback = known, otherToggle = null))
        assertNull(barPlayPause(companion, ownPlayPause = {}, otherPlayback = null, otherToggle = { toggled += it }))
        barPlayPause(companion, ownPlayPause = {}, otherPlayback = known, otherToggle = { toggled += it })!!.invoke()
        assertEquals(listOf(true), toggled)
        assertNull(barPlayPause(NowBarShows.Hidden, ownPlayPause = {}, otherPlayback = known, otherToggle = { toggled += it }))
    }

    @Test
    fun kjbsOwnSongPlaysAndPausesKjbsOwnPlayer() {
        var pressed = 0
        barPlayPause(NowBarShows.Own(own(playing = true)), ownPlayPause = { pressed++ }, otherPlayback = null, otherToggle = null)!!.invoke()
        assertEquals(1, pressed)
    }

    @Test
    fun theRingsShareIsThePositionOverTheLengthEmptyWhenTheLengthIsUnknown() {
        assertEquals(0.5f, ringShare(positionMs = 100_000, durationMs = 200_000), 0.0001f)
        assertEquals(0f, ringShare(positionMs = 100_000, durationMs = null), 0.0001f)
        assertEquals(0f, ringShare(positionMs = 100_000, durationMs = 0), 0.0001f)
    }
}

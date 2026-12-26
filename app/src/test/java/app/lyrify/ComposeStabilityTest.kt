package app.lyrify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Classes that moved into :shared keep the skipping :app's Compose compiler gave them only through their line in
 * compose-stability.conf (lyrify-bench handoff/ios/design.md 4.2). A merge that takes one side of the file drops the
 * other side's lines with every test still green, as the I4a merge into U2a did, so the moves' lines are pinned here.
 */
class ComposeStabilityTest {
    @Test
    fun `the I3a, I4a, U2a, U2c, U2d0a, U3a, U4a, U4b and U4d moves' lines are listed stable once`() {
        val lines = File("../compose-stability.conf").readLines().map { it.trim() }
        assertEquals(emptyList<String>(), MOVED.filter { name -> lines.count { it == name } != 1 })
    }

    private companion object {
        val MOVED = listOf(
            // I3a
            "app.lyrify.player.Projected",
            "app.lyrify.player.Edit.Remove",
            "app.lyrify.player.Edit.Move",
            "app.lyrify.player.Edit.Replace",
            "app.lyrify.player.AfterError.Skip",
            "app.lyrify.player.AfterError.Stop",
            "app.lyrify.player.AfterError.Wait",
            "app.lyrify.player.PlayerAt",
            "app.lyrify.player.PlaybackPlace",
            "app.lyrify.player.QueuesJson",
            "app.lyrify.player.PlaybackJson",
            "app.lyrify.player.SleepTimer.ByTime",
            "app.lyrify.player.SleepTimer.BySongs",
            "app.lyrify.player.SleepStep",
            // I4a
            "app.lyrify.library.SongsRead.Unavailable",
            "app.lyrify.library.LibraryState.Loading",
            "app.lyrify.library.LibraryState.Unreadable",
            // U2a
            "app.lyrify.lyrics.Candidate",
            "app.lyrify.lyrics.LocalTrack",
            "app.lyrify.data.LedgerState",
            "app.lyrify.player.NoPlayback",
            "app.lyrify.player.QueueTarget",
            "app.lyrify.player.PlayerUi",
            "app.lyrify.player.Transport",
            // U2c part 1
            "app.lyrify.huddle.Want",
            // U2d0a
            "app.lyrify.library.PlaylistsState",
            // U3a
            "app.lyrify.player.Playing",
            "app.lyrify.player.ExtrasSaid.Resumed",
            "app.lyrify.player.ExtrasSaid.SleepEnded",
            "app.lyrify.player.SkipAmounts",
            "app.lyrify.books.BookEntry",
            // U4a
            "app.lyrify.stats.NoPlays",
            // U4d
            "app.lyrify.library.search.Match",
            "app.lyrify.library.search.LyricHit",
            "app.lyrify.library.search.Hit<*>",
            "app.lyrify.library.search.LibraryHits",
            // U4b
            "app.lyrify.stats.WhenPlayed.DaysAgo",
            "app.lyrify.stats.WhenPlayed.Never",
            "app.lyrify.stats.WhenPlayed.OnDate",
            "app.lyrify.stats.WhenPlayed.Today",
            "app.lyrify.stats.WhenPlayed.Yesterday",
        )
    }
}

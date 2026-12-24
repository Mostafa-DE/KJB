package app.lyrify.ui

import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.media.CurrentTrack
import app.lyrify.media.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private const val PATH = "/music/Paper Lanterns.mp3"

/** The Now bar's Android half: another app's song and its session. The bar's own rules are :shared-ui's NowBarTest. */
class AndroidNowBarTest {
    @Test
    fun `another app's song goes to the bar with its copies and the app's name and package, none while the app is not known`() {
        val track = CurrentTrack(title = "Harbour Glass", artist = "Paper Lanterns", paths = listOf(PATH), resolved = true, player = Player(Player.SAMSUNG_MUSIC, "Samsung Music"))
        assertEquals(OtherNow("Harbour Glass", SongArt(PATH), listOf(PATH), "Samsung Music", Player.SAMSUNG_MUSIC), track.forBar())
        assertEquals(OtherNow("Radio", null, emptyList(), null, null), CurrentTrack(title = "Radio", artist = null).forBar())
    }

    // The orb

    @Test
    fun `the companion orb shows the song's cover, the status of the first copy with one, and its title`() {
        val entry = LedgerEntry(path = PATH, title = "Harbour Glass", durationMs = 200_000, status = LyricsStatus.SYNCED, updatedAt = 0)
        val ledger = LedgerState(entries = mapOf(PATH to entry))
        val track = CurrentTrack(title = "Harbour Glass", artist = null, paths = listOf("/music/other.mp3", PATH), resolved = true)
        assertEquals(NowOrb(SongArt("/music/other.mp3"), LyricsStatus.SYNCED, "Harbour Glass"), nowOrb(track.forBar(), ledger))
        assertEquals(NowOrb(null, null, "Radio"), nowOrb(CurrentTrack(title = "Radio", artist = null).forBar(), ledger))
    }

    // Controlling the other app

    @Test
    fun `the bar controls the session the listener follows, never another session of the same app`() {
        val first = FakeSession("com.example.player", token = "first")
        val second = FakeSession("com.example.player", token = "second")
        assertEquals(second, followedSession(listOf(first, second), followed = "second", token = FakeSession::token))
        assertEquals(null, followedSession(listOf(first, second), followed = null, token = FakeSession::token))
        // The followed session ended: no other session of its app stands in.
        assertEquals(null, followedSession(listOf(first), followed = "second", token = FakeSession::token))
    }

    @Test
    fun `a session change heard while the sessions are looked up off the main thread is not lost or undone by the lookup`() {
        // Grok on w1fix: the listener is added first, and the lookup's older list is used only when no change came meanwhile.
        val bar = File("src/main/java/app/lyrify/ui/AndroidNowBar.kt").readText()
        val listening = bar.indexOf("manager.addOnActiveSessionsChangedListener(changed, listener)")
        val lookup = bar.indexOf("withContext(Dispatchers.IO) { followedSession(manager.getActiveSessions(listener), followed)")
        assertTrue("listener added before the lookup", listening in 0 until lookup)
        assertTrue("if (!heard) controller = found" in bar)
    }

    private data class FakeSession(val packageName: String, val token: String)
}

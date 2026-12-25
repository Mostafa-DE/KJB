package app.lyrify.ui

import android.widget.TextView
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.ViewMatchers.withSubstring
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.lyrify.library.SongRef
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The lyrics' own text menu (user feedback 2026-11-25, items 94 and 123), on the phone: a tap on a synced line still goes
 * there; a hold on one turns the lines into text with the held word selected, and never seeks; a hold on the lock
 * screen's lines (no song to quote) is a tap, and selects nothing; plain lyrics are text to select. Made-up names and
 * lines only.
 */
@RunWith(AndroidJUnit4::class)
class LyricsSelectionDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val lines = (0 until 30).map { LrcLine(10_000L + it * 5_000L, "Paper lantern verse ${it + 1}") }
    private var taps = 0

    private fun synced(ui: PlayerUi?) {
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                    SyncedLyrics(lines, position = { 0L }, playing = false, enabled = true, style = PanelLine, frame = PanelFrame, ui = ui, entry = null, quote = remember { mutableStateOf(null) }) { taps++ }
                }
            }
        }
        compose.waitForIdle()
    }

    /** The lines as text to select, when shown: found by their [words], as Compose's own lines are no TextView. */
    private fun selectable(words: String = FIRST): TextView? {
        var found: TextView? = null
        onView(withSubstring(words)).check { view, _ -> found = view as? TextView }
        return found
    }

    /** A hold on the first line's first word. */
    private fun holdFirstLine() {
        compose.onNodeWithText(FIRST).performTouchInput { longClick(Offset(left + 40f, centerY)) }
        compose.waitForIdle()
    }

    @Test
    fun aTapOnASyncedLineStillGoesThere() {
        synced(ui())
        compose.onNodeWithText(FIRST).performClick()
        compose.runOnIdle { assertEquals(1, taps) }
        assertNull(selectable())
    }

    @Test
    fun aHoldOnASyncedLineSelectsAWordOfItAndNeverSeeks() {
        synced(ui())
        holdFirstLine()
        compose.runOnIdle { assertEquals(0, taps) }
        val text = selectable()
        assertNotNull(text)
        compose.runOnIdle {
            assertTrue(text!!.hasSelection())
            assertTrue(text.text.substring(text.selectionStart, text.selectionEnd).trim() in FIRST)
        }
    }

    @Test
    fun aHeldLinesTextGoesBackToTheLinesThatFollowTheSongWhenTheNextSongStarts() {
        val next = lines.map { it.copy(text = it.text.replace("Paper lantern", "Harbour glass")) }
        var song by mutableStateOf(lines)
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                    SyncedLyrics(song, position = { 0L }, playing = false, enabled = true, style = PanelLine, frame = PanelFrame, ui = ui(), entry = null, quote = remember { mutableStateOf(null) }) { taps++ }
                }
            }
        }
        compose.waitForIdle()
        holdFirstLine()
        assertNotNull(selectable())
        compose.runOnIdle { song = next }
        compose.waitForIdle()
        // The next song's lines follow it, not held as text.
        compose.onNodeWithText(next.first().text).assertExists()
        assertNull(selectable(next.first().text))
    }

    @Test
    fun theLockScreensSyncedLinesAreNeverSelected() {
        synced(null)
        holdFirstLine()
        // With no words to select, a hold is a tap as the finger lifts.
        compose.runOnIdle { assertEquals(1, taps) }
        assertNull(selectable())
    }

    @Test
    fun plainLyricsAreTextToSelectAtOnce() {
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                    StillLyrics(lines.map { it.text }, PanelStill, PaddingValues(), ui(), entry = null, quote = remember { mutableStateOf(null) })
                }
            }
        }
        compose.waitForIdle()
        assertTrue(selectable()?.isTextSelectable == true)
    }

    private fun ui(): PlayerUi {
        val songs = listOf("Paper Lantern", "Harbour Glass").map { SongRef("/Music/KJB test/$it.mp3") }
        val book = QueueBook().play(songs, 0, QueueSource(SourceKind.ALBUM, "album:x", "Harbour Demo"), now = 1).book
        val queue = book.current!!
        return PlayerUi(book, queue, queue.current!!, song = null, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
    }

    private companion object {
        const val FIRST = "Paper lantern verse 1"
    }
}

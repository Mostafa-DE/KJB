package app.lyrify.ui

import android.text.Selection
import android.text.Spannable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The synced lines following the song on screen (u5fix): where the line playing is in the first frames after the lines
 * open, and the wait after words were selected. Made-up names and lines only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class LyricsFollowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val lines = (0 until 60).map { LrcLine(it * 4_000L, "Lantern line $it") }

    /** The middle of the line showing [words], from the top of the lines' box, px; null while it is not laid out. */
    private fun middleOf(words: String): Float? {
        val box = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot
        return compose.onAllNodesWithText(words).fetchSemanticsNodes().singleOrNull()?.boundsInRoot?.center?.y?.minus(box.top)
    }

    @Test
    fun linesOpenedMidSongShowTheLinePlayingAtItsPlaceFromTheFirstFramesWithNoScroll() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LyrifyTheme {
                Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                    SyncedLyrics(lines, { 160_500L }, enabled = true, PanelLine, PanelFrame, ui = null, entry = null, quote = remember { mutableStateOf(null) }) {}
                }
            }
        }
        // Three frames: a scroll over the 40 lines above it (the token's 300 ms) is far from done by then.
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        val middle = middleOf("Lantern line 40")
        assertNotNull("line 40 is not on screen yet: the lines scroll there from the top", middle)
        val viewport = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height
        assertEquals(viewport * PanelFrame.anchor, middle!!, 2f)
    }

    /** A made-up song playing, for the lines a hold selects words in. */
    private val playing: PlayerUi by lazy {
        val lantern = song("Music/Made up/Paper Lantern.mp3", title = "Paper Lantern")
        val book = QueueBook().play(listOf(lantern.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        playerUi(book, Repeat.OFF, place = null, Transport(), library = Library.of(listOf(lantern), Settings()), now = 0)!!
    }

    /** The selectable text (a platform TextView) showing [words], if any. */
    private fun textWith(words: String): TextView? {
        fun find(view: View): TextView? = when {
            view is TextView && view.text.contains(words) -> view
            view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        return find(compose.activity.window.decorView)
    }

    @Test
    fun linesLeftAfterSelectingWordsWaitBeforeFollowingTheSongAgainEvenIfItMovedOnSeveralLinesMeanwhile() {
        var position by mutableLongStateOf(40_500L)
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                LyrifyTheme {
                    Box(Modifier.fillMaxWidth().height(600.dp).testTag("lines")) {
                        SyncedLyrics(lines, { position }, enabled = true, PanelLine, PanelFrame, ui = playing, entry = null, quote = remember { mutableStateOf(null) }) {}
                    }
                }
            }
        }
        compose.waitForIdle()
        val viewport = compose.onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot.height
        assertEquals(viewport * PanelFrame.anchor, middleOf("Lantern line 10")!!, 2f)
        // Words of line 10 selected while the song moves on three lines.
        compose.onNodeWithText("Lantern line 10").performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            textWith("Lantern line 10") != null
        }
        compose.runOnIdle { position = 52_500L }
        // Nothing selected and a tap: back to the lines, left where they were for the wait after any touch.
        compose.runOnUiThread {
            val text = textWith("Lantern line 10")!!
            Selection.removeSelection(text.text as Spannable)
            text.performClick()
        }
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            textWith("Lantern line 10") == null
        }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals("the lines followed the song at once", viewport * PanelFrame.anchor, middleOf("Lantern line 10") ?: Float.NaN, 2f)
    }
}

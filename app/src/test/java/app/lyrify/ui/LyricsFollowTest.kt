package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import app.lyrify.lyrics.LrcLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The synced lines following the song on screen (u5fix): where the line playing is in the first frames after the lines
 * open. Made-up lines only.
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
}

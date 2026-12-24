package app.lyrify.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.LedgerState
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Now bar on the iPhone (U3b-1): KJB's own song only, its spoken names, Play/Pause on the player, and what opens it. */
@OptIn(ExperimentalTestApi::class)
class NowBarIosTest {
    private val player = FakePlayer()
    private var opened = 0
    private var own: OwnNow? by mutableStateOf(OwnNow("Paper Lantern", "Kit Calloway", cover = null, playing = true))

    @BeforeTest
    fun covers() {
        coverPort = IosCovers
    }

    private fun ComposeUiTest.showBar() = setContent {
        LyrifyTheme {
            val shows = nowBarShows(own, other = null, otherPlaying = false)
            NowBar(shows, remember { LedgerState() }, other = null, onOpen = { opened++ }, onPlayPause = barPlayPause(shows, player::playPause, otherPlayback = null, otherToggle = null), tour = Modifier)
        }
    }

    @Test
    fun theBarSaysItsSongAndItsPlayButtonTapsThePlayerUnderTheNameOfWhatItDoes() = runComposeUiTest {
        showBar()
        onNodeWithContentDescription("Open the player, Paper Lantern, Kit Calloway, No album").assertExists()
        onNodeWithContentDescription("Play").assertDoesNotExist()
        onNodeWithContentDescription("Pause").performClick()
        waitForIdle()
        assertEquals(listOf("playPause"), player.taps)
        own = own?.copy(playing = false, artist = null, album = "Harbour Glass")
        waitForIdle()
        onNodeWithContentDescription("Pause").assertDoesNotExist()
        onNodeWithContentDescription("Open the player, Paper Lantern, No artist, Harbour Glass").assertExists()
        onNodeWithContentDescription("Play").performClick()
        waitForIdle()
        assertEquals(listOf("playPause", "playPause"), player.taps)
        assertEquals(0, opened)
    }

    @Test
    fun aTapAndASwipeUpOpenThePlayerAndNothingLoadedShowsNoBar() = runComposeUiTest {
        showBar()
        val bar = onNodeWithContentDescription("Open the player, Paper Lantern", substring = true)
        bar.performClick()
        waitForIdle()
        assertEquals(1, opened)
        bar.performTouchInput { swipeUp(startY = centerY, endY = centerY - 200f * density) }
        waitForIdle()
        assertEquals(2, opened)
        assertEquals(emptyList(), player.taps)
        own = null
        waitForIdle()
        bar.assertDoesNotExist()
    }
}

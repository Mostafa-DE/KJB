package app.lyrify.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.LedgerState
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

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
    fun theRingFollowsTheSongAndTheFriendAndTheToursMarkComeWithTheBar() = runComposeUiTest {
        var share by mutableStateOf(0f)
        setContent {
            LyrifyTheme {
                NowBar(
                    nowBarShows(own, other = null, otherPlaying = false), remember { LedgerState() }, other = null, onOpen = {}, onPlayPause = {},
                    tour = Modifier.testTag("tour"), progress = { share }, friend = { Text("Auk plays ${it.title}") },
                )
            }
        }
        val bar = onNodeWithContentDescription("Open the player, Paper Lantern", substring = true)
        // The ring at three and nine o'clock, its 2.5 dp stroke whole at any density: 48 dp wide, 8 dp in.
        fun sides(): List<List<Color>> = bar.captureToImage().toPixelMap().let { shot ->
            listOf(52..57, 7..12).map { dp -> ((dp.first * density.density).toInt()..(dp.last * density.density).toInt()).map { x -> shot[x, shot.height / 2] } }
        }
        val (right, left) = sides()
        share = 0.5f
        waitForIdle()
        val (halfRight, halfLeft) = sides()
        assertNotEquals(right, halfRight)
        assertEquals(left, halfLeft)
        share = 1f
        waitForIdle()
        assertNotEquals(left, sides().last())
        val friend = onNodeWithText("Auk plays Paper Lantern").fetchSemanticsNode().boundsInRoot
        assertTrue(bar.fetchSemanticsNode().boundsInRoot.right <= friend.left)
        assertTrue(friend.right <= onNodeWithContentDescription("Pause").fetchSemanticsNode().boundsInRoot.left)
        onNodeWithTag("tour").assertExists()
        own = null
        waitForIdle()
        onNodeWithTag("tour").assertDoesNotExist()
        onNodeWithText("Auk plays Paper Lantern").assertDoesNotExist()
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

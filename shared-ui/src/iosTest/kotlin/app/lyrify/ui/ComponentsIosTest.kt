package app.lyrify.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Received
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A LyrifySheet on the iPhone: it opens with its handle; a button or a swipe down puts it away (u-plan.md, U1e). A friend's postcard (U2c). */
@OptIn(ExperimentalTestApi::class)
class ComponentsIosTest {
    // A postcard asks the settings whether a song waits for Wi-Fi.
    private val own = OwnSettings()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() = own.close()

    @Test
    fun `a sheet opens and closes`() = runComposeUiTest {
        var open by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme {
                    if (open) {
                        LyrifySheet(onDismiss = { open = false }) {
                            LyrifyButton("Close", { open = false })
                        }
                    }
                }
            }
        }
        onNodeWithTag(SHEET_HANDLE_TAG).assertExists()
        onNodeWithText("Close").performClick()
        waitForIdle()
        onNodeWithTag(SHEET_HANDLE_TAG).assertDoesNotExist()
    }

    @Test
    fun `a swipe down puts the sheet away through its own dismissal`() = runComposeUiTest {
        var open by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme {
                    if (open) LyrifySheet(onDismiss = { open = false }) { BasicText("Notes") }
                }
            }
        }
        onNodeWithTag(SHEET_HANDLE_TAG).performTouchInput { swipeDown(startY = centerY, endY = centerY + 2_000f) }
        waitForIdle()
        assertFalse(open)
        onNodeWithTag(SHEET_HANDLE_TAG).assertDoesNotExist()
    }

    @Test
    fun `a sheet still asked for takes one dismissal and comes back and stays while it works`() = runComposeUiTest {
        var away = 0
        var busy by mutableStateOf(false)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                LyrifyTheme { LyrifySheet(onDismiss = { away++ }, dismissible = !busy) { BasicText("Notes") } }
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false
        fun tapAndSlideTo(part: Float) {
            fun top() = onNodeWithText("Notes").getUnclippedBoundsInRoot().top
            val rest = top()
            val there = rest + (onNodeWithContentDescription("Close sheet").getUnclippedBoundsInRoot().bottom - rest) * part
            onNodeWithContentDescription("Close sheet").performClick()
            var frames = 0
            while (top() < there && frames++ < 200) mainClock.advanceTimeByFrame()
            assertTrue(top() >= there, "it slid $part of its way")
            onNodeWithText("Notes").assertIsDisplayed()
        }
        // Material takes a sheet for hidden from half of its way, and its scrim still takes a tap.
        tapAndSlideTo(0.9f)
        onNodeWithContentDescription("Close sheet").performClick()
        mainClock.advanceTimeBy(500)
        onNodeWithText("Notes").assertIsNotDisplayed()
        assertEquals(1, away)
        mainClock.advanceTimeBy(2_000)
        onNodeWithText("Notes").assertIsDisplayed()

        busy = true
        mainClock.advanceTimeBy(100)
        onNodeWithText("Notes").performTouchInput { swipeDown(startY = centerY, endY = centerY + 2_000f) }
        mainClock.advanceTimeBy(2_000)
        onNodeWithText("Notes").assertIsDisplayed()
        assertEquals(1, away)

        // Work that begins as it slides away.
        busy = false
        mainClock.advanceTimeBy(100)
        tapAndSlideTo(0.1f)
        busy = true
        mainClock.advanceTimeBy(500)
        onNodeWithText("Notes").assertIsNotDisplayed()
        mainClock.advanceTimeBy(2_000)
        onNodeWithText("Notes").assertIsDisplayed()
        assertEquals(1, away)
        busy = false
        mainClock.advanceTimeBy(100)
        onNodeWithContentDescription("Close sheet").performClick()
        mainClock.advanceTimeBy(500)
        onNodeWithText("Notes").assertIsNotDisplayed()
        assertEquals(2, away)
        mainClock.autoAdvance = true
    }

    @Test
    fun `a friend's postcard draws on the iPhone in the colour Android gives them`() = runComposeUiTest {
        // A friend's colour is from their id's hash, the JVM's on both phones: "out-f1"'s is below zero.
        assertEquals(FriendColors[5], friendColor("f1"))
        assertEquals(FriendColors[4], friendColor("out-f1"))
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme { KeptPostcard(Received("m1", "f1", 5, Card(CardKind.SONG, listOf(lantern))), "Wren", friendColor("f1"), matcher = null, tilt = 0f, onOpen = {}, onPlay = {}) }
            }
        }
        onNodeWithText("From Wren").assertExists()
        onNodeWithText("NEW").assertExists()
    }
}

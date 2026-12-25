package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** A sheet that stays up while what it asks changes, as the Camp's asks to join do, one friend after another. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class SheetDismissTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Who the sheet asks about; null: no sheet. */
    private var asked by mutableStateOf<String?>(null)
    private val turnedAway = mutableListOf<String>()

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun show(next: (String) -> String? = { null }) {
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                LyrifyTheme {
                    asked?.let { name ->
                        LyrifySheet(
                            onDismiss = {
                                turnedAway += name
                                asked = next(name)
                            },
                        ) { Text("$name asks to join") }
                    }
                }
            }
        }
    }

    private fun SemanticsNodeInteraction.dragAway() = performTouchInput { swipeDown(startY = centerY, endY = centerY + 1_500f, durationMillis = 150) }

    @Test
    fun aSheetPutAwayAnswersForWhatItShowsNowAndNotForWhatItOpenedWith() {
        show()
        val ways = listOf("content", "handle", "scrim", "back")
        val answered = ways.associateWith { way ->
            turnedAway.clear()
            asked = "Wren"
            settle()
            asked = "Auk"
            settle()
            compose.onNodeWithText("Auk asks to join").assertIsDisplayed()

            when (way) {
                "content" -> compose.onNodeWithText("Auk asks to join").dragAway()
                "handle" -> compose.onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).dragAway()
                "scrim" -> compose.onNode(hasContentDescription("Close sheet")).performSemanticsAction(SemanticsActions.OnClick)
                else -> (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
            }
            settle()
            turnedAway.toList()
        }

        assertEquals(ways.associateWith { listOf("Auk") }, answered)
    }

    @Test
    fun probeTheNextAskShowsOnceTheFirstIsPutAway() {
        show { if (it == "Wren") "Auk" else null }
        val shown = listOf("content", "handle", "scrim", "back").associateWith { way ->
            asked = "Wren"
            settle()
            when (way) {
                "content" -> compose.onNodeWithText("Wren asks to join").dragAway()
                "handle" -> compose.onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).dragAway()
                "scrim" -> compose.onNode(hasContentDescription("Close sheet")).performSemanticsAction(SemanticsActions.OnClick)
                else -> (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
            }
            settle()
            val seen = runCatching { compose.onNodeWithText("Auk asks to join").assertIsDisplayed() }.isSuccess
            asked = null
            settle()
            seen
        }
        assertEquals(mapOf("content" to true, "handle" to true, "scrim" to true, "back" to true), shown)
    }

    @Test
    fun probeASheetThatWillNotCloseYetComesBack() {
        show { it }
        val shown = listOf("content", "handle", "scrim", "back").associateWith { way ->
            asked = "Wren"
            settle()
            when (way) {
                "content" -> compose.onNodeWithText("Wren asks to join").dragAway()
                "handle" -> compose.onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).dragAway()
                "scrim" -> compose.onNode(hasContentDescription("Close sheet")).performSemanticsAction(SemanticsActions.OnClick)
                else -> (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
            }
            settle()
            val seen = runCatching { compose.onNodeWithText("Wren asks to join").assertIsDisplayed() }.isSuccess
            asked = null
            settle()
            seen
        }
        assertEquals(mapOf("content" to true, "handle" to true, "scrim" to true, "back" to true), shown)
    }
}

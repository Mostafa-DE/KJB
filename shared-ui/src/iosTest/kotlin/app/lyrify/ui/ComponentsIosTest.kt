package app.lyrify.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertFalse

/** A LyrifySheet on the iPhone: it opens with its handle; a button or a swipe down puts it away (u-plan.md, U1e). */
@OptIn(ExperimentalTestApi::class)
class ComponentsIosTest {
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
}

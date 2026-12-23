package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.library.SongRef
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Camp's sheets on the iPhone (U2g): no app trash, so no Delete mine; its song files keep nothing yet. */
@OptIn(ExperimentalTestApi::class)
class CampSheetsIosTest {
    @Test
    fun anotherVersionsSheetWithNoTrashOffersOnlyKeepBoth() = runComposeUiTest {
        var kept = 0
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme { CampCopiesSheet("Paper Lantern", "Kit", onDelete = null, onKeep = { kept++ }, onDismiss = {}) }
            }
        }
        onNodeWithText("You have another version").assertExists()
        onNodeWithText("Delete mine").assertDoesNotExist()
        onNodeWithText("Keep both").performClick()
        waitForIdle()
        assertEquals(1, kept)
    }

    @Test
    fun aSaveOnATemporaryCopyAsksTheGraphsSongFilesAndClosesWhenNothingIsSaved() = runComposeUiTest {
        var closed = 0
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme { CampSaveAsk(SongRef("kjbfile://file-9"), onDismiss = { closed++ }) {} }
            }
        }
        onNodeWithText("Save").performClick()
        waitUntil(timeoutMillis = 10_000) { closed == 1 }
        assertEquals(1, closed)
    }
}

package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Huddle's sheets and Sent to you on the iPhone (U2e): the sender sheet and a selection's bar, as they need no Huddle.
 * The sheets that read a friend's cards wait for the Huddle, which the iPhone's graph has from U2h on.
 */
@OptIn(ExperimentalTestApi::class)
class HuddleSheetsIosTest {
    @Test
    fun theSenderSheetListsEveryoneThenEachFriendWithTheirCards() = runComposeUiTest {
        val picked = mutableListOf<String?>()
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme {
                    SenderSheet(null, total = 3, fresh = 1, friends = listOf(SenderRow("f-wren", "Wren", 2, 1)), past = listOf(SenderRow("f-auk", "Auk", 1, 0)), failed = false, onRetry = {}, onPick = { picked += it }, onDismiss = {})
                }
            }
        }
        onNodeWithText("Show cards from").assertExists()
        onNodeWithText("3 cards from 2 friends").assertExists()
        onNodeWithText("2 cards").assertExists()
        onNodeWithText("Past friends").assertExists()
        onNodeWithText("Wren").performClick()
        waitForIdle()
        assertEquals(listOf<String?>("f-wren"), picked)
    }

    @Test
    fun theSixGlyphsU2eAddsDrawPaths() = runComposeUiTest {
        val added = listOf(Glyph.ALBUM, Glyph.CHECK_CIRCLE, Glyph.EDIT, Glyph.HISTORY, Glyph.SWAP_HORIZ, Glyph.VISIBILITY_OFF)
        var paths = emptyMap<Glyph, Int>()
        setContent { paths = added.associateWith { vectorOf(glyph(it)).root.filterIsInstance<VectorPath>().size } }
        waitForIdle()
        assertEquals(emptyList(), added.filter { (paths[it] ?: 0) == 0 })
    }

    @Test
    fun aSelectionsBarSaysHowManyAreSelectedAndWhatACampTakes() = runComposeUiTest {
        var all = 0
        setContent { CompositionLocalProvider(LocalUiGraph provides IosUiGraph) { LyrifyTheme { SelectionTopBar(12, all = false, under = false, backdrop = null, cap = 10, onLeave = {}) { all++ } } } }
        onNodeWithText("12 selected").assertExists()
        onNodeWithText("Camp takes 10").assertExists()
        onNodeWithText("All").performClick()
        waitForIdle()
        assertEquals(1, all)
    }
}

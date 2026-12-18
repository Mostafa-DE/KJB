package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneOffset

/** The index strip on the phone: on a long list only, a touch or TalkBack jumping to a letter, and the handle of a list with none. Made-up names only. */
@RunWith(AndroidJUnit4::class)
class IndexStripDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    /** :shared-ui's words for [name], as the unit tests' SharedStrings.kt reads them: its Res is internal. */
    private fun sharedWords(name: String): String {
        val res = Class.forName("app.lyrify.sharedui.Res")
        val all = Class.forName("app.lyrify.sharedui.ActualResourceCollectorsKt").getMethod("getAllStringResources", res).invoke(null, res.getField("INSTANCE").get(null))
        check(all is Map<*, *>)
        val words = all[name]
        check(words is StringResource) { name }
        return runBlocking { getString(words) }
    }

    /** 12 made-up rows for each letter, A to Z. */
    private val names = ('A'..'Z').flatMap { letter -> (1..12).map { "$letter made-up song $it" } }

    @Composable
    private fun Rows(rows: List<String>, state: LazyListState, letters: Boolean = true) {
        val index = remember(rows) { listIndex(rows) { if (letters) IndexKey.Name(it) else null } }
        Box(Modifier.size(360.dp, 640.dp)) {
            IndexedList(index, state, PaddingValues(0.dp)) {
                LazyColumn(state = state) {
                    items(rows) { Text(it, Modifier.height(64.dp)) }
                }
            }
        }
    }

    @Test
    fun aLongListHasTheStripAndATouchAtItsFootJumpsToZ() {
        val state = LazyListState()
        compose.setContent { Rows(names, state) }
        val strip = compose.onNodeWithContentDescription(sharedWords("index_strip"))
        strip.assertIsDisplayed()
        // At rest the strip is hidden and takes no touch.
        strip.performTouchInput {
            down(Offset(centerX, height - 2f))
            up()
        }
        compose.runOnIdle { assertEquals(0, state.firstVisibleItemIndex) }
        touchTheFootWhileShown(strip)
        compose.runOnIdle { assertEquals(names.indexOf("Z made-up song 1"), state.firstVisibleItemIndex) }
    }

    @Test
    fun talkBackMovesTheStripStopByStop() {
        val state = LazyListState()
        compose.setContent { Rows(names, state) }
        // Stop 13 of #, A to Z is M.
        compose.onNodeWithContentDescription(sharedWords("index_strip")).performSemanticsAction(SemanticsActions.SetProgress) { it(13f) }
        compose.runOnIdle { assertEquals(names.indexOf("M made-up song 1"), state.firstVisibleItemIndex) }
    }

    @Test
    fun theStripIsOneTalkBackStopNotOnePerLetter() {
        compose.setContent { Rows(names, LazyListState()) }
        compose.onNodeWithContentDescription(sharedWords("index_strip")).assertIsDisplayed()
        compose.onAllNodesWithText("M", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun atTwiceTheFontSizeTheStripStillFitsAndJumps() {
        val state = LazyListState()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) { Rows(names, state) }
        }
        val strip = compose.onNodeWithContentDescription(sharedWords("index_strip"))
        strip.assertWidthIsEqualTo(26.dp)
        touchTheFootWhileShown(strip)
        compose.runOnIdle { assertEquals(names.indexOf("Z made-up song 1"), state.firstVisibleItemIndex) }
    }

    /** A touch at the strip's foot while it shows: it hides at rest, so the list is dragged a little first. */
    private fun touchTheFootWhileShown(strip: SemanticsNodeInteraction) {
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(100.dp.toPx(), 300.dp.toPx()))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(100)
        strip.performTouchInput {
            down(Offset(centerX, height - 2f))
            up()
        }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aShortListHasNoStrip() {
        compose.setContent { Rows(names.take(6), LazyListState()) }
        compose.onNodeWithContentDescription(sharedWords("index_strip")).assertDoesNotExist()
        compose.onNodeWithContentDescription(sharedWords("index_handle")).assertDoesNotExist()
    }

    @Test
    fun aLongListInItsOwnOrderHasTheHandleInstead() {
        val state = LazyListState()
        compose.setContent { Rows(names, state, letters = false) }
        compose.onNodeWithContentDescription(sharedWords("index_strip")).assertDoesNotExist()
        compose.onNodeWithContentDescription(sharedWords("index_handle")).performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        compose.runOnIdle { assertTrue("${state.firstVisibleItemIndex}", state.firstVisibleItemIndex > names.size - 20) }
    }
}

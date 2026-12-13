package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.R
import app.lyrify.settings.DockTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The main pages' header on the phone (user 2026-12-13: Insights in reach from anywhere, its pill just before Huddle's):
 * Library, Favourites with a button of its own, Insights' and Huddle's roots on a 360, 390 and 412 dp screen, at the
 * phone's own font and twice it, left to right and right to left. Insights' word gives way first, then Huddle's word,
 * then the Insights chip; the title is never cut while the Insights chip or a word shows, Huddle's glyph always stays,
 * and TalkBack meets the title, the page's buttons, Insights and Huddle in reading order. The screen's width is set by
 * its density, as in [DockDeviceTest].
 */
@RunWith(AndroidJUnit4::class)
class HeaderDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val nav = Navigator(NavState.start(DockTab.SEARCH))
    private var header by mutableStateOf(Header(360.dp, DockTab.LIBRARY))
    private var pxPerDp = 1f

    @Test
    fun onEveryWidthAndFontBothWaysTheHeaderGivesWayInOrderAndNeverCutsTheTitleWhileInsightsShows() {
        start(header)
        listOf(360.dp, 390.dp, 412.dp).forEach { width ->
            listOf(1f, 2f).forEach { fontScale ->
                listOf(false, true).forEach { rtl ->
                    listOf(DockTab.LIBRARY, DockTab.FAVOURITES, DockTab.INSIGHTS, DockTab.HUDDLE).forEach { tab ->
                        header = Header(width, tab, fontScale, rtl)
                        compose.waitForIdle()
                        assertLaidOut()
                    }
                }
            }
        }
    }

    @Test
    fun atThePhonesOwnFontOnA412DpScreenLibraryShowsBothWords() {
        start(Header(412.dp, DockTab.LIBRARY))
        assertTrue("Insights' word", placed(chip(R.string.nav_insights)!!).width > WORD * pxPerDp)
        assertTrue("Huddle's word", placed(chip(R.string.huddle_title)!!).width > WORD * pxPerDp)
    }

    @Test
    fun aTapOnInsightsOpensItsPageAndBackComesBackToTheRootItWasTappedOn() {
        start(Header(412.dp, DockTab.SEARCH))
        val before = nav.state
        chip(R.string.nav_insights)!!.performClick()
        compose.runOnIdle {
            assertEquals(Page.Listening, nav.state.pages.last())
            assertEquals(before, nav.state.back())
        }
    }

    /** The header alone at the screen's top, the whole screen wide, the screen [Header.width] wide by its density. */
    private fun start(first: Header) {
        header = first
        compose.setContent {
            val shown = header
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val scale = constraints.maxWidth / shown.width.value
                val direction = if (shown.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                CompositionLocalProvider(LocalDensity provides Density(scale, shown.fontScale), LocalLayoutDirection provides direction, LocalNavigator provides nav) {
                    LyrifyTheme {
                        SideEffect { pxPerDp = scale }
                        key(shown) {
                            Box(Modifier.fillMaxWidth().testTag(HEADER)) {
                                MainTopBar(shown.tab, under = false, backdrop = null, actions = {
                                    if (shown.tab == DockTab.FAVOURITES || shown.tab == DockTab.HUDDLE) ChromeIconButton(R.drawable.ic_more_horiz, PAGE_BUTTON, {})
                                })
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun assertLaidOut() {
        val shown = header
        val line = placed(compose.onNodeWithTag(HEADER))
        val title = compose.onNode(isHeading()).fetchSemanticsNode().let { Rect(it.positionInRoot, it.size.toSize()) }
        val button = compose.onAllNodesWithContentDescription(PAGE_BUTTON).fetchSemanticsNodes().singleOrNull { it.layoutInfo.isPlaced }?.let { Rect(it.positionInRoot, it.size.toSize()) }
        val insights = chip(R.string.nav_insights)?.let(::placed)
        val huddle = chip(R.string.huddle_title)?.let(::placed)
        // Each one's own root has none of it; Huddle's glyph stays everywhere else.
        if (shown.tab == DockTab.INSIGHTS) assertNull("$shown: Insights on its own root", insights)
        if (shown.tab == DockTab.HUDDLE) assertNull("$shown: Huddle on its own root", huddle) else assertNotNull("$shown: Huddle's glyph", huddle)
        listOfNotNull(insights, huddle).forEach { assertTrue("$shown: a tap of $it", it.width >= 48 * pxPerDp - 1f && it.height >= 48 * pxPerDp - 1f) }
        val insightsWord = insights != null && insights.width > WORD * pxPerDp
        val huddleWord = huddle != null && huddle.width > WORD * pxPerDp
        // The order things give way in: Insights' word, then Huddle's word, then the Insights chip.
        if (insightsWord && huddle != null) assertTrue("$shown: Huddle's word gone before Insights' word", huddleWord)
        if (insights == null && shown.tab != DockTab.INSIGHTS && huddle != null) assertFalse("$shown: the Insights chip gone before Huddle's word", huddleWord)
        // Only then a letter of the title.
        val results = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(context.getString(headerPage(shown.tab))), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        val cut = results.single().let { it.hasVisualOverflow || it.isLineEllipsized(0) }
        if (insights != null || insightsWord || huddleWord) assertFalse("$shown: the title cut while Insights or a word shows", cut)
        // Reading order, mirrored right to left: the title, the page's button, Insights, Huddle, none over the next, the
        // last at the line's end inside its 12 dp.
        val inOrder = listOfNotNull(title, button, insights, huddle)
        val reading = if (shown.rtl) inOrder.map { -it.right to -it.left } else inOrder.map { it.left to it.right }
        reading.zipWithNext().forEach { (before, after) -> assertTrue("$shown: $before then $after", after.first >= before.second - 1f) }
        // Insights clear of Huddle's resting live ring by the top bar's 4 dp item gap.
        if (insights != null && huddle != null) assertTrue("$shown: $insights then $huddle", (if (shown.rtl) insights.left - huddle.right else huddle.left - insights.right) >= 4 * pxPerDp - 1f)
        val last = inOrder.last()
        if (shown.rtl) assertEquals("$shown: at the end", line.left + 12 * pxPerDp, last.left, 1.5f) else assertEquals("$shown: at the end", line.right - 12 * pxPerDp, last.right, 1.5f)
    }

    /** The header's chip named [name] on screen, not the copies it measures and never shows; null when there is none. */
    private fun chip(name: Int): SemanticsNodeInteraction? {
        val all = compose.onAllNodesWithContentDescription(context.getString(name))
        val at = all.fetchSemanticsNodes().indexOfFirst { it.layoutInfo.isPlaced }
        return if (at < 0) null else all[at]
    }

    /** Where [node] is laid out, px in the root, unclipped. */
    private fun placed(node: SemanticsNodeInteraction): Rect {
        val laid: SemanticsNode = node.fetchSemanticsNode()
        return Rect(laid.positionInRoot, laid.size.toSize())
    }

    /** A header to show: the screen's [width], the root [tab], its direction and font. */
    private data class Header(val width: Dp, val tab: DockTab, val fontScale: Float = 1f, val rtl: Boolean = false)

    private companion object {
        const val HEADER = "header"
        const val PAGE_BUTTON = "Page button"

        /** Wider than a pill with its glyph alone (the chip's 48 dp tap) and narrower than any with a word. */
        const val WORD = 56
    }
}

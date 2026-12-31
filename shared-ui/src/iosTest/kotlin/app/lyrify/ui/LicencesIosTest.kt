package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.settings.DockTab
import kotlin.test.Test
import kotlin.test.assertEquals

/** Settings > About > Licences on the iPhone, its texts read from the app's bundle. */
@OptIn(ExperimentalTestApi::class)
class LicencesIosTest {
    private val nav = Navigator(NavState.start(DockTab.TOOLS))

    @Test
    fun licencesListsKjbAndTheNoticesAndARowOpensItsPage() = runComposeUiTest {
        setContent { CompositionLocalProvider(LocalNavigator provides nav, LocalUiGraph provides IosUiGraph) { LyrifyTheme { LicencesPage(IOS_LICENCE_ROWS) } } }
        onNodeWithText("KJB").assertExists()
        onNodeWithText("Notices").performClick()
        waitForIdle()
        assertEquals(listOf<Page>(Page.Licence("Notices")), nav.state.pages)
    }

    /** One text missing from the bundle would leave the whole page unreadable; the page ends with the last of them. */
    @Test
    fun theNoticesAndEveryTextTheyNameAreRead() = runComposeUiTest {
        setContent { CompositionLocalProvider(LocalNavigator provides nav, LocalUiGraph provides IosUiGraph) { LyrifyTheme { IosLicencePage(Page.Licence("Notices")) } } }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Credits").fetchSemanticsNodes().size == 1 }
        onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Creative Commons may be contacted at creativecommons.org."))
    }

    @Test
    fun aNameThisVersionDoesNotListCanNotBeOpened() = runComposeUiTest {
        setContent { CompositionLocalProvider(LocalNavigator provides nav, LocalUiGraph provides IosUiGraph) { LyrifyTheme { IosLicencePage(Page.Licence("Glance")) } } }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("This licence can't be opened.").fetchSemanticsNodes().size == 1 }
    }
}

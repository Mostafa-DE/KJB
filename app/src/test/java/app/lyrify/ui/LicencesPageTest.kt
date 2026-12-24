package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lyrify.R
import app.lyrify.settings.DockTab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings > About > Licences and a row's page as Android draws them, with no add-on installed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class LicencesPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val nav = Navigator(NavState.start(DockTab.TOOLS))

    private fun show(page: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalNavigator provides nav) { LyrifyTheme(content = page) }
    }

    private fun waitFor(words: String) = runCatching { compose.waitUntil(5_000) { compose.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty() } }

    @Test
    fun `Licences lists KJB and the notices, no add-on that is not installed, and a row opens its page`() {
        show { AndroidLicencesPage() }
        compose.onNodeWithText(KJB_LICENCE.name).assertExists()
        ADDON_ROWS.forEach { compose.onAllNodesWithText(it.name).assertCountEquals(0) }
        compose.onNodeWithText(NOTICES.name).performClick()
        compose.waitForIdle()
        assertEquals(listOf<Page>(Page.Licence(NOTICES.name)), nav.state.pages)
    }

    @Test
    fun `a licence's page says what it is of and who holds it, then its text from the app`() {
        show { AndroidLicencePage(Page.Licence(KJB_LICENCE.name)) }
        val permission = "Additional permission under GNU GPL version 3 section 7"
        waitFor(permission)
        compose.onNodeWithText(permission).assertExists()
        compose.onNodeWithText("This app").assertExists()
        compose.onNodeWithText("Copyright KJB contributors").assertExists()
    }

    @Test
    fun `a licence this version does not list can't be opened`() {
        val unreadable = compose.activity.getString(R.string.lic_unreadable)
        show { AndroidLicencePage(Page.Licence("Hologram")) }
        waitFor(unreadable)
        compose.onNodeWithText(unreadable).assertExists()
        compose.onAllNodesWithText("Copyright", substring = true).assertCountEquals(0)
    }

    @Test
    fun `the page of an add-on that is not installed can't be opened`() {
        val unreadable = compose.activity.getString(R.string.lic_unreadable)
        show { AndroidLicencePage(Page.Licence(DL_NOTICES.name)) }
        waitFor(unreadable)
        compose.onNodeWithText(unreadable).assertExists()
    }
}

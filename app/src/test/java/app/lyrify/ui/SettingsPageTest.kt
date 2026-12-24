package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import app.lyrify.models.NpuChips
import app.lyrify.player.StartWhenConnected
import app.lyrify.settings.AudioSettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.Levelling
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Settings' page as each phone's KJB draws it: its rows in their order, those its features leave out, and what search finds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h9000dp")
class SettingsPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Everything that brings a row of its own is on, and every section open. */
    private val all = Settings(
        audio = AudioSettings(levelling = Levelling.AUTO, crossfadeSeconds = 4),
        suggestions = SuggestionSettings(weeklyMix = true),
        nav = NavSettings(settingsSections = SettingsSection.entries.associateWith { true }),
    )

    @Test
    fun `Settings draws each of its rows once, in the order of its items, and search finds the same rows`() {
        show { AndroidPage(all) }
        compose.onNodeWithText("Advanced").performClick()
        val here = rows - SettingItem.TOUR - listOfNotNull(SettingItem.AUTOSTART.takeUnless { StartWhenConnected.supported(compose.activity) }).toSet()
        assertEquals(here, drawn())
        // A title no other row has a word of in its title, line or section, so each search finds its own row.
        for (item in listOf(SettingItem.HEADSET, SettingItem.CRASHES, SettingItem.AI_DOWNLOAD, SettingItem.BOOST, SettingItem.ALBUMS_GAPLESS, SettingItem.WEEKLY_DAY)) {
            search(sharedWords(item.title))
            assertTrue(item.name, item in drawn())
        }
    }

    @Test
    fun `Levelling boost, Keep albums gapless and the mix's day and note are there only while what they set is on`() {
        val off = all.copy(audio = AudioSettings(levelling = Levelling.OFF), suggestions = SuggestionSettings(weeklyMix = false))
        show(stored = off) { AndroidPage(off) }
        compose.onNodeWithText("Advanced").performClick()
        val waiting = listOf(SettingItem.BOOST, SettingItem.ALBUMS_GAPLESS, SettingItem.WEEKLY_DAY, SettingItem.WEEKLY_NOTIFY)
        assertEquals(emptyList<SettingItem>(), drawn().filter { it in waiting })
        assertTrue(SettingItem.OFFLOAD in drawn())
        for (item in waiting) {
            search(sharedWords(item.title))
            assertFalse(item.name, item in drawn())
        }
    }

    @Test
    fun `the iPhone's Settings has only what its KJB does, and search finds nothing else`() {
        show(iphone) { IphonePage(all) }
        assertEquals(
            listOf(
                SettingItem.CLIPS,
                SettingItem.TABS, SettingItem.SKIP_FOLDERS, SettingItem.HIDDEN, SettingItem.SPLIT_ARTISTS, SettingItem.FILE_NAMES,
                SettingItem.THEME, SettingItem.PURE_BLACK, SettingItem.BAR,
                SettingItem.HUDDLE_WIFI, SettingItem.HUDDLE_DOWNLOAD, SettingItem.HUDDLE_ASK,
            ),
            drawn(),
        )
        val sections = SettingsSection.entries.filter { compose.onAllNodesWithText(sharedWords(it.title)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf(SettingsSection.PLAYBACK, SettingsSection.LIBRARY, SettingsSection.DISPLAY, SettingsSection.HUDDLE, SettingsSection.ABOUT), sections)
        compose.onNodeWithText("Advanced").assertDoesNotExist()
        compose.onNodeWithText("Version 1.0").assertExists()
        for (item in rows - drawn().toSet()) {
            search(sharedWords(item.title))
            assertFalse(item.name, item in drawn())
        }
        search("crash")
        compose.onNodeWithText("No setting matches").assertExists()
    }

    @Test
    fun `once the iPhone's player is in, what it plays by has its rows, Advanced among them`() {
        show({ iphone(it).copy(player = true) }) { IphonePage(all) }
        compose.onNodeWithText("Advanced").performClick()
        val added = listOf(SettingItem.REMEMBER, SettingItem.SKIPS, SettingItem.LEVELLING, SettingItem.GAPLESS, SettingItem.BOOST)
        assertEquals(added, drawn().filter { it in added })
        assertFalse(SettingItem.NOTIFICATION_BUTTONS in drawn())
    }

    // Library is the iPhone's second section and Android's third, and the ones after it are long enough to fill the page.
    @Test
    @Config(qualifiers = "w411dp-h400dp")
    fun `a link to a section starts at it, past the ones this phone has none of`() {
        show(iphone) { IphonePage(all, SettingsSection.LIBRARY) }
        compose.onNodeWithText(sharedWords(SettingsSection.LIBRARY.title)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h400dp")
    fun `a row search found is gone to, past the sections this phone has none of`() {
        show(iphone) { IphonePage(all) }
        search("library tab")
        compose.onNodeWithText(sharedWords(SettingItem.TABS.title)).performClick()
        compose.onNodeWithText(sharedWords(SettingItem.TABS.title)).assertIsDisplayed()
    }

    @Test
    fun `the bottom bar's page lists the tabs this phone's KJB has, and no other`() {
        show(iphone) { BottomBarScreen(Settings(), onChange = {}) {} }
        val listed = DockTab.entries.filter { compose.onAllNodes(hasText(sharedWords(it.label)) and isToggleable()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(setOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS, DockTab.QUEUES, DockTab.FAVOURITES, DockTab.HUDDLE), listed.toSet())
    }

    private val rows = SettingItem.entries.filter { it.page == null }

    /** The features UiGraph.ios.kt gives the iPhone. */
    private val iphone: (UiFeatures) -> UiFeatures = {
        it.copy(
            ai = false, downloads = false, startWhenConnected = false, widgets = false, lockLyrics = false, crossfade = false, updates = false,
            camp = false, player = false, playCounts = false, suggestions = false, backupFiles = false,
            insights = false, books = false, mediaService = false, phoneAccess = false, crashReports = false,
        )
    }

    /** The rows on the page, top to bottom, each by its title. */
    private fun drawn(): List<SettingItem> = rows.flatMap { item ->
        val title = sharedWords(item.title)
        compose.onAllNodes(hasText(title)).fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == title }
            .map { item to it.positionInRoot.y }
    }.sortedBy { it.second }.map { it.first }

    private fun search(words: String) = compose.onNode(hasSetTextAction()).performTextReplacement(words)

    /** [stored] is what the page is given: Suggestions reads the store itself. */
    private fun show(changed: (UiFeatures) -> UiFeatures = { it }, stored: Settings = all, page: @Composable () -> Unit) {
        val graph = object : UiGraph by uiGraph {
            override val features = changed(uiGraph.features)
            override val settings = object : SettingsStore {
                override val settings = flowOf(stored)
                override suspend fun update(change: (Settings) -> Settings): Boolean = true
            }
        }
        compose.setContent {
            CompositionLocalProvider(
                LocalUiGraph provides graph,
                LocalNavigator provides remember { Navigator(NavState.start(DockTab.TOOLS)) },
                LocalToasts provides remember { ToastState() },
            ) { LyrifyTheme { page() } }
        }
    }

    @Composable
    private fun AndroidPage(settings: Settings) = AndroidSettingsScreen(
        settings = settings,
        onChange = {},
        grants = Grants(Access(notifications = true, allFiles = true), unrestricted = true, {}, {}, {}),
        ai = AiState(NpuChips.ALL.first(), newEnough = true, models = null, enabled = false, progress = null, hold = null, pluggedIn = true, unrestricted = true, stopping = false),
        aiActions = AiActions({}, {}, {}, {}, { "" }),
        backup = BackupActions({}, {}, {}, {}, lost = false, startFresh = {}),
        versionName = "4.6",
        onOpen = {},
        onBack = {},
    )

    /** As the iPhone's root draws it: no row or section of its own, and What's new, the tour and the licences not there yet. */
    @Composable
    private fun IphonePage(settings: Settings, section: SettingsSection? = null) = SettingsScreen(
        settings = settings,
        onChange = {},
        versionName = "1.0",
        missing = setOf(SettingItem.TOUR, SettingItem.WHATS_NEW, SettingItem.LICENCES),
        onOpen = {},
        section = section,
        phoneSection = { at, _ -> error("$at is not the iPhone's") },
        phoneRow = { item, _ -> error("$item is not the iPhone's") },
        onBack = {},
    )
}

package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import app.lyrify.BuildConfig
import app.lyrify.data.LedgerState
import app.lyrify.models.NpuChips
import app.lyrify.player.StartWhenConnected
import app.lyrify.cast.Tv
import app.lyrify.cast.TvState
import app.lyrify.settings.AdvancedSettings
import app.lyrify.settings.AudioSettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.Levelling
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.LibraryTabSetting
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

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
        advanced = AdvancedSettings(levellingBoostDb = 3),
        nav = NavSettings(settingsSections = SettingsSection.entries.associateWith { true }),
    )

    @Test
    fun `Settings draws each of its rows once, in the order of its items and under its section, and search finds the same rows`() {
        show(tour = Tour()) { AndroidPage(all) }
        compose.onNodeWithText("Advanced").performClick()
        assertEquals(rows - listOfNotNull(SettingItem.AUTOSTART.takeUnless { StartWhenConnected.supported(compose.activity) }).toSet(), drawn())
        assertUnderTheirSections()
        compose.onNodeWithText("50% heard").assertExists()
        compose.onNodeWithText("+3 dB").assertExists()
        // A title no other row has a word of in its title, line or section, so each search finds its own row.
        for (item in listOf(SettingItem.HEADSET, SettingItem.CRASHES, SettingItem.AI_DOWNLOAD, SettingItem.BOOST, SettingItem.ALBUMS_GAPLESS, SettingItem.WEEKLY_DAY)) {
            search(sharedWords(item.title))
            assertTrue(item.name, item in drawn())
        }
        for (choice in listOf("Listen first", "Always keep", "Ask before downloading")) {
            search(choice)
            assertEquals(choice, listOf(SettingItem.HUDDLE_RECEIVED), drawn())
        }
    }

    @Test
    fun `levelling, its boost, crossfade and gapless are off while on the TV, and back after it`() {
        val state = MutableStateFlow<TvState>(TvState.On("Living Room"))
        show(on = tv(state)) { AndroidPage(all) }
        compose.onNodeWithText("Advanced").performClick()
        val names = listOf(SettingItem.LEVELLING, SettingItem.CROSSFADE, SettingItem.BOOST).map { sharedWords(it.title) }
        for (at in listOf(TvState.On("Living Room"), TvState.Lost("Living Room"), TvState.Phone(near = true))) {
            state.value = at
            compose.waitForIdle()
            compose.onAllNodesWithText("Off while on the TV").assertCountEquals(if (at.onPhone) 0 else 5)
            for (name in names) compose.onNode(hasText(name)).run { if (at.onPhone) assertIsEnabled().assertHasClickAction() else assertIsNotEnabled().assertHasNoClickAction() }
            for (item in listOf(SettingItem.GAPLESS, SettingItem.ALBUMS_GAPLESS)) compose.onNode(hasText(sharedWords(item.title)) and isToggleable()).run { if (at.onPhone) assertIsEnabled() else assertIsNotEnabled() }
        }
        compose.onNodeWithText("+3 dB").assertExists()
    }

    @Test
    fun `an open sheet of what is off on a TV goes when the music moves there, and another stays`() {
        val state = MutableStateFlow<TvState>(TvState.Phone(near = true))
        show(on = tv(state)) { AndroidPage(all) }
        compose.onNodeWithText("Advanced").performClick()
        val sheets = listOf(SettingItem.LEVELLING to "set_levelling_sheet", SettingItem.CROSSFADE to "set_crossfade_sheet", SettingItem.BOOST to "set_boost_sheet", SettingItem.SKIPS to "set_skips_sheet")
        for ((item, words) in sheets) {
            state.value = TvState.Phone(near = true)
            compose.waitForIdle()
            compose.onNode(hasText(sharedWords(item.title)) and hasClickAction()).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords(words)).assertExists()
            state.value = TvState.On("Living Room")
            compose.waitForIdle()
            assertEquals(item.name, if (item == SettingItem.SKIPS) 1 else 0, compose.onAllNodesWithText(sharedWords(words)).fetchSemanticsNodes().size)
        }
    }

    private fun tv(at: MutableStateFlow<TvState>) = object : Tv {
        override val state = at

        override fun leave() = Unit
    }

    @Test
    fun `without a tour to show, What's new comes first in About`() {
        show { AndroidPage(all) }
        assertFalse(SettingItem.TOUR in drawn())
        assertEquals(SettingItem.WHATS_NEW, drawn().first { it.section == SettingsSection.ABOUT })
    }

    @Test
    fun `What's new names this build's release and shows the cards up to it, none of a release still to come`() = whatsNew(casting = true)

    @Test
    fun `What's new names this build's release on a phone that plays on no TV too, and counts no card about one`() = whatsNew(casting = false)

    private fun whatsNew(casting: Boolean) {
        show(uiGraph.features.copy(casting = casting)) { AndroidPage(all) }
        val due = whatsNewDue(0, BuildConfig.VERSION_CODE, casting)
        assertEquals("4.7.1", due.first().name)
        compose.onNodeWithText("See what came in KJB ${due.first().name}").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("whats_new_eyebrow", due.first().name).uppercase()).assertExists()
        compose.onNodeWithContentDescription(sharedWords("whats_new_card_count", 1, due.sumOf { it.cards.size })).assertExists()
        compose.onNodeWithText(if (casting) "Take the stage on your TV" else "Skip till it fits").assertExists()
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
        show(iphone, tour = Tour()) { IphonePage(all) }
        assertEquals(
            listOf(
                SettingItem.REMEMBER, SettingItem.CLIPS, SettingItem.SKIPS,
                SettingItem.TABS, SettingItem.SKIP_FOLDERS, SettingItem.HIDDEN, SettingItem.SPLIT_ARTISTS, SettingItem.FILE_NAMES,
                SettingItem.THEME, SettingItem.PURE_BLACK, SettingItem.BAR,
                SettingItem.HUDDLE_WIFI, SettingItem.HUDDLE_RECEIVED, SettingItem.HUDDLE_ASK,
                SettingItem.TOUR, SettingItem.LICENCES,
            ),
            drawn(),
        )
        assertUnderTheirSections()
        val sections = SettingsSection.entries.filter { compose.onAllNodesWithText(sharedWords(it.title)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf(SettingsSection.PLAYBACK, SettingsSection.LIBRARY, SettingsSection.DISPLAY, SettingsSection.HUDDLE, SettingsSection.ABOUT), sections)
        compose.onNodeWithText("Advanced").assertDoesNotExist()
        compose.onNodeWithText("Version 1.0").assertExists()
        for (item in SettingItem.entries - drawn().toSet() - SettingItem.BAR_HIDE) {
            search(sharedWords(item.title))
            assertFalse(item.name, item in drawn())
        }
        search(sharedWords(SettingItem.BAR_HIDE.title))
        assertTrue(SettingItem.BAR_HIDE in drawn())
        search(sharedWords(SettingItem.HUDDLE_WIFI.title))
        assertTrue(SettingItem.HUDDLE_WIFI in drawn())
        search("Listen first")
        assertEquals(listOf(SettingItem.HUDDLE_RECEIVED), drawn())
        search("crash")
        compose.onNodeWithText("No setting matches").assertExists()
    }

    @Test
    fun `what a phone has to say first stands over Playback, and not over what a search finds`() {
        show(iphone) { IphonePage(all) { Text("Some of your data could not be read") } }
        val said = compose.onNodeWithText("Some of your data could not be read")
        val playback = compose.onNodeWithText(sharedWords(SettingsSection.PLAYBACK.title)).fetchSemanticsNode().boundsInRoot
        assertTrue(said.fetchSemanticsNode().boundsInRoot.bottom <= playback.top)
        search(sharedWords(SettingItem.THEME.title))
        said.assertDoesNotExist()
    }

    @Test
    fun `once the iPhone's player levels the sound, that has its rows, Advanced among them`() {
        show(iphone.copy(playerSound = true)) { IphonePage(all) }
        compose.onNodeWithText("Advanced").performClick()
        val added = listOf(SettingItem.LEVELLING, SettingItem.GAPLESS, SettingItem.BOOST)
        assertEquals(added, drawn().filter { it in added })
        assertFalse(SettingItem.NOTIFICATION_BUTTONS in drawn())
    }

    @Test
    fun `Friends' open Camps is a row only where KJB itself tells of them`() {
        show(uiGraph.features.copy(wakesItself = false)) { AndroidPage(all) }
        assertEquals(listOf(SettingItem.HUDDLE_WIFI, SettingItem.HUDDLE_RECEIVED, SettingItem.HUDDLE_ASK), drawn().filter { it.section == SettingsSection.HUDDLE })
        search(sharedWords(SettingItem.HUDDLE_OPEN_CAMPS.title))
        assertFalse(SettingItem.HUDDLE_OPEN_CAMPS in drawn())
    }

    @Test
    fun `Song requests says the Huddle page alone asks on the iPhone`() {
        show(iphone) { IphonePage(all) }
        compose.onNodeWithText(sharedWords(SettingItem.HUDDLE_ASK.title)).performClick()
        compose.onNodeWithText("You choose Send or Not now on the Huddle page").assertExists()
        compose.onNodeWithText("in a notification", substring = true).assertDoesNotExist()
    }

    @Test
    fun `Song requests says a notification asks too on Android`() {
        show { AndroidPage(all) }
        compose.onNodeWithText(sharedWords(SettingItem.HUDDLE_ASK.title)).performClick()
        compose.onNodeWithText("You choose Send or Not now, in a notification or on the Huddle page").assertExists()
    }

    // Display is the iPhone's third section and Android's fourth: from the top it is off the page, and the ones after it fill the page.
    @Test
    @Config(qualifiers = "w411dp-h400dp")
    fun `a link to a section starts at it, past the ones this phone has none of`() {
        show(iphone) { IphonePage(all, SettingsSection.DISPLAY) }
        compose.onNodeWithText(sharedWords(SettingsSection.DISPLAY.title)).assertIsDisplayed()
        compose.onNodeWithText(sharedWords(SettingsSection.PLAYBACK.title)).assertIsNotDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h400dp")
    fun `a row search found is gone to, past the sections this phone has none of`() {
        show(iphone) { IphonePage(all) }
        search("pure black")
        compose.onNodeWithText(sharedWords(SettingItem.PURE_BLACK.title)).performClick()
        compose.onNodeWithText(sharedWords(SettingItem.PURE_BLACK.title)).assertIsDisplayed()
        // The search is over: the row above it on the page, which it did not find.
        compose.onNodeWithText(sharedWords(SettingItem.THEME.title)).assertIsDisplayed()
        compose.onNodeWithText(sharedWords(SettingsSection.PLAYBACK.title)).assertIsNotDisplayed()
        // Display is too near the page's end to tell: Library, the iPhone's second section and Android's third, is not.
        search("library tabs")
        compose.onNodeWithText(sharedWords(SettingItem.TABS.title)).performClick()
        compose.onNodeWithText(sharedWords(SettingItem.TABS.title)).assertIsDisplayed()
        compose.onNodeWithText(sharedWords(SettingsSection.LIBRARY.title)).assertIsDisplayed()
    }

    @Test
    fun `the bottom bar's page lists the tabs this phone's KJB has, and no other`() {
        // The phone has downloads, so only what its KJB does keeps their tab out. Changed on purpose (U3h): it has Books.
        show(iphone) {
            CompositionLocalProvider(LocalDockBar provides DockBar(offered = DockOffers(downloads = true, books = true))) { BottomBarScreen(Settings(), onChange = {}) {} }
        }
        val listed = DockTab.entries.filter { compose.onAllNodes(hasText(sharedWords(it.label)) and isToggleable()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(setOf(DockTab.LIBRARY, DockTab.PLAYLISTS, DockTab.SEARCH, DockTab.TOOLS, DockTab.QUEUES, DockTab.BOOKS, DockTab.FAVOURITES, DockTab.HUDDLE), listed.toSet())
    }

    @Test
    fun `the bottom bar's page lists Tools on Android, whose KJB has it`() {
        show { BottomBarScreen(Settings(), onChange = {}) {} }
        compose.onNode(hasText(sharedWords(DockTab.TOOLS.label)) and isToggleable()).assertExists()
    }

    @Test
    fun `Library tabs counts, lists and guards only the tabs a phone's KJB has, and moves a tab past one it has none of`() {
        val tabs = listOf(LibraryTab.SONGS, LibraryTab.BOOKS, LibraryTab.ALBUMS, LibraryTab.GENRES).map { LibraryTabSetting(it, shown = it != LibraryTab.GENRES) }
        var settings by mutableStateOf(all.copy(library = LibrarySettings(tabs = tabs)))
        var page by mutableStateOf(false)
        show(iphone.copy(books = false)) { if (page) LibraryTabsScreen(settings, { settings = it(settings) }) {} else IphonePage(settings) }
        compose.onNodeWithText("2 shown").assertExists()
        page = true
        fun move(words: String) = compose.onNodeWithContentDescription(sharedWords(words, sharedWords(LibraryTab.SONGS.words))).performClick().also { compose.waitForIdle() }
        fun tab(tab: LibraryTab) = compose.onNode(hasText(sharedWords(tab.words)) and isToggleable())
        tab(LibraryTab.BOOKS).assertDoesNotExist()
        move("set_tab_down")
        assertEquals(listOf(LibraryTab.ALBUMS, LibraryTab.BOOKS, LibraryTab.SONGS, LibraryTab.GENRES), settings.library.tabs.map { it.tab })
        move("set_tab_up")
        assertEquals(listOf(LibraryTab.SONGS, LibraryTab.BOOKS, LibraryTab.ALBUMS, LibraryTab.GENRES), settings.library.tabs.map { it.tab })
        tab(LibraryTab.SONGS).assertIsEnabled().performClick()
        tab(LibraryTab.ALBUMS).assertIsNotEnabled()
        assertTrue(settings.library.tabs.single { it.tab == LibraryTab.BOOKS }.shown)
    }

    @Test
    fun `Library tabs lists Books on Android, whose KJB has them`() {
        show { LibraryTabsScreen(Settings(), onChange = {}) {} }
        assertEquals(LibraryTab.entries, LibraryTab.entries.filter { compose.onAllNodes(hasText(sharedWords(it.words)) and isToggleable()).fetchSemanticsNodes().isNotEmpty() })
    }

    private val rows = SettingItem.entries.filter { it.page == null }

    /** The iPhone's features, read from UiGraph.ios.kt, which no test here compiles: a feature it gets brings its rows here. */
    private val iphone: UiFeatures by lazy {
        val source = File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/UiGraph.ios.kt").readText().substringAfter("UiFeatures = UiFeatures(").substringBefore("\n    )")
        fun flags(text: String) = Regex("""(\w+) ?= ?(true|false)""").findAll(text).associate { it.groupValues[1] to it.groupValues[2].toBoolean() }
        val given = UiFeatures::class.java.declaredFields.filter { it.type == Boolean::class.javaPrimitiveType }.map { flags(source).getValue(it.name) }
        val features = UiFeatures::class.java.declaredConstructors.single { it.parameterCount == given.size }.newInstance(*given.toTypedArray()) as UiFeatures
        features.also { assertEquals(flags(source), flags(it.toString())) }
    }

    /** The rows on the page or found, top to bottom, each by its title, with its place down the page. */
    private fun places(): List<Pair<SettingItem, Float>> = SettingItem.entries.flatMap { item ->
        val title = sharedWords(item.title)
        compose.onAllNodes(hasText(title)).fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == title }
            .map { item to it.positionInRoot.y }
    }.sortedBy { it.second }

    private fun drawn(): List<SettingItem> = places().map { it.first }

    /** The title above each row is its section's; the rows of no section are Advanced's. */
    private fun assertUnderTheirSections() {
        val titles: List<Pair<SettingsSection?, Float>> = SettingsSection.entries.flatMap { section ->
            compose.onAllNodes(hasText(sharedWords(section.title)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes().map { section to it.positionInRoot.y }
        } + compose.onAllNodesWithText("Advanced").fetchSemanticsNodes().map { null to it.positionInRoot.y }
        for ((item, y) in places()) assertEquals(item.name, item.section, titles.last { it.second < y }.first)
    }

    private fun search(words: String) = compose.onNode(hasSetTextAction()).performTextReplacement(words)

    /** The page on a phone whose KJB [has] these features. [stored] is what the page is given: Suggestions reads the store itself. */
    private fun show(has: UiFeatures = uiGraph.features, stored: Settings = all, tour: Tour? = null, on: Tv? = null, page: @Composable () -> Unit) {
        val graph = object : UiGraph by uiGraph {
            override val features = has
            override val tv = MutableStateFlow(on)
            override val settings = object : SettingsStore {
                override val settings = flowOf(stored)
                override suspend fun update(change: (Settings) -> Settings): Boolean = true
            }
        }
        compose.setContent {
            CompositionLocalProvider(
                LocalUiGraph provides graph,
                LocalTour provides tour,
                LocalNavigator provides remember { Navigator(NavState.start(DockTab.TOOLS)) },
                LocalToasts provides remember { ToastState() },
                LocalLedger provides remember { mutableStateOf(LedgerState()) },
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

    /** The shared page as the iPhone asks for it: no section of its own, and no What's new yet. IosSettingsScreen itself is SettingsIosTest's. */
    @Composable
    private fun IphonePage(settings: Settings, section: SettingsSection? = null, above: @Composable () -> Unit = {}) = SettingsScreen(
        settings = settings,
        onChange = {},
        versionName = "1.0",
        missing = setOfNotNull(SettingItem.WHATS_NEW, SettingItem.TOUR.takeIf { LocalTour.current == null }),
        onOpen = {},
        section = section,
        above = above,
        phoneSection = { at, _ -> error("$at is not the iPhone's") },
        phoneRow = { item, first -> if (item == SettingItem.TOUR) TourRow(first) {} else error("$item is not the iPhone's") },
        onBack = {},
    )
}

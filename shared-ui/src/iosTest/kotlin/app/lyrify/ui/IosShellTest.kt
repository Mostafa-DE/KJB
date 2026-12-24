package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockTab
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The iPhone's features, and its shell after onboarding: the bottom bar, each tab opening (u-plan.md U2b). */
@OptIn(ExperimentalTestApi::class)
class IosShellTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-shell-${Random.nextLong().toULong()}"

    /** Each test's settings in a folder of its own, not the simulator's KJB folder. */
    @BeforeTest
    fun settingsOfItsOwn() = runBlocking {
        IosSettings.close()
        IosSettings.store { folder }
        Unit
    }

    @AfterTest
    fun close() = runBlocking {
        IosSettings.close()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    @Test
    fun theIPhonesGraphLeavesTheWordOfACopyToTheScreenAndHasNoShareSheetUntilU2h() {
        // The simulator's test binary has no pasteboard server (PBErrorDomain 7), so what was copied is not read back here.
        assertFalse(IosUiGraph.copyText("Huddle", "https://kjb-huddle.up.railway.app/i/abc"))
        assertFalse(IosUiGraph.shareSheet.shareText("Join me"))
    }

    @Test
    fun theIphoneHasNoneOfTheDroppedOrLaterFeatures() {
        // design.md section 7: AI 35, Downloads 45, Tones 41, Companion 36, Start when connected 19, Widgets 20, Lock screen
        // lyrics 17, Crossfade 14, Edit tags 39, Covers and tags 38, Updates 47, the trash 40; u-plan.md 8.1: Insights.
        assertFalse("=true" in IosUiGraph.features.toString(), IosUiGraph.features.toString())
    }

    @Test
    fun afterOnboardingTheBarShowsTheDefaultTabsAndEachOpens() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitForIdle()
        onNode(hasContentDescription("Library") and isSelectable()).assertIsSelected()
        for (tab in listOf("Playlists", "Search", "Tools", "Library")) {
            onNode(hasContentDescription(tab) and isSelectable()).performClick()
            waitForIdle()
            onNode(hasContentDescription(tab) and isSelectable()).assertIsSelected()
        }
        onNodeWithContentDescription("Downloads").assertDoesNotExist()
    }

    @Test
    fun theBarLeavesOffEveryTabSwitchedOnThatTheGraphHasNoFeatureFor() = runComposeUiTest {
        // Settings > Bottom bar on Android can switch on Downloads and Insights; a settings.json restored here keeps them.
        val dock = DockTab.entries.map { DockItemSetting(it, shown = it in setOf(DockTab.LIBRARY, DockTab.QUEUES, DockTab.DOWNLOADS, DockTab.INSIGHTS)) }
        var graph by mutableStateOf<UiGraph>(IosUiGraph)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp(dock)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitForIdle()
        onNode(hasContentDescription("Queues") and isSelectable()).assertExists()
        onNodeWithContentDescription("Downloads").assertDoesNotExist()
        onNodeWithContentDescription("Insights").assertDoesNotExist()
        runOnUiThread {
            graph = object : UiGraph by IosUiGraph {
                override val features = IosUiGraph.features.copy(downloads = true)
            }
        }
        waitForIdle()
        onNode(hasContentDescription("Downloads") and isSelectable()).assertExists()
        onNodeWithContentDescription("Insights").assertDoesNotExist()
    }

    @Test
    fun aSettingsChangeFromAScreenIsStoredAndTheScreenShowsItWithoutAWord() = runComposeUiTest {
        val toasts = ToastState()
        var change: (((Settings) -> Settings) -> Unit)? = null
        var shown: Settings? = null
        setContent {
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides IosUiGraph) {
                change = rememberSettingsChange()
                shown = rememberSettings()
            }
        }
        waitForIdle()
        runOnUiThread { checkNotNull(change).invoke { it.copy(nav = it.nav.copy(setupDone = true)) } }
        runCatching { waitUntil(timeoutMillis = 5_000) { shown?.nav?.setupDone == true || toasts.current != null } }
        assertNull(toasts.current?.toast)
        assertEquals(true, shown?.nav?.setupDone)
        assertEquals(shown, SettingsJson.decode(FileSystem.SYSTEM.read(folder / "datastore" / "settings.json") { readUtf8() }))
    }

    @Test
    fun theIphoneHasNoHuddleYetSoAFriendsSongAsksNoOneAndSaysSo() = runComposeUiTest {
        // u-plan.md D4: no Huddle or Camp on the iPhone's screens until U2h, so reading one fails and names the fix; its
        // song files go nowhere and its matcher is not made. The wait ends in an assertion.
        assertEquals(
            "No Huddle on the iPhone's screens yet: IosUiGraph gets I2c's Huddle at U2h (u-plan.md D4).",
            runCatching { IosUiGraph.huddle }.exceptionOrNull()?.message,
        )
        assertEquals(
            "No Camp on the iPhone's screens yet: IosUiGraph gets I2c's Camp at U2h (u-plan.md D4).",
            runCatching { IosUiGraph.camp }.exceptionOrNull()?.message,
        )
        val toasts = ToastState()
        val wren = Friend("f1", "Wren", "out-f1", "in-f1", "ok", "ik", "join-f1", addedAt = 1, level = 2)
        var matcher: CardMatcher? = null
        var read = false
        setContent {
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides IosUiGraph) {
                LyrifyTheme {
                    matcher = rememberCardMatcher()
                    read = true
                    FriendSongButton(wren, CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000), PeekOffer.Missing, CopyState.Offer, onPlay = {})
                }
            }
        }
        onNodeWithText("Get Wren's copy").performClick()
        runCatching { waitUntil(timeoutMillis = 5_000) { toasts.current != null } }
        assertEquals("Couldn't reach Huddle. Check your connection and try again.", toasts.current?.toast?.text)
        assertTrue(read)
        assertNull(matcher)
    }
}

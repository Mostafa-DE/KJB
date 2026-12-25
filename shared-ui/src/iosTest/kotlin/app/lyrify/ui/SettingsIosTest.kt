package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.StartedOver
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.search.RecentSearchesFile
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import okio.FileSystem
import kotlin.test.AfterTest
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test

/** Settings as the iPhone draws it: what it says of a file KJB could not read (u-plan.md A18). */
@OptIn(ExperimentalTestApi::class)
class SettingsIosTest {
    private val own = OwnSettings()

    /** KJB's own folder, as its stores leave their notes there. */
    private val folder = IosHuddleGraph.launchFolder()
    private val playlists = StartedOver(FileSystem.SYSTEM, folder, "playlists")
    private val searches = StartedOver(FileSystem.SYSTEM, folder, RecentSearchesFile.NOTE)

    @BeforeTest
    fun open() {
        FileSystem.SYSTEM.createDirectories(folder)
        own.start()
    }

    @AfterTest
    fun close() {
        playlists.clear()
        searches.clear()
        own.close()
    }

    @Test
    fun aFileKjbCouldNotReadIsToldOfOverPlaybackUntilStartFresh() = runComposeUiTest {
        playlists.mark()
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph, LocalNavigator provides Navigator(NavState.start(DockTab.TOOLS))) {
                LyrifyTheme { IosSettingsScreen(Settings(), null) }
            }
        }
        waitFor(hasText("Some of your data could not be read"))
        onNodeWithText("KJB kept a copy and started over.", substring = true).assertExists()
        onNode(hasText("Start fresh") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("Some of your data could not be read")).fetchSemanticsNodes().isEmpty() }
        assertFalse(playlists.pending, "the note is gone")
    }

    @Test
    fun nothingIsSaidOfRecentSearchesWhichKeepNoCopy() = runComposeUiTest {
        searches.mark()
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph, LocalNavigator provides Navigator(NavState.start(DockTab.TOOLS))) {
                LyrifyTheme { IosSettingsScreen(Settings(), null) }
            }
        }
        waitFor(hasText("Playback"))
        runCatching { waitUntil(timeoutMillis = 1_000) { onAllNodes(hasText("Some of your data could not be read")).fetchSemanticsNodes().isNotEmpty() } }
        onNodeWithText("Some of your data could not be read").assertDoesNotExist()
        assertTrue(searches.pending, "its note is left")
    }
}

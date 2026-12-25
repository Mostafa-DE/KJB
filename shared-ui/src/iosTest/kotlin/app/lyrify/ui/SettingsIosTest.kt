package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.IosStartedOver
import app.lyrify.data.StartedOver
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.search.RecentSearchesFile
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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

    /** KJB's own folder, where all its stores but Huddle's leave their notes. */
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
    fun aFileKjbCouldNotReadIsToldOfOverPlaybackUntilStartFresh() {
        playlists.mark()
        toldOfUntilStartFresh()
        assertFalse(playlists.pending)
    }

    @Test
    fun nothingIsSaidOfRecentSearchesWhichKeepNoCopy() = runTest {
        searches.mark()
        assertFalse(IosStartedOver.told())
        playlists.mark()
        assertTrue(IosStartedOver.told(), "beside another's")
    }

    @Test
    fun aHuddleKjbCouldNotReadIsToldOfAndStartFreshClearsItsNote() {
        val file = folder / "huddle" / "huddle.json"
        FileSystem.SYSTEM.createDirectories(folder / "huddle")
        FileSystem.SYSTEM.write(file) { writeUtf8("not a huddle") }
        runBlocking { IosHuddleGraph.close() }
        try {
            // Read by its real store, which starts over and leaves the note where it does.
            val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
            val made = IosHuddleGraph.graph({ folder }, plist::get, { Offline }, documents = { own.songs }) { false }
            assertFalse(runBlocking { made.huddle.state.first() }.standIn)
            toldOfUntilStartFresh()
            assertEquals(emptyList(), StartedOver.all(FileSystem.SYSTEM, folder / "huddle").map { it.store })
        } finally {
            runBlocking { IosHuddleGraph.close() }
            FileSystem.SYSTEM.deleteRecursively(folder / "huddle")
        }
    }

    @Test
    fun startFreshLeavesTheNoteOfAStoreThatStillCannotBeRead() = runTest {
        // A folder in the file's place.
        FileSystem.SYSTEM.createDirectories(own.folder / "datastore" / "playlists.json")
        playlists.mark()
        assertTrue(IosStartedOver.startFresh(), "still told of")
        assertTrue(playlists.pending)
    }

    /** Settings opened, its notice over Playback, and none after Start fresh. */
    private fun toldOfUntilStartFresh() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph, LocalNavigator provides Navigator(NavState.start(DockTab.TOOLS))) {
                LyrifyTheme { IosSettingsScreen(Settings(), null) }
            }
        }
        waitFor(hasText("Some of your data could not be read"))
        onNodeWithText("KJB kept a copy and started over.", substring = true).assertExists()
        onNode(hasText("Start fresh") and hasClickAction()).performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("Some of your data could not be read")).fetchSemanticsNodes().isEmpty() }
    }
}

package app.lyrify.ui

import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.LedgerState
import app.lyrify.library.Playlist
import app.lyrify.library.SongRef
import app.lyrify.player.NoPlayback
import app.lyrify.settings.DockTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Library's shared screens on the iPhone (U4b). */
@OptIn(ExperimentalTestApi::class)
class LibraryIosTest {
    private val own = OwnSettings()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() = own.close()

    @Test
    fun splitArtistsShowsItsSeparatorsAndRemovesOne() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(
                LocalToasts provides rememberToastState(null),
                LocalUiGraph provides IosUiGraph,
                LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                LocalLedger provides remember { mutableStateOf(LedgerState()) },
            ) {
                LyrifyTheme { SplitArtistsPage() }
            }
        }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Remove feat.").fetchSemanticsNodes().size == 1 }
        onNodeWithText("On each artist's page").assertExists()
        onNodeWithContentDescription("Remove feat.").performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Remove feat.").fetchSemanticsNodes().isEmpty() }
        onNodeWithContentDescription("Remove ft.").assertExists()
        // The names never split, last on the page, with the merge icon.
        onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        waitForIdle()
        onNodeWithContentDescription("Remove AC/DC").assertExists()
    }

    @Test
    fun aSongOfTwoArtistsAsksWhichPageToOpen() = runComposeUiTest {
        val opened = mutableListOf<String>()
        setContent {
            LyrifyTheme { ArtistLink(listOf("Wren", "Kit"), { opened += it }) { go -> Text("Wren feat. Kit", Modifier.clickable { go?.invoke() }) } }
        }
        onNodeWithText("Wren feat. Kit").performClick()
        waitForIdle()
        onNodeWithText("Kit").performClick()
        waitForIdle()
        assertEquals(listOf("Kit"), opened)
    }

    @Test
    fun aSongActionSaysWhatItDidAndItsUndoTakesItBack() = runComposeUiTest {
        val actions = SongActions(NoPlayback, IosUiGraph.playlists)
        val songs = List(3) { SongRef("Music/Night Ferry/Song $it.mp3") }
        lateinit var toasts: ToastState
        lateinit var scope: CoroutineScope
        setContent {
            toasts = rememberToastState(null)
            scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides IosUiGraph) { LyrifyTheme { ToastSlot() } }
        }
        // No playlist is kept here yet, and an add says so.
        runOnIdle { scope.launch { toasts.say(actions.addToPlaylist(Playlist("p1", "Kit's list", emptyList(), createdAt = 1), songs)) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Couldn't save. Try again.").fetchSemanticsNodes().size == 1 }
        runOnIdle { scope.launch { toasts.say(actions.hide(songs, IosUiGraph.settings)) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("3 songs hidden").fetchSemanticsNodes().size == 1 }
        assertEquals(songs, stored().hiddenSongs)
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { stored().hiddenSongs.isEmpty() }
    }

    @Test
    fun foldersToSkipListsASkippedFolderAndItsSwitchTakesItOut() {
        own.start("""{"library":{"foldersToSkip":["Music/Night Ferry"]}}""")
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(
                    LocalToasts provides rememberToastState(null),
                    LocalUiGraph provides IosUiGraph,
                    LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                    LocalLedger provides remember { mutableStateOf(LedgerState()) },
                ) {
                    LyrifyTheme { FoldersToSkipPage() }
                }
            }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Music/Night Ferry").fetchSemanticsNodes().size == 1 }
            onNodeWithText("0 songs").assertExists()
            onNodeWithText("Music/Night Ferry").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Music/Night Ferry").fetchSemanticsNodes().isEmpty() }
            assertEquals(emptyList(), stored().foldersToSkip)
        }
    }

    private fun stored() = runBlocking { IosUiGraph.settings.settings.first().library }
}

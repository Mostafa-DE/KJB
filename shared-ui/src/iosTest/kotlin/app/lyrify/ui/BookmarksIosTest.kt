package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SongsTabSource
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Bookmarks on the iPhone (U3d-1a): Tools > Bookmarks, the player's sheet and a song sheet's list. */
@OptIn(ExperimentalTestApi::class)
class BookmarksIosTest {
    private val own = OwnSettings()
    private val song = Song(SongRef("Music/Paper Lantern.flac"), "Paper Lantern", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/flac")
    private val extras = PlayerExtras(
        object : SongStateStorage {
            override suspend fun load() = SongState()
            override suspend fun save(state: SongState) = true
        },
        CoroutineScope(Dispatchers.Unconfined),
    )
    private val player = FakePlayer()
    private val graph = object : UiGraph by IosUiGraph {
        override val extras get() = this@BookmarksIosTest.extras
        override val player get() = this@BookmarksIosTest.player
        override val library: StateFlow<LibraryState> = MutableStateFlow(LibraryState.Ready(Library.of(listOf(song), Settings())))
    }
    private val nav = Navigator(NavState.start(DockTab.LIBRARY))

    @BeforeTest
    fun open() {
        coverPort = IosCovers
        own.start()
    }

    @AfterTest
    fun close() = own.close()

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(
            LocalToasts provides rememberToastState(null),
            LocalUiGraph provides graph,
            LocalNavigator provides nav,
            LocalLedger provides remember { mutableStateOf(LedgerState()) },
        ) {
            LyrifyTheme {
                Box(Modifier.fillMaxSize()) {
                    content()
                    ToastSlot(Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }

    private fun mark(note: String) = extras.change { it.withBookmark(song.ref, 62_000, note)!!.first }

    private fun ComposeUiTest.waitFor(text: String) = waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeUiTest.waitForMark(note: String) = waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Play from 1:02, $note").fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun aBookmarkOnThePagePlaysFromItsSpotTakesANewNoteAndComesBackWithUndo() = runComposeUiTest {
        mark("Tide in")
        show { BookmarksPage {} }
        waitFor("Paper Lantern")
        onNodeWithContentDescription("Play from 1:02, Tide in").performClick()
        waitForIdle()
        assertEquals(listOf("jumpTo ${song.path} 62000"), player.taps)
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
        onNodeWithContentDescription("Change the note at 1:02").performClick()
        waitForIdle()
        onNodeWithText("Bookmark at 1:02").assertExists()
        onNode(hasSetTextAction()).performTextReplacement("Tide out")
        onNodeWithText("Save").performClick()
        // Saved once the dialog has closed.
        waitForMark("Tide out")
        assertEquals(listOf("Tide out"), extras.state.value.bookmarksOf(song.path).map { it.note })
        onNodeWithText("Bookmark at 1:02").assertDoesNotExist()
        onNodeWithContentDescription("Remove the bookmark at 1:02").performClick()
        waitFor("Bookmark removed")
        assertEquals(emptyList(), extras.state.value.bookmarksOf(song.path))
        onNodeWithText("No bookmarks yet").assertExists()
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { extras.state.value.bookmarksOf(song.path).map { it.positionMs to it.note } == listOf(62_000L to "Tide out") }
        waitForMark("Tide out")
    }

    @Test
    fun thePlayersSheetClosesAsItPlaysSaysSoWithNoneLeftAndBringsTheLastBackWithUndo() = runComposeUiTest {
        mark("")
        val item = QueueItem(1, song.ref)
        val queue = Queue("q1", SongsTabSource, listOf(item))
        val ui = PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, song, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
        var closed = 0
        var open by mutableStateOf(false)
        show { if (open) BookmarksSheet(ui) { closed++ } }
        // Over a ToastSlot already there, as in the app: composed together, that slot is the newer one and takes the toast.
        runOnIdle { open = true }
        waitForMark("No note")
        onNodeWithContentDescription("Play from 1:02, No note").performClick()
        waitForIdle()
        assertEquals(1 to listOf("jumpTo ${song.path} 62000"), closed to player.taps)
        onNodeWithContentDescription("Remove the bookmark at 1:02").performClick()
        waitFor("No bookmarks yet")
        // In the sheet, the slot on top.
        waitFor("Undo")
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { extras.state.value.bookmarksOf(song.path).map { it.positionMs } == listOf(62_000L) }
        waitForMark("No note")
    }

    @Test
    fun aSongSheetListsItsSongsBookmarksOnlyAndClosesAsItPlays() = runComposeUiTest {
        mark("Tide in")
        var closed = 0
        show {
            Column {
                SongBookmarks(song.ref) { closed++ }
                SongBookmarks(SongRef("Music/Harbour Glass.flac")) { closed++ }
            }
        }
        onNodeWithText("Bookmarks").assertExists()
        onNodeWithContentDescription("Play from 1:02, Tide in").performClick()
        waitForIdle()
        assertEquals(1 to listOf("jumpTo ${song.path} 62000"), closed to player.taps)
    }
}

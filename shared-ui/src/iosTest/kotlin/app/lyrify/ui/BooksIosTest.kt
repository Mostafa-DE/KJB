package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.books.Book
import app.lyrify.books.BookMarks
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.Chapter
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerExtras
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** Books on the iPhone (U3d-3b): the Books tab's cards, a book's sheet and a folder menu's book row. */
@OptIn(ExperimentalTestApi::class)
class BooksIosTest {
    private val part = Song(SongRef("Audiobooks/Lantern Keeper.m4b"), "Lantern Keeper", "Wren", null, null, 900_000, null, null, null, null, "Audiobooks/", null, null, 4_000_000, "audio/mp4")
    private val song = part.copy(ref = SongRef("Night Ferry/Paper Lantern.flac"), title = "Paper Lantern", folder = "Night Ferry/", mimeType = "audio/flac")
    private val library = Library.of(listOf(part, song), Settings())
    private val book = library.books.single()
    private val store = BookStore(
        object : BookStorage {
            override suspend fun load() = BookState()
            override suspend fun save(state: BookState) = true
        },
        CoroutineScope(Dispatchers.Unconfined),
    )
    private val extras = PlayerExtras(
        object : SongStateStorage {
            override suspend fun load() = SongState()
            override suspend fun save(state: SongState) = true
        },
        CoroutineScope(Dispatchers.Unconfined),
    )
    private val player = FakePlayer()
    private val asked = mutableListOf<Book>()
    private val graph = object : UiGraph by IosUiGraph {
        override val books get() = store
        override val extras get() = this@BooksIosTest.extras
        override val player get() = this@BooksIosTest.player
        override fun readChapters(book: Book) {
            asked += book
        }
    }
    private val nav = Navigator(NavState.start(DockTab.LIBRARY))

    @BeforeTest
    fun covers() {
        coverPort = IosCovers
    }

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides nav) {
            LyrifyTheme {
                Box(Modifier.fillMaxSize()) {
                    content()
                    ToastSlot(Modifier.align(Alignment.BottomCenter))
                }
            }
        }
    }

    private fun ComposeUiTest.showTab() = show { BooksTab(library, PaddingValues(), reselect = 0, inLibrary = false, head = null) }

    private fun ComposeUiTest.waitForText(text: String) = waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** The book's Continue row and its card, or its card alone, once [count] of them say [status]. */
    private fun ComposeUiTest.cards(status: String, count: Int) = onAllNodes(hasContentDescription(status, substring = true)).also { cards ->
        waitUntil(timeoutMillis = 10_000) { cards.fetchSemanticsNodes().size == count }
    }

    @Test
    fun aBookPlaysFromItsPlaceAndItsSheetPlaysABookmarkMarksItFinishedAndStartsItOver() = runComposeUiTest {
        showTab()
        cards("Lantern Keeper, Wren, Not started", 1)
        assertEquals(listOf(book), asked)
        runOnIdle { store.change { it.withChapters(book, "stamp", listOf(Chapter(0, 300_000, null), Chapter(300_000, 600_000, null), Chapter(600_000, 900_000, null))).withPlace(book, BookPlace(0, 400_000), now = 1) } }
        // The Continue row, then its card.
        for (at in 0..1) {
            cards("Chapter 2 of 3", 2)[at].performClick()
            waitUntil("the book plays from its place", 10_000) { player.taps == listOf("playFrom ${part.path} 400000") }
            assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
            runOnIdle {
                nav.close(FullScreen.Player)
                player.taps.clear()
            }
        }
        runOnIdle { extras.change { it.withBookmark(part.ref, 620_000, "Tide in")!!.first } }
        cards("Chapter 2 of 3", 2).onLast().performTouchInput { longClick() }
        waitUntil("the sheet shows the book's bookmark", 10_000) { onAllNodesWithContentDescription("Play from 10:20, Tide in").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("Play from 10:20, Tide in").performClick()
        waitUntil("the sheet closes on the bookmark's tap", 10_000) { onAllNodesWithText("Mark finished").fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("jumpTo ${part.path} 620000") to listOf<FullScreen>(FullScreen.Player), player.taps to nav.state.views)
        cards("Chapter 2 of 3", 2).onLast().performTouchInput { longClick() }
        waitForText("Mark finished")
        onNodeWithText("Mark finished").performClick()
        cards("Lantern Keeper, Wren, Finished", 1).onFirst().performTouchInput { longClick() }
        waitForText("Start over")
        onNodeWithText("Mark finished").assertDoesNotExist()
        onNodeWithText("Start over").performClick()
        cards("Chapter 1 of 3", 2)
    }

    @Test
    fun notABookKeepsItsToastAndUndoOnceTheSheetIsGone() = runComposeUiTest {
        showTab()
        cards("Not started", 1).onFirst().performTouchInput { longClick() }
        waitForText("Not a book")
        onNodeWithText("Start over").assertDoesNotExist()
        onNodeWithText("Not a book").performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Not a book").fetchSemanticsNodes().isEmpty() }
        waitForText("Back to music")
        assertEquals(BookMarks(notSongs = setOf(part.path)), store.state.value.marks)
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { store.state.value.marks == BookMarks() }
    }

    @Test
    fun aFoldersRowMarksItAsABookUntilItsUndo() = runComposeUiTest {
        var closed = 0
        show { BookFolderRow(library.folder("Night Ferry")!!, library) { closed++ } }
        onNodeWithText("Mark as book").performClick()
        waitForText("Marked as book")
        assertEquals(1 to BookMarks(folders = setOf("Night Ferry")), closed to store.state.value.marks)
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { store.state.value.marks == BookMarks() }
    }
}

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
import app.lyrify.books.IosBooks
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerExtras
import app.lyrify.player.QueueSource
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import okio.FileSystem

/** Books on the iPhone: the Books tab's cards, a book's sheet and a folder menu's book row (U3d-3b), and the graph reading a file's chapters into `books.json` (U3d-4). */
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
            waitUntil("the book plays from its place", 10_000) { player.taps == listOf("playFrom ${part.path} 400000 ${QueueSource(SourceKind.BOOK, book.id, "Lantern Keeper")}") }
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

    /** The process's books let go; false when they were not in time. DataStore frees books.json as the job ends, in a handler set before this one. */
    private fun booksClosed(): Boolean {
        val work = IosBooks.close() ?: return true
        val freed = Job()
        work.invokeOnCompletion { freed.complete() }
        return mainUntil { freed.isCompleted }
    }

    /** [part]'s book with its file at [path] in KJB's own songs, as the iPhone's library stores it. */
    private fun stored(path: String): Book = Library.of(listOf(part.copy(ref = SongRef("kjb-docs:/$path"))), Settings()).books.single()

    /** [test] over a folder of its own for the process's books and songs, with a file at [part]'s path that has one chapter. */
    private fun withBookFile(test: (OwnSettings) -> Unit) {
        val own = OwnSettings()
        val songs = own.folder / "Documents"
        try {
            own.start()
            assertTrue(booksClosed(), "the books before not closed")
            runBlocking { IosLibraryGraph.close() }
            IosBooks.store { own.folder }
            IosLibraryGraph.graph { songs }
            FileSystem.SYSTEM.createDirectories(songs / "Audiobooks")
            // An ID3v2.3 tag of 28 bytes, which any file may start with: one CHAP frame, "c" from 0 to 4 s, with no byte offsets.
            FileSystem.SYSTEM.write(songs / part.path) {
                writeUtf8("ID3").writeByte(3).writeShort(0).writeInt(28)
                writeUtf8("CHAP").writeInt(18).writeShort(0).writeUtf8("c").writeByte(0).writeInt(0).writeInt(4_000).writeInt(-1).writeInt(-1)
            }
            test(own)
            assertTrue(booksClosed(), "books not closed")
        } finally {
            // The books first: a read still under way would make the library again.
            booksClosed()
            runBlocking { IosLibraryGraph.close() }
            own.close()
        }
    }

    @Test
    fun theIphonesGraphReadsABooksChaptersFromTheFileItsStoredPathNames() = withBookFile {
        val kept = stored(part.path)
        IosUiGraph.readChapters(kept)
        fun chapters() = IosBooks.store().state.value.entryOf(kept)?.chapters
        assertTrue(mainUntil { chapters() != null }, "no chapters read")
        assertEquals(listOf(Chapter(0, 4_000, null)), chapters())
        assertEquals(IosBooks.store(), IosUiGraph.books, "the graph's books")
        assertEquals(listOf(Chapter(0, 4_000, null)), runBlocking { IosUiGraph.chapterReader.read(kept.parts.single().path, 4_000)?.chapters }, "for the song sheet")
    }

    @Test
    fun onlyTheBookWhoseFileIsThereHasChaptersOnceBooksJsonIsReadAgain() = withBookFile { own ->
        val kept = stored(part.path)
        IosUiGraph.readChapters(stored("Audiobooks/Gone.m4b"))
        IosUiGraph.readChapters(kept)
        assertTrue(mainUntil { FileSystem.SYSTEM.exists(own.folder / "datastore" / "books.json") }, "books.json not written")
        // Half a second more for the gone book's read, which nothing says the end of.
        val late = TimeSource.Monotonic.markNow() + 500.milliseconds
        mainUntil { late.hasPassedNow() }
        assertTrue(booksClosed(), "books not closed")
        val again = IosBooks.store { own.folder }
        assertTrue(mainUntil { again.ready.value }, "books.json not read")
        assertEquals(mapOf(kept.id to listOf(Chapter(0, 4_000, null))), again.state.value.books.mapValues { it.value.chapters }, "books.json read again")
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

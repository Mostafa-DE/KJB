package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.lyrify.R
import app.lyrify.books.Book
import app.lyrify.books.BookDriver
import app.lyrify.books.BookEntry
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.BooksGraph
import app.lyrify.books.BooksJson
import app.lyrify.books.PlaceWrite
import app.lyrify.books.PlayingBook
import app.lyrify.books.bookSource
import app.lyrify.books.folderBookId
import app.lyrify.data.LedgerState
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.FakeExtrasPort
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueBook
import app.lyrify.player.Repeat
import app.lyrify.player.Speed
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.stats.ListeningPeriod
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.ammanCalendar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * r16 and r16c (X8, X9, X11, W1): the Books screens' own writes and reads (X1), through the app's library and `books.json` store, with Lantern Road's
 * CD1 here, CD2 in Folders to skip, CD3 and CD4 away. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class BookActionsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var putBack: () -> Unit = {}

    private val discs = (1..4).map { cd -> (1..2).map { song("Audiobooks/Lantern Road/CD$cd/0$it.mp3", album = "Lantern Road", track = it, disc = cd, id = 10L * cd + it, durationMs = 600_000) } }

    @After
    fun putBackTheStores() {
        putBack()
        scope.cancel()
    }

    private fun disc(files: List<Song>, played: Long, finished: Boolean = false): Pair<String, BookEntry> = folderBookId(files[0].path.substringBeforeLast('/'), "Lantern Road").let { id ->
        id to BookEntry(id, "Lantern Road", "Kit Calloway", files.map { it.path }, BookPlace(1, 30_000), files[1].path, null, played, finished, partIds = files.map { it.ref.mediaStoreId }, partSizes = files.map { it.sizeBytes })
    }

    /** The merged entry of a write made while CD3 was here, at CD1's second file, beside CD2's and CD4's own disc entries. */
    private fun stored(): BookState {
        val then = Library.of(discs[0] + discs[2], Settings())
        return BookState(mapOf(disc(discs[0], 10))).withPlace(then.books.single(), BookPlace(1, 60_000), 30, then, PlaceWrite.HEARD)
            .let { it.copy(books = it.books + disc(discs[1], 20) + disc(discs[3], 25)) }
    }

    /** The app's library read from [songs] with CD2 skipped (unless [settings] say otherwise), and `books.json` holding [state]: the library's one book. */
    private fun books(
        state: BookState,
        songs: List<Song> = discs[0] + discs[1],
        settings: Flow<Settings> = flowOf(Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2")))),
    ): Pair<Library, BookStore> {
        val library = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(SongsRead.Songs(songs)), settings, scope))
        // The store is made once per process: made again over this state, as PlayerExtrasRowTest remakes the connection.
        val made = BooksGraph::class.java.getDeclaredField("store").apply { isAccessible = true }
        val store = BookStore(object : BookStorage {
            override suspend fun load(): BookState = state
            override suspend fun save(state: BookState): Boolean = true
        }, CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))
        // Under BooksGraph's lock: the shelf mirror (AudiobookMirror.start) wakes on the library put above and makes the
        // real store on its own thread, which would land over this one.
        val kept = synchronized(BooksGraph) { made.get(BooksGraph).also { made.set(BooksGraph, store) } }
        putBack = {
            made.set(BooksGraph, kept)
            LibraryGraph.putRepository(library)
        }
        val repository = LibraryGraph.repository(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            store.ready.value && repository.state.value is LibraryState.Ready
        }
        return (repository.state.value as LibraryState.Ready).library to store
    }

    /** What `books.json` keeps after an act on [book]: CD2's entry as it was and never superseded, CD4's superseded, CD3's paths carried. */
    private fun assertKept(store: BookStore, book: Book, place: BookPlace, finished: Boolean) {
        val saved = BooksJson.decode(BooksJson.encode(store.state.value))!!
        val merged = saved.books.getValue(book.id)
        val (cd2Id, cd2Entry) = disc(discs[1], 20)
        assertEquals("place", place, merged.place)
        assertEquals("finished", finished, merged.finished)
        assertFalse("supersedes contained $cd2Id", cd2Id in merged.supersedes)
        assertTrue("CD4, away, superseded", disc(discs[3], 25).first in merged.supersedes)
        assertEquals("carried", discs[2].map { it.path }.toSet(), merged.carried)
        assertEquals("CD2's entry", cd2Entry, saved.books[cd2Id])
    }

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) },
            LocalLedger provides rememberUpdatedState(LedgerState()),
            LocalToasts provides remember { ToastState() },
            content = content,
        )
    }

    /** A speed change through the player's book speed, playing [book]'s first file. */
    private fun speedUp(library: Library, book: Book) {
        val queue = QueueBook().play(book.parts.map { it.ref }, 0, bookSource(book), now = 1).book
        val ui = PlayerUi(queue, queue.current!!, queue.current!!.current!!, book.parts[0], playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 600_000, repeat = Repeat.OFF, library = library)
        var speed: BookSpeedUi? = null
        compose.setContent { Shell { speed = rememberBookSpeed(ui) } }
        compose.waitForIdle()
        compose.runOnUiThread { speed!!.set { Speed(1.5f) } }
        compose.waitForIdle()
    }

    /** What TalkBack reads for [book]'s cards on the Books tab, the Continue card first. */
    private fun cards(book: Book): List<String> =
        compose.onAllNodes(hasContentDescription(book.title, substring = true)).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    private fun tap(id: Int) {
        compose.onNodeWithText(compose.activity.getString(id)).performClick()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test(timeout = TIMEOUT_MS)
    fun markFinishedInABooksSheetReadsTheLibrary() {
        val (library, store) = books(stored())
        val book = library.books.single()
        compose.setContent { Shell { BookActionsSheet(book, rememberBooks(), library, null, null) {} } }
        tap(R.string.book_mark_finished)
        assertKept(store, book, BookPlace(), finished = true)
    }

    @Test(timeout = TIMEOUT_MS)
    fun startOverInABooksSheetReadsTheLibrary() {
        val (library, store) = books(stored())
        val book = library.books.single()
        compose.setContent { Shell { BookActionsSheet(book, rememberBooks(), library, null, null) {} } }
        tap(R.string.book_start_over)
        assertKept(store, book, BookPlace(), finished = false)
    }

    @Test(timeout = TIMEOUT_MS)
    fun markFinishedInTheMissingPartSheetReadsTheLibrary() {
        val (library, store) = books(stored())
        val book = library.books.single()
        compose.setContent { Shell { MissingPartSheet(book, library) {} } }
        tap(R.string.book_mark_finished)
        assertKept(store, book, BookPlace(), finished = true)
    }

    @Test(timeout = TIMEOUT_MS)
    fun startOverInTheMissingPartSheetReadsTheLibrary() {
        val (library, store) = books(stored())
        val book = library.books.single()
        compose.setContent { Shell { MissingPartSheet(book, library) {} } }
        tap(R.string.book_start_over)
        assertKept(store, book, BookPlace(), finished = false)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theBookSpeedOfThePlayerReadsTheLibrary() {
        val (library, store) = books(stored())
        val book = library.books.single()
        val queue = QueueBook().play(book.parts.map { it.ref }, 1, bookSource(book), now = 1).book
        val ui = PlayerUi(queue, queue.current!!, queue.current!!.current!!, book.parts[1], playing = false, positionMs = 60_000, at = 0, speed = 1f, durationMs = 600_000, repeat = Repeat.OFF, library = library)
        var speed: BookSpeedUi? = null
        compose.setContent { Shell { speed = rememberBookSpeed(ui) } }
        compose.waitForIdle()
        compose.runOnUiThread { speed!!.set { Speed(1.5f) } }
        compose.waitForIdle()
        assertKept(store, book, BookPlace(1, 60_000), finished = false)
        assertEquals(Speed(1.5f), store.state.value.books.getValue(book.id).speed)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSpeedChangeWithDisc2SkippedKeepsAFoldedFinishedBookFinishedOnceUnhidden() {
        val shown = Library.of(discs[0] + discs[1], Settings())
        val (library, store) = books(BookState(mapOf(disc(discs[0], 10), disc(discs[1], 20))).finished(shown.books.single(), 30, shown))
        val book = library.books.single()
        speedUp(library, book)
        val saved = BooksJson.decode(BooksJson.encode(store.state.value))!!
        val merged = saved.books.getValue(book.id)
        assertTrue("finished", merged.finished)
        assertEquals("carried", discs[1].map { it.path }.toSet(), merged.carried)
        val read = saved.readOf(shown.books.single(), shown)
        assertTrue("finished once unhidden", read.finished)
        assertEquals(BookPlace(), read.place)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSpeedChangeWithDisc2SkippedKeepsDisc2sPlaceAndPlayedTimeOnceUnhidden() {
        val shown = Library.of(discs[0] + discs[1], Settings())
        val (library, store) = books(BookState(mapOf(disc(discs[0], 10), disc(discs[1], 20))).withPlace(shown.books.single(), BookPlace(3, 45_000), 30, shown, PlaceWrite.HEARD))
        val book = library.books.single()
        speedUp(library, book)
        val saved = BooksJson.decode(BooksJson.encode(store.state.value))!!
        assertEquals("carried", discs[1].map { it.path }.toSet(), saved.books.getValue(book.id).carried)
        val read = saved.readOf(shown.books.single(), shown)
        assertFalse("finished", read.finished)
        assertEquals(BookPlace(3, 45_000), read.place)
        assertEquals(discs[1][1].path, read.partPath)
        assertEquals(30L, read.playedAt)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSpeedChangeListsAMovedFileOnceUnderItsNewPath() {
        val shown = Library.of(discs[0] + discs[1], Settings())
        val renamed = song("Audiobooks/Lantern Road/CD1/02 Harbour.mp3", album = "Lantern Road", track = 2, disc = 1, id = 12, durationMs = 600_000)
        val (library, store) = books(BookState(mapOf(disc(discs[0], 10))).withPlace(shown.books.single(), BookPlace(0, 45_000), 30, shown, PlaceWrite.HEARD), listOf(discs[0][0], renamed) + discs[1])
        val book = library.books.single()
        assertEquals(listOf(discs[0][0].path, renamed.path), book.parts.map { it.path })
        speedUp(library, book)
        val parts = store.state.value.books.getValue(book.id).parts
        assertFalse("the old path kept", discs[0][1].path in parts)
        assertEquals("the new path", 1, parts.count { it == renamed.path })
    }

    @Test(timeout = TIMEOUT_MS)
    fun theBooksCardsShowTheReadableDiscsPlaceAndSpeedNeverOneFromASkippedDiscPlayedLater() {
        val (library, _) = books(BookState(mapOf(disc(discs[0], 10), disc(discs[1], 20).let { (id, entry) -> id to entry.copy(speed = Speed(2f)) })))
        val book = library.books.single()
        compose.setContent { Shell { BooksTab(library, PaddingValues(), 0, inLibrary = false, head = null) } }
        compose.waitForIdle()
        // CD1's second file at 30 s at 1x: 9.5 of its 20 minutes left.
        val words = listOf(compose.activity.getString(R.string.book_chapter_of, 2, 2), compose.activity.getString(R.string.book_left, compose.activity.getString(R.string.book_minutes, 10))).joinToString(", ")
        assertEquals(listOf("${book.title}, $words", listOfNotNull(book.title, book.author, words).joinToString(", ")), cards(book))
    }

    @Test(timeout = TIMEOUT_MS)
    fun aFinishedBookWithASkippedUnfinishedDiscPlayedLaterShowsFinishedAndNoContinue() {
        val (library, _) = books(BookState(mapOf(disc(discs[0], 10, finished = true), disc(discs[1], 20))))
        val book = library.books.single()
        compose.setContent { Shell { BooksTab(library, PaddingValues(), 0, inLibrary = false, head = null) } }
        compose.waitForIdle()
        assertEquals(listOf(listOfNotNull(book.title, book.author, compose.activity.getString(R.string.book_finished)).joinToString(", ")), cards(book))
    }

    @Test(timeout = TIMEOUT_MS)
    fun aBooksSheetOffersNoMarkFinishedWhenOnlyASkippedDiscIsUnfinished() {
        val (library, _) = books(BookState(mapOf(disc(discs[0], 10, finished = true), disc(discs[1], 20))))
        compose.setContent { Shell { BookActionsSheet(library.books.single(), rememberBooks(), library, null, null) {} } }
        compose.waitForIdle()
        compose.onAllNodesWithText(compose.activity.getString(R.string.book_mark_finished)).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun playOnAShownEndPlaysNothingAndWritesNothing() {
        // CD1 finished and CD4 away halfway: the end of CD1's last file is shown (X8); CD2, skipped, is no piece.
        val (library, store) = books(BookState(mapOf(disc(discs[0], 10, finished = true), disc(discs[1], 30), disc(discs[3], 20))))
        val before = store.state.value
        compose.runOnUiThread {
            assertFalse(play(PlayerGraph.connection(compose.activity), library.books.single(), store.state.value, library, Navigator(NavState.start(DockTab.LIBRARY))))
        }
        compose.waitForIdle()
        assertEquals(before, store.state.value)
    }

    // Hub memo check: the Books tab's cards read each book once per state and library (BookState's Shelf), so a write,
    // which gives a new state, and a Folders to skip change, which gives a new library, show at once.
    @Test(timeout = TIMEOUT_MS)
    fun markFinishedInTheCardsSheetShowsFinishedOnTheCardAtOnce() {
        val (library, _) = books(stored())
        val book = library.books.single()
        compose.setContent { Shell { BooksTab(library, PaddingValues(), 0, inLibrary = false, head = null) } }
        compose.waitForIdle()
        val before = listOf(compose.activity.getString(R.string.book_chapter_of, 2, 2), compose.activity.getString(R.string.book_left, compose.activity.getString(R.string.book_minutes, 9))).joinToString(", ")
        assertEquals(listOf("${book.title}, $before", listOfNotNull(book.title, book.author, before).joinToString(", ")), cards(book))
        compose.onNode(hasContentDescription(book.title, substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        tap(R.string.book_mark_finished)
        assertEquals(listOf(listOfNotNull(book.title, book.author, compose.activity.getString(R.string.book_finished)).joinToString(", ")), cards(book))
    }

    @Test(timeout = TIMEOUT_MS)
    fun aPlaceThePlayerKeepsShowsOnTheCardAtOnce() {
        val (library, store) = books(stored())
        val book = library.books.single()
        compose.setContent { Shell { BooksTab(library, PaddingValues(), 0, inLibrary = false, head = null) } }
        compose.waitForIdle()
        val before = listOf(compose.activity.getString(R.string.book_chapter_of, 2, 2), compose.activity.getString(R.string.book_left, compose.activity.getString(R.string.book_minutes, 9))).joinToString(", ")
        assertEquals(listOf("${book.title}, $before", listOfNotNull(book.title, book.author, before).joinToString(", ")), cards(book))
        // Played on to 5 minutes into CD1's second file, then paused: BookDriver keeps the place.
        val port = FakeExtrasPort().apply { positionMs = 300_000 }
        val driver = BookDriver(port, { PlayingBook(book, 1) }, { library }, store, {}, System::currentTimeMillis)
        compose.runOnUiThread {
            driver.playingChanged(true)
            driver.playingChanged(false)
        }
        compose.waitForIdle()
        val after = listOf(compose.activity.getString(R.string.book_chapter_of, 2, 2), compose.activity.getString(R.string.book_left, compose.activity.getString(R.string.book_minutes, 5))).joinToString(", ")
        assertEquals(listOf("${book.title}, $after", listOfNotNull(book.title, book.author, after).joinToString(", ")), cards(book))
    }

    @Test(timeout = TIMEOUT_MS)
    fun startOverInTheCardsSheetShowsTheStartOnTheCardAtOnce() {
        val (library, _) = books(stored())
        val book = library.books.single()
        compose.setContent { Shell { BooksTab(library, PaddingValues(), 0, inLibrary = false, head = null) } }
        compose.waitForIdle()
        val before = listOf(compose.activity.getString(R.string.book_chapter_of, 2, 2), compose.activity.getString(R.string.book_left, compose.activity.getString(R.string.book_minutes, 9))).joinToString(", ")
        assertEquals(listOf("${book.title}, $before", listOfNotNull(book.title, book.author, before).joinToString(", ")), cards(book))
        compose.onNode(hasContentDescription(book.title, substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        tap(R.string.book_start_over)
        val after = listOf(compose.activity.getString(R.string.book_chapter_of, 1, 2), compose.activity.getString(R.string.book_left, compose.activity.getString(R.string.book_minutes, 20))).joinToString(", ")
        assertEquals(listOf("${book.title}, $after", listOfNotNull(book.title, book.author, after).joinToString(", ")), cards(book))
    }

    // X1: CD2 added to Folders to skip, the book reads from CD1 alone.
    @Test(timeout = TIMEOUT_MS)
    fun aDiscPutInFoldersToSkipLeavesTheCardReadingTheOtherDiscAlone() {
        val settings = MutableStateFlow(Settings())
        val (library, _) = books(BookState(mapOf(disc(discs[0], 10), disc(discs[1], 20).let { (id, entry) -> id to entry.copy(speed = Speed(2f)) })), settings = settings)
        val book = library.books.single()
        val repository = LibraryGraph.repository(compose.activity)
        compose.setContent { Shell { BooksTab((repository.state.collectAsState().value as LibraryState.Ready).library, PaddingValues(), 0, inLibrary = false, head = null) } }
        compose.waitForIdle()
        // Both discs, at CD2's second file at 30 s at 2x: 9.5 minutes left of 40, 4.75 at 2x.
        val before = listOf(compose.activity.getString(R.string.book_chapter_of, 4, 4), compose.activity.getString(R.string.book_left, compose.activity.getString(R.string.book_minutes, 5))).joinToString(", ")
        assertEquals(listOf("${book.title}, $before", listOfNotNull(book.title, book.author, before).joinToString(", ")), cards(book))
        settings.value = Settings(library = LibrarySettings(foldersToSkip = listOf("Audiobooks/Lantern Road/CD2")))
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            (repository.state.value as? LibraryState.Ready)?.library?.let { it !== library } == true
        }
        compose.waitForIdle()
        // CD1's second file at 30 s at 1x: 9.5 of its 20 minutes left.
        val after = listOf(compose.activity.getString(R.string.book_chapter_of, 2, 2), compose.activity.getString(R.string.book_left, compose.activity.getString(R.string.book_minutes, 10))).joinToString(", ")
        assertEquals(listOf("${book.title}, $after", listOfNotNull(book.title, book.author, after).joinToString(", ")), cards(book))
    }

    // Code council r1 (G-B2, MK4, rule BM): on a disc ordered by track, a gone file's bookmark sits where its piece's stored list put it.
    @Test(timeout = TIMEOUT_MS)
    fun aBookmarkOnAGoneFileOfATrackOrderedDiscOpensTheFileAfterItInThePiecesList() {
        val zebra = song("Audiobooks/Tide/zebra.mp3", title = "Zebra Gate", album = "Tide", track = 1, id = 801)
        val ant = song("Audiobooks/Tide/ant.mp3", title = "Ant Hill", album = "Tide", track = 2, id = 802)
        val middle = VOLUME + "Audiobooks/Tide/middle.mp3"
        val library = Library.of(listOf(zebra, ant), Settings())
        val book = library.books.single()
        val state = BookState(mapOf(book.id to BookEntry(book.id, "Tide", "Kit Calloway", listOf(zebra.path, middle, ant.path), BookPlace(1, 60_000), middle, lastPlayedAt = 10)))
        val extras = PlayerExtras.of(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            extras.ready.value
        }
        val kept = extras.state.value
        putBack = { extras.change { kept } }
        compose.runOnUiThread { extras.change { it.withBookmark(SongRef(middle, null), 60_000, "Quote")!!.first } }
        compose.setContent { Shell { BookActionsSheet(book, state, library, members = null, onBookPage = null) {} } }
        compose.waitForIdle()
        compose.onAllNodesWithText("Zebra Gate").assertCountEquals(0)
        compose.onAllNodesWithText("Ant Hill").assertCountEquals(1)
    }

    // Code council r1 (O4): Insights counts a book once, not each finished entry kept beside its merged one (W12, W13).
    @Test(timeout = TIMEOUT_MS)
    fun insightsCountsABookFinishedWhileADiscWasAwayOnce() {
        val away = Library.of(discs[0], Settings())
        val state = BookState(mapOf(disc(discs[0], 10), disc(discs[1], 20, finished = true))).finished(away.books.single(), 100, away)
        assertEquals(2, state.books.values.count { it.finished })
        books(state, songs = discs[0], settings = flowOf(Settings()))
        val stats = StatsGraph.stats(compose.activity)
        val page = scope.async { stats.page(ListeningPeriod.ALL_TIME, 1_000, ammanCalendar) }
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            page.isCompleted
        }
        assertEquals(1, runBlocking { page.await() }.cards.milestones?.booksFinished)
    }

    private companion object {
        const val TIMEOUT_MS = 60_000L
    }
}

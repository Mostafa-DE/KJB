package app.lyrify.books

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import app.lyrify.data.StartedOver
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.song
import app.lyrify.player.FakeExtrasPort
import app.lyrify.settings.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** `books.json` in the app: read once, a change before the read waits for it, every change stored. Made-up names only. */
@OptIn(ExperimentalCoroutinesApi::class)
class BookStoreTest {
    private class MemoryBooks(var stored: BookState = BookState(), val fails: Boolean = false) : BookStorage {
        val saved = mutableListOf<BookState>()

        /** False: every write fails, as on a full disk. */
        var writes = true

        /** A write under way waits for it, as one in its retry wait does. */
        var hold: CompletableDeferred<Unit>? = null

        override suspend fun load(): BookState = if (fails) error("damaged") else stored

        override suspend fun save(state: BookState): Boolean {
            hold?.await()
            if (!writes) return false
            saved += state
            stored = state
            return true
        }
    }

    private fun TestScope.store(storage: BookStorage): BookStore = BookStore(storage, TestScope(StandardTestDispatcher(testScheduler)))

    @Test
    fun `a restore's change is written at once, and says when every write fails, so the books' note stays`() = runTest {
        val storage = MemoryBooks().apply { writes = false }
        val store = store(storage)
        runCurrent()
        store.change { it.markFolder("Music/Rips", emptyList(), on = true) }

        assertFalse(store.writeNow())
        assertEquals(BookState(), storage.stored)
        storage.writes = true
        assertTrue(store.writeNow())
        assertEquals(store.state.value, storage.stored)
    }

    @Test
    fun `a restore's books that could not be written are taken back, so a later write never stores them unreported`() = runTest {
        val storage = MemoryBooks().apply { writes = false }
        val store = store(storage)
        runCurrent()

        assertFalse(store.changeNow(3, StandardTestDispatcher(testScheduler)) { it.markFolder("Music/Rips", emptyList(), on = true) })
        assertEquals(BookState(), store.state.value)
    }

    @Test
    fun `a restore's merge is worked out off the main thread, and again when the books changed meanwhile`() = runTest {
        val storage = MemoryBooks()
        val store = store(storage)
        runCurrent()
        var merges = 0

        val changed = store.changeNow(3, StandardTestDispatcher(testScheduler)) { state ->
            // The user marks a folder while the first merge is worked out.
            if (++merges == 1) store.change { it.markFolder("Music/Tapes", emptyList(), on = true) }
            state.markFolder("Music/Rips", emptyList(), on = true)
        }

        assertTrue(changed)
        assertEquals(2, merges)
        assertEquals(BookState().markFolder("Music/Tapes", emptyList(), on = true).markFolder("Music/Rips", emptyList(), on = true), store.state.value)
        assertEquals(store.state.value, storage.stored)
    }

    @Test
    fun `a restore's write waits for a write already under way, so the older state never lands after it`() = runTest {
        val storage = MemoryBooks()
        val store = store(storage)
        runCurrent()
        val held = CompletableDeferred<Unit>()
        storage.hold = held
        store.change { it.markFolder("Music/Rips", emptyList(), on = true) }
        runCurrent()
        val before = store.state.value
        storage.hold = null
        store.change { it.markFolder("Music/Tapes", emptyList(), on = true) }
        val written = async { store.writeNow() }
        runCurrent()
        held.complete(Unit)
        runCurrent()

        assertTrue(written.await())
        assertEquals(listOf(before, store.state.value), storage.saved.take(2))
    }

    @Test
    fun `books changed while their write waits for the lock are written as they are by then`() = runTest {
        val storage = MemoryBooks()
        val store = store(storage)
        runCurrent()
        val start = store.state.value
        val held = CompletableDeferred<Unit>()
        storage.hold = held
        val written = async { store.writeNow() }
        runCurrent()
        store.change { it.markFolder("Music/Rips", emptyList(), on = true) }
        runCurrent()
        store.change { it.markFolder("Music/Tapes", emptyList(), on = true) }
        storage.hold = null
        held.complete(Unit)
        runCurrent()

        assertTrue(written.await())
        // The first change's write takes the state as it is by then; the second change's writes it again.
        assertEquals(listOf(start, store.state.value, store.state.value), storage.saved)
    }

    @Test
    fun `a change asked for before the read waits for it, and is stored`() = runTest {
        val kept = BookState().markSongs(listOf("/storage/emulated/0/Music/a.mp3"), on = true)
        val storage = MemoryBooks(kept)
        val store = store(storage)
        store.change { it.markFolder("Music/Rips", emptyList(), on = true) }
        runCurrent()

        assertEquals(BookMarks(songs = setOf("/storage/emulated/0/Music/a.mp3"), folders = setOf("Music/Rips")), store.state.value.marks)
        assertEquals(store.state.value, storage.saved.last())
        assertEquals(store.state.value.marks, store.marks.first())
        assertTrue(store.readable)
    }

    @Test
    fun `a file that cannot be read gives no books and is never written over`() = runTest {
        val storage = MemoryBooks(fails = true)
        val store = store(storage)
        runCurrent()
        store.change { it.markSongs(listOf("/storage/emulated/0/Music/a.mp3"), on = true) }
        runCurrent()

        assertTrue(store.ready.value)
        assertFalse(store.readable)
        assertEquals(setOf("/storage/emulated/0/Music/a.mp3"), store.marks.first().songs)
        assertTrue(storage.saved.isEmpty())
    }

    // books.json on disk

    @get:Rule
    val folder = TemporaryFolder()

    private val io = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @After
    fun stop() = io.cancel()

    /** A DataStore whose reads fail as a busy or failing disk does: nothing may be written after such a read. */
    private class FailingRead : DataStore<BookState> {
        var writes = 0
        override val data: Flow<BookState> = flow { throw IOException("read failed") }

        override suspend fun updateData(transform: suspend (t: BookState) -> BookState): BookState {
            writes++
            return transform(BookState())
        }
    }

    @Test
    fun `a read that fails leaves no books in the store and the file is never written over`() = runTest {
        val disk = FailingRead()
        val store = store(BookFiles(disk, StandardTestDispatcher(testScheduler)) {})
        runCurrent()
        store.change { it.markSongs(listOf("/storage/emulated/0/Music/a.mp3"), on = true) }
        runCurrent()

        assertTrue(store.ready.value)
        assertFalse(store.readable)
        assertEquals(0, disk.writes)
    }

    @Test
    fun `a file that is not books is kept aside before the store starts over`() = runBlocking {
        val file = File(folder.root, "books.json")
        file.writeText("[not books]")
        val books = BookFiles(booksStore(file, folder.root, io, clock = { 1234 }) {}, Dispatchers.IO) {}
        assertEquals(BookState(), books.load())
        assertEquals("[not books]", File(folder.root, "books-corrupt-1234.json").readText())
    }

    @Test
    fun `books from a newer KJB are refused and their file left as it is, no copy, nothing written`() = runBlocking {
        val file = File(folder.root, "books.json")
        val newer = """{"schemaVersion": ${BooksJson.SCHEMA_VERSION + 1}, "books": [], "marks": {}}"""
        file.writeText(newer)
        val books = BookFiles(booksStore(file, folder.root, io, clock = { 1234 }) {}, Dispatchers.IO) {}
        try {
            books.load()
            fail("read as books")
        } catch (e: IOException) {
            assertFalse(e is CorruptionException)
        }
        assertEquals(newer, file.readText())
        assertTrue(folder.root.listFiles().orEmpty().none { it.name.startsWith("books-corrupt") })
    }

    @Test
    fun `the marks read are capped, and a newer schema is no books`() {
        val many = (1..BookState.MAX_MARKS + 50).joinToString(",") { "\"/storage/emulated/0/Music/$it.mp3\"" }
        val text = """{"schemaVersion": 1, "books": [], "marks": {"songs": [$many], "notSongs": [$many], "folders": [$many], "notFolders": [$many]}}"""
        val read = BooksJson.decode(text)!!
        listOf(read.marks.songs, read.marks.notSongs, read.marks.folders, read.marks.notFolders).forEach { assertEquals(BookState.MAX_MARKS, it.size) }
        assertNull(BooksJson.decode("""{"schemaVersion": ${BooksJson.SCHEMA_VERSION + 1}, "books": []}"""))
    }

    // Council r1 (I6): each library read settles the books in it, so 4.6.0's marks note their files at the first one.
    @Test
    fun `each library read settles the books in it`() = runTest {
        val rips = (1..2).map { song("Music/Rips/0$it.mp3", album = "Harbour Glass", id = 40L + it) }
        val store = store(MemoryBooks(BookState(marks = BookMarks(folders = setOf("Music/Rips")))))
        runCurrent()
        store.settle(flowOf(LibraryState.Ready(Library.of(rips, Settings()))), StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(setOf("Music/Rips"), store.state.value.marks.files.keys)
    }

    // Council r2 (J7): the settle pass walks every book, so it is worked out off the main thread.
    @Test
    fun `a library read is settled off the main thread, and written only when it changes something`() = runTest {
        val rips = (1..2).map { song("Music/Rips/0$it.mp3", album = "Harbour Glass", id = 40L + it) }
        val storage = MemoryBooks(BookState(marks = BookMarks(folders = setOf("Music/Rips"))))
        val store = store(storage)
        runCurrent()
        val held = ArrayList<Runnable>()
        val work = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                held += block
            }
        }
        store.settle(flowOf(LibraryState.Ready(Library.of(rips, Settings()))), work)
        runCurrent()
        assertEquals(emptySet<String>(), store.state.value.marks.files.keys)
        held.forEach(Runnable::run)
        runCurrent()
        assertEquals(setOf("Music/Rips"), store.state.value.marks.files.keys)
        val writes = storage.saved.size
        store.settle(flowOf(LibraryState.Ready(Library.of(rips, Settings()))), StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(writes, storage.saved.size)
    }


    // Hub data safety (b): the player's first write after a corrupt books.json.
    @Test
    fun `a corrupt books_json is kept aside with its note before the player's next place is written over it`() = runBlocking {
        val file = File(folder.root, "books.json")
        file.writeText("[not books]")
        val store = BookStore(BookFiles(booksStore(file, folder.root, io, clock = { 1234 }) {}, Dispatchers.IO) {}, io)
        val parts = (1..2).map { song("Audiobooks/Folder Book/0$it.mp3", album = "Folder Book", durationMs = 600_000) }
        val library = Library.of(parts, Settings())
        val book = library.books.single()
        val driver = BookDriver(FakeExtrasPort().apply { positionMs = 42_000 }, { PlayingBook(book, 1) }, { library }, store, {}) { 1_000 }
        store.ready.first { it }
        driver.stopped()
        withTimeout(10_000) { while (BooksJson.decode(file.readText())?.books.isNullOrEmpty()) delay(20) }

        assertTrue(store.readable)
        assertEquals("[not books]", File(folder.root, "books-corrupt-1234.json").readText())
        assertTrue(StartedOver(folder.root, BookStateSerializer.NOTE).pending)
        assertEquals(BookPlace(1, 42_000), BooksJson.decode(file.readText())!!.books.getValue(book.id).place)
    }

    // Hub data safety (b): a newer KJB's books.json and the player's write: nothing written, nothing kept aside.
    @Test
    fun `books from a newer KJB stay as they are through the player's next place`() = runBlocking {
        val file = File(folder.root, "books.json")
        val newer = """{"schemaVersion": ${BooksJson.SCHEMA_VERSION + 1}, "books": [], "marks": {}}"""
        file.writeText(newer)
        val store = BookStore(BookFiles(booksStore(file, folder.root, io, clock = { 1234 }) {}, Dispatchers.IO) {}, io)
        val parts = (1..2).map { song("Audiobooks/Folder Book/0$it.mp3", album = "Folder Book", durationMs = 600_000) }
        val library = Library.of(parts, Settings())
        val driver = BookDriver(FakeExtrasPort().apply { positionMs = 42_000 }, { PlayingBook(library.books.single(), 1) }, { library }, store, {}) { 1_000 }
        store.ready.first { it }
        driver.stopped()
        delay(500)

        assertFalse(store.readable)
        assertEquals(newer, file.readText())
        assertTrue(folder.root.listFiles().orEmpty().none { it.name.startsWith("books-corrupt") })
        assertFalse(StartedOver(folder.root, BookStateSerializer.NOTE).pending)
    }
}

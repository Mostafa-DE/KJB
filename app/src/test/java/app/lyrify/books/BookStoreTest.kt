package app.lyrify.books

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.player.Speed
import app.lyrify.settings.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

/** `books.json` in the app: read again till it can be, a change before the first read waits for it, every change stored. Made-up names only. */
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
    fun `a pause at the start of a book never played keeps it as played, the next one there changes nothing`() = runTest {
        val book = booksOf(listOf(song("Audiobooks/Quiet Orchard.m4b", durationMs = 900_000)), BookMarks()).single()
        val store = store(MemoryBooks(BookState().withSpeed(book, Speed(1.25f))))
        runCurrent()
        for (now in listOf(5L, 9L)) {
            store.keep(book, BookPlace(), now, listenedTo = false)
            assertEquals(5L, store.state.value.entryOf(book)?.lastPlayedAt)
        }
    }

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
    private class FailingRead(var stored: BookState = BookState()) : DataStore<BookState> {
        var fails = true
        var writes = 0
        override val data: Flow<BookState> = flow {
            if (fails) throw IOException("read failed")
            emit(stored)
        }

        override suspend fun updateData(transform: suspend (t: BookState) -> BookState): BookState {
            writes++
            return transform(stored).also { stored = it }
        }
    }

    /** The store on [disk], which it reads again for as long as the test runs. */
    private fun TestScope.store(disk: FailingRead, log: (String) -> Unit = {}): BookStore = BookStore(BookFiles(disk, StandardTestDispatcher(testScheduler)) {}, backgroundScope, log)

    @Test
    fun `a read that fails leaves no books in the store and the file is never written over`() = runTest {
        val disk = FailingRead()
        val store = store(disk)
        runCurrent()
        store.change { it.markSongs(listOf("/storage/emulated/0/Music/a.mp3"), on = true) }
        runCurrent()

        assertTrue(store.ready.value)
        assertFalse(store.readable)
        assertEquals(0, disk.writes)
    }

    private val library = Library.of(listOf("Lantern Keeper", "Quiet Orchard", "Tide Almanac").map { song("Audiobooks/$it.m4b", title = it, durationMs = 36_000_000) }, Settings()).books.associateBy { it.title }
    private val keeper = library.getValue("Lantern Keeper")
    private val orchard = library.getValue("Quiet Orchard")
    private val almanac = library.getValue("Tide Almanac")
    private val note = "/storage/emulated/0/Music/Spoken/Note.mp3"
    private val kept = BookState()
        .withPlace(keeper, BookPlace(0, 18_000_000), now = 5).withSpeed(keeper, Speed(1.25f)).withChapters(keeper, "stamp", listOf(Chapter(0, 36_000_000, "One")))
        .withPlace(orchard, BookPlace(0, 60_000), now = 6)
        .withPlace(almanac, BookPlace(0, 90_000), now = 7)
        .markSongs(listOf(note), on = false).markSongs(listOf("/storage/emulated/0/Music/a.mp3"), on = true).markFolder("Music/Rips", emptyList(), on = true)

    @Test
    fun `books that can be read only after the start are read by themselves then, with what was played and marked meanwhile over them`() = runTest {
        val disk = FailingRead(kept)
        val store = store(disk)
        runCurrent()
        val meanwhile: (BookState) -> BookState = {
            it.withPlace(keeper, BookPlace(0, 40_000), now = 9).withSpeed(orchard, Speed(1.5f)).markFinished(almanac)
                .markSongs(listOf(note), on = true).markFolder("Music/Rips", emptyList(), on = false)
        }
        store.change(meanwhile)
        runCurrent()
        assertEquals(0, disk.writes)

        disk.fails = false
        advanceTimeBy(2_000)

        // As if it had been changed on the books kept, but for the place of a book only started: that is the kept one.
        assertEquals(meanwhile(kept).withPlace(keeper, BookPlace(0, 18_000_000), now = 9), store.state.value)
        assertTrue(store.readable)
        assertEquals(store.state.value, disk.stored)

        store.change { it.startOver(keeper) }
        runCurrent()
        assertEquals(BookPlace(), disk.stored.placeOf(keeper))
    }

    @Test
    fun `a place heard makes a finished book one listened to again, from its first moment, and one not heard leaves it as it was`() = runTest {
        val finished = kept.finished(keeper, now = 8)
        val store = store(MemoryBooks(finished))
        runCurrent()
        store.keep(keeper, BookPlace(0, 120_000), now = 20, listenedTo = false)
        assertEquals(finished, store.state.value)
        store.keep(orchard, BookPlace(0, 70_000), now = 21, listenedTo = false)
        assertEquals(finished.withPlace(orchard, BookPlace(0, 70_000), now = 21), store.state.value)
        store.keep(keeper, BookPlace(0, 400), now = 22, listenedTo = true)
        assertFalse(store.state.value.entryOf(keeper)!!.finished)
        assertEquals(BookPlace(0, 400), store.state.value.placeOf(keeper))
    }

    @Test
    fun `a finished book not heard before it could be read keeps the day it was played last`() = runTest {
        val finished = kept.finished(keeper, now = 8)
        val ways = listOf<Triple<String, Long, (BookStore) -> Unit>>(
            Triple("not heard", 8) { it.keep(keeper, BookPlace(0, 120_000), now = 20, listenedTo = false) },
            Triple("heard", 20) { it.keep(keeper, BookPlace(0, 120_000), now = 20, listenedTo = true) },
            Triple("heard to its end", 20) { store -> store.change { it.finished(keeper, now = 20) } },
        )
        for ((way, playedAt, act) in ways) {
            val disk = FailingRead(finished)
            val store = store(disk)
            advanceTimeBy(1_000)
            act(store)
            disk.fails = false
            advanceTimeBy(31_000)
            assertTrue(store.readable)
            assertEquals(way, playedAt, store.state.value.entryOf(keeper)!!.lastPlayedAt)
            assertEquals(way, way != "heard", store.state.value.entryOf(keeper)!!.finished)
        }
    }

    @Test
    fun `books read only later are as they were kept when nothing changed meanwhile, the library hears their marks, and nothing is written`() = runTest {
        val disk = FailingRead(kept)
        val logs = mutableListOf<String>()
        val store = store(disk) { logs += it }
        val marks = mutableListOf<BookMarks>()
        backgroundScope.launch { store.marks.toList(marks) }
        advanceTimeBy(100_000)
        disk.fails = false
        advanceTimeBy(31_000)

        assertEquals(kept, store.state.value)
        assertEquals(listOf(BookMarks(), kept.marks), marks)
        assertEquals(0, disk.writes)
        assertEquals(listOf("books not read: IOException"), logs)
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
}

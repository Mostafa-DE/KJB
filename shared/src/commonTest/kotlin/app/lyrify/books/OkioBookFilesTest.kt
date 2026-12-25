package app.lyrify.books

import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The iPhone's `books.json` ([OkioBookFiles]), held to what BookFiles and BookStateSerializer do on Android. Made-up names only. */
class OkioBookFilesTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-books-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val file = folder / "datastore" / "books.json"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @AfterTest
    fun close() {
        scope.cancel()
        files.deleteRecursively(folder)
    }

    private fun store(at: Path = file, fileSystem: FileSystem = files) = OkioBookFiles(fileSystem, at, folder, scope, clock = { 1_800_000_000_000L }, ::syncFile) { }

    private fun write(text: String) {
        files.createDirectories(checkNotNull(file.parent))
        files.write(file) { writeUtf8(text) }
    }

    private val kept = BookState(books = mapOf("wren" to BookEntry("wren", "Quiet Orchard", parts = listOf("/storage/emulated/0/Audiobooks/Quiet Orchard.m4b"), place = BookPlace(0, 420_000), lastPlayedAt = 6)))

    @Test
    fun noneYetIsAnEmptyOneAndWhatIsSavedIsThereAfterARestartAsTheJsonAndroidWrites() = runBlocking {
        val store = store()
        assertEquals(BookState(), store.load())
        assertTrue(store.save(kept))
        val text = files.read(file) { readUtf8() }
        assertEquals(BooksJson.encode(kept), text)
        // Another process: a file of its own, as one DataStore holds one path.
        files.copy(file, folder / "restarted.json")
        assertEquals(kept, store(folder / "restarted.json").load())
    }

    @Test
    fun aFileThatIsSomethingElseIsKeptAsideBeforeItStartsOver() = runBlocking {
        write("not books")
        assertEquals(BookState(), store().load())
        assertEquals("not books", files.read(folder / "books-corrupt-1800000000000.json") { readUtf8() })
    }

    @Test
    fun booksFromANewerKjbAreNeverReadAsNoneNorWrittenOver() = runBlocking {
        val newer = """{"schemaVersion":99,"books":[]}"""
        write(newer)
        assertFailsWith<IOException> { store().load() }
        assertEquals(newer, files.read(file) { readUtf8() })
    }

    @Test
    fun booksThatCannotBeReadYetAreReadByTheirStoreOnceTheyCanAndAreNotWrittenOver() = runBlocking {
        write(BooksJson.encode(kept))
        val locked = MutableStateFlow(true)
        val phone = object : ForwardingFileSystem(files) {
            override fun source(file: Path): Source = if (locked.value) throw IOException("not permitted") else super.source(file)
        }
        val owner = CoroutineScope(coroutineContext + Job())
        val books = BookStore(store(fileSystem = phone), owner)
        books.ready.first { it }
        assertFalse(books.readable)
        // Played from its start, its place not known.
        books.change { it.copy(books = it.books + ("wren" to kept.books.getValue("wren").copy(place = BookPlace(0, 15_000), lastPlayedAt = 9))) }
        assertEquals(BooksJson.encode(kept), files.read(file) { readUtf8() })
        locked.value = false
        withTimeout(30.seconds) { books.state.first { it.books["wren"]?.place == BookPlace(0, 420_000) } }
        assertTrue(books.readable)
        owner.cancel()
    }

    @Test
    fun aWriteThePhoneRefusesSaysSoAndLeavesTheFileAsItWas() = runBlocking {
        write(BooksJson.encode(kept))
        val full = object : ForwardingFileSystem(files) {
            override fun atomicMove(source: Path, target: Path) = throw IOException("no space")
        }
        assertFalse(store(fileSystem = full).save(BookState()))
        assertEquals(BooksJson.encode(kept), files.read(file) { readUtf8() })
    }
}

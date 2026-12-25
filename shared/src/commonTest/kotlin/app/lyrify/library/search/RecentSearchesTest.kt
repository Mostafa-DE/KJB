package app.lyrify.library.search

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Recent searches: the newest first, each once, at most eight, read leniently; and the iPhone's `search-history.json`
 * ([OkioRecentSearches]), held to what RecentSearchesStoreTest holds Android's to. Made-up words only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecentSearchesTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-searches-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val file = folder / "search-history.json"
    private val logs = mutableListOf<String>()

    @AfterTest
    fun clear() = files.deleteRecursively(folder)

    private fun stored(at: Path = file, fileSystem: FileSystem = files) = OkioRecentSearches(fileSystem, { at }) { logs += it }

    private fun names(): List<String> = files.list(folder).map { it.name }

    @Test
    fun `a search goes first as typed once whatever its case or accents`() {
        assertEquals(listOf("Férry", "paper"), withSearch(listOf("paper", "ferry"), "  Férry "))
        assertEquals(listOf("ferry"), withSearch(emptyList(), "ferry"))
        assertEquals(listOf("ferry", "paper"), withSearch(listOf("ferry", "paper"), "ferry"))
    }

    @Test
    fun `at most eight are kept the oldest leaving first`() {
        val recent = (1..10).fold(emptyList<String>()) { searches, n -> withSearch(searches, "tide $n") }

        assertEquals((10 downTo 3).map { "tide $it" }, recent)
        assertEquals(MAX_RECENT_SEARCHES, recent.size)
    }

    @Test
    fun `blank words are not kept`() {
        assertEquals(listOf("ferry"), withSearch(listOf("ferry"), "   "))
    }

    @Test
    fun `its x removes one search`() {
        assertEquals(listOf("ferry", "bell"), withoutSearch(listOf("ferry", "lantern", "bell"), "lantern"))
        assertEquals(listOf("ferry"), withoutSearch(listOf("ferry"), "lantern"))
    }

    @Test
    fun `stored searches are read leniently`() {
        assertEquals(
            listOf("ferry", "bell"),
            RecentSearchesJson.decode("""{"version":7,"later":true,"searches":["ferry",3,null," ",{"x":1},"bell","FERRY"]}"""),
        )
        assertEquals(emptyList(), RecentSearchesJson.decode("""{"version":1}"""))
        assertEquals((1..8).map { "tide $it" }, RecentSearchesJson.decode(RecentSearchesJson.encode((1..9).map { "tide $it" })))
        assertNull(RecentSearchesJson.decode("[\"ferry\"]"))
        assertNull(RecentSearchesJson.decode("ferry lantern"))
    }

    @Test
    fun `searches are stored and read back with nothing left beside the file`() {
        assertTrue(stored().save(listOf("F\u00E9rry", "paper lantern")))
        assertEquals(listOf("F\u00E9rry", "paper lantern"), stored().load())
        assertEquals(listOf("search-history.json"), names())
        assertEquals(emptyList(), logs)
    }

    @Test
    fun `no file is no searches and can be read`() {
        val none = stored(folder / "KJB" / "search-history.json")
        assertEquals(emptyList(), none.load())
        assertTrue(none.readable)
        assertEquals(emptyList(), logs)
        assertTrue(none.save(listOf("ferry")))
        assertEquals(listOf("ferry"), stored(folder / "KJB" / "search-history.json").load())
    }

    @Test
    fun `an unreadable file starts over with its note made and is logged by its size only`() {
        files.write(file) { writeUtf8("ferry lantern") }
        assertEquals(emptyList(), stored().load())
        assertEquals(setOf("search-history.json", "search-history-started-over"), names().toSet())
        assertEquals(1, logs.size)
        assertFalse(logs.single().contains("ferry"), logs.single())

        assertEquals(emptyList(), stored().load())
        assertEquals(1, logs.size)
    }

    @Test
    fun `a file that cannot be read now stays as it is and is not readable`() {
        assertTrue(stored().save(listOf("ferry")))
        val locked = object : ForwardingFileSystem(files) {
            override fun source(file: Path): Source = throw IOException("locked ferry")
        }
        val store = stored(fileSystem = locked)
        assertEquals(emptyList(), store.load())
        assertFalse(store.readable)
        assertFalse(logs.single().contains("ferry"), logs.single())
        assertEquals(listOf("ferry"), stored().load())
        assertEquals(listOf("search-history.json"), names())
    }

    @Test
    fun `a write that fails says so and leaves the file before`() {
        assertTrue(stored().save(listOf("ferry")))
        val full = object : ForwardingFileSystem(files) {
            override fun atomicMove(source: Path, target: Path): Unit = throw IOException("no space")
        }
        assertFalse(stored(fileSystem = full).save(listOf("bell")))
        assertEquals(listOf("ferry"), stored().load())
        assertEquals(listOf("search-history.json"), names())
    }

    @Test
    fun `a write that fails halfway leaves no part of a file`() {
        assertTrue(stored().save(listOf("ferry")))
        val full = object : ForwardingFileSystem(files) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
                files.write(file) { writeUtf8("{") }
                throw IOException("no space")
            }
        }
        assertFalse(stored(fileSystem = full).save(listOf("bell")))
        assertEquals(listOf("ferry"), stored().load())
        assertEquals(listOf("search-history.json"), names())
    }

    @Test
    fun `where the file is gets asked as the searches are read and once`() = runTest {
        var asked = 0
        val recent = RecentSearches(OkioRecentSearches(files, { file.also { asked++ } }) { logs += it }, backgroundScope, StandardTestDispatcher(testScheduler))
        assertFalse(recent.readable)
        assertEquals(0, asked)
        recent.add("ferry")
        runCurrent()
        assertEquals(listOf("ferry"), recent.state.value)
        assertEquals(1, asked)
    }

    @Test
    fun `changes apply in order once the stored searches are read and are stored`() = runTest {
        assertTrue(stored().save(listOf("bell")))
        val recent = RecentSearches(stored(), backgroundScope, StandardTestDispatcher(testScheduler))
        assertNull(recent.state.value)

        recent.add("ferry")
        recent.add("lantern")
        recent.remove("bell")
        runCurrent()

        assertEquals(listOf("lantern", "ferry"), recent.state.value)
        assertEquals(listOf("lantern", "ferry"), stored().load())
    }
}

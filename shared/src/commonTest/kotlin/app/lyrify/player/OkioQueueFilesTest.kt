package app.lyrify.player

import app.lyrify.library.SongRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iPhone's `queues.json` and `playback.json` ([OkioQueueFiles]), held to what QueueFiles, QueuesSerializer and
 * PlaceFile do on Android (:app's QueueStoreTest). Made-up names only.
 */
class OkioQueueFilesTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-queues-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val queuesFile = folder / "datastore" / "queues.json"
    private val placeFile = folder / "playback.json"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val log = MutableStateFlow<List<String>>(emptyList())
    private val logged: List<String> get() = log.value

    @AfterTest
    fun close() {
        scope.cancel()
        files.deleteRecursively(folder)
    }

    private fun queues() = OkioQueueFiles(files, queuesFile, placeFile, folder, scope, Dispatchers.Default, clock = { 1_800_000_000_000L }) { line -> log.update { it + line } }

    private fun write(path: Path, text: String) {
        files.createDirectories(checkNotNull(path.parent))
        files.write(path) { writeUtf8(text) }
    }

    private fun read(path: Path): String = files.read(path) { readUtf8() }

    private fun names(): Set<String> = files.list(folder).map { it.name }.toSet()

    private fun song(name: String, id: Long? = null) = SongRef("/storage/emulated/0/Music/$name.flac", id)

    /** A book with a playing album queue, shuffled, and a recent folder queue. */
    private fun book(): QueueBook {
        var book = QueueBook().play((1..4).map { song("Paper Lantern $it", it.toLong()) }, 1, QueueSource(SourceKind.ALBUM, "album:lantern", "Paper Lantern"), now = 10).book
        book = book.play((1..3).map { song("Rips $it") }, 0, QueueSource(SourceKind.FOLDER, "folder:Music/Rips", "Rips"), now = 20).book.place(0, 4_000)
        return book.resume(book.recent.single(), now = 40).book.toggleShuffle(Random(5)).place(1, 75_000)
    }

    @Test
    fun `the iPhone's queues file reads back the same book and place as Android's JSON`() = runBlocking {
        val book = book()
        val playing = checkNotNull(book.current)
        val place = PlaybackPlace(playing.id, playing.items[2].uid, 9_000, Repeat.ALL, at = 60)
        write(queuesFile, QueuesJson.encode(book))
        write(placeFile, PlaybackJson.encode(place))
        val queues = queues()
        assertEquals(withPlace(book.copy(jumps = 0), place) to Repeat.ALL, queues.load())

        // Written back as Android writes them: the same text, and the place whole with nothing left aside.
        val next = book.place(0, 1_000)
        assertTrue(queues.saveBook(next))
        assertEquals(QueuesJson.encode(next), read(queuesFile))
        queues.savePlace(place.copy(positionMs = 12_000))
        assertEquals(PlaybackJson.encode(place.copy(positionMs = 12_000)), read(placeFile))
        assertEquals(setOf("datastore", "playback.json"), names())
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a place file that cannot be read is no place and the queues open at their own places`() = runBlocking {
        val book = book()
        write(queuesFile, QueuesJson.encode(book))
        write(placeFile, "{broken")
        assertEquals(book.copy(jumps = 0) to Repeat.OFF, queues().load())
        assertEquals(listOf("playback place unreadable (7 chars)"), logged)
    }

    @Test
    fun `a queues file that is not JSON is kept aside with its note and the book starts empty`() = runBlocking {
        write(folder / "queues-corrupt-1.json", "an older copy")
        write(queuesFile, "[not queues]")
        val queues = queues()
        assertEquals(QueueBook() to Repeat.OFF, queues.load())
        assertEquals(setOf("datastore", "queues-started-over", "queues-corrupt-1800000000000.json"), names())
        assertEquals("[not queues]", read(folder / "queues-corrupt-1800000000000.json"))
        assertEquals(listOf("queues unreadable: kept as queues-corrupt-1800000000000.json (12 bytes), starting over"), logged)
        assertTrue(queues.saveBook(book()))
        assertEquals(QueuesJson.encode(book()), read(queuesFile))
    }

    @Test
    fun `a place that cannot be written leaves the one before and nothing aside`() = runBlocking {
        val place = PlaybackPlace("q1", 2, 9_000, Repeat.ONE, at = 3)
        val queues = queues()
        queues.savePlace(place)
        // A folder where the place is written aside: the write fails.
        files.createDirectory(folder / "playback.json.tmp")
        queues.savePlace(place.copy(positionMs = 1))
        assertEquals(PlaybackJson.encode(place), read(placeFile))
        assertTrue(logged.single().startsWith("playback place not written ("))
        assertFalse(files.exists(folder / "playback.json.tmp"))
    }
}

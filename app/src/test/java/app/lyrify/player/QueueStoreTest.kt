package app.lyrify.player

import androidx.datastore.core.DataStore
import app.lyrify.library.SongRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.random.Random

/** `queues.json` through DataStore, the `playback.json` file, and PlayerCore reading and saving them. Made-up names only. The text: :shared's QueuesJsonTest. */
class QueueStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val logs = mutableListOf<String>()

    @After
    fun stop() = scope.cancel()

    private fun song(name: String, id: Long? = null) = SongRef("/storage/emulated/0/Music/$name.flac", id)

    private val album = (1..4).map { song("Paper Lantern $it", it.toLong()) }
    private val folderSongs = (1..3).map { song("Rips $it") }
    private val albumSource = QueueSource(SourceKind.ALBUM, "album:lantern", "Paper Lantern")
    private val folderSource = QueueSource(SourceKind.FOLDER, "folder:Music/Rips", "Rips")
    private val picked = QueueSource(SourceKind.PICKED, "picked", "")

    /** A book with a playing queue (shuffled, a Play next song waiting), a saved named queue and a recent one. */
    private fun book(): QueueBook {
        var book = QueueBook().play(album, 1, albumSource, now = 10).book
        book = book.play(folderSongs, 0, folderSource, now = 20).book.place(0, 4_000)
        book = book.keep(book.recent.single()).rename(book.recent.single(), "Sunday chores")
        book = book.play(listOf(song("Loose")), 0, QueueSource(SourceKind.SEARCH, "search", "loose"), now = 30).book
        book = book.resume(book.saved.single(), now = 40).book.toggleShuffle(Random(5))
        return book.playNext(listOf(song("Loose")), picked, now = 50)!!.book.place(1, 75_000)
    }

    @Test
    fun `the place file is written whole, and one that cannot be read is no place`() {
        val file = File(folder.root, "playback.json")
        val places = PlaceFile(file) { logs += it }
        assertNull(places.load())
        assertTrue(places.save(PlaybackPlace("q2", 1, 9_000, Repeat.ALL, at = 3)))
        assertEquals(PlaybackPlace("q2", 1, 9_000, Repeat.ALL, at = 3), places.load())
        assertFalse(File(folder.root, "playback.json.tmp").exists())
        file.writeText("{broken")
        assertNull(places.load())
    }

    // The store

    @Test
    fun `the queues are stored in the file and read back`() = runBlocking {
        val file = File(folder.root, "queues.json")
        val store = queuesStore(file, folder.root, scope, clock = { 7 }) { logs += it }
        val book = book()
        store.updateData { book }
        assertEquals(book.copy(jumps = 0), QueuesJson.decode(file.readText()))
        assertEquals(book, store.data.first())
    }

    @Test
    fun `a file that is not queues is kept aside before the store starts over`() = runBlocking {
        val file = File(folder.root, "queues.json")
        file.writeText("[not queues]")
        val store = queuesStore(file, folder.root, scope, clock = { 1234 }) { logs += it }
        assertEquals(QueueBook(), store.data.first())
        assertEquals("[not queues]", File(folder.root, "queues-corrupt-1234.json").readText())
        assertTrue(logs.none { "Lantern" in it || "/storage" in it })
    }

    // Restoring: the place and the queue's own, the newest wins

    /** The two files in memory, kept across a restart (a new [PlayerCore]) and read as [QueueFiles] reads them. */
    private class Files : QueueStorage {
        var book = QueueBook()
        var place: PlaybackPlace? = null

        /** False: `queues.json` cannot be read yet, as on a busy disk or an iPhone before its first unlock. */
        var reads = true

        /** False: every write of the queues fails, as on a full disk. */
        var writes = true
        var refused = 0

        /** False: a place is not written, and nobody hears so, as [PlaceFile] on a full disk. */
        var places = true

        /** Called as a write is refused, before its answer. */
        var refusing: () -> Unit = {}
        var written = 0
        val landed = mutableListOf<QueueBook>()

        /** A write under way waits for it, as one in its retry wait does. */
        var hold: CompletableDeferred<Unit>? = null

        override suspend fun load(): Pair<QueueBook, Repeat> {
            if (!reads) throw IOException("not now")
            return withPlace(book, place) to (place?.repeat ?: Repeat.OFF)
        }

        override suspend fun saveBook(book: QueueBook): Boolean {
            hold?.await()
            if (!writes) {
                // Refused at once, so a loop here would hang the test: no time passes.
                assertTrue("a refused write is tried without end", ++refused < 1_000)
                refusing()
                return false
            }
            written++
            landed += book
            this.book = book
            return true
        }

        override suspend fun savePlace(place: PlaybackPlace) {
            if (places) this.place = place
        }
    }

    /** What the service does when the player starts song [uid] by itself: the queue follows, and the place is written. */
    private fun PlayerCore.started(uid: Long, now: Long) {
        change { it.at(uid, now) }
        savePlace(uid, 0)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restore's queues are written at once, and say when every write fails, so their note stays`() = runTest {
        val files = Files().apply { writes = false }
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()

        assertFalse(core.writeNow())
        assertEquals(0, files.written)
        files.writes = true
        assertTrue(core.writeNow())
        assertEquals(1, files.written)
        assertEquals(core.book.value, files.book)
    }

    /**
     * A player whose two songs a full disk has just refused for the first time; [late], beside queues that could not be read
     * at the start.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.refused(files: Files, late: Boolean): PlayerCore {
        files.reads = !late
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        advanceTimeBy(1_000)
        files.writes = false
        core.switch(Move.START) { it.play(listOf(song("Paper Lantern"), song("Tide Bell")), 0, picked, now = 1) }
        files.reads = true
        for (tenth in 1..600) if (files.refused == 0) advanceTimeBy(100)
        assertEquals("tries of the songs just played in a minute, late $late", 1, files.refused)
        assertEquals("said to be in the file, late $late", !late, core.stored)
        return core
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queues a full disk refuses are tried again after 10 s, then twice as long each time up to 5 minutes, and at once at a pause`() = runTest {
        for (late in listOf(false, true)) {
            val files = Files()
            val core = refused(files, late)
            val uids = core.book.value.current!!.items.map { it.uid }
            // At 0, 10, 30, 70, 150 and 310 s: the songs play on, and no song's start nor place makes a try.
            repeat(60) { tens ->
                if (tens % 6 == 0) core.started(uids[tens / 6 % 2], currentTime) else core.savePlace(uids[tens / 6 % 2], tens % 6 * 10_000L)
                advanceTimeBy(10_000)
            }
            assertEquals("tries in 10 minutes, late $late", 6, files.refused)
            advanceTimeBy(20_000)
            assertEquals(7, files.refused)

            // In a wait of 5 minutes.
            files.writes = true
            core.flush()
            runCurrent()
            assertEquals("not written at the pause, late $late", core.book.value, files.book)
            assertTrue(core.stored)

            // Then from 10 s anew, and by itself.
            files.writes = false
            core.change { it.rename(it.currentId!!, "Sunday chores") }
            advanceTimeBy(10_001)
            assertEquals(9, files.refused)
            files.writes = true
            advanceTimeBy(20_000)
            assertEquals("not written by itself, late $late", core.book.value, files.book)
            core.flush()
            advanceTimeBy(3_600_000)
            assertEquals("written again though it is in the file", 2, files.written)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `late queues a full disk refused are written by themselves once there is room`() = runTest {
        val files = Files()
        val core = refused(files, late = true)
        files.writes = true
        advanceTimeBy(9_000)
        assertFalse(core.stored)
        assertNull(files.place)
        advanceTimeBy(2_000)
        assertEquals(core.book.value, files.book)
        assertTrue(core.stored)
        assertEquals(core.book.value.currentId, files.place?.queueId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a change of the queues never waits for the next try of ones a full disk refused`() = runTest {
        for (late in listOf(false, true)) {
            val files = Files()
            val core = refused(files, late)
            // In a wait of 5 minutes.
            advanceTimeBy(620_000)
            assertEquals("tries before the change, late $late", 7, files.refused)
            files.writes = true
            core.change { it.rename(it.currentId!!, "Sunday chores") }
            runCurrent()
            assertEquals("late $late", core.book.value, files.book)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a change or a pause just as a full disk refuses the queues is tried at once`() = runTest {
        for ((what, act) in listOf<Pair<String, (PlayerCore) -> Unit>>("a change" to { it.change { book -> book.rename(book.currentId!!, "Sunday chores") } }, "a pause" to { it.flush() })) {
            for (late in listOf(false, true)) {
                val files = Files()
                val core = refused(files, late)
                files.refusing = {
                    files.writes = true
                    act(core)
                }
                // Its second try, by itself.
                advanceTimeBy(10_001)
                assertEquals("$what, late $late", 2, files.refused)
                assertEquals("$what, late $late", core.book.value, files.book)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queues a full disk refuses are logged once, and once more when they are written again`() = runTest {
        val disk = queuesStore(File(folder.root, "queues.json"), folder.root, scope, clock = { 7 }) {}
        var full = true
        val store = object : DataStore<QueueBook> by disk {
            override suspend fun updateData(transform: suspend (t: QueueBook) -> QueueBook): QueueBook = if (full) throw IOException("no space") else disk.updateData(transform)
        }
        val files = QueueFiles(store, PlaceFile(File(folder.root, "playback.json")), StandardTestDispatcher(testScheduler)) { logs += it }
        repeat(3) { assertFalse(files.saveBook(book())) }
        assertEquals(listOf("queues not written: IOException"), logs)
        full = false
        repeat(2) { assertTrue(files.saveBook(book())) }
        assertEquals(listOf("queues not written: IOException", "queues written again"), logs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restore's queues wait for a write already under way, so the older queues never land after them`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        val held = CompletableDeferred<Unit>()
        files.hold = held
        core.edit { it.copy(recent = listOf("q-1")) to Unit }
        runCurrent()
        val before = core.book.value
        files.hold = null
        core.edit { it.copy(recent = listOf("q-2")) to Unit }
        val written = async { core.writeNow() }
        runCurrent()
        held.complete(Unit)
        runCurrent()

        assertTrue(written.await())
        assertEquals(listOf(before, core.book.value), files.landed.take(2))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queues changed while their write waits for the lock are written as they are by then, once`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        val start = core.book.value
        val held = CompletableDeferred<Unit>()
        files.hold = held
        val written = async { core.writeNow() }
        runCurrent()
        core.edit { it.copy(recent = listOf("q-1")) to Unit }
        runCurrent()
        core.edit { it.copy(recent = listOf("q-2")) to Unit }
        files.hold = null
        held.complete(Unit)
        runCurrent()

        assertTrue(written.await())
        assertEquals(listOf(start, core.book.value), files.landed)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restore's or an import's queues are refused while queues json could not be read, and change nothing`() = runTest {
        val files = Files().apply { reads = false }
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()

        assertFalse(core.changeNow(3, StandardTestDispatcher(testScheduler)) { it.copy(recent = listOf("q-1")) })
        assertEquals(QueueBook(), core.book.value)
        assertEquals(0, files.written)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restore's or an import's queues that could not be written are taken back, so they are not kept unreported`() = runTest {
        val files = Files().apply { writes = false }
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        val before = core.book.value

        assertFalse(core.changeNow(3, StandardTestDispatcher(testScheduler)) { it.copy(recent = listOf("q-1")) })
        assertEquals(before, core.book.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restore's or an import's queues count only once they are in the file`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        val held = CompletableDeferred<Unit>()
        files.hold = held

        val changed = async { core.changeNow(3, StandardTestDispatcher(testScheduler)) { it.copy(recent = listOf("q-1")) } }
        runCurrent()
        assertFalse(changed.isCompleted)
        files.hold = null
        held.complete(Unit)
        runCurrent()

        assertTrue(changed.await())
        assertEquals(listOf("q-1"), files.book.recent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restore's merge is worked out off the main thread, and again when the queues changed meanwhile`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        var merges = 0

        val changed = core.changeNow(3, StandardTestDispatcher(testScheduler)) { book ->
            // The user saves a queue while the first merge is worked out.
            if (++merges == 1) core.edit { it.copy(saved = listOf("q-9")) to Unit }
            book.copy(recent = listOf("q-1"))
        }

        assertTrue(changed)
        assertEquals(2, merges)
        assertEquals(listOf("q-9") to listOf("q-1"), core.book.value.saved to core.book.value.recent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.restart(files: Files): QueueBook {
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        return core.book.value
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restart after the song changed opens on that song from its start, even when its place was not written`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(album, 0, albumSource, currentTime) }
        runCurrent()
        val (first, second) = core.book.value.current!!.items.map { it.uid }
        advanceTimeBy(10_000)
        core.savePlace(first, 10_000)
        runCurrent()
        advanceTimeBy(5_000)
        // The player moved on; the place it would write next never came (the app was killed).
        core.change { it.at(second, currentTime) }
        runCurrent()

        val book = restart(files)
        assertEquals(second, book.current!!.current!!.uid)
        assertEquals(0L, book.current!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restart opens where the last place written says, the song and the position together`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(album, 0, albumSource, currentTime) }
        runCurrent()
        val (_, second) = core.book.value.current!!.items.map { it.uid }
        advanceTimeBy(3_000)
        core.started(second, currentTime)
        advanceTimeBy(10_000)
        core.savePlace(second, 10_000)
        runCurrent()

        val book = restart(files)
        assertEquals(second, book.current!!.current!!.uid)
        assertEquals(10_000L, book.current!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restart after the queue ended opens at its first song, from the start`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(album, 3, albumSource, currentTime) }
        runCurrent()
        val uids = core.book.value.current!!.items.map { it.uid }
        advanceTimeBy(10_000)
        core.savePlace(uids.last(), 170_000)
        runCurrent()
        // The last song ended: the player waits at the first song, paused.
        advanceTimeBy(4_000)
        core.started(uids.first(), currentTime)
        runCurrent()

        val book = restart(files)
        assertEquals(0, book.current!!.index)
        assertEquals(0L, book.current!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a restart after a switch before the first save opens the new queue, and the old one keeps its place`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(album, 0, albumSource, currentTime) }
        runCurrent()
        val albumId = core.book.value.currentId!!
        val third = core.book.value.current!!.items[2].uid
        advanceTimeBy(10_000)
        core.savePlace(third, 50_000)
        runCurrent()
        advanceTimeBy(2_000)
        core.switch { it.play(folderSongs, 1, folderSource, currentTime) }
        runCurrent()

        val book = restart(files)
        assertEquals(1, book.current!!.index)
        assertEquals(0L, book.current!!.positionMs)
        assertEquals(2, book.queue(albumId)!!.index)
        assertEquals(50_000L, book.queue(albumId)!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the service's last place is written before it returns`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(album, 0, albumSource, currentTime) }
        runCurrent()
        val first = core.book.value.current!!.items[0].uid
        advanceTimeBy(4_000)
        core.savePlaceNow(first, 4_000)
        assertEquals(PlaybackPlace(core.book.value.currentId, first, 4_000, Repeat.OFF, at = 4_000), files.place)
        assertEquals("where a service started again in this process goes on", 4_000L, core.book.value.current!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the service's last place holds in this process and in the queues' file when its own file is not written`() = runTest {
        val files = Files().apply { places = false }
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(album, 0, albumSource, currentTime) }
        runCurrent()
        advanceTimeBy(4_000)
        core.savePlaceNow(core.book.value.current!!.items[0].uid, 4_000)
        core.flush()
        runCurrent()

        assertNull(files.place)
        assertEquals("where a service started again in this process goes on", 4_000L, core.book.value.current!!.positionMs)
        assertEquals("where a cold start goes on", 4_000L, restart(files).current!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a queue left keeps the player's place at the switch, before any save`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(album, 0, albumSource, currentTime) }
        runCurrent()
        val albumId = core.book.value.currentId!!
        val third = core.book.value.current!!.items[2].uid
        core.follow { PlayerAt(third, 31_000) }
        advanceTimeBy(4_000)
        core.switch { it.play(folderSongs, 1, folderSource, currentTime) }
        runCurrent()

        assertEquals(2, core.book.value.queue(albumId)!!.index)
        assertEquals(31_000L, core.book.value.queue(albumId)!!.positionMs)
        // Until the player loads the new queue it still holds the album's song: the new queue's place stays.
        core.change { it.rename(albumId, "Kept") }
        runCurrent()
        assertEquals(1, core.book.value.current!!.index)
        assertEquals(0L, core.book.value.current!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Repeat set writes the player's own place, not the queue's last save`() = runTest {
        val files = Files()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime })
        runCurrent()
        core.switch { it.play(album, 0, albumSource, currentTime) }
        runCurrent()
        val third = core.book.value.current!!.items[2].uid
        core.follow { PlayerAt(third, 31_000) }
        advanceTimeBy(4_000)
        core.setRepeat(Repeat.ALL)
        runCurrent()

        assertEquals(PlaybackPlace(core.book.value.currentId, third, 31_000, Repeat.ALL, at = 4_000), files.place)
    }

    // A cold start: the player screen opens before the queues are read

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `on a cold start the player stays open until the queues have loaded, and closes only when they load empty`() = runTest {
        for (stored in listOf(QueueBook().play(listOf(album[0]), 0, albumSource, now = 1).book, QueueBook())) {
            val read = CompletableDeferred<Unit>()
            val files = object : QueueStorage {
                override suspend fun load(): Pair<QueueBook, Repeat> = read.await().let { stored to Repeat.OFF }

                override suspend fun saveBook(book: QueueBook): Boolean = true

                override suspend fun savePlace(place: PlaybackPlace) = Unit
            }
            val core = PlayerCore(files, backgroundScope, wall = { currentTime })
            val closes = backgroundScope.async { core.awaitNothingLoaded() }
            runCurrent()
            assertFalse("closed while the queues were read", closes.isCompleted)

            read.complete(Unit)
            runCurrent()
            assertEquals(stored.current == null, closes.isCompleted)
            if (stored.current == null) continue

            // Its one song removed later: nothing is loaded now, and the player closes.
            core.change { it.remove(it.currentId!!, it.current!!.items.single().uid)!!.book }
            runCurrent()
            assertTrue(closes.isCompleted)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queues that cannot be read close the player, are logged without names, and their file is left as it was`() = runTest {
        var saved = 0
        var loads = 0
        val files = object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> {
                loads++
                throw IllegalStateException("a book this version can't read")
            }

            override suspend fun saveBook(book: QueueBook): Boolean {
                saved++
                return true
            }

            override suspend fun savePlace(place: PlaybackPlace) = Unit
        }
        val logs = mutableListOf<String>()
        val quiet = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job) + CoroutineExceptionHandler { _, _ -> })
        val core = PlayerCore(files, quiet, wall = { currentTime }, log = { logs += it })
        val closes = backgroundScope.async { core.awaitNothingLoaded() }
        runCurrent()

        assertTrue("the player waits for ever", closes.isCompleted)
        assertEquals(QueueBook(), core.book.value)
        assertEquals(listOf("queues not read: IllegalStateException"), logs)

        // Playing something now never writes over the file that could not be read.
        core.switch { it.play(album, 0, albumSource, currentTime) }
        advanceTimeBy(100_000)
        assertEquals(0, saved)
        assertEquals("nor is it read again", 1, loads)
    }

    @Test
    fun `queues whose read a busy disk fails once are read again, and the run keeps them`() = runTest {
        var reads = 0
        val files = object : QueueStorage {
            override suspend fun load(): Pair<QueueBook, Repeat> = if (reads++ == 0) throw IOException("busy") else book() to Repeat.ALL

            override suspend fun saveBook(book: QueueBook): Boolean = true

            override suspend fun savePlace(place: PlaybackPlace) = Unit
        }
        val logs = mutableListOf<String>()
        val core = PlayerCore(files, backgroundScope, wall = { currentTime }, log = { logs += it })
        core.ready.first { it }

        assertTrue(core.stored)
        assertEquals(book(), core.book.value)
        assertEquals(Repeat.ALL, core.repeat.value)
        assertEquals(emptyList<String>(), logs)
    }

    /** `queues.json` on disk whose reads fail while [fails], as a busy or failing disk's do; the writes after it reach the file. */
    private class FailingRead(private val disk: DataStore<QueueBook>) : DataStore<QueueBook> by disk {
        var fails = true
        var writes = 0
        override val data: Flow<QueueBook> = flow {
            if (fails) throw IOException("read failed")
            emitAll(disk.data)
        }

        override suspend fun updateData(transform: suspend (t: QueueBook) -> QueueBook): QueueBook {
            writes++
            return disk.updateData(transform)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queues json that fails to read is never written over, whatever plays, Repeat or a pause`() = runTest {
        val file = File(folder.root, "queues.json")
        val stored = book()
        val disk = FailingRead(queuesStore(file, folder.root, scope, clock = { 7 }) {}.also { it.updateData { stored } })
        val before = file.readText()
        val places = File(folder.root, "playback.json")
        val core = PlayerCore(QueueFiles(disk, PlaceFile(places), StandardTestDispatcher(testScheduler)) { logs += it }, backgroundScope, wall = { currentTime }, log = { logs += it })
        // Its read tried again first.
        core.ready.first { it }

        core.switch { it.play(album, 0, albumSource, currentTime) }
        runCurrent()
        core.setRepeat(Repeat.ALL)
        core.savePlace(core.book.value.current!!.items[0].uid, 4_000)
        // The service ends: the place is in the queues in memory, and in no file.
        core.savePlaceNow(core.book.value.current!!.items[0].uid, 5_000)
        assertEquals(5_000L, core.book.value.current!!.positionMs)
        core.flush()
        advanceTimeBy(20_000)
        runCurrent()

        assertEquals(0, disk.writes)
        assertEquals(before, file.readText())
        assertFalse(places.exists())
        assertEquals(listOf("queues not read: IOException"), logs)
    }

    /** The songs of each queue, by its name or source. */
    private fun QueueBook.songs() = queues.map { queue -> (queue.name ?: queue.source.name) to queue.items.map { it.song } }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queues json that can be read only after the start is read by itself then, and what plays meanwhile plays on with it`() = runTest {
        val file = File(folder.root, "queues.json")
        val stored = book()
        val disk = FailingRead(queuesStore(file, folder.root, backgroundScope, clock = { 7 }) {}.also { it.updateData { stored } })
        val places = PlaceFile(File(folder.root, "playback.json"))
        places.save(PlaybackPlace(stored.currentId, stored.current!!.items[2].uid, 90_000, Repeat.ALL, at = 60))
        val core = PlayerCore(QueueFiles(disk, places, StandardTestDispatcher(testScheduler)) { logs += it }, backgroundScope, wall = { 1_000 + currentTime }, log = { logs += it })
        core.ready.first { it }
        core.switch { it.play(folderSongs, 0, folderSource, 1_000) }
        val made = core.book.value
        core.follow { PlayerAt(made.current!!.items[0].uid, 4_000) }
        val told = core.read.stateIn(backgroundScope)
        assertNull("not read: none of its songs is known", told.value)

        disk.fails = false
        advanceTimeBy(31_000)
        assertEquals("told once they are", core.book.value, told.value)

        val book = core.book.value
        assertTrue(core.stored)
        assertEquals("the player would load it again", made.current!!.id to made.current!!.items, book.current!!.id to book.current!!.items)
        assertEquals(made.jumps, book.jumps)
        assertEquals((made.songs() + stored.songs()).toSet(), book.songs().toSet())
        assertEquals(book.queues.sumOf { it.items.size }, book.queues.flatMap { queue -> queue.items.map { it.uid } }.toSet().size)
        assertEquals(book.queues.size, book.queues.map { it.id }.toSet().size)
        val chores = book.queue(book.saved.single())!!
        assertEquals(stored.current!!.items[2].song to 90_000L, chores.current!!.song to chores.positionMs)
        assertEquals(stored.current!!.unshuffled!!.map { uid -> stored.current!!.items.first { it.uid == uid }.song }, chores.unshuffled!!.map { uid -> chores.items.first { it.uid == uid }.song })
        assertEquals(stored.recent.size, book.recent.size)

        // The next run has them all, the song playing at its place and Repeat as it was kept.
        assertEquals(book.copy(jumps = 0), QueuesJson.decode(file.readText()))
        val place = places.load()
        assertEquals(PlaybackPlace(made.currentId, made.current!!.items[0].uid, 4_000, Repeat.ALL, place!!.at), place)
        assertEquals(listOf("queues not read: IOException"), logs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queues read only later are back as they were kept when nothing was made meanwhile, and are stored from then on`() = runTest {
        val files = Files().apply {
            book = book()
            place = PlaybackPlace(book.currentId, book.current!!.items[2].uid, 90_000, Repeat.ALL, at = 60)
            reads = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(100_000)
        assertEquals(QueueBook(), core.book.value)
        // As the sweep of opened copies looks, at once.
        val swept = backgroundScope.async(Dispatchers.Unconfined) { core.awaitStored().let { core.book.value } }

        files.reads = true
        advanceTimeBy(31_000)
        val kept = withPlace(book(), PlaybackPlace(book().currentId, book().current!!.items[2].uid, 90_000, at = 60))
        assertEquals(kept, core.book.value)
        assertTrue("never said to be stored", swept.isCompleted)
        assertEquals("said to be stored with the book of before", kept, swept.await())
        assertEquals(Repeat.ALL, core.repeat.value)

        core.switch { it.play(folderSongs, 0, folderSource, currentTime) }
        runCurrent()
        assertEquals(core.book.value, files.book)
        assertTrue(core.changeNow(3, StandardTestDispatcher(testScheduler)) { it.copy(pinned = it.saved) })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a queue started while the late queues are written is kept with them, and no place is told before they are`() = runTest {
        val files = Files().apply {
            book = book()
            reads = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.setRepeat(Repeat.ONE)
        core.switch { it.play(album, 0, albumSource, 1_000) }
        files.hold = CompletableDeferred()
        files.reads = true
        advanceTimeBy(31_000)
        core.switch { it.play(folderSongs, 0, folderSource, 1_000 + currentTime) }
        val made = core.book.value
        core.savePlace(made.current!!.items[0].uid, 4_000)
        runCurrent()
        assertFalse("nothing is being written", core.stored)
        assertNull(files.place)

        files.hold!!.complete(Unit)
        runCurrent()
        assertEquals(made.currentId to made.current!!.items, core.book.value.currentId to core.book.value.current!!.items)
        assertEquals((made.songs() + book().songs()).toSet(), core.book.value.songs().toSet())
        assertEquals(core.book.value, files.book)
        assertEquals(Repeat.ONE, core.repeat.value)
        assertEquals(made.currentId to Repeat.ONE, files.place?.queueId to files.place?.repeat)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `late queues beside one started meanwhile keep their pins and their order before Shuffle`() = runTest {
        val kept = book().run { pin(recent.first()) }
        val files = Files().apply {
            book = kept
            reads = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.switch { it.play(folderSongs, 0, folderSource, 1_000) }
        files.reads = true
        advanceTimeBy(31_000)

        val pinned = core.book.value.pinned.map { id -> core.book.value.queue(id)!!.items.map { it.song } }
        assertEquals(listOf(kept.queue(kept.pinned.single())!!.items.map { it.song }), pinned)
        val chores = core.book.value.queues.single { it.name == "Sunday chores" }
        val (before, now) = listOf(kept.current!!, chores).map { queue -> queue.unshuffled!!.map { uid -> queue.items.find { it.uid == uid }?.song } }
        assertEquals(before, now)
        core.switch { it.resume(chores.id, currentTime) }
        core.change { it.toggleShuffle(Random(1)) }
        assertEquals(kept.toggleShuffle(Random(1)).current!!.items.map { it.song }, core.book.value.current!!.items.map { it.song })
        runCurrent()
        assertEquals(core.book.value, files.book)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `late queues are shown on a full disk too, their place is told, and the next change writes them`() = runTest {
        val files = Files().apply {
            book = book()
            reads = false
            writes = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        files.reads = true
        advanceTimeBy(31_000)
        assertEquals(book().songs(), core.book.value.songs())
        assertTrue(core.stored)
        assertEquals(book().currentId, files.place?.queueId)

        files.writes = true
        core.switch { it.play(folderSongs, 0, folderSource, currentTime) }
        runCurrent()
        assertEquals(core.book.value, files.book)
        assertEquals(book().queues.size + 1, files.book.queues.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a queue deleted before the late queues are read comes back by its Undo, under ids of its own`() = runTest {
        val files = Files().apply {
            book = book()
            reads = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.switch { it.newQueue("Ferry", folderSongs, picked, 1_000) }
        val deleted = core.edit { book -> book.deleted(book.saved.single())!!.let { it.book to it } }!!
        files.reads = true
        advanceTimeBy(31_000)
        assertEquals(book().songs(), core.book.value.songs())

        core.change { it.undelete(deleted) }
        assertEquals("the Undo did nothing", "Ferry" to folderSongs, core.book.value.queues.single { it.id == deleted.queue.id }.let { queue -> queue.name to queue.items.map { it.song } })
        core.switch { it.play(album, 0, albumSource, currentTime) }
        val uids = core.book.value.queues.flatMap { queue -> queue.items.map { it.uid } }
        assertEquals(uids.distinct(), uids)
        assertEquals(core.book.value.queues.map { it.id }.distinct(), core.book.value.queues.map { it.id })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `late queues that cannot be written with what plays are shown with it, and the next change writes them all`() = runTest {
        val files = Files().apply {
            book = book()
            reads = false
            writes = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.switch { it.play(folderSongs, 0, folderSource, 1_000) }
        val made = core.book.value
        files.reads = true
        advanceTimeBy(100_000)
        core.savePlace(made.current!!.items[0].uid, 4_000)
        runCurrent()

        assertEquals(made.current!!.id to made.current!!.items, core.book.value.current!!.id to core.book.value.current!!.items)
        assertEquals((made.songs() + book().songs()).toSet(), core.book.value.songs().toSet())
        // The file has the queues of before under their old ids: no place may name one of the new.
        assertFalse(core.stored)
        assertEquals(book(), files.book)
        assertNull(files.place)
        core.change { it.rename(it.saved.single(), "Harbour") }
        advanceTimeBy(10_000)
        assertEquals(book(), files.book)
        assertNull(files.place)

        files.writes = true
        core.change { it.rename(it.saved.single(), "Harbour walk") }
        runCurrent()
        assertEquals(core.book.value, files.book)
        assertEquals("Harbour walk", files.book.queue(files.book.saved.single())!!.name)
        assertTrue(core.stored)
        assertEquals(made.currentId, files.place?.queueId)
        core.change { it.rename(it.saved.single(), "Harbour at night") }
        advanceTimeBy(10_000)
        assertEquals(core.book.value, files.book)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a queue left while the late queues cannot be written goes to Recent where the player was`() = runTest {
        val files = Files().apply {
            book = book()
            reads = false
            writes = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.switch { it.play(folderSongs, 0, folderSource, 1_000) }
        files.reads = true
        advanceTimeBy(31_000)
        core.switch { it.resume(it.saved.single(), 1_000 + currentTime) }
        val left = core.book.value.current!!
        core.savePlace(left.current!!.uid, 55_000)
        assertEquals(55_000L, core.place.value?.positionMs)
        core.switch { it.play(album, 0, albumSource, 1_000 + currentTime) }
        runCurrent()
        assertEquals(55_000L, core.book.value.queue(left.id)!!.positionMs)
        assertNull(files.place)

        files.writes = true
        core.change { it.rename(it.saved.single(), "Harbour") }
        runCurrent()
        assertEquals(55_000L, files.book.queue(left.id)!!.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a place said before the late queues came stays with its own queue, never with the kept one of the same id`() = runTest {
        val files = Files().apply {
            book = book()
            reads = false
            writes = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.switch { it.play(folderSongs, 0, folderSource, 1_000) }
        val made = core.book.value.current!!
        assertTrue("both books count from 1", book().queue(made.id)!!.items.any { it.uid == made.current!!.uid })
        // The service's last word: it ends, paused, before the queues can be read.
        core.savePlaceNow(made.current!!.uid, 55_000)
        assertEquals("where a service started again before then goes on", 55_000L, core.book.value.current!!.positionMs)
        files.reads = true
        advanceTimeBy(31_000)
        core.change { it.rename(it.saved.single(), "Harbour") }

        assertEquals(55_000L, core.book.value.queue(made.id)!!.positionMs)
        fun QueueBook.places() = queues.map { queue -> Triple(queue.items.map { it.song }, queue.index, queue.positionMs) }.toSet()
        assertEquals(book().places(), core.book.value.copy(queues = core.book.value.queues.filter { it.id != made.id }).places())
        files.writes = true
        core.change { it.rename(it.saved.single(), "Harbour walk") }
        runCurrent()
        assertEquals(core.book.value, files.book)
        assertEquals(made.id to 55_000L, files.place?.queueId to files.place?.positionMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a list started while the late queues are tried again is in the file before a place names it`() = runTest {
        val files = Files().apply {
            book = book()
            reads = false
            writes = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.switch { it.play(folderSongs, 0, folderSource, 1_000) }
        files.reads = true
        advanceTimeBy(31_000)

        val again = CompletableDeferred<Unit>()
        files.writes = true
        files.hold = again
        core.savePlace(core.book.value.current!!.current!!.uid, 4_000)
        core.flush()
        runCurrent()
        core.switch { it.play(album, 0, albumSource, 1_000 + currentTime) }
        val next = CompletableDeferred<Unit>()
        files.hold = next
        again.complete(Unit)
        runCurrent()
        assertFalse("the list just started is not in the file", core.stored)
        assertNull(files.place)

        next.complete(Unit)
        runCurrent()
        assertTrue(core.stored)
        assertEquals(core.book.value, files.book)
        assertEquals(core.book.value.currentId, files.place?.queueId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `late queues that cannot be written are shown with their Repeat, and one turned off then stays off`() = runTest {
        val kept = PlaybackPlace(book().currentId, book().current!!.items[2].uid, 90_000, Repeat.ALL, at = 60)
        val files = Files().apply {
            book = book()
            place = kept
            reads = false
            writes = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.switch { it.play(folderSongs, 0, folderSource, 1_000) }
        files.reads = true
        advanceTimeBy(31_000)
        assertFalse(core.stored)
        assertEquals(Repeat.ALL, core.repeat.value)
        core.setRepeat(Repeat.OFF)
        runCurrent()
        assertEquals(kept, files.place)

        files.writes = true
        core.change { it.rename(it.saved.single(), "Harbour") }
        runCurrent()
        assertEquals(Repeat.OFF, core.repeat.value)
        assertEquals(core.book.value.currentId to Repeat.OFF, files.place?.queueId to files.place?.repeat)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `late queues bring no second copy of a live Camp's queue and theirs only when this run made none`() = runTest {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val kept = book().play(folderSongs, 0, camp, 100).book
        for (followed in listOf(true, false)) {
            val files = Files().apply {
                book = kept
                reads = false
            }
            val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime }, copy = { it.from(camp) })
            advanceTimeBy(1_000)
            if (followed) core.campWrite { it.play(folderSongs.take(1), 0, camp, currentTime) } else core.switch { it.play(folderSongs, 0, folderSource, currentTime) }
            val made = core.book.value.current!!
            files.reads = true
            advanceTimeBy(31_000)

            val book = core.book.value
            assertEquals(made.id to made.items, book.currentId to book.current!!.items)
            assertEquals(listOf(if (followed) made.items.map { it.song } else folderSongs), book.queues.filter { it.from(camp) }.map { queue -> queue.items.map { it.song } })
            assertEquals(book().queues.size + if (followed) 1 else 2, book.queues.size)
            assertEquals(book, files.book)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the kept queue playing is the one playing again when only a waiting queue was made meanwhile`() = runTest {
        val files = Files().apply {
            book = book()
            reads = false
        }
        val core = PlayerCore(files, backgroundScope, wall = { 1_000 + currentTime })
        advanceTimeBy(1_000)
        core.switch { it.newQueue("Ferry", folderSongs, picked, 1_000) }
        files.reads = true
        advanceTimeBy(31_000)

        val book = core.book.value
        assertEquals(book().current!!.items.map { it.song }, book.current?.items?.map { it.song })
        assertEquals(listOf("Ferry", "Sunday chores"), book.saved.map { book.queue(it)!!.name })
    }
}

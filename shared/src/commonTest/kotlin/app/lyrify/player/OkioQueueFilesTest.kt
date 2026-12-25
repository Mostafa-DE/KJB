package app.lyrify.player

import app.lyrify.data.Retry
import app.lyrify.library.SongRef
import app.lyrify.syncFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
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

    private fun queues(backupDir: Path = folder, fileSystem: FileSystem = files, scope: CoroutineScope = this.scope, io: CoroutineDispatcher = Dispatchers.Default, sync: (Path) -> Unit = ::syncFile) = OkioQueueFiles(fileSystem, queuesFile, placeFile, backupDir, scope, io, clock = { 1_800_000_000_000L }, sync) { line -> log.update { it + line } }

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
        // [book] and [place] as Android's QueuesSerializer and PlaceFile encode them, pinned as text on 2026-12-21.
        write(queuesFile, ANDROID_QUEUES)
        write(placeFile, """{"queueId":"q1","uid":4,"positionMs":9000,"repeat":"ALL","at":60}""")
        val queues = queues()
        assertEquals(withPlace(book.copy(jumps = 0), place) to Repeat.ALL, queues.load())
        assertEquals(ANDROID_QUEUES, read(queuesFile))

        // Written back as Android writes them: the same text, and the place whole with nothing left aside.
        val next = book.place(0, 1_000)
        assertTrue(queues.saveBook(next))
        assertEquals(QueuesJson.encode(next), read(queuesFile))
        queues.savePlace(place.copy(positionMs = 12_000))
        assertEquals(PlaybackJson.encode(place.copy(positionMs = 12_000)), read(placeFile))
        assertEquals(setOf("datastore", "playback.json"), names())
        assertEquals(emptyList(), logged)
    }

    /** What catches a sync at DataStore's flush: the file is not whole yet then. */
    @Test
    fun `each write of queues_json is on storage before it takes the old one's place`() = runBlocking {
        val did = MutableStateFlow<List<String>>(emptyList())
        val moves = object : ForwardingFileSystem(files) {
            override fun atomicMove(source: Path, target: Path) {
                did.update { it + "move ${source.name} ${target.name}" }
                super.atomicMove(source, target)
            }
        }
        val store = queues(fileSystem = moves, sync = { path -> did.update { it + "sync ${path.name} ${files.read(path) { readUtf8() }}" } })
        assertTrue(store.saveBook(book()))
        assertEquals(listOf("sync queues.json.tmp ${QueuesJson.encode(book())}", "move queues.json.tmp queues.json"), did.value)
    }

    /** DataStore's memory is what the second load() reads. */
    @Test
    fun `a write of queues_json that cannot be put on storage is a failed one and the file and the queues before stay`() = runBlocking {
        write(queuesFile, ANDROID_QUEUES)
        val tries = MutableStateFlow(0)
        val store = queues(sync = {
            tries.update { it + 1 }
            throw IOException("not synced")
        })
        val before = store.load()
        assertFalse(store.saveBook(QueueBook()))
        assertEquals(before, store.load())
        assertEquals(4, tries.value)
        assertEquals(listOf("queues not written: IOException"), logged)
        assertEquals(ANDROID_QUEUES, files.read(queuesFile) { readUtf8() })
        assertEquals(listOf("queues.json"), files.list(checkNotNull(queuesFile.parent)).map { it.name })
    }

    @Test
    fun `a place file that is not JSON is no place and the queues open at their own places`() = runBlocking {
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

    @Test
    fun `a queues file that cannot be written gives false and never throws and is logged once and once more when it is written again`() = runBlocking {
        write(folder / "datastore", "a file where the folder should be")
        val queues = queues()
        repeat(2) { assertFalse(queues.saveBook(book())) }
        assertTrue(logged.single().startsWith("queues not written: "))
        files.delete(folder / "datastore")
        repeat(2) { assertTrue(queues.saveBook(book())) }
        assertEquals(listOf("queues written again"), logged.drop(1))
    }

    @Test
    fun `two places written at once land whole as one or the other with nothing aside`() = runBlocking {
        val queues = queues()
        val one = PlaybackPlace("q1", 2, 9_000, Repeat.ONE, at = 3)
        val other = PlaybackPlace("q2", 5, 61_000, Repeat.ALL, at = 4)
        repeat(300) {
            listOf(one, other).map { scope.async { queues.savePlace(it) } }.awaitAll()
            assertTrue(read(placeFile) in setOf(PlaybackJson.encode(one), PlaybackJson.encode(other)))
            assertEquals(setOf("playback.json"), names())
        }
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a queues file kept aside on a full disk stays as it is and the read fails`() = runBlocking {
        write(queuesFile, "[not queues]")
        // The note cannot be made where it goes.
        files.createDirectory(folder / "queues-started-over")
        assertIs<IOException>(runCatching { queues().load() }.exceptionOrNull())
        assertContentEquals("[not queues]".encodeToByteArray(), files.read(queuesFile) { readByteArray() })
        assertEquals(setOf("datastore", "queues-started-over"), names())
    }

    @Test
    fun `an unreadable queues file that cannot be started over at first is tried again and then the queues start over`() = runBlocking {
        write(queuesFile, "[not queues]")
        val syncs = MutableStateFlow(0)
        val store = queues(sync = { if (syncs.getAndUpdate { it + 1 } == 0) throw IOException("not synced") })
        val main = Dispatchers.Default.limitedParallelism(1)
        val core = PlayerCore(store, CoroutineScope(scope.coroutineContext + main), wall = { 70 }, log = { line -> log.update { it + line } })
        assertNotNull(withTimeoutOrNull(10_000) { core.ready.first { it } }, "the queues were never read: $logged")
        assertTrue(core.stored, "$logged")
        assertEquals(2, syncs.value)
        assertEquals(QueuesJson.encode(QueueBook()), read(queuesFile))
    }

    @Test
    fun `a longer place file left aside by a crash is written over whole`() = runBlocking {
        write(folder / "playback.json.tmp", "x".repeat(5_000))
        val place = PlaybackPlace("q1", 2, 9_000, Repeat.ONE, at = 3)
        queues().savePlace(place)
        assertEquals(PlaybackJson.encode(place), read(placeFile))
        assertEquals(setOf("playback.json"), names())
    }

    @Test
    fun `a queues file kept aside makes its backup folder when there is none`() = runBlocking {
        write(queuesFile, "[not queues]")
        val aside = folder / "aside"
        assertEquals(QueueBook() to Repeat.OFF, runCatching { queues(backupDir = aside).load() }.getOrNull())
        assertEquals(setOf("queues-started-over", "queues-corrupt-1800000000000.json"), files.listOrNull(aside).orEmpty().map { it.name }.toSet())
    }

    @Test
    fun `a folder where the place file goes is no place as on Android`() = runBlocking {
        val book = book()
        write(queuesFile, QueuesJson.encode(book))
        files.createDirectories(placeFile)
        assertEquals(book.copy(jumps = 0) to Repeat.OFF, queues().load())
        assertEquals(emptyList(), logged)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queues a phone refuses before its first unlock are back by themselves after it and their file is as it was`() = runTest {
        val book = book()
        write(queuesFile, ANDROID_QUEUES)
        var locked = true
        val refusing = object : ForwardingFileSystem(files) {
            override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)
        }
        val core = PlayerCore(queues(fileSystem = refusing, scope = backgroundScope, io = StandardTestDispatcher(testScheduler)), backgroundScope, wall = { 70 })
        advanceTimeBy(3_600_000)
        assertEquals(QueueBook(), core.book.value)

        locked = false
        advanceTimeBy(31_000)
        assertEquals(book.copy(jumps = 0), core.book.value)
        assertTrue(core.stored)
        assertEquals(ANDROID_QUEUES, read(queuesFile))
        assertEquals(emptyList(), logged)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `late queues a full disk refused are written with the place once the same song is paused after there is room`() = runTest {
        write(queuesFile, ANDROID_QUEUES)
        var locked = true
        var room = false
        var tries = 0
        val disk = object : ForwardingFileSystem(files) {
            override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)

            override fun atomicMove(source: Path, target: Path) {
                if (target.name == queuesFile.name) tries++
                if (!room) throw IOException("no space")
                super.atomicMove(source, target)
            }
        }
        val io = StandardTestDispatcher(testScheduler)
        val run = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext.job))
        val core = PlayerCore(queues(fileSystem = disk, scope = run, io = io), run, wall = { 1_000 + testScheduler.currentTime })
        advanceTimeBy(60_000)
        core.switch { it.play(listOf(song("Loose Thread")), 0, QueueSource(SourceKind.PICKED, "picked", ""), 1_000 + testScheduler.currentTime) }
        val made = checkNotNull(core.book.value.current)
        val playing = checkNotNull(made.current)
        locked = false
        advanceTimeBy(60_000)
        assertEquals(book().queues.size + 1, core.book.value.queues.size, "not shown")
        assertFalse(core.stored)

        // Bounded: one try for each place said, none by itself.
        val once = 1 + Retry.LEDGER_RETRIES
        advanceTimeBy(3_600_000)
        assertEquals(once, tries, "tried with nothing said")
        core.savePlace(playing.uid, 10_000)
        // Not an hour: each try is a real write.
        advanceTimeBy(60_000)
        assertEquals(2 * once, tries, "not tried once as the place was said")
        assertEquals(ANDROID_QUEUES, read(queuesFile))
        assertFalse(files.exists(placeFile))

        room = true
        core.savePlace(playing.uid, 55_000)
        advanceTimeBy(1_000)
        assertTrue(core.stored, "never written")
        // Killed.
        run.cancel()
        advanceTimeBy(1_000)
        val next = PlayerCore(queues(scope = backgroundScope, io = io), backgroundScope, wall = { 0 })
        advanceTimeBy(1_000)
        assertEquals(core.book.value.queues.map { it.items }, next.book.value.queues.map { it.items })
        assertEquals(Triple(made.id, playing, 55_000L), next.book.value.current?.let { Triple(it.id, it.current, it.positionMs) })
    }

    @Test
    fun `a place said at once while one is on its way returns on a one thread main`() = runBlocking {
        val main = Dispatchers.Default.limitedParallelism(1)
        val core = PlayerCore(queues(), CoroutineScope(scope.coroutineContext + main), wall = { 70 })
        core.ready.first { it }
        val done = CompletableDeferred<Unit>()
        // As on the iPhone's main thread: a launched write starts and leaves for io, then the session's end writes at once.
        scope.launch(main) {
            core.savePlace(2, 1_000)
            yield()
            core.savePlaceNow(3, 2_000)
            done.complete(Unit)
        }
        assertNotNull(withTimeoutOrNull(5_000) { done.await() }, "savePlaceNow still blocked")
        assertEquals(PlaybackJson.encode(PlaybackPlace(null, 3, 2_000, Repeat.OFF, at = 70)), read(placeFile))
    }

    @Test
    fun `a place file the phone cannot read is no place and is logged`() = runBlocking {
        val book = book()
        write(queuesFile, QueuesJson.encode(book))
        write(placeFile, PlaybackJson.encode(PlaybackPlace("q1", 2, 9_000, Repeat.ONE, at = 3)))
        val refusing = object : ForwardingFileSystem(files) {
            override fun source(file: Path): Source = if (file == placeFile) throw IOException("denied") else super.source(file)
        }
        assertEquals(book.copy(jumps = 0) to Repeat.OFF, queues(fileSystem = refusing).load())
        assertEquals(listOf("playback place not readable (IOException)"), logged)
    }

    private companion object {
        const val ANDROID_QUEUES: String = """{"schemaVersion":1,"current":"q1","recent":["q2"],"saved":[],"nextId":3,"nextUid":8,"queues":[""" +
            """{"id":"q1","source":{"kind":"ALBUM","key":"album:lantern","name":"Paper Lantern"},"index":1,"positionMs":75000,"updatedAt":40,"startedAt":10,"unshuffled":[2,3,4,1],"items":[{"uid":2,"path":"/storage/emulated/0/Music/Paper Lantern 2.flac","mediaStoreId":2,"sourceIndex":1},{"uid":3,"path":"/storage/emulated/0/Music/Paper Lantern 3.flac","mediaStoreId":3,"sourceIndex":2},{"uid":4,"path":"/storage/emulated/0/Music/Paper Lantern 4.flac","mediaStoreId":4,"sourceIndex":3},{"uid":1,"path":"/storage/emulated/0/Music/Paper Lantern 1.flac","mediaStoreId":1,"sourceIndex":0}]}""" +
            """,{"id":"q2","source":{"kind":"FOLDER","key":"folder:Music/Rips","name":"Rips"},"index":0,"positionMs":4000,"updatedAt":40,"startedAt":20,"items":[{"uid":5,"path":"/storage/emulated/0/Music/Rips 1.flac","sourceIndex":0},{"uid":6,"path":"/storage/emulated/0/Music/Rips 2.flac","sourceIndex":1},{"uid":7,"path":"/storage/emulated/0/Music/Rips 3.flac","sourceIndex":2}]}]}"""
    }
}

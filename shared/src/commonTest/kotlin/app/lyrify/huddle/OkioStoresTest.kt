package app.lyrify.huddle

import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileHandle
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's huddle.json and photo files ([OkioHuddleFiles], [OkioHuddlePhotos]), held to what HuddleFiles,
 * HuddleSerializer and HuddlePhotoFiles do on Android (app HuddleStore.kt; BackupSeamsTest, HuddlePhotosTest).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OkioStoresTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-stores-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val file = folder / "datastore" / "huddle.json"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val log = MutableStateFlow<List<String>>(emptyList())
    private val logged: List<String> get() = log.value

    private val wren = HuddleState(name = "Wren", privateUntil = HuddleState.FOREVER)

    @AfterTest
    fun close() {
        scope.cancel()
        files.deleteRecursively(folder)
    }

    private fun store(at: Path = file, scope: CoroutineScope = this.scope, fileSystem: FileSystem = files, sync: (Path) -> Unit = ::syncFile) =
        OkioHuddleFiles(fileSystem, at, folder, scope, clock = { 1_800_000_000_000L }, sync) { line -> log.update { it + line } }

    /** huddle.json as a phone locked since its restart has it: no read of it works while [locked]. */
    private inner class Locked(var locked: Boolean = true) : ForwardingFileSystem(files) {
        override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)
    }

    /** A phone with no room left while [full]: its files open, and no write to them works, or only the flush says so ([atFlush]). */
    private inner class Full(var full: Boolean = true, private val atFlush: Boolean = false) : ForwardingFileSystem(files) {
        override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
            val handle = super.openReadWrite(file, mustCreate, mustExist)
            return object : FileHandle(handle.readWrite) {
                override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) = handle.read(fileOffset, array, arrayOffset, byteCount)
                override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) =
                    if (full && !atFlush) throw IOException("no room") else handle.write(fileOffset, array, arrayOffset, byteCount)
                override fun protectedFlush() = if (full && atFlush) throw IOException("no room") else handle.flush()
                override fun protectedResize(size: Long) = handle.resize(size)
                override fun protectedSize() = handle.size()
                override fun protectedClose() = handle.close()
            }
        }
    }

    private fun write(path: Path, text: String) {
        files.createDirectories(checkNotNull(path.parent))
        files.write(path) { writeUtf8(text) }
    }

    private fun names(): Set<String> = files.list(folder).map { it.name }.toSet()

    @Test
    fun `huddle_json keeps each change as the JSON Android writes and reads what is there as readable`() = runBlocking {
        write(file, HuddleJson.encode(wren))
        val store = store()
        assertFalse(store.readable)
        assertEquals(wren, store.state.first())
        assertTrue(store.readable)
        assertTrue(store.change { it.copy(name = "Auk") })
        assertEquals(wren.copy(name = "Auk"), store.state.first())
        assertEquals(HuddleJson.encode(wren.copy(name = "Auk")), files.read(file) { readUtf8() })
    }

    @Test
    fun `a huddle_json from a newer KJB reads as an empty Huddle that is not readable and is left as it is`() = runBlocking {
        val newer = """{"schemaVersion":99,"name":"Kit"}"""
        write(file, newer)
        val store = store()
        assertEquals(HuddleState(standIn = true), store.state.first())
        // So a backup leaves Huddle out rather than keep an empty one (Android's HuddleFiles.readable).
        assertFalse(store.readable)
        assertEquals(newer, files.read(file) { readUtf8() })
        assertEquals(setOf("datastore"), names())
        assertEquals(listOf("huddle unreadable: IOException"), logged)
    }

    @Test
    fun `a huddle_json that is not Huddle's state is copied aside with its note as the one copy kept and Huddle starts over`() = runBlocking {
        write(folder / "huddle-corrupt-1.json", "an older copy")
        write(file, "not huddle")
        val store = store()
        assertEquals(HuddleState(), store.state.first())
        assertTrue(store.readable)
        assertEquals(setOf("datastore", "huddle-started-over", "huddle-corrupt-1800000000000.json"), names())
        assertEquals("not huddle", files.read(folder / "huddle-corrupt-1800000000000.json") { readUtf8() })
        assertEquals(listOf("huddle unreadable: kept as huddle-corrupt-1800000000000.json (10 bytes), starting over"), logged)
        assertTrue(store.change { wren })
        assertEquals(HuddleJson.encode(wren), files.read(file) { readUtf8() })
    }

    @Test
    fun `the same unreadable huddle_json is copied aside once`() = runBlocking {
        write(folder / "huddle-corrupt-7.json", "not huddle")
        write(file, "not huddle")
        assertEquals(HuddleState(), store().state.first())
        assertEquals(setOf("datastore", "huddle-started-over", "huddle-corrupt-7.json"), names())
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a huddle_json that cannot be written is tried 4 times in all and then gives false and never throws`() = runBlocking {
        write(folder / "taken", "a file where the folder should be")
        val store = store(folder / "taken" / "huddle.json")
        assertFalse(store.change { wren })
        assertEquals(4, logged.count { it.startsWith("huddle not written: ") })
    }

    /** What catches a sync at DataStore's flush: the file is not whole yet then. The failed writes below pass with one. */
    @Test
    fun `each write of huddle_json is on storage before it takes the old one's place`() = runBlocking {
        val did = MutableStateFlow<List<String>>(emptyList())
        val moves = object : ForwardingFileSystem(files) {
            override fun atomicMove(source: Path, target: Path) {
                did.update { it + "move ${source.name} ${target.name}" }
                super.atomicMove(source, target)
            }
        }
        val store = store(fileSystem = moves, sync = { path -> did.update { it + "sync ${path.name} ${files.read(path) { readUtf8() }}" } })
        assertTrue(store.change { wren })
        assertEquals(listOf("sync huddle.json.tmp ${HuddleJson.encode(wren)}", "move huddle.json.tmp huddle.json"), did.value)
    }

    /** DataStore's memory is what the first() after the failed change reads. */
    @Test
    fun `a write of huddle_json that cannot be put on storage is a failed one and the file and the state before stay`() = runBlocking {
        write(file, HuddleJson.encode(wren.copy(name = "Auk")))
        val store = store(fileSystem = files, sync = { throw IOException("not synced") })
        assertEquals(wren.copy(name = "Auk"), store.state.first())
        assertFalse(store.change { wren })
        assertEquals(wren.copy(name = "Auk"), store.state.first())
        assertEquals(4, logged.count { it == "huddle not written: IOException" })
        assertEquals(HuddleJson.encode(wren.copy(name = "Auk")), files.read(file) { readUtf8() })
        assertEquals(listOf("huddle.json"), files.list(checkNotNull(file.parent)).map { it.name })
    }

    @Test
    fun `a first huddle_json that cannot be put on storage is a failed write and leaves no file`() = runBlocking {
        val store = store(sync = { throw IOException("not synced") })
        assertFalse(store.change { wren })
        assertEquals(HuddleState(), store.state.first())
        assertEquals(emptyList(), files.list(checkNotNull(file.parent)))
    }

    @Test
    fun `what waits for huddle_json to be read goes on once the phone was unlocked and not before`() = runBlocking {
        write(file, HuddleJson.encode(wren))
        val phone = Locked()
        val store = store(fileSystem = phone)
        val waits = launch(Dispatchers.Default) { store.untilRead() }
        assertEquals(HuddleState(standIn = true), store.state.first())
        assertNull(withTimeoutOrNull(300) { waits.join() }, "still locked")
        phone.locked = false
        withTimeout(10_000) { waits.join() }
        assertEquals(wren, store.state.first())
    }

    /** Holds what a start over does to the file. It passes with the sync at the move too, so it does not prove the close. */
    @Test
    fun `starting over from an unreadable huddle_json leaves it until the new one is on storage`() = runTest {
        write(file, "not huddle")
        var full = true
        val store = store(scope = backgroundScope, sync = { if (full) throw IOException("not synced") })
        assertEquals(HuddleState(standIn = true), store.state.first())
        assertFalse(store.readable)
        assertEquals("not huddle", files.read(file) { readUtf8() })

        full = false
        assertEquals(HuddleState(), store.state.first())
        assertTrue(store.readable)
        assertEquals(HuddleJson.encode(HuddleState()), files.read(file) { readUtf8() })
    }

    @Test
    fun `a change while an unreadable huddle_json cannot be started over gives false and never throws`() = runTest {
        write(file, "not huddle")
        var full = true
        val store = store(scope = backgroundScope, sync = { if (full) throw IOException("not synced") })
        assertEquals(Result.success(false), runCatching { store.change { wren } })
        assertEquals(4, logged.count { it.startsWith("huddle not written: ") })
        assertEquals("not huddle", files.read(file) { readUtf8() })

        full = false
        assertTrue(store.change { wren })
        assertEquals(HuddleJson.encode(wren), files.read(file) { readUtf8() })
    }

    @Test
    fun `a huddle_json with no room for all of it is not synced and the next whole one is`() = runBlocking {
        write(file, HuddleJson.encode(wren))
        val phone = Full()
        val synced = MutableStateFlow(0)
        val store = store(fileSystem = phone, sync = { synced.update { it + 1 } })
        assertFalse(store.change { it.copy(name = "Auk") })
        assertEquals(0, synced.value)
        assertEquals(wren, store.state.first())
        assertEquals(HuddleJson.encode(wren), files.read(file) { readUtf8() })

        phone.full = false
        assertTrue(store.change { it.copy(name = "Kit") })
        assertEquals(1, synced.value)
    }

    @Test
    fun `a huddle_json whose flush fails is a failed write and is not synced either`() = runBlocking {
        write(file, HuddleJson.encode(wren))
        val synced = MutableStateFlow(0)
        val store = store(fileSystem = Full(atFlush = true), sync = { synced.update { it + 1 } })
        assertFalse(store.change { it.copy(name = "Auk") })
        assertEquals(0, synced.value)
        assertEquals(wren, store.state.first())
        assertEquals(HuddleJson.encode(wren), files.read(file) { readUtf8() })
    }

    /** What a screen gets. It may miss a state shown for a moment only; the first() above does not. */
    @Test
    fun `an open screen never shows a change that could not be put on storage and shows the next one that could`() = runBlocking {
        write(file, HuddleJson.encode(wren))
        var full = true
        val store = store(sync = { if (full) throw IOException("not synced") })
        val shown = MutableStateFlow<List<String?>>(emptyList())
        scope.launch { store.state.collect { state -> shown.update { it + state.name } } }
        withTimeout(10_000) { shown.first { it.isNotEmpty() } }
        assertFalse(store.change { it.copy(name = "Auk") })
        full = false
        assertTrue(store.change { it.copy(name = "Kit") })
        withTimeout(10_000) { shown.first { "Kit" in it } }
        assertEquals(listOf("Wren", "Kit"), shown.value.distinct())
    }

    @Test
    fun `a screen open while huddle_json cannot be read shows your friends as soon as any read of it works`() = runTest {
        write(file, HuddleJson.encode(wren))
        val phone = Locked()
        val store = store(scope = backgroundScope, fileSystem = phone)
        val shown = mutableListOf<HuddleState>()
        backgroundScope.launch { store.state.toList(shown) }
        advanceTimeBy(8_000)
        assertEquals(listOf(HuddleState(standIn = true)), shown)
        assertFalse(store.readable)
        assertEquals(listOf("huddle unreadable: IOException"), logged)

        // Its next try is at 15 s; Huddle's own sync reads before.
        phone.locked = false
        assertEquals(wren, store.state.first())
        runCurrent()
        assertEquals(8_000, currentTime)
        assertEquals(listOf(HuddleState(standIn = true), wren), shown)
        assertTrue(store.readable)
    }

    @Test
    fun `a Huddle that is really empty comes after the one standing in for it also where equal ones are told once`() = runTest {
        write(file, HuddleJson.encode(HuddleState()))
        val phone = Locked()
        val shown = store(scope = backgroundScope, fileSystem = phone).state.stateIn(backgroundScope, SharingStarted.Eagerly, null)
        runCurrent()
        assertEquals(HuddleState(standIn = true), shown.value)
        phone.locked = false
        advanceTimeBy(1_001)
        assertEquals(HuddleState(), shown.value)
    }

    @Test
    fun `an empty Huddle standing in for a huddle_json that cannot be read is never changed nor written over it`() = runTest {
        write(file, HuddleJson.encode(wren))
        val phone = Locked()
        val store = store(scope = backgroundScope, fileSystem = phone)
        val changed = mutableListOf<HuddleState>()
        val shown = mutableListOf<HuddleState>()
        backgroundScope.launch { store.state.toList(shown) }
        runCurrent()
        assertFalse(store.change { it.also(changed::add).copy(push = "token-wren") })
        assertEquals(emptyList(), changed)
        assertEquals(HuddleJson.encode(wren), files.read(file) { readUtf8() })

        phone.locked = false
        assertTrue(store.change { it.also(changed::add).copy(push = "token-wren") })
        assertEquals(listOf(wren), changed.distinct())
        runCurrent()
        assertEquals(listOf(HuddleState(standIn = true), wren.copy(push = "token-wren")), shown)
        assertEquals(HuddleJson.encode(wren.copy(push = "token-wren")), files.read(file) { readUtf8() })
    }

    @Test
    fun `the photos are kept as files and read back and those of friends no longer here are let go but never yours`() = runBlocking {
        val dir = folder / "photos"
        val store = OkioHuddlePhotos(files, dir)
        assertTrue(store.load().isEmpty())
        assertTrue(store.put(HuddlePhotos.OWN, photo(1)))
        assertTrue(store.put("f-kit", photo(2)))
        assertTrue(store.put("f-wren", photo(3)))
        assertEquals(setOf(HuddlePhotos.OWN, "f-kit", "f-wren"), OkioHuddlePhotos(files, dir).load().keys)
        assertContentEquals(photo(2).jpeg, OkioHuddlePhotos(files, dir).load().getValue("f-kit").jpeg)
        store.keep(setOf("f-kit"))
        assertEquals(setOf(HuddlePhotos.OWN, "f-kit"), store.shown.value.keys)
        assertEquals(setOf(HuddlePhotos.OWN, "f-kit"), OkioHuddlePhotos(files, dir).load().keys)
        assertTrue(store.put("f-kit", null))
        assertEquals(setOf(HuddlePhotos.OWN), OkioHuddlePhotos(files, dir).load().keys)
        // Not a photo of its own: a half-written one, an empty one, one past the cap.
        files.write(dir / "f-rook.jpg.part") { write(photo(4).jpeg) }
        files.write(dir / "f-kea.jpg") { }
        files.write(dir / "f-auk.jpg") { write(ByteArray(Messages.PHOTO_MAX_BYTES + 1)) }
        assertEquals(setOf(HuddlePhotos.OWN), OkioHuddlePhotos(files, dir).load().keys)
    }

    @Test
    fun `a photo under a key KJB never makes or one that cannot be written is refused and the one before stays`() = runBlocking {
        val dir = folder / "photos"
        val store = OkioHuddlePhotos(files, dir) { line -> log.update { it + line } }
        assertTrue(store.put("f-kit", photo(1)))
        assertFalse(store.put("../f-kit", photo(2)))
        assertFalse(store.put("", photo(2)))
        files.createDirectories(dir / "f-kit.jpg.part")
        assertFalse(store.put("f-kit", photo(2)))
        assertContentEquals(photo(1).jpeg, store.shown.value.getValue("f-kit").jpeg)
        assertContentEquals(photo(1).jpeg, OkioHuddlePhotos(files, dir).load().getValue("f-kit").jpeg)
        assertEquals(1, logged.size)
        assertTrue(logged.single().startsWith("huddle: a photo not written ("))
    }

    @Test
    fun `a photo whose half-written file cannot be removed either is still refused with false and never throws`() = runBlocking {
        val dir = folder / "photos"
        val store = OkioHuddlePhotos(files, dir) { line -> log.update { it + line } }
        // A folder with a file in it where the half-written photo goes: the write fails, and so does removing it.
        files.createDirectories(dir / "f-kit.jpg.part" / "in")
        assertFalse(store.put("f-kit", photo(1)))
        assertTrue(store.shown.value.isEmpty())
        assertEquals(2, logged.size)
        assertTrue(logged.first().startsWith("huddle: a photo not written ("))
        assertTrue(logged.last().startsWith("huddle: a half-written photo not removed ("))
    }

    @Test
    fun `a photos folder that cannot be listed holds none and a photo whose details cannot be read is the only one left out`() = runBlocking {
        val dir = folder / "photos"
        OkioHuddlePhotos(files, dir).apply {
            assertTrue(put("f-kit", photo(1)))
            assertTrue(put("f-wren", photo(2)))
        }
        val unlisted = object : ForwardingFileSystem(files) {
            override fun listOrNull(dir: Path): List<Path> = throw IOException("not listed")
        }
        assertTrue(OkioHuddlePhotos(unlisted, dir) { line -> log.update { it + line } }.load().isEmpty())
        assertEquals(listOf("huddle: photos not listed (IOException)"), logged)
        val unread = object : ForwardingFileSystem(files) {
            override fun metadataOrNull(path: Path): FileMetadata? = if (path.name == "f-kit.jpg") throw IOException("no metadata") else super.metadataOrNull(path)
        }
        assertEquals(setOf("f-wren"), OkioHuddlePhotos(unread, dir).load().keys)
    }

    private fun photo(n: Int) = NowCover(ByteArray(64) { (it * n).toByte() })
}

package app.lyrify.library

import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's playlists.json ([okioPlaylistsStore] under [PlaylistsRepository]), held to what PlaylistsSerializer does on
 * Android (:app's PlaylistsTest, which holds [PlaylistsJson] and every change too).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OkioPlaylistsTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-playlists-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val file = folder / "datastore" / "playlists.json"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val log = MutableStateFlow<List<String>>(emptyList())
    private val logged: List<String> get() = log.value
    private var ids = 0

    private val lantern = SongRef("kjb-docs:/Harbour Glass/01 Paper Lantern.mp3")
    private val bell = SongRef("kjb-docs:/Harbour Glass/02 Tide Bell.mp3")

    @AfterTest
    fun close() = runBlocking {
        scope.coroutineContext.job.cancelAndJoin()
        files.deleteRecursively(folder)
    }

    /** In a test's backgroundScope DataStore reads and writes on that test's own thread: whatever the disk takes, the order is the same. */
    private fun store(at: Path = file, scope: CoroutineScope = this.scope, fileSystem: FileSystem = files, sync: (Path) -> Unit = ::syncFile): PlaylistsRepository {
        val tell = { line: String -> log.update { it + line } }
        return PlaylistsRepository(okioPlaylistsStore(fileSystem, at, folder, scope, clock = { NOW }, sync, tell), clock = { NOW }, newId = { "id${++ids}" }, log = tell)
    }

    /** The file as a phone locked since its restart has it: no read of it works while [locked]. */
    private inner class Locked(var locked: Boolean = true) : ForwardingFileSystem(files) {
        override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)
    }

    private fun write(path: Path, text: String) {
        files.createDirectories(checkNotNull(path.parent))
        files.write(path) { writeUtf8(text) }
    }

    private fun read(path: Path): String? = if (files.exists(path)) files.read(path) { readUtf8() } else null

    private fun names(): Set<String> = files.list(folder).map { it.name }.toSet()

    @Test
    fun `no playlists_json reads as none and writes nothing`() = runBlocking {
        val store = store()
        assertEquals(PlaylistsState(), store.state.first())
        assertEquals(PlaylistsState(), store.stored())
        assertNull(read(file))
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a playlist and hearts are kept as the JSON Android writes and a new store over the same file reads them back`() = runBlocking {
        val first = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val store = store(scope = first)
        val made = assertNotNull(store.create("  Road trip ", listOf(lantern)))
        assertEquals(Playlist("id1", "Road trip", listOf(lantern), NOW), made)
        assertTrue(store.add(made.id, listOf(bell)))
        assertTrue(store.setSongs(listOf(lantern), favourite = true))
        assertTrue(store.setCollection(FavouriteCollection(CollectionKind.PLAYLIST, made.id), favourite = true))
        val kept = PlaylistsState(
            playlists = listOf(Playlist("id1", "Road trip", listOf(lantern, bell), NOW)),
            favouriteSongs = listOf(lantern),
            favouriteCollections = listOf(FavouriteCollection(CollectionKind.PLAYLIST, "id1")),
            favouriteAdded = mapOf(lantern.path to NOW),
        )
        assertEquals(kept, store.state.first())
        assertEquals(PlaylistsJson.encode(kept), read(file))
        first.coroutineContext.job.cancelAndJoin()

        assertEquals(kept, store().state.first())
    }

    @Test
    fun `a playlists_json Android wrote reads back the same and a change keeps the rest of it`() = runBlocking {
        write(file, ANDROID_PLAYLISTS)
        val android = checkNotNull(PlaylistsJson.decode(ANDROID_PLAYLISTS))
        assertEquals(ANDROID_PLAYLISTS, PlaylistsJson.encode(android))
        val store = store()
        assertEquals(android, store.state.first())
        assertEquals(ANDROID_PLAYLISTS, read(file))
        assertTrue(store.rename("p1", "Long drive"))
        assertEquals(ANDROID_PLAYLISTS.replace("Road trip", "Long drive"), read(file))
    }

    @Test
    fun `a change that gives the same lists back is given the stored ones and writes nothing and tells no screen`() = runTest {
        write(file, ANDROID_PLAYLISTS)
        val kept = checkNotNull(PlaylistsJson.decode(ANDROID_PLAYLISTS))
        var written = 0
        val store = store(scope = backgroundScope, sync = { written++ })
        val shown = mutableListOf<PlaylistsState>()
        backgroundScope.launch { store.state.toList(shown) }
        runCurrent()
        val asked = mutableListOf<PlaylistsState>()
        assertTrue(store.update { lists -> lists.also { asked += it } })
        runCurrent()
        assertEquals(listOf(kept), asked)
        assertEquals(0, written)
        assertEquals(listOf(kept), shown)

        assertTrue(store.rename("p1", "Long drive"))
        runCurrent()
        assertTrue(written > 0)
        assertEquals(listOf(kept, kept.rename("p1", "Long drive")), shown)
    }

    @Test
    fun `a playlist and a collection of a form this KJB does not know stay in playlists_json through a change and songs without a path are counted`() = runBlocking {
        val newer = """{"id":"p2","name":"Mixed","songs":{"later":1}}"""
        val shelf = """{"kind":"SHELF","key":"Winter"}"""
        write(file, """{"schemaVersion":9,"playlists":[$newer,{"id":"p1","name":"Road trip","createdAt":5,"songs":[{"id":4}]}],"favourites":{"songs":[],"collections":[$shelf]}}""")
        val store = store()
        assertEquals(listOf(Playlist("p1", "Road trip", emptyList(), 5)), store.state.first().playlists)
        assertEquals(listOf("playlists: 1 song entries without a path left out", "playlists: 2 entries from a newer version kept as they are"), logged)
        assertTrue(store.add("p1", listOf(bell)))
        val written = checkNotNull(read(file))
        assertTrue(newer in written && shelf in written && bell.path in written, written)
    }

    @Test
    fun `a playlists_json that is not playlists is copied aside with its note before the store starts over`() = runBlocking {
        write(file, "{ not playlists")
        val store = store()
        assertEquals(PlaylistsState(), store.state.first())
        assertEquals(setOf("datastore", "playlists-started-over", "playlists-corrupt-$NOW.json"), names())
        assertEquals("{ not playlists", read(folder / "playlists-corrupt-$NOW.json"))
        assertEquals(listOf("playlists unreadable: kept as playlists-corrupt-$NOW.json (15 bytes), starting over"), logged)
        assertNotNull(store.create("Road trip"))
        assertTrue("playlists-started-over" in names())
    }

    @Test
    fun `the 3 newest copies of unreadable playlists_json files are kept and the new one always`() = runBlocking {
        listOf(NOW + 1, 9, 100, 20).forEach { write(folder / "playlists-corrupt-$it.json", "from $it") }
        write(file, "[]")
        assertEquals(PlaylistsState(), store().state.first())
        assertEquals(
            setOf("playlists-corrupt-$NOW.json", "playlists-corrupt-${NOW + 1}.json", "playlists-corrupt-100.json"),
            names().filter { it.startsWith("playlists-corrupt-") }.toSet(),
        )
        assertEquals("[]", read(folder / "playlists-corrupt-$NOW.json"))
    }

    @Test
    fun `an unreadable playlists_json that cannot be copied stays as it is and no change starts it over`() = runBlocking {
        write(file, "{ not playlists")
        // A folder where the note goes: it cannot be made.
        files.createDirectory(folder / "playlists-started-over")
        val store = store()
        assertEquals(PlaylistsState.UNREADABLE, store.state.first())
        assertNull(store.stored())
        assertNull(store.create("Road trip"))
        assertEquals("{ not playlists", read(file))
        assertEquals(setOf("datastore", "playlists-started-over"), names())
    }

    @Test
    fun `a screen open while playlists_json cannot be read shows none and then the kept playlists and hearts once it can`() = runTest {
        write(file, ANDROID_PLAYLISTS)
        val locked = Locked()
        val store = store(scope = backgroundScope, fileSystem = locked)
        val shown = mutableListOf<PlaylistsState>()
        val hearts = mutableListOf<List<SongRef>>()
        backgroundScope.launch { store.state.toList(shown) }
        backgroundScope.launch { store.songs.toList(hearts) }
        runCurrent()
        assertEquals(listOf(PlaylistsState.UNREADABLE), shown)
        assertNull(store.stored())
        assertFalse(store.setSongs(listOf(bell), favourite = true))
        assertEquals(ANDROID_PLAYLISTS, read(file))

        locked.locked = false
        advanceTimeBy(30_001)
        val kept = checkNotNull(PlaylistsJson.decode(ANDROID_PLAYLISTS))
        assertEquals(listOf(PlaylistsState.UNREADABLE, kept), shown)
        assertEquals(listOf(emptyList(), kept.favouriteSongs), hearts)
        assertEquals(kept, store.stored())
    }

    @Test
    fun `a change made as soon as playlists_json can be read shows at once on a screen still waiting to read it`() = runTest {
        write(file, ANDROID_PLAYLISTS)
        val locked = Locked()
        val store = store(scope = backgroundScope, fileSystem = locked)
        val shown = mutableListOf<PlaylistsState>()
        backgroundScope.launch { store.state.toList(shown) }
        advanceTimeBy(8_000)
        locked.locked = false
        assertTrue(store.rename("p1", "Long drive"))
        runCurrent()
        assertEquals(PlaylistsJson.decode(ANDROID_PLAYLISTS)?.rename("p1", "Long drive"), shown.last())
    }

    @Test
    fun `a read of playlists_json that fails after a good one leaves what a screen shows`() = runTest {
        write(file, ANDROID_PLAYLISTS)
        var full = false
        var locked = false
        val disk = object : ForwardingFileSystem(files) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
                if (full) throw IOException("no space left") else super.openReadWrite(file, mustCreate, mustExist)

            override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)
        }
        val store = store(scope = backgroundScope, fileSystem = disk)
        val kept = checkNotNull(PlaylistsJson.decode(ANDROID_PLAYLISTS))
        val shown = mutableListOf<PlaylistsState>()
        val opened = mutableListOf<PlaylistsState>()
        backgroundScope.launch { store.state.toList(shown) }
        runCurrent()
        assertEquals(listOf(kept), shown)

        // After a write that failed DataStore reads the file again for the next list opened, and tells every open one of an error.
        full = true
        assertFalse(store.setSongs(listOf(bell), favourite = true))
        locked = true
        backgroundScope.launch { store.state.toList(opened) }
        runCurrent()
        assertEquals(listOf(PlaylistsState.UNREADABLE), opened)
        assertEquals(setOf(kept), shown.toSet())
        // Each of the two says so once, however often it reads again.
        fun unreadable() = logged.count { it == "playlists unreadable: IOException" }
        advanceTimeBy(30_001)
        assertEquals(2, unreadable())

        locked = false
        advanceTimeBy(30_001)
        assertEquals(listOf(PlaylistsState.UNREADABLE, kept), opened)
        assertEquals(setOf(kept), shown.toSet())

        full = false
        assertTrue(store.rename("p1", "Long drive"))
        runCurrent()
        assertEquals(listOf("Long drive", "Long drive"), listOf(opened, shown).map { it.last().playlist("p1")?.name })

        // The next failure is said too, by both, and their waits start over: both have read again within 2 s, not after the
        // 30 s they had come to.
        assertEquals(2, unreadable())
        full = true
        assertFalse(store.setSongs(listOf(bell), favourite = true))
        locked = true
        backgroundScope.launch { store.state.first() }
        runCurrent()
        assertEquals(5, unreadable())
        val before = listOf(opened.size, shown.size)
        locked = false
        advanceTimeBy(2_001)
        assertEquals(before.map { it + 1 }, listOf(opened.size, shown.size))
        assertEquals(listOf("Long drive", "Long drive"), listOf(opened, shown).map { it.last().playlist("p1")?.name })
    }

    @Test
    fun `each write of playlists_json is on storage before it takes the old one's place`() = runBlocking {
        val did = MutableStateFlow<List<String>>(emptyList())
        val moves = object : ForwardingFileSystem(files) {
            override fun atomicMove(source: Path, target: Path) {
                did.update { it + "move ${source.name} ${target.name}" }
                super.atomicMove(source, target)
            }
        }
        val store = store(fileSystem = moves, sync = { path -> did.update { it + "sync ${path.name} ${read(path)}" } })
        assertTrue(store.setSongs(listOf(bell), favourite = true))
        assertEquals(listOf("sync playlists.json.tmp ${read(file)}", "move playlists.json.tmp playlists.json"), did.value)
    }

    @Test
    fun `a write of playlists_json that cannot be put on storage makes no playlist and the file before stays`() = runBlocking {
        write(file, ANDROID_PLAYLISTS)
        val first = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val store = store(scope = first, sync = { throw IOException("not synced") })
        assertNull(store.create("Kitchen", listOf(bell)))
        assertEquals(4, logged.count { it == "playlists not written: IOException" })
        assertEquals(ANDROID_PLAYLISTS, read(file))
        // Nor does a list show it.
        assertEquals(PlaylistsJson.decode(ANDROID_PLAYLISTS), store.state.first())
        first.coroutineContext.job.cancelAndJoin()
        assertEquals(PlaylistsJson.decode(ANDROID_PLAYLISTS), store().state.first())
    }

    @Test
    fun `an unreadable playlists_json that cannot be started over yet gives not readable and false and never throws`() = runTest {
        write(file, "{ not playlists")
        var full = true
        val store = store(scope = backgroundScope, sync = { if (full) throw IOException("not synced") })
        assertEquals(Result.success(null), runCatching { store.stored() })
        assertEquals(Result.success(PlaylistsState.UNREADABLE), runCatching { store.state.first() })
        assertEquals(Result.success(false), runCatching { store.setSongs(listOf(bell), favourite = true) })
        assertEquals("{ not playlists", read(file))

        full = false
        assertTrue(store.setSongs(listOf(bell), favourite = true))
        assertEquals(listOf(bell), store.stored()?.favouriteSongs)
    }

    @Test
    fun `changes made at the same time all stay`() = runBlocking {
        val store = store()
        val made = assertNotNull(store.create("Road trip"))
        listOf("a", "b").map { name ->
            scope.async { repeat(25) { n -> assertTrue(store.add(made.id, listOf(SongRef("kjb-docs:/$name $n.mp3")))) } }
        }.awaitAll()
        val expected = listOf("a", "b").flatMap { name -> (0..<25).map { "kjb-docs:/$name $it.mp3" } }.toSet()
        assertEquals(expected, PlaylistsJson.decode(checkNotNull(read(file)))?.playlist(made.id)?.songs?.map { it.path }?.toSet())
    }

    private companion object {
        const val NOW: Long = 1_800_000_000_000L

        /** Every part of a playlists.json, as KJB on Android writes it. */
        const val ANDROID_PLAYLISTS: String =
            """{"schemaVersion":1,"playlists":[""" +
                """{"id":"p1","name":"Road trip","createdAt":1799913600000,"songs":[{"path":"/storage/emulated/0/Music/Odds/Glass Steps.mp3","mediaStoreId":13},{"path":"/storage/emulated/0/Music/Singles/Copper Moon.mp3"}]},""" +
                """{"id":"p3","name":"Kitchen","createdAt":1799917200000,"songs":[]}],""" +
                """"favourites":{"songs":[{"path":"/storage/emulated/0/Music/Odds/Glass Steps.mp3","mediaStoreId":13}],"collections":[{"kind":"ALBUM","key":"[\"Kit Calloway\",\"Harbour Glass\"]"},{"kind":"PLAYLIST","key":"p1"}],""" +
                """"added":{"/storage/emulated/0/Music/Odds/Glass Steps.mp3":1799913600000}}}"""
    }
}

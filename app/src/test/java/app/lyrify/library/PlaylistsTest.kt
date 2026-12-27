package app.lyrify.library

import androidx.datastore.core.CorruptionException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Playlists and Favourites: the changes, the stored file of any age or shape, and the store. Made-up names only. */
class PlaylistsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val logs = mutableListOf<String>()

    @After
    fun stop() = scope.cancel()

    private val lantern = SongRef(VOLUME + "Music/Harbour Glass/01 Paper Lantern.mp3", 11)
    private val bell = SongRef(VOLUME + "Music/Harbour Glass/02 Tide Bell.mp3", 12)
    private val water = SongRef(VOLUME + "Music/Night Ferry/01 Low Water.mp3", null)

    private val roadTrip = Playlist(id = "p1", name = "Road trip", songs = listOf(lantern, bell, lantern), createdAt = NOW)
    private val album = FavouriteCollection(CollectionKind.ALBUM, """["Kit Calloway","Harbour Glass"]""")
    private val artist = FavouriteCollection(CollectionKind.ARTIST, "Mira Solen")

    // Changes

    @Test
    fun `a playlist may hold a song twice, and songs are added at its end in the given order`() {
        val state = PlaylistsState().put(roadTrip.copy(songs = emptyList())).add("p1", listOf(lantern, bell)).add("p1", listOf(lantern))

        assertEquals(listOf(lantern, bell, lantern), state.playlist("p1")?.songs)
    }

    @Test
    fun `songs leave a playlist by their place in it`() {
        val state = PlaylistsState().put(roadTrip).removeAt("p1", setOf(0, 1, 9))

        assertEquals(listOf(lantern), state.playlist("p1")?.songs)
    }

    @Test
    fun `a playlist's custom order takes the order shown, a copy of a song and a song not shown keeping their places`() {
        val state = PlaylistsState().put(roadTrip.copy(songs = listOf(lantern, bell, water, lantern)))

        // Tide Bell dragged to the end, Low Water to the top.
        assertEquals(listOf(lantern, water, lantern, bell), state.arrange("p1", listOf(lantern, water, lantern, bell)).playlist("p1")?.songs)
        assertEquals(listOf(water, lantern, bell, lantern), state.arrange("p1", listOf(water, lantern, bell, lantern)).playlist("p1")?.songs)
        // Paper Lantern hidden from the page (its folder skipped): it keeps both its places, the others take the order shown.
        assertEquals(listOf(lantern, water, bell, lantern), state.arrange("p1", listOf(water, bell)).playlist("p1")?.songs)
        // A playlist that is gone changes nothing.
        assertEquals(state, state.arrange("gone", listOf(water, bell)))
    }

    @Test
    fun `two quick moves store the order shown last, whether the first was written yet or not, and a song removed meanwhile stays out`() {
        val state = PlaylistsState(playlists = listOf(roadTrip.copy(songs = listOf(lantern, bell, water))), favouriteSongs = listOf(lantern, bell, water))
        // Two drags, each written as the whole order shown after it.
        val first = listOf(water, lantern, bell)
        val second = listOf(water, bell, lantern)

        assertEquals(second, state.arrange("p1", first).arrange("p1", second).playlist("p1")?.songs)
        assertEquals(second, state.arrange("p1", second).playlist("p1")?.songs)
        assertEquals(second, state.arrangeFavourites(first).arrangeFavourites(second).favouriteSongs)
        // Tide Bell removed while the first move was being written: the move is the order shown, without it.
        val removed = state.removeAt("p1", setOf(1))
        assertEquals(listOf(water, lantern), removed.arrange("p1", first).playlist("p1")?.songs)
        assertEquals(listOf(water, lantern), state.favourite(listOf(bell), false).arrangeFavourites(first).favouriteSongs)
        // A song added meanwhile, not in the order shown, keeps its place.
        assertEquals(listOf(water, lantern, bell, water), state.add("p1", listOf(water)).arrange("p1", first).playlist("p1")?.songs)
    }

    @Test
    fun `Favourites' songs take the order shown the same way, their collections staying as they are`() {
        val state = PlaylistsState(favouriteSongs = listOf(water, lantern, bell), favouriteCollections = listOf(artist, album))

        assertEquals(listOf(lantern, bell, water), state.arrangeFavourites(listOf(lantern, bell, water)).favouriteSongs)
        assertEquals(listOf(artist, album), state.arrangeFavourites(listOf(lantern, bell, water)).favouriteCollections)
        // A song made a favourite later still comes first.
        val kite = SongRef(VOLUME + "Music/New/Kite.mp3")
        assertEquals(listOf(kite, lantern, bell, water), state.arrangeFavourites(listOf(lantern, bell, water)).favourite(listOf(kite), true).favouriteSongs)
    }

    @Test
    fun `rename, delete, and put back for Undo`() {
        val state = PlaylistsState().put(roadTrip).put(roadTrip.copy(id = "p2", name = "Night drive", createdAt = NOW + 1))

        assertEquals("Long drive", state.rename("p1", "  Long drive ").playlist("p1")?.name)
        assertEquals(roadTrip, state.rename("p1", "   ").playlist("p1"))
        assertEquals(listOf("p2"), state.delete("p1").playlists.map { it.id })
        // Put back where it was: Undo after a delete or an edit.
        assertEquals(state, state.delete("p1").put(roadTrip))
        assertEquals(state, state.add("p1", listOf(water)).put(roadTrip))
        assertEquals(state, state.rename("nope", "x").add("nope", listOf(water)).removeAt("nope", setOf(0)).delete("nope"))
    }

    @Test
    fun `favourite songs are each there once, the latest first, known by their path`() {
        val state = PlaylistsState()
            .favourite(listOf(lantern), favourite = true)
            .favourite(listOf(bell, water, bell), favourite = true)
            .favourite(listOf(lantern.copy(mediaStoreId = 99)), favourite = true)

        assertEquals(listOf(bell, water, lantern), state.favouriteSongs)
        assertEquals(listOf(bell), state.favourite(listOf(water, lantern.copy(mediaStoreId = null)), favourite = false).favouriteSongs)
    }

    @Test
    fun `a song made a favourite keeps the date it became one, until it is no favourite`() {
        val state = PlaylistsState()
            .favourite(listOf(lantern), favourite = true, at = NOW)
            .favourite(listOf(bell, water), favourite = true, at = NOW + 1_000)
            // A favourite already: it keeps its first date.
            .favourite(listOf(lantern.copy(mediaStoreId = 99)), favourite = true, at = NOW + 2_000)
        assertEquals(mapOf(lantern.path to NOW, bell.path to NOW + 1_000, water.path to NOW + 1_000), state.favouriteAdded)

        // Removed, its date goes; made a favourite again, it has the new one.
        val removed = state.favourite(listOf(bell), favourite = false)
        assertEquals(mapOf(lantern.path to NOW, water.path to NOW + 1_000), removed.favouriteAdded)
        assertEquals(NOW + 5_000, removed.favourite(listOf(bell), favourite = true, at = NOW + 5_000).favouriteAdded[bell.path])
        // Without a date (an import's): none.
        assertEquals(null, removed.favourite(listOf(bell), favourite = true).favouriteAdded[bell.path])
        // A trashed song's date goes with it; a custom order keeps every date.
        assertEquals(mapOf(water.path to NOW + 1_000), state.forget(setOf(lantern.path, bell.path)).favouriteAdded)
        assertEquals(state.favouriteAdded, state.arrangeFavourites(listOf(water, lantern, bell)).favouriteAdded)
    }

    @Test
    fun `favourite albums, artists, folders and playlists are each there once, the latest first`() {
        val state = PlaylistsState().favourite(album, true).favourite(artist, true).favourite(album, true)

        assertEquals(listOf(artist, album), state.favouriteCollections)
        assertEquals(listOf(album), state.favourite(artist, false).favouriteCollections)
    }

    @Test
    fun `a trashed song leaves every playlist and Favourites`() {
        val state = PlaylistsState().put(roadTrip).favourite(listOf(lantern, water), true).forget(setOf(lantern.path))

        assertEquals(listOf(bell), state.playlist("p1")?.songs)
        assertEquals(listOf(water), state.favouriteSongs)
    }

    @Test
    fun `a song at a new address keeps its place and date in each list, and is there once where the new address was already`() {
        val new = SongRef(VOLUME + "Music/kjb/Paper Lantern.mp3")
        val state = PlaylistsState(listOf(roadTrip.copy(songs = listOf(bell, lantern, water)), Playlist("p2", "Night drive", listOf(new, lantern, water), NOW)), favouriteSongs = listOf(water, lantern), favouriteAdded = mapOf(water.path to 1L, lantern.path to 2L))
        val moved = state.moved(mapOf(lantern.path to new.path))

        assertEquals(listOf(listOf(bell, new, water), listOf(new, water)), moved.playlists.map { it.songs })
        assertEquals(listOf(water, new), moved.favouriteSongs)
        assertEquals(mapOf(water.path to 1L, new.path to 2L), moved.favouriteAdded)
        assertEquals("the date it had there first", mapOf(new.path to 5L), PlaylistsState(favouriteSongs = listOf(lantern, new), favouriteAdded = mapOf(lantern.path to 9L, new.path to 5L)).moved(mapOf(lantern.path to new.path)).favouriteAdded)
    }

    // The stored file

    private val everything = PlaylistsState(
        playlists = listOf(roadTrip, Playlist("p2", "Empty one", emptyList(), NOW + 1)),
        favouriteSongs = listOf(water, lantern),
        favouriteCollections = listOf(artist, album, FavouriteCollection(CollectionKind.FOLDER, "Music/Rips"), FavouriteCollection(CollectionKind.PLAYLIST, "p1")),
    )

    @Test
    fun `everything stored reads back the same`() {
        val text = PlaylistsJson.encode(everything)

        assertEquals(everything, PlaylistsJson.decode(text))
        assertEquals(PlaylistsJson.SCHEMA_VERSION, Json.parseToJsonElement(text).jsonObject["schemaVersion"].toString().toInt())
    }

    @Test
    fun `the dates are kept beside the favourite songs, which stay as 3_1_0 wrote and reads them`() {
        val dated = everything.copy(favouriteAdded = mapOf(water.path to NOW, lantern.path to NOW + 1))
        val text = PlaylistsJson.encode(dated)

        assertEquals(dated, PlaylistsJson.decode(text))
        val favourites = Json.parseToJsonElement(text).jsonObject["favourites"]!!.jsonObject
        val before = Json.parseToJsonElement(PlaylistsJson.encode(everything)).jsonObject["favourites"]!!.jsonObject
        assertEquals(before["songs"], favourites["songs"])
        assertEquals(setOf("songs", "collections", "added"), favourites.keys)
        // A file without dates (3.1.0's) reads with none.
        assertEquals(everything, PlaylistsJson.decode(PlaylistsJson.encode(everything)))
    }

    @Test
    fun `a damaged date is dropped, and so is the date of a song no favourite`() {
        val text = """{"schemaVersion":1,"favourites":{"songs":[{"path":"${water.path}"},{"path":"${lantern.path}"},{"path":"${bell.path}"}],""" +
            """"added":{"${water.path}":"soon","${lantern.path}":$NOW,"${bell.path}":-5,"/storage/emulated/0/Music/Gone.mp3":$NOW}}}"""

        assertEquals(mapOf(lantern.path to NOW), PlaylistsJson.decode(text)?.favouriteAdded)
    }

    @Test
    fun `missing parts read as empty, unknown keys are ignored, and only text that is no JSON object is not playlists`() {
        assertEquals(PlaylistsState(), PlaylistsJson.decode("""{"schemaVersion":1}"""))
        assertEquals(PlaylistsState(), PlaylistsJson.decode("""{"schemaVersion":9,"playlists":"x","favourites":[],"later":{"a":1}}"""))
        assertNull(PlaylistsJson.decode("[]"))
        assertNull(PlaylistsJson.decode("not json"))
    }

    @Test
    fun `a playlist this version cannot read is kept as stored and written back, and costs no other`() {
        val newer = """{"id":"p9","name":"From later","songs":[],"createdAt":5,"kind":"SMART","rules":[1,2]}"""
        val broken = """{"name":"No id"}"""
        val text = """{"schemaVersion":2,"playlists":[$newer,${PlaylistsJson.encode(PlaylistsState(playlists = listOf(roadTrip))).let { Json.parseToJsonElement(it).jsonObject["playlists"]!!.jsonArray[0] }},$broken]}"""

        val state = checkNotNull(PlaylistsJson.decode(text))
        // The newer one has every field this version needs: read, its extra fields ignored.
        assertEquals(listOf("p9", "p1"), state.playlists.map { it.id })
        assertEquals(1, state.unknownPlaylists.size)
        val written = Json.parseToJsonElement(PlaylistsJson.encode(state)).jsonObject["playlists"]!!.jsonArray
        assertEquals(3, written.size)
        assertEquals(Json.parseToJsonElement(broken), written.last())
    }

    @Test
    fun `a song entry without a path is dropped and counted, the rest of its playlist read`() {
        var dropped = 0
        val text = """{"schemaVersion":1,"playlists":[{"id":"p1","name":"Road trip","createdAt":5,"songs":[{"path":"${lantern.path}"},{"mediaStoreId":4},7,{"path":"${bell.path}","mediaStoreId":12,"extra":true}]}],
            "favourites":{"songs":[{"path":"${water.path}"},{}],"collections":[]}}"""

        val state = checkNotNull(PlaylistsJson.decode(text) { dropped += it })

        assertEquals(listOf(SongRef(lantern.path), bell), state.playlist("p1")?.songs)
        assertEquals(listOf(water), state.favouriteSongs)
        assertEquals(3, dropped)
    }

    @Test
    fun `a favourite collection of a kind this version does not know is kept as stored`() {
        val text = """{"schemaVersion":2,"favourites":{"songs":[],"collections":[{"kind":"GENRE","key":"Folk"},{"kind":"ALBUM","key":"k"}]}}"""

        val state = checkNotNull(PlaylistsJson.decode(text))
        assertEquals(listOf(FavouriteCollection(CollectionKind.ALBUM, "k")), state.favouriteCollections)
        val written = Json.parseToJsonElement(PlaylistsJson.encode(state)).jsonObject["favourites"]!!.jsonObject["collections"]!!.jsonArray
        assertEquals(2, written.size)
        assertEquals("GENRE", (written.last() as JsonObject)["kind"].toString().trim('"'))
    }

    // The store

    private val backupDir: File by lazy { folder.newFolder("files") }
    private var ids = 0

    private fun repository(file: File = File(folder.root, "playlists.json")) =
        PlaylistsRepository(playlistsStore(file, backupDir, scope, clock = { NOW }) { synchronized(logs) { logs += it } }, clock = { NOW }, newId = { "id${++ids}" }) {
            synchronized(logs) { logs += it }
        }

    @Test
    fun `playlists and Favourites are stored in the file`() = runBlocking {
        val file = File(folder.root, "playlists.json")
        val store = repository(file)

        val made = checkNotNull(store.create("  Road trip ", listOf(lantern)))
        assertEquals(Playlist("id1", "Road trip", listOf(lantern), NOW), made)
        assertTrue(store.add(made.id, listOf(bell, lantern)))
        assertTrue(store.setSongs(listOf(water), favourite = true))
        assertTrue(store.setCollection(album, favourite = true))
        assertTrue(store.removeAt(made.id, setOf(0)))
        assertTrue(store.rename(made.id, "Night drive"))

        val stored = checkNotNull(PlaylistsJson.decode(file.readText()))
        assertEquals(listOf(Playlist("id1", "Night drive", listOf(bell, lantern), NOW)), stored.playlists)
        assertEquals(listOf(water), stored.favouriteSongs)
        assertEquals(listOf(album), stored.favouriteCollections)
        assertEquals(listOf(water), store.songs.first())
        assertEquals(listOf(album), store.collections.first())
    }

    @Test
    fun `every way to make a song a favourite stores when it became one, and taking it out of Favourites its date too`() = runBlocking {
        // The heart, the double tap, the song sheet, the widget and the notification all go through setSongs.
        val file = File(folder.root, "playlists.json")
        val store = repository(file)

        assertTrue(store.setSongs(listOf(water, bell), favourite = true))
        assertEquals(mapOf(water.path to NOW, bell.path to NOW), PlaylistsJson.decode(file.readText())?.favouriteAdded)
        assertTrue(store.setSongs(listOf(water), favourite = false))
        assertEquals(mapOf(bell.path to NOW), PlaylistsJson.decode(file.readText())?.favouriteAdded)
    }

    @Test
    fun `a blank name makes no playlist, and delete, put and forget are stored`() = runBlocking {
        val store = repository()

        assertNull(store.create("   "))
        assertTrue(store.put(roadTrip))
        assertTrue(store.setSongs(listOf(lantern, bell), favourite = true))
        assertTrue(store.forget(setOf(lantern.path)))
        assertEquals(listOf(bell), store.state.first().playlist("p1")?.songs)
        assertEquals(listOf(bell), store.songs.first())
        assertTrue(store.delete("p1"))
        assertEquals(emptyList<Playlist>(), store.state.first().playlists)
        assertTrue(store.setSongs(listOf(bell), favourite = false))
        assertEquals(emptyList<SongRef>(), store.songs.first())
    }

    @Test
    fun `a move is stored at once, in a playlist and in Favourites`() = runBlocking {
        val file = File(folder.root, "playlists.json")
        val store = repository(file)
        assertTrue(store.put(roadTrip.copy(songs = listOf(lantern, bell, water))))
        assertTrue(store.setSongs(listOf(water, bell), favourite = true))

        assertTrue(store.arrange("p1", listOf(water, lantern, bell)))
        assertTrue(store.arrangeFavourites(listOf(bell, water)))

        val stored = checkNotNull(PlaylistsJson.decode(file.readText()))
        assertEquals(listOf(water, lantern, bell), stored.playlist("p1")?.songs)
        assertEquals(listOf(bell, water), stored.favouriteSongs)
        assertEquals(listOf(bell, water), store.songs.first())
    }

    @Test
    fun `lists open while the file cannot be read show what it holds once it can`() = runBlocking {
        val kept = PlaylistsState(listOf(roadTrip), favouriteSongs = listOf(bell))
        // A folder in the file's place cannot be read as one.
        val file = File(folder.root, "playlists.json").apply { mkdir() }
        val shown = withTimeoutOrNull(10_000) {
            repository(file).state.onEach {
                if (file.isDirectory) {
                    file.delete()
                    file.writeText(PlaylistsJson.encode(kept))
                }
            }.take(2).toList()
        }
        assertEquals(listOf(PlaylistsState.UNREADABLE, kept), shown)
    }

    @Test
    fun `a file that is not playlists is kept aside before the store starts over`() = runBlocking {
        val file = File(folder.root, "playlists.json").apply { writeText("{ not playlists") }
        val store = repository(file)

        assertEquals(PlaylistsState(), store.state.first())
        val kept = backupDir.listFiles().orEmpty().filter { it.name.startsWith("playlists-corrupt-") }
        assertEquals(1, kept.size)
        assertArrayEquals("{ not playlists".toByteArray(), kept.single().readBytes())
        assertNotNull(store.create("Road trip"))
        assertFalse(logs.toString(), logs.any { "not playlists" in it })
    }

    @Test
    fun `a copy of an unreadable file that the full disk cuts short is removed again, and the next try makes it whole`() = runBlocking {
        var full = true
        val disk = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
                super.openReadWrite(file, mustCreate, mustExist).let { if (full && file.name.startsWith("playlists-corrupt-")) Full(it) else it }
        }
        var now = NOW
        val serializer = PlaylistsSerializer(backupDir, clock = { now++ }, log = {}, fileSystem = disk)
        val copies = { backupDir.listFiles().orEmpty().filter { it.name.startsWith("playlists-corrupt-") } }

        repeat(3) {
            val failed = runCatching { serializer.readFrom("{ not playlists".byteInputStream()) }.exceptionOrNull()
            assertTrue("$failed", failed is IOException && failed !is CorruptionException)
        }
        assertEquals(emptyList<File>(), copies())

        full = false
        assertTrue(runCatching { serializer.readFrom("{ not playlists".byteInputStream()) }.exceptionOrNull() is CorruptionException)
        assertEquals("{ not playlists", copies().single().readText())
    }

    /** [file] on a disk that takes its first 4 bytes. */
    private class Full(private val file: FileHandle) : FileHandle(true) {
        override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) {
            file.write(fileOffset, array, arrayOffset, 4)
            throw IOException("no space left")
        }
        override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int = file.read(fileOffset, array, arrayOffset, byteCount)
        override fun protectedFlush() = file.flush()
        override fun protectedResize(size: Long) = file.resize(size)
        override fun protectedSize(): Long = file.size()
        override fun protectedClose() = file.close()
    }

    @Test
    fun `only the newest copies of unreadable files are kept`() = runBlocking {
        repeat(PlaylistsSerializer.MAX_BACKUPS + 1) { n -> File(backupDir, "playlists-corrupt-${n + 1}.json").writeText("old $n") }
        val file = File(folder.root, "playlists.json").apply { writeText("[]") }

        repository(file).state.first()

        val kept = backupDir.listFiles().orEmpty().map { it.name }.filter { it.startsWith("playlists-corrupt-") }.sorted()
        assertEquals(PlaylistsSerializer.MAX_BACKUPS, kept.size)
        assertTrue(kept.toString(), "playlists-corrupt-$NOW.json" in kept)
        assertFalse(kept.toString(), "playlists-corrupt-1.json" in kept)
    }

    private companion object {
        const val NOW: Long = 1_800_000_000_000L
    }
}

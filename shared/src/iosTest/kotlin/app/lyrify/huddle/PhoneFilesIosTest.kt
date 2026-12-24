@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.huddle

import app.lyrify.library.FolderSource
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.library.TagsRead
import app.lyrify.settings.HuddleSettings
import app.lyrify.settings.Settings
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.IOException
import okio.Path
import platform.posix.chmod
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The iPhone's parts of song files (I2d-c1) over a Documents folder of its own: what a saved song is called and where it is,
 * and a stored `kjb-docs:/` path opened, gone, out of reach or under another container. On CI only, on the simulator.
 */
class PhoneFilesIosTest {
    private val files = FileSystem.SYSTEM
    private val container = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-files-${Random.nextLong().toULong()}"
    private val documents = container / "Documents"
    private val part = container / "f-lantern.mp3"
    // Never 0xFF, so no MPEG frame: its hash is by its bytes.
    private val bytes = ByteArray(300_000) { (it % 251).toByte() }
    private val lantern = CardSong("Paper Lantern", "Wren", "Harbour Glass", 200_000)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        files.createDirectories(documents)
        files.write(part) { write(bytes) }
    }

    @AfterTest
    fun close() {
        scope.cancel()
        files.deleteRecursively(container)
    }

    private fun repository(source: FolderSource) = LibraryRepository(source, flowOf(Settings()), scope)

    private fun phone(folder: Path = documents, settings: Settings = Settings()): IosPhoneFiles {
        val source = FolderSource(files, folder, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())
        return IosPhoneFiles(container, folder, source, repository(source), flowOf(settings), "Song from a friend")
    }

    private fun write(name: String, content: ByteArray): Path = (documents / name).also { path -> files.write(path) { write(content) } }

    private fun read(path: Path): ByteArray = files.read(path) { readByteArray() }

    private fun names(): List<String> = files.list(documents).map { it.name }.sorted()

    private fun key(content: ByteArray) = "bytes:${content.size}:${content.toByteString().sha256().hex()}"

    @Test
    fun `a received song is saved in Documents under its artist and title and its path is no container's`() = runBlocking {
        val heard = mutableListOf<String>()
        val source = FolderSource(files, documents, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())
        val library = repository(source)
        withTimeout(10.seconds) { library.state.first { it is LibraryState.Ready } }
        val phone = IosPhoneFiles(container, documents, source, library, flowOf(Settings()), "Song from a friend")

        val saved = phone.save(
            part,
            lantern,
            "mp3",
            chosen = { heard.add("chosen $it with ${names()}") },
            moved = { heard.add("moved $it with ${names()}") },
        )

        assertEquals("kjb-docs:/Wren - Paper Lantern.mp3", saved)
        assertEquals(listOf("chosen $saved with []", "moved $saved with [Wren - Paper Lantern.mp3]"), heard)
        assertContentEquals(bytes, read(documents / "Wren - Paper Lantern.mp3"))
        assertTrue(files.exists(part), "the part is SongFiles' to delete")
        assertEquals(listOf(saved), withTimeout(10.seconds) { library.state.first { it is LibraryState.Ready && it.library.songs.isNotEmpty() } as LibraryState.Ready }.library.songs.map { it.ref.path }, "listed without KJB coming back to the front")
    }

    @Test
    fun `a name that leaves the folder or is empty is made a safe one`() = runBlocking {
        val phone = phone()
        assertEquals("kjb-docs:/_.._Wren - Paper_Lantern.mp3", phone.save(part, lantern.copy(title = "Paper/Lantern", artist = "/../Wren"), "mp3"))
        assertEquals("kjb-docs:/Song from a friend.mp3", phone.save(part, lantern.copy(title = " ", artist = null), "mp3"))
    }

    @Test
    fun `a song never takes the place of another`() = runBlocking {
        write("Wren - Paper Lantern.mp3", byteArrayOf(1))
        assertEquals("kjb-docs:/Wren - Paper Lantern (2).mp3", phone().save(part, lantern, "mp3"))
        assertEquals("kjb-docs:/Wren - Paper Lantern (3).mp3", phone().save(part, lantern, "mp3"))
        assertContentEquals(byteArrayOf(1), read(documents / "Wren - Paper Lantern.mp3"))
    }

    @Test
    fun `a save cut short takes the name it wrote down again while that is empty or not there`() = runBlocking {
        val at = "kjb-docs:/Wren - Paper Lantern.mp3"
        assertEquals(at, phone().save(part, lantern, "mp3", at = at), "never made")
        files.write(documents / "Wren - Paper Lantern.mp3") {}
        assertEquals(at, phone().save(part, lantern, "mp3", at = at), "made and still empty")
        assertContentEquals(bytes, read(documents / "Wren - Paper Lantern.mp3"))
        assertEquals("kjb-docs:/Wren - Paper Lantern (2).mp3", phone().save(part, lantern, "mp3", at = at), "a song by now")

        files.createDirectories(documents / "Other")
        for (elsewhere in listOf("kjb-docs:/Other/Tide Bell.mp3", "kjb-docs:/../f-other.mp3", "kjb-docs:/..", "kjb-docs:/", "/storage/emulated/0/Music/kjb/Tide Bell.mp3")) {
            val saved = assertNotNull(phone().save(part, lantern, "mp3", at = elsewhere), elsewhere)
            assertTrue(saved.startsWith("kjb-docs:/Wren - Paper Lantern ("), "$elsewhere: $saved")
        }
        assertFalse(files.exists(container / "f-other.mp3"))
    }

    @Test
    fun `a song whose path could not be written down is not kept`() = runBlocking {
        assertNull(phone().save(part, lantern, "mp3", chosen = { false }))
        assertEquals(emptyList(), names())
        assertNull(phone().save(part, lantern, "mp3", moved = { false }))
        assertEquals(emptyList(), names())
    }

    @Test
    fun `a save that fails leaves nothing behind`() = runBlocking {
        assertNull(phone().save(container / "gone.mp3", lantern, "mp3"))
        assertEquals(emptyList(), names())
        chmod(documents.toString(), 0x140u) // 0500
        try {
            assertNull(phone().save(part, lantern, "mp3"))
        } finally {
            chmod(documents.toString(), 0x1C0u) // 0700
        }
        assertEquals(emptyList(), names())
    }

    @Test
    fun `a song sent from one container is the same song under another as after an update`() = runBlocking {
        write("Tide Bell.mp3", bytes)
        val path = "kjb-docs:/Tide Bell.mp3"
        val before = assertNotNull(phone().stored(path))
        val moved = container / "Documents of another container"
        files.atomicMove(documents, moved)

        val phone = phone(moved)
        val after = assertNotNull(phone.stored(path))
        assertEquals(bytes.size.toLong() to before.modifiedAt, after.size to after.modifiedAt)
        assertTrue(after.modifiedAt > 0)
        assertContentEquals(bytes, after.read { song -> ByteArray(bytes.size).also { song.read(0, it) } })
        assertContentEquals(bytes.copyOfRange(200_000, 200_100), after.read { song -> ByteArray(100).also { song.read(200_000, it) } })
        assertEquals(key(bytes), phone.hash(path, after.size))
        assertTrue(phone.isFile(path))
    }

    @Test
    fun `a song gone has no size and one out of reach says nothing of itself`() {
        write("Tide Bell.mp3", bytes)
        val phone = phone()
        for (path in listOf("kjb-docs:/Gone.mp3", "kjb-docs:/No folder/Gone.mp3", "kjb-docs:/../f-lantern.mp3", "kjb-docs:/", "/storage/emulated/0/Music/Tide Bell.mp3")) {
            assertEquals(0L to 0L, phone.stored(path)?.let { it.size to it.modifiedAt }, path)
            assertFalse(phone.isFile(path), path)
        }
        chmod(documents.toString(), 0u)
        try {
            assertNull(phone.stored("kjb-docs:/Tide Bell.mp3"))
            assertFalse(phone.isFile("kjb-docs:/Tide Bell.mp3"))
        } finally {
            chmod(documents.toString(), 0x1C0u) // 0700
        }
        assertEquals(bytes.size.toLong(), phone.stored("kjb-docs:/Tide Bell.mp3")?.size)
    }

    @Test
    fun `a song there but not to be read yet keeps its size and its bytes wait`() = runBlocking {
        val path = write("Tide Bell.mp3", bytes)
        val phone = phone()
        chmod(path.toString(), 0u)
        val stored = assertNotNull(phone.stored("kjb-docs:/Tide Bell.mp3"))
        assertEquals(bytes.size.toLong(), stored.size)
        assertFailsWith<IOException> { stored.read { it.read(0, ByteArray(1)) } }
        assertNull(phone.hash("kjb-docs:/Tide Bell.mp3", stored.size))
        chmod(path.toString(), 0x180u) // 0600
        assertEquals(bytes[0], stored.read { song -> ByteArray(1).also { song.read(0, it) } }[0])
    }

    @Test
    fun `a song is looked up again as it is opened so one swapped for a link out of Documents is not read`() {
        val path = write("Tide Bell.mp3", bytes)
        val stored = assertNotNull(phone().stored("kjb-docs:/Tide Bell.mp3"))
        files.delete(path)
        files.createSymlink(path, part)
        assertFailsWith<IOException> { stored.read { it.read(0, ByteArray(1)) } }
    }

    @Test
    fun `a song that ends early is an error and never zeros`() {
        write("Tide Bell.mp3", bytes)
        val stored = assertNotNull(phone().stored("kjb-docs:/Tide Bell.mp3"))
        assertFailsWith<IOException> { stored.read { it.read(bytes.size - 10L, ByteArray(11)) } }
    }

    @Test
    fun `the same audio is the first whole match and another size has no hash`() = runBlocking {
        write("Tide Bell.mp3", bytes)
        write("Tide Bell (live).mp3", bytes.copyOf().also { it[150_000] = (it[150_000] + 1).toByte() })
        write("Longer.mp3", bytes + 1)
        val phone = phone()
        val paths = listOf("Tide Bell (live)", "Longer", "Gone", "Tide Bell").map { "kjb-docs:/$it.mp3" }
        assertEquals(paths.last(), phone.sameAudio(paths, key(bytes)))
        assertEquals(part.toString(), phone.sameAudio(listOf(part.toString()), key(bytes)), "a Camp's copy, by its own path")
        assertNull(phone.sameAudio(paths.dropLast(1), key(bytes)))
        assertEquals(key(bytes), phone.hash(part.toString(), bytes.size.toLong()), "a part, by its own path")
        assertNull(phone.hash(part.toString(), bytes.size + 1L))
    }

    @Test
    fun `the disk has room for a small song and none for one larger than it`() {
        assertTrue(phone().room(1))
        assertFalse(phone().room(Long.MAX_VALUE / 2))
        assertTrue(phone().canSave())
    }

    @Test
    fun `the library's songs are none when it is empty and unknown when it could not be read`() = runBlocking {
        assertEquals(emptyList(), withTimeout(10.seconds) { phone().songs() })
        assertNull(withTimeout(10.seconds) { phone(container / "Not there").songs() })
        write("Tide Bell.mp3", bytes)
        assertEquals("Tide Bell", withTimeout(10.seconds) { phone().song(SongRef("kjb-docs:/Tide Bell.mp3")) }?.title)
    }

    @Test
    fun `the Huddle settings are the iPhone's`() = runBlocking {
        val phone = phone(settings = Settings(huddle = HuddleSettings(wifiOnly = true, askFirst = false, autoDownload = false)))
        assertEquals(listOf(true, false, false), listOf(phone.wifiOnly(), phone.askFirst(), phone.autoDownload()))
        assertEquals(listOf(false, true, true), phone().run { listOf(wifiOnly(), askFirst(), autoDownload()) })
    }
}

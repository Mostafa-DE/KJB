@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.huddle

import app.lyrify.data.LyricsStatus
import app.lyrify.data.writeSynced
import app.lyrify.library.FolderSource
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.TagsRead
import app.lyrify.library.originOf
import app.lyrify.player.QueueBook
import app.lyrify.settings.HuddleSettings
import app.lyrify.settings.ReceivedSongs
import app.lyrify.settings.Settings
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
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
    // A song of four records and a little, and the part it arrives in, in a folder not made yet.
    private val song = Random(14).nextBytes(4 * FileSeal.RECORD_BYTES + 10)
    private val arrived = container / "received" / "F1.mp3"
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

    /** The runs of [phone]'s uploads and downloads, as they are asked for. */
    private val runs = Channel<Pair<String, Boolean>>(Channel.UNLIMITED)
    private val jobs = SongFileJobs(scope, MutableStateFlow(FileNetwork.WIFI), MutableStateFlow(true), log = {}) { fileId, sending, _, _ ->
        runs.send(fileId to sending)
        FileStep.DONE
    }

    private fun phone(folder: Path = documents, settings: Settings = Settings(), disk: FileSystem = files): IosPhoneFiles {
        val source = FolderSource(files, folder, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())
        return IosPhoneFiles(container, folder, source, repository(source), flowOf(settings), jobs, "Song from a friend", disk, flowOf(QueueBook()), flowOf(PlaylistsState()), { false })
    }

    private fun IosPhoneFiles.arriving(keep: Boolean = true, waitMs: Long = 5_000) = arrival(arrived.toString(), song.size.toLong(), keep, waitMs, window = 2)

    private fun SongArrival.put(record: Int) = put(record, song.copyOfRange(record * FileSeal.RECORD_BYTES, minOf(song.size, (record + 1) * FileSeal.RECORD_BYTES)))

    private fun SongArrival.bytes(position: Long, length: Int): ByteArray = ByteArray(length).let { it.copyOf(read(position, it, 0, length)) }

    private fun write(name: String, content: ByteArray): Path = (documents / name).also { path -> files.write(path) { write(content) } }

    private fun read(path: Path): ByteArray = files.read(path) { readByteArray() }

    private fun names(): List<String> = files.list(documents).map { it.name }.sorted()

    private fun key(content: ByteArray) = "bytes:${content.size}:${content.toByteString().sha256().hex()}"

    @Test
    fun `the book a part and its map are marked readable while locked before anything is in them`() {
        val marked = mutableListOf<String>()
        val kept = UnlockedFiles { marked += "${it.name} ${files.metadata(it).size}" }
        val source = FolderSource(files, documents, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())
        val arrival = IosPhoneFiles(container, documents, source, repository(source), flowOf(Settings()), jobs, "Song from a friend", kept, flowOf(QueueBook()), flowOf(PlaylistsState()), { false }).arriving()

        arrival.put(0)
        arrival.keepMap()
        writeSynced(kept, container / "huddle-files.json.new", bytes)
        arrival.close()

        assertEquals(listOf("F1.mp3 0", "F1.mp3.got 0", "huddle-files.json.new 0"), marked)
        assertContentEquals(bytes, read(container / "huddle-files.json.new"))
    }

    @Test
    fun `a received song is saved in Documents under its artist and title and its path is no container's`() = runBlocking {
        val heard = mutableListOf<String>()
        val source = FolderSource(files, documents, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())
        val library = repository(source)
        withTimeout(10.seconds) { library.state.first { it is LibraryState.Ready } }
        val phone = IosPhoneFiles(container, documents, source, library, flowOf(Settings()), jobs, "Song from a friend", files, flowOf(QueueBook()), flowOf(PlaylistsState()), { false })

        val saved = phone.save(
            part,
            lantern,
            "mp3",
            chosen = { heard.add("chosen $it with ${names()}") },
            moved = { heard.add("moved $it with ${names()}") },
        )

        assertEquals("kjb-docs:/Wren - Paper Lantern.mp3", saved)
        assertEquals(listOf("chosen $saved with [.Wren - Paper Lantern.mp3.part]", "moved $saved with [Wren - Paper Lantern.mp3]"), heard)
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
    fun `a title with its accents put together and one with them apart are one name to the disk`() = runBlocking {
        assertEquals("kjb-docs:/Wren - Caf\u00E9 Lantern.mp3", phone().save(part, lantern.copy(title = "Caf\u00E9 Lantern"), "mp3"))
        assertEquals("kjb-docs:/Wren - Caf\u00E9 Lantern (2).mp3", phone().save(part, lantern.copy(title = "Cafe\u0301 Lantern"), "mp3"))
        assertEquals(2, names().size)
    }

    @Test
    fun `a title that grows as it is put in one form is cut to size after it`() = runBlocking {
        val made = mutableListOf<String>()
        // U+09DF has 3 bytes, and 6 in NFC, which writes it as two characters.
        assertEquals("kjb-docs:/${"\u09AF\u09BC".repeat(33)}.mp3", phone(disk = UnlockedFiles { made += it.name }).save(part, lantern.copy(title = "\u09DF".repeat(66), artist = null), "mp3"))
        assertTrue(made.single().encodeToByteArray().size <= 255, "the hidden copy's name fits the disk: $made")
    }

    @Test
    fun `a save cut short takes the name it wrote down again while no file has it`() = runBlocking {
        val at = "kjb-docs:/Wren - Paper Lantern.mp3"
        assertEquals(at, phone().save(part, lantern, "mp3", at = at))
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
        // 0500: no name can be taken in it. The simulator is no root, which would save all the same and fail this.
        chmod(documents.toString(), 0x140u)
        try {
            assertNull(phone().save(part, lantern, "mp3"))
        } finally {
            chmod(documents.toString(), 0x1C0u) // 0700
        }
        assertEquals(emptyList(), names())
    }

    @Test
    fun `a save whose last step fails leaves nothing behind`() = runBlocking {
        val hidden = documents / ".Wren - Paper Lantern.mp3.part"
        assertNull(phone().save(part, lantern, "mp3", chosen = { files.delete(hidden, mustExist = true); true }))
        assertEquals(emptyList(), names())
    }

    @Test
    fun `a file that takes the name as a song is saved stays and the song gets the next one`() = runBlocking {
        val chosen = mutableListOf<String>()
        val saved = phone().save(part, lantern, "mp3", chosen = {
            if (chosen.isEmpty()) write("Wren - Paper Lantern.mp3", ByteArray(0))
            chosen.add(it)
        })
        assertEquals("kjb-docs:/Wren - Paper Lantern (2).mp3", saved)
        assertEquals(listOf("kjb-docs:/Wren - Paper Lantern.mp3", saved), chosen, "each written down before it is taken")
        assertContentEquals(ByteArray(0), read(documents / "Wren - Paper Lantern.mp3"))
        assertContentEquals(bytes, read(documents / "Wren - Paper Lantern (2).mp3"))
        assertEquals(2, names().size)
    }

    @Test
    fun `what a save cut short left goes as KJB starts and nothing else does`() = runBlocking {
        for (left in listOf(".Wren - Paper Lantern.mp3.part", ".Tide Bell.mp3.part", ".Auk - Ember Gate.lrc.part")) write(left, bytes)
        write("Tide Bell.mp3", byteArrayOf(1))
        val kept = listOf(".hidden", "Harbour.part", "Quiet Pier.mp3").onEach { write(it, ByteArray(0)) }
        phone().clearCutShort()
        assertEquals((kept + "Tide Bell.mp3").sorted(), names())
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
        val source = FolderSource(files, documents, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())
        assertTrue(IosPhoneFiles(container / "Not there", documents, source, repository(source), flowOf(Settings()), jobs, "Song from a friend", files, flowOf(QueueBook()), flowOf(PlaylistsState()), { false }).room(1), "not known is not none")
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
        val phone = phone(settings = Settings(huddle = HuddleSettings(wifiOnly = true, askFirst = false, received = ReceivedSongs.ASK_FIRST)))
        assertEquals(listOf(true, false, ReceivedSongs.ASK_FIRST), listOf(phone.wifiOnly(), phone.askFirst(), phone.receivedSongs()))
        assertEquals(listOf(false, true, ReceivedSongs.LISTEN_FIRST), phone().run { listOf(wifiOnly(), askFirst(), receivedSongs()) })
    }

    @Test
    fun `a song arrives in its records and a read waits for one not here which is fetched first`() = runBlocking {
        val arrival = phone().arriving()
        assertEquals(5, arrival.records)
        arrival.put(0)
        arrival.put(4)
        assertContentEquals(song.copyOfRange(10, 110), arrival.bytes(10, 100))
        assertContentEquals(song.copyOfRange(song.size - 5, song.size), arrival.bytes(song.size - 5L, 100), "the last record ends with the song")
        assertEquals(50, arrival.bytes(FileSeal.RECORD_BYTES - 50L, 200).size, "never into a record not here")
        assertEquals(-1, arrival.read(song.size.toLong(), ByteArray(1), 0, 1))

        val seen = arrival.moved.value
        val read = async(Dispatchers.IO) { arrival.bytes(2L * FileSeal.RECORD_BYTES + 5, 64) }
        withTimeout(10.seconds) { arrival.moved.first { it >= seen + 2 } }
        assertEquals(2, arrival.next())
        assertTrue(read.isActive)
        arrival.put(2)
        assertContentEquals(song.copyOfRange(2 * FileSeal.RECORD_BYTES + 5, 2 * FileSeal.RECORD_BYTES + 69), withTimeout(10.seconds) { read.await() })
    }

    @Test
    fun `a record that does not come is an error and so is one of a song that will not come`() = runBlocking {
        // Not in this test's own scope, which would wait for a read that never ends.
        val late = scope.async(Dispatchers.IO) { runCatching { phone().arriving(waitMs = 50).bytes(0, 10) } }
        assertTrue(withTimeout(10.seconds) { late.await() }.exceptionOrNull() is IOException)
        val arrival = phone().arriving(waitMs = 60_000)
        val seen = arrival.moved.value
        val read = async(Dispatchers.IO) { runCatching { arrival.bytes(0, 10) } }
        withTimeout(10.seconds) { arrival.moved.first { it > seen } }
        arrival.failed = true
        assertTrue(withTimeout(10.seconds) { read.await() }.exceptionOrNull() is IOException)
        arrival.put(0)
        assertFalse(arrival.has(0))
    }

    @Test
    fun `a run a full disk stopped is tried again and its song arrives whole`() = runBlocking {
        val full = MutableStateFlow(true)
        val arrival = phone(disk = object : ForwardingFileSystem(files) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
                if (full.value) throw IOException("no space left") else super.openReadWrite(file, mustCreate, mustExist)
        }).arriving()
        val begun = Channel<Unit>(Channel.UNLIMITED)
        val here = CompletableDeferred<Unit>()
        val jobs = SongFileJobs(scope, MutableStateFlow(FileNetwork.WIFI), MutableStateFlow(true), log = {}, retryMs = 50) { _, _, _, _ ->
            begun.send(Unit)
            (0 until arrival.records).forEach { arrival.put(it) }
            here.complete(Unit)
            FileStep.DONE
        }
        jobs.receive("F1", wifiOnly = false, follow = false)
        withTimeout(10.seconds) { repeat(2) { begun.receive() } }
        assertFalse(here.isCompleted)
        full.value = false
        withTimeout(10.seconds) { here.await() }
        assertContentEquals(song, read(arrived))
    }

    @Test
    fun `a song goes on arriving in the next run from the records its map says are on the disk`() {
        val first = phone().arriving()
        first.put(0)
        first.put(3)
        first.keepMap()
        first.put(1)
        first.close()
        val next = phone().arriving()
        assertEquals(listOf(true, false, false, true, false), (0 until next.records).map(next::has))
        assertEquals(1, next.next())
        assertEquals(2, next.runEnd(1))
        listOf(1, 2, 4).forEach { next.put(it) }
        assertTrue(next.complete)
        assertContentEquals(song, read(arrived))

        files.delete(arrived)
        assertEquals(0, phone().arriving().count, "a map with no part beside it promises nothing")
    }

    @Test
    fun `a part deleted while it is read goes once its reader lets go and nothing comes back`() {
        val arrival = phone().arriving()
        (0 until arrival.records).forEach { arrival.put(it) }
        arrival.keepMap()
        val map = container / "received" / "F1.mp3.got"
        assertTrue(files.exists(map))
        arrival.hold()
        assertContentEquals(song.copyOfRange(0, 10), arrival.bytes(0, 10))
        arrival.delete()
        assertTrue(files.exists(arrived))
        assertContentEquals(song.copyOfRange(20, 30), arrival.bytes(20, 10))
        arrival.release()
        arrival.put(0)
        arrival.keepMap()
        assertFalse(files.exists(arrived))
        assertFalse(files.exists(map))
        assertFailsWith<IOException> { arrival.bytes(0, 10) }
        assertFalse(files.exists(arrived), "never made anew")
    }

    @Test
    fun `a song with no room on the disk arrives in memory alone`() {
        val arrival = phone().arriving(keep = false)
        arrival.put(0)
        arrival.put(1)
        assertNull(arrival.next(), "the window is full")
        assertContentEquals(song.copyOfRange(FileSeal.RECORD_BYTES, FileSeal.RECORD_BYTES + 10), arrival.bytes(FileSeal.RECORD_BYTES.toLong(), 10))
        assertEquals(2, arrival.next())
        arrival.keepMap()
        arrival.close()
        assertFalse(arrival.has(1))
        assertFalse(files.exists(container / "received"))
    }

    @Test
    fun `a saved song is read by its library path and is never made when it is gone`() {
        write("Tide Bell.mp3", song)
        fun saved(name: String) = phone().arrival("kjb-docs:/$name", song.size.toLong(), keep = true, waitMs = 50, whole = true)
        val tide = saved("Tide Bell.mp3")
        assertTrue(tide.complete)
        assertContentEquals(song.copyOfRange(100, 200), tide.bytes(100, 100))
        assertFailsWith<IOException> { saved("Gone.mp3").bytes(0, 10) }
        assertEquals(listOf("Tide Bell.mp3"), names())
    }

    @Test
    fun `an upload and a download asked for are run`() = runBlocking {
        val phone = phone()
        phone.sendLater("F1")
        assertEquals("F1" to true, withTimeout(10.seconds) { runs.receive() })
        phone.receiveLater("F2", wifiOnly = true)
        assertEquals("F2" to false, withTimeout(10.seconds) { runs.receive() })
    }

    @Test
    fun `a friend's lyrics are written beside the saved song and go along when it is sent on`() = runBlocking {
        write("Wren - Paper Lantern.mp3", bytes)
        val phone = phone()
        val path = "kjb-docs:/Wren - Paper Lantern.mp3"
        assertNull(phone.lyricsOf(path, lantern.durationMs))
        phone.lyrics(path, lantern, null)
        assertEquals(listOf("Wren - Paper Lantern.mp3"), names(), "none came, none are looked up")

        val sent = assertNotNull(Messages.lyrics("[00:10.00]Paper lantern\n[00:14.50]Over the harbour\n[00:19.00]Low tide", lantern.durationMs, status = null))
        phone.lyrics(path, lantern, sent)
        assertEquals(listOf("Wren - Paper Lantern.lrc", "Wren - Paper Lantern.mp3"), names())
        assertEquals(sent, phone.lyricsOf(path, lantern.durationMs))
    }

    @Test
    fun `a friend's lyrics go when their song is deleted and the person's own stay`() = runBlocking {
        write("Tide Bell.mp3", bytes)
        write("Low Sun.mp3", bytes)
        write("Low Sun.lrc", "mine".encodeToByteArray())
        val sent = assertNotNull(Messages.lyrics("[00:10.00]Tide bell\n[00:14.50]Over the harbour\n[00:19.00]Low tide", lantern.durationMs, status = null))
        phone().lyrics("kjb-docs:/Tide Bell.mp3", lantern, sent)
        assertEquals(listOf("Low Sun.lrc", "Low Sun.mp3", "Tide Bell.lrc", "Tide Bell.mp3"), names())

        val source = FolderSource(files, documents, { _, song, _ -> TagsRead.Read(song) }, emptyFlow(), originOf = ::originOf)
        assertEquals(0, source.delete((source.read() as SongsRead.Songs).songs)?.left)
        assertEquals(listOf("Low Sun.lrc"), names())
    }

    @Test
    fun `lyrics already beside a song stay and ones that do not fit it or whose song is gone are not written`() = runBlocking {
        write("Tide Bell.mp3", bytes)
        val mine = write("Tide Bell.lrc", "mine".encodeToByteArray())
        write("Low Sun.mp3", bytes)
        val sent = assertNotNull(Messages.lyrics("[00:10.00]Tide bell\n[00:14.50]Over the harbour\n[00:19.00]Low tide", lantern.durationMs, status = null))
        phone().lyrics("kjb-docs:/Tide Bell.mp3", lantern, sent)
        assertContentEquals("mine".encodeToByteArray(), read(mine))
        write("Quiet Pier.mp3", bytes)
        val empty = write("Quiet Pier.lrc", ByteArray(0))
        phone().lyrics("kjb-docs:/Quiet Pier.mp3", lantern, sent)
        assertContentEquals(ByteArray(0), read(empty), "an empty one too")
        phone().lyrics("kjb-docs:/Low Sun.mp3", lantern, CardLyrics("no times", LyricsStatus.SYNCED))
        phone().lyrics("kjb-docs:/Gone.mp3", lantern, sent)
        assertEquals(listOf("Low Sun.mp3", "Quiet Pier.lrc", "Quiet Pier.mp3", "Tide Bell.lrc", "Tide Bell.mp3"), names())
    }
}

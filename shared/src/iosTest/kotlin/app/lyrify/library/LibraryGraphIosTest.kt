@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package app.lyrify.library

import app.lyrify.NormalForm
import app.lyrify.books.BookMarks
import app.lyrify.books.FileChapters
import app.lyrify.books.IosBooks
import app.lyrify.books.bookFixtures
import app.lyrify.books.patch
import app.lyrify.books.quickTimeChapters
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.lyrics.LyricsTagFixtures
import app.lyrify.normalize
import app.lyrify.player.CoverFound
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerCore
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.fixture
import app.lyrify.player.mainUntil
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.TagFixtures
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import okio.use
import platform.AVFoundation.AVAssetResourceLoader
import platform.AVFoundation.AVAssetResourceLoaderDelegateProtocol
import platform.AVFoundation.AVAssetResourceLoadingRequest
import platform.AVFoundation.AVKeyValueStatusCancelled
import platform.AVFoundation.AVMetadataCommonKeyAlbumName
import platform.AVFoundation.AVMetadataCommonKeyArtist
import platform.AVFoundation.AVMetadataCommonKeyTitle
import platform.AVFoundation.AVMetadataItem
import platform.AVFoundation.AVMetadataKeySpaceQuickTimeUserData
import platform.AVFoundation.AVMetadataKeySpaceiTunes
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.commonKey
import platform.AVFoundation.key
import platform.AVFoundation.keySpace
import platform.AVFoundation.metadata
import platform.AVFoundation.resourceLoader
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSURL
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_time
import platform.posix.QOS_CLASS_UTILITY
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** The iPhone's library graph and its tag reader (I4d) over a folder of its own. On CI only, on the simulator. */
class LibraryGraphIosTest {
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-library-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }
    private val read = mutableListOf<String>()
    private val lock = SynchronizedObject()
    private var nextLook = IosLibraryGraph.NEXT_LOOK
    private var asRead: (Song) -> Unit = {}
    private val lazyGraph = lazy {
        IosLibraryGraph(folder, { path, song, _ ->
            asRead(song)
            TagsRead.Read(song).also { synchronized(lock) { read += path.name } }
        }, flowOf(Settings()), nextLook = nextLook)
    }
    private val graph by lazyGraph
    private val tagged = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags"

    @AfterTest
    fun close() = runBlocking {
        if (lazyGraph.isInitialized()) graph.close()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    private fun write(name: String, bytes: ByteArray = name.encodeToByteArray()): Path = (folder / name).also { path -> FileSystem.SYSTEM.write(path) { write(bytes) } }

    private fun bytes(path: Path): ByteArray = FileSystem.SYSTEM.read(path) { readByteArray() }

    /** A real picture, a tagged song's, that has [name] in a comment, and more comments till it is of [size] bytes at least. */
    private fun jpeg(name: String, size: Int = 0): ByteArray {
        val real = assertNotNull(AvTagReader().artwork(tagged / "northbound-tide.m4a"))
        fun Buffer.comment(bytes: ByteArray) = writeShort(0xFFFE).writeShort(bytes.size + 2).write(bytes)
        // Its first 20 bytes are the start and JFIF's own segment, which comes before any other.
        val made = Buffer().write(real, 0, 20).comment(name.encodeToByteArray())
        while (made.size < size) made.comment(ByteArray(60_000))
        return made.write(real, 20, real.size - 20).readByteArray()
    }

    /** The name [jpeg] gave the picture. */
    private fun nameIn(jpeg: ByteArray): String = jpeg.decodeToString(24, 22 + jpeg[23])

    /** An MP3 whose cover is [picture]. */
    private fun mp3(picture: ByteArray): ByteArray =
        TagFixtures.id3v2(LyricsTagFixtures.frame("APIC", byteArrayOf(0) + "image/jpeg".encodeToByteArray() + byteArrayOf(0, 3, 0) + picture), version = 4) + bytes(fixture("first-44-mono.mp3"))

    private fun songs(tags: TagReader): List<Song> = (FolderSource(FileSystem.SYSTEM, folder, tags, emptyFlow()).read() as SongsRead.Songs).songs

    /** What a song lists, and what AVFoundation gave for it should that be wrong. Returns the items the reader loaded. */
    private fun assertTags(expected: String, path: Path): List<AVMetadataItem> {
        val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path.toString()), options = null)
        val song = (AvTagReader { asset }.read(path, songs({ _, song, _ -> TagsRead.Read(song) }).single { it.fileName == path.name }, 10_000) as? TagsRead.Read)?.song
        val items = asset.metadata.map { it as AVMetadataItem }
        val given = items.map { it.identifier ?: "${it.key()} of ${it.keySpace()}" }
        assertEquals(expected, song?.run { "$title, $artist, $album, $albumArtist, $track, $disc, $year, $genre" }, "${path.name}: $given")
        return items
    }

    /** KJB comes to the front, again until it has [count] songs: the repository listens on a thread of its own, from when isn't told. */
    private suspend fun titlesInFront(count: Int): List<String> = withTimeout(20.seconds) {
        var found: List<String>? = null
        while (found == null) {
            NSNotificationCenter.defaultCenter.postNotificationName(checkNotNull(UIApplicationWillEnterForegroundNotification), null)
            found = withTimeoutOrNull(3.seconds) { titles(count) }
        }
        found
    }

    private suspend fun titles(count: Int): List<String> = withTimeout(10.seconds) {
        graph.repository.state.first { it is LibraryState.Ready && it.library.all.size == count }.let { (it as LibraryState.Ready).library.all.map(Song::title).sorted() }
    }

    @Test
    fun `a song added in the Files app is listed when KJB comes back to the front and only its tags are read`() = runBlocking {
        // Without the graph's own looks, so only the front can find each song.
        nextLook = Duration.INFINITE
        titles(0)
        write("Tide Bell.mp3")
        assertEquals(listOf("Tide Bell"), titlesInFront(1))

        write("Paper Lantern.mp3")
        assertEquals(listOf("Paper Lantern", "Tide Bell"), titlesInFront(2))
        assertEquals(listOf("Tide Bell.mp3", "Paper Lantern.mp3"), read)
    }

    @Test
    fun `a song still being copied and the next one are listed whole while KJB stays in front`() = runBlocking {
        // The rest comes while the first part is being read, and is told to nobody: only the graph's own next look can find it.
        asRead = { song ->
            if (song.sizeBytes == 10L) {
                write("Tide Bell.mp3", ByteArray(20))
                write("Paper Lantern.mp3")
            }
        }
        write("Tide Bell.mp3", ByteArray(10))
        assertEquals(listOf("Paper Lantern", "Tide Bell"), titles(2))
        assertEquals(listOf("Paper Lantern.mp3", "Tide Bell.mp3", "Tide Bell.mp3"), read.sorted())
        assertEquals(20L, (graph.repository.state.value as LibraryState.Ready).library.all.single { it.title == "Tide Bell" }.sizeBytes)
    }

    @Test
    fun `a song nothing tells of is listed once a look is asked for`() = runBlocking {
        nextLook = Duration.INFINITE
        titles(0)
        write("Tide Bell.mp3")
        assertNull(withTimeoutOrNull(1.seconds) { titles(1) })

        graph.repository.look()
        assertEquals(listOf("Tide Bell"), titles(1))
    }

    private val core = PlayerCore(
        object : QueueStorage {
            override suspend fun load() = QueueBook() to Repeat.OFF
            override suspend fun saveBook(book: QueueBook) = true
            override suspend fun savePlace(place: PlaybackPlace) = Unit
        },
        CoroutineScope(Dispatchers.Unconfined),
        wall = { 0 },
    )

    /** [song] deleted while the main queue runs, where the queues change. */
    private fun delete(song: Song): Deleted? {
        val work = graph.scope.async { graph.delete(listOf(song), core, IosPlaylists.store { folder / ".KJB" }) }
        assertTrue(mainUntil { work.isCompleted }, "the delete never ended")
        // One that failed throws here: null is a song that changed.
        return runBlocking { work.await() }
    }

    @Test
    fun `a song that changed since it was listed is read again at once so the next try deletes it and one gone already is deleted`() {
        nextLook = Duration.INFINITE
        write("Tide Bell.mp3", ByteArray(10))
        fun listed() = (graph.repository.state.value as? LibraryState.Ready)?.library?.all
        try {
            val short = runBlocking { titles(1); listed()!!.single() }
            write("Tide Bell.mp3", ByteArray(20))
            assertNull(delete(short))
            assertTrue(mainUntil { listed()?.singleOrNull()?.sizeBytes == 20L }, "not read again: ${listed()}")
            assertEquals(Deleted(listOf(short.ref), left = 0), delete(listed()!!.single()))
            assertTrue(mainUntil { listed()?.isEmpty() == true }, "still listed: ${listed()}")

            write("Paper Lantern.mp3")
            graph.repository.look()
            val gone = runBlocking { titles(1); listed()!!.single() }
            FileSystem.SYSTEM.delete(folder / "Paper Lantern.mp3")
            assertEquals(Deleted(listOf(gone.ref), left = 0), delete(gone))
            assertTrue(mainUntil { listed()?.isEmpty() == true }, "its row stays: ${listed()}")
        } finally {
            runBlocking { IosPlaylists.close() }
        }
    }

    @Test
    fun `a deleted song leaves the library at once and the playlists and the queue where the next song plays`() {
        // Without the graph's own looks, so only the delete can have the folder read again.
        nextLook = Duration.INFINITE
        write("Tide Bell.mp3")
        write("Paper Lantern.mp3")
        write("Auk - Kite.mp3")
        val (kite, lantern, bell) = runBlocking { titles(3); (graph.repository.state.value as LibraryState.Ready).library.all.sortedBy(Song::title) }
        core.change { QueueBook(listOf(Queue("q", QueueSource(SourceKind.SONGS, "songs", "Songs"), listOf(kite, bell, lantern).mapIndexed { at, song -> QueueItem(at + 1L, song.ref) }, index = 1, positionMs = 9_000)), currentId = "q") }
        try {
            runBlocking {
                IosPlaylists.store { folder / ".KJB" }
                assertNotNull(IosPlaylists.store().create("Night Ferry", listOf(lantern.ref, bell.ref)))
                assertTrue(IosPlaylists.store().update { it.copy(favouriteSongs = listOf(bell.ref)) })
            }

            assertEquals(Deleted(listOf(bell.ref), left = 0), delete(bell))
            assertFalse(FileSystem.SYSTEM.exists(folder / "Tide Bell.mp3"))
            val queue = core.book.value.queues.single()
            assertEquals(listOf(kite.ref, lantern.ref), queue.items.map { it.song })
            assertEquals(lantern.ref to 0L, queue.current?.song to queue.positionMs)
            assertEquals(1, core.book.value.jumps, "the player is sent there")
            val kept = runBlocking { IosPlaylists.store().state.first { it.playlists.isNotEmpty() } }
            assertEquals(listOf(lantern.ref) to emptyList(), kept.playlists.single().songs to kept.favouriteSongs)
            assertEquals(listOf("Auk - Kite", "Paper Lantern"), runBlocking { titles(2) })
        } finally {
            runBlocking { IosPlaylists.close() }
        }
    }

    @Test
    fun `KJB's songs are in the app's Documents folder`() {
        val phones = IosLibraryGraph.documents(IosHuddleGraph.kjbFolder())
        assertTrue(phones.toString().endsWith("/Documents") && !phones.toString().startsWith(IosHuddleGraph.kjbFolder().toString()), phones.toString())
        assertEquals(phones, IosLibraryGraph.documents())
        assertEquals(folder / "Documents", IosLibraryGraph.documents(folder), "a test's own")
    }

    private fun closeBooks() {
        val work = IosBooks.close() ?: return
        assertTrue(mainUntil { work.isCompleted }, "books not closed")
    }

    @Test
    fun `an empty folder gets one file that says what it is for and which is no song`() = runBlocking {
        fun names() = FileSystem.SYSTEM.list(folder).map { it.name }
        FileSystem.SYSTEM.createDirectory(folder / ".Trash")
        IosLibraryGraph.putHint(folder)
        assertEquals(listOf(".Trash", "Put your songs here.txt"), names())
        assertEquals(emptyList(), songs { _, song, _ -> TagsRead.Read(song) })

        // Never over what is there, and not again beside a song.
        FileSystem.SYSTEM.write(folder / "Put your songs here.txt") { writeUtf8("mine") }
        IosLibraryGraph.putHint(folder)
        assertEquals("mine", FileSystem.SYSTEM.read(folder / "Put your songs here.txt") { readUtf8() })
        FileSystem.SYSTEM.delete(folder / "Put your songs here.txt")
        write("Tide Bell.mp3")
        IosLibraryGraph.putHint(folder)
        assertEquals(listOf(".Trash", "Tide Bell.mp3"), names())
    }

    @Test
    fun `a folder that cannot be listed gets no file and stops nothing`() {
        assertNull(runCatching { IosLibraryGraph.putHint(folder / "gone") }.exceptionOrNull())
        assertEquals(emptyList(), FileSystem.SYSTEM.list(folder))
    }

    @Test
    fun `KJB has one library over the folder it was first given until it is let go`() = runBlocking {
        IosSettings.close()
        // Its dot keeps it out of the songs, and of what putHint finds there.
        IosSettings.store { folder / ".KJB" }
        closeBooks()
        val books = IosBooks.store { folder / ".KJB" }
        try {
            write("Tide Bell.mp3")
            val made = IosLibraryGraph.graph { folder }
            assertSame(made, IosLibraryGraph.graph { folder / "another" })
            // The books are read on the main queue, so it runs meanwhile.
            fun library() = (made.repository.state.value as? LibraryState.Ready)?.library
            assertTrue(mainUntil { library() != null }, "not read")
            val song = library()!!.all.single()
            assertEquals("Tide Bell", song.title)
            assertNull(library()!!.bookOf(song.path))
            books.change { it.copy(marks = BookMarks(songs = setOf(song.path))) }
            assertTrue(mainUntil { library()?.bookOf(song.path) != null }, "marked a book, still a song")
            IosLibraryGraph.close()
            assertNotSame(made, IosLibraryGraph.graph { folder })
            IosLibraryGraph.close()

            // A start with nothing in the folder.
            FileSystem.SYSTEM.delete(folder / "Tide Bell.mp3")
            IosLibraryGraph.graph { folder }
            withTimeout(10.seconds) { while (!FileSystem.SYSTEM.exists(folder / "Put your songs here.txt")) delay(20) }
        } finally {
            IosLibraryGraph.close()
            closeBooks()
            IosSettings.close()
        }
    }

    @Test
    fun `a tagged song in each format lists with its tags`() {
        val names = listOf("paper-comet-v23.mp3" to "Paper Comet, Mira Solen, Glass Harbour Sessions, Mira Solen, 1", "lanterns-over-kelp-v24.mp3" to "Lanterns Over Kelp, Mira Solen, Glass Harbour Sessions, Mira Solen, 2",
            "salt-clock.flac" to "Salt Clock, Mira Solen, Glass Harbour Sessions, Mira Solen, 4", "northbound-tide.m4a" to "Northbound Tide, Mira Solen, Glass Harbour Sessions, Mira Solen, 5")
        names.forEach { (name, tags) -> assertTags("$tags, null, 2021, null", write(name, bytes(tagged / name))) }
        assertEquals(listOf(2_037L, 1_975L, 2_037L, 2_089L), songs(AvTagReader()).map { it.durationMs })

        // The same M4A with its track item named a disc.
        val m4a = bytes(tagged / "northbound-tide.m4a")
        val at = Buffer().write(m4a).indexOf(Buffer().writeUtf8("trkn").readByteString()).toInt()
        assertTags("Northbound Tide, Mira Solen, Glass Harbour Sessions, Mira Solen, null, 5, 2021, null", write("disc.m4a", m4a.copyOf().also { "disk".encodeToByteArray().copyInto(it, at) }))

        // Its last two items, 186 bytes, made a genre by number, as iTunes wrote it, and a composer that fills their place.
        fun item(name: String, type: Int, value: ByteArray) = TagFixtures.box(name, TagFixtures.box("data", Buffer().writeInt(type).writeInt(0).readByteArray(), value))
        val genre = item("gnre", 0, byteArrayOf(0, 18)) + item("©wrt", 1, "x".repeat(136).encodeToByteArray())
        assertEquals(186, genre.size)
        assertTags("Northbound Tide, Mira Solen, Glass Harbour Sessions, Mira Solen, 5, null, 2021, Rock", write("genre.m4a", m4a.copyOf(m4a.size - genre.size) + genre))
    }

    /**
     * Whether AVFoundation's length goes past the audio, to the end of a longer chapter track, isn't known here: it is printed,
     * and only what holds either way is asserted, that a chapter starts within the length the library gives.
     */
    @Test
    fun `a book's chapters start within its length in the library also when its chapter track is longer than its audio`() = runBlocking {
        val book = bytes(bookFixtures() / "lantern-qt-only.m4b")
        write("as-long.m4b", book)
        // Its audio, the first track, cut to 7 s of 22,050 samples in each box that says how long it is: its last chapter, at 8 s, starts after it. The movie is 12 s, as its chapters are.
        val cut = listOf("tkhd" to 20 to 154_350L, "elst" to 8 to 154_350L, "mdhd" to 16 to 155_374L, "stts" to 8 to 151L, "stts" to 20 to 750L, "stsz" to 8 to 152L, "stsc" to 12 to 152L, "sbgp" to 12 to 152L)
        write("cut-audio.m4b", book.copyOf().also { bytes -> cut.forEach { (box, value) -> patch(bytes, box.first, box.second, value) } })
        val listed = songs(AvTagReader())
        assertEquals(2, listed.size)
        for (song in listed) {
            val file = folder / song.fileName
            val movieMs = PayloadHash.handle(file).use { quickTimeChapters(it).durationMs }
            val starts = FileChapters({ file }).read(song.path, song.durationMs)?.chapters?.map { it.startMs }
            println("chapters: ${song.fileName}: AVFoundation's length ${song.durationMs} ms, the movie's $movieMs ms, chapters at $starts")
            assertEquals(12_000L, movieMs, song.fileName)
            assertTrue(song.durationMs > 0, "${song.fileName} has a length")
            assertEquals(listOf(0L, 4_000L, 8_000L).filter { it < song.durationMs }, starts, "${song.fileName}, ${song.durationMs} ms")
        }
    }

    @Test
    fun `a FLAC's names in any case and in both spellings are read and the last of a name given twice counts`() {
        val salt = bytes(tagged / "salt-clock.flac")
        /** The FLAC with [fields] for its comment, which is its second block: 4 bytes and 286. */
        fun flac(name: String, vararg fields: Pair<String, String>): Path {
            val comment = LyricsTagFixtures.vorbisComment(*fields)
            return write(name, salt.copyOf(42) + byteArrayOf(4) + byteArrayOf(0, (comment.size shr 8).toByte(), comment.size.toByte()) + comment + salt.copyOfRange(42 + 4 + 286, salt.size))
        }
        assertTags("Paper Lantern, Kit, Tides, Wren, 3, 1, 1999, Folk", flac("small.flac", "title" to "Paper Lantern", "artist" to "Kit", "album" to "Tides", "album artist" to "Wren", "tracknumber" to "3", "discnumber" to "1", "date" to "2004-05-06", "year" to "1999", "genre" to "Folk"))
        assertTags("twice, Kit, null, null, null, null, 2004, Folk", flac("twice.flac", "ARTIST" to "Rook", "ARTIST" to "Kit", "DATE" to "05/2004", "GENRE" to "Rock", "GENRE" to "Folk"))
        // Names near the song's own aren't taken for them; they come last here, as the last counts.
        assertTags("Paper Lantern, Kit, Tides, Wren, null, null, null, null", flac("capitals.flac", "TITLE" to "Paper Lantern", "ARTIST" to "Kit", "ALBUM" to "Tides", "ALBUMARTIST" to "Wren", "PERFORMER" to "Rook", "SUBTITLE" to "Tide Bell", "DISCSUBTITLE" to "Tin Roof"))
        assertTags("group, Wren, null, Wren, null, null, null, null", flac("group.flac", "ALBUM ARTIST" to "Wren"))

        // iOS gives each of the three common keys to one item here, its own name's, so either finds the same.
        val common = assertTags("Salt Clock, Mira Solen, Glass Harbour Sessions, Mira Solen, 4, null, 2021, null", write("salt-clock.flac", salt)).map { it.commonKey() to it.identifier }
            .filter { it.first in setOf(AVMetadataCommonKeyTitle, AVMetadataCommonKeyArtist, AVMetadataCommonKeyAlbumName) }
        assertEquals(listOf(AVMetadataCommonKeyAlbumName to "vorb/ALBUM", AVMetadataCommonKeyArtist to "vorb/ARTIST", AVMetadataCommonKeyTitle to "vorb/TITLE"), common.sortedBy { it.second })
    }

    @Test
    fun `an item without an identifier has a name only among the ID3 frames`() {
        val reader = AvTagReader()
        assertEquals("ID3/TP2", reader.name(null, "org.id3", "TP2"))
        assertEquals(listOf(null, null, null), listOf(AVMetadataKeySpaceQuickTimeUserData, AVMetadataKeySpaceiTunes, null).map { reader.name(null, it, "TP2") })
        assertEquals("itsk/aART", reader.name("itsk/aART", AVMetadataKeySpaceiTunes, "aART"))
    }

    @Test
    fun `ID3 frames of every version and in a WAV give a year and a genre and a disc and an empty one is none`() {
        val audio = bytes(fixture("first-44-mono.mp3")).let { it.copyOfRange(20, it.size) }
        fun text(id: String, text: String) = LyricsTagFixtures.frame(id, byteArrayOf(0) + text.encodeToByteArray(), version = 3)
        val v23 = TagFixtures.id3v2(text("TIT2", "Paper Lantern") + text("TPE1", "Kit") + text("TALB", " ") + text("TPE2", "Wren") + text("TRCK", "03/12") + text("TPOS", "1/2") + text("TCON", "(17)") + text("TDAT", "2512") + text("TYER", "1999"))
        assertTags("Paper Lantern, Kit, null, Wren, 3, 1, 1999, Rock", write("v23.mp3", v23 + audio))

        val v24 = LyricsTagFixtures.frame("TDRC", byteArrayOf(3) + "2004-05-06".encodeToByteArray()) + LyricsTagFixtures.frame("TRCK", byteArrayOf(3) + "0".encodeToByteArray()) +
            LyricsTagFixtures.frame("TPE1", byteArrayOf(1) + LyricsTagFixtures.string("ريم", LyricsTagFixtures.UTF16, terminated = false))
        assertTags("v24, ريم, null, null, null, null, 2004, null", write("v24.mp3", TagFixtures.id3v2(v24, version = 4) + audio))

        val both = LyricsTagFixtures.frame("TDRC", byteArrayOf(3) + "2004".encodeToByteArray()) + LyricsTagFixtures.frame("TYER", byteArrayOf(3) + "1999".encodeToByteArray())
        assertTags("both, null, null, null, null, null, 1999, null", write("both.mp3", TagFixtures.id3v2(both, version = 4) + audio))

        fun old(id: String, text: String) = LyricsTagFixtures.frame22(id, byteArrayOf(0) + text.encodeToByteArray())
        val v22 = TagFixtures.id3v2(old("TT2", "Paper Lantern") + old("TP1", "Kit") + old("TAL", "Tides") + old("TP2", "Wren") + old("TRK", "3/12") + old("TPA", "1/2") + old("TYE", "1999") + old("TCO", "(17)"), version = 2)
        assertTags("Paper Lantern, Kit, Tides, Wren, 3, 1, 1999, Rock", write("v22.mp3", v22 + audio))

        val wave = bytes(fixture("first-48-mono.wav")) + Buffer().writeUtf8("id3 ").writeIntLe(v23.size).write(v23).write(ByteArray(v23.size % 2)).readByteArray()
        assertTags("Paper Lantern, Kit, null, Wren, 3, 1, 1999, Rock", write("in.wav", wave.copyOfRange(0, 4) + Buffer().writeIntLe(wave.size - 8).readByteArray() + wave.copyOfRange(8, wave.size)))
    }

    @Test
    fun `a broken file is not read and lists by its name and an empty one is left out`() {
        // No song till it has bytes (FolderSource): never asked for its tags.
        write("empty.mp3", ByteArray(0))
        write("cut.m4a", bytes(tagged / "northbound-tide.m4a").copyOf(2_000))
        write("noise.flac", Random(2).nextBytes(20_000))
        val read = mutableListOf<TagsRead>()
        val listed = songs { path, song, limitMs -> AvTagReader().read(path, song, limitMs).also { synchronized(lock) { read += it } } }

        assertEquals(listOf("cut", "noise"), listed.map { it.title })
        assertEquals(List<TagsRead>(2) { TagsRead.Unreadable }, read)
    }

    @Test
    fun `artwork bytes are read`() {
        val jpeg = listOf(0xFF.toByte(), 0xD8.toByte())
        // The front cover, which these files hold before their back cover.
        assertEquals(listOf(jpeg, jpeg, jpeg), listOf("kelp-lighthouse-v24-ape.mp3", "northbound-tide.m4a", "salt-clock.flac").map { AvTagReader().artwork(tagged / it)?.take(2) })
        val kelp = bytes(tagged / "kelp-lighthouse-v24-ape.mp3")
        val art = assertNotNull(AvTagReader().artwork(tagged / "kelp-lighthouse-v24-ape.mp3"))
        val at = Buffer().write(kelp).indexOf(Buffer().writeUtf8("APIC").readByteString()).toInt() + 24
        assertContentEquals(kelp.copyOfRange(at, at + art.size), art)
        assertNull(AvTagReader().artwork(fixture("first-44-mono.mp3")))
        assertNull(AvTagReader().artwork(folder / "missing.mp3"))
    }

    @Test
    fun `a cover in an ID3 tag of the oldest kind is read from an MP3 and a WAV and an AIFF`() {
        val audio = bytes(fixture("first-44-mono.mp3")).let { it.copyOfRange(20, it.size) }
        val images = mapOf("JPG" to assertNotNull(AvTagReader().artwork(tagged / "paper-comet-v23.mp3")), "PNG" to TagFixtures.PNG).mapValues { it.value.toByteString() }
        val songs = images.keys.flatMap { type ->
            val tag = TagFixtures.id3v2(LyricsTagFixtures.pic22(type, images.getValue(type).toByteArray()), version = 2)
            val sound = Random(1).nextBytes(88_200)
            listOf(type to write("$type.mp3", tag + audio), type to write("$type.wav", TagFixtures.wav(audio = sound, id3 = tag)), type to write("$type.aiff", TagFixtures.aiff(audio = sound, id3 = tag)))
        }

        assertEquals(songs.map { (type, song) -> song.name to images[type] }, songs.map { (_, song) -> song.name to AvTagReader().artwork(song)?.toByteString() })
    }

    @Test
    fun `a song without a picture takes its folder's as Android ranks them and one whose file hangs is told apart from none`() {
        val song = write("song.mp3", bytes(fixture("first-44-mono.mp3")))
        fun picture(folder: Path? = this.folder): String? = when (val found = SongPicture(song, null, null, folder).read()) {
            is CoverFound.Own -> nameIn(found.cover)
            CoverFound.NoArt -> "none"
            null -> null
        }
        assertEquals("none", picture())
        write("._AlbumArt.jpg")
        write("notes.txt")
        assertEquals("none", picture(), "neither a hidden file nor a text")
        for (better in listOf("b.png", "scan.JPG", "my albumart.jpg", "AlbumArt_Large.jpg", "AlbumArt.jpg")) {
            write(better, jpeg(better))
            assertEquals(better, picture())
        }
        assertEquals("none", picture(folder = null), "in no folder")
        val own = write("tide.m4a", bytes(tagged / "northbound-tide.m4a"))
        assertContentEquals(AvTagReader().artwork(own), (SongPicture(own, null, null, folder).read() as? CoverFound.Own)?.cover, "its own first")

        assertEquals(CoverFound.NoArt, AvTagReader().picture(song))
        assertNull(AvTagReader(load = { _, _ -> }).picture(song), "it hung")
    }

    @Test
    fun `a folder's best picture is the best one that can be used and of equals the first by name`() {
        val song = write("song.mp3", bytes(fixture("first-44-mono.mp3")))
        fun picture(): String? = (SongPicture(song, null, null, folder).read() as? CoverFound.Own)?.cover?.let(::nameIn)
        for (name in listOf("scan.jpg", "cover.jpg", "a.png")) write(name, jpeg(name))
        assertEquals("cover.jpg", picture(), "of equals the first by name")
        write("AlbumArt_1.jpg", ByteArray(0))
        assertEquals("cover.jpg", picture(), "one is empty")
        write("AlbumArt_2.jpg", jpeg("AlbumArt_2.jpg", EmbeddedLyrics.MAX_PICTURE_BYTES + 1))
        assertEquals("cover.jpg", picture(), "one is over 8 MB")
        // ImageIO opens no folder either, so this holds with or without the look at what kind of file it is.
        FileSystem.SYSTEM.createDirectory(folder / "AlbumArt_3.jpg")
        assertEquals("cover.jpg", picture(), "one is a folder")
    }

    @Test
    fun `a file in a folder that is named as a picture and is none gives way to the next`() {
        val song = write("song.mp3", bytes(fixture("first-44-mono.mp3")))
        write("AlbumArt.jpg")
        write("cover.jpg", jpeg("cover.jpg"))
        assertEquals("cover.jpg", (SongPicture(song, null, null, folder).read() as? CoverFound.Own)?.cover?.let(::nameIn))
    }

    @Test
    fun `a song's own picture over 8 MB is passed over for its cover as in a FLAC and kept for an import`() {
        val large = jpeg("its own", EmbeddedLyrics.MAX_PICTURE_BYTES + 1)
        val song = write("song.mp3", mp3(large))
        write("cover.jpg", jpeg("cover.jpg"))
        assertContentEquals(large, AvTagReader().artwork(song), "AVFoundation gives it whole")
        assertEquals("cover.jpg", (SongPicture(song, null, null, folder).read() as? CoverFound.Own)?.cover?.let(::nameIn))
    }

    @Test
    fun `a song whose own picture is of no bytes takes its folder's`() {
        // AVFoundation gives no such picture, so the reader's own bound of one byte is not what this holds.
        val song = write("song.mp3", mp3(ByteArray(0)))
        write("cover.jpg", jpeg("cover.jpg"))
        assertEquals("cover.jpg", (SongPicture(song, null, null, folder).read() as? CoverFound.Own)?.cover?.let(::nameIn))
    }

    @Test
    fun `a file that can't be read is not taken for one without a picture and has none of its folder's as on Android`() {
        val song = write("noise.flac", Random(2).nextBytes(20_000))
        write("cover.jpg", jpeg("cover.jpg"))
        assertNull(AvTagReader().picture(song))
        assertNull(SongPicture(song, null, null, folder).read())
    }

    /** Asked for a file's bytes, it never gives them. */
    internal class Never : NSObject(), AVAssetResourceLoaderDelegateProtocol {
        override fun resourceLoader(resourceLoader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource: AVAssetResourceLoadingRequest): Boolean = true
    }

    /** Tags over the real reader, but a file named hangs never answers; [asked] is given each of those as it is opened. */
    private fun hangingTags(never: Never, asked: (AVURLAsset) -> Unit) = AvTagReader { path ->
        if (path.name.startsWith("hangs")) {
            AVURLAsset(uRL = NSURL(string = "kjb-never://song/${path.name}"), options = null).also { asset ->
                asset.resourceLoader.setDelegate(never, dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u))
                asked(asset)
            }
        } else {
            AVURLAsset(uRL = NSURL.fileURLWithPath(path.toString()), options = null)
        }
    }

    @Test
    fun `an answer that came in while its time ran out counts`() {
        write("paper-comet.mp3", bytes(tagged / "paper-comet-v23.mp3"))
        val file = songs({ _, song, _ -> TagsRead.Read(song) }).single()
        // It starts loading after a while and tells nobody, so only a reader that waits its time out finds it loaded.
        val late = AvTagReader(load = { asset, _ ->
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 200 * NSEC_PER_MSEC.toLong()), dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) {
                asset.loadValuesAsynchronouslyForKeys(listOf("metadata", "duration")) {}
            }
        })

        assertEquals("Paper Comet", (late.read(folder / "paper-comet.mp3", file, 5_000) as? TagsRead.Read)?.song?.title)
    }

    @Test
    fun `a song's file is found by its path whichever Unicode form its name is in`() {
        // The second is a compatibility letter, which either form writes as another.
        for (name in listOf("Dérive.mp3", "\uFA19.mp3").flatMap { listOf(it, normalize(it, NormalForm.NFC), normalize(it, NormalForm.NFD)) }) {
            val file = write(name)
            val source = FolderSource(FileSystem.SYSTEM, folder, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())
            val ref = (source.read() as SongsRead.Songs).songs.single().ref
            assertEquals(SongRef("kjb-docs:/" + normalize(name, NormalForm.NFC)), ref)
            assertNotNull(source.fileOf(ref), name.map { it.code.toString(16) }.toString())
            FileSystem.SYSTEM.delete(file)
        }
    }

    @Test
    fun `a file that always hangs is asked twice in three scans of one run`() {
        val never = Never()
        val asked = mutableListOf<AVURLAsset>()
        write("hangs.mp3")
        val source = FolderSource(FileSystem.SYSTEM, folder, hangingTags(never) { asked += it }, emptyFlow())

        repeat(3) { assertEquals(listOf("hangs"), (source.read() as SongsRead.Songs).songs.map { it.title }) }
        assertEquals(2, asked.size, "$never")
    }

    @Test
    fun `forty files that hang hold the songs back for seconds and are let go`() {
        val never = Never()
        val asked = mutableListOf<AVURLAsset>()
        repeat(40) { write("hangs-$it.mp3") }
        // Read first, with the two seconds a run's first file may need.
        write("a-paper-comet.mp3", bytes(tagged / "paper-comet-v23.mp3"))
        val tags = hangingTags(never) { asset -> synchronized(lock) { asked += asset } }

        // Eight to eleven at two seconds each, four at once, then the rest at a quarter of a second: 8 s, not 20.
        val (listed, took) = measureTimedValue { songs(tags) }
        assertTrue(took < 15.seconds, "$took")
        assertEquals(listOf("Paper Comet"), listed.map { it.title }.filterNot { it.startsWith("hangs") })
        assertEquals(40, asked.size)
        assertTrue(asked.all { it.statusOfValueForKey("metadata", null) == AVKeyValueStatusCancelled }, "$never let go")
    }
}

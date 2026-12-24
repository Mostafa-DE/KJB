@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package app.lyrify.library

import app.lyrify.lyrics.LyricsTagFixtures
import app.lyrify.player.fixture
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.tags.TagFixtures
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import okio.FileSystem
import okio.Path
import platform.AVFoundation.AVAssetResourceLoader
import platform.AVFoundation.AVAssetResourceLoaderDelegateProtocol
import platform.AVFoundation.AVAssetResourceLoadingRequest
import platform.AVFoundation.AVKeyValueStatusCancelled
import platform.AVFoundation.AVMetadataItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.metadata
import platform.AVFoundation.resourceLoader
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSURL
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.darwin.NSObject
import platform.darwin.dispatch_get_global_queue
import platform.posix.QOS_CLASS_UTILITY
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/** The iPhone's library graph and its tag reader (I4d) over a folder of its own. On CI only, on the simulator. */
class LibraryGraphIosTest {
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-library-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }
    private val read = mutableListOf<String>()
    private val graph = IosLibraryGraph(folder, { path, song, _ -> TagsRead.Read(song).also { read += path.name } }, flowOf(Settings()))
    private val tagged = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags"

    @AfterTest
    fun close() = runBlocking {
        graph.close()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    private fun write(name: String, bytes: ByteArray = name.encodeToByteArray()): Path = (folder / name).also { path -> FileSystem.SYSTEM.write(path) { write(bytes) } }

    private fun bytes(path: Path): ByteArray = FileSystem.SYSTEM.read(path) { readByteArray() }

    private fun songs(tags: TagReader): List<Song> = (FolderSource(FileSystem.SYSTEM, folder, tags, emptyFlow()).read() as SongsRead.Songs).songs

    /** What a song lists, and what AVFoundation gave for it should that be wrong. */
    private fun assertTags(expected: String, path: Path) {
        val song = (AvTagReader().read(path, songs({ _, song, _ -> TagsRead.Read(song) }).single { it.fileName == path.name }, 10_000) as? TagsRead.Read)?.song
        val given = AVURLAsset(uRL = NSURL.fileURLWithPath(path.toString()), options = null).metadata.map { (it as AVMetadataItem).identifier }
        assertEquals(expected, song?.run { "$title, $artist, $album, $albumArtist, $track, $disc, $year, $genre" }, "${path.name}: $given")
    }

    private suspend fun titles(count: Int): List<String> = withTimeout(10.seconds) {
        graph.repository.state.first { it is LibraryState.Ready && it.library.all.size == count }.let { (it as LibraryState.Ready).library.all.map(Song::title).sorted() }
    }

    @Test
    fun `a song added in the Files app is listed when KJB comes back to the front and only its tags are read`() = runBlocking {
        titles(0)
        // Heard only once the repository listens, which it does after its first read.
        delay(500.milliseconds)
        write("Tide Bell.mp3")
        NSNotificationCenter.defaultCenter.postNotificationName(checkNotNull(UIApplicationWillEnterForegroundNotification), null)
        assertEquals(listOf("Tide Bell"), titles(1))

        write("Paper Lantern.mp3")
        NSNotificationCenter.defaultCenter.postNotificationName(checkNotNull(UIApplicationWillEnterForegroundNotification), null)
        assertEquals(listOf("Paper Lantern", "Tide Bell"), titles(2))
        assertEquals(listOf("Tide Bell.mp3", "Paper Lantern.mp3"), read)
    }

    @Test
    fun `KJB's songs are in the app's Documents folder`() {
        assertTrue(IosLibraryGraph.documents().toString().endsWith("/Documents"), IosLibraryGraph.documents().toString())
    }

    @Test
    fun `KJB has one library over the folder it was first given until it is let go`() = runBlocking {
        IosSettings.close()
        IosSettings.store { folder / "KJB" }
        try {
            write("Tide Bell.mp3")
            val made = IosLibraryGraph.graph { folder }
            assertSame(made, IosLibraryGraph.graph { folder / "another" })
            val state = withTimeout(10.seconds) { made.repository.state.first { it is LibraryState.Ready } } as LibraryState.Ready
            assertEquals(listOf("Tide Bell"), state.library.all.map(Song::title))
            IosLibraryGraph.close()
            assertNotSame(made, IosLibraryGraph.graph { folder })
        } finally {
            IosLibraryGraph.close()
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
    }

    @Test
    fun `ID3 frames of every version and in a WAV give a year and a genre and a disc and an empty one is none`() {
        val audio = bytes(fixture("first-44-mono.mp3")).let { it.copyOfRange(20, it.size) }
        fun text(id: String, text: String) = LyricsTagFixtures.frame(id, byteArrayOf(0) + text.encodeToByteArray(), version = 3)
        val v23 = TagFixtures.id3v2(text("TIT2", "Paper Lantern") + text("TPE1", "Kit") + text("TALB", " ") + text("TPE2", "Wren") + text("TRCK", "03/12") + text("TPOS", "1/2") + text("TCON", "(17)") + text("TDAT", "2512") + text("TYER", "1999"))
        assertTags("Paper Lantern, Kit, null, Wren, 3, 1, 1999, Rock", write("v23.mp3", v23 + audio))

        val v24 = LyricsTagFixtures.frame("TDRC", byteArrayOf(3) + "2004-05-06".encodeToByteArray()) + LyricsTagFixtures.frame("TRCK", byteArrayOf(3) + "0".encodeToByteArray())
        assertTags("v24, null, null, null, null, null, 2004, null", write("v24.mp3", TagFixtures.id3v2(v24, version = 4) + audio))

        fun old(id: String, text: String) = LyricsTagFixtures.frame22(id, byteArrayOf(0) + text.encodeToByteArray())
        val v22 = TagFixtures.id3v2(old("TT2", "Paper Lantern") + old("TP1", "Kit") + old("TAL", "Tides") + old("TP2", "Wren") + old("TRK", "3/12") + old("TPA", "1/2") + old("TYE", "1999") + old("TCO", "(17)"), version = 2)
        assertTags("Paper Lantern, Kit, Tides, Wren, 3, 1, 1999, Rock", write("v22.mp3", v22 + audio))

        val wave = bytes(fixture("first-48-mono.wav")) + Buffer().writeUtf8("id3 ").writeIntLe(v23.size).write(v23).write(ByteArray(v23.size % 2)).readByteArray()
        assertTags("Paper Lantern, Kit, null, Wren, 3, 1, 1999, Rock", write("in.wav", wave.copyOfRange(0, 4) + Buffer().writeIntLe(wave.size - 8).readByteArray() + wave.copyOfRange(8, wave.size)))
    }

    @Test
    fun `a broken file is not read and lists by its name`() {
        write("empty.mp3", ByteArray(0))
        write("cut.m4a", bytes(tagged / "northbound-tide.m4a").copyOf(2_000))
        write("noise.flac", Random(2).nextBytes(20_000))
        val read = mutableListOf<TagsRead>()
        val lock = SynchronizedObject()
        val listed = songs { path, song, limitMs -> AvTagReader().read(path, song, limitMs).also { synchronized(lock) { read += it } } }

        assertEquals(listOf("cut", "empty", "noise"), listed.map { it.title })
        assertEquals(List<TagsRead>(3) { TagsRead.Unreadable }, read)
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

    /** Asked for a file's bytes, it never gives them. */
    private class Never : NSObject(), AVAssetResourceLoaderDelegateProtocol {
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
        val lock = SynchronizedObject()
        val asked = mutableListOf<AVURLAsset>()
        repeat(40) { write("hangs-$it.mp3") }
        write("paper-comet.mp3", bytes(tagged / "paper-comet-v23.mp3"))
        val tags = hangingTags(never) { asset -> synchronized(lock) { asked += asset } }

        // Eight to eleven at two seconds each, four at once, then the rest at a quarter of a second: 8 s, not 20.
        val (listed, took) = measureTimedValue { songs(tags) }
        assertTrue(took < 15.seconds, "$took")
        assertEquals(listOf("Paper Comet"), listed.map { it.title }.filterNot { it.startsWith("hangs") })
        assertEquals(40, asked.size)
        assertTrue(asked.all { it.statusOfValueForKey("metadata", null) == AVKeyValueStatusCancelled }, "$never let go")
    }
}

package app.lyrify.cast

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.graphics.createBitmap
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFiles
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.Projected
import app.lyrify.settings.LibrarySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * What the TV gets of a song in KJB's queue ([ServedSongs]), read from the real server on 127.0.0.1, its cover from a made-up
 * MediaStore as the session reads it. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ServedSongsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val app: Context = RuntimeEnvironment.getApplication()
    private val logged = CopyOnWriteArrayList<String>()
    private val server = SongServer(address, address, log = logged::add)
    private val bytes = ByteArray(5_000) { (it * 31).toByte() }

    @Before
    fun media() {
        Media.covers.clear()
        Media.threads.clear()
        Media.hold = null
        Robolectric.buildContentProvider(Media::class.java).create(MediaStore.AUTHORITY)
    }

    @After
    fun close() = server.close()

    @Test
    fun `a song goes to the TV with its file, type, words, length and its own cover`() {
        Media.covers[7] = { picture(1_600, 800, Color.RED) }
        val found = ready(listed(id = 7).copy(durationMs = 187_000), uid = 42)
        assertEquals(TvSong(42, found.url, "audio/mpeg", "Paper Lantern", "Wren", "Harbour Glass", found.cover, 187_000), found)
        assertEquals("audio/mpeg", read(found.url).type)
        assertArrayEquals(bytes, read(found.url).body)

        val cover = read(checkNotNull(found.cover))
        assertEquals("image/jpeg", cover.type)
        val drawn = BitmapFactory.decodeByteArray(cover.body, 0, cover.body.size)
        assertTrue("${drawn.width} x ${drawn.height}", drawn.width in 256..1280 && drawn.height in 128..720 && drawn.width == 2 * drawn.height)
        val middle = drawn.getPixel(drawn.width / 2, drawn.height / 2)
        assertTrue("red", Color.red(middle) > 200 && Color.green(middle) < 60 && Color.blue(middle) < 60)
        assertTrue("read off the main thread", Media.threads.isNotEmpty() && Looper.getMainLooper().thread !in Media.threads)
    }

    @Test
    fun `its title is the file's name where KJB shows file names, and a length nobody knows is none`() {
        val found = ready(listed().copy(durationMs = 0), settings = LibrarySettings(showFileNames = true))
        assertEquals("01 Paper Lantern.mp3" to null, found.title to found.durationMs)
    }

    @Test
    fun `the type is the song's own, else its ending's, else none in particular`() {
        fun type(name: String, own: String?) = ready(listed(name).copy(mimeType = own)).let { found -> assertEquals(name, found.type, read(found.url).type); found.type }
        assertEquals("audio/x-flac", type("a.mp3", "audio/x-flac"))
        assertEquals("audio/mpeg", type("b.MP3", null))
        assertEquals("audio/mp4", type("c.m4b", null))
        assertEquals("audio/flac", type("d.flac", ""))
        assertEquals("one that would write headers of its own", "audio/wav", type("e.wav", "audio/wav\r\nX: 1"))
        for (name in listOf("f.opus", "g.ogg", "h.OGA")) assertEquals("audio/ogg", type(name, null))
        for (name in listOf("i.wma", "j.webm", "k")) assertEquals("application/octet-stream", type(name, null))
    }

    @Test
    fun `a song without a cover, or whose cover can't be read now, goes without one`() {
        assertNull(ready(listed(id = 7)).cover)
        Media.covers[7] = { throw IOException("made up") }
        assertNull(ready(listed(id = 7)).cover)
        assertNull("a song MediaStore doesn't know", ready(listed()).cover)
    }

    @Test
    fun `a file gone, empty or no file is told plainly, and nothing of it is handed out`() {
        Media.covers[7] = { picture(600, 600, Color.RED) }
        val gone = listed("gone.mp3", id = 7).also { File(it.path).delete() }
        val empty = listed("empty.mp3", id = 7).also { File(it.path).writeBytes(ByteArray(0)) }
        val none = listed("none", id = 7).also { File(it.path).run { delete() && mkdir() } }
        assertEquals(List(3) { null }, listOf(gone, empty, none).map(::handed))
        assertEquals(0, handedOut())
        assertEquals(listOf("FileNotFoundException", "IOException", "FileNotFoundException").map { "cast: a song not read, $it" }, logged)
    }

    @Test
    fun `a friend's song still arriving or gone is told plainly, and one whole goes from its file here`() {
        val files = HuddleGraph.files(app)
        within("the song files") { HuddleGraph.filesStart?.isCompleted == true }
        val song = listed().copy(ref = SongRef("${SongFiles.SCHEME}://f-1"), mimeType = null)
        val copy = File(app.noBackupFilesDir, "listen/f-1.m4a").apply { parentFile!!.mkdirs() }.apply { writeBytes(bytes) }
        val row = IncomingFile("f-1", "f-wren", CardSong("Paper Lantern", "Wren", null, 187_000), SongFile("audio:m4a:1", "m4a", "f-1", "huddle.invalid", copy.length(), 1, Long.MAX_VALUE), FileStage.RECEIVING, listen = true)
        try {
            waiting { files.putIncoming(listOf(row)) }
            assertNull(handed(song))
            waiting { files.putIncoming(listOf(row.copy(stage = FileStage.SAVED, saved = copy.path, landed = System.currentTimeMillis()))) }
            val found = ready(song)
            assertEquals("audio/mp4" to null, found.type to found.cover)
            assertArrayEquals(bytes, read(found.url).body)
            copy.delete()
            assertNull(handed(song))
            assertEquals("the whole one alone", 1, handedOut())
            assertEquals(List(2) { "cast: a song not read, FileNotFoundException" }, logged.filter { "not read" in it })
        } finally {
            waiting { files.putIncoming(emptyList()) }
        }
    }

    @Test
    fun `each hand-out has addresses of its own, and one taken back is gone with its cover`() {
        Media.covers[7] = { picture(600, 600, Color.RED) }
        val song = listed(id = 7)
        val (first, second) = ready(song) to ready(song)
        assertNotEquals(first.url, second.url)
        assertNotEquals(first.cover, second.cover)
        songs().forget(first)
        assertEquals(listOf(404, 404, 200, 200), listOf(first.url, first.cover, second.url, second.cover).map { read(checkNotNull(it)).status })
        songs().forget(second.copy(cover = null))
        assertEquals("a song without a cover", 404, read(second.url).status)
    }

    @Test
    fun `a file that hangs keeps the queue no longer than its wait, and holds two threads at most`() {
        // Nobody writes into these pipes, so opening one hangs until it is held open here.
        val pipes = List(3) { File(folder.root, "pipe $it.mp3").also { pipe -> assertEquals(0, ProcessBuilder("mkfifo", pipe.path).start().waitFor()) } }
        val held = CopyOnWriteArrayList<Closeable>()
        fun letGo() = pipes.forEach { held += RandomAccessFile(it, "rw") }
        // Were one opened on this thread, only this would free it.
        val rescue = thread(isDaemon = true) { runCatching { Thread.sleep(WAIT_MS.toLong()); letGo() } }
        try {
            assertEquals(List(3) { null }, pipes.map { handed(listed().copy(ref = SongRef(it.path)), waitMs = SHORT_MS) })
            assertEquals(List(3) { "cast: a song not read, InterruptedIOException" }, logged)
            assertEquals("files being opened", 2, Thread.getAllStackTraces().values.count { at -> at.any { it.className.startsWith(CastFile::class.java.name) } })
            assertEquals(0, handedOut())
        } finally {
            rescue.interrupt()
            letGo()
        }
        assertArrayEquals("the next goes", bytes, read(ready(listed()).url).body)
        held.forEach(Closeable::close)
    }

    @Test
    fun `a cover that hangs keeps the song no longer than its wait, and holds two threads at most`() {
        val hold = CountDownLatch(1)
        Media.covers[7] = { picture(600, 600, Color.RED) }
        Media.hold = hold
        try {
            val started = System.nanoTime()
            val found = List(3) { checkNotNull(handed(listed(id = 7), waitMs = SHORT_MS)) }
            val took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertEquals(List(3) { null }, found.map { it.cover })
            assertTrue("$took ms for three", took in 3 * SHORT_MS - 100 until HANG_MS)
            assertArrayEquals(bytes, read(found.last().url).body)
            assertEquals("covers being read", 2, Media.threads.size)
        } finally {
            hold.countDown()
        }
        assertTrue("the next has its cover", ready(listed(id = 7)).cover != null)
        assertEquals("the third, nobody waiting for it, isn't read any more", 3, Media.threads.size)
        assertEquals("four songs, and none of the covers read too late", 5, handedOut())
    }

    @Test
    fun `a cover too big to draw costs the cover, never the song`() {
        val drawnOn = CopyOnWriteArrayList<Thread>()
        Media.covers[7] = { picture(600, 600, Color.RED) }
        SongServer(address, address, draw = { drawnOn += Thread.currentThread(); throw OutOfMemoryError("made up") }, log = logged::add).use { full ->
            val found = checkNotNull(handed(listed(id = 7), by = full))
            assertNull(found.cover)
            assertArrayEquals(bytes, read(found.url).body)
        }
        assertTrue("drawn off the main thread", drawnOn.size == 1 && Looper.getMainLooper().thread !in drawnOn)
    }

    @Test
    fun `one nobody waits for any more leaves nothing handed out`() {
        val drawing = CountDownLatch(1)
        val hold = CountDownLatch(1)
        Media.covers[7] = { picture(600, 600, Color.RED) }
        SongServer(address, address, draw = { drawing.countDown(); hold.await(HANG_MS, TimeUnit.MILLISECONDS); it }, log = logged::add).use { slow ->
            val asked = CoroutineScope(Dispatchers.Default).async { songs(by = slow).ready(Projected(1, listed(id = 7))) }
            assertTrue("the cover is drawn", drawing.await(WAIT_MS.toLong(), TimeUnit.MILLISECONDS))
            asked.cancel()
            hold.countDown()
            waiting { asked.join() }
            assertTrue(asked.isCancelled)
            assertEquals("what was made after nobody waited", 0, handedOut(slow))
        }
        ready(listed(id = 7))
        assertEquals("a song and its cover", 2, handedOut())
    }

    @Test
    fun `the log has no title, name, path or address`() {
        Media.covers[7] = { picture(600, 600, Color.RED) }
        val found = ready(listed(id = 7))
        read(found.url)
        read(checkNotNull(found.cover))
        handed(listed("Tide Bell.mp3").also { File(it.path).delete() })
        within("the log") { logged.size >= 3 }
        val secrets = listOf("Paper", "Lantern", "Wren", "Harbour", "Tide", "Bell", "mp3", "127.0.0", "http", folder.root.path, URI(found.url).path.drop(1), URI(found.cover).path.drop(1))
        assertEquals(emptyList<String>(), logged.filter { line -> secrets.any { it in line } })
    }

    /** A song whose file is here under [name], as the library lists it. */
    private fun listed(name: String = "01 Paper Lantern.mp3", id: Long? = null): Song =
        song("Music/$name", title = "Paper Lantern", artist = "Wren", album = "Harbour Glass").copy(ref = SongRef(File(folder.root, name).apply { writeBytes(bytes) }.path, id))

    private fun songs(settings: LibrarySettings = LibrarySettings(), waitMs: Long = WAIT_MS.toLong(), by: SongServer = server): TvSongs = ServedSongs(app, by, { settings }, waitMs, logged::add)

    private fun handed(song: Song, uid: Long = 1, settings: LibrarySettings = LibrarySettings(), waitMs: Long = WAIT_MS.toLong(), by: SongServer = server): TvSong? =
        waiting { songs(settings, waitMs, by).ready(Projected(uid, song)) }

    private fun ready(song: Song, uid: Long = 1, settings: LibrarySettings = LibrarySettings()): TvSong = checkNotNull(handed(song, uid, settings))

    private fun <T> waiting(act: suspend () -> T): T = runBlocking { withTimeout(HANG_MS) { act() } }

    /** How many addresses the server answers now. */
    private fun handedOut(of: SongServer = server): Int = (SongServer::class.java.getDeclaredField("files").apply { isAccessible = true }.get(of) as ConcurrentHashMap<*, *>).size

    private class Answer(val status: Int, val type: String?, val body: ByteArray)

    private fun read(url: String): Answer = (URI(url).toURL().openConnection() as HttpURLConnection).run {
        readTimeout = WAIT_MS
        Answer(responseCode, contentType, if (responseCode == 200) inputStream.use { it.readBytes() } else ByteArray(0))
    }

    private fun within(what: String, met: () -> Boolean) {
        val end = System.nanoTime() + WAIT_MS * 1_000_000L
        while (!met()) {
            assertTrue("waited for $what", System.nanoTime() < end)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun picture(width: Int, height: Int, color: Int): File = folder.newFile().also { file ->
        file.outputStream().use { createBitmap(width, height).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** MediaStore made up: its songs' covers by id, none for any other. */
    class Media : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor {
            threads += Thread.currentThread()
            hold?.await(HANG_MS, TimeUnit.MILLISECONDS)
            val file = uri.lastPathSegment?.toLongOrNull()?.let(covers::get)?.invoke() ?: throw FileNotFoundException("no cover")
            return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            val covers = ConcurrentHashMap<Long, () -> File>()
            val threads = CopyOnWriteArrayList<Thread>()

            @Volatile
            var hold: CountDownLatch? = null
        }
    }

    private companion object {
        const val WAIT_MS = 10_000

        /** How long what hangs does: longer than any wait. */
        const val HANG_MS = 30_000L

        /** The wait where one hangs: enough for all that doesn't. */
        const val SHORT_MS = 1_000L
        val address = InetAddress.getByName("127.0.0.1") as Inet4Address
    }
}

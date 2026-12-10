package app.lyrify.reading

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.LOG_TAG
import app.lyrify.dupes.AudioFile
import app.lyrify.dupes.ContentHasher
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The shelf's device checks (reader S1b, design 11): a cover copy made from a file's own art, scaled to 512 px and kept
 * as a JPEG; and an `.m4b` keyed through its `.m4a` link as its `.m4a` twin is (else the bytes fallback, which S7 then
 * re-keys; design 9.2 "m4b re-key"). On the `tags/northbound-tide.m4a` fixture (made-up names, an embedded cover).
 */
@RunWith(AndroidJUnit4::class)
class ShelfDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val dir = File(context.cacheDir, "shelf-device-test")

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun fixture(name: String): File = File(dir, name).apply {
        parentFile?.mkdirs()
        assets.open("tags/northbound-tide.m4a").use { input -> outputStream().use { input.copyTo(it) } }
    }

    private fun song(file: File) = Song(
        ref = SongRef(file.path),
        title = "Northbound Tide",
        artist = null,
        album = null,
        albumArtist = null,
        durationMs = 0,
        track = null,
        disc = null,
        year = null,
        genre = null,
        folder = "",
        addedAt = null,
        modifiedAt = file.lastModified(),
        sizeBytes = file.length(),
        mimeType = "audio/mp4",
    )

    @Test
    fun aBooksOwnArtIsCopiedAsA512PxJpegThatShows() {
        val source = fixture("Northbound Tide.m4a")
        val store = ShelfStore(ShelfDb(context, File(dir, "shelf.db").path, covers = File(dir, "covers")))
        val sha = ShelfGraph.coverCopy(store, source.path)
        assertNotNull(sha)
        val file = store.coverOf(sha!!)
        assertTrue(file?.isFile == true)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file!!.path, it) }
        assertEquals("image/jpeg", bounds.outMimeType)
        assertTrue("${bounds.outWidth}x${bounds.outHeight}", maxOf(bounds.outWidth, bounds.outHeight) in 1..512)
    }

    @Test
    fun anM4bIsKeyedThroughItsLinkAsItsM4aTwinElseByItsBytes() = runBlocking<Unit> {
        val hasher = ContentHasher()
        val twin = fixture("Northbound Tide.m4a")
        val book = fixture("Northbound Tide.m4b")
        val expected = hasher.full(AudioFile(0, twin.path, displayName = twin.name, title = "Northbound Tide", durationMs = 0, size = twin.length()))
        val key = ShelfGraph.keyOf(context, hasher, song(book))
        Log.i(LOG_TAG, "shelf device test: m4b keyed as ${key?.substringBefore(':')}, the .m4a twin as ${expected?.substringBefore(':')}")
        assertTrue("$expected", expected?.startsWith("audio:") == true)
        if (key?.startsWith("audio:") == true) {
            assertEquals(expected, key)
        } else {
            // The link could not be made: its bytes key, the fallback S7 re-keys.
            assertEquals(hasher.full(AudioFile(0, book.path, displayName = book.name, title = "Northbound Tide", durationMs = 0, size = book.length())), key)
        }
        assertTrue(File(context.cacheDir, "shelf-links").listFiles().orEmpty().isEmpty())
    }
}

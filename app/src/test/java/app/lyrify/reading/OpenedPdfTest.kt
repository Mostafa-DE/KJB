package app.lyrify.reading

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import app.lyrify.SecureRandom
import app.lyrify.dupes.ContentHasher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/**
 * Open with KJB on a PDF: the opener's provider says what `_data` holds, so a path is taken only from MediaStore and only
 * in shared storage outside KJB's own folders; anything else is read through the opener's grant into KJB's copy. A
 * provider that names one of KJB's own files never gets KJB to open it (a confused deputy). Made-up names.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenedPdfTest {
    /** An opener's provider: one row, whose `_data` is [data]. */
    class Opener : ContentProvider() {
        var data: String? = null

        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(projection.orEmpty()).apply { addRow(projection.orEmpty().map { if (it == MediaStore.MediaColumns.DATA) data else "Salt Lattice.pdf" }) }

        override fun getType(uri: Uri): String = "application/pdf"

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    /** MediaStore's files listing: one row per path in [rows], all of one size. */
    class Listing : ContentProvider() {
        var rows: List<String> = emptyList()

        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(projection.orEmpty()).apply { rows.forEach { path -> addRow(listOf(path, selectionArgs?.first()?.toLong())) } }

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val store = ShelfStore(ShelfDb(app, null))
    private val clock = ShelfClock(ShelfId("a1".repeat(16)), 1_800_000_000_000L, { 1_800_000_000_000L })
    private val streamed = "%PDF-1.4 Wren's notebook".toByteArray()
    private val shared = File(Environment.getExternalStorageDirectory(), "Download/Salt Lattice.pdf").apply { parentFile?.mkdirs(); writeBytes("%PDF-1.4 Auk's copy".toByteArray()) }

    private fun open(authority: String, data: String?): String? {
        val uri = Uri.parse("content://$authority/external/file/41")
        Robolectric.setupContentProvider(Opener::class.java, authority).data = data
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { streamed.inputStream() }
        return runBlocking { openedPdf(app, uri, store, ContentHasher(), {}) }
    }

    private fun assertCopied(path: String?, notAt: File) {
        val copy = File(checkNotNull(path))
        assertNotEquals(notAt.canonicalPath, copy.canonicalPath)
        assertTrue(copy.canonicalPath, copy.canonicalFile.startsWith(File(app.filesDir, "shelf/files").canonicalFile))
        assertArrayEquals(streamed, copy.readBytes())
    }

    @Test
    fun `a provider whose _data names a file of KJB's own gets the stream copied, never that file`() {
        val own = File(app.filesDir, "shelf/private.pdf").apply { parentFile?.mkdirs(); writeBytes("%PDF-1.4 Kit's own".toByteArray()) }
        assertCopied(open(MediaStore.AUTHORITY, own.path), own)
        val storage = Environment.getExternalStorageDirectory().canonicalFile
        assertCopied(open(MediaStore.AUTHORITY, File(storage, "Download/../${own.canonicalFile.relativeTo(storage).path}").path), own)
        val link = File(Environment.getExternalStorageDirectory(), "Download/Kit's link.pdf")
        Files.createSymbolicLink(link.toPath(), own.toPath())
        assertCopied(open(MediaStore.AUTHORITY, link.path), own)
    }

    @Test
    fun `MediaStore's address of a file under Android data or obb is copied, never used`() {
        for (folder in listOf("Android/data/${app.packageName}/files", "android/DATA/org.example.notes/files", "Android/obb/${app.packageName}")) {
            val outside = File(Environment.getExternalStorageDirectory(), "$folder/notes.pdf").apply { parentFile?.mkdirs(); writeBytes("%PDF-1.4 Kit's own".toByteArray()) }
            assertCopied(open(MediaStore.AUTHORITY, outside.path), outside)
        }
    }

    @Test
    fun `the find takes MediaStore's rows only in shared storage outside KJB's own folders`() {
        val own = File(app.filesDir, "shelf/private.pdf").apply { parentFile?.mkdirs(); writeBytes(shared.readBytes()) }
        val outside = File(Environment.getExternalStorageDirectory(), "Android/data/${app.packageName}/files/notes.pdf").apply { parentFile?.mkdirs(); writeBytes(shared.readBytes()) }
        Robolectric.setupContentProvider(Listing::class.java, MediaStore.AUTHORITY).rows = listOf(shared.path, own.path, outside.path, "/storage/emulated/0/Download/Gone.pdf")
        assertEquals(listOf(shared.canonicalPath to shared.length()), ShelfGraph.pdfsOf(app, setOf(shared.length()), setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY)))
    }

    @Test
    fun `a provider that is not MediaStore gets the stream copied, even with a shared path`() {
        assertCopied(open("app.lyrify.test.opener", shared.path), shared)
    }

    @Test
    fun `MediaStore's own address of a file in shared storage is that file`() {
        assertEquals(shared.canonicalPath, open(MediaStore.AUTHORITY, shared.path))
    }

    @Test
    fun `a copy over the cap or cut off is refused and leaves nothing behind`() {
        val big = Uri.parse("content://app.lyrify.test.big/file/7")
        Robolectric.setupContentProvider(Opener::class.java, "app.lyrify.test.big")
        shadowOf(app.contentResolver).registerInputStreamSupplier(big) { ByteArray(4_096).inputStream() }
        assertNull(runBlocking { openedPdf(app, big, store, ContentHasher(), {}, cap = 1_000) })
        val cut = Uri.parse("content://app.lyrify.test.big/file/8")
        shadowOf(app.contentResolver).registerInputStreamSupplier(cut) {
            object : InputStream() {
                var sent = 0

                override fun read(): Int = if (sent++ < 2_000) 1 else throw IOException("Kit's phone went away")
            }
        }
        assertNull(runBlocking { openedPdf(app, cut, store, ContentHasher(), {}) })
        assertEquals(emptyList<String>(), File(app.filesDir, "shelf/files").list().orEmpty().toList())
    }

    @Test
    fun `a PDF on a mounted SD card is shared storage, outside the card's Android data and obb`() {
        val card = Files.createTempDirectory("5E1A-0F27").toFile()
        shadowOf(app.getSystemService(StorageManager::class.java)).addStorageVolume(StorageVolumeBuilder("5E1A-0F27", card, "SD card", Process.myUserHandle(), Environment.MEDIA_MOUNTED).setIsRemovable(true).build())
        val book = File(card, "Books/Salt Lattice.pdf").apply { parentFile?.mkdirs(); writeBytes(shared.readBytes()) }
        assertEquals(book.canonicalPath, sharedPath(app, book.path))
        for (folder in listOf("Android/data/${app.packageName}/files", "Android/obb/org.example.notes", "Android/media/${app.packageName}")) {
            val inside = File(card, "$folder/notes.pdf").apply { parentFile?.mkdirs(); writeBytes(shared.readBytes()) }
            assertNull(folder, sharedPath(app, inside.path))
        }
        assertNull(sharedPath(app, File(Files.createTempDirectory("not-a-card").toFile(), "Kit.pdf").apply { writeBytes(shared.readBytes()) }.path))
    }

    @Test
    fun `another PDF now at a book's noted path is not that book, and the book's own file is`() = runBlocking {
        val hasher = ContentHasher()
        val key = checkNotNull(keyed(store, hasher, shared.path))
        val (opened, id) = Shelf().ebookOpened(PDF, key, shared.length(), "Salt Lattice", SecureRandom(), clock)
        assertTrue(store.save(opened, clock))
        assertTrue(store.notePaths(mapOf(shared.path to (id to key))))
        assertEquals(listOf(shared.path), filesOf(store, hasher, key))
        // Auk's other PDF downloaded to the same name: same path, another file.
        shared.writeBytes("%PDF-1.4 Auk's brass bell, a longer book".toByteArray())
        shared.setLastModified(shared.lastModified() + 60_000)
        assertEquals(emptyList<String>(), filesOf(store, hasher, key))
    }
}

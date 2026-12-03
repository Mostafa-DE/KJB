package app.lyrify.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import app.lyrify.data.SharedWrites
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * A backup written into the document the save dialog gives: a new one, or one picked there to be replaced. A provider
 * in memory whose storage holds [Documents.space] bytes; made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupDocumentsTest {
    /** A documents provider: a document's bytes, writes that open as "wt" does (emptied first), deletes recorded. */
    class Documents : ContentProvider() {
        val files = mutableMapOf<Uri, ByteArray>()
        val deleted = mutableListOf<Uri>()
        var space = Int.MAX_VALUE

        // DocumentsContract.deleteDocument's call, by its hidden names.
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method == "android:deleteDocument") {
                val uri = checkNotNull(extras?.getParcelable("uri", Uri::class.java))
                files.remove(uri)
                deleted += uri
            }
            return null
        }

        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private val app = RuntimeEnvironment.getApplication()
    private val documents = Robolectric.setupContentProvider(Documents::class.java, AUTHORITY)
    private val picked: Uri = DocumentsContract.buildDocumentUri(AUTHORITY, "primary:Backups/KJB backup 2026-12-03.zip")
    private val logs = mutableListOf<String>()

    init {
        val resolver = shadowOf(app.contentResolver)
        resolver.registerInputStreamSupplier(picked) { documents.files[picked]?.inputStream() ?: throw IOException("gone") }
        resolver.registerOutputStreamSupplier(picked) {
            // "wt": the file is emptied as it is opened, then takes the bytes written while there is room.
            documents.files[picked] = ByteArray(0)
            object : OutputStream() {
                val bytes = ByteArrayOutputStream()

                override fun write(b: Int) {
                    if (bytes.size() >= documents.space) throw IOException("no space left")
                    bytes.write(b)
                    documents.files[picked] = bytes.toByteArray()
                }
            }
        }
    }

    private fun write(bytes: ByteArray): Boolean = BackupDocuments(app.contentResolver, SharedWrites(testFolderOnly = false)) { logs += it }.write(picked, bytes)

    @Test
    fun `a backup is written into the document the save dialog made`() {
        documents.files[picked] = ByteArray(0)

        assertTrue(write(NEW))

        assertArrayEquals(NEW, documents.files[picked])
    }

    @Test
    fun `a document the save dialog made is deleted when the backup cannot be written into it`() {
        documents.files[picked] = ByteArray(0)
        documents.space = 0

        assertFalse(write(NEW))

        assertEquals(listOf(picked), documents.deleted)
    }

    @Test
    fun `a backup picked in the save dialog to be replaced stays as it was when the new one cannot be written`() {
        documents.files[picked] = OLD
        // Room for the old backup, not for the bigger new one.
        documents.space = OLD.size + 10

        assertFalse(write(NEW))

        assertArrayEquals(OLD, documents.files[picked])
        assertEquals(emptyList<Uri>(), documents.deleted)
    }

    @Test
    fun `a backup picked to be replaced, too big to keep aside, is never deleted when the new one cannot be written`() {
        // Past the 32 MB kept to put back.
        documents.files[picked] = ByteArray(32 * 1024 * 1024 + 1) { 7 }
        documents.space = 0

        assertFalse(write(NEW))

        assertEquals(emptyList<Uri>(), documents.deleted)
    }

    private companion object {
        const val AUTHORITY: String = "com.android.externalstorage.documents"
        val OLD: ByteArray = ByteArray(1_000) { 7 }
        val NEW: ByteArray = ByteArray(2_000) { 9 }
    }
}

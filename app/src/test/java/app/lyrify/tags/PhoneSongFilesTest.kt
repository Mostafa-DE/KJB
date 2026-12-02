package app.lyrify.tags

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.MediaStore
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * [PhoneSongFiles] asking MediaStore: a provider that refuses, is asked badly, or whose database or cursor fails
 * answers an IOException, which the writer and the start-up recovery settle as a read that failed; never an exception
 * that stops the recovery with later songs still held. Made-up paths only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneSongFilesTest {
    /** MediaStore, failing every query with [failure]. */
    class FailingMedia : ContentProvider() {
        var failure: RuntimeException = SQLiteException("database is locked")

        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = throw failure

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    @Test
    fun `a MediaStore query that fails, however it fails, is an IOException`() {
        val media = Robolectric.setupContentProvider(FailingMedia::class.java, MediaStore.AUTHORITY)
        val songs = PhoneSongFiles(RuntimeEnvironment.getApplication())
        val path = "/storage/emulated/0/Music/KJB test/Harbour Glass/Paper Lantern.mp3"
        val failures = listOf(SecurityException("refused"), IllegalArgumentException("bad column"), SQLiteException("database is locked"), IllegalStateException("row not read"))
        for (failure in failures) {
            media.failure = failure
            val name = failure.javaClass.simpleName
            assertThrows(name, IOException::class.java) { songs.idOf(path) }
            assertThrows(name, IOException::class.java) { songs.sameFile(41, path) }
        }
    }
}

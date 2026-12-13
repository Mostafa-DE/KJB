package app.lyrify.reading

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.GZIPOutputStream

/**
 * Read-along's text read while a reader's client is open (B2): it sends no READ and waits, going on once that client
 * closes or once the reader's own read swaps in a cache file holding every page, never on a part of the book.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongWaitTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val out = File(app.filesDir, "shelf/text/book-${PdfText.LAYER}.json.gz")

    @Before
    fun noCache() {
        out.delete()
    }

    private fun waiting(pages: Int): Deferred<Boolean> = CoroutineScope(Dispatchers.IO).async { ReadAlong.waitForReader(out, pages) }

    private fun Deferred<Boolean>.after(): Boolean = runBlocking { withTimeout(5_000) { await() } }

    /** The reader's write: the pages beside the file, then swapped in by rename. */
    private fun write(vararg pages: Int) {
        out.parentFile?.mkdirs()
        val next = File.createTempFile(out.name, ".new", out.parentFile)
        GZIPOutputStream(next.outputStream()).bufferedWriter().use { writer ->
            writer.write(ReadingService.JSON.encodeToString(ReadingService.PAGES, pages.map { PageText(it, 600f, 800f, 0, PageSource.TEXT, PdfText.LAYER, lines = emptyList()) }))
        }
        assertTrue(next.renameTo(out))
    }

    @Test
    fun `a waiting read goes on once the reader's client closes`() {
        val reader = ReadingClient(app)
        val wait = waiting(3)
        Thread.sleep(300)
        assertFalse(wait.isCompleted)
        reader.close()
        assertFalse(wait.after())
    }

    @Test
    fun `a waiting read goes on once the reader's cache file holds every page, and not on a part of them`() {
        val reader = ReadingClient(app)
        val wait = waiting(3)
        write(0, 1)
        Thread.sleep(500)
        assertFalse(wait.isCompleted)
        write(0, 1, 2)
        assertTrue(wait.after())
        reader.close()
    }
}

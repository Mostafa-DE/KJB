package app.lyrify.reading

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.LyrifyApplication
import kotlinx.coroutines.job
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * 5.4's `:reading` process: KJB's start-up stops right after the crash log there (no recovery, no DataStore, no
 * WorkManager follows), and its service reads a book in 5.4's order, replies each page and writes text that decodes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadingProcessTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun mainProcess() = ShadowApplication.setProcessName(context.packageName)

    @Test
    fun `in the reading process the app starts nothing after the crash log`() {
        assertEquals(0, started("${context.packageName}:reading"))
    }

    @Test
    fun `in the main process the same start launches its follows`() {
        assertTrue(started(context.packageName) >= 3)
    }

    @Test
    fun `the service reads the page shown first, then forward, then the rest, and writes text that decodes`() {
        val service = Robolectric.buildService(ReadingService::class.java).create().get()
        val pdf = File(context.cacheDir, "ar-amiri.pdf").also { it.writeBytes(checkNotNull(javaClass.getResource("/reading/ar-amiri.pdf")).readBytes()) }
        val out = File(context.filesDir, "shelf/text/0123-${PdfText.LAYER}.json.gz")
        val replies = mutableListOf<Pair<Int, Int>>()
        val replyTo = Messenger(Handler(Looper.getMainLooper()) { replies += it.what to it.arg1; true })
        Messenger(service.onBind(Intent())).send(
            Message.obtain(null, ReadingService.READ, 1, PdfText.Override.NONE.ordinal).apply {
                this.replyTo = replyTo
                data = Bundle().apply {
                    putParcelable(ReadingService.FD, ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY))
                    putString(ReadingService.OUT, out.path)
                }
            },
        )
        val until = System.currentTimeMillis() + 60_000
        while (replies.none { it.first == ReadingService.DONE } && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(listOf(ReadingService.PAGE to 1, ReadingService.PAGE to 2, ReadingService.PAGE to 0, ReadingService.DONE to 0), replies)
        val pages = GZIPInputStream(out.inputStream()).bufferedReader().use { Json.decodeFromString(ListSerializer(PageText.serializer()), it.readText()) }
        assertEquals(listOf(0, 1, 2), pages.map { it.page })
        assertTrue(pages.all { it.lines.isNotEmpty() })
        assertEquals(false, File(out.path + ".new").exists())
    }

    @Test
    fun `the order is the page shown, then forward, then the pages before it`() {
        assertEquals(listOf(2, 3, 4, 0, 1), ReadingService.order(5, 2))
        assertEquals(listOf(0, 1, 2), ReadingService.order(3, 0))
        assertEquals(listOf(0, 1), ReadingService.order(2, 7))
        assertEquals(emptyList<Int>(), ReadingService.order(0, 0))
    }

    /** How many jobs a fresh [LyrifyApplication.onCreate] leaves on [Lyrify.background] in the process [name]. */
    private fun started(name: String): Int {
        ShadowApplication.setProcessName(name)
        val app = LyrifyApplication()
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }
            .invoke(app, (context as ContextWrapper).baseContext)
        val before = Lyrify.background.coroutineContext.job.children.toSet()
        app.onCreate()
        return Lyrify.background.coroutineContext.job.children.count { it !in before }
    }
}

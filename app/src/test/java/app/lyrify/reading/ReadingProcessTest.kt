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
import app.lyrify.ai.api.Wire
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
 * WorkManager follows), and its service reads a book in 5.4's order, replies each page (in parts no longer than a
 * oneway message carries) and writes text that decodes; a page PdfBox fails on goes to OCR
 * (broken-scan.pdf: the same broken page before a scan), a failed write fails.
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
        val out = File(context.filesDir, "shelf/text/0123-${PdfText.LAYER}.json.gz")
        val replies = read("ar-amiri", out, 1)
        assertEquals(listOf(ReadingService.PAGE to 1, ReadingService.PAGE to 2, ReadingService.PAGE to 0, ReadingService.DONE to 0), replies.map { it.what to it.arg1 })
        val pages = GZIPInputStream(out.inputStream()).bufferedReader().use { Json.decodeFromString(ListSerializer(PageText.serializer()), it.readText()) }
        assertEquals(listOf(0, 1, 2), pages.map { it.page })
        assertTrue(pages.all { it.lines.isNotEmpty() })
        assertEquals(false, File(out.path + ".new").exists())
    }

    @Test
    fun `a page PdfBox fails on goes to OCR and the book goes on`() {
        val out = File(context.filesDir, "shelf/text/0456-${PdfText.LAYER}.json.gz")
        val replies = read("broken", out, 0)
        assertEquals(listOf(ReadingService.PAGE to 0, ReadingService.PAGE to 1, ReadingService.PAGE to 2, ReadingService.DONE to 0), replies.map { it.what to it.arg1 })
        val broken = Json.decodeFromString(PageText.serializer(), checkNotNull(replies[1].text))
        assertEquals(PageSource.OCR to emptyList<TextLine>(), broken.source to broken.lines)
    }

    @Test
    fun `a page PdfBox fails on before a scan does not fail the scan's layer check`() {
        val replies = read("broken-scan", File(context.filesDir, "shelf/text/0457-${PdfText.LAYER}.json.gz"), 0)
        val scan = Json.decodeFromString(PageText.serializer(), checkNotNull(replies[1].text))
        assertEquals(PageSource.SCAN_LAYER to listOf("Kit read the scan.".split(' ')), scan.source to scan.lines.map { line -> line.words.map { it.text } })
    }

    @Test
    fun `a page longer than one oneway message arrives whole, in parts`() {
        val replies = read("dense", File(context.filesDir, "shelf/text/0789-${PdfText.LAYER}.json.gz"), 0)
        val parts = replies.filter { it.what == ReadingService.PAGE }
        assertTrue(parts.size > 1 && parts.all { it.arg1 == 0 && checkNotNull(it.text).length <= Wire.RESULT_PART_CHARS })
        assertEquals(parts.indices.toList(), parts.map { it.arg2 })
        val page = Json.decodeFromString(PageText.serializer(), checkNotNull(Wire.joined { part -> parts.getOrNull(part)?.text }))
        assertEquals(3_000, page.lines.sumOf { it.words.size })
        assertEquals(ReadingService.DONE, replies.last().what)
    }

    @Test
    fun `a book whose text cannot be written fails, to try again`() {
        val blocked = File(context.filesDir, "blocked").apply { writeText("Wren") }
        val replies = read("ar-amiri", File(blocked, "0123-${PdfText.LAYER}.json.gz"), 0)
        assertEquals(ReadingService.FAILED to PdfText.Refusal.RETRY.ordinal, replies.last().what to replies.last().arg1)
    }

    @Test
    fun `the order is the page shown, then forward, then the pages before it`() {
        assertEquals(listOf(2, 3, 4, 0, 1), ReadingService.order(5, 2))
        assertEquals(listOf(0, 1, 2), ReadingService.order(3, 0))
        assertEquals(listOf(0, 1), ReadingService.order(2, 7))
        assertEquals(emptyList<Int>(), ReadingService.order(0, 0))
    }

    private class Reply(val what: Int, val arg1: Int, val arg2: Int, val text: String?)

    /** The service's replies to one READ of the fixture [name] from page [first], written to [out], up to DONE or FAILED. */
    private fun read(name: String, out: File, first: Int): List<Reply> {
        val service = Robolectric.buildService(ReadingService::class.java).create().get()
        val pdf = File(context.cacheDir, "$name.pdf").also { it.writeBytes(checkNotNull(javaClass.getResource("/reading/$name.pdf")).readBytes()) }
        val replies = mutableListOf<Reply>()
        val replyTo = Messenger(Handler(Looper.getMainLooper()) { replies += Reply(it.what, it.arg1, it.arg2, it.data.getString(ReadingService.TEXT)); true })
        Messenger(service.onBind(Intent())).send(
            Message.obtain(null, ReadingService.READ, first, PdfText.Override.NONE.ordinal).apply {
                this.replyTo = replyTo
                data = Bundle().apply {
                    putParcelable(ReadingService.FD, ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY))
                    putString(ReadingService.OUT, out.path)
                }
            },
        )
        val until = System.currentTimeMillis() + 60_000
        while (replies.none { it.what == ReadingService.DONE || it.what == ReadingService.FAILED } && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        return replies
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

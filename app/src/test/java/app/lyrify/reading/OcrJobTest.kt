package app.lyrify.reading

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 5.4's OCR jobs in `:reading`: kinds.pdf's scan and picture pages are read by OCR in the reader's order once KJB gives
 * the models; without them an OCR page waits in the cache, and a page read by other models is kept (one copy per
 * book); the layer check's decision is kept in `.layercheck`, and any record decides; a page that ended `:reading` is
 * not reached again; a book that overflowed the stack ends `:reading`; a read hears PROGRESS while an OCR page before
 * it stops and while its own page runs long, up to 3 minutes with no other reply; the background reading waits while
 * the sound analysis runs. The nets and the page drawing are fakes: no box is found, so each OCR page is read with no
 * lines.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OcrJobTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val models = File(context.filesDir, "shelf/ocr-models")
    private val drawn = CopyOnWriteArrayList<Int>()

    @Before
    fun fresh() {
        PdfText.overflowed = false
        ShadowProcess.clearKilledProcesses()
    }

    @Test
    fun `with the models the scan and the picture are read by OCR in the reader's order, with OCR's layer, and the text page is not`() {
        val out = File(context.filesDir, "shelf/text/1a01-${PdfText.LAYER}.json.gz")
        val replies = readPdf("kinds", out, 1, service = service(), models = models)
        assertEquals(listOf(ReadingService.PAGE to 1, ReadingService.PAGE to 2, ReadingService.PAGE to 0, ReadingService.DONE to 0), replies.map { it.what to it.arg1 })
        // Page 1, then the layer check's OCR of the scan (page 0), which is the page's own reading when its layer fails.
        assertEquals(listOf(1, 0), drawn)
        val pages = ReadingService.cached(out).associateBy { it.page }
        assertEquals(listOf(PageSource.OCR to Ocr.LAYER, PageSource.OCR to Ocr.LAYER, PageSource.TEXT to PdfText.LAYER), (0..2).map { pages.getValue(it).let { page -> page.source to page.layer } })
        assertFalse(File(out.path + ".page").exists())
        assertEquals(LayerCheck(false, Ocr.LAYER), StateFiles.read(StateFiles.layerCheck(out), LayerCheck.serializer()))
    }

    @Test
    fun `the layer check stores a record only for a decision OCR made`() {
        val asked = mutableListOf<Int>()
        val agrees = { i: Int -> asked += i; i != 4 }
        // Private-use letters: the file's side drops the layer before OCR is asked.
        assertEquals(false to null, ReadingService.decideLayer(listOf(0 to "\uE000\uE001\uE002"), agrees))
        // No scan page in the window: kept, with nothing for OCR to decide.
        assertEquals(true to null, ReadingService.decideLayer(emptyList(), agrees))
        assertEquals(emptyList<Int>(), asked)
        val scans = listOf(0 to "Kit", 2 to "read")
        assertEquals(true to null, ReadingService.decideLayer(scans, null))
        assertEquals(true to LayerCheck(true, Ocr.LAYER), ReadingService.decideLayer(scans, agrees))
        assertEquals(false to LayerCheck(false, Ocr.LAYER), ReadingService.decideLayer(scans + (4 to "the"), agrees))
    }

    @Test
    fun `a page read by OCR is read again when the person turned it`() {
        val out = File(context.filesDir, "shelf/text/1a07-${PdfText.LAYER}.json.gz")
        readPdf("kinds", out, 0, service = service(), models = models)
        drawn.clear()
        readPdf("kinds", out, 0, service = service(), models = models, turns = mapOf(1 to 1))
        assertEquals(listOf(1), drawn)
    }

    @Test
    fun `a stored layer check decides with no check drawn, whatever layer it was decided under`() {
        val out = File(context.filesDir, "shelf/text/1a06-${PdfText.LAYER}.json.gz").also { it.parentFile?.mkdirs() }
        StateFiles.write(StateFiles.layerCheck(out), LayerCheck.serializer(), LayerCheck(true, "ocr:pp4:pdfbox-2.0.27.0:r1:f1"))
        readPdf("kinds", out, 1, service = service(), models = models)
        assertEquals(listOf(1), drawn)
        assertEquals(PageSource.SCAN_LAYER, ReadingService.cached(out).single { it.page == 0 }.source)
    }

    @Test
    fun `without the models an OCR page waits, and the read with them reads only that page`() {
        val out = File(context.filesDir, "shelf/text/1a02-${PdfText.LAYER}.json.gz")
        val before = readPdf("kinds", out, 0, service = service())
        assertEquals(emptyList<Int>(), drawn)
        assertEquals(listOf(PageSource.SCAN_LAYER, PageSource.OCR, PageSource.TEXT), ReadingService.cached(out).sortedBy { it.page }.map { it.source })
        assertNull(before.last().data.getString(ReadingService.HASH))
        // No OCR decided the layer check, so nothing is stored for a later read with OCR to take.
        assertFalse(StateFiles.layerCheck(out).exists())
        val after = readPdf("kinds", out, 0, service = service(), models = models)
        assertEquals(listOf(ReadingService.PAGE to 1, ReadingService.DONE to 0), after.map { it.what to it.arg1 })
        assertEquals(listOf(1), drawn)
        assertEquals(Ocr.LAYER, ReadingService.cached(out).single { it.page == 1 }.layer)
    }

    @Test
    fun `a page read by other models is kept, as one read by these is`() {
        val out = File(context.filesDir, "shelf/text/1a03-${PdfText.LAYER}.json.gz")
        readPdf("kinds", out, 0, service = service(), models = models)
        val old = ReadingService.cached(out).map { if (it.page == 1) it.copy(layer = "ocr:pp4:pdfbox-2.0.27.0:r1:f1") else it }
        out.writeGzip(old)
        drawn.clear()
        val replies = readPdf("kinds", out, 0, service = service(), models = models)
        assertEquals(listOf(ReadingService.DONE to 0), replies.map { it.what to it.arg1 })
        assertEquals(emptyList<Int>(), drawn)
    }

    @Test
    fun `a page that ended the reading process is not reached again, at either stage`() {
        val out = File(context.filesDir, "shelf/text/1a04-${PdfText.LAYER}.json.gz")
        // OCR of page 1 ended `:reading` (out of memory): the next read keeps it read, with no text.
        File(out.path + ".page").apply { parentFile?.mkdirs(); writeText("1 ocr") }
        val replies = readPdf("kinds", out, 0, service = service(), models = models)
        assertEquals(ReadingService.DONE, replies.last().what)
        assertFalse(1 in drawn)
        assertEquals(Ocr.LAYER to emptyList<TextLine>(), ReadingService.cached(out).single { it.page == 1 }.let { it.layer to it.lines })
        assertFalse(File(out.path + ".page").exists())
        // PdfBox's walk of page 2 ended it: the page is not walked again, and goes to OCR.
        val walked = File(context.filesDir, "shelf/text/1a05-${PdfText.LAYER}.json.gz")
        File(walked.path + ".page").writeText("2 walk")
        readPdf("kinds", walked, 0, service = service())
        assertEquals(PageSource.OCR, ReadingService.cached(walked).single { it.page == 2 }.source)
    }

    @Test
    fun `KJB's process dying mid-book keeps the pages read, and the next read goes on from them`() {
        val out = File(context.filesDir, "shelf/text/1a06-${PdfText.LAYER}.json.gz")
        val kjb = Kjb()
        val service = service()
        // KJB dies as the first page comes: the book finishes that page, writes it and the service stops.
        kjb.dieAfter = 1
        readPdf("ten", out, 0, kjb, service)
        val kept = ReadingService.cached(out).map { it.page }
        assertTrue("$kept", kept.isNotEmpty() && kept.size < 10)
        assertTrue(org.robolectric.Shadows.shadowOf(service).isStoppedBySelf)
        val rest = readPdf("ten", out, 0, service = service())
        assertEquals((0 until 10).toSet() - kept.toSet(), rest.filter { it.what == ReadingService.PAGE }.map { it.arg1 }.toSet())
    }

    @Test
    fun `a book that overflowed the stack ends the reading process after it`() {
        val deep = "[".repeat(200_000) + "]".repeat(200_000)
        val replies = readPdf("deep", File(context.filesDir, "shelf/text/1a07-${PdfText.LAYER}.json.gz"), 0, bytes = pdfWithTrailer("/Deep $deep"))
        assertEquals(listOf(ReadingService.FAILED to PdfText.Refusal.UNREADABLE.ordinal), replies.map { it.what to it.arg1 })
        assertTrue(ShadowProcess.wasKilled(Process.myPid()))
    }

    @Test
    fun `the layer check's OCR half passes the file's text within CER 15% with no line reversed`() {
        fun page(vararg lines: String) = PageText(0, 600f, 800f, 0, PageSource.SCAN_LAYER, PdfText.LAYER, lines = lines.map { line ->
            TextLine(TextDir.RTL, TextBox(0f, 0f, 1f, 1f), line.split(' ').map { Word(it, TextBox(0f, 0f, 1f, 1f), 1) })
        })
        val lines = listOf("قرأ كيت الكتاب كله في ليلة واحدة قبل أن ينام", "وكتب أوك رسالة طويلة إلى صديقه عن المكتبة", "وذهب ورين إلى السوق القديم في الصباح الباكر", "ثم عادوا جميعا إلى البيت عند المساء", "صديقه")
        val read = page(*lines.toTypedArray())
        assertTrue(Ocr.agrees(page(*lines.dropLast(1).toTypedArray(), "صديقة"), read))
        assertFalse(Ocr.agrees(page("قرأ كيت الكتاب", "وكتب أوك"), read))
        // One short line stored backwards, as some producers write RTL layers: the page as a whole is still near.
        assertFalse(Ocr.agrees(page(*lines.dropLast(1).toTypedArray(), "صديقه".reversed()), read))
    }

    @Test
    fun `a page past its time is given up between net runs`() {
        val replay = Replay("mixed-r0")
        val error = runCatching { Ocr.page(replay, replay.image, 0, 1f, 1f, deadline = System.nanoTime()) }.exceptionOrNull()
        assertTrue("$error", error is java.util.concurrent.TimeoutException)
    }

    @Test
    fun `a read waiting for an OCR page to stop hears PROGRESS every 10 seconds until its read starts, for 3 minutes at most`() {
        val drawing = CountDownLatch(1)
        val drawn = CountDownLatch(1)
        val service = service().apply {
            images = {
                object : ReadingService.PageImages {
                    override fun page(index: Int): Ocr.Rgb {
                        drawing.countDown()
                        drawn.await(WAIT_S, TimeUnit.SECONDS)
                        return Ocr.Rgb(64, 64, FloatArray(64 * 64 * 3) { 255f })
                    }

                    override fun close() = Unit
                }
            }
        }
        val pdf = File(context.cacheDir, "kinds.pdf").also { it.writeBytes(checkNotNull(javaClass.getResource("/reading/kinds.pdf")).readBytes()) }
        val until = System.currentTimeMillis() + WAIT_S * 1_000
        fun read(kjb: Kjb, out: String, models: File?) {
            kjb.service = Messenger(service.onBind(Intent()))
            kjb.service.send(Message.obtain(null, ReadingService.READ, 1, 0).apply {
                replyTo = kjb.messenger
                data = Bundle().apply {
                    putParcelable(ReadingService.FD, ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY))
                    putString(ReadingService.OUT, File(context.filesDir, "shelf/text/$out-${PdfText.LAYER}.json.gz").path)
                    models?.let { putString(ReadingService.MODELS, it.path) }
                }
            })
        }
        fun idleUntil(done: () -> Boolean) {
            while (!done() && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
        }
        fun progress(kjb: Kjb) = kjb.replies.count { it.what == ReadingService.PROGRESS }
        fun answers(kjb: Kjb) = kjb.replies.filter { it.what != ReadingService.PROGRESS }.map { it.what to it.arg1 }
        val stopping = Kjb()
        val replaced = Kjb()
        val waiting = Kjb()
        val after = Kjb()
        try {
            read(stopping, "1a08", models)
            idleUntil { drawing.count == 0L }
            read(replaced, "1a09", null)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
            read(waiting, "1a0a", null)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
            assertEquals("a READ replaced hears no more; the next none past 3 minutes", listOf(6, 17), listOf(replaced, waiting).map(::progress))
            drawn.countDown()
            idleUntil { waiting.replies.any { it.what == ReadingService.DONE } }
            read(after, "1a0b", null)
            idleUntil { after.replies.any { it.what == ReadingService.DONE } }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))

            assertEquals(listOf(ReadingService.PAGE to 1, ReadingService.PAGE to 2, ReadingService.PAGE to 0, ReadingService.DONE to 0), answers(waiting))
            assertEquals("a READ with no page before it hears none", 0 to answers(waiting), progress(after) to answers(after))
            assertEquals("the stopped read hears its page, then nothing", listOf(ReadingService.PAGE to 1), answers(stopping))
            assertEquals(0, progress(stopping))
            assertEquals(emptyList<Pair<Int, Int>>(), answers(replaced))
        } finally {
            drawn.countDown()
        }
    }

    @Test
    fun `a started read hears PROGRESS every 10 seconds while its page is drawn and read by OCR, until 3 minutes pass with no page, and none once its replies fail`() {
        val drawing = Semaphore(0)
        val go = Semaphore(0)
        val service = service().apply {
            images = {
                object : ReadingService.PageImages {
                    override fun page(index: Int): Ocr.Rgb {
                        drawing.release()
                        go.tryAcquire(WAIT_S, TimeUnit.SECONDS)
                        return Ocr.Rgb(64, 64, FloatArray(64 * 64 * 3) { 255f })
                    }

                    override fun close() = Unit
                }
            }
        }
        val pdf = File(context.cacheDir, "kinds.pdf").also { it.writeBytes(checkNotNull(javaClass.getResource("/reading/kinds.pdf")).readBytes()) }
        val until = System.currentTimeMillis() + WAIT_S * 1_000
        fun read(kjb: Kjb, out: String) {
            kjb.service = Messenger(service.onBind(Intent()))
            kjb.service.send(Message.obtain(null, ReadingService.READ, 1, 0).apply {
                replyTo = kjb.messenger
                data = Bundle().apply {
                    putParcelable(ReadingService.FD, ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY))
                    putString(ReadingService.OUT, File(context.filesDir, "shelf/text/$out-${PdfText.LAYER}.json.gz").path)
                    putString(ReadingService.MODELS, models.path)
                }
            })
        }
        fun idleUntil(done: () -> Boolean) {
            while (!done() && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
        }
        fun progress(kjb: Kjb) = kjb.replies.count { it.what == ReadingService.PROGRESS }
        val long = Kjb()
        // Its second reply fails, as a full oneway buffer does: the book stops.
        val gone = Kjb(failAt = 2)
        try {
            read(long, "1a0c")
            idleUntil { drawing.tryAcquire() }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(100))
            assertEquals("page 1 drawn for 100 seconds", 10, progress(long))
            go.release()
            // Page 1, page 2 (text), then the layer check draws page 0: the 3 minutes count from page 2.
            idleUntil { drawing.tryAcquire() }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
            assertEquals("17 more, from page 2's reply", 27, progress(long))
            go.release()
            idleUntil { long.replies.any { it.what == ReadingService.DONE } }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
            assertEquals("none once the read ended", 27, progress(long))

            read(gone, "1a0d")
            idleUntil { drawing.tryAcquire() }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
            assertEquals("none after the reply that failed", 1, progress(gone))
        } finally {
            go.release(3)
        }
    }

    @Test
    fun `the background reading waits while the sound analysis runs, before it binds anything`() {
        // As SongFilesTest checks its worker: the run's first steps, read from the source. A shown book ends it first.
        val work = File("src/main/java/app/lyrify/reading/ReadingWork.kt").readText().substringAfter("class ReadingWorker").substringAfter("override suspend fun doWork(): Result {")
        assertEquals(listOf("if (ReadingWork.shown.isNotEmpty()) return Result.success()", "if (SoundAnalysis.running.isLocked) return Result.retry()"), work.trim().lineSequence().map { it.trim() }.filterNot { it.startsWith("//") }.take(2).toList())
    }

    @Test
    fun `the background reading's client is a background one, so it never stops a reader's read, and yields to a read-along user run`() {
        val work = File("src/main/java/app/lyrify/reading/ReadingWork.kt").readText().substringAfter("class ReadingWorker").substringBefore("companion object")
        assertEquals(listOf("val client = ReadingClient(app, background = true, yields = { synchronized(ReadAlong.gate) { ReadAlong.userRun != null } })"), work.lines().map { it.trim() }.filter { "ReadingClient(" in it })
    }

    private fun service(): ReadingService = Robolectric.buildService(ReadingService::class.java).create().get().apply {
        nets = { Blank }
        images = {
            object : ReadingService.PageImages {
                override fun page(index: Int): Ocr.Rgb = Ocr.Rgb(64, 64, FloatArray(64 * 64 * 3) { 255f }).also { drawn += index }

                override fun close() = Unit
            }
        }
    }

    private fun File.writeGzip(pages: List<PageText>) =
        java.util.zip.GZIPOutputStream(outputStream()).bufferedWriter().use { it.write(Json.encodeToString(ReadingService.PAGES, pages)) }

    /** Nets that find nothing on a page. */
    internal object Blank : Ocr.Nets {
        override val chars = listOf(listOf("<blank>", " "), listOf("<blank>", " "))

        override fun detect(x: FloatArray, height: Int, width: Int) = FloatArray(height * width)

        override fun recognize(which: Int, x: FloatArray, width: Int) = IntArray(width / 8) to FloatArray(width / 8)
    }

    /** A one-page PDF whose trailer dictionary also holds [extra], with a right cross-reference table. */
    private fun pdfWithTrailer(extra: String): ByteArray {
        val objects = listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>")
        val pdf = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { i, body -> pdf.length.also { pdf.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = pdf.length
        pdf.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { pdf.append("%010d 00000 n \n".format(it)) }
        pdf.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R $extra >>\nstartxref\n$xref\n%%EOF\n")
        return pdf.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private companion object {
        const val WAIT_S = 30L
    }
}

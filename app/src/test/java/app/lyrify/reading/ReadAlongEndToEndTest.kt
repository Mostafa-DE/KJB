package app.lyrify.reading

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import app.lyrify.R
import app.lyrify.ai.BookTiming
import app.lyrify.ai.Ctc
import app.lyrify.ai.Emissions
import app.lyrify.ai.MixSource
import app.lyrify.ai.Rates
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.security.SecureRandom
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.random.Random

/**
 * Read-along on the real shelf. End to end (council r1's gate): a PDF paired on an audiobook's sheet starts the user run, which reads the
 * PDF through the real reader service, makes the job, and steps it through the real `:readalong` service over STEP and
 * SLICE until the book is timed; the times then read back under the text hash the shelf holds for the PDF. Only the
 * model and the audio are fakes: each part's audio carries its part and time, and the model spells the book's words at
 * the frames they are spoken. Then Stop and Change PDF (r1 B6, N6) and make's resume and refusals (B3, N7). Council r2:
 * a PDF with a picture page or no text layer is refused before `:readalong` is bound, remembered, and its run ends (R4);
 * make writes nothing over a book's job before the text is read (R9); Stop and Change PDF stop the windows, a second
 * start joins the run going, and the run goes to the foreground first and lets go of the CPU at its end (R10). Council
 * r3: Stop on another book leaves this book's user run (S3); a book played after the run's loop ended gets a loop of
 * its own, the run stopping for its latest start only (r4); a book played twice while it waits is served from its latest
 * part (r4); one removed while it waits never runs (r4 T2); the book being served, played again from another part, is
 * served again from it (r5); a start of a removed book takes no CPU (r5); a run cut short takes out only its own plays,
 * never those a new run queued meanwhile (r5) nor one it replayed (r6); a run's end leaves a newer run's yield flag
 * up (r6); a start while a run goes keeps its progress up (r6); the user run takes the CPU at each step and lets go of it
 * at each of its six ends, stopping itself, and a failure in it is logged, never a crash (S5, S6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongEndToEndTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val random = Random(7)
    private val words = List(WORDS) { (0 until 3 + random.nextInt(5)).map { 'a' + random.nextInt(26) }.joinToString("") }
    private val parts = listOf(words.subList(0, SPLIT), words.subList(SPLIT, WORDS))

    /** Each part's frames: blank, then each word's letters a frame each with a blank after, then the separator. */
    private val labels = parts.map { said ->
        val out = IntArray(LEAD + said.sumOf { 2 * it.length + 2 } + LEAD)
        var at = LEAD
        said.forEach { word ->
            word.uppercase().forEach { c ->
                out[at] = LETTERS.indexOf(c) + FIRST_LETTER
                at += 2
            }
            out[at] = Ctc.SEPARATOR
            at += 2
        }
        out
    }

    /** Each word's first frame in its part. */
    private val starts = parts.flatMap { said -> said.runningFold(LEAD) { at, word -> at + 2 * word.length + 2 }.dropLast(1) }
    private val lengthsMs = labels.map { it.size * 20L }
    private val model = ReadAlongService.model
    private val audio = ReadAlongService.audio

    private fun log() = File(app.filesDir, "readalong/run.log").takeIf { it.isFile }?.readLines().orEmpty()

    /** A destroyed run's end, run on the main looper, so the next test can take the run; fails rather than hangs. */
    private fun ended() {
        val until = System.currentTimeMillis() + 20_000
        while (!runBlocking { ReadAlong.owning(user = false) {} }) {
            assertTrue("the run did not end", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** [shown] in lines of ten, a sentence each, on as many pages as they fill, after a page painted over with no text when [picture]. */
    private fun pdf(shown: List<String> = words, picture: Boolean = false): ByteArray {
        PDFBoxResourceLoader.init(app)
        val out = java.io.ByteArrayOutputStream()
        PDDocument().use { document ->
            if (picture) {
                val page = PDPage().also(document::addPage)
                PDPageContentStream(document, page).use { paint ->
                    paint.addRect(0f, 0f, page.mediaBox.width, page.mediaBox.height)
                    paint.fill()
                }
            }
            shown.chunked(10).chunked(LINES_PER_PAGE).forEach { lines ->
                val page = PDPage().also(document::addPage)
                PDPageContentStream(document, page).use { text ->
                    text.beginText()
                    text.setFont(PDType1Font.HELVETICA, 11f)
                    text.newLineAtOffset(50f, 740f)
                    lines.forEach { line ->
                        text.showText(line.joinToString(" ") + ".")
                        text.newLineAtOffset(0f, -16f)
                    }
                    text.endText()
                }
            }
            document.save(out)
        }
        return out.toByteArray()
    }

    /** A part's audio at 44.1 kHz: each sample its part and time, so the model knows what it hears. */
    private class Ramp(private val part: Int, private val frames: Long) : MixSource {
        private var at = 0L

        override val expectedFrames: Int get() = frames.toInt()

        override fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
            val n = min(count.toLong(), frames - at).coerceAtLeast(0).toInt()
            for (i in 0 until n) {
                left[offset + i] = ((part * 1_000 + (at + i).toDouble() / Rates.MIX) / SCALE).toFloat()
                right[offset + i] = left[offset + i]
            }
            at += n
            return n
        }

        override fun seek(frame: Long): Boolean {
            at = frame
            return true
        }

        override fun close() = Unit
    }

    /** The window's part and start from its middle sample, then the part's frames from there. */
    private fun spell(x: FloatArray): Emissions {
        val frames = if (x.size < 400) 0 else (x.size - 400) / 320 + 1
        val heard = x[x.size / 2] * SCALE
        val part = Math.round(heard / 1_000).toInt()
        val window = Math.round((heard - part * 1_000 - x.size / 2.0 / Rates.SPEECH) / Ctc.SONG_HOP_SEC).toInt()
        val first = window * Ctc.SONG_HOP_FRAMES
        return Emissions(frames, Ctc.CLASSES, DoubleArray(frames * Ctc.CLASSES) { i ->
            if (i % Ctc.CLASSES == labels[part].getOrElse(first + i / Ctc.CLASSES) { Ctc.BLANK }) SURE else UNSURE
        })
    }

    @After
    fun cleanUp() {
        ReadAlongService.model = model
        ReadAlongService.audio = audio
        ReadAlong.modelFile(app).delete()
    }

    /** The PDF opened with KJB and a two-part audiobook on the shelf, its parts' files noted: the book, the PDF and the files. */
    private fun seed(pdf: ByteArray = pdf()): Triple<ShelfId, ShelfId, List<File>> {
        ShelfGraph.start(app)
        val pdfFile = File(app.cacheDir, "Salt Lattice.pdf").apply { writeBytes(pdf) }
        val opened = checkNotNull(runBlocking { ShelfGraph.openPdf(app, Uri.fromFile(pdfFile)) })
        val book = ShelfId.random(SecureRandom())
        val keys = List(2) { "sha256:" + ShelfId.random(SecureRandom()).hex.repeat(2) }
        val files = List(2) { File(app.filesDir, "books/${book.hex}/part$it.m4b").apply { parentFile?.mkdirs(); writeText("audio") } }
        assertTrue(
            runBlocking {
                ShelfGraph.change(app) { shelf, clock ->
                    val record = ShelfRecord(book, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive("Salt Lattice"))), mapOf("title" to Stamp(clock.next(), clock.device)))
                    shelf.copy(
                        records = shelf.records + (book to record),
                        parts = shelf.parts + keys.mapIndexed { k, key -> (book to key) to RecordPart(book, key, JsonObject(mapOf("index" to JsonPrimitive(k), "length" to JsonPrimitive(lengthsMs[k]))), emptyMap()) },
                    )
                }
            },
        )
        assertTrue(ShelfGraph.store(app).notePaths(keys.indices.associate { files[it].path to (book to keys[it]) }))
        return Triple(book, opened, files)
    }

    private fun members(book: ShelfId) = ShelfGraph.shelf.value!!.identity().groupOf(book).toList()

    private fun pdfKey(pdf: ShelfId) = ShelfGraph.shelf.value!!.let { shelf -> shelf.parts.values.first { it.recordId in shelf.identity().groupOf(pdf) }.key }

    private fun job(book: ShelfId, files: List<File>, hash: String, pdf: ShelfId) =
        ReadAlongJob(book.hex, hash, files.map { it.path }, lengthsMs, 0, words.map { it.uppercase() }, listOf(WORDS), pdf = pdfKey(pdf))

    /**
     * `:reading` as Binder gives it: its own copy of the PDF's descriptor (the file [pdfOf] names for the read's out),
     * since in one process the client's close would close it, and the OCR [models] folder when given; it counts the reads,
     * [onRead] told of each.
     */
    private fun reading(
        service: ReadingService = Robolectric.buildService(ReadingService::class.java).create().get(),
        pdfOf: (out: String) -> File = { File(app.cacheDir, "Salt Lattice.pdf") },
        models: File? = null,
        onRead: () -> Unit = {},
    ): java.util.concurrent.atomic.AtomicInteger {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val reading = Messenger(service.onBind(Intent()))
        val copying = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == ReadingService.READ) {
                reads.incrementAndGet()
                onRead()
            }
            reading.send(
                Message.obtain(message).apply {
                    if (what == ReadingService.READ) {
                        data = Bundle(data).apply {
                            putParcelable(ReadingService.FD, ParcelFileDescriptor.open(pdfOf(getString(ReadingService.OUT).orEmpty()), ParcelFileDescriptor.MODE_READ_ONLY))
                            models?.let { putString(ReadingService.MODELS, it.path) }
                        }
                    }
                },
            )
            true
        })
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(Intent(app, ReadingService::class.java), ComponentName(app, ReadingService::class.java), copying.binder)
        return reads
    }

    /**
     * `:reading` with the background reading's own client and read (the worker's call, with the OCR models) on Scan.pdf's
     * picture page, or [read]'s read of it given the models as the worker gives them once they are here, held at its
     * drawing until [drawn] opens; read-along reads Salt Lattice.pdf. Returns once the page is being drawn: the client,
     * whose ends go to [stopped], and the reads counted.
     */
    private fun drawing(drawn: CountDownLatch, stopped: MutableList<PdfText.Refusal?>, read: (() -> Unit)? = null): Pair<ReadingClient, AtomicInteger> {
        File(app.cacheDir, "Scan.pdf").writeBytes(pdf(words.take(10), picture = true))
        val drawing = CountDownLatch(1)
        val service = Robolectric.buildService(ReadingService::class.java).create().get().apply {
            nets = { OcrJobTest.Blank }
            images = {
                object : ReadingService.PageImages {
                    override fun page(index: Int): Ocr.Rgb {
                        drawing.countDown()
                        drawn.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        return Ocr.Rgb(64, 64, FloatArray(64 * 64 * 3) { 255f })
                    }

                    override fun close() = Unit
                }
            }
        }
        val reads = reading(service, pdfOf = { out -> File(app.cacheDir, if (out == ReadingService.textFile(app.filesDir, SCAN).path) "Scan.pdf" else "Salt Lattice.pdf") }, models = File(app.filesDir, "shelf/ocr-models").takeIf { read != null })
        val background = ReadingClient(app, background = true)
        if (read != null) read() else background.read(File(app.cacheDir, "Scan.pdf"), ReadingService.textFile(app.filesDir, SCAN), 0, true, object : ReadingClient.Reader {
            override fun contents(entries: List<Contents>) = Unit

            override fun page(text: PageText) = Unit

            override fun ended(failed: PdfText.Refusal?) {
                stopped += failed
            }
        }, File(app.filesDir, "shelf/ocr-models"))
        val until = System.currentTimeMillis() + TIMEOUT_MS
        while (drawing.count > 0 && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals("the background reading's OCR page was not reached", 0L, drawing.count)
        return background to reads
    }

    /** A `:readalong` that never answers and counts the steps it is sent. */
    private fun silent(): java.util.concurrent.atomic.AtomicInteger {
        val steps = java.util.concurrent.atomic.AtomicInteger()
        val service = Messenger(Handler(Looper.getMainLooper()) { message -> if (message.what == ReadAlongService.STEP) steps.incrementAndGet(); true })
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(Intent(app, ReadAlongService::class.java), ComponentName(app, ReadAlongService::class.java), service.binder)
        return steps
    }

    /** The run [pair] started, driven until it stops itself or [ms] went by. */
    private fun started(ms: Long = TIMEOUT_MS): ReadAlongRun {
        val run = Robolectric.buildService(ReadAlongRun::class.java, checkNotNull(shadowOf(app).nextStartedService) { "no run started; log: ${log()}" }).create().startCommand(0, 1).get()
        val until = System.currentTimeMillis() + ms
        while (!shadowOf(run).isStoppedBySelf && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return run
    }

    @Test
    fun `a PDF paired on the sheet is read, stepped through the read-along process and timed, and the reader finds the times by its text hash`() {
        val (book, pdf, files) = seed()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_BATTERY_LOW, false))
        ReadAlongService.model = { ::spell to AutoCloseable {} }
        ReadAlongService.audio = { path -> Ramp(files.indexOfFirst { it.path == path }, lengthsMs[files.indexOfFirst { it.path == path }] * Rates.MIX / 1_000) }
        val service = Robolectric.buildService(ReadAlongService::class.java).create().get()
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(Intent(app, ReadAlongService::class.java), ComponentName(app, ReadAlongService::class.java), service.onBind(Intent()))
        val run = Robolectric.buildService(ReadAlongRun::class.java).create().get()
        val foregroundAtReads = mutableListOf<Boolean>()
        val reads = reading { foregroundAtReads += shadowOf(run).lastForegroundNotification != null }

        try {
            runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
            val started = checkNotNull(shadowOf(app).nextStartedService) { "no run started; log: ${log()}" }
            ShadowPowerManager.clearWakeLocks()
            // In the foreground before the text is read or a step handed; the controller's startCommand would also run the main looper.
            run.onStartCommand(started, 0, 1)
            assertNotNull(shadowOf(run).lastForegroundNotification)
            assertEquals(0, reads.get())
            val lock = ShadowPowerManager.getLatestWakeLock()
            val until = System.currentTimeMillis() + TIMEOUT_MS
            while (!shadowOf(run).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertTrue("the run did not end; step ${ReadAlong.readJob(app, book.hex)?.step}, text ${File(app.filesDir, "shelf/text").list()?.toList()}; log: ${log()}", shadowOf(run).isStoppedBySelf)
            assertEquals(true, foregroundAtReads.firstOrNull())

            val shelf = ShelfGraph.shelf.value!!
            val pdfKey = shelf.parts.values.first { it.recordId in shelf.identity().groupOf(pdf) }.key
            val hash = shelf.textHashes.firstOrNull { it.partKey == pdfKey && it.layer == PdfText.LAYER }
            assertNotNull("no text hash for the PDF on the shelf; log: ${log()}", hash)
            val times = ReadAlong.times(app, book.hex, hash!!.hash)!!
            assertEquals("log: ${log()}", words.indices.toSet(), times.keys)
            words.indices.forEach { i -> assertTrue("word $i at ${times.getValue(i).start}, said at ${starts[i]}", abs(times.getValue(i).start - starts[i]) <= 2) }
            // The book is finished: its job ends and the charging windows stop.
            assertEquals(true, ReadAlong.readJob(app, book.hex)?.ended)
            assertEquals(WorkInfo.State.CANCELLED, WorkManager.getInstance(app).getWorkInfosForUniqueWork(ReadAlong.WINDOWS).get().single().state)
            run.onDestroy()
            assertFalse(lock.isHeld)
        } finally {
            service.onUnbind(Intent())
        }
    }

    @Test
    fun `Stop waits for the run going to end, then removes the book's job, times and greedy words, so nothing writes back`() {
        val (book, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        val late = job(book, files, "h1", pdf)
        ReadAlong.save(app, late, mapOf(0 to BookTiming.WordTime(1, 2)))
        ReadAlong.replace(ReadAlong.greedyFile(app, book.hex), "WREN")
        val going = CompletableDeferred<Unit>()
        CoroutineScope(Dispatchers.Default).launch {
            ReadAlong.owning(user = true) {
                ReadAlong.serving(book.hex)
                try {
                    going.complete(Unit)
                    awaitCancellation()
                } finally {
                    // A slice's save already under way as the run is stopped.
                    Thread.sleep(200)
                    ReadAlong.writeJob(app, late)
                }
            }
        }
        runBlocking {
            withTimeout(30_000) { going.await() }
            ReadAlong.pair(app, book.hex, members(book), null, 0)
        }

        assertNull(ReadAlong.readJob(app, book.hex))
        assertEquals(emptyMap<Int, BookTiming.WordTime>(), ReadAlong.times(app, book.hex, "h1"))
        assertFalse(ReadAlong.greedyFile(app, book.hex).exists())
        assertTrue(log().last().endsWith("read-along: stopped"))
    }

    @Test
    fun `picking the PDF the book is already paired with keeps its job`() {
        val (book, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        ReadAlong.writeJob(app, job(book, files, "h1", pdf))
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 1) }

        assertEquals("h1", ReadAlong.readJob(app, book.hex)?.textHash)
    }

    @Test
    fun `make logs why it makes no job`() {
        val (book, _, _) = seed()

        assertNull(runBlocking { ReadAlong.make(app, book, 0) })
        assertTrue(log().toString(), log().last().endsWith("read-along: the book is not paired"))
    }

    @Test
    fun `a job resumed for another part saves that part as the one playing at once, before any step, and queues the windows`() {
        val (book, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.writeJob(app, job(book, files, "h1", pdf).copy(timed = setOf(0), failures = 3, stuck = "audiobook file missing"))

        assertEquals(1, runBlocking { ReadAlong.make(app, book, 1) }?.first?.playing)
        assertEquals(1, ReadAlong.readJob(app, book.hex)?.playing)
        // Played again, a stuck book is served again (r2 R7).
        assertEquals(null to 0, ReadAlong.readJob(app, book.hex)?.let { it.stuck to it.failures })
        val windows = WorkManager.getInstance(app).getWorkInfosForUniqueWork(ReadAlong.WINDOWS).get().single().state
        assertTrue("windows $windows", windows == WorkInfo.State.ENQUEUED || windows == WorkInfo.State.RUNNING)
    }

    @Test
    fun `a PDF with a picture page is refused before read-along's process is bound, remembered until its text hash comes, and its run ends`() {
        val (book, pdf, _) = seed(pdf(picture = true))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val reads = reading()
        val steps = silent()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }

        assertTrue("the run did not end; log ${log()}", shadowOf(started()).isStoppedBySelf)
        assertEquals(0, steps.get())
        assertTrue((shadowOf(app).boundServiceConnections + shadowOf(app).unboundServiceConnections).none { it is ReadAlongPort })
        assertEquals(true to "", ReadAlong.readJob(app, book.hex)?.let { it.ended to it.textHash })
        assertTrue(log().toString(), log().any { it.endsWith("read-along: page text not ready, 1 pages need OCR") })
        // Played again, nothing is read again; the windows skip it.
        val read = reads.get()
        ReadAlong.start(app, book, 0)
        assertTrue(shadowOf(started()).isStoppedBySelf)
        assertEquals(read to 0, reads.get() to steps.get())
        assertNull(ReadAlong.next(app))
        // Once the PDF has a text hash (its pages read by OCR), the refusal goes.
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h9", 10)) } })
        assertNull(ReadAlong.next(app))
        assertNull(ReadAlong.readJob(app, book.hex))
    }

    @Test
    fun `the user run's read waiting past 30 seconds behind the background reading's OCR page is read and reaches its job, and the stopped read ends to try again`() {
        val (book, pdf, _) = seed()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val drawn = CountDownLatch(1)
        val stopped = mutableListOf<PdfText.Refusal?>()
        val (background, reads) = drawing(drawn, stopped)
        val until = System.currentTimeMillis() + TIMEOUT_MS
        var run: ServiceController<ReadAlongRun>? = null
        try {
            runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
            // The background client's bind is listed first.
            run = Robolectric.buildService(ReadAlongRun::class.java, generateSequence { shadowOf(app).nextStartedService }.first { it.component?.className == ReadAlongRun::class.java.name }).create().startCommand(0, 1)
            while (reads.get() < 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals("log: ${log()}", 2, reads.get())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(45))
            drawn.countDown()
            while (steps.get() == 0 && !shadowOf(run.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertTrue(log().toString(), log().none { "trying again later" in it })
            assertEquals("the run reached its job; log: ${log()}", 1, steps.get())
            assertEquals(listOf<PdfText.Refusal?>(PdfText.Refusal.RETRY), stopped)
        } finally {
            drawn.countDown()
            background.close()
            run?.destroy()
            ended()
        }
    }

    @Test
    fun `a background reading run started while the user run reads sends no READ, so the user run's read goes on and reaches its job`() {
        val (book, pdf, _) = seed()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val drawn = CountDownLatch(1)
        val (background, reads) = drawing(drawn, mutableListOf())
        val until = System.currentTimeMillis() + TIMEOUT_MS
        var run: ServiceController<ReadAlongRun>? = null
        var result: ListenableFuture<ListenableWorker.Result>? = null
        try {
            runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
            run = Robolectric.buildService(ReadAlongRun::class.java, generateSequence { shadowOf(app).nextStartedService }.first { it.component?.className == ReadAlongRun::class.java.name }).create().startCommand(0, 1)
            while (reads.get() < 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals("log: ${log()}", 2, reads.get())
            // A reader's leave asks for the background run at once (design F), as WorkManager then starts it.
            result = TestListenableWorkerBuilder.from(app, ReadingWorker::class.java)
                .setInputData(workDataOf("file" to File(app.cacheDir, "Scan.pdf").path, "key" to LEFT, "title" to "Scan", "record" to "", "pages" to 2))
                .build()
                .startWork()
            while (!result.isDone && reads.get() < 3 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(45))
            drawn.countDown()
            while (steps.get() == 0 && !shadowOf(run.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertTrue(log().toString(), log().none { "trying again later" in it })
            assertEquals("the run reached its job; log: ${log()}", 1, steps.get())
            assertEquals("the background run sent no READ", 2, reads.get())
            assertEquals(ListenableWorker.Result.retry(), result.get(1, TimeUnit.SECONDS))
            assertFalse("a run that waited is not counted", StateFiles.book(ReadingService.textFile(app.filesDir, LEFT)).exists())
        } finally {
            result?.cancel(true)
            drawn.countDown()
            background.close()
            run?.destroy()
            ended()
        }
    }

    @Test
    fun `a background reading run that passed its start before the user run began sends no READ after it, so the user run's read goes on`() {
        val (book, pdf, _) = seed()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val drawn = CountDownLatch(1)
        val (background, reads) = drawing(drawn, mutableListOf())
        val until = System.currentTimeMillis() + TIMEOUT_MS
        val foregroundAsked = CountDownLatch(1)
        val foreground = SettableFuture.create<Void?>()
        var run: ServiceController<ReadAlongRun>? = null
        var result: ListenableFuture<ListenableWorker.Result>? = null
        try {
            // The worker passes its start's check with no user run, then waits at its foreground start.
            result = TestListenableWorkerBuilder.from(app, ReadingWorker::class.java)
                .setInputData(workDataOf("file" to File(app.cacheDir, "Scan.pdf").path, "key" to LEFT, "title" to "Scan", "record" to "", "pages" to 2))
                .setForegroundUpdater { _, _, _ -> foregroundAsked.countDown(); foreground }
                .build()
                .startWork()
            while (foregroundAsked.count > 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals("the worker did not reach its foreground start", 0L, foregroundAsked.count)
            runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
            run = Robolectric.buildService(ReadAlongRun::class.java, generateSequence { shadowOf(app).nextStartedService }.first { it.component?.className == ReadAlongRun::class.java.name }).create().startCommand(0, 1)
            while (reads.get() < 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals("log: ${log()}", 2, reads.get())
            foreground.set(null)
            while (!result.isDone && reads.get() < 3 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(45))
            drawn.countDown()
            while (steps.get() == 0 && !shadowOf(run.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertTrue(log().toString(), log().none { "trying again later" in it })
            assertEquals("the run reached its job; log: ${log()}", 1, steps.get())
            assertEquals("the background run sent no READ", 2, reads.get())
            assertEquals(ListenableWorker.Result.retry(), result.get(1, TimeUnit.SECONDS))
        } finally {
            result?.cancel(true)
            foreground.set(null)
            drawn.countDown()
            background.close()
            run?.destroy()
            ended()
        }
    }

    @Test
    fun `a user run started while the background reading run's READ is out stops that read, which tries again, and its own read goes on`() {
        val (book, pdf, _) = seed()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val drawn = CountDownLatch(1)
        var result: ListenableFuture<ListenableWorker.Result>? = null
        val (background, reads) = drawing(drawn, mutableListOf()) {
            result = TestListenableWorkerBuilder.from(app, ReadingWorker::class.java)
                .setInputData(workDataOf("file" to File(app.cacheDir, "Scan.pdf").path, "key" to SCAN, "title" to "Scan", "record" to "", "pages" to 2))
                .build()
                .startWork()
        }
        val until = System.currentTimeMillis() + TIMEOUT_MS
        var run: ServiceController<ReadAlongRun>? = null
        try {
            assertEquals(1, reads.get())
            runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
            run = Robolectric.buildService(ReadAlongRun::class.java, generateSequence { shadowOf(app).nextStartedService }.first { it.component?.className == ReadAlongRun::class.java.name }).create().startCommand(0, 1)
            while (reads.get() < 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals("log: ${log()}", 2, reads.get())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(45))
            drawn.countDown()
            while ((steps.get() == 0 && !shadowOf(run.get()).isStoppedBySelf || result?.isDone != true) && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertTrue(log().toString(), log().none { "trying again later" in it })
            assertEquals("the run reached its job; log: ${log()}", 1, steps.get())
            assertEquals(2, reads.get())
            assertEquals(ListenableWorker.Result.retry(), result?.get(1, TimeUnit.SECONDS))
        } finally {
            result?.cancel(true)
            drawn.countDown()
            background.close()
            run?.destroy()
            ended()
        }
    }

    @Test
    fun `a user run whose read hears nothing for 3 minutes ends to try again, its sheet says so, and its next play reads on`() {
        val (book, pdf, _) = seed()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val drawn = CountDownLatch(1)
        val (background, reads) = drawing(drawn, mutableListOf())
        val until = System.currentTimeMillis() + TIMEOUT_MS
        val runs = mutableListOf<ServiceController<ReadAlongRun>>()
        fun next() = Robolectric.buildService(ReadAlongRun::class.java, generateSequence { shadowOf(app).nextStartedService }.first { it.component?.className == ReadAlongRun::class.java.name }).create().startCommand(0, 1).also { runs += it }
        try {
            runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
            val first = next()
            while (reads.get() < 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals("log: ${log()}", 2, reads.get())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(4))
            while (!shadowOf(first.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertTrue(log().toString(), log().last().endsWith("read-along: the text was not read (RETRY); trying again later"))
            assertEquals(ReadAlong.Hold.TEXT, ReadAlong.hold(app, members(book)))

            drawn.countDown()
            assertTrue(ReadAlong.start(app, book, 0))
            val again = next()
            while (steps.get() == 0 && !shadowOf(again.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertEquals("the run reached its job; log: ${log()}", 1, steps.get())
            assertNull(ReadAlong.hold(app, members(book)))
        } finally {
            drawn.countDown()
            background.close()
            runs.forEach { it.destroy() }
            ended()
        }
    }

    /** A PDF only its owner's password opens. */
    private fun locked(): ByteArray {
        PDFBoxResourceLoader.init(app)
        return java.io.ByteArrayOutputStream().also { bytes ->
            PDDocument().use { document ->
                document.addPage(PDPage())
                document.protect(StandardProtectionPolicy("kit-owner", "wren-reader", AccessPermission()))
                document.save(bytes)
            }
        }.toByteArray()
    }

    /** The user run [pair] started, driven until it stops itself, then destroyed and its end run. */
    private fun ran() {
        val run = Robolectric.buildService(ReadAlongRun::class.java, generateSequence { shadowOf(app).nextStartedService }.first { it.component?.className == ReadAlongRun::class.java.name }).create().startCommand(0, 1)
        val until = System.currentTimeMillis() + TIMEOUT_MS
        while (!shadowOf(run.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("the run did not end; log ${log()}", shadowOf(run.get()).isStoppedBySelf)
        run.destroy()
        ended()
    }

    @Test
    fun `a PDF KJB can't read, locked, protected, too big or broken, ends the user run with why on its sheet, never that a play tries again`() {
        PDFBoxResourceLoader.init(app)
        val big = java.io.ByteArrayOutputStream().also { bytes ->
            PDDocument().use { document ->
                repeat(3_001) { document.addPage(PDPage()) }
                document.save(bytes)
            }
        }.toByteArray()
        val drm = checkNotNull(javaClass.getResource("/reading/drm.pdf")).readBytes()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        for ((bytes, hold) in listOf(locked() to ReadAlong.Hold.LOCKED, drm to ReadAlong.Hold.LOCKED, big to ReadAlong.Hold.TOO_BIG, "not a PDF".toByteArray() to ReadAlong.Hold.UNREADABLE)) {
            val (book, pdf, _) = seed(bytes)
            reading()
            runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
            ran()

            assertEquals(log().toString(), hold, ReadAlong.hold(app, members(book)))
            assertTrue(log().toString(), log().none { "trying again later" in it })
        }
        assertEquals(0, steps.get())
    }

    @Test
    fun `Stop read-along and Change PDF take back the sheet's line about the PDF`() {
        val (book, pdf, _) = seed(locked())
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        silent()
        reading()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        ran()
        assertNotNull(ReadAlong.hold(app, members(book)))

        runBlocking { ReadAlong.pair(app, book.hex, members(book), null, 0) }
        assertNull(ReadAlong.hold(app, members(book)))

        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        ran()
        assertNotNull(ReadAlong.hold(app, members(book)))
        val other = File(app.cacheDir, "Mango Grove.pdf").apply { writeBytes(pdf()) }
        val mango = checkNotNull(runBlocking { ShelfGraph.openPdf(app, Uri.fromFile(other)) })
        // Before the new pairing's run makes its job.
        runBlocking { ReadAlong.pair(app, book.hex, members(book), mango, 0) }
        assertNull(ReadAlong.hold(app, members(book)))
    }

    @Test
    fun `a PDF with no text layer for its audio is refused before read-along's process is bound, and remembered`() {
        val (book, pdf, _) = seed(pdf(words.take(10)))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val reads = reading()
        val steps = silent()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }

        assertTrue("the run did not end; log ${log()}", shadowOf(started()).isStoppedBySelf)
        assertEquals(0, steps.get())
        val hash = ShelfGraph.shelf.value!!.textHashes.single { it.partKey == pdfKey(pdf) }.hash
        assertEquals(true to hash, ReadAlong.readJob(app, book.hex)?.let { it.ended to it.textHash })
        assertTrue(log().toString(), log().last().endsWith("read-along: no text layer"))
        val read = reads.get()
        ReadAlong.start(app, book, 0)
        assertTrue(shadowOf(started()).isStoppedBySelf)
        assertEquals(read to 0, reads.get() to steps.get())
    }

    @Test
    fun `make writes nothing over the book's job before the text is read, so a read stopped midway leaves it as it was`() {
        val (book, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val older = job(book, files, "h0", pdf).copy(starts = mapOf(0 to 0), cursors = mapOf(0 to JobCursor(15_000, 40)))
        ReadAlong.writeJob(app, older)
        silent()
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val never = Messenger(Handler(Looper.getMainLooper()) { message -> if (message.what == ReadingService.READ) reads.incrementAndGet(); true })
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(Intent(app, ReadingService::class.java), ComponentName(app, ReadingService::class.java), never.binder)
        val making = CoroutineScope(Dispatchers.Default).async { ReadAlong.make(app, book, 0) }
        val until = System.currentTimeMillis() + 20_000
        while (reads.get() == 0 && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        making.cancel()

        assertEquals(1, reads.get())
        assertEquals(older, ReadAlong.readJob(app, book.hex))
    }

    @Test
    fun `Stop and Change PDF stop the charging windows`() {
        val (book, pdf, _) = seed()
        val other = checkNotNull(runBlocking { ShelfGraph.openPdf(app, Uri.fromFile(File(app.cacheDir, "Other.pdf").apply { writeBytes(pdf(words.take(50))) })) })
        fun windows(): WorkInfo.State = WorkManager.getInstance(app).getWorkInfosForUniqueWork(ReadAlong.WINDOWS).get().single().state
        fun schedule() = WorkManager.getInstance(app).enqueueUniquePeriodicWork(ReadAlong.WINDOWS, androidx.work.ExistingPeriodicWorkPolicy.REPLACE, androidx.work.PeriodicWorkRequestBuilder<ReadAlongWorker>(1, java.util.concurrent.TimeUnit.HOURS).build()).result.get()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        schedule()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), null, 0) }
        assertEquals(WorkInfo.State.CANCELLED, windows())
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        schedule()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), other, 0) }
        assertEquals(WorkInfo.State.CANCELLED, windows())
    }

    @Test
    fun `a second start while the run goes joins it`() {
        val (book, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.writeJob(app, job(book, files, "h1", pdf))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val intent = Intent(app, ReadAlongRun::class.java).putExtra("book", book.hex).putExtra("playing", 0)
        val run = Robolectric.buildService(ReadAlongRun::class.java, intent).create().startCommand(0, 1)
        try {
            val until = System.currentTimeMillis() + 20_000
            while (steps.get() == 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            run.startCommand(0, 2)
            repeat(100) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertEquals(1, steps.get())
            assertFalse(shadowOf(run.get()).isStoppedBySelf)
        } finally {
            run.destroy()
            ended()
        }
    }

    @Test
    fun `a book played after the user run's loop ended gets a loop of its own, and the run stops for its latest start only`() {
        seed()
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", ShelfId.random(SecureRandom()).hex).putExtra("playing", 0)).create().startCommand(0, 1)
        try {
            val until = System.currentTimeMillis() + 20_000
            while (shadowOf(run.get()).stopSelfId != 1 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals(1, shadowOf(run.get()).stopSelfId)
            run.get().onStartCommand(Intent(app, ReadAlongRun::class.java).putExtra("book", ShelfId.random(SecureRandom()).hex).putExtra("playing", 0), 0, 2)
            while (shadowOf(run.get()).stopSelfId != 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertEquals(2, shadowOf(run.get()).stopSelfId)
            assertEquals(log().toString(), 2, log().count { it.endsWith("read-along: the book is not paired") })
        } finally {
            run.destroy()
            ended()
        }
    }

    @Test
    fun `a book played twice while it waits behind the user run is served from its latest part`() {
        val (a, pdf, filesA) = seed()
        val (b, _, filesB) = seed()
        listOf(a, b).forEach { runBlocking { ReadAlong.pair(app, it.hex, members(it), pdf, 0) } }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.writeJob(app, job(a, filesA, "h1", pdf))
        ReadAlong.writeJob(app, job(b, filesB, "h1", pdf))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", a.hex).putExtra("playing", 0)).create().startCommand(0, 1)
        try {
            val until = System.currentTimeMillis() + 20_000
            while (steps.get() == 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            run.get().onStartCommand(Intent(app, ReadAlongRun::class.java).putExtra("book", b.hex).putExtra("playing", 0), 0, 2)
            run.get().onStartCommand(Intent(app, ReadAlongRun::class.java).putExtra("book", b.hex).putExtra("playing", 1), 0, 3)
            shadowOf(app).boundServiceConnections.filterIsInstance<ReadAlongPort>().forEach { it.onServiceDisconnected(ComponentName(app, ReadAlongService::class.java)) }
            while (steps.get() < 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertEquals(log().toString(), 1, ReadAlong.readJob(app, b.hex)?.playing)
        } finally {
            run.destroy()
            ended()
        }
    }

    @Test
    fun `the book being served, played again from another part, is served again from it`() {
        val (a, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, a.hex, members(a), pdf, 0) }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.writeJob(app, job(a, files, "h1", pdf))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", a.hex).putExtra("playing", 0)).create().startCommand(0, 1)
        try {
            val until = System.currentTimeMillis() + 20_000
            while (steps.get() == 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            run.get().onStartCommand(Intent(app, ReadAlongRun::class.java).putExtra("book", a.hex).putExtra("playing", 1), 0, 2)
            shadowOf(app).boundServiceConnections.filterIsInstance<ReadAlongPort>().forEach { it.onServiceDisconnected(ComponentName(app, ReadAlongService::class.java)) }
            while (steps.get() < 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertEquals(log().toString(), 1, ReadAlong.readJob(app, a.hex)?.playing)
        } finally {
            run.destroy()
            ended()
        }
    }

    @Test
    fun `a start of a removed book takes no CPU and ends the service for it`() {
        val (book, _, _) = seed()
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(members(book), true, clock) } })
        ShadowPowerManager.clearWakeLocks()
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", book.hex).putExtra("playing", 0)).create().startCommand(0, 1)
        try {
            assertNull(ShadowPowerManager.getLatestWakeLock())
            assertEquals(1, shadowOf(run.get()).stopSelfId)
        } finally {
            run.destroy()
            ended()
        }
    }

    @Test
    fun `a run cut short takes out only its own plays, never those a new run queued meanwhile, nor one it replayed`() {
        val (a, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, a.hex, members(a), pdf, 0) }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.writeJob(app, job(a, files, "h1", pdf))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val first = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", a.hex).putExtra("playing", 0)).create().startCommand(0, 1)
        val second = Robolectric.buildService(ReadAlongRun::class.java).create()
        try {
            val until = System.currentTimeMillis() + 20_000
            while (steps.get() == 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            // A book the first service queued behind its run, played again from the same part on the new service.
            val replayed = Intent(app, ReadAlongRun::class.java).putExtra("book", ShelfId.random(SecureRandom()).hex).putExtra("playing", 0)
            first.get().onStartCommand(replayed, 0, 2)
            // The system ends the first service while its run is out; its run's end comes after the new service's plays.
            first.get().onDestroy()
            second.get().onStartCommand(replayed, 0, 1)
            repeat(2) { second.get().onStartCommand(Intent(app, ReadAlongRun::class.java).putExtra("book", ShelfId.random(SecureRandom()).hex).putExtra("playing", 0), 0, it + 2) }
            while (shadowOf(second.get()).stopSelfId != 3 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertEquals(log().toString(), 3, log().count { it.endsWith("read-along: the book is not paired") })
        } finally {
            second.destroy()
            ended()
        }
    }

    @Test
    fun `a run's end leaves the AI night told to yield when a newer run goes`() {
        val (a, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, a.hex, members(a), pdf, 0) }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.writeJob(app, job(a, files, "h1", pdf))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", a.hex).putExtra("playing", 0)).create().startCommand(0, 1)
        val newer = Any()
        try {
            val until = System.currentTimeMillis() + 20_000
            while (steps.get() == 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            // A newer run's loop goes; this run then ends on its own (its read-along process dies, no book of its own is left).
            synchronized(ReadAlong.gate) { ReadAlong.userRun = newer }
            shadowOf(app).boundServiceConnections.filterIsInstance<ReadAlongPort>().forEach { it.onServiceDisconnected(ComponentName(app, ReadAlongService::class.java)) }
            while (!shadowOf(run.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertTrue(shadowOf(run.get()).isStoppedBySelf)
            assertTrue(ReadAlong.wantsModels.value)
            assertSame(newer, ReadAlong.userRun)
        } finally {
            synchronized(ReadAlong.gate) { ReadAlong.userRun = null }
            ReadAlong.wantsModels.value = false
            run.destroy()
            ended()
        }
    }

    @Test
    fun `a start of a removed book while a run goes keeps the run's progress up, never Getting ready over it`() {
        val (a, pdf, files) = seed()
        val (removed, _, _) = seed()
        runBlocking { ReadAlong.pair(app, a.hex, members(a), pdf, 0) }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(members(removed), true, clock) } })
        ReadAlong.writeJob(app, job(a, files, "h1", pdf))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", a.hex).putExtra("playing", 0)).create().startCommand(0, 1)
        val manager = app.getSystemService(NotificationManager::class.java)
        try {
            val until = System.currentTimeMillis() + 20_000
            while (steps.get() == 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            // The run's progress, as its decoded windows post it.
            manager.notify(ReadAlong.NOTIFICATION_ID, ReadAlong.notification(app, 1L to 2L))
            run.get().onStartCommand(Intent(app, ReadAlongRun::class.java).putExtra("book", removed.hex).putExtra("playing", 0), 0, 2)

            assertEquals(
                app.getString(R.string.read_along_notification_timing),
                shadowOf(manager).getNotification(ReadAlong.NOTIFICATION_ID)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            )
        } finally {
            run.destroy()
            ended()
        }
    }

    @Test
    fun `a book waiting behind the user run and removed when Remove's toast ends is never run, and none of its files come back`() {
        val (a, pdf, filesA) = seed()
        val (b, _, filesB) = seed()
        listOf(a, b).forEach { runBlocking { ReadAlong.pair(app, it.hex, members(it), pdf, 0) } }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.writeJob(app, job(a, filesA, "h1", pdf))
        ReadAlong.save(app, job(b, filesB, "h1", pdf), mapOf(0 to BookTiming.WordTime(1, 2)))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", a.hex).putExtra("playing", 0)).create().startCommand(0, 1)
        try {
            val until = System.currentTimeMillis() + 20_000
            while (steps.get() == 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            run.get().onStartCommand(Intent(app, ReadAlongRun::class.java).putExtra("book", b.hex).putExtra("playing", 0), 0, 2)
            assertTrue(runBlocking { ShelfGraph.change(app) { shelf, clock -> shelf.removal(members(b), true, clock) } })
            runBlocking { ReadAlong.forget(app, members(b)) }
            assertEquals(listOf(a), synchronized(ReadAlong.gate) { ReadAlong.asked.map { it.first } })
            shadowOf(app).boundServiceConnections.filterIsInstance<ReadAlongPort>().forEach { it.onServiceDisconnected(ComponentName(app, ReadAlongService::class.java)) }
            while (!shadowOf(run.get()).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertTrue(shadowOf(run.get()).isStoppedBySelf)
            assertTrue(log().toString(), log().last().contains("run ended, stopped"))
            assertNull(ReadAlong.readJob(app, b.hex))
            assertEquals(emptyMap<Int, BookTiming.WordTime>(), ReadAlong.times(app, b.hex, "h1"))
            assertFalse(ReadAlong.greedyFile(app, b.hex).exists())
        } finally {
            run.destroy()
            ended()
        }
    }

    @Test
    fun `Stop on another book leaves this book's user run going`() {
        val (book, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.writeJob(app, job(book, files, "h1", pdf))
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val steps = silent()
        val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", book.hex).putExtra("playing", 0)).create().startCommand(0, 1)
        try {
            val until = System.currentTimeMillis() + 20_000
            while (steps.get() == 0 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            while (shadowOf(app).nextStoppedService != null) Unit
            runBlocking { ReadAlong.pair(app, "other", listOf(pdf), null, 0) }
            repeat(100) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }

            assertNull(shadowOf(app).nextStoppedService)
            assertFalse(shadowOf(run.get()).isStoppedBySelf)
            assertEquals(1, steps.get())
        } finally {
            run.destroy()
            ended()
        }
    }

    @Test
    fun `the user run takes the CPU at each step handed and lets go of it at each of its six ends, stopping itself, never crashing`() {
        val (book, pdf, files) = seed()
        runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
        assertTrue(runBlocking { ShelfGraph.change(app) { shelf, _ -> shelf.copy(textHashes = shelf.textHashes + TextHash(pdfKey(pdf), PdfText.LAYER, "h1", 100)) } })
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        val times = File(app.filesDir, "readalong/times")
        var crashed: Throwable? = null
        fun idle(ms: Long = 20_000, done: () -> Boolean) {
            val until = System.currentTimeMillis() + ms
            while (!done() && System.currentTimeMillis() < until) {
                // A failure that escapes the run would crash the app's main thread here; the looper's clock goes with the test's.
                try {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
                } catch (e: Throwable) {
                    crashed = crashed ?: e
                }
                Thread.sleep(5)
            }
        }
        try {
            for (exit in listOf("quota", "silence", "death", "time limit", "error", "destroyed")) {
                ReadAlong.writeJob(app, job(book, files, "h1", pdf).copy(starts = mapOf(0 to 0, 1 to SPLIT)))
                // The times can not be written: a full disk's IOException.
                if (exit == "error") times.apply { deleteRecursively(); writeText("not a folder") }
                val steps = AtomicInteger()
                val service = Messenger(Handler(Looper.getMainLooper()) { message ->
                    if (message.what == ReadAlongService.STEP) {
                        steps.incrementAndGet()
                        val reply = when (exit) {
                            "quota" -> Message.obtain(null, ReadAlongService.DONE, ReadAlongSteps.USER_QUOTA, 0)
                            "error" -> Message.obtain(null, ReadAlongService.SLICE, 500, 2).apply { data = Bundle().apply { putIntArray(ReadAlongService.TIMES, intArrayOf(0, 10, 20, 1, 30, 40)) } }
                            else -> null
                        }
                        reply?.let { message.replyTo.send(it.apply { data = (data ?: Bundle()).apply { putInt(ReadAlongService.RUN, message.arg1) } }) }
                    }
                    true
                })
                shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(Intent(app, ReadAlongService::class.java), ComponentName(app, ReadAlongService::class.java), service.binder)
                ShadowPowerManager.clearWakeLocks()
                val run = Robolectric.buildService(ReadAlongRun::class.java, Intent(app, ReadAlongRun::class.java).putExtra("book", book.hex).putExtra("playing", 0)).create().startCommand(0, 1)
                val lock = ShadowPowerManager.getLatestWakeLock()
                try {
                    idle { steps.get() > 0 }
                    when (exit) {
                        "death" -> shadowOf(app).boundServiceConnections.filterIsInstance<ReadAlongPort>().forEach { it.onServiceDisconnected(ComponentName(app, ReadAlongService::class.java)) }
                        "silence" -> shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ReadAlong.SILENT_MS))
                        "time limit" -> run.get().onTimeout(1, 0)
                        "destroyed" -> run.destroy()
                    }
                    // A destroyed service's run ends after it, on the main thread: its end lets go of nothing twice, and stops.
                    idle { shadowOf(run.get()).isStoppedBySelf && !lock.isHeld }

                    assertTrue(exit, shadowOf(run.get()).isStoppedBySelf)
                    assertFalse(exit, lock.isHeld)
                    assertEquals(exit, 1 + steps.get(), shadowOf(lock).timesHeld)
                    assertNull(exit, crashed)
                    if (exit == "error") assertTrue(log().toString(), log().last().endsWith("read-along: the run failed (FileNotFoundException)"))
                } finally {
                    if (exit != "destroyed") run.destroy()
                    ended()
                    times.takeIf { it.isFile }?.delete()
                }
            }
        } finally {
            times.takeIf { it.isFile }?.delete()
        }
    }

    private companion object {
        const val WORDS = 360
        const val SPLIT = 180
        const val LEAD = 50
        const val LINES_PER_PAGE = 40
        const val SCALE = 10_000.0
        const val FIRST_LETTER = 5
        const val LETTERS = "ETAONIHSRDLUMWCFGYPBVK'XJQZ"
        const val TIMEOUT_MS = 120_000L
        const val SCAN = "0b01"
        const val LEFT = "0b02"
        val SURE = ln(0.97)
        val UNSURE = ln(0.03 / (Ctc.CLASSES - 1))
    }
}

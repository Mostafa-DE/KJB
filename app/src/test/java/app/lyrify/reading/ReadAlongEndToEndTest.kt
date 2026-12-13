package app.lyrify.reading

import android.app.Application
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
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.lyrify.ai.BookTiming
import app.lyrify.ai.Ctc
import app.lyrify.ai.Emissions
import app.lyrify.ai.MixSource
import app.lyrify.ai.Rates
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.security.SecureRandom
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
 * start joins the run going, and the run goes to the foreground first and lets go of the CPU at its end (R10).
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

    /** `:reading` as Binder gives it: its own copy of the PDF's descriptor, since in one process the client's close would close it; it counts the reads. */
    private fun reading(): java.util.concurrent.atomic.AtomicInteger {
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val reading = Messenger(Robolectric.buildService(ReadingService::class.java).create().get().onBind(Intent()))
        val copying = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == ReadingService.READ) reads.incrementAndGet()
            reading.send(
                Message.obtain(message).apply {
                    if (what == ReadingService.READ) data = Bundle(data).apply { putParcelable(ReadingService.FD, ParcelFileDescriptor.open(File(app.cacheDir, "Salt Lattice.pdf"), ParcelFileDescriptor.MODE_READ_ONLY)) }
                },
            )
            true
        })
        shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(Intent(app, ReadingService::class.java), ComponentName(app, ReadingService::class.java), copying.binder)
        return reads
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
        val reads = reading()

        try {
            runBlocking { ReadAlong.pair(app, book.hex, members(book), pdf, 0) }
            val started = checkNotNull(shadowOf(app).nextStartedService) { "no run started; log: ${log()}" }
            ShadowPowerManager.clearWakeLocks()
            val run = Robolectric.buildService(ReadAlongRun::class.java, started).create().startCommand(0, 1).get()
            // In the foreground before the text is read or a step handed.
            assertNotNull(shadowOf(run).lastForegroundNotification)
            assertEquals(0, reads.get())
            val lock = ShadowPowerManager.getLatestWakeLock()
            val until = System.currentTimeMillis() + TIMEOUT_MS
            while (!shadowOf(run).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertTrue("the run did not end; step ${ReadAlong.readJob(app, book.hex)?.step}, text ${File(app.filesDir, "shelf/text").list()?.toList()}; log: ${log()}", shadowOf(run).isStoppedBySelf)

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
        ReadAlong.replace(ReadAlong.greedyFile(app), "WREN")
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
            going.await()
            ReadAlong.pair(app, book.hex, members(book), null, 0)
        }

        assertNull(ReadAlong.readJob(app, book.hex))
        assertEquals(emptyMap<Int, BookTiming.WordTime>(), ReadAlong.times(app, book.hex, "h1"))
        assertFalse(ReadAlong.greedyFile(app).exists())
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
        val SURE = ln(0.97)
        val UNSURE = ln(0.03 / (Ctc.CLASSES - 1))
    }
}

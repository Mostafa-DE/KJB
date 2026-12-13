package app.lyrify.reading

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.lyrify.ai.Ctc
import app.lyrify.ai.Emissions
import app.lyrify.ai.MixSource
import app.lyrify.ai.Rates
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.min
import kotlin.random.Random

/**
 * Read-along end to end (council r1's gate): a PDF paired on an audiobook's sheet starts the user run, which reads the
 * PDF through the real reader service, makes the job, and steps it through the real `:readalong` service over STEP and
 * SLICE until the book is timed; the times then read back under the text hash the shelf holds for the PDF. Only the
 * model and the audio are fakes: each part's audio carries its part and time, and the model spells the book's words at
 * the frames they are spoken.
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

    /** The words in lines of ten, a sentence each, on as many pages as they fill. */
    private fun pdf(): ByteArray {
        PDFBoxResourceLoader.init(app)
        val out = java.io.ByteArrayOutputStream()
        PDDocument().use { document ->
            words.chunked(10).chunked(LINES_PER_PAGE).forEach { lines ->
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

    @Test
    fun `a PDF paired on the sheet is read, stepped through the read-along process and timed, and the reader finds the times by its text hash`() {
        ShelfGraph.start(app)
        val pdfFile = File(app.cacheDir, "Salt Lattice.pdf").apply { writeBytes(pdf()) }
        val pdf = checkNotNull(runBlocking { ShelfGraph.openPdf(app, Uri.fromFile(pdfFile)) })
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
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_BATTERY_LOW, false))
        ReadAlongService.model = { ::spell to AutoCloseable {} }
        ReadAlongService.audio = { path -> Ramp(files.indexOfFirst { it.path == path }, lengthsMs[files.indexOfFirst { it.path == path }] * Rates.MIX / 1_000) }
        val service = Robolectric.buildService(ReadAlongService::class.java).create().get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, ReadAlongService::class.java), service.onBind(Intent()))
        val reading = Robolectric.buildService(ReadingService::class.java).create().get()
        shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, ReadingService::class.java), reading.onBind(Intent()))

        try {
            runBlocking { ReadAlong.pair(app, book.hex, ShelfGraph.shelf.value!!.identity().groupOf(book).toList(), pdf, 0) }
            val started = checkNotNull(shadowOf(app).nextStartedService) { "no run started; log: ${log()}" }
            val run = Robolectric.buildService(ReadAlongRun::class.java, started).create().startCommand(0, 1).get()
            val until = System.currentTimeMillis() + TIMEOUT_MS
            while (!shadowOf(run).isStoppedBySelf && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertTrue("the run did not end; log: ${log()}", shadowOf(run).isStoppedBySelf)

            val shelf = ShelfGraph.shelf.value!!
            val pdfKey = shelf.parts.values.first { it.recordId in shelf.identity().groupOf(pdf) }.key
            val hash = shelf.textHashes.firstOrNull { it.partKey == pdfKey && it.layer == PdfText.LAYER }
            assertNotNull("no text hash for the PDF on the shelf; log: ${log()}", hash)
            val times = ReadAlong.times(app, book.hex, hash!!.hash)
            assertEquals("log: ${log()}", words.indices.toSet(), times.keys)
            words.indices.forEach { i -> assertTrue("word $i at ${times.getValue(i).start}, said at ${starts[i]}", abs(times.getValue(i).start - starts[i]) <= 2) }
        } finally {
            service.onUnbind(Intent())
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

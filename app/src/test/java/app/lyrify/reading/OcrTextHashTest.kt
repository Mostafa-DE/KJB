package app.lyrify.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * 3.2's text hash of a PDF, from `:reading`'s DONE: Wren's scan (kinds.pdf) and Auk's re-save of it get one hash once
 * OCR has read every page, and none before; the hash covers KJB's own reading only, never Rotate page or the source
 * override; and none comes while a page is unread or waits, or while two OCR layers read the book. The OCR nets replay
 * ocr.py's recorded page (ar2col-r0) for every page they read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OcrTextHashTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val models = File(context.filesDir, "shelf/ocr-models")

    @Test
    fun `a re-saved scan attaches to its scan after OCR has read every page, and not before`() {
        val scan = checkNotNull(javaClass.getResource("/reading/kinds.pdf")).readBytes()
        PDFBoxResourceLoader.init(context)
        val resaved = ByteArrayOutputStream().also { bytes -> PDDocument.load(scan).use { it.save(bytes) } }.toByteArray()
        assertNotEquals(sha(scan), sha(resaved))
        val books = listOf(scan, resaved).mapIndexed { i, bytes -> sha(bytes) to ShelfId("b${i + 1}".repeat(16)) }
        fun hashes(withModels: Boolean) = books.mapIndexedNotNull { i, (key, _) ->
            val done = readPdf("kinds-$i", File(context.filesDir, "shelf/text/2b0$i-$withModels.json.gz"), 0, service = service(), bytes = listOf(scan, resaved)[i], models = models.takeIf { withModels }).first { it.what == ReadingService.DONE || it.what == ReadingService.FAILED }
            assertEquals(ReadingService.DONE, done.what)
            done.data.getString(ReadingService.HASH)?.let { TextHash(key, done.data.getString(ReadingService.LAYER)!!, it, done.data.getLong(ReadingService.LETTERS)) }
        }
        val shelf = Shelf(
            records = books.associate { (_, id) -> id to ShelfRecord(id, JsonObject(mapOf("kind" to JsonPrimitive("PDF"))), emptyMap()) },
            parts = books.associate { (key, id) -> (id to key) to RecordPart(id, key, JsonObject(mapOf("index" to JsonPrimitive(0), "pages" to JsonPrimitive(3), "length" to JsonPrimitive(3))), emptyMap()) },
        )
        val clock = ShelfClock(ShelfId("a1".repeat(16)), 1_800_000_000_000L, { 1_800_000_000_000L })
        val first = books.first().second

        val before = hashes(withModels = false)
        assertEquals(emptyList<TextHash>(), before)
        assertEquals(listOf(first), shelf.autoWritten(emptySet(), clock).identity().groupOf(first))

        val after = hashes(withModels = true)
        assertEquals(2, after.size)
        assertEquals(Ocr.LAYER, after[0].layer)
        assertEquals(after[0].layer to after[0].hash, after[1].layer to after[1].hash)
        assertTrue("${after[0].letters} letters", after[0].letters >= 1_000)
        assertEquals(books.map { it.second }, shelf.copy(textHashes = after.toSet()).autoWritten(emptySet(), clock).identity().groupOf(first))
    }

    @Test
    fun `the hash ignores Rotate page and the source override`() {
        fun read(out: String, turns: Map<Int, Int> = emptyMap(), override: PdfText.Override = PdfText.Override.NONE) =
            readPdf("kinds", File(context.filesDir, "shelf/text/$out.json.gz"), 0, service = service(blank = true), models = models, turns = turns, override = override)
        val own = read("2c01").first { it.what == ReadingService.DONE }
        val turned = read("2c02", turns = mapOf(1 to 1))
        assertNotNull(own.data.getString(ReadingService.HASH))
        assertEquals(own.data.getString(ReadingService.HASH), turned.first { it.what == ReadingService.DONE }.data.getString(ReadingService.HASH))
        // The turned page is sent turned, and the text kept (and hashed) is KJB's own reading of it.
        assertEquals(90, Json.decodeFromString(PageText.serializer(), checkNotNull(turned.first { it.what == ReadingService.PAGE && it.arg1 == 1 }.text)).rotation)
        assertEquals(0, ReadingService.cached(File(context.filesDir, "shelf/text/2c02.json.gz")).single { it.page == 1 }.rotation)
        for ((out, override) in listOf("2c03" to PdfText.Override.SCANS, "2c04" to PdfText.Override.FILE)) {
            assertEquals(ReadingService.DONE to null, read(out, override = override).first { it.what == ReadingService.DONE || it.what == ReadingService.FAILED }.let { it.what to it.data.getString(ReadingService.HASH) })
        }
    }

    @Test
    fun `no hash while a page is unread, or an OCR page waits for the models`() {
        val text = PageText(0, 600f, 800f, 0, PageSource.TEXT, PdfText.LAYER, lines = listOf(TextLine(TextDir.LTR, TextBox(0f, 0f, 1f, 1f), listOf(Word("Kit", TextBox(0f, 0f, 1f, 1f), 0)))))
        val waiting = PageText(1, 600f, 800f, 0, PageSource.OCR, PdfText.LAYER, lines = emptyList())
        assertNull(ReadingService.textHashWithOcr(mapOf(0 to text), 2))
        assertNull(ReadingService.textHashWithOcr(mapOf(0 to text, 1 to waiting), 2))
        val read = ReadingService.textHashWithOcr(mapOf(0 to text, 1 to waiting.copy(layer = Ocr.LAYER)), 2)
        assertEquals(Ocr.LAYER to 3L, read?.let { it.first to it.third })
        assertEquals(PdfText.LAYER, ReadingService.textHashWithOcr(mapOf(0 to text), 1)?.first)
        // A page another OCR layer read counts as read, and names the hash; two layers in one book give none.
        val older = waiting.copy(layer = "ocr:pp4:pdfbox-2.0.27.0:r1:f1")
        assertEquals(older.layer, ReadingService.textHashWithOcr(mapOf(0 to text, 1 to older), 2)?.first)
        assertEquals(older.layer, ReadingService.textHashWithOcr(mapOf(0 to older, 1 to older.copy(page = 1)), 2)?.first)
        assertNull(ReadingService.textHashWithOcr(mapOf(0 to older.copy(page = 0), 1 to waiting.copy(layer = Ocr.LAYER)), 2))
        // The text's own hash: the folded words of every page in order, joined by spaces.
        assertEquals(sha(foldText("Kit").text.encodeToByteArray()).substringAfter(':'), ReadingService.textHashWithOcr(mapOf(0 to text), 1)?.second)
        // Read-along's hash keeps the text layer alone: none for a book with an OCR page, the same where none is OCR's.
        assertNull(ReadingService.textHash(mapOf(0 to text, 1 to waiting.copy(layer = Ocr.LAYER)), 2))
        assertEquals(ReadingService.textHashWithOcr(mapOf(0 to text), 1), ReadingService.textHash(mapOf(0 to text), 1))
    }

    private fun service(blank: Boolean = false): ReadingService = Robolectric.buildService(ReadingService::class.java).create().get().apply {
        val page = Replay("ar2col-r0")
        nets = {
            if (blank) {
                object : Ocr.Nets {
                    override val chars = page.chars

                    override fun detect(x: FloatArray, height: Int, width: Int) = FloatArray(height * width)

                    override fun recognize(which: Int, x: FloatArray, width: Int) = IntArray(width / 8) to FloatArray(width / 8)
                }
            } else {
                // ocr.py's recorded page, once for each page drawn.
                object : Ocr.Nets {
                    var replay = Replay(page.name)
                    override val chars = page.chars

                    override fun detect(x: FloatArray, height: Int, width: Int): FloatArray {
                        if (replay.done) replay = Replay(page.name)
                        return replay.detect(x, height, width)
                    }

                    override fun recognize(which: Int, x: FloatArray, width: Int) = replay.recognize(which, x, width)
                }
            }
        }
        images = {
            object : ReadingService.PageImages {
                override fun page(index: Int): Ocr.Rgb = page.image

                override fun close() = Unit
            }
        }
    }

    private fun sha(bytes: ByteArray) = "sha256:" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

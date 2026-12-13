package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Design F's one copy per book: an OCR page waits only while it is stored under the text layer and the current models
 * are ready, never because another OCR layer read it; a turned page is read again where turns are taken.
 */
class WaitingTest {
    private val ocr = PageText(1, 600f, 800f, 0, PageSource.OCR, PdfText.LAYER, lines = emptyList())

    @Test
    fun `an OCR page waits under the text layer and only while the models are ready`() {
        assertTrue(Ocr.waits(ocr, models = true))
        assertFalse(Ocr.waits(ocr, models = false))
        assertFalse(Ocr.waits(ocr.copy(source = PageSource.SCAN_LAYER), models = true))
        assertFalse(Ocr.waits(ocr.copy(source = PageSource.TEXT), models = true))
    }

    @Test
    fun `a page read by any OCR layer does not wait, unless it is turned`() {
        for (layer in listOf(Ocr.LAYER, "ocr:pp4:pdfbox-2.0.27.0:r1:f1", "ocr:pp5+nq-00000000-00000000:pdfbox-2.0.27.0:r2:f1")) {
            assertFalse(layer, Ocr.waits(ocr.copy(layer = layer), models = true))
            assertTrue(layer, Ocr.waits(ocr.copy(layer = layer), models = true, turned = true))
            assertFalse(layer, Ocr.waits(ocr.copy(layer = layer), models = false, turned = true))
        }
    }

    @Test
    fun `the four sites, the start rule and the hash ask the one function, and none compares a page's layer with PP's`() {
        val sources = listOf("src/main/java/app/lyrify/reading/ReadingService.kt", "src/main/java/app/lyrify/ui/ReaderScreen.kt").associateWith { File(it).readText() }
        assertEquals(emptyMap<String, Int>(), sources.mapValues { (_, text) -> Regex("""layer [!=]= Ocr\.LAYER""").findAll(text).count() }.filterValues { it > 0 })
        assertEquals(listOf(5, 1), sources.values.map { text -> Regex("""Ocr\.waits\(""").findAll(text).count() })
        // The two sites that take turns pass them, however the call is spaced or wrapped.
        assertEquals(listOf(true, true), listOf("""Ocr\.waits\(\s*page\s*,\s*ocr\s*!=\s*null\s*,\s*index\s+in\s+turns\s*\)""", """Ocr\.waits\(\s*it\s*,\s*models\s*!=\s*null\s*,\s*it\.page\s+in\s+turns\s*\)""").zip(sources.values) { call, text -> Regex(call).containsMatchIn(text) })
    }
}

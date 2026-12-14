package app.lyrify.reading

import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.PDPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 5.3's page source: kinds.pdf (reportlab, the lane's own) holds a scan with an invisible layer under a whole-page
 * image, a picture page with a caption, and a text page with a small picture; garbled.pdf maps its letters to private
 * use through its ToUnicode map, unmapped.pdf has no Unicode for its letters (U+FFFD), nospace.pdf none for its
 * spaces, cid-space.pdf none for the blank space glyph of its composite font, cjk-partial.pdf maps one letter of a
 * predefined CMap's font; spaceline.pdf has a row of space glyphs above its words; broken.pdf has a font that cannot load on its second page and a JPEG 2000 image on its third; forms.pdf is
 * a scan whose layer is in presentation forms, outlined.pdf a page of filled paths with no glyphs, spacescan.pdf a scan
 * whose invisible layer is only spaces. Then the book page's
 * override, the layer check (the lead's rulings on P3-3 and P3-4), and r295 2d's locks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageSourceTest {
    @Before
    fun init() = PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())

    @Test
    fun `a scan with a layer, a picture page, a text page and a garbled page`() {
        load("kinds").use { kinds ->
            val scan = PdfText.read(kinds, 0, { true })
            assertEquals(PageSource.SCAN_LAYER, scan.source)
            assertTrue(scan.lines.isNotEmpty())
            assertTrue(PdfText.scanText(kinds, 0).orEmpty().contains("ك"))
            val picture = PdfText.read(kinds, 1, { true })
            assertEquals(PageSource.OCR to emptyList<TextLine>(), picture.source to picture.lines)
            assertEquals(null, PdfText.scanText(kinds, 1))
            val text = PdfText.read(kinds, 2, { true })
            assertEquals(PageSource.TEXT, text.source)
            assertTrue(text.lines.size >= 5)
        }
        for (name in listOf("garbled", "unmapped")) {
            val page = load(name).use { PdfText.read(it, 0, { true }) }
            assertEquals(name, PageSource.OCR to emptyList<TextLine>(), page.source to page.lines)
        }
    }

    @Test
    fun `a space the ToUnicode map leaves out is still a space`() {
        val page = load("nospace").use { PdfText.read(it, 0, { true }) }
        assertEquals(PageSource.TEXT to List(3) { "KIT READ THE PAGE".split(' ') }, page.source to page.lines.map { line -> line.words.map { it.text } })
    }

    @Test
    fun `a composite font's blank glyph the ToUnicode map leaves out is a space`() {
        val page = load("cid-space").use { PdfText.read(it, 0, { true }) }
        assertEquals(PageSource.TEXT to List(3) { "KIT READ THE PAGE".split(' ') }, page.source to page.lines.map { line -> line.words.map { it.text } })
    }

    @Test
    fun `letters a predefined CMap reads keep their text when the ToUnicode map leaves them out`() {
        val page = load("cjk-partial").use { PdfText.read(it, 0, { true }) }
        assertEquals(PageSource.TEXT to listOf(listOf("あいうえお")), page.source to page.lines.map { line -> line.words.map { it.text } })
    }

    @Test
    fun `a row of only spaces is no line, and the words under it keep their page`() {
        val page = load("spaceline").use { PdfText.read(it, 0, { true }) }
        assertEquals(PageSource.TEXT to listOf("KIT READ THE PAGE".split(' ')), page.source to page.lines.map { line -> line.words.map { it.text } })
        assertEquals(595f to 842f, page.width to page.height)
    }

    @Test
    fun `a scan whose layer is written in presentation forms passes the layer check`() {
        val page = load("forms").use { forms -> PdfText.read(forms, 0, { PdfText.layerOk(listOfNotNull(PdfText.scanText(forms, 0))) }) }
        assertEquals(PageSource.SCAN_LAYER, page.source)
    }

    @Test
    fun `a page of outlined text, paths and no glyphs, is a picture page for OCR`() {
        val page = load("outlined").use { PdfText.read(it, 0, { true }) }
        assertEquals(PageSource.OCR to emptyList<TextLine>(), page.source to page.lines)
    }

    @Test
    fun `a page with a JPEG 2000 image is read without decoding it`() {
        val page = load("broken").use { PdfText.read(it, 2, { true }) }
        assertEquals(PageSource.TEXT to listOf("Kit read the last page.".split(' ')), page.source to page.lines.map { line -> line.words.map { it.text } })
    }

    @Test
    fun `a scan's layer is used only when the layer check passes, and the book page's override wins`() {
        load("kinds").use { kinds ->
            assertEquals(PageSource.OCR, PdfText.read(kinds, 0, { false }).source)
            assertEquals(PageSource.OCR, PdfText.read(kinds, 0, { true }, PdfText.Override.SCANS).source)
            assertEquals(PageSource.SCAN_LAYER, PdfText.read(kinds, 0, { false }, PdfText.Override.FILE).source)
            assertEquals(PageSource.TEXT, PdfText.read(kinds, 2, { false }, PdfText.Override.SCANS).source)
        }
        var asked = 0
        load("ar-amiri").use { PdfText.read(it, 0, { asked++; true }) }
        assertEquals(0, asked)
    }

    @Test
    fun `the layer check fails on private use, while a script under a fifth of the letters and folded presentation forms pass`() {
        val arabic = "كان الصباح هادئا في المدينة القديمة قرأت الكتاب كله في ليلة واحدة ".repeat(4)
        assertTrue(PdfText.layerOk(listOf(arabic, arabic + "PDF")))
        assertTrue(PdfText.layerOk(emptyList()))
        assertFalse(PdfText.layerOk(listOf(arabic + "")))
        assertTrue(PdfText.layerOk(listOf(arabic + "Ελληνικά κείμενα εδώ", "كتب ورين رسالة طويلة إلى صديقه عن الكتاب الذي قرأه أمس في المكتبة الكبيرة مع أصدقائه Wren Auk")))
        assertTrue(PdfText.layerOk(listOf(arabic + "ﻟﻠﻡﻢﻣﻤﻥﻦﻧﻨﻩﻪ")))
        assertTrue(PdfText.layerOk(listOf(arabic, arabic, arabic, "".repeat(10))))
        // A supplementary plane's private use counts once a code point, as the BMP's does.
        assertFalse(PdfText.layerOk(listOf(arabic + "\uDB80\uDC00".repeat(4))))
    }

    @Test
    fun `a scan whose layer is only spaces is a picture, read by OCR`() {
        // spacescan.pdf (the lane's own): a grey image over the whole page, then invisible text of spaces only (S2a item g).
        val page = load("spacescan").use { PdfText.read(it, 0, { true }) }
        assertEquals(PageSource.OCR to emptyList<TextLine>(), page.source to page.lines)
        assertEquals(null, load("spacescan").use { PdfText.scanText(it, 0) })
    }

    @Test
    fun `a password locks, DRM locks, a file PdfBox fails on is unreadable, an empty user password opens`() {
        val open = ByteArrayOutputStream().also { bytes ->
            PDDocument().use { document ->
                document.addPage(PDPage())
                document.protect(StandardProtectionPolicy("owner", "", AccessPermission()))
                document.save(bytes)
            }
        }.toByteArray()
        PdfText.open(open.inputStream(), open.size.toLong()).use { assertEquals(1, it.numberOfPages) }
        val locked = ByteArrayOutputStream().also { bytes ->
            PDDocument().use { document ->
                document.addPage(PDPage())
                document.protect(StandardProtectionPolicy("owner", "Wren", AccessPermission()))
                document.save(bytes)
            }
        }.toByteArray()
        assertEquals(PdfText.Refusal.LOCKED, refusal { PdfText.open(locked.inputStream(), locked.size.toLong()) })
        val drm = checkNotNull(javaClass.getResource("/reading/drm.pdf")).readBytes()
        assertEquals(PdfText.Refusal.DRM, refusal { PdfText.open(drm.inputStream(), drm.size.toLong()) })
        assertEquals(PdfText.Refusal.TOO_BIG, refusal { PdfText.open(open.inputStream(), 301L * 1024 * 1024) })
        assertEquals(PdfText.Refusal.UNREADABLE, refusal { PdfText.open("not a PDF".byteInputStream(), 9) })
        // A stack overflow while PdfBox loads (deep nesting, S2a item b) is unreadable too.
        for (error in listOf(IllegalStateException("Kit"), NoClassDefFoundError("Kit"), StackOverflowError("Kit"))) {
            assertEquals(PdfText.Refusal.UNREADABLE, refusal { PdfText.open(object : InputStream() { override fun read(): Int = throw error }, 9) })
        }
    }

    private fun load(name: String): PDDocument = PDDocument.load(checkNotNull(javaClass.getResourceAsStream("/reading/$name.pdf")) { name })

    private fun refusal(open: () -> PDDocument): PdfText.Refusal? = try {
        open().close()
        null
    } catch (e: PdfText.Refused) {
        e.reason
    }
}

package app.lyrify.reading

import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 5.2's must-pass lines on the lane's own fixtures (XeLaTeX with Amiri and Noto Naskh, LibreOffice; s2a-progress.log):
 * every labelled line in logical order, presentation forms folded, an Arabic line right to left with its words at
 * their UAX #9 levels. Page 1 is lines-ar.txt, page 2 lines-en.txt, page 3 lines-col.txt in two columns, right first.
 * Noto Naskh's alef after a lam has no Unicode in the file and reads U+FFFD (the lead's ruling, S2a r2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfWordsTest {
    @Before
    fun init() = PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())

    @Test
    fun `every labelled line of the Amiri and LibreOffice fixtures reads in logical order`() {
        for ((name, count) in listOf("ar-amiri" to 3, "ar-lo" to 2)) {
            val got = pages(name).map { page -> page.lines.map { line -> foldText(line.words.joinToString(" ") { it.text }).text } }
            assertEquals(name, truth().take(count), got)
        }
    }

    @Test
    fun `Noto Naskh reads every line exactly, its two alefs with no Unicode as U+FFFD`() {
        val pages = pages("ar-naskh")
        val peace = "لا أعرف الطريق إلى السل\uFFFDم"
        val inside = "A line with two words نور and سل\uFFFDم inside."
        assertEquals(peace.split(' '), words(pages[0].lines[7]))
        assertEquals(inside.split(' '), words(pages[1].lines[4]))
        val (ar, en, col) = truth()
        assertEquals(
            listOf(ar.take(7) + foldText(peace).text + ar.drop(8), en.take(4) + foldText(inside).text, col),
            pages.map { page -> page.lines.map { line -> foldText(line.words.joinToString(" ") { it.text }).text } },
        )
    }

    @Test
    fun `a page drawn twice a fraction of a point apart reads each letter once`() {
        assertEquals(pages("ar-amiri")[0].lines.map(::words), pages("ar-overprint")[0].lines.map(::words))
    }

    @Test
    fun `brackets read in logical order whether the file maps the glyph's shape or the character, across lines too`() {
        val lines = listOf("قال كيت (نعم) ثم كتب «الصبر» هنا", "وكتب أوك (سطرا طويلا", "يكمل هنا) ثم سكت", "كتب ورين سطرا بلا أقواس")
        for (name in listOf("mirror-amiri", "mirror-lo")) {
            assertEquals(name, lines.map { it.split(' ') }, pages(name)[0].lines.map(::words))
        }
    }

    @Test
    fun `an Arabic line is right to left at level 1, an English line left to right with its Arabic word at level 1`() {
        val (arabic, english) = pages("ar-amiri")
        val first = arabic.lines[0]
        assertEquals(TextDir.RTL, first.paragraphDir)
        assertEquals("كان الصباح هادئا في المدينة القديمة".split(' '), first.words.map { it.text })
        assertEquals(List(6) { 1 }, first.words.map { it.level })
        val pdf = arabic.lines[3]
        assertEquals("PDF" to 2, pdf.words[2].text to pdf.words[2].level)
        val word = english.lines[2]
        assertEquals(TextDir.LTR, word.paragraphDir)
        assertEquals("The word كتاب means a book in Arabic.".split(' '), word.words.map { it.text })
        assertEquals(listOf(0, 0, 1, 0, 0, 0, 0, 0), word.words.map { it.level })
    }

    @Test
    fun `no presentation form is left and every page is TEXT under the file's layer`() {
        for (name in listOf("ar-amiri", "ar-lo", "ar-naskh")) {
            val pages = pages(name)
            assertTrue(name, pages.all { it.source == PageSource.TEXT && it.layer == PdfText.LAYER })
            val chars = pages.flatMap { page -> page.lines.flatMap { line -> line.words.flatMap { it.text.toList() } } }
            assertTrue(name, chars.isNotEmpty() && chars.none { it.code in 0xFB50..0xFDFF || it.code in 0xFE70..0xFEFF })
        }
    }

    private fun words(line: TextLine): List<String> = line.words.map { it.text }

    private fun pages(name: String): List<PageText> = PDDocument.load(checkNotNull(javaClass.getResourceAsStream("/reading/$name.pdf")) { name }).use { document ->
        (0 until document.numberOfPages).map { PdfText.read(document, it, { true }) }
    }

    private fun truth(): List<List<String>> = listOf("lines-ar", "lines-en", "lines-col").map { name ->
        checkNotNull(javaClass.getResource("/reading/$name.txt")).readText().lines().filter(String::isNotEmpty).map { foldText(it).text }
    }
}

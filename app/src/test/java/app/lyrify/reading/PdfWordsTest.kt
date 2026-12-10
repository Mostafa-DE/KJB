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
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfWordsTest {
    @Before
    fun init() = PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())

    @Test
    fun `every labelled line of the Amiri and LibreOffice fixtures reads in logical order`() {
        for (name in listOf("ar-amiri", "ar-lo")) {
            val got = pages(name).map { page -> page.lines.map { line -> foldText(line.words.joinToString(" ") { it.text }).text } }
            assertEquals(name, truth().take(got.size), got)
        }
    }

    @Test
    fun `Noto Naskh lines keep their word order where the font left its lam-alef ligature without all its text`() {
        val got = pages("ar-naskh").map { page -> page.lines.map { line -> foldText(line.words.joinToString(" ") { it.text }).text.filter { it != 'ل' && it != 'ا' } } }
        assertEquals(truth().map { page -> page.map { line -> line.filter { it != 'ل' && it != 'ا' } } }, got)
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

    private fun pages(name: String): List<PageText> = PDDocument.load(checkNotNull(javaClass.getResourceAsStream("/reading/$name.pdf")) { name }).use { document ->
        (0 until document.numberOfPages).map { PdfText.read(document, it, { true }) }
    }

    private fun truth(): List<List<String>> = listOf("lines-ar", "lines-en", "lines-col").map { name ->
        checkNotNull(javaClass.getResource("/reading/$name.txt")).readText().lines().filter(String::isNotEmpty).map { foldText(it).text }
    }
}

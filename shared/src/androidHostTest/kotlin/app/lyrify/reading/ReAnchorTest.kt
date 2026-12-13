package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 3.3's four cases on folded text, a highlight's quote kept as shown. */
class ReAnchorTest {
    private val fox = "the quick brown fox jumps over the lazy dog"

    /** Ten pages of their own words, [texts] (page to its words) in place of some. */
    private fun book(vararg texts: Pair<Int, String>): Map<Int, PageText> = (0 until 10).associateWith { n ->
        val words = texts.toMap()[n] ?: "page $n holds words of its own like north$n and south$n"
        page(n, line(*words.split(' ').toTypedArray()))
    }

    private fun quote(exact: String, prefix: String = "", suffix: String = "") = TextQuote(exact, prefix, suffix)

    @Test
    fun `1, the words at the spot fold to the quote and it is kept`() {
        val pages = book(2 to "Wren said that $fox today")
        assertEquals(ReAnchored(PageWords(2, 3, 2, 11), 1), reanchored(quote("The quick brown fox jumps over the lazy dog!"), PageWords(2, 3, 2, 11), pages))
    }

    @Test
    fun `2, the quote found once elsewhere moves there, a diacritized quote matching its bare form`() {
        val pages = book(2 to "Then Wren said that $fox today")
        assertEquals(ReAnchored(PageWords(2, 4, 2, 12), 2), reanchored(quote(fox), PageWords(2, 3, 2, 11), pages))
        val arabic = book(5 to "قال إن العلم نور")
        assertEquals(ReAnchored(PageWords(5, 1, 5, 2), 2), reanchored(quote("إِنَّ الْعِلْمَ"), PageWords(5, 0, 5, 1), arabic))
    }

    @Test
    fun `2, of several hits the best prefix and suffix win, then the nearest`() {
        val pages = book(2 to "Auk said $fox again", 7 to "Kit said $fox twice")
        assertEquals(PageWords(7, 2, 7, 10), reanchored(quote(fox, prefix = "Kit said", suffix = "twice"), PageWords(2, 0, 2, 1), pages)?.spot)
        assertEquals(PageWords(2, 2, 2, 10), reanchored(quote(fox, prefix = "nobody"), PageWords(3, 0, 3, 1), pages)?.spot)
        assertEquals(PageWords(7, 2, 7, 10), reanchored(quote(fox, prefix = "nobody"), PageWords(6, 0, 6, 1), pages)?.spot)
    }

    @Test
    fun `3, an OCR reading with errors within 3 pages is found fuzzily, 5 pages away it is not`() {
        val ocr = "tbe quick hrown fox jumpz over tlie lazy dog"
        assertEquals(ReAnchored(PageWords(3, 2, 3, 10), 3), reanchored(quote(fox), PageWords(2, 3, 2, 11), book(3 to "Wren said $ocr today")))
        assertNull(reanchored(quote(fox), PageWords(2, 3, 2, 11), book(7 to "Wren said $ocr today")))
    }

    @Test
    fun `3, a long quote needs its middle within one edit in 4 chars`() {
        val long = "Wren carried the lantern across the frozen river while Auk counted the stars and Kit sang above the quiet hill"
        val spot = PageWords(4, 0, 4, 19)
        val typos = long.replace("lantern", "1antern").replace("frozen", "frozcn").replace("quiet", "quict")
        assertEquals(ReAnchored(PageWords(5, 1, 5, 20), 3), reanchored(quote(long), spot, book(5 to "so $typos")))
        val middle = long.substring(32, long.length - 32).map { if (it == ' ') ' ' else 'q' }.joinToString("")
        assertNull(reanchored(quote(long), spot, book(5 to "so ${long.take(32)}$middle${long.takeLast(32)}")))
    }

    @Test
    fun `4, a quote no longer in the text is not found and an empty one never anchors`() {
        assertNull(reanchored(quote("إِنَّ الْعِلْمَ نُورٌ"), PageWords(2, 0, 2, 2), book()))
        assertNull(reanchored(quote("  ,  "), PageWords(2, 0, 2, 0), book()))
    }
}

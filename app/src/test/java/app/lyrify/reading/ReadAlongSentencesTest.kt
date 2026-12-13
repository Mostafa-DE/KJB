package app.lyrify.reading

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.zip.GZIPInputStream

/**
 * Read-along's sentence splitter against lyrify-bench R0's (SentSplit.java on ICU4J 74.2, en@ss=standard, and the
 * abbreviation guard of booktext.sentences_icu): book_sentences.json.gz, made by the bench's
 * `scripts/export_readalong_text.py`, holds the T2 dev books' paragraphs that hold dev chapter sentences, with the
 * bench's sentence ends. Robolectric's android-all carries `android.icu`. Also the text hash read-along's times are
 * found by (reader design 3.2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongSentencesTest {
    private fun page(n: Int, words: List<String>) = PageText(
        n, 1f, 1f, 0, PageSource.TEXT, "pdf", lines = listOf(TextLine(TextDir.LTR, TextBox(0f, 0f, 1f, 1f), words.map { Word(it, TextBox(0f, 0f, 1f, 1f), 0) })),
    )

    @Test
    fun `every fixture paragraph splits into the bench's sentences, each mapped to its words`() {
        val stream = checkNotNull(javaClass.getResourceAsStream("/reading/book_sentences.json.gz"))
        val paragraphs = Json.parseToJsonElement(GZIPInputStream(stream).reader().readText()).jsonObject.getValue("paragraphs").jsonArray
        val misses = ArrayList<String>()
        var sentences = 0
        paragraphs.forEachIndexed { n, item ->
            val text = item.jsonArray[0].jsonPrimitive.content
            val ends = item.jsonArray[1].jsonArray.map { it.jsonPrimitive.int }
            val words = text.split(' ')
            val starts = words.runningFold(0) { at, word -> at + word.length + 1 }
            val expected = ends.zip(listOf(0) + ends).mapNotNull { (end, from) ->
                val inside = words.indices.filter { starts[it] in from until end }
                if (inside.isEmpty()) null else PageWords(n, inside.first(), n, inside.last())
            }
            sentences += expected.size
            val got = ReadAlongText.sentences(listOf(page(n, words)))
            if (got != expected) misses += "$text: $expected, got $got"
        }
        assertEquals(2206, paragraphs.size)
        assertEquals(emptyList<String>(), misses.take(5))
        assertEquals(true, sentences > 6000)
    }

    @Test
    fun `a sentence across a page break spans both pages, and an abbreviation does not end one`() {
        val pages = listOf(page(4, "It was Mr. Smith's dog that".split(' ')), page(5, "barked. Then it slept.".split(' ')))
        assertEquals(listOf(PageWords(4, 0, 5, 0), PageWords(5, 1, 5, 3)), ReadAlongText.sentences(pages))
    }

    @Test
    fun `the text hash is of every page's folded words joined by one space, and there is none while a page is missing or read by OCR`() {
        val split = mapOf(0 to page(0, "It was Mr. Smith's dog that".split(' ')), 1 to page(1, "barked. Then it slept.".split(' ')))
        val whole = mapOf(0 to page(0, "It was Mr. Smith's dog that barked. Then it slept.".split(' ')))
        val hash = ReadingService.textHash(split, 2)

        assertEquals(ReadingService.textHash(whole, 1), hash)
        assertEquals(PdfText.LAYER, hash?.first)
        assertEquals(64, hash?.second?.length)
        assertEquals(37L, hash?.third)
        assertEquals(null, ReadingService.textHash(split, 3))
        assertEquals(null, ReadingService.textHash(split + (1 to split.getValue(1).copy(source = PageSource.OCR)), 2))
    }
}

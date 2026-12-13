package app.lyrify.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import app.lyrify.ai.BookText.Step
import app.lyrify.ai.BookText.Step.Kind.FIRST_SLICE
import app.lyrify.ai.BookText.Step.Kind.LOCATE
import app.lyrify.ai.BookText.Step.Kind.TIME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.GZIPInputStream
import kotlin.math.ln

/**
 * The spell-out normaliser against lyrify-bench R0's corpus.tokens. book_text.json.gz, made by the bench's
 * `scripts/export_readalong_text.py` from its own code, holds every T2 dev chapter's sentence texts with their tokens,
 * and made-up sentences for numbers, years, ordinals, roman numerals and the dash and slash splits.
 */
class BookTextTest {
    private val fixture by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/ai/book_text.json.gz")) { "missing book_text.json.gz" }
        Json.parseToJsonElement(GZIPInputStream(stream).reader().readText()).jsonObject
    }

    private fun JsonArray.strings() = map { it.jsonPrimitive.content }

    private fun misses(pairs: List<Pair<String, List<String>>>) =
        pairs.filter { (text, tokens) -> BookText.tokens(text) != tokens }.map { (text, tokens) -> "$text: $tokens, got ${BookText.tokens(text)}" }

    @Test
    fun `every T2 dev chapter's sentences give the bench's tokens`() {
        val chapters = fixture.getValue("chapters").jsonArray.map { it.jsonObject }
        val pairs = chapters.flatMap { c ->
            c.getValue("texts").jsonArray.strings().zip(c.getValue("tokens").jsonArray.map { it.jsonArray.strings() })
        }
        assertEquals(25, chapters.size)
        assertEquals(6993, pairs.size)
        assertEquals(emptyList<String>(), misses(pairs).take(10))
    }

    @Test
    fun `numbers, years, ordinals, roman numerals and the dash and slash splits give the bench's tokens`() {
        val pairs = fixture.getValue("made").jsonArray.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonArray.strings() }
        assertEquals(emptyList<String>(), misses(pairs).take(10))
        assertEquals(
            "IN EIGHTEEN TWENTY HE PAID ONE THOUSAND POUNDS FOR THE THIRD VOLUME OF CHAPTER TWELVE",
            BookText.tokens("In 1820 he paid 1,000 pounds for the 3rd volume of Chapter XII.").joinToString(" "),
        )
    }

    @Test
    fun `greedy words are each frame's likeliest letters merged and split at the separator, as the bench's greedy_words`() {
        // H H _ I | | Y O _ O U | ' _ : "HI", "YOOU", and a word of only an apostrophe, dropped.
        val path = intArrayOf(0, 11, 11, 0, 10, 4, 4, 22, 8, 0, 8, 16, 4, 27, 0)
        val em = Emissions.of(path.map { label -> DoubleArray(Ctc.CLASSES) { c -> if (c == label) ln(0.97) else ln(0.03 / (Ctc.CLASSES - 1)) } })
        assertEquals(listOf("HI", "YOOU"), Ctc.greedyWords(em))
    }

    private val book = List(300) { "W$it" }

    @Test
    fun `a part starts where the most anchors agree, back to the first heard word the text has`() {
        // A preamble the text does not have; a first word misheard is left before the start.
        assertEquals(120, BookText.locate("THIS IS A RECORDING".split(' ') + book.subList(120, 132), book, 0, book.size))
        assertEquals(121, BookText.locate(listOf("W12O") + book.subList(121, 132), book, 0, book.size))
        // Three anchors at least.
        assertNull(BookText.locate(book.subList(120, 125), book, 0, book.size))
        assertEquals(120, BookText.locate(book.subList(120, 126), book, 0, book.size))
        // A preamble naming the book, whose title the text has once: the part's own words have more anchors.
        assertEquals(200, BookText.locate(book.subList(0, 6) + "READ BY ME".split(' ') + book.subList(200, 212), book, 0, book.size))
        // A passage not narrated: up to SKIPPED_WORDS of text between the first anchors and the agreeing ones.
        assertEquals(120, BookText.locate(book.subList(120, 126) + book.subList(180, 192), book, 0, book.size))
        assertEquals(180, BookText.locate(book.subList(20, 26) + book.subList(180, 192), book, 0, book.size))
        // Never before the words searched.
        assertEquals(120, BookText.locate(book.subList(115, 130), book, 120, book.size))
    }

    @Test
    fun `a LibriVox preamble naming the book keeps the start off its title page, where the first unique anchor went`() {
        // The Q2 dev check's T2 misses: the title, once in the text on its title page, read out before the chapter.
        val title = "THE LOST MANS LANE A SECOND EPISODE".split(' ')
        val text = title + book
        val preamble = "CHAPTER THIRTY FIVE OF".split(' ') + title + "THIS IS A LIBRIVOX RECORDING READ BY".split(' ')
        assertEquals(title.size + 150, BookText.locate(preamble + book.subList(150, 170), text, 0, text.size))
    }

    @Test
    fun `an anchor found twice in the words searched is not one, and a repeat outside them is ignored`() {
        val twice = book + book.subList(120, 132)
        assertNull(BookText.locate(book.subList(120, 132), twice, 0, twice.size))
        assertEquals(120, BookText.locate(book.subList(120, 132), twice, 0, book.size))
        // One repeated anchor: the others agree, and the start goes back past it.
        val once = book + book.subList(120, 124)
        assertEquals(120, BookText.locate(book.subList(120, 132), once, 0, once.size))
    }

    @Test
    fun `a later part is searched in the gap between the located starts around it`() {
        val starts = mapOf(3 to 100, 5 to 500)
        assertEquals(101 until 500, BookText.gap(4, starts, 900))
        assertEquals(501 until 900, BookText.gap(6, starts, 900))
        assertEquals(0 until 100, BookText.gap(1, starts, 900))
    }

    private fun steps(vararg s: Pair<Step.Kind, Int>) = s.map { (kind, part) -> Step(kind, part) }

    @Test
    fun `three short parts then a long one, each next part located before the short part ending at it, the long one's first slice before its next`() {
        val lengths = listOf(200_000L, 300_000L, 250_000L, 900_000L, 600_000L)
        assertEquals(
            steps(LOCATE to 0, LOCATE to 1, TIME to 0, LOCATE to 2, TIME to 1, LOCATE to 3, TIME to 2, FIRST_SLICE to 3, LOCATE to 4, TIME to 3, TIME to 4),
            BookText.steps(lengths, 0, emptySet(), emptySet(), 300_000),
        )
        // A resume: what the checkpoint holds is not done again.
        assertEquals(
            steps(LOCATE to 2, TIME to 1, LOCATE to 3, TIME to 2, FIRST_SLICE to 3, LOCATE to 4, TIME to 3, TIME to 4),
            BookText.steps(lengths, 0, setOf(0, 1), setOf(0), 300_000),
        )
    }

    @Test
    fun `playing part 4 of 6, onward to the end, then back to the first, and a length of 0 counts as short`() {
        assertEquals(
            steps(LOCATE to 3, FIRST_SLICE to 3, LOCATE to 4, TIME to 3, LOCATE to 5, TIME to 4, TIME to 5, LOCATE to 2, TIME to 2, LOCATE to 1, TIME to 1, LOCATE to 0, TIME to 0),
            BookText.steps(List(6) { 600_000L }, 3, emptySet(), emptySet(), 300_000),
        )
        assertEquals(steps(LOCATE to 0, LOCATE to 1, TIME to 0, FIRST_SLICE to 1, TIME to 1), BookText.steps(listOf(0L, 600_000L), 0, emptySet(), emptySet(), 300_000))
    }

    @Test
    fun `the read's first page is two before the estimated page, and page 0 when the estimate cannot be made`() {
        val lengths = listOf(100_000L, 100_000L, 200_000L)
        assertEquals(98, BookText.firstPage(200, lengths, 2))
        assertEquals(48, BookText.firstPage(200, lengths, 1))
        assertEquals(0, BookText.firstPage(200, lengths, 0))
        assertEquals(0, BookText.firstPage(200, listOf(100_000L, 0L, 200_000L), 2))
        assertEquals(0, BookText.firstPage(0, lengths, 2))
        assertEquals(10, BookText.WINDOW_PAGES)
    }

    @Test
    fun `the heap check counts the byte budget and passes at 256 MiB, refused below about 230 MB`() {
        assertTrue(BookText.heapFits(256L shl 20))
        // 32 MiB + 2 x 1.92 MB + 3 x 3.84 MB + 0.704 MB + 128 MiB = 183,836,160 B, over 0.8.
        assertTrue(BookText.heapFits(229_795_201))
        assertFalse(BookText.heapFits(229_795_199))
    }
}

package app.lyrify.library.search

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.Normalizer
import kotlin.random.Random

/**
 * [fold] and [match] held to :app's before their move (U4d), over java.lang.Character and java.text.Normalizer: the
 * lyrics index on people's phones holds lines folded so. [Before] is that code, not to be changed.
 */
class SearchFoldTest {
    /** Every code point's fold, some 100 MB, not left for the tests after this one. */
    @After
    fun clear() = FOLDED.clear()

    @Test
    fun `every code point Java knows folds as before the move`() {
        val wrong = (0..0x10FFFF).filter { point -> Character.isDefined(point) && "a${String(Character.toChars(point))}b".let { fold(it) != Before(it).folded } }
        assertEquals("the first of ${wrong.size} code points that fold another way", emptyList<String>(), wrong.take(20).map { "%X".format(it) })
    }

    @Test
    fun `pairs, halves and letters that fold to more or to nothing are found and highlighted as before the move`() {
        val random = Random(7)
        repeat(500) {
            val text = List(random.nextInt(9)) { PIECES.random(random) }.joinToString("")
            val name = text.map { "%04X".format(it.code) }.joinToString(" ")
            val before = Before(text)
            assertEquals(name, before.folded, fold(text))
            for (from in before.folded.indices) for (to in from + 1..before.folded.length) {
                val query = before.folded.substring(from, to)
                assertEquals("$name, \"$query\"", before.match(query), match(text, query))
            }
        }
    }

    private class Before(text: String) {
        val folded: String
        private val starts = mutableListOf<Int>()
        private val ends = mutableListOf<Int>()

        init {
            val out = StringBuilder(text.length)
            var at = 0
            while (at < text.length) {
                val point = text.codePointAt(at)
                val next = at + Character.charCount(point)
                for (c in foldPoint(point)) {
                    if (c == ' ' && (out.isEmpty() || out[out.length - 1] == ' ')) continue
                    out.append(c)
                    starts += at
                    ends += next
                }
                at = next
            }
            if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
            folded = out.toString()
        }

        fun match(query: String): Match? {
            var word = folded.indexOf(query)
            while (word > 0 && folded[word - 1] != ' ') word = folded.indexOf(query, word + 1)
            val kind = if (word >= 0) MatchKind.WORD_START else MatchKind.INSIDE_WORD
            val start = word.takeIf { it >= 0 } ?: folded.indexOf(query).takeIf { it >= 0 } ?: return null
            return Match(kind, starts[start], ends[start + query.length - 1])
        }

        private fun foldPoint(point: Int): String = buildString {
            Normalizer.normalize(String(Character.toChars(point)), Normalizer.Form.NFKD).codePoints().forEach { part ->
                when (Character.getType(part).toByte()) {
                    Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT -> Unit
                    else -> when {
                        part == '&'.code -> append(" and ")
                        Character.isLetterOrDigit(part) -> Character.toLowerCase(part).let { lower -> append(PLAIN[lower] ?: String(Character.toChars(lower))) }
                        else -> append(' ')
                    }
                }
            }
        }
    }

    private companion object {
        val PLAIN = mapOf(
            'ß'.code to "ss",
            'ς'.code to "σ",
            'ø'.code to "o",
            'ł'.code to "l",
            'đ'.code to "d",
            'ħ'.code to "h",
            'ı'.code to "i",
            'æ'.code to "ae",
            'œ'.code to "oe",
        )

        /** ASCII, letters that fold to two or to nothing, then a Deseret pair and its halves, an Adlam mark, an emoji, a mathematical 7 and a tag. */
        val PIECES = listOf(
            "a", "B", " ", "&", "'", "é", "ß", "ﬁ", "½", "\u0301", "\u200D", "إبْ", "٣", "가",
            "\uD801\uDC00", "\uD801", "\uDC00", "\uD83A\uDD44", "\uD83C\uDFB5", "\uD835\uDFD5", "\uDB40\uDC41",
        )
    }
}

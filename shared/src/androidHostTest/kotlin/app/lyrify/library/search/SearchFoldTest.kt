package app.lyrify.library.search

import app.lyrify.reading.UNICODE
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.Normalizer
import kotlin.random.Random

/**
 * [fold] and [match] held to :app's before their move (U4d), over java.lang.Character and java.text.Normalizer: the
 * lyrics index on people's phones holds lines folded so, but for characters newer than the phone's Unicode, which KJB's
 * tables now name. [Before] is that code, not to be changed.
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
    fun `of what Java doesn't know a letter of Unicode 16 stays itself, in lower case, and a mark goes, all else is a space, and so is half a pair`() {
        val letters = points(LETTERS)
        val marks = points(MARKS)
        val wrong = (0..0x10FFFF).filter { it in 0xD800..0xDFFF || !Character.isDefined(it) }.filter { point ->
            val folded = fold("a${String(Character.toChars(point))}b")
            when {
                point in letters -> folded != "a${String(Character.toChars(UNICODE.lower[point] ?: point))}b"
                point in marks -> folded != "ab"
                else -> folded != "a b"
            }
        }
        assertEquals("the first of ${wrong.size} that fold another way", emptyList<String>(), wrong.take(20).map { "%X".format(it) })
    }

    @Test
    fun `Java doesn't know Garay or Tulu-Tigalari, so KJB's tables answer for them in SearchIndexTest`() {
        assertEquals(emptyList<Int>(), listOf(0x10D50, 0x10D51, 0x10D69, 0x10D70, 0x10D71, 0x11380, 0x11381, 0x113B8).filter(Character::isDefined))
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
        /** UnicodeData.txt 16.0.0's letters (L*) and marks (Mn, Me, Mc) that 15.0.0, Java 21's, does not have. */
        const val LETTERS = """1c89-1c8a a7cb-a7cd a7da-a7dc 105c0-105f3 10d4a-10d65 10d6f-10d85 10ec2-10ec4 11380-11389 1138b
            1138e 11390-113b5 113b7 113d1 113d3 11bc0-11be0 13460-143fa 16100-1611d 16d40-16d6c 18cff 1e5d0-1e5ed 1e5f0
            2ebf0-2ee5d"""
        const val MARKS = """897 10d69-10d6d 10efc 113b8-113c0 113c2 113c5 113c7-113ca 113cc-113d0 113d2 113e1-113e2 11f5a
            1611e-1612f 1e5ee-1e5ef"""

        fun points(ranges: String): Set<Int> =
            ranges.split(Regex("\\s+")).flatMapTo(HashSet()) { range -> range.split('-').map { it.toInt(16) }.let { it.first()..it.last() } }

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

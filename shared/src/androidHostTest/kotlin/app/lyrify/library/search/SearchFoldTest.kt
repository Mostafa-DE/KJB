package app.lyrify.library.search

import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.Normalizer

/**
 * [fold] over every code point, as :app's gave it with java.lang.Character and java.text.Normalizer before its move
 * (U4d): the lyrics index on people's phones holds lines folded so.
 */
class SearchFoldTest {
    @Test
    fun `every code point folds as before the move`() {
        val wrong = (0..0x10FFFF).filter { point -> "a${String(Character.toChars(point))}b".let { fold(it) != before(it) } }
        assertEquals("the first of ${wrong.size} code points that fold another way", emptyList<String>(), wrong.take(20).map { "%X".format(it) })
    }

    /** The code before the move, its table of plain letters included. */
    private fun before(text: String): String = text.codePoints().toArray().joinToString("") { point ->
        buildString {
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
    }.replace(Regex(" +"), " ").trim(' ')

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
    }
}

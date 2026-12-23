package app.lyrify.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/** The Camp sheets' helpers (4.5), on both phones. */
class CampSheetsTest {
    @Test
    fun aCutEndsWhereAGraphemeEndsSoAZwjEmojiOrAFlagIsNeverSplit() {
        // Eleven code units, one grapheme.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        val flag = "\uD83C\uDDEF\uD83C\uDDF4"
        assertEquals("ab$family", graphemeCut("ab${family}c", 13))
        // The family would end past 12.
        assertEquals("ab", graphemeCut("ab${family}c", 12))
        assertEquals("ab", graphemeCut("ab$family", 2))
        assertEquals("a$flag", graphemeCut("a${flag}b", 5))
        assertEquals("a", graphemeCut("a${flag}b", 4))
        assertEquals("a", graphemeCut("a${flag}b", 2))
        assertEquals("abc", graphemeCut("abcd", 3))
        assertEquals("abc", graphemeCut("abc", 9))
    }
}

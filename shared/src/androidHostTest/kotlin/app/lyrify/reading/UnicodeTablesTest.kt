package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** KJB's own Unicode 16.0.0 tables (3.2), embedded as text; the iOS half joins at A10 with PlatformTest. */
class UnicodeTablesTest {
    @Test
    fun `the embedded text is the pinned one, in parts under 60 KB`() {
        val text = UNICODE_16_0_0.joinToString("")
        assertEquals(PINNED, MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) })
        assertTrue(UNICODE_16_0_0.all { it.encodeToByteArray().size < 60_000 })
    }

    @Test
    fun `on the JVM host every range pair is expanded`() {
        assertEquals(1380 to 1460, UNICODE.ranges.size to UNICODE.lower.size)
        assertEquals(
            listOf(CharClass.LETTER, CharClass.LETTER, CharClass.LETTER, CharClass.LETTER, CharClass.MARK, CharClass.PUNCTUATION, CharClass.PUNCTUATION, CharClass.OTHER, CharClass.OTHER),
            listOf(0x4E00, 0xAC00, 0x20000, 0x10D50, 0x0301, 0x060C, '+'.code, '0'.code, ' '.code).map(::classOf),
        )
        assertEquals(listOf('a'.code, 0x69, 0x10D70), listOf('A'.code, 0x130, 0x10D50).map { UNICODE.lower.getValue(it) })
    }

    @Test
    fun `the spacing marks newer than Unicode 13 are spacing marks and not in the table`() {
        val marks = LATER_SPACING_MARKS.flatten()
        assertEquals(23, marks.size)
        assertEquals(emptyList<Int>(), marks.filter { classOf(it) != CharClass.OTHER })
        // Java 21 knows Unicode 15's.
        assertEquals(setOf(Character.COMBINING_SPACING_MARK.toInt()), marks.filter(Character::isDefined).map(Character::getType).toSet())
        assertEquals(8, marks.count(Character::isDefined))
    }

    private companion object {
        const val PINNED = "6926e02bd1a4d3ec945daf1da89682fca9b1d23bb9c54506e3c1a04de0e23e17"
    }
}

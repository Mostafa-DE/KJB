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
    fun `the spacing marks newer than Unicode 13 are Unicode's 23 and not in the table`() {
        val marks = LATER_SPACING_MARKS.flatten()
        // Written out from UnicodeData.txt: Mc in 16.0.0, not in 13.0.0. A Kannada, a Tagalog, twelve Tulu-Tigalari, six Kawi, three Gurung Khema.
        assertEquals(
            listOf(
                0xCF3, 0x1715,
                0x113B8, 0x113B9, 0x113BA, 0x113C2, 0x113C5, 0x113C7, 0x113C8, 0x113C9, 0x113CA, 0x113CC, 0x113CD, 0x113CF,
                0x11F03, 0x11F34, 0x11F35, 0x11F3E, 0x11F3F, 0x11F41,
                0x1612A, 0x1612B, 0x1612C,
            ).map { "%X".format(it) },
            marks.map { "%X".format(it) },
        )
        assertEquals(emptyList<Int>(), marks.filter { classOf(it) != CharClass.OTHER })
        // Java 21 knows Unicode 15's.
        assertEquals(setOf(Character.COMBINING_SPACING_MARK.toInt()), marks.filter(Character::isDefined).map(Character::getType).toSet())
        assertEquals(8, marks.count(Character::isDefined))
    }

    private companion object {
        const val PINNED = "6926e02bd1a4d3ec945daf1da89682fca9b1d23bb9c54506e3c1a04de0e23e17"
    }
}

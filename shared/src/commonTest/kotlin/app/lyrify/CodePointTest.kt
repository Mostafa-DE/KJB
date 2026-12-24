package app.lyrify

import kotlin.test.Test
import kotlin.test.assertEquals

/** What Search asks of one character, held to one table on Android and the iPhone. */
class CodePointTest {
    private class Row(val codePoint: Int, val letterOrDigit: Boolean = false, val markOrFormat: Boolean = false, val lower: Int = codePoint)

    @Test
    fun `letters and digits and marks and lower case are the same on both phones`() {
        val answers = TABLE.map { listOf(it.codePoint.toString(16), isLetterOrDigitCodePoint(it.codePoint), isMarkOrFormatCodePoint(it.codePoint), lowerCodePoint(it.codePoint).toString(16)) }
        assertEquals(TABLE.map { listOf(it.codePoint.toString(16), it.letterOrDigit, it.markOrFormat, it.lower.toString(16)) }, answers)
    }

    private companion object {
        val TABLE = listOf(
            // Letters: Latin, a capital with a dot, sharp s, a title-case pair, Greek, Cyrillic, Arabic, a modifier, a kanji.
            Row(0x41, letterOrDigit = true, lower = 0x61),
            Row(0x130, letterOrDigit = true, lower = 0x69),
            Row(0x1E9E, letterOrDigit = true, lower = 0xDF),
            Row(0x1C5, letterOrDigit = true, lower = 0x1C6),
            Row(0x3A3, letterOrDigit = true, lower = 0x3C3),
            Row(0x414, letterOrDigit = true, lower = 0x434),
            Row(0x628, letterOrDigit = true),
            Row(0x2B0, letterOrDigit = true),
            Row(0x4E00, letterOrDigit = true),
            // Digits: ASCII, Arabic-Indic, Devanagari. A raised two and a Roman eight are numbers, not digits.
            Row(0x37, letterOrDigit = true),
            Row(0x663, letterOrDigit = true),
            Row(0x969, letterOrDigit = true),
            Row(0xB2),
            Row(0x2167, lower = 0x2177),
            // Marks: an accent, an Arabic vowel, a Devanagari sign, an enclosing circle. Formats: a soft hyphen, a joiner.
            Row(0x301, markOrFormat = true),
            Row(0x64E, markOrFormat = true),
            Row(0x903, markOrFormat = true),
            Row(0x20DD, markOrFormat = true),
            Row(0xAD, markOrFormat = true),
            Row(0x200D, markOrFormat = true),
            // Neither: a control, punctuation, private use, and half a surrogate pair of each kind.
            Row(0x0A),
            Row(0x2019),
            Row(0xE000),
            Row(0xD801),
            Row(0xDC00),
            // Above the BMP: Deseret, Osage, Warang Citi and Adlam capitals, a rare kanji, a mathematical A.
            Row(0x10400, letterOrDigit = true, lower = 0x10428),
            Row(0x104B0, letterOrDigit = true, lower = 0x104D8),
            Row(0x118A0, letterOrDigit = true, lower = 0x118C0),
            Row(0x1E900, letterOrDigit = true, lower = 0x1E922),
            Row(0x20000, letterOrDigit = true),
            Row(0x1D400, letterOrDigit = true),
            // A Brahmi and a mathematical digit. An Aegean number is no digit.
            Row(0x11066, letterOrDigit = true),
            Row(0x1D7D5, letterOrDigit = true),
            Row(0x10107),
            // An Adlam mark, a spacing musical one, a Kaithi format sign and a tag; then an emoji.
            Row(0x1E944, markOrFormat = true),
            Row(0x1D165, markOrFormat = true),
            Row(0x110BD, markOrFormat = true),
            Row(0xE0041, markOrFormat = true),
            Row(0x1F3B5),
        )
    }
}

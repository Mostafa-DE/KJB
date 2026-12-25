package app.lyrify

import app.lyrify.reading.CharClass
import app.lyrify.reading.UNICODE
import app.lyrify.reading.classOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/** What Search asks of one character, held to the same answers on Android's Java and on the iPhone. */
class CodePointTest {
    private class Row(val codePoint: Int, val letterOrDigit: Boolean = false, val markOrFormat: Boolean = false, val lower: Int = codePoint)

    @Test
    fun `every character of Unicode 13 has one answer on both phones`() {
        val later = LATER.split(Regex("\\s+")).flatMapTo(HashSet()) { range -> range.split('-').map { it.toInt(16) }.let { it.first()..it.last() } }
        // Planes 4 to 13 have no characters, 15 and 16 are private use.
        val points = ((0..0x3347F) + (0xE0000..0xE01EF)).filter { it !in later }
        val digest = points.fold(0) { sum, point ->
            sum * 31 + (if (isLetterOrDigitCodePoint(point)) 1 else 0) + (if (isMarkOrFormatCodePoint(point)) 2 else 0) + 4 * (lowerCodePoint(point) - point)
        }
        if (digest == DIGEST) return
        val others = points.filter {
            isLetterOrDigitCodePoint(it) != (classOf(it) == CharClass.LETTER) || isMarkOrFormatCodePoint(it) != (classOf(it) == CharClass.MARK) || lowerCodePoint(it) != (UNICODE.lower[it] ?: it)
        }
        // KJB's table has no digits, format characters or spacing marks, so those are listed apart from what is wrong.
        val (left, wrong) = others.partition { classOf(it) == CharClass.OTHER && lowerCodePoint(it) == (UNICODE.lower[it] ?: it) }
        val (digits, marks) = left.partition(::isLetterOrDigitCodePoint)
        fun List<Int>.hex() = joinToString(" ") { it.toString(16) }
        fail("$digest. Other than KJB's table: ${wrong.hex()}. Not in it, digits only: ${digits.hex()}. Not in it, format characters and spacing marks only: ${marks.hex()}")
    }

    @Test
    fun `a character of each kind has the answer its kind should`() {
        val answers = TABLE.map { listOf(it.codePoint.toString(16), isLetterOrDigitCodePoint(it.codePoint), isMarkOrFormatCodePoint(it.codePoint), lowerCodePoint(it.codePoint).toString(16)) }
        assertEquals(TABLE.map { listOf(it.codePoint.toString(16), it.letterOrDigit, it.markOrFormat, it.lower.toString(16)) }, answers)
    }

    private companion object {
        /** Unicode's own answers, the same in UnicodeData.txt 13.0, 15.0, 16.0, 17.0 and 18.0 for the characters asked. */
        const val DIGEST = 1048240315

        /** Letters, digits, marks and format characters newer than Unicode 13 (DerivedAge.txt 18.0): left out even where both phones know them, as one phone may and another not. */
        const val LATER = """558 58b-58c 5c8-5c9 870-89f 8b5 8c8-8d2 b53-b54 c3c c5c-c5d cdc-cdd cf3 ece 170d 1715-171f 180f
            1ac1-1af0 1b4c 1c89-1c8a 1dfa 208f 209d-209f 2c2f 2c5f 9ffd-9fff a7c0-a7c1 a7cb-a7f4 ab6c-ab6d
            10570-105f3 10780-107bf 10940-10959 10d40-10d85 10ec2-10eff 10f70-10f85 11070-11075 110c2 1123f-11241
            11380-113e2 116d0-116e3 11740-11746 11ab0-11abf 11b0a-11bf9 11db0-11df1 11f00-11f5a 12f90-12ff0 1342f
            13439-143fa 16100-16139 16a70-16ac9 16d40-16d79 16ea0-16ed3 16ff2-16ff3 187f8-187ff 18cd6-18cff
            18d09-1affe 1b11f-1b132 1b155 1b168 1ccf0-1cf46 1d127-1d128 1d250-1d281 1d6a6 1df00-1dfff 1e030-1e08f
            1e290-1e2ae 1e4d0-1e7fe 2a6de-2a6df 2b735-2b73f 2b81e 2cea2-2cead 2ebf0-2ee5d 31350-33479"""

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
            // Above the BMP: Deseret, Osage, Warang Citi and Adlam capitals, a rare kanji, a Tangut ideograph, a mathematical A.
            Row(0x10400, letterOrDigit = true, lower = 0x10428),
            Row(0x104B0, letterOrDigit = true, lower = 0x104D8),
            Row(0x118A0, letterOrDigit = true, lower = 0x118C0),
            Row(0x1E900, letterOrDigit = true, lower = 0x1E922),
            Row(0x20000, letterOrDigit = true),
            Row(0x17000, letterOrDigit = true),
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

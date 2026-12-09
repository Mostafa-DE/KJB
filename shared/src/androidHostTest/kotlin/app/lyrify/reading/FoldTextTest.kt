package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Test

/** 3.2's fold, its goldens on the JVM host: the hamza rows, each fold step and `letters`. */
class FoldTextTest {
    @Test
    fun `the hamza letters fold to their base letters, U+FE83 through its compatibility form`() {
        assertEquals(
            listOf("ا", "ا", "و", "ا", "ي", "ا"),
            listOf("آ", "أ", "ؤ", "إ", "ئ", "ﺃ").map { foldText(it).text },
        )
    }

    @Test
    fun `step 1, presentation forms become letters`() {
        assertEquals("لا", foldText("ﻻ").text)
        assertEquals("ك", foldText("ﮎ").text)
    }

    @Test
    fun `step 2, tashkeel, the superscript alef and Latin accents are dropped`() {
        assertEquals("محمد", foldText("مُحَمَّد").text)
        assertEquals("هذا", foldText("هٰذا").text)
        assertEquals("cafe", foldText("café").text)
    }

    @Test
    fun `step 3, tatweel, joiners, the soft hyphen, the BOM and bidi controls are dropped`() {
        assertEquals("كتاب", foldText("كـتـاب").text)
        assertEquals("abcdefgh", foldText("a‍b‌c­d﻿e‎f‫g⁦؜h").text)
    }

    @Test
    fun `step 4, the Arabic letter maps and both sets of Arabic digits`() {
        assertEquals(
            listOf("ا", "ا", "ي", "ه", "ك", "ي", "0123456789", "0123456789"),
            listOf("ٱ", "ٳ", "ى", "ة", "ک", "ی", "٠١٢٣٤٥٦٧٨٩", "۰۱۲۳۴۵۶۷۸۹").map { foldText(it).text },
        )
    }

    @Test
    fun `step 5, lowercase by the simple mapping, punctuation and symbols dropped, and runs of space as one`() {
        assertEquals("abc istanbul", foldText("ÀBC İstanbul").text)
        assertEquals("hello world", foldText("Hello, World!").text)
        assertEquals("505", foldText("50%+5").text)
        assertEquals("a b", foldText("a \t\n  b").text)
        assertEquals("x y", foldText("x  y").text)
        assertEquals("ß", foldText("ẞ").text)
    }

    @Test
    fun `the fold drops a mark and lowercases by KJB's Unicode 16 tables, where the JVM's own tables do not know the letters`() {
        assertEquals("𐵰", foldText("𐵐").text)
        assertEquals("𐵰", foldText("𐵐𐵩").text)
    }

    @Test
    fun `each folded char maps back to the source offset it came from`() {
        assertEquals(Folded("ab ك", listOf(0, 1, 3, 4)), foldText("Ab, ك"))
        assertEquals(Folded("لا", listOf(0, 0)), foldText("ﻻ"))
        assertEquals(Folded("𠀀x", listOf(0, 0, 2)), foldText("𠀀X"))
    }

    @Test
    fun `letters, U+0623 alone folds to an alef and counts one, and a word with an alef and U+0623 folds to two alefs and counts two`() {
        assertEquals("ا" to 1, foldText("أ").text.let { it to letters(it) })
        assertEquals("اا" to 2, foldText("اأ").text.let { it to letters(it) })
    }

    @Test
    fun `letters, U+4E00 and U+AC00 count one each, a supplementary-plane letter one and a combining mark none`() {
        assertEquals(listOf(1, 1, 1, 0), listOf("一", "가", "𠀀", "́").map(::letters))
    }
}

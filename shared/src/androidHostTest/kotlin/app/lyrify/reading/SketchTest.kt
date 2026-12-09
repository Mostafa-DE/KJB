package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 3.2's `sketch`: 64 MinHash values of folded 5-word shingles, for the "Probably the same" ask. */
class SketchTest {
    private val text = (1..200).joinToString(" ") { "word${it * 7 % 101}x$it" }

    @Test
    fun `the same text gives the same 64 values`() {
        val values = sketch(foldText(text).text)!!
        assertEquals(64, values.size)
        assertEquals(values, sketch(foldText(text).text))
        assertEquals(1.0, likeness(values, values), 0.0)
    }

    @Test
    fun `one word changed in a long text stays above 0_90, and another text is far below`() {
        val changed = text.replace("word14x2 ", "salt ")
        val other = (1..200).joinToString(" ") { "tide${it * 3 % 89}y$it" }

        assertTrue(likeness(sketch(foldText(text).text)!!, sketch(foldText(changed).text)!!) >= 0.90)
        assertTrue(likeness(sketch(foldText(text).text)!!, sketch(foldText(other).text)!!) <= 0.10)
    }

    @Test
    fun `case, marks and punctuation do not change the sketch`() {
        val marked = text.split(' ').joinToString(", ") { it.uppercase() + "́" }
        assertEquals(sketch(foldText(text).text), sketch(foldText(marked).text))
    }

    @Test
    fun `fewer than five words have no sketch`() {
        assertNull(sketch(foldText("Salt Lattice, part one").text))
    }
}

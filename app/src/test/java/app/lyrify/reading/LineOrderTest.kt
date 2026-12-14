package app.lyrify.reading

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 6.4's order on OCR lines, and 6.2 step 4's logical order within a line. */
class LineOrderTest {
    @Test
    fun `two right-to-left columns read the right column top to bottom, then the left, and a line across both ends them`() {
        // Ten rows of two columns with a 60 px gutter (left 2k, right 2k + 1), then a heading across both (20).
        val lines = (0 until 10).flatMap { k ->
            val top = 100.0 + 50 * k
            listOf(doubleArrayOf(100.0, top, 400.0, top + 30), doubleArrayOf(460.0, top, 760.0, top + 30))
        } + listOf(doubleArrayOf(100.0, 600.0, 760.0, 630.0))
        assertEquals((0 until 10).map { 2 * it + 1 } + (0 until 10).map { 2 * it } + 20, Ocr.order(lines, rtl = true))
        assertEquals((0 until 10).map { 2 * it } + (0 until 10).map { 2 * it + 1 } + 20, Ocr.order(lines, rtl = false))
    }

    @Test
    fun `a page of two Arabic columns reads its right column before its left`() {
        val page = Replay("ar2col-r0").page()
        assertEquals(48, page.lines.size)
        val (right, left) = page.lines.take(24) to page.lines.drop(24)
        assertTrue(right.minOf { it.box.left } > left.maxOf { it.box.right })
        assertTrue(right.zipWithNext().all { (a, b) -> a.box.top < b.box.top })
        assertTrue(left.zipWithNext().all { (a, b) -> a.box.top < b.box.top })
    }

    @Test
    fun `an Arabic line starting with PDF keeps PDF first, in its column's direction`() {
        // The recognizer's visual order, left to right: "ملف" drawn right to left, a space, then "PDF" at the line's right end.
        val visual = listOf("ف", "ل", "م", " ", "P", "D", "F").mapIndexed { i, c -> Ocr.Ch(c, 0.9, i * 2, i * 2 + 1) }
        val logical = Ocr.logical(visual, rtl = true)
        assertEquals("PDF ملف", logical.joinToString("") { it.text })
        // Each character keeps its frames: P is still at frames 8 and 9.
        assertEquals(8 to 9, logical.first().let { it.first to it.last })
        val line = Replay("mixed-r0").page().lines.first()
        assertEquals(TextDir.RTL, line.paragraphDir)
        assertEquals(listOf("PDF", "ملف"), line.words.take(2).map { it.text })
        assertEquals(listOf(2, 1), line.words.take(2).map { it.level })
        assertTrue("PDF's box is right of ملف's", line.words[0].box.left > line.words[1].box.right)
    }
}

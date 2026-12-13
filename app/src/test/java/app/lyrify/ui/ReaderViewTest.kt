package app.lyrify.ui

import app.lyrify.reading.TextBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 4.3's Crop margins: the page's box that holds ink, with a small margin. */
class ReaderViewTest {
    @Test
    fun `crop's box holds the ink with a margin and a blank page has none`() {
        val width = 100
        val height = 200
        val page = IntArray(width * height) { WHITE }
        for (y in 40 until 160) for (x in 20 until 70) page[y * width + x] = INK
        assertBox(TextBox(0.18f, 0.18f, 0.72f, 0.82f), inkBounds(page, width, height))
        page[0] = LIGHT
        assertBox(TextBox(0.18f, 0.18f, 0.72f, 0.82f), inkBounds(page, width, height))
        assertNull(inkBounds(IntArray(width * height) { WHITE }, width, height))
    }

    private fun assertBox(expected: TextBox, actual: TextBox?) {
        listOf(expected.left to actual?.left, expected.top to actual?.top, expected.right to actual?.right, expected.bottom to actual?.bottom).forEach { (want, got) -> assertEquals(want, got ?: Float.NaN, 0.0001f) }
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val LIGHT = 0xFFF2F2F2.toInt()
        const val INK = 0xFF202020.toInt()
    }
}

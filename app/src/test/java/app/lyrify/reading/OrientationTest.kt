package app.lyrify.reading

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** 6.2's orientation: a quarter turn by the boxes' shape, then upright against upside down by the recognizers' confidence. */
class OrientationTest {
    @Test
    fun `a page turned a quarter and a page upside down are read upright, with the turn that makes them so`() {
        for (name in listOf("en1-r90", "ar1-r180", "ar2col-r0")) {
            val truth = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/reading/ocr/$name.json")).readText()).jsonObject
            val page = Replay(name).page()
            assertEquals(name, truth["rotation"]!!.jsonPrimitive.int, page.rotation)
            assertEquals(name, truth["lines"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content, page.lines.first().words.joinToString(" ") { it.text })
        }
    }

    @Test
    fun `a box turned with its page comes back to its place for each quarter`() {
        val image = Ocr.Rgb(3, 2, FloatArray(18) { it.toFloat() })
        for (quarter in 0..3) {
            val turned = Ocr.turn(image, quarter)
            assertEquals(if (quarter % 2 == 1) 2 to 3 else 3 to 2, turned.width to turned.height)
            // The stored page's pixel (x 2, y 0) is where the box below lands back.
            val pixel = (0 until turned.width * turned.height).first { i -> turned.data[i * 3] == image.data[2 * 3] }
            val box = doubleArrayOf((pixel % turned.width).toDouble(), (pixel / turned.width).toDouble(), pixel % turned.width + 1.0, pixel / turned.width + 1.0)
            assertArrayEquals("quarter $quarter", doubleArrayOf(2.0, 0.0, 3.0, 1.0), Ocr.unturned(box, quarter, turned.width.toDouble(), turned.height.toDouble()), 1e-9)
        }
    }

    @Test
    fun `the person's Rotate page is read as turned, with no orientation step`() {
        val asked = mutableListOf<Pair<Int, Int>>()
        val nets = object : Ocr.Nets {
            override val chars = listOf(listOf("<blank>", " "), listOf("<blank>", " "))

            override fun detect(x: FloatArray, height: Int, width: Int): FloatArray {
                asked += height to width
                return FloatArray(height * width)
            }

            override fun recognize(which: Int, x: FloatArray, width: Int): Pair<IntArray, FloatArray> = error("no line to read")
        }
        val page = Ocr.page(nets, Ocr.Rgb(1358, 1920, FloatArray(1358 * 1920 * 3) { 255f }), 4, 612f, 792f, quarter = 1)
        assertEquals(listOf(Ocr.detSize(1358, 1920)), asked)
        assertEquals(90, page.rotation)
        assertEquals(PageSource.OCR, page.source)
        assertEquals(emptyList<TextLine>(), page.lines)
    }
}

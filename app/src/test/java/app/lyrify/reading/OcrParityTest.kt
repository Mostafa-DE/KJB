package app.lyrify.reading

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * 6.5: the Kotlin port equals frozen ocr.py on the same page, same text and boxes within 1 px. Each fixture is a
 * lane-made dev page (lyrify-bench scripts/ocr/make_pages.py, the lane's own sentences) read by `ocr.py --record`, which
 * keeps every net output (the map to 1/255, probabilities to 1/65535) and a checksum of every net input; [Replay]
 * gives Ocr.kt those outputs in the same order and fails when an input differs, so the steps around the nets are
 * checked exactly without the 21 MB of models.
 */
class OcrParityTest {
    @Test
    fun `each page reads as ocr_py read it, the same text, directions and rotation, boxes within a pixel`() {
        for (name in Replay.PAGES) {
            val replay = Replay(name)
            val page = replay.page()
            val want = replay.want
            assertEquals(name, want["rotation"]!!.jsonPrimitive.int, page.rotation)
            assertEquals(name, want["confidence"]!!.jsonPrimitive.double, page.confidence!!.toDouble(), 1e-6)
            val lines = want["lines"]!!.jsonArray.map { it.jsonObject }
            assertEquals(name, lines.map { it["dir"]!!.jsonPrimitive.content }, page.lines.map { it.paragraphDir.name })
            for ((line, got) in lines.zip(page.lines)) {
                val words = line["words"]!!.jsonArray.map { it.jsonObject }
                assertEquals(name, words.map { it["text"]!!.jsonPrimitive.content }, got.words.map { it.text })
                assertNear("$name line", line["box"]!!.jsonArray, got.box, replay.width, replay.height)
                for ((word, gotWord) in words.zip(got.words)) {
                    assertNear("$name ${gotWord.text}", word["box"]!!.jsonArray, gotWord.box, replay.width, replay.height)
                    assertEquals(name, word["conf"]!!.jsonPrimitive.double, gotWord.conf!!.toDouble(), 1e-6)
                }
            }
            assertTrue(name, replay.done)
        }
    }

    @Test
    fun `a page with a net input that differs from ocr_py's fails the replay`() {
        val replay = Replay("mixed-r0")
        val image = replay.image
        image.data[0] = 255f - image.data[0]
        val failed = runCatching { Ocr.page(replay, image, 0, 1f, 1f) }.exceptionOrNull()
        assertTrue("$failed", failed is AssertionError)
    }

    @Test
    fun `a run past the line's last frame is not read again, as Arabic marks can sit in the padding there`() {
        // One line, half the recognizer's narrowest input: Arabic letters at frames 0, 30 and 39 of 40, the line's own
        // frames ending near 10 (a scan in the tuning set had this).
        val inputs = mutableListOf<FloatArray>()
        val nets = object : Ocr.Nets {
            override val chars = listOf(listOf("<blank>", "\u0628", " "), listOf("<blank>", "a", " "))

            override fun detect(x: FloatArray, height: Int, width: Int) = FloatArray(height * width) { i ->
                if (i / width in height * 2 / 5 until height * 3 / 5 && i % width in width / 10 until width / 2) 1f else 0f
            }

            override fun recognize(which: Int, x: FloatArray, width: Int): Pair<IntArray, FloatArray> {
                inputs += x
                return IntArray(40) { if (which == 0 && it in listOf(0, 30, 39)) 1 else 0 } to FloatArray(40) { 0.99f }
            }
        }
        val page = Ocr.page(nets, Ocr.Rgb(200, 200, FloatArray(200 * 200 * 3) { 255f }), 0, 1f, 1f)
        assertEquals(1, page.lines.size)
        assertTrue("an input with no pixels of the page", inputs.none { x -> x.all { it == 0f } })
    }

    private fun assertNear(message: String, want: JsonArray, got: TextBox, width: Int, height: Int) {
        val px = listOf(got.left * width, got.top * height, got.right * width, got.bottom * height)
        want.map { it.jsonPrimitive.double }.zip(px).forEach { (w, g) -> assertTrue("$message: $want against $px", abs(w - g) <= 1.0) }
    }
}

/** ocr.py's recorded nets for page [name] of resources/reading/ocr, in the order it called them. */
internal class Replay(val name: String) : Ocr.Nets {
    private val fixture = Json.parseToJsonElement(GZIPInputStream(checkNotNull(javaClass.getResourceAsStream("/reading/ocr/$name.ocr.json.gz"))).reader().readText()).jsonObject
    private val det = fixture["det"]!!.jsonArray.map { it.jsonObject }.toMutableList()
    private val rec = fixture["rec"]!!.jsonArray.map { it.jsonObject }.toMutableList()

    /** Every recorded recognizer call, in order, for the tests that read the calls alone. */
    val calls: List<JsonObject> = rec.toList()

    /** ocr.py's page. */
    val want: JsonObject = fixture["page"]!!.jsonObject
    val image: Ocr.Rgb = ImageIO.read(checkNotNull(javaClass.getResource("/reading/ocr/$name.png"))).let { Ocr.rgb(it.width, it.height, it.getRGB(0, 0, it.width, it.height, null, 0, it.width)) }
    val width: Int get() = image.width
    val height: Int get() = image.height

    /** Whether every recorded call was asked for. */
    val done: Boolean get() = det.isEmpty() && rec.isEmpty()

    override val chars: List<List<String>> = fixture["chars"]!!.jsonArray.map { classes -> classes.jsonArray.map { it.jsonPrimitive.content } }

    fun page(): PageText = Ocr.page(this, image, 0, image.width.toFloat(), image.height.toFloat())

    override fun detect(x: FloatArray, height: Int, width: Int): FloatArray {
        val call = det.removeFirst()
        assertInput(call, listOf(1, 3, height, width), x)
        val map = ImageIO.read(Base64.getDecoder().decode(call["png"]!!.jsonPrimitive.content).inputStream())
        return FloatArray(height * width) { map.raster.getSample(it % width, it / width, 0) / 255f }
    }

    override fun recognize(which: Int, x: FloatArray, width: Int): Pair<IntArray, FloatArray> {
        val call = rec.removeFirst()
        assertEquals(call["which"]!!.jsonPrimitive.int, which)
        assertInput(call, listOf(1, 3, 48, width), x)
        return call["index"]!!.jsonArray.map { it.jsonPrimitive.int }.toIntArray() to call["prob"]!!.jsonArray.map { it.jsonPrimitive.int / 65535f }.toFloatArray()
    }

    private fun assertInput(call: JsonObject, shape: List<Int>, x: FloatArray) {
        assertEquals(call["shape"]!!.jsonArray.map { it.jsonPrimitive.int }, shape)
        val sum = call["sum"]!!.jsonPrimitive.double
        assertEquals("input sum", sum, x.sumOf { it.toDouble() }, 1e-3)
    }

    companion object {
        /** Two Arabic columns, mixed Arabic and Latin lines (the first starts with "PDF"), Latin turned 90 degrees, Arabic upside down. */
        val PAGES = listOf("ar2col-r0", "mixed-r0", "en1-r90", "ar1-r180")
    }
}

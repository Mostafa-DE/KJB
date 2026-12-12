package app.lyrify.reading

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 6.2 steps 4 and 5 against Paddle: every recorded recognizer call of the four dev pages decoded by Ocr.kt and by
 * PaddleX 3.8.0's own CTCLabelDecode (lyrify-bench scripts/ocr/paddle_decode.py, the `.paddle.json` files): Arabic in
 * the logical order of Paddle's pred_reverse, Latin words on the frames Paddle's word boxes use, and Arabic word boxes
 * on their letters after the turn to logical order (Grok P2-6).
 */
class OcrDecodeTest {
    @Test
    fun `an Arabic line's characters come in logical order, as Paddle's pred_reverse gives them`() {
        var checked = 0
        for ((replay, paddle) in calls()) {
            for ((call, want) in replay.calls.zip(paddle)) {
                if (call["which"]!!.jsonPrimitive.int != 0) continue
                val chars = decoded(replay, call)
                // pred_reverse keeps a space beside a Latin run inside that run, so it is compared on Arabic-only lines (the next test).
                if (chars.any { it.text.any { c -> c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' } }) continue
                assertEquals(want, Ocr.logical(chars, rtl = true).joinToString("") { it.text })
                checked++
            }
        }
        assertTrue("$checked", checked >= 100)
    }

    @Test
    fun `a Latin word inside an Arabic line keeps its spaces where pred_reverse moves them`() {
        val replay = Replay("mixed-r0")
        val paddle = expected("mixed-r0")
        val (call, want) = replay.calls.zip(paddle).first { (call, want) -> call["which"]!!.jsonPrimitive.int == 0 && want.startsWith(" PDFملف") }
        assertEquals(" PDFملف جديد وصل اليوم من المكتبة", want)
        assertEquals("PDF ملف جديد وصل اليوم من المكتبة", Ocr.logical(decoded(replay, call), rtl = true).joinToString("") { it.text })
    }

    @Test
    fun `a Latin word lies on the frames Paddle's word boxes give it`() {
        var checked = 0
        for (name in Replay.PAGES) {
            val replay = Replay(name)
            val paddle = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/reading/ocr/$name.paddle.json")).readText()).jsonArray
            for ((call, want) in replay.calls.zip(paddle)) {
                if (call["which"]!!.jsonPrimitive.int != 1) continue
                val groups = want.jsonObject["words"]!!.jsonArray.map { w -> w.jsonArray.let { Triple(it[0].jsonPrimitive.content, it[1].jsonPrimitive.int, it[2].jsonPrimitive.int) } }
                val words = mutableListOf(mutableListOf<Ocr.Ch>())
                decoded(replay, call).forEach { if (it.text == " ") words += mutableListOf<Ocr.Ch>() else words.last() += it }
                for (word in words.filter { w -> w.isNotEmpty() && w.all { it.text.single() in 'A'..'Z' || it.text.single() in 'a'..'z' || it.text.single() in '0'..'9' } }) {
                    // Paddle's word box spans its characters' first frames.
                    val found = Triple(word.joinToString("") { it.text }, word.first().first, word.last().first)
                    assertTrue("$found in $groups", found in groups)
                    checked++
                }
            }
        }
        assertTrue("$checked", checked >= 300)
    }

    @Test
    fun `an Arabic word's box stays on its letters after the turn to logical order`() {
        val replay = Replay("ar2col-r0")
        val truth = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/reading/ocr/ar2col-r0.json")).readText()).jsonObject["lines"]!!.jsonArray
            .flatMap { it.jsonObject["words"]!!.jsonArray }
            .map { word -> word.jsonObject.let { w -> w["text"]!!.jsonPrimitive.content to w["box"]!!.jsonArray.map { it.jsonPrimitive.content.toFloat() } } }
            .map { (text, b) -> text to TextBox(b[0] / replay.width, b[1] / replay.height, b[2] / replay.width, b[3] / replay.height) }
        val words = replay.page().lines.flatMap { it.words }
        // Its centre inside a truth word of the same text (the dev page repeats its sentences); a box left in visual order
        // would sit on its mirror's letters. The size is 6.5's word box IoU, scored in lyrify-bench.
        val on = words.count { word ->
            val x = (word.box.left + word.box.right) / 2
            val y = (word.box.top + word.box.bottom) / 2
            truth.any { (text, box) -> text == word.text && x in box.left..box.right && y in box.top..box.bottom }
        }
        assertTrue("$on of ${words.size}", words.size >= 300 && on >= words.size * 0.98)
    }

    private fun calls() = Replay.PAGES.map { Replay(it) to expected(it) }

    private fun expected(name: String): List<String> =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/reading/ocr/$name.paddle.json")).readText()).jsonArray.map { it.jsonObject["text"]!!.jsonPrimitive.content }

    private fun decoded(replay: Replay, call: kotlinx.serialization.json.JsonObject): List<Ocr.Ch> = Ocr.decode(
        call["index"]!!.jsonArray.map { it.jsonPrimitive.int }.toIntArray(),
        call["prob"]!!.jsonArray.map { it.jsonPrimitive.int / 65535f }.toFloatArray(),
        replay.chars[call["which"]!!.jsonPrimitive.int],
    )
}

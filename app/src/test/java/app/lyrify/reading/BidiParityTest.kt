package app.lyrify.reading

import android.icu.text.Bidi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 2.3's word levels (`bidiLevels` in ReadingText.kt, pure Kotlin so iOS shares it) against `android.icu.text.Bidi` on
 * every fixture line: at each strong letter and digit of a word, and at every character of a word with neither, ICU's
 * level is the word's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BidiParityTest {
    @Test
    fun `word levels match ICU on every fixture line and on neutral words, in both paragraph directions`() {
        val lines = listOf("lines-ar", "lines-en", "lines-col").flatMap { name ->
            checkNotNull(javaClass.getResource("/reading/$name.txt")).readText().lines().filter(String::isNotEmpty)
        } + listOf("سعره 25% فقط", "من 1,500 إلى 2.5 كم", "Wren (وأوك) read 3-4 pages", "الفصل (الأول) [مقدمة]", "رقم ١٢٣ و 45", "سعره 25 % فقط", "العدد 10 - 20 هنا", "الجذر ؆8 و 25؉ و القوة ² هنا")
        var checked = 0
        for (line in lines) {
            for (rtl in listOf(true, false)) {
                val words = line.split(' ')
                val levels = bidiLevels(words.map(::bidiClass), rtl)
                val icu = Bidi(line, if (rtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT)
                var at = 0
                words.forEachIndexed { i, word ->
                    val neutral = bidiClass(word) in listOf(BidiClass.ON, BidiClass.ET, BidiClass.ES, BidiClass.CS)
                    word.forEachIndexed { k, c ->
                        if (neutral || c.isLetterOrDigit()) {
                            assertEquals("$line ($rtl): $word", icu.getLevelAt(at + k).toInt(), levels[i])
                            checked++
                        }
                    }
                    at += word.length + 1
                }
            }
        }
        assertEquals(true, checked > 1_000)
    }

    @Test
    fun `visual order is UAX 9's L2 reversal`() {
        assertEquals(listOf(3, 1, 2, 0), visualOrder(intArrayOf(1, 2, 2, 1)).toList())
        assertEquals(listOf(0, 1, 4, 3, 2, 5), visualOrder(intArrayOf(0, 0, 1, 1, 1, 0)).toList())
        assertEquals(emptyList<Int>(), visualOrder(IntArray(0)).toList())
    }
}

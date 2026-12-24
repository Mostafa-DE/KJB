package app.lyrify

import android.os.SystemClock
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import kotlin.math.abs

/**
 * [normalize]'s four Unicode normal forms, as java.text.Normalizer gave them before it (lyrify-bench handoff/ios/design.md
 * 13, T-A2-2): ligatures, fullwidth and superscript forms, accents both ways, Arabic presentation forms, "ß", Roman
 * numerals and Hangul. The iPhone's actual must give the same. And the iPhone's Latin script table, as the JDK has the
 * script (T-A12-2). And Android's [sinceBootNanos] (I2c-a), on Robolectric's SystemClock, and its [readIfThere].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlatformTest {
    @Test
    fun `each form folds as today`() {
        GOLDENS.forEach { (text, forms) ->
            NormalForm.entries.forEach { form -> assertEquals("$form of $text", forms.getValue(form.name), normalize(text, form)) }
        }
    }

    @Test
    fun `the Latin table holds every code point the JDK calls Latin and no other`() {
        val wrong = (0..0x10FFFF).filter { inLatinScript(it) != (Character.UnicodeScript.of(it) == Character.UnicodeScript.LATIN) }
        assertEquals("the first of ${wrong.size} code points the table gets wrong", emptyList<String>(), wrong.take(20).map { "%X".format(it) })
    }

    @Test
    fun `sinceBootNanos is SystemClock's clock that counts sleep`() {
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(1))
        val android = SystemClock.elapsedRealtimeNanos()
        val awake = SystemClock.uptimeMillis() * 1_000_000
        val shared = sinceBootNanos()
        assertTrue("$shared against $android", abs(shared - android) < 5_000_000)
        assertTrue("$shared against $awake awake", abs(shared - awake - 1_000_000_000) < 5_000_000)
    }

    @Test
    fun `a file whose folder is out of reach is no missing file`() {
        val folder = Files.createTempDirectory("kjb-read").toFile()
        val book = File(folder, "book").apply { writeText("a book") }
        assertTrue(folder.setExecutable(false))
        try {
            assertThrows(IOException::class.java) { readIfThere(book.toOkioPath()) }
        } finally {
            assertTrue(folder.setExecutable(true))
            folder.deleteRecursively()
        }
    }

    private companion object {
        /** Text to its NFC, NFD, NFKC and NFKD forms. */
        val GOLDENS = mapOf(
            "\uFB01" to forms(nfc = "\uFB01", nfd = "\uFB01", nfkc = "fi", nfkd = "fi"),
            "\uFF37" to forms(nfc = "\uFF37", nfd = "\uFF37", nfkc = "W", nfkd = "W"),
            "\u00B2" to forms(nfc = "\u00B2", nfd = "\u00B2", nfkc = "2", nfkd = "2"),
            "\u00E9" to forms(nfc = "\u00E9", nfd = "e\u0301", nfkc = "\u00E9", nfkd = "e\u0301"),
            "e\u0301" to forms(nfc = "\u00E9", nfd = "e\u0301", nfkc = "\u00E9", nfkd = "e\u0301"),
            "\u212B" to forms(nfc = "\u00C5", nfd = "A\u030A", nfkc = "\u00C5", nfkd = "A\u030A"),
            "\uFEFB" to forms(nfc = "\uFEFB", nfd = "\uFEFB", nfkc = "\u0644\u0627", nfkd = "\u0644\u0627"),
            "\u00DF" to forms(nfc = "\u00DF", nfd = "\u00DF", nfkc = "\u00DF", nfkd = "\u00DF"),
            "\u216B" to forms(nfc = "\u216B", nfd = "\u216B", nfkc = "XII", nfkd = "XII"),
            "\uD55C" to forms(nfc = "\uD55C", nfd = "\u1112\u1161\u11AB", nfkc = "\uD55C", nfkd = "\u1112\u1161\u11AB"),
            "\u1E9B\u0323" to forms(nfc = "\u1E9B\u0323", nfd = "\u017F\u0323\u0307", nfkc = "\u1E69", nfkd = "s\u0323\u0307"),
            "Wren & Auk" to forms(nfc = "Wren & Auk", nfd = "Wren & Auk", nfkc = "Wren & Auk", nfkd = "Wren & Auk"),
        )

        fun forms(nfc: String, nfd: String, nfkc: String, nfkd: String) = mapOf("NFC" to nfc, "NFD" to nfd, "NFKC" to nfkc, "NFKD" to nfkd)
    }
}

package app.lyrify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.text.Normalizer

/**
 * The four Unicode normal forms as java.text.Normalizer gives them today (lyrify-bench handoff/ios/design.md 13, T-A2-2),
 * pinned before Platform.kt's `normalize` takes over: ligatures, fullwidth and superscript forms, accents both ways,
 * Arabic presentation forms, "ß", Roman numerals and Hangul. The iPhone's actual must give the same.
 */
class PlatformTest {
    @Test
    fun `each form folds as today`() {
        GOLDENS.forEach { (text, forms) ->
            Normalizer.Form.entries.forEach { form -> assertEquals("$form of $text", forms.getValue(form.name), Normalizer.normalize(text, form)) }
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

package app.lyrify.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Names with other spaces, digits and letters than ASCII's, read alike on every phone: Android's answers, which
 * TrackNamesDeviceTest in :app holds on a device.
 */
class TrackNamesTextTest {
    @Test
    fun `names every phone already read alike stay as they were`() {
        val cleaned = mapOf(
            "Cafe\u0301 Lantern" to "Cafe\u0301 Lantern",
            "紙の灯籠\u3000" to "紙の灯籠",
            "\u0662\u0660\u0663\u0661" to "\u0662\u0660\u0663\u0661",
            "\u0669\u0669 Lanterns" to "\u0669\u0669 Lanterns",
            // Only an ASCII zero says a number joined to the title is a track's.
            "\u0660\u0665-Lantern" to "\u0660\u0665-Lantern",
        )
        assertEquals(cleaned, cleaned.mapValues { (raw, _) -> TrackNames.cleanTitle(raw) })
        assertEquals("paper \u0661", TrackNames.normalize("Ｐaper\u3000\u0661"))
    }
}

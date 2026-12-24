package app.lyrify.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Names with other spaces, digits and letters than ASCII's, read alike on every phone: Android's answers, which
 * TrackNamesDeviceTest in :app holds on a device.
 */
class TrackNamesTextTest {
    @Test
    fun `a title is cleaned across other spaces digits and letters`() {
        val cleaned = mapOf(
            "Paper\u3000Lantern" to "Paper Lantern",
            "Paper\u00a0Lantern\u3000-\u3000Official\u00a0Video" to "Paper Lantern",
            "\u0660\u0664. Paper Lantern" to "Paper Lantern",
            "\u06f0\u06f4 - Paper Lantern" to "Paper Lantern",
            "\u06f7) Paper Lantern" to "Paper Lantern",
            "Paper Lantern (\u0661\u0662\u0668 kbps)" to "Paper Lantern",
            "Paper Lantern @灯籠" to "Paper Lantern",
            "Paper Lantern @قناة_\u0661" to "Paper Lantern",
            "Paper Lantern @Cafe\u0301s" to "Paper Lantern",
            "Paper Lantern (@灯籠)" to "Paper Lantern",
            "灯@home" to "灯@home",
            "Cafe\u0301@home" to "Cafe\u0301@home",
        )
        assertEquals(cleaned, cleaned.mapValues { (raw, _) -> TrackNames.cleanTitle(raw) })
    }

    @Test
    fun `an artist and a title are told apart across other spaces`() {
        assertEquals(TrackQuery("Kit Calloway", "Paper Lantern"), TrackNames.queries(null, "Kit Calloway\u3000—\u3000Paper Lantern", null).first())
        assertEquals("Kit Calloway", TrackNames.cleanArtist("Kit Calloway\u00a0-\u00a0Topic"))
        assertEquals("Paper Lantern", TrackNames.withoutVersionTags("Paper Lantern\u3000-\u3000Live"))
        assertTrue(TrackNames.isInstrumental("Paper Lantern\u3000-\u3000Karaoke"))
        assertEquals("Paper Lantern", TrackNames.withoutFeat("Paper Lantern\u00a0feat.\u00a0Auk"))
        assertEquals("Paper Lantern", TrackNames.withoutFeat("Paper Lantern (\u3000feat.\u3000Auk)"))
    }

    @Test
    fun `a file name is read across other spaces and digits`() {
        assertEquals("Paper Lantern", TrackNames.fileTitle("\u0660\u0664_Paper Lantern.mp3"))
        assertEquals("Paper Lantern", TrackNames.fileTitle("\u06f5-Paper Lantern.mp3"))
        assertEquals("Kit & Auk", TrackNames.fileTitle("Kit\u3000_\u3000Auk.mp3"))
    }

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

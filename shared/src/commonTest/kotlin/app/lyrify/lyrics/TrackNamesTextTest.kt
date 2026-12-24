package app.lyrify.lyrics

import app.lyrify.cutMatches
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

    /** The iPhone's patterns read a character above U+FFFF by its low 16 bits (TrackNamesIosTest), so these are held there most. */
    @Test
    fun `an emoji is no letter and a rare kanji is one`() {
        val cleaned = mapOf(
            "Paper Lantern \uD83E\uDD0D@home" to "Paper Lantern \uD83E\uDD0D",
            "Paper Lantern @home\uD83E\uDD0D" to "Paper Lantern \uD83E\uDD0D",
            "Paper Lantern \uD83E\uDDE1 @kit" to "Paper Lantern \uD83E\uDDE1",
            "Paper Lantern @\uD840\uDC0B" to "Paper Lantern",
            "Paper Lantern (@\uD840\uDC0B)" to "Paper Lantern",
            "Paper Lantern - @\uD840\uDC0B" to "Paper Lantern",
            "05-\uD840\uDC0B" to "\uD840\uDC0B",
            "\uD840\uDC0B\uD83E\uDD0D" to "\uD840\uDC0B\uD83E\uDD0D",
            // England's flag: its letters are format characters.
            "Paper Lantern \uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F" to "Paper Lantern \uD83C\uDFF4",
        )
        assertEquals(cleaned, cleaned.mapValues { (raw, _) -> TrackNames.cleanTitle(raw) })
        val keys = mapOf(
            "Paper Lantern \uD83E\uDDE1" to "paper lantern",
            "\uD83E\uDD23Paper\uD83E\uDD70Lantern\uD83D\uDD25" to "paper lantern",
            // Letters whose low bits are no letter's: a Japanese name's, and two of Gothic's, low as combining marks are.
            "\uD840\uDC0B\u91CE" to "\uD840\uDC0B\u91CE",
            "\uD800\uDF30\uD800\uDF31" to "\uD800\uDF30\uD800\uDF31",
            // Letters drawn bold are the plain ones, on both phones as before.
            "\uD835\uDC0F\uD835\uDC1A\uD835\uDC29\uD835\uDC1E\uD835\uDC2B" to "paper",
        )
        assertEquals(keys, keys.mapValues { (raw, _) -> TrackNames.normalize(raw) })
        assertEquals(null, TrackNames.fileTitle("\uD83E\uDD0D.mp3"))
        assertEquals("\uD840\uDC0B", TrackNames.fileTitle("05-\uD840\uDC0B.mp3"))
        assertEquals(listOf("Paper Lantern"), TrackNames.looseQueries("Paper \uD83E\uDDE1 Lantern", null))
        // The same patterns in a lyrics line: the kanji stays, a hidden tag character goes.
        assertEquals(listOf(LrcLine(1_000, "\uD840\uDC0B \uD83E\uDD0D")), LrcFormat.parseLrclib("[00:01.00]\uD840\uDC0B \uD83E\uDD0D\uDB40\uDC67"))
    }

    @Test
    fun `what takes a match's place is put in as it is written`() {
        val digit = Regex("""\p{Nd}""")
        assertEquals("Lantern \$0", "Lantern 5".cutMatches(digit, "\$0"))
        assertEquals("Lantern \$0 \uD83E\uDD0D", "Lantern 5 \uD83E\uDD0D".cutMatches(digit, "\$0"))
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

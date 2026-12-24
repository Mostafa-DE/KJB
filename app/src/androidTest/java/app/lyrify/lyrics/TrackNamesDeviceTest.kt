package app.lyrify.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Match
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Names with other spaces, digits and letters than ASCII's, as an Android phone reads them. Only a device can say: its
 * patterns are ICU's, whose `\s`, `\d` and `\w` are Unicode's, while the host's JVM has ASCII's. The same names as
 * :shared's TrackNamesTextTest and CardsTest, so a friend's iPhone finds the same song.
 * Left apart, as `\b` differs: a word like "live" with a hidden format character (U+200F) or a rare letter-like sign (a
 * circled letter, a Roman numeral sign) right after it counts on the iPhone alone.
 */
@RunWith(AndroidJUnit4::class)
class TrackNamesDeviceTest {
    @Test
    fun aTitleIsCleanedAcrossOtherSpacesDigitsAndLetters() {
        val cleaned = mapOf(
            "Paper\u3000Lantern" to "Paper Lantern",
            "Paper\u00a0Lantern\u3000-\u3000Official\u00a0Video" to "Paper Lantern",
            "\u0660\u0664. Paper Lantern" to "Paper Lantern",
            "\u06f0\u06f4 - Paper Lantern" to "Paper Lantern",
            "\u06f7) Paper Lantern" to "Paper Lantern",
            "Paper Lantern (\u0661\u0662\u0668 kbps)" to "Paper Lantern",
            "Paper Lantern (\u0661\u0660\u0668\u0660p)" to "Paper Lantern",
            "Paper Lantern @灯籠" to "Paper Lantern",
            "Paper Lantern @قناة_\u0661" to "Paper Lantern",
            "Paper Lantern @Cafe\u0301s" to "Paper Lantern",
            "Paper Lantern (@灯籠)" to "Paper Lantern",
            "灯@home" to "灯@home",
            "Cafe\u0301@home" to "Cafe\u0301@home",
            "Cafe\u0301 Lantern" to "Cafe\u0301 Lantern",
            "紙の灯籠\u3000" to "紙の灯籠",
            "\u0662\u0660\u0663\u0661" to "\u0662\u0660\u0663\u0661",
            "\u0669\u0669 Lanterns" to "\u0669\u0669 Lanterns",
            "\u0660\u0665-Lantern" to "\u0660\u0665-Lantern",
        )
        assertEquals(cleaned, cleaned.mapValues { (raw, _) -> TrackNames.cleanTitle(raw) })
    }

    @Test
    fun aNameIsSplitAndStrippedAcrossOtherSpaces() {
        assertEquals(TrackQuery("Kit Calloway", "Paper Lantern"), TrackNames.queries(null, "Kit Calloway\u3000—\u3000Paper Lantern", null).first())
        assertEquals("Kit Calloway", TrackNames.cleanArtist("Kit Calloway\u00a0-\u00a0Topic"))
        assertEquals("Paper Lantern", TrackNames.withoutVersionTags("Paper Lantern\u3000-\u3000Live"))
        assertTrue(TrackNames.isInstrumental("Paper Lantern\u3000-\u3000Karaoke"))
        assertEquals("Paper Lantern", TrackNames.withoutFeat("Paper Lantern\u00a0feat.\u00a0Auk"))
        assertEquals("Paper Lantern", TrackNames.withoutFeat("Paper Lantern (\u3000feat.\u3000Auk)"))
        assertEquals("paper \u0661", TrackNames.normalize("Ｐaper\u3000\u0661"))
    }

    @Test
    fun aFileNameIsReadAcrossOtherSpacesAndDigits() {
        assertEquals("Paper Lantern", TrackNames.fileTitle("\u0660\u0664_Paper Lantern.mp3"))
        assertEquals("Paper Lantern", TrackNames.fileTitle("\u06f5-Paper Lantern.mp3"))
        assertEquals("Kit & Auk", TrackNames.fileTitle("Kit\u3000_\u3000Auk.mp3"))
    }

    @Test
    fun aFriendsSongIsFoundAcrossOtherSpacesAndDigits() {
        assertEquals("Paper Lantern \u0662\u0660\u0661\u0665 Remastered", found("Paper Lantern \u0662\u0660\u0661\u0665 Remastered", "Paper Lantern"))
        assertEquals("Paper Lantern", found("Paper Lantern", "Paper Lantern Remastered \u06f2\u06f0\u06f1\u06f5"))
        assertEquals("Paper Lantern - Live", found("Paper Lantern - Live", "Paper Lantern\u3000-\u3000Live\u3000- Remastered 2015"))
    }

    /** The title of the one song here, titled [file], when a friend's song titled [card] plays it without asking. */
    private fun found(file: String, card: String): String? {
        val song = Song(
            ref = SongRef("/storage/emulated/0/Music/01.mp3"), title = file, artist = "Kit Calloway", album = "Harbour Glass", albumArtist = null,
            durationMs = 201_000, track = null, disc = null, year = null, genre = null, folder = "Music/", addedAt = null, modifiedAt = null,
            sizeBytes = 4_000_000, mimeType = "audio/mpeg",
        )
        return (CardMatcher(listOf(song)).match(CardSong(card, "Kit Calloway", "Harbour Glass", 201_000)) as? Match.Found)?.song?.title
    }
}

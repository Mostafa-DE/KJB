package app.lyrify.lyrics

import app.lyrify.cutMatches
import app.lyrify.library.ArtistSplitter
import app.lyrify.regexText
import app.lyrify.settings.ArtistSplit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackNamesIosTest {
    /** Not in TrackNamesTextTest: the host's `\b` sees no word in Arabic digits, the iPhone's and Android's do. */
    @Test
    fun aVideosHeightInArabicDigitsIsNoPartOfTheTitle() {
        assertEquals("Paper Lantern", TrackNames.cleanTitle("Paper Lantern (\u0661\u0660\u0668\u0660p)"))
    }

    /** Not in TrackNamesTextTest either: the host's patterns look back at half of a rare kanji, the iPhone's and Android's at all of it. */
    @Test
    fun aRareKanjiBeforeAMarkIsALetter() {
        assertEquals("\uD840\uDC0B@home", TrackNames.cleanTitle("\uD840\uDC0B@home"))
        assertEquals(listOf("\uD840\uDC0Bfeat. Auk"), ArtistSplitter(ArtistSplit()).names("\uD840\uDC0Bfeat. Auk"))
    }

    /** Not in TrackNamesTextTest: the host's `\b` takes no kanji for a letter, the iPhone's and Android's do. */
    @Test
    fun aWordWithARareKanjiAtItsEdgeNamesNoVersion() {
        assertEquals("Paper Lantern - Live\uD840\uDC0B", TrackNames.withoutVersionTags("Paper Lantern - Live\uD840\uDC0B"))
        assertEquals("Paper Lantern", TrackNames.withoutVersionTags("Paper Lantern (Instrumental\uD840\uDC0B)"))
        assertEquals("Paper Lantern", TrackNames.withoutVersionTags("Paper Lantern - Live Karaoke\uD840\uDC0B"))
        assertFalse(TrackNames.isInstrumental("Paper Lantern (Instrumental\uD840\uDC0B)"))
        assertFalse(TrackNames.isInstrumental("Paper Lantern (\uD840\uDC0BInstrumental)"))
    }

    @Test
    fun whatStandsForARareLetterIsLettersAlone() {
        assertTrue(Regex("""[\uA000-\uA43F]{8}""").matches(regexText("\uD840\uDC00\uD800\uDF30\uD87E\uDE1D\uD81C\uDC00")))
        assertTrue(CharRange('\uA000', '\uA43F').all { Regex("""\p{L}""").matches(it.toString()) && it.isLetter() })
    }

    /** Why [regexText] is there: once this fails, Kotlin's own patterns read them right and it can go. */
    @Test
    fun kotlinsPatternsReadAnEmojiAsALetterAndARareKanjiAsNone() {
        val handle = Regex("""(?<!\p{L})@[\p{L}.]+""")
        val names = listOf("Lantern \uD83E\uDD0D@home", "Lantern @home\uD83E\uDD0D", "\uD840\uDC0B@home")
        assertEquals(listOf("Lantern \uD83E\uDD0D@home", "Lantern ", "\uD840\uDC0B"), names.map { it.replace(handle, "") })
        assertEquals(listOf("Lantern \uD83E\uDD0D", "Lantern \uD83E\uDD0D", "\uD840\uDC0B@home"), names.map { it.cutMatches(handle) })
    }
}

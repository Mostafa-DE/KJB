package app.lyrify.lyrics

import app.lyrify.cut
import app.lyrify.library.ArtistSplitter
import app.lyrify.regexText
import app.lyrify.settings.ArtistSplit
import kotlin.test.Test
import kotlin.test.assertEquals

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

    /** Why [regexText] is there: once this fails, Kotlin's own patterns read them right and it can go. */
    @Test
    fun kotlinsPatternsReadAnEmojiAsALetterAndARareKanjiAsNone() {
        val handle = Regex("""(?<!\p{L})@[\p{L}.]+""")
        val names = listOf("Lantern \uD83E\uDD0D@home", "Lantern @home\uD83E\uDD0D", "\uD840\uDC0B@home")
        assertEquals(listOf("Lantern \uD83E\uDD0D@home", "Lantern ", "\uD840\uDC0B"), names.map { it.replace(handle, "") })
        assertEquals(listOf("Lantern \uD83E\uDD0D", "Lantern \uD83E\uDD0D", "\uD840\uDC0B@home"), names.map { it.cut(handle) })
    }
}

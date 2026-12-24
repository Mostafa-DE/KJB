package app.lyrify.library

import app.lyrify.settings.ArtistSplit
import kotlin.test.Test
import kotlin.test.assertEquals

/** Artist tags with characters above U+FFFF, split alike on both phones ([app.lyrify.regexText]); :app's ArtistSplitterTest has the rest. */
class ArtistSplitterTextTest {
    @Test
    fun `an emoji beside a word separator is no letter`() {
        val splitter = ArtistSplitter(ArtistSplit())
        assertEquals(listOf("Wren \uD83E\uDD0D", "Auk"), splitter.names("Wren \uD83E\uDD0Dfeat. Auk"))
        assertEquals(listOf("Wren", "\uD83E\uDD0D Auk"), splitter.names("Wren ft\uD83E\uDD0D Auk"))
        assertEquals(listOf("Wren ft\uD840\uDC0B Auk"), splitter.names("Wren ft\uD840\uDC0B Auk"))
    }

    @Test
    fun `an emoji or a rare kanji in the rules is that one alone`() {
        val splitter = ArtistSplitter(ArtistSplit(separators = listOf("/", "\uD83E\uDD0D"), exceptions = listOf("\uD840\uDC0B/Kit")))
        assertEquals(listOf("Wren", "Auk"), splitter.names("Wren \uD83E\uDD0D Auk"))
        assertEquals(listOf("Wren \uD83E\uDDE1 Auk"), splitter.names("Wren \uD83E\uDDE1 Auk"))
        assertEquals(listOf("\uD840\uDC0B/Kit", "Rook"), splitter.names("\uD840\uDC0B/Kit/Rook"))
        assertEquals(listOf("\uD840\uDC0C", "Kit"), splitter.names("\uD840\uDC0C/Kit"))
    }
}

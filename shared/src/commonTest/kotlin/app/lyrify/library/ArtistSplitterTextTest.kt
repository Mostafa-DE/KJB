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

    @Test
    fun `a rule never takes a rare character for others or cuts it in half`() {
        fun names(separator: String, tag: String, exceptions: List<String> = emptyList()) = ArtistSplitter(ArtistSplit(separators = listOf(separator), exceptions = exceptions)).names(tag)
        assertEquals(listOf("Wren\uD840\uDC00Auk"), names("\u4E00", "Wren\uD840\uDC00Auk"))
        assertEquals(listOf("Wren \uD840\uDC00 Auk"), names("\u4E80\u4E00", "Wren \uD840\uDC00 Auk"))
        // The iPhone's halves for this heart are private characters: U+E07E and U+E10D.
        assertEquals(listOf("Wren\uD83E\uDD0DAuk"), names("\uE10D", "Wren\uD83E\uDD0DAuk"))
        assertEquals(listOf("Wren\uD83E\uDD0D", "Auk"), names(";", "Wren\uD83E\uDD0D;Auk", exceptions = listOf("\uE10D;")))
    }

    @Test
    fun `a match from or to the middle of a pair halves it`() {
        val tag = "Wren\uD840\uDC00Auk\uD840"
        assertEquals(listOf(true, true, true, true), listOf(4..4, 5..5, 3..4, 5..6).map { halvesPair(tag, it) })
        assertEquals(listOf(false, false, false, false, false), listOf(0..0, 4..5, 3..6, 6..7, 9..9).map { halvesPair(tag, it) })
        assertEquals(listOf(true, true, false, false), listOf(0..0, 1..1, 0..1, 2..2).map { halvesPair("\uD840\uDC00Auk", it) })
    }
}

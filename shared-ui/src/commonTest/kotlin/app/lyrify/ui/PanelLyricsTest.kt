package app.lyrify.ui

import app.lyrify.lyrics.LrcLine
import app.lyrify.lyrics.TagLyrics
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The lyrics of a song read from its own files alone, as the iPhone reads them. Made-up lines only. */
class PanelLyricsTest {
    private val path = "Music/Wren - Paper Lantern.mp3"
    private val synced = TagLyrics.Synced("[00:01.00]Paper lanterns rise\n[00:04.50]Over the harbour glass\n")
    private val timed = PanelLyrics.Synced(listOf(LrcLine(1_000, "Paper lanterns rise"), LrcLine(4_500, "Over the harbour glass")))

    @Test
    fun `the lrc comes first and its song's tags are not read`() = runTest {
        assertEquals(PanelLyrics.Synced(listOf(LrcLine(1_000, "Lit"))), fileLyrics(path, book = false, lrc = { "[00:01.00]Lit" }, tags = { error("not read") }))
        assertEquals(PanelLyrics.Plain(listOf("Lit")), fileLyrics(path, book = false, lrc = { "Lit" }, tags = { error("not read") }))
    }

    @Test
    fun `without lyrics in an lrc the song's own tags are shown timed or plain`() = runTest {
        listOf(null, " \n").forEach { lrc ->
            assertEquals(timed, fileLyrics(path, book = false, lrc = { lrc }, tags = { synced }), "lrc: $lrc")
            assertEquals(PanelLyrics.Plain(listOf("Paper lanterns rise", "Over the harbour glass")), fileLyrics(path, book = false, lrc = { lrc }, tags = { TagLyrics.Plain("Paper lanterns rise\n\nOver the harbour glass") }), "lrc: $lrc")
        }
    }

    @Test
    fun `an lrc of time stamps with no words is no lyrics so the song's own tags are shown`() = runTest {
        val stamps = "[ar:Wren]\n[00:01.00]\n[00:04.50][00:06.00] \n"
        assertEquals(timed, fileLyrics(path, book = false, lrc = { stamps }, tags = { synced }))
        assertEquals(PanelLyrics.None, fileLyrics(path, book = false, lrc = { stamps }, tags = { null }))
        assertEquals(PanelLyrics.Plain(listOf("[00:01.00]", "Lit")), fileLyrics(path, book = false, lrc = { "[00:01.00]\nLit" }, tags = { error("not read") }))
    }

    @Test
    fun `a song without lyrics has none and is never still finding them`() = runTest {
        assertEquals(PanelLyrics.None, fileLyrics(path, book = false, lrc = { null }, tags = { null }))
        assertEquals(PanelLyrics.None, fileLyrics(path, book = false, lrc = { null }, tags = { TagLyrics.Plain(" \n") }))
    }

    @Test
    fun `nothing is read for a book or before it is known to be none`() = runTest {
        assertEquals(PanelLyrics.Book, fileLyrics(path, book = true, lrc = { error("not read") }, tags = { error("not read") }))
        assertNull(fileLyrics(path, book = null, lrc = { error("not read") }, tags = { error("not read") }))
    }
}

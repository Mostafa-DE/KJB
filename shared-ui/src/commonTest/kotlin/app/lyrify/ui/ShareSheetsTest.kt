package app.lyrify.ui

import app.lyrify.data.LedgerEntry
import app.lyrify.data.LyricsStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What of a song's lyrics can be shared and its words as text, on the iPhone too (u-plan.md U3f, moved from ShareTest). Made-up names and lines only. */
class ShareSheetsTest {
    private fun entry(status: LyricsStatus, lrclibId: Long? = null) =
        LedgerEntry(path = "/storage/emulated/0/Music/Harbour Glass/01 Paper Lantern.mp3", title = "Paper Lantern", durationMs = 200_000, status = status, lrclibId = lrclibId, updatedAt = 1)

    // Which lyrics a song can share

    @Test
    fun syncedLyricsGoAsTextOrAsTheFilePlainOnesAsTextOnly() {
        val synced = "[00:01.000]First made-up line\n[00:04.000]Second made-up line\n"
        assertEquals(LyricsShare.SYNCED, lyricsShare(synced, entry(LyricsStatus.SYNCED)))
        // A file KJB has not looked up yet counts as well.
        assertEquals(LyricsShare.SYNCED, lyricsShare(synced, null))
        assertEquals(LyricsShare.PLAIN, lyricsShare("First made-up line\nSecond made-up line\n", entry(LyricsStatus.EXISTING_PLAIN)))
        // LRCLIB's plain lyrics, which the player shows without a file.
        assertEquals(LyricsShare.PLAIN, lyricsShare(null, entry(LyricsStatus.PLAIN_ONLY, lrclibId = 42)))
        // The song's own, in its file's tags.
        assertEquals(LyricsShare.PLAIN, lyricsShare(null, entry(LyricsStatus.PLAIN_ONLY).copy(plainInTags = true)))
    }

    @Test
    fun aSongWithoutLyricsHasNothingToShare() {
        assertNull(lyricsShare(null, null))
        assertNull(lyricsShare(null, entry(LyricsStatus.NOT_FOUND)))
        assertNull(lyricsShare(null, entry(LyricsStatus.INSTRUMENTAL)))
        assertNull(lyricsShare(null, entry(LyricsStatus.PLAIN_ONLY)))
        // Header tags only, or only times without words.
        assertNull(lyricsShare("[ar:Harbour Glass]\n[ti:Paper Lantern]\n", entry(LyricsStatus.EXISTING)))
        assertNull(lyricsShare("[00:01.00]\n[00:05.00]\n", null))
    }

    // The words as text

    @Test
    fun theTextStartsWithTheTitleAndTheArtistThenTheWordsWithoutTimes() {
        val lrc = "[00:01.000]First made-up line\n[00:04.500]Second made-up line\n"
        assertEquals("Paper Lantern · Harbour Glass\n\nFirst made-up line\nSecond made-up line", lyricsText("Paper Lantern", "Harbour Glass", lrc))
    }

    @Test
    fun withoutAnArtistTheHeadIsTheTitleAlone() {
        assertEquals("Paper Lantern\n\nFirst made-up line", lyricsText("Paper Lantern", null, "[00:01.00]First made-up line"))
        assertEquals("Paper Lantern\n\nFirst made-up line", lyricsText("Paper Lantern", " ", "[00:01.00]First made-up line"))
    }

    @Test
    fun enhancedWordTimesGoAndTheWordsStay() {
        val lrc = "[00:01.00]<00:01.00>Lantern <00:01.50>light <00:02.10>on\n[00:03.00] <00:03.00> over <00:03.40> the <00:03.90> water <00:04.50>\n"
        assertEquals("Paper Lantern\n\nLantern light on\nover the water", lyricsText("Paper Lantern", null, lrc))
    }

    @Test
    fun headerTagsAndTheOffsetGoAndALineSungTwiceShowsTwiceInTimeOrder() {
        val lrc = "[ar:Harbour Glass]\n[ti:Paper Lantern]\n[offset:+200]\n[00:05.00][00:20.00]Chorus made-up line\n[00:10.00]Verse made-up line\n"
        assertEquals("Paper Lantern\n\nChorus made-up line\nVerse made-up line\nChorus made-up line", lyricsText("Paper Lantern", null, lrc))
    }

    @Test
    fun aBreakBetweenVersesStaysOneBlankLineWithNoneAtTheEnds() {
        val lrc = "[00:01.00]\n[00:02.00]First verse line\n[00:03.00]\n[00:03.50]\n[00:04.00]Second verse line\n[00:05.00]\n"
        assertEquals("Paper Lantern\n\nFirst verse line\n\nSecond verse line", lyricsText("Paper Lantern", null, lrc))
    }

    @Test
    fun plainLyricsKeepTheirLinesAndOneBlankLineBetweenVerses() {
        val plain = "\uFEFF[ar:Harbour Glass]\r\nFirst made-up line\r\nSecond made-up line\r\n\r\n\r\nThird made-up line\r\n"
        assertEquals("Paper Lantern\n\nFirst made-up line\nSecond made-up line\n\nThird made-up line", lyricsText("Paper Lantern", null, plain))
    }
}

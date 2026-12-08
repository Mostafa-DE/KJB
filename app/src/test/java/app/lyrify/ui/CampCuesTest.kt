package app.lyrify.ui

import androidx.compose.ui.graphics.Color
import app.lyrify.huddle.CampCue
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Message
import app.lyrify.huddle.SongFile
import app.lyrify.library.SongRef
import app.lyrify.lyrics.LrcLine
import app.lyrify.huddle.Messages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CampCuesTest {
    private val bridge = CampCue("cue-bridge", "h-lantern", 90_000, 104_000)
    private val drop = CampCue("cue-drop", "h-lantern", 110_000, 120_000)
    private val cues = listOf(bridge, drop)

    @Test
    fun `a cue shows 10 seconds before it plays, then while it plays`() {
        assertNull(cueAt(cues, 79_000, emptySet()))
        assertEquals(CueAt(bridge, CueStage.SOON), cueAt(cues, 80_000, emptySet()))
        assertEquals(CueAt(bridge, CueStage.NOW), cueAt(cues, 90_000, emptySet()))
        assertEquals("the next, once this one ends", CueAt(drop, CueStage.SOON), cueAt(cues, 104_000, emptySet()))
        assertNull(cueAt(cues, 120_000, emptySet()))
    }

    @Test
    fun `a seek into a cue's last 2 seconds shows no Now that flashes and goes, unless it was showing already`() {
        assertEquals(CueAt(drop, CueStage.SOON), cueAt(cues, 103_000, emptySet()))
        assertEquals(CueAt(bridge, CueStage.NOW), cueAt(cues, 103_000, setOf(bridge.id)))
        assertNull(cueAt(listOf(drop), 119_000, emptySet()))
        // A 2 s cue at the song's start still shows Now as the first tick reads it.
        val opening = CampCue("cue-open", "h-lantern", 0, 2_000)
        assertEquals(CueAt(opening, CueStage.NOW), cueAt(listOf(opening), 250, emptySet()))
    }

    @Test
    fun `a part within one line has that line, and a line's translation at its time goes with it`() {
        val lines = listOf(LrcLine(10_000, "first"), LrcLine(10_000, "premier"), LrcLine(18_000, "third"))
        assertEquals(listOf(0, 1), cueLines(lines, 12_000, 16_000))
        assertEquals(listOf("first", "premier"), cueWords(lines, 12_000, 16_000))
        assertEquals(listOf(2), cueLines(lines, 17_000, 20_000))
        assertEquals("before the first line, none", emptyList<Int>(), cueLines(lines, 2_000, 5_000))
    }

    @Test
    fun `a line's group is it and its translations, none before the first line`() {
        val lines = listOf(LrcLine(10_000, "first"), LrcLine(10_000, "premier"), LrcLine(18_000, "third"))
        assertEquals(listOf(0, 1), lineGroup(lines, lineAt(lines, 10_000)))
        assertEquals(emptyList<Int>(), lineGroup(lines, -1))
    }

    @Test
    fun `a flash from a copy timed a little early or late lights the line it meant, not the one before`() {
        val lines = listOf(LrcLine(10_000, "first"), LrcLine(10_000, "premier"), LrcLine(18_000, "third"))
        assertEquals(2, flashLine(lines, 17_800))
        assertEquals(listOf(0, 1), lineGroup(lines, flashLine(lines, 10_300)))
        assertEquals("far from any, the line sung then", 1, flashLine(lines, 15_000))
    }

    @Test
    fun `two cues within one line, the earlier keeps it, its band lit only while that cue plays`() {
        val lines = listOf(LrcLine(10_000, "first"), LrcLine(10_000, "premier"), LrcLine(18_000, "third"))
        val sam = CueFace("Sam", Color.Red, null, you = false)
        val ava = CueFace("Ava", Color.Blue, null, you = false)
        val both = SongCues("h", 30_000, listOf(CampCue("c1", "h", 12_000, 14_000, by = "s"), CampCue("c2", "h", 15_000, 17_000, by = "a")), mapOf("s" to sam, "a" to ava), cueing = true, hosting = false, self = null)
        val bands = lineBands(lines, both, playing = "c1")
        assertEquals(sam, bands[0]?.tag)
        assertEquals(listOf(Color.Red, Color.Red), listOf(bands[0]?.color, bands[1]?.color))
        assertEquals(true, bands[0]?.on)
        assertEquals("Ava's playing: Sam's band not lit", false, lineBands(lines, both, playing = "c2")[0]?.on)
        assertEquals(false, lineBands(lines, both, playing = null)[0]?.on)
    }

    @Test
    fun `a handle snaps to a lyric line within half a second`() {
        val lines = listOf(LrcLine(10_000, "first"), LrcLine(14_000, " "), LrcLine(18_000, "third"))
        assertEquals(10_000L, cueSnap(lines, 10_400))
        assertNull(cueSnap(lines, 11_500))
        assertEquals(10_000L, cueSnap(lines, 11_500, within = 2_000))
        assertNull(cueSnap(lines, 7_000))
        // River Bend: lines 3.2 s apart leave 0:03 between them.
        assertNull(cueSnap(listOf(LrcLine(1_500, "a"), LrcLine(4_700, "b")), 3_000))
    }

    @Test
    fun `a part's words leave blank lines out, and the line sung is the last started`() {
        val lines = listOf(LrcLine(10_000, "first"), LrcLine(14_000, " "), LrcLine(18_000, "third"))
        assertEquals(listOf("first"), cueWords(lines, 10_000, 18_000))
        assertEquals(1, lineAt(lines, 15_000))
        assertEquals(-1, lineAt(lines, 5_000))
    }

    @Test
    fun `a line ends where the next begins, else at the song's end, else 5 seconds on`() {
        val lines = listOf(LrcLine(10_000, "first"), LrcLine(14_000, " "), LrcLine(18_000, "third"))
        assertEquals(14_000L, lineEnd(lines, 0, 200_000))
        assertEquals(200_000L, lineEnd(lines, 2, 200_000))
        assertEquals(23_000L, lineEnd(lines, 2, 0))
    }

    @Test
    fun `a cue carries its first two lines, within the lines a cue holds`() {
        assertEquals("a / b…", cueLinesText(listOf("a", "b", "c")))
        assertEquals("a", cueLinesText(listOf("a")))
        assertNull(cueLinesText(emptyList()))
        assertEquals(Messages.CUE_LINES_MAX, cueLinesText(listOf("x".repeat(100), "y".repeat(100)))!!.length)
    }

    @Test
    fun `Highlight for everyone asks from the first line selected to the end of the last`() {
        val lines = listOf(LrcLine(10_000, "first"), LrcLine(14_000, "second"), LrcLine(18_000, "third"))
        val ask = cueAskOfLines(lines, 0, 1, 200_000)!!
        assertEquals(listOf(10_000L, 18_000L, true), listOf(ask.startMs, ask.endMs, ask.ofLines))
        assertEquals("past the last line: to its end", 200_000L, cueAskOfLines(lines, 2, 9, 200_000)!!.endMs)
        assertNull(cueAskOfLines(lines, 5, 6, 200_000))
    }

    @Test
    fun `a cue from the menu starts where the song is, else at the first room after it, else from the start`() {
        val next = CampCue("cue-next", "h-lantern", 104_000, 108_000)
        val tight = CampCue("cue-tight", "h-lantern", 106_000, 108_000)
        assertEquals(80_000, cueFrom(listOf(bridge, drop), 80_000, 200_000))
        assertEquals(104_000, cueFrom(listOf(bridge, drop), 95_000, 200_000))
        // Back to back, then the 2 s before the drop: room enough.
        assertEquals(108_000, cueFrom(listOf(bridge, next, drop), 95_000, 200_000))
        // A gap under 2 s is no room: past it.
        assertEquals(120_000, cueFrom(listOf(bridge, CampCue("cue-gap", "h-lantern", 105_000, 108_500), drop), 95_000, 200_000))
        assertEquals(108_000, cueFrom(listOf(tight, drop), 105_000, 0))
        // No room to the song's end: from its start.
        assertEquals(0, cueFrom(listOf(bridge, drop), 112_000, 121_000))
        // No room at all: where it is.
        assertEquals(5_000, cueFrom(listOf(CampCue("cue-all", "h-lantern", 0, 60_000)), 5_000, 61_000))
        assertEquals(0, cueFrom(emptyList(), -5, 0))
    }

    @Test
    fun `a tap opens the face nearest it within reach, and none past it, so the bar under a cue's start still seeks`() {
        // A bar 1,000 px wide for a 200 s song: the bridge's face at 450 px, the drop's at 550 px.
        assertEquals(bridge, cueFaceAt(cues, 200_000, 1_000f, 455f, 20f))
        assertEquals(drop, cueFaceAt(cues, 200_000, 1_000f, 540f, 20f))
        assertNull(cueFaceAt(cues, 200_000, 1_000f, 500f, 20f))
    }

    @Test
    fun `a handle dragged past another's cue takes the part to the room there, else stops at that cue`() {
        val hash = "h-lantern"
        val part = CuePart(40_000, 55_000, 0L..90_000L, null)
        // Past the drop, into the room after it: the part moves there, as long as it was.
        assertEquals(CuePart(150_000, 165_000, 120_000L..200_000L, null), cueMove(part, start = true, 150_000, cues, 200_000))
        // B into the 6 s between the bridge and the drop: the part fits there.
        assertEquals(CuePart(104_000, 107_000, 104_000L..110_000L, null), cueMove(part, start = false, 107_000, cues, 200_000))
        // Onto the bridge itself: B stops at its edge, and says so.
        assertEquals(CuePart(40_000, 90_000, 0L..90_000L, bridge), cueMove(part, start = false, 100_000, cues, 200_000))
        // A on a cue: it stays in its room, short of B.
        assertEquals(CuePart(53_000, 55_000, 0L..90_000L, null), cueMove(part, start = true, 115_000, cues, 200_000))
        // A gap under 2 s is no room to move to.
        val tight = listOf(bridge, CampCue("cue-tight", hash, 105_000, 120_000))
        assertEquals(CuePart(53_000, 55_000, 0L..90_000L, null), cueMove(part, start = true, 104_500, tight, 200_000))
    }

    @Test
    fun `a tap on the sheet's bar moves the whole part there, not onto another's cue`() {
        val hash = "h-lantern"
        val part = CuePart(40_000, 55_000, 0L..90_000L, null)
        assertEquals(CuePart(150_000, 165_000, 120_000L..200_000L, null), cuePlace(part, 150_000, cues, 200_000))
        // Trimmed to the room: the bridge starts at 90 s.
        assertEquals(CuePart(80_000, 90_000, 0L..90_000L, null), cuePlace(part, 80_000, cues, 200_000))
        // Near the room's end, A comes back to leave 2 s.
        assertEquals(CuePart(88_000, 90_000, 0L..90_000L, null), cuePlace(part, 89_000, cues, 200_000))
        assertEquals(part, cuePlace(part, 95_000, cues, 200_000))
        assertEquals(part, cuePlace(part, 104_500, listOf(bridge, CampCue("cue-tight", hash, 105_000, 120_000)), 200_000))
    }

    @Test
    fun `the sheet's part starts where asked, on a line near it, its B on a line about 15 s on, in the room there`() {
        val hash = "h-river"
        val wren = CampCue("cue-wren", hash, 11_000, 19_000)
        val lines = listOf(LrcLine(1_500, "a"), LrcLine(4_700, "b"), LrcLine(16_500, "c"), LrcLine(35_500, "d"))
        // Between lines: A stays put; B stops at Wren's cue.
        assertEquals(CuePart(3_000, 11_000, 0L..11_000L, null), cueStart(3_000, null, lines, listOf(wren), 40_000))
        assertEquals(CuePart(1_500, 11_000, 0L..11_000L, null), cueStart(1_800, null, lines, listOf(wren), 40_000))
        // B on the line half a second past 15 s on.
        assertEquals(CuePart(19_000, 35_500, 19_000L..40_000L, null), cueStart(19_000, null, lines, listOf(wren), 40_000))
        assertEquals(CuePart(20_000, 26_000, 19_000L..40_000L, null), cueStart(20_000, 26_000, lines, listOf(wren), 40_000))
        assertNull(cueStart(12_000, null, lines, listOf(wren), 40_000))
        assertNull("a song under 2 s", cueStart(0, null, emptyList(), emptyList(), 1_500))
    }

    @Test
    fun `a nudge moves its own end a second, within its room and the part's 2 to 60 s`() {
        val hash = "h-river"
        val wren = CampCue("cue-wren", hash, 11_000, 19_000)
        val part = CuePart(1_500, 9_000, 0L..11_000L, null)
        assertEquals(CuePart(2_500, 9_000, 0L..11_000L, null), cueNudge(part, start = true, 2_500, listOf(wren), 40_000))
        assertEquals(CuePart(1_500, 10_000, 0L..11_000L, null), cueNudge(part, start = false, 10_000, listOf(wren), 40_000))
        // At 2 s long, A goes no later, and B no earlier.
        val short = CuePart(5_000, 7_000, 0L..11_000L, null)
        assertNull(cueNudge(short, start = true, 6_000, listOf(wren), 40_000))
        assertNull(cueNudge(short, start = false, 6_000, listOf(wren), 40_000))
        // A at the song's start goes no earlier.
        assertNull(cueNudge(part.copy(a = 0), start = true, -1_000, listOf(wren), 40_000))
    }

    @Test
    fun `a nudge stops at another's cue and says so, then goes no further, never jumping past it`() {
        val hash = "h-river"
        val wren = CampCue("cue-wren", hash, 11_000, 19_000)
        val part = CuePart(1_500, 10_500, 0L..11_000L, null)
        // B a second on, past Wren's start: it stops there, and says whose cue it stopped at.
        val stopped = cueNudge(part, start = false, 11_500, listOf(wren), 40_000)
        assertEquals(CuePart(1_500, 11_000, 0L..11_000L, wren), stopped)
        // Again: nothing moves, so no nudge.
        assertNull(cueNudge(stopped!!, start = false, 12_000, listOf(wren), 40_000))
        // Far past Wren's cue into the room after it, where a drag would take the whole part: a nudge does not.
        assertNull(cueNudge(part, start = false, 25_000, listOf(wren), 40_000))
        assertEquals(CuePart(19_000, 28_000, 19_000L..40_000L, null), cueMove(part, start = false, 28_000, listOf(wren), 40_000))
    }

    @Test
    fun `the part picked stays as the Camp's cues change, and moves on if a cue takes it`() {
        val hash = "h-river"
        val wren = CampCue("cue-wren", hash, 11_000, 19_000)
        val part = CuePart(3_000, 9_000, 0L..11_000L, null)
        assertEquals(part.copy(room = 0L..40_000L), cueKeep(part, emptyList(), 40_000))
        assertEquals(part.copy(room = 2_000L..11_000L), cueKeep(part, listOf(wren, CampCue("cue-rook", hash, 0, 2_000)), 40_000))
        // Juniper took 5 to 7 s: the part ends where theirs starts.
        assertEquals(CuePart(3_000, 5_000, 0L..5_000L, null), cueKeep(part, listOf(wren, CampCue("cue-jun", hash, 5_000, 7_000)), 40_000))
        // Juniper took 2 to 7 s, A with it: the part goes on to the room after theirs, as long as fits.
        assertEquals(CuePart(7_000, 11_000, 7_000L..11_000L, null), cueKeep(part, listOf(wren, CampCue("cue-jun", hash, 2_000, 7_000)), 40_000))
        assertNull(cueKeep(part, listOf(CampCue("cue-all", hash, 0, 40_000)), 40_000))
    }

    private val song = CardSong("Paper Lantern", "Kit Calloway", null, 200_000)
    private fun row(fileId: String, hash: String, saved: String?) =
        IncomingFile(fileId, null, song, SongFile(hash, "mp3", fileId, "h", 1, 1, 0), FileStage.SAVED, saved = saved)

    @Test
    fun `a sent file is the hash it was sent as, and a saved path every row saved there`() {
        val rows = mapOf("f1" to row("f1", "h-a", "/music/a.mp3"), "f2" to row("f2", "h-b", "/music/a.mp3"), "f3" to row("f3", "h-c", null))
        assertEquals(setOf("h-c"), cueSentHashes("kjbfile://f3", rows, emptyMap()))
        assertEquals(setOf("h-s"), cueSentHashes("kjbfile://f9", rows, mapOf("f9" to "h-s")))
        // One deleted and its name used again: both rows are that path's.
        assertEquals(setOf("h-a", "h-b"), cueSentHashes("/music/a.mp3", rows, emptyMap()))
        assertTrue(cueSentHashes("/music/other.mp3", rows, emptyMap()).isEmpty())
    }

    @Test
    fun `the song of a file is only one it is, or was sent as`() {
        val state = Message.CampState("s", 0, "camp", 1, 0, 0, true, song, "h-now", next = listOf(CampSong(song, "h-next")))
        val copies = mapOf("h-now" to SongRef("/music/now.mp3"))
        assertEquals("h-now", cueSongHash(state, copies, "/music/now.mp3", emptySet()))
        assertEquals("h-next", cueSongHash(state, copies, "kjbfile://f1", setOf("h-next")))
        // Still on the song before, or one of its own: none of the Camp's.
        assertNull(cueSongHash(state, copies, "/music/before.mp3", setOf("h-before")))
        // Saved at one path as two of the Camp's songs: its copy here says which, else neither.
        assertEquals("h-next", cueSongHash(state, mapOf("h-next" to SongRef("/music/a.mp3")), "/music/a.mp3", setOf("h-now", "h-next")))
        assertNull(cueSongHash(state, emptyMap(), "/music/a.mp3", setOf("h-now", "h-next")))
    }

    private fun songCues(cues: List<CampCue>, lengthMs: Long = 200_000, cueing: Boolean = true, hosting: Boolean = false, self: String? = "s-kit", full: Boolean = false) =
        SongCues("h-lantern", lengthMs, cues, emptyMap(), cueing, hosting, self, full)

    @Test
    fun `a member takes away only its own cue, the host any, and neither where it may not cue`() {
        val own = CampCue("cue-own", "h-lantern", 10_000, 20_000, by = "s-kit")
        val other = CampCue("cue-other", "h-lantern", 30_000, 40_000, by = "s-wren")
        val nameless = CampCue("cue-nameless", "h-lantern", 50_000, 60_000)
        assertTrue(songCues(cues).removes(own))
        assertFalse(songCues(cues).removes(other))
        assertFalse("of no one: never this phone's", songCues(cues, self = null).removes(nameless))
        assertTrue(songCues(cues, hosting = true).removes(other))
        assertTrue(songCues(cues, hosting = true).removes(nameless))
        assertFalse(songCues(cues, cueing = false).removes(own))
        assertFalse(songCues(cues, cueing = false, hosting = true).removes(other))
    }

    @Test
    fun `a cue asked for on a part cued opens that cue, whatever else is full`() {
        assertEquals(CueAsked.Taken(bridge), cueAsked(CueAsk(95_000, null, ofLines = false), songCues(cues, full = true)))
    }

    @Test
    fun `a cue asked for in a full song or Camp says which is full`() {
        val six = List(Messages.CUE_SONG_MAX) { n -> CampCue("cue-$n", "h-lantern", n * 10_000L, n * 10_000L + 5_000) }
        assertEquals(CueAsked.Full(song = true), cueAsked(CueAsk(150_000, null, ofLines = false), songCues(six)))
        assertEquals(CueAsked.Full(song = false), cueAsked(CueAsk(150_000, null, ofLines = false), songCues(cues, full = true)))
    }

    @Test
    fun `a cue asked for where there is no room says so, a song too short apart`() {
        val tight = listOf(CampCue("cue-a", "h-lantern", 0, 10_000), CampCue("cue-b", "h-lantern", 11_000, 20_000))
        assertEquals(CueAsked.NoRoom(short = false), cueAsked(CueAsk(10_500, null, ofLines = false), songCues(tight)))
        assertEquals(CueAsked.NoRoom(short = true), cueAsked(CueAsk(0, null, ofLines = false), songCues(emptyList(), lengthMs = 1_500)))
    }

    @Test
    fun `a cue asked for with room opens its sheet, of the song's hash, the same ask`() {
        val ask = CueAsk(40_000, null, ofLines = true)
        val open = cueAsked(ask, songCues(cues)) as CueAsked.Open
        assertEquals(ask.copy(hash = "h-lantern"), open.ask)
        assertEquals("one ask, one id", ask.id, open.ask.id)
        assertTrue("each ask its own id", CueAsk(40_000, null, ofLines = true).id != ask.id)
    }
}

package app.lyrify.ui

import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.StepOut
import app.lyrify.library.SongRef
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Camp sheets' helpers (4.5), on both phones. */
class CampSheetsTest {
    @Test
    fun aCutEndsWhereAGraphemeEndsSoAZwjEmojiOrAFlagIsNeverSplit() {
        // Eleven code units, one grapheme.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        val flag = "\uD83C\uDDEF\uD83C\uDDF4"
        assertEquals("ab$family", graphemeCut("ab${family}c", 13))
        // The family would end past 12.
        assertEquals("ab", graphemeCut("ab${family}c", 12))
        assertEquals("ab", graphemeCut("ab$family", 2))
        assertEquals("a$flag", graphemeCut("a${flag}b", 5))
        assertEquals("a", graphemeCut("a${flag}b", 4))
        assertEquals("a", graphemeCut("a${flag}b", 2))
        assertEquals("abc", graphemeCut("abcd", 3))
        assertEquals("abc", graphemeCut("abc", 9))
    }

    @Test
    fun aDedicationsNoteIsCutAt60CharactersWhereAGraphemeEndsSoAZwjEmojiIsNeverSplit() {
        // Man, woman and girl joined by ZWJs: one emoji of 8 characters.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(8, family.length)
        assertEquals("a".repeat(52) + family, campNoteCut("a".repeat(52) + family))
        assertEquals("a".repeat(53), campNoteCut("a".repeat(53) + family), "the family would end past 60")
        assertEquals("a".repeat(59), campNoteCut("a".repeat(59) + family + "b"))
        // A flag is two letters of 2 characters each.
        val flag = "\uD83C\uDDEF\uD83C\uDDF4"
        assertEquals("a".repeat(56) + flag, campNoteCut("a".repeat(56) + flag + "b"))
        assertEquals("a".repeat(57), campNoteCut("a".repeat(57) + flag + "b"))
        assertEquals("a".repeat(Messages.CAMP_NOTE_MAX), campNoteCut("a".repeat(61)))
        assertEquals("this solo is yours 🎸", campNoteCut("this solo is yours 🎸"))
    }

    @Test
    fun theCampQueuePagesAddAllAndSaveAsPlaylistTakeTheCampsSongsOnThisPhoneNeverTheCopysTwo() {
        val card = { at: Int -> CardSong("Lantern Moss $at", "Made-up Band", null, 600_000) }
        val ref = { at: Int -> SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $at.mp3") }
        val state = Message.CampState("s1", 0, "camp-1", 1, 1_000, 0, true, card(1), "h-1", next = (2..4).map { CampSong(card(it), "h-$it") })
        // Lantern Moss 3 is not on this phone.
        val match = { song: CardSong -> song.title.removePrefix("Lantern Moss ").toInt().takeIf { it != 3 }?.let(ref) }
        val member = CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state)
        assertEquals(listOf(ref(1), ref(2), ref(4)), campSongs(member, 1_000, { error("a member has no host rows") }, match))
        assertEquals(listOf(ref(1), ref(2), ref(4)), campSongs(member.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN), 1_000, { error("no host rows") }, match))
        assertEquals(emptyList<SongRef>(), campSongs(member.copy(state = null), 1_000, { error("no host rows") }, match))
        // A host on its Timeline: every song to come, those not on this phone left out.
        val host = CampView(CampPhase.HOSTING, "camp-1", state = state)
        assertEquals(listOf(ref(1), ref(2), ref(4)), campSongs(host, 1_000, { listOf(ref(1), ref(2), null, ref(4), SongRef(""), ref(2)) }) { error("a host reads its own rows") })
        // A member's verified copy of a song (the one its player plays) counts though its tags find nothing, and each song once.
        val copy3 = SongRef("/storage/emulated/0/Download/KJB/Lantern Moss 3 (copy).mp3")
        val twice = member.copy(state = state.copy(next = state.next + CampSong(card(2), "h-2")), copies = mapOf("h-3" to copy3))
        assertEquals(listOf(ref(1), ref(2), copy3, ref(4)), campSongs(twice, 1_000, { error("no host rows") }, match))
    }
}

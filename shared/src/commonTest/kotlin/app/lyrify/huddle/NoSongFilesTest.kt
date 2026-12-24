package app.lyrify.huddle

import app.lyrify.library.song
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** The song files of a phone with no Huddle (the iPhone till U2h): nothing goes, nothing is declined, nothing is wanted. */
class NoSongFilesTest {
    @Test
    fun aSendSendsNothingADeclineDeclinesNothingAndNoFriendWantsASong() = runBlocking {
        assertEquals(SendAnswer.NO_ANSWER, NoSongFiles.send(song("Music/Made up/Paper Lantern.mp3"), listOf("f-wren"), "for Wren"))
        assertFalse(NoSongFiles.decline("audio:mp3:" + "a1".repeat(32)))
        assertEquals(emptyList(), NoSongFiles.wants.value)
    }

    @Test
    fun noFriendAsksForASongAgainAndAnAskNeitherSendsNorGoes() = runBlocking {
        val ask = ResendAsk("f-wren", CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000), "h-lantern", "file-lantern", 1)
        assertEquals(emptyList(), NoSongFiles.asks.value)
        assertNull(NoSongFiles.canSend(ask))
        assertNull(NoSongFiles.sendAgain(ask))
        assertFalse(NoSongFiles.dismiss(ask))
    }
}

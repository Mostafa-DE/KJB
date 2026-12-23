package app.lyrify.huddle

import app.lyrify.library.song
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The song files of a phone with no Huddle (the iPhone till U2h): nothing goes, nothing is declined, nothing is wanted. */
class NoSongFilesTest {
    @Test
    fun `a send sends nothing, a decline declines nothing and no friend wants a song`() = runBlocking {
        assertEquals(SendAnswer.NO_ANSWER, NoSongFiles.send(song("Music/Made up/Paper Lantern.mp3"), listOf("f-wren"), "for Wren"))
        assertFalse(NoSongFiles.decline("audio:mp3:" + "a1".repeat(32)))
        assertEquals(emptyList(), NoSongFiles.wants.value)
    }
}

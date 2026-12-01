package app.lyrify.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Test

/** A Camp in the player (player/CampPart.kt): the decisions its follower's loop makes about the player. */
class CampPartTest {
    @Test
    fun `only the user's own Pause steps a following phone out, the player's pause at a song's end goes on, another app's sound holds it`() {
        // Camp sync (cs1 item 2): KJB 4.3 took every pause it did not make itself for the user's, so a song's end, or
        // another app's music, stepped the member out of the Camp.
        assertEquals(PausedBy.CAMP, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
        assertEquals(PausedBy.PHONE, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS))
        assertEquals(PausedBy.PHONE, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG))
        assertEquals(PausedBy.USER, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST))
        assertEquals(PausedBy.USER, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE))
        // Headphones out: the music stops, as the user would want, and they Play to come back in.
        assertEquals(PausedBy.USER, pausedBy(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY))
    }
}

package app.lyrify.player

import androidx.media3.common.C
import androidx.media3.common.Player
import app.lyrify.audio.FadeRig
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Message
import app.lyrify.huddle.StepOut
import app.lyrify.library.SongRef
import app.lyrify.library.song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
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

    private val ferry = SongRef("/storage/emulated/0/Music/Night Ferry.mp3")

    @Test
    fun `a Play goes once the player is on the queue's song, never on the song it was on, and a pause goes at once`() {
        // cs1 item 1: at a song's end KJB 4.3 played at once, before the queue's change reached the player, so it went on
        // to its next song from the start before the Camp's song, put on at its place, reached it.
        assertNull(campPlay(CampStep(play = ferry, seekTo = 61_000), playWhenReady = false, onQueueSong = false))
        assertNull("a later step before the player is there", campPlay(CampStep(), playWhenReady = false, onQueueSong = false))
        assertEquals(true, campPlay(CampStep(), playWhenReady = false, onQueueSong = true))
        assertEquals(false, campPlay(CampStep(play = ferry, seekTo = 61_000, playing = false), playWhenReady = true, onQueueSong = false))
        assertEquals(false, campPlay(CampStep(playing = false), playWhenReady = true, onQueueSong = true))
        assertNull("playing already: the song comes in over the short fade", campPlay(CampStep(play = ferry, seekTo = 61_000), playWhenReady = true, onQueueSong = false))
        assertNull(campPlay(CampStep(playing = false), playWhenReady = false, onQueueSong = true))
    }

    @Test
    fun `the follower steps again at once for a new state and for a Camp song found on this phone, not for anything else`() {
        // cs1 items 1 and 7: a copy found waited up to half a second for the next step.
        val state = Message.CampState("s1", 0, "c".repeat(22), 1, 5_000, 0, true, CardSong("Night Ferry", "Kit Calloway", null, 240_000), "h-ferry")
        val was = CampView(state = state)
        assertFalse(campWakes(was, was.copy(weak = true, filling = true)))
        assertTrue(campWakes(was, was.copy(copies = mapOf("h-ferry" to ferry))))
        assertTrue("looked for and not here: a filler now", campWakes(was, was.copy(lookedUp = setOf("h-ferry"))))
        assertTrue(campWakes(was, was.copy(state = state.copy(seq = 2, positionMs = 30_000))))
        // Grok review (cs1): a Rejoin waited up to half a second for the next step, its player's pause at a song's end off.
        val away = CampView(phase = CampPhase.STEPPED_OUT, state = state, away = StepOut.PAUSED)
        assertTrue("back in: it follows again", campWakes(away, away.copy(phase = CampPhase.LISTENING, away = null)))
        assertTrue("stepped out", campWakes(away.copy(phase = CampPhase.LISTENING, away = null), away))
    }

    @Test
    fun `a player is at its song's end once it paused there by itself or ended, and no more once a song is put on`() {
        val end = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
        assertTrue(campEnded(Player.STATE_READY, playWhenReady = false, pausedFor = end, positionMs = 201_000, durationMs = 201_000))
        assertTrue("the queue's end", campEnded(Player.STATE_ENDED, playWhenReady = false, pausedFor = end, positionMs = 201_000, durationMs = 201_000))
        // The next song put on at the Camp's place, waiting to play: its pause is still the one at the song's end.
        assertFalse(campEnded(Player.STATE_BUFFERING, playWhenReady = false, pausedFor = end, positionMs = 1_130, durationMs = 187_500))
        assertFalse(campEnded(Player.STATE_READY, playWhenReady = false, pausedFor = end, positionMs = 1_130, durationMs = 187_500))
        assertFalse("not known yet", campEnded(Player.STATE_BUFFERING, playWhenReady = false, pausedFor = end, positionMs = 0, durationMs = C.TIME_UNSET))
        assertFalse("the user's Pause", campEnded(Player.STATE_READY, playWhenReady = false, pausedFor = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST, positionMs = 201_000, durationMs = 201_000))
        assertFalse(campEnded(Player.STATE_READY, playWhenReady = true, pausedFor = end, positionMs = 1_130, durationMs = 187_500))
    }

    @Test
    fun `a host's state names its song as long as its player decoded it, so every phone moves on where the host's does`() {
        // cs1 item 4 (Grok #4): the library's length of a VBR file can be seconds off the decoded one.
        val tagged = song("Music/Harbour Glass/01 Paper Lantern.mp3", title = "Paper Lantern", durationMs = 203_000)
        assertEquals(201_000L, campCard(tagged, decodedMs = 201_000).durationMs)
        assertEquals("Paper Lantern", campCard(tagged, decodedMs = 201_000).title)
        assertEquals(203_000L, campCard(tagged, decodedMs = C.TIME_UNSET).durationMs)
        assertEquals(203_000L, campCard(tagged, decodedMs = 0).durationMs)
    }

    @Test
    fun `a catch-up seek's dip seeks nothing once the player went on to another song in its fade out, and seeks in the same song`() = runTest {
        // cs1 item 5 (Claude R5): the dip's seek went to the old song's place in whatever song played by then.
        val rig = FadeRig(this, crossfadeSeconds = 0)
        rig.run(10_000)
        val first = launch { campDipSeek(rig.engine, 0, 30_000) }
        rig.run(50)
        rig.engine.seek(1, 5_000)
        rig.run(CampFollower.DIP_OUT_MS + 300)
        assertEquals(1, rig.engine.index)
        assertTrue("no seek to the old song's place: ${rig.engine.positionMs}", rig.engine.positionMs < 30_000)
        rig.run(CampFollower.DIP_IN_MS + 2_000)
        assertTrue(first.isCompleted)
        assertEquals(1f, rig.engine.campGain)
        launch { campDipSeek(rig.engine, 1, 40_000) }
        rig.run(CampFollower.DIP_OUT_MS + 50)
        assertTrue(rig.engine.positionMs >= 40_000)
    }
}

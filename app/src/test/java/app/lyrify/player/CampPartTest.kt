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
import app.lyrify.huddle.Messages
import app.lyrify.huddle.StepOut
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * A Camp in the player (player/CampPart.kt): the decisions its follower's loop makes about the player, and the host's side
 * of a tap on a song of the Camp queue (pk1, [CampPart.pick]): which of its queue's songs plays now, found among its next
 * songs as its Camp's state names them to the members ([CampPart.playing]). Made-up names only.
 */
class CampPartTest {
    @Test
    fun `the host's own move held plays a start's lead before the start its state names, and with no state after 2_5 s as it is (ss1)`() {
        assertEquals("its state not come yet: it waits", null, campHeldWait(null, 1_000, 40, heldMs = 300))
        assertEquals(560L, campHeldWait(1_600, 1_000, 40, heldMs = 300))
        assertEquals("a start's lead before: now", 0L, campHeldWait(1_600, 1_560, 40, heldMs = 900))
        assertEquals("the start gone by: now", 0L, campHeldWait(1_600, 1_700, 40, heldMs = 900))
        assertEquals("no state in 2.5 s: as before 4.4", 0L, campHeldWait(null, 1_000, 40, heldMs = 2_500))
    }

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

    private fun song(title: String, book: Boolean = false, podcast: Boolean = false) =
        Song(SongRef("/storage/emulated/0/Music/$title.mp3"), title, "Kit Calloway", null, null, 200_000, null, null, null, null, "Music/", null, null, 1, null, isAudiobook = book, isPodcast = podcast)

    /** A queue of [songs] in their order, each its index + 100 as uid, playing the one at [index]. */
    private fun queue(songs: List<Song>, index: Int = 0) = Queue("q-1", SongsTabSource, songs.mapIndexed { at, song -> QueueItem(100L + at, song.ref) }, index)

    private suspend fun picked(songs: List<Song>, hashes: Map<String, String?>, hash: String, nth: Int, index: Int = 0, library: List<Song> = songs): Long? =
        CampPart.picked(queue(songs, index), { path -> library.firstOrNull { it.path == path } }, { hashes[it.title] }, hash, nth)

    @Test
    fun `a song queued twice plays the one the tap counted from the end, the songs before it passed over`() = runTest {
        val songs = listOf(song("Paper Lantern"), song("Gale"), song("Brass Bell"), song("Gale copy"), song("Night Ferry"))
        val hashes = mapOf("Paper Lantern" to "h-lantern", "Gale" to "h-gale", "Brass Bell" to "h-bell", "Gale copy" to "h-gale", "Night Ferry" to "h-ferry")
        assertEquals("the last one, none after it", 103L, picked(songs, hashes, "h-gale", 0))
        assertEquals(101L, picked(songs, hashes, "h-gale", 1))
        assertNull("no third", picked(songs, hashes, "h-gale", 2))
        assertEquals(104L, picked(songs, hashes, "h-ferry", 0))
        assertNull("a song not next", picked(songs, hashes, "h-moss", 0))
    }

    @Test
    fun `the song playing and those before it are never picked, only the ones after it`() = runTest {
        val songs = listOf(song("Gale"), song("Brass Bell"), song("Gale copy"), song("Night Ferry"))
        val hashes = mapOf("Gale" to "h-gale", "Brass Bell" to "h-bell", "Gale copy" to "h-gale", "Night Ferry" to "h-ferry")
        assertEquals(102L, picked(songs, hashes, "h-gale", 0, index = 1))
        assertNull(picked(songs, hashes, "h-gale", 1, index = 1))
        assertNull("the song playing", picked(songs, hashes, "h-gale", 0, index = 2))
    }

    @Test
    fun `books, podcasts and songs not in the library are not the Camp's, and past its 20 next songs none is picked`() = runTest {
        val book = song("Lantern Keeper 01", book = true)
        val podcast = song("Harbour Talk 7", podcast = true)
        val gone = song("Moved Away")
        val unread = song("Unread")
        val music = List(Messages.CAMP_NEXT_MAX) { song("Song $it") }
        val songs = listOf(song("Paper Lantern"), book, podcast, gone, unread) + music + song("Gale")
        val gales = listOf("Song ${Messages.CAMP_NEXT_MAX - 2}", "Song ${Messages.CAMP_NEXT_MAX - 1}", "Gale", book.title, podcast.title, gone.title)
        val hashes = music.associate { it.title to "h-${it.title}" } + gales.associateWith { "h-gale" } + (unread.title to null)
        // The Camp's next songs are the first 20 music songs of the library after the one playing, Unread's slot among them
        // though its audio cannot be read, as its state names them: the last Gale it knows is the 19th of them.
        val last = 100L + 5 + Messages.CAMP_NEXT_MAX - 2
        assertEquals(last, picked(songs, hashes, "h-gale", 0, library = songs - gone))
        assertNull("the book, the podcast and the song gone are none of them", picked(songs, hashes, "h-gale", 1, library = songs - gone))
        assertEquals(105L, picked(songs, hashes, "h-Song 0", 0, library = songs - gone))
    }
}

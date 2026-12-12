package app.lyrify.player

import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSeek
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.StepOut
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** T-A9-1 (design.md 13, row A9): CampPart's pure rules, shared since A9, deciding as they did in the app. */
class CampDriverTest {
    private val refs = listOf("Paper Lantern", "Brass Bell", "Copper Kettle", "Tin Whistle").map { SongRef("/Music/$it.mp3") }
    private val copy = Queue("q1", QueueSource(SourceKind.CAMP, "c1", "Wren"), refs.mapIndexed { i, ref -> QueueItem(10L + i, ref) }, index = 1)
    private val hosting = CampView(phase = CampPhase.HOSTING, campId = "c1")
    private val listening = CampView(phase = CampPhase.LISTENING, campId = "c1")
    private val out = CampView(phase = CampPhase.STEPPED_OUT, campId = "c1", away = StepOut.OWN)

    @Test
    fun `a controller taps the Camp only for a host on its Timeline`() {
        assertTrue(campIntents(hosting))
        assertTrue(campIntents(hosting.copy(away = StepOut.PAUSED)))
        assertFalse(campIntents(hosting.copy(ownQueue = true)))
        assertFalse(campIntents(hosting.copy(away = StepOut.OWN)))
        assertFalse(campIntents(listening))
    }

    @Test
    fun `this phone keeps a Camp copy while hosting on its Timeline or in the Camp as a member`() {
        assertEquals("c1", campCopyId(hosting))
        assertNull(campCopyId(hosting.copy(ownQueue = true)))
        assertEquals("c1", campCopyId(listening))
        assertEquals("c1", campCopyId(listening.copy(phase = CampPhase.JOINING)))
        assertEquals("c1", campCopyId(out))
        assertNull(campCopyId(out, playing = true))
        assertEquals("c1", campCopyId(out.copy(away = StepOut.PAUSED), playing = true))
        listOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED).forEach { assertNull(campCopyId(listening.copy(phase = it)), it.name) }
        assertTrue(campCopy(listening, copy))
        assertFalse(campCopy(listening, copy.copy(source = QueueSource(SourceKind.CAMP, "c2", "Wren"))))
        assertFalse(campCopy(listening, null))
        assertFalse(campCopy(listening.copy(phase = CampPhase.ENDED), copy))
    }

    @Test
    fun `a member playing its copy on its own makes it a picked queue of its own named as it showed`() {
        val own = campSplit(out, copy, playing = true) { "Wren's Camp 21 30" }
        assertEquals(QueueSource(SourceKind.PICKED, "c1#q1", "Wren"), own?.source)
        assertEquals("Wren's Camp 21 30", own?.name)
        assertEquals(copy.items, own?.items)
        assertEquals("Mine", campSplit(out, copy.copy(name = "Mine"), playing = true) { "Wren's Camp 21 30" }?.name)
        assertNull(campSplit(out, copy, playing = false) { "x" })
        assertNull(campSplit(out.copy(away = StepOut.PAUSED), copy, playing = true) { "x" })
        assertNull(campSplit(listening, copy, playing = true) { "x" })
    }

    @Test
    fun `Play next goes to the Camp from its copy and to the queue playing otherwise`() {
        assertTrue(campPlayNext(hosting))
        assertFalse(campPlayNext(hosting.copy(ownQueue = true)))
        assertFalse(campPlayNext(hosting.copy(away = StepOut.OWN)))
        assertTrue(campPlayNext(listening))
        assertTrue(campPlayNext(out.copy(away = StepOut.PAUSED)))
        assertFalse(campPlayNext(out))
        assertFalse(campPlayNext(listening.copy(phase = CampPhase.JOINING)))
        assertEquals(PlayNextTo.CAMP, playNextTo(hosting, onCopy = false, adds = true))
        assertNull(playNextTo(hosting, onCopy = false, adds = false))
        assertEquals(PlayNextTo.CAMP, playNextTo(listening, onCopy = true, adds = true))
        assertEquals(PlayNextTo.QUEUE, playNextTo(listening, onCopy = false, adds = true))
        assertNull(playNextTo(listening.copy(phase = CampPhase.JOINING), onCopy = true, adds = true))
        assertEquals(PlayNextTo.CAMP, playNextTo(listening, copy, adds = true))
        assertEquals(PlayNextTo.QUEUE, playNextTo(listening, copy.copy(source = QueueSource(SourceKind.ALBUM, "a1", "Harbour Glass")), adds = true))
    }

    @Test
    fun `a following player plays once on the queue song and pauses at once`() {
        assertEquals(true, campPlay(CampStep(playing = true), playWhenReady = false, onQueueSong = true))
        assertNull(campPlay(CampStep(playing = true), playWhenReady = false, onQueueSong = false))
        assertEquals(false, campPlay(CampStep(playing = false), playWhenReady = true, onQueueSong = false))
        assertNull(campPlay(CampStep(playing = true), playWhenReady = true, onQueueSong = true))
    }

    @Test
    fun `the loop wakes at once for a Camp song found or looked up or a phone back in the timeline`() {
        assertFalse(campWakes(listening, listening.copy(weak = true)))
        assertTrue(campWakes(listening, listening.copy(copies = mapOf("h1" to refs[0]))))
        assertTrue(campWakes(listening, listening.copy(lookedUp = setOf("h1"))))
        assertTrue(campWakes(listening, out))
    }

    @Test
    fun `a player is at its song's end once ended or paused there by itself and still there`() {
        assertTrue(campEnded(PlayerState.READY, atItemEnd = false, playWhenReady = false, pausedFor = PausedBy.CAMP, positionMs = 201_000, durationMs = 201_000))
        assertTrue(campEnded(PlayerState.ENDED, atItemEnd = false, playWhenReady = true, pausedFor = PausedBy.USER, positionMs = 0, durationMs = 201_000))
        assertTrue(campEnded(PlayerState.READY, atItemEnd = true, playWhenReady = false, pausedFor = PausedBy.CAMP, positionMs = 200_960, durationMs = 201_000))
        assertFalse(campEnded(PlayerState.BUFFERING, atItemEnd = false, playWhenReady = false, pausedFor = PausedBy.CAMP, positionMs = 1_130, durationMs = 187_500))
        assertFalse(campEnded(PlayerState.BUFFERING, atItemEnd = false, playWhenReady = false, pausedFor = PausedBy.CAMP, positionMs = 0, durationMs = -1))
        assertFalse(campEnded(PlayerState.READY, atItemEnd = false, playWhenReady = false, pausedFor = PausedBy.USER, positionMs = 201_000, durationMs = 201_000))
        assertFalse(campEnded(PlayerState.READY, atItemEnd = false, playWhenReady = false, pausedFor = PausedBy.PHONE, positionMs = 201_000, durationMs = 201_000))
        assertFalse(campEnded(PlayerState.READY, atItemEnd = false, playWhenReady = true, pausedFor = PausedBy.CAMP, positionMs = 201_000, durationMs = 201_000))
    }

    @Test
    fun `a host's Camp song is as long as its player decoded it once known`() {
        val song = Song(refs[0], "Paper Lantern", "Kit Calloway", "Harbour Glass", null, 200_000, null, null, null, null, "Music/", null, null, 1, null)
        assertEquals(CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000), campCard(song, 201_000))
        assertEquals(200_000, campCard(song, 0).durationMs)
        assertEquals(200_000, campCard(song, -1).durationMs)
    }

    @Test
    fun `the host's own move fades then is made held and plays at its start or at the live place when late`() {
        val move = HostMove(7, 11, 42_000)
        val made = move.copy(made = true)
        fun step(move: HostMove, serverNow: Long?, goes: Boolean = true, ended: Boolean = false, loading: Boolean = false, lateMs: Long = 0) =
            campHostStep(move, startsAt = 10_000, serverNow = serverNow, goes = goes, ended = ended, loading = loading, startLeadMs = 150, prepareLeadMs = 400, inSongLeadMs = 80, lateMs = lateMs)
        assertEquals(CampStep(seekTo = 42_000), step(move, serverNow = null))
        assertEquals(CampStep(seekTo = 42_000), step(move, serverNow = 9_000, goes = false))
        assertEquals(CampStep(seekTo = 42_000), campHostStep(move, null, 9_000, true, false, false, 150, 400, 80, 0))
        assertEquals(CampStep(fadeOutMs = 300, wakeMs = 450), step(move, serverNow = 9_000))
        assertEquals(CampStep(fadeOutMs = 300, wakeMs = 350), step(move, serverNow = 9_000, lateMs = 100))
        assertEquals(CampStep(fadeOutMs = 200, wakeMs = 200), step(move, serverNow = 9_250))
        assertEquals(CampStep(seekTo = 42_000, playing = false, held = true, wakeMs = 850), step(move, serverNow = 9_000, ended = true))
        assertEquals(CampStep(seekTo = 42_000, playing = false, held = true, wakeMs = 150), step(move, serverNow = 9_700))
        assertEquals(CampStep(seekTo = 42_000, playing = false, held = true, wakeMs = 0), step(move, serverNow = 10_000))
        assertEquals(CampStep(playing = false, held = true, wakeMs = 150), step(made, serverNow = 9_700))
        assertEquals(CampStep(), step(made, serverNow = 9_850))
        assertEquals(CampStep(), step(made, serverNow = 9_900))
        assertEquals(CampStep(seekTo = 42_230), step(made, serverNow = 10_000))
        assertEquals(CampStep(playing = false, held = true, wakeMs = 150), step(made, serverNow = 9_700, loading = true))
        assertEquals(CampStep(playing = false, held = true, wakeMs = DIP_LOOK_MS), step(made, serverNow = 10_000, loading = true))
        assertEquals(CampStep(seekTo = 44_080), step(made, serverNow = 11_850, loading = true))
        assertEquals(CampFollower.TAP_FADE_MS, step(move, serverNow = 0).fadeOutMs)
    }

    @Test
    fun `the host's own queue goes back to the Camp's place with its lead and its speaker's lateness`() {
        val follower = CampFollower { 0L }
        assertEquals(30_000 + follower.leadMs(CampSeek.IN_SONG) + 120, campRejoinMs(follower, ahead = 0, positionMs = 30_000, lateMs = 120))
        assertEquals(30_000 + follower.leadMs(CampSeek.PUT_ON) + 120, campRejoinMs(follower, ahead = 2, positionMs = 30_000, lateMs = 120))
    }

    @Test
    fun `the host's own queue goes back to the Camp's song after the one it paused on or else the nearest before`() {
        val hashes = mapOf(10L to "h0", 11L to "h1", 12L to "h2", 13L to "h3")
        val hashOf = { item: QueueItem -> hashes[item.uid] }
        assertEquals(1, campRejoinAt(copy, ahead = 0, hash = "h1", pausedOn = "h0", hashOf = hashOf))
        assertEquals(3, campRejoinAt(copy, ahead = 1, hash = "h3", pausedOn = "h1", hashOf = hashOf))
        assertEquals(0, campRejoinAt(copy, ahead = 1, hash = "h0", pausedOn = "h1", hashOf = hashOf))
        assertNull(campRejoinAt(copy, ahead = 1, hash = "h3", pausedOn = "h2", hashOf = hashOf))
        assertNull(campRejoinAt(copy, ahead = 1, hash = "h9", pausedOn = "h1", hashOf = hashOf))
        assertNull(campRejoinAt(copy, ahead = 1, hash = "h3", pausedOn = null) { null })
    }
}

package app.lyrify.player

import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSaid
import app.lyrify.huddle.CampSeek
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CampSim
import app.lyrify.huddle.CampSim.Companion.bell
import app.lyrify.huddle.CampSim.Companion.camped
import app.lyrify.huddle.CampSim.Companion.lantern
import app.lyrify.huddle.CampSim.Companion.playing
import app.lyrify.huddle.CampSim.Companion.refs
import app.lyrify.huddle.CampSim.Companion.wait
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FakeFollow
import app.lyrify.huddle.Net
import app.lyrify.huddle.StepOut
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.CampSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Design.md 13, row A9: CampPart's pure rules, shared since A9, deciding as they did in the app (T-A9-1); the CampDriver
 * loop, its holds and the hold's cap (T-A9-2); a host and a member on the Camp simulation (T-A9-3).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CampDriverTest {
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

    @Test
    fun `a CampDriver applies each turn to its player a step apart at most and tells it whether it hosts`() = runTest {
        val sim = camped()
        val wren = sim.follows.getValue("wren")
        val turns = wren.applied.size
        assertTrue(turns > 0)
        wait(CampFollower.STEP_MS * 4)
        assertTrue(wren.applied.size >= turns + 4, "${wren.applied.size} turns")
        assertTrue(wren.hosting.all { it })
        assertTrue(sim.follows.getValue("kit").hosting.none { it })
    }

    @Test
    fun `a CampDriver turns at once when its player moves by itself or the Camp's view wakes it`() = runTest {
        val sim = camped()
        val wren = sim.follows.getValue("wren")
        val before = wren.applied.size
        sim.stirred.getValue("wren").value++
        runCurrent()
        assertEquals(before + 1, wren.applied.size, "stirred")
        sim["wren"].camp.control(CampAction.PAUSE)
        runCurrent()
        assertTrue(wren.applied.size > before + 1, "the view changed by the host's Pause tap, which v4.6 refuses on its Timeline")
    }

    @Test
    fun `a CampDriver's turns hear the player's playWhenReady as the moves left it`() = runTest {
        val sim = camped()
        val wren = sim.follows.getValue("wren")
        wait(CampFollower.STEP_MS)
        assertTrue(wren.playing)
        assertFalse(CampCall.PLAYED in wren.applied.last().calls)
        wren.answers = false
        repeat(2) {
            sim.stirred.getValue("wren").value++
            runCurrent()
        }
        assertTrue(CampCall.PLAYED in wren.applied.last().calls)
    }

    @Test
    fun `a CampDriver stopped lets its player play as outside a Camp with the host's own move waiting made`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val follow = FakeFollow({ currentTime }, net["wren"].camp, backgroundScope)
        val turns = CampTurns(CampFollower { currentTime * 1_000_000 }, net["wren"].files, { _, _, _, _ -> null }, follow.playWhenReady)
        val loop = backgroundScope.launch { CampDriver(net["wren"].camp, turns, follow, { 0 }, { currentTime }).run(MutableStateFlow(0L)) }
        runCurrent()
        assertTrue(turns.takes(net["wren"].view.copy(ownQueue = true), uid = 5, positionMs = 1_000, playWhenReady = true, left = false) { 9 })
        loop.cancel()
        runCurrent()
        assertEquals(listOf<HostMove?>(HostMove(9, 5, 1_000)), follow.ends)
        assertTrue(follow.applied.isNotEmpty())
    }

    @Test
    fun `a host's own move gone with its song's end just reached goes on from there and no pause at an end outlives it`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val host = net["wren"].view.copy(ownQueue = true)
        val without = copy.copy(items = copy.items.dropLast(1))
        val player = CampPlayerNow(true, PausedBy.USER, false, false, true, false, 30_000, 1f, 60_000, false, copy, 11, 12, 1f, false, false)
        val ended = player.copy(playWhenReady = false, pausedFor = PausedBy.CAMP, playing = false, positionMs = 60_000, ended = true)

        // The queue's last song waiting for its start, then a turn with [now] as [view] has it.
        fun next(now: CampPlayerNow, view: CampView = host, startMs: Long? = 5_000): Pair<CampTurns, CampMoves> {
            val turns = CampTurns(CampFollower { 0 }, net["wren"].files, { _, _, _, _ -> null }, wanted = true)
            assertTrue(turns.takes(host, uid = 13, positionMs = 0, playWhenReady = true, left = false) { 1 })
            assertTrue(turns.turn(host, 1_000, 0, player, hostStartMs = 5_000).pauseAtEnd, "waiting")
            turns.applied(true)
            return turns to turns.turn(view, 1_100, 0, now, startMs).also { assertNull(turns.hostMove) }
        }

        val dropped = next(player.copy(queue = without)).second
        assertFalse(dropped.pauseAtEnd)
        assertEquals(false, dropped.hold)
        val (turns, held) = next(ended.copy(queue = without))
        assertFalse(held.pauseAtEnd)
        assertEquals(true, held.hold)
        assertEquals(0, held.wakeMs)
        assertEquals(emptyList(), held.calls)
        turns.applied(true)
        val goesOn = turns.turn(host, 1_100, 0, ended.copy(playWhenReady = true, queue = without, holding = true))
        assertEquals(false, goesOn.hold)
        assertEquals(emptyList(), goesOn.calls)
        val made = next(ended, startMs = null).second
        assertEquals(13, made.make?.uid)
        assertEquals(true, made.hold)
        val paused = host.copy(state = host.state!!.copy(playing = false))
        assertEquals(false, next(ended.copy(queue = without), paused).second.hold, "paused for everyone")
        assertEquals(false, next(ended, paused).second.hold, "paused for everyone")
    }

    /** Long enough for wren's Timeline to run dry: both its songs played out, every player waiting silent in the Camp. */
    private val dryMs = 6 * 60_000L

    @Test
    fun `a phone holds with its live Camp while its player is silent and not once the Camp is over or left`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        val wren = sim.drivers.getValue("wren")
        val kit = sim.drivers.getValue("kit")
        val auk = sim.drivers.getValue("auk")
        assertFalse(kit.holds, "it plays")
        assertFalse(wren.holds, "it plays")
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        wait(1_000)
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
        assertTrue(wren.holds, "a host's own Pause")
        assertFalse(kit.holds, "it plays on")
        wait(dryMs)
        assertTrue(sim.follows.getValue("kit").atEnd)
        assertTrue(kit.holds, "at the end of the Camp's last song")
        assertTrue(sim["auk"].camp.leave())
        runCurrent()
        assertFalse(auk.holds, "left")
        sim["wren"].camp.end()
        runCurrent()
        assertFalse(kit.holds, "the Camp's end")
        assertFalse(wren.holds, "the Camp's end")
    }

    @Test
    fun `a phone holds with its Camp in the wait right after the turn that held its player`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.mine = mapOf("h-lantern" to refs[0], "h-bell" to refs[1])
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val follow = FakeFollow({ currentTime }, net["wren"].camp, backgroundScope)
        var holdNext = false
        val port = object : FollowPort by follow {
            override fun apply(moves: CampMoves, hosting: Boolean) = follow.apply(moves, hosting).also {
                if (holdNext) follow.held = true
                holdNext = false
            }
        }
        val turns = CampTurns(CampFollower { currentTime * 1_000_000 }, net["wren"].files, { _, _, _, _ -> null }, follow.playWhenReady)
        val stirred = MutableStateFlow(0L)
        val driver = CampDriver(net["wren"].camp, turns, port, { 0 }, { currentTime })
        backgroundScope.launch { driver.run(stirred) }
        wait(2_000)
        assertTrue(follow.playing)
        assertFalse(driver.holds, "it plays")
        holdNext = true
        stirred.value++
        runCurrent()
        assertTrue(follow.held)
        assertTrue(driver.holds, "held inside the turn's moves, so held for the wait after them")
    }

    @Test
    fun `a member holds at its song's end while the timeline runs on to the next song and not once that song plays`() = runTest {
        val sim = camped(lengthsOn = mapOf("kit" to mapOf(refs[0] to lantern.durationMs - 2_000)))
        val kit = sim.drivers.getValue("kit")
        val player = sim.follows.getValue("kit")
        wait(lantern.durationMs - 3_000 - sim.follows.getValue("wren").positionMs)
        assertTrue(player.playing)
        assertFalse(kit.holds, "it plays")
        wait(2_000)
        assertTrue(player.atEnd)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        assertTrue(kit.holds, "its own file played out, the timeline not at its next song yet")
        wait(3_000)
        assertEquals(refs[1], player.queue?.items?.first()?.song)
        assertTrue(player.playing)
        assertFalse(kit.holds, "the next song plays")
    }

    @Test
    fun `the read after a turn's moves leaves a Pause noted at a song's end for the next turn to tell`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.mine = mapOf("h-lantern" to refs[0], "h-bell" to refs[1])
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val follow = FakeFollow({ currentTime }, net["wren"].camp, backgroundScope)
        var noteNext = false
        var notedAt = 0
        val port = object : FollowPort by follow {
            override fun apply(moves: CampMoves, hosting: Boolean) = follow.apply(moves, hosting).also {
                if (noteNext) {
                    follow.waitPause = true
                    notedAt = follow.applied.size
                }
                noteNext = false
            }
        }
        val turns = CampTurns(CampFollower { currentTime * 1_000_000 }, net["wren"].files, { _, _, _, _ -> null }, follow.playWhenReady)
        val stirred = MutableStateFlow(0L)
        backgroundScope.launch { CampDriver(net["wren"].camp, turns, port, { 0 }, { currentTime }).run(stirred) }
        wait(2_000)
        follow.pause()
        stirred.value++
        runCurrent()
        assertTrue(follow.applied.any { CampCall.PAUSED in it.calls }, "its own Pause")
        noteNext = true
        stirred.value++
        runCurrent()
        stirred.value++
        runCurrent()
        assertTrue(notedAt > 0)
        assertTrue(follow.applied.drop(notedAt).any { CampCall.PAUSED in it.calls }, "noted in a turn's moves, told by the next turn")
    }

    @Test
    fun `a member holds with its Camp while it joins and not once it plays`() = runTest {
        val sim = CampSim(this, listOf("wren", "kit"))
        listOf("wren", "kit").forEach { sim[it].player.mine = mapOf("h-lantern" to refs[0], "h-bell" to refs[1]) }
        sim["wren"].player.now = playing
        assertTrue(sim["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(sim["kit"].camp.join(sim["wren"].view.campId!!))
        runCurrent()
        assertEquals(CampPhase.JOINING, sim["kit"].view.phase)
        assertTrue(sim.drivers.getValue("kit").holds)
        wait(2_000)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        assertFalse(sim.drivers.getValue("kit").holds)
    }

    @Test
    fun `a member's own Pause steps out and holds on and a Timeline run dry holds every phone listening`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim.follows.getValue("kit").pause()
        sim.stirred.getValue("kit").value++
        wait(1_000)
        assertEquals(CampPhase.STEPPED_OUT, sim["kit"].view.phase)
        assertTrue(sim.drivers.getValue("kit").holds)
        assertFalse(sim.drivers.getValue("auk").holds)
        wait(dryMs)
        assertEquals(CampPhase.LISTENING, sim["auk"].view.phase)
        assertTrue(sim.drivers.getValue("auk").holds)
        assertTrue(sim.drivers.getValue("wren").holds)
    }

    @Test
    fun `a member held in the background leaves its Camp at the cap listening or stepped out`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        sim.follows.getValue("auk").pause()
        sim.stirred.getValue("auk").value++
        wait(dryMs)
        assertEquals(CampPhase.STEPPED_OUT, sim["auk"].view.phase)
        val kit = sim.drivers.getValue("kit")
        val auk = sim.drivers.getValue("auk")
        kit.front(false)
        auk.front(false)
        assertTrue(kit.held)
        assertTrue(auk.held)
        wait(CampDriver.HOLD_CAP_MS - 1_000)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase)
        assertEquals(CampPhase.STEPPED_OUT, sim["auk"].view.phase)
        assertTrue(kit.held)
        wait(2_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
        assertEquals(CampPhase.LEFT, sim["auk"].view.phase)
        assertEquals(setOf("kit", "auk"), sim.net.signals(CampSignalType.LEAVE, to = "wren").map { it.from }.toSet())
        assertEquals(CampPhase.HOSTING, sim["wren"].view.phase)
    }

    @Test
    fun `the cap counts time held in the background only and starts over each time the phone comes back to the front`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        wait(dryMs)
        val kit = sim.drivers.getValue("kit")
        assertTrue(kit.holds)
        assertFalse(kit.held, "in front")
        wait(20 * 60_000)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase, "a hold in front has no cap")
        kit.front(false)
        wait(10 * 60_000)
        kit.front(true)
        kit.front(false)
        wait(CampDriver.HOLD_CAP_MS - 1_000)
        assertEquals(CampPhase.LISTENING, sim["kit"].view.phase, "a new hold from its last lock")
        wait(2_000)
        assertEquals(CampPhase.LEFT, sim["kit"].view.phase)
    }

    @Test
    fun `a member made host while held starts a new hold and ends its Camp run dry at the cap`() = runTest {
        val sim = camped(listOf("kit", "auk"))
        wait(dryMs)
        sim.drivers.getValue("kit").front(false)
        wait(10 * 60_000)
        assertTrue(sim["wren"].camp.leave(handTo = "f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, sim["kit"].view.phase)
        val kit = sim.drivers.getValue("kit")
        kit.front(false)
        wait(CampDriver.HOLD_CAP_MS - 5_000)
        assertTrue(kit.held, "15 minutes from its first lock, but a host for less")
        wait(7_000)
        assertFalse(kit.held, "the cap")
        // TEST CHANGED (state table, the cap row, M1 to M3): idle at the cap, Rule D reads once more HEARTBEAT_MS after a state
        // post since the cap was answered POSTED, and only then ends.
        wait(2 * Camp.HEARTBEAT_MS)
        assertEquals(CampPhase.ENDED, sim["kit"].view.phase, "Rule D: its Camp ran dry, silent for everyone")
        assertEquals(CampPhase.ENDED, sim["auk"].view.phase)
    }

    @Test
    fun `an empty Camp its host paused ends by its own 15 minutes first and says so`() = runTest {
        val sim = CampSim(this, listOf("wren", "kit"))
        sim["wren"].player.mine = mapOf("h-lantern" to refs[0], "h-bell" to refs[1])
        sim["wren"].player.now = playing
        assertTrue(sim["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        wait(CampFollower.STEP_MS)
        sim.follows.getValue("wren").pause()
        sim.stirred.getValue("wren").value++
        runCurrent()
        sim.drivers.getValue("wren").front(false)
        wait(Camp.EMPTY_PAUSED_MS + 2_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertEquals(listOf<CampSaid>(CampSaid.EndedEmpty), sim["wren"].said)
    }

    @Test
    fun `the hold's cap is 15 minutes as an empty Camp's`() {
        assertEquals(15 * 60_000L, CampDriver.HOLD_CAP_MS)
        assertEquals(Camp.EMPTY_PAUSED_MS, CampDriver.HOLD_CAP_MS)
    }

    @Test
    fun `on the Camp simulation a host and a member play in step from the Camp's place on into its next song and end`() = runTest {
        val sim = camped()
        wait(5_000)
        val wren = sim.follows.getValue("wren")
        val kit = sim.follows.getValue("kit")
        assertTrue(wren.playing)
        assertTrue(kit.playing)
        assertEquals(refs[0], kit.queue?.items?.first()?.song)
        assertEquals(lantern.durationMs, kit.now().durationMs, "its song's length")
        assertEquals(QueueSource(SourceKind.CAMP, sim["wren"].view.campId!!, "wren"), kit.queue?.source)
        assertTrue(kit.positionMs >= 60_000, "the Camp's place, its song 60 s in at its start: ${kit.positionMs}")
        assertTrue(abs(wren.positionMs - kit.positionMs) <= 80, "${wren.positionMs} and ${kit.positionMs}")
        wait(3 * 60_000)
        assertTrue(kit.playing)
        assertEquals(refs[1], kit.queue?.items?.first()?.song)
        assertTrue(abs(wren.positionMs - kit.positionMs) <= 80, "${wren.positionMs} and ${kit.positionMs}")
        wait(dryMs - 3 * 60_000)
        assertFalse(wren.playing)
        assertFalse(kit.playing)
        assertTrue(abs(wren.positionMs - kit.positionMs) <= 80, "${wren.positionMs} and ${kit.positionMs}")
        sim["wren"].camp.end()
        wait(2_000)
        assertEquals(CampPhase.ENDED, sim["wren"].view.phase)
        assertFalse(sim["kit"].view.phase in Camp.LIVE)
        assertEquals(listOf<HostMove?>(null), wren.ends)
        assertEquals(listOf<HostMove?>(null), kit.ends)
        assertTrue(sim.drivers.isEmpty())
    }

    @Test
    fun `the Camp simulation's player stops at its song's end and tells it ended`() = runTest {
        val net = Net(this, listOf("wren"))
        val follow = FakeFollow({ currentTime }, net["wren"].camp, backgroundScope) { if (it == refs[0]) lantern.durationMs else 0 }
        follow.apply(CampMoves(step = CampStep(play = refs[0], seekTo = lantern.durationMs - 1_000), source = copy.source), hosting = false)
        assertTrue(follow.playing)
        assertEquals(lantern.durationMs, follow.now().durationMs)
        advanceTimeBy(2_000)
        assertFalse(follow.playing)
        assertEquals(lantern.durationMs, follow.positionMs)
        assertTrue(follow.now().ended)
    }
}

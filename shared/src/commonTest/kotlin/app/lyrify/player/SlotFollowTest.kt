package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.huddle.CORRECT_FROM_MS
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSeek
import app.lyrify.huddle.CampSim
import app.lyrify.huddle.CampSim.Companion.bell
import app.lyrify.huddle.CampSim.Companion.camped
import app.lyrify.huddle.CampSim.Companion.lantern
import app.lyrify.huddle.CampSim.Companion.refs
import app.lyrify.huddle.CampSim.Companion.wait
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.campPlace
import app.lyrify.huddle.friendOf
import app.lyrify.huddle.rebased
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [SlotFollow] over the real [SlotEngine], queues and [PhoneStates], its fake graph rendering by the test's clock: Kit's
 * iPhone in Wren's Camp under a [CampDriver], and the order of a turn's moves. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SlotFollowTest {
    /**
     * What Kit's speaker gives at [atMs]: song [path] at [positionMs], as loud as [gain], [aheadMs] of the Camp's place in it,
     * at [speed]. All by the engine's own place but [earAheadMs], which is by the graph's clock: the engine's reading a
     * steady bit wrong is followed till it reads 0, and only that one tells.
     */
    private data class Heard(val atMs: Long, val path: String, val positionMs: Long, val gain: Float, val aheadMs: Long?, val speed: Float, val earAheadMs: Long?)

    /**
     * An iPhone's way to the speaker: it renders [ioMs] at a time and starts a song two of these after its Play
     * (AvNodeGraph.play), and the output takes [outputMs] more than the speed unit's own (AvNodeGraph.pathDelayUs). It stamps
     * a render [stampAheadMs] ahead of when it ran.
     */
    private data class Output(val ioMs: Long, val outputMs: Long, val stampAheadMs: Long = 0) {
        val pathUs: Long get() = (outputMs + ioMs) * 1_000 + LOOK_AHEAD_US
    }

    /** Kit's iPhone, wired as IosPlayerGraph wires one; its files are [shorterMs] shorter than the Camp's songs. */
    private inner class IPhone(private val scope: TestScope, val sim: CampSim, shorterMs: Long = 0, bridged: CoroutineContext = EmptyCoroutineContext, output: Output? = null) {
        private val songs: List<Song> = refs.zip(listOf(lantern.durationMs, bell.durationMs, 180_000L, 180_000L)) { ref, ms -> song("Music/Harbour Glass/${ref.path.substringAfterLast('/')}", durationMs = ms).copy(ref = ref) }
        val camp: Camp = sim["kit"].camp
        val graph = SlotEngineTest.FakeNodeGraph().apply {
            pathDelayUs = 40_000
            prepareMs = 80
            songs.forEach { formats[it.path] = SongFormat(48_000, (it.durationMs - shorterMs) * 48) }
        }
        private val stirred = MutableStateFlow(0L)
        var following = false
        val core = PlayerCore(QueuePlaceTest.Files(), scope.backgroundScope, { scope.testScheduler.currentTime })
        val engine: SlotEngine = SlotEngine(graph, object : SlotListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                if (core.book.value.current?.items?.any { it.uid == uid } == true && !lap) core.change { it.at(uid, core.now()) }
                stirred.value++
            }

            override fun onPlayingChanged(playing: Boolean) {
                stirred.value++
            }

            override fun onEnded() {
                stirred.value++
            }
        }) { following }

        /** No call holds the sound. */
        var free = true
        val states = PhoneStates(
            engine,
            object : Phone {
                override val othersSound = false
                override val output = OutputKey(OutputKind.WIRED)
                override val taskLeftMs = 30_000L

                override fun activate(): Boolean = free

                override fun deactivate() = Unit

                override fun beginTask() = Unit

                override fun endTask() = Unit
            },
            scope.backgroundScope,
            player = engine::setPlayWhenReady,
            rebuild = {},
            refused = {},
            nowMs = { scope.testScheduler.currentTime },
            log = {},
        )
        val follower = CampFollower { scope.testScheduler.currentTime * 1_000_000 }

        /** How often the Camp's Play was asked for. */
        var asked = 0
        val filled = mutableListOf<Boolean>()
        val called = mutableListOf<CampCall>()
        val follow = SlotFollow(
            engine,
            core,
            states,
            object : CampSide {
                override suspend fun played() = camp.played().also { called += CampCall.PLAYED }

                override suspend fun paused() = camp.paused().also { called += CampCall.PAUSED }

                override suspend fun stepOut(why: StepOut): Boolean = camp.stepOut(why)

                override fun filling(on: Boolean) {
                    filled += on
                }

                override val files: CampFiles get() = camp.files

                override suspend fun decoded(hash: String, durationMs: Long) = camp.decoded(hash, durationMs)

                override fun prepares(ms: Long, seekMs: Long) = camp.prepares(ms, seekMs)

                override fun chose(path: String) = camp.chose(path)
            },
            follower,
            scope.backgroundScope,
            play = { release ->
                asked++
                states.campPlay(release)
            },
            pause = states::campPause,
            speed = { engine.setSpeed(it?.speed ?: 1f, 1f, keepPitch = true) },
            following = { following = it },
            nowMs = { scope.testScheduler.currentTime },
        )
        private val bridge = QueueBridge(engine) { engine.setPlayWhenReady(false) }

        /** Every 10 ms of sound out of the speaker. */
        val heard = mutableListOf<Heard>()

        init {
            output?.let {
                graph.pathDelayUs = it.pathUs
                graph.ioBufferUs = it.ioMs * 1_000
                graph.startFrames = 2 * it.ioMs * 48
                graph.stampAheadMs = it.stampAheadMs
            }
            scope.backgroundScope.launch(bridged) { combine(core.ready.filter { it }, core.book) { _, book -> book }.collect { book -> bridge.sync(book) { ref -> songs.firstOrNull { it.ref == ref } } } }
            scope.backgroundScope.launch {
                var ticked = 0
                while (true) {
                    delay(10)
                    graph.advance(10)
                    if (engine.playWhenReady && ++ticked % 25 == 0) engine.tick()
                    if (engine.isHeard) heard += Heard(scope.testScheduler.currentTime, playing.orEmpty(), engine.positionMs, engine.campGain, aheadMs, engine.speed, aheadMs?.let { ahead -> graph.earMs()?.let { ahead - engine.positionMs + it } })
                }
            }
            scope.runCurrent()
        }

        /** The Camp's loop, as CampPart runs it; [filler], this phone's song for a Camp song not on it, none it was just on. */
        fun follows(filler: (except: String?) -> SongRef? = { null }): Job = scope.backgroundScope.launch {
            CampDriver(camp, CampTurns(follower, sim["kit"].files, { _, _, _, except -> filler(except) }, follow.now().playWhenReady), follow, { 0 }, sim["kit"].bootMs).run(stirred)
        }

        /** Its own queue of the four songs, song [at] heard for 10 s. */
        fun playsOwn(at: Int = 0) {
            core.change { it.play(refs, at, QueueSource(SourceKind.SONGS, "songs", ""), core.now()).book }
            scope.runCurrent()
            states.play()
            scope.wait(10_000)
            graph.calls.clear()
        }

        val playing: String? get() = core.book.value.current?.items?.firstOrNull { it.uid == engine.loaded.getOrNull(engine.index) }?.song?.path

        /**
         * How far ahead of the Camp's place in the same song: by its timeline, as the simulation's own players start with no
         * delay and so run ahead of it. Null off its song.
         */
        private val aheadMs: Long? get() = camp.serverNow()?.let { now -> camp.view.value.timeline?.let { campPlace(it, now) } }?.takeIf { refs[if (it.hash == "h-lantern") 0 else 1].path == playing }?.let { engine.positionMs - it.positionMs }

        /** Heard on the Camp's song at full gain, for the last [forMs] never further off its place than a follower leaves it be. */
        fun assertInStep(forMs: Long = 1_000, about: String = "") {
            assertTrue(engine.isHeard, "$about heard")
            val last = heard.filter { it.atMs > scope.testScheduler.currentTime - forMs }
            assertEquals(emptyList(), last.filter { it.aheadMs == null || abs(it.aheadMs) >= CORRECT_FROM_MS || it.gain != 1f }.take(3), about)
            assertEquals(forMs / 10, last.size.toLong(), "$about heard all the while")
        }

        /** Till the Camp has [leftMs] of [lantern] left. */
        fun tillLeft(leftMs: Long) = scope.wait(lantern.durationMs - leftMs - engine.positionMs + aheadMs!!)
    }

    /** Kit's iPhone listening in Wren's Camp for 15 s. */
    private suspend fun TestScope.listening(shorterMs: Long = 0): IPhone = IPhone(this, camped(own = setOf("kit")), shorterMs).also {
        it.follows()
        wait(15_000)
    }

    private val source = QueueSource(SourceKind.CAMP, "c1", "Wren")

    /** A Camp on a song of ten minutes that Kit's iPhone has not. */
    private fun notHere(): CampNow {
        val ferry = CardSong("Copper Ferry", "Rook Ellery", null, 600_000)
        return CampNow(ferry, "h-ferry", 60_000, true, listOf(CampSong(bell, "h-bell")), queue = listOf(ferry to SongRef("/Music/Copper Ferry.mp3"), bell to refs[1]))
    }

    @Test
    fun `a member's iPhone plays the Camp's song in step in the Camp's own queue with the next one after it`() = runTest {
        val kit = listening()
        kit.assertInStep(forMs = 5_000)
        val queue = kit.core.book.value.current
        assertEquals(SourceKind.CAMP, queue?.source?.kind)
        assertEquals(refs.take(2).map { it to true }, queue?.items?.map { it.song to it.theirs }, "the host's choice")
        assertEquals(queue?.items?.map { it.uid }, kit.engine.loaded)
        assertTrue(kit.following)
        assertFalse(kit.filled.last())
    }

    @Test
    fun `the time a put-on takes to be heard is measured so the next one leads by it`() = runTest {
        val kit = listening()
        // Its file's 80 ms and the speaker's 40, seen up to three looks late.
        assertTrue(kit.follower.leadMs(CampSeek.PUT_ON) in 120..150, "${kit.follower.leadMs(CampSeek.PUT_ON)} ms")
        assertEquals(40L, kit.follower.leadMs(CampSeek.START), "the speaker's alone")
        assertTrue(kit.follower.leadMs(CampSeek.PREPARE) in 80..110, "the file's: ${kit.follower.leadMs(CampSeek.PREPARE)} ms")
    }

    @Test
    fun `a member in step runs on into the Camp's next song with no gap`() = runTest {
        val kit = listening()
        kit.tillLeft(10_000)
        kit.heard.clear()
        wait(20_000)
        kit.assertInStep(forMs = 5_000)
        assertEquals(refs[1].path, kit.playing)
        assertEquals(emptyList(), kit.heard.zipWithNext().filter { (a, b) -> b.atMs - a.atMs > 10 }, "silent")
        assertTrue(kit.heard.all { it.gain == 1f })
    }

    @Test
    fun `a member whose file ends sooner waits at its end and is no pause of the listener's`() = runTest {
        val kit = listening(shorterMs = 2_000)
        kit.tillLeft(1_000)
        assertFalse(kit.follow.playing)
        assertTrue(kit.follow.now().ended)
        assertEquals(PausedBy.CAMP, kit.follow.now().pausedFor)
        assertEquals(refs[0].path, kit.playing)
        wait(3_000)
        assertEquals(refs[1].path, kit.playing)
        // Nothing is scheduled while it waits: its file's 80 ms and the speaker's 40 late, which the Camp's speed takes back.
        assertTrue(kit.heard.last().aheadMs!! in -130..-100, "${kit.heard.last()}")
        wait(12_000)
        kit.assertInStep()
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        assertFalse(CampCall.PAUSED in kit.called)
    }

    @Test
    fun `a pause at the song's end let go late plays on with the Camp within a turn`() = runTest {
        val kit = listening()
        kit.engine.setPauseAtEndOfItems(true)
        kit.engine.seek(kit.engine.index, lantern.durationMs - 20)
        wait(1_000)
        kit.engine.setPauseAtEndOfItems(false)
        wait(CampFollower.STEP_MS + 100)
        assertTrue(kit.engine.playWhenReady)
        wait(10_000)
        kit.assertInStep()
        assertFalse(CampCall.PAUSED in kit.called)
    }

    @Test
    fun `a Camp song this iPhone has not is filled with one of its own after another from a silent player`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit"), now = notHere()))
        var asked = 0
        kit.follows { except -> listOf(refs[2], refs[3]).first { it.path != except }.also { asked++ } }
        wait(5_000)
        assertTrue(kit.engine.isHeard)
        assertEquals(1, asked, "the first one put on is heard")
        assertTrue(kit.filled.last())
        wait(100_000)
        assertEquals(listOf(refs[2].path), kit.heard.map { it.path }.distinct(), "the same one all the while")
        wait(80_000)
        assertTrue(kit.engine.isHeard)
        assertEquals(listOf(refs[2].path, refs[3].path), kit.heard.map { it.path }.distinct())
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
    }

    @Test
    fun `a song put on and not asked to play yet reads as loading as on Android`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        fun puts(step: CampStep): CampPlayerNow {
            kit.follow.apply(CampMoves(source = source, step = step), hosting = false)
            runCurrent()
            return kit.follow.now().also { assertFalse(it.playWhenReady) }
        }
        assertTrue(puts(CampStep(play = refs[2], filling = true)).buffering, "a filler")
        assertTrue(puts(CampStep(play = refs[0], next = refs[1])).buffering, "the Camp's song")
        kit.free = false
        assertFalse(puts(CampStep(next = refs[1])).buffering, "one the phone refused to play")
        puts(CampStep(play = refs[3], filling = true))
        assertTrue(puts(CampStep(filling = true)).buffering, "a filler the phone refused to play")
        assertFalse(puts(CampStep(play = refs[1], playing = false)).buffering, "one put on in a paused Camp")
    }

    @Test
    fun `a filler the listener paused is loaded and their Rejoin goes on with another one as on Android`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit"), now = notHere()))
        kit.follows { except -> listOf(refs[2], refs[3]).first { it.path != except } }
        wait(5_000)
        assertEquals(refs[2].path, kit.playing)
        kit.states.pause()
        wait(2_000)
        assertFalse(kit.follow.now().buffering)
        kit.camp.rejoin()
        wait(5_000)
        assertTrue(kit.engine.isPlaying)
        assertEquals(refs[3].path, kit.playing)
    }

    @Test
    fun `a filler the listener paused and played again is heard as on Android`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit"), now = notHere()))
        kit.follows { except -> listOf(refs[2], refs[3]).first { it.path != except } }
        wait(5_000)
        assertEquals(1f, kit.heard.last().gain)
        kit.states.pause()
        wait(2_000)
        kit.states.play()
        wait(5_000)
        assertEquals(refs[2].path, kit.playing)
        assertTrue(kit.engine.isPlaying)
        assertEquals(1f, kit.engine.campGain)
    }

    @Test
    fun `a Camp that moved on to another song while the listener paused comes back in over its fade from the first note`() = runTest {
        val kit = listening()
        kit.states.pause()
        wait(2_000)
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(5_000)
        kit.heard.clear()
        kit.camp.rejoin()
        wait(5_000)
        assertEquals(refs[1].path, kit.heard.first().path)
        assertTrue(kit.heard.first().gain < 0.5f, "${kit.heard.first()}")
        kit.assertInStep()
    }

    @Test
    fun `a listener's own Pause steps out and their Play is back in step`() = runTest {
        val kit = listening()
        kit.states.pause()
        wait(5_000)
        assertFalse(kit.follow.playing)
        assertTrue(CampCall.PAUSED in kit.called)
        assertEquals(StepOut.PAUSED, kit.camp.view.value.away)
        kit.states.play()
        wait(15_000)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        kit.assertInStep()
    }

    @Test
    fun `a Camp out of songs is no pause of the listener's and its last song played again is in step`() = runTest {
        val kit = listening()
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(bell.durationMs + 15_000)
        assertTrue(kit.sim["wren"].camp.ranOutAt())
        assertFalse(kit.engine.isHeard)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        kit.sim["wren"].camp.control(CampAction.PREVIOUS)
        wait(15_000)
        assertEquals(refs[1].path, kit.playing)
        kit.assertInStep()
    }

    /** A host on its Timeline always plays on (18.14); one on an older KJB may still pause for everyone. */
    @Test
    fun `an older host's pause for everyone is no pause of the listener's and its Resume is back in step`() = runTest {
        val kit = listening()
        val pausedAt = kit.camp.serverNow()!!
        val paused = kit.camp.view.value.state!!.rebased(pausedAt).copy(seq = 1_000, at = pausedAt, playing = false)
        kit.camp.received(friendOf("wren"), paused)
        wait(5_000)
        assertFalse(kit.engine.playWhenReady)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        val resumedAt = kit.camp.serverNow()!!
        kit.camp.received(friendOf("wren"), paused.copy(seq = 1_001, at = resumedAt, serverMs = resumedAt, playing = true))
        wait(15_000)
        kit.assertInStep()
    }

    @Test
    fun `a host's own song playing is carried on into the Camp's queue unbroken and a held song after it tells no load`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.playsOwn()
        kit.heard.clear()
        kit.follow.apply(CampMoves(source = source, step = CampStep(play = refs[0], next = refs[1])), hosting = true)
        wait(1_000)
        assertEquals(source, kit.core.book.value.current?.source)
        assertEquals(emptyList(), kit.graph.calls.filterNot { it.startsWith("rate") })
        assertEquals(100, kit.heard.size, "heard all the while")
        kit.follow.apply(CampMoves(source = source, step = CampStep(play = refs[1], playing = false, held = true), hold = true, prepareFor = refs[1].path), hosting = true)
        wait(700)
        kit.follow.apply(CampMoves(source = source, step = CampStep()), hosting = true)
        wait(500)
        assertEquals(refs[1].path, kit.playing)
        assertTrue(kit.engine.isHeard)
        assertEquals(600L, kit.follower.leadMs(CampSeek.PREPARE), "the longest, as no put-on was heard")
    }

    @Test
    fun `a call holds a member who is back in step after it with no step out`() = runTest {
        val kit = listening()
        kit.free = false
        kit.graph.stopItself()
        kit.states.interruptionBegan(outputLost = false)
        wait(20_000)
        assertTrue(kit.follow.now().suppressed)
        assertFalse(kit.follow.playing)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        kit.free = true
        kit.states.interruptionEnded(mayResume = true)
        wait(10_000)
        kit.assertInStep()
        assertFalse(CampCall.PAUSED in kit.called)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
    }

    @Test
    fun `a member that slipped is sought in silence and faded back in`() = runTest {
        val kit = listening()
        kit.engine.seek(kit.engine.index, kit.engine.positionMs - 3_000)
        kit.heard.clear()
        wait(15_000)
        kit.assertInStep()
        val jumps = kit.heard.zipWithNext().filter { (a, b) -> abs(b.positionMs - a.positionMs) > 500 }
        assertEquals(1, jumps.size, "$jumps")
        jumps.single().let { (before, after) -> assertTrue(before.gain < 0.2f && after.gain < 0.2f, "$before $after") }
        assertTrue(kit.heard.any { it.gain in 0.3f..0.7f }, "faded")
    }

    @Test
    fun `a Camp song this iPhone cannot read is no wait for its sound`() = runTest {
        val sim = camped(own = setOf("kit"))
        val kit = IPhone(this, sim)
        kit.graph.formats.clear()
        kit.follows()
        wait(5_000)
        assertEquals(refs[0].path, kit.playing)
        val now = kit.follow.now()
        assertFalse(now.buffering)
        assertFalse(now.playing)
        assertFalse(now.ended)
    }

    @Test
    fun `a Camp song this iPhone cannot read is not skipped for the next one as a member's own music gives way to it`() = runTest {
        // The queue's change reaches the player inside the turn, as on the main thread.
        val kit = IPhone(this, camped(own = setOf("kit")), bridged = UnconfinedTestDispatcher(testScheduler))
        kit.playsOwn(at = 2)
        kit.graph.formats.remove(refs[0].path)
        kit.follows()
        wait(1_000)
        assertEquals(refs[0].path, kit.playing)
        assertFalse(refs[1].path in kit.heard.map { it.path })
    }

    @Test
    fun `a turn's pause goes before its gain comes back`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.playsOwn()
        kit.engine.campGain = 0f
        assertFalse(kit.follow.apply(CampMoves(source = source, step = CampStep(playing = false), gain = 1f), hosting = false))
        assertEquals(1f, kit.engine.campGain)
        assertEquals(0f, kit.graph.gains[0], "the slot stopped silent")
    }

    @Test
    fun `a catch-up seek slow to be heard makes the next one lead by more`() = runTest {
        val kit = listening()
        kit.graph.prepareMs = 280
        assertEquals(120L, kit.follower.leadMs(CampSeek.IN_SONG))
        kit.engine.seek(kit.engine.index, kit.engine.positionMs - 3_000)
        wait(15_000)
        assertTrue(kit.follower.leadMs(CampSeek.IN_SONG) in 170..200, "${kit.follower.leadMs(CampSeek.IN_SONG)} ms")
        kit.assertInStep()
    }

    @Test
    fun `a dip begun while the gain is still low goes down from there and is no jump in loudness`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.playsOwn()
        kit.engine.campGain = 0.3f
        kit.follow.apply(CampMoves(source = source, step = CampStep(seekTo = 50_000, dip = true)), hosting = false)
        repeat(10) {
            wait(10)
            assertTrue(kit.engine.campGain <= 0.3f, "${kit.engine.campGain}")
        }
        wait(1_000)
        assertEquals(1f, kit.engine.campGain)
        assertTrue(kit.engine.positionMs in 50_500..51_100, "${kit.engine.positionMs}")
    }

    @Test
    fun `the host's Next is ready in silence on a member's iPhone and heard from its first note at its start`() = runTest {
        val kit = listening()
        kit.heard.clear()
        kit.graph.calls.clear()
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(12_000)
        val onBell = kit.heard.first { it.path == refs[1].path }
        assertTrue(onBell.positionMs <= 20 && onBell.gain == 1f, "$onBell")
        assertEquals(listOf("schedule 0 Br from 0", "start", "play 0 now"), kit.graph.calls.filterNot { it.startsWith("stop") || it.startsWith("rate") }.dropWhile { !it.startsWith("schedule 0 Br") }.take(3), "the let-go only plays")
        assertTrue(kit.follower.leadMs(CampSeek.START) in 40..60, "the speaker's delay alone: ${kit.follower.leadMs(CampSeek.START)} ms")
        kit.assertInStep()
        assertFalse(CampCall.PAUSED in kit.called)
    }

    @Test
    fun `a start's own time to its sound is what the next one leads by once the speaker takes longer`() = runTest {
        val kit = listening()
        assertEquals(40L, kit.follower.leadMs(CampSeek.START), "the put-on's")
        kit.graph.pathDelayUs = 90_000
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(12_000)
        assertEquals(refs[1].path, kit.playing)
        assertTrue(kit.follower.leadMs(CampSeek.START) in 90..110, "${kit.follower.leadMs(CampSeek.START)} ms")
    }

    @Test
    fun `a member's iPhone whose sound the phone keeps asks each turn and is in step once it is free`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit"))).also { it.free = false }
        kit.follows()
        wait(5_000)
        val before = kit.asked
        assertTrue(before >= 5, "$before")
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(5_000)
        assertTrue(kit.asked > before, "a start ahead too")
        assertEquals(emptyList(), kit.heard)
        assertFalse(kit.engine.playWhenReady)
        kit.free = true
        wait(15_000)
        kit.assertInStep()
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        assertFalse(CampCall.PAUSED in kit.called)
    }

    /** Kit's graph refuses to start: paused once its tries are over, no more Plays asked for, and back in step at Kit's own Play. */
    private fun TestScope.assertFailedOnce(kit: IPhone) {
        val before = kit.asked
        kit.graph.refuses = true
        wait(5_000)
        assertFalse(kit.engine.playWhenReady)
        val asks = kit.asked
        assertTrue(asks > before)
        wait(10_000)
        assertEquals(asks, kit.asked)
        assertFalse(kit.engine.playWhenReady)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        assertFalse(CampCall.PAUSED in kit.called)
        kit.graph.refuses = false
        kit.states.play()
        wait(15_000)
        kit.assertInStep()
    }

    @Test
    fun `a Play the graph refuses is the phone's pause and not asked for again`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.follows()
        assertFailedOnce(kit)
    }

    @Test
    fun `a held start the graph refuses is the phone's pause and not asked for again`() = runTest {
        val kit = listening()
        kit.sim["wren"].camp.control(CampAction.NEXT)
        assertFailedOnce(kit)
    }

    @Test
    fun `a held start is let go at full gain and only on the Camp queue's song`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.playsOwn()
        kit.follow.apply(CampMoves(hold = true, gain = 0f), hosting = false)
        val start = CampMoves(source = source, step = CampStep())
        val uid = kit.engine.loaded[0]
        val other = song("Music/Night Ferry/Low Water.mp3")
        kit.graph.formats[other.path] = SongFormat(48_000, 180_000 * 48)
        kit.engine.load(listOf(Projected(99, other)), 0, 0)
        kit.follow.apply(start, hosting = false)
        assertTrue(kit.engine.campHolding, "on another song than the queue's")
        kit.engine.load(listOf(Projected(uid, song("Music/Harbour Glass/Paper Lantern.mp3").copy(ref = refs[0]))), 0, 5_000)
        kit.follow.apply(start, hosting = false)
        assertFalse(kit.engine.campHolding)
        assertEquals(1f, kit.graph.gains[0])
        wait(100)
        assertTrue(kit.follow.playing)
    }

    @Test
    fun `a hold the phone refuses changes nothing and one it refuses to let go stays held till a later turn`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.playsOwn()
        kit.states.pause()
        kit.free = false
        assertFalse(kit.follow.apply(CampMoves(hold = true), hosting = false))
        assertFalse(kit.engine.campHolding)
        kit.free = true
        assertTrue(kit.follow.apply(CampMoves(hold = true), hosting = false))
        kit.free = false
        assertTrue(kit.follow.apply(CampMoves(hold = false), hosting = false))
        assertTrue(kit.engine.campHolding)
        kit.free = true
        kit.follow.apply(CampMoves(hold = false), hosting = false)
        assertFalse(kit.engine.campHolding)
        wait(200)
        assertTrue(kit.follow.playing)
    }

    @Test
    fun `the Camp over with a start held leaves the iPhone paused when the phone keeps the sound`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.playsOwn()
        kit.follow.apply(CampMoves(hold = true), hosting = false)
        kit.free = false
        kit.follow.end(null)
        assertFalse(kit.engine.campHolding)
        assertFalse(kit.engine.playWhenReady)
    }

    @Test
    fun `the Camp over in a call with a start held plays on once the call is over`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.playsOwn()
        kit.follow.apply(CampMoves(hold = true), hosting = false)
        kit.free = false
        kit.graph.stopItself()
        kit.states.interruptionBegan(outputLost = false)
        kit.follow.end(null)
        assertFalse(kit.engine.campHolding)
        wait(1_000)
        assertFalse(kit.follow.playing)
        kit.free = true
        kit.states.interruptionEnded(mayResume = true)
        wait(200)
        assertTrue(kit.follow.playing)
    }

    @Test
    fun `the Camp over mid-fade the iPhone plays as outside one`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")))
        kit.playsOwn()
        kit.follow.apply(CampMoves(pauseAtEnd = true, fadeOutMs = 400, waits = true), hosting = false)
        wait(200)
        assertTrue(kit.engine.campGain in 0.3f..0.9f, "${kit.engine.campGain}")
        kit.follow.end(null)
        assertFalse(kit.engine.campWaits)
        wait(500)
        assertEquals(1f, kit.graph.gains[0])
        kit.engine.seek(1, bell.durationMs - 1_000)
        wait(2_000)
        assertEquals(refs[2].path, kit.playing, "no pause at its end")
        assertTrue(kit.follow.playing)
    }

    /**
     * An iPhone in front and one that is locked, which renders 4,096 frames at a time (Apple, QA1606), at its speaker, with
     * AirPods (about 160 ms, as developers measured) and with a slower Bluetooth speaker.
     */
    private val outputs = listOf(Output(23, 0), Output(93, 0), Output(23, 160), Output(93, 160), Output(93, 260))

    /** [outputs] with each render stamped with when it ran, and with when its buffer is out. */
    private val stamped = outputs.flatMap { listOf(it, it.copy(stampAheadMs = it.ioMs)) }

    @Test
    fun `a member's iPhone is in step within 20 s of its join and stays so in front and locked at its speaker and over Bluetooth`() = runTest {
        for (output in stamped) {
            val kit = IPhone(this, camped(own = setOf("kit")), output = output)
            val loop = kit.follows()
            wait(80_000)
            kit.assertInStep(forMs = 60_000, "$output")
            assertEquals(emptyList(), kit.heard.filter { it.atMs > testScheduler.currentTime - 60_000 }.zipWithNext().filter { (a, b) -> a.speed != b.speed || b.positionMs - a.positionMs !in 5..15 }.take(3), "$output: no jump and no other speed")
            loop.cancel()
        }
    }

    @Test
    fun `a member's iPhone is silent under a second at the host's Next and Previous and in step 20 s later over every output`() = runTest {
        for (output in outputs) {
            val kit = IPhone(this, camped(own = setOf("kit")), output = output)
            val loop = kit.follows()
            wait(30_000)
            for (action in listOf(CampAction.NEXT, CampAction.PREVIOUS)) {
                kit.heard.clear()
                kit.sim["wren"].camp.control(action)
                wait(23_000)
                assertTrue(kit.heard.zipWithNext().maxOf { (a, b) -> b.atMs - a.atMs } < 1_000, "$output $action: ${kit.heard.zipWithNext().maxBy { (a, b) -> b.atMs - a.atMs }}")
                kit.assertInStep(forMs = 3_000, "$output $action")
            }
            loop.cancel()
        }
    }

    @Test
    fun `a locked iPhone sounds the Camp's place to 20 ms over every output however iOS stamps a render`() = runTest {
        val offMs = stamped.filter { it.ioMs == 93L }.associateWith { output ->
            val kit = IPhone(this, camped(own = setOf("kit")), output = output)
            val loop = kit.follows()
            wait(40_000)
            loop.cancel()
            kit.heard.filter { it.atMs > testScheduler.currentTime - 20_000 }.map { it.earAheadMs ?: Long.MAX_VALUE }.let { it.min()..it.max() }
        }
        assertEquals(emptyMap(), offMs.filterValues { it.first <= -20 || it.last >= 20 })
    }

    @Test
    fun `a locked iPhone's start over a slow Bluetooth speaker is led by all of its time`() = runTest {
        val kit = IPhone(this, camped(own = setOf("kit")), output = Output(93, 260))
        kit.follows()
        wait(30_000)
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(20_000)
        // Two buffers till its first sample, less what of one was gone, and the way to the speaker: under the 600 ms a lead goes to.
        assertTrue(kit.follower.leadMs(CampSeek.START) in 520L until 600, "${kit.follower.leadMs(CampSeek.START)} ms")
    }
}

/** What the speed unit reads ahead at speed 1: AvNodeGraph.ios.kt's LOOK_AHEAD and LOOK_AHEAD_AT_RATE at 48 kHz, copied, as no test on the JVM sees them. */
private const val LOOK_AHEAD_US: Long = (2_048 + 1_536) * 1_000_000L / 48_000

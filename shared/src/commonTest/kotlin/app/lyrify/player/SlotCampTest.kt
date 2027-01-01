package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.huddle.CORRECT_FROM_MS
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampPlace
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CampSim
import app.lyrify.huddle.CampSim.Companion.bell
import app.lyrify.huddle.CampSim.Companion.lantern
import app.lyrify.huddle.CampSim.Companion.playing
import app.lyrify.huddle.CampSim.Companion.refs
import app.lyrify.huddle.CampSim.Companion.wait
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Messages
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.campPlace
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.settings.CampSettings
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Kit's iPhone in a Camp with Wren through the Camp's own calls: [SlotCamp] over the real [SlotEngine], queues and
 * [PhoneStates], its fake graph rendering by the test's clock. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SlotCampTest {
    /** Wired as IosPlayerGraph wires one, with the songs of [has] on it. */
    private inner class IPhone(private val scope: TestScope, val sim: CampSim, has: List<Int> = refs.indices.toList(), immediate: Boolean = false) {
        /** The player's work: queued, or as the app's Main.immediate does it, at once, also inside the engine's own call. */
        private val own: CoroutineScope = if (immediate) CoroutineScope(scope.backgroundScope.coroutineContext + UnconfinedTestDispatcher(scope.testScheduler)) else scope.backgroundScope
        val songs: List<Song> = refs.zip(listOf(lantern.durationMs, bell.durationMs, 180_000L, 180_000L)) { ref, ms -> song("Music/Harbour Glass/${ref.path.substringAfterLast('/')}", durationMs = ms).copy(ref = ref) }
        val camp: Camp = sim["kit"].camp
        val link = sim["kit"].link
        val graph = SlotEngineTest.FakeNodeGraph().apply {
            pathDelayUs = 40_000
            prepareMs = 80
            has.forEach { formats[refs[it].path] = SongFormat(48_000, songs[it].durationMs * 48) }
        }
        val library = MutableStateFlow<Library?>(Library.of(has.map(songs::get), Settings()))
        val core = PlayerCore(QueuePlaceTest.Files(), own, { scope.testScheduler.currentTime })
        val engine: SlotEngine = SlotEngine(graph, object : SlotListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                if (core.book.value.current?.items?.any { it.uid == uid } == true && !lap) core.change { it.at(uid, core.now()) }
                slot.stir()
            }

            override fun onPlayingChanged(playing: Boolean) = slot.stir()

            override fun onEnded() {
                if (!slot.following) if (engine.loaded.isEmpty()) states.emptied() else states.pause()
                slot.stir()
            }
        }) { slot.following }

        /** The speed the Camp asks for. */
        val speed = MutableStateFlow<Speed?>(null)
        val slot = SlotCamp(
            camp,
            engine,
            core,
            { states },
            library,
            flowOf(listOf(refs[1])),
            hashOf = { song -> HASHES[refs.indexOf(song.ref)] },
            preferred = { false },
            lateMs = { 0 },
            own,
            sim["kit"].bootMs,
            awakeNs = { scope.testScheduler.currentTime * 1_000_000 },
            speed,
        )

        /** Another app's sound plays: a session made KJB's stops it. */
        var others = false

        private var inCall = false

        /** The songs' folder is away: the queue finds none of them. */
        var away = false

        /** Whether each Play iOS refused was tapped in KJB, in front still. */
        val refused = mutableListOf<Boolean>()

        /** How often the session went back. */
        var given = 0
        var tasked = false

        /** What is left of iOS's time, at first as long as it gives. */
        var taskMs = 30_000L
        private var ticks: Job? = null
        val states: PhoneStates = PhoneStates(
            engine,
            object : Phone {
                override val othersSound get() = others
                override val output = OutputKey(OutputKind.WIRED)
                override val taskLeftMs get() = taskMs

                override fun activate(): Boolean {
                    if (!inCall) others = false
                    return !inCall
                }

                override fun deactivate() {
                    given++
                }

                override fun beginTask() {
                    tasked = true
                }

                override fun endTask() {
                    tasked = false
                }
            },
            own,
            player = { play ->
                engine.setPlayWhenReady(play)
                if (play) {
                    ticks?.cancel()
                    ticks = own.launch { engine.keepTicking() }
                }
            },
            rebuild = {},
            refused = { refused += states.tappedInFront },
            nowMs = { scope.testScheduler.currentTime },
            log = {},
            camp = slot,
        )

        private val bridge = QueueBridge(engine, following = { slot.following }, liveCamp = { slot.liveCamp.value }) { states.pause() }

        init {
            slot.connect()
            own.launch { combine(core.ready.filter { it }, core.book) { _, book -> book }.collect(::sync) }
            scope.backgroundScope.launch {
                while (true) {
                    delay(10)
                    graph.advance(10)
                }
            }
            scope.runCurrent()
        }

        fun sync(book: QueueBook) = bridge.sync(book) { ref -> songs.firstOrNull { it.ref == ref && !away } }

        val playing: String? get() = core.book.value.current?.items?.firstOrNull { it.uid == engine.loaded.getOrNull(engine.index) }?.song?.path
        private val place: CampPlace? get() = camp.serverNow()?.let { now -> camp.view.value.timeline?.let { campPlace(it, now) } }

        /** Its own queue of the four songs, the first heard for 10 s. */
        fun playsOwn() {
            core.change { it.play(refs, 0, QueueSource(SourceKind.SONGS, "songs", ""), core.now()).book }
            scope.runCurrent()
            states.play()
            scope.wait(10_000)
        }

        fun next() = personMove(CampAction.NEXT, null, core, engine, slot::tap)

        fun previous() = personMove(CampAction.PREVIOUS, null, core, engine, slot::tap)

        fun seekTo(positionMs: Long) = personMove(CampAction.SEEK, positionMs, core, engine, slot::tap)

        /** The person takes the song playing out of the queue. */
        fun removesPlaying() = core.change { book -> book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book }

        /** Out of the front and back: from then on the Camp's own Play leaves another app its sound. */
        fun leftAndBack() {
            states.inFront(false)
            states.inFront(true)
        }

        fun callBegins() {
            inCall = true
            graph.stopItself()
            states.interruptionBegan(outputLost = false)
        }

        fun callEnds(mayResume: Boolean) {
            inCall = false
            states.interruptionEnded(mayResume)
        }

        /** A call that ends with no leave to resume: nothing sounds by itself then. */
        fun called() {
            callBegins()
            callEnds(mayResume = false)
        }

        fun assertInStep() {
            assertTrue(engine.isHeard, "heard")
            val at = assertNotNull(place, "the Camp's place")
            assertEquals(refs[HASHES.indexOf(at.hash)].path, playing)
            assertTrue(abs(engine.positionMs - at.positionMs) < CORRECT_FROM_MS, "${engine.positionMs} at ${at.positionMs}")
            assertEquals(1f, engine.campGain)
        }
    }

    private fun TestScope.sim() = CampSim(this, listOf("wren", "kit"), iphones = setOf("kit"), lengths = playing.queue.associate { (song, ref) -> ref to song.durationMs }, own = setOf("kit"))
        .also { it["wren"].player.mine = mapOf("h-lantern" to refs[0], "h-bell" to refs[1]) }

    /** Kit's iPhone, invited to Wren's Camp. */
    private suspend fun TestScope.invited(has: List<Int> = refs.indices.toList(), immediate: Boolean = false): IPhone {
        val sim = sim()
        sim["wren"].player.now = playing
        assertTrue(sim["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        return IPhone(this, sim, has, immediate)
    }

    private suspend fun IPhone.joins() = assertTrue(camp.join(sim["wren"].view.campId!!))

    /** Kit's iPhone listening for 15 s. */
    private suspend fun TestScope.listening(immediate: Boolean = false): IPhone = invited(immediate = immediate).also {
        it.joins()
        wait(15_000)
        it.assertInStep()
    }

    /** Kit's iPhone hosting its own queue's Camp for 15 s, Wren in it. */
    private suspend fun TestScope.hosting(immediate: Boolean = false): IPhone = IPhone(this, sim(), immediate = immediate).also {
        it.playsOwn()
        assertTrue(it.camp.start(listOf("f-wren"), CampSettings()))
        wait(5_000)
        assertTrue(it.sim["wren"].camp.join(it.camp.view.value.campId!!))
        wait(10_000)
        it.assertInStep()
        assertEquals(CampPhase.HOSTING, it.camp.view.value.phase)
    }

    /** On to the Camp's last song and past its end: silent for everyone, till it is played again (Previous). */
    private suspend fun TestScope.runsOut(kit: IPhone) {
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(bell.durationMs + 15_000)
        assertTrue(kit.sim["wren"].camp.ranOutAt())
        assertEquals(refs[1].path, kit.playing)
        assertFalse(kit.engine.isHeard)
    }

    /** Listening in the background, then in a Camp out of songs for a minute. */
    private suspend fun TestScope.silentInBackground(): IPhone = listening().also {
        it.states.inFront(false)
        wait(5_000)
        it.assertInStep()
        runsOut(it)
        wait(45_000)
        assertEquals(CampPhase.LISTENING, it.camp.view.value.phase)
    }

    /** The Camp of [host] ran out of songs, then [quiet] befell Kit's iPhone, and the Camp goes on from its song before the last: Kit's iPhone alone is silent. */
    private suspend fun TestScope.goesOnWithout(kit: IPhone, host: Camp, quiet: () -> Unit) {
        assertTrue(host.ranOutAt())
        assertFalse(kit.engine.isHeard)
        quiet()
        wait(1_000)
        assertTrue(host.changeRules(CampSettings(CampControl.EVERYONE)))
        wait(1_000)
        val wren = kit.sim["wren"].camp
        wren.control(CampAction.PREVIOUS)
        wait(1_000)
        wren.control(CampAction.PREVIOUS)
        wait(5_000)
        assertFalse(host.ranOutAt())
        assertFalse(kit.engine.isHeard || kit.engine.playWhenReady, "still silent")
        assertNull(kit.camp.view.value.away)
    }

    /** Kit hosts, on their last song and past its end. */
    private suspend fun TestScope.hostRanOut(immediate: Boolean = false): IPhone = hosting(immediate).also {
        repeat(3) { _ ->
            it.next()
            wait(5_000)
        }
        it.seekTo(170_000)
        wait(25_000)
    }

    @Test
    fun `a song this phone played before in the Camp is heard here when it is added again once the Camp ran out`() = runTest {
        suspend fun addedAgain(kit: IPhone, what: String) {
            assertTrue(kit.camp.add(listOf(refs[0])), what)
            wait(10_000)
            assertNull(kit.camp.view.value.away, what)
            kit.assertInStep()
            assertEquals(refs[0].path, kit.playing, what)
        }
        for (immediate in listOf(false, true)) {
            val host = hostRanOut(immediate)
            assertTrue(host.camp.ranOutAt())
            addedAgain(host, "a host, immediate $immediate")
        }
        val member = listening()
        runsOut(member)
        assertTrue(member.sim["wren"].camp.changeRules(CampSettings(CampControl.EVERYONE)))
        wait(1_000)
        addedAgain(member, "a member")
    }

    @Test
    fun `the Camp's last song taken out by its host is silent here and the next one added is heard`() = runTest {
        for (hosts in listOf(true, false)) {
            val kit = if (hosts) hosting() else listening()
            val host = if (hosts) kit.camp else kit.sim["wren"].camp
            repeat(if (hosts) 3 else 1) {
                host.control(CampAction.NEXT)
                wait(5_000)
            }
            kit.assertInStep()
            assertTrue(host.remove(host.queue().single().first.id, now = true), "hosts $hosts")
            wait(5_000)
            assertTrue(host.ranOutAt(), "hosts $hosts")
            assertFalse(kit.engine.isHeard, "hosts $hosts")
            assertNull(kit.camp.view.value.away, "hosts $hosts")
            assertTrue(host.changeRules(CampSettings(CampControl.EVERYONE)))
            wait(1_000)
            assertTrue(kit.camp.add(listOf(refs[0])), "hosts $hosts")
            wait(10_000)
            kit.assertInStep()
        }
    }

    @Test
    fun `a member who empties the queue here steps out and nothing sounds till a Rejoin`() = runTest {
        val kit = listening()
        kit.core.change { book -> book.removeUids(book.currentId!!, book.current!!.items.map { it.uid }) }
        wait(10_000)
        assertEquals(StepOut.OWN, kit.camp.view.value.away)
        assertFalse(kit.engine.playWhenReady)
        kit.camp.rejoin()
        wait(10_000)
        kit.assertInStep()
    }

    @Test
    fun `the last song of a member's own queue taken out while the Camp is live stops the player`() = runTest {
        val kit = listening()
        kit.core.change { it.play(refs.take(2), 1, QueueSource(SourceKind.SONGS, "songs", ""), kit.core.now()).book }
        wait(5_000)
        assertEquals(StepOut.OWN, kit.camp.view.value.away)
        assertTrue(kit.engine.isHeard)
        kit.removesPlaying()
        wait(5_000)
        assertEquals(refs[0].path, kit.playing)
        assertFalse(kit.engine.playWhenReady)
    }

    @Test
    fun `the last song of a member's own queue that plays on for a Camp's song not here stops the player as it is taken out`() = runTest {
        val kit = invited(has = listOf(2, 3))
        kit.core.change { it.play(refs.drop(2), 1, QueueSource(SourceKind.SONGS, "songs", ""), kit.core.now()).book }
        runCurrent()
        kit.states.play()
        wait(5_000)
        kit.joins()
        wait(10_000)
        assertTrue(kit.camp.view.value.filling)
        assertTrue(kit.engine.isHeard)
        assertEquals(refs[3].path, kit.playing)
        kit.removesPlaying()
        wait(10_000)
        assertEquals(refs[2].path, kit.playing)
        assertFalse(kit.engine.playWhenReady)
    }

    /** In the Camp, its song not here: the last of this phone's own [songs] plays on. */
    private suspend fun TestScope.listensOn(songs: List<SongRef>): IPhone = invited(has = listOf(2, 3)).also { kit ->
        kit.core.change { it.play(songs, songs.lastIndex, QueueSource(SourceKind.SONGS, "songs", ""), kit.core.now()).book }
        runCurrent()
        kit.states.play()
        wait(5_000)
        kit.joins()
        wait(10_000)
        assertTrue(kit.camp.view.value.filling)
        assertTrue(kit.engine.isHeard)
    }

    @Test
    fun `a member's own last song taken out while it plays on for a Camp's song not here is their Pause till their Play or a Rejoin`() = runTest {
        val ways = mapOf<String, (QueueBook) -> QueueBook>(
            "removed" to { it.remove(it.currentId!!, it.current!!.current!!.uid)!!.book },
            "trashed" to { it.forget(setOf(refs[3].path)) },
            "by a controller" to { it.removeUids(it.currentId!!, setOf(it.current!!.current!!.uid)) },
        )
        for (songs in listOf(listOf(refs[3]), refs.drop(2))) for ((way, takes) in ways) for (rejoins in listOf(false, true)) {
            val what = "$way, of ${songs.size}, rejoins $rejoins"
            val kit = listensOn(songs)
            kit.core.change(takes)
            wait(10_000)
            assertFalse(kit.engine.playWhenReady, what)
            assertEquals(StepOut.PAUSED, kit.camp.view.value.away, what)
            if (rejoins) kit.camp.rejoin() else kit.states.play()
            wait(10_000)
            assertNull(kit.camp.view.value.away, what)
            assertTrue(kit.engine.isHeard, what)
        }
    }

    @Test
    fun `a Play straight after a member's own only song is taken out is not undone by the Pause told after it`() = runTest {
        val kit = listensOn(listOf(refs[3]))
        val told = mutableListOf<StepOut?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { kit.camp.view.map { it.away }.distinctUntilChanged().collect { told += it } }
        kit.removesPlaying()
        // The player is stopped in that same call, as in the app; the follower has its turn only after the Play.
        kit.sync(kit.core.book.value)
        kit.states.play()
        assertFalse(kit.engine.playWhenReady, "waits for a song")
        wait(10_000)
        assertEquals(listOf(null, StepOut.PAUSED, null), told)
        assertTrue(kit.engine.isHeard)
    }

    @Test
    fun `the only song of a queue left from an earlier Camp taken out while it plays on in another Camp is their Pause till their Play`() = runTest {
        val whistle = CardSong("Tin Whistle", "Kit Calloway", "Harbour Glass", 180_000)
        val sim = sim()
        val wren = sim["wren"]
        wren.player.mine += "h-whistle" to refs[3]
        wren.player.now = CampNow(whistle, "h-whistle", 10_000, true, emptyList(), queue = listOf(whistle to refs[3]))
        assertTrue(wren.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val kit = IPhone(this, sim, has = listOf(2, 3))
        kit.joins()
        wait(15_000)
        kit.assertInStep()
        val earlier = wren.view.campId!!
        wren.camp.end()
        wait(2_000)
        wren.player.now = playing
        assertTrue(wren.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        kit.joins()
        wait(10_000)
        assertTrue(kit.camp.view.value.filling && kit.engine.isHeard)
        val left = kit.core.book.value.current!!
        assertEquals(listOf(refs[3]) to earlier, left.items.map { it.song } to left.source.key)
        assertTrue(earlier != kit.slot.liveCamp.value, "another Camp")
        kit.removesPlaying()
        wait(10_000)
        assertFalse(kit.engine.playWhenReady)
        assertEquals(StepOut.PAUSED, kit.camp.view.value.away)
        kit.states.play()
        wait(10_000)
        assertNull(kit.camp.view.value.away)
        assertTrue(kit.engine.isHeard)
    }

    @Test
    fun `the file of a member's own last song gone from the phone is no Pause of theirs`() = runTest {
        for (songs in listOf(listOf(refs[3]), refs.drop(2))) {
            val kit = listensOn(songs)
            kit.away = true
            kit.sync(kit.core.book.value)
            wait(1_000)
            kit.away = false
            kit.sync(kit.core.book.value)
            wait(10_000)
            assertNull(kit.camp.view.value.away, "of ${songs.size}")
            assertTrue(kit.engine.isHeard, "of ${songs.size}")
        }
    }

    @Test
    fun `a song added in a call to a Camp that ran out is heard once the call is over and with no leave to resume once KJB is opened`() = runTest {
        for (mayResume in listOf(true, false)) {
            val kit = listening()
            runsOut(kit)
            assertTrue(kit.sim["wren"].camp.changeRules(CampSettings(CampControl.EVERYONE)))
            wait(1_000)
            kit.callBegins()
            wait(5_000)
            assertTrue(kit.camp.add(listOf(refs[0])), "leave $mayResume")
            wait(10_000)
            assertFalse(kit.engine.isHeard, "leave $mayResume, in the call")
            kit.callEnds(mayResume)
            wait(10_000)
            if (!mayResume) {
                assertFalse(kit.engine.isHeard, "by itself")
                kit.leftAndBack()
                wait(10_000)
            }
            kit.assertInStep()
        }
    }

    @Test
    fun `a member who empties the queue in a call hears nothing at its end nor of the queue put on after it`() = runTest {
        val kit = listening()
        kit.callBegins()
        wait(5_000)
        kit.core.change { book -> book.removeUids(book.currentId!!, book.current!!.items.map { it.uid }) }
        wait(5_000)
        assertEquals(StepOut.OWN, kit.camp.view.value.away)
        kit.core.change { book -> book.playNext(listOf(refs[2]), pickedSource(""), kit.core.now())!!.book }
        wait(5_000)
        kit.callEnds(mayResume = true)
        wait(10_000)
        assertEquals(refs[2].path, kit.playing)
        assertFalse(kit.engine.playWhenReady)
    }

    @Test
    fun `a Leave in a call lets the queue left play on once the call is over`() = runTest {
        val kit = listening()
        kit.callBegins()
        wait(5_000)
        assertTrue(kit.camp.leave())
        wait(5_000)
        assertFalse(kit.engine.isHeard)
        kit.callEnds(mayResume = true)
        wait(5_000)
        assertTrue(kit.engine.isHeard)
        assertEquals(refs[0].path, kit.playing)
        assertEquals(1f, kit.engine.campGain)
    }

    @Test
    fun `a song put on that cannot be read just as the Camp ends here is not waited for`() = runTest {
        assertEquals(emptyList<String>(), goesOnAsTheCampEnds { kit ->
            kit.graph.formats.remove(refs[3].path)
            kit.core.change { it.play(listOf(refs[3]), 0, QueueSource(SourceKind.SONGS, "songs", ""), kit.core.now()).book }
        })
    }

    @Test
    fun `the last song taken out just as the Camp ends here stops the player`() = runTest {
        assertEquals(emptyList<String>(), goesOnAsTheCampEnds { it.removesPlaying() })
    }

    @Test
    fun `a held start whose output changes behind the front has its song on the slot that plays once let go`() = runTest {
        // Silent already, it holds the start for all of the time the Camp leaves its phones.
        val kit = silentInBackground()
        kit.sim["wren"].camp.control(CampAction.PREVIOUS)
        var waited = 0
        while (!kit.engine.campHolding && waited++ < 500) wait(10)
        assertTrue(kit.engine.campHolding, "no start held")
        kit.graph.stopItself()
        kit.states.configurationChanged()
        wait(PhoneStates.SETTLE_MS)
        assertEquals(true to true, kit.engine.campHolding to kit.engine.running, "held on a graph the Camp's silence started again")
        assertNull(kit.graph.earMs(), "heard before its let-go")
        wait(5_000)
        kit.assertInStep()
        assertEquals(1, kit.graph.scheduled(0).size, "the slot that plays holds no song: silence that reads as heard")
    }

    @Test
    fun `a held start whose output changes just as its song is scheduled has the song on the slot that plays once let go`() = runTest {
        for (behind in listOf(true, false)) {
            val kit = if (behind) silentInBackground() else listening().also { runsOut(it) }
            kit.graph.stopsScheduled = true
            kit.sim["wren"].camp.control(CampAction.PREVIOUS)
            var waited = 0
            while (kit.graph.stopsScheduled && waited++ < 500) wait(10)
            assertTrue(kit.engine.campHolding && !kit.graph.stopsScheduled, "no song scheduled for a held start, behind the front: $behind")
            assertEquals(false to 0, kit.engine.running to kit.graph.scheduled(0).size, "started with nothing scheduled, behind the front: $behind")
            kit.states.configurationChanged()
            wait(PhoneStates.SETTLE_MS)
            assertEquals(true to 1, kit.engine.running to kit.graph.scheduled(0).size, "not ready for its let-go, behind the front: $behind")
            assertNull(kit.graph.earMs(), "heard before its let-go, behind the front: $behind")
            kit.graph.calls.clear()
            waited = 0
            while (kit.engine.campHolding && waited++ < 500) wait(10)
            assertEquals(listOf("play 0 now"), kit.graph.calls, "behind the front: $behind")
            wait(100)
            kit.assertInStep()
            assertEquals(1, kit.graph.scheduled(0).size, "the slot that plays holds no song: silence that reads as heard, behind the front: $behind")
        }
    }

    @Test
    fun `a Camp that ends in a held start on no song does not play the person's songs as their folder comes back`() = runTest {
        val kit = invited()
        kit.away = true
        kit.joins()
        wait(5_000)
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(10_000)
        assertEquals(emptyList(), kit.engine.loaded)
        assertTrue(kit.engine.campHolding && kit.engine.playWhenReady, "held on no song")
        kit.sim["wren"].camp.end()
        wait(1_000)
        assertEquals(true to false, kit.engine.loaded.isEmpty() to kit.engine.playWhenReady, "paused as the Camp ends, on no song still")
        kit.away = false
        kit.sync(kit.core.book.value)
        wait(5_000)
        assertTrue(kit.engine.loaded.isNotEmpty())
        assertFalse(kit.engine.playWhenReady || kit.engine.isHeard)
    }

    @Test
    fun `the Camp is heard again on a Rejoin after a step out in a held start on no song`() = runTest {
        for (why in listOf(StepOut.OWN, StepOut.PAUSED)) {
            val kit = invited()
            kit.away = true
            kit.joins()
            wait(5_000)
            kit.sim["wren"].camp.control(CampAction.NEXT)
            wait(10_000)
            assertTrue(kit.engine.loaded.isEmpty() && kit.engine.campHolding && kit.engine.playWhenReady, "$why: held on no song")
            assertTrue(kit.camp.stepOut(why))
            wait(1_000)
            assertFalse(kit.engine.playWhenReady, "$why: the player waits for no song of its own")
            kit.away = false
            kit.sync(kit.core.book.value)
            kit.camp.rejoin()
            wait(10_000)
            assertNull(kit.camp.view.value.away, "$why")
            kit.assertInStep()
        }
    }

    /** The ends of a Camp after which the player still means to play, [does] done in the very moment the Camp ends here. */
    private suspend fun TestScope.goesOnAsTheCampEnds(does: (IPhone) -> Unit): List<String> {
        val ends = listOf<Pair<String, suspend (IPhone) -> Unit>>(
            "End" to { it.camp.end() },
            "Leave" to { it.camp.leave() },
            "the host's End" to { it.sim["wren"].camp.end() },
        )
        val goesOn = ArrayList<String>()
        for (immediate in listOf(false, true)) {
            for ((end, over) in ends) {
                val hosts = end == "End"
                val kit = if (hosts) hosting(immediate) else listening(immediate)
                repeat(if (hosts) 3 else 1) {
                    (if (hosts) kit.camp else kit.sim["wren"].camp).control(CampAction.NEXT)
                    wait(5_000)
                }
                kit.assertInStep()
                // The Camp ends on a thread of its own. Only with the player's work queued is the edit through before the loop hears of the end.
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                    kit.camp.view.first { it.phase !in Camp.LIVE }
                    does(kit)
                    kit.sync(kit.core.book.value)
                }
                over(kit)
                wait(5_000)
                assertFalse(kit.slot.following)
                if (kit.engine.playWhenReady) goesOn += "$end, immediate $immediate"
            }
        }
        return goesOn
    }

    @Test
    fun `a host's taps that move the Camp are heard here too over another app's sound`() = runTest {
        val taps = listOf<Pair<String, suspend (IPhone) -> Unit>>(
            "Next" to { it.next() },
            "Previous" to { it.previous() },
            "a seek" to { it.seekTo(60_000) },
            "the Camp screen's Next" to { it.camp.control(CampAction.NEXT) },
            "a tap on a queue row" to { assertTrue(it.camp.pick(it.camp.queue()[1].first.id)) },
            "Play for everyone" to { assertTrue(it.camp.playNow(listOf(refs[0]))) },
            "Skip as a member asks" to {
                assertTrue(it.camp.changeRules(CampSettings()))
                wait(1_000)
                assertTrue(it.sim["wren"].camp.askSkip())
                wait(1_000)
                it.camp.answerSkip(true)
            },
        )
        for ((what, tap) in taps) {
            val kit = hostRanOut()
            goesOnWithout(kit, kit.camp) {
                kit.leftAndBack()
                kit.others = true
            }
            assertTrue(kit.others, what)
            tap(kit)
            wait(10_000)
            assertTrue(kit.engine.isHeard, what)
            kit.assertInStep()
        }
    }

    @Test
    fun `a song added to a Camp that ran out is heard here over another app's sound and one added while it plays leaves the other app on`() = runTest {
        for (hosts in listOf(true, false)) {
            suspend fun ranOut() = if (hosts) hostRanOut() else listening().also { runsOut(it) }
            suspend fun IPhone.camps() = if (hosts) camp else sim["wren"].camp.also { assertTrue(it.changeRules(CampSettings(CampControl.EVERYONE))) }
            fun IPhone.otherApp() {
                leftAndBack()
                others = true
            }

            val out = ranOut()
            assertTrue(out.camps().ranOutAt())
            out.otherApp()
            wait(1_000)
            assertTrue(out.others, "hosts $hosts")
            assertTrue(out.camp.add(listOf(refs[0])))
            wait(10_000)
            assertTrue(out.engine.isHeard, "hosts $hosts")
            out.assertInStep()
            assertEquals(refs[0].path, out.playing)

            val on = ranOut()
            goesOnWithout(on, on.camps()) { on.otherApp() }
            assertTrue(on.camp.add(listOf(refs[0])))
            assertFalse(on.states.campPlay(), "hosts $hosts, while it plays")
            wait(5_000)
            assertTrue(on.others, "hosts $hosts, while it plays")
        }
    }

    @Test
    fun `a host's Next from the lock screen is heard after a call that ended with no leave to resume`() = runTest {
        for (immediate in listOf(false, true)) {
            val kit = hostRanOut(immediate)
            goesOnWithout(kit, kit.camp) {
                kit.states.inFront(false)
                kit.called()
            }
            kit.next()
            wait(10_000)
            kit.assertInStep()
        }
    }

    @Test
    fun `a member's taps ask for KJB's sound only when the Camp takes them and a Pause never does`() = runTest {
        val taps = listOf<suspend (Camp) -> Unit>(
            { it.control(CampAction.NEXT) },
            { it.control(CampAction.PLAY) },
            { assertTrue(it.pick(it.view.value.state!!.next.first().hash, 0)) },
        )
        for ((at, tap) in taps.withIndex()) {
            val kit = listening()
            runsOut(kit)
            val wren = kit.sim["wren"].camp
            goesOnWithout(kit, wren) {
                kit.leftAndBack()
                kit.others = true
            }
            kit.camp.control(CampAction.PAUSE)
            assertFalse(kit.states.campPlay(), "after a Pause")
            wait(1_000)
            assertTrue(wren.changeRules(CampSettings()))
            wait(1_000)
            kit.next()
            assertFalse(kit.states.campPlay(), "after a Next of its own")
            kit.camp.control(CampAction.NEXT)
            assertFalse(kit.states.campPlay(), "after a Next the Camp refused")
            assertFalse(kit.camp.pick(kit.camp.view.value.state!!.next.first().hash, 0))
            assertFalse(kit.states.campPlay(), "after a queue row the Camp refused")
            assertFalse(kit.camp.pick(1))
            assertFalse(kit.states.campPlay(), "after a host's queue row")
            wait(5_000)
            assertTrue(kit.others, "the other app plays on")
            assertFalse(kit.engine.isHeard)
            assertTrue(wren.changeRules(CampSettings(CampControl.EVERYONE)))
            wait(1_000)
            tap(kit.camp)
            wait(10_000)
            assertTrue(kit.engine.isHeard, "tap $at")
            kit.assertInStep()
        }
    }

    @Test
    fun `a host's Keep and Pause do not ask for KJB's sound`() = runTest {
        val kit = hostRanOut()
        goesOnWithout(kit, kit.camp) {
            kit.leftAndBack()
            kit.others = true
        }
        assertTrue(kit.camp.changeRules(CampSettings()))
        wait(1_000)
        assertTrue(kit.sim["wren"].camp.askSkip())
        wait(1_000)
        assertTrue(kit.camp.view.value.skipAsks.isNotEmpty())
        kit.camp.answerSkip(false)
        assertTrue(kit.camp.view.value.skipAsks.isEmpty())
        assertFalse(kit.states.campPlay(), "after Keep")
        kit.camp.control(CampAction.PAUSE)
        assertFalse(kit.states.campPlay(), "after a Pause")
        assertTrue(kit.others)
    }

    @Test
    fun `a tap on Join asks for the sound before the Camp is live here`() = runTest {
        val kit = invited()
        kit.leftAndBack()
        kit.others = true
        var played: Boolean? = null
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            kit.camp.view.first { it.phase in Camp.LIVE }
            played = kit.states.campPlay()
        }
        kit.joins()
        assertEquals(true, played)
    }

    @Test
    fun `a book has no Next and no Previous here but a seek`() = runTest {
        val kit = IPhone(this, sim())
        kit.core.change { it.play(refs, 1, QueueSource(SourceKind.BOOK, "book", ""), kit.core.now()).book }
        runCurrent()
        kit.next()
        wait(1_000)
        assertEquals(refs[1].path, kit.playing, "after Next")
        kit.previous()
        wait(1_000)
        assertEquals(refs[1].path, kit.playing, "after Previous")
        kit.seekTo(60_000)
        assertEquals(60_000, kit.engine.positionMs)
    }

    @Test
    fun `a Pause from the lock screen and KJB opened at once cuts none of its last sound in a Camp or with none`() = runTest {
        for (inCamp in listOf(true, false)) {
            val kit = if (inCamp) listening() else IPhone(this, sim()).also { it.playsOwn() }
            kit.states.inFront(false)
            kit.states.pause()
            wait(20)
            kit.states.inFront(true)
            wait(kit.engine.restInMs - 30)
            assertTrue(kit.graph.running, "in a Camp $inCamp")
            wait(1_000)
            assertFalse(kit.graph.running, "in a Camp $inCamp")
        }
    }

    @Test
    fun `a tap on Join plays the Camp's song in step over another app's sound`() = runTest {
        val kit = invited()
        kit.leftAndBack()
        kit.others = true
        kit.joins()
        wait(15_000)
        kit.assertInStep()
        assertTrue(kit.slot.following)
        assertEquals(kit.camp.view.value.campId, assertNotNull(kit.slot.liveCamp.value))
        assertNotNull(kit.speed.value)
    }

    @Test
    fun `a tap on Rejoin plays the Camp's song in step over another app's sound`() = runTest {
        val kit = listening()
        kit.states.pause()
        wait(2_000)
        assertEquals(StepOut.PAUSED, kit.camp.view.value.away)
        kit.leftAndBack()
        kit.others = true
        kit.camp.rejoin()
        wait(15_000)
        kit.assertInStep()
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
    }

    @Test
    fun `a Play from the lock screen is back in step and lets the Camp stop no other app later`() = runTest {
        val kit = listening()
        kit.states.pause()
        wait(2_000)
        kit.states.inFront(false)
        kit.states.play()
        wait(15_000)
        kit.assertInStep()
        // On by itself to the end of the Camp's last song: no start of the Camp's own meanwhile.
        wait(lantern.durationMs + bell.durationMs)
        assertTrue(kit.sim["wren"].camp.ranOutAt())
        assertFalse(kit.engine.isHeard)
        kit.others = true
        kit.sim["wren"].camp.control(CampAction.PREVIOUS)
        wait(15_000)
        assertTrue(kit.others)
        assertFalse(kit.engine.playWhenReady)
    }

    @Test
    fun `a Camp started here hosts the song playing and a Rejoin after its own Pause plays over another app's sound`() = runTest {
        val kit = IPhone(this, sim())
        kit.playsOwn()
        kit.leftAndBack()
        assertTrue(kit.camp.start(listOf("f-wren"), CampSettings()))
        wait(10_000)
        kit.assertInStep()
        assertEquals(CampPhase.HOSTING, kit.camp.view.value.phase)
        assertEquals(refs[0].path, kit.playing)
        kit.states.pause()
        wait(3_000)
        assertEquals(StepOut.PAUSED, kit.camp.view.value.away)
        kit.leftAndBack()
        kit.others = true
        kit.camp.rejoin()
        wait(10_000)
        kit.assertInStep()
        assertEquals(CampPhase.HOSTING, kit.camp.view.value.phase)
    }

    @Test
    fun `a Camp started while paused plays over another app's sound`() = runTest {
        val kit = IPhone(this, sim())
        kit.playsOwn()
        kit.states.pause()
        wait(1_000)
        kit.leftAndBack()
        kit.others = true
        assertTrue(kit.camp.start(listOf("f-wren"), CampSettings()))
        wait(10_000)
        kit.assertInStep()
    }

    @Test
    fun `a Camp started while paused in a call says once that it is refused and one joined says nothing and both are heard once the call is over`() = runTest {
        val host = IPhone(this, sim())
        host.playsOwn()
        host.states.pause()
        val member = invited()
        for ((kit, says) in listOf(host to listOf(true), member to emptyList())) {
            kit.callBegins()
            if (kit === host) assertTrue(kit.camp.start(listOf("f-wren"), CampSettings())) else kit.joins()
            wait(15_000)
            assertFalse(kit.engine.isHeard || kit.engine.playWhenReady, "in the call")
            assertNull(kit.camp.view.value.away)
            assertEquals(says, kit.refused)
            kit.callEnds(mayResume = true)
            wait(15_000)
            kit.assertInStep()
            assertEquals(says, kit.refused)
        }
    }

    @Test
    fun `a Camp started while paused whose engine never starts says so once`() = runTest {
        for (immediate in listOf(false, true)) {
            val kit = IPhone(this, sim(), immediate = immediate)
            kit.playsOwn()
            kit.states.pause()
            wait(1_000)
            kit.graph.stopItself()
            kit.graph.refuses = true
            assertTrue(kit.camp.start(listOf("f-wren"), CampSettings()))
            wait(60_000)
            assertFalse(kit.engine.isHeard)
            assertEquals(listOf(true), kit.refused)
        }
    }

    @Test
    fun `a host's Next and Previous and seek here move the Camp for everyone`() = runTest {
        for (immediate in listOf(false, true)) {
            val kit = hosting(immediate)
            kit.next()
            wait(15_000)
            assertEquals(refs[1].path, kit.playing)
            kit.assertInStep()
            assertEquals("h-bell", kit.sim["wren"].view.state?.hash, "Wren's Camp")
            assertTrue(kit.core.book.value.current!!.items.none { it.theirs }, "this host's own songs")
            kit.seekTo(60_000)
            wait(5_000)
            kit.assertInStep()
            assertTrue(kit.engine.positionMs in 64_000..66_000, "${kit.engine.positionMs}")
            kit.previous()
            wait(15_000)
            assertEquals("h-bell", kit.sim["wren"].view.state?.hash, "Previous past a song's first seconds starts it again")
            assertTrue(kit.engine.positionMs in 13_000..16_000, "${kit.engine.positionMs}")
            kit.assertInStep()
        }
    }

    @Test
    fun `a host paused just for itself moves the Camp and stays paused`() = runTest {
        val kit = hosting()
        kit.states.pause()
        wait(3_000)
        assertEquals(StepOut.PAUSED, kit.camp.view.value.away)
        kit.next()
        wait(5_000)
        assertEquals("h-bell", kit.sim["wren"].view.state?.hash)
        assertFalse(kit.engine.playWhenReady)
    }

    @Test
    fun `a member's Next here moves this phone's player alone and the Camp's song comes back at once`() = runTest {
        val kit = listening()
        val state = kit.sim["wren"].view.state
        assertFalse(kit.slot.tap(CampAction.NEXT))
        kit.next()
        assertEquals(refs[1].path, kit.playing)
        wait(100)
        assertEquals(refs[0].path, kit.playing)
        wait(10_000)
        assertEquals(state?.hash, kit.sim["wren"].view.state?.hash)
        kit.assertInStep()
    }

    @Test
    fun `outside a Camp Next moves this phone's player`() = runTest {
        val kit = IPhone(this, sim())
        kit.playsOwn()
        kit.next()
        wait(1_000)
        assertEquals(refs[1].path, kit.playing)
        assertTrue(kit.engine.isHeard)
    }

    @Test
    fun `a new output's longer way to the ear is no slip for its first two seconds and is then taken back`() = runTest {
        val kit = listening()
        // The phone's first word on a new output is far off.
        kit.graph.pathDelayUs = 640_000
        kit.graph.calls.clear()
        kit.states.outputChanged(lost = false)
        repeat(19) {
            wait(100)
            assertEquals(1f, kit.engine.speed, "after ${it * 100 + 100} ms")
            if (it == 14) kit.graph.pathDelayUs = 240_000
        }
        assertEquals(emptyList(), kit.graph.calls, "nothing sought")
        wait(20_000)
        kit.assertInStep()
    }

    @Test
    fun `the song's own speed set as the Camp's end is told is the last one the player hears`() = runTest {
        val kit = listening()
        // On the iPhone's main thread the player's extras ([ExtrasDriver]) run inside the change that wakes them.
        backgroundScope.launch(Dispatchers.Unconfined) { kit.speed.collect { kit.engine.setSpeed(it?.speed ?: 1.5f, 1f, keepPitch = true) } }
        assertEquals(1f, kit.engine.speed)
        kit.camp.leave()
        wait(1_000)
        assertNull(kit.speed.value)
        assertEquals(1.5f, kit.engine.speed)
    }

    @Test
    fun `leaving the Camp plays on outside it at the song's own speed`() = runTest {
        val kit = listening()
        kit.camp.leave()
        wait(1_000)
        assertNull(kit.slot.liveCamp.value)
        assertNull(kit.speed.value)
        assertFalse(kit.slot.following)
        assertTrue(kit.engine.isHeard)
        assertEquals(1f, kit.engine.speed)
        assertEquals(1f, kit.engine.campGain)
    }

    @Test
    fun `the host's End lets the player go`() = runTest {
        val kit = listening()
        kit.sim["wren"].camp.end()
        wait(1_000)
        assertNull(kit.slot.liveCamp.value)
        assertFalse(kit.slot.following)
        assertTrue(kit.engine.isHeard)
    }

    @Test
    fun `with no network the Camp's song plays on and once back the host's Next is caught up`() = runTest {
        val kit = listening()
        kit.link.online = false
        wait(10_000)
        kit.assertInStep()
        kit.sim["wren"].camp.control(CampAction.NEXT)
        wait(10_000)
        assertEquals(refs[0].path, kit.playing)
        assertTrue(kit.engine.isHeard)
        kit.link.online = true
        wait(40_000)
        assertEquals(refs[1].path, kit.playing)
        kit.assertInStep()
    }

    @Test
    fun `in a Camp out of songs in the background KJB runs on in silence and the last one played again is heard in step`() = runTest {
        val kit = silentInBackground()
        assertTrue(kit.graph.running)
        assertEquals(0, kit.given)
        assertFalse(kit.tasked)
        kit.sim["wren"].camp.control(CampAction.PREVIOUS)
        wait(15_000)
        kit.assertInStep()
    }

    @Test
    fun `a Camp's song in the background that this iPhone cannot read keeps KJB in the Camp`() = runTest {
        val kit = silentInBackground()
        kit.graph.formats.clear()
        kit.sim["wren"].camp.control(CampAction.PREVIOUS)
        wait(60_000)
        assertFalse(kit.engine.isHeard)
        assertTrue(kit.graph.running)
        assertEquals(0, kit.given)
        assertFalse(kit.tasked)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        kit.states.inFront(true)
        wait(1_000)
        assertFalse("drop" in kit.link.thawCalls)
    }

    @Test
    fun `in the background KJB is told as kept going from a song into the Camp's silence and back with no gap and no more once it ends`() = runTest {
        val kit = listening()
        kit.states.inFront(false)
        val told = mutableListOf<Boolean>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { kit.engine.rendering.collect { told += it } }
        // Into the Camp's next song, past its end, and on.
        wait(150_000)
        assertEquals(refs[1].path, kit.playing)
        wait(bell.durationMs)
        assertFalse(kit.engine.isHeard)
        kit.sim["wren"].camp.control(CampAction.PREVIOUS)
        wait(15_000)
        kit.assertInStep()
        assertEquals(listOf(true), told)
        wait(bell.durationMs)
        assertFalse(kit.engine.isHeard)
        kit.sim["wren"].camp.end()
        wait(5_000)
        assertEquals(listOf(true, false), told)
    }

    @Test
    fun `a call in the Camp's silence tells at once that KJB is not kept going whether iOS stopped the graph before its notice or not`() = runTest {
        val kit = silentInBackground()
        assertTrue(kit.engine.rendering.value)
        for (stopped in listOf(true, false)) {
            if (stopped) kit.graph.running = false
            kit.states.interruptionBegan(outputLost = false)
            assertFalse(kit.engine.rendering.value, "in the call, stopped before: $stopped")
            wait(5_000)
            assertFalse(kit.engine.rendering.value, "later in the call, stopped before: $stopped")
            kit.states.interruptionEnded(mayResume = true)
            wait(1_000)
            assertTrue(kit.engine.rendering.value, "after the call, stopped before: $stopped")
        }
    }

    /** In the background, a call holding the sound. */
    private fun TestScope.calledInBackground(kit: IPhone) {
        kit.states.inFront(false)
        kit.callBegins()
        wait(5_000)
    }

    /** 20 s, iOS's time asserted to be kept while [kit]'s Camp is live. */
    private fun TestScope.partsInTime(kit: IPhone, what: String) = repeat(200) {
        if (kit.camp.view.value.phase in Camp.LIVE) assertTrue(kit.tasked, "$what: the task ended after ${it * 100} ms of the Camp's last jobs")
        wait(100)
    }

    @Test
    fun `a host's Camp goes to the member listening while a call still has the time for it and nothing plays here after it`() = runTest {
        val meanwhile = listOf<Pair<String, (IPhone) -> Unit>>(
            "the call goes on" to {},
            "it ends with leave to resume" to { it.callEnds(mayResume = true) },
            "it ends without" to { it.callEnds(mayResume = false) },
            "headphones out" to { it.states.outputChanged(lost = true) },
            "KJB opened" to { it.states.inFront(true) },
        )
        for (immediate in listOf(false, true)) for ((case, does) in meanwhile) {
            val what = "$case, immediate $immediate"
            val kit = hosting(immediate)
            calledInBackground(kit)
            kit.taskMs = PhoneStates.TASK_SPARE_MS + Camp.ACK_WAIT_MS + 1
            wait(2_000)
            assertEquals(emptyList(), kit.sim.net.signals(CampSignalType.HAND_OVER), "too soon")
            kit.taskMs--
            // While the hand-over is on its way.
            kit.link.slowMs = 2_000
            wait(1_500)
            does(kit)
            partsInTime(kit, what)
            assertEquals(1, kit.sim.net.signals(CampSignalType.HAND_OVER).size, what)
            assertEquals(CampPhase.HOSTING, kit.sim["wren"].view.phase, what)
            assertFalse(kit.camp.view.value.phase in Camp.LIVE, what)
            assertFalse(kit.tasked, "$what: the task is given back")
            assertFalse(kit.engine.isHeard || kit.engine.playWhenReady, "$what: silent")
            kit.callEnds(mayResume = true)
            wait(5_000)
            assertFalse(kit.engine.isHeard || kit.engine.playWhenReady, "$what: still silent")
        }
    }

    @Test
    fun `a host silent beside another app's sound or after a call with no leave to resume hands its Camp over before KJB sleeps`() = runTest {
        val ways = listOf<Pair<String, (IPhone) -> Unit>>(
            "another app's sound" to {
                it.states.pause()
                it.others = true
                it.states.inFront(false)
            },
            "a call's end" to {
                it.states.inFront(false)
                it.called()
            },
        )
        for (immediate in listOf(false, true)) for ((case, leaves) in ways) {
            val way = "$case, immediate $immediate"
            val kit = hosting(immediate)
            leaves(kit)
            wait(10_000)
            assertEquals(CampPhase.HOSTING, kit.camp.view.value.phase, "$way: opened now it would still host")
            assertEquals(0 to true, kit.given to kit.tasked, way)
            assertEquals(emptyList(), kit.sim.net.signals(CampSignalType.HAND_OVER), way)
            kit.taskMs = PhoneStates.TASK_SPARE_MS + Camp.ACK_WAIT_MS
            partsInTime(kit, way)
            assertEquals(1, kit.sim.net.signals(CampSignalType.HAND_OVER).size, way)
            assertEquals(CampPhase.HOSTING, kit.sim["wren"].view.phase, way)
            assertFalse(kit.camp.view.value.phase in Camp.LIVE, way)
            assertFalse(kit.tasked, way)
            assertFalse(kit.link.holds.any { it.isActive }, way)
        }
    }

    @Test
    fun `a host's Camp handed over in a call keeps iOS's time till its live link is let go`() = runTest {
        for (immediate in listOf(false, true)) {
            val kit = hosting(immediate)
            val lettingGo = Job()
            kit.link.lettingGo = lettingGo
            calledInBackground(kit)
            kit.taskMs = PhoneStates.TASK_SPARE_MS + Camp.ACK_WAIT_MS
            wait(5_000)
            assertFalse(kit.camp.view.value.phase in Camp.LIVE)
            assertTrue(kit.tasked, "immediate $immediate: its close has yet to ask for time of its own")
            lettingGo.complete()
            wait(1_000)
            assertFalse(kit.tasked)
        }
    }

    @Test
    fun `a call that ends with no leave to resume lets a member's live link go before KJB sleeps and a push that wakes KJB leaves it so`() = runTest {
        for (asleep in listOf(false, true)) {
            val kit = listening()
            calledInBackground(kit)
            if (asleep) {
                kit.taskMs = PhoneStates.TASK_SPARE_MS
                wait(2_000)
                kit.sim.net.freeze("kit")
                wait(20_000)
                kit.sim.net.thaw("kit")
                wait(3_000)
                assertTrue("drop" in kit.link.thawCalls, "the freeze is seen")
                assertEquals(1, kit.link.holds.size, "a push takes no link")
                kit.taskMs = 30_000
            }
            kit.callEnds(mayResume = false)
            wait(2_000)
            assertEquals(!asleep, kit.link.holds.single().isActive, "in time, asleep before: $asleep")
            assertTrue(kit.tasked)
            kit.taskMs = PhoneStates.TASK_SPARE_MS
            wait(2_000)
            assertFalse(kit.link.holds.single().isActive, "asleep before: $asleep")
            assertFalse(kit.tasked)
            assertEquals(1, kit.given)
            assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
            kit.states.inFront(true)
            wait(2_000)
            assertEquals(listOf(false, true), kit.link.holds.map { it.isActive }, "asleep before: $asleep")
        }
    }

    @Test
    fun `a host's Camp that plays for nobody ends as a call outlives KJB's time`() = runTest {
        val kit = hostRanOut()
        calledInBackground(kit)
        kit.taskMs = PhoneStates.TASK_SPARE_MS + Camp.ACK_WAIT_MS
        wait(5_000)
        assertEquals(CampPhase.ENDED, kit.camp.view.value.phase)
        assertEquals(CampPhase.ENDED, kit.sim["wren"].view.phase)
        assertEquals(emptyList(), kit.sim.net.signals(CampSignalType.HAND_OVER))
    }

    @Test
    fun `a member in a call that outlives KJB's time stays in the Camp and lets the live link go till KJB is back T-I3-10`() = runTest {
        for (front in listOf(true, false)) {
            val kit = listening()
            calledInBackground(kit)
            kit.taskMs = PhoneStates.TASK_SPARE_MS + 1
            wait(2_000)
            assertTrue(kit.link.holds.single().isActive, "too soon")
            kit.taskMs--
            wait(2_000)
            assertFalse(kit.link.holds.single().isActive)
            assertFalse(kit.tasked)
            assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
            assertNull(kit.camp.view.value.away)
            assertEquals(emptyList(), kit.sim.net.signals(CampSignalType.LEAVE) + kit.sim.net.signals(CampSignalType.STEP_OUT))
            kit.camp.networkChanged()
            wait(1_000)
            assertEquals(1, kit.link.holds.size, "a new network does not take it")

            if (front) kit.states.inFront(true) else kit.callEnds(mayResume = true)
            wait(2_000)
            assertEquals(2, kit.link.holds.size, "in front: $front")
            assertTrue(kit.link.holds.last().isActive)
        }
    }

    @Test
    fun `a Camp that ends while held in the background lets KJB rest and gives the session back`() = runTest {
        val kit = silentInBackground()
        kit.sim["wren"].camp.end()
        wait(5_000)
        assertFalse(kit.graph.running)
        assertEquals(1, kit.given)
        assertFalse(kit.tasked)
    }

    @Test
    fun `back in front a held Camp needs no silence and no new line`() = runTest {
        val kit = silentInBackground()
        assertTrue(kit.graph.running)
        kit.states.inFront(true)
        // Once a last sound had its time.
        wait(1_000)
        assertFalse(kit.graph.running)
        assertFalse("drop" in kit.link.thawCalls)
    }

    @Test
    fun `back in front from a Camp's silence that began with the player long at rest the graph rests`() = runTest {
        val kit = listening()
        kit.states.pause()
        wait(5_000)
        assertFalse(kit.graph.running)
        kit.states.inFront(false)
        wait(60_000)
        assertTrue(kit.graph.running)
        kit.states.inFront(true)
        wait(1_000)
        assertFalse(kit.graph.running)
    }

    @Test
    fun `back in front after another app's sound let KJB sleep the Camp's line is made anew`() = runTest {
        val kit = listening()
        runsOut(kit)
        kit.others = true
        kit.taskMs = PhoneStates.TASK_SPARE_MS
        kit.states.inFront(false)
        wait(5_000)
        assertFalse(kit.graph.running)
        assertEquals(1, kit.given)
        assertFalse(kit.link.holds.single().isActive, "the live link is let go")
        assertFalse("drop" in kit.link.thawCalls)
        kit.states.inFront(true)
        wait(1_000)
        assertTrue("drop" in kit.link.thawCalls)
        assertTrue(kit.link.holds.last().isActive)
    }

    @Test
    fun `a member's own Pause in the background is held to the cap and then leaves the Camp and a Play after it is heard`() = runTest {
        val kit = listening()
        kit.states.inFront(false)
        kit.states.pause()
        wait(CampDriver.HOLD_CAP_MS - 10_000)
        assertEquals(CampPhase.STEPPED_OUT, kit.camp.view.value.phase)
        assertTrue(kit.graph.running)
        wait(20_000)
        assertEquals(CampPhase.LEFT, kit.camp.view.value.phase)
        assertFalse(kit.graph.running)
        assertEquals(1, kit.given)
        val at = kit.engine.positionMs
        kit.states.play()
        wait(1_000)
        assertTrue(kit.engine.isHeard)
        assertTrue(kit.engine.positionMs - at in 1..1_000, "from its place")
    }

    @Test
    fun `a Camp's song this iPhone has not is filled with another by its artist`() = runTest {
        val kit = invited(has = listOf(2, 3))
        kit.joins()
        wait(30_000)
        assertTrue(kit.camp.view.value.filling)
        assertTrue(kit.engine.isHeard)
        assertTrue(kit.playing in listOf(refs[2].path, refs[3].path), "${kit.playing}")
    }

    @Test
    fun `the Camp reads the song playing with its place and the songs after it`() = runTest {
        val kit = IPhone(this, sim())
        assertNull(kit.slot.playing())
        kit.playsOwn()
        val now = assertNotNull(kit.slot.playing())
        assertEquals("h-lantern", now.hash)
        assertEquals(lantern.title, now.song.title)
        assertEquals(kit.engine.positionMs, now.positionMs)
        assertTrue(now.playing)
        assertFalse(now.buffering || now.held || now.away || now.favourite)
        assertEquals(HASHES.drop(1), now.next.map { it.hash })
        assertEquals(listOf(true, false, false), now.next.map { it.favourite })
        assertEquals(refs, now.queue.map { it.second })
        assertEquals(0, now.at)
        assertEquals(emptySet(), now.theirs)
        kit.core.change { it.campEnd(refs.drop(1), setOf(refs[2].path), pickedSource(""), kit.core.now()) }
        assertEquals(listOf(refs[2]), kit.slot.playing()?.run { queue.filterIndexed { at, _ -> at in theirs }.map { it.second } }, "left from a Camp that is over")
    }

    @Test
    fun `a song's copy here is the same audio or another version of it and none is known before the library is read`() = runTest {
        val kit = IPhone(this, sim())
        assertEquals(CampCopy(same = refs[0]), kit.slot.copy(lantern, "h-lantern"))
        assertEquals(CampCopy(other = refs[0]), kit.slot.copy(lantern, "h-other"))
        assertEquals(CampCopy(), kit.slot.copy(CardSong("Glass Kite", "Rook", null, 180_000), "h-kite"))
        assertEquals(CampSong(Messages.song(kit.songs[1]), "h-bell", favourite = true), kit.slot.campSong(refs[1]))
        kit.library.value = null
        assertNull(kit.slot.copy(lantern, "h-lantern"))
        assertNull(kit.slot.campSong(refs[1]))
        assertNull(kit.slot.playing())
    }

    @Test
    fun `a Camp's songs still to come go after the song playing or are kept in Recent`() = runTest {
        val kit = IPhone(this, sim())
        kit.core.change { it.play(refs.take(1), 0, QueueSource(SourceKind.SONGS, "songs", ""), kit.core.now()).book }
        kit.slot.endWith(refs.take(3), theirs = setOf(refs[1].path))
        runCurrent()
        assertEquals(refs.take(3), kit.core.book.value.current?.items?.map { it.song })
        assertEquals(listOf(false, true, false), kit.core.book.value.current?.items?.map { it.theirs }, "others chose the second")
        assertTrue(kit.core.book.value.current!!.items.none { it.playNext })
        kit.slot.keep("c1", "Wren", refs.drop(2), theirs = setOf(refs[2].path))
        runCurrent()
        val book = kit.core.book.value
        assertEquals(refs.take(3), book.current?.items?.map { it.song })
        val kept = assertNotNull(book.queues.firstOrNull { it.source == QueueSource(SourceKind.CAMP, "c1", "Wren") })
        assertEquals(refs.drop(2).map { it to (it == refs[2]) }, kept.items.map { it.song to it.theirs })
        assertTrue(kept.id in book.recent)
    }

    private companion object {
        /** Each of [refs]' audio. */
        val HASHES: List<String> = listOf("h-lantern", "h-bell", "h-kettle", "h-whistle")
    }
}

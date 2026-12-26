package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.library.song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** What the iPhone's notices do to the real [SlotEngine] over a fake graph, a fake phone and a clock run by hand. Made-up names only. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneStatesTest {
    /** The session and the task as KJB asks for them, in order, with the engine's rest among them. */
    private val asked = mutableListOf<String>()

    private inner class FakePhone : Phone {
        /** iOS lets KJB take the sound: also while [othersSound], whose sound then stops, and in some calls. */
        var free = true
        override var othersSound = false
        override var output = OutputKey(OutputKind.WIRED)
        override var taskLeftMs = 30_000L

        /** How long iOS keeps each start. */
        var startsInMs = 0L

        override fun activate(): Boolean = free.also {
            asked += "activate $it"
            keptMs += startsInMs
            if (it) othersSound = false
        }

        override fun deactivate() {
            asked += "deactivate, engine running ${engine.running}"
        }

        override fun beginTask() {
            asked += "task begins"
        }

        override fun endTask() {
            asked += "task ends"
        }
    }

    /**
     * Its silent sound, started and stopped, joins [asked]. It runs on the graph and dies with it, and as [CampHold.start] may,
     * the Camp takes one it was not told to stop for already on.
     */
    private inner class FakeCamp : CampHold {
        override var holds = false
        override val following get() = this@PhoneStatesTest.following
        override var paused = false
        override var spareMs = PhoneStates.TASK_SPARE_MS
        var front = true
        var starts = true
        private var on = false
        val sounds: Boolean get() = on && newGraph.running

        /** A host's last jobs take this long; null with no Camp. */
        var jobsMs: Long? = null

        override fun front(on: Boolean) {
            front = on
        }

        /** The output known at each word that it moved. */
        val reroutes = mutableListOf<OutputKey>()

        override fun rerouted() {
            reroutes += states.route.value
        }

        override fun start(): Boolean {
            if (on) return true
            asked += "silence starts $starts"
            on = starts
            if (on) newGraph.running = true
            return on
        }

        override fun stop() {
            if (on) asked += "silence stops"
            on = false
        }

        override suspend fun lastJobs() {
            val lastMs = jobsMs ?: return
            asked += "last jobs"
            delay(lastMs)
            asked += "last jobs done"
        }
    }

    private val items = (1..2).map { Projected(it.toLong(), song("Music/Harbour Glass/0$it Paper Lantern $it.flac", album = "Harbour Glass", track = it, durationMs = 180_000)) }
    private val graph = SlotEngineTest.FakeNodeGraph().apply { items.forEach { formats[it.song.path] = SongFormat(48_000, 180 * 48_000L) } }
    private val engine: SlotEngine = SlotEngine(graph, object : SlotListener {
        /** Each pause the player makes itself is told, and an emptied queue, but for a Camp's follower. As IosPlayerGraph's listener does. */
        override fun onEnded() {
            if (!following) if (engine.loaded.isEmpty()) states.emptied() else states.pause()
        }

        override fun onError(error: SlotError, next: Int) {
            if (!engine.playWhenReady) states.pause()
        }
    }, following = { following })
    private val phone = FakePhone()
    private val camp = FakeCamp()
    private val time = TestScope()

    /** The clock went on this much more than KJB's waits: a slow start, or KJB suspended. */
    private var keptMs = 0L
    private val logged = mutableListOf<String>()
    private var refusals = 0

    /** Whether a call was told as the reason of the last one. */
    private var refusedInCall = false

    /** Whether each was of a Play tapped in KJB, in front still. */
    private val refusedHere = mutableListOf<Boolean>()

    /** A live Camp's follower drives the player. */
    private var following = false
    private var rebuilt = 0
    private var newGraph = graph

    /** What iOS tells while a start still runs. */
    private var inStart = {}
    private val states: PhoneStates = PhoneStates(
        engine,
        phone,
        time.backgroundScope,
        player = {
            engine.setPlayWhenReady(it)
            if (it) inStart()
        },
        rebuild = {
            rebuilt++
            newGraph = SlotEngineTest.FakeNodeGraph().apply { formats += graph.formats }
            engine.replace(newGraph)
        },
        refused = { inCall ->
            refusals++
            refusedInCall = inCall
            refusedHere += states.tappedInFront
        },
        nowMs = { time.testScheduler.currentTime + keptMs },
        log = { logged += it },
        camp = camp,
    )

    private fun after(ms: Long) {
        time.testScheduler.advanceTimeBy(ms)
        time.testScheduler.runCurrent()
    }

    /** Song 1 heard to 100 s; what was called till then forgotten. */
    private fun playing() {
        engine.load(items, 0, 0)
        states.play()
        heardTo(100)
        forget()
    }

    private fun heardTo(seconds: Long) {
        graph.render(0, seconds * 48_000 - from, atNs = graph.nowNs + 1)
        engine.tick()
    }

    /** The frame slot 0's segment began on. */
    private val from: Long get() = graph.scheduled(0).last().substringAfterLast(' ').toLong()

    private fun forget() {
        graph.calls.clear()
        asked.clear()
    }

    private val activations: List<String> get() = asked.filter { it.startsWith("activate") }

    private val starts: List<String> get() = graph.calls.filter { it.startsWith("schedule 0") }

    private fun startAt(ms: Long) = "schedule 0 01 from ${ms * 48}"

    private fun call() {
        graph.stopItself()
        phone.free = false
        phone.othersSound = true
        states.interruptionBegan(outputLost = false)
    }

    private fun callEnds(mayResume: Boolean = true) {
        phone.free = true
        phone.othersSound = false
        states.interruptionEnded(mayResume)
    }

    private fun configurationChanges() {
        graph.stopItself()
        states.configurationChanged()
    }

    private fun assertPaused(by: PausedBy, atMs: Long = 100_000) {
        assertFalse(engine.playWhenReady, "asked to play")
        assertFalse(states.suppressed, "suppressed")
        assertEquals(by, states.pausedFor)
        assertEquals(atMs, engine.positionMs)
    }

    @Test
    fun `a Play makes the session KJB's first and one a call refuses stays paused and says so`() {
        engine.load(items, 0, 0)
        states.play()
        assertEquals(listOf("activate true"), asked)
        assertTrue(engine.playWhenReady)
        states.pause()
        assertPaused(PausedBy.USER, atMs = 0)
        phone.free = false
        graph.calls.clear()
        states.play()
        assertFalse(engine.playWhenReady)
        assertEquals(1, refusals)
        assertEquals(emptyList(), graph.calls)
    }

    @Test
    fun `a Play with nothing loaded takes no session and songs that come later stay silent`() {
        states.play()
        after(60_000)
        assertEquals(emptyList(), asked)
        assertEquals(1, logged.size)
        engine.load(items, 0, 0)
        after(60_000)
        assertFalse(engine.playWhenReady, "started by itself")
        assertEquals(emptyList(), asked)
        assertEquals(1, logged.size)
        states.play()
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `a Play moments before its songs come plays them once they are there`() {
        states.play()
        after(1_000)
        assertEquals(emptyList(), asked)
        engine.load(items, 1, 30_000)
        after(100)
        assertTrue(engine.playWhenReady)
        assertEquals(listOf("activate true"), asked)
        assertEquals(30_000L, engine.positionMs)
        assertEquals(1, graph.calls.count { it.startsWith("schedule 0") })
        after(60_000)
        assertEquals(1, graph.calls.count { it.startsWith("schedule 0") })
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a Play that waits for its songs is the Camp's once this phone is away from it on the person's Pause`() {
        states.play()
        after(1_000)
        assertEquals(emptyList(), asked)
        camp.paused = true
        after(100)
        assertTrue(engine.playWhenReady)
        assertEquals(listOf("activate true"), asked)
    }

    @Test
    fun `away from a Camp on the person's Pause a Play in a call is refused alike with a song loaded and with none and one the phone allows goes on`() {
        camp.paused = true
        val told = listOf(items, emptyList()).map { songs ->
            engine.load(songs, if (songs.isEmpty()) -1 else 0, 0)
            refusals = 0
            call()
            states.play()
            after(60_000)
            assertFalse(engine.playWhenReady, "of ${songs.size}")
            (refusals to refusedInCall).also { callEnds() }
        }
        assertEquals(1, told[0].first)
        assertEquals(told[0], told[1])
        assertFalse(engine.playWhenReady, "started by itself")
        states.play()
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `songs that come once KJB was suspended in a Play's wait stay silent`() {
        states.play()
        after(1_000)
        keptMs = 3 * 60 * 60_000
        engine.load(items, 0, 0)
        after(60_000)
        assertFalse(engine.playWhenReady, "started by itself")
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a Pause and headphones out and a services reset each end a Play's wait for its songs`() {
        val ends = listOf("a Pause" to states::pause, "headphones out" to { states.outputChanged(lost = true) }, "a services reset" to states::servicesReset)
        for ((what, end) in ends) {
            engine.load(emptyList(), -1, 0)
            // Pressed twice, it is one wait.
            repeat(2) {
                states.play()
                after(1_000)
            }
            end()
            engine.load(items, 0, 0)
            after(60_000)
            assertFalse(engine.playWhenReady, what)
        }
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a refused Play is the person's to hear of only if it was tapped in KJB and KJB is in front still`() {
        engine.load(items, 0, 0)
        phone.free = false
        for (tapped in listOf(true, false, true)) states.play(tapped)
        assertEquals(listOf(true, false, true), refusedHere)

        engine.load(emptyList(), -1, 0)
        states.play(tapped = true)
        after(1_000)
        states.inFront(false)
        engine.load(items, 0, 0)
        after(1_000)
        assertEquals(listOf(false), refusedHere.drop(3), "KJB left while the songs were read")
        states.inFront(true)
        after(60_000)
        assertEquals(4, refusedHere.size, "told later")

        phone.free = true
        engine.load(emptyList(), -1, 0)
        states.play(tapped = true)
        after(1_000)
        call()
        assertEquals(listOf(true), refusedHere.drop(4), "a call came while the songs were read")
    }

    @Test
    fun `KJB's own tries after a tapped Play are refused without a word`() {
        engine.load(items, 0, 0)
        states.play(tapped = true)
        heardTo(1)
        phone.free = false
        repeat(3) { _ ->
            configurationChanges()
            after(5_000)
        }
        assertFalse(engine.playWhenReady)
        assertEquals(emptyList(), refusedHere)
        states.play(tapped = true)
        assertEquals(listOf(true), refusedHere)
    }

    @Test
    fun `a tapped Play whose songs iOS refuses once they are read is said once with KJB still in front`() {
        states.play(tapped = true)
        after(1_000)
        phone.free = false
        engine.load(items, 0, 0)
        after(60_000)
        assertEquals(listOf(true), refusedHere)
    }

    @Test
    fun `a tapped Play whose engine never starts is said once after its last try and one that starts late or was not tapped never`() {
        engine.load(items, 0, 0)
        graph.refuses = true
        states.play(tapped = true)
        after(PhoneStates.MAX_RETRIES * PhoneStates.SETTLE_MS - 1)
        assertEquals(emptyList(), refusedHere)
        after(60_000)
        assertPaused(PausedBy.PHONE, atMs = 0)
        assertEquals(listOf(true), refusedHere)
        assertFalse(refusedInCall)

        states.play()
        after(60_000)
        assertEquals(1, refusedHere.size, "not tapped")

        states.play(tapped = true)
        after(PhoneStates.SETTLE_MS)
        graph.refuses = false
        after(PhoneStates.SETTLE_MS)
        assertTrue(engine.running)
        graph.refuses = true
        configurationChanges()
        after(60_000)
        assertPaused(PausedBy.PHONE, atMs = 0)
        assertEquals(1, refusedHere.size, "it started, and what stopped it later is no refusal")
    }

    @Test
    fun `a session refused between a tapped Play's tries is said once and a call or a Pause or KJB left meanwhile not at all`() {
        engine.load(items, 0, 0)
        val ends = listOf(
            "refused" to { phone.free = false } to listOf(true),
            "a call" to { call() } to emptyList(),
            "a Pause" to states::pause to emptyList(),
            "KJB left" to { states.inFront(false) } to listOf(false),
        )
        for ((end, says) in ends) {
            phone.free = true
            phone.othersSound = false
            states.inFront(true)
            graph.refuses = true
            refusedHere.clear()
            states.play(tapped = true)
            after(100)
            end.second()
            after(60_000)
            assertEquals(says, refusedHere, end.first)
            states.pause()
        }
    }

    @Test
    fun `a Play whose songs come in a call says that it is refused`() {
        states.play()
        after(1_000)
        phone.free = false
        engine.load(items, 0, 0)
        after(100)
        assertFalse(engine.playWhenReady)
        assertEquals(1, refusals)
    }

    @Test
    fun `a Play that waits for its songs plays them with KJB left and one pressed in the background too`() {
        states.play()
        after(1_000)
        states.inFront(false)
        after(2_000)
        assertEquals(listOf("task begins", "deactivate, engine running false"), asked)
        engine.load(items, 0, 0)
        after(100)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf("activate true", "task ends"), asked.drop(2))

        // The last song's sound still goes out: the session goes, the task stays for the wait.
        states.pause()
        engine.load(emptyList(), -1, 0)
        forget()
        states.play()
        after(5_000)
        assertEquals(listOf("deactivate, engine running false"), asked)
        engine.load(items, 0, 0)
        after(100)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf("activate true", "task ends"), asked.drop(1))

        states.pause()
        after(5_000)
        engine.load(emptyList(), -1, 0)
        forget()
        states.play()
        assertEquals(listOf("task begins"), asked)
        after(1_000)
        states.play()
        after(PhoneStates.LOAD_MS - 1_000)
        engine.load(items, 0, 0)
        after(100)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf("task begins", "activate true", "task ends"), asked)
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a Play whose songs come once KJB is left and to whom iOS then refuses the sound ends as not playing with nothing held`() {
        states.play()
        after(1_000)
        states.inFront(false)
        after(2_000)
        // No call: iOS may let no app begin its sound in the background.
        phone.free = false
        engine.load(items, 0, 0)
        after(1_000)
        assertEquals(listOf("task begins", "deactivate, engine running false", "activate false", "task ends"), asked)
        assertFalse(engine.playWhenReady || engine.running || states.suppressed)
        assertEquals(1 to false, refusals to refusedInCall)

        phone.free = true
        states.inFront(true)
        after(60_000)
        assertFalse(engine.playWhenReady, "started by itself")
        states.play()
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(1, refusals)
    }

    @Test
    fun `each end of a Play's wait in the background ends its task and back in front the wait goes on without one`() {
        val ends = listOf(
            "its time" to { after(PhoneStates.LOAD_MS) },
            "a Pause" to states::pause,
            "headphones out" to { states.outputChanged(lost = true) },
            "a services reset" to states::servicesReset,
            "iOS" to states::taskExpired,
            "a call" to { call() },
            "songs that come in a call iOS told nothing of" to {
                phone.free = false
                engine.load(items, 0, 0)
            },
        )
        states.inFront(false)
        after(1_000)
        for ((what, end) in ends) {
            phone.free = true
            engine.load(emptyList(), -1, 0)
            forget()
            states.play()
            after(1_000)
            assertEquals(listOf("task begins"), asked, what)
            end()
            after(1_000)
            assertEquals("task ends", asked.last(), what)
            assertEquals(1, asked.count { it.startsWith("task ends") }, what)
            phone.free = true
            engine.load(items, 0, 0)
            after(1_000)
            assertFalse(engine.playWhenReady, "$what, and its songs come after")
        }

        phone.free = true
        phone.othersSound = false
        engine.load(emptyList(), -1, 0)
        states.play()
        forget()
        states.inFront(true)
        assertEquals(listOf("task ends"), asked)
        engine.load(items, 0, 0)
        after(100)
        assertTrue(engine.playWhenReady && engine.running)

        // The last sound still goes out: the task stays till the session is back.
        states.inFront(false)
        states.pause()
        engine.load(emptyList(), -1, 0)
        forget()
        states.play()
        states.outputChanged(lost = true)
        assertEquals(emptyList(), asked)
        after(5_000)
        assertEquals(listOf("deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `a call that begins in a Play's wait for its songs refuses it and nothing plays under the call or after it`() {
        states.play()
        after(1_000)
        call()
        assertEquals(1, refusals)
        // iOS would let KJB take the sound from this one.
        phone.free = true
        engine.load(items, 0, 0)
        after(60_000)
        assertFalse(engine.playWhenReady, "started in the call")
        callEnds()
        after(60_000)
        assertFalse(engine.playWhenReady, "started by itself")
        assertEquals(emptyList(), asked)
        assertEquals(1 to true, refusals to refusedInCall)
        states.play()
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `a call holds the player at its place and its end plays on from there`() {
        playing()
        call()
        assertTrue(states.suppressed && engine.playWhenReady)
        after(60_000)
        assertEquals(100_000L, engine.positionMs)
        assertEquals(emptyList(), starts)
        callEnds()
        assertEquals(listOf(startAt(100_000)), starts)
        assertEquals("activate true", asked.last())
        assertFalse(states.suppressed)
        assertTrue(engine.running)
    }

    @Test
    fun `a call that begins while KJB is paused changes nothing nor does its end`() {
        playing()
        states.pause()
        forget()
        call()
        assertFalse(states.suppressed)
        callEnds()
        after(1_000)
        assertPaused(PausedBy.USER)
        assertEquals(emptyList(), graph.calls)
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a call that ends without leave to resume pauses for the phone and so does one of ten minutes whose end still plays on`() {
        playing()
        call()
        callEnds(mayResume = false)
        assertPaused(PausedBy.PHONE)
        assertEquals(emptyList(), starts)

        playing()
        call()
        after(FollowPort.SUPPRESS_LIMIT_MS - 1)
        assertTrue(states.suppressed)
        after(1)
        assertPaused(PausedBy.PHONE)
        callEnds()
        assertEquals(listOf(startAt(100_000)), starts)
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `a queue still empty at the end of a call that had paused it starts nothing but in a live Camp this phone follows`() {
        val pauses = listOf(
            "ten minutes long" to { after(FollowPort.SUPPRESS_LIMIT_MS + 1) },
            "its task over" to {
                states.inFront(false)
                states.taskExpired()
                states.inFront(true)
            },
        )
        for ((what, paused) in pauses) {
            playing()
            call()
            paused()
            assertFalse(engine.playWhenReady, what)
            engine.load(emptyList(), -1, 0)
            forget()
            callEnds()
            assertEquals(emptyList(), activations, what)
            engine.load(items, 0, 0)
            assertFalse(engine.playWhenReady, "$what, the next queue started by itself")
        }

        camp.holds = true
        for (follows in listOf(true, false)) {
            following = false
            playing()
            call()
            after(FollowPort.SUPPRESS_LIMIT_MS + 1)
            following = true
            engine.load(emptyList(), -1, 0)
            following = follows
            forget()
            callEnds()
            assertEquals(if (follows) listOf("activate true") else emptyList(), activations)
        }
    }

    @Test
    fun `a queue put on in a call after the one it had paused was emptied stays silent at the call's end`() {
        for (away in listOf(false, true)) {
            camp.holds = false
            playing()
            call()
            states.inFront(false)
            states.taskExpired()
            states.inFront(true)
            // A member away on their own music: the Camp is live, and puts nothing on here.
            camp.holds = away
            engine.load(emptyList(), -1, 0)
            engine.load(items, 0, 0)
            forget()
            callEnds()
            assertEquals(emptyList(), activations, "away $away")
            assertFalse(engine.playWhenReady, "away $away, started by itself")
        }
    }

    @Test
    fun `back in front with no end told KJB is held while something else sounds and paused once nothing does and an end told then plays on`() {
        playing()
        call()
        states.inFront(false)
        states.inFront(true)
        assertTrue(states.suppressed)
        phone.othersSound = false
        states.inFront(false)
        states.inFront(true)
        assertPaused(PausedBy.PHONE)
        assertEquals(emptyList(), starts)
        assertEquals(emptyList(), activations)
        callEnds()
        assertEquals(listOf(startAt(100_000)), starts)
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `opening KJB takes the sound from no other app that interrupted it`() {
        playing()
        states.inFront(false)
        call()
        phone.free = true
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        after(1_000)
        assertPaused(PausedBy.PHONE)
        states.inFront(true)
        assertEquals(emptyList(), activations)
        assertTrue(phone.othersSound)
        assertPaused(PausedBy.PHONE)
    }

    @Test
    fun `opening KJB in a call that lets it take the sound takes none and the call's end plays on`() {
        playing()
        call()
        phone.free = true
        states.inFront(false)
        states.inFront(true)
        assertEquals(emptyList(), activations)
        assertTrue(states.suppressed)
        callEnds()
        assertEquals(listOf(startAt(100_000)), starts)
    }

    @Test
    fun `an engine iOS stops for a new output just as a call's end starts it plays on after the wait`() {
        playing()
        call()
        graph.refuses = true
        callEnds()
        graph.refuses = false
        after(100)
        states.configurationChanged()
        after(PhoneStates.SETTLE_MS - 100)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf(startAt(100_000), startAt(100_000)), starts)
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `an engine iOS stops for a new output just as a Play starts it plays on after the wait and a Pause in the wait stays`() {
        playing()
        states.pause()
        forget()
        graph.refuses = true
        states.play()
        graph.refuses = false
        after(100)
        states.configurationChanged()
        assertTrue(engine.playWhenReady)
        after(PhoneStates.SETTLE_MS - 101)
        assertEquals(1, starts.size)
        after(1)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf(startAt(100_000), startAt(100_000)), starts)

        states.pause()
        forget()
        graph.refuses = true
        states.play()
        graph.refuses = false
        states.pause()
        after(1_000)
        assertPaused(PausedBy.USER)
        assertEquals(1, starts.size)
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a second new output in the start after the first one's wait gets a wait of its own`() {
        playing()
        graph.refuses = true
        configurationChanges()
        after(PhoneStates.SETTLE_MS)
        assertEquals(1, starts.size)
        graph.refuses = false
        after(100)
        states.configurationChanged()
        after(PhoneStates.SETTLE_MS - 100)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf(startAt(100_000), startAt(100_000)), starts)
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a start in the background that needs a second try keeps the task till it plays`() {
        playing()
        states.pause()
        states.inFront(false)
        after(1_000)
        forget()
        graph.refuses = true
        states.play()
        assertEquals(listOf("activate true", "task begins"), asked)
        graph.refuses = false
        after(1_000)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf("activate true", "task begins", "activate true", "task ends"), asked)

        // A call's own task goes on into the wait.
        forget()
        call()
        graph.refuses = true
        callEnds()
        graph.refuses = false
        after(1_000)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf("task begins", "activate true", "activate true", "task ends"), asked)
    }

    @Test
    fun `an engine dead for good after a call or at a Play is tried three times more and paused at the place with one line logged and the session given back`() {
        playing()
        call()
        graph.refuses = true
        callEnds()
        after(60_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(1 + PhoneStates.MAX_RETRIES, starts.size)
        assertEquals(1, logged.size)

        states.inFront(false)
        after(1_000)
        forget()
        states.play()
        after(60_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(1 + PhoneStates.MAX_RETRIES, starts.size)
        assertEquals(2, logged.size)
        assertEquals(0, refusals)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked.filter { !it.startsWith("activate") })
    }

    @Test
    fun `a new output after a start that played has all its tries however many the start took`() {
        for (start in listOf({ callEnds() }, { states.play() })) {
            playing()
            call()
            phone.free = true
            graph.refuses = true
            start()
            after(2 * PhoneStates.SETTLE_MS)
            graph.refuses = false
            after(PhoneStates.SETTLE_MS)
            assertTrue(engine.running)
            assertEquals(1 + PhoneStates.MAX_RETRIES, starts.size)

            graph.refuses = true
            configurationChanges()
            after(2 * PhoneStates.SETTLE_MS)
            graph.refuses = false
            after(PhoneStates.SETTLE_MS)
            assertTrue(engine.playWhenReady && engine.running)
            assertEquals(1 + 2 * PhoneStates.MAX_RETRIES, starts.size)
            assertEquals(emptyList(), logged)
        }
    }

    @Test
    fun `starts that iOS stops as soon as they play end too however long each takes and however many fail between them`() {
        for (tookMs in listOf(5_000L, 0L)) for (failed in 0 until PhoneStates.MAX_RETRIES) {
            phone.startsInMs = tookMs
            logged.clear()
            playing()
            repeat(PhoneStates.MAX_RETRIES + 1) {
                graph.refuses = failed > 0
                configurationChanges()
                after(failed * PhoneStates.SETTLE_MS)
                graph.refuses = false
                after(PhoneStates.SETTLE_MS)
            }
            assertPaused(PausedBy.PHONE)
            assertEquals(PhoneStates.MAX_RETRIES * (failed + 1), starts.size)
            assertEquals(1, logged.size)
        }
    }

    /** The engine as the phone stopped it; one that a seek started again before the pause is the next test's. */
    @Test
    fun `a wait that ends starts no player paused in it and gives the session back in the background`() {
        playing()
        configurationChanges()
        engine.setPlayWhenReady(false)
        after(1_000)
        assertFalse(engine.playWhenReady)
        assertEquals(emptyList(), starts)
        assertEquals(emptyList(), asked)

        playing()
        states.inFront(false)
        configurationChanges()
        engine.setPlayWhenReady(false)
        after(1_000)
        assertEquals(emptyList(), starts)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a player that a seek started in the wait and that then paused itself gives the session back in the background`() {
        for (told in listOf(false, true)) {
            states.inFront(true)
            playing()
            states.inFront(false)
            configurationChanges()
            after(100)
            engine.seek(0, 30_000)
            engine.setPlayWhenReady(false)
            if (told) states.pause()
            assertTrue(engine.running)
            after(1_000)
            assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked, "told $told")
        }
    }

    @Test
    fun `the front lost in the wait after the player paused itself gives the session back once`() {
        playing()
        configurationChanges()
        engine.setPlayWhenReady(false)
        after(100)
        states.inFront(false)
        after(1_000)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `a new output told while the start it stops still runs leaves one wait that a call ends`() {
        playing()
        states.pause()
        forget()
        graph.refuses = true
        inStart = { states.configurationChanged() }
        states.play()
        inStart = {}
        call()
        after(1_000)
        assertTrue(states.suppressed)
        assertEquals(listOf("activate true"), asked)
        assertEquals(1, starts.size)
    }

    @Test
    fun `the front lost in the wait after a start that failed begins the task that keeps KJB going to the next try`() {
        for (start in listOf({ callEnds() }, { states.play() })) {
            playing()
            call()
            phone.free = true
            graph.refuses = true
            start()
            graph.refuses = false
            after(100)
            states.inFront(false)
            assertEquals(listOf("activate true", "task begins"), asked)
            after(1_000)
            assertEquals(listOf("activate true", "task begins", "activate true", "task ends"), asked)
            assertTrue(engine.playWhenReady && engine.running)
            states.inFront(true)
        }
    }

    @Test
    fun `a song no one can read that stops the player in the background gives the session back`() {
        playing()
        states.inFront(false)
        graph.formats.clear()
        engine.seek(1, 0)
        after(1_000)
        assertFalse(engine.playWhenReady)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `starts that fail after seconds each end too`() {
        playing()
        graph.refuses = true
        phone.startsInMs = 5_000
        configurationChanges()
        after(60_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(PhoneStates.MAX_RETRIES, starts.size)
        assertEquals(1, logged.size)
    }

    @Test
    fun `a call's end and a Play have their own tries whatever new outputs took before them`() {
        for (start in listOf({ callEnds() }, { states.play() })) {
            playing()
            repeat(PhoneStates.MAX_RETRIES) {
                configurationChanges()
                after(1_000)
            }
            call()
            phone.free = true
            graph.refuses = true
            start()
            graph.refuses = false
            after(1_000)
            assertTrue(engine.playWhenReady && engine.running)
            configurationChanges()
            after(1_000)
            assertTrue(engine.playWhenReady && engine.running)
        }
    }

    @Test
    fun `a start that waits for the Camp's next song stays asked to play`() {
        val formats = graph.formats.toMap()
        for (start in listOf({ configurationChanges() }, { call(); callEnds() }, { states.pause(); states.play() })) {
            graph.formats += formats
            following = false
            playing()
            following = true
            graph.formats.clear()
            start()
            after(1_000)
            assertEquals(listOf("activate true"), asked)
            assertTrue(engine.playWhenReady)
            assertEquals(emptyList(), logged)
        }
    }

    /** Following a Camp whose next song is not here, its engine stopped by a new output. */
    private fun waiting(front: Boolean = true) {
        playing()
        following = true
        graph.formats.clear()
        engine.seek(1, 0)
        camp.holds = true
        if (!front) states.inFront(false)
        configurationChanges()
        after(1_000)
    }

    /** The Camp's next song is here and put on. */
    private fun songCame() {
        items.forEach { graph.formats[it.song.path] = SongFormat(48_000, 180 * 48_000L) }
        engine.seek(1, 0)
        if (!camp.holds) return
        camp.holds = false
        states.holdEnded()
    }

    @Test
    fun `a wait for the Camp's next song is paused by no new output nor by a phone that keeps the sound and counts no stops`() {
        waiting()
        repeat(6) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS)
        }
        phone.free = false
        configurationChanges()
        after(1_000)
        assertTrue(engine.playWhenReady)
        assertEquals(emptyList(), logged)
        phone.free = true
        songCame()
        configurationChanges()
        after(PhoneStates.SETTLE_MS)
        assertTrue(engine.running)
        assertEquals(listOf("schedule 0 02 from 0", "schedule 0 02 from 0"), starts)
    }

    @Test
    fun `a song gone in the wait after a new output leaves the player waiting for the next one`() {
        playing()
        following = true
        phone.free = false
        configurationChanges()
        graph.formats.clear()
        engine.seek(1, 0)
        after(1_000)
        assertTrue(engine.playWhenReady)
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a wait for the Camp's next song in the background goes on in the Camp's silence or with none keeps the task till the song plays`() {
        val leaves = {
            waiting()
            states.inFront(false)
        }
        val starts = {
            playing()
            following = true
            states.inFront(false)
            graph.formats.clear()
            configurationChanges()
            camp.holds = true
        }
        for (silence in listOf(true, false)) for (wait in listOf(leaves, starts, { waiting(front = false) })) {
            camp.starts = silence
            states.inFront(true)
            following = false
            songCame()
            wait()
            after(10_000)
            assertEquals(silence, camp.sounds)
            assertEquals(!silence, asked.lastOrNull { it.startsWith("task") } == "task begins", "$asked")
            songCame()
            after(1_000)
            assertFalse(asked.lastOrNull { it.startsWith("task") } == "task begins", "$asked")
            assertFalse("deactivate, engine running false" in asked)
            assertTrue(engine.playWhenReady && engine.running)
        }
    }

    @Test
    fun `a wait for the Camp's next song that outlives the task pauses for the phone and gives the session back`() {
        camp.starts = false
        waiting(front = false)
        after(10_000)
        assertEquals(listOf("task begins"), asked.filter { "activate true" != it && "silence" !in it })
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        after(1_000)
        assertFalse(engine.playWhenReady)
        assertEquals(PausedBy.PHONE, states.pausedFor)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked.filter { "activate true" != it && "silence" !in it })
    }

    @Test
    fun `the Camp's Play in the background of a song that cannot be read goes on in the Camp's silence`() {
        playing()
        following = true
        camp.holds = true
        states.inFront(false)
        states.campPause()
        after(1_000)
        graph.formats.clear()
        engine.seek(1, 0)
        forget()
        assertTrue(states.campPlay())
        after(60_000)
        assertTrue(engine.playWhenReady)
        assertEquals(listOf("activate true", "silence stops", "activate true", "silence starts true"), asked)
        songCame()
        assertTrue(engine.running)
        assertEquals(listOf("schedule 0 02 from 0"), starts)
    }

    @Test
    fun `a Camp left in the background while its song cannot be read gives the session back as the task ends in its time or before`() {
        for (early in listOf(false, true)) {
            states.inFront(true)
            following = false
            songCame()
            playing()
            following = true
            camp.holds = true
            states.inFront(false)
            states.campPause()
            after(1_000)
            graph.formats.clear()
            engine.seek(1, 0)
            assertTrue(states.campPlay())
            forget()
            camp.holds = false
            states.holdEnded()
            after(10_000)
            assertEquals(listOf("silence stops", "task begins"), asked)
            if (early) states.taskExpired() else phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
            after(1_000)
            assertFalse(engine.playWhenReady, "before its time $early")
            assertEquals(PausedBy.PHONE, states.pausedFor)
            assertEquals(listOf("silence stops", "task begins", "deactivate, engine running false", "task ends"), asked)
            phone.taskLeftMs = 30_000
        }
    }

    @Test
    fun `a call in a wait at a song's end rests the graph iOS has not stopped yet`() {
        engine.setPauseAtEndOfItems(true)
        playing()
        states.inFront(false)
        engine.campWaits = true
        graph.finish(0)
        graph.deliver()
        camp.holds = true
        states.holdBegan()
        assertTrue(engine.atItemEnd && engine.rendering.value)
        states.interruptionBegan(outputLost = false)
        assertFalse(engine.rendering.value)
    }

    @Test
    fun `a wait at a song's end with no silent sound to hold it keeps the session till it is over or the task is`() {
        camp.starts = false
        engine.setPauseAtEndOfItems(true)
        for (over in listOf(true, false)) {
            phone.taskLeftMs = 30_000
            states.inFront(true)
            engine.campWaits = false
            camp.holds = false
            playing()
            states.inFront(false)
            engine.campWaits = true
            graph.finish(0)
            graph.deliver()
            assertTrue(engine.atItemEnd)
            camp.holds = true
            states.holdBegan()
            after(10_000)
            assertEquals(listOf("activate true", "silence starts false", "task begins"), asked)
            if (over) {
                engine.campWaits = false
                camp.holds = false
            } else {
                phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
            }
            after(1_000)
            assertEquals(listOf("deactivate, engine running false", "task ends"), asked.drop(3))
        }
    }

    @Test
    fun `new outputs while the Camp's next song is waited for are no stops and one fallen back to the speaker still pauses`() {
        playing()
        following = true
        graph.formats.clear()
        repeat(PhoneStates.MAX_RETRIES + 2) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS)
        }
        assertTrue(engine.playWhenReady)
        assertEquals(emptyList(), logged)
        phone.output = OutputKey.SPEAKER
        configurationChanges()
        after(1_000)
        assertPaused(PausedBy.USER)
    }

    @Test
    fun `a player already waiting for the Camp's next song waits on through new outputs whether the Camp holds it or not`() {
        val formats = graph.formats.toMap()
        for (hold in listOf(false, true)) {
            graph.formats += formats
            following = false
            camp.holds = false
            playing()
            states.campPause()
            following = true
            graph.formats.clear()
            assertTrue(states.campPlay())
            camp.holds = hold
            repeat(PhoneStates.MAX_RETRIES + 2) {
                configurationChanges()
                assertFalse(engine.stalled, "a song is open")
                after(PhoneStates.SETTLE_MS)
            }
            assertTrue(engine.playWhenReady, "hold $hold")
            assertEquals(emptyList(), logged)
            assertEquals(emptyList(), asked.filter { it.startsWith("silence") }, "in front")
        }
    }

    @Test
    fun `new outputs in front while the Camp holds are none of the four stops in the background that end its silence`() {
        val formats = graph.formats.toMap()
        for (waiting in listOf(true, false)) {
            phone.taskLeftMs = 30_000
            graph.formats += formats
            following = false
            camp.holds = false
            states.inFront(true)
            playing()
            states.campPause()
            if (waiting) {
                following = true
                graph.formats.clear()
                assertTrue(states.campPlay())
            }
            camp.holds = true
            // Three in the background: a count the front ends.
            states.inFront(false)
            repeat(PhoneStates.MAX_RETRIES) {
                configurationChanges()
                after(PhoneStates.SETTLE_MS)
                assertTrue(camp.sounds, "waiting $waiting, first time in the background, after stop ${it + 1}")
            }
            states.inFront(true)
            repeat(PhoneStates.MAX_RETRIES + 1) {
                configurationChanges()
                after(PhoneStates.SETTLE_MS)
            }
            assertEquals(emptyList(), asked.filter { it.startsWith("deactivate") })
            forget()
            states.inFront(false)
            repeat(PhoneStates.MAX_RETRIES) {
                assertTrue(camp.sounds, "waiting $waiting, after $it stops")
                configurationChanges()
                after(PhoneStates.SETTLE_MS)
            }
            assertTrue(camp.sounds, "waiting $waiting, after the third stop")
            assertEquals(emptyList(), asked.filter { it.startsWith("deactivate") })
            // The fourth in a row that hardly ran: KJB leaves.
            configurationChanges()
            after(1_000)
            assertFalse(camp.sounds, "waiting $waiting, after the fourth stop")
            // The Camp's next song, or the person, may still come while the task lasts.
            assertEquals(0, asked.count { it.startsWith("deactivate") })
            phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
            after(1_000)
            assertEquals(1, asked.count { it.startsWith("deactivate") })
            assertFalse(engine.playWhenReady)
        }
    }

    @Test
    fun `KJB opened starts the count of stops again for the Camp's silence with no new output in front`() {
        val formats = graph.formats.toMap()
        for (waiting in listOf(true, false)) {
            phone.taskLeftMs = 30_000
            graph.formats += formats
            following = false
            camp.holds = false
            states.inFront(true)
            playing()
            states.campPause()
            if (waiting) {
                following = true
                graph.formats.clear()
                assertTrue(states.campPlay())
            }
            camp.holds = true
            states.inFront(false)
            repeat(PhoneStates.MAX_RETRIES) {
                configurationChanges()
                after(PhoneStates.SETTLE_MS)
                assertTrue(camp.sounds, "waiting $waiting, first time in the background, after stop ${it + 1}")
            }
            states.inFront(true)
            states.inFront(false)
            repeat(PhoneStates.MAX_RETRIES) {
                configurationChanges()
                after(PhoneStates.SETTLE_MS)
                assertTrue(camp.sounds, "waiting $waiting, back in the background, after stop ${it + 1}")
            }
            assertEquals(emptyList(), asked.filter { it.startsWith("deactivate") })
            configurationChanges()
            after(1_000)
            assertFalse(camp.sounds, "waiting $waiting, after the fourth stop")
            // The Camp's next song, or the person, may still come while the task lasts.
            assertEquals(0, asked.count { it.startsWith("deactivate") })
            phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
            after(1_000)
            assertEquals(1, asked.count { it.startsWith("deactivate") })
            assertFalse(engine.playWhenReady)
        }
    }

    @Test
    fun `KJB opened starts the count of stops again for the player while it is still in front`() {
        // A Camp's follower drives the player, or none does.
        for (inCamp in listOf(false, true)) {
            following = inCamp
            states.inFront(true)
            playing()
            states.inFront(false)
            repeat(PhoneStates.MAX_RETRIES) {
                configurationChanges()
                after(1_000)
                assertTrue(engine.playWhenReady, "in a Camp $inCamp, in the background, after stop ${it + 1}")
            }
            states.inFront(true)
            configurationChanges()
            after(1_000)
            assertTrue(engine.playWhenReady && graph.running, "in a Camp $inCamp, opened")
            assertEquals(emptyList(), logged)
        }
    }

    @Test
    fun `a pause the player made itself and told gives the session back and no call's end undoes it`() {
        playing()
        states.inFront(false)
        engine.setPlayWhenReady(false)
        states.pause()
        after(1_000)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)

        states.inFront(true)
        playing()
        call()
        engine.setPlayWhenReady(false)
        states.pause()
        callEnds()
        after(1_000)
        assertPaused(PausedBy.USER)
        assertEquals(emptyList(), starts)
    }

    @Test
    fun `a Play in the background that ends the queue at once keeps the task till the session is back`() {
        playing()
        states.pause()
        states.inFront(false)
        after(1_000)
        forget()
        engine.seek(1, 180_000)
        states.play()
        after(1_000)
        assertFalse(engine.playWhenReady)
        assertEquals(listOf("activate true", "task begins", "deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `a Play in a call that iOS refuses says so and one it allows plays once whatever the end tells after`() {
        playing()
        call()
        states.play()
        assertEquals(1 to true, refusals to refusedInCall)
        assertTrue(states.suppressed)
        assertEquals(emptyList(), starts)

        phone.free = true
        states.play()
        assertEquals(listOf(startAt(100_000)), starts)
        assertFalse(states.suppressed)
        heardTo(103)
        graph.calls.clear()
        states.interruptionEnded(mayResume = true)
        after(1_000)
        assertEquals(emptyList(), graph.calls)
        assertEquals(103_000L, engine.positionMs)
        states.interruptionEnded(mayResume = false)
        assertTrue(engine.playWhenReady && engine.running)
    }

    @Test
    fun `a Pause in a call stays after it`() {
        playing()
        call()
        states.pause()
        callEnds()
        after(1_000)
        assertPaused(PausedBy.USER)
        assertEquals(emptyList(), starts)
    }

    @Test
    fun `a seek or the next song in a call moves the place alone and the call's end plays from it`() {
        playing()
        call()
        engine.seek(0, 30_000)
        assertEquals(30_000L, engine.positionMs)
        assertEquals(emptyList(), starts)
        // Near its end, where a song playing would have the next one scheduled.
        engine.seek(0, 178_000)
        engine.setRepeat(Repeat.ALL)
        engine.tick()
        assertEquals(emptyList(), graph.calls.filter { it.startsWith("schedule") || it.startsWith("play") })
        engine.seek(1, 0)
        assertEquals(1 to 0L, engine.index to engine.positionMs)
        assertFalse(engine.running)
        assertEquals(emptyList(), starts)
        callEnds()
        assertEquals(listOf("schedule 0 02 from 0"), starts)
    }

    @Test
    fun `headphones out pauses as the person's own whichever notice tells it and in a call too`() {
        for (told in listOf({ states.outputChanged(lost = true) }, { states.interruptionBegan(outputLost = true) })) {
            phone.output = OutputKey(OutputKind.WIRED)
            playing()
            graph.stopItself()
            phone.output = OutputKey.SPEAKER
            told()
            assertPaused(PausedBy.USER)
            // No end is due, and one that comes plays nothing.
            states.interruptionEnded(mayResume = true)
            after(1_000)
            assertPaused(PausedBy.USER)

            phone.output = OutputKey(OutputKind.WIRED)
            playing()
            call()
            phone.output = OutputKey.SPEAKER
            told()
            callEnds()
            after(1_000)
            assertPaused(PausedBy.USER)
            assertEquals(emptyList(), starts)
        }
    }

    @Test
    fun `a configuration change plays again once after the wait however many notices tell it`() {
        playing()
        configurationChanges()
        after(100)
        states.configurationChanged()
        states.outputChanged(lost = false)
        after(PhoneStates.SETTLE_MS - 101)
        assertEquals(emptyList(), starts)
        after(1)
        assertEquals(listOf(startAt(100_000)), starts)
        assertEquals(listOf("activate true"), asked)
        after(1_000)
        assertEquals(1, starts.size)

        // Paused, or still running: nothing.
        forget()
        states.configurationChanged()
        after(1_000)
        states.pause()
        graph.calls.clear()
        configurationChanges()
        after(1_000)
        assertEquals(emptyList(), starts)
    }

    @Test
    fun `a configuration change or a call while a live Camp's start is held leaves it held and let go it plays`() {
        for (change in listOf<() -> Unit>(::configurationChanges, { call(); callEnds() })) {
            playing()
            engine.campHold(true)
            change()
            after(PhoneStates.SETTLE_MS)
            assertTrue(engine.campHolding)
            assertTrue(engine.playWhenReady)
            assertTrue(engine.running)
            assertFalse(states.suppressed)
            graph.calls.clear()
            engine.campHold(false)
            assertEquals(listOf("play 0 now"), graph.calls)
        }
    }

    @Test
    fun `a configuration change in front while the Camp holds a start has its song ready for the let-go`() {
        playing()
        engine.campHold(true)
        camp.holds = true
        // However often, once each start ran a while.
        repeat(PhoneStates.MAX_RETRIES + 2) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS + PhoneStates.PLAYED_MS)
        }
        assertTrue(engine.campHolding && engine.running)
        assertEquals(startAt(100_000), starts.last())
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(listOf("play 0 now"), graph.calls)
    }

    @Test
    fun `an engine iOS stops after each start of a held start in front is started three times and paused at the first stop after its let-go`() {
        playing()
        assertTrue(states.campPlay { engine.campHold(true) })
        camp.holds = true
        forget()
        repeat(PhoneStates.MAX_RETRIES + 1) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS + PhoneStates.PLAYED_MS - 1)
        }
        assertEquals(PhoneStates.MAX_RETRIES, starts.size)
        assertTrue(engine.campHolding && !engine.running)
        camp.holds = false
        assertTrue(states.campPlay { engine.campHold(false) })
        assertTrue(engine.running)
        configurationChanges()
        after(1_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(listOf("iOS stopped the player 5 times in a row, paused at its place"), logged)
    }

    @Test
    fun `an engine iOS stops at once after each held start in front is started three times however long each takes`() {
        playing()
        assertTrue(states.campPlay { engine.campHold(true) })
        camp.holds = true
        forget()
        graph.starting = { keptMs += PhoneStates.PLAYED_MS }
        repeat(PhoneStates.MAX_RETRIES + 2) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS)
        }
        assertEquals(PhoneStates.MAX_RETRIES, starts.size)
    }

    @Test
    fun `the stops of a held start in front are forgotten by the Camp's next Play once its song has played a while`() {
        playing()
        assertTrue(states.campPlay { engine.campHold(true) })
        camp.holds = true
        repeat(PhoneStates.MAX_RETRIES) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS)
        }
        camp.holds = false
        assertTrue(states.campPlay { engine.campHold(false) })
        after(PhoneStates.PLAYED_MS)

        assertTrue(states.campPlay { engine.campHold(true) })
        camp.holds = true
        forget()
        configurationChanges()
        after(PhoneStates.SETTLE_MS)
        assertEquals(1, starts.size)
        camp.holds = false
        assertTrue(states.campPlay { engine.campHold(false) })
        configurationChanges()
        after(PhoneStates.SETTLE_MS)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `an engine iOS stops while the Camp holds a start in front with no song on is started again`() {
        playing()
        following = true
        graph.formats.clear()
        assertTrue(states.campPlay { engine.campHold(true) })
        camp.holds = true
        forget()
        configurationChanges()
        after(PhoneStates.SETTLE_MS)
        assertTrue(engine.campHolding && engine.running)
        assertEquals(listOf("start"), graph.calls)
    }

    @Test
    fun `an engine iOS stops just as a held start has its song scheduled has it ready at once`() {
        playing()
        graph.stopsScheduled = true
        assertTrue(states.campPlay { engine.campHold(true) })
        assertFalse(graph.stopsScheduled, "nothing scheduled")
        assertTrue(engine.campHolding && engine.running)
        graph.calls.clear()
        engine.campHold(false)
        assertEquals(listOf("play 0 now"), graph.calls)
        assertEquals(listOf(startAt(100_000)), graph.scheduled(0))
    }

    @Test
    fun `an engine iOS stops just as a seek or a Play has its song scheduled plays it after the wait`() {
        for ((does, ms) in listOf({ engine.seek(0, 50_000) } to 50_000L, { states.pause(); states.play() } to 100_000L)) {
            playing()
            graph.stopsScheduled = true
            does()
            assertFalse(engine.running, "started with nothing scheduled, at $ms")
            states.configurationChanged()
            after(PhoneStates.SETTLE_MS)
            assertTrue(engine.running)
            assertEquals(listOf(startAt(ms)), graph.scheduled(0))
        }
    }

    @Test
    fun `a call that ends in a held start the graph refuses leaves it to the let-go`() {
        playing()
        engine.campHold(true)
        call()
        graph.refuses = true
        callEnds()
        after(2_000)
        assertTrue(engine.playWhenReady && engine.campHolding)
        assertEquals(listOf("activate true"), activations)
        graph.refuses = false
        assertTrue(states.campPlay { engine.campHold(false) })
        assertTrue(engine.running)
        assertEquals(startAt(100_000), starts.last())
    }

    @Test
    fun `a configuration change or a call while a start is held at a song's end leaves it held and let go the next song plays`() {
        engine.setPauseAtEndOfItems(true)
        for (change in listOf<() -> Unit>(::configurationChanges, { call(); callEnds() })) {
            playing()
            graph.finish(0)
            graph.deliver()
            assertTrue(engine.atItemEnd)
            engine.campHold(true)
            change()
            after(PhoneStates.SETTLE_MS)
            assertTrue(engine.campHolding)
            assertTrue(engine.running)
            graph.calls.clear()
            engine.campHold(false)
            assertEquals(listOf("schedule 0 02 from 0", "play 0 now"), graph.calls)
        }
    }

    @Test
    fun `a configuration change in the background holds the task till KJB plays again or the session goes`() {
        playing()
        states.inFront(false)
        configurationChanges()
        assertEquals(listOf("task begins"), asked)
        after(1_000)
        assertEquals(listOf("task begins", "activate true", "task ends"), asked)
        assertEquals(1, starts.size)

        asked.clear()
        configurationChanges()
        states.outputChanged(lost = true)
        after(1_000)
        assertPaused(PausedBy.USER)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `a seek that starts the engine in the wait in the background ends the task`() {
        playing()
        states.inFront(false)
        configurationChanges()
        after(100)
        engine.seek(0, 30_000)
        after(1_000)
        assertEquals(listOf(startAt(30_000)), starts)
        assertEquals(listOf("task begins", "task ends"), asked)
    }

    @Test
    fun `the front lost in the wait after a configuration change begins the task that keeps KJB going to its start`() {
        playing()
        configurationChanges()
        after(100)
        states.inFront(false)
        assertEquals(listOf("task begins"), asked)
        after(1_000)
        assertEquals(listOf("task begins", "activate true", "task ends"), asked)
        assertEquals(listOf(startAt(100_000)), starts)

        // Back in front in the wait: the start comes all the same.
        states.inFront(true)
        forget()
        configurationChanges()
        states.inFront(false)
        after(100)
        states.inFront(true)
        assertEquals(listOf("task begins", "task ends"), asked)
        // And lost again in the same wait.
        states.inFront(false)
        after(1_000)
        assertEquals(listOf("task begins", "task ends", "task begins", "activate true", "task ends"), asked)
        assertEquals(1, starts.size)
    }

    @Test
    fun `headphones out after several notices of one configuration change stays silent`() {
        playing()
        configurationChanges()
        after(100)
        states.configurationChanged()
        states.outputChanged(lost = true)
        after(1_000)
        assertPaused(PausedBy.USER)
        assertEquals(emptyList(), starts)
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a configuration change that stopped nothing asks for nothing in the background`() {
        playing()
        states.inFront(false)
        states.configurationChanged()
        after(1_000)
        assertEquals(emptyList(), asked)
        assertEquals(emptyList(), starts)
    }

    @Test
    fun `headphones out once a call KJB saw no end of paused it leaves nothing for the late end to play`() {
        for (away in listOf(false, true)) {
            states.inFront(true)
            phone.output = OutputKey(OutputKind.WIRED)
            playing()
            call()
            phone.othersSound = false
            states.inFront(false)
            states.inFront(true)
            assertPaused(PausedBy.PHONE)
            if (away) states.inFront(false)
            phone.output = OutputKey.SPEAKER
            states.outputChanged(lost = true)
            callEnds()
            after(1_000)
            assertPaused(PausedBy.USER)
            assertEquals(emptyList(), starts)
        }
    }

    @Test
    fun `a call or headphones out before or after a configuration change never lets it start`() {
        val held: List<Pair<() -> Unit, Boolean>> = listOf(
            { call() } to true,
            { states.outputChanged(lost = true) } to false,
            { states.interruptionBegan(outputLost = true) } to false,
        )
        for ((other, stillAsked) in held) for (first in listOf(true, false)) {
            phone.free = true
            playing()
            if (first) other()
            configurationChanges()
            after(100)
            if (!first) other()
            after(1_000)
            assertEquals(emptyList(), starts)
            assertEquals(stillAsked, engine.playWhenReady)
            assertEquals(stillAsked, states.suppressed)
            states.pause()
        }
    }

    @Test
    fun `the output is known and the Camp's follower told once as it changes while KJB is paused as at a Play once KJB is opened and when nobody chose it`() {
        val wired = OutputKey(OutputKind.WIRED)
        val buds = OutputKey(OutputKind.BLUETOOTH, "Harbour Buds")
        engine.load(items, 0, 0)
        assertEquals(wired, states.route.value)
        val changes = listOf<Triple<String, OutputKey, () -> Unit>>(
            Triple("connected", buds) { states.outputChanged(lost = false) },
            Triple("gone", OutputKey.SPEAKER) { states.outputChanged(lost = true) },
            Triple("at a Play", buds) { states.play() },
            Triple("KJB opened", wired) { states.inFront(true) },
            Triple("nobody chose it", OutputKey.SPEAKER) { states.routed() },
        )
        for ((what, now, happens) in changes) {
            phone.output = now
            happens()
            assertEquals(now, states.route.value, what)
        }
        // Opened, played and told of no reason again on the same output: no news to the follower.
        states.inFront(true)
        states.play()
        states.routed()
        assertEquals(changes.map { it.second }, camp.reroutes)
    }

    @Test
    fun `the Camp's follower hears once of an output that came and of one that went away and the new one is known by then`() {
        engine.load(items, 0, 0)
        phone.output = OutputKey(OutputKind.BLUETOOTH, "Harbour Buds")
        states.outputChanged(lost = false)
        assertEquals(listOf(phone.output), camp.reroutes)
        phone.output = OutputKey.SPEAKER
        states.outputChanged(lost = true)
        assertEquals(listOf(OutputKey(OutputKind.BLUETOOTH, "Harbour Buds"), OutputKey.SPEAKER), camp.reroutes)
    }

    @Test
    fun `the Camp's follower hears each time the phone says its output changed though it is the same one`() {
        engine.load(items, 0, 0)
        phone.output = OutputKey(OutputKind.BLUETOOTH, "Harbour Buds")
        repeat(2) { states.outputChanged(lost = false) }
        assertEquals(List(2) { phone.output }, camp.reroutes)
    }

    @Test
    fun `the speaker the person chose plays on and one fallen back to with no reason told pauses`() {
        // Chosen: the reason comes before the configuration change, or in the wait.
        for (first in listOf(true, false)) {
            phone.output = OutputKey(OutputKind.BLUETOOTH, "Harbour Buds")
            playing()
            phone.output = OutputKey.SPEAKER
            if (first) states.outputChanged(lost = false)
            configurationChanges()
            if (!first) states.outputChanged(lost = false)
            after(1_000)
            assertEquals(listOf(startAt(100_000)), starts)
            assertTrue(engine.playWhenReady)
        }

        // With no reason told, then with no notice of it at all.
        for (told in listOf(true, false)) {
            phone.output = OutputKey(OutputKind.BLUETOOTH, "Harbour Buds")
            playing()
            phone.output = OutputKey.SPEAKER
            if (told) states.routed()
            configurationChanges()
            after(1_000)
            assertPaused(PausedBy.USER)
            assertEquals(emptyList(), starts)
            assertEquals(OutputKey.SPEAKER, states.route.value)
        }

        // On the speaker all along: plays on.
        playing()
        configurationChanges()
        after(1_000)
        assertEquals(1, starts.size)
    }

    @Test
    fun `three starts in a row that iOS stops before they played a while are the most and the fourth stop pauses with one line logged`() {
        playing()
        repeat(3) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS + PhoneStates.PLAYED_MS - 1)
        }
        assertEquals(3, starts.size)
        assertTrue(engine.playWhenReady)
        configurationChanges()
        after(1_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(3, starts.size)
        assertEquals(listOf("iOS stopped the player 4 times in a row, paused at its place"), logged)
        assertEquals(0, refusals)

        // Once each played a while, KJB plays on.
        playing()
        repeat(5) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS + PhoneStates.PLAYED_MS)
        }
        assertEquals(5, starts.size)
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `a stop after a while of play is none of the four in a row that pause and forgets those before it`() {
        playing()
        repeat(2) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS)
        }
        after(PhoneStates.PLAYED_MS)
        repeat(4) {
            configurationChanges()
            after(PhoneStates.SETTLE_MS)
        }
        assertEquals(6, starts.size)
        assertTrue(engine.playWhenReady && engine.running)
        configurationChanges()
        after(1_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(6, starts.size)
    }

    @Test
    fun `starts after a configuration change that all fail pause at the place and one the session refuses does at once`() {
        playing()
        graph.refuses = true
        configurationChanges()
        after(60_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(PhoneStates.MAX_RETRIES, starts.size)
        assertEquals(listOf("the player did not start, paused at its place"), logged)

        graph.refuses = false
        playing()
        phone.free = false
        configurationChanges()
        after(5_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(emptyList(), starts)
        assertEquals(2, logged.size)
    }

    @Test
    fun `a media services reset leaves KJB paused at its place on a new graph whatever was going on`() {
        for (before in listOf({}, { call() }, { configurationChanges() })) {
            phone.free = true
            playing()
            before()
            val was = rebuilt
            states.servicesReset()
            assertEquals(was + 1, rebuilt)
            callEnds()
            after(1_000)
            assertPaused(PausedBy.PHONE)
            assertEquals(emptyList(), starts)
            states.play()
            assertEquals(listOf(startAt(100_000)), newGraph.calls.filter { it.startsWith("schedule") })
            // The next round plays on the graph the test holds.
            engine.replace(graph)
        }
    }

    @Test
    fun `paused in the background the task begins first and the session goes last once the engine rests`() {
        playing()
        states.inFront(false)
        assertEquals(emptyList(), asked)
        states.pause()
        assertEquals(listOf("task begins"), asked)
        after(engine.restInMs)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)

        // Paused in front, the session stays till KJB leaves it.
        states.inFront(true)
        playing()
        states.pause()
        after(5_000)
        assertEquals(emptyList(), asked)
        states.inFront(false)
        after(engine.restInMs)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `a Play before the session goes keeps it and ends the task`() {
        playing()
        states.inFront(false)
        states.pause()
        after(engine.restInMs - 1)
        states.play()
        after(5_000)
        assertEquals(listOf("task begins", "activate true", "task ends"), asked)
        assertTrue(engine.running)
    }

    @Test
    fun `the front told lost twice leaves no wait behind that takes the session from under a Play`() {
        playing()
        states.inFront(false)
        states.pause()
        states.inFront(false)
        states.play()
        after(5_000)
        assertEquals(listOf("task begins", "activate true", "task ends"), asked)
        assertTrue(engine.running)
    }

    @Test
    fun `the front told lost twice in a call leaves no wait behind that pauses once it ended`() {
        playing()
        states.inFront(false)
        call()
        states.inFront(false)
        callEnds()
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        after(5_000)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(listOf("task begins", "activate true", "task ends"), asked)
    }

    @Test
    fun `back in front in the wait for the last sound or a call's end nothing is given back or paused`() {
        playing()
        states.inFront(false)
        states.pause()
        after(engine.restInMs - 1)
        states.inFront(true)
        after(5_000)
        assertEquals(listOf("task begins", "task ends"), asked)

        playing()
        states.inFront(false)
        call()
        after(1_000)
        states.inFront(true)
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        after(5_000)
        assertTrue(states.suppressed)
        assertEquals(listOf("task begins", "task ends"), asked)
    }

    @Test
    fun `a call in the background pauses for the phone before the task runs out and its end still plays on`() {
        // KJB left the front before the call, or in it.
        for (first in listOf(true, false)) {
            states.inFront(true)
            phone.taskLeftMs = 30_000
            playing()
            if (first) states.inFront(false)
            call()
            if (!first) states.inFront(false)
            assertEquals(listOf("task begins"), asked)
            after(10_000)
            assertTrue(states.suppressed)
            phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
            after(1_000)
            assertPaused(PausedBy.PHONE)
            // The call has the session: none is given back.
            assertEquals(listOf("task begins", "task ends"), asked)
            callEnds()
            assertEquals(listOf(startAt(100_000)), starts)
            assertEquals(1, asked.count { it == "task begins" })
        }
    }

    @Test
    fun `a short call in the background plays on and ends the task`() {
        playing()
        states.inFront(false)
        call()
        after(3_000)
        callEnds()
        after(1_000)
        assertEquals(listOf(startAt(100_000)), starts)
        assertEquals(listOf("task begins", "activate true", "task ends"), asked)
    }

    /** Paused with the Camp, KJB in the background: held. */
    private fun held() {
        phone.free = true
        camp.holds = false
        states.inFront(true)
        playing()
        states.campPause()
        camp.holds = true
        states.inFront(false)
        assertEquals(listOf("activate true", "silence starts true"), asked)
        forget()
    }

    @Test
    fun `leaving the front while the Camp holds keeps the session and KJB running till the front or a Play`() {
        held()
        assertFalse(camp.front)
        after(60_000)
        assertEquals(emptyList(), asked)
        states.inFront(true)
        assertTrue(camp.front)
        assertEquals(listOf("silence stops"), asked)

        held()
        assertTrue(states.campPlay())
        assertEquals(listOf("activate true", "silence stops"), asked)
        assertEquals(listOf(startAt(100_000)), starts)

        // The silent sound does not start: as with no hold.
        playing()
        camp.starts = false
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        states.campPause()
        after(1_000)
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked.takeLast(3))
    }

    @Test
    fun `a hold that begins in the background keeps the session a pause was about to give back`() {
        playing()
        states.inFront(false)
        states.pause()
        camp.holds = true
        states.holdBegan()
        after(5_000)
        assertEquals(listOf("task begins", "activate true", "silence starts true", "task ends"), asked)
        // In front nothing is to keep running.
        states.inFront(true)
        forget()
        states.holdBegan()
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `the hold's end in the background gives the session back once`() {
        held()
        camp.holds = false
        states.holdEnded()
        states.holdEnded()
        after(5_000)
        assertEquals(listOf("silence stops", "task begins", "deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `KJB that leaves a hold for another app's sound or as its task ends early stops the silence first`() {
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        for (leave in listOf({ states.holdBegan() }, { configurationChanges(); states.taskExpired() })) {
            held()
            phone.othersSound = true
            leave()
            after(5_000)
            assertEquals(listOf("silence stops", "task begins", "deactivate, engine running false", "task ends"), asked)
            phone.othersSound = false
        }
    }

    @Test
    fun `a call in a hold ends the silence and its end brings it back but plays nothing and without leave to resume KJB goes`() {
        for (mayResume in listOf(true, false)) {
            phone.taskLeftMs = 30_000
            held()
            call()
            assertEquals(listOf("silence stops", "task begins"), asked)
            states.holdBegan()
            after(3_000)
            phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
            callEnds(mayResume)
            after(1_000)
            val then = if (mayResume) listOf("activate true", "silence starts true") else listOf("deactivate, engine running false")
            assertEquals(listOf("silence stops", "task begins") + then + "task ends", asked)
            assertPaused(PausedBy.CAMP)
        }
        phone.taskLeftMs = 30_000
        // Ten minutes of it, or KJB back in front in it, are no pause of the phone's either.
        held()
        states.inFront(true)
        call()
        after(FollowPort.SUPPRESS_LIMIT_MS + 1)
        phone.othersSound = false
        states.inFront(false)
        states.inFront(true)
        assertPaused(PausedBy.CAMP)
        callEnds()
        assertPaused(PausedBy.CAMP)
        assertEquals(emptyList(), starts)
    }

    @Test
    fun `a Camp paused in a call stays so after it and its own Play plays then`() {
        playing()
        call()
        states.campPause()
        assertFalse(states.campPlay())
        assertEquals(0, refusals)
        callEnds()
        assertPaused(PausedBy.CAMP)
        assertEquals(emptyList(), starts)
        assertTrue(states.campPlay())
        assertEquals(listOf(startAt(100_000)), starts)
    }

    @Test
    fun `the Camp's Play takes no sound from a call iOS would let it end nor in the background from another app`() {
        playing()
        call()
        phone.free = true
        assertFalse(states.campPlay { fail("let go") })
        assertEquals(emptyList(), activations)
        assertTrue(states.suppressed)
        callEnds()
        assertEquals(listOf(startAt(100_000)), starts)

        // Another app sounds over a Camp paused in the background, and then stops. In front the Camp may take the sound.
        playing()
        states.campPause()
        states.inFront(false)
        after(1_000)
        phone.othersSound = true
        forget()
        assertFalse(states.campPlay { fail("let go") })
        assertEquals(emptyList(), activations)
        assertPaused(PausedBy.CAMP)
        phone.othersSound = false
        assertTrue(states.campPlay())
        assertEquals(listOf(startAt(100_000)), starts)

        states.inFront(true)
        playing()
        states.campPause()
        phone.othersSound = true
        assertTrue(states.campPlay())
    }

    /** The Camp paused, KJB in front again beside another app's sound, which the Camp's next turns leave alone. */
    private fun backBesideAnotherApp() {
        states.inFront(true)
        playing()
        states.campPause()
        states.inFront(false)
        after(1_000)
        phone.othersSound = true
        states.inFront(true)
        forget()
        repeat(3) {
            assertFalse(states.campPlay { fail("let go") })
            after(500)
        }
        assertEquals(emptyList(), activations)
        assertTrue(phone.othersSound)
        // The button offers Play.
        assertPaused(PausedBy.CAMP)
        assertFalse(engine.isPlaying)
    }

    @Test
    fun `back in front beside another app's sound the Camp waits for a Play or a join or that app's silence`() {
        backBesideAnotherApp()
        states.play()
        assertEquals(listOf(startAt(100_000)), starts)

        backBesideAnotherApp()
        states.askedForCamp()
        assertTrue(states.campPlay())
        assertEquals(listOf(startAt(100_000)), starts)

        backBesideAnotherApp()
        phone.othersSound = false
        assertTrue(states.campPlay())
        assertEquals(listOf(startAt(100_000)), starts)
    }

    @Test
    fun `a Camp joined sounds over another app also after a call without leave to resume or one that iOS lets KJB end`() {
        // KJB opened beside the other app's sound, nothing played yet.
        phone.othersSound = true
        states.inFront(true)
        engine.load(items, 0, 0)
        states.askedForCamp()
        assertTrue(states.campPlay())

        playing()
        call()
        callEnds(mayResume = false)
        states.askedForCamp()
        assertTrue(states.campPlay())

        playing()
        call()
        states.askedForCamp()
        assertFalse(states.campPlay())
        phone.free = true
        assertTrue(states.campPlay())

        // Asked once: played in the background and paused, it leaves the next app its sound.
        states.inFront(false)
        states.campPause()
        phone.othersSound = true
        assertFalse(states.campPlay())
    }

    @Test
    fun `a media services reset in the wait at a song's end waits for the person too`() {
        playing()
        // The player pauses itself there, which PhoneStates is not told.
        engine.setPlayWhenReady(false)
        camp.holds = true
        states.servicesReset()
        assertFalse(states.campPlay())
        states.play()
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `the Camp's Play leaves the stops before it counted`() {
        playing()
        repeat(3) {
            configurationChanges()
            after(1_000)
        }
        states.campPlay()
        configurationChanges()
        after(1_000)
        assertPaused(PausedBy.PHONE)
    }

    @Test
    fun `the stops before a Camp's Play stay counted through a new output in its hold till KJB is opened`() {
        for (opened in listOf(false, true)) {
            playing()
            repeat(PhoneStates.MAX_RETRIES) {
                configurationChanges()
                after(1_000)
            }
            states.campPause()
            camp.holds = true
            configurationChanges()
            after(1_000)
            if (opened) {
                states.inFront(false)
                states.inFront(true)
            }
            camp.holds = false
            assertTrue(states.campPlay())
            configurationChanges()
            after(1_000)
            assertEquals(opened, engine.playWhenReady, "opened $opened")
        }
        assertEquals(listOf("iOS stopped the player 4 times in a row, paused at its place"), logged)
    }

    @Test
    fun `the Camp's Play has its own tries whatever new outputs took before it and plays on after the wait`() {
        playing()
        repeat(PhoneStates.MAX_RETRIES) {
            configurationChanges()
            after(1_000)
        }
        states.campPause()
        graph.refuses = true
        assertTrue(states.campPlay())
        graph.refuses = false
        after(1_000)
        assertTrue(engine.playWhenReady && engine.running)
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a hold that begins in front in the wait after a configuration change starts no silence there`() {
        playing()
        configurationChanges()
        camp.holds = true
        after(5_000)
        assertEquals(emptyList(), asked)
        assertEquals(emptyList(), starts)
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `the Camp's Play lets its held start go with the session its own and before anything sounds and one the engine makes in none of its tries is paused for the phone`() {
        playing()
        states.campPause()
        forget()
        var letGo = 0
        // A hold may begin in there too: from a paused player nothing of the song is heard before it.
        val answer = states.campPlay {
            letGo++
            assertEquals(listOf("activate true"), asked)
            assertEquals(emptyList(), starts)
            graph.refuses = true
        }
        assertEquals(true to 1, answer to letGo)
        assertTrue(engine.playWhenReady)
        after(60_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(1 + PhoneStates.MAX_RETRIES, starts.size)
        assertEquals(1, logged.size)
        assertEquals(1, letGo)
        graph.refuses = false
        assertTrue(states.campPlay())
        assertEquals(0, refusals)
    }

    @Test
    fun `a call that ends with leave to resume lets the Camp's next Play in and one without waits for a Play or the front`() {
        // Paused with the Camp as the call began, KJB in the background or in front: the Camp resumes in the call.
        for (inFront in listOf(false, true)) {
            held()
            states.inFront(inFront)
            call()
            assertFalse(states.campPlay())
            callEnds()
            assertTrue(states.campPlay())
            assertEquals(listOf(startAt(100_000)), starts)

            held()
            states.inFront(inFront)
            call()
            callEnds(mayResume = false)
            forget()
            repeat(3) {
                assertFalse(states.campPlay())
                after(500)
            }
            assertPaused(PausedBy.CAMP)
            assertEquals(emptyList(), activations)
            states.inFront(false)
            states.inFront(true)
            assertTrue(states.campPlay())
        }

        // KJB played as the call began: paused for the phone, till the person's own Play.
        playing()
        call()
        callEnds(mayResume = false)
        assertFalse(states.campPlay())
        assertPaused(PausedBy.PHONE)
        states.play()
        assertTrue(states.campPlay())
    }

    @Test
    fun `leaving the front with the Camp paused starts no silence beside another app's sound and back in front the Camp plays`() {
        playing()
        states.campPause()
        camp.holds = true
        camp.spareMs = 13_000
        camp.jobsMs = 4_000
        phone.othersSound = true
        forget()
        states.inFront(false)
        after(5_000)
        assertFalse(camp.front)
        assertEquals(listOf("task begins"), asked, "the person may be back while the task lasts")
        phone.taskLeftMs = 13_000
        after(5_000)
        assertEquals(listOf("task begins", "last jobs", "last jobs done", "deactivate, engine running false", "task ends"), asked)
        states.holdBegan()
        after(5_000)
        assertEquals(emptyList(), activations + asked.filter { it.startsWith("silence") })
        assertTrue(phone.othersSound)

        phone.othersSound = false
        states.inFront(true)
        assertTrue(camp.front)
        assertEquals(emptyList(), starts)
        assertTrue(states.campPlay())
        assertEquals(listOf(startAt(100_000)), starts)
    }

    @Test
    fun `home in the wait at a song's end keeps the session and the Camp's next song plays`() {
        for (first in listOf(true, false)) {
            states.inFront(true)
            camp.holds = false
            playing()
            if (first) states.inFront(false)
            // The player pauses itself at the song's end, which PhoneStates is not told.
            engine.setPlayWhenReady(false)
            camp.holds = true
            if (first) states.holdBegan() else states.inFront(false)
            after(5_000)
            assertEquals(listOf("activate true", "silence starts true"), asked)
            engine.seek(1, 0)
            assertTrue(states.campPlay())
            assertEquals(listOf("schedule 0 02 from 0"), starts)
        }
    }

    @Test
    fun `a call that ended without leave to resume is not made good by the next one's end`() {
        playing()
        call()
        callEnds(mayResume = false)
        call()
        callEnds()
        assertPaused(PausedBy.PHONE)
        assertEquals(emptyList(), starts)
    }

    @Test
    fun `a Camp paused after a call whose end no one told stays paused when it is told`() {
        playing()
        call()
        phone.othersSound = false
        states.inFront(false)
        states.inFront(true)
        assertPaused(PausedBy.PHONE)
        states.campPause()
        callEnds()
        assertPaused(PausedBy.CAMP)
        assertEquals(emptyList(), starts)
    }

    @Test
    fun `a call that outlives the task lets the Camp's last jobs run before KJB pauses and its end waits for them`() {
        camp.spareMs = 13_000
        camp.jobsMs = 4_000
        playing()
        states.inFront(false)
        call()
        phone.taskLeftMs = 13_000
        after(1_000)
        assertEquals(listOf("task begins", "last jobs"), asked)
        assertTrue(states.suppressed)
        after(4_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(listOf("task begins", "last jobs", "last jobs done", "task ends"), asked)

        // The Camp is still here after them: as the call's end says, unless another call began. Paused, KJB goes to sleep anew.
        val ends = listOf(
            { callEnds() } to listOf("activate true"),
            { callEnds(mayResume = false) } to listOf("last jobs", "last jobs done", "deactivate, engine running false"),
            { callEnds(mayResume = false); call() } to emptyList(),
        )
        for ((end, then) in ends) {
            phone.free = true
            phone.taskLeftMs = 30_000
            playing()
            call()
            after(1_000)
            assertEquals(listOf("task begins"), asked)
            phone.taskLeftMs = 13_000
            after(1_000)
            end()
            assertEquals(listOf("task begins", "last jobs"), asked)
            after(10_000)
            assertEquals(listOf("task begins", "last jobs", "last jobs done") + then + "task ends", asked)
            assertEquals("activate true" in then, engine.playWhenReady)
        }
    }

    @Test
    fun `a Play in the Camp's last jobs whose start fails is tried again once they are done`() {
        camp.jobsMs = 4_000
        playing()
        states.inFront(false)
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        call()
        after(3_900)
        phone.free = true
        graph.refuses = true
        states.play()
        graph.refuses = false
        after(1_000)
        assertEquals(listOf("task begins", "last jobs", "activate true", "last jobs done", "activate true", "task ends"), asked)
        assertTrue(engine.playWhenReady && engine.running)
    }

    @Test
    fun `iOS's early end of the task is not held up by the Camp's last jobs`() {
        camp.jobsMs = 4_000
        playing()
        states.inFront(false)
        call()
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        after(1_000)
        states.taskExpired()
        assertPaused(PausedBy.PHONE)
        assertEquals(listOf("task begins", "last jobs", "task ends"), asked)
        after(10_000)
        assertEquals(listOf("task begins", "last jobs", "task ends", "last jobs done"), asked)
    }

    @Test
    fun `the last jobs of a paused host in a call run to their end when they end its Camp`() {
        camp.jobsMs = 4_000
        held()
        call()
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        after(1_000)
        camp.holds = false
        states.holdEnded()
        after(4_000)
        assertEquals(listOf("silence stops", "task begins", "last jobs", "last jobs done", "task ends"), asked)
    }

    @Test
    fun `a media services reset in a Camp starts nothing by itself and a Play plays`() {
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        for (inHold in listOf(true, false)) {
            held()
            if (!inHold) {
                camp.holds = false
                assertTrue(states.campPlay())
                heardTo(100)
                forget()
            }
            states.servicesReset()
            camp.holds = true
            states.holdBegan()
            assertFalse(states.campPlay())
            after(5_000)
            assertPaused(PausedBy.PHONE)
            assertEquals(0, asked.count { it.startsWith("silence starts") })
            assertEquals("task ends", asked.last())
            assertEquals(1, asked.count { it.startsWith("deactivate") })
            states.play()
            assertTrue(engine.playWhenReady)
            engine.replace(graph)
        }

        // The person's own Pause stays theirs, and back in front the Camp may play again.
        held()
        states.pause()
        states.servicesReset()
        assertEquals(PausedBy.USER, states.pausedFor)
        states.inFront(true)
        assertTrue(states.campPlay())
    }

    @Test
    fun `a configuration change in a hold brings the silence back after the wait and in front does nothing`() {
        held()
        configurationChanges()
        after(PhoneStates.SETTLE_MS)
        assertEquals(listOf("silence stops", "task begins", "activate true", "silence starts true", "task ends"), asked)
        assertTrue(camp.sounds)
        assertPaused(PausedBy.CAMP)
        // The fourth in a row that hardly ran: KJB leaves.
        phone.taskLeftMs = PhoneStates.TASK_SPARE_MS
        repeat(3) {
            forget()
            configurationChanges()
            after(1_000)
        }
        assertEquals(listOf("silence stops", "task begins", "deactivate, engine running false", "task ends"), asked)

        // A start held in front, asked to play already: the Camp starts it.
        states.inFront(true)
        camp.holds = false
        playing()
        camp.holds = true
        configurationChanges()
        after(5_000)
        assertEquals(emptyList(), asked)
        assertEquals(emptyList(), starts)
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `the Camp's silence that did not start as the front was lost in the wait is tried again at its end`() {
        playing()
        states.campPause()
        camp.holds = true
        configurationChanges()
        after(100)
        camp.starts = false
        states.inFront(false)
        val left = listOf("activate true", "silence starts false", "task begins")
        after(0)
        assertEquals(left, asked)
        camp.starts = true
        after(1_000)
        assertEquals(left + listOf("activate true", "silence starts true", "task ends"), asked)
        // Nor does the wait for the task's end go on under it.
        phone.taskLeftMs = 0
        after(5_000)
        assertEquals(left.size + 3, asked.size, "$asked")
        assertTrue(camp.sounds)
    }

    @Test
    fun `the Camp's silence comes back after every new output once it ran a while`() {
        held()
        repeat(PhoneStates.MAX_RETRIES + 2) {
            configurationChanges()
            assertFalse(camp.sounds)
            after(PhoneStates.SETTLE_MS + PhoneStates.PLAYED_MS)
            assertTrue(camp.sounds)
        }
        assertEquals(PhoneStates.MAX_RETRIES + 2, asked.count { it == "silence starts true" })
        assertEquals(0, asked.count { it.startsWith("deactivate") })
    }

    @Test
    fun `after a Play in the background the Camp's own takes no sound from the next app`() {
        playing()
        states.inFront(false)
        states.pause()
        states.play()
        states.campPause()
        phone.othersSound = true
        assertFalse(states.campPlay())
        assertTrue(phone.othersSound)
        assertFalse(engine.playWhenReady)
    }

    @Test
    fun `headphones out in a hold is the person's own Pause in the background alone`() {
        held()
        states.outputChanged(lost = true)
        assertPaused(PausedBy.USER)
        after(5_000)
        assertEquals(0, asked.count { it.startsWith("deactivate") })

        held()
        states.inFront(true)
        states.outputChanged(lost = true)
        assertPaused(PausedBy.CAMP)
    }

    @Test
    fun `a background task iOS ends early ends at once with KJB paused and the session given back`() {
        playing()
        states.inFront(false)
        call()
        states.taskExpired()
        assertPaused(PausedBy.PHONE)
        assertEquals(listOf("task begins", "task ends"), asked)
        after(60_000)
        assertEquals(2, asked.size)
        callEnds()
        assertTrue(engine.playWhenReady)

        playing()
        states.pause()
        states.taskExpired()
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)
        after(60_000)
        assertEquals(3, asked.size)
        states.taskExpired()
        assertEquals(3, asked.size)

        // In the wait for another try.
        playing()
        call()
        graph.refuses = true
        callEnds()
        states.taskExpired()
        assertPaused(PausedBy.PHONE)
        after(60_000)
        assertEquals(1, starts.size)
        assertEquals(listOf("task begins", "activate true", "deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `a Camp that comes after the player hears that KJB has left the front and its hold keeps KJB going`() {
        val player = PhoneStates(engine, phone, time.backgroundScope, player = engine::setPlayWhenReady, rebuild = {}, refused = {}, nowMs = { time.testScheduler.currentTime }, log = {})
        player.inFront(false)
        player.attach(camp)
        assertFalse(camp.front)
        camp.holds = true
        player.holdBegan()
        assertTrue(camp.sounds, "$asked")
    }
}

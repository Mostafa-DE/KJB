package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.library.song
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

    private val items = (1..2).map { Projected(it.toLong(), song("Music/Harbour Glass/0$it Paper Lantern $it.flac", album = "Harbour Glass", track = it, durationMs = 180_000)) }
    private val graph = SlotEngineTest.FakeNodeGraph().apply { items.forEach { formats[it.song.path] = SongFormat(48_000, 180 * 48_000L) } }
    private val engine: SlotEngine = SlotEngine(graph, object : SlotListener {
        /** As IosPlayerGraph's is to tell each pause the player makes itself (I3f). */
        override fun onEnded() = states.pause()

        override fun onError(error: SlotError, next: Int) {
            if (!engine.playWhenReady) states.pause()
        }
    }, following = { following })
    private val phone = FakePhone()
    private val time = TestScope()
    private var keptMs = 0L
    private val logged = mutableListOf<String>()
    private var refusals = 0

    /** A live Camp's follower drives the player. */
    private var following = false
    private var rebuilt = 0
    private var newGraph = graph

    /** What iOS tells while a start still runs. */
    private var inStart = {}
    private val states = PhoneStates(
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
        refused = { refusals++ },
        nowMs = { time.testScheduler.currentTime + keptMs },
        log = { logged += it },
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
        states.configurationChanged()
        after(1_000)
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
        states.configurationChanged()
        assertTrue(engine.playWhenReady)
        after(PhoneStates.SETTLE_MS - 1)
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
        states.configurationChanged()
        after(1_000)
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
        assertEquals(1 + PhoneStates.MAX_STARTS, starts.size)
        assertEquals(1, logged.size)

        states.inFront(false)
        after(1_000)
        forget()
        states.play()
        after(60_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(1 + PhoneStates.MAX_STARTS, starts.size)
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
            assertEquals(1 + PhoneStates.MAX_STARTS, starts.size)

            graph.refuses = true
            configurationChanges()
            after(2 * PhoneStates.SETTLE_MS)
            graph.refuses = false
            after(PhoneStates.SETTLE_MS)
            assertTrue(engine.playWhenReady && engine.running)
            assertEquals(1 + 2 * PhoneStates.MAX_STARTS, starts.size)
            assertEquals(emptyList(), logged)
        }
    }

    @Test
    fun `starts that iOS stops as soon as they play end too however long each takes and however many fail between them`() {
        for (tookMs in listOf(5_000L, 0L)) for (failed in 0 until PhoneStates.MAX_STARTS) {
            phone.startsInMs = tookMs
            logged.clear()
            playing()
            repeat(PhoneStates.MAX_STARTS + 1) {
                graph.refuses = failed > 0
                configurationChanges()
                after(failed * PhoneStates.SETTLE_MS)
                graph.refuses = false
                after(PhoneStates.SETTLE_MS)
            }
            assertPaused(PausedBy.PHONE)
            assertEquals(PhoneStates.MAX_STARTS * (failed + 1), starts.size)
            assertEquals(1, logged.size)
        }
    }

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
        assertEquals(PhoneStates.MAX_STARTS, starts.size)
        assertEquals(1, logged.size)
    }

    @Test
    fun `a call's end and a Play have their own tries whatever new outputs took before them`() {
        for (start in listOf({ callEnds() }, { states.play() })) {
            playing()
            repeat(PhoneStates.MAX_STARTS) {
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
        assertEquals(1, refusals)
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

        phone.output = OutputKey(OutputKind.BLUETOOTH, "Harbour Buds")
        playing()
        phone.output = OutputKey.SPEAKER
        configurationChanges()
        after(1_000)
        assertPaused(PausedBy.USER)
        assertEquals(emptyList(), starts)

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
        assertEquals(1, logged.size)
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
    fun `starts after a configuration change that all fail pause at the place and one the session refuses does at once`() {
        playing()
        graph.refuses = true
        configurationChanges()
        after(60_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(PhoneStates.MAX_STARTS, starts.size)
        assertEquals(1, logged.size)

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
}

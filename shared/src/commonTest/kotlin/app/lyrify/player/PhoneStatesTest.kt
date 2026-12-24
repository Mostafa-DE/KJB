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

/** What the iPhone's notices do to the real [SlotEngine] over a fake graph, a fake phone and a clock run by hand. Made-up names only. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneStatesTest {
    /** The session and the task as KJB asks for them, in order, with the engine's rest among them. */
    private val asked = mutableListOf<String>()

    private inner class FakePhone : Phone {
        /** Nothing else holds the sound. */
        var free = true
        override var output = OutputKey(OutputKind.WIRED)
        override var taskLeftMs = 30_000L

        override fun activate(): Boolean = free.also { asked += "activate $it" }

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

    /** Its silent sound, started and stopped, joins [asked]. */
    private inner class FakeCamp : CampHold {
        override var holds = false
        override var spareMs = PhoneStates.TASK_SPARE_MS
        var front = true
        var starts = true
        private var sounds = false

        /** A host's last jobs take this long; null with no Camp. */
        var jobsMs: Long? = null

        override fun front(on: Boolean) {
            front = on
        }

        override fun start(): Boolean {
            if (!sounds) asked += "silence starts $starts"
            sounds = starts
            return sounds
        }

        override fun stop() {
            if (sounds) asked += "silence stops"
            sounds = false
        }

        override suspend fun callOutlived() {
            val lastMs = jobsMs ?: return
            asked += "last jobs"
            delay(lastMs)
            asked += "last jobs done"
        }
    }

    private val items = (1..2).map { Projected(it.toLong(), song("Music/Harbour Glass/0$it Paper Lantern $it.flac", album = "Harbour Glass", track = it, durationMs = 180_000)) }
    private val graph = SlotEngineTest.FakeNodeGraph().apply { items.forEach { formats[it.song.path] = SongFormat(48_000, 180 * 48_000L) } }
    private val engine = SlotEngine(graph, object : SlotListener {})
    private val phone = FakePhone()
    private val camp = FakeCamp()
    private val time = TestScope()
    private val logged = mutableListOf<String>()
    private var refusals = 0
    private var rebuilt = 0
    private val states = PhoneStates(
        engine,
        phone,
        time.backgroundScope,
        player = engine::setPlayWhenReady,
        rebuild = {
            rebuilt++
            engine.replace(SlotEngineTest.FakeNodeGraph().apply {
                formats += graph.formats
                running = false
            })
        },
        refused = { refusals++ },
        nowMs = { time.testScheduler.currentTime },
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

    private val starts: List<String> get() = graph.calls.filter { it.startsWith("schedule 0") }

    private fun startAt(ms: Long) = "schedule 0 01 from ${ms * 48}"

    private fun call() {
        graph.stopItself()
        phone.free = false
        states.interruptionBegan(outputLost = false)
    }

    private fun callEnds(mayResume: Boolean = true) {
        phone.free = true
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
    fun `back in front with no end told KJB stays paused once the sound is free and held while it is not`() {
        playing()
        call()
        states.inFront(false)
        states.inFront(true)
        assertTrue(states.suppressed)
        phone.free = true
        states.inFront(false)
        states.inFront(true)
        assertPaused(PausedBy.PHONE)
        // The mark is gone: an end told late plays nothing.
        callEnds()
        assertPaused(PausedBy.PHONE)
        assertEquals(emptyList(), starts)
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
            after(PhoneStates.STARTS_IN_MS)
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
    fun `three starts in five seconds are the most and the fourth pauses with one line logged`() {
        playing()
        repeat(3) {
            configurationChanges()
            after(1_000)
        }
        assertEquals(3, starts.size)
        assertTrue(engine.playWhenReady)
        configurationChanges()
        after(1_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(3, starts.size)
        assertEquals(1, logged.size)
        assertEquals(0, refusals)

        // Spread out, each plays on.
        playing()
        after(PhoneStates.STARTS_IN_MS)
        repeat(5) {
            configurationChanges()
            after(2_000)
        }
        assertEquals(5, starts.size)
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `a start after a configuration change that fails pauses at the place and tries no more`() {
        playing()
        graph.refuses = true
        configurationChanges()
        after(5_000)
        assertPaused(PausedBy.PHONE)
        assertEquals(1, starts.size)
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
    fun `a call in a hold ends the silence and its end brings it back but plays nothing`() {
        for (mayResume in listOf(true, false)) {
            held()
            call()
            assertEquals(listOf("silence stops", "task begins"), asked)
            states.holdBegan()
            after(3_000)
            callEnds(mayResume)
            after(1_000)
            assertEquals(listOf("silence stops", "task begins", "activate true", "silence starts true", "task ends"), asked)
            assertPaused(PausedBy.CAMP)
        }
        // Ten minutes of it, or KJB back in front in it, are no pause of the phone's either.
        held()
        states.inFront(true)
        call()
        after(FollowPort.SUPPRESS_LIMIT_MS + 1)
        phone.free = true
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
    fun `the Camp's Play in a call iOS allows ends the mark and leaves the starts counted`() {
        playing()
        call()
        phone.free = true
        assertTrue(states.campPlay())
        states.interruptionEnded(mayResume = false)
        assertTrue(engine.playWhenReady && !states.suppressed)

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
    fun `a call that outlives the task lets the Camp's last jobs run before KJB pauses and its end stops waiting for them`() {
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

        phone.free = true
        playing()
        call()
        after(1_000)
        callEnds()
        after(10_000)
        assertEquals(listOf("task begins", "last jobs", "activate true", "task ends"), asked)
        assertTrue(engine.playWhenReady)
    }

    @Test
    fun `a media services reset in a Camp starts nothing by itself and a Play plays`() {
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
        camp.stop()
        forget()
        configurationChanges()
        after(PhoneStates.SETTLE_MS)
        assertEquals(listOf("task begins", "activate true", "silence starts true", "task ends"), asked)
        assertPaused(PausedBy.CAMP)
        // The fourth in five seconds: KJB leaves.
        repeat(3) {
            forget()
            camp.stop()
            configurationChanges()
            after(1_000)
        }
        assertEquals("task ends", asked.last())
        assertEquals(1, asked.count { it.startsWith("deactivate") })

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
    }
}

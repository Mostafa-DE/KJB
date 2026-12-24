@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** The iPhone's audio session, its output and the time iOS gives KJB in the background, as [PhoneStates] uses them. */
@HiddenFromObjC
interface Phone {
    /**
     * The session made KJB's, only for a start: other apps' sound stops, and iOS may allow it in a call. False when iOS
     * refuses. The category is set each time, as a media services reset forgets it.
     */
    fun activate(): Boolean

    /** The session given back: other apps may go on. */
    fun deactivate()

    /** Whether another app's sound, or a call's, plays that KJB's own would stop. Asking takes nothing. */
    val othersSound: Boolean

    val output: OutputKey

    fun beginTask()

    fun endTask()

    /** What is left of the background task. */
    val taskLeftMs: Long
}

/**
 * What the phone's notices do to the [engine]: calls, outputs that come and go, a media services reset, and leaving the
 * front (i-plan.md, I3e). [player] is the player's Play and Pause, [rebuild] its new graph, [refused] tells the person that
 * a call holds the sound (S-12). Every call on the main thread.
 */
@HiddenFromObjC
class PhoneStates(
    private val engine: SlotEngine,
    private val phone: Phone,
    private val scope: CoroutineScope,
    private val player: (Boolean) -> Unit,
    private val rebuild: () -> Unit,
    private val refused: () -> Unit,
    private val nowMs: () -> Long,
    private val log: (String) -> Unit,
) {
    /** Who made the last pause. */
    var pausedFor: PausedBy = PausedBy.USER
        private set

    /** A call holds what played: its end, told with leave to resume, plays on, also once KJB paused for it. */
    private var held = false
        set(value) {
            field = value
            engine.suppressed = value
        }

    /** Held by the phone (a call), still asked to play. */
    val suppressed: Boolean get() = held && engine.playWhenReady

    /** The output KJB last played on, or the person last chose. */
    private var output = phone.output
    private var front = true

    /** The background task runs. */
    private var tasked = false

    /** A call's [FollowPort.SUPPRESS_LIMIT_MS]. */
    private var limit: Job? = null

    /** The wait after a configuration change, or a start the engine did not make. */
    private var settling: Job? = null

    /** In the background: a call's wait for its end, or the session's for the last sound. */
    private var leaving: Job? = null

    /** When a start last made the engine run. */
    private var startedMs = 0L

    /** The stops in a row, each before the engine had run for [PLAYED_MS]; past [MAX_STARTS] KJB gives up. A longer run counts anew. */
    private var stops = 0

    fun play() {
        if (!phone.activate()) return refused()
        stops = 0
        start()
    }

    /**
     * The person's Pause. The player's owner also tells here each pause the player made itself (the queue's end, no song
     * readable, the bridge's stop): the session goes back in the background, and no call's end undoes it.
     */
    fun pause() {
        held = false
        pause(PausedBy.USER)
    }

    /**
     * A call or Siri began, or, [outputLost], iOS tells headphones out this way too (from iOS 17). Not for the late notice of
     * a session iOS took as it suspended KJB (AppWasSuspended): it may come after a Play, and no end follows.
     */
    fun interruptionBegan(outputLost: Boolean) {
        if (outputLost) return outputChanged(lost = true)
        if (!engine.playWhenReady) return
        stopWaiting()
        held = true
        limit = scope.launch {
            delay(FollowPort.SUPPRESS_LIMIT_MS)
            pause(PausedBy.PHONE)
        }
        if (!front) holdInBackground()
    }

    fun interruptionEnded(mayResume: Boolean) {
        if (!held) return
        if (!mayResume || !phone.activate()) return pause(PausedBy.PHONE)
        stops = 0
        start()
    }

    /** The output changed: the device before went away ([lost]), or another one came or was chosen. */
    fun outputChanged(lost: Boolean) {
        output = phone.output
        if (!lost || !held && !engine.playWhenReady) return
        held = false
        pause(PausedBy.USER)
    }

    /** The engine's configuration changed: the phone stopped it. */
    fun configurationChanged() {
        if (held || !engine.playWhenReady || engine.running || settling?.isActive == true) return
        stops = if (nowMs() - startedMs < PLAYED_MS) stops + 1 else 1
        settle(if (stops > MAX_STARTS) 0 else MAX_STARTS)
    }

    /** The wait, then a start with [tries] left. */
    private fun settle(tries: Int) {
        if (!front) beginTask()
        // The notice of a new output may come while the start it stopped still runs.
        settling?.cancel()
        settling = scope.launch {
            delay(SETTLE_MS)
            settled(tries)
        }
    }

    private fun settled(tries: Int) {
        // A seek or another song started it.
        if (engine.running) return endTask()
        // The player paused itself.
        if (!engine.playWhenReady) return if (front) Unit else leave()
        // Fallen back to the speaker, and no notice told why.
        if (output.kind != OutputKind.SPEAKER && phone.output.kind == OutputKind.SPEAKER) return pause(PausedBy.USER)
        if (tries > 0 && phone.activate()) return start(tries - 1)
        log("the player did not start, paused at its place")
        pause(PausedBy.PHONE)
    }

    fun servicesReset() {
        stopWaiting()
        held = false
        if (engine.playWhenReady) pausedFor = PausedBy.PHONE
        rebuild()
        if (!front) leave()
    }

    /** KJB came to the front or left it. */
    fun inFront(front: Boolean) {
        this.front = front
        leaving?.cancel()
        if (!front) {
            return when {
                suppressed -> holdInBackground()
                !engine.playWhenReady -> leave()
                // Suspended in the wait, KJB would start by itself when next opened.
                settling?.isActive == true -> beginTask()
                else -> Unit
            }
        }
        // iOS promises no end to an app it suspended; one told later still plays on.
        if (suppressed && !phone.othersSound) pause(PausedBy.PHONE)
        endTask()
    }

    /** Playing on from its place, the session KJB's; an engine that doesn't run is tried again [tries] times. */
    private fun start(tries: Int = MAX_STARTS) {
        stopWaiting()
        held = false
        output = phone.output
        player(true)
        // iOS may have stopped the engine for a new output just then: tried again.
        if (engine.stalled) return settle(tries)
        startedMs = nowMs()
        // Paused again in there (the queue's end), the task lasts till the session is back.
        if (leaving?.isActive != true) endTask()
    }

    private fun pause(by: PausedBy) {
        stopWaiting()
        pausedFor = by
        player(false)
        if (!front) leave()
    }

    private fun stopWaiting() {
        limit?.cancel()
        settling?.cancel()
        leaving?.cancel()
    }

    /** A call in the background: its end may come while the task lasts. */
    private fun holdInBackground() {
        beginTask()
        leaving = scope.launch {
            while (phone.taskLeftMs > TASK_SPARE_MS) delay(TASK_LOOK_MS)
            pause(PausedBy.PHONE)
        }
    }

    /** Paused in the background: the session goes back once the last sound is out. A call has it already. */
    private fun leave() {
        beginTask()
        if (held) return endTask()
        leaving = scope.launch {
            if (engine.running) delay(engine.restInMs)
            engine.rest()
            phone.deactivate()
            endTask()
        }
    }

    private fun beginTask() {
        if (tasked) return
        tasked = true
        phone.beginTask()
    }

    private fun endTask() {
        if (!tasked) return
        tasked = false
        phone.endTask()
    }

    companion object {
        /** After a configuration change or a failed start, how long KJB waits for what else the phone tells of it. A guess (I6). */
        const val SETTLE_MS: Long = 250

        /** The most tries after one stop, and the most stops in a row ([PLAYED_MS]). */
        const val MAX_STARTS: Int = 3

        /** An engine that ran this long after its start plays. A guess (I6). */
        const val PLAYED_MS: Long = 1_500

        /** What a background task keeps for its last jobs. */
        const val TASK_SPARE_MS: Long = 5_000
        private const val TASK_LOOK_MS: Long = 1_000
    }
}

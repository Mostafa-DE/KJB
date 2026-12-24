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
    /** The session made KJB's before every start; false while something else (a call) holds the sound. */
    fun activate(): Boolean

    /** The session given back: other apps may go on. */
    fun deactivate()

    val output: OutputKey

    fun beginTask()

    fun endTask()

    /** What is left of the background task. */
    val taskLeftMs: Long
}

/**
 * The Camp live on this phone, as [PhoneStates] keeps KJB running for it while the player is silent (state-table.md 2b). When
 * the silent sound that does so runs is [PhoneStates]' to say, how it is made the Camp's.
 */
@HiddenFromObjC
interface CampHold {
    /** The Camp is live here and the player silent: true as soon as a pause is made, false once a hold reached its cap. */
    val holds: Boolean

    fun front(on: Boolean)

    /** The silent sound plays, begun now or already on, the session KJB's by then; false when it did not start. */
    fun start(): Boolean

    fun stop()

    /** What the Camp's last jobs here need of the background task ([callOutlived]). */
    val spareMs: Long

    /** A call outlives the background task: a host's Camp ends or goes to a member before KJB is suspended. */
    suspend fun callOutlived()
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
    private val camp: CampHold? = null,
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

    /** The wait after a configuration change. */
    private var settling: Job? = null

    /** In the background: a call's wait for its end, or the session's for the last sound. */
    private var leaving: Job? = null

    /** When KJB last started after configuration changes. */
    private var starts = emptyList<Long>()

    fun play() {
        if (!phone.activate()) return refused()
        starts = emptyList()
        start()
    }

    fun pause() {
        held = false
        pause(PausedBy.USER)
    }

    /** The Camp's own Play, or its held start let go: false, and nothing told to the person, while a call holds the sound. */
    fun campPlay(): Boolean = false

    /** The Camp's own Pause (paused for everyone): in a call its end plays nothing then, but the Camp may. */
    fun campPause() = Unit

    /** [CampHold.holds] turned true. */
    fun holdBegan() = Unit

    /** [CampHold.holds] turned false and nothing plays: the Camp ended, KJB left it, or the hold reached its cap. */
    fun holdEnded() = Unit

    /** iOS ends the background task before its time. */
    fun taskExpired() = Unit

    /** A call or Siri began, or, [outputLost], iOS tells headphones out this way too (from iOS 17). */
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
        if (mayResume && phone.activate()) start() else pause(PausedBy.PHONE)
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
        if (!front) beginTask()
        settling = scope.launch {
            delay(SETTLE_MS)
            settled()
        }
    }

    private fun settled() {
        if (engine.running) return
        // Fallen back to the speaker, and no notice told why.
        if (output.kind != OutputKind.SPEAKER && phone.output.kind == OutputKind.SPEAKER) return pause(PausedBy.USER)
        starts = starts.filter { nowMs() - it < STARTS_IN_MS }
        if (starts.size < MAX_STARTS && phone.activate()) {
            starts += nowMs()
            start()
            if (engine.running) return
        }
        log("the player did not go on after its output changed, paused at its place")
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
        if (!front) return if (suppressed) holdInBackground() else if (!engine.playWhenReady) leave() else Unit
        leaving?.cancel()
        // iOS promises no end to an app it suspended: the sound free again is one, with no leave to resume.
        if (held && phone.activate()) {
            held = false
            pause(PausedBy.PHONE)
        }
        endTask()
    }

    /** Playing on from its place, the session KJB's. */
    private fun start() {
        stopWaiting()
        held = false
        output = phone.output
        player(true)
        endTask()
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
        /** After a configuration change, how long KJB waits for what else the phone tells of it. A guess (I6). */
        const val SETTLE_MS: Long = 250

        /** At most [MAX_STARTS] starts in this long after configuration changes. */
        const val STARTS_IN_MS: Long = 5_000
        const val MAX_STARTS: Int = 3

        /** What a background task keeps for its last jobs. */
        const val TASK_SPARE_MS: Long = 5_000
        private const val TASK_LOOK_MS: Long = 1_000
    }
}

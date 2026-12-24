@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.audio.OutputKey
import kotlinx.coroutines.CoroutineScope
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

    /** Held by the phone (a call), still asked to play. */
    val suppressed: Boolean get() = false

    fun play() = player(true)

    fun pause() = player(false)

    /** A call or Siri began, or, [outputLost], iOS tells headphones out this way too (from iOS 17). */
    fun interruptionBegan(outputLost: Boolean) = Unit

    fun interruptionEnded(mayResume: Boolean) = Unit

    /** The output changed: the device before went away ([lost]), or another one came or was chosen. */
    fun outputChanged(lost: Boolean) = Unit

    /** The engine's configuration changed: the phone stopped it. */
    fun configurationChanged() = Unit

    fun servicesReset() = Unit

    /** KJB came to the front or left it. */
    fun inFront(front: Boolean) = Unit

    companion object {
        /** After a configuration change, how long KJB waits for what else the phone tells of it. A guess (I6). */
        const val SETTLE_MS: Long = 250

        /** At most [MAX_STARTS] starts in this long after configuration changes. */
        const val STARTS_IN_MS: Long = 5_000
        const val MAX_STARTS: Int = 3

        /** What a background task keeps for its last jobs. */
        const val TASK_SPARE_MS: Long = 5_000
    }
}

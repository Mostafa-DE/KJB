@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.phoneLog
import app.lyrify.sinceBootNanos
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionReasonAppWasSuspended
import platform.AVFAudio.AVAudioSessionInterruptionReasonKey
import platform.AVFAudio.AVAudioSessionInterruptionReasonRouteDisconnected
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.AVAudioSessionPortBluetoothA2DP
import platform.AVFAudio.AVAudioSessionPortBluetoothHFP
import platform.AVFAudio.AVAudioSessionPortBluetoothLE
import platform.AVFAudio.AVAudioSessionPortBuiltInReceiver
import platform.AVFAudio.AVAudioSessionPortBuiltInSpeaker
import platform.AVFAudio.AVAudioSessionPortCarAudio
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.AVAudioSessionPortHeadphones
import platform.AVFAudio.AVAudioSessionPortLineOut
import platform.AVFAudio.AVAudioSessionPortUSBAudio
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonNoSuitableRouteForCategory
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.AVAudioSessionRouteChangeReasonUnknown
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.currentRoute
import platform.AVFAudio.secondaryAudioShouldBeSilencedHint
import platform.AVFAudio.setActive
import platform.Foundation.NSError
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSThread
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/** UIApplication's background tasks, a fake in tests: a test has no application. */
internal interface BackgroundTasks {
    /** The task begun; [UIBackgroundTaskInvalid] when iOS gives none. */
    fun begin(expired: () -> Unit): ULong

    fun end(task: ULong)

    val leftSeconds: Double
}

internal class AppTasks(private val name: String) : BackgroundTasks {
    override fun begin(expired: () -> Unit): ULong = UIApplication.sharedApplication.beginBackgroundTaskWithName(name, expired)

    override fun end(task: ULong) = UIApplication.sharedApplication.endBackgroundTask(task)

    override val leftSeconds: Double get() = UIApplication.sharedApplication.backgroundTimeRemaining
}

/** [Phone] over AVAudioSession and [tasks]; [expired] is called as iOS ends the task early. Main thread only. */
internal class IosPhone(
    private val expired: () -> Unit,
    private val tasks: BackgroundTasks = AppTasks("player"),
    private val nowMs: () -> Long = { sinceBootNanos() / 1_000_000 },
) : Phone {
    private val session = AVAudioSession.sharedInstance()
    private var task = UIBackgroundTaskInvalid
    private var begunMs = 0L

    override fun activate(): Boolean =
        done("category") { session.setCategory(AVAudioSessionCategoryPlayback, it) } && done("start") { session.setActive(true, it) }

    override fun deactivate() {
        done("end") { session.setActive(false, AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation, it) }
    }

    override val othersSound: Boolean get() = session.secondaryAudioShouldBeSilencedHint

    override val output: OutputKey
        get() = (session.currentRoute.outputs.firstOrNull() as? AVAudioSessionPortDescription).let { outputOf(it?.portType, it?.portName.orEmpty()) }

    override fun beginTask() {
        begunMs = nowMs()
        task = tasks.begin {
            expired()
            // iOS ends an app that leaves a task open.
            endTask()
        }
    }

    override fun endTask() {
        if (task == UIBackgroundTaskInvalid) return
        tasks.end(task)
        task = UIBackgroundTaskInvalid
    }

    /** iOS tells no end to it till KJB is in the background, so never more than one task's time; none with no task given. */
    override val taskLeftMs: Long get() = if (task == UIBackgroundTaskInvalid) 0 else minOf((tasks.leftSeconds * 1000).toLong(), begunMs + TASK_MS - nowMs())

    private fun done(what: String, call: (CPointer<ObjCObjectVar<NSError?>>) -> Boolean): Boolean = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        call(error.ptr).also { if (!it) phoneLog("player session $what refused (${error.value?.code})") }
    }

    internal companion object {
        /** What iOS gives a task about now; Apple promises no number (I6). */
        const val TASK_MS: Long = 30_000
    }
}

/** The output of a route's port of [type]; the phone itself when the route has none. */
internal fun outputOf(type: String?, name: String): OutputKey = when (type) {
    null, AVAudioSessionPortBuiltInSpeaker, AVAudioSessionPortBuiltInReceiver -> OutputKey.SPEAKER
    AVAudioSessionPortHeadphones, AVAudioSessionPortLineOut -> OutputKey(OutputKind.WIRED)
    AVAudioSessionPortUSBAudio -> OutputKey(OutputKind.USB)
    AVAudioSessionPortBluetoothA2DP, AVAudioSessionPortBluetoothHFP, AVAudioSessionPortBluetoothLE -> OutputKey(OutputKind.BLUETOOTH, name.trim().takeIf { it.isNotEmpty() })
    AVAudioSessionPortCarAudio -> OutputKey(OutputKind.CAR)
    else -> OutputKey(OutputKind.OTHER)
}

/** What iOS tells of the sound and of the front, into [states] on the main thread, and [left] as KJB is left, till each one here is removed. */
internal fun phoneNotices(states: PhoneStates, left: () -> Unit, log: (String) -> Unit): List<NSObjectProtocol> {
    val center = NSNotificationCenter.defaultCenter

    val lock = SynchronizedObject()
    val waiting = ArrayDeque<() -> Unit>()
    fun next() = synchronized(lock) { waiting.removeFirstOrNull() }

    // In the order they come, and never waited for: iOS posts some on threads of its own, the engine's from inside it.
    fun sound(name: String?, act: ((String?) -> ULong?) -> Unit) = center.addObserverForName(name, null, null) { notice ->
        synchronized(lock) { waiting.addLast { act { key -> (notice?.userInfo?.get(key) as? NSNumber)?.unsignedLongLongValue } } }
        dispatch_async(dispatch_get_main_queue()) {
            whyTold += "NOTICE $name ${notice?.userInfo}"
            next()?.invoke()
        }
    }

    // Without a queue, as only then Apple promises it told before UIKit's post on the main thread returns: KJB may be
    // suspended after it, its task not begun. The sound's still waiting go first, as they were posted.
    fun front(name: String?, front: Boolean) = center.addObserverForName(name, null, null) { _ ->
        fun tell() {
            while (true) (next() ?: break)()
            states.inFront(front)
            if (!front) left()
        }
        if (NSThread.isMainThread) tell() else dispatch_async(dispatch_get_main_queue()) { tell() }
    }

    return listOf(
        sound(AVAudioSessionInterruptionNotification) { told ->
            val reason = told(AVAudioSessionInterruptionReasonKey)
            when (told(AVAudioSessionInterruptionTypeKey)) {
                // Told late, once KJB runs again, of a session iOS took as it suspended KJB: no call.
                AVAudioSessionInterruptionTypeBegan -> if (reason != AVAudioSessionInterruptionReasonAppWasSuspended) states.interruptionBegan(outputLost = reason == AVAudioSessionInterruptionReasonRouteDisconnected)
                AVAudioSessionInterruptionTypeEnded -> states.interruptionEnded(mayResume = (told(AVAudioSessionInterruptionOptionKey) ?: 0uL) and AVAudioSessionInterruptionOptionShouldResume != 0uL)
            }
        },
        sound(AVAudioSessionRouteChangeNotification) { told ->
            val reason = told(AVAudioSessionRouteChangeReasonKey)
            log("player output changed, reason $reason")
            when (reason) {
                AVAudioSessionRouteChangeReasonOldDeviceUnavailable -> states.outputChanged(lost = true)
                // Nobody chose it: a fall back to the speaker then pauses (PhoneStates).
                null, AVAudioSessionRouteChangeReasonUnknown, AVAudioSessionRouteChangeReasonNoSuitableRouteForCategory -> states.routed()
                else -> states.outputChanged(lost = false)
            }
        },
        sound(AVAudioEngineConfigurationChangeNotification) { states.configurationChanged() },
        sound(AVAudioSessionMediaServicesWereResetNotification) { states.servicesReset() },
        front(UIApplicationDidEnterBackgroundNotification, front = false),
        front(UIApplicationWillEnterForegroundNotification, front = true),
    )
}

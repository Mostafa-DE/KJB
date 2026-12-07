package app.lyrify.spike

import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
// Wildcards: Kotlin/Native imports Objective-C category members (AVAudioSession's latency and buffer) as extensions.
import platform.AVFAudio.*
import platform.Foundation.*
import platform.UIKit.*
import platform.posix.CLOCK_MONOTONIC_RAW
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.clock_gettime_nsec_np
import kotlin.math.floor

/** The two clocks of state table F-23: awake stops while the phone sleeps, boot counts on (F-T1, A-24). */
object Clocks {
    fun awakeMs(): Long = (clock_gettime_nsec_np(CLOCK_UPTIME_RAW.toUInt()) / 1_000_000u).toLong()

    // MONOTONIC_RAW is mach_continuous_time, awake's timebase plus sleep; plain MONOTONIC is wall clock minus boot time.
    fun bootMs(): Long = (clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW.toUInt()) / 1_000_000u).toLong()
}

/**
 * Every check's results, as lines a tester copies or finds in Files (Documents/report.txt), stamped with the boot
 * clock. Lines name check, route and counts only: never a key, a mailbox or a token.
 */
object Report {
    val lines = MutableStateFlow<List<String>>(emptyList())

    fun add(check: String, text: String) {
        lines.value = lines.value + "${Clocks.bootMs()} [$check] $text"
        println("spike [$check] $text")
    }

    fun copy() {
        UIPasteboard.generalPasteboard.string = lines.value.joinToString("\n")
    }

    fun save() {
        val folder = NSFileManager.defaultManager.URLsForDirectory(NSDocumentDirectory, NSUserDomainMask).first() as NSURL
        @Suppress("CAST_NEVER_SUCCEEDS")
        val text = lines.value.joinToString("\n") as NSString
        text.writeToURL(folder.URLByAppendingPathComponent("report.txt")!!, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }
}

/**
 * The audio session and the background checks of design.md 4.1: background audio, interruptions (calls), routes and
 * latency, the clocks across a lock, and the hold ladder's numeric pass test (state table 2b) from a 1 s tick.
 */
class SpikeSession(private val engine: SpikeEngine, private val socket: SpikeSocket) {
    private val scope = MainScope()
    private var backgroundTask = UIBackgroundTaskInvalid
    private var lastAwake = Clocks.awakeMs()
    private var lastBoot = Clocks.bootMs()
    private var holdStart: Pair<Long, Long>? = null
    private var maxGapMs = 0L
    private var lastStateSent = 0L

    /** The server's clock ahead of the awake clock (ms), while a click track plays on it: each tick then logs a heard line. */
    var serverOffsetMs: Double? = null

    fun activate() = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        val session = AVAudioSession.sharedInstance()
        session.setCategory(AVAudioSessionCategoryPlayback, error = error.ptr)
        session.setActive(true, error = error.ptr)
        Report.add("session", if (error.value == null) "playback, active" else "failed: ${error.value?.localizedDescription}")
        observe()
        tick()
    }

    /** A-21: the output latency and IO buffer the session reports for the route in use. */
    fun latency() {
        val session = AVAudioSession.sharedInstance()
        val route = session.currentRoute.outputs.joinToString { (it as AVAudioSessionPortDescription).portType ?: "unknown" }
        Report.add(
            "latency",
            "route $route, output ${ms(session.outputLatency)} ms, io buffer ${ms(session.IOBufferDuration)} ms, " +
                "time-pitch ${ms(engine.timePitch.latency)} ms, rate ${session.sampleRate} Hz",
        )
    }

    /**
     * Heard time's common start (build-plan.md 3): [url] starts at the next whole 30 s of the server's clock, at least
     * [LEAD_MS] away, as the Android half (ClickTrackTest) starts the same track. Nothing plays without a server clock.
     */
    suspend fun playOnServerTime(url: NSURL, host: String) {
        val (offset, roundTrip) = socket.serverClock(host) ?: return Report.add("heard", "no server clock from $host, not started")
        val serverNow = Clocks.awakeMs() + offset
        val start = (floor((serverNow + LEAD_MS) / START_STEP_MS) + 1) * START_STEP_MS
        engine.play(listOf(url), gapless = true, at = AVAudioTime(hostTime = AVAudioTime.hostTimeForSeconds((start - offset) / 1000)))
        serverOffsetMs = offset
        Report.add("heard", "click track scheduled at server ${start.toLong()} ms, in ${(start - serverNow).toLong()} ms, clock round trip $roundTrip ms, rate ${engine.timePitch.rate}")
    }

    /** Starts the ladder's numbers: from here, awake against boot time and the longest gap between two ticks. */
    fun holdStarted(step: HoldStep) {
        engine.hold(step)
        holdStart = Clocks.awakeMs() to Clocks.bootMs()
        maxGapMs = 0
        Report.add("hold", "$step started")
    }

    fun holdEnded() {
        engine.endHold()
        val (awake, boot) = holdStart ?: return
        val awakeSpan = Clocks.awakeMs() - awake
        val bootSpan = Clocks.bootMs() - boot
        // The pass test: awake at least 99 percent of boot, no tick gap reaching resumeGapMs.
        val pass = bootSpan > 0 && awakeSpan * 100 >= bootSpan * 99 && maxGapMs < RESUME_GAP_MS
        Report.add("hold", "ended: awake $awakeSpan ms of boot $bootSpan ms, longest tick gap $maxGapMs ms, ${if (pass) "PASS" else "FAIL"}")
        holdStart = null
    }

    private fun tick() {
        scope.launch(Dispatchers.Main) {
            while (true) {
                delay(TICK_MS)
                val awake = Clocks.awakeMs()
                val boot = Clocks.bootMs()
                val gap = boot - lastBoot
                if (holdStart != null) maxGapMs = maxOf(maxGapMs, gap)
                // F-26: a wake after a freeze sees the gap here, before this tick sends anything.
                if (gap >= RESUME_GAP_MS) Report.add("clocks", "gap: boot +$gap ms, awake +${awake - lastAwake} ms, seen before any send")
                lastAwake = awake
                lastBoot = boot
                if (backgroundTask != UIBackgroundTaskInvalid) {
                    Report.add("call", "background time left ${UIApplication.sharedApplication.backgroundTimeRemaining} s")
                }
                engine.heardAt()?.let { (awakeMs, place) ->
                    heard.value = place
                    // The pair the recording checks: this place in the track was heard at this server time.
                    serverOffsetMs?.let { Report.add("heard", "${place.toLong()} ms at server ${(awakeMs + it).toLong()} ms") }
                }
                if (boot - lastStateSent >= STATE_MS) {
                    lastStateSent = boot
                    socket.clockSample()
                }
            }
        }
    }

    private fun observe() {
        val center = NSNotificationCenter.defaultCenter
        val main = NSOperationQueue.mainQueue
        center.addObserverForName(AVAudioSessionInterruptionNotification, `object` = null, queue = main) { note ->
            val info = note?.userInfo
            val type = (info?.get(AVAudioSessionInterruptionTypeKey) as? NSNumber)?.unsignedIntegerValue
            if (type == AVAudioSessionInterruptionTypeBegan) {
                // S8: the call's background task, its time left recorded each tick to set ACK_WAIT_MS and TASK_SPARE_MS.
                backgroundTask = UIApplication.sharedApplication.beginBackgroundTaskWithExpirationHandler {
                    Report.add("call", "background task expired")
                    UIApplication.sharedApplication.endBackgroundTask(backgroundTask)
                    backgroundTask = UIBackgroundTaskInvalid
                }
                Report.add("call", "interruption began, task left ${UIApplication.sharedApplication.backgroundTimeRemaining} s")
            } else {
                val options = (info?.get(AVAudioSessionInterruptionOptionKey) as? NSNumber)?.unsignedIntegerValue ?: 0u
                val resume = options and AVAudioSessionInterruptionOptionShouldResume != 0uL
                Report.add("call", "interruption ended, shouldResume $resume, boot ${Clocks.bootMs()}")
                if (resume) {
                    memScoped { AVAudioSession.sharedInstance().setActive(true, error = alloc<ObjCObjectVar<NSError?>>().ptr) }
                    engine.start()
                    engine.resume()
                }
                if (backgroundTask != UIBackgroundTaskInvalid) {
                    UIApplication.sharedApplication.endBackgroundTask(backgroundTask)
                    backgroundTask = UIBackgroundTaskInvalid
                }
            }
        }
        center.addObserverForName(AVAudioSessionRouteChangeNotification, `object` = null, queue = main) { _ -> latency() }
        center.addObserverForName(AVAudioSessionMediaServicesWereResetNotification, `object` = null, queue = main) { _ ->
            Report.add("session", "media services were reset")
        }
        center.addObserverForName(UIApplicationDidEnterBackgroundNotification, `object` = null, queue = main) { _ ->
            Report.add("clocks", "to background: awake ${Clocks.awakeMs()}, boot ${Clocks.bootMs()}")
            Report.save()
        }
        center.addObserverForName(UIApplicationWillEnterForegroundNotification, `object` = null, queue = main) { _ ->
            Report.add("clocks", "to front: awake ${Clocks.awakeMs()}, boot ${Clocks.bootMs()}")
        }
    }

    private fun ms(seconds: Double): String = ((seconds * 10_000).toLong() / 10.0).toString()

    companion object {
        /** Where the song is heard, for the screen (design.md 6.2b). */
        val heard = MutableStateFlow(0.0)

        private const val TICK_MS = 1_000L
        /** A host state's period (15 s), sent here as a socket clock sample so its timing is in the server's log too. */
        private const val STATE_MS = 15_000L
        /** Draft `resumeGapMs` (state table F-26): a tick this late means the app was frozen. */
        private const val RESUME_GAP_MS = 5_000L
        private const val LEAD_MS = 3_000.0
        private const val START_STEP_MS = 30_000.0
    }
}

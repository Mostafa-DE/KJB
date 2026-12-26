@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * The Camp live on this phone, as [PhoneStates] keeps KJB running for it while the player is silent (state-table.md 2b). When
 * the silent sound that does so runs is [PhoneStates]' to say, how it is made the Camp's.
 */
@HiddenFromObjC
interface CampHold {
    /**
     * The Camp is live here and the player not asked to play, held for a start, waiting at a song's end, or asked to play with
     * no song opened: true as soon as a pause is made, false once a hold reached its cap. A start the engine did not make is
     * no hold: KJB tries it again.
     */
    val holds: Boolean

    /** The Camp's follower drives the player: not for a member away on their own music. */
    val following: Boolean

    /** This phone is out of the live Camp on the person's Pause: their Play brings it back, with nothing loaded too. */
    val paused: Boolean

    /** KJB came to the front or left it: the cap counts the time in the background alone. */
    fun front(on: Boolean)

    /** The output changed: the player's place on the new one is not the old one's. */
    fun rerouted()

    /** The silent sound plays, begun now or already on, the session KJB's by then; false when it did not start. */
    fun start(): Boolean

    fun stop()

    /** What [lastJobs] needs of the background task. */
    val spareMs: Long

    /**
     * KJB is about to sleep, in a call or silent with no hold: a host's Camp ends or goes to a member, and the live link is let
     * go. Asked with no Camp too. KJB neither cancels it nor ends the background task till it is done; only iOS may end that
     * before ([PhoneStates.taskExpired]).
     */
    suspend fun lastJobs()
}

/**
 * What the phone's notices do to the [engine]: calls, outputs that come and go, a media services reset, and leaving the
 * front (i-plan.md, I3e). [player] is the player's Play and Pause, [rebuild] its new graph. [refused] is called for each of
 * the person's Plays that iOS gave no sound (S-12), inCall where it had told of what holds the sound, and for a tapped one
 * whose engine never started; [tappedInFront] says whether the person hears of it. Every call on the main thread.
 */
@HiddenFromObjC
class PhoneStates(
    private val engine: SlotEngine,
    private val phone: Phone,
    private val scope: CoroutineScope,
    private val player: (Boolean) -> Unit,
    private val rebuild: () -> Unit,
    private val refused: (inCall: Boolean) -> Unit,
    private val nowMs: () -> Long,
    private val log: (String) -> Unit,
    camp: CampHold? = null,
    /** KJB is in front. False as the player is made may only mean that iOS has not said so yet: [inFront] then tells it. */
    private var front: Boolean = true,
) {
    private var camp: CampHold? = camp

    /** Who made the last pause. */
    var pausedFor: PausedBy = PausedBy.USER
        private set

    /** A call holds the sound. */
    private var held = false
        set(value) {
            field = value
            engine.suppressed = value
        }

    /** A call stopped what played: its end, told with leave to resume, plays on, also once KJB paused for it. */
    private var resumes = false

    /**
     * After a media services reset, or a call's end with no leave to resume, nothing sounds by itself, the Camp's silence
     * included, till a Play, a Camp the person asks for, or the front.
     */
    private var untilPerson = false

    /** The Camp's Play leaves another app its sound: since KJB left the front or a call began, till the person asks for KJB's. */
    private var yields = false

    /** Held by the phone (a call), still asked to play. */
    val suppressed: Boolean get() = held && engine.playWhenReady

    /** The last Play was tapped in KJB. */
    private var tapped = false

    /** The last Play was tapped in KJB, which is in front still: the person hears that it was refused. */
    val tappedInFront: Boolean get() = tapped && front

    /** The output KJB last played on, or the person last chose. */
    private var output = phone.output

    private val _route = MutableStateFlow(output)

    /** The output now, by which "My speaker is late" is kept. Not [output], the one before while iOS fell back to the speaker by itself. */
    val route: StateFlow<OutputKey> = _route.asStateFlow()

    /** The background task runs. */
    private var tasked = false

    /** A call's [FollowPort.SUPPRESS_LIMIT_MS]. */
    private var limit: Job? = null

    /** A Play waits for its songs. */
    private var loading: Job? = null

    /** The wait after a configuration change, or a start the engine did not make. */
    private var settling: Job? = null

    private val holds: Boolean get() = camp?.holds == true

    /** In the background: a call's wait for its end, or the session's for the last sound. */
    private var leaving: Job? = null

    /** [CampHold.lastJobs] run: nothing cancels [leaving] or ends the task but iOS. */
    private var parting = false

    /** A call's end told meanwhile, with leave to resume or not: what it asks for is done after them. */
    private var callEnd: Boolean? = null

    /** When a start, a held one too, last made the engine run or wait for the Camp's next song, or the Camp's silence run. */
    private var startedMs = 0L

    /**
     * The stops in a row, each before the engine had run for [PLAYED_MS]; past [MAX_RETRIES] KJB gives up. Counted anew at the
     * person's Play, a call's end that plays on, once KJB is opened, and after a longer run: at its stop, unless held in
     * front, or at the Camp's next Play ([campPlay]).
     */
    private var stops = 0

    /** The Camp of a player made before it. */
    fun attach(camp: CampHold) {
        this.camp = camp
        if (!front) camp.front(false)
    }

    /** The person's Play, [tapped] in KJB or pressed on the lock screen or headphones. */
    fun play(tapped: Boolean = false) {
        this.tapped = tapped
        if (engine.loaded.isEmpty() && camp?.paused != true) return playOnceLoaded()
        if (!phone.activate()) return refused(held)
        stops = 0
        start(tapped = tapped)
    }

    /**
     * The queues or the library are not read yet: a Play waits [LOAD_MS] for its songs and no longer. They may come at the
     * phone's first unlock, hours later, and KJB never starts by itself then. In the background the task lasts as long, but iOS
     * may refuse the sound there, asked for only once the songs are in: the Play is refused then (I6, design.md A1). Away from
     * a Camp on the person's Pause, told only now, the Play is the Camp's, as in [play].
     */
    private fun playOnceLoaded() {
        loading?.cancel()
        if (!front) beginTask()
        val until = nowMs() + LOAD_MS
        loading = scope.launch {
            while (engine.loaded.isEmpty() && camp?.paused != true && nowMs() < until) delay(LOAD_LOOK_MS)
            loading = null
            // KJB may have been suspended in the wait.
            if (nowMs() < until) play(tapped) else log("a Play found no song to play")
            if (!engine.playWhenReady) waited()
        }
    }

    /** A Play's wait for its songs is over and nothing started: its task ends, but for what else still needs it. */
    private fun waited() {
        if (leaving?.isActive != true && settling?.isActive != true) endTask()
    }

    /**
     * The person's Pause. The player's owner also tells here each pause the player made itself (the queue's end, no song
     * readable, the bridge's stop): the session goes back in the background, and no call's end undoes it.
     */
    fun pause() {
        held = false
        resumes = false
        pause(PausedBy.USER)
    }

    /**
     * The queue was emptied, and no Camp's follower puts another on, or this host's Camp went as KJB goes to sleep, in a call
     * or silent: a call's end plays nothing put on since. A Play's wait for its songs stays.
     */
    fun emptied() {
        resumes = false
    }

    /**
     * The Camp's own Play, [release] letting its held start go or beginning the hold. False: the phone keeps the sound, or
     * KJB waits for the person; nothing changed, and nothing is told. The Camp asks again and again, so it takes no other
     * app's sound the person did not ask KJB for ([yields]). And [stops] stays unless the engine ran for [PLAYED_MS], also
     * through a new output while the Camp holds in front: an engine iOS keeps stopping would go on for ever otherwise. The log
     * then tells those stops also of an engine that never ran. An engine that starts in none of its tries ends paused for the
     * phone.
     */
    fun campPlay(release: () -> Unit = {}): Boolean {
        if (untilPerson || yields && phone.othersSound || !phone.activate()) return false
        if (engine.running && nowMs() - startedMs >= PLAYED_MS) stops = 0
        start(release = release)
        return true
    }

    /** The person joined or came back into a Camp, or moved its songs ([app.lyrify.huddle.CampPlayer.asked]): they ask for its sound, also over another app's. */
    fun askedForCamp() {
        yields = false
        untilPerson = false
    }

    /** The Camp's own Pause (paused for everyone): in a call its end plays nothing then, but the Camp may. */
    fun campPause() {
        resumes = false
        if (!held) return pause(PausedBy.CAMP)
        pausedFor = PausedBy.CAMP
        player(false)
    }

    /** [CampHold.holds] turned true. */
    fun holdBegan() {
        if (front || held) return
        stopLeaving()
        hold()
    }

    /** [CampHold.holds] turned false: a song plays, the Camp ended, KJB left it, or the hold reached its cap. */
    fun holdEnded() {
        camp?.stop()
        if (!front && !engine.sounds) leave()
    }

    /** iOS ends the background task before its time. */
    fun taskExpired() {
        if (!tasked) return
        // The Camp's silence is off: it ends the task as it starts (hold), and is stopped before one begins.
        stopWaiting()
        asleep()
        tasked = false
        phone.endTask()
    }

    /**
     * A call or Siri began, or, [outputLost], iOS tells headphones out this way too (from iOS 17). Not for the late notice of
     * a session iOS took as it suspended KJB (AppWasSuspended): it may come after a Play, and no end follows.
     */
    fun interruptionBegan(outputLost: Boolean) {
        if (outputLost) return outputChanged(lost = true)
        callEnd = null
        // Refused as a Play pressed in the call is, also where iOS would let KJB take the sound from it.
        if (loading?.isActive == true) {
            loading?.cancel()
            waited()
            refused(true)
        }
        if (!engine.playWhenReady && (held || !holds)) return
        stopWaiting()
        held = true
        yields = true
        resumes = engine.playWhenReady
        camp?.stop()
        // iOS may tell before it stops the graph, and then nothing here tells that KJB is not kept going.
        engine.rest(anyway = true)
        limit = scope.launch {
            delay(FollowPort.SUPPRESS_LIMIT_MS)
            if (engine.playWhenReady) pause(PausedBy.PHONE)
        }
        if (!front) holdInBackground()
    }

    fun interruptionEnded(mayResume: Boolean) {
        if (!held && !resumes) return
        if (parting) {
            callEnd = mayResume
            return
        }
        // An emptied queue would leave the next one to start by itself; a Camp this phone follows brings its own songs.
        if (resumes && mayResume && (camp?.following == true || engine.loaded.isNotEmpty()) && phone.activate()) {
            stops = 0
            return start()
        }
        held = false
        // Nor does the Camp start anything then.
        if (!mayResume) untilPerson = true
        if (resumes) {
            resumes = false
            return pause(PausedBy.PHONE)
        }
        stopWaiting()
        if (!front) silent()
    }

    /** Reads the output into [route] and tells the Camp of another one; alone it is for a change nobody chose, or that KJB was not told of. */
    fun routed(): OutputKey = phone.output.also { now ->
        if (now == _route.value) return@also
        _route.value = now
        camp?.rerouted()
    }

    /** The output changed: the device before went away ([lost]), or another one came or was chosen. */
    fun outputChanged(lost: Boolean) {
        output = phone.output
        _route.value = output
        // Also of the same one: a headset's calls and its music sound differently late.
        camp?.rerouted()
        if (lost && loading?.isActive == true) {
            loading?.cancel()
            waited()
        }
        if (!lost || !held && !resumes && !engine.playWhenReady && (front || !holds)) return
        held = false
        resumes = false
        pause(PausedBy.USER)
    }

    /** The engine's configuration changed: the phone stopped it. */
    fun configurationChanged() {
        if (held || engine.running || settling?.isActive == true || !holds && !engine.playWhenReady) return
        // The Camp's silence stopped with the engine.
        camp?.stop()
        // Only the stop of a start KJB made counts: the silence's in the background, or a player's with a song open. A hold in
        // front makes one for a held start alone ([settled]), and never counts anew.
        val soon = nowMs() - startedMs < PLAYED_MS
        stops = when {
            holds && front -> if (engine.campHolding && soon) stops + 1 else stops
            (holds || engine.stalled) && soon -> stops + 1
            else -> 0
        }
        settle(if (stops > MAX_RETRIES) 0 else MAX_RETRIES)
    }

    /** The wait, then a start with [tries] left; [tapped] as in [start]. */
    private fun settle(tries: Int, tapped: Boolean = false) {
        if (!front) beginTask()
        // A guard only: the glue tells a notice posted inside a start once that start is over.
        settling?.cancel()
        settling = scope.launch {
            delay(SETTLE_MS)
            settled(tries, tapped)
        }
    }

    private fun settled(tries: Int, tapped: Boolean) {
        // The player paused itself, its last sound perhaps still going out.
        if (!holds && !engine.playWhenReady) return if (front) Unit else leave()
        // A seek or another song started it.
        if (engine.running) return endTask()
        if (holds && front) {
            // Else a held start's let-go would be late by its song's load.
            if (tries > 0 && engine.campHolding) {
                engine.playAgain()
                startedMs = nowMs()
            }
            return endTask()
        }
        // Fallen back to the speaker, and no notice told why.
        if (output.kind != OutputKind.SPEAKER && routed().kind == OutputKind.SPEAKER) return pause(PausedBy.USER)
        // It waits for the Camp's next song.
        if (!holds && !engine.stalled && !engine.campHolding) return if (front) Unit else leave()
        if (holds) return if (tries > 0) hold() else leave()
        if (tries > 0 && phone.activate()) return start(tries - 1, tapped)
        log(if (stops > MAX_RETRIES) "iOS stopped the player $stops times in a row, paused at its place" else "the player did not start, paused at its place")
        pause(PausedBy.PHONE)
        if (tapped) refused(false)
    }

    fun servicesReset() {
        stopWaiting()
        held = false
        resumes = false
        untilPerson = true
        camp?.stop()
        if (engine.playWhenReady || holds && pausedFor == PausedBy.CAMP) pausedFor = PausedBy.PHONE
        rebuild()
        if (!front) leave()
    }

    /** KJB came to the front or left it. */
    fun inFront(front: Boolean) {
        this.front = front
        stopLeaving()
        if (!front) {
            camp?.front(false)
            yields = true
            return when {
                held && (engine.playWhenReady || holds) -> holdInBackground()
                holds || !engine.playWhenReady -> silent()
                // Suspended in the wait, KJB would start by itself when next opened.
                settling?.isActive == true -> beginTask()
                !engine.running -> leave()
                else -> Unit
            }
        }
        // Suspended, KJB may not have been told.
        routed()
        camp?.stop()
        camp?.front(true)
        untilPerson = false
        stops = 0
        // iOS promises no end to an app it suspended; one told later still plays on.
        if (held && !phone.othersSound) {
            held = false
            if (engine.playWhenReady) pause(PausedBy.PHONE) else stopWaiting()
        }
        endTask()
    }

    /**
     * Playing on from its place, the session KJB's; [release] lets a held start go. An engine that doesn't run is tried again
     * [tries] times; for a Play [tapped] in KJB the person hears that none of them started it.
     */
    private fun start(tries: Int = MAX_RETRIES, tapped: Boolean = false, release: () -> Unit = {}) {
        stopWaiting()
        held = false
        resumes = false
        untilPerson = false
        yields = !front
        camp?.stop()
        output = routed()
        // Before the Play: a hold that begins in it is not heard.
        release()
        player(true)
        // iOS may have stopped the engine for a new output just then: tried again.
        if (engine.stalled) return settle(tries, tapped)
        // The Camp's next song is not here yet, or its held start waits for the let-go: a graph still running for the last
        // sound is not kept going for that.
        if (!front && engine.playWhenReady && !engine.sounds) return silent()
        startedMs = nowMs()
        // Paused again in there (the queue's end), the task lasts till the session is back.
        if (leaving?.isActive != true) endTask()
    }

    private fun pause(by: PausedBy) {
        stopWaiting()
        pausedFor = by
        player(false)
        if (!front) silent()
    }

    private fun stopWaiting() {
        loading?.cancel()
        limit?.cancel()
        settling?.cancel()
        stopLeaving()
    }

    private fun stopLeaving() {
        if (!parting) leaving?.cancel()
    }

    /** A call in the background: its end may come while the task lasts. */
    private fun holdInBackground() {
        beginTask()
        if (leaving?.isActive == true) return
        leaving = scope.launch {
            while (phone.taskLeftMs > spareMs) delay(TASK_LOOK_MS)
            sleep()
        }
    }

    private val spareMs: Long get() = camp?.spareMs ?: TASK_SPARE_MS

    /**
     * The Camp's last jobs, whichever way KJB goes to sleep, then what came meanwhile: a call's end, or the front. A call that
     * goes on keeps no task, nor does another one begun meanwhile: [spareMs] at most was left as they began.
     */
    private suspend fun sleep() {
        parting = true
        try {
            camp?.lastJobs()
        } finally {
            parting = false
        }
        val end = callEnd
        callEnd = null
        // A host's Camp went from here: the call's end plays nothing (F-4).
        if (held && !resumes && engine.playWhenReady) {
            pausedFor = PausedBy.PHONE
            player(false)
        }
        if (end != null && (held || resumes)) {
            interruptionEnded(end)
            if (!front) return
        } else if (!front) {
            // A Play meanwhile whose start is tried again: the task is its own till then.
            if (engine.playWhenReady && settling?.isActive == true) return
            asleep()
        }
        endTask()
    }

    /** Paused for the phone unless it sounds, and the session back unless a call has it. */
    private fun asleep() {
        if (engine.playWhenReady && !(engine.sounds && engine.running)) {
            pausedFor = PausedBy.PHONE
            player(false)
        }
        if (!held && !engine.playWhenReady) giveBack()
    }

    /** Silent in the background: held with the Camp, or KJB leaves. */
    private fun silent() = if (holds && !held) hold() else leave()

    private fun hold() {
        // Another app's music goes before the Camp's silence, also where iOS then suspends KJB.
        if (parting || untilPerson || phone.othersSound || !phone.activate() || camp?.start() != true) return leave()
        stopLeaving()
        startedMs = nowMs()
        endTask()
    }

    /**
     * Silent in the background: the session goes back once the last sound is out, or, with a live Camp, whose next song or
     * whose person may still come, as the task runs out. A call has it already.
     */
    private fun leave() {
        camp?.stop()
        beginTask()
        // Only the Camp's silence may still begin at the wait's end.
        if (!holds) settling?.cancel()
        // Also the Camp's last jobs in a call, which may end the hold.
        if (leaving?.isActive == true) return
        if (held) return endTask()
        leaving = scope.launch {
            if (engine.running) delay(engine.restInMs)
            while ((!engine.rest() || holds) && phone.taskLeftMs > spareMs) {
                delay(TASK_LOOK_MS)
                if (engine.sounds && engine.running) return@launch endTask()
            }
            if (engine.playWhenReady) {
                pausedFor = PausedBy.PHONE
                player(false)
            }
            // The pause may have begun a hold.
            ensureActive()
            engine.rest(anyway = true)
            sleep()
        }
    }

    private fun giveBack() {
        engine.rest(anyway = true)
        phone.deactivate()
    }

    private fun beginTask() {
        if (tasked) return
        tasked = true
        phone.beginTask()
    }

    private fun endTask() {
        // The Camp's last jobs keep it, and a Play's wait for its songs in the background, whoever is done with it.
        if (!tasked || parting || !front && loading?.isActive == true) return
        tasked = false
        phone.endTask()
    }

    companion object {
        /** How long a Play with nothing loaded waits for its songs: well within a background task. Not measured yet (I6). */
        const val LOAD_MS: Long = 10_000
        private const val LOAD_LOOK_MS: Long = 50

        /** After a configuration change or a failed start, how long KJB waits for what else the phone tells of it. A guess (I6). */
        const val SETTLE_MS: Long = 250

        /** How often KJB tries again a start that failed, and an engine stopped each time before it had run for [PLAYED_MS]. */
        const val MAX_RETRIES: Int = 3

        /** An engine that ran this long after its start plays. A guess (I6). */
        const val PLAYED_MS: Long = 1_500

        /** What a background task keeps for its last jobs. */
        const val TASK_SPARE_MS: Long = 5_000
        private const val TASK_LOOK_MS: Long = 1_000
    }
}

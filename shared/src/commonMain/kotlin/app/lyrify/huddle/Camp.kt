package app.lyrify.huddle

import app.lyrify.ConcurrentMap
import app.lyrify.SecureRandom
import app.lyrify.audio.Ramp
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.CampSettings
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import kotlin.concurrent.Volatile
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random

// The shared timeline (spec Amendment 2)

/**
 * Where a Camp is on its shared timeline: its [index]th song (0 the one its state names, then its next ones), [song] with
 * its audio's [hash], [positionMs] into it, and when it began on the server's clock ([startedAt]; paused for everyone, as
 * if it played on from now).
 */
data class CampPlace(val index: Int, val song: CardSong, val hash: String, val positionMs: Long, val startedAt: Long)

/**
 * Where [state]'s Camp is at [serverNow], the server's clock: from the state's place at its time each song starts as the
 * one before it ends, so any phone works it out and the Camp plays on without its host; paused for everyone, the place
 * stands. A song of unknown length plays on. Null while the host plays something else (no song), and past the last song
 * the state names: the Camp waits for a new state then. A phone whose clock reads before the state's time is at its place,
 * as is every phone before a move's start ([Message.CampState.startMs], ss1): its place is the place then.
 */
fun campPlace(state: Message.CampState, serverNow: Long): CampPlace? {
    val first = state.song ?: return null
    val hash = state.hash ?: return null
    var at = if (state.playing) state.positionMs + (serverNow - (state.startMs ?: state.serverMs)).coerceAtLeast(0) else state.positionMs
    (listOf(CampSong(first, hash)) + state.next).forEachIndexed { index, song ->
        if (song.song.durationMs <= 0 || at < song.song.durationMs) return CampPlace(index, song.song, song.hash, at, serverNow - at)
        at -= song.song.durationMs
    }
    return null
}

/** How far [state]'s named song, playing, is past the end of the last song it names at [serverNow] (a boundary wait, 13.4); null paused or with none. */
private fun pastEndMs(state: Message.CampState, serverNow: Long): Long? =
    state.song?.takeIf { state.playing }?.let { song -> state.positionMs + (serverNow - (state.startMs ?: state.serverMs)).coerceAtLeast(0) - song.durationMs - state.next.sumOf { it.song.durationMs } }

/**
 * This state moved on to [serverNow]: the song playing then at its place ([campPlace]), who added it as its next song told
 * ([CampSong.by]), with the songs after it; no song past the last. A start still ahead (ss1) stays as it is, its time too.
 * A Timeline host's entry and start number go on with it, one start a natural walk (17.1).
 */
fun Message.CampState.rebased(serverNow: Long): Message.CampState {
    if (startMs?.let { serverNow < it } == true) return this
    val place = campPlace(this, serverNow) ?: return copy(serverMs = serverNow, startMs = null, positionMs = 0, song = null, hash = null, fileId = null, next = emptyList(), c = null, cn = null, dedication = null)
    val told = next.getOrNull(place.index - 1)
    return copy(
        serverMs = serverNow, startMs = null, positionMs = place.positionMs, song = place.song, hash = place.hash, fileId = fileId.takeIf { place.index == 0 },
        by = if (told == null) by else told.by, favourite = told?.favourite ?: favourite, dedication = if (told == null) dedication else told.dedication, next = next.drop(place.index),
        c = if (told == null) c else told.id, cn = cn?.plus(place.index),
    )
}

// The clock (spec 2.4)

/**
 * The server's clock as this phone reads it, from the clock samples ([ClockSample]) of the last [WINDOW] (ck1). Each
 * sample bounds the offset: its reading, give or take half its round trip, wider by [DRIFT_PPM] of its age (the phone's
 * clock drifts off the server's). The offset is the middle of where all the samples' bounds meet, so the fastest round
 * trips decide it, each one narrowing it. A sample whose bounds do not meet them is doubted and kept aside ([doubted]): it
 * is dropped once one that meets comes, and [SETTLED_SAMPLES] in a row that agree with each other start the clock over on
 * them with the samples before that agree too (another server, its clock stepped). A sample of a round trip over
 * [RTT_MAX_MS] is dropped; over [WEAK_MS] the connection is weak ("Weak connection, Camp may drift"). Safe from any thread.
 */
class CampClock {
    private val lock = SynchronizedObject()
    private val samples = ArrayDeque<ClockSample>()
    private val doubts = ArrayDeque<ClockSample>()

    /** The server's clock ahead of the phone's clock the samples were taken on, in ms; null before a sample. */
    val offsetMs: Long?
        get() = synchronized(lock) { bounds(samples)?.let { (it.start + it.endInclusive) / 2 }?.roundToLong() }

    /** The round trip now: the lowest of the newest [SETTLED_SAMPLES] kept (one round), in ms. */
    val rttMs: Long?
        get() = synchronized(lock) { samples.takeLast(SETTLED_SAMPLES).minOfOrNull { it.backNanos - it.sentNanos }?.let { it / NANOS } }

    val weak: Boolean get() = (rttMs ?: 0) > WEAK_MS

    val ready: Boolean get() = synchronized(lock) { samples.isNotEmpty() }

    /** Good enough to follow by: [SETTLED_SAMPLES] samples (camp-sync-audit.md 10), never one alone however quick (cs1 item 8). */
    val settled: Boolean get() = synchronized(lock) { samples.size >= SETTLED_SAMPLES }

    /** A sample far off the clock waits for the next ones to drop it or to start the clock over. */
    val doubted: Boolean get() = synchronized(lock) { doubts.isNotEmpty() }

    /** Keeps [sample], as the clock or doubted; false when its round trip is too long to use. */
    fun add(sample: ClockSample): Boolean = synchronized(lock) {
        if (sample.backNanos - sample.sentNanos !in 0..RTT_MAX_MS * NANOS) return false
        when {
            bounds(samples + sample) != null -> {
                doubts.clear()
                samples.addLast(sample)
            }
            bounds(doubts + sample) == null -> {
                doubts.clear()
                doubts.addLast(sample)
            }
            doubts.size + 1 < SETTLED_SAMPLES -> doubts.addLast(sample)
            else -> {
                val agreed = doubts + sample
                val kept = samples.reversed().fold(agreed) { kept, old -> if (bounds(kept + old) != null) kept + old else kept }
                samples.clear()
                samples.addAll(kept.sortedBy { it.backNanos })
                doubts.clear()
            }
        }
        // Over [WINDOW], the widest of the samples before the newest [SETTLED_SAMPLES] goes (the round trip reads those), so
        // a run of slow ones never pushes the fast ones out (council round 4, Fable P3-9, fx6 item 4).
        while (samples.size > WINDOW) samples.maxOf { it.backNanos }.let { at -> samples.remove(samples.dropLast(SETTLED_SAMPLES).maxBy { errorOf(it, at) }) }
        true
    }

    /** The server's clock at [ticks] of the phone's clock the samples were taken on (nanos), in ms; null before a sample. */
    fun serverNow(ticks: Long): Long? = offsetMs?.let { ticks / NANOS + it }

    /** Every sample gone: a new Camp settles on samples of its own. */
    fun clear() = synchronized(lock) {
        samples.clear()
        doubts.clear()
    }

    /** Where all of [kept]'s bounds meet, as of the newest of them, in ms; null when they do not meet, or none. */
    private fun bounds(kept: Collection<ClockSample>): ClosedFloatingPointRange<Double>? {
        val at = kept.maxOfOrNull { it.backNanos } ?: return null
        val low = kept.maxOf { offsetOf(it) - errorOf(it, at) }
        val high = kept.minOf { offsetOf(it) + errorOf(it, at) }
        return (low..high).takeUnless { it.isEmpty() }
    }

    private fun offsetOf(sample: ClockSample): Double = sample.serverMs - (sample.sentNanos / 2 + sample.backNanos / 2) / NANOS.toDouble()

    private fun errorOf(sample: ClockSample, at: Long): Double = ((sample.backNanos - sample.sentNanos) / 2 + (at - sample.backNanos) * DRIFT_PPM / 1_000_000) / NANOS.toDouble()

    companion object {
        const val WINDOW: Int = 16
        const val RTT_MAX_MS: Long = 1_000
        const val WEAK_MS: Long = 300
        private const val SETTLED_SAMPLES = 3

        /**
         * How far a phone's clock since boot may drift off the server's, in parts per million: phones' crystals and their
         * sleep clock are made to about 20 to 50, the server's runs to NTP's; twice the worst, so honest samples always meet.
         */
        private const val DRIFT_PPM: Long = 100
        private const val NANOS: Long = 1_000_000
    }
}

// Drift (spec 2.4)

/** What the drift loop does about a drift: play at [speed] for [forMs], and seek to [seekTo] first when it is set. */
data class Drift(val speed: Float, val seekTo: Long? = null, val forMs: Long = 0)

/**
 * What to do about a member's player [d] ms ahead of its aim [aimMs] (behind when negative), [d] a median of reads at rest
 * (a seek's, one read): under [CORRECT_FROM_MS] nothing; to 400 ms 2 percent slower or faster, 4 from 150 ms, for as long
 * as that takes to close it, then 1 again; over 400 ms a seek to the aim plus [leadMs], the time a seek takes to play. Pitch
 * stays.
 */
fun drift(d: Long, aimMs: Long, leadMs: Long): Drift {
    val off = abs(d)
    if (off > SEEK_OVER_MS) return Drift(1f, aimMs + leadMs)
    if (off < CORRECT_FROM_MS) return Drift(1f)
    val step = if (off < FASTER_FROM_MS) SLOW_STEP else FAST_STEP
    return Drift(if (d > 0) 1f - step else 1f + step, forMs = (off / step).roundToLong())
}

/** The seek lead [leadMs] moved toward a seek that took [measuredMs] to play, by [SEEK_LEAD_WEIGHT], within 0 to [maxMs]. */
fun seekLead(leadMs: Long, measuredMs: Long, maxMs: Long = SEEK_LEAD_MAX_MS): Long = (leadMs + SEEK_LEAD_WEIGHT * (measuredMs - leadMs)).roundToLong().coerceIn(0, maxMs)

/**
 * What a follower's move asks of the player, each with its own lead ([CampFollower.leadMs]): a song [PUT_ON] (a load:
 * open, prepare, decoder), a seek [IN_SONG] on a song here, or either on a song still [ARRIVING] (`kjbfile://`), which
 * waits for its records; for a start ahead (ss1), a song put on or sought, held paused, made ready ([PREPARE]: till its
 * player is ready), and played from there at the time the start names ([START]).
 */
enum class CampSeek { PUT_ON, IN_SONG, ARRIVING, PREPARE, START }

// Missing songs (spec Amendment 2)

/**
 * The song a member plays while a Camp's [missing] song cannot arrive: of their music (no book or podcast part), by its
 * artist (case aside), else of [genres] (the Camp's songs they have), else any, the one nearest [lengthMs], the time left
 * of the missing song. Null for a library without music.
 */
fun filler(missing: CardSong, lengthMs: Long, songs: List<Song>, genres: Set<String>): Song? {
    val music = songs.filter { !it.isAudiobook && !it.isPodcast && it.durationMs > 0 }
    val artist = missing.artist?.trim()?.lowercase()
    val near = listOf(music.filter { artist != null && it.artist?.trim()?.lowercase() == artist }, music.filter { it.genre in genres }, music)
    return near.firstOrNull { it.isNotEmpty() }?.minByOrNull { abs(it.durationMs - lengthMs) }
}

// Following the timeline

/**
 * A following phone's player now: the song's [path] (null off the Camp's queue, the user's own music), its place, playing
 * or not, buffering, its speed, held by the phone ([suppressed]: a call, a navigation prompt), its song's length as the
 * player decoded it ([durationMs], 0 when not known), and [ended]: it stopped at its song's end by itself (it pauses at
 * each song's end while it follows, player/CampPart.kt), never going on to the next song; [nextPath], the song it goes on
 * to when it plays (the one after it in the Camp's queue), null for none.
 */
data class CampAt(val path: String?, val positionMs: Long, val playing: Boolean, val buffering: Boolean, val speed: Float, val suppressed: Boolean = false, val durationMs: Long = 0, val ended: Boolean = false, val nextPath: String? = null)

/**
 * What a following phone's player does now ([CampFollower.step]): put on [play] (in the Camp's queue) at [seekTo], or seek
 * to [seekTo] in the song playing; play at [speed], or wait ([playing] false); with [next], the Camp's next song, queued
 * after it; [filling] while other music plays on for the Camp's song (or silence, with none); [done] the hash of the Camp's
 * song left (a file streamed for it goes, [CampFiles.played]); [dip], the seek goes inside a dip ([campDip]); [crossfade],
 * [play] comes in over the music that played on for it ([campCrossfadeMs]); [wakeMs], the next step this soon at the latest
 * (the timeline at its next song, or a start ahead's time, ss1). For a start ahead (ss1): [fadeOutMs], the Camp's gain
 * fades to silence over that, the music playing on; [held], the player waits for its start silent, paused under a face
 * that still reads playing (no "Paused" for the second it waits), its gain down till it plays. [runsOn]: in step near its
 * song's end with the Camp's next song queued after it, the player runs on into it by itself, gapless, no pause at its end
 * (council round 3, fx2 item 4).
 */
data class CampStep(
    val play: SongRef? = null,
    val seekTo: Long? = null,
    val speed: Float = 1f,
    val playing: Boolean = true,
    val next: SongRef? = null,
    val filling: Boolean = false,
    val done: String? = null,
    val dip: Boolean = false,
    val crossfade: Boolean = false,
    val wakeMs: Long? = null,
    val fadeOutMs: Long? = null,
    val held: Boolean = false,
    val runsOn: Boolean = false,
)

/**
 * A member's player following its Camp's shared timeline (spec 2.4, Amendment 2), every [STEP_MS]: the Camp's song (this
 * phone's copy, or one arriving) put on at the aim, the timeline's place plus "My speaker is late", then drift corrected
 * ([drift], a catch-up seek as a dip, [campDip]); nothing within a second of the player playing after a move, nor while
 * buffering (camp-sync-audit.md). No silence and no waiting (owner, 2026-11-30): while the Camp's song is not here, or
 * cannot play at the live place yet, what plays plays on (the member's own music, a filler, the Camp's song before), with
 * nothing playing a [filler]; the Camp's song comes in over it, at the live place, the moment it can play there. [ticks]
 * is the phone's monotonic clock in nanos. The service's main thread ([app.lyrify.player.CampPart]).
 */
class CampFollower(private val ticks: () -> Long) {
    /**
     * The time each kind of move takes to play, measured ([ready]) and added to its target (camp-sync-audit.md 5). A held
     * move's time to be ready ([CampSeek.PREPARE]) is the most a seek's lead goes till this phone timed a load ([prepared])
     * or a put-on stands for one ([sounded]): a host puts no song on, and one slower to load than a seek's lead sounded late
     * at each start (council round 5, Opus F1).
     */
    private val leads = CampSeek.entries.associateWithTo(LinkedHashMap()) { if (it == CampSeek.PREPARE) SEEK_LEAD_MAX_MS else SEEK_LEAD_MS }

    /** The time a move of [kind] takes to play. */
    fun leadMs(kind: CampSeek): Long = leads.getValue(kind)

    /** When the last seek or start went and when the player last began to play (ms), and the kind whose time to play is still to be measured. */
    private var seekAt: Long = Long.MIN_VALUE / 2
    private var playedAt: Long = Long.MIN_VALUE / 2
    private var measuring: CampSeek? = null

    /**
     * Catch-up seeks in this song that missed (still over [SEEK_OVER_MS] off once settled): each doubles the settle; after
     * [MISSES_MAX] the member follows by speed alone till the next song, or till in step [CALM_MS] (camp-sync-audit.md 1).
     * [checking]: a seek whose landing is still to be looked at; [calmSince], in step since then.
     */
    private var misses = 0
    private var checking = false

    /**
     * A song here put on whose landing is still to be looked at ([sought] lets it go): its first look after the settle dips
     * it over [SPEED_FROM_MS] off at once, never the seconds speed takes off a put-on lead not learnt yet (a join, a rejoin;
     * fx6 item 7). Not a song still arriving: its seeks back off as they miss ([misses]). Another song lets it go too.
     */
    private var landing = false
    private var calmSince: Long? = null

    /**
     * When (ms) a step first found the player over [SEEK_OVER_MS] off since the last move: sought only once still so
     * [STEP_MS] on (cs1 item 5). The timeline pausing, a move or another song lets it go; buffering does not, so a buffer
     * that flaps each step still lets the second read come (cs1 item 14).
     */
    private var slipAt: Long? = null

    /**
     * Drift is read only at rest (Camp speed 1 for [SPEED_SETTLE_MS], [restSince]): Media3's place reads off by up to a
     * quarter second for a second or two after each speed change, and a loop reading that hunted (sync441). [reads], the
     * reads at rest so far, one a [STEP_MS], decided on by their median; [correctUntil], the end of the speed running now
     * ([correcting]), set by [drift]'s time and never ended by a read.
     */
    private var restSince: Long? = null
    private val reads = ArrayList<Long>()
    private var readAt: Long = Long.MIN_VALUE / 2
    private var correctUntil: Long? = null
    private var correcting = 1f

    /** When (ms) the output last moved ([rerouted]). */
    private var reroutedAt: Long = Long.MIN_VALUE / 2

    /**
     * The player is back in the Camp's timeline ([back]: a Play after a pause, a Rejoin; a call over), and its next step
     * that finds it playing places it at once, no settle and no second read, so the place it stopped at is never played on
     * (cs1 item 14). It waits while the Camp's song cannot play here ([otherMusic]). [wasHeld], the last step found it held
     * by the phone.
     */
    private var placeNow = false
    private var wasHeld = false

    /** The last step found the Camp's song not playable here: what plays plays on and is heard, waiting for no place in the timeline. */
    private var otherMusic = false

    /** When (server ms) the Camp's song started by the last step's playing timeline, or null after a pause ([moved]). */
    private var startedAt: Long? = null

    /** The Camp's song (by hash) other music plays on for while it is not here, or cannot play at the live place yet. */
    private var fillingFor: String? = null

    /**
     * A start ahead (ss1): the start ([Message.CampState.startMs]) whose wait the music faded out over, and the move of the
     * Camp's song held for a start ([StartKey]), till it plays ([ready]) or the song changes: another move to a place near
     * it in the same song is sought there, never started at the old place (council round 4, GPT P2, fx6 item 2).
     * [startedFor], the held start that played ([ready]): till its start comes, a step woken meanwhile (a song decoded, a
     * state sent) leaves it playing, though its time to the start now reads longer than a start's lead (a lead [sounded]
     * shorter, a clock sample a few ms back). Faded out or held again, its first notes were cut and heard twice. Another
     * song, a move or a pause lets it go.
     */
    private var fadedFor: Long? = null
    private var heldFor: StartKey? = null
    private var startedFor: StartKey? = null

    /**
     * A start ahead by the timeline's entry and start number ([Message.CampState.c], [Message.CampState.cn]), its time and
     * its place: a retargeted move ([Timeline]: on to the next song at the same time) is another start.
     */
    private data class StartKey(val c: Long?, val cn: Long?, val startMs: Long?, val targetMs: Long)

    /**
     * The Camp's song (by hash) put on and not playing yet, and when (cs1 item 3): it is not put on again till the player
     * plays it ([ready]), the Camp moves to another song, or it stalled ([STALL_MS]; a song arriving, [ARRIVING_LEAD_MAX_MS]).
     */
    private var putOn: String? = null
    private var putOnAt: Long = 0

    /**
     * The Camp's song of the last step, by hash, and the path that played it (or would have); the path of the song before
     * it; songs the timeline left, told as [CampStep.done] once the song after them is [DONE_AFTER_MS] in, so a flip back at
     * a song's end keeps the file (camp-sync-audit.md 3).
     */
    private var lastHash: String? = null
    private var lastPath: String? = null
    private var leftPath: String? = null
    private val leaving = LinkedHashSet<String>()

    /**
     * The song still arriving (`kjbfile://`) each Camp song played or was queued as, by hash: once saved it is the same
     * audio, played on, not put on again from the saved path (camp-sync-audit.md 9).
     */
    private val arrivingAs = HashMap<String, String>()

    /**
     * The Camp's song (by hash) the player was on at the last step, its copy or the same audio as it arrived; null on other
     * music, or none: a handed-over host's player names its length to the timeline ([Camp.decoded], cs2 item 1).
     */
    var onSong: String? = null
        private set

    /**
     * The player plays after a seek or a start: its time to play moves its kind's lead, a song still arriving's up to
     * [ARRIVING_LEAD_MAX_MS]; a song here that took over [STALL_MS] stalled, which is no seek's time. Not a start's nor a
     * put-on's: Media3 tells a ready player as playing inside the Play itself, before any of it is heard ([sounded];
     * council round 4, fx6 item 1 and finding fx6-F2).
     */
    fun ready() {
        playedAt = nowMs()
        putOn = null
        // A held start plays: it is not faded out or held again before its start ([startedFor]).
        heldFor?.let {
            startedFor = it
            fadedFor = null
        }
        heldFor = null
        val kind = measuring?.takeIf { it != CampSeek.START && it != CampSeek.PUT_ON } ?: return
        measuring = null
        val took = playedAt - seekAt
        if (took < 0 || kind != CampSeek.ARRIVING && took > STALL_MS) return
        leads[kind] = seekLead(leadMs(kind), took, if (kind == CampSeek.ARRIVING) ARRIVING_LEAD_MAX_MS else SEEK_LEAD_MAX_MS)
    }

    /**
     * A start held (ss1), or a song put on, was ready [readyMs] after its hold was let go or it was put on, and heard
     * [soundMs] after that ([app.lyrify.player.campSound]). A start's time to its sound moves [CampSeek.START]'s lead; a
     * put-on's whole time moves [CampSeek.PUT_ON]'s (finding fx6-F2), and till this phone timed its own, its load is its
     * [CampSeek.PREPARE] (a load is a load, finding fx6-F1) and its sound its [CampSeek.START] (finding fx6-F3), so its
     * first start ahead after a join is on time. Each at once when slower (council round 3: three tenths of the way a move, a
     * slow phone was late for many moves; fx6 item 7) or the phone's own first start (decision 31), a quicker one a part of
     * the way. Only a move still timed: none once
     * the timeline or the output moved meanwhile ([moved], [rerouted]; Grok review, fx6), and only of the kind [timed]: a
     * hold let go that was no start never stands for a put-on never heard (Grok review round 2).
     */
    fun sounded(timed: CampSeek, readyMs: Long, soundMs: Long, move: Long) {
        // Timed for a move before the one measured now: no time of this one's.
        if (move != moves) return
        val kind = measuring?.takeIf { it == timed && (it == CampSeek.START || it == CampSeek.PUT_ON) } ?: return
        measuring = null
        fun take(lead: CampSeek, ms: Long) {
            leads[lead] = if (ms > leadMs(lead)) minOf(ms, SEEK_LEAD_MAX_MS) else seekLead(leadMs(lead), ms)
        }
        if (kind == CampSeek.START) {
            // Its own first at once: what stood for it (the default, a put-on's) was no start of its own (decision 31, as
            // [prepared] takes its first).
            if (!startTimed) leads[CampSeek.START] = soundMs.coerceAtMost(SEEK_LEAD_MAX_MS) else take(CampSeek.START, soundMs)
            startTimed = true
            return
        }
        take(CampSeek.PUT_ON, readyMs + soundMs)
        if (!prepareTimed) leads[CampSeek.PREPARE] = readyMs.coerceAtMost(STALL_MS)
        if (!startTimed) leads[CampSeek.START] = soundMs.coerceAtMost(SEEK_LEAD_MAX_MS)
    }

    /** The start (Camp, song, entry, start number) [step] last saw past its end, and when it ended as first seen (server's clock, 14.6). */
    private var pastEnd: Pair<Pair<String, Triple<String?, Long?, Long?>>, Long>? = null

    /** This phone timed a start ([sounded]) and a held move's readiness ([prepared]) of its own: a put-on no longer stands in. */
    private var startTimed = false
    private var prepareTimed = false

    /**
     * What the player does now for [state] at [serverNow], [lateMs] the output's "My speaker is late", the player [at]
     * where it is; [copyOf] a Camp song's copy on this phone (its own or arriving) by hash; [ready], whether a song still
     * arriving plays from a place of its length without waiting ([CampFiles.ready]); [pending], whether a Camp song is still
     * looked for among this phone's own ([CampView.lookedUp]); [fill] a filler for a song and the time left of it.
     */
    fun step(
        state: Message.CampState,
        serverNow: Long,
        lateMs: Long,
        at: CampAt,
        copyOf: (String) -> SongRef?,
        ready: (String, Long, Long) -> Boolean = { _, _, _ -> true },
        pending: (String) -> Boolean = { false },
        fill: (CardSong, Long) -> SongRef?,
    ): CampStep {
        onSong = null
        otherMusic = false
        val place = campPlace(state, serverNow) ?: run {
            // A named song playing past its end (a boundary wait, 13.4): awake for the start its host stamps, so long at most (14.6).
            val past = pastEndMs(state, serverNow)
            // From when this start was first seen past its end: a ran-out host sends it again, pinned there, each heartbeat.
            val start = state.campId to Triple(state.hash, state.c, state.cn)
            pastEnd = past?.let { start to (pastEnd?.takeIf { it.first == start }?.second ?: (serverNow - it)) }
            return CampStep(playing = false, wakeMs = pastEnd?.let { PAST_END_WAKE_MS - (serverNow - it.second) }?.takeIf { it > 0 })
        }
        pastEnd = null
        // A slip read before the timeline paused is no read of the music playing after it.
        if (!state.playing) slipAt = null
        // A call over: the player plays on from where the call held it.
        if (wasHeld && !at.suppressed) placeNow = true
        wasHeld = at.suppressed
        // The timeline moved: a dip on its way, and its time to play, are for an old place. A jump in the song places the
        // player at once; another song is placed by its own start (a put-on, or played on in step).
        // A start ahead (ss1): the place stands till then, so the song starts at the start less the place; the wait is no move.
        val songStart = place.startedAt + ((state.startMs ?: serverNow) - serverNow).coerceAtLeast(0)
        moved = lastHash != null && (place.hash != lastHash || state.playing && startedAt?.let { abs(songStart - it) > SEEK_OVER_MS } == true)
        startedAt = songStart.takeIf { state.playing }
        if (moved) {
            if (place.hash == lastHash) placeNow = true
            checking = false
            measuring = null
            slipAt = null
            reads.clear()
            correctUntil = null
            startedFor = null
            fadedFor = null
        }
        if (place.hash != lastHash) {
            lastHash?.let { gone ->
                leaving += gone
                leftPath = lastPath
            }
            leaving -= place.hash
            lastHash = place.hash
            arrivingAs.keys.retainAll(listOfNotNull(place.hash, state.next.getOrNull(place.index)?.hash))
            misses = 0
            checking = false
            landing = false
            calmSince = null
            putOn = null
            slipAt = null
            heldFor = null
            startedFor = null
            fadedFor = null
            reads.clear()
            correctUntil = null
        }
        val done = leaving.firstOrNull()?.takeIf { place.positionMs >= DONE_AFTER_MS }?.also { leaving -= it }
        val copy = copyOf(place.hash)
        copy?.path?.takeIf { it.startsWith(ARRIVING) }?.let { arrivingAs[place.hash] = it }
        // On the Camp's song: its copy, or the same audio as it arrived.
        val onIt = copy != null && at.path != null && (at.path == copy.path || at.path == arrivingAs[place.hash])
        onSong = place.hash.takeIf { onIt }
        lastPath = if (onIt) at.path else copy?.path
        val left = place.song.durationMs - place.positionMs
        val now = nowMs()
        restSince = if (at.speed != 1f) null else restSince ?: now
        // A put-on on its way: the queue's change reaches the player a moment later, and it plays once there (CampPart).
        val putting = copy != null && putOn == place.hash && now - putOnAt < if (copy.path.startsWith(ARRIVING)) ARRIVING_LEAD_MAX_MS else STALL_MS
        if (!state.playing) {
            // A correction is for the music as it played: a pause ends it, and a Play reads afresh (sync441 r2). A start
            // that played is over too: the Play after the pause is a start of its own.
            reads.clear()
            correctUntil = null
            startedFor = null
            fadedFor = null
            return when {
                copy == null -> CampStep(playing = false, done = done)
                !onIt && putting -> CampStep(playing = false, done = done)
                !onIt -> {
                    putOn = place.hash
                    putOnAt = now
                    CampStep(play = copy, seekTo = place.positionMs, playing = false, done = done)
                }
                abs(at.positionMs - place.positionMs) > SEEK_OVER_MS -> CampStep(seekTo = place.positionMs, playing = false, done = done)
                else -> CampStep(playing = false, done = done)
            }
        }
        var aim = place.positionMs + lateMs
        // Not here, or still arriving and not yet at the live place: what plays plays on (no silence, no waiting); with
        // nothing playing, a filler, again as one ends.
        if (copy == null || !onIt && copy.path.startsWith(ARRIVING) && !ready(place.hash, aim, place.song.durationMs)) {
            otherMusic = true
            // Still looked for among this phone's songs ([pending]: its hash read, the library not read yet; cs1 item 7):
            // no song missing yet, so no filler, and what plays plays on without filling in for it.
            if (copy == null && pending(place.hash)) return if (at.playing || at.buffering || at.suppressed) CampStep(done = done) else CampStep(playing = false, done = done)
            fillingFor = place.hash
            if (at.playing || at.buffering || at.suppressed) return CampStep(filling = true, done = done)
            return fill(place.song, left)?.let { CampStep(play = it, seekTo = 0, filling = true, done = done) } ?: CampStep(playing = false, filling = true, done = done)
        }
        val next = state.next.getOrNull(place.index)?.let { song -> copyOf(song.hash)?.also { if (it.path.startsWith(ARRIVING)) arrivingAs[song.hash] = it.path } }
        val arriving = copy.path.startsWith(ARRIVING)
        // A start ahead (ss1, the owner's option C): the host's move starts at the state's start on every phone, its place
        // the place then. What plays fades out within [TAP_FADE_MS] ([CampStep.fadeOutMs]); silent, the song is put on (or sought)
        // at the place and held there ([CampStep.held]) early enough for a slow one to be ready ([CampSeek.PREPARE]; a seek in
        // the song playing loads nothing, [CampSeek.IN_SONG], as the host's start counts it, a streamed one too, sync441),
        // and it plays a start's lead before the start ([CampSeek.START]), "My speaker is late" sooner still, so its first
        // notes sound at the start, none cut. Too near for that: a song put on joins as the timeline is now (its place less the
        // time to the start), and a seek in the song playing goes as a dip that lands at the start.
        val start = state.startMs
        val ahead = start?.let { it - serverNow } ?: 0
        if (ahead > 0) {
            val target = place.positionMs
            val key = StartKey(state.c, state.cn, start, target)
            val goMs = ahead - leadMs(CampSeek.START) - lateMs
            val prepareMs = goMs - leadMs(if (onIt) CampSeek.IN_SONG else if (arriving) CampSeek.ARRIVING else CampSeek.PREPARE)
            fillingFor = null
            // This start, held, already played ([startedFor]): it plays on into its start, not faded out or held again.
            if (startedFor != key || !at.playing && !at.buffering) when {
                // Held at its place (a seek that did not land on the ms too): it waits, then plays once, measured as a start. One
                // paused a little off it (its pause for everyone heard a moment late) is sought there first, once (fx3 item 3).
                // Its song put on still loading at its time to play (its start came with less time than its load,
                // in2-2 11a), it is not let go: held, looked at again a frame on, then played on or put at the live place
                // past the start (below), never heard from its held place late (council round 5, the member's twin of
                // Opus F1). Only while the put-on is on its way ([putting]): one stalled goes as before (Grok review).
                onIt && !at.playing && abs(at.positionMs - target) <= SEEK_OVER_MS && (abs(at.positionMs - target) <= SPEED_FROM_MS || heldFor == key) -> {
                    heldFor = key
                    if (goMs > 0 || at.buffering && putting) return CampStep(playing = false, next = next, done = done, wakeMs = if (goMs > 0) goMs else DIP_FRAME_MS, held = true)
                    if (measuring != CampSeek.START) {
                        sought(CampSeek.START)
                        putOn = place.hash
                        putOnAt = now
                    }
                    return CampStep(next = next, done = done)
                }
                // What plays fades out first, a put-on of the song on its way from before the start too (Grok review: it was
                // silenced at once); not once this phone put it on held for the start itself.
                prepareMs > 0 && (at.playing || at.buffering) && heldFor == null -> {
                    fadedFor = start
                    return CampStep(next = next, done = done, wakeMs = prepareMs, fadeOutMs = minOf(prepareMs, TAP_FADE_MS))
                }
                // Its song on its way: the player's move wakes the next step, at the start's time at the latest.
                !onIt && putting -> return CampStep(playing = false, next = next, done = done, wakeMs = goMs.takeIf { it > 0 }, held = true)
                // Silent (faded out, at its song's end, held by a call): put on or sought there now, held. So too a seek too near
                // to fade for whose dip would land before the song's start (a move to near it): held there, cut, for its start
                // (council round 3, fx2 item 3).
                goMs > 0 && (!onIt || !at.playing || fadedFor == start || aim - ahead + leadMs(CampSeek.IN_SONG) + DIP_OUT_MS < 0) -> {
                    heldFor = key
                    measuring = null
                    if (!onIt) {
                        putOn = place.hash
                        putOnAt = now
                    }
                    return CampStep(play = copy.takeIf { !onIt }, seekTo = target, playing = false, next = next, done = done, wakeMs = goMs, held = true)
                }
                // A seek too near to fade for, off the timeline as it is now (none: a state stamped a moment ahead of this
                // phone's reading of the clock, the player in step): a dip, its seek that far further on. Not again within a
                // settle of the last move (Grok review: the dip's own landing, a lead ahead till it plays, dipped again), nor
                // within the output's route settle, its place read off (council round 3, fx2 item 5): a real move of the
                // timeline is placed below all the same ([placeNow]).
                onIt && at.playing && abs(at.positionMs - (aim - ahead)) > SEEK_OVER_MS && now - maxOf(seekAt, playedAt) >= SETTLE_MS && now - reroutedAt >= ROUTE_SETTLE_MS -> {
                    sought(CampSeek.IN_SONG, dip = true)
                    // Never before the song's start (council round 4, Fable P3-4, fx6 item 4).
                    return CampStep(seekTo = (aim - ahead + leadMs(CampSeek.IN_SONG) + DIP_OUT_MS).coerceAtLeast(0), next = next, done = done, dip = true)
                }
            }
            aim -= ahead
        }
        // Held for a start this phone woke after (ss1: a step late, a phone dozing): within [SPEED_FROM_MS] of the live place
        // it plays on from where it is, else it is sought there, silent as it is held (council round 3, fx2 item 2), as far
        // on as the seek takes to be ready and then to sound from its hold (council round 4, Grok, fx6 item 6), never put on
        // again; its put-on still on its way, it waits for it, held.
        if (heldFor != null && !at.playing && !at.suppressed && !at.ended) {
            if (!onIt && putting) return CampStep(playing = false, next = next, done = done, held = true)
            // Its put-on still loading, on its way: held, looked at again a frame on, so a load ready a moment late plays
            // on and a later one is sought to the live place, never heard from its held place late (council round 5).
            if (onIt && at.buffering && putting) return CampStep(playing = false, next = next, done = done, wakeMs = DIP_FRAME_MS, held = true)
            if (onIt) {
                heldFor = null
                if (abs(at.positionMs - aim) <= SPEED_FROM_MS) {
                    // Its start already on its way (played before the start, still starting): no new one, its time from
                    // the first (council round 3).
                    if (measuring != CampSeek.START) sought(CampSeek.START)
                    return CampStep(next = next, done = done)
                }
                sought(CampSeek.IN_SONG)
                // Never before the song's start, as the dip above (council round 5, Grok P3).
                return CampStep(seekTo = (aim + leadMs(CampSeek.IN_SONG) + leadMs(CampSeek.START)).coerceAtLeast(0), next = next, done = done)
            }
        }
        // A song's end (cs1 item 1): no song starts by itself. The player at its song's end with the timeline still in it
        // ([CampAt.ended]), or on the next song a moment before the timeline (it went on before its pause at the end held
        // it, its start heard), waits there silent till the timeline is at the next song. A moment behind the timeline it
        // plays out the song before, which then ends, and this one goes on at the live place. A timeline gone back in the
        // song, or on to it again, is no end: it is put on again below. A player still on the Camp's song is not on the
        // next one, though the same song is queued next (the same file; cs1 item 13).
        val nextPath = state.next.getOrNull(place.index)?.hash?.let(arrivingAs::get)
        // A natural song change in step (cs1 item 16): at its song's end by itself, the player goes on to the Camp's next
        // song when it plays ([CampAt.nextPath]). It waits there till the aim is at that song's start, then only plays on:
        // gapless, no load, no seek, no fade. Woken over [SPEED_FROM_MS] past that start, it is put on as below, silent as it
        // waits there anyway, never behind for the seconds speed takes (council round 3, fx2 item 2).
        if (at.ended && at.nextPath != null && place.song.durationMs > 0) {
            if (onIt && next != null && at.nextPath == next.path && aim + BOUNDARY_MS >= at.positionMs) {
                val past = aim - place.song.durationMs
                if (past < 0) return CampStep(playing = false, next = next, done = done, wakeMs = -past)
                if (past <= SPEED_FROM_MS) return CampStep(next = next, done = done)
                // Woken later, the place still in this song as "My speaker is late" carries the aim past its end: the next
                // song put on now at its place, never a silent wait till the place gets there (Grok review, fx2).
                val kind = if (next.path.startsWith(ARRIVING)) CampSeek.ARRIVING else CampSeek.PUT_ON
                sought(kind)
                landing = kind == CampSeek.PUT_ON
                putOn = state.next[place.index].hash
                putOnAt = now
                return CampStep(play = next, seekTo = past + leadMs(kind), next = state.next.getOrNull(place.index + 1)?.let { copyOf(it.hash) }, done = done)
            }
            // The Camp's song queued next to itself, the same file (in2-1): the player at the end of the one before is on it too.
            if (at.nextPath == copy.path && aim <= SPEED_FROM_MS) return CampStep(next = copy, done = done)
        }
        // The same song queued next to itself (in2-1, the lead's ruling): the Camp's queue never holds one file twice in a
        // row ([app.lyrify.player.QueueBook.campNext]), so the player ends the song with none after it. That is the natural
        // continuation all the same: it waits at the end till the aim is at the repeat's start ("My speaker is late" that
        // much sooner), then is sought there in the song it has, a seek's lead on, and plays: no load, no load's lead.
        // Woken over [SEEK_OVER_MS] past that start, or the timeline gone back in the song, it is put on as below.
        val repeatMs = when {
            next?.path == copy.path && aim + BOUNDARY_MS >= at.positionMs -> aim - place.song.durationMs
            place.index > 0 && (if (place.index == 1) state.hash else state.next[place.index - 2].hash) == place.hash -> aim
            else -> null
        }
        if (onIt && at.ended && repeatMs != null && place.song.durationMs > 0 && repeatMs <= SEEK_OVER_MS) {
            if (repeatMs < 0) return CampStep(playing = false, next = next, done = done, wakeMs = -repeatMs)
            sought(CampSeek.IN_SONG)
            return CampStep(seekTo = repeatMs + leadMs(CampSeek.IN_SONG), next = next, done = done)
        }
        // Gone on that way with the aim past the song's end while the place is still in it ("My speaker is late"), or by
        // itself in step a moment ahead of the timeline ([CampStep.runsOn]): the next song plays on, the one after it queued.
        if (!onIt && next != null && (at.path == next.path || at.path == nextPath) && place.song.durationMs > 0 && (aim >= place.song.durationMs || at.playing && at.positionMs - (aim - place.song.durationMs) <= SPEED_FROM_MS)) {
            return CampStep(next = state.next.getOrNull(place.index + 1)?.let { copyOf(it.hash) }, done = done)
        }
        if (onIt && at.ended && aim + BOUNDARY_MS >= at.positionMs || !onIt && next != null && (at.path == next.path || at.path == nextPath) && place.song.durationMs > 0 && left <= BOUNDARY_MS) {
            return CampStep(playing = false, next = next, done = done, wakeMs = left.takeIf { place.song.durationMs > 0 })
        }
        if (!at.ended && at.path != null && at.path == leftPath && place.positionMs < BOUNDARY_MS && at.durationMs > 0 && at.durationMs - at.positionMs < BOUNDARY_MS) return CampStep(next = copy, done = done)
        // Held on the Camp's song a moment ahead of the aim (the next song's start, heard as it went on): it plays on from
        // there, nothing heard twice, and drift takes the rest by speed.
        if (onIt && !at.playing && !at.buffering && !at.suppressed && at.positionMs - aim in 0..SEEK_OVER_MS) return CampStep(next = next, done = done)
        if (putting) return CampStep(next = next, done = done)
        // Put on: another song plays, or the player stopped on this one (a record that never came): its copy now, in over
        // the music that played on for it.
        if (!onIt || !at.playing && !at.buffering && !at.suppressed) {
            val kind = if (arriving) CampSeek.ARRIVING else CampSeek.PUT_ON
            sought(kind)
            landing = kind == CampSeek.PUT_ON
            putOn = place.hash
            putOnAt = now
            val over = fillingFor != null && (at.playing || at.buffering)
            fillingFor = null
            // Never before the song's start: a start too near to hold for leaves the aim before it (council round 5, Grok P3).
            return CampStep(play = copy, seekTo = (aim + leadMs(kind)).coerceAtLeast(0), next = next, done = done, crossfade = over)
        }
        fillingFor = null
        // Held by the phone (a call, a navigation prompt): its place stands, and no seek helps; the call is no seek's time, and
        // a speed correction is for the place as it played (sync441).
        if (at.suppressed) {
            measuring = null
            reads.clear()
            val corrected = correctUntil != null
            correctUntil = null
            return CampStep(speed = if (corrected) 1f else at.speed, next = next, done = done)
        }
        val kind = if (arriving) CampSeek.ARRIVING else CampSeek.IN_SONG
        val d = at.positionMs - aim
        // In step near its song's end, the Camp's next song queued after it: the player runs on into it, gapless. Only when its
        // file ends where the Camp's song does, its length known: one that ends sooner waits there for the timeline (cs1 item
        // 19).
        val runsOn = abs(d) < SPEED_FROM_MS && next != null && at.nextPath == next.path && place.song.durationMs > 0 && left <= RUN_ON_FROM_MS && abs(at.durationMs - place.song.durationMs) < SPEED_FROM_MS
        // Back in the Camp: placed at once, as a dip (silent already when CampPart kept the music down for it).
        if (placeNow && !at.buffering) {
            placeNow = false
            if (abs(d) > SEEK_OVER_MS) {
                sought(kind, dip = true)
                // Right after the output moved (ol1): placed all the same, the stale place being far more off than a
                // route's delay, but its time to play is the route's too, no seek's.
                if (now - reroutedAt < ROUTE_SETTLE_MS) measuring = null
                return CampStep(seekTo = aim + leadMs(kind) + DIP_OUT_MS, next = next, done = done, dip = true)
            }
        }
        // A speed correction over, or ended by buffering (sync441): 1 again, whatever this step does.
        val corrected = correctUntil?.let { now >= it || at.buffering } == true
        if (corrected) correctUntil = null
        // Settled from when the player played after the last move, 1 s, then 2, 4, 8 s after each seek that missed.
        if (at.buffering || now - maxOf(seekAt, playedAt) < SETTLE_MS shl misses || now - reroutedAt < ROUTE_SETTLE_MS) {
            reads.clear()
            return CampStep(speed = if (corrected) 1f else at.speed, next = next, done = done, runsOn = runsOn)
        }
        val off = abs(d) > SEEK_OVER_MS
        if (checking) {
            checking = false
            if (off) misses++
        }
        val calm = calmSince
        when {
            off -> calmSince = null
            calm == null -> calmSince = now
            now - calm >= CALM_MS -> misses = 0
        }
        // A put-on's landing over [SPEED_FROM_MS] off: one dip now ([landing]).
        val landed = landing && abs(d) > SPEED_FROM_MS
        landing = false
        val drift = if (landed) Drift(1f, aim + leadMs(kind)) else drift(d, aim, leadMs(kind))
        val catchUp = if (d > 0) 1f - FAST_STEP else 1f + FAST_STEP
        // Seeks that keep missing (a song arriving about as fast as it plays): the member catches up by speed instead, on
        // till within [CORRECT_FROM_MS], never left at 1 for a settle and reads (sync441 r2).
        if (misses >= MISSES_MAX && (drift.seekTo != null || at.speed == catchUp && abs(d) >= CORRECT_FROM_MS)) {
            correctUntil = null
            return CampStep(speed = catchUp, next = next, done = done)
        }
        // A correction runs its time out at its own speed, unread: its change biases the reads, so one over [SEEK_OVER_MS]
        // neither seeks nor turns it. One off the other way (slower reads ahead) is a slip, sought as one (sync441 r2). A
        // put-on's landing still dips.
        if (correctUntil != null && !landed && (if (correcting < 1f) d >= -SEEK_OVER_MS else d <= SEEK_OVER_MS)) {
            slipAt = null
            return CampStep(speed = correcting, next = next, done = done, runsOn = runsOn)
        }
        if (drift.seekTo == null) {
            slipAt = null
            // Reads are taken only at rest, then decided on by their median, early when a few already agree it is far off (a
            // slip, not a read's noise).
            if (restSince?.let { now - it >= SPEED_SETTLE_MS } != true) {
                reads.clear()
                return CampStep(next = next, done = done, runsOn = runsOn)
            }
            if (now - readAt > 2 * STEP_MS) reads.clear()
            if (reads.isEmpty() || now - readAt >= STEP_MS / 2) {
                reads += d
                readAt = now
            }
            val median = reads.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
            if (reads.size < DRIFT_READS && (reads.size < DRIFT_EARLY_READS || abs(median) < FASTER_FROM_MS)) return CampStep(next = next, done = done, runsOn = runsOn)
            reads.clear()
            val correct = drift(median, aim, leadMs(kind))
            if (correct.forMs > 0) {
                correctUntil = now + correct.forMs
                correcting = correct.speed
            }
            return CampStep(speed = correct.speed, next = next, done = done, runsOn = runsOn)
        }
        // Over [SEEK_OVER_MS] off: a seek only once a step [STEP_MS] on, from a fresh read, still finds it so; a passing slip
        // (another app opening, an underrun) is gone by then.
        val since = slipAt ?: now.also { slipAt = it }
        // Its speed holds meanwhile, a correction's or 1: one read just past 400 ms never flips it (Opus r3), and one passing
        // slip at rest changes no speed, as each change is a drain of the speed stage (twice for nothing within 20 ms).
        if (!landed && now - since < STEP_MS) return CampStep(speed = if (correctUntil != null) correcting else if (corrected) 1f else at.speed, next = next, done = done)
        // A dip ([campDip]): the seek goes once the music faded out, that much further on.
        sought(kind, dip = true)
        checking = true
        return CampStep(seekTo = (drift.seekTo + DIP_OUT_MS).coerceAtLeast(0), speed = drift.speed, next = next, done = done, dip = true)
    }

    /**
     * The output moved (headphones in or out, a Bluetooth device, a speaker; ol1): the player's place is not read for
     * [ROUTE_SETTLE_MS], and a slip read before is dropped. Its position is already the music as heard on each route
     * (Media3 counts what the platform reports, a Bluetooth delay report too), but right after the move
     * it has no audio timestamp, then smooths to the new route's: a read then is no slip of the music, never a seek.
     */
    fun rerouted() {
        reroutedAt = nowMs()
        slipAt = null
        reads.clear()
        // A speed correction was for the place on the route before: over now, 1 at the next step (sync441).
        correctUntil = correctUntil?.let { nowMs() }
        checking = false
        // A move playing across it took the route's time too, no seek's; time not read is no calm.
        measuring = null
        calmSince = null
    }

    /** The host's own player, held since its own move, plays at its start (ss1): its time to play moves a start's lead. */
    fun started() = sought(CampSeek.START)

    /**
     * The song put on was the host's own, playing already, carried on into the Camp's queue ([app.lyrify.player.QueueBook
     * .adopt]): no load, so no landing to dip ([landing]; the timeline names its place without "My speaker is late") and
     * no put-on time to measure. It settles from now as after a move. Its put-on ([putOn]) stands, so it is not put on
     * again meanwhile.
     */
    fun adopted() {
        landing = false
        measuring = null
        val now = nowMs()
        seekAt = now
        playedAt = now
    }

    /** The moves this follower made so far ([sought]): a time measured for an older one is no time of the move now ([sounded]). */
    var moves: Long = 0
        private set

    /**
     * A move held for its start (ss1) was ready in [ms], put on: its time moves [CampSeek.PREPARE]'s lead, at once when
     * slower (council round 3) or the first this phone timed (what stood for it was no time of its own; council round 5),
     * one over [STALL_MS] counted as that.
     */
    fun prepared(ms: Long) {
        if (ms >= 0) leads[CampSeek.PREPARE] = ms.coerceAtMost(STALL_MS).let { if (!prepareTimed || it > leadMs(CampSeek.PREPARE)) it else seekLead(leadMs(CampSeek.PREPARE), it, STALL_MS) }
        if (ms >= 0) prepareTimed = true
    }

    /**
     * The player comes back to the timeline (a Play after a pause of its own or another app's, a Rejoin): its next step
     * places it at once, or the first one that finds the Camp's song playable here ([placing]; cs1 item 14).
     */
    fun back() {
        placeNow = true
    }

    /**
     * A step back in the Camp has still to place the player ([back]): it is not heard yet (CampPart keeps the Camp's gain
     * down), but for other music that plays on meanwhile ([otherMusic]).
     */
    val placing: Boolean get() = placeNow && !otherMusic

    /**
     * The last step found the timeline moved: another song, or over [SEEK_OVER_MS] in it while it plays (a host's seek, a
     * member's control). A dip on its way is for an old place (CampPart lets it go), and after a jump in the song the player
     * is placed at once (cs1 item 18).
     */
    var moved: Boolean = false
        private set

    /** A move of [kind] goes now, or after a [dip]'s fade out: its time to play is measured from then. It places the player. */
    private fun sought(kind: CampSeek, dip: Boolean = false) {
        moves++
        seekAt = nowMs() + if (dip) DIP_OUT_MS else 0
        landing = false
        measuring = kind
        slipAt = null
        placeNow = false
        reads.clear()
        correctUntil = null
    }

    private fun nowMs(): Long = ticks() / 1_000_000

    companion object {
        /** The drift loop's step. */
        const val STEP_MS: Long = 500

        /** A move held for its start (ss1) is looked at this long at most for its time to be ready ([prepared]). */
        const val PREPARE_LOOK_MS: Long = STALL_MS

        /** A catch-up seek's dip ([campDip]): out over this, its seek then, back in over [DIP_IN_MS] once playing. */
        const val DIP_OUT_MS: Long = 120
        const val DIP_IN_MS: Long = 250

        /** No drift is corrected within this much of a seek's playing (doubled for each seek that missed). */
        const val SETTLE_MS: Long = 1_000

        /** A start ahead fades what plays out over this at most, silent for the rest of its wait: a tap is heard at once (sync441). */
        const val TAP_FADE_MS: Long = 300

        /**
         * Drift is read only this long after the Camp's speed is back at 1 ([restSince]): in a phone's capture Media3's
         * place read off by up to 250 ms within the first second of each change. [DRIFT_READS] reads at rest decide, by
         * their median ([drift]); [DRIFT_EARLY_READS] decide sooner once their median is [FASTER_FROM_MS] off.
         */
        const val SPEED_SETTLE_MS: Long = 2_000
        const val DRIFT_READS: Int = 10
        const val DRIFT_EARLY_READS: Int = 4

        /**
         * No drift is read within this much of the output moving ([rerouted]): Media3 1.11 waits this long for the new
         * route's audio timestamp to advance (AudioTimestampPoller.WAIT_FOR_ADVANCE_DURATION_US) before it gives up on it.
         */
        const val ROUTE_SETTLE_MS: Long = 2_000

        /** A song still arriving plays from this address ([SONG_FILE_SCHEME]). */
        const val ARRIVING = "$SONG_FILE_SCHEME://"

        /** How near a song's end the player and the timeline may be on either side of it. */
        internal const val BOUNDARY_MS: Long = 1_500

        /** A named song playing past its end keeps the phone awake this long past it at most: a stuck read, then a start's longest lead (14.6). */
        internal const val PAST_END_WAKE_MS: Long = Camp.HASH_STUCK_MS + STALL_MS

        /**
         * In step this near its song's end, the player runs on into the Camp's next song ([CampStep.runsOn]). ExoPlayer reads
         * a song's last samples ahead of playing them (its audio sink's buffer, Media3's PCM one up to 750 ms, and its
         * decoder's): a pause at the end set while it does flushes the player (ExoPlayerImplInternal
         * .setPauseAtEndOfWindowInternal), and one let go after it read the end leaves the change no gapless one (the stream
         * set final, maybeUpdateReadingPeriod). Several steps before then, so a step that finds the player a moment off, or
         * one late, still decides in time (council round 4, Fable P3-8, fx6 item 4).
         */
        private const val RUN_ON_FROM_MS: Long = 5_000

        /** A song left counts as played once the song after it is this far in. */
        private const val DONE_AFTER_MS: Long = 2_000

        /** Catch-up seeks that may miss in one song; in step this long, they may again. */
        private const val MISSES_MAX = 3
        private const val CALM_MS: Long = 20_000
    }
}

/**
 * The fade the Camp's song comes in over the music played meanwhile ([CampStep.crossfade]): the member's own Crossfade
 * ([crossfadeSeconds]), else [CAMP_CROSSFADE_MS], at most [CAMP_CROSSFADE_MAX_MS] (the Camp plays on through it).
 */
fun campCrossfadeMs(crossfadeSeconds: Int): Long = (if (crossfadeSeconds > 0) crossfadeSeconds * 1_000L else CAMP_CROSSFADE_MS).coerceAtMost(CAMP_CROSSFADE_MAX_MS)

/**
 * The Camp's [gain] moving [up] to full or down to silence over [lengthMs] from [fromGain], on the equal-power curve
 * ([Ramp]), a step every [DIP_FRAME_MS]: a dip's two halves ([campDip]), and a dip cut short by a song put on coming back
 * up as that song's fade comes in (player/CampPart.kt).
 */
suspend fun campRamp(gain: (Float) -> Unit, up: Boolean, lengthMs: Long, fromGain: Float = if (up) 0f else 1f) {
    var ramp = Ramp(up, lengthMs, fromGain)
    while (!ramp.done) {
        gain(ramp.gain)
        delay(DIP_FRAME_MS)
        ramp = ramp.played(DIP_FRAME_MS)
    }
    gain(ramp.gain)
}

/**
 * A catch-up seek heard as a dip, not a jump ([CampStep.dip]; the owner's "natural, smooth"): the Camp's [gain] down to
 * silence over [CampFollower.DIP_OUT_MS] from where it stands ([fromGain]: a dip cut short, or silent already while the
 * player is placed, cs1 item 14), the [move] (the seek), then back up over [CampFollower.DIP_IN_MS] once the player
 * [played] after it, or after [DIP_WAIT_MS] anyway. On the equal-power curve ([Ramp]), a step every [DIP_FRAME_MS].
 */
suspend fun campDip(gain: (Float) -> Unit, move: () -> Unit, fromGain: Float = 1f, played: suspend () -> Unit) {
    campRamp(gain, up = false, CampFollower.DIP_OUT_MS, fromGain)
    move()
    withTimeoutOrNull(DIP_WAIT_MS) { played() }
    campRamp(gain, up = true, CampFollower.DIP_IN_MS)
}

// The machines (spec 2.1, Amendments 1 and 2)

/**
 * Where this phone is with a Camp: none; [INVITED] (a friend's invite to join, [CampView.invites]); [JOINING] (the join
 * sent, waiting for the state and the clock); [LISTENING] along; [STEPPED_OUT] for a while ([CampView.away], the Rejoin
 * bar); [HOSTING] (its own Camp, or one handed to it); [LEFT]; [ENDED] (the song plays on as a normal queue).
 */
enum class CampPhase { NONE, INVITED, JOINING, LISTENING, STEPPED_OUT, HOSTING, LEFT, ENDED }

/** Why a member stepped out, or the host is away: a Pause of their own (Play rejoins), or their own music (Rejoin only). */
enum class StepOut { PAUSED, OWN }

/**
 * How a member's [Camp.suggest] went (4.5): [SENT]; held by the [WAIT] (one waiting for its answer, or the 2 min after
 * one); or [NOT_SENT] (it could not go, the server never took it, or the host or Camp changed on the way).
 */
enum class CampSuggested { SENT, WAIT, NOT_SENT }

/** A friend's invite to their Camp [campId] ([CampSignalType.INVITE]): the host [hostId] as you call them, its song, and when it started (server ms). */
data class CampInvite(val campId: String, val hostId: String, val hostName: String, val song: CardSong, val startedAt: Long, val join: CampJoin = CampJoin.INVITE)

/** A friend [friendId] ([name]) asks to join the host's Ask to join Camp (cm1): Let in or Not now. */
data class CampKnock(val friendId: String, val name: String)

/** The member [byId] ([byName]) asks the host to invite [friendId] ([name]), a friend of both (F1): Invite or Not now. */
data class CampBring(val byId: String, val byName: String, val friendId: String, val name: String)

/** A member [friendId] ([name]) asks the host to skip the song of state [seq], the [song] playing then: Skip or Keep, for [Camp.ASK_MS]. */
data class CampAsk(val friendId: String, val name: String, val seq: Long, val song: CampSong? = null)

/** A member [friendId] ([name]) suggests [song] (4.5, social), its ADD's message [id]: the host's Add or Not now. */
data class CampSuggestion(val id: String, val friendId: String, val name: String, val song: CampSong)

/** What a Camp tells the user once (toasts, lines on the Camp screen; lane A4). */
sealed interface CampSaid {
    /** "<name> is hosting now"; null: this phone hosts now. */
    data class HostingNow(val name: String?) : CampSaid

    /** "Couldn't reach <host>'s Camp": a join heard nothing. */
    data class CouldNotReach(val name: String) : CampSaid

    /** The host: "<name> asks to skip". */
    data class AsksToSkip(val name: String) : CampSaid

    /** The host: "<name> asks to join" (cm1). */
    data class AsksToJoin(val name: String) : CampSaid

    /** The host, Friends can invite on: "<by> invited <name>" (F1). */
    data class Brought(val by: String, val name: String) : CampSaid

    /** A member whose host acked an ask to invite: "Asked <host>" (F1). */
    data class Asked(val host: String) : CampSaid

    /** "<host> didn't let you in this time" (cm1). */
    data class NotLetIn(val name: String) : CampSaid

    /** "<host>'s Camp isn't open any more": its host ended it or made it Invite only while this phone still joined. */
    data class NotOpen(val name: String) : CampSaid

    /** "<name> added <song>", or "<name> added <song> and [more] more" (ma1). */
    data class Added(val name: String, val song: CardSong, val more: Int = 0) : CampSaid

    /** "<host> isn't sending songs": a song this phone lacks plays a filler. */
    data class NotSending(val name: String) : CampSaid

    /** A member: "Couldn't add <song> to the Camp", one of its adds no state of its host's had for [Camp.UNPLACED_MS]. */
    data class NotAdded(val song: CardSong) : CampSaid

    /** The host: "Your Camp ended because no one was in it" (no one but the host, away or the Camp ran out, for [Camp.EMPTY_PAUSED_MS]). */
    data object EndedEmpty : CampSaid

    /** A member whose host passed its friend request on: "Request sent to <name>" (F2). */
    data class RequestSent(val name: String) : CampSaid

    /** Huddle's server did not answer a friend request in the Camp, or its host never passed it on (F2): `huddle_no_answer`. */
    data object NoAnswer : CampSaid

    /** "<name> is your friend now": a member's friend request accepted (F2). */
    data class Friends(val name: String) : CampSaid

    /** "Someone else took this request" (F2). */
    data object RequestTaken : CampSaid

    /** "<name> left the Camp": their friend request went with them (F2). */
    data class RequestLeft(val name: String) : CampSaid

    /** "This request ended": its member took it back or it ran out (F2). */
    data object RequestEnded : CampSaid

    /** "No more requests from <name>", its Undo taking [self] off the stop list again (F2). */
    data class RequestsStopped(val self: String, val name: String) : CampSaid

    /** This member's friend request not made: [Camp.REQUESTS_MAX] are open already (F2, [Invited.Full]). */
    data object RequestsFull : CampSaid
}

/**
 * A Camp member's friend request to this phone (F2, design 3.5): who sent it ([self], [name] as the Camp names them) and
 * its invite [code]. [held] unseen while this phone's own request to them is open (R-CROSS); shown again as [also] asked
 * once that one is taken back. [declined] waits behind its row's Accept, which opens it again.
 */
data class CampMeet(val self: String, val name: String, val code: String, val held: Boolean = false, val also: Boolean = false, val declined: Boolean = false)

/** What a member's row offers for a friend request (F2, design 1.5): Add friend, Requested, or Accept. */
enum class MeetState { ADD, REQUESTED, ACCEPT }

/**
 * What happened in a Camp, as this phone saw it (4.5, social; [Camp.moments]): each of the Camp [campId], whoever it was
 * named by their [HuddleState.self] (the Camp log maps it to a friend id). The Camp screen shows them; the log keeps all but [Said].
 */
sealed interface CampMoment {
    val campId: String

    /** [self] came in. */
    data class Joined(override val campId: String, val self: String) : CampMoment

    /** [self] left, with their [bye] ([Messages.CAMP_BYES]) or none. */
    data class Left(override val campId: String, val self: String, val bye: String?) : CampMoment

    /** [self] grabs a drink. */
    data class Break(override val campId: String, val self: String?) : CampMoment

    /** [self] is back from a drink. */
    data class Back(override val campId: String, val self: String?) : CampMoment

    /** The host lost [self] for a while. */
    data class Lost(override val campId: String, val self: String) : CampMoment

    /** [self] is back in sync. */
    data class Found(override val campId: String, val self: String) : CampMoment

    /** [self] starts a celebration ([code]: cheers or rockout). */
    data class Celebrated(override val campId: String, val self: String?, val code: String) : CampMoment

    /** The song of [hash] starts, given by [by] to [to] with its [note]. */
    data class Dedicated(override val campId: String, val by: String?, val to: String, val note: String?, val hash: String) : CampMoment

    /** [self] thanks for the song of [hash]. */
    data class Thanked(override val campId: String, val self: String?, val hash: String?) : CampMoment

    /** [self] hosts now, the old host's [bye] with it when this phone shows it. */
    data class NewHost(override val campId: String, val self: String?, val bye: String?) : CampMoment

    /** The host ends the Camp with the closing line [code] ([Messages.CAMP_CLOSERS]). */
    data class Closed(override val campId: String, val code: String) : CampMoment

    /** [self] says the phrase [code], shown and never kept. */
    data class Said(override val campId: String, val self: String?, val code: String) : CampMoment

    /**
     * [self] moved the song for everyone ([CampMove]): a Next, a Previous, a seek to [positionMs], or a pick of [song] (no
     * [action]), a skip [asked] for by a member; shown and never kept.
     */
    data class Moved(override val campId: String, val self: String, val action: CampAction?, val positionMs: Long = 0, val song: CardSong? = null, val asked: String? = null) : CampMoment
}

/**
 * A Camp as this phone sees it ([Camp.view]): its [phase], the Camp [campId], its host ([hostId] a friend's id, null while
 * this phone hosts; [hostName]), the [state] it plays (the shared timeline), the [invites] waiting, why it is [away],
 * [waiting] for a host gone quiet ("Waiting for <host>"), a [weak] connection, a member [asking] to skip (the host), this
 * phone's [copies] of the Camp's songs by hash, its other versions of them ([duplicates], spec 2.6), and whether the
 * Camp follows this host's own queue ([ownQueue]) or a handed-over timeline. A member sees the host away for a while
 * ([hostAway], its own Pause or music), and its own player [filling]: other music plays on for the Camp's song, not here
 * yet ("Getting <song> from <host>", or "Playing your music" when it cannot come). The host knows each song a member added
 * as the member's ADD told it ([addedBy]: who, [CampSong.by], and whether a favourite of theirs), by the song's hash and by
 * the path of the host's copy (its own queue's rows in the Camp queue), whatever tags the member's copy has; its state
 * tells every phone ([CampSong]). A member's answer to "Keep this Camp's songs on your phone?" is
 * [keep] (null till it answers, once per join, fx14). The host knows each friend its invite went to ([invitedFriends]: by
 * name, or its open Camp's), for Invite a friend (cj1). The Camp's songs this phone looked for among its own, found or not,
 * are [lookedUp] (by hash): one not looked for yet is no song missing (cs1 item 7). While a member's own control shows
 * ahead of the host's answer, the host's last [real] state ([timeline]). The latest [answer] to this phone's own tap that
 * says why it did nothing (once per tap, 18.26 item 3). The friend this phone passed the mic to as it left, by name
 * ([micTo], 4.5), till its next Camp or no invite is left. The host's members' asks to invite a friend ([brings], F1);
 * a member's own asks its host acked, by the friend's [HuddleState.self] ([brought]), till it leaves. A member's friend
 * requests from other members ([meets], F2), one each, in memory only, for this stay; and the members whose request it is
 * making now ([adding]), so their rows read Requested from the tap. The host is [handing] its Camp over while Rule D waits
 * for the answer ([Camp.handOver], S-19): End, Leave and Hand the Camp to are off. An iPhone back from a freeze is
 * [thawing] till its gate opens, its Camp known to go on (F-26), a host only once a member may have taken over. One that ends
 * before that stays so, as it may have ended in the freeze: a Camp it was [handing] over too, as it went to the other phone
 * then.
 */
data class CampView(
    val phase: CampPhase = CampPhase.NONE,
    val campId: String? = null,
    val hostId: String? = null,
    val hostName: String? = null,
    val state: Message.CampState? = null,
    val invites: List<CampInvite> = emptyList(),
    val away: StepOut? = null,
    val waiting: Boolean = false,
    val weak: Boolean = false,
    val asking: CampAsk? = null,
    val copies: Map<String, SongRef> = emptyMap(),
    val duplicates: Map<String, SongRef> = emptyMap(),
    val ownQueue: Boolean = false,
    val hostAway: Boolean = false,
    val filling: Boolean = false,
    val addedBy: Map<String, CampSong> = emptyMap(),
    val keep: Boolean? = null,
    val knocks: List<CampKnock> = emptyList(),
    val invitedFriends: Set<String> = emptySet(),
    val lookedUp: Set<String> = emptySet(),
    val real: Message.CampState? = null,
    val answer: Timeline.Answer? = null,
    val skipAsks: List<CampAsk> = emptyList(),
    val suggestions: List<CampSuggestion> = emptyList(),
    val suggestAnswer: CampSuggestAnswer? = null,
    val micTo: String? = null,
    val brings: List<CampBring> = emptyList(),
    val brought: Set<String> = emptySet(),
    val meets: List<CampMeet> = emptyList(),
    val adding: Set<String> = emptySet(),
    val handing: Boolean = false,
    val thawing: Boolean = false,
) {
    /**
     * The timeline this phone's player follows: the host's state as it came ([real], while [state] shows a member's own
     * control guessed ahead of it, [Camp.guess]), never a guess: the member who taps waits for the host's start like
     * everyone else, and sees the tap at once (ss1).
     */
    val timeline: Message.CampState? get() = real ?: state
    /** This phone's player follows the Camp's shared timeline ([CampFollower]): a member listening, or a host on a handed-over timeline it is not away from. */
    val follows: Boolean get() = phase == CampPhase.LISTENING || phase == CampPhase.HOSTING && !ownQueue && away == null
}

/**
 * Whether the member [self] of [state]'s Camp may play, pause, skip, seek and add songs for everyone (its CONTROL and
 * ADD): while everyone controls, or once the host let them ([CampMember.controls], cm1). The one place that says so, for
 * the host, the member and its screen.
 */
fun campControls(state: Message.CampState?, self: String?): Boolean =
    state?.control == CampControl.EVERYONE || self != null && state?.members.orEmpty().any { it.self == self && it.controls }

/**
 * Whether a tap on a song of [view]'s Camp queue plays it now for everyone (pk1): the host's; a member's who controls
 * ([campControls]) while its host is on 4.3 ([huddle]'s friend at [Messages.LYRICS_LEVEL]), as a KJB before cannot open a
 * PICK and would hold back what comes after it.
 */
fun campQueueTaps(view: CampView, huddle: HuddleState): Boolean = when (view.phase) {
    CampPhase.HOSTING -> true
    CampPhase.LISTENING, CampPhase.STEPPED_OUT -> campControls(view.state, huddle.self) && huddle.friends.any { it.id == view.hostId && it.level >= Messages.LYRICS_LEVEL }
    else -> false
}

/**
 * Whether this phone adds several songs at once to [view]'s Camp, when it may add (4.3, ma1): the host; a member while its
 * host is on 4.3 ([huddle]'s friend at [Messages.LYRICS_LEVEL]), as a KJB before reads one song an ADD and would hold back
 * what comes after one it cannot open.
 */
fun campAddsMany(view: CampView, huddle: HuddleState): Boolean =
    view.phase == CampPhase.HOSTING || huddle.friends.any { it.id == view.hostId && it.level >= Messages.LYRICS_LEVEL }

/**
 * Whether [view]'s Camp has its social side (4.5): cues, the heart row, dedications, suggestions and goodbyes. The host's;
 * a member's while its host is on 4.5 ([huddle]'s friend at [Messages.SOCIAL_LEVEL]); with a host before, today's Camp.
 */
fun campSocial(view: CampView, huddle: HuddleState): Boolean =
    view.phase == CampPhase.HOSTING || huddle.friends.any { it.id == view.hostId && it.level >= Messages.SOCIAL_LEVEL }

/**
 * Whether a member of [view]'s Camp asks its host to invite friends (F1): an Invite only Camp whose host is on 4.6
 * ([huddle]'s friend at [Messages.BRING_LEVEL]).
 */
fun campBrings(view: CampView, huddle: HuddleState): Boolean =
    (view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT) && view.state?.join == CampJoin.INVITE &&
        huddle.friends.any { it.id == view.hostId && it.level >= Messages.BRING_LEVEL }

/** How many more friends a member of [view]'s Camp asks its host to invite (F1): its acked asks and the room left, none at least. */
fun campBringRoom(view: CampView): Int =
    minOf(Messages.CAMP_BRINGS_MAX - view.brought.size, Messages.CAMP_MEMBERS_MAX - view.state?.members.orEmpty().size).coerceAtLeast(0)

/**
 * What the row of [member] offers a member of [view]'s Camp (F2, design 1.5), first that applies: none for a friend, the
 * host or this phone; Accept while [huddle]'s accept of theirs waits for the server with its code still here (a tap sends
 * it again); Requested while that accept waits otherwise, or a request of this phone's to them is open or being made
 * ([CampView.adding]); Accept for their request shown; Add friend when they take requests ([CampMember.meets]), the host
 * is on 4.7 and this phone has fewer than [Camp.REQUESTS_MAX] open.
 */
fun campMeet(view: CampView, huddle: HuddleState, member: CampMember): MeetState? {
    val self = member.self ?: return null
    val host = huddle.friends.firstOrNull { it.id == view.hostId }
    if (view.phase != CampPhase.LISTENING && view.phase != CampPhase.STEPPED_OUT || self == huddle.self || self == host?.self || huddle.friends.any { it.self == self }) return null
    val meet = view.meets.firstOrNull { it.self == self }
    return when {
        huddle.joins.any { it.self == self && it.code != null && it.code == meet?.code } -> MeetState.ACCEPT
        huddle.joins.any { it.self == self } || huddle.invites.any { it.forSelf == self } || self in view.adding -> MeetState.REQUESTED
        meet != null && !meet.held -> MeetState.ACCEPT
        member.meets && (host?.level ?: 0) >= Messages.MEET_LEVEL && huddle.invites.count { it.forSelf != null } < Camp.REQUESTS_MAX -> MeetState.ADD
        else -> null
    }
}

/**
 * Whether this phone joins [invite]'s Camp (ss1): its host is on KJB 4.4 ([huddle]'s friend at [Messages.CAMP_LEVEL]), so
 * every move in it starts at one time on every phone; with a host before, its card and face read "Needs KJB 4.4".
 */
fun campJoins(invite: CampInvite, huddle: HuddleState): Boolean = huddle.friends.any { it.id == invite.hostId && it.level >= Messages.CAMP_LEVEL }

/** This state with the song [at] of its next songs playing from its start, the ones before it passed over; null without one. A start of no number (18.5). */
private fun Message.CampState.playingNext(at: Int): Message.CampState? =
    next.getOrNull(at)?.let { copy(song = it.song, hash = it.hash, by = it.by, favourite = it.favourite, dedication = it.dedication, fileId = null, positionMs = 0, next = next.drop(at + 1), c = it.id, cn = null) }

/**
 * The start this state shows at [serverNow] (17.1, 18.21 item 6): its entry run forward, in the start the state names; past
 * the last song, that song at its end. Null from a host on its own queue, which names no entries.
 */
private fun Message.CampState.face(serverNow: Long): Timeline.Start? {
    val ids = listOf(c) + next.map(CampSong::id)
    val at = campPlace(this, serverNow)?.index ?: ids.lastIndex
    return ids.getOrNull(at)?.let { Timeline.Start(it, (cn ?: 0) + at) }
}

/**
 * A handed-over host's player decoded its song of [hash] [durationMs] long ([Camp.decoded]): the length for the entry its
 * [state] shows at [serverNow] on [line], or none once that entry holds another song (the timeline moved on meanwhile).
 */
internal fun decodedLength(line: Timeline, state: Message.CampState?, serverNow: Long, hash: String, durationMs: Long): Timeline.Command.Length? =
    state?.face(serverNow)?.takeIf { face -> line.entries.firstOrNull { it.id == face.entryId }?.hash == hash }?.let { Timeline.Command.Length(it.entryId, durationMs) }

/**
 * Where the one of these songs of [hash] with [nth] more of it after it is among them (0 the last; counted from the end, as
 * the songs before go as they play); null for none.
 */
private fun List<CampSong>.nth(hash: String, nth: Int): Int? = withIndex().filter { it.value.hash == hash }.asReversed().getOrNull(nth)?.index

/** The entry id of the one of these songs of [hash] with [nth] more of it after it ([nth]); null for none, or none named. */
private fun List<CampSong>.entry(hash: String, nth: Int): Long? = nth(hash, nth)?.let { this[it].id }

/**
 * What a host's player plays now, as its Camp's state tells it: the song and its hash, its place, and the next songs;
 * [readMs], when its place was read, on the phone's clock since boot (the Camp's [Camp.serverNow] runs on it), null when
 * not known; [buffering], its player waits for the song's data (a song still arriving); the song a [favourite] of this
 * phone's, as each next one tells ([CampSong.favourite]); a [move] of the host's own (ss1, its number), its song and its
 * place the move's while its player waits for its start ([Camp.startOf]), null for none, and its song's uid in the
 * player's queue ([moveUid], never sent); [held], its player is held by
 * the phone (a call), its place standing though it is still asked to play (cs1 item 15); [queue], its queue's music around
 * the song playing for a Camp to start from (5.1), up to [Timeline.CAMP_BEFORE_MAX] songs before it and
 * [Timeline.CAMP_QUEUE_MAX] in all, the song playing at [at]; others chose those at the places [theirs] before the Camp
 * ([app.lyrify.player.Queue.othersChose]).
 */
data class CampNow(val song: CardSong, val hash: String, val positionMs: Long, val playing: Boolean, val next: List<CampSong>, val readMs: Long? = null, val buffering: Boolean = false, val favourite: Boolean = false, val move: Long? = null, val held: Boolean = false, val moveUid: Long? = null, val queue: List<Pair<CardSong, SongRef>> = emptyList(), val at: Int = 0, val away: Boolean = false, val theirs: Set<Int> = emptySet())

/** This phone's copies of a song: the [same] audio, or [other] tags-alike version (another hash). */
data class CampCopy(val same: SongRef? = null, val other: SongRef? = null)

/** Huddle as a Camp uses it ([campLink]; a fake in CampTest). */
interface CampLink {
    /** Sends a Camp's state, signal or reactions at once ([Huddle.post]). */
    suspend fun post(friendId: String, wake: Boolean = false, make: (id: String, at: Long) -> Message): PostAnswer?

    suspend fun serverClock(): ClockSample?

    /** Holds the live link open while the Camp is live ([Huddle.syncWhileInFront]); cancelled to let go. */
    fun hold(): Job

    /** You and your friends now. */
    suspend fun huddle(): HuddleState

    /**
     * Every mailbox read now, each message handed to the Camp before it returns and in the caller's coroutine, where the
     * Camp reads which gate the answer is for (F-26) ([Huddle.sync]); false with no answer.
     */
    suspend fun sync(): Boolean

    /** A friend request to the member [forSelf] of the Camp [campId] (F2, [Huddle.requestFriend]): its code as a link's text. */
    suspend fun requestFriend(forSelf: String, campId: String): Invited?

    /** Your friend request to the member [forSelf] taken back ([Huddle.cancelRequest]). */
    suspend fun cancelRequest(forSelf: String): Cancelled

    /** Your friend requests ended but those of the Camp [keepCampId] ([Huddle.endRequests]). */
    suspend fun endRequests(keepCampId: String?)

    /** The invite in a member's friend request [code] ([Huddle.parse]); null for none. */
    fun parse(code: String): Invite?

    /** A member's friend request [code] accepted, as a Camp join ([Huddle.accept]). */
    suspend fun accept(code: String): Accepted

    /** Stop requests from the member [self], or its Undo ([on] false; [Huddle.stopRequests]). */
    suspend fun stopRequests(self: String, on: Boolean): Boolean
}

/**
 * [huddle] as its Camp uses it, in the app (HuddleGraph) and on CampSimTest's phones: a friend request's code that does
 * not parse is accepted as Expired.
 */
fun campLink(huddle: Huddle): CampLink = object : CampLink {
    override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer? = huddle.post(friendId, wake, make)

    override suspend fun serverClock(): ClockSample? = huddle.serverClock()

    override fun hold(): Job = huddle.syncWhileInFront()

    override suspend fun huddle(): HuddleState = huddle.state.first()

    override suspend fun sync(): Boolean = huddle.sync()

    override suspend fun requestFriend(forSelf: String, campId: String): Invited? = huddle.requestFriend(forSelf, campId)

    override suspend fun cancelRequest(forSelf: String): Cancelled = huddle.cancelRequest(forSelf)

    override suspend fun endRequests(keepCampId: String?) = huddle.endRequests(keepCampId)

    override fun parse(code: String): Invite? = huddle.parse(code)

    override suspend fun accept(code: String): Accepted = huddle.parse(code)?.let { huddle.accept(it, code) } ?: Accepted.Expired

    override suspend fun stopRequests(self: String, on: Boolean): Boolean = huddle.stopRequests(self, on)
}

/**
 * This phone's player and library as a Camp reads and steers them (player/CampPart.kt, while the player runs; a fake in
 * tests): what plays now, copies of songs by their audio's hash, and a host's controls.
 */
interface CampPlayer {
    /**
     * The person joined this Camp, tapped Rejoin or Play, moved its songs (Next, Previous, a seek, a pick, Play for everyone,
     * the host's Skip as a member asks), or added one to a Camp that ran out: they ask for its sound (the iPhone's session,
     * SlotCamp), before anything of it is sent or plays. One who starts a Camp plays already, or is
     * played ([control]). Android's player takes the sound with each start. Never waits for the Camp: [Camp.join] asks under
     * its lock.
     */
    suspend fun asked() = Unit

    /** What plays now; null for no song (a book, a podcast, nothing). */
    suspend fun playing(): CampNow?

    /** This phone's copies of [song] of [hash]; null while its library is not read yet (looked for again later). */
    suspend fun copy(song: CardSong, hash: String): CampCopy?

    /** [song] as a Camp names it: its tags and its audio's hash; null when it cannot be read. */
    suspend fun campSong(song: SongRef): CampSong?

    /** The host's player does [action] (a member's under Everyone controls, a skip the host allowed). */
    fun control(action: CampAction, positionMs: Long?)

    /**
     * The host's queue plays [songs] after the song playing and earlier additions, in their order, in one change; with
     * [play] (the Camp's timeline ran out, cs1 item 12), the first of them plays now from its start, unless the player
     * plays something already.
     */
    fun playNext(songs: List<SongRef>, play: Boolean)

    /**
     * The host plays on with its Camp's [songs] at End or a hand-over (5.2): after the song playing, where Play next puts
     * songs, past the ones up to it. Others chose those at [theirs], by path: a friend or Autoplay.
     */
    fun endWith(songs: List<SongRef>, theirs: Set<String>)

    /** The Camp [campId]'s [songs] stay in its queue in Recent, [hostName]'s, the queue playing untouched: a host on its own music at End (5.2). [theirs] as in [endWith]. */
    fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>)

    /**
     * The number and song (uid) of the host's own move waiting for its start now ([CampNow.move], [CampNow.moveUid]; null
     * for none): a read of [playing] made before another move was taken, or before its song was replaced, is out of date
     * (council round 4, GPT P1, Grok F2).
     */
    fun waitingMove(): Pair<Long, Long?>?

    /**
     * The host's player moves [ahead] songs on in its queue, to [positionMs]: back with its Camp after its own Pause, only
     * onto the Camp's song ([hash]; [app.lyrify.player.campRejoinAt]), found by its hash from the song it paused on
     * ([pausedOn], the hash its Camp's state named then; council round 6).
     */
    fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?)

    /** The host's queue plays now its next song of [hash] with [nth] more of it after it, as a tap on its row does (pk1). */
    fun pick(hash: String, nth: Int)

    /** Autoplay's songs to play after [songs], a Camp's, while the user has Autoplay on (5.6); none with it off. */
    suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>>
}

/**
 * How a Camp song's file comes to this phone (fx14): [KEEP], downloaded whole and saved into the kjb folder; [TEMPORARY],
 * downloaded whole the same way into the app's own folder, deleted on leave, end or the next start; [STREAM], on a disk
 * without room for either, only through a small window in memory (Amendment 2, fx12).
 */
enum class CampFetch { KEEP, TEMPORARY, STREAM }

/**
 * Song files for a Camp (spec 3; [SongFiles] implements it). A card whose file names a Camp ([SongFile.campId]) is the
 * Camp's to [fetch]; any other is [SongFiles]' alone.
 */
interface CampFiles {
    /** Sends [song]'s file to [friendIds] for the Camp [campId]: a host's answer to a NEED, a member's to its addition. */
    suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean

    /**
     * [friendId] asked for [song] again in one stay, its [send] done: its card goes once more, with the file and the token
     * they hold. The song is uploaded a second time for it only when the server soon lets that file go, or did.
     */
    suspend fun cardAgain(song: SongRef, friendId: String, campId: String): Boolean

    /** Whether this phone's upload of the song of [hash] is under way: from its file's make till done, but not once a stall end went by with no part gone up. */
    fun uploading(hash: String): Boolean

    /** Whether a received song of [size] bytes can be saved: false when the disk is full. */
    fun room(size: Long): Boolean

    /** Fetches a Camp song's [file] as [how] says; one to keep asks [keep] for a friend's copy of it here ([keepHere]). */
    fun fetch(file: SongFile, how: CampFetch, keep: suspend () -> Unit = { keepHere(file.hash) })

    /** The Camp's song of [hash] is kept here, by a member who keeps them or a host a member added it to: a friend's copy of it on Listen first, here or on its way, is kept too. True once one here is to be kept: one on its way may never come. */
    suspend fun keepHere(hash: String): Boolean = false

    /** Where the received song of [hash] plays from once enough of it is here (saved, or arriving: `kjbfile://`); null till then. */
    fun playable(hash: String): SongRef?

    /** As [playable], its files looked at on the disk now, off the caller's thread: for a decision Camp takes once. */
    suspend fun playableNow(hash: String): SongRef? = playable(hash)

    /** Whether the song of [hash] plays from [fromMs] of its [lengthMs] without waiting (C). */
    fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean

    /** The Camp moved past the song of [hash]: one streamed into the temporary cache goes. */
    fun played(hash: String)

    /** This phone left the Camp, or it ended: every song streamed into the temporary cache goes. */
    fun ended()
}

/**
 * A Camp, listening together (spec 2, Amendments 1 and 2): the host's and the members' machines, the server's clock, and
 * what goes between them through Huddle ([link]), all sealed.
 *
 * - The host starts it for friends at level 2 ([start]: up to [Messages.CAMP_MEMBERS_MAX], each invited with a wake-up).
 *   An open Camp (cm1, [CampJoin]) invites every friend at level 2 with a wake-up instead: Free to join lets any of them
 *   in, Ask to join lists each one asking ([CampView.knocks]) for the host's Let in ([letIn]) while their KJB waits.
 *   Its state goes to each member at every change ([changed], coalesced [COALESCE_MS]) and every [HEARTBEAT_MS]: the
 *   host's own queue while it follows it, else the timeline moved on ([rebased]). The newest one that got no answer goes to
 *   that member again soon ([RESEND_MS], rt1).
 * - A member joins ([join]): a JOIN, 16 clock samples [SAMPLE_GAP_MS] apart (then rounds of 3, further apart as the
 *   clock holds steady, [sampleClock]; before those a few single ones when the 16 settled no clock, [tick]), and
 *   [CampPhase.LISTENING] once a state and the clock are here; the JOIN goes again while no state came (rt1), and nothing
 *   in [JOIN_WAIT_MS] goes back to the invite.
 * - Every Pause is personal ([paused]): the member steps out, the host is away; Play rejoins live ([played]). "Pause for
 *   everyone" ([pauseForEveryone]) stops the timeline at its place and "Resume for everyone" starts it there.
 * - A member hearing no state for [WAITING_MS] shows "Waiting"; after [HAND_OVER_MS] the first member listed hosts (the
 *   host lists the listening ones on time first, each group the longest present first; a stepped-out one behind or
 *   naming one listening waits [DEFER_MS] more, Q14), as after the host's Leave with a hand-over ([leave]), with the old
 *   host's settings and timeline; an open Camp's invites and the members' songs the old host still waited for go to it
 *   again (cf2); after [GONE_MS] it is over. The Camp never stops because of one phone (item 129).
 * - A member on 4.3 tells a host on 4.3 it is here (HERE) every [HERE_MS], and at once (at most every [HERE_GAP_MS]) when
 *   the song it is getting changes, both [HERE_EACH_MS] a member at least, so a full Camp's HEREs stay under 360 an hour
 *   into the host's mailbox (it takes 600 signals); the host lists one not heard from for [QUIET_HERES] of those as away
 *   (STEPPED_OUT, which a KJB 4.2.0 reads), never taking them out, and each one getting the song playing
 *   ([CampMember.getting], cm1). A member that never said HERE (KJB 4.2.0, or a host thought older) is never away for
 *   being quiet.
 * - A song a member lacks is asked for (NEED) when it plays or is next, if the host sends songs, again while no card of it
 *   comes ([NEEDS_MAX] times at most, each host), a repeat as the same card, its file uploaded anew only when the server
 *   soon lets it go ([CampFiles.cardAgain]); a Camp song's file comes through [files], kept, or as a temporary copy when
 *   the host or the member keeps none (fx14), or streamed when the disk is full (on the iPhone a full
 *   disk is no room for it, [FilePhone.playsArriving]).
 * - Reactions (4.3, rx1, [react]): each floats on its own phone at once; a member's go to the host, at level 3 only
 *   ([Message.CampReact]), and the host's states carry everyone's to the members at level 3, never to one on 4.2. Never
 *   kept: shown only on a Camp screen open then ([reactions]).
 * - A tap on a song of the Camp queue plays it now for everyone (4.3, pk1, [pick]): a member who controls asks a host at
 *   level 3 (PICK) and hears it at once, as with its other controls ([guess]).
 *
 * Logs name steps and counts only, never a name, a song, an id or a hash. One change at a time ([lock]); sends go outside it.
 */
class Camp(
    private val link: CampLink,
    /** Song files for the Camp ([SongFiles]): the player's follower plays them and lets them go too. */
    val files: CampFiles,
    private val scope: CoroutineScope,
    /** The phone's monotonic clock in nanos: the timers, which count only the time the phone is awake. */
    private val ticks: () -> Long,
    /**
     * The phone's clock since boot in ms, deep sleep counted (SystemClock.elapsedRealtime), as the clock samples'
     * ([ClockSample]): the server's clock is read on it, so a phone that slept still knows where the Camp is; and an empty
     * Camp's pause runs out while the phone sleeps.
     */
    private val bootMs: () -> Long,
    private val random: SecureRandom = SecureRandom(),
    private val log: (String) -> Unit = {},
    /** This phone's last answer to "Keep this Camp's songs on your phone?", for the songs that come before it answers (fx14). */
    private val keeps: suspend () -> Boolean = { true },
    /**
     * On iPhone, how far either clock may move past a tick's wait before the process counts as frozen ([resumed], state
     * table F-26); null on Android, whose Camp process is never frozen.
     */
    internal val resumeGapMs: Long? = null,
    /** The platform drops the socket it had before a freeze ([resumed], F-10), so the gate never opens on its old buffer. */
    private val dropSocket: () -> Unit = {},
) : HuddleFeatures {
    private val _view = MutableStateFlow(CampView())
    val view: StateFlow<CampView> = _view.asStateFlow()

    init {
        // A member's acked asks live for one stay: any way out of MEMBER (a hand-over to this phone too), or another Camp,
        // ends them (F1).
        scope.launch {
            _view.map { view -> view.campId.takeIf { view.phase in MEMBER } }.distinctUntilChanged().drop(1).collect {
                _view.update { it.copy(brought = emptySet()) }
            }
        }
    }

    private val _said = MutableSharedFlow<CampSaid>(extraBufferCapacity = SAID_BUFFER)
    val said: SharedFlow<CampSaid> = _said.asSharedFlow()

    private val _reactions = MutableSharedFlow<CampReaction>(extraBufferCapacity = SAID_BUFFER)

    /** Reactions to float up on the Camp screen as they come: this phone's own at once. None waits for a screen not open. */
    val reactions: SharedFlow<CampReaction> = _reactions.asSharedFlow()

    private val _moments = MutableSharedFlow<CampMoment>(extraBufferCapacity = MOMENTS_BUFFER)

    /** What happens in the Camp as this phone sees it (4.5, social), this phone's own at once. */
    val moments: SharedFlow<CampMoment> = _moments.asSharedFlow()

    /** The player while it runs ([attach]). */
    @Volatile
    private var player: CampPlayer? = null
        set(value) {
            field = value
            players.value = value
        }
    private val players = MutableStateFlow<CampPlayer?>(null)

    private val clock = CampClock()
    private val lock = Mutex()

    // Under lock: the Camp under way.

    /** The live link held, let go once no longer live ([rest] waits for that), and the clock and timers' job, while live. */
    private var hold: Job? = null
    private var live: Job? = null

    /** The clock's samples as at a join ([sampleClock]), and fresh ones under way ([resample]). */
    private var sampling: Job? = null
    private var resampling: Job? = null

    /** The [sampling] whose first [JOIN_SAMPLES] are over; how many of [JOIN_SAMPLES_MORE] this join took. Under [lock]. */
    private var sampled: Job? = null
    private var samplesMore = 0

    /** Clock samples: [CLOCK_ROOM], one more each [CLOCK_ROOM_MS] on the clock since boot, as the server's window runs (ck1). Under [lock]. */
    private val clockRoom = Tokens(CLOCK_ROOM, CLOCK_ROOM_MS)

    /**
     * A state waiting its [COALESCE_MS] or on its way, a change since the last one read the player ([changed]), and whether
     * the host's player moved among them.
     */
    private var pending: Job? = null
    private var again = false
    private var moved = false

    /** Held from a state's read of the player to its seq ([sendState]): a read made first never takes the higher seq. */
    private val sending = Mutex()

    /** When (ms) the host's player change waiting to go was made ([changed]); null while none waits. */
    private var movedAt: Long? = null

    /** The members' additions go in one call at a time ([placeAdds]), so a later one never overtakes an earlier. */
    private val placing = Mutex()

    /** When (ms) a member last heard its host, or joined; when a host last sent its state. */
    private var lastHeard = 0L
    private var joinedAt = 0L

    /** How long this join waits for its state: longer for an Ask to join Camp's host to let it in (cm1), as its invite was. */
    private var joinWait = JOIN_WAIT_MS

    /** How many times this join asked its host again, having heard no state (rt1). */
    private var joinsAgain = 0
    private var lastSent = 0L

    /** [lastHeard] and [lastSent] on [bootMs]: their ages count the time the phone slept or the process was frozen (F-26). */
    private var lastHeardBoot = 0L
    private var lastSentBoot = 0L

    /** Both clocks at the last gap check ([gapCheck]), from [goLive] on, and the gate after a freeze ([resumed]), open when null. */
    private var checkedTicks = 0L
    private var checkedBoot = 0L
    private var gate: Gate? = null

    /**
     * Rule D's hand-over under way ([handOver]); when ([bootMs]) the host's member set last changed, for its step 0; and, for
     * its re-read ([reachedSince]), the time it counts from and when the first state post sent since then had its POSTED,
     * cleared by a state no member answered POSTED.
     */
    private var handing: Handing? = null
    private var membersAt = 0L
    private var reachFrom = Long.MAX_VALUE
    private var reachedAt: Long? = null

    /**
     * Camps this phone ended by its state at S + 1000 (Rule D, step 4), whose INVITEs [invited] drops for the process's life;
     * and the Camps this iPhone left, each with the senders of a state still listing it that got one LEAVE back ([heard]).
     */
    private val endedIds = HashSet<String>()
    private val leftIds = HashMap<String, Set<String>>()

    /**
     * When (the clock since boot) the server last answered this phone's clock sample, and when a hand-over's due time last
     * asked it for one ([tick]): a member takes the Camp over only while it hears the server itself (fx3 item 6).
     */
    private var serverHeardAt = Long.MIN_VALUE / 2
    private var serverAskedAt = Long.MIN_VALUE / 2

    /**
     * This phone hosts a Camp it took over ([takeOver]): a newer state from another host of it takes it back to listening.
     * Its old host's ([tookOverFrom]) ended state, at any seq, for [HAND_OVER_MS] and a post's timeout from the take-over
     * ([tookOverAt], on the clock since boot), ends its Camp as a host does, so the members that follow it end too: an End
     * posted before the take-over, slower than it (b2 council r7, b3 council r1, state table 2c). Its gate held after a
     * freeze, it still posts while its own last send is under [HAND_OVER_MS] old, as no member took over from it yet (r2).
     * Only the first copy of that ended state starts the end ([raced], set before the end reads its state; b3 council r4),
     * and once the race started every later copy stops there, past the window too (b4 council r1 and r2).
     * Kept till the next take-over, though keeping it retries nothing today: an end that comes while it hands the Camp
     * over leaves the Camp to that hand-over's exit, which lets go on an INVITE above S. That case is open for I3/I5
     * (build-plan 4.5, b3 council r3).
     */
    private var tookOver = false
    private var tookOverFrom: String? = null
    private var tookOverAt = 0L
    private var raced = false

    /**
     * The Timeline this phone writes while it hosts off its own queue (tl2a, 18.27 item 2: handed over, taken over, or its own
     * queue left), its one writer: every send is [Timeline.at]. Its sends of the last [Timeline.LOG_MS], for the start a
     * member's ask to skip saw ([asked], by its seq). Null on its own queue or as a member. Its hasher reads each song as it
     * changes ([lines]), from the song's file ([refs], by entry id; section 4).
     */
    private var line: Timeline? = null
        set(value) {
            // Before it goes, for whoever still asks ([chose]).
            if (value == null) field?.let { wrote = _view.value.campId to it }
            field = value
            _lines.value = value
        }

    /** The last Timeline this phone wrote, by its Camp's id: who chose its songs, which no state tells ([chose], [rebuild]). */
    @Volatile
    private var wrote: Pair<String?, Timeline>? = null
    private val _lines = MutableStateFlow<Timeline?>(null)

    /** This host's Timeline as it changes ([line]): its Camp queue reads it at the shared clock ([queue], [ranOutAt]). */
    val lines: StateFlow<Timeline?> = _lines.asStateFlow()

    // Read off the lock too, by the Camp queue ([queue]).
    private val refs = ConcurrentMap<Long, SongRef>()
    private var reading: Job? = null
    private var feeding: Job? = null
    private var picking: Job? = null
    private var picks = 0
    private val lineSent = ArrayDeque<Message.CampState>()

    private var asked: Timeline.Start? = null

    /**
     * A host's newest state on its way again to each member it got no answer to ([sendState], rt1), and each member's room
     * for those: [RESENDS], one more each [RESEND_ROOM_MS].
     */
    private val resends = HashMap<String, Job>()
    private val resendRoom = HashMap<String, Tokens>()

    /**
     * Held around each state's post to a member: the server keeps the last Camp state to arrive in a mailbox, whatever its
     * Camp, and a send made is not taken back by a cancel, so one sent again never lands after a newer one (Grok review,
     * rt1). Kept from one Camp to the next: a new Camp's state goes after one of the Camp before still on its way (council
     * round 4, GPT P2).
     */
    private val posting = HashMap<String, Mutex>()

    /**
     * Each Camp this phone hosts or joins, counted ([reset]): a post of the Camp before, its answer or its resend, changes
     * nothing in this one, its seqs counted from 0 again (council round 4, GPT P2).
     */
    private var generation = 0L
    private var startedAt = 0L

    /**
     * The host's members in join order (after a take-over, the old host's last list's), every friend invited or let in,
     * and every friend its open Camp's invite went to (Ask to join, Free to join, cm1), with when each one asking to join
     * stops asking ([CampView.knocks]).
     */
    private var joined: List<Joined> = emptyList()
        set(value) {
            if (value.map { it.friendId } != field.map { it.friendId }) membersAt = bootMs()
            field = value
            relays.keys.retainAll { (from, to) -> value.any { it.friendId == from } && value.any { it.self == to } }
            keptAsks.keys.retainAll { (from, to) -> value.any { it.friendId == from } && value.any { it.self == to } }
        }
    // Each change of who has an invite lists them for the host's Invite a friend ([CampView.invitedFriends], cj1).
    private var invited: Set<String> = emptySet()
        set(value) {
            field = value
            _view.update { it.copy(invitedFriends = value + opened, brings = it.brings.filterNot { bring -> bring.friendId in value }) }
        }
    private var opened: Set<String> = emptySet()
        set(value) {
            field = value
            _view.update { it.copy(invitedFriends = invited + value) }
        }
    private val knockUntil = HashMap<String, Long>()

    /** The friends each member asked the host to invite this Camp, by their self (F1, [Messages.CAMP_BRINGS_MAX]). */
    private val bringAsks = HashMap<String, Set<String>>()
    private var rules = CampSettings()
    private var seq = 0L
    private var pausedAll = false
    private var askedAt = 0L

    /**
     * A member's own control shown at once (E, [guess]): the host's last real state while the Camp's view shows the change
     * guessed from it, when (server's clock) it was made, and its roll back after [GUESS_MS].
     */
    private var real: Message.CampState?
        get() = _view.value.real
        set(value) = _view.update { it.copy(real = value) }
    private var guessedAt = 0L
    private var guessing: Job? = null

    /**
     * This phone's taps (18.2): the last one's counter, one counter for every Camp, at least the server's clock so a KJB
     * started again goes on above its taps before; the one a Timeline host has not answered yet ([waitingT], till its `k`
     * says other than HELD, a new host's first state, or [HASH_STUCK_MS] and [GUESS_MS]) and its tap before ([waitingA]).
     */
    private var tapped = 0L
    private var waitingT: Long? = null

    /** This phone's last tap answered ([answered]), so a heartbeat with the same `k` answers nothing again. */
    private var answeredT = 0L

    /** The start a member's Camp last stood past its end at, and when it ended as first seen (server's clock), as [CampFollower]'s (14.6). */
    private var endedAt: Pair<Triple<String?, Long?, Long?>, Long>? = null
    private var waitingA: Long? = null
    private var tapPosted: Deferred<Unit> = CompletableDeferred(Unit)

    /** When (ms) this phone last played a song of the Camp queue now ([pick]). */
    private var pickedAt = Long.MIN_VALUE / 2

    /**
     * How long this phone's player takes from a move to its sound ([prepares]: a put-on or seek made ready, then played),
     * and how long the host's states took to come to this member, the server's clock from the host's stamp to here, each
     * with when (ms) it came: [deliveryMs] is the slowest of the last HERE period's, of the last [DELIVERIES] at least
     * (ruling 12: on a jittery link one state comes far slower than a smoothed time says); null before one (ss1).
     */
    @Volatile
    private var preparesMs = 2 * SEEK_LEAD_MS

    @Volatile
    private var seekPreparesMs = 2 * SEEK_LEAD_MS
    private val deliveries = ArrayDeque<Pair<Long, Long>>()
    private val deliveryMs: Long? get() = deliveries.maxOfOrNull { it.second }

    /**
     * The last [DELIVERIES] states' post time (their [Message.at], the host's own clock) less their stamp: one over a
     * [COALESCE_MS] more than the least waited on the host (sent again after no answer, rt1, or behind a post in flight),
     * and its time is no network's (council round 3); so does the first, with none to tell by. Two in a row that far over
     * the least whose time to come is not that much slower are the host's clock stepped (a time sync) or another host's:
     * counted from them on (Grok review; council round 4: two sent again in a row are slower to come too).
     */
    private val waits = ArrayDeque<Long>()

    /**
     * A host's move under way (ss1): the state that last named it, its song and its place at its start
     * ([Message.CampState.startMs]), till then ([sendState]); and the start of the host's own player's move it is
     * ([CampNow.move], [startOf]): the move's number to its start.
     */
    private var starting: Message.CampState? = null
    private var startFor: Pair<Long, Long>? = null

    /**
     * The host's own player's move first asked for ([startOf]) and when (ms): one no state named within [STALL_MS] (a song
     * the Camp cannot name, its audio unread) moves at once, never silent for good under a face that reads playing
     * (council round 4, P1).
     */
    private var askedFor: Pair<Long, Long>? = null

    /** The host's state when it went away: its player's song is its first. */
    private var awayFrom: Message.CampState? = null

    /** Since when ([bootMs]) the host's Camp has had no one else in it, and its timeline ran out or the host is away ([EMPTY_PAUSED_MS]). */
    private var emptySince: Long? = null

    /**
     * When (ms) this member last told its host it is here (HERE), and the song it said it was getting; and when it last
     * said it rejoined ([rejoin], or again while its host lists it away).
     */
    private var toldAt = Long.MIN_VALUE / 2
    private var toldGetting: String? = null

    /** The lead ("l") this member's last HERE told its host (ss1), null before one told it. */
    private var toldLeadMs: Long? = null

    /** The length this member's player last named for its song ([decoded]), and the last its HERE told: each told once (14.8). */
    private var heardLength: Timeline.Command.Length? = null
    private var toldLength: Timeline.Command.Length? = null

    /** A Timeline host's hashes read past the song right after the one playing go together by [hashesBy], [hashing] the send then (14.4). */
    private var hashesBy: Long? = null
    private var hashing: Job? = null

    /**
     * This member's lead for its HERE ("l", ss1): its states' delivery and its time from a move to its sound; with no
     * delivery sample yet (the first states give none), 2 x its clock's round trip for it, as its host guesses one unheard
     * ([startLead]), but with this phone's own time to its sound (finding fx6-F4).
     */
    private val leadMs: Long? get() = (deliveryMs ?: clock.rttMs?.let { 2 * it })?.plus(preparesMs)
    private val seekLeadMs: Long? get() = (deliveryMs ?: clock.rttMs?.let { 2 * it })?.plus(seekPreparesMs)
    private var rejoinedAt = Long.MIN_VALUE / 2

    /** Hashes looked for by a member, each with its asks when missing ([Asked]). Under [lock]. */
    private val looked = HashMap<String, Asked>()

    /** Hashes a friend's copy here was marked to be kept for in this stay ([CampFiles.keepHere]). Under [lock]. */
    private val marked = HashSet<String>()

    /** How often this member asked its host for a song (NEED), when it last asked any ([nowMs]), and [settled] once its file or card is here: no more asks this stay. */
    private class Asked(val times: Int = 0, val at: Long? = null, val settled: Boolean = false)

    /** The mark of this phone's stay in its Camp, as its NEEDs say it: its hosts only look whether two are the same. A change of host keeps it. */
    private var stay = 0L

    /**
     * A host's files on their way to members ([sendFile]): the End's stamp and [stop] stop those not started, or waiting to go
     * once more; one started runs to its end. [end] waits for those only after its ended states and ENDs went, or with none
     * sent as its gate holds, at most [FILE_STOP_MS], so it returns once a started send is safe, its upload queued, or the cap
     * wins, and no member waits for a file. Its card, held by Huddle.send at least UNDO_MS, may come after that member's ended
     * state: the member drops it, its Camp not live ([received]).
     */
    private val fileSends = ArrayList<Job>()

    /** A member's NEED: who, the song's hash and the [stay] they ask in. */
    private data class SongAsk(val friendId: String, val hash: String, val stay: Long)

    /** The send under way for each ask, the asks made again meanwhile, and those whose file went ([sendFile]). Under [lock]. */
    private val askSends = HashMap<SongAsk, Job>()
    private val askedAgain = HashSet<SongAsk>()
    private val went = HashSet<SongAsk>()

    /** A member's own additions by hash; songs added that the host waits for. */
    private val mine = HashMap<String, SongRef>()
    private val adds = ArrayList<Addition>()

    /** Members' ADDs that came while this host's library was not read yet, in their order: each goes in once it is ([added]). */
    private val unreadAdds = ArrayList<UnreadAdd>()

    /**
     * A member's songs added, in their order, once each song and dedication, none of its host's states has had yet (waiting on their file, or on one
     * before them): they go again to a new host, which the old one's wait never reaches (cf2). Each with when it went, or
     * when this phone's upload of its file last went on: one none has had for [UNPLACED_MS] since is let go ([letGo]), said not added.
     * Its [CampSong.by] is this phone's self when the host's list named it as the song went, null from the first host whose
     * list did not.
     */
    private val unplaced = ArrayList<Pair<CampSong, Long>>()

    /**
     * A member's songs let go from [unplaced], each with its [CampSong.by] as there: waited on no more, they still go again
     * to a new host till a state has one (cf2).
     */
    private val letGo = ArrayList<CampSong>()


    /**
     * Reactions: this phone's taps and each sender's as they come (by who), at most [REACT_TAPS] a second; the reactions of
     * the last [REACT_RIDE_MS] that go with each send ([riding]: the host's are everyone's, a member's its own), the sends'
     * room, every id seen (shown or not), the sends waiting their turn ([REACT_GAP_MS]) or on their way, and a tap since
     * the last one was made ([sendReactions]).
     */
    private val taps = Tokens(REACT_TAPS, REACT_TAP_MS)
    private val senders = HashMap<String, Tokens>()
    private var riding = emptyList<CampReaction>()
    private val sends = Tokens(REACT_SENDS, REACT_SEND_MS)
    private val reactionIds = LinkedHashSet<String>()
    private var reactedAt = -REACT_GAP_MS
    private var reacting: Job? = null
    private var reactAgain = false

    /**
     * The social side (4.5): the cues riding the reactions' sends ([ridingCues], as [riding]), each sender's room for lines
     * ([cueSenders]) and Celebrate ([celebrated], the Camp's last at [rainedAt]), and this member's drink, told in its HERE.
     */
    private var ridingCues = emptyList<CampCue>()
    private val cueSenders = HashMap<String, Tokens>()
    private val celebrated = HashMap<String, Long>()
    private var rainedAt = LONG_AGO
    private var drinking = false
    private var toldDrink = false
    private var drankAt = LONG_AGO

    /** The members (by self) the members' list moments go against: none till the first state after a join or a host change. */
    private var baseline: Map<String, CampMember>? = null

    /** When this phone started listening, on the server's clock: only goodbyes after it show, each once ([goneSeen]). */
    private var enteredAt: Long? = null
    private val goneSeen = HashSet<Pair<String, Long>>()

    /** The host's gone list, as its states carry it. */
    private var gone = emptyList<CampGone>()

    /**
     * Who moved (a Next, a Previous, a seek or a pick): the host's last move named by its mover, with its tap as it was
     * folded, which its states carry for [REACT_RIDE_MS], one held for its song's file once that song starts; and another
     * phone's move waiting to show ([heardMove]) with its timer. On purpose, the host's own queue's player, a Remove of the
     * song playing and a car's or voice's Play now name no one.
     */
    private var lastMove: Pair<CampMove, Timeline.Record>? = null
    private var showing: Pair<CampMove, Job>? = null

    /** The entry (or the song, on a host's own queue) whose dedication was told last. */
    private var dedicatedFor: Pair<Long?, String>? = null

    /** This member's suggestion waiting for its answer (its ADD's id, and when it went), and when the last answer came. */
    private var suggesting: Pair<String, Long>? = null
    private var suggestAnsweredAt = LONG_AGO

    /** The host's answer to each member's suggestion (by friend id), and when it was made. */
    private val suggestAnswers = HashMap<String, Pair<CampSuggestAnswer, Long>>()

    /**
     * The host's asks to skip the song playing (one a member) and the start the newest one saw ([skipFrom]); the song this
     * member last asked to skip ([skipAskedFor]).
     */
    private var skipping = emptyList<CampAsk>()
    private var skipFrom: Timeline.Start? = null
    private var skipAskedFor: Pair<Timeline.Start?, String?>? = null

    /**
     * Friend requests (F2): this member's own on their way to its host ([MeetAsk]), by the member asked; those being taken
     * back now ([endRequest]); ones to this phone whose sender was not on its members' list yet, looked at once more
     * with the next state; and the newest from each member on its stop list, out of sight till this phone asks them too.
     * A host's relays, by sender (friend id) and the member asked, with their code's SHA-256, and the asks it keeps while
     * its gate holds after a freeze, passed on once the gate clears (F-26): one per pair while both are in its Camp
     * ([joined]). Under [lock].
     */
    private val asks = HashMap<String, MeetAsk>()
    private val ending = HashSet<String>()
    private val early = HashMap<String, Message.CampSignal>()
    private val stopped = HashMap<String, Message.CampSignal>()
    private val relays = HashMap<Pair<String, String>, ByteString>()
    private val keptAsks = HashMap<Pair<String, String>, Pair<Friend, Message.CampSignal>>()

    init {
        // Friend requests live for one stay (F2, R-LIFE): those left from a KJB before end at its start, and any way out of
        // MEMBER (a hand-over to this phone too), or another Camp, ends this phone's and drops the ones to it.
        scope.launch { link.endRequests(null) }
        scope.launch {
            var stay: String? = null
            _view.map { view -> view.campId.takeIf { view.phase in MEMBER } }.distinctUntilChanged().collect { now ->
                if (stay != null) {
                    lock.withLock {
                        asks.clear()
                        early.clear()
                        stopped.clear()
                    }
                    _view.update { it.copy(meets = emptyList()) }
                    scope.launch { link.endRequests(null) }
                }
                stay = now
            }
        }
    }

    /**
     * A member's addition the host waits for ([adds]): its [song] and who added it ([friendId], [name]), when its ADD came
     * ([at], ms), the one before it in that ADD it waits for ([after]), and the host's [copy] when it had one. Each its
     * own, never equal to another (the same song may be added twice).
     */
    private class Addition(val song: CampSong, val friendId: String, val name: String, val at: Long, val after: Addition?, val copy: SongRef?)

    /** A member's ADD that came while this host's library was not read yet ([unreadAdds]): who sent it, its songs, their name. */
    private class UnreadAdd(val friend: Friend, val songs: List<CampSong>, val name: String)

    /**
     * A host's member: the [name] its list tells the others ([Friend.toldName]); [state] as they told it;
     * [heardAt] when (ms) the host last heard from them, once a HERE came (null: none yet, so never away for being quiet); the song they are [getting], by hash, as their last HERE said; whether the
     * host lets them [control][campControls] (cm1); and how long a move takes to reach and start on their phone, as their
     * last HERE said ([leadMs], ss1; null before one) and a seek in the song playing ([seekLeadMs], sync441; null from a
     * 4.4.0 phone), and when (ms) it said so ([leadAt]); whether they grab a [drink] (4.5); whether they take friend
     * requests ([meets], F2: their KJB at [Messages.MEET_LEVEL]).
     */
    private data class Joined(val friendId: String, val name: String, val self: String?, val state: CampMemberState, val heardAt: Long? = null, val getting: String? = null, val controls: Boolean = false, val leadMs: Long? = null, val seekLeadMs: Long? = null, val leadAt: Long? = null, val drink: Boolean = false, val meets: Boolean = false)

    /**
     * A member's friend request on its way to its host (F2): its [code], the [sends] made, the last [sentAt] (ms), whether the
     * host [heard] it, and the host that [keptBy] it while its gate held, to pass on later, from [keptAt] (ms, F-26).
     */
    private data class MeetAsk(val code: String, val sends: Int, val sentAt: Long, val heard: Boolean = false, val keptBy: String? = null, val keptAt: Long = 0)

    /** The Camp as this phone sees it set to [view], as its own changes set it: for tests. */
    fun putView(view: CampView) {
        _view.value = view
    }

    /** This host's Timeline set to [line], its songs' files [refs] for its hasher: for tests. */
    suspend fun putLine(line: Timeline, refs: Map<Long, SongRef>) = lock.withLock {
        this.refs += refs
        this.line = line
    }

    /** [reaction] floats on a Camp screen open now, as one heard does: for tests. */
    fun putReaction(reaction: CampReaction) {
        _reactions.tryEmit(reaction)
    }

    /** Other music plays on for the Camp's song not here yet, or no longer does ([CampStep.filling]). */
    fun filling(on: Boolean) = _view.update { it.copy(filling = on) }

    /** The user chose Delete mine or Keep both for their other version of the song of [hash]: it is no longer listed. */
    fun settled(hash: String) = _view.update { it.copy(duplicates = it.duplicates - hash) }

    /**
     * The host changes who controls, whether members add songs, whether it sends songs and whether they keep them
     * ([settings]; its "My speaker is late" is the phone's own) while the Camp runs: its own Camp screen shows it at once,
     * the members with the next state, for the next song that comes to them. False only for a host its gate holds after a
     * freeze (F-26), so the sheet keeps the old rules; not hosting, gate or not, the ones picked are still the next Camp's.
     */
    suspend fun changeRules(settings: CampSettings): Boolean {
        gapCheck()
        val able = link.huddle().friends.filter { it.level >= Messages.CAMP_LEVEL }.map { it.id }
        // Who can join changed (cm1): Invite only takes the open invites back; open, every friend not in it is invited
        // (again, with the new way in), the ones new to it with a wake-up; Free to join lets in those asking.
        var join = settings.join
        var closed = emptySet<String>()
        var opening = emptyList<String>()
        var new = emptySet<String>()
        var asking = emptyList<String>()
        val v = lock.withLock {
            val v = _view.value
            // Held by its gate after a freeze (F-26), or handing over (S-19): no change, whose ENDs and INVITEs would be posts.
            if (v.phase != CampPhase.HOSTING || gate?.holds == true || handing != null) return v.phase != CampPhase.HOSTING
            val was = rules.join
            // An open Camp's invite carries its song: with none playing (a book), who can join stays as it was.
            if (join != CampJoin.INVITE && v.state?.song == null) join = was
            rules = settings.copy(join = join)
            _view.update { it.copy(state = it.state?.copy(control = settings.control, membersAdd = settings.membersAdd, autoSend = settings.autoSend, membersKeep = settings.membersKeep, join = join, membersInvite = settings.membersInvite)) }
            if (join != was && join == CampJoin.INVITE) {
                closed = opened - invited
                opened = emptySet()
                knockUntil.clear()
                _view.update { it.copy(knocks = emptyList()) }
            } else if (join != was) {
                // An open Camp invites every friend who can join: no member's ask is left to answer.
                _view.update { it.copy(brings = emptyList()) }
                opening = able.filterNot { id -> id in invited || joined.any { it.friendId == id } }
                new = opening.filterNotTo(HashSet()) { it in opened }
                opened = opened + opening
                if (join == CampJoin.FREE) asking = v.knocks.map { it.friendId }
            }
            v
        }
        changed(player = false)
        closed.forEach { friend -> link.post(friend) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.END) } }
        opening.forEach { friend ->
            link.post(friend, wake = friend in new) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.INVITE, song = v.state?.song, startedAt = startedAt, join = join) }
        }
        asking.forEach { letIn(it, true) }
        return true
    }

    /**
     * This member's answer to "Keep this Camp's songs on your phone?" (fx14), as it joins or in its Camp settings: from the
     * next song that comes ([received]), and for a friend's copy of one it plays now or next ([resolve]). The host answers nothing: its own songs play from its phone.
     */
    fun keep(on: Boolean) = _view.update { if (it.phase in MEMBER) it.copy(keep = on) else it }

    /** The player while it runs, null once it stops: what a Camp reads and steers. */
    fun attach(player: CampPlayer?) {
        this.player = player
        // A move's start is for the player that numbered it: one started again numbers its moves from 1 (Grok review).
        if (player == null) scope.launch(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock {
                startFor = null
                askedFor = null
            }
        }
        if (player != null) scope.launch { resolve() }
    }

    /**
     * The Camp this phone is in, host or member, while anyone may join or ask to (Ask to join, Free to join; cj1): its id
     * goes with this phone's now, so a friend's KJB holding its invite joins it from this phone's face, through its host.
     * Null for an Invite only Camp, out of one, and while a join waits (asking, or before its first state).
     */
    fun openCampId(): String? = _view.value.let { v -> v.campId.takeIf { v.phase in LIVE && (v.state?.join == CampJoin.ASK || v.state?.join == CampJoin.FREE) } }

    /**
     * The Camp's song this phone's player plays from [path] (cj1): this phone's copy of one of the Camp's songs, the one
     * playing or one after it ([CampFiles.playable]), while in a Camp. A member's copies came from the host (kept, a
     * temporary copy, or streamed) and are no song of its library, so its now tells friends the Camp's song instead
     * ("Friends listening in a Camp now show as playing"). Null for any other path, and out of a Camp.
     */
    fun playingSong(path: String): CardSong? {
        val v = _view.value
        val state = v.state?.takeIf { v.phase in LIVE } ?: return null
        return (listOfNotNull(state.song?.let { CampSong(it, state.hash.orEmpty()) }) + state.next).firstOrNull { files.playable(it.hash)?.path == path }?.song
    }

    /** The server's clock now, in ms; null before a sample. */
    fun serverNow(): Long? = clock.serverNow(bootMs() * 1_000_000)

    /**
     * Starts a Camp for [friendIds] (those on KJB 4.4, [Messages.CAMP_LEVEL], at most [Messages.CAMP_MEMBERS_MAX]) with
     * [settings], from what the player plays (a paused player plays: the Camp starts playing): each is invited with a
     * wake-up. An open Camp (Ask to join, Free to join, cm1) invites every friend on 4.4 instead, not by name. False with none to invite, nothing
     * playing, no server clock, or a Camp under way.
     */
    suspend fun start(friendIds: List<String>, settings: CampSettings): Boolean {
        if (_view.value.phase in LIVE) return false
        val huddle = link.huddle()
        val able = huddle.friends.filter { it.level >= Messages.CAMP_LEVEL }
        val friends = if (settings.join == CampJoin.INVITE) friendIds.distinct().mapNotNull { id -> able.firstOrNull { it.id == id } }.take(Messages.CAMP_MEMBERS_MAX) else able
        if (friends.isEmpty()) return false
        val now = player?.playing() ?: return false
        // A new Camp's clock starts empty: the samples of the Camp before are no authority on it (ck1).
        clock.clear()
        if (lock.withLock { clockRoom.take(bootMs()) }) link.serverClock()?.let(clock::add)
        val serverNow = serverNow() ?: return false
        val campId = HuddleCrypto.encode(ByteArray(ID_BYTES).also(random::nextBytes))
        val base = Message.CampState("", 0, campId, 0, serverNow, now.placeMs(), true, now.song, now.hash, by = huddle.self, favourite = now.favourite, control = settings.control, membersAdd = settings.membersAdd, autoSend = settings.autoSend, membersKeep = settings.membersKeep, join = settings.join, membersInvite = settings.membersInvite)
        // Its queue's music around the song playing: the hashes read with it kept, the rest left to the hasher (5.1); its
        // place the speaker's.
        val self = huddle.self.orEmpty()
        val songs = now.queue.mapIndexed { at, (card, _) ->
            val read = now.next.takeIf { at > now.at }?.firstOrNull { it.song == card }
            val entry = if (at == now.at) Timeline.Entry(at + 1L, now.song, now.hash, self, now.favourite) else Timeline.Entry(at + 1L, card, read?.hash, self, read?.favourite == true)
            if (at in now.theirs) entry.copy(own = false) else entry
        }
        val line = Timeline.started(self, songs, now.at, now.placeMs(), serverNow)
        lock.withLock {
            if (_view.value.phase in LIVE) return false
            reset()
            // A host's first members' list is its own empty Camp: each who joins is told.
            baseline = emptyMap()
            rules = settings
            if (settings.join == CampJoin.INVITE) invited = friends.mapTo(HashSet()) { it.id } else opened = friends.mapTo(HashSet()) { it.id }
            startedAt = serverNow
            lastSent = nowMs()
            lastSentBoot = bootMs()
            refs += now.queue.mapIndexed { at, (_, ref) -> at + 1L to ref }
            // The files it queued are the Camp's songs here, the matcher only for songs with none (5.5).
            val copies = songs.mapNotNull { entry -> entry.hash?.let { it to now.queue[(entry.id - 1).toInt()].second } }.toMap() + listOfNotNull(now.queue.getOrNull(now.at)?.let { now.hash to it.second })
            // A podcast or a book playing (5.1): the Camp from the music after it, this phone on its own till it rejoins.
            _view.update { CampView(CampPhase.HOSTING, campId, null, huddle.name, line.at(serverNow, base).wire(null), invites = it.invites, weak = clock.weak, invitedFriends = invited + opened, copies = copies, lookedUp = copies.keys, away = StepOut.OWN.takeIf { now.away }) }
            this.line = line
            goLive()
        }
        if (!now.playing && !now.away) player?.control(CampAction.PLAY, null)
        log("camp: started, ${friends.size} invited")
        friends.forEach { friend -> link.post(friend.id, wake = true) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.INVITE, song = now.song, startedAt = serverNow, join = settings.join) } }
        return true
    }

    /**
     * The host invites one more friend on KJB 4.4 (Invite a friend, cj1), who joins without asking; false for anyone else,
     * with no song playing, while its gate holds after a freeze (F-26), or when the server did not take the invite: then a
     * friend this call listed as invited is not any more, so Invite a friend offers them again.
     */
    suspend fun invite(friendId: String): Boolean {
        gapCheck()
        val friend = link.huddle().friends.firstOrNull { it.id == friendId && it.level >= Messages.CAMP_LEVEL } ?: return false
        var added = false
        val (campId, song, at) = lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING || gate?.holds == true || handing != null) return false
            val song = v.state?.song ?: return false
            added = friendId !in invited
            invited = invited + friendId
            Triple(v.campId!!, song, startedAt)
        }
        val answer = link.post(friend.id, wake = true) { id, now -> Message.CampSignal(id, now, campId, CampSignalType.INVITE, song = song, startedAt = at) }
        if (answer == PostAnswer.POSTED || answer == PostAnswer.WAKE_GONE) return true
        if (added) lock.withLock { if (_view.value.campId == campId && joined.none { it.friendId == friendId }) invited = invited - friendId }
        return false
    }

    /**
     * Joins the Camp [campId] of an invite: a JOIN to its host, the clock sampled. False without that invite, in a Camp, or
     * with its host on a KJB before 4.4 ([campJoins]).
     */
    suspend fun join(campId: String): Boolean {
        val huddle = link.huddle()
        val invite = lock.withLock {
            val v = _view.value
            val invite = v.invites.firstOrNull { it.campId == campId } ?: return false
            if (v.phase in LIVE || !campJoins(invite, huddle)) return false
            // Before the Camp is live here: its first Play may come at once.
            player?.asked()
            leftIds -= campId
            reset()
            clock.clear()
            joinedAt = nowMs()
            joinWait = if (invite.join == CampJoin.ASK) ASK_JOIN_MS else JOIN_WAIT_MS
            joinsAgain = 0
            samplesMore = 0
            lastHeard = joinedAt
            lastHeardBoot = bootMs()
            startedAt = invite.startedAt
            _view.update { it.copy(phase = CampPhase.JOINING, campId = campId, hostId = invite.hostId, hostName = invite.hostName, state = null, away = null, waiting = false, asking = null, copies = emptyMap(), duplicates = emptyMap(), lookedUp = emptySet(), ownQueue = false, keep = null, suggestAnswer = null, micTo = null, thawing = false) }
            goLive()
            invite
        }
        return link.post(invite.hostId) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.JOIN) } != null
    }

    /**
     * The host's answer to [friendId] asking to join its Ask to join Camp ([CampView.knocks], cm1): Let in ([yes]) joins
     * them as an invite's JOIN does while there is room; Not now (or no room) tells a friend on 4.3 at once (NOT_IN), one
     * before waits its join out. Neither while its gate holds after a freeze (F-26): the ask stays.
     */
    suspend fun letIn(friendId: String, yes: Boolean) {
        gapCheck()
        val friend = link.huddle().friends.firstOrNull { it.id == friendId } ?: return
        val (campId, admit) = lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING || v.knocks.none { it.friendId == friendId } || gate?.holds == true || handing != null) return
            knockUntil -= friendId
            _view.update { it.copy(knocks = it.knocks.filterNot { knock -> knock.friendId == friendId }) }
            // A full Camp has no room: Not now.
            val admit = yes && joined.size < Messages.CAMP_MEMBERS_MAX
            if (admit) invited = invited + friendId
            v.campId!! to admit
        }
        when {
            admit -> hostHeard(friend, Message.CampSignal("", 0, campId, CampSignalType.JOIN))
            friend.level >= Messages.LYRICS_LEVEL -> link.post(friendId) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.NOT_IN) }
        }
    }

    /**
     * The host lets the member [friendId] control ([on]: skip, pause, seek and add songs for everyone, [campControls]) or
     * takes it back, from Who's in the Camp (cm1): its own state says so at once, so the next CONTROL is weighed by it, and
     * the members with the next state. A KJB before 4.3 sends no control: false for one, as for one not in the Camp.
     */
    suspend fun letControl(friendId: String, on: Boolean): Boolean {
        val friend = link.huddle().friends.firstOrNull { it.id == friendId } ?: return false
        if (on && friend.level < Messages.LYRICS_LEVEL) return false
        lock.withLock {
            if (_view.value.phase != CampPhase.HOSTING || joined.none { it.friendId == friendId } || handing != null) return false
            joined = joined.map { if (it.friendId == friendId) it.copy(controls = on) else it }
            _view.update { it.copy(state = it.state?.let { state -> state.copy(members = listed(state.hash, nowMs())) }) }
        }
        changed(player = false)
        return true
    }

    /** The invite to [campId] is put away (Not now). */
    fun notNow(campId: String) {
        _view.update { v ->
            val left = v.invites.filterNot { it.campId == campId }
            val phase = if (v.phase == CampPhase.INVITED && left.isEmpty()) CampPhase.NONE else v.phase
            v.copy(invites = left, phase = phase, micTo = v.micTo.takeIf { phase != CampPhase.NONE })
        }
    }

    /**
     * Leaves the Camp. A member tells the host; the host hands it to the member [handTo] ("Hand the Camp to:"), or ends it
     * for everyone without one ([end]). False when [handTo] is in the Camp no more (they left a moment ago, before the state
     * saying so went out, fx17): nothing is sent and the Camp stays this phone's, to hand to another or end; nor once its
     * End is on its way, its members told; nor once it is not live (it ended meanwhile): nothing is left or handed. Its
     * [bye] (4.5, social, [Messages.CAMP_BYES]) goes with it.
     */
    suspend fun leave(handTo: String? = null, bye: String? = null): Boolean {
        gapCheck()
        val v = _view.value
        val goodbye = bye?.takeIf { it in Messages.CAMP_BYES }
        if (v.phase == CampPhase.HOSTING && handTo == null) {
            end()
            return _view.value.phase != CampPhase.HOSTING
        }
        val campId = v.campId ?: return false
        val huddle = link.huddle()
        var rest = emptyList<Pair<Timeline.Entry, SongRef?>>()
        var keepIn: CampView? = null
        val to = lock.withLock {
            val now = _view.value
            if (now.phase !in LIVE || now.campId != campId) return false
            // Read under the lock a member's LEAVE takes them out under, so one who just left is never handed the Camp; nor
            // while its gate holds after a freeze (F-26), its HAND_OVER a post, or once its End is on its way.
            if (now.phase == CampPhase.HOSTING && (joined.none { it.friendId == handTo } || gate?.holds == true || now.state?.ended == true || handing != null)) return false
            if (now.phase != CampPhase.HOSTING && resumeGapMs != null) leftIds[campId] = emptySet()
            rest = playsOn()
            keepIn = now.takeIf { it.away == StepOut.OWN }
            stop()
            files.ended()
            val micTo = huddle.friends.firstOrNull { it.id == handTo }?.shownName?.takeIf { now.phase == CampPhase.HOSTING }
            _view.update { it.copy(phase = CampPhase.LEFT, away = null, waiting = false, asking = null, knocks = emptyList(), skipAsks = emptyList(), suggestions = emptyList(), micTo = micTo) }
            if (now.phase == CampPhase.HOSTING) handTo else now.hostId
        } ?: return true
        playOn(rest, keepIn)
        val type = if (v.phase == CampPhase.HOSTING) CampSignalType.HAND_OVER else CampSignalType.LEAVE
        log("camp: left, ${type.name.lowercase()}")
        huddle.self?.let { _moments.tryEmit(CampMoment.Left(campId, it, goodbye)) }
        if (type == CampSignalType.HAND_OVER) _moments.tryEmit(CampMoment.NewHost(campId, huddle.friends.firstOrNull { it.id == to }?.self, goodbye))
        link.post(to) { id, at -> Message.CampSignal(id, at, campId, type, bye = goodbye) }
        return true
    }

    /**
     * A Timeline host's Camp queue on [line] at [serverNow] (tl3): every song to come from the one it names on, each with the
     * file it queued or a copy known; empty for a member. Worked out at each read, so it follows a song's own end with no send.
     */
    fun queue(line: Timeline? = lines.value, serverNow: Long? = serverNow()): List<Pair<Timeline.Entry, SongRef?>> =
        line?.rows(serverNow).orEmpty().map { it to fileOf(it) }

    /** [entry]'s song on this phone: the file it queued, or a copy known. */
    private fun fileOf(entry: Timeline.Entry): SongRef? = refs[entry.id] ?: entry.hash?.let(_view.value.copies::get)

    /**
     * Whether this phone's user chose the song its player plays from [path] in the Camp it hosts, or hosted till now: its
     * End comes here before the player hears of it. Of a song there twice, the one it names or the first to come after it,
     * else the last played. The player has a Camp's song by its hash, from [CampView.copies] or as a file that came from a
     * friend ([CampFiles.playable]): only the first can be this user's choice.
     */
    fun chose(path: String): Boolean {
        val v = _view.value
        val line = (lines.value ?: wrote?.takeIf { it.first == v.campId }?.second ?: return false).let { line -> serverNow()?.let(line::rebased) ?: line }
        val found = line.entries.filter { it.hash?.let(v.copies::get)?.path == path }
        val coming = line.entries.dropWhile { it.id != line.named?.entryId }
        return (found.firstOrNull { it in coming } ?: found.lastOrNull())?.chosenBy(line.host) == true
    }

    /** Whether a Timeline host's Camp on [line] has run out of songs at [serverNow] (5.7, tl3). */
    fun ranOutAt(line: Timeline? = lines.value, serverNow: Long? = serverNow()): Boolean = line?.let { serverNow?.let(it::rebased) ?: it }?.mode == Timeline.Mode.RAN_OUT

    /**
     * Whether no phone would sound a Camp song now (state table 2c, Rule D, the iPhone's host): paused for everyone, or the
     * host's state ([fold] shows each change in it at once) places none now ([campPlace]): run out, a boundary wait, a
     * removed song, past the last. Never its `playing`, which a Timeline that ran out still sends. Not while the server's
     * time is unknown, nor while a member's add waits for its file ([adds], for [ADD_ORDER_MS] as [placeAdds] holds it, M4).
     * Under [lock].
     */
    internal fun silentForAll(): Boolean =
        adds.none { nowMs() - it.at < ADD_ORDER_MS } && (pausedAll || serverNow()?.let { now -> _view.value.state?.let { campPlace(it, now) } == null } == true)

    /**
     * The host's members listening now (state table 2c, Rule D), by friend id: listed LISTENING and not quiet for
     * [QUIET_HERES] HEREs, as [listed] shows them, the newest HERE first and those with none yet last. Under [lock].
     */
    internal fun listeningNow(): List<String> {
        val now = nowMs()
        val period = maxOf(HERE_MS, joined.size * HERE_EACH_MS)
        return joined.filter { it.state == CampMemberState.LISTENING && it.heardAt?.let { at -> now - at >= QUIET_HERES * period } != true }
            .sortedByDescending { it.heardAt ?: Long.MIN_VALUE }.map { it.friendId }
    }

    /** How long ([bootMs]) the host's member set has stood unchanged, for Rule D's step 0 (state table 2c). */
    internal suspend fun membersSteadyMs(): Long = lock.withLock { bootMs() - membersAt }

    /** Whether [friendId] is in this host's Camp now, so a [leave] that was refused was not for their going. */
    suspend fun has(friendId: String): Boolean = lock.withLock { joined.any { it.friendId == friendId } }

    /** Whether the host's Camp is [idle] now, for Rule D at the cap (state table 2c). */
    internal suspend fun idleNow(): Boolean = lock.withLock { idle() }

    /**
     * For Rule D's re-read (state table 2c, M1 to M3): when ([bootMs]) the first state post sent at [from] or after had its
     * POSTED, this phone online, with no state since that no member answered POSTED; else null. A new [from] starts the count.
     * With no member left there is nobody to read again: 0.
     */
    internal suspend fun reachedSince(from: Long): Long? = lock.withLock {
        if (reachFrom != from) {
            reachFrom = from
            reachedAt = null
        }
        if (joined.isEmpty()) 0L else reachedAt
    }

    /**
     * Rule D's hand-over, an iPhone host's (state table 2c, steps 1 to 4): to [to], or to the first member listening now if
     * [to] is none or left meanwhile, read in the hold that sets [handing]; with none, the Camp ends if it plays for nobody ([end]
     * whenIdle), and while its gate holds after a freeze it ends here alone. One HAND_OVER, then one exit ([handed]).
     * Returns once that exit is done; false on Android, when not hosting, once its End is on its way, while one runs, or
     * when with none the Camp plays on, live again meanwhile (its caller runs Rule D again).
     */
    suspend fun handOver(to: String? = null): Boolean {
        gapCheck()
        if (resumeGapMs == null) return false
        var held = false
        val h = lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING || v.state?.ended == true || handing != null) return false
            held = gate?.holds == true
            val target = (listOfNotNull(to) + listeningNow()).firstOrNull { id -> joined.any { it.friendId == id } }
            if (held || target == null) return@withLock null
            Handing(target, v.state?.seq ?: seq, bootMs(), v.campId!!).also { h ->
                handing = h
                _view.update { it.copy(handing = true) }
                // On the clock since boot: a call's freeze counts (case 12).
                h.timer = scope.launch {
                    while (bootMs() - h.at < ACK_WAIT_MS) delay(h.at + ACK_WAIT_MS - bootMs())
                    withContext(NonCancellable) { handed() }
                }
            }
        }
        if (h == null) {
            end(whenIdle = !held, local = held)
            return _view.value.phase != CampPhase.HOSTING
        }
        // Its exit may have started first (the target's LEAVE): then no HAND_OVER after its ended state.
        if (lock.withLock { handing === h && !h.ending }) {
            log("camp: handing over")
            postOrGone(h.to) { id, at -> Message.CampSignal(id, at, h.campId, CampSignalType.HAND_OVER) }
        }
        h.done.await()
        // [stop] completes it before the phase is told, maybe on another thread: the Camp is over once the lock is free.
        lock.withLock { }
        return true
    }

    /**
     * Rule D's one exit from a hand-over: an INVITE of its Camp ([invite]), the target's LEAVE ([left]), its timer, the
     * gate's sync answered, or after a freeze the user's End or Leave ([local]). An INVITE above S lets go ([invited]
     * demotes; false). After a freeze, once past [ACK_WAIT_MS] with the sync answered (or [local]), the Camp ends here
     * alone with nothing posted. Else an INVITE at or below S, the LEAVE or the timer end it for all by the state at
     * S + 1000. An INVITE meanwhile goes through [invited] after. False when no hand-over of that Camp runs.
     */
    private suspend fun handed(invite: Pair<Friend, Message.CampSignal>? = null, left: Boolean = false, local: Boolean = false): Boolean {
        gapCheck()
        val (h, tell) = lock.withLock {
            val h = handing?.takeIf { invite == null || it.campId == invite.second.campId } ?: return false
            if (invite != null) {
                if (!h.ending && (invite.second.seq ?: -1) > h.seq) return false
                h.aside = invite
            }
            val past = bootMs() - h.at >= ACK_WAIT_MS
            if (h.ending || h.thawed && (!past || !h.synced && !local) || !h.thawed && invite == null && !left && !past) return true
            h.ending = true
            if (!h.thawed) seq = h.seq + 999
            h to !h.thawed
        }
        // Its id kept only for the state at S + 1000 that went: else an INVITE of this Camp still shows. Frozen in those
        // posts, a gate that holds now kept them in, and keeps the ENDs in too.
        var posted = tell && sendState(ending = h.campId)
        gapCheck()
        var rest = emptyList<Pair<Timeline.Entry, SongRef?>>()
        var keepIn: CampView? = null
        var sends = emptyList<Job>()
        val told = lock.withLock {
            if (handing !== h) return true
            val v = _view.value
            if (gate?.holds == true) posted = false
            if (posted) endedIds += h.campId
            rest = playsOn()
            keepIn = v.takeIf { it.away == StepOut.OWN }
            sends = fileSends.toList()
            stop()
            files.ended()
            _view.update { it.copy(phase = CampPhase.ENDED, away = null, asking = null, knocks = emptyList(), skipAsks = emptyList(), suggestions = emptyList()) }
            if (posted) invited + opened - joined.map { it.friendId }.toSet() else emptySet()
        }
        playOn(rest, keepIn)
        log(if (posted) "camp: handed over, ended" else "camp: handed over, ended here")
        val beat = resumeGapMs?.takeIf { told.isNotEmpty() }?.let { beat(it) }
        try {
            for (friend in told) {
                if (lock.withLock { resumeGapMs?.let { frozen(it) } == true && bootMs() - lastSentBoot >= WAITING_MS }) break
                postOrGone(friend) { id, at -> Message.CampSignal(id, at, h.campId, CampSignalType.END) }
            }
        } finally {
            beat?.cancel()
            withTimeoutOrNull(FILE_STOP_MS) { sends.joinAll() }
        }
        h.aside?.let { (friend, signal) -> invited(friend, signal) }
        return true
    }

    /**
     * Out of the live loop ([end], [handed]), the ENDs' own beat keeps the gap check's baseline while no gap shows: a post
     * frozen till a member could have taken over stops the rest, as an END would end that member's Camp, and slow posts do
     * not (F-26).
     */
    private fun beat(gap: Long): Job = scope.launch {
        while (true) {
            delay(TICK_MS)
            lock.withLock {
                if (!frozen(gap)) {
                    checkedTicks = nowMs()
                    checkedBoot = bootMs()
                }
            }
        }
    }

    /** Whether the Camp plays for nobody now (Rule D): silent for everyone, or no member listening. Under [lock]. */
    private fun idle(): Boolean = silentForAll() || listeningNow().isEmpty()

    /** This Timeline's Camp queue rows at [serverNow] (tl3): from the song it names on, taken-out ones left out. */
    private fun Timeline.rows(serverNow: Long?): List<Timeline.Entry> = (serverNow?.let { rebased(it) } ?: this).let { line -> line.entries.dropWhile { it.id != line.named?.entryId }.filterNot { it.gone } }

    /** Whether entry [id] is still on the row a Camp queue showed it on at [serverNow] (tl3): the first for the song [now] playing, else one after it. */
    private fun Timeline.shows(id: Long, now: Boolean, serverNow: Long): Boolean = rows(serverNow).indexOfFirst { it.id == id }.let { at -> if (now) at == 0 else at > 0 }

    /** A Camp queue tap [by] made on a row that no longer shows what it did (tl3): answered STALE, nothing folds. Under [lock]. */
    private fun stale(by: Timeline.Tapped): Timeline.Command? {
        answered(Timeline.Answer(by.t, Timeline.Outcome.STALE))
        return null
    }

    /**
     * The Camp's songs from the one it names now (a start still to come's, the last one once it ran out), its host's once it
     * ends or hands the Camp over (5.2); from the song it paused on while away paused. Each with the file it queued or a copy
     * known. Under [lock].
     */
    private fun playsOn(): List<Pair<Timeline.Entry, SongRef?>> {
        val v = _view.value
        val line = line?.takeIf { v.phase == CampPhase.HOSTING }?.let { line -> serverNow()?.let(line::rebased) ?: line } ?: return emptyList()
        val at = awayFrom?.c?.takeIf { c -> v.away == StepOut.PAUSED && line.entries.any { it.id == c } } ?: line.named?.entryId
        return line.entries.dropWhile { it.id != at }.filterNot { it.gone }.map { it to fileOf(it) }
    }

    /**
     * The host plays on with [rest] ([playsOn]) after its song playing, or on its own music keeps them in the queue in Recent
     * of its Camp [keepIn], its audio untouched: a song with no file known yet from its library's same audio, one it lacks left out.
     */
    private suspend fun playOn(rest: List<Pair<Timeline.Entry, SongRef?>>, keepIn: CampView?) {
        val player = player ?: return
        val found = rest.mapNotNull { (entry, ref) -> (ref ?: entry.hash?.let { player.copy(entry.card, it)?.same })?.let { entry to it } }
        val self = link.huddle().self.orEmpty()
        val songs = found.map { it.second }
        // A queue holds a song once: one there twice, once as the host's own, is its own.
        val (own, others) = found.partition { (entry) -> entry.chosenBy(self) }
        val theirs = others.mapTo(HashSet()) { it.second.path } - own.mapTo(HashSet()) { it.second.path }
        when {
            songs.isEmpty() -> Unit
            keepIn != null -> player.keep(keepIn.campId!!, keepIn.hostName.orEmpty(), songs, theirs)
            else -> player.endWith(songs, theirs)
        }
    }

    /**
     * The host's End for everyone: a last state with `ended` to the members, an END to every friend invited; it plays on with
     * the Camp's songs ([playsOn]), and its [closing] line (4.5, social, [Messages.CAMP_CLOSERS]) with them. A member leaves.
     * While its gate holds after a freeze it ends on this phone alone, nothing sent (F-26): an END is obeyed from anyone,
     * the members of a host that took over meanwhile too. [whenIdle] (Rule D), a host's only if its Camp is [idle] as the
     * ended state is made, under one [lock], or just after: else it hosts on, nothing sent. Once that state is made nothing
     * calls the end off, its caller's own end (the sheet it was tapped on gone) neither, and the call that made it finishes
     * it: one [whenIdle] leaves it to that, any other (End tapped again) ends at once, with the stamped state's closing line,
     * none if it has none. The call that sets ENDED waits for the started file sends; one that finds the Camp no longer
     * hosting returns at once. [local]: here alone, nothing sent (a hand-over that finds the gate holding). [race]: a
     * taker's in its old host's End race ([tookOverFrom]): while its last send is under [HAND_OVER_MS] old, its own ended
     * state and ENDs go past its gate, which still holds every other send.
     */
    suspend fun end(closing: String? = null, whenIdle: Boolean = false, local: Boolean = false, race: Boolean = false): Unit = withContext(NonCancellable) {
        gapCheck()
        val ending = _view.value
        if (ending.phase != CampPhase.HOSTING) {
            leave()
            return@withContext
        }
        // Handing over (S-19): only once thawed past ACK_WAIT_MS does End end it, here alone.
        if (lock.withLock { handing != null }) {
            handed(local = true)
            return@withContext
        }
        var past: Gate? = null
        var tell = !local && (resumeGapMs == null || lock.withLock {
            // Under HAND_OVER_MS since its last send, no member took over from it yet (2c, b3 council r2 and r3).
            past = gate?.takeIf { race && it.holds && bootMs() - lastSentBoot < HAND_OVER_MS }
            gate?.holds != true || past != null
        })
        var line = closing?.takeIf { it in Messages.CAMP_CLOSERS }
        val stamped = tell && sendState(ending = ending.campId, closing = line, whenIdle = whenIdle, past = past)
        // Frozen in those posts, a gate that holds now keeps the ENDs in too.
        gapCheck()
        var rest = emptyList<Pair<Timeline.Entry, SongRef?>>()
        var keepIn: CampView? = null
        var sends = emptyList<Job>()
        val (campId, told) = lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING || v.campId != ending.campId || handing != null) return@withContext
            if (whenIdle && !stamped && (v.state?.ended == true || !idle())) return@withContext
            if (v.state?.ended == true) line = v.state.closing
            if (gate?.holds == true && gate !== past) tell = false
            rest = playsOn()
            keepIn = v.takeIf { it.away == StepOut.OWN }
            sends = fileSends.toList()
            stop()
            files.ended()
            _view.update { it.copy(phase = CampPhase.ENDED, away = null, asking = null, knocks = emptyList(), skipAsks = emptyList(), suggestions = emptyList()) }
            v.campId!! to (invited + opened + joined.map { it.friendId })
        }
        playOn(rest, keepIn)
        log(if (tell) "camp: ended, ${told.size} told" else "camp: ended here")
        line?.let { _moments.tryEmit(CampMoment.Closed(campId, it)) }
        val beat = resumeGapMs?.takeIf { tell }?.let { beat(it) }
        try {
            if (tell) told.forEach { friend ->
                if (resumeGapMs != null && lock.withLock { frozen(resumeGapMs) && bootMs() - lastSentBoot >= WAITING_MS }) return@withContext
                postOrGone(friend) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.END, closing = line) }
            }
        } finally {
            beat?.cancel()
            // Only after its posts, so no member waits for a file (b2 council r7, P1); with none sent too (r8, Q1).
            withTimeoutOrNull(FILE_STOP_MS) { sends.joinAll() }
        }
    }

    /**
     * A member steps out ([why]: their own Pause, or Listen on my own and Play just for me): the host is told, and the
     * Rejoin bar shows. The host's own Pause makes it away (on a handed-over timeline its own music too), and the members
     * are told; the Camp plays on. Their own music stays their own through its Pause and Play: only Rejoin brings them back.
     * False when this phone is in no Camp it can step out of (joining, or the Camp ended meanwhile).
     */
    suspend fun stepOut(why: StepOut): Boolean {
        gapCheck()
        val (campId, told) = lock.withLock {
            val v = _view.value
            val hosting = v.phase == CampPhase.HOSTING && (why == StepOut.PAUSED || !v.ownQueue)
            if (!hosting && v.phase != CampPhase.LISTENING && v.phase != CampPhase.STEPPED_OUT || hosting && handing != null) return false
            _view.update { it.copy(phase = if (hosting) it.phase else CampPhase.STEPPED_OUT, away = if (it.away == StepOut.OWN) StepOut.OWN else why) }
            // The host's own music is its latest pick: a car pick still reading loses its token.
            if (hosting && why == StepOut.OWN) {
                picking?.cancel()
                picks++
            }
            if (v.away != null) return true
            if (hosting) awayFrom = v.state?.let { state -> line?.let { line -> serverNow()?.let { line.at(it, state).wire(null) } } ?: state }
            // A host held by its gate after a freeze steps out here alone (F-26).
            v.campId!! to when {
                !hosting -> listOf(v.hostId!!)
                gate?.holds == true -> emptyList()
                else -> joined.map { it.friendId }
            }
        }
        told.forEach { friend -> link.post(friend) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.STEP_OUT) } }
        return true
    }

    /**
     * Back in the Camp, live: a member's player follows the timeline again, and the host is told. A host's own queue goes
     * to the Camp's place (paused with it, when it is paused for everyone), and the members are told.
     */
    suspend fun rejoin() {
        player?.asked()
        back()
    }

    private suspend fun back() {
        gapCheck()
        val (campId, told, place) = lock.withLock {
            val v = _view.value
            val hosting = v.phase == CampPhase.HOSTING
            if (if (hosting) v.away == null || handing != null else v.phase != CampPhase.STEPPED_OUT) return
            _view.update { it.copy(phase = if (hosting) it.phase else CampPhase.LISTENING, away = null) }
            rejoinedAt = nowMs()
            // The timeline's song now, as far into the host's queue as it was when the host went away; past it, the host's
            // player follows the timeline from now on.
            val now = v.state?.takeIf { hosting && v.ownQueue }?.let { state -> serverNow()?.let { campPlace(state, it) } }
            val ahead = now?.let { place -> awayFrom?.let { listOfNotNull(it.hash) + it.next.map { song -> song.hash } }.orEmpty().indexOf(place.hash) }
            val pausedOn = awayFrom?.hash
            awayFrom = null
            if (ahead == -1) _view.update { it.copy(ownQueue = false) }
            // A host held by its gate after a freeze is back here alone (F-26).
            Triple(
                v.campId!!,
                when {
                    !hosting -> listOf(v.hostId!!)
                    gate?.holds == true -> emptyList()
                    else -> joined.map { it.friendId }
                },
                now?.let { place -> ahead?.takeIf { it >= 0 }?.let { Triple(it, place, pausedOn) } },
            )
        }
        place?.let { (ahead, now, pausedOn) ->
            player?.jump(ahead, now.positionMs, now.hash, pausedOn)
            if (pausedAll) player?.control(CampAction.PAUSE, null)
        }
        told.forEach { friend -> link.post(friend) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.REJOIN) } }
        // The player goes to the timeline's place, no place of its own: while it waits for that place's data, the timeline.
        changed(player = false)
    }

    /**
     * This phone's cue [code], one of [Messages.CAMP_CUES], in the Camp it hosts or listens to while [campSocial] (4.5): it
     * shows here at once ([moments]) and rides the reactions' sends. False for another, out of a Camp, or past its limits.
     */
    suspend fun cue(code: String): Boolean = code != DRINK && code != BACK && sendCue(code)

    /** This member grabs a drink ([on]) or is back (4.5, social): its cue, and its next HERE says so. False within a toggle's wait. */
    suspend fun drink(on: Boolean): Boolean {
        val social = campSocial(_view.value, link.huddle())
        lock.withLock {
            val v = _view.value
            if (!social || v.phase != CampPhase.LISTENING && v.phase != CampPhase.STEPPED_OUT || on == drinking || nowMs() - drankAt < DRINK_MS) return false
            drinking = on
            drankAt = nowMs()
        }
        sendCue(if (on) DRINK else BACK)
        return true
    }

    /**
     * This phone's cue [code] (4.5): its moment here at once ([moments]), then on to the others with the reactions
     * ([sendReactions]). False out of a Camp with its social side ([campSocial]), before the server's clock, or past its limits.
     */
    private suspend fun sendCue(code: String): Boolean {
        if (code !in Messages.CAMP_CUES) return false
        val huddle = link.huddle()
        val moment = lock.withLock {
            val v = _view.value
            if (v.phase !in LIVE || v.phase == CampPhase.JOINING || !campSocial(v, huddle) || handing != null) return false
            val serverNow = serverNow() ?: return false
            if (!cueRoom(code, huddle.self, serverNow, serverNow)) return false
            val cue = CampCue(HuddleCrypto.encode(ByteArray(ID_BYTES).also(random::nextBytes)), code, serverNow, huddle.self)
            firstSeen(cue.id)
            ride(emptyList(), listOf(cue))
            momentOf(v, cue, serverNow)
        }
        _moments.tryEmit(moment)
        sendReactions()
        return true
    }

    /**
     * A member who may not add suggests [song] to a host on 4.5 (social): an ADD that asks, answered in its state. How it
     * went ([CampSuggested]): held by the wait (one waiting, or within the wait after an answer), or not sent.
     */
    suspend fun suggest(song: SongRef): CampSuggested {
        val v = _view.value
        val player = player ?: return CampSuggested.NOT_SENT
        val state = v.state ?: return CampSuggested.NOT_SENT
        val host = v.hostId ?: return CampSuggested.NOT_SENT
        if (v.phase != CampPhase.LISTENING && v.phase != CampPhase.STEPPED_OUT) return CampSuggested.NOT_SENT
        val huddle = link.huddle()
        if (!campSocial(v, huddle) || state.membersAdd || campControls(state, huddle.self)) return CampSuggested.NOT_SENT
        val camp = player.campSong(song) ?: return CampSuggested.NOT_SENT
        val hold = "" to nowMs()
        val gen = lock.withLock {
            // The song's read may outlast a host or Camp change: its ADD would go to one no longer this phone's host.
            val now = _view.value
            if (now.hostId != host || now.campId != v.campId || (now.phase != CampPhase.LISTENING && now.phase != CampPhase.STEPPED_OUT)) return CampSuggested.NOT_SENT
            if (suggesting != null || nowMs() - suggestAnsweredAt < SUGGEST_WAIT_MS) return CampSuggested.WAIT
            mine[camp.hash] = song
            // Held from now, so a second one never goes while this one is on its way.
            suggesting = hold
            generation
        }
        try {
            var sentId: String? = null
            val answer = link.post(host) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.ADD, song = camp.song, hash = camp.hash, favourite = camp.favourite, suggest = true).also { sentId = id } }
            // Only one the server took waits for its answer, as a tap's; any other may go again.
            val sent = answer == PostAnswer.POSTED || answer == PostAnswer.WAKE_GONE
            // A new host or Camp on the way let this hold go, and a newer one may be held now: that one stays.
            val kept = lock.withLock { (suggesting === hold && generation == gen).also { if (it) suggesting = sentId?.takeIf { sent }?.let { id -> id to nowMs() } } }
            return if (kept && sent) CampSuggested.SENT else CampSuggested.NOT_SENT
        } finally {
            // Called off on its way (its sheet closed): the hold goes with it, not 10 min later.
            withContext(NonCancellable) { lock.withLock { if (suggesting === hold) suggesting = null } }
        }
    }

    /** The host's answer to the first suggestion listed ([CampView.suggestions]): Add puts the song in as a member's ADD does, or Not now. */
    suspend fun answerSuggestion(add: Boolean) {
        val friends = link.huddle().friends
        val (suggestion, friend) = lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING) return
            val suggestion = v.suggestions.firstOrNull() ?: return
            _view.update { it.copy(suggestions = it.suggestions.drop(1)) }
            suggestAnswers[suggestion.friendId] = CampSuggestAnswer(suggestion.id, add) to nowMs()
            // Only one still in the Camp: Add for one gone would ask them for the song (NEED).
            suggestion to friends.firstOrNull { friend -> friend.id == suggestion.friendId && joined.any { it.friendId == friend.id } }
        }
        if (add && friend != null) added(friend, listOf(suggestion.song), suggestion.name)
        sendState()
    }

    /**
     * A member asks its host on 4.6 to invite [friendIds] (F1, [campBrings]): one BRING each, up to five acked asks a
     * Camp and the room left in it. Each counts once the host acks it ([CampView.brought]); one lost costs nothing.
     */
    suspend fun bring(friendIds: List<String>) {
        gapCheck()
        val v = _view.value
        val host = v.hostId ?: return
        val huddle = link.huddle()
        if (!campBrings(v, huddle)) return
        val members = v.state?.members.orEmpty().mapNotNullTo(HashSet()) { it.self }
        huddle.friends.filter { it.id in friendIds && it.id != host && it.level >= Messages.CAMP_LEVEL && it.self != null && it.self !in members && it.self !in v.brought }
            .take(campBringRoom(v)).forEach { friend -> link.post(host) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.BRING, who = friend.self) } }
    }

    /**
     * The host's answer to a member's ask to invite [friendId] ([CampView.brings], F1): Invite sends the host's own invite
     * ([invite]) while there is room, and none to one invited or in the Camp by then. False when nothing went: no longer
     * hosting, the ask gone, a Camp full by then or the invite not sent.
     */
    suspend fun answerBring(friendId: String, yes: Boolean): Boolean {
        val room = lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING || v.brings.none { it.friendId == friendId }) return false
            _view.update { it.copy(brings = it.brings.filterNot { bring -> bring.friendId == friendId }) }
            if (!yes || friendId in invited || friendId in opened || friendId in knockUntil || joined.any { it.friendId == friendId }) return true
            joined.size < Messages.CAMP_MEMBERS_MAX
        }
        return room && invite(friendId)
    }

    /**
     * This member asks the member [self] to be friends (F2, design 3.1) when its row offers Add friend ([campMeet]): the
     * request is made ([CampLink.requestFriend]) and goes to the host, again with a new id while no ack came in
     * [ASK_HEARD_MS], [ASK_TRIES] sends in all ([tick]). Its row reads Requested from the tap ([CampView.adding]); it runs
     * on the Camp's scope, so a caller that goes (a turned screen) leaves no request unasked. False when it could not:
     * nothing to ask, [REQUESTS_MAX] open ([CampSaid.RequestsFull]), or no answer ([CampSaid.NoAnswer]).
     */
    suspend fun addFriend(self: String): Boolean = scope.async {
        gapCheck()
        val v = _view.value
        val member = v.state?.members?.firstOrNull { it.self == self } ?: return@async false
        val campId = v.campId ?: return@async false
        if (campMeet(v, link.huddle(), member) != MeetState.ADD || self in _view.getAndUpdate { it.copy(adding = it.adding + self) }.adding) return@async false
        try {
            val made = link.requestFriend(self, campId)
            if (made !is Invited.Link) {
                when (made) {
                    Invited.Full -> _said.tryEmit(CampSaid.RequestsFull)
                    Invited.NoAnswer -> _said.tryEmit(CampSaid.NoAnswer)
                    else -> Unit
                }
                return@async false
            }
            val host = lock.withLock {
                val now = _view.value
                now.hostId?.takeIf { now.campId == campId && now.phase in MEMBER }?.also { asks[self] = MeetAsk(made.text, 1, nowMs()) }
            }
            // Its stay ended while the request was made, after R-LIFE ended the others: taken back now.
            if (host == null) {
                link.cancelRequest(self)
                return@async false
            }
            link.post(host) { id, at -> Message.CampSignal(id, at, campId, CampSignalType.MEET_ASK, who = self, code = made.text) }
            // Theirs, kept while they were stopped: R-CROSS weighs it now (design 1.5 rule Y lifted the stop).
            lock.withLock { stopped.remove(self) }?.let { met(it) }
            true
        } finally {
            _view.update { it.copy(adding = it.adding - self) }
        }
    }.await()

    /**
     * The member [self]'s friend request accepted (F2, design 3.1 step 5), as a Camp join: friends ([CampSaid.Friends]),
     * or gone and why: taken, its member left the Camp, or it ended; a friend already says nothing. With no answer it
     * stays, its code with it, for another tap ([CampSaid.NoAnswer]).
     */
    suspend fun acceptRequest(self: String) {
        val meet = _view.value.meets.firstOrNull { it.self == self && !it.held } ?: return
        val answer = link.accept(meet.code)
        if (answer == Accepted.NoAnswer || answer == Accepted.NoName) {
            _said.tryEmit(CampSaid.NoAnswer)
            return
        }
        _view.update { v -> v.copy(meets = v.meets.filterNot { it.self == self && it.code == meet.code }) }
        when (answer) {
            is Accepted.Joined -> _said.tryEmit(CampSaid.Friends(meet.name))
            is Accepted.Already -> Unit
            Accepted.Taken, Accepted.Used -> _said.tryEmit(CampSaid.RequestTaken)
            else -> _said.tryEmit(if (_view.value.state?.members.orEmpty().any { it.self == self }) CampSaid.RequestEnded else CampSaid.RequestLeft(meet.name))
        }
    }

    /** The member [self]'s friend request put away (Decline, or its sheet swiped away): nothing goes, and its row's Accept opens it again. */
    fun declineRequest(self: String) = _view.update { v -> v.copy(meets = v.meets.map { if (it.self == self) it.copy(declined = true) else it }) }

    /**
     * Stop requests from the member [self] (F2, design 3.6): on this phone's stop list, their request gone and later ones
     * dropped ([CampSaid.RequestsStopped]); [on] false is its Undo, which takes them off and brings no request back.
     */
    suspend fun stopRequests(self: String, on: Boolean): Boolean {
        val name = _view.value.meets.firstOrNull { it.self == self }?.name
        if (!link.stopRequests(self, on)) return false
        if (on) {
            _view.update { v -> v.copy(meets = v.meets.filterNot { it.self == self }) }
            name?.let { _said.tryEmit(CampSaid.RequestsStopped(self, it)) }
        }
        return true
    }

    /** A member asks the host to skip the song playing. False when it could not (not in a Camp, or not sent). */
    suspend fun askSkip(): Boolean {
        val v = _view.value
        if (v.phase != CampPhase.LISTENING && v.phase != CampPhase.STEPPED_OUT) return false
        val state = v.state ?: return false
        val host = v.hostId ?: return false
        // Once a song to a host on 4.5, which counts the asks (design 2.5), with the cue Skip?.
        val social = campSocial(v, link.huddle())
        val song = serverNow()?.let { now -> state.face(now) to campPlace(state, now)?.hash }
        if (social && !lock.withLock { (song != skipAskedFor).also { if (it) skipAskedFor = song } }) return false
        val asked = link.post(host) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.ASK_SKIP, seq = state.seq) } != null
        if (social && !asked) lock.withLock { skipAskedFor = null }
        if (social && asked) sendCue(SKIP)
        return asked
    }

    /**
     * The host's answer to a member asking to skip: Skip moves on, Keep does not; once another song plays, Skip does nothing.
     * On the Timeline it is the host's Skip from the start the member saw, which the Timeline finds stale or a duplicate (18.11).
     */
    suspend fun answerSkip(skip: Boolean) {
        val (from, asker) = lock.withLock {
            val v = _view.value
            if (v.asking == null && v.skipAsks.isEmpty()) return
            _view.update { it.copy(asking = null, skipAsks = emptyList()) }
            skipping = emptyList()
            // Who moved names the newest to ask, as a member still in the Camp.
            val newest = v.skipAsks.lastOrNull() ?: v.asking
            (if (v.skipAsks.isEmpty()) asked else skipFrom) to joined.firstOrNull { it.friendId == newest?.friendId }?.self
        }
        if (!skip) return
        player?.asked()
        apply(CampAction.NEXT, null, asker) { line, now -> from?.let { hostTap(line, now).let { (by, a) -> Timeline.Command.Skip(by, a, it) } } }
    }

    /**
     * This phone's [emoji], one of [Messages.CAMP_REACTIONS], in the Camp it hosts or listens to: it floats here at once
     * ([reactions]) and goes on to the others ([sendReactions]). False for another, out of a Camp, before the server's clock,
     * or past [REACT_TAPS] a second.
     */
    suspend fun react(emoji: String): Boolean {
        if (emoji !in Messages.CAMP_REACTIONS && emoji !in Messages.CAMP_HEARTS) return false
        val huddle = link.huddle()
        val self = huddle.self
        val reaction = lock.withLock {
            if (_view.value.phase !in LIVE || _view.value.phase == CampPhase.JOINING || handing != null) return false
            if (emoji in Messages.CAMP_HEARTS && !campSocial(_view.value, huddle)) return false
            val at = serverNow() ?: return false
            if (!taps.take(nowMs())) return false
            CampReaction(HuddleCrypto.encode(ByteArray(ID_BYTES).also(random::nextBytes)), emoji, at, self).also { reaction ->
                firstSeen(reaction.id)
                ride(listOf(reaction))
            }
        }
        _reactions.tryEmit(reaction)
        sendReactions()
        return true
    }

    /**
     * The host's music picked in the car or by voice (5.3): [songs], the first [Messages.CAMP_ADD_MAX], play now for everyone,
     * the first once read, the songs after it as Add to Camp adds them. False when it cannot, the first unread among them.
     */
    suspend fun playNow(songs: List<SongRef>): Boolean {
        val player = player ?: return false
        val picked = songs.distinctBy { it.path }.take(Messages.CAMP_ADD_MAX)
        val ref = picked.firstOrNull() ?: return false
        // The latest pick wins: the songs still to follow an earlier one are let go now, not once this one is read. Its token
        // is taken with the check that this phone hosts, so no End, new start or step out comes between them.
        val pick = lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING || v.ownQueue || v.away == StepOut.OWN) return false
            picking?.cancel()
            ++picks
        }
        player.asked()
        val self = link.huddle().self
        // A pick that lost its token (camp-timeline/car-pick-design.md) acts nowhere: true, the car leaves the player as it is.
        // An unreadable first song of the latest pick plays here.
        val song = withTimeoutOrNull(HASH_STUCK_MS) { player.campSong(ref) }?.copy(by = self) ?: return lock.withLock { pick != picks }
        fold { line, now ->
            if (pick != picks) return@fold null
            _view.update { view -> view.copy(copies = mapOf(song.hash to ref) + view.copies, lookedUp = view.lookedUp + song.hash) }
            hostTap(line, now).let { (by, a) -> Timeline.Command.PlayNow(by, a, listOf(Timeline.Entry(0, song.song, song.hash, song.by, song.favourite))) }
        }
        lock.withLock {
            if (pick != picks) return true
            // A full Camp takes no new song (18.13): it plays here instead.
            if (line?.let { line -> line.entries.firstOrNull { it.id == line.named?.entryId }?.hash } != song.hash) return false
            // It plays at once; the songs after it follow as they are read, each within HASH_STUCK_MS as the hasher reads, unless
            // another pick or the Camp's end comes first.
            picking = scope.launch {
                val found = picked.drop(1).mapNotNull { ref -> withTimeoutOrNull(HASH_STUCK_MS) { player.campSong(ref) }?.let { it.copy(by = self) to ref } }
                if (found.isEmpty()) return@launch
                // As insert does, under the pick's token.
                fold { _, _ ->
                    if (pick != picks) return@fold null
                    _view.update { view -> view.copy(copies = found.associate { (song, ref) -> song.hash to ref } + view.copies, lookedUp = view.lookedUp + found.map { it.first.hash }) }
                    Timeline.Command.Add(found.map { (song) -> Timeline.Entry(0, song.song, song.hash, song.by, song.favourite) }, next = true)
                }
            }
        }
        return true
    }

    /**
     * Add to Camp: [songs], the first [Messages.CAMP_ADD_MAX] of them, go after the song playing and earlier additions, in
     * their order. The host adds them in one step; a member asks the host, when it lets members add (or the member
     * controls): one song in an ADD as before, several in one ADD while [campAddsMany] (ma1). A one-song add carries its
     * [dedication] (4.5, social). False when it cannot. In a Camp that ran out the song added starts it, so it asks for the
     * sound as a Play does.
     */
    suspend fun add(songs: List<SongRef>, dedication: CampDedication? = null): Boolean {
        val dedicated = dedication?.copy(note = Messages.campNote(dedication.note))
        val v = _view.value
        val player = player ?: return false
        val adding = songs.distinctBy { it.path }.take(Messages.CAMP_ADD_MAX)
        val huddle = link.huddle()
        // One song's, to one in the Camp, while none of this phone's dedicated songs is still to come (design 2.3).
        val host = if (v.phase == CampPhase.HOSTING) huddle.self else huddle.friends.firstOrNull { it.id == v.hostId }?.self
        if (dedicated != null && (adding.size != 1 || !campSocial(v, huddle) || !lock.withLock { mayDedicate(huddle.self, dedicated.to, host) })) return false
        if (v.phase == CampPhase.HOSTING) {
            if (adding.isEmpty()) return false
            if (ownLeads()) {
                // Its own queue names who added a song and its dedication by the song ([CampView.addedBy]).
                if (dedicated != null) player.campSong(adding.single())?.let { song -> _view.update { view -> view.copy(addedBy = view.addedBy + listOf(song.hash, adding.single().path).associateWith { song.copy(by = huddle.self, dedication = dedicated) }) } }
                player.playNext(adding, ranOut())
                changed()
                return true
            }
            val self = huddle.self
            val found = adding.mapNotNull { ref -> player.campSong(ref)?.let { it.copy(by = self, dedication = dedicated) to ref } }
            if (found.isEmpty()) return false
            // Its own files, as at its start (5.5): played and kept at End, the matcher never asked.
            _view.update { view -> view.copy(copies = found.associate { (song, ref) -> song.hash to ref } + view.copies, lookedUp = view.lookedUp + found.map { it.first.hash }) }
            if (ranOutAt()) player.asked()
            return insert(found.map { it.first })
        }
        val state = v.state ?: return false
        if (v.phase != CampPhase.LISTENING && v.phase != CampPhase.STEPPED_OUT) return false
        if (!state.membersAdd && !campControls(state, huddle.self)) return false
        if (adding.size > 1 && !campAddsMany(v, huddle)) return false
        // Two files of the same audio are one song to the host.
        val added = adding.mapNotNull { song -> player.campSong(song)?.let { song to it.copy(dedication = dedicated) } }.distinctBy { it.second.hash }
        if (added.isEmpty()) return false
        if (serverNow()?.let { campPlace(state, it) == null } == true) player.asked()
        val named = huddle.self.takeIf { self -> state.members.any { it.self == self } }
        val songs = added.map { it.second.copy(by = named) }
        // Waiting from before it goes: the host's state with them may come before its answer.
        val going = songs.map { it to nowMs() }
        var older = emptyList<Pair<CampSong, Long>>()
        var olderGone = emptyList<CampSong>()
        lock.withLock {
            added.forEach { (song, camp) -> mine[camp.hash] = song }
            // Added again, the same song with the same dedication waits once: a new host gets one.
            older = unplaced.filter { (song, _) -> songs.any { it.hash == song.hash && it.dedication == song.dedication } }
            olderGone = letGo.filter { song -> songs.any { it.hash == song.hash && it.dedication == song.dedication } }
            unplaced.removeAll(older)
            letGo.removeAll(olderGone)
            unplaced += going
        }
        val sent = sendAdd(v.hostId ?: return false, v.campId, songs)
        // These very songs, let go meanwhile or not (one a new host's list did not name is a copy by then, and stays); the
        // same song added again on its way stays. The rows they replaced wait again.
        if (!sent) lock.withLock {
            unplaced.removeAll { (song, _) -> songs.any { it === song } }
            letGo.removeAll { song -> songs.any { it === song } }
            unplaced += older
            letGo += olderGone
        }
        return sent
    }

    /** A member's [songs] to its [host] in one ADD: one song as a KJB before 4.3 reads it, more only to one on 4.3 ([campAddsMany]). False when not sent. */
    private suspend fun sendAdd(host: String, campId: String?, songs: List<CampSong>): Boolean {
        val one = songs.singleOrNull()
        return link.post(host) { id, at ->
            if (one != null) {
                Message.CampSignal(id, at, campId, CampSignalType.ADD, song = one.song, hash = one.hash, favourite = one.favourite, dedication = one.dedication)
            } else {
                // Whose they are is this phone's own note ([unplaced]).
                Message.CampSignal(id, at, campId, CampSignalType.ADD, songs = songs.map { it.copy(by = null) })
            }
        } != null
    }

    /**
     * A tap on a song of the Camp queue (pk1, [campQueueTaps]): its next song of [hash] with [nth] more of it after it (the
     * same song may come twice) plays now, for everyone. The host's plays at once ([picked]); a member's goes to the host
     * and shows (and plays) at once as the host will make it ([guess]). False when it cannot, was not sent, or within
     * [PICK_GAP_MS] of the last one that went: a double tap's second would find another copy of a song queued twice.
     */
    suspend fun pick(hash: String, nth: Int): Boolean {
        val v = _view.value
        if (!campQueueTaps(v, link.huddle())) return false
        val last = lock.withLock { pickedAt.takeIf { nowMs() - it >= PICK_GAP_MS }?.also { pickedAt = nowMs() } } ?: return false
        player?.asked()
        // The song's entry for a Timeline host (tl2a); its hash and copy for a host on its own queue.
        val entry = v.state?.next?.entry(hash, nth)
        val done = if (v.phase == CampPhase.HOSTING) picked(hash, nth) { line, now -> entry?.let { id -> hostTap(line, now).let { (by, a) -> Timeline.Command.Pick(by, a, id) } } } else ask(v, { now -> now.next.nth(hash, nth)?.let { now.playingNext(it) } }) { id, at, t, a -> Message.CampSignal(id, at, v.campId, CampSignalType.PICK, hash = hash, nth = nth, t = t, a = a, entry = entry) }
        // None went: a tap again goes at once.
        if (!done) lock.withLock { pickedAt = last }
        return done
    }

    /**
     * The host's tap on its Camp queue's song of entry [entryId], a row after the song playing (tl3): it plays now for everyone,
     * held till read when not read yet; answered STALE once that song came to play or passed. False off a Timeline host, or
     * within [PICK_GAP_MS] of the last one that went.
     */
    suspend fun pick(entryId: Long): Boolean {
        val last = lock.withLock { pickedAt.takeIf { nowMs() - it >= PICK_GAP_MS }?.also { pickedAt = nowMs() } } ?: return false
        if (_view.value.phase == CampPhase.HOSTING) player?.asked()
        val done = fold { line, serverNow -> hostTap(line, serverNow).let { (by, a) -> if (line.shows(entryId, now = false, serverNow)) Timeline.Command.Pick(by, a, entryId) else stale(by) } }
        if (!done) lock.withLock { pickedAt = last }
        return done
    }

    /**
     * The host takes its Camp queue's song of entry [entryId] out (tl3), from the start its face shows: the song playing on the
     * row it showed [now] playing, else one after it; answered STALE once it is not. False off a Timeline host.
     */
    suspend fun remove(entryId: Long, now: Boolean): Boolean = fold { line, serverNow -> hostTap(line, serverNow).let { (by, a) -> if (line.shows(entryId, now, serverNow)) Timeline.Command.Remove(by, a, entryId, _view.value.state?.face(serverNow)) else stale(by) } }

    /**
     * The host moves its Camp queue's song of entry [entryId] before entry [beforeId], last for null (tl3), both after the song
     * playing; answered STALE once either is not. False off a Timeline host.
     */
    suspend fun move(entryId: Long, beforeId: Long?): Boolean = fold { line, serverNow -> if (line.shows(entryId, now = false, serverNow) && beforeId?.let { line.shows(it, now = false, serverNow) } != false) Timeline.Command.Move(entryId, beforeId) else stale(hostTap(line, serverNow).first) }

    /**
     * A control on the Camp's player: the host's own, at once; a member's goes to the host while it may control
     * ([campControls]), and shows (and plays) at once as the host will make it ([guess]).
     */
    suspend fun control(action: CampAction, positionMs: Long? = null) {
        val v = _view.value
        val hosting = v.phase == CampPhase.HOSTING
        if (!hosting && (v.phase != CampPhase.LISTENING && v.phase != CampPhase.STEPPED_OUT || !campControls(v.state, link.huddle().self))) return
        // Its face (17.1, 18.21 item 6): the entry its screen shows, a guess too, in the start the state names run forward,
        // at its place; past the last song, that song at its end. The host's own taps on its Timeline carry it too.
        val shown = v.state
        val serverNow = serverNow()
        val place = serverNow?.let { now -> shown?.let { campPlace(it, now) } }
        val face = serverNow?.let { shown?.face(it) }
        val p = positionMs.takeIf { action == CampAction.SEEK } ?: place?.positionMs ?: shown?.let { (listOfNotNull(it.song) + it.next.map(CampSong::song)).lastOrNull()?.durationMs }
        if (action != CampAction.PAUSE) player?.asked()
        if (hosting) return apply(action, positionMs) { line, now -> hostTap(line, now).let { (by, a) -> Timeline.Command.Tap(by, a, action, shown?.seq ?: 0, face, p ?: 0) } }
        // A Previous within a song's first [PREVIOUS_RESTARTS_MS] goes to a song this phone does not know: none to show.
        ask(v, { now ->
            when (action) {
                CampAction.PLAY -> now.copy(playing = true)
                CampAction.PAUSE -> now.copy(playing = false)
                CampAction.NEXT -> now.playingNext(0)
                CampAction.PREVIOUS -> now.takeIf { it.positionMs > PREVIOUS_RESTARTS_MS }?.copy(positionMs = 0)
                CampAction.SEEK -> positionMs?.let { now.copy(positionMs = it) }
            }
        }) { id, at, t, a -> Message.CampSignal(id, at, v.campId, CampSignalType.CONTROL, action = action, positionMs = p, seq = shown?.seq, t = t, a = a, face = face) }
    }

    /**
     * A member's control or pick ([make], with its tap `t` and the tap before it still unanswered, `a`) goes to the host of
     * [v], shown at once as [change] makes the timeline now ([guess]); not sent, this guess (never a newer one) goes. Each
     * goes after the one before it got there, so the host folds them in their order (18.2). False when it was not sent.
     */
    private suspend fun ask(v: CampView, change: (Message.CampState) -> Message.CampState?, make: (id: String, at: Long, t: Long, a: Long?) -> Message): Boolean {
        val host = v.hostId ?: return false
        val gone = CompletableDeferred<Unit>()
        val (t, a, ahead) = lock.withLock {
            tapped = maxOf(tapped + 1, serverNow() ?: 0)
            waitingA = waitingT
            waitingT = tapped
            Triple(tapped, waitingA, tapPosted).also { tapPosted = gone }
        }
        val guessed = guess(change)
        val answer = try {
            ahead.await()
            link.post(host) { id, at -> make(id, at, t, a) }
        } finally {
            gone.complete(Unit)
        }
        val sent = answer == PostAnswer.POSTED || answer == PostAnswer.WAKE_GONE
        lock.withLock {
            // Not sent, nothing waits on it; the guess goes now. Sent, its answer takes the host's own time from now, not from the tap (cs1 item 6).
            if (!sent && waitingT == t) waitingT = a
            if (guessed != null && guessedAt == guessed && real != null) if (sent) awaitAnswer() else rollBack()
        }
        return sent
    }

    /**
     * The Camp's view shows a member's control or pick at once (4.3, E; pk1): the timeline as the host will make it
     * ([change] of it now), keeping the host's seq so its next state is taken. One it cannot show (none from [change]): a
     * guess showing goes. The next real state the host sent after it ([heard]) takes over; none in [GUESS_MS] (refused or
     * lost), the real one shows again, through the usual short fade. When it was made (server's clock), null for none.
     */
    private suspend fun guess(change: (Message.CampState) -> Message.CampState?): Long? = lock.withLock {
        val v = _view.value
        // Hosting now (a hand-over came first), or out of the Camp: nothing to guess.
        if (v.phase != CampPhase.LISTENING && v.phase != CampPhase.STEPPED_OUT) return@withLock null
        val shown = v.state ?: return@withLock null
        val serverNow = serverNow() ?: return@withLock null
        // A guess standing ([shown]) goes on from where it stands.
        val now = (if (shown.startMs == STANDS) shown.copy(serverMs = serverNow, startMs = null) else shown.rebased(serverNow)).takeIf { it.song != null } ?: return@withLock null
        val guess = change(now)
        if (guess == null) {
            rollBack()
            return@withLock null
        }
        if (real == null) real = shown
        guessedAt = serverNow
        _view.update { it.copy(state = guess.copy(seq = shown.seq)) }
        // Its wait for an answer starts once it got to the server ([ask]), however long the post takes; one for a guess
        // before goes.
        guessing?.cancel()
        guessing = null
        serverNow
    }

    /**
     * The guess showing rolls back after [GUESS_MS] unless the host's answer comes first ([shown]); a Timeline host's, after
     * [HASH_STUCK_MS] more, as its tap may wait that long held (17.3), and then the tap is given up. Under [lock].
     */
    private fun awaitAnswer() {
        guessing?.cancel()
        guessing = scope.launch {
            delay(if (real?.rev != null) HASH_STUCK_MS + GUESS_MS else GUESS_MS)
            // Only the wait for the guess showing: one a newer guess cancelled as it left its delay rolls nothing back.
            lock.withLock {
                if (guessing == coroutineContext[Job]) {
                    rollBack()
                    waitingT = null
                }
            }
        }
    }

    /** A guess no state came for: the host's real state shows again, in one change, so the player never reads the guess. Under [lock]. */
    private fun rollBack() {
        guessing?.cancel()
        guessing = null
        val back = real ?: return
        _view.update { it.copy(state = back, real = null) }
    }

    /**
     * What a member shows for the host's [state] while a guess shows: the state, once it has the guess (same song, playing
     * or not, within [GUESS_NEAR_MS]) or the host sent it [GUESS_ANSWER_MS] after the guess (its answer, whatever it says);
     * else, an older state still on its way, the guess, with that state's seq. A Timeline host's by its answer ([waitingT]). Under [lock].
     */
    private fun shown(state: Message.CampState, guess: Message.CampState): Message.CampState {
        // A Timeline host's state answers by `k` (17.3, 18.22 item 2): the guess shows while its tap waits, standing once
        // held, and goes once answered.
        if (state.rev != null) {
            val tap = waitingT
            if (tap == null) {
                rollBack()
                return state
            }
            real = state
            val held = state.k?.let { it.outcome == Timeline.Outcome.HELD && it.t >= (waitingA ?: tap) } == true
            return guess.copy(seq = state.seq, control = state.control, membersAdd = state.membersAdd, autoSend = state.autoSend, membersKeep = state.membersKeep, members = state.members, join = state.join, reactions = state.reactions, membersInvite = state.membersInvite, startMs = if (held) STANDS else guess.startMs)
        }
        val serverNow = serverNow() ?: state.serverMs
        val (said, guessed) = campPlace(state, serverNow) to campPlace(guess, serverNow)
        val was = real?.let { campPlace(it, serverNow) }
        fun apart(a: CampPlace?, b: CampPlace?) = abs((a?.positionMs ?: 0) - (b?.positionMs ?: 0))
        // Nearer the guess than the state before it: a small seek's older state on its way is not its answer.
        val moved = real?.playing != state.playing || was?.hash != said?.hash || apart(said, guessed) < apart(said, was)
        val same = moved && state.playing == guess.playing && said?.hash == guessed?.hash && apart(said, guessed) <= GUESS_NEAR_MS
        // Sent before the host could have heard the control (a slow uplink, cs1 item 6): two of this phone's round trips to
        // the server and the host's coalescing at least.
        if (!same && state.serverMs < guessedAt + maxOf(GUESS_ANSWER_MS, 2 * (clock.rttMs ?: 0) + COALESCE_MS)) {
            real = state
            // The guess is of the timeline only: who is in the Camp and who controls it are the state's (cm1).
            return guess.copy(seq = state.seq, control = state.control, membersAdd = state.membersAdd, autoSend = state.autoSend, membersKeep = state.membersKeep, members = state.members, join = state.join, reactions = state.reactions, membersInvite = state.membersInvite)
        }
        rollBack()
        return state
    }

    /**
     * "Pause for everyone": the timeline stops at its place (a member's goes to the host while everyone controls). None on a
     * host's Timeline, which always plays on (18.14).
     */
    suspend fun pauseForEveryone() {
        if (_view.value.phase != CampPhase.HOSTING) return control(CampAction.PAUSE)
        if (!_view.value.ownQueue || _view.value.handing) return
        val own = lock.withLock {
            pausedAll = true
            _view.value.ownQueue && _view.value.away == null
        }
        if (own) player?.control(CampAction.PAUSE, null)
        // Stopped where it is, no move: while the player waits for its song's data, at the timeline's place.
        changed(player = false)
    }

    /**
     * Back from a freeze (state table F-26), from the platform on its way back to the front or to play: the gap check, its
     * clocks' baseline moved on so the next tick does not count the same freeze again, and a gate closed if none is. Again
     * with no new gap while its gate is closed, nothing more.
     */
    suspend fun resumed() = gapCheck(thawed = true)

    /**
     * KJB goes to sleep in a live Camp (state table F-10): the live link is let go though the Camp goes on, so the server
     * wakes this phone meanwhile. Only [resumed] holds it again: a push that wakes KJB leaves it let go. Back once the link
     * is let go, that of a Camp just over too.
     */
    suspend fun rest() {
        lock.withLock { hold.also { hold = null } }?.cancelAndJoin()
    }

    /** Either clock moved [gap] past a tick's wait since the gap check's baseline, as [gapCheck] reads them (F-26). Under [lock]. */
    private fun frozen(gap: Long): Boolean = nowMs() - checkedTicks - TICK_MS >= gap || bootMs() - checkedBoot >= gap

    /**
     * F-26's gap check, each second and first on every tick and send path while live, and [resumed]'s ([thawed]): either clock moved
     * [resumeGapMs] past a tick's wait since the last check, so this process was frozen. Frozen with the phone awake,
     * [lastHeard] moves on by the time frozen, so a member's quiet counts only the time it ran; a gap on the clock since boot
     * alone (a doze) moves no timer. Then the socket from before the freeze is dropped, and the gate closed with its own
     * sync, again each [GATE_RETRY_MS] and at once on a network change till one answers. A freeze while a gate is still
     * closed replaces it, so only the newest gate's own sync opens it. A host's gate holds its sends only once its last send
     * is [WAITING_MS] old; younger, no member can have taken over yet. One that holds after a freeze sets [CampView.thawing],
     * and one of a Camp being handed over.
     * Also first as a state ([heard]) or a HAND_OVER comes and on an iPhone's Camp log's look ([watchCamp]).
     */
    internal suspend fun gapCheck(thawed: Boolean = false) {
        val gap = resumeGapMs ?: return
        lock.withLock {
            if (live == null) return
            val now = nowMs()
            val boot = bootMs()
            val frozen = now - checkedTicks - TICK_MS
            if (frozen >= gap) {
                lastHeard += frozen
                joinedAt += frozen
            }
            val moved = frozen >= gap || boot - checkedBoot >= gap
            checkedTicks = now
            checkedBoot = boot
            // Let go as KJB went to sleep ([rest]).
            if (thawed) hold = hold ?: link.hold()
            if (!moved && !(thawed && gate == null)) return
            dropSocket()
            val gate = Gate(boot, _view.value.phase != CampPhase.HOSTING || boot - lastSentBoot >= WAITING_MS).also { new ->
                // What the gate it replaces heard is dated by the server's clock all the same.
                this.gate?.let { old ->
                    new.newest = old.newest
                    new.handOver = old.handOver
                }
            }
            this.gate = gate
            // One it was handing over went to the other phone at once, however young its last send.
            if (moved && (gate.holds || handing != null)) _view.update { it.copy(thawing = true) }
            handing?.let {
                it.thawed = true
                it.synced = false
            }
            log("camp: back from a freeze")
            // In its job's context, so what its sync hands on is known as this gate's ([heard]).
            scope.launch(gate) {
                while (!link.sync()) {
                    withTimeoutOrNull(GATE_RETRY_MS) { gate.retry.receive() }
                    if (lock.withLock { this@Camp.gate !== gate }) return@launch
                }
                // Frozen while it was out, a newer gate is closed and this answer is not its own.
                gapCheck()
                // Answered, what it read handed over first. A held host ends here at GONE_MS ([end] tells no one while
                // held), else waits for a late invite ([tick]); a member dates the newest state by the server's clock.
                val handOver = lock.withLock {
                    if (this@Camp.gate !== gate) return@launch
                    val boot = bootMs()
                    val v = _view.value
                    if (v.phase == CampPhase.HOSTING) {
                        gate.answered = true
                        when {
                            handing != null -> {
                                handing?.synced = true
                                scope.launch { handed() }
                            }
                            !gate.holds -> this@Camp.gate = null
                            boot - lastSentBoot >= GONE_MS -> scope.launch { end() }
                            else -> gate.until = boot + WAITING_MS
                        }
                        return@launch
                    }
                    this@Camp.gate = null
                    gate.newest?.let(::heardAt)
                    // A joining phone waits its join out instead, back to the invite as with no freeze.
                    if (v.phase in MEMBER && v.phase != CampPhase.JOINING && boot - lastHeardBoot >= GONE_MS) {
                        stop()
                        files.ended()
                        _view.update { it.copy(phase = CampPhase.ENDED, waiting = false) }
                        log("camp: host gone while frozen")
                        return@launch
                    }
                    _view.update { it.copy(thawing = false) }
                    gate.handOver?.takeIf { (from, _) -> from == v.hostId && boot - lastHeardBoot < HAND_OVER_MS }
                }
                handOver?.let { (_, bye) -> takeOver(handedOver = true, bye = bye) }
            }
        }
    }

    /** The quiet clocks from the host's state of [serverMs], a time of the server's clock (F-26). Under [lock]. */
    private fun heardAt(serverMs: Long) {
        val age = serverNow()?.let { (it - serverMs).coerceAtLeast(0) } ?: return
        lastHeard = nowMs() - age
        lastHeardBoot = bootMs() - age
    }

    /** The phone moved to another network (HuddleGraph): while live, the clock is sampled afresh as at a join (ck1). */
    fun networkChanged() {
        scope.launch {
            lock.withLock {
                gate?.retry?.trySend(Unit)
                if (live == null) return@withLock
                resampling?.cancel()
                resampling = null
                sampling?.cancel()
                sampling = sampleClock()
            }
        }
    }

    /**
     * "Resume for everyone": the timeline starts again from its place, a [startLead] ahead, at one time on every phone as a
     * move does (ss1; fx3 item 3): this phone's own queue's player holds till then (CampPart's), or its timeline names it.
     */
    suspend fun resumeForEveryone() {
        if (_view.value.phase != CampPhase.HOSTING) return control(CampAction.PLAY)
        if (!_view.value.ownQueue || _view.value.handing) return
        val own = lock.withLock {
            pausedAll = false
            resample()
            val serverNow = serverNow()
            val paused = _view.value.state?.takeIf { !it.playing }
            if (serverNow != null && paused != null) _view.update { it.copy(state = paused.copy(playing = true, serverMs = serverNow, startMs = serverNow + COALESCE_MS + startLead())) }
            _view.value.ownQueue && _view.value.away == null
        }
        if (own) player?.control(CampAction.PLAY, null)
        changed(player = false)
    }

    /** The player paused, not for the Camp: a personal Pause ([stepOut]). One the Camp made (paused for everyone) is none. */
    suspend fun paused() {
        if (pausedAll || _view.value.state?.playing == false) return
        stepOut(StepOut.PAUSED)
    }

    /**
     * The player plays again: after a personal Pause, back in the Camp live ([rejoin]). The host's own queue, paused for
     * everyone, is paused again: only Resume for everyone starts the Camp.
     */
    suspend fun played() {
        val v = _view.value
        when {
            v.away == StepOut.PAUSED -> back()
            v.phase == CampPhase.HOSTING && v.ownQueue && pausedAll -> player?.control(CampAction.PAUSE, null)
        }
    }

    /**
     * A handed-over host's player, or a member's ([CampPhase.LISTENING], its HERE's "dl"), on its timeline's song of [hash],
     * decoded it [durationMs] long or ended it there: the timeline names it so from now, not as a library said, and each next
     * song as it comes on, so every phone, 4.2's too, moves on where this player does (cs2 item 1, section 7, 14.8; a host on
     * its own queue names it in its [CampNow.song], cs1 item 4, and its states name no entry for a member's).
     */
    suspend fun decoded(hash: String, durationMs: Long) {
        val v = _view.value
        val state = v.state ?: return
        val now = serverNow() ?: return
        val place = campPlace(state, now)
        if (place == null || place.hash != hash || place.song.durationMs == durationMs) return
        // An end this near the Timeline's only drifts, which the follower corrects (14.8).
        if (durationMs <= place.positionMs && place.song.durationMs > 0 && place.song.durationMs - durationMs <= EARLY_END_MS) return
        // A length on its Timeline (section 7, 14.8): one at or below the live place ends the song now.
        // Under the lock, the entry's song read again ([decodedLength]): one the timeline moved on to meanwhile keeps its own length.
        if (v.phase == CampPhase.HOSTING && !v.ownQueue) fold { line, at -> decodedLength(line, _view.value.state, at, hash, durationMs) }
        if (v.phase == CampPhase.LISTENING) state.face(now)?.let { lock.withLock { heardLength = Timeline.Command.Length(it.entryId, durationMs) } }
    }

    /**
     * The host's player moved (another song, a seek, the queue changed), or ([player] false) only its members, its rules,
     * or whether it plays: its state goes within [COALESCE_MS]; a change while one is on its way (its player still read)
     * goes in another right after it.
     */
    suspend fun changed(player: Boolean = true) {
        lock.withLock { change(player) }
    }

    /** [changed] under [lock]; a host's tap folded with none on its way goes [atOnce], its start no coalescing's later (sync441). */
    private fun change(player: Boolean, atOnce: Boolean = false) {
        if (_view.value.phase != CampPhase.HOSTING) return
        again = true
        if (player) {
            moved = true
            if (movedAt == null) movedAt = nowMs()
        }
        if (pending != null) return
        pending = scope.launch {
            val self = coroutineContext.job
            try {
                var wait = if (atOnce) 0 else COALESCE_MS
                do {
                    delay(wait)
                    wait = COALESCE_MS
                    val change = lock.withLock {
                        again = false
                        moved.also { moved = false }
                    }
                    sendState(change = change)
                } while (lock.withLock { again || run { pending = null; false } })
            } finally {
                // Ended by a throw (a read of the player cut short): the next change goes all the same (council round 4).
                withContext(NonCancellable) { lock.withLock { if (pending === self) pending = null } }
            }
        }
    }

    override suspend fun received(friend: Friend, message: Message) {
        if (message is Message.Share) cardCame(friend, message.card)
        when (message) {
            is Message.CampState -> heard(friend, message)
            is Message.CampSignal -> signal(friend, message)
            is Message.CampReact -> reacted(friend, message)
            // Only while live: after Leave or End the Camp's id stays, and a late card would download a song nothing plays.
            is Message.Share -> message.card.file?.takeIf { it.campId != null && it.campId == _view.value.campId && _view.value.phase in LIVE }?.let { file ->
                // A member's song kept as the host lets it (known from its first state) and it answered (its last answer till
                // then), else a temporary copy (fx14); a host keeps a member's song it lacks. Only on a disk with room: else
                // it streams (fx12), or on the iPhone ends as no room ([FilePhone.playsArriving]).
                val (v, began) = lock.withLock { _view.value to stay }
                val kept = v.phase == CampPhase.HOSTING || keepsSongs(v)
                val how = if (!files.room(file.size)) CampFetch.STREAM else if (kept) CampFetch.KEEP else CampFetch.TEMPORARY
                files.fetch(file, how) { keepOnce(file.hash, began) }
            }
            else -> Unit
        }
    }

    /** [CampFiles.keepHere], once in the stay [began]: a mark the question about another version took off stays off. */
    private suspend fun keepOnce(hash: String, began: Long) {
        if (lock.withLock { stay == began && hash in marked }) return
        if (files.keepHere(hash)) lock.withLock { if (stay == began) marked += hash }
    }

    private suspend fun keepsSongs(v: CampView): Boolean = v.state?.membersKeep == true && (v.keep ?: keeps())

    /** A member hears a state of its Camp: newer than the last, from its host or one it was handed to. */
    private suspend fun heard(friend: Friend, state: Message.CampState) {
        // One off the socket from before a freeze is dated by the server's clock, so the gate is closed first.
        gapCheck()
        val huddle = link.huddle()
        val own = huddle.self
        // A Camp this iPhone left, a live state of it still listing it (a host that took over from a list with it): one LEAVE back.
        if (lock.withLock { leftIds[state.campId]?.takeIf { friend.id !in it && !state.ended && state.members.any { member -> member.self == own } }?.also { leftIds[state.campId] = it + friend.id } } != null) {
            link.post(friend.id) { id, at -> Message.CampSignal(id, at, state.campId, CampSignalType.LEAVE) }
            return
        }
        var resend = emptyList<CampSong>()
        var lateHere: Message.CampSignal? = null
        val floats = lock.withLock {
            val v = _view.value
            val taker = tookOver && v.phase == CampPhase.HOSTING && state.campId == v.campId
            // Every copy of it stops here (the live socket and the thaw sync, or a resend), past the window too once the race
            // started; only the first starts the end.
            if (taker && state.ended && friend.id == tookOverFrom && (raced || bootMs() - tookOverAt <= HAND_OVER_MS + HuddleClient.TIMEOUT_MS)) {
                // Marked even when its own End was stamped first, so a later copy past the window stops here too.
                if (!raced) {
                    raced = true
                    if (v.state?.ended != true) scope.launch { end(closing = state.closing, race = true) }
                }
                return
            }
            // A Camp this phone took over whose host played on, its state newer than this phone's own (its host only out of
            // reach): listening to it again (fx3 item 6, Fable P2-3).
            val back = taker && state.seq > (v.state?.seq ?: -1)
            if (state.campId != v.campId || v.phase !in MEMBER && !back || !back && state.seq <= (v.state?.seq ?: -1)) return
            if (back) {
                tookOver = false
                dropHanding()
                // Its sync answered it as a host, so nothing else opens it. A sync still out does, as a member's.
                if (gate?.answered == true) {
                    gate = null
                    _view.update { it.copy(thawing = false) }
                }
                // No longer writing this Camp: a car pick still reading loses its token, as stop() does.
                picking?.cancel()
                picks++
                joined = emptyList()
                invited = emptySet()
                opened = emptySet()
                knockUntil.clear()
                bringAsks.clear()
                resends.values.forEach { it.cancel() }
                resends.clear()
                starting = null
                startFor = null
                pausedAll = false
                awayFrom = null
                line = null
                refs.clear()
                lineSent.clear()
                _view.update { it.copy(knocks = emptyList(), asking = null, skipAsks = emptyList(), suggestions = emptyList(), brings = emptyList()) }
                log("camp: its host plays on, listening")
            }
            if (state.ended) {
                waitingT = null
                stop()
                files.ended()
                _view.update { it.copy(phase = CampPhase.ENDED, state = state.copy(reactions = emptyList(), cues = emptyList(), moved = null), waiting = false, invites = it.invites.filterNot { invite -> invite.campId == state.campId }) }
                state.closing?.let { _moments.tryEmit(CampMoment.Closed(state.campId, it)) }
                return
            }
            // A replaced gate's sync that hands this on late brings no news of now (F-26): it moves the quiet clocks to this
            // state's own time at most, never back, also once no gate is left.
            if (currentCoroutineContext()[Gate].let { it == null || it === gate }) {
                lastHeard = nowMs()
                lastHeardBoot = bootMs()
            } else {
                val (heard, heardBoot) = lastHeard to lastHeardBoot
                heardAt(state.serverMs)
                lastHeard = maxOf(lastHeard, heard)
                lastHeardBoot = maxOf(lastHeardBoot, heardBoot)
            }
            gate?.let { it.newest = maxOf(it.newest ?: state.serverMs, state.serverMs) }
            // Its time to come (ss1), the server's clock from the host's stamp as it went to now, kept with the others of the
            // last HERE period ([deliveries], ruling 12). Only from a state that names no start, whose time is only its own;
            // one slower than [STALL_MS] (a mailbox let go after a doze), or one that waited on the host ([waits]), is no
            // network's and counts for nothing. A move that came with less time left than this phone takes to play it, after
            // its start too (in2-2): the lead this member told was short, and the host hears at once of the time it took,
            // once for that start (Grok review: every state till then names it).
            val serverNow = serverNow()
            val took = serverNow?.let { it - state.serverMs }?.takeIf { it in 0..STALL_MS }
            val waited = state.at - state.serverMs
            val least = waits.minOrNull()
            // Not when its time to come is that much slower too: a real wait on the host, sent again twice in a row (council
            // round 4); a clock stepped moves its post time only.
            val stepped = least != null && waited - least > COALESCE_MS && waits.last() - least > COALESCE_MS &&
                took != null && deliveries.minOfOrNull { it.second }?.let { took - it < waited - least - COALESCE_MS } == true
            if (stepped) waits.clear()
            val sentAgain = least == null || !stepped && waited - least > COALESCE_MS
            waits += waited
            if (waits.size > DELIVERIES) waits.removeFirst()
            val late = took != null && !sentAgain && serverNow != null && state.playing && state.startMs?.let { it - serverNow < preparesMs && it != (real ?: v.state)?.startMs } == true && took > (deliveryMs ?: 0)
            if (took != null && !sentAgain && (state.startMs == null || late)) {
                deliveries += lastHeard to took
                val period = maxOf(HERE_MS, (v.state?.members?.size ?: 1) * HERE_EACH_MS)
                while (deliveries.size > DELIVERIES && lastHeard - deliveries.first().first > period) deliveries.removeFirst()
            }
            if (late && v.phase == CampPhase.LISTENING && friend.level >= Messages.LYRICS_LEVEL) lateHere = told(v, toldGetting)
            if ((real ?: v.state)?.playing == false && state.playing) resample()
            // Back from hosting while away (its own Pause, its own music): stepped out, its Play or Rejoin brings it in (Grok review).
            val phase = if (back && v.away != null) CampPhase.STEPPED_OUT else if (back || v.phase == CampPhase.JOINING && clock.settled) CampPhase.LISTENING else v.phase
            if (v.phase == CampPhase.JOINING && phase == CampPhase.LISTENING) enteredAt = serverNow
            // A new host's first state ends every tap still waiting (18.3): no answer to it can come; a Timeline host's `k` answers one.
            if (v.hostId != friend.id) {
                waitingT = null
                rollBack()
                // This host was asked for none: the asks start at none, the last one's time kept, as the old host's card may still come.
                looked.keys.toList().forEach { hash -> looked[hash]?.takeIf { !it.settled }?.let { looked[hash] = Asked(at = it.at) } }
            }
            answered(state.k?.takeIf { k -> state.rev != null && waitingT?.let { k.t >= it } == true })
            // A host on its own queue answers none: a tap made under it chains on nothing (18.27 item 6).
            if (state.rev == null || state.k?.let { it.t >= (waitingT ?: Long.MAX_VALUE) && it.outcome != Timeline.Outcome.HELD } == true) waitingT = null
            // Kept without its reactions, its cues and who moved: they show once, and a member who comes to host never sends them on.
            val bare = state.copy(reactions = emptyList(), cues = emptyList(), moved = null)
            val shown = if (real != null && v.state != null) shown(bare, v.state) else bare
            // Out of the update, which may run again: it keeps when this start was first seen past its end.
            val waits = pastWake(bare, serverNow)
            // Its invite names the host it is with now, so a Rejoin after Leave goes to it, not to one gone (cf2).
            _view.update {
                it.copy(
                    phase = phase, state = shown, hostId = friend.id, hostName = friend.shownName, waiting = waits, hostAway = it.hostAway && v.hostId == friend.id,
                    invites = it.invites.map { invite -> if (invite.campId == state.campId) invite.copy(hostId = friend.id, hostName = friend.shownName) else invite },
                )
            }
            // This member's songs the Camp has now are placed, a dedicated one only with its dedication; the others go again
            // to a new host (cf2).
            val here = listOfNotNull(state.hash?.let { it to state.dedication }) + state.next.map { it.hash to it.dedication }
            // A dedication its host added plain (design 2.3) shows as the song by this member, or as another's dedication of it
            // that the add moved, in its next songs, or as the song by this member playing once newly placed (a Camp that ran
            // out plays it at once, a new entry even of the song it ended on). A song by no one is this member's only when a
            // host's list did not name them as theirs went to it: who added a song stays as it was then, at a new host too. Not
            // on a new host's first state, from before the dedication went to it, nor a song playing or queued before, maybe an
            // earlier add of theirs.
            val old = v.real ?: v.state
            val newlyPlaying = state.hash?.takeIf { hash ->
                old?.next.orEmpty().none { it.hash == hash } && (old?.hash != hash || state.c != null && old?.c != null && old.c != state.c)
            }
            fun placed(song: CampSong) = here.any { (hash, dedication) -> hash == song.hash && (song.dedication == null || song.dedication == dedication) } ||
                v.hostId == friend.id && own != null &&
                (state.next.any { it.hash == song.hash && (it.by == own || it.by == song.by || it.dedication != null) } || newlyPlaying == song.hash && (state.by == own || state.by == song.by))
            unplaced.removeAll { placed(it.first) }
            letGo.removeAll(::placed)
            if (v.hostId != friend.id) {
                _said.tryEmit(CampSaid.HostingNow(friend.shownName))
                // A host keeps one dedication of a member's at a time (design 2.3): the newest, the one this member means, goes
                // on, the others plain, as the new host would place them. Each still waited on has its time again with it.
                val newest = unplaced.lastOrNull { it.first.dedication != null }?.first ?: letGo.lastOrNull { it.dedication != null }
                // One row a song: another of the newest's song would be a second entry when both wait for its file. Each is by
                // no one from the first host whose list does not name this phone, never back: the old host may have added it so.
                fun kept(song: CampSong) = when {
                    song === newest -> song
                    song.hash == newest?.hash -> null
                    song.dedication == null -> song
                    else -> song.copy(dedication = null)
                }?.let { if (it.by == null || state.members.any { member -> member.self == own }) it else it.copy(by = null) }
                val waiting = unplaced.mapNotNull { (song, _) -> kept(song)?.let { it to nowMs() } }.distinctBy { it.first.hash to it.first.dedication }
                val stillGone = letGo.mapNotNull(::kept).distinctBy { it.hash to it.dedication }.filter { song -> waiting.none { it.first.hash == song.hash && it.first.dedication == song.dedication } }
                unplaced.clear()
                unplaced += waiting
                letGo.clear()
                letGo += stillGone
                resend = letGo + unplaced.map { it.first }
                // A new host's first members' list is the baseline; its answers are to no suggestion of this member's.
                baseline = null
                suggesting = null
            }
            // Its gone list: each goodbye since this phone came in, once (design 2.6), the old host's with the new host.
            val left = state.gone.filter { gone -> enteredAt?.let { gone.at > it } == true && gone.self != own && goneSeen.add(gone.self to gone.at) }
            left.forEach { _moments.tryEmit(CampMoment.Left(state.campId, it.self, it.bye)) }
            if (v.hostId != friend.id) _moments.tryEmit(CampMoment.NewHost(state.campId, friend.self, left.firstOrNull { gone -> gone.self == huddle.friends.firstOrNull { it.id == v.hostId }?.self }?.bye))
            listMoments(state.campId, state.members, own)
            state.suggestAnswer?.takeIf { it.id == suggesting?.first }?.let { answer ->
                suggesting = null
                suggestAnsweredAt = nowMs()
                _view.update { it.copy(suggestAnswer = answer) }
            }
            arrivedCues(state.cues, own).forEach { _moments.tryEmit(momentOf(v, it, serverNow)) }
            // While listening, or paused just for itself, the Camp still in front of it. One a join's first state carries, or one
            // heard while out on its own music, is seen, never shown, so the state that still carries it after the join or the
            // Rejoin says nothing either.
            state.moved?.let { move -> if (v.phase == CampPhase.LISTENING || v.phase == CampPhase.STEPPED_OUT && v.away == StepOut.PAUSED) heardMove(state.campId, move, own) else firstSeen(move.id) }
            arrived(state.reactions, own)
        }
        floats.forEach(_reactions::tryEmit)
        lateHere?.let { signal -> link.post(friend.id) { id, at -> signal.copy(id = id, at = at) } }
        // Several in one ADD only to a host on 4.3, as [campAddsMany] says of the member this phone was as it heard it.
        // The dedicated one last in an ADD of its own, as every KJB reads one.
        val (dedicated, plain) = resend.partition { it.dedication != null }
        plain.chunked(if (friend.level >= Messages.LYRICS_LEVEL) Messages.CAMP_ADD_MAX else 1).forEach { sendAdd(friend.id, state.campId, it) }
        dedicated.forEach { sendAdd(friend.id, state.campId, listOf(it)) }
        meetsListed(state.members)
        resolve()
    }

    /**
     * A member's reactions and cues to this phone's Camp: they show here, named by who the list says sent them, and go on
     * with the next states. Cues of one it lists as no one are dropped.
     */
    private suspend fun reacted(friend: Friend, react: Message.CampReact) {
        val host = link.huddle().self
        val (floats, cues) = lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING || react.campId != v.campId) return
            val member = memberOf(friend, host) ?: return
            val floats = arrived(react.reactions.map { it.copy(self = member.self) }, own = null)
            // Of one listed as no one, none: a KJB on 4.6.0 reads a cue that names no one as its own.
            val cues = member.self?.let { self -> arrivedCues(react.cues.map { it.copy(self = self) }, own = null) }.orEmpty()
            ride(floats, cues)
            floats to cues.map { momentOf(v, it, serverNow()) }
        }
        floats.forEach(_reactions::tryEmit)
        cues.forEach(_moments::tryEmit)
        if (floats.isNotEmpty() || cues.isNotEmpty()) sendReactions()
    }

    /**
     * [friend]'s place in this host's list, null when they are not in the Camp. Listed as no one till their KJB told who they
     * are, they are listed so from the next thing they send. All they send goes by that self, as every phone finds them by the
     * list ([CampMember.self]). Under [lock].
     */
    private fun memberOf(friend: Friend, host: String?): Joined? {
        val member = joined.firstOrNull { it.friendId == friend.id } ?: return null
        if (member.self != null) return member
        val known = member.copy(self = selfOf(friend, host) ?: return member)
        joined = joined.map { if (it.friendId == friend.id) known else it }
        _view.update { it.copy(state = it.state?.let { state -> state.copy(members = listed(state.hash, nowMs())) }) }
        change(player = false)
        return known
    }

    /** Who [friend] is listed as: who their KJB says they are, never the [host] or one listed already, for whom every phone would take them. Under [lock]. */
    private fun selfOf(friend: Friend, host: String?): String? = friend.self?.takeIf { self -> self != host && joined.none { it.self == self } }

    /**
     * Of [reactions] as they come, those to float, oldest first: not seen before, not this phone's [own], of the last
     * [REACT_STALE_MS] on the server's clock (either way), and within each sender's [REACT_TAPS] a second, each on its own
     * time (a send holds [REACT_RIDE_MS] of taps). Each id is seen once, shown or not. Under [lock].
     */
    private fun arrived(reactions: List<CampReaction>, own: String?): List<CampReaction> {
        val serverNow = serverNow() ?: return emptyList()
        val now = nowMs()
        return reactions.sortedBy { it.at }.filter { reaction ->
            firstSeen(reaction.id) && (own == null || reaction.self != own) && abs(serverNow - reaction.at) <= REACT_STALE_MS &&
                senders.getOrPut(reaction.self.orEmpty()) { Tokens(REACT_TAPS, REACT_TAP_MS) }.take(now - (serverNow - reaction.at).coerceAtLeast(0))
        }
    }

    /** True for the first time [id] is seen; the oldest of [REACT_IDS] go. Under [lock]. */
    private fun firstSeen(id: String): Boolean {
        if (!reactionIds.add(id)) return false
        if (reactionIds.size > REACT_IDS) reactionIds.remove(reactionIds.first())
        return true
    }

    /**
     * Of [cues] as they come, those to show, oldest first, as [arrived] takes reactions, each within its limits
     * ([cueRoom]). Under [lock].
     */
    private fun arrivedCues(cues: List<CampCue>, own: String?): List<CampCue> {
        val serverNow = serverNow() ?: return emptyList()
        return cues.sortedBy { it.at }.filter { cue -> firstSeen(cue.id) && (own == null || cue.self != own) && abs(serverNow - cue.at) <= REACT_STALE_MS && cueRoom(cue.code, cue.self, cue.at, serverNow) }
    }

    /**
     * [move] in the Camp [campId] as this phone hears it (who moved), none of its [own], one seen before or past
     * [REACT_STALE_MS]: shown once its mover made no other for [MOVE_QUIET_MS], so a scrub shows where it ended, and a song
     * change (a Next, a Previous or a pick) over a seek either side of it, a drag to the start too (a Previous on a held
     * Next goes as a Previous, [Timeline]). Another mover's shows the one waiting at once ([tellMove]). Under [lock].
     */
    private fun heardMove(campId: String, move: CampMove, own: String?) {
        val serverNow = serverNow() ?: return
        if (move.self == own || !firstSeen(move.id) || abs(serverNow - move.at) > REACT_STALE_MS) return
        showing?.let { (waiting, timer) ->
            if (waiting.self == move.self && waiting.action != CampAction.SEEK && move.action == CampAction.SEEK) return
            timer.cancel()
            if (waiting.self != move.self) tellMove(campId, waiting)
        }
        showing = move to scope.launch {
            delay(MOVE_QUIET_MS)
            lock.withLock {
                if (showing?.first !== move || _view.value.campId != campId) return@launch
                showing = null
                tellMove(campId, move)
            }
        }
    }

    /**
     * [move] shown in the Camp [campId] after its wait ([heardMove]): not one by now past [REACT_STALE_MS] and
     * [MOVE_QUIET_MS], as a phone that slept meanwhile tells nothing old as it wakes. Under [lock].
     */
    private fun tellMove(campId: String, move: CampMove) {
        if (abs((serverNow() ?: return) - move.at) > REACT_STALE_MS + MOVE_QUIET_MS) return
        _moments.tryEmit(CampMoment.Moved(campId, move.self, move.action, move.positionMs, move.song, move.asked))
    }

    /**
     * Whether [self]'s cue [code] made at [at] (on the server's clock, now [serverNow]) is within its limits (design 2.7),
     * taken when it is: Celebrate once a sender each [CELEBRATE_MS] and once in the Camp each [RAIN_MS]; a drink or back
     * always (its sender's toggle waits [DRINK_MS]); any other [CUE_TAPS] a sender, one more each [CUE_TAP_MS]. Under [lock].
     */
    private fun cueRoom(code: String, self: String?, at: Long, serverNow: Long): Boolean = when (code) {
        DRINK, BACK -> true
        CHEERS, ROCK_OUT -> (at - (celebrated[self.orEmpty()] ?: LONG_AGO) >= CELEBRATE_MS && at - rainedAt >= RAIN_MS).also {
            if (it) {
                celebrated[self.orEmpty()] = at
                rainedAt = at
            }
        }
        else -> cueSenders.getOrPut(self.orEmpty()) { Tokens(CUE_TAPS, CUE_TAP_MS) }.take(nowMs() - (serverNow - at).coerceAtLeast(0))
    }

    /** What [cue] is in [v]'s Camp ([moments]): Thanks for the song playing at [serverNow]. */
    private fun momentOf(v: CampView, cue: CampCue, serverNow: Long?): CampMoment {
        val campId = v.campId.orEmpty()
        return when (cue.code) {
            DRINK -> CampMoment.Break(campId, cue.self)
            BACK -> CampMoment.Back(campId, cue.self)
            CHEERS, ROCK_OUT -> CampMoment.Celebrated(campId, cue.self, cue.code)
            THANKS -> CampMoment.Thanked(campId, cue.self, v.state?.let { state -> serverNow?.let { campPlace(state, it) } }?.hash)
            else -> CampMoment.Said(campId, cue.self, cue.code)
        }
    }

    /**
     * The members' list moments of [members] against the [baseline] (design 2.6), not this phone's own ([self]): each new
     * one Joined, one listed lost Lost, and back from it Found; none from the first list after a join or a host change.
     * Under [lock].
     */
    private fun listMoments(campId: String, members: List<CampMember>, self: String?) {
        val now = members.filter { it.self != null && it.self != self }.associateBy { it.self!! }
        val before = baseline
        baseline = now
        if (before == null) return
        now.forEach { (who, member) ->
            val was = before[who]
            when {
                was == null -> _moments.tryEmit(CampMoment.Joined(campId, who))
                !was.lost && member.lost -> _moments.tryEmit(CampMoment.Lost(campId, who))
                was.lost && !member.lost -> _moments.tryEmit(CampMoment.Found(campId, who))
            }
        }
    }

    /**
     * Whether [self] may dedicate a song to [to] (design 2.3): one in the Camp, a member or its [host], not themselves, with
     * none of their dedicated songs still to come (in the Camp's next songs, or on their way); never one listed as no one.
     * Under [lock].
     */
    private fun mayDedicate(self: String?, to: String, host: String?): Boolean {
        val state = _view.value.state ?: return false
        val inCamp = to == host || state.members.any { it.self == to }
        val waiting = state.next.any { it.by == self && it.dedication != null } || adds.any { it.song.by == self && it.song.dedication != null } || unplaced.any { it.first.dedication != null }
        return self != null && to != self && inCamp && !waiting
    }

    /**
     * [reactions] and [cues] ride the next sends with those of the last [REACT_RIDE_MS], the newest
     * [Messages.CAMP_REACTIONS_MAX] and [Messages.CAMP_CUES_MAX]. Under [lock].
     */
    private fun ride(reactions: List<CampReaction>, cues: List<CampCue> = emptyList()) {
        val serverNow = serverNow() ?: return
        riding = (riding + reactions).filter { serverNow - it.at < REACT_RIDE_MS }.takeLast(Messages.CAMP_REACTIONS_MAX)
        ridingCues = (ridingCues + cues).filter { serverNow - it.at < REACT_RIDE_MS }.takeLast(Messages.CAMP_CUES_MAX)
    }

    /**
     * The reactions riding go on, one send each [REACT_GAP_MS] at most: the host's state at once ([sendState] gives them to
     * the members at [Messages.LYRICS_LEVEL] only; no change of the host's: a player waiting for its song's data sends the
     * timeline, as a heartbeat does, and a change on its way still goes as one), or a member's own to its host at that
     * level. A send costs the
     * messages it takes, [REACT_SEND_LEAST] at least, from [sends]: one mailbox gets 590 an hour at most, under huddle-server's
     * 1,200 Camp messages an hour (limits.ts mailboxCamps) beside the host's states, and a host of 9 sends 1,770 an hour at
     * most (14 MB of states), within a socket's frames and an address's bytes. Past that a reaction only floats here.
     */
    private suspend fun sendReactions() {
        lock.withLock {
            reactAgain = true
            if (reacting != null) return
            // Kept till its send is made, so the Camp's end ([stop]) stops one still reading the player or on its way.
            reacting = scope.launch {
                do {
                    delay((reactedAt + REACT_GAP_MS - nowMs()).coerceAtLeast(0))
                    val friends = link.huddle().friends
                    val toHost = lock.withLock {
                        reactAgain = false
                        val v = _view.value
                        val to = if (v.phase == CampPhase.HOSTING) joined.map { it.friendId } else listOfNotNull(v.hostId)
                        ride(emptyList())
                        val reads = to.any { id -> friends.any { it.id == id && it.level >= Messages.LYRICS_LEVEL } }
                        // A member's cues only to a host on 4.5, the only one that reads them (design 2.1).
                        val cues = ridingCues.takeIf { v.phase == CampPhase.HOSTING || friends.any { it.id == v.hostId && it.level >= Messages.SOCIAL_LEVEL } }.orEmpty()
                        if (riding.isEmpty() && cues.isEmpty() || !reads || !sends.take(nowMs(), maxOf(to.size, REACT_SEND_LEAST))) {
                            reacting = null
                            return@launch
                        }
                        reactedAt = nowMs()
                        if (v.phase == CampPhase.HOSTING) null else v.hostId!! to Message.CampReact("", 0, v.campId!!, riding.map { it.copy(self = null) }, cues.map { it.copy(self = null) })
                    }
                    if (toHost == null) {
                        sendState()
                    } else {
                        val (host, react) = toHost
                        link.post(host) { id, at -> react.copy(id = id, at = at) }
                    }
                } while (lock.withLock { reactAgain || run { reacting = null; false } })
            }
        }
    }

    private suspend fun signal(friend: Friend, signal: Message.CampSignal) {
        val v = _view.value
        when {
            signal.type == CampSignalType.INVITE -> invited(friend, signal)
            signal.type == CampSignalType.END -> ended(friend, signal.campId, signal.closing)
            signal.campId == null || signal.campId != v.campId -> Unit
            v.phase == CampPhase.HOSTING -> hostHeard(friend, signal)
            signal.type == CampSignalType.HAND_OVER && friend.id == v.hostId && v.phase in MEMBER -> {
                gapCheck()
                // Held while the gate is closed (F-26): taken, if at all, once its sync answered ([resumed]).
                if (resumeGapMs == null || lock.withLock { gate?.also { it.handOver = friend.id to signal.bye } } == null) takeOver(handedOver = true, bye = signal.bye)
            }
            signal.type == CampSignalType.NOT_IN && friend.id == v.hostId && v.phase == CampPhase.JOINING -> lock.withLock {
                stop()
                files.ended()
                _view.update { it.copy(phase = if (it.invites.any { invite -> invite.campId == it.campId }) CampPhase.INVITED else CampPhase.NONE) }
                _said.tryEmit(CampSaid.NotLetIn(friend.shownName))
            }
            (signal.type == CampSignalType.STEP_OUT || signal.type == CampSignalType.REJOIN) && friend.id == v.hostId && v.phase in MEMBER ->
                _view.update { it.copy(hostAway = signal.type == CampSignalType.STEP_OUT) }
            signal.type == CampSignalType.NEED && friend.id == v.hostId -> lock.withLock { mine[signal.hash] }?.let { files.send(it, listOf(friend.id), v.campId) }
            // The host's ack: with a code, of this member's friend request with that code (F2), said once and only while it is
            // open; else of its ask to invite (F1).
            signal.type == CampSignalType.HEARD && friend.id == v.hostId && v.phase in MEMBER -> signal.who?.let { who ->
                if (signal.code != null) {
                    if (lock.withLock { asks[who]?.takeIf { it.code == signal.code }?.also { asks[who] = it.copy(heard = true, keptBy = friend.id.takeIf { signal.kept }, keptAt = nowMs()) } }?.heard == false) {
                        v.state?.members?.firstOrNull { it.self == who }?.let { _said.tryEmit(CampSaid.RequestSent(it.name)) }
                    }
                } else if (who !in _view.getAndUpdate { it.copy(brought = it.brought + who) }.brought) {
                    _said.tryEmit(CampSaid.Asked(v.hostName ?: friend.shownName))
                }
            }
            signal.type == CampSignalType.MEET && friend.id == v.hostId && v.phase in MEMBER -> met(signal)
        }
    }

    /**
     * An invite: listed for the Library card; this phone's own Camp handed on and back to it as a member's. Not by a member
     * that took it over while this host played on, its states newer than the one the invite names ([Message.CampSignal.seq],
     * fx3 item 9): this host keeps it, its next state, newer than that member's, sent at once, so the member listens again
     * ([heard]) and one host stays.
     */
    private suspend fun invited(friend: Friend, signal: Message.CampSignal) {
        val invite = CampInvite(signal.campId ?: return, friend.id, friend.shownName, signal.song ?: return, signal.startedAt ?: return, signal.join)
        if (lock.withLock { handing?.campId } == invite.campId && handed(friend to signal)) return
        val keeps = lock.withLock {
            if (invite.campId in endedIds) return
            val v = _view.value
            val own = v.phase == CampPhase.HOSTING && v.campId == invite.campId
            val behind = signal.seq?.takeIf { own && it <= (v.state?.seq ?: -1) }
            if (behind != null) {
                seq = maxOf(seq, behind)
                return@withLock true
            }
            val demoted = own
            if (demoted) {
                stop()
                files.ended()
            }
            _view.update {
                it.copy(
                    invites = it.invites.filterNot { old -> old.campId == invite.campId } + invite,
                    phase = if (demoted || it.phase in IDLE) CampPhase.INVITED else it.phase,
                )
            }
            false
        }
        if (keeps) changed(player = false)
    }

    private suspend fun ended(friend: Friend, campId: String?, closing: String?) {
        lock.withLock {
            val v = _view.value
            val left = v.invites.filterNot { it.campId == campId }
            // A join still waiting (asking an Ask to join host, cm1) only puts the invite away: Invite only took it back, or the
            // host ended it. The two send the same END, so what is said is true of both.
            val joining = v.campId == campId && v.phase == CampPhase.JOINING
            val over = v.campId == campId && v.phase in MEMBER && !joining
            if (joining) {
                stop()
                files.ended()
            }
            if (over) {
                stop()
                files.ended()
                closing?.let { _moments.tryEmit(CampMoment.Closed(campId!!, it)) }
            }
            val phase = when {
                over -> CampPhase.ENDED
                joining -> if (left.isEmpty()) CampPhase.NONE else CampPhase.INVITED
                v.phase == CampPhase.INVITED && left.isEmpty() -> CampPhase.NONE
                else -> v.phase
            }
            _view.update { it.copy(phase = phase, invites = left, waiting = false, micTo = it.micTo.takeIf { phase != CampPhase.NONE }) }
            if (joining) _said.tryEmit(CampSaid.NotOpen(v.hostName ?: friend.shownName))
        }
    }

    /**
     * A member's friend request its host passed on (F2, design 3.5): kept when it is for this Camp, from a member not a
     * friend yet, its code theirs and carrying no song; one whose sender is not on the members' list yet waits for the next
     * state, then ([again]) goes. The newest from one replaces theirs. Held unseen while this phone asked them too
     * (R-CROSS, [crossed]), weighed before Stop requests puts it out of sight ([addFriend] brings it back to be weighed).
     */
    private suspend fun met(signal: Message.CampSignal, again: Boolean = false) {
        val who = signal.who ?: return
        val code = signal.code ?: return
        val huddle = link.huddle()
        val v = _view.value
        if (who == huddle.self || huddle.friends.any { it.self == who } || v.campId != signal.campId || v.phase !in MEMBER) return
        val member = v.state?.members?.firstOrNull { it.self == who }
        if (member == null) {
            if (!again) lock.withLock { early[who] = signal }
            return
        }
        // The same request again, passed on by a new host too (F-26): one row, as it was.
        if (v.meets.any { it.self == who && it.code == code }) return
        val invite = link.parse(code)
        if (invite == null || invite.self != who || invite.card != null) return
        val held = huddle.invites.any { it.forSelf == who }
        if (who !in huddle.stopped) _view.update { it.copy(meets = it.meets.filterNot { meet -> meet.self == who } + CampMeet(who, member.name, code, held)) } else lock.withLock { stopped[who] = signal }
        if (held) crossed(listOf(who))
    }

    /**
     * A member's new state's [members], for friend requests (F2, R-LIFE): this phone's to one no longer listed are taken
     * back and theirs to it go ("<name> left the Camp" for one shown); one that came before its sender was listed is
     * looked at again; ones held by R-CROSS are weighed again ([crossed]).
     */
    private suspend fun meetsListed(members: List<CampMember>) {
        val selves = members.mapNotNullTo(HashSet()) { it.self }
        val (gone, waited) = lock.withLock {
            stopped.keys.retainAll(selves)
            asks.keys.filter { it !in selves }.onEach { asks.remove(it) }.filter(ending::add) to early.values.toList().also { early.clear() }
        }
        gone.forEach { scope.launch { endRequest(it) } }
        val left = _view.value.meets.filter { it.self !in selves }
        if (left.isNotEmpty()) {
            _view.update { v -> v.copy(meets = v.meets.filter { it.self in selves }) }
            left.filter { !it.held && !it.declined }.forEach { _said.tryEmit(CampSaid.RequestLeft(it.name)) }
        }
        waited.forEach { met(it, again = true) }
        crossed(_view.value.meets.filter { it.held }.map { it.self })
    }

    /**
     * Requests from the members [selves] this phone asked too (R-CROSS, design 1.5 rule X): the higher self takes its own
     * back at once, the lower once it gave up ([ASK_TRIES]); one whose own is gone already (a sync answered it) is settled
     * as its take-back's answer would ([unheld]).
     */
    private suspend fun crossed(selves: List<String>) {
        val huddle = link.huddle()
        val own = huddle.self ?: return
        selves.filter { q -> huddle.invites.none { it.forSelf == q } }.forEach { q -> unheld(q, friends = huddle.friends.any { it.self == q }) }
        lock.withLock { selves.filter { q -> huddle.invites.any { it.forSelf == q } && (own > q || q !in asks) && ending.add(q) }.onEach { asks.remove(it) } }.forEach { scope.launch { endRequest(it) } }
    }

    /**
     * This member's friend request to [self] taken back ([CampLink.cancelRequest]), one at a time: its caller stopped its
     * sends and took it into [ending], both in one step under the lock. Their request held meanwhile shows or goes by the
     * answer ([unheld]); with none it stays held, weighed again at the next state.
     */
    private suspend fun endRequest(self: String): Cancelled {
        val answer = link.cancelRequest(self)
        lock.withLock { ending -= self }
        if (answer != Cancelled.NoAnswer) unheld(self, friends = answer is Cancelled.Joined)
        return answer
    }

    /** The member [self]'s request held by R-CROSS, now this phone's own to them is gone: shown as also asked, or gone once they are [friends]. */
    private fun unheld(self: String, friends: Boolean) = _view.update { v ->
        v.copy(meets = if (friends) v.meets.filterNot { it.self == self } else v.meets.map { if (it.self == self && it.held) it.copy(held = false, also = true) else it })
    }

    /** A member's signal to this phone's Camp. */
    private suspend fun hostHeard(friend: Friend, signal: Message.CampSignal) {
        // A KJB before 4.4 is never in a Camp whose moves start at one time (ss1): on 4.3 it hears Not in at once, as a
        // host's Not now; 4.2.0, which cannot open one, waits its join out.
        if (signal.type == CampSignalType.JOIN && friend.level < Messages.CAMP_LEVEL) {
            if (friend.level >= Messages.LYRICS_LEVEL) link.post(friend.id) { id, at -> Message.CampSignal(id, at, signal.campId, CampSignalType.NOT_IN) }
            return
        }
        // Handing over (S-19): a JOIN waits unanswered, nothing changes the Camp; a HERE still lands.
        if (signal.type != CampSignalType.HERE && signal.type != CampSignalType.LEAVE && lock.withLock { handing != null }) return
        val huddle = link.huddle()
        val levels = if (signal.type == CampSignalType.LEAVE) huddle.friends.associate { it.id to it.level } else emptyMap()
        val member = lock.withLock {
            when (signal.type) {
                CampSignalType.JOIN -> {
                    if (friend.id !in invited) {
                        // An open Camp's invite (cm1): Free to join lets them in while there is room; Ask to join asks the
                        // host, for as long as their KJB waits; Invite only (since) none.
                        if (friend.id !in opened || rules.join == CampJoin.INVITE) return
                        if (rules.join == CampJoin.ASK) {
                            // Gone a little before their KJB stops waiting, so no Let in comes after it.
                            knockUntil[friend.id] = nowMs() - KNOCK_EARLY_MS + ASK_JOIN_MS
                            if (_view.value.knocks.none { it.friendId == friend.id }) {
                                _view.update { it.copy(knocks = it.knocks + CampKnock(friend.id, friend.shownName)) }
                                _said.tryEmit(CampSaid.AsksToJoin(friend.shownName))
                            }
                            return
                        }
                        if (joined.size >= Messages.CAMP_MEMBERS_MAX) return
                        invited = invited + friend.id
                    }
                    if (joined.none { it.friendId == friend.id }) {
                        if (joined.size >= Messages.CAMP_MEMBERS_MAX) return
                        joined = joined + Joined(friend.id, friend.toldName, selfOf(friend, huddle.self), CampMemberState.LISTENING, meets = friend.level >= Messages.MEET_LEVEL)
                        log("camp: ${joined.size} listening")
                    }
                    null
                }
                else -> {
                    val member = memberOf(friend, huddle.self) ?: return
                    // Once a member said HERE, anything from them says they are here; the tick lists what changed.
                    val here = signal.type == CampSignalType.HERE
                    if (here || member.heardAt != null) joined = joined.map { if (it.friendId == friend.id) it.copy(heardAt = nowMs(), getting = if (here) signal.hash else it.getting, leadMs = signal.leadMs ?: it.leadMs, seekLeadMs = if (signal.leadMs != null) signal.seekLeadMs else it.seekLeadMs, leadAt = if (signal.leadMs != null) nowMs() else it.leadAt, drink = if (here) signal.drink else it.drink) else it }
                    // With the time it was heard, in one step: a host's end between the two would read one back as still out, and
                    // its cap would hand the Camp to one leaving.
                    when (signal.type) {
                        CampSignalType.STEP_OUT -> CampMemberState.STEPPED_OUT
                        CampSignalType.REJOIN -> CampMemberState.LISTENING
                        else -> null
                    }?.let { state -> joined = joined.map { if (it.friendId == friend.id) it.copy(state = state) else it } }
                    if (signal.type == CampSignalType.LEAVE) {
                        joined = joined.filterNot { it.friendId == friend.id }
                        // On its gone list for a while (design 2.6); their suggestion, its answer and their ask to skip go at once.
                        val at = serverNow()
                        if (member.self != null && at != null) {
                            gone = (gone + CampGone(member.self, signal.bye, at)).takeLast(Messages.CAMP_GONE_MAX)
                            _moments.tryEmit(CampMoment.Left(signal.campId!!, member.self, signal.bye))
                        }
                        suggestAnswers.remove(friend.id)
                        askedAgain.removeAll { it.friendId == friend.id }
                        skipping = skipping.filterNot { it.friendId == friend.id }
                        _view.update { it.copy(suggestions = it.suggestions.filterNot { suggestion -> suggestion.friendId == friend.id }, skipAsks = skipsShown(levels), brings = it.brings.filterNot { bring -> bring.byId == friend.id }) }
                    }
                    member
                }
            }
        }
        when (signal.type) {
            CampSignalType.JOIN -> {
                changed(player = false)
                // One who joins while the host is away sees it away.
                if (_view.value.away != null) link.post(friend.id) { id, at -> Message.CampSignal(id, at, signal.campId, CampSignalType.STEP_OUT) }
            }
            CampSignalType.LEAVE -> {
                changed(player = false)
                if (lock.withLock { handing?.to } == friend.id) handed(left = true)
            }
            CampSignalType.STEP_OUT, CampSignalType.REJOIN -> changed(player = false)
            CampSignalType.ASK_SKIP -> {
                val levels = link.huddle().friends.associate { it.id to it.level }
                lock.withLock {
                    askedAt = nowMs()
                    val serverNow = serverNow()
                    // On the Timeline, the start the member saw: the one the send it names showed, run forward to now (18.11).
                    asked = serverNow?.let { now -> lineSent.lastOrNull { it.seq == signal.seq }?.face(now) }
                    val song = _view.value.state?.let { state -> serverNow?.let { campPlace(state, it) } }?.let { CampSong(it.song, it.hash) }
                    val ask = CampAsk(friend.id, friend.shownName, signal.seq ?: return, song)
                    _view.update { it.copy(asking = ask) }
                    _said.tryEmit(CampSaid.AsksToSkip(friend.shownName))
                    // Counted for the song playing only (design 2.5): on the Timeline, one asked from the start playing now.
                    val playing = _view.value.state?.let { state -> serverNow?.let { state.face(it) } }
                    if (song != null && (written() == null || asked != null && asked == playing)) {
                        skipping = skipping.filterNot { it.friendId == friend.id } + ask.copy(song = song.copy(id = playing?.entryId))
                        skipFrom = asked
                        _view.update { it.copy(skipAsks = skipsShown(levels)) }
                    }
                }
            }
            // A member's ask to invite a friend (F1): what the member sees anyway (the mode, a full Camp) is checked first, then
            // the ask counted (once a friend) and acked before any look at the host's friends, so the ack tells the member
            // nothing; then each way it cannot be is silent.
            CampSignalType.BRING -> {
                val who = signal.who ?: return
                if (friend.level < Messages.BRING_LEVEL) return
                gapCheck()
                val again = lock.withLock {
                    val v = _view.value
                    // A host its gate holds after a freeze takes no ask (F-26): one lost costs nothing.
                    if (v.phase != CampPhase.HOSTING || v.campId != signal.campId || rules.join != CampJoin.INVITE || joined.size >= Messages.CAMP_MEMBERS_MAX || gate?.holds == true) return
                    val asks = bringAsks[friend.id].orEmpty()
                    if (who !in asks && asks.size >= Messages.CAMP_BRINGS_MAX) return
                    bringAsks[friend.id] = asks + who
                    who in asks
                }
                link.post(friend.id) { id, at -> Message.CampSignal(id, at, signal.campId, CampSignalType.HEARD, who = who) }
                // A repeat (its ack lost) is acked again and nothing more.
                if (again) return
                val target = link.huddle().friends.firstOrNull { it.self == who && it.level >= Messages.CAMP_LEVEL } ?: return
                val bring = lock.withLock {
                    val v = _view.value
                    if (v.phase != CampPhase.HOSTING || v.campId != signal.campId || rules.join != CampJoin.INVITE || joined.size >= Messages.CAMP_MEMBERS_MAX) return
                    if (target.id in invited || target.id in opened || target.id in knockUntil || joined.any { it.friendId == target.id }) return
                    // Its asker left while the ack went: counted, never listed or invited.
                    if (joined.none { it.friendId == friend.id }) return
                    val bring = CampBring(friend.id, friend.shownName, target.id, target.shownName)
                    if (!rules.membersInvite) {
                        if (v.brings.none { it.friendId == target.id }) _view.update { it.copy(brings = it.brings + bring) }
                        return
                    }
                    bring
                }
                if (invite(bring.friendId)) _said.tryEmit(CampSaid.Brought(bring.byName, bring.name))
            }
            // A member's friend request to another (F2, design 3.4), both on 4.7: passed on as it came, silent, and acked once the
            // post was taken; the same code again is acked only. Silent on any failure. The host never reads the code.
            CampSignalType.MEET_ASK -> {
                val who = signal.who ?: return
                val code = signal.code ?: return
                val from = member?.self?.takeIf { friend.level >= Messages.MEET_LEVEL && it != who } ?: return
                gapCheck()
                // A host its gate holds after a freeze keeps the ask, acked so the member stops asking before its tries run out,
                // and passes it on once the gate clears ([tick], F-26). The ack says kept, so a new host is asked again.
                if (lock.withLock { (gate?.holds == true).also { held -> if (held) keptAsks[friend.id to who] = friend to signal } }) {
                    link.post(friend.id) { id, at -> Message.CampSignal(id, at, signal.campId, CampSignalType.HEARD, who = who, code = code, kept = true) }
                    return
                }
                val target = lock.withLock { joined.firstOrNull { it.self == who } }?.takeIf { target -> link.huddle().friends.any { it.id == target.friendId && it.level >= Messages.MEET_LEVEL } } ?: return
                val hash = code.encodeUtf8().sha256()
                if (lock.withLock { relays[friend.id to who] } != hash) {
                    if (link.post(target.friendId) { id, at -> Message.CampSignal(id, at, signal.campId, CampSignalType.MEET, who = from, code = code) } != PostAnswer.POSTED) return
                    lock.withLock { if (joined.any { it.friendId == friend.id } && joined.any { it.self == who }) relays[friend.id to who] = hash }
                }
                link.post(friend.id) { id, at -> Message.CampSignal(id, at, signal.campId, CampSignalType.HEARD, who = who, code = code) }
            }
            // A suggestion (4.5) asks the host whatever its gate, which keeps out the very members who suggest (design 2.4): listed,
            // three at most, one more answered Not now at once; none within the wait after its last answer (2.7).
            CampSignalType.ADD -> if (signal.suggest) {
                val song = CampSong(signal.song ?: return, signal.hash ?: return, by = member?.self, favourite = signal.favourite)
                val full = lock.withLock {
                    if (suggestAnswers[friend.id]?.let { nowMs() - it.second < SUGGEST_WAIT_MS } == true) return
                    suggestAnswers.remove(friend.id)
                    val others = _view.value.suggestions.filterNot { it.friendId == friend.id }
                    (others.size >= SUGGESTIONS_MAX).also { full ->
                        if (full) suggestAnswers[friend.id] = CampSuggestAnswer(signal.id, added = false) to nowMs()
                        _view.update { it.copy(suggestions = if (full) others else others + CampSuggestion(signal.id, friend.id, friend.shownName, song)) }
                    }
                }
                if (full) sendState()
            } else if (rules.membersAdd || campControls(_view.value.state, member?.self)) {
                // Asked once for all of them; the first 10 at most, whatever the ADD holds (ma1), each the sender's, a
                // dedication only as one may be made (design 2.3).
                val songs = signal.songs.ifEmpty { listOf(CampSong(signal.song ?: return, signal.hash ?: return, favourite = signal.favourite, dedication = signal.dedication)) }
                val dedicates = lock.withLock { songs.firstNotNullOfOrNull { it.dedication }?.let { mayDedicate(member?.self, it.to, huddle.self) } == true }
                added(friend, songs.take(Messages.CAMP_ADD_MAX).map { it.copy(by = member?.self, dedication = it.dedication?.takeIf { dedicates }) }, friend.shownName)
            }
            CampSignalType.NEED -> if (rules.autoSend) sendFile(friend.id, signal.hash ?: return, signal.campId ?: return, signal.startedAt)
            // On the Timeline every tap folds, let in or not, the gate read at the fold (18.11); a host on its own queue hears only
            // the ones it lets in, and a Next's or a Previous's place is for a Timeline host: its player goes from its own.
            CampSignalType.CONTROL -> if (!_view.value.ownQueue || campControls(_view.value.state, member?.self)) {
                val action = signal.action ?: return
                apply(action, signal.positionMs.takeIf { action == CampAction.SEEK }) { line, now ->
                    // An older KJB's tap with no face: the face of this host's send it was made on.
                    val face = signal.face ?: lineSent.firstOrNull { it.seq == signal.seq }?.face(now)
                    Timeline.Command.Tap(line.tapOf(friend.id, signal.t), signal.a, action, signal.seq ?: 0, face, signal.positionMs ?: 0, campControls(_view.value.state, member?.self))
                }
            }
            CampSignalType.PICK -> if (!_view.value.ownQueue || campControls(_view.value.state, member?.self)) {
                val hash = signal.hash ?: return
                val nth = signal.nth ?: return
                picked(hash, nth) { line, _ -> Timeline.Command.Pick(line.tapOf(friend.id, signal.t), signal.a, signal.entry ?: 0, allowed = campControls(_view.value.state, member?.self)) }
            }
            // A member's player named its song's length (14.8), only while it listens (section 7); a host on its own queue keeps its own.
            CampSignalType.HERE -> signal.length?.takeIf { member!!.state == CampMemberState.LISTENING }?.let { length -> fold { _, _ -> length.copy(member = true) } }
            CampSignalType.REMOVE -> fold { line, _ -> Timeline.Command.Remove(line.tapOf(friend.id, signal.t), signal.a, signal.entry ?: return@fold null, signal.face, campControls(_view.value.state, member?.self)) }
            else -> Unit
        }
    }

    /**
     * [phone]'s tap [t] on this Timeline (18.2); an older KJB's, with none, the next above its last one logged (18.22 item 6).
     */
    private fun Timeline.tapOf(phone: String, t: Long?): Timeline.Tapped = Timeline.Tapped(phone, t ?: (taps.filter { it.by.phone == phone }.maxOfOrNull { it.by.t } ?: 0) + 1)

    /** This host's next tap on [line] at [serverNow] (18.2), and its tap before it while that one's move is held (18.19 item 2). Under [lock]. */
    private fun hostTap(line: Timeline, serverNow: Long): Pair<Timeline.Tapped, Long?> {
        tapped = maxOf(tapped + 1, serverNow)
        return Timeline.Tapped(line.host, tapped) to line.taps.lastOrNull { it.by.phone == line.host && it.outcome == Timeline.Outcome.HELD }?.by?.t
    }

    /**
     * A host's control: its own queue's player does it, Play and Pause everyone's; else [tap] of its Timeline folds (tl2a), a
     * Play or Pause too, which no one is let (18.14), a skip with the member who [asked] for it.
     */
    private suspend fun apply(action: CampAction, positionMs: Long?, asked: String? = null, tap: (Timeline, Long) -> Timeline.Command?) {
        val own = if (action == CampAction.PLAY || action == CampAction.PAUSE) _view.value.ownQueue else ownLeads()
        if (!own) {
            fold(asked, tap)
            return
        }
        when (action) {
            CampAction.PLAY -> resumeForEveryone()
            CampAction.PAUSE -> pauseForEveryone()
            else -> {
                player?.control(action, positionMs)
                changed()
            }
        }
    }

    /**
     * The host plays now its Camp's next song of [hash] with [nth] more of it after it (a member's PICK, or its own tap): its
     * own queue's player plays it, as a tap on its row does; else [pick] of its Timeline folds (tl2a), by the song's entry.
     * False when its own queue has no such song next (a member's queue out of date): nothing changes.
     */
    private suspend fun picked(hash: String, nth: Int, pick: (Timeline, Long) -> Timeline.Command?): Boolean {
        if (!_view.value.ownQueue) return fold(make = pick)
        val now = lock.withLock { _view.value.state?.let { state -> serverNow()?.let(state::rebased) } } ?: return false
        if (now.next.nth(hash, nth) == null) return false
        if (!ownLeads()) return fold(make = pick)
        player?.pick(hash, nth)
        changed()
        return true
    }

    /**
     * The host's own queue's player leads the Camp: a skip, a seek or an addition goes to it. A host away whose Camp
     * changes follows the Camp's timeline from then on, as a handed-over one does.
     */
    private suspend fun ownLeads(): Boolean = lock.withLock {
        val v = _view.value
        if (v.ownQueue && v.away != null) _view.update { it.copy(ownQueue = false) }
        v.ownQueue && v.away == null
    }

    /**
     * No song on the Camp's timeline now: its last song ended (the host's own queue's too, cs1 item 12), or none plays. Songs
     * added then start it again as Resume for everyone does (fx4, fx2-F2): playing, its start stamped a [startLead] ahead,
     * which this host's own player holds for ([app.lyrify.player.campResume]) while its members put the song on, so every
     * phone starts it at one time.
     */
    private suspend fun ranOut(): Boolean = lock.withLock {
        val state = _view.value.state ?: return@withLock false
        val serverNow = serverNow() ?: return@withLock false
        (campPlace(state, serverNow) == null).also { ended ->
            if (ended && state.playing) _view.update { it.copy(state = state.copy(serverMs = serverNow, startMs = serverNow + COALESCE_MS + startLead())) }
        }
    }

    /**
     * [k], this phone's tap answered past HELD, into [CampView.answer] the first time for its `t` (18.26 item 3), unless
     * there is nothing to say: applied, made by another phone's tap, already there, or cut off by a hand-over (tl3). Under [lock].
     */
    private fun answered(k: Timeline.Answer?) {
        if (k == null || k.outcome == Timeline.Outcome.HELD || k.t <= answeredT) return
        answeredT = k.t
        if (k.outcome !in setOf(Timeline.Outcome.APPLIED, Timeline.Outcome.DUPLICATE, Timeline.Outcome.ALREADY_THERE, Timeline.Outcome.HAND_OVER)) _view.update { it.copy(answer = k) }
    }

    /**
     * Whether [state] has stood past its last song's end at [serverNow] longer than [CampFollower.PAST_END_WAKE_MS]: the
     * follower sleeps till the next state, and a member waits for its host (14.6, tl3). Under [lock].
     */
    private fun pastWake(state: Message.CampState?, serverNow: Long?): Boolean {
        val past = serverNow?.let { now -> state?.takeIf { campPlace(it, now) == null }?.let { pastEndMs(it, now) } }
        if (state == null || serverNow == null || past == null) {
            endedAt = null
            return false
        }
        val start = Triple(state.hash, state.c, state.cn)
        val since = endedAt?.takeIf { it.first == start }?.second ?: (serverNow - past)
        endedAt = start to since
        return serverNow - since >= CampFollower.PAST_END_WAKE_MS
    }

    /**
     * The command [make] makes of this host's Timeline at the server's time now, folded (tl2a, section 3) and shown here at
     * once, sent within [COALESCE_MS]: a move's start leaves that too, and a [startLead]. The host's own tap with no state
     * on its way goes at once, its start only the lead on (sync441). Nothing for none. False on its own queue, or once it ended ([written]).
     * Who moved names who [asked] for a skip.
     */
    private suspend fun fold(asked: String? = null, make: (Timeline, Long) -> Timeline.Command?): Boolean {
        val going = lock.withLock {
            if (handing != null) return false
            val line = written() ?: return false
            val serverNow = serverNow() ?: return true
            val command = make(line, serverNow) ?: return true
            // A member's taps stay coalesced: two Nexts from it in one coalescing start one song (tl2a council 1).
            val atOnce = command is Timeline.Command.Tapping && command.by.phone == line.host && pending == null
            val folded = line.apply(command, serverNow, startLead() - (if (atOnce) COALESCE_MS else 0), startLead(seek = true) - (if (atOnce) COALESCE_MS else 0))
            this.line = folded
            // Who moved: a tap folded now that moved the room, named by its mover, the host by its own self. One held for its
            // song's file is told as that song starts, never once another move took its place; a pick whose song never plays is
            // told to no one.
            val tap = command as? Timeline.Command.Tapping
            val took = tap
                ?.takeIf { new -> line.taps.none { it.by == new.by } }
                ?.let { new -> folded.taps.lastOrNull { it.by == new.by } }
                ?.takeIf { it.outcome == Timeline.Outcome.APPLIED || it.outcome == Timeline.Outcome.HELD }
            val mover = took?.by?.phone?.let { phone -> if (phone == line.host) phone else joined.firstOrNull { it.friendId == phone }?.self }?.takeIf { it.isNotEmpty() }
            val action = when (command) {
                is Timeline.Command.Tap -> command.action.takeIf { it == CampAction.NEXT || it == CampAction.PREVIOUS || it == CampAction.SEEK }
                is Timeline.Command.Skip -> CampAction.NEXT
                else -> null
            }
            val picked = (command as? Timeline.Command.Pick)?.let { pick -> folded.entries.firstOrNull { it.id == pick.id }?.card }
            val campId = _view.value.campId
            lastMove?.let { (last, made) ->
                val now = folded.taps.firstOrNull { it.by == made.by } ?: return@let
                if (now.outcome != Timeline.Outcome.HELD && now.outcome != Timeline.Outcome.APPLIED || last.song != null && now.target?.entryId != made.target?.entryId) {
                    // It never happened: another move took its place, or the picked song (its file unreadable, or taken out) went on to
                    // the one after it, which nobody picked.
                    lastMove = null
                } else if (campId != null && now.outcome == Timeline.Outcome.APPLIED && line.taps.any { it.by == made.by && it.outcome == Timeline.Outcome.HELD }) {
                    // A Previous whose song can't be read goes on to the song after it: the one playing starts again, as a restart below.
                    val again = last.action == CampAction.PREVIOUS && now.target?.entryId == line.rebased(serverNow).current?.entryId
                    val started = last.copy(at = serverNow, action = if (again) CampAction.SEEK else last.action)
                    lastMove = started to made
                    heardMove(campId, started, line.host)
                }
            }
            if (took != null && mover != null && campId != null && (action != null || picked != null)) {
                // A Previous that starts the same song again (past its first 3 s, or on the first song) changed no song: its start.
                val restart = action == CampAction.PREVIOUS && took.target?.entryId == took.base?.entryId
                val move = CampMove(HuddleCrypto.encode(ByteArray(ID_BYTES).also(random::nextBytes)), serverNow, mover, if (restart) CampAction.SEEK else action, if (action == CampAction.SEEK) took.targetMs else 0, picked, asked.takeIf { command is Timeline.Command.Skip })
                // A place sought in a song still held is heard by no one.
                if (folded.held == null || move.action != CampAction.SEEK) {
                    // The song change rides on over its mover's seek right after it, as [heardMove] shows it: one send may carry both.
                    val over = move.action == CampAction.SEEK && lastMove?.first?.let { it.self == move.self && it.action != CampAction.SEEK && serverNow - it.at < MOVE_QUIET_MS } == true
                    if (!over) lastMove = move to took
                    if (folded.held == null) heardMove(campId, move, line.host)
                }
            }
            val state = _view.value.state
            val sent = state?.let { base -> folded.at(serverNow, base) }
            _view.update { it.copy(state = sent?.wire(null)) }
            answered(sent?.k?.get(folded.host))
            val within = state?.takeIf { command is Timeline.Command.Hashed }?.let { folded.sendWithin(line, serverNow, it) } ?: 0
            val by = nowMs() + within
            if (within > COALESCE_MS && hashesBy?.let { it <= by } != true) {
                hashesBy = by
                hashing?.cancel()
                hashing = scope.launch {
                    delay(within - COALESCE_MS)
                    // Cleared though no send follows (no clock), so the next hash starts a batch of its own (F8).
                    lock.withLock { hashesBy = null }
                    changed()
                }
            }
            if (atOnce) change(player = true, atOnce = true)
            atOnce || within > COALESCE_MS
        }
        if (!going) changed()
        return true
    }

    /** The Timeline this host writes (18.27 item 2); null for none, and once its ended state is made, the last. Under [lock]. */
    private fun written(): Timeline? = line?.takeIf { _view.value.let { it.phase == CampPhase.HOSTING && !it.ownQueue && it.state?.ended != true } }

    /**
     * This host's Timeline rebuilt from [base], the last state it holds, sent by the host [from] (5.2): its entry ids, kept,
     * or from a host on its own queue, which names none, given in play order with a fresh start count (18.27 item 6); its seq
     * on from [base]'s, [gap] past it on a deliberate hand-over (13.6); a member's tap made on the old host's state folds
     * GONE once (18.27 item 6). The songs others added stay before the ones added from now on, as Play next songs (cf2). It
     * always plays (18.14). Who chose a song is as this phone had it when it hosted this Camp before ([wrote]). Under [lock].
     */
    private fun rebuild(base: Message.CampState, self: String, from: String?, gap: Long): Timeline {
        val ids = base.c?.let { listOf(it) + base.next.mapNotNull(CampSong::id) } ?: (1L..base.next.size + 1L).toList()
        val last = Timeline.Sent(base, ids.first().takeIf { base.song != null }, base.cn ?: 1, ids.drop(1), base.rev ?: 0, emptyMap())
        seq = base.seq + gap
        pausedAll = false
        lineSent.clear()
        val rebuilt = Timeline.rebuilt(self, last, seq, (base.rev ?: 0) + 1, serverNow() ?: base.serverMs)
        val before = wrote?.takeIf { it.first == base.campId }?.second?.entries.orEmpty().associateBy { it.id }
        val entries = rebuilt.entries.map { entry -> before[entry.id]?.takeIf { it.hash == entry.hash && it.by == entry.by }?.let { entry.copy(own = it.chosenBy(self)) } ?: entry }
        return rebuilt.copy(entries = entries.take(1) + entries.drop(1).map { if (it.by != null && it.by != from) it.copy(playNext = true) else it }).also { line = it }
    }

    /**
     * A handed-over host changes its timeline: [change] of it moved on to now, sent within [COALESCE_MS]. A move (another
     * song, or another place in it) starts ahead ([startLead]), at one time on every phone, this one's too (ss1).
     */
    private suspend fun timeline(change: (Message.CampState) -> Message.CampState) {
        lock.withLock {
            val serverNow = serverNow() ?: return
            val now = _view.value.state?.rebased(serverNow) ?: return
            val changed = change(now)
            val moved = changed.song != null && (changed.hash != now.hash || changed.positionMs != now.positionMs)
            // Stamped now, sent within [COALESCE_MS]: its start leaves that too.
            _view.update { it.copy(state = if (moved) changed.copy(serverMs = serverNow, startMs = serverNow + COALESCE_MS + startLead()) else changed) }
        }
        changed()
    }

    /**
     * When the host's own player's move number [move] starts on every phone, this one's too (ss1, player/CampPart.kt): a
     * [startLead] after the state that names it was stamped, fixed then ([sendState]), so nothing on the host before the
     * stamp (its coalescing, its song's audio hashed) takes from the members' time (council round 3). Till then it is
     * as far ahead as it would be stamped now, always ahead, so the host's player is never let go before. Null without
     * the server's clock, and for a move no state named within [STALL_MS] of its first ask ([askedFor]) with no read of
     * the player under way: it moves at once, as before 4.4.
     */
    suspend fun startOf(move: Long): Long? = lock.withLock {
        val now = serverNow() ?: return@withLock null
        startFor?.takeIf { it.first == move }?.second ?: run {
            val asked = askedFor?.takeIf { it.first == move } ?: (move to nowMs()).also { askedFor = it }
            // Never while a read of the player is under way ([sending]): a song's first hash, and its next ones', may take
            // longer (Grok review).
            (now + COALESCE_MS + startLead()).takeIf { sending.isLocked || nowMs() - asked.second < STALL_MS }
        }
    }

    /** The start of the host's own move [move] ([startOf]): the one it has, or a [startLead] after [stamp], fixed. Under [lock]. */
    private fun startOf(move: Long, stamp: Long): Long = startFor?.takeIf { it.first == move }?.second ?: (stamp + startLead()).also { startFor = move to it }

    /**
     * How far ahead a move starts (ss1): as long as its listening member slowest to get and play it says it takes (its
     * HERE's [Message.CampSignal.leadMs], of the last 2 HEREs' time; one older or none yet, 2 x this phone's clock round
     * trip and its own time from a move to its sound) and a [COALESCE_MS] margin (in2-2: one a little slower than its word
     * came too late; its word is its slowest time to come of its last HERE period, ruling 12), never less than this phone's own, at most [STALL_MS]: one later
     * still comes in at the live place. A member quiet for [QUIET_HERES] HEREs is away and counts for nothing. A [seek] in
     * the song playing takes each one's seek time, no load's ([Message.CampSignal.seekLeadMs], sync441; a 4.4.0 member's
     * load time stands in). Under [lock].
     */
    private fun startLead(seek: Boolean = false): Long {
        val now = nowMs()
        val period = maxOf(HERE_MS, joined.size * HERE_EACH_MS)
        val own = if (seek) seekPreparesMs else preparesMs
        val unheard = 2 * (clock.rttMs ?: 0) + own
        val slowest = joined.filter { it.state == CampMemberState.LISTENING && it.heardAt?.let { at -> now - at >= QUIET_HERES * period } != true }
            .maxOfOrNull { member -> (if (seek) member.seekLeadMs ?: member.leadMs else member.leadMs)?.takeIf { now - (member.leadAt ?: now) <= 2 * period } ?: unheard }?.plus(COALESCE_MS) ?: 0
        return maxOf(slowest, own).coerceAtMost(STALL_MS)
    }

    /**
     * This phone's player takes [ms] from a move to its sound (ss1, player/CampPart.kt: a put-on made ready, then its start,
     * measured, and "My speaker is late"), and [seekMs] from a seek in the song playing to it (sync441): a host's start
     * ahead leaves its own player that long at least, and a member tells its host with its delivery.
     */
    fun prepares(ms: Long, seekMs: Long) {
        preparesMs = ms
        seekPreparesMs = seekMs
    }

    /**
     * [songs] after the song playing and earlier additions, in their order, on this host's timeline, in one change. On a
     * timeline that ran out (no song playing), the first plays from now and the rest follow it, as songs added to a queue
     * that ended play (cs1 item 11). A host away stays away till its own Play or Rejoin (18.14 item 1). As [fold] answers.
     */
    private suspend fun insert(songs: List<CampSong>): Boolean =
        fold { _, _ -> Timeline.Command.Add(songs.map { Timeline.Entry(0, it.song, it.hash, it.by, it.favourite, dedication = it.dedication) }, next = true) }

    /**
     * A member's additions ([songs], in their order, from one ADD): the host's copy of each goes after earlier additions;
     * one the host lacks is asked of the member first, and the songs after it wait for it ([placeAdds]), so they go in as
     * the member chose them.
     */
    private suspend fun added(friend: Friend, songs: List<CampSong>, name: String, held: UnreadAdd? = null): Boolean {
        val now = nowMs()
        val player = player
        val found = songs.map { song -> player?.copy(song.song, song.hash) }
        val copies = songs.indices.map { at -> found[at]?.same ?: files.playableNow(songs[at].hash) }
        val waiting = songs.indices.fold(emptyList<Addition>()) { made, at -> made + Addition(songs[at], friend.id, name, now, made.lastOrNull(), copies[at]) }
        // This host's library not read yet (cs2 item 2): no answer, found or not, so no NEED for a song it may have. The ADD
        // waits whole, after any held before it, and goes in once the library is read, looked at again each second
        // ([tick]), as [resolve] does. A held one ([held], the first of them) stays first till it goes in, so one that comes
        // meanwhile waits behind it; one let go meanwhile (a new Camp) goes nowhere (Grok review).
        val goes = lock.withLock {
            when {
                player != null && found.any { it == null } -> false.also { if (held == null) unreadAdds += UnreadAdd(friend, songs, name) }
                held != null -> unreadAdds.remove(held)
                unreadAdds.isNotEmpty() -> false.also { unreadAdds += UnreadAdd(friend, songs, name) }
                else -> true
            }.also { if (it) adds += waiting }
        }
        if (!goes) return false
        // A host keeps a member's song it lacks, one it has only from a friend on Listen first too.
        songs.indices.filter { found[it]?.same == null }.forEach { files.keepHere(songs[it].hash) }
        val asking = lock.withLock { posting.getOrPut(friend.id) { Mutex() } }
        waiting.filter { it.copy == null }.map { it.song.hash }.distinct().forEach { hash ->
            // Its End on its way, the Camp takes no more songs ([written]): none is asked for. Read in the member's post order
            // ([posting]), so a NEED that passed it goes before the End's state to them.
            asking.withLock {
                if (_view.value.state?.ended == true) return false
                link.post(friend.id) { id, at -> Message.CampSignal(id, at, _view.value.campId, CampSignalType.NEED, hash = hash) }
            }
        }
        placeAdds()
        return true
    }

    /**
     * The members' additions whose songs are here go in while this phone hosts, in the order they came, each run of one
     * member's in one step, one call at a time ([placing]): one still on its way holds back the songs of its ADD after it
     * for [ADD_ORDER_MS] at most, as its file may never come (it goes in once it is here, after them). While the host's
     * own queue leads, they wait for its player (back once its service is), which they go into.
     */
    private suspend fun placeAdds() = placing.withLock {
        if (_view.value.phase != CampPhase.HOSTING || player == null && _view.value.ownQueue) return@withLock
        val now = nowMs()
        val ready = lock.withLock {
            val held = HashSet<Addition>()
            adds.toList().mapNotNull { waiting ->
                val copy = waiting.copy ?: files.playable(waiting.song.hash)
                if (now - waiting.at < ADD_ORDER_MS && (copy == null || waiting.after in held)) {
                    held += waiting
                    return@mapNotNull null
                }
                copy?.let {
                    adds.remove(waiting)
                    waiting to it
                }
            }
        }
        // A run of one member's songs at a time, so two members' stay in the order they came.
        ready.fold(emptyList<List<Pair<Addition, SongRef>>>()) { runs, next ->
            if (runs.lastOrNull()?.last()?.first?.friendId == next.first.friendId) runs.dropLast(1) + listOf(runs.last() + next) else runs + listOf(listOf(next))
        }.forEach { run -> place(run.map { (waiting, copy) -> waiting.song to copy }, run.first().first.name) }
    }

    /** A member's [songs], each with the host's copy, go in in one step: Play next on the host's own queue, else its timeline. */
    private suspend fun place(songs: List<Pair<CampSong, SongRef>>, name: String) {
        if (ownLeads()) {
            // Play next leaves the song playing where it is, the host's as before.
            val playing = player?.playing()?.hash
            _view.update { view -> view.copy(addedBy = view.addedBy + songs.filter { it.first.hash != playing }.flatMap { (song, copy) -> listOf(song.hash to song, copy.path to song) }) }
            player?.playNext(songs.map { it.second }, ranOut())
            changed()
        } else if (!insert(songs.map { it.first })) {
            return
        }
        _said.tryEmit(CampSaid.Added(name, songs.first().first.song, songs.size - 1))
    }

    /**
     * A member lacks the song of [hash]: the host sends its file each time they ask, on its own ([fileSends]), so the
     * member's states never wait for it. Asked again in the same [stay], the same card goes ([CampFiles.cardAgain]), or the
     * file if it did not go before; for all asks made while a send is under way once, [NEED_AGAIN_MS] after it. In another
     * stay their copy is gone, and the host may have heard neither their leave nor their join: sent anew, as to a KJB that
     * names no stay and asks once in each. None once the Camp's End is stamped or [campId] is not this host's Camp, and one
     * not started by then never is ([sendState], [stop]).
     */
    private suspend fun sendFile(friendId: String, hash: String, campId: String, stay: Long?) {
        lock.withLock {
            val v = _view.value
            if (v.phase != CampPhase.HOSTING || v.campId != campId) return
            val state = v.state?.takeIf { !it.ended } ?: return
            val song = (listOfNotNull(state.song?.let { CampSong(it, state.hash ?: return) }) + state.next).firstOrNull { it.hash == hash } ?: return
            val ask = stay?.let { SongAsk(friendId, hash, it) }
            if (ask != null && askSends[ask]?.isActive == true) {
                askedAgain += ask
                return
            }
            val again = ask in went
            fileSends.removeAll { it.isCompleted }
            fileSends += scope.launch {
                var more = false
                try {
                    val copy = v.copies[hash] ?: player?.copy(song.song, hash)?.same
                    // Started under [lock], it runs to its end: one cut short leaves its file in the book with nothing uploading it
                    // (b2 council r5, K1).
                    if (!lock.withLock { isActive }) return@launch
                    val asked = withContext(NonCancellable) {
                        val gone = copy != null && if (again) files.cardAgain(copy, friendId, campId) else files.send(copy, listOf(friendId), campId)
                        ask != null && lock.withLock {
                            if (gone) went += ask
                            ask in askedAgain
                        }
                    }
                    // Sent or not: a card can be lost on its way too, the member's asks all made by then.
                    if (asked) delay(NEED_AGAIN_MS)
                } finally {
                    if (ask != null) withContext(NonCancellable) {
                        lock.withLock {
                            askSends.remove(ask)
                            more = askedAgain.remove(ask) && handing == null && rules.autoSend && joined.any { it.friendId == friendId }
                        }
                    }
                }
                if (more) sendFile(friendId, hash, campId, stay)
            }.also { if (ask != null) askSends[ask] = it }
        }
    }

    /**
     * The song playing on the timeline now and the next one, looked for on this phone once each: the same audio is this
     * phone's copy; one it has as another version is listed ([CampView.duplicates]); one it lacks is asked of the host
     * (NEED), or the user told the host sends none, in the stay the look was for. An ask or the host's send can be lost: asked
     * again each [NEED_AGAIN_MS] while it is one of the two and no card of it came ([cardCame]), [NEEDS_MAX] times each host.
     * At each look a friend's Listen first copy of one it lacks is marked to be kept where the Camp's songs are ([keepOnce]).
     */
    private suspend fun resolve() {
        val player = player ?: return
        val (v, began) = lock.withLock { _view.value to stay }
        val state = (v.state ?: return).let { state -> serverNow()?.let(state::rebased) ?: state }
        if (v.phase !in MEMBER && !(v.phase == CampPhase.HOSTING && !v.ownQueue)) return
        val wanted = listOfNotNull(state.song?.let { song -> state.hash?.let { CampSong(song, it) } }, state.next.firstOrNull())
        for (song in wanted) {
            if (song.hash in _view.value.copies) continue
            // Settled while this phone's own songs are read: no other look asks meanwhile. A new stay looks for its songs itself.
            val looking = Asked(settled = true)
            val before = lock.withLock {
                if (stay != began) return
                looked[song.hash].also { if (it == null) looked[song.hash] = looking }
            }
            if (before == null) {
                var copy: CampCopy? = null
                try {
                    copy = player.copy(song.song, song.hash)
                } finally {
                    // The library not read yet, or the look cut short: no answer, found or not; looked for again at the next look
                    // (each second, [tick]).
                    if (copy == null) withContext(NonCancellable) { lock.withLock { if (looked[song.hash] === looking) looked.remove(song.hash) } }
                }
                if (copy == null) continue
                lock.withLock {
                    if (stay != began) return
                    if (copy.same != null) {
                        _view.update { it.copy(copies = it.copies + (song.hash to copy.same), lookedUp = it.lookedUp + song.hash) }
                    } else {
                        _view.update { it.copy(duplicates = copy.other?.let { other -> it.duplicates + (song.hash to other) } ?: it.duplicates, lookedUp = it.lookedUp + song.hash) }
                        // Not here: to be asked for, unless its card came meanwhile.
                        if (looked[song.hash] === looking) looked[song.hash] = Asked()
                    }
                }
                if (copy.same != null) continue
            }
            // A member who keeps the Camp's songs, hosting since it took over too, keeps a friend's copy on Listen first of one this
            // phone lacks, here before or come since, whatever the host sends.
            val keeping = lock.withLock { _view.value.takeIf { (it.phase in MEMBER || tookOver && it.phase == CampPhase.HOSTING) && stay == began && song.hash in it.lookedUp && song.hash !in it.copies } }
            if (keeping != null && keepsSongs(keeping)) keepOnce(song.hash, began)
            val host = v.hostId ?: continue
            if (!state.autoSend) {
                // The look can outlast this phone's stay, its host and its rules: said only in the stay it was for, of the Camp as it is now.
                if (before == null && files.playableNow(song.hash) == null) lock.withLock {
                    val now = _view.value
                    if (now.phase in MEMBER && stay == began && now.state?.autoSend == false) _said.tryEmit(CampSaid.NotSending(now.hostName.orEmpty()))
                }
                continue
            }
            if (lock.withLock { due(v, song.hash) } == null) continue
            val here = files.playableNow(song.hash) != null
            // Looked at anew: its card may have come meanwhile, another look asked, or this phone left the Camp.
            val since = lock.withLock {
                val asked = due(v, song.hash) ?: return@withLock null
                looked[song.hash] = if (here) Asked(settled = true) else Asked(asked.times + 1, nowMs())
                stay.takeIf { !here }
            } ?: continue
            link.post(host) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.NEED, hash = song.hash, startedAt = since) }
        }
    }

    /**
     * The song of [hash] as its host is to be asked for it now, null when not, or no more in [v]'s Camp with [v]'s host. None
     * goes while back from a freeze (F-26): its card, or the Camp's end, can be in what the gate's sync has yet to read.
     * Under [lock].
     */
    private fun due(v: CampView, hash: String): Asked? = looked[hash]?.takeIf {
        gate == null && !it.settled && it.times < NEEDS_MAX && (it.at == null || nowMs() - it.at >= NEED_AGAIN_MS) &&
            _view.value.let { now -> now.phase in MEMBER && now.campId == v.campId && now.hostId == v.hostId }
    }

    /**
     * A card for a song this member lacks: no more asks, its file comes from here on ([CampFiles.fetch]), from the host or
     * one before it. One without a file, from the host alone: a host on an older KJB sends a song whose ending KJB doesn't
     * send as its card, each time it is asked for, with the library's length where the state has the player's.
     */
    private suspend fun cardCame(friend: Friend, card: Card) {
        val v = _view.value
        if (card.file == null && friend.id != v.hostId) return
        val state = v.state ?: return
        val file = card.file
        val hashes = if (file != null) listOf(file.hash).filter { file.campId == v.campId }
        else (listOfNotNull(state.song?.let { song -> state.hash?.let { CampSong(song, it) } }) + state.next).filter { it.song == card.songs.singleOrNull()?.copy(durationMs = it.song.durationMs) }.map { it.hash }
        lock.withLock { hashes.forEach { if (it in looked) looked[it] = Asked(settled = true) } }
    }

    /**
     * The first member listed hosts: on the host's hand-over ([handedOver]), or after [HAND_OVER_MS] without a word from
     * it. The Camp goes on from its Timeline, rebuilt from the old host's last state ([rebuild]), with its settings, to the
     * members who are this phone's friends; the old host is invited back. An open Camp (Ask to join, Free to join) invites
     * again, with a wake-up, every friend on 4.4 not in it, as [start] does (cf2): their card for it, the one for its id,
     * and a join from a face go to this phone now, not to the old host, which no longer answers.
     */
    private suspend fun takeOver(handedOver: Boolean = false, bye: String? = null) {
        val huddle = link.huddle()
        // The Camp's song as it was handed over: its invites name it, though its timeline may have run out of songs since.
        var told: CardSong? = null
        val (oldHost, opening, own) = lock.withLock {
            rollBack()
            waitingT = null
            val v = _view.value
            val base = v.state ?: return
            if (v.phase !in MEMBER) return
            // One listed lost stays quiet here till heard, so no Found comes of the hand-over itself (design 2.6).
            joined = base.members.filter { it.self != huddle.self }.mapNotNull { member ->
                huddle.friends.firstOrNull { it.id != v.hostId && it.self != null && it.self == member.self }?.let {
                    Joined(it.id, it.toldName, member.self, member.state, heardAt = if (member.lost) LONG_AGO else null, controls = member.controls, drink = member.drink, meets = it.level >= Messages.MEET_LEVEL)
                }
                // A host on 4.6.0 can list two members by one self, or one by its own.
            }.distinctBy { it.friendId }
            invited = joined.mapTo(HashSet()) { it.friendId } + listOfNotNull(v.hostId)
            if (base.join != CampJoin.INVITE) opened = huddle.friends.filter { it.level >= Messages.CAMP_LEVEL && it.id !in invited }.mapTo(HashSet()) { it.id }
            rules = CampSettings(base.control, base.membersAdd, base.autoSend, base.membersKeep, join = base.join, membersInvite = base.membersInvite)
            // Its Timeline from the old host's last state, the members' additions it put in first (Grok review, cf2); a seq gap only
            // for a hand-over that came while that host was still heard (13.6).
            rebuild(base, huddle.self.orEmpty(), huddle.friends.firstOrNull { it.id == v.hostId }?.self, if (handedOver && nowMs() - lastHeard < HAND_OVER_MS) SEQ_HANDOVER_GAP else 0)
            // The old host's goodbye on its gone list after the ones it had (design 2.6), and here as the heir hears it.
            val old = huddle.friends.firstOrNull { it.id == v.hostId }?.self?.takeIf { handedOver }
            val at = serverNow()
            gone = (base.gone + listOfNotNull(old?.let { self -> at?.let { CampGone(self, bye, it) } })).takeLast(Messages.CAMP_GONE_MAX)
            old?.let { _moments.tryEmit(CampMoment.Left(base.campId, it, bye)) }
            _moments.tryEmit(CampMoment.NewHost(base.campId, huddle.self, bye))
            suggesting = null
            lastSent = nowMs()
            lastSentBoot = bootMs()
            _view.update { it.copy(phase = CampPhase.HOSTING, hostId = null, hostName = huddle.name, away = null, waiting = false, ownQueue = false) }
            tookOver = true
            tookOverFrom = v.hostId
            tookOverAt = bootMs()
            raced = false
            // Its own songs added that the old host still waited for go on its timeline (cf2).
            told = base.song
            // A plain one of a song also dedicated goes in once, dedicated, as a member's would fold.
            val ours = letGo + unplaced.map { it.first }
            Triple(v.hostId, opened, ours.filterNot { song -> song.dedication == null && ours.any { it.hash == song.hash && it.dedication != null } }.map { it.copy(by = huddle.self) }.also { letGo.clear(); unplaced.clear() })
        }
        log("camp: hosting now, ${joined.size} members")
        _said.tryEmit(CampSaid.HostingNow(null))
        sendState()
        if (own.isNotEmpty()) insert(own)
        val v = _view.value
        val state = v.state ?: return
        val song = state.song ?: told ?: return
        // Its seq: a host that played on, its own newer, keeps its Camp (fx3 item 9).
        oldHost?.let { host -> link.post(host, wake = true) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.INVITE, song = song, startedAt = startedAt, seq = state.seq) } }
        opening.forEach { friend -> link.post(friend, wake = true) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.INVITE, song = song, startedAt = startedAt, join = state.join) } }
    }

    /**
     * The host's state now to each member: from its own queue's player while it follows it, else its Timeline at now
     * ([Timeline.at]: each member's own answer with it, tl2a), or, away from its own queue with no change, its timeline moved
     * on; paused for everyone, it stands. A member no longer a friend leaves the Camp. Only [changed], for the host's player
     * moved, sends a [change]; any other state (a heartbeat, a reaction's) leaves a change waiting its [COALESCE_MS] to go
     * as itself. One at a time from its read of the player ([sending]), so the newest read has the highest seq. A member
     * whose KJB reads as before 4.4 (an older one installed over it) cannot stay (ss1): it is out, and told the Camp is over.
     * [ending], the Camp's last state, `ended`, of the Camp of that id only; [whenIdle], only while it is [idle]; [past],
     * [end]'s race: this state's posts go past that gate. Whether this call made that last state.
     */
    private suspend fun sendState(ending: String? = null, change: Boolean = false, closing: String? = null, whenIdle: Boolean = false, past: Gate? = null): Boolean {
        val ended = ending != null
        gapCheck()
        // Handing over (S-19), only its exit's ended state goes.
        if (resumeGapMs != null && lock.withLock { gate?.holds == true && gate !== past }) return false
        val huddle = link.huddle()
        val levels = huddle.friends.associate { it.id to it.level }
        var out = emptyList<String>()
        var gen = 0L
        var answers = emptyMap<String, Timeline.Answer>()
        var cues = emptyList<CampCue>()
        var suggested = emptyMap<String, CampSuggestAnswer>()
        val (state, to, reactions) = sending.withLock {
            // Without the player (its service stopped) the host's Camp plays on from its timeline, as while it is away.
            val player = player
            val own = player != null && _view.value.let { it.ownQueue && it.away == null }
            val now = if (own) player.playing() else null
            val self = if (own) link.huddle().self else null
            lock.withLock {
                val v = _view.value
                // End's state is the last: one on its way (a reaction's, a change's) never goes after it.
                if (v.phase != CampPhase.HOSTING || v.state?.ended == true || ended && v.campId != ending) return false
                if (handing?.let { !it.ending || !ended } == true || whenIdle && !idle()) return false
                // Moved onto its Timeline while its player was read: the next send goes from the Timeline (tl2a Grok review). The
                // End goes all the same, the last state.
                if (own && !ended && !(v.ownQueue && v.away == null)) {
                    again = true
                    return false
                }
                val serverNow = serverNow() ?: return false
                val base = v.state ?: return false
                // A read of a move of the host's own that another move overtook, that started, or whose song left the queue
                // for the one after it (the same move, Grok F2), while its songs were hashed (GPT P1): never stamped nor
                // sent; the change after it goes right after. A read of no move is never held back (one taken meanwhile
                // sends its own change).
                if (now?.move != null && player?.waitingMove() != now.move to now.moveUid) {
                    again = true
                    moved = true
                    return false
                }
                // A change of the host's while its player loads the song (cs1 item 4): it goes once the music moves, from
                // there, or as it is after [STALL_MS]; meanwhile the members play on from the last state. Its own move waiting
                // for its start goes at once: the start leaves every player the time to load (ss1).
                if (change && !ended && now?.buffering == true && now.move == null && nowMs() - (movedAt ?: nowMs()) < STALL_MS) {
                    again = true
                    moved = true
                    return false
                }
                if (change) movedAt = null
                out = joined.map { it.friendId }.filter { (levels[it] ?: Messages.CAMP_LEVEL) < Messages.CAMP_LEVEL }
                if (out.isNotEmpty()) joined = joined.filterNot { it.friendId in out }
                // A member's addition gone from the host's queue before it played is theirs no more: the host may add it
                // itself later. One that played stays theirs, for a Previous back to it.
                val takenOut = now?.let { now -> base.next.map { it.hash } - (now.next.map { it.hash } + now.hash).toSet() }.orEmpty()
                // Off its own queue its Timeline is the one writer (18.27 item 2), its seq on from any taken meanwhile ([invited]).
                val written = if (own) null else written()?.let { it.copy(seq = maxOf(it.seq, seq)).sent() }
                val sent = written?.at(serverNow, base)
                val timeline = when {
                    sent != null -> sent.wire(null)
                    // A paused player not paused for everyone is the host's own Pause, heard soon ([paused]): the Camp plays
                    // on. A heartbeat while the host's player waits for its song's data (one still arriving): the timeline,
                    // not the stalled place, which would move everyone back by the stall; members still hear from the host.
                    // Held by the phone (a call), any state: the timeline, never the place the call holds it at (cs1 item 15).
                    !own || now?.playing == false && !pausedAll || now?.held == true && !ended || now?.buffering == true && !change && !ended -> base.rebased(serverNow).copy(playing = !pausedAll)
                    now == null -> base.copy(serverMs = serverNow, startMs = null, song = null, hash = null, fileId = null, positionMs = 0, next = emptyList(), dedication = null)
                    else -> {
                        // Each song of the host's own queue: a member's addition as their add told it, any other this
                        // host's.
                        fun own(song: CampSong) = v.addedBy[song.hash]?.let { song.copy(by = it.by, favourite = it.favourite, dedication = it.dedication) } ?: song.copy(by = self)
                        val current = own(CampSong(now.song, now.hash, favourite = now.favourite))
                        // The host's own move (ss1): it starts ahead, at the start its player waits for ([startOf]); its
                        // place is the place then.
                        val startsAt = now.move?.let { startOf(it, serverNow) }
                        base.copy(startMs = startsAt, song = now.song, hash = now.hash, by = current.by, favourite = current.favourite, dedication = current.dedication, fileId = null, positionMs = if (startsAt != null) now.positionMs else now.placeMs(), playing = !pausedAll, next = now.next.take(Messages.CAMP_NEXT_MAX).map(::own))
                    }
                }
                // A move's start (ss1), in this one place: every state till then names it, its song and its place then,
                // whatever the host's player reads meanwhile (its move waiting, or playing a moment before the start), so
                // no member starts early; and a settle after it, the place read as the host's audio starts being no move
                // of the timeline every phone started on (council round 4, Fable P3-2, fx6 item 4). A new move replaces it;
                // paused for everyone, the place stands and nothing starts; a song of the host's own player that took no
                // start (another queue played) goes as it is, as does a timeline moved on past its song (the host off its
                // player; Grok review, fx6).
                val committed = starting?.takeIf { sent == null && (it.startMs ?: 0) + CampFollower.SETTLE_MS > serverNow && timeline.playing && timeline.startMs == null && timeline.hash == it.hash }
                val moving = when {
                    !timeline.playing -> timeline.copy(startMs = null)
                    committed != null -> timeline.copy(song = committed.song, hash = committed.hash, by = committed.by, favourite = committed.favourite, fileId = committed.fileId, positionMs = committed.positionMs, startMs = committed.startMs)
                    else -> timeline
                }
                starting = moving.takeIf { sent == null && it.startMs != null }
                seq = written?.seq ?: (seq + 1)
                gone = gone.filter { serverNow - it.at < GONE_KEEP_MS }
                // A suggestion's answer goes in its member's states for a while, or till they leave (design 2.4).
                suggestAnswers.entries.removeAll { (friend, answer) -> nowMs() - answer.second >= SUGGEST_KEEP_MS || joined.none { it.friendId == friend } }
                suggested = suggestAnswers.mapValues { it.value.first }
                val state = moving.copy(
                    seq = seq,
                    serverMs = serverNow,
                    control = rules.control,
                    membersAdd = rules.membersAdd,
                    autoSend = rules.autoSend,
                    membersKeep = rules.membersKeep,
                    members = listed(timeline.hash, nowMs()),
                    join = rules.join,
                    membersInvite = rules.membersInvite,
                    ended = ended,
                    cues = emptyList(),
                    gone = gone,
                    closing = closing,
                    suggestAnswer = null,
                    moved = lastMove?.takeIf { (move, made) -> serverNow - move.at < REACT_RIDE_MS && written?.taps.orEmpty().none { it.by == made.by && it.outcome == Timeline.Outcome.HELD } }?.first,
                )
                listMoments(state.campId, state.members, huddle.self)
                lastSent = nowMs()
                lastSentBoot = bootMs()
                gen = generation
                // Not cleared: end() takes these to wait for those started.
                if (ended) fileSends.forEach { it.cancel() }
                if (sent != null) {
                    // Stored moved on to now, so its readers (the hasher, the feeder, End) see the live place with no tap.
                    line = written.rebased(serverNow)
                    hashesBy = null
                    hashing?.cancel()
                    answers = sent.k
                    lineSent += state
                    while (lineSent.first().serverMs < serverNow - Timeline.LOG_MS) lineSent.removeFirst()
                }
                // An ask to skip is for its song: once another plays it goes, the asks counted for it too. And for one still in: LEAVE
                // clears a leaver's at once for the banner, this one also a member taken out without one (kicked, no answer).
                skipping = skipping.filter { ask -> ask.song?.let { it.hash == state.hash && it.id == state.c } == true && joined.any { it.friendId == ask.friendId } }
                _view.update {
                    it.copy(
                        state = state, addedBy = it.addedBy.filterValues { song -> song.hash !in takenOut }, asking = it.asking?.takeIf { ask -> ask.song?.hash == state.hash }, skipAsks = skipsShown(levels),
                        suggestions = it.suggestions.filter { suggestion -> joined.any { member -> member.friendId == suggestion.friendId } },
                        brings = it.brings.filter { bring -> joined.any { member -> member.friendId == bring.byId } },
                    )
                }
                ride(emptyList())
                cues = ridingCues
                Triple(state, joined.associate { it.friendId to posting.getOrPut(it.friendId) { Mutex() } }, riding)
            }
        }
        // Reactions only to a member at level 3: a 4.2 phone gets the same state without them. Each member's is made once,
        // so one that got no answer goes again as it was, its timeline's anchor and all (rt1).
        val made = to.keys.associateWith { friend -> { id: String, at: Long -> state.copy(id = id, at = at, reactions = reactions.takeIf { (levels[friend] ?: 0) >= Messages.LYRICS_LEVEL }.orEmpty(), k = answers[friend], cues = cues, suggestAnswer = suggested[friend]) } }
        // Each member's post on its own (council round 3: one member's answer taking 15 s held every later state back for
        // everyone): in its order ([posting]), the newest only, one a newer state replaced while it waited not at all. This
        // returns once all are on their way; End's waits for its posts, the last the members get. A state none of them got
        // POSTED for once all answered starts Rule D's re-read wait again ([reachedSince]).
        var unanswered = to.size
        var reached = false
        val posts = to.map { (friend, posting) ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val (sent, answer) = posting.withLock {
                    // Queued behind a post that froze, it goes only past the gap check, as the resend does (F-26).
                    gapCheck()
                    if (lock.withLock { generation != gen || _view.value.state?.seq != state.seq || gate?.holds == true && gate !== past }) return@launch
                    bootMs() to postOrGone(friend, made.getValue(friend))
                }
                lock.withLock {
                    // The answer to a post of the Camp before: nothing of it in this one.
                    if (generation != gen) return@launch
                    if (answer == null) joined = joined.filterNot { it.friendId == friend }
                    if (answer == PostAnswer.POSTED && sent >= reachFrom) {
                        reached = true
                        if (reachedAt == null) reachedAt = bootMs()
                    }
                    if (--unanswered == 0 && !reached && sent >= reachFrom) reachedAt = null
                    // A state that got no answer may never have reached the server (one that did is kept there for the member
                    // till a newer one): it goes again [RESEND_MS] on while it is the newest. A newer one takes its place; the
                    // member's leave or the Camp's end ([stop]) stops it. Never one refused: it would be again.
                    if (_view.value.state?.seq != state.seq) return@launch
                    resends.remove(friend)?.cancel()
                    if (answer == PostAnswer.NO_ANSWER) resends[friend] = scope.launch {
                        for (wait in RESEND_MS) {
                            delay(wait)
                            // From the check to the answer: a newer state, its seq already higher, goes after it, never before.
                            var resent = 0L
                            val again = posting.withLock {
                                gapCheck()
                                val go = lock.withLock {
                                    generation == gen && _view.value.let { it.phase == CampPhase.HOSTING && it.state?.seq == state.seq } && joined.any { it.friendId == friend } && gate?.holds != true &&
                                        resendRoom.getOrPut(friend) { Tokens(RESENDS, RESEND_ROOM_MS) }.take(nowMs())
                                }
                                if (!go) return@launch
                                resent = bootMs()
                                postOrGone(friend, made.getValue(friend))
                            }
                            when (again) {
                                null -> {
                                    lock.withLock { if (generation == gen) joined = joined.filterNot { it.friendId == friend } }
                                    return@launch
                                }
                                PostAnswer.NO_ANSWER -> Unit
                                else -> {
                                    if (resumeGapMs != null) lock.withLock { if (generation == gen && resent >= reachFrom && reachedAt == null) reachedAt = bootMs() }
                                    return@launch
                                }
                            }
                        }
                    }
                }
            }
        }
        // Those out get End's own END, to everyone invited.
        if (ended) {
            posts.joinAll()
            return true
        }
        // Frozen in an END before, a gate that holds now keeps the rest in (F-26).
        out.forEach { friend ->
            gapCheck()
            if (resumeGapMs != null && lock.withLock { gate?.holds == true }) return false
            postOrGone(friend) { id, at -> Message.CampSignal(id, at, state.campId, CampSignalType.END) }
        }
        return false
    }

    /** [link]'s post to [friendId]; one that throws counts as the friend gone (null) and fails only itself (b2 council r4, G1). */
    private suspend fun postOrGone(friendId: String, make: (id: String, at: Long) -> Message): PostAnswer? = try {
        link.post(friendId, make = make)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("camp: a post failed (${e::class.simpleName})")
        null
    }

    /** Where the host's song is now: its place when read ([CampNow.readMs]), played on since, as its songs' hashes took a while. */
    private fun CampNow.placeMs(): Long = positionMs + if (playing && !buffering && readMs != null) (bootMs() - readMs).coerceAtLeast(0) else 0

    /**
     * The host's members as its state lists them at [now] with the song of [hash] playing: the listening ones whose last
     * HERE is on time first, so a take-over goes to one of them (Q14), each group in join order; one not heard from for
     * [QUIET_HERES] HEREs since their last away and [lost][CampMember.lost], and each getting that song and grabbing a drink
     * as their last HERE said. Under [lock].
     */
    private fun listed(hash: String?, now: Long): List<CampMember> {
        val period = maxOf(HERE_MS, joined.size * HERE_EACH_MS)
        return joined.sortedBy { it.state != CampMemberState.LISTENING || it.heardAt?.let { at -> now - at > period + HERE_LATE_MS } == true }.map { member ->
            val quiet = member.heardAt?.let { now - it >= QUIET_HERES * period } == true
            CampMember(member.name, if (quiet) CampMemberState.STEPPED_OUT else member.state, member.self, getting = !quiet && hash != null && member.getting == hash, controls = member.controls, drink = member.drink, lost = quiet, meets = member.meets)
        }
    }

    /**
     * The asks to skip the host's banner shows (design 2.5): all counted once [minOf] 2 and the members listening asked, or
     * at once one from a KJB before 4.5 ([levels]), told "asked" as before; else none. Under [lock].
     */
    private fun skipsShown(levels: Map<String, Int>): List<CampAsk> {
        val listening = listed(null, nowMs()).count { it.state == CampMemberState.LISTENING }
        return skipping.takeIf { asks -> asks.size >= minOf(2, listening).coerceAtLeast(1) || asks.any { (levels[it.friendId] ?: 0) < Messages.SOCIAL_LEVEL } }.orEmpty()
    }

    /**
     * This member's HERE to its host, told now: the song it is [getting] (cm1) and its lead (ss1), its states' delivery and
     * its player's time from a move to its sound, and whether it grabs a drink (4.5). Under [lock].
     */
    private fun told(v: CampView, getting: String?): Message.CampSignal {
        toldAt = nowMs()
        toldGetting = getting
        toldDrink = drinking
        toldLeadMs = leadMs
        val length = heardLength.takeIf { it != toldLength }
        toldLength = heardLength
        return Message.CampSignal("", 0, v.campId, CampSignalType.HERE, hash = getting, leadMs = toldLeadMs, seekLeadMs = seekLeadMs, length = length, drink = drinking)
    }

    /**
     * One clock sample, true when kept; once the clock is [CampClock.settled] with a state here, a join is a listener. One
     * of a join's [more] counts once [clockRoom] gave it.
     */
    private suspend fun sample(more: Boolean = false): Boolean {
        if (!lock.withLock { clockRoom.take(bootMs()).also { if (it && more) samplesMore++ } }) return false
        val doubted = clock.doubted
        val kept = link.serverClock()?.let(clock::add) == true
        lock.withLock {
            if (kept) serverHeardAt = bootMs()
            // A sample far off the clock ([CampClock.doubted]): a few more at once, to drop it or start the clock over on them.
            if (!doubted && clock.doubted) resample()
            val v = _view.value
            val listening = v.phase == CampPhase.JOINING && v.state != null && clock.settled
            if (listening) enteredAt = serverNow()
            _view.update { it.copy(weak = clock.weak, phase = if (listening) CampPhase.LISTENING else it.phase) }
        }
        return kept
    }

    /**
     * Each second (to the heartbeat while hosting): the host's heartbeat, an ask to skip running out, its members' list
     * gone out of date (one quiet, or the song they were getting here), and its Camp with no one else in it ending after
     * [EMPTY_PAUSED_MS] paused or stopped (the host's own End); a member's timers, and its HERE to a host on 4.3.
     */
    private suspend fun tick() {
        gapCheck()
        val huddle = link.huddle()
        val self = huddle.self
        val now = nowMs()
        val boot = bootMs()
        var beat = false
        var take = false
        var empty = false
        var lost = false
        var members = false
        var kept = emptyList<Pair<Friend, Message.CampSignal>>()
        var here: Message.CampSignal? = null
        var rejoin: Message.CampSignal? = null
        var joinAgain: Message.CampSignal? = null
        val meetAsks = ArrayList<Message.CampSignal>()
        val gaveUp = ArrayList<String>()
        var hostId: String? = null
        // The song this member gets now (the Camp's, not here yet), read before the lock: its files are looked through.
        val seen = _view.value
        val missing = seen.state?.takeIf { seen.phase == CampPhase.LISTENING }?.let { state -> serverNow()?.let { campPlace(state, it) } }?.hash?.takeIf { it !in seen.copies && files.playable(it) == null }
        lock.withLock {
            val v = _view.value
            // A dedicated song as it starts playing, told once (design 2.6), on every phone in the Camp.
            val place = v.state?.takeIf { v.phase in LIVE && v.phase != CampPhase.JOINING }?.let { state -> serverNow()?.let { campPlace(state, it) }?.let { state to it } }
            place?.let { (state, at) ->
                val song = if (at.index == 0) CampSong(at.song, at.hash, state.by, id = state.c, dedication = state.dedication) else state.next[at.index - 1]
                if (song.id to song.hash != dedicatedFor) {
                    dedicatedFor = song.id to song.hash
                    song.dedication?.let { _moments.tryEmit(CampMoment.Dedicated(v.campId!!, song.by, it.to, it.note, song.hash)) }
                }
            }
            when (v.phase) {
                CampPhase.HOSTING -> {
                    if (v.asking != null && now - askedAt >= ASK_MS) _view.update { it.copy(asking = null) }
                    if (knockUntil.values.any { now >= it }) {
                        knockUntil.values.removeAll { now >= it }
                        _view.update { it.copy(knocks = it.knocks.filter { knock -> knock.friendId in knockUntil }) }
                    }
                    // The host's own player's start passed with its last state still naming it: the next goes now, from where that
                    // player plays, so its members follow its sound, not the start's estimate of it (its start's lead), till a
                    // heartbeat 15 s on (fx4, fx2-F2). Once its start's settle is over: before, its states keep the start, the
                    // place read then maybe before its audio came out (council round 4, Fable P3-2, fx6 item 4).
                    val started = v.ownQueue && v.away == null && starting?.startMs?.let { at -> serverNow()?.let { it >= at + CampFollower.SETTLE_MS } } == true
                    // Back from a freeze (F-26): no late invite came, so it hosts on; or no sync answered and it is long gone.
                    gate?.let { gate ->
                        if (gate.until?.let { boot >= it } == true) {
                            this.gate = null
                            _view.update { it.copy(thawing = false) }
                            kept = keptAsks.values.toList()
                            keptAsks.clear()
                        }
                        lost = gate.holds && gate.until == null && boot - gate.since >= WAITING_MS && boot - lastSentBoot >= GONE_MS
                    }
                    beat = now - lastSent >= HEARTBEAT_MS || started
                    // The host's presence, never its player: out of the Camp, or the Camp ran out (5.7, 18.14 item 2).
                    val still = player == null || v.away != null || line?.let { l -> serverNow()?.let(l::rebased) ?: l }?.mode != Timeline.Mode.PLAYING
                    emptySince = if (joined.isEmpty() && still) emptySince ?: boot else null
                    empty = emptySince?.let { boot - it >= EMPTY_PAUSED_MS } == true
                    if (empty) emptySince = null
                    // A name a member gave since is told too.
                    joined = joined.map { member -> huddle.friends.firstOrNull { it.id == member.friendId }?.let { member.copy(name = it.toldName) } ?: member }
                    // As the last state went: its song's members getting it, the quiet ones away.
                    members = v.state?.let { state -> listed(state.hash, now) != state.members } == true
                }
                CampPhase.JOINING -> when {
                    now - joinedAt >= joinWait -> {
                        stop()
                        files.ended()
                        _view.update { it.copy(phase = if (it.invites.any { invite -> invite.campId == it.campId }) CampPhase.INVITED else CampPhase.NONE) }
                        _said.tryEmit(CampSaid.CouldNotReach(v.hostName.orEmpty()))
                        log("camp: join heard nothing")
                    }
                    // No state yet (the JOIN, or the state answering it, got lost): the JOIN goes again each [JOIN_AGAIN_MS]
                    // inside the same wait (rt1). An Ask to join waits for the host's Let in, its ask timed from the first.
                    v.state == null && joinWait == JOIN_WAIT_MS && now - joinedAt >= (joinsAgain + 1) * JOIN_AGAIN_MS -> {
                        joinsAgain++
                        hostId = v.hostId
                        joinAgain = Message.CampSignal("", 0, v.campId, CampSignalType.JOIN)
                        log("camp: join asked again")
                    }
                    // The host's state is here, but the join's own samples were lost with the network: a few more, one a tick.
                    v.state != null && !clock.settled && sampled === sampling && samplesMore < JOIN_SAMPLES_MORE && resampling?.isActive != true -> resample(more = true)
                }
                CampPhase.LISTENING, CampPhase.STEPPED_OUT -> {
                    // A suggestion with no answer for a while is let go (design 2.4).
                    if (suggesting?.let { now - it.second >= SUGGEST_KEEP_MS } == true) suggesting = null
                    // One whose file this phone still uploads waits for it however long: its time runs from the upload's end.
                    for (at in unplaced.indices) if (files.uploading(unplaced[at].first.hash)) unplaced[at] = unplaced[at].first to now
                    // An add no state has had for a while, its file never here or no room for it, is let go and said.
                    unplaced.filter { now - it.second >= UNPLACED_MS }.forEach { lost ->
                        unplaced.remove(lost)
                        letGo += lost.first
                        // Past a full window of next songs it may be in all the same, unseen: let go unsaid.
                        if (v.state?.next.orEmpty().size < Messages.CAMP_NEXT_MAX) _said.tryEmit(CampSaid.NotAdded(lost.first.song))
                    }
                    // One a host held after a freeze kept goes again as new, its tries anew: to a new host, or once its pass-on is
                    // overdue (F-26).
                    asks.filterValues { it.keptBy != null && (it.keptBy != v.hostId || now - it.keptAt >= KEPT_WAIT_MS) }.forEach { (who, ask) ->
                        hostId = v.hostId
                        asks[who] = MeetAsk(ask.code, 1, now)
                        meetAsks += Message.CampSignal("", 0, v.campId, CampSignalType.MEET_ASK, who = who, code = ask.code)
                    }
                    // A friend request its host did not ack goes again with a new id, ASK_TRIES sends in all, then ends (F2).
                    asks.filterValues { !it.heard && now - it.sentAt >= ASK_HEARD_MS }.forEach { (who, ask) ->
                        hostId = v.hostId
                        if (ask.sends < ASK_TRIES) {
                            asks[who] = ask.copy(sends = ask.sends + 1, sentAt = now)
                            meetAsks += Message.CampSignal("", 0, v.campId, CampSignalType.MEET_ASK, who = who, code = ask.code)
                        } else {
                            asks.remove(who)
                            if (ending.add(who)) gaveUp += who
                        }
                    }
                    // Only to a host on 4.3: a KJB before cannot open a HERE and would hold back what this phone sends after it.
                    if (huddle.friends.firstOrNull { it.id == v.hostId }?.level?.let { it >= Messages.LYRICS_LEVEL } == true) {
                        val getting = missing.takeIf { v.phase == CampPhase.LISTENING }
                        val gap = maxOf(HERE_GAP_MS, (v.state?.members?.size ?: 1) * HERE_EACH_MS)
                        // Its lead up by more than a coalescing since its last HERE (a slow phone's first put-on timed, a slower
                        // delivery): told at once, so its host's next start leaves it the time (finding fx6-F4).
                        val slower = leadMs?.let { it > (toldLeadMs ?: 0) + COALESCE_MS } == true
                        // A drink toggled waits for the same gap as a song change, so it adds no HEREs (design 2.7).
                        if (now - toldAt >= maxOf(HERE_MS, gap) || (getting != toldGetting || drinking != toldDrink) && now - toldAt >= gap || slower || heardLength != toldLength) {
                            hostId = v.hostId
                            here = told(v, getting)
                        }
                    }
                    // Listening, yet listed away (a REJOIN lost, or a hand-over that took one quiet for a while as away): say so again.
                    if (v.phase == CampPhase.LISTENING && self != null && v.state?.members?.any { it.self == self && it.state == CampMemberState.STEPPED_OUT } == true && now - rejoinedAt >= HERE_MS) {
                        rejoinedAt = now
                        hostId = v.hostId
                        rejoin = Message.CampSignal("", 0, v.campId, CampSignalType.REJOIN)
                    }
                    val quiet = now - lastHeard
                    when {
                        // Back from a freeze, its gate closed: gone only once no sync answered for WAITING_MS, as had it stayed
                        // up (F-26); its quiet on the awake clock waits for the sync's dating.
                        gate?.let { boot - it.since >= WAITING_MS && boot - lastHeardBoot >= GONE_MS } ?: (quiet >= GONE_MS) -> {
                            stop()
                            files.ended()
                            _view.update { it.copy(phase = CampPhase.ENDED, waiting = false) }
                            log("camp: host gone")
                        }
                        // A stepped-out member waits [DEFER_MS] more when a listening one may take over first, and follows
                        // it if it does (Q14): one listed ahead of it, or one named on a list from before its host put the
                        // listening ones first. Both host if that one's states miss it till then (the stated cost); a late
                        // listener is never a fallback, so one ahead stopping with the host leaves no host (R20's residual).
                        quiet >= HAND_OVER_MS && gate == null && self != null && v.state != null && v.state.members.let { members ->
                            val first = members.firstOrNull()?.self == self
                            val defers = if (first) v.phase == CampPhase.STEPPED_OUT && members.any { it.self != self && it.state == CampMemberState.LISTENING } else members.firstOrNull { it.state == CampMemberState.STEPPED_OUT }?.self == self
                            first && !defers || defers && quiet >= HAND_OVER_MS + DEFER_MS
                        } -> take = true
                        (quiet >= WAITING_MS || pastWake(v.timeline, serverNow())) && !v.waiting -> _view.update { it.copy(waiting = true) }
                    }
                }
                else -> Unit
            }
        }
        if (lost) {
            log("camp: no answer since the freeze, ending here")
            scope.launch { end() }
        }
        if (empty) {
            log("camp: no one in it, paused, ending")
            // Out of the timers' job, which the End stops.
            scope.launch {
                end()
                _said.tryEmit(CampSaid.EndedEmpty)
            }
        }
        // A kept ask's pass-on goes again on the member's own schedule while it gets no answer, then is dropped: the member's
        // wait asks again (F-26).
        kept.forEach { (friend, signal) ->
            scope.launch {
                val key = friend.id to (signal.who ?: return@launch)
                val hash = signal.code?.encodeUtf8()?.sha256()
                repeat(ASK_TRIES) { n ->
                    if (n > 0) delay(ASK_HEARD_MS)
                    if (_view.value.let { it.phase != CampPhase.HOSTING || it.campId != signal.campId }) return@launch
                    hostHeard(friend, signal)
                    if (lock.withLock { relays[key] == hash || key in keptAsks }) return@launch
                }
            }
        }
        gaveUp.forEach { who -> scope.launch { if (endRequest(who) !is Cancelled.Joined) _said.tryEmit(CampSaid.NoAnswer) } }
        (listOfNotNull(here, rejoin, joinAgain) + meetAsks).forEach { signal ->
            val answer = link.post(hostId!!) { id, at -> signal.copy(id = id, at = at) }
            // A length that may never have reached the server goes in the next HERE.
            if (signal.length != null && answer == PostAnswer.NO_ANSWER) lock.withLock { if (toldLength == signal.length) toldLength = null }
        }
        // The End sends the last state; a heartbeat, or the members' list gone out of date (no change of the host's, so a
        // player waiting for its song's data sends the timeline), lists the members as they are now.
        if ((beat || members) && !empty) sendState()
        // Only while this phone hears the server itself (a clock sample within [SERVER_HEARD_MS], one asked for now when none,
        // once each that long): a member offline for a while hears nothing from its host either, which plays on for the others
        // (fx3 item 6, Fable P2-3).
        if (take) {
            val ask = lock.withLock { (boot - serverHeardAt > SERVER_HEARD_MS && boot - serverAskedAt >= SERVER_HEARD_MS).also { if (it) serverAskedAt = boot } }
            if (ask) sample()
            // Its host heard meanwhile, while the server was asked: no take-over (Grok review).
            if (lock.withLock { bootMs() - serverHeardAt <= SERVER_HEARD_MS && nowMs() - lastHeard >= HAND_OVER_MS }) takeOver()
        }
        // Members' ADDs held for this host's library (cs2 item 2), the first first, in the order they came.
        while (_view.value.phase == CampPhase.HOSTING) {
            val held = lock.withLock { unreadAdds.firstOrNull() } ?: break
            if (!added(held.friend, held.songs, held.name, held)) break
        }
        placeAdds()
        // A Camp song not looked for yet (the library read late, the timeline gone on past the songs a state named).
        resolve()
    }

    /** Live: the live link held, the clock sampled, the timers run. Under [lock]. */
    private fun goLive() {
        checkedTicks = nowMs()
        checkedBoot = bootMs()
        hold = link.hold()
        sampling = sampleClock()
        live = scope.launch {
            // A tick waits for its posts, 15 s for one on a bad network: that is no freeze.
            if (resumeGapMs != null) launch {
                while (true) {
                    delay(TICK_MS)
                    gapCheck()
                }
            }
            while (true) {
                // A host its gate holds after a freeze sends no heartbeat, nor one whose End is on its way, so the one overdue
                // would bring a tick each ms (F-26).
                // Read outside the lock: only how long to wait, so a stale read costs one tick.
                delay(if (_view.value.let { it.phase == CampPhase.HOSTING && it.state?.ended != true } && gate?.holds != true && handing == null) (lastSent + HEARTBEAT_MS - nowMs()).coerceIn(1, TICK_MS) else TICK_MS)
                tick()
            }
        }
        // A Timeline host's songs not hashed yet, one read at a time, the one it needs most first: a read no longer needed
        // first is let go (section 4, 14.2). One that fails is read once more; one still not read by HASH_STUCK_MS is dropped.
        reading = scope.launch {
            // Asked again of each player attached: one replaced lets its read go.
            combine(lines, players) { line, player -> line?.unread?.id to player }.distinctUntilChanged().collectLatest { (id, player) ->
                player ?: return@collectLatest
                id ?: return@collectLatest
                val song = lock.withLock { refs[id] }
                val hash = song?.let { withTimeoutOrNull(HASH_STUCK_MS) { player.campSong(it) ?: run { delay(HASH_RETRY_MS); player.campSong(it) } } }?.hash
                // A read that failed as its player went is no answer: it is asked again once one is back.
                if (hash == null && this@Camp.player !== player) return@collectLatest
                withContext(NonCancellable) {
                    if (hash != null && song != null) _view.update { if (hash in it.copies) it else it.copy(copies = it.copies + (hash to song), lookedUp = it.lookedUp + hash) }
                    fold { _, _ -> if (hash != null) Timeline.Command.Hashed(id, hash) else Timeline.Command.Unreadable(id) }
                }
            }
        }
        // Fewer than FEED_AT songs to come: Autoplay's songs after the Camp's, as after a queue's end (5.6, Autoplay only).
        feeding = scope.launch {
            lines.map { line -> line?.takeIf { it.mode == Timeline.Mode.PLAYING }?.let { it.entries.dropWhile { entry -> entry.id != (it.pending ?: it.current)?.entryId }.drop(1).count { entry -> !entry.gone } < FEED_AT } == true }
                .distinctUntilChanged().collectLatest { low ->
                    val player = player?.takeIf { low } ?: return@collectLatest
                    val picks = player.autoplay(lock.withLock { line?.entries?.mapNotNull(::fileOf) }.orEmpty())
                    if (picks.isEmpty()) return@collectLatest
                    val self = link.huddle().self.orEmpty()
                    withContext(NonCancellable) {
                        fold { line, _ ->
                            refs += picks.mapIndexed { at, (_, ref) -> line.nextId + at to ref }
                            Timeline.Command.Add(picks.map { (card, _) -> Timeline.Entry(0, card, by = self, fed = true) }, next = false)
                        }
                    }
                }
        }
    }

    /**
     * The clock sampled as at a join (ck1): [JOIN_SAMPLES] [SAMPLE_GAP_MS] apart, then rounds of [LATER_SAMPLES]
     * [SAMPLES_EVERY_MS] apart; the wait doubles after each round the clock held steady (a sample kept, the clock moved
     * under [SETTLED_MS], nothing doubted) up to [SAMPLES_EVERY_MAX_MS], and is back to
     * [SAMPLES_EVERY_MS] after one that did not. Under [lock].
     */
    private fun sampleClock(): Job = scope.launch {
        repeat(JOIN_SAMPLES) {
            sample()
            delay(SAMPLE_GAP_MS)
        }
        lock.withLock { sampled = currentCoroutineContext().job }
        var everyMs = SAMPLES_EVERY_MS
        while (true) {
            delay(everyMs)
            val before = clock.offsetMs
            var kept = 0
            repeat(LATER_SAMPLES) {
                if (sample()) kept++
                delay(SAMPLE_GAP_MS)
            }
            val steady = kept > 0 && !clock.doubted && before != null && clock.offsetMs?.let { abs(it - before) < SETTLED_MS } == true
            everyMs = if (steady) minOf(everyMs * 2, SAMPLES_EVERY_MAX_MS) else SAMPLES_EVERY_MS
        }
    }

    /**
     * Fresh clock samples, at once: a few as the Camp plays again after Pause for everyone (a phone paused a while may have
     * moved to another network, or slept), or as one sample is doubted ([sample]); one at a time ([more]) for a join
     * whose first [JOIN_SAMPLES] settled no clock ([tick]). Under [lock], while live.
     */
    private fun resample(more: Boolean = false) {
        if (live == null) return
        resampling?.cancel()
        resampling = scope.launch {
            repeat(if (more) 1 else LATER_SAMPLES) {
                sample(more)
                delay(SAMPLE_GAP_MS)
            }
        }
    }

    /** Rule D's hand-over let go: its timer stopped, its caller back. Under [lock]. */
    private fun dropHanding() {
        handing?.let { h ->
            h.timer?.cancel()
            h.done.complete(Unit)
            handing = null
            _view.update { it.copy(handing = false) }
        }
    }

    /** No longer live: the live link let go, the timers stopped, nothing playing on for a Camp song and no host away. Under [lock]. */
    private fun stop() {
        // Ended by what came before the first gap check since a freeze.
        if (resumeGapMs?.let(::frozen) == true) _view.update { it.copy(thawing = true) }
        gate = null
        dropHanding()
        keptAsks.clear()
        rollBack()
        sampling?.cancel()
        sampling = null
        resampling?.cancel()
        resampling = null
        _view.update { it.copy(filling = false, hostAway = false, brings = emptyList()) }
        hold?.cancel()
        pending?.cancel()
        pending = null
        again = false
        moved = false
        movedAt = null
        live?.cancel()
        live = null
        reacting?.cancel()
        reacting = null
        hashing?.cancel()
        hashing = null
        hashesBy = null
        lastMove = null
        showing?.second?.cancel()
        showing = null
        reading?.cancel()
        reading = null
        feeding?.cancel()
        feeding = null
        picking?.cancel()
        picking = null
        picks++
        resends.values.forEach { it.cancel() }
        resends.clear()
        fileSends.forEach { it.cancel() }
        fileSends.clear()
        line = null
        refs.clear()
        lineSent.clear()
    }

    /** A new Camp's start. Under [lock]. */
    private fun reset() {
        stop()
        generation++
        joined = emptyList()
        invited = emptySet()
        opened = emptySet()
        knockUntil.clear()
        bringAsks.clear()
        rules = CampSettings()
        seq = 0
        pausedAll = false
        awayFrom = null
        emptySince = null
        toldAt = Long.MIN_VALUE / 2
        toldGetting = null
        toldLeadMs = null
        heardLength = null
        toldLength = null
        rejoinedAt = Long.MIN_VALUE / 2
        deliveries.clear()
        waits.clear()
        starting = null
        startFor = null
        askedFor = null
        tookOver = false
        looked.clear()
        marked.clear()
        // No clock's time: one says the same again once the phone was started anew, or right after a leave.
        stay = Random.nextLong()
        askSends.clear()
        askedAgain.clear()
        went.clear()
        mine.clear()
        adds.clear()
        unreadAdds.clear()
        unplaced.clear()
        letGo.clear()
        riding = emptyList()
        senders.clear()
        reactionIds.clear()
        resendRoom.clear()
        ridingCues = emptyList()
        cueSenders.clear()
        celebrated.clear()
        rainedAt = LONG_AGO
        drinking = false
        toldDrink = false
        drankAt = LONG_AGO
        baseline = null
        enteredAt = null
        goneSeen.clear()
        gone = emptyList()
        dedicatedFor = null
        suggesting = null
        suggestAnsweredAt = LONG_AGO
        suggestAnswers.clear()
        skipping = emptyList()
        skipFrom = null
        skipAskedFor = null
    }

    private fun nowMs(): Long = ticks() / 1_000_000

    /**
     * Rule D's hand-over ([handOver]) to [to] from the last state's [seq] (S), its HAND_OVER at [at] ([bootMs]): [thawed]
     * once a freeze showed in the wait, [synced] once that gate's sync answered, [ending] once its exit is decided; an
     * INVITE that came meanwhile ([aside]).
     */
    private class Handing(val to: String, val seq: Long, val at: Long, val campId: String) {
        var thawed = false
        var synced = false
        var ending = false
        var aside: Pair<Friend, Message.CampSignal>? = null
        var timer: Job? = null
        val done = CompletableDeferred<Unit>()
    }

    /**
     * Closed from [resumed] ([since], on [bootMs]) till its own sync answers (F-26): it [holds] a host's sends, or a member's
     * take-over, meanwhile. The newest state of this Camp heard since (the server's clock), a HAND_OVER held (its sender and
     * goodbye), whether its sync [answered] a host, and how long that one waits for a late invite ([until]); [retry] wakes
     * the sync at once.
     * Its job runs with it in its context.
     */
    private class Gate(val since: Long, val holds: Boolean) : AbstractCoroutineContextElement(Gate) {
        companion object : CoroutineContext.Key<Gate>

        val retry = Channel<Unit>(Channel.CONFLATED)
        var newest: Long? = null
        var handOver: Pair<String, String?>? = null
        var answered = false
        var until: Long? = null
    }

    companion object {
        /**
         * A member's control shown at once ([guess]) rolls back this long after it got to the server without a state; a
         * state the host sent this long after it is its answer (longer on a slow connection, [shown]); one this near (same
         * song, playing or not) has it. A Previous this far into a song starts it again.
         */
        const val GUESS_MS: Long = 2_500
        private const val GUESS_ANSWER_MS: Long = 1_000
        private const val GUESS_NEAR_MS: Long = 2_000
        internal const val PREVIOUS_RESTARTS_MS: Long = 3_000

        /** Autoplay feeds a Camp with fewer songs than this still to come (5.6). */
        const val FEED_AT: Int = 3

        /** A song's read that runs this long is stuck (design 4, 17.3): a member under a Timeline host gives a tap up this long and [GUESS_MS] after it got there. */
        const val HASH_STUCK_MS: Long = 10_000

        /** A Timeline host reads a song whose read failed once more this long after, a moment's hiccup let pass (section 4). */
        const val HASH_RETRY_MS: Long = 500

        /** A new host's seq goes on this far past the highest it took on a deliberate hand-over (5.2, 13.6), so a member a later old host's state reached takes its first. */
        internal const val SEQ_HANDOVER_GAP: Long = 100

        /** A player that ended its song this much or less before the Timeline's end only drifts (14.8): no length for it. */
        internal const val EARLY_END_MS: Long = 300

        /** The start of a guess standing at its place ([shown]): a held move's, to come once it is read. */
        private const val STANDS = Long.MAX_VALUE

        /** A tap on a song of the Camp queue this soon after the last is a double tap's second ([pick]). */
        private const val PICK_GAP_MS: Long = 1_000

        /** A state goes this long after the change that started it, with the changes since. */
        const val COALESCE_MS: Long = 150

        /** The songs of a member's ADD wait at most this long for one before them still on its way (ma1). */
        const val ADD_ORDER_MS: Long = 120_000

        /**
         * How long a member's add waits for a host's state to have it, from its ADD or the end of this phone's upload of its
         * file (done or stalled), before it is let go and said not added.
         */
        const val UNPLACED_MS: Long = 2 * ADD_ORDER_MS

        /** A host's state goes at least this often while live. */
        const val HEARTBEAT_MS: Long = 15_000

        /** How long Rule D's hand-over waits for its target's answer, on the clock since boot (state table 2c; draft). */
        const val ACK_WAIT_MS: Long = 8_000

        /** A member asking to skip shows the host this long. */
        const val ASK_MS: Long = 10_000

        /**
         * A member's friend request its host did not ack in this long goes again, [ASK_TRIES] sends in all, then ends (F2,
         * design 1.3); a member has [REQUESTS_MAX] open at most.
         */
        const val ASK_HEARD_MS: Long = 30_000
        const val ASK_TRIES: Int = 3
        const val REQUESTS_MAX: Int = 3

        /**
         * A friend request a host held after a freeze kept and has not passed on by this long after is asked again (F-26).
         * The host's last pass can land about 121 s after the kept ack (WAITING_MS 45 s, 2 x ASK_HEARD_MS, a 15 s answer), so
         * a re-ask may cross it; that only means a second MEET, which `met()` shows once (K8).
         */
        const val KEPT_WAIT_MS: Long = 120_000

        /** A member asks the host for a missing song again after this long while no card of it came, [NEEDS_MAX] times each host. */
        const val NEED_AGAIN_MS: Long = 15_000
        private const val NEEDS_MAX = 3

        /** A join without a state in this time goes back to its invite; it asks again this often meanwhile (rt1). */
        const val JOIN_WAIT_MS: Long = 15_000
        private const val JOIN_AGAIN_MS: Long = 5_000

        /**
         * A host's state that got no answer goes to that member again after each of these waits (rt1). Those to one member
         * have a room of [RESENDS], one more each [RESEND_ROOM_MS]: 126 an hour at most, with the heartbeats (240) and the
         * reactions' states (500 at most) 866, leaving the changes room under the server's 1,200 Camp states an hour into a
         * member's mailbox.
         */
        private val RESEND_MS = longArrayOf(500, 1_000, 2_000)
        private const val RESENDS = 6
        private const val RESEND_ROOM_MS: Long = 30_000

        /** A join asking an Ask to join Camp's host waits this long for Let in (cm1); the host's ask goes this much before. */
        const val ASK_JOIN_MS: Long = 60_000
        private const val KNOCK_EARLY_MS: Long = 5_000

        /** A member without a state this long shows "Waiting for <host>", then the first one listed hosts, then it is over. */
        const val WAITING_MS: Long = 45_000
        const val HAND_OVER_MS: Long = 60_000
        const val GONE_MS: Long = 180_000

        /** How soon the gate's sync after a freeze goes again when the last got no answer (F-26), not Huddle's RETRY_MS. */
        private const val GATE_RETRY_MS: Long = 3_000

        /**
         * A stepped-out member waits this much more before it hosts when a listening one may host first: first on a list
         * naming one listening (from before its host put those first: one missed, or an older host's), or the first one
         * stepped out, behind the listening ones (Q14).
         */
        const val DEFER_MS: Long = 30_000

        /**
         * How long at most [end], after its posts, waits for the file sends under way as it was stamped, or ended unstamped
         * ([fileSends]). When the cap wins it goes on, a send maybe still in the server's createFile with no book row yet, which
         * ends on its own.
         */
        const val FILE_STOP_MS: Long = 15_000

        /** A member takes its Camp over only with a clock sample from the server this recent (fx3 item 6). */
        private const val SERVER_HEARD_MS: Long = 10_000

        /**
         * A member on 4.3 says HERE this often, and at once when the song it is getting changes, at most this often; both
         * at least this long for each member in the Camp, so all their HEREs stay under 360 an hour into the host's mailbox
         * (the server takes 600 signals an hour into one); one quiet for this many HEREs is away (cm1).
         */
        private const val HERE_MS: Long = 30_000
        private const val HERE_GAP_MS: Long = 10_000
        private const val HERE_EACH_MS: Long = 10_000
        private const val QUIET_HERES = 3

        /** A listener's HERE this late past its period still keeps it among the listening ones listed first (Q14). */
        private const val HERE_LATE_MS: Long = 10_000

        /** A member's lead counts at least its states' last this many times to come (ruling 12), however old. */
        private const val DELIVERIES = 5

        /** A host's Camp with no one else in it, its player paused or stopped this long, ends (cp1). */
        const val EMPTY_PAUSED_MS: Long = 15 * 60_000

        /**
         * Clock samples ([sampleClock], ck1): 16 at the start, [SAMPLE_GAP_MS] apart, 2 s as the 8 before took; then 3,
         * [SAMPLES_EVERY_MS] on, up to [SAMPLES_EVERY_MAX_MS] apart once steady (a phone's clock drifts at most 12 ms off
         * the server's in that, under [SETTLED_MS]). At most [CLOCK_ROOM], one more each [CLOCK_ROOM_MS]: 100 in any 10
         * minutes, however often the network changes, under the server's 120 a socket (huddle-server API.md).
         * A join with its state here and no settled clock after its 16 takes [JOIN_SAMPLES_MORE] more, one a
         * [TICK_MS] at most, each once the room has one: the 21 of a join given up, with no network change, leave 19 of a
         * full room, the next join's 16 and the 3 that settle a clock.
         */
        private const val JOIN_SAMPLES = 16
        private const val JOIN_SAMPLES_MORE = 5
        private const val LATER_SAMPLES = 3
        private const val SAMPLE_GAP_MS: Long = 125
        private const val SAMPLES_EVERY_MS: Long = 30_000
        private const val SAMPLES_EVERY_MAX_MS: Long = 120_000
        private const val CLOCK_ROOM = 40
        private const val CLOCK_ROOM_MS: Long = 10_000
        private const val TICK_MS: Long = 1_000

        /**
         * Reactions: [REACT_TAPS] a second from one phone, one more each [REACT_TAP_MS], sent or shown; a send each way at
         * most each [REACT_GAP_MS], with those of the last [REACT_RIDE_MS]; one older than [REACT_STALE_MS] when it comes is
         * dropped. The sends' room: [REACT_SENDS] messages, one more each [REACT_SEND_MS] (1,500 an hour), a send costing
         * [REACT_SEND_LEAST] at least. The last [REACT_IDS] ids seen are known again.
         */
        private const val REACT_TAPS = 5
        private const val REACT_TAP_MS: Long = 200
        private const val REACT_GAP_MS: Long = 1_000
        private const val REACT_RIDE_MS: Long = 2_000
        private const val REACT_STALE_MS: Long = 5_000

        /** Who moved: one mover's moves this close together show once, the last, but a song change over any seek ([heardMove]). */
        private const val MOVE_QUIET_MS: Long = 1_500
        private const val REACT_SENDS = 270
        private const val REACT_SEND_MS: Long = 2_400
        private const val REACT_SEND_LEAST = 3
        private const val REACT_IDS = 256

        /** A Camp's id, and a reaction's: 16 random bytes. */
        private const val ID_BYTES = 16
        private const val SAID_BUFFER = 16
        private const val MOMENTS_BUFFER = 256

        /** A time long before any (4.5): a limit's last use that never holds one back, and a member the heir has not heard (lost). */
        private const val LONG_AGO = Long.MIN_VALUE / 2

        /**
         * Cues (4.5, design 2.7): a sender's lines, Say hi, Skip? and Thanks [CUE_TAPS] at once, one more each [CUE_TAP_MS];
         * Celebrate once a sender each [CELEBRATE_MS] and once in the Camp each [RAIN_MS]; a member's drink toggle once each
         * [DRINK_MS]. Their codes as the engine reads them.
         */
        private const val CUE_TAPS = 3
        private const val CUE_TAP_MS: Long = 2_000
        private const val CELEBRATE_MS: Long = 30_000
        private const val RAIN_MS: Long = 10_000
        private const val DRINK_MS: Long = 30_000
        private const val DRINK = "drink"
        private const val BACK = "back"
        private const val CHEERS = "cheers"
        private const val ROCK_OUT = "rockout"
        private const val THANKS = "thanks"
        private const val SKIP = "skip"

        /** A goodbye stays on the host's gone list this long (4.5, design 2.6). */
        private const val GONE_KEEP_MS: Long = 120_000

        /**
         * Suggestions (4.5, design 2.4): the host lists [SUGGESTIONS_MAX]; a member's waits [SUGGEST_KEEP_MS] at most for its
         * answer, which the host keeps that long, and the next goes [SUGGEST_WAIT_MS] after an answer.
         */
        private const val SUGGESTIONS_MAX = 3
        private const val SUGGEST_KEEP_MS: Long = 600_000
        private const val SUGGEST_WAIT_MS: Long = 120_000

        /** A live Camp on this phone: it plays along, or it is held by it (CampPart, [app.lyrify.player.CampDriver]). */
        val LIVE = setOf(CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT, CampPhase.HOSTING)
        private val MEMBER = setOf(CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT)
        private val IDLE = setOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED)
    }
}

/**
 * Over this, a member seeks; from [CORRECT_FROM_MS] it changes speed, by [FAST_STEP] from [FASTER_FROM_MS]; within
 * [SPEED_FROM_MS] a start or a landing is in step, and the clock within [SETTLED_MS] held steady.
 */
private const val SEEK_OVER_MS: Long = 400
const val SPEED_FROM_MS: Long = 50
internal const val CORRECT_FROM_MS: Long = 60
private const val FASTER_FROM_MS: Long = 150
private const val SETTLED_MS: Long = 20
private const val SLOW_STEP: Float = 0.02f
private const val FAST_STEP: Float = 0.04f

/** The Camp's song comes in over this with Crossfade off, and over this at most. */
private const val CAMP_CROSSFADE_MS: Long = 3_000
private const val CAMP_CROSSFADE_MAX_MS: Long = 6_000

/** A dip waits this long at most for the player to play after its seek; its gain moves every [DIP_FRAME_MS]. */
private const val DIP_WAIT_MS: Long = 2_000
private const val DIP_FRAME_MS: Long = 10

/** The seek lead's start, its move toward each measured seek, and its most; a song still arriving's most. */
private const val SEEK_LEAD_MS: Long = 120
private const val SEEK_LEAD_WEIGHT: Double = 0.3
private const val SEEK_LEAD_MAX_MS: Long = 600
private const val ARRIVING_LEAD_MAX_MS: Long = 5_000

/** A move on a song here that took longer to play stalled (a slow disk, a call): it moves no lead. */
private const val STALL_MS: Long = 1_500

/**
 * [most] tokens, one more each [everyMs] up to [most] again, on a monotonic clock of the phone's in ms: a reaction's limits,
 * the clock samples' room. A time before the last gives none back.
 */
private class Tokens(private val most: Int, private val everyMs: Long) {
    private var left = most.toDouble()
    private var at: Long? = null

    /** Spends [count] when there are that many at [now]. */
    fun take(now: Long, count: Int = 1): Boolean {
        left = minOf(most.toDouble(), left + (now - (at ?: now)).coerceAtLeast(0).toDouble() / everyMs)
        at = maxOf(at ?: now, now)
        if (left < count) return false
        left -= count
        return true
    }
}

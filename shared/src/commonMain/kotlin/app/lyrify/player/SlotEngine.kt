@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.huddle.CampFollower
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** A song's audio as the graph reads it ([NodeGraph.open]): [frames] long at [sampleRate] Hz. */
data class SongFormat(val sampleRate: Int, val frames: Long)

/**
 * A slot's last render: [frame] of its player time and [nodeFrame] of its node time (the render clock), at host time
 * [hostNs] on [NodeGraph.nowNs]'s clock.
 */
data class Render(val frame: Long, val nodeFrame: Long, val hostNs: Long)

/**
 * The iPhone's audio graph as [SlotEngine] drives it, on the main thread: two player slots (0 and 1) into one mixer, then
 * the speed unit and the output. AvNodeGraph over AVAudioEngine on the iPhone, a fake in tests. A slot's player and node
 * time count its own song's frames, whatever rate the graph connects it at, and a node sample of one slot is mapped onto
 * the other's at the other's rate.
 */
interface NodeGraph {
    /** The format of the song at [path]; null when it cannot be read (a file gone or unreadable) or holds no frame. */
    fun open(path: String): SongFormat?

    /**
     * [path] from [fromFrame] to its end on [slot], from the slot's player time 0. [done] is posted to the main thread after
     * this call returns, never run inline, and only for a segment played to its end: a stop, [stop]'s or the engine's own
     * (a route change, an interruption, a media services reset), never calls it. AvNodeGraph drops the handler
     * AVAudioPlayerNode runs on a stop (.dataPlayedBack, and a generation per slot that every stop bumps).
     */
    fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit)

    /**
     * [slot] plays from sample [atNodeFrame] of the other slot's node time ([Render.nodeFrame], at that slot's song rate),
     * mapped onto [slot]'s own: AVAudioPlayerNode.play(at:) with that AVAudioTime; null: on the first sample past its last
     * render. Returns the sample of [slot]'s own node time its player time 0 lands on. With [atNodeFrame] a stopped graph plays
     * nothing and stays stopped; with null it starts, unless the phone stopped it after [slot]'s [schedule]: that took the
     * segment with it.
     */
    fun play(slot: Int, atNodeFrame: Long?): Long

    /** [slot] stops and drops what it holds; its player time starts again at 0. */
    fun stop(slot: Int)

    fun setGain(slot: Int, gain: Float)

    /** Speed [rate] and [pitch] (1: as recorded); with [keepPitch] off both change together (varispeed). */
    fun setRate(rate: Float, pitch: Float, keepPitch: Boolean)

    /**
     * [slot]'s last render; null while it does not play, and from a [play] till the next one runs: the one before, stamped
     * ahead of now, would read as that play's. Before a start [play] set in the future, its frame is negative; past its
     * segment's end it goes on counting till [stop], as [SlotEngine.tick] ends a song by it.
     */
    fun lastRender(slot: Int): Render?

    /** From a render to the speaker: the output's latency, its IO buffer and the speed unit's own, in microseconds. */
    val pathDelayUs: Long

    /**
     * The IO buffer alone, in microseconds: how far the render may have run past [lastRender] when a call lands, the most
     * the place heard goes on after a render, and how far apart the two ways iOS may stamp one are ([SlotEngine]'s heard).
     */
    val ioBufferUs: Long

    /** The host clock in ns (mach host time), monotonic: [Render.hostNs]'s, so a render after a [play] reads later than it did then. */
    val nowNs: Long

    /**
     * Renders silence with no slot playing, so that the next [play] only has to start its slot. Whether it renders now; true
     * when it did already. False: it is not running, and what was scheduled is gone; so too, with no start made, once the
     * phone stopped it after the [schedule] of a slot not stopped since. The session is the caller's to activate.
     */
    fun start(): Boolean

    /** Whether it renders: not before the first [start] or [play], at [rest], nor once the phone stopped it (a call, a new output). */
    val running: Boolean

    /** Renders nothing till the next [start] or [play]. */
    fun rest()

    /** Stopped for good: no done of it is told any more. */
    fun release()

    /** Drops every decoded buffer but those of [paths] (F-14). */
    fun keepBuffers(paths: Set<String>)
}

/** Why a song could not be played. */
@HiddenFromObjC
enum class SlotError { UNREADABLE }

/**
 * What [SlotEngine] tells its owner: EngineListener's five calls, with a [SlotError] instead of Media3's exception. As on
 * Media3, each is told once the engine's call that made it is done, so a call back into the engine from one is the last word.
 */
@HiddenFromObjC
interface SlotListener {
    /** The song [uid] started: after the one before, after a jump, or again ([lap]); [natural] when the one before played to its end. */
    fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {}

    fun onSeeked(fromMs: Long, toMs: Long) {}

    fun onPlayingChanged(playing: Boolean) {}

    /**
     * The last song ended with Repeat off, or the queue was emptied, as on Media3. The owner parks (at the first song,
     * paused, but for a Camp's follower), as on Android.
     */
    fun onEnded() {}

    /** The song could not be played; [next] is the song it would play after it, -1 for none. */
    fun onError(error: SlotError, next: Int) {}
}

/**
 * Before its song's end, this long in time, the next song is scheduled on the other slot: a queue edit until then reaches
 * the graph as nothing at all, and after it stops and schedules that slot alone.
 */
private const val NEXT_AHEAD_MS: Long = 5_000

/**
 * How long after its end was heard a song whose done has not come ends by itself: more than the path's delay was off
 * offline (6 ms at most), so nothing of it is cut and a done on time comes first, and less than a tick.
 */
private const val END_MARGIN_US: Long = 100_000

private const val TICK_MS: Long = 250

/** Until the song sounds, so Play turns to Pause as it starts; not for as long as a call or a Camp keeps it silent. */
private const val FIRST_TICK_MS: Long = 50
private const val FIRST_TICKS_FOR_MS: Long = 1_000

/** How long a start may give no render before it reads as stopped. */
private const val START_WITHIN_NS: Long = 1_000_000_000

/**
 * The iPhone's player over [graph] (design 6.3): the songs [loaded] as the queue bridge hands them, the song playing on a
 * slot and the next one on the other slot, started on the sample after the boundary, gapless whatever its format. A queue
 * edit never touches the slot playing, since AVAudioPlayerNode can take back only all of a slot's segments, never one
 * (lead ruling 2026-12-20). A next song that started before the done of the one before arrived is the song playing from
 * every call on. A song that cannot be read is skipped as [afterError] says, waiting while a live Camp's follower drives
 * it ([following]). Main thread only; [tick] at least every second while [playWhenReady].
 */
@HiddenFromObjC
class SlotEngine(
    private var graph: NodeGraph,
    private val listener: SlotListener,
    private val log: (String) -> Unit = {},
    private val following: () -> Boolean = { false },
) : PlayerPort {
    /** What a slot holds of song [uid]: from its [fromFrame] on, from the slot's player time 0; [followsOn], from the last frame of the song before. */
    private class Segment(val slot: Int, val uid: Long, val path: String, val format: SongFormat, val fromFrame: Long, val followsOn: Boolean = false)

    private var items: List<Projected> = emptyList()
    private var current: Segment? = null
        set(value) {
            field = value
            value?.let { opened = it }
        }

    /** The song last scheduled, kept through a pause. */
    private var opened: Segment? = null
    private var next: Segment? = null

    /** The song playing scheduled for a held start: let go on a graph that still renders, only its slot starts. */
    private var ready: Segment? = null
    private var currentIndex = -1

    /**
     * Where the song is while no render places it: paused, since a seek or a load till the slot renders, or, as last heard,
     * once the phone stopped the graph.
     */
    private var heldMs = 0L

    /** Per slot, when its last play was asked: a render stamped before it is an older song's ([NodeGraph.lastRender] tells none stamped ahead). */
    private val playedAtNs = LongArray(2)

    /** Per slot, the node sample its last play's player time 0 lands on. */
    private val startNode = LongArray(2)
    private var sounded = false
    private var failedInARow = 0
    private var repeat = Repeat.OFF
    private var rate = 1f
    private var pitch = 1f
    private var keepPitch = true

    /** A next song that could not be opened, and the song playing it was to follow: not opened again till either changes. */
    private var unreadable: Pair<Segment, Projected>? = null

    /** What the call from outside running ([entry]) tells the listener, in order. */
    private val told = ArrayDeque<SlotListener.() -> Unit>()
    private var entered = false

    override val loaded: List<Long>
        get() {
            entry(::promoteIfStarted)
            return items.map { it.uid }
        }

    override val index: Int
        get() {
            entry(::promoteIfStarted)
            return currentIndex
        }

    var playWhenReady: Boolean = false
        private set

    /** Whether it sounds: playing, and rendered since the last seek or load. */
    val isPlaying: Boolean
        get() {
            entry(::promoteIfStarted)
            return current?.let { rendered(it) } != null
        }

    /**
     * Whether the player sounds from the speaker since the last start: [isPlaying], and more was rendered than is still on its
     * way to the speaker, or the song runs on from the one before, which is heard meanwhile.
     */
    val isHeard: Boolean
        get() {
            entry(::promoteIfStarted)
            val segment = current ?: return false
            return rendered(segment)?.let { segment.followsOn || heard(segment, it, graph.pathDelayUs) > segment.fromFrame } == true
        }

    /** The song's length as its file has it; 0 till it was opened to play. */
    val durationMs: Long
        get() {
            entry(::promoteIfStarted)
            return opened?.takeIf { it.uid == currentUid() }?.let { it.format.frames * 1000 / it.format.sampleRate } ?: 0
        }

    /** How fast it plays; 1 as recorded. */
    val speed: Float get() = rate

    /** From a render to the speaker ([NodeGraph.pathDelayUs]). */
    val pathDelayMs: Long get() = graph.pathDelayUs / 1000

    var volume: Float = 1f
        set(value) {
            field = value
            applyGain()
        }

    /** The sample heard now ([heard]): the last render and the time since it, less the path's delay, which at [rate] is that much more of the song. */
    override val positionMs: Long
        get() {
            entry(::promoteIfStarted)
            val segment = current ?: return heldMs
            val render = rendered(segment) ?: return heldMs
            heldMs = heard(segment, render, graph.pathDelayUs).coerceIn(segment.fromFrame, segment.format.frames) * 1000 / segment.format.sampleRate
            return heldMs
        }

    override fun load(items: List<Projected>, index: Int, positionMs: Long) = entry {
        promoteIfStarted()
        val before = currentUid()
        this.items = items
        // A restored queue may name another song by the same uid.
        opened = null
        failedInARow = 0
        if (items.isEmpty() || index < 0) {
            drop()
            currentIndex = -1
            heldMs = 0
            atItemEnd = false
            // Nothing is left to play: a pause of the player's own, so the graph may rest and a Camp hears no one's Pause.
            if (playWhenReady) pauseAtQueueEnd()
            silence()
            if (before != null) tell { onEnded() }
            return@entry
        }
        start(index, positionMs, before)
    }

    override fun apply(edit: Edit) = applyAll(listOf(edit))

    override fun applyAll(edits: List<Edit>) = entry {
        promoteIfStarted()
        val before = items
        val at = currentIndex
        items = edits.fold(items) { list, edit ->
            when (edit) {
                is Edit.Remove -> list.subList(0, edit.at) + list.subList(edit.at + edit.count, list.size)
                is Edit.Insert -> list.subList(0, edit.at) + edit.items + list.subList(edit.at, list.size)
                is Edit.Move -> list.toMutableList().apply { add(edit.to, removeAt(edit.from)) }
                is Edit.Replace -> list.toMutableList().apply { set(edit.at, edit.item) }
                is Edit.Refresh -> list.toMutableList().apply { edit.items.forEachIndexed { offset, item -> set(edit.at + offset, item) } }
            }
        }
        settle(before, at)
    }

    override fun seek(index: Int, positionMs: Long) = entry {
        promoteIfStarted()
        if (index !in items.indices) return@entry
        val from = this.positionMs
        if (index == currentIndex) tell { onSeeked(from, positionMs) }
        start(index, positionMs, currentUid())
    }

    /**
     * A jump a queue edit made: the song at [index] goes on when it is the one sounding, as a next song started at its turn.
     * Paused or held, nothing sounds: it seeks from the start, as Media3's seek(index, 0) does.
     */
    override fun jumpAfterEdit(index: Int) = entry {
        promoteIfStarted()
        if (index != currentIndex || current == null || campHolding) seek(index, 0)
    }

    /** Play or pause. A Play while asked to play starts a graph that stopped again ([playAgain]). */
    fun setPlayWhenReady(play: Boolean) = entry {
        promoteIfStarted()
        if (campWaits && atItemEnd) {
            if (!play) waitPaused = true
            return@entry
        }
        pausedAtEnd = false
        if (play == playWhenReady) return@entry if (play && !graph.running) playAgain() else Unit
        if (!play) heldMs = positionMs
        playWhenReady = play
        if (play) {
            goOn()
        } else {
            campHolding = false
            drop()
            silence()
        }
    }

    /**
     * The song goes on from the place last heard, after the phone stopped the graph (a call, a new output): up to a tick's
     * time of it is heard twice, none is skipped; just after a gapless start, the last of the song before may be, no more than
     * the path's delay. Nothing while paused, or with no song under way (a queue that ended still asked to play, a song that
     * cannot be read); a held start stays silent.
     */
    fun playAgain() = entry {
        promoteIfStarted()
        if (!playWhenReady) return@entry
        if (current == null) return@entry startHeld()
        heldMs = positionMs
        drop()
        begin()
    }

    /** Whether the graph renders ([NodeGraph.running]). */
    val running: Boolean get() = graph.running

    private val _rendering = MutableStateFlow(false)

    /**
     * [running], as the last call here left it: what keeps KJB going in the background, a song or a live Camp's silence
     * ([stayAwake]) alike, with no gap from one to the other.
     */
    val rendering: StateFlow<Boolean> = _rendering.asStateFlow()

    /** Just after a start: asked to play a song it opened, and the graph did not start. A held start's let-go starts it. */
    val stalled: Boolean get() = sounds && !graph.running

    /** Asked to play and a song to: no held start, nor a wait for a live Camp's next song. */
    val sounds: Boolean get() = playWhenReady && current != null && !campHolding

    /** While the phone holds the sound (a call), nothing starts: a seek, a song chosen or an edit moves the place alone. */
    var suppressed: Boolean = false

    /** Each song pauses at its end instead of going on to the next: a live Camp's follower puts each song on itself. */
    private var pauseAtEnd = false

    fun setPauseAtEndOfItems(pause: Boolean) = entry {
        promoteIfStarted()
        if (pause == pauseAtEnd) return@entry
        pauseAtEnd = pause
        next?.let { graph.stop(it.slot) }
        next = null
        lookAhead()
    }

    /**
     * It paused itself at its song's end ([setPauseAtEndOfItems]) and is still there: a seek, a load, a song start or a Play
     * that need not wait ([campWaits]) ends it.
     */
    var atItemEnd: Boolean = false
        private set

    /** The last pause was the player's own, at a song's end or the queue's, not one asked for. */
    var pausedAtEnd: Boolean = false
        private set

    /** The owner parks at the queue's end: a pause of the player's own. */
    fun pauseAtQueueEnd() = entry {
        setPlayWhenReady(false)
        pausedAtEnd = true
    }

    /** A live Camp's start is held: silent, yet [playWhenReady], so nothing reads "Paused" for the second it waits. */
    var campHolding: Boolean = false
        private set

    /**
     * Holds the player for a live Camp's start, the graph running and the song scheduled, or lets it go to play. Only at a
     * song's end does the let-go schedule, the next song; on a last frame the song ends then, and with none on, or one not to
     * be read, nothing plays. One in a call leaves it all to the call's end. A Pause ends the hold; a Play leaves it. The
     * phone's session, needed from the hold on, and the owner's [tick]s are the caller's to start.
     */
    fun campHold(hold: Boolean) = entry {
        promoteIfStarted()
        if (hold == campHolding) return@entry
        if (!hold && ready != null && ready === current && graph.running && !suppressed) {
            campHolding = false
            play(0, null)
            return@entry lookAhead()
        }
        heldMs = positionMs
        drop()
        campHolding = hold
        playWhenReady = true
        pausedAtEnd = false
        if (hold) silence()
        if (hold && atItemEnd) startHeld() else goOn()
    }

    /** Starts the graph for a hold with no song to schedule all the same, so its let-go waits for no start. */
    private fun startHeld() {
        if (campHolding && !suppressed) graph.start()
    }

    /**
     * A live Camp waits at a song's end for its timeline: while the player is still there ([atItemEnd]) a Play would start
     * the next song too soon, so it waits too, and a Pause is the person's own ([takeWaitPause]).
     */
    var campWaits: Boolean = false

    private var waitPaused = false

    /** A Pause came while [campWaits] held the player: true once, then false till another. */
    fun takeWaitPause(): Boolean = waitPaused.also { waitPaused = false }

    /** A live Camp's own gain, apart from the sleep timer's [volume]. */
    var campGain: Float = 1f
        set(value) {
            field = value
            applyGain()
        }

    /** How long after a pause its last sound is out, and [rest] cuts nothing; at a song's end in a live Camp its follower's next turn too, which may wait there. */
    val restInMs: Long
        get() = (graph.pathDelayUs + END_MARGIN_US) / 1000 + if (pauseAtEnd && atItemEnd) CampFollower.STEP_MS else 0

    private val awake = MutableStateFlow(false)

    /** How many [keepTicking] go on: one, or for a moment the one before a Play's too. */
    private var tickers = 0

    /** [keepTicking] goes on, and rests the graph itself. */
    val ticking: Boolean get() = tickers > 0

    /**
     * The graph kept running with nothing to sound, for a live Camp's hold in the background: iOS then keeps KJB going, and
     * [rest] is refused. A held start's song is scheduled again when it has to start. False when it did not start.
     */
    fun stayAwake(on: Boolean): Boolean = entry {
        if (on && !graph.running) {
            // What a held start had scheduled went as the phone stopped the graph.
            if (campHolding) playAgain() else graph.start()
        }
        awake.value = on && graph.running
        awake.value
    }

    /**
     * The graph rests till the next play; false, and it does not, while it is asked to play, kept awake ([stayAwake]), or a
     * live Camp waits at a song's end. [anyway], the session goes: it rests in that last one, never in the first two.
     */
    fun rest(anyway: Boolean = false): Boolean = entry {
        if (playWhenReady || awake.value || !anyway && campWaits && atItemEnd) return@entry false
        if (graph.running) graph.rest()
        true
    }

    /**
     * Ticked while it is asked to play, [each] after every tick, then rested once its last sound is out and [rest] is not
     * refused. It sleeps while the graph is kept awake ([stayAwake]).
     */
    suspend fun keepTicking(each: () -> Unit = {}) {
        tickers++
        try {
            do {
                var ticked = 0L
                while (playWhenReady) {
                    tick()
                    each()
                    val wait = if (sounded || ticked >= FIRST_TICKS_FOR_MS) TICK_MS else FIRST_TICK_MS
                    delay(wait)
                    ticked += wait
                }
                awake.first { !it }
                delay(restInMs)
            } while (!rest())
        } finally {
            tickers--
        }
    }

    /** On to a new [graph], the old one released (a media services reset): paused, at the place and speed it had. */
    fun replace(graph: NodeGraph) {
        // Paused already at a song's end a live Camp waits at: a Pause there would be the person's.
        if (playWhenReady) setPlayWhenReady(false)
        release()
        this.graph = graph
        stampsAhead = false
        graph.setRate(rate, pitch, keepPitch)
    }

    /** Stopped for good, its [graph] too. */
    fun release() = entry {
        drop()
        graph.release()
    }

    fun setRepeat(repeat: Repeat) = entry {
        promoteIfStarted()
        this.repeat = repeat
        settle(items, currentIndex)
    }

    /** Speed and pitch ([NodeGraph.setRate]); the next song's start, a node sample before the speed unit, stays on the boundary. */
    fun setSpeed(speed: Float, pitch: Float, keepPitch: Boolean) = entry {
        promoteIfStarted()
        rate = speed
        this.pitch = pitch
        this.keepPitch = keepPitch
        graph.setRate(speed, pitch, keepPitch)
    }

    /**
     * Tells a change of [isPlaying], but not the gap from a start to its first render ([starting]). Schedules the next song
     * once the one playing is [NEXT_AHEAD_MS] from its end, and ends a song heard to its end whose done has not come:
     * AVAudioPlayerNode's was seen missing for 10 s.
     */
    fun tick() = entry {
        // From a Play, a seek, a song's start or [playAgain] till the first render it is not playing, and has not stopped.
        val playing = isPlaying || sounded && starting()
        if (playing != sounded) {
            sounded = playing
            tell { onPlayingChanged(playing) }
        }
        val segment = current ?: return@entry
        val render = rendered(segment) ?: return@entry
        // The phone may stop the graph before the next tick.
        heldMs = positionMs
        failedInARow = 0
        if (heard(segment, render, graph.pathDelayUs + END_MARGIN_US) > segment.format.frames) {
            log("no done for song ${segment.uid}, ended by the tick")
            // The stop cuts nothing: it ends the slot alone, and what the slot rendered plays out.
            return@entry ended(segment)
        }
        lookAhead()
    }

    /** F-14: every decoded buffer goes but the song playing's and the next one's, by the files their slots read. */
    fun memoryWarning() {
        entry(::promoteIfStarted)
        graph.keepBuffers(setOfNotNull(current?.path ?: items.getOrNull(currentIndex)?.song?.path, next?.path ?: items.getOrNull(nextIndex())?.song?.path))
    }

    /**
     * Runs a call from outside (a public member or a done), then tells the listener what it did, in order, once its state
     * is final; the listener's own calls back in run inside it, and what they tell joins the same queue. A listener that
     * calls back on every call it is told never ends the queue; KJB's owners do not. On a throw, what is left is dropped:
     * an owner that throws may miss a call.
     */
    private fun <T> entry(body: () -> T): T {
        if (entered) return body()
        entered = true
        try {
            val result = body()
            while (told.isNotEmpty()) told.removeFirst().invoke(listener)
            return result
        } finally {
            told.clear()
            entered = false
            _rendering.value = graph.running
        }
    }

    private fun tell(call: SlotListener.() -> Unit) {
        told += call
    }

    private fun currentUid(): Long? = items.getOrNull(currentIndex)?.uid

    /** [segment]'s slot's last render when it is of the slot's last play and past the segment's start. */
    private fun rendered(segment: Segment): Render? =
        graph.lastRender(segment.slot)?.takeIf { playWhenReady && it.hostNs > playedAtNs[segment.slot] && it.frame >= 0 }

    private fun starting(): Boolean = current?.let { graph.running && !suppressed && graph.nowNs - playedAtNs[it.slot] < START_WITHIN_NS } == true

    /** Whether iOS stamps a render with when its buffer is out, an IO buffer on, not with when it ran: by the last stamps that told ([heard]). */
    private var stampsAhead = false

    /** While [stampsAhead], the stamps of the renders since that read as when they ran. */
    private val ranStamps = HashSet<Long>()

    /**
     * The frame of its song [segment] was at [agoUs] before now, at [rate]: [render]'s and the time since it ran, an IO
     * buffer at most, as a locked iPhone renders only each 93 ms. A stamp further ahead than a buffer counts no time since.
     */
    private fun heard(segment: Segment, render: Render, agoUs: Long): Long {
        val stampedUs = (graph.nowNs - render.hostNs) / 1_000
        val bufferUs = graph.ioBufferUs
        // The two are a whole buffer apart, so only a stamp more than half of one off tells. Ahead by that is never when it ran;
        // behind by that may be a stall's, so three renders in a row have to say it. One older than a buffer is always a stall's.
        if (stampedUs < -bufferUs / 2) {
            stampsAhead = true
            ranStamps.clear()
        } else if (graph.running && stampsAhead && stampedUs > bufferUs / 2 && stampedUs <= bufferUs) {
            ranStamps += render.hostNs
            stampsAhead = ranStamps.size < 3
        }
        val sinceUs = (if (stampsAhead) stampedUs + bufferUs else stampedUs).coerceIn(0, bufferUs)
        return segment.fromFrame + render.frame - ((agoUs - sinceUs) * segment.format.sampleRate * rate.toDouble() / 1_000_000).toLong()
    }

    /** The song after the one playing for the repeat mode: the same one for Repeat one, the first after the last for Repeat all. */
    private fun nextIndex(): Int = when {
        currentIndex !in items.indices -> -1
        repeat == Repeat.ONE -> currentIndex
        currentIndex < items.lastIndex -> currentIndex + 1
        repeat == Repeat.ALL -> 0
        else -> -1
    }

    /**
     * After the songs changed from [before], song [at] then: the song playing keeps its place in the new list and its slot,
     * a moved file read on from the file it opened; taken out, the next song after it that stayed plays from its start, as
     * Media3 goes on, or with none the queue ends at its last song. A next song scheduled that is no longer the next is
     * taken back and the new one scheduled.
     */
    private fun settle(before: List<Projected>, at: Int) {
        val uid = before.getOrNull(at)?.uid ?: return run { currentIndex = currentIndex.coerceAtMost(items.lastIndex) }
        val now = items.indexOfFirst { it.uid == uid }
        if (now < 0) {
            val stayed = before.drop(at + 1).firstOrNull { old -> items.any { it.uid == old.uid } }
            if (stayed != null) return start(items.indexOfFirst { it.uid == stayed.uid }, 0, uid)
            currentIndex = items.lastIndex
            currentUid()?.let { last -> tell { onSongStarted(last, lap = false, natural = false) } }
            return end()
        }
        currentIndex = now
        val waiting = next ?: return lookAhead()
        val wanted = items.getOrNull(nextIndex())
        if (wanted?.uid == waiting.uid && wanted.song.path == waiting.path) return
        graph.stop(waiting.slot)
        next = null
        lookAhead()
    }

    /** Song [at] from [positionMs], told as a song started when it is not [before]'s. */
    private fun start(at: Int, positionMs: Long, before: Long?) {
        drop()
        currentIndex = at
        heldMs = positionMs
        atItemEnd = false
        val uid = items[at].uid
        if (uid != before) tell { onSongStarted(uid, lap = false, natural = false) }
        if (playWhenReady) begin()
    }

    /** Plays from its place; paused at its song's end, on to the next song. */
    private fun goOn() = if (atItemEnd) onward() else begin()

    /**
     * The song playing scheduled on slot 0 from [heldMs], playing now, or only once let go while held ([campHold]); from its
     * end, it ended. One that cannot be read goes on to the next song, stops where it is, or waits for the Camp ([afterError]).
     */
    private fun begin() {
        val item = items.getOrNull(currentIndex) ?: return startHeld()
        val format = graph.open(item.song.path)
        if (format == null) {
            opened = null
            failedInARow++
            val at = nextIndex()
            tell { onError(SlotError.UNREADABLE, at) }
            when (val step = afterError(at, failedInARow, items.size, following())) {
                is AfterError.Skip -> start(step.index, 0, currentUid())
                AfterError.Stop -> setPlayWhenReady(false)
                AfterError.Wait -> startHeld()
            }
            return
        }
        val segment = Segment(0, item.uid, item.song.path, format, (heldMs * format.sampleRate / 1000).coerceIn(0, format.frames))
        current = segment
        if (segment.fromFrame == format.frames && !campHolding) return ended(segment)
        // Till [playAgain], or the hold let go: no render from before places it.
        playedAtNs[0] = graph.nowNs
        if (suppressed || segment.fromFrame == format.frames) return startHeld()
        graph.setGain(0, volume * campGain)
        graph.schedule(0, segment.path, segment.fromFrame) { entry { ended(segment) } }
        if (campHolding) {
            ready = segment
            graph.start()
            return
        }
        play(0, null)
        lookAhead()
    }

    private fun play(slot: Int, atNodeFrame: Long?) {
        playedAtNs[slot] = graph.nowNs
        startNode[slot] = graph.play(slot, atNodeFrame)
    }

    /**
     * Once the song playing is [NEXT_AHEAD_MS] from its end, the next song on the other slot from the node sample after its
     * last frame: by its last render, or by its start before one. A start not past the render by more than the IO buffer is
     * left to [ended], and a song that cannot be read to its turn, which tells the error.
     */
    private fun lookAhead() {
        val segment = current ?: return
        if (next != null || suppressed || campHolding || pauseAtEnd) return
        val at = nextIndex().takeIf { it >= 0 } ?: return
        val render = rendered(segment) ?: Render(0, startNode[segment.slot], 0)
        val sampleRate = segment.format.sampleRate
        val left = segment.format.frames - segment.fromFrame - render.frame
        if (left * 1000 / sampleRate > NEXT_AHEAD_MS * rate || left * 1_000_000 / sampleRate <= graph.ioBufferUs * rate) return
        val item = items[at]
        if (unreadable?.let { it.first === segment && it.second == item } == true) return
        val format = graph.open(item.song.path)
        if (format == null) {
            unreadable = segment to item
            return
        }
        val waiting = Segment(1 - segment.slot, item.uid, item.song.path, format, 0, followsOn = true)
        next = waiting
        graph.setGain(waiting.slot, volume * campGain)
        graph.schedule(waiting.slot, waiting.path, 0) { entry { ended(waiting) } }
        play(waiting.slot, render.nodeFrame + left)
    }

    /** The next song past its start (player time 0 or on) before the done of the one before came: it is the song playing. */
    private fun promoteIfStarted() {
        val waiting = next ?: return
        if (rendered(waiting) != null) promote(waiting)
    }

    /** [waiting] plays on from the boundary: the slot before stops, and it is told as started after the song that ended. */
    private fun promote(waiting: Segment) {
        val at = nextIndex()
        val uid = items[at].uid
        val lap = at == currentIndex
        current?.let { graph.stop(it.slot) }
        current = waiting
        next = null
        currentIndex = at
        heldMs = 0
        tell { onSongStarted(uid, lap, natural = true) }
        lookAhead()
    }

    /** [segment] played to its end: paused there for a live Camp, else on to the next song or the queue's end. */
    private fun ended(segment: Segment) {
        if (segment !== current) return
        if (!pauseAtEnd) return onward()
        heldMs = segment.format.frames * 1000 / segment.format.sampleRate
        drop()
        playWhenReady = false
        atItemEnd = true
        pausedAtEnd = true
        silence()
        if (nextIndex() < 0) tell { onEnded() }
    }

    /** On to the next song, already scheduled or started now, or the queue's end. */
    private fun onward() {
        val at = nextIndex()
        if (at < 0) return end()
        atItemEnd = false
        next?.let { return promote(it) }
        val uid = items[at].uid
        val lap = at == currentIndex
        currentIndex = at
        drop()
        heldMs = 0
        tell { onSongStarted(uid, lap, natural = true) }
        begin()
    }

    /** The queue played to its end with Repeat off: it stops at the last song's end and tells the owner, who parks it (G6). */
    private fun end() {
        val lastMs = current?.let { it.format.frames * 1000 / it.format.sampleRate } ?: heldMs
        drop()
        heldMs = lastMs
        atItemEnd = false
        silence()
        tell { onEnded() }
    }

    private fun applyGain() = listOfNotNull(current, next).forEach { graph.setGain(it.slot, volume * campGain) }

    private fun drop() {
        listOfNotNull(current, next).map { it.slot }.distinct().forEach(graph::stop)
        current = null
        next = null
        ready = null
    }

    private fun silence() {
        if (!sounded) return
        sounded = false
        tell { onPlayingChanged(false) }
    }
}

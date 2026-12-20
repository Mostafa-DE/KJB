package app.lyrify.player

/** A song's audio as the graph reads it ([NodeGraph.open]): [frames] long at [sampleRate] Hz, with [channels]. */
data class SongFormat(val sampleRate: Int, val channels: Int, val frames: Long)

/** A slot's last render: [frame] of its player time and [nodeFrame] of its node time (the render clock), at host time [hostNs]. */
data class Render(val frame: Long, val nodeFrame: Long, val hostNs: Long)

/**
 * The iPhone's audio graph as [SlotEngine] drives it, on the main thread: two player slots (0 and 1) into one mixer, then
 * the speed unit and the output. AvNodeGraph over AVAudioEngine on the iPhone, a fake in tests.
 */
interface NodeGraph {
    /** The format of the song at [path]; null when it cannot be read (a file gone or unreadable). */
    fun open(path: String): SongFormat?

    /** [path] from [fromFrame] to its end on [slot], from [atFrame] of the slot's player time; [done] once played, on the main thread. */
    fun schedule(slot: Int, path: String, fromFrame: Long, atFrame: Long, done: () -> Unit)

    /**
     * [slot] plays now (null), or from sample [atNodeFrame] of the other slot's node time ([Render.nodeFrame], at that
     * slot's song rate), mapped onto [slot]'s own: AVAudioPlayerNode.play(at:) with that AVAudioTime.
     */
    fun play(slot: Int, atNodeFrame: Long?)

    /** [slot] stops and drops what it holds; its player time starts again at 0. */
    fun stop(slot: Int)

    fun setGain(slot: Int, gain: Float)

    /** Speed [rate] and [pitch] (1: as recorded); with [keepPitch] off both change together (varispeed). */
    fun setRate(rate: Float, pitch: Float, keepPitch: Boolean)

    /** [slot]'s last render; null while it does not play. */
    fun lastRender(slot: Int): Render?

    /** From a render to the speaker: the output's latency, its IO buffer and the speed unit's own, in microseconds. */
    val pathDelayUs: Long

    val nowNs: Long

    /** Drops every decoded buffer but those of [paths] (F-14). */
    fun keepBuffers(paths: Set<String>)
}

/** Why a song could not be played. */
enum class SlotError { UNREADABLE }

/** What [SlotEngine] tells its owner: EngineListener's five calls, with a [SlotError] instead of Media3's exception. */
interface SlotListener {
    /** The song [uid] started: after the one before, after a jump, or again ([lap]); [natural] when the one before played to its end. */
    fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {}

    fun onSeeked(fromMs: Long, toMs: Long) {}

    fun onPlayingChanged(playing: Boolean) {}

    /** The last song ended with Repeat off. */
    fun onEnded() {}

    /** The song could not be played; [next] is the song it would play after it, -1 for none. */
    fun onError(error: SlotError, next: Int) {}
}

/**
 * Before its song's end, this long in time, the next song is scheduled on its slot. AVAudioPlayerNode cannot take back
 * one segment, only all of them, so a queue edit until then reaches the graph as nothing at all.
 */
const val NEXT_AHEAD_MS: Long = 5_000

/**
 * The iPhone's player over [graph] (design 6.3): the songs [loaded] as the queue bridge hands them, the song playing on a
 * slot and the next one scheduled after it on the same slot, gapless, or on the other slot from the boundary's host time
 * when its sample rate or channel count differs. At the queue's end it waits at the first song, paused, unless a live
 * Camp's follower drives it ([following]); a song that cannot be read is skipped as [afterError] says. Main thread only;
 * [tick] at least every second while it plays.
 */
class SlotEngine(
    private val graph: NodeGraph,
    private val listener: SlotListener,
    private val following: () -> Boolean = { false },
) : PlayerPort {
    /** What a slot holds of song [uid]: from its [fromFrame] on, from [atFrame] of the slot's player time. */
    private class Segment(val slot: Int, val uid: Long, val path: String, val format: SongFormat, val fromFrame: Long, val atFrame: Long)

    private var items: List<Projected> = emptyList()
    private var current: Segment? = null
    private var next: Segment? = null

    /** Where the song is while no render places it: paused, or since a seek or a load till the slot renders. */
    private var heldMs = 0L
    private var startedAtNs = 0L
    private var sounded = false
    private var failedInARow = 0
    private var repeat = Repeat.OFF
    private var rate = 1f

    override val loaded: List<Long> get() = items.map { it.uid }

    override var index: Int = -1
        private set

    var playWhenReady: Boolean = false
        private set

    /** Whether it sounds: playing, and rendered since the last seek or load. */
    val isPlaying: Boolean get() = playWhenReady && current?.let { rendered(it) } != null

    var volume: Float = 1f
        set(value) {
            field = value
            listOfNotNull(current, next).forEach { graph.setGain(it.slot, value) }
        }

    /** The sample heard now: the last render less the path's delay, which at [rate] is that much more of the song. */
    override val positionMs: Long
        get() {
            val segment = current ?: return heldMs
            val render = rendered(segment) ?: return heldMs
            val sampleRate = segment.format.sampleRate
            val heard = render.frame - (graph.pathDelayUs * sampleRate * rate.toDouble() / 1_000_000).toLong()
            return (segment.fromFrame + heard - segment.atFrame).coerceIn(segment.fromFrame, segment.format.frames) * 1000 / sampleRate
        }

    override fun load(items: List<Projected>, index: Int, positionMs: Long) {
        val before = currentUid()
        this.items = items
        failedInARow = 0
        if (items.isEmpty() || index < 0) {
            drop()
            this.index = -1
            heldMs = 0
            silence()
            return
        }
        start(index, positionMs, before)
    }

    override fun apply(edit: Edit) = applyAll(listOf(edit))

    override fun applyAll(edits: List<Edit>) {
        val before = items
        val at = index
        items = edits.fold(items, ::edited)
        settle(before, at)
    }

    override fun seek(index: Int, positionMs: Long) {
        if (index !in items.indices) return
        val from = this.positionMs
        val same = index == this.index
        start(index, positionMs, currentUid())
        if (same) listener.onSeeked(from, positionMs)
    }

    fun setPlayWhenReady(play: Boolean) {
        if (play == playWhenReady) return
        if (!play) heldMs = positionMs
        playWhenReady = play
        if (play) {
            begin()
        } else {
            drop()
            silence()
        }
    }

    fun setRepeat(repeat: Repeat) {
        this.repeat = repeat
        settle(items, index)
    }

    /** Speed and pitch ([NodeGraph.setRate]); a next song waiting on the other slot is taken back, its start timed at the old rate. */
    fun setSpeed(speed: Float, pitch: Float, keepPitch: Boolean) {
        rate = speed
        graph.setRate(speed, pitch, keepPitch)
        val waiting = next ?: return
        if (waiting.slot != current?.slot) takeBack(waiting)
    }

    /** Tells a change of [isPlaying], and schedules the next song once the one playing is [NEXT_AHEAD_MS] from its end. */
    fun tick() {
        val playing = isPlaying
        if (playing != sounded) {
            sounded = playing
            listener.onPlayingChanged(playing)
        }
        val segment = current ?: return
        val render = rendered(segment) ?: return
        failedInARow = 0
        val end = segment.atFrame + segment.format.frames - segment.fromFrame
        if (next == null && (end - render.frame) * 1000 / segment.format.sampleRate <= NEXT_AHEAD_MS * rate) scheduleNext(segment, render, end)
    }

    /** F-14: every decoded buffer goes but the song playing's and the next one's. */
    fun memoryWarning() {
        graph.keepBuffers(setOfNotNull(items.getOrNull(index)?.song?.path, items.getOrNull(nextIndex())?.song?.path))
    }

    private fun currentUid(): Long? = items.getOrNull(index)?.uid

    private fun rendered(segment: Segment): Render? = graph.lastRender(segment.slot)?.takeIf { playWhenReady && it.hostNs > startedAtNs }

    /** The song after the one playing for the repeat mode: the same one for Repeat one, the first after the last for Repeat all. */
    private fun nextIndex(): Int = when {
        index !in items.indices -> -1
        repeat == Repeat.ONE -> index
        index < items.lastIndex -> index + 1
        repeat == Repeat.ALL -> 0
        else -> -1
    }

    private fun edited(list: List<Projected>, edit: Edit): List<Projected> = when (edit) {
        is Edit.Remove -> list.subList(0, edit.at) + list.subList(edit.at + edit.count, list.size)
        is Edit.Insert -> list.subList(0, edit.at) + edit.items + list.subList(edit.at, list.size)
        is Edit.Move -> list.toMutableList().apply { add(edit.to, removeAt(edit.from)) }
        is Edit.Replace -> list.toMutableList().apply { set(edit.at, edit.item) }
        is Edit.Refresh -> list.toMutableList().apply { edit.items.forEachIndexed { offset, item -> set(edit.at + offset, item) } }
    }

    /**
     * After the songs changed from [before], song [at] then: the song playing keeps its place in the new list, read again
     * from a new path; taken out, the next song after it that stayed plays from its start, as Media3 goes on. A next song
     * scheduled that is no longer the next is taken back.
     */
    private fun settle(before: List<Projected>, at: Int) {
        val uid = before.getOrNull(at)?.uid ?: return run { index = index.coerceAtMost(items.lastIndex) }
        val now = items.indexOfFirst { it.uid == uid }
        if (now < 0) {
            val stayed = before.drop(at + 1).firstOrNull { old -> items.any { it.uid == old.uid } }
            if (stayed != null) return start(items.indexOfFirst { it.uid == stayed.uid }, 0, uid)
            index = items.lastIndex
            return end()
        }
        index = now
        val segment = current ?: return
        if (items[now].song.path != segment.path) return restart()
        val waiting = next ?: return
        val wanted = items.getOrNull(nextIndex())
        if (wanted?.uid == waiting.uid && wanted.song.path == waiting.path) return
        if (waiting.slot == segment.slot) restart() else takeBack(waiting)
    }

    private fun takeBack(waiting: Segment) {
        graph.stop(waiting.slot)
        next = null
    }

    /** The song playing scheduled again from where it is heard: its slot cannot take back the next song alone. */
    private fun restart() {
        val at = positionMs
        drop()
        heldMs = at
        begin()
    }

    /** Song [at] from [positionMs], told as a song started when it is not [before]'s. */
    private fun start(at: Int, positionMs: Long, before: Long?) {
        drop()
        index = at
        heldMs = positionMs
        val uid = items[at].uid
        if (uid != before) listener.onSongStarted(uid, lap = false, natural = false)
        if (playWhenReady) begin()
    }

    /** The song playing scheduled on slot 0 from [heldMs], playing now. */
    private fun begin() {
        val item = items.getOrNull(index) ?: return
        val format = graph.open(item.song.path) ?: return failed()
        val segment = Segment(0, item.uid, item.song.path, format, (heldMs * format.sampleRate / 1000).coerceIn(0, format.frames), 0)
        current = segment
        graph.setGain(0, volume)
        graph.schedule(0, segment.path, segment.fromFrame, 0) { ended(segment) }
        startedAtNs = graph.nowNs
        graph.play(0, null)
    }

    /**
     * The next song, on the slot of [segment] right after its [end] frame when their formats match, else on the other slot
     * from the host time of that boundary (its render's, on by the frames left at the rate). One that cannot be read is
     * left for its turn, which tells the error.
     */
    private fun scheduleNext(segment: Segment, render: Render, end: Long) {
        val at = nextIndex().takeIf { it >= 0 } ?: return
        val item = items[at]
        val format = graph.open(item.song.path) ?: return
        val sameSlot = format.sampleRate == segment.format.sampleRate && format.channels == segment.format.channels
        val slot = if (sameSlot) segment.slot else 1 - segment.slot
        val waiting = Segment(slot, item.uid, item.song.path, format, 0, if (sameSlot) end else 0)
        next = waiting
        graph.setGain(slot, volume)
        graph.schedule(slot, waiting.path, 0, waiting.atFrame) { ended(waiting) }
        if (!sameSlot) graph.play(slot, render.nodeFrame + end - render.frame)
    }

    /** [segment] played to its end: on to the next song, already scheduled or started now, or the queue's end. */
    private fun ended(segment: Segment) {
        if (segment !== current) return
        val from = index
        val at = nextIndex()
        if (at < 0) return end()
        val waiting = next
        index = at
        listener.onSongStarted(items[at].uid, lap = at == from, natural = true)
        if (waiting != null) {
            if (waiting.slot != segment.slot) graph.stop(segment.slot)
            current = waiting
            next = null
        } else {
            drop()
            heldMs = 0
            begin()
        }
    }

    /** The queue played to its end with Repeat off: told, then it waits at its first song, paused, but for a Camp's follower. */
    private fun end() {
        val lastMs = current?.let { it.format.frames * 1000 / it.format.sampleRate } ?: heldMs
        drop()
        heldMs = lastMs
        silence()
        listener.onEnded()
        if (following() || items.isEmpty()) return
        playWhenReady = false
        start(0, 0, currentUid())
    }

    /** After an unreadable song: on to the next one, stopped where it is, or waiting for the Camp ([afterError]). */
    private fun failed() {
        failedInARow++
        val at = nextIndex()
        listener.onError(SlotError.UNREADABLE, at)
        when (val step = afterError(at, failedInARow, items.size, following())) {
            is AfterError.Skip -> start(step.index, 0, currentUid())
            AfterError.Stop -> setPlayWhenReady(false)
            AfterError.Wait -> Unit
        }
    }

    private fun drop() {
        listOfNotNull(current, next).map { it.slot }.distinct().forEach(graph::stop)
        current = null
        next = null
    }

    private fun silence() {
        if (!sounded) return
        sounded = false
        listener.onPlayingChanged(false)
    }
}

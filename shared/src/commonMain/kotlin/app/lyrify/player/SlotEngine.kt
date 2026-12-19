package app.lyrify.player

/** A song's audio as the graph reads it ([NodeGraph.open]): [frames] long at [sampleRate] Hz, with [channels]. */
data class SongFormat(val sampleRate: Int, val channels: Int, val frames: Long)

/** A slot's last render: [frame] of its player time, at host time [hostNs]. */
data class Render(val frame: Long, val hostNs: Long)

/**
 * The iPhone's audio graph as [SlotEngine] drives it, on the main thread: two player slots (0 and 1) into one mixer, then
 * the speed unit and the output. AvNodeGraph over AVAudioEngine on the iPhone, a fake in tests.
 */
interface NodeGraph {
    /** The format of the song at [path]; null when it cannot be read (a file gone or unreadable). */
    fun open(path: String): SongFormat?

    /** [path] from [fromFrame] to its end on [slot], from [atFrame] of the slot's player time; [done] once played, on the main thread. */
    fun schedule(slot: Int, path: String, fromFrame: Long, atFrame: Long, done: () -> Unit)

    /** [slot] plays from host time [atHostNs]; null: now. */
    fun play(slot: Int, atHostNs: Long?)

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

/** What [SlotEngine] tells its owner: EngineListener's calls, with a [SlotError] instead of Media3's exception. */
interface SlotListener {
    fun onChanged() {}

    /** The song [uid] started: after the one before, after a jump, or again ([lap]); [natural] when the one before played to its end. */
    fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {}

    fun onSeeked(fromMs: Long, toMs: Long) {}

    fun onPlayingChanged(playing: Boolean) {}

    /** The last song ended with Repeat off. */
    fun onEnded() {}

    /** The song could not be played; [next] is the song it would play after it, -1 for none. */
    fun onError(error: SlotError, next: Int) {}
}

/** The iPhone's player over [graph]. Main thread only; [tick] at least every second while it plays. */
class SlotEngine(
    private val graph: NodeGraph,
    private val listener: SlotListener,
    private val following: () -> Boolean = { false },
) : PlayerPort {
    override val loaded: List<Long> = emptyList()
    override val index: Int = -1
    override val positionMs: Long = 0
    val playWhenReady: Boolean = false
    val isPlaying: Boolean = false
    var volume: Float = 1f

    override fun load(items: List<Projected>, index: Int, positionMs: Long) = Unit

    override fun apply(edit: Edit) = Unit

    override fun seek(index: Int, positionMs: Long) = Unit

    fun setPlayWhenReady(play: Boolean) = Unit

    fun setRepeat(repeat: Repeat) = Unit

    fun setSpeed(speed: Float, pitch: Float, keepPitch: Boolean) = Unit

    fun tick() = Unit

    fun memoryWarning() = Unit
}

@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package app.lyrify.player

import app.lyrify.tags.PayloadHash
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import okio.Path
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioFile
import platform.AVFAudio.AVAudioFormat
import platform.AVFAudio.AVAudioMixerNode
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioPlayerNodeCompletionDataPlayedBack
import platform.AVFAudio.AVAudioPlayerNodeCompletionDataRendered
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioTime
import platform.AVFAudio.AVAudioUnitEQ
import platform.AVFAudio.AVAudioUnitEffect
import platform.AVFAudio.AVAudioUnitTimePitch
import platform.AVFAudio.AVAudioUnitVarispeed
import platform.AVFAudio.IOBufferDuration
import platform.AVFAudio.outputLatency
import platform.AudioToolbox.AudioComponentDescription
import platform.AudioToolbox.kAudioUnitManufacturer_Apple
import platform.AudioToolbox.kAudioUnitSubType_PeakLimiter
import platform.AudioToolbox.kAudioUnitType_Effect
import platform.Foundation.NSError
import platform.Foundation.NSLog
import platform.Foundation.NSURL
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.clock_gettime_nsec_np
import platform.posix.usleep
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.time.TimeSource

/** What the graph and the player did, in order, for the tests that ask why. Main thread only. */
internal val whyTold = mutableListOf<String>()

/**
 * [NodeGraph] over AVAudioEngine: two player nodes, each through a mixer of its own, into one mixer, then time pitch,
 * varispeed, the equalizer (flat until EqProfiles come, I3-D7), Apple's peak limiter and the output. Segments are read from
 * their files as they play. Main thread only.
 *
 * Both nodes are connected at one [rate]: the song's when nothing else plays, and a next song of another rate is converted
 * by its node, so 48 kHz songs after a 44.1 kHz one stay converted till a pause, a seek or a jump. A node drops the channels
 * it is not connected with, a surround song's centre too, so it is connected in all of the song's and its mixer folds them
 * down to stereo; mono comes as stereo, as a mixer would play it 3 dB down. Nodes of one rate share a clock, so a start is
 * exact; a node of another rate counts up to a sample too many each render while it waits, and lands early. A slot's times
 * here count its song's frames from its last play, so its node time is its player time.
 *
 * The clock is the slot's mixer. A start needs its time and its node's to agree, also after the node stopped: they do
 * offline, and I6 checks it on a phone. An engine started again may go on with its time or begin at 0, and tells the old
 * one, or none, till it renders: no sample is kept across a start.
 */
internal class AvNodeGraph(
    /** Today's file of a song's path; null for none. */
    private val fileOf: (String) -> Path?,
    private val engine: AVAudioEngine = AVAudioEngine(),
    /** A millisecond in which the engine may render. */
    private val pause: () -> Unit = { usleep(1_000u) },
) : NodeGraph {
    /** [file]'s song, at [path]: [frames] from [first] on, without an MP3's encoder delay and padding. */
    private class Source(val path: String, val file: AVAudioFile, val first: Long, val frames: Long) {
        val rate: Double = file.processingFormat.sampleRate
    }

    private class Slot(val node: AVAudioPlayerNode, val mixer: AVAudioMixerNode) {
        var source: Source? = null
            set(value) {
                field = value
                value?.let { last = it }
            }

        /** The song it played last, stopped or not. */
        var last: Source? = null
            private set

        /** Bumped by every stop: a done of before is dropped. */
        var generation = 0

        /** The node sample its last play starts on; null while it does not play, and once the engine stopped since. */
        var start: Long? = null

        /** The engine ran since its segment was scheduled: stopped now, it took the segment with it, and [play] and [start] leave it stopped till that is scheduled anew. */
        var ran = false

        /** Its clock as it was asked to play: nothing rendered since while it tells the same. */
        var askedAt: Long? = null

        val clock: Long? get() = mixer.lastRenderTime?.takeIf { it.sampleTimeValid }?.sampleTime
    }

    private val slots = List(2) { Slot(AVAudioPlayerNode(), AVAudioMixerNode()) }
    private val songs = AVAudioMixerNode()
    private val timePitch = AVAudioUnitTimePitch()
    private val varispeed = checkNotNull(AVAudioUnitVarispeed.new())
    private val equalizer = AVAudioUnitEQ(EQ_BANDS)
    private val limiter = AVAudioUnitEffect(
        cValue<AudioComponentDescription> {
            componentType = kAudioUnitType_Effect
            componentSubType = kAudioUnitSubType_PeakLimiter
            componentManufacturer = kAudioUnitManufacturer_Apple
        },
    )

    /** The rate both nodes are connected at. */
    private var rate = MIX_RATE

    /** The clocks as the engine started or the nodes were connected: they tell the time before it, or none, till each one changed. */
    private var stale: List<Long?>? = null

    /** The song [open] read last, for the [schedule] after it or an [open] of it again: a file gone in between still plays. */
    private var opened: Source? = null

    init {
        val chain = listOf(songs, timePitch, varispeed, equalizer, limiter)
        (slots.flatMap { listOf(it.node, it.mixer) } + chain).forEach(engine::attachNode)
        (chain + engine.mainMixerNode).zipWithNext { from, to -> engine.connect(from, to, stereo(MIX_RATE)) }
        connect(MIX_RATE)
    }

    override fun open(path: String): SongFormat? = read(path)?.let { source ->
        opened = source
        SongFormat(source.rate.toInt(), source.frames)
    }

    override fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit) {
        val source = opened?.takeIf { it.path == path } ?: read(path) ?: return
        opened = null
        if (source.rate != rate && slots[1 - slot].source == null) connect(source.rate)
        val held = slots[slot]
        val format = source.file.processingFormat.channelLayout?.takeIf { source.file.processingFormat.channelCount > 2u }
            ?.let { AVAudioFormat(standardFormatWithSampleRate = rate, channelLayout = it) } ?: stereo(rate)
        if (held.node.outputFormatForBus(0u) != format) engine.connect(held.node, held.mixer, format)
        held.source = source
        held.ran = engine.running
        val generation = held.generation
        whyTold += "scheduled $slot from $fromFrame"
        // .dataPlayedBack is never told while the engine renders by hand (tests).
        val told = if (engine.isInManualRenderingMode()) AVAudioPlayerNodeCompletionDataRendered else AVAudioPlayerNodeCompletionDataPlayedBack
        held.node.scheduleSegment(source.file, source.first + fromFrame, (source.frames - fromFrame).toUInt(), null, told) { _ ->
            val came = TimeSource.Monotonic.markNow()
            dispatch_async(dispatch_get_main_queue()) {
                whyTold += "DONE $slot from $fromFrame, stopped since ${held.generation != generation}, rendered ${lastRender(slot)?.frame} of ${source.frames - fromFrame}, came ${came.elapsedNow().inWholeMicroseconds} us ago"
                // The engine's own stop runs this too: the slot then tells no render, started again or not.
                if (held.generation == generation && lastRender(slot) != null) done()
            }
        }
    }

    /**
     * An engine that does not start, renders nothing or stopped since [slot]'s schedule plays nothing: SlotEngine then stays on
     * the song at its place, asked to play but not playing, till iOS's notice of the stop, another Play, a seek or another
     * song tries again. A next song waits with it, as one to start after a song that does not play has no start.
     */
    override fun play(slot: Int, atNodeFrame: Long?): Long {
        val held = slots[slot]
        val start = if (atNodeFrame != null) {
            val other = slots[1 - slot]
            val otherStart = other.start ?: return 0
            val otherSource = other.source ?: return 0
            otherStart + clocksApart(held::clock, other::clock, pause) + ceil(atNodeFrame * rate / otherSource.rate).toLong()
        } else {
            if (!rendering(lost = held.ran)) return 0
            // Two IO buffers on, as a render may run meanwhile.
            (held.clock ?: return 0) + ceil(2 * AVAudioSession.sharedInstance().IOBufferDuration * rate * speed()).toLong()
        }
        // iOS stops the engine by itself, and playAtTime throws on a stopped one.
        if (!engine.running) return 0
        held.start = start
        held.askedAt = held.clock
        whyTold += "plays $slot at $start, clock ${held.clock}"
        held.node.playAtTime(AVAudioTime(sampleTime = start, atRate = rate))
        return 0
    }

    override fun stop(slot: Int) {
        val held = slots[slot]
        if (held.source != null) whyTold += "stopped $slot, rendered ${lastRender(slot)?.frame}"
        held.generation++
        held.start = null
        held.source = null
        held.ran = false
        held.node.stop()
    }

    override fun setGain(slot: Int, gain: Float) {
        slots[slot].node.volume = gain
    }

    override fun setRate(rate: Float, pitch: Float, keepPitch: Boolean) {
        timePitch.rate = if (keepPitch) rate else 1f
        timePitch.pitch = if (keepPitch) CENTS_PER_OCTAVE * log2(pitch) else 0f
        varispeed.rate = if (keepPitch) 1f else rate
    }

    override fun lastRender(slot: Int): Render? {
        val held = slots[slot]
        val start = held.start ?: return null
        val source = held.source ?: return null
        if (held.clock == held.askedAt) return null
        val time = held.node.lastRenderTime?.takeIf { it.sampleTimeValid } ?: return null
        val frame = floor((time.sampleTime - start) * source.rate / rate).toLong()
        return Render(frame, frame, if (time.hostTimeValid) (AVAudioTime.secondsForHostTime(time.hostTime) * 1e9).toLong() else nowNs)
    }

    /** The time pitch unit reads ahead of what it gives out, and its latency does not say so (it says 0). */
    override val pathDelayUs: Long
        get() {
            val ahead = (LOOK_AHEAD + LOOK_AHEAD_AT_RATE * timePitch.rate) / (MIX_RATE * speed())
            val units = listOf(timePitch, varispeed, equalizer, limiter).sumOf { it.latency }
            return ((AVAudioSession.sharedInstance().outputLatency + ahead + units) * 1_000_000).toLong() + ioBufferUs
        }

    override val ioBufferUs: Long get() = (AVAudioSession.sharedInstance().IOBufferDuration * 1_000_000).toLong()

    override val nowNs: Long get() = clock_gettime_nsec_np(CLOCK_UPTIME_RAW.toUInt()).toLong()

    override val running: Boolean get() = engine.running

    override fun start(): Boolean = rendering(lost = slots.any { it.ran })

    override fun rest() = engine.pause()

    /** After a media services reset too: Apple asks that the orphaned objects go, whatever errors that gives (QA1749). */
    override fun release() {
        slots.indices.forEach(::stop)
        engine.stop()
    }

    /** Nothing to drop: no decoded buffer is kept here. */
    override fun keepBuffers(paths: Set<String>) = Unit

    /**
     * [path]'s song from its file now, asked for again when it did not open, as Save moves a Camp's meanwhile; one whose file
     * is gone, a Camp's once the Camp ended, from the file a slot opened, unless the other slot still plays from that, or the
     * one [open] read last, as in a call, where no slot takes it.
     */
    private fun read(path: String): Source? {
        val at = fileOf(path)
        return at?.let { read(path, it) }
            ?: fileOf(path)?.takeIf { it != at }?.let { read(path, it) }
            ?: slots.mapNotNull { it.last }.firstOrNull { gone -> gone.path == path && slots.none { it.source === gone } }
            ?: opened?.takeIf { it.path == path }
    }

    private fun read(path: String, at: Path): Source? {
        val file = try {
            AVAudioFile(forReading = NSURL.fileURLWithPath(at.toString()), error = null)
        } catch (_: NullPointerException) {
            return null // safe: how an initializer that failed reads in Kotlin; SlotEngine tells the song unreadable
        }
        // iOS trims AAC but not MP3. One it did trim would hardly be whole MPEG frames (1 in 576 is by chance).
        val trim = if (file.length % MPEG_FRAMES == 0L) PayloadHash.mp3Gapless(at) else null
        return Source(path, file, trim?.delay?.toLong() ?: 0, file.length - (trim?.let { it.delay + it.padding } ?: 0)).takeIf { it.frames > 0 }
    }

    private fun connect(rate: Double) {
        this.rate = rate
        slots.forEachIndexed { bus, slot ->
            engine.connect(slot.mixer, songs, 0u, bus.toULong(), stereo(rate))
            engine.connect(slot.node, slot.mixer, stereo(rate))
        }
        stale = slots.map { it.clock }
    }

    /**
     * Whether the engine runs, started if it did not, and its clocks tell the time now. Stopped with a segment [lost] to that it
     * stays so: the slot would count a song nobody hears, and iOS's notice of the stop, which plays on, find it running.
     */
    private fun rendering(lost: Boolean): Boolean {
        if (!engine.running) {
            if (lost) return false
            val started = memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                engine.startAndReturnError(error.ptr).also { if (!it) NSLog("KJB: player engine not started (${error.value?.code})") }
            }
            if (!started) return false
            slots.forEach {
                it.start = null
                it.ran = it.source != null
            }
            // A node tells its time from the render after it was first asked on.
            slots.forEach { it.node.lastRenderTime }
            stale = slots.map { it.clock }
        }
        val before = stale ?: return true
        if (tellNewTime(before, { slots.map { it.clock } }, engine::running, pause)) {
            stale = null
            return true
        }
        NSLog("KJB: player engine stopped before it rendered, or nothing in $FIRST_RENDER_MS ms")
        engine.stop()
        return false
    }

    private fun speed(): Double = timePitch.rate.toDouble() * varispeed.rate

    private fun stereo(rate: Double) = AVAudioFormat(standardFormatWithSampleRate = rate, channels = 2u)

    private companion object {
        /** The mixer's rate and all after it, most iPhone outputs' own; the main mixer converts for another. */
        const val MIX_RATE = 48_000.0
        const val EQ_BANDS = 10uL
        const val CENTS_PER_OCTAVE = 1_200f

        /** Both MPEG layer 3 frame sizes, 1152 and 576 samples, are multiples of it. */
        const val MPEG_FRAMES = 576L

        /** What the time pitch unit reads ahead, in [MIX_RATE] samples of the song: this, and this much more at its rate. SlotFollowTest has copies. */
        const val LOOK_AHEAD = 2_048
        const val LOOK_AHEAD_AT_RATE = 1_536
    }
}

private const val FIRST_RENDER_MS = 500

/**
 * Whether [clocks] tell a new time, each another than in [before], within [FIRST_RENDER_MS] [pause]s and while the engine is
 * [running]. One that told nothing before may tell the old time first: it has to change once more.
 */
internal fun tellNewTime(before: List<Long?>, clocks: () -> List<Long?>, running: () -> Boolean, pause: () -> Unit): Boolean {
    var old = before
    repeat(FIRST_RENDER_MS) {
        if (!running()) return false
        val told = clocks()
        if (told.zip(old).all { (now, was) -> now != null && was != null && now != was }) return true
        old = old.zip(told) { was, now -> was ?: now }
        pause()
    }
    return false
}

/**
 * How far the clock [held] is ahead of [other]: a render between their two connects leaves them apart, one between two reads
 * only seems to. So a read counts when [held] did not move in it and the next such read says the same; with none, the last one.
 */
internal fun clocksApart(held: () -> Long?, other: () -> Long?, pause: () -> Unit): Long {
    var apart = 0L
    var told: Long? = null
    repeat(APART_READS) {
        val at = held() ?: return 0
        apart = at - (other() ?: return 0)
        if (held() == at) {
            if (apart == told) return apart
            told = apart
        }
        pause()
    }
    NSLog("KJB: no two reads of the player's clocks agree, $apart apart in the last")
    return apart
}

private const val APART_READS = 5

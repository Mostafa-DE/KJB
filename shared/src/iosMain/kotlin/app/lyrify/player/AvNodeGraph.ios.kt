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
import platform.AVFAudio.AVAudioNode
import platform.AVFAudio.AVAudioPlayerNode
import platform.AVFAudio.AVAudioPlayerNodeCompletionCallbackType
import platform.AVFAudio.AVAudioPlayerNodeCompletionDataPlayedBack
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

/**
 * [NodeGraph] over AVAudioEngine: two player nodes, each through a mixer of its own, into one mixer, then time pitch, varispeed, the equalizer (flat until
 * EqProfiles come, I3-D7), Apple's peak limiter and the output. Segments are read from their files as they play. Main
 * thread only.
 *
 * Both nodes are connected at one [rate]: the song's when nothing else plays, and a next song of another rate is converted by
 * its node. A node drops the channels it is not connected with, a surround song's centre too, so it is connected in all of
 * the song's and its mixer folds them down to stereo; mono comes as stereo, as a mixer would play it 3 dB down. Nodes of one rate share a clock, so a start is exact; a node of another rate counts up to a
 * sample too many each render while it waits, and lands early. A slot's times here count its song's frames from its last
 * play, so its node time is its player time.
 */
internal class AvNodeGraph(
    /** Today's file of a song's path; null for none. */
    private val fileOf: (String) -> Path?,
    private val engine: AVAudioEngine = AVAudioEngine(),
    /** When a segment counts as done: heard. An engine rendering by hand never tells that, so its tests pass .dataRendered. */
    private val doneOn: AVAudioPlayerNodeCompletionCallbackType = AVAudioPlayerNodeCompletionDataPlayedBack,
) : NodeGraph {
    /** [file]'s song: [frames] from [first] on, without an MP3's encoder delay and padding. */
    private class Source(val file: AVAudioFile, val first: Long, val frames: Long) {
        val rate: Double = file.processingFormat.sampleRate
    }

    private class Slot(val node: AVAudioPlayerNode, val mixer: AVAudioMixerNode) {
        var source: Source? = null

        /** Bumped by every stop: a done of before is dropped. */
        var generation = 0

        /** The node sample its last play starts on; null while it does not play. */
        var start: Long? = null

        /** The mixer's sample as it was asked to play: a render up to it is an older one. */
        var askedAt = 0L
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

    /** The rate both nodes are connected at, and the mixer's sample as they were. */
    private var rate = MIX_RATE
    private var connectedAt = 0L

    /** The song [open] read last, for the [schedule] after it: a file gone in between still plays. */
    private var opened: Pair<String, Source>? = null

    init {
        val chain = listOf(songs, timePitch, varispeed, equalizer, limiter)
        (slots.flatMap { listOf(it.node, it.mixer) } + chain).forEach(engine::attachNode)
        (chain + engine.mainMixerNode).zipWithNext { from, to -> engine.connect(from, to, stereo(MIX_RATE)) }
        connect(MIX_RATE)
    }

    override fun open(path: String): SongFormat? = read(path)?.let { source ->
        opened = path to source
        SongFormat(source.rate.toInt(), source.frames)
    }

    override fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit) {
        val source = opened?.takeIf { it.first == path }?.second ?: read(path) ?: return
        opened = null
        if (source.rate != rate && slots[1 - slot].source == null) connect(source.rate)
        val held = slots[slot]
        val format = source.file.processingFormat.channelLayout?.takeIf { source.file.processingFormat.channelCount > 2u }
            ?.let { AVAudioFormat(standardFormatWithSampleRate = rate, channelLayout = it) } ?: stereo(rate)
        if (held.node.outputFormatForBus(0u) != format) engine.connect(held.node, held.mixer, format)
        held.source = source
        val generation = held.generation
        val count = source.frames - fromFrame
        held.node.scheduleSegment(source.file, source.first + fromFrame, count.toUInt(), null, doneOn) { _ ->
            dispatch_async(dispatch_get_main_queue()) {
                // The engine's own stop runs this too: the slot is then not near its end, or renders nothing.
                val at = lastRender(slot)?.frame ?: return@dispatch_async
                if (held.generation == generation && at >= count - source.rate / 10) done()
            }
        }
    }

    override fun play(slot: Int, atNodeFrame: Long?): Long {
        val held = slots[slot]
        if (!running()) return 0
        val other = slots[1 - slot]
        val now = mixed()
        // The nodes share a clock: the other's tells the time while this one has not rendered since it was connected.
        val last = if (now > connectedAt) held.node.sample() ?: other.node.sample() else null
        val otherStart = other.start
        val otherSource = other.source
        val start = if (atNodeFrame != null && otherStart != null && otherSource != null) {
            // A render between the two connects leaves the nodes a buffer apart; one between these two reads does not count.
            val otherLast = other.node.sample()
            val apart = if (last != null && otherLast != null && held.node.sample() == last) last - otherLast else 0
            otherStart + apart + ceil(atNodeFrame * rate / otherSource.rate).toLong()
        } else {
            // A node counts on from the mixer's sample as it is connected. Two IO buffers on, as a render may run meanwhile.
            (last ?: connectedAt) + ceil(2 * AVAudioSession.sharedInstance().IOBufferDuration * rate * speed()).toLong()
        }
        held.start = start
        held.askedAt = now
        held.node.playAtTime(AVAudioTime(sampleTime = start, atRate = rate))
        return 0
    }

    override fun stop(slot: Int) {
        val held = slots[slot]
        held.generation++
        held.start = null
        held.source = null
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
        if (mixed() <= held.askedAt) return null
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

    /** Nothing to drop: no decoded buffer is kept here. */
    override fun keepBuffers(paths: Set<String>) = Unit

    private fun read(path: String): Source? {
        val at = fileOf(path) ?: return null
        val file = try {
            AVAudioFile(forReading = NSURL.fileURLWithPath(at.toString()), error = null)
        } catch (_: NullPointerException) {
            return null // safe: how an initializer that failed reads in Kotlin; SlotEngine tells the song unreadable
        }
        // iOS trims AAC but not MP3. One it did trim is no longer whole MPEG frames.
        val trim = if (file.length % MPEG_FRAMES == 0L) PayloadHash.mp3Gapless(at) else null
        return Source(file, trim?.delay?.toLong() ?: 0, file.length - (trim?.let { it.delay + it.padding } ?: 0)).takeIf { it.frames > 0 }
    }

    private fun connect(rate: Double) {
        connectedAt = mixed()
        this.rate = rate
        slots.forEachIndexed { bus, slot ->
            engine.connect(slot.mixer, songs, 0u, bus.toULong(), stereo(rate))
            engine.connect(slot.node, slot.mixer, stereo(rate))
        }
    }

    /** Whether the engine runs, started if it did not. */
    private fun running(): Boolean {
        if (engine.running) return true
        val started = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            engine.startAndReturnError(error.ptr).also { if (!it) NSLog("KJB: player engine not started (${error.value?.code})") }
        }
        if (!started) return false
        // A node tells its time from the render after it was first asked on.
        slots.forEach { it.node.lastRenderTime }
        var waited = 0
        while (!engine.isInManualRenderingMode() && songs.sample() == null && waited++ < FIRST_RENDER_MS) usleep(1_000u)
        return true
    }

    private fun mixed(): Long = songs.sample() ?: 0

    private fun speed(): Double = timePitch.rate.toDouble() * varispeed.rate

    private fun AVAudioNode.sample(): Long? = lastRenderTime?.takeIf { it.sampleTimeValid }?.sampleTime

    private fun stereo(rate: Double) = AVAudioFormat(standardFormatWithSampleRate = rate, channels = 2u)

    private companion object {
        /** The mixer's rate and all after it, most iPhone outputs' own; the main mixer converts for another. */
        const val MIX_RATE = 48_000.0
        const val EQ_BANDS = 10uL
        const val CENTS_PER_OCTAVE = 1_200f

        /** Both MPEG layer 3 frame sizes, 1152 and 576 samples, are multiples of it. */
        const val MPEG_FRAMES = 576L

        /** What the time pitch unit reads ahead, in [MIX_RATE] samples of the song: this, and this much more at its rate. */
        const val LOOK_AHEAD = 2_048
        const val LOOK_AHEAD_AT_RATE = 1_536
        const val FIRST_RENDER_MS = 100
    }
}

package app.lyrify.spike

import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.AVFAudio.*
import platform.Foundation.*
import platform.darwin.*
import kotlin.math.PI
import kotlin.math.sin

/** How a paused Camp keeps a locked iPhone running (state table 2b): H-a both nodes paused, H-b a silent loop, H-c dither. */
enum class HoldStep { PAUSED, SILENCE, DITHER }

/**
 * The spike's engine (design.md 6.2, 6.3): two player nodes into one mixer, then one time-pitch unit for the Camp's
 * speed, then the main mixer. Songs of one format go back to back on one node; a song of another sample rate or channel
 * count goes to the other node, started at the first node's last sample. Runs on the main thread: no Kotlin code on the
 * render thread, completion handlers only post to [later].
 *
 * [later] runs a block once the engine has rendered again (the main queue after 50 ms; a test renders a slice first).
 */
class SpikeEngine(
    val engine: AVAudioEngine = AVAudioEngine(),
    private val later: (() -> Unit) -> Unit = { block ->
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 50 * NSEC_PER_MSEC.toLong()), dispatch_get_main_queue(), block)
    },
) {
    private class Slot(val node: AVAudioPlayerNode) {
        var format: AVAudioFormat? = null
        /** The player time where this node's scheduled songs run out, in its own format's rate. */
        var end: Long = 0
    }

    private val slots = listOf(Slot(AVAudioPlayerNode()), Slot(AVAudioPlayerNode()))
    private val mix = AVAudioMixerNode()
    val timePitch = AVAudioUnitTimePitch()
    /** The node songs are queued on. */
    private var current = 0
    /** The node heard now: [current] until the format change's boundary. */
    private var heard = 0
    private val songSlot = mutableMapOf<Int, Int>()
    private var songs: List<NSURL> = emptyList()
    private var next = 0
    private var gapless = true
    /** When the first song starts (a host time); null: at once. */
    private var startAt: AVAudioTime? = null

    /** Called on the main thread with each song's index as it starts to be heard on its node's timeline. */
    var onSongStart: (Int) -> Unit = {}

    init {
        slots.forEach { engine.attachNode(it.node) }
        engine.attachNode(mix)
        engine.attachNode(timePitch)
        engine.connect(mix, to = timePitch, format = null)
        engine.connect(timePitch, to = engine.mainMixerNode, format = null)
        // A-49: the engine keeps running while both nodes are paused (H-a).
        engine.autoShutdownEnabled = false
    }

    fun start(): String? = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        if (engine.startAndReturnError(error.ptr)) null else error.value?.localizedDescription ?: "start failed"
    }

    /**
     * Plays [urls] from the first, back to back when [gapless], else each after the last one's end (the control). The
     * first starts at [at] (a host time), or at once.
     */
    fun play(urls: List<NSURL>, gapless: Boolean, at: AVAudioTime? = null) {
        slots.forEach { it.node.stop(); it.end = 0; it.format = null }
        songSlot.clear()
        songs = urls
        next = 0
        this.gapless = gapless
        startAt = at
        current = 0
        heard = 0
        queueNext()
        if (gapless) queueNext()
    }

    fun pause() = slots.forEach { it.node.pause() }

    fun resume() = slots[heard].node.play()

    /** Camp drift and the rate check (A-16): 0.96 to 1.04 with pitch kept. */
    fun setRate(rate: Float) {
        timePitch.rate = rate
    }

    /** The hold ladder's step on the spare node; [PAUSED] only pauses (H-a). */
    fun hold(step: HoldStep) {
        val spare = slots[1 - heard]
        val camp = slots[heard]
        camp.node.pause()
        if (step == HoldStep.PAUSED) {
            spare.node.pause()
            return
        }
        val format = engine.mainMixerNode.outputFormatForBus(0u)
        spare.node.stop()
        engine.connect(spare.node, to = mix, format = format)
        spare.format = format
        spare.end = 0
        val buffer = AVAudioPCMBuffer(pCMFormat = format, frameCapacity = format.sampleRate.toUInt())!!
        buffer.frameLength = buffer.frameCapacity
        // A new buffer's samples are not promised to be zero. DITHER is about -90 dBFS (A-52): a square wave of 3e-5 at a
        // few hertz, never heard.
        for (channel in 0 until format.channelCount.toInt()) {
            val samples = buffer.floatChannelData!![channel]!!
            for (i in 0 until buffer.frameLength.toInt()) {
                samples[i] = if (step == HoldStep.SILENCE) 0f else if ((i / 4410) % 2 == 0) 3e-5f else -3e-5f
            }
        }
        spare.node.scheduleBuffer(buffer, atTime = null, options = AVAudioPlayerNodeBufferLoops, completionHandler = null)
        spare.node.play()
    }

    /** Ends the hold: the loop stops first, then the Camp's node plays (state table 2b, E27). */
    fun endHold() {
        slots[1 - heard].node.stop()
        slots[heard].node.play()
    }

    /**
     * Where the playing song is heard, in ms on its node's timeline (design.md 6.2b), and when: the awake clock's ms at
     * the node's last render. The place is that render's player time minus the output path's delay (output latency, IO
     * buffer, the time-pitch unit's latency) times the rate. Null before the first render, for a render with no host time,
     * and outside what the node has scheduled: before its first song is heard and after its last one ends. A-41's open
     * doubt: if the render's host time is already the output time, IOBufferDuration counts twice (ios-spike/README.md,
     * "How to read it").
     */
    fun heardAt(): Pair<Double, Double>? {
        val slot = slots[heard]
        val rendered = slot.node.lastRenderTime?.takeIf { it.hostTimeValid } ?: return null
        val player = slot.node.playerTimeForNodeTime(rendered) ?: return null
        val session = AVAudioSession.sharedInstance()
        val delay = session.outputLatency + session.IOBufferDuration + timePitch.latency
        val place = (player.sampleTime.toDouble() / player.sampleRate - delay * timePitch.rate) * 1000
        if (place < 0 || place > slot.end * 1000.0 / player.sampleRate) return null
        return AVAudioTime.secondsForHostTime(rendered.hostTime) * 1000 to place
    }

    private fun queueNext() {
        val index = next
        if (index >= songs.size) return
        next++
        val file = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            AVAudioFile(forReading = songs[index], error = error.ptr).takeIf { error.value == null }
        } ?: return queueNext()
        val format = file.processingFormat
        val slot = slots[current]
        val first = slot.format == null
        if (first || sameShape(slot.format!!, format)) {
            if (first) {
                engine.connect(slot.node, to = mix, format = format)
                slot.format = format
            }
            slot.end += file.length
            schedule(slot, file, index, at = null)
            if (first) {
                // A start at a set time shows in the heard lines once it is heard, not here.
                if (startAt == null) onSongStart(index)
                slot.node.playAtTime(startAt)
                startAt = null
            }
            return
        }
        switchTo(1 - current, file, index)
    }

    /**
     * The next song in another format goes on [other], playing silence first so its timeline is live, then scheduled
     * at the sample where the current node runs out (design.md 6.3).
     */
    private fun switchTo(other: Int, file: AVAudioFile, index: Int) {
        val from = slots[current]
        val to = slots[other]
        to.node.stop()
        engine.connect(to.node, to = mix, format = file.processingFormat)
        to.format = file.processingFormat
        to.end = file.length
        to.node.play()
        current = other
        later {
            var before: AVAudioTime?
            var fromTime: AVAudioTime?
            var toTime: AVAudioTime?
            do {
                before = from.node.lastRenderTime
                toTime = to.node.lastRenderTime
                fromTime = from.node.lastRenderTime
            } while (before?.sampleTime != fromTime?.sampleTime)
            val fromPlayer = fromTime?.let { from.node.playerTimeForNodeTime(it) }
            val toPlayer = toTime?.let { to.node.playerTimeForNodeTime(it) }
            if (fromPlayer == null || toPlayer == null) {
                Report.add("engine", "no render time for the format change; song $index starts now")
                to.end += toPlayer?.sampleTime ?: 0
                schedule(to, file, index, at = null)
            } else {
                val left = (from.end - fromPlayer.sampleTime).toDouble() / fromPlayer.sampleRate
                val at = toPlayer.sampleTime + (left * toPlayer.sampleRate).toLong()
                to.end += at
                schedule(to, file, index, at = AVAudioTime(sampleTime = at, atRate = toPlayer.sampleRate))
            }
        }
    }

    private fun schedule(slot: Slot, file: AVAudioFile, index: Int, at: AVAudioTime?) {
        songSlot[index] = slots.indexOf(slot)
        slot.node.scheduleFile(file, atTime = at, completionCallbackType = AVAudioPlayerNodeCompletionDataPlayedBack) { _ ->
            dispatch_async(dispatch_get_main_queue()) { songEnded(slot, index) }
        }
    }

    private fun songEnded(slot: Slot, index: Int) {
        if (songs.getOrNull(index + 1) == null) return
        if (gapless) {
            heard = songSlot[index + 1] ?: heard
            onSongStart(index + 1)
            queueNext()
            return
        }
        slot.node.stop()
        slot.end = 0
        slot.format = null
        current = slots.indexOf(slot)
        heard = current
        queueNext()
    }

    private fun sameShape(a: AVAudioFormat, b: AVAudioFormat): Boolean = a.sampleRate == b.sampleRate && a.channelCount == b.channelCount

    companion object {
        /**
         * A sine at [hertz] written to [url] with the encoder [settings] (format id, rate, channels), frames [from] to
         * [from] + [frames] of one endless tone, so two files written back to back join with no step. With [pulse], only
         * a 5 ms burst every half second sounds: the click track of the heard-time check.
         */
        fun writeTone(url: NSURL, settings: Map<Any?, *>, from: Long, frames: Int, hertz: Double, pulse: Boolean = false): String? = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val file = AVAudioFile(forWriting = url, settings = settings, commonFormat = AVAudioPCMFormatFloat32, interleaved = false, error = error.ptr)
            if (error.value != null) return@memScoped error.value?.localizedDescription
            val sampleRate = file.processingFormat.sampleRate
            val buffer = AVAudioPCMBuffer(pCMFormat = file.processingFormat, frameCapacity = frames.toUInt())!!
            buffer.frameLength = frames.toUInt()
            for (channel in 0 until file.processingFormat.channelCount.toInt()) {
                val samples = buffer.floatChannelData!![channel]!!
                for (i in 0 until frames) {
                    val sounds = !pulse || (from + i) % (sampleRate / 2).toLong() < (sampleRate * 0.005).toLong()
                    samples[i] = if (sounds) (0.5 * sin(2 * PI * hertz * (from + i) / sampleRate)).toFloat() else 0f
                }
            }
            file.writeFromBuffer(buffer, error = error.ptr)
            // Writes the file's header and the encoder's last packets now, not whenever the object is freed. close() is
            // iOS 18.0+ (Apple's AVAudioFile.close() page) and Q8's target is iOS 17, where freeing the file writes them.
            if (file.respondsToSelector(NSSelectorFromString("close"))) file.close()
            error.value?.localizedDescription
        }
    }
}

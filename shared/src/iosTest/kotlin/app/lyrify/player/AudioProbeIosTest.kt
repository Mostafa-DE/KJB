@file:OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package app.lyrify.player

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.cinterop.cValue
import kotlinx.cinterop.toKString
import platform.AVFAudio.*
import platform.AudioToolbox.*
import platform.Foundation.*
import platform.posix.getenv
import platform.posix.usleep
import platform.posix.CLOCK_UPTIME_RAW
import platform.posix.clock_gettime_nsec_np
import app.lyrify.tags.PayloadHash
import okio.Path.Companion.toPath
import kotlin.concurrent.AtomicInt
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test

/** Prints what AVAudioEngine does on the simulator; removed once known. */
class AudioProbeIosTest {
    private val dir = getenv("KJB_PLAYER_FIXTURES")?.toKString() ?: "none"
    private fun say(line: String) = println("PROBE $line")

    private inner class Rig(speed: Boolean = true, val rate: Double = 48_000.0, manual: Boolean = true) {
        val engine = AVAudioEngine()
        val a = AVAudioPlayerNode()
        val b = AVAudioPlayerNode()
        val mix = AVAudioMixerNode()
        val pitch = AVAudioUnitTimePitch()
        val vari = checkNotNull(AVAudioUnitVarispeed.new())
        val eq = AVAudioUnitEQ(10u)
        val limiter = AVAudioUnitEffect(cValue<AudioComponentDescription> {
            componentType = kAudioUnitType_Effect
            componentSubType = kAudioUnitSubType_PeakLimiter
            componentManufacturer = kAudioUnitManufacturer_Apple
        })
        val out = AVAudioFormat(standardFormatWithSampleRate = rate, channels = 2u)
        val heard = mutableListOf<Float>()
        val right = mutableListOf<Float>()

        init {
            if (manual) say("manual on ${engine.enableManualRenderingMode(AVAudioEngineManualRenderingModeOffline, out, 512u, null)}")
            (listOf(a, b, mix) + if (speed) listOf(pitch, vari, eq, limiter) else emptyList()).forEach(engine::attachNode)
            if (speed) {
                engine.connect(mix, pitch, out)
                engine.connect(pitch, vari, out)
                engine.connect(vari, eq, out)
                engine.connect(eq, limiter, out)
                engine.connect(limiter, engine.mainMixerNode, out)
            } else {
                engine.connect(mix, engine.mainMixerNode, out)
            }
        }

        fun plug(node: AVAudioPlayerNode, bus: ULong, file: AVAudioFile) = engine.connect(node, mix, 0u, bus, file.processingFormat)

        fun start() = memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val ok = engine.startAndReturnError(error.ptr)
            say("start $ok ${error.value?.localizedDescription ?: ""}")
            ok
        }

        fun render(blocks: Int, frames: UInt = 512u) {
            repeat(blocks) {
                val buffer = AVAudioPCMBuffer(pCMFormat = engine.manualRenderingFormat, frameCapacity = frames)
                val status = engine.renderOffline(frames, buffer, null)
                if (status != AVAudioEngineManualRenderingStatusSuccess) say("render status $status")
                val data = checkNotNull(checkNotNull(buffer.floatChannelData)[0])
                val other = checkNotNull(checkNotNull(buffer.floatChannelData)[1])
                for (i in 0 until buffer.frameLength.toInt()) { heard += data[i]; right += other[i] }
            }
        }
    }

    private fun file(name: String) = AVAudioFile(forReading = NSURL.fileURLWithPath("$dir/$name"), error = null)

    private fun t(time: AVAudioTime?) = time?.let { "[s ${if (it.sampleTimeValid) it.sampleTime else "-"} @${it.sampleRate.toInt()} h ${if (it.hostTimeValid) it.hostTime else "-"}]" } ?: "null"

    private fun pt(node: AVAudioPlayerNode) = node.lastRenderTime?.takeIf { it.sampleTimeValid }?.let { node.playerTimeForNodeTime(it) }

    private fun at(rig: Rig, tag: String) = say(
        "$tag A ${t(rig.a.lastRenderTime)} player ${t(pt(rig.a))} B ${t(rig.b.lastRenderTime)} player ${t(pt(rig.b))} mix ${t(rig.mix.lastRenderTime)} out ${t(rig.engine.outputNode.lastRenderTime)} total ${rig.heard.size}",
    )

    /** The tone's best fit from [from] over [n] frames at [hz]: amplitude, phase in frames and the largest miss. */
    private fun fit(heard: List<Float>, from: Int, n: Int, hz: Double = 441.0, rate: Double = 48_000.0): Triple<Double, Double, Double> {
        var s = 0.0
        var c = 0.0
        val w = 2 * PI * hz / rate
        for (i in from until from + n) {
            s += heard[i] * sin(w * i)
            c += heard[i] * sin(w * i + PI / 2)
        }
        val amp = 2 * sqrt(s * s + c * c) / n
        val phase = kotlin.math.atan2(c, s) / w
        val miss = (from until from + n).maxOf { abs(heard[it] - amp * sin(w * (it + phase))) }
        return Triple(amp, phase, miss)
    }

    private fun shape(tag: String, heard: List<Float>, hz: Double = 441.0, rate: Double = 48_000.0) {
        val first = heard.indexOfFirst { abs(it) > 1e-4 }
        val last = heard.indexOfLast { abs(it) > 1e-4 }
        say("$tag first $first last $last of ${heard.size} max ${heard.maxOf { abs(it) }}")
        // Longest silent run inside, and the phase every 1200 frames.
        var run = 0
        var best = 0
        var where = 0
        for (i in first.coerceAtLeast(0)..last.coerceAtLeast(0)) {
            if (heard.isNotEmpty() && abs(heard[i]) < 1e-4) { if (++run > best) { best = run; where = i } } else run = 0
        }
        say("$tag longest silent run $best ending $where")
        val steps = (first + 600 until last - 1300 step 1200).map { fit(heard, it, 1088, hz, rate) }
        say("$tag fits " + steps.joinToString { "${(it.first * 1000).toInt()}/${((it.second * 100).toInt()) / 100.0}/${(it.third * 10000).toInt()}" })
        // Largest second difference: a break in the tone.
        val breaks = (first + 40 until last - 40).map { it to abs(heard[it + 1] - 2 * heard[it] + heard[it - 1]) }.sortedByDescending { it.second }.take(5)
        say("$tag breaks " + breaks.joinToString { "${it.first}:${(it.second * 10000).toInt()}" })
    }

    /** Phase of the tone in [heard] where the first song's frame 0 would sit at [zero], in frames at 48 kHz: 0 when exact. */
    private fun offset(heard: List<Float>, at: Int, zero: Double): String {
        if (at + 1088 > heard.size) return "past"
        val (amp, phase, miss) = fit(heard, at, 1088)
        val period = 48_000.0 / 441
        var off = (phase + zero) % period
        if (off > period / 2) off -= period
        if (off < -period / 2) off += period
        return "$at:${(off * 100).toInt() / 100.0}/${(amp * 1000).toInt()}/${(miss * 10000).toInt()}"
    }

    private inner class Song(name: String, val first: Long = 0, count: Long? = null) {
        val f = file(name)
        val frames = count ?: f.length
        val rate = f.processingFormat.sampleRate
        val out = frames * 48_000.0 / rate
        fun on(node: AVAudioPlayerNode) = node.scheduleSegment(f, first, frames.toUInt(), null, null)
    }

    /** Song [one] from node sample [from], [two] on the other node right after; both nodes connected as [format] says. */
    private fun fixed(tag: String, one: Song, two: Song, speed: Boolean, ones: Int = 1, format: (Song) -> AVAudioFormat) {
        val rig = Rig(speed)
        rig.engine.connect(rig.a, rig.mix, 0u, 0u, format(one))
        rig.engine.connect(rig.b, rig.mix, 0u, 1u, format(two))
        rig.start()
        repeat(ones) { one.on(rig.a) }
        val from = 960L
        val ra = format(one).sampleRate
        val rb = format(two).sampleRate
        rig.a.playAtTime(AVAudioTime(sampleTime = (from * ra / 48_000).toLong(), atRate = ra))
        two.on(rig.b)
        val end = from + ones * one.out
        rig.b.playAtTime(AVAudioTime(sampleTime = kotlin.math.round(end * rb / 48_000).toLong(), atRate = rb))
        rig.render(1); at(rig, "$tag 1")
        rig.render(9); at(rig, "$tag 10")
        val blocks = ((end + two.out) / 512).toInt() + 10
        rig.render(blocks)
        val lat = if (speed) 136 else 0
        val h = rig.heard
        val last = h.indexOfLast { abs(it) > 1e-3 }
        say("$tag first ${h.indexOfFirst { abs(it) > 1e-3 }} end ${end + lat} last $last want ${end + two.out + lat}")
        val zeroOne = from + lat + (ones - 1) * one.out
        val zeroTwo = end + lat - 0.3 * 48_000
        say("$tag one " + listOf(300, 3000, 9000, 13_000).joinToString(" ") { offset(h, (zeroOne + it).toInt(), zeroOne) })
        say("$tag two " + listOf(300, 3000, 9000, 13_000).joinToString(" ") { offset(h, (end + lat + it).toInt(), zeroTwo) })
        val near = ((end + lat).toInt() - 60)..((end + lat).toInt() + 60)
        say("$tag near " + near.map { it to abs(h[it + 1] - 2 * h[it] + h[it - 1]) }.sortedByDescending { it.second }.take(6).joinToString { "${it.first - (end + lat).toInt()}:${(it.second * 10000).toInt()}" })
        say("$tag samples " + ((end + lat).toInt() - 24..(end + lat).toInt() + 24).joinToString(" ") { (h[it] * 1000).toInt().toString() })
        say("$tag right channel same as left ${rig.heard.indices.maxOf { abs(rig.heard[it] - rig.right[it]) }}")
    }

    private val stereo48 = AVAudioFormat(standardFormatWithSampleRate = 48_000.0, channels = 2u)

    @Test
    fun `a1 both nodes at the mixer's rate`() {
        val at48: (Song) -> AVAudioFormat = { AVAudioFormat(standardFormatWithSampleRate = 48_000.0, channels = it.f.processingFormat.channelCount) }
        val stereo: (Song) -> AVAudioFormat = { stereo48 }
        for (speed in listOf(false, true)) {
            fixed("H flac44-44 $speed", Song("first-44-stereo.flac"), Song("second-44-stereo.flac"), speed, format = at48)
            fixed("H wav48-44 $speed", Song("first-48-mono.wav"), Song("second-44-stereo.wav"), speed, format = at48)
            fixed("H wav44-48 $speed", Song("first-44-stereo.wav"), Song("second-48-mono.wav"), speed, format = at48)
            fixed("H m4a $speed", Song("first-44-mono.m4a"), Song("second-44-mono.m4a"), speed, format = at48)
            fixed("H mp3 $speed", Song("first-44-mono.mp3", 576, 13_230), Song("second-44-mono.mp3", 576, 13_230), speed, format = at48)
            fixed("S mono48-44 $speed", Song("first-48-mono.wav"), Song("second-44-stereo.wav"), speed, format = stereo)
            fixed("S mono48-48 $speed", Song("first-48-mono.wav"), Song("second-48-mono.wav"), speed, format = stereo)
        }
    }

    @Test
    fun `a2 long waits`() {
        val own: (Song) -> AVAudioFormat = { it.f.processingFormat }
        val at48: (Song) -> AVAudioFormat = { AVAudioFormat(standardFormatWithSampleRate = 48_000.0, channels = it.f.processingFormat.channelCount) }
        fixed("native 44-44 one", Song("first-44-stereo.flac"), Song("second-44-stereo.flac"), true, format = own)
        fixed("native 44-44 long", Song("first-44-stereo.flac"), Song("second-44-stereo.flac"), true, ones = 12, format = own)
        fixed("H 44-44 long", Song("first-44-stereo.flac"), Song("second-44-stereo.flac"), true, ones = 12, format = at48)
        fixed("H 48-44 long", Song("first-48-mono.wav"), Song("second-44-stereo.flac"), true, ones = 12, format = at48)
    }

    @Test
    fun `a3 seeks`() {
        // Half way into the first song, then the second: the tone's zero is 6615 frames before the start.
        for ((name, skip) in listOf("first-44-stereo.flac" to 0L, "first-44-mono.m4a" to 0L, "first-44-mono.mp3" to 576L, "first-44-stereo.wav" to 0L)) {
            val rig = Rig(false)
            val song = Song(name, skip + 6_615, 6_615)
            rig.engine.connect(rig.a, rig.mix, 0u, 0u, stereo48)
            rig.start()
            song.on(rig.a)
            rig.a.playAtTime(AVAudioTime(sampleTime = 960, atRate = 48_000.0))
            rig.render(30)
            say("seek $name first ${rig.heard.indexOfFirst { abs(it) > 1e-3 }} last ${rig.heard.indexOfLast { abs(it) > 1e-3 }} " + listOf(200, 2000, 5000).joinToString(" ") { offset(rig.heard, 960 + it, 960.0 - 7_200) })
        }
    }

    /** Where a node sample is heard for each speed, and how far the nodes run ahead of the output. */
    @Test
    fun `a4 the speed units' look-ahead`() {
        for (frames in listOf(256u, 480u, 512u)) for ((name, set) in listOf<Pair<String, (Rig) -> Unit>>(
            "1" to {}, "pitch 1.04" to { it.pitch.rate = 1.04f }, "pitch 0.96" to { it.pitch.rate = 0.96f }, "pitch 0.5" to { it.pitch.rate = 0.5f }, "pitch 2" to { it.pitch.rate = 2f },
            "semitone" to { it.pitch.pitch = 100f }, "vari 1.04" to { it.vari.rate = 1.04f }, "vari 0.5" to { it.vari.rate = 0.5f }, "vari 2" to { it.vari.rate = 2f },
        )) {
            val rig = Rig()
            val one = Song("first-48-mono.wav")
            rig.engine.connect(rig.a, rig.mix, 0u, 0u, stereo48)
            set(rig)
            rig.start()
            rig.a.lastRenderTime
            one.on(rig.a)
            rig.a.playAtTime(AVAudioTime(sampleTime = 9_600, atRate = 48_000.0))
            val ahead = mutableListOf<String>()
            repeat(20) {
                rig.render(1, frames)
                val r = rig.a.lastRenderTime
                if (it in listOf(0, 1, 2, 5, 10, 19)) ahead += "${rig.heard.size}>${if (r?.sampleTimeValid == true) r.sampleTime else -1}"
            }
            rig.render(200, frames)
            say("ahead $name N $frames: ${ahead.joinToString(" ")} | first ${rig.heard.indexOfFirst { abs(it) > 1e-2 }} last ${rig.heard.indexOfLast { abs(it) > 1e-2 }}")
        }
    }

    @Test
    fun `a5 a rate change with a start waiting`() {
        for (rate in listOf(1.04f, 0.96f)) {
            val rig = Rig()
            val one = Song("first-48-mono.wav")
            val two = Song("second-48-mono.wav")
            rig.engine.connect(rig.a, rig.mix, 0u, 0u, stereo48)
            rig.engine.connect(rig.b, rig.mix, 0u, 1u, stereo48)
            rig.start()
            one.on(rig.a); two.on(rig.b)
            rig.a.playAtTime(AVAudioTime(sampleTime = 960, atRate = 48_000.0))
            rig.b.playAtTime(AVAudioTime(sampleTime = 960 + 14_400, atRate = 48_000.0))
            rig.render(10)
            rig.pitch.rate = rate
            rig.render(1); at(rig, "changed $rate 1")
            rig.render(70)
            shape("changed $rate", rig.heard)
        }
    }

    @Test
    fun `a6 a stop then a play from the last render`() {
        val rig = Rig()
        val one = Song("first-48-mono.wav")
        rig.engine.connect(rig.a, rig.mix, 0u, 0u, stereo48)
        rig.start()
        at(rig, "again started")
        rig.render(6)
        at(rig, "again 6")
        rig.render(1)
        at(rig, "again 7")
        val s = checkNotNull(rig.a.lastRenderTime).sampleTime
        one.on(rig.a)
        rig.a.playAtTime(AVAudioTime(sampleTime = s, atRate = 48_000.0))
        at(rig, "again played at last $s")
        rig.render(1); at(rig, "again 1")
        rig.render(30)
        say("again first ${rig.heard.indexOfFirst { abs(it) > 1e-3 }} ${offset(rig.heard, s.toInt() + 136 + 300, s + 136.0)}")
        rig.a.stop()
        rig.a.volume = 0.25f
        val p = checkNotNull(rig.a.lastRenderTime).sampleTime
        one.on(rig.a)
        // In the past by one block: is its start lost or late?
        rig.a.playAtTime(AVAudioTime(sampleTime = p - 700, atRate = 48_000.0))
        rig.heard.clear()
        rig.render(1); at(rig, "again past")
        rig.render(45)
        say("again past first ${rig.heard.indexOfFirst { abs(it) > 1e-3 }} last ${rig.heard.indexOfLast { abs(it) > 1e-3 }} p $p")
        rig.engine.stop()
        say("again restart ${rig.start()}")
        at(rig, "again restarted")
        rig.render(1); at(rig, "again restarted 1")
        say("again a playing ${rig.a.playing}")
    }
}

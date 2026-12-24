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
                for (i in 0 until buffer.frameLength.toInt()) heard += data[i]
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

    @Test
    fun `a1 files`() {
        say("dir $dir cwd ${NSFileManager.defaultManager.currentDirectoryPath}")
        for (name in listOf("first-48-mono.wav", "first-44-stereo.wav", "first-44-stereo.flac", "first-44-mono.m4a", "first-44-mono.mp3", "second-44-mono.mp3")) {
            val f = file(name)
            say("$name length ${f.length} rate ${f.processingFormat.sampleRate} ch ${f.processingFormat.channelCount} file rate ${f.fileFormat.sampleRate} trim ${PayloadHash.mp3Gapless("$dir/$name".toPath())}")
            val buffer = AVAudioPCMBuffer(pCMFormat = f.processingFormat, frameCapacity = f.length.toUInt() + 4000u)
            say("$name read ${f.readIntoBuffer(buffer, null)} frames ${buffer.frameLength}")
            val data = checkNotNull(checkNotNull(buffer.floatChannelData)[0])
            shape(name, List(buffer.frameLength.toInt()) { data[it] }, rate = f.processingFormat.sampleRate)
        }
    }

    @Test
    fun `a2 session`() {
        val s = AVAudioSession.sharedInstance()
        say("session io ${s.IOBufferDuration} latency ${s.outputLatency} rate ${s.sampleRate} category ${s.category}")
    }

    @Test
    fun `b1 times of idle and playing nodes`() {
        for (speed in listOf(false, true)) {
            val rig = Rig(speed)
            val one = file("first-48-mono.wav")
            val two = file("first-44-stereo.wav")
            rig.plug(rig.a, 0u, one)
            rig.plug(rig.b, 1u, two)
            at(rig, "speed $speed before start")
            if (!rig.start()) return
            say("latency pitch ${rig.pitch.latency} vari ${rig.vari.latency} eq ${rig.eq.latency} limiter ${rig.limiter.latency} mix ${rig.mix.latency} | presentation a ${rig.a.outputPresentationLatency} mix ${rig.mix.outputPresentationLatency} pitch ${rig.pitch.outputPresentationLatency} out ${rig.engine.outputNode.presentationLatency}")
            at(rig, "speed $speed started")
            rig.render(1); at(rig, "speed $speed 1 block")
            rig.render(1); at(rig, "speed $speed 2 blocks")
            rig.render(7); at(rig, "speed $speed 9 blocks")
            rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, null)
            rig.a.playAtTime(null)
            at(rig, "speed $speed played null, not rendered")
            rig.render(1); at(rig, "speed $speed played 1 block")
            rig.render(3); at(rig, "speed $speed played 4 blocks")
            rig.a.stop()
            at(rig, "speed $speed stopped")
            rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, null)
            val now = rig.a.lastRenderTime
            if (now != null && now.sampleTimeValid) {
                rig.a.playAtTime(AVAudioTime(sampleTime = now.sampleTime + 3_000, atRate = 48_000.0))
                at(rig, "speed $speed played at +3000, not rendered")
                rig.render(1); at(rig, "speed $speed future 1 block")
                rig.render(8); at(rig, "speed $speed future 9 blocks")
            }
            rig.engine.stop()
            at(rig, "speed $speed engine stopped")
            say("a playing ${rig.a.playing}")
        }
    }

    @Test
    fun `b2 times after a reconnect while running`() {
        for (speed in listOf(false, true)) {
            val rig = Rig(speed)
            val one = file("first-48-mono.wav")
            val two = file("first-44-stereo.wav")
            rig.plug(rig.a, 0u, one)
            rig.plug(rig.b, 1u, one)
            rig.start()
            rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, null)
            rig.a.playAtTime(null)
            rig.render(5); at(rig, "speed $speed 5 blocks")
            rig.plug(rig.b, 1u, two)
            at(rig, "speed $speed B now 44")
            rig.render(1); at(rig, "speed $speed B now 44, 1 block")
            rig.render(1); at(rig, "speed $speed B now 44, 2 blocks")
            rig.render(5); at(rig, "speed $speed B now 44, 7 blocks")
            rig.plug(rig.b, 1u, one)
            at(rig, "speed $speed B back 48")
            rig.render(1); at(rig, "speed $speed B back 48, 1 block")
            rig.render(20)
            shape("speed $speed reconnects beside A", rig.heard)
        }
    }

    @Test
    fun `b3 a play before the first render`() {
        for (speed in listOf(false, true)) for (start in listOf<Long?>(null, 0, 480, 4_800)) {
            val rig = Rig(speed)
            val one = file("first-48-mono.wav")
            val two = file("second-44-stereo.wav")
            rig.plug(rig.a, 0u, one)
            rig.plug(rig.b, 1u, two)
            rig.start()
            val tag = "fresh speed $speed start $start"
            rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, null)
            rig.a.playAtTime(start?.let { AVAudioTime(sampleTime = it, atRate = 48_000.0) })
            // The second on its own clock from the same zero.
            rig.b.scheduleSegment(two, 0, two.length.toUInt(), null, null)
            rig.b.playAtTime(AVAudioTime(sampleTime = 13_230 + (start ?: 0) * 441 / 480, atRate = 44_100.0))
            rig.render(1); at(rig, "$tag 1")
            rig.render(1); at(rig, "$tag 2")
            rig.render(10); at(rig, "$tag 12")
            rig.render(70)
            shape(tag, rig.heard)
        }
    }

    /** [first] then [second] on the other node started by [start], on a graph whose B was connected [early] or just now. */
    private fun boundary(tag: String, first: String, second: String, speed: Boolean, early: Boolean, blocks: Int, rate: Float? = null, start: (Rig, Long, AVAudioFile, AVAudioFile) -> AVAudioTime?) {
        val rig = Rig(speed)
        val one = file(first)
        val two = file(second)
        rig.plug(rig.a, 0u, one)
        rig.plug(rig.b, 1u, if (early) two else one)
        rig.start()
        rig.render(4)
        rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, null)
        rig.a.playAtTime(null)
        rig.render(blocks)
        if (!early) rig.plug(rig.b, 1u, two)
        val left = one.length - (pt(rig.a) ?: return say("$tag A has no player time")).sampleTime
        at(rig, tag)
        rig.b.scheduleSegment(two, 0, two.length.toUInt(), null, null)
        val time = start(rig, left, one, two)
        rig.b.playAtTime(time)
        say("$tag left $left start ${t(time)}")
        if (rate != null) rig.pitch.rate = rate
        rig.render(1); at(rig, "$tag +1")
        rig.render(80)
        shape(tag, rig.heard)
    }

    private fun byOwn(rig: Rig, left: Long, one: AVAudioFile, two: AVAudioFile): AVAudioTime? {
        val own = rig.b.lastRenderTime?.takeIf { it.sampleTimeValid } ?: return null.also { say("no own time") }
        val r = two.processingFormat.sampleRate
        return AVAudioTime(sampleTime = own.sampleTime + (left * r / one.processingFormat.sampleRate).toLong(), atRate = r)
    }

    private fun byOther(rig: Rig, left: Long, one: AVAudioFile, two: AVAudioFile): AVAudioTime? =
        AVAudioTime(sampleTime = checkNotNull(rig.a.lastRenderTime).sampleTime + left, atRate = one.processingFormat.sampleRate)

    private fun byScaled(rig: Rig, left: Long, one: AVAudioFile, two: AVAudioFile): AVAudioTime? {
        val r = two.processingFormat.sampleRate
        return AVAudioTime(sampleTime = ((checkNotNull(rig.a.lastRenderTime).sampleTime + left) * r / one.processingFormat.sampleRate).toLong(), atRate = r)
    }

    @Test
    fun `c1 boundaries at one rate`() {
        for (speed in listOf(false, true)) {
            boundary("same own speed $speed", "first-48-mono.wav", "second-48-mono.wav", speed, true, 10, start = ::byOwn)
            boundary("same other speed $speed", "first-48-mono.wav", "second-48-mono.wav", speed, true, 10, start = ::byOther)
        }
        boundary("flac44 own", "first-44-stereo.flac", "second-44-stereo.flac", true, true, 10, start = ::byOwn)
        boundary("flac44 own nospeed", "first-44-stereo.flac", "second-44-stereo.flac", false, true, 10, start = ::byOwn)
        boundary("m4a own", "first-44-mono.m4a", "second-44-mono.m4a", false, true, 10, start = ::byOwn)
        boundary("rate change", "first-48-mono.wav", "second-48-mono.wav", true, true, 10, 1.04f, start = ::byOwn)
    }

    @Test
    fun `c2 boundaries across rates`() {
        for (early in listOf(true, false)) for ((first, second) in listOf("first-48-mono.wav" to "second-44-stereo.wav", "first-44-stereo.wav" to "second-48-mono.wav")) {
            for (speed in listOf(false, true)) {
                boundary("$first early $early speed $speed own", first, second, speed, early, 11, start = ::byOwn)
                boundary("$first early $early speed $speed other", first, second, speed, early, 11, start = ::byOther)
                boundary("$first early $early speed $speed scaled", first, second, speed, early, 11, start = ::byScaled)
            }
        }
    }

    @Test
    fun `d1 rates and pitch`() {
        for ((name, set) in listOf<Pair<String, (Rig) -> Unit>>(
            "plain" to {}, "pitch 1.04" to { it.pitch.rate = 1.04f }, "vari 1.04" to { it.vari.rate = 1.04f }, "pitch 0.98" to { it.pitch.rate = 0.98f }, "pitch 2" to { it.pitch.rate = 2f },
        )) {
            val rig = Rig()
            val one = file("first-48-mono.wav")
            rig.plug(rig.a, 0u, one)
            set(rig)
            rig.start()
            rig.render(2)
            repeat(3) { rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, null) }
            rig.a.playAtTime(null)
            repeat(4) { rig.render(1); at(rig, "$name block") }
            rig.render(110)
            shape(name, rig.heard)
            shape("$name at 1.04 Hz", rig.heard, hz = 441 * 1.04)
        }
    }

    @Test
    fun `e1 completions`() {
        for ((name, type) in listOf("consumed" to AVAudioPlayerNodeCompletionDataConsumed, "rendered" to AVAudioPlayerNodeCompletionDataRendered, "played" to AVAudioPlayerNodeCompletionDataPlayedBack)) {
            for (how in listOf("end", "stop", "engine stop", "engine pause")) {
                val rig = Rig()
                val one = file("first-48-mono.wav")
                val told = AtomicInt(0)
                val main = AtomicInt(-1)
                rig.plug(rig.a, 0u, one)
                rig.start()
                rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, type) { _ ->
                    main.value = if (NSThread.isMainThread) 1 else 0
                    told.incrementAndGet()
                }
                rig.a.playAtTime(null)
                rig.render(10)
                usleep(100_000u)
                val before = told.value
                when (how) {
                    "end" -> rig.render(40)
                    "stop" -> rig.a.stop()
                    "engine stop" -> rig.engine.stop()
                    else -> rig.engine.pause()
                }
                usleep(200_000u)
                say("completion $name $how: before $before after ${told.value} on main ${main.value} playing ${rig.a.playing} running ${rig.engine.running}")
            }
        }
    }

    @Test
    fun `f1 gain`() {
        val rig = Rig(false)
        val one = file("first-48-mono.wav")
        val two = file("second-44-stereo.wav")
        rig.plug(rig.a, 0u, one)
        rig.start()
        rig.a.volume = 0.5f
        rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, null)
        rig.a.playAtTime(null)
        rig.render(40)
        shape("gain half", rig.heard)
        rig.a.stop()
        rig.heard.clear()
        rig.plug(rig.a, 0u, two)
        say("volume after reconnect ${rig.a.volume}")
        rig.a.scheduleSegment(two, 0, two.length.toUInt(), null, null)
        rig.a.playAtTime(null)
        rig.render(40)
        shape("gain half after reconnect", rig.heard)
    }

    @Test
    fun `g1 a file that is not audio`() {
        val path = NSTemporaryDirectory() + "kjb-not-audio.wav"
        NSFileManager.defaultManager.createFileAtPath(path, NSString.create(string = "not audio at all").dataUsingEncoding(NSUTF8StringEncoding), null)
        for (p in listOf(path, "$dir/gone.wav")) memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val made = runCatching { AVAudioFile(forReading = NSURL.fileURLWithPath(p), error = error.ptr) }
            say("bad file ${made.exceptionOrNull()?.let { it::class.qualifiedName + " " + it.message }} error ${error.value?.localizedDescription}")
            say("bad file value ${made.getOrNull()}")
        }
    }

    @Test
    fun `h1 a real output`() {
        val rig = Rig(manual = false)
        val one = file("first-48-mono.wav")
        rig.plug(rig.a, 0u, one)
        rig.plug(rig.b, 1u, one)
        if (!rig.start()) return
        val told = AtomicInt(0)
        at(rig, "real started")
        usleep(100_000u); at(rig, "real 100 ms")
        say("real latencies pitch ${rig.pitch.latency} limiter ${rig.limiter.latency} a presentation ${rig.a.outputPresentationLatency} out ${rig.engine.outputNode.presentationLatency} session io ${AVAudioSession.sharedInstance().IOBufferDuration} out ${AVAudioSession.sharedInstance().outputLatency}")
        repeat(4) { rig.a.scheduleSegment(one, 0, one.length.toUInt(), null, AVAudioPlayerNodeCompletionDataPlayedBack) { _ -> told.incrementAndGet() } }
        rig.a.playAtTime(null)
        at(rig, "real just played")
        repeat(8) { usleep(20_000u); at(rig, "real now ${clock_gettime_nsec_np(CLOCK_UPTIME_RAW.toUInt())}") }
        rig.pitch.rate = 1.04f
        repeat(4) { usleep(20_000u); at(rig, "real 1.04") }
        usleep(1_500_000u)
        say("real told ${told.value}")
        rig.engine.stop()
    }
}

package app.lyrify.player

import okio.Path
import platform.AVFAudio.AVAudioEngine

/** Red: plays nothing yet. */
internal class AvNodeGraph(private val fileOf: (String) -> Path?, private val engine: AVAudioEngine = AVAudioEngine()) : NodeGraph {
    override fun open(path: String): SongFormat? = null

    override fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit) = Unit

    override fun play(slot: Int, atNodeFrame: Long?): Long = 0

    override fun stop(slot: Int) = Unit

    override fun setGain(slot: Int, gain: Float) = Unit

    override fun setRate(rate: Float, pitch: Float, keepPitch: Boolean) = Unit

    override fun lastRender(slot: Int): Render? = null

    override val pathDelayUs: Long = 0

    override val ioBufferUs: Long = 0

    override val nowNs: Long = 0

    override fun keepBuffers(paths: Set<String>) = Unit
}

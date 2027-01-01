package app.lyrify.cast

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import app.lyrify.player.Edit
import app.lyrify.player.EngineListener
import app.lyrify.player.PlaybackEngine
import app.lyrify.player.Projected
import app.lyrify.player.Repeat

/**
 * The [phone]'s player or the [tv]'s, whichever has the music: it alone holds the queue, is asked and is heard, so the
 * session, the queue bridge and the play counter never see which. The one left is paused and emptied before the other gets
 * anything, and the phone never starts by itself: every way back to it ends paused.
 *
 * The queue goes over by the bridge, which loads an empty player at the queue's place: [keep] puts the place there, [sync]
 * runs the bridge. The song that goes on there is the same play, so its start is not told again. Main thread.
 */
class SwitchEngine(private val phone: PlaybackEngine, private val tv: PlaybackEngine, private val keep: () -> Unit, private val sync: () -> Unit) : PlaybackEngine {
    private val listeners = mutableListOf<EngineListener>()
    private var now = phone

    /** The song that went over, till it starts there. */
    private var carried: Long? = null
    private var switching = false

    init {
        phone.addListener(Heard(phone))
        tv.addListener(Heard(tv))
    }

    /** The music to the TV, playing if it played, or in any case with [play]. */
    fun toTv(play: Boolean) = switch(tv, play || phone.playWhenReady)

    /** The music back to the phone, paused. */
    fun toPhone() = switch(phone, play = false)

    private fun switch(to: PlaybackEngine, play: Boolean) {
        val from = now
        if (from === to) return
        val played = from.isPlaying
        keep()
        carried = loaded.getOrNull(index)
        switching = true
        try {
            from.setPlayWhenReady(false)
            from.load(emptyList(), -1, 0)
            // Audio focus, wake lock and files go with it.
            from.stop()
            now = to
            to.setPlayWhenReady(play)
            sync()
        } finally {
            switching = false
        }
        if (played != isPlaying) listeners.forEach { it.onPlayingChanged(isPlaying) }
        listeners.forEach { it.onChanged() }
    }

    override val items: List<MediaItem> get() = now.items
    override val loaded: List<Long> get() = now.loaded
    override val index: Int get() = now.index
    override val positionMs: Long get() = now.positionMs
    override val durationMs: Long get() = now.durationMs
    override val bufferedMs: Long get() = now.bufferedMs
    override val playWhenReady: Boolean get() = now.playWhenReady
    override val playbackState: Int get() = now.playbackState
    override val isPlaying: Boolean get() = now.isPlaying
    override val isLoading: Boolean get() = now.isLoading
    override val suppression: Int get() = now.suppression
    override val error: PlaybackException? get() = now.error
    override val playbackParameters: PlaybackParameters get() = now.playbackParameters
    override val audioSessionId: Int get() = phone.audioSessionId

    // The phone's own, kept for when the music is back.
    override var volume: Float by phone::volume

    override fun setPlaybackParameters(parameters: PlaybackParameters) = phone.setPlaybackParameters(parameters)

    override fun setOffload(allowed: Boolean) = phone.setOffload(allowed)

    override fun setGapless(on: Boolean) = phone.setGapless(on)

    override fun setRepeat(repeat: Repeat) {
        phone.setRepeat(repeat)
        tv.setRepeat(repeat)
    }

    override fun carries(at: Int, item: Projected): Boolean = now.carries(at, item)

    override fun load(items: List<Projected>, index: Int, positionMs: Long) = now.load(items, index, positionMs)

    override fun apply(edit: Edit) = now.apply(edit)

    override fun applyAll(edits: List<Edit>) = now.applyAll(edits)

    override fun seek(index: Int, positionMs: Long) = now.seek(index, positionMs)

    override fun jumpAfterEdit(index: Int) = now.jumpAfterEdit(index)

    override fun jump(index: Int, positionMs: Long) = now.jump(index, positionMs)

    override fun setPlayWhenReady(play: Boolean) = now.setPlayWhenReady(play)

    override fun pauseAtQueueEnd() = now.pauseAtQueueEnd()

    override fun prepare() = now.prepare()

    override fun stop() = now.stop()

    override fun release() {
        listeners.clear()
        phone.release()
        tv.release()
    }

    override fun addListener(listener: EngineListener) {
        listeners += listener
    }

    /** What [engine] tells, while the music is there and stays. */
    private inner class Heard(private val engine: PlaybackEngine) : EngineListener {
        private fun pass(call: (EngineListener) -> Unit) {
            if (now === engine && !switching) listeners.forEach(call)
        }

        override fun onChanged() = pass { it.onChanged() }

        override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
            if (now !== engine) return
            val same = uid == carried
            carried = null
            // Another song than the one that left, as that one isn't there to go on with, is a start like any other.
            if (!same) listeners.forEach { it.onSongStarted(uid, lap, natural) }
        }

        override fun onSeeked(fromMs: Long, toMs: Long) = pass { it.onSeeked(fromMs, toMs) }

        override fun onStood() = pass { it.onStood() }

        override fun onPlayingChanged(playing: Boolean) = pass { it.onPlayingChanged(playing) }

        override fun onEnded() = pass { it.onEnded() }

        override fun onError(error: PlaybackException, next: Int) = pass { it.onError(error, next) }
    }
}

@file:OptIn(UnstableApi::class)

package app.lyrify.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import app.lyrify.audio.AudioPipelineSettings
import app.lyrify.audio.CleanSonicProcessor
import app.lyrify.audio.EqSound
import app.lyrify.audio.ReplayGainTags
import app.lyrify.audio.audioChain
import app.lyrify.audio.from
import app.lyrify.settings.AdvancedSettings
import app.lyrify.settings.Settings
import app.lyrify.audio.SongLevels as StreamLevels

// The audio chain in the player (A1's app.lyrify.audio.AudioPipeline). GaplessEngine builds its audio sink with
// [KjbAudioProcessorChain] around [AudioChain.processors]; a crossfade engine (A2) asks again for its second player, as
// processors are never shared between sinks. The speed stage (CleanSonicProcessor) runs after these, behind Media3's
// silence-skipping stage, which takes 16-bit PCM only: the chain hands 16-bit on, and the sink's float output stays OFF
// (it would bypass the chain).

/**
 * What the chain needs about the stream playing, by its media id (the queue item's uid): whether its queue plays one
 * album in track order ([albumInOrder]: album gain in Auto levelling, no crossfade inside an album).
 */
interface SongLevels {
    fun albumInOrder(mediaId: String): Boolean
}

object AudioChain {
    /**
     * A new chain for one player: Volume levelling and its boost from [settings], and the equalizer of the output playing
     * ([eq], LiveEq's sound), both read again at every buffer so a change is heard at once; each song's levels from the
     * tags its renderer read ([streams]) and its queue ([levels]).
     */
    fun processors(settings: () -> Settings, levels: SongLevels, streams: StreamTags, eq: () -> EqSound): List<AudioProcessor> =
        audioChain(PipelineSnapshot(settings, eq)::get) { stream -> streams.levelsOf(stream, levels) }

    /** Whether any stage changes the sound now (levelling, the equalizer, balance): offload must then stay off. */
    fun processing(settings: Settings, eq: EqSound): Boolean = AudioPipelineSettings.of(settings, eq).processing
}

/**
 * The sink's processors as Media3's DefaultAudioSink.DefaultAudioProcessorChain lays them out ([chain], then silence
 * skipping, then speed), with Media3's Sonic swapped for [CleanSonicProcessor]: a speed change (a Camp drift correction,
 * the Speed sheet) drains the speed stage with no silence padded in, so it is not heard as a dropout and a click.
 */
class KjbAudioProcessorChain(chain: List<AudioProcessor>) : AudioProcessorChain {
    private val silenceSkipping = SilenceSkippingAudioProcessor()
    private val speed = CleanSonicProcessor()
    private val processors: Array<AudioProcessor> = (chain + silenceSkipping + speed).toTypedArray()

    override fun getAudioProcessors(): Array<AudioProcessor> = processors

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        speed.setSpeed(playbackParameters.speed)
        speed.setPitch(playbackParameters.pitch)
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean {
        silenceSkipping.setEnabled(skipSilenceEnabled)
        return skipSilenceEnabled
    }

    override fun getMediaDuration(playoutDuration: Long): Long =
        if (speed.isActive) speed.getMediaDuration(playoutDuration) else playoutDuration

    override fun getSkippedOutputFrameCount(): Long = silenceSkipping.skippedFrames
}

/** Whether audio offload may run: Advanced "Audio offload" is on, and nothing in the chain processes the sound. */
fun offloadAllowed(advanced: AdvancedSettings, processing: Boolean): Boolean = advanced.audioOffload && !processing

/**
 * Whether offload may run now: [offloadAllowed], once the equalizer's profiles are read ([eq] is null until then); never
 * while a [camp] is live, its player's speed and place kept to the Camp's (council round 6, Fable F3).
 */
fun offloadWanted(settings: Settings, eq: EqSound?, camp: Boolean): Boolean = !camp && eq != null && offloadAllowed(settings.advanced, AudioChain.processing(settings, eq))

/**
 * Audio offload as the engine applies it ([apply]), so the chain never drops out mid-song: off at once whenever some
 * stage starts processing; back on only at the next song start, and only if nothing processes then (an equalizer just
 * switched off is still gliding to unity). The engine starts with offload off. Main thread.
 */
class OffloadGate(private val apply: (Boolean) -> Unit) {
    private var wanted = false
    private var on = false

    /** What [offloadWanted] says now. */
    fun wanted(allowed: Boolean) {
        wanted = allowed
        if (!allowed && on) {
            on = false
            apply(false)
        }
    }

    fun songStarted() {
        if (wanted && !on) {
            on = true
            apply(true)
        }
    }
}

/**
 * The ReplayGain tags of each stream the audio renderer took on, by its period uid. The renderer reads a song ahead of
 * the chain playing it, so the chain looks a song's tags up here when that song reaches it. Only the last [KEPT] streams
 * are kept. Written and read on the playback thread, once per stream.
 */
class StreamTags {
    private val tags = object : LinkedHashMap<Any, ReplayGainTags>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, ReplayGainTags>?): Boolean = size > KEPT
    }

    /** The renderer took on the stream of period [periodUid], whose track carries [metadata]. */
    @Synchronized
    fun record(periodUid: Any, metadata: Metadata?) {
        tags[periodUid] = ReplayGainTags.from(metadata)
    }

    /** What levelling knows about [stream]: its tags, and whether its queue plays its album in order. Untagged: none. */
    @Synchronized
    fun levelsOf(stream: StreamMetadata, levels: SongLevels): StreamLevels {
        val uid = stream.periodUid ?: return StreamLevels.NONE
        val song = tags[uid]?.takeIf { it != ReplayGainTags.NONE } ?: return StreamLevels.NONE
        return StreamLevels(song, mediaIdOf(stream.timeline, uid)?.let(levels::albumInOrder) ?: false)
    }

    private fun mediaIdOf(timeline: Timeline?, uid: Any): String? {
        val index = timeline?.getIndexOfPeriod(uid) ?: return null
        if (index == C.INDEX_UNSET) return null
        val window = timeline.getPeriod(index, Timeline.Period()).windowIndex
        return timeline.getWindow(window, Timeline.Window()).mediaItem.mediaId
    }

    private companion object {
        /** The stream playing, the next one read ahead, and a few for seeks back and forth. */
        const val KEPT: Int = 8
    }
}

/**
 * The settings as one chain reads them: made again only when [settings] or [eq] hands a new value, so a buffer
 * allocates nothing. One per chain; its stages all run on the playback thread.
 */
private class PipelineSnapshot(private val settings: () -> Settings, private val eq: () -> EqSound) {
    private var from: Settings? = null
    private var fromEq: EqSound? = null
    private var made = AudioPipelineSettings()

    fun get(): AudioPipelineSettings {
        val now = settings()
        val sound = eq()
        if (now !== from || sound !== fromEq) {
            made = AudioPipelineSettings.of(now, sound)
            from = now
            fromEq = sound
        }
        return made
    }
}

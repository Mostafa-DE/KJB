package app.lyrify.player

import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import app.lyrify.tags.PlaybackYield
import app.lyrify.tags.TagsGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * KJB's player as the tag writer sees it ([PlaybackYield], [TagsGraph.player]) while the player's service runs, so a song
 * can be edited, and undone, while KJB plays it. The songs it has open are the one playing or paused, the next one
 * (round to the first), which gapless playback or Crossfade's second player may have opened already, and the one
 * before it, which Crossfade may still be fading out; kept as the
 * engine changes, so the writer's thread reads them without asking the main thread. Around a write in place the engine
 * stops where it is, its queue and place kept and every song file let go (Crossfade's waiting player too), and then
 * comes back to the same song and place, playing if it played. The engine on [main] only.
 */
class PlayerYield(private val main: CoroutineContext = Dispatchers.Main.immediate) : ServicePart, PlaybackYield {
    private var engine: PlaybackEngine? = null

    @Volatile
    private var open: Set<String> = emptySet()

    /** Where [letGo] stopped the player. Main thread only. */
    private var stopped: Spot? = null

    /** A stopped player's song by [uid], its place, and whether it [played]. */
    private class Spot(val uid: Long, val positionMs: Long, val played: Boolean)

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        val core = PlayerGraph.core(service)
        attach(service.playbackEngine) { uid -> core.book.value.current?.items?.firstOrNull { it.uid == uid }?.song?.path }
        TagsGraph.player = this
    }

    override fun stop() {
        if (TagsGraph.player === this) TagsGraph.player = null
        engine = null
        open = emptySet()
    }

    /** Follows [engine], whose songs are files at the paths [pathOf] gives by uid. Main thread. */
    internal fun attach(engine: PlaybackEngine, pathOf: (Long) -> String?) {
        this.engine = engine
        val follow = {
            val loaded = engine.loaded
            val at = engine.index
            // The one before, round to the last, may still be fading out on Crossfade's other player.
            open = if (at < 0) emptySet() else listOf(at - 1 + loaded.size, at, at + 1).mapNotNullTo(HashSet()) { pathOf(loaded[it % loaded.size]) }
        }
        engine.addListener(object : EngineListener {
            override fun onChanged() = follow()
        })
        follow()
    }

    override fun holding(): Set<String> = open

    override suspend fun letGo() {
        withContext(main) {
            val engine = engine ?: return@withContext
            // A player stopped already (an error, the queue's end) has nothing open, and nothing to come back to.
            stopped = engine.loaded.getOrNull(engine.index)?.takeIf { engine.playbackState != Player.STATE_IDLE }?.let { Spot(it, engine.positionMs, engine.playWhenReady) }
            engine.stop()
        }
        // One more turn of the main thread: a player the engine let go of (Crossfade's waiting one) is released on it.
        withContext(main) {}
    }

    override suspend fun comeBack() = withContext(NonCancellable + main) {
        val spot = stopped ?: return@withContext
        stopped = null
        val engine = engine ?: return@withContext
        // Moved meanwhile (a tap on another song, the service gone): left as it is.
        val at = engine.loaded.indexOf(spot.uid)
        if (engine.playbackState != Player.STATE_IDLE || at < 0) return@withContext
        engine.prepare()
        engine.seek(at, spot.positionMs)
        engine.setPlayWhenReady(spot.played)
    }
}

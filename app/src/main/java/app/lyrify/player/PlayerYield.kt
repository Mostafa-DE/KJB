package app.lyrify.player

import androidx.media3.session.MediaLibraryService
import app.lyrify.tags.PlaybackYield
import kotlinx.coroutines.Dispatchers
import kotlin.coroutines.CoroutineContext

/**
 * KJB's player as the tag writer sees it ([PlaybackYield]), while the player's service runs.
 */
class PlayerYield(private val main: CoroutineContext = Dispatchers.Main.immediate) : ServicePart, PlaybackYield {
    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) = Unit

    /** Follows [engine], whose songs are files at the paths [pathOf] gives by uid. */
    internal fun attach(engine: PlaybackEngine, pathOf: (Long) -> String?) = Unit

    override fun holding(): Set<String> = emptySet()

    override suspend fun letGo() = Unit

    override suspend fun comeBack() = Unit
}

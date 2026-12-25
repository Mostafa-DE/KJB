package app.lyrify.player

import app.lyrify.library.LibraryState
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import okio.Path
import platform.MediaPlayer.MPRemoteCommand
import platform.UIKit.UIImage

/** Tells iOS nothing yet. */
@Suppress("UNUSED_PARAMETER")
internal class NowPlaying(player: IosPlayerGraph, library: StateFlow<LibraryState>, settings: StateFlow<Settings>, campSpeed: StateFlow<Speed?>, fileAt: (String) -> Path?, scope: CoroutineScope, listen: (MPRemoteCommand, (Double?) -> Unit) -> () -> Unit) {
    fun again() = Unit

    fun close() = Unit
}

@Suppress("UNUSED_PARAMETER")
internal fun listenTo(command: MPRemoteCommand, pressed: (Double?) -> Unit): () -> Unit = {}

@Suppress("UNUSED_PARAMETER")
internal fun lockCover(own: ByteArray): UIImage? = null

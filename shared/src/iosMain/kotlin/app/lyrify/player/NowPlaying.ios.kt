package app.lyrify.player

import app.lyrify.library.LibraryState
import app.lyrify.library.SongPicture
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatus
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess

/** Tells iOS nothing, and its buttons do nothing. */
@Suppress("UNUSED_PARAMETER")
internal class NowPlaying(player: IosPlayerGraph, library: StateFlow<LibraryState>, settings: StateFlow<Settings>, campSpeed: StateFlow<Speed?>, picture: (String) -> SongPicture?, scope: CoroutineScope, listen: (MPRemoteCommand, (Double?) -> MPRemoteCommandHandlerStatus) -> () -> Unit, read: (SongPicture) -> CoverFound<ByteArray>? = SongPicture::read) {
    private val targets = MPRemoteCommandCenter.sharedCommandCenter().run {
        listOf(playCommand, pauseCommand, togglePlayPauseCommand, nextTrackCommand, previousTrackCommand, skipForwardCommand, skipBackwardCommand, changePlaybackPositionCommand)
    }.map { button -> listen(button) { MPRemoteCommandHandlerStatusSuccess } }

    fun refused() = Unit

    fun anew() = Unit

    fun again() = Unit

    fun close() = targets.forEach { it() }
}

@Suppress("UNUSED_PARAMETER")
internal fun listenTo(command: MPRemoteCommand, pressed: (Double?) -> MPRemoteCommandHandlerStatus): () -> Unit = {}

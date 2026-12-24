package app.lyrify.ui

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.lyrify.LOG_TAG
import app.lyrify.media.CurrentTrack
import app.lyrify.media.NowPlayingListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

// Another app's song and its session for the Now bar (NowBar.kt in :shared-ui), Android's alone (Companion mode).

/** This song as the Now bar shows it; its cover is the session's own bitmap, never a copy ([nowCover]). */
fun CurrentTrack.forBar(): OtherNow = OtherNow(title, nowCover(this), paths, player?.name, player?.packageName)

/**
 * The session the listener follows ([followed], NowPlaying.followed), for the Now bar's ring and Play/Pause: its play
 * state as it changes, and its controls. Null without notification access, and from the moment that session ends.
 */
@Composable
fun rememberOtherSession(followed: MediaSession.Token?): OtherSession? {
    val context = LocalContext.current
    var controller by remember(followed) { mutableStateOf<MediaController?>(null) }
    // The sessions are looked up off the main thread (a call into the system as KJB comes back, area council u1); their
    // changes are heard on it, from before the lookup, whose older list then gives way to a change heard meanwhile.
    LaunchedEffect(context, followed) {
        val manager = context.getSystemService(MediaSessionManager::class.java)
        val listener = ComponentName(context, NowPlayingListener::class.java)
        var heard = false
        val changed = MediaSessionManager.OnActiveSessionsChangedListener { sessions ->
            heard = true
            controller = followedSession(sessions.orEmpty(), followed) { it.sessionToken }
        }
        try {
            if (followed != null) {
                try {
                    manager.addOnActiveSessionsChangedListener(changed, listener)
                    val found = withContext(Dispatchers.IO) { followedSession(manager.getActiveSessions(listener), followed) { it.sessionToken } }
                    if (!heard) controller = found
                } catch (e: SecurityException) {
                    // Notification access was turned off: the bar shows the song without its controls.
                    Log.d(LOG_TAG, "now bar: no session access (${e.javaClass.simpleName})")
                }
            }
            awaitCancellation()
        } finally {
            manager.removeOnActiveSessionsChangedListener(changed)
        }
    }
    val session = remember(controller) { controller?.let(::OtherSession) }
    DisposableEffect(session) {
        session?.let { it.controller.registerCallback(it.callback, Handler(Looper.getMainLooper())) }
        onDispose { session?.let { it.controller.unregisterCallback(it.callback) } }
    }
    return session?.takeUnless { it.ended }
}

/** Another app's session while the Now bar shows it: its [playback] as it changes, and whether it [ended]. */
@Stable
class OtherSession internal constructor(internal val controller: MediaController) {
    var playback: OtherPlayback? by mutableStateOf(playbackOf(controller))
        private set

    var ended: Boolean by mutableStateOf(false)
        private set

    internal val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            playback = playbackOf(controller)
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            playback = playbackOf(controller)
        }

        override fun onSessionDestroyed() {
            ended = true
            playback = null
        }
    }

    /** Pauses the app while it [playing], else plays it, as its own button would; a session that died meanwhile does nothing. */
    fun playPause(playing: Boolean) {
        try {
            if (playing) controller.transportControls.pause() else controller.transportControls.play()
        } catch (e: RuntimeException) {
            Log.w(LOG_TAG, "now bar: the other app's session did not take the command (${e.javaClass.simpleName})")
        }
    }
}

private fun playbackOf(controller: MediaController): OtherPlayback? {
    val state = controller.playbackState ?: return null
    return OtherPlayback(
        playing = state.state == PlaybackState.STATE_PLAYING || state.state == PlaybackState.STATE_BUFFERING,
        positionMs = state.position,
        reportedAt = state.lastPositionUpdateTime,
        speed = state.playbackSpeed,
        durationMs = controller.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 },
    )
}

/**
 * The session among [sessions] whose [token] is the one the listener follows ([followed], NowPlaying.followed); null
 * when it is gone. Never another session of the same app: that one may be paused, or another player of the app.
 */
fun <C, T> followedSession(sessions: List<C>, followed: T?, token: (C) -> T): C? = followed?.let { sessions.firstOrNull { session -> token(session) == it } }

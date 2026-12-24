package app.lyrify.player

import android.os.SystemClock
import androidx.media3.session.MediaLibraryService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// The sleep timer (milestone P2): by time or by songs, the music fading out over the last 15 s on an ease-out curve
// and then pausing, its volume given back for the next play. The screens set it ([PlayerExtras.sleep]); [SleepDriver]
// runs it in the service, on the player.

/**
 * The sleep timer in the service: [SleepDriver] on the engine, told of the songs that end and of the queue left with
 * nothing to play. A timer ends with the service.
 */
class SleepPart : ServicePart {
    private var scope: CoroutineScope? = null
    private var extras: PlayerExtras? = null
    private var driver: SleepDriver? = null

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        val engine = service.playbackEngine
        val shared = PlayerGraph.extras(service).also { extras = it }
        val driver = SleepDriver(
            EngineExtras(engine),
            shared.sleep,
            SystemClock::elapsedRealtime,
            stopped = { shared.say(ExtrasSaid.SleepEnded) },
            parked = { shared.parked = engine.loaded.getOrNull(engine.index) },
        ).also { this.driver = it }
        engine.addListener(object : EngineListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                if (natural) driver.songEnded()
            }

            override fun onSeeked(fromMs: Long, toMs: Long) = driver.seeked(toMs)

            override fun onEnded() = driver.queueEnded()
        })
        scope = partScope().also { it.launch { driver.run() } }
    }

    override fun queueStopped() {
        driver?.queueEnded()
    }

    override fun stop() {
        scope?.cancel()
        scope = null
        driver = null
        extras?.sleep?.value = null
    }
}

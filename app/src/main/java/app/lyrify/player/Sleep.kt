package app.lyrify.player

import android.os.SystemClock
import androidx.media3.session.MediaLibraryService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// The sleep timer (milestone P2): by time or by songs, the music fading out over the last 15 s on an ease-out curve
// and then pausing, its volume given back for the next play. The screens set it ([PlayerExtras.sleep]); [SleepDriver]
// runs it in the service, on the player.

/**
 * The sleep timer on the player ([port]), in the service: the fade over the last 15 s and the stop, the same for a time,
 * "End of song" and a count of songs. By songs it counts the songs that play to their end ([songEnded]); after the last
 * one the music stops at the start of the next song, as a paused player waits. The stop pauses first, then gives the
 * volume back, so the next play is never silent. The fade is the player's volume only: the crossfade engine scales its
 * own gains by it, and volume levelling works in the audio chain, so neither fights it. [timer] is shared with the
 * screens; [stopped] hears each stop. Main thread.
 */
class SleepDriver(
    private val port: ExtrasPort,
    private val timer: MutableStateFlow<SleepTimer?>,
    private val clock: () -> Long,
    private val stopped: () -> Unit = {},
    /** The music stopped at the start of a song (after the last song): that song is parked there. */
    private val parked: () -> Unit = {},
) {
    /** Runs until cancelled: each timer set, until it stops or is turned off; without one the volume is full. */
    suspend fun run() {
        timer.collectLatest { running ->
            if (running == null) {
                port.volume = 1f
                awaitCancellation()
            }
            while (true) {
                val step = sleepStep(running, clock(), port.positionMs, port.durationMs, port.speed)
                if (step.stops) return@collectLatest stop()
                port.volume = step.volume
                delay(step.nextMs ?: awaitCancellation())
            }
        }
    }

    /** The user jumped inside the song playing, to [toMs]: "End of chapter" now ends the chapter landed in. */
    fun seeked(toMs: Long) {
        val running = timer.value as? SleepTimer.ByChapter ?: return
        timer.value = running.seekedTo(toMs)
    }

    /** A song played to its end (the next one starts, or the same again for Repeat one). */
    fun songEnded() {
        if (timer.value is SleepTimer.ByChapter) return stop()
        val running = timer.value as? SleepTimer.BySongs ?: return
        val after = sleepAfterSong(running)
        if (after != null) {
            timer.value = after
            return
        }
        // The next song has just started, faded to nothing: it waits at its start.
        port.setPlayWhenReady(false)
        port.seek(port.index, 0)
        parked()
        stop()
    }

    /**
     * Nothing is left to play: the queue played to its end with Repeat off, or the song playing left it with none after
     * it ([ServicePart.queueStopped]). The player waits paused already; a timer by songs is done, as when it fires, and
     * one by time runs on.
     */
    fun queueEnded() {
        if (timer.value is SleepTimer.BySongs) stop()
    }

    private fun stop() {
        port.setPlayWhenReady(false)
        port.volume = 1f
        timer.value = null
        stopped()
    }
}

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

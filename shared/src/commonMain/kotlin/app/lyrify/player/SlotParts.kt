package app.lyrify.player

import app.lyrify.books.BookChapters
import app.lyrify.books.BookDriver
import app.lyrify.books.BookStore
import app.lyrify.books.bookSpeeds
import app.lyrify.books.playingBook
import app.lyrify.books.toPlace
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.settings.RememberPlace
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * What the sleep timer, the extras and book mode do in Android's service (SleepPart, ExtrasPart and BookPart), on the
 * iPhone's [engine]. Its owner passes the engine's calls on once it did its own work for them. [play] is the owner's Play
 * or Pause, so the phone's states know of the timer's pause; [speedChanged] tells that the place moves on at another
 * speed. [ticks] is elapsed realtime in ms. Main thread.
 */
internal class SlotParts(
    private val engine: SlotEngine,
    private val core: PlayerCore,
    private val library: StateFlow<LibraryState>,
    private val extras: PlayerExtras,
    books: BookStore,
    private val chapters: BookChapters,
    /** A live Camp's speed, null outside one (CampPart.speed on Android). */
    campSpeed: StateFlow<Speed?>,
    mode: () -> RememberPlace,
    private val play: (Boolean) -> Unit,
    private val speedChanged: () -> Unit,
    ticks: () -> Long,
) {
    private val port = object : ExtrasPort, PlayerPort by engine {
        override val playing: Boolean get() = engine.isPlaying
        override val durationMs: Long get() = engine.durationMs
        override val speed: Float get() = engine.speed

        override fun setPlayWhenReady(play: Boolean) = this@SlotParts.play(play)

        override fun setSpeed(speed: Float, pitch: Float) {
            engine.setSpeed(speed, pitch, keepPitch = speed != pitch)
            speedChanged()
        }

        override var volume: Float
            get() = engine.volume
            set(value) {
                engine.volume = value.coerceIn(0f, 1f)
            }
    }

    private val sleep = SleepDriver(port, extras.sleep, ticks, stopped = { extras.say(ExtrasSaid.SleepEnded) }, parked = { extras.parked = playingUid() })
    private val driver = ExtrasDriver(port, extras, { uid -> playingOf(uid, core, library, port)?.takeIf { uid == playingUid() } }, bookSpeeds(core, library, books), campSpeed, mode)
    private val book = BookDriver(
        port,
        { playingBook(core.book.value.current, songs(), started ?: playingUid()) },
        books,
        goTo = { start -> core.upkeep { it.toPlace(start, songs(), core.now()).book } },
        core::savePlace,
        core::started,
        { songs() != null },
        core::now,
    )

    /** The song told to [book] as started, once the engine has gone on past it: its file is gone. Else null, and the one playing counts. */
    private var started: Long? = null

    private fun songs(): Library? = (library.value as? LibraryState.Ready)?.library

    private fun playingUid(): Long? = engine.loaded.getOrNull(engine.index)

    /** Runs until cancelled. */
    suspend fun run() = coroutineScope {
        launch { sleep.run() }
        launch { driver.run() }
        launch { book.run() }
        // The chapters of a single file playing, read once for the player and the sleep timer.
        launch {
            combine(core.book, library) { queues, state -> playingBook(queues.current, (state as? LibraryState.Ready)?.library)?.book }
                .distinctUntilChanged()
                .collect { it?.let(chapters::ensure) }
        }
    }

    // In the order of the service's parts: the timer may stop a song that has just started.

    /**
     * A song whose file is gone is told once the engine is on the one after it: it ends the song before it and starts
     * the book's part, as on Android, but takes no place and unparks nothing, which would be the next song's. A part
     * repeating takes the engine back before the starts still to be told: those songs are after it, and the book stays in
     * the part repeating. A book never repeats, so the engine passes a song only forward.
     */
    fun songStarted(uid: Long, lap: Boolean, natural: Boolean) {
        val at = playingUid()
        if (natural) sleep.songEnded()
        val parked = extras.parked
        driver.songStarted(uid, lap, natural)
        if (uid != at) extras.parked = parked
        started = uid.takeIf { engine.loaded.indexOf(it) in 0 until engine.index }
        book.songStarted(uid, lap, natural)
        started = null
    }

    fun playingChanged(playing: Boolean) {
        driver.playingChanged(playing)
        book.playingChanged(playing)
    }

    fun seeked(toMs: Long) {
        sleep.seeked(toMs)
        driver.seeked(toMs)
        book.seeked(toMs)
    }

    /** The queue played to its end, and waits at its first song. */
    fun ended() {
        sleep.queueEnded()
        driver.ended()
        book.ended()
    }

    /** The song playing left the queue with none after it (`ServicePart.queueStopped` in :app). */
    fun queueStopped() = sleep.queueEnded()

    /** The player closes, a timer with it. */
    fun stopped() {
        extras.sleep.value = null
        driver.stopped()
        book.stopped()
    }
}

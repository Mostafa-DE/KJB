package app.lyrify.books

import androidx.media3.common.PlaybackException
import androidx.media3.session.MediaLibraryService
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.player.EngineListener
import app.lyrify.player.Move
import app.lyrify.player.OpenedFiles
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerPort
import app.lyrify.player.ServicePart
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.partScope
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.NoPlayEvents
import app.lyrify.stats.PlayEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

// Book mode (research section 3): a book's queue (SourceKind.BOOK) plays with 30 s back and forward in place of Previous
// and Next, at the book's own speed, without crossfade or Repeat, its place kept in `books.json` every 15 s and at every
// pause, part change and stop, and its plays never logged.

/**
 * The "Opened file" queue playing, when it is left on a book's file, made that book's queue ([openedAsBook]) while the
 * player is [paused] (not asked to play), and its place kept in `books.json` ([books], [keptFor]): a cache copy is looked
 * up by [copyOf] first (by its name and size, off the main thread), the library's own file needs no lookup. Main thread.
 */
suspend fun PlayerCore.openedIntoBook(library: Library, books: BookStore, copyOf: suspend (String) -> Song?, paused: () -> Boolean) {
    // A change asked for before the queues are read waits for them (PlayerCore.switch would), and is then looked at anew.
    ready.first { it }
    val item = book.value.current?.takeIf { it.source.kind == SourceKind.OPENED }?.current?.song ?: return
    val copy = if (library.bookOf(item.path) == null) copyOf(item.path) else null
    // Play pressed meanwhile: it goes on as it is, and becomes the book at its next pause.
    if (!paused()) return
    val was = book.value.currentId
    switch { it.openedAsBook(library, books.state.value, { ref -> copy?.takeIf { ref == item } }, now()) }
    if (book.value.currentId != was) books.change { it.keptFor(book.value, library, now()) }
}

/**
 * "Resume" on queue [queueId] from the queues pages ([resumeAsBook]), once the queues are read: an "Opened file" queue's
 * cache copy is looked up by [copyOf] first, and the place an Opened file queue goes on at as its book is kept in
 * `books.json` ([books], [keptFor]). False, changing nothing, when another queue started while the copy was looked up:
 * the later start wins. Like any Resume, a queue started ([Move.START]) for the play counter. Main thread.
 */
suspend fun PlayerCore.resumeIntoBook(queueId: String, library: Library?, books: BookStore, copyOf: suspend (String) -> Song?): Boolean {
    ready.first { it }
    val was = book.value.currentId
    val item = book.value.queue(queueId)?.takeIf { it.source.kind == SourceKind.OPENED }?.current?.song
    val copy = if (library != null && item != null) copyOf(item.path) else null
    if (book.value.currentId != was) return false
    switch(Move.START) { it.resumeAsBook(queueId, library, books.state.value, { ref -> copy?.takeIf { ref == item } }, now()) }
    if (item != null) books.change { it.keptFor(book.value, library, now()) }
    return true
}

/**
 * Turns the "Opened file" queue into its book whenever the player is left [paused] on it ([openedIntoBook]): as the
 * queues are read, as the library is read or changes, and at each pause. Runs until cancelled. Main thread.
 */
suspend fun PlayerCore.openedIntoBooks(library: Flow<LibraryState>, paused: StateFlow<Boolean>, books: BookStore, copyOf: suspend (Library, String) -> Song?) {
    combine(book, library, paused) { queues, state, still -> Triple(queues, state, still) }.collect { (queues, state, still) ->
        val known = (state as? LibraryState.Ready)?.library ?: return@collect
        if (!still || queues.current?.source?.kind != SourceKind.OPENED) return@collect
        openedIntoBook(known, books, { path -> copyOf(known, path) }) { paused.value }
    }
}

/** The speed of the book playing, as `books.json` has it; null while music plays: the player's speed follows it (player/PlaybackExtras.kt). */
fun bookSpeeds(core: PlayerCore, library: StateFlow<LibraryState>, store: BookStore): Flow<Speed?> =
    combine(core.book, library, store.state) { queues, state, books ->
        playingBook(queues.current, (state as? LibraryState.Ready)?.library)?.let { books.speedOf(it.book) }
    }.distinctUntilChanged()

/**
 * The play counter's events ([next]) without a book part's: a play whose song [isBook] when it starts is never logged
 * with the music, all its events going to the book log ([bookLog]) instead.
 */
class BookPlayFilter(private val next: PlayEvents, private val bookLog: PlayEvents = NoPlayEvents, private val isBook: (String) -> Boolean) : PlayEvents {
    /** The plays of books going on, by play id. */
    private val books = HashSet<Long>()

    override fun onEvent(event: PlayEvent) {
        if (event is PlayEvent.Started && isBook(event.song.path)) books += event.playId
        if (event.playId in books) {
            if (event is PlayEvent.Ended) books -= event.playId
            bookLog.onEvent(event)
            return
        }
        next.onEvent(event)
    }
}

/**
 * Keeps the place of the book playing in `books.json` ([store]) from the player ([port]): every [BOOK_SAVE_EVERY_MS]
 * while it plays, at every pause, when a part plays to its end and the next starts, as the service stops, and when
 * music or another book takes over, where it was last seen (to the second); the book's last part played to its end
 * makes it finished. [playing] names the book and part playing now, null for music. A book started before its place could
 * be read is taken to it once it is ([goTo], [BookStore.goesBack]). Main thread.
 */
class BookDriver(
    private val port: PlayerPort,
    private val playing: () -> PlayingBook?,
    private val store: BookStore,
    private val goTo: (BookStart) -> Unit,
    private val clock: () -> Long,
) {
    private val sounding = MutableStateFlow(false)

    /** The book's part last seen playing, and where: at a song change the player is in the next song already. */
    private var current: PlayingBook? = null
    private var lastMs: Long = 0

    /** The part playing could not be played: the next start is the player's own skip. */
    private var failed = false

    /** Runs until cancelled. */
    suspend fun run(): Unit = coroutineScope {
        launch { store.state.collect { goBack() } }
        sounding.collectLatest { on ->
            var looked = 0L
            while (on) {
                delay(LOOK_EVERY_MS)
                look()
                looked += LOOK_EVERY_MS
                if (!goBack() && looked % BOOK_SAVE_EVERY_MS == 0L) keep()
            }
        }
    }

    /**
     * A song started. Music or another book after a book keeps that book where it was last seen, or at its next part
     * when its part played to its end. A part that followed the one before by itself is kept at once. A jump in the
     * book (Continue, a chapter) is kept at the next save, never at once, as the player may not stand at its place yet.
     */
    fun songStarted(uid: Long, lap: Boolean, natural: Boolean) {
        val left = current
        val leftMs = lastMs
        val now = playing()
        current = now
        lastMs = port.positionMs
        if (now != null) {
            if (left?.book?.id == now.book.id && left.partIndex != now.partIndex && !natural && !failed) store.tapped(now)
            store.heard(now.book)
        }
        failed = false
        if (left != null && left.book.id != now?.book?.id) {
            leave(left, leftMs, natural)
        } else if (natural && !lap) {
            keep()
        }
    }

    fun playingChanged(playing: Boolean) {
        sounding.value = playing
        look()
        if (!playing) keep()
    }

    /** The user jumped inside the part playing, to [toMs] (a chapter, 30 s): kept at once, so nothing after it loses it. */
    fun seeked(toMs: Long) {
        val now = seen() ?: return
        current = now
        if (abs(toMs - lastMs) > OWN_SEEK_MS) store.chose(now.book)
        lastMs = toMs
        store.change { it.withPlace(now.book, BookPlace(now.partIndex, toMs), clock()) }
    }

    /** The song playing could not be played: the player skips to the next by itself. */
    fun failed() {
        failed = true
    }

    /** The queue played to its end with Repeat off: a book's last part is done, the book finished. */
    fun ended() {
        val now = playing() ?: return
        store.change { it.finished(now.book, clock()) }
    }

    /** The service stops. */
    fun stopped() = keep()

    private fun keep() {
        val now = playing()?.takeIf { !store.goesBack(it.book) } ?: return
        val at = BookPlace(now.partIndex, port.positionMs)
        store.change { it.withPlace(now.book, at, clock()) }
    }

    /** Notes the part playing and where. */
    private fun look() {
        val now = seen() ?: return
        current = now
        lastMs = port.positionMs
        store.heard(now.book)
    }

    /** The player goes to the kept place of the book playing, when that was read only after it started; false when it stays. */
    private fun goBack(): Boolean {
        val now = playing()?.takeIf { store.goesBack(it.book) } ?: return false
        store.chose(now.book)
        val kept = store.state.value.placeOf(now.book)
        if (kept.partIndex == now.partIndex && abs(kept.positionMs - port.positionMs) <= OWN_SEEK_MS) return false
        current = PlayingBook(now.book, kept.partIndex)
        lastMs = kept.positionMs
        goTo(BookStart(now.book, kept))
        return true
    }

    /** The book's part playing, unless the player is in another one it has not said it started yet. */
    private fun seen(): PlayingBook? {
        val now = playing() ?: return null
        val was = current
        return now.takeIf { was == null || was.book.id == now.book.id && was.partIndex == now.partIndex }
    }

    /** The player left [left]'s book at [atMs] of its part, or ([natural]) at the end of it: the next part, or finished. */
    private fun leave(left: PlayingBook, atMs: Long, natural: Boolean) {
        val book = left.book
        if (store.goesBack(book)) return
        store.change { state ->
            when {
                !natural -> state.withPlace(book, BookPlace(left.partIndex, atMs), clock())
                left.partIndex < book.parts.lastIndex -> state.withPlace(book, BookPlace(left.partIndex + 1, 0), clock())
                else -> state.finished(book, clock())
            }
        }
    }

    private companion object {
        /** How often the place is noted while a book plays. */
        const val LOOK_EVERY_MS: Long = 1_000

        /** A seek this near is the player's own (back where it stood, the start of a part just begun), or changes nothing. */
        const val OWN_SEEK_MS: Long = 3_000
    }
}

/** Book mode in the service: [BookDriver] on the engine, and the chapters of the book playing read. */
class BookPart : ServicePart {
    private var scope: CoroutineScope? = null
    private var driver: BookDriver? = null

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        val scope = partScope().also { scope = it }
        val engine = service.playbackEngine
        val core = PlayerGraph.core(service)
        val library = LibraryGraph.repository(service).state
        val chapters = BooksGraph.chapters(service)
        fun playing(): PlayingBook? = playingBook(core.book.value.current, (library.value as? LibraryState.Ready)?.library, engine.loaded.getOrNull(engine.index))
        val store = BooksGraph.store(service)
        val made = BookDriver(engine, ::playing, store, { start -> core.upkeep { it.toPlace(start, (library.value as? LibraryState.Ready)?.library, core.now()).book } }, System::currentTimeMillis)
        driver = made
        // Left paused by the user, not waiting on a load or a call: what the player is asked to do, not whether it sounds.
        val paused = MutableStateFlow(!engine.playWhenReady)
        engine.addListener(object : EngineListener {
            override fun onChanged() {
                paused.value = !engine.playWhenReady
            }

            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) = made.songStarted(uid, lap, natural)

            override fun onPlayingChanged(playing: Boolean) {
                made.playingChanged(playing)
                paused.value = !engine.playWhenReady
            }

            override fun onSeeked(fromMs: Long, toMs: Long) = made.seeked(toMs)

            override fun onError(error: PlaybackException, next: Int) = made.failed()

            // The service parks the queue at its first song first (PlaybackService's Follower).
            override fun onEnded() = made.ended()
        })
        made.playingChanged(engine.isPlaying)
        scope.launch { made.run() }
        // An "Opened file" queue left paused on a book's file goes on as its book (BK1): on a restart or an update, on a
        // pause, and once the library is read, so any Play resumes it as a book.
        scope.launch { core.openedIntoBooks(library, paused, store) { known, path -> OpenedFiles.libraryCopyOf(service, path, known.all) } }
        // The chapters of a single file playing, read once for the player and the sleep timer.
        scope.launch {
            combine(core.book, library) { queues, state -> playingBook(queues.current, (state as? LibraryState.Ready)?.library)?.book }
                .distinctUntilChanged()
                .collect { book -> book?.let(chapters::ensure) }
        }
    }

    override fun stop() {
        driver?.stopped()
        driver = null
        scope?.cancel()
        scope = null
    }
}

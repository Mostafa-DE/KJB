package app.lyrify.books

import androidx.media3.session.MediaLibraryService
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.player.EngineListener
import app.lyrify.player.OpenedFiles
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerGraph
import app.lyrify.player.ServicePart
import app.lyrify.player.SourceKind
import app.lyrify.player.partScope
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.NoPlayEvents
import app.lyrify.stats.PlayEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
    switch { queues ->
        queues.openedAsBook(library, books.state.value, { ref -> copy?.takeIf { ref == item } }, now())
            .also { made -> playingBook(made?.book?.current, library)?.let { books.opened(it.book, queues.current!!.updatedAt) } }
    }
    if (book.value.currentId != was) books.change { it.keptFor(book.value, library, now()) }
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

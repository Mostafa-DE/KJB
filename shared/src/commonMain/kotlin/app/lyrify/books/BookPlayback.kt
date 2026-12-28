@file:kotlin.jvm.JvmName("BookPlaybackShared")

package app.lyrify.books

import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.ExtrasPort
import app.lyrify.player.Move
import app.lyrify.player.PlayerCore
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SkipAmounts
import app.lyrify.player.SleepTimer
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.SongStart
import app.lyrify.player.Switched
import app.lyrify.player.skipAmounts
import app.lyrify.settings.PlaybackSettings
import app.lyrify.stats.NoPlayEvents
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/** A book's jumps back and forward, whatever the music's "Skip amounts". */
const val BOOK_SKIP_MS: Long = 30_000

/** How often the place of the book playing is kept while it plays: a crash loses at most this much. */
const val BOOK_SAVE_EVERY_MS: Long = 15_000

/** The seek buttons' jumps for [queue]: 30 s in a book, else the music's "Skip amounts" ([playback]). */
fun skipsFor(queue: Queue?, playback: PlaybackSettings): SkipAmounts = if (inBook(queue)) SkipAmounts(BOOK_SKIP_MS, BOOK_SKIP_MS) else skipAmounts(playback)

/** The source of [book]'s own queue: its key is the book's id. */
fun bookSource(book: Book): QueueSource = QueueSource(SourceKind.BOOK, book.id, book.title)

// A book started from anywhere (BK1, decided 2026-11-22): a list's tap on a book's file (an opened file, Folders, search,
// a playlist, a selection's Play), a queue's song, Resume or Play from start plays the book's own queue, as its card on
// the Books tab does, so a book always plays as a book. A song reached by playing on in a queue of music stays as it is.

/** Where a book started from one of its files plays from: [book] at [place]. */
data class BookStart(val book: Book, val place: BookPlace)

/**
 * Where the book of the file at [path] starts: at its place in `books.json` ([state]) for a book of one file, or for the
 * part that place is in; another part of a folder book from its start. Null for music, and for a file [library] does not
 * know (a copy of an opened file, or the library not read yet).
 */
fun bookStart(path: String, library: Library?, state: BookState): BookStart? {
    val book = library?.bookOf(path) ?: return null
    val part = book.parts.indexOfFirst { it.path == path }
    val kept = state.placeOf(book)
    return BookStart(book, if (part == kept.partIndex) kept else BookPlace(part, 0))
}

/**
 * [start]'s book plays: its own queue ([bookSource]) from [BookStart.place], the queue left kept in Recent. The book's
 * queue playing already on that part plays on where it is; on another part it goes there.
 */
fun QueueBook.playBook(start: BookStart, now: Long): Switched {
    val path = start.book.parts[start.place.partIndex].path
    val playing = current
    if (playing != null && playing.from(bookSource(start.book)) && playing.current?.song?.path == path) return Switched(this, toRecent = false)
    return playBookAt(start, now)
}

/**
 * [start]'s book plays from [BookStart.place] exactly: its own queue too, when that plays already ([own]), goes there
 * ([QueueBook.jump]), a part taken out of it put back first, after the last of the book's parts before it (by path:
 * one moved with Play next keeps no list place); else a new queue of its parts ([QueueBook.play]).
 */
private fun QueueBook.playBookAt(start: BookStart, now: Long, own: Queue? = current?.takeIf { it.from(bookSource(start.book)) }): Switched {
    val source = bookSource(start.book)
    val part = start.place.partIndex
    val at = own?.items?.indexOfFirst { it.song.path == start.book.parts[part].path } ?: -1
    val played = when {
        own == null -> play(start.book.parts.map { it.ref }, part, source, now)
        at >= 0 -> jump(own.id, at, now)
        else -> {
            val before = start.book.parts.take(part).mapTo(HashSet()) { it.path }
            val back = own.items.indexOfLast { it.song.path in before } + 1
            putBack(own.id, QueueItem(nextUid, start.book.parts[part].ref, sourceIndex = part), back).copy(nextUid = nextUid + 1).jump(own.id, back, now)
        }
    }
    val index = played.book.current?.index ?: return played
    return played.copy(book = played.book.place(index, start.place.positionMs))
}

/**
 * A bookmark's jump to [positionMs] in a book's file at [path] (BM1): the book's own queue plays from there
 * ([playBookAt]), as a book always does, also when another queue holds the file. Null for music, whose bookmarks jump
 * inside the queue playing ([app.lyrify.player.toSpot]).
 */
fun QueueBook.toBookmark(path: String, positionMs: Long, library: Library?, now: Long): Switched? {
    val book = library?.bookOf(path) ?: return null
    return playBookAt(BookStart(book, BookPlace(book.parts.indexOfFirst { it.path == path }, positionMs)), now)
}

/**
 * Chapter [index] of the book playing ([book]) from its start ([chapterPlace]), for the player's chapter Next and
 * Previous, a chapter's tap and the cover's swipe ([toPlace]), so no chapter is ever out of reach (BC1).
 */
fun QueueBook.toChapter(book: BookNow, index: Int, library: Library?, now: Long): Switched =
    toPlace(BookStart(book.book, chapterPlace(book, index)), library, now)

/**
 * The book playing goes to [start] ([playBookAt]) in its own queue, a part taken out of the queue put back first. That
 * queue is the one the player plays as the book, found by its key in [library] as [playingBook] does: also one saved
 * under the book's id before PF10.
 */
fun QueueBook.toPlace(start: BookStart, library: Library?, now: Long): Switched =
    playBookAt(start, now, own = current?.takeIf { inBook(it) && library?.book(it.source.key)?.id == start.book.id })

/**
 * [switched], what a list's tap or a queue's song, Resume or Play from start made of this book of queues; or, when the song
 * it starts is a book's part ([bookStart], by [library] and [state]) in a queue that is not that book's, the book's own
 * queue instead ([playBook]). A change that changed nothing starts nothing either.
 */
fun QueueBook.asBook(switched: Switched, library: Library?, state: BookState, now: Long): Switched {
    if (switched.book === this) return switched
    val queue = switched.book.current ?: return switched
    val start = queue.current?.song?.path?.let { bookStart(it, library, state) } ?: return switched
    if (playingBook(queue, library)?.book?.id == start.book.id) return switched
    return playBook(start, now)
}

/**
 * A list's tap, a queue's song or Play from start, in the app or the car ([change]), or the book's own queue when the song
 * it starts is a book's file ([asBook], by the [library] as it is then and [books]): a book always plays as a book. The
 * user's [move] is noted as [PlayerCore.switch] notes it, and the part it plays told to [books] ([BookStore.tapped], [BookStore.chose]).
 * False when refused (the host's copy of its Camp queue).
 */
fun PlayerCore.switchAsBook(library: () -> Library?, books: BookStore, move: Move = Move.PICK, change: (QueueBook) -> Switched): Boolean =
    switch(move) { queues ->
        val known = library()
        val made = change(queues)
        queues.asBook(made, known, books.state.value, now()).also { started ->
            val part = playingBook(started.book.current, known)?.takeIf { made.book !== queues } ?: return@also
            // The book's own queue plays the part from its start, the kept one too; any other goes by [bookStart].
            if (started === made) books.chose(part.book) else books.tapped(part, moved = started.book !== queues)
        }
    }

/**
 * The "Opened file" queue playing, left on a book's file, as that book's own queue ([playBook]): the library's file, or the
 * library's song a cache copy is ([copyOf], by its name and size). It goes on where it was listened to last: the queue's
 * own place when it played after the place `books.json` ([state]) keeps (since 3.1.0 an opened book kept nothing there),
 * else the book's place; when that is stamped after [now], the one of the two further on in book order. Null when
 * nothing changes: another queue, music, an unmatched copy, the library not read.
 */
fun QueueBook.openedAsBook(library: Library?, state: BookState, copyOf: (SongRef) -> Song?, now: Long): Switched? =
    current?.let { openedAsBook(it, library, state, copyOf, now) }

/** [openedAsBook] for [queue], playing or not: the book's queue plays, [queue] kept as it was (in Recent when it was left). */
private fun QueueBook.openedAsBook(queue: Queue, library: Library?, state: BookState, copyOf: (SongRef) -> Song?, now: Long): Switched? {
    if (queue.source.kind != SourceKind.OPENED) return null
    val ref = queue.current?.song ?: return null
    val path = ref.path.takeIf { library?.bookOf(it) != null } ?: copyOf(ref)?.path ?: return null
    val book = library?.bookOf(path) ?: return null
    val playedAt = state.entryOf(book)?.lastPlayedAt ?: Long.MIN_VALUE
    val opened = BookPlace(book.parts.indexOfFirst { it.path == path }, queue.positionMs)
    val place = when {
        // A stamp after now (a far-future one, or one a clock set back left ahead) orders nothing: the place further on.
        playedAt > now -> maxOf(state.placeOf(book), opened, compareBy({ it.partIndex }, { it.positionMs }))
        playedAt < queue.updatedAt -> opened
        else -> state.placeOf(book)
    }
    return playBookAt(BookStart(book, place), now)
}

/**
 * "Resume" on queue [queueId] ([QueueBook.resume]): an "Opened file" queue left on a book's file (a cache copy by
 * [copyOf]) goes on as that book where it was listened to last ([openedAsBook]); any other as a list's start would
 * ([asBook]).
 */
fun QueueBook.resumeAsBook(queueId: String, library: Library?, state: BookState, copyOf: (SongRef) -> Song?, now: Long): Switched =
    queue(queueId)?.let { openedAsBook(it, library, state, copyOf, now) } ?: asBook(resume(queueId, now), library, state, now)

/**
 * The place of the book [queues] play now kept in `books.json` as its own, at [now], [listenedTo] or not ([BookStore.keep]):
 * what an "Opened file" queue that became the book ([openedAsBook]) brings, so the Books tab's Continue and the next start
 * go on from there. Nothing for music, or before the library is read.
 */
fun BookStore.keepFor(queues: QueueBook, library: Library?, now: Long, listenedTo: Boolean) {
    val queue = queues.current ?: return
    val playing = playingBook(queue, library) ?: return
    keep(playing.book, BookPlace(playing.partIndex, queue.positionMs), now, listenedTo)
}

/** The book whose queue plays, and the part playing in it ([partIndex] in [Book.parts]). */
data class PlayingBook(val book: Book, val partIndex: Int)

/**
 * The book [queue] plays, with the part of its song [uid] (the queue's current one unless given); null for music, a book
 * gone from [library], or a song in the queue that is not one of the book's parts (added with Play next).
 */
fun playingBook(queue: Queue?, library: Library?, uid: Long? = queue?.current?.uid): PlayingBook? {
    if (queue == null || !inBook(queue) || library == null) return null
    val book = library.book(queue.source.key) ?: return null
    val path = queue.items.firstOrNull { it.uid == uid }?.song?.path ?: return null
    val part = book.parts.indexOfFirst { it.path == path }
    return if (part < 0) null else PlayingBook(book, part)
}

/**
 * Whether song [uid] of [queue] plays as a book's part, for Remember my place and the speeds: once the library is read
 * ([library]), one of the book's parts ([playingBook]); before that, every song of a book's queue, so a book restored
 * while the library loads never jumps to a place Remember my place kept.
 */
fun playsAsBook(queue: Queue?, library: Library?, uid: Long): Boolean = inBook(queue) && (library == null || playingBook(queue, library, uid) != null)

/**
 * "End of chapter" in a single file of [chapters] at [positionMs]: stop at the end of the chapter playing, never past the
 * next later chapter's start (chapters kept before [chaptersInOrder] said so may end later); null without chapters.
 */
fun sleepToChapterEnd(chapters: List<Chapter>, positionMs: Long): SleepTimer.ByChapter? {
    if (chapters.isEmpty()) return null
    val starts = chapters.map { it.startMs }.distinct()
    val ends = chapters.map { chapter -> starts.getOrNull(starts.binarySearch(chapter.startMs) + 1)?.coerceAtMost(chapter.endMs) ?: chapter.endMs }
    return SleepTimer.ByChapter(ends[chapterAt(chapters, positionMs).coerceAtLeast(0)], ends)
}

/**
 * The player's plays for the play counter and friends sharing ([next]) without a book part's: a play whose song [isBook]
 * when it starts is never told with the music, all its events going to the book log ([bookLog]) instead.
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
 * Whether a play of the file at [path] is a book's, for [BookPlayFilter]: a book's part as the lyrics
 * judge it ([isBookPart]: by [library] once it is read, else by what the path says), or, while the library is read, any
 * song of a book's [queue], as [playsAsBook] decides then: a book resumed in its queue on a cold start is no music play.
 */
fun playIsBook(path: String, queue: Queue?, library: Library?): Boolean = isBookPart(path, library) || library == null && inBook(queue)

/**
 * "Resume" on queue [queueId] from the queues pages ([resumeAsBook]), once the queues are read: an "Opened file" queue's
 * cache copy is looked up by [copyOf] first, and the place an Opened file queue goes on at as its book is kept in
 * `books.json` ([books], [keepFor]). False, changing nothing, when another queue started while the copy was looked up:
 * the later start wins. Like any Resume, a queue started ([Move.START]) for the play counter. Main thread.
 */
suspend fun PlayerCore.resumeIntoBook(queueId: String, library: Library?, books: BookStore, copyOf: suspend (String) -> Song?): Boolean {
    ready.first { it }
    val was = book.value.currentId
    val item = book.value.queue(queueId)?.takeIf { it.source.kind == SourceKind.OPENED }?.current?.song
    val copy = if (library != null && item != null) copyOf(item.path) else null
    if (book.value.currentId != was) return false
    switch(Move.START) { queues ->
        queues.resumeAsBook(queueId, library, books.state.value, { ref -> copy?.takeIf { ref == item } }, now()).also { started ->
            val part = playingBook(started.book.current, library)?.takeIf { started.book !== queues } ?: return@also
            if (item != null) {
                books.opened(part.book, queues.queue(queueId)!!.updatedAt)
            } else if (started.book.currentId != queueId) {
                // A queue of songs, its book playing instead: as a tap on the part it is left on.
                books.tapped(part, moved = true)
            }
        }
    }
    if (item != null) books.keepFor(book.value, library, now(), listenedTo = false)
    return true
}

/** The speed of the book playing, as `books.json` has it; null while music plays: the player's speed follows it (player/PlaybackExtras.kt). */
fun bookSpeeds(core: PlayerCore, library: StateFlow<LibraryState>, store: BookStore): Flow<Speed?> =
    combine(core.book, library, store.state) { queues, state, books ->
        playingBook(queues.current, (state as? LibraryState.Ready)?.library)?.let { books.speedOf(it.book) }
    }.distinctUntilChanged()

/**
 * Keeps the place of the book playing in `books.json` ([store]) from the player ([port]): every [BOOK_SAVE_EVERY_MS]
 * while it plays, at every pause, when a part plays to its end and the next starts, as the service stops, and when
 * music or another book takes over, where it was last seen (to the second); the book's last part played to its end
 * makes it finished. [playing] names the book and part playing now, null for music. A book started before its place could
 * be read is taken to it once it is ([goTo], [BookStore.goesBack]). A finished book stays so until it is heard again
 * ([listenedTo]); the person's own marks take the book playing to its start, paused when finished ([BookStore.marked]).
 * A part that starts after a song of the book's own queue, however that song went ([started]), gives way to the book's kept
 * place, unless the person picked the part, the kept place's part was taken out of the queue or, till the queue's end, the
 * queue has the parts in another order ([playedOut]). A part the player skipped to by itself, or came to after a song, is
 * kept only once it is heard ([unheard]), and the part it left is kept where it was last heard; the part after one taken
 * out of the queue is kept at the next save, heard or not, and at once when it follows a song that played to its end. A
 * folder marked as a book again, or no more, is followed as the [library] changes. A place the player went to inside a
 * part is the queue's too at once ([savePlace]). Main thread.
 */
class BookDriver(
    private val port: ExtrasPort,
    private val playing: () -> PlayingBook?,
    private val store: BookStore,
    private val goTo: (BookStart) -> Unit,
    private val savePlace: (uid: Long, positionMs: Long) -> Unit,
    private val started: () -> SongStart?,
    private val library: StateFlow<LibraryState>,
    private val clock: () -> Long,
) {
    private val sounding = MutableStateFlow(false)

    /** The book's part last seen playing, and where: at a song change the player is in the next song already. */
    private var current: PlayingBook? = null
    private var lastMs: Long = 0

    /** Where the book playing started ([BookStore.heard]). */
    private var from = BookPlace()

    /** Whether the book's own sound came since its place was last kept, also while its folder was marked "Not a book". */
    private var listenedTo = false

    /** Whether the player came to the part by itself, not from the end of the one before nor after a part taken out of the queue, and it was not heard since: its place never replaces the kept one ([keep]). Never set for music once the library and `books.json` are read. */
    private var unheard = false

    /** Whether the part playing started as music and its book was found later: left unheard, it replaces no kept place. */
    private var foundLate = false

    /** The song last told started. */
    private var told: Long? = null

    /** The queue whose song, no part of a book, was the last told started. */
    private var songIn: String? = null

    /** Whether the part playing came after a song, its book's place not read yet: it goes there once it is, unless heard for a while till then. */
    private var waiting = false

    /** The file the queue went on from untold, gone while KJB was closed: a song if it is no part `books.json` knows. */
    private var passed: String? = null

    /** The kept place the player last went to after a song, till the person picks one or hears it: a part there that cannot be played is not tried after each song. */
    private var returnedTo: BookPlace? = null

    /** The entry of the book whose part played to its end into a song, as that left it: till a mark, another place or the queue's end, a queue in another order than the book plays on after the song. */
    private var playedOut: BookEntry? = null

    /** Runs until cancelled. */
    suspend fun run(): Unit = coroutineScope {
        launch { store.state.collect { goBack() } }
        // At each new list (a book marked, "Not a book", a scan) the part the player stands in is looked up anew, also while paused.
        launch { library.drop(1).collect { look() } }
        launch {
            store.marked.collect { id ->
                if (playedOut?.id == id) playedOut = null
                playing()?.book?.takeIf { it.id == id }?.let {
                    pauseFinished(it)
                    toKept(it)
                }
            }
        }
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
     * when its part played to its end. A part that followed the one before by itself is kept at once, one the player
     * skipped to only once it is heard, the one before it where it was last heard, but the one after a part taken out of
     * the queue at the next save, or at once after a song played to its end. Music counts as heard once the library and
     * `books.json` are read. A jump in the book (Continue, a chapter) is kept at the next save, never at once, as the player
     * may not stand at its place yet. After a song of its own queue the book goes on from its kept place, or with the part
     * after the song, when the kept place's part was taken out of the queue, or the part before the song played to its end
     * and the queue has another order ([playedOut]).
     */
    fun songStarted(uid: Long, lap: Boolean, natural: Boolean) {
        val before = told
        val left = current
        val leftMs = lastMs
        val now = playing()
        val start = started()
        val entry = now?.let { store.state.value.entryOf(it.book) }
        val unread = !store.readable && entry == null
        passed = start?.from?.takeIf { songIn != start.queue?.id }
        val wentOn = left == null && start != null && !start.picked && (songIn == start.queue?.id || passed != null)
        val afterSong = now != null && wentOn && (passed == null || unread || entry != null && passed !in entry.parts)
        songIn = start?.queue?.id.takeIf { now == null }
        if (start?.picked == true) {
            returnedTo = null
            playedOut = null
        }
        told = uid
        waiting = false
        current = now
        lastMs = port.positionMs
        if (now != null) {
            if (left?.book?.id != now.book.id) from = if (afterSong) BookPlace() else BookPlace(now.partIndex, lastMs)
            store.heard(now.book, from)
        }
        if (left != null && (left.book.id != now?.book?.id && (natural || listenedTo || !foundLate) || (!natural && listenedTo && store.readable))) {
            leave(left, leftMs, natural)
            if (natural) playedOut = store.state.value.entryOf(left.book)
        }
        val kept = now?.let { store.state.value.placeOf(it.book).partIndex } ?: 0
        // Asked of the queue, as the player still holds a part taken out of it here.
        val queued = start?.queue?.items.orEmpty()
        val keptOut = afterSong && queued.none { it.song.path == now.book.parts[kept].path }
        // A part before the song is where the player waits when the queue's last song was taken out, which is still loaded here.
        val playsOn = keptOut || afterSong && playedOut?.let { it.place == entry?.place && it.finished == entry.finished } == true &&
            port.loaded.indexOf(before) < port.index && kept != now.partIndex
        // The part the book was in was taken out, just now or before the song: the book is at this one after it.
        val takenOut = keptOut && now.partIndex > kept ||
            !natural && left != null && left.book.id == now?.book?.id && queued.none { it.uid == before }
        unheard = (now != null || library.value !is LibraryState.Ready || !store.readable) && !takenOut &&
            (wentOn || left != null && start?.picked != true && !(natural && left.book.id == now?.book?.id))
        if (unheard || now == null || left?.book?.id != now.book.id) listenedTo = false
        foundLate = false
        if (afterSong && !playsOn && returnedTo != store.state.value.placeOf(now.book)) {
            waiting = unread
            if (unread) return
            pauseFinished(now.book)
            if (atKept(now)) return
            toKept(now.book)
            returnedTo = store.state.value.placeOf(now.book)
        } else if (natural && !lap) {
            keep()
        }
    }

    fun playingChanged(playing: Boolean) {
        look()
        sounding.value = playing
        if (!playing) keep()
    }

    /** The player went to [toMs] inside the part playing (a chapter, 30 s, a mark followed): kept at once, so nothing after it loses it. */
    fun seeked(toMs: Long) {
        val now = seen() ?: return
        // Told late: the player went on from there already.
        if (abs(toMs - port.positionMs) > OWN_SEEK_MS) return
        current = now
        if (abs(toMs - lastMs) > OWN_SEEK_MS) {
            store.chose(now.book)
            waiting = false
            unheard = false
        }
        lastMs = toMs
        port.loaded.getOrNull(port.index)?.let { savePlace(it, port.positionMs) }
        keep(now.book, BookPlace(now.partIndex, toMs))
    }

    /** The queue played to its end with Repeat off: the book is finished when its own part was the last to play. The parts' other order no longer counts ([playedOut]). */
    fun ended() {
        // An emptied player ends too.
        if (port.loaded.isEmpty()) return
        playedOut = null
        finished((current ?: return).book)
    }

    /** The service stops. */
    fun stopped() = keep()

    private fun keep() {
        val now = seen()?.takeIf { !store.goesBack(it.book) } ?: return
        keep(now.book, BookPlace(now.partIndex, port.positionMs))
    }

    private fun keep(book: Book, at: BookPlace) {
        if (unheard) return
        store.keep(book, at, clock(), listenedTo)
        if (listenedTo) waiting = false
        listenedTo = false
    }

    /** The player pauses when [book], the one playing, is finished; false when it is not. */
    private fun pauseFinished(book: Book): Boolean {
        if (store.state.value.entryOf(book)?.finished != true) return false
        // What sounded up to the pause, a moment after the mark, is no new listen.
        listenedTo = false
        sounding.value = false
        port.setPlayWhenReady(false)
        return true
    }

    /** Notes the part playing and where, and that it was heard once it moved on while it sounded: also as music, which may be marked as a book again. */
    private fun look() {
        val now = seen()
        val asMusic = playing() == null && told == port.loaded.getOrNull(port.index) && library.value is LibraryState.Ready && store.readable
        if (now == null && !asMusic) return
        if (sounding.value && port.positionMs > lastMs) {
            listenedTo = true
            unheard = false
            if (now != null) returnedTo = null
        }
        lastMs = port.positionMs
        if (now == null) return
        if (current == null) {
            from = BookPlace(now.partIndex, lastMs)
            foundLate = true
        }
        current = now
        store.heard(now.book, from)
    }

    /**
     * The player goes to the kept place of the book playing, read only after it started: a book started before, and one
     * [waiting] after a song, which is paused when finished. False when it stays.
     */
    private fun goBack(): Boolean {
        val now = playing()?.takeIf { store.readable } ?: return false
        val waited = waiting && store.state.value.entryOf(now.book)?.parts.orEmpty().none { it == passed }
        waiting = false
        if (!waited && !store.goesBack(now.book)) return false
        store.chose(now.book)
        val paused = waited && pauseFinished(now.book)
        // The part that came after the song may be the kept place itself: it plays on.
        if (!paused && (atKept(now) || waited && store.state.value.placeOf(now.book) == BookPlace(now.partIndex, 0))) return false
        toKept(now.book)
        returnedTo = store.state.value.placeOf(now.book)
        return true
    }

    /** Whether the player, in the part [now], stands at its book's kept place. */
    private fun atKept(now: PlayingBook): Boolean =
        store.state.value.placeOf(now.book).let { it.partIndex == now.partIndex && abs(it.positionMs - port.positionMs) <= OWN_SEEK_MS }

    /** The player goes to [book]'s kept place, which is no choice of the person's ([seeked]). */
    private fun toKept(book: Book) {
        val kept = store.state.value.placeOf(book)
        current = PlayingBook(book, kept.partIndex)
        lastMs = kept.positionMs
        waiting = false
        goTo(BookStart(book, kept))
    }

    /**
     * The book's part playing, unless the player is in another one it has not said it started yet: by its file, as the
     * library may number the parts anew, or by its number, as the file may be renamed.
     */
    private fun seen(): PlayingBook? {
        val now = playing() ?: return null
        val was = current ?: return now.takeIf { told == null || told == port.loaded.getOrNull(port.index) }
        return now.takeIf { was.book.parts[was.partIndex].path == now.book.parts[now.partIndex].path || was.book.id == now.book.id && was.partIndex == now.partIndex }
    }

    /** The player left [left]'s book at [atMs] of its part, or ([natural]) at the end of it: the next part, or finished. */
    private fun leave(left: PlayingBook, atMs: Long, natural: Boolean) {
        val book = left.book
        if (store.goesBack(book)) return
        if (natural && left.partIndex == book.parts.lastIndex) return finished(book)
        keep(book, if (natural) BookPlace(left.partIndex + 1, 0) else BookPlace(left.partIndex, atMs))
    }

    /** [book] was heard to its end: also when its place is read only later, it goes on from its start. */
    private fun finished(book: Book) {
        listenedTo = false
        store.chose(book)
        store.change { it.finished(book, clock()) }
    }

    private companion object {
        /** How often the place is noted while a book plays. */
        const val LOOK_EVERY_MS: Long = 1_000

        /** A seek this near is the player's own (back where it stood, the start of a part just begun), or changes nothing. */
        const val OWN_SEEK_MS: Long = 3_000
    }
}

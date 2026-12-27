package app.lyrify.books

import app.lyrify.data.ReadAgain
import app.lyrify.library.Song
import app.lyrify.player.FROM_THE_START_MS
import app.lyrify.player.Speed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One book as `books.json` keeps it. [title], [author] and [parts] (the part paths) are as the book last had them, for a
 * backup and for a book whose files moved. The place is part [place] at its position, the part known by its path
 * ([partPath]) first. [speed] is the book's own (null: 1×, a new book never takes the music's speed). [chapters] are a
 * single file's as read, kept while [chaptersStamp] (the reader's version, its size and change time) holds, and
 * [chaptersLeftOut] how many more it has past [BookState.MAX_CHAPTERS].
 */
data class BookEntry(
    val id: String,
    val title: String,
    val author: String? = null,
    val parts: List<String> = emptyList(),
    val place: BookPlace = BookPlace(),
    val partPath: String? = null,
    val speed: Speed? = null,
    val lastPlayedAt: Long? = null,
    val finished: Boolean = false,
    val chapters: List<Chapter>? = null,
    val chaptersStamp: String? = null,
    val chaptersLeftOut: Int = 0,
)

/** Everything `books.json` holds: the books by [BookEntry.id] and the user's [marks]. */
data class BookState(val books: Map<String, BookEntry> = emptyMap(), val marks: BookMarks = BookMarks()) {
    /**
     * [book]'s entry: the one played last of those under its id, its id before PF10 ([oldFolderBookId]), and its files'
     * paths (the id a lone file had before its folder and album named it), so an older one never wins over a newer place,
     * speed or finished; they all go to its id at the book's next change. A single file's chapters only while they are
     * that file's, as another file of its folder and album may stand in it now.
     */
    fun entryOf(book: Book): BookEntry? {
        val entry = newestOf(keysOf(book.id, book.parts.map { it.path })) ?: return null
        val own = book.kind != BookKind.SINGLE || entry.parts == book.parts.map { it.path }
        return if (own) entry else entry.copy(chapters = null, chaptersStamp = null, chaptersLeftOut = 0)
    }

    private fun newestOf(keys: List<String>): BookEntry? = keys.mapNotNull(books::get).maxByOrNull { it.lastPlayedAt ?: Long.MIN_VALUE }

    /**
     * Where `books.json` may keep the book [id] of the files at [paths]: its id first (the one kept when none played
     * later), its id before PF10 when that entry holds one of its files (another folder's book could have had that id
     * too), then its files' paths.
     */
    private fun keysOf(id: String, paths: List<String>): List<String> {
        val files = paths.toHashSet()
        val old = oldFolderBookId(id)?.takeIf { key -> books[key]?.parts?.any(files::contains) == true }
        return (listOfNotNull(id, old) + paths).distinct()
    }

    /**
     * Where [book] stands: its kept part found by path, else by number within the parts; its start when never played.
     * When its kept part is gone from the book (hidden, deleted), the start of the first part not yet passed; that part new
     * to the book is the kept one renamed, at the same second. The book's end when no part is left after it.
     */
    fun placeOf(book: Book): BookPlace {
        val entry = entryOf(book) ?: return BookPlace()
        val byPath = entry.partPath?.let { path -> book.parts.indexOfFirst { it.path == path } } ?: -1
        val kept = entry.partPath?.let(entry.parts::indexOf) ?: -1
        return when {
            byPath >= 0 -> entry.place.copy(partIndex = byPath)
            kept >= 0 -> {
                val passed = entry.parts.subList(0, kept + 1).toHashSet()
                val next = book.parts.indexOfFirst { it.path !in passed }
                when {
                    next < 0 -> BookPlace(book.parts.lastIndex, book.parts.last().durationMs.coerceAtLeast(0))
                    book.parts[next].path in entry.parts -> BookPlace(next, 0)
                    else -> entry.place.copy(partIndex = next)
                }
            }
            entry.place.partIndex in book.parts.indices -> entry.place
            else -> BookPlace(book.parts.lastIndex, 0)
        }
    }

    /** [book]'s own speed; 1× for a book without one. */
    fun speedOf(book: Book): Speed = entryOf(book)?.speed ?: Speed()

    /** [book] at [place] [now]: kept as last played; finished no more once it is past the start. */
    fun withPlace(book: Book, place: BookPlace, now: Long): BookState {
        val index = place.partIndex.coerceIn(0, book.parts.lastIndex)
        val at = BookPlace(index, place.positionMs.coerceAtLeast(0))
        return change(book) { entry ->
            entry.copy(place = at, partPath = book.parts[index].path, lastPlayedAt = now, finished = entry.finished && at == BookPlace())
        }
    }

    /** [book] at [place] [now], none of it heard since its place was last kept: a finished book stays as it is. */
    fun withPlaceUnheard(book: Book, place: BookPlace, now: Long): BookState =
        if (entryOf(book)?.finished == true) this else withPlace(book, place, now)

    /** [book] played to its end [now]: finished, its place back at the start. */
    fun finished(book: Book, now: Long): BookState =
        change(book) { it.copy(place = BookPlace(), partPath = null, lastPlayedAt = now, finished = true) }

    /** "Start over": at the start, not finished. */
    fun startOver(book: Book): BookState = change(book) { it.copy(place = BookPlace(), partPath = null, finished = false) }

    /** "Mark finished" on the card: finished, at the start. */
    fun markFinished(book: Book): BookState = change(book) { it.copy(place = BookPlace(), partPath = null, finished = true) }

    fun withSpeed(book: Book, speed: Speed): BookState = change(book) { it.copy(speed = speed.normalised()) }

    /**
     * The chapters read from [book]'s single file while it is [stamp] ([chaptersStamp]): those past [MAX_CHAPTERS] only
     * counted, with the [leftOut] its reader never read; a count past [MAX_CHAPTERS_LEFT_OUT] none.
     */
    fun withChapters(book: Book, stamp: String, chapters: List<Chapter>, leftOut: Int = 0): BookState =
        change(book) { it.copy(chapters = capped(chapters), chaptersStamp = stamp, chaptersLeftOut = cappedLeftOut(leftOut + (chapters.size - MAX_CHAPTERS).coerceAtLeast(0))) }

    /** "Mark as book" ([on]) or "Not a book" on the songs at [paths]: their own marks. */
    fun markSongs(paths: Collection<String>, on: Boolean): BookState = copy(
        marks = if (on) {
            marks.copy(songs = marks.songs + paths, notSongs = marks.notSongs - paths.toSet())
        } else {
            marks.copy(songs = marks.songs - paths.toSet(), notSongs = marks.notSongs + paths)
        },
    )

    /**
     * "Mark as book" ([on]) or "Not a book" on [folder] ([folderKey]): the folder's mark, and the marks of its own songs
     * ([ownPaths]) the other way dropped, so the folder's answer holds for each of them.
     */
    fun markFolder(folder: String, ownPaths: Collection<String>, on: Boolean): BookState {
        val own = ownPaths.toSet()
        return copy(
            marks = if (on) {
                marks.copy(folders = marks.folders + folder, notFolders = marks.notFolders - folder, notSongs = marks.notSongs - own)
            } else {
                marks.copy(folders = marks.folders - folder, notFolders = marks.notFolders + folder, songs = marks.songs - own)
            },
        )
    }

    /** "Not a book" on [book]: its file, or its folder for a folder book. */
    fun notABook(book: Book): BookState = when (book.kind) {
        BookKind.SINGLE -> markSongs(book.parts.map { it.path }, on = false)
        BookKind.FOLDER -> markFolder(book.folder, book.parts.map { it.path }, on = false)
    }

    /** The song menu's book row on [song]: "Not a book" on its [book] when it is a part of one, else "Mark as book". */
    fun toggled(song: Song, book: Book?): BookState = if (book != null) notABook(book) else markSongs(listOf(song.path), on = true)

    /** The folder menu's book row on [folder] and its own songs ([ownPaths]): "Not a book" when it [holdsBook], else "Mark as book". */
    fun toggledFolder(folder: String, ownPaths: Collection<String>, holdsBook: Boolean): BookState = markFolder(folder, ownPaths, on = !holdsBook)

    /**
     * [book]'s entry changed (made when new, with its title, author and parts as they are now), within the caps, under its
     * id alone, the others it was kept under ([keysOf]) gone. Its place is kept as it reads now ([placeOf]), as the parts
     * it was found by are written over.
     */
    private fun change(book: Book, change: (BookEntry) -> BookEntry): BookState {
        val now = BookEntry(book.id, book.title.take(MAX_TITLE), book.author?.take(MAX_TITLE), book.parts.take(MAX_PARTS).map { it.path })
        val kept = entryOf(book)
        val place = placeOf(book)
        val entry = change(kept?.copy(id = book.id, title = now.title, author = now.author, parts = now.parts, place = place, partPath = kept.partPath?.let { book.parts[place.partIndex].path }) ?: now)
        return copy(books = keepNewest(books - keysOf(book.id, book.parts.map { it.path }).toSet() + (book.id to entry)))
    }

    /**
     * What was played, set and marked while `books.json` could not be read, over what it [kept] ([BookStore]). A book's
     * kept place stays, as one started meanwhile began at its start for want of it; not for one [chosen] meanwhile, by id (the
     * person went to a place in it, a restart brought its queue's own, a list's tap or an opened file began it elsewhere),
     * one finished meanwhile, or one kept at its start. A book kept finished stays so, unless [listened] to meanwhile, by id.
     * The rest set meanwhile wins.
     */
    fun over(kept: BookState, chosen: Set<String>, listened: Set<String>): BookState = BookState(
        keepNewest(
            books.values.fold(kept.books) { all, now ->
                val keys = kept.keysOf(now.id, now.parts)
                val was = kept.newestOf(keys) ?: return@fold all + (now.id to now)
                val placed = if (now.finished || now.lastPlayedAt != null && (now.id in listened || !was.finished) && (now.id in chosen || was.place == BookPlace())) now else was
                all - keys.toSet() + (now.id to placed.copy(
                    id = now.id,
                    speed = now.speed ?: was.speed,
                    lastPlayedAt = if (was.finished && !now.finished && now.id !in listened) was.lastPlayedAt else now.lastPlayedAt ?: was.lastPlayedAt,
                    chapters = now.chapters ?: was.chapters,
                    chaptersStamp = now.chaptersStamp ?: was.chaptersStamp,
                    chaptersLeftOut = (if (now.chapters != null) now else was).chaptersLeftOut,
                ))
            },
        ),
        marks.over(kept.marks),
    )

    companion object {
        const val MAX_BOOKS: Int = 200
        const val MAX_CHAPTERS: Int = 2_000

        /** Chapters past [MAX_CHAPTERS] a book may say it leaves out: a count past this comes from a broken table, not a book. */
        const val MAX_CHAPTERS_LEFT_OUT: Int = 100_000

        const val MAX_PARTS: Int = 500
        const val MAX_TITLE: Int = 200

        /** Each list of marks ("Mark as book" and "Not a book", on songs and on folders), as a backup is read. */
        const val MAX_MARKS: Int = 2_000

        /** At most [MAX_BOOKS], those played longest ago (never played first) going first. */
        fun keepNewest(books: Map<String, BookEntry>): Map<String, BookEntry> =
            if (books.size <= MAX_BOOKS) books else books.values.sortedByDescending { it.lastPlayedAt ?: Long.MIN_VALUE }.take(MAX_BOOKS).associateBy { it.id }

        /** In time order ([chapterAt] searches them so), at most [MAX_CHAPTERS], each title at most [MAX_TITLE] long. */
        fun capped(chapters: List<Chapter>): List<Chapter> = chapters.sortedBy { it.startMs }.take(MAX_CHAPTERS).map { it.copy(title = it.title?.take(MAX_TITLE)) }

        /** How many chapters a book left out, as it is kept: past [MAX_CHAPTERS_LEFT_OUT] none. */
        fun cappedLeftOut(count: Int): Int = count.takeIf { it in 0..MAX_CHAPTERS_LEFT_OUT } ?: 0
    }
}

/** Where the books are kept: `books.json` in the app (`BookFiles`), memory in tests. */
interface BookStorage {
    suspend fun load(): BookState

    /** False when it was not written. */
    suspend fun save(state: BookState): Boolean
}

/**
 * The books of the whole app, one per process (`BooksGraph.store`): the [state] kept in `books.json`, read at the start
 * ([ready]), and again by itself till it can be ([readable]); every change is stored. The screens and the player's service
 * change it. Main thread.
 */
class BookStore(private val storage: BookStorage, private val scope: CoroutineScope, private val log: (String) -> Unit = {}) {
    private val _state = MutableStateFlow(BookState())
    val state: StateFlow<BookState> = _state.asStateFlow()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    /**
     * Whether `books.json` was read: false while it could not be, and then nothing is written over it, so a backup leaves
     * the books out and a restore of them fails.
     */
    var readable: Boolean = false
        private set

    /** The user's marks, from the moment `books.json` is read: the library groups by them ([app.lyrify.library.LibraryRepository]). */
    val marks: Flow<BookMarks> = combine(_ready, _state) { ready, state -> state.marks.takeIf { ready } }.filterNotNull().distinctUntilChanged()

    /** One write at a time, each of the state as it is then: an older one never lands after a newer one. */
    private val writing = Mutex()

    /** The books that stay where they are, whatever place is read later ([chose], [heard]), by id, with what was [kept] here then. */
    private val chosen = HashMap<String, Triple<BookPlace, Long?, Boolean>>()

    /** By the kept places, once read: whether a book tapped or opened before that stays where it is ([tapped], [opened]), by id. */
    private val stays = HashMap<String, (BookState) -> Boolean>()

    /** The books heard before their places could be read ([heard]), by id. */
    private val unplaced = HashMap<String, Book>()

    /** The books heard or started over ([keep], [startOver]), by id: a Finished read only later is from before that. */
    private val listened = HashSet<String>()

    /** The person's own marks the player has not followed yet ([takeMark]), by id: Mark finished (true), or Start over. */
    private val unfollowed = HashMap<String, Boolean>()

    private val _marked = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Tells that the person marked a book, never that a restore did: the player follows it ([BookDriver]). */
    val marked: SharedFlow<Unit> = _marked.asSharedFlow()

    init {
        scope.launch {
            val kept = try {
                ReadAgain().reading<BookState?>(flow { emit(storage.load()) }) { e ->
                    notRead(e)
                    null
                }.filterNotNull().first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch notRead(e)
            }
            val staying = chosen.keys + stays.filterValues { it(kept) }.keys
            val before = _state.value
            val now = before.over(kept, staying, listened)
            unplaced.values.removeAll { it.id in staying || now.placeOf(it).let { place -> place == before.placeOf(it) || place == BookPlace() } }
            readable = true
            _state.value = now
            // Listening before the changes that waited for the read come in.
            launch(start = CoroutineStart.UNDISPATCHED) { _state.dropWhile { it == kept }.collect { writing.withLock { storage.save(_state.value) } } }
            _ready.value = true
        }
    }

    /**
     * [book] plays, [from] where it started: while `books.json` could not be read, its start may be for want of its place.
     * Anywhere else is the queue's own place, as a restart brings it, newer than the kept one: it stays, as a song's does.
     */
    fun heard(book: Book, from: BookPlace) {
        if (!_ready.value || readable || book.id in chosen || book.id in unplaced) return
        if (book.id in stays || from.partIndex == 0 && from.positionMs < FROM_THE_START_MS) unplaced[book.id] = book else chose(book)
    }

    /**
     * The person went to a place in [book] (a seek, a bookmark, Start over, a part's start by Next, Previous, its chapter or
     * the book's own queue), or finished it (heard to its end, Mark finished): the kept place does not take it from there.
     */
    fun chose(book: Book) {
        started(book)
        if (book.id !in chosen) chosen[book.id] = kept(book)
        unplaced -= book.id
    }

    /** The person started [book], or went to a place in it: a mark from before takes it nowhere. */
    fun started(book: Book) {
        unfollowed -= book.id
    }

    /** The person's mark on [book] for the player to follow, once: finished (true) or started over; null for none. */
    fun takeMark(book: Book): Boolean? = unfollowed.remove(book.id)

    /** A player starts: marks from before it are in the kept places. */
    fun forgetMarks() = unfollowed.clear()

    /** The person's "Start over" on [book], in the player too ([marked]). */
    fun startOver(book: Book) {
        chose(book)
        listened += book.id
        change { it.startOver(book) }
        unfollowed[book.id] = false
        _marked.tryEmit(Unit)
    }

    /** The person's "Mark finished" on [book], in the player too, which pauses at its start ([marked]). */
    fun markFinished(book: Book) {
        chose(book)
        change { it.markFinished(book) }
        unfollowed[book.id] = true
        _marked.tryEmit(Unit)
    }

    /** The player's [place] in [book], kept [now]: [listenedTo] when the book's own sound came since the last one. */
    fun keep(book: Book, place: BookPlace, now: Long, listenedTo: Boolean) {
        if (listenedTo) listened += book.id
        change { if (listenedTo) it.withPlace(book, place, now) else it.withPlaceUnheard(book, place, now) }
    }

    /**
     * The person tapped a [part] in a list: it plays from its start, or, the kept place in it, from there ([bookStart]),
     * also when that place is read only later. When the part played already it plays on (not [moved]), so the tap counts
     * only for a book started for want of its place: one that stays where it is, or was not heard yet, is left so.
     */
    fun tapped(part: PlayingBook, moved: Boolean) {
        if (moved || part.book.id in unplaced) startedAnew(part.book) { it.placeOf(part.book).partIndex != part.partIndex }
    }

    /**
     * An "Opened file" queue, last played at [playedAt], goes on as [book]: where it was heard last ([openedAsBook]), also
     * when the kept place is read only later.
     */
    fun opened(book: Book, playedAt: Long) {
        val newer = { state: BookState -> (state.entryOf(book)?.lastPlayedAt ?: Long.MIN_VALUE) < playedAt }
        if (newer(_state.value)) startedAnew(book, newer)
    }

    private fun startedAnew(book: Book, staying: (BookState) -> Boolean) {
        started(book)
        if (readable) return chose(book)
        // The last start counts, but once a chosen place was kept, that is the book's: the start went by it.
        if (chosen[book.id] == kept(book)) chosen -= book.id
        stays[book.id] = staying
    }

    private fun kept(book: Book): Triple<BookPlace, Long?, Boolean> =
        _state.value.entryOf(book).let { Triple(_state.value.placeOf(book), it?.lastPlayedAt, it?.finished == true) }

    /**
     * Whether [book] was started before its place could be read, and is to go on from the kept one now: till the player
     * went there ([chose]), where it stands is no place to keep.
     */
    fun goesBack(book: Book): Boolean = readable && book.id in unplaced

    /** Read as no books, so the library still loads; the file is left as it is, nothing written over it. */
    private fun notRead(e: Exception) {
        log("books not read: ${e::class.simpleName}")
        _ready.value = true
    }

    /**
     * The state written now, not after the change as usual: a restore waits for it, and only once it is in the file does
     * the store's started-over note go (backup/). False when it was not written.
     */
    suspend fun writeNow(): Boolean = writing.withLock { storage.save(_state.value) }

    /**
     * [change] for a restore, worked out on [work] (off the main thread: a merge walks every book) from the state as it is,
     * and put in unless the state changed meanwhile, when it is worked out again; after [tries] such changes, here.
     * Written at once ([writeNow]). False when `books.json` could not be read (nothing is written over it), or when it was
     * not written: then it is taken back, so a later write never stores what the restore reported not restored.
     */
    suspend fun changeNow(tries: Int, work: CoroutineDispatcher = Dispatchers.Default, change: (BookState) -> BookState): Boolean {
        _ready.first { it }
        if (!readable) return false
        var attempt = 0
        while (true) {
            val before = _state.value
            val after = if (++attempt > tries) change(before) else withContext(work) { change(before) }
            if (_state.value !== before) continue
            _state.value = after
            if (writeNow()) return true
            if (_state.value === after) _state.value = before
            return false
        }
    }

    /** [change] applied to the state; before it is read, once it is. */
    fun change(change: (BookState) -> BookState) {
        if (_ready.value) {
            _state.value = change(_state.value)
        } else {
            scope.launch {
                _ready.first { it }
                _state.value = change(_state.value)
            }
        }
    }
}

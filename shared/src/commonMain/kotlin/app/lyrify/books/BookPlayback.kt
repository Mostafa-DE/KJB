@file:kotlin.jvm.JvmName("BookPlaybackShared")

package app.lyrify.books

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.Move
import app.lyrify.player.PlayerCore
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SkipAmounts
import app.lyrify.player.SleepTimer
import app.lyrify.player.SourceKind
import app.lyrify.player.Switched
import app.lyrify.player.skipAmounts
import app.lyrify.settings.PlaybackSettings
import kotlinx.coroutines.flow.first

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
 * else the book's place. Null when nothing changes: another queue, music, an unmatched copy, the library not read.
 */
fun QueueBook.openedAsBook(library: Library?, state: BookState, copyOf: (SongRef) -> Song?, now: Long): Switched? =
    current?.let { openedAsBook(it, library, state, copyOf, now) }

/** [openedAsBook] for [queue], playing or not: the book's queue plays, [queue] kept as it was (in Recent when it was left). */
private fun QueueBook.openedAsBook(queue: Queue, library: Library?, state: BookState, copyOf: (SongRef) -> Song?, now: Long): Switched? {
    if (queue.source.kind != SourceKind.OPENED) return null
    val ref = queue.current?.song ?: return null
    val path = ref.path.takeIf { library?.bookOf(it) != null } ?: copyOf(ref)?.path ?: return null
    val book = library?.bookOf(path) ?: return null
    val heardHere = (state.entryOf(book)?.lastPlayedAt ?: Long.MIN_VALUE) < queue.updatedAt
    val place = if (heardHere) BookPlace(book.parts.indexOfFirst { it.path == path }, queue.positionMs) else state.placeOf(book)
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
 * `books.json` with the place of the book [queues] play now kept as its own, at [now]: what an "Opened file" queue that
 * became the book ([openedAsBook]) brings, so the Books tab's Continue and the next start go on from there. Unchanged
 * for music, or before the library is read.
 */
fun BookState.keptFor(queues: QueueBook, library: Library?, now: Long): BookState {
    val queue = queues.current ?: return this
    val playing = playingBook(queue, library) ?: return this
    return withPlace(playing.book, BookPlace(playing.partIndex, queue.positionMs), now)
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

/** "End of chapter" in a single file of [chapters] at [positionMs]: stop at the end of the chapter playing; null without chapters. */
fun sleepToChapterEnd(chapters: List<Chapter>, positionMs: Long): SleepTimer.ByChapter? {
    if (chapters.isEmpty()) return null
    val at = chapterAt(chapters, positionMs).coerceAtLeast(0)
    return SleepTimer.ByChapter(chapters[at].endMs, chapters.map { it.endMs })
}

/**
 * Whether a play of the file at [path] is a book's, for the play counter (`BookPlayFilter`): a book's part as the lyrics
 * judge it ([isBookPart]: by [library] once it is read, else by what the path says), or, while the library is read, any
 * song of a book's [queue], as [playsAsBook] decides then: a book resumed in its queue on a cold start is no music play.
 */
fun playIsBook(path: String, queue: Queue?, library: Library?): Boolean = isBookPart(path, library) || library == null && inBook(queue)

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
    if (item != null) books.change { it.keptFor(book.value, library, now()) }
    return true
}

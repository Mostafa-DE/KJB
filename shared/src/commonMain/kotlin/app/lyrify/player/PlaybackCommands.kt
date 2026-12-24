@file:kotlin.jvm.JvmName("PlaybackCommandsShared")

package app.lyrify.player

import app.lyrify.library.SongRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * What a list in the app is, as the source of a queue; OPENED: files another app opened in KJB (player/OpenedFiles.kt).
 * A [BOOK] queue (its key the book's id) plays in book mode (books/). [SUGGESTIONS]: a list KJB suggested (For you, More
 * like this; suggestions/), its [QueueSource.name] the page's title. [HUDDLE]: a card a friend sent (huddle/), its key the
 * card's id and its name the friend's, as you see it ("From Wren"). [CAMP]: a Camp a member listens along to (huddle/Camp.kt,
 * spec 2.7), its key the Camp's id and its name the host's.
 */
enum class SourceKind { SONGS, ALBUM, ARTIST, FOLDER, GENRE, PLAYLIST, FAVOURITES, MOST_PLAYED, RECENTLY_PLAYED, RECENTLY_ADDED, SEARCH, PICKED, OPENED, BOOK, SUGGESTIONS, HUDDLE, NOT_PLAYED, CAMP }

/**
 * The place in the app a queue was made from. [kind] and [key] tell one place from another ([Queue.from]: a book's own
 * queue, the car's lists as the app's). [name] is shown after the kind ("Album · Harbour Glass").
 */
@Serializable
data class QueueSource(val kind: SourceKind, val key: String, val name: String)

/** The Songs tab, whatever its sort and filter: one place (a new order is a new list there). The car's Songs is its own. */
val SongsTabSource: QueueSource = QueueSource(SourceKind.SONGS, "songs", "")

/** Keep this mood started on a song of a list (KJB 4.2), [name] ("Keep this mood"): one place. */
fun moodSource(name: String): QueueSource = QueueSource(SourceKind.PICKED, "mood", name)

/** Songs picked by hand (a selection's Play, Play next or Add to queue without a queue), [name] ("3 songs"): one place. */
fun pickedSource(name: String): QueueSource = QueueSource(SourceKind.PICKED, "picked", name)

/** Takes one change to a queue back: the toast's Undo. */
fun interface Undo {
    fun undo()
}

/**
 * A queue, as the Add to sheet and the Playlists tab's Queues row show it ([QueueBook.listed]). [id] never changes; [camp]
 * is the Camp's id for a Camp's queue.
 */
data class QueueTarget(val id: String, val name: String, val songs: Int, val playing: Boolean, val camp: String? = null)

/** Songs added to a queue that is not playing: [added] of them, [already] skipped because the queue holds them. */
data class QueueAdded(val added: Int, val already: Int, val undo: Undo?)

/**
 * What lists, sheets, search and the widget ask of KJB's own player: OwnPlayerPort in shared-ui, whose sound is each
 * phone's own; [NoPlayback] where there is none. Called on the main thread; never blocks.
 */
interface PlaybackCommands {
    /** Every queue as the screens list them ([QueueBook.listed]): the Add to sheet's Queues and the Queues row. */
    val queues: StateFlow<List<QueueTarget>>

    /**
     * A tap on the song at [start] in [songs]: a new queue from [source] starting there, every time (an album's wrapped
     * round from the song: [QueueBook.play]), the old one kept in Recent with its place (a saved one stays in Saved, at its
     * place). A book's file plays its book's own queue instead (books/BookPlayback.kt, asBook).
     */
    fun play(songs: List<SongRef>, start: Int, source: QueueSource)

    /** A list header's Shuffle: a new queue from [source], shuffled. */
    fun shuffle(songs: List<SongRef>, source: QueueSource)

    /** Play next: [songs] go right after the current song and any earlier Play next songs. Null when nothing changed. */
    fun playNext(songs: List<SongRef>): Undo?

    /** Add to queue: [songs] go to the end of the queue playing now. Null when nothing changed. */
    fun addToQueue(songs: List<SongRef>): Undo?

    /**
     * Add to a named queue (the Add to sheet's Queues): [songs] go to the end of queue [id], each once, those it holds
     * skipped. Playback is never touched. Null when there is no such queue.
     */
    fun addToQueue(id: String, songs: List<SongRef>): QueueAdded?

    /** "New queue": a kept queue named [name] of [songs] (each once), made from [source]; nothing starts playing. */
    fun newQueue(name: String, songs: List<SongRef>, source: QueueSource?): Undo?

    /** Keep this mood on [song] of a list: it plays in a queue of its own from [source] ([moodSource]), songs like it after it. */
    fun keepMood(song: SongRef, source: QueueSource)
}

/** Until milestone P1: nothing plays, and nothing changes. */
object NoPlayback : PlaybackCommands {
    override val queues: StateFlow<List<QueueTarget>> = MutableStateFlow(emptyList())

    override fun play(songs: List<SongRef>, start: Int, source: QueueSource) = Unit

    override fun shuffle(songs: List<SongRef>, source: QueueSource) = Unit

    override fun playNext(songs: List<SongRef>): Undo? = null

    override fun addToQueue(songs: List<SongRef>): Undo? = null

    override fun addToQueue(id: String, songs: List<SongRef>): QueueAdded? = null

    override fun newQueue(name: String, songs: List<SongRef>, source: QueueSource?): Undo? = null

    override fun keepMood(song: SongRef, source: QueueSource) = Unit
}

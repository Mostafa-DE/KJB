@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import app.lyrify.books.BookNow
import app.lyrify.books.BookStore
import app.lyrify.books.asBook
import app.lyrify.books.resumeIntoBook
import app.lyrify.books.toBookmark
import app.lyrify.books.toChapter
import app.lyrify.huddle.CampView
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistStore
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.CampPicked
import app.lyrify.player.Move
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueAdded
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueTarget
import app.lyrify.player.Repeat
import app.lyrify.player.ShuffleStep
import app.lyrify.player.SourceKind
import app.lyrify.player.Switched
import app.lyrify.player.Transport
import app.lyrify.player.Undo
import app.lyrify.player.campCopy
import app.lyrify.player.onLiveCamp
import app.lyrify.player.pickedSource
import app.lyrify.player.playerUi
import app.lyrify.player.seekTarget
import app.lyrify.player.toSpot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * KJB's own player as the screens use it, but for what plays the sound (on Android, PlayerConnection): queue changes
 * straight into the model ([PlayerCore]), which the player applies; a book's file started from a list or a queue plays
 * its book ([asBook], by the library [read] and [bookStore], `books.json`). Main thread only.
 */
@HiddenFromObjC
abstract class OwnPlayerPort(
    private val core: PlayerCore,
    private val read: StateFlow<LibraryState>,
    private val scope: CoroutineScope,
    /** `books.json`: where a book started from a list or a queue plays from, and an Opened file queue's place kept. */
    private val bookStore: BookStore,
    /** This phone's Camp now. */
    private val camp: () -> CampView,
    final override val liveCamp: StateFlow<String?>,
    /** The tags of songs the library lacks, by path: files another app opened, and songs arriving. */
    opened: Flow<Map<String, Song>>,
    /** Every queue's name by its id, as every list shows it. */
    names: suspend (QueueBook) -> Map<String, String>,
    /** The time now, on the clock [Transport.at] is written on. */
    private val ticks: () -> Long,
    /** Whether this phone suggests songs: without, Shuffle has no Smart shuffle, and a queue kept with it on turns to plain Shuffle once it is the one playing. */
    private val suggests: Boolean,
) : PlayerUiPort {
    /** What the player says, while the screens are connected to it. */
    protected val transport: MutableStateFlow<Transport> = MutableStateFlow(Transport())

    /** A Resume waiting on a cache copy's lookup. */
    private var resuming: Job? = null

    final override val library: StateFlow<Library?> = read.map { (it as? LibraryState.Ready)?.library }.stateIn(scope, SharingStarted.Eagerly, null)

    final override val book: StateFlow<QueueBook> get() = core.book

    final override val ui: StateFlow<PlayerUi?> = combine(core.book, core.repeat, core.place, transport, combine(library, opened, ::Pair)) { book, repeat, place, transport, (songs, opened) ->
        playerUi(book, repeat, place, transport, songs, ticks(), opened)
    }.stateIn(scope, SharingStarted.Eagerly, null)

    final override val toRecent: SharedFlow<Unit> get() = core.toRecent

    private val _campPick = MutableStateFlow<CampPicked?>(null)

    final override val campPick: StateFlow<CampPicked?> = _campPick.asStateFlow()

    final override suspend fun awaitNothingLoaded() = core.awaitNothingLoaded()

    final override val queues: StateFlow<List<QueueTarget>> = core.book.map { book ->
        val names = names(book)
        book.listed.map { queue -> QueueTarget(queue.id, names.getValue(queue.id), queue.items.size, playing = queue.id == book.currentId, camp = queue.source.key.takeIf { queue.source.kind == SourceKind.CAMP }) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        if (!suggests) scope.launch { core.book.collect { if (it.current?.shuffleStep == ShuffleStep.SMART) core.upkeep(QueueBook::plainShuffle) } }
    }

    // Called only once built, never by the flows above, which start before the class below this one is.

    protected abstract fun pause()

    /** A source as the app names it, of [songs] songs. Asked only once [wordsRead] is over, and not when it failed. */
    protected abstract fun sourceName(source: QueueSource, songs: Int): String

    /** The read of the words [sourceName] needs; null where they are always there. */
    protected open val wordsRead: Job? get() = null

    /** The library's own song of a file another app opened (its cache copy at [path]), null for none. */
    protected abstract suspend fun copyOf(path: String, library: Library): Song?

    protected abstract fun extras(): PlayerExtras

    protected abstract fun playlists(): PlaylistStore

    final override fun playPause() {
        if (ui.value?.playing == true) pause() else play()
    }

    override fun seekBy(deltaMs: Long) {
        val now = ui.value ?: return
        seekTo(seekTarget(now.positionAt(ticks()), now.durationMs, deltaMs))
    }

    override fun cycleRepeat(): Repeat {
        if (onLiveCamp(core.book.value.current, liveCamp.value)) return core.repeat.value
        val next = Repeat.entries[(core.repeat.value.ordinal + 1) % Repeat.entries.size]
        core.setRepeat(next)
        return next
    }

    override fun cycleShuffle(): ShuffleStep {
        core.change { if (suggests) it.cycleShuffle(core.shuffleRandom(), liveCamp.value) else it.toggleShuffle(core.shuffleRandom(), liveCamp.value) }
        return core.book.value.current?.shuffleStep ?: ShuffleStep.OFF
    }

    override fun plainShuffle() = core.change { it.plainShuffle() }

    override fun keepMood(on: Boolean) = core.change { if (on) it.moodOn(liveCamp.value) else it.moodOff() }

    // The lists' commands

    override fun play(songs: List<SongRef>, start: Int, source: QueueSource) {
        if (campAsks(camp(), source)) {
            _campPick.value = CampPicked(songs, start, source)
            return
        }
        if (switchAsBook { it.play(songs, start, source, core.now()) }) play()
    }

    override fun picked(play: Boolean): CampPicked? {
        val pick = _campPick.value ?: return null
        _campPick.value = null
        if (!play) return pick
        val own = pick.own
        if (own != null) own.invoke() else if (switchAsBook { it.play(pick.songs, pick.start, pick.source, core.now()) }) play()
        return pick
    }

    override fun campPickAhead(note: String?, ahead: suspend (List<SongRef>) -> Unit) = _campPick.update { it?.copy(note = note, ahead = ahead) }

    override fun playFrom(songs: List<SongRef>, start: Int, positionMs: Long, source: QueueSource) {
        if (core.book.value.current?.from(source) != true) {
            core.switch { book -> book.play(songs, start, source, core.now()).let { it.copy(book = it.book.place(start, positionMs)) } }
        }
        play()
    }

    override fun jumpTo(song: SongRef, positionMs: Long) {
        val library = library.value
        val music = library?.bookOf(song.path) == null
        if (music && ui.value?.path() == song.path) {
            seekTo(positionMs)
            return play()
        }
        if (music && campCopy(camp(), core.book.value.current, playing = true)) {
            return orCamp(picked(), { listOf(song) }) {
                extras().jumpingTo = song.path
                playFrom(listOf(song), 0, positionMs, picked())
            }
        }
        extras().jumpingTo = song.path
        if (core.switch { it.toBookmark(song.path, positionMs, library, core.now()) ?: it.toSpot(song, positionMs, picked(), core.now()) }) play()
    }

    override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) = orCamp(source, { listOf(song) }) {
        core.switch { it.playAlong(song, positionMs, source, core.now()) }
        play()
    }

    override fun shuffle(songs: List<SongRef>, source: QueueSource) = orCamp(source, { songs.shuffled(core.shuffleRandom()) }) {
        core.switch(Move.START) { it.shuffle(songs, source, core.shuffleRandom(), core.now()) }
        play()
    }

    override fun playNext(songs: List<SongRef>): Undo? = core.edit { book ->
        book.playNext(songs, picked(), core.now())?.let { edited ->
            val made = edited.before.isEmpty()
            val uids = edited.book.queue(edited.queueId)?.items?.map { it.uid }.orEmpty()
            edited.book to Undo { core.change { if (made) it.removeUids(edited.queueId, uids) else it.restore(edited.queueId, edited.before) } }
        }
    }

    override fun addToQueue(songs: List<SongRef>): Undo? = core.edit { book ->
        book.addToCurrent(songs, picked(), core.now())?.takeIf { it.added > 0 }?.let { added ->
            added.book to Undo { core.change { it.removeUids(added.queueId, added.uids) } }
        }
    }

    // The Add to sheet's queues

    override fun addToQueue(id: String, songs: List<SongRef>): QueueAdded? = core.edit { book ->
        book.addTo(id, songs)?.let { added ->
            val undo = if (added.added > 0) Undo { core.change { it.removeUids(added.queueId, added.uids) } } else null
            added.book to QueueAdded(added.added, added.already, undo)
        }
    }

    override fun keepMood(song: SongRef, source: QueueSource) = orCamp(source, { listOf(song) }) {
        core.switch { it.keepMood(song, source, core.now()) }
        play()
    }

    override fun newQueue(name: String, songs: List<SongRef>, source: QueueSource?): Undo? = core.edit { book ->
        val from = source ?: picked()
        val given = name.trim()
        // The source's own name as the name keeps the queue named after its source, as Rename can change later. Words that could
        // not be read name no source.
        val asItsSource = { wordsRead?.isCancelled != true && given == sourceName(from, songs.distinctBy { song -> song.path }.size) }
        val reading = wordsRead?.takeUnless { it.isCompleted }
        book.newQueue(given.takeIf { reading != null || !asItsSource() }, songs, from, core.now())?.let { made ->
            val id = made.book.saved.first()
            if (reading != null) {
                scope.launch {
                    reading.join()
                    if (asItsSource()) core.upkeep { now -> now.copy(queues = now.queues.map { if (it.id == id && it.name == given) it.copy(name = null) else it }) }
                }
            }
            made.book to Undo { core.change { it.delete(id) } }
        }
    }

    // The queue pages

    override fun rename(queueId: String, name: String) = core.change { it.rename(queueId, name) }

    override fun ownCopy() = core.ownCopy()

    override fun delete(queueId: String): Undo? = core.edit { book ->
        book.deleted(queueId)?.let { gone -> gone.book to Undo { core.change { it.undelete(gone) } } }
    }

    override fun deleteAll(ids: Collection<String>): Undo? = core.edit { book ->
        book.deletedAll(ids)?.let { cleared -> cleared.book to Undo { core.change { it.undeleteAll(cleared) } } }
    }

    override fun pin(queueId: String, on: Boolean) = core.change { if (on) it.pin(queueId) else it.unpin(queueId) }

    override fun resume(queueId: String) = playQueue(queueId, { it.items.drop(it.index) }) {
        resuming?.cancel()
        resuming = scope.launch {
            if (core.resumeIntoBook(queueId, library(), bookStore) { path -> library()?.let { copyOf(path, it) } }) play()
        }
    }

    override fun playFromStart(queueId: String) = playQueue(queueId, Queue::items) {
        if (switchAsBook(Move.START) { it.playFromStart(queueId, core.now()) }) play()
    }

    override fun jump(queueId: String, index: Int) = playQueue(queueId, { listOfNotNull(it.items.getOrNull(index)) }) {
        if (switchAsBook { it.jump(queueId, index, core.now()) }) play()
    }

    override fun toChapter(book: BookNow, index: Int) {
        core.switch { it.toChapter(book, index, library(), core.now()) }
        play()
    }

    override fun move(queueId: String, from: Int, to: Int) = core.change { it.move(queueId, from, to) }

    override fun remove(queueId: String, uid: Long): Undo? = core.edit { book ->
        book.remove(queueId, uid)?.let { removed ->
            removed.book to if (removed.queueGone) null else Undo { core.change { it.putBack(removed.queueId, removed.item, removed.at, removed.order) } }
        }
    }

    override fun saveAsPlaylist(songs: List<SongRef>, name: String, done: (String?) -> Unit) {
        if (songs.isEmpty()) return done(null)
        scope.launch { done(playlists().create(name, songs)?.name) }
    }

    private fun picked(): QueueSource = pickedSource("")

    private fun isCampCopy(book: QueueBook, queueId: String): Boolean =
        campCopy(camp(), book.queue(queueId), playing = queueId == book.currentId)

    /**
     * [own] plays queue [queueId]: the queue playing at once, another as [orCamp] has it ([songs] of it what the Camp would
     * take); never this phone's copy of its Camp queue (a host's or a member's).
     */
    private fun playQueue(queueId: String, songs: (Queue) -> List<QueueItem>, own: () -> Unit) {
        val book = core.book.value
        val queue = book.queue(queueId)?.takeUnless { isCampCopy(book, queueId) } ?: return
        if (queueId == book.currentId) own() else orCamp(queue.source, { songs(queue).map { it.song } }, own)
    }

    /** [own] plays at once, or, while this phone's Camp asks first ([campAsks]), waits for the Camp's sheet with [songs]. */
    private fun orCamp(source: QueueSource, songs: () -> List<SongRef>, own: () -> Unit) {
        if (campAsks(camp(), source)) _campPick.value = CampPicked(songs(), 0, source, own) else own()
    }

    /**
     * [change], or the book's own queue when the song it starts is a book's file ([asBook]): a book always plays as a book.
     * The user's [move] is noted as [PlayerCore.switch] notes it. False when refused (the host's copy of its Camp queue).
     */
    private fun switchAsBook(move: Move = Move.PICK, change: (QueueBook) -> Switched): Boolean =
        core.switch(move) { book -> book.asBook(change(book), library(), bookStore.state.value, core.now()) }

    /** The library as read now, not as [library] last passed it on: a book started right after the read is known. */
    private fun library(): Library? = (read.value as? LibraryState.Ready)?.library
}

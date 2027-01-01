@file:kotlin.jvm.JvmName("PlayerGraphShared")

package app.lyrify.player

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import app.lyrify.data.ReadAgain
import app.lyrify.data.SyncedMoves
import app.lyrify.data.keepAside
import app.lyrify.data.writeSynced
import app.lyrify.data.writeWithRetries
import app.lyrify.huddle.SONG_FILE_SCHEME
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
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
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import kotlin.random.Random

/** Where the player is: the song [uid] of the queue playing, [positionMs] in. */
data class PlayerAt(val uid: Long, val positionMs: Long)

/** Where the queues are kept: `queues.json` and `playback.json` in the app (the app's QueueFiles), memory in tests. */
interface QueueStorage {
    /** The queues as stored, with the place of the one playing applied, and Repeat. */
    suspend fun load(): Pair<QueueBook, Repeat>

    /** False when it was not written. */
    suspend fun saveBook(book: QueueBook): Boolean

    suspend fun savePlace(place: PlaybackPlace)
}

/**
 * [QueueStorage] over Okio, Android's QueueFiles on the iPhone: `queues.json` at [file] in a DataStore holding the JSON
 * Android writes (one that is not queues at all first kept aside in [backupDir], [keepAside], then started over; a
 * failed write tried again a few times, then false), and the place at [placeFile] written whole or not at all, as
 * PlaceFile writes it. `syncFile` syncs by path, so [fileSystem]'s paths are FileSystem.SYSTEM's.
 */
internal class OkioQueueFiles(
    private val fileSystem: FileSystem,
    file: Path,
    private val placeFile: Path,
    private val backupDir: Path,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long,
    sync: (Path) -> Unit,
    private val log: (String) -> Unit,
) : QueueStorage {
    private val store = DataStoreFactory.create(
        storage = OkioStorage(SyncedMoves(fileSystem, sync), JsonFile()) { file },
        corruptionHandler = ReplaceFileCorruptionHandler { QueueBook() },
        scope = scope,
    )

    /**
     * One place write at a time, in order, whatever [io] runs at once (Android passes QueueFiles one serial io): they all
     * write [placeFile]'s one aside file. No lock is held across the hop back, which savePlaceNow's runBlocking would wait on.
     */
    private val placeWrites = io.limitedParallelism(1)

    /** Throws when `queues.json` cannot be read (an IOException too): [PlayerCore] then writes nothing over it till it is. */
    override suspend fun load(): Pair<QueueBook, Repeat> = withContext(io) {
        val book = store.data.first()
        val text = try {
            if (fileSystem.metadataOrNull(placeFile)?.isRegularFile == true) fileSystem.read(placeFile) { readUtf8() } else null
        } catch (e: IOException) {
            log("playback place not readable (${e::class.simpleName})")
            null
        }
        val place = text?.let { PlaybackJson.decode(it) ?: null.also { log("playback place unreadable (${text.length} chars)") } }
        withPlace(book, place) to (place?.repeat ?: Repeat.OFF)
    }

    /** A write of the queues failed since the last one that worked: told once, not at each try. */
    private var failing = false

    override suspend fun saveBook(book: QueueBook): Boolean =
        writeWithRetries(onFailure = {
            if (!failing) log("queues not written: ${it::class.simpleName}")
            failing = true
        }) { store.updateData { book } }.also { written ->
            if (written && failing) {
                failing = false
                log("queues written again")
            }
        }

    /** Aside, then moved over: the place before stays when it cannot be written. */
    override suspend fun savePlace(place: PlaybackPlace) {
        val aside = "$placeFile.tmp".toPath()
        withContext(placeWrites) {
            try {
                placeFile.parent?.let { fileSystem.createDirectories(it) }
                // On storage before the move: a power cut after it must not leave an empty file, which loses Repeat.
                writeSynced(fileSystem, aside, PlaybackJson.encode(place).encodeToByteArray())
                fileSystem.atomicMove(aside, placeFile)
            } catch (e: IOException) {
                try {
                    fileSystem.delete(aside, mustExist = false)
                } catch (_: IOException) {
                    // safe: the place write already failed and is logged below; a leftover is written over next time
                }
                log("playback place not written (${e::class.simpleName})")
            }
        }
    }

    /** The JSON in the file, as QueuesSerializer reads and writes it on Android: only the song lists changed are encoded. */
    private inner class JsonFile : OkioSerializer<QueueBook> {
        private val encoder = QueuesJson.Encoder()

        override val defaultValue: QueueBook = QueueBook()

        override suspend fun readFrom(source: BufferedSource): QueueBook {
            val bytes = source.readByteArray()
            return QueuesJson.decode(bytes.decodeToString()) { log("queues: $it queues or songs this version cannot read left out") }
                ?: throw CorruptionException("Unreadable queues, kept as ${keepAside(fileSystem, backupDir, "queues", bytes, clock, log)}")
        }

        override suspend fun writeTo(t: QueueBook, sink: BufferedSink) = encoder.write(t, sink)
    }
}

/** A song's start in [queue], as it was then, which stood at the song [from] till then (null: at this one); [picked] by the user or not. */
class SongStart(val queue: Queue?, val from: String?, val picked: Boolean)

/**
 * The queues of the whole app, one per process: the [book] (every queue, the one playing, Recent and Saved), [repeat],
 * and the operations the screens and the player's session ask for. Read from storage as the process starts ([ready]), or
 * later when it could not be then, and written with what was made meanwhile ([stored] once it is); every change of the book
 * is stored (`queues.json`, see [keep]), while the place of the queue playing is kept apart ([savePlace], `playback.json`, on
 * every song start and pause and every 10 s while playing) and folded into the book before the next change and as
 * Android's service ends, so the book is not rewritten every 10 s. Each place
 * carries when it was said; on a restart the newer of the two wins ([withPlace]). Main thread only. A change asked for
 * before the queues are read waits for them. While this phone hosts a Camp or is a member of one, its copy of the Camp
 * queue ([copy], [campCopy]) is written by the Camp's follower only ([campWrite]): any other write that would edit it,
 * play it or jump in it is refused ([touches]; u3 fix 3).
 */
class PlayerCore(
    private val storage: QueueStorage,
    private val scope: CoroutineScope,
    private val wall: () -> Long,
    private val random: Random = Random.Default,
    private val log: (String) -> Unit = {},
    private val copy: (Queue) -> Boolean = { false },
    private val split: (Queue) -> Queue? = { null },
) {
    private val _book = MutableStateFlow(QueueBook())
    val book: StateFlow<QueueBook> = _book.asStateFlow()

    private val _repeat = MutableStateFlow(Repeat.OFF)
    val repeat: StateFlow<Repeat> = _repeat.asStateFlow()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _toRecent = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** A queue just moved to Recent, for the one-time "Your last queue is in Recent". */
    val toRecent: SharedFlow<Unit> = _toRecent.asSharedFlow()

    private val live = MutableStateFlow<PlaybackPlace?>(null)

    /** The place of the queue playing saved since the last change of the book (the book holds it after that). */
    val place: StateFlow<PlaybackPlace?> = live.asStateFlow()

    private val _stored = MutableStateFlow(true)

    /**
     * False while the queues could not be read, so nothing is written over them, or were read late ([readLater]) and are not
     * in the file yet with what this run made ([keep] writes them): no place is written, only kept in the book
     * ([savePlaceNow]), and nothing they name is let go.
     */
    val stored: Boolean get() = _stored.value

    /** The queues, once they were read ([ready]); null while they could not be, or are not in their file yet ([stored]). */
    val read: Flow<QueueBook?> = combine(_ready, _stored, _book) { ready, _, _ -> ready }.filter { it }.map { if (stored) _book.value else null }

    /** Counts [flush]es: [keep] writes what is not in the file yet when it moves. */
    private val flushes = MutableStateFlow(0L)

    /** One write of the queues at a time, each of them as they are then: older ones never land after newer ones. */
    private val writing = Mutex()

    init {
        scope.launch {
            var read: Pair<QueueBook, Repeat>? = null
            var failure: Exception? = null
            try {
                // A read a busy disk fails is tried again, as a ledger write is; one this version cannot read is not.
                writeWithRetries({ failure = it }) { read = storage.load() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e
            }
            // Read as nothing loaded, so a player waiting for the queues closes; their files are left as they are.
            if (read == null) log("queues not read: ${failure?.let { it::class.simpleName }}")
            _stored.value = read != null
            read?.let { (book, repeat) ->
                _book.value = book
                _repeat.value = repeat
            }
            // A change that waited for the queues may land before [keep] begins: told what the file holds, it stores that change too.
            val kept = _book.value
            _ready.value = true
            if (stored) launch { keep(kept) } else if (failure is IOException) readLater()
        }
    }

    /**
     * The queues once their file can be read: an iPhone woken before its first unlock refuses it. What was made meanwhile
     * plays on, over them ([QueueBook.over]).
     */
    private suspend fun readLater() {
        val (kept, repeat) = ReadAgain().read(storage::load)
        val before = _book.value
        // The place first: [over] says the queue playing played now, which is newer than its place.
        val book = withPlace(before, live.value).over(kept, wall()).let { if (before.queues.any(copy)) it.withoutCopies(before) else it }
        _book.value = book
        if (_repeat.value == Repeat.OFF) _repeat.value = repeat
        if (book === kept) inFile()
        keep(kept)
    }

    /**
     * The queues read late are in the file with what this run made: places are told from now on. Not before: both books
     * count their ids from 1, so a place of the new one must not meet the old one.
     */
    private fun inFile() {
        if (stored) return
        _stored.value = true
        setRepeat(_repeat.value)
    }

    /**
     * Writes the book after each change from [read] on, the newest each time. A change of the queues themselves (their
     * songs, names and lists, the queue playing) is written at once. One that only moves places ([placesOnly]: a song
     * starting, skips) is written at once after a calm, then at most every [PLACES_EVERY_MS] (the last one always), or at
     * once on a [flush]: a run of skips is two writes, not one each. A kill can lose places only, and `playback.json`
     * holds the one playing. A book not written (a full disk) waits the same way for its next try, by itself after that
     * calm, then twice as long each time up to [REFUSED_MAX_MS].
     */
    private suspend fun keep(read: QueueBook) {
        var written = read
        // The wait after a book not written, none after one that was.
        var again = 0L
        while (true) {
            _book.first { it !== written }
            val asked = flushes.value
            // The book as it is once the lock is held (a restore's write may have held it), and the calm counts from it.
            val book = writing.withLock { _book.value.also { if (storage.saveBook(it)) written = it } }
            again = if (written === book) 0 else (again * 2).coerceIn(PLACES_EVERY_MS, REFUSED_MAX_MS)
            if (written === book && placesOnly(book, _book.value)) inFile()
            withTimeoutOrNull(maxOf(again, PLACES_EVERY_MS)) { combine(_book, flushes) { now, flushed -> flushed != asked || !placesOnly(book, now) }.first { it } }
        }
    }

    /**
     * The queues written now, not after the change as [keep] does: a restore waits for it, and only once they are in the
     * file does their started-over note go (backup/). False when they were not written.
     */
    suspend fun writeNow(): Boolean = writing.withLock { storage.saveBook(_book.value) }

    /**
     * [change] for a restore or an import, worked out on [work] (off the main thread: a merge walks every saved queue)
     * from the book as it is, and put in unless the book changed meanwhile, when it is worked out again; after [tries]
     * such changes, here. Written at once ([writeNow]). False while the queues are not [stored] (the change would live
     * in memory only, and be lost), or when it was not written: then it is taken back, as the caller reports it not
     * stored (an import takes back what it added beside it).
     */
    suspend fun changeNow(tries: Int, work: CoroutineDispatcher = Dispatchers.Default, change: (QueueBook) -> QueueBook): Boolean {
        _ready.first { it }
        if (!stored) return false
        var attempt = 0
        while (true) {
            // The live place folded in first, so the merge keeps the queue playing where it is.
            val before = folded().also(::put)
            val after = if (++attempt > tries) change(before) else withContext(work) { change(before) }
            // A place said meanwhile is left to be folded in at the next change.
            if (_book.value !== before) continue
            if (touches(before, after)) return false
            _book.value = after
            if (writeNow()) return true
            if (_book.value === after) _book.value = before
            return false
        }
    }

    /** What is not in the file yet is written now, a change still waiting or a book a full disk refused ([keep]): the player pausing, the app going to the background, the service ending. */
    fun flush() {
        flushes.value++
    }

    /**
     * Returns once the queues are read and nothing is loaded: the player closes then. Never before they are read, so a
     * player opened on a cold start (the widget's cover, the notification) waits for the queues instead of closing.
     */
    suspend fun awaitNothingLoaded() {
        // The book as it is now: it is set before ready, so a ready read never meets the empty book from before the read.
        combine(_ready, _book) { ready, _ -> ready && _book.value.current?.current == null }.first { it }
    }

    /**
     * [change] applied to the book (the live place folded in first); before the queues are read, once they are. False when
     * it would have edited this phone's copy of its Camp queue: the copy stays as it was, the rest of the change applies (a
     * trashed song still leaves the other queues).
     */
    fun change(change: (QueueBook) -> QueueBook): Boolean = changed(own = true, change)

    /**
     * The app's own upkeep of the queues ([change]): songs moved or gone with the library, trashed, or suggested. Never a
     * user's edit, so a member's Camp copy is not made its own by it ([split]).
     */
    fun upkeep(change: (QueueBook) -> QueueBook): Boolean = changed(own = false, change)

    /** Returns once the queues were read, at the start or later, and are in the file ([stored]). */
    suspend fun awaitStored() {
        _ready.first { it }
        _stored.first { it }
    }

    /**
     * Each library read of [libraries], once the queues are read, and the last one again for queues read later: moved songs
     * take their new path, and songs gone leave the saved queues. A friend's song there by its card's address is asked of
     * [friendsSong] first ([app.lyrify.huddle.SongFiles.queuedAs]): null is gone, and one the library lacks stays as it is.
     */
    suspend fun followLibrary(libraries: Flow<LibraryState>, friendsSong: (SongRef) -> SongRef?) {
        _ready.first { it }
        combine(libraries, _stored) { state, _ -> state }.collect { state ->
            val library = (state as? LibraryState.Ready)?.library ?: return@collect
            val find: (SongRef) -> SongRef? = { ref ->
                if (ref.path.startsWith("$SONG_FILE_SCHEME://")) friendsSong(ref)?.let { library.resolver.find(it)?.ref ?: ref } else library.resolver.find(ref)?.ref
            }
            // Every queued song (Recent alone keeps up to 20,000) looked up off the main thread; on it only the answers
            // are taken, and a song queued meanwhile is looked up there.
            val queued = _book.value
            val found = withContext(Dispatchers.Default) { queued.queues.flatMap { it.items }.associate { it.song to find(it.song) } }
            upkeep { book -> book.refresh { ref -> if (ref in found) found[ref] else find(ref) } }
        }
    }

    private fun changed(own: Boolean, change: (QueueBook) -> QueueBook): Boolean = whenReady {
        val before = folded()
        val after = change(before).let { if (own) split(before, it) else it }
        if (!touches(before, after)) return@whenReady true.also { put(after) }
        val kept = after.copy(
            queues = after.queues.map { queue -> before.queue(queue.id)?.takeIf(copy) ?: queue },
            jumps = if (after.currentId == before.currentId && before.current?.let(copy) == true) before.jumps else after.jumps,
            leftJumps = if (after.currentId == before.currentId && before.current?.let(copy) == true) before.leftJumps else after.leftJumps,
        ).withoutCopies(before)
        // With nothing else in it the queues stay as they were, the next ids too, or those who follow them would hear of a change.
        if (!touches(before, kept)) put(if (kept.copy(nextId = before.nextId, nextUid = before.nextUid) == before) before else kept)
        false
    }

    /** Without the copies of this phone's Camp queue that [before] has not: there is one of a Camp. */
    private fun QueueBook.withoutCopies(before: QueueBook): QueueBook =
        queues.filter(copy).filter { before.queue(it.id) == null }.fold(this) { book, queue -> book.delete(queue.id) }

    /**
     * A change that may move the queue left into Recent; null [change] results change nothing. The user's [move] to the
     * song it plays is noted ([moved]): a tap on it ([Move.PICK]), or a list or queue started ([Move.START]). False when
     * refused, as it would edit, play or jump in this phone's copy of its Camp queue: the caller plays nothing then.
     */
    fun switch(move: Move = Move.PICK, change: (QueueBook) -> Switched?): Boolean = switched(move, guard = true, change)

    /** The Camp follower's own writes of this phone's copy of its Camp queue, a host's or a member's (Android's CampPart, the iPhone's SlotFollow and SlotCamp only, u3 fix 3): [switch] unguarded. */
    fun campWrite(move: Move? = null, change: (QueueBook) -> Switched?) {
        switched(move, guard = false, change)
    }

    private fun switched(move: Move?, guard: Boolean, change: (QueueBook) -> Switched?): Boolean = whenReady {
        val before = folded()
        val switched = change(before)?.let { if (guard) it.copy(book = split(before, it.book)) else it } ?: return@whenReady true
        if (guard && touches(before, switched.book)) return@whenReady false
        // Before the book: the service follows it at once, so the song may start inside the assignment.
        move?.let { switched.book.current?.current?.let { moved(it.uid, move) } }
        put(switched.book)
        if (switched.toRecent) _toRecent.tryEmit(Unit)
        true
    }

    /** The user's last move to another song ([moved]): the song's uid and how, till a song starts ([takeMove]). */
    private var move: Pair<Long, Move>? = null

    /** The user moved the player to the song [uid] ([move]), till it starts: how the play before ended (stats/). */
    fun moved(uid: Long, move: Move) {
        this.move = uid to move
        chosen = uid.takeIf { move == Move.PICK }
    }

    /** The song the user picked itself, by its uid, till another one plays. */
    var chosen: Long? = null
        private set

    /** The last song start told ([takeMove]). */
    var started: SongStart? = null
        private set

    /**
     * At the song [uid]'s start, before the queue goes on to it ([QueueBook.at]): the user's move to it, if that was the last
     * one noted; none after, whichever song started.
     */
    fun takeMove(uid: Long): Move? {
        val taken = move?.takeIf { it.first == uid }?.second
        move = null
        if (uid != chosen) chosen = null
        started = SongStart(_book.value.current, _book.value.current?.current?.takeIf { it.uid != uid }?.song?.path, picked = taken != null)
        return taken
    }

    /** [change] applied now, for a result the caller shows (an Undo); null and nothing changed before the queues are read. */
    fun <T> edit(change: (QueueBook) -> Pair<QueueBook, T>?): T? {
        if (!_ready.value) return null
        val before = folded()
        val (changed, result) = change(before) ?: return null
        val book = split(before, changed)
        if (touches(before, book)) return null
        put(book)
        return result
    }

    /**
     * A member's "Listen on my own": the copy of its Camp queue playing is its own queue from the tap ([split]), so Shuffle,
     * Repeat and Keep this mood act on it at once.
     */
    fun ownCopy() {
        change { book -> book.current?.let(split)?.let { own -> book.copy(queues = book.queues.map { if (it.id == own.id) own else it }) } ?: book }
    }

    /**
     * [after] with each queue [split] takes as its own (a member's Camp copy played on its own, [campSplit]) so once the
     * user's change edits its songs or their order: its own queue from then on, when no tap split it first ([ownCopy]). The
     * Camp follower's writes and the app's [upkeep] never split it.
     */
    private fun split(before: QueueBook, after: QueueBook): QueueBook {
        var changed = false
        val queues = after.queues.map { queue ->
            val was = before.queue(queue.id) ?: return@map queue
            val own = split(was) ?: return@map queue
            if (was.items.map { it.uid to it.song } == queue.items.map { it.uid to it.song }) {
                queue
            } else {
                changed = true
                queue.copy(source = own.source, name = queue.name ?: own.name)
            }
        }
        return if (changed) after.copy(queues = queues) else after
    }

    /**
     * Whether [after] edits this phone's copy of its Camp queue ([copy]) that [before] has (its songs, their order, Shuffle,
     * mood, a copy made, the copy gone while playing), plays it or jumps in it. Its place moving as the player plays (Next
     * and a song's end included, [QueueBook.at]), a name, a pin, its delete once it is not playing, and its Undo are not
     * edits.
     */
    private fun touches(before: QueueBook, after: QueueBook): Boolean {
        fun QueueBook.copies() = queues.filter(copy).associate { queue -> queue.id to listOf(queue.items.map { it.uid to it.song }, queue.unshuffled, queue.smart, queue.mood, queue.source) }
        val was = before.copies()
        val now = after.copies()
        // A copy back by an Undo keeps its uids; one made again (a restore's, or with other songs) has uids from nextUid on.
        val made = after.queues.any { queue -> copy(queue) && queue.id !in was && queue.items.any { it.uid >= before.nextUid } }
        val edited = now.any { (id, songs) -> id in was && was[id] != songs } || made || (was.keys - now.keys).any { it == before.currentId }
        val played = after.current?.let(copy) == true && (after.currentId != before.currentId || after.jumps != before.jumps)
        return edited || played
    }

    /** Songs the phone moved to its trash leave every queue ([QueueBook.forget]); before the queues are read, once they are. */
    fun trashed(paths: Set<String>) {
        upkeep { it.forget(paths) }
    }

    /** Where the player is, while the service runs; null when it stops. */
    private var player: (() -> PlayerAt?)? = null

    /**
     * The service hands in where its player is ([player]; null as it stops). Every change then first takes that place
     * onto the queue playing, so a queue left (another queue played, Resume) keeps where it really was, not its last save.
     */
    fun follow(player: (() -> PlayerAt?)?) {
        this.player = player
    }

    fun now(): Long = wall()

    fun shuffleRandom(): Random = random

    fun setRepeat(repeat: Repeat) {
        _repeat.value = repeat
        val book = _book.value
        // The player's own place first: the one saved last, or the book's, may be 10 s old, and this one is written as now.
        val place = player?.invoke()?.let { PlaybackPlace(book.currentId, it.uid, it.positionMs) } ?: live.value
            ?: book.current?.let { PlaybackPlace(it.id, it.current?.uid, it.positionMs) } ?: return
        savePlace(place.uid ?: return, place.positionMs, place.queueId)
    }

    /** The queue playing is at song [uid], [positionMs] in, now: `playback.json` at once, the book at the next change. */
    fun savePlace(uid: Long, positionMs: Long, queueId: String? = _book.value.currentId) {
        val place = placed(uid, positionMs, queueId)?.takeIf { stored } ?: return
        scope.launch { storage.savePlace(place) }
    }

    /**
     * As [savePlace], written before it returns, and in the book: the service's last word as it ends, where one started
     * again in this process goes on. Blocks for one small file.
     */
    fun savePlaceNow(uid: Long, positionMs: Long) {
        val place = placed(uid, positionMs, _book.value.currentId) ?: return
        if (stored) runBlocking { storage.savePlace(place) }
        put(withPlace(_book.value, place))
    }

    /** The live place now, for a queue left; only the file waits till the queues are [stored]. */
    private fun placed(uid: Long, positionMs: Long, queueId: String?): PlaybackPlace? {
        if (!_ready.value) return null
        return PlaybackPlace(queueId, uid, positionMs, _repeat.value, at = wall()).also { live.value = it }
    }

    /** The book with the live place in it (the player's own first), as the next change sees it; kept live till [put]. */
    private fun folded(): QueueBook {
        player?.invoke()?.let { savePlace(it.uid, it.positionMs) }
        val place = live.value ?: return _book.value
        return withPlace(_book.value, place)
    }

    /**
     * [book], the live place in it already ([folded], [savePlaceNow]), is the book now; live is let go first, so a place
     * said as it lands stays for the next.
     */
    private fun put(book: QueueBook) {
        live.value = null
        _book.value = book
    }

    /** [run] now, its answer; before the queues are read, once they are, and true meanwhile. */
    private fun whenReady(run: () -> Boolean): Boolean {
        if (_ready.value) return run()
        scope.launch { _ready.first { it }; run() }
        return true
    }
}

/** A book change that only moves places waits at most this long after the write before ([PlayerCore.flush] sooner). */
private const val PLACES_EVERY_MS: Long = 10_000

/** The longest wait before a book not written is tried again by itself ([PlayerCore.keep]). */
private const val REFUSED_MAX_MS: Long = 5 * 60_000

/**
 * Whether [after] is [before] with only places moved: each queue's song, position and last play, and both jump counts,
 * which are not stored. Lists count as the same only as the same lists, so any edit of a queue's songs is more than that.
 */
private fun placesOnly(before: QueueBook, after: QueueBook): Boolean =
    before.copy(queues = after.queues, jumps = after.jumps, leftJumps = after.leftJumps) == after && before.queues.size == after.queues.size &&
        before.queues.indices.all { i ->
            val was = before.queues[i]
            val now = after.queues[i]
            was === now || (was.items === now.items && was.unshuffled === now.unshuffled && was.copy(index = now.index, positionMs = now.positionMs, updatedAt = now.updatedAt) == now)
        }

/**
 * Whether [after] is [before] with only places moved ([placesOnly]) and no jump: a song starting, Next or Previous, the
 * book following the player. The player is there already, so the bridge has nothing to hand it ([QueueBridge]), and the
 * session and the own lyrics' sweep have the same songs to show.
 */
fun movedOnly(before: QueueBook, after: QueueBook): Boolean = after.jumps == before.jumps && placesOnly(before, after)

@file:kotlin.jvm.JvmName("PlayerConnectionShared")
@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.books.BookNow
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** Media3's C.TIME_UNSET: no length known yet; a test in :app pins the two equal. */
@HiddenFromObjC
const val TIME_UNSET: Long = Long.MIN_VALUE + 1

/** What the session's player says, through the screens' MediaController: playing or not, where, and how long the song is. */
data class Transport(
    val connected: Boolean = false,
    val playing: Boolean = false,
    /** The song the player holds now, by its queue item's uid. */
    val uid: Long? = null,
    val positionMs: Long = 0,
    /** When [positionMs] was read, elapsed realtime. */
    val at: Long = 0,
    val speed: Float = 1f,
    val durationMs: Long = TIME_UNSET,
)

/**
 * KJB's own player as the screens show it: the queue playing and its current item, the library's song for it (null
 * while the library is read, or when the song is not on the phone), whether it plays, where it is, Repeat, and every
 * queue ([book]) for the queue pages.
 */
data class PlayerUi(
    val book: QueueBook,
    val queue: Queue,
    val item: QueueItem,
    val song: Song?,
    val playing: Boolean,
    /** The position at [at] (elapsed realtime); while [playing] it moves on at [speed]. */
    val positionMs: Long,
    val at: Long,
    val speed: Float,
    val durationMs: Long,
    val repeat: Repeat,
    val library: Library?,
    /** The tags of a file another app opened, while the library lacks it (`OpenedFiles` in :app); [song] stays null: it is in no library. */
    val opened: Song? = null,
) {
    /** The tags the screens name the song by: the library's song, else an opened file's own ([opened]). */
    val named: Song? get() = song ?: opened

    /** Where the song is at [now] (elapsed realtime), within its length. */
    fun positionAt(now: Long): Long {
        val moved = if (playing) positionMs + ((now - at) * speed).toLong() else positionMs
        return moved.coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }
}

/**
 * What the screens show for KJB's own player: the queue playing from the model, the song from the library (else the tags
 * of the [opened] copy it is, by path), and the transport from the session's player while the screens are connected to it
 * ([transport] for that song), else the place saved ([place], or the queue's own). Null when nothing is loaded. While
 * the transport is live the place saved every [PLACE_EVERY_MS] picks the song only: its position moves no field the
 * screens show, so the player is not recomposed for it (u2fix).
 */
fun playerUi(book: QueueBook, repeat: Repeat, place: PlaybackPlace?, transport: Transport, library: Library?, now: Long, opened: Map<String, Song> = emptyMap()): PlayerUi? {
    val queue = book.current ?: return null
    val placed = if (place != null && place.queueId == queue.id) withPlace(book, place).current ?: queue else queue
    val item = placed.current ?: return null
    val song = library?.resolver?.find(item.song)
    val copy = if (song == null) opened[item.song.path] else null
    val live = transport.connected && transport.uid == item.uid
    val length = if (live && transport.durationMs > 0) transport.durationMs else (song ?: copy)?.durationMs ?: 0
    return PlayerUi(
        book = book,
        queue = if (live) placed.copy(positionMs = queue.positionMs, updatedAt = queue.updatedAt) else placed,
        item = item,
        song = song,
        playing = live && transport.playing,
        positionMs = if (live) transport.positionMs else placed.positionMs,
        at = if (live) transport.at else now,
        speed = if (live) transport.speed else 1f,
        durationMs = length,
        repeat = repeat,
        library = library,
        opened = copy,
    )
}

/** Where a seek button's jump of [deltaMs] lands from [positionMs]: never before the start, nor past the end of a known length. */
fun seekTarget(positionMs: Long, durationMs: Long, deltaMs: Long): Long {
    val target = (positionMs + deltaMs).coerceAtLeast(0)
    return if (durationMs > 0) target.coerceAtMost(durationMs) else target
}

/**
 * A list's tap made while this phone's Camp plays ([PlayerUiPort.campPick]): [songs] from [start], made from [source].
 * [own] plays it just here when it is not a play of [songs] (a Shuffle, another queue, a mood, a friend's song); the Camp
 * then takes all [songs], in their order. [note] is said and [ahead] runs with the songs that went only once the sheet lets
 * it play or add, never on Cancel ([PlayerUiPort.campPickAhead]). [tap] is this tap's own, so a tap equal to the one
 * waiting is still a new one.
 */
data class CampPicked(val songs: List<SongRef>, val start: Int, val source: QueueSource, val own: (() -> Unit)? = null, val note: String? = null, val ahead: (suspend (List<SongRef>) -> Unit)? = null, val tap: Any = Any())

/** KJB's player as the screens use it: the player, Queues, Books, Huddle and the Camp (lyrify-bench handoff/ios/u-plan.md U2a, U3a). */
@HiddenFromObjC
interface PlayerUiPort : PlaybackCommands {
    val ui: StateFlow<PlayerUi?>

    /** Every queue, for the queue pages. */
    val book: StateFlow<QueueBook>

    /**
     * A list's tap while this phone's Camp plays (`campAsks` in shared-ui): it waits for the Camp's sheet (Add to the Camp, Play it now
     * in the Camp, Play just for me or Cancel; ui/CampSheets.kt), which plays it or lets it go ([picked]). Null when none waits.
     */
    val campPick: StateFlow<CampPicked?>

    /**
     * The tap waiting for the Camp's sheet ([campPick]) plays after all ([play]), or goes (Add to the Camp, Cancel). The
     * tap it let go, so only one of two answers racing acts on it; null when none waited.
     */
    fun picked(play: Boolean): CampPicked?

    /** The tap just made to wait for the Camp's sheet ([campPick]) says [note] and runs [ahead] once it goes ahead. */
    fun campPickAhead(note: String?, ahead: suspend (List<SongRef>) -> Unit)

    /** A member's "Listen on my own": the Camp's copy playing is this phone's own queue from now ([PlayerCore.ownCopy]). */
    fun ownCopy()

    /** The next song in the queue playing. */
    fun next()

    /** A friend's [song] from [positionMs], in their one queue ([source], [QueueBook.playAlong]): Huddle's Play on a friend's song. */
    fun playAlong(song: SongRef, positionMs: Long, source: QueueSource)

    /** "Save as playlist": a new playlist named [name] of [songs], in their order; [done] with its name, null when it could not be stored. */
    fun saveAsPlaylist(songs: List<SongRef>, name: String, done: (String?) -> Unit)

    /** The library, for the songs of queues that are not playing; null while it is read. */
    val library: StateFlow<Library?>

    /** A queue just moved to Recent. */
    val toRecent: SharedFlow<Unit>

    /** The live Camp's id, null outside one: its own queue keeps the Camp's order and plays as Repeat off ([onLiveCamp]). */
    val liveCamp: StateFlow<String?>

    /** Returns once the queues are read and nothing is loaded ([PlayerCore.awaitNothingLoaded]). */
    suspend fun awaitNothingLoaded()

    /** A screen that shows the player is visible: until its [detach], [ui] follows what plays. */
    fun attach()

    /** That screen is gone; the music plays on. */
    fun detach()

    fun playPause()

    fun play()

    fun previous()

    fun seekTo(positionMs: Long)

    /** A seek button's jump of [deltaMs] (back when negative), kept inside the song. */
    fun seekBy(deltaMs: Long)

    /** Repeat: off, all, one, and round again. The live Camp's queue plays as Repeat off, so a tap there keeps the mode. */
    fun cycleRepeat(): Repeat

    /** The Shuffle button on the queue playing: Off, Shuffle, Smart shuffle (where the phone has suggestions), and round again; the step it is on now. */
    fun cycleShuffle(): ShuffleStep

    /** Smart shuffle's Undo: plain Shuffle again. */
    fun plainShuffle(): Boolean

    /** Keep this mood on the song playing ([on]), or stop keeping it: its songs to come leave, the queue goes on with its own. */
    fun keepMood(on: Boolean): Boolean

    /**
     * A book's queue ([source], books/BookPlayback.kt) from part [start] at [positionMs]: "Continue" and a tap on a book.
     * The queue playing when it is that source's already plays on where it is.
     */
    fun playFrom(songs: List<SongRef>, start: Int, positionMs: Long, source: QueueSource)

    /**
     * A bookmark's jump: [song] plays from [positionMs] inside the queue playing (the song playing: a seek; a song not in
     * the queue: Play next first), and it does not also resume at a place kept for it. A book's file plays its book's own
     * queue from there instead (`toBookmark`), as a book always does, also while it plays: as music, reached by playing on,
     * it goes to its book; in its book's queue that is a seek too. While this phone's copy of its Camp queue plays, never
     * inside the copy: it asks first as a Play (`orCamp`); just here, the song alone from the mark.
     */
    fun jumpTo(song: SongRef, positionMs: Long)

    fun rename(queueId: String, name: String): Boolean

    /** "Delete": only the queue goes, never the one playing; Undo puts it back where it was. Null when nothing went. */
    fun delete(queueId: String): Undo?

    /** Clear all, Delete selected, Keep selected: [ids] go, never the queue playing; Undo puts each back where it was. Null when nothing went. */
    fun deleteAll(ids: Collection<String>): Undo?

    /** "Pin" a queue to the top of Queues, or "Unpin" it back to Recent. */
    fun pin(queueId: String, on: Boolean): Boolean

    /**
     * "Resume": that queue plays at its place; an "Opened file" queue on a book's file as that book (`resumeIntoBook`), a
     * cache copy looked up off the main thread. A later Resume, or another start meanwhile, wins.
     */
    fun resume(queueId: String)

    fun playFromStart(queueId: String)

    /**
     * A tap on a song of a queue's list: that queue plays from it (a book's file in another queue: its book). The Camp takes
     * only that song, as a Library tap.
     */
    fun jump(queueId: String, index: Int)

    /**
     * Chapter Next or Previous, a chapter's tap or the cover's swipe into another part of the book playing ([book]):
     * chapter [index] plays from its start, its part put back first when it was taken out of the queue ([toChapter]).
     */
    fun toChapter(book: BookNow, index: Int)

    fun move(queueId: String, from: Int, to: Int): Boolean

    /** Swipe to remove, or "Remove from queue"; Undo puts the song back (not when the queue went with its last song). */
    fun remove(queueId: String, uid: Long): Undo?
}

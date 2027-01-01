@file:kotlin.jvm.JvmName("QueueBridgeShared")

package app.lyrify.player

import app.lyrify.books.inBook
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

// The queue model is the truth; the player holds a projection of the queue playing. This file applies the model to the
// player and reads the player back: which songs it holds, the edits that keep the song playing, the play events, and
// when the place is saved.

/** A queue item the player can play: its [uid], and the library's song it names (found again, so a moved file's new path). */
data class Projected(val uid: Long, val song: Song)

/** What the player holds for [queue]: its songs in order, those not on the phone left out ([find] gives null for them). */
fun projection(queue: Queue?, find: (SongRef) -> Song?): List<Projected> =
    queue?.items?.mapNotNull { item -> find(item.song)?.let { Projected(item.uid, it) } }.orEmpty()

/**
 * Where in [projected] the player starts for [queue]: its current song, or when that one is not on the phone the next
 * one that is (round to the start); -1 when none is.
 */
fun startOf(queue: Queue, projected: List<Projected>): Int {
    if (projected.isEmpty()) return -1
    val at = projected.associate { it.uid to it }
    val order = queue.items.drop(queue.index) + queue.items.take(queue.index)
    val uid = order.firstOrNull { it.uid in at }?.uid ?: return -1
    return projected.indexOfFirst { it.uid == uid }
}

/** One change to the songs the player holds, by place: never a reload, so the song playing goes on. */
sealed interface Edit {
    /** [count] songs side by side go, from [at]. */
    data class Remove(val at: Int, val count: Int = 1) : Edit

    data class Insert(val at: Int, val items: List<Projected>) : Edit

    /** The song at [from] moves to [to] (its place once taken out), as `Player.moveMediaItem` does. */
    data class Move(val from: Int, val to: Int) : Edit

    /** The song at [at] is [item] at another path (its file moved): the player reads it from there, at the same place. */
    data class Replace(val at: Int, val item: Projected) : Edit

    /**
     * The songs side by side from [at] are [items] again, the same songs from the same files with new details (new tags,
     * a new cover): the player takes them in place, and the song playing goes on undisturbed.
     */
    data class Refresh(val at: Int, val items: List<Projected>) : Edit
}

/** The songs a player holds after [edits], each song they bring in as [of] has it. */
fun <T> List<T>.edited(edits: List<Edit>, of: (Projected) -> T): List<T> = edits.fold(this) { list, edit ->
    when (edit) {
        is Edit.Remove -> list.subList(0, edit.at) + list.subList(edit.at + edit.count, list.size)
        is Edit.Insert -> list.subList(0, edit.at) + edit.items.map(of) + list.subList(edit.at, list.size)
        is Edit.Move -> list.toMutableList().apply { add(edit.to, removeAt(edit.from)) }
        is Edit.Replace -> list.toMutableList().apply { set(edit.at, of(edit.item)) }
        is Edit.Refresh -> list.toMutableList().apply { edit.items.forEachIndexed { offset, item -> set(edit.at + offset, of(item)) } }
    }
}

/**
 * At most this many edits reach the player for one change of the queue playing ([plan]). Each edit makes ExoPlayer build
 * its whole list again, on its playback thread too, and the lists that thread sends back wait on the main thread until
 * the change is done: a Shuffle of 6,906 songs as one move per song ran KJB out of memory (CR1). A larger change is made
 * around the song playing instead ([around]): six edits at most, however long the queue.
 */
const val MAX_EDITS: Int = 8

/**
 * The fewest edits that turn the player's songs [from] (by uid) into [to]: first the songs [to] no longer holds go (from
 * the end, songs side by side in one edit); the longest run of the others already in [to]'s order stays where it is; then,
 * in [to]'s order, each other song moves right after the one before it, and new songs come in there (side by side in one
 * edit). A song dragged anywhere is one move. A player removing its current song goes on with the next one; any other
 * song keeps playing through every edit. Null when it takes more than [limit]; it stops looking then.
 */
fun edits(from: List<Long>, to: List<Projected>, limit: Int = Int.MAX_VALUE): List<Edit>? {
    val wanted = to.map { it.uid }
    val keep = wanted.toHashSet()
    val list = from.toMutableList()
    val out = mutableListOf<Edit>()
    var last = list.lastIndex
    while (last >= 0) {
        if (list[last] in keep) {
            last--
            continue
        }
        var first = last
        while (first > 0 && list[first - 1] !in keep) first--
        out += Edit.Remove(first, last - first + 1)
        if (out.size > limit) return null
        list.subList(first, last + 1).clear()
        last = first - 1
    }
    val place = wanted.withIndex().associate { (i, uid) -> uid to i }
    val stays = rising(list.map(place::getValue)).mapTo(HashSet()) { list[it] }
    val held = list.toHashSet()
    var i = 0
    while (i < wanted.size) {
        if (wanted[i] in stays) {
            i++
            continue
        }
        val after = if (i == 0) 0 else list.indexOf(wanted[i - 1]) + 1
        if (wanted[i] in held) {
            val at = list.indexOf(wanted[i])
            val target = if (at < after) after - 1 else after
            if (at != target) {
                out += Edit.Move(at, target)
                list.add(target, list.removeAt(at))
            }
            i++
        } else {
            var end = i
            while (end < wanted.size && wanted[end] !in held) end++
            val run = to.subList(i, end).toList()
            out += Edit.Insert(after, run)
            list.addAll(after, run.map { it.uid })
            i = end
        }
        if (out.size > limit) return null
    }
    return out
}

/** The places in [values] (each value once) of a longest run of them that only rises, from its last place to its first. */
private fun rising(values: List<Int>): List<Int> {
    // ends[k]: where the run of k + 1 values found so far with the lowest last value ends; before[i]: the place before i in its run.
    val ends = IntArray(values.size)
    val before = IntArray(values.size)
    var length = 0
    for (i in values.indices) {
        var low = 0
        var high = length
        while (low < high) {
            val middle = (low + high) ushr 1
            if (values[ends[middle]] < values[i]) low = middle + 1 else high = middle
        }
        before[i] = if (low > 0) ends[low - 1] else -1
        ends[low] = i
        if (low == length) length++
    }
    return generateSequence(ends.getOrNull(length - 1)) { at -> before[at].takeIf { it >= 0 } }.toList()
}

/**
 * The edits that turn [from] into [to] around the song [playing], which both hold, and the song after it in [from] (the
 * first song when it is the last: Repeat all). ExoPlayer's playback thread goes on to that one at a song's end before the
 * main thread hears of it, so as the edits come in it may be the song really playing (CR2), and a song taken out and put
 * in again would stop. So neither of the two is ever taken out: every other song goes, then [to]'s songs come in around
 * the two (the song after moved before the song playing when [to] has it there). A song after that [to] leaves out goes
 * last, from right after the song playing, so a player on it goes on with [to]'s song after the one playing. Six edits
 * at most, whatever the change.
 */
fun around(from: List<Long>, to: List<Projected>, playing: Long): List<Edit> {
    val at = from.indexOf(playing)
    val kept = to.indexOfFirst { it.uid == playing }
    if (from.size == 1) {
        return listOfNotNull(
            Edit.Insert(1, to.subList(kept + 1, to.size).toList()).takeIf { it.items.isNotEmpty() },
            Edit.Insert(0, to.subList(0, kept).toList()).takeIf { it.items.isNotEmpty() },
        )
    }
    val nextAt = (at + 1) % from.size
    val next = from[nextAt]
    val nextKept = to.indexOfFirst { it.uid == next }
    val leaves = nextKept < 0
    // The two in [to]'s order; a song after that leaves stands right after the song playing until it goes.
    val last = if (leaves || kept < nextKept) next else playing
    val low = if (leaves) kept else minOf(kept, nextKept)
    val high = if (leaves) kept else maxOf(kept, nextKept)
    val before = to.subList(0, low).toList()
    val between = if (leaves) emptyList() else to.subList(low + 1, high).toList()
    val after = to.subList(high + 1, to.size).toList()
    // Once the others go, the player holds the two in [from]'s order, the other way round from [to]'s when [reversed].
    val firstAt = minOf(at, nextAt)
    val secondAt = maxOf(at, nextAt)
    val reversed = from[firstAt] == last
    return listOfNotNull(
        Edit.Remove(secondAt + 1, from.size - secondAt - 1).takeIf { it.count > 0 },
        Edit.Remove(firstAt + 1, secondAt - firstAt - 1).takeIf { it.count > 0 },
        Edit.Remove(0, firstAt).takeIf { it.count > 0 },
        Edit.Insert(if (reversed) 1 else 2, after).takeIf { it.items.isNotEmpty() },
        Edit.Move(1 + after.size, 0).takeIf { reversed },
        Edit.Insert(1, between).takeIf { it.items.isNotEmpty() },
        Edit.Insert(0, before).takeIf { it.items.isNotEmpty() },
        Edit.Remove(before.size + 1).takeIf { leaves },
    )
}

/**
 * How the player holding [from] and playing [playing] comes to hold [to], [paths] being the path it was handed for each
 * song: the [edits], and each song whose file moved replaced at its new path ([Edit.Replace]), while that is at most
 * [MAX_EDITS] edits; else everything around the song playing ([around]), the songs it keeps replaced if their files
 * moved. Null when the song playing leaves in a larger change: the player loads [to] again then.
 */
fun plan(from: List<Long>, to: List<Projected>, playing: Long?, paths: Map<Long, String>): List<Edit>? {
    val moved = to.indices.filter { at -> paths[to[at].uid].let { it != null && it != to[at].song.path } }
    edits(from, to, MAX_EDITS - moved.size)?.takeIf { it.size + moved.size <= MAX_EDITS }?.let { edits ->
        return edits + moved.map { Edit.Replace(it, to[it]) }
    }
    if (playing == null || to.none { it.uid == playing }) return null
    val edits = around(from, to, playing)
    val fresh = edits.flatMapTo(HashSet()) { edit -> if (edit is Edit.Insert) edit.items.map { it.uid } else emptyList() }
    return edits + moved.filter { to[it].uid !in fresh }.map { Edit.Replace(it, to[it]) }
}

/**
 * The songs of [to] whose tags or cover changed since the player was handed them ([before] and [now]: each song as the
 * library read it and its cover version, then and now, by uid), handed again as runs of songs side by side
 * ([Edit.Refresh]) at their places in [to], once [planned] is applied: a song [planned] brings in or replaces is handed
 * as it is now. More runs than fit in [MAX_EDITS] beside [planned] are one run, from the first to the last, the songs
 * between taken as they are.
 */
fun refreshes(to: List<Projected>, before: Map<Long, Pair<Song, Int>>, now: Map<Long, Pair<Song, Int>>, planned: List<Edit>): List<Edit.Refresh> {
    if (before.isEmpty() && now.isEmpty()) return emptyList()
    val fresh = planned.flatMapTo(HashSet()) { edit ->
        when (edit) {
            is Edit.Insert -> edit.items.map { it.uid }
            is Edit.Replace -> listOf(edit.item.uid)
            else -> emptyList()
        }
    }
    val changed = to.indices.filter { at -> to[at].uid.let { uid -> before[uid] != now[uid] && uid !in fresh } }
    if (changed.isEmpty()) return emptyList()
    val runs = mutableListOf<IntRange>()
    for (at in changed) {
        val last = runs.lastOrNull()
        if (last != null && last.last == at - 1) runs[runs.lastIndex] = last.first..at else runs += at..at
    }
    val whole = if (runs.size > maxOf(1, MAX_EDITS - planned.size)) listOf(changed.first()..changed.last()) else runs
    return whole.map { run -> Edit.Refresh(run.first, to.subList(run.first, run.last + 1).toList()) }
}

/**
 * What the queue bridge, place saving and play counting need from a player: its songs by uid, the current one, the
 * position, and the changes. The engine implements it; JVM tests use a fake. Main thread only.
 */
interface PlayerPort {
    /** The uids of the songs it holds, in order. */
    val loaded: List<Long>

    /** Whether its song at [at] already is all [item] would be, so handing it over changes nothing it carries. */
    fun carries(at: Int, item: Projected): Boolean = false

    /** The current song's place in [loaded]; -1 for none. */
    val index: Int

    val positionMs: Long

    /** Replaces everything: [items], from [index] at [positionMs] (-1: nothing). Keeps whether it plays, though with nothing to play an engine may pause. */
    fun load(items: List<Projected>, index: Int, positionMs: Long)

    fun apply(edit: Edit)

    /** [edits] in order, as one change: an engine may settle once, after the last. */
    fun applyAll(edits: List<Edit>) = edits.forEach(::apply)

    fun seek(index: Int, positionMs: Long)

    /**
     * The jump a queue edit made (the queue's song taken out): to the song at [index] from its start. An engine whose next
     * song already sounds there may go on with it instead.
     */
    fun jumpAfterEdit(index: Int) = seek(index, 0)
}

/** Previous starts the song playing again once it has played this long, as Media3's own does. */
const val MAX_SEEK_TO_PREVIOUS_MS: Long = 3_000

/** Next, as Android's session has it (sessionSeek in :app): the song after the one playing, after the last the first, whatever Repeat says. */
fun PlayerPort.toNext() {
    if (loaded.isNotEmpty()) seek((index + 1) % loaded.size, 0)
}

/** Previous, as Media3's: the song before, before the first the last with Repeat all; none there, or past [MAX_SEEK_TO_PREVIOUS_MS], the song again. */
fun PlayerPort.toPrevious(repeat: Repeat) {
    if (loaded.isEmpty()) return
    val before = if (index == 0 && repeat == Repeat.ALL) loaded.lastIndex else index - 1
    if (before >= 0 && positionMs <= MAX_SEEK_TO_PREVIOUS_MS) seek(before, 0) else seek(index, 0)
}

/**
 * Applies the queue model to the player ([sync] on every change of the book or the library): another queue is loaded at
 * its place, and so is the one playing when the player is empty and its songs are found only now; a change to the queue
 * playing reaches the player as a few edits ([plan]), however large, so the song playing never stops; a song whose file
 * moved is replaced with its new path ([Edit.Replace]), and one whose tags (an edit's new title) or cover
 * ([coverVersion]: its version in this process, by path) changed is handed again in place ([refreshes]), unless nothing
 * the player carries of it did ([PlayerPort.carries]); a jump in the book ([QueueBook.jumps]) moves the player to the
 * current song at its position, and one an edit made ([QueueBook.leftJumps]) through [PlayerPort.jumpAfterEdit]. The
 * player moving on by itself comes back through [QueueBook.at], which leaves the player as it is.
 *
 * The song playing that leaves (Remove from queue, the trash, a controller's remove, its file gone from the phone) is
 * never taken from under the player: it moves to the queue's song first, and only then the songs change. Media3 goes on
 * with the next song after an edit takes the one playing, but with none it ends there (STATE_ENDED), and the service
 * would take that for the queue played to its end: the song heard to its end, a book's last part finishing the book.
 * With no song after it staying, [stop] is told before it moves, unless it goes round ([repeat] is the user's Repeat:
 * Repeat all, never for a book) to a song left here, so the player waits where the queue does ([stopsAsItLeaves]).
 *
 * A stop is the person's own Pause to a live Camp's follower, which then puts nothing on till their Play. So while it
 * drives the player ([following]), [stop] is told only where the person took the song out, never as the follower put
 * another on in its place or as its file is gone; and also for the only song of a queue of their own, which the follower
 * would fill at once, one left from an earlier Camp too (the live Camp's, [liveCamp], emptied takes this phone out of the
 * Camp by itself).
 *
 * On Android each change to the player's songs sends the phone the queue, so songs' new details alone go at most once in
 * [DETAILS_EVERY_MS] by [clock], the rest [later], after so many ms (null: none waits any more), unless the song playing or
 * one beside it, which a Next or Previous starts, has some, or a jump comes: they go with it, as with any other change.
 * From the last song on to the first (Repeat all, Next) is not beside: that one can start with its old details.
 * Without [later] none waits.
 */
class QueueBridge(
    private val port: PlayerPort,
    private val repeat: () -> Repeat = { Repeat.OFF },
    private val coverVersion: (String) -> Int = { 0 },
    private val clock: () -> Long = { 0 },
    private val later: ((Long?) -> Unit)? = null,
    private val following: () -> Boolean = { false },
    private val liveCamp: () -> String? = { null },
    private val stop: () -> Unit = {},
) {
    private var loadedId: String? = null
    private var jumps: Long = 0
    private var leftJumps: Long = 0

    /** The queue last seen. Whether it is the live Camp's is asked as it is emptied: a Camp may end, and another begin, with no [sync] between. */
    private var seen: Queue? = null

    /** The path the player was handed for each song it holds, by uid. */
    private var paths: Map<Long, String> = emptyMap()

    /** What the player was handed for each song it holds, by uid: the song as the library read it, and its cover version. */
    private var handed: Map<Long, Pair<Song, Int>> = emptyMap()

    /** When the songs of the queue loaded last changed, by [clock]; null since its load: a new title in it shows at once. */
    private var changedAt: Long? = null

    fun sync(book: QueueBook, find: (SongRef) -> Song?) {
        val queue = book.current
        if (queue == null) {
            if (following() && !onLiveCamp(seen, liveCamp()) && port.loaded.isNotEmpty()) stop()
            if (loadedId != null || port.loaded.isNotEmpty()) port.load(emptyList(), -1, 0)
            loadedAfresh()
            loadedId = null
            paths = emptyMap()
            handed = emptyMap()
            return
        }
        seen = queue
        val projected = projection(queue, find)
        // Read before any song is handed over: a cover changed meanwhile is handed again at the next sync.
        val now = projected.associate { it.uid to (it.song to coverVersion(it.song.path)) }
        val start = startOf(queue, projected)
        val position = if (start >= 0 && projected[start].uid == queue.current?.uid) queue.positionMs else 0
        // A queue carrying on with the song playing ([QueueBook.adopt]): the player goes on, its songs edited, nothing loaded.
        val adopted = queue.current?.uid?.let { it == port.loaded.getOrNull(port.index) } == true
        if (queue.id != loadedId && adopted) {
            loadedId = queue.id
            jumps = book.jumps
        }
        // An empty player has no place to keep: songs found only now are loaded at the queue's.
        if (queue.id != loadedId || (port.loaded.isEmpty() && projected.isNotEmpty())) {
            port.load(projected, start, position)
            loadedAfresh()
            loadedId = queue.id
            jumps = book.jumps
            leftJumps = book.leftJumps
            paths = projected.associate { it.uid to it.song.path }
            handed = now
            return
        }
        val jumped = book.jumps != jumps
        // Every jump since the last sync an edit's: the player keeps a next song it already went on to.
        val edited = book.leftJumps - leftJumps == book.jumps - jumps
        jumps = book.jumps
        leftJumps = book.leftJumps
        val playing = port.loaded.getOrNull(port.index)
        val leaves = playing != null && projected.none { it.uid == playing }
        if (leaves) {
            // The song playing leaves: the player moves to the queue's song before any edit, stopped first when it would
            // end there. A song it does not hold yet: the queue loads there.
            val takenOut = queue.items.none { it.uid == playing } && (!jumped || edited)
            if ((takenOut || !following()) && stopsAsItLeaves(port.loaded, port.index, projected, round = repeat() == Repeat.ALL && !inBook(queue))) stop()
            val at = projected.getOrNull(start)?.let { port.loaded.indexOf(it.uid) } ?: -1
            if (at < 0) {
                paths = projected.associate { it.uid to it.song.path }
                handed = now
                port.load(projected, start, position)
                loadedAfresh()
                return
            }
            port.seek(at, position)
        }
        val plan = plan(port.loaded, projected, port.loaded.getOrNull(port.index), paths)
        paths = projected.associate { it.uid to it.song.path }
        if (plan == null) {
            port.load(projected, start, position)
            loadedAfresh()
            handed = now
            return
        }
        val places by lazy { port.loaded.withIndex().associate { (at, uid) -> uid to at } }
        val same = projected.filter { item -> handed[item.uid] != now[item.uid] && places[item.uid]?.let { port.carries(it, item) } == true }
        val before = handed + same.map { it.uid to now.getValue(it.uid) }
        val details = refreshes(projected, before, now, plan)
        val at = projected.indexOfFirst { it.uid == playing }
        val near = (at - 1..at + 1).mapNotNull { projected.getOrNull(it)?.uid }
        val wait = changedAt?.takeIf { plan.isEmpty() && !jumped && details.isNotEmpty() && near.all { before[it] == now[it] } }?.let { it + DETAILS_EVERY_MS - clock() } ?: 0L
        if (later != null && wait > 0) {
            handed = before
            later(wait)
        } else {
            handed = now
            val edits = plan + details
            if (edits.isNotEmpty()) {
                port.applyAll(edits)
                changedAt = clock()
            }
            later?.invoke(null)
        }
        if (jumped && !leaves && start >= 0) {
            if (edited) port.jumpAfterEdit(start) else port.seek(start, position)
        }
    }

    /** The queue went to the player whole: nothing waits, and no wait runs. */
    private fun loadedAfresh() {
        changedAt = null
        later?.invoke(null)
    }
}

/** How often songs' new details alone may change the player's queue: Android is sent the songs it shows at each change. */
const val DETAILS_EVERY_MS: Long = 60_000

/**
 * Whether the player stops as the song at [index] of [from] leaves it ([to] holds it no more): no song after it stays,
 * so the player would end there, and it does not go [round] (Repeat all; a book never repeats) to one before it: with no
 * song of the queue left on this phone there is none. It then waits, paused, at the queue's song.
 */
fun stopsAsItLeaves(from: List<Long>, index: Int, to: List<Projected>, round: Boolean): Boolean {
    if (round && to.isNotEmpty()) return false
    val kept = to.mapTo(HashSet()) { it.uid }
    return from.drop(index + 1).none { it in kept }
}

/**
 * The Repeat the player plays [queue] with, the bridge's too. A book never repeats (books/BookPlayback.kt): it plays to its
 * end whatever [repeat] says. Nor does the queue of the Camp live now ([liveCamp], [onLiveCamp]): its songs follow the
 * Camp.
 */
fun repeatPlayed(queue: Queue?, repeat: Repeat, liveCamp: String?): Repeat =
    if (inBook(queue) || onLiveCamp(queue, liveCamp)) Repeat.OFF else repeat

/** What the player does after a song could not be played. */
sealed interface AfterError {
    /** On to the song at [index]. */
    data class Skip(val index: Int) : AfterError

    /** Stop where it is, the error showing. */
    data object Stop : AfterError

    /** Nothing: a live Camp's follower puts the Camp's song on again, or plays on for it (player/CampPart.kt). */
    data object Wait : AfterError
}

/**
 * After a song failed: on to [next], the song the player would play next for its repeat mode (the first one after the
 * last under Repeat all; -1 for none), unless [failedInARow] reached the [size] of the queue: then every song failed,
 * and the player stops instead of going round for ever. While a live Camp's follower drives the player ([following]),
 * nothing: a skip would only be undone by it, a stop read as the member's own Pause (camp-sync-audit.md 8).
 */
fun afterError(next: Int, failedInARow: Int, size: Int, following: Boolean = false): AfterError = when {
    following -> AfterError.Wait
    next < 0 || failedInARow >= size -> AfterError.Stop
    else -> AfterError.Skip(next)
}

/** How the user moved the player to another song, noted until that song starts ([PlayerCore.moved]). */
enum class Move {
    /** Next: a button, a swipe, the notification, a headset or the car. */
    NEXT,

    /** Previous, to the song before. */
    BACK,

    /** A tap on this very song: in a list, a queue, Search or the car, or a bookmark. */
    PICK,

    /** A list or a queue started without picking its song: Shuffle, Resume, Play from start. */
    START,
}

/**
 * At a song start: how the play before it ended and how the new one began, from the engine's word ([natural]: the song
 * before played to its end, or Repeat one went round) and the user's [move] to this song, if any. A song that waited
 * from Play next ([playNext]) is one the user picked, however it came on; a song a suggestion put there ([suggested]) is
 * the suggestion's, unless the user picked that very song. A song [stuck] on a TV had to be left: that says nothing of it.
 */
fun playTurn(natural: Boolean, move: Move?, playNext: Boolean, suggested: Boolean = false, stuck: Boolean = false): Pair<PlayEnd, StartedBy> {
    val ended = when {
        natural -> PlayEnd.FINISHED
        stuck -> PlayEnd.UNKNOWN
        move == Move.NEXT -> PlayEnd.NEXT
        move == Move.BACK -> PlayEnd.BACK
        move == Move.PICK || move == Move.START -> PlayEnd.JUMP
        else -> PlayEnd.UNKNOWN
    }
    val by = when {
        playNext || (!natural && move == Move.PICK) -> StartedBy.PICKED
        suggested -> StartedBy.SUGGESTED
        natural -> StartedBy.AUTO
        move == Move.NEXT -> StartedBy.NEXT
        move == Move.BACK -> StartedBy.BACK
        else -> StartedBy.UNKNOWN
    }
    return ended to by
}

/**
 * Tells the play counter ([PlayEvents], stats/) about KJB's own plays, raw, one play at a time: [start] (a song starts,
 * or starts again: each lap of Repeat one is a new play) with its position and how it began, the position whenever
 * playing starts or stops and every [POSITION_EVERY_MS] while it plays ([position]), the seeks, and the [end] and how it
 * came: at the song's length when it played to its end, else where it was last. The counter works out what was heard.
 * Ids grow from the wall clock, so they never repeat across runs. Main thread.
 */
class PlayTracker(private val events: PlayEvents, private val wall: () -> Long) {
    private class Play(val id: Long, val song: SongRef, val durationMs: Long, var positionMs: Long)

    private var play: Play? = null
    private var lastId: Long = 0

    /** No play is under way: the last one ended, or none began. */
    val idle: Boolean get() = play == null

    /**
     * [song] starts at [positionMs], begun as [start] says; the play before ends as [ended] says ([end]), left at
     * [leftAtMs] when given: where its crossfade began; [stuck] on a TV or not.
     */
    fun start(song: SongRef, durationMs: Long, positionMs: Long, playing: Boolean, ended: PlayEnd = PlayEnd.UNKNOWN, leftAtMs: Long? = null, start: PlayStart? = null, stuck: Boolean = false) {
        end(ended, leftAtMs, stuck)
        val id = maxOf(lastId + 1, wall())
        lastId = id
        play = Play(id, song, durationMs, positionMs)
        events.onEvent(PlayEvent.Started(id, song, wall(), durationMs, start))
        position(positionMs, playing)
    }

    /** The player is at [positionMs], playing or not. */
    fun position(positionMs: Long, playing: Boolean) {
        val current = play ?: return
        current.positionMs = positionMs
        events.onEvent(PlayEvent.Position(current.id, current.song, wall(), positionMs, playing))
    }

    /** A jump from [fromMs] to [toMs]: the part jumped over is not heard. */
    fun seeked(fromMs: Long, toMs: Long) {
        val current = play ?: return
        current.positionMs = toMs
        events.onEvent(PlayEvent.Seeked(current.id, current.song, wall(), fromMs, toMs))
    }

    /**
     * The play is over, [how] it ended: heard up to the song's length when it played to its end ([PlayEnd.FINISHED]),
     * else up to its last position; left there, or at [leftAtMs] when given.
     */
    fun end(how: PlayEnd = PlayEnd.UNKNOWN, leftAtMs: Long? = null, stuck: Boolean = false) {
        val current = play ?: return
        val at = if (how == PlayEnd.FINISHED && current.durationMs > 0) current.durationMs else current.positionMs
        events.onEvent(PlayEvent.Ended(current.id, current.song, wall(), at, how, leftAtMs ?: at, stuck))
        play = null
    }
}

/** How often a play reports its position while playing. */
const val POSITION_EVERY_MS: Long = 5_000

/** Runs [action] every [everyMs] while [playing] says so; a pause stops it until playing starts again. Runs until cancelled. */
suspend fun repeatWhilePlaying(playing: Flow<Boolean>, everyMs: Long, action: suspend () -> Unit) {
    playing.distinctUntilChanged().collectLatest { on ->
        while (on) {
            delay(everyMs)
            action()
        }
    }
}

/** How often the place is saved while playing. */
const val PLACE_EVERY_MS: Long = 10_000

/**
 * Saves the place ([save]) every [everyMs] while [playing] says so, and once on every pause; not for the first state
 * when it is paused (nothing moved yet). Runs until cancelled.
 */
suspend fun savePlaces(playing: Flow<Boolean>, everyMs: Long = PLACE_EVERY_MS, save: suspend () -> Unit) {
    var first = true
    playing.distinctUntilChanged().collectLatest { on ->
        val wasFirst = first
        first = false
        if (on) {
            while (true) {
                delay(everyMs)
                save()
            }
        } else if (!wasFirst) {
            save()
        }
    }
}

package app.lyrify.player

import app.lyrify.huddle.SONG_FILE_SCHEME
import app.lyrify.library.SongRef
import app.lyrify.stats.StartedBy
import kotlin.random.Random

/** "Repeat": one setting for the whole app, kept in `playback.json`. */
enum class Repeat { OFF, ALL, ONE }

/**
 * One song in a queue. [uid] is the item's own for the queue's life (reorders, Shuffle, Undo); [sourceIndex] its place in
 * the list the queue came from, null for songs added with Play next or Add to queue, till one is tapped at the friend's
 * whose queue it is ([QueueBook.playAlong]); [playNext] while a Play next song still waits its turn; [suggested] when a
 * suggestion put it there, not the user (v4); [placed] once the user moved, added or put back that suggestion: it stays as
 * the others are picked again. On a song no suggestion put there it says that others chose it, in a Camp ([theirs]).
 */
data class QueueItem(
    val uid: Long,
    val song: SongRef,
    val sourceIndex: Int? = null,
    val playNext: Boolean = false,
    val suggested: Suggested? = null,
    val placed: Boolean = false,
) {
    /** A Camp put this song here and others chose it: a friend, its host or Autoplay. Until the user adds it or plays it next. */
    val theirs: Boolean get() = placed && suggested == null
}

/**
 * What put a song in a queue without the user picking it: Autoplay after the queue's end, Smart shuffle among its songs,
 * or Keep this mood after the song playing (KJB 4.2).
 */
enum class Suggested { AUTOPLAY, SMART_SHUFFLE, MOOD }

/** The Shuffle button's steps: off, Shuffle, Smart shuffle (Smart shuffle option A, user 2026-11-22). */
enum class ShuffleStep { OFF, SHUFFLE, SMART }

/**
 * A queue: its songs in play order, each song once (by path), the [index] of the current one and the [positionMs] in it,
 * the list it came from ([source]), and the user's [name] for it (Rename; null shows the source and [startedAt], see
 * [queueNames]). While shuffled, [unshuffled] keeps the order before, by uid, so turning Shuffle off restores it.
 * [startedAt] is when it was made, [updatedAt] when it last played or was left, wall-clock millis. [smart]: Smart shuffle
 * is on, so suggestions are mixed in among its songs (only while shuffled). [mood]: Keep this mood is on, from the song
 * at that path (its seed, KJB 4.2): songs like it come right after the song playing, picked again as the user keeps or
 * skips them. [takenOut]: the paths of the songs the user removed, but for those Undo put back; not in the file.
 */
data class Queue(
    val id: String,
    val source: QueueSource,
    val items: List<QueueItem>,
    val index: Int = 0,
    val positionMs: Long = 0,
    val name: String? = null,
    val unshuffled: List<Long>? = null,
    val updatedAt: Long = 0,
    val startedAt: Long = 0,
    val smart: Boolean = false,
    val mood: String? = null,
    val takenOut: Set<String> = emptySet(),
) {
    val shuffled: Boolean get() = unshuffled != null

    /** Where the Shuffle button stands for this queue: Smart shuffle is Shuffle with suggestions mixed in ([smart]). */
    val shuffleStep: ShuffleStep
        get() = when {
            !shuffled -> ShuffleStep.OFF
            smart -> ShuffleStep.SMART
            else -> ShuffleStep.SHUFFLE
        }

    val current: QueueItem? get() = items.getOrNull(index)

    /** The paths suggestions leave alone here: the queue's own songs, and those the user took out of it. */
    val notToSuggest: Set<String> get() = items.mapTo(HashSet(takenOut)) { it.song.path }

    /** Whether [item] is a suggestion (v4): one a suggestion put here, or a song of a list KJB suggested, not one added to it. */
    fun suggests(item: QueueItem): Boolean = item.suggested != null || (source.kind == SourceKind.SUGGESTIONS && item.sourceIndex != null)

    /** Whether the user did not choose [item]: others did, in a Camp or as a friend's own here, or a suggestion they did not place. */
    fun othersChose(item: QueueItem): Boolean = item.theirs || source.kind == SourceKind.HUDDLE && item.sourceIndex != null || suggests(item) && !item.placed

    /** Whether this queue came from the place [other] names: the same kind and key, whatever the name says now. */
    fun from(other: QueueSource): Boolean = source.kind == other.kind && source.key == other.key
}

/**
 * Whether [queue] is the queue of the Camp live now ([liveCamp], its id): it keeps the Camp's order and plays as Repeat
 * off, so nothing offers Shuffle, Repeat or Keep this mood on it. Once that Camp is over it is a queue like any other.
 */
fun onLiveCamp(queue: Queue?, liveCamp: String?): Boolean = queue?.source?.let { it.kind == SourceKind.CAMP && it.key == liveCamp } == true

/**
 * The kind of list the play log keeps for a play of [item] in [queue], begun [by]: the queue's, but a Camp's for a song
 * others chose there ([QueueItem.theirs]), unless the user picked it now, and this phone's own picked songs where nobody
 * else chose it: any other song of a Camp's queue once that Camp is over ([liveCamp], [onLiveCamp]), and in a friend's
 * queue one that isn't theirs (added here, or a suggestion: no [QueueItem.sourceIndex]).
 */
fun loggedKind(queue: Queue, item: QueueItem, by: StartedBy, liveCamp: String?): SourceKind = when {
    item.theirs && by != StartedBy.PICKED -> SourceKind.CAMP
    queue.source.kind == SourceKind.CAMP -> if (onLiveCamp(queue, liveCamp)) SourceKind.CAMP else SourceKind.PICKED
    queue.source.kind == SourceKind.HUDDLE -> if (item.sourceIndex != null) SourceKind.HUDDLE else SourceKind.PICKED
    else -> queue.source.kind
}

/** A change that may have moved the queue left into Recent ([toRecent]), for the one-time "Your last queue is in Recent". */
data class Switched(val book: QueueBook, val toRecent: Boolean)

/** Songs added to queue [queueId]: [added] new ones (their [uids], for Undo), [already] that were there. */
data class Added(val book: QueueBook, val queueId: String, val added: Int, val already: Int, val uids: List<Long>)

/** A queue's songs before an edit, for Undo ([QueueBook.restore]). */
data class Edited(val book: QueueBook, val queueId: String, val before: List<QueueItem>)

/**
 * [queue] deleted from [book]: kept with its place in Saved ([saved]) or Recent ([at]), among all queues ([order],
 * which names count by), and among the pinned ones ([pinnedAt], null when it was not pinned), for Undo
 * ([QueueBook.undelete]).
 */
data class Deleted(val book: QueueBook, val queue: Queue, val saved: Boolean, val at: Int, val order: Int, val pinnedAt: Int? = null)

/** Queues deleted together (Clear all, Delete or Keep selected), each with what its Undo needs, in the order they went. */
data class Cleared(val book: QueueBook, val gone: List<Deleted>)

/**
 * [item] left queue [queueId] from [at]; [order] is the order Shuffle off restores then, by uid (the queue's own while
 * not shuffled; a song added while shuffled is not in it); [queueGone] when it was the last one and the queue went with it.
 */
data class Removed(val book: QueueBook, val queueId: String, val item: QueueItem, val at: Int, val queueGone: Boolean, val order: List<Long> = emptyList())

/**
 * Every queue KJB keeps: the one playing ([currentId]), Recent (newest first, at most [MAX_RECENT]) and the kept queues
 * ([saved]: made with New queue or by an import, or kept with Keep in 3.0.0; newest first, no cap), which the screens
 * list with Recent ([others]), never as a part of their own. Pure: each operation gives a new book, and
 * player/PlayerCore.kt keeps the latest. Queue ids and item uids come from counters kept with the book, so they never
 * repeat. [jumps] counts the user's moves inside or between queues (a tap, Resume, Play from start): on each new count
 * the player goes to the current queue's [Queue.index] and [Queue.positionMs]; a song changing by itself does not
 * count. [leftJumps] counts those of them an edit made by taking the queue's song out (Remove from queue, the trash):
 * the player keeps a next song it already went on to. Neither count is stored. [pinned] queues (4.1.1) are kept queues
 * the Queues page shows on top, in a part of their own, and Clear all leaves; each is in [saved] too.
 */
data class QueueBook(
    val queues: List<Queue> = emptyList(),
    val currentId: String? = null,
    val recent: List<String> = emptyList(),
    val saved: List<String> = emptyList(),
    val nextId: Long = 1,
    val nextUid: Long = 1,
    val jumps: Long = 0,
    val pinned: List<String> = emptyList(),
    val leftJumps: Long = 0,
) {
    val current: Queue? get() = currentId?.let(::queue)

    fun queue(id: String): Queue? = queues.firstOrNull { it.id == id }

    /**
     * Every queue but the one playing, as every list shows them under it (the Queues page, the Queue sheet, Add to, the
     * car): the last played or left first, each once. Recent and the kept queues ([saved]) are one list on screen, so a
     * queue kept with Keep before it went (3.0.0) still shows, and stays until it is deleted.
     */
    val others: List<Queue>
        get() = (recent + saved).distinct().filter { it != currentId }.mapNotNull(::queue).sortedByDescending { it.updatedAt }

    /** The queue playing first, then [others]. */
    val listed: List<Queue> get() = listOfNotNull(current) + others

    /**
     * A tap on [songs]`[start]` in a list from [source]: a new queue of the list as shown, starting at the tapped song (an
     * album's wrapped round from it, [made]), every time, also in the list the playing queue came from (user 2026-11-24).
     * The queue left goes to Recent with its place and its Play next songs ([switchTo]), or stays in Saved at its place.
     */
    fun play(songs: List<SongRef>, start: Int, source: QueueSource, now: Long): Switched {
        val song = songs.getOrNull(start) ?: return Switched(this, toRecent = false)
        val (book, queue) = made(source, songs, song.path, now, shuffle = null)
        return book.switchTo(queue.id, now)
    }

    /**
     * A friend's song from [positionMs] (Huddle's Play from the top, and a Camp's), in that friend's one queue
     * ([source], user 2026-11-25): playing or in Recent, it plays again with [song] where it is in it, else added at its
     * end ([addTo]), under the friend's name and key as you see them now; with none, a new queue of the song. Their queue
     * from before 4.1 counts too, keyed by the friend's id and their play's time. A friend's song has its place among
     * theirs ([QueueItem.sourceIndex]), also when the user had added it. The queue left goes to Recent as from a tap ([switchTo]).
     */
    fun playAlong(song: SongRef, positionMs: Long, source: QueueSource, now: Long): Switched {
        val before = source.key.removePrefix("friend:") + ":"
        val theirs = (listOfNotNull(currentId) + recent).firstOrNull { id -> queue(id)?.let { it.from(source) || (it.source.kind == source.kind && it.source.key.startsWith(before)) } == true }
        val moved = if (theirs == null) {
            play(listOf(song), 0, source, now)
        } else {
            val added = addTo(theirs, listOf(song))!!.book.edit(theirs) { queue ->
                val place = if (source.kind == SourceKind.HUDDLE) queue.items.maxOf { it.sourceIndex ?: -1 } + 1 else null
                queue.copy(source = source, items = queue.items.map { if (it.song.path == song.path) it.copy(sourceIndex = it.sourceIndex ?: place) else it })
            }
            added.jumpTo(theirs, added.queue(theirs)!!.items.indexOfFirst { it.song.path == song.path }, now)
        }
        return moved.copy(book = moved.book.place(moved.book.current!!.index, positionMs))
    }

    /** A list header's Shuffle: a new queue from [source] in a random order, the old one kept in Recent. */
    fun shuffle(songs: List<SongRef>, source: QueueSource, random: Random, now: Long): Switched {
        if (songs.isEmpty()) return Switched(this, toRecent = false)
        val (book, queue) = made(source, songs, startPath = null, now, shuffle = random)
        return book.switchTo(queue.id, now)
    }

    /**
     * Play next: [songs] go right after the current song and after the Play next songs still waiting, in their order. A
     * song already in the queue moves there instead of being added twice; the current song stays where it is. Without a
     * queue, a new one is made of [songs] ([picked]). Null when nothing changed.
     */
    fun playNext(songs: List<SongRef>, picked: QueueSource, now: Long): Edited? {
        val queue = current ?: return startWith(songs, picked, now)?.let { Edited(it.book, it.book.currentId!!, emptyList()) }
        val nowPath = queue.current?.song?.path
        val want = songs.distinctBy { it.path }.filter { it.path != nowPath }
        if (want.isEmpty()) return null
        val paths = want.map { it.path }.toSet()
        val currentUid = queue.current?.uid
        val kept = queue.items.filter { it.uid == currentUid || it.song.path !in paths }
        val index = kept.indexOfFirst { it.uid == currentUid }
        var at = index + 1
        while (at < kept.size && kept[at].playNext) at++
        val added = want.mapIndexed { i, song -> QueueItem(nextUid + i, song, playNext = true) }
        val items = kept.take(at) + added + kept.drop(at)
        val edited = edit(queue.id) { it.copy(items = items, index = items.indexOfFirst { item -> item.uid == currentUid }.coerceAtLeast(0)) }
        return Edited(edited.copy(nextUid = nextUid + added.size), queue.id, queue.items)
    }

    /**
     * [songs] at the end of queue [queueId], in their order, without the ones it holds already: a queue never holds a song
     * twice; a suggestion among those stays where it is, placed by the user from then on, and so does a song others chose
     * ([QueueItem.theirs]), the user's own from then on. A queue that is not playing changes and nothing else does. Null
     * when there is no such queue.
     */
    fun addTo(queueId: String, songs: List<SongRef>): Added? {
        val queue = queue(queueId) ?: return null
        val all = songs.distinctBy { it.path }
        val paths = all.mapTo(HashSet()) { it.path }
        val held = queue.items.placed(paths).map { if (it.theirs && it.song.path in paths) it.copy(placed = false) else it }
        val have = queue.items.map { it.song.path }.toSet()
        val add = all.filterNot { it.path in have }
        if (add.isEmpty()) return Added(edit(queueId) { it.copy(items = held) }, queueId, added = 0, already = all.size, uids = emptyList())
        val items = add.mapIndexed { i, song -> QueueItem(nextUid + i, song) }
        val uids = items.map { it.uid }
        val book = edit(queueId) { it.copy(items = held + items, unshuffled = it.unshuffled?.plus(uids)) }
        return Added(book.copy(nextUid = nextUid + items.size), queueId, add.size, all.size - add.size, uids)
    }

    /**
     * A live Camp's queue [queueId] as the Camp goes on (player/CampPart.kt): its song playing, then exactly the Camp's
     * [next] song, or none. An earlier copy of [next] moves there (a queue never holds a song twice), the songs after the
     * one playing that the Camp no longer plays next go, and the song playing keeps its place. A mood kept there
     * ([Queue.mood]) is off: the songs are the Camp's. Each of the two says at once whether others chose it ([theirs],
     * [QueueItem.theirs]), so it does too once the Camp is over, also the suggestion playing as it started. Null when
     * nothing changes.
     */
    fun campNext(queueId: String, next: SongRef?, theirs: (SongRef) -> Boolean): QueueBook? {
        val queue = queue(queueId) ?: return null
        val playing = queue.current ?: return null
        val moved = queue.items.firstOrNull { it.uid != playing.uid && it.song.path == next?.path }
        val kept = queue.items.take(queue.index + 1).filter { it !== moved }
        val added = next?.takeIf { it.path != playing.song.path && moved == null }?.let { QueueItem(nextUid, it) }
        val items = (kept + listOfNotNull(moved ?: added)).map { if (it.uid == playing.uid || it.song.path == next?.path) it.copy(suggested = null, placed = theirs(it.song)) else it }
        if (items == queue.items && queue.mood == null) return null
        val uids = items.mapTo(HashSet()) { it.uid }
        val book = edit(queueId) { it.copy(items = items, index = kept.lastIndex, unshuffled = it.unshuffled?.filter { uid -> uid in uids }?.plus(listOfNotNull(added?.uid)), mood = null) }
        return if (added == null) book else book.copy(nextUid = nextUid + 1)
    }

    /**
     * A Camp's [songs], the one it names now first, played on with here at its End (5.2): those after the song playing
     * ([campPlaysOn]) go where Play next puts them ([picked] without a queue), but none waits as one: the user picked none.
     * Others chose those at [theirs] ([QueueItem.theirs]).
     */
    fun campEnd(songs: List<SongRef>, theirs: Set<String>, picked: QueueSource, now: Long): QueueBook {
        val book = playNext(campPlaysOn(songs, current?.current?.song?.path), picked, now)?.book ?: this
        return book.campOver(book.currentId ?: return this, songs, theirs)
    }

    /**
     * A Camp's [songs] left at its End (5.2): at the end of its queue from [source] in Recent that is not playing, each once,
     * else a new queue of them at the front of Recent. Others chose those at [theirs]. The queue playing stays as it is, the
     * Camp's own too (its host on its own in it), and so does one the user saved.
     */
    fun campLeft(songs: List<SongRef>, source: QueueSource, now: Long, theirs: Set<String> = emptySet()): QueueBook {
        queues.lastOrNull { it.from(source) && it.id != currentId && it.id in recent }?.let { return addTo(it.id, songs)!!.book.campOver(it.id, songs, theirs) }
        if (songs.isEmpty()) return this
        val (made, queue) = made(source, songs, startPath = null, now, shuffle = null)
        val book = made.campOver(queue.id, songs, theirs)
        val kept = recentKept(listOf(queue.id) + recent) { book.queue(it)?.items?.size ?: 0 }
        return book.copy(recent = kept).dropped(recent.toSet() - kept.toSet(), evenCurrent = false)
    }

    /**
     * The song playing carried on into a new queue from [source] (a Camp's start, 5.1): the same item, so the player goes on
     * with it and loads nothing ([QueueBridge.sync]). The queue left goes to Recent as from a tap, its copy of the song under
     * a new uid, so no uid is in two queues. Null with no song playing.
     */
    fun adopt(source: QueueSource, now: Long): Switched? {
        val old = current ?: return null
        val item = old.current ?: return null
        val left = edit(old.id) { queue -> queue.copy(items = queue.items.map { if (it.uid == item.uid) it.copy(uid = nextUid) else it }, unshuffled = queue.unshuffled?.map { if (it == item.uid) nextUid else it }) }
        val queue = Queue("q$nextId", source, listOf(item), positionMs = old.positionMs, updatedAt = now, startedAt = now)
        return left.copy(queues = left.queues + queue, nextId = nextId + 1, nextUid = nextUid + 1).switchTo(queue.id, now)
    }

    /** Add to queue: [songs] at the end of the queue playing now; without one, a new queue of them ([picked]). */
    fun addToCurrent(songs: List<SongRef>, picked: QueueSource, now: Long): Added? {
        val id = currentId ?: return startWith(songs, picked, now)?.let { switched ->
            val queue = switched.book.current!!
            Added(switched.book, queue.id, queue.items.size, already = 0, uids = queue.items.map { it.uid })
        }
        return addTo(id, songs)
    }

    /**
     * "New queue" in Add to: a saved queue named [name] (null keeps the source's name) holding [songs], waiting; playback
     * is not touched. Its source is its own, so a tap in that list never lands in it.
     */
    fun newQueue(name: String?, songs: List<SongRef>, source: QueueSource, now: Long): Switched? {
        if (songs.isEmpty()) return null
        val own = source.copy(key = "${source.key}#q$nextId")
        val (book, queue) = made(own, songs, startPath = null, now, shuffle = null)
        return Switched(book.edit(queue.id) { it.copy(name = name?.trim()?.takeIf(String::isNotEmpty)) }.copy(saved = listOf(queue.id) + saved), toRecent = false)
    }

    /** Drag to reorder: the song at [from] moves to [to]; the current song stays current. */
    fun move(queueId: String, from: Int, to: Int): QueueBook {
        val queue = queue(queueId) ?: return this
        if (from == to || from !in queue.items.indices || to !in queue.items.indices) return this
        val currentUid = queue.current?.uid
        val items = queue.items.placed(setOf(queue.items[from].song.path)).toMutableList().apply { add(to, removeAt(from)) }
        return edit(queueId) { it.copy(items = items, index = items.indexOfFirst { item -> item.uid == currentUid }.coerceAtLeast(0)) }
    }

    /**
     * Swipe to remove, or "Remove from queue": the song leaves the queue only. Removing the current song makes the next
     * one current, from its start. The last song takes the queue with it. Null when there is no such song.
     */
    fun remove(queueId: String, uid: Long): Removed? {
        val queue = queue(queueId) ?: return null
        val at = queue.items.indexOfFirst { it.uid == uid }
        if (at < 0) return null
        val item = queue.items[at]
        val items = queue.items.filterIndexed { i, _ -> i != at }
        if (items.isEmpty()) return Removed(dropped(setOf(queueId), evenCurrent = true), queueId, item, at, queueGone = true)
        val current = at == queue.index
        val index = when {
            at < queue.index -> queue.index - 1
            current -> queue.index.coerceAtMost(items.lastIndex)
            else -> queue.index
        }
        val book = edit(queueId) {
            it.copy(items = items, index = index, positionMs = if (current) 0 else it.positionMs, unshuffled = it.unshuffled?.minus(uid), takenOut = it.takenOut + item.song.path)
        }
        val moved = if (current && queueId == currentId) book.copy(jumps = jumps + 1, leftJumps = leftJumps + 1) else book
        return Removed(moved, queueId, item, at, queueGone = false, order = queue.unshuffled ?: queue.items.map { it.uid })
    }

    /**
     * Undo of a remove: [item] back among its neighbours in [order], the order Shuffle off restored when it left
     * ([Removed.order]): right before the first song after it there that the queue still holds, else (none, or one dragged
     * above the songs before it) right after the last one before it, the song playing, and the Play next and mood's songs
     * after it, as [moodAhead] puts them. So it is where it would be had it never left, whether or not Shuffle was turned
     * on or off, or songs played next, since. That goes for the queue while it is not shuffled, else for that order, the
     * song going back at [at] in the queue. A song not in [order] goes back at [at] only. Played next or added again
     * since, the song stays there once. The song current since stays current.
     */
    fun putBack(queueId: String, item: QueueItem, at: Int, order: List<Long> = emptyList()): QueueBook {
        val queue = queue(queueId) ?: return this
        val i = order.indexOf(item.uid)
        val before = order.take(i.coerceAtLeast(0)).toSet()
        val after = if (i < 0) emptySet() else order.drop(i + 1).toSet()
        val back = setOf(item.song.path)
        if (queue.items.any { it.uid == item.uid || (it.song.path == item.song.path && it.uid !in before && it.uid !in after) }) return edit(queueId) { it.copy(items = it.items.placed(back)) }
        val next = queue.items.indexOfFirst { it.uid in after }
        val last = queue.items.indexOfLast { it.uid in before } + 1
        val place = when {
            queue.unshuffled != null || i < 0 -> at.coerceIn(0, queue.items.size)
            next >= last -> next
            else -> maxOf(last, queue.index + 1).let { p -> p + queue.items.drop(p).takeWhile { it.playNext || it.suggested == Suggested.MOOD }.size }
        }
        val items = (queue.items.take(place) + item + queue.items.drop(place)).placed(back)
        val unshuffled = queue.unshuffled?.let { uids ->
            if (i < 0) uids else uids.toMutableList().apply { add(uids.indexOfFirst { it in after }.takeIf { it >= 0 } ?: (uids.indexOfLast { it in before } + 1), item.uid) }
        }
        return edit(queueId) { it.copy(items = items, index = if (place <= it.index) it.index + 1 else it.index, unshuffled = unshuffled, takenOut = it.takenOut - back) }
    }

    /** Undo of Play next: the songs as they were [before]; the song current since stays current. */
    fun restore(queueId: String, before: List<QueueItem>): QueueBook {
        val queue = queue(queueId) ?: return this
        if (before.isEmpty()) return this
        val currentUid = queue.current?.uid
        val index = before.indexOfFirst { it.uid == currentUid }.takeIf { it >= 0 } ?: queue.index.coerceAtMost(before.lastIndex)
        return edit(queueId) { it.copy(items = before, index = index) }
    }

    /**
     * Undo of an add, or a controller's remove: the songs with [uids] leave queue [queueId]; the current song stays
     * current, or when it went, the next one is current from its start.
     */
    fun removeUids(queueId: String, uids: Collection<Long>): QueueBook {
        val queue = queue(queueId) ?: return this
        val currentUid = queue.current?.uid
        val items = queue.items.filterNot { it.uid in uids }
        if (items.isEmpty()) return dropped(setOf(queueId), evenCurrent = true)
        val kept = items.indexOfFirst { it.uid == currentUid }
        val index = kept.takeIf { it >= 0 } ?: queue.index.coerceAtMost(items.lastIndex)
        return edit(queueId) { it.copy(items = items, index = index, positionMs = if (kept >= 0) it.positionMs else 0, unshuffled = it.unshuffled?.minus(uids.toSet())) }
    }

    /** "Keep" (3.0.0, gone from the screens since): a recent queue moves to the kept ones, where it never drops off. */
    fun keep(queueId: String): QueueBook {
        if (queue(queueId) == null || queueId in saved) return this
        return copy(recent = recent - queueId, saved = listOf(queueId) + saved)
    }

    /** "Rename"; a blank name changes nothing. */
    fun rename(queueId: String, name: String): QueueBook {
        val trimmed = name.trim().takeIf(String::isNotEmpty) ?: return this
        return edit(queueId) { it.copy(name = trimmed) }
    }

    /** "Delete": only the queue goes, never the songs; the queue playing is never deleted. */
    fun delete(queueId: String): QueueBook = if (queueId == currentId) this else dropped(setOf(queueId), evenCurrent = false, evenSaved = true)

    /** [delete] with what Undo needs; null when nothing goes (the queue playing, or none of that id). */
    fun deleted(queueId: String): Deleted? {
        val queue = queue(queueId)?.takeIf { queueId != currentId } ?: return null
        val inSaved = queueId in saved
        return Deleted(delete(queueId), queue, inSaved, (if (inSaved) saved else recent).indexOf(queueId), queues.indexOf(queue), pinned.indexOf(queueId).takeIf { it >= 0 })
    }

    /**
     * Undo of [deleted]: exactly that queue back at its place in Saved or Recent, among the pinned ones when it was
     * pinned, and among the queues; nothing when it is back already. Undo never takes another queue: when Recent filled
     * again meanwhile, it holds one past [MAX_RECENT] until the next queue joining it ages the oldest out, as Recent
     * always does.
     */
    fun undelete(deleted: Deleted): QueueBook {
        val queue = deleted.queue
        if (queue(queue.id) != null) return this
        val back = copy(
            queues = queues.toMutableList().apply { add(deleted.order.coerceIn(0, size), queue) },
            pinned = deleted.pinnedAt?.let { at -> pinned.toMutableList().apply { add(at.coerceIn(0, size), queue.id) } } ?: pinned,
        )
        if (deleted.saved) return back.copy(saved = saved.toMutableList().apply { add(deleted.at.coerceIn(0, size), queue.id) })
        return back.copy(recent = recent.toMutableList().apply { add(deleted.at.coerceIn(0, size), queue.id) })
    }

    /**
     * "Pin" (a queue's More on the Queues page): kept as a Saved queue is, so it never drops off Recent's end, and
     * [pinned], so it shows on top and Clear all leaves it. Never the queue playing, which has no Pin.
     */
    fun pin(queueId: String): QueueBook {
        if (queue(queueId) == null || queueId == currentId || queueId in pinned) return this
        return copy(recent = recent - queueId, saved = listOf(queueId) + (saved - queueId), pinned = pinned + queueId)
    }

    /**
     * "Unpin": back to Recent, no longer kept, at its place there by when it last played or was left. Unpin never takes
     * another queue: with Recent full, it holds one past [MAX_RECENT] until the next queue joining it ages the oldest
     * out, as Undo of a Delete does.
     */
    fun unpin(queueId: String): QueueBook {
        val queue = queue(queueId)?.takeIf { queueId in pinned && queueId != currentId } ?: return this
        val at = recent.indexOfFirst { (queue(it)?.updatedAt ?: 0) < queue.updatedAt }.takeIf { it >= 0 } ?: recent.size
        return copy(pinned = pinned - queueId, saved = saved - queueId, recent = recent.toMutableList().apply { add(at, queueId) })
    }

    /** What "Clear all" deletes: every queue listed under the one playing ([others]) but the pinned ones. */
    val clearable: List<String> get() = others.map { it.id }.filterNot { it in pinned }

    /** What "Keep selected" deletes: every queue listed under the one playing ([others]) but [ids], pinned ones too. */
    fun keepOnly(ids: Set<String>): List<String> = others.map { it.id }.filterNot { it in ids }

    /** [deleted] for each of [ids] in turn, the queue playing never; null when nothing goes. */
    fun deletedAll(ids: Collection<String>): Cleared? =
        ids.fold(Cleared(this, emptyList())) { done, id -> done.book.deleted(id)?.let { Cleared(it.book, done.gone + it) } ?: done }.takeIf { it.gone.isNotEmpty() }

    /** Undo of [deletedAll]: each queue back where it was, the last deleted first, so every place is as it was. */
    fun undeleteAll(cleared: Cleared): QueueBook = cleared.gone.asReversed().fold(this) { book, gone -> book.undelete(gone) }

    /** "Resume": switches to [queueId] at its saved song and position. */
    fun resume(queueId: String, now: Long): Switched {
        if (queueId == currentId || queue(queueId) == null) return Switched(this, toRecent = false)
        return switchTo(queueId, now).let { it.copy(book = it.book.copy(jumps = it.book.jumps + 1)) }
    }

    /** "Play from start": switches to [queueId] (if it is not playing) and starts at its first song. */
    fun playFromStart(queueId: String, now: Long): Switched {
        if (queue(queueId)?.items?.isEmpty() != false) return Switched(this, toRecent = false)
        return jumpTo(queueId, 0, now)
    }

    /** A tap on the song at [index] of queue [queueId], playing or not: that queue plays from that song. */
    fun jump(queueId: String, index: Int, now: Long): Switched {
        val queue = queue(queueId) ?: return Switched(this, toRecent = false)
        if (index !in queue.items.indices) return Switched(this, toRecent = false)
        return jumpTo(queueId, index, now)
    }

    /**
     * Shuffle on the queue playing: on, the current song goes first and plays on from where it is, the Play next songs
     * still waiting right after it in their order, then every other song, before it or after it, in a random order (3.1;
     * before, the songs before it stayed above it); off, the order before comes back, with songs added meanwhile at the
     * end and Play next songs still waiting right after the current one. Off from Smart shuffle, its suggestions still to
     * come leave first; one playing stays, right after the song that played before it. A Camp's queue keeps the Camp's
     * order while that Camp is live ([liveCamp], its id; spec 2.7); once it is over, that queue shuffles like any other.
     */
    fun toggleShuffle(random: Random, liveCamp: String? = null): QueueBook {
        val queue = current?.takeUnless { onLiveCamp(it, liveCamp) } ?: return this
        val playing = queue.current ?: return this
        val currentUid = playing.uid
        val unshuffled = queue.unshuffled
        if (unshuffled != null && queue.items.drop(queue.index + 1).any { it.suggested == Suggested.SMART_SHUFFLE }) {
            return unsuggest(queue.id, Suggested.SMART_SHUFFLE).toggleShuffle(random, liveCamp)
        }
        if (unshuffled == null) {
            val (waiting, rest) = queue.items.filterNot { it.uid == currentUid }.partition { it.playNext }
            val items = listOf(playing) + waiting + rest.shuffled(random)
            return edit(queue.id) { it.copy(items = items, index = 0, unshuffled = queue.items.map { item -> item.uid }) }
        }
        val byUid = queue.items.associateBy { it.uid }
        val known = unshuffled.toSet()
        val restored = unshuffled.mapNotNull(byUid::get)
        val extras = queue.items.filterNot { it.uid in known }
        val suggestion = playing.takeIf { it.suggested != null && it.uid !in known }
        var list = restored + extras.filterNot { it.playNext || it === suggestion }
        if (suggestion != null) {
            val before = queue.items.take(queue.index).lastOrNull { it.uid in known }?.uid
            val place = list.indexOfFirst { it.uid == before } + 1
            list = list.take(place) + suggestion + list.drop(place)
        }
        val at = list.indexOfFirst { it.uid == currentUid }
        val items = list.take(at + 1) + extras.filter { it.playNext } + list.drop(at + 1)
        return edit(queue.id) { it.copy(items = items, index = items.indexOfFirst { item -> item.uid == currentUid }, unshuffled = null, smart = false) }
    }

    /**
     * The Shuffle button's next step on the queue playing: Off to Shuffle ([toggleShuffle]), Shuffle to Smart shuffle (the
     * order stays, suggestions come in as it plays), Smart shuffle to Off (the suggestions still to come leave, the order
     * before comes back). A Camp's queue keeps the Camp's order while that Camp is live ([liveCamp]).
     */
    fun cycleShuffle(random: Random, liveCamp: String? = null): QueueBook {
        val queue = current?.takeUnless { onLiveCamp(it, liveCamp) } ?: return this
        return if (queue.shuffleStep == ShuffleStep.SHUFFLE) edit(queue.id) { it.copy(smart = true) } else toggleShuffle(random, liveCamp)
    }

    /** Smart shuffle back to plain Shuffle on the queue playing (its Undo): its suggestions still to come leave, the order stays. */
    fun plainShuffle(): QueueBook {
        val queue = current?.takeIf { it.shuffleStep == ShuffleStep.SMART } ?: return this
        return unsuggest(queue.id, Suggested.SMART_SHUFFLE).edit(queue.id) { it.copy(smart = false) }
    }

    /**
     * Suggestions into queue [queueId], marked [by]: each song of [songs] right after the item with the uid it names (a
     * song after the same item in their order), none the queue holds already, none after an item that is gone.
     */
    fun suggest(queueId: String, songs: List<Pair<Long, SongRef>>, by: Suggested): QueueBook {
        val queue = queue(queueId) ?: return this
        val held = queue.items.mapTo(HashSet()) { it.song.path }
        val uids = queue.items.mapTo(HashSet()) { it.uid }
        val wanted = songs.filter { (after, song) -> after in uids && held.add(song.path) }
        if (wanted.isEmpty()) return this
        val coming = wanted.withIndex().groupBy({ it.value.first }) { QueueItem(nextUid + it.index, it.value.second, suggested = by) }
        val currentUid = queue.current?.uid
        val items = queue.items.flatMap { listOf(it) + coming[it.uid].orEmpty() }
        return edit(queueId) { it.copy(items = items, index = items.indexOfFirst { item -> item.uid == currentUid }.coerceAtLeast(0)) }.copy(nextUid = nextUid + wanted.size)
    }

    /**
     * Keep this mood on [song] of a list: a new queue of that song alone, keeping its mood ([Queue.mood]), from [source]
     * ([moodSource]); the queue left goes to Recent as from a tap.
     */
    fun keepMood(song: SongRef, source: QueueSource, now: Long): Switched {
        val switched = play(listOf(song), 0, source, now)
        val id = switched.book.currentId ?: return switched
        return switched.copy(book = switched.book.edit(id) { it.copy(mood = song.path) })
    }

    /**
     * Keep this mood on the song playing: its queue keeps its songs and its place, and keeps the song's mood. A Camp's
     * queue keeps the Camp's order while that Camp is live ([liveCamp]), as with Shuffle ([toggleShuffle]).
     */
    fun moodOn(liveCamp: String? = null): QueueBook {
        val queue = current?.takeUnless { onLiveCamp(it, liveCamp) } ?: return this
        val path = queue.current?.song?.path ?: return this
        return edit(queue.id) { it.copy(mood = path) }
    }

    /** Stop keeping the mood: the mood's songs still to come leave the queue playing, which goes on with its own. */
    fun moodOff(): QueueBook {
        val queue = current?.takeIf { it.mood != null } ?: return this
        return unsuggest(queue.id, Suggested.MOOD).edit(queue.id) { it.copy(mood = null) }
    }

    /**
     * The mood's songs to come in queue [queueId] picked again: the first [keep] of them stay (the next song, or none), the
     * others leave, and [songs] come after the ones kept (when none is, after the song playing and the Play next songs
     * still waiting), none the queue holds.
     */
    fun moodAhead(queueId: String, songs: List<SongRef>, keep: Int): QueueBook {
        val queue = queue(queueId) ?: return this
        val coming = queue.items.drop(queue.index + 1).filter { it.suggested == Suggested.MOOD }
        val kept = coming.take(keep)
        val book = removeUids(queueId, coming.drop(keep).map { it.uid })
        // With none kept, after the Play next songs still waiting, as Play next puts its own.
        val after = kept.lastOrNull()?.uid ?: queue.items.drop(queue.index).takeWhile { it === queue.current || it.playNext }.lastOrNull()?.uid ?: return book
        return book.suggest(queueId, songs.map { after to it }, Suggested.MOOD)
    }

    /**
     * The suggestions marked [by] still to come in queue [queueId] leave it, those the user placed too when [evenPlaced];
     * the song playing stays, even one of them.
     */
    fun unsuggest(queueId: String, by: Suggested, evenPlaced: Boolean = true): QueueBook {
        val queue = queue(queueId) ?: return this
        val gone = queue.items.drop(queue.index + 1).filter { it.suggested == by && (evenPlaced || !it.placed) }.mapTo(HashSet()) { it.uid }
        return if (gone.isEmpty()) this else removeUids(queueId, gone)
    }

    /**
     * The player moved to the song [uid] by itself (the song before ended, or Next): it is current, from its start. The
     * song already current (the player loading the queue at its place) keeps its place, and only stops waiting as a Play
     * next song.
     */
    fun at(uid: Long, now: Long): QueueBook {
        val queue = current ?: return this
        val index = queue.items.indexOfFirst { it.uid == uid }
        if (index < 0) return this
        if (index == queue.index) return if (queue.current?.playNext == true) edit(queue.id) { it.copy(items = it.items.unmarked(index)) } else this
        return edit(queue.id) { it.copy(items = it.items.unmarked(index), index = index, positionMs = 0, updatedAt = now) }
    }

    /**
     * Where the queue playing is now (saved on every song start, every pause and every 10 s while playing). With [at],
     * when the player said so: a word older than the queue's own place ([Queue.updatedAt]) changes nothing, a newer one
     * becomes its place.
     */
    fun place(index: Int, positionMs: Long, at: Long? = null): QueueBook {
        val queue = current ?: return this
        if (index !in queue.items.indices || (at != null && at < queue.updatedAt)) return this
        if (index == queue.index && positionMs == queue.positionMs) return this
        return edit(queue.id) { it.copy(index = index, positionMs = positionMs.coerceAtLeast(0), updatedAt = at ?: it.updatedAt) }
    }

    /**
     * After a library read: songs found again at a new path ([find]: moved or renamed on the same volume) take it, and
     * songs no longer on the phone leave the saved queues that are not playing (other queues skip them quietly). A saved
     * queue left empty goes.
     */
    fun refresh(find: (SongRef) -> SongRef?): QueueBook {
        val empty = mutableSetOf<String>()
        val queues = queues.map { queue ->
            val dropMissing = queue.id in saved && queue.id != currentId
            val currentUid = queue.current?.uid
            val items = queue.items.mapNotNull { item ->
                val found = find(item.song)
                when {
                    found == null -> if (dropMissing) null else item
                    // A friend's song kept since stays by its card's address under the player.
                    queue.id == currentId && item.song.path.startsWith("$SONG_FILE_SCHEME://") -> item
                    found != item.song -> item.copy(song = found)
                    else -> item
                }
            }.distinctBy { it.song.path }
            if (items.isEmpty()) empty += queue.id
            if (items == queue.items) queue else {
                val index = items.indexOfFirst { it.uid == currentUid }.takeIf { it >= 0 } ?: queue.index.coerceAtMost((items.size - 1).coerceAtLeast(0))
                val kept = items.map { it.uid }.toSet()
                queue.copy(items = items, index = index, positionMs = if (items.getOrNull(index)?.uid == currentUid) queue.positionMs else 0, unshuffled = queue.unshuffled?.filter { it in kept })
            }
        }
        val book = if (queues == this.queues) this else copy(queues = queues)
        return if (empty.isEmpty()) book else book.dropped(empty.filterNot { it == currentId }.toSet(), evenCurrent = false, evenSaved = true)
    }

    /**
     * Songs the phone moved to its trash ([paths]) leave every queue: the one playing, Recent and Saved. A queue left
     * without songs goes, the one playing too. A queue whose current song went goes on at the next song left, from its
     * start, or with none after it at its first song. In the queue playing that is a jump ([jumps]); with no song after
     * it the player stops there (QueueBridge, as for any song playing that leaves).
     */
    fun forget(paths: Set<String>): QueueBook {
        val left = queues.associate { it.id to it.without(paths) }
        if (queues.all { left[it.id] === it }) return this
        val gone = left.filterValues { it == null }.keys
        val book = copy(queues = queues.map { left[it.id] ?: it }).dropped(gone, evenCurrent = true)
        val moved = current?.let { queue -> queue.id !in gone && queue.current?.song?.path in paths } == true
        return if (moved) book.copy(jumps = jumps + 1, leftJumps = leftJumps + 1) else book
    }

    // The steps the operations share

    /** Without a queue: a new one of [songs] from [source], loaded at its first song. */
    private fun startWith(songs: List<SongRef>, source: QueueSource, now: Long): Switched? {
        if (songs.isEmpty()) return null
        val (book, queue) = made(source, songs, startPath = null, now, shuffle = null)
        return book.switchTo(queue.id, now)
    }

    /**
     * A new queue of [songs] (each song once, the first of its copies kept), current at [startPath]'s song. An album
     * starts at that song instead: the album's songs after it, then round to those before it (user 2026-11-24).
     */
    private fun made(source: QueueSource, songs: List<SongRef>, startPath: String?, now: Long, shuffle: Random?): Pair<QueueBook, Queue> {
        val unique = songs.distinctBy { it.path }
        val ordered = unique.mapIndexed { i, song -> QueueItem(nextUid + i, song, sourceIndex = i) }
        val items = when {
            shuffle != null -> ordered.shuffled(shuffle)
            source.kind == SourceKind.ALBUM && startPath != null -> ordered.indexOfFirst { it.song.path == startPath }.coerceAtLeast(0).let { ordered.drop(it) + ordered.take(it) }
            else -> ordered
        }
        val queue = Queue(
            id = "q$nextId",
            source = source,
            items = items,
            index = startPath?.let { path -> items.indexOfFirst { it.song.path == path } }?.coerceAtLeast(0) ?: 0,
            unshuffled = if (shuffle != null) ordered.map { it.uid } else null,
            updatedAt = now,
            startedAt = now,
        )
        return copy(queues = queues + queue, nextId = nextId + 1, nextUid = nextUid + items.size) to queue
    }

    /**
     * These queues, made while the [kept] ones could not be read, with all of those: these keep their ids and uids, so the
     * player goes on, the kept ones get new ones. The one playing here plays on, and the kept one that was playing is left
     * for it as from a tap ([switchTo]); with none playing here, it plays. With nothing made here the kept ones stay as they
     * are; a queue made and deleted counts, as its Undo may still come.
     */
    fun over(kept: QueueBook, now: Long): QueueBook {
        if (this == QueueBook()) return kept
        val ids = kept.queues.withIndex().associate { (i, queue) -> queue.id to "q${nextId + i}" }
        val theirs = kept.queues.map { queue ->
            queue.copy(id = ids.getValue(queue.id), items = queue.items.map { it.copy(uid = nextUid + it.uid) }, unshuffled = queue.unshuffled?.map { nextUid + it })
        }
        val all = copy(
            queues = queues + theirs,
            currentId = kept.currentId?.let(ids::get),
            recent = recent + kept.recent.mapNotNull(ids::get),
            saved = saved + kept.saved.mapNotNull(ids::get),
            pinned = pinned + kept.pinned.mapNotNull(ids::get),
            nextId = nextId + kept.queues.size,
            nextUid = nextUid + kept.nextUid,
        )
        return currentId?.let { all.switchTo(it, now).book } ?: all
    }

    /**
     * [queueId] plays: the queue left goes to Recent at the front with its place (a saved one stays in Saved), whatever
     * list it came from (user 2026-11-24: two queues from one list both stay); Recent keeps what [recentKept] keeps, the
     * oldest going first. A book's queue left goes: `books.json` keeps its place, and the Books tab's Continue row goes
     * back to it.
     */
    private fun switchTo(queueId: String, now: Long): Switched {
        if (queue(queueId) == null) return Switched(this, toRecent = false)
        var recent = recent
        val drop = mutableSetOf<String>()
        val old = current
        var book = this
        if (old != null && old.id != queueId) {
            book = book.edit(old.id) { it.copy(updatedAt = now) }
            if (old.id !in saved && old.source.kind == SourceKind.BOOK) {
                drop += old.id
            } else if (old.id !in saved) {
                recent = listOf(old.id) + (recent - old.id)
            }
        }
        val kept = recentKept(recent - queueId) { queue(it)?.items?.size ?: 0 }
        drop += recent - kept.toSet()
        recent = kept
        book = book.copy(currentId = queueId, recent = recent).edit(queueId) { it.copy(updatedAt = now) }
        val toRecent = old != null && old.id != queueId && old.id in recent
        return Switched(book.dropped(drop - queueId, evenCurrent = false), toRecent)
    }

    /** Queue [queueId] plays (switched to, if it was not playing) from the song at [index], at its start. */
    private fun jumpTo(queueId: String, index: Int, now: Long): Switched {
        val moved = if (queueId == currentId) Switched(this, toRecent = false) else switchTo(queueId, now)
        val book = moved.book.edit(queueId) { it.copy(items = it.items.unmarked(index), index = index, positionMs = 0, updatedAt = now) }
        return moved.copy(book = book.copy(jumps = book.jumps + 1))
    }

    /** A Camp's [songs] in queue [queueId] once it is over: none waits as a Play next, and others chose those at [theirs] alone. */
    private fun campOver(queueId: String, songs: List<SongRef>, theirs: Set<String>): QueueBook {
        val paths = songs.mapTo(HashSet()) { it.path }
        return edit(queueId) { queue -> queue.copy(items = queue.items.map { if (it.suggested == null && it.song.path in paths) it.copy(playNext = false, placed = it.song.path in theirs) else it }) }
    }

    private fun edit(queueId: String, change: (Queue) -> Queue): QueueBook = copy(queues = queues.map { if (it.id == queueId) change(it) else it })

    /** [ids] removed everywhere; never a saved queue unless [evenSaved], never the current one unless [evenCurrent]. */
    private fun dropped(ids: Set<String>, evenCurrent: Boolean, evenSaved: Boolean = evenCurrent): QueueBook {
        val gone = ids.filter { (evenCurrent || it != currentId) && (evenSaved || it !in saved) }.toSet()
        if (gone.isEmpty()) return this
        return copy(
            queues = queues.filterNot { it.id in gone },
            currentId = currentId?.takeUnless { it in gone },
            recent = recent - gone,
            saved = saved - gone,
            pinned = pinned - gone,
        )
    }

    companion object {
        /** Recent keeps this many queues, the newest first (user 2026-11-24). */
        const val MAX_RECENT: Int = 25

        /** Recent keeps this many songs in all, its newest queue whatever its size (2026-11-24: queues.json stays small). */
        const val MAX_RECENT_SONGS: Int = 20_000
    }
}

/**
 * Of [recent] (queues or their ids, the newest first), the ones Recent keeps: at most [QueueBook.MAX_RECENT] queues and
 * [QueueBook.MAX_RECENT_SONGS] songs in all ([songs] of each), the oldest going first; the newest always stays. The
 * queue playing and the saved ones are not in it, so they never count. The same rule for a switch, a read and a restore.
 */
fun <T> recentKept(recent: List<T>, songs: (T) -> Int): List<T> {
    val total = recent.runningFold(0) { sum, queue -> sum + songs(queue) }.drop(1)
    return recent.take(minOf(QueueBook.MAX_RECENT, total.count { it <= QueueBook.MAX_RECENT_SONGS }.coerceAtLeast(1)))
}

/**
 * This queue without the songs at [paths]; null when none is left. Its current song gone, the next one left is current
 * from its start, or with none after it the first.
 */
private fun Queue.without(paths: Set<String>): Queue? {
    val kept = items.filterNot { it.song.path in paths }
    if (kept.size == items.size) return this
    if (kept.isEmpty()) return null
    val stays = current?.takeIf { it.song.path !in paths }
    val next = stays ?: items.drop(index + 1).firstOrNull { it.song.path !in paths }
    val uids = kept.mapTo(HashSet()) { it.uid }
    return copy(
        items = kept,
        index = next?.let { song -> kept.indexOfFirst { it.uid == song.uid } } ?: 0,
        positionMs = if (stays != null) positionMs else 0,
        unshuffled = unshuffled?.filter { it in uids },
    )
}

/** These items with the one at [index] no longer waiting as a Play next song: it is playing. */
private fun List<QueueItem>.unmarked(index: Int): List<QueueItem> =
    if (getOrNull(index)?.playNext == true) mapIndexed { i, item -> if (i == index) item.copy(playNext = false) else item } else this

/** These items with the suggestions among the songs at [paths] placed by the user ([QueueItem.placed]). */
private fun List<QueueItem>.placed(paths: Set<String>): List<QueueItem> =
    if (any { it.suggested != null && !it.placed && it.song.path in paths }) map { if (it.suggested != null && it.song.path in paths) it.copy(placed = true) else it } else this

/**
 * The names the queues show, by id: the user's name as given, else [made] (the list the queue came from and the time it
 * started, "Songs · 21:30"). A made name that another queue shows already, a user's name or an older queue's, takes the
 * first free number ("Songs · 21:30 2"), so two queues never read the same.
 */
fun queueNames(queues: List<Queue>, made: (Queue) -> String): Map<String, String> {
    val taken = queues.mapNotNull { it.name }.toMutableSet()
    val names = queues.mapNotNull { queue -> queue.name?.let { queue.id to it } }.toMap().toMutableMap()
    // Oldest first, so a queue keeps its name when a newer one comes from the same list in the same minute.
    queues.filter { it.name == null }.sortedWith(compareBy({ it.startedAt }, { it.id.length }, { it.id })).forEach { queue ->
        val base = made(queue)
        val name = if (base !in taken) base else generateSequence(2) { it + 1 }.map { "$base $it" }.first { it !in taken }
        taken += name
        names[queue.id] = name
    }
    return names
}

/**
 * Whether the song at [index] of [queue] continues an album in track order: the queue came from an album, Shuffle is
 * off, the song came from the album's list, and so did the one before it, as its predecessor there (an album's first
 * song counts, and so does its first song right after the last of its songs in the queue, as an album tapped at a song
 * wraps round). A Play next song, a song added at the end, or one moved out of place breaks it. The one rule behind
 * volume levelling's Auto mode (album gain) and "Keep albums gapless" (no crossfade inside an album).
 */
fun albumInOrder(queue: Queue, index: Int): Boolean {
    if (queue.source.kind != SourceKind.ALBUM || queue.shuffled) return false
    val item = queue.items.getOrNull(index) ?: return false
    val place = item.sourceIndex ?: return false
    val before = queue.items.getOrNull(index - 1) ?: return true
    return before.sourceIndex == place - 1 || (place == 0 && before.sourceIndex == queue.items.maxOf { it.sourceIndex ?: -1 })
}

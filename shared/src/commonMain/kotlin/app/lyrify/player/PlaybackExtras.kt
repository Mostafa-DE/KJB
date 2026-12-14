@file:kotlin.jvm.JvmName("PlaybackExtrasShared")

package app.lyrify.player

import app.lyrify.library.SongRef
import kotlin.math.pow
import kotlin.math.roundToInt

/** The Speed sheet's chips; its slider moves in steps of 0.05 ([SPEED_STEPS_PER_X] to 1×) from the first to the last. */
val SPEEDS: List<Float> = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
const val SPEED_STEPS_PER_X: Int = 20

/** The pitch slider, in semitones. */
val SEMITONES: IntRange = -6..6

/**
 * "Speed": how fast songs play, with their pitch kept ([keepPitch]) or set in [semitones] from the speed's own (a song
 * played faster sounds higher; 0 leaves it so).
 */
data class Speed(val speed: Float = 1f, val keepPitch: Boolean = true, val semitones: Int = 0) {
    /** The pitch the player gets: 1 when kept, else the speed's own moved by [semitones]. */
    val pitch: Float get() = if (keepPitch) 1f else speed * 2f.pow(semitones / 12f)

    /** Whether the player shows its speed chip: anything that does not sound as the song does. */
    val shows: Boolean get() = speed != 1f || (!keepPitch && semitones != 0)

    /** [speed] in steps of 0.05 from 0.5 to 2, [semitones] within [SEMITONES]. */
    fun normalised(): Speed = copy(
        speed = ((speed * SPEED_STEPS_PER_X).roundToInt() / SPEED_STEPS_PER_X.toFloat()).coerceIn(SPEEDS.first(), SPEEDS.last()),
        semitones = semitones.coerceIn(SEMITONES),
    )
}

/**
 * A bookmark: a spot in a song, with the user's note (maybe empty). [id] is its own for good. [addedAt] is when it was
 * made (ms since 1970), 0 for one made before KJB kept that (3.1.1 and earlier): Tools > Bookmarks lists the newest first.
 */
data class Bookmark(val id: Long, val positionMs: Long, val note: String, val addedAt: Long = 0)

/**
 * A bookmark with the song it is in: a list of a book's bookmarks holds several parts. A book's list may show a bookmark
 * elsewhere than it is kept (its file gone or found as another part): then [stored] is it as kept, to change or remove.
 */
data class SongMark(val song: SongRef, val mark: Bookmark, val stored: SongMark? = null)

/** "Repeat a part": the part of the song at [path] from [startMs] (A) to [endMs] (B), in whole seconds, that loops. */
data class AbPart(val path: String, val startMs: Long, val endMs: Long)

/**
 * What KJB keeps per song: its own speed ("This song only"), its place (Remember my place, the oldest first) and its
 * bookmarks (in time order); the [usual] speed of every other song; and the part repeating, if any. Songs are known as
 * queues, Favourites and the play log know them ([SongRef]): by path, with MediaStore's id as a hint ([ids]), so a moved
 * file is found again when the library next loads ([refresh]) and its state follows it.
 */
data class SongState(
    val usual: Speed = Speed(),
    val speeds: Map<String, Speed> = emptyMap(),
    val places: Map<String, Long> = emptyMap(),
    val bookmarks: Map<String, List<Bookmark>> = emptyMap(),
    val part: AbPart? = null,
    val nextBookmarkId: Long = 1,
    /** MediaStore's id of each song kept here, by path: a hint only, as in [SongRef]. */
    val ids: Map<String, Long> = emptyMap(),
) {
    /** The speed the song at [path] plays at: its own, else the usual one. */
    fun speedOf(path: String?): Speed = path?.let(speeds::get) ?: usual

    /** The bookmarks of the song at [path], in time order. */
    fun bookmarksOf(path: String?): List<Bookmark> = path?.let(bookmarks::get).orEmpty()

    /** [change] applied to the speed [song] plays at: its own when it has one, else the usual one. */
    fun withSpeed(song: SongRef?, change: (Speed) -> Speed): SongState {
        val own = song?.path?.let(speeds::get)
        if (song == null || own == null) return copy(usual = change(usual).normalised())
        return copy(speeds = speeds + (song.path to change(own).normalised())).known(song)
    }

    /**
     * "This song only" switched [on] for [song]: the speed set now becomes the song's own, and the usual speed goes back
     * to [usualBefore] (what it was when the sheet opened); off, the song plays at the usual speed again. At most
     * [MAX_SPEEDS] songs keep their own speed; the oldest go first.
     */
    fun thisSongOnly(song: SongRef, on: Boolean, usualBefore: Speed): SongState = when {
        !on -> copy(speeds = speeds - song.path).known(song)
        song.path in speeds -> this
        else -> copy(speeds = (speeds + (song.path to usual)).entries.toList().takeLast(MAX_SPEEDS).associate { it.key to it.value }, usual = usualBefore.normalised()).known(song)
    }

    /**
     * A bookmark at [positionMs] (to the second) in [song], with [note] trimmed, made at [addedAt]; the new bookmark too.
     * Null when the song has [MAX_BOOKMARKS_PER_SONG] already, or all songs together [MAX_BOOKMARKS].
     */
    fun withBookmark(song: SongRef, positionMs: Long, note: String, addedAt: Long = 0): Pair<SongState, Bookmark>? {
        if (bookmarksOf(song.path).size >= MAX_BOOKMARKS_PER_SONG || bookmarks.values.sumOf { it.size } >= MAX_BOOKMARKS) return null
        val mark = Bookmark(nextBookmarkId, wholeSeconds(positionMs.coerceAtLeast(0)), note.trim().take(MAX_NOTE), addedAt)
        val list = (bookmarksOf(song.path) + mark).sortedWith(compareBy(Bookmark::positionMs, Bookmark::id))
        return copy(bookmarks = bookmarks + (song.path to list), nextBookmarkId = nextBookmarkId + 1).known(song) to mark
    }

    fun withoutBookmark(path: String, id: Long): SongState {
        val list = bookmarksOf(path)
        if (list.none { it.id == id }) return this
        val left = list.filterNot { it.id == id }
        return copy(bookmarks = if (left.isEmpty()) bookmarks - path else bookmarks + (path to left)).known(SongRef(path, ids[path]))
    }

    /** The bookmark [id] of the song at [path] with its note changed to [note], trimmed; its spot, id and time kept. */
    fun withNote(path: String, id: Long, note: String): SongState {
        val list = bookmarksOf(path)
        if (list.none { it.id == id }) return this
        return copy(bookmarks = bookmarks + (path to list.map { if (it.id == id) it.copy(note = note.trim().take(MAX_NOTE)) else it }))
    }

    /** The place kept for [song]: [positionMs], or none when null; at most [MAX_PLACES], the oldest go first. */
    fun withPlace(song: SongRef, positionMs: Long?): SongState {
        val others = places - song.path
        if (positionMs == null) return if (song.path in places) copy(places = others).known(song) else this
        // A map keeps its order: the place kept now goes last, and the oldest go once there are too many.
        return copy(places = (others + (song.path to positionMs)).entries.toList().takeLast(MAX_PLACES).associate { it.key to it.value }).known(song)
    }

    /**
     * After a library read: each song kept here found again by [find] (its path, then its id hint, as queues and
     * Favourites do). A song at a new path takes its state there; a song no longer on the phone leaves. The bookmarks of
     * a path that [stays] stay on it as they are, with its id hint, found elsewhere or gone.
     */
    fun refresh(stays: (String) -> Boolean = { false }, find: (SongRef) -> SongRef?): SongState {
        val kept = (places.keys + speeds.keys + bookmarks.keys + listOfNotNull(part?.path)).distinct()
        val now = kept.associateWith { path -> find(SongRef(path, ids[path])) }
        if (now.all { (path, found) -> found?.path == path && found.mediaStoreId == ids[path] }) return this
        val to: (String) -> String? = { path -> now[path]?.path }

        // In order; a song moved onto one that keeps a value of its own leaves that value as it is.
        fun <V> moved(map: Map<String, V>): Map<String, V> = buildMap {
            map.forEach { (path, value) ->
                val at = to(path) ?: return@forEach
                if (at != path && at in map && to(at) == at) return@forEach
                if (at !in this) put(at, value)
            }
        }
        val staying = bookmarks.keys.filterTo(HashSet(), stays)
        val marks = buildMap<String, List<Bookmark>> {
            bookmarks.forEach { (path, list) ->
                val at = path.takeIf { it in staying } ?: to(path) ?: return@forEach
                put(at, (get(at).orEmpty() + list).distinctBy(Bookmark::id).sortedWith(compareBy(Bookmark::positionMs, Bookmark::id)))
            }
        }
        val hints = ids.filterKeys { it in staying } + now.values.filterNotNull().mapNotNull { found -> found.mediaStoreId?.let { found.path to it } }
        val moved = copy(places = moved(places), speeds = moved(speeds), bookmarks = marks, part = part?.let { p -> to(p.path)?.let { p.copy(path = it) } })
        return moved.copy(ids = hints.filterKeys(moved::keeps))
    }

    /** Whether the song at [path] has anything kept here. */
    private fun keeps(path: String): Boolean = path in places || path in speeds || path in bookmarks || part?.path == path

    /** [song]'s id hint noted; only songs that keep anything keep a hint, so one left with nothing (or capped) lets it go. */
    private fun known(song: SongRef): SongState {
        val noted = song.mediaStoreId?.let { ids + (song.path to it) } ?: ids
        return copy(ids = noted.filterKeys(::keeps))
    }

    companion object {
        const val MAX_PLACES: Int = 300
        const val MAX_SPEEDS: Int = 300
        const val MAX_BOOKMARKS_PER_SONG: Int = 100
        const val MAX_BOOKMARKS: Int = 1_000
        const val MAX_NOTE: Int = 200
    }
}

/** [ms] down to the second. */
fun wholeSeconds(ms: Long): Long = ms / 1_000 * 1_000

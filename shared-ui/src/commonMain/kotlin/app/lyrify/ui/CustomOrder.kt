@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.lyrify.library.RECENTLY_ADDED_DAYS
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.arranged
import app.lyrify.library.displayTitle
import app.lyrify.library.nameLetter
import app.lyrify.library.needsPlays
import app.lyrify.library.songOrder
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.ListSort
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.SongList
import app.lyrify.settings.SortSongs
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_after
import app.lyrify.sharedui.lib_done
import app.lyrify.sharedui.lib_move_down
import app.lyrify.sharedui.lib_move_up
import app.lyrify.sharedui.lib_sort
import app.lyrify.sharedui.lib_sort_album
import app.lyrify.sharedui.lib_sort_artist
import app.lyrify.sharedui.lib_sort_date_added
import app.lyrify.sharedui.lib_sort_file_name
import app.lyrify.sharedui.lib_sort_last_played
import app.lyrify.sharedui.lib_sort_length
import app.lyrify.sharedui.lib_sort_play_count
import app.lyrify.sharedui.lib_sort_title
import app.lyrify.sharedui.lib_sort_way
import app.lyrify.sharedui.lib_sort_year
import app.lyrify.sharedui.lib_way_a_z
import app.lyrify.sharedui.lib_way_fewest
import app.lyrify.sharedui.lib_way_longest
import app.lyrify.sharedui.lib_way_most
import app.lyrify.sharedui.lib_way_newest
import app.lyrify.sharedui.lib_way_oldest
import app.lyrify.sharedui.lib_way_shortest
import app.lyrify.sharedui.lib_way_z_a
import app.lyrify.stats.SongPlays
import app.lyrify.stats.dateOf
import kotlin.coroutines.coroutineContext
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.abs
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// Custom order (user feedback 2026-11-13): Favourites' songs and every playlist list in their custom order by default,
// the order the rows' handles change. A handle (at the row's start, before the cover) dragged lifts its row at once with
// a tick, and only the handle reorders: the rest of the row scrolls the list (the owner's 4.2 report, fx15). The row then
// follows the finger, its neighbours slide out of its way with a light tick per place, and the list scrolls near its
// edges. TalkBack moves a song with "Move up" and "Move down". Each move is stored at once in playlists.json, as the whole
// order shown, which the backup carries as it is.

// Sort keys (features 2026-11-15, item 5): every list of songs, the Albums and the Artists tabs sort by more keys, each
// either way round, remembered per list in settings.json. Favourites' songs and the playlists keep their custom order
// as their own, first in their sheet; an album page its track order.

/**
 * [entries] (each a song, [song] of it, with what goes with it, such as its place in a playlist) in [sort]: their own
 * order (an album's tracks, the custom order) as they are; else by its key ([songOrder], [plays] by path), ties in
 * their own order.
 */
fun <T> inOrder(entries: List<T>, sort: ListSort, settings: LibrarySettings, plays: Map<String, SongPlays> = emptyMap(), favourited: Map<String, Long> = emptyMap(), song: (T) -> Song): List<T> {
    val key = sort.key ?: return entries
    return entries.sortedWith(compareBy(songOrder(key, settings, sort.reversed, plays, favourited), song))
}

/**
 * [inOrder] once the [plays] its key needs are read; null while they are not (null), so a list sorted by plays is never
 * shown first in the order of a list without any. The own order and the other keys need none.
 */
fun <T> inOrderOnce(entries: List<T>, sort: ListSort, settings: LibrarySettings, plays: Map<String, SongPlays>?, favourited: Map<String, Long> = emptyMap(), song: (T) -> Song): List<T>? {
    if (sort.key?.needsPlays == true && plays == null) return null
    return inOrder(entries, sort, settings, plays.orEmpty(), favourited, song)
}

/**
 * [entries] (each a song, [song] of it) in [sort], worked out off the main thread, as natural order compares names piece
 * by piece. The own order at once; a key's order once it and the plays it needs are ready, the order shown before
 * meanwhile (null before the first). [given]: the plays a list sorts by itself (Most played's in its period), else every
 * song's, read when the key needs them. [favourited]: Favourites' dates ([songOrder]).
 */
@Composable
fun <T> rememberInOrder(entries: List<T>, sort: ListSort, settings: LibrarySettings, given: Map<String, SongPlays>? = null, favourited: Map<String, Long> = emptyMap(), song: (T) -> Song): List<T>? {
    val read = rememberPlays(given == null && sort.key?.needsPlays == true)
    val plays = given ?: read
    val sorted by produceState<List<T>?>(null, entries, sort, settings, plays, favourited) {
        val ready = withContext(Dispatchers.Default) { inOrderOnce(entries, sort, settings, plays, favourited, song) }
        if (ready != null) value = ready
    }
    return if (sort.key == null) entries else sorted
}

/** Only the custom order shows the handles: it is the order they change. */
val ListSort.reorders: Boolean get() = key == null

/** A key's two ways round, each as the sort sheet says it: its first way, then the other ([SortSongs]). */
@HiddenFromObjC
enum class SortWays(val first: StringResource, val other: StringResource) {
    NAMES(Res.string.lib_way_a_z, Res.string.lib_way_z_a),
    TIMES(Res.string.lib_way_newest, Res.string.lib_way_oldest),
    COUNTS(Res.string.lib_way_most, Res.string.lib_way_fewest),
    LENGTHS(Res.string.lib_way_longest, Res.string.lib_way_shortest),
}

@HiddenFromObjC
val SortSongs.words: StringResource
    get() = when (this) {
        SortSongs.TITLE -> Res.string.lib_sort_title
        SortSongs.ARTIST -> Res.string.lib_sort_artist
        SortSongs.ALBUM -> Res.string.lib_sort_album
        SortSongs.YEAR -> Res.string.lib_sort_year
        SortSongs.RECENTLY_ADDED -> Res.string.lib_sort_date_added
        SortSongs.PLAY_COUNT -> Res.string.lib_sort_play_count
        SortSongs.LAST_PLAYED -> Res.string.lib_sort_last_played
        SortSongs.DURATION -> Res.string.lib_sort_length
        SortSongs.FILE_NAME -> Res.string.lib_sort_file_name
    }

@HiddenFromObjC
val SortSongs.ways: SortWays
    get() = when (this) {
        SortSongs.TITLE, SortSongs.ARTIST, SortSongs.ALBUM, SortSongs.FILE_NAME -> SortWays.NAMES
        SortSongs.YEAR, SortSongs.RECENTLY_ADDED, SortSongs.LAST_PLAYED -> SortWays.TIMES
        SortSongs.PLAY_COUNT -> SortWays.COUNTS
        SortSongs.DURATION -> SortWays.LENGTHS
    }

/** The list header's chip for [words] [reversed] or not on [ways]: "Year", or "Year · Oldest first". */
@Composable
fun sortChip(words: String, ways: SortWays, reversed: Boolean): String =
    if (reversed) stringResource(Res.string.lib_after, words, stringResource(ways.other)) else words

/** The chip of a song page in [sort], its own order called [own]. */
@Composable
fun sortChip(sort: ListSort, own: String): String = sort.key?.let { sortChip(stringResource(it.words), it.ways, sort.reversed) } ?: own

/** The sort sheet's "Order": the key's two [ways] round, the chosen one [reversed] or not. */
@Composable
fun SortWayChips(ways: SortWays, reversed: Boolean, onReversed: (Boolean) -> Unit) {
    SectionTitle(stringResource(Res.string.lib_sort_way), Modifier.padding(top = 16.dp, bottom = 8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.selectableGroup()) {
        listOf(false to ways.first, true to ways.other).forEach { (way, words) ->
            LyrifyChip(selected = reversed == way, onClick = { onReversed(way) }, role = Role.RadioButton) { Text(stringResource(words), maxLines = 1) }
        }
    }
}

/** The sorts a sheet offers: those by plays only where plays are kept ([UiFeatures.playCounts]). */
@Composable
fun songSorts(): List<SortSongs> {
    val plays = LocalUiGraph.current.features.playCounts
    return SortSongs.entries.filter { plays || !it.needsPlays }
}

/**
 * These settings for a phone that keeps no plays ([UiFeatures.playCounts]): a list left sorted by plays, as a backup of a
 * phone that keeps them can bring, has its default sort. Not Most played and Recently played, whose default is by plays:
 * that phone has neither.
 */
internal fun LibrarySettings.withoutPlays(): LibrarySettings {
    val defaults = LibrarySettings()
    val songs = songSort.needsPlays
    val albums = albumSort.needsPlays
    val artists = artistSort.needsPlays
    return copy(
        songSort = if (songs) defaults.songSort else songSort,
        songReversed = songReversed && !songs,
        albumSort = if (albums) defaults.albumSort else albumSort,
        albumReversed = albumReversed && !albums,
        artistSort = if (artists) defaults.artistSort else artistSort,
        artistReversed = artistReversed && !artists,
        listSorts = listSorts.filterValues { it.key?.needsPlays != true },
    )
}

/**
 * These settings as a phone with [features] shows them ([rememberLibraryUi]). A list stores its way round with the key this
 * has, so a stored sort by plays goes once its stand-in is turned round. A phone that looks no lyrics up knows of no
 * song's, so Show, which it doesn't offer, hides none there.
 */
internal fun LibrarySettings.shownWith(features: UiFeatures): LibrarySettings {
    val sorted = if (features.playCounts) this else withoutPlays()
    return if (features.lyricsLookup) sorted else sorted.copy(songFilter = LyricsFilter.ALL)
}

/** One choice of a few in a sort sheet: the chosen one on the brand's container with a check. */
@Composable
fun <T> SortSheet(title: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, onDismiss: () -> Unit, extra: @Composable () -> Unit = {}) {
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, footer = { LyrifyButton(stringResource(Res.string.lib_done), onDismiss, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY) }) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp).semantics { heading() })
        Column(Modifier.selectableGroup()) {
            options.forEach { (value, words) -> MenuRow(words, icon = null, onClick = { onSelect(value) }, selected = value == selected) }
        }
        extra()
    }
}

/**
 * A song page's sort sheet: its own order ([own], when [list] has one) first, then every key, and the way round of the
 * key chosen. A key chosen anew starts its first way round. [onSort] is given how to change the order the settings hold,
 * which a tap just before may have changed since [sort] was drawn.
 */
@Composable
fun ListSortSheet(list: SongList, sort: ListSort, own: String, onSort: ((ListSort) -> ListSort) -> Unit, onDismiss: () -> Unit) {
    val keys = (if (list.own) listOf<SortSongs?>(null) else emptyList()) + songSorts()
    SortSheet(
        stringResource(Res.string.lib_sort),
        keys.map { key -> key to (key?.let { stringResource(it.words) } ?: own) },
        sort.key,
        onSelect = { key -> onSort { if (key == it.key) it else ListSort(key) } },
        onDismiss = onDismiss,
    ) {
        sort.key?.let { key -> SortWayChips(key.ways, sort.reversed) { reversed -> onSort { if (it.key == null) it else it.copy(reversed = reversed) } } }
    }
}

/** A song page's order, remembered for its kind of page in settings.json, and how its sheet changes the one stored. */
@Composable
fun rememberListSort(ui: LibraryUi, list: SongList): Pair<ListSort, ((ListSort) -> ListSort) -> Unit> {
    val change = rememberSettingsChange()
    val features = LocalUiGraph.current.features
    return ui.settings.library.sortOf(list) to { turn ->
        change {
            val sort = turn(it.library.shownWith(features).sortOf(list))
            if (sort == it.library.sortOf(list)) it else it.copy(library = it.library.copy(listSorts = it.library.listSorts + (list to sort)))
        }
    }
}

/**
 * What [sort] gives once [plays] are ready (null: still read), worked out off the main thread, once, again when they or
 * [keys] change; the order shown before meanwhile, nothing (null) before the first. For the Albums and Artists tabs.
 */
@Composable
fun <T> rememberSorted(plays: Map<String, SongPlays>?, vararg keys: Any?, sort: (Map<String, SongPlays>) -> List<T>): List<T>? {
    val sorted by produceState<List<T>?>(null, plays, *keys) { plays?.let { value = withContext(Dispatchers.Default) { sort(it) } } }
    return sorted
}

/**
 * Each song's plays by its path while [needed] (a list sorted by plays), read again on each play logged; null until the
 * first read is done. None otherwise, so the other lists never wait for them.
 */
@Composable
fun rememberPlays(needed: Boolean): Map<String, SongPlays>? {
    val graph = LocalUiGraph.current
    val written by remember(graph) { graph.playsWritten }.collectAsState()
    val read by produceState<Map<String, SongPlays>?>(null, needed, written) { if (needed) value = graph.plays.everySong() }
    return if (needed) read else emptyMap()
}

// Headings: the Songs tab heads each run of songs by its sort.

/** When a song was added, as the Songs tab groups it in "Recently added". */
enum class AddedWhen { TODAY, THIS_WEEK, THIS_MONTH, EARLIER }

/**
 * A heading over the Songs tab's rows: the first letter by title or file name, the artist, the album, the year, when it
 * was added or last played; none by plays or length.
 */
sealed interface ListSection {
    /** A letter, or "#" for digits and nothing ([nameLetter]). */
    data class Letter(val letter: String) : ListSection

    /** An artist or album name; null for songs without one. */
    data class Name(val name: String?) : ListSection

    data class Added(val time: AddedWhen) : ListSection

    /** A year; null for songs without one. */
    data class Year(val year: Int?) : ListSection

    /** When last played; null for songs never played. */
    data class Played(val time: AddedWhen?) : ListSection

    /** No heading: the plays and the lengths run on without one. */
    data object None : ListSection
}

/** [song]'s heading under [sort], with "Recently added" and "Last played" by [now]'s day in [zone], the plays from [plays]. */
fun listSection(song: Song, sort: SortSongs, settings: LibrarySettings, now: Long, zone: TimeZone, plays: Map<String, SongPlays> = emptyMap()): ListSection = when (sort) {
    SortSongs.TITLE -> ListSection.Letter(nameLetter(displayTitle(song, settings)))
    SortSongs.FILE_NAME -> ListSection.Letter(nameLetter(song.fileName))
    SortSongs.ARTIST -> ListSection.Name(song.artist?.trim()?.takeIf(String::isNotEmpty))
    SortSongs.ALBUM -> ListSection.Name(song.album?.trim()?.takeIf(String::isNotEmpty))
    SortSongs.YEAR -> ListSection.Year(song.year)
    SortSongs.RECENTLY_ADDED -> ListSection.Added(song.addedAt?.let { sinceWhen(it, now, zone) } ?: AddedWhen.EARLIER)
    SortSongs.LAST_PLAYED -> ListSection.Played(plays[song.path]?.lastPlayedAt?.let { sinceWhen(it, now, zone) })
    SortSongs.PLAY_COUNT, SortSongs.DURATION -> ListSection.None
}

/** Whether [at] is today, this week, this month (the last 30 days) or earlier, by [now]'s day in [zone]. */
private fun sinceWhen(at: Long, now: Long, zone: TimeZone): AddedWhen {
    val today = dateOf(now, zone)
    val day = dateOf(at, zone)
    return when {
        day >= today -> AddedWhen.TODAY
        day >= today.minus(WEEK_DAYS - 1, DateTimeUnit.DAY) -> AddedWhen.THIS_WEEK
        day >= today.minus(RECENTLY_ADDED_DAYS - 1, DateTimeUnit.DAY) -> AddedWhen.THIS_MONTH
        else -> AddedWhen.EARLIER
    }
}

/** "This week": today and the six days before. */
private const val WEEK_DAYS = 7L

/** One of TalkBack's moves on a row in a custom order: its [words], and the place the song goes to. */
data class RowMove(val words: StringResource, val to: Int)

/** TalkBack's moves for the row at [place] of [size]: Move up unless it is the first, Move down unless it is the last. */
fun rowMoves(place: Int, size: Int): List<RowMove> = listOfNotNull(
    RowMove(Res.string.lib_move_up, place - 1).takeIf { place > 0 },
    RowMove(Res.string.lib_move_down, place + 1).takeIf { place < size - 1 },
)

/**
 * How far a list scrolls this frame while a held row is near its edges: back while the row's [top] is within [edge] px
 * of the list's [start], on while its [bottom] is within [edge] of its [end] (in both, a short list's, toward the one it
 * is deeper in), faster the deeper, up to [most] px once the row's middle is at that end (where the finger's [travel]
 * ends) and past it. Zero anywhere else, and a short list keeps such a place: an edge takes a third of it at most, and
 * leaves the row's own height between the two.
 */
fun edgeScroll(top: Float, bottom: Float, start: Float, end: Float, edge: Float, most: Float): Float {
    val near = minOf(edge, (end - start) / 3, (end - start - (bottom - top)) / 2).coerceAtLeast(0f)
    val deep = near + (bottom - top) / 2
    val up = start + near - top
    val down = bottom - (end - near)
    val depth = when {
        up > 0f && up >= down -> -(up / deep).coerceAtMost(1f)
        down > 0f -> (down / deep).coerceAtMost(1f)
        else -> 0f
    }
    // Cubed: slow near the edge's inner border for a move of a few places, the full speed for a long list only deep in it.
    return most * depth * depth * depth
}

/** How much of its speed the edge scroll has [nanos] after it started: from none to all over [SCROLL_RAMP_NS]. */
internal fun edgeRamp(nanos: Long): Float = (nanos.toFloat() / SCROLL_RAMP_NS).coerceIn(0f, 1f)

/**
 * A stored list in its custom order (a playlist's songs, Favourites' songs) as its page shows it. Each entry has a key of
 * its own that stays with it wherever it moves ([of]), so a song there twice never swaps rows with its copy. A move shows
 * at once ([arrange]) and is written in turn ([write]: one at a time, each the whole order shown, so what is stored ends
 * as what shows, whatever was written or removed meanwhile); it shows over the stored list until that changes, and one
 * that could not be stored gives way to the stored list again.
 */
@Stable
class OrderedEntries {
    private var stored: List<SongRef>? = null
    private var entries: List<SongRef> = emptyList()
    private var keys: List<Long> = emptyList()
    private var next = 0L
    private val writes = Mutex()

    /** Changes with each move shown or given up, so the page reading [of] shows it. */
    var version: Int by mutableIntStateOf(0)
        private set

    /** The entries to show while the stored list is [now] (a move not stored yet shows over it), and each one's key. */
    fun of(now: List<SongRef>): Pair<List<SongRef>, List<Long>> {
        if (now != stored) {
            keys = carried(entries, keys, now) { next++ }
            entries = now
            stored = now
        }
        return entries to keys
    }

    /** The entries at [places] (of those [of] gave), in their new order, take that order; it shows at once. Gives the songs to [write]. */
    fun arrange(places: List<Int>): List<SongRef> {
        val order = places.map { entries[it] to keys[it] }
        val now = arranged(entries.zip(keys), order) { it.first.path }
        entries = now.map { it.first }
        keys = now.map { it.second }
        version++
        return order.map { it.first }
    }

    /** Stores [order] once the writes before it are done, through [store] (true once stored); one not stored gives way to the stored list. */
    suspend fun write(order: List<SongRef>, store: suspend (List<SongRef>) -> Boolean): Boolean = writes.withLock {
        store(order).also { stored -> if (!stored) forget() }
    }

    private fun forget() {
        val now = stored ?: return
        keys = carried(entries, keys, now) { next++ }
        entries = now
        version++
    }
}

/** Keys for [now], carried over from [before] and its [keys]: each copy of a song keeps the key of the same copy before (the first the first's), and an entry new to the list gets [fresh]. */
fun carried(before: List<SongRef>, keys: List<Long>, now: List<SongRef>, fresh: () -> Long): List<Long> {
    val copies = HashMap<String, ArrayDeque<Long>>()
    before.forEachIndexed { at, ref -> copies.getOrPut(ref.path) { ArrayDeque() }.addLast(keys[at]) }
    return now.map { ref -> copies[ref.path]?.removeFirstOrNull() ?: fresh() }
}

/**
 * A song of a stored list as its page lists it (a playlist's songs, Favourites'): its [place] among the entries
 * [OrderedEntries.of] gave and its row's [key], that entry's. The key goes with the song wherever a sort puts it, so
 * a page's rows and their keys are always one list ([listedEntries]).
 */
data class ListedEntry(val place: Int, val song: Song, val key: String)

/**
 * The songs [found] among a stored list's entries (each with its place there), each with its row's key: its entry's in
 * [keys], the keys [OrderedEntries.of] gave with those entries. A page sorted by a key shows the songs sorted before
 * while the sort of a new list is worked out ([rememberInOrder]); those rows keep the keys they came with, never the
 * keys of the list now (KJB 3.1 crashed as a favourite was taken out while Favourites was sorted by a key: the songs
 * sorted before were keyed by place among the entries left, one place past them). A place past [keys] (never: the page
 * takes both from one list) keeps its song with a key of its own, never a crash.
 */
fun listedEntries(found: List<Pair<Int, Song>>, keys: List<Long>): List<ListedEntry> =
    found.map { (at, song) -> ListedEntry(at, song, keys.getOrNull(at)?.let { "entry $it" } ?: "place $at") }

/**
 * The place now of the song at [at] of the rows [shown]: its entry's place, found by its key, among [now], the page's
 * songs as the stored list is now; null once its entry has left. Rows sorted before (while the sort of a new list is
 * worked out, [rememberInOrder]) carry the places of the list then; a song taken out moves every later one up a place,
 * so the old place may be another song's now.
 */
fun placeNow(shown: List<ListedEntry>, now: List<ListedEntry>, at: Int): Int? =
    shown.getOrNull(at)?.let { row -> now.firstOrNull { it.key == row.key }?.place }

/**
 * A list of songs being put in another order by a row's handle, or by TalkBack ([move]). While a row is [held] the list
 * shows its songs in the drag's order ([shown]): the held row follows the finger, [offset] px from its place, and takes a
 * neighbour's place each time it passes half of it ([reorderStep], the queue's), with a [tick]. Each change of order
 * first [keepPlace]s the list, which would otherwise keep its first row on screen in view and jump. The [finger] moves the
 * row only as far as the list keeps it laid out ([follow], [travel] read as it is lifted); the list scrolling under it
 * near an edge moves it too ([ride]). Let go ([drop]), the row settles into its place and [store] gets the list's new
 * order (places in the list shown), which the page shows from then on ([OrderedEntries]).
 */
@Stable
class SongReorder(
    private val tick: () -> Unit = {},
    private val keepPlace: () -> Unit = {},
    private val travel: (key: Any) -> ClosedFloatingPointRange<Float>? = { null },
    private val store: (order: List<Int>) -> Unit = {},
) {
    internal val finger = FingerTravel()

    /** When the edge scroll last ticked, by its frame's time. */
    private var ticked: Long? = null

    /** The list as it was when the drag started: [order] and [held] are places in it. */
    private var base: List<Song> by mutableStateOf(emptyList())

    private var order: List<Int>? by mutableStateOf(null)

    /** The held row, by its place in the list when the drag started; null while none is. */
    var held: Int? by mutableStateOf(null)
        private set

    /** The held row's key (its entry's, which a move keeps): it stays lifted until it has settled. */
    var heldKey: Any? by mutableStateOf(null)
        private set

    var offset: Float by mutableFloatStateOf(0f)
        private set

    /** The places of [songs] in the order shown: a drag's, while [songs] is still the list it started on, else theirs. */
    fun shown(songs: List<Song>): List<Int> = order?.takeIf { base == songs } ?: songs.indices.toList()

    /** The handle of the row at [place] of [songs], keyed [key], is held. */
    fun start(songs: List<Song>, place: Int, key: Any) {
        base = songs
        order = songs.indices.toList()
        held = place
        heldKey = key
        offset = 0f
        finger.lift(travel(key))
        ticked = null
    }

    /** The finger moved [dy] px: the held row goes with it as far as the list keeps it laid out ([FingerTravel]). */
    fun follow(dy: Float, row: Float) = drag(finger.follow(dy), row)

    /** The held row moved [dy] px with the finger, each row [row] px tall: a tick a place it passes. */
    fun drag(dy: Float, row: Float) = repeat(step(dy, row)) { tick() }

    /** The list scrolled [dy] px under the held row at [nanos], its frame's time: a tick at most each [RIDE_TICK_NS]. */
    fun ride(dy: Float, row: Float, nanos: Long) {
        if (step(dy, row) > 0 && ticked?.let { nanos - it < RIDE_TICK_NS } != true) {
            tick()
            ticked = nanos
        }
    }

    /** The held row moved [dy] px from where it was: the places it passed. */
    private fun step(dy: Float, row: Float): Int {
        val place = held ?: return 0
        val now = order ?: return 0
        val at = now.indexOf(place)
        val (to, left) = reorderStep(at, now.size, offset + dy, row)
        if (to != at) {
            keepPlace()
            order = now.toMutableList().apply { add(to, removeAt(at)) }
        }
        offset = left
        return abs(to - at)
    }

    /**
     * The held row let go in [songs], the list as it is now: the list's new order (places in [songs]), stored, or null
     * when the row is back at its place or the list changed under it.
     */
    fun drop(songs: List<Song>): List<Int>? {
        val place = held ?: return null
        held = null
        val now = order?.takeIf { it.indexOf(place) != place && base == songs }
        order = null
        now?.let(store)
        return now
    }

    /** The row let go eases into its place, then lands. */
    suspend fun settle(spec: AnimationSpec<Float>) {
        val key = heldKey
        try {
            animate(offset, 0f, animationSpec = spec) { value, _ -> if (held == null && heldKey == key) offset = value }
        } finally {
            if (held == null && heldKey == key) {
                offset = 0f
                heldKey = null
            }
        }
    }

    /** TalkBack's Move up or Move down: the song at [from] of [size] goes to [to], stored at once. */
    fun move(from: Int, to: Int, size: Int) = store((0 until size).toMutableList().apply { add(to, removeAt(from)) })
}

/**
 * A page's [SongReorder] for its list [state] of [entries]: a tick for each place the finger passes ([SongReorder.ride]
 * has the list's own) and, while a row is held, the list scrolling near its edges ([edgeStep]) with the row staying
 * under the finger. A new order shows at once: [places] gives each row's place among the entries, read when the row is
 * let go, before anything can change them; then [store] stores the songs shown in their new order, in turn, and gives
 * what to say when it could not.
 */
@Composable
fun rememberSongReorder(state: LazyListState, entries: OrderedEntries, places: () -> List<Int>, store: suspend (order: List<SongRef>) -> Outcome?): SongReorder {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val toasts = LocalToasts.current
    val rows by rememberUpdatedState(places)
    val latest by rememberUpdatedState(store)
    val reorder = remember(state, haptics, entries) {
        SongReorder(
            tick = { haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) },
            keepPlace = state::keepPlace,
            travel = { state.layoutInfo.travel(it) },
            store = { order ->
                val at = rows()
                val songs = entries.arrange(order.map { at[it] })
                scope.launch {
                    var failed: Outcome? = null
                    entries.write(songs) { shown -> latest(shown).also { failed = it } == null }
                    failed?.let { toasts.say(it) }
                }
            },
        )
    }
    EdgeScroll(state, reorder.finger, { reorder.heldKey.takeIf { reorder.held != null } }, { reorder.offset }) { dy, row, nanos -> reorder.ride(dy, row, nanos) }
    return reorder
}

/** Keeps the list where it is through a change of its order, which would otherwise keep its first row in view and jump. */
internal fun LazyListState.keepPlace() = requestScrollToItem(firstVisibleItemIndex, firstVisibleItemScrollOffset)

/**
 * Where the row keyed [key] may be, from where it is: its middle within the [room]. Further, its place would leave the
 * rows the list lays out, and the list would drop the row from under the finger; the edge scroll reaches its most there
 * ([edgeStep]). A row lifted with its middle out of the room (most of it hidden) comes into it. Null when the row is not
 * laid out.
 */
internal fun LazyListLayoutInfo.travel(key: Any, pinned: Any? = null): ClosedFloatingPointRange<Float>? {
    val row = visibleItemsInfo.firstOrNull { it.key == key } ?: return null
    val middle = row.offset + row.size / 2f
    val room = room(pinned)
    // A sheet's rows show in its end padding too (a message's room): one lifted there stays under the finger.
    val end = maxOf(room.endInclusive, minOf(middle, room.endInclusive + afterContentPadding))
    return room.start - middle..end - middle
}

/**
 * The finger on a held row, every reorderable list's: it moves the row within its room ([lift], [travel]) and no
 * further, the row staying there till the finger is back; and it keeps how far it has headed back [up] since it was
 * lowest, and [down] since it was highest, so a row lifted in an edge scrolls toward it only once the finger heads that
 * way ([EdgeScroll]).
 */
@Stable
internal class FingerTravel {
    private var room: ClosedFloatingPointRange<Float>? = null

    /** Where the finger is, from where it lifted the row, down being more; and where the row is. */
    private var at = 0f

    private var moved = 0f

    private var lowest = 0f

    private var highest = 0f

    var up: Float by mutableFloatStateOf(0f)
        private set

    var down: Float by mutableFloatStateOf(0f)
        private set

    fun lift(room: ClosedFloatingPointRange<Float>?) {
        this.room = room
        at = 0f
        moved = 0f
        lowest = 0f
        highest = 0f
        up = 0f
        down = 0f
    }

    /** The finger moved [dy] px: how far the row goes with it. */
    fun follow(dy: Float): Float {
        val was = moved
        at += dy
        moved = room?.let { at.coerceIn(it) } ?: at
        lowest = maxOf(lowest, at)
        highest = minOf(highest, at)
        up = maxOf(up, lowest - at)
        down = maxOf(down, at - highest)
        return moved - was
    }
}

/**
 * Where a held row's middle may go: the room the list shows its rows in, from under the header keyed [pinned] once that is
 * pinned (else its content's start) to the end of the viewport less its padding. With the page at its top the header is
 * still further down, and the row lifted there has to get up to where it will be. Half a gap and a pixel inside it: the
 * row's place, at most half a row and the gap after it from the row, then stays among the rows the list lays out.
 */
internal fun LazyListLayoutInfo.room(pinned: Any?): ClosedFloatingPointRange<Float> {
    val top = (pinned?.let { header -> visibleItemsInfo.firstOrNull { it.key == header } }?.size ?: 0).toFloat()
    val inset = mainAxisItemSpacing / 2f + 1f
    return top + inset..maxOf(top + inset, viewportEndOffset - afterContentPadding - inset)
}

/**
 * While the row keyed [held] is held, [offset] px from its place, [state]'s list scrolls near the edges of its room
 * ([edgeStep]), the top one under the header keyed [pinned] (a queue page's buttons, pinned over its songs), toward an
 * edge only once the [finger] has headed that way by a touch slop: a row lifted in an edge, held still or taken the
 * other way, scrolls nothing. Each time it starts it ramps up ([edgeRamp]). The row stays under the finger: what the
 * list scrolls is its [ride] too, a place being its row and the gap to the next, at the frame's time. The list stops as
 * the row is let go, at either end, or once the row is out of the edges or, scrolled off by another finger, of sight.
 * Every reorderable list's: a custom order's ([rememberSongReorder]) and a queue's ([Reorder]).
 */
@Composable
internal fun EdgeScroll(state: LazyListState, finger: FingerTravel, held: () -> Any?, offset: () -> Float, pinned: Any? = null, ride: (dy: Float, row: Float, nanos: Long) -> Unit) {
    val density = LocalDensity.current
    val slop = LocalViewConfiguration.current.touchSlop
    val key = held()
    val holder by rememberUpdatedState(held)
    val shift by rememberUpdatedState(offset)
    val latest by rememberUpdatedState(ride)
    LaunchedEffect(state, key) {
        if (key == null) return@LaunchedEffect
        val edge = with(density) { SCROLL_EDGE.toPx() }
        val fastest = with(density) { SCROLL_FASTEST.toPx() }
        // This layout's step for the held row, at most [most] px; zero out of the edges, toward one the finger has not
        // headed for, or at the list's end that way.
        fun step(info: LazyListLayoutInfo, row: LazyListItemInfo, most: Float): Float {
            val dy = edgeStep(info, row, shift(), edge, most, pinned)
            return if (dy < 0f && finger.up >= slop && state.canScrollBackward || dy > 0f && finger.down >= slop && state.canScrollForward) dy else 0f
        }
        fun row(info: LazyListLayoutInfo) = info.visibleItemsInfo.firstOrNull { it.key == key }
        while (true) {
            // No frames till the row is in an edge the list can scroll toward, so a held row elsewhere lets the app idle.
            snapshotFlow { holder() != key || state.layoutInfo.let { info -> row(info)?.let { step(info, it, 1f) } ?: 0f } != 0f }.first { it }
            if (holder() != key) return@LaunchedEffect
            var last = withFrameNanos { it }
            val started = last
            while (true) {
                val now = withFrameNanos { it }
                // Read at once, not at the next composition: a frame after the row is let go would scroll the list on.
                if (holder() != key) return@LaunchedEffect
                val info = state.layoutInfo
                val row = row(info) ?: break
                val dy = step(info, row, fastest * (now - last) / 1_000_000_000f * edgeRamp(now - started))
                last = now
                if (dy == 0f) break
                val scrolled = try {
                    state.scrollBy(dy)
                } catch (e: CancellationException) {
                    // A move's keepPlace stops a scroll under way; the loop goes on unless it is the one stopped.
                    coroutineContext.ensureActive()
                    0f
                }
                if (scrolled != 0f) latest(scrolled, (row.size + info.mainAxisItemSpacing).toFloat(), now)
            }
        }
    }
}

/**
 * How far the list of [info] scrolls this frame for its held [row], [offset] px from its place ([edgeScroll]): near the
 * edges of the room the bars leave it ([room]), its most where the row's middle reaches them. The rows' offsets start
 * where the list's content does, after its padding at the start (the top bar: Compose places them that far down,
 * [LazyListLayoutInfo.viewportStartOffset] being minus it), so that room runs from 0, or under the header keyed [pinned]
 * over the rows, to the end of the viewport less the padding at the end (the Now bar and the dock). Never more than half
 * that room, however late a frame comes: past it the held row would leave the rows laid out, its drag with it.
 */
fun edgeStep(info: LazyListLayoutInfo, row: LazyListItemInfo, offset: Float, edge: Float, most: Float, pinned: Any? = null): Float {
    val at = row.offset + offset
    val room = info.room(pinned)
    return edgeScroll(at, at + row.size, room.start, room.endInclusive, edge, most.coerceAtMost((room.endInclusive - room.start) / 2))
}

/**
 * A row's drag handle (a 48 dp target at its start, before the cover): dragged any way, it lifts the song, at [place] of
 * [songs], with a tick at once, and moves it through [reorder] as the finger goes up or down. Only the handle reorders, so
 * a thumb scrolling by on the rest of the row never moves a song (the owner's 4.2 report, fx15). [row] is the row's
 * height in px. TalkBack has the row's Move up and Move down instead, so the handle is no stop of its own.
 */
@Composable
fun DragHandle(reorder: SongReorder, songs: List<Song>, place: Int, key: Any, row: () -> Float) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val list by rememberUpdatedState(songs)
    val at by rememberUpdatedState(place)
    val reduced = LocalReducedMotion.current
    val item = LocalPinnableContainer.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .testTag(HANDLE_TAG)
            .clearAndSetSemantics {}
            .pointerInput(reorder, key) {
                // The gesture also ends when its row leaves the list (scrolled away under another row held), so it
                // lets go only of a row it lifted. The list keeps the held one till it has landed, as a queue's.
                var lifted = false
                var kept: PinnableContainer.PinnedHandle? = null
                val letGo = {
                    if (lifted) {
                        lifted = false
                        reorder.drop(list)
                        val pin = kept
                        scope.launch {
                            try {
                                reorder.settle(motion(tween(Motion.SHORT_MS, easing = Motion.Standard), reduced))
                            } finally {
                                pin?.release()
                            }
                        }
                    }
                }
                detectDragGestures(
                    onDragStart = {
                        lifted = true
                        kept = item?.pin()
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        reorder.start(list, at, key)
                    },
                    onDragEnd = { letGo() },
                    onDragCancel = { letGo() },
                ) { _, amount -> reorder.follow(amount.y, row()) }
            },
    ) {
        Icon(painterOf(glyph(Glyph.DRAG_INDICATOR)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
    }
}

/**
 * How a row of a list being reordered moves: held ([lift] going to 1), it follows the finger above the others, a little
 * larger, on a [raised] fill with a shadow; the others slide out of its way, a held one never (it is under the finger).
 */
fun LazyItemScope.reorderMotion(reorder: SongReorder, key: Any, lift: State<Float>, raised: Color, reduced: Boolean, density: Density): Modifier {
    val held = reorder.heldKey == key
    val shadow = with(density) { LIFT.toPx() }
    val placement = if (held || reduced) null else spring(dampingRatio = 1f, stiffness = 300f, visibilityThreshold = IntOffset.VisibilityThreshold)
    return Modifier
        .animateItem(fadeInSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_IN_MS), placementSpec = placement, fadeOutSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_OUT_MS))
        .zIndex(if (held) 1f else 0f)
        .graphicsLayer {
            if (held) translationY = reorder.offset
            val up = lift.value
            scaleX = 1f + LIFT_SCALE * up
            scaleY = 1f + LIFT_SCALE * up
            shadowElevation = shadow * up
            shape = RowFillShape
        }
        .drawBehind {
            val up = lift.value
            if (up > 0f) drawOutline(RowFillShape.createOutline(size, layoutDirection, this), raised, alpha = up)
        }
}

/** The round check's test tag: TalkBack has it on the row, so device tests find it by this. */
const val CHECK_TAG: String = "song check"

/**
 * Within this of a list's edge a held row scrolls it, at most this fast a second (where the finger's travel ends): 500
 * queue rows (60 dp) in 6 seconds, 500 song rows (64 dp) in 6.4.
 */
internal val SCROLL_EDGE = 64.dp
internal val SCROLL_FASTEST = 5000.dp

/** While the edge scroll passes rows under a held row, a tick at most this often: one a place would buzz. */
internal const val RIDE_TICK_NS = 100_000_000L

/**
 * The edge scroll's time from none of its speed to all of it, as Android's AutoScrollHelper's: a move of two places
 * stops in time.
 */
internal const val SCROLL_RAMP_NS = 500_000_000L

/** The handle's test tag: it is no TalkBack stop, so device tests find it by this. */
const val HANDLE_TAG: String = "song handle"

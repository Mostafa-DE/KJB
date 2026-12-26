package app.lyrify.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.index_arabic
import app.lyrify.sharedui.index_cyrillic
import app.lyrify.sharedui.index_greek
import app.lyrify.sharedui.index_han
import app.lyrify.sharedui.index_handle
import app.lyrify.sharedui.index_japanese
import app.lyrify.sharedui.index_korean
import app.lyrify.sharedui.index_row_state
import app.lyrify.sharedui.index_strip
import app.lyrify.sharedui.lib_no_year
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.lyrify.library.Song
import app.lyrify.library.displayTitle
import app.lyrify.library.nameLetter
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.SortSongs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

// The index strip down the end of a long list (user feedback 2026-11-25 and 26, items 143 and 146; style B of
// handoff/scroll/preview-fastscroll-v1.html): # and A to Z with one stop after Z for each other script the list has, on a
// list sorted by name. Any other list (by year, date added, plays, or in its own order) gets the thumb instead, whose
// bubble says where the list is in full: the month and year, the year, or "120 of 636" (the owner, r3: "New" and "'26"
// made no sense).

/** What a row of a list is sorted by: a name, filed on the strip by its first letter ([nameLetter]); a year or a date (added, sent, played), said by the thumb's bubble. */
sealed interface IndexKey {
    data class Name(val name: String) : IndexKey

    data class Year(val year: Int?) : IndexKey

    data class Added(val at: Long?) : IndexKey
}

/** The other scripts the strip has one stop each for, after Z, in the order names sort in: [glyph] on the strip, [words] under it in the bubble. */
enum class StripScript(val glyph: String, val words: StringResource) {
    GREEK("Ω", Res.string.index_greek),
    CYRILLIC("Я", Res.string.index_cyrillic),
    ARABIC("ع", Res.string.index_arabic),
    KOREAN("한", Res.string.index_korean),
    JAPANESE("あ", Res.string.index_japanese),
    HAN("漢", Res.string.index_han),
}

/** What a stop of the strip stands for. */
sealed interface StopMark {
    /** "#" (digits, symbols, nothing) or a letter A to Z, accents aside ("É" is E, "Ø" is O). */
    data class Letter(val letter: String) : StopMark

    data class Script(val script: StripScript) : StopMark
}

/** A stop: its [mark], and the first item of its rows (null: the list has none, and a touch goes on to the next, [landing]). */
@Immutable
data class IndexStop(val mark: StopMark, val item: Int?)

/**
 * A list's rows as the strip sees them: its [stops] (none for a list not sorted by name, which gets the thumb), the
 * [size] items its [rows] take with the headings over them, and for each of those items the row it is or heads ([row])
 * and its stop ([stop]); for each row the [key] it was sorted by. The rows are the list's last items but a few
 * ([jumpItem]), and the [added] items of rows read at their end since, which it doesn't have yet.
 */
@Immutable
class ListIndex internal constructor(
    val stops: List<IndexStop>,
    val size: Int,
    val rows: Int,
    private val rowOf: IntArray,
    private val stopOf: IntArray,
    private val keyOf: List<IndexKey?>,
    val added: Int = 0,
) {
    /** This index while the list has [items] more at its end. */
    internal fun withAdded(items: Int): ListIndex = ListIndex(stops, size, rows, rowOf, stopOf, keyOf, items)

    /** The row the [item] of the rows' items is or heads, from 0; the first above them, the last below (the thumb over [added] rows: "120 of 120"). */
    fun row(item: Int): Int = if (size == 0) 0 else rowOf[item.coerceIn(0, size - 1)]

    /** The stop of the [item] of the rows' items (a row without one keeps the stop before it), the last one among the [added]; -1 above the rows, before any stop, or below them all. */
    fun stop(item: Int): Int = if (item < size + added) stopOf.getOrElse(item.coerceAtMost(size - 1)) { -1 } else -1

    /** How many of a list's [total] items are below the rows this has: [after], and the [added] ones once the list has them, as it is laid out only later in the frame they come in. */
    internal fun below(total: Int, after: Int): Int = if (total < size + added + after) after else after + added

    /** The key [row] was sorted by (null: none, its own order), for the thumb's bubble. */
    fun key(row: Int): IndexKey? = keyOf.getOrNull(row)
}

/**
 * The index of [rows] in their order, each sorted by [key] (null: its own order), with a heading before each row
 * [headed] says has one (the Songs tab's). A list of names has # and A to Z and the other scripts it has, in its own
 * order of them, the other way round when it runs Z to A; any other list, or one whose names have no stop at all (only
 * Hebrew ones, say), has no stops, and gets the thumb.
 */
fun <T> listIndex(rows: List<T>, headed: (Int) -> Boolean = { false }, key: (T) -> IndexKey?): ListIndex {
    val keys = rows.map(key)
    val marks = keys.map { (it as? IndexKey.Name)?.let { name -> nameMark(name.name) } }
    val heads = BooleanArray(rows.size) { headed(it) }
    val size = rows.size + heads.count { it }
    val starts = IntArray(rows.size)
    val rowOf = IntArray(size)
    var item = 0
    rows.indices.forEach { at ->
        starts[at] = item
        if (heads[at]) rowOf[item++] = at
        rowOf[item++] = at
    }
    val first = LinkedHashMap<StopMark, Int>()
    marks.forEachIndexed { at, mark -> if (mark != null && mark !in first) first[mark] = starts[at] }
    val letters = marks.filterIsInstance<StopMark.Letter>()
    // The other scripts in the list's own order of them: the phone's collation sorts them among themselves (Arabic first on
    // an Arabic phone), always after Z ([nameOrder]).
    val scripts = first.keys.filterIsInstance<StopMark.Script>()
    val order = when {
        first.isEmpty() -> emptyList()
        letters.isNotEmpty() && LATIN_STOPS.indexOf(letters.first()) > LATIN_STOPS.indexOf(letters.last()) -> scripts + LATIN_STOPS.reversed()
        else -> LATIN_STOPS + scripts
    }
    val stops = order.map { IndexStop(it, first[it]) }
    val stopOfMark = stops.withIndex().associate { it.value.mark to it.index }
    val stopOf = IntArray(size)
    var stop = -1
    rows.indices.forEach { at ->
        stop = marks[at]?.let { stopOfMark[it] } ?: stop
        val end = if (at + 1 < rows.size) starts[at + 1] else size
        for (it in starts[at] until end) stopOf[it] = stop
    }
    return ListIndex(stops, size, rows.size, rowOf, stopOf, keys)
}

/** The stops every list of names has, in their order: # first, then A to Z. */
private val LATIN_STOPS: List<StopMark> = listOf(StopMark.Letter("#")) + ('A'..'Z').map { StopMark.Letter(it.toString()) }

/** Latin letters with no plain letter inside them, filed under the one they sort with. */
private val LATIN_PLAIN = mapOf("Ø" to "O", "Æ" to "A", "Œ" to "O", "Ð" to "D", "Þ" to "T", "Ł" to "L", "ß" to "S")


/** The stop [name] files under: its heading's letter ([nameLetter]), or its script's; none for a script the strip has no stop for. */
private fun nameMark(name: String): StopMark? {
    val letter = nameLetter(name)
    if (letter == "#" || (letter.length == 1 && letter[0] in 'A'..'Z')) return StopMark.Letter(letter)
    LATIN_PLAIN[letter]?.let { return StopMark.Letter(it) }
    val script = when (nameScript(letter)) {
        NameScript.GREEK -> StripScript.GREEK
        NameScript.CYRILLIC -> StripScript.CYRILLIC
        NameScript.ARABIC -> StripScript.ARABIC
        NameScript.HANGUL -> StripScript.KOREAN
        NameScript.HIRAGANA, NameScript.KATAKANA -> StripScript.JAPANESE
        NameScript.HAN -> StripScript.HAN
        NameScript.OTHER -> null
    }
    return script?.let { StopMark.Script(it) }
}

/** What [song] files under on the strip when its list is in [sort] ([listSection]'s keys); nothing by plays, length or a list's own order. */
fun songIndexKey(song: Song, sort: SortSongs?, settings: LibrarySettings): IndexKey? = when (sort) {
    SortSongs.TITLE -> IndexKey.Name(displayTitle(song, settings))
    SortSongs.FILE_NAME -> IndexKey.Name(song.fileName)
    SortSongs.ARTIST -> song.artist?.let { IndexKey.Name(it) }
    SortSongs.ALBUM -> song.album?.let { IndexKey.Name(it) }
    SortSongs.YEAR -> IndexKey.Year(song.year)
    SortSongs.RECENTLY_ADDED -> IndexKey.Added(song.addedAt)
    SortSongs.PLAY_COUNT, SortSongs.LAST_PLAYED, SortSongs.DURATION, null -> null
}

/**
 * Whether a list is long enough for the strip: [LONG_SCREENS] windows of [viewportPx] or more, judged from the [shown]
 * items laid out over [spanPx] (a grid's lines among them) as if all [total] were as tall. Never before one is laid out.
 */
fun isLongList(total: Int, shown: Int, spanPx: Int, viewportPx: Int): Boolean =
    shown > 0 && spanPx > 0 && total.toLong() * spanPx >= LONG_SCREENS * viewportPx * shown

/** The stop of [count] under a finger [y] px down the stops' [length], the ends taking anything past them. */
fun stopAt(y: Float, length: Float, count: Int): Int = if (count <= 0 || length <= 0f) 0 else floor(y / length * count).toInt().coerceIn(0, count - 1)

/** Which stops are labelled when each has [per] dp and a label takes [line] dp: every one, else one in so many, the rest dots, so no two labels overlap. */
fun stopStep(per: Float, line: Float): Int = if (per <= 0f || per >= line) 1 else ceil(line / per).toInt()

/** Where a touch on stop [at] goes: that stop when it has rows, else the next one that has, else the last before it that has. */
fun landing(stops: List<IndexStop>, at: Int): Int =
    (at until stops.size).firstOrNull { stops[it].item != null } ?: (at downTo 0).firstOrNull { stops[it].item != null } ?: at

/** The list's item of the [item] of its rows' [size] items, the list holding [total] with [after] of them after the rows. */
fun jumpItem(total: Int, after: Int, size: Int, item: Int): Int = (total - after - size + item).coerceAtLeast(0)

/** The item of the rows' that is the list's [first] shown ([jumpItem] the other way); below 0 while the items above the rows show. */
fun listItem(first: Int, total: Int, after: Int, size: Int): Int = first - (total - after - size)

/** The item the handle at [fraction] of its way shows first, of [total] with [shown] of them on screen. */
fun handleItem(fraction: Float, total: Int, shown: Int): Int = (fraction.coerceIn(0f, 1f) * (total - shown).coerceAtLeast(0)).roundToInt()

/** How far along its way the handle is while the list shows [first] first ([handleItem] the other way). */
fun handleFraction(first: Int, total: Int, shown: Int): Float = if (total <= shown) 0f else (first.toFloat() / (total - shown)).coerceIn(0f, 1f)

/**
 * How far in from the list's end edge the strip sits, in px: past the navigation [bars] when they stand at that side
 * (three buttons on a phone on its side) and a [cutout] there, whichever reaches further. Never past Back's gesture
 * edge: the strip sits on it and keeps Back off itself instead ([LetterStrip]).
 */
fun stripEnd(bars: Int, cutout: Int): Int = maxOf(bars, cutout)

private const val LONG_SCREENS = 4L

/**
 * The index of [rows] ([headed] as [listIndex] has it), worked out off the main thread again when they or [keys] change;
 * null until the first rows' is. [rowKey]: what tells each row from the list's others, as its list's item keys do.
 */
@Composable
fun <T> rememberListIndex(rows: List<T>, vararg keys: Any?, headed: (Int) -> Boolean = { false }, rowKey: (T) -> Any?, key: (T) -> IndexKey?): ListIndex? {
    val indexed by produceState<IndexedRows<T>?>(null, rows, *keys) {
        value = IndexedRows(rows, withContext(Dispatchers.Default) { listIndex(rows, headed, key) })
    }
    // Until a page just read is in the index, its rows are known to be at the end: counted as above, they moved the thumb's words.
    // Every old row in its place by its key, as its own data may change meanwhile (a card opened, a length filled in) and a
    // playlist may hold its last song twice; the last one first, as any other change moves it.
    return remember(indexed, rows) {
        indexed?.takeUnless { it.had.isEmpty() && rows.isNotEmpty() }?.run {
            if (rows.size > had.size && rowKey(rows[had.lastIndex]) == rowKey(had.last()) && had.indices.all { rowKey(rows[it]) == rowKey(had[it]) }) index.withAdded((had.size until rows.size).sumOf { if (headed(it)) 2 else 1 }) else index
        }
    }
}

/** The rows [had] and their [index]. No data class: two of them are never compared row by row. */
private class IndexedRows<T>(val had: List<T>, val index: ListIndex)

/** The index of a song page's [songs] in their [sort] ([songIndexKey]), its rows keyed by path ([songRowKeys]). */
@Composable
fun rememberSongIndex(songs: List<Song>, sort: SortSongs?, settings: LibrarySettings): ListIndex? = rememberListIndex(songs, sort, settings, rowKey = { it.path }) { songIndexKey(it, sort, settings) }

/** What the strip reads of a lazy list or grid, and how it moves it. */
@Stable
private class StripList(
    val first: () -> Int,
    val total: () -> Int,
    /** How many items are laid out, and the px from the first one's top to the last one's bottom. */
    val shown: () -> Int,
    val span: () -> Int,
    val viewport: () -> Int,
    val scrolling: () -> Boolean,
    /** Where a finger dragging the list is told; the app's own moves of it never are. */
    val interactions: InteractionSource,
    val scrollTo: suspend (Int) -> Unit,
)

/**
 * A LazyColumn on [state] (drawn by [list]) with the index strip floating over its end once it is long ([isLongList])
 * and [index] is worked out: a panel between the page's bars ([padding]) at the screen's edge ([stripEnd]), shown only
 * while the rows fill the list's top and a finger moves the list or is on it. Nothing in the list leaves room for it, so
 * a long list is as wide as a short one (the owner, 2026-11-28). The rows [index] has are the list's last items but
 * [after], and its added ones ([ListIndex.below]).
 */
@Composable
fun IndexedList(index: ListIndex?, state: LazyListState, padding: PaddingValues, after: Int = 0, list: @Composable () -> Unit) {
    val strip = remember(state) {
        StripList(
            first = { state.firstVisibleItemIndex },
            total = { state.layoutInfo.totalItemsCount },
            shown = { state.layoutInfo.visibleItemsInfo.size },
            span = { state.layoutInfo.visibleItemsInfo.let { if (it.isEmpty()) 0 else it.last().offset + it.last().size - it.first().offset } },
            viewport = { state.layoutInfo.viewportSize.height },
            scrolling = { state.isScrollInProgress },
            interactions = state.interactionSource,
            scrollTo = { state.scrollToItem(it) },
        )
    }
    IndexedList(index, strip, padding, after, list)
}

/** [IndexedList] over a LazyVerticalGrid on [state] (the Albums tab). */
@Composable
fun IndexedList(index: ListIndex?, state: LazyGridState, padding: PaddingValues, after: Int = 0, grid: @Composable () -> Unit) {
    val strip = remember(state) {
        StripList(
            first = { state.firstVisibleItemIndex },
            total = { state.layoutInfo.totalItemsCount },
            shown = { state.layoutInfo.visibleItemsInfo.size },
            span = { state.layoutInfo.visibleItemsInfo.let { if (it.isEmpty()) 0 else it.last().offset.y + it.last().size.height - it.first().offset.y } },
            viewport = { state.layoutInfo.viewportSize.height },
            scrolling = { state.isScrollInProgress },
            interactions = state.interactionSource,
            scrollTo = { state.scrollToItem(it) },
        )
    }
    IndexedList(index, strip, padding, after, grid)
}

@Composable
private fun IndexedList(index: ListIndex?, strip: StripList, padding: PaddingValues, after: Int, list: @Composable () -> Unit) {
    val long by remember(strip) { derivedStateOf { isLongList(strip.total(), strip.shown(), strip.span(), strip.viewport()) } }
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val bars = WindowInsets.navigationBars
    val cutout = WindowInsets.displayCutout
    fun endOf(insets: WindowInsets) = if (direction == LayoutDirection.Ltr) insets.getRight(density, direction) else insets.getLeft(density, direction)
    val inset = with(density) { stripEnd(endOf(bars), endOf(cutout)).toDp() }
    val shown = index?.takeIf { long }
    // The strip and the handle belong to the rows: while any of the items above them shows (the friends, Built for you, a
    // page's hero, the count and its buttons), they stay hidden, even while the list moves (the owner's r3).
    val atRows by remember(strip, shown, after) { derivedStateOf { shown != null && listItem(strip.first(), strip.total(), shown.below(strip.total(), after), shown.size) >= 0 } }
    Box(Modifier.fillMaxSize()) {
        list()
        if (shown != null) {
            val area = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding() + STRIP_PAD, bottom = padding.calculateBottomPadding() + STRIP_PAD, end = inset)
            if (shown.stops.isEmpty()) ListHandle(shown, strip, after, atRows, area) else LetterStrip(shown, strip, after, atRows, area)
        }
    }
}

/**
 * The strip: a touch or a slide on it jumps the list to the first row of the stop under the finger (the next stop with
 * rows when it has none), with the bubble beside the finger and a light tick each time the stop changes. The stop the
 * list shows first is marked with a coral disc. Its stops share the whole height evenly; on a short window one stop in
 * so many is labelled and the rest are dots ([stopStep]), as Contacts does; the bubble still names each. TalkBack has it
 * as one stop it moves stop by stop.
 *
 * It is a panel on the rows' ends, flush with the screen's edge and rounded on its inner side, so its letters read as a
 * control over any row. It shows only while a finger moves the list (a drag and its fling) with its rows at the top
 * ([atRows]), or is on the strip, and fades [STRIP_REST_MS] after the list stops, [STRIP_HELD_REST_MS] after the finger
 * leaves it; the app moving the list (back to the top, a new order) never shows it. Hidden, it takes no touch and keeps
 * no part of Back's edge, and the "⋯" under it takes taps; shown, it takes no more than its panel (the owner's r8).
 */
@Composable
private fun LetterStrip(index: ListIndex, strip: StripList, after: Int, atRows: Boolean, modifier: Modifier) {
    val haptics = LocalHapticFeedback.current
    val reduced = LocalReducedMotion.current
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    val count = index.stops.size
    val shorts = index.stops.map { stopShort(it.mark) }
    val words = index.stops.map { stopWords(it) }
    val stripWords = stringResource(Res.string.index_strip)
    val density = LocalDensity.current
    val current by remember(index, strip, after) { derivedStateOf { index.stop(listItem(strip.first(), strip.total(), index.below(strip.total(), after), index.size)) } }
    // A slide goes on through a new index of the same stops (Songs works its index out again on a ledger write or a play
    // logged), as the handle's drag does; it reads the newest.
    val latest by rememberUpdatedState(index)
    var held by remember(count) { mutableStateOf<Int?>(null) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    val jumps = remember(strip) { Channel<Int>(Channel.CONFLATED) }
    LaunchedEffect(jumps) { for (item in jumps) strip.scrollTo(item) }
    val scrolling = strip.scrolling()
    val dragged by strip.interactions.collectIsDraggedAsState()
    var awake by remember { mutableStateOf(false) }
    // How long it stays once the list stops: a little longer after a finger on the strip than after one on the list.
    var rest by remember { mutableLongStateOf(STRIP_REST_MS) }
    // A fling after a drag keeps it as the drag woke it; a move of the app's own wakes nothing.
    LaunchedEffect(dragged, scrolling, held != null) {
        when {
            held != null -> {
                awake = true
                rest = STRIP_HELD_REST_MS
            }
            dragged -> {
                awake = true
                rest = STRIP_REST_MS
            }
            !scrolling -> {
                delay(rest)
                awake = false
            }
        }
    }
    val shows = held != null || (awake && atRows)
    // Out quicker when the header comes back than when the list stops.
    val alpha = animateFloatAsState(if (shows) 1f else 0f, motion(tween(if (shows) Motion.SHORT_MS else if (atRows) Motion.ARRIVE_MS else Motion.QUICK_MS), reduced), label = "strip")
    // It takes touches and keeps Back off for as long as it is drawn, through its fade too.
    val drawn by remember(shows) { derivedStateOf { shows || alpha.value > 0f } }
    // Meanwhile Library's tab pages leave a finger landing on it to it, even one leaning sideways (council round 3).
    val rows = LocalSidewaysRows.current
    val bounds = remember { Kept(Rect.Zero) }
    DisposableEffect(rows, strip, drawn) {
        if (drawn) rows?.set(strip, bounds.value)
        onDispose { rows?.remove(strip) }
    }
    fun jump(stop: Int) {
        latest.stops[stop].item?.let { jumps.trySend(jumpItem(strip.total(), latest.below(strip.total(), after), latest.size, it)) }
    }
    // Read here, so TalkBack's words follow the list.
    val shownFirst = current
    BoxWithConstraints(modifier) {
        val per = (maxHeight - STRIP_PAD * 2) / count
        val step = stopStep(per.value, STOP_LINE.value)
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .width(STRIP_WIDTH)
                .fillMaxHeight()
                .onGloballyPositioned {
                    bounds.value = it.boundsInWindow()
                    if (drawn) rows?.set(strip, bounds.value)
                }
                .graphicsLayer { this.alpha = alpha.value }
                .background(colors.surfaceContainerHigh, RoundedCornerShape(topStart = STRIP_WIDTH / 2, bottomStart = STRIP_WIDTH / 2))
                .then(
                    if (!drawn) {
                        Modifier
                    } else {
                        Modifier.pointerInput(strip, after, count) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                var landed = -1
                                fun press(y: Float) {
                                    val stop = stopAt(y - STRIP_PAD.toPx(), size.height - STRIP_PAD.toPx() * 2, count)
                                    held = stop
                                    fingerY = y
                                    val land = landing(latest.stops, stop)
                                    if (land != landed) {
                                        if (landed >= 0) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                        landed = land
                                        jump(land)
                                    }
                                }
                                try {
                                    press(down.position.y)
                                    while (true) {
                                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        change.consume()
                                        press(change.position.y)
                                    }
                                } finally {
                                    held = null
                                }
                            }
                        }
                    },
                )
                // One TalkBack stop for the whole strip, never one per letter.
                .clearAndSetSemantics {
                    contentDescription = stripWords
                    if (shownFirst >= 0) stateDescription = words[shownFirst].first
                    progressBarRangeInfo = ProgressBarRangeInfo(shownFirst.coerceAtLeast(0).toFloat(), 0f..(count - 1).toFloat(), steps = (count - 2).coerceAtLeast(0))
                    setProgress { value ->
                        jump(landing(index.stops, value.roundToInt().coerceIn(0, count - 1)))
                        true
                    }
                }
                .padding(vertical = STRIP_PAD),
        ) {
            index.stops.forEachIndexed { at, stop ->
                val hit = held?.let { landing(index.stops, it) }
                val lift by animateFloatAsState(
                    when {
                        hit == at -> 1f
                        hit != null && (at == hit - 1 || at == hit + 1) -> 0.3f
                        else -> 0f
                    },
                    motion(Motion.press, reduced),
                    label = "stop",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(per)
                        .graphicsLayer {
                            scaleX = 1f + lift * 0.65f
                            scaleY = scaleX
                            translationX = -lift * 8.dp.toPx()
                        },
                ) {
                    val marked = at == hit || at == current
                    val color = when {
                        marked -> brand.highlight
                        stop.item == null -> colors.onSurfaceVariant.copy(alpha = 0.32f)
                        else -> colors.onSurfaceVariant
                    }
                    // Too little room for every label (a short window, a phone on its side): one in so many is labelled, the
                    // rest are dots, as Contacts does; the bubble still names each.
                    if (at % step != 0) {
                        Box(Modifier.size(4.dp).background(color, CircleShape))
                    } else {
                        // The labels keep their size whatever the phone's font scale, as a scrollbar does: the lane is
                        // fixed, and the bubble and TalkBack say each stop in full. The marked one sits on a coral disc,
                        // since a coral letter on the light panel reads only 3.9 to 1 (ContrastTest).
                        Text(
                            shorts[at],
                            color = if (marked) brand.onHighlight else color,
                            fontSize = with(density) { STOP_TEXT.toSp() },
                            lineHeight = with(density) { STOP_LINE.toSp() },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = if (marked) Modifier.size(minOf(STOP_MARK, per)).background(color, CircleShape).wrapContentSize() else Modifier,
                        )
                    }
                }
            }
        }
        if (drawn) {
            // Back's swipe from this edge would take a slide on the strip. Android heeds at most [EXCLUSION_MAX] of an
            // edge's exclusions, less than the strip's height, so Back is kept off the band around the finger while one is
            // on it, else around the stop the list is at, where a finger mostly lands after a fling.
            val band = minOf(maxHeight, EXCLUSION_MAX)
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset {
                        val centre = if (held != null) fingerY else (STRIP_PAD + per * (current.coerceAtLeast(0) + 0.5f)).toPx()
                        IntOffset(0, (centre - band.toPx() / 2).roundToInt().coerceIn(0, (maxHeight - band).roundToPx()))
                    }
                    .size(STRIP_WIDTH, band)
                    .systemGestureExclusion(),
            )
        }
        held?.let { stop ->
            val land = landing(index.stops, stop)
            StripBubble(words[land].first, words[land].second, land, reduced, Modifier.align(Alignment.TopEnd)) {
                val y = (fingerY - BUBBLE.toPx() / 2).roundToInt().coerceIn(0, (maxHeight - BUBBLE).roundToPx().coerceAtLeast(0))
                IntOffset(-(STRIP_WIDTH + BUBBLE_GAP).roundToPx(), y)
            }
        }
    }
}

/**
 * The thumb of a long list not sorted by name (by year, date added, plays, or in its own order): a pill of the strip's
 * panel at the screen's edge, shown while the list scrolls with its rows at the top ([atRows]), as the strip is, and
 * gone [HANDLE_REST_MS] after. It has no words while the list only scrolls; a drag on it moves the list with the finger,
 * and one bubble says where the list is, in full: the month and year by date added, the year by year, else the row
 * ("120 of 636"). TalkBack moves it as a slider and hears the same words.
 */
@Composable
private fun ListHandle(index: ListIndex, strip: StripList, after: Int, atRows: Boolean, modifier: Modifier) {
    val reduced = LocalReducedMotion.current
    val brand = LocalBrandColors.current
    val colors = MaterialTheme.colorScheme
    val handleWords = stringResource(Res.string.index_handle)
    val scrolling = strip.scrolling()
    var dragging by remember { mutableStateOf(false) }
    var awake by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) {
            awake = true
        } else {
            delay(HANDLE_REST_MS)
            awake = false
        }
    }
    val shows = dragging || (awake && atRows)
    val alpha = animateFloatAsState(if (shows) 1f else 0f, motion(tween(if (shows) Motion.SHORT_MS else if (atRows) Motion.ARRIVE_MS else Motion.QUICK_MS), reduced), label = "handle")
    // As the strip's: touches and Back kept off for as long as it is drawn.
    val drawn by remember(shows) { derivedStateOf { shows || alpha.value > 0f } }
    val fraction by remember(strip) { derivedStateOf { handleFraction(strip.first(), strip.total(), strip.shown()) } }
    val top by remember(index, strip, after) { derivedStateOf { index.row(listItem(strip.first(), strip.total(), index.below(strip.total(), after), index.size)) } }
    val noYear = stringResource(Res.string.lib_no_year)
    // The pattern, filled in where it is read: asking for the words with the row during composition would draw the thumb
    // again for each row a fling passes (council round 2).
    val rowState = stringResource(Res.string.index_row_state)
    fun where(): String = when (val key = index.key(top)) {
        is IndexKey.Added -> key.at?.let { monthYear(it) }
        is IndexKey.Year -> key.year?.toString() ?: noYear
        else -> null
    } ?: rowState.replace("%1\$s", plainNumber(top + 1L)).replace("%2\$s", plainNumber(index.rows.toLong()))
    val jumps = remember(strip) { Channel<Int>(Channel.CONFLATED) }
    LaunchedEffect(jumps) { for (item in jumps) strip.scrollTo(item) }
    val thumbAt = remember { Kept<LayoutCoordinates?>(null) }
    // As the strip's: Library's tab pages leave a finger landing on it to it while it shows (Grok's review of round 3).
    val rows = LocalSidewaysRows.current
    DisposableEffect(rows, strip, drawn) {
        if (drawn) thumbAt.value?.takeIf { it.isAttached }?.let { rows?.set(strip, it.boundsInWindow()) }
        onDispose { rows?.remove(strip) }
    }
    BoxWithConstraints(modifier) {
        val travel = (maxHeight - HANDLE_TOUCH_HEIGHT).coerceAtLeast(0.dp)
        val travelPx = with(LocalDensity.current) { travel.toPx() }
        Box(
            contentAlignment = Alignment.CenterEnd,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, (travelPx * fraction).roundToInt()) }
                .size(HANDLE_TOUCH_WIDTH, HANDLE_TOUCH_HEIGHT)
                .graphicsLayer { this.alpha = alpha.value }
                .onGloballyPositioned {
                    thumbAt.value = it
                    if (drawn) rows?.set(strip, it.boundsInWindow())
                }
                .then(
                    if (!drawn) {
                        Modifier
                    } else {
                        // Back kept off the handle while it shows, as the strip is ([LetterStrip]). Keyed on what the drag
                        // reads, never the index: a paged list (Huddle's history) has a new one each page it reads, and a
                        // drag must go on through it.
                        Modifier.systemGestureExclusion().pointerInput(strip, travelPx) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                val from = thumbAt.value?.localToWindow(down.position)?.y ?: return@awaitEachGesture
                                down.consume()
                                val start = fraction
                                dragging = true
                                try {
                                    while (true) {
                                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        change.consume()
                                        val y = thumbAt.value?.localToWindow(change.position)?.y ?: break
                                        val at = if (travelPx > 0f) start + (y - from) / travelPx else start
                                        jumps.trySend(handleItem(at, strip.total(), strip.shown()))
                                    }
                                } finally {
                                    dragging = false
                                }
                            }
                        }
                    },
                )
                .semantics {
                    contentDescription = handleWords
                    stateDescription = where()
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    setProgress { value ->
                        jumps.trySend(handleItem(value, strip.total(), strip.shown()))
                        true
                    }
                },
        ) {
            // The strip's panel as a pill at the edge, rounded on its inner side, with a grip that turns coral while held.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(STRIP_WIDTH, HANDLE_HEIGHT)
                    .background(colors.surfaceContainerHigh, RoundedCornerShape(topStart = STRIP_WIDTH / 2, bottomStart = STRIP_WIDTH / 2)),
            ) {
                Box(Modifier.size(4.dp, 20.dp).background(if (dragging) brand.highlight else colors.onSurfaceVariant, RoundedCornerShape(2.dp)))
            }
        }
        if (dragging) {
            val words = where()
            StripBubble(words, null, words, reduced, Modifier.align(Alignment.TopEnd)) {
                val y = (travelPx * fraction + HANDLE_TOUCH_HEIGHT.toPx() / 2 - BUBBLE.toPx() / 2).roundToInt().coerceIn(0, (maxHeight - BUBBLE).roundToPx().coerceAtLeast(0))
                IntOffset(-(STRIP_WIDTH + BUBBLE_GAP).roundToPx(), y)
            }
        }
    }
}

/** The bubble beside the finger: [text] large, [caption] under it (a script's name); it pops each time [pops] changes, and widens for a long [text] ("Nov 2026"). */
@Composable
private fun StripBubble(text: String, caption: String?, pops: Any, reduced: Boolean, modifier: Modifier, place: Density.() -> IntOffset) {
    val chrome = LocalChromeColors.current
    // Its words keep their size whatever the font scale, so they fit the bubble; TalkBack has the strip's own words.
    val density = LocalDensity.current
    val pop = remember { Animatable(1f) }
    LaunchedEffect(pops) {
        if (!reduced) {
            pop.snapTo(1.12f)
            pop.animateTo(1f, Motion.press)
        }
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .offset(place)
            .height(BUBBLE)
            .widthIn(min = BUBBLE)
            .graphicsLayer {
                scaleX = pop.value
                scaleY = pop.value
            }
            .background(chrome.action, RoundedCornerShape(26.dp))
            .padding(horizontal = 12.dp),
    ) {
        Text(text, color = chrome.onAction, style = MaterialTheme.typography.headlineMedium.copy(fontSize = with(density) { (if (text.length <= 2) 32.dp else if (text.length <= 4) 24.dp else 20.dp).toSp() }), fontWeight = FontWeight.ExtraBold, maxLines = 2, softWrap = true)
        if (caption != null) Text(caption, color = chrome.onAction.copy(alpha = 0.82f), fontSize = with(density) { 10.5.dp.toSp() }, lineHeight = with(density) { 12.dp.toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** A stop as the strip shows it: the letter or the script's glyph. */
private fun stopShort(mark: StopMark): String = when (mark) {
    is StopMark.Letter -> mark.letter
    is StopMark.Script -> mark.script.glyph
}

/** A stop as the bubble and TalkBack say it, with the bubble's second line: "Ω" over "Greek". */
@Composable
private fun stopWords(stop: IndexStop): Pair<String, String?> = when (val mark = stop.mark) {
    is StopMark.Letter -> mark.letter to null
    is StopMark.Script -> mark.script.glyph to stringResource(mark.script.words)
}

/** The strip's lane, a stop's label (its size and the height it takes, [stopStep]) and the disc under the marked one, at most. */
private val STRIP_WIDTH = 26.dp
private val STRIP_PAD = 8.dp
private val STOP_TEXT = 10.5.dp
private val STOP_LINE = 12.dp
private val STOP_MARK = 18.dp

/** How long the strip stays after the list stops, and after a finger leaves the strip itself (AndroidX FastScroller's 1.2 s). */
private const val STRIP_REST_MS = 1000L
private const val STRIP_HELD_REST_MS = 1200L

/**
 * The most of an edge Android keeps Back off ([android.view.View.setSystemGestureExclusionRects]: "a limit of 200dp on
 * the vertical extent of the exclusions it takes into account").
 */
private val EXCLUSION_MAX = 200.dp

/** The place a finger takes the thumb by (Android's 48 dp touch target or more), and the thumb's pill. */
private val HANDLE_TOUCH_WIDTH = 48.dp
private val HANDLE_TOUCH_HEIGHT = 68.dp
private val HANDLE_HEIGHT = 56.dp

/** How long the handle stays after the list stops. */
private const val HANDLE_REST_MS = 1500L

private val BUBBLE = 76.dp
private val BUBBLE_GAP = 14.dp

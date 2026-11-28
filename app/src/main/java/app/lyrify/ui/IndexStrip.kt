package app.lyrify.ui

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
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
import app.lyrify.R
import app.lyrify.library.RECENTLY_ADDED_DAYS
import app.lyrify.library.Song
import app.lyrify.library.displayTitle
import app.lyrify.library.nameLetter
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.SortSongs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

// The index strip down the end of a long list (user feedback 2026-11-25 and 26, items 143 and 146; style B of
// handoff/scroll/preview-fastscroll-v1.html): # and A to Z with one stop after Z for each other script the list has, the
// decades, or New and the years added, as the list is sorted. A list in its own order (an album's tracks, a playlist's
// custom order) has no letters, and gets the mockup's slim handle instead, its bubble counting rows.

/** What a row of a list files under on the strip: a name by its first letter ([nameLetter]), a year by its decade, a date added by New or its year. */
sealed interface IndexKey {
    data class Name(val name: String) : IndexKey

    data class Year(val year: Int?) : IndexKey

    data class Added(val at: Long?) : IndexKey
}

/** The other scripts the strip has one stop each for, after Z, in the order names sort in: [glyph] on the strip, [words] under it in the bubble. */
enum class StripScript(val glyph: String, @StringRes val words: Int) {
    GREEK("Ω", R.string.index_greek),
    CYRILLIC("Я", R.string.index_cyrillic),
    ARABIC("ع", R.string.index_arabic),
    KOREAN("한", R.string.index_korean),
    JAPANESE("あ", R.string.index_japanese),
    HAN("漢", R.string.index_han),
}

/** What a stop of the strip stands for. */
sealed interface StopMark {
    /** "#" (digits, symbols, nothing) or a letter A to Z, accents aside ("É" is E, "Ø" is O). */
    data class Letter(val letter: String) : StopMark

    data class Script(val script: StripScript) : StopMark

    /** A decade, "’90" on the strip and "1990s" in the bubble. */
    data class Decade(val decade: Int) : StopMark

    data object NoYear : StopMark

    /** Added in the last 30 days, as Recently added counts them. */
    data object New : StopMark

    /** Added in [year], before the last 30 days. */
    data class Year(val year: Int) : StopMark
}

/** A stop: its [mark], the first item of its rows (null: the list has none, and a touch goes on to the next, [landing]), and [at], its first row's date added, for the bubble's month. */
@Immutable
data class IndexStop(val mark: StopMark, val item: Int?, val at: Long? = null)

/**
 * A list's rows as the strip sees them: its [stops] (none for a list in its own order, which gets the handle), the [size]
 * items its [rows] take with the headings over them, and for each of those items the row it is or heads ([row]) and its
 * stop ([stop]). The rows are the list's last items but a few ([jumpItem]).
 */
@Immutable
class ListIndex internal constructor(val stops: List<IndexStop>, val size: Int, val rows: Int, private val rowOf: IntArray, private val stopOf: IntArray) {
    /** The row the [item] of the rows' items is or heads, from 0; the first above them, the last below. */
    fun row(item: Int): Int = if (size == 0) 0 else rowOf[item.coerceIn(0, size - 1)]

    /** The stop of the [item] of the rows' items (a row without one keeps the stop before it); -1 above the rows or before any stop. */
    fun stop(item: Int): Int = stopOf.getOrElse(item) { -1 }

    /** The key [row] was filed by, for the handle's bubble (red-step stub). */
    fun key(row: Int): IndexKey? = null
}

/**
 * The index of [rows] in their order, each filed by [key] (null: under no stop), with a heading before each row
 * [headed] says has one (the Songs tab's). "New" is by [now]'s day in [zone]. A list of names has # and A to Z always
 * and the other scripts it has, in its own order of them, the other way round when it runs Z to A; one of years or
 * dates has the stops its rows have, in the list's order.
 */
fun <T> listIndex(rows: List<T>, now: Long, zone: ZoneId, headed: (Int) -> Boolean = { false }, key: (T) -> IndexKey?): ListIndex {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val keys = rows.map(key)
    val marks = keys.map { it?.let { k -> markOf(k, today, zone) } }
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
    val firstAt = HashMap<StopMark, Long>()
    marks.forEachIndexed { at, mark ->
        if (mark != null && mark !in first) {
            first[mark] = starts[at]
            // A year's bubble names the month its first song was added; New's says "Last 30 days".
            if (mark is StopMark.Year) (keys[at] as? IndexKey.Added)?.at?.let { firstAt[mark] = it }
        }
    }
    val letters = marks.filterIsInstance<StopMark.Letter>()
    // The other scripts in the list's own order of them: the phone's collation sorts them among themselves (Arabic first on
    // an Arabic phone), always after Z ([nameOrder]).
    val scripts = first.keys.filterIsInstance<StopMark.Script>()
    val order = when {
        letters.isEmpty() && scripts.isEmpty() -> first.keys.toList()
        letters.isNotEmpty() && LATIN_STOPS.indexOf(letters.first()) > LATIN_STOPS.indexOf(letters.last()) -> scripts + LATIN_STOPS.reversed()
        else -> LATIN_STOPS + scripts
    }
    val stops = order.map { IndexStop(it, first[it], firstAt[it]) }
    val stopOfMark = stops.withIndex().associate { it.value.mark to it.index }
    val stopOf = IntArray(size)
    var stop = -1
    rows.indices.forEach { at ->
        stop = marks[at]?.let { stopOfMark[it] } ?: stop
        val end = if (at + 1 < rows.size) starts[at + 1] else size
        for (it in starts[at] until end) stopOf[it] = stop
    }
    return ListIndex(stops, size, rows.size, rowOf, stopOf)
}

/** The stops every list of names has, in their order: # first, then A to Z. */
private val LATIN_STOPS: List<StopMark> = listOf(StopMark.Letter("#")) + ('A'..'Z').map { StopMark.Letter(it.toString()) }

/** Latin letters with no plain letter inside them, filed under the one they sort with. */
private val LATIN_PLAIN = mapOf("Ø" to "O", "Æ" to "A", "Œ" to "O", "Ð" to "D", "Þ" to "T", "Ł" to "L", "ß" to "S")

private fun markOf(key: IndexKey, today: LocalDate, zone: ZoneId): StopMark? = when (key) {
    is IndexKey.Name -> nameMark(key.name)
    is IndexKey.Year -> key.year?.let { StopMark.Decade(Math.floorDiv(it, 10) * 10) } ?: StopMark.NoYear
    is IndexKey.Added -> key.at?.let { at ->
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        if (day.isBefore(today.minusDays(RECENTLY_ADDED_DAYS - 1))) StopMark.Year(day.year) else StopMark.New
    }
}

/** The stop [name] files under: its heading's letter ([nameLetter]), or its script's; none for a script the strip has no stop for. */
private fun nameMark(name: String): StopMark? {
    val letter = nameLetter(name)
    if (letter == "#" || (letter.length == 1 && letter[0] in 'A'..'Z')) return StopMark.Letter(letter)
    LATIN_PLAIN[letter]?.let { return StopMark.Letter(it) }
    val script = when (Character.UnicodeScript.of(letter.codePointAt(0))) {
        Character.UnicodeScript.GREEK -> StripScript.GREEK
        Character.UnicodeScript.CYRILLIC -> StripScript.CYRILLIC
        Character.UnicodeScript.ARABIC -> StripScript.ARABIC
        Character.UnicodeScript.HANGUL -> StripScript.KOREAN
        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> StripScript.JAPANESE
        Character.UnicodeScript.HAN -> StripScript.HAN
        else -> null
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

/** The index of [rows] ([headed] as [listIndex] has it), worked out off the main thread again when they or [keys] change; null until the first is. */
@Composable
fun <T> rememberListIndex(rows: List<T>, vararg keys: Any?, headed: (Int) -> Boolean = { false }, key: (T) -> IndexKey?): ListIndex? {
    val index by produceState<ListIndex?>(null, rows, *keys) {
        value = withContext(Dispatchers.Default) { listIndex(rows, System.currentTimeMillis(), ZoneId.systemDefault(), headed, key) }
    }
    return index
}

/** The index of a song page's [songs] in their [sort] ([songIndexKey]). */
@Composable
fun rememberSongIndex(songs: List<Song>, sort: SortSongs?, settings: LibrarySettings): ListIndex? = rememberListIndex(songs, sort, settings) { songIndexKey(it, sort, settings) }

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
    val scrollTo: suspend (Int) -> Unit,
)

/**
 * A LazyColumn on [state] (drawn by [list]) with the index strip floating over its end once it is long ([isLongList])
 * and [index] is worked out: a panel between the page's bars ([padding]) at the screen's edge ([stripEnd]), shown only
 * while the rows fill the list's top and the list moves or a finger is on it. Nothing in the list leaves room for it, so
 * a long list is as wide as a short one (the owner, 2026-11-28). The rows [index] has are the list's last items but
 * [after].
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
    val atRows by remember(strip, shown, after) { derivedStateOf { shown != null && listItem(strip.first(), strip.total(), after, shown.size) >= 0 } }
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
 * control over any row. It shows only while the list scrolls with its rows at the top ([atRows]) or a finger is on it,
 * and fades [STRIP_REST_MS] after, as the handle does; hidden, it takes no touch, and the "⋯" under it takes taps.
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
    val stripWords = stringResource(R.string.index_strip)
    val density = LocalDensity.current
    val current by remember(index, strip, after) { derivedStateOf { index.stop(listItem(strip.first(), strip.total(), after, index.size)) } }
    var held by remember(index) { mutableStateOf<Int?>(null) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    val jumps = remember(strip) { Channel<Int>(Channel.CONFLATED) }
    LaunchedEffect(jumps) { for (item in jumps) strip.scrollTo(item) }
    val scrolling = strip.scrolling()
    var awake by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling, held != null) {
        if (scrolling || held != null) {
            awake = true
        } else {
            delay(STRIP_REST_MS)
            awake = false
        }
    }
    val shows = held != null || (awake && atRows)
    // Out quicker when the header comes back than when the list stops.
    val alpha = animateFloatAsState(if (shows) 1f else 0f, motion(tween(if (shows) Motion.SHORT_MS else if (atRows) Motion.ARRIVE_MS else Motion.QUICK_MS), reduced), label = "strip")
    // It takes touches and keeps Back off for as long as it is drawn, through its fade too.
    val drawn by remember(shows) { derivedStateOf { shows || alpha.value > 0f } }
    fun jump(stop: Int) {
        index.stops[stop].item?.let { jumps.trySend(jumpItem(strip.total(), after, index.size, it)) }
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
                .graphicsLayer { this.alpha = alpha.value }
                .background(colors.surfaceContainerHigh, RoundedCornerShape(topStart = STRIP_WIDTH / 2, bottomStart = STRIP_WIDTH / 2))
                .then(
                    if (!drawn) {
                        Modifier
                    } else {
                        Modifier.pointerInput(index, strip, after) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                var landed = -1
                                fun press(y: Float) {
                                    val stop = stopAt(y - STRIP_PAD.toPx(), size.height - STRIP_PAD.toPx() * 2, count)
                                    held = stop
                                    fingerY = y
                                    val land = landing(index.stops, stop)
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
                        // since a coral letter on the light panel reads only 3.9 to 1 (ContrastTest); a word ("New") gets
                        // a pill as wide as it.
                        Text(
                            shorts[at],
                            color = if (marked) brand.onHighlight else color,
                            fontSize = with(density) { STOP_TEXT.toSp() },
                            lineHeight = with(density) { STOP_LINE.toSp() },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = if (marked) Modifier.wrapContentWidth(unbounded = true).background(color, CircleShape).defaultMinSize(minOf(STOP_MARK, per), minOf(STOP_MARK, per)).padding(horizontal = 3.dp).wrapContentSize() else Modifier,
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
 * The slim handle of a long list with no letters (its own order, or by plays or length): it shows while the list
 * scrolls with its rows at the top ([atRows]), as the strip does, and fades [HANDLE_REST_MS] after; a drag on it moves
 * the list with the finger, the bubble saying which row is at the top ("12 of 300"). TalkBack moves it as a slider.
 */
@Composable
private fun ListHandle(index: ListIndex, strip: StripList, after: Int, atRows: Boolean, modifier: Modifier) {
    val reduced = LocalReducedMotion.current
    val brand = LocalBrandColors.current
    val colors = MaterialTheme.colorScheme
    val handleWords = stringResource(R.string.index_handle)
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
    val row by remember(index, strip, after) { derivedStateOf { index.row(listItem(strip.first(), strip.total(), after, index.size)) + 1 } }
    // Read here, so TalkBack's words follow the list, as the strip's do.
    val rowWords = stringResource(R.string.index_row_state, row, index.rows)
    val jumps = remember(strip) { Channel<Int>(Channel.CONFLATED) }
    LaunchedEffect(jumps) { for (item in jumps) strip.scrollTo(item) }
    val thumbAt = remember { Kept<LayoutCoordinates?>(null) }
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
                .onGloballyPositioned { thumbAt.value = it }
                .then(
                    if (!drawn) {
                        Modifier
                    } else {
                        // Back kept off the handle while it shows, as the strip is ([LetterStrip]).
                        Modifier.systemGestureExclusion().pointerInput(index, strip) {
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
                    stateDescription = rowWords
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    setProgress { value ->
                        jumps.trySend(handleItem(value, strip.total(), strip.shown()))
                        true
                    }
                },
        ) {
            Box(
                Modifier
                    .padding(end = 7.dp)
                    .size(if (dragging) 10.dp else 6.dp, 52.dp)
                    .background(if (dragging) brand.highlight else colors.onSurfaceVariant, RoundedCornerShape(5.dp)),
            )
        }
        if (dragging) {
            StripBubble(row.toString(), stringResource(R.string.index_row_of, index.rows), row, reduced, Modifier.align(Alignment.TopEnd)) {
                val y = (travelPx * fraction + HANDLE_TOUCH_HEIGHT.toPx() / 2 - BUBBLE.toPx() / 2).roundToInt().coerceIn(0, (maxHeight - BUBBLE).roundToPx().coerceAtLeast(0))
                IntOffset(-(HANDLE_TOUCH_WIDTH + BUBBLE_GAP).roundToPx(), y)
            }
        }
    }
}

/** The bubble beside the finger: [text] large, [caption] under it (a script's name, "Last 30 days", "of 300"); it pops each time [stop] changes. */
@Composable
private fun StripBubble(text: String, caption: String?, stop: Int, reduced: Boolean, modifier: Modifier, place: Density.() -> IntOffset) {
    val chrome = LocalChromeColors.current
    // Its words keep their size whatever the font scale, so they fit the bubble; TalkBack has the strip's own words.
    val density = LocalDensity.current
    val pop = remember { Animatable(1f) }
    LaunchedEffect(stop) {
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
            .size(BUBBLE)
            .graphicsLayer {
                scaleX = pop.value
                scaleY = pop.value
            }
            .background(chrome.action, RoundedCornerShape(26.dp))
            .padding(horizontal = 6.dp),
    ) {
        Text(text, color = chrome.onAction, style = MaterialTheme.typography.headlineMedium.copy(fontSize = with(density) { (if (text.length <= 2) 32.dp else if (text.length <= 4) 24.dp else 16.dp).toSp() }), fontWeight = FontWeight.ExtraBold, maxLines = 2, softWrap = true)
        if (caption != null) Text(caption, color = chrome.onAction.copy(alpha = 0.82f), fontSize = with(density) { 10.5.dp.toSp() }, lineHeight = with(density) { 12.dp.toSp() }, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** A stop as the strip shows it: the letter, the script's glyph, "’90", "?" or "New". */
@Composable
private fun stopShort(mark: StopMark): String = when (mark) {
    is StopMark.Letter -> mark.letter
    is StopMark.Script -> mark.script.glyph
    is StopMark.Decade -> stringResource(R.string.index_short_year, Math.floorMod(mark.decade, 100))
    StopMark.NoYear -> stringResource(R.string.index_no_year_short)
    StopMark.New -> stringResource(R.string.index_new)
    is StopMark.Year -> stringResource(R.string.index_short_year, Math.floorMod(mark.year, 100))
}

/** A stop as the bubble and TalkBack say it, with the bubble's second line: "1990s", "Ω" over "Greek", the month and year a year's first song was added. */
@Composable
private fun stopWords(stop: IndexStop): Pair<String, String?> = when (val mark = stop.mark) {
    is StopMark.Letter -> mark.letter to null
    is StopMark.Script -> mark.script.glyph to stringResource(mark.script.words)
    is StopMark.Decade -> stringResource(R.string.index_decade, mark.decade) to null
    StopMark.NoYear -> stringResource(R.string.lib_no_year) to null
    StopMark.New -> stringResource(R.string.index_new) to stringResource(R.string.index_new_caption)
    is StopMark.Year -> (stop.at?.let { DateUtils.formatDateTime(LocalContext.current, it, MONTH_YEAR) } ?: mark.year.toString()) to null
}

private const val MONTH_YEAR = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH

/** The strip's lane, a stop's label (its size and the height it takes, [stopStep]) and the disc under the marked one, at most. */
private val STRIP_WIDTH = 26.dp
private val STRIP_PAD = 8.dp
private val STOP_TEXT = 10.5.dp
private val STOP_LINE = 12.dp
private val STOP_MARK = 18.dp

/** How long the strip stays after the list stops and the finger is up. */
private const val STRIP_REST_MS = 1200L

/**
 * The most of an edge Android keeps Back off ([android.view.View.setSystemGestureExclusionRects]: "a limit of 200dp on
 * the vertical extent of the exclusions it takes into account").
 */
private val EXCLUSION_MAX = 200.dp

/** The place a finger takes the handle by. */
private val HANDLE_TOUCH_WIDTH = 40.dp
private val HANDLE_TOUCH_HEIGHT = 68.dp

/** How long the handle stays after the list stops. */
private const val HANDLE_REST_MS = 1500L

private val BUBBLE = 76.dp
private val BUBBLE_GAP = 14.dp

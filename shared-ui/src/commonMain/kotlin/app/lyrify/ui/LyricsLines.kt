@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.data.LedgerEntry
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.PlayerUi
import app.lyrify.settings.LyricsAlign
import app.lyrify.settings.LyricsSettings
import app.lyrify.settings.LyricsSize
import app.lyrify.settings.LyricsWeight
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lyrics_select
import app.lyrify.sharedui.player_line_at
import app.lyrify.sinceBootNanos
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

// The lines the lyrics panel, full lyrics and the lock screen draw with the "Aa" choices, and the rules by which synced
// ones follow the song. Lyrics text is never logged.

/** The "Aa" choices as lyrics are drawn: [scale] on each view's sizes, the weights of the line playing and the others, the alignment. */
@HiddenFromObjC
data class LyricsLook(val scale: Float, val current: FontWeight, val other: FontWeight, val align: TextAlign, val plain: FontWeight = other)

@HiddenFromObjC
fun lyricsLook(settings: LyricsSettings): LyricsLook {
    val bold = settings.textWeight == LyricsWeight.BOLD
    return LyricsLook(
        scale = when (settings.textSize) {
            LyricsSize.S -> 0.82f
            LyricsSize.M -> 1f
            LyricsSize.L -> 1.18f
            LyricsSize.XL -> 1.36f
        },
        // The prototype's --lw and --lw2: the line playing stands out by its size and colour, not its weight.
        current = if (bold) FontWeight(650) else FontWeight(440),
        other = if (bold) FontWeight(650) else FontWeight(440),
        align = if (settings.textAlign == LyricsAlign.CENTRE) TextAlign.Center else TextAlign.Start,
        plain = if (bold) FontWeight(560) else FontWeight.Normal,
    )
}

/** [base] (a view's style for the line playing, or for the others, or for [still] plain lyrics) with the size and weight chosen. */
@HiddenFromObjC
fun LyricsLook.style(base: TextStyle, playing: Boolean, still: Boolean = false): TextStyle = base.copy(
    fontSize = base.fontSize * scale,
    lineHeight = if (base.lineHeight.isSpecified) base.lineHeight * scale else base.lineHeight,
    fontWeight = when {
        still -> plain
        playing -> current
        else -> other
    },
)

/** A tap on a synced line: the song goes to the line's start, and plays when it was paused. */
@HiddenFromObjC
data class LineTap(val seekMs: Long, val play: Boolean)

@HiddenFromObjC
fun lineTap(line: LrcLine, playing: Boolean): LineTap = LineTap(line.timeMs, play = !playing)

/** Quote's words from the [selected] text, as the card shows them ([verses]); null for a selection without words. */
@HiddenFromObjC
fun quoteOf(selected: CharSequence): String? = verses(selected.lines().map(String::trim)).joinToString("\n").takeIf(String::isNotEmpty)

/**
 * The size (sp) Quote's card draws [quote] at: large for a line or two, smaller as it grows, each line break counting
 * as [QUOTE_LINE_CHARS] letters, since it takes a line of the card. A quote too long even at [QUOTE_SMALLEST_SP] ends
 * in an ellipsis on the card.
 */
@HiddenFromObjC
fun quoteSize(quote: String): Int {
    val weight = quote.length + QUOTE_LINE_CHARS * quote.count { it == '\n' }
    return when {
        weight <= 60 -> QUOTE_LARGEST_SP
        weight <= 140 -> 22
        weight <= 280 -> 18
        else -> QUOTE_SMALLEST_SP
    }
}

@HiddenFromObjC
const val QUOTE_LARGEST_SP: Int = 28
@HiddenFromObjC
const val QUOTE_SMALLEST_SP: Int = 15

/** What a line break on Quote's card counts as, in letters ([quoteSize]). */
private const val QUOTE_LINE_CHARS = 24

/** The "Aa" choices, as stored. */
@HiddenFromObjC
@Composable
fun rememberLyricsLook(): LyricsLook {
    val store = rememberSettingsStore()
    val lyrics = store.settings.collectAsStateWithLifecycle(initialValue = null).value?.lyrics
    return remember(lyrics) { lyricsLook(lyrics ?: LyricsSettings()) }
}

/**
 * A synced line held to select its words ([SyncedLyrics]): its index, how far from the top its words showed (px), and
 * where the finger held (px in the lines' frame), null for TalkBack's hold, which has no finger.
 */
@HiddenFromObjC
data class HeldLine(val line: Int, val top: Int, val finger: Offset?)

/** Quote's [words] with the song they are from: its file ([path], the cover), [title] and [artist]. */
@HiddenFromObjC
data class Quote(val words: String, val path: String, val title: String, val artist: String?)

// The lines

/**
 * Where a view's synced lines sit: [sides] margin, room above the first line and below the last ([top], [bottom], shares
 * of the list's height, so any line can reach the anchor), and the [anchor] the line playing is kept at.
 */
@HiddenFromObjC
@Immutable
data class LyricsFrame(val sides: Dp, val top: Float, val anchor: Float, val bottom: Float)

/** The colours of the lines: the one playing ([now], all of it), those sung before it, and those to come. */
@HiddenFromObjC
@Immutable
data class LineTones(val now: Color, val past: Color, val next: Color)

/**
 * The lines' colours on [scheme]: the line playing in the accent, the orange of the song playing's title (on light a
 * little darker toward its own ink, so it reads as well as the rest), sung lines in outline as before, and the lines to
 * come at [NEXT_INK] of the ink: clearly dimmer than the lit line, by lightness as well as by hue.
 */
@HiddenFromObjC
fun lyricTones(scheme: ColorScheme, brand: BrandColors, dark: Boolean): LineTones = LineTones(
    now = if (dark) brand.highlight else lerp(brand.highlight, brand.onHighlightContainer, LIGHT_ACCENT_DEPTH),
    past = scheme.outline,
    next = scheme.onSurface.copy(alpha = NEXT_INK),
)

/** The theme's line colours ([lyricTones]). */
@HiddenFromObjC
@Composable
fun themeTones(): LineTones = lyricTones(MaterialTheme.colorScheme, LocalBrandColors.current, LocalDarkTheme.current)

/** How much of the ink the lines to come take. */
@HiddenFromObjC
const val NEXT_INK = 0.58f

/** How far the accent goes toward its own ink on light, for the lit line's contrast. */
private const val LIGHT_ACCENT_DEPTH = 0.25f

/** Where a line is in the song: sung, playing (a whole group of lines sharing a time plays together), or to come. */
@HiddenFromObjC
enum class LineState { PAST, NOW, NEXT }

/** [index]'s place against the line playing [at] (the first of its group, [currentLine]; -1 before the first). */
@HiddenFromObjC
fun lineState(lines: List<LrcLine>, at: Int, index: Int): LineState {
    if (at < 0) return LineState.NEXT
    val now = lines[at].timeMs
    val time = lines[index].timeMs
    return when {
        time < now -> LineState.PAST
        time == now -> LineState.NOW
        else -> LineState.NEXT
    }
}

/** A line's one colour: the whole line playing in [LineTones.now], never word by word. */
@HiddenFromObjC
fun lineColor(state: LineState, tones: LineTones): Color = when (state) {
    LineState.PAST -> tones.past
    LineState.NOW -> tones.now
    LineState.NEXT -> tones.next
}

/** A line's words as shown: an enhanced LRC's word times (`<01:02.30>`) are for timing only, never shown. */
@HiddenFromObjC
fun shownLine(text: String): String = text.replace(WORD_TIME, "").replace(SPACES, " ").trim()

private val WORD_TIME = Regex("""<\d+:\d+(?:[.:]\d+)?>""")
private val SPACES = Regex("""\s{2,}""")

/** The first line after [at]'s group: where the song goes next on its own. 0 before the first line. */
private fun nextStart(lines: List<LrcLine>, at: Int): Int {
    if (at < 0) return 0
    val time = lines[at].timeMs
    return (at + 1 until lines.size).firstOrNull { lines[it].timeMs > time } ?: lines.size
}

/** The line playing, [at] (-1 before the first), with the [lines] it is a place in: in other lines it is no place. */
@HiddenFromObjC
data class LinePlace(val lines: List<LrcLine>, val at: Int)

/**
 * [follow] as the line playing goes [from] a place [to] the line [to] of [lines]. In the same lines, on to the next group
 * ([nextStart]) the wait goes on and anything else is a jump ([LyricsFollow.moved]). From a place in other lines (the
 * next song's arriving while the old ones showed, the lyrics read again) it is a jump too, never the old place read in
 * these lines: it was, and the old song's line 40 in a next song of 20 lines threw an IndexOutOfBoundsException.
 */
@HiddenFromObjC
fun followed(follow: LyricsFollow, from: LinePlace, to: Int, lines: List<LrcLine>): LyricsFollow =
    if (from.lines == lines) follow.moved(from.at, to, nextStart(lines, from.at)) else follow.jump()

/**
 * Synced lines with the "Aa" choices, every one in the same [style] (the line playing never grows, so nothing reflows):
 * the line playing is lit whole by its colour, as Samsung Music does (lines sharing its time with it), never word by
 * word; word times in the file are not shown. Each line fades to its colour. The list follows the song with a smooth
 * scroll that keeps the line playing at the frame's anchor ([followLine]): after a seek or a tap on a line at once, but
 * never while a finger is on it, and for [LEAVE_ALONE_MS] after the user scrolls ([LyricsFollow]); TalkBack's exploring
 * finger and its scrolls count as a touch. With reduced motion the list moves at once and the colours switch. With the song [ui] plays (the player, full lyrics; null on the lock
 * screen, where nothing is selected), a hold on a line selects its words where [UiFeatures.selectLyrics] is on: the lines become text in place ([SelectableLyrics], [entry] for Copy all lyrics),
 * the word held selected with your phone's text menu, still until nothing is selected; a tap still goes to a line. Where it
 * is off (the iPhone), a hold is a tap.
 */
@HiddenFromObjC
@Composable
fun SyncedLyrics(
    lines: List<LrcLine>,
    position: (now: Long) -> Long,
    playing: Boolean,
    enabled: Boolean,
    style: TextStyle,
    frame: LyricsFrame,
    tones: LineTones = themeTones(),
    ui: PlayerUi?,
    entry: LedgerEntry?,
    quote: MutableState<Quote?>,
    onLine: (LrcLine) -> Unit,
) {
    val look = rememberLyricsLook()
    val shown = look.style(style, playing = false)
    val reduced = LocalReducedMotion.current
    // The line playing, from the [position] as the clock ticks: the lines recompose only as it changes, never at each tick (u2fix).
    val clock = rememberClockState(playing)
    // Woken as the next line starts, not at the tick after it: up to a tick late, each line lit late (u5fix). Each wake
    // counts, even in the same millisecond as the last.
    var woken by remember { mutableStateOf(0L, neverEqualPolicy()) }
    val latest by rememberUpdatedState(position)
    val at by remember(lines) { derivedStateOf { currentLine(lines, latest(maxOf(clock.value, woken))) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lines, at, playing, lifecycle) {
        val next = nextStart(lines, at)
        if (!playing || next >= lines.size) return@LaunchedEffect
        // One wake a line: one that comes early (a slower speed) or never sees the song move (a test's clock, a line past
        // the song's end) leaves it to the tick, never waits again and again. None while the app is stopped, as the clock.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(lines[next].timeMs - latest(sinceBootNanos() / 1_000_000))
            woken = sinceBootNanos() / 1_000_000
        }
    }
    // Opened at the line playing, never at the top to scroll from (u5fix).
    val list = rememberLazyListState(initialFirstVisibleItemIndex = at.coerceAtLeast(0))
    // Until the lines first follow the song: that first follow is at once, so they open with the line playing in place.
    val opening = remember { Kept(true) }
    var follow by remember { mutableStateOf(LyricsFollow()) }
    // The line the list last went toward, with the lines it is a place in: a jump from it (a seek) ends the wait.
    val last = remember { Kept(LinePlace(lines, at)) }
    // Whether a tap on a line seeks, decided as each finger touches ([lineTapSeeks]).
    val taps = remember { Kept(true) }
    // Whether the list scrolls by the lines' own follow ([followLine]): any other scroll is the user's.
    val following = remember { Kept(false) }
    // Where the last finger landed on the lines, for the word a hold selects; null once it lifts.
    val landed = remember { Kept<Offset?>(null) }
    // The line held to select its words; null while the lines follow the song. The next song's lines end it
    // ([SelectableLyrics]), after Quote's card if one is open.
    var held by remember { mutableStateOf<HeldLine?>(null) }
    val holding = rememberUpdatedState(held != null)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    // A finger on the selectable text is the text's.
                    if (holding.value) return@awaitEachGesture
                    landed.value = down.position
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        // The finger whose hold made the text stays with it to the lift: it never drags the player.
                        if (holding.value) event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    landed.value = null
                }
            },
    ) {
        val viewport = constraints.maxHeight
        val padTop = (viewport * frame.top).roundToInt()
        val padBottom = (viewport * frame.bottom).roundToInt()
        val density = LocalDensity.current
        // A smart cast: [held] is state.
        val holdingLine = held
        if (holdingLine != null && ui != null) {
            val side = frame.sides + LINE_SIDE
            LocalUiGraph.current.SelectableLyrics(
                lines.map { shownLine(it.text) },
                shown,
                look.align,
                gap = LINE_PADDING_V * 2,
                padding = with(density) { PaddingValues(start = side, end = side, top = padTop.toDp() + LINE_PADDING_V, bottom = padBottom.toDp() + LINE_PADDING_V) },
                ui,
                entry,
                quote,
                enabled = enabled,
                fade = true,
                held = holdingLine,
            ) {
                held = null
                // Back to the lines, left alone a while as after any touch: the lines the song went on to meanwhile are no
                // seek, which would follow at once (council u5).
                last.value = LinePlace(lines, at)
                follow = follow.touched(sinceBootNanos() / 1_000_000)
            }
            return@BoxWithConstraints
        }
        LaunchedEffect(at, follow, viewport, lifecycle) {
            if (last.value.at != at) {
                val moved = followed(follow, last.value, at, lines)
                last.value = LinePlace(lines, at)
                if (moved != follow) {
                    follow = moved
                    return@LaunchedEffect
                }
            }
            // Not while the app is stopped, as the clock: the lines go back to their place as it comes back.
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay(follow.waitMs(sinceBootNanos() / 1_000_000))
                // A finger still on the list: its lift starts the wait again.
                if (!follow.follows(sinceBootNanos() / 1_000_000)) return@repeatOnLifecycle
                following.value = true
                try {
                    // Left alone a while ([LyricsFollow.touched]), it glides back; anything else is a seek, a tap or the song going on.
                    followLine(LazyLines(list), at, padTop, viewport, frame.anchor, smooth = !reduced && !opening.value, seek = follow == LyricsFollow())
                } finally {
                    following.value = false
                }
                opening.value = false
            }
        }
        // A scroll with no finger on the list that is not its follow (TalkBack's) is a touch, as it starts and as it ends.
        LaunchedEffect(list) {
            var theirs = false
            snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
                if (scrolling) theirs = !following.value && !follow.held
                // A finger that landed meanwhile holds them still: its lift starts the wait.
                if (theirs && !follow.held) follow = follow.touched(sinceBootNanos() / 1_000_000)
                if (!scrolling) theirs = false
            }
        }
        val fade = with(density) { LYRICS_FADE.toPx() }
        LazyColumn(
            state = list,
            userScrollEnabled = enabled,
            // The lines dissolve into the top and bottom edges instead of being cut; every frame keeps more room than
            // the fade above its first line and below its last, so each can still rest in full view.
            modifier = Modifier
                .fillMaxSize()
                // Any finger on the list holds it from the moment it touches, scrolling or not; the wait starts as the last one lifts.
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.any { it.changedToDownIgnoreConsumed() }) {
                                taps.value = lineTapSeeks(event.changes.count { it.pressed }, list.isScrollInProgress)
                            }
                            // A finger exploring the screen with TalkBack, hovering, holds them too.
                            val hovering = (event.type == PointerEventType.Enter || event.type == PointerEventType.Move) && event.changes.any { it.type == PointerType.Touch }
                            val pressed = hovering || event.changes.any { it.pressed }
                            if (pressed != follow.held) follow = if (pressed) follow.down(sinceBootNanos() / 1_000_000) else follow.up(sinceBootNanos() / 1_000_000)
                            if (!pressed) {
                                // Once the lift's tap, if any, is done: TalkBack's taps come without a finger.
                                awaitPointerEvent(PointerEventPass.Final)
                                taps.value = true
                            }
                        }
                    }
                }
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val edge = (fade / size.height).coerceIn(0f, 0.5f)
                    drawRect(Brush.verticalGradient(0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                },
            contentPadding = with(density) { PaddingValues(start = frame.sides, end = frame.sides, top = padTop.toDp(), bottom = padBottom.toDp()) },
        ) {
            itemsIndexed(lines, contentType = { _, _ -> "line" }) { i, line ->
                LyricLine(
                    line,
                    lineColor(lineState(lines, at, i), tones),
                    shown,
                    look.align,
                    reduced,
                    enabled,
                    onHold = {
                        // Where its words show now, for the text to show them there.
                        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }
                        if (item != null) held = HeldLine(i, item.offset - list.layoutInfo.viewportStartOffset + with(density) { LINE_PADDING_V.roundToPx() }, landed.value)
                    }.takeIf { ui != null && LocalUiGraph.current.features.selectLyrics },
                ) {
                    if (taps.value) {
                        follow = follow.tapped()
                        onLine(line)
                    }
                }
            }
        }
    }
}

/**
 * One synced line, all of it in one colour that fades over the token's 300 ms, linear (colour only, never its size). A
 * tap goes there ([onTap]); a hold selects its words ([onHold]; TalkBack: double-tap and hold), where lines may be selected.
 */
@Composable
private fun LyricLine(line: LrcLine, tone: Color, style: TextStyle, align: TextAlign, reduced: Boolean, enabled: Boolean, onHold: (() -> Unit)?, onTap: () -> Unit) {
    val text = remember(line.text) { shownLine(line.text) }
    val label = stringResource(Res.string.player_line_at, clock(line.timeMs), text)
    val select = stringResource(Res.string.lyrics_select)
    val color by animateColorAsState(tone, motion(tween(Motion.OPEN_MS, easing = LinearEasing), reduced), label = "line colour")
    Text(
        text,
        style = style,
        textAlign = align,
        color = color,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            // The text's own hold buzzes as it selects the word.
            .combinedClickable(enabled = enabled, role = Role.Button, onLongClickLabel = select, onLongClick = onHold, hapticFeedbackEnabled = false, onClick = onTap)
            .semantics { contentDescription = label }
            .padding(horizontal = LINE_SIDE, vertical = LINE_PADDING_V),
    )
}

/** The room above and below a synced line's text, and beside it, inside its tap area. */
@HiddenFromObjC
val LINE_PADDING_V = 6.dp
private val LINE_SIDE = 8.dp

/** The lines as [followLine] sees them: where a line is laid out ([laidOut]: its top and height, px), and two ways to scroll. */
@HiddenFromObjC
interface LineList {
    fun laidOut(index: Int): Pair<Int, Int>?

    suspend fun jumpTo(index: Int, offset: Int, smooth: Boolean)

    suspend fun moveBy(px: Int, smooth: Boolean)
}

/**
 * Scrolls to the line [at] until its middle sits at [anchor] of the [viewport]: from where it is when laid out, else
 * to its row first, its top at the anchor (on screen whatever its height; one guessed from another line put a short
 * line above the list, Grok P2), then by what is left once its own height is known. Smooth on the standard curve, or at
 * once; a row off screen after a [seek] at once, never a glide through the lines between. Before the first line ([at]
 * below 0: the song's start, or the same song again for Repeat one) the list goes back to its start, as a song just
 * begun shows it.
 */
@HiddenFromObjC
suspend fun followLine(list: LineList, at: Int, padTop: Int, viewport: Int, anchor: Float, smooth: Boolean, seek: Boolean) {
    if (at < 0) return list.jumpTo(0, 0, smooth && !seek)
    if (list.laidOut(at) == null) list.jumpTo(at, followOffset(padTop, viewport, anchor), smooth && !seek)
    val (top, size) = list.laidOut(at) ?: return
    val delta = followDelta(top, size, viewport, anchor)
    if (delta != 0) list.moveBy(delta, smooth)
}

/** A LazyColumn's lines for [followLine]: tops measured from the list's top. */
private class LazyLines(private val list: LazyListState) : LineList {
    override fun laidOut(index: Int): Pair<Int, Int>? {
        val info = list.layoutInfo
        return info.visibleItemsInfo.firstOrNull { it.index == index }?.let { (it.offset - info.viewportStartOffset) to it.size }
    }

    override suspend fun jumpTo(index: Int, offset: Int, smooth: Boolean) {
        if (smooth) list.animateScrollToItem(index, offset) else list.scrollToItem(index, offset)
    }

    override suspend fun moveBy(px: Int, smooth: Boolean) {
        if (smooth) list.animateScrollBy(px.toFloat(), tween(Motion.OPEN_MS, easing = Motion.Standard)) else list.scrollBy(px.toFloat())
    }
}

/** How far the lyrics fade into the list's top and bottom edges. */
@HiddenFromObjC
val LYRICS_FADE = 28.dp

/** Each view's frame, after the prototype's: the cover's back (.lplines, 38% anchor) and full lyrics (.flines, 40%). */
@HiddenFromObjC
val PanelFrame = LyricsFrame(sides = 12.dp, top = 0.26f, anchor = 0.38f, bottom = 0.52f)
@HiddenFromObjC
val FullFrame = LyricsFrame(sides = 16.dp, top = 0.38f, anchor = 0.4f, bottom = 0.45f)

/**
 * Plain lyrics of the song [ui] plays as still text, with the "Aa" choices, as the app's [UiGraph.SelectableLyrics] draws
 * them: on Android words to select with your phone's text menu, Quote and Copy all lyrics ([entry], its ledger entry), when
 * [enabled]; on the iPhone words only, till U3f's f-4.
 */
@HiddenFromObjC
@Composable
fun StillLyrics(lines: List<String>, style: TextStyle, padding: PaddingValues, ui: PlayerUi, entry: LedgerEntry?, quote: MutableState<Quote?>, enabled: Boolean = true) {
    val look = rememberLyricsLook()
    LocalUiGraph.current.SelectableLyrics(lines, look.style(style, playing = false, still = true), look.align, gap = 4.dp, padding, ui, entry, quote, enabled, fade = false, held = null, onDone = null)
}

/**
 * The lyrics text: full screen (.flines: 25 sp lines, 21 sp plain), the cover's back (.lplines: 19, 17 plain). The line
 * playing keeps its size (the user's rule, against the prototype's growing line): only its colour changes.
 */
@HiddenFromObjC
val FullLine = display(25, 33, -0.015)
@HiddenFromObjC
val FullStill = display(21, 31, weight = 560)
@HiddenFromObjC
val PanelLine = display(19, 25, -0.01)
@HiddenFromObjC
val PanelStill = display(17, 26, weight = 560)

/** "Finding lyrics", "No lyrics yet" (.lpstate b), and the "Aa" button's letters. */
@HiddenFromObjC
val LyricsStateTitle = display(19, 24, -0.01)
@HiddenFromObjC
val AaLetters = display(16, 16, -0.02, weight = 650)

/**
 * Whether a finger touching the lines may seek with a tap: only as the one finger on them, and never one that stops a
 * scroll or a fling (the lines still moving as it touched), which only stops them.
 */
@HiddenFromObjC
fun lineTapSeeks(fingers: Int, scrolling: Boolean): Boolean = fingers == 1 && !scrolling

/** After the user scrolls the lyrics, the list is left alone this long (the prototype's 3.5 s). */
@HiddenFromObjC
const val LEAVE_ALONE_MS = 3_500L

/**
 * Whether the synced lines follow the song: not while the user scrolls them, nor for [LEAVE_ALONE_MS] after their
 * last touch ([touchedAt], [sinceBootNanos] in ms); a tap on a line follows again at once (the prototype's rule). A seek
 * while a finger rests on them ([jumped]) leaves them under it, and they follow as it lifts.
 */
@HiddenFromObjC
@Immutable
data class LyricsFollow(val touchedAt: Long = NEVER, val held: Boolean = false, val jumped: Boolean = false) {
    /** The list was touched and let go at [now]: a seek meanwhile is spent by the wait. */
    fun touched(now: Long): LyricsFollow = copy(touchedAt = now, held = false, jumped = false)

    fun tapped(): LyricsFollow = LyricsFollow()

    /** Never while a finger is on the list ([held]), however long and however still; else once the wait is over. */
    fun follows(now: Long): Boolean = !held && now - touchedAt >= LEAVE_ALONE_MS

    /** A finger touched the list, moving or not: it stays where it is for as long as one is on it. */
    fun down(now: Long): LyricsFollow = copy(touchedAt = now, held = true)

    /** The last finger lifted: the wait starts now, or, after a seek meanwhile, it follows at once. */
    fun up(now: Long): LyricsFollow = if (jumped) tapped() else copy(touchedAt = now, held = false)

    /**
     * The line playing went [from] one line [to] another: on to the [next] (or nowhere) the wait goes on; a seek ends it,
     * though never under a finger, where it waits for the lift.
     */
    fun moved(from: Int, to: Int, next: Int = from + 1): LyricsFollow = if (to == from || to == next) this else jump()

    /** The song went elsewhere (a seek, other lines): it follows at once, or under a finger as it lifts. */
    fun jump(): LyricsFollow = if (held) copy(jumped = true) else tapped()

    /** How long until it follows again: 0 when it does. */
    fun waitMs(now: Long): Long = (touchedAt + LEAVE_ALONE_MS - now).coerceAtLeast(0)

    private companion object {
        const val NEVER = Long.MIN_VALUE / 2
    }
}

/**
 * How far to scroll so the line playing, laid out [itemTop] px from the list's top and [itemSize] px tall, has its
 * middle at [anchor] (a share of the list's [viewport] height): positive scrolls on.
 */
@HiddenFromObjC
fun followDelta(itemTop: Int, itemSize: Int, viewport: Int, anchor: Float): Int = itemTop - (viewport * anchor - itemSize / 2f).roundToInt()

/**
 * The offset to scroll to a line not laid out yet (LazyListState.scrollToItem): its top lands under the list's top
 * padding ([padTop]) less the offset, so this puts its top at [anchor] of the [viewport].
 */
@HiddenFromObjC
fun followOffset(padTop: Int, viewport: Int, anchor: Float): Int = padTop - (viewport * anchor).roundToInt()

@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.books.BOOK_SKIP_MS
import app.lyrify.books.BookNow
import app.lyrify.books.BookPlace
import app.lyrify.books.bookNow
import app.lyrify.books.bookNowAt
import app.lyrify.books.chapterPlace
import app.lyrify.books.chapterTicks
import app.lyrify.books.nextChapter
import app.lyrify.books.noChapters
import app.lyrify.books.playingBook
import app.lyrify.books.previousChapter
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.FileStage
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Repeat
import app.lyrify.player.ShuffleStep
import app.lyrify.player.onLiveCamp
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_next_chapter
import app.lyrify.sharedui.book_no_chapters
import app.lyrify.sharedui.book_previous_chapter
import app.lyrify.sharedui.books_chapters
import app.lyrify.sharedui.player_back_seconds
import app.lyrify.sharedui.player_forward_seconds
import app.lyrify.sharedui.player_next
import app.lyrify.sharedui.player_pause
import app.lyrify.sharedui.player_play
import app.lyrify.sharedui.player_position
import app.lyrify.sharedui.player_previous
import app.lyrify.sharedui.player_queue
import app.lyrify.sharedui.player_repeat_all
import app.lyrify.sharedui.player_repeat_off
import app.lyrify.sharedui.player_repeat_one
import app.lyrify.sharedui.player_shuffle_off
import app.lyrify.sharedui.player_shuffle_on
import app.lyrify.sharedui.player_shuffle_smart
import app.lyrify.sharedui.player_shuffled
import app.lyrify.sharedui.player_undo
import app.lyrify.sharedui.player_unshuffled
import app.lyrify.sharedui.suggest_smart_on
import app.lyrify.sinceBootNanos
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.abs
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// The player's controls near the thumb (P1): the progress bar, the main row (seek back, Previous, Play/Pause, Next,
// seek forward) and the secondary row (Shuffle, Queue, the heart, Library, Repeat). PlayerScreen.kt lays them out.

// The seek buttons', the drags' and the clock's rules

/** How long a seek button is held before the jump repeats, and how often it repeats then. */
@HiddenFromObjC
const val HOLD_DELAY_MS: Long = 420
@HiddenFromObjC
const val HOLD_EVERY_MS: Long = 260

/** The seek button's icon for a jump of [seconds] back or forward ("Skip amounts"); another amount shows the default's. */
@HiddenFromObjC
fun seekIcon(back: Boolean, seconds: Int): Int = when (seconds) {
    5 -> if (back) glyph(Glyph.REPLAY_5) else glyph(Glyph.FORWARD_5)
    10 -> if (back) glyph(Glyph.REPLAY_10) else glyph(Glyph.FORWARD_10)
    15 -> if (back) glyph(Glyph.REPLAY_15) else glyph(Glyph.FORWARD_15)
    30 -> if (back) glyph(Glyph.REPLAY_30) else glyph(Glyph.FORWARD_30)
    else -> if (back) glyph(Glyph.REPLAY_30) else glyph(Glyph.FORWARD_10)
}

/**
 * How many jumps a seek button pressed for [heldMs] has made: let go before [HOLD_DELAY_MS], one, at the lift; held, one
 * at [HOLD_DELAY_MS], then one every [HOLD_EVERY_MS] ([seekPress]).
 */
@HiddenFromObjC
fun jumpsWhileHeld(heldMs: Long): Int = if (heldMs < HOLD_DELAY_MS) 1 else 1 + ((heldMs - HOLD_DELAY_MS) / HOLD_EVERY_MS).toInt()

/** What a finger pressed on a seek button is so far ([seekPress]). */
@HiddenFromObjC
enum class SeekPress { WAIT, JUMP, NONE }

/**
 * A finger pressed on a seek button, [moved] dp from where it landed: once the player's drag would decide on it
 * ([playerSwipe], past its 12 dp lock), or has taken it first ([consumed]), no press at all ([SeekPress.NONE]: a drag
 * down that minimises, or a finger sliding off); lifted before that, a tap ([SeekPress.JUMP], one jump, a small drift
 * too); else still a press ([SeekPress.WAIT]), which held past [HOLD_DELAY_MS] starts the jumps. Never a jump at the
 * press itself: it may be a drag down's start.
 */
@HiddenFromObjC
fun seekPress(moved: Offset, lifted: Boolean, consumed: Boolean): SeekPress = when {
    consumed || playerSwipe(moved.x, moved.y, inEdge = false) != SheetDrag.WAIT -> SeekPress.NONE
    lifted -> SeekPress.JUMP
    else -> SeekPress.WAIT
}

/**
 * A drag on the seek bar or an A-B handle, [moved] px from where it landed: past the touch [slop], mostly sideways (45
 * degrees too) it is theirs ([SheetDrag.TAKE]); mostly up or down it is left, unconsumed, to what is under it
 * ([SheetDrag.LEAVE]), so a drag down from the bar minimises the player ([playerSwipe]); until then, wait.
 */
@HiddenFromObjC
fun sidewaysDrag(moved: Offset, slop: Float): SheetDrag = when {
    moved.getDistance() <= slop -> SheetDrag.WAIT
    abs(moved.x) >= abs(moved.y) -> SheetDrag.TAKE
    else -> SheetDrag.LEAVE
}

/** How far a drag goes before it locks to an axis. */
@HiddenFromObjC
const val SWIPE_LOCK_DP: Float = 12f

/** The axis a drag on the cover, or anywhere on the player, keeps once it is clear. */
@HiddenFromObjC
enum class SwipeAxis { SIDEWAYS, DOWN }

/** The axis a drag of [dx], [dy] (dp) locks to: sideways past 12 dp and more than down, down past 12 dp and more than sideways; null until then. */
@HiddenFromObjC
fun swipeAxis(dx: Float, dy: Float): SwipeAxis? = when {
    abs(dx) > SWIPE_LOCK_DP && abs(dx) > abs(dy) -> SwipeAxis.SIDEWAYS
    dy > SWIPE_LOCK_DP && dy > abs(dx) -> SwipeAxis.DOWN
    else -> null
}

/**
 * What the player makes of a finger [dx], [dy] dp from where it landed that nothing on it has taken (the seek bar, the
 * cover's sideways swipe, a list scrolling): down first ([swipeAxis]) it drags the player ([SheetDrag.TAKE]); sideways,
 * or up past [SWIPE_LOCK_DP], it is left to what is under it; until then, wait. One that landed in the system's gesture
 * edge ([inEdge]) is the system's back, never the player's.
 */
@HiddenFromObjC
fun playerSwipe(dx: Float, dy: Float, inEdge: Boolean): SheetDrag {
    if (inEdge) return SheetDrag.LEAVE
    return when (swipeAxis(dx, dy)) {
        SwipeAxis.DOWN -> SheetDrag.TAKE
        SwipeAxis.SIDEWAYS -> SheetDrag.LEAVE
        null -> if (dy < -SWIPE_LOCK_DP) SheetDrag.LEAVE else SheetDrag.WAIT
    }
}

/**
 * How often the lock screen's bar moves on while the song plays: about a pixel of a bar [widthPx] wide at a time, so it
 * glides, never more often than every frame, and at least four times a second for the time shown.
 */
@HiddenFromObjC
fun lockBarTickMs(durationMs: Long, widthPx: Int): Long =
    if (durationMs > 0 && widthPx > 0) (durationMs / widthPx).coerceIn(FRAME_MS, TIME_TICK_MS) else TIME_TICK_MS

private const val FRAME_MS = 16L
private const val TIME_TICK_MS = 250L

/** Elapsed realtime, ticking while [running], for positions that move on. */
@Composable
fun rememberClock(running: Boolean, everyMs: Long = 250): Long = rememberClockState(running, everyMs).value

/**
 * [rememberClock] as a state, for a reader that draws or derives: read in a draw lambda, a tick redraws without
 * recomposing; read in a derivedStateOf, only a change of what it derives recomposes. Each tick lands on the frame after
 * [everyMs], so a reader that draws moves as the screen draws.
 */
@Composable
fun rememberClockState(running: Boolean, everyMs: Long = 250): State<Long> {
    // Only while the app is started: with the screen off or the app in the background it never wakes the app, and it
    // catches up as the app comes back (council u2, round 3).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(sinceBootNanos() / 1_000_000, running, everyMs, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = sinceBootNanos() / 1_000_000
            while (running) {
                delay(everyMs)
                // A frame wait that never ends while it plays: a Compose or Espresso test lets it go, so the screen can
                // settle even on a short clip's 16 ms tick.
                withInfiniteAnimationFrameMillis {}
                value = sinceBootNanos() / 1_000_000
            }
        }
    }
}

// The controls

/**
 * The progress bar: a 6 dp track in a 48 dp touch area, a tap or a sideways drag seeks (on release), and the times under
 * it. A mostly vertical drag on it is the player's ([detectSidewaysDrag]). The fill and the knob read the clock as they
 * are drawn and placed, about a pixel at a time while it plays; only the second shown (the time, and what TalkBack hears)
 * recomposes it, once a second (u2fix). [onTop]: its view is the top one, not under another.
 */
@Composable
fun ProgressBar(ui: PlayerUi, onTop: Boolean, onSeek: (Long) -> Unit, marks: @Composable () -> Unit = {}) {
    var width by remember { mutableIntStateOf(0) }
    // The fill and the knob move on about a pixel at a time, as the lock screen's bar does ([lockBarTickMs]): on a short
    // clip they glide, on a song they draw a few times a second, not on every frame (they read it as they are drawn and
    // placed; nothing recomposes for it). With reduced motion, or under another view (where a back swipe's peek still
    // finds them in place), they step twice a second; paused, the clock stops and so do they (council u2, rounds 2 and 3).
    val now = rememberClockState(ui.playing, everyMs = if (LocalReducedMotion.current || !onTop) 500 else lockBarTickMs(ui.durationMs, width))
    val position by remember(ui) { derivedStateOf { ui.positionAt(now.value) / 1_000 * 1_000 } }
    val duration = ui.durationMs
    var dragging by remember { mutableStateOf<Float?>(null) }
    val share = dragging ?: ringShare(position, duration)
    val drawn = { dragging ?: ringShare(ui.positionAt(now.value), duration) }
    val highlight = LocalBrandColors.current.highlight
    val label = stringResource(Res.string.player_position)
    val state = "${clock(position)} / ${clock(duration)}"
    val seek by rememberUpdatedState(onSeek)
    // Left to right in every language, as media bars are: the fill, the knob, a tap or a drag, and the marks agree
    // (council u2, round 2).
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(TOUCH)
                .onSizeChanged { width = it.width }
                .semantics {
                    contentDescription = label
                    stateDescription = state
                    progressBarRangeInfo = ProgressBarRangeInfo(share, 0f..1f)
                    setProgress { value ->
                        if (duration > 0) seek((value.coerceIn(0f, 1f) * duration).toLong())
                        duration > 0
                    }
                }
                .pointerInput(duration) {
                    detectTapGestures { offset -> if (duration > 0) seek((offset.x / size.width).coerceIn(0f, 1f).times(duration).toLong()) }
                }
                .pointerInput(duration) {
                    detectSidewaysDrag(
                        onDragEnd = {
                            dragging?.let { if (duration > 0) seek((it * duration).toLong()) }
                            dragging = null
                        },
                        onDragCancel = { dragging = null },
                    ) { change, _ -> dragging = (change.position.x / size.width).coerceIn(0f, 1f) }
                },
        ) {
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(highlight.copy(alpha = 0.16f)))
            // On a layer of its own: a tick draws this strip again, never the player's column that holds it.
            Box(Modifier.fillMaxWidth().height(6.dp).graphicsLayer().drawBehind { drawRoundRect(highlight, size = size.copy(width = size.width * drawn()), cornerRadius = CornerRadius(size.height / 2)) })
            // P2: the bookmarks' ticks and the part repeating.
            marks()
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val knob by animateFloatAsState(if (dragging != null) KNOB_DRAG_SCALE else 1f, motion(tween(Motion.QUICK_MS), LocalReducedMotion.current), label = "knob")
                Box(
                    Modifier
                        .offset { IntOffset((maxWidth * drawn() - 11.dp).roundToPx(), 0) }
                        .size(22.dp)
                        .graphicsLayer {
                            scaleX = knob
                            scaleY = knob
                        }
                        .background(MaterialTheme.colorScheme.background, CircleShape)
                        .padding(3.dp)
                        .background(highlight, CircleShape),
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            val style = MaterialTheme.typography.bodySmall.tabular()
            Text(clock(dragging?.let { (it * duration).toLong() } ?: position), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(clock(duration), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * A drag along the seek bar or an A-B handle, decided once it has passed the touch slop ([sidewaysDrag]). Mostly
 * sideways, it is taken: every move consumed, [onDragStart], then [onDrag] with the move's x (the first time all of it
 * since the finger landed), and [onDragEnd] at the lift ([onDragCancel] if the finger is lost). Mostly up or down, or
 * taken first by the player's drag (seen on the Final pass), it is left alone, unconsumed, and nothing is called.
 */
@HiddenFromObjC
suspend fun PointerInputScope.detectSidewaysDrag(
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onDragStart: () -> Unit = {},
    onDrag: (change: PointerInputChange, dx: Float) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val slop = viewConfiguration.touchSlop
        var moved = Offset.Zero
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (!change.pressed || change.isConsumed) return@awaitEachGesture
            moved += change.positionChange()
            when (sidewaysDrag(moved, slop)) {
                SheetDrag.LEAVE -> return@awaitEachGesture
                SheetDrag.TAKE -> {
                    change.consume()
                    onDragStart()
                    onDrag(change, moved.x)
                    break
                }
                SheetDrag.WAIT -> {
                    awaitPointerEvent(PointerEventPass.Final)
                    if (change.isConsumed) return@awaitEachGesture
                }
            }
        }
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
            if (change == null) {
                onDragCancel()
                return@awaitEachGesture
            }
            if (!change.pressed) {
                onDragEnd()
                return@awaitEachGesture
            }
            onDrag(change, change.takeMoveX())
        }
    }
}

/** This change's move along x, the change then consumed: read first, as a consumed change reports no move at all. */
@HiddenFromObjC
fun PointerInputChange.takeMoveX(): Float {
    val dx = positionChange().x
    consume()
    return dx
}

/**
 * Back N s, Previous, Play/Pause, Next, Forward N s: the seek buttons smaller, showing the chosen amounts. In a [book],
 * 30 s each way, and Previous and Next go by chapter ([chapterStep]), with the chapter icons ([stepIcons]). In a Camp,
 * [steer] takes Previous, Next and the seeks where the Camp says (CampScreen.kt); Play/Pause stays this phone's own.
 * With nothing loaded (no [ui], in a Camp whose song is not here) the seeks are off, Previous and Next go to [steer] and
 * are off without it, and Play is on only for one who paused here, back into the Camp ([onRejoin]).
 */
@Composable
fun MainRow(ui: PlayerUi?, settings: Settings, connection: PlayerUiPort, book: BookNow? = null, steer: ((CampAction, Long?) -> Unit)? = null, onRejoin: (() -> Unit)? = null) {
    val back = if (book != null) BOOK_SKIP_S else settings.playback.skipBackSeconds
    val forward = if (book != null) BOOK_SKIP_S else settings.playback.skipForwardSeconds
    val icons = stepIcons(book != null)
    fun placeNow(): Long = ui?.positionAt(sinceBootNanos() / 1_000_000) ?: 0
    // Left to right in every language, as the progress bar above it and Material's playback controls are: back, Previous,
    // Play, Next, forward (council u2, round 3).
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            SeekJump(seekIcon(back = true, back), pluralStringResource(Res.plurals.player_back_seconds, back, plainNumber(back.toLong())), enabled = ui != null) {
                if (steer != null) steer(CampAction.SEEK, (placeNow() - back * 1_000L).coerceAtLeast(0)) else connection.seekBy(-back * 1_000L)
            }
            if (ui != null && book != null) {
                RoundButton(icons.first, stringResource(Res.string.book_previous_chapter), size = 56.dp, iconSize = 38.dp) { chapterStep(connection, ui, book, forward = false) }
            } else {
                RoundButton(icons.first, stringResource(Res.string.player_previous), size = 56.dp, iconSize = 38.dp, enabled = ui != null || steer != null) { if (steer != null) steer(CampAction.PREVIOUS, null) else connection.previous() }
            }
            val chrome = LocalChromeColors.current
            val label = stringResource(if (ui?.playing == true) Res.string.player_pause else Res.string.player_play)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .alpha(if (ui != null || onRejoin != null) 1f else DISABLED_ALPHA)
                    .size(76.dp)
                    .shadow(12.dp, CircleShape, ambientColor = chrome.shadowStrong, spotColor = chrome.shadowStrong)
                    .clip(CircleShape)
                    .background(chrome.action, CircleShape)
                    .clickable(interactionSource = null, indication = PressIndication(tint = chrome.onAction), enabled = ui != null || onRejoin != null, role = Role.Button, onClick = onRejoin ?: connection::playPause)
                    .semantics { contentDescription = label },
            ) {
                PlayPauseIcon(ui?.playing == true, tint = chrome.onAction, modifier = Modifier.size(40.dp))
            }
            if (ui != null && book != null) {
                RoundButton(icons.second, stringResource(Res.string.book_next_chapter), size = 56.dp, iconSize = 38.dp) { chapterStep(connection, ui, book, forward = true) }
            } else {
                RoundButton(icons.second, stringResource(Res.string.player_next), size = 56.dp, iconSize = 38.dp, enabled = ui != null || steer != null) { if (steer != null) steer(CampAction.NEXT, null) else connection.next() }
            }
            SeekJump(seekIcon(back = false, forward), pluralStringResource(Res.plurals.player_forward_seconds, forward, plainNumber(forward.toLong())), enabled = ui != null) {
                if (steer != null) steer(CampAction.SEEK, placeNow() + forward * 1_000L) else connection.seekBy(forward * 1_000L)
            }
        }
    }
}

/**
 * The book playing in the player now; null for music. It follows the chapter playing, looked at twice a second while it
 * plays and the app is started, and changes (so its callers draw again) only when the chapter does: the player is not
 * redrawn on every tick.
 */
@Composable
fun rememberBookNow(ui: PlayerUi): BookNow? {
    val graph = LocalUiGraph.current
    val state = remember(graph) { graph.books }.state.collectAsStateWithLifecycle().value
    val playing = remember(ui.queue, ui.item, ui.library) { playingBook(ui.queue, ui.library, ui.item.uid) } ?: return null
    val latest by rememberUpdatedState(ui)
    fun look(): BookNow = bookNow(playing.book, playing.partIndex, latest.positionAt(sinceBootNanos() / 1_000_000), state)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val chapter by produceState(look().chapter, playing, state, ui, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = look().chapter
                if (!latest.playing) break
                delay(CHAPTER_LOOK_MS)
            }
        }
    }
    return remember(playing, state, chapter) { look() }
}

/** How often the player looks which chapter plays. */
private const val CHAPTER_LOOK_MS: Long = 500

/** On the progress bar of a single file with chapters: a tick where each chapter starts. Touches go to the bar. */
@Composable
fun ChapterTicks(ui: PlayerUi) {
    val now = rememberBookNow(ui) ?: return
    val ticks = remember(now.book, now.chapters, ui.durationMs) { chapterTicks(now, ui.durationMs) }
    if (ticks.isEmpty()) return
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.fillMaxWidth().height(TOUCH)) {
        val tick = Size(2.dp.toPx(), 10.dp.toPx())
        val mid = size.height / 2
        ticks.forEach { share -> drawRoundRect(ink.copy(alpha = TICK_ALPHA), Offset(size.width * share - tick.width / 2, mid - tick.height / 2), tick, CornerRadius(1.dp.toPx())) }
    }
}

private const val TICK_ALPHA = 0.7f

/**
 * Chapter [index] of the book playing ([now]) plays: a seek in the part playing (a single file's chapters), or its part
 * from the start, put back first when it was taken out of the queue ([PlayerUiPort.toChapter]).
 */
@HiddenFromObjC
fun goToChapter(connection: PlayerUiPort, now: BookNow, index: Int) {
    val place: BookPlace = chapterPlace(now, index)
    if (place.partIndex == now.partIndex) connection.seekTo(place.positionMs) else connection.toChapter(now, index)
}

/** The player's Previous and Next in a book: the chapter before (or this one's start) and the one after. */
@HiddenFromObjC
fun chapterStep(connection: PlayerUiPort, ui: PlayerUi, now: BookNow, forward: Boolean) {
    val fresh = bookNowAt(now, ui.positionAt(sinceBootNanos() / 1_000_000))
    val target = if (forward) nextChapter(fresh) else previousChapter(fresh)
    if (target != null) goToChapter(connection, fresh, target) else if (!forward) connection.seekTo(0)
}

/**
 * A seek button: a tap jumps once, at the lift; held still, the jumps start after a short hold and repeat
 * ([jumpsWhileHeld]), and the button keeps that finger to its lift. A finger the player's drag takes first, or that
 * slides off, is no press ([seekPress]): a drag down from the button minimises the player with no jump; a tap that
 * drifts a little short of that still jumps. TalkBack's tap jumps once. Not [enabled], neither does
 * anything, and TalkBack is offered no tap.
 */
@Composable
fun SeekJump(icon: Int, label: String, enabled: Boolean = true, jump: () -> Unit) {
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(jump)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(TOUCH)
            .clip(CircleShape)
            .semantics {
                contentDescription = label
                if (enabled) {
                    onClick {
                        latest()
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled) {
                if (enabled) awaitEachGesture {
                    val down = awaitFirstDown()
                    var moved = Offset.Zero
                    // A press, not yet a jump: nothing is consumed, so a drag down stays the player's.
                    val press = withTimeoutOrNull(HOLD_DELAY_MS) {
                        var now = SeekPress.WAIT
                        while (now == SeekPress.WAIT) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            if (change == null) {
                                now = SeekPress.NONE
                            } else {
                                moved += change.positionChange()
                                now = seekPress(moved / density, lifted = !change.pressed, consumed = change.isConsumed)
                                // Still a press: unless the player's drag took this move after the button saw it.
                                if (now == SeekPress.WAIT) {
                                    awaitPointerEvent(PointerEventPass.Final)
                                    if (change.isConsumed) now = SeekPress.NONE
                                }
                            }
                        }
                        now
                    }
                    when (press) {
                        SeekPress.JUMP -> latest()
                        // Held past the short hold: the jumps repeat while the finger stays, and it is the button's.
                        null -> {
                            val repeat = scope.launch {
                                while (true) {
                                    latest()
                                    delay(HOLD_EVERY_MS)
                                }
                            }
                            try {
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    moved += change.positionChange()
                                    change.consume()
                                    if (seekPress(moved / density, lifted = false, consumed = false) == SeekPress.NONE) repeat.cancel()
                                }
                            } finally {
                                repeat.cancel()
                            }
                        }
                        else -> Unit
                    }
                }
            },
    ) { Icon(painterOf(icon), contentDescription = null, modifier = Modifier.size(27.dp).alpha(if (enabled) 1f else DISABLED_ALPHA)) }
}

/** A place in the player's second row ([secondaryButtons]); [ROOM] is an empty one, so the others keep their places, or where [CHAPTERS] would be says a book has none ([noChapters]). */
@HiddenFromObjC
enum class PlayerButton { SHUFFLE, CHAPTERS, QUEUE, FAVOURITE, LIBRARY, REPEAT, ROOM }

/**
 * The second row, left to right (3.1, the user's: the heart in the middle, Library where the sleep timer was, which
 * moved to the "⋯"): Shuffle, Queue, the heart, Library and Repeat. A [book] never shuffles or repeats: Chapters takes
 * Shuffle's place when it has [chapters], and room is kept for what it lacks (for Chapters, [SecondaryRow] may say
 * "No chapters" there). Nor does the live Camp's queue ([camp]), which keeps the Camp's order and plays as Repeat off:
 * room is kept for both.
 */
@HiddenFromObjC
fun secondaryButtons(book: Boolean, chapters: Boolean, camp: Boolean): List<PlayerButton> = listOf(
    when {
        !book && !camp -> PlayerButton.SHUFFLE
        book && chapters -> PlayerButton.CHAPTERS
        else -> PlayerButton.ROOM
    },
    PlayerButton.QUEUE,
    PlayerButton.FAVOURITE,
    PlayerButton.LIBRARY,
    if (book || camp) PlayerButton.ROOM else PlayerButton.REPEAT,
)

/**
 * The second row ([secondaryButtons]): Shuffle, Queue, the heart, Library ([onLibrary]: the player closes onto the
 * Library item of the bottom bar) and Repeat, each 48 dp to touch. Toggles that are on show in the highlight colour,
 * with a bar. A [book] has Chapters in Shuffle's place when it has chapters, "No chapters" when they
 * could not be read or a long file has none ([noChapters]), and else room.
 */
@Composable
fun SecondaryRow(ui: PlayerUi, connection: PlayerUiPort, onQueue: () -> Unit, onLibrary: () -> Unit, book: BookNow? = null, onChapters: () -> Unit = {}) {
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val step = ui.queue.shuffleStep
    val graph = LocalUiGraph.current
    val books by remember(graph) { graph.books }.state.collectAsStateWithLifecycle()
    val chaptersFailed by graph.chaptersFailed.collectAsStateWithLifecycle()
    // A friend's Listen first copy (`kjbfile://`) is no song of the library: the heart asks "Keep this song?" first, then
    // loves the kept song, as the cover's double tap does.
    val incoming by remember(graph) { graph.songFiles.incoming }.collectAsStateWithLifecycle()
    val own = campOwnSong(ui.item.song, incoming)
    val (favourite, heart) = rememberHeart(own ?: ui.item.song)
    var keeping by remember(ui.item.song) { mutableStateOf(false) }
    val taps = LocalDoubleTaps.current
    // The Shuffle button's last message: a newer tap cancels it, so a step already left is never announced, nor undone.
    val shuffleSaid = remember { mutableStateOf<Job?>(null) }
    val repeat = ui.repeat
    val liveCamp by connection.liveCamp.collectAsStateWithLifecycle()
    Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
        secondaryButtons(book != null, book?.chapters?.isNotEmpty() == true, onLiveCamp(ui.queue, liveCamp)).forEachIndexed { at, button ->
            when (button) {
                // Off, Shuffle, Smart shuffle, and round again (Smart shuffle option A, user 2026-11-22); Smart shuffle wears
                // the suggestion mark, and its message's Undo goes back to plain Shuffle.
                PlayerButton.SHUFFLE -> ToggleButton(glyph(Glyph.SHUFFLE), stringResource(shuffleLabel(step)), on = step != ShuffleStep.OFF, badge = step == ShuffleStep.SMART, onColor = shuffleColor(step, LocalBrandColors.current)) {
                    val next = connection.cycleShuffle()
                    shuffleSaid.value?.cancel()
                    shuffleSaid.value = scope.launch {
                        if (next != ShuffleStep.SMART) {
                            toasts.show(Toast(getString(if (next == ShuffleStep.SHUFFLE) Res.string.player_shuffled else Res.string.player_unshuffled), glyph(Glyph.SHUFFLE)))
                        } else if (toasts.show(Toast(getString(Res.string.suggest_smart_on, plainNumber(graph.smartShuffleOneIn().toLong())), glyph(Glyph.EXPLORE), action = getString(Res.string.player_undo)))) {
                            connection.plainShuffle()
                        }
                    }
                }
                PlayerButton.CHAPTERS -> RoundButton(glyph(Glyph.FORMAT_LIST_NUMBERED), stringResource(Res.string.books_chapters), onClick = onChapters)
                PlayerButton.QUEUE -> RoundButton(glyph(Glyph.QUEUES), stringResource(Res.string.player_queue), onClick = onQueue)
                PlayerButton.FAVOURITE -> ToggleButton(if (favourite) glyph(Glyph.FAVORITE_FILL) else glyph(Glyph.FAVORITE), stringResource(heartLabel(favourite)), on = favourite, bar = false) {
                    // Only while the copy is here; gone, the heart is as for any song not here.
                    val path = incoming[ui.item.song.path.substringAfter("://")]?.takeIf { own == null && it.listen && it.stage == FileStage.SAVED }?.saved
                    if (path == null) heart() else scope.launch { if (graph.songFiles.onDisk(path)) keeping = true else heart() }
                }
                PlayerButton.LIBRARY -> RoundButton(DockTab.LIBRARY.icon, stringResource(DockTab.LIBRARY.label), onClick = onLibrary)
                PlayerButton.REPEAT -> ToggleButton(if (repeat == Repeat.ONE) glyph(Glyph.REPEAT_ONE) else glyph(Glyph.REPEAT), stringResource(repeatLabel(repeat)), on = repeat != Repeat.OFF) {
                    val next = connection.cycleRepeat()
                    scope.launch { toasts.show(Toast(getString(repeatLabel(next)), if (next == Repeat.ONE) glyph(Glyph.REPEAT_ONE) else glyph(Glyph.REPEAT))) }
                }
                // Said in Chapters' place and on a tap, never as a message by itself.
                PlayerButton.ROOM -> if (at == 0 && book != null && noChapters(book.book, books, chaptersFailed)) {
                    RoundButton(glyph(Glyph.FORMAT_LIST_NUMBERED), stringResource(Res.string.book_no_chapters), tint = LocalContentColor.current.copy(alpha = DISABLED_ALPHA)) {
                        scope.launch { toasts.show(Toast(getString(Res.string.book_no_chapters), glyph(Glyph.FORMAT_LIST_NUMBERED))) }
                    }
                } else {
                    Spacer(Modifier.size(TOUCH))
                }
            }
        }
    }
    if (keeping) CampSaveAsk(ui.item.song, onDismiss = { keeping = false }) { saved -> taps?.favourite(FavouriteTarget.Song(saved)) }
}

/** The Shuffle button's colour when on: Smart shuffle in suggestions' teal, so it reads apart from Shuffle's coral (user 2026-11-22). */
@HiddenFromObjC
fun shuffleColor(step: ShuffleStep, brand: BrandColors): Color = if (step == ShuffleStep.SMART) brand.suggestion else brand.highlight

private fun shuffleLabel(step: ShuffleStep): StringResource = when (step) {
    ShuffleStep.OFF -> Res.string.player_shuffle_off
    ShuffleStep.SHUFFLE -> Res.string.player_shuffle_on
    ShuffleStep.SMART -> Res.string.player_shuffle_smart
}

private fun repeatLabel(repeat: Repeat): StringResource = when (repeat) {
    Repeat.OFF -> Res.string.player_repeat_off
    Repeat.ALL -> Res.string.player_repeat_all
    Repeat.ONE -> Res.string.player_repeat_one
}

/** A toggle of the second row: in [onColor] (the highlight) with a bar while [on]; [badge]: the suggestion mark on its corner (Smart shuffle). */
@Composable
private fun ToggleButton(
    icon: Int,
    label: String,
    on: Boolean,
    bar: Boolean = true,
    badge: Boolean = false,
    onColor: Color = LocalBrandColors.current.highlight,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(TOUCH).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
    ) {
        Icon(painterOf(icon), contentDescription = null, tint = if (on) onColor else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(26.dp))
        if (badge) SuggestionBadge(Modifier.align(Alignment.Center).offset(9.dp, 7.dp))
        if (on && bar) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).size(14.dp, 3.dp).clip(CircleShape).background(onColor))
    }
}

/** The mark on the corner of the Shuffle button while Smart shuffle is on: the compass on a small disc. */
@Composable
fun SuggestionBadge(modifier: Modifier = Modifier) {
    Box(contentAlignment = Alignment.Center, modifier = modifier.size(14.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface)) {
        Icon(painterOf(glyph(Glyph.EXPLORE)), contentDescription = null, tint = LocalBrandColors.current.suggestion, modifier = Modifier.size(12.dp))
    }
}

/**
 * The main row's Previous and Next icons: in a [book] the chapter pair, the skip arrow pointing at KJB's book (back and
 * forward), so they read as this book's chapters, not the next song; for music the skip pair.
 */
@HiddenFromObjC
fun stepIcons(book: Boolean): Pair<Int, Int> =
    if (book) glyph(Glyph.CHAPTER_PREVIOUS) to glyph(Glyph.CHAPTER_NEXT) else glyph(Glyph.SKIP_PREVIOUS_FILL) to glyph(Glyph.SKIP_NEXT_FILL)

/** A book's jumps, in seconds (books/BookPlayback.kt): the player's and the lock screen's. */
@HiddenFromObjC
const val BOOK_SKIP_S: Int = (BOOK_SKIP_MS / 1_000).toInt()

/** The progress knob grows this much under the finger (the prototype's scale(1.3) over 0.12 s). */
@HiddenFromObjC
const val KNOB_DRAG_SCALE = 1.3f

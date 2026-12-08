package app.lyrify.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.R
import app.lyrify.player.AbPart
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.SLEEP_FADE_MS
import app.lyrify.player.SleepTimer
import app.lyrify.player.bookmarkTicks
import app.lyrify.player.sleepLeftMs
import app.lyrify.player.withEnd
import app.lyrify.player.withStart
import app.lyrify.suggestions.MoodChip
import app.lyrify.suggestions.MoodGraph
import kotlin.math.roundToInt

// The player's extras on the player itself (milestone P2): the chips row (speed, A-B, and the sleep timer while it runs;
// its row is in the player's "⋯" since 3.1), the A and B handles above the progress bar, and the bar's bookmark ticks
// and part. Their sheets and actions are in PlayerSheets.kt.

// The sleep chip

/** What the sleep chip says. */
sealed interface SleepShown {
    /** "23 min", rounded up. */
    data class Minutes(val minutes: Int) : SleepShown

    /** "0:42": under a minute; [fading] while the music fades. */
    data class Clock(val ms: Long, val fading: Boolean = false) : SleepShown

    data class Songs(val songs: Int) : SleepShown

    data object EndOfSong : SleepShown
}

/** The chip for [timer] with [leftMs] to go ([sleepLeftMs]). */
fun sleepShown(timer: SleepTimer, leftMs: Long?, playing: Boolean): SleepShown = when {
    playing && leftMs != null && leftMs <= SLEEP_FADE_MS -> SleepShown.Clock(leftMs, fading = true)
    timer is SleepTimer.BySongs -> if (timer.left > 1) SleepShown.Songs(timer.left) else SleepShown.EndOfSong
    leftMs != null && leftMs >= MINUTE_MS -> SleepShown.Minutes(((leftMs + MINUTE_MS - 1) / MINUTE_MS).toInt())
    else -> SleepShown.Clock(leftMs ?: 0)
}

private const val MINUTE_MS: Long = 60_000

/** What the sleep chip and the "⋯" row say while a timer runs: the short [text], and the [spoken] sentence for TalkBack. */
private data class SleepWords(val text: String, val spoken: String)

/** What a running [timer] says now, read again every half second; the chip recomposes only as what it says changes (u2fix). */
@Composable
private fun sleepWords(ui: PlayerUi, timer: SleepTimer): SleepWords {
    val now = rememberClockState(true, everyMs = 500)
    // Its last minute to the second, as [clock] shows it: no recomposition on the half-second ticks either (u2fix).
    val shown = remember(timer, ui) {
        derivedStateOf { sleepShown(timer, sleepLeftMs(timer, now.value, ui.positionAt(now.value), ui.durationMs, ui.speed), ui.playing).let { if (it is SleepShown.Clock) it.copy(ms = it.ms / 1_000 * 1_000) else it } }
    }.value
    val text = when (shown) {
        is SleepShown.Minutes -> stringResource(R.string.sleep_minutes_chip, shown.minutes)
        is SleepShown.Clock -> clock(shown.ms)
        is SleepShown.Songs -> pluralStringResource(R.plurals.sleep_songs_chip, shown.songs, shown.songs)
        SleepShown.EndOfSong -> stringResource(R.string.sleep_end_of_song)
    }
    val spoken = when (shown) {
        is SleepShown.Minutes -> pluralStringResource(R.plurals.sleep_chip_minutes, shown.minutes, shown.minutes)
        is SleepShown.Clock -> if (timer is SleepTimer.BySongs) stringResource(R.string.sleep_chip_end) else pluralStringResource(R.plurals.sleep_chip_minutes, 1, 1)
        is SleepShown.Songs -> pluralStringResource(R.plurals.sleep_chip_songs, shown.songs, shown.songs)
        SleepShown.EndOfSong -> stringResource(R.string.sleep_chip_end)
    }
    return SleepWords(text, if (shown is SleepShown.Clock && shown.fading) stringResource(R.string.sleep_chip_fading, spoken) else spoken)
}

/** The sleep timer's chip in the chips row while it runs, as the speed's: what is left; a tap opens its sheet. */
@Composable
private fun SleepChip(ui: PlayerUi, timer: SleepTimer, onOpen: () -> Unit) {
    val words = sleepWords(ui, timer)
    LyrifyChip(selected = true, onClick = onOpen, role = Role.Button, modifier = Modifier.semantics { contentDescription = words.spoken }, icon = R.drawable.ic_snooze) {
        Text(words.text, style = MaterialTheme.typography.labelLarge.tabular(), maxLines = 1)
    }
}

/** The sleep timer's tile in the player's "⋯" (3.1: its button left the second row): what is left, under its name, while one runs. */
@Composable
internal fun RowScope.SleepTile(ui: PlayerUi, onOpen: () -> Unit) {
    val context = LocalContext.current
    val timer = remember(context) { PlayerExtras.of(context) }.sleep.collectAsStateWithLifecycle().value
    val words = timer?.let { sleepWords(ui, it) }
    MenuTile(R.drawable.ic_snooze, stringResource(R.string.sleep_title), onOpen, supporting = words?.text, description = words?.spoken)
}

// The chips row

/**
 * The chips row while something is on: the speed (not 1×, or a moved pitch), the part repeating, and the sleep timer
 * running. In a [camp] neither the speed nor the part: a live Camp plays at its own speed and never moves to or loops a part.
 */
@Composable
internal fun ExtrasChips(ui: PlayerUi, extras: PlayerExtrasUi, camp: Boolean) {
    val context = LocalContext.current
    val state = extras.extras.state.collectAsStateWithLifecycle().value
    // Keep this mood (4.2): its chip stops it; the recovery chips show after early skips in a row.
    val mood = ui.queue.mood != null
    val lost = MoodGraph.keeper(context).now.collectAsStateWithLifecycle().value?.takeIf { it.queueId == ui.queue.id }?.chips == true
    val timer = extras.extras.sleep.collectAsStateWithLifecycle().value
    val path = ui.path()
    // A book's own speed (BooksScreen.kt).
    val speed = rememberBookSpeed(ui)?.speed ?: state.speedOf(path)
    val part = partShown(state.part, path) && !camp
    val reduced = LocalReducedMotion.current
    // The timer that just ended stays in its chip while the chip goes.
    val kept = remember { Kept(timer) }
    if (timer != null) kept.value = timer
    // The row opens its room and each chip pops in and out on its own, so the title and the bar never jump.
    AnimatedVisibility(speed.shows && !camp || part || timer != null || mood, enter = expandIn(reduced), exit = shrinkOut(reduced)) {
        ChipsRow {
            AnimatedVisibility(mood, enter = chipIn(reduced), exit = chipOut(reduced)) {
                val stop = stringResource(R.string.suggest_keep_mood_stop)
                LyrifyChip(
                    selected = true,
                    onClick = { PlayerGraph.connection(context).keepMood(false) },
                    role = Role.Button,
                    icon = R.drawable.ic_graphic_eq,
                    modifier = Modifier.semantics { contentDescription = stop },
                ) {
                    Text(stringResource(R.string.suggest_keep_mood))
                    Icon(painterResource(R.drawable.ic_close), contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
            AnimatedVisibility(mood && lost, enter = chipIn(reduced), exit = chipOut(reduced)) {
                LyrifyChip(selected = false, onClick = { MoodGraph.chip(MoodChip.FIRST_SONG) }, role = Role.Button) { Text(stringResource(R.string.suggest_mood_first)) }
            }
            AnimatedVisibility(mood && lost, enter = chipIn(reduced), exit = chipOut(reduced)) {
                LyrifyChip(selected = false, onClick = { MoodGraph.chip(MoodChip.CHANGE_IT_UP) }, role = Role.Button) { Text(stringResource(R.string.suggest_mood_change)) }
            }
            AnimatedVisibility(speed.shows && !camp, enter = chipIn(reduced), exit = chipOut(reduced)) {
                val number = speedNumber(speed.speed)
                val text = chipPitch(speed)?.let { stringResource(R.string.speed_value_pitch, number, it) } ?: stringResource(R.string.speed_value, number)
                LyrifyChip(selected = true, onClick = { extras.open = ExtrasSheet.SPEED }, role = Role.Button, icon = R.drawable.ic_speed) { Text(text, style = MaterialTheme.typography.labelLarge.tabular()) }
            }
            AnimatedVisibility(part, enter = chipIn(reduced), exit = chipOut(reduced)) {
                LyrifyChip(selected = true, onClick = extras::stopPart, role = Role.Button, icon = R.drawable.ic_repeat) {
                    Text(stringResource(R.string.part_chip))
                    Icon(painterResource(R.drawable.ic_close), contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
            AnimatedVisibility(timer != null, enter = chipIn(reduced), exit = chipOut(reduced)) {
                kept.value?.let { running -> SleepChip(ui, running) { extras.open = ExtrasSheet.SLEEP } }
            }
        }
    }
}

/**
 * The chips row's room: the chips side by side in the middle; on a narrow phone or at a large font the ones that do not
 * fit go on a line under them, never squeezed and cut (three chips since the sleep timer's joined speed and A-B).
 */
@Composable
internal fun ChipsRow(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        content = content,
    )
}

// Repeat a part (A-B)

/** How tall the handles' row is, above the progress bar's touch area; the stems reach down into the bar. */
private val HANDLES = 44.dp

/**
 * The A and B handles above the progress bar while the song's part repeats: drag one (or, with TalkBack, set it, or use
 * Earlier and Later). The part is stored when a handle is let go.
 */
@Composable
internal fun PartHandles(ui: PlayerUi, extras: PlayerExtrasUi) {
    val state = extras.extras.state.collectAsStateWithLifecycle().value
    val part = state.part?.takeIf { partShown(it, ui.path()) } ?: return
    val duration = ui.durationMs.takeIf { it > 0 } ?: return
    // While a handle is dragged the part moves here; it is stored when the handle is let go.
    var dragging by remember { mutableStateOf<AbPart?>(null) }
    val shown = dragging?.takeIf { it.path == part.path } ?: part
    val commit: (AbPart) -> Unit = { moved -> extras.extras.change { it.copy(part = moved) } }
    val done = {
        dragging?.let(commit)
        dragging = null
    }
    // Left to right, as the bar under them is (ProgressBar).
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(HANDLES)) {
            val width = constraints.maxWidth.toFloat()
            PartHandle(true, shown.startMs, duration, width, onDrag = { ms -> dragging = (dragging ?: part).withStart(ms) }, onDone = done, onSet = { ms -> commit(part.withStart(ms)) })
            PartHandle(false, shown.endMs, duration, width, onDrag = { ms -> dragging = (dragging ?: part).withEnd(ms, duration) }, onDone = done, onSet = { ms -> commit(part.withEnd(ms, duration)) })
        }
    }
}

/**
 * [picked]: where one end is fine-tuned at a time (a Camp's cue sheet, cu1), whether this one is (the other dimmed); a tap
 * or a drag on it picks it ([onPick]). Null, as Repeat a part's: both alike.
 */
@Composable
internal fun PartHandle(start: Boolean, ms: Long, durationMs: Long, width: Float, onDrag: (Long) -> Unit, onDone: () -> Unit, onSet: (Long) -> Unit, picked: Boolean? = null, onPick: (() -> Unit)? = null) {
    val density = LocalDensity.current
    val brand = LocalBrandColors.current
    val ink = if (picked == false) brand.highlight.copy(alpha = UNPICKED_HANDLE) else brand.highlight
    val pick by rememberUpdatedState(onPick)
    val x = width * (ms.toFloat() / durationMs).coerceIn(0f, 1f)
    val half = with(density) { (TOUCH / 2).toPx() }
    val label = stringResource(if (start) R.string.part_start else R.string.part_end)
    val earlier = stringResource(R.string.part_earlier)
    val later = stringResource(R.string.part_later)
    val reach = with(density) { (HANDLES + TOUCH / 2).toPx() }
    var dragX by remember { mutableFloatStateOf(x) }
    // The drag outlives recompositions: it reads where the handle is and what to call now.
    val at by rememberUpdatedState(x)
    val drag by rememberUpdatedState(onDrag)
    val finish by rememberUpdatedState(onDone)
    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = Modifier
            .offset { IntOffset((x - half).roundToInt(), 0) }
            .size(TOUCH, HANDLES)
            .drawBehind {
                // The stem, down to the middle of the progress bar.
                drawLine(ink, Offset(size.width / 2, 22.dp.toPx()), Offset(size.width / 2, reach), strokeWidth = 2.dp.toPx())
            }
            .semantics {
                contentDescription = label
                stateDescription = clock(ms)
                if (picked != null) selected = picked
                progressBarRangeInfo = ProgressBarRangeInfo(ms.toFloat() / durationMs, 0f..1f)
                setProgress { value ->
                    onSet((value.coerceIn(0f, 1f) * durationMs).toLong())
                    true
                }
                customActions = listOf(
                    CustomAccessibilityAction(earlier) { onSet(ms - 1_000); true },
                    CustomAccessibilityAction(later) { onSet(ms + 1_000); true },
                )
            }
            .then(if (onPick != null) Modifier.pointerInput(Unit) { detectTapGestures { pick?.invoke() } } else Modifier)
            // Sideways it moves the handle; a mostly vertical drag is the player's, and moves nothing (detectSidewaysDrag).
            .pointerInput(width, durationMs) {
                detectSidewaysDrag(
                    onDragStart = {
                        dragX = at
                        pick?.invoke()
                    },
                    onDragEnd = { finish() },
                    onDragCancel = { finish() },
                ) { _, amount ->
                    dragX = (dragX + amount).coerceIn(0f, width)
                    drag((dragX / width * durationMs).toLong())
                }
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .offset(x = if (start) (-10).dp else 10.dp)
                .size(28.dp, 26.dp)
                .background(ink, RoundedCornerShape(9.dp)),
        ) { Text(if (start) "A" else "B", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = brand.onHighlight) }
    }
}

/**
 * On the progress bar: the bookmarks' ticks and the part repeating, never in a [camp], which does not loop it. Drawn
 * under the thumb; touches go to the bar.
 */
@Composable
internal fun BarMarks(ui: PlayerUi, camp: Boolean) {
    val context = LocalContext.current
    val extras = remember(context) { PlayerExtras.of(context) }
    val state = extras.state.collectAsStateWithLifecycle().value
    val path = ui.path()
    val duration = ui.durationMs
    val ticks = bookmarkTicks(state.bookmarksOf(path), duration)
    val part = state.part?.takeIf { partShown(it, path) && !camp && duration > 0 }
    if (ticks.isEmpty() && part == null) return
    val highlight = LocalBrandColors.current.highlight
    val ink = MaterialTheme.colorScheme.onSurface
    Canvas(Modifier.fillMaxWidth().height(TOUCH)) {
        val mid = size.height / 2
        part?.let {
            val a = size.width * it.startMs / duration
            val b = size.width * it.endMs / duration
            val zone = 12.dp.toPx()
            drawRoundRect(highlight.copy(alpha = 0.3f), Offset(a, mid - zone / 2), Size(b - a, zone), CornerRadius(5.dp.toPx()))
            drawRoundRect(highlight, Offset(a, mid - zone / 2), Size(b - a, zone), CornerRadius(5.dp.toPx()), style = Stroke(1.5.dp.toPx()))
        }
        val tick = Size(3.dp.toPx(), 14.dp.toPx())
        ticks.forEach { share -> drawRoundRect(ink.copy(alpha = 0.62f), Offset(size.width * share - tick.width / 2, mid - tick.height / 2), tick, CornerRadius(2.dp.toPx())) }
    }
}

/** Whether the song playing has its part repeating: the menu says "Stop the part" then. */
@Composable
internal fun rememberPartOn(ui: PlayerUi): Boolean {
    val context = LocalContext.current
    val extras = remember(context) { PlayerExtras.of(context) }
    return partShown(extras.state.collectAsStateWithLifecycle().value.part, ui.path())
}

/** An end not picked for fine-tuning, dimmed beside the one that is ([PartHandle]). */
private const val UNPICKED_HANDLE = 0.4f

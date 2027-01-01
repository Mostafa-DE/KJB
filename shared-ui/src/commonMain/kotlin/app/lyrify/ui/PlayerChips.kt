@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.books.BookKind
import app.lyrify.books.playingBook
import app.lyrify.player.AbPart
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.SLEEP_FADE_MS
import app.lyrify.player.SleepTimer
import app.lyrify.player.Speed
import app.lyrify.player.Suggested
import app.lyrify.player.bookmarkTicks
import app.lyrify.player.onLiveCamp
import app.lyrify.player.sleepLeftMs
import app.lyrify.player.withEnd
import app.lyrify.player.withStart
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.part_chip
import app.lyrify.sharedui.part_earlier
import app.lyrify.sharedui.part_end
import app.lyrify.sharedui.part_later
import app.lyrify.sharedui.part_start
import app.lyrify.sharedui.sleep_chip_end
import app.lyrify.sharedui.sleep_chip_end_chapter
import app.lyrify.sharedui.sleep_chip_fading
import app.lyrify.sharedui.sleep_chip_minutes
import app.lyrify.sharedui.sleep_chip_songs
import app.lyrify.sharedui.sleep_end_of_chapter
import app.lyrify.sharedui.sleep_end_of_song
import app.lyrify.sharedui.sleep_minutes_chip
import app.lyrify.sharedui.sleep_songs_chip
import app.lyrify.sharedui.sleep_title
import app.lyrify.sharedui.speed_value
import app.lyrify.sharedui.speed_value_pitch
import app.lyrify.sharedui.suggest_by_autoplay
import app.lyrify.sharedui.suggest_by_smart
import app.lyrify.sharedui.suggest_keep_mood
import app.lyrify.sharedui.suggest_keep_mood_stop
import app.lyrify.sharedui.suggest_mark
import app.lyrify.sharedui.suggest_mood_lost
import app.lyrify.sharedui.suggest_pill
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// The player's extras on the player itself (milestone P2): the chips row (speed, A-B, and the sleep timer while it runs;
// its row is in the player's "⋯" since 3.1), the A and B handles above the progress bar, and the bar's bookmark ticks
// and part. The bookmarks' lists and note dialog are BookmarksScreen.kt's; the other sheets and actions are
// PlayerSheets.kt's, and Why this? is :app's SuggestionSheets.kt.

// What the chips say

/** A speed as the player writes it: "1.25", "0.5", "2". */
@HiddenFromObjC
fun speedNumber(speed: Float): String {
    // A float times 100 is exact as a double, so a half rounds up as written.
    val hundredths = floor(speed.toDouble() * 100 + 0.5).toLong()
    val part = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
    return if (part.isEmpty()) "${hundredths / 100}" else "${hundredths / 100}.$part"
}

/** Semitones with their sign: "+2", "−3", "0". */
@HiddenFromObjC
fun semitonesText(semitones: Int): String = when {
    semitones > 0 -> "+$semitones"
    semitones < 0 -> "\u2212${-semitones}"
    else -> "0"
}

/** The pitch the speed chip adds after the speed: only a moved one. */
@HiddenFromObjC
fun chipPitch(speed: Speed): String? = if (!speed.keepPitch && speed.semitones != 0) semitonesText(speed.semitones) else null

/** Whether [part] is the song's at [path]: its chip and handles show. */
@HiddenFromObjC
fun partShown(part: AbPart?, path: String): Boolean = part != null && part.path == path

// The sleep chip

/** What the sleep chip says. */
@HiddenFromObjC
sealed interface SleepShown {
    /** "23 min", rounded up. */
    data class Minutes(val minutes: Int) : SleepShown

    /** "0:42": under a minute; [fading] while the music fades. */
    data class Clock(val ms: Long, val fading: Boolean = false) : SleepShown

    data class Songs(val songs: Int) : SleepShown

    data object EndOfSong : SleepShown
}

/** The chip for [timer] with [leftMs] to go ([sleepLeftMs]). */
@HiddenFromObjC
fun sleepShown(timer: SleepTimer, leftMs: Long?, playing: Boolean): SleepShown = when {
    playing && leftMs != null && leftMs <= SLEEP_FADE_MS -> SleepShown.Clock(leftMs, fading = true)
    timer is SleepTimer.BySongs -> if (timer.left > 1) SleepShown.Songs(timer.left) else SleepShown.EndOfSong
    leftMs != null && leftMs >= MINUTE_MS -> SleepShown.Minutes(((leftMs + MINUTE_MS - 1) / MINUTE_MS).toInt())
    else -> SleepShown.Clock(leftMs ?: 0)
}

/** Whether [timer] is a [folder] book's End of chapter: End of song's own timer (sleepAfter(1)), its chapter the file playing. */
@HiddenFromObjC
fun sleepToChapter(timer: SleepTimer?, folder: Boolean): Boolean = folder && timer is SleepTimer.BySongs && !timer.custom && timer.songs == 1

/** What the sleep chip and the "⋯" row say while a timer runs: the short [text], and the [spoken] sentence for TalkBack. */
private data class SleepWords(val text: String, val spoken: String)

/** What a running [timer] says now, read again every half second; the chip recomposes only as what it says changes (u2fix). */
@Composable
private fun sleepWords(ui: PlayerUi, timer: SleepTimer): SleepWords {
    val now = rememberClockState(true, everyMs = 500)
    val folder = remember(ui.queue, ui.item, ui.library) { playingBook(ui.queue, ui.library, ui.item.uid)?.book?.kind == BookKind.FOLDER }
    val chapter = sleepToChapter(timer, folder)
    // Its last minute to the second, as [clock] shows it: no recomposition on the half-second ticks either (u2fix).
    val shown = remember(timer, ui) {
        derivedStateOf { sleepShown(timer, sleepLeftMs(timer, now.value, ui.positionAt(now.value), ui.durationMs, ui.speed), ui.playing).let { if (it is SleepShown.Clock) it.copy(ms = it.ms / 1_000 * 1_000) else it } }
    }.value
    val text = when (shown) {
        is SleepShown.Minutes -> stringResource(Res.string.sleep_minutes_chip, plainNumber(shown.minutes.toLong()))
        is SleepShown.Clock -> clock(shown.ms)
        is SleepShown.Songs -> pluralStringResource(Res.plurals.sleep_songs_chip, shown.songs, plainNumber(shown.songs.toLong()))
        SleepShown.EndOfSong -> stringResource(if (chapter) Res.string.sleep_end_of_chapter else Res.string.sleep_end_of_song)
    }
    val spoken = when (shown) {
        is SleepShown.Minutes -> pluralStringResource(Res.plurals.sleep_chip_minutes, shown.minutes, plainNumber(shown.minutes.toLong()))
        is SleepShown.Clock -> if (timer is SleepTimer.BySongs) stringResource(if (chapter) Res.string.sleep_chip_end_chapter else Res.string.sleep_chip_end) else pluralStringResource(Res.plurals.sleep_chip_minutes, 1, plainNumber(1))
        is SleepShown.Songs -> pluralStringResource(Res.plurals.sleep_chip_songs, shown.songs, plainNumber(shown.songs.toLong()))
        SleepShown.EndOfSong -> stringResource(if (chapter) Res.string.sleep_chip_end_chapter else Res.string.sleep_chip_end)
    }
    return SleepWords(text, if (shown is SleepShown.Clock && shown.fading) stringResource(Res.string.sleep_chip_fading, spoken) else spoken)
}

/** The sleep timer's chip in the chips row while it runs, as the speed's: what is left; a tap opens its sheet. */
@Composable
private fun SleepChip(ui: PlayerUi, timer: SleepTimer, onOpen: () -> Unit) {
    val words = sleepWords(ui, timer)
    LyrifyChip(selected = true, onClick = onOpen, role = Role.Button, modifier = Modifier.semantics { contentDescription = words.spoken }, icon = glyph(Glyph.SNOOZE)) {
        Text(words.text, style = MaterialTheme.typography.labelLarge.tabular(), maxLines = 1)
    }
}

/** The sleep timer's tile in the player's "⋯" (3.1: its button left the second row): what is left, under its name, while one runs. */
@Composable
fun RowScope.SleepTile(ui: PlayerUi, onOpen: () -> Unit) {
    val graph = LocalUiGraph.current
    val timer = remember(graph) { graph.extras }.sleep.collectAsStateWithLifecycle().value
    val words = timer?.let { sleepWords(ui, it) }
    MenuTile(glyph(Glyph.SNOOZE), stringResource(Res.string.sleep_title), onOpen, supporting = words?.text, description = words?.spoken)
}

// The chips row

/**
 * The chips row while something is on: the song's suggestion ([SuggestedPill]; not in a [camp]) or Keep this mood, the
 * speed (not 1×, or a moved pitch), the part repeating, and the sleep timer running; and Why this?, which is Keep this
 * mood's drawer while the queue keeps one. In a [camp] neither the speed nor the part: a live Camp plays at its own speed
 * and never moves to or loops a part. Nor the speed on a TV, which plays at its own.
 */
@Composable
fun ExtrasChips(ui: PlayerUi, extras: PlayerExtras, camp: Boolean, onSpeed: () -> Unit, onSleep: () -> Unit, onStopPart: () -> Unit) {
    val graph = LocalUiGraph.current
    val why = if (graph.features.suggestions) graph.rememberWhyThis(ui) else null
    val state = extras.state.collectAsStateWithLifecycle().value
    // Keep this mood (4.2): one chip, "Not feeling it?" after early skips in a row; its words open its drawer, its cross stops it.
    // Not on the live Camp's queue, where it rests.
    val mood = why != null && ui.queue.mood != null && !onLiveCamp(ui.queue, graph.player.liveCamp.collectAsStateWithLifecycle().value)
    val lost = why?.lost == true
    // Never beside the mood's chip (the owner on 4.5).
    val pill = !camp && why != null && !mood && ui.song != null && ui.queue.suggests(ui.item)
    val timer = extras.sleep.collectAsStateWithLifecycle().value
    val path = ui.path()
    // A book's own speed.
    val speed = rememberBookSpeed(ui)?.speed ?: state.speedOf(path)
    val part = partShown(state.part, path) && !camp
    val fast = speed.shows && !camp && !rememberTvState().onTv()
    val reduced = LocalReducedMotion.current
    // The timer that just ended stays in its chip while the chip goes.
    val kept = remember { Kept(timer) }
    if (timer != null) kept.value = timer
    // The row opens its room and each chip pops in and out on its own, so the title and the bar never jump.
    AnimatedVisibility(fast || part || timer != null || mood || pill, enter = expandIn(reduced), exit = shrinkOut(reduced)) {
        ChipsRow {
            AnimatedVisibility(pill, enter = chipIn(reduced), exit = chipOut(reduced)) {
                SuggestedPill(ui.item.suggested) { why?.open() }
            }
            AnimatedVisibility(mood, enter = chipIn(reduced), exit = chipOut(reduced)) {
                Box {
                    LyrifyChip(selected = true, onClick = { why?.open() }, role = Role.Button, icon = glyph(Glyph.GRAPHIC_EQ)) {
                        Text(stringResource(if (lost) Res.string.suggest_mood_lost else Res.string.suggest_keep_mood))
                        Icon(painterOf(glyph(Glyph.CLOSE)), contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    // The cross's own 48 dp target over the chip's end, in the room the chip's touch area already takes.
                    val stop = stringResource(Res.string.suggest_keep_mood_stop)
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .size(TOUCH)
                            .clickable(interactionSource = null, indication = null, role = Role.Button) { graph.player.keepMood(false) }
                            .semantics { contentDescription = stop },
                    )
                }
            }
            AnimatedVisibility(fast, enter = chipIn(reduced), exit = chipOut(reduced)) {
                val number = speedNumber(speed.speed)
                val text = chipPitch(speed)?.let { stringResource(Res.string.speed_value_pitch, number, it) } ?: stringResource(Res.string.speed_value, number)
                LyrifyChip(selected = true, onClick = onSpeed, role = Role.Button, icon = glyph(Glyph.SPEED)) { Text(text, style = MaterialTheme.typography.labelLarge.tabular()) }
            }
            AnimatedVisibility(part, enter = chipIn(reduced), exit = chipOut(reduced)) {
                LyrifyChip(selected = true, onClick = onStopPart, role = Role.Button, icon = glyph(Glyph.REPEAT)) {
                    Text(stringResource(Res.string.part_chip))
                    Icon(painterOf(glyph(Glyph.CLOSE)), contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }
            AnimatedVisibility(timer != null, enter = chipIn(reduced), exit = chipOut(reduced)) {
                kept.value?.let { running -> SleepChip(ui, running, onSleep) }
            }
        }
    }
}

/** A suggestion's pill in the player's chips row ([ExtrasChips]), which opens Why this? ("Suggested by Autoplay · Why this?"). */
@Composable
fun SuggestedPill(by: Suggested?, onOpen: () -> Unit) {
    val mark = when (by) {
        Suggested.AUTOPLAY -> stringResource(Res.string.suggest_by_autoplay)
        Suggested.SMART_SHUFFLE -> stringResource(Res.string.suggest_by_smart)
        // With the mood stopped, a song it picked is a plain suggestion.
        Suggested.MOOD, null -> stringResource(Res.string.suggest_mark)
    }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.heightIn(min = TOUCH).clip(CircleShape).clickable(role = Role.Button, onClick = onOpen)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.clip(CircleShape).background(LocalBrandColors.current.suggestionContainer).padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Icon(painterOf(glyph(Glyph.EXPLORE)), contentDescription = null, tint = LocalBrandColors.current.suggestion, modifier = Modifier.size(16.dp))
            Text(stringResource(Res.string.suggest_pill, mark), style = MaterialTheme.typography.labelLarge, color = LocalBrandColors.current.suggestion, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The speed of the book playing, for the speed sheet and its chip, and the change of it, kept as the book's own. */
@HiddenFromObjC
class BookSpeedUi(val speed: Speed, val set: ((Speed) -> Speed) -> Unit)

/** The book playing's speed ([BookSpeedUi]); null while music plays. */
@Composable
fun rememberBookSpeed(ui: PlayerUi): BookSpeedUi? {
    val graph = LocalUiGraph.current
    val store = remember(graph) { graph.books }
    val state = store.state.collectAsStateWithLifecycle().value
    val book = remember(ui.queue, ui.item, ui.library) { playingBook(ui.queue, ui.library, ui.item.uid)?.book } ?: return null
    return BookSpeedUi(state.speedOf(book)) { change -> store.change { it.withSpeed(book, change(it.speedOf(book))) } }
}

/**
 * The chips row's room: one line under the artist, the chips side by side in the middle; on a narrow phone or at a large
 * font the ones that do not fit scroll sideways, never a second line taken from the cover (the owner on 4.5).
 */
@Composable
fun ChipsRow(content: @Composable RowScope.() -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).wrapContentWidth().horizontalScroll(rememberScrollState()),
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
fun PartHandles(ui: PlayerUi, extras: PlayerExtras) {
    val state = extras.state.collectAsStateWithLifecycle().value
    val part = state.part?.takeIf { partShown(it, ui.path()) } ?: return
    val duration = ui.durationMs.takeIf { it > 0 } ?: return
    // While a handle is dragged the part moves here; it is stored when the handle is let go.
    var dragging by remember { mutableStateOf<AbPart?>(null) }
    val shown = dragging?.takeIf { it.path == part.path } ?: part
    val commit: (AbPart) -> Unit = { moved -> extras.change { it.copy(part = moved) } }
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

@Composable
fun PartHandle(start: Boolean, ms: Long, durationMs: Long, width: Float, onDrag: (Long) -> Unit, onDone: () -> Unit, onSet: (Long) -> Unit) {
    val density = LocalDensity.current
    val brand = LocalBrandColors.current
    val x = width * (ms.toFloat() / durationMs).coerceIn(0f, 1f)
    val half = with(density) { (TOUCH / 2).toPx() }
    val label = stringResource(if (start) Res.string.part_start else Res.string.part_end)
    val earlier = stringResource(Res.string.part_earlier)
    val later = stringResource(Res.string.part_later)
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
                drawLine(brand.highlight, Offset(size.width / 2, 22.dp.toPx()), Offset(size.width / 2, reach), strokeWidth = 2.dp.toPx())
            }
            .semantics {
                contentDescription = label
                stateDescription = clock(ms)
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
            // Sideways it moves the handle; a mostly vertical drag is the player's, and moves nothing (detectSidewaysDrag).
            .pointerInput(width, durationMs) {
                detectSidewaysDrag(
                    onDragStart = { dragX = at },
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
                .background(brand.highlight, RoundedCornerShape(9.dp)),
        ) { Text(if (start) "A" else "B", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = brand.onHighlight) }
    }
}

/**
 * On the progress bar: the bookmarks' ticks and the part repeating, never in a [camp], which does not loop it. Drawn
 * under the thumb; touches go to the bar.
 */
@Composable
fun BarMarks(ui: PlayerUi, camp: Boolean) {
    val graph = LocalUiGraph.current
    val extras = remember(graph) { graph.extras }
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
fun rememberPartOn(ui: PlayerUi): Boolean {
    val graph = LocalUiGraph.current
    val extras = remember(graph) { graph.extras }
    return partShown(extras.state.collectAsStateWithLifecycle().value.part, ui.path())
}

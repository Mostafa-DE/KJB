@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.insights_under_a_minute
import app.lyrify.sharedui.insights_unit_h
import app.lyrify.sharedui.insights_unit_min
import app.lyrify.sharedui.stats_days_ago
import app.lyrify.sharedui.stats_hours
import app.lyrify.sharedui.stats_minutes
import app.lyrify.sharedui.stats_never
import app.lyrify.sharedui.stats_plays
import app.lyrify.sharedui.stats_today
import app.lyrify.sharedui.stats_yesterday
import app.lyrify.stats.WhenPlayed
import app.lyrify.stats.whenPlayed
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.roundToLong
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// The parts Insights' cards are drawn with (8.1 A4), which a Camp's recap draws its cards with too: the card, its head,
// its small figures counting up as the card arrives, listening times in words, and the cards' type.

/**
 * A card's arrival: whether it has arrived on screen ([shown]) and the [period] it shows. What moves in it starts as it
 * arrives, and again for a new period; a card that had arrived before it was drawn (scrolled away and back) is in place.
 */
@Immutable
@HiddenFromObjC
data class Arrival(val shown: Boolean, val period: Any?)

@HiddenFromObjC
val LocalArrival = compositionLocalOf { Arrival(shown = true, period = null) }

/**
 * [value], as [text] says it, counting up over 900 ms (ease-out cubic) as its card arrives, from 0, and from the last
 * value when it changes (a new period); final at once with Remove animations and on a card already in place. Until the
 * count lands it shows the count (never the final number first); then [value] exactly. Shrinks to fit its line with
 * large text.
 */
@Composable
fun Counted(value: Long, style: TextStyle, color: Color, modifier: Modifier = Modifier, text: @Composable (Long) -> AnnotatedString) {
    val arrival = LocalArrival.current
    val reduced = LocalReducedMotion.current
    val count = remember { Animatable(if (reduced || arrival.shown) value.toFloat() else 0f) }
    LaunchedEffect(value, arrival.shown, reduced) {
        when {
            reduced -> count.snapTo(value.toFloat())
            arrival.shown -> count.animateTo(value.toFloat(), tween(COUNT_MS, easing = Motion.Glide))
        }
    }
    val shown = if (reduced || (!count.isRunning && count.value == value.toFloat())) value else count.value.roundToLong()
    Text(text(shown), style = style.tabular(), color = color, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = SMALLEST_NUMBER, maxFontSize = style.fontSize), modifier = modifier)
}

/** [count] as a plain counted number ([Counted]'s usual words). */
@Composable
fun countText(count: Long): AnnotatedString = AnnotatedString(formatCount(count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))

/** Real minutes in big type, the units small: "41h 22min" ([unit]: the units' size). */
@Composable
fun bigTime(ms: Long, unit: SpanStyle): AnnotatedString {
    val time = listenedTime(ms)
    val h = stringResource(Res.string.insights_unit_h)
    val min = stringResource(Res.string.insights_unit_min)
    return buildAnnotatedString {
        if (time.hours > 0) {
            append(formatCount(time.hours))
            withStyle(unit) { append(h) }
        }
        append(formatCount(time.minutes))
        withStyle(unit) { append(min) }
    }
}

/** Real minutes as [listenedText] says them, but a moment under half a minute (which it rounds to "0 min") reads "<1 min". */
@Composable
fun heardText(ms: Long): String = if (ms in 1 until ROUNDS_TO_NOTHING_MS) stringResource(Res.string.insights_under_a_minute) else listenedText(ms)

/** One of Insights' cards: KJB's card 16 dp from the screen's edges, its [content] 18 dp in. */
@Composable
fun InsightsCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    LyrifyCard(modifier.fillMaxWidth().padding(horizontal = ScreenPadding)) { Column(Modifier.padding(18.dp), content = content) }
}

/**
 * A card's head: its coral [icon] on a small tile (none for the top lists), its [title] (a heading for TalkBack) with a
 * [line] under it, and an [action] at its end.
 */
@Composable
fun CardHead(title: String, icon: Int? = null, line: String? = null, action: (@Composable () -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        if (icon != null) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(36.dp).background(colors.surface, RoundedCornerShape(12.dp))) {
                Icon(painterOf(icon), contentDescription = null, tint = LocalBrandColors.current.highlight, modifier = Modifier.size(20.dp))
            }
        }
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            Text(title, style = CardTitle, color = colors.onSurface)
            if (line != null) Text(line, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp), color = colors.onSurfaceVariant)
        }
        action?.invoke()
    }
}

/** A small figure on the card's ground: [value] (counted up) over its [label]. */
@Composable
fun SmallFigure(value: Long, label: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, text: @Composable (Long) -> AnnotatedString = { countText(it) }) {
    Column(modifier.background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp)).padding(10.dp).semantics(mergeDescendants = true) {}) {
        Counted(value, FigureValue, MaterialTheme.colorScheme.onSurface, text = text)
        Text(label, style = FigureLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

private val CardTitle = display(20, 26, -0.01, weight = 650)

@HiddenFromObjC
val CardKicker = body(12f, 16, 700).copy(letterSpacing = 0.08.em)

@HiddenFromObjC
val FigureValue = display(22, 26, -0.02, weight = 700)

@HiddenFromObjC
val FigureLabel = body(12f, 16, 500)

/** Under this, [listenedText] rounds a time to 0 min. */
@HiddenFromObjC
const val ROUNDS_TO_NOTHING_MS = 30_000L

/** The smallest a counted number shrinks to with large text. */
private val SMALLEST_NUMBER = 12.sp

private const val COUNT_MS = 900

@HiddenFromObjC
val RowTitle = body(15f, 19, 600)

/** Listening time as the pages say it: "42 min", "3 h 20 min". */
@Composable
fun listenedText(ms: Long): String {
    val time = listenedTime(ms)
    return if (time.hours == 0) {
        stringResource(Res.string.stats_minutes, formatCount(time.minutes))
    } else {
        stringResource(Res.string.stats_hours, formatCount(time.hours), formatCount(time.minutes))
    }
}

/** "12 plays": Most played's note on a row. */
@Composable
fun playsNote(count: Int): String = pluralStringResource(Res.plurals.stats_plays, count, formatCount(count))

/** When a song was last played: "Today 14:05", "Yesterday", "3 days ago", its date, or "Never" (Song info, Recently played). */
@Composable
fun lastPlayedText(at: Long?): String = when (val played = whenPlayed(at, Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault())) {
    WhenPlayed.Never -> stringResource(Res.string.stats_never)
    is WhenPlayed.Today -> stringResource(Res.string.stats_today, clockTime(played.at))
    WhenPlayed.Yesterday -> stringResource(Res.string.stats_yesterday)
    is WhenPlayed.DaysAgo -> pluralStringResource(Res.plurals.stats_days_ago, played.days, plainNumber(played.days.toLong()))
    is WhenPlayed.OnDate -> dateText(played.at)
}

/** Listening time in whole hours and minutes. */
@HiddenFromObjC
data class ListenedTime(val hours: Int, val minutes: Int)

/** [ms] rounded to whole minutes, then split into hours and minutes. */
@HiddenFromObjC
fun listenedTime(ms: Long): ListenedTime {
    val minutes = (ms.coerceIn(0, Long.MAX_VALUE / 2) + MINUTE_MS / 2) / MINUTE_MS
    return ListenedTime((minutes / 60).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), (minutes % 60).toInt())
}

@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

// Numbers, dates and sizes as each phone writes them (lyrify-bench handoff/ios/u-plan.md 3, design.md 5.6).

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_length_hours
import app.lyrify.sharedui.lib_length_minutes
import app.lyrify.sharedui.tones_seconds
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.PluralStringResource

/**
 * [number] as Android's getString writes a %d: in the phone's own digits, ungrouped, with a plain minus. A shared string
 * takes it as %1$s, for compose resources would put any number in as 0 to 9.
 */
@HiddenFromObjC
expect fun plainNumber(number: Long): String

/** A minute, the resolution the relative lines ask for (`DateUtils.MINUTE_IN_MILLIS`). */
@HiddenFromObjC
const val MINUTE_MS: Long = 60_000

/** A day, the resolution a card's day asks for (`DateUtils.DAY_IN_MILLIS`). */
@HiddenFromObjC
const val DAY_MS: Long = 86_400_000

/**
 * [timeMillis] against [nowMillis], in steps no finer than [minResolutionMillis]: "5 minutes ago", "Yesterday",
 * "Jun 7, 2026". The screens pass [MINUTE_MS] or [DAY_MS].
 */
@HiddenFromObjC
expect fun relativeTime(timeMillis: Long, nowMillis: Long, minResolutionMillis: Long): String

/** A minute span in the short form: "5 min. ago", "Yesterday", "June 7". */
@HiddenFromObjC
expect fun relativeTimeShort(timeMillis: Long, nowMillis: Long): String

/** Whether [timeMillis] falls on today's date on the phone's clock, as Android's DateUtils.isToday reads it. */
internal expect fun isToday(timeMillis: Long): Boolean

/** [timeMillis] as a clock time, on the phone's 12 or 24-hour clock. */
@HiddenFromObjC
expect fun clockTime(timeMillis: Long): String

/** [bytes] as a short file size: "1.5 MB". */
@HiddenFromObjC
expect fun shortFileSize(bytes: Long): String

/** [names] as the phone writes a list: "Wren, Auk, and Kit". */
@HiddenFromObjC
expect fun nameList(names: List<String>): String

/** A count as the phone writes numbers ("1,345"). */
@HiddenFromObjC
expect fun formatCount(count: Int): String

/** [number] with a sign, as a %+d writes it: "+3", "-2", "+0". */
@HiddenFromObjC
expect fun signedNumber(number: Int): String

/** [timeMillis] as an abbreviated month and a year: "Nov 2026". */
@HiddenFromObjC
expect fun monthYear(timeMillis: Long): String

/** A day as Insights' cards and a Camp's recap say it: "Nov 23", with its [weekday] "Mon, Nov 23", with its [year] "Nov 23, 2026". */
@HiddenFromObjC
expect fun dayText(day: LocalDate, weekday: Boolean = false, year: Boolean = false): String

/** [timeMillis]'s day with its month in full, "November 23", and its year when it is not [nowMillis]'s: "November 23, 2025". */
@HiddenFromObjC
expect fun fullDate(timeMillis: Long, nowMillis: Long): String

/** A day of the phone's calendar: its [date], and the first moment of the next day ([nextStart], wall-clock millis). */
@HiddenFromObjC
data class Day(val date: LocalDate, val nextStart: Long)

/**
 * The day [now] falls on in [zone], and when the next one starts: midnight, or that day's first moment where a clock change
 * skips midnight. As Your listening's (stats/Listening.kt), over kotlinx-datetime.
 */
@HiddenFromObjC
fun dayOf(now: Long, zone: TimeZone = TimeZone.currentSystemDefault()): Day {
    val date = Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date
    return Day(date, date.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds())
}

/** A day as Song info shows it, in the phone's language: "Nov 4, 2026". */
@HiddenFromObjC
fun dateText(at: Long): String = dayText(dayOf(at).date, year = true)

/** The phone's date, turning just after its midnight ([dayOf]): Insights' figures, the recap card's month, Huddle's days. */
@Composable
@HiddenFromObjC
fun rememberToday(): LocalDate {
    val today by produceState(dayOf(Clock.System.now().toEpochMilliseconds()).date) {
        while (true) {
            val now = Clock.System.now().toEpochMilliseconds()
            delay((dayOf(now).nextStart - now).coerceAtLeast(0) + MIDNIGHT_MARGIN_MS)
            value = dayOf(Clock.System.now().toEpochMilliseconds()).date
        }
    }
    return today
}

/** A moment past midnight, so the new day is surely there. */
private const val MIDNIGHT_MARGIN_MS: Long = 1_000

/** A time as the player shows it: "1:42", or "1:02:03" past an hour. */
@HiddenFromObjC
fun clock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    val minutes = seconds / 60
    fun two(part: Long) = part.toString().padStart(2, '0')
    return if (seconds >= 3_600) "${seconds / 3_600}:${two(minutes % 60)}:${two(seconds % 60)}" else "$minutes:${two(seconds % 60)}"
}

/**
 * A song's length at the end of its row, as the player's time labels show it ([clock]): "5:07", "1:02:13" from an hour.
 * None when the length is unknown (MediaStore's 0), or under a second, which would read "0:00".
 */
@HiddenFromObjC
fun rowLength(ms: Long): String? = if (ms < 1_000) null else clock(ms)

/** A song's length as TalkBack says it on its row, each part's plural and count, those at none left out: "5 minutes 7 seconds". */
@HiddenFromObjC
fun spokenLength(ms: Long): List<Pair<PluralStringResource, Int>> {
    val seconds = (ms / 1_000).toInt()
    return listOf(
        Res.plurals.lib_length_hours to seconds / 3_600,
        Res.plurals.lib_length_minutes to seconds / 60 % 60,
        Res.plurals.tones_seconds to seconds % 60,
    ).filter { it.second > 0 }
}

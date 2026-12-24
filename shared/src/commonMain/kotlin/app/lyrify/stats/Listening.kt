@file:kotlin.jvm.JvmName("ListeningShared")

package app.lyrify.stats

import app.lyrify.settings.ListPeriod
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Your listening's periods: this week, this month, this year, or all time, in the phone's own calendar. */
enum class ListeningPeriod { WEEK, MONTH, YEAR, ALL_TIME }

/**
 * Where a list's [period] chip starts as of [now] (Recently added, Recently played, Most played): the first moment of the
 * earliest of its days in the phone's calendar ([zone]), today one of them, as the Songs tab counts its last 30 days
 * (midnight, or that day's first hour where a clock change skips midnight). It has no end, so a song added or played
 * "later" than now (the clock was changed) is in it. Null for all time.
 */
fun sinceOf(period: ListPeriod, now: Long, zone: TimeZone): Long? = period.days?.let { dateOf(now, zone).minus(it - 1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds() }

/** When a song was last played, as Song info and Recently played say it. */
sealed interface WhenPlayed {
    data object Never : WhenPlayed

    /** Today, at [at]'s time. */
    data class Today(val at: Long) : WhenPlayed

    data object Yesterday : WhenPlayed

    /** 2 to 6 days ago. */
    data class DaysAgo(val days: Int) : WhenPlayed

    /** A week ago or more: [at]'s date. */
    data class OnDate(val at: Long) : WhenPlayed
}

/** How long ago [at] was, in days of the phone's calendar ([zone]) as of [now]; a time after now (the clock was changed) is today. */
fun whenPlayed(at: Long?, now: Long, zone: TimeZone): WhenPlayed {
    if (at == null) return WhenPlayed.Never
    val days = dateOf(at, zone).daysUntil(dateOf(now, zone))
    return when {
        days <= 0 -> WhenPlayed.Today(at)
        days == 1 -> WhenPlayed.Yesterday
        days < WEEK_DAYS -> WhenPlayed.DaysAgo(days)
        else -> WhenPlayed.OnDate(at)
    }
}

private const val WEEK_DAYS = 7

/** The date [millis] falls on in [zone]. */
fun dateOf(millis: Long, zone: TimeZone): LocalDate = Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone).date

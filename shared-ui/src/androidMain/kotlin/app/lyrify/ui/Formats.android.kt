package app.lyrify.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import java.text.NumberFormat
import java.util.Date
import java.util.Locale
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atStartOfDayIn

/** The running app. The Android calls take a Context, and the shared functions do not. */
internal fun application(): Context {
    val current = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null)
    check(current is Context) { "KJB is not running" }
    return current
}

actual fun plainNumber(number: Long): String = String.format(Locale.getDefault(), "%d", number)

actual fun relativeTime(timeMillis: Long, nowMillis: Long, minResolutionMillis: Long): String =
    DateUtils.getRelativeTimeSpanString(timeMillis, nowMillis, minResolutionMillis).toString()

actual fun relativeTimeShort(timeMillis: Long, nowMillis: Long): String =
    DateUtils.getRelativeTimeSpanString(timeMillis, nowMillis, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()

internal actual fun isToday(timeMillis: Long): Boolean {
    // DateUtils.isToday's check, on the Kotlin clock: Robolectric hands the framework a clock of its own.
    val zone = TimeZone.currentSystemDefault()
    return Instant.fromEpochMilliseconds(timeMillis).toLocalDateTime(zone).date == Clock.System.now().toLocalDateTime(zone).date
}

actual fun clockTime(timeMillis: Long): String = DateFormat.getTimeFormat(application()).format(Date(timeMillis))

actual fun shortFileSize(bytes: Long): String = Formatter.formatShortFileSize(application(), bytes)

actual fun nameList(names: List<String>): String = android.icu.text.ListFormatter.getInstance().format(names)

actual fun formatCount(count: Int): String = NumberFormat.getIntegerInstance().format(count)

actual fun signedNumber(number: Int): String = String.format(Locale.getDefault(), "%+d", number)

actual fun monthYear(timeMillis: Long): String = DateUtils.formatDateTime(
    application(),
    timeMillis,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
)

// The year asked for, never DateUtils' own look at the clock, as on the iPhone.
actual fun fullDate(timeMillis: Long, nowMillis: Long): String {
    fun year(time: Long) = Instant.fromEpochMilliseconds(time).toLocalDateTime(TimeZone.currentSystemDefault()).year
    val year = if (year(timeMillis) == year(nowMillis)) DateUtils.FORMAT_NO_YEAR else DateUtils.FORMAT_SHOW_YEAR
    return DateUtils.formatDateTime(application(), timeMillis, DateUtils.FORMAT_SHOW_DATE or year)
}

actual fun dayText(day: LocalDate, weekday: Boolean, year: Boolean): String {
    var flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    flags = flags or if (year) DateUtils.FORMAT_SHOW_YEAR else DateUtils.FORMAT_NO_YEAR
    if (weekday) flags = flags or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY
    return DateUtils.formatDateTime(application(), day.atStartOfDayIn(TimeZone.currentSystemDefault()).toEpochMilliseconds(), flags)
}

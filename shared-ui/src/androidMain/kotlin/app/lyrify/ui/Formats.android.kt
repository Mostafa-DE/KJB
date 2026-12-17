package app.lyrify.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The running app. The Android calls take a Context, and the shared functions do not. */
private fun application(): Context {
    val current = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null)
    check(current is Context) { "KJB is not running" }
    return current
}

actual fun plainNumber(number: Long): String = String.format(Locale.getDefault(), "%d", number)

actual fun relativeTime(timeMillis: Long, nowMillis: Long, minResolutionMillis: Long): String =
    DateUtils.getRelativeTimeSpanString(timeMillis, nowMillis, minResolutionMillis).toString()

actual fun relativeTimeShort(timeMillis: Long, nowMillis: Long): String =
    DateUtils.getRelativeTimeSpanString(timeMillis, nowMillis, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()

// getTimeFormat reads the 12/24 setting. [hour24] is that setting, so a caller can ask for either clock.
actual fun clockTime(timeMillis: Long, hour24: Boolean): String =
    application().resources.configuration.locales.get(0).let { locale ->
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, if (hour24) "Hm" else "hm"), locale).format(Date(timeMillis))
    }

actual fun shortFileSize(bytes: Long): String = Formatter.formatShortFileSize(application(), bytes)

actual fun nameList(names: List<String>): String = android.icu.text.ListFormatter.getInstance().format(names)

actual fun groupedNumber(number: Int): String = NumberFormat.getIntegerInstance().format(number)

actual fun signedNumber(number: Int): String = String.format(Locale.getDefault(), "%+d", number)

actual fun monthYear(timeMillis: Long): String = DateUtils.formatDateTime(
    application(),
    timeMillis,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_MONTH_DAY or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
)

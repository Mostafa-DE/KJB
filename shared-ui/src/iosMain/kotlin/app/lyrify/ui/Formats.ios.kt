@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFormattingContextBeginningOfSentence
import platform.Foundation.NSListFormatter
import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.NSRelativeDateTimeFormatter
import platform.Foundation.NSRelativeDateTimeFormatterStyleNamed
import platform.Foundation.NSRelativeDateTimeFormatterStyleNumeric
import platform.Foundation.NSRelativeDateTimeFormatterUnitsStyleFull
import platform.Foundation.NSRelativeDateTimeFormatterUnitsStyleShort
import platform.Foundation.NSTimeZone
import platform.Foundation.autoupdatingCurrentLocale
import platform.Foundation.countryCode
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.languageCode
import platform.Foundation.localTimeZone
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.native.HiddenFromObjC
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atStartOfDayIn
import platform.Foundation.timeZoneForSecondsFromGMT

/**
 * Set by FormatsTest. Like Android, every call reads the phone's settings as they are now: the auto-updating locale
 * follows a 24-Hour Time or region change, and localTimeZone a zone change, while KJB runs. A test can set neither
 * (localTimeZone ignores setDefaultTimeZone since iOS 11).
 */
internal var formatsLocaleOverride: NSLocale? = null
internal var formatsZoneOverride: NSTimeZone? = null

private fun locale(): NSLocale = formatsLocaleOverride ?: NSLocale.autoupdatingCurrentLocale

private fun zone(): NSTimeZone = formatsZoneOverride ?: NSTimeZone.localTimeZone

private fun nsDate(millis: Long): NSDate = NSDate.dateWithTimeIntervalSince1970(millis.toDouble() / 1000.0)

/** en-US, the locale the shared tests pin. Other regions keep Foundation's own wording. */
private fun unitedStates(locale: NSLocale): Boolean {
    val country = locale.countryCode
    return locale.languageCode == "en" && (country == null || country.isEmpty() || country == "US")
}

@HiddenFromObjC
actual fun plainNumber(number: Long): String = plainNumber(number, locale())

/** [number] as Android's %d writes it in [locale]: the locale's own digits, ungrouped, with java.util.Formatter's ASCII minus. */
internal fun plainNumber(number: Long, locale: NSLocale): String = NSNumberFormatter().apply {
    this.locale = locale
    numberStyle = NSNumberFormatterDecimalStyle
    usesGroupingSeparator = false
    negativePrefix = "-"
}.stringFromNumber(NSNumber(longLong = number)) ?: number.toString()

private const val SECOND_MS = 1_000L
private const val HOUR_MS = MINUTE_MS * 60
private const val WEEK_MS = DAY_MS * 7

private enum class UnitKind { SECOND, MINUTE, HOUR, DAY, WEEK }

@HiddenFromObjC
actual fun relativeTime(timeMillis: Long, nowMillis: Long, minResolutionMillis: Long): String =
    relativeSpan(timeMillis, nowMillis, minResolutionMillis, short = false, dated = true)

@HiddenFromObjC
actual fun relativeTimeShort(timeMillis: Long, nowMillis: Long): String =
    relativeSpan(timeMillis, nowMillis, MINUTE_MS, short = true, dated = false)

/**
 * Android's [android.text.format.RelativeDateTimeFormatter] chooses the unit, then ICU words it.
 * en-US spells every phrase, and Today, Yesterday and Tomorrow, as those ICU strings, so it reads the same on every iOS
 * version: Foundation's relative formatter says "now" and a lower-case "in" for several of them.
 * [dated]: the three-argument DateUtils call, which always writes an abbreviated month and a year past a week.
 */
private fun relativeSpan(timeMillis: Long, nowMillis: Long, minResolutionMillis: Long, short: Boolean, dated: Boolean): String {
    val duration = abs(nowMillis - timeMillis)
    val past = nowMillis >= timeMillis
    val loc = locale()
    val z = zone()
    if (duration < MINUTE_MS && minResolutionMillis < MINUTE_MS) {
        return countPhrase((duration / SECOND_MS).toInt(), UnitKind.SECOND, past, short, loc)
    }
    if (duration < HOUR_MS && minResolutionMillis < HOUR_MS) {
        return countPhrase((duration / MINUTE_MS).toInt(), UnitKind.MINUTE, past, short, loc)
    }
    if (duration < DAY_MS && minResolutionMillis < DAY_MS) {
        return countPhrase((duration / HOUR_MS).toInt(), UnitKind.HOUR, past, short, loc)
    }
    if (duration < WEEK_MS && minResolutionMillis < WEEK_MS) {
        val days = abs(dayDistance(z, timeMillis, nowMillis))
        if (days == 0 || days == 1) return namedDay(days, past, loc)
        return countPhrase(days, UnitKind.DAY, past, short, loc)
    }
    if (minResolutionMillis == WEEK_MS) {
        return countPhrase((duration / WEEK_MS).toInt(), UnitKind.WEEK, past, short, loc)
    }
    val showYear = dated || differentYear(timeMillis, nowMillis, z)
    return absoluteDate(timeMillis, loc, z, abbreviated = dated, showYear = showYear)
}

/** [time] as the wall clock in [zone] reads it, at that instant's own offset. */
private fun localMillis(zone: NSTimeZone, time: Long): Long = time + zone.secondsFromGMTForDate(nsDate(time)) * SECOND_MS

/** Android's julian-day distance: the offset at each instant, so a daylight-saving fold counts as it does there. */
private fun dayDistance(zone: NSTimeZone, start: Long, end: Long): Int =
    ((localMillis(zone, end) / DAY_MS) - (localMillis(zone, start) / DAY_MS)).toInt()

internal actual fun isToday(timeMillis: Long): Boolean = dayDistance(zone(), timeMillis, Clock.System.now().toEpochMilliseconds()) == 0

private fun differentYear(timeMillis: Long, nowMillis: Long, zone: NSTimeZone): Boolean {
    fun year(time: Long) = Instant.fromEpochMilliseconds(localMillis(zone, time)).toLocalDateTime(TimeZone.UTC).year
    return year(timeMillis) != year(nowMillis)
}

private fun namedDay(days: Int, past: Boolean, locale: NSLocale): String {
    if (unitedStates(locale)) return if (days == 0) "Today" else if (past) "Yesterday" else "Tomorrow"
    return foundationPhrase(days, UnitKind.DAY, past, short = false, locale, named = true)
}

private fun countPhrase(count: Int, unit: UnitKind, past: Boolean, short: Boolean, locale: NSLocale): String {
    if (!unitedStates(locale)) return foundationPhrase(count, unit, past, short, locale, named = false)
    val word = when (unit) {
        UnitKind.SECOND -> if (short) "sec." else if (count == 1) "second" else "seconds"
        UnitKind.MINUTE -> if (short) "min." else if (count == 1) "minute" else "minutes"
        UnitKind.HOUR -> if (short) "hr." else if (count == 1) "hour" else "hours"
        UnitKind.DAY -> if (count == 1) "day" else "days"
        UnitKind.WEEK -> if (short) "wk." else if (count == 1) "week" else "weeks"
    }
    return if (past) "$count $word ago" else "In $count $word"
}

private fun foundationPhrase(count: Int, unit: UnitKind, past: Boolean, short: Boolean, locale: NSLocale, named: Boolean): String {
    val formatter = NSRelativeDateTimeFormatter()
    formatter.locale = locale
    formatter.dateTimeStyle = if (named) NSRelativeDateTimeFormatterStyleNamed else NSRelativeDateTimeFormatterStyleNumeric
    formatter.unitsStyle = if (short) NSRelativeDateTimeFormatterUnitsStyleShort else NSRelativeDateTimeFormatterUnitsStyleFull
    formatter.formattingContext = NSFormattingContextBeginningOfSentence
    val components = NSDateComponents()
    val signed = (if (past) -count else count).toLong()
    when (unit) {
        UnitKind.SECOND -> components.second = signed
        UnitKind.MINUTE -> components.minute = signed
        UnitKind.HOUR -> components.hour = signed
        UnitKind.DAY -> components.day = signed
        UnitKind.WEEK -> components.weekOfYear = signed
    }
    return formatter.localizedStringFromDateComponents(components)
}

private fun absoluteDate(millis: Long, locale: NSLocale, zone: NSTimeZone, abbreviated: Boolean, showYear: Boolean): String {
    val formatter = NSDateFormatter()
    formatter.locale = locale
    formatter.timeZone = zone
    formatter.setLocalizedDateFormatFromTemplate(
        when {
            abbreviated && showYear -> "yMMMd"
            abbreviated -> "MMMd"
            showYear -> "yMMMMd"
            else -> "MMMMd"
        },
    )
    return formatter.stringFromDate(nsDate(millis))
}

@HiddenFromObjC
actual fun clockTime(timeMillis: Long): String {
    val locale = locale()
    // The 24-Hour Time switch is in the locale (@hours=h23), so its own hour ("j") has an AM/PM mark only on a 12-hour clock.
    val hour24 = NSDateFormatter.dateFormatFromTemplate("j", 0u, locale)?.contains('a') == false
    val formatter = NSDateFormatter()
    formatter.locale = locale
    formatter.timeZone = zone()
    // Foundation puts a narrow no-break space before AM and PM in en-US; Android a plain one.
    if (unitedStates(locale)) formatter.dateFormat = if (hour24) "HH:mm" else "h:mm a"
    else formatter.setLocalizedDateFormatFromTemplate(if (hour24) "Hm" else "hm")
    return formatter.stringFromDate(nsDate(timeMillis))
}

/** Android's formatShortFileSize: SI units, shorter fractions, "B" for bytes. */
@HiddenFromObjC
actual fun shortFileSize(bytes: Long): String {
    val negative = bytes < 0
    var result = (if (negative) -bytes else bytes).toFloat()
    var unit = 0
    if (result > 900f) { unit = 1; result /= 1000f }
    if (result > 900f) { unit = 2; result /= 1000f }
    if (result > 900f) { unit = 3; result /= 1000f }
    if (result > 900f) { unit = 4; result /= 1000f }
    if (result > 900f) { unit = 5; result /= 1000f }
    val digits = when {
        unit == 0 || result >= 100f -> 0
        result < 1f -> 2
        result < 10f -> 1
        else -> 0
    }
    val number = localizeDecimal(asciiDecimal(result, digits, negative), locale())
    return number + " " + UNITS[unit]
}

private val UNITS = arrayOf("B", "kB", "MB", "GB", "TB", "PB")

/**
 * Android's ICU number format rounds the widened float half up, away from zero. A float times 10 or 100 is exact in
 * Double, so ties stay ties; in Float, 1.05f * 10f would round up to 10.5f.
 */
private fun asciiDecimal(magnitude: Float, digits: Int, negative: Boolean): String {
    val scale = when (digits) {
        0 -> 1
        1 -> 10
        else -> 100
    }
    val scaled = (magnitude.toDouble() * scale).roundToLong()
    val body = if (digits == 0) scaled.toString() else {
        val whole = scaled / scale
        val frac = (scaled % scale).toString().padStart(digits, '0')
        "$whole.$frac"
    }
    return if (negative) "-$body" else body
}

/** Outside English, the locale's digits and separator with the Latin units: neither phone's wording (U1c matches en-US only). */
private fun localizeDecimal(ascii: String, locale: NSLocale): String {
    if (locale.languageCode == "en") return ascii
    val formatter = NSNumberFormatter().apply {
        this.locale = locale
        numberStyle = NSNumberFormatterDecimalStyle
        usesGroupingSeparator = false
    }
    val digits = (0..9).map { formatter.stringFromNumber(NSNumber(longLong = it.toLong())) ?: it.toString() }
    val separator = formatter.decimalSeparator
    val minus = formatter.minusSign
    return buildString {
        for (ch in ascii) {
            when (ch) {
                in '0'..'9' -> append(digits[ch - '0'])
                '.' -> append(separator)
                '-' -> append(minus)
                else -> append(ch)
            }
        }
    }
}

@HiddenFromObjC
actual fun nameList(names: List<String>): String = NSListFormatter().apply { locale = locale() }.stringFromItems(names) ?: ""

@HiddenFromObjC
actual fun formatCount(count: Int): String = NSNumberFormatter().apply {
    locale = locale()
    numberStyle = NSNumberFormatterDecimalStyle
    usesGroupingSeparator = true
}.stringFromNumber(NSNumber(longLong = count.toLong())) ?: count.toString()

@HiddenFromObjC
actual fun signedNumber(number: Int): String {
    val magnitude = if (number < 0) -number.toLong() else number.toLong()
    return (if (number < 0) "-" else "+") + plainNumber(magnitude)
}

@HiddenFromObjC
actual fun monthYear(timeMillis: Long): String {
    val formatter = NSDateFormatter()
    formatter.locale = locale()
    formatter.timeZone = zone()
    formatter.setLocalizedDateFormatFromTemplate("yMMM")
    return formatter.stringFromDate(nsDate(timeMillis))
}

@HiddenFromObjC
actual fun fullDate(timeMillis: Long, nowMillis: Long): String {
    val formatter = NSDateFormatter()
    formatter.locale = locale()
    formatter.timeZone = zone()
    formatter.setLocalizedDateFormatFromTemplate(if (differentYear(timeMillis, nowMillis, zone())) "yMMMMd" else "MMMMd")
    return formatter.stringFromDate(nsDate(timeMillis))
}

@HiddenFromObjC
actual fun dayText(day: LocalDate, weekday: Boolean, year: Boolean): String {
    val formatter = NSDateFormatter()
    formatter.locale = locale()
    // A day has no zone: its midnight in UTC, read in UTC.
    formatter.timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
    formatter.setLocalizedDateFormatFromTemplate((if (year) "y" else "") + (if (weekday) "EEE" else "") + "MMMd")
    return formatter.stringFromDate(nsDate(day.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()))
}

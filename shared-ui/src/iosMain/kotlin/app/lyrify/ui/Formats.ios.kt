@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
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
import platform.Foundation.countryCode
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.defaultTimeZone
import platform.Foundation.languageCode
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.abs
import kotlin.math.round
import kotlin.native.HiddenFromObjC

/** Set by FormatsTest. NSLocale.currentLocale cannot be changed, and the tests pin en-US. */
internal var formatsLocaleOverride: NSLocale? = null

/** Set by FormatsTest, with the zone the English strings were taken in. */
internal var formatsZoneOverride: NSTimeZone? = null

private fun locale(): NSLocale = formatsLocaleOverride ?: NSLocale.currentLocale

private fun zone(): NSTimeZone = formatsZoneOverride ?: NSTimeZone.defaultTimeZone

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

private const val SECOND_MILLIS = 1_000L
private const val HOUR_MILLIS = MINUTE_MILLIS * 60
private const val WEEK_MILLIS = DAY_MILLIS * 7

private enum class UnitKind { SECOND, MINUTE, HOUR, DAY, WEEK }

@HiddenFromObjC
actual fun relativeTime(timeMillis: Long, nowMillis: Long, minResolutionMillis: Long): String =
    relativeSpan(timeMillis, nowMillis, minResolutionMillis, short = false, dated = true)

@HiddenFromObjC
actual fun relativeTimeShort(timeMillis: Long, nowMillis: Long): String =
    relativeSpan(timeMillis, nowMillis, MINUTE_MILLIS, short = true, dated = false)

/**
 * Android's [android.text.format.RelativeDateTimeFormatter] chooses the unit, then ICU words it.
 * en-US is spelled as those ICU strings: Foundation's relative formatter says "now" and a lower-case "in" for several of them.
 * [dated]: the three-argument DateUtils call, which always writes an abbreviated month and a year past a week.
 */
private fun relativeSpan(timeMillis: Long, nowMillis: Long, minResolutionMillis: Long, short: Boolean, dated: Boolean): String {
    val duration = abs(nowMillis - timeMillis)
    val past = nowMillis >= timeMillis
    val loc = locale()
    val z = zone()
    if (duration < MINUTE_MILLIS && minResolutionMillis < MINUTE_MILLIS) {
        return countPhrase((duration / SECOND_MILLIS).toInt(), UnitKind.SECOND, past, short, loc)
    }
    if (duration < HOUR_MILLIS && minResolutionMillis < HOUR_MILLIS) {
        return countPhrase((duration / MINUTE_MILLIS).toInt(), UnitKind.MINUTE, past, short, loc)
    }
    if (duration < DAY_MILLIS && minResolutionMillis < DAY_MILLIS) {
        return countPhrase((duration / HOUR_MILLIS).toInt(), UnitKind.HOUR, past, short, loc)
    }
    if (duration < WEEK_MILLIS && minResolutionMillis < WEEK_MILLIS) {
        val days = abs(dayDistance(kotlinZone(z), timeMillis, nowMillis))
        if (days == 0 || days == 1) return namedDay(days, past, loc)
        return countPhrase(days, UnitKind.DAY, past, short, loc)
    }
    if (minResolutionMillis == WEEK_MILLIS) {
        return countPhrase((duration / WEEK_MILLIS).toInt(), UnitKind.WEEK, past, short, loc)
    }
    val showYear = dated || differentYear(timeMillis, nowMillis, z)
    return absoluteDate(timeMillis, loc, z, abbreviated = dated, showYear = showYear)
}

private fun kotlinZone(zone: NSTimeZone): TimeZone =
    zone.name.let { name -> if (name in TimeZone.availableZoneIds) TimeZone.of(name) else TimeZone.UTC }

/** Android's julian-day distance: the offset at each instant, so a daylight-saving fold counts as it does there. */
private fun dayDistance(zone: TimeZone, start: Long, end: Long): Int = julianDay(zone, end) - julianDay(zone, start)

private fun julianDay(zone: TimeZone, time: Long): Int {
    val offsetMillis = zone.offsetAt(Instant.fromEpochMilliseconds(time)).totalSeconds * SECOND_MILLIS
    return ((time + offsetMillis) / DAY_MILLIS).toInt()
}

private fun differentYear(timeMillis: Long, nowMillis: Long, zone: NSTimeZone): Boolean {
    val kZone = kotlinZone(zone)
    val timeYear = Instant.fromEpochMilliseconds(timeMillis).toLocalDateTime(kZone).year
    val nowYear = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(kZone).year
    return timeYear != nowYear
}

private fun namedDay(days: Int, past: Boolean, locale: NSLocale): String {
    if (unitedStates(locale)) return if (days == 0) "Today" else if (past) "Yesterday" else "Tomorrow"
    return foundationPhrase(if (days == 0) 0 else days, UnitKind.DAY, past, short = false, locale, named = true)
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
    if (unitedStates(locale)) {
        formatter.dateFormat = when {
            abbreviated && showYear -> "MMM d, y"
            abbreviated -> "MMM d"
            showYear -> "MMMM d, y"
            else -> "MMMM d"
        }
    } else {
        val skeleton = when {
            abbreviated && showYear -> "yMMMd"
            abbreviated -> "MMMd"
            showYear -> "yMMMMd"
            else -> "MMMMd"
        }
        formatter.setLocalizedDateFormatFromTemplate(skeleton)
    }
    return formatter.stringFromDate(nsDate(millis))
}

@HiddenFromObjC
actual fun clockTime(timeMillis: Long): String {
    val locale = locale()
    // The 24-Hour Time switch is in the locale (@hours=h23), so its own hour ("j") says which clock the phone keeps.
    val hour24 = NSDateFormatter.dateFormatFromTemplate("j", 0u, locale)?.contains('H') == true
    val formatter = NSDateFormatter()
    formatter.locale = locale
    formatter.timeZone = zone()
    // Foundation puts a narrow no-break space before AM and PM in en-US; Android a plain one.
    if (unitedStates(locale)) formatter.dateFormat = if (hour24) "HH:mm" else "h:mm a"
    else formatter.setLocalizedDateFormatFromTemplate(if (hour24) "Hm" else "hm")
    return formatter.stringFromDate(nsDate(timeMillis))
}

@HiddenFromObjC
actual fun shortFileSize(bytes: Long): String = shortFileSize(bytes, locale())

/** Android's formatShortFileSize: SI units, shorter fractions, "B" for bytes. */
internal fun shortFileSize(bytes: Long, locale: NSLocale): String {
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
    if (negative) result = -result
    val number = localizeDecimal(asciiDecimal(result, digits), locale)
    return number + " " + UNITS[unit]
}

private val UNITS = arrayOf("B", "kB", "MB", "GB", "TB", "PB")

private fun asciiDecimal(value: Float, digits: Int): String {
    val scale = when (digits) {
        0 -> 1
        1 -> 10
        else -> 100
    }
    val scaled = round(value * scale).toLong()
    val negative = scaled < 0
    val absScaled = if (negative) -scaled else scaled
    val body = if (digits == 0) absScaled.toString() else {
        val whole = absScaled / scale
        val frac = (absScaled % scale).toString().padStart(digits, '0')
        "$whole.$frac"
    }
    return if (negative) "-$body" else body
}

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
actual fun nameList(names: List<String>): String = nameList(names, locale())

internal fun nameList(names: List<String>, locale: NSLocale): String {
    if (unitedStates(locale)) return when (names.size) {
        0 -> ""
        1 -> names[0]
        2 -> "${names[0]} and ${names[1]}"
        else -> names.dropLast(1).joinToString(", ") + ", and " + names.last()
    }
    return NSListFormatter().apply { this.locale = locale }.stringFromItems(names) ?: ""
}

@HiddenFromObjC
actual fun groupedNumber(number: Int): String = groupedNumber(number, locale())

internal fun groupedNumber(number: Int, locale: NSLocale): String = NSNumberFormatter().apply {
    this.locale = locale
    numberStyle = NSNumberFormatterDecimalStyle
    usesGroupingSeparator = true
}.stringFromNumber(NSNumber(longLong = number.toLong())) ?: number.toString()

@HiddenFromObjC
actual fun signedNumber(number: Int): String {
    val magnitude = if (number < 0) -number.toLong() else number.toLong()
    return (if (number < 0) "-" else "+") + plainNumber(magnitude)
}

@HiddenFromObjC
actual fun monthYear(timeMillis: Long): String = monthYear(timeMillis, locale(), zone())

internal fun monthYear(timeMillis: Long, locale: NSLocale, zone: NSTimeZone): String {
    val formatter = NSDateFormatter()
    formatter.locale = locale
    formatter.timeZone = zone
    if (unitedStates(locale)) formatter.dateFormat = "MMM y" else formatter.setLocalizedDateFormatFromTemplate("yMMM")
    return formatter.stringFromDate(nsDate(timeMillis))
}

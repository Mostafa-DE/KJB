package app.lyrify.ui

import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_length_hours
import app.lyrify.sharedui.lib_length_minutes
import app.lyrify.sharedui.tones_seconds
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.jetbrains.compose.resources.getPluralString
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

/** Pins the locale, zone and 12 or 24-hour clock setting the English strings were taken from Android in. */
internal expect fun pinFormats(language: String, country: String, zoneId: String, hour24: Boolean)

/** Puts back what [pinFormats] set, so later tests in the process see the defaults. */
internal expect fun unpinFormats()

private val newYork = TimeZone.of("America/New_York")

private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, zone: TimeZone = newYork): Long =
    LocalDateTime(year, month, day, hour, minute).toInstant(zone).toEpochMilliseconds()

/** 2026-06-15 15:04 in New York, the instant the Android strings were read against. */
private val now = at(2026, 6, 15, 15, 4)

private fun pin(hour24: Boolean = false) = pinFormats("en", "US", "America/New_York", hour24)

internal fun relativeMinutesMatchAndroid() {
    pin()
    fun past(ms: Long) = relativeTime(now - ms, now, MINUTE_MS)
    fun future(ms: Long) = relativeTime(now + ms, now, MINUTE_MS)
    assertEquals("0 minutes ago", past(0), "equal")
    assertEquals("0 minutes ago", future(0), "equal ahead")
    assertEquals("0 minutes ago", past(30_000), "30 seconds")
    assertEquals("In 0 minutes", future(30_000), "30 seconds ahead")
    assertEquals("1 minute ago", past(60_000), "1 minute")
    assertEquals("In 1 minute", future(60_000), "1 minute ahead")
    assertEquals("5 minutes ago", past(5 * 60_000), "5 minutes")
    assertEquals("In 5 minutes", future(5 * 60_000), "5 minutes ahead")
    assertEquals("59 minutes ago", past(59 * 60_000), "59 minutes")
    assertEquals("1 hour ago", past(60 * 60_000), "1 hour")
    assertEquals("In 1 hour", future(60 * 60_000), "1 hour ahead")
    assertEquals("3 hours ago", past(3 * 60 * 60_000), "3 hours")
    assertEquals("In 3 hours", future(3 * 60 * 60_000), "3 hours ahead")
    assertEquals("23 hours ago", past(23 * 60 * 60_000), "23 hours")
    assertEquals("Yesterday", past(26 * 60 * 60_000), "26 hours")
    assertEquals("Tomorrow", future(26 * 60 * 60_000), "26 hours ahead")
    assertEquals("2 days ago", past(2 * DAY_MS), "2 days")
    assertEquals("In 2 days", future(2 * DAY_MS), "2 days ahead")
    assertEquals("3 days ago", past(3 * DAY_MS), "3 days")
    assertEquals("In 3 days", future(3 * DAY_MS), "3 days ahead")
    assertEquals("6 days ago", past(6 * DAY_MS), "6 days")
    assertEquals("Jun 7, 2026", past(8 * DAY_MS), "8 days")
    assertEquals("Jun 23, 2026", future(8 * DAY_MS), "8 days ahead")
    assertEquals("May 11, 2025", past(400 * DAY_MS), "400 days")
    assertEquals("Jul 20, 2027", future(400 * DAY_MS), "400 days ahead")
    val late = at(2026, 6, 15, 1, 30)
    val previous = at(2026, 6, 14, 23, 30)
    assertEquals("2 hours ago", relativeTime(previous, late, MINUTE_MS), "across midnight")
    assertEquals("2 days ago", relativeTime(at(2026, 3, 7, 23, 30), at(2026, 3, 9, 1, 30), MINUTE_MS), "across the clocks going forward")
}

internal fun relativeDaysMatchAndroid() {
    pin()
    fun past(ms: Long) = relativeTime(now - ms, now, DAY_MS)
    assertEquals("Today", past(0), "equal")
    assertEquals("Today", past(30_000), "30 seconds")
    assertEquals("Today", past(5 * 60_000), "5 minutes")
    assertEquals("Today", past(3 * 60 * 60_000), "3 hours")
    assertEquals("Yesterday", past(23 * 60 * 60_000), "23 hours")
    assertEquals("Yesterday", past(26 * 60 * 60_000), "26 hours")
    assertEquals("2 days ago", past(2 * DAY_MS), "2 days")
    assertEquals("6 days ago", past(6 * DAY_MS), "6 days")
    assertEquals("Jun 7, 2026", past(8 * DAY_MS), "8 days")
    assertEquals("May 11, 2025", past(400 * DAY_MS), "400 days")
    val late = at(2026, 6, 15, 1, 30)
    val previous = at(2026, 6, 14, 23, 30)
    assertEquals("Yesterday", relativeTime(previous, late, DAY_MS), "across midnight")
    assertEquals("2 days ago", relativeTime(at(2026, 3, 7, 23, 30), at(2026, 3, 9, 0, 15), DAY_MS), "across the clocks going forward")
}

internal fun shortRelativeTimesMatchAndroid() {
    pin()
    fun past(ms: Long) = relativeTimeShort(now - ms, now)
    fun future(ms: Long) = relativeTimeShort(now + ms, now)
    assertEquals("0 min. ago", past(0), "equal")
    assertEquals("0 min. ago", past(30_000), "30 seconds")
    assertEquals("In 0 min.", future(30_000), "30 seconds ahead")
    assertEquals("1 min. ago", past(60_000), "1 minute")
    assertEquals("In 1 min.", future(60_000), "1 minute ahead")
    assertEquals("5 min. ago", past(5 * 60_000), "5 minutes")
    assertEquals("In 5 min.", future(5 * 60_000), "5 minutes ahead")
    assertEquals("1 hr. ago", past(60 * 60_000), "1 hour")
    assertEquals("In 1 hr.", future(60 * 60_000), "1 hour ahead")
    assertEquals("3 hr. ago", past(3 * 60 * 60_000), "3 hours")
    assertEquals("23 hr. ago", past(23 * 60 * 60_000), "23 hours")
    assertEquals("Yesterday", past(26 * 60 * 60_000), "26 hours")
    assertEquals("Tomorrow", future(26 * 60 * 60_000), "26 hours ahead")
    assertEquals("2 days ago", past(2 * DAY_MS), "2 days")
    assertEquals("In 2 days", future(2 * DAY_MS), "2 days ahead")
    assertEquals("June 7", past(8 * DAY_MS), "8 days")
    assertEquals("June 23", future(8 * DAY_MS), "8 days ahead")
    assertEquals("May 11, 2025", past(400 * DAY_MS), "400 days")
    assertEquals("July 20, 2027", future(400 * DAY_MS), "400 days ahead")
}

internal fun a12HourClockMatchesAndroid() {
    pin()
    assertEquals("12:00 AM", clockTime(at(2026, 6, 15, 0, 0)), "midnight")
    assertEquals("9:05 AM", clockTime(at(2026, 6, 15, 9, 5)), "morning")
    assertEquals("12:00 PM", clockTime(at(2026, 6, 15, 12, 0)), "noon")
    assertEquals("3:04 PM", clockTime(at(2026, 6, 15, 15, 4)), "afternoon")
}

internal fun a24HourClockMatchesAndroid() {
    pin(hour24 = true)
    assertEquals("00:00", clockTime(at(2026, 6, 15, 0, 0)), "midnight")
    assertEquals("09:05", clockTime(at(2026, 6, 15, 9, 5)), "morning")
    assertEquals("12:00", clockTime(at(2026, 6, 15, 12, 0)), "noon")
    assertEquals("15:04", clockTime(at(2026, 6, 15, 15, 4)), "afternoon")
}

internal fun fileSizesMatchAndroid() {
    pin()
    val sizes = listOf(
        0L to "0 B",
        1L to "1 B",
        512L to "512 B",
        899L to "899 B",
        900L to "900 B",
        901L to "0.90 kB",
        925L to "0.93 kB",
        999L to "1.00 kB",
        1_000L to "1.0 kB",
        1_050L to "1.0 kB",
        1_150L to "1.1 kB",
        1_250L to "1.3 kB",
        -1_250L to "-1.3 kB",
        1_500L to "1.5 kB",
        2_250L to "2.3 kB",
        9_999L to "10.0 kB",
        10_000L to "10 kB",
        10_500L to "11 kB",
        12_500L to "13 kB",
        100_500L to "101 kB",
        999_000L to "1.00 MB",
        1_000_000L to "1.0 MB",
        1_250_000L to "1.3 MB",
        1_500_000L to "1.5 MB",
        999_000_000L to "1.00 GB",
        1_000_000_000L to "1.0 GB",
        1_500_000_000_000L to "1.5 TB",
    )
    assertEquals(sizes.toMap(), sizes.associate { (bytes, _) -> bytes to shortFileSize(bytes) })
}

internal fun oneTwoAndThreeNamesMatchAndroid() {
    pin()
    assertEquals("Wren", nameList(listOf("Wren")), "one")
    assertEquals("Wren and Auk", nameList(listOf("Wren", "Auk")), "two")
    assertEquals("Wren, Auk, and Kit", nameList(listOf("Wren", "Auk", "Kit")), "three")
}

internal fun groupedNumbersMatchAndroid() {
    pin()
    assertEquals("0", formatCount(0), "zero")
    assertEquals("12", formatCount(12), "small")
    assertEquals("1,234", formatCount(1_234), "thousands")
    assertEquals("1,234,567", formatCount(1_234_567), "millions")
    assertEquals("-5", formatCount(-5), "minus")
    assertEquals("-1,234", formatCount(-1_234), "grouped minus")
}

internal fun aSignedNumberMatchesAndroid() {
    pin()
    assertEquals("-6", signedNumber(-6), "low")
    assertEquals("-1", signedNumber(-1), "minus one")
    assertEquals("+0", signedNumber(0), "zero")
    assertEquals("+1", signedNumber(1), "one")
    assertEquals("+6", signedNumber(6), "high")
}

/** DateUtils' date with the month abbreviated, its weekday and year as asked, on the day as it starts in New York. */
internal fun aDayMatchesAndroid() {
    pin()
    val monday = LocalDate(2026, 11, 23)
    assertEquals("Nov 23", dayText(monday), "day")
    assertEquals("Mon, Nov 23", dayText(monday, weekday = true), "weekday")
    assertEquals("Nov 23, 2026", dayText(monday, year = true), "year")
    assertEquals("Mon, Nov 23, 2026", dayText(monday, weekday = true, year = true), "weekday and year")
    // The day clocks go forward in New York, which starts at midnight all the same.
    assertEquals("Sun, Mar 8", dayText(LocalDate(2026, 3, 8), weekday = true), "spring forward")
    assertEquals("Jan 1, 2027", dayText(LocalDate(2027, 1, 1), year = true), "new year")
    assertEquals("Nov 3", dayText(LocalDate(2026, 11, 3)), "one-digit day")
    // FORMAT_NO_YEAR: a day of another year without its year when none is asked.
    assertEquals("Nov 23", dayText(LocalDate(2025, 11, 23)), "a year before")
}

/** DateUtils' FORMAT_SHOW_DATE: the month in full, the year only for another year's day than now's, in New York. */
internal fun aFullDateMatchesAndroid() {
    pin()
    assertEquals("June 15", fullDate(at(2026, 6, 15, 12, 0), now), "this year")
    assertEquals("March 3", fullDate(at(2026, 3, 3, 0, 30), now), "one-digit day, just past midnight")
    assertEquals("November 23, 2025", fullDate(at(2025, 11, 23, 12, 0), now), "a year before")
    assertEquals("January 1, 2027", fullDate(at(2027, 1, 1, 12, 0), now), "a year after")
    assertEquals("June 15", fullDate(at(2026, 6, 16, 2, 0, TimeZone.UTC), now), "still the 15th in New York")
    assertEquals("December 31", fullDate(at(2026, 12, 31, 23, 30), now), "still this year in New York, the next in UTC")
}

/**
 * Song info's date: DateUtils' date with the month abbreviated and the year, on the phone's clock. Its zone is
 * kotlinx-datetime's, which pinFormats does not pin on the iPhone, so the times are the phone's own.
 */
internal fun aSongInfoDateMatchesAndroid() {
    pin()
    val here = TimeZone.currentSystemDefault()
    assertEquals("Nov 4, 2026", dateText(at(2026, 11, 4, 12, 0, here)), "a day")
    assertEquals("Jan 1, 2027", dateText(at(2027, 1, 1, 0, 0, here)), "new year's midnight")
    assertEquals("Dec 31, 2025", dateText(at(2025, 12, 31, 23, 59, here)), "a minute before")
    assertEquals("Mar 8, 2026", dateText(at(2026, 3, 8, 3, 30, here)), "the morning New York's clocks go forward")
}

/** The day turns as Your listening's does (stats/Listening.kt's dayOf, ListeningTest): at the next day's first moment. */
internal fun aDayTurnsAtTheNextDaysFirstMoment() {
    val berlin = TimeZone.of("Europe/Berlin")
    val hour = 3_600_000L
    // A minute before midnight.
    val sunday = at(2026, 11, 15, 23, 59, berlin)
    assertEquals(Day(LocalDate(2026, 11, 15), at(2026, 11, 16, 0, 0, berlin)), dayOf(sunday, berlin))
    assertEquals(LocalDate(2026, 11, 16), dayOf(dayOf(sunday, berlin).nextStart, berlin).date)
    // Berlin's clocks went forward on 29 March 2026 (a 23 hour day) and back on 25 October (25 hours).
    assertEquals(23 * hour, dayOf(at(2026, 3, 29, 0, 0, berlin), berlin).nextStart - at(2026, 3, 29, 0, 0, berlin))
    assertEquals(25 * hour, dayOf(at(2026, 10, 25, 0, 0, berlin), berlin).nextStart - at(2026, 10, 25, 0, 0, berlin))
    // São Paulo's clocks jumped from midnight to 01:00 on 4 November 2018: Saturday 23:59 turns a minute later, at 01:00.
    val saoPaulo = TimeZone.of("America/Sao_Paulo")
    val night = at(2018, 11, 3, 23, 59, saoPaulo)
    assertEquals(Day(LocalDate(2018, 11, 3), night + 60_000), dayOf(night, saoPaulo))
    assertEquals(LocalDate(2018, 11, 4), dayOf(night + 60_000, saoPaulo).date)
}

internal fun aMonthAndYearMatchesAndroid() {
    pin()
    assertEquals("Nov 2026", monthYear(at(2026, 11, 15, 12, 0)), "november")
    assertEquals("Mar 2025", monthYear(at(2025, 3, 15, 12, 0)), "march")
    assertEquals("Nov 2026", monthYear(at(2026, 12, 1, 2, 0, TimeZone.UTC)), "still november in new york")
}

/** A song row's length (LN1), as the player's clock writes it, and TalkBack's words for it: each part but those at none. */
internal suspend fun songLengthsReadAsTheRowsDo() {
    pin()
    assertEquals("5:07", rowLength(307_000))
    assertEquals("0:01", rowLength(1_000))
    assertEquals("59:59", rowLength(3_599_999))
    assertEquals("1:02:13", rowLength(3_733_000))
    // MediaStore's 0 for a length it could not read, and under a second, which would say "0:00".
    assertNull(rowLength(0))
    assertNull(rowLength(-1))
    assertNull(rowLength(999))
    // The player's labels show the start, and a position read before the song begins, as no time.
    assertEquals("0:00", clock(0))
    assertEquals("0:00", clock(-5_000))
    assertEquals("1:00:00", clock(3_600_000))
    val (hours, minutes, seconds) = listOf(Res.plurals.lib_length_hours, Res.plurals.lib_length_minutes, Res.plurals.tones_seconds)
    assertEquals(listOf(minutes to 5, seconds to 7), spokenLength(307_000))
    assertEquals(listOf(hours to 1, minutes to 2, seconds to 13), spokenLength(3_733_000))
    assertEquals(listOf(minutes to 3), spokenLength(180_000))
    assertEquals(listOf(hours to 1, seconds to 5), spokenLength(3_605_000))
    assertEquals(listOf(seconds to 45), spokenLength(45_900))
    // A length the row hides is not said either.
    assertEquals(emptyList(), spokenLength(0))
    assertEquals(emptyList(), spokenLength(999))
    assertEquals(emptyList(), spokenLength(-61_000))
    assertEquals(
        listOf("1 hour", "2 hours", "1 minute", "2 minutes", "1 second", "2 seconds"),
        listOf(hours, minutes, seconds).flatMap { words -> listOf(1, 2).map { getPluralString(words, it, plainNumber(it.toLong())) } },
    )
}

/**
 * Huddle's card times, on New York's clock: a card that came today says its time, from just past midnight on; one from
 * yesterday, up to a minute before midnight, says Yesterday; "ago" goes by the minute. Today is the real date there.
 */
internal fun aCardsTimeIsItsClockTodayAndItsDayBefore() {
    pin()
    fun on(date: LocalDate, hour: Int, minute: Int, second: Int = 0) = LocalDateTime(date, LocalTime(hour, minute, second)).toInstant(newYork).toEpochMilliseconds()
    fun today() = Clock.System.now().toLocalDateTime(newYork).date
    // whenSent reads the clock itself: a run across New York's midnight reads its four times again on the new date.
    fun times(today: LocalDate): List<String> {
        val yesterday = today.minus(1, DateTimeUnit.DAY)
        val tenPast = on(today, 0, 10)
        return listOf(whenSent(on(today, 0, 0, 30), tenPast), whenSent(on(today, 12, 0), tenPast), whenSent(on(yesterday, 23, 59, 30), tenPast), whenSent(on(yesterday, 12, 0), tenPast))
    }
    val date = today()
    val read = times(date).takeIf { today() == date } ?: times(today())
    assertEquals(listOf("12:00 AM", "12:00 PM", "Yesterday", "Yesterday"), read, "just past midnight, noon today, just before midnight, noon yesterday")
    assertEquals("5 minutes ago", ago(now - 5 * MINUTE_MS, now), "5 minutes")
}

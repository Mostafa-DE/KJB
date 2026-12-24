package app.lyrify.stats

import app.lyrify.settings.ListPeriod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

/** The lists' periods and "last played" on every platform; :app's ListeningTest holds more of them on Android. */
class ListDatesTest {
    private val berlin = TimeZone.of("Europe/Berlin")

    private fun at(text: String): Long = Instant.parse(text).toEpochMilliseconds()

    @Test
    fun aPeriodStartsAtTheFirstMomentOfItsEarliestDay() {
        assertEquals(at("2026-03-22T00:00:00+01:00"), sinceOf(ListPeriod.DAYS_15, at("2026-04-05T12:00:00+02:00"), berlin))
        assertEquals(at("2026-10-24T00:00:00+02:00"), sinceOf(ListPeriod.DAYS_30, at("2026-11-22T15:00:00+01:00"), berlin))
        assertEquals(at("2026-01-02T00:00:00+01:00"), sinceOf(ListPeriod.DAYS_365, at("2027-01-01T00:30:00+01:00"), berlin))
        // 2028 is a leap year.
        assertEquals(at("2028-01-02T00:00:00+01:00"), sinceOf(ListPeriod.DAYS_365, at("2028-12-31T12:00:00+01:00"), berlin))
        assertNull(sinceOf(ListPeriod.ALL_TIME, at("2027-01-01T00:30:00+01:00"), berlin))
        // São Paulo's clocks jumped from midnight to 01:00 on 4 November 2018.
        assertEquals(at("2018-11-04T03:00:00Z"), sinceOf(ListPeriod.DAYS_15, at("2018-11-18T12:00:00-02:00"), TimeZone.of("America/Sao_Paulo")))
    }

    @Test
    fun lastPlayedCountsThePhonesDays() {
        val newYear = at("2027-01-01T00:30:00+01:00")
        assertEquals(WhenPlayed.Never, whenPlayed(null, newYear, berlin))
        assertEquals(WhenPlayed.Yesterday, whenPlayed(at("2026-12-31T23:59:00+01:00"), newYear, berlin))
        assertEquals(WhenPlayed.DaysAgo(6), whenPlayed(at("2026-12-26T00:00:00+01:00"), newYear, berlin))
        assertEquals(WhenPlayed.OnDate(at("2026-12-25T23:59:00+01:00")), whenPlayed(at("2026-12-25T23:59:00+01:00"), newYear, berlin))
        assertEquals(WhenPlayed.Today(newYear + 60_000), whenPlayed(newYear + 60_000, newYear, berlin))
        // Before 1970 a day is still counted back to its midnight.
        assertEquals(WhenPlayed.Yesterday, whenPlayed(at("1969-12-31T23:59:59Z"), at("1970-01-01T00:30:00Z"), TimeZone.UTC))
        // The 25 hours of 25 October are one day.
        val early = at("2026-10-25T00:10:00+02:00")
        assertEquals(WhenPlayed.Today(early), whenPlayed(early, at("2026-10-25T23:50:00+01:00"), berlin))
    }
}

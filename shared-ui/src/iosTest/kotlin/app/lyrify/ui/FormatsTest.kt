package app.lyrify.ui

import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test

class FormatsTest {
    @AfterTest
    fun formatsUnpinned() = unpinFormats()

    @Test fun `relative minutes match Android`() = relativeMinutesMatchAndroid()

    @Test fun `song lengths read as the rows do`() = runBlocking { songLengthsReadAsTheRowsDo() }

    @Test fun `relative days match Android`() = relativeDaysMatchAndroid()

    @Test fun `short relative times match Android`() = shortRelativeTimesMatchAndroid()

    @Test fun `a 12 hour clock matches Android`() = a12HourClockMatchesAndroid()

    @Test fun `a 24 hour clock matches Android`() = a24HourClockMatchesAndroid()

    @Test fun `file sizes match Android`() = fileSizesMatchAndroid()

    @Test fun `one two and three names match Android`() = oneTwoAndThreeNamesMatchAndroid()

    @Test fun `grouped numbers match Android`() = groupedNumbersMatchAndroid()

    @Test fun `a signed number matches Android`() = aSignedNumberMatchesAndroid()

    @Test fun `a month and year matches Android`() = aMonthAndYearMatchesAndroid()

    @Test fun `a day matches Android`() = aDayMatchesAndroid()

    @Test fun `a full date matches Android`() = aFullDateMatchesAndroid()

    @Test fun `Song info's date matches Android`() = aSongInfoDateMatchesAndroid()

    @Test fun `a day turns at the next day's first moment`() = aDayTurnsAtTheNextDaysFirstMoment()

    @Test fun `a card's time is its clock today and its day before`() = aCardsTimeIsItsClockTodayAndItsDayBefore()
}

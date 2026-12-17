package app.lyrify.ui

import java.util.Locale
import java.util.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal actual fun pinFormats(language: String, country: String, zoneId: String) {
    Locale.setDefault(Locale(language, country))
    TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
    RuntimeEnvironment.setQualifiers("$language-r$country")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS")
actual class FormatsTest actual constructor() {
    @Test fun `relative minutes match Android`() = relativeMinutesMatchAndroid()

    @Test fun `relative days match Android`() = relativeDaysMatchAndroid()

    @Test fun `short relative times match Android`() = shortRelativeTimesMatchAndroid()

    @Test fun `a 12 hour clock matches Android`() = a12HourClockMatchesAndroid()

    @Test fun `a 24 hour clock matches Android`() = a24HourClockMatchesAndroid()

    @Test fun `file sizes match Android`() = fileSizesMatchAndroid()

    @Test fun `one two and three names match Android`() = oneTwoAndThreeNamesMatchAndroid()

    @Test fun `grouped numbers match Android`() = groupedNumbersMatchAndroid()

    @Test fun `a signed number matches Android`() = aSignedNumberMatchesAndroid()

    @Test fun `a month and year matches Android`() = aMonthAndYearMatchesAndroid()
}

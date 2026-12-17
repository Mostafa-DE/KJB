package app.lyrify.ui

import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import kotlin.test.Test

internal actual fun pinFormats(language: String, country: String, zoneId: String) {
    val zone = NSTimeZone.timeZoneWithName(zoneId)
    check(zone != null) { zoneId }
    formatsLocaleOverride = NSLocale(localeIdentifier = "${language}_$country")
    formatsZoneOverride = zone
    NSTimeZone.setDefaultTimeZone(zone)
}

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

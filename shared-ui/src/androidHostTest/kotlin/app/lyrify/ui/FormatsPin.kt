package app.lyrify.ui

import java.util.Locale
import java.util.TimeZone
import org.robolectric.RuntimeEnvironment

internal actual fun pinFormats(language: String, country: String, zoneId: String) {
    Locale.setDefault(Locale.forLanguageTag("$language-$country"))
    TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
    RuntimeEnvironment.setQualifiers("$language-r$country")
}

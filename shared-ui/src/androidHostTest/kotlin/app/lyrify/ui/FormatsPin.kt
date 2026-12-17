package app.lyrify.ui

import android.provider.Settings
import java.util.Locale
import java.util.TimeZone
import org.robolectric.RuntimeEnvironment

internal actual fun pinFormats(language: String, country: String, zoneId: String, hour24: Boolean) {
    Locale.setDefault(Locale.forLanguageTag("$language-$country"))
    TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
    RuntimeEnvironment.setQualifiers("$language-r$country")
    Settings.System.putString(RuntimeEnvironment.getApplication().contentResolver, Settings.System.TIME_12_24, if (hour24) "24" else "12")
}

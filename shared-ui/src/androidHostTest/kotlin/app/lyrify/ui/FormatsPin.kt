package app.lyrify.ui

import android.provider.Settings
import java.util.Locale
import java.util.TimeZone
import org.robolectric.RuntimeEnvironment

private var unpin: () -> Unit = {}

internal actual fun pinFormats(language: String, country: String, zoneId: String, hour24: Boolean) {
    val resolver = RuntimeEnvironment.getApplication().contentResolver
    val locale = Locale.getDefault()
    val zone = TimeZone.getDefault()
    val qualifiers = RuntimeEnvironment.getQualifiers()
    val clock = Settings.System.getString(resolver, Settings.System.TIME_12_24)
    unpin = {
        Locale.setDefault(locale)
        TimeZone.setDefault(zone)
        RuntimeEnvironment.setQualifiers(qualifiers)
        Settings.System.putString(resolver, Settings.System.TIME_12_24, clock)
    }
    Locale.setDefault(Locale.forLanguageTag("$language-$country"))
    TimeZone.setDefault(TimeZone.getTimeZone(zoneId))
    RuntimeEnvironment.setQualifiers("$language-r$country")
    Settings.System.putString(resolver, Settings.System.TIME_12_24, if (hour24) "24" else "12")
}

internal actual fun unpinFormats() {
    unpin()
    unpin = {}
}

package app.lyrify.ui

import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.timeZoneWithName

// iOS keeps its 24-Hour Time switch in the locale, as @hours=h23 or h12.
internal actual fun pinFormats(language: String, country: String, zoneId: String, hour24: Boolean) {
    val zone = NSTimeZone.timeZoneWithName(zoneId)
    check(zone != null) { zoneId }
    formatsLocaleOverride = NSLocale(localeIdentifier = "${language}_$country@hours=${if (hour24) "h23" else "h12"}")
    formatsZoneOverride = zone
}

internal actual fun unpinFormats() {
    formatsLocaleOverride = null
    formatsZoneOverride = null
}

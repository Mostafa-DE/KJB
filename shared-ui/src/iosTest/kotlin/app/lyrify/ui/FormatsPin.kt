package app.lyrify.ui

import platform.Foundation.NSLocale
import platform.Foundation.NSTimeZone
import platform.Foundation.setDefaultTimeZone
import platform.Foundation.timeZoneWithName

internal actual fun pinFormats(language: String, country: String, zoneId: String) {
    val zone = NSTimeZone.timeZoneWithName(zoneId)
    check(zone != null) { zoneId }
    formatsLocaleOverride = NSLocale(localeIdentifier = "${language}_$country")
    formatsZoneOverride = zone
    NSTimeZone.setDefaultTimeZone(zone)
}

@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import platform.Foundation.NSLocale
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.currentLocale
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

@HiddenFromObjC
actual fun plainNumber(number: Long): String = plainNumber(number, NSLocale.currentLocale)

/** [number] as Android's %d writes it in [locale]: the locale's own digits, ungrouped, with java.util.Formatter's ASCII minus. */
internal fun plainNumber(number: Long, locale: NSLocale): String = NSNumberFormatter().apply {
    this.locale = locale
    numberStyle = NSNumberFormatterDecimalStyle
    usesGroupingSeparator = false
    negativePrefix = "-"
}.stringFromNumber(NSNumber(longLong = number)) ?: number.toString()

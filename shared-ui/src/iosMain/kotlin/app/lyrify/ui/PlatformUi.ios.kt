package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import app.lyrify.sharedui.Res
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSProcessInfo
import platform.Foundation.isLowPowerModeEnabled
import platform.UIKit.UIAccessibilityDarkerSystemColorsEnabled
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled
import platform.UIKit.UIAccessibilityIsReduceTransparencyEnabled

/** Each font's file, read once for all its weights and sizes. */
private val fontData = FontFile.entries.associateWith { file -> lazy { runBlocking { Res.readBytes("font/${file.name.lowercase()}.ttf") } } }

internal actual fun font(file: FontFile, weight: FontWeight, settings: FontVariation.Settings): Font =
    Font(file.name, { fontData.getValue(file).value }, weight, FontStyle.Normal, settings)

@Composable
internal actual fun reducedMotion(): Boolean = phoneSetting { UIAccessibilityIsReduceMotionEnabled() }

/** As Android's: no blur in Low Power Mode or with raised contrast, nor when the phone asks for less transparency. */
@Composable
internal actual fun glassBlur(): Boolean = phoneSetting {
    !UIAccessibilityIsReduceTransparencyEnabled() && !UIAccessibilityDarkerSystemColorsEnabled() && !NSProcessInfo.processInfo.isLowPowerModeEnabled()
}

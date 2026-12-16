package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import app.lyrify.sharedui.Res
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoPowerStateDidChangeNotification
import platform.Foundation.isLowPowerModeEnabled
import platform.UIKit.UIAccessibilityDarkerSystemColorsEnabled
import platform.UIKit.UIAccessibilityDarkerSystemColorsStatusDidChangeNotification
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled
import platform.UIKit.UIAccessibilityIsReduceTransparencyEnabled
import platform.UIKit.UIAccessibilityReduceMotionStatusDidChangeNotification
import platform.UIKit.UIAccessibilityReduceTransparencyStatusDidChangeNotification

/** Each font's file, read once for all its weights and sizes. */
private val fontData = FontFile.entries.associateWith { file -> lazy { runBlocking { Res.readBytes("font/${file.name.lowercase()}.ttf") } } }

internal actual fun font(file: FontFile, weight: FontWeight, settings: FontVariation.Settings): Font =
    Font(file.name, { fontData.getValue(file).value }, weight, FontStyle.Normal, settings)

/**
 * Calls changed whenever the phone posts one of [names], until the call it gives back. On the main queue: Low Power
 * Mode's change comes on any thread.
 */
internal fun onPhoneChange(vararg names: String?): (changed: () -> Unit) -> () -> Unit = { changed ->
    val center = NSNotificationCenter.defaultCenter
    // A null name would hear every notification.
    val observers = names.filterNotNull().map { center.addObserverForName(it, null, NSOperationQueue.mainQueue) { _ -> changed() } }
    val stop = { observers.forEach { center.removeObserver(it) } }
    stop
}

/** Reduce Motion as the phone has it; ThemeIosTest puts in its own, as the simulator can't switch the setting. */
internal var reduceMotionOn: () -> Boolean = { UIAccessibilityIsReduceMotionEnabled() }

/** As Android's: no blur in Low Power Mode or with raised contrast, nor when the phone asks for less transparency. */
internal var glassOn: () -> Boolean = {
    !UIAccessibilityIsReduceTransparencyEnabled() && !UIAccessibilityDarkerSystemColorsEnabled() && !NSProcessInfo.processInfo.isLowPowerModeEnabled()
}

@Composable
internal actual fun reducedMotion(): Boolean = phoneSetting(onPhoneChange(UIAccessibilityReduceMotionStatusDidChangeNotification)) { reduceMotionOn() || true }

@Composable
internal actual fun glassBlur(): Boolean = phoneSetting(
    onPhoneChange(UIAccessibilityReduceTransparencyStatusDidChangeNotification, UIAccessibilityDarkerSystemColorsStatusDidChangeNotification, NSProcessInfoPowerStateDidChangeNotification),
) { glassOn() }

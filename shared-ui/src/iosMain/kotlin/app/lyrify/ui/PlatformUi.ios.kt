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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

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
internal actual fun reducedMotion(): Boolean = phoneSetting(onPhoneChange(UIAccessibilityReduceMotionStatusDidChangeNotification)) { reduceMotionOn() }

@Composable
internal actual fun glassBlur(): Boolean = phoneSetting(
    onPhoneChange(UIAccessibilityReduceTransparencyStatusDidChangeNotification, UIAccessibilityDarkerSystemColorsStatusDidChangeNotification, NSProcessInfoPowerStateDidChangeNotification),
) { glassOn() }

@Composable
internal actual fun touchExploring(): Boolean = false

internal actual fun glyph(which: Glyph): Int = when (which) {
    else -> 0
}

internal actual fun groupWords(which: GroupWords): Int = when (which) {
    else -> 0
}

@Composable
internal actual fun painterOf(icon: Int): Painter = when (icon) {
    else -> ColorPainter(Color.Transparent)
}

internal actual fun nameScript(codePoint: Int): NameScript = when (codePoint) {
    in 0x0370..0x03FF, in 0x1F00..0x1FFF -> NameScript.GREEK
    in 0x0400..0x04FF, in 0x0500..0x052F, in 0x2DE0..0x2DFF, in 0xA640..0xA69F, in 0x1C80..0x1C8F -> NameScript.CYRILLIC
    in 0x0600..0x06FF, in 0x0750..0x077F, in 0x08A0..0x08FF, in 0xFB50..0xFDFF, in 0xFE70..0xFEFF -> NameScript.ARABIC
    in 0x1100..0x11FF, in 0x3130..0x318F, in 0xA960..0xA97F, in 0xAC00..0xD7AF, in 0xD7B0..0xD7FF -> NameScript.HANGUL
    in 0x3040..0x309F -> NameScript.HIRAGANA
    in 0x30A0..0x30FF, in 0x31F0..0x31FF, in 0xFF65..0xFF9F -> NameScript.KATAKANA
    in 0x3400..0x4DBF, in 0x4E00..0x9FFF, in 0xF900..0xFAFF, in 0x20000..0x2A6DF, in 0x2A700..0x2B73F, in 0x2B740..0x2B81F, in 0x2B820..0x2CEAF, in 0x2CEB0..0x2EBEF, in 0x30000..0x3134F -> NameScript.HAN
    else -> NameScript.OTHER
}

internal actual fun Modifier.systemGestureExclusion(): Modifier = this

private class PredictiveHandler(
    private val scope: CoroutineScope,
    private val onBack: () -> (suspend (Flow<BackProgress>) -> Unit),
) : androidx.navigationevent.NavigationEventHandler<androidx.navigationevent.NavigationEventInfo>(
    androidx.navigationevent.NavigationEventInfo.None,
    true,
    false,
) {
    private var channel: Channel<BackProgress>? = null

    private fun progress(event: androidx.navigationevent.NavigationEvent) = BackProgress(
        event.progress,
        event.swipeEdge == androidx.navigationevent.NavigationEvent.EDGE_LEFT,
    )

    override fun onBackStarted(event: androidx.navigationevent.NavigationEvent) {
        channel?.cancel()
        val next = Channel<BackProgress>(Channel.BUFFERED)
        channel = next
        scope.launch { onBack()(next.receiveAsFlow()) }
        next.trySend(progress(event))
    }

    override fun onBackProgressed(event: androidx.navigationevent.NavigationEvent) {
        channel?.trySend(progress(event))
    }

    override fun onBackCompleted() {
        channel?.close()
        channel = null
    }

    override fun onBackCancelled() {
        channel?.cancel()
        channel = null
    }
}

@Composable
actual fun PredictiveBack(enabled: Boolean, onBack: suspend (Flow<BackProgress>) -> Unit) {
    val current = rememberUpdatedState(onBack)
    val scope = rememberCoroutineScope()
    val owner = androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner.current
    val handler = remember(scope) { PredictiveHandler(scope) { current.value } }
    SideEffect { handler.isBackEnabled = enabled }
    DisposableEffect(owner, handler) {
        val dispatcher = owner?.navigationEventDispatcher
        dispatcher?.addHandler(handler)
        onDispose { handler.remove() }
    }
}

@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    val current = rememberUpdatedState(onBack)
    val state = androidx.navigationevent.compose.rememberNavigationEventState(androidx.navigationevent.NavigationEventInfo.None)
    androidx.navigationevent.compose.NavigationEventHandler(
        state = state,
        isBackEnabled = enabled,
        onBackCompleted = { current.value() },
    )
}

@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.lyrify.sharedui.Res
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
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
internal actual fun reducedMotion(): Boolean = phoneSetting(onPhoneChange(UIAccessibilityReduceMotionStatusDidChangeNotification)) { reduceMotionOn() }

@Composable
internal actual fun glassBlur(): Boolean = phoneSetting(
    onPhoneChange(UIAccessibilityReduceTransparencyStatusDidChangeNotification, UIAccessibilityDarkerSystemColorsStatusDidChangeNotification, NSProcessInfoPowerStateDidChangeNotification),
) { glassOn() }

@Composable
@HiddenFromObjC
actual fun rememberTouchExploring(): Boolean = false

internal actual fun glyph(which: Glyph): Int = 0

@Composable
internal actual fun painterOf(icon: Int): Painter = ColorPainter(Color.Transparent)

internal actual fun nameScript(letter: String): NameScript = nameScriptOf(letter)

internal actual fun Modifier.systemGestureExclusion(): Modifier = this

/**
 * The back swipe CMP reports on the iPhone, handed to [PredictiveBack]'s collector as Android's PredictiveBackHandler
 * hands it: a flow per swipe that ends when it completes and fails with a cancellation when it is given up.
 */
private class PredictiveHandler(
    private val scope: CoroutineScope,
    private val onBack: () -> (suspend (Flow<BackProgress>) -> Unit),
) : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, true, false) {
    private var channel: Channel<BackProgress>? = null

    private fun progress(event: NavigationEvent) = BackProgress(event.progress, event.swipeEdge == NavigationEvent.EDGE_LEFT)

    override fun onBackStarted(event: NavigationEvent) {
        channel?.cancel()
        val next = Channel<BackProgress>(Channel.BUFFERED)
        channel = next
        scope.launch { onBack()(next.receiveAsFlow()) }
    }

    override fun onBackProgressed(event: NavigationEvent) {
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
@HiddenFromObjC
actual fun PredictiveBack(enabled: Boolean, onBack: suspend (Flow<BackProgress>) -> Unit) {
    val current = rememberUpdatedState(onBack)
    val scope = rememberCoroutineScope()
    val owner = LocalNavigationEventDispatcherOwner.current
    val handler = remember(scope) { PredictiveHandler(scope) { current.value } }
    SideEffect { handler.isBackEnabled = enabled }
    DisposableEffect(owner, handler) {
        owner?.navigationEventDispatcher?.addHandler(handler)
        onDispose { handler.remove() }
    }
}

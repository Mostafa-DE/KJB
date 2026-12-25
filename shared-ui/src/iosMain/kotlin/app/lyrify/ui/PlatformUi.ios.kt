@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowCover
import app.lyrify.sharedui.Res
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.decodeToImageVector
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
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
import platform.UIKit.UIAccessibilityIsVoiceOverRunning
import platform.UIKit.UIAccessibilityReduceMotionStatusDidChangeNotification
import platform.UIKit.UIAccessibilityReduceTransparencyStatusDidChangeNotification
import platform.UIKit.UIAccessibilityVoiceOverStatusDidChangeNotification
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.Foundation.NSString
import platform.Foundation.rangeOfComposedCharacterSequenceAtIndex
import platform.UIKit.UIPasteboard
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNUserNotificationCenter

/** Each font's file, read once for all its weights and sizes. */
private val fontData = FontFile.entries.associateWith { file -> lazy { runBlocking { Res.readBytes("font/${file.name.lowercase()}.ttf") } } }

/** Each glyph's XML, read once. */
private val glyphData = Glyph.entries.associateWith { glyph -> lazy { runBlocking { Res.readBytes("drawable/ic_${glyph.name.lowercase()}.xml") } } }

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

internal actual val blurs: Boolean get() = true

/** VoiceOver as the phone has it; PlatformUiIosTest puts in its own, as the simulator can't switch it. */
internal var voiceOverOn: () -> Boolean = { UIAccessibilityIsVoiceOverRunning() }

@Composable
@HiddenFromObjC
actual fun rememberTouchExploring(): Boolean = phoneSetting(onPhoneChange(UIAccessibilityVoiceOverStatusDidChangeNotification)) { voiceOverOn() }

internal actual fun glyph(which: Glyph): Int = which.ordinal + 1

@Composable
internal actual fun painterOf(icon: Int): Painter {
    if (Glyph.entries.getOrNull(icon - 1) == null) return ColorPainter(Color.Transparent)
    return rememberVectorPainter(vectorOf(icon))
}

/** An id no glyph has draws nothing, as in [painterOf]. */
@Composable
internal actual fun vectorOf(icon: Int): ImageVector {
    val glyph = Glyph.entries.getOrNull(icon - 1)
    val density = LocalDensity.current
    return remember(glyph, density) {
        glyph?.let { glyphData.getValue(it).value.decodeToImageVector(density) }
            ?: ImageVector.Builder(defaultWidth = 0.dp, defaultHeight = 0.dp, viewportWidth = 1f, viewportHeight = 1f).build()
    }
}

@HiddenFromObjC
actual val REACTION_ART: List<Int> = List(Messages.CAMP_REACTIONS.size) { it + 1 }

/** Each reaction's art in iosFont/files, as [REACTION_ART] numbers them: :shared-ui's Android WebPs and the pig face's PNG. */
private val reactionPictures = listOf(
    "reaction_love.webp", "reaction_fire.webp", "reaction_laugh.webp", "reaction_wow.webp", "reaction_clap.webp", "reaction_rock.webp",
    "reaction_pig_face.png", "reaction_pig.webp", "reaction_angry.webp", "reaction_guitar.webp", "reaction_dance.webp", "reaction_cry.webp",
    "reaction_tear.webp", "reaction_drum.webp", "reaction_mindblown.webp", "reaction_hearthands.webp", "reaction_sleepy.webp", "reaction_cool.webp",
).map { file -> lazy { runCatching { runBlocking { Res.readBytes("files/$file") }.decodeToImageBitmap() }.getOrNull() } }

/** [art], as [REACTION_ART] numbers it, on its first frame, read once; null when it does not decode. */
internal fun reactionPicture(art: Int): ImageBitmap? = reactionPictures.getOrNull(art - 1)?.value

@Composable
internal actual fun reactionStill(art: Int): Painter? = remember(art) { reactionPicture(art)?.let(::BitmapPainter) }

@Composable
internal actual fun ReactionPlay(art: Int, taps: Int?, size: Dp, onError: () -> Unit) {
    val picture = remember(art) { reactionPicture(art) }
    if (picture == null) {
        LaunchedEffect(art) { onError() }
        return
    }
    Image(remember(picture) { BitmapPainter(picture) }, contentDescription = null, modifier = Modifier.size(size))
}

/** Decoded at each read, at full size: U2h owns the cache and the COVER_PX cap (Android's coverSample). */
@HiddenFromObjC
actual val NowCover.picture: ImageBitmap? get() = runCatching { jpeg.decodeToImageBitmap() }.getOrNull()

@HiddenFromObjC
actual fun clipText(): String? = UIPasteboard.generalPasteboard.strings?.firstNotNullOfOrNull { (it as? String)?.takeIf(String::isNotBlank) }

/** iOS asks only once of itself; later calls answer without a prompt. */
@Composable
@HiddenFromObjC
actual fun rememberNoticeAsk(): () -> Unit = {
    UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { _, _ -> }
}

/** None until U2h brings PHPickerViewController (u-plan.md D4): UiFeatures.photos keeps Add photo off the iPhone. */
@Composable
internal actual fun rememberPhotoPicker(px: Int, onPicked: suspend (ImageBitmap?) -> Unit): () -> Unit = {}

/** Skia's JPEG, scaled bilinear as Android's createScaledBitmap when wider; empty when Skia cannot make or encode it. */
internal actual fun ImageBitmap.jpeg(px: Int, quality: Int): ByteArray {
    val scaled = if (width > px) ImageBitmap(px, px).also { Canvas(it).drawImageRect(this, dstSize = IntSize(px, px), paint = Paint().apply { filterQuality = FilterQuality.Low }) } else this
    val bitmap = scaled.asSkiaBitmap()
    // makeFromBitmap throws a RuntimeException when Skia gives no image; encodeToData gives null when it cannot encode.
    return try {
        Image.makeFromBitmap(bitmap).encodeToData(EncodedImageFormat.JPEG, quality)?.bytes ?: ByteArray(0)
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        ByteArray(0)
    }
}

@OptIn(ExperimentalForeignApi::class)
@Suppress("CAST_NEVER_SUCCEEDS") // a Kotlin String is an NSString on Apple targets
internal actual fun graphemeCut(text: String, max: Int): String {
    if (text.length <= max) return text
    // The cut goes where the grapheme holding the character at max starts.
    return text.substring(0, (text as NSString).rangeOfComposedCharacterSequenceAtIndex(max.toULong()).useContents { location.toInt() })
}

internal actual fun nameScript(letter: String): NameScript = nameScriptOf(letter)

internal actual fun Modifier.systemGestureExclusion(): Modifier = this

internal actual fun SemanticsPropertyReceiver.tagsAsResourceIds() = Unit

/**
 * The back swipe CMP reports on the iPhone, handed to [PredictiveBack]'s collector as Android's PredictiveBackHandler
 * hands it: a flow per swipe of its moves, which ends when it completes and fails with a cancellation when it is given
 * up. A back with no swipe before it (a key, an accessibility action) is a back too, with an empty flow.
 */
private class PredictiveHandler(
    private val scope: CoroutineScope,
    private val onBack: () -> (suspend (Flow<BackProgress>) -> Unit),
) : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, true, false) {
    private var channel: Channel<BackProgress>? = null

    private fun begin(): Channel<BackProgress> {
        drop()
        val next = Channel<BackProgress>(Channel.BUFFERED)
        channel = next
        scope.launch { onBack()(next.receiveAsFlow()) }
        return next
    }

    /** The swipe given up: its collector fails with a cancellation, never left waiting. */
    private fun drop() {
        channel?.cancel()
        channel = null
    }

    override fun onBackStarted(event: NavigationEvent) {
        begin()
    }

    override fun onBackProgressed(event: NavigationEvent) {
        channel?.trySend(BackProgress(event.progress, event.swipeEdge == NavigationEvent.EDGE_LEFT))
    }

    override fun onBackCompleted() {
        (channel ?: begin()).close()
        channel = null
    }

    override fun onBackCancelled() = drop()
}

/**
 * The iPhone's root controller provides the dispatcher, its back swipe being on by default; without one this fails, as a
 * missing UiGraph does, never a back that silently does nothing. Leaving mid-swipe cancels the collector with the
 * composition's scope.
 */
@Composable
@HiddenFromObjC
actual fun PredictiveBack(enabled: Boolean, onBack: suspend (Flow<BackProgress>) -> Unit) {
    val current = rememberUpdatedState(onBack)
    val scope = rememberCoroutineScope()
    val owner = checkNotNull(LocalNavigationEventDispatcherOwner.current) { "No NavigationEventDispatcherOwner above PredictiveBack." }
    val handler = remember(scope) { PredictiveHandler(scope) { current.value } }
    SideEffect { handler.isBackEnabled = enabled }
    DisposableEffect(owner, handler) {
        owner.navigationEventDispatcher.addHandler(handler)
        onDispose { handler.remove() }
    }
}

@Composable
@HiddenFromObjC
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    PredictiveBack(enabled) { progress ->
        progress.collect { }
        onBack()
    }
}

@Composable
internal actual fun SheetWindowExit() = Unit

@Composable
@HiddenFromObjC
actual fun PlainDialogWindow(platformDim: Boolean) = Unit

internal actual fun confirmDialogProperties(): DialogProperties = DialogProperties(usePlatformDefaultWidth = false, usePlatformInsets = false, scrimColor = Color.Transparent)

@Composable
internal actual fun ReportDrawn() = Unit

package app.lyrify.ui

// What the shared screens need from each phone (lyrify-bench handoff/ios/u-plan.md 3): one expect per need, its Android
// and iPhone actuals in PlatformUi.android.kt and PlatformUi.ios.kt.

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.LifecycleResumeEffect

/** KJB's two variable fonts, one file each for both phones (androidMain/res/font). */
internal enum class FontFile { ROBOTO_FLEX, BRICOLAGE_GROTESQUE }

/** [file] as the font of [weight], its axes set by [settings]. */
internal expect fun font(file: FontFile, weight: FontWeight, settings: FontVariation.Settings): Font

/** Whether the phone has animations off ([LocalReducedMotion]). */
@Composable
internal expect fun reducedMotion(): Boolean

/** Whether glass chrome may blur what is under it ([LocalGlassBlur]). */
@Composable
internal expect fun glassBlur(): Boolean

/**
 * A setting of the phone's, as [read] gives it: read again each time the app comes back, and whenever [changes] says the
 * phone changed it while KJB stayed open (it is handed the re-read and gives back how to stop listening).
 */
@Composable
internal fun phoneSetting(changes: (changed: () -> Unit) -> () -> Unit = { { } }, read: () -> Boolean): Boolean {
    val reading by rememberUpdatedState(read)
    var on by remember { mutableStateOf(read()) }
    LifecycleResumeEffect(Unit) {
        on = reading()
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) {
        val stop = changes { on = reading() }
        onDispose { stop() }
    }
    return on
}

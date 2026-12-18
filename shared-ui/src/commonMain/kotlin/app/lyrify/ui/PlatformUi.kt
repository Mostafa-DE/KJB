@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

// What the shared screens need from each phone (lyrify-bench handoff/ios/u-plan.md 3): one expect per need, its Android
// and iPhone actuals in PlatformUi.android.kt and PlatformUi.ios.kt.

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.flow.Flow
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


/** A back swipe as the phone reports it: how far ([progress], 0 to 1) and whether it started at the start edge. */
@HiddenFromObjC
data class BackProgress(val progress: Float, val fromLeft: Boolean)

/**
 * Predictive back, as Android's [androidx.activity.compose.PredictiveBackHandler]: [onBack] collects the gesture and
 * runs to its end, or is cancelled when the gesture is given up. Android forwards to that handler.
 */
@Composable
@HiddenFromObjC
expect fun PredictiveBack(enabled: Boolean = true, onBack: suspend (Flow<BackProgress>) -> Unit)

/** Back with no gesture to follow, as Android's BackHandler. Android forwards to it. */
@Composable
@HiddenFromObjC
expect fun BackHandler(enabled: Boolean = true, onBack: () -> Unit)

/** Icons the shared screens name themselves. Callers still pass an Android drawable id ([painterOf]). */
internal enum class Glyph {
    CHEVRON_RIGHT, PAUSE_FILL, PLAY_ARROW_FILL, FAVORITE_FILL,
    LYRICS_FILL, LYRICS, AUTO_AWESOME_FILL, HEARING_FILL, HELP_FILL, HOURGLASS_TOP_FILL,
    SYNC_PROBLEM, REPLAY, SAVE, SEARCH_OFF, PIANO, VOICE_OVER_OFF, DO_NOT_DISTURB_ON,
    DIFFERENCE, PERSON_OFF, DELETE,
}

/** [which] as an Android drawable id; 0 on iPhone, where the screens that draw these have not arrived. */
internal expect fun glyph(which: Glyph): Int

/** The four status groups' labels, as Android string ids. 0 on iPhone. */
internal enum class GroupWords { HAS_LYRICS, TO_CHECK, WAITING, NO_LYRICS }

internal expect fun groupWords(which: GroupWords): Int

/** [icon] painted. An id from this app or from :shared-ui both resolve on Android. */
@Composable
internal expect fun painterOf(icon: Int): Painter

/** The script of [codePoint], for the index strip's stops. Android uses Character.UnicodeScript. */
internal enum class NameScript { GREEK, CYRILLIC, ARABIC, HANGUL, HIRAGANA, KATAKANA, HAN, OTHER }

internal expect fun nameScript(codePoint: Int): NameScript

/** Whether TalkBack, or another touch exploration service, is on. */
@Composable
internal expect fun touchExploring(): Boolean

/** Keep the system's back gesture off this area, as Android's systemGestureExclusion. A no-op on iPhone. */
internal expect fun Modifier.systemGestureExclusion(): Modifier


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

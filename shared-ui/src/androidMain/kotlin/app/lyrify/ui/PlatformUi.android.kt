package app.lyrify.ui

import android.animation.ValueAnimator
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import app.lyrify.sharedui.R

internal actual fun font(file: FontFile, weight: FontWeight, settings: FontVariation.Settings): Font = Font(
    when (file) {
        FontFile.ROBOTO_FLEX -> R.font.roboto_flex
        FontFile.BRICOLAGE_GROTESQUE -> R.font.bricolage_grotesque
    },
    weight,
    variationSettings = settings,
)

@Composable
internal actual fun reducedMotion(): Boolean = phoneSetting { !ValueAnimator.areAnimatorsEnabled() }

@Composable
internal actual fun glassBlur(): Boolean {
    val context = LocalContext.current
    return phoneSetting { glassOn(context) }
}

/** Blur needs Android 12; it is off in Battery Saver and when the user raised contrast (Android 14 and later). */
fun glassBlurs(sdk: Int, powerSave: Boolean, contrast: Float): Boolean = sdk >= Build.VERSION_CODES.S && !powerSave && contrast <= 0f

private fun glassOn(context: Context): Boolean {
    val powerSave = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    val contrast = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f else 0f
    return glassBlurs(Build.VERSION.SDK_INT, powerSave, contrast)
}

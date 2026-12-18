package app.lyrify.ui

import android.animation.ValueAnimator
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import app.lyrify.sharedui.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File

/** What KJB's theme takes from Android through PlatformUi: the fonts and the phone's own settings, as before it was shared. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class PlatformUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @After
    fun animationsBackOn() = animations(1f)

    @Test
    fun `the fonts are the Android resources, each weight with its axes`() {
        val weights = listOf(400, 500, 600, 650, 700)
        assertEquals(FontFamily(weights.map { Font(R.font.roboto_flex, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) }), BodyFont)
        assertEquals(
            FontFamily(weights.map { Font(R.font.bricolage_grotesque, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it), FontVariation.Setting("opsz", 28f))) }),
            displayFont(28),
        )
    }

    /** The iPhone reads only the font folder (build.gradle.kts). Icons and the group strings are Android resources beside it. */
    @Test
    fun `the iPhone reads the font folder and the other Android resources stay off it`() {
        assertEquals(listOf("drawable", "font", "values"), File("src/androidMain/res").list()?.sorted())
        assertEquals(listOf("bricolage_grotesque.ttf", "roboto_flex.ttf"), File("src/androidMain/res/font").list()?.sorted())
        assertEquals(true, File("build.gradle.kts").readText().contains("src/iosFont"))
    }

    @Test(timeout = 60_000)
    fun `the theme reads Remove animations and Battery Saver at the start, and again when KJB comes back`() {
        compose.setContent { LyrifyTheme { BasicText("still ${LocalReducedMotion.current}, glass ${LocalGlassBlur.current}") } }
        compose.onNodeWithText("still false, glass true").assertExists()

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        animations(0f)
        shadowOf(compose.activity.getSystemService(PowerManager::class.java)).setIsPowerSaveMode(true)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("still true, glass false").assertExists()
    }

    private fun animations(scale: Float) {
        ReflectionHelpers.callStaticMethod<Unit>(ValueAnimator::class.java, "setDurationScale", ClassParameter.from(Float::class.javaPrimitiveType, scale))
    }
}

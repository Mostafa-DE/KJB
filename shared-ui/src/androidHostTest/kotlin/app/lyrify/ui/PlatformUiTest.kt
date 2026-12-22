package app.lyrify.ui

import android.animation.ValueAnimator
import android.os.PowerManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.lyrify.sharedui.R
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File
import java.nio.file.Files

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

    /** The iPhone reads the font and drawable folders (build.gradle.kts), linked from iosFont, and nothing else. */
    @Test
    fun `the iPhone reads the font and drawable folders and nothing else`() {
        assertEquals(listOf("anim", "drawable", "font", "values"), File("src/androidMain/res").list()?.sorted())
        assertEquals(listOf("bricolage_grotesque.ttf", "roboto_flex.ttf"), File("src/androidMain/res/font").list()?.sorted())
        assertEquals(listOf("drawable", "font"), File("src/iosFont").list()?.sorted())
        assertEquals("../androidMain/res/font", Files.readSymbolicLink(File("src/iosFont/font").toPath()).toString())
        assertEquals("../androidMain/res/drawable", Files.readSymbolicLink(File("src/iosFont/drawable").toPath()).toString())
        listOf("font", "drawable").forEach { assertEquals(File("src/androidMain/res/$it").canonicalFile, File("src/iosFont/$it").canonicalFile) }
        assertEquals(true, File("src/iosFont/drawable/ic_lock.xml").isFile)
        assertEquals(true, File("build.gradle.kts").readText().contains("src/iosFont"))
    }

    /**
     * Each glyph draws its own file. The app's copy of an icon wins Android's resource merge, so each the app keeps (the
     * ones its own screens read) is the shared one byte for byte, and the two never drift apart.
     */
    @Test
    fun `each shared icon is the app's own, byte for byte`() {
        val icons = File("src/androidMain/res/drawable").listFiles().orEmpty()
        assertEquals(icons.map { it.nameWithoutExtension }.sorted(), Glyph.entries.map { compose.activity.resources.getResourceEntryName(glyph(it)) }.sorted())
        val kept = icons.filter { File("../app/src/main/res/drawable", it.name).isFile }
        assertEquals(51, kept.size)
        kept.forEach { assertEquals(it.name, File("../app/src/main/res/drawable", it.name).readText(), it.readText()) }
        Glyph.entries.forEach { which ->
            assertEquals(which.name, "ic_${which.name.lowercase()}", compose.activity.resources.getResourceEntryName(glyph(which)))
        }
    }

    @Test
    fun `Huddle's glyph reads as its vector, the friends and the note HuddleButton cuts apart`() {
        var names = emptyList<String>()
        compose.setContent { names = vectorOf(glyph(Glyph.HUDDLE)).root.filterIsInstance<VectorPath>().map { it.name } }
        compose.waitForIdle()
        assertEquals(listOf("friends", "note"), names)
    }

    @Test
    fun `the iPhone's script table names every code point as Android does`() {
        val wrong = (0..0x10FFFF).filter { String(Character.toChars(it)).let { letter -> nameScriptOf(letter) != nameScript(letter) } }
        assertEquals("the first of ${wrong.size} code points the table gets wrong", emptyList<String>(), wrong.take(20).map { "%X".format(it) })
    }

    @Test
    fun `a back swipe's moves reach PredictiveBack with their edge, and it ends in Back or a cancel`() {
        val seen = mutableListOf<BackProgress>()
        val ends = mutableListOf<String>()
        compose.setContent {
            PredictiveBack { events ->
                try {
                    events.collect { seen += it }
                    ends += "back"
                } catch (cancel: CancellationException) {
                    ends += "cancelled"
                    throw cancel
                }
            }
        }
        swipe(BackEventCompat.EDGE_LEFT, commit = true)
        swipe(BackEventCompat.EDGE_RIGHT, commit = false)
        // A Back with no swipe before it (a key, a three-button press): a back with no moves.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(listOf(BackProgress(0.5f, true), BackProgress(0.5f, false)), seen)
        assertEquals(listOf("back", "cancelled", "back"), ends)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the looking-up glyph rests at its still frame while the phone has animations off`() {
        animations(0f)
        compose.mainClock.autoAdvance = false
        compose.setContent { LyrifyTheme { BrandGlyph(Modifier.testTag("glyph"), width = 48.dp, sweeping = true) } }
        val pixels = compose.onNodeWithTag("glyph").captureToImage().toPixelMap()
        // At rest the sung part fills 65% of the middle line; a sweep starts it empty, all track.
        assertNotEquals(pixels[pixels.width * 3 / 10, pixels.height / 2], pixels[pixels.width * 95 / 100, pixels.height / 2])
    }

    @Test
    fun `a swipe under way when PredictiveBack leaves ends in a cancel and the next back is the outer one's`() {
        var shown by mutableStateOf(true)
        val ends = mutableListOf<String>()
        compose.setContent {
            PredictiveBack { events ->
                events.collect {}
                ends += "outer back"
            }
            if (shown) {
                PredictiveBack { events ->
                    try {
                        events.collect {}
                        ends += "back"
                    } catch (cancel: CancellationException) {
                        ends += "cancelled"
                        throw cancel
                    }
                }
            }
        }
        val back = compose.activity.onBackPressedDispatcher
        compose.runOnUiThread {
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        compose.runOnUiThread { shown = false }
        compose.waitForIdle()
        // The swipe ends with PredictiveBack: its let-go is a back for no one. The next back is the outer one's,
        // which a handler left behind would take.
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        assertEquals(listOf("cancelled"), ends)
        swipe(BackEventCompat.EDGE_LEFT, commit = true)
        assertEquals(listOf("cancelled", "outer back"), ends)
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

    /** A back swipe from [edge] as the platform sends one, through the activity's dispatcher: started, moved halfway, then let go of ([commit]) or given up. */
    private fun swipe(edge: Int, commit: Boolean) {
        val back = compose.activity.onBackPressedDispatcher
        compose.runOnUiThread {
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, edge))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.5f, edge))
        }
        compose.waitForIdle()
        compose.runOnUiThread { if (commit) back.onBackPressed() else back.dispatchOnBackCancelled() }
        compose.waitForIdle()
    }

    private fun animations(scale: Float) {
        ReflectionHelpers.callStaticMethod<Unit>(ValueAnimator::class.java, "setDurationScale", ClassParameter.from(Float::class.javaPrimitiveType, scale))
    }
}

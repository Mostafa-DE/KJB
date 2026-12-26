package app.lyrify.ui

import android.Manifest
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.PowerManager
import android.view.View
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.platform.LocalView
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
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.lyrify.huddle.Messages
import app.lyrify.huddle.photoOf
import app.lyrify.sharedui.R
import app.lyrify.widget.CropRect
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame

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

    @Test
    fun `a sheet with no window's owner above it hears Back at the page's`() {
        val back = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        var heard = 0
        compose.setContent {
            CompositionLocalProvider(LocalView provides View(compose.activity), LocalNavigationEventDispatcherOwner provides owner) {
                SheetWindowBack(enabled = true) { swipe ->
                    swipe.collect {}
                    heard++
                }
            }
        }
        compose.waitForIdle()
        compose.runOnUiThread { back.backCompleted() }
        compose.waitForIdle()
        assertEquals(1, heard)
    }

    /** The iPhone reads the font and drawable folders, the reactions' art and its licence texts (LicencesTest) from iosFont (build.gradle.kts), and nothing else. */
    @Test
    fun `the iPhone reads the font and drawable folders and nothing else`() {
        assertEquals(listOf("anim", "drawable", "drawable-nodpi", "font", "raw", "values"), File("src/androidMain/res").list()?.sorted())
        assertEquals(listOf("bricolage_grotesque.ttf", "roboto_flex.ttf"), File("src/androidMain/res/font").list()?.sorted())
        assertEquals(listOf("drawable", "files", "font"), File("src/iosFont").list()?.sorted())
        // The reactions' art, each its own link to :shared-ui's Android copy (the Camp, U2f).
        val art = File("src/androidMain/res/raw").listFiles().orEmpty().toList() + File("src/androidMain/res/drawable-nodpi/reaction_pig_face.png")
        val links = File("src/iosFont/files").listFiles().orEmpty().filter { it.name != "licences" }
        assertEquals(art.map { it.canonicalFile }.sortedBy { it.name }, links.map { it.canonicalFile }.sortedBy { it.name })
        links.forEach { link ->
            val folder = if (link.name == "reaction_pig_face.png") "drawable-nodpi" else "raw"
            assertEquals("../../androidMain/res/$folder/${link.name}", Files.readSymbolicLink(link.toPath()).toString())
        }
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
        assertEquals(103, kept.size)
        kept.forEach { assertEquals(it.name, File("../app/src/main/res/drawable", it.name).readText(), it.readText()) }
        Glyph.entries.forEach { which ->
            assertEquals(which.name, "ic_${which.name.lowercase()}", compose.activity.resources.getResourceEntryName(glyph(which)))
        }
    }

    @Test
    fun `the clipboard reads as its first item with words, and as none when it has none`() {
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()
        assertNull(clipText())
        clipboard.setPrimaryClip(ClipData.newPlainText("blank", " ").apply { addItem(ClipData.Item("Join Wren on Huddle")) })
        assertEquals("Join Wren on Huddle", clipText())
    }

    @Test
    fun `the notice ask asks for POST_NOTIFICATIONS while KJB may not notify, and nothing once it may`() {
        var ask: () -> Unit = {}
        compose.setContent { ask = rememberNoticeAsk() }
        compose.runOnIdle { ask() }
        val asked = shadowOf(compose.activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), asked?.requestedPermissions?.toList())
        shadowOf(compose.activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        compose.runOnIdle { ask() }
        assertSame("no second ask", asked, shadowOf(compose.activity).lastRequestedPermission)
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

    /** A [width] by [height] picture of noise, every pixel opaque. */
    private fun noise(width: Int, height: Int, seed: Int = 1): Bitmap {
        val random = Random(seed)
        return Bitmap.createBitmap(IntArray(width * height) { 0xFF000000.toInt() or random.nextInt(0x1000000) }, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun Bitmap.pixels(): IntArray = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the circle's square is cut pixel for pixel as Bitmap createBitmap cut it, also from a photo read from a JPEG`() {
        val jpeg = ByteArrayOutputStream().also { noise(64, 48, seed = 2).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        // A Display P3 photo (a gallery's iPhone photos, several Android cameras) stays in its own colour space.
        val p3 = Bitmap.createBitmap(37, 23, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.DISPLAY_P3)).apply { setPixels(noise(37, 23, seed = 3).pixels(), 0, 37, 0, 0, 37, 23) }
        for (picture in listOf(noise(37, 23), BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size), p3)) {
            for (square in listOf(CropRect(5, 3, 17, 17), CropRect(0, 0, 23, 23), CropRect(picture.width - 9, picture.height - 9, 9, 9))) {
                val cut = picture.asImageBitmap().cropped(square).asAndroidBitmap()
                val before = Bitmap.createBitmap(picture, square.x, square.y, square.width, square.height)
                assertEquals("$square", before.width to before.height, cut.width to cut.height)
                assertEquals("$square", before.colorSpace, cut.colorSpace)
                assertArrayEquals("$square", before.pixels(), cut.pixels())
            }
        }
        assertEquals(ColorSpace.get(ColorSpace.Named.DISPLAY_P3), p3.asImageBitmap().cropped(CropRect(1, 1, 9, 9)).asAndroidBitmap().colorSpace)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a square not inside the picture is refused, as Bitmap createBitmap refused it`() {
        val picture = noise(37, 23).asImageBitmap()
        // Also an empty square, and ones whose far edge is past Int.MAX_VALUE.
        val outside = listOf(CropRect(-1, 0, 9, 9), CropRect(0, -1, 9, 9), CropRect(30, 0, 9, 9), CropRect(0, 15, 9, 9), CropRect(0, 0, 0, 9), CropRect(Int.MAX_VALUE, 0, 9, 9), CropRect(0, Int.MAX_VALUE, 9, 9))
        for (square in outside) {
            assertThrows("$square", IllegalArgumentException::class.java) { picture.cropped(square) }
        }
    }

    /** The size a JPEG's header gives, or none when [bytes] are not one. */
    private fun jpegSize(bytes: ByteArray): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return (bounds.outWidth to bounds.outHeight).takeIf { bounds.outMimeType == "image/jpeg" }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a square picture is a JPEG scaled down to px across only when wider`() {
        assertEquals(128 to 128, jpegSize(noise(300, 300).asImageBitmap().jpeg(128, 90)))
        assertEquals(100 to 100, jpegSize(noise(100, 100).asImageBitmap().jpeg(128, 90)))
        // A lower quality is a smaller file.
        val square = noise(128, 128).asImageBitmap()
        assertTrue(square.jpeg(128, 50).size < square.jpeg(128, 95).size)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the photo made from the circle's square is 128 px within the cap, at the best quality that fits`() {
        for (px in listOf(300, 1_000)) {
            // A photo, not noise: gradients and blocks with a little grain, read back from a JPEG at 95.
            val grain = Random(1)
            val pixels = IntArray(px * px) { at ->
                val (x, y) = at % px to at / px
                val r = (x * 255 / px + grain.nextInt(16)).coerceAtMost(255)
                val g = (y * 255 / px + grain.nextInt(16)).coerceAtMost(255)
                val b = (if ((x / (px / 4 + 1) + y / (px / 4 + 1)) % 2 == 0) 200 else 60) + grain.nextInt(16)
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val bytes = ByteArrayOutputStream().also { Bitmap.createBitmap(pixels, px, px, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
            val square = BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
            val made = photoOf { side, quality -> square.jpeg(side, quality) }
            assertNotNull(made)
            assertTrue("${made!!.jpeg.size} bytes", made.jpeg.size in 1..Messages.PHOTO_MAX_BYTES)
            assertEquals(Messages.PHOTO_PX to Messages.PHOTO_PX, jpegSize(made.jpeg))
            assertNotNull(made.picture)
            // The best quality that fits: every better one is over the cap.
            val rung = Messages.COVER_QUALITIES.indexOfFirst { square.jpeg(Messages.PHOTO_PX, it).contentEquals(made.jpeg) }
            assertTrue("rung $rung", rung >= 0)
            Messages.COVER_QUALITIES.take(rung).forEach { better -> assertTrue("$better fits too", square.jpeg(Messages.PHOTO_PX, better).size > Messages.PHOTO_MAX_BYTES) }
        }
    }
}

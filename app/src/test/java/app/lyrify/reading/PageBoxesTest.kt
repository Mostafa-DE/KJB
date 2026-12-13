package app.lyrify.reading

import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * 5.2's boxes through /Rotate and the CropBox (2.3: shares of the page as shown). The variants are ar-naskh.pdf turned
 * by /Rotate 90, 180 and 270, and cut to the CropBox [30 50 w-20 h-40] (with and without /Rotate 90); the S2a bake-off
 * checked the same boxes on the rendered ink (s2a-progress.log). ar-naskh-cut.pdf is its page 1 with a CropBox that
 * leaves out the last line.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageBoxesTest {
    @Before
    fun init() = PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())

    @Test
    fun `a page turned by its rotation shows the upright page's boxes turned with it`() {
        val upright = page("ar-naskh")
        for ((rotation, name) in listOf(90 to "ar-naskh-rot90", 180 to "ar-naskh-rot180", 270 to "ar-naskh-rot270")) {
            val turned = page(name)
            assertEquals(name, rotation, turned.rotation)
            assertEquals(name, if (rotation == 180) upright.width to upright.height else upright.height to upright.width, turned.width to turned.height)
            val want = words(upright).map { (text, b) ->
                text to when (rotation) {
                    90 -> TextBox(1 - b.bottom, b.left, 1 - b.top, b.right)
                    180 -> TextBox(1 - b.right, 1 - b.bottom, 1 - b.left, 1 - b.top)
                    else -> TextBox(b.top, 1 - b.right, b.bottom, 1 - b.left)
                }
            }
            assertSame(name, want, words(turned), 0.01f)
        }
    }

    @Test
    fun `a cropped page's boxes are shares of its CropBox, turned too when it is rotated`() {
        val upright = page("ar-naskh")
        val crop = page("ar-naskh-crop")
        assertEquals(upright.width - 50, crop.width, 0.01f)
        assertEquals(upright.height - 90, crop.height, 0.01f)
        val want = words(upright).map { (text, b) ->
            text to TextBox(b.left * upright.width - 30, b.top * upright.height - 40, b.right * upright.width - 30, b.bottom * upright.height - 40)
        }
        assertSame("crop", want, words(crop).map { (text, b) -> text to TextBox(b.left * crop.width, b.top * crop.height, b.right * crop.width, b.bottom * crop.height) }, 0.5f)
        val turned = page("ar-naskh-crop-rot90")
        assertSame(
            "crop and rot90",
            words(crop).map { (text, b) -> text to TextBox(1 - b.bottom, b.left, 1 - b.top, b.right) },
            words(turned),
            0.001f,
        )
    }

    @Test
    fun `a line outside the CropBox is not read`() {
        val upright = page("ar-naskh").lines.map { line -> line.words.map { it.text } }
        assertEquals(upright.dropLast(1), page("ar-naskh-cut").lines.map { line -> line.words.map { it.text } })
    }

    @Test
    fun `every word box is inside the page and not empty`() {
        for (name in listOf("ar-naskh", "ar-naskh-rot90", "ar-naskh-crop", "ar-naskh-cut", "ar-amiri", "ar-lo")) {
            val page = page(name)
            for ((text, b) in words(page)) {
                assertTrue("$name $text $b", b.left >= 0f && b.top >= 0f && b.right <= 1f && b.bottom <= 1f && b.left < b.right && b.top < b.bottom)
            }
        }
    }

    private fun page(name: String): PageText = PDDocument.load(checkNotNull(javaClass.getResourceAsStream("/reading/$name.pdf")) { name }).use { PdfText.read(it, 0, { true }) }

    private fun words(page: PageText): List<Pair<String, TextBox>> = page.lines.flatMap { line -> line.words.map { it.text to it.box } }

    private fun assertSame(name: String, want: List<Pair<String, TextBox>>, got: List<Pair<String, TextBox>>, tolerance: Float) {
        assertEquals(name, want.map { it.first }, got.map { it.first })
        want.zip(got).forEach { (w, g) ->
            val (a, b) = w.second to g.second
            assertTrue("$name ${w.first}: $a vs $b", listOf(a.left - b.left, a.top - b.top, a.right - b.right, a.bottom - b.bottom).all { abs(it) <= tolerance })
        }
    }
}

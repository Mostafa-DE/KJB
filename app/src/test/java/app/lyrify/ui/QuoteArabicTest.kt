package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import app.lyrify.settings.DockTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 4.4's Quote from a PDF: an Arabic quote reads right to left from the card's right edge, beside the book's cover. Made-up names. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class QuoteArabicTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `an Arabic quote starts at the card's right edge and the book's cover shows with no file`() {
        val words = "العلم نور"
        val cover = File(folder.root, "cover.jpg").apply { writeBytes(ByteArray(0)) }
        compose.setContent {
            CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }, LocalToasts provides remember { ToastState() }) {
                LyrifyTheme { QuoteSheet(Quote(words, "", "Wren's notebook", "Auk Tern", cover)) {} }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(words, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        val layout = layouts.single()
        assertEquals(ResolvedTextDirection.Rtl, layout.getParagraphDirection(0))
        assertEquals(layout.size.width.toFloat(), layout.getLineRight(0), 1f)
        assertTrue("the line starts at ${layout.getLineLeft(0)} of ${layout.size.width}", layout.getLineLeft(0) > layout.size.width / 4f)
        compose.onNodeWithText("Wren's notebook", useUnmergedTree = true).assertExists()
    }
}

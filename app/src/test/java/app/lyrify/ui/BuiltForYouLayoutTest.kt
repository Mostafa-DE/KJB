package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Built for you on Library as the owner's 4.2 r3 screenshot asked (fx3): the tiles sit side by side from the page's
 * start margin, 80 dp wide (fx5, the owner's 4.2 r4 Library: smaller still) and 12 dp apart, with no room kept for a tile that is hidden, and the row scrolls sideways
 * to the screen's edge, telling the tab pages so. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class BuiltForYouLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val songs = (1..30).map { made("Made-up song $it") }

    /** For you off and the Weekly mix off, as on the owner's phone with the mix hidden: On Repeat alone. */
    private val onRepeatOnly = Settings().let { it.copy(suggestions = it.suggestions.copy(forYouCard = false, weeklyMix = false)) }

    @Test
    fun aHiddenTileLeavesNoGapAndTheNextTileStartsAtThePageMargin() {
        compose.setContent { Shell { BuiltForYouShelf(ui(onRepeatOnly)) } }
        compose.waitUntil(10_000) { tileShown("On Repeat") }
        // On 4.2 r3 On Repeat sat in the row's last third with an empty slot before it.
        val tile = tile("On Repeat")
        assertEquals(16f, tile.left.value, 1f)
        assertEquals(80f, (tile.right - tile.left).value, 1f)
    }

    @Test
    fun theWeeklyMixComesBeforeOnRepeatTwelveDpApart() {
        // The Weekly mix comes from the app's own graphs, not from ui(): here they read Robolectric's empty MediaStore
        // and an empty play log, so it is the tile counting up to the first mix (WeeklyMix.Waiting).
        val settings = Settings().let { it.copy(suggestions = it.suggestions.copy(forYouCard = false)) }
        compose.setContent { Shell { BuiltForYouShelf(ui(settings)) } }
        compose.waitUntil(10_000) { tileShown("Weekly mix") && tileShown("On Repeat") }
        assertEquals(listOf(16f, 16f + 80f + 12f), listOf(tile("Weekly mix").left.value, tile("On Repeat").left.value))
        assertEquals(listOf(80f, 80f), listOf("Weekly mix", "On Repeat").map { tile(it).let { bounds -> (bounds.right - bounds.left).value } })
    }

    @Test
    fun atALargeFontATilesTitleTakesTwoLinesOfTheTilesWholeWidthInsteadOfBeingCut() {
        var expected = 0f
        compose.setContent {
            Shell {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    // The art, then the title on up to two lines and the line on one, of the tile's 80 dp, 6 dp above and 4 below.
                    val measurer = rememberTextMeasurer()
                    val width = Constraints(maxWidth = with(LocalDensity.current) { 80.dp.roundToPx() })
                    val title = measurer.measure("On Repeat", MaterialTheme.typography.titleSmall, TextOverflow.Ellipsis, maxLines = 2, constraints = width)
                    val line = measurer.measure("Fills up as you replay", MaterialTheme.typography.bodySmall, TextOverflow.Ellipsis, maxLines = 1, constraints = width)
                    expected = 80f + 6f + 4f + with(LocalDensity.current) { (title.size.height + line.size.height).toDp().value }
                    BuiltForYouShelf(ui(onRepeatOnly))
                }
            }
        }
        compose.waitUntil(10_000) { tileShown("On Repeat") }
        // On 4.2 r3's build "On Repeat" was cut to "On R..." on one line beside its icon.
        assertEquals(expected, tile("On Repeat").let { (it.bottom - it.top).value }, 1f)
    }

    @Test
    fun theRowScrollsSidewaysToTheScreensEdgeAndKeepsTheTabsFingerWhileItCan() {
        val rows = HashMap<ScrollableState, Rect>()
        compose.setContent {
            Shell {
                // A screen narrower than the row: 16 + 80 + 16 dp.
                CompositionLocalProvider(LocalSidewaysRows provides rows) { Box(Modifier.width(90.dp)) { BuiltForYouShelf(ui(onRepeatOnly)) } }
            }
        }
        compose.waitUntil(10_000) { tileShown("On Repeat") }
        // The tab pages hear of the row, so a sideways finger on it scrolls it while it can.
        compose.runOnIdle { assertEquals(1, rows.size) }
        // Cut at the screen's edge, not at the end margin, so the part showing says there is more.
        assertEquals(90f, tile("On Repeat").right.value, 1f)
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)).performTouchInput { swipeLeft() }
        compose.waitForIdle()
        // Scrolled to its end: the tile's end 16 dp in from the edge.
        assertEquals(90f - 16f, tile("On Repeat").right.value, 1f)
    }

    @Test
    fun aTilesLineTakesOneLineAndForYousSaysEveryMorningWhichFitsIt() {
        // fx5: "New every morning" took two lines on r4; "Every morning" fits the tile's one line.
        val words = compose.activity.getString(app.lyrify.R.string.suggest_for_you_tile)
        assertEquals("Every morning", words)
        var cut = true
        compose.setContent {
            // In KJB's own type, as the tile is.
            LyrifyTheme {
                val measurer = rememberTextMeasurer()
                val width = Constraints(maxWidth = with(LocalDensity.current) { 80.dp.roundToPx() })
                cut = measurer.measure(words, MaterialTheme.typography.bodySmall, TextOverflow.Ellipsis, maxLines = 1, constraints = width).isLineEllipsized(0)
            }
        }
        compose.waitForIdle()
        assertTrue("\"$words\" fits one line of 80 dp", !cut)
    }

    private fun ui(settings: Settings) = LibraryUi(LibraryState.Ready(Library.of(songs, settings)), settings, PlaylistsState(), queues = emptyList(), ledger = LedgerState())

    /** A tile by its name: its TalkBack words start with it ("On Repeat, 0 of 5, ..."). */
    private fun tileNode(name: String) = SemanticsMatcher("$name's tile") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.startsWith("$name, ") == true
    }

    private fun tileShown(name: String) = compose.onAllNodes(tileNode(name)).fetchSemanticsNodes().isNotEmpty()

    private fun tile(name: String) = compose.onNode(tileNode(name)).getBoundsInRoot()

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val toasts = remember { ToastState() }
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides toasts, content = content)
    }

    private fun made(title: String): Song = Song(
        ref = SongRef("/storage/emulated/0/Music/KJB test/Made up/$title.mp3"),
        title = title,
        artist = "Made-up artist",
        album = "Made up",
        albumArtist = null,
        durationMs = 200_000,
        track = null,
        disc = null,
        year = null,
        genre = null,
        folder = "Music/KJB test/Made up/",
        addedAt = null,
        modifiedAt = null,
        sizeBytes = 4_000_000,
        mimeType = "audio/mpeg",
    )
}

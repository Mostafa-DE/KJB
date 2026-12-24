package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.suggestions.Suggestions
import app.lyrify.suggestions.SuggestionsGraph
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.toKotlinDayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

/**
 * Built for you on Library as compact cards (fx7, the owner after 4.2 r5: the section still took too much of the page):
 * one row that scrolls sideways from the page's start margin, each card 64 dp tall at font 1.0 with its 48 dp cover on
 * the left and its title and line on one line each, Favourites the last card, no room kept for a hidden one, the whole
 * section at most 112 dp. The cover plays, the rest opens, both 48 dp or more; TalkBack has one stop with Play as an
 * action. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class BuiltForYouLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val songs = (1..30).map { made("Made-up song $it") }

    private val nav = Navigator(NavState.start(DockTab.LIBRARY))

    /** For you off and the Weekly mix off, as on the owner's phone with the mix hidden: On Repeat and Favourites. */
    private val onRepeatOnly = Settings().let { it.copy(suggestions = it.suggestions.copy(forYouCard = false, weeklyMix = false)) }

    /** For you off: the Weekly mix, On Repeat and Favourites. */
    private val weeklyOn = Settings().let { it.copy(suggestions = it.suggestions.copy(forYouCard = false)) }

    @Test
    fun aHiddenCardLeavesNoGapAndTheNextCardStartsAtThePageMargin() {
        compose.setContent { Shell { BuiltForYouShelf(ui(onRepeatOnly)) } }
        compose.waitUntil(10_000) { cardShown("On Repeat") }
        assertEquals(16f, card("On Repeat").left.value, 1f)
    }

    @Test
    fun atFontOneACardIs64DpTallAndSizedToItsWordsBetween168And220DpWide() {
        compose.setContent { Shell { BuiltForYouShelf(ui(onRepeatOnly)) } }
        compose.waitUntil(10_000) { cardShown("On Repeat") && cardShown("Favourites") }
        // 4.2 r5's tile was 80 dp wide and 126 dp tall, its name and line under its art.
        for (name in listOf("On Repeat", "Favourites")) {
            val card = card(name)
            assertEquals("$name's height", 64f, (card.bottom - card.top).value, 1f)
            assertTrue("$name's width ${card.right - card.left}", (card.right - card.left).value in 167f..221f)
        }
    }

    @Test
    fun atFontOnePointFiveACardGrowsToFitItsTitleAndLineOnOneLineEach() {
        var expected = 0f
        compose.setContent {
            Shell {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                    // 8 dp above and below the taller of the 48 dp cover and the title and line on one line each.
                    val measurer = rememberTextMeasurer()
                    val title = measurer.measure("On Repeat", MaterialTheme.typography.titleSmall, TextOverflow.Ellipsis, maxLines = 1)
                    val line = measurer.measure("Fills up as you replay", MaterialTheme.typography.bodySmall, TextOverflow.Ellipsis, maxLines = 1)
                    expected = 16f + maxOf(48f, with(LocalDensity.current) { (title.size.height + line.size.height).toDp().value })
                    BuiltForYouShelf(ui(onRepeatOnly))
                }
            }
        }
        compose.waitUntil(10_000) { cardShown("On Repeat") }
        assertTrue("taller than at font 1.0", expected > 64f)
        assertEquals(expected, card("On Repeat").let { (it.bottom - it.top).value }, 1f)
    }

    @Test
    fun theWholeSectionIsAtMost112DpTallAtFontOne() {
        compose.setContent { Shell { Box(Modifier.testTag("section")) { BuiltForYouShelf(ui(onRepeatOnly)) } } }
        compose.waitUntil(10_000) { cardShown("On Repeat") }
        // 4.2 r5: the heading and the tiles, 182 dp, then Favourites' own 64 dp row under them.
        val section = compose.onNodeWithTag("section").getBoundsInRoot()
        assertTrue("${section.bottom - section.top}", (section.bottom - section.top).value <= 112f)
    }

    @Test
    @Config(qualifiers = "w1000dp-h915dp-xxhdpi")
    fun favouritesIsTheLastCardAfterTheMixesTwelveDpApartAndOpensItsListAndItsOldRowIsGone() {
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, weeklyOn)), weeklyOn, PlaylistsState(favouriteSongs = songs.take(3).map { it.ref }), ledgerState = mutableStateOf(LedgerState()))
        compose.setContent { Shell { BuiltForYouShelf(ui) } }
        compose.waitUntil(10_000) { cardShown("Weekly mix") && cardShown("On Repeat") && cardShown("Favourites") }
        // Favourites shows first and slides along as the mixes come in before it: read the places once it has.
        compose.waitForIdle()
        val (weekly, repeat, favourites) = listOf("Weekly mix", "On Repeat", "Favourites").map(::card)
        assertEquals(16f, weekly.left.value, 1f)
        assertEquals(listOf(weekly.right.value + 12f, repeat.right.value + 12f), listOf(repeat.left.value, favourites.left.value))
        // Its line as its row had it: how many songs, or "None yet".
        assertTrue(compose.onNode(cardNode("Favourites")).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single().endsWith(", 3 songs"))
        compose.onNode(cardNode("Favourites")).performClick()
        compose.runOnIdle { assertEquals(Page.BuiltIn(BuiltInList.FAVOURITES), nav.state.pages.last()) }
        // Songs has no Favourites row of its own any more.
        val songsTab = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/LibraryScreen.kt").readText().substringAfter("private fun SongsTab(").substringBefore("\n}\n")
        assertFalse("item(key = \"favourites\"" in songsTab)
    }

    @Test
    fun aCardsCoverPlaysAndTheRestOpensBothAFingerWideAndTalkBackHasOneStopWithPlayAsAnAction() {
        var plays = 0
        var opens = 0
        compose.setContent {
            Shell {
                LazyRow {
                    item {
                        ShelfCard("Made-up mix", "Every morning", onOpen = { opens++ }, onPlay = { plays++ }, onHide = {}) { MosaicTile(songs.take(4).map { it.ref }) }
                    }
                }
            }
        }
        val card = compose.onNode(cardNode("Made-up mix")).fetchSemanticsNode()
        val play = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNode()
        val cover = play.touchBoundsInRoot
        val whole = card.boundsInRoot
        // A finger's 48 dp each way: the cover, and the card beside it.
        with(compose.density) {
            assertTrue("cover $cover", cover.width.toDp().value >= 48f && cover.height.toDp().value >= 48f)
            assertTrue("rest ${whole.right - cover.right}", (whole.right - cover.right).toDp().value >= 48f && whole.height.toDp().value >= 48f)
        }
        compose.onRoot().performTouchInput { click(cover.center) }
        compose.runOnIdle { assertEquals(listOf(1, 0), listOf(plays, opens)) }
        compose.onRoot().performTouchInput { click(Offset((cover.right + whole.right) / 2, whole.center.y)) }
        compose.runOnIdle { assertEquals(listOf(1, 1), listOf(plays, opens)) }
        // TalkBack: the card's words, with Play and Hide as its actions; the cover is no stop of its own.
        assertEquals(listOf("Made-up mix, Every morning"), card.config[SemanticsProperties.ContentDescription])
        assertEquals(
            listOf(compose.activity.getString(R.string.insights_play_song, "Made-up mix"), compose.activity.getString(R.string.suggest_hide)),
            card.config[SemanticsActions.CustomActions].map { it.label },
        )
    }

    @Test
    fun aLongPressOnTheCoverOffersHideAsOnTheRestOfTheCardAndPlaysNothing() {
        var plays = 0
        compose.setContent {
            Shell {
                LazyRow {
                    item { ShelfCard("Made-up mix", "Every morning", onOpen = {}, onPlay = { plays++ }, onHide = {}) { MosaicTile(songs.take(4).map { it.ref }) } }
                }
            }
        }
        val cover = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNode().touchBoundsInRoot
        compose.onRoot().performTouchInput { longClick(cover.center) }
        compose.waitForIdle()
        // Play would hide For you's and the Weekly mix's card for the day: a long press is Hide's, wherever it lands.
        compose.runOnIdle { assertEquals(0, plays) }
        compose.onNodeWithText(compose.activity.getString(R.string.suggest_hide)).assertExists()
    }

    @Test
    fun atFontTwoTheCoverStays48DpWithItsNewPillAndPlayOnIt() {
        compose.setContent {
            Shell {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    LazyRow {
                        item { ShelfCard("Made-up mix", "20 new songs", new = true, onOpen = {}, onPlay = {}) { MosaicTile(songs.take(4).map { it.ref }) } }
                    }
                }
            }
        }
        // The cover's words keep their size as a cover's picture does; the card's title and line grow instead.
        val cover = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).getBoundsInRoot()
        assertEquals(listOf(48f, 48f), listOf((cover.right - cover.left).value, (cover.bottom - cover.top).value))
    }

    @Test
    fun theCardsWiderThanTheScreenScrollSidewaysToFavouritesAtTheEndMargin() {
        compose.setContent { Shell { BuiltForYouShelf(ui(weeklyOn)) } }
        compose.waitUntil(10_000) { cardShown("Weekly mix") && cardShown("On Repeat") }
        // The Weekly mix, On Repeat and Favourites are wider than the 412 dp screen: at first Favourites is out of sight.
        assertTrue(!cardShown("Favourites") || card("Favourites").let { it.right - it.left }.value == 0f)
        repeat(4) { compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)).performTouchInput { swipeLeft() } }
        compose.waitForIdle()
        assertEquals(412f - 16f, card("Favourites").right.value, 1f)
    }

    @Test
    fun theRowScrollsSidewaysToTheScreensEdgeAndKeepsTheTabsFingerWhileItCan() {
        // Changed on purpose (council round 3): the index strip is told to the tab pages through the same map.
        val rows = HashMap<Any, Rect>()
        compose.setContent {
            Shell {
                // A screen narrower than one card.
                CompositionLocalProvider(LocalSidewaysRows provides rows) { Box(Modifier.width(90.dp)) { BuiltForYouShelf(ui(onRepeatOnly)) } }
            }
        }
        compose.waitUntil(10_000) { cardShown("On Repeat") }
        // The tab pages hear of the row, so a sideways finger on it scrolls it while it can.
        compose.runOnIdle { assertEquals(1, rows.size) }
        // Cut at the screen's edge, not at the end margin, so the part showing says there is more.
        assertEquals(90f, card("On Repeat").right.value, 1f)
        repeat(8) { compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)).performTouchInput { swipeLeft() } }
        compose.waitForIdle()
        // Scrolled to its end: the last card's end 16 dp in from the edge.
        assertEquals(90f - 16f, card("Favourites").right.value, 1f)
    }

    @Test
    fun onTheDayTheWeeklyMixIsMadeItsCardIsNewAndSaysSo() {
        val app = compose.activity.application
        val today = LocalDate.now()
        // The shelf reads the app's one Suggestions, whose file is in the folder of the test that made it first, maybe an
        // earlier class's. No seam gives the shelf another instance.
        val suggestions = SuggestionsGraph.suggestions(app)
        fun field(name: String) = Suggestions::class.java.getDeclaredField(name).apply { isAccessible = true }
        val kept = field("weeklyFile").get(suggestions) as File
        val before = kept.takeIf { it.isFile }?.readText()
        // It keeps this week's mix in memory too: forgotten under its lock, before for this test and after for the later ones.
        fun forget() = runBlocking { (field("lock").get(suggestions) as Mutex).withLock { field("thisWeek").set(suggestions, null) } }
        try {
            kept.parentFile?.mkdirs()
            // Today is the mix day and this week's mix is kept, as the day the mix is made reads it.
            runBlocking { Lyrify.settings(app).update { it.copy(suggestions = it.suggestions.copy(forYouCard = false, weeklyDay = today.dayOfWeek.toKotlinDayOfWeek())) } }
            forget()
            kept.writeText("""{"day":"$today","songs":[]}""")
            compose.setContent { Shell { BuiltForYouShelf(ui(weeklyOn)) } }
            val line = compose.activity.resources.getQuantityString(R.plurals.suggest_weekly_new, 0, 0)
            fun words() = compose.onAllNodes(cardNode("Weekly mix")).fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
            runCatching { compose.waitUntil(10_000) { words()?.contains(line) == true } }
            assertEquals("Weekly mix, ${compose.activity.getString(R.string.suggest_new)}, $line", words())
        } finally {
            try {
                if (before == null) kept.delete() else kept.writeText(before)
            } finally {
                try {
                    runBlocking { Lyrify.settings(app).update { it.copy(suggestions = Settings().suggestions) } }
                } finally {
                    forget()
                }
            }
        }
    }

    private fun ui(settings: Settings) = LibraryUi(LibraryState.Ready(Library.of(songs, settings)), settings, PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))

    /** A card by its name: its TalkBack words start with it ("On Repeat, 0 of 5, ..."). */
    private fun cardNode(name: String) = SemanticsMatcher("$name's card") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.startsWith("$name, ") == true
    }

    private fun cardShown(name: String) = compose.onAllNodes(cardNode(name)).fetchSemanticsNodes().isNotEmpty()

    private fun card(name: String) = compose.onNode(cardNode(name)).getBoundsInRoot()

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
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

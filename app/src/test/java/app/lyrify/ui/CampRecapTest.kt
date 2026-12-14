package app.lyrify.ui

import android.provider.Settings as SystemSettings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.audio.OutputKind
import app.lyrify.data.LedgerState
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleLog
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleStorage
import app.lyrify.huddle.KeptCampSong
import app.lyrify.huddle.Messages
import app.lyrify.huddle.RecapDedication
import app.lyrify.huddle.RecapSong
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.similar.ArtistSimilar
import app.lyrify.similar.Match
import app.lyrify.similar.Neighbour
import app.lyrify.similar.SimilarGraph
import app.lyrify.stats.CampCard
import app.lyrify.stats.FriendName
import app.lyrify.stats.InteractionKind
import app.lyrify.stats.ListeningPeriod
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayStart
import app.lyrify.stats.PlaysSchema
import app.lyrify.stats.SpokenCard
import app.lyrify.stats.StartedBy
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.fakeInsightsPage
import app.lyrify.stats.phoneCalendar
import app.lyrify.suggestions.SuggestionsGraph
import app.lyrify.tags.lookup.Names
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Camp recap screen (KJB 4.5, the owner's approved mockup): its title by who hosted, a section only when the Camp
 * had something for it, and Save the setlist with the songs this phone holds. Made-up names.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class CampRecapTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val wren = FriendName("f-wren", "Wren", false)
    private val auk = FriendName("f-auk", "Auk", false)
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val bell = CardSong("Brass Bell", "Rook Vale", null, 180_000)
    private val here = song("Music/Harbour Glass/01 Paper Lantern.mp3", title = "Paper Lantern")
    private val library = Library.of(listOf(here), Settings())
    private val quiet = CampRecap(
        "c-1", T0, T0 + 600_000, hosted = false,
        friends = mapOf(wren.id to 600_000L, auk.id to 300_000L),
        songs = listOf(RecapSong("h-lantern", lantern, T0, 200_000), RecapSong("h-bell", bell, T0 + 200_000, 180_000)),
    )

    @Test
    fun aQuietCampShowsItsCampAndHidesTheSectionsItHasNothingFor() {
        compose.setContent { LyrifyTheme { CampRecapScreen(quiet, listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null) } }
        compose.onNodeWithText("Jamming with Wren and Auk 🤘").assertExists()
        compose.onNodeWithText("3 in the crowd").assertExists()
        compose.onNodeWithText("Showed up: You, Wren, and Auk 🤘").assertExists()
        for (hidden in listOf("Song of the night 🔥", "This one's for you 🎤", "Loudest cheers 🤘", "Backstage 🎸", "Relive it in Insights")) {
            compose.onNodeWithText(hidden).assertDoesNotExist()
        }
        compose.onNodeWithText("Everything else from this Camp is deleted. Only this recap is kept. It stays on your phone.").assertExists()
    }

    @Test
    fun aCampYouHostedShowsItsMostLovedSongDedicationsReactionsAndComingsAndGoings() {
        val recap = quiet.copy(
            hosted = true,
            sent = mapOf("🔥" to 3),
            received = mapOf("🤘" to 2, "🔥" to 1),
            loved = mapOf("h-lantern" to 4),
            dedications = listOf(RecapDedication(wren.id, HuddlePhotos.OWN, "h-lantern", "this solo is yours")),
            joins = 2,
            breaks = 1,
            newHost = auk.id,
        )
        compose.setContent { LyrifyTheme { CampRecapScreen(recap, listOf(wren, auk), library, setOf(here.ref), onClose = {}, onSave = { _, _ -> }, onInsights = {}) } }
        compose.onNodeWithText("You rocked it with Wren and Auk 🤘").assertExists()
        compose.onNodeWithText("4 reactions").assertExists()
        compose.onNodeWithText("in your Favourites").assertExists()
        compose.onNodeWithText("Wren to You").assertExists()
        compose.onNodeWithText("this solo is yours").assertExists()
        compose.onNodeWithText("Loudest cheers 🤘").assertExists()
        compose.onNodeWithText("You passed the mic to Auk 🎤").assertExists()
        compose.onNodeWithText("2 grand entrances · 1 drink break 🍺").assertExists()
        compose.onNodeWithText("Relive it in Insights").assertExists()
    }

    @Test
    fun saveCampSongsGivesTheSongsThisPhoneHoldsOnceAndCountsTheRest() {
        val replayed = quiet.copy(songs = quiet.songs + RecapSong("h-lantern", lantern, T0 + 380_000, 200_000))
        var saved: Pair<List<Song>, Int>? = null
        compose.setContent { LyrifyTheme { CampRecapScreen(replayed, listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { songs, missing -> saved = songs to missing }, onInsights = null) } }
        compose.onNodeWithText("Save the setlist 🎸").performScrollTo().performClick()
        assertEquals(listOf(here) to 1, saved)
        assertEquals(listOf(here) to 1, recapSongsHere(replayed, library))
    }

    @Test
    fun aJoinedCampIsTitledByItsHostWhileTheyAreAFriend() {
        compose.setContent { LyrifyTheme { CampRecapScreen(quiet.copy(host = auk.id), listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null) } }
        compose.onNodeWithText("Auk headlined 🎸").assertExists()
    }

    @Test
    fun anInsightsRecapRowNeverShowsALengthBelowNothing() {
        // The clock set back during the Camp: it ended before it started.
        val back = quiet.copy(endedAt = T0 - 600_000)
        val camp = CampCard(0, 1, 0, 2, emptyList(), 0, emptyList(), 0, emptyList(), recaps = listOf(back), names = mapOf(wren.id to wren, auk.id to auk))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampTogether(camp, Settings(), onSong = {}) } }
        }
        compose.onNodeWithText(" · 2 songs", substring = true).assertExists()
        compose.onNodeWithText(" min", substring = true).assertDoesNotExist()
    }

    @Test
    fun aCampLeftAndRejoinedHoursLaterShowsTheTimeYouWereInItNotTheWholeSpan() {
        // 8:00 to 8:10, then 20:00 to 20:10.
        val rejoined = quiet.copy(endedAt = T0 + 12 * HOUR + 600_000, inMs = 1_200_000)
        compose.setContent { LyrifyTheme { CampRecapScreen(rejoined, listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null) } }
        compose.onNodeWithText("20min").assertExists()
        compose.onNodeWithText("12h10min").assertDoesNotExist()
    }

    @Test
    fun anInsightsRecapRowShowsTheTimeYouWereInTheCamp() {
        val rejoined = quiet.copy(endedAt = T0 + 12 * HOUR + 600_000, inMs = 1_200_000)
        val camp = CampCard(0, 1, 0, 2, emptyList(), 0, emptyList(), 0, emptyList(), recaps = listOf(rejoined), names = mapOf(wren.id to wren, auk.id to auk))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampTogether(camp, Settings(), onSong = {}) } }
        }
        compose.onNodeWithText(" · 20 min · 2 songs", substring = true).assertExists()
    }

    /** A Camp from a 4.4 file, folded after the upgrade: 8:00 to 20:00 with Wren, no time in it kept. */
    private val upgraded = CampRecap("c-old", T0, T0 + 12 * HOUR, hosted = false, togetherMs = 600_000, friends = mapOf(wren.id to 600_000L))

    @Test
    fun aRecapFromBeforeTheTimeInItWasKeptHidesItsLengthNeverZeroNorTheWholeSpan() {
        compose.setContent { LyrifyTheme { CampRecapScreen(upgraded, listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null) } }
        compose.onNodeWithText("Jamming with Wren 🤘").assertExists()
        for (length in listOf("0min", "12h0min", "10min")) compose.onNodeWithText(length).assertDoesNotExist()
    }

    @Test
    fun aRecapWithNoTimeInItHidesItsLength() {
        compose.setContent { LyrifyTheme { CampRecapScreen(quiet.copy(inMs = 0), listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null) } }
        compose.onNodeWithText("Jamming with Wren and Auk 🤘").assertExists()
        for (length in listOf("0min", "10min")) compose.onNodeWithText(length).assertDoesNotExist()
    }

    @Test
    fun aRecapUnderHalfAMinuteShowsUnderAMinuteNotZero() {
        compose.setContent { LyrifyTheme { CampRecapScreen(quiet.copy(inMs = 20_000), listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null) } }
        compose.onNodeWithText("<1 min").assertExists()
        compose.onNodeWithText("0min").assertDoesNotExist()
    }

    @Test
    fun anInsightsRecapRowWithNoTimeInItShowsItsDayAndSongsOnly() {
        val camp = CampCard(0, 2, 0, 2, emptyList(), 0, emptyList(), 0, emptyList(), recaps = listOf(quiet.copy(inMs = 0), upgraded), names = mapOf(wren.id to wren, auk.id to auk))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampTogether(camp, Settings(), onSong = {}) } }
        }
        compose.onAllNodesWithText(" · 2 songs", substring = true).assertCountEquals(1)
        compose.onAllNodesWithText(" · 0 songs", substring = true).assertCountEquals(1)
        compose.onNodeWithText(" min", substring = true).assertDoesNotExist()
    }

    /** 51 Camps, newest first as Insights gives them, the oldest one Auk's. */
    private val many = List(51) { i -> quiet.copy(campId = "c-$i", startedAt = T0 - i * HOUR, endedAt = T0 - i * HOUR + 600_000, host = if (i == 50) auk.id else null) }

    @Test
    fun theCardShowsTheLatestFiftyRecapsAndViewAllOpensThemAll() {
        val camp = CampCard(0, 51, 0, 2, emptyList(), 0, emptyList(), 0, emptyList(), recaps = many, names = mapOf(wren.id to wren, auk.id to auk))
        val nav = Navigator(NavState.start(DockTab.INSIGHTS))
        compose.setContent {
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampTogether(camp, Settings(), onSong = {}) } }
        }
        compose.onAllNodesWithText("Jamming with Wren and Auk 🤘").assertCountEquals(50)
        compose.onNodeWithText("Auk headlined 🎸").assertDoesNotExist()
        compose.onNodeWithText("View all").performClick()
        assertEquals(Page.CampRecaps, nav.state.pages.last())
    }

    @Test
    fun aPeriodWithFiftyRecapsOrFewerHasNoViewAll() {
        val camp = CampCard(0, 50, 0, 2, emptyList(), 0, emptyList(), 0, emptyList(), recaps = many.take(50), names = mapOf(wren.id to wren, auk.id to auk))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.INSIGHTS)) }
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampTogether(camp, Settings(), onSong = {}) } }
        }
        compose.onAllNodesWithText("Jamming with Wren and Auk 🤘").assertCountEquals(50)
        compose.onNodeWithText("View all").assertDoesNotExist()
    }

    @Test
    fun viewAllListsEveryRecapAndDrawsOnlyTheRowsOnScreen() {
        val camp = CampCard(0, 51, 0, 2, emptyList(), 0, emptyList(), 0, emptyList(), recaps = many, names = mapOf(wren.id to wren, auk.id to auk))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.INSIGHTS)) }
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampRecapsPage(fakeInsightsPage().let { it.copy(cards = it.cards.copy(camp = camp)) }, "All time", onBack = {}) } }
        }
        compose.onNodeWithText("Past shows 🎸").assertExists()
        // A lazy list: the oldest is not drawn until it is scrolled to.
        compose.onNodeWithText("Auk headlined 🎸").assertDoesNotExist()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Auk headlined 🎸"))
        compose.onNodeWithText("Auk headlined 🎸").assertExists()
    }

    @Test
    fun viewAllOfAPeriodWithNoRecapLeftSaysSo() {
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.INSIGHTS)) }
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampRecapsPage(fakeInsightsPage().let { it.copy(cards = it.cards.copy(camp = null)) }, "This month", onBack = {}) } }
        }
        compose.onNodeWithText("Past shows 🎸").assertExists()
        compose.onNodeWithText("Nothing yet").assertExists()
    }

    @Test
    fun aRecapRowInInsightsOpensItsRecapWithoutSeeInInsights() {
        val camp = CampCard(0, 1, 0, 2, emptyList(), 0, emptyList(), 0, emptyList(), recaps = listOf(quiet), names = mapOf(wren.id to wren, auk.id to auk))
        val nav = Navigator(NavState.start(DockTab.INSIGHTS))
        compose.setContent {
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampTogether(camp, Settings(), onSong = {}) } }
        }
        compose.onNodeWithText("Jamming with Wren and Auk 🤘").performClick()
        compose.runOnIdle { assertEquals(listOf<FullScreen>(FullScreen.CampRecap("c-1", fromInsights = true)), nav.state.views) }
    }

    @Test
    fun aRecapRowInViewAllOpensItsRecapToo() {
        val camp = CampCard(0, 1, 0, 2, emptyList(), 0, emptyList(), 0, emptyList(), recaps = listOf(quiet), names = mapOf(wren.id to wren, auk.id to auk))
        val nav = Navigator(NavState.start(DockTab.INSIGHTS).open(Page.CampRecaps))
        compose.setContent {
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampRecapsPage(fakeInsightsPage().let { it.copy(cards = it.cards.copy(camp = camp)) }, "All time", onBack = {}) } }
        }
        compose.onNodeWithText("Jamming with Wren and Auk 🤘").performClick()
        compose.runOnIdle { assertEquals(listOf<FullScreen>(FullScreen.CampRecap("c-1", fromInsights = true)), nav.state.views) }
    }

    @Test
    fun theRouteShowsTheCampsRecapFromItsLogWithSeeInInsightsAndCloseClosesIt() {
        val now = System.currentTimeMillis()
        val log = HuddleGraph.campLog(compose.activity)
        assertTrue(runBlocking { log.keepCamp(CampVisit("camp-route", now - 600_000, hosted = false, endedAt = now, lastSeen = now)) })
        assertTrue(runBlocking { log.keepCampSong(KeptCampSong("camp-route", now - 500_000, "h-lantern", lantern)) })
        val view = FullScreen.CampRecap("camp-route")
        val nav = Navigator(NavState.start(DockTab.TOOLS).open(Page.Huddle()).show(view))
        compose.setContent { Route(nav, view) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(LOCK).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Relive it in Insights").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(Page.CampRecaps, nav.state.pages.last()) }
        compose.runOnIdle { nav.back() }
        compose.onNodeWithContentDescription("Close").performClick()
        compose.runOnIdle { assertEquals(emptyList<FullScreen>(), nav.state.views) }
    }

    @Test
    fun theRouteFromInsightsHasNoSeeInInsights() {
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(compose.activity).keepCamp(CampVisit("camp-insights", now - 600_000, hosted = false, endedAt = now, lastSeen = now)) })
        val view = FullScreen.CampRecap("camp-insights", fromInsights = true)
        val nav = Navigator(NavState.start(DockTab.INSIGHTS).show(view))
        compose.setContent { Route(nav, view) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(LOCK).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Relive it in Insights").assertDoesNotExist()
    }

    @Test
    fun theRouteOfACampWithNoRecapShowsNothingAndCloses() {
        val view = FullScreen.CampRecap("camp-none")
        val nav = Navigator(NavState.start(DockTab.TOOLS).show(view))
        compose.setContent { Route(nav, view) }
        compose.waitUntil(10_000) { nav.state.views.isEmpty() }
        compose.onNodeWithText(LOCK).assertDoesNotExist()
    }

    // Insights' own cards and bar (the rest of Insights is pure logic, InsightsViewTest and ListeningScreenTest)

    @Test
    @OptIn(ExperimentalCoilApi::class)
    fun booksAndPodcastsShowTheBooksFirstPartsCoverAndTheEpisodesCover() {
        val parts = (1..2).map { song("Audiobooks/Folder Book/$it.mp3", album = "Folder Book", durationMs = 600_000) }
        val episode = song("Podcasts/Made-up Show/Episode 3.mp3", isPodcast = true)
        val drawn = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalInspectionMode provides true, LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { _, request -> drawn += (request.data as SongArt).path; AsyncImagePainter.State.Empty }) {
                LyrifyTheme { BooksAndPodcasts(SpokenCard(3_600_000, 1_800_000, 0, 0, 0, book = Library.of(parts, Settings()).books.single(), podcast = episode)) }
            }
        }
        compose.waitForIdle()
        assertEquals(listOf(parts[0].path, episode.path), drawn.distinct())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w411dp-h400dp-xxhdpi")
    fun atTheLargestTextThePeriodNamesTheRingsMiddleAndAStorySlideShrinkToFitNoneCut() {
        val page = fakeInsightsPage()
        val periods = listOf(R.string.stats_week, R.string.stats_month, R.string.stats_year, R.string.stats_all_time).map { compose.activity.getString(it) }
        var slide by mutableStateOf(false)
        compose.setContent {
            LyrifyTheme {
                // Still, so the slide's stars do not twinkle on and on.
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f), LocalReducedMotion provides true) {
                    if (slide) {
                        Slide(StorySlide.HOUR, page, Settings(), remember { StoryState(listOf(StorySlide.HOUR)) })
                    } else {
                        Column(Modifier.padding(horizontal = ScreenPadding)) {
                            LyrifySegmented(periods, 1, {}, ink = true)
                            MilestonesAndBadges(page.cards.milestones!!, page.period)
                        }
                    }
                }
            }
        }
        val cut = mutableListOf<String>()
        for (name in periods) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            if (layouts.single().isLineEllipsized(0)) cut += "$name cut short"
        }
        // The ring's words fit across its hole, whose edge is where its gold starts at the top.
        val ring = compose.onNode(hasContentDescription("Next milestone", substring = true)).captureToImage().asAndroidBitmap()
        val hole = ring.height / 2 - (ring.height / 2 downTo 0).first { near(ring.getPixel(ring.width / 2, it), HuddleGold) }
        val wide = (0 until ring.width).filter { x -> abs(x - ring.width / 2) >= hole && (0 until ring.height).any { y -> near(ring.getPixel(x, y), LightColors.onSurface) || near(ring.getPixel(x, y), LightColors.onSurfaceVariant) } }
        if (wide.isNotEmpty()) cut += "the ring's words reach ${wide.size} px columns past its ${hole} px hole"
        slide = true
        compose.waitForIdle()
        val height = compose.onRoot().fetchSemanticsNode().size.height
        val words = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) or SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("the slide's dial and words, ${words.size}", words.size >= 3)
        words.filter { it.boundsInRoot.top < 0f || it.boundsInRoot.bottom > height }.forEach { cut += "${it.config.getOrNull(SemanticsProperties.Text) ?: it.config.getOrNull(SemanticsProperties.ContentDescription)} at ${it.boundsInRoot}, off the ${height} px screen" }
        // Laid out within the screen's height instead of shrunk whole, its last lines would get too little room and be cut.
        words.filter { node -> node.size.height == 0 || node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { read -> mutableListOf<TextLayoutResult>().also { read(it) }.singleOrNull()?.didOverflowHeight } == true }
            .forEach { cut += "${it.config.getOrNull(SemanticsProperties.Text) ?: it.config.getOrNull(SemanticsProperties.ContentDescription)} cut to ${it.size.height} px" }
        assertEquals(emptyList<String>(), cut)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w411dp-h1200dp-xxhdpi")
    fun atTheLargestTextTheTopsDonutsAndTheClocksMiddlesShrinkToFitAndTheClocksPartsOfTheDayAreThePagesOwn() {
        val page = fakeInsightsPage()
        val activity = compose.activity
        var shown by mutableStateOf(0)
        // A 12-hour clock: its "9 pm" is a wider middle than "21".
        val clock = SystemSettings.System.getString(activity.contentResolver, SystemSettings.System.TIME_12_24)
        SystemSettings.System.putString(activity.contentResolver, SystemSettings.System.TIME_12_24, "12")
        try {
            compose.setContent {
                LyrifyTheme {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                        Column(Modifier.padding(horizontal = ScreenPadding)) {
                            val colors = MaterialTheme.colorScheme
                            when (shown) {
                                0 -> DayOnARecord(page.cards.clock!!)
                                // The card's clock, as small as its "9 pm" outgrows the hole: at 236 dp no English hour does.
                                1 -> page.cards.clock!!.let { Dial(it.hours, it.peak, colors.surface, colors.outlineVariant, LightInsights.series[0], LightBrandColors.highlight, colors.onSurfaceVariant, colors.onSurface, Modifier.size(120.dp)) }
                                else -> HowYouListen(page.cards.how!!, Settings()) {}
                            }
                        }
                    }
                }
            }
            val cut = mutableListOf<String>()
            // Morning 150, afternoon 120, evening 180 and night 138 minutes of the page's 588.
            listOf(R.string.insights_morning to "26%", R.string.insights_afternoon to "20%", R.string.insights_evening to "31%", R.string.insights_night to "23%").forEach { (part, share) ->
                if (compose.onAllNodes(hasText(activity.getString(part)) and hasText(share)).fetchSemanticsNodes().isEmpty()) cut += "${activity.getString(part)} is not $share"
            }
            shown = 1
            compose.waitForIdle()
            // The clock's middle, the hour heard most in the words' ink, stays inside the ring its hours' lines start on.
            val dial = compose.onNode(hasContentDescription("Listening by hour of the day", substring = true)).captureToImage().asAndroidBitmap()
            val ring = dial.width / 4
            val wide = (0 until dial.width).filter { x -> abs(x - dial.width / 2) >= ring && (0 until dial.height).any { y -> near(dial.getPixel(x, y), LightColors.onSurface) } }
            if (wide.isNotEmpty()) cut += "the clock's middle reaches ${wide.size} px columns past its $ring px ring"
            shown = 2
            compose.waitForIdle()
            // The donut, 128 dp, 16 dp before its legend and in the middle of its height; its hole 40 dp across from the middle.
            val px = activity.resources.displayMetrics.density
            val first = compose.onNode(hasText(activity.getString(R.string.insights_end_finished))).fetchSemanticsNode().boundsInRoot
            val last = compose.onNode(hasText(activity.getString(R.string.insights_end_early))).fetchSemanticsNode().boundsInRoot
            val x0 = (first.left - (16 + 64) * px).toInt()
            val y0 = ((first.top + last.bottom) / 2).toInt()
            val half = (64 * px).toInt()
            val hole = (40 * px).toInt()
            val shot = compose.onRoot().captureToImage().asAndroidBitmap()
            val spill = (x0 - half until x0 + half).filter { x -> abs(x - x0) >= hole && (y0 - half until y0 + half).any { y -> near(shot.getPixel(x, y), LightColors.onSurface) || near(shot.getPixel(x, y), LightColors.onSurfaceVariant) } }
            if (spill.isNotEmpty()) cut += "the donut's words reach ${spill.size} px columns past its ${hole} px hole"
            assertEquals(emptyList<String>(), cut)
        } finally {
            SystemSettings.System.putString(activity.contentResolver, SystemSettings.System.TIME_12_24, clock)
        }
    }

    /** Sense audit M-10c: the ring button beside the menu plays the story, so the menu does not offer it again. */
    @Test
    fun insightsBarPlaysYourStoryFromItsRingButtonAndItsMenuDoesNotOfferItAgain() {
        val nav = Navigator(NavState.start(DockTab.INSIGHTS))
        compose.setContent {
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }, LocalLedger provides remember { mutableStateOf(LedgerState()) }) {
                LyrifyTheme { ListeningPage(Page.Listening, root = true) }
            }
        }
        val story = compose.activity.getString(R.string.insights_story_play_yours)
        compose.onNodeWithContentDescription(story).performClick()
        compose.runOnIdle { assertTrue("${nav.state.views}", nav.state.views.singleOrNull() is FullScreen.Story) }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.menu_more)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.insights_leave_out)).assertExists()
        compose.onAllNodesWithText(story).assertCountEquals(0)
    }

    @Test
    fun insightsDrawOnlyTheCardsThePageHasSoNoEmptyStateBesideYourTime() {
        withLibrary(listOf(here)) {
            val play = LoggedPlay(here.ref, System.currentTimeMillis() - 600_000, 200_000, counted = true)
            runBlocking { assertTrue(StatsGraph.log(compose.activity).put(play)) }
            try {
                compose.setContent {
                    CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.INSIGHTS)) }, LocalToasts provides remember { ToastState() }, LocalLedger provides remember { mutableStateOf(LedgerState()) }) {
                        LyrifyTheme { CompositionLocalProvider(LocalReducedMotion provides true) { ListeningPage(Page.Listening, root = true) } }
                    }
                }
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(TIME, substring = true)).fetchSemanticsNodes().isNotEmpty() }
                compose.onAllNodesWithText(compose.activity.getString(R.string.stats_empty_text)).assertCountEquals(0)
            } finally {
                runBlocking { StatsGraph.log(compose.activity).removeAll(listOf(play)) }
            }
        }
    }

    @Test
    fun insightsCardsComeInLowerAndRiseIntoPlace() {
        withLibrary(listOf(here)) {
            val play = LoggedPlay(here.ref, System.currentTimeMillis() - 600_000, 200_000, counted = true)
            runBlocking { assertTrue(StatsGraph.log(compose.activity).put(play)) }
            try {
                compose.mainClock.autoAdvance = false
                compose.setContent {
                    CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.INSIGHTS)) }, LocalToasts provides remember { ToastState() }, LocalLedger provides remember { mutableStateOf(LedgerState()) }) {
                        LyrifyTheme { ListeningPage(Page.Listening, root = true) }
                    }
                }
                repeat(500) {
                    if (compose.onAllNodes(hasText(TIME, substring = true)).fetchSemanticsNodes().isEmpty()) {
                        compose.mainClock.advanceTimeByFrame()
                        // The page's plays are read from plays.db off the main thread, in real time.
                        Thread.sleep(10)
                    }
                }
                val coming = compose.onNode(hasText(TIME, substring = true)).fetchSemanticsNode().boundsInRoot.top
                compose.mainClock.advanceTimeBy(1_000)
                val come = compose.onNode(hasText(TIME, substring = true)).fetchSemanticsNode().boundsInRoot.top
                // 26 dp lower as it comes in.
                assertTrue("$coming then $come", coming - come >= 20 * compose.activity.resources.displayMetrics.density)
            } finally {
                runBlocking { StatsGraph.log(compose.activity).removeAll(listOf(play)) }
            }
        }
    }

    // The app's graphs, built by hand once per process: what Insights and Suggestions read through them

    @Test
    fun theAppsInsightsReadAgainEachPlayAndBookPlayWrittenNameTheirPlaylistsAndLeaveOutTheSongsSettingsSay() {
        val activity = compose.activity
        val now = System.currentTimeMillis()
        val songs = (1..2).map { song("Music/Made-up Band/0$it Made-up Song $it.mp3", artist = "Made-up Band") }
        val part = song("Audiobooks/Made-up Book/1.mp3", album = "Made-up Book", durationMs = 600_000)
        val settings = Lyrify.settings(activity)
        val before = runBlocking { settings.settings.first() }.library
        val store = LibraryGraph.playlists(activity)
        // Huddle's history keeps its tables in plays.db through the play log's own helper.
        assertSame(StatsGraph.db(activity), StatsGraph.db(activity))
        withLibrary(songs + part) {
            val lists = runBlocking { listOf("Made-up Walks", "Made-up Gym").map { checkNotNull(store.create(it)) } }
            // Six plays from the first playlist and four from the second: Top playlists shows from 10 plays of 2.
            val plays = List(10) {
                LoggedPlay(songs[it % 2].ref, now - (it + 1) * 600_000L, 200_000, counted = true, start = PlayStart(StartedBy.AUTO, SourceKind.PLAYLIST, false, null, OutputKind.SPEAKER, lists[if (it < 6) 0 else 1].id))
            }
            val book = LoggedPlay(part.ref, now - 12 * 600_000L, 900_000, counted = false, clockMs = 600_000)
            val stats = StatsGraph.stats(activity)
            fun page() = runBlocking { stats.page(ListeningPeriod.ALL_TIME, System.currentTimeMillis(), phoneCalendar()) }
            val first = page()
            try {
                plays.forEach { runBlocking { assertTrue(StatsGraph.log(activity).put(it)) } }
                val played = page()
                runBlocking { assertTrue(StatsGraph.bookLog(activity).put(book)) }
                val read = page()
                runBlocking { assertTrue(settings.update { it.copy(library = it.library.copy(leftOutOfInsights = listOf(songs[0].ref))) }) }
                val left = page()
                assertEquals("plays written", 10, (played.cards.time?.totals?.plays ?: 0) - (first.cards.time?.totals?.plays ?: 0))
                assertEquals(listOf("Made-up Walks" to 6, "Made-up Gym" to 4), played.cards.playlists?.rows?.map { it.item.name to it.plays })
                assertEquals("the book's play", 600_000L, read.cards.spoken?.booksMs?.minus(played.cards.spoken?.booksMs ?: 0))
                assertEquals("a song left out", 5, (read.cards.time?.totals?.plays ?: 0) - (left.cards.time?.totals?.plays ?: 0))
            } finally {
                runBlocking {
                    StatsGraph.log(activity).removeAll(plays)
                    StatsGraph.bookLog(activity).removeAll(listOf(book))
                    lists.forEach { store.delete(it.id) }
                    settings.update { it.copy(library = before) }
                }
            }
        }
    }

    @Test
    fun theAppsSuggestionsReadTheInteractionLogTheSimilarArtistsFoundAndFriendsPlays() {
        val activity = compose.activity
        val now = System.currentTimeMillis()
        val opened = song("Music/Made-up Band/Made-up Opened.mp3", artist = "Made-up Band")
        val shared = song("Music/Made-up Duo/Made-up Shared.mp3", artist = "Made-up Duo")
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleStorage
        val friends = runBlocking { storage.state.first() }
        val kit = Friend("f-made-up-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.LYRICS_LEVEL)
        val cache = SimilarGraph.cache(activity)
        val similar = runBlocking { cache.memory() }
        // Made once per process over the library of its time: made again over this one, put back after.
        val graph = SuggestionsGraph::class.java.getDeclaredField("suggestions").apply { isAccessible = true }
        val kept = graph.get(SuggestionsGraph)
        withLibrary(listOf(opened, shared)) {
            try {
                StatsGraph.interactions(activity).lyrics(opened.path)
                compose.waitUntil(10_000) { runBlocking { StatsGraph.interactions(activity).since(now) }.any { it.song?.path == opened.path } }
                runBlocking {
                    assertTrue(storage.change { it.copy(friends = it.friends + kit) })
                    assertTrue((HuddleGraph.campLog(activity) as HuddleLog).keep(plays = listOf(FriendPlay(kit.id, now - 60_000, CardSong(shared.title, shared.artist, null, shared.durationMs))), playsFrom = 0))
                    cache.update { it.copy(artists = it.artists + (Names.key("Made-up Band") to ArtistSimilar("Made-up Band", Match.FOUND, "mb-band", listOf(Neighbour("mb-duo", "Made-up Duo", 80)), at = now))) }
                }
                graph.set(SuggestionsGraph, null)
                val taste = checkNotNull(runBlocking { SuggestionsGraph.suggestions(activity).taste() })
                assertTrue("the lyrics opened", taste.score(opened.path) > 0)
                assertEquals(setOf(shared.path), taste.friends.keys)
                assertEquals(listOf("Made-up Duo"), taste.similar["Made-up Band"]?.map { it.name })
            } finally {
                graph.set(SuggestionsGraph, kept)
                runBlocking {
                    storage.change { friends }
                    cache.update { similar }
                    (HuddleGraph.campLog(activity) as HuddleLog).forget(kit.id)
                    // The log has no way to take an interaction out: its row goes from plays.db by its key.
                    val noted = StatsGraph.interactions(activity).interactions(now).filter { it.kind == InteractionKind.LYRICS && it.target?.key == opened.path }
                    noted.forEach { StatsGraph.db(activity).writableDatabase.execSQL("DELETE FROM interactions WHERE at = ? AND kind = ?", PlaysSchema.noteArgs(it).take(2).toTypedArray()) }
                }
            }
        }
    }

    /** [work] over the app's library made of [songs], with the play stats, made once per process over the library of its time, made again over it. */
    private fun withLibrary(songs: List<Song>, work: () -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val library = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(SongsRead.Songs(songs)), flowOf(Settings()), scope))
        val stats = StatsGraph::class.java.getDeclaredField("stats").apply { isAccessible = true }
        val kept = stats.get(StatsGraph)
        stats.set(StatsGraph, null)
        try {
            compose.waitUntil(10_000) { LibraryGraph.repository(compose.activity).state.value is LibraryState.Ready }
            work()
        } finally {
            stats.set(StatsGraph, kept)
            LibraryGraph.putRepository(library)
            scope.cancel()
        }
    }

    /** Whether [pixel] is [color], give or take its edges' blend. */
    private fun near(pixel: Int, color: Color) = Color(pixel).let { abs(it.red - color.red) + abs(it.green - color.green) + abs(it.blue - color.blue) < 0.2f }

    /** [view] as the shell draws it, over [nav]. */
    @Composable
    private fun Route(nav: Navigator, view: FullScreen.CampRecap) {
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }, LocalLedger provides remember { mutableStateOf(LedgerState()) }) {
            LyrifyTheme { CampRecapView(view) }
        }
    }

    private companion object {
        const val T0 = 1_764_000_000_000L
        const val HOUR = 3_600_000L
        const val LOCK = "Everything else from this Camp is deleted. Only this recap is kept. It stays on your phone."
        const val TIME = "LISTENING TIME"
    }
}

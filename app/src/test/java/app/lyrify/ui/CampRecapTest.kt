package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.lyrify.huddle.CampRecap
import app.lyrify.data.LedgerState
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.KeptCampSong
import app.lyrify.huddle.Messages
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.Invites
import app.lyrify.huddle.RecapDedication
import app.lyrify.huddle.RecapSong
import app.lyrify.huddle.clip
import app.lyrify.huddle.fullCamp
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.PlayerUiPort
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.stats.CampCard
import app.lyrify.stats.FriendName
import app.lyrify.stats.Top
import app.lyrify.stats.WordCount
import app.lyrify.stats.fakeInsightsPage
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.toKotlinLocalDate
import org.junit.Assert.assertEquals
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
    fun theRecapSaysTheDayTheCampStartedOnThePhonesClock() {
        compose.setContent { LyrifyTheme { CampRecapScreen(quiet, listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null) } }
        val day = Instant.ofEpochMilli(T0).atZone(ZoneId.systemDefault()).toLocalDate().toKotlinLocalDate()
        compose.onNodeWithText("${dayText(day, weekday = true)} · ", substring = true).assertExists()
    }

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

    @Test
    fun aCampAtEveryLimitOfABackupOpensItsRecap() {
        compose.setContent { LyrifyTheme { CampRecapScreen(fullCamp("c-full"), listOf(wren, auk), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = {}) } }
        compose.onNodeWithText("${dayText(LAST_DAY, weekday = true)} · ", substring = true).assertExists()
        compose.onNodeWithText("8,784h0min").assertExists()
        compose.onNodeWithText("101,002 in the crowd").assertExists()
        compose.onAllNodesWithText("Wren to You").assertCountEquals(CampRecap.LIST_MAX)
        compose.onNodeWithText("100,000 grand entrances", substring = true).assertExists()
        compose.onNodeWithText("Relive it in Insights").performScrollTo().assertExists()
    }

    @Test(timeout = 120_000)
    fun aCampWithNothingButLineBreaksOpensItsRecap() = lineBreaks(Density(3.5f, fontScale = 1.3f))

    @Test(timeout = 120_000)
    fun aCampWithNothingButLineBreaksOpensItsRecapOnTheSharpestScreenWithTheLargestText() = lineBreaks(Density(4f, fontScale = 2f))

    private fun lineBreaks(density: Density) {
        val title = CardSong("\n".repeat(Messages.TEXT_MAX), "\n".repeat(Messages.TEXT_MAX), null, 1)
        val tall = FriendName("f-tall", "\n".repeat(1_000), true)
        val recap = quiet.copy(
            hosted = true, host = tall.id, friends = mapOf(tall.id to 1L), newHost = tall.id, loved = mapOf("h" to 1), sent = mapOf("\n".repeat(Messages.TEXT_MAX) to 1),
            songs = listOf(RecapSong("h", title, T0, 1)),
            dedications = List(CampRecap.LIST_MAX) { RecapDedication(tall.id, tall.id, "h", "\n".repeat(Messages.CAMP_NOTE_MAX)) },
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides density) {
                LyrifyTheme { CampRecapScreen(recap, listOf(wren, auk, tall), library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = {}) }
            }
        }
        compose.onAllNodesWithText("${tall.name} to ${tall.name}").assertCountEquals(CampRecap.LIST_MAX)
        fun lines(text: String) = compose.onAllNodesWithText(text, useUnmergedTree = true).let { all -> List(all.fetchSemanticsNodes().size) { layoutOf(all[it]).lineCount } }
        val row = CampRecap.LIST_MAX
        assertEquals("the most loved song's title and artist, the dedications' titles and the reaction", listOf(100, 100) + List(row) { 50 } + 1, lines(title.title))
        assertEquals(List(row) { 20 }, lines("${tall.name} to ${tall.name}"))
        assertEquals(List(row) { 15 }, lines(recap.dedications.first().note!!))
        assertEquals(listOf(200), lines("You rocked it with ${tall.name} 🤘"))
        assertEquals(listOf(200), lines("Showed up: ${nameList(listOf("You", tall.name))} 🤘"))
        assertEquals(listOf(100), lines("You passed the mic to ${tall.name} 🎤"))
        compose.onNodeWithText("Relive it in Insights").performScrollTo().assertExists()
    }

    @Test(timeout = 120_000)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w320dp-h640dp-xhdpi", fontScale = 2f)
    fun nothingKjbWritesIsCutInARecapOnASmallPhoneWithTheLargestText() {
        // As wide as letters get, in words of every length: each length wastes another part of a line.
        fun words(letter: String, n: Int, max: Int) = checkNotNull(clip((letter.repeat(n) + " ").repeat(max), max))
        var shown by mutableStateOf("W" to 1)
        fun title() = words(shown.first, shown.second, Messages.TEXT_MAX)
        compose.setContent {
            val friends = List(Messages.CAMP_MEMBERS_MAX) { FriendName("f-$it", words(shown.first, shown.second, Invites.NAME_MAX) + " 2", false) }
            val recap = quiet.copy(
                hosted = true, host = "f-0", newHost = "f-0", friends = friends.associate { it.id to 1L }, loved = mapOf("h" to 1), sent = mapOf("❤️" to 1),
                songs = listOf(RecapSong("h", CardSong(title(), title(), null, 200_000), T0, 1)),
                dedications = listOf(RecapDedication("f-0", "f-1", "h", words(shown.first, shown.second, Messages.CAMP_NOTE_MAX))),
            )
            // With its cover, which leaves the most loved song less room.
            val library = Library.of(listOf(song("Music/a.mp3", title = title(), artist = title())), Settings())
            LyrifyTheme { CampRecapScreen(recap, friends, library, emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null) }
        }
        for (letter in listOf("W", "語", "🤘")) for (n in 1..20) {
            shown = letter to n
            val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            val layouts = List(texts.fetchSemanticsNodes().size) { layoutOf(texts[it]) }
            assertEquals("its title twice, its artist", 3, layouts.count { it.layoutInput.text.text == title() })
            assertEquals("$letter $n", emptyList<String>(), layouts.filter { it.multiParagraph.didExceedMaxLines }.map { it.layoutInput.text.text })
        }
    }

    private fun layoutOf(text: SemanticsNodeInteraction): TextLayoutResult =
        mutableListOf<TextLayoutResult>().also { text.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()

    @Test
    fun aCampAtEveryLimitOfABackupHasItsRowInInsights() {
        val camp = CampCard(1, 0, CampRecap.MS_MAX, 1, listOf(Top(wren, 1, CampRecap.MS_MAX, null)), CampRecap.COUNT_MAX, fullCamp("c-full").sent.map { WordCount(it.key, it.value) }.take(5), CampRecap.COUNT_MAX, emptyList(), recaps = listOf(fullCamp("c-full")), names = mapOf(wren.id to wren))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme { CampTogether(camp, Settings(), onSong = {}) } }
        }
        compose.onNodeWithText("${dayText(LAST_DAY)} · ", substring = true).assertExists()
        compose.onNodeWithText("1,000 songs", substring = true).assertExists()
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

    @Test
    fun theRouteReadsItsRecapAndSavesTheSetlistThroughTheGraph() {
        val saved = mutableListOf<Pair<List<SongRef>, String>>()
        val view = FullScreen.CampRecap("camp-graph")
        val nav = Navigator(NavState.start(DockTab.TOOLS).show(view))
        compose.setContent {
            Route(nav, view) { app ->
                object : UiGraph by app {
                    override val campLog = object : CampLog by app.campLog {
                        override suspend fun recapOf(campId: String): CampRecap? = quiet.copy(campId = campId).takeIf { campId == view.campId }
                    }
                    override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(this@CampRecapTest.library))
                    override val player = object : PlayerUiPort by app.player {
                        override fun saveAsPlaylist(songs: List<SongRef>, name: String, done: (String?) -> Unit) {
                            saved += songs to name
                            done(name)
                        }
                    }
                }
            }
        }
        runCatching { compose.waitUntil(5_000) { compose.onAllNodesWithText(LOCK).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(LOCK).assertExists()
        compose.onNodeWithText("Save the setlist 🎸").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(here.ref)), saved.map { it.first }) }
        assertTrue(saved.single().second, saved.single().second.startsWith("Camp, "))
    }

    /** [view] as the shell draws it, over [nav], on the app's graph as [graph] changes it. */
    @Composable
    private fun Route(nav: Navigator, view: FullScreen.CampRecap, graph: (UiGraph) -> UiGraph = { it }) {
        val toasts = remember { ToastState() }
        val app = rememberAndroidUiGraph(toasts)
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides toasts, LocalLedger provides remember { mutableStateOf(LedgerState()) }, LocalUiGraph provides remember(app) { graph(app) }) {
            LyrifyTheme { CampRecapView(view) }
        }
    }

    private companion object {
        const val T0 = 1_764_000_000_000L

        /** The last day a Camp from a backup can say: [CampRecap.TIME_MAX], written out. */
        val LAST_DAY = Instant.ofEpochMilli(253_402_214_399_999).atZone(ZoneId.systemDefault()).toLocalDate().toKotlinLocalDate()
        const val HOUR = 3_600_000L
        const val LOCK = "Everything else from this Camp is deleted. Only this recap is kept. It stays on your phone."
    }
}

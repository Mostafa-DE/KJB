package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.lyrify.SecureRandom
import app.lyrify.audio.OutputKey
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Accepted
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HttpAnswer
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HttpRequest
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.huddle.HuddleJson
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Invite
import app.lyrify.huddle.Invites
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.SocketEvents
import app.lyrify.huddle.SocketLink
import app.lyrify.huddle.SocketPort
import app.lyrify.huddle.StepOut
import app.lyrify.library.FolderSource
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.TagsRead
import app.lyrify.player.PlayerExtras
import app.lyrify.player.QueueSource
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockStyle
import app.lyrify.settings.DockTab
import app.lyrify.settings.IosSettings
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.LibraryTabSetting
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.ThemeChoice
import app.lyrify.sinceBootNanos
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import okio.Path
import platform.Foundation.NSLock
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIViewController
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.posix.chmod
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.fail
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The iPhone's features, and its shell after onboarding: the bottom bar and its tabs, the pages their rows open, the songs
 * in KJB's folder, Add music, Huddle and the Camp (U2h-b).
 */
@OptIn(ExperimentalTestApi::class)
class IosShellTest {
    private val own = OwnSettings(library = true)
    private val offline = OfflineGraph()

    /** Library's pager also places the tabs beside the one shown, off the screen. A sheet still under the screen counts as on it: [untilInSight]. */
    private val onScreen = SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }

    @BeforeTest
    fun open() {
        // As MainViewController sets it at KJB's launch.
        coverPort = IosCovers
        own.start()
    }

    @AfterTest
    fun close() {
        openedInvite.value = null
        offline.close()
        own.close()
    }

    private fun kept() = if (FileSystem.SYSTEM.exists(own.file)) SettingsJson.decode(FileSystem.SYSTEM.read(own.file) { readUtf8() }) else null

    /** Onboarding's Welcome, once the settings are read, then Get started and Skip tour, till the shell's first page is there. */
    private fun ComposeUiTest.skipSetup() {
        waitFor(hasText("Get started"))
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        // Placed, so the page is there to tap.
        waitFor(hasContentDescription("Huddle", substring = true) and SemanticsMatcher("placed") { it.layoutInfo.isPlaced })
    }

    @Test
    fun theIPhonesGraphLeavesTheWordOfACopyToTheScreen() {
        // The simulator's test binary has no pasteboard server (PBErrorDomain 7), so what was copied is not read back here.
        // Changed on purpose (U2h-a): its share sheet needs the app's window, which a test binary has none of.
        assertFalse(IosUiGraph.copyText("Huddle", "https://kjb-huddle.up.railway.app/i/abc"))
    }

    @Test
    fun theIphoneHasHuddleAndNoneOfTheDroppedOrLaterFeatures() {
        // design.md section 7: AI 35, Downloads 45, Tones 41, Companion 36, Start when connected 19, Widgets 20, Lock screen
        // lyrics 17, Crossfade 14, Edit tags 39, Covers and tags 38, Updates 47, the trash 40; u-plan.md 8.1: Insights.
        // Changed on purpose (U2h-a): Huddle is on; its song picker (U4b) is not yet. Changed on purpose
        // (U2h-c): its photos are on. Changed on purpose (U3h): its player and its books are on. Changed on purpose (U4c):
        // Play on has Apple's picker.
        // Changed on purpose (U4c): a song's sheets and New playlist are on. Changed on purpose (U4e): Tools has its rows.
        // Changed on purpose (U2h-b): friends' song files are on, and with them a song to send. Changed on purpose (slice 6): its Camp is on.
        assertEquals(listOf("huddle", "photos", "camp", "sendSongs", "songFiles", "player", "songSheets", "books", "newPlaylists", "outputPicker", "tools"), Regex("""(\w+)=true""").findAll(IosUiGraph.features.toString()).map { it.groupValues[1] }.toList(), IosUiGraph.features.toString())
    }

    @Test
    fun yourHuddleProfileOffersAPhotoThroughTheIphonesGraph() = runComposeUiTest {
        // U2h-c: the profile sheet's photo row, there through the iPhone's graph. Not tapped: the picker asks UIKit's app for
        // its window, and a test binary has no app, only KJB does. What a tap opens is for a real iPhone (design.md, I6).
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                LyrifyTheme { ProfileSheet("Auk", null, onDismiss = {}, onSave = { _, _ -> }) }
            }
        }
        waitFor(hasText("Add a photo"))
    }

    @Test
    fun theIphoneTakesHuddleAndItsCampFromItsGraph() {
        // The process's graph as KJB's launch makes it, here over a folder of its own and offline, let go and deleted after.
        // Changed on purpose (U3h): it plays now, and its player is not asked for here, where UIKit has no app to give it.
        val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
        val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-process-${Random.nextLong().toULong()}"
        runBlocking { IosHuddleGraph.close() }
        try {
            val made = IosHuddleGraph.graph({ folder }, plist::get, { Offline }) { false }
            assertSame(made.huddle, IosUiGraph.huddle)
            assertSame(made.camp, IosUiGraph.camp)
            assertSame(made.history, IosUiGraph.campLog)
            assertSame(made.unmetered, IosUiGraph.unmetered)
            assertSame(made.matcher, IosUiGraph.cardMatcher)
            assertSame(made.files, IosUiGraph.songFiles)
            assertFalse(IosUiGraph.songFiles.playsArriving, "the screens say an iPhone plays a song still coming")
        } finally {
            runBlocking { IosHuddleGraph.close() }
            FileSystem.SYSTEM.deleteRecursively(folder)
        }
    }

    @Test
    fun afterOnboardingTheBarShowsTheDefaultTabsAndEachOpens() = runComposeUiTest {
        setContent {
            // Changed on purpose (U2h-a): the shell reads Huddle, here from a graph of its own.
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Library") and isSelectable()).assertIsSelected()
        // Changed on purpose (U4e): Tools was not there, as it was a header over nothing (U4b council r1).
        for (tab in listOf("Playlists", "Search", "Tools", "Library")) {
            onNode(hasContentDescription(tab) and isSelectable()).performClick()
            waitForIdle()
            onNode(hasContentDescription(tab) and isSelectable()).assertIsSelected()
        }
        onNodeWithContentDescription("Downloads").assertDoesNotExist()
    }

    @Test
    fun huddlesRowOnToolsSaysWhatHuddleIsForNowThatKjbSendsSongs() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Tools") and isSelectable()).performClick()
        // Changed on purpose (sendSongs on): it said Invite a friend while the iPhone sent no songs.
        waitFor(hasText("Huddle") and hasText("Send songs to friends") and hasClickAction() and onScreen)
    }

    @Test
    fun bookmarksRowOnToolsCountsThemAndOpensTheirFullScreenWithBackOnTools() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Tools") and isSelectable()).performClick()
        fun row(line: String) = hasText("Bookmarks") and hasText(line) and hasClickAction() and onScreen
        waitFor(row("No bookmarks yet"))
        runOnUiThread { offline.extras.change { it.withBookmark(SongRef("Music/tide.mp3"), 62_000, "Tide in")!!.first } }
        waitFor(row("1 bookmark"))
        val bar = hasTestTag("bar TOOLS")
        onNode(bar).assertExists()
        onNode(row("1 bookmark")).performClick()
        waitFor(hasContentDescription("Play from 1:02, Tide in") and onScreen)
        waitUntil("no bar on Bookmarks", 10_000) { onAllNodes(bar).fetchSemanticsNodes().isEmpty() }
        waitForIdle()
        onNode(hasContentDescription("Back") and onScreen).performClick()
        waitFor(row("1 bookmark"))
        waitFor(bar)
    }

    @Test
    fun toolsHasARowForEachOfItsPagesTheIphoneHasAndSettingsRowsOpenTheirsWithAWayBack() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Tools") and isSelectable()).performClick()
        val back = hasContentDescription("Back") and onScreen
        fun row(name: String) = hasText(name) and hasClickAction() and onScreen
        waitFor(row("Settings"))
        val nav = checkNotNull(newestNavigator)
        val root = nav.state
        // A page that gets its screen has to get its row here too.
        assertEquals(
            listOf(Tool.BOOKMARKS, Tool.HUDDLE, Tool.SETTINGS),
            Tool.entries.filter { tool ->
                runOnUiThread {
                    nav.open(tool.page)
                    (nav.state != root).also { if (it) nav.back() }
                }
            },
        )
        assertEquals(root, nav.state)
        onNode(row("Huddle")).performClick()
        waitFor(hasText("Pick your name") and onScreen)
        waitForIdle()
        // A friend's song plays on Huddle's pages, so they keep the bar; Settings and its pages are full screens, as on Android.
        val bar = hasTestTag("bar TOOLS")
        onNode(bar).assertExists()
        onNode(back).performClick()
        waitFor(row("Settings"))
        waitForIdle()
        onNode(row("Settings")).performClick()
        for (name in listOf("Library tabs", "Folders to skip", "Hidden songs", "Split artists", "Bottom bar", "Licences")) {
            waitFor(hasText("Settings") and !hasClickAction() and onScreen) { "Settings, before $name" }
            waitUntil("no bar on Settings, before $name", 10_000) { onAllNodes(bar).fetchSemanticsNodes().isEmpty() }
            waitForIdle()
            onNode(hasScrollToNodeAction() and onScreen).performScrollToNode(hasText(name) and hasClickAction())
            onNode(row(name)).performClick()
            waitFor(hasText(name) and !hasClickAction() and onScreen) { "on the page of $name" }
            waitForIdle()
            onNode(back).performClick()
        }
        waitForIdle()
        onNode(back).performClick()
        waitForIdle()
        assertEquals(root, nav.state)
        waitFor(bar)
    }

    @Test
    fun showTourInSettingsClosesItAndStartsTheTour() = runComposeUiTest {
        own.start(SettingsJson.encode(Settings(nav = NavSettings(setupDone = true, tourSeen = true))))
        val tide = Song(SongRef("Tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "", null, null, 4_000_000, "audio/mpeg")
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow(LibraryState.Ready(Library.of(listOf(tide), Settings())))
        }
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp()
            }
        }
        waitFor(hasContentDescription("Tools") and isSelectable())
        val nav = checkNotNull(newestNavigator)
        runOnUiThread { nav.open(Page.Settings()) }
        waitFor(hasScrollToNodeAction() and onScreen)
        waitForIdle()
        val show = hasText("Show tour") and hasClickAction()
        onNode(hasScrollToNodeAction() and onScreen).performScrollToNode(show)
        // Held from here: the tour asks for a frame for as long as it shows.
        mainClock.autoAdvance = false
        onNode(show and onScreen).performClick()
        assertTrue(
            runCatching {
                waitUntil(timeoutMillis = 10_000) {
                    mainClock.advanceTimeByFrame()
                    onAllNodes(hasText("Your music")).fetchSemanticsNodes().isNotEmpty()
                }
            }.isSuccess,
            "the tour never came",
        )
        assertEquals(emptyList(), nav.state.pages)
    }

    @Test
    fun finishedSetupIsKeptSoTheNextLaunchOpensOnTheShell() = runComposeUiTest {
        // U1g: Welcome once, as Android's shell keeps setupDone; in the store it is read from, whatever the screens' graph has.
        val graph = object : UiGraph by offline {
            override val settings: SettingsStore = object : SettingsStore {
                override val settings = flowOf(Settings())

                override suspend fun update(change: (Settings) -> Settings): Boolean = false
            }
        }
        var launch by mutableStateOf(0)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                if (launch >= 0) key(launch) { IosApp() }
            }
        }
        skipSetup()
        // Changed on purpose (U4e): Skip tour is kept too, so the next launch has no tour either.
        runCatching { waitUntil(timeoutMillis = 5_000) { kept()?.nav?.run { setupDone && tourSeen } == true } }
        assertEquals(true to true, kept()?.nav?.run { setupDone to tourSeen }, "setup done, tour seen")

        // KJB quit (its screens gone, then its store), then started again.
        runOnUiThread { launch = -1 }
        waitForIdle()
        own.start()
        runOnUiThread { launch = 1 }
        waitFor(hasContentDescription("Library") and isSelectable())
        onNodeWithText("Get started").assertDoesNotExist()
        onNodeWithContentDescription("Skip tour").assertDoesNotExist()
    }

    @Test
    fun takeTheTourStartsItOverTheShellOnceTheSongsAreReadAndSkipEndsItForGood() = runComposeUiTest {
        val songs = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val graph = object : UiGraph by offline {
            override val library = songs
        }
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp()
            }
        }
        waitFor(hasText("Get started"))
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Take the tour").performClick()
        val library = hasContentDescription("Library") and isSelectable()
        waitFor(library)
        val card = hasText("Your music")
        onNode(card).assertDoesNotExist()

        // Held from here: the tour asks for a frame for as long as it shows, so nothing is idle under it.
        mainClock.autoAdvance = false
        val tide = Song(SongRef("Tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "", null, null, 4_000_000, "audio/mpeg")
        songs.value = LibraryState.Ready(Library.of(listOf(tide), Settings()))
        tourWaits("the tour never came") { onAllNodes(card).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Every song in KJB's folder on your phone is here. Swipe sideways to move between tabs.").assertExists()
        onNode(library).assertDoesNotExist()
        assertFalse(kept()?.nav?.tourSeen == true, "seen before it ended")
        onNodeWithContentDescription("Skip tour").performClick()
        tourWaits("the tour seen is not kept") { kept()?.nav?.tourSeen == true }
        mainClock.autoAdvance = true
        waitFor(library)
        onNode(card).assertDoesNotExist()
    }

    /** Till [done], with the clock held: the tour asks for a frame for as long as it shows. */
    private fun ComposeUiTest.tourWaits(what: String, why: () -> String = { "" }, done: () -> Boolean) {
        val came = runCatching {
            waitUntil(timeoutMillis = 10_000) {
                mainClock.advanceTimeByFrame()
                done()
            }
        }.isSuccess
        if (!came) fail("$what ${why()}")
    }

    @Test
    fun backOverTheTourIsAnInvitesSheetsBeforeTheToursWhicheverCameFirst() = runComposeUiTest {
        // Back whole at once, as the Escape key and VoiceOver's scrub send it.
        own.start(SettingsJson.encode(Settings(nav = NavSettings(setupDone = true))))
        val songs = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val graph = object : UiGraph by offline {
            override val library = songs
        }
        val back = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        openedInvite.value = inviteLink("Rook")
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigationEventDispatcherOwner provides owner) {
                IosApp()
            }
        }
        val sheet = hasText("Rook invites you to Huddle")
        val card = hasText("Your music")
        fun shown(what: SemanticsMatcher) = onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
        waitFor(sheet)
        mainClock.autoAdvance = false
        val tide = Song(SongRef("Tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "", null, null, 4_000_000, "audio/mpeg")
        songs.value = LibraryState.Ready(Library.of(listOf(tide), Settings()))
        tourWaits("the tour never came") { shown(card) }
        runOnUiThread { back.backCompleted() }
        tourWaits("the sheet that came before the tour stays") { !shown(sheet) }
        assertTrue(shown(card), "Back skipped the tour under the sheet")
        openedInvite.value = inviteLink("Rook")
        tourWaits("no sheet over the tour") { shown(sheet) }
        // Back before the sheet has been in sight answers nothing.
        untilInSight {}
        fun handle() = onNodeWithTag(SHEET_HANDLE_TAG).getUnclippedBoundsInRoot().top
        val from = handle()
        runOnUiThread { back.backCompleted() }
        tourWaits("the sheet that came after the tour stays", { "(its handle at $from as Back came and at ${handle()} now, the screen ends at ${onNodeWithContentDescription("Close sheet").getUnclippedBoundsInRoot().bottom}, the tour's card there: ${shown(card)})" }) { !shown(sheet) }
        assertTrue(shown(card), "Back skipped the tour under the later sheet")
        runOnUiThread { back.backCompleted() }
        tourWaits("Back does not skip the tour") { !shown(card) }
        mainClock.autoAdvance = true
    }

    /** The shell with a song's sheet open from Library, under the tour's and the page's own dispatchers, and what sends it Back. */
    private fun ComposeUiTest.openASongsSheet(): DirectNavigationEventInput {
        own.start(SettingsJson.encode(Settings(nav = NavSettings(setupDone = true, tourSeen = true))))
        val tide = Song(SongRef("Tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "", null, null, 4_000_000, "audio/mpeg")
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(tide), Settings())))
        }
        val back = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigationEventDispatcherOwner provides owner) {
                IosApp()
            }
        }
        waitFor(songsMore)
        onNode(songsMore).performClick()
        waitFor(openSheet)
        waitForIdle()
        return back
    }

    private val songsMore = hasContentDescription("More for Made-up Tide") and onScreen
    private val openSheet = hasContentDescription("Close sheet")

    private fun ComposeUiTest.handleWidth() = onNodeWithTag(SHEET_HANDLE_TAG).fetchSemanticsNode().boundsInRoot.width

    /** A finger's swipe from the left edge, half way and still down. */
    private fun ComposeUiTest.halfASwipe(back: DirectNavigationEventInput) {
        runOnUiThread {
            back.backStarted(NavigationEvent(touchX = 0f, touchY = 900f, progress = 0f, swipeEdge = NavigationEvent.EDGE_LEFT))
            back.backProgressed(NavigationEvent(touchX = 300f, touchY = 900f, progress = 0.5f, swipeEdge = NavigationEvent.EDGE_LEFT))
        }
        waitForIdle()
    }

    /** [end] closes the song's sheet, and Back went no further than that. */
    private fun ComposeUiTest.closesTheSheetOnly(end: () -> Unit) {
        val before = checkNotNull(newestNavigator).state
        runOnUiThread { end() }
        waitForIdle()
        waitUntil("the sheet stays", 10_000) { onAllNodes(openSheet).fetchSemanticsNodes().isEmpty() }
        assertEquals(before, checkNotNull(newestNavigator).state)
        onNode(songsMore).assertExists()
    }

    @Test
    fun aWholeBackClosesASongsSheetAndMovesNoPage() = runComposeUiTest {
        val back = openASongsSheet()
        closesTheSheetOnly { back.backCompleted() }
    }

    @Test
    fun aBackSwipeOverASongsSheetShrinksIt() = runComposeUiTest {
        val back = openASongsSheet()
        val whole = handleWidth()
        halfASwipe(back)
        assertTrue(handleWidth() < whole - 0.5f, "its handle was $whole wide and is ${handleWidth()} under the finger")
    }

    @Test
    fun aBackSwipeLetGoLeavesASongsSheetAsWideAsBefore() = runComposeUiTest {
        val back = openASongsSheet()
        val whole = handleWidth()
        halfASwipe(back)
        val under = handleWidth()
        runOnUiThread { back.backCancelled() }
        waitForIdle()
        assertEquals(whole, handleWidth(), 0.05f, "its handle, $under under the finger")
    }

    @Test
    fun aBackSwipeCarriedThroughClosesASongsSheetAndMovesNoPage() = runComposeUiTest {
        val back = openASongsSheet()
        halfASwipe(back)
        closesTheSheetOnly { back.backCompleted() }
    }

    @Test
    fun backClosesASongsSheetAsItsListIsFlickedToItsEnd() = onASmallPhone(fontScale = 1.5f) {
        val back = openASongsSheet()
        fun shown() = onAllNodes(sheetContent).fetchSemanticsNodes().isNotEmpty()
        fun list() = onNode(sheetContent).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val lost = listOf(false, true).flatMap { finger -> (0..10).map { finger to it } }.filter { (finger, gap) ->
            if (!shown()) onNode(songsMore).performClick()
            waitFor(sheetContent)
            waitForIdle()
            val end = list().maxValue()
            assertTrue(end > 120, "only $end px to scroll")
            val near = end - 60 - list().value()
            onNode(sheetContent).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, near) }
            waitForIdle()
            val before = list().value()
            mainClock.autoAdvance = false
            onNode(sheetContent).performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f, durationMillis = 100) }
            assertTrue(list().value() > before, "the list did not move from $before of $end")
            repeat(gap) { mainClock.advanceTimeByFrame() }
            if (finger) halfASwipe(back)
            runOnUiThread { back.backCompleted() }
            mainClock.autoAdvance = true
            waitForIdle()
            shown().also {
                if (it) runOnUiThread { back.backCompleted() }
                waitForIdle()
            }
        }
        assertEquals(emptyList(), lost, "Back lost, by a finger or not, in frames after the lift")
    }

    /** A song's sheet closes by a drag down begun at [from], and no page moves. */
    private fun ComposeUiTest.aDragClosesASongsSheet(from: SemanticsMatcher, part: Float = 0.5f, rest: Long = 0) {
        openASongsSheet()
        val before = checkNotNull(newestNavigator).state
        closesByADrag(from, part, rest)
        assertEquals(before, checkNotNull(newestNavigator).state)
        onNode(songsMore).assertExists()
    }

    @Test
    fun aDragDownFromItsHandleClosesASongsSheet() = onASmallPhone { aDragClosesASongsSheet(hasTestTag(SHEET_HANDLE_TAG)) }

    @Test
    fun aDragDownFromItsHeadClosesASongsSheet() = onASmallPhone { aDragClosesASongsSheet(sheetHead("Made-up Tide")) }

    @Test
    fun aPullOfItsHandleThatRestsBeforeTheLiftClosesASongsSheet() = onASmallPhone { aDragClosesASongsSheet(hasTestTag(SHEET_HANDLE_TAG), part = 0.3f, rest = 300) }

    @Test
    fun aPullOfItsHeadThatRestsBeforeTheLiftClosesASongsSheet() = onASmallPhone { aDragClosesASongsSheet(sheetHead("Made-up Tide"), part = 0.3f, rest = 300) }

    @Test
    fun aDragDownFromATileClosesASongsSheetAtItsTop() = onASmallPhone { aDragClosesASongsSheet(sheetTile) }

    @Test
    fun aDragDownScrollsASongsSheetThatIsScrolledDownAndClosesNothing() = onASmallPhone(fontScale = 1.5f) {
        openASongsSheet()
        scrollsBeforeItCloses()
    }

    @Test
    fun settingsJsonRestoredWithSetupDoneOpensOnTheShell() = runComposeUiTest {
        // U1g: an iCloud restore brings setupDone; the iPhone's onboarding asks nothing, so nothing is left to ask.
        own.start(SettingsJson.encode(Settings().let { it.copy(nav = it.nav.copy(setupDone = true, tourSeen = true)) }))
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        waitFor(hasContentDescription("Library") and isSelectable())
        onNodeWithText("Get started").assertDoesNotExist()
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun settingsJsonTheIphoneCannotReadYetShowsNeitherWelcomeNorTheShellUntilItCan() = runComposeUiTest {
        // U1g: as before the first unlock, where the store's defaults stand in and would say setup was never done.
        own.start(SettingsJson.encode(Settings().let { it.copy(nav = it.nav.copy(setupDone = true, tourSeen = true)) }))
        chmod(own.file.toString(), 0u)
        own.start()
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        runCatching { waitUntil(timeoutMillis = 2_500) { onAllNodes(hasText("Get started")).fetchSemanticsNodes().isNotEmpty() } }
        onNodeWithText("Get started").assertDoesNotExist()
        onNode(hasContentDescription("Library") and isSelectable()).assertDoesNotExist()

        chmod(own.file.toString(), 0x180u) // 0600
        // Read again on its backoff: 1, 3, then 7 s after the first try.
        waitFor(hasContentDescription("Library") and isSelectable(), timeout = 10_000)
        onNodeWithText("Get started").assertDoesNotExist()
    }

    @Test
    fun libraryAndPlaylistsOpenOnTheirPagesEmptyWhileTheSongsAreReadThenWithThem() = runComposeUiTest {
        val songs = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val graph = object : UiGraph by offline {
            override val library = songs
        }
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp()
            }
        }
        skipSetup()
        // While the songs are read, as on Android: Library's tabs under its header, no row and no words that there is none.
        onNodeWithText("Albums").assertExists()
        onNodeWithText("No songs yet").assertDoesNotExist()
        songs.value = LibraryState.Ready(
            Library.of(listOf("Tide", "Glass", "Lamp").map { Song(SongRef("Music/$it.mp3"), "Made-up $it", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg") }, Settings()),
        )
        for (title in listOf("Tide", "Glass", "Lamp")) waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Made-up $title, Wren, 3 minutes 20 seconds").fetchSemanticsNodes().isNotEmpty() }
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        // Playlists' own page: Library's pager also places that list, off the screen, before the tap.
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasContentDescription("2 playlists") and onScreen).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun everyRowOfLibraryPlaylistsAndSearchOpensAPageOfItsNameWithAWayBack() = runComposeUiTest {
        // Changed on purpose (U4b with U4c's and U4d's pages): Favourites opened an empty page here, and Search had none.
        own.start(SettingsJson.encode(Settings(library = LibrarySettings(tabs = LibraryTab.entries.map { LibraryTabSetting(it, shown = true) }))))
        val now = Clock.System.now().toEpochMilliseconds()
        val songs = List(5) { Song(SongRef("Rips/Tide $it.mp3"), "Made-up $it", "Wren Vale", if (it == 0) null else "Harbour Glass", null, 200_000, null, null, null, "Sea songs", "Rips/", now, null, 4_000_000, "audio/mpeg") }
        // In no folder, as Add music leaves a song.
        val loose = songs[0].copy(ref = SongRef("Loose.mp3"), title = "Made-up loose", folder = "")
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow(LibraryState.Ready(Library.of(songs + loose, Settings())))
            override val playlists = object : PlaylistStore by IosUiGraph.playlists {
                override val state = MutableStateFlow(PlaylistsState(playlists = listOf(Playlist("p1", "Night drive", listOf(songs[0].ref), createdAt = 1)), favouriteSongs = listOf(songs[0].ref)))
            }
        }
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp()
            }
        }
        skipSetup()
        val back = hasContentDescription("Back") and onScreen
        val song = hasContentDescription("Made-up", substring = true) and onScreen
        // Everything to tap in the list shown but the songs, which play, its headers' own buttons, and Playlists' Queues and
        // New playlist, which PlayerShellIosTest and SongSheetsIosTest open.
        val rows = hasClickAction() and hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)) and !hasContentDescription("Made-up", substring = true) and
            // Changed on purpose (U4e): with Settings to take it back in, a folder has its "⋯" with Hide folder.
            !hasContentDescription("More for this folder") and !hasContentDescription("Play") and !hasContentDescription("Shuffle") and !hasContentDescription("Sort by", substring = true) and !hasText("View all") and !hasContentDescription("Queues") and !hasContentDescription("New playlist") and onScreen
        // The list has a row for each of [names] and no other; each, read with what it holds after its name, opens the page of that name with a song on it.
        fun openEach(vararg names: String) {
            for (name in names) waitFor(rows and hasContentDescription("$name, ", substring = true))
            waitForIdle()
            assertEquals(names.size, onAllNodes(rows).fetchSemanticsNodes().size, "a row no name here opens, or one gone:\n${onAllNodes(rows).printToString()}")
            for (name in names) {
                val row = rows and hasContentDescription("$name, ", substring = true)
                waitFor(row)
                onNode(row).performClick()
                waitFor(back)
                waitFor(hasText(name) and !hasClickAction() and onScreen) { "on the page of $name" }
                // Past the page's coming in, so the song is not one of the list under it.
                waitForIdle()
                waitFor(song) { "on the page of $name" }
                onNode(back).performClick()
            }
        }
        for ((tab, names) in listOf("Albums" to arrayOf("Harbour Glass", "Unknown album"), "Artists" to arrayOf("Wren Vale"), "Folders" to arrayOf("Rips"), "Genres" to arrayOf("Sea songs"), "Playlists" to arrayOf("Favourites", "Recently added", "Night drive"))) {
            waitFor(hasText(tab) and isSelectable() and onScreen)
            onNode(hasText(tab) and isSelectable() and onScreen).performClick()
            openEach(*names)
            if (tab == "Folders") waitFor(hasContentDescription("Made-up loose", substring = true) and onScreen) { "under the folders" }
        }
        waitFor(hasText("Songs") and isSelectable() and onScreen)
        onNode(hasText("Songs") and isSelectable() and onScreen).performClick()
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        openEach("Favourites", "Recently added", "Night drive")
        // The bar's Search before each: a playlist opens on Playlists, where Back leaves the person, as on Android (NavTest).
        fun search(words: String) {
            onNode(hasContentDescription("Search") and isSelectable()).performClick()
            waitFor(hasSetTextAction() and onScreen)
            onNode(hasSetTextAction() and onScreen).performTextReplacement(words)
        }
        for (name in listOf("Harbour Glass", "Wren Vale", "Rips", "Night drive", "Recently added")) {
            search(name)
            openEach(name)
        }
        search("Made-up")
        waitFor(hasText("View all") and onScreen)
        onNode(hasText("View all") and onScreen).performClick()
        waitFor(hasText("Songs · Made-up") and onScreen)
        waitFor(hasContentDescription("Made-up 4", substring = true) and onScreen)
        onNode(back).performClick()
        waitFor(hasSetTextAction() and onScreen)
    }

    @Test
    fun aPageTheIphoneHasNoScreenForLeavesThePersonWhereTheyWere() = runComposeUiTest {
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        waitForIdle()
        val nav = checkNotNull(newestNavigator)
        val before = nav.state
        for (page in listOf(Page.CoversTags, Page.ForYou, Page.Listening, Page.Trash)) {
            runOnUiThread { nav.open(page) }
            waitForIdle()
            assertEquals(before, nav.state, "$page")
        }
        onNode(hasContentDescription("Playlists") and isSelectable()).assertIsSelected()
    }

    @Test
    fun huddleOpenedTwiceFromLibraryGoesBackToLibraryThenToToolsWithItsRows() = runComposeUiTest {
        coverPort = IosCovers
        val edge = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(edge) }
        }
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline, LocalNavigationEventDispatcherOwner provides owner) {
                IosApp()
            }
        }
        skipSetup()
        val library = hasContentDescription("Library") and isSelectable()
        val huddle = hasContentDescription("Huddle, not joined yet") and onScreen
        fun openHuddle() {
            waitFor(huddle)
            onNode(huddle).performClick()
            waitFor(hasText("Pick your name") and onScreen)
            waitForIdle()
        }
        openHuddle()
        onNode(library).performClick()
        waitForIdle()
        openHuddle()
        onNode(hasContentDescription("Back") and onScreen).performClick()
        waitForIdle()
        onNode(library).assertIsSelected()
        // Changed on purpose (U4e): Tools, where Huddle was opened, has rows now, so Back goes on to it, as on Android.
        runOnUiThread { edge.backCompleted() }
        waitForIdle()
        onNode(hasContentDescription("Tools") and isSelectable()).assertIsSelected()
        waitFor(hasText("Settings") and hasClickAction() and onScreen)
    }

    @Test
    fun aRestoredPageTheIphoneHasNoScreenForIsLeftOut() = runComposeUiTest {
        coverPort = IosCovers
        var registry by mutableStateOf<SaveableStateRegistry?>(SaveableStateRegistry(null) { true })
        setContent {
            registry?.let { saved ->
                CompositionLocalProvider(LocalSaveableStateRegistry provides saved, LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                    IosApp()
                }
            }
        }
        skipSetup()
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        waitForIdle()
        val here = checkNotNull(newestNavigator).state
        // The shell's own saved state, but for Covers & tags on top, as a KJB that had its screen would have kept it.
        var changed = 0
        val kept = runOnUiThread { checkNotNull(registry).performSave() }.mapValues { (_, values) ->
            values.map { if (it == here.encode()) here.open(Page.CoversTags).encode().also { changed++ } else it }
        }
        assertEquals(1, changed)
        runOnUiThread { registry = null }
        waitForIdle()
        runOnUiThread { registry = SaveableStateRegistry(kept) { true } }
        waitFor(hasContentDescription("Tools") and isSelectable())
        // Covers & tags is a page of Tools: without it Tools itself is there, where Back from it goes.
        assertEquals(here.select(DockTab.TOOLS), checkNotNull(newestNavigator).state)
        onNode(hasContentDescription("Tools") and isSelectable()).assertIsSelected()
    }

    @Test
    fun aDoubleTapOnALibrarySongKeepsItAsAFavourite() = runComposeUiTest {
        val tide = Song(SongRef("Music/Tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow(LibraryState.Ready(Library.of(listOf(tide), Settings())))
        }
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp()
            }
        }
        skipSetup()
        val row = hasContentDescription("Made-up Tide, Wren, 3 minutes 20 seconds")
        waitFor(row)
        onNode(row).performTouchInput { doubleClick() }
        waitFor(hasText("Added to Favourites"))
        assertEquals(listOf(tide.ref), runBlocking { IosUiGraph.playlists.state.first() }.favouriteSongs)
    }

    @Test
    fun librarysSongsAreTheFilesInKjbsFolder() {
        // No audio in them, so each lists by its file's name.
        for (name in listOf("Tide", "Glass")) FileSystem.SYSTEM.write(own.songs / "$name.mp3") { writeUtf8(name) }
        own.start()
        runComposeUiTest {
            coverPort = IosCovers
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                    IosApp()
                }
            }
            skipSetup()
            for (name in listOf("Tide", "Glass")) waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("$name, No artist", substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription("More options").performClick()
            waitFor(hasText("Add music"))
            onNodeWithText("Add music").performClick()
            waitFor(hasText("From Files"))
        }
    }

    @Test
    fun aBookLooseInKjbsFolderShowsInLibrarysBooksWithItsChaptersReadAndPlays() {
        FileSystem.SYSTEM.write(own.songs / "Quiet Orchard.m4b") { writeUtf8("no audio") }
        own.start()
        // With the iPhone's own books, where its chapters are kept.
        val graph = object : UiGraph by offline {
            override val books get() = IosUiGraph.books
        }
        runComposeUiTest {
            coverPort = IosCovers
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                    IosApp()
                }
            }
            skipSetup()
            val tab = hasText("Books") and isSelectable()
            waitFor(tab)
            onNode(tab).performScrollTo().performClick()
            val card = hasContentDescription("Quiet Orchard, ", substring = true) and hasClickAction() and onScreen
            waitFor(card)
            // None in it, which is kept as read, so it is not read again.
            fun read() = graph.books.state.value.books.values.singleOrNull { it.title == "Quiet Orchard" }
            assertTrue(mainUntil { read()?.chaptersStamp != null }, "no chapters read")
            assertEquals(emptyList(), read()?.chapters)
            onNode(card).performClick()
            waitUntil(timeoutMillis = 5_000) { offline.player.taps.any { "/Quiet Orchard.m4b 0 QueueSource(kind=BOOK" in it } }
        }
    }

    @Test
    fun addMusicOpensFromTheMenuOnEveryTabOfLibrary() {
        own.start(SettingsJson.encode(Settings(nav = NavSettings(setupDone = true, tourSeen = true), library = LibrarySettings(tabs = LibraryTab.entries.map { LibraryTabSetting(it, shown = true) }))))
        val tide = Song(SongRef("Music/Tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, "Sea songs", "Music/", null, null, 4_000_000, "audio/mpeg")
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow(LibraryState.Ready(Library.of(listOf(tide), Settings())))
        }
        // A shell for each: Add music's sheet stays open at the end.
        for (tab in listOf("Songs", "Playlists", "Albums", "Artists", "Folders", "Genres")) runComposeUiTest {
            coverPort = IosCovers
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                    IosApp()
                }
            }
            waitFor(hasText(tab) and isSelectable()) { "for $tab" }
            onNode(hasText(tab) and isSelectable()).performScrollTo().performClick()
            waitForIdle()
            onNode(hasText(tab) and isSelectable()).assertIsSelected()
            onNodeWithContentDescription("More options").performClick()
            waitFor(hasText("Add music")) { "on $tab" }
            onNodeWithText("Add music").performClick()
            waitFor(hasText("From Files")) { "from $tab" }
        }
    }

    @Test
    fun anEmptyLibraryOpensAddMusic() = runComposeUiTest {
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        waitFor(hasText("Add songs to the KJB folder in the Files app."))
        onNode(hasText("Add music") and hasClickAction()).performClick()
        waitFor(hasText("From Files"))
        onNodeWithText("From your Music app").assertExists()
    }

    /**
     * Past the library's own looks, each 3 s after a change, which would find the song too. Tags that can't be read, as here,
     * are tried again at the first of them, and that is a change as well.
     */
    private fun ComposeUiTest.waitForTheLastLook() {
        val library = IosLibraryGraph.graph().repository.state
        var last = library.value
        var since = TimeSource.Monotonic.markNow()
        waitUntil(timeoutMillis = 60_000) {
            if (library.value !== last) {
                last = library.value
                since = TimeSource.Monotonic.markNow()
            }
            since.elapsedNow() > 5.seconds
        }
    }

    private fun ComposeUiTest.copyIn(name: String) {
        waitForTheLastLook()
        FileSystem.SYSTEM.write(own.songs / "$name.mp3") { writeUtf8(name) }
    }

    private fun ComposeUiTest.pullDown(from: SemanticsMatcher) {
        onNode(from).performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, 15.dp.toPx())) }
            up()
        }
    }

    @Test
    fun aSongCopiedInIsThereOnceAnyPageOfTheLibraryIsOpened() = runComposeUiTest(testTimeout = 4.minutes) {
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        waitFor(hasText("No songs yet"))
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        waitForIdle()
        copyIn("Tide")
        onNode(hasContentDescription("Library") and isSelectable()).performClick()
        waitFor(hasContentDescription("Tide, No artist", substring = true))
        copyIn("Glass")
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        val added = hasContentDescription("Recently added, 2 songs") and onScreen
        waitFor(added)
        copyIn("Lamp")
        onNode(added).performClick()
        waitFor(hasContentDescription("Lamp, No artist", substring = true) and onScreen)
    }

    @Test
    fun aSongCopiedInWhileLibraryShowsIsThereOnceItsListIsPulledDown() = runComposeUiTest(testTimeout = 4.minutes) {
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        waitFor(hasText("No songs yet"))
        copyIn("Tide")
        pullDown(hasText("No songs yet"))
        val tide = hasContentDescription("Tide, No artist", substring = true) and onScreen
        waitFor(tide)
        // From a song's row too.
        copyIn("Glass")
        pullDown(tide)
        waitFor(hasContentDescription("Glass, No artist", substring = true) and onScreen)
        // And from Albums' grid.
        onNode(hasText("Albums") and isSelectable() and onScreen).performClick()
        waitFor(hasContentDescription("Unknown album, 2 songs") and onScreen)
        copyIn("Lamp")
        pullDown(hasContentDescription("Unknown album, 2 songs") and onScreen)
        waitFor(hasContentDescription("Unknown album, 3 songs") and onScreen)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun aLibraryThatCouldNotBeReadIsThereOnceItsPageIsPulledDown() = runComposeUiTest(testTimeout = 2.minutes) {
        FileSystem.SYSTEM.write(own.songs / "Tide.mp3") { writeUtf8("Tide") }
        chmod(own.songs.toString(), 0u)
        try {
            own.start()
            coverPort = IosCovers
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                    IosApp()
                }
            }
            skipSetup()
            waitFor(hasText("Can't read your songs"))
            waitForTheLastLook()
        } finally {
            chmod(own.songs.toString(), 0x1C0u) // 0700
        }
        pullDown(hasText("Can't read your songs"))
        waitFor(hasContentDescription("Tide, No artist", substring = true))
    }

    @Test
    fun theBarLeavesOffEveryTabSwitchedOnThatTheGraphHasNoFeatureFor() = runComposeUiTest {
        // Settings > Bottom bar on Android can switch on Downloads and Insights; a settings.json restored here keeps them.
        val dock = DockTab.entries.map { DockItemSetting(it, shown = it in setOf(DockTab.LIBRARY, DockTab.QUEUES, DockTab.DOWNLOADS, DockTab.INSIGHTS)) }
        // Changed on purpose (U4e): the shell reads the bar's tabs from the settings, where a caller gave them.
        own.start(SettingsJson.encode(Settings(display = DisplaySettings(dock = dock))))
        var graph by mutableStateOf<UiGraph>(offline)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Queues") and isSelectable()).assertExists()
        onNodeWithContentDescription("Downloads").assertDoesNotExist()
        onNodeWithContentDescription("Insights").assertDoesNotExist()
        runOnUiThread {
            graph = object : UiGraph by offline {
                override val features = offline.features.copy(downloads = true)
            }
        }
        waitForIdle()
        onNode(hasContentDescription("Downloads") and isSelectable()).assertExists()
        onNodeWithContentDescription("Insights").assertDoesNotExist()
    }

    /** KJB opened past onboarding with [display] stored. */
    private fun ComposeUiTest.openWith(display: DisplaySettings, graph: UiGraph = offline) {
        own.start(SettingsJson.encode(Settings(display = display).let { it.copy(nav = it.nav.copy(setupDone = true, tourSeen = true)) }))
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp()
            }
        }
        waitFor(hasTestTag("bar LIBRARY"))
    }

    /** [tabs] on the bar in their order, the rest off. */
    private fun dockOf(tabs: List<DockTab>) = (tabs + (DockTab.entries - tabs.toSet())).map { DockItemSetting(it, shown = it in tabs) }

    @Test
    fun theFirstFrameIsTheShellInItsStoredThemeNotAnEmptyPage() = runComposeUiTest {
        // Dead button 7: KJB waited for the settings' store, so its first frame was an empty page in the phone's own theme.
        own.start(SettingsJson.encode(Settings(display = DisplaySettings(ThemeChoice.DARK, pureBlack = true)).let { it.copy(nav = it.nav.copy(setupDone = true, tourSeen = true)) }))
        var page: Color? = null
        var drawn = false
        var first: Color? = null
        val graph = object : UiGraph by offline {
            // Asked in the shell, so it is there, and in its theme.
            @Composable
            override fun rememberNoticeAsk(): () -> Unit {
                page = MaterialTheme.colorScheme.background
                return {}
            }
        }
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp()
            }
            SideEffect {
                if (!drawn) first = page
                drawn = true
            }
        }
        assertEquals(ThemeVariant.PURE_BLACK.colors.background, first)
    }

    @Test
    fun theStoredThemeShowsAndSoDoesANewOne() = runComposeUiTest {
        openWith(DisplaySettings(ThemeChoice.DARK, pureBlack = true))
        fun page() = onRoot().captureToImage().toPixelMap().let { it[0, it.height / 2].toArgb() }
        assertEquals(ThemeVariant.PURE_BLACK.colors.background.toArgb(), page())
        runBlocking { IosSettings.store().update { it.copy(display = it.display.copy(theme = ThemeChoice.LIGHT)) } }
        waitUntil("the page is light", 10_000) { page() == ThemeVariant.LIGHT.colors.background.toArgb() }
    }

    @Test
    fun thePhonesOwnPartsAreLightOrDarkAsTheThemeIs() = assertEquals(
        listOf(UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified, UIUserInterfaceStyle.UIUserInterfaceStyleLight, UIUserInterfaceStyle.UIUserInterfaceStyleDark),
        listOf(ThemeChoice.SYSTEM, ThemeChoice.LIGHT, ThemeChoice.DARK).map(::interfaceStyleOf),
    )

    @Test
    fun theBarHasTheStoredOrderAndLook() = runComposeUiTest {
        val order = listOf(DockTab.SEARCH, DockTab.FAVOURITES, DockTab.LIBRARY)
        openWith(DisplaySettings(dock = dockOf(order), dockStyle = DockStyle.SLIM))
        val places = order.map { onNodeWithTag("bar $it").getBoundsInRoot() }
        assertEquals(places.sortedBy { it.left }, places)
        // Standard's items are 56 dp or more, for the names under them.
        assertTrue(places.all { it.height < 56.dp }, "$places")
    }

    @Test
    fun favouritesOnTheBarOpensItsPage() = runComposeUiTest {
        openWith(DisplaySettings(dock = dockOf(listOf(DockTab.LIBRARY, DockTab.FAVOURITES))))
        onNodeWithTag("bar FAVOURITES").performClick()
        waitFor(hasText("No favourites yet") and onScreen)
    }

    @Test
    fun booksIsOnTheBarWhileTheLibraryHasABook() = runComposeUiTest {
        // Dead button 6.
        fun song(path: String) = Song(SongRef(path), "Made-up Tide", "Wren", null, null, 18_000_000, null, null, null, null, path.substringBeforeLast('/') + "/", null, null, 4_000_000, "audio/mpeg")
        val songs = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(song("Music/Tide.mp3")), Settings())))
        val graph = object : UiGraph by offline {
            override val features = offline.features.copy(books = true)
            override val library = songs
        }
        openWith(DisplaySettings(dock = dockOf(listOf(DockTab.LIBRARY, DockTab.BOOKS))), graph)
        waitForIdle()
        onNodeWithTag("bar BOOKS").assertDoesNotExist()
        songs.value = LibraryState.Ready(Library.of(listOf(song("Stories/Tide.m4b")), Settings()))
        waitFor(hasTestTag("bar BOOKS"))
    }

    @Test
    fun theBarHidesWhileAPageScrollsDownOnlyWhereTheSettingIsOn() = runComposeUiTest {
        val songs = List(60) { Song(SongRef("Music/Tide $it.mp3"), "Made-up $it", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg") }
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow(LibraryState.Ready(Library.of(songs, Settings())))
        }
        openWith(DisplaySettings(hideDockOnScroll = true), graph)
        val bar = hasTestTag("bar LIBRARY")
        waitFor(hasContentDescription("Made-up", substring = true) and onScreen)
        onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.4f) }
        waitUntil("the bar is away", 10_000) { onAllNodes(bar).fetchSemanticsNodes().isEmpty() }
        onRoot().performTouchInput { swipeDown(startY = height * 0.4f, endY = height * 0.6f) }
        waitFor(bar)
        // Off: the bar comes back, and stays.
        onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.4f) }
        waitUntil("the bar is away again", 10_000) { onAllNodes(bar).fetchSemanticsNodes().isEmpty() }
        runBlocking { IosSettings.store().update { it.copy(display = it.display.copy(hideDockOnScroll = false)) } }
        waitFor(bar)
        onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.4f) }
        waitForIdle()
        onNode(bar).assertExists()
    }

    @Test
    fun aSettingsChangeFromAScreenIsStoredAndTheScreenShowsItWithoutAWord() = runComposeUiTest {
        val toasts = ToastState()
        var change: (((Settings) -> Settings) -> Unit)? = null
        var shown: Settings? = null
        setContent {
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides IosUiGraph) {
                change = rememberSettingsChange()
                shown = rememberSettings()
            }
        }
        waitForIdle()
        runOnUiThread { checkNotNull(change).invoke { it.copy(nav = it.nav.copy(setupDone = true)) } }
        runCatching { waitUntil(timeoutMillis = 5_000) { shown?.nav?.setupDone == true && kept() == shown || toasts.current != null } }
            .onFailure { if (it !is ComposeTimeoutException) throw it }
        assertNull(toasts.current?.toast)
        assertEquals(true, shown?.nav?.setupDone)
        assertEquals(shown, kept())
    }

    @Test
    fun aFriendsSongNotHereIsAskedForFromTheirPhoneAndATapHuddleCantSendSaysSo() = runComposeUiTest {
        // Changed on purpose (U2h-b): the iPhone's song files are real, so the button is there with no switch turned by the test.
        val reached = MutableStateFlow(false)
        val graph = OfflineGraph(
            { request -> if (reached.value && request.url.endsWith("/messages/send")) HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray()) else HttpAnswer.Unsent },
            HuddleState(name = "Auk", friends = listOf(wren), self = "s-auk"),
        )
        val toasts = ToastState()
        try {
            setContent {
                CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides graph) {
                    val wants by graph.songFiles.wants.collectAsState()
                    LyrifyTheme { FriendSongButton(wren, tide, PeekOffer.Missing, copyState(wren, tide, wants, emptyList()), onPlay = {}) }
                }
            }
            waitFor(hasText("Get Wren's copy"))
            onNodeWithText("Get Wren's copy").performClick()
            // The wait ends in an assertion.
            runCatching { waitUntil(timeoutMillis = 5_000) { toasts.current != null } }
            assertEquals("Couldn't reach Huddle. Check your connection and try again.", toasts.current?.toast?.text)
            // No ToastSlot here takes it off, and the button takes no tap while it stands.
            runOnUiThread { toasts.current?.dismiss() }
            waitUntil(timeoutMillis = 5_000) { toasts.current == null }
            waitForIdle()
            reached.value = true
            onNodeWithText("Get Wren's copy").performClick()
            waitFor(hasText("Asked Wren"))
        } finally {
            graph.close()
        }
    }

    @Test
    fun huddleOpensFromAHeaderOnItsNameStepAndANameShowsTheEmptyHuddleWithNoCampToStart() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        // Not on the default bar: Library's header has it at its end.
        onNode(hasContentDescription("Huddle") and isSelectable()).assertDoesNotExist()
        // Read off the main thread: until it is, the header says nothing of a name. The copy measured only for its width
        // is in the tree too, never placed (ChromeTest).
        val unnamed = hasContentDescription("Huddle, not joined yet") and SemanticsMatcher("placed") { it.layoutInfo.isPlaced }
        waitFor(unnamed)
        onNode(unnamed).performClick()
        waitForIdle()
        onNodeWithText("Pick your name").assertExists()
        onNode(hasSetTextAction()).performTextInput("Auk")
        onNodeWithText("Save").performClick()
        waitFor(hasText("Your Huddle has room for friends"))
        onNodeWithText("Invite a friend").assertExists()
        onNodeWithText("Start a Camp").assertDoesNotExist()
        assertEquals("Auk", runBlocking { offline.huddle.state.first().name })
    }

    @Test
    fun yourPhotoIsOnYourProfileThroughTheIphonesRoot() = runComposeUiTest {
        // U2h-c council r1: the root provides the photos, shown here by your own (Change, Remove); a friend's face reads the
        // same LocalPhotos (HuddleProfileTest).
        assertTrue(runBlocking { offline.huddle.setName("Auk") && offline.huddle.setPhoto(NowCover(jpegOf(96, 96))) })
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Huddle") and SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).performClick()
        waitFor(hasText("Auk"))
        onNodeWithText("Auk").performClick()
        waitFor(hasText("Change photo"))
        onNodeWithText("Remove photo").assertExists()
    }

    @Test
    fun aPasteTheIphoneRefusesSaysThereIsNoInviteToPaste() = runComposeUiTest {
        // The test binary has no pasteboard server, so iOS gives nothing, as when Allow Paste is refused.
        assertNull(clipText())
        assertTrue(runBlocking { offline.huddle.setName("Auk") })
        val toasts = ToastState()
        setContent {
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Huddle") and SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).performClick()
        waitFor(hasText("Your Huddle has room for friends"))
        // The empty Huddle's own Paste invite, as the menu's does.
        onNodeWithText("Paste invite").performClick()
        runCatching { waitUntil(timeoutMillis = 5_000) { toasts.current != null } }
        assertEquals("No invite on your clipboard. Copy the link your friend sent, then try again.", toasts.current?.toast?.text)
    }

    @Test
    fun aLinkIosOpensKjbWithIsKeptOnlyWhenItIsAnInvite() {
        val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
        val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-process-${Random.nextLong().toULong()}"
        runBlocking { IosHuddleGraph.close() }
        try {
            IosHuddleGraph.graph({ folder }, plist::get, { Offline }) { false }
            val link = inviteLink("Rook")
            for (other in listOf("https://kjb-huddle.test/i", "https://example.com/i#AQSkZ_-x", link.replace("https", "http"))) {
                openLink(other)
                assertNull(openedInvite.value, other)
            }
            openLink(link)
            assertEquals(link, openedInvite.value)
            openLink("https://kjb.test/i#AQSkZ_-x")
            assertEquals("https://kjb.test/i#AQSkZ_-x", openedInvite.value, "the newest, on the other host")
        } finally {
            runBlocking { IosHuddleGraph.close() }
            FileSystem.SYSTEM.deleteRecursively(folder)
        }
    }

    @Test
    fun anInviteThatStartedKjbWaitsThroughWelcomeThenShows() = runComposeUiTest {
        openedInvite.value = inviteLink("Rook")
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        waitFor(hasText("Get started"))
        onNodeWithText("Rook invites you to Huddle").assertDoesNotExist()
        skipSetup()
        waitFor(hasText("Rook invites you to Huddle"))
        assertNull(openedInvite.value)
    }

    @Test
    fun anInviteOpenedWithKjbOpenIsOneSheetAndTheSameLinkShowsAgainAfterNotNow() = runComposeUiTest {
        val link = inviteLink("Rook")
        val title = hasText("Rook invites you to Huddle")
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        openedInvite.value = link
        waitFor(title)
        // Tapped again, or told twice by iOS.
        openedInvite.value = link
        waitUntil(timeoutMillis = 5_000) { openedInvite.value == null }
        waitForIdle()
        onNode(title).assertExists()
        onNodeWithText("Not now").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(title).fetchSemanticsNodes().isEmpty() }
        openedInvite.value = link
        waitFor(title)
    }

    @Test
    fun anInviteShowsOverASheetWhichStaysOnceItIsPutAway() = runComposeUiTest {
        assertTrue(runBlocking { offline.huddle.setName("Auk") })
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp()
            }
        }
        skipSetup()
        onNode(hasContentDescription("Huddle") and SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).performClick()
        waitFor(hasText("Auk"))
        onNodeWithText("Auk").performClick()
        waitFor(hasText("Add a photo"))
        openedInvite.value = inviteLink("Rook")
        waitFor(hasText("Rook invites you to Huddle"))
        onNodeWithText("Not now").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText("Rook invites you to Huddle")).fetchSemanticsNodes().isEmpty() }
        onNodeWithText("Add a photo").assertExists()
    }

    @Test
    fun anInviteWaitsWhileTheIphoneCannotReadTheHuddleAndShowsOnceItCan() = runComposeUiTest {
        // As before the first unlock (U1g's settings test), here huddle.json.
        val graph = OfflineGraph(state = HuddleState(name = "Auk"), locked = true)
        // Its 3 s could end before the huddle is read again: on a phone set to keep messages, it is there to be seen.
        val toasts = ToastState(object : AccessibilityManager {
            override fun calculateRecommendedTimeoutMillis(originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean) = 3_600_000L
        })
        try {
            openedInvite.value = inviteLink("Rook")
            setContent {
                CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides graph) {
                    IosApp()
                }
            }
            skipSetup()
            runCatching { waitUntil(timeoutMillis = 5_000) { openedInvite.value == null } }
            assertNull(openedInvite.value, "taken")
            // The waiting sheet's own words, so its read has failed by now.
            runCatching { waitUntil(timeoutMillis = 10_000) { toasts.current != null } }
            assertEquals("Couldn't read Huddle", toasts.current?.toast?.text)
            onNodeWithText("Rook invites you to Huddle").assertDoesNotExist()
            graph.unlock()
            // Read again on its backoff, up to 30 s between two tries (ReadAgain).
            waitFor(hasText("Rook invites you to Huddle"), timeout = 40_000)
            // Still said as the sheet comes, now by the sheet's own slot.
            waitFor(hasText("Couldn't read Huddle") and hasAnyAncestor(hasAnyDescendant(hasText("Rook invites you to Huddle"))))
        } finally {
            graph.close()
        }
    }

    @Test
    fun shareLinkHandsTheShareSheetTheInviteTheServerGot() = runComposeUiTest {
        // U2h-a council r1 B: stand-ins for Huddle's server and iOS's share sheet; no test reaches the real server.
        val created = mutableListOf<String>()
        val server = HttpPort { request ->
            if (request.url == "https://kjb-huddle.test/api/v1/invites/create") {
                created += Json.parseToJsonElement(checkNotNull(request.body).decodeToString()).jsonObject.getValue("invite").jsonPrimitive.content
                HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray())
            } else {
                HttpAnswer.Unsent
            }
        }
        val shared = mutableListOf<String>()
        val graph = OfflineGraph(server, shareSheet = object : ShareSheet {
            override fun shareText(text: String) = shared.add(text)

            override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String) = error("Share link shares no song")
        })
        try {
            assertTrue(runBlocking { graph.huddle.setName("Auk") })
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                    IosApp()
                }
            }
            skipSetup()
            onNode(hasContentDescription("Huddle") and SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).performClick()
            waitFor(hasText("Invite a friend"))
            onNodeWithText("Invite a friend").performClick()
            waitFor(hasText("Share link"))
            onNodeWithText("Share link").performClick()
            runCatching { waitUntil(timeoutMillis = 5_000) { shared.isNotEmpty() } }
            val link = checkNotNull(Regex("""https://\S+$""").find(shared.single()), { shared.single() }).value
            val invite = checkNotNull(graph.huddle.parse(link), { link })
            assertEquals(listOf(Invites.joinId(invite.token, invite.publicKey)), created)
        } finally {
            graph.close()
        }
    }

    @Test
    fun theHuddlePageNamesApplesPushBesideGooglesAndNoBackupFile() = runComposeUiTest {
        val graph = OfflineGraph(state = HuddleState(name = "Auk"))
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        try {
            setContent {
                CompositionLocalProvider(
                    LocalToasts provides rememberToastState(null),
                    LocalUiGraph provides graph,
                    LocalNavigator provides nav,
                    LocalLedger provides rememberUpdatedState(LedgerState()),
                ) {
                    LyrifyTheme { HuddlePage(onBack = {}) }
                }
            }
            waitFor(hasText("Paste invite"))
            onNodeWithContentDescription("More options").performClick()
            waitFor(hasText("What leaves your phone"))
            onNodeWithText("Backup passphrase").assertDoesNotExist()
            onNodeWithText("What leaves your phone").performClick()
            waitFor(hasText("Google's Firebase and Apple's push service", substring = true))
            onNodeWithText("Apple sees it too: your phone stays connected to Apple for every app's notifications.", substring = true).assertExists()
            onNodeWithText("empty wake-up", substring = true).assertDoesNotExist()
            onNodeWithText("Share what I play is on for each friend", substring = true).assertExists()
            onNodeWithText("sees a file's size, your phone's internet address and which version of KJB you have, never the song.", substring = true).assertExists()
            onNodeWithText("its file goes too", substring = true).assertExists()
            onNodeWithText("in Settings", substring = true).assertExists()
            onNodeWithText("backup", substring = true, ignoreCase = true).assertDoesNotExist()
            // Changed on purpose (slice 6): the iPhone has the Camp, so what it sends is told too.
            val camps = listOf("In a Camp, what you do goes sealed to its host.", "A Camp sends song files by itself.", "Friend requests in a Camp go through its host.")
            assertEquals(camps, camps.filter { onAllNodes(hasText(it, substring = true)).fetchSemanticsNodes().isNotEmpty() })
        } finally {
            graph.close()
        }
    }

    @Test
    fun aFriendsMenuAndSheetOfferACampToStartAndToJoinAndASongToSendAndTheirSongPlays() = runComposeUiTest {
        // Changed on purpose (sendSongs on): the menu sends them a song.
        // Changed on purpose (slice 6): the iPhone has the Camp, so Wren's, open to join, has its row and Join.
        // Changed on purpose (U3h): Tide Line is here and the iPhone has its player, so it plays.
        val here = Song(SongRef("/music/Tide Line.mp3"), "Tide Line", "Kit Calloway", "Harbour Glass", null, 201_000, null, null, null, null, "music/", null, null, 4_000_000, "audio/mpeg")
        val graph = OfflineGraph(state = HuddleState(name = "Auk", friends = listOf(wren), plays = listOf(FriendPlay(wren.id, 1_700_000_000_000, tide))), cardMatcher = MutableStateFlow(CardMatcher(listOf(here))))
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.Menu(wren.id))
        var opened = 0
        // The shell's navigator, as IosApp provides it: the sheets' Camp host reads it.
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        coverPort = IosCovers
        try {
            runBlocking { graph.camp.received(wren, invite()) }
            assertEquals(CampPhase.INVITED, graph.camp.view.value.phase)
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides nav) {
                    LyrifyTheme { HuddleSheetsHost(sheet, rememberUpdatedState(LedgerState()), onPlayer = { opened++ }, onPage = {}) { sheet = it } }
                }
            }
            waitFor(hasText("Remove from Huddle")) { "sheet = $sheet" }
            onNodeWithText("Start a Camp with Wren").assertExists()
            onNodeWithText("Send Wren a song").assertExists()

            sheet = HuddleSheet.Peek(wren.id)
            waitFor(hasText("Tide Line")) { "sheet = $sheet" }
            onNode(hasText("Wren's Camp") and hasClickAction()).assertExists()
            onNode(hasText("Join") and hasClickAction()).assertExists()
            onNodeWithText("Send Wren a song").assertDoesNotExist()
            onNodeWithText("Play").performClick()
            waitForIdle()
            assertEquals(listOf("playAlong ${here.path} 0 ${QueueSource(SourceKind.HUDDLE, "friend:f1", "Wren")}"), graph.player.taps)
            assertEquals(1, opened)
        } finally {
            graph.close()
        }
    }

    /** The server a song file needs, each request it answers added to [asked]: a file made, a message taken. */
    private fun taking(asked: MutableStateFlow<List<HttpRequest>>) = HttpPort { request ->
        val answer = when {
            request.url.endsWith("/files/create") -> """{"file":"$FILE","parts":1,"expiresAt":4000000000000,"urls":["https://bucket.test/0"]}"""
            request.url.endsWith("/messages/send") -> "{}"
            else -> return@HttpPort HttpAnswer.Unsent
        }
        asked.update { it + request }
        HttpAnswer.Answered(201, emptyMap(), answer.encodeToByteArray())
    }

    /** The cards among [asked] as Wren's phone opens them. */
    private fun cardsToWren(asked: List<HttpRequest>): List<Card> = asked.filter { it.url.endsWith("/messages/send") }.mapNotNull { request ->
        val sealed = checkNotNull(HuddleCrypto.decode(Json.parseToJsonElement(checkNotNull(request.body).decodeToString()).jsonObject.getValue("data").jsonPrimitive.content))
        val opened = checkNotNull(HuddleCrypto.open(checkNotNull(HuddleCrypto.decode(wren.outKey)), sealed, wren.outBox.encodeToByteArray()))
        (Messages.decode(opened) as? Message.Share)?.card
    }

    /** A phone set to keep messages, so Undo is there until the test lets it go. */
    private fun keptToasts() = ToastState(object : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean) = 3_600_000L
    })

    /** Send to Wren tapped on the open sheet: nothing goes while Undo shows, then Tide's file is asked for and its card goes, once. */
    private fun ComposeUiTest.sendsTide(toasts: ToastState, asked: StateFlow<List<HttpRequest>>) {
        val row = hasContentDescription("Send to Wren") and hasClickAction()
        waitFor(row)
        onNode(row).performClick()
        // The send runs on the main queue, which Compose's own wait does not run.
        mainUntil(10.seconds) { waitForIdle(); toasts.current != null }
        assertEquals("Sent to Wren", toasts.current?.toast?.text)
        // Longer than the 6 s Undo stays by itself: a send that counts them and not the message has gone by then.
        assertFalse(mainUntil(7.seconds) { waitForIdle(); asked.value.any { it.url.endsWith("/files/create") } || cardsToWren(asked.value).isNotEmpty() }, "gone while Undo shows")
        runOnUiThread { toasts.current?.dismiss() }
        mainUntil(20.seconds) { waitForIdle(); cardsToWren(asked.value).isNotEmpty() }
        // The rest of the send runs on after its card: a second one, or a word that it failed, would come now.
        mainUntil(2.seconds) { waitForIdle(); toasts.current != null || cardsToWren(asked.value).size > 1 }
        val card = cardsToWren(asked.value).single()
        assertEquals(listOf("SONG", "Tide", FILE, "mp3"), listOf(card.kind.name, card.songs.single().title, card.file?.fileId, card.file?.ext))
        assertEquals(1, asked.value.count { it.url.endsWith("/files/create") }, "files made for one song")
        assertNull(toasts.current?.toast?.text, "said after it went")
    }

    @Test
    fun aSongPickedForAFriendFromTheirMenuGoesToThemWithItsFileOnceUndoIsGone() {
        FileSystem.SYSTEM.write(own.songs / "Tide.mp3") { writeUtf8("Tide") }
        own.start()
        runComposeUiTest {
            val asked = MutableStateFlow(emptyList<HttpRequest>())
            val graph = OfflineGraph(taking(asked), HuddleState(name = "Auk", friends = listOf(wren), self = "s-auk"))
            val toasts = keptToasts()
            var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.Menu(wren.id))
            val nav = Navigator(NavState.start(DockTab.LIBRARY))
            try {
                setContent {
                    CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides graph, LocalNavigator provides nav) {
                        LyrifyTheme { HuddleSheetsHost(sheet, rememberUpdatedState(LedgerState()), onPlayer = {}, onPage = {}) { sheet = it } }
                    }
                }
                waitFor(hasText("Remove from Huddle"))
                onNodeWithText("Send Wren a song").performClick()
                val tide = hasContentDescription("Tide, ", substring = true) and hasClickAction()
                waitFor(tide) { "sheet = $sheet" }
                onNode(tide).performClick()
                sendsTide(toasts, asked)
                assertNull(sheet)
            } finally {
                graph.close()
            }
        }
    }

    @Test
    fun aSongsOwnSheetSendsItToAFriendWithItsFileOnceUndoIsGone() {
        FileSystem.SYSTEM.write(own.songs / "Tide.mp3") { writeUtf8("Tide") }
        own.start()
        runComposeUiTest {
            val asked = MutableStateFlow(emptyList<HttpRequest>())
            val graph = OfflineGraph(taking(asked), HuddleState(name = "Auk", friends = listOf(wren), self = "s-auk"))
            val toasts = keptToasts()
            try {
                setContent {
                    CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides graph) {
                        IosApp()
                    }
                }
                skipSetup()
                val more = hasContentDescription("More for Tide") and onScreen
                waitFor(more)
                onNode(more).performClick()
                waitFor(hasText("Song info"))
                onNodeWithText("Send to a friend").performClick()
                sendsTide(toasts, asked)
            } finally {
                graph.close()
            }
        }
    }

    @Test
    fun aSongPickedForAFriendThatIsGoneSaysSoAndTheSongPickerIsBack() = runComposeUiTest {
        val songs = listOf("Tide", "Glass").map { Song(SongRef("kjb-docs:/$it.mp3"), it, "Kit", null, null, 200_000, null, null, null, null, "", null, null, 4_000_000, "audio/mpeg") }
        val made = OfflineGraph(state = HuddleState(name = "Auk", friends = listOf(wren), self = "s-auk"))
        val here = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(songs, Settings())))
        val graph = object : UiGraph by made {
            override val library = here
        }
        val toasts = keptToasts()
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.SendTo(wren.id))
        try {
            setContent {
                CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides graph) {
                    LyrifyTheme { HuddleSheetsHost(sheet, rememberUpdatedState(LedgerState()), onPlayer = {}, onPage = null) { sheet = it } }
                }
            }
            val tide = hasContentDescription("Tide, Kit", substring = true) and hasClickAction()
            waitFor(tide)
            onNode(tide).performClick()
            waitFor(hasContentDescription("Send to Wren") and hasClickAction())
            runOnUiThread { here.value = LibraryState.Ready(Library.of(songs.filter { it.title == "Glass" }, Settings())) }
            mainUntil(10.seconds) { waitForIdle(); toasts.current != null }
            assertEquals("The song isn't on your phone any more.", toasts.current?.toast?.text)
            waitFor(hasContentDescription("Glass, Kit", substring = true) and hasClickAction())
            assertEquals(HuddleSheet.SendTo(wren.id), sheet)
        } finally {
            made.close()
        }
    }

    @Test
    fun joinInAFriendsSheetJoinsTheirCampAndOpensThePlayer() = runComposeUiTest {
        val graph = OfflineGraph(campServer(), HuddleState(name = "Auk", friends = listOf(wren), self = "s-auk"))
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.Peek(wren.id))
        var opened = 0
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        try {
            runBlocking { graph.camp.received(wren, invite()) }
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides nav) {
                    LyrifyTheme { HuddleSheetsHost(sheet, rememberUpdatedState(LedgerState()), onPlayer = { opened++ }, onPage = {}) { sheet = it } }
                }
            }
            waitFor(hasText("Join") and hasClickAction()) { "sheet = $sheet" }
            onNode(hasText("Join") and hasClickAction()).performClick()
            // That the shell then opens the player, Library's Join holds (PlayerShellIosTest).
            waitUntil("Join asks for the player", 5_000) { opened > 0 }
            assertEquals(listOf(CampPhase.JOINING, CAMP, 1, null), graph.camp.view.value.let { listOf(it.phase, it.campId, opened, sheet) })
        } finally {
            graph.close()
        }
    }

    @Test
    fun aCampsBarMessageAndRecapShowInTheShellAndBackClosesTheRecap() = runComposeUiTest {
        val clockAsked = MutableStateFlow(emptyList<Long>())
        val graph = OfflineGraph(
            campServer { clockAsked.update { it + now() } },
            HuddleState(name = "Auk", friends = listOf(wren), self = "s-auk"),
        )
        val camp = graph.camp
        val state = Message.CampState(
            "m2", now(), CAMP, seq = 1, serverMs = now(), positionMs = 0, playing = true, song = tide, hash = "h-tide", autoSend = false,
            members = listOf(CampMember("Auk", CampMemberState.LISTENING, self = "s-auk")),
        )
        val back = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(back) }
        }
        val dock = hasContentDescription("Library") and isSelectable()
        // A Camp listens once it has a state and three clock samples that agree, asked 125 ms apart: few or late ones here
        // are a slow Mac, many in time are samples that do not agree.
        fun waitToListen() = try {
            waitUntil(timeoutMillis = 5_000) { camp.view.value.phase == CampPhase.LISTENING }
        } catch (_: ComposeTimeoutException) {
            val view = camp.view.value
            val asked = clockAsked.value
            fail("still ${view.phase}, a state there: ${view.state != null}, a clock sample kept: ${camp.serverNow() != null}, the clock asked ${asked.size} times, ms after the first: ${asked.map { it - asked.first() }}, now ${now() - (asked.firstOrNull() ?: now())}")
        }
        try {
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigationEventDispatcherOwner provides owner) {
                    IosApp()
                }
            }
            skipSetup()
            runBlocking {
                camp.received(wren, invite())
                assertTrue(camp.join(CAMP))
                camp.received(wren, state)
            }
            waitToListen()
            onNodeWithText("Camp with Wren is playing").assertDoesNotExist()
            runBlocking { assertTrue(camp.stepOut(StepOut.OWN)) }
            waitFor(hasText("Camp with Wren is playing"))
            onNodeWithText("Rejoin").performClick()
            waitToListen()
            waitForIdle()
            onNodeWithText("Camp with Wren is playing").assertDoesNotExist()

            runBlocking {
                assertTrue(graph.campLog.keepCamp(CampVisit(CAMP, now() - 600_000, hosted = false, endedAt = now(), lastSeen = now())))
                camp.received(wren, state.copy(id = "m3", seq = 2, ended = true))
            }
            waitFor(hasText("The Camp ended."))
            onNodeWithText("See the recap").performClick()
            val kept = "Everything else from this Camp is deleted. Only this recap is kept. It stays on your phone."
            waitFor(hasText(kept))
            waitForIdle()
            onNode(dock).assertDoesNotExist()
            // No Insights on the iPhone yet (u-plan.md 8.1), so no way there.
            onNodeWithText("Relive it in Insights").assertDoesNotExist()
            back.backCompleted()
            waitFor(dock)
            waitForIdle()
            onNodeWithText(kept).assertDoesNotExist()
        } finally {
            graph.close()
        }
    }

    @Test
    fun yourYesToACardsSongIsKeptUnderTheSongsPlaceInKjbsFolder() = runComposeUiTest {
        // A path in the app's container would be another song's after a reinstall (FolderSource).
        val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
        val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-process-${Random.nextLong().toULong()}"
        val music = folder / "Documents"
        val file = music / "Music" / "Harbour Glass" / "01 Tide Line.mp3"
        FileSystem.SYSTEM.createDirectories(checkNotNull(file.parent))
        FileSystem.SYSTEM.write(file) { writeUtf8("mp3") }
        val source = FolderSource(FileSystem.SYSTEM, music, { _, song, _ -> TagsRead.Read(song.copy(title = tide.title, artist = tide.artist, album = tide.album, durationMs = tide.durationMs)) }, emptyFlow())
        val here = assertIs<SongsRead.Songs>(source.read()).songs
        // Longer than the copy here, so KJB asks.
        val played = tide.copy(durationMs = tide.durationMs + 14_000)
        keepHuddle(folder, HuddleState(name = "Auk", friends = listOf(wren), plays = listOf(FriendPlay(wren.id, now(), played))))
        runBlocking { IosHuddleGraph.close() }
        try {
            IosHuddleGraph.graph({ folder }, plist::get, { Offline }) { false }
            // The process's graph but for the library (I4).
            val graph = object : UiGraph by IosUiGraph {
                override val cardMatcher: StateFlow<CardMatcher?> = MutableStateFlow(CardMatcher(here))
            }
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                    LyrifyTheme { HuddleSheetsHost(HuddleSheet.Peek(wren.id), rememberUpdatedState(LedgerState()), onPlayer = {}, onPage = null) {} }
                }
            }
            waitFor(hasText("Is this the song?"))
            onNodeWithText("Yes").performClick()
            val kept = folder / "datastore" / "card-answers.json"
            waitUntil(timeoutMillis = 5_000) { FileSystem.SYSTEM.exists(kept) }
            val answer = Json.parseToJsonElement(FileSystem.SYSTEM.read(kept) { readUtf8() }).jsonObject.getValue("answers").jsonArray.single().jsonObject
            val path = answer.getValue("path").jsonPrimitive.content
            assertEquals("kjb-docs:/Music/Harbour Glass/01 Tide Line.mp3", path)
            assertTrue(answer.getValue("yes").jsonPrimitive.boolean)
            assertEquals(FileSystem.SYSTEM.canonicalize(file), source.fileOf(SongRef(path))?.let(FileSystem.SYSTEM::canonicalize))
        } finally {
            runBlocking { IosHuddleGraph.close() }
            FileSystem.SYSTEM.deleteRecursively(folder)
        }
    }

    private fun now() = Clock.System.now().toEpochMilliseconds()

    /** Wren's Camp, free to join. */
    private fun invite() = Message.CampSignal("m1", now(), CAMP, CampSignalType.INVITE, song = tide, startedAt = now(), join = CampJoin.FREE)

    @Test
    fun theIphoneAsksToNotifyOnlyWhileIosHasNotAsked() {
        // U2h-a council r1 G: each of iOS's answers, and none at all.
        val answers = listOf(UNAuthorizationStatusNotDetermined, UNAuthorizationStatusDenied, UNAuthorizationStatusAuthorized, UNAuthorizationStatusProvisional, UNAuthorizationStatusEphemeral, null)
        assertEquals(listOf(true, false, false, false, false, false), answers.map(::undecided))
        assertEquals(listOf(false, true, false, false, false, false), answers.map(::refused), "Settings says so only after a no")
    }

    @Test
    fun theIphoneAsksToNotifyOnceWithTheFirstFriendThereAndNotBefore() = runComposeUiTest {
        // The server a joined invite needs: a yes to it.
        val graph = OfflineGraph(
            { request -> if (request.url.endsWith("/invites/accept")) HttpAnswer.Answered(200, emptyMap(), "{}".encodeToByteArray()) else HttpAnswer.Unsent },
            HuddleState(name = "Auk"),
        )
        try {
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                    IosApp()
                }
            }
            skipSetup()
            // Huddle's page, so its state is read by now.
            onNode(hasContentDescription("Huddle") and SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).performClick()
            waitFor(hasText("Invite a friend"))
            waitForIdle()
            assertEquals(0, graph.noticeAsks, "with no friend")
            val wren = runBlocking { assertIs<Accepted.Joined>(graph.huddle.accept(checkNotNull(graph.huddle.parse(inviteLink("Wren"))))) }.friend
            // The mark the ask stores makes KJB look again.
            runCatching { waitUntil(timeoutMillis = 10_000) { graph.noticeLooks > 0 } }
            waitForIdle()
            val looks = graph.noticeLooks
            assertTrue(looks > 0, "looked again for the stored mark")
            assertEquals(1, graph.noticeAsks, "with Wren there")
            // So does a friend where there was none.
            runBlocking { assertTrue(graph.huddle.remove(wren.id)) }
            waitFor(hasText("Your Huddle has room for friends"))
            runBlocking { assertIs<Accepted.Joined>(graph.huddle.accept(checkNotNull(graph.huddle.parse(inviteLink("Kit"))))) }
            runCatching { waitUntil(timeoutMillis = 10_000) { graph.noticeLooks > looks } }
            waitForIdle()
            assertTrue(graph.noticeLooks > looks, "looked again for Kit")
            assertEquals(1, graph.noticeAsks, "with Kit there after Wren")
        } finally {
            graph.close()
        }
    }

    @Test
    fun shareLinkSaysNoWhereIosWouldShowNothing() {
        // U2h-a council r1 K: the test binary has no window, so only the refusals can be shown here.
        assertFalse(shareFrom({ null }, listOf("https://kjb-huddle.test/i#code")), "no window")
        assertFalse(shareFrom({ UIViewController() }, listOf("https://kjb-huddle.test/i#code")), "a controller in no window")
    }

    internal companion object {
        const val CAMP = "Y2FtcC1vbmUtMTIzNDU2Nw"
        const val FILE = "ZmlsZS1vbmUtMTIzNDU2Nw"

        val wren = Friend("f1", "Wren", "out-f1", "in-f1", "A".repeat(43) + "=", "A".repeat(43) + "=", "join-f1", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val tide = CardSong("Tide Line", "Kit Calloway", "Harbour Glass", 201_000)
    }
}

/** Waits up to [timeout] for a node [matching]; else fails with [why] and the whole screen, so one run tells the cause. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.waitFor(matching: SemanticsMatcher, timeout: Long = 10_000, why: () -> String = { "" }) {
    try {
        waitUntil(timeoutMillis = timeout) { onAllNodes(matching).fetchSemanticsNodes().isNotEmpty() }
    } catch (_: ComposeTimeoutException) {
        fail("${matching.description} never showed ${why()}\n${onAllNodes(isRoot()).printToString(maxDepth = Int.MAX_VALUE)}")
    }
}

/** A Huddle with [state] already kept in KJB's [folder], as a launch reads huddle.json. */
internal fun keepHuddle(folder: Path, state: HuddleState) {
    FileSystem.SYSTEM.createDirectories(folder / "huddle")
    FileSystem.SYSTEM.write(folder / "huddle" / "huddle.json") { writeUtf8(HuddleJson.encode(state)) }
}

/** Whether the [folder]'s huddle.json can be read, as after and before the iPhone's first unlock. */
@OptIn(ExperimentalForeignApi::class)
internal fun allowHuddle(folder: Path, read: Boolean) = assertEquals(0, chmod((folder / "huddle" / "huddle.json").toString(), if (read) 0x180u else 0u)) // 0600

/** An invite from [name], as their KJB makes its link. */
internal fun inviteLink(name: String) = SecureRandom().let { random ->
    Invites.link("kjb-huddle.test", Invite(HuddleCrypto.keyPair(random).public, ByteArray(Invites.TOKEN_BYTES) { it.toByte() }, name, null), random)
}

/** No network: every request goes nowhere. */
internal object Offline : HttpPort {
    override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent
}

/**
 * The server a Camp needs: its clock, [clockAsked] told of each look at it, and a yes to each message. The clock is in ms
 * with a fraction, as Huddle's (samples in whole ms can contradict each other when an answer takes far less than one), and
 * keeps pace with this phone's own: a date being corrected runs off it, and samples that short contradict each other then too.
 */
internal fun campServer(clockAsked: () -> Unit = {}): HttpPort {
    val serverAhead = Clock.System.now().toEpochMilliseconds() * 1_000_000 - sinceBootNanos()
    return HttpPort { request ->
        when {
            request.url.endsWith("/clock") -> {
                clockAsked()
                val at = serverAhead + sinceBootNanos()
                HttpAnswer.Answered(200, emptyMap(), "{\"now\":${at / 1_000_000}.${(at % 1_000_000).toString().padStart(6, '0')}}".encodeToByteArray())
            }
            request.url.endsWith("/messages/send") -> HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray())
            else -> HttpAnswer.Unsent
        }
    }
}

/** No live link: a socket that never opens, so Huddle in front reaches no host; any address but [host]'s is kept in [stray]. */
internal class Unopened(private val host: String) : SocketPort {
    private val lock = NSLock()
    private var strayUrl: String? = null

    val stray: String? get() = lock.withLock { strayUrl }

    override fun open(url: String, headers: Map<String, String>, subprotocol: String, events: SocketEvents): SocketLink {
        if (url != "wss://$host/ws") lock.withLock { strayUrl = strayUrl ?: url }
        return object : SocketLink {
            override fun send(text: String) = false

            override fun close(code: Int) = Unit

            override fun cancel() = Unit
        }
    }

    private fun <T> NSLock.withLock(block: () -> T): T {
        lock()
        try {
            return block()
        } finally {
            unlock()
        }
    }
}

/**
 * The iPhone's graph over a Huddle graph of its own in a new folder, offline: the process's graph reads Info.plist's
 * host, which a test binary has none of, and lives as long as the process.
 */
internal class OfflineGraph(
    http: HttpPort = Offline,
    state: HuddleState? = null,
    override val shareSheet: ShareSheet = IosUiGraph.shareSheet,
    cardMatcher: StateFlow<CardMatcher?>? = null,
    /** Its huddle.json can't be read until [unlock], as before the iPhone's first unlock. */
    locked: Boolean = false,
) : UiGraph by IosUiGraph {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-ui-${Random.nextLong().toULong()}"
    private val sockets = Unopened("kjb-huddle.test")
    private val made = run {
        state?.let { keepHuddle(folder, it) }
        if (locked) allowHuddle(folder, read = false)
        IosHuddleGraph(folder, folder / "Documents", IosLibraryGraph.graph { folder / "Documents" }, flowOf(Settings()), flowOf(emptyList()), "kjb-huddle.test", "kjb.test", "4.6.0", http, sockets)
    }

    override val cardMatcher = cardMatcher ?: made.matcher

    /** The iPhone's own asks UIKit's app for its player, and a test binary has none. */
    override val player = FakePlayer()

    override val output = MutableStateFlow(OutputKey.SPEAKER)

    override val extras = PlayerExtras(object : SongStateStorage {
        override suspend fun load() = SongState()
        override suspend fun save(state: SongState) = true
    }, CoroutineScope(Dispatchers.Unconfined))

    override val books = BookStore(object : BookStorage {
        override suspend fun load() = BookState()
        override suspend fun save(state: BookState) = true
    }, CoroutineScope(Dispatchers.Unconfined))

    /** Compose's tests have no place for a UIView, so a box stands for Apple's button. */
    override val outputButton: @Composable (Modifier, Color) -> Unit = { modifier, tile -> Box(modifier.background(tile).semantics { contentDescription = "AirPlay" }) }

    override val huddle get() = made.huddle

    override val camp get() = made.camp

    override val campLog get() = made.history

    override val songFiles get() = made.files

    override val unmetered get() = made.unmetered

    override fun answerDownload(song: CardSong, path: String, yes: Boolean) = made.answer(song, path, yes)

    /** Times KJB asked to notify; never iOS itself, whose notification centre ends a process with no app bundle, as the tests' is. */
    var noticeAsks = 0
        private set

    /** Times KJB asked whether iOS has its answer: each look of the ask to notify once its mark is stored. */
    var noticeLooks = 0
        private set

    // As iOS answers until its question is.
    override suspend fun noticesUndecided() = true.also { noticeLooks++ }

    override suspend fun noticesRefused() = false

    @Composable
    override fun rememberNoticeAsk(): () -> Unit = { noticeAsks++ }

    fun unlock() = allowHuddle(folder, read = true)

    fun close() = runBlocking {
        made.close()
        IosLibraryGraph.close()
        FileSystem.SYSTEM.deleteRecursively(folder)
        assertNull(sockets.stray, "a socket was asked for an address that is not the stand-in's")
    }
}

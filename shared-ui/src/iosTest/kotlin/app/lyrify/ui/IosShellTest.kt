package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.data.LedgerState
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HttpAnswer
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HttpRequest
import app.lyrify.huddle.HuddleJson
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Invites
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.huddle.Messages
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.LibraryTabSetting
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import platform.UIKit.UIViewController
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNAuthorizationStatusProvisional
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.fail
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The iPhone's features, and its shell after onboarding: the bottom bar and its tabs, the pages their rows open, the songs in KJB's folder, Add music and Huddle. */
@OptIn(ExperimentalTestApi::class)
class IosShellTest {
    private val own = OwnSettings(library = true)
    private val offline = OfflineGraph()

    /** Library's pager also places the tabs beside the one shown, off the screen. */
    private val onScreen = SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() {
        offline.close()
        own.close()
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
        // Changed on purpose (U2h-a): Huddle is on; its Camp (U2h-b), song picker (U4b) and photos (U2h-c) are not yet.
        assertEquals(listOf("huddle"), Regex("""(\w+)=true""").findAll(IosUiGraph.features.toString()).map { it.groupValues[1] }.toList(), IosUiGraph.features.toString())
    }

    @Test
    fun theIphoneTakesHuddleAndItsIdleCampFromItsGraphAndPlaysNothing() {
        // The process's graph as KJB's launch makes it, here over a folder of its own and offline, let go and deleted after.
        val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
        val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-process-${Random.nextLong().toULong()}"
        runBlocking { IosHuddleGraph.close() }
        try {
            val made = IosHuddleGraph.graph({ folder }, plist::get, { Offline }) { false }
            assertSame(made.huddle, IosUiGraph.huddle)
            assertSame(made.camp, IosUiGraph.camp)
            assertSame(made.history, IosUiGraph.campLog)
            assertNull(IosUiGraph.player.ui.value)
            assertNull(IosUiGraph.player.campPick.value)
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
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitForIdle()
        onNode(hasContentDescription("Library") and isSelectable()).assertIsSelected()
        for (tab in listOf("Playlists", "Search", "Library")) {
            onNode(hasContentDescription(tab) and isSelectable()).performClick()
            waitForIdle()
            onNode(hasContentDescription(tab) and isSelectable()).assertIsSelected()
        }
        // Changed on purpose (U4b council r1): Tools was a header over nothing. Nor is it a button in Library's top bar.
        for (tab in listOf("Downloads", "Tools")) onNodeWithContentDescription(tab).assertDoesNotExist()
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
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitForIdle()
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
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        val back = hasContentDescription("Back") and onScreen
        val song = hasContentDescription("Made-up", substring = true) and onScreen
        // Everything to tap in the list shown but the songs, which play, and its headers' own buttons.
        val rows = hasClickAction() and hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)) and !hasContentDescription("Made-up", substring = true) and
            !hasContentDescription("Play") and !hasContentDescription("Shuffle") and !hasContentDescription("Sort by", substring = true) and !hasText("View all") and onScreen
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
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        waitForIdle()
        val nav = checkNotNull(newestNavigator)
        val before = nav.state
        for (page in listOf(Page.Settings(), Page.Queues, Page.ForYou, Page.Listening, Page.Trash)) {
            runOnUiThread { nav.open(page) }
            waitForIdle()
            assertEquals(before, nav.state, "$page")
        }
        onNode(hasContentDescription("Playlists") and isSelectable()).assertIsSelected()
    }

    @Test
    fun aRestoredPageTheIphoneHasNoScreenForIsLeftOut() = runComposeUiTest {
        coverPort = IosCovers
        var registry by mutableStateOf<SaveableStateRegistry?>(SaveableStateRegistry(null) { true })
        setContent {
            registry?.let { saved ->
                CompositionLocalProvider(LocalSaveableStateRegistry provides saved, LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                    IosApp(DisplaySettings.DEFAULT_DOCK)
                }
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        waitForIdle()
        val here = checkNotNull(newestNavigator).state
        // The shell's own saved state, but for Settings on top, as a KJB that had its screen would have kept it.
        var changed = 0
        val kept = runOnUiThread { checkNotNull(registry).performSave() }.mapValues { (_, values) ->
            values.map { if (it == here.encode()) here.open(Page.Settings()).encode().also { changed++ } else it }
        }
        assertEquals(1, changed)
        runOnUiThread { registry = null }
        waitForIdle()
        runOnUiThread { registry = SaveableStateRegistry(kept) { true } }
        waitForIdle()
        assertEquals(here, checkNotNull(newestNavigator).state)
        onNode(hasContentDescription("Playlists") and isSelectable()).assertIsSelected()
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
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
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
                    IosApp(DisplaySettings.DEFAULT_DOCK)
                }
            }
            waitForIdle()
            onNodeWithText("Get started").performClick()
            waitForIdle()
            onNodeWithText("Skip tour").performClick()
            for (name in listOf("Tide", "Glass")) waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("$name, No artist", substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithContentDescription("More options").performClick()
            waitFor(hasText("Add music"))
            onNodeWithText("Add music").performClick()
            waitFor(hasText("From Files"))
        }
    }

    @Test
    fun addMusicOpensFromTheMenuOnEveryTabOfLibrary() {
        val tide = Song(SongRef("Music/Tide.mp3"), "Made-up Tide", "Wren", null, null, 200_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        val graph = object : UiGraph by offline {
            override val library = MutableStateFlow(LibraryState.Ready(Library.of(listOf(tide), Settings())))
        }
        // A shell for each: Add music's sheet stays open at the end.
        for (tab in listOf("Songs", "Playlists", "Albums", "Artists", "Folders")) runComposeUiTest {
            coverPort = IosCovers
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                    IosApp(DisplaySettings.DEFAULT_DOCK)
                }
            }
            waitForIdle()
            onNodeWithText("Get started").performClick()
            waitForIdle()
            onNodeWithText("Skip tour").performClick()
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
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitFor(hasText("Add songs to the KJB folder in the Files app."))
        onNode(hasText("Add music") and hasClickAction()).performClick()
        waitFor(hasText("From Files"))
        onNodeWithText("From your Music app").assertExists()
    }

    @Test
    fun aSongCopiedInIsThereOnceAnyPageOfTheLibraryIsOpened() = runComposeUiTest {
        coverPort = IosCovers
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitFor(hasText("No songs yet"))
        onNode(hasContentDescription("Playlists") and isSelectable()).performClick()
        waitForIdle()
        // Past the library's own next look (3 s after a change), which would find the song too.
        fun copyIn(name: String) {
            val since = TimeSource.Monotonic.markNow()
            waitUntil(timeoutMillis = 10_000) { since.elapsedNow() > 5.seconds }
            FileSystem.SYSTEM.write(own.songs / "$name.mp3") { writeUtf8(name) }
        }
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
    fun theBarLeavesOffEveryTabSwitchedOnThatTheGraphHasNoFeatureFor() = runComposeUiTest {
        // Settings > Bottom bar on Android can switch on Downloads and Insights; a settings.json restored here keeps them.
        val dock = DockTab.entries.map { DockItemSetting(it, shown = it in setOf(DockTab.LIBRARY, DockTab.QUEUES, DockTab.DOWNLOADS, DockTab.INSIGHTS)) }
        var graph by mutableStateOf<UiGraph>(offline)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                IosApp(dock)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitForIdle()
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
        fun kept() = if (FileSystem.SYSTEM.exists(own.file)) SettingsJson.decode(FileSystem.SYSTEM.read(own.file) { readUtf8() }) else null
        runCatching { waitUntil(timeoutMillis = 5_000) { shown?.nav?.setupDone == true && kept() == shown || toasts.current != null } }
            .onFailure { if (it !is ComposeTimeoutException) throw it }
        assertNull(toasts.current?.toast)
        assertEquals(true, shown?.nav?.setupDone)
        assertEquals(shown, kept())
    }

    @Test
    fun theIphoneHasNoSongFilesYetSoAFriendsSongAsksNoOneAndSaysSo() = runComposeUiTest {
        // u-plan.md D4: the iPhone's song files go nowhere until U2h-b and its matcher is not made. The wait ends in an
        // assertion. Changed on purpose (U2h-a): its Huddle and Camp are read now, so no longer fail.
        val toasts = ToastState()
        val wren = Friend("f1", "Wren", "out-f1", "in-f1", "ok", "ik", "join-f1", addedAt = 1, level = 2)
        var matcher: CardMatcher? = null
        var read = false
        setContent {
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides IosUiGraph) {
                LyrifyTheme {
                    matcher = rememberCardMatcher()
                    read = true
                    FriendSongButton(wren, CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000), PeekOffer.Missing, CopyState.Offer, onPlay = {})
                }
            }
        }
        onNodeWithText("Get Wren's copy").performClick()
        runCatching { waitUntil(timeoutMillis = 5_000) { toasts.current != null } }
        assertEquals("Couldn't reach Huddle. Check your connection and try again.", toasts.current?.toast?.text)
        assertTrue(read)
        assertNull(matcher)
    }

    @Test
    fun huddleOpensFromAHeaderOnItsNameStepAndANameShowsTheEmptyHuddleWithNoCampToStart() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitForIdle()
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
    fun aPasteTheIphoneRefusesSaysThereIsNoInviteToPaste() = runComposeUiTest {
        // The test binary has no pasteboard server, so iOS gives nothing, as when Allow Paste is refused.
        assertNull(clipText())
        assertTrue(runBlocking { offline.huddle.setName("Auk") })
        val toasts = ToastState()
        setContent {
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides offline) {
                IosApp(DisplaySettings.DEFAULT_DOCK)
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitForIdle()
        onNode(hasContentDescription("Huddle") and SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).performClick()
        waitFor(hasText("Your Huddle has room for friends"))
        // The empty Huddle's own Paste invite, as the menu's does.
        onNodeWithText("Paste invite").performClick()
        runCatching { waitUntil(timeoutMillis = 5_000) { toasts.current != null } }
        assertEquals("No invite on your clipboard. Copy the link your friend sent, then try again.", toasts.current?.toast?.text)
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
                    IosApp(DisplaySettings.DEFAULT_DOCK)
                }
            }
            waitForIdle()
            onNodeWithText("Get started").performClick()
            waitForIdle()
            onNodeWithText("Skip tour").performClick()
            waitForIdle()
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
    fun aFriendsMenuAndSheetOfferNoCampNoSongToSendNoJoinAndNoPlay() = runComposeUiTest {
        // U2h-a council r1 J: the iPhone has no Camp, song files or player yet, so neither of a friend's sheets offers them.
        val wren = Friend("f1", "Wren", "out-f1", "in-f1", "ok", "ik", "join-f1", addedAt = 1, level = Messages.LEVEL)
        val tide = CardSong("Tide Line", "Kit Calloway", "Harbour Glass", 201_000)
        val graph = OfflineGraph(state = HuddleState(name = "Auk", friends = listOf(wren), plays = listOf(FriendPlay(wren.id, 1_700_000_000_000, tide))))
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.Menu(wren.id))
        // The shell's navigator, as IosApp provides it: the sheets' Camp host reads it.
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        coverPort = IosCovers
        val offered = listOf("Start a Camp with Wren", "Send Wren a song", "Join", "Play")
        try {
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides nav) {
                    LyrifyTheme { HuddleSheetsHost(sheet, rememberUpdatedState(LedgerState()), onPlayer = {}, onPage = {}) { sheet = it } }
                }
            }
            waitFor(hasText("Remove from Huddle")) { "sheet = $sheet" }
            offered.forEach { onNode(hasText(it) or hasContentDescription(it)).assertDoesNotExist() }

            sheet = HuddleSheet.Peek(wren.id)
            waitFor(hasText("Tide Line")) { "sheet = $sheet" }
            offered.forEach { onNode(hasText(it) or hasContentDescription(it)).assertDoesNotExist() }
        } finally {
            graph.close()
        }
    }

    /** Waits up to 10 s for a node [matching]; else fails with [why] and the whole screen, so one run tells the cause. */
    private fun ComposeUiTest.waitFor(matching: SemanticsMatcher, why: () -> String = { "" }) {
        try {
            waitUntil(timeoutMillis = 10_000) { onAllNodes(matching).fetchSemanticsNodes().isNotEmpty() }
        } catch (_: ComposeTimeoutException) {
            fail("${matching.description} never showed ${why()}\n${onAllNodes(isRoot()).printToString()}")
        }
    }

    @Test
    fun theIphoneAsksToNotifyOnlyWhileIosHasNotAsked() {
        // U2h-a council r1 G: each of iOS's answers, and none at all.
        val answers = listOf(UNAuthorizationStatusNotDetermined, UNAuthorizationStatusDenied, UNAuthorizationStatusAuthorized, UNAuthorizationStatusProvisional, UNAuthorizationStatusEphemeral, null)
        assertEquals(listOf(true, false, false, false, false, false), answers.map(::undecided))
    }

    @Test
    fun shareLinkSaysNoWhereIosWouldShowNothing() {
        // U2h-a council r1 K: the test binary has no window, so only the refusals can be shown here.
        assertFalse(shareFrom({ null }, listOf("https://kjb-huddle.test/i#code")), "no window")
        assertFalse(shareFrom({ UIViewController() }, listOf("https://kjb-huddle.test/i#code")), "a controller in no window")
    }
}

/** No network: every request goes nowhere. */
internal object Offline : HttpPort {
    override suspend fun exchange(request: HttpRequest): HttpAnswer = HttpAnswer.Unsent
}

/**
 * The iPhone's graph over a Huddle graph of its own in a new folder, offline: the process's graph reads Info.plist's
 * host, which a test binary has none of, and lives as long as the process.
 */
internal class OfflineGraph(http: HttpPort = Offline, state: HuddleState? = null, override val shareSheet: ShareSheet = IosUiGraph.shareSheet) : UiGraph by IosUiGraph {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-ui-${Random.nextLong().toULong()}"
    private val made = run {
        // A Huddle with [state] already kept, as a launch reads huddle.json.
        state?.let { kept ->
            FileSystem.SYSTEM.createDirectories(folder / "huddle")
            FileSystem.SYSTEM.write(folder / "huddle" / "huddle.json") { writeUtf8(HuddleJson.encode(kept)) }
        }
        IosHuddleGraph(folder, "kjb-huddle.test", "kjb.test", "4.6.0", http)
    }

    override val huddle get() = made.huddle

    override val camp get() = made.camp

    override val campLog get() = made.history

    fun close() = runBlocking {
        made.close()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }
}

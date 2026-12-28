package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.Chapter
import app.lyrify.books.bookSource
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Message
import app.lyrify.huddle.Received
import app.lyrify.huddle.RecapSong
import app.lyrify.library.Deleted
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SongsTabSource
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockItemSetting
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.sinceBootNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/**
 * KJB's own player in the iPhone's shell (U3h): a tap plays, the Now bar, the player's page, lyrics, the queues and the
 * books. The player is made up, over the model both phones play by ([OwnPlayerPort]): the one that makes sound asks
 * UIKit's app, which a test binary has none of, so PlayerStartTest.swift has it.
 */
@OptIn(ExperimentalTestApi::class)
class PlayerShellIosTest {
    private val own = OwnSettings(library = true)

    private fun song(path: String, title: String, artist: String, album: String?, durationMs: Long) =
        Song(SongRef(path), title, artist, album, null, durationMs, null, null, null, null, path.substringBeforeLast('/') + "/", null, null, 4_000_000, "audio/mpeg")

    private val tide = song("Music/Tide Line.mp3", "Tide Line", "Kit Calloway", "Harbour Glass", 201_000)
    private val lantern = song("Music/Paper Lantern.mp3", "Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val bell = song("Music/Bell Buoy.mp3", "Bell Buoy", "Rook Tern", "Low Water", 180_000)
    private val orchard = song("Stories/Quiet Orchard.m4b", "Quiet Orchard", "Auk Tern", null, 18_000_000)
    private var music = listOf(tide, lantern, bell)
    private var songs = Library.of(music + orchard, Settings())
    private val library = MutableStateFlow<LibraryState>(LibraryState.Ready(songs))

    /** Placed, and not off the side: Library's pager also places the tabs beside the one shown. */
    private val onScreen = SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }
    private val inPlayer = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Player")) and onScreen

    /** Says it plays as soon as it is asked to, from the queue's place. */
    private inner class Plays(books: BookStore, scope: CoroutineScope) : OwnPlayerPortTest.Port(
        PlayerCore(OwnPlayerPortTest.Files(QueueBook()), scope, wall = { Clock.System.now().toEpochMilliseconds() }, random = Random(7)),
        songs, scope, books, MutableStateFlow(CampView()), MutableStateFlow(null), suggests = false,
    ) {
        override fun play() {
            super.play()
            hears(playing = true)
        }

        override fun pause() {
            super.pause()
            hears(playing = false)
        }

        private fun hears(playing: Boolean) {
            val queue = checkNotNull(book.value.current)
            says(Transport(connected = true, playing, queue.current?.uid, queue.positionMs, at = sinceBootNanos() / 1_000_000))
        }
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private var kept = BookState()
    private val store by lazy {
        BookStore(object : BookStorage {
            override suspend fun load() = kept
            override suspend fun save(state: BookState) = true
        }, scope)
    }
    private val player by lazy { Plays(store, scope) }

    /** What the shell asks of the iPhone's features, changed. */
    private var features by mutableStateOf<(UiFeatures) -> UiFeatures>({ it })
    private var made: OfflineGraph? = null

    private fun graph(huddle: HuddleState? = null, lists: List<Playlist> = emptyList(), http: HttpPort = Offline): UiGraph {
        val offline = OfflineGraph(http, huddle, cardMatcher = MutableStateFlow(CardMatcher(music))).also { made = it }
        return object : UiGraph by offline {
            override val features get() = this@PlayerShellIosTest.features(offline.features)
            override val library = this@PlayerShellIosTest.library
            override val player = this@PlayerShellIosTest.player
            override val extras = this@PlayerShellIosTest.player.extras
            override val books = store
            override val chaptersFailed = MutableStateFlow(emptySet<String>())
            override val playlists = object : PlaylistStore by IosUiGraph.playlists {
                override val state = MutableStateFlow(PlaylistsState(playlists = lists))
            }
        }
    }

    @BeforeTest
    fun open() {
        coverPort = IosCovers
        library.value = LibraryState.Ready(songs)
        start()
    }

    /** Past onboarding and the tour, with the player's hints said, which would come over what is looked at. */
    private fun start(display: DisplaySettings = DisplaySettings(), tourSeen: Boolean = true) =
        own.start(SettingsJson.encode(Settings(display = display).let { it.copy(nav = it.nav.copy(setupDone = true, tourSeen = tourSeen), playerUi = it.playerUi.copy(flipHintShown = true, recentQueueHintShown = true)) }))

    @AfterTest
    fun close() {
        made?.close()
        own.close()
    }

    private var launch by mutableStateOf(0)

    private fun ComposeUiTest.show(graph: UiGraph) {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                key(launch) { IosApp() }
            }
        }
        waitFor(hasContentDescription("Library") and isSelectable())
    }

    /** Shows the shell; the phone's left edge, where a back swipe starts. */
    private fun ComposeUiTest.showUnderTheEdge(): DirectNavigationEventInput {
        val edge = DirectNavigationEventInput()
        val owner = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher().also { it.addInput(edge) }
        }
        val graph = graph()
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigationEventDispatcherOwner provides owner) { IosApp() }
        }
        return edge
    }

    private fun ComposeUiTest.halfASwipe(edge: DirectNavigationEventInput) = runOnUiThread {
        edge.backStarted(NavigationEvent(touchX = 0f, touchY = 900f, progress = 0f, swipeEdge = NavigationEvent.EDGE_LEFT))
        edge.backProgressed(NavigationEvent(touchX = 300f, touchY = 900f, progress = 0.5f, swipeEdge = NavigationEvent.EDGE_LEFT))
    }

    private fun nav() = checkNotNull(newestNavigator)

    private fun ComposeUiTest.tap(matching: SemanticsMatcher) {
        waitFor(matching)
        onNode(matching).performClick()
    }

    private fun ComposeUiTest.words(): Set<String> = said().toSet()

    private fun ComposeUiTest.said(): List<String> = onAllNodes(onScreen).fetchSemanticsNodes().flatMap { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    }

    /** What the screen says once it has said the same for a moment: pages come in, and lists and Huddle are read off the main thread. */
    private fun ComposeUiTest.settle(at: String = "the shell") {
        var last = words()
        var since = TimeSource.Monotonic.markNow()
        waitAtRest("$at: the screen says the same for a moment") {
            val now = words()
            if (now != last) {
                last = now
                since = TimeSource.Monotonic.markNow()
            }
            since.elapsedNow() > 300.milliseconds
        }
    }

    /** Waits, 10 s at most, until the shell rests and [so]: a look waits for that rest by itself too, but for the test's whole minute and with no word of where. */
    private fun ComposeUiTest.waitAtRest(what: String, so: () -> Boolean) = waitUntil("$what, and the shell rests", 10_000) { !hasPendingWork() && so() }

    private val playerView = hasContentDescription("Close the player")
    private val lyricsView = hasContentDescription("Back to the player")

    /** How many of [what] are drawn, said to VoiceOver or not. */
    private fun ComposeUiTest.drawn(what: SemanticsMatcher): Int = onAllNodes(what, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun ComposeUiTest.said(what: SemanticsMatcher): Boolean = onAllNodes(what).fetchSemanticsNodes().isNotEmpty()

    /** Whether the player and the full lyrics are said. */
    private fun ComposeUiTest.viewsSaid(): List<Boolean> = listOf(playerView, lyricsView).map { said(it) }

    /** Waits until the [player] and the full [lyrics] are drawn, said or not, or have left, and then until the screen is still. */
    private fun ComposeUiTest.waitForViews(player: Boolean, lyrics: Boolean, at: String = "the shell") {
        waitAtRest("$at: the player is ${if (player) "drawn" else "gone"}, the full lyrics are ${if (lyrics) "drawn" else "gone"}") {
            (drawn(playerView) > 0) == player && (drawn(lyricsView) > 0) == lyrics
        }
        settle(at)
        waitForIdle()
    }

    /** All that takes a tap or a hold (true) on the screen, by its node, with what it says. */
    private fun ComposeUiTest.takers(): Map<Pair<Int, Boolean>, String> = onAllNodes(onScreen).fetchSemanticsNodes().flatMap { node ->
        val says = (node.config.getOrNull(SemanticsProperties.ContentDescription) ?: node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }).orEmpty().joinToString()
        listOfNotNull(
            ((node.id to false) to says).takeIf { SemanticsActions.OnClick in node.config },
            ((node.id to true) to says).takeIf { SemanticsActions.OnLongClick in node.config },
        )
    }.toMap()

    /**
     * At each of [places], all that takes a tap or a hold with the feature [switched] on and not with it off, not a list of
     * its rows: each done in a new shell, and it must play or show something new. What was tapped, by its place.
     */
    private fun ComposeUiTest.walk(graph: UiGraph, places: Map<String, () -> Unit>, switched: UiFeatures.(Boolean) -> UiFeatures): Map<String, Collection<String>> {
        var lit by mutableStateOf(false)
        features = { it.switched(lit) }
        show(graph)
        val found = places.mapValues { mutableListOf<String>() }
        // A new shell each time, with the switch as it stays: the shell keeps the tabs it started with, and a sheet left open is not there the next.
        fun shell(place: String, go: () -> Unit, on: Boolean): Map<Pair<Int, Boolean>, String> {
            runOnUiThread {
                lit = on
                launch++
            }
            waitForIdle()
            waitFor(hasContentDescription("Library") and isSelectable()) { "at $place" }
            settle()
            go()
            settle()
            return takers()
        }
        for ((place, go) in places) {
            var at = 0
            do {
                // By what they say, as a new shell's nodes are others; the dark one anew each time, as a tap changes which song's row says Playing.
                val left = shell(place, go, on = false).map { (taker, says) -> says to taker.second }.toMutableList()
                val new = shell(place, go, on = true).entries.filterNot { (taker, says) -> left.remove(says to taker.second) }
                new.elementAtOrNull(at)?.let { (taker, says) ->
                    val (node, held) = taker
                    found.getValue(place) += says
                    val before = words()
                    val plays = player.asked.size
                    onNode(SemanticsMatcher("$says at $place") { it.id == node }).performSemanticsAction(if (held) SemanticsActions.OnLongClick else SemanticsActions.OnClick)
                    settle()
                    val shown = words()
                    val opened = (shown - before).filterNot { it == "Back" || it == "Pause" || it.startsWith("Open the player, ") || says.startsWith(it) }
                    val bar = player.asked.size > plays && shown.any { it.startsWith("Open the player, ") }
                    // Yes turns the question into a Play, a word the page has already, and No leaves nothing to offer without song files.
                    val answered = says in setOf("Yes", "No") && "Is this the song?" in before - shown
                    assertTrue(opened.isNotEmpty() || bar || answered, "$place: ${if (held) "held" else "tapped"}, \"$says\" opened nothing\n${onAllNodes(isRoot()).printToString(maxDepth = Int.MAX_VALUE)}")
                }
            } while (++at < new.size)
        }
        return found
    }

    private fun ComposeUiTest.open(page: Page): () -> Unit = { runOnUiThread { nav().open(page) } }

    private fun ComposeUiTest.libraryAt(tab: LibraryTab): () -> Unit = { runOnUiThread { nav().pickLibraryTab(tab) } }

    @Test
    fun everythingThePlayerLightsUpInTheShellPlaysOrOpensAPageThatIsNotEmpty() = runComposeUiTest(testTimeout = 6.minutes) {
        val now = Clock.System.now().toEpochMilliseconds()
        // "1 hour ago" for as long as the walk takes: the faces' words tell what is new.
        val played = now - 90.minutes.inWholeMilliseconds
        val wren = IosShellTest.wren
        // Longer than the copy here, so KJB asks whether it is the song.
        val kit = wren.copy(id = "f2", name = "Kit", outBox = "out-f2", inBox = "in-f2", joinId = "join-f2", self = "s-kit")
        val asked = IosShellTest.tide.copy(durationMs = IosShellTest.tide.durationMs + 14_000)
        val huddle = HuddleState(
            name = "Auk", friends = listOf(wren, kit), inbox = listOf(Received("c1", wren.id, now, Card(CardKind.SONG, listOf(IosShellTest.tide)))),
            plays = listOf(FriendPlay(wren.id, played, IosShellTest.tide), FriendPlay(kit.id, played, asked)),
        )
        fun sheet(of: String): () -> Unit = {
            tap(hasContentDescription("$of, played", substring = true) and hasClickAction() and onScreen)
            // Its last row.
            waitFor(hasText("$of's recent plays") and onScreen)
        }
        val places = listOf(LibraryTab.SONGS, LibraryTab.PLAYLISTS, LibraryTab.ALBUMS, LibraryTab.ARTISTS, LibraryTab.FOLDERS).associate { "Library's $it" to libraryAt(it) } +
            mapOf(
                "the bar's Playlists" to { runOnUiThread { nav().select(DockTab.PLAYLISTS) } },
                "a playlist" to open(Page.Playlist("p1")),
                "Huddle" to open(Page.Huddle()),
                "you and Wren" to open(Page.HuddleThread(wren.id)),
                "Sent to you" to open(Page.HuddleCards),
                "what Wren played" to open(Page.HuddlePlays(wren.id)),
                "Wren's song" to sheet("Wren"),
                "Kit's song" to sheet("Kit"),
            )
        val found = walk(graph(huddle, listOf(Playlist("p1", "Night drive", listOf(tide.ref), createdAt = 1))), places) { copy(player = it) }
        // The places read by this walk do have something the player lights up.
        for (place in listOf("Library's SONGS", "Library's PLAYLISTS", "the bar's Playlists", "Huddle", "Sent to you", "what Wren played", "Wren's song", "Kit's song")) {
            assertTrue(found.getValue(place).isNotEmpty(), "nothing at $place, of $found")
        }
        assertTrue(found.getValue("Kit's song").containsAll(listOf("No", "Yes")), "the question is not answered, of $found")
    }

    @Test
    fun everythingBooksLightsUpInTheShellPlaysOrOpensAPageThatIsNotEmpty() = runComposeUiTest(testTimeout = 3.minutes) {
        val places = mapOf(
            "Library's songs" to libraryAt(LibraryTab.SONGS),
            "Library's folders" to libraryAt(LibraryTab.FOLDERS),
            // Changed on purpose (U4e): the folder has its menu without the books too, for Hide folder.
            "the books' folder's menu" to {
                runOnUiThread { nav().open(Page.Folder("Stories")) }
                tap(hasContentDescription("More for this folder") and onScreen)
            },
        )
        val found = walk(graph(), places) { copy(books = it) }
        assertEquals(listOf(true, true, true), places.keys.map { found.getValue(it).isNotEmpty() }, "$found")
    }

    @Test
    fun librarysBooksPlaysABookFromItsPlaceAndThePlayerListsItsChapters() = runComposeUiTest {
        val book = assertNotNull(songs.bookOf(orchard.path))
        kept = BookState().withChapters(book, "as kept", listOf(Chapter(0, 400_000, "The lamp room"), Chapter(400_000, 18_000_000, "Harbour lights"))).withPlace(book, BookPlace(0, 420_000), now = 6)
        show(graph())
        val tab = hasText("Books") and isSelectable()
        waitFor(tab)
        onNode(tab).performScrollTo().performClick()
        val card = hasContentDescription("Quiet Orchard, Auk Tern", substring = true) and hasClickAction() and onScreen
        waitFor(card)
        // The last of its Continue row and its card.
        onAllNodes(card).onLast().performClick()
        waitFor(hasContentDescription("Close the player") and onScreen)
        assertEquals(bookSource(book), player.book.value.current?.source)
        assertEquals(420_000L, player.ui.value?.positionMs)
        tap(hasContentDescription("Chapters") and inPlayer)
        tap(hasText("The lamp room") and hasClickAction() and onScreen)
        waitUntil(timeoutMillis = 5_000) { player.asked.last() == "seek 0" }
    }

    @Test
    fun theBarsBooksShowsTheBooks() = runComposeUiTest {
        // Changed on purpose (U4e): the shell reads the bar's tabs from the settings.
        start(DisplaySettings(dock = DockTab.entries.map { DockItemSetting(it, shown = it in setOf(DockTab.LIBRARY, DockTab.BOOKS)) }))
        show(graph())
        val books = hasContentDescription("Books") and isSelectable()
        onNode(books).performClick()
        waitFor(hasContentDescription("Quiet Orchard, Auk Tern, Not started", substring = true) and hasClickAction() and onScreen)
        onNode(books).assertIsSelected()
    }

    @Test
    fun theBarsBooksAreThereWhileTheLibraryIsReadAndThenOnlyWithABookInIt() = runComposeUiTest {
        // Changed on purpose (U4e): the shell reads the bar's tabs from the settings.
        start(DisplaySettings(dock = DockTab.entries.map { DockItemSetting(it, shown = it in setOf(DockTab.LIBRARY, DockTab.SEARCH, DockTab.BOOKS)) }))
        library.value = LibraryState.Loading
        show(graph())
        val books = hasContentDescription("Books") and isSelectable()
        onNode(books).performClick()
        waitForIdle()
        onNode(books).assertIsSelected()
        library.value = LibraryState.Ready(Library.of(music, Settings()))
        waitUntil("no Books in the bar", 10_000) { onAllNodes(books).fetchSemanticsNodes().isEmpty() }
        waitForIdle()
        onNode(hasContentDescription("Library") and isSelectable()).assertIsSelected()
        library.value = LibraryState.Ready(songs)
        waitFor(books)
    }

    @Test
    fun aBookmarkOnItsPagePlaysItsSongFromThereAndBackIsThePage() = runComposeUiTest {
        show(graph())
        runOnUiThread {
            player.extras.change { it.withBookmark(lantern.ref, 62_000, "Tide in")!!.first }
            nav().open(Page.Bookmarks)
        }
        val mark = hasContentDescription("Play from 1:02, Tide in") and onScreen
        tap(mark)
        waitFor(hasContentDescription("Close the player") and onScreen)
        assertEquals(lantern.ref to 62_000L, player.ui.value?.let { it.item?.song to it.positionMs })
        tap(hasContentDescription("Close the player") and onScreen)
        waitFor(mark)
        assertEquals(listOf<Page>(Page.Bookmarks), nav().state.pages)
        // A full screen, as Android's: neither tabs nor Now bar, and Back is Tools with both. Changed on purpose (U4e): it was
        // Library, as Tools had nothing in it.
        val tools = hasContentDescription("Tools") and isSelectable() and onScreen
        val bar = hasContentDescription("Open the player, Paper Lantern", substring = true) and onScreen
        settle()
        assertEquals(0 to 0, onAllNodes(tools).fetchSemanticsNodes().size to onAllNodes(bar).fetchSemanticsNodes().size, "tabs and Now bar on Bookmarks")
        tap(hasContentDescription("Back") and onScreen)
        waitFor(tools)
        waitFor(bar)
        onNode(tools).assertIsSelected()
    }

    @Test
    fun aTapOnASongPlaysItAndTheNowBarPausesItAndOpensThePlayerWhoseQueueOpensAllQueues() = runComposeUiTest {
        show(graph())
        tap(hasContentDescription("Tide Line, Kit Calloway", substring = true) and onScreen)
        val bar = hasContentDescription("Open the player, Tide Line", substring = true) and onScreen
        waitFor(bar)
        assertEquals(tide.ref, player.ui.value?.item?.song)
        // Songs is sorted by title.
        assertEquals(listOf(bell, lantern, tide).map { it.ref }, player.book.value.current?.items?.map { it.song })
        tap(hasContentDescription("Pause") and onScreen)
        waitForIdle()
        assertEquals(listOf("play", "pause"), player.asked)

        onNode(bar).performClick()
        waitFor(hasContentDescription("Close the player") and onScreen)
        for (button in listOf("Shuffle, off", "Repeat off", "Queue", "More options", "Previous", "Next")) waitFor(hasContentDescription(button) and inPlayer)
        waitFor(hasText("Tide Line") and inPlayer)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(bar).fetchSemanticsNodes().isEmpty() }

        onNode(hasContentDescription("Queue") and inPlayer).performClick()
        waitFor(hasText("All queues") and onScreen)
        waitFor(hasText("Save as playlist") and onScreen)
        waitFor(hasContentDescription("Paper Lantern", substring = true) and onScreen)
        onNode(hasText("All queues") and onScreen).performClick()
        waitFor(hasText("Playing now") and onScreen)
        assertEquals(listOf<Page>(Page.Queues), nav().state.pages)
        // Back where the page was opened from: the player.
        tap(hasContentDescription("Back") and onScreen)
        tap(hasContentDescription("Close the player") and onScreen)
        waitFor(bar)
        assertEquals(emptyList(), nav().state.views)
    }

    @Test
    fun theTourFindsEachThingItNamesPlaysTheSongAndDoneEndsItForGood() = runComposeUiTest {
        start(tourSeen = false)
        // Held: the tour asks for a frame for as long as it shows, so nothing here is ever idle.
        mainClock.autoAdvance = false
        val graph = graph()
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) { IosApp() }
        }
        fun step(title: String, go: SemanticsMatcher, says: String = title) {
            val there = { listOf(hasText(title), hasText(says), go).all { onAllNodes(it).fetchSemanticsNodes().isNotEmpty() } }
            val came = runCatching {
                waitUntil(timeoutMillis = 10_000) {
                    mainClock.advanceTimeByFrame()
                    there()
                }
            }.isSuccess
            assertTrue(came, "the tour has no $title with ${go.description} that says $says")
            // A step whose control is not there is passed after a second and a half.
            mainClock.advanceTimeBy(3_000)
            assertTrue(there(), "the tour went past $title: it found nothing to point at")
            onNode(go).performClick()
        }
        val next = hasText("Next") and hasClickAction()
        step("Your music", next)
        step("Play a song", hasContentDescription("Play Bell Buoy"))
        // The Now bar's step. The player had no song as the tour began, so no lyrics follow and the bar opens nothing.
        step("Play a song", next)
        assertEquals(listOf("play"), player.asked)
        step("Find anything", next, "Search songs, albums, artists and playlists by name.")
        step("More tools", hasText("Done") and hasClickAction(), "Huddle lives here. Settings has everything else, including this tour.")
        val seen = runCatching {
            waitUntil(timeoutMillis = 10_000) {
                mainClock.advanceTimeByFrame()
                SettingsJson.decode(FileSystem.SYSTEM.read(own.file) { readUtf8() })?.nav?.tourSeen == true
            }
        }.isSuccess
        assertTrue(seen, "the tour seen is not kept")
        mainClock.autoAdvance = true
        waitFor(hasContentDescription("Tools") and isSelectable())
    }

    @Test
    fun theNowBarStaysOnHuddlesPages() = runComposeUiTest {
        val wren = IosShellTest.wren
        show(graph(HuddleState(name = "Auk", friends = listOf(wren), plays = listOf(FriendPlay(wren.id, Clock.System.now().toEpochMilliseconds(), IosShellTest.tide)))))
        tap(hasContentDescription("Tide Line, Kit Calloway", substring = true) and onScreen)
        val bar = hasContentDescription("Open the player, Tide Line", substring = true) and onScreen
        waitFor(bar)
        // Library's Huddle row, which only Library has.
        val face = hasContentDescription("Wren, played", substring = true) and onScreen
        waitFor(face)
        for ((page, says) in listOf(Page.Huddle() to "Listening now", Page.HuddleThread(wren.id) to "You and Wren")) {
            runOnUiThread { nav().open(page) }
            waitFor(hasText(says) and onScreen) { "on $page" }
            settle()
            assertEquals(0 to 1, onAllNodes(face).fetchSemanticsNodes().size to onAllNodes(bar).fetchSemanticsNodes().size, "Library's row and the Now bar on $page")
        }
    }

    @Test
    fun aListsPlayItsShuffleAndASongOfItEachPlayThatList() = runComposeUiTest {
        // Not in the walk: a player that does nothing has all three to tap too.
        show(graph(lists = listOf(Playlist("p1", "Night drive", listOf(tide.ref, lantern.ref), createdAt = 1))))
        // Songs is sorted by title, the playlist keeps its own order.
        for ((page, inOrder, source) in listOf(
            Triple(null, listOf(bell, lantern, tide), SongsTabSource),
            Triple(Page.Playlist("p1"), listOf(tide, lantern), QueueSource(SourceKind.PLAYLIST, "p1", "Night drive")),
        )) {
            val list = inOrder.map { it.ref }
            page?.let { runOnUiThread { nav().open(it) } }
            // Each with the song it starts at; Shuffle's may be any.
            for ((own, first) in listOf(hasContentDescription("Play") to list.first(), hasContentDescription("Shuffle") to null, hasContentDescription("Paper Lantern, Kit Calloway", substring = true) to lantern.ref)) {
                val on = "${own.description} on ${page ?: "Songs"}"
                runOnUiThread { player.play(listOf(bell.ref), 0, QueueSource(SourceKind.ALBUM, "album:low water", "Low Water")) }
                waitForIdle()
                // The Now bar's button says "Pause" by then, so the only "Play" is the list's.
                waitFor(hasContentDescription("Pause") and onScreen) { "before $on" }
                tap(own and hasClickAction() and onScreen)
                waitForIdle()
                val queue = checkNotNull(player.book.value.current)
                val queued = queue.items.map { it.song }
                assertEquals(source, queue.source, on)
                assertEquals(first == null, queue.shuffled, "$on: shuffled")
                if (first == null) {
                    assertEquals(list.toSet(), queued.toSet(), on)
                } else {
                    assertEquals(list, queued, on)
                    assertEquals(first, queue.current?.song, on)
                }
                waitFor(hasContentDescription("Open the player, ${player.ui.value?.song?.title}", substring = true) and onScreen) { "after $on" }
            }
        }
    }

    @Test
    fun thePlayersArtistAndAlbumOpenTheirPagesAndBackIsThePlayer() = runComposeUiTest {
        show(graph())
        runOnUiThread {
            player.play(music.map { it.ref }, 0, SongsTabSource)
            nav().show(FullScreen.Player)
        }
        val links = hasText("Kit Calloway · Harbour Glass") and inPlayer
        for (link in listOf("artist", "album")) {
            waitFor(links) { "for the $link" }
            waitForIdle()
            onNode(links).performTouchInput { click(if (link == "artist") centerLeft + Offset(8 * density, 0f) else centerRight - Offset(8 * density, 0f)) }
            waitFor(hasContentDescription("Paper Lantern", substring = true) and onScreen) { "on the $link's page" }
            val page = nav().state.pages.single()
            assertTrue(if (link == "artist") page == Page.Artist("Kit Calloway") else page is Page.Album, "$page")
            tap(hasContentDescription("Back") and onScreen)
        }
        waitFor(links)
    }

    @Test
    fun whatThePlayerLiesOverSaysNothingToVoiceOverAndIsBackAsItCloses() = runComposeUiTest {
        val edge = showUnderTheEdge()
        val row = hasContentDescription("Bell Buoy, Rook Tern", substring = true)
        val tab = hasContentDescription("Library") and isSelectable()
        val bar = hasContentDescription("Open the player, Tide Line", substring = true)
        /** Whether Library's song, its tab on the bar and the Now bar are said, then the player and the full lyrics. */
        fun allSaid() = listOf(row, tab, bar).map { said(it) } + viewsSaid()
        val library = listOf(true, true, true, false, false)
        val player = listOf(false, false, false, true, false)
        val lyrics = listOf(false, false, false, false, true)
        fun place(view: SemanticsMatcher) = onNode(view).fetchSemanticsNode().boundsInRoot
        /** Once the views of [expected] are drawn, the player under the full lyrics too, what is said is asked once. */
        fun settled(expected: List<Boolean>, what: String) {
            waitForViews(player = expected != library, lyrics = expected == lyrics, at = what)
            assertEquals(expected, allSaid(), what)
        }
        waitAtRest("Library's song is said") { said(row) }
        runOnUiThread { this@PlayerShellIosTest.player.play(music.map { it.ref }, 0, SongsTabSource) }
        waitAtRest("the Now bar is said") { said(bar) }
        settled(library, "Library")
        onNode(bar).performClick()
        settled(player, "the player")
        assertEquals(1, onAllNodes(hasContentDescription("More options")).fetchSemanticsNodes().size, "the player's own and no other")
        val still = place(playerView)
        halfASwipe(edge)
        waitAtRest("the swipe moves the player") { place(playerView) != still }
        settled(player, "under a back swipe")
        val moved = place(playerView)
        runOnUiThread { edge.backCancelled() }
        waitAtRest("the player goes back") { place(playerView) != moved }
        settled(player, "after a back swipe given up")

        runOnUiThread { nav().show(FullScreen.FullLyrics) }
        settled(lyrics, "the full lyrics")
        val lyricsStill = place(lyricsView)
        halfASwipe(edge)
        waitAtRest("the swipe moves the full lyrics") { place(lyricsView) != lyricsStill }
        settled(lyrics, "the full lyrics under a back swipe")
        runOnUiThread { edge.backCompleted() }
        settled(player, "back on the player")

        halfASwipe(edge)
        runOnUiThread { edge.backCompleted() }
        settled(library, "after a back swipe")
        onNode(bar).performClick()
        settled(player, "the player again")
        mainClock.autoAdvance = false
        onNode(playerView).performClick()
        repeat(2) { mainClock.advanceTimeByFrame() }
        waitAtRest("the player is still drawn as it leaves") { drawn(playerView) == 1 }
        assertEquals(listOf(true, true, true, true, false), allSaid(), "while the player still leaves")
        mainClock.autoAdvance = true
        settled(library, "closed")
    }

    @Test
    fun aPageSwipedOffThePlayerRestsWhileHeldAndFadesNeverToBeDrawnAgain() = runComposeUiTest {
        val edge = showUnderTheEdge()
        // No look waits.
        fun look() = runWithoutImplicitWait { onRoot().captureToImage().toPixelMap() }
        /** How far each of the next frames after [move] is from [rest]. */
        fun away(rest: PixelMap, move: () -> Unit): List<Double> {
            mainClock.autoAdvance = false
            runOnUiThread(move)
            return List(40) {
                mainClock.advanceTimeByFrame()
                val frame = look()
                (0 until rest.height step 24).sumOf { y -> (0 until rest.width step 24).sumOf { x -> listOf(frame[x, y].red - rest[x, y].red, frame[x, y].green - rest[x, y].green, frame[x, y].blue - rest[x, y].blue).sumOf { abs(it).toDouble() } } }
            }.also { mainClock.autoAdvance = true }
        }
        val bar = hasContentDescription("Open the player, Tide Line", substring = true)
        waitAtRest("Library is said") { said(hasContentDescription("Library") and isSelectable()) }
        runOnUiThread { player.play(music.map { it.ref }, 0, SongsTabSource) }
        waitAtRest("the Now bar is said") { said(bar) }
        onNode(bar).performClick()
        waitForViews(player = true, lyrics = false, at = "the player")
        val player = look()
        runOnUiThread { nav().open(Page.Artist("Kit Calloway")) }
        waitForViews(player = false, lyrics = false, at = "the artist")
        val artist = look()

        halfASwipe(edge)
        waitAtRest("held, the player is drawn under the page") { drawn(playerView) == 1 }
        assertEquals(listOf(false, false), viewsSaid(), "held, the player under the page is not said")
        val back = away(artist) { edge.backCancelled() }
        assertTrue(back.last() < back.first() / 20, "given up, the last frame is the page alone, of $back")
        assertEquals(emptyList(), back.indices.drop(1).filter { back[it] - back[it - 1] > back.first() / 10 }, "given up, frames that go from the page again, of $back")
        waitForViews(player = false, lyrics = false, at = "the artist again")

        halfASwipe(edge)
        waitAtRest("held again, the player is drawn under the page") { drawn(playerView) == 1 }
        val gone = away(player) { edge.backCompleted() }
        waitForViews(player = true, lyrics = false, at = "back on the player")
        assertEquals(listOf(true, false), viewsSaid(), "back on the player")
        assertEquals(emptyList(), nav().state.pages)
        assertTrue(gone.last() < gone.first() / 20, "let go, the last frame is the player alone, of $gone")
        assertEquals(emptyList(), gone.indices.drop(1).filter { gone[it] - gone[it - 1] > gone.first() / 10 }, "let go, frames that draw more of the page again, of $gone")
        assertEquals(emptyList(), gone.indices.drop(1).filter { gone[it - 1] - gone[it] > gone.first() / 5 }, "let go, frames that cut the page, of $gone")
    }

    @Test
    fun aPageLetGoOfOverThePlayerTakesNoTapAndSaysNothing() = runComposeUiTest {
        val edge = showUnderTheEdge()
        val back = hasContentDescription("Back") and onScreen
        waitAtRest("Library is said") { said(hasContentDescription("Library") and isSelectable()) }
        // With nothing in it the player would close.
        runOnUiThread { player.play(music.map { it.ref }, 0, SongsTabSource) }
        waitAtRest("the Now bar is said") { said(hasContentDescription("Open the player, Tide Line", substring = true)) }
        runOnUiThread { nav().show(FullScreen.Player) }
        waitForViews(player = true, lyrics = false, at = "the player")
        val pause = onNode(hasContentDescription("Pause") and inPlayer).fetchSemanticsNode().boundsInRoot.center
        val asked = player.asked.toList()
        runOnUiThread { nav().open(Page.Artist("Kit Calloway")) }
        waitForViews(player = false, lyrics = false, at = "the artist")
        val tab = onNode(hasContentDescription("Library") and isSelectable()).fetchSemanticsNode().boundsInRoot.center
        mainClock.autoAdvance = false
        runOnUiThread {
            edge.backStarted(NavigationEvent(touchX = 0f, touchY = 900f, progress = 0f, swipeEdge = NavigationEvent.EDGE_LEFT))
            edge.backCompleted()
        }
        repeat(2) { mainClock.advanceTimeByFrame() }
        runWithoutImplicitWait {
            assertEquals(listOf(1, 1), listOf(drawn(hasContentDescription("Back")), drawn(playerView)), "the page still fades: it and the player are drawn")
            assertEquals(listOf(false, true), listOf(said(back), said(playerView)), "the player is said, the page is not")
        }
        // Back is tapped where it is drawn by then: beside the page as it shrinks the player takes the tap.
        for ((what, at) in listOf("Back" to null, "dock" to tab, "place over the player's Pause" to pause, "Back, later" to null)) {
            runWithoutImplicitWait {
                val place = at ?: onNode(hasContentDescription("Back"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center
                onRoot().performTouchInput { click(place) }
            }
            mainClock.advanceTimeByFrame()
            assertEquals(listOf(FullScreen.Player) to asked, nav().state.views to player.asked.toList(), "a tap on the page's $what: the views, and what the player was asked")
        }
        runWithoutImplicitWait { assertEquals(1, drawn(hasContentDescription("Back")), "the page still fades after the taps") }
        mainClock.autoAdvance = true
        waitForViews(player = true, lyrics = false, at = "the page gone")
        assertEquals(listOf(true, false), viewsSaid(), "the page gone")
        onRoot().performTouchInput { click(pause) }
        waitForIdle()
        assertEquals(asked + "pause", player.asked.toList(), "with the page gone a tap there is the player's")
    }

    @Test
    fun theFullLyricsAreStillSaidAsThePlayerUnderThemIsAskedForAgain() = runComposeUiTest {
        show(graph())
        runOnUiThread { player.play(music.map { it.ref }, 0, SongsTabSource) }
        openThePlayerUnderTheLyricsAgain()
        assertEquals(listOf(false, true), viewsSaid(), "the player asked for again")
        runOnUiThread { nav().back() }
        assertEquals(listOf(FullScreen.Player, FullScreen.FullLyrics), nav().state.views)
        waitForViews(player = true, lyrics = true)
        assertEquals(listOf(false, true), viewsSaid(), "the full lyrics again")
    }

    /** The player, the full lyrics over it, and the player again, as a friend's song answered there asks: it keeps its place. */
    private fun ComposeUiTest.openThePlayerUnderTheLyricsAgain() {
        runOnUiThread { nav().show(FullScreen.Player) }
        waitForViews(player = true, lyrics = false)
        runOnUiThread { nav().show(FullScreen.FullLyrics) }
        waitForViews(player = true, lyrics = true)
        assertEquals(listOf(false, true), viewsSaid(), "the full lyrics over the player")
        runOnUiThread { nav().show(FullScreen.Player) }
        assertEquals(listOf(FullScreen.Player, FullScreen.FullLyrics, FullScreen.Player), nav().state.views)
        waitForViews(player = true, lyrics = true)
    }

    @Test
    fun thePlayerAskedForAgainUnderTheFullLyricsIsOneAndSaysNothingAsKjbComesBack() = runComposeUiTest {
        val app = graph()
        var registry by mutableStateOf<SaveableStateRegistry?>(SaveableStateRegistry(null) { true })
        setContent {
            registry?.let { saved ->
                CompositionLocalProvider(LocalSaveableStateRegistry provides saved, LocalToasts provides rememberToastState(null), LocalUiGraph provides app) { IosApp() }
            }
        }
        waitFor(hasContentDescription("Library") and isSelectable())
        runOnUiThread { player.play(music.map { it.ref }, 0, SongsTabSource) }
        openThePlayerUnderTheLyricsAgain()
        val views = nav().state.views
        // The shell's own saved state, given to a new shell.
        val kept = runOnUiThread { checkNotNull(registry).performSave() }
        runOnUiThread { registry = null }
        waitForViews(player = false, lyrics = false)
        runOnUiThread { registry = SaveableStateRegistry(kept) { true } }
        waitForViews(player = true, lyrics = true)
        assertEquals(views, nav().state.views)
        assertEquals(1 to listOf(false, true), drawn(playerView) to viewsSaid(), "the views back")
        runOnUiThread { nav().close(FullScreen.FullLyrics) }
        waitForViews(player = true, lyrics = false)
        assertEquals(1 to listOf(true, false), drawn(playerView) to viewsSaid(), "the full lyrics closed")
    }

    @Test
    fun aRecapSaysThatItsSetlistIsSavedOverThePlayerAndOverTheTabs() = runComposeUiTest {
        val recap = CampRecap("c-1", 1_764_000_000_000, 1_764_000_600_000, hosted = false, songs = listOf(RecapSong("h-lantern", CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000), 1_764_000_000_000, 200_000)))
        val app = graph()
        show(object : UiGraph by app {
            override val campLog = object : CampLog by app.campLog {
                override suspend fun recapOf(campId: String): CampRecap? = recap
            }
            override val player = object : PlayerUiPort by app.player {
                override fun saveAsPlaylist(songs: List<SongRef>, name: String, done: (String?) -> Unit) = done(name)
            }
        })
        val save = hasText("Save the setlist 🎸")
        val saved = hasText("Saved as a playlist", substring = true)
        runOnUiThread { player.play(music.map { it.ref }, 0, SongsTabSource) }
        for (over in listOf(listOf(FullScreen.Player), emptyList())) {
            runOnUiThread { (over + FullScreen.CampRecap("c-1")).forEach(nav()::show) }
            waitFor(save)
            waitForViews(player = over.isNotEmpty(), lyrics = false)
            onNode(save).performScrollTo().performClick()
            waitUntil("the message shows over $over", 10_000) { drawn(saved) > 0 }
            waitForIdle()
            assertTrue(said(saved), "the message is said over $over")
            assertFalse(said(hasContentDescription("Library") and isSelectable()), "the tabs under the recap")
            assertFalse(said(playerView), "the player under the recap")
            onNode(saved).performSemanticsAction(SemanticsActions.Dismiss)
            waitUntil("the message goes over $over", 10_000) { drawn(saved) == 0 }
            runOnUiThread { nav().state.views.reversed().forEach(nav()::close) }
            waitUntil("the recap has left $over", 10_000) { drawn(save) == 0 }
            waitForViews(player = false, lyrics = false)
            waitFor(hasContentDescription("Library") and isSelectable())
        }
    }

    @Test
    fun theLyricsOnThePlayersCoverOpenInFullOverIt() = runComposeUiTest {
        show(graph())
        runOnUiThread {
            player.play(music.map { it.ref }, 0, SongsTabSource)
            nav().show(FullScreen.Player)
        }
        tap(hasContentDescription("Show the lyrics") and inPlayer)
        waitForIdle()
        tap(hasText("Full screen") and inPlayer)
        tap(hasContentDescription("Back to the player") and onScreen)
        waitFor(hasContentDescription("Close the player") and onScreen)
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav().state.views)
    }

    @Test
    fun theBarsQueuesShowsTheQueuesAndSelectingSomeTakesTheBarsPlace() = runComposeUiTest {
        // Changed on purpose (U4e): the shell reads the bar's tabs from the settings.
        start(DisplaySettings(dock = DockTab.entries.map { DockItemSetting(it, shown = it in setOf(DockTab.LIBRARY, DockTab.QUEUES)) }))
        show(graph())
        val dock = hasContentDescription("Queues") and isSelectable()
        onNode(dock).performClick()
        waitFor(hasText("No queues yet") and onScreen)
        runOnUiThread {
            player.play(listOf(bell.ref), 0, QueueSource(SourceKind.ALBUM, "album:low water", "Low Water"))
            player.play(music.map { it.ref }, 0, SongsTabSource)
        }
        waitFor(hasText("Playing now") and onScreen)
        tap(hasContentDescription("Select queues") and onScreen)
        waitFor(hasText("Delete selected") and onScreen)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(dock and onScreen).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun aBooksFileInItsFolderPlaysItsBookFromItsPlaceWithNoShuffleOrRepeat() = runComposeUiTest {
        val book = assertNotNull(songs.bookOf(orchard.path))
        kept = BookState().withPlace(book, BookPlace(0, 420_000), now = 6)
        show(graph())
        // A folder is the only list with a book's file in it.
        runOnUiThread { nav().open(Page.Folder("Stories")) }
        tap(hasContentDescription("Quiet Orchard, Auk Tern", substring = true) and hasClickAction() and onScreen)
        tap(hasContentDescription("Open the player, Quiet Orchard", substring = true) and onScreen)
        waitFor(hasContentDescription("Close the player") and onScreen)
        assertEquals(bookSource(book), player.book.value.current?.source)
        assertEquals(420_000L, player.ui.value?.positionMs)
        waitFor(hasContentDescription("Queue") and inPlayer)
        // The file here has no chapters read yet.
        for (button in listOf("Shuffle, off", "Repeat off", "Chapters", "No chapters")) onNode(hasContentDescription(button) and inPlayer).assertDoesNotExist()
        waitFor(hasText("Quiet Orchard", substring = true) and inPlayer)
    }

    @Test
    fun aFriendsSongThatIsNotHereOffersTheirCopyInTheShellAndNothingWithoutSongFiles() = runComposeUiTest {
        val wren = IosShellTest.wren
        val reef = FriendPlay(wren.id, Clock.System.now().toEpochMilliseconds(), IosShellTest.tide.copy(title = "Made-up Reef"))
        // With them first: the song is known not to be here by then.
        show(graph(HuddleState(name = "Auk", friends = listOf(wren), plays = listOf(reef))))
        tap(hasContentDescription("Wren, played", substring = true) and hasClickAction() and onScreen)
        waitFor(hasText("Get Wren's copy") and onScreen)
        runOnUiThread { features = { it.copy(songFiles = false) } }
        settle()
        assertTrue(words().any { "Made-up Reef" in it })
        onNode(hasText("Get Wren's copy")).assertDoesNotExist()
        runOnUiThread {
            features = { it }
            launch++
        }
        waitForIdle()
        waitFor(hasContentDescription("Library") and isSelectable())
        runOnUiThread { nav().open(Page.HuddlePlays(wren.id)) }
        val row = hasContentDescription("Made-up Reef", substring = true) and onScreen
        waitFor(row and hasContentDescription("Get Wren's copy", substring = true) and hasClickAction())
        runOnUiThread { features = { it.copy(songFiles = false) } }
        settle()
        onNode(row and !hasClickAction() and !hasContentDescription("Get Wren's copy", substring = true)).assertExists()
    }

    @Test
    fun playOnInThePlayersMenuIsTheSystemsButtonAndATapOnItIsNotKjbs() = runComposeUiTest {
        show(graph())
        runOnUiThread {
            player.play(music.map { it.ref }, 0, SongsTabSource)
            nav().show(FullScreen.Player)
        }
        tap(hasContentDescription("More options") and inPlayer)
        settle()
        val asked = player.asked.toList()
        onNode(hasContentDescription("AirPlay")).performScrollTo().performClick()
        settle()
        // The menu stays, and KJB neither asks for a picker of its own nor says that none opened.
        onNode(hasContentDescription("AirPlay")).assertExists()
        assertEquals(emptyList(), words().filter { "output picker" in it || it == "Play on" })
        assertEquals(asked, player.asked.toList())
    }

    private fun ComposeUiTest.openThePlayersMenu() {
        show(graph())
        runOnUiThread {
            player.play(music.map { it.ref }, 0, SongsTabSource)
            nav().show(FullScreen.Player)
        }
        tap(hasContentDescription("More options") and inPlayer)
        waitFor(sheetContent)
        settle()
    }

    /** The player's menu closes by a drag down begun at [from], and the player stays. */
    private fun ComposeUiTest.aDragClosesThePlayersMenu(from: SemanticsMatcher, part: Float = 0.5f, rest: Long = 0) {
        openThePlayersMenu()
        closesByADrag(from, part, rest)
        onNode(hasContentDescription("More options") and inPlayer).assertExists()
    }

    @Test
    fun aDragDownFromItsHandleClosesThePlayersMenu() = onASmallPhone { aDragClosesThePlayersMenu(hasTestTag(SHEET_HANDLE_TAG)) }

    @Test
    fun aDragDownFromItsHeadClosesThePlayersMenu() = onASmallPhone { aDragClosesThePlayersMenu(sheetHead("Tide Line")) }

    @Test
    fun aPullOfItsHandleThatRestsBeforeTheLiftClosesThePlayersMenu() = onASmallPhone { aDragClosesThePlayersMenu(hasTestTag(SHEET_HANDLE_TAG), part = 0.3f, rest = 300) }

    @Test
    fun aPullOfItsHeadThatRestsBeforeTheLiftClosesThePlayersMenu() = onASmallPhone { aDragClosesThePlayersMenu(sheetHead("Tide Line"), part = 0.3f, rest = 300) }

    @Test
    fun aDragDownFromATileClosesThePlayersMenuAtItsTop() = onASmallPhone { aDragClosesThePlayersMenu(sheetTile) }

    @Test
    fun aDragDownScrollsThePlayersMenuThatIsScrolledDownAndClosesNothing() = onASmallPhone(fontScale = 1.5f) {
        openThePlayersMenu()
        scrollsBeforeItCloses()
    }

    @Test
    fun aSongDeletedFromThePlayersMenuIsTheOneTheMenuWasOpenedOnThoughTheNextPlaysByThen() = runComposeUiTest {
        val deleted = mutableListOf<Song>()
        val iphone = graph()
        show(object : UiGraph by iphone {
            override val deleteSongs: suspend (List<Song>) -> Deleted? = { songs -> Deleted(songs.map { it.ref }, left = 0).also { deleted += songs } }
        })
        runOnUiThread {
            player.play(music.map { it.ref }, 0, SongsTabSource)
            nav().show(FullScreen.Player)
        }
        tap(hasContentDescription("More options") and inPlayer)
        waitFor(hasText("Delete from phone"))
        settle()
        runOnUiThread { player.play(music.map { it.ref }, 1, SongsTabSource) }
        waitUntil("Paper Lantern plays", 5_000) { player.ui.value?.song == lantern }
        settle()
        onNode(hasText("Delete from phone")).performScrollTo().performClick()
        waitFor(hasText("Delete “Tide Line”?"))
        onNode(hasText("Delete from phone") and hasClickAction()).performClick()
        waitUntil("it is deleted", 5_000) { deleted.isNotEmpty() }
        assertEquals(listOf(tide), deleted)
    }

    /** The shell with Wren's Camp there to join and Auk's own music playing. */
    private fun ComposeUiTest.showWrensCamp(played: Boolean = true) {
        show(graph(HuddleState(name = "Auk", friends = listOf(IosShellTest.wren), self = "s-auk"), http = campServer()))
        if (played) runOnUiThread { player.play(music.map { it.ref }, 0, SongsTabSource) }
        val now = Clock.System.now().toEpochMilliseconds()
        runBlocking { checkNotNull(made).camp.received(IosShellTest.wren, Message.CampSignal("m1", now, IosShellTest.CAMP, CampSignalType.INVITE, song = IosShellTest.tide, startedAt = now, join = CampJoin.FREE)) }
        waitFor(hasText("Wren's Camp") and onScreen)
    }

    /** The player's queue, then its menu, say nothing of a Camp beside what the player itself says. */
    private fun ComposeUiTest.assertNoCampInQueueAndMenu() {
        val offered = said().filter { "Camp" in it }
        val queue = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Queue")
        fun noCamp(where: String) {
            settle()
            assertEquals(emptyMap(), said().filter { "Camp" in it }.groupingBy { it }.eachCount().filter { (word, times) -> times > offered.count { it == word } }, where)
        }
        val before = words()
        onNode(hasContentDescription("Queue") and inPlayer).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(queue).fetchSemanticsNodes().isNotEmpty() }
        noCamp("the queue")
        onNode(hasText("All queues") and onScreen).assertExists()
        // Shut as VoiceOver does it.
        onNode(queue).performSemanticsAction(SemanticsActions.Dismiss)
        waitUntil(timeoutMillis = 5_000) { onAllNodes(queue).fetchSemanticsNodes().isEmpty() }
        tap(hasContentDescription("More options") and inPlayer)
        settle()
        assertFalse(before.containsAll(words()), "the menu showed nothing")
        noCamp("the menu")
    }

    @Test
    fun joiningAFriendsCampFromLibraryOpensThePlayerUnderTheCampsHeader() = runComposeUiTest {
        showWrensCamp()
        onNode(hasContentDescription("Close the player") and onScreen).assertDoesNotExist()
        tap(hasText("Join") and hasClickAction() and onScreen)
        waitFor(hasText("Camp with Wren") and inPlayer)
        assertEquals(CampPhase.JOINING, checkNotNull(made).camp.view.value.phase)
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav().state.views)
    }

    @Test
    fun inAFriendsCampThePlayersQueueIsTheCampsWithWhoControlsIt() = runComposeUiTest {
        showWrensCamp()
        val camp = checkNotNull(made).camp
        val now = Clock.System.now().toEpochMilliseconds()
        val state = Message.CampState(
            "m2", now, IosShellTest.CAMP, seq = 1, serverMs = now, positionMs = 0, playing = true, song = IosShellTest.tide, hash = "h-tide", autoSend = false,
            next = listOf(CampSong(IosShellTest.tide.copy(title = "Made-up Reef"), "h-reef", "s-wren")), members = listOf(CampMember("Auk", CampMemberState.LISTENING, self = "s-auk")),
        )
        runBlocking {
            assertTrue(camp.join(IosShellTest.CAMP))
            camp.received(IosShellTest.wren, state)
        }
        runOnUiThread { nav().show(FullScreen.Player) }
        waitFor(hasText("Camp with Wren") and inPlayer)
        waitUntil("Wren's songs are here", 10_000) { camp.view.value.state != null }
        tap(hasContentDescription("Queue") and inPlayer)
        waitFor(hasText("Camp queue") and onScreen)
        waitFor((hasText("Made-up Reef", substring = true) or hasContentDescription("Made-up Reef", substring = true)) and onScreen)
        waitFor(hasText("Shared by everyone in the Camp. Wren controls it.") and onScreen)
    }

    @Test
    fun outOfACampThePlayerOffersOneAndItsQueueAndMenuSayNothingOfIt() = runComposeUiTest {
        show(graph(HuddleState(name = "Auk", friends = listOf(IosShellTest.wren))))
        runOnUiThread {
            player.play(music.map { it.ref }, 0, SongsTabSource)
            nav().show(FullScreen.Player)
        }
        waitFor(hasContentDescription("Start a Camp") and inPlayer)
        settle()
        assertNoCampInQueueAndMenu()
    }

    @Test
    fun neitherThePlayerNorItsQueueNorItsMenuOffersACampWithoutTheFeature() = runComposeUiTest {
        // Changed on purpose (slice 6): the iPhone has the Camp, so it is off for this test alone.
        features = { it.copy(camp = false) }
        show(graph(HuddleState(name = "Auk", friends = listOf(IosShellTest.wren))))
        runOnUiThread {
            player.play(music.map { it.ref }, 0, SongsTabSource)
            nav().show(FullScreen.Player)
        }
        waitFor(hasContentDescription("Close the player") and onScreen)
        settle()
        assertEquals(emptyList(), words().filter { "Camp" in it }, "the player")
        assertNoCampInQueueAndMenu()
    }

    /** A phone with no song on it, before anything is shown. */
    private fun noMusic() {
        music = emptyList()
        songs = Library.of(emptyList(), Settings())
        library.value = LibraryState.Ready(songs)
    }

    /**
     * Wren's Camp joined from Library on a phone that has never played, up to where it listens; its song is not here, and
     * nothing of this phone's plays for it. Wren sends songs or not ([sends]).
     */
    private fun ComposeUiTest.joinedWithNothingPlayed(sends: Boolean) {
        showWrensCamp(played = false)
        tap(hasText("Join") and hasClickAction() and onScreen)
        val camp = checkNotNull(made).camp
        waitFor(hasText("Camp with Wren") and inPlayer) { "as KJB joins: ${camp.view.value.phase}, ${nav().state.views}" }
        assertEquals(CampPhase.JOINING, camp.view.value.phase)
        settle()
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav().state.views)
        // Nobody let this phone in yet: nothing to skip, and no song is promised.
        for (button in listOf("Previous", "Next", "Favourite this song", "More options")) onNode(hasContentDescription(button) and inPlayer).assertIsNotEnabled()
        onAllNodes(hasContentDescription("Available once downloaded")).assertCountEquals(0)
        val now = Clock.System.now().toEpochMilliseconds()
        runBlocking {
            camp.received(
                IosShellTest.wren,
                Message.CampState(
                    "m2", now, IosShellTest.CAMP, seq = 1, serverMs = now, positionMs = 0, playing = true, song = IosShellTest.tide, hash = "h-tide", autoSend = sends,
                    members = listOf(CampMember("Auk", CampMemberState.LISTENING, self = "s-auk")),
                ),
            )
        }
        waitUntil("Wren's state is heard", 10_000) { camp.view.value.phase == CampPhase.LISTENING }
        // As the player's own turn says it (SlotFollow): this test's plays nothing by itself.
        runOnUiThread { camp.filling(true) }
    }

    @Test
    fun joinOnAPhoneThatHasNeverPlayedKeepsThePlayerOpenWithWhatComesAndLeave() = runComposeUiTest {
        noMusic()
        joinedWithNothingPlayed(sends = true)
        waitFor(hasText("Getting ${IosShellTest.tide.title} from Wren") and inPlayer)
        // Previous and Next go to the Camp.
        for (button in listOf("Previous", "Next")) onNode(hasContentDescription(button) and inPlayer).assertIsEnabled()
        // Greyed, a tap on each does nothing; a seek button offers VoiceOver none either.
        val seeks = listOf("Back 30 seconds", "Forward 10 seconds")
        val asked = player.asked.toList()
        for (button in seeks + "Play") onNode(hasContentDescription(button) and inPlayer).assertIsNotEnabled().performTouchInput { click() }
        settle()
        assertEquals(asked, player.asked.toList())
        // A seek goes to the Camp here, which would say that Wren controls.
        assertEquals(emptyList(), words().filter { "controls this Camp" in it })
        for (button in seeks) onNode(hasContentDescription(button) and inPlayer).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        // Wren controls: Previous says so, and Next offers the ask alone, with no song to play on one's own.
        tap(hasContentDescription("Previous") and inPlayer)
        waitFor(hasText("Wren controls this Camp. Next lets you ask to skip."))
        tap(hasContentDescription("Next") and inPlayer)
        waitFor(hasText("Ask to skip") and onScreen)
        assertEquals(emptyList(), words().filter { "on my own" in it || "on your own" in it })
        tap(hasText("Cancel") and hasClickAction() and onScreen)
        waitUntil("Next's sheet goes", 10_000) { onAllNodes(hasText("Ask to skip")).fetchSemanticsNodes().isEmpty() }
        assertEquals(asked, player.asked.toList())
        // The heart and More name no song's action: there is none.
        val waits = onAllNodes(hasContentDescription("Available once downloaded") and inPlayer)
        waits.assertCountEquals(2)
        for (at in 0..1) waits[at].assertIsNotEnabled()
        tap(hasContentDescription("Leave") and inPlayer)
        // The Leave sheet's own.
        tap(hasText("Leave") and hasClickAction() and onScreen)
        waitFor(hasText("You left the Camp"))
        waitUntil("the player closes once the Camp is left", 10_000) { onAllNodes(inPlayer).fetchSemanticsNodes().isEmpty() }
        assertEquals(emptyList(), nav().state.views)
        assertEquals(CampPhase.LEFT, checkNotNull(made).camp.view.value.phase)
    }

    @Test
    fun joinWithAnEmptyLibraryAndAHostThatSendsNoSongsSaysSo() = runComposeUiTest {
        noMusic()
        joinedWithNothingPlayed(sends = false)
        waitFor(hasText("Wren isn't sending songs") and inPlayer)
        waitFor(hasText("Waiting for Wren") and inPlayer)
        settle()
        assertEquals(emptyList(), words().filter { "Playing your music" in it })
        // The heart and More promise no download.
        val greyed = onAllNodes(hasContentDescription("Wren isn't sending songs") and inPlayer)
        greyed.assertCountEquals(2)
        for (at in 0..1) greyed[at].assertIsNotEnabled()
        onNode(hasContentDescription("Leave") and inPlayer).assertExists()
    }
}

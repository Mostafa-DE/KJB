package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.books.BookMarks
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.Chapter
import app.lyrify.books.ChapterReader
import app.lyrify.books.ReadChapters
import app.lyrify.data.LedgerState
import app.lyrify.library.Deleted
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.Bookmark
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerCore
import app.lyrify.player.PlayerExtras
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.UIKit.UIModalPresentationPopover
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** A song's, an album's and a selection's sheets on the iPhone (U4c): their words, icons and rows, and what each hands back. */
@OptIn(ExperimentalTestApi::class)
class SongSheetsIosTest {
    private val lantern = Song(
        ref = SongRef("Music/Harbour Glass/01 Paper Lantern.m4a"),
        title = "Paper Lantern",
        artist = "Wren",
        album = "Harbour Glass",
        albumArtist = null,
        durationMs = 200_000,
        track = 1,
        disc = 2,
        year = 2026,
        genre = null,
        folder = "Music/Harbour Glass/",
        addedAt = null,
        modifiedAt = null,
        sizeBytes = 4_000_000,
        mimeType = "audio/mp4",
    )
    private val ui = LibraryUi(LibraryState.Ready(Library.of(listOf(lantern), Settings())), Settings(), PlaylistsState(), mutableStateOf(LedgerState()))

    @BeforeTest
    fun covers() {
        coverPort = IosCovers
    }

    private fun ComposeUiTest.show(graph: UiGraph = IosUiGraph, content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) { LyrifyTheme(content = content) }
    }

    /** What is on screen, by its words: each node's own. */
    private fun ComposeUiTest.lines(): List<Pair<List<String>, Boolean>> =
        onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } to (SemanticsActions.OnClick in node.config) }

    /** Each thing to tap and each of Song info's lines, by its first words. */
    private fun ComposeUiTest.rows(): Set<String> = lines().filter { (words, taps) -> taps && words.isNotEmpty() || words.size > 1 }.map { (words) -> words.first() }.toSet()

    /** Waits till [done]; a wait that ran out says what was on screen. */
    private fun ComposeUiTest.waitTill(what: String, done: () -> Boolean) = try {
        waitUntil(what, 10_000, done)
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("$what: not after 10 s, shown was ${lines().map { it.first }}", e)
    }

    @Test
    fun aSongsMenuShowsItsRowsAndHandsBackTheOneTapped() = runComposeUiTest {
        val tapped = mutableListOf<SheetRow>()
        val artists = mutableListOf<String>()
        show {
            SongMenuSheet(
                lantern,
                "Paper Lantern",
                listOf("Wren"),
                sheetRows(SheetPlace.List, album = false, artist = true, coversTags = false),
                onArtist = { artists += it },
                onAlbum = null,
                onShareLyrics = null,
                onDismiss = {},
                ui = ui,
                hasChapters = { it == lantern },
            ) { tapped += it }
        }
        onNodeWithText("Go to").assertExists()
        onNodeWithText("Playback").assertExists()
        onNodeWithText("Wren").performClick()
        onNodeWithText("Add to…").performClick()
        onNodeWithText("Song info").performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf("Wren"), artists)
        assertEquals(listOf(SheetRow.ADD_TO, SheetRow.SONG_INFO), tapped)
        waitTill("the song looks like a book") { onAllNodesWithText("This looks like a book.").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun withNoOneToReadChaptersAShortSongIsNotSuggestedAsABook() = runComposeUiTest {
        show {
            SongMenuSheet(lantern, "Paper Lantern", emptyList(), listOf(SheetRow.BOOK), onArtist = {}, onAlbum = null, onShareLyrics = null, onDismiss = {}, ui = ui) {}
        }
        onNodeWithText("Mark as book").assertExists()
        onNodeWithText("This looks like a book.").assertDoesNotExist()
    }

    @Test
    fun playOnIsTheSystemsOwnButtonAndNothingBesideIt() = runComposeUiTest {
        // Compose's tests have no place for a UIView, so a box in the colour it is given stands for Apple's button.
        var given: Color? = null
        var tiles: Color? = null
        val graph = object : UiGraph by IosUiGraph {
            override val outputButton: @Composable (Modifier, Color) -> Unit = { modifier, tile ->
                given = tile
                tiles = MaterialTheme.colorScheme.surfaceContainerHigh
                Box(modifier.background(tile).semantics { contentDescription = "AirPlay" })
            }
        }
        val rows = mutableListOf<SheetRow>()
        show(graph) {
            SongMenuSheet(lantern, "Paper Lantern", emptyList(), listOf(SheetRow.PLAY_ON).filter(graph.features::offers), onArtist = {}, onAlbum = null, onShareLyrics = null, onDismiss = {}) { rows += it }
        }
        waitForIdle()
        assertEquals(assertNotNull(tiles), given)
        // KJB's speaker, a gap and KJB's words are drawn on it, from the left.
        val shot = onNodeWithContentDescription("AirPlay").captureToImage().toPixelMap()
        fun ink(from: Int, to: Int): Boolean {
            val columns = (from * density.density).toInt()..<(to * density.density).toInt()
            return columns.flatMap { x -> (shot.height / 4..shot.height * 3 / 4).map { y -> shot[x, y] } }.distinct().size > 1
        }
        assertEquals(listOf(true, false, true), listOf(ink(8, 30), ink(32, 44), ink(46, 90)))
        onNodeWithContentDescription("AirPlay").performClick()
        assertEquals(emptyList(), rows)
        onNodeWithText("Play on").assertDoesNotExist()
    }

    @Test
    fun theIphonesOwnGraphOffersPlayOnWithTheSystemsButton() {
        val graph: UiGraph = IosUiGraph
        assertTrue(graph.features.offers(SheetRow.PLAY_ON))
        assertNotNull(graph.outputButton, "without it the row asks playOn, which opens nothing here")
    }

    @Test
    fun songInfoWithNoPlaysCountedLeavesTheirTwoLinesOut() = runComposeUiTest {
        val plays = mutableStateOf<PlaysInfo?>(null)
        show { SongInfoSheet(lantern, ui, plays.value, onEditTags = {}, onDismiss = {}) }
        onNodeWithText("1 · Disc 2").assertExists()
        onNodeWithText("Harbour Glass · 2026").assertExists()
        onNodeWithText("M4A · 160 kbps", substring = true).assertExists()
        // The iPhone looks no lyrics up.
        onNodeWithText("Not looked up yet").assertDoesNotExist()
        onNodeWithText("Plays").assertDoesNotExist()
        onNodeWithText("Last played").assertDoesNotExist()
        plays.value = PlaysInfo("Played 23 times", "Yesterday")
        waitForIdle()
        onNodeWithText("Played 23 times").assertExists()
        onNodeWithText("Last played").assertExists()
    }

    @Test
    fun anAlbumsMenuTheSelectionsMoreAndTheTrashQuestionSayTheirCounts() = runComposeUiTest {
        val done = mutableListOf<String>()
        val shown = mutableStateOf(0)
        show {
            when (shown.value) {
                0 -> CollectionMenuSheet("Harbour Glass", "Wren", art = { Text("cover") }, albumRows(artistPage = true, coversTags = false), onDismiss = {}) { done += it.name }
                1 -> SelectionMoreSheet(2, onInfo = null, onEditTags = {}, onHide = { done += "hide" }, onTrash = {}, onDismiss = {})
                else -> SongTrashDialog(2, onCancel = {}) { done += "trash" }
            }
        }
        onNodeWithText("Go to artist").performClick()
        shown.value = 1
        waitForIdle()
        onNodeWithText("2 selected").assertExists()
        onNodeWithText("Song info").assertDoesNotExist()
        onNodeWithText("Hide").performClick()
        shown.value = 2
        waitForIdle()
        onNodeWithText("Delete 2 songs?").assertExists()
        onNodeWithText("Delete from phone").performClick()
        waitForIdle()
        assertEquals(listOf("GO_TO_ARTIST", "hide", "trash"), done)
    }

    @Test
    fun withTheSongSheetsOnASongsSheetHasWhatThisPhoneCanDoAndEachRowDoesIt() {
        val own = OwnSettings()
        own.start()
        val offline = OfflineGraph()
        val kept = PlayerExtras(
            object : SongStateStorage {
                override suspend fun load() = SongState(bookmarks = mapOf(lantern.path to listOf(Bookmark(1, 61_000, "Bridge"))))
                override suspend fun save(state: SongState) = true
            },
            CoroutineScope(Dispatchers.Unconfined),
        )
        val marks = BookStore(
            object : BookStorage {
                override suspend fun load() = BookState()
                override suspend fun save(state: BookState) = true
            },
            CoroutineScope(Dispatchers.Unconfined),
        )
        val sent = mutableListOf<String>()
        val graph = object : UiGraph by offline {
            override val extras = kept
            override val books = marks
            override val chapterReader = ChapterReader { path, durationMs -> ReadChapters(listOf(Chapter(0, durationMs, null))).takeIf { path == lantern.path } }
            override val player = FakePlayer()
            override val shareSheet = object : ShareSheet {
                override fun shareText(text: String): Boolean = error("a song's sheet shares no text")

                override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared = Shared.Opened.also { sent += songs.map(title) }
            }
        }
        val sheets = SongSheets()
        try {
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(
                        LocalToasts provides rememberToastState(null),
                        LocalUiGraph provides graph,
                        LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                        LocalLedger provides remember { mutableStateOf(LedgerState()) },
                    ) {
                        LyrifyTheme { SongSheetsHost(sheets, ui) }
                    }
                }
                fun waitFor(text: String) {
                    waitTill("\"$text\" is there") { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                    waitForIdle()
                }
                runOnIdle { sheets.show(OpenSheet.Menu(lantern.ref)) }
                waitFor("Song info")
                waitFor("Bridge")
                // Changed on purpose (sendSongs on): Send to a friend. The song's head has its artist's and album's links; its bookmark is by its time.
                assertEquals(setOf("Wren", "Harbour Glass", "Add to…", "Share", "Send to a friend", "Favourite", "Go to album", "Go to artist", "Play next", "Song info", "Mark as book", "Hide", "Delete from phone", "1:01"), rows())
                onNodeWithText("Bookmarks").assertExists()
                onNodeWithText("Share").performClick()
                waitTill("the song is shared") { sent.isNotEmpty() }
                assertEquals(listOf("Paper Lantern"), sent)
                assertNull(sheets.open)

                runOnIdle { sheets.show(OpenSheet.Info(lantern.ref)) }
                waitFor("Format")
                assertEquals(setOf("Title", "Artist", "Album", "Track", "Length", "File", "Format"), rows())
                runOnIdle { sheets.show(OpenSheet.More(listOf(lantern.ref))) }
                waitFor("1 selected")
                assertEquals(setOf("Song info", "Hide", "Delete from phone"), rows())

                // Last of the song's own sheets, as its message shows over the next one.
                runOnIdle { sheets.show(OpenSheet.Menu(lantern.ref)) }
                waitFor("This looks like a book.")
                onNodeWithText("Mark as book").performScrollTo().performClick()
                waitTill("the song is marked as a book") { marks.state.value.marks == BookMarks(songs = setOf(lantern.path)) }
                assertNull(sheets.open)

                runOnIdle { sheets.show(OpenSheet.AddTo(listOf(lantern.ref), null, "Paper Lantern")) }
                // Rows that open something say their words as one description (NavRow).
                waitTill("New playlist is there") { onAllNodesWithContentDescription("New playlist").fetchSemanticsNodes().isNotEmpty() }
                onNodeWithContentDescription("New queue").assertExists()
                onNodeWithContentDescription("Add to the Camp", substring = true).assertDoesNotExist()
                onNodeWithContentDescription("New playlist").performScrollTo().performClick()
                waitFor("Create")
                onNodeWithText("Create").performClick()
                waitTill("New playlist closes") { sheets.open == null }
                // The sheet closes first, then the playlist is written.
                waitTill("the playlist holds the song") { runBlocking { graph.playlists.state.first() }.playlists.map { it.songs } == listOf(listOf(lantern.ref)) }
            }
        } finally {
            offline.close()
            own.close()
        }
    }

    @Test
    fun aSongDeletedFromItsSheetIsGoneFromItsFolderTheLibraryItsQueueItsPlaylistAndFavourites() {
        val own = OwnSettings(library = true)
        own.start()
        val offline = OfflineGraph()
        // The iPhone's own player asks UIKit's app for its scenes, and a test binary has none: PlayerStartTest.swift deletes with it.
        val core = PlayerCore(
            object : QueueStorage {
                override suspend fun load() = QueueBook() to Repeat.OFF
                override suspend fun saveBook(book: QueueBook) = true
                override suspend fun savePlace(place: PlaybackPlace) = Unit
            },
            CoroutineScope(Dispatchers.Unconfined),
            wall = { 0 },
        )
        val graph = object : UiGraph by offline {
            override val deleteSongs: suspend (List<Song>) -> Deleted? = { IosLibraryGraph.graph().delete(it, core, playlists) }
        }
        val sheets = SongSheets()
        lateinit var toasts: ToastState
        fun files() = FileSystem.SYSTEM.list(own.songs).map { it.name }.filter { it.endsWith(".mp3") || it.endsWith(".lrc") }
        fun listed() = (graph.library.value as? LibraryState.Ready)?.library?.all.orEmpty().map { it.ref }.sortedBy { it.path }
        try {
            // The last is the person's own.
            listOf("Paper Lantern.mp3", "Tide Bell.mp3", "Tide Bell.lrc").forEach { name -> FileSystem.SYSTEM.write(own.songs / name) { writeUtf8("made-up song") } }
            val (kept, bell) = listOf("Paper Lantern", "Tide Bell").map { SongRef("kjb-docs:/$it.mp3") }
            IosLibraryGraph.graph().repository.refresh()
            assertTrue(mainUntil(10.seconds) { listed() == listOf(kept, bell) }, "listed ${listed()}")
            core.change { QueueBook(listOf(Queue("q", QueueSource(SourceKind.SONGS, "songs", "Songs"), listOf(QueueItem(1, bell), QueueItem(2, kept)))), currentId = "q") }
            runBlocking {
                assertNotNull(graph.playlists.create("Night Ferry", listOf(bell, kept)))
                assertTrue(graph.playlists.update { it.copy(favouriteSongs = listOf(bell)) })
            }
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(
                        LocalToasts provides rememberToastState(null),
                        LocalUiGraph provides graph,
                        LocalNavigator provides rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY) },
                        LocalLedger provides remember { mutableStateOf(LedgerState()) },
                    ) {
                        toasts = LocalToasts.current
                        LyrifyTheme { SongSheetsHost(sheets) }
                    }
                }
                fun shows(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                runOnIdle { sheets.show(OpenSheet.Menu(bell)) }
                assertTrue(mainUntil(10.seconds) { shows("Song info") }, "the sheet: ${lines()}")
                assertTrue(shows("Delete from phone"), "no way to delete: ${lines()}")
                onNodeWithText("Delete from phone").performScrollTo().performClick()
                assertTrue(mainUntil(10.seconds) { shows("Delete “Tide Bell”?") }, "the question: ${lines()}")
                assertEquals(listOf("Paper Lantern.mp3", "Tide Bell.lrc", "Tide Bell.mp3"), files(), "before the yes")
                onNodeWithText("Delete from phone").performClick()
                assertTrue(mainUntil(10.seconds) { waitForIdle(); toasts.current?.toast?.text == "Song deleted" }, "said ${toasts.current?.toast?.text}")
                assertNull(sheets.open)
            }
            assertEquals(listOf("Paper Lantern.mp3", "Tide Bell.lrc"), files())
            assertEquals(listOf(kept), core.book.value.queues.single().items.map { it.song })
            assertTrue(mainUntil(10.seconds) { listed() == listOf(kept) }, "listed ${listed()}")
            val lists = runBlocking { graph.playlists.state.first { it.playlists.isNotEmpty() } }
            assertEquals(listOf(kept) to emptyList(), lists.playlists.single().songs to lists.favouriteSongs)
        } finally {
            offline.close()
            own.close()
        }
    }

    @Test
    fun sharedSongsGoAsTheirFilesAndOneGoneMeanwhileStopsThemAll() = runBlocking {
        val own = OwnSettings()
        val songs = own.folder / "Documents"
        own.start()
        try {
            IosLibraryGraph.close()
            val source = IosLibraryGraph.graph { songs }.source
            val names = listOf("Harbour Glass/01 Paper Lantern.m4a", "Low Water #2 50%?.mp3")
            names.forEach { name ->
                val file = songs / name
                FileSystem.SYSTEM.createDirectories(checkNotNull(file.parent))
                FileSystem.SYSTEM.write(file) { writeUtf8("made-up song") }
            }
            val both = names.map { lantern.copy(ref = SongRef("kjb-docs:/$it")) }
            val opened = mutableListOf<List<NSURL>>()
            assertEquals(Shared.Opened, shareSongFiles(both, source::fileOf) { opened.add(it) })
            assertEquals(names.map { FileSystem.SYSTEM.canonicalize(songs / it).toString() }, opened.single().map { it.path })
            assertTrue(opened.single().all { it.fileURL })
            assertEquals(Shared.Failed(2), shareSongFiles(both, source::fileOf) { false })
            // Files found go on to the window's screen; a test binary has no window, so nothing opens.
            var askedForScreen = 0
            assertEquals(Shared.Failed(2), IosShareSheet { askedForScreen++; null }.shareSongs(both, Song::title))
            assertEquals(1, askedForScreen, "asked where to show the share sheet")
            // From here on through the graph's own share sheet, which must refuse before it asks for the window.
            val sheet = IosUiGraph.shareSheet
            FileSystem.SYSTEM.delete(songs / names[0])
            assertEquals(Shared.NotFound(1), sheet.shareSongs(both, Song::title))
            assertEquals(Shared.Failed(0), sheet.shareSongs(emptyList(), Song::title))
            assertEquals(Shared.TooMany, sheet.shareSongs(List(SHARE_SONGS_MAX + 1) { both[1] }, Song::title))
        } finally {
            IosLibraryGraph.close()
            own.close()
        }
    }

    @Test
    fun theShareSheetIsShownFromTheMainThreadWhoeverCalls() {
        val askedOnMain = mutableListOf<Boolean>()
        val worker = CoroutineScope(Dispatchers.Default).launch { IosShareSheet { askedOnMain += NSThread.isMainThread; null }.shareText("made-up words") }
        val end = TimeSource.Monotonic.markNow() + 10.seconds
        while (!worker.isCompleted && end.hasNotPassedNow()) NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
        assertTrue(worker.isCompleted, "the share never ended")
        assertEquals(listOf(true), askedOnMain)
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun theShareSheetHasAPlaceToStandWhereIosShowsItAsAPopover() {
        val top = UIViewController()
        top.view.setFrame(CGRectMake(0.0, 0.0, 300.0, 500.0))
        // Never a UIActivityViewController in a test: making one starts Apple's share service a little later, which stops a
        // process that is no app (Mac run 51722477500's crash report).
        val sheet = UIViewController().apply { modalPresentationStyle = UIModalPresentationPopover }
        val popover = checkNotNull(shareSheetOn(top, sheet).popoverPresentationController) { "a controller shown as a popover has no popover" }
        assertEquals(top.view, popover.sourceView)
        assertEquals(listOf(150.0, 250.0, 0.0, 0.0), popover.sourceRect.useContents { listOf(origin.x, origin.y, size.width, size.height) })
        assertEquals(0uL, popover.permittedArrowDirections)
    }
}

package app.lyrify.ui

import android.content.ComponentName
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.huddle.Friend
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleStorage
import app.lyrify.huddle.Messages
import app.lyrify.library.CollectionKind
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.search.SearchGraph
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.ListPeriod
import app.lyrify.settings.ListSort
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.Settings
import app.lyrify.settings.SongList
import app.lyrify.settings.SortSongs
import app.lyrify.settings.ThemeChoice
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayStats
import app.lyrify.stats.SongPlays
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.recapMonthOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.fakes.RoboCursor
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.datetime.toKotlinYearMonth

/**
 * Library at 7,000 songs (area council u4, 2026-12-03): its lists sort off the main thread, once per change the user
 * made, and a ledger write rebuilds no list it does not change. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class LibrarySmoothnessTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun albumsAndArtistsSortOnceOffTheMainThreadAndShowNothingBeforeTheirPlaysAreRead() {
        val sorts = Collections.synchronizedList(mutableListOf<Thread>())
        val byName = Collections.synchronizedList(mutableListOf<Thread>())
        var plays by mutableStateOf<Map<String, SongPlays>?>(null)
        var shown: List<String>? = listOf("never composed")
        var named: List<String>? = null
        compose.setContent {
            shown = rememberSorted(plays, "made-up key") {
                sorts += Thread.currentThread()
                listOf("Kit Calloway", "Juniper Vale")
            }
            // A sort that needs no plays has them at once (empty): it sorts once too.
            named = rememberSorted(emptyMap(), "made-up name key") {
                byName += Thread.currentThread()
                listOf("Rook Ashby")
            }
            Text(shown.orEmpty().joinToString())
        }
        compose.waitForIdle()
        // A sort by plays waits for them: nothing yet, and nothing sorted.
        assertNull(shown)
        assertEquals(0, sorts.size)
        compose.runOnUiThread { plays = emptyMap() }
        compose.waitForIdle()
        compose.waitUntil(5_000) { shown != null }
        compose.waitForIdle()
        assertEquals(listOf("Kit Calloway", "Juniper Vale"), shown)
        assertEquals("sorts", 1, sorts.size)
        assertNotSame(Looper.getMainLooper().thread, sorts.single())
        assertEquals(listOf("Rook Ashby"), named)
        assertEquals("sorts by name", 1, byName.size)
        assertNotSame(Looper.getMainLooper().thread, byName.single())
    }

    @Test
    fun aLedgerWriteRedrawsTheRowWhoseLyricsItChangedNeverThePageAroundIt() {
        val ledger = mutableStateOf(LedgerState())
        var pages = 0
        compose.setContent {
            Shell(ledger) {
                val ui = rememberLibraryUi() ?: return@Shell
                SideEffect { pages++ }
                SongListFrame(ui, songs, QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }) { list -> songRows(list) }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Kit made-up song 1", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val before = pages
        val synced = compose.activity.getString(R.string.lib_mark_synced)
        assertEquals(0, compose.onAllNodesWithContentDescription(synced, substring = true).fetchSemanticsNodes().size)
        // A sweep looks one song up: its row says so, and the page with every other row is left as it was.
        val song = songs.first()
        compose.runOnUiThread { ledger.value = ledger.value.put(LedgerEntry(song.path, song.title, durationMs = song.durationMs, status = LyricsStatus.SYNCED, updatedAt = 1L)) }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithContentDescription(synced, substring = true).fetchSemanticsNodes().size)
        assertEquals("the page composed again", before, pages)
    }

    @Test
    fun songsWithALyricsStatusListByTitleAndTakeInALedgerWrite() {
        val ledger = mutableStateOf(LedgerState().put(synced(songs[3])))
        useLibrary(songs.reversed())
        compose.setContent { Shell(ledger) { SongsPage(Page.Songs(status = LyricsStatus.SYNCED)) } }
        compose.waitUntil(10_000) { rows().isNotEmpty() }
        assertEquals(listOf("Kit made-up song 4"), rows())
        // A sweep finds synced lyrics for another song: filtered in off the main thread, in its place by title.
        compose.runOnUiThread { ledger.value = ledger.value.put(synced(songs[1])) }
        compose.waitForIdle()
        compose.waitUntil(5_000) { rows().size == 2 }
        assertEquals(listOf("Kit made-up song 2", "Kit made-up song 4"), rows())
    }

    /** Owner-approved words (2026-12-04): a playlist whose songs are all hidden or gone said "No songs yet". */
    @Test(timeout = 60_000)
    fun aPlaylistWhoseSongsAreAllHiddenOrGoneSaysSoWithItsCount() {
        val library = Library.of(songs, Settings())
        val gone = (1..3).map { SongRef("/storage/emulated/0/Music/KJB test/Gone/Kit gone song $it.mp3") }
        val playlists = PlaylistsState(playlists = listOf(Playlist("p-gone", "Made-up road trip", gone, createdAt = 1)))
        val ui = LibraryUi(LibraryState.Ready(library), Settings(), playlists, ledgerState = mutableStateOf(LedgerState()))
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { PlaylistPage(ui, library, "p-gone") } }

        compose.waitUntil(5_000) { compose.onAllNodesWithText("No songs to show").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, compose.onAllNodesWithText("Its 3 songs are hidden or not on this phone.").fetchSemanticsNodes().size)
    }

    @Test
    fun aSongListKeepsItsPlaceOverATurnOfThePhoneWhileItsSongsAreSortedAgain() {
        // A turn of the phone or the process ending: the list's place is restored while the songs are still sorted, off
        // the main thread. Laid out with its header alone, it had lost that place and come back at the top.
        val many = (1..60).map { made("Kit made-up song %02d".format(it)) }
        val ui = LibraryUi(LibraryState.Ready(Library.of(many, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        var state: LazyListState? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) {
                // Sorted after the first frame, as every sorted list is.
                val sorted by produceState<List<Song>?>(null) { value = many }
                val list = rememberLazyListState().also { state = it }
                SongListFrame(ui, sorted.orEmpty(), QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }, state = list, loaded = sorted != null) { page ->
                    item(key = "header") { ListHeader(page.songs.size, R.plurals.lib_noun_songs, page::shuffle, { page.play() }) }
                    songRows(page)
                }
            }
        }
        compose.waitUntil(5_000) { rows().isNotEmpty() }
        compose.runOnIdle { runBlocking { state!!.scrollToItem(41) } }
        compose.waitForIdle()
        assertEquals("Kit made-up song 41", rows().first())
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.waitUntil(5_000) { rows().isNotEmpty() }
        assertEquals("Kit made-up song 41", rows().first())
    }

    @Test
    fun favouritesByTitleKeepItsPlaceOverATurnOfThePhone() {
        // Council round 2 (Grok P2): Favourites laid out its head alone while its songs were sorted by title, so the
        // place restored after a turn of the phone was lost and the list came back at the top.
        val many = (1..60).map { made("Kit made-up song %02d".format(it)) }
        val settings = Settings().let { it.copy(library = it.library.copy(listSorts = mapOf(SongList.FAVOURITES to ListSort(SortSongs.TITLE)))) }
        val library = Library.of(many.reversed(), settings)
        val ui = LibraryUi(LibraryState.Ready(library), settings, PlaylistsState(favouriteSongs = many.reversed().map { it.ref }), ledgerState = mutableStateOf(LedgerState()))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { FavouritesPage(ui, library, root = false) } }
        compose.waitUntil(5_000) { rows().isNotEmpty() }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(41)
        compose.waitForIdle()
        val top = rows().first()
        assertTrue(top, top > "Kit made-up song 30")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.waitUntil(5_000) { rows().isNotEmpty() }
        assertEquals(top, rows().first())
    }

    @Test
    fun favouritesByDateAddedListTheNewestFirstAndTheOtherWayRoundAsTheSheetSays() {
        // Owner's report (2026-12-04): Favourites by Date added, Newest first, did not list the newest first. Chosen in
        // the sheet as the owner does; titles and the favourites' own order are neither date order.
        val activity = compose.activity
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library
        val ash = made("Kit made-up song Ash").copy(addedAt = 3_000_000L)
        val cedar = made("Kit made-up song Cedar").copy(addedAt = 2_000_000L)
        val birch = made("Kit made-up song Birch").copy(addedAt = 1_000_000L)
        val library = Library.of(listOf(ash, birch, cedar), Settings())
        val playlists = PlaylistsState(favouriteSongs = listOf(cedar, birch, ash).map { it.ref })
        runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(listSorts = it.library.listSorts - SongList.FAVOURITES)) }) }
        try {
            compose.setContent {
                val ledger = remember { mutableStateOf(LedgerState()) }
                Shell(ledger) {
                    val settings by remember { Lyrify.settings(activity).settings }.collectAsState(null)
                    settings?.let { read -> FavouritesPage(remember(read) { LibraryUi(LibraryState.Ready(library), read, playlists, ledgerState = ledger) }, library, root = false) }
                }
            }
            val newest = listOf(ash, cedar, birch).map { it.title }
            compose.waitUntil(5_000) { rows() == listOf(cedar, birch, ash).map { it.title } }
            compose.onAllNodesWithContentDescription(activity.getString(R.string.lib_sort_by, activity.getString(R.string.lib_sort_custom))).onFirst().performClick()
            compose.onAllNodesWithText(activity.getString(R.string.lib_sort_date_added)).onFirst().performClick()
            compose.waitUntil(5_000) { rows() == newest }
            compose.onAllNodesWithText(activity.getString(R.string.lib_way_oldest)).onFirst().performClick()
            compose.waitUntil(5_000) { rows() == newest.reversed() }
            compose.onAllNodesWithText(activity.getString(R.string.lib_way_newest)).onFirst().performClick()
            compose.waitUntil(5_000) { rows() == newest }
            assertEquals(ListSort(SortSongs.RECENTLY_ADDED), runBlocking { Lyrify.settings(activity).settings.first() }.library.sortOf(SongList.FAVOURITES))
        } finally {
            runBlocking { Lyrify.settings(activity).update { it.copy(library = before) } }
        }
    }

    @Test
    fun favouritesByDateAddedGoByWhenEachBecameAFavouriteTheUndatedAfterByTheirFiles() {
        // Owner's call (2026-12-04, A): on Favourites, Date added is when the song became a favourite, newest first even
        // when its file is the oldest. Songs with no such date (made favourites before KJB kept it, or imported) come
        // after, by their files' date the same way round.
        val birch = made("Kit made-up song Birch").copy(addedAt = 1_000_000L)
        val ash = made("Kit made-up song Ash").copy(addedAt = 3_000_000L)
        val dune = made("Kit made-up song Dune").copy(addedAt = 4_000_000L)
        val elm = made("Kit made-up song Elm").copy(addedAt = 500_000L)
        val library = Library.of(listOf(ash, birch, dune, elm), Settings())
        val playlists = PlaylistsState(favouriteSongs = listOf(elm, dune, ash, birch).map { it.ref }, favouriteAdded = mapOf(birch.path to 30_000_000L, ash.path to 20_000_000L))
        var sort by mutableStateOf(ListSort(SortSongs.RECENTLY_ADDED))
        compose.setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            Shell(ledger) {
                val settings = Settings().let { it.copy(library = it.library.copy(listSorts = mapOf(SongList.FAVOURITES to sort))) }
                FavouritesPage(remember(settings) { LibraryUi(LibraryState.Ready(library), settings, playlists, ledgerState = ledger) }, library, root = false)
            }
        }
        val newest = listOf(birch, ash, dune, elm).map { it.title }
        compose.waitUntil(5_000) { rows().size == 4 }
        assertEquals(newest, rows())
        sort = ListSort(SortSongs.RECENTLY_ADDED, reversed = true)
        val oldest = listOf(ash, birch, elm, dune).map { it.title }
        compose.waitUntil(5_000) { rows() == oldest }
    }

    @Test
    fun favouritesSongsSearchInThisListLeavesItsMatchesSaysNoMatchesForAMissAndHasNoHandlesWhileItHoldsWords() {
        val library = Library.of(songs, Settings())
        val ui = LibraryUi(LibraryState.Ready(library), Settings(), PlaylistsState(favouriteSongs = songs.map { it.ref }), ledgerState = mutableStateOf(LedgerState()))
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { FavouritesPage(ui, library, root = false) } }
        fun handles() = compose.onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().size
        compose.waitUntil(5_000) { rows().size == songs.size }
        // In their own order the songs have handles; a drag among the songs a search leaves would move ones it hides.
        assertEquals(songs.size, handles())
        compose.onNode(hasSetTextAction()).performTextInput("song 4")
        compose.waitUntil(5_000) { rows() == listOf("Kit made-up song 4") }
        assertEquals(0, handles())
        compose.onNode(hasSetTextAction()).performTextReplacement("made-up tune")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(compose.activity.getString(R.string.songs_no_match)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(emptyList<String>(), rows())
    }

    @Test
    fun favouritesSearchInThisListNarrowsTheHeadsLineCountAndWhatPlayPlaysToItsMatches() {
        val activity = compose.activity
        useLibrary(songs)
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        val library = Library.of(songs, Settings())
        val ui = LibraryUi(LibraryState.Ready(library), Settings(), PlaylistsState(favouriteSongs = songs.map { it.ref }), ledgerState = mutableStateOf(LedgerState()))
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { FavouritesPage(ui, library, root = false) } }
        compose.waitUntil(5_000) { rows().size == songs.size }
        compose.onNodeWithContentDescription("5 songs").assertExists()
        compose.onNode(hasSetTextAction()).performTextInput("song 4")
        compose.waitUntil(5_000) { rows() == listOf("Kit made-up song 4") }
        compose.onNodeWithText("1 song · 3 min").assertExists()
        compose.onNodeWithContentDescription("1 song").assertExists()
        tapPlay()
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); core.book.value.current?.source?.kind == SourceKind.FAVOURITES }
        assertEquals(listOf(songs[3].ref), core.book.value.current!!.items.map { it.song })
    }

    @Test
    fun favouritesSearchMatchingSomeKeepsItsPlaceOverATurnOfThePhoneShowingOnlyItsMatches() {
        // Grok review: the list stays unloaded until the kept search's matches are found again, so neither every favourite
        // nor none is laid out first and the place comes back among the matches alone.
        val many = (1..120).map { made("Kit made-up song %03d".format(it)) }
        val library = Library.of(many, Settings())
        val ui = LibraryUi(LibraryState.Ready(library), Settings(), PlaylistsState(favouriteSongs = many.map { it.ref }), ledgerState = mutableStateOf(LedgerState()))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { FavouritesPage(ui, library, root = false) } }
        compose.waitUntil(5_000) { rows().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("1")
        compose.waitUntil(5_000) { rows().first() == "Kit made-up song 001" && rows().all { "1" in it } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(25)
        compose.waitForIdle()
        val top = rows().first()
        assertTrue(top, top > "Kit made-up song 019")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.waitUntil(5_000) { rows().isNotEmpty() }
        assertEquals(top, rows().first())
        assertTrue("${rows()}", rows().all { "1" in it })
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aSongRowsLengthEndsTheArtistsLineEvenAfterAShortArtistAndNoNote() {
        val song = made("Kit made-up song 1").copy(artist = "Kit")
        val ui = LibraryUi(LibraryState.Ready(Library.of(listOf(song), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { Column(Modifier.width(300.dp)) { SongRow(song, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = {}) } } }
        compose.waitForIdle()
        // The artist's line in the 16 dp before the row's inner end: the length's last digit, not the blank after "Kit".
        val row = compose.onNodeWithContentDescription("Kit made-up song 1, ", substring = true).getBoundsInRoot()
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        val ys = (((row.top + row.bottom) / 2 + 2.dp).value * px).toInt() until ((row.bottom - 8.dp).value * px).toInt()
        val xs = ((row.right - 24.dp).value * px).toInt() until ((row.right - 8.dp).value * px).toInt()
        assertTrue("the length drawn at the line's end", ys.flatMap { y -> xs.map { x -> image.getPixel(x, y) } }.toSet().size > 1)
    }

    @Test
    fun talkBackHearsASongRowsLengthInWordsAfterItsArtist() {
        val song = made("Kit made-up song 1").copy(artist = "Kit")
        val ui = LibraryUi(LibraryState.Ready(Library.of(listOf(song), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { SongRow(song, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = {}) } }
        compose.waitForIdle()
        assertEquals(
            listOf("Kit made-up song 1, Kit, 3 minutes 20 seconds"),
            compose.onAllNodesWithContentDescription("Kit made-up song 1, ", substring = true).fetchSemanticsNodes().flatMap { it.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } },
        )
    }

    @Test
    fun favouritesSongsUnderTheirTabHaveSearchInThisListWithItsNoMatches() {
        val library = Library.of(songs, Settings())
        val playlists = PlaylistsState(favouriteSongs = songs.map { it.ref }, favouriteCollections = listOf(FavouriteCollection(CollectionKind.ALBUM, library.albums.single().key)))
        val ui = LibraryUi(LibraryState.Ready(library), Settings(), playlists, ledgerState = mutableStateOf(LedgerState()))
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { FavouritesPage(ui, library, root = false) } }
        compose.waitUntil(5_000) { rows().size == songs.size }
        compose.onNode(hasSetTextAction()).performTextInput("song 4")
        compose.waitUntil(5_000) { rows() == listOf("Kit made-up song 4") }
        compose.onNode(hasSetTextAction()).performTextReplacement("made-up tune")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(compose.activity.getString(R.string.songs_no_match)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(emptyList<String>(), rows())
    }

    @Test
    fun aSongRowWithLyricsDrawsTheLyricsIconAndOneWithoutNone() {
        // The row's own words are TalkBack's, so the icon is found by the composable that draws it.
        val icon = "app.lyrify.ui.LyricsIcon"
        val ledger = mutableStateOf(LedgerState().put(synced(songs[0])))
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = ledger)
        var song by mutableStateOf(songs[1])
        val none = composed(icon) {
            compose.setContent { Shell(ledger) { SongRow(song, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = {}) } }
            compose.waitForIdle()
        }
        val lyrics = composed(icon) {
            song = songs[0]
            compose.waitForIdle()
        }
        assertEquals(mapOf(icon to 0), none)
        assertTrue("$lyrics", lyrics.getValue(icon) > 0)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aFavouriteSongsRowDrawsTheCoralHeartAndSaysFavouriteAndAnotherSongsRowNeither() {
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(favouriteSongs = listOf(songs[0].ref)), ledgerState = mutableStateOf(LedgerState()))
        var theme by mutableStateOf(ThemeChoice.LIGHT)
        var heart = Color.Unspecified
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) {
                LyrifyTheme(DisplaySettings(theme)) {
                    heart = LocalBrandColors.current.highlight
                    Column(Modifier.width(300.dp)) { songs.take(2).forEach { SongRow(it, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = {}) } }
                }
            }
        }
        compose.waitForIdle()
        val favourite = compose.activity.getString(R.string.lib_favourite)
        fun row(title: String) = compose.onNodeWithContentDescription("$title, ", substring = true)
        assertEquals("Kit made-up song 1, Made-up artist, $favourite, 3 minutes 20 seconds", row("Kit made-up song 1").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        assertEquals("Kit made-up song 2, Made-up artist, 3 minutes 20 seconds", row("Kit made-up song 2").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        for (choice in listOf(ThemeChoice.LIGHT, ThemeChoice.DARK)) {
            compose.runOnUiThread { theme = choice }
            compose.waitForIdle()
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            assertTrue("the heart drawn, $choice", coralPixels(image, row("Kit made-up song 1").getBoundsInRoot(), heart).isNotEmpty())
            assertEquals("no heart drawn, $choice", 0, coralPixels(image, row("Kit made-up song 2").getBoundsInRoot(), heart).size)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun atFontScaleTwoOnANarrowPhoneTheHeartStaysWholeInsideTheRowAndTheArtistAndNoteGiveWay() {
        assertHeartWholeAtFontScaleTwo(mark = null)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun atFontScaleTwoOnANarrowPhoneASuggestedSongsHeartStaysWholeAndItsMarkGivesWayLast() {
        assertHeartWholeAtFontScaleTwo(mark = "Because you played Kit made-up artist all week")
    }

    @Test
    fun anAlbumsAndAnArtistsSongRowsSayFavouriteForTheirFavouriteSongsOnly() {
        val activity = compose.activity
        useLibrary(songs)
        val favourites = LibraryGraph.favourites(activity)
        val had = runBlocking { favourites.songs.first() }.any { it.path == songs[0].path }
        assertTrue(runBlocking { favourites.setSongs(listOf(songs[0].ref), true) })
        var page by mutableStateOf<Page.CollectionPages>(Page.Album(Library.of(songs, Settings()).albums.single().key))
        try {
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { CollectionPage(page) } }
            for (next in listOf(null, Page.Artist("Made-up artist"))) {
                if (next != null) compose.runOnUiThread { page = next }
                compose.waitForIdle()
                compose.waitUntil(10_000) { favouriteRows().keys.containsAll(listOf("Kit made-up song 1", "Kit made-up song 2")) }
                val shown = favouriteRows()
                assertEquals("$page", shown.keys.associateWith { it == "Kit made-up song 1" }, shown)
            }
        } finally {
            if (!had) runBlocking { favourites.setSongs(listOf(songs[0].ref), false) }
        }
    }

    @Test
    fun aSongFavouritedWhileItsListIsOpenGetsItsHeartAndLosesItWhenUnfavourited() {
        val favourites = LibraryGraph.favourites(compose.activity)
        val had = runBlocking { favourites.songs.first() }.any { it.path == songs[1].path }
        assertTrue(runBlocking { favourites.setSongs(listOf(songs[1].ref), false) })
        try {
            compose.setContent {
                Shell(remember { mutableStateOf(LedgerState()) }) {
                    val ui = rememberLibraryUi() ?: return@Shell
                    SongListFrame(ui, songs, QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }) { list -> songRows(list) }
                }
            }
            compose.waitUntil(10_000) { favouriteRows().keys.containsAll(listOf("Kit made-up song 1", "Kit made-up song 2")) }
            assertEquals(false, favouriteRows()["Kit made-up song 2"])
            assertTrue(runBlocking { favourites.setSongs(listOf(songs[1].ref), true) })
            compose.waitUntil(5_000) { favouriteRows()["Kit made-up song 2"] == true }
            assertEquals(false, favouriteRows()["Kit made-up song 1"])
            assertTrue(runBlocking { favourites.setSongs(listOf(songs[1].ref), false) })
            compose.waitUntil(5_000) { favouriteRows()["Kit made-up song 2"] == false }
        } finally {
            runBlocking { favourites.setSongs(listOf(songs[1].ref), had) }
        }
    }

    @Test
    fun aSongsLengthIsSmallTabularPrintInTheSecondaryInkOnOneLineSaidInWords() {
        var expected: TextStyle? = null
        compose.setContent {
            expected = MaterialTheme.typography.bodySmall.tabular().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            SongLength(307_000)
        }
        val laid = mutableListOf<TextLayoutResult>()
        compose.onNodeWithContentDescription("5 minutes 7 seconds").fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(laid)
        val input = laid.single().layoutInput
        assertEquals("5:07", input.text.text)
        assertEquals(expected!!.fontSize, input.style.fontSize)
        assertEquals(expected!!.fontFeatureSettings, input.style.fontFeatureSettings)
        assertEquals(expected!!.color, input.style.color)
        assertEquals(1, input.maxLines)
        assertFalse(input.softWrap)
    }

    @Test
    fun aBooksCardSaysWhereItStandsAndShowsNoSongLength() {
        // The card's words are TalkBack's, so its lines are found by the composables that draw them.
        val book = made("Kit made-up book").let { it.copy(ref = SongRef(it.path.replace(".mp3", ".m4b")), durationMs = 7_800_000) }
        val library = Library.of(listOf(book), Settings())
        val drawn = composed("app.lyrify.ui.StatusLines", "app.lyrify.ui.SongLength") {
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { BooksTab(library, PaddingValues(), reselect = 0, inLibrary = false, head = null) } }
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Kit made-up book, ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        }
        assertTrue("$drawn", drawn.getValue("app.lyrify.ui.StatusLines") > 0)
        assertEquals(0, drawn.getValue("app.lyrify.ui.SongLength"))
    }

    @Test
    fun withAFriendTheFriendsRowIsInTheFirstFrameLibrarysSongsShowIn() {
        // Nothing moves in above the first song after it shows (area council u4): the friends row, read before the
        // songs show, is in the same frame as them, never a frame later pushing them down.
        val activity = compose.activity
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleStorage
        val before = runBlocking { storage.state.first() }
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.LYRICS_LEVEL)
        runBlocking { assertTrue(storage.change { it.copy(friends = listOf(kit)) }) }
        useLibrary(songs)
        val invite = activity.getString(R.string.huddle_invite)
        try {
            compose.mainClock.autoAdvance = false
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
            repeat(500) {
                compose.mainClock.advanceTimeByFrame()
                if (rows().isNotEmpty()) {
                    assertEquals("the friends row", 1, compose.onAllNodesWithContentDescription(invite).fetchSemanticsNodes().size)
                    return
                }
                Thread.sleep(10)
            }
            fail("the songs never showed")
        } finally {
            runBlocking { storage.change { before } }
        }
    }

    @Test
    fun aLedgerWriteOnASongsPageComparesNoLedgerByItsEntries() {
        // Grok's review of u4fix: telling a written ledger from the last by its entries walks every song's on the main
        // thread, once per song a sweep looks up. The page tells them apart by which ledger it is.
        val compares = Collections.synchronizedList(mutableListOf<Thread>())
        // Written as the shell writes it: by which ledger it is.
        val ledger = mutableStateOf(LedgerState(entries = Counted(mapOf(songs[3].path to synced(songs[3]))) { compares += Thread.currentThread() }), referentialEqualityPolicy())
        useLibrary(songs)
        compose.setContent { Shell(ledger, lyricsOnce = true) { SongsPage(Page.Songs(status = LyricsStatus.SYNCED)) } }
        compose.waitUntil(10_000) { rows().isNotEmpty() }
        compose.runOnUiThread {
            ledger.value = LedgerState(entries = Counted(ledger.value.entries + (songs[1].path to synced(songs[1]))) { compares += Thread.currentThread() })
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { rows().size == 2 }
        assertEquals(emptyList<Thread>(), compares.filter { it == Looper.getMainLooper().thread })
    }

    @Test
    fun theRecapCardBecomingDueWhileLibraryShowsLeavesItsSongsShowing() {
        // Grok's review of u4fix: a month whose card was closed skips reading the recaps; when the next month's card
        // becomes due with the app still running, Library waited for that read with no rows at all, and lost its place.
        val activity = compose.activity
        val month = recapMonthOf(System.currentTimeMillis(), ZoneId.systemDefault()).toKotlinYearMonth()
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.nav.recapSeen
        runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(recapSeen = month)) }) }
        useLibrary(songs)
        try {
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
            compose.waitUntil(10_000) { rows().isNotEmpty() }
            compose.mainClock.autoAdvance = false
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(recapSeen = null)) }) }
            repeat(100) {
                compose.mainClock.advanceTimeByFrame()
                assertEquals("frame $it", 5, rows().size)
                Thread.sleep(10)
            }
        } finally {
            runBlocking { Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(recapSeen = before)) } }
        }
    }

    @Test
    fun underShowAllALedgerWriteSortsNothingAndMakesNoNewList() {
        // The lead's condition (2026-12-04): under Show All the Songs tab does not read a ledger write at all, so it
        // neither sorts nor lists again. A sort cannot be counted from outside, so this watches whether the tab reads the
        // write; under a Show filter it does (the filter of the kept sort), which shows the watch works.
        val reads = AtomicInteger()
        val written = mutableStateOf(LedgerState(), referentialEqualityPolicy())
        val ledger = object : State<LedgerState> {
            override val value: LedgerState
                get() = written.value.also { if (Throwable().stackTrace.any { "SongsTab" in it.className || "SongsTab" in it.methodName }) reads.incrementAndGet() }
        }
        val activity = compose.activity
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library.songFilter
        useLibrary(songs)
        try {
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = LyricsFilter.ALL)) }) }
            compose.setContent { Shell(ledger) { LibraryPage() } }
            compose.waitUntil(10_000) { rows().size == 5 }
            reads.set(0)
            compose.runOnUiThread { written.value = LedgerState().put(synced(songs[1])) }
            compose.waitForIdle()
            assertEquals("reads under Show All", 0, reads.get())
            assertEquals(5, rows().size)
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = LyricsFilter.SYNCED)) }) }
            compose.waitUntil(5_000) { rows().size == 1 }
            reads.set(0)
            compose.runOnUiThread { written.value = written.value.put(synced(songs[2])) }
            compose.waitUntil(5_000) { rows().size == 2 }
            assertTrue("reads under Show Synced", reads.get() > 0)
        } finally {
            runBlocking { Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = before)) } }
        }
    }

    @Test
    fun underAShowFilterASweepsWritesNeverHoldBackTheSongsOrAChangeOfFilter() {
        // Council round 2 (Opus P2-A): under a Show filter the songs were sorted where each ledger write restarted the
        // work, so a sweep writing faster than 7,000 songs sort kept the tab empty, and then on its old filter.
        val many = (1..7_000).map { made("Kit made-up song $it") }
        val written = mutableStateOf(LedgerState().put(synced(many[0])).put(synced(many[1])).put(synced(many[2]).copy(status = LyricsStatus.PLAIN_ONLY)), referentialEqualityPolicy())
        val activity = compose.activity
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library.songFilter
        useLibrary(many)
        // A sweep: a new ledger every few milliseconds.
        fun sweepUntil(shown: List<String>) {
            val until = System.currentTimeMillis() + 10_000
            while (rows() != shown && System.currentTimeMillis() < until) {
                compose.runOnUiThread { written.value = written.value.copy() }
                compose.mainClock.advanceTimeByFrame()
                Thread.sleep(5)
            }
            assertEquals(shown, rows())
        }
        try {
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = LyricsFilter.SYNCED)) }) }
            compose.mainClock.autoAdvance = false
            compose.setContent { Shell(written) { LibraryPage() } }
            sweepUntil(listOf("Kit made-up song 1", "Kit made-up song 2"))
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = LyricsFilter.PLAIN)) }) }
            sweepUntil(listOf("Kit made-up song 3"))
        } finally {
            compose.mainClock.autoAdvance = true
            runBlocking { Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = before)) } }
        }
    }

    @Test
    fun aSlowReadOfTheCardsFriendsSentNeverHoldsLibrarysSongsBack() {
        // The lead's condition (2026-12-04): what leads the list is read from the phone only, and a piece slow to read at
        // a cold start (here the cards friends sent, held behind the history's move) is left out until it is read.
        val huddle = HuddleGraph.huddle(compose.activity)
        val moving = Huddle::class.java.getDeclaredField("moving").apply { isAccessible = true }.get(huddle) as Mutex
        val inHistory = Huddle::class.java.getDeclaredField("inHistory").apply { isAccessible = true }
        runBlocking { moving.lock() }
        inHistory.setBoolean(huddle, false)
        useLibrary(songs)
        try {
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
            val until = System.currentTimeMillis() + 3_000
            while (rows().isEmpty() && System.currentTimeMillis() < until) {
                compose.mainClock.advanceTimeBy(50)
                Thread.sleep(20)
            }
            assertEquals(5, rows().size)
        } finally {
            moving.unlock()
        }
    }

    @Test
    fun aChangeThatKeepsTheOrderStillHeadsTheSongsAgain() {
        // Council round 2 (Opus P3-A): a change that left the songs in the same order kept the old headings, as a ledger
        // write may (Last played after a replay of the top song). Here Show file names: the same order, new letters.
        val named = songs.mapIndexed { at, song -> song.copy(ref = SongRef("/storage/emulated/0/Music/KJB test/Made up/Wren ${at + 1}.mp3")) }
        val activity = compose.activity
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library
        useLibrary(named)
        try {
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = LyricsFilter.ALL, songSort = SortSongs.TITLE, showFileNames = false)) }) }
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
            compose.waitUntil(10_000) { rows().size == 5 }
            assertEquals(1, compose.onAllNodesWithText("K").fetchSemanticsNodes().size)
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(showFileNames = true)) }) }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("W").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, compose.onAllNodesWithText("K").fetchSemanticsNodes().size)
        } finally {
            runBlocking { Lyrify.settings(activity).update { it.copy(library = before) } }
        }
    }

    @Test
    fun theMonthsRecapAnswerKeptFromItsFirstReadShowsTheCardWithTheFirstSongs() {
        // Council round 2 (Opus P3-C): each cold start of a month waited for a read of the whole play log before the
        // first rows. The answer of the month's first read is kept: the card is in the first frame while the read is held,
        // and the read, still made, sets it right (an empty log here: no recap, so the card goes and the answer is kept).
        val activity = compose.activity
        val held = PlayStats::class.java.getDeclaredField("held").apply { isAccessible = true }.get(StatsGraph.stats(activity)) as Mutex
        val month = recapMonthOf(System.currentTimeMillis(), ZoneId.systemDefault()).toKotlinYearMonth()
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.nav
        runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(recapSeen = null, recapRead = month, recapDue = true)) }) }
        useLibrary(songs)
        val ready = activity.getString(R.string.insights_recap_ready)
        runBlocking { held.lock() }
        try {
            compose.mainClock.autoAdvance = false
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
            run {
                repeat(500) {
                    compose.mainClock.advanceTimeByFrame()
                    if (rows().isNotEmpty()) {
                        assertEquals("the recap card", 1, compose.onAllNodesWithText(ready).fetchSemanticsNodes().size)
                        return@run
                    }
                    Thread.sleep(10)
                }
                fail("the songs never showed")
            }
            held.unlock()
            compose.mainClock.autoAdvance = true
            compose.waitUntil(10_000) { runBlocking { Lyrify.settings(activity).settings.first() }.nav.recapDue == false }
            compose.waitUntil(5_000) { compose.onAllNodesWithText(ready).fetchSemanticsNodes().isEmpty() }
            assertEquals(month, runBlocking { Lyrify.settings(activity).settings.first() }.nav.recapRead)
        } finally {
            if (held.isLocked) held.unlock()
            compose.mainClock.autoAdvance = true
            runBlocking { Lyrify.settings(activity).update { it.copy(nav = before) } }
        }
    }

    @Test
    fun aLedgerWriteLeavesTheFriendsRowAsItWas() {
        // Council round 2 (Opus P3-D): the friends row read the whole ledger for its sheets, so each song a sweep looked
        // up drew it again.
        val activity = compose.activity
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleStorage
        val before = runBlocking { storage.state.first() }
        val kit = Friend("f-kit", "Kit", "o-kit", "i-kit", "ok", "ik", "j-kit", addedAt = 1, self = "s-kit", level = Messages.LYRICS_LEVEL)
        runBlocking { assertTrue(storage.change { it.copy(friends = listOf(kit)) }) }
        val written = mutableStateOf(LedgerState(), referentialEqualityPolicy())
        useLibrary(songs)
        try {
            compose.setContent { Shell(written) { LibraryPage() } }
            compose.waitUntil(10_000) { rows().isNotEmpty() && compose.onAllNodesWithContentDescription(activity.getString(R.string.huddle_invite)).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            val drawn = composed("app.lyrify.ui.HuddleFriends") {
                songs.forEach { song ->
                    compose.runOnUiThread { written.value = written.value.put(synced(song)) }
                    compose.waitForIdle()
                }
            }
            assertEquals(mapOf("app.lyrify.ui.HuddleFriends" to 0), drawn)
        } finally {
            runBlocking { storage.change { before } }
        }
    }

    @Test
    fun theSortSheetCountsEachFilterOffTheMainThreadAndComparesNoLedgerByItsEntries() {
        // Council round 2 (Grok P3): with the sort sheet open, each ledger write compared the ledger by its entries and
        // counted every song's lyrics on the main thread.
        val reads = Collections.synchronizedList(mutableListOf<Thread>())
        val written = mutableStateOf(LedgerState(entries = Counted(mapOf(songs[0].path to synced(songs[0]))) { reads += Thread.currentThread() }), referentialEqualityPolicy())
        val activity = compose.activity
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library
        useLibrary(songs)
        try {
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = LyricsFilter.ALL, songSort = SortSongs.TITLE)) }) }
            compose.setContent { Shell(written, lyricsOnce = true) { LibraryPage() } }
            compose.waitUntil(10_000) { rows().size == 5 }
            compose.onAllNodesWithContentDescription(activity.getString(R.string.lib_sort_by, activity.getString(R.string.lib_sort_title))).onFirst().performClick()
            val plain = activity.getString(R.string.lib_filter_plain)
            compose.waitUntil(5_000) { compose.onAllNodesWithText(plain, substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnUiThread { written.value = LedgerState(entries = Counted(written.value.entries + (songs[1].path to synced(songs[1]))) { reads += Thread.currentThread() }) }
            compose.waitForIdle()
            compose.waitUntil(5_000) { reads.isNotEmpty() }
            assertEquals(emptyList<Thread>(), reads.filter { it == Looper.getMainLooper().thread })
        } finally {
            runBlocking { Lyrify.settings(activity).update { it.copy(library = before) } }
        }
    }

    @Test
    fun aFlingPastTheRowsOfAListWithTheThumbLeavesTheThumbAsItWasButItsWordsFollow() {
        // Council round 2 (Grok P3): the thumb worked out its words (the row, or the month by date added) as it was
        // drawn, so it was drawn again for every row a fling passed, while they show only in a drag and to TalkBack.
        val names = (1..300).map { "Kit made-up row $it" }
        val state = LazyListState()
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) {
                val index = remember { listIndex(names) { null } }
                IndexedList(index, state, PaddingValues()) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        items(names, key = { it }) { name -> Text(name, Modifier.height(64.dp)) }
                    }
                }
            }
        }
        compose.waitForIdle()
        // One fling: the thumb shows and fades, and is drawn only for that.
        val drawn = composed("app.lyrify.ui.ListHandle") {
            compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.9f, endY = bottom * 0.1f, durationMillis = 300) }
            compose.waitForIdle()
        }
        val first = state.firstVisibleItemIndex
        assertTrue("$first", first > 20)
        assertTrue("$drawn", drawn.getValue("app.lyrify.ui.ListHandle") <= 6)
        val words = compose.onNodeWithContentDescription(compose.activity.getString(R.string.index_handle)).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals(compose.activity.getString(R.string.index_row_state, first + 1, 300), words)
    }

    @Test
    fun aSongListStillReadAfterLibrarysWaitShowsTheLookingUpGlyphAndNothingBefore() {
        // Council round 2 (Opus P3-E): More like this, For you and the other song pages showed only their top bar while
        // their songs were read. Once Library's wait for what leads it is over, the glyph KJB sweeps while it looks
        // something up shows, with no words; never before, so a quick read shows no flash of it.
        val glyph = "app.lyrify.ui.BrandGlyph"
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        compose.mainClock.autoAdvance = false
        try {
            val early = composed(glyph) {
                compose.setContent {
                    Shell(remember { mutableStateOf(LedgerState()) }) {
                        SongListFrame(ui, emptyList(), QueueSource(SourceKind.FAVOURITES, "favourites", ""), topBar = { _, _ -> }, loaded = false) {}
                    }
                }
                compose.mainClock.advanceTimeBy(200)
            }
            assertEquals(mapOf(glyph to 0), early)
            val late = composed(glyph) { compose.mainClock.advanceTimeBy(100) }
            assertTrue("$late", late.getValue(glyph) > 0)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun favouritesWithSearchTextKeepTheirPlaceOverATurnOfThePhone() {
        // Council round 3 (Grok P2): with text in Search in this list, Favourites laid out its head and the field before
        // the songs the search leaves were found again, so the place restored after a turn of the phone was lost.
        val many = (1..60).map { made("Kit made-up song %02d".format(it)) }
        val library = Library.of(many, Settings())
        val ui = LibraryUi(LibraryState.Ready(library), Settings(), PlaylistsState(favouriteSongs = many.map { it.ref }), ledgerState = mutableStateOf(LedgerState()))
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { FavouritesPage(ui, library, root = false) } }
        compose.waitUntil(5_000) { rows().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("made-up")
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(41)
        compose.waitForIdle()
        val top = rows().first()
        assertTrue(top, top > "Kit made-up song 30")
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.waitUntil(5_000) { rows().isNotEmpty() }
        assertEquals(top, rows().first())
    }

    @Test
    fun favouritesStillSortedAfterLibrarysWaitShowTheLookingUpGlyph() {
        // Council round 3 (Grok P3): Favourites' frame showed no glyph while a key's order was worked out, as the other
        // song pages do after the same wait.
        val glyph = "app.lyrify.ui.BrandGlyph"
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        compose.mainClock.autoAdvance = false
        try {
            val early = composed(glyph) {
                compose.setContent {
                    Shell(remember { mutableStateOf(LedgerState()) }) {
                        SongPageFrame(ui, emptyList(), QueueSource(SourceKind.FAVOURITES, "favourites", ""), topBar = { _, _ -> }, loaded = false) { _, _ -> }
                    }
                }
                compose.mainClock.advanceTimeBy(200)
            }
            assertEquals(mapOf(glyph to 0), early)
            val late = composed(glyph) { compose.mainClock.advanceTimeBy(100) }
            assertTrue("$late", late.getValue(glyph) > 0)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun theLookingUpGlyphSweepsOnlyWhileItsPageShows() {
        // Council round 3 (Opus P3-1): the glyph swept every frame on a page kept but not shown: Library behind another
        // dock destination, a tab beside the one shown, or Library under the player.
        val glyph = "app.lyrify.ui.BrandGlyph"
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        var headed by mutableStateOf(false)
        var current by mutableStateOf(true)
        var nav: Navigator? = null
        compose.mainClock.autoAdvance = false
        try {
            val hidden = composed(glyph) {
                compose.setContent {
                    Shell(remember { mutableStateOf(LedgerState()) }) {
                        nav = LocalNavigator.current
                        CompositionLocalProvider(LocalLayerHeaded provides headed, LocalTabCurrent provides current) {
                            SongListFrame(ui, emptyList(), QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }, loaded = false) {}
                        }
                    }
                }
                compose.mainClock.advanceTimeBy(600)
                // Each change is let through before the clock moves on (writes outside a frame wait for the idle loop).
                compose.runOnUiThread {
                    headed = true
                    current = false
                }
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(600)
                compose.runOnUiThread {
                    current = true
                    nav!!.show(FullScreen.Player)
                }
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(600)
            }
            assertEquals(mapOf(glyph to 0), hidden)
            val shown = composed(glyph) {
                compose.runOnUiThread { nav!!.close(FullScreen.Player) }
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(600)
            }
            assertTrue("$shown", shown.getValue(glyph) > 0)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun builtInRowsKeepTheirTwoLinesWhileTheirCountsAreRead() {
        // Council round 3 (Opus P3-2): a built-in row drew its name alone in the middle, then moved it up as its count
        // arrived; with large words the row grew and pushed the rows under it. Most played over 30 days reads the plays
        // Insights keep, held here, so the row is measured before its count and again after.
        val activity = compose.activity
        val held = PlayStats::class.java.getDeclaredField("held").apply { isAccessible = true }.get(StatsGraph.stats(activity)) as Mutex
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library
        useLibrary(songs)
        val name = activity.getString(R.string.lib_most_played)
        fun row() = compose.onAllNodesWithContentDescription(name, substring = true).fetchSemanticsNodes()
            .firstOrNull { it.config[SemanticsProperties.ContentDescription].first().let { words -> words == name || words.startsWith("$name, ") } }
        runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(listPeriods = it.library.listPeriods + (SongList.MOST_PLAYED to ListPeriod.DAYS_30))) }) }
        runBlocking { held.lock() }
        try {
            compose.setContent {
                Shell(remember { mutableStateOf(LedgerState()) }) {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) { PlaylistsPage() }
                }
            }
            compose.waitUntil(10_000) { row() != null }
            // Its height read now: a node's size is read from the row as it is at the time.
            val unread = row()!!.let { node ->
                assertEquals(name, node.config[SemanticsProperties.ContentDescription].first())
                node.size.height
            }
            held.unlock()
            compose.waitUntil(10_000) { row()?.config?.get(SemanticsProperties.ContentDescription)?.first() != name }
            assertEquals(unread, row()!!.size.height)
        } finally {
            if (held.isLocked) held.unlock()
            runBlocking { Lyrify.settings(activity).update { it.copy(library = before) } }
        }
    }

    @Test
    fun aSlideThatLandsOnTheLetterStripStaysTheStripsEvenLeaningSideways() {
        // Council round 3 (Grok P3): a slide on the strip more sideways than upright turned Library's tab.
        slideLeaningSidewaysOnTheIndex(lettered = true)
    }

    @Test
    fun aSlideThatLandsOnTheListHandleStaysTheHandlesEvenLeaningSideways() {
        // Grok's review of round 3: the handle, a list's index by date, year, plays or length, still let the tab take it.
        slideLeaningSidewaysOnTheIndex(lettered = false)
    }

    /**
     * Two tab pages, the first a long list with the letter strip ([lettered]) or the handle: a drag of the list wakes it,
     * then a finger lands on it and slides down and well to the side. The list moves; the tab stays.
     */
    private fun slideLeaningSidewaysOnTheIndex(lettered: Boolean) {
        val names = ('A'..'Z').flatMap { letter -> (1..12).map { "$letter made-up row $it" } }
        val state = LazyListState()
        var tabs: TabPager<String>? = null
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) {
                val pager = rememberTabPager(listOf("one", "two"), 0) {}.also { tabs = it }
                TabPages(pager, Modifier.fillMaxSize()) { tab ->
                    val list = if (tab == "one") state else rememberLazyListState()
                    val index = remember { listIndex(names) { if (lettered) IndexKey.Name(it) else null } }
                    IndexedList(index, list, PaddingValues()) {
                        LazyColumn(Modifier.fillMaxSize(), state = list) {
                            items(names, key = { it }) { name -> Text(name, Modifier.height(64.dp)) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            compose.onRoot().performTouchInput { swipeUp(startY = bottom * 0.8f, endY = bottom * 0.6f, durationMillis = 200) }
            compose.mainClock.advanceTimeBy(100)
            val before = state.firstVisibleItemIndex
            val handle = if (lettered) null else compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.index_handle)).onFirst().getBoundsInRoot()
            compose.onRoot().performTouchInput {
                down(handle?.let { Offset(((it.left + it.right) / 2).toPx(), ((it.top + it.bottom) / 2).toPx()) } ?: Offset(right - 20f, centerY))
                repeat(8) { moveBy(Offset(-30f, 12f)) }
                up()
            }
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals(0, tabs!!.pager.currentPage)
            assertNotEquals(before, state.firstVisibleItemIndex)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun theSortSheetOpensWithEachFiltersCountSoNoChipWidens() {
        // Council round 3 (Opus P3-4): the filter chips showed before their counts, and each grew as its count arrived
        // while the sheet slid in.
        val activity = compose.activity
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library
        useLibrary(songs)
        try {
            runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(songFilter = LyricsFilter.ALL, songSort = SortSongs.TITLE)) }) }
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
            compose.waitUntil(10_000) { rows().size == 5 }
            compose.mainClock.autoAdvance = false
            compose.onAllNodesWithContentDescription(activity.getString(R.string.lib_sort_by, activity.getString(R.string.lib_sort_title))).onFirst().performClick()
            val plain = activity.getString(R.string.lib_filter_plain)
            run {
                repeat(500) {
                    compose.mainClock.advanceTimeByFrame()
                    if (compose.onAllNodesWithText(plain, substring = true).fetchSemanticsNodes().isNotEmpty()) {
                        // All's count (5 songs) is on its chip from the sheet's first frame.
                        assertTrue("the counts with the chips", compose.onAllNodesWithText("5").fetchSemanticsNodes().isNotEmpty())
                        return@run
                    }
                    Thread.sleep(10)
                }
                fail("the sheet never opened")
            }
        } finally {
            compose.mainClock.autoAdvance = true
            runBlocking { Lyrify.settings(activity).update { it.copy(library = before) } }
        }
    }

    @Test
    fun anAlbumCardsCoverFillsItsWidthWithoutASubcompositionPerCard() {
        // Council round 2 (Grok P3): each card measured its width in a subcomposition of its own (BoxWithConstraints),
        // once per cell on an Albums fling.
        val drawn = composed("androidx.compose.foundation.layout.BoxWithConstraints") {
            compose.setContent {
                Column {
                    repeat(3) { at -> AlbumCard("Made-up album $at", "Made-up artist", songs[at], Modifier.width(160.dp)) {} }
                }
            }
            compose.waitForIdle()
        }
        assertEquals(mapOf("androidx.compose.foundation.layout.BoxWithConstraints" to 0), drawn)
        // The cover square across the card, then 8 dp, the title's 20 and the line's 18, and 8 dp under them.
        val card = compose.onAllNodesWithTag(ALBUM_CARD_TAG).onFirst().getBoundsInRoot()
        assertEquals(160f, (card.right - card.left).value, 0.5f)
        assertEquals(160f + 8f + 20f + 18f + 8f, (card.bottom - card.top).value, 1f)
    }

    @Test
    fun theBuiltInListsCountsNeverReadNoughtBeforeTheyAreRead() {
        // Council round 2 (Grok P3): Recently added and Not played started at 0 songs and read their counts after the
        // list showed. Until they are read, their rows say no count, as the Queues row does.
        val now = System.currentTimeMillis()
        useLibrary(songs.map { it.copy(addedAt = now) })
        val activity = compose.activity
        val added = activity.getString(R.string.lib_recently_added)
        val unplayed = activity.getString(R.string.lib_not_played)
        val nought = activity.resources.getQuantityString(R.plurals.lib_songs, 0, 0)
        val five = activity.resources.getQuantityString(R.plurals.lib_songs, 5, 5)
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { PlaylistsPage() } }
            val until = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < until) {
                compose.mainClock.advanceTimeByFrame()
                listOf(added, unplayed).forEach { list -> assertEquals(list, 0, compose.onAllNodesWithContentDescription("$list, $nought").fetchSemanticsNodes().size) }
                if (listOf(added, unplayed).all { compose.onAllNodesWithContentDescription("$it, $five").fetchSemanticsNodes().isNotEmpty() }) return
                // The counts are read off the main thread, in real time: each frame checks them before they land.
                Thread.sleep(10)
            }
            fail("the counts were never read")
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun aPeriodListsChipAndSearchInThisListNarrowItsLineAndWhatPlayPlaysAndTheChipIsKept() {
        val activity = compose.activity
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library
        val now = System.currentTimeMillis()
        // Three of 25 minutes added yesterday, two 40 days ago.
        useLibrary(songs.mapIndexed { at, song -> if (at < 3) song.copy(addedAt = now - 86_400_000L, durationMs = 1_500_000) else song.copy(addedAt = now - 40 * 86_400_000L) })
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        fun line(count: Int) = compose.onAllNodesWithText(activity.resources.getQuantityString(R.plurals.lib_songs, count, count) + " · ", substring = true).fetchSemanticsNodes().isNotEmpty()
        try {
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { CollectionPage(Page.BuiltIn(BuiltInList.RECENTLY_ADDED)) } }
            // Recently added opens on its 30 days, its length in hours and minutes as Insights say it.
            compose.waitUntil(10_000) { line(3) }
            compose.onNodeWithText("3 songs · 1 h 15 min").assertExists()
            // One chip of many picked at a time, as TalkBack hears it.
            compose.onNodeWithText("Past 60 days").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).performClick()
            compose.waitUntil(10_000) { line(5) }
            assertEquals(ListPeriod.DAYS_60, runBlocking { Lyrify.settings(activity).settings.first() }.library.periodOf(SongList.RECENTLY_ADDED))
            compose.onNodeWithText("Search in this list").assertExists()
            compose.onNode(hasSetTextAction()).performTextInput("song 4")
            compose.waitUntil(10_000) { line(1) }
            assertEquals(listOf("Kit made-up song 4"), rows())
            compose.onNodeWithContentDescription("1 song").assertExists()
            tapPlay()
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); core.book.value.current?.source?.kind == SourceKind.RECENTLY_ADDED }
            assertEquals(listOf(songs[3].ref), core.book.value.current!!.items.map { it.song })
            compose.onNode(hasSetTextAction()).performTextReplacement("made-up tune")
            compose.waitUntil(10_000) { compose.onAllNodesWithText(activity.getString(R.string.songs_no_match)).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            // Off the main thread, which it pumps: a chip's write still pending runs its change there (DataStore runs it
            // in the writer's context), and a blocked main thread would hold this write behind it for ever.
            val restored = scope.async { Lyrify.settings(activity).update { it.copy(library = before) } }
            compose.waitUntil(10_000) { restored.isCompleted }
            assertTrue("the settings put back", runBlocking { restored.await() })
        }
    }

    @Test
    fun notPlayedComesAfterRecentlyAddedInLibraryAndListsItsSongsInItsOwnOrderPlayingAsItsOwnQueue() {
        val activity = compose.activity
        useLibrary(songs)
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        var page by mutableStateOf(false)
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { if (page) CollectionPage(Page.BuiltIn(BuiltInList.NOT_PLAYED)) else PlaylistsPage() } }
        // Library's own lists, each one row: its name, then its count.
        fun top(name: String) = compose.onAllNodesWithContentDescription(name, substring = true).fetchSemanticsNodes()
            .firstOrNull { it.config[SemanticsProperties.ContentDescription].first().let { words -> words == name || words.startsWith("$name, ") } }?.boundsInRoot?.top
        val added = activity.getString(R.string.lib_recently_added)
        val unplayed = activity.getString(R.string.lib_not_played)
        compose.waitUntil(10_000) { top(added) != null && top(unplayed) != null }
        assertTrue(top(added)!! < top(unplayed)!!)
        page = true
        compose.waitUntil(10_000) { rows().size == songs.size }
        // Its own order, named on the head's chip and offered in the sort sheet.
        val own = activity.getString(R.string.lib_sort_by, "Never played first")
        assertTrue(compose.onAllNodesWithContentDescription(own).fetchSemanticsNodes().any { it.layoutInfo.isPlaced })
        tapPlay()
        compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); core.book.value.current?.source?.kind == SourceKind.NOT_PLAYED }
        assertEquals(songs.size, core.book.value.current!!.items.size)
        compose.onAllNodesWithContentDescription(own).filter(SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).onFirst().performClick()
        compose.onNodeWithText("Never played first").assertExists()
    }

    @Test
    fun withEverySongPlayedNotPlayedSaysSoUnderEachChipAndLibraryAndSearchCountItOverItsOwnChip() {
        val activity = compose.activity
        val before = runBlocking { Lyrify.settings(activity).settings.first() }.library
        val now = System.currentTimeMillis()
        val heard = listOf(made("Kit made-up heard song 1"), made("Kit made-up heard song 2"))
        // One played yesterday, one 40 days ago: both played over all time and the past 365 days, only the first in 30.
        val plays = heard.mapIndexed { at, song -> LoggedPlay(song.ref, now - (if (at == 0) 1 else 40) * 86_400_000L, 200_000, counted = true) }
        useLibrary(heard)
        // The play stats join the plays with the library they were first made with: made again here, put back after.
        val graph = StatsGraph::class.java.getDeclaredField("stats").apply { isAccessible = true }
        val kept = graph.get(StatsGraph)
        graph.set(StatsGraph, null)
        runBlocking { assertTrue(StatsGraph.log(activity).putAll(plays)) }
        runBlocking { assertTrue(Lyrify.settings(activity).update { it.copy(library = it.library.copy(listPeriods = it.library.listPeriods + (SongList.NOT_PLAYED to ListPeriod.ALL_TIME))) }) }
        var page by mutableStateOf(0)
        val none = activity.getString(R.string.lib_not_played) + ", " + activity.resources.getQuantityString(R.plurals.lib_songs, 0, 0)
        val wrong = mutableListOf<String>()
        fun shows(what: SemanticsMatcher) = runCatching { compose.waitUntil(10_000) { compose.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() } }.isSuccess
        try {
            compose.setContent {
                Shell(remember { mutableStateOf(LedgerState()) }) {
                    when (page) {
                        0 -> PlaylistsPage()
                        1 -> SearchPage()
                        else -> CollectionPage(Page.BuiltIn(BuiltInList.NOT_PLAYED))
                    }
                }
            }
            if (!shows(hasContentDescription(none))) wrong += "Library's row is not \"$none\""
            page = 1
            compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasSetTextAction()).performTextInput(activity.getString(R.string.lib_not_played))
            if (!shows(hasContentDescription(none))) wrong += "Search's row is not \"$none\""
            page = 2
            val title = "You've played every song"
            if (!shows(hasText(title)) || !shows(hasText(activity.getString(R.string.lib_not_played_empty)))) wrong += "all time does not say \"$title\" over its own line"
            compose.onNodeWithText(activity.resources.getQuantityString(R.plurals.lib_past_days, 365, 365)).performClick()
            // The chip's write landed, so the page read next is the 365 days', not the one before it.
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(activity.resources.getQuantityString(R.plurals.lib_past_days, 365, 365)) and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            if (!shows(hasText("Songs you haven't played in this time show here."))) wrong += "the past 365 days do not say the chip's line"
        } finally {
            runBlocking { StatsGraph.log(activity).removeAll(plays) }
            graph.set(StatsGraph, kept)
            // As the period list's test: the 365 days chip's write may still be pending on the main thread.
            val restored = scope.async { Lyrify.settings(activity).update { it.copy(library = before) } }
            compose.waitUntil(10_000) { restored.isCompleted }
            assertTrue("the settings put back", runBlocking { restored.await() })
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun notPlayedOverALibraryOfPodcastsAloneSaysNoSongsYetNotThatEverySongWasPlayed() {
        val activity = compose.activity
        useLibrary(listOf(made("Kit made-up episode").copy(isPodcast = true)))
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { CollectionPage(Page.BuiltIn(BuiltInList.NOT_PLAYED)) } }
        val songsYet = activity.getString(R.string.songs_empty_title)
        val everySong = activity.getString(R.string.lib_not_played_empty_title)
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(songsYet) or hasText(everySong)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(songsYet).assertExists()
        compose.onNodeWithText(activity.getString(R.string.lib_added_empty)).assertExists()
    }

    @Test
    fun aPlaylistImportedUnderTheNameOfALibraryListTakesANameOfItsOwn() {
        val activity = compose.activity
        useLibrary(songs)
        // A file picked as a documents app hands it over: its name, then its lines.
        val picked = Uri.parse("content://made.up.documents/not-played")
        val resolver = shadowOf(activity.applicationContext.contentResolver)
        resolver.setCursor(picked, RoboCursor().apply {
            setColumnNames(listOf(OpenableColumns.DISPLAY_NAME))
            setResults(arrayOf(arrayOf<Any>("${activity.getString(R.string.lib_not_played)}.m3u")))
        })
        resolver.registerInputStream(picked, "#EXTM3U\n${songs[0].path}\n".byteInputStream())
        val store = LibraryGraph.playlists(activity)
        val had = runBlocking { store.state.first() }.playlists.map { it.id }.toSet()
        fun added() = runBlocking { store.state.first() }.playlists.filter { it.id !in had }
        try {
            compose.setContent {
                Shell(remember { mutableStateOf(LedgerState()) }) {
                    rememberImportFromApp()
                    LaunchedEffect(Unit) { ImportHandoff.shared.hand(listOf(picked.toString())) }
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText(activity.getString(R.string.import_now)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(activity.getString(R.string.import_now)).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(activity.getString(R.string.import_close)).fetchSemanticsNodes().isNotEmpty() }
            val names = added().map { it.name }
            // Close lets the summary go, which the process keeps for a turn of the phone.
            compose.onNodeWithText(activity.getString(R.string.import_close)).performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(activity.getString(R.string.import_close)).fetchSemanticsNodes().isEmpty() }
            assertEquals(listOf("${activity.getString(R.string.lib_not_played)} (2)"), names)
        } finally {
            runBlocking { added().forEach { store.delete(it.id) } }
        }
    }

    @Test
    fun aRecentSearchPickedFillsSearchsFieldWithItsWordsAndTheCaretAfterThem() {
        // As an Edit tags suggestion does: typing goes on after the words, never replacing them.
        val recent = SearchGraph.recent(compose.activity)
        val words = "paper lantern"
        recent.add(words)
        try {
            compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { SearchPage() } }
            compose.waitUntil(10_000) { compose.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(words).performClick()
            compose.onNode(hasSetTextAction()).assert(hasText(words)).assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(words.length)))
        } finally {
            recent.remove(words)
        }
    }

    /** Taps the list header's Play as laid out: the header measures it with its word and without. */
    private fun tapPlay() = compose.onAllNodes((hasText(compose.activity.getString(R.string.lib_play)) or hasContentDescription(compose.activity.getString(R.string.lib_play))) and hasClickAction())
        .filter(SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).onFirst().performClick()

    /**
     * How many times each composable named in [names] (its full name) ran its body while [block] ran, from the trace
     * markers Compose's compiler puts in each one.
     */
    @OptIn(InternalComposeTracingApi::class)
    private fun composed(vararg names: String, block: () -> Unit): Map<String, Int> {
        val counts = names.associateWith { AtomicInteger() }
        var on = true
        Composer.setTracer(object : CompositionTracer {
            override fun isTraceInProgress(): Boolean = on

            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                names.firstOrNull { info.startsWith("$it ") }?.let { counts.getValue(it).incrementAndGet() }
            }

            override fun traceEventEnd() = Unit
        })
        try {
            block()
        } finally {
            on = false
        }
        return counts.mapValues { it.value.get() }
    }

    /** A ledger's entries that tell [compared] each time they are compared with another map, or read for the sort sheet's counts. */
    private class Counted(entries: Map<String, LedgerEntry>, private val compared: () -> Unit) : HashMap<String, LedgerEntry>(entries) {
        override fun equals(other: Any?): Boolean = super.equals(other).also { compared() }

        override fun get(key: String): LedgerEntry? = super.get(key).also { if (Throwable().stackTrace.any { "filterCounts" in it.methodName }) compared() }

        override fun hashCode(): Int = super.hashCode()
    }

    /**
     * At 320 dp a favourite row with a long artist, the note "12 plays", lyrics, its length and a suggestion [mark] keeps
     * the 14 dp heart whole inside the row at font scale 2, as at 1, and draws nothing past the row: the artist, the note
     * and the mark give way instead.
     */
    private fun assertHeartWholeAtFontScaleTwo(mark: String?) {
        val song = made("Kit made-up song 1").copy(artist = "Kit made-up artist with a name far too long for one line of any phone")
        val ledger = mutableStateOf(LedgerState().put(synced(song)))
        val ui = LibraryUi(LibraryState.Ready(Library.of(listOf(song), Settings())), Settings(), PlaylistsState(favouriteSongs = listOf(song.ref)), ledgerState = ledger)
        var scale by mutableStateOf(1f)
        var heart = Color.Unspecified
        compose.setContent {
            Shell(ledger) {
                LyrifyTheme {
                    heart = LocalBrandColors.current.highlight
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = scale)) {
                        Column(Modifier.width(320.dp)) { SongRow(song, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = {}, note = "12 plays", mark = mark) }
                    }
                }
            }
        }
        val px = compose.activity.resources.displayMetrics.density
        // The heart's drawn box, and the row's, in pixels.
        fun drawn(): Pair<android.graphics.Rect, android.graphics.Rect> {
            compose.waitForIdle()
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            val bounds = compose.onNodeWithContentDescription("Kit made-up song 1, ", substring = true).getBoundsInRoot()
            val coral = coralPixels(image, bounds, heart)
            assertTrue("the heart drawn at font scale $scale", coral.isNotEmpty())
            // Past the column's 320 dp nothing is drawn: every pixel there is the one at its top.
            val past = (320.dp.value * px).toInt() until image.width
            assertTrue("drawn past the row at font scale $scale", (0 until image.height).all { y -> past.all { x -> image.getPixel(x, y) == image.getPixel(past.first, 0) } })
            val row = android.graphics.Rect((bounds.left.value * px).toInt(), (bounds.top.value * px).toInt(), (bounds.right.value * px).toInt(), (bounds.bottom.value * px).toInt())
            return android.graphics.Rect(coral.minOf { it.first }, coral.minOf { it.second }, coral.maxOf { it.first } + 1, coral.maxOf { it.second } + 1) to row
        }
        val (roomy, _) = drawn()
        compose.runOnUiThread { scale = 2f }
        val (cramped, row) = drawn()
        assertEquals("the heart's width", roomy.width(), cramped.width())
        assertEquals("the heart's height", roomy.height(), cramped.height())
        assertTrue("$cramped in $row", row.contains(cramped))
    }

    /** The song rows shown, by their titles, and whether TalkBack hears each is a favourite. */
    private fun favouriteRows(): Map<String, Boolean> {
        val favourite = compose.activity.getString(R.string.lib_favourite)
        return compose.onAllNodesWithContentDescription("Kit made-up song", substring = true).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.ContentDescription].first() }
            .filter { it.startsWith("Kit made-up song") }
            .associate { it.substringBefore(",") to (favourite in it.split(", ")) }
    }

    /** The pixels of [image] in [color] in a row's [bounds] past its cover (8 + 48 + 14 dp), as x to y. */
    private fun coralPixels(image: android.graphics.Bitmap, bounds: androidx.compose.ui.unit.DpRect, color: Color): List<Pair<Int, Int>> {
        val px = compose.activity.resources.displayMetrics.density
        val coral = color.toArgb()
        val xs = ((bounds.left + 70.dp).value * px).toInt() until (bounds.right.value * px).toInt()
        val ys = (bounds.top.value * px).toInt() until (bounds.bottom.value * px).toInt()
        return ys.flatMap { y -> xs.filter { x -> listOf(16, 8, 0).all { shift -> abs((image.getPixel(x, y) shr shift and 0xFF) - (coral shr shift and 0xFF)) <= 6 } }.map { it to y } }
    }

    /** The song rows shown, top first, by their titles. */
    private fun rows(): List<String> = compose.onAllNodesWithContentDescription("Kit made-up song", substring = true).fetchSemanticsNodes()
        .map { it.boundsInRoot.top to it.config[SemanticsProperties.ContentDescription].first() }
        .filter { (_, words) -> words.startsWith("Kit made-up song") }
        .sortedBy { (top, _) -> top }
        .map { (_, words) -> words.substringBefore(",") }

    private fun synced(song: Song) = LedgerEntry(song.path, song.title, durationMs = song.durationMs, status = LyricsStatus.SYNCED, updatedAt = 1L)

    /** The app's library is [songs], read as the phone's would be. */
    private fun useLibrary(songs: List<Song>) {
        val source = object : LibrarySource {
            override fun read() = SongsRead.Songs(songs)
            override fun stamp(): String? = "1"
            override val changes = emptyFlow<Unit>()
        }
        val before = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        libraryBack = { LibraryGraph.putRepository(before) }
    }

    private var libraryBack: () -> Unit = {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun putTheLibraryBack() {
        libraryBack()
        scope.cancel()
    }

    /**
     * The shell's locals a page needs: a navigator, the lyrics with [ledger] and the ledger itself, and messages. With
     * [lyricsOnce], the lyrics keep the first ledger, so only the page reads the ledger's writes.
     */
    @Composable
    private fun Shell(ledger: State<LedgerState>, lyricsOnce: Boolean = false, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val toasts = remember { ToastState() }
        val first = remember { ledger.value }
        val lyrics = LyricsUi(
            ledger = if (lyricsOnce) first else ledger.value,
            timing = PlainTiming.NO_AI,
            removal = RemovalState(leftOnDisk = { emptySet() }, remove = {}),
            connected = true,
            retrying = false,
            onRetryFailed = {},
            notWatching = false,
            onOpenNotificationAccess = {},
        )
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides ledger, LocalToasts provides toasts, content = content)
    }

    /** Five made-up songs. */
    private val songs = (1..5).map { made("Kit made-up song $it") }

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

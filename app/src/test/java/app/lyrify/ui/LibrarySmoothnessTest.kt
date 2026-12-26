package app.lyrify.ui

import android.content.ComponentName
import android.os.Looper
import android.provider.Settings.Secure
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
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
import app.lyrify.library.Folder
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.albumKey
import app.lyrify.media.NowPlayingListener
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.ListPeriod
import app.lyrify.settings.ListSort
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SongList
import app.lyrify.settings.SortAlbums
import app.lyrify.settings.SortArtists
import app.lyrify.settings.SortSongs
import app.lyrify.settings.ThemeChoice
import app.lyrify.stats.PlayStats
import app.lyrify.stats.PlaysQuery
import app.lyrify.stats.SongPlays
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.recapMonthOf
import app.lyrify.tags.BatchResult
import app.lyrify.tags.CoversTags
import app.lyrify.tags.CoversTagsStore
import app.lyrify.tags.FakeAlbumSource
import app.lyrify.tags.TagDirs
import app.lyrify.tags.TagsGraph
import app.lyrify.tags.UndoStore
import app.lyrify.tags.lookup.AlbumMatch
import app.lyrify.tags.lookup.Credit
import app.lyrify.tags.lookup.Lookup
import app.lyrify.tags.lookup.MbMedium
import app.lyrify.tags.lookup.MbRelease
import app.lyrify.tags.lookup.MbTrack
import app.lyrify.tags.lookup.MetaAnswer
import app.lyrify.tags.lookup.Proposal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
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
import java.io.File
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.datetime.toKotlinYearMonth
import kotlin.coroutines.ContinuationInterceptor
import kotlin.io.path.createTempDirectory
import kotlin.math.abs
import org.robolectric.shadows.ShadowDialog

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
        val synced = sharedWords("lib_mark_synced")
        assertEquals(0, compose.onAllNodesWithContentDescription(synced, substring = true).fetchSemanticsNodes().size)
        // A sweep looks one song up: its row says so, and the page with every other row is left as it was.
        val song = songs.first()
        compose.runOnUiThread { ledger.value = ledger.value.put(LedgerEntry(song.path, song.title, durationMs = song.durationMs, status = LyricsStatus.SYNCED, updatedAt = 1L)) }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithContentDescription(synced, substring = true).fetchSemanticsNodes().size)
        assertEquals("the page composed again", before, pages)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aFavouriteSongsRowDrawsTheCoralHeartAndSaysFavouriteAndAnotherSongsRowNeither() {
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(favouriteSongs = listOf(songs[0].ref)), ledgerState = mutableStateOf(LedgerState()))
        var theme by mutableStateOf(ThemeChoice.LIGHT)
        var picked by mutableStateOf(false)
        var heart = Color.Unspecified
        var pickedHeart = Color.Unspecified
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) {
                LyrifyTheme(DisplaySettings(theme)) {
                    heart = LocalBrandColors.current.highlight
                    pickedHeart = LocalBrandColors.current.onHighlightContainer
                    Column(Modifier.width(300.dp)) { songs.take(2).forEach { SongRow(it, ui, selecting = picked, selected = picked, onTap = {}, onLongPress = null, onMore = {}) } }
                }
            }
        }
        compose.waitForIdle()
        val favourite = sharedWords("lib_favourite")
        fun row(title: String) = compose.onNodeWithContentDescription("$title, ", substring = true)
        assertEquals("Kit made-up song 1, Made-up artist, $favourite, 3 minutes 20 seconds", row("Kit made-up song 1").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        assertEquals("Kit made-up song 2, Made-up artist, 3 minutes 20 seconds", row("Kit made-up song 2").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        for (choice in listOf(ThemeChoice.LIGHT, ThemeChoice.DARK)) {
            compose.runOnUiThread { theme = choice }
            compose.waitForIdle()
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            assertTrue("the heart drawn, $choice", coralPixels(image, row("Kit made-up song 1").getBoundsInRoot(), heart).isNotEmpty())
            assertEquals("no heart drawn, $choice", 0, coralPixels(image, row("Kit made-up song 2").getBoundsInRoot(), heart).size)
            // Picked, the row's fill is coral too, so its heart takes that fill's own ink.
            compose.runOnUiThread { picked = true }
            compose.waitForIdle()
            val pickedImage = compose.onRoot().captureToImage().asAndroidBitmap()
            assertEquals("no coral heart on the picked row, $choice", 0, coralPixels(pickedImage, row("Kit made-up song 1").getBoundsInRoot(), heart).size)
            assertTrue("the picked row's heart, $choice", coralPixels(pickedImage, row("Kit made-up song 1").getBoundsInRoot(), pickedHeart).isNotEmpty())
            assertEquals("no heart on the other picked row, $choice", 0, coralPixels(pickedImage, row("Kit made-up song 2").getBoundsInRoot(), pickedHeart).size)
            compose.runOnUiThread { picked = false }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onANarrowRowTheArtistGivesWayFirstThenTheNoteAndTheLyricsIconHeartAndLengthStayWhole() {
        // 320 dp and an artist too long for any phone. "12 plays" stays whole at the phone's own font; at font scale 2, or with a
        // longer note, the artist is gone and the note is cut too.
        val song = made("Kit made-up song 1").copy(artist = "Kit made-up artist with a name far too long for one line of any phone")
        val ledger = mutableStateOf(LedgerState().put(synced(song)))
        val ui = LibraryUi(LibraryState.Ready(Library.of(listOf(song), Settings())), Settings(), PlaylistsState(favouriteSongs = listOf(song.ref)), ledgerState = ledger)
        var scale by mutableStateOf(1f)
        var note by mutableStateOf("12 plays")
        var heart = Color.Unspecified
        compose.setContent {
            Shell(ledger) {
                LyrifyTheme {
                    heart = LocalBrandColors.current.highlight
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = scale)) {
                        Column(Modifier.width(320.dp)) { SongRow(song, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = {}, note = note) }
                    }
                }
            }
        }
        val px = compose.activity.resources.displayMetrics.density
        fun text(words: String) = compose.onNodeWithText(words, useUnmergedTree = true)
        fun layout(words: String) = mutableListOf<TextLayoutResult>().also { text(words).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
        var whole: Pair<Int, Int>? = null
        for ((font, plays, noteCut) in listOf(Triple(1f, "12 plays", false), Triple(1f, "12 plays in the longest made-up summer of the year", true), Triple(2f, "12 plays", true))) {
            compose.runOnUiThread { scale = font; note = plays }
            compose.waitForIdle()
            val now = "\"$plays\" at font scale $font"
            val words = sharedWords("lib_after_dot", plays)
            assertTrue("$now: the artist cut", layout(song.artist!!).isLineEllipsized(0))
            assertEquals("$now: the note cut", noteCut, layout(words).isLineEllipsized(0))
            if (noteCut) assertEquals("$now: the note cut before the artist was gone", 0, layout(song.artist!!).size.width)
            val length = layout("3:20")
            assertTrue("$now: the length is whole", length.size.width + 0.5f >= length.multiParagraph.maxIntrinsicWidth)
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            val node = compose.onNodeWithContentDescription("Kit made-up song 1, ", substring = true)
            assertEquals("Kit made-up song 1, ${song.artist}, ${sharedWords("lib_mark_synced")}, ${sharedWords("lib_favourite")}, $plays, 3 minutes 20 seconds", node.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
            val row = node.getBoundsInRoot()
            val coral = coralPixels(image, row, heart)
            assertTrue("$now: the heart drawn", coral.isNotEmpty())
            val size = coral.maxOf { it.first } - coral.minOf { it.first } to coral.maxOf { it.second } - coral.minOf { it.second }
            assertEquals("$now: the heart's size", whole ?: size, size)
            whole = size
            // Between the note and the heart's ink: the lyrics icon's 15 dp, a 6 dp gap on each side, and the glyph's own edge.
            val between = coral.minOf { it.first } / px - text(words).getBoundsInRoot().right.value
            assertTrue("$now: $between dp from the note to the heart", between in 27f..29.5f)
            assertTrue("$now: the heart over the length", coral.maxOf { it.first } / px <= text("3:20").getBoundsInRoot().left.value)
            assertTrue("$now: the length past the row", text("3:20").getBoundsInRoot().right <= row.right)
            // Past the column's 320 dp nothing is drawn: every pixel there is the one at its top.
            val past = (320.dp.value * px).toInt() until image.width
            assertTrue("$now: drawn past the row", (0 until image.height).all { y -> past.all { x -> image.getPixel(x, y) == image.getPixel(past.first, 0) } })
        }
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
        val had = runBlocking { favourites.songs.first() }.map { it.path }
        assertTrue(runBlocking { favourites.setSongs(listOf(songs[0].ref, songs[1].ref), false) })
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
            compose.waitUntil(10_000) { favouriteRows()["Kit made-up song 2"] == true }
            assertEquals(false, favouriteRows()["Kit made-up song 1"])
            assertTrue(runBlocking { favourites.setSongs(listOf(songs[1].ref), false) })
            compose.waitUntil(10_000) { favouriteRows()["Kit made-up song 2"] == false }
        } finally {
            runBlocking { songs.take(2).forEach { favourites.setSongs(listOf(it.ref), it.path in had) } }
        }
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

    /** U2d0a (heartLabel moved to shared-ui and gives a compose resource): a playlist page's heart says what a tap does. */
    @Test(timeout = 60_000)
    fun aPlaylistPagesHeartSaysWhatATapDoesAndRemoveFromFavouritesWhileItIsOne() {
        val library = Library.of(songs, Settings())
        val trip = PlaylistsState(playlists = listOf(Playlist("p-trip", "Made-up road trip", songs.take(2).map { it.ref }, createdAt = 1)))
        var playlists by mutableStateOf(trip)
        compose.setContent {
            val ui = LibraryUi(LibraryState.Ready(library), Settings(), playlists, ledgerState = remember { mutableStateOf(LedgerState()) })
            Shell(remember { mutableStateOf(LedgerState()) }) { PlaylistPage(ui, library, "p-trip") }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Made-up road trip").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Favourite this playlist").assertExists()
        playlists = trip.favourite(FavouriteCollection(CollectionKind.PLAYLIST, "p-trip"), favourite = true)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Remove from Favourites").assertExists()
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
                    item(key = "header") { ListHeader(page.songs.size, pluralStringResource(R.plurals.lib_noun_songs, page.songs.size), page::shuffle, { page.play() }) }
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
    fun aSortSheetOffersTheSortsByPlaysOnlyWherePlaysAreKept() {
        val app = uiGraph
        var kept by mutableStateOf(true)
        compose.setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            Shell(ledger) {
                val graph = remember(kept) {
                    object : UiGraph by app {
                        override val features = app.features.copy(playCounts = kept)
                    }
                }
                CompositionLocalProvider(LocalUiGraph provides graph) { ListSortSheet(SongList.PLAYLIST, ListSort.OWN, "Custom order", onSort = {}, onDismiss = {}) }
            }
        }
        fun offered() = listOf("Custom order", "Date added", "Play count", "Last played").filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { offered().size == 4 }
        compose.runOnIdle { kept = false }
        compose.waitForIdle()
        assertEquals(listOf("Custom order", "Date added"), offered())
    }

    @Test
    fun theAlbumsAndArtistsTabsOfferTheSortsByPlaysOnlyWherePlaysAreKept() {
        val app = uiGraph
        var kept by mutableStateOf(true)
        var artists by mutableStateOf(false)
        tabShown({ app.features.copy(playCounts = kept) }, Library.of(songs, Settings())) { ui, library, head ->
            if (artists) ArtistsTab(ui, library, head, PaddingValues(0.dp), reselect = 0) else AlbumsTab(ui, library, head, PaddingValues(0.dp), reselect = 0)
        }
        fun offered() = listOf("Date added", "Play count", "Last played").filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        listOf(false to "Sort by Title", true to "Sort by Name").forEach { (tab, chip) ->
            compose.runOnIdle { kept = true; artists = tab }
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(chip).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasContentDescription(chip) and SemanticsMatcher("placed") { it.layoutInfo.isPlaced }).performClick()
            compose.waitUntil(5_000) { offered().size == 3 }
            compose.runOnIdle { kept = false }
            compose.waitForIdle()
            assertEquals(chip, listOf("Date added"), offered())
        }
    }

    @Test
    fun namesThatMayBeTheSameAreAskedAboutOnlyWhereKjbEditsTags() {
        val app = uiGraph
        var edits by mutableStateOf(true)
        var artists by mutableStateOf(false)
        val alike = listOf(
            made("Kit made-up song 1").copy(artist = "Made-up Lamps", album = "Paper Lamp", albumArtist = "Kit"),
            made("Kit made-up song 2").copy(artist = "The Made-up Lamps", album = "Paper Lamps", albumArtist = "Kit"),
        )
        tabShown({ app.features.copy(tagEditing = edits) }, Library.of(alike, Settings())) { ui, library, head ->
            if (artists) ArtistsTab(ui, library, head, PaddingValues(0.dp), reselect = 0) else AlbumsTab(ui, library, head, PaddingValues(0.dp), reselect = 0)
        }
        fun asked() = compose.onAllNodesWithText("2 may be the same").fetchSemanticsNodes().size
        listOf(false, true).forEach { tab ->
            compose.runOnIdle { edits = true; artists = tab }
            compose.waitUntil(5_000) { asked() == 1 }
            compose.runOnIdle { edits = false }
            compose.waitForIdle()
            assertEquals(if (tab) "Artists" else "Albums", 0, asked())
        }
    }

    @Test
    fun aListLeftSortedByPlaysOpensInItsDefaultOrderWherePlaysAreNotKept() {
        val app = uiGraph
        var kept by mutableStateOf(true)
        val year = SongList.GENRE to ListSort(SortSongs.YEAR, reversed = true)
        val left = LibrarySettings(
            songSort = SortSongs.LAST_PLAYED, songReversed = true, albumSort = SortAlbums.PLAY_COUNT, albumReversed = true, artistSort = SortArtists.LAST_PLAYED, artistReversed = true,
            listSorts = mapOf(SongList.FOLDER to ListSort(SortSongs.PLAY_COUNT, reversed = true), year),
        )
        var read: LibrarySettings? = null
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) {
                val graph = remember(kept) {
                    object : UiGraph by app {
                        override val features = app.features.copy(playCounts = kept)
                        override val settings = object : SettingsStore {
                            override val settings = flowOf(Settings(library = left))
                            override suspend fun update(change: (Settings) -> Settings) = false
                        }
                    }
                }
                CompositionLocalProvider(LocalUiGraph provides graph) {
                    rememberLibraryUi()?.let { ui ->
                        read = ui.settings.library
                        ListSortSheet(SongList.FOLDER, rememberListSort(ui, SongList.FOLDER).first, "File name", onSort = {}, onDismiss = {})
                    }
                }
            }
        }
        fun ways() = listOf("lib_way_most", "lib_way_fewest", "lib_way_a_z", "lib_way_z_a").filter { compose.onAllNodesWithText(sharedWords(it)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(5_000) { ways() == listOf("lib_way_most", "lib_way_fewest") }
        assertEquals(left, read)
        compose.runOnIdle { kept = false }
        compose.waitUntil(5_000) { ways() == listOf("lib_way_a_z", "lib_way_z_a") }
        assertEquals(LibrarySettings(listSorts = mapOf(year)), read)
    }

    // The page shows what `shownWith` makes of the store, so this can't tell which of the two is written:
    // aSortPickedAndTurnedRoundBeforeThePageShowsItKeepsThePick does.
    @Test
    fun turningATabsDefaultSortRoundWherePlaysAreNotKeptStoresThatSort() {
        val stored = MutableStateFlow(sortedByPlays)
        sortSheets(stored, stored, playCounts = false) { tab, sort ->
            compose.onAllNodesWithText("Z to A").onFirst().performClick()
            compose.waitUntil(10_000) { sort(stored.value.library) == defaultSortOf(tab) to true }
            // A tap on the sort already chosen keeps its way round.
            changed { compose.onNode(hasText(if (tab == LibraryTab.ARTISTS) "Name" else "Title") and isSelected()).performClick() }
            assertEquals(defaultSortOf(tab) to true, sort(stored.value.library))
        }
    }

    @Test
    fun pickingTheDefaultThatStandsInForASortByPlaysStoresIt() {
        val stored = MutableStateFlow(sortedByPlays)
        sortSheets(stored, stored, playCounts = false) { tab, sort ->
            compose.onNode(hasText(if (tab == LibraryTab.ARTISTS) "Name" else "Title") and isSelected()).performClick()
            compose.waitUntil(10_000) { sort(stored.value.library) == defaultSortOf(tab) to false }
        }
    }

    @Test
    fun aSortPickedAndTurnedRoundBeforeThePageShowsItKeepsThePick() {
        val stored = MutableStateFlow(Settings())
        // What the page reads stays behind what was stored, as while a write is on its way.
        sortSheets(stored, MutableStateFlow(Settings()), playCounts = true) { tab, sort ->
            compose.onNode(hasText(if (tab == LibraryTab.ARTISTS) "Most songs" else "Artist") and hasClickAction()).performClick()
            compose.onAllNodesWithText("Z to A").onFirst().performClick()
            val picked: Any = if (tab == LibraryTab.SONGS) SortSongs.ARTIST else if (tab == LibraryTab.ALBUMS) SortAlbums.ARTIST else SortArtists.MOST_SONGS
            compose.waitUntil(10_000) { sort(stored.value.library) == picked to true }
        }
    }

    @Test
    fun aSortTurnedRoundAndThenPickedBeforeThePageShowsItKeepsThePick() {
        val stored = MutableStateFlow(Settings())
        sortSheets(stored, MutableStateFlow(Settings()), playCounts = true) { tab, sort ->
            compose.onAllNodesWithText("Z to A").onFirst().performClick()
            compose.waitUntil(10_000) { sort(stored.value.library) == defaultSortOf(tab) to true }
            compose.onNode(hasText(if (tab == LibraryTab.ARTISTS) "Most songs" else "Artist") and hasClickAction()).performClick()
            val picked: Any = if (tab == LibraryTab.SONGS) SortSongs.ARTIST else if (tab == LibraryTab.ALBUMS) SortAlbums.ARTIST else SortArtists.MOST_SONGS
            compose.waitUntil(10_000) { sort(stored.value.library) == picked to false }
        }
    }

    @Test
    fun songsSortSheetHasShowOnlyWhereLyricsAreLookedUp() {
        var looks by mutableStateOf(true)
        filteredSongs(LyricsFilter.ALL) { looks }
        openSortSheet("Sort by Title")
        fun words() = listOf("Sort and filter", "Sort", "Show", "Synced", "No lyrics").filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("Sort and filter", "Show", "Synced", "No lyrics"), words())
        compose.runOnIdle { looks = false }
        openSortSheet("Sort by Title")
        assertEquals(listOf("Sort"), words())
    }

    @Test
    fun aShowKeptFromAnotherPhoneHidesNoSongWhereLyricsAreNotLookedUp() {
        var looks by mutableStateOf(true)
        filteredSongs(LyricsFilter.SYNCED) { looks }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(sharedWords("songs_no_match")).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { looks = false }
        compose.waitUntil(10_000) { rows().size == 5 }
        assertEquals(songs.map { it.title }, rows())
    }

    /** Library's Songs over five songs whose lyrics nobody knows, with Show left on [filter]; opened again as [looks] changes. */
    private fun filteredSongs(filter: LyricsFilter, looks: () -> Boolean) {
        val left = MutableStateFlow(Settings(library = LibrarySettings(songFilter = filter)))
        val five = Library.of(songs, Settings())
        val app = phoneOf(five, left, left, playCounts = true)
        compose.setContent {
            val on = looks()
            val graph = remember(on) {
                object : UiGraph by app {
                    override val features = app.features.copy(lyricsLookup = on)
                }
            }
            key(on) { TabOf(graph, five, LibraryTab.SONGS) }
        }
    }

    @Test
    fun songsLeftSortedByPlaysOpenByTitleWherePlaysAreNotKept() = opensInItsDefaultOrder(LibraryTab.SONGS, "Sort by Title")

    @Test
    fun albumsLeftSortedByPlaysOpenByTitleWherePlaysAreNotKept() = opensInItsDefaultOrder(LibraryTab.ALBUMS, "Sort by Title")

    @Test
    fun artistsLeftSortedByPlaysOpenByNameWherePlaysAreNotKept() = opensInItsDefaultOrder(LibraryTab.ARTISTS, "Sort by Name")

    /** [tab], left sorted by the fewest plays, opens on a phone that keeps none: its rows, [chip], ways round and no read of plays. */
    private fun opensInItsDefaultOrder(tab: LibraryTab, chip: String) {
        val app = uiGraph
        val asked = AtomicInteger()
        val named = songs.map { it.copy(artist = it.title, album = it.title) }
        val plays = object : PlaysQuery by app.plays {
            // The fewest plays first would be 5 to 1.
            override suspend fun everySong(): Map<String, SongPlays> = named.withIndex().associate { (at, song) -> song.path to SongPlays(song.ref, 5 - at, lastPlayedAt = null, heardMs = 0) }.also { asked.incrementAndGet() }
        }
        val left = MutableStateFlow(
            Settings(library = LibrarySettings(songSort = SortSongs.PLAY_COUNT, songReversed = true, albumSort = SortAlbums.PLAY_COUNT, albumReversed = true, artistSort = SortArtists.PLAY_COUNT, artistReversed = true)),
        )
        val library = Library.of(named, Settings())
        val graph = phoneOf(library, left, left, playCounts = false, counted = plays)
        compose.setContent { TabOf(graph, library, tab) }
        fun onScreen(words: String) = compose.onAllNodesWithContentDescription(words, substring = true).fetchSemanticsNodes().filter { !it.boundsInRoot.isEmpty }
            .sortedWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left })).map { it.config[SemanticsProperties.ContentDescription].first() }.filter { it.startsWith(words) }
        compose.waitUntil(10_000) { onScreen("Kit made-up song").size == 5 }
        assertEquals(named.map { it.title }, onScreen("Kit made-up song").map { it.substringBefore(",") })
        assertEquals(listOf(chip), onScreen("Sort by").distinct())
        compose.onNode(hasContentDescription(chip) and SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }).performClick()
        fun ways() = listOf("A to Z", "Z to A", "Most first", "Fewest first").filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) { ways().isNotEmpty() }
        assertEquals(listOf("A to Z", "Z to A"), ways())
        assertEquals(1, compose.onAllNodes(hasText("A to Z") and isSelected()).fetchSemanticsNodes().size)
        assertEquals("no plays are asked for", 0, asked.get())
    }

    @Test
    fun aSongPagesSortsPickedBeforeItShowsThemKeepTheLastPick() {
        val byTitle = Settings(library = LibrarySettings(listSorts = mapOf(SongList.FAVOURITES to ListSort(SortSongs.TITLE))))
        val stored = MutableStateFlow(byTitle)
        val library = Library.of(songs, Settings())
        // What the page reads stays by Title, as while each write is on its way.
        val graph = phoneOf(library, stored, MutableStateFlow(byTitle), playCounts = true)
        compose.setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            Shell(ledger) {
                CompositionLocalProvider(LocalUiGraph provides graph) {
                    FavouritesPage(remember { LibraryUi(LibraryState.Ready(library), byTitle, PlaylistsState(favouriteSongs = songs.map { it.ref }), ledger) }, library, root = false)
                }
            }
        }
        openSortSheet("Sort by Title")
        fun pick(words: String) = compose.onNode(hasText(words) and hasClickAction()).performClick()
        fun turnRound() = compose.onAllNodesWithText("Z to A").onFirst().performClick()
        fun keeps(sort: ListSort) = compose.waitUntil(10_000) { stored.value.library.sortOf(SongList.FAVOURITES) == sort }
        pick("Artist")
        turnRound()
        keeps(ListSort(SortSongs.ARTIST, reversed = true))
        // Title is the one the page still shows as chosen.
        compose.onNode(hasText("Title") and isSelected()).performClick()
        keeps(ListSort(SortSongs.TITLE))
        turnRound()
        keeps(ListSort(SortSongs.TITLE, reversed = true))
        pick("Artist")
        keeps(ListSort(SortSongs.ARTIST))
        // Its own order has one way round only.
        pick("Custom order")
        keeps(ListSort.OWN)
        turnRound()
        pick("Year")
        turnRound()
        keeps(ListSort(SortSongs.YEAR, reversed = true))
        pick("Custom order")
        turnRound()
        compose.waitForIdle()
        assertEquals(ListSort.OWN, stored.value.library.sortOf(SongList.FAVOURITES))
    }

    @Test
    fun pickingASongPagesDefaultThatStandsInForASortByPlaysStoresIt() {
        val stored = MutableStateFlow(Settings(library = LibrarySettings(listSorts = mapOf(SongList.FOLDER to ListSort(SortSongs.PLAY_COUNT, reversed = true)))))
        val graph = phoneOf(Library.of(songs, Settings()), stored, stored, playCounts = false)
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) { CompositionLocalProvider(LocalUiGraph provides graph) { CollectionPage(Page.Folder("Music/KJB test/Made up")) } }
        }
        openSortSheet("Sort by File name")
        compose.onNode(hasText("File name") and isSelected()).performClick()
        compose.waitUntil(10_000) { stored.value.library.listSorts[SongList.FOLDER] == ListSort(SortSongs.FILE_NAME) }
    }

    @Test
    fun aTapOnASongPagesChosenSortOrWayLeavesTheSettingsAsTheyAre() {
        val stored = MutableStateFlow(Settings())
        val graph = phoneOf(Library.of(songs, Settings()), stored, stored, playCounts = true)
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) { CompositionLocalProvider(LocalUiGraph provides graph) { CollectionPage(Page.Folder("Music/KJB test/Made up")) } }
        }
        openSortSheet("Sort by File name")
        listOf("File name", "A to Z").forEach { chosen ->
            changed { compose.onNode(hasText(chosen) and isSelected()).performClick() }
            assertEquals(chosen, Settings(), stored.value)
        }
        compose.onAllNodesWithText("Z to A").onFirst().performClick()
        compose.waitUntil(10_000) { stored.value.library.listSorts[SongList.FOLDER] == ListSort(SortSongs.FILE_NAME, reversed = true) }
        changed { compose.onNode(hasText("File name") and isSelected()).performClick() }
        assertEquals(ListSort(SortSongs.FILE_NAME, reversed = true), stored.value.library.listSorts[SongList.FOLDER])
    }

    @Test(timeout = 60_000)
    fun anAlbumsAnArtistsAndAFoldersPageOfferOnlyWhatThisPhoneHasAndTheirRowsGoToItsGraph() {
        val app = uiGraph
        val asked = mutableListOf<String>()
        var has by mutableStateOf(app.features)
        var page by mutableStateOf<Page.CollectionPages>(Page.Album(albumKey(songs.first())!!))
        compose.setContent {
            val graph = remember(has) {
                object : UiGraph by app {
                    override val features = has
                    override val library = MutableStateFlow(LibraryState.Ready(Library.of(songs, Settings())))

                    @Composable
                    override fun rememberArtistEdits(library: Library, name: String): ArtistEdits = remember(name) {
                        object : ArtistEdits {
                            override fun rename() { asked += "rename $name" }

                            override fun merge() { asked += "merge $name" }
                        }
                    }

                    override fun openAlbumCoversTags(song: Song, nav: Navigator) { asked += "covers ${song.title}" }
                }
            }
            Shell(remember { mutableStateOf(LedgerState()) }) { CompositionLocalProvider(LocalUiGraph provides graph) { key(page, has) { CollectionPage(page) } } }
        }
        fun shown(vararg words: String) = words.filter { compose.onAllNodesWithText(sharedWords(it)).fetchSemanticsNodes().isNotEmpty() }
        fun open(menu: String, row: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(sharedWords(menu)).fetchSemanticsNodes().isNotEmpty() }
            // The header's: a row of a folder in the list has a menu of the same name.
            compose.onNode(hasContentDescription(sharedWords(menu)) and !hasAnyAncestor(hasScrollToIndexAction())).performClick()
            compose.waitUntil(10_000) { shown(row).isNotEmpty() }
        }
        val album = arrayOf("lib_play_next", "lib_add_to", "huddle_send", "player_menu_artist", "tools_covers", "lib_edit_album")
        val artist = arrayOf("lib_play_next", "lib_add_to", "edit_rename_artist", "edit_merge_with")
        // Send to a friend opens the song sheets' host: gone with it.
        val less = app.features.copy(songSheets = false, coversTags = false, tagEditing = false, suggestions = false, books = false)

        open("lib_more_album", "lib_play_next")
        compose.onNodeWithText("5 songs · 16 min").assertExists()
        assertEquals(album.toList() + "suggest_more_like", shown(*album, "suggest_more_like"))
        compose.onNodeWithText(sharedWords("tools_covers")).performClick()
        compose.runOnIdle { page = Page.Artist("Made-up artist") }
        open("lib_more_artist", "lib_play_next")
        assertEquals(artist.toList() + "suggest_more_like", shown(*artist, "suggest_more_like"))
        compose.onNodeWithText(sharedWords("edit_rename_artist")).performClick()
        open("lib_more_artist", "edit_merge_with")
        compose.onNodeWithText(sharedWords("edit_merge_with")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("covers Kit made-up song 1", "rename Made-up artist", "merge Made-up artist"), asked)
        compose.runOnIdle { page = Page.Folder("Music/KJB test/Made up") }
        open("lib_more_folder", "lib_hide_folder")
        compose.onNodeWithText(sharedWords("book_mark")).assertExists()
        // Songs only in the folders in it: none of its own to mark.
        compose.runOnIdle { page = Page.Folder("Music/KJB test") }
        open("lib_more_folder", "lib_hide_folder")
        assertEquals(emptyList<String>(), shown("book_mark"))

        compose.runOnIdle { has = less; page = Page.Album(albumKey(songs.first())!!) }
        open("lib_more_album", "lib_play_next")
        assertEquals(listOf("lib_play_next", "player_menu_artist"), shown(*album, "suggest_more_like"))
        compose.runOnIdle { page = Page.Artist("Made-up artist") }
        open("lib_more_artist", "lib_play_next")
        assertEquals(listOf("lib_play_next"), shown(*artist, "suggest_more_like"))
        compose.runOnIdle { page = Page.Folder("Music/KJB test/Made up") }
        open("lib_more_folder", "lib_hide_folder")
        assertEquals(0, compose.onAllNodesWithText(sharedWords("book_mark")).fetchSemanticsNodes().size)
        // Hide folder's way back is Settings, in Tools: without it only the book's row is left, and without books no menu.
        compose.runOnIdle { has = app.features.copy(tools = false) }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(sharedWords("lib_more_folder")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(sharedWords("lib_more_folder")).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(sharedWords("book_mark")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(emptyList<String>(), shown("lib_hide_folder"))
        compose.runOnIdle { has = less.copy(tools = false) }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Kit made-up song 1", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithContentDescription(sharedWords("lib_more_folder")).fetchSemanticsNodes().size)
    }

    @Test(timeout = 60_000)
    fun aPlaylistsMenuAndMostPlayedOfferOnlyWhatThisPhoneHasAndReadItsGraph() {
        val app = uiGraph
        val exported = mutableListOf<String>()
        val written = MutableStateFlow(0)
        var counts = listOf(3, 2)
        var has by mutableStateOf(app.features)
        var page by mutableStateOf<Page.CollectionPages>(Page.Playlist("p-road"))
        compose.setContent {
            val graph = remember(has) {
                object : UiGraph by app {
                    override val features = has
                    override val library = MutableStateFlow(LibraryState.Ready(Library.of(songs, Settings())))
                    override val playlists = object : PlaylistStore by app.playlists {
                        override val state = flowOf(PlaylistsState(playlists = listOf(Playlist("p-road", "Made-up road trip", this@LibrarySmoothnessTest.songs.map { it.ref }, createdAt = 1))))
                    }
                    override val plays = object : PlaysQuery by app.plays {
                        override suspend fun mostPlayed(limit: Int, since: Long?) = songs.zip(counts) { song, count -> SongPlays(song.ref, count, lastPlayedAt = 1, heardMs = 0) }.sortedByDescending { it.count }
                    }
                    override val playsWritten = written

                    @Composable
                    override fun rememberPlaylistExportRow(): @Composable (playlist: Playlist, close: () -> Unit) -> Unit = { playlist, close ->
                        MenuRow("Made-up export", null, onClick = {
                            close()
                            exported += playlist.name
                        })
                    }
                }
            }
            Shell(remember { mutableStateOf(LedgerState()) }) { CompositionLocalProvider(LocalUiGraph provides graph) { key(page, has) { CollectionPage(page) } } }
        }
        fun menu(): List<String> {
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(sharedWords("lib_more_playlist")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(sharedWords("lib_more_playlist")).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(sharedWords("lib_delete_playlist")).fetchSemanticsNodes().isNotEmpty() }
            return listOf(sharedWords("lib_rename"), "Made-up export", sharedWords("huddle_send"), sharedWords("lib_delete_playlist")).filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        }
        fun insights() = compose.onAllNodesWithContentDescription(sharedWords("insights_open")).fetchSemanticsNodes().isNotEmpty()

        // Its songs are put in order off the main thread, and Send needs one.
        compose.waitUntil(10_000) { rows().isNotEmpty() }
        assertEquals(listOf(sharedWords("lib_rename"), "Made-up export", sharedWords("huddle_send"), sharedWords("lib_delete_playlist")), menu())
        compose.onNodeWithText("Made-up export").performClick()
        compose.waitForIdle()
        assertEquals(listOf("Made-up road trip"), exported)
        compose.runOnIdle { page = Page.BuiltIn(BuiltInList.MOST_PLAYED) }
        compose.waitUntil(10_000) { rows() == listOf("Kit made-up song 1", "Kit made-up song 2") }
        assertTrue(insights())
        compose.runOnIdle {
            counts = listOf(3, 4)
            written.value++
        }
        compose.waitUntil(10_000) { rows() == listOf("Kit made-up song 2", "Kit made-up song 1") }
        assertEquals(1, compose.onAllNodesWithContentDescription("4 plays", substring = true).fetchSemanticsNodes().size)

        compose.runOnIdle { has = app.features.copy(sendSongs = false, backupFiles = false, insights = false) }
        compose.waitUntil(10_000) { rows().size == 2 }
        assertFalse(insights())
        compose.runOnIdle { page = Page.Playlist("p-road") }
        assertEquals(listOf(sharedWords("lib_rename"), sharedWords("lib_delete_playlist")), menu())
    }

    @Test(timeout = 60_000)
    fun aPlaylistsMenuOffersToSendItOnceItHasASong() {
        val app = uiGraph
        val road = MutableStateFlow(Playlist("p-road", "Made-up road trip", emptyList(), createdAt = 1))
        compose.setContent {
            val graph = remember {
                object : UiGraph by app {
                    override val library = MutableStateFlow(LibraryState.Ready(Library.of(songs, Settings())))
                    override val playlists = object : PlaylistStore by app.playlists {
                        override val state = road.map { PlaylistsState(playlists = listOf(it)) }
                    }
                }
            }
            Shell(remember { mutableStateOf(LedgerState()) }) { CompositionLocalProvider(LocalUiGraph provides graph) { CollectionPage(Page.Playlist("p-road")) } }
        }
        fun send() = compose.onAllNodesWithText(sharedWords("huddle_send")).fetchSemanticsNodes().size
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(sharedWords("lib_more_playlist")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(sharedWords("lib_more_playlist")).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText(sharedWords("lib_delete_playlist")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("nothing in it to send", 0, send())
        // A song added meanwhile, as from another list.
        road.value = road.value.copy(songs = listOf(songs.first().ref))
        runCatching { compose.waitUntil(10_000) { send() == 1 } }
        assertEquals(1, send())
    }

    /** With the app's own graph, so its rows reach Android's rename, merge, Covers & tags and Mark as book. */
    @Test(timeout = 60_000)
    fun theCollectionMenusOpenTheAppsOwnRenameMergeCoversAndBooks() {
        useLibrary(songs)
        useCovers(songs)
        lateinit var nav: Navigator
        var page by mutableStateOf<Page.CollectionPages>(Page.Artist("Made-up artist"))
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) {
                nav = LocalNavigator.current
                if (nav.state.pages.lastOrNull() == Page.CoversTags) CoversTagsPage() else key(page) { CollectionPage(page) }
            }
        }
        fun shows(text: String) {
            runCatching { compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
            assertTrue(text, compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty())
        }
        fun menu(words: String) {
            compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription(sharedWords(words)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(sharedWords(words)).performClick()
        }
        fun tap(row: String) {
            shows(sharedWords(row))
            compose.onNodeWithText(sharedWords(row)).performClick()
        }
        try {
            menu("lib_more_artist")
            tap("edit_merge_with")
            shows(compose.activity.getString(R.string.edit_merge_artists))
            // An artist no page shows: the sheet goes, and none is left for another test.
            compose.runOnIdle { openRename("") }
            menu("lib_more_artist")
            tap("edit_rename_artist")
            shows(compose.activity.getString(R.string.edit_next))
        } finally {
            compose.runOnIdle { openRename("") }
        }
        compose.runOnIdle { page = Page.Folder("Music/KJB test/Made up") }
        menu("lib_more_folder")
        shows(sharedWords("book_mark"))
        compose.runOnIdle { page = Page.Album(albumKey(songs.first())!!) }
        menu("lib_more_album")
        tap("tools_covers")
        compose.waitForIdle()
        assertEquals(Page.CoversTags, nav.state.pages.lastOrNull())
        // The album's review, no song ticked: from a song's sheet that song would be.
        shows(compose.activity.resources.getQuantityString(R.plurals.tags_change_songs, 0, 0))
    }

    @Test(timeout = 60_000)
    fun anAlbumsReviewStaysInSightWhileItsTagsAreChanged() {
        val phone = songs.mapIndexed { i, song -> song.copy(ref = song.ref.copy(mediaStoreId = i + 1L)) }
        val writing = CompletableDeferred<Unit>()
        val written = CompletableDeferred<BatchResult>()
        useLibrary(phone)
        useCovers(phone, "Made up again") {
            writing.complete(Unit)
            written.await()
        }
        val resolver = compose.activity.contentResolver
        val listeners = Secure.getString(resolver, "enabled_notification_listeners")
        Secure.putString(resolver, "enabled_notification_listeners", ComponentName(compose.activity, NowPlayingListener::class.java).flattenToString())
        try {
            compose.setContent {
                Shell(remember { mutableStateOf(LedgerState()) }) {
                    val nav = LocalNavigator.current
                    LaunchedEffect(nav) { openCoversTags(phone.first(), nav) }
                    CoversTagsPage()
                }
            }
            fun wait(what: String, shown: () -> Boolean) {
                runCatching { compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); shown() } }
                assertTrue(what, shown())
            }
            val change = hasText(compose.activity.resources.getQuantityString(R.plurals.tags_change_songs, 1, 1)) and hasClickAction()
            wait("the review") { compose.onAllNodes(change and isEnabled()).fetchSemanticsNodes().size == 1 }
            compose.onNode(change).performClick()
            wait("the question") { compose.onAllNodes(change).fetchSemanticsNodes().size == 2 }
            compose.onAllNodes(change).onLast().performClick()
            val cancel = compose.activity.getString(R.string.tags_cancel)
            wait("the change") { writing.isCompleted && compose.sheetShows(cancel) }

            val stays = SHEET_WAYS.associateWith { way ->
                compose.putSheetAway(way, cancel)
                compose.sheetShows(cancel)
            }

            assertEquals(SHEET_WAYS.associateWith { true }, stays)
            written.complete(BatchResult.NotEnoughSpace)
            wait("the review closed") { !ShadowDialog.getLatestDialog().isShowing }
        } finally {
            written.complete(BatchResult.NotEnoughSpace)
            Secure.putString(resolver, "enabled_notification_listeners", listeners)
        }
    }

    /** Taps the sort chip that says [chip], the one on the screen: a header measures its chip twice, and a pager places its neighbour's. */
    private fun openSortSheet(chip: String) {
        val shown = hasContentDescription(chip) and SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }
        compose.waitUntil(10_000) { compose.onAllNodes(shown).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(shown).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Z to A").fetchSemanticsNodes().isNotEmpty() }
    }

    /** Opens the sort sheet of Songs, Albums and Artists in turn, over settings read from [read] and written to [stored]. */
    private fun sortSheets(stored: MutableStateFlow<Settings>, read: MutableStateFlow<Settings>, playCounts: Boolean, opened: (LibraryTab, (LibrarySettings) -> Pair<Any, Boolean>) -> Unit) {
        val five = Library.of(songs, Settings())
        val graph = phoneOf(five, stored, read, playCounts)
        var tab by mutableStateOf(LibraryTab.SONGS)
        compose.setContent { TabOf(graph, five, tab) }
        listOf<Triple<LibraryTab, String, (LibrarySettings) -> Pair<Any, Boolean>>>(
            Triple(LibraryTab.SONGS, "Sort by Title") { it.songSort to it.songReversed },
            Triple(LibraryTab.ALBUMS, "Sort by Title") { it.albumSort to it.albumReversed },
            Triple(LibraryTab.ARTISTS, "Sort by Name") { it.artistSort to it.artistReversed },
        ).forEach { (shown, chip, sort) ->
            compose.runOnIdle { tab = shown }
            openSortSheet(chip)
            opened(shown, sort)
        }
    }

    /** The app's graph over the library [of], its settings read from [read] and written to [stored]. */
    private fun phoneOf(of: Library, stored: MutableStateFlow<Settings>, read: MutableStateFlow<Settings>, playCounts: Boolean, counted: PlaysQuery? = null): UiGraph {
        val app = uiGraph
        return object : UiGraph by app {
            override val features = app.features.copy(playCounts = playCounts)
            override val library = MutableStateFlow(LibraryState.Ready(of))
            override val plays = counted ?: app.plays
            override val settings = object : SettingsStore {
                override val settings = read
                override suspend fun update(change: (Settings) -> Settings) = true.also { stored.value = change(stored.value); changes.incrementAndGet() }
            }
        }
    }

    /** How often [phoneOf]'s settings were asked to change, also where they stayed the same. */
    private val changes = AtomicInteger()

    /** [tap], and its change of the settings made. */
    private fun changed(tap: () -> Unit) {
        val before = changes.get()
        tap()
        compose.waitUntil(10_000) { changes.get() > before }
    }

    /** Songs (Library as it opens), Albums or Artists of [graph]'s [library]. */
    @Composable
    private fun TabOf(graph: UiGraph, library: Library, tab: LibraryTab) {
        Shell(remember { mutableStateOf(LedgerState()) }) {
            CompositionLocalProvider(LocalUiGraph provides graph) {
                val ui = rememberLibraryUi()
                val head = remember { LibraryHead(LibraryTab.SONGS, recap = null, friends = false, huddle = mutableStateOf(null), inbox = mutableStateOf(null)) }
                when {
                    tab == LibraryTab.SONGS -> LibraryPage()
                    ui == null -> Unit
                    tab == LibraryTab.ALBUMS -> AlbumsTab(ui, library, head, PaddingValues(0.dp), reselect = 0)
                    else -> ArtistsTab(ui, library, head, PaddingValues(0.dp), reselect = 0)
                }
            }
        }
    }

    private fun defaultSortOf(tab: LibraryTab): Any = if (tab == LibraryTab.SONGS) SortSongs.TITLE else if (tab == LibraryTab.ALBUMS) SortAlbums.TITLE else SortArtists.NAME

    @Test
    fun aPlayCountedWhileAListSortedByPlaysIsOpenMovesItsSong() {
        val app = uiGraph
        val (one, two) = songs
        var counted = mapOf(one.path to 2, two.path to 1)
        val written = MutableStateFlow(0)
        val graph = object : UiGraph by app {
            override val plays = object : PlaysQuery by app.plays {
                override suspend fun everySong() = counted.mapValues { (path, count) -> SongPlays(SongRef(path), count, lastPlayedAt = null, heardMs = 0) }
            }
            override val playsWritten = written
        }
        var shown: List<Song>? = null
        compose.setContent {
            CompositionLocalProvider(LocalUiGraph provides graph) { shown = rememberInOrder(listOf(one, two), ListSort(SortSongs.PLAY_COUNT), LibrarySettings()) { it } }
        }
        compose.waitUntil(5_000) { shown == listOf(one, two) }
        compose.runOnUiThread {
            counted = counted + (two.path to 3)
            written.value++
        }
        compose.waitUntil(5_000) { shown == listOf(two, one) }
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
            compose.onAllNodesWithContentDescription(sharedWords("lib_sort_by", sharedWords("lib_sort_custom"))).onFirst().performClick()
            compose.onAllNodesWithText(sharedWords("lib_sort_date_added")).onFirst().performClick()
            compose.waitUntil(5_000) { rows() == newest }
            compose.onAllNodesWithText(sharedWords("lib_way_oldest")).onFirst().performClick()
            compose.waitUntil(5_000) { rows() == newest.reversed() }
            compose.onAllNodesWithText(sharedWords("lib_way_newest")).onFirst().performClick()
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

    /** U2d0a (ListHeader moved to shared-ui and takes its noun as words): the Songs tab says its count in the words for it. */
    @Test
    fun theSongsTabsHeadSaysItsCountInTheWordsForThatCount() {
        useLibrary(songs)
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
        compose.waitUntil(10_000) { rows().size == songs.size }
        compose.onNodeWithContentDescription("5 songs").assertExists()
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
            compose.onAllNodesWithContentDescription(sharedWords("lib_sort_by", sharedWords("lib_sort_title"))).onFirst().performClick()
            val plain = sharedWords("lib_filter_plain")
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
        val words = compose.onNodeWithContentDescription(sharedWords("index_handle")).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals(compose.activity.getString(R.string.index_row_state, first + 1, 300), words)
    }

    @Test
    @Config(qualifiers = "+ar-rEG")
    fun onAnArabicPhoneTheHandlesWordsTellTheRowInThePhonesOwnDigits() {
        // Council r1 of U1d (B1): the moved handle wrote "41 of 300" where Android's getString wrote the phone's digits.
        val names = (1..300).map { "Kit made-up row $it" }
        compose.setContent {
            Shell(remember { mutableStateOf(LedgerState()) }) {
                val index = remember { listIndex(names) { null } }
                val state = rememberLazyListState(initialFirstVisibleItemIndex = 40)
                IndexedList(index, state, PaddingValues()) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        items(names, key = { it }) { name -> Text(name, Modifier.height(64.dp)) }
                    }
                }
            }
        }
        compose.waitForIdle()
        val words = compose.onNodeWithContentDescription(sharedWords("index_handle")).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals(compose.activity.getString(R.string.index_row_state, 41, 300), words)
        assertEquals("\u0664\u0661 of \u0663\u0660\u0660", words)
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
            val handle = if (lettered) null else compose.onAllNodesWithContentDescription(sharedWords("index_handle")).onFirst().getBoundsInRoot()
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
            compose.onAllNodesWithContentDescription(sharedWords("lib_sort_by", sharedWords("lib_sort_title"))).onFirst().performClick()
            val plain = sharedWords("lib_filter_plain")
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
    @Config(qualifiers = "w412dp-h1600dp-xxhdpi") // Every row on the screen at once.
    fun playlistsListsOnlyWhatThePhoneKeeps() {
        val app = uiGraph
        var features by mutableStateOf(app.features)
        useLibrary(songs)
        compose.setContent { Phone(features, remember { mutableStateOf(LedgerState()) }) { PlaylistsPage() } }
        val all = listOf("Queues", "Favourites", "Weekly mix", "On Repeat", "Most played", "Recently played", "Recently added", "Not played", "Your playlists", "New playlist")
        fun listed() = all.filter { row ->
            // A list row's words are one description, its count after the name.
            compose.onAllNodes(hasText(row) or hasContentDescription(row, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        // Those rows go, and every other one stays or is back.
        fun without(rows: String, now: UiFeatures) {
            val kept = all - rows.split(", ").toSet()
            compose.runOnIdle { features = now }
            compose.waitUntil("$kept show", 10_000) { listed().containsAll(kept) }
            assertEquals(kept, listed())
        }
        compose.waitUntil("$all show", 10_000) { listed() == all }
        without("Queues", app.features.copy(player = false))
        without("Most played, Recently played, Not played", app.features.copy(playCounts = false))
        without("Weekly mix, On Repeat", app.features.copy(suggestions = false))
        without("Your playlists, New playlist", app.features.copy(newPlaylists = false))
        val more = compose.activity.getString(R.string.menu_more)
        assertEquals("the files' rows keep the menu", 1, compose.onAllNodesWithContentDescription(more).fetchSemanticsNodes().size)
        without(
            "Queues, Weekly mix, On Repeat, Most played, Recently played, Not played, Your playlists, New playlist",
            app.features.copy(player = false, playCounts = false, suggestions = false, newPlaylists = false, backupFiles = false),
        )
        assertEquals("no menu with nothing in it", 0, compose.onAllNodesWithContentDescription(more).fetchSemanticsNodes().size)
        assertTrue("the header counts the lists shown", compose.onAllNodesWithContentDescription("2 playlists").fetchSemanticsNodes().isNotEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class) // Job.parent
    @Test
    fun playlistsAskForNoPlaysWhereNoneAreKept() {
        val app = uiGraph
        val asked = Collections.synchronizedSet(mutableSetOf<String>())
        val plays = object : PlaysQuery by app.plays {
            // Not played asks for every song's plays, Most played for its top ones.
            override suspend fun mostPlayed(limit: Int, since: Long?): List<SongPlays> = emptyList<SongPlays>().also { asked += if (limit == Int.MAX_VALUE) "Not played" else "Most played" }

            override suspend fun recentlyPlayed(limit: Int, since: Long?): List<SongPlays> = emptyList<SongPlays>().also { asked += "Recently played" }
        }
        val settings = MutableStateFlow(Settings())
        fun counted(playCounts: Boolean): UiGraph {
            val phone = phoneOf(Library.of(songs, Settings()), settings, settings, playCounts, counted = plays)
            return object : UiGraph by phone {
                override val features = phone.features.copy(suggestions = false)
            }
        }
        var graph by mutableStateOf(counted(playCounts = false))
        lateinit var effects: Job
        compose.setContent {
            effects = rememberCoroutineScope().coroutineContext.job.parent!!
            Shell(remember { mutableStateOf(LedgerState()) }) { CompositionLocalProvider(LocalUiGraph provides graph) { key(graph) { PlaylistsPage() } } }
        }
        // Most played and Recently played ask on the composition's own dispatcher: they are in by waitForIdle. Not played
        // asks on Dispatchers.Default, in a child of its effect's Job until that has ended: it is in once none is left.
        fun Job.offMain(): Boolean = children.any { (it as? CoroutineScope)?.coroutineContext?.get(ContinuationInterceptor) == Dispatchers.Default || it.offMain() }
        fun asks(): Set<String> {
            compose.waitUntil("Playlists shows, with no work left off the main thread", 10_000) {
                compose.waitForIdle()
                compose.onAllNodesWithContentDescription("Recently added, ", substring = true).fetchSemanticsNodes().isNotEmpty() && !effects.offMain()
            }
            return asked.toSet()
        }
        assertEquals(emptySet<String>(), asks())
        compose.runOnIdle { graph = counted(playCounts = true) }
        assertEquals(setOf("Most played", "Recently played", "Not played"), asks())
    }

    @Test
    fun libraryOffersAddMusicInItsMenuOnlyWhereThePhoneHasIt() {
        var asked = 0
        var adds by mutableStateOf<(() -> Unit)?>(null)
        useLibrary(songs)
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage(onAddMusic = adds) } }
        compose.waitUntil(10_000) { rows().size == 5 }
        val more = compose.activity.getString(R.string.menu_more)
        assertEquals("no menu over the songs without it", 0, compose.onAllNodesWithContentDescription(more).fetchSemanticsNodes().size)
        compose.runOnIdle { adds = { asked++ } }
        compose.waitForIdle()
        assertEquals("a menu over the songs", 1, compose.onAllNodesWithContentDescription(more).fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription(more).performClick()
        assertEquals("the playlists' files only over the playlists", 0, compose.onAllNodesWithText(compose.activity.getString(R.string.m3u_export_all)).fetchSemanticsNodes().size)
        compose.onNodeWithText("Add music").performClick()
        compose.waitForIdle()
        assertEquals(1, asked)
        assertEquals("the menu closes", 0, compose.onAllNodesWithText("Add music").fetchSemanticsNodes().size)
        val others = listOf("Playlists", "Albums", "Artists", "Folders")
        for (tab in others) {
            openTab(tab)
            compose.onNodeWithContentDescription(more).performClick()
            compose.onNodeWithText("Add music").performClick()
            compose.waitForIdle()
        }
        assertEquals("from every tab", 1 + others.size, asked)
    }

    /** Taps Library's [tab], as the user does. */
    private fun openTab(tab: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(tab) and isSelectable()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(tab) and isSelectable()).performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** What Library's Folders tab shows over [of]: its count, folders and songs, top to bottom. What it plays goes to [played], a shuffle from -1. */
    private fun foldersTab(of: List<Song>, played: MutableList<Triple<List<Song>, Int, QueueSource>> = mutableListOf()): () -> List<String> {
        playing(of, played) { LibraryPage() }
        openTab("Folders")
        val rows = {
            compose.onAllNodes(onScreen and hasContentDescription("", substring = true)).fetchSemanticsNodes()
                .sortedBy { it.boundsInRoot.top }.map { it.config[SemanticsProperties.ContentDescription].first() }
                .filter { Regex("\\d+ (songs?|folders?)|.+, \\d+ songs?|Kit made-up song .*").matches(it) }.map { if (it.startsWith("Kit")) it.substringBefore(",") else it }
        }
        compose.waitUntil(10_000) { rows().isNotEmpty() }
        return rows
    }

    /** [page] over [of], with its selection's bar at the bottom, as the shell shows it. What it plays goes to [played], a shuffle from -1. */
    private fun playing(of: List<Song>, played: MutableList<Triple<List<Song>, Int, QueueSource>>, page: @Composable () -> Unit) {
        val app = uiGraph
        compose.setContent {
            val graph = remember {
                object : UiGraph by app {
                    override val library = MutableStateFlow(LibraryState.Ready(Library.of(of, Settings())))
                    override val player = object : PlayerUiPort by app.player {
                        override fun play(songs: List<SongRef>, start: Int, source: QueueSource) { played += Triple(songs.map { ref -> of.first { it.ref == ref } }, start, source) }

                        override fun shuffle(songs: List<SongRef>, source: QueueSource) = play(songs, -1, source)
                    }
                }
            }
            Shell(remember { mutableStateOf(LedgerState()) }) {
                CompositionLocalProvider(LocalUiGraph provides graph) {
                    Box(Modifier.fillMaxSize()) {
                        page()
                        Box(Modifier.align(Alignment.BottomCenter)) { LocalNavigator.current.selectionBar?.invoke() }
                    }
                }
            }
        }
    }

    /** Holds [title]'s row, which picks that song alone. */
    private fun hold(title: String) {
        val row = onScreen and hasContentDescription("$title,", substring = true)
        compose.waitUntil(10_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(row).performTouchInput { longClick() }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("1 selected").fetchSemanticsNodes().isNotEmpty() }
    }

    /** The selection's "All", in its top bar. */
    private val all get() = compose.onNode(onScreen and hasText(sharedWords("lib_all")) and isToggleable())

    /** The selection's Play, its icon over its word; the header's has no word of its own on the screen. */
    private fun playSelected() {
        compose.onNode(onScreen and hasText(sharedWords("lib_play")) and !hasContentDescription(sharedWords("lib_play")) and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    private val onScreen = SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }

    /** [song] in no folder: at the top of the phone's storage, or in KJB's own folder on the iPhone. */
    private fun loose(song: Song) = song.copy(ref = SongRef("/storage/emulated/0/${song.title}.mp3"), folder = "")

    @Test
    fun foldersShowsSongsInNoFolderAndCountsThemWhenThereIsNoFolder() {
        val loose = songs.map(::loose)
        val played = mutableListOf<Triple<List<Song>, Int, QueueSource>>()
        val rows = foldersTab(loose, played)
        assertEquals(listOf("5 songs") + loose.map { it.title }, rows())
        compose.onNode(onScreen and hasContentDescription("Kit made-up song 3,", substring = true)).performClick()
        compose.waitUntil(10_000) { played.isNotEmpty() }
        compose.onNode(onScreen and hasContentDescription(sharedWords("lib_shuffle")) and hasClickAction()).performClick()
        compose.waitUntil(10_000) { played.size == 2 }
        assertEquals(listOf(2, -1).map { Triple(loose, it, QueueSource(SourceKind.FOLDER, "", "Folders")) }, played)
    }

    @Test
    fun foldersShowsSongsInNoFolderUnderItsFoldersAndPlaysThemAll() {
        val loose = songs.drop(3).map(::loose)
        val played = mutableListOf<Triple<List<Song>, Int, QueueSource>>()
        val rows = foldersTab(songs.take(3) + loose, played)
        assertEquals(listOf("1 folder", "Music › KJB test › Made up, 3 songs") + loose.map { it.title }, rows())
        compose.onNode(onScreen and hasContentDescription("Kit made-up song 5,", substring = true)).performClick()
        compose.waitUntil(10_000) { played.isNotEmpty() }
        compose.onNode(onScreen and hasContentDescription(sharedWords("lib_play")) and hasClickAction()).performClick()
        compose.waitUntil(10_000) { played.size == 2 }
        compose.onNode(onScreen and hasContentDescription(sharedWords("lib_shuffle")) and hasClickAction()).performClick()
        compose.waitUntil(10_000) { played.size == 3 }
        val source = QueueSource(SourceKind.FOLDER, "", "Folders")
        assertEquals(listOf(1, 0, -1).map { Triple(loose + songs.take(3), it, source) }, played)
    }

    @Test
    fun aSongHeldInFoldersIsSelectedAndPlaysAlone() {
        val loose = songs.drop(3).map(::loose)
        val played = mutableListOf<Triple<List<Song>, Int, QueueSource>>()
        foldersTab(songs.take(3) + loose, played)
        hold("Kit made-up song 5")
        playSelected()
        assertEquals(listOf(listOf(loose[1]) to 0), played.map { it.first to it.second })
        assertEquals("played, the selection ends", 0, compose.onAllNodesWithText("1 selected").fetchSemanticsNodes().size)
    }

    @Test
    fun allInFoldersSelectsTheSongsInNoFolderAndNeverThoseInsideTheFolders() {
        val loose = songs.drop(3).map(::loose)
        val played = mutableListOf<Triple<List<Song>, Int, QueueSource>>()
        foldersTab(songs.take(3) + loose, played)
        hold("Kit made-up song 5")
        all.assertIsOff().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("2 selected").fetchSemanticsNodes().isNotEmpty() }
        all.assertIsOn()
        playSelected()
        assertEquals(listOf(loose to 0), played.map { it.first to it.second })
    }

    @Test
    fun allOnAFoldersOwnPageSelectsTheSongsInItsFoldersTooAsReleased() {
        val own = made("Kit made-up song 9").let { it.copy(ref = SongRef("/storage/emulated/0/Music/${it.title}.mp3"), folder = "Music/") }
        val played = mutableListOf<Triple<List<Song>, Int, QueueSource>>()
        playing(songs + own, played) { CollectionPage(Page.Folder("Music")) }
        hold(own.title)
        all.performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("6 selected").fetchSemanticsNodes().isNotEmpty() }
        playSelected()
        assertEquals(listOf(listOf(own) + songs to 0), played.map { it.first to it.second })
    }

    /** Drawn for real (NATIVE), as the chevron says nothing: a folder's row is then the row beside it, to the pixel. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aFoldersRowEndsInItsMenuOrWithoutOneInTheChevronOfTheRowsBesideIt() {
        val folders = Library.of(songs, Settings()).root.rows
        val name = "Music › KJB test › Made up"
        var has by mutableStateOf(uiGraph.features)
        compose.setContent {
            Phone(has, remember { mutableStateOf(LedgerState()) }) {
                LazyColumn {
                    folderRows(folders, reduced = true)
                    item { NavRow(name, "5 songs", lead = { Tile(R.drawable.ic_folder_fill) }) {} }
                }
            }
        }
        fun menus() = compose.onAllNodesWithContentDescription(sharedWords("lib_more_folder")).fetchSemanticsNodes().size
        fun drawnAlike(): Boolean {
            val rows = compose.onAllNodesWithContentDescription("$name, 5 songs")
            assertEquals(2, rows.fetchSemanticsNodes().size)
            return rows[0].captureToImage().asAndroidBitmap().sameAs(rows[1].captureToImage().asAndroidBitmap())
        }
        assertEquals(1 to false, menus() to drawnAlike())
        compose.runOnIdle { has = has.copy(tools = false) }
        compose.waitForIdle()
        assertEquals(0 to true, menus() to drawnAlike())
    }

    @Test
    fun foldersIndexGoesByItsFoldersUnlessItHasMoreSongsInNone() {
        val foldered = ('A'..'Z').flatMap { letter -> (1..4).map { n -> songs.first().copy(ref = SongRef("/storage/emulated/0/$letter $n/Tide.mp3"), folder = "$letter $n/") } }
        // Thirty songs under the folders: a strip that counted them as folders would land seven letters past M.
        foldersTab(foldered + (1..30).map { loose(made("Kit made-up song $it")) })
        // The strip's stops are # and A to Z: the 13th is M's.
        val strip = onScreen and hasContentDescription(sharedWords("index_strip"))
        compose.waitUntil(10_000) { compose.onAllNodes(strip).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(strip).performSemanticsAction(SemanticsActions.SetProgress) { it(13f) }
        compose.waitUntil("M's first folder shows", 10_000) { compose.onAllNodes(onScreen and hasContentDescription("M 1, 1 song")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(strip).performSemanticsAction(SemanticsActions.SetProgress) { it(26f) }
        compose.waitUntil("Z's first folder shows", 10_000) { compose.onAllNodes(onScreen and hasContentDescription("Z 1, 1 song")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun theSongsInNoFolderUnderTheFoldersHaveNoFoldersLetter() {
        val foldered = ('A'..'Z').flatMap { letter -> (1..4).map { n -> songs.first().copy(ref = SongRef("/storage/emulated/0/$letter $n/Tide.mp3"), folder = "$letter $n/") } }
        val rows = foldersTab(foldered + (1..30).map { loose(made("Kit made-up song $it")) })
        val strip = onScreen and hasContentDescription(sharedWords("index_strip"))
        fun says() = compose.onNode(strip).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        compose.waitUntil(10_000) { compose.onAllNodes(strip).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(strip).performSemanticsAction(SemanticsActions.SetProgress) { it(25f) }
        compose.waitUntil("Y's first folder is the top row", 10_000) { says() == "Y" }
        repeat(3) { compose.onRoot().performTouchInput { swipeUp() } }
        compose.waitForIdle()
        assertEquals("only songs in no folder show", emptyList<String>(), rows().filterNot { it.startsWith("Kit made-up song") })
        assertNull(says())
    }

    @Test
    fun foldersWithMoreSongsInNoFolderThanFoldersHasTheirThumb() {
        foldersTab(songs.take(1) + (1..150).map { loose(made("Kit made-up song $it")) })
        compose.waitUntil(10_000) { compose.onAllNodes(onScreen and hasContentDescription(sharedWords("index_handle"))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodes(onScreen and hasContentDescription(sharedWords("index_strip"))).fetchSemanticsNodes().size)
    }

    @Test
    fun anEmptyLibraryOffersAddMusicOnlyWhereThePhoneHasIt() {
        var asked = 0
        var adds by mutableStateOf<(() -> Unit)?>(null)
        useLibrary(emptyList())
        compose.setContent { Shell(remember { mutableStateOf(LedgerState()) }) { LibraryPage(onAddMusic = adds) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Songs on your phone show here.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithText("Add music").fetchSemanticsNodes().size)
        compose.runOnIdle { adds = { asked++ } }
        compose.waitForIdle()
        assertEquals("a button under the words", 1, compose.onAllNodes(hasText("Add music") and hasClickAction()).fetchSemanticsNodes().size)
        compose.onNodeWithText("Add music").performClick()
        compose.waitForIdle()
        assertEquals(1, asked)
    }

    @Test
    fun anEmptyLibrarySaysWhereSongsGoOnAPhoneWithoutOtherPlayers() {
        val app = uiGraph
        useLibrary(emptyList())
        compose.setContent { Phone(app.features.copy(otherPlayers = false), remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("No songs yet").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, compose.onAllNodesWithText("Add songs to the KJB folder in the Files app.").fetchSemanticsNodes().size)
    }

    @Test
    fun libraryLeadsWithBuiltForYouOnlyWithSuggestions() {
        val app = uiGraph
        var features by mutableStateOf(app.features)
        useLibrary(songs)
        compose.setContent { Phone(features, remember { mutableStateOf(LedgerState()) }) { LibraryPage() } }
        // Library's pager also places Playlists beside Songs, off the screen, with a heading of the same words.
        fun led() = compose.onAllNodes(hasText("Built for you") and SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }).fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(10_000) { rows().size == 5 && led() }
        compose.runOnIdle { features = app.features.copy(suggestions = false) }
        compose.waitForIdle()
        assertFalse(led())
        assertEquals(5, rows().size)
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
                Thread.sleep(10)
            }
            fail("the counts were never read")
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    /** A ledger's entries that tell [compared] each time they are compared with another map, or read for the sort sheet's counts. */
    private class Counted(entries: Map<String, LedgerEntry>, private val compared: () -> Unit) : HashMap<String, LedgerEntry>(entries) {
        override fun equals(other: Any?): Boolean = super.equals(other).also { compared() }

        override fun get(key: String): LedgerEntry? = super.get(key).also { if (Throwable().stackTrace.any { "filterCounts" in it.methodName }) compared() }

        override fun hashCode(): Int = super.hashCode()
    }

    /** The song rows shown, by their titles, and whether TalkBack hears each is a favourite. */
    private fun favouriteRows(): Map<String, Boolean> {
        val favourite = sharedWords("lib_favourite")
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

    /** The app's Covers & tags looks [songs]' album up as a made-up release of the same songs, named [album]; [write] is all it changes. */
    private fun useCovers(songs: List<Song>, album: String = "Made up", write: suspend () -> BatchResult = { error("nothing is changed here") }) {
        val credit = Credit(listOf(Credit.Part("Made-up artist")))
        val tracks = songs.mapIndexed { i, song -> MbTrack("t$i", "r$i", i + 1, song.title, song.durationMs, credit) }
        val release = MbRelease("made-up", album, credit, releaseGroup = null, trackCount = tracks.size, media = listOf(MbMedium(1, "CD", tracks.size, tracks)))
        val folder = createTempDirectory("kjb-covers").toFile()
        val covers = CoversTags(
            songs = { songs },
            source = FakeAlbumSource().apply {
                answer = { Lookup.Done(Proposal.Ready(AlbumMatch.match(it, release))) }
                previewOf = { MetaAnswer.NotFound }
            },
            write = { _, _, _, _, _ -> write() },
            undoEntry = { error("nothing is undone here") },
            undo = UndoStore(TagDirs(folder) {}),
            store = CoversTagsStore(File(folder, "covers-tags.json")),
            lyrics = { _, _ -> },
            coversChanged = {},
            access = { true },
            scope = scope,
        )
        val field = TagsGraph::class.java.getDeclaredField("coversTags").apply { isAccessible = true }
        val before = field.get(TagsGraph)
        field.set(TagsGraph, covers)
        coversBack = {
            field.set(TagsGraph, before)
            folder.deleteRecursively()
        }
    }

    private var libraryBack: () -> Unit = {}
    private var coversBack: () -> Unit = {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun putTheLibraryBack() {
        libraryBack()
        scope.cancel()
        coversBack()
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

    /** The [Shell] on a phone that [has] these features. */
    @Composable
    private fun Phone(has: UiFeatures, ledger: State<LedgerState>, content: @Composable () -> Unit) {
        val app = uiGraph
        val graph = remember(has) {
            object : UiGraph by app {
                override val features = has
            }
        }
        Shell(ledger) { CompositionLocalProvider(LocalUiGraph provides graph, content = content) }
    }

    /** One of Library's tabs over [library], with nothing leading it, on a phone with [features]. */
    private fun tabShown(features: () -> UiFeatures, library: Library, tab: @Composable (LibraryUi, Library, LibraryHead) -> Unit) {
        compose.setContent {
            val ledger = remember { mutableStateOf(LedgerState()) }
            Phone(features(), ledger) {
                tab(
                    remember { LibraryUi(LibraryState.Ready(library), Settings(), PlaylistsState(), ledgerState = ledger) },
                    library,
                    remember { LibraryHead(LibraryTab.SONGS, recap = null, friends = false, huddle = mutableStateOf(null), inbox = mutableStateOf(null)) },
                )
            }
        }
    }

    /** The tabs' sorts as a backup of a phone that keeps plays can bring them. */
    private val sortedByPlays = Settings(library = LibrarySettings(songSort = SortSongs.LAST_PLAYED, albumSort = SortAlbums.PLAY_COUNT, artistSort = SortArtists.LAST_PLAYED))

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

/**
 * How many times each composable named in [names] (its full name) ran its body while [block] ran, from the trace
 * markers Compose's compiler puts in each one.
 */
@OptIn(InternalComposeTracingApi::class)
internal fun composed(vararg names: String, block: () -> Unit): Map<String, Int> {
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

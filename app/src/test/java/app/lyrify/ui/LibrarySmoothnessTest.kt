package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performScrollToIndex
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
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.ListSort
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.Settings
import app.lyrify.settings.SongList
import app.lyrify.settings.SortSongs
import app.lyrify.stats.SongPlays
import app.lyrify.stats.recapMonthOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun aSongListKeepsItsPlaceOverATurnOfThePhoneWhileItsSongsAreSortedAgain() {
        // A turn of the phone or the process ending: the list's place is restored while the songs are still sorted, off
        // the main thread. Laid out with its header alone, it had lost that place and come back at the top.
        val many = (1..60).map { made("Kit made-up song %02d".format(it)) }
        val ui = LibraryUi(LibraryState.Ready(Library.of(many, Settings())), Settings(), PlaylistsState(), queues = emptyList(), ledgerState = mutableStateOf(LedgerState()))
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
        val ui = LibraryUi(LibraryState.Ready(library), settings, PlaylistsState(favouriteSongs = many.reversed().map { it.ref }), queues = emptyList(), ledgerState = mutableStateOf(LedgerState()))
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
        val month = recapMonthOf(System.currentTimeMillis(), ZoneId.systemDefault())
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

    /** A ledger's entries that tell [compared] each time they are compared with another map. */
    private class Counted(entries: Map<String, LedgerEntry>, private val compared: () -> Unit) : HashMap<String, LedgerEntry>(entries) {
        override fun equals(other: Any?): Boolean = super.equals(other).also { compared() }

        override fun hashCode(): Int = super.hashCode()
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

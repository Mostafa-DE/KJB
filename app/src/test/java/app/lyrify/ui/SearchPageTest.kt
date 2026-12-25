package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.library.search.LyricHit
import app.lyrify.library.search.LyricsSearch
import app.lyrify.library.search.Match
import app.lyrify.library.search.MatchKind
import app.lyrify.library.search.NoLyricsSearch
import app.lyrify.library.search.RecentSearches
import app.lyrify.library.search.RecentSearchesFile
import app.lyrify.library.search.SearchGraph
import app.lyrify.library.search.searchSource
import app.lyrify.library.song
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueSource
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.stats.InteractionsPort
import app.lyrify.stats.PlaysQuery
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.Target
import app.lyrify.stats.TargetKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Search's pages drawn over a graph of the test's own: what a search finds, plays, keeps and notes. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SearchPageTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val lantern = song("Music/Harbour Glass/Paper Lantern.mp3", artist = "Wren")
    private val most = song("Music/Harbour Glass/Most of the Tide.mp3", artist = "Auk")
    private val bell = song("Music/Night Ferry/Tide Bell.mp3", artist = "Kit")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val played = mutableListOf<Triple<List<SongRef>, Int, QueueSource>>()
    private val noted = mutableListOf<Pair<String, Target?>>()
    private val forgotten = mutableListOf<String>()
    private var refreshed = 0
    private val ledger = mutableStateOf(LedgerState())

    private val playsWritten = MutableStateFlow(0)
    private val reading = MutableStateFlow(false)

    @Volatile
    private var playsRead = false

    @Volatile
    private var lyricsAsked = false

    @Volatile
    private var stored = listOf("ferry")

    private val searches = RecentSearches(
        object : RecentSearchesFile {
            override val readable = true
            override fun load(): List<String> = stored
            override fun save(searches: List<String>): Boolean = true.also { stored = searches }
        },
        scope,
    )

    @After
    fun stop() = scope.cancel()

    @Test
    fun `a search finds songs, the lists by plays and a line of lyrics, and the field says so`() {
        show()
        shown("Songs, artists, lyrics")
        assertEquals("Search opening looks at the lyrics again", 1, refreshed)
        type("most")
        described(MOST)
        described("$BELL, $LINE")
        described("Most played, 0 songs")
        described("3 results")
        described("More for Most of the Tide")
        assertTrue(playsRead)
        assertEquals("a play logged counts the lists again", 1, playsWritten.subscriptionCount.value)
        reading.value = true
        shown("Reading your lyrics…")
    }

    @Test
    fun `lyrics written while Search is open are looked at again`() {
        show()
        shown("Songs, artists, lyrics")
        compose.runOnIdle { ledger.value = LedgerState(entries = mapOf(bell.path to LedgerEntry(bell.path, bell.title, durationMs = 200_000, status = LyricsStatus.SYNCED, updatedAt = 1))) }
        compose.waitForIdle()
        assertEquals(2, refreshed)
    }

    @Test
    fun `a song's More opens its sheet on Search`() {
        show()
        type("most")
        described("More for Most of the Tide")
        compose.onNodeWithContentDescription("More for Most of the Tide").performClick()
        songSheetOf("Most of the Tide")
    }

    @Test
    fun `a song's More opens its sheet in View all`() {
        show { SearchAllPage(Page.SearchAll(SearchGroup.SONGS, "most")) }
        described("More for Most of the Tide")
        compose.onNodeWithContentDescription("More for Most of the Tide").performClick()
        songSheetOf("Most of the Tide")
    }

    @Test
    fun `where plays are not kept, the lists by plays are not found and Recently added still is`() {
        show(changed = { it.copy(playCounts = false) })
        type("most")
        described("$BELL, $LINE")
        described("2 results")
        type("recently")
        described("Recently added, 0 songs")
        described("1 result")
        type("not played")
        described("0 results")
        assertFalse("the lists by plays are not worked out", playsRead)
        assertEquals("a play logged counts nothing again", 0, playsWritten.subscriptionCount.value)
    }

    @Test
    fun `where no lyrics are searched, the field does not name them, and Search asks for none and finds none`() {
        reading.value = true
        show(changed = { it.copy(lyricsSearch = false) })
        shown("Songs, artists, albums")
        // A line of Tide Bell's and no name: "0 results" is said only once the search is done.
        type("made up")
        described("0 results")
        assertFalse("lyrics were asked for", lyricsAsked)
        compose.onNodeWithText("Reading your lyrics…").assertDoesNotExist()
        assertEquals(0, refreshed)
    }

    @Test
    fun `where the song sheet is off, a song found has no menu`() {
        show(changed = { it.copy(songSheets = false) })
        type("most")
        described("$BELL, $LINE")
        assertEquals(0, compose.onAllNodesWithContentDescription("More for Most of the Tide").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("More for Tide Bell").fetchSemanticsNodes().size)
    }

    @Test
    fun `where the song sheet is off, a song in View all has no menu`() {
        show(changed = { it.copy(songSheets = false) }) { SearchAllPage(Page.SearchAll(SearchGroup.SONGS, "most")) }
        described(MOST)
        assertEquals(0, compose.onAllNodesWithContentDescription("More for Most of the Tide").fetchSemanticsNodes().size)
    }

    @Test
    fun `a song tapped plays the results from it, and the search is kept and noted with it`() {
        show()
        type("most")
        described("$BELL, $LINE")
        compose.onNodeWithContentDescription("$BELL, $LINE").performClick()
        compose.waitUntil("it plays", 5_000) { played.isNotEmpty() }
        assertEquals(listOf(Triple(listOf(most.ref, bell.ref), 1, searchSource("most"))), played)
        assertEquals(listOf("most" to Target(TargetKind.SONG, bell.path)), noted)
        compose.waitUntil("it is kept", 5_000) { stored == listOf("most", "ferry") }
    }

    @Test
    fun `the search key keeps the words, and a recent search's x forgets them in the interaction log too`() {
        show()
        described("Remove ferry")
        compose.onNodeWithContentDescription("Remove ferry").performClick()
        shown("Nothing yet")
        assertEquals(listOf("ferry"), forgotten)
        type("lantern")
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntil("it is kept", 5_000) { stored == listOf("lantern") }
        assertEquals(listOf("lantern" to null), noted)
    }

    @Test
    fun `View all of In lyrics lists its songs, and Play plays every one`() {
        show { SearchAllPage(Page.SearchAll(SearchGroup.LYRICS, "most")) }
        shown("In lyrics · most")
        described("$BELL, $LINE")
        shown("1 song")
        // The count beside Play, not the same words of another row.
        val play = compose.onNodeWithText("Play").getBoundsInRoot()
        assertTrue(compose.onNodeWithText("1 song").getBoundsInRoot().let { it.top < play.bottom && it.bottom > play.top })
        compose.onNodeWithText("Play").performClick()
        compose.waitUntil("it plays", 5_000) { played.isNotEmpty() }
        assertEquals(listOf(Triple(listOf(bell.ref), 0, searchSource("most"))), played)
    }

    @Test
    fun `the app's graph gives Search the app's own searches, lyrics index and interaction log`() {
        val app = compose.activity.application
        assertSame(SearchGraph.recent(app), uiGraph.recentSearches)
        assertSame(SearchGraph.lyrics(app), uiGraph.lyricsSearch)
        assertSame(StatsGraph.interactions(app), uiGraph.interactions)
        // Read from the source: SearchGraph's index follows the process's first library, so a test cannot see it look again.
        assertTrue(File("src/main/java/app/lyrify/ui/AndroidUiGraph.kt").readText().contains("override fun refreshLyrics() = SearchGraph.refreshLyrics()"))
    }

    private fun show(changed: (UiFeatures) -> UiFeatures = { it }, page: @Composable () -> Unit = { SearchPage() }) {
        val graph = object : UiGraph by uiGraph {
            override val features = changed(uiGraph.features)
            override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(lantern, most, bell), Settings())))
            override val recentSearches = searches
            override val lyricsSearch = Lines()
            override fun refreshLyrics() {
                refreshed++
            }

            override val playsWritten = this@SearchPageTest.playsWritten
            override val plays: PlaysQuery get() = uiGraph.plays.also { playsRead = true }

            override val interactions = object : InteractionsPort {
                override fun searched(words: String, result: Target?) {
                    noted += words to result
                }

                override fun forget(words: String) {
                    forgotten += words
                }

                override fun lyrics(path: String) = error("Search shows no lyrics")
            }
            override val player = object : PlayerUiPort by uiGraph.player {
                override fun play(songs: List<SongRef>, start: Int, source: QueueSource) {
                    played += Triple(songs, start, source)
                }
            }
        }
        compose.setContent {
            CompositionLocalProvider(
                LocalUiGraph provides graph,
                LocalNavigator provides rememberNavigator(DockTab.SEARCH) { NavState.start(DockTab.SEARCH) },
                LocalToasts provides remember { ToastState() },
                LocalLedger provides ledger,
            ) { LyrifyTheme { page() } }
        }
    }

    /** The song sheet of [title], its name at the sheet's head. */
    private fun songSheetOf(title: String) {
        compose.waitUntil("the song sheet shows", 5_000) { compose.onAllNodesWithText(sharedWords("lib_hide")).fetchSemanticsNodes().size == 1 }
        compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
    }

    private fun type(words: String) = compose.onNode(hasSetTextAction()).performTextReplacement(words)

    /** The results are found off the main thread. */
    private fun shown(text: String) = compose.waitUntil("\"$text\" shows", 5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }

    private fun described(words: String) = compose.waitUntil("\"$words\" is said", 5_000) { compose.onAllNodesWithContentDescription(words).fetchSemanticsNodes().size == 1 }

    /** Tide Bell has the one line of lyrics. */
    private inner class Lines : LyricsSearch by NoLyricsSearch {
        override val building = reading

        override suspend fun find(query: String, library: Library, settings: LibrarySettings, from: Int, limit: Int): List<LyricHit> {
            lyricsAsked = true
            return if (query in FOUND) listOf(LyricHit(bell, bell.title, LINE, 1_000, Match(MatchKind.WORD_START, 0, 4))) else emptyList()
        }

        override suspend fun count(query: String): Int {
            lyricsAsked = true
            return if (query in FOUND) 1 else 0
        }
    }

    private companion object {
        val FOUND = setOf("most", "made up")
        const val LINE = "Most of all, a made-up line"
        const val MOST = "Most of the Tide, Auk, 3 minutes 20 seconds"
        const val BELL = "Tide Bell, Kit, 3 minutes 20 seconds"
    }
}

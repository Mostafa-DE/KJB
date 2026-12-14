package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.Album
import app.lyrify.library.Artist
import app.lyrify.library.Folder
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.Song
import app.lyrify.library.SongsRead
import app.lyrify.library.search.Hit
import app.lyrify.library.search.LibraryHits
import app.lyrify.library.search.LyricHit
import app.lyrify.library.search.Match
import app.lyrify.library.search.MatchKind
import app.lyrify.library.song
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.stats.Target
import app.lyrify.stats.TargetKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Search's results as the page shows them: groups in order with counts, the first four, then View all. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class SearchScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val at = Match(MatchKind.WORD_START, 0, 1)
    private val songs = (1..6).map { song("Music/Harbour Glass/Lantern $it.mp3") }
    private val bell = song("Music/Night Ferry/Tide Bell.mp3")

    private fun songHits(list: List<Song>) = list.map { Hit(it, it.title, at) }

    private fun lyricHits(list: List<Song>) = list.map { LyricHit(it, it.title, "A made-up line", 1_000, at) }

    private val results = SearchResults(
        query = "lantern",
        songs = songHits(songs),
        albums = listOf("Harbour Glass", "Harbour Lights").map { Hit(Album("[\"Kit Calloway\",\"$it\"]", it, "Kit Calloway", songs, null), it, at) },
        folders = listOf(Hit(Folder("Music/Lanterns", "Lanterns", songs, emptyList()), "Lanterns", at)),
        lists = (1..4).map { Hit(ListRow(Page.Playlist("p$it"), "Lantern list $it", 3, 0), "Lantern list $it", at) },
        lyrics = lyricHits(listOf(songs[0], bell, songs[1], songs[2], songs[3])),
    )

    @Test
    fun `the interaction log notes a page by its kind and key, and a built-in list or a tool as nothing`() {
        assertEquals(Target(TargetKind.ALBUM, "[\"Kit Calloway\",\"Harbour Glass\"]"), targetOf(Page.Album("[\"Kit Calloway\",\"Harbour Glass\"]")))
        assertEquals(Target(TargetKind.ARTIST, "Kit Calloway"), targetOf(Page.Artist("Kit Calloway")))
        assertEquals(Target(TargetKind.FOLDER, "Music/Lanterns"), targetOf(Page.Folder("Music/Lanterns")))
        assertEquals(Target(TargetKind.PLAYLIST, "p1"), targetOf(results.lists.first().item.page))
        assertNull(targetOf(Page.BuiltIn(BuiltInList.MOST_PLAYED)))
        assertNull(targetOf(Page.Genre("Folk")))
        assertNull(targetOf(Page.Duplicates))
    }

    @Test
    fun `groups show in order, each with its count, empty ones left out`() {
        assertEquals(
            listOf(
                ResultGroup(SearchGroup.SONGS, 6),
                ResultGroup(SearchGroup.ALBUMS, 2),
                ResultGroup(SearchGroup.FOLDERS, 1),
                ResultGroup(SearchGroup.PLAYLISTS, 4),
                ResultGroup(SearchGroup.LYRICS, 5),
            ),
            resultGroups(results),
        )
    }

    @Test
    fun `In lyrics shows once the lyrics are searched`() {
        val waiting = results.copy(lyrics = null)

        assertFalse(resultGroups(waiting).any { it.group == SearchGroup.LYRICS })
        assertEquals(0, waiting.count(SearchGroup.LYRICS))
    }

    @Test
    fun `each group shows its first four, then View all`() {
        val viewAll = resultGroups(results).associate { it.group to it.viewAll }

        assertEquals(mapOf(SearchGroup.SONGS to true, SearchGroup.ALBUMS to false, SearchGroup.FOLDERS to false, SearchGroup.PLAYLISTS to false, SearchGroup.LYRICS to true), viewAll)
        assertEquals(4, shownCount(results, SearchGroup.SONGS, all = false))
        assertEquals(6, shownCount(results, SearchGroup.SONGS, all = true))
        assertEquals(2, shownCount(results, SearchGroup.ALBUMS, all = false))
        assertEquals(4, shownCount(results, SearchGroup.PLAYLISTS, all = false))
        assertEquals(0, shownCount(results, SearchGroup.ARTISTS, all = true))
        assertTrue(results.artists.isEmpty() && results.count(SearchGroup.ARTISTS) == 0)
        assertEquals(emptyList<Hit<Artist>>(), results.artists)
    }

    @Test
    fun `a tapped song plays the song results, then the songs found only in lyrics`() {
        assertEquals(songs + bell, results.queue)
    }

    @Test
    fun `In lyrics counts every song found while it holds only the first page`() {
        val page = results.copy(lyrics = lyricHits(songs.take(4)), lyricsCount = 9)

        assertEquals(9, page.count(SearchGroup.LYRICS))
        assertTrue(resultGroups(page).single { it.group == SearchGroup.LYRICS }.viewAll)
        assertEquals(4, shownCount(page, SearchGroup.LYRICS, all = false))
        assertEquals(0, page.copy(lyrics = null).count(SearchGroup.LYRICS))
        assertEquals(9, namedResults("lantern", LibraryHits(), emptyList(), page).lyricsCount)
    }

    @Test
    fun `new words never keep the last words' lyric rows, while the same words keep theirs until new ones are in`() {
        val found = LibraryHits(songs = songHits(songs.take(2)))

        val typed = namedResults("lanterns", found, emptyList(), results)
        assertNull(typed.lyrics)
        assertFalse(resultGroups(typed).any { it.group == SearchGroup.LYRICS })
        assertEquals(songs.take(2), typed.queue)

        val again = namedResults("lantern", found, emptyList(), results)
        assertEquals(results.lyrics, again.lyrics)
    }

    @Test
    fun `the field takes the focus when Search opens or is tapped again, not when the count is already handled`() {
        assertTrue(focusDue(opens = 1, handled = 0))
        assertTrue(focusDue(opens = 2, handled = 1))
        // A turn of the phone restores the handled count: no keyboard then.
        assertFalse(focusDue(opens = 1, handled = 1))
        assertFalse(focusDue(opens = 0, handled = 0))
    }

    /** User 2026-11-23 (r4): a Search tap selects the words in the field, so typing replaces them; no clearing first. */
    @Test
    fun `each Search tap selects the words in the field, and an empty field just gets the caret`() {
        // What a tap leaves in the field: its words all selected, as a rename's name starts.
        assertEquals(TextFieldValue("lantern", TextRange(0, "lantern".length)), nameField(TextFieldValue("lantern", TextRange(3)).text))
        assertEquals(TextFieldValue("", TextRange(0)), nameField(""))
        // Search's field keeps its selection, and the count of Search taps (opens) selects its words each time.
        val screen = File("src/main/java/app/lyrify/ui/SearchScreen.kt").readText()
        assertTrue(screen.contains("var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }"))
        assertTrue(screen.contains("FocusOnOpen(focus, nav.state.searchOpens, onOpen = { query = nameField(query.text) })"))
        val focusOnOpen = screen.substringAfter("fun FocusOnOpen(").substringBefore("\n}\n")
        assertTrue(Regex("""if \(!focusDue\(opens, handled\)\) return@LaunchedEffect\s+handled = opens\s+onOpen\(\)""").containsMatchIn(focusOnOpen))
    }

    /** Lead 2026-11-23: coming back to Search keeps the results' place; only a tap on its page itself goes to the top. */
    @Test
    fun `only a tap on Search while its page shows sends its lists to the top, each list on its own`() {
        val page = File("src/main/java/app/lyrify/ui/SearchScreen.kt").readText().substringAfter("fun SearchPage(").substringBefore("\n}\n")
        assertTrue(page.contains("val reselects = nav.state.reselectsOf(DockTab.SEARCH)"))
        assertTrue(page.contains("ReselectToTop(reselects) { recentList.scrollToItem(0) }"))
        assertTrue(page.contains("ReselectToTop(reselects) { resultList.scrollToItem(0) }"))
    }

    /** Council u7 (2026-12-02): TalkBack heard "0 results" while a query's lyrics were still being searched. */
    @Test
    fun `the results count is said once there is something to count or the lyrics are searched, never 0 before`() {
        val screen = File("src/main/java/app/lyrify/ui/SearchScreen.kt").readText()
        assertTrue(screen.contains("if (groups.isNotEmpty() || results.lyrics != null) item(key = \"count\", contentType = \"count\")"))
    }

    /** Council u7: a play counted while View all of In lyrics was open started its list again from the first page. */
    @Test
    fun `View all of In lyrics read again for the same words reads as many rows as it showed, so it keeps its length and place`() {
        val results = File("src/main/java/app/lyrify/ui/SearchScreen.kt").readText().substringAfter("private fun rememberSearchResults(").substringBefore("\n}\n")
        // Pages of the store, read on until the hits reach the rows shown (a song gone from the library is no hit).
        assertTrue(results.contains("val shownRows = value?.lyrics?.size ?: 0"))
        assertTrue(Regex("""lyrics\.find\(query, searched, shown, from, LYRICS_PAGE\)[^\n]*\s+from \+= LYRICS_PAGE\s+[^\n]*\s+if \(read\.size < shownRows && from < total\) continue\s+value = """).containsMatchIn(results))
    }

    @Test
    fun `the field takes the focus on the frame it attaches`() = runTest {
        var tries = 0
        assertTrue(openAndFocus(frame = { yield() }) { ++tries == 3 })
        assertEquals(3, tries)
    }

    @Test
    fun `a field that never attaches stops being asked after the tries`() = runTest {
        var tries = 0
        assertFalse(openAndFocus(frame = { yield() }) { tries++; false })
        assertEquals(60, tries)
    }

    @Test
    fun `a song result's more opens the song sheet, on Search and on its View all`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val source = object : LibrarySource {
            override fun read() = SongsRead.Songs(songs)
            override fun stamp(): String? = "1"
            override val changes = emptyFlow<Unit>()
        }
        val before = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        val more = hasContentDescription(compose.activity.getString(R.string.lib_more_for, "Lantern 1"))
        val sheet = hasText(compose.activity.getString(R.string.player_menu_go_to))
        var all by mutableStateOf(false)
        try {
            compose.setContent {
                val nav = remember { Navigator(NavState.start(DockTab.SEARCH)) }
                val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
                CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides remember { ToastState() }) {
                    if (all) SearchAllPage(Page.SearchAll(SearchGroup.SONGS, "lantern")) else SearchPage()
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasSetTextAction()).performTextInput("lantern")
            for (page in listOf("Search", "View all")) {
                compose.waitUntil(10_000) { compose.onAllNodes(sheet).fetchSemanticsNodes().isEmpty() && compose.onAllNodes(more).fetchSemanticsNodes().isNotEmpty() }
                compose.onNode(more).performClick()
                compose.waitForIdle()
                compose.onNode(sheet).assertExists(page)
                compose.runOnIdle { all = true }
            }
        } finally {
            LibraryGraph.putRepository(before)
            scope.cancel()
        }
    }
}

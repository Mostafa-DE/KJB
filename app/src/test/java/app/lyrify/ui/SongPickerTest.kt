package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.song
import app.lyrify.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The song picker (a tone's song, a song for a friend): its list, its filters, its search and its order. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SongPickerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val tide = LedgerEntry("Music/tide.mp3", "Made-up Tide", "Wren", durationMs = 300_000, status = LyricsStatus.SYNCED, updatedAt = 0)
    private val ember = LedgerEntry("Music/ember.mp3", "Made-up Ember", null, durationMs = 60_000, status = LyricsStatus.NEEDS_CHECK, updatedAt = 0)
    private val bell = LedgerEntry("Music/bell.mp3", "Tide Bell", "Kit", durationMs = 120_000, status = LyricsStatus.NOT_FOUND, updatedAt = 0)
    private val picked = mutableListOf<LedgerEntry>()
    private var dismissed = 0

    @Test
    fun `the songs show under their day, and a tap picks one`() {
        show(listOf(tide, ember, bell))
        shown("3 songs")
        shown("Earlier")
        assertEquals(4, compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes().size)
        assertEquals(1, described("Made-up Ember, No artist, To check, 1 minute"))
        val row = compose.onNodeWithContentDescription("Made-up Tide, Wren, Synced, 5 minutes")
        assertEquals("Choose song", row.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label)
        row.performClick()
        compose.runOnIdle { assertEquals(listOf(tide), picked) }
    }

    @Test
    fun `a group's segment narrows the list, and Clear brings it back`() {
        show(listOf(tide, ember, bell))
        shown("3 songs")
        compose.onNodeWithContentDescription("To check, 1 songs").performClick()
        shown("1 song")
        assertEquals(0, described("Made-up Tide, Wren, Synced, 5 minutes"))
        compose.onNodeWithText("Clear").performClick()
        shown("3 songs")
    }

    @Test
    fun `a search with no matches says so, and its button clears it`() {
        show(listOf(tide, ember, bell))
        shown("Search songs or artists")
        compose.onNode(hasSetTextAction()).performTextInput("Rook")
        shown("No matches")
        assertEquals(1, described("Clear search"))
        compose.onNodeWithText("Clear search and filters").performClick()
        shown("3 songs")
        assertEquals(0, described("Clear search"))
    }

    @Test
    fun `Sort puts the songs under their letters`() {
        show(listOf(tide, ember, bell))
        shown("Earlier")
        compose.onNodeWithContentDescription("Sort").performClick()
        shown("Recent first")
        shown("Artist A to Z")
        compose.onNodeWithText("Title A to Z").performClick()
        shown("M")
        shown("T")
        assertEquals(0, compose.onAllNodesWithText("Earlier").fetchSemanticsNodes().size)
    }

    @Test
    fun `with no songs it says what fills it, and Back closes it`() {
        show(emptyList())
        shown("No songs yet")
        shown("Play a song in any music app.")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun `on a phone whose songs are the KJB folder's, with no songs it says to add them there`() {
        show(emptyList(), folderPhone(LibraryState.Ready(Library.of(emptyList(), Settings()))))
        shown("No songs yet")
        shown("Add songs to the KJB folder in the Files app.")
        assertEquals(0, compose.onAllNodesWithText("Play a song in any music app.").fetchSemanticsNodes().size)
    }

    @Test
    fun `on a phone whose songs are the KJB folder's, it lists the library's, with no word on their lyrics, and a tap picks the file`() {
        val songs = listOf(
            song("Music/One/tide.mp3", title = "Made-up Tide", artist = "Wren", durationMs = 300_000),
            song("Music/Two/tide.mp3", title = "Made-up Tide", artist = "Auk", durationMs = 300_000),
            song("Music/bell.mp3", title = "Tide Bell", artist = null, durationMs = 120_000),
        )
        show(emptyList(), folderPhone(LibraryState.Ready(Library.of(songs, Settings()))))
        shown("3 songs")
        assertEquals(1, described("Tide Bell, No artist, 2 minutes"))
        // None of the four groups' segments ("To check, 1 songs").
        assertEquals(0, compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes().size)
        compose.onNode(hasSetTextAction()).performTextInput("auk")
        shown("1 song")
        compose.onNodeWithContentDescription("Made-up Tide, Auk, 5 minutes").performClick()
        compose.runOnIdle { assertEquals(listOf(songs[1].path), picked.map { it.path }) }
    }

    @Test
    fun `on a phone whose songs are the KJB folder's, a library still being read is not an empty one`() {
        val read = MutableStateFlow<LibraryState>(LibraryState.Loading)
        show(emptyList(), object : UiGraph by folderPhone(LibraryState.Loading) {
            override val library = read
        })
        shown("Search songs or artists")
        // Read as empty first, so the list is there: then its "No songs yet" must go while the library is read again.
        read.value = LibraryState.Ready(Library.of(emptyList(), Settings()))
        shown("No songs yet")
        read.value = LibraryState.Loading
        compose.waitUntil(10_000) { compose.onAllNodesWithText("No songs yet").fetchSemanticsNodes().isEmpty() }
        assertEquals(0, compose.onAllNodesWithText("Can't read your songs").fetchSemanticsNodes().size)
        read.value = LibraryState.Ready(Library.of(listOf(song("Music/tide.mp3", title = "Made-up Tide", artist = "Wren", durationMs = 300_000)), Settings()))
        shown("1 song")
    }

    @Test
    fun `on a phone whose songs are the KJB folder's, a big library whose list is being made has no word on missing songs`() {
        val songs = (1..20_000).map { song("Music/tide$it.mp3", title = "Made-up Tide $it", artist = "Wren", durationMs = 300_000) }
        show(emptyList(), folderPhone(LibraryState.Ready(Library.of(songs, Settings()))))
        val said = mutableSetOf<String>()
        compose.waitUntil("the songs show", 30_000) {
            listOf("No songs yet", "No matches", "0 songs").filterTo(said) { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodesWithContentDescription("Made-up Tide", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        // Nor for a moment after.
        runCatching { compose.waitUntil(1_000) { listOf("No songs yet", "No matches", "0 songs").filterTo(said) { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }.isNotEmpty() } }
        assertEquals(emptySet<String>(), said)
    }

    @Test
    fun `on a phone whose songs are the KJB folder's, the first songs to come never show as No matches`() {
        val read = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(emptyList(), Settings())))
        show(emptyList(), object : UiGraph by folderPhone(LibraryState.Loading) {
            override val library = read
        })
        shown("No songs yet")
        val songs = (1..20_000).map { song("Music/tide$it.mp3", title = "Made-up Tide $it", artist = "Wren", durationMs = 300_000) }
        read.value = LibraryState.Ready(Library.of(songs, Settings()))
        var said = false
        compose.waitUntil("the songs show", 30_000) {
            said = said || compose.onAllNodesWithText("No matches").fetchSemanticsNodes().isNotEmpty()
            compose.onAllNodesWithContentDescription("Made-up Tide", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        // Nor for a moment after.
        runCatching {
            compose.waitUntil(1_000) {
                said = said || compose.onAllNodesWithText("No matches").fetchSemanticsNodes().isNotEmpty()
                said
            }
        }
        assertEquals("No matches shown", false, said)
    }

    @Test
    fun `on a phone whose songs are the KJB folder's, a library that can't be read says what Library says`() {
        show(emptyList(), object : UiGraph by folderPhone(LibraryState.Unreadable) {
            @Composable
            override fun LibraryUnavailable(state: LibraryState, modifier: Modifier) = Text(if (state == LibraryState.Unreadable) "Can't read your songs" else "Wrong state")
        })
        shown("Can't read your songs")
        shown("Search songs or artists")
    }

    /** A phone KJB hears no other music app on: its songs are [state]'s, and its ledger stays empty. */
    private fun folderPhone(state: LibraryState) = object : UiGraph by uiGraph {
        override val features = uiGraph.features.copy(otherPlayers = false)
        override val library = MutableStateFlow(state)
    }

    private fun show(songs: List<LedgerEntry>, graph: UiGraph = uiGraph) = compose.setContent {
        CompositionLocalProvider(LocalToasts provides remember { ToastState() }, LocalUiGraph provides graph) {
            LyrifyTheme { SongPickerScreen(LedgerState(entries = songs.associateBy { it.path }), onDismiss = { dismissed++ }) { picked += it } }
        }
    }

    /** The list is filtered off the main thread. */
    private fun shown(text: String) = compose.waitUntil("\"$text\" shows", 5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }

    private fun described(words: String): Int = compose.onAllNodesWithContentDescription(words).fetchSemanticsNodes().size
}

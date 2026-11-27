package app.lyrify.ui

import android.graphics.Insets
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneOffset

/**
 * The index strip as a phone with gesture navigation lays it out and touches reach it (fx1, the owner's "it broke the
 * whole app" on 4.2 r1): the strip sits past Back's edge, and only the rows and the list's header make room for it, so
 * the rest of the page (Built for you's tiles, cards, the hero) keeps the width it had before the strip. Taps on rows,
 * a fling of the list, a touch on the strip and a tap below the list each reach what they should. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class IndexStripLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stripWords get() = compose.activity.getString(R.string.index_strip)

    /** 12 made-up songs for each letter, A to Z. */
    private val songs = ('A'..'Z').flatMap { letter -> (1..12).map { made("$letter made-up song $it") } }

    @Test
    fun aLongSongPageKeepsItsTilesAndHeaderWholeAndItsStripWaitsForTheRows() {
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), queues = emptyList(), ledger = LedgerState())
        val state = LazyListState()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val index = remember { listIndex(songs, 0L, ZoneOffset.UTC) { IndexKey.Name(it.title) } }
                SongListFrame(ui, songs, QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }, state = state, index = index) { list ->
                    item(key = "tiles") { Box(Modifier.fillMaxWidth().height(120.dp).testTag(TILES)) }
                    item(key = "header") { ListHeader(songs.size, R.plurals.lib_noun_songs, list::shuffle, { list.play() }, sort = "Title") }
                    songRows(list)
                }
            }
        }
        compose.waitForIdle()
        // On 4.2 r1 every item of the list gave way to the strip and Back's edge: the tiles here were 58 dp narrower, and
        // the header dropped its words. They keep the width they have on a short list.
        assertEquals(412f, compose.onNodeWithTag(TILES).getBoundsInRoot().right.value, 1f)
        assertEquals(412f - 16f, compose.onAllNodesWithContentDescription("Title", substring = true).onFirst().getBoundsInRoot().right.value, 1f)
        // Over the tiles and the header the strip would cover them: it shows once the rows reach the list's top.
        compose.onNodeWithContentDescription(stripWords).assertDoesNotExist()
        compose.runOnIdle { runBlocking { state.scrollToItem(2) } }
        compose.waitForIdle()
        val strip = compose.onNodeWithContentDescription(stripWords).getBoundsInRoot()
        // Past Back's 32 dp edge, as item 146 has it.
        assertEquals(412f - 32f, strip.right.value, 1f)
        // The rows' "⋯" end before the strip, never under it.
        val more = compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.lib_more_for, "A made-up song 1")).onFirst().getBoundsInRoot()
        assertTrue("⋯ ends at ${more.right}, the strip starts at ${strip.left}", more.right <= strip.left)
    }

    @Test
    fun aLongListOfRowsTakesTapsNearItsEndFlingsAndJumpsAndWhatIsBelowItStillTakesTaps() {
        val names = songs.map { it.title }
        val state = LazyListState()
        val opened = mutableListOf<String>()
        var below = 0
        backEdges(32.dp)
        compose.setContent {
            Shell {
                Box(Modifier.fillMaxSize()) {
                    val index = remember { listIndex(names, 0L, ZoneOffset.UTC) { IndexKey.Name(it) } }
                    IndexedList(index, state, PaddingValues(bottom = BAR)) {
                        LazyColumn(Modifier.fillMaxSize(), state = state) {
                            item(key = "tiles") { Box(Modifier.fillMaxWidth().height(120.dp).testTag(TILES)) }
                            items(names, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}) { opened += name } }
                        }
                    }
                    // The dock's place, over the list's foot.
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(BAR).testTag(DOCK).clickable { below++ })
                }
            }
        }
        compose.waitForIdle()
        assertEquals(412f, compose.onNodeWithTag(TILES).getBoundsInRoot().right.value, 1f)
        compose.runOnIdle { runBlocking { state.scrollToItem(1) } }
        compose.waitForIdle()
        val strip = compose.onNodeWithContentDescription(stripWords).getBoundsInRoot()
        val chevronEnd = compose.onAllNodesWithContentDescription("A made-up song 2", substring = true).onFirst().getBoundsInRoot()
        assertTrue("the row ends at ${chevronEnd.right}, the strip starts at ${strip.left}", chevronEnd.right <= strip.left)

        // A tap in a row's middle, and one just before the strip, open it.
        compose.onAllNodesWithContentDescription("A made-up song 2", substring = true).onFirst().performClick()
        compose.onAllNodesWithContentDescription("A made-up song 3", substring = true).onFirst().performTouchInput { click(Offset(width - 4f, centerY)) }
        compose.runOnIdle { assertEquals(listOf("A made-up song 2", "A made-up song 3"), opened) }

        // A fling up the rows scrolls the list.
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.2f) }
        compose.runOnIdle { assertTrue("${state.firstVisibleItemIndex}", state.firstVisibleItemIndex > 0) }

        // A touch at the strip's foot jumps to Z (the list's end, so its first Z row shows, not at the top).
        compose.onNodeWithContentDescription(stripWords).performTouchInput {
            down(Offset(centerX, height - 2f))
            up()
        }
        compose.runOnIdle { assertTrue(state.layoutInfo.visibleItemsInfo.any { it.key == "Z made-up song 1" }) }

        // The dock over the list's foot, right under the strip too, still takes its taps.
        compose.onNodeWithTag(DOCK).performTouchInput { click(Offset(width - 45f * density, centerY)) }
        compose.runOnIdle { assertEquals(1, below) }
    }

    /** Back's gesture edges of a phone with gesture navigation, [edge] each side, drawn edge to edge as KJB is. */
    private fun backEdges(edge: Dp) = compose.runOnUiThread {
        compose.activity.enableEdgeToEdge()
        val decor = compose.activity.window.decorView
        val px = (edge.value * compose.activity.resources.displayMetrics.density).toInt()
        decor.setOnApplyWindowInsetsListener { view, insets ->
            view.onApplyWindowInsets(WindowInsets.Builder(insets).setInsets(WindowInsets.Type.systemGestures(), Insets.of(px, 0, px, 0)).build())
        }
        decor.requestApplyInsets()
    }

    /** The shell's locals a page needs: a navigator, lyrics and messages. */
    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val toasts = remember { ToastState() }
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics(), LocalToasts provides toasts, content = content)
    }

    private fun lyrics() = LyricsUi(
        ledger = LedgerState(),
        timing = PlainTiming.NO_AI,
        removal = RemovalState(leftOnDisk = { emptySet() }, remove = {}),
        connected = true,
        retrying = false,
        onRetryFailed = {},
        notWatching = false,
        onOpenNotificationAccess = {},
    )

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

    private companion object {
        const val TILES = "tiles"
        const val DOCK = "dock"
        val BAR = 96.dp
    }
}

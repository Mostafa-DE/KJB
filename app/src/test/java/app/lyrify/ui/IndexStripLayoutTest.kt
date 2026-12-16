package app.lyrify.ui

import android.content.ComponentName
import android.graphics.Insets
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleLog
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.HuddleStorage
import app.lyrify.huddle.KeptCard
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowState
import app.lyrify.huddle.PastFriend
import app.lyrify.huddle.Received
import app.lyrify.huddle.Sent
import app.lyrify.huddle.cardMatcher
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SortSongs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The index strip as a phone with gesture navigation lays it out and touches reach it (fx1 and fx2, the owner's 4.2 r1
 * and r2 screenshots): no row, tile or header leaves room for it, so every page keeps the width it has on a short list.
 * The strip floats over the list at the screen's edge, hidden at rest and out of the way of taps; it shows while a finger
 * moves the list (a drag and its fling) or is on the strip, never for a move of the app's own, hides a little after, and
 * keeps Back's swipe off the part a finger is near (fx11, the owner's r8 screenshot). It is a
 * panel between the bars and belongs to the rows: while any of a page's header shows it stays hidden (fx4, the owner's r3
 * screenshot). Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class IndexStripLayoutTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val stripWords get() = compose.activity.getString(R.string.index_strip)
    private val handleWords get() = compose.activity.getString(R.string.index_handle)

    /** 12 made-up songs for each letter, A to Z. */
    private val songs = ('A'..'Z').flatMap { letter -> (1..12).map { made("$letter made-up song $it") } }

    @Test
    fun aLongSongPageKeepsEveryItemFullWidthAndItsStripSitsAtTheScreensEdge() {
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        val state = LazyListState()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val index = remember { listIndex(songs) { IndexKey.Name(it.title) } }
                SongListFrame(ui, songs, QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }, state = state, index = index) { list ->
                    item(key = "tiles") { Box(Modifier.fillMaxWidth().height(120.dp).testTag(TILES)) }
                    item(key = "header") { ListHeader(songs.size, R.plurals.lib_noun_songs, list::shuffle, { list.play() }, sort = "Title") }
                    songRows(list)
                }
            }
        }
        compose.waitForIdle()
        // On 4.2 r1 every item gave way to the strip and Back's edge; the tiles and the header keep their width.
        assertEquals(412f, compose.onNodeWithTag(TILES).getBoundsInRoot().right.value, 1f)
        assertEquals(412f - 16f, compose.onAllNodesWithContentDescription("Title", substring = true).onFirst().getBoundsInRoot().right.value, 1f)
        compose.runOnIdle { runBlocking { state.scrollToItem(2) } }
        compose.waitForIdle()
        // On r2 the rows still ended 58 dp short for the strip; their "⋯" ends at the row's own 4 dp margin.
        val more = compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.lib_more_for, "A made-up song 1")).onFirst().getBoundsInRoot()
        assertEquals(412f - 4f, more.right.value, 1f)
        // Flush with the screen's edge, not a Back edge in from it.
        assertEquals(412f, compose.onNodeWithContentDescription(stripWords).getBoundsInRoot().right.value, 1f)
    }

    @Test
    fun theStripShowsOnlyWhileTheListMovesOrAFingerIsOnItAndTakesNoTouchWhileHidden() {
        val names = songs.map { it.title }
        val state = LazyListState()
        val opened = mutableListOf<String>()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val index = remember { listIndex(names) { IndexKey.Name(it) } }
                IndexedList(index, state, PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        items(names, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) { opened += name } }
                    }
                }
            }
        }
        compose.waitForIdle()
        // A row goes to its own 8 dp margin.
        assertEquals(412f - 8f, compose.onAllNodesWithContentDescription("A made-up song 2", substring = true).onFirst().getBoundsInRoot().right.value, 1f)

        // At rest: nothing drawn, no part of Back's edge taken, and a tap where the strip sits reaches the row under it (the
        // middle of the third row, clear of its rounded corners).
        val strip = compose.onNodeWithContentDescription(stripWords).getBoundsInRoot()
        assertEquals("ink at rest", 0, ink(strip))
        assertEquals(emptyList<Rect>(), exclusions())
        compose.onRoot().performTouchInput { click(Offset(strip.left.toPx() + 13.dp.toPx(), 160.dp.toPx())) }
        compose.runOnIdle {
            assertEquals(1, opened.size)
            assertEquals(0, state.firstVisibleItemIndex)
        }

        // While a finger drags the list the strip shows, and Back is kept off a band of at most Android's 200 dp, around
        // the stop the list is at (M, from the middle of the strip).
        compose.runOnIdle { runBlocking { state.scrollToItem(names.indexOf("M made-up song 1")) } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.7f))
            repeat(10) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue("ink while scrolling", ink(strip) > 40)
        val px = compose.activity.resources.displayMetrics.density
        exclusions().single().let {
            assertEquals(412f * px, it.right.toFloat(), px)
            assertTrue("$it", it.width() <= 27 * px && it.height() <= 200 * px + 1)
            val m = (strip.top.value + 8f + ((strip.bottom - strip.top).value - 16f) / 27 * 13.5f) * px
            assertEquals(m, it.exactCenterY(), 22 * px)
        }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals("ink after the list stops", 0, ink(strip))
        assertEquals(emptyList<Rect>(), exclusions())

        // A finger held on the strip keeps it, with Back kept off around the finger; let go, it stays a moment, then hides.
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.7f))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        // The 27 stops share the strip's height evenly: F is the 7th, U the 22nd.
        val per = ((strip.bottom - strip.top).value - 16f) / 27
        val fingerY = strip.top.value + 8f + per * 6.5f
        compose.onRoot().performTouchInput { down(Offset(strip.left.toPx() + 13.dp.toPx(), fingerY.dp.toPx())) }
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue("ink while held", ink(strip) > 40)
        // The strip took the touch: the list is at F, the stop under the finger.
        assertEquals("F made-up song 1", state.layoutInfo.visibleItemsInfo.first().key)
        exclusions().single().let { assertTrue("$it holds ${fingerY * px}", it.top <= fingerY * px && fingerY * px <= it.bottom) }
        compose.onRoot().performTouchInput { moveBy(Offset(0f, (per * 15).dp.toPx())) }
        compose.mainClock.advanceTimeBy(200)
        assertEquals("U made-up song 1", state.layoutInfo.visibleItemsInfo.first().key)
        exclusions().single().let { assertTrue("$it holds ${(fingerY + per * 15) * px}", it.top <= (fingerY + per * 15) * px && (fingerY + per * 15) * px <= it.bottom) }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(600)
        assertTrue("ink just after the finger is up", ink(strip) > 40)
        // Fading out (from 1.2 s after), it is still drawn: it still takes a touch and keeps Back off.
        compose.mainClock.advanceTimeBy(700)
        assertTrue("ink while fading", ink(strip) > 0)
        assertEquals(1, exclusions().size)
        val fading = opened.size
        compose.onRoot().performTouchInput {
            down(Offset(strip.left.toPx() + 13.dp.toPx(), (strip.top.value + 8f + per * 2.5f).dp.toPx()))
            up()
        }
        compose.mainClock.advanceTimeBy(100)
        assertEquals(fading, opened.size)
        assertEquals("B made-up song 1", state.layoutInfo.visibleItemsInfo.first().key)
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("ink a while after", 0, ink(strip))
        assertEquals(emptyList<Rect>(), exclusions())
        compose.mainClock.autoAdvance = true
        val before = opened.size
        compose.onRoot().performTouchInput { click(Offset(strip.left.toPx() + 13.dp.toPx(), 160.dp.toPx())) }
        compose.runOnIdle { assertEquals(before + 1, opened.size) }
    }

    @Test
    fun aSlideOnTheStripGoesOnWhileTheListsIndexIsWorkedOutAgain() {
        // Area council u4: Songs works its index out again on a ledger write or a play logged; that cancelled the finger's
        // slide and hid the bubble, as the handle's never was.
        val names = songs.map { it.title }
        val state = LazyListState()
        var index by mutableStateOf(listIndex(names) { IndexKey.Name(it) })
        backEdges(32.dp)
        compose.setContent {
            Shell {
                IndexedList(index, state, PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        items(names, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) {} }
                    }
                }
            }
        }
        compose.waitForIdle()
        val strip = compose.onNodeWithContentDescription(stripWords).getBoundsInRoot()
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.7f))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        val per = ((strip.bottom - strip.top).value - 16f) / 27
        val fingerY = strip.top.value + 8f + per * 6.5f
        compose.onRoot().performTouchInput { down(Offset(strip.left.toPx() + 13.dp.toPx(), fingerY.dp.toPx())) }
        compose.mainClock.advanceTimeBy(300)
        assertEquals("F made-up song 1", state.layoutInfo.visibleItemsInfo.first().key)
        // The same rows' index, worked out again while the finger is on the strip.
        index = listIndex(names) { IndexKey.Name(it) }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { moveBy(Offset(0f, (per * 15).dp.toPx())) }
        compose.mainClock.advanceTimeBy(200)
        assertEquals("U made-up song 1", state.layoutInfo.visibleItemsInfo.first().key)
        // Still held: the bubble names the stop under the finger.
        assertEquals("the bubble", 1, compose.onAllNodesWithText("U").fetchSemanticsNodes().size)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun theStripNeverShowsAtRestOrWhileTheAppMovesTheListAndTheMoreUnderItTakesTaps() {
        // The owner's r8: near the top of Songs the strip sat over the rows' "⋯", and a tap meant for one moved the list.
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        // Opened with the rows at the top, as a page coming back to its place is.
        val state = LazyListState(firstVisibleItemIndex = 2)
        lateinit var sheets: SongSheets
        lateinit var scope: CoroutineScope
        backEdges(32.dp)
        compose.setContent {
            scope = rememberCoroutineScope()
            Shell {
                val index = remember { listIndex(songs) { IndexKey.Name(it.title) } }
                SongListFrame(ui, songs, QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }, state = state, index = index) { list ->
                    sheets = list.sheets
                    item(key = "tiles") { Box(Modifier.fillMaxWidth().height(120.dp).testTag(TILES)) }
                    item(key = "header") { ListHeader(songs.size, R.plurals.lib_noun_songs, list::shuffle, { list.play() }, sort = "Title") }
                    songRows(list)
                }
            }
        }
        compose.waitForIdle()
        val strip = compose.onNodeWithContentDescription(stripWords).getBoundsInRoot()
        // Its last 4 dp, past the rows' own margin: drawn on only by the strip's panel.
        val edge = DpRect(strip.right - 4.dp, strip.top, strip.right, strip.bottom)
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals("ink on opening", 0, ink(edge))
        assertEquals(emptyList<Rect>(), exclusions())
        // A tap on the third row's "⋯", on its part nearest the edge, where the strip's panel sits once shown.
        val more = compose.onNodeWithContentDescription(compose.activity.getString(R.string.lib_more_for, "A made-up song 3")).getBoundsInRoot()
        compose.onRoot().performTouchInput { click(Offset(412.dp.toPx() - 8.dp.toPx(), ((more.top + more.bottom) / 2).toPx())) }
        compose.mainClock.advanceTimeBy(100)
        compose.runOnIdle {
            assertEquals(OpenSheet.Menu(songs[2].ref), sheets.open)
            assertEquals(2, state.firstVisibleItemIndex)
            sheets.close()
        }
        compose.mainClock.advanceTimeBy(500)

        // The app moving the list (back to the top, a new order, a page coming back) never shows it: only a finger does.
        val m = songs.indexOfFirst { it.title == "M made-up song 1" }
        compose.runOnIdle { scope.launch { state.animateScrollToItem(m + 2) } }
        val seen = (1..12).map {
            compose.mainClock.advanceTimeBy(50)
            ink(edge)
        }
        assertEquals("ink while the app moves the list", List(12) { 0 }, seen)
        assertEquals(m + 2, state.firstVisibleItemIndex)
        assertEquals(emptyList<Rect>(), exclusions())
        compose.mainClock.advanceTimeBy(200)
        assertEquals("ink after the app moved the list", 0, ink(edge))
        val there = compose.onNodeWithContentDescription(compose.activity.getString(R.string.lib_more_for, "M made-up song 3")).getBoundsInRoot()
        compose.onRoot().performTouchInput { click(Offset(412.dp.toPx() - 8.dp.toPx(), ((there.top + there.bottom) / 2).toPx())) }
        compose.mainClock.advanceTimeBy(100)
        compose.runOnIdle {
            assertEquals(OpenSheet.Menu(songs[m + 2].ref), sheets.open)
            assertEquals(m + 2, state.firstVisibleItemIndex)
            sheets.close()
        }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aFingerOnTheListShowsTheStripItHidesASecondAfterTheListStopsAndTheMoreThenTakesTaps() {
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        val state = LazyListState(firstVisibleItemIndex = 2)
        lateinit var sheets: SongSheets
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val index = remember { listIndex(songs) { IndexKey.Name(it.title) } }
                SongListFrame(ui, songs, QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }, state = state, index = index) { list ->
                    sheets = list.sheets
                    item(key = "tiles") { Box(Modifier.fillMaxWidth().height(120.dp).testTag(TILES)) }
                    item(key = "header") { ListHeader(songs.size, R.plurals.lib_noun_songs, list::shuffle, { list.play() }, sort = "Title") }
                    songRows(list)
                }
            }
        }
        compose.waitForIdle()
        val strip = compose.onNodeWithContentDescription(stripWords).getBoundsInRoot()
        // Its last 4 dp, past the rows' own margin: drawn on only by the strip's panel.
        val edge = DpRect(strip.right - 4.dp, strip.top, strip.right, strip.bottom)
        compose.mainClock.autoAdvance = false
        // A finger drags the list and holds still, so the list stops when the finger lifts, with no fling.
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(4) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(500)
        assertTrue("ink while the list is dragged", ink(edge) > 40)
        assertEquals(1, exclusions().size)
        // The panel fully drawn, to tell it from its fade.
        val full = pixels(edge)
        compose.onRoot().performTouchInput {
            advanceEventTime(300)
            up()
        }
        compose.mainClock.advanceTimeBy(200)

        // Shown, it takes no more than its panel: the part of a "⋯" left of it still opens the song's menu.
        val first = state.firstVisibleItemIndex
        val row = state.layoutInfo.visibleItemsInfo[2].index - 2
        val more = compose.onNodeWithContentDescription(compose.activity.getString(R.string.lib_more_for, songs[row].title)).getBoundsInRoot()
        assertTrue("$more under $strip", more.right > strip.left)
        compose.onRoot().performTouchInput { click(Offset(strip.left.toPx() - 6.dp.toPx(), ((more.top + more.bottom) / 2).toPx())) }
        compose.mainClock.advanceTimeBy(100)
        compose.runOnIdle {
            assertEquals(OpenSheet.Menu(songs[row].ref), sheets.open)
            assertEquals(first, state.firstVisibleItemIndex)
            sheets.close()
        }

        // A second after the list stopped it fades out; then it takes no touch and keeps no part of Back's edge, and the
        // "⋯" under where it was opens the song's menu.
        compose.mainClock.advanceTimeBy(900 - 300)
        assertTrue("fully drawn 0.9 s after the list stopped", full == pixels(edge))
        compose.mainClock.advanceTimeBy(100 + 280 + 40)
        assertEquals("ink a second after the list stopped and its fade", 0, ink(edge))
        assertEquals(emptyList<Rect>(), exclusions())
        compose.onRoot().performTouchInput { click(Offset(412.dp.toPx() - 8.dp.toPx(), ((more.top + more.bottom) / 2).toPx())) }
        compose.mainClock.advanceTimeBy(100)
        compose.runOnIdle {
            assertEquals(OpenSheet.Menu(songs[row].ref), sheets.open)
            assertEquals(first, state.firstVisibleItemIndex)
            sheets.close()
        }
        compose.mainClock.advanceTimeBy(500)

        // Shown again by a finger on the list, a slide on the strip still jumps letter by letter, and it stays 1.2 s
        // after the finger leaves it.
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        val per = ((strip.bottom - strip.top).value - 16f) / 27
        val fingerY = strip.top.value + 8f + per * 6.5f
        compose.onRoot().performTouchInput { down(Offset(strip.left.toPx() + 13.dp.toPx(), fingerY.dp.toPx())) }
        compose.mainClock.advanceTimeBy(300)
        assertEquals("song ${songs.first { it.title == "F made-up song 1" }.path}", state.layoutInfo.visibleItemsInfo.first().key)
        compose.onRoot().performTouchInput { moveBy(Offset(0f, (per * 15).dp.toPx())) }
        compose.mainClock.advanceTimeBy(200)
        assertEquals("song ${songs.first { it.title == "U made-up song 1" }.path}", state.layoutInfo.visibleItemsInfo.first().key)
        val held = pixels(edge)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_150)
        assertTrue("fully drawn 1.15 s after the finger left the strip", held == pixels(edge))
        compose.mainClock.advanceTimeBy(50 + 280 + 40)
        assertEquals("ink 1.2 s after the finger left the strip and its fade", 0, ink(edge))
        assertEquals(emptyList<Rect>(), exclusions())
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun theStripStaysHiddenWhileAnyOfTheHeaderShowsEvenWhileTheListMoves() {
        // The owner's r3: near the top of Songs, with the tiles and the header on screen, the strip faded in over them.
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        val state = LazyListState()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val index = remember { listIndex(songs) { IndexKey.Name(it.title) } }
                SongListFrame(ui, songs, QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }, state = state, index = index) { list ->
                    item(key = "tiles") { Box(Modifier.fillMaxWidth().height(120.dp).testTag(TILES)) }
                    item(key = "header") { ListHeader(songs.size, R.plurals.lib_noun_songs, list::shuffle, { list.play() }, sort = "Title") }
                    songRows(list)
                }
            }
        }
        compose.waitForIdle()
        val strip = compose.onNodeWithContentDescription(stripWords).getBoundsInRoot()
        compose.mainClock.autoAdvance = false
        // A finger drags the list 60 dp and stays down: the tiles and the header are still on screen, so no strip, and Back
        // keeps the whole edge.
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(4) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals(0, state.firstVisibleItemIndex)
        assertTrue(state.firstVisibleItemScrollOffset > 0)
        val overHeader = pixels(strip)
        assertEquals(emptyList<Rect>(), exclusions())
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals("pixels the strip changed over the header", 0, overHeader.zip(pixels(strip)).count { it.first != it.second })

        // The header gone, the rows at the top: a drag shows it.
        compose.runOnIdle { runBlocking { state.scrollToItem(2) } }
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(4) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(3_000)
        val overRows = pixels(strip)
        assertEquals(1, exclusions().size)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(5_000)
        assertTrue("pixels the strip changed over the rows", overRows.zip(pixels(strip)).count { it.first != it.second } > 40)

        // Dragged back down until the header shows again: hidden again while the finger is still moving the list.
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.3f))
            repeat(8) { moveBy(Offset(0f, 20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue("${state.firstVisibleItemIndex}", state.firstVisibleItemIndex < 2)
        val backOverHeader = pixels(strip)
        assertEquals(emptyList<Rect>(), exclusions())
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(5_000)
        assertEquals("pixels the strip changed over the header again", 0, backOverHeader.zip(pixels(strip)).count { it.first != it.second })
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun theStripIsAPanelAtTheScreensEdgeFromTheListsTopToAboveTheBars() {
        val names = songs.map { it.title }
        val state = LazyListState()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val index = remember { listIndex(names) { IndexKey.Name(it) } }
                // 100 dp of top bar and tabs, 150 dp of Now bar and dock.
                IndexedList(index, state, PaddingValues(top = 100.dp, bottom = 150.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(top = 100.dp, bottom = 150.dp)) {
                        items(names, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) {} }
                    }
                }
            }
        }
        compose.waitForIdle()
        val root = compose.onRoot().getBoundsInRoot()
        val strip = compose.onNodeWithContentDescription(stripWords).getBoundsInRoot()
        // Its whole height between the bars, a little in from each, never under them; flush with the screen's edge.
        assertEquals(100f + 8f, strip.top.value, 1f)
        assertEquals(root.bottom.value - 150f - 8f, strip.bottom.value, 1f)
        assertEquals(root.right.value, strip.right.value, 1f)

        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(4) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(3_000)
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        fun at(x: Float, y: Float) = image.getPixel((x * px).toInt(), (y * px).toInt())
        // A panel, not loose letters: its fill runs from its inner side to the screen's edge, down its whole height, and
        // differs from the list beside it.
        val panel = at(strip.right.value - 1f, (strip.top.value + strip.bottom.value) / 2)
        assertTrue("the panel's fill is the list's", panel != at(330f, (strip.top.value + strip.bottom.value) / 2))
        listOf(0.1f, 0.35f, 0.62f, 0.9f).forEach { f ->
            val y = strip.top.value + (strip.bottom - strip.top).value * f
            assertEquals("edge at $f", panel, at(strip.right.value - 1f, y))
            assertEquals("inner side at $f", panel, at(strip.left.value + 1f, y))
        }
        // Rounded on its inner side only: square at the screen's edge.
        assertEquals("edge corner", panel, at(strip.right.value - 1f, strip.top.value + 1f))
        assertTrue("inner corner", panel != at(strip.left.value + 1f, strip.top.value + 1f))
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun theHandleIsAThumbOnThePanelAndOnlyItsDragShowsABubbleSayingWhereTheListIs() {
        // The owner's second r3 shot: loose orange words beside a row's "..." made no sense (fx4).
        val names = songs.map { it.title }
        val state = LazyListState()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                // A list in its own order (a playlist's, or by plays): the handle.
                val index = remember { listIndex(names) { null } }
                IndexedList(index, state, PaddingValues(top = 100.dp, bottom = 150.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(top = 100.dp, bottom = 150.dp)) {
                        items(names, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) {} }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(4) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(1_000)
        val root = compose.onRoot().getBoundsInRoot()
        val thumb = compose.onNodeWithContentDescription(handleWords).getBoundsInRoot()
        // A thumb a finger can take, 48 dp or more each way, at the screen's edge and between the bars.
        assertTrue("$thumb", (thumb.right - thumb.left).value >= 48f && (thumb.bottom - thumb.top).value >= 48f)
        assertEquals(root.right.value, thumb.right.value, 1f)
        assertTrue("$thumb", thumb.top.value >= 107f && thumb.bottom.value <= root.bottom.value - 157f)
        // Drawn as the strip's panel: a 26 dp pill at the edge, square there, rounded on its inner side.
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        fun at(x: Float, y: Float) = image.getPixel((x * px).toInt(), (y * px).toInt())
        val middle = (thumb.top.value + thumb.bottom.value) / 2
        val panel = at(root.right.value - 1f, middle)
        assertTrue("the thumb's fill is the list's", panel != at(330f, middle))
        assertEquals("the thumb's inner side", panel, at(root.right.value - 24f, middle))
        assertTrue("the thumb's inner corner", panel != at(root.right.value - 25f, middle - 27f))
        // No words while the list only scrolls.
        assertEquals(0, compose.onAllNodesWithText("of 312", substring = true).fetchSemanticsNodes().size)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        // A finger on the thumb: one bubble, its words in full.
        compose.onNodeWithContentDescription(handleWords).performTouchInput {
            down(center)
            moveBy(Offset(0f, 150.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("${state.firstVisibleItemIndex + 1} of 312").assertExists()
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aListByDateAddedHasTheThumbAndItsBubbleSaysTheMonthAndYear() {
        // On r3 its strip said "New" and "'26".
        val names = songs.map { it.title }
        val nov = LocalDateTime.of(2026, 11, 15, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val mar = LocalDateTime.of(2025, 3, 15, 12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val state = LazyListState()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val index = remember { listIndex(names) { IndexKey.Added(if (names.indexOf(it) < 156) nov else mar) } }
                IndexedList(index, state, PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        items(names, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) {} }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithContentDescription(handleWords).performTouchInput {
            down(center)
            moveBy(Offset(0f, 2.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Nov 2026").assertExists()
        compose.onRoot().performTouchInput { moveBy(Offset(0f, 2_000.dp.toPx())) }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Mar 2025").assertExists()
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun theHandleKeepsOffAPagesHeaderToo() {
        val names = songs.map { it.title }
        val state = LazyListState()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val index = remember { listIndex(names) { null } }
                IndexedList(index, state, PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        item(key = "hero") { Box(Modifier.fillMaxWidth().height(300.dp)) }
                        items(names, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) {} }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        // The hero still on screen while the list moves: no handle, Back keeps the edge.
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(4) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0, state.firstVisibleItemIndex)
        assertEquals(emptyList<Rect>(), exclusions())
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(5_000)
        // Past it, the handle shows as before.
        compose.runOnIdle { runBlocking { state.scrollToItem(1) } }
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(4) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, exclusions().size)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun theHandleKeepsBackOffItselfAndTakesADragUntilItHasFadedOut() {
        val names = songs.map { it.title }
        val state = LazyListState()
        backEdges(32.dp)
        compose.setContent {
            Shell {
                // A list in its own order: no letters, so the handle.
                val index = remember { listIndex(names) { null } }
                IndexedList(index, state, PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        items(names, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) {} }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(emptyList<Rect>(), exclusions())
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.7f))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        val px = compose.activity.resources.displayMetrics.density
        exclusions().single().let { assertTrue("$it", it.height() <= 68 * px + 1 && it.right.toFloat() == 412f * px) }
        // 1.5 s after the list stops it starts to fade: still drawn, it keeps Back off and takes a drag.
        compose.mainClock.advanceTimeBy(1_300)
        assertEquals(1, exclusions().size)
        val first = state.firstVisibleItemIndex
        compose.onNodeWithContentDescription(handleWords).performTouchInput {
            down(center)
            moveBy(Offset(0f, 120.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(100)
        assertTrue("${state.firstVisibleItemIndex} after $first", state.firstVisibleItemIndex > first + 20)
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals(emptyList<Rect>(), exclusions())
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun aSongRowsLengthEndsTheArtistsLineWholeAndTheArtistGivesWayFirstSoANoteFitsToo() {
        // Four rows alike but for one thing each: a long artist and a note, a short artist, no length, no note.
        val long = "Made-up artist whose name runs on well past the row"
        val rows = listOf(
            made("Kit 1").copy(artist = long),
            made("Kit 2"),
            made("Kit 3").copy(artist = long, durationMs = 0),
            made("Kit 4").copy(artist = long),
        )
        val ui = LibraryUi(LibraryState.Ready(Library.of(rows, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        compose.setContent {
            Shell {
                Column(Modifier.width(300.dp)) {
                    rows.forEachIndexed { at, song -> SongRow(song, ui, selecting = false, selected = false, onTap = {}, onLongPress = null, onMore = {}, note = "3 days ago".takeIf { at < 3 }) }
                }
            }
        }
        compose.waitForIdle()
        // The artist's line of row [at] (under the middle of the row), from [from] to [to] before the end of its words.
        fun line(at: Int, from: Dp, to: Dp): List<Int> {
            val row = compose.onNodeWithContentDescription("Kit ${at + 1}, ", substring = true).getBoundsInRoot()
            return pixels(DpRect(row.right - 8.dp - from, (row.top + row.bottom) / 2 + 2.dp, row.right - 8.dp - to, row.bottom - 8.dp))
        }
        val end = (0..3).map { line(it, 16.dp, 0.dp) }
        assertTrue("the length drawn at the line's end", end[0].toSet().size > 1)
        assertEquals("the length whole after a long artist", end[1], end[0])
        assertNotEquals("the length, not the note's end", end[2], end[0])
        assertNotEquals("the note before the length, not more of the artist", line(3, 90.dp, 34.dp), line(0, 90.dp, 34.dp))
    }

    @Test
    fun aNavRowWithALengthShowsItAtItsLinesEndAndSaysItInWords() {
        compose.setContent {
            Shell {
                Column(Modifier.width(300.dp)) {
                    NavRow("Made-up play", "Made-up artist", lengthMs = 307_000, lead = {}) {}
                    NavRow("Made-up folder", "Made-up artist", lead = {}) {}
                    NavRow("Made-up count", "", lengthMs = 307_000, lead = {}) {}
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Made-up play, Made-up artist, 5 minutes 7 seconds").assertExists()
        compose.onNodeWithContentDescription("Made-up folder, Made-up artist").assertExists()
        // An empty line (a count still read) is not said.
        compose.onNodeWithContentDescription("Made-up count, 5 minutes 7 seconds").assertExists()
        // The end of the line, before the chevron: the length there, nothing on a row without one.
        fun end(title: String): Set<Int> {
            val row = compose.onNodeWithContentDescription("$title, ", substring = true).getBoundsInRoot()
            return pixels(DpRect(row.right - 58.dp, (row.top + row.bottom) / 2 + 2.dp, row.right - 42.dp, row.bottom - 8.dp)).toSet()
        }
        assertTrue(end("Made-up play").size > 1)
        assertEquals(1, end("Made-up folder").size)
    }

    @Test
    fun youAndAFriendHasTheDateThumbAndADragOnItSaysAndLandsOnEachMonth() {
        // 60 cards, one a month back from Nov 2026, yours and theirs in turn: a list by date, so the thumb and not the strip.
        history(cards = (1..60).map { card(it, juniper.id, sent = it % 2 == 1) })
        backEdges(32.dp)
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddleThread(juniper.id)) } }
        awaitRow("Made-up note 001")
        assertEquals("the thumb", 1, compose.onAllNodesWithContentDescription(handleWords).fetchSemanticsNodes().size)
        assertEquals("no strip", 0, compose.onAllNodesWithContentDescription(stripWords).fetchSemanticsNodes().size)

        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithContentDescription(handleWords).performTouchInput {
            down(center)
            moveBy(Offset(0f, 2.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Nov 2026").assertExists()
        // Down to the end: the oldest card shows, and the bubble says the month of the card at the top.
        compose.onRoot().performTouchInput { moveBy(Offset(0f, 2_000.dp.toPx())) }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Made-up note 060", substring = true).assertExists()
        assertSaysTheTopRow("Made-up note", 1f) { cardMonth(it) }
        compose.onNodeWithText(compose.onNodeWithContentDescription(handleWords).fetchSemanticsNode().config[SemanticsProperties.StateDescription]).assertExists()
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true

        // TalkBack's slider lands where it says too, anywhere on the way.
        listOf(0.5f, 0.2f, 0.8f, 0f).forEach { at ->
            jump(at)
            assertSaysTheTopRow("Made-up note", at) { cardMonth(it) }
        }
        compose.onNodeWithText("Made-up note 001", substring = true).assertExists()
    }

    @Test
    fun sentToYouPicksTellTalkBackOnlySelectedAndADragOnTheChipHiddenWhilePickingStillScrolls() {
        history(cards = (1..30).map { card(it, juniper.id) })
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddleCards) } }
        awaitRow("Made-up note 001")
        val activity = compose.activity
        val words = activity.getString(R.string.huddle_cards_from, activity.getString(R.string.camp_everyone))
        // The header measures a chip of its own too, never placed.
        val chip = compose.onAllNodesWithContentDescription(words).fetchSemanticsNodes().single { it.layoutInfo.isPlaced }.boundsInRoot.center
        fun row(n: Int) = compose.onNode(hasText("Made-up note %03d".format(n), substring = true) and hasClickAction())
        assertNull("not picking: a button, no selected", row(1).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected))
        val select = hasContentDescription(activity.getString(R.string.huddle_select_cards)) and isEnabled()
        compose.waitUntil(10_000) { compose.onAllNodes(select).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(select).performClick()
        row(1).performClick()
        compose.waitForIdle()
        listOf(1 to true, 2 to false).forEach { (n, picked) ->
            val config = row(n).fetchSemanticsNode().config
            assertEquals("card $n", picked, config.getOrNull(SemanticsProperties.Selected))
            assertNull("card $n says selected alone", config.getOrNull(SemanticsProperties.StateDescription))
        }
        compose.onNodeWithContentDescription(words).assertDoesNotExist()
        val top = row(1).getBoundsInRoot().top
        compose.onRoot().performTouchInput { swipe(chip, chip - Offset(0f, 600f)) }
        compose.waitForIdle()
        assertTrue("the list scrolled under the hidden chip", compose.onAllNodes(hasText("Made-up note 001", substring = true) and hasClickAction()).fetchSemanticsNodes().isEmpty() || row(1).getBoundsInRoot().top < top)
    }

    @Test
    fun sentToYouSaysALaterPageItCouldNotReadWhereTheListStopsAndItsRetryKeepsTheListWhereItWas() {
        // The first page of 60 reads and the next fails (P-43): Couldn't read and Retry where the list stops too, the header
        // far above.
        history(cards = (1..70).map { card(it, juniper.id) })
        val huddle = HuddleGraph.huddle(compose.activity)
        val field = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }
        val log = field.get(huddle) as HuddleLog
        field.set(huddle, object : HuddleLog by log {
            override suspend fun received(from: Int, limit: Int): List<Received>? = if (from > 0) null else log.received(from, limit)
        })
        try {
            compose.setContent { Shell { HuddleHistoryPage(Page.HuddleCards) } }
            awaitRow("Made-up note 001")
            val notRead = compose.activity.getString(R.string.huddle_cards_not_read)
            compose.waitUntil(5_000) {
                jump(1f)
                compose.onRoot().performTouchInput { swipeUp() }
                compose.waitForIdle()
                compose.onAllNodesWithText(notRead, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            val last = compose.onNodeWithText("Made-up note 060", substring = true).getBoundsInRoot()
            assertTrue(compose.onNodeWithText(notRead, substring = true).getBoundsInRoot().top >= last.bottom)
            // The row is not a card: TalkBack's jump lands a card at the top, and the thumb says that card's month.
            jump(0.5f)
            assertSaysTheTopRow("Made-up note", 0.5f, exact = true) { cardMonth(it) }
            jump(1f)
            compose.onRoot().performTouchInput { swipeUp() }
            compose.waitForIdle()
            field.set(huddle, log)
            // A tap once the thumb has faded, as it takes the touches at the screen's edge while it shows.
            compose.mainClock.advanceTimeBy(2_000)
            val top = rowsShown("Made-up note").first()
            compose.onNodeWithText(compose.activity.getString(R.string.retry_failed)).performClick()
            // Read again as many as were read: the rows stay and so does the place (the end's words go, so it may move by a row).
            compose.waitUntil(5_000) { compose.onAllNodesWithText(notRead, substring = true).fetchSemanticsNodes().isEmpty() && compose.onAllNodes(hasText("Made-up note", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            assertTrue("$top after the retry: ${rowsShown("Made-up note")}", top in rowsShown("Made-up note"))
            compose.waitUntil(5_000) {
                compose.onRoot().performTouchInput { swipeUp() }
                compose.waitForIdle()
                compose.onAllNodesWithText("Made-up note 070", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            field.set(huddle, log)
        }
    }

    @Test
    fun sentToYouHasTheDateThumbOverTheCardsItShowsAndItsWordsFollowTheTopCard() {
        // Two friends' cards, one a month back each, and six of someone who is no friend any more, which the page leaves out.
        val cards = (1..60).map { card(it, if (it % 2 == 0) juniper.id else rook.id) }
        history(cards = cards + (55..60).map { Received("az1-gone-$it", "az1-gone", monthAt(it) + 1_000, Card(CardKind.SONG, listOf(made), note = "Gone made-up note $it")) })
        backEdges(32.dp)
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddleCards) } }
        awaitRow("Made-up note 001")
        assertEquals("the thumb", 1, compose.onAllNodesWithContentDescription(handleWords).fetchSemanticsNodes().size)
        assertEquals("no strip", 0, compose.onAllNodesWithContentDescription(stripWords).fetchSemanticsNodes().size)
        listOf(0.5f, 0.3f, 0.9f, 1f).forEach { at ->
            jump(at)
            assertSaysTheTopRow("Made-up note", at) { cardMonth(it) }
        }
        // The page reads 60 cards at a time, the six left out among them: the thumb reaches the cards read so far, and near
        // their end the next page is read; a flick goes on to the oldest.
        compose.waitUntil(5_000) {
            jump(1f)
            compose.onRoot().performTouchInput { swipeUp() }
            compose.waitForIdle()
            compose.onAllNodesWithText("Made-up note 060", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertSaysTheTopRow("Made-up note", 1f) { cardMonth(it) }
    }

    @Test
    fun sentToYousThumbSaysTheTopCardsMonthWhileTheIndexOfItsNextPageIsWorkedOut() {
        // As CI run 49622384097 had it: 57 cards of the first page shown, then 60.
        val cards = (1..60).map { card(it, if (it % 2 == 0) juniper.id else rook.id) }
        history(cards = cards + (55..60).map { Received("az1-gone-$it", "az1-gone", monthAt(it) + 1_000, Card(CardKind.SONG, listOf(made), note = "Gone made-up note $it")) })
        val huddle = HuddleGraph.huddle(compose.activity)
        val field = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }
        val log = field.get(huddle) as HuddleLog
        val held = CountDownLatch(1)
        val parked = CountDownLatch(1)
        // The pages and the index are worked out on Dispatchers.Default: every thread of it is taken while the next page is
        // put after the first, so the page lands and its index waits.
        val threads = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val others = CountDownLatch(threads - 1)
        val all = CountDownLatch(threads)
        field.set(huddle, object : HuddleLog by log {
            override suspend fun received(from: Int, limit: Int): List<Received>? {
                val page = log.received(from, limit)
                if (from == 0 || page == null) return page
                return object : AbstractList<Received>() {
                    override val size = page.size

                    override fun get(index: Int): Received {
                        if (index == 0 && all.count == threads.toLong()) {
                            repeat(threads) {
                                CoroutineScope(Dispatchers.Default).launch {
                                    others.countDown()
                                    all.countDown()
                                    held.await()
                                }
                            }
                            others.await(5, TimeUnit.SECONDS)
                            parked.await(5, TimeUnit.SECONDS)
                        }
                        return page[index]
                    }
                }
            }
        })
        try {
            compose.setContent { Shell { HuddleHistoryPage(Page.HuddleCards) } }
            awaitRow("Made-up note 001")
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(handleWords).fetchSemanticsNodes().isNotEmpty() }
            jump(0.5f)
            compose.waitUntil(10_000) { others.count == 0L }
            // The main thread stops here, so the page cannot reach the list, until every thread of Default is held: its index
            // waits until they are let go.
            parked.countDown()
            assertTrue("Default held", all.await(10, TimeUnit.SECONDS))
            compose.waitForIdle()
            assertSaysTheTopRow("Made-up note", 0.5f, exact = true) { cardMonth(it) }
            // The page is in, its index still waiting.
            jump(1f)
            compose.onRoot().performTouchInput { swipeUp() }
            compose.waitForIdle()
            compose.onNodeWithText("Made-up note 060", substring = true).assertExists()
        } finally {
            held.countDown()
            field.set(huddle, log)
        }
    }

    @Test
    fun theThumbSaysTheTopRowsMonthWhileTheIndexOfRowsJustAddedIsWorkedOut() {
        // CI run 49622384097: a page read made the list longer before its index was, and the thumb said a newer card's month.
        val state = LazyListState()
        var cards by mutableStateOf((1..120).toList())
        val held = CountDownLatch(1)
        backEdges(32.dp)
        compose.setContent {
            Shell {
                val shown = cards
                // A heading over every tenth card, as the plays' days have theirs.
                val index = rememberListIndex(shown, headed = { shown[it] % 10 == 5 }, rowKey = { it }) {
                    if (shown.size > 120) held.await()
                    IndexKey.Added(monthAt(it))
                }
                IndexedList(index, state, PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        shown.forEach { n ->
                            if (n % 10 == 5) item(key = "heading $n") { Box(Modifier.fillMaxWidth().height(40.dp)) }
                            item(key = n) { NavRow("Made-up note %03d".format(n), "Made-up artist", lead = {}, trailing = null) {} }
                        }
                    }
                }
            }
        }
        try {
            awaitRow("Made-up note 001")
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(handleWords).fetchSemanticsNodes().isNotEmpty() }
            jump(0.45f)
            assertSaysTheTopRow("Made-up note", 0.45f) { cardMonth(it) }
            // A finger moving the list, so the thumb shows.
            compose.mainClock.autoAdvance = false
            compose.onRoot().performTouchInput {
                down(Offset(width * 0.4f, height * 0.6f))
                moveBy(Offset(0f, -40.dp.toPx()))
            }
            compose.mainClock.advanceTimeBy(300)
            assertEquals("the thumb shows", 1, exclusions().size)
            assertSaysTheTopRow("Made-up note", 0.45f) { cardMonth(it) }
            fun says() = compose.onNodeWithContentDescription(handleWords).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
            val said = says()
            // A card just in, at the top; then a page read, at the end.
            listOf(0..120, 1..180).forEach { now ->
                cards = now.toList()
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(1_000)
                assertEquals(now.count() + now.count { it % 10 == 5 }, state.layoutInfo.totalItemsCount)
                assertEquals("the same rows on the screen", said, says())
                assertEquals("the thumb still shows", 1, exclusions().size)
            }
            compose.onRoot().performTouchInput { up() }
        } finally {
            held.countDown()
            compose.mainClock.autoAdvance = true
        }
        // Its index in, the thumb reaches the new cards and says theirs.
        jump(1f)
        compose.waitUntil(5_000) { runCatching { assertSaysTheTopRow("Made-up note", 1f) { cardMonth(it) } }.isSuccess }
        assertTrue(rowsShown("Made-up note").first() > "Made-up note 160")
    }

    @Test
    fun theStripSaysTheTopRowsLetterAndJumpsToALettersFirstRowWhileTheIndexOfRowsJustAddedIsWorkedOut() {
        val state = LazyListState()
        var names by mutableStateOf(songs.map { it.title }.filter { it < "N" })
        val held = CountDownLatch(1)
        compose.setContent {
            Shell {
                val shown = names
                val index = rememberListIndex(shown, rowKey = { it }) {
                    if (shown.size == songs.size) held.await()
                    IndexKey.Name(it)
                }
                IndexedList(index, state, PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        items(shown, key = { it }) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) {} }
                    }
                }
            }
        }
        try {
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(stripWords).fetchSemanticsNodes().isNotEmpty() }
            names = songs.map { it.title }
            compose.waitForIdle()
            assertEquals(songs.size, state.layoutInfo.totalItemsCount)
            // "#" is the first stop, so F is the seventh.
            compose.onNodeWithContentDescription(stripWords).performSemanticsAction(SemanticsActions.SetProgress) { it(6f) }
            compose.waitForIdle()
            assertEquals("F made-up song 1", state.layoutInfo.visibleItemsInfo.first().key)
            assertEquals("F", compose.onNodeWithContentDescription(stripWords).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
            // Among the rows just added, the last letter it knows, as the thumb keeps its month.
            compose.runOnIdle { runBlocking { state.scrollToItem(200) } }
            compose.waitForIdle()
            assertEquals("M", compose.onNodeWithContentDescription(stripWords).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        } finally {
            held.countDown()
        }
    }

    @Test
    fun theStripJumpsToALetterWhileTheIndexOfASongAddedAboveCopiesOfTheLastOneIsWorkedOut() {
        // A playlist may hold a song twice: the old last row's place still has that song, though B came in above it.
        val state = LazyListState()
        val copies = List(40) { "M made-up song" }
        val before = List(100) { "A made-up song $it" } + copies
        var names by mutableStateOf(before)
        val held = CountDownLatch(1)
        compose.setContent {
            Shell {
                val shown = names
                val index = rememberListIndex(shown, rowKey = { it }) {
                    if (shown.size > before.size) held.await()
                    IndexKey.Name(it)
                }
                IndexedList(index, state, PaddingValues(0.dp)) {
                    LazyColumn(Modifier.fillMaxSize(), state = state) {
                        items(shown) { name -> NavRow(name, "Made-up artist", lead = {}, trailing = null) {} }
                    }
                }
            }
        }
        try {
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(stripWords).fetchSemanticsNodes().isNotEmpty() }
            names = before.take(100) + "B made-up song" + copies
            compose.waitForIdle()
            assertEquals(141, state.layoutInfo.totalItemsCount)
            // "#" is the first stop, so M is the fourteenth.
            compose.onNodeWithContentDescription(stripWords).performSemanticsAction(SemanticsActions.SetProgress) { it(13f) }
            compose.waitForIdle()
            assertEquals("M made-up song", names[state.firstVisibleItemIndex])
        } finally {
            held.countDown()
        }
    }

    @Test
    fun theStripJumpsToALetterWhileTheIndexOfSongsAddedAfterTheLastIsWorkedOutAndAnOldSongsLengthIsFilledIn() {
        // Council r2 (Grok): a scan fills in a song's length as it adds songs after the last one. Rows compared by value
        // counted every song added as above the list, and M went to the end.
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        var shown by mutableStateOf(songs.filter { it.title < "N" }.map { if (it.title == "C made-up song 3") it.copy(durationMs = 0) else it })
        val state = LazyListState()
        compose.setContent {
            Shell {
                val now = shown
                SongListFrame(ui, now, QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }, state = state, index = rememberSongIndex(now, SortSongs.TITLE, ui.settings.library)) { list -> songRows(list) }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(stripWords).fetchSemanticsNodes().isNotEmpty() }
        // Every thread of Dispatchers.Default held before the list grows, so its new index waits until they are let go.
        val threads = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val all = CountDownLatch(threads)
        val held = CountDownLatch(1)
        repeat(threads) {
            CoroutineScope(Dispatchers.Default).launch {
                all.countDown()
                held.await()
            }
        }
        fun tap(stop: Int) {
            compose.onNodeWithContentDescription(stripWords).performSemanticsAction(SemanticsActions.SetProgress) { it(stop.toFloat()) }
            compose.waitForIdle()
        }
        try {
            assertTrue("Default held", all.await(5, TimeUnit.SECONDS))
            shown = songs
            compose.waitForIdle()
            assertEquals(songs.size, state.layoutInfo.totalItemsCount)
            // "#" is the first stop, so M is the fourteenth.
            tap(13)
            assertEquals(songRowKeys(listOf(made("M made-up song 1"))), listOf(state.layoutInfo.visibleItemsInfo.first().key))
        } finally {
            held.countDown()
        }
        // Its index in, the strip reaches the songs just added.
        compose.waitUntil(5_000) {
            tap(20)
            state.layoutInfo.visibleItemsInfo.first().key == songRowKeys(listOf(made("T made-up song 1"))).single()
        }
        tap(13)
        assertEquals(songRowKeys(listOf(made("M made-up song 1"))), listOf(state.layoutInfo.visibleItemsInfo.first().key))
    }

    @Test
    fun whatAFriendPlayedHasTheDateThumbFromTheTopAndItsWordsFollowTheTopPlay() {
        // A play every 6 days for a year, each under its day's heading.
        val now = System.currentTimeMillis()
        history(plays = (1..60).map { FriendPlay(juniper.id, now - it * 6 * DAY_MS, CardSong("Made-up play %03d".format(it), "Made-up artist", null, 200_000)) })
        backEdges(32.dp)
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddlePlays(juniper.id)) } }
        awaitRow("Made-up play 001")
        assertEquals("the thumb", 1, compose.onAllNodesWithContentDescription(handleWords).fetchSemanticsNodes().size)
        assertEquals("no strip", 0, compose.onAllNodesWithContentDescription(stripWords).fetchSemanticsNodes().size)
        // Its rows start at the top, under their headings: a finger on the list there shows it.
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            repeat(4) { moveBy(Offset(0f, -20.dp.toPx())) }
        }
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(1, exclusions().size)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(5_000)
        compose.mainClock.autoAdvance = true
        listOf(0.5f, 0.25f, 0.75f, 1f).forEach { at ->
            jump(at)
            assertSaysTheTopRow("Made-up play", at) { YearMonth.from(Instant.ofEpochMilli(now - it * 6 * DAY_MS).atZone(ZoneId.systemDefault())).format(MONTH) }
        }
    }

    @Test
    fun aDragOnTheThumbGoesOnWhileThePageReadsItsNextPlays() {
        // 150 plays, two pages: a drag far enough down reads the next page while the finger is still on the thumb.
        val now = System.currentTimeMillis()
        history(plays = (1..150).map { FriendPlay(juniper.id, now - it * 2 * DAY_MS, CardSong("Made-up play %03d".format(it), "Made-up artist", null, 200_000)) })
        backEdges(32.dp)
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddlePlays(juniper.id)) } }
        awaitRow("Made-up play 001")
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            moveBy(Offset(0f, -40.dp.toPx()))
            advanceEventTime(300)
            up()
        }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithContentDescription(handleWords).performTouchInput {
            down(center)
            moveBy(Offset(0f, 300.dp.toPx()))
        }
        // The next page is read meanwhile, off the main thread: with the same row at the top, the list is longer, so the
        // thumb is less far along its way.
        val before = thumbAt()
        repeat(20) {
            if (thumbAt() > before * 0.7f) {
                compose.mainClock.advanceTimeBy(200)
                Thread.sleep(100)
            }
        }
        assertTrue("the thumb at ${thumbAt()}, before the next page at $before", thumbAt() < before * 0.7f)
        compose.onRoot().performTouchInput { moveBy(Offset(0f, 10.dp.toPx())) }
        compose.mainClock.advanceTimeBy(300)
        // Still held through it: the bubble says where the list is.
        val says = compose.onNodeWithContentDescription(handleWords).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        assertEquals("the bubble", 1, compose.onAllNodesWithText(says).fetchSemanticsNodes().size)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
    }

    /** How far along its way the thumb is, 0 to 1, as TalkBack has it. */
    private fun thumbAt(): Float = compose.onNodeWithContentDescription(handleWords).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    @Test
    fun aShortHistoryHasNoThumb() {
        history(cards = (1..5).map { card(it, juniper.id, sent = it % 2 == 1) })
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddleThread(juniper.id)) } }
        awaitRow("Made-up note 005")
        assertEquals(0, compose.onAllNodesWithContentDescription(handleWords).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription(stripWords).fetchSemanticsNodes().size)
    }

    @Test
    fun yourCardsAtTheEdgeOpenFromWhereTheThumbSitsOnceItHasFadedOut() {
        // Yours sit at the end, under the thumb's lane: a tap there opens the card once it is gone.
        history(cards = (1..60).map { card(it, juniper.id, sent = true) })
        backEdges(32.dp)
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddleThread(juniper.id)) } }
        awaitRow("Made-up note 001")
        assertEquals(emptyList<Rect>(), exclusions())
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        val thumb = compose.onNodeWithContentDescription(handleWords).getBoundsInRoot()
        assertEquals(1, exclusions().size)
        // 1.5 s after the list stops it fades, then takes no touch and keeps no part of Back's edge.
        compose.mainClock.advanceTimeBy(1_500 + 280 + 200)
        compose.mainClock.autoAdvance = true
        assertEquals(emptyList<Rect>(), exclusions())
        val card = compose.onNodeWithText("Made-up note 001", substring = true).getBoundsInRoot()
        assertTrue("$card under $thumb", card.right > thumb.left && card.top < thumb.bottom && card.bottom > thumb.top)
        val y = (maxOf(card.top, thumb.top) + minOf(card.bottom, thumb.bottom)) / 2
        compose.onRoot().performTouchInput { click(Offset((card.right - 4.dp).toPx(), y.toPx())) }
        awaitOpened("Made-up note 001")
    }

    @Test
    fun whileTheThumbShowsYourCardBesideItStillOpens() {
        history(cards = (1..60).map { card(it, juniper.id, sent = true) })
        backEdges(32.dp)
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddleThread(juniper.id)) } }
        awaitRow("Made-up note 001")
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.4f, height * 0.6f))
            moveBy(Offset(0f, -40.dp.toPx()))
        }
        compose.mainClock.advanceTimeBy(100)
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(300)
        assertEquals(1, exclusions().size)
        // Shown, it takes no more than its thumb: the card's part beside it opens the card.
        val thumb = compose.onNodeWithContentDescription(handleWords).getBoundsInRoot()
        val card = compose.onNodeWithText("Made-up note 001", substring = true).getBoundsInRoot()
        assertTrue("$card under $thumb", card.right > thumb.left && card.top < thumb.bottom && card.bottom > thumb.top)
        val y = (maxOf(card.top, thumb.top) + minOf(card.bottom, thumb.bottom)) / 2
        compose.onRoot().performTouchInput { click(Offset((thumb.left - 6.dp).toPx(), y.toPx())) }
        compose.mainClock.advanceTimeBy(300)
        compose.mainClock.autoAdvance = true
        awaitOpened("Made-up note 001")
    }

    @Test
    fun aCardReadAgainAtTheTopOfTheNextPageShowsOnce() {
        // A card kept at the top between two reads moves the next page down by one: it starts with the last card read (c5).
        history(cards = (1..70).map { card(it, juniper.id) })
        val huddle = HuddleGraph.huddle(compose.activity)
        val field = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }
        val log = field.get(huddle) as HuddleLog
        field.set(huddle, object : HuddleLog by log {
            override suspend fun received(from: Int, limit: Int): List<Received>? = log.received(if (from > 0) from - 1 else 0, limit)
        })
        try {
            compose.setContent { Shell { HuddleHistoryPage(Page.HuddleCards) } }
            awaitRow("Made-up note 001")
            compose.waitUntil(5_000) {
                jump(1f)
                compose.onRoot().performTouchInput { swipeUp() }
                compose.waitForIdle()
                compose.onAllNodesWithText("Made-up note 070", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitUntil(5_000) {
                compose.onRoot().performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.5f) }
                compose.waitForIdle()
                compose.onAllNodesWithText("Made-up note 060", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, compose.onAllNodes(hasText("Made-up note 060", substring = true) and hasClickAction()).fetchSemanticsNodes().size)
        } finally {
            field.set(huddle, log)
        }
    }

    @Test
    fun aTurnOfThePhoneBringsWhatAFriendPlayedBackWhereItWasPastItsFirstPage() {
        val now = System.currentTimeMillis()
        history(plays = (1..150).map { FriendPlay(juniper.id, now - it * 2 * DAY_MS, CardSong("Made-up play %03d".format(it), "Made-up artist", null, 200_000)) })
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell { HuddleHistoryPage(Page.HuddlePlays(juniper.id)) } }
        awaitRow("Made-up play 001")
        // Past the first page of 60, which a turn of the phone would read alone.
        compose.waitUntil(10_000) {
            jump(1f)
            compose.onRoot().performTouchInput { swipeUp() }
            compose.waitForIdle()
            rowsShown("Made-up play").any { it.removePrefix("Made-up play ").toInt() > 60 }
        }
        val top = rowsShown("Made-up play").first()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) { rowsShown("Made-up play").isNotEmpty() }
        compose.waitForIdle()
        assertTrue("$top after the turn: ${rowsShown("Made-up play")}", top in rowsShown("Made-up play"))
    }

    @Test
    fun aFriendsPlayInWhatTheyPlayedPlaysInTheirOwnQueueAsThePeeksPlayDoes() {
        val now = System.currentTimeMillis()
        history(plays = listOf(FriendPlay(juniper.id, now - 60_000, made)))
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        val matcher = cardMatcher(listOf(made("Made-up song")))
        val kept = HuddleGraph.putMatcher(MutableStateFlow(matcher))
        var peek by mutableStateOf(false)
        try {
            compose.setContent {
                Shell {
                    if (peek) {
                        val live = Message.Now("n-1", System.currentTimeMillis() - 1_000, made, NowState.PLAYING, 60_000)
                        PeekSheet(juniper, HuddleState(name = "Made-up Wren", friends = listOf(juniper), live = mapOf(juniper.id to live)), matcher, onPlayer = {}, onPage = {}, onSheet = {})
                    } else {
                        HuddleHistoryPage(Page.HuddlePlays(juniper.id))
                    }
                }
            }
            awaitRow("Made-up song")
            compose.onNode(hasContentDescription("Made-up song, ", substring = true) and hasClickAction()).performClick()
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); core.book.value.current != null }
            val played = core.book.value.current!!
            assertEquals(QueueSource(SourceKind.HUDDLE, "friend:${juniper.id}", juniper.shownName), played.source)
            assertEquals(listOf(made("Made-up song").ref), played.items.map { it.song })
            compose.runOnUiThread { core.change { QueueBook() } }
            peek = true
            compose.waitForIdle()
            compose.onNodeWithText(compose.activity.getString(R.string.huddle_play)).performClick()
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); core.book.value.current != null }
            assertEquals(played.source, core.book.value.current!!.source)
            assertEquals(played.items.map { it.song }, core.book.value.current!!.items.map { it.song })
        } finally {
            HuddleGraph.putMatcher(kept)
            compose.runOnUiThread { core.change { QueueBook() } }
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h2400dp-xxhdpi")
    fun aFriendsCardOnTheHuddlePagePlaysInTheirOwnQueueAsTheirPlaysDo() {
        history(plays = listOf(FriendPlay(juniper.id, System.currentTimeMillis() - 600_000, made)))
        // A play asks the session's controller: here the service binds to nothing (ReorderHandleTest).
        shadowOf(compose.activity.application).setComponentNameAndServiceForBindService(ComponentName(compose.activity, PlaybackService::class.java), null)
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        val kept = HuddleGraph.putMatcher(MutableStateFlow(cardMatcher(listOf(made("Made-up song")))))
        // Friends' nows live in memory only (Huddle.live): put there as a read would.
        @Suppress("UNCHECKED_CAST")
        val live = huddleField("live") as MutableStateFlow<Map<String, Message.Now>>
        live.value = mapOf(juniper.id to Message.Now("n-1", System.currentTimeMillis() - 1_000, made, NowState.PLAYING, 60_000))
        try {
            compose.setContent { Shell { HuddlePage(onBack = {}) } }
            val play = hasText(compose.activity.getString(R.string.huddle_play)) and hasClickAction()
            compose.waitUntil(10_000) { compose.onAllNodes(play).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(play).performClick()
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); core.book.value.current != null }
            assertEquals(QueueSource(SourceKind.HUDDLE, "friend:${juniper.id}", juniper.shownName), core.book.value.current!!.source)
            assertEquals(listOf(made("Made-up song").ref), core.book.value.current!!.items.map { it.song })
        } finally {
            live.value = emptyMap()
            HuddleGraph.putMatcher(kept)
            compose.runOnUiThread { core.change { QueueBook() } }
        }
    }

    @Test
    fun aCardYouSentOpensAsYoursToWhomItWentWithPlayAndNeitherSendBackNorGetTheirCopy() {
        history(cards = listOf(card(1, juniper.id, sent = true), card(2, juniper.id)))
        val kept = HuddleGraph.putMatcher(MutableStateFlow(cardMatcher(listOf(made("Made-up song")))))
        val activity = compose.activity
        try {
            compose.setContent { Shell { HuddleHistoryPage(Page.HuddleThread(juniper.id)) } }
            awaitRow("Made-up note 001")
            compose.onNode(hasText("Made-up note 001", substring = true) and hasClickAction()).performClick()
            awaitOpened("Made-up note 001")
            compose.onNodeWithText(activity.getString(R.string.huddle_you_sent_song, juniper.shownName)).assertExists()
            compose.onNodeWithText(activity.getString(R.string.huddle_play)).assertIsEnabled()
            for (words in listOf(activity.getString(R.string.huddle_send_back), activity.getString(R.string.huddle_get_copy, juniper.shownName))) {
                assertEquals(words, 0, compose.onAllNodesWithText(words).fetchSemanticsNodes().size)
            }
            // Theirs, for the difference: Send back.
            activity.onBackPressedDispatcher.onBackPressed()
            compose.waitForIdle()
            compose.onNode(hasText("Made-up note 002", substring = true) and hasClickAction()).performClick()
            awaitOpened("Made-up note 002")
            compose.onNodeWithText(activity.getString(R.string.huddle_sent_song, juniper.shownName)).assertExists()
            compose.onNodeWithText(activity.getString(R.string.huddle_send_back)).assertExists()
        } finally {
            HuddleGraph.putMatcher(kept)
        }
    }

    @Test
    fun aCardNotHereOpensWithTheirCopyToGetFromAFriendAndAPlayThatWaitsWhenYouSentItAndOnlyTheirsCountsAsOpened() {
        val gone = CardSong("Made-up song not here", "Made-up artist", "Made up", 200_000)
        history(cards = listOf(Sent("az1-1", juniper.id, monthAt(1), Card(CardKind.SONG, listOf(gone), note = "Made-up note 001")), Received("az1-2", juniper.id, monthAt(2), Card(CardKind.SONG, listOf(gone), note = "Made-up note 002"))))
        // Juniper's phone can give its copy, so only the card you sent has none to ask for.
        runBlocking { assertTrue((huddleField("storage") as HuddleStorage).change { it.copy(friends = listOf(juniper.copy(self = "s-juniper", level = Messages.FILE_LEVEL), rook)) }) }
        val kept = HuddleGraph.putMatcher(MutableStateFlow(cardMatcher(listOf(made("Made-up song")))))
        val huddle = HuddleGraph.huddle(compose.activity)
        val activity = compose.activity
        val asks = listOf(activity.getString(R.string.huddle_get_copy, juniper.shownName), activity.getString(R.string.huddle_copy_missing, juniper.shownName))
        try {
            // Each opened alone, as from its list, so each is a sheet of its own.
            var opened by mutableStateOf<String?>(null)
            compose.setContent { Shell { ReceivedHost(opened, onPlayer = {}, onSendBack = {}) { opened = null } } }
            val written = huddle.cardsWritten.value
            opened = "az1-1"
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Made-up note 001", substring = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(activity.getString(R.string.huddle_play)).assertIsNotEnabled()
            for (words in asks) assertEquals(words, 0, compose.onAllNodesWithText(words).fetchSemanticsNodes().size)
            opened = null
            compose.waitForIdle()
            opened = "az1-2"
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Made-up note 002", substring = true).fetchSemanticsNodes().isNotEmpty() }
            for (words in asks) compose.onNodeWithText(words).assertExists()
            // Theirs is marked opened; yours wrote nothing.
            compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); runBlocking { (huddle.card("az1-2") as Received).opened } }
            compose.waitForIdle()
            assertEquals(written + 1, huddle.cardsWritten.value)
        } finally {
            HuddleGraph.putMatcher(kept)
        }
    }

    @Test
    fun aPastFriendsCardOpensUnderTheirNameWithPlayAndNeitherSendBackNorGetTheirCopy() {
        // They left: one card whose song is here, one whose song is not.
        history(
            cards = listOf(
                Received("az1-1", "az1-gone", monthAt(1), Card(CardKind.SONG, listOf(made), note = "Made-up note 001")),
                Received("az1-2", "az1-gone", monthAt(2), Card(CardKind.SONG, listOf(CardSong("Made-up song not here", "Made-up artist", "Made up", 200_000)), note = "Made-up note 002")),
            ),
        )
        runBlocking { assertTrue((huddleField("storage") as HuddleStorage).change { it.copy(past = listOf(PastFriend("az1-gone", "Made-up Gone", 1))) }) }
        val kept = HuddleGraph.putMatcher(MutableStateFlow(cardMatcher(listOf(made("Made-up song")))))
        val activity = compose.activity
        val sendBack = activity.getString(R.string.huddle_send_back)
        try {
            compose.setContent { Shell { HuddleHistoryPage(Page.HuddleThread("az1-gone")) } }
            awaitRow("Made-up note 001")
            compose.onNode(hasText("Made-up note 001", substring = true) and hasClickAction()).performClick()
            awaitOpened("Made-up note 001")
            compose.onNodeWithText(activity.getString(R.string.huddle_sent_song, "Made-up Gone")).assertExists()
            compose.onNodeWithText(activity.getString(R.string.huddle_play)).assertIsEnabled()
            assertEquals(0, compose.onAllNodesWithText(sendBack).fetchSemanticsNodes().size)
            activity.onBackPressedDispatcher.onBackPressed()
            compose.waitForIdle()
            compose.onNode(hasText("Made-up note 002", substring = true) and hasClickAction()).performClick()
            awaitOpened("Made-up note 002")
            compose.onNodeWithText(activity.getString(R.string.huddle_play)).assertIsNotEnabled()
            for (words in listOf(sendBack, activity.getString(R.string.huddle_get_copy, "Made-up Gone"))) assertEquals(words, 0, compose.onAllNodesWithText(words).fetchSemanticsNodes().size)
        } finally {
            HuddleGraph.putMatcher(kept)
        }
    }

    @Test
    fun youAndAFriendReadsItsCardsPastTheFirstPage() {
        history(cards = (1..70).map { card(it, juniper.id, sent = it % 2 == 1) })
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddleThread(juniper.id)) } }
        awaitRow("Made-up note 001")
        compose.waitUntil(5_000) {
            jump(1f)
            compose.onRoot().performTouchInput { swipeUp() }
            compose.waitForIdle()
            compose.onAllNodesWithText("Made-up note 070", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Two made-up friends, whose cards and plays the Huddle tests keep in the history; both let go after each ([forget]). */
    private val juniper = Friend("az1-juniper", "Made-up Juniper", "out-j", "in-j", "ok", "ik", "join-j", addedAt = 1)
    private val rook = Friend("az1-rook", "Made-up Rook", "out-r", "in-r", "ok", "ik", "join-r", addedAt = 1)
    private val made = CardSong("Made-up song", "Made-up artist", "Made up", 200_000)

    /** Huddle's state before a test made its friends, put back after it. */
    private var before: HuddleState? = null

    /** The card [n] months back from Nov 2026 (n 1 is Nov 2026), sent by you or by [friend], with its number in its note. */
    private fun card(n: Int, friend: String, sent: Boolean = false): KeptCard {
        val card = Card(CardKind.SONG, listOf(made), note = "Made-up note %03d".format(n))
        return if (sent) Sent("az1-$n", friend, monthAt(n), card) else Received("az1-$n", friend, monthAt(n), card)
    }

    /** Noon UTC on the 15th of the month [n] - 1 months before Nov 2026: the same month on every phone's clock. */
    private fun monthAt(n: Int): Long = YearMonth.of(2026, 11).minusMonths(n - 1L).atDay(15).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun cardMonth(n: Int): String = YearMonth.of(2026, 11).minusMonths(n - 1L).format(MONTH)

    private fun huddleField(name: String): Any = Huddle::class.java.getDeclaredField(name).apply { isAccessible = true }.get(HuddleGraph.huddle(compose.activity))

    /** [cards] and [plays] in Huddle's history, with you as Made-up Wren and the two friends. */
    private fun history(cards: List<KeptCard> = emptyList(), plays: List<FriendPlay> = emptyList()) = runBlocking {
        val storage = huddleField("storage") as HuddleStorage
        before = storage.state.first()
        assertTrue(storage.change { it.copy(name = "Made-up Wren", friends = listOf(juniper, rook)) })
        assertTrue((huddleField("history") as HuddleLog).keep(cards, plays, 0))
    }

    @After
    fun forget() {
        val kept = before ?: return
        runBlocking {
            assertTrue((huddleField("storage") as HuddleStorage).change { kept })
            val log = huddleField("history") as HuddleLog
            listOf(juniper.id, rook.id, "az1-gone").forEach { assertTrue(it, log.forget(it)) }
        }
    }

    /** Where the list's first row starts, under the page's top bar, before it moves: the top of its rows ([awaitRow]). */
    private var listTop = 0f

    /** Waits for the page to read its rows, [row] the first of them. */
    private fun awaitRow(row: String) {
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(row, substring = true) or hasContentDescription(row, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        listTop = compose.onAllNodes(hasText(row, substring = true) or hasContentDescription(row, substring = true)).onFirst().getBoundsInRoot().top.value
    }

    /** The card whose note is [note] opened: its sheet says the note under the postcard's. */
    private fun awaitOpened(note: String) = compose.waitUntil(5_000) { compose.onAllNodesWithText(note, substring = true).fetchSemanticsNodes().size == 2 }

    /** The rows of [prefix] and their numbers on the screen under the page's top bar ([listTop]), from the top. */
    private fun rowsShown(prefix: String): List<String> {
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        return compose.onAllNodes(hasText(prefix, substring = true) or hasContentDescription(prefix, substring = true)).fetchSemanticsNodes()
            .filter { it.boundsInRoot.bottom > listTop * compose.activity.resources.displayMetrics.density && it.boundsInRoot.top < screen.bottom }
            .sortedBy { it.boundsInRoot.top }
            .mapNotNull { node -> (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).firstNotNullOfOrNull { Regex("$prefix \\d+").find(it)?.value } }
    }

    /** TalkBack moves the thumb to [at] of its way. */
    private fun jump(at: Float) {
        compose.onNodeWithContentDescription(handleWords).performSemanticsAction(SemanticsActions.SetProgress) { it(at) }
        compose.waitForIdle()
    }

    /**
     * The thumb says the month of the list's top row, as Library's does: the first row of [prefix] and a number that reaches
     * below the top of the rows (under the top bar, [listTop]), or the one before, while only its margin or heading is there
     * (not when [exact]); [month] of that number.
     */
    private fun assertSaysTheTopRow(prefix: String, at: Float, exact: Boolean = false, month: (Int) -> String) {
        val says = compose.onNodeWithContentDescription(handleWords).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        val number = Regex("$prefix (\\d+)")
        val top = compose.onAllNodes(hasText(prefix, substring = true) or hasContentDescription(prefix, substring = true)).fetchSemanticsNodes()
            .filter { it.boundsInRoot.bottom > listTop * compose.activity.resources.displayMetrics.density }
            .minBy { it.boundsInRoot.top }
            .let { node -> (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).firstNotNullOf { number.find(it) } }
            .groupValues[1].toInt()
        assertTrue("at $at: says $says, row $top is ${month(top)}", says == month(top) || (!exact && says == month(top - 1)))
    }

    /** How many pixels inside [bounds] (dp) differ from the list's plain background beside them: 0 when nothing is drawn there. */
    private fun ink(bounds: DpRect): Int {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        val left = (bounds.left.value * px).toInt()
        val right = minOf((bounds.right.value * px).toInt(), image.width)
        val top = (bounds.top.value * px).toInt()
        val bottom = minOf((bounds.bottom.value * px).toInt(), image.height)
        // Beside the strip, past the rows' words and before their end: the background the rows have.
        val plain = image.getPixel((330 * px).toInt(), (top + bottom) / 2)
        var count = 0
        for (y in top until bottom) for (x in left until right) if (image.getPixel(x, y) != plain) count++
        return count
    }

    /** The pixels inside [bounds] (dp) as drawn now, row by row. */
    private fun pixels(bounds: DpRect): List<Int> {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        return ((bounds.top.value * px).toInt() until minOf((bounds.bottom.value * px).toInt(), image.height)).flatMap { y ->
            ((bounds.left.value * px).toInt() until minOf((bounds.right.value * px).toInt(), image.width)).map { x -> image.getPixel(x, y) }
        }
    }

    /** Every part of Back's edge a view of the window has asked the system to leave to the app, in the window's px. */
    private fun exclusions(): List<Rect> {
        val found = mutableListOf<Rect>()
        fun walk(view: View) {
            found += view.systemGestureExclusionRects
            if (view is ViewGroup) for (at in 0 until view.childCount) walk(view.getChildAt(at))
        }
        compose.runOnIdle { walk(compose.activity.window.decorView) }
        return found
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
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics(), LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides toasts, content = content)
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
        const val DAY_MS = 86_400_000L
        val MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy")
    }
}

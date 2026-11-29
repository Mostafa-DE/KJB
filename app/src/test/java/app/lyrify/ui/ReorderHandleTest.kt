package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.arranged
import app.lyrify.player.PlayerGraph
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Every list that reorders (fx15, the owner's 4.2 report: a long press and move reordered while scrolling): the Queue
 * sheet, a queue's own page, and a custom order's song rows (a playlist's and Favourites', one [songRows] with
 * [rememberSongReorder] for both). A row starts with its handle, a 48 dp target; a drag on the handle moves the song at
 * once, with no long press; on the rest of the row a long press and move never reorders (a queue row's does nothing, a
 * song row's selects as it always did), an upright drag scrolls the list and, on a queue row, a sideways swipe removes the
 * song with Undo. TalkBack's Move up and Move down still move it. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class ReorderHandleTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val source = QueueSource(SourceKind.FOLDER, "made-up", "Made up")

    // A queue's list: the Queue sheet and a queue's own page

    @Test fun theQueueSheetsRowStartsWithItsHandle() = queueHandleFirst(page = false)

    @Test fun aQueuePagesRowStartsWithItsHandle() = queueHandleFirst(page = true)

    @Test fun aDragOnTheQueueSheetsHandleMovesTheSongAtOnce() = queueHandleDrag(page = false)

    @Test fun aDragOnAQueuePagesHandleMovesTheSongAtOnce() = queueHandleDrag(page = true)

    @Test fun aSecondDragStartedWhileTheQueueSheetsFirstSongSettlesMovesItsSongToo() = queueQuickSecondDrag(page = false)

    @Test fun aSecondDragStartedWhileAQueuePagesFirstSongSettlesMovesItsSongToo() = queueQuickSecondDrag(page = true)

    @Test fun aLongPressAndMoveOnAQueueSheetRowMovesNoSong() = queueBodyHold(page = false)

    @Test fun aLongPressAndMoveOnAQueuePageRowMovesNoSong() = queueBodyHold(page = true)

    @Test fun anUprightDragOnAQueueSheetRowScrollsTheList() = queueBodyScroll(page = false)

    @Test fun anUprightDragOnAQueuePageRowScrollsTheList() = queueBodyScroll(page = true)

    @Test fun aSidewaysSwipeOnAQueueSheetRowRemovesTheSongAndUndoPutsItBack() = queueBodySwipe(page = false)

    @Test fun aSidewaysSwipeOnAQueuePageRowRemovesTheSongAndUndoPutsItBack() = queueBodySwipe(page = true)

    @Test fun talkBackMovesAQueueSheetsSongUpAndDown() = queueTalkBack(page = false)

    @Test fun talkBackMovesAQueuePagesSongUpAndDown() = queueTalkBack(page = true)

    private fun queueHandleFirst(page: Boolean) {
        queue(6, page)
        val handle = handle("Lantern Moss 3.mp3").getUnclippedBoundsInRoot()
        val row = compose.onNodeWithText("Lantern Moss 3.mp3").getUnclippedBoundsInRoot()
        assertEquals(48.dp, handle.width)
        // At the row's start, the cover and the words after it.
        assertTrue("${handle.left}", handle.left <= 16.dp)
        assertTrue("${handle.right} ${row.left}", handle.right <= row.left)
    }

    private fun queueHandleDrag(page: Boolean) {
        val before = queue(6, page)
        // Down on Lantern Moss 2's handle and straight two and a half rows down, never held still, then up.
        handle("Lantern Moss 2.mp3").performTouchInput {
            down(center)
            repeat(25) { moveBy(Offset(0f, QUEUE_ROW.toPx() / 10)) }
            up()
        }
        settle()
        assertEquals(before.items.map { it.uid }.toMutableList().apply { add(3, removeAt(1)) }, uids())
    }

    private fun queueQuickSecondDrag(page: Boolean) {
        val before = queue(6, page)
        // With no hold before a drag, a second song can be taken while the first still eases into its place (fx15, Grok).
        compose.mainClock.autoAdvance = false
        handle("Lantern Moss 2.mp3").performTouchInput {
            down(center)
            repeat(25) { moveBy(Offset(0f, QUEUE_ROW.toPx() / 10)) }
            up()
        }
        compose.mainClock.advanceTimeBy(48)
        handle("Lantern Moss 6.mp3").performTouchInput {
            down(center)
            repeat(15) { moveBy(Offset(0f, -QUEUE_ROW.toPx() / 10)) }
        }
        compose.mainClock.advanceTimeBy(400)
        handle("Lantern Moss 6.mp3").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(before.items.map { it.uid }.toMutableList().apply { add(3, removeAt(1)) }.apply { add(4, removeAt(5)) }, uids())
    }

    private fun queueBodyHold(page: Boolean) {
        val before = queue(6, page)
        compose.onNodeWithText("Lantern Moss 2.mp3").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(25) { moveBy(Offset(0f, QUEUE_ROW.toPx() / 10)) }
            up()
        }
        settle()
        assertEquals(before.items.map { it.uid }, uids())
    }

    private fun queueBodyScroll(page: Boolean) {
        val before = queue(40, page)
        val top = compose.onNodeWithText("Lantern Moss 3.mp3").getUnclippedBoundsInRoot().top
        compose.onNodeWithText("Lantern Moss 3.mp3").performTouchInput { swipeUp(startY = centerY, endY = centerY - 3 * QUEUE_ROW.toPx(), durationMillis = 200) }
        settle()
        assertEquals(before.items.map { it.uid }, uids())
        assertTrue(compose.onAllNodesWithText("Lantern Moss 3.mp3").fetchSemanticsNodes().isEmpty() || compose.onNodeWithText("Lantern Moss 3.mp3").getUnclippedBoundsInRoot().top < top)
    }

    private fun queueBodySwipe(page: Boolean) {
        val before = queue(6, page)
        compose.onNodeWithText("Lantern Moss 4.mp3").performTouchInput { swipeLeft() }
        settle()
        assertEquals(before.items.map { it.uid } - before.items[3].uid, uids())
        compose.onNodeWithText(compose.activity.getString(R.string.player_undo)).performClick()
        settle()
        assertEquals(before, book())
    }

    @OptIn(ExperimentalTestApi::class)
    private fun queueTalkBack(page: Boolean) {
        val before = queue(6, page)
        handle("Lantern Moss 2.mp3").onParent().performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.queue_move_down))
        settle()
        val down = before.items.map { it.uid }.toMutableList().apply { add(2, removeAt(1)) }
        assertEquals(down, uids())
        handle("Lantern Moss 2.mp3").onParent().performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.queue_move_up))
        settle()
        assertEquals(before.items.map { it.uid }, uids())
    }

    /** The handle of [title]'s queue row, which TalkBack calls "Move [title]". */
    private fun handle(title: String) = compose.onNodeWithContentDescription(compose.activity.getString(R.string.queue_move, title))

    /** [count] made-up songs playing from the first, in the Queue sheet or ([page]) the queue's own page. */
    private fun queue(count: Int, page: Boolean): Queue {
        val songs = (1..count).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $it.mp3") }
        val core = PlayerGraph.core(compose.activity)
        // The queues are read off the main thread, and handed back through the main looper.
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread { core.change { QueueBook().play(songs, 0, source, now = 1).book } }
        // Read before composing: the content gets it as a value, not a read of the book's StateFlow.
        val id = book().id
        compose.setContent {
            Shell {
                Box {
                    ToastSlot()
                    if (page) QueuePage(Page.Queue(id)) else QueueSheet(onClose = {})
                }
            }
        }
        compose.waitForIdle()
        return book()
    }

    private fun book(): Queue = PlayerGraph.core(compose.activity).book.value.current!!

    private fun uids(): List<Long> = book().items.map { it.uid }

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    // A custom order's song rows: a playlist's and Favourites'

    private val lantern = made("01 Paper Lantern", "Paper Lantern")
    private val bell = made("02 Tide Bell", "Tide Bell")
    private val water = made("03 Low Water", "Low Water")
    private val kite = made("04 Glass Kite", "Glass Kite")

    @Test
    fun aSongRowStartsWithItsHandle() {
        compose.setContent { Shell { Rows(listOf(lantern, bell, water), mutableListOf()) } }
        val handle = compose.onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true)[1].getUnclippedBoundsInRoot()
        val row = row("Tide Bell").getUnclippedBoundsInRoot()
        assertEquals(48.dp, handle.width)
        assertTrue("${handle.left}", handle.left <= 16.dp)
        assertTrue("${handle.right} ${row.left}", handle.right <= row.left)
    }

    @Test
    fun aDragOnASongRowsHandleMovesTheSongAtOnce() {
        val moves = mutableListOf<List<SongRef>>()
        compose.setContent { Shell { Rows(listOf(lantern, bell, water, kite), moves) } }

        compose.onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true)[0].performTouchInput {
            down(center)
            repeat(25) { moveBy(Offset(0f, SONG_ROW.toPx() / 10)) }
            up()
        }
        compose.waitForIdle()

        assertEquals(listOf(listOf(bell, water, lantern, kite).map { it.ref }), moves)
    }

    @Test
    fun aLongPressAndMoveOnASongRowSelectsItAsBeforeAndMovesNoSong() {
        val moves = mutableListOf<List<SongRef>>()
        compose.setContent { Shell { Rows(listOf(lantern, bell, water, kite), moves) } }

        row("Paper Lantern").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(25) { moveBy(Offset(0f, SONG_ROW.toPx() / 10)) }
            up()
        }
        compose.waitForIdle()

        assertEquals(emptyList<List<SongRef>>(), moves)
        row("Paper Lantern").assertIsSelected()
    }

    @Test
    fun anUprightDragOnASongRowScrollsTheList() {
        val moves = mutableListOf<List<SongRef>>()
        val rows = LazyListState()
        val songs = (1..40).map { made("%02d Shore Song %d".format(it, it), "Shore Song $it") }
        compose.setContent { Shell { Rows(songs, moves, rows) } }

        row("Shore Song 4").performTouchInput { swipeUp(startY = centerY, endY = centerY - 3 * SONG_ROW.toPx(), durationMillis = 200) }
        compose.waitForIdle()

        assertEquals(emptyList<List<SongRef>>(), moves)
        assertTrue(rows.firstVisibleItemIndex > 0 || rows.firstVisibleItemScrollOffset > 0)
    }

    @Test
    fun onTheTabPagesADragOnTheHandleMovesTheSongAndASidewaysSwipeOnTheRowTurnsThePage() {
        val moves = mutableListOf<List<SongRef>>()
        var chosen by mutableIntStateOf(0)
        compose.setContent {
            Shell {
                val pager = rememberTabPager(listOf("Songs", "Albums"), chosen) { chosen = it }
                TabPages(pager, Modifier.fillMaxSize()) { tab ->
                    if (tab == "Songs") Rows(listOf(lantern, bell, water), moves) else Box(Modifier.fillMaxSize().testTag("albums"))
                }
            }
        }

        compose.onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true)[1].performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, SONG_ROW.toPx() / 10)) }
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(listOf(lantern, water, bell).map { it.ref }), moves)

        row("Paper Lantern").performTouchInput { swipeLeft(startX = centerX, endX = left - width) }
        compose.waitForIdle()
        assertEquals(1, chosen)
        assertEquals(1, moves.size)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun talkBackMovesASongRowUpAndDown() {
        val moves = mutableListOf<List<SongRef>>()
        compose.setContent { Shell { Rows(listOf(lantern, bell, water), moves) } }

        row("Tide Bell").performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.lib_move_down))
        compose.waitForIdle()
        row("Tide Bell").performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.lib_move_up))
        compose.waitForIdle()

        assertEquals(listOf(listOf(lantern, water, bell), listOf(lantern, bell, water)).map { list -> list.map { it.ref } }, moves)
        assertNotEquals(row("Tide Bell").getUnclippedBoundsInRoot().top, row("Low Water").getUnclippedBoundsInRoot().top)
    }

    /** A song's row, as TalkBack reads it with its length in words. */
    private fun row(title: String): SemanticsNodeInteraction = compose.onNodeWithContentDescription("$title, Kit Calloway, 3 minutes 20 seconds")

    /** [songs] in a custom order as a playlist or Favourites lists them in [rows], each move kept in [moves] and made on the list. */
    @Composable
    private fun Rows(songs: List<Song>, moves: MutableList<List<SongRef>>, rows: LazyListState = rememberLazyListState()) {
        var stored by remember { mutableStateOf(songs.map { it.ref }) }
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), queues = emptyList(), ledger = LedgerState())
        val ordered = remember { OrderedEntries() }
        val (entries, keys) = remember(stored, ordered.version) { ordered.of(stored) }
        val shown = entries.map { ref -> songs.first { it.ref == ref } }
        val reorder = rememberSongReorder(rows, ordered, { shown.indices.toList() }) { order ->
            moves.add(order)
            stored = arranged(stored, order, SongRef::path)
            null
        }
        SongListFrame(ui, shown, QueueSource(SourceKind.PLAYLIST, "made-up", "Made up"), state = rows, topBar = { _, _ -> }) { list ->
            songRows(list, keys = keys.map { "entry $it" }, reorder = reorder)
        }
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

    /** A made-up song in the test folder. */
    private fun made(file: String, title: String): Song = Song(
        ref = SongRef("/storage/emulated/0/Music/KJB test/Road Trip/$file.mp3"),
        title = title,
        artist = "Kit Calloway",
        album = "Road Trip",
        albumArtist = null,
        durationMs = 200_000,
        track = null,
        disc = null,
        year = null,
        genre = null,
        folder = "Music/KJB test/Road Trip/",
        addedAt = null,
        modifiedAt = null,
        sizeBytes = 4_000_000,
        mimeType = "audio/mpeg",
        albumId = null,
    )

    private companion object {
        /** A queue row's and a song row's height at font 1.0 (QueueScreens' ROW, SongRow's 64 dp). */
        val QUEUE_ROW: Dp = 60.dp
        val SONG_ROW: Dp = 64.dp
    }
}

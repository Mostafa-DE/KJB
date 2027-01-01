package app.lyrify.ui

import android.content.ComponentName
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.lifecycleScope
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampClock
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.ClockSample
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleLog
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.Received
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFilesPort
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.Timeline
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.library.arranged
import app.lyrify.player.PlaybackService
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.Switched
import app.lyrify.player.pickedSource
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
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

    private val toasts = ToastState()

    // The queue's handle: a held row takes its neighbours' places as it passes them

    @Test
    fun aHeldRowTakesANeighboursPlacePastHalfOfItKeepsTheRestOfItsOffsetAndStopsAtTheEnds() {
        val row = 100f
        assertEquals(2 to 40f, reorderStep(index = 2, size = 5, offset = 40f, row = row))
        assertEquals(3 to -40f, reorderStep(index = 2, size = 5, offset = 60f, row = row))
        assertEquals(4 to -40f, reorderStep(index = 2, size = 5, offset = 160f, row = row))
        assertEquals(1 to 40f, reorderStep(index = 2, size = 5, offset = -60f, row = row))
        // Nowhere further to go: it stays, the finger's offset with it.
        assertEquals(4 to 160f, reorderStep(index = 4, size = 5, offset = 160f, row = row))
        assertEquals(0 to -60f, reorderStep(index = 0, size = 5, offset = -60f, row = row))
        assertEquals(0 to 0f, reorderStep(index = 0, size = 1, offset = 0f, row = row))
    }

    // A queue's list: the Queue sheet and a queue's own page

    @Test(timeout = TIMEOUT_MS) fun theQueueSheetsRowStartsWithItsHandle() = queueHandleFirst(page = false)

    @Test(timeout = TIMEOUT_MS) fun aQueuePagesRowStartsWithItsHandle() = queueHandleFirst(page = true)

    @Test(timeout = TIMEOUT_MS) fun aDragOnTheQueueSheetsHandleMovesTheSongAtOnce() = queueHandleDrag(page = false)

    @Test(timeout = TIMEOUT_MS) fun aDragOnAQueuePagesHandleMovesTheSongAtOnce() = queueHandleDrag(page = true)

    @Test(timeout = TIMEOUT_MS) fun aSecondDragStartedWhileTheQueueSheetsFirstSongSettlesMovesItsSongToo() = queueQuickSecondDrag(page = false)

    @Test(timeout = TIMEOUT_MS) fun aSecondDragStartedWhileAQueuePagesFirstSongSettlesMovesItsSongToo() = queueQuickSecondDrag(page = true)

    @Test(timeout = TIMEOUT_MS) fun aSongTakenOutAboveWhileTheQueueSheetsSongIsDraggedStillLandsItWhereItWasDropped() = queueTakenOutMidDrag(page = false)

    @Test(timeout = TIMEOUT_MS) fun aSongTakenOutAboveWhileAQueuePagesSongIsDraggedStillLandsItWhereItWasDropped() = queueTakenOutMidDrag(page = true)

    @Test(timeout = TIMEOUT_MS) fun aLongPressAndMoveOnAQueueSheetRowMovesNoSong() = queueBodyHold(page = false)

    @Test(timeout = TIMEOUT_MS) fun aLongPressAndMoveOnAQueuePageRowMovesNoSong() = queueBodyHold(page = true)

    @Test(timeout = TIMEOUT_MS) fun anUprightDragOnAQueueSheetRowScrollsTheList() = queueBodyScroll(page = false)

    @Test(timeout = TIMEOUT_MS) fun anUprightDragOnAQueuePageRowScrollsTheList() = queueBodyScroll(page = true)

    @Test(timeout = TIMEOUT_MS) fun aSidewaysSwipeOnAQueueSheetRowRemovesTheSongAndUndoPutsItBack() = queueBodySwipe(page = false)

    @Test(timeout = TIMEOUT_MS) fun aSidewaysSwipeOnAQueuePageRowRemovesTheSongAndUndoPutsItBack() = queueBodySwipe(page = true)

    @Test(timeout = TIMEOUT_MS) fun talkBackMovesAQueueSheetsSongUpAndDown() = queueTalkBack(page = false)

    @Test(timeout = TIMEOUT_MS) fun talkBackMovesAQueuePagesSongUpAndDown() = queueTalkBack(page = true)

    @Test(timeout = TIMEOUT_MS) fun aSongHeldAtTheQueueSheetsEdgesRidesItToItsEndAndBackToItsStart() = queueEdgeScroll(page = false)

    @Test(timeout = TIMEOUT_MS) fun aSongHeldAtAQueuePagesEdgesRidesItToItsEndAndBackToItsStart() = queueEdgeScroll(page = true)

    @Test(timeout = TIMEOUT_MS) fun aSongCarriedToTheQueueSheetsEndGoesBackToItsStartInTheSameHold() = queueBothEndsInOneHold(page = false)

    @Test(timeout = TIMEOUT_MS) fun aSongCarriedFromTheTopOfAQueuePageToItsEndGoesBackToItsStartInTheSameHold() = queueBothEndsInOneHold(page = true)

    @Test(timeout = TIMEOUT_MS) fun aSongLiftedPartlyHiddenAtTheQueueSheetsTopRidesItToItsStart() = queuePartlyHidden(bottom = false)

    @Test(timeout = TIMEOUT_MS) fun aSongLiftedPartlyHiddenAtTheQueueSheetsFootRidesItToItsEnd() = queuePartlyHidden(bottom = true)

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

    private fun queueTakenOutMidDrag(page: Boolean) {
        val before = queue(6, page)
        // Lantern Moss 5 two rows up, then Lantern Moss 2 goes before a frame draws the list again: the drop reads the queue
        // as it is now, not the rows last drawn.
        compose.mainClock.autoAdvance = false
        try {
            handle("Lantern Moss 5.mp3").performTouchInput {
                down(center)
                repeat(20) { moveBy(Offset(0f, -QUEUE_ROW.toPx() / 10)) }
            }
            compose.runOnUiThread { PlayerGraph.connection(compose.activity).remove(before.id, before.items[1].uid) }
            handle("Lantern Moss 5.mp3").performTouchInput { up() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        settle()
        assertEquals(before.items.map { it.uid }.let { listOf(it[0], it[4], it[2], it[3], it[5]) }, uids())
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
        handle("Lantern Moss 2.mp3").onParent().performCustomAccessibilityActionWithLabel(sharedWords("queue_move_down"))
        settle()
        val down = before.items.map { it.uid }.toMutableList().apply { add(2, removeAt(1)) }
        assertEquals(down, uids())
        handle("Lantern Moss 2.mp3").onParent().performCustomAccessibilityActionWithLabel(sharedWords("queue_move_up"))
        settle()
        assertEquals(before.items.map { it.uid }, uids())
    }

    /** The handle of [title]'s queue row, which TalkBack calls "Move [title]". */
    private fun handle(title: String) = compose.onNodeWithContentDescription(sharedWords("queue_move", title))

    /** [count] made-up songs playing from the first, in the Queue sheet or ([page]) the queue's own page, [height] tall. */
    private fun queue(count: Int, page: Boolean, height: Dp = Dp.Unspecified): Queue {
        val songs = (1..count).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $it.mp3") }
        val core = PlayerGraph.core(compose.activity)
        // The queues are read off the main thread, and handed back through the main looper.
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread { core.change { QueueBook().play(songs, 0, source, now = 1).book } }
        // Read before composing: the content gets it as a value, not a read of the book's StateFlow.
        val id = book().id
        compose.setContent {
            Shell {
                Box(Modifier.height(height)) {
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

    private fun queueEdgeScroll(page: Boolean) {
        // More songs than the 200 the phone's own list has: KJB's has them all.
        val before = queue(300, page).items.map { it.uid }
        val moved = before[1]
        // Held under the list's end, Lantern Moss 2 rides the list down past its first page to the last place.
        holdAtEdge("Lantern Moss 2.mp3", bottom = true, ms = 20_000)
        assertEquals(before - moved + moved, uids())
        // Held over its start, it rides it back up above every song.
        holdAtEdge("Lantern Moss 2.mp3", bottom = false, ms = 20_000)
        assertEquals(listOf(moved) + (before - moved), uids())
    }

    private fun queueBothEndsInOneHold(page: Boolean) {
        val before = queue(60, page).items.map { it.uid }
        // The second song, lifted with the page at its top: there and back, it ends above the first.
        holdAtEdge("Lantern Moss 2.mp3", bottom = true, back = true)
        assertEquals(listOf(before[1]) + (before - before[1]), uids())
    }

    private fun queuePartlyHidden(bottom: Boolean) {
        val songs = queue(120, page = false).items
        // Lantern Moss 41 with 20 dp of its row past the list's edge, then Lantern Moss 61 with 40 dp.
        for ((at, hidden) in listOf(40 to 20.dp, 60 to 40.dp)) {
            val before = uids()
            val title = "Lantern Moss ${at + 1}.mp3"
            liftPartlyHidden(hasContentDescription(sharedWords("queue_move", title)), { handle(title).onParent() }, QUEUE_ROW, hidden, bottom, ::uids) { handle(title).fetchSemanticsNode().boundsInRoot }
            val moved = songs[at].uid
            assertEquals(if (bottom) before - moved + moved else listOf(moved) + (before - moved), uids())
        }
    }

    /**
     * The [row] found by [at] (a node in it) scrolled to the list's top, or ([bottom]) its foot, with [hidden] of its
     * [height] past that edge, its handle lifted there where it shows ([handle]). Taken a little away from that edge and
     * held a second, it scrolls nothing and moves no song ([order]). Lifted again and taken toward it, it is let go as the
     * list scrolls at its fastest, and lands where it was drawn; then held there 3 seconds and let go.
     */
    private fun liftPartlyHidden(at: SemanticsMatcher, row: () -> SemanticsNodeInteraction, height: Dp, hidden: Dp, bottom: Boolean, order: () -> List<Any>, handle: () -> Rect) {
        val list = list()
        list.performScrollToNode(at)
        val room = list.fetchSemanticsNode().boundsInRoot
        val px = with(compose.density) { hidden.toPx() }
        val size = row().fetchSemanticsNode().size.height.toFloat()
        fun top() = row().fetchSemanticsNode().positionInRoot.y
        assertEquals(with(compose.density) { height.toPx() }, size, 1f)
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, if (bottom) top() + size - room.bottom - px else top() - room.top + px) }
        compose.waitForIdle()
        val shown = top()
        assertEquals(if (bottom) room.bottom + px - size else room.top - px, shown, 1f)

        val before = order()
        val toward = if (bottom) 1f else -1f
        val held = mutableListOf<Float>()
        // Where the row is drawn as it is let go.
        fun hold(dy: Float, moves: Int, ms: Long): Float {
            val from = handle().center
            compose.mainClock.autoAdvance = false
            compose.onRoot().performTouchInput { down(from) }
            repeat(moves) { step { compose.onRoot().performTouchInput { moveBy(Offset(0f, dy * viewConfiguration.touchSlop / 2)) } } }
            repeat((ms / 16).toInt()) {
                step {}
                held += top() + size * (1 + LIFT_SCALE) / 2
            }
            val drawn = top()
            liftedAndStands("hidden $hidden")
            return drawn
        }
        // Past the drag's slop, short of half a row.
        hold(-toward, 3, 1_000)
        assertEquals(before, order())
        assertEquals(shown, top(), 1f)
        // Let go mid-ride at full speed (past the ramp's half second), more than a row a frame: it takes the place it was
        // drawn over, within half a row, the lift's few px over its top aside.
        val drawn = hold(toward, 6, 600)
        assertNotEquals(before, order())
        assertEquals(drawn + size * LIFT_SCALE / 2, top(), size / 2 + 1)
        list.performScrollToNode(at)
        hold(toward, 6, 3_000)
        // The held row's middle never goes past the list's room: its start, or where the last song stands, the end padding
        // under it. Only a row lifted in that padding stays there, under the finger.
        if (bottom) assertTrue("${top() + size}: ${held.max()}", held.max() <= maxOf(top(), shown - size / 2) + size + 3) else assertTrue("${room.top}: ${held.min()}", held.min() >= room.top - 1)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aQueueSongHeldAtTheFootRidesPastAutoplaysCardAndOneDraggedOverItTakesOnePlace() {
        val own = queue(20, page = false).items
        // Autoplay's songs after the queue's own, its card between Lantern Moss 20 and the first of them, out of view.
        val autoplay = (1..30).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Paper Kite $it.mp3") }
        compose.runOnUiThread { PlayerGraph.core(compose.activity).change { book -> book.suggest(book.currentId!!, autoplay.map { own.last().uid to it }, Suggested.AUTOPLAY) } }
        settle()
        val before = uids()
        // Held at the list's foot, Lantern Moss 2 rides past the card, coming into view as the list scrolls, to the end.
        holdAtEdge("Lantern Moss 2.mp3", bottom = true)
        val rode = before - before[1] + before[1]
        assertEquals(rode, uids())

        // Taken down by the card and a row, Lantern Moss 20 takes the first Autoplay song's place, no further.
        compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasContentDescription(sharedWords("queue_move", "Lantern Moss 20.mp3")))
        val first = handle("Paper Kite 1.mp3").fetchSemanticsNode().positionInRoot.y
        val from = handle("Lantern Moss 20.mp3").fetchSemanticsNode().positionInRoot.y
        handle("Lantern Moss 20.mp3").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, (first - from) / 10)) }
            up()
        }
        settle()
        assertEquals(rode.toMutableList().apply { add(19, removeAt(18)) }, uids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aQueueSongPastAutoplaysCardHeldAtTheTopRidesPastItToTheStart() {
        val own = queue(20, page = false).items
        val autoplay = (1..30).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Paper Kite $it.mp3") }
        compose.runOnUiThread { PlayerGraph.core(compose.activity).change { book -> book.suggest(book.currentId!!, autoplay.map { own.last().uid to it }, Suggested.AUTOPLAY) } }
        settle()
        // Lantern Moss 2 past Autoplay's songs at the end, as Add to queue puts a song.
        holdAtEdge("Lantern Moss 2.mp3", bottom = true)
        val before = uids()
        assertEquals(own[1].uid, before.last())
        // Held at the list's top, it rides up past the card, out of view as the crossing comes, to the start.
        holdAtEdge("Lantern Moss 2.mp3", bottom = false)
        assertEquals(listOf(before.last()) + before.dropLast(1), uids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongOfAQueueNotPlayingRidesAcrossItsAutoplaySongsWhereNoCardShows() {
        val own = (1..20).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $it.mp3") }
        val autoplay = (1..30).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Paper Kite $it.mp3") }
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread { core.change { QueueBook().play(own, 0, source, now = 1).book.let { book -> book.suggest(book.currentId!!, autoplay.map { book.current!!.items.last().uid to it }, Suggested.AUTOPLAY) } } }
        val id = book().id
        // Another queue plays: this one's page shows its Autoplay songs with no card over them.
        compose.runOnUiThread { core.change { it.play(listOf(SongRef("/storage/emulated/0/Music/KJB test/Made up/Tide Bell.mp3")), 0, source, now = 2).book } }
        fun order() = core.book.value.queue(id)!!.items
        assertNotEquals(id, book().id)
        assertEquals(30, order().count { it.suggested == Suggested.AUTOPLAY })
        compose.setContent { Shell { Box { ToastSlot(); QueuePage(Page.Queue(id)) } } }
        compose.waitForIdle()
        val before = order().map { it.uid }
        val moved = before[1]

        // Held at the foot, Lantern Moss 2 rides past the last of the queue's own songs and the Autoplay songs to the end.
        holdAtEdge("Lantern Moss 2.mp3", bottom = true)
        assertEquals(before - moved + moved, order().map { it.uid })
        // Held at the top, it rides back across them to the start.
        holdAtEdge("Lantern Moss 2.mp3", bottom = false)
        assertEquals(listOf(moved) + (before - moved), order().map { it.uid })
    }

    /**
     * [title]'s handle dragged to the window's [bottom] edge (else its top), held there [ms], then [back] at the other edge
     * as long, then let go; [meanwhile] once it is there. In each frame its middle is in the list's room, unless [other]
     * songs have come in its place by the end; held there still, it stays by the edge.
     */
    private fun holdAtEdge(title: String, bottom: Boolean, ms: Long = 8_000, back: Boolean = false, tremble: Float = 0f, other: Boolean = false, meanwhile: () -> Unit = {}) {
        // The Camp queue's sheet is a window of its own: the window is the tallest root, the handle in it. The finger is
        // on the handle's root, so it goes on should the list drop the row.
        val roots = compose.onAllNodes(isRoot()).fetchSemanticsNodes()
        val window = roots.maxBy { it.size.height }.boundsInRoot
        val node = handle(title).fetchSemanticsNode()
        val root = compose.onAllNodes(isRoot())[roots.indexOfFirst { it.root === node.root }]
        val from = node.boundsInRoot.center
        // Past the list's own ends, as a finger can go on over what is around the list: the ride is at its fastest there.
        // A finger that trembles stays short of them, where the row goes with it.
        val over = (if (tremble == 0f) 40 else -25) * compose.density.density
        val dy = (if (bottom) window.bottom + over else window.top - over) - from.y
        val held = mutableListOf<Float>()
        val buttons = mutableListOf<Float>()
        // Where it is in each frame it is held still, at the bottom or not.
        val still = mutableListOf<Pair<Boolean, List<Float>>>()
        fun look() {
            // None once the list has dropped the row: the order says so.
            compose.onAllNodes(hasContentDescription(sharedWords("queue_move", title))).fetchSemanticsNodes().firstOrNull()?.let { held += it.positionInRoot.y + it.size.height * (1 + LIFT_SCALE) / 2 }
            compose.onAllNodes(hasContentDescription(sharedWords("queue_from_start"))).fetchSemanticsNodes().firstOrNull()?.let { buttons += it.positionInRoot.y + it.size.height }
        }
        fun move(dy: Float) = repeat(20) {
            step { root.performTouchInput { moveBy(Offset(0f, dy / 20)) } }
            look()
        }
        fun hold(foot: Boolean) {
            val there = held.size
            repeat((ms / 16).toInt()) { at ->
                step { if (tremble != 0f) root.performTouchInput { moveBy(Offset(0f, if (at % 2 == 0) tremble else -tremble)) } }
                look()
            }
            still += foot to held.drop(there)
        }
        compose.mainClock.autoAdvance = false
        try {
            root.performTouchInput { down(from) }
            move(dy)
            step(meanwhile)
            hold(bottom)
            if (back) {
                move((window.height + over * 2) * if (bottom) -1 else 1)
                hold(!bottom)
            }
            root.performTouchInput { up() }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        settle()
        assertFalse("$title was never seen held", held.isEmpty())
        if (other) return
        // The held row's middle never goes past the list's room: at the top its start, or the foot of a queue page's pinned
        // buttons; at the foot where the last song ends, the end padding under it. A row lifted in that padding stays there.
        val room = list().fetchSemanticsNode().let { it.positionInRoot.y..it.positionInRoot.y + it.size.height }
        val top = maxOf(room.start, buttons.minOrNull() ?: 0f)
        if (bottom == back) assertTrue("$top: ${held.min()}", held.min() >= top - 1)
        // The list's end padding is under the foot; a queue page's header ends a little under its buttons.
        val end = room.endInclusive - 48 * compose.density.density
        if (tremble == 0f) for ((foot, at) in still) {
            assertEquals("$title was out of the list, at the foot: $foot", (ms / 16).toInt(), at.size)
            if (foot) assertTrue("$end: ${at.min()}", at.min() >= end - 3) else assertTrue("$top: ${at.max()}", at.max() <= top + 40)
        }
        if (bottom) compose.onAllNodes(hasContentDescription(sharedWords("queue_move", ""), substring = true)).fetchSemanticsNodes().maxOfOrNull { row -> row.parent!!.let { it.positionInRoot.y + it.size.height } }?.let { foot ->
            assertTrue("$foot: ${held.max()}", held.max() <= maxOf(foot, from.y) + 3)
        }
    }

    private fun list() = compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    /** Where the [list] stands. */
    private fun stands() = list().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()

    /** The finger lifts, the clock held: the list stands where it was, from the lift's own frame on, as the song settles. */
    private fun liftedAndStands(said: String) {
        val before = stands()
        compose.onRoot().performTouchInput { up() }
        val seen = (1..25).map {
            step {}
            stands()
        }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals("$said, $before: $seen", setOf(before), seen.toSet())
        assertEquals(said, before, stands())
    }

    /**
     * [act], and the frame that lays the list out after it. With the clock held, nothing else sends its writes on to the
     * composition; on a phone Compose sends them at once.
     */
    private fun step(act: () -> Unit) {
        act()
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeByFrame()
    }

    @Test(timeout = TIMEOUT_MS)
    fun anotherQueueComeToPlayUnderASongHeldAtTheQueueSheetsFootShowsItsOwnSongsAndStands() {
        val first = queue(120, page = false)
        val core = PlayerGraph.core(compose.activity)
        val others = (1..120).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Tide Bell $it.mp3") }
        fun place() = compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        var stood = 0f
        holdAtEdge("Lantern Moss 2.mp3", bottom = true, other = true) {
            compose.mainClock.advanceTimeBy(1_000)
            step { compose.runOnUiThread { core.change { it.play(others, 0, source, now = 2).book } } }
            stood = place()
        }
        // Where the ride had it, neither ridden on nor gone to the new queue's start.
        assertTrue("$stood", stood > 0f)
        assertEquals(stood, place())
        compose.onAllNodesWithText("Lantern Moss", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Tide Bell", substring = true).onFirst().assertExists()
        assertEquals(others, book().items.map { it.song })
        assertEquals(first.items, core.book.value.queue(first.id)!!.items)
    }

    // Suggested songs' rows are taller than the queue's own, by their reasons

    @Test(timeout = TIMEOUT_MS) fun aSongOfTheQueuesOwnRidesPastSuggestedOnesWithTheirReasonsToTheEndAndBack() = pastReasons(late = false)

    @Test(timeout = TIMEOUT_MS) fun aSongOfTheQueuesOwnRidesPastSuggestedOnesWhoseReasonsComeLateToTheEndAndBack() = pastReasons(late = true)

    private fun pastReasons(late: Boolean) {
        val before = suggestedQueue(late)
        holdAtEdge("Lantern Moss 2", bottom = true)
        assertEquals(before - before[1] + before[1], uids())
        assertReason("Paper Kite 30")
        holdAtEdge("Lantern Moss 2", bottom = false)
        assertEquals(listOf(before[1]) + (before - before[1]), uids())
        // Both ways in one hold, a hundred rows passed.
        holdAtEdge("Lantern Moss 2", bottom = true, ms = 12_000, back = true)
        assertEquals(listOf(before[1]) + (before - before[1]), uids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSuggestedSongHeldAtTheTopRidesUpAmongTheQueuesOwnSongsToTheStart() {
        val before = suggestedQueue()
        scrollTo("Paper Kite 30")
        assertReason("Paper Kite 30")
        holdAtEdge("Paper Kite 30", bottom = false)
        assertEquals(listOf(before.last()) + before.dropLast(1), uids())
        assertReason("Paper Kite 30")
    }

    @Test(timeout = TIMEOUT_MS)
    fun anAutoplaySongHeldAtTheTopTakesAutoplaysCardAlongToTheStart() {
        autoplayQueue()
        for (kite in 1..2) {
            val before = uids()
            val moved = before[19 + kite]
            scrollTo("Paper Kite $kite.mp3")
            holdAtEdge("Paper Kite $kite.mp3", bottom = false)
            assertEquals(listOf(moved) + (before - moved), uids())
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun anAutoplaySongFromFarDownHeldAtTheTopRidesPastAutoplaysCardToTheStart() {
        val book = autoplayQueue()
        val before = uids()
        // At full speed two rows go by in a frame: from several places, so that some pass the card and a song together.
        for (kite in listOf(16, 20, 25, 30)) for (over in listOf(0f, 60f, 120f)) {
            compose.runOnUiThread { PlayerGraph.core(compose.activity).change { book } }
            settle()
            scrollTo("Paper Kite $kite.mp3")
            list().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -over) }
            compose.waitForIdle()
            holdAtEdge("Paper Kite $kite.mp3", bottom = false, ms = 4_000)
            val moved = before[19 + kite]
            assertEquals("Paper Kite $kite, $over px down", listOf(moved) + (before - moved), uids())
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun anAutoplaySongCarriedToTheStartGoesBackPastAutoplaysCardToTheEndInTheSameHold() {
        val book = autoplayQueue()
        val before = uids()
        for (kite in listOf(1, 2, 8)) {
            compose.runOnUiThread { PlayerGraph.core(compose.activity).change { book } }
            settle()
            scrollTo("Paper Kite $kite.mp3")
            holdAtEdge("Paper Kite $kite.mp3", bottom = false, ms = 4_000, back = true)
            val moved = before[19 + kite]
            assertEquals("Paper Kite $kite", before - moved + moved, uids())
        }
    }

    // As on a phone on its side: the list shows two or three rows, less than the card and a row.
    @Test(timeout = TIMEOUT_MS) fun aQueueSongRidesDownPastAutoplaysCardAndBackInAShortSheet() = pastTheCard(SHORT_SHEET, 2, 7, 13, 19)

    // A row and a half: the held row's own place leaves the list as it passes the card. From other places the ride stops there.
    @Test(timeout = TIMEOUT_MS) fun aQueueSongRidesDownPastAutoplaysCardAndBackInAShorterSheet() = pastTheCard(SHORT_SHEET - 40.dp, 2, 7, 13)

    private fun pastTheCard(height: Dp, vararg songs: Int) {
        val book = autoplayQueue(height)
        val before = uids()
        for (moss in songs) for (back in listOf(false, true)) {
            compose.runOnUiThread { PlayerGraph.core(compose.activity).change { book } }
            settle()
            scrollTo("Lantern Moss $moss.mp3")
            holdAtEdge("Lantern Moss $moss.mp3", bottom = true, back = back)
            val moved = before[moss - 1]
            assertEquals("Lantern Moss $moss, back $back", if (back) listOf(moved) + (before - moved) else before - moved + moved, uids())
        }
    }

    @Test(timeout = TIMEOUT_MS) fun anAutoplaySongStaysInHandWithAutoplaysCardTheFirstInSight() = cardFirst(Dp.Unspecified)

    @Test(timeout = TIMEOUT_MS) fun anAutoplaySongStaysInHandWithAutoplaysCardTheFirstInSightOfAShortSheet() = cardFirst(SHORT_SHEET)

    @Test(timeout = TIMEOUT_MS)
    fun anAutoplaySongTakenPastTwoSongsInAFrameStaysInHand() {
        autoplayQueue(Dp.Unspecified)
        val before = uids()
        val moved = before[20]
        list().performScrollToIndex(21)
        settle()
        dragInHand("Paper Kite 1.mp3", -0.9f)
        assertEquals(19, uids().indexOf(moved))
        // Past the queue's own song, the card with it, and past the next of Autoplay's, the song itself the first in sight.
        list().performScrollToIndex(21)
        settle()
        dragInHand("Paper Kite 1.mp3", 1.9f, atOnce = true)
        assertEquals(21, uids().indexOf(moved))
        assertEquals(before - moved, uids() - moved)
    }

    private fun cardFirst(height: Dp) {
        val core = PlayerGraph.core(compose.activity)
        val title = "Paper Kite 1.mp3"
        fun first(item: Int, hidden: Float) {
            list().performScrollToIndex(item)
            list().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, hidden) }
            settle()
        }
        // Up past the queue's last own song, the card with it.
        autoplayQueue(height)
        val before = uids()
        val moved = before[20]
        first(21, 30f)
        dragInHand(title, -0.9f)
        assertTrue(uids().indexOf(moved) < 20)
        // From the queue's start down past its first own song: the card first in sight, then the song, the card just over it.
        holdAtEdge(title, bottom = false)
        assertEquals(listOf(moved) + (before - moved), uids())
        val book = core.book.value
        for ((item, hidden) in listOf(1 to 200f, 1 to 300f, 2 to 0f, 2 to 30f)) {
            compose.runOnUiThread { core.change { book } }
            settle()
            first(item, hidden)
            // With the card the first in sight the list keeps its place, and the song passed slides up over both.
            dragInHand(title, 0.9f, passed = "Lantern Moss 1.mp3".takeIf { item == 1 })
            assertTrue("$item, $hidden", uids().indexOf(moved) > 0)
        }
        // And on to the end, in the short sheet from its foot.
        compose.runOnUiThread { core.change { book } }
        settle()
        first(1, 30f)
        holdAtEdge(title, bottom = true)
        assertEquals(before - moved + moved, uids())
    }

    /** [title] taken [rows] rows down (up under 0) in three moves ([atOnce]: in one frame) and held a moment: in each frame it is under the finger. [passed] is seen on its way up. */
    private fun dragInHand(title: String, rows: Float, atOnce: Boolean = false, passed: String? = null) {
        val slid = mutableListOf<Float>()
        val from = handle(title).fetchSemanticsNode().boundsInRoot.center
        val top = handle(title).fetchSemanticsNode().positionInRoot.y
        val dy = with(compose.density) { QUEUE_ROW.toPx() } * rows
        var slop = 0f
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput {
            down(from)
            slop = viewConfiguration.touchSlop * sign(rows)
        }
        val off = (1..if (passed == null) 8 else 20).map { at ->
            step {
                if (atOnce && at == 1) compose.onRoot().performTouchInput { repeat(3) { moveBy(Offset(0f, dy / 3), delayMillis = 0) } }
                if (!atOnce && at <= 3) compose.onRoot().performTouchInput { moveBy(Offset(0f, dy / 3)) }
            }
            // None once it is out of sight.
            if (passed != null) compose.onAllNodes(hasContentDescription(sharedWords("queue_move", passed))).fetchSemanticsNodes().firstOrNull()?.let { slid += it.positionInRoot.y }
            handle(title).fetchSemanticsNode().positionInRoot.y - (top + (if (atOnce) dy else dy * minOf(at, 3) / 3) - slop)
        }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        assertTrue("$title, $rows: $off", off.all { abs(it) < 20 })
        if (passed != null) assertTrue("$passed: $slid", slid.zipWithNext().count { (one, next) -> next < one - 5 } > 5 && slid.zipWithNext().all { (one, next) -> one - next < 60 } && slid.last() <= slid.first() - with(compose.density) { QUEUE_ROW.toPx() })
    }

    /** 20 of the queue's own songs, then 30 of Autoplay's, in the Queue sheet ([height] tall): the queues, to put back. */
    private fun autoplayQueue(height: Dp = Dp.Unspecified): QueueBook {
        val own = queue(20, page = false, height).items
        val autoplay = (1..30).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Paper Kite $it.mp3") }
        val core = PlayerGraph.core(compose.activity)
        compose.runOnUiThread { core.change { book -> book.suggest(book.currentId!!, autoplay.map { own.last().uid to it }, Suggested.AUTOPLAY) } }
        settle()
        return core.book.value
    }

    /**
     * 20 of the queue's own songs, then 30 of Autoplay's, all in the library, in the Queue sheet: each suggested one with a
     * reason, there at once or ([late]) worked out only as its row comes in, as on a phone. Their uids.
     */
    private fun suggestedQueue(late: Boolean = false): List<Long> {
        val own = (1..20).map { song("Music/KJB test/Made up/Lantern Moss $it.mp3") }
        val autoplay = (1..30).map { song("Music/KJB test/Made up/Paper Kite $it.mp3") }
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread { core.change { QueueBook().play(own.map { it.ref }, 0, source, now = 1).book.let { book -> book.suggest(book.currentId!!, autoplay.map { book.current!!.items.last().uid to it.ref }, Suggested.AUTOPLAY) } } }
        val read = Library.of(own + autoplay, Settings())
        compose.setContent {
            Shell {
                val app = LocalUiGraph.current
                val graph = remember(app) {
                    object : UiGraph by app {
                        override val player = object : PlayerUiPort by app.player {
                            override val library = MutableStateFlow<Library?>(read)
                        }

                        @Composable
                        override fun rememberReason(queue: Queue, item: QueueItem): String? = produceState(REASON.takeUnless { late }) {
                            delay(50)
                            value = REASON
                        }.value
                    }
                }
                CompositionLocalProvider(LocalUiGraph provides graph) { Box { ToastSlot(); QueueSheet(onClose = {}) } }
            }
        }
        settle()
        return uids()
    }

    private fun scrollTo(title: String) {
        compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasContentDescription(sharedWords("queue_move", title)))
    }

    /** [title]'s row shows its reason, a line more than a row of the queue's own. */
    private fun assertReason(title: String) {
        val row = handle(title).onParent().fetchSemanticsNode()
        assertTrue("$title: ${row.size.height}", row.size.height > with(compose.density) { QUEUE_ROW.toPx() } + 20)
        assertTrue(compose.onAllNodesWithText(REASON, useUnmergedTree = true).fetchSemanticsNodes().any { it.boundsInRoot.center.y in row.boundsInRoot.top..row.boundsInRoot.bottom })
    }

    // A hold ends as the finger lifts, whatever became of its row

    @Test(timeout = TIMEOUT_MS)
    fun aHeldSongWhoseListAnotherFingerScrollsAwayLandsWhereItWasHeldAndTheListStandsAfterIt() {
        val before = queue(120, page = false).items.map { it.uid }
        val list = compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        // Lantern Moss 8 held two rows up, then the list goes far off.
        val from = handle("Lantern Moss 8.mp3").fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { down(from) }
        repeat(25) { compose.onRoot().performTouchInput { moveBy(Offset(0f, -QUEUE_ROW.toPx() / 10)) } }
        list.performScrollToIndex(90)
        compose.onRoot().performTouchInput { up() }
        settle()
        assertEquals(before.toMutableList().apply { add(5, removeAt(7)) }, uids())
        // Back in the top edge with no finger on it, the row scrolls nothing.
        scrollTo("Lantern Moss 8.mp3")
        val stood = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        compose.mainClock.advanceTimeBy(2_000)
        settle()
        assertEquals(stood, list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aHeldSongWhoseListAnotherFingerScrollsUnderItStaysThereAsTheFirstOneMovesOn() {
        queue(120, page = false)
        val core = PlayerGraph.core(compose.activity)
        val book = core.book.value
        val title = "Lantern Moss 48.mp3"
        // Else the first finger has just moved the song a place and back, between two frames.
        for (still in listOf(true, false)) {
            list().performScrollToIndex(43)
            settle()
            val root = compose.onRoot()
            val from = handle(title).fetchSemanticsNode().boundsInRoot.center
            fun move(rows: Float) = root.performTouchInput { moveBy(Offset(0f, QUEUE_ROW.toPx() * rows)) }
            compose.mainClock.autoAdvance = false
            root.performTouchInput { down(from) }
            repeat(4) { step { move(-0.1f) } }
            if (!still) step {
                root.performTouchInput {
                    moveBy(Offset(0f, -QUEUE_ROW.toPx() / 2), delayMillis = 0)
                    moveBy(Offset(0f, QUEUE_ROW.toPx() / 2), delayMillis = 0)
                }
            }
            step { list().performScrollToIndex(48) }
            val tops = (0..12).map {
                step { if (it > 0) move(-0.1f) }
                handle(title).fetchSemanticsNode().positionInRoot.y
            }
            root.performTouchInput { up() }
            compose.mainClock.autoAdvance = true
            settle()
            assertTrue("still $still: $tops", tops.zipWithNext().all { (one, next) -> abs(next - one) < 30 })
            compose.runOnUiThread { core.change { book } }
            settle()
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aFingerMovingASongAnotherOneHasScrolledOutOfSightLeavesTheListWhereItIs() {
        val before = queue(120, page = false).items.map { it.uid }
        val from = handle("Lantern Moss 8.mp3").fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { down(from) }
        repeat(25) { compose.onRoot().performTouchInput { moveBy(Offset(0f, -QUEUE_ROW.toPx() / 10)) } }
        // Its last move a place and back, between two frames.
        compose.mainClock.autoAdvance = false
        step {
            compose.onRoot().performTouchInput {
                moveBy(Offset(0f, -QUEUE_ROW.toPx()), delayMillis = 0)
                moveBy(Offset(0f, QUEUE_ROW.toPx()), delayMillis = 0)
            }
        }
        compose.mainClock.autoAdvance = true
        list().performScrollToIndex(90)
        val stood = stands()
        repeat(10) { compose.onRoot().performTouchInput { moveBy(Offset(0f, -QUEUE_ROW.toPx() / 10)) } }
        settle()
        assertEquals(stood, stands())
        compose.onRoot().performTouchInput { up() }
        settle()
        assertEquals(before.toMutableList().apply { add(4, removeAt(7)) }, uids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongHeldAtTheQueueSheetsEdgesByATremblingFingerRidesItToItsEndAndBackToItsStart() {
        val before = queue(120, page = false).items.map { it.uid }
        holdAtEdge("Lantern Moss 2.mp3", bottom = true, ms = 24_000, tremble = 24f)
        assertEquals(before - before[1] + before[1], uids())
        holdAtEdge("Lantern Moss 2.mp3", bottom = false, ms = 24_000, tremble = 24f)
        assertEquals(listOf(before[1]) + (before - before[1]), uids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongPassedByTheHeldOneSlidesOutOfItsWay() {
        queue(120, page = false)
        // With the list at its start, then with the held song the first in sight.
        slidesOutOfItsWay("Lantern Moss 3.mp3", "Lantern Moss 4.mp3", first = 0)
        slidesOutOfItsWay("Lantern Moss 43.mp3", "Lantern Moss 44.mp3", first = 43)
    }

    @Test(timeout = TIMEOUT_MS)
    fun anAutoplaySongPassedByAnotherSlidesOutOfItsWay() {
        autoplayQueue(Dp.Unspecified)
        slidesOutOfItsWay("Paper Kite 5.mp3", "Paper Kite 6.mp3", first = 26)
    }

    /** With the item [first] at the list's top, [held] taken a row down: [passed] goes up into its place, seen on the way. */
    private fun slidesOutOfItsWay(held: String, passed: String, first: Int) {
        val row = with(compose.density) { QUEUE_ROW.toPx() }
        list().performScrollToIndex(first)
        settle()
        val was = handle(passed).fetchSemanticsNode().positionInRoot.y
        val from = handle(held).fetchSemanticsNode().boundsInRoot.center
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(from) }
        val seen = (1..30).map {
            step { if (it <= 10) compose.onRoot().performTouchInput { moveBy(Offset(0f, QUEUE_ROW.toPx() / 10)) } }
            handle(passed).fetchSemanticsNode().positionInRoot.y
        }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(was - row, handle(passed).fetchSemanticsNode().positionInRoot.y, 1f)
        assertTrue("$held: $seen", seen.count { it > was - row + 9 && it < was - 9 } > 3)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theListStandsAsASongLetGoMidRideSettles() {
        queue(300, page = false)
        val core = PlayerGraph.core(compose.activity)
        val book = core.book.value
        // Up from the top and down from the foot, several lengths of ride: the last step of some passes a song, or two.
        for ((song, toward) in listOf(200 to -1, 212 to 1)) for (frames in 40..49) {
            val title = "Lantern Moss $song.mp3"
            compose.runOnUiThread { core.change { book } }
            settle()
            list().performScrollToIndex(200)
            settle()
            val stood = stands()
            val from = handle(title).fetchSemanticsNode().boundsInRoot.center
            compose.mainClock.autoAdvance = false
            compose.onRoot().performTouchInput { down(from) }
            repeat(6) { step { compose.onRoot().performTouchInput { moveBy(Offset(0f, toward * viewConfiguration.touchSlop / 2)) } } }
            repeat(frames) { step {} }
            // The ride has it 20 songs on or more: each counts 500 there.
            val rode = (stands() - stood) * toward
            assertTrue("$title, $frames frames: $rode", rode > 10_000f)
            liftedAndStands("$title, $frames frames")
            val went = (uids().indexOf(song.toLong()) - (song - 1)) * toward
            assertTrue("$title, $frames frames: $went", went > 20)
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun theSameSongLiftedAgainWhileItSettlesStaysInHand() {
        val before = queue(8, page = false).items.map { it.uid }
        fun moves(times: Int) = handle("Lantern Moss 2.mp3").performTouchInput { repeat(times) { moveBy(Offset(0f, QUEUE_ROW.toPx() / 10)) } }
        compose.mainClock.autoAdvance = false
        handle("Lantern Moss 2.mp3").performTouchInput { down(center) }
        moves(25)
        handle("Lantern Moss 2.mp3").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(48)
        handle("Lantern Moss 2.mp3").performTouchInput { down(center) }
        moves(5)
        // Past the first drop's settling.
        compose.mainClock.advanceTimeBy(400)
        // As far as two places take, less than half a row over: px lost to the first drop's settling are a place lost.
        moves(14)
        handle("Lantern Moss 2.mp3").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals(before.toMutableList().apply { add(5, removeAt(1)) }, uids())
    }

    // The Camp queue (v4.3, the owner: "this should be draggable like the regular queue list"); the host's on its Timeline (tl3)

    @Test(timeout = TIMEOUT_MS)
    fun theCampQueueGivesTheHostAHandleOnEachNextSongInPlaceOfTheUpArrowAndAOneLineTitle() {
        campQueue(host = true)
        // The song playing stays first: it has no handle.
        handle("Lantern Moss 1").assertDoesNotExist()
        for (title in listOf("Lantern Moss 2", "Lantern Moss 3", LONG)) {
            val handle = handle(title).getUnclippedBoundsInRoot()
            assertEquals(48.dp, handle.width)
            assertTrue("$title: ${handle.right} ${compose.onNodeWithText(title).getUnclippedBoundsInRoot().left}", handle.right <= compose.onNodeWithText(title).getUnclippedBoundsInRoot().left)
            compose.onNodeWithContentDescription("Move $title up").assertDoesNotExist()
        }
        // The title has its room back: one line, cut at its end, as on the queue's rows.
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(LONG, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertEquals(1, results.single().lineCount)
        compose.onNodeWithText(sharedWords("camp_ran_out_text")).assertDoesNotExist()
    }

    @Test(timeout = TIMEOUT_MS)
    fun theHostsCampQueueShowsTheSongItsTapWaitsForFirst() {
        // Council round 4 (P3): through a move's wait the Camp queue showed the song still playing first, and the song to
        // come under it. On the Timeline (tl3): a tap on a song not read yet holds it, first.
        campQueue(host = true, unread = true)
        compose.onNodeWithText("Lantern Moss 3").performClick()
        settle()
        assertEquals(listOf(3L, 4L, 5L, 6L), ids())
        compose.onNodeWithText("Lantern Moss 3").assertExists()
        handle("Lantern Moss 3").assertDoesNotExist()
        compose.onNodeWithText("Lantern Moss 1").assertDoesNotExist()
        compose.onNodeWithText("Lantern Moss 2").assertDoesNotExist()
        handle("Lantern Moss 4").assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampMemberSeesTheCampQueueInTheHostsOrderWithNoHandleAndNoControls() {
        campQueue(host = false, next = listOf(3, 2, 4))
        assertTrue(compose.onAllNodes(hasContentDescriptionPrefix("Move ")).fetchSemanticsNodes().isEmpty())
        for (title in listOf("Lantern Moss 1", "Lantern Moss 2")) compose.onNodeWithContentDescription(sharedWords("camp_take_out", title)).assertDoesNotExist()
        val tops = listOf("Lantern Moss 1", "Lantern Moss 3", "Lantern Moss 2", "Lantern Moss 4").map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithText(sharedWords("camp_ran_out_text")).assertDoesNotExist()
    }

    @Test(timeout = TIMEOUT_MS)
    fun theHostsCampQueueListsEverySongToComeAndATapOnTheFortiethPlaysItForEveryone() {
        campQueue(host = true, count = 40)
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Lantern Moss 40"))
        compose.onNodeWithText("Lantern Moss 40").performClick()
        settle()
        assertEquals(listOf(40L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun theHostTakesTheSongPlayingOutOfItsCampQueueAndTheNextOnePlaysForEveryone() {
        campQueue(host = true)
        compose.onNodeWithContentDescription(sharedWords("camp_take_out", "Lantern Moss 1")).performClick()
        settle()
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aDragOnTheCampQueuesHandleMovesTheSongInTheHostsQueueAtOnce() {
        campQueue(host = true)
        handle("Lantern Moss 2").performTouchInput {
            down(center)
            repeat(25) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
            up()
        }
        settle()
        assertEquals(listOf(1L, 3L, 4L, 2L, 5L, 6L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampQueueSongDraggedDownAndHeldStillIsMovedAndItsSheetStaysWhereItIs() {
        campQueue(host = true)
        fun title() = compose.onNodeWithText(sharedWords("camp_queue_title")).getUnclippedBoundsInRoot().top
        val rest = title()
        handle("Lantern Moss 2").performTouchInput {
            down(center)
            repeat(25) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
            advanceEventTime(300)
        }
        compose.waitForIdle()
        assertEquals("under the finger", rest, title())
        handle("Lantern Moss 2").performTouchInput { up() }
        settle()
        assertEquals(rest, title())
        assertEquals(listOf(1L, 3L, 4L, 2L, 5L, 6L), ids())
    }

    /** A member's Camp queue of [songs] pulled 240 dp by Add a song, which the host takes away under the finger, is closed after the lift; if it [follows], it stays under the finger till then, also as that moves on. */
    private fun closesByAddASongTakenAway(songs: Int, follows: Boolean) {
        var open by mutableStateOf(true)
        campQueue(host = false, next = (2..songs).toList()) { if (open) CampSheetsHost(CampSheet.Queue) { open = false } }
        val view = HuddleGraph.camp(compose.activity).view.value
        fun adds(may: Boolean) = camp(view.copy(state = checkNotNull(view.state).copy(membersAdd = may)))
        fun top() = compose.onAllNodesWithTag(SHEET_HANDLE_TAG).fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y
        adds(true)
        settle()
        val add = compose.onNodeWithText(sharedWords("camp_add_song")).fetchSemanticsNode().boundsInRoot.center.y
        val scrim = compose.onNodeWithContentDescription("Close sheet")
        if (songs > 10) compose.onNode(hasScrollToIndexAction()).performScrollToIndex(5)
        scrim.performTouchInput { down(Offset(centerX, add)) }
        repeat(30) {
            scrim.performTouchInput { moveBy(Offset(0f, 8.dp.toPx())) }
            compose.waitForIdle()
        }
        val pulled = checkNotNull(top())
        adds(false)
        settle()
        compose.onNodeWithText(sharedWords("camp_add_song")).assertDoesNotExist()
        if (follows) {
            assertEquals("under the finger", pulled, top())
            scrim.performTouchInput { moveBy(Offset(0f, 40.dp.toPx())) }
            compose.waitForIdle()
            assertEquals("follows it on", pulled + with(compose.density) { 40.dp.toPx() }, checkNotNull(top()), 1f)
        }
        scrim.performTouchInput {
            advanceEventTime(300)
            up()
        }
        settle()
        compose.mainClock.advanceTimeBy(2_000)
        settle()
        assertEquals("closed", false to null, open to top())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampQueueScrolledDownPulledByAddASongThatIsTakenAwayMeanwhileCloses() = closesByAddASongTakenAway(songs = 40, follows = true)

    /** A control: its card gets smaller, and Material itself puts away a sheet pulled this far, under the finger. */
    @Test(timeout = TIMEOUT_MS)
    fun aShortCampQueuePulledByAddASongThatIsTakenAwayMeanwhileCloses() = closesByAddASongTakenAway(songs = 3, follows = false)

    @Test(timeout = TIMEOUT_MS)
    fun aSongHeldAtTheCampQueuesEdgesRidesItToItsEndAndBackUnderTheSongPlaying() {
        campQueue(host = true, count = 60)
        holdAtEdge("Lantern Moss 2", bottom = true)
        assertEquals((1L..60L) - 2L + 2L, ids())
        holdAtEdge("Lantern Moss 2", bottom = false)
        assertEquals((1L..60L).toList(), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun theCampQueuesSongPlayingNeverMovesAndNoSongGoesAboveIt() {
        campQueue(host = true)
        // Lantern Moss 3 dragged four rows up stops under the song playing.
        handle("Lantern Moss 3").performTouchInput {
            down(center)
            repeat(40) { moveBy(Offset(0f, -CAMP_ROW.toPx() / 10)) }
            up()
        }
        settle()
        assertEquals(listOf(1L, 3L, 2L, 4L, 5L, 6L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aDragDownOnACampQueueRowsWordsStillDragsTheSheetAndMovesNoSong() {
        campQueue(host = true)
        val title = { compose.onNodeWithText(sharedWords("camp_queue_title")).getUnclippedBoundsInRoot().top }
        val top = title()
        compose.onNodeWithText("Lantern Moss 3").performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
        }
        compose.waitForIdle()
        assertTrue("the sheet follows the finger: ${title()} after $top", title() > top)
        compose.onNodeWithText("Lantern Moss 3").performTouchInput { up() }
        settle()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), ids())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test(timeout = TIMEOUT_MS)
    fun talkBackMovesACampQueueSongUpAndDownUnderTheSongPlaying() {
        campQueue(host = true)
        handle("Lantern Moss 2").onParent().performCustomAccessibilityActionWithLabel(sharedWords("queue_move_down"))
        settle()
        assertEquals(listOf(1L, 3L, 2L, 4L, 5L, 6L), ids())
        // The first next song has no Move up: above it is the song playing.
        val actions = handle("Lantern Moss 3").onParent().fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
        assertEquals(listOf(sharedWords("queue_move_down")), actions)
        handle("Lantern Moss 2").onParent().performCustomAccessibilityActionWithLabel(sharedWords("queue_move_up"))
        settle()
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongThatComesToPlayDuringACampQueueDragStaysPlayingAndTheHeldSongStaysUnderIt() {
        campQueue(host = true)
        // Lantern Moss 3 held and moved a row and a half down; meanwhile Lantern Moss 2 comes to play.
        handle("Lantern Moss 3").performTouchInput {
            down(center)
            repeat(15) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
        }
        runBlocking { assertTrue(HuddleGraph.camp(compose.activity).pick(2L)) }
        compose.waitForIdle()
        // Lantern Moss 2 shows as the song playing at once, the drag still held: no handle and no tap that plays it.
        val plays = { title: String -> compose.onAllNodes(SemanticsMatcher("plays $title") { it.config.getOrNull(SemanticsActions.OnClick)?.label == sharedWords("camp_play_row", title) }).fetchSemanticsNodes().isNotEmpty() }
        handle("Lantern Moss 2").assertDoesNotExist()
        assertFalse("Lantern Moss 2 plays on a tap", plays("Lantern Moss 2"))
        assertTrue(plays("Lantern Moss 4"))
        // Dragged four rows up, it stops under the song playing now, and lands there: where it was.
        handle("Lantern Moss 3").performTouchInput {
            repeat(40) { moveBy(Offset(0f, -CAMP_ROW.toPx() / 10)) }
            up()
        }
        settle()
        assertEquals(listOf(2L, 3L, 4L, 5L, 6L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampQueueSongHeldAtTheFootAsTheSongPlayingEndsStillLandsLast() {
        campQueue(host = true)
        handle("Lantern Moss 3").performTouchInput {
            down(center)
            repeat(15) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
        }
        runBlocking { assertTrue(HuddleGraph.camp(compose.activity).pick(2L)) }
        compose.waitForIdle()
        handle("Lantern Moss 3").performTouchInput {
            repeat(40) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
            up()
        }
        settle()
        assertEquals(listOf(2L, 4L, 5L, 6L, 3L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampQueueSongAtRestStaysOutOfSightWhereAnotherFingerScrollsItsList() {
        campQueue(host = true, count = 60)
        val camp = HuddleGraph.camp(compose.activity)
        list().performScrollToIndex(30)
        settle()
        val node = handle("Lantern Moss 34").fetchSemanticsNode()
        val root = compose.onAllNodes(isRoot())[compose.onAllNodes(isRoot()).fetchSemanticsNodes().indexOfFirst { it.root === node.root }]
        val from = node.boundsInRoot.center
        compose.mainClock.autoAdvance = false
        root.performTouchInput { down(from) }
        // Its last move passes the next song; then it rests.
        repeat(4) { step { root.performTouchInput { moveBy(Offset(0f, CAMP_ROW.toPx() / 4)) } } }
        repeat(5) { step {} }
        step { list().performScrollToIndex(ids().lastIndex) }
        repeat(3) { step {} }
        val stood = stands()
        val line = Camp::class.java.getDeclaredField("line").apply { isAccessible = true }.get(camp) as Timeline
        runBlocking { camp.putLine(line.copy(entries = line.entries + Timeline.Entry(61, CardSong("Tide Bell", "Made-up Band", null, 600_000), "h-61"), nextId = 62), emptyMap()) }
        repeat(5) { step { shadowOf(Looper.getMainLooper()).idle() } }
        val added = stands()
        // The finger that holds it moves again.
        repeat(5) { step { root.performTouchInput { moveBy(Offset(0f, 2f)) } } }
        val moved = stands()
        root.performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        assertTrue("$stood", stood > 8_000f)
        assertEquals(listOf(stood, stood), listOf(added, moved))
        assertEquals((1L..61L) - 34L - 35L, ids() - 34L - 35L)
        assertTrue(ids().indexOf(34L) > ids().indexOf(35L))
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampQueueSongPassesTheNextOneHalfwayToItsPlaceTheGapBetweenThemCounted() {
        campQueue(host = true)
        val row = handle("Lantern Moss 3").fetchSemanticsNode().parent!!.size.height
        val place = handle("Lantern Moss 4").fetchSemanticsNode().positionInRoot.y - handle("Lantern Moss 3").fetchSemanticsNode().positionInRoot.y
        assertTrue("$row, $place", place > row + 9)
        // A few px short of halfway to the next place, then as many over it.
        for ((over, order) in listOf(-3f to listOf(1L, 2L, 3L, 4L, 5L, 6L), 3f to listOf(1L, 2L, 4L, 3L, 5L, 6L))) {
            handle("Lantern Moss 3").performTouchInput {
                down(center)
                repeat(10) { moveBy(Offset(0f, (viewConfiguration.touchSlop + place / 2 + over) / 10)) }
                up()
            }
            settle()
            assertEquals("$over", order, ids())
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampQueueSongTakenOutWhileItIsHeldLeavesNoHoldBehind() {
        campQueue(host = true)
        val from = handle("Lantern Moss 3").fetchSemanticsNode().boundsInRoot.center
        val sheet = handle("Lantern Moss 3").fetchSemanticsNode().root!!
        val root = compose.onAllNodes(isRoot()).let { roots -> roots[roots.fetchSemanticsNodes().indexOfFirst { it.root === sheet }] }
        root.performTouchInput {
            down(from)
            repeat(15) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
        }
        val camp = HuddleGraph.camp(compose.activity)
        runBlocking { assertTrue(camp.remove(3L, now = false)) }
        compose.waitForIdle()
        root.performTouchInput { up() }
        settle()
        // A song a friend adds then shows, in the queue's own order.
        val line = Camp::class.java.getDeclaredField("line").apply { isAccessible = true }.get(camp) as Timeline
        runBlocking { camp.putLine(line.copy(entries = line.entries + Timeline.Entry(7L, CardSong("Lantern Moss 7", "Made-up Band", null, 600_000), "h-7"), nextId = 8), emptyMap()) }
        settle()
        handle("Lantern Moss 7").assertExists()
        assertEquals(listOf(1L, 2L, 4L, 5L, 6L, 7L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun songsAddedToTheCampDuringADragLetItGoOnPastTheRowsItStartedWithAndJoinUnderThem() {
        campQueue(host = true)
        handle("Lantern Moss 3").performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
        }
        // A friend adds four songs meanwhile: the queue is longer than the rows the drag started with.
        val camp = HuddleGraph.camp(compose.activity)
        val line = Camp::class.java.getDeclaredField("line").apply { isAccessible = true }.get(camp) as Timeline
        runBlocking { camp.putLine(line.copy(entries = line.entries + (7..10).map { Timeline.Entry(it.toLong(), CardSong("Lantern Moss $it", "Made-up Band", null, 600_000), "h-$it") }, nextId = 11), emptyMap()) }
        compose.waitForIdle()
        handle("Lantern Moss 3").performTouchInput {
            repeat(80) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
            up()
        }
        settle()
        // It lands under the last row it was dragged past; the added songs stay after it.
        assertEquals(listOf(1L, 2L, 4L, 5L, 6L, 3L, 7L, 8L, 9L, 10L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampQueueTakeOutDuringADragAndAPlayAfterItActOnTheirOwnSongs() {
        campQueue(host = true)
        val density = compose.activity.resources.displayMetrics.density
        // Fingers placed from the sheet's title, which stays where it is.
        val title = compose.onNodeWithText(sharedWords("camp_queue_title")).getUnclippedBoundsInRoot()
        fun from(bounds: androidx.compose.ui.unit.DpRect) = Offset(((bounds.left + bounds.right) / 2 - title.left).value * density, ((bounds.top + bounds.bottom) / 2 - title.top).value * density)
        val grip = from(handle("Lantern Moss 3").getUnclippedBoundsInRoot())
        val out = from(compose.onNodeWithContentDescription(sharedWords("camp_take_out", "Lantern Moss 2")).getUnclippedBoundsInRoot())
        compose.onNodeWithText(sharedWords("camp_queue_title")).performTouchInput {
            // Lantern Moss 3 held a row and a half down (shown under Lantern Moss 4), and another finger takes Lantern Moss 2,
            // above it, out: every place under it moves up one.
            down(0, grip)
            repeat(15) { moveBy(0, Offset(0f, CAMP_ROW.toPx() / 10)) }
            down(1, out)
            up(1)
            up(0)
        }
        settle()
        // Lantern Moss 3 lands under Lantern Moss 4, not a place too far (the places it was lifted from).
        assertEquals(listOf(1L, 4L, 3L, 5L, 6L), ids())
        // A tap on a row after the drag plays that song.
        compose.onNodeWithText("Lantern Moss 5").performClick()
        settle()
        assertEquals(listOf(5L, 6L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aTapOnACampQueueSongWhileAnotherIsHeldPlaysTheSongTapped() {
        campQueue(host = true)
        // Lantern Moss 3 held under Lantern Moss 4, which shows in its place.
        handle("Lantern Moss 3").performTouchInput {
            down(center)
            repeat(15) { moveBy(Offset(0f, CAMP_ROW.toPx() / 10)) }
        }
        settle()
        compose.onNode(SemanticsMatcher("plays Lantern Moss 4") { it.config.getOrNull(SemanticsActions.OnClick)?.label == sharedWords("camp_play_row", "Lantern Moss 4") }).performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(listOf(4L, 5L, 6L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampQueueTakeOutOnASongDraggedAboveTheOneThatCameToPlayTakesThatSongOut() {
        campQueue(host = true)
        val takeOut = { title: String -> compose.onNodeWithContentDescription(sharedWords("camp_take_out", title)) }
        // Lantern Moss 4 held and dragged above Lantern Moss 2; meanwhile Lantern Moss 2 comes to play.
        handle("Lantern Moss 4").performTouchInput {
            down(center)
            repeat(25) { moveBy(Offset(0f, -CAMP_ROW.toPx() / 10)) }
        }
        runBlocking { assertTrue(HuddleGraph.camp(compose.activity).pick(2L)) }
        compose.waitForIdle()
        // The song playing is the first row drawn, the held song under it (u3-21).
        assertTrue(compose.onNodeWithText("Lantern Moss 2").getUnclippedBoundsInRoot().top < compose.onNodeWithText("Lantern Moss 4").getUnclippedBoundsInRoot().top)
        // Lantern Moss 4's Take out takes it out, and skips nothing.
        takeOut("Lantern Moss 4").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(listOf(2L, 3L, 5L, 6L), ids())
        compose.onNodeWithText(sharedWords("camp_queue_title")).performTouchInput { up() }
        // The song playing's Take out plays the next one for everyone.
        takeOut("Lantern Moss 2").performSemanticsAction(SemanticsActions.OnClick)
        settle()
        assertEquals(listOf(3L, 5L, 6L), ids())
    }

    private fun hasContentDescriptionPrefix(prefix: String) = SemanticsMatcher("starts with $prefix") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith(prefix) } }

    /**
     * The Camp queue sheet ([CampSheetsHost]): for the [host], its Camp on its Timeline (tl3) of made-up songs Lantern Moss 1
     * to [count] (the sixth with a long name, each its entry id), playing from the first, the third not read yet when
     * [unread]; for a member, the Camp's state with the first song playing and the songs at [next] after it.
     */
    @Test(timeout = TIMEOUT_MS)
    fun theHostsCampQueueThatRanOutSaysToAddASongUnderItsLastOne() {
        campQueue(host = true, count = 1, ranOut = true)
        val line = compose.onNodeWithText(sharedWords("camp_ran_out_text")).getUnclippedBoundsInRoot()
        assertTrue(compose.onNodeWithText("Lantern Moss 1").getUnclippedBoundsInRoot().bottom <= line.top)
        assertTrue(line.bottom <= compose.onNodeWithText(compose.activity.getString(R.string.camp_add_song)).getUnclippedBoundsInRoot().top)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theHostsCampQueueShowsTheSongPlayingByTheSharedClockOnceTheOneItSentEndedOnItsOwn() {
        // Lantern Moss 1 ended half a second ago, with no send since: Lantern Moss 2 plays, the first row, with no handle.
        campQueue(host = true, count = 3, positionMs = 600_500)
        compose.onNodeWithText("Lantern Moss 1").assertDoesNotExist()
        compose.onNodeWithText("Lantern Moss 2").assertExists()
        handle("Lantern Moss 2").assertDoesNotExist()
        handle("Lantern Moss 3").assertExists()
        assertEquals(listOf(2L, 3L), ids())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aMembersCampQueueShowsTheSongPlayingByTheClockOnceTheOneTheHostSentEndedOnItsOwn() {
        campQueue(host = false, positionMs = 600_500)
        compose.onNodeWithText("Lantern Moss 1").assertDoesNotExist()
        val playing = compose.onNodeWithText("Lantern Moss 2").getUnclippedBoundsInRoot()
        assertTrue(playing.top < compose.onNodeWithText("Lantern Moss 3").getUnclippedBoundsInRoot().top)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theHostsCampQueueSaysItRanOutOnceItsLastSongEndedOnItsOwn() {
        campQueue(host = true, count = 1, positionMs = 600_500)
        compose.onNodeWithText(sharedWords("camp_ran_out_text")).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun aTapsAnswerTheViewHeldWhileTheAppWasAwayIsNotSaidWhenItComesBackAndAFreshOneIs() {
        campQueue(host = true) { CampHost() }
        val camp = HuddleGraph.camp(compose.activity)
        val hosting = camp.view.value
        val now = camp.serverNow()!!
        // Answered two minutes ago, shown only now that the app is back: nothing is said.
        camp(hosting.copy(answer = Timeline.Answer(now - 120_000, Timeline.Outcome.GONE)))
        settle()
        assertEquals(null, toasts.current)
        // Answered just now: said.
        camp(hosting.copy(answer = Timeline.Answer(now, Timeline.Outcome.LAST)))
        compose.waitUntil { toasts.current != null }
        assertEquals(sharedWords("camp_tap_last", "Wren"), toasts.current?.toast?.text)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theCampQueueInAPageSaysItsMessagesInThePagesPlaceNotOverAddASong() {
        // The host's copy's page shows the Camp queue in place (u3-23): no slot of its own over its button.
        campQueue(host = true) {
            Box(Modifier.fillMaxSize()) {
                ToastSlot(Modifier.align(Alignment.BottomCenter))
                CampQueue(onClose = {}, window = false, toasts = false)
            }
        }
        compose.runOnIdle { compose.activity.lifecycleScope.launch { toasts.show(Toast("Back with Wren")) } }
        compose.waitUntil { compose.onAllNodesWithText("Back with Wren").fetchSemanticsNodes().isNotEmpty() }
        val toast = compose.onNodeWithText("Back with Wren").getUnclippedBoundsInRoot()
        assertTrue(toast.top >= compose.onNodeWithText(compose.activity.getString(R.string.camp_add_song)).getUnclippedBoundsInRoot().bottom)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theCampQueueInThePlayersQueuePanelSaysItsMessagesInItsOwnSlotOverAddASong() {
        // The player's Queue panel shows the host's copy as the Camp queue (P-23): its messages over its foot, as the
        // panel's own version says them, never in the player's slot.
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread { core.change { QueueBook().play((1..2).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $it.mp3") }, 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), now = 1).book } }
        campQueue(host = true) {
            Box(Modifier.fillMaxSize()) {
                ToastSlot(Modifier.align(Alignment.BottomCenter))
                QueueSheet(onClose = {})
            }
        }
        compose.runOnIdle { compose.activity.lifecycleScope.launch { toasts.show(Toast("Wren's song out")) } }
        compose.waitUntil { compose.onAllNodesWithText("Wren's song out").fetchSemanticsNodes().isNotEmpty() }
        val toast = compose.onNodeWithText("Wren's song out").getUnclippedBoundsInRoot()
        assertTrue(toast.bottom <= compose.onNodeWithText(compose.activity.getString(R.string.camp_add_song)).getUnclippedBoundsInRoot().top)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aLongCampQueuesLastButtonsStandClearOfAMessage() {
        lastButtonsClearOfAMessage(count = 30)
    }

    @Test(timeout = TIMEOUT_MS)
    @Config(fontScale = 1.5f)
    fun aLongCampQueuesLastButtonsStandClearOfAMessageInLargeWords() {
        assertTrue(lastButtonsClearOfAMessage(count = 30) > TOAST_HEIGHT)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aShortCampQueuesLastButtonsStandClearOfAMessage() {
        lastButtonsClearOfAMessage(count = 2)
    }

    @Test(timeout = TIMEOUT_MS)
    @Config(fontScale = 1.5f)
    fun aShortCampQueuesLastButtonsStandClearOfAMessageInLargeWords() {
        assertTrue(lastButtonsClearOfAMessage(count = 2) > TOAST_HEIGHT)
    }

    /**
     * The host's Camp queue of [count] songs: its last row under a message, and its list short of Add a song by the 12 dp
     * every sheet's content ends with and the button's own 8. Gives the message's height.
     */
    private fun lastButtonsClearOfAMessage(count: Int): Dp {
        campQueue(host = true, count = count)
        val takeOut = sharedWords("camp_take_out", "Lantern Moss $count")
        // Its title and who controls it, then the songs.
        val message = messageOverTheEnd(count + 1, takeOut)
        val list = compose.onNode(hasScrollToIndexAction()).getUnclippedBoundsInRoot()
        val add = compose.onNodeWithText(compose.activity.getString(R.string.camp_add_song)).getUnclippedBoundsInRoot()
        assertEquals("the list to ${list.bottom}, Add a song from ${add.top}", 20f, (add.top - list.bottom).value, 0.5f)
        compose.onNodeWithContentDescription(takeOut).performTouchInput { click() }
        settle()
        assertEquals((1L until count).toList(), ids())
        return message.height
    }

    @Test(timeout = TIMEOUT_MS)
    fun theQueueSheetsLastButtonsStandClearOfAMessage() {
        queueSheetsLastButtonsClearOfAMessage()
    }

    @Test(timeout = TIMEOUT_MS)
    @Config(fontScale = 1.5f)
    fun theQueueSheetsLastButtonsStandClearOfAMessageInLargeWords() {
        assertTrue(queueSheetsLastButtonsClearOfAMessage() > TOAST_HEIGHT)
    }

    /** The player's Queue sheet of 30 songs: its last row under a message. Gives the message's height. */
    private fun queueSheetsLastButtonsClearOfAMessage(): Dp {
        queue(30, page = false)
        val more = sharedWords("queue_song_more", "Lantern Moss 30.mp3")
        // Its head, then the songs.
        val message = messageOverTheEnd(30, more)
        compose.onNodeWithContentDescription(more).performTouchInput { click() }
        settle()
        compose.onNodeWithText(sharedWords("queue_remove")).assertExists()
        return message.height
    }

    /**
     * The open list scrolled to its [last] row, then a message over it: that row, whose [button] names it, stays where it was
     * and ends above the message, so a tap meant for it never lands on Undo. Gives where the message is.
     */
    private fun messageOverTheEnd(last: Int, button: String): DpRect {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(last)
        settle()
        fun row() = compose.onNodeWithContentDescription(button).onParent().getUnclippedBoundsInRoot()
        val before = row()
        assertTrue("the row's height ${before.height}", before.height in 60.dp..100.dp)
        compose.runOnIdle { compose.activity.lifecycleScope.launch { toasts.show(Toast("Back with Wren", action = "Undo")) } }
        compose.waitUntil(TIMEOUT_MS / 4) { compose.onAllNodesWithText("Back with Wren").fetchSemanticsNodes().isNotEmpty() }
        settle()
        val message = compose.onNodeWithText("Back with Wren").getUnclippedBoundsInRoot()
        assertEquals("the last row as the message comes", before, row())
        assertTrue("$button: its row to ${before.bottom}, the message from ${message.top}", before.bottom <= message.top)
        return message
    }

    @Test(timeout = TIMEOUT_MS)
    fun everyWayTheHostEditsOrPlaysFromItsCampQueueGoesToTheCampOrAsksFirstNeverToItsOwnCopy() {
        // camp-timeline/host-edit-paths.md (u3 fix 2 and 3), a row each: the host's player plays its copy of the Camp queue (the
        // song playing and one next), with Old songs in Recent at its second song.
        val activity = compose.activity
        val core = PlayerGraph.core(activity)
        val connection = PlayerGraph.connection(activity)
        val old = (1..4).map { SongRef("/storage/emulated/0/Music/KJB test/Old songs/Paper Lantern $it.mp3") }
        val olds = QueueSource(SourceKind.FOLDER, "old-songs", "Old songs")
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread {
            core.change {
                val played = QueueBook().play(old, 0, olds, now = 1).book.let { it.jump(it.currentId!!, 1, now = 1).book }
                played.play((1..2).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $it.mp3") }, 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), now = 2).book
            }
        }
        val start = core.book.value
        val copy = start.currentId!!
        val oldId = start.recent.single()
        var page by mutableStateOf<String?>(null)
        var adding by mutableStateOf(false)
        val ui = LibraryUi(LibraryState.Ready(Library.of(emptyList(), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        campQueue(host = true) {
            Box {
                ToastSlot()
                page?.let { QueuePage(Page.Queue(it)) } ?: QueueSheet(onClose = {})
                if (adding) AddToSheet(listOf(old[0]), "Paper Lantern 1", ui, onDismiss = {}) {}
            }
        }
        val hosting = HuddleGraph.camp(activity).view.value
        val own = start.resume(oldId, now = 3).book
        fun state(away: StepOut?, shown: String?) {
            camp(hosting.copy(away = away))
            // As the Camp's follower moves the host between its copy and its own music.
            compose.runOnUiThread { core.campWrite { Switched(if (away == StepOut.OWN) own else start, toRecent = false) } }
            page = shown
            settle()
        }
        val words = { id: Int -> activity.getString(id) }
        fun absent(text: String) = assertTrue(text, compose.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes().isEmpty())
        fun campRows() {
            compose.onNodeWithText("Lantern Moss 3").assertExists()
            compose.onNodeWithContentDescription(sharedWords("camp_take_out", "Lantern Moss 2")).assertExists()
        }
        // A song tapped elsewhere waits for the Camp's sheet with the songs the Camp would take, the player as it was.
        fun asks(songs: List<SongRef>, tap: () -> Unit) {
            compose.runOnUiThread(tap)
            settle()
            val pick = checkNotNull(connection.campPick.value) { "no Camp sheet" }
            connection.picked(play = false)
            assertEquals(songs, campPickSongs(pick))
            assertEquals(start, core.book.value)
        }
        val rows = listOf<Pair<String, () -> Unit>>(
            "B2-B5 the Queue sheet shows the Camp queue" to {
                state(null, null)
                campRows()
            },
            "C1-C5 the copy's page shows the Camp queue, no From the start" to {
                state(null, copy)
                campRows()
                absent(sharedWords("queue_from_start"))
            },
            "C1, C5 away on its own music: the copy's page shows the Camp queue and Rejoin" to {
                state(StepOut.OWN, copy)
                campRows()
                compose.onNodeWithContentDescription(sharedWords("camp_rejoin")).assertExists()
                absent(sharedWords("queue_resume"))
                absent(sharedWords("queue_from_start"))
            },
            "B3-B5, C2-C5 the copy itself takes no remove, move, tap or start" to {
                state(null, null)
                val next = start.current!!.items[1].uid
                compose.runOnUiThread {
                    assertEquals(null, connection.remove(copy, next))
                    connection.move(copy, 1, 0)
                    connection.jump(copy, 1)
                    connection.playFromStart(copy)
                }
                settle()
                assertEquals(start, core.book.value)
            },
            "C4, C5 away on its own music: nor a Resume or a tap" to {
                state(StepOut.OWN, null)
                compose.runOnUiThread {
                    connection.resume(copy)
                    connection.jump(copy, 0)
                }
                settle()
                assertEquals(own, core.book.value)
            },
            "C10 away on its own music: Add to lists no copy of the Camp queue" to {
                state(StepOut.OWN, null)
                val targets = addTargets(connection.queues.value, emptyList(), "camp-1")
                assertTrue("$targets", targets.none { it is AddTarget.Queue && it.queue.camp == "camp-1" })
            },
            "C9 another queue's tap, Resume and From the start ask first, from its place" to {
                state(null, null)
                // A row tap takes its one song to the Camp, as a Library tap does (5.4); Resume and From the start the list.
                asks(listOf(old[2])) { connection.jump(oldId, 2) }
                asks(old.drop(1)) { connection.resume(oldId) }
                asks(old) { connection.playFromStart(oldId) }
            },
            "D2 Shuffle asks first, the Camp taking the songs shuffled" to {
                state(null, null)
                compose.runOnUiThread { connection.shuffle(old, olds) }
                settle()
                val pick = checkNotNull(connection.campPick.value) { "no Camp sheet" }
                connection.picked(play = false)
                assertEquals(old.toSet(), campPickSongs(pick).toSet())
                assertEquals(old.size, campPickSongs(pick).size)
                assertEquals(start, core.book.value)
            },
            "D5 Keep this mood asks first" to {
                state(null, null)
                asks(listOf(old[3])) { connection.keepMood(old[3], olds) }
            },
            "D6 a friend's song asks first" to {
                state(null, null)
                asks(listOf(old[0])) { connection.playAlong(old[0], 0, QueueSource(SourceKind.HUDDLE, "friend:f-auk", "Auk")) }
            },
            "C9 Just for me plays the other queue from the song tapped" to {
                state(null, null)
                compose.runOnUiThread { connection.jump(oldId, 2) }
                settle()
                // Its Play then asks the session's controller: here the service binds to nothing, and the Play is let go.
                shadowOf(activity.application).setComponentNameAndServiceForBindService(ComponentName(activity, PlaybackService::class.java), null)
                compose.runOnUiThread { connection.picked(play = true) }
                settle()
                assertEquals(oldId, core.book.value.currentId)
                assertEquals(2, core.book.value.current!!.index)
            },
            "D8 a bookmark's jump asks first, and Just for me plays its song alone from the mark" to {
                state(null, null)
                asks(listOf(old[1])) { connection.jumpTo(old[1], 30_000) }
                compose.runOnUiThread { connection.jumpTo(old[1], 30_000) }
                settle()
                compose.runOnUiThread { connection.picked(play = true) }
                settle()
                val alone = core.book.value.current!!
                assertEquals(pickedSource("").key, alone.source.key)
                assertEquals(listOf(old[1]), alone.items.map { it.song })
                assertEquals(30_000L, alone.positionMs)
            },
            "D4 Add to has no Add to queue while the copy plays, nor Play next beside Add to the Camp, and the copy takes no add" to {
                state(null, null)
                adding = true
                settle()
                try {
                    compose.onNodeWithText(sharedWords("camp_add"), useUnmergedTree = true).assertExists()
                    // Sense audit M-18: the host's Play next is Camp.add, as Add to the Camp is.
                    absent(words(R.string.lib_play_next))
                    absent(sharedWords("lib_add_to_queue"))
                    absent(sharedWords("lib_add_to_end"))
                } finally {
                    adding = false
                    settle()
                }
                compose.runOnUiThread { assertEquals(null, connection.addToQueue(listOf(old[0]))) }
                settle()
                assertEquals(start, core.book.value)
            },
            "A2, A1 the Queue sheet's X and tap are the Camp's commands" to {
                state(null, null)
                compose.onNodeWithContentDescription(sharedWords("camp_take_out", "Lantern Moss 2")).performClick()
                settle()
                assertEquals(listOf(1L, 3L, 4L, 5L, 6L), ids())
                compose.onNodeWithText("Lantern Moss 4").performClick()
                settle()
                assertEquals(listOf(4L, 5L, 6L), ids())
                assertEquals(start, core.book.value)
            },
        )
        val wrong = rows.mapNotNull { (row, check) -> runCatching(check).exceptionOrNull()?.let { "$row: ${it.message}" } }
        connection.picked(play = false)
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSentToYouPlayTheHostAddsOrPlaysNowInItsCampSaysItsNoteAndClearsNewOnce() {
        // The note follows Add's words as a sentence of its own, and after Play it now alone.
        val activity = compose.activity
        val huddle = HuddleGraph.huddle(activity)
        val cards = listOf(
            ReadCard("c1", "f-wren", opened = false, songs = listOf(song("Music/Made up/Amber Moss.mp3"), song("Music/Made up/Birch Moss.mp3"))),
            ReadCard("c2", "f-wren", opened = false, songs = emptyList(), missing = listOf(CardSong("Cedar Moss", "Made-up Band", null, 600_000))),
        )
        val note = sharedPlural("huddle_cards_skipped", 1, "1")
        campQueue(host = true) { CampAnswerSheets(rememberCampView()) }
        HuddleGraph.camp(activity).attach(CampPlayerFake)
        try {
            for ((pick, said) in listOf(sharedWords("camp_add") to "Added 2 songs to the Camp" + ". " + note, sharedWords("camp_play_now") to note)) {
                val written = huddle.cardsWritten.value
                compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-wren" to "Wren"), "Huddle"), shuffle = false) }
                compose.waitUntil(10_000) { compose.onAllNodes(hasText(pick)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(pick).performClick()
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    toasts.current?.toast?.text == said && huddle.cardsWritten.value == written + 1
                }
                val shown = toasts.current
                compose.mainClock.advanceTimeBy(2_000)
                settle()
                assertSame("one toast after $pick", shown, toasts.current)
                assertEquals("one opened write after $pick", written + 1, huddle.cardsWritten.value)
            }
        } finally {
            HuddleGraph.camp(activity).attach(null)
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSentToYouPlayAndShufflePlayOnTheGraphsPlayer() {
        // u-plan.md U2e: Sent to you plays its cards on UiGraph's player, so the iPhone's page plays on its own.
        val activity = compose.activity
        val played = mutableListOf<Pair<List<SongRef>, Boolean>>()
        val app = AndroidUiGraph(activity, activity.resources, toasts)
        val graph = object : UiGraph by app {
            override val player = object : PlayerUiPort by app.player {
                override fun play(songs: List<SongRef>, start: Int, source: QueueSource) {
                    played += songs to false
                }

                override fun shuffle(songs: List<SongRef>, source: QueueSource) {
                    played += songs to true
                }
            }
        }
        val cards = listOf(ReadCard("c-moss", "f-wren", opened = true, songs = listOf(song("Music/Made up/Amber Moss.mp3"), song("Music/Made up/Birch Moss.mp3"))))
        val source = cardsSource(cards, mapOf("f-wren" to "Wren"), "Huddle")
        compose.runOnUiThread {
            playCards(graph, activity.lifecycleScope, toasts, cards, source, shuffle = false)
            playCards(graph, activity.lifecycleScope, toasts, cards, source, shuffle = true)
        }
        val refs = songsOf(cards).map { it.ref }
        compose.waitForIdleAnyTime()
        assertEquals(listOf(refs to false, refs to true), played)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSentToYouPlayWithNoCampClearsNewOnTheGraphsHuddle() {
        // With no Camp to ask, the play takes New off its cards at once.
        val activity = compose.activity
        val app = AndroidUiGraph(activity, activity.resources, toasts)
        val history = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(app.huddle) as HuddleLog
        val graph = object : UiGraph by app {
            override val player = object : PlayerUiPort by app.player {
                override fun play(songs: List<SongRef>, start: Int, source: QueueSource) = Unit
            }
        }
        val cards = (1..2).map { ReadCard("c-ember-$it", "f-auk", opened = false, songs = listOf(song("Music/Made up/Ember $it.mp3"))) }
        runBlocking { assertTrue(history.keep(cards.mapIndexed { at, card -> Received(card.id, card.friend, 1_000L - at, Card(CardKind.SONG, listOf(CardSong("Ember ${at + 1}", "Made-up Band", null, 600_000)))) }, playsFrom = 0)) }
        try {
            compose.runOnUiThread { playCards(graph, activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-auk" to "Auk"), "Huddle"), shuffle = false) }
            val opened = { runBlocking { history.received("f-auk", 0, 20) }.orEmpty().filter { it.opened }.map { it.id } }
            // Bounded, so cards left New fail by the set below.
            runCatching {
                compose.waitUntil(10_000) {
                    shadowOf(Looper.getMainLooper()).idle()
                    opened().size == 2
                }
            }
            assertEquals(cards.map { it.id }.toSet(), opened().toSet())
        } finally {
            runBlocking { history.forget("f-auk") }
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSentToYouPlaysNoteCountsTheSongComingThroughTheGraphsSongFiles() {
        val activity = compose.activity
        val app = AndroidUiGraph(activity, activity.resources, toasts)
        val ember = CardSong("Made-up Ember", "Made-up Band", null, 200_000)
        val file = SongFile("audio:mp3:" + "e1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 327_680, 1, 9_000_000)
        val graph = object : UiGraph by app {
            override val player = object : PlayerUiPort by app.player {
                override fun play(songs: List<SongRef>, start: Int, source: QueueSource) = Unit
            }
            override val songFiles = object : SongFilesPort by app.songFiles {
                override val cards = MutableStateFlow(mapOf(file.fileId to IncomingFile(file.fileId, "f-auk", ember, file, FileStage.WAITING)))
            }
        }
        val cards = listOf(ReadCard("c-ember", "f-auk", opened = true, songs = listOf(song("Music/Made up/Birch Moss.mp3")), missing = listOf(ember)))
        compose.runOnUiThread { playCards(graph, activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-auk" to "Auk"), "Huddle"), shuffle = false) }
        runCatching { compose.waitUntil(5_000) { toasts.current != null } }
        assertEquals(sharedPlural("huddle_cards_coming", 1), toasts.current?.toast?.text)
    }

    @Test(timeout = TIMEOUT_MS)
    fun playItNowClearsNewOnlyForTheSongsTheCampTakes() {
        // Play it now takes the first CAMP_ADD_MAX songs, so the cards past them keep New: twelve of Wren's cards, a song each.
        val activity = compose.activity
        val huddle = HuddleGraph.huddle(activity)
        val history = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(huddle) as HuddleLog
        val cards = (1..12).map { ReadCard("c-moss-$it", "f-wren", opened = false, songs = listOf(song("Music/Made up/Moss $it.mp3"))) }
        runBlocking { assertTrue(history.keep(cards.mapIndexed { at, card -> Received(card.id, card.friend, 1_000L - at, Card(CardKind.SONG, listOf(CardSong("Moss ${at + 1}", "Made-up Band", null, 600_000)))) }, playsFrom = 0)) }
        campQueue(host = true) { CampAnswerSheets(rememberCampView()) }
        HuddleGraph.camp(activity).attach(CampPlayerFake)
        try {
            compose.runOnIdle { playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, cardsSource(cards, mapOf("f-wren" to "Wren"), "Huddle"), shuffle = false) }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText(sharedWords("camp_play_now"))).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(sharedWords("camp_play_now")).performClick()
            // From the history itself: Huddle's read may wait on its move into the history, which a write from the main
            // thread holds while it resumes there, so blocking the main thread on it never ends.
            val opened = { runBlocking { history.received("f-wren", 0, 20) }.orEmpty().filter { it.opened }.map { it.id } }
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                opened().isNotEmpty()
            }
            assertEquals(cards.take(Messages.CAMP_ADD_MAX).map { it.id }.toSet(), opened().toSet())
        } finally {
            HuddleGraph.camp(activity).attach(null)
            runBlocking { history.forget("f-wren") }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test(timeout = TIMEOUT_MS)
    fun playNextOnAQueueTheHostsCampTakesSaysTheSongOrHowManyWereAdded() {
        // Refused, it says so: QueueUndoTest's playNextOnAQueue tests.
        val activity = compose.activity
        val core = PlayerGraph.core(activity)
        val max = Messages.CAMP_ADD_MAX
        fun songs(name: String, count: Int) = (1..count).map { SongRef("/storage/emulated/0/Music/KJB test/$name/$name $it.mp3") }
        val queues = listOf("Paper Lantern" to 6, "Tide Bell" to 1, "Moon Jar" to 1, "Low Water" to max + 1)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread {
            core.change {
                queues.fold(QueueBook()) { book, (name, count) -> book.play(songs(name, count), 0, QueueSource(SourceKind.FOLDER, name, "$name songs"), now = 1).book }
                    .play(songs("Glass Kite", 2), 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), now = 2).book
            }
        }
        val start = core.book.value
        // Moon Jar's song is in the library, so the message has its title; the others' have their files' names.
        val read = Library.of(listOf(song("Music/KJB test/Moon Jar/Moon Jar 1.mp3", title = "Jar of Moonlight")), Settings())
        campQueue(host = true) {
            val app = LocalUiGraph.current
            val graph = remember(app) {
                object : UiGraph by app {
                    override val player = object : PlayerUiPort by app.player {
                        override val library = MutableStateFlow<Library?>(read)
                    }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) { QueuePage(Page.Queues) }
        }
        HuddleGraph.camp(activity).attach(CampPlayerFake)
        val before = ids()
        try {
            val said = listOf(sharedPlural("camp_added_songs", 6, "6"), sharedWords("camp_added", "Tide Bell 1.mp3"), sharedWords("camp_added", "Jar of Moonlight"), sharedPlural("camp_added_songs", max, "$max"))
            queues.zip(said) { (name, _), words ->
                toasts.current?.dismiss()
                compose.onNodeWithText("$name songs", substring = true).performCustomAccessibilityActionWithLabel(sharedWords("lib_more"))
                settle()
                compose.onNodeWithText(activity.getString(R.string.lib_play_next)).performClick()
                runCatching { compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); toasts.current != null } }
                assertEquals(Toast(words, R.drawable.ic_local_fire_department), toasts.current?.toast)
            }
            val added = queues.flatMap { (name, count) -> (1..minOf(count, max)).map { "$name $it" } }
            assertEquals(added, HuddleGraph.camp(activity).queue().filter { it.first.id !in before }.map { it.first.card.title })
            assertEquals("the queue playing as it was", start, core.book.value)
        } finally {
            HuddleGraph.camp(activity).attach(null)
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCardPlayHeldForTheCampsSheetIsANewPickEvenWhenAnEqualOneWaits() {
        // Two equal taps in a row (P-52): the second is held for the sheet too, so New and the note wait for its answer.
        val activity = compose.activity
        val connection = PlayerGraph.connection(activity)
        val cards = listOf(ReadCard("c-moss-1", "f-wren", opened = false, songs = listOf(song("Music/Made up/Moss 1.mp3"))))
        val source = cardsSource(cards, mapOf("f-wren" to "Wren"), "Huddle")
        campQueue(host = true) {}
        compose.runOnIdle {
            connection.play(songsOf(cards).map { it.ref }, 0, source)
            val first = connection.campPick.value
            playCards(AndroidUiGraph(activity, activity.resources, toasts), activity.lifecycleScope, toasts, cards, source, shuffle = false)
            assertNotSame(first, connection.campPick.value)
            assertTrue("held for the sheet", connection.campPick.value?.ahead != null)
            connection.picked(play = false)
        }
    }

    /** The host's player as a Camp reads it: every song its own, read at once; nothing plays. */
    private object CampPlayerFake : CampPlayer {
        override suspend fun playing(): CampNow? = null
        override suspend fun copy(song: CardSong, hash: String): CampCopy? = null
        override suspend fun campSong(song: SongRef): CampSong = CampSong(CardSong(song.path.substringAfterLast('/').substringBeforeLast('.'), "Made-up Band", null, 600_000), "h-${song.path.hashCode()}")
        override fun control(action: CampAction, positionMs: Long?) = Unit
        override fun playNext(songs: List<SongRef>, play: Boolean) = Unit
        override fun endWith(songs: List<SongRef>, theirs: Set<String>) = Unit
        override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit
        override fun waitingMove(): Pair<Long, Long?>? = null
        override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit
        override fun pick(hash: String, nth: Int) = Unit
        override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun everyWayAMemberEditsOrPlaysFromItsCampCopyGoesToTheCampOrAsksFirstTillItLeaves() {
        // A member's player follows the Camp on its own copy of the Camp queue (the song playing and one next, campNext):
        // the Queue sheet and the copy's page show the Camp queue, and the copy takes none of this phone's own edits.
        val activity = compose.activity
        val core = PlayerGraph.core(activity)
        val connection = PlayerGraph.connection(activity)
        val old = (1..4).map { SongRef("/storage/emulated/0/Music/KJB test/Old songs/Paper Lantern $it.mp3") }
        val olds = QueueSource(SourceKind.FOLDER, "old-songs", "Old songs")
        val made = { at: Int -> SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $at.mp3") }
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread {
            core.campWrite {
                val played = QueueBook().play(old, 0, olds, now = 1).book.let { it.jump(it.currentId!!, 1, now = 1).book }
                Switched(played.play(listOf(made(1), made(2)), 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), now = 2).book, toRecent = false)
            }
        }
        val start = core.book.value
        val copy = start.currentId!!
        val oldId = start.recent.single()
        val own = start.resume(oldId, now = 3).book
        val card = { at: Int -> CardSong("Lantern Moss $at", "Made-up Band", null, 600_000) }
        val state = Message.CampState("s1", 0, "camp-1", 1, System.currentTimeMillis(), 0, true, card(1), "h-1", next = listOf(CampSong(card(2), "h-2")))
        val listening = CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state)
        var page by mutableStateOf<String?>(null)
        var adding by mutableStateOf(false)
        var queues by mutableStateOf(false)
        val ui = LibraryUi(LibraryState.Ready(Library.of(emptyList(), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        // A song's sheet needs the song in the library.
        val listed = LibraryUi(LibraryState.Ready(Library.of(listOf(song("Music/KJB test/Old songs/Paper Lantern 1.mp3")), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        val songSheets = SongSheets()
        camp(listening)
        compose.setContent {
            Shell {
                Box {
                    ToastSlot()
                    if (queues) QueuePage(Page.Queues) else page?.let { QueuePage(Page.Queue(it)) } ?: QueueSheet(onClose = {})
                    if (adding) AddToSheet(listOf(old[0]), "Paper Lantern 1", ui, onDismiss = {}) {}
                    SongSheetsHost(songSheets, listed)
                }
            }
        }
        settle()
        fun state(view: CampView, shown: String?) {
            camp(view)
            compose.runOnUiThread { core.campWrite { Switched(if (view.away == StepOut.OWN) own else start, toRecent = false) } }
            page = shown
            settle()
        }
        val words = { id: Int -> activity.getString(id) }
        fun absent(text: String) = assertTrue(text, compose.onAllNodes(hasText(text) or hasContentDescription(text), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        fun memberRows(vararg titles: String) {
            titles.forEach { compose.onNodeWithText(it).assertExists() }
            titles.forEach { handle(it).assertDoesNotExist() }
            titles.forEach { compose.onNodeWithContentDescription(sharedWords("camp_take_out", it)).assertDoesNotExist() }
        }
        fun refused(book: QueueBook) {
            val next = book.queue(copy)!!.items.last().uid
            compose.runOnUiThread {
                assertEquals(null, connection.remove(copy, next))
                connection.move(copy, 1, 0)
                connection.jump(copy, 0)
                connection.jump(copy, 1)
                connection.playFromStart(copy)
                connection.resume(copy)
            }
            settle()
            connection.picked(play = false)
            assertEquals(book, core.book.value)
        }
        val rows = listOf<Pair<String, () -> Unit>>(
            "the Queue sheet shows the Camp queue, two songs added mid-song both at once, no handle nor Take out" to {
                state(listening, null)
                memberRows("Lantern Moss 2")
                camp(listening.copy(state = state.copy(next = listOf(2, 3, 4).map { CampSong(card(it), "h-$it") })))
                settle()
                // The copy still holds the song playing and one next: the sheet shows the Camp's own queue.
                assertEquals(listOf(made(1), made(2)), core.book.value.current!!.items.map { it.song })
                memberRows("Lantern Moss 2", "Lantern Moss 3", "Lantern Moss 4")
            },
            "the copy's page shows the Camp queue, no Resume nor Play from start" to {
                state(listening, copy)
                memberRows("Lantern Moss 2")
                absent(sharedWords("queue_resume"))
                absent(sharedWords("queue_from_start"))
            },
            "stepped out on its own music: the copy's page shows the Camp queue and Rejoin" to {
                state(listening.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN), copy)
                memberRows("Lantern Moss 2")
                compose.onNodeWithContentDescription(sharedWords("camp_rejoin")).assertExists()
                absent(sharedWords("queue_resume"))
                absent(sharedWords("queue_from_start"))
            },
            "joining or listening with the copy in Recent: the copy's page shows no Rejoin" to {
                for (phase in listOf(CampPhase.JOINING, CampPhase.LISTENING)) {
                    camp(listening.copy(phase = phase))
                    compose.runOnUiThread { core.campWrite { Switched(own, toRecent = false) } }
                    page = copy
                    settle()
                    absent(sharedWords("camp_rejoin"))
                    absent(sharedWords("queue_resume"))
                    absent(sharedWords("queue_from_start"))
                }
            },
            "Listen on my own (stepped out while still playing the copy): Queue sheet, Add to and edits work locally" to {
                camp(listening.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN, state = state.copy(next = listOf(2, 3, 4).map { CampSong(card(it), "h-$it") })))
                compose.runOnUiThread { core.campWrite { Switched(start, toRecent = false) } }
                page = null
                settle()
                // Shows the local queue playing on its own (2 items, with drag handles), not the Camp timeline's 4 items.
                absent("Lantern Moss 3")
                compose.onNodeWithText("Lantern Moss 2", substring = true).assertExists()
                handle("Lantern Moss 2.mp3").assertExists()
                adding = true
                settle()
                try {
                    compose.onNodeWithText(words(R.string.lib_play_next), useUnmergedTree = true).assertExists()
                    compose.onNodeWithText(sharedWords("lib_add_to_end"), useUnmergedTree = true).assertExists()
                } finally {
                    adding = false
                    settle()
                }
                compose.runOnUiThread { connection.move(copy, 1, 0) }
                settle()
                assertEquals(listOf(made(2), made(1)), core.book.value.queue(copy)!!.items.map { it.song })
            },
            "the copy itself takes no remove, move, tap, start, Resume, Play next or Add to queue" to {
                for (view in listOf(listening, listening.copy(phase = CampPhase.JOINING), listening.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.PAUSED))) {
                    state(view, null)
                    refused(start)
                    compose.runOnUiThread {
                        assertEquals(null, connection.playNext(listOf(old[0])))
                        assertEquals(null, connection.addToQueue(listOf(old[0])))
                    }
                    settle()
                    assertEquals("$view", start, core.book.value)
                }
            },
            "stepped out on its own music: the copy takes no Resume or tap either" to {
                state(listening.copy(phase = CampPhase.STEPPED_OUT, away = StepOut.OWN), null)
                refused(own)
            },
            "a bookmark's jump asks first" to {
                state(listening, null)
                connection.jumpTo(old[1], 30_000)
                settle()
                val pick = checkNotNull(connection.campPick.value) { "no Camp sheet" }
                connection.picked(play = false)
                assertEquals(listOf(old[1]), campPickSongs(pick))
                assertEquals(start, core.book.value)
            },
            "Add to, while the member may not add: no Play next, Add to end nor the copy" to {
                state(listening, null)
                adding = true
                settle()
                try {
                    absent(words(R.string.lib_play_next))
                    absent(sharedWords("lib_add_to_end"))
                    absent(sharedWords("lib_add_to_queue"))
                    absent(sharedWords("camp_add"))
                    absent(activity.getString(R.string.camp_queue, "Wren"))
                } finally {
                    adding = false
                    settle()
                }
            },
            "Add to, while the member may add: Add to the Camp alone (Play next would be Camp.add too), no Add to end nor the copy" to {
                state(listening.copy(state = state.copy(membersAdd = true)), null)
                adding = true
                settle()
                try {
                    compose.onNodeWithText(sharedWords("camp_add"), useUnmergedTree = true).assertExists()
                    absent(words(R.string.lib_play_next))
                    absent(sharedWords("lib_add_to_end"))
                    absent(sharedWords("lib_add_to_queue"))
                    absent(activity.getString(R.string.camp_queue, "Wren"))
                } finally {
                    adding = false
                    settle()
                }
            },
            "a song's sheet while the member may not add: no Play next, as the Camp would refuse it and the copy takes none" to {
                state(listening, null)
                songSheets.show(OpenSheet.Menu(old[0]))
                settle()
                try {
                    compose.onNodeWithText(sharedWords("lib_add_to"), useUnmergedTree = true).assertExists()
                    absent(words(R.string.lib_play_next))
                } finally {
                    songSheets.close()
                    settle()
                }
            },
            "a song's sheet while the member may add: Play next, which goes to the Camp" to {
                state(listening.copy(state = state.copy(membersAdd = true)), null)
                songSheets.show(OpenSheet.Menu(old[0]))
                settle()
                try {
                    compose.onNodeWithText(words(R.string.lib_play_next), useUnmergedTree = true).assertExists()
                } finally {
                    songSheets.close()
                    settle()
                }
            },
            "another queue's More while the member may not add: no Play next" to {
                state(listening, null)
                queues = true
                settle()
                try {
                    compose.onAllNodesWithText("Old songs", substring = true).onFirst().performCustomAccessibilityActionWithLabel(sharedWords("lib_more"))
                    settle()
                    compose.onNodeWithText(sharedWords("queue_rename")).assertExists()
                    absent(words(R.string.lib_play_next))
                } finally {
                    queues = false
                    settle()
                }
            },
            "out of the Camp, left or ended, the copy is a queue like any other" to {
                for (phase in listOf(CampPhase.LEFT, CampPhase.ENDED)) {
                    state(listening, null)
                    camp(CampView(phase, "camp-1"))
                    compose.runOnUiThread { connection.move(copy, 1, 0) }
                    settle()
                    assertEquals("$phase", listOf(made(2), made(1)), core.book.value.queue(copy)!!.items.map { it.song })
                }
            },
        )
        val wrong = rows.mapNotNull { (row, check) -> runCatching(check).exceptionOrNull()?.let { "$row: ${it.message}" } }
        connection.picked(play = false)
        assertEquals("", wrong.joinToString("\n"))
    }

    private fun campQueue(host: Boolean, next: List<Int> = listOf(2, 3, 4), count: Int = 6, unread: Boolean = false, ranOut: Boolean = false, positionMs: Long = 0, content: @Composable () -> Unit = { CampSheetsHost(CampSheet.Queue) {} }) {
        val card = { at: Int -> CardSong(if (at == 6) LONG else "Lantern Moss $at", "Made-up Band", null, 600_000) }
        val camp = HuddleGraph.camp(compose.activity)
        val serverNow = System.currentTimeMillis()
        val state = Message.CampState("s1", 0, "camp-1", 1, serverNow, 0, true, card(1), "h-1", next = next.map { CampSong(card(it), "h-$it") })
        if (host) {
            // The server's clock as the Camp reads it, and no tap of a test before within its gap.
            (Camp::class.java.getDeclaredField("clock").apply { isAccessible = true }.get(camp) as CampClock).run {
                clear()
                SystemClock.elapsedRealtimeNanos().let { at -> add(ClockSample(at, serverNow.toDouble(), at + 1_000_000)) }
            }
            Camp::class.java.getDeclaredField("pickedAt").apply { isAccessible = true }.setLong(camp, Long.MIN_VALUE / 2)
            val line = Timeline.started("s-wren", (1..count).map { Timeline.Entry(it.toLong(), card(it), if (unread && it == 3) null else "h-$it") }, 0, positionMs, serverNow).let { if (ranOut) it.copy(mode = Timeline.Mode.RAN_OUT) else it }
            camp(CampView(CampPhase.HOSTING, "camp-1", null, "Wren", line.at(serverNow, state).wire(null)))
            runBlocking { camp.putLine(line, emptyMap()) }
        } else {
            camp(CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state.copy(positionMs = positionMs)))
        }
        compose.setContent { Shell(content) }
        compose.waitForIdle()
        settle()
    }

    /** The host's Camp queue as the Camp has it, by entry id. */
    private fun ids(): List<Long> = HuddleGraph.camp(compose.activity).queue().map { it.first.id }

    /** The app's Camp as this phone sees it, set as its own changes set it (CampPlayerLayoutTest's). */
    @Suppress("UNCHECKED_CAST")
    private fun camp(view: CampView) {
        (Camp::class.java.getDeclaredField("_view").apply { isAccessible = true }.get(HuddleGraph.camp(compose.activity)) as MutableStateFlow<CampView>).value = view
        compose.waitForIdleAnyTime()
    }

    /** The Camp lives on past the test: each one ends out of it, its Timeline gone. */
    @Suppress("UNCHECKED_CAST")
    @After
    fun outOfTheCamp() {
        Camp::class.java.getDeclaredField("line").apply { isAccessible = true }.set(HuddleGraph.camp(compose.activity), null)
        (Camp::class.java.getDeclaredField("_lines").apply { isAccessible = true }.get(HuddleGraph.camp(compose.activity)) as MutableStateFlow<Timeline?>).value = null
        camp(CampView())
    }

    // A custom order's song rows: a playlist's and Favourites'

    private val lantern = made("01 Paper Lantern", "Paper Lantern")
    private val bell = made("02 Tide Bell", "Tide Bell")
    private val water = made("03 Low Water", "Low Water")
    private val kite = made("04 Glass Kite", "Glass Kite")

    @Test(timeout = TIMEOUT_MS)
    fun aSongRowStartsWithItsHandle() {
        compose.setContent { Shell { Rows(listOf(lantern, bell, water), mutableListOf()) } }
        val handle = compose.onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true)[1].getUnclippedBoundsInRoot()
        val row = row("Tide Bell").getUnclippedBoundsInRoot()
        assertEquals(48.dp, handle.width)
        assertTrue("${handle.left}", handle.left <= 16.dp)
        assertTrue("${handle.right} ${row.left}", handle.right <= row.left)
    }

    @Test(timeout = TIMEOUT_MS)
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

    @Test(timeout = TIMEOUT_MS)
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

    @Test(timeout = TIMEOUT_MS)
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

    @Test(timeout = TIMEOUT_MS) fun aSongLiftedPartlyHiddenAtAPlaylistsTopRidesItToItsStart() = playlistPartlyHidden(bottom = false)

    @Test(timeout = TIMEOUT_MS) fun aSongLiftedPartlyHiddenAtAPlaylistsFootRidesItToItsEnd() = playlistPartlyHidden(bottom = true)

    private fun playlistPartlyHidden(bottom: Boolean) {
        val moves = mutableListOf<List<SongRef>>()
        val songs = (1..120).map { made("%03d Shore Song %d".format(it, it), "Shore Song $it") }
        compose.setContent { Shell { Rows(songs, moves) } }
        fun order() = moves.lastOrNull() ?: songs.map { it.ref }
        // Shore Song 41 with 20 dp of its row past the list's edge, then Shore Song 61 with 40 dp.
        for ((at, hidden) in listOf(40 to 20.dp, 60 to 40.dp)) {
            val before = order()
            val title = "Shore Song ${at + 1}"
            val described = "$title, Kit Calloway, 3 minutes 20 seconds"
            liftPartlyHidden(hasContentDescription(described), { row(title) }, SONG_ROW, hidden, bottom, ::order) {
                val middle = row(title).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height / 2f }
                compose.onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().minBy { abs(it.positionInRoot.y + it.size.height / 2f - middle) }.boundsInRoot
            }
            val moved = songs[at].ref
            assertEquals(if (bottom) before - moved + moved else listOf(moved) + (before - moved), order())
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aHeldPlaylistSongWhoseListAnotherFingerScrollsAwayStaysInHandAndLandsWhereItIsLetGo() {
        val moves = mutableListOf<List<SongRef>>()
        val songs = (1..120).map { made("%03d Shore Song %d".format(it, it), "Shore Song $it") }
        compose.setContent { Shell { Rows(songs, moves) } }
        compose.waitForIdle()
        // Shore Song 8 held two rows up, then the list goes far off.
        val from = compose.onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.center }.sortedBy { it.y }[7]
        compose.onRoot().performTouchInput { down(from) }
        repeat(25) { compose.onRoot().performTouchInput { moveBy(Offset(0f, -SONG_ROW.toPx() / 10)) } }
        compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).performScrollToIndex(90)
        // Still in hand there: a row more up.
        repeat(10) { compose.onRoot().performTouchInput { moveBy(Offset(0f, -SONG_ROW.toPx() / 10)) } }
        compose.onRoot().performTouchInput { up() }
        settle()
        assertEquals(listOf(songs.map { it.ref }.toMutableList().apply { add(4, removeAt(7)) }), moves)
        // Back in the top edge with no finger on it, the row scrolls nothing.
        list().performScrollToIndex(5)
        val stood = list().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        compose.mainClock.advanceTimeBy(2_000)
        settle()
        assertEquals(stood, list().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value())
    }

    @Test(timeout = TIMEOUT_MS)
    fun aPlaylistSongHeldAtTheTopByATremblingFingerRidesToTheStart() {
        val moves = mutableListOf<List<SongRef>>()
        val songs = (1..300).map { made("%03d Shore Song %d".format(it, it), "Shore Song $it") }
        compose.setContent { Shell { Rows(songs, moves) } }
        list().performScrollToIndex(280)
        compose.waitForIdle()
        val from = compose.onAllNodesWithTag(HANDLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.center }.sortedBy { it.y }[4]
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(from) }
        repeat(20) { step { compose.onRoot().performTouchInput { moveBy(Offset(0f, (75f - from.y) / 20)) } } }
        repeat(2_400) { step { compose.onRoot().performTouchInput { moveBy(Offset(0f, if (it % 2 == 0) 24f else -24f)) } } }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        settle()
        val order = moves.single()
        assertEquals(listOf(order[0]) + (songs.map { it.ref } - order[0]), order)
        assertNotEquals(songs[0].ref, order[0])
    }

    @Test(timeout = TIMEOUT_MS)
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
    @Test(timeout = TIMEOUT_MS)
    fun talkBackMovesASongRowUpAndDown() {
        val moves = mutableListOf<List<SongRef>>()
        compose.setContent { Shell { Rows(listOf(lantern, bell, water), moves) } }

        row("Tide Bell").performCustomAccessibilityActionWithLabel(sharedWords("lib_move_down"))
        compose.waitForIdle()
        row("Tide Bell").performCustomAccessibilityActionWithLabel(sharedWords("lib_move_up"))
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
        val ui = LibraryUi(LibraryState.Ready(Library.of(songs, Settings())), Settings(), PlaylistsState(), ledgerState = remember { mutableStateOf(LedgerState()) })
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
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics(), LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides toasts, LocalUiGraph provides rememberAndroidUiGraph(toasts), content = content)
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

        /** A Camp queue row's height at font 1.0 (its 60 dp, as a queue row's). */
        val CAMP_ROW: Dp = 60.dp

        /** The Queue sheet on a phone on its side. */
        val SHORT_SHEET: Dp = 260.dp

        const val REASON = "Often follows a made-up song"

        /** A made-up song whose name is longer than a row. */
        const val LONG = "A Made-up Song Whose Title Runs On and On Past the Row.mp3"

        /** Each test ends within this or fails: a read blocked on the main thread once held the build for 47 minutes. */
        const val TIMEOUT_MS = 120_000L
    }
}

package app.lyrify.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.longClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.R
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.queueLabels
import app.lyrify.settings.LibrarySettings
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Queues page's list (QF3) on the phone, at a width and font scale set here rather than the phone's, light and dark:
 * "Playing now" with the queue playing first and only there, Recent under it holding a queue kept with Keep in 3.0.0,
 * no Saved part, and one empty state when there is no queue. The book alone: nothing plays, but for the card told
 * playing or paused. Also the Queue sheet's Recent chips, many queues of them, its Other queues with their title and
 * hint, and a queue page's Resume and Play from start at the largest font. Made-up names only.
 */
@RunWith(AndroidJUnit4::class)
class QueuesListDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val playingNow = context.getString(R.string.queues_playing)
    private val recent = context.getString(R.string.queues_recent)
    private val opened = mutableListOf<String>()

    private fun song(name: String) = SongRef("/storage/emulated/0/Music/$name.mp3")

    /** Harbour Glass playing at its third of four songs, Rips left before it, and Sunday chores kept with Keep before that. */
    private fun book(): QueueBook {
        var book = QueueBook().play((1..2).map { song("Sunday $it") }, 0, QueueSource(SourceKind.SEARCH, "search", "sunday"), now = 1).book
        val sunday = book.currentId!!
        book = book.rename(sunday, "Sunday chores").keep(sunday)
        book = book.play((1..3).map { song("Rips $it") }, 0, QueueSource(SourceKind.FOLDER, "folder:Music/Rips", "Rips"), now = 2).book
        return book.play((1..4).map { song("Harbour Glass $it") }, 2, QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass"), now = 3).book
    }

    /** :shared-ui's words for [name], filled with [args], as OnboardingScreenDeviceTest reads them: its Res is internal. */
    private fun sharedWords(name: String, vararg args: Any): String {
        val res = Class.forName("app.lyrify.sharedui.Res")
        val all = Class.forName("app.lyrify.sharedui.ActualResourceCollectorsKt").getMethod("getAllStringResources", res).invoke(null, res.getField("INSTANCE").get(null))
        check(all is Map<*, *>)
        val words = all[name]
        check(words is StringResource) { name }
        return runBlocking { getString(words, *args) }
    }

    @Test
    fun theQueuePlayingShowsFirstUnderPlayingNowWithItsSongAndPlaceAndOnlyThere() {
        val book = book()
        show(book)
        compose.onAllNodesWithText(playingNow).assertCountEquals(1)
        // The card: the queue's name, its song (its file name, without a library) and "3 of 4", one node.
        compose.onAllNodesWithText("Harbour Glass", substring = true).assertCountEquals(1)
        compose.onNodeWithText("3 of 4", useUnmergedTree = true).assertExists()
        val card = compose.onNodeWithText("3 of 4", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val heading = compose.onNodeWithText(recent).getUnclippedBoundsInRoot()
        val rips = compose.onNodeWithText("Rips", substring = true).getUnclippedBoundsInRoot()
        val sunday = compose.onNodeWithText("Sunday chores", substring = true).getUnclippedBoundsInRoot()
        assertTrue("the card ends at ${card.bottom}, Recent starts at ${heading.top}", card.bottom <= heading.top)
        // Rips was left last, so it comes before the queue kept earlier.
        assertTrue(heading.bottom <= rips.top && rips.bottom <= sunday.top)
        compose.onNodeWithText("Harbour Glass", substring = true).performClick()
        assertEquals(listOf(book.currentId), opened)
    }

    @Test
    fun noPartReadsSavedAndNoneOffersKeep() {
        show(book())
        compose.onAllNodesWithText("Saved", substring = true, ignoreCase = true).assertCountEquals(0)
        compose.onAllNodesWithText("Keep", substring = true, ignoreCase = true).assertCountEquals(0)
    }

    @Test
    fun withNothingPlayingThereIsNoPlayingNowCardOnlyRecent() {
        val playing = book()
        val id = playing.currentId!!
        val stopped = playing.queue(id)!!.items.fold(playing) { left, item -> left.remove(id, item.uid)!!.book }
        show(stopped)
        compose.onAllNodesWithText(playingNow).assertCountEquals(0)
        compose.onNodeWithText(recent).assertExists()
        compose.onNodeWithText("Sunday chores", substring = true).assertExists()
    }

    @Test
    fun withNoQueueAtAllThePageShowsOneCalmEmptyStateAndNoEmptyPart() {
        show(QueueBook())
        compose.onNodeWithText(context.getString(R.string.queues_none)).assertExists()
        compose.onAllNodesWithText(playingNow).assertCountEquals(0)
        compose.onAllNodesWithText(recent).assertCountEquals(0)
    }

    @Test
    fun withNoQueueAPullDownStillReachesTheShellSoAHiddenBarComesBack() {
        // Hide while scrolling (KJB 3.1) brings the bar back on a pull with nothing left to scroll; the empty page
        // must pass that pull up, or on the bar's own Queues nothing would bring the bar back.
        var pulled = 0f
        val shell = object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                pulled += available.y
                return Offset.Zero
            }
        }
        show {
            Box(Modifier.fillMaxSize().nestedScroll(shell)) {
                QueuesList(QueueBook(), ui = null, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp)) { opened += it }
            }
        }
        compose.onRoot().performTouchInput { swipeDown() }
        compose.runOnIdle { assertTrue("pulled $pulled", pulled > 0f) }
    }

    @Test
    fun atFontScaleTwoOnANarrowScreenInTheDarkTheCardsPlaceIsNeverCut() {
        show(book(), width = 320.dp, fontScale = 2f, dark = true)
        val place = layoutOf("3 of 4")
        assertFalse("3 of 4 cut", place.hasVisualOverflow || place.isLineEllipsized(place.lineCount - 1))
        compose.onAllNodesWithText(playingNow).assertCountEquals(1)
    }

    @Test
    fun theCardTellsTalkBackWhetherItsQueueIsPlayingOrPaused() {
        val book = book()
        val queue = book.current!!
        fun ui(playing: Boolean) = PlayerUi(book, queue, queue.current!!, song = null, playing = playing, positionMs = 0, at = 0, speed = 1f, durationMs = 0, repeat = Repeat.OFF, library = null)
        val live = mutableStateOf(ui(playing = true))
        show { QueuesList(book, live.value, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp)) { opened += it } }
        compose.onNodeWithContentDescription("3 of 4, $playingNow", substring = true).assertExists()
        live.value = ui(playing = false)
        compose.onNodeWithContentDescription("3 of 4", substring = true).assertExists()
        compose.onAllNodesWithContentDescription(playingNow, substring = true).assertCountEquals(0)
    }

    @Test
    fun theSheetsRecentChipsComposeOnlyThoseInReachAndCutALongName() {
        // 40 queues kept with Keep in 3.0.0, so 39 chips beside the one playing; the queue left last has a long name.
        val many = (1..40).fold(QueueBook()) { book, n ->
            val played = book.play(listOf(song("Chip $n")), 0, QueueSource(SourceKind.FOLDER, "folder:Music/Chip $n", "Chip $n"), now = n.toLong()).book
            val id = played.currentId!!
            played.rename(id, "Chip $n").keep(id)
        }
        val long = "Chip of a long evening walk along the harbour wall and back again"
        val target = many.others.first().id
        val book = many.rename(target, long)
        val others = book.others
        show { RecentChips(others, queueLabels(context, book)) { opened += it } }
        val shown = compose.onAllNodesWithText("Chip", substring = true).fetchSemanticsNodes().size
        assertTrue("$shown of ${others.size} chips composed", shown in 1 until others.size)
        val name = layoutOf(long)
        assertTrue("the long name is not cut", name.isLineEllipsized(0))
        val width = compose.onNodeWithText(long, useUnmergedTree = true).getUnclippedBoundsInRoot().let { it.right - it.left }
        assertTrue("the long name is $width wide", width <= 220.dp)
        compose.onNodeWithText(long).performClick()
        assertEquals(listOf(target), opened)
    }

    /** 3.1: the sheet's other queues, pinned at its foot: a title, a line saying what they are, then chips. */
    @Test
    fun theSheetsOtherQueuesHaveATitleAndAHintAndOpenAQueueAtFontScaleTwo() {
        val book = (1..3).fold(QueueBook()) { book, n ->
            book.play(listOf(song("Pier $n")), 0, QueueSource(SourceKind.FOLDER, "folder:Music/Pier $n", "Pier $n"), now = n.toLong()).book
        }
        val others = book.others
        val labels = queueLabels(context, book)
        show(width = 360.dp, fontScale = 2f, dark = true) { OtherQueues(others, labels) { opened += it } }
        val title = compose.onNodeWithText(sharedWords("queue_others")).getUnclippedBoundsInRoot()
        val hint = compose.onNodeWithText(sharedWords("queue_others_hint")).getUnclippedBoundsInRoot()
        val chip = compose.onNodeWithText(labels.getValue(others.first().id)).getUnclippedBoundsInRoot()
        assertTrue("title, hint and chips in that order", title.bottom <= hint.top && hint.bottom <= chip.top)
        compose.onNodeWithText(labels.getValue(others.first().id)).performClick()
        assertEquals(listOf(others.first().id), opened)
    }

    /**
     * 3.1 (Grok review): in a short window (a phone on its side, split screen) at the largest font, the sheet's foot
     * keeps to its share of the window and scrolls past it, so the songs above it keep the rest.
     */
    @Test
    fun theSheetsFootKeepsToItsShareOfAShortWindowAndTheSongsKeepTheRest() {
        val book = (1..4).fold(QueueBook()) { book, n ->
            book.play(listOf(song("Pier $n")), 0, QueueSource(SourceKind.FOLDER, "folder:Music/Pier $n", "Pier $n"), now = n.toLong()).book
        }
        val window = 360.dp
        show(width = 640.dp, fontScale = 2f) {
            Column(Modifier.height(window)) {
                LazyColumn(Modifier.weight(1f, fill = false).testTag("songs")) { items((1..40).toList()) { Text("Song $it", Modifier.height(60.dp)) } }
                QueueSheetFoot(book.others, queueLabels(context, book), queueSheetFootMax(window), onSave = {}, onOpen = {})
            }
        }
        val songs = compose.onNodeWithTag("songs").getUnclippedBoundsInRoot()
        assertTrue("the songs keep ${songs.bottom - songs.top} of $window", songs.bottom - songs.top >= window * 0.5f)
        compose.onNodeWithText(sharedWords("queue_save_playlist")).assertExists()
    }

    /** 3.1: a queue page's pinned buttons, both on one line at 360 dp and the largest font, each named for TalkBack. */
    @Test
    fun aQueuePagesResumeAndPlayFromStartBothFitOnOneLineAtFontScaleTwo() {
        val taps = mutableListOf<String>()
        show(width = 360.dp, fontScale = 2f) { QueueButtons(playing = false, on = false, onResume = { taps += "resume" }, onFromStart = { taps += "start" }) }
        val resume = compose.onNodeWithContentDescription(sharedWords("queue_resume")).getUnclippedBoundsInRoot()
        val start = compose.onNodeWithContentDescription(sharedWords("queue_from_start")).getUnclippedBoundsInRoot()
        assertTrue("Play from start ends at ${start.right}", start.right <= 360.dp)
        assertTrue("one line", start.top < resume.bottom && resume.top < start.bottom)
        compose.onNodeWithContentDescription(sharedWords("queue_resume")).performClick()
        compose.onNodeWithContentDescription(sharedWords("queue_from_start")).performClick()
        assertEquals(listOf("resume", "start"), taps)
    }

    // 4.1.1 (PQ1, user feedback 2026-11-25 items 88 and 89): swipe, Pin, Clear all and Select

    @Test
    fun aQueueSwipedToTheStartShowsMoreAndDeleteAndTheQueuePlayingALockInstead() {
        val more = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val book = book()
        show(width = 360.dp) {
            QueuesList(book, ui = null, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp), onMore = { more += it.id }, onDelete = { deleted += it.id }) { opened += it }
        }
        val delete = context.getString(R.string.queue_delete)
        val moreWord = context.getString(R.string.lib_more)
        compose.onAllNodesWithText(delete).assertCountEquals(0)
        compose.onNodeWithText("Rips", substring = true).performTouchInput { swipeLeft() }
        compose.onNodeWithText(delete).performClick()
        val rips = book.others.first().id
        assertEquals(listOf(rips), deleted)
        // The queue playing: More, and a lock where Delete would be.
        compose.onNodeWithText("3 of 4", useUnmergedTree = true).performTouchInput { swipeLeft() }
        compose.onNodeWithText(context.getString(R.string.queue_locked)).assertExists()
        compose.onAllNodesWithText(delete).assertCountEquals(0)
        compose.onNodeWithText(moreWord).performClick()
        assertEquals(listOf(book.currentId), more)
        assertTrue(opened.isEmpty())
    }

    /** Grok review asked: in a right-to-left language the start is on the right, so a swipe to the right opens the row. */
    @Test
    fun rightToLeftAQueueSwipedToTheStartShowsMoreAndDelete() {
        val deleted = mutableListOf<String>()
        val book = book()
        show(width = 360.dp) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                QueuesList(book, ui = null, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp), onDelete = { deleted += it.id }) { opened += it }
            }
        }
        compose.onNodeWithText("Rips", substring = true).performTouchInput { swipeRight() }
        compose.onNodeWithText(context.getString(R.string.queue_delete)).performClick()
        assertEquals(listOf(book.others.first().id), deleted)
        assertTrue(opened.isEmpty())
    }

    /** Grok review: More and Delete are actions of the row TalkBack stops on, the one that says the queue's name. */
    @Test
    fun talkBackFindsMoreAndDeleteOnTheRowItStopsOn() {
        val more = mutableListOf<String>()
        val book = book()
        show(width = 360.dp) {
            QueuesList(book, ui = null, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp), onMore = { more += it.id }) { opened += it }
        }
        val moreWord = context.getString(R.string.lib_more)
        fun actions(words: String) = compose.onNodeWithText(words, substring = true).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(listOf(moreWord, context.getString(R.string.queue_delete)), actions("Rips").map { it.label })
        // The queue playing: More only.
        val playing = actions("3 of 4")
        assertEquals(listOf(moreWord), playing.map { it.label })
        compose.runOnIdle { playing.single().action() }
        assertEquals(listOf(book.currentId), more)
    }

    @Test
    fun clearAllStandsNextToRecentAndPinnedQueuesHaveTheirOwnPartAboveIt() {
        var cleared = 0
        val book = book().let { it.pin(it.others.last().id) }
        show(width = 360.dp, fontScale = 2f) {
            QueuesList(book, ui = null, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp), onClearAll = { cleared++ }) { opened += it }
        }
        val pinnedTitle = compose.onNodeWithText(context.getString(R.string.queues_pinned)).getUnclippedBoundsInRoot()
        val sunday = compose.onNodeWithText("Sunday chores", substring = true).getUnclippedBoundsInRoot()
        val recentTitle = compose.onNodeWithText(recent).getUnclippedBoundsInRoot()
        assertTrue("Pinned, its queue, then Recent", pinnedTitle.bottom <= sunday.top && sunday.bottom <= recentTitle.top)
        compose.onNodeWithText(context.getString(R.string.queues_clear_all)).performClick()
        assertEquals(1, cleared)
    }

    @Test
    fun inSelectATapTicksAQueueAndTheQueuePlayingHasALockAndALineSayingWhy() {
        val book = book()
        val picked = mutableStateOf<Set<String>?>(emptySet())
        show(width = 360.dp) {
            QueuesList(book, ui = null, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp), picked = picked.value, onPick = { picked.value = it }) { opened += it }
        }
        compose.onNodeWithText(context.getString(R.string.queue_playing_kept)).assertExists()
        // No Clear all while selecting.
        compose.onAllNodesWithText(context.getString(R.string.queues_clear_all)).assertCountEquals(0)
        compose.onNodeWithText("Rips", substring = true).performClick()
        assertEquals(setOf(book.others.first().id), picked.value)
        // The queue playing is never ticked, and nothing opens.
        compose.onNodeWithText("3 of 4", useUnmergedTree = true).performClick()
        assertEquals(setOf(book.others.first().id), picked.value)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun aQueueHeldStartsSelectWithItTicked() {
        val book = book()
        val picked = mutableStateOf<Set<String>?>(null)
        show { QueuesList(book, ui = null, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp), picked = picked.value, onPick = { picked.value = it }) { opened += it } }
        compose.onNodeWithText("Sunday chores", substring = true).performTouchInput { longClick() }
        assertEquals(setOf(book.others.last().id), picked.value)
    }

    /** The list alone, [width] wide (beyond the phone's own if need be), at [fontScale], light or [dark]. */
    private fun show(book: QueueBook, width: Dp = 360.dp, fontScale: Float = 1f, dark: Boolean = false) = show(width, fontScale, dark) {
        QueuesList(book, ui = null, library = null, names = LibrarySettings(), padding = PaddingValues(0.dp)) { opened += it }
    }

    /** [content] alone, [width] wide (beyond the phone's own if need be), at [fontScale], light or [dark]. */
    private fun show(width: Dp = 360.dp, fontScale: Float = 1f, dark: Boolean = false, content: @Composable () -> Unit) = compose.setContent {
        val night = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val config = Configuration(LocalConfiguration.current).apply { uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night }
        CompositionLocalProvider(LocalConfiguration provides config, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            LyrifyTheme {
                Box(Modifier.requiredWidth(width)) { content() }
            }
        }
    }

    private fun layoutOf(words: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }
}

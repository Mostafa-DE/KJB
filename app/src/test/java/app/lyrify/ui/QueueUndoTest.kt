package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.Message
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Switched
import app.lyrify.player.Transport
import app.lyrify.player.Undo
import app.lyrify.player.playerUi
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Queue sheet's Remove and its Undo (fx6, the owner's 4.2 report: Undo did nothing, the song stayed removed). A song
 * swiped off, or taken out by "Remove from queue", comes back on Undo at its place, the same one when it is in the queue
 * twice, and the song playing keeps playing where it was. The message and its Undo outlive the sheet. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class QueueUndoTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val songs = (1..6).map { SongRef("/storage/emulated/0/Music/KJB test/Made up/Lantern Moss $it.mp3") }
    private val source = QueueSource(SourceKind.FOLDER, "made-up", "Made up")
    private val undo get() = compose.activity.getString(R.string.player_undo)

    @Test
    fun aSongAfterTheOnePlayingComesBackAtItsPlaceOnUndo() {
        val before = queue(current = 1, positionMs = 42_000)
        swipe("Lantern Moss 4.mp3")
        assertEquals(before.items.map { it.uid } - before.items[3].uid, uids())
        undoIt()
        assertEquals(before, book())
        compose.onNodeWithText("Lantern Moss 4.mp3").assertIsDisplayed()
    }

    @Test
    fun aSongBeforeTheOnePlayingComesBackAndTheSongPlayingNeitherMovesNorRestarts() {
        val before = queue(current = 3, positionMs = 42_000)
        val jumps = PlayerGraph.core(compose.activity).book.value.jumps
        swipe("Lantern Moss 2.mp3")
        undoIt()
        assertEquals(before, book())
        assertEquals(jumps, PlayerGraph.core(compose.activity).book.value.jumps)
        compose.onNodeWithText("Lantern Moss 2.mp3").assertIsDisplayed()
    }

    @Test
    fun theLastSongComesBackAtTheEnd() {
        val before = queue(current = 0, positionMs = 0)
        swipe("Lantern Moss 6.mp3")
        undoIt()
        assertEquals(before, book())
    }

    @Test
    fun theSongPlayingCanBeRemovedAndUndoPutsItBackBeforeTheSongPlayingSince() {
        val before = queue(current = 2, positionMs = 42_000)
        swipe("Lantern Moss 3.mp3")
        // The next song plays from its start; Undo puts the song back at its place and the next one plays on.
        assertEquals(before.items[3].uid, book().current?.uid)
        assertEquals(0L, book().positionMs)
        undoIt()
        assertEquals(before.items.map { it.uid }, uids())
        assertEquals(before.items[3].uid, book().current?.uid)
    }

    @Test
    fun aSongInTheQueueTwiceComesBackAsTheSameOneAtItsOwnPlace() {
        val played = queue(current = 0, positionMs = 0)
        // Queues take each song once, but one stored by an older version may hold it twice: each is its own item.
        val twice = played.items.take(2) + QueueItem(played.items.maxOf { it.uid } + 1, songs[4]) + played.items.drop(2)
        val core = PlayerGraph.core(compose.activity)
        compose.runOnUiThread { core.change { book -> book.copy(queues = book.queues.map { if (it.id == played.id) it.copy(items = twice) else it }, nextUid = book.nextUid + 1) } }
        compose.waitForIdle()
        compose.onAllNodesWithText("Lantern Moss 5.mp3")[1].performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(twice.map { it.uid } - twice[5].uid, uids())
        undoIt()
        assertEquals(twice, book().items)
    }

    @Test
    fun afterTwoQuickRemovesUndoPutsBackTheSongItsMessageIsFor() {
        val before = queue(current = 0, positionMs = 0)
        swipe("Lantern Moss 2.mp3")
        swipe("Lantern Moss 5.mp3")
        undoIt()
        // The newer message replaced the first, its Undo with it: only the second song comes back.
        assertEquals(before.items.map { it.uid } - before.items[1].uid, uids())
    }

    @Test
    fun removeFromQueueInTheRowsMenuComesBackOnUndo() {
        val before = queue(current = 0, positionMs = 0)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.queue_song_more, "Lantern Moss 3.mp3")).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.queue_remove)).performClick()
        compose.waitForIdle()
        assertEquals(before.items.map { it.uid } - before.items[2].uid, uids())
        undoIt()
        assertEquals(before, book())
    }

    @Test
    fun theMessageAndItsUndoOutliveTheSheet() {
        var open by mutableStateOf(true)
        val before = queue(current = 0, positionMs = 0) { if (open) QueueSheet(onClose = { open = false }) }
        swipe("Lantern Moss 3.mp3")
        open = false
        compose.waitForIdle()
        undoIt()
        assertEquals(before, book())
    }

    @Test
    fun theMessageAndItsUndoOutliveTheQueuesOwnPage() {
        var open by mutableStateOf(true)
        val before = queue(current = 0, positionMs = 0) { id -> if (open) QueuePage(Page.Queue(id)) }
        swipe("Lantern Moss 3.mp3")
        open = false
        compose.waitForIdle()
        undoIt()
        assertEquals(before, book())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun playNextOnAQueueWhileThisPhoneHostsItsCampGoesToTheCampNotToTheQueuePlaying() {
        val core = PlayerGraph.core(compose.activity)
        queue(current = 0, positionMs = 0) { QueuePage(Page.Queues) }
        // Made up goes to Recent under a queue of its own playing: the host's copy of its Camp queue.
        compose.runOnUiThread { core.change { it.play(listOf(SongRef("/storage/emulated/0/Music/KJB test/Paper Lantern.mp3")), 0, QueueSource(SourceKind.FOLDER, "older", "Old songs"), now = 2).book } }
        compose.waitForIdle()
        val playing = book()
        camp(CampView(CampPhase.HOSTING, "camp-1", null, "Wren"))
        try {
            compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.lib_more))
            compose.waitForIdle()
            compose.onNodeWithText(compose.activity.getString(R.string.lib_play_next)).performClick()
            compose.waitForIdle()
            assertEquals("the queue playing as it was", playing, book())
            // With no player here the Camp cannot read the songs, and says so: the Camp's answer, not the queue's.
            compose.onNodeWithText(sharedWords("camp_not_added_songs")).assertExists()
        } finally {
            camp(CampView())
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun playNextOnAQueueWhileListeningAsACampMemberGoesToTheCampNotToItsCampCopy() {
        val core = PlayerGraph.core(compose.activity)
        queue(current = 0, positionMs = 0) { QueuePage(Page.Queues) }
        // Made up goes to Recent under the member's copy of the Camp queue: the song playing and one next.
        compose.runOnUiThread {
            core.campWrite { book ->
                Switched(book.play((1..2).map { SongRef("/storage/emulated/0/Music/KJB test/Lantern Moss $it.mp3") }, 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), now = 2).book, toRecent = false)
            }
        }
        compose.waitForIdle()
        val playing = book()
        val state = Message.CampState("s1", 0, "camp-1", 1, System.currentTimeMillis(), 0, true, null, null, membersAdd = true)
        camp(CampView(CampPhase.LISTENING, "camp-1", "f-wren", "Wren", state))
        try {
            compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.lib_more))
            compose.waitForIdle()
            compose.onNodeWithText(compose.activity.getString(R.string.lib_play_next)).performClick()
            compose.waitForIdle()
            assertEquals("the Camp copy as it was", playing, book())
            // With no player here the Camp cannot read the songs, and says so: the Camp's answer, not the copy's.
            compose.onNodeWithText(sharedWords("camp_not_added_songs")).assertExists()
            compose.onNodeWithText(compose.activity.getString(R.string.queue_play_next_done)).assertDoesNotExist()
        } finally {
            camp(CampView())
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun theQueueSheetAQueuesPageAndTheQueuesPageChangeQueuesOnTheGraphsPlayer() {
        // u-plan.md U3e: the queues' screens ask UiGraph's player, so the iPhone's play on its own.
        val asked = mutableListOf<String>()
        var page by mutableStateOf<Page.QueuePages?>(null)
        val playing = queue(
            current = 0,
            positionMs = 0,
            graph = { app ->
                object : UiGraph by app {
                    override val player = object : PlayerUiPort by app.player {
                        override fun jump(queueId: String, index: Int) {
                            asked += "jump $queueId $index"
                        }

                        override fun playFromStart(queueId: String) {
                            asked += "start $queueId"
                        }

                        override fun move(queueId: String, from: Int, to: Int): Boolean {
                            asked += "move $queueId $from $to"
                            return true
                        }

                        override fun remove(queueId: String, uid: Long): Undo {
                            asked += "remove $queueId $uid"
                            return Undo { asked += "remove undone" }
                        }

                        override fun playNext(songs: List<SongRef>): Undo {
                            asked += "next ${songs.size}"
                            return Undo { asked += "next undone" }
                        }

                        override fun delete(queueId: String): Undo {
                            asked += "delete $queueId"
                            return Undo { asked += "delete undone" }
                        }
                    }
                }
            },
        ) { page?.let { QueuePage(it) } ?: QueueSheet(onClose = {}) }
        compose.onNodeWithText("Lantern Moss 4.mp3").performClick()
        compose.waitForIdle()
        val handle = compose.onNodeWithContentDescription(sharedWords("queue_move", "Lantern Moss 2.mp3"))
        for (move in listOf(R.string.queue_move_up, R.string.queue_move_down)) {
            handle.onParent().performCustomAccessibilityActionWithLabel(compose.activity.getString(move))
            compose.waitForIdle()
        }
        val row = handle.onParent().fetchSemanticsNode().size.height
        handle.performTouchInput {
            down(center)
            repeat(25) { moveBy(Offset(0f, row / 10f)) }
            up()
        }
        compose.waitForIdle()
        handle.onParent().performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.queue_remove))
        compose.waitForIdle()
        undoIt()
        page = Page.Queue(playing.id)
        compose.waitForIdle()
        // The button is measured with its word and without; the first is the one placed.
        compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.queue_from_start)).onFirst().performClick()
        compose.waitForIdle()
        // Made up goes to Recent, where a queue can be deleted.
        compose.runOnUiThread { PlayerGraph.core(compose.activity).change { it.play(listOf(SongRef("/storage/emulated/0/Music/KJB test/Paper Lantern.mp3")), 0, QueueSource(SourceKind.FOLDER, "older", "Old songs"), now = 2).book } }
        page = Page.Queues
        compose.waitForIdle()
        compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.lib_more))
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.lib_play_next)).performClick()
        compose.waitForIdle()
        undoIt()
        compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(compose.activity.getString(R.string.queue_delete))
        compose.waitForIdle()
        undoIt()
        val id = playing.id
        assertEquals(
            listOf(
                "jump $id 3", "move $id 1 0", "move $id 1 2", "move $id 1 3", "remove $id ${playing.items[1].uid}", "remove undone",
                "start $id", "next ${songs.size}", "next undone", "delete $id", "delete undone",
            ),
            asked,
        )
    }

    @Test
    fun aChangeOfQueueAPauseTheLibraryAndASettingShowAtOnceOnEachQueueScreen() {
        val moss = QueueBook().play(songs, 1, source, now = 1).book
        val later = moss.play(listOf(SongRef("/storage/emulated/0/Music/KJB test/Paper Lantern.mp3")), 0, QueueSource(SourceKind.FOLDER, "older", "Old songs"), now = 2).book
        val harbour = Library.of(listOf(song("Music/KJB test/Made up/Lantern Moss 2.mp3", title = "Paper Harbour")), Settings())
        val id = moss.currentId!!
        fun ui(book: QueueBook, playing: Boolean) = playerUi(book, Repeat.OFF, place = null, Transport(), library = null, now = 0)!!.copy(playing = playing)
        val books = MutableStateFlow(moss)
        val uis = MutableStateFlow<PlayerUi?>(null)
        val read = MutableStateFlow<Library?>(null)
        val kept = MutableStateFlow(Settings())
        var page by mutableStateOf<Page.QueuePages?>(null)
        queue(
            current = 0,
            positionMs = 0,
            graph = { app ->
                object : UiGraph by app {
                    override val player = object : PlayerUiPort by app.player {
                        override val book = books
                        override val ui = uis
                        override val library = read
                    }
                    override val settings = object : SettingsStore by app.settings {
                        override val settings = kept
                    }
                }
            },
        ) { page?.let { QueuePage(it) } ?: QueueSheet(onClose = {}) }
        fun seen(text: String): Boolean {
            compose.waitForIdle()
            return compose.onAllNodes(hasText(text) or hasContentDescription(text)).fetchSemanticsNodes().isNotEmpty()
        }
        // The Queues page's card says "Playing now" to TalkBack, after the song and its place.
        fun playingNow(): Boolean {
            compose.waitForIdle()
            return compose.onAllNodes(hasContentDescription(", " + compose.activity.getString(R.string.queues_playing), substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        for (screen in listOf(null, Page.Queue(id), Page.Queues)) {
            books.value = moss
            uis.value = ui(moss, playing = true)
            read.value = null
            kept.value = Settings()
            page = screen
            assertTrue("$screen, the library not read", seen("Lantern Moss 2.mp3"))
            read.value = harbour
            assertTrue("$screen, the library read", seen("Paper Harbour"))
            kept.value = Settings(library = LibrarySettings(showFileNames = true))
            assertTrue("$screen, Show file names on", seen("Lantern Moss 2.mp3"))
            assertFalse("$screen, Show file names on", seen("Paper Harbour"))
            // The Queue sheet has no Play or Pause of its own; the player under it does.
            when (screen) {
                is Page.Queue -> assertTrue("$screen, playing", seen(compose.activity.getString(R.string.player_pause)))
                Page.Queues -> assertTrue("$screen, playing", playingNow())
                null -> Unit
            }
            uis.value = ui(moss, playing = false)
            when (screen) {
                is Page.Queue -> assertTrue("$screen, paused", seen(compose.activity.getString(R.string.player_play)))
                Page.Queues -> assertFalse("$screen, paused", playingNow())
                null -> Unit
            }
            uis.value = ui(later, playing = true)
            books.value = later
            assertTrue("$screen, another queue on", seen(if (screen is Page.Queue) compose.activity.getString(R.string.queue_resume) else "Paper Lantern.mp3"))
        }
    }

    /** The app's Camp as this phone sees it (ReorderHandleTest's). */
    @Suppress("UNCHECKED_CAST")
    private fun camp(view: CampView) {
        (Camp::class.java.getDeclaredField("_view").apply { isAccessible = true }.get(HuddleGraph.camp(compose.activity)) as MutableStateFlow<CampView>).value = view
        compose.waitForIdle()
    }

    /**
     * The Queue sheet, or [sheet] (given the queue's id), over the shell's message slot, with [songs] playing from
     * [current], [positionMs] in, drawn on the app's graph or what [graph] makes of it.
     */
    private fun queue(current: Int, positionMs: Long, graph: (UiGraph) -> UiGraph = { it }, sheet: @Composable (id: String) -> Unit = { QueueSheet(onClose = {}) }): Queue {
        val core = PlayerGraph.core(compose.activity)
        // The queues are read off the main thread, and handed back through the main looper.
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        compose.runOnUiThread { core.change { QueueBook().play(songs, current, source, now = 1).book.let { book -> book.copy(queues = book.queues.map { it.copy(positionMs = positionMs) }) } } }
        // Read before composing: the content gets it as a value, not a read of the book's StateFlow.
        val id = book().id
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            val toasts = remember { ToastState() }
            val app = rememberAndroidUiGraph(toasts)
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics(), LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides toasts, LocalUiGraph provides remember(app) { graph(app) }) {
                Box {
                    ToastSlot()
                    sheet(id)
                }
            }
        }
        compose.waitForIdle()
        return book()
    }

    private fun book(): Queue = PlayerGraph.core(compose.activity).book.value.current!!

    private fun uids(): List<Long> = book().items.map { it.uid }

    private fun swipe(title: String) {
        compose.onNodeWithText(title).performTouchInput { swipeLeft() }
        compose.waitForIdle()
    }

    private fun undoIt() {
        compose.onNodeWithText(undo).performClick()
        compose.waitForIdle()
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
}

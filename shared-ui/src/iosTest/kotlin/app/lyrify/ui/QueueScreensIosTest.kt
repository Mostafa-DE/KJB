package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.lyrify.data.LedgerState
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.Undo
import app.lyrify.settings.DockTab
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A queue's names, place, buttons and dialogs, and the Queues page on the iPhone: its list, Clear all, a row's Delete
 * and Pin, Select, and what each says; the Queue sheet's list under a song held at its edges. The rest of the Queue sheet
 * and a queue's own page are asked on Android only, with the iPhone's switches (QueueUndoTest).
 */
@OptIn(ExperimentalTestApi::class)
class QueueScreensIosTest {
    private val own = OwnSettings()

    /** For a queue's More, which reads the Camp: the iPhone's own takes its host from KJB's Info.plist. */
    private val offline = OfflineGraph()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() {
        offline.close()
        own.close()
    }

    private val asked = mutableListOf<String>()
    private val player = object : PlayerUiPort by FakePlayer() {
        override fun rename(queueId: String, name: String): Boolean {
            asked += "rename $queueId $name"
            return true
        }

        override fun delete(queueId: String): Undo {
            asked += "delete $queueId"
            return Undo { asked += "undone" }
        }

        override fun pin(queueId: String, on: Boolean): Boolean {
            asked += "pin $queueId $on"
            return true
        }

        override fun deleteAll(ids: Collection<String>): Undo {
            asked += "delete all $ids"
            return Undo { asked += "undone" }
        }
    }

    private fun queue(id: String, kind: SourceKind, songs: Int, name: String? = null) =
        Queue(id, QueueSource(kind, "key $id", "Harbour Glass"), List(songs) { QueueItem(it.toLong(), SongRef("Music/Tide Bell $it.mp3")) }, index = 1, positionMs = 102_000, name = name, startedAt = 1_798_135_200_000)

    private val album = queue("q1", SourceKind.ALBUM, 12)
    private val picked = queue("q2", SourceKind.PICKED, 3)
    private val named = queue("q3", SourceKind.SONGS, 2, "Night Ferry")
    private val book = QueueBook(listOf(album, picked, named), "q1", recent = listOf("q2", "q3"))

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalUiGraph provides IosUiGraph, LocalToasts provides ToastState(), LocalNavigator provides Navigator(NavState.start(DockTab.LIBRARY))) {
            LyrifyTheme { Column { content() } }
        }
    }

    /** The Queues page over [book], the bar Select puts up and the messages at its foot. */
    private fun ComposeUiTest.showQueuesPage(): Navigator {
        coverPort = IosCovers
        val graph = object : UiGraph by offline {
            override val player = object : PlayerUiPort by this@QueueScreensIosTest.player {
                override val book = MutableStateFlow(this@QueueScreensIosTest.book)
            }
        }
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        show {
            CompositionLocalProvider(LocalUiGraph provides graph, LocalNavigator provides nav) {
                Box {
                    QueuePage(Page.Queues)
                    Column(Modifier.align(Alignment.BottomCenter)) {
                        nav.selectionBar?.invoke()
                        ToastSlot()
                    }
                }
            }
        }
        return nav
    }

    private fun ComposeUiTest.says(words: String) = waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(words).fetchSemanticsNodes().size == 1 }

    /** Undo on the message shown, once it has reached the player. */
    private fun ComposeUiTest.undoIt() {
        says("Undo")
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { asked.last() == "undone" }
    }

    @Test
    fun aQueueIsNamedByItsSourceAndTimeOrTheUsersNameAndSaysItsPlace() = runComposeUiTest {
        var labels = emptyMap<String, String>()
        var at = ""
        show {
            labels = queueLabels(book)
            at = place(album, ui = null)
        }
        waitForIdle()
        val time = clockTime(album.startedAt)
        assertEquals(mapOf("q1" to "Album · Harbour Glass · $time", "q2" to "Picked · 3 songs · $time", "q3" to "Night Ferry"), labels)
        assertEquals("Song 2 of 12 · 1:42", at)
    }

    @Test
    fun aQueueReadsTheSameOutsideTheScreensWhateverItCameFrom() = runComposeUiTest {
        val queues = SourceKind.entries.map { queue(it.name, it, songs = 3) } + queue("one", SourceKind.PICKED, songs = 1)
        var labels = emptyMap<String, String>()
        var words: QueueWords? = null
        show {
            labels = queueLabels(QueueBook(queues))
            LaunchedEffect(Unit) { words = queueWords() }
        }
        waitUntil(timeoutMillis = 10_000) { words != null }
        assertEquals(queues.size, labels.size)
        assertEquals(labels, words?.names(QueueBook(queues)))
    }

    @Test
    fun queuesWhoseWordsCannotBeReadAreListedByTheirSourcesNames() {
        val words = CompletableDeferred<QueueWords>().apply { completeExceptionally(IllegalStateException("no words")) }
        assertEquals(mapOf("q1" to "Harbour Glass", "q2" to "Harbour Glass 2", "q3" to "Night Ferry"), runBlocking { runCatching { words.names(book) }.getOrNull() })
    }

    @Test
    fun theButtonsAndTheOtherQueuesEachHaveTheirTap() = runComposeUiTest {
        show {
            QueueButtons(playing = false, on = false, onResume = { asked += "resume" }, onFromStart = { asked += "start" })
            QueueSheetFoot(listOf(named), queueLabels(book), 400.dp, onSave = { asked += "save" }) { asked += "open $it" }
        }
        // Each button is measured with its word and without; the first is the one placed.
        onAllNodesWithContentDescription("Resume").onFirst().performClick()
        onAllNodesWithContentDescription("Play from start").onFirst().performClick()
        onNodeWithText("Save as playlist").performClick()
        onNodeWithText("Other queues").assertExists()
        onNodeWithText("Night Ferry").performClick()
        assertEquals(listOf("resume", "start", "save", "open q3"), asked)
    }

    @Test
    fun theQueuesPageShowsTheGraphsQueuesAndClearAllAsksFirstAndSaysHowManyWithUndo() = runComposeUiTest {
        val nav = showQueuesPage()
        onNodeWithText("Playing now").assertExists()
        onNodeWithText("2 of 12").assertExists()
        onNodeWithText("2 songs · Song 2 of 2 · 1:42").assertExists()
        onNodeWithText("Clear all").performClick()
        onNodeWithText("2 queues go. The queue playing and pinned queues stay. Your songs stay on your phone.").assertExists()
        assertEquals(emptyList<String>(), asked)
        onAllNodesWithText("Clear all").onLast().performClick()
        says("2 queues deleted")
        assertEquals(listOf("delete all [q2, q3]"), asked)
        undoIt()
        onNodeWithText("Night Ferry").performClick()
        waitForIdle()
        assertEquals(Page.Queue("q3"), nav.state.stacks[DockTab.LIBRARY]?.lastOrNull()?.page)
    }

    @Test
    fun aRowSwipedToTheStartOpensByTheFingersWayAndSpeedAsOnAndroid() = runComposeUiTest {
        showQueuesPage()
        // In dp. The first three end short of half of what opens, the last one past it: only its speed shuts it.
        val pulls = listOf(
            Triple("a quick flick", List(6) { 10 }, true),
            Triple("a flick that starts gently", GENTLE_FLICK, true),
            Triple("a slow pull", List(50) { 1 }, false),
            Triple("160 dp, flicked back at the end", List(16) { 10 } + List(4) { -12 }, false),
        )
        val opened = pulls.associate { (pull, moves) ->
            pullBy(onNodeWithText("Night Ferry"), { center }, moves.map { it * density.density }, way = Offset(-1f, 0f))
            val open = onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty()
            // A tap on the row shuts it.
            if (open) onNodeWithText("Night Ferry").performClick()
            waitForIdle()
            pull to open
        }
        assertEquals(pulls.associate { (pull, _, opens) -> pull to opens }, opened)
        // Open, its buttons still take their tap, though they lie on what is dragged.
        pullBy(onNodeWithText("Night Ferry"), { center }, List(6) { 10 * density.density }, way = Offset(-1f, 0f))
        onNodeWithText("Delete").performClick()
        waitForIdle()
        assertEquals(listOf("delete q3"), asked)
    }

    @Test
    fun aRowsDeleteAndPinAndSelectsDeleteReachThePlayerAndSayWhatTheyDid() = runComposeUiTest {
        showQueuesPage()
        fun act(action: String) {
            val actions = onNodeWithText("Night Ferry").fetchSemanticsNode().config[SemanticsActions.CustomActions]
            runOnIdle { actions.single { it.label == action }.action() }
            waitForIdle()
        }
        act("Delete")
        says("Queue deleted")
        undoIt()
        assertEquals(listOf("delete q3", "undone"), asked)
        act("More")
        onNodeWithText("Pin to the top").performClick()
        says("Pinned to the top")
        assertEquals("pin q3 true", asked.last())
        onNodeWithContentDescription("Select queues").performClick()
        waitForIdle()
        onNodeWithText("Night Ferry").performClick()
        waitForIdle()
        onNodeWithText("Delete selected").performClick()
        says("1 queue deleted")
        assertEquals("delete all [q3]", asked.last())
        undoIt()
    }

    @Test
    fun aSongHeldAtTheQueueSheetsEdgesRidesItToItsEndAndBackToItsStart() = runComposeUiTest {
        coverPort = IosCovers
        val long = MutableStateFlow(QueueBook(listOf(queue("q1", SourceKind.ALBUM, 120)), "q1"))
        val graph = object : UiGraph by offline {
            override val player = object : PlayerUiPort by this@QueueScreensIosTest.player {
                override val book = long
                override fun move(queueId: String, from: Int, to: Int): Boolean {
                    long.value = long.value.move(queueId, from, to)
                    return true
                }
            }
        }
        show { CompositionLocalProvider(LocalUiGraph provides graph, LocalLedger provides remember { mutableStateOf(LedgerState()) }) { QueueSheet(onClose = {}) } }
        fun hold(end: Float) {
            val handle = onNodeWithContentDescription("Move Tide Bell 2.mp3")
            val way = end - handle.fetchSemanticsNode().boundsInRoot.center.y
            mainClock.autoAdvance = false
            handle.performTouchInput { down(center) }
            // A frame after each move, and never waited for idle: the list under a held song asks for frames as long as it
            // rides. One move more than the way, as the first only starts the drag.
            repeat(21) {
                handle.performTouchInput { moveBy(Offset(0f, way / 20)) }
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
            }
            mainClock.advanceTimeBy(10_000)
            handle.performTouchInput { up() }
            mainClock.autoAdvance = true
            waitForIdle()
        }
        val others = (0L until 120L) - 2L
        hold(onRoot().fetchSemanticsNode().size.height - 3f)
        assertEquals(others + 2L, long.value.current?.items?.map { it.uid })
        hold(3f)
        assertEquals(listOf(2L) + others, long.value.current?.items?.map { it.uid })
    }

    @Test
    fun renameStoresTheNewName() = runComposeUiTest {
        show { QueueDialogs(QueueDialog.RENAME, named, book, player, onDone = { asked += "done" }, onDeleting = {}) }
        onNodeWithText("Rename queue").assertExists()
        onNode(hasSetTextAction()).performTextReplacement(" Tide Bells ")
        onNodeWithText("Rename").performClick()
        waitForIdle()
        assertEquals(listOf("done", "rename q3 Tide Bells"), asked)
    }

    @Test
    fun deleteAsksFirst() = runComposeUiTest {
        show { QueueDialogs(QueueDialog.DELETE, named, book, player, onDone = { asked += "done" }, onDeleting = {}) }
        onNodeWithText("Only the queue goes. Your songs stay on your phone.").assertExists()
        assertEquals(emptyList<String>(), asked)
        onNodeWithText("Delete").performClick()
        waitForIdle()
        assertEquals(listOf("done", "delete q3"), asked)
    }
}

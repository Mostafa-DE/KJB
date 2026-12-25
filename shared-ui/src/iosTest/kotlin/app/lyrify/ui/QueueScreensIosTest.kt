package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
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
 * A queue's names, place, buttons and dialogs, and the Queues page's list, Clear all and its Undo on the iPhone. The
 * Queue sheet, a queue's page and a queue's More on the Queues page read the player's Camp, which the iPhone has none of
 * yet, so they are asked on Android only, with the iPhone's switches (QueueUndoTest).
 */
@OptIn(ExperimentalTestApi::class)
class QueueScreensIosTest {
    private val own = OwnSettings()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() = own.close()

    private val asked = mutableListOf<String>()
    private val player = object : PlayerUiPort by FakePlayer() {
        override fun rename(queueId: String, name: String): Boolean {
            asked += "rename $queueId $name"
            return true
        }

        override fun delete(queueId: String): Undo? {
            asked += "delete $queueId"
            return null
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
    private val book = QueueBook(listOf(album, picked, named), "q1")

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalUiGraph provides IosUiGraph, LocalToasts provides ToastState(), LocalNavigator provides Navigator(NavState.start(DockTab.LIBRARY))) {
            LyrifyTheme { Column { content() } }
        }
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
        coverPort = IosCovers
        val graph = object : UiGraph by IosUiGraph {
            override val player = object : PlayerUiPort by this@QueueScreensIosTest.player {
                override val book = MutableStateFlow(this@QueueScreensIosTest.book)
            }
        }
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        show { CompositionLocalProvider(LocalUiGraph provides graph, LocalNavigator provides nav) { Box { QueuePage(Page.Queues); ToastSlot(Modifier.align(Alignment.BottomCenter)) } } }
        onNodeWithText("Playing now").assertExists()
        onNodeWithText("2 of 12").assertExists()
        onNodeWithText("2 songs · Song 2 of 2 · 1:42").assertExists()
        onNodeWithText("Clear all").performClick()
        onNodeWithText("2 queues go. The queue playing and pinned queues stay. Your songs stay on your phone.").assertExists()
        assertEquals(emptyList<String>(), asked)
        onAllNodesWithText("Clear all").onLast().performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("2 queues deleted").fetchSemanticsNodes().size == 1 }
        assertEquals(listOf("delete all [q2, q3]"), asked)
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 10_000) { asked.size == 2 }
        assertEquals("undone", asked.last())
        onNodeWithText("Night Ferry").performClick()
        waitForIdle()
        assertEquals(Page.Queue("q3"), nav.state.stacks[DockTab.LIBRARY]?.lastOrNull()?.page)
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

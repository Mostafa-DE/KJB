package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.BackupSnapshot
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.Message
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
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
import app.lyrify.player.Suggested
import app.lyrify.player.Switched
import app.lyrify.player.Transport
import app.lyrify.player.Undo
import app.lyrify.player.campCopy
import app.lyrify.player.onLiveCamp
import app.lyrify.player.playerUi
import app.lyrify.player.sourceLabel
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
 * twice, and the song playing keeps playing where it was. The message and its Undo outlive the sheet. The Queues page too:
 * what its rows, More, Select and Clear all did is said, and Undo brings the queues back. Made-up names only.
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
        compose.onNodeWithContentDescription(sharedWords("queue_song_more", "Lantern Moss 3.mp3")).performClick()
        compose.onNodeWithText(sharedWords("queue_remove")).performClick()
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

    @Test
    fun aNewQueueOfACampsSongsIsThisPhonesOwn() {
        val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"
        val camp = QueueSource(SourceKind.CAMP, campId, "Wren")
        val read = Library.of(songs.map { song(it.path.removePrefix("/storage/emulated/0/")) }, Settings())
        queue(current = 0, positionMs = 0, graph = { app -> object : UiGraph by app { override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(read)) } }) { id -> QueuePage(Page.Queue(id)) }
        val core = PlayerGraph.core(compose.activity)
        compose.runOnUiThread { core.change { book -> book.copy(queues = book.queues.map { it.copy(source = camp) }) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(sharedWords("queue_add_all", sharedPlural("lib_songs", 6, "6"))).performClick()
        for (words in listOf("lib_new_queue", "lib_create")) {
            val there = hasText(sharedWords(words)) or hasContentDescription(sharedWords(words))
            compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); compose.onAllNodes(there).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(there).performClick()
            compose.waitForIdle()
        }
        compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); core.book.value.saved.isNotEmpty() }
        val book = core.book.value
        val made = book.queue(book.saved.single())!!
        assertEquals("Wren" to songs, made.name to made.items.map { it.song })
        // Never that Camp's copy, whatever the Camp or its host plays next.
        val live = CampView(CampPhase.HOSTING, campId)
        assertTrue(campCopy(live, book.current, playing = true))
        assertFalse(onLiveCamp(made, campId) || campCopy(live, made, playing = true))
        assertEquals(null, PlayerGraph.connection(compose.activity).queues.value.single { it.id == made.id }.camp)
        assertEquals(compose.activity.getString(R.string.queue_source_picked, "6 songs"), sourceLabel(compose.activity, made.source, 6))
        val away = book.copy(currentId = made.id, recent = listOf(book.currentId!!))
        for (after in listOf(book.campLeft(songs.take(1), camp, now = 2), away.campLeft(songs.take(1), camp, now = 2), book.play(songs.take(1), 0, camp, now = 2).book) +
            listOf(camp, QueueSource(SourceKind.HUDDLE, "friend:f-wren", "Wren")).map { away.playAlong(songs[0], 0, it, now = 2).book }) {
            assertEquals(made.items to made.source, after.queue(made.id)!!.let { it.items to it.source })
        }
        val kept = BackupFixtures.contents(BackupFixtures.zip(BackupSnapshot(queues = book))).queues!!
        assertEquals(listOf(null to "", null to ""), kept.queues.map { it.name to it.source.name })
        assertEquals(songs.map { it.path }, kept.queue(made.id)!!.items.map { it.song.path })
    }

    @Test
    fun aRowSwipedOpenIsDraggedByItselfAndNotByItsMoreOrDelete() {
        val core = PlayerGraph.core(compose.activity)
        queue(current = 0, positionMs = 0) { QueuePage(Page.Queues) }
        // Made up goes to Recent, where a queue has both.
        compose.runOnUiThread { core.change { it.play(listOf(SongRef("/storage/emulated/0/Music/KJB test/Paper Lantern.mp3")), 0, QueueSource(SourceKind.FOLDER, "older", "Old songs"), now = 2).book } }
        compose.waitForIdle()
        val row = compose.onNodeWithText("Made up", substring = true)
        row.performTouchInput { swipeLeft() }
        for (word in listOf("lib_more", "queue_delete")) {
            compose.onNodeWithText(sharedWords(word)).performTouchInput { swipeRight(startX = centerX, endX = centerX + 140.dp.toPx()) }
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords(word)).assertIsDisplayed()
        }
        row.performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.onAllNodesWithText(sharedWords("queue_delete")).assertCountEquals(0)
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
            compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(sharedWords("lib_more"))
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
            compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(sharedWords("lib_more"))
            compose.waitForIdle()
            compose.onNodeWithText(compose.activity.getString(R.string.lib_play_next)).performClick()
            compose.waitForIdle()
            assertEquals("the Camp copy as it was", playing, book())
            // With no player here the Camp cannot read the songs, and says so: the Camp's answer, not the copy's.
            compose.onNodeWithText(sharedWords("camp_not_added_songs")).assertExists()
            compose.onNodeWithText(sharedWords("queue_play_next_done")).assertDoesNotExist()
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
                            asked += "next ${songs.map { it.path.substringAfterLast('/') }}"
                            return Undo { asked += "next undone" }
                        }

                        override fun delete(queueId: String): Undo {
                            asked += "delete $queueId"
                            return Undo { asked += "delete undone" }
                        }

                        override fun deleteAll(ids: Collection<String>): Undo {
                            asked += "all $ids"
                            return Undo { asked += "all undone" }
                        }

                        override fun pin(queueId: String, on: Boolean): Boolean {
                            asked += "pin $queueId $on"
                            return true
                        }

                        override fun rename(queueId: String, name: String): Boolean {
                            asked += "rename $queueId $name"
                            return true
                        }
                    }
                }
            },
        ) { page?.let { QueuePage(it) } ?: QueueSheet(onClose = {}) }
        compose.onNodeWithText("Lantern Moss 4.mp3").performClick()
        compose.waitForIdle()
        val handle = compose.onNodeWithContentDescription(sharedWords("queue_move", "Lantern Moss 2.mp3"))
        for (move in listOf("queue_move_up", "queue_move_down")) {
            handle.onParent().performCustomAccessibilityActionWithLabel(sharedWords(move))
            compose.waitForIdle()
        }
        val row = handle.onParent().fetchSemanticsNode().size.height
        handle.performTouchInput {
            down(center)
            repeat(25) { moveBy(Offset(0f, row / 10f)) }
            up()
        }
        compose.waitForIdle()
        handle.onParent().performCustomAccessibilityActionWithLabel(sharedWords("queue_remove"))
        compose.waitForIdle()
        undoIt()
        page = Page.Queue(playing.id)
        compose.waitForIdle()
        // The button is measured with its word and without; the first is the one placed.
        compose.onAllNodesWithContentDescription(sharedWords("queue_from_start")).onFirst().performClick()
        compose.waitForIdle()
        // Made up goes to Recent, where a queue can be deleted.
        compose.runOnUiThread { PlayerGraph.core(compose.activity).change { it.play(listOf(SongRef("/storage/emulated/0/Music/KJB test/Paper Lantern.mp3")), 0, QueueSource(SourceKind.FOLDER, "older", "Old songs"), now = 2).book } }
        page = Page.Queues
        compose.waitForIdle()
        compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(sharedWords("lib_more"))
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.lib_play_next)).performClick()
        compose.waitForIdle()
        undoIt(sharedWords("queue_play_next_done"))
        for (row in listOf("queue_pin", "queue_rename")) {
            compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(sharedWords("lib_more"))
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords(row)).performClick()
            compose.waitForIdle()
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("Made up songs")
        compose.onNodeWithText(sharedWords("queue_rename")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(sharedWords("queue_delete"))
        compose.waitForIdle()
        undoIt(sharedWords("queue_deleted"))
        compose.onNodeWithText(sharedWords("queues_clear_all")).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(sharedWords("queues_clear_all")).onLast().performClick()
        compose.waitForIdle()
        undoIt(sharedPlural("queues_deleted", 1, "1"))
        page = Page.Queue(playing.id)
        compose.waitForIdle()
        compose.onNodeWithContentDescription(sharedWords("queue_delete_button")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("queue_delete")).performClick()
        compose.waitForIdle()
        undoIt()
        val id = playing.id
        assertEquals(
            listOf(
                "jump $id 3", "move $id 1 0", "move $id 1 2", "move $id 1 3", "remove $id ${playing.items[1].uid}", "remove undone",
                "start $id", "next ${songs.map { it.path.substringAfterLast('/') }}", "next undone", "pin $id true", "rename $id Made up songs",
                "delete $id", "delete undone", "all [$id]", "all undone", "delete $id", "delete undone",
            ),
            asked,
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun keepSelectedAndDeleteSelectedAndThePinSayWhatTheyDidAndUndoBringsTheQueuesBack() {
        val core = PlayerGraph.core(compose.activity)
        queue(current = 0, positionMs = 0) {
            QueuePage(Page.Queues)
            Box(Modifier.fillMaxSize().wrapContentHeight(Alignment.Bottom)) { LocalNavigator.current.selectionBar?.invoke() }
        }
        // Made up, Old songs and Night Ferry go to Recent, in that order, under Paper Lantern playing.
        for ((at, name) in listOf("Old songs", "Night Ferry", "Paper Lantern").withIndex()) {
            compose.runOnUiThread { core.change { it.play(listOf(SongRef("/storage/emulated/0/Music/KJB test/$name.mp3")), 0, QueueSource(SourceKind.FOLDER, name, name), now = 2L + at).book } }
        }
        compose.waitForIdle()
        fun left() = core.book.value.others.map { it.source.name }.toSet()
        fun tap(node: SemanticsNodeInteraction) {
            node.performClick()
            compose.waitForIdle()
        }
        fun select(vararg names: String) {
            tap(compose.onNodeWithContentDescription(sharedWords("queues_select")))
            names.forEach { tap(compose.onNodeWithText(it, substring = true)) }
        }
        for ((row, said) in listOf("queue_pin" to "queue_pinned_toast", "queue_unpin" to "queue_unpinned_toast", "queue_pin" to "queue_pinned_toast")) {
            compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(sharedWords("lib_more"))
            compose.waitForIdle()
            tap(compose.onNodeWithText(sharedWords(row)))
            says(sharedWords(said))
        }
        val all = setOf("Made up", "Old songs", "Night Ferry")
        select("Old songs", "Night Ferry")
        tap(compose.onNodeWithText(sharedWords("queues_delete_selected")))
        assertEquals(setOf("Made up"), left())
        undoIt(sharedPlural("queues_deleted", 2, "2"))
        assertEquals(all, left())
        // One is kept and two go, the pinned one too: each question and the message have their own count.
        select("Old songs")
        tap(compose.onNodeWithText(sharedWords("queues_keep_selected")))
        compose.onNodeWithText(sharedPlural("queues_keep_title", 1, "1")).assertExists()
        compose.onNodeWithText(sharedPlural("queues_keep_text", 2, "2")).assertExists()
        assertEquals("asked first", all, left())
        tap(compose.onNodeWithText(sharedPlural("queues_delete_others", 2, "2")))
        assertEquals(setOf("Old songs"), left())
        undoIt(sharedPlural("queues_deleted", 2, "2"))
        assertEquals(all, left())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aQueueDeletedAsItsWordsFailToReadStillComesBackOnUndo() {
        val core = PlayerGraph.core(compose.activity)
        val deleted = queue(current = 0, positionMs = 0) { QueuePage(Page.Queues) }.id
        compose.runOnUiThread { core.change { it.play(listOf(SongRef("/storage/emulated/0/Music/KJB test/Paper Lantern.mp3")), 0, QueueSource(SourceKind.FOLDER, "older", "Old songs"), now = 2).book } }
        compose.waitForIdle()
        val delete = sharedWords("queue_delete")
        val said = sharedWords("queue_deleted")
        val read = holdWords("queue_deleted")
        compose.onNodeWithText("Made up", substring = true).performCustomAccessibilityActionWithLabel(delete)
        read.completeExceptionally(IllegalStateException("no words"))
        compose.waitForIdle()
        assertEquals(emptyList<String>(), core.book.value.others.map { it.id })
        undoIt(said)
        assertEquals(listOf(deleted), core.book.value.others.map { it.id })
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
            return compose.onAllNodes(hasContentDescription(", " + sharedWords("queues_playing"), substring = true)).fetchSemanticsNodes().isNotEmpty()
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
            assertTrue("$screen, another queue on", seen(if (screen is Page.Queue) sharedWords("queue_resume") else "Paper Lantern.mp3"))
        }
    }

    @Test
    fun aPhoneWithoutTheSongSheetsAndSuggestionsKeepsRemoveAndAsksForNeither() {
        // The iPhone's switches: a song in the library, a suggested one and the last ones near would ask for each.
        val book = QueueBook().play(songs.take(2), 0, source, now = 1).book.let { made ->
            made.copy(queues = made.queues.map { it.copy(items = it.items.map { item -> item.copy(suggested = Suggested.AUTOPLAY) }, unshuffled = it.items.map { item -> item.uid }, smart = true) })
        }
        val read = Library.of(songs.map { song(it.path.removePrefix("/storage/emulated/0/")) }, Settings())
        val removed = mutableListOf<Long>()
        var on by mutableStateOf(false)
        var page by mutableStateOf(false)
        val asked = mutableSetOf<String>()
        queue(
            current = 0,
            positionMs = 0,
            graph = { app ->
                object : UiGraph by app {
                    override val features get() = app.features.copy(songSheets = on, suggestions = on)
                    override val player = object : PlayerUiPort by app.player {
                        override val book = MutableStateFlow(book)
                        override val ui = MutableStateFlow<PlayerUi?>(null)
                        override val library = MutableStateFlow<Library?>(read)
                        override fun remove(queueId: String, uid: Long): Undo? {
                            removed += uid
                            return null
                        }
                    }

                    @Composable
                    override fun rememberReason(queue: Queue, item: QueueItem): String? {
                        asked += "reason"
                        return null
                    }

                    @Composable
                    override fun SmartShuffleCard() {
                        asked += "smart"
                    }

                    @Composable
                    override fun AutoplayCard(queue: Queue) {
                        asked += "autoplay"
                    }

                    override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(read))
                }
            },
        ) { key(on, page) { if (page) OneQueuePage(book.currentId!!) else QueueSheet(onClose = {}) } }
        val more = sharedWords("queue_song_more", "Lantern Moss 2")
        val addAll = sharedWords("queue_add_all", sharedPlural("lib_songs", 2, "2"))
        for (shown in listOf(false, true)) {
            page = shown
            compose.waitForIdle()
            compose.onNodeWithContentDescription(addAll).assertDoesNotExist()
            compose.onNodeWithContentDescription(more).performClick()
            compose.onNodeWithText(sharedWords("queue_remove")).performClick()
            compose.waitForIdle()
        }
        assertEquals(List(2) { book.current!!.items[1].uid }, removed)
        assertEquals(emptySet<String>(), asked)
        // With both on, as Android has them, each is asked, the page offers Add all, and "⋯" opens the song sheet.
        on = true
        for (shown in listOf(true, false)) {
            page = shown
            compose.waitForIdle()
            if (shown) compose.onNodeWithContentDescription(addAll).assertExists()
            assertEquals(setOf("reason", "smart", "autoplay"), asked)
            compose.onNodeWithContentDescription(more).performClick()
            compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); compose.onAllNodesWithText(sharedWords("lib_remove_from_queue")).fetchSemanticsNodes().isNotEmpty() }
            asked.clear()
        }
        assertEquals("nothing more removed", 2, removed.size)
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

    /** Waits for the message saying [words]: the Queue sheet reads its own after the change, the Queues page before it. */
    private fun says(words: String) {
        runCatching { compose.waitUntil(10_000) { shadowOf(Looper.getMainLooper()).idle(); compose.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty() } }
        compose.waitForIdle()
        compose.onNodeWithText(words).assertExists()
    }

    /** Undo on the message shown, which says [said] where the test names it. */
    private fun undoIt(said: String? = null) {
        if (said != null) says(said)
        says(undo)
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

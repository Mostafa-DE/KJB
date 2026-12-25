package app.lyrify.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.lifecycleScope
import app.lyrify.R
import app.lyrify.books.BooksGraph
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.dupes.AudioLibrary
import app.lyrify.dupes.Duplicates
import app.lyrify.dupes.DuplicatesStore
import app.lyrify.dupes.LibraryRead
import app.lyrify.dupes.trashFile
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.HuddleGraph
import app.lyrify.library.Deleted
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.Bookmark
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.Undo
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayStats
import app.lyrify.stats.StatsGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createTempDirectory

/**
 * Every list's "⋯" opens the player's song sheet (ux1, the owner's 4.2 notes item 6): the song at its head, Add to, Share
 * and Send to a friend as big buttons, then Go to, Playback and Edit under their titles, with the rows of where it was
 * opened (Remove from playlist in a playlist, Remove from queue in a queue) and none of the player's own (Speed and the
 * rest). The big buttons do from a list what they do in the player. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class SongMenuSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val lantern = made("01 Paper Lantern", "Paper Lantern")
    private val bell = made("02 Tide Bell", "Tide Bell")
    private val ui = LibraryUi(LibraryState.Ready(Library.of(listOf(lantern, bell), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))

    private fun text(id: Int) = compose.activity.getString(id)

    @Test(timeout = TIMEOUT_MS)
    fun aLibrarySongsMoreOpensThePlayersSheetWithTheListsRows() {
        list { list -> songRows(list) }
        more("Tide Bell")
        // The head and the big buttons, then the parts under the player's titles.
        listOf("player_menu_add_to", "share", "huddle_send", "player_menu_go_to", "player_menu_playback", "player_menu_edit")
            .forEach { compose.onNodeWithText(sharedWords(it)).assertExists() }
        // The list's own rows and the player's Go to tiles.
        listOf(
            "player_menu_album", "player_menu_artist", "suggest_more_like", "lib_play_next", "suggest_keep_mood", "lib_favourite",
            "lib_lyrics", "player_menu_tone", "lib_song_info", "lib_edit_tags", "lib_hide", "lib_move_to_trash",
        ).forEach { compose.onNodeWithText(sharedWords(it)).assertExists() }
        // None of the player's own, and no row of a playlist's or a queue's.
        listOf("player_menu_speed", "player_menu_equalizer", "player_menu_play_on", "lib_remove_from_playlist", "lib_remove_from_queue")
            .forEach { compose.onAllNodesWithText(sharedWords(it)).assertCountEquals(0) }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aPlaylistsMoreAddsRemoveFromPlaylist() {
        list { list -> songRows(list, place = { SheetPlace.Playlist("p1", it) }) }
        more("Paper Lantern")
        compose.onNodeWithText(sharedWords("player_menu_go_to")).assertExists()
        compose.onNodeWithText(sharedWords("lib_remove_from_playlist")).assertExists()
        compose.onAllNodesWithText(sharedWords("lib_remove_from_queue")).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aQueuesSongOpensThePlayersSheetWithRemoveFromQueue() {
        val sheets = SongSheets(OpenSheet.Menu(bell.ref, SheetPlace.Queue("made-up queue", 7)))
        compose.setContent { Shell { SongSheetsHost(sheets, ui) } }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("player_menu_go_to")).assertExists()
        compose.onNodeWithText(sharedWords("lib_remove_from_queue")).assertExists()
        compose.onAllNodesWithText(sharedWords("lib_remove_from_playlist")).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aQueuesSuggestionHasItsChoicesOnceTheQueuesAreReadAndWhyThisOpensItsSheet() {
        // The sheet kept across a restart, drawn before the queues are read (Grok, ux1): its rows follow them.
        queue(read = false)
        val sheets = SongSheets(OpenSheet.Menu(bell.ref, SheetPlace.Queue("made-up queue", 2)))
        compose.setContent { Shell { SongSheetsHost(sheets, ui) } }
        compose.waitForIdle()
        compose.onAllNodesWithText(sharedWords("suggest_not_now")).assertCountEquals(0)
        queue()
        compose.onNodeWithText(sharedWords("suggest_not_now")).assertExists()
        compose.onNodeWithText(sharedWords("suggest_why")).performClick()
        compose.waitForIdle()
        // Why this? in the sheet's window, the song sheet gone from it.
        compose.onAllNodesWithText(sharedWords("player_menu_go_to")).assertCountEquals(0)
        compose.onNodeWithText(sharedWords("suggest_why")).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun addToTheCampSaysTheMostAtOnceAndThatASongItCannotTakeDidNotGo() {
        val camp = HuddleGraph.camp(compose.activity)
        camp.putView(CampView(CampPhase.HOSTING, "camp-1", null, "Wren"))
        try {
            val sheets = SongSheets(OpenSheet.AddTo(List(11) { SongRef("Music/Made Up/Song $it.mp3") }, null, "11 songs"))
            compose.setContent { Shell { Box { ToastSlot(); SongSheetsHost(sheets, ui) } } }
            compose.waitForIdle()
            compose.onNodeWithText("Up to 10 songs at a time", useUnmergedTree = true).assertExists()
            compose.runOnIdle { sheets.show(OpenSheet.AddTo(listOf(bell.ref), null, "Tide Bell")) }
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords("camp_add"), useUnmergedTree = true).performClick()
            settle()
            // With no player here the Camp cannot read the song: the toast says it did not go.
            compose.onNodeWithText(sharedWords("camp_not_added")).assertExists()
        } finally {
            camp.putView(CampView())
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun removeFromQueueTakesTheSongOutWithUndoAndSaysNothingForARowAlreadyGone() {
        queue()
        val gone = SongSheets(OpenSheet.Menu(bell.ref, SheetPlace.Queue("made-up queue", 9)))
        compose.setContent { Shell { Box { ToastSlot(); SongSheetsHost(gone, ui) } } }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("lib_remove_from_queue")).performScrollTo().performClick()
        // Bounded: its words are read off the main thread, and a toast, if one comes, comes well within this.
        runCatching { compose.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); compose.onAllNodesWithText(sharedWords("lib_removed_from_queue")).fetchSemanticsNodes().isNotEmpty() } }
        compose.onAllNodesWithText(sharedWords("lib_removed_from_queue")).assertCountEquals(0)
        compose.runOnIdle { gone.show(OpenSheet.Menu(bell.ref, SheetPlace.Queue("made-up queue", 2))) }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("lib_remove_from_queue")).performScrollTo().performClick()
        settle()
        assertEquals(listOf(1L), book().items.map { it.uid })
        // Its words are read off the main thread.
        compose.waitUntil(5_000) { compose.onAllNodesWithText(sharedWords("lib_removed_from_queue")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(text(R.string.lib_undo)).performClick()
        settle()
        assertEquals(listOf(1L, 2L), book().items.map { it.uid })
    }

    @Test(timeout = TIMEOUT_MS)
    fun hideAndRemoveFromPlaylistChangeTheGraphsOwnSettingsAndPlaylists() {
        val stored = MutableStateFlow(Settings())
        val removed = mutableListOf<Pair<String, Set<Int>>>()
        val ferry = LibraryUi(ui.state, ui.settings, PlaylistsState(playlists = listOf(Playlist("p1", "Night Ferry", listOf(lantern.ref, bell.ref), createdAt = 1))), ledgerState = mutableStateOf(LedgerState()))
        val sheets = SongSheets(OpenSheet.Menu(bell.ref, SheetPlace.Playlist("p1", 1)))
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app) {
                object : UiGraph by app {
                    override val settings = object : SettingsStore {
                        override val settings = stored
                        override suspend fun update(change: (Settings) -> Settings) = true.also { stored.value = change(stored.value) }
                    }
                    override val playlists = object : PlaylistStore by app.playlists {
                        override suspend fun removeAt(id: String, positions: Set<Int>) = removed.add(id to positions)
                    }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) { Shell { Box { ToastSlot(); SongSheetsHost(sheets, ferry) } } }
        }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("lib_remove_from_playlist")).performScrollTo().performClick()
        settle()
        assertEquals(listOf("p1" to setOf(1)), removed)
        assertEquals(emptyList<SongRef>(), stored.value.library.hiddenSongs)
        // Its message floats over the next sheet's last rows, whenever its words are read: it goes before a row is tapped.
        val said = sharedWords("lib_removed_from", "Night Ferry")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(said).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(said).performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitForIdle()
        compose.onAllNodesWithText(said).assertCountEquals(0)
        compose.runOnIdle { sheets.show(OpenSheet.Menu(bell.ref, SheetPlace.Playlist("p1", 1))) }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("lib_hide")).performScrollTo().performClick()
        settle()
        assertEquals(listOf(bell.ref), stored.value.library.hiddenSongs)
        assertEquals(1, removed.size)
        compose.waitUntil(5_000) { listOf(sharedWords("lib_hidden"), text(R.string.lib_undo)).all { compose.onAllNodesWithText(it).fetchSemanticsNodes().size == 1 } }
        compose.onNodeWithText(text(R.string.lib_undo)).performClick()
        settle()
        assertEquals(emptyList<SongRef>(), stored.value.library.hiddenSongs)
    }

    @Test(timeout = TIMEOUT_MS)
    fun withoutATrashASongIsDeletedForGoodInWordsThatSaySoAndWhatCameOfItIsSaid() {
        val asked = mutableListOf<List<String>>()
        var answer: Deleted? = null
        var acted = 0
        lateinit var toasts: ToastState
        val sheets = SongSheets()
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app) {
                object : UiGraph by app {
                    override val features = app.features.copy(trash = false)
                    override val songTools = null
                    override val deleteSongs: suspend (List<Song>) -> Deleted? = { songs -> answer.also { asked += songs.map { it.title } } }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                Shell {
                    toasts = LocalToasts.current
                    SongSheetsHost(sheets, ui) { acted++ }
                }
            }
        }
        fun said(words: String) {
            waitFor("\"$words\" is said", 5_000, { listOf("${toasts.current?.toast?.text}") }) { shadowOf(Looper.getMainLooper()).idle(); toasts.current?.toast?.text == words }
            compose.runOnIdle { toasts.current?.dismiss() }
        }
        val both = listOf(lantern.ref, bell.ref)
        compose.runOnIdle { sheets.show(OpenSheet.Menu(bell.ref)) }
        compose.waitForIdle()
        compose.onAllNodesWithText("Move to trash").assertCountEquals(0)
        compose.onNodeWithText("Delete from phone").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete “Tide Bell”?").assertExists()
        compose.onNodeWithText("It's deleted from your phone and leaves your playlists and queues. You can't bring it back.").assertExists()
        assertEquals("asked before the yes", emptyList<List<String>>(), asked)
        answer = Deleted(listOf(bell.ref), left = 0)
        compose.onNodeWithText("Delete from phone").performClick()
        said("Song deleted")
        assertNull(sheets.open)
        assertEquals(listOf(listOf("Tide Bell")) to 1, asked to acted)

        compose.runOnIdle { sheets.show(OpenSheet.More(both)) }
        compose.waitForIdle()
        compose.onAllNodesWithText("Move to trash").assertCountEquals(0)
        compose.onNodeWithText("Delete from phone").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete 2 songs?").assertExists()
        compose.onNodeWithText("They're deleted from your phone and leave your playlists and queues. You can't bring them back.").assertExists()
        answer = Deleted(both, left = 0)
        compose.onNodeWithText("Delete from phone").performClick()
        said("2 songs deleted")
        assertEquals(2, acted)

        // With any song left the selection stays, to try them again.
        val left = List(2) { SongRef("Music/Made Up/Gone $it.mp3") }
        for ((songs, answered, words) in listOf(
            // One that left the library meanwhile: none is asked for.
            Triple(both + left, Deleted(both + left, left = 0), "This song changed. Try again."),
            Triple(both, Deleted(listOf(lantern.ref), left = 1), "1 deleted. 1 couldn't be deleted and is still on your phone."),
            Triple(both, Deleted(both, left = 3), "2 deleted. 3 couldn't be deleted and are still on your phone."),
            Triple(listOf(bell.ref), Deleted(emptyList(), left = 1), "Couldn't delete the song. Try again."),
            Triple(both, Deleted(emptyList(), left = 2), "Couldn't delete the 2 songs. Try again."),
            Triple(both, null, "This song changed. Try again."),
        )) {
            answer = answered
            compose.runOnIdle { sheets.show(OpenSheet.Trash(songs)) }
            compose.waitForIdle()
            compose.onNodeWithText("Delete from phone").performClick()
            said(words)
        }
        assertEquals(2, acted)
        assertEquals(listOf(listOf("Tide Bell"), listOf("Paper Lantern", "Tide Bell")) + List(2) { listOf("Paper Lantern", "Tide Bell") } + listOf(listOf("Tide Bell")) + List(2) { listOf("Paper Lantern", "Tide Bell") }, asked)
    }

    /** The song sheets over [listed] where songs are deleted for good, [delete] doing it. */
    private fun deleting(sheets: SongSheets, listed: () -> LibraryUi, delete: suspend (List<Song>) -> Deleted?) = compose.setContent {
        val app = LocalUiGraph.current
        val graph = remember(app) {
            object : UiGraph by app {
                override val deleteSongs: suspend (List<Song>) -> Deleted? = delete
            }
        }
        CompositionLocalProvider(LocalUiGraph provides graph) { Shell { SongSheetsHost(sheets, listed()) } }
    }

    @Test(timeout = TIMEOUT_MS)
    @Config(qualifiers = "w375dp-h667dp-xhdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aSongOfALongNameIsAskedAboutWithBothButtonsWhole() {
        val long = LibraryUi(LibraryState.Ready(Library.of(listOf(bell.copy(title = "Tide Bell ".repeat(40))), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        deleting(SongSheets(OpenSheet.Trash(listOf(bell.ref))), { long }) { error("nothing is confirmed") }
        compose.waitForIdle()
        val (cancel, delete) = listOf("remove_cancel", "lib_song_delete").map { compose.onNodeWithText(sharedWords(it)).getUnclippedBoundsInRoot() }
        // Pushed out by the name, both lie on one spot below the card.
        assertTrue("$cancel and $delete", cancel.bottom <= delete.top && delete.bottom <= 667.dp - 48.dp)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theSongDeletedIsTheOneListedWhenTheQuestionCameNotAFilePutInItsPlaceSince() {
        val asked = mutableListOf<Song>()
        var listed by mutableStateOf(ui)
        val sheets = SongSheets(OpenSheet.Trash(listOf(bell.ref)))
        deleting(sheets, { listed }) { songs -> null.also { asked += songs } }
        compose.waitForIdle()
        listed = LibraryUi(LibraryState.Ready(Library.of(listOf(lantern, bell.copy(title = "Low Sun", sizeBytes = 7)), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        compose.waitForIdle()
        compose.onNodeWithText("Delete “Tide Bell”?").assertExists()
        compose.onNodeWithText("Delete from phone").performClick()
        settle()
        assertEquals(listOf(bell), asked)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongPickedWhileADeleteRunsStaysPicked() {
        val answers = Channel<Deleted?>()
        lateinit var page: PageSongs
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app) {
                object : UiGraph by app {
                    override val deleteSongs: suspend (List<Song>) -> Deleted? = { answers.receive() }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                Shell { SongPageFrame(ui, listOf(lantern, bell), QueueSource(SourceKind.SONGS, "songs", ""), topBar = { _, _ -> }) { list, _ -> page = list } }
            }
        }
        for ((left, kept) in listOf(1 to setOf(lantern.path, bell.path), 0 to setOf(bell.path))) {
            compose.runOnIdle { page.onSelection(SongSelection(setOf(lantern.path))) }
            compose.waitForIdle()
            compose.runOnIdle { page.sheets.show(OpenSheet.Trash(listOf(lantern.ref))) }
            compose.waitForIdle()
            compose.onNodeWithText("Delete from phone").performClick()
            compose.waitForIdle()
            compose.runOnIdle { page.onSelection(page.selection.toggle(bell)) }
            compose.waitForIdle()
            assertTrue("the delete runs", answers.trySend(Deleted(if (left == 0) listOf(lantern.ref) else emptyList(), left)).isSuccess)
            settle()
            assertEquals("$left left", kept, page.selection.paths)
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun whereAFeatureIsOffNoSheetHasItsRowsAndItsSlotsAreNotAsked() {
        var on by mutableStateOf(true)
        val sheets = SongSheets()
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app, on) {
                object : UiGraph by app {
                    override val features = if (on) app.features else app.features.copy(tones = false, tagEditing = false, coversTags = false, trash = false, sendSongs = false, playCounts = false, suggestions = false, books = false, lyricsLookup = false, tools = false)
                    override val songTools = object : SongTools by app.songTools!! {
                        @Composable
                        override fun rememberMoveToTrash(): (List<Song>?, () -> Unit) -> Unit = if (on) app.songTools!!.rememberMoveToTrash() else error("asked for a trash")

                        @Composable
                        override fun rememberSongPlays(song: SongRef): PlaysInfo? = if (on) app.songTools!!.rememberSongPlays(song) else error("asked for plays")
                    }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) { Shell { key(on) { SongSheetsHost(sheets, ui) } } }
        }
        // All of each sheet's rows, those of the features first; the song's head has its artist's and album's links.
        fun words(vararg names: String) = names.map { sharedWords(it) }
        val rows = listOf(
            OpenSheet.Menu(bell.ref) to (
                words("huddle_send", "suggest_more_like", "suggest_keep_mood", "lib_lyrics", "player_menu_tone", "cut_row", "lib_edit_tags", "tools_covers", "book_mark", "lib_hide", "lib_move_to_trash") to
                    words("player_menu_add_to", "share", "lib_favourite", "player_menu_album", "player_menu_artist", "lib_play_next", "lib_song_info") + "Kit Calloway" + "Road Trip"
                ),
            OpenSheet.Info(bell.ref) to (
                words("lib_edit_tags", "lib_info_plays", "lib_info_last_played", "lib_lyrics") to
                    words("lib_info_title", "lib_info_artist", "lib_info_album", "lib_info_length", "lib_info_file", "lib_info_format")
                ),
            OpenSheet.More(listOf(bell.ref)) to (words("lib_edit_tags", "lib_hide", "lib_move_to_trash") to words("lib_song_info")),
        )
        // Each thing to tap and each of Song info's lines, by its first words.
        fun shown() = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().mapNotNull { node ->
            val lines = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
            lines.firstOrNull()?.text.takeIf { SemanticsActions.OnClick in node.config || lines.size > 1 }
        }.sorted()
        for (has in listOf(true, false)) {
            on = has
            for ((sheet, words) in rows) {
                val (featured, always) = words
                compose.runOnIdle { sheets.show(sheet) }
                // Song info's plays are read off the main thread.
                val due = (if (has) featured + always else always).sorted()
                waitFor("$sheet, features $has, has $due", 5_000, ::shown) { shown() == due }
            }
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun withoutTheAppsOwnToolsNoRowOfTheirsIsDrawnThoughEveryFeatureIsOn() {
        queue()
        var has by mutableStateOf(true)
        val sheets = SongSheets()
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app, has) {
                object : UiGraph by app {
                    override val songTools = app.songTools.takeIf { has }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) { Shell { key(has) { SongSheetsHost(sheets, ui) } } }
        }
        // Every row, with its words on the sheet of a suggestion in a queue: only a playlist's and the player's own aren't there.
        val words = SheetRow.entries.associateWith { row ->
            when (row) {
                SheetRow.ADD_TO -> "player_menu_add_to"
                SheetRow.SHARE -> "share"
                SheetRow.SEND -> "huddle_send"
                SheetRow.NOT_NOW -> "suggest_not_now"
                SheetRow.NEVER -> "suggest_never"
                SheetRow.WHY -> "suggest_why"
                SheetRow.FAVOURITE -> "lib_favourite"
                SheetRow.ALBUM -> "player_menu_album"
                SheetRow.ARTIST -> "player_menu_artist"
                SheetRow.MORE_LIKE -> "suggest_more_like"
                SheetRow.PLAY_NEXT -> "lib_play_next"
                SheetRow.KEEP_MOOD -> "suggest_keep_mood"
                SheetRow.LYRICS -> "lib_lyrics"
                SheetRow.TONE -> "player_menu_tone"
                SheetRow.CUT -> "cut_row"
                SheetRow.SONG_INFO -> "lib_song_info"
                SheetRow.EDIT_TAGS -> "lib_edit_tags"
                SheetRow.COVERS_TAGS -> "tools_covers"
                SheetRow.BOOK -> "book_mark"
                SheetRow.REMOVE_FROM_QUEUE -> "lib_remove_from_queue"
                SheetRow.HIDE -> "lib_hide"
                SheetRow.MOVE_TO_TRASH -> "lib_move_to_trash"
                SheetRow.REMOVE_FROM_PLAYLIST, SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS, SheetRow.PLAY_ON, SheetRow.EQUALIZER -> null
            }
        }.filterValues { it != null }
        fun there(word: String) = compose.onAllNodesWithText(sharedWords(word)).fetchSemanticsNodes().isNotEmpty()
        // How many things there are to tap once the rows [due] are there, by their words: a row whose words went missing still counts.
        fun taps(tools: Boolean, due: Set<SheetRow>): Int {
            compose.runOnIdle {
                has = tools
                sheets.show(OpenSheet.Menu(bell.ref, SheetPlace.Queue("made-up queue", 2)))
            }
            fun shown() = words.filterValues { there(it!!) }.keys
            // A suggestion's rows come once the queues are read.
            waitFor("tools $tools, has $due", 5_000, { shown().map { it.name } }) { shown() == due }
            return compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().size
        }
        val every = taps(tools = true, words.keys)
        val theirs = setOf(SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY, SheetRow.LYRICS, SheetRow.TONE, SheetRow.CUT, SheetRow.COVERS_TAGS, SheetRow.MOVE_TO_TRASH)
        assertEquals(every - theirs.size, taps(tools = false, words.keys - theirs))
        // Song info's plays, never asked for without the tools, so none comes late; and Move to trash of a selection.
        compose.runOnIdle { sheets.show(OpenSheet.Info(bell.ref)) }
        compose.waitForIdle()
        assertEquals(listOf("lib_info_format"), listOf("lib_info_format", "lib_info_plays").filter(::there))
        compose.runOnIdle { sheets.show(OpenSheet.More(listOf(bell.ref))) }
        compose.waitForIdle()
        assertEquals(listOf("lib_hide"), listOf("lib_hide", "lib_move_to_trash").filter(::there))
    }

    @Test(timeout = TIMEOUT_MS)
    fun whatThisPhonesOwnToolsDoIsAskedOfTheGraphForTheSheetsSong() {
        val asked = mutableListOf<String>()
        var acted = 0
        lateinit var toasts: ToastState
        val sheets = SongSheets()
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app) {
                object : UiGraph by app {
                    override val songTools = object : SongTools by app.songTools!! {
                        override fun openSongCoversTags(song: Song, nav: Navigator) {
                            asked += "covers ${song.title}"
                        }

                        @Composable
                        override fun ToneEditorFor(song: Song, entry: LedgerEntry?, onSaved: (Toast) -> Unit, onClose: () -> Unit) = LaunchedEffect(Unit) { onSaved(Toast("a tone of ${song.title}")) }

                        @Composable
                        override fun CutEditorFor(song: Song, onSaved: (Toast) -> Unit, onClose: () -> Unit) = LaunchedEffect(Unit) { onSaved(Toast("a cut of ${song.title}")) }

                        @Composable
                        override fun rememberMoveToTrash(): (List<Song>?, () -> Unit) -> Unit = { songs, onActed ->
                            asked += "trash ${songs?.map { it.title }}"
                            // As the app's own: a song that is gone ends no selection.
                            if (songs != null) onActed()
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                Shell {
                    toasts = LocalToasts.current
                    SongSheetsHost(sheets, ui) { acted++ }
                }
            }
        }
        fun row(words: String) {
            compose.runOnIdle { sheets.show(OpenSheet.Menu(bell.ref)) }
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords(words)).performScrollTo().performClick()
            compose.waitForIdle()
        }
        row("tools_covers")
        assertEquals(listOf("covers Tide Bell") to null, asked to sheets.open)
        row("player_menu_tone")
        compose.waitUntil("the tone kept is said", 5_000) { toasts.current?.toast?.text == "a tone of Tide Bell" }
        assertNull(sheets.open)
        compose.runOnIdle { toasts.current?.dismiss() }
        row("cut_row")
        compose.waitUntil("the cut kept is said", 5_000) { toasts.current?.toast?.text == "a cut of Tide Bell" }
        assertNull(sheets.open)
        asked.clear()
        // Asked for nothing till KJB's own dialog said yes, and a song gone meanwhile stops them all.
        for (songs in listOf(listOf(lantern.ref, bell.ref), listOf(lantern.ref, SongRef("Music/Made Up/Gone.mp3")))) {
            compose.runOnIdle { sheets.show(OpenSheet.Trash(songs)) }
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords("dupes_trash_confirm")).performClick()
            compose.waitForIdle()
            assertNull(sheets.open)
        }
        assertEquals(listOf("trash [Paper Lantern, Tide Bell]", "trash null"), asked)
        assertEquals(1, acted)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongsBookmarksAreOnItsSheetWithARowThatTakesItOutUnderThemOrWithNone() {
        var out by mutableStateOf(true)
        val marked = PlayerExtras(
            object : SongStateStorage {
                override suspend fun load() = SongState(bookmarks = mapOf(bell.path to listOf(Bookmark(1, 61_000, "Bridge"))))
                override suspend fun save(state: SongState) = true
            },
            CoroutineScope(Dispatchers.Unconfined),
        )
        val sheets = SongSheets(OpenSheet.Menu(bell.ref, SheetPlace.List))
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app, out) {
                object : UiGraph by app {
                    override val features = app.features.copy(tools = out, trash = out)
                    override val extras = marked
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) { Shell { key(out) { SongSheetsHost(sheets, ui) } } }
        }
        val words = listOf("book_mark", "bookmarks_title", "lib_hide", "lib_move_to_trash").map { sharedWords(it) }
        fun there() = (words + "Bridge").filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        // Down the sheet, once its bookmark is read.
        fun shown(rows: String): List<String> {
            compose.waitForIdle()
            waitFor("the bookmark $rows", 5_000, ::there) { "Bridge" in there() }
            return there().sortedBy { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top }
        }
        // From the last thing to tap to the sheet's end.
        fun under(): Float {
            val sheet = compose.onNode(hasScrollAction())
            sheet.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
            settle()
            val rows = compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasScrollAction()))
            return (sheet.getUnclippedBoundsInRoot().bottom - List(rows.fetchSemanticsNodes().size) { rows[it].getUnclippedBoundsInRoot().bottom }.max()).value
        }
        assertEquals(listOf(words[0], words[1], "Bridge", words[2], words[3]), shown("with rows under it"))
        val end = under()
        out = false
        assertEquals(listOf(words[0], words[1], "Bridge"), shown("with no row under it"))
        assertEquals("the line goes with the rows", end, under(), 0.5f)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSelectionsMoreWhoseSongsAreGoneCloses() {
        val sheets = SongSheets(OpenSheet.More(listOf(SongRef("Music/Made Up/Gone.mp3"))))
        compose.setContent { Shell { SongSheetsHost(sheets, ui) } }
        compose.waitForIdle()
        assertNull(sheets.open)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theAppsMoveToTrashEndsTheSelectionOnceThePhoneIsAskedAndNotForASongThatChanged() {
        val picked = listOf(lantern.copy(ref = lantern.ref.copy(mediaStoreId = 11)), bell.copy(ref = bell.ref.copy(mediaStoreId = 12)))
        val songs = LibraryUi(LibraryState.Ready(Library.of(picked, Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        // MediaStore has the songs as listed, but for one of another size.
        var changed: Long? = 12
        val work = CoroutineScope(Dispatchers.IO)
        val engine = Duplicates(
            library = object : AudioLibrary {
                override fun read(): LibraryRead = error("no scan here")

                override fun rows(ids: Collection<Long>) = picked.mapNotNull(::trashFile).filter { it.id in ids }.associate { it.id to if (it.id == changed) it.copy(size = 1) else it }
            },
            store = DuplicatesStore(File(compose.activity.filesDir, "duplicates-made-up.json")),
            cleanup = {},
            phoneTrash = { emptyMap() },
            scope = work,
            io = Dispatchers.IO,
            clock = { 0 },
        )
        // Made once per process: this test's own instead.
        val holder = Class.forName("app.lyrify.dupes.DuplicatesHolder")
        val made = holder.getDeclaredField("engine").apply { isAccessible = true }
        val before = made.get(null)
        made.set(null, engine)
        try {
            var acted = 0
            lateinit var toasts: ToastState
            val sheets = SongSheets()
            compose.setContent {
                Shell {
                    toasts = LocalToasts.current
                    SongSheetsHost(sheets, songs) { acted++ }
                }
            }
            fun said(): String {
                compose.runOnIdle { sheets.show(OpenSheet.Trash(picked.map { it.ref })) }
                compose.waitForIdle()
                compose.onNodeWithText(sharedWords("dupes_trash_confirm")).performClick()
                compose.waitUntil("the trash says something", TIMEOUT_MS / 4) { toasts.current != null }
                return toasts.current!!.toast.text.also { compose.runOnIdle { toasts.current?.dismiss() } }
            }
            assertEquals(text(R.string.lib_trash_changed) to 0, said() to acted)
            changed = null
            // A phone without MediaStore refuses, once it was asked.
            assertEquals(compose.activity.resources.getQuantityString(R.plurals.dupes_trash_refused, 2, 2) to 1, said() to acted)
        } finally {
            made.set(null, before)
            work.cancel()
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun coversAndTagsOnASongsSheetOpensTheReview() {
        lateinit var nav: Navigator
        val sheets = SongSheets(OpenSheet.Menu(bell.ref))
        compose.setContent {
            Shell {
                nav = LocalNavigator.current
                SongSheetsHost(sheets, ui)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("tools_covers")).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(Page.CoversTags) to null, nav.state.pages to sheets.open)
    }

    @Test(timeout = TIMEOUT_MS)
    fun notNowTakesASuggestionOutOfItsQueueAndTheGraphGetsTheWayBack() {
        queue()
        val held = mutableListOf<Pair<SongRef, Boolean>>()
        var back: Undo? = null
        val sheets = SongSheets(OpenSheet.Menu(bell.ref, SheetPlace.Queue("made-up queue", 2)))
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app) {
                object : UiGraph by app {
                    override val songTools = object : SongTools by app.songTools!! {
                        override suspend fun hold(toasts: ToastState, song: SongRef, never: Boolean, taken: Undo?) {
                            held += song to never
                            back = taken
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) { Shell { SongSheetsHost(sheets, ui) } }
        }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("suggest_not_now")).performClick()
        settle()
        assertEquals(listOf(bell.ref to false), held)
        assertEquals(listOf(1L), book().items.map { it.uid })
        compose.runOnUiThread { back?.undo() }
        settle()
        assertEquals(listOf(1L, 2L), book().items.map { it.uid })
    }

    @Test(timeout = TIMEOUT_MS)
    fun theSelectionsBarAddsItsSongsAsPickedWithHowMany() {
        val sheets = SongSheets()
        lateinit var nav: Navigator
        compose.setContent {
            Shell {
                nav = LocalNavigator.current
                SelectionHost(SongSelection(setOf(lantern.path, bell.path)), listOf(lantern, bell), loaded = true, ui, sheets) {}
                nav.selectionBar?.invoke()
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("lib_add")).performClick()
        compose.waitForIdle()
        assertEquals(OpenSheet.AddTo(listOf(lantern.ref, bell.ref), QueueSource(SourceKind.PICKED, "picked", "2 songs"), "Picked · 2 songs"), sheets.open)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theSelectionsMoreIsThereOnlyWithARowInItsSheet() {
        var rows by mutableStateOf(setOf<SheetRow>())
        var picked by mutableStateOf(SongSelection(setOf(lantern.path, bell.path)))
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = object : UiGraph by app {
                override val features = app.features.copy(tagEditing = SheetRow.EDIT_TAGS in rows, tools = SheetRow.HIDE in rows, trash = SheetRow.MOVE_TO_TRASH in rows)
            }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                Shell {
                    SelectionHost(picked, listOf(lantern, bell), loaded = true, ui, SongSheets()) {}
                    LocalNavigator.current.selectionBar?.invoke()
                }
            }
        }
        fun mores(): Int {
            compose.waitForIdle()
            return compose.onAllNodesWithText(sharedWords("lib_more")).fetchSemanticsNodes().size
        }
        assertEquals("two songs, no row", 0, mores())
        for (row in listOf(SheetRow.EDIT_TAGS, SheetRow.HIDE, SheetRow.MOVE_TO_TRASH)) {
            rows = setOf(row)
            assertEquals("two songs, $row", 1, mores())
        }
        rows = emptySet()
        picked = SongSelection(setOf(bell.path))
        assertEquals("one song, which has Song info", 1, mores())
    }

    @Test(timeout = TIMEOUT_MS)
    fun theSelectionPlaysThroughTheGraphsPlayerAndEndsWhenItsSongsWereSharedAndOnlyThen() {
        val both = SongSelection(setOf(lantern.path, bell.path))
        val refs = listOf(lantern.ref, bell.ref)
        var selection by mutableStateOf(both)
        var goes: Shared = Shared.TooMany
        val played = mutableListOf<Triple<List<SongRef>, Int, QueueSource>>()
        val shared = mutableListOf<List<String>>()
        lateinit var toasts: ToastState
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app) {
                object : UiGraph by app {
                    override val player = object : PlayerUiPort by app.player {
                        override fun play(songs: List<SongRef>, start: Int, source: QueueSource) {
                            played += Triple(songs, start, source)
                        }
                    }
                    override val shareSheet = object : ShareSheet {
                        override fun shareText(text: String): Boolean = error("a selection shares no text")

                        override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared = goes.also { shared += songs.map(title) }
                    }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                Shell {
                    toasts = LocalToasts.current
                    SelectionHost(selection, listOf(lantern, bell), loaded = true, ui, SongSheets()) { selection = it }
                    LocalNavigator.current.selectionBar?.invoke()
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("share")).performClick()
        compose.waitUntil(5_000) { toasts.current != null }
        assertEquals("Share up to 500 songs at once", toasts.current?.toast?.text)
        assertEquals(both, selection)
        goes = Shared.Opened
        compose.onNodeWithText(sharedWords("share")).performClick()
        compose.waitForIdle()
        assertEquals(List(2) { listOf("Paper Lantern", "Tide Bell") }, shared)
        assertEquals(SongSelection(), selection)
        compose.onAllNodesWithText(sharedWords("share")).assertCountEquals(0)
        compose.runOnIdle { selection = both }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("lib_play")).performClick()
        compose.waitForIdle()
        assertEquals(listOf(Triple(refs, 0, QueueSource(SourceKind.PICKED, "picked", "2 songs"))), played)
        assertEquals(SongSelection(), selection)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSecondTapOnShareWhileTheSongsFilesAreLookedUpSharesNothingMore() {
        var asked = 0
        val answers = Channel<Shared>()
        val picked = SongSelection(setOf(lantern.path, bell.path))
        lateinit var toasts: ToastState
        compose.setContent {
            val app = LocalUiGraph.current
            val graph = remember(app) {
                object : UiGraph by app {
                    override val shareSheet = object : ShareSheet {
                        override fun shareText(text: String): Boolean = error("a selection shares no text")

                        override suspend fun shareSongs(songs: List<Song>, title: (Song) -> String): Shared {
                            asked++
                            return answers.receive()
                        }
                    }
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                Shell {
                    toasts = LocalToasts.current
                    SelectionHost(picked, listOf(lantern, bell), loaded = true, ui, SongSheets()) {}
                    LocalNavigator.current.selectionBar?.invoke()
                }
            }
        }
        compose.waitForIdle()
        fun tap() {
            compose.onNodeWithText(sharedWords("share")).performClick()
            compose.waitForIdle()
        }
        fun begun(shares: Int) = compose.waitUntil("share $shares begins", 5_000) { compose.waitForIdle(); asked == shares }
        tap()
        begun(1)
        tap()
        assertEquals(1, asked)
        answers.trySend(Shared.TooMany)
        compose.waitUntil(5_000) { toasts.current != null }
        // Answered: the next tap shares again, the message still up.
        tap()
        begun(2)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongsLyricsSheetOffersSearchMyselfWhenNoLookupFoundLyricsAndItOpensTheSearch() {
        // u5fix: from Library or Search, a song with no lyrics had a sentence and no action; Search myself was only on the
        // player. Each status that leaves the song without lyrics KJB can find by itself offers it, and no other does: a
        // lookup's error and a song marked as having no singing too (council u5 round 2). Make synced for any plain lyrics,
        // a plain `.lrc` already beside the song too, as full lyrics offers it.
        val searches = listOf(
            LyricsStatus.NOT_FOUND, LyricsStatus.UNIDENTIFIED, LyricsStatus.DURATION_MISMATCH, LyricsStatus.AI_FAILED, LyricsStatus.AI_REJECTED, LyricsStatus.REMOVED,
            LyricsStatus.ERROR, LyricsStatus.INSTRUMENTAL, LyricsStatus.AI_INSTRUMENTAL,
        )
        val plain = listOf(LyricsStatus.PLAIN_ONLY, LyricsStatus.EXISTING_PLAIN)
        fun withStatus(status: LyricsStatus) = LedgerState(entries = mapOf(bell.path to LedgerEntry(bell.path, "Tide Bell", "Kit Calloway", durationMs = 200_000, status = status, updatedAt = 1)))
        val ledger = mutableStateOf(withStatus(LyricsStatus.SYNCED))
        val sheets = SongSheets(OpenSheet.Lyrics(bell.ref))
        compose.setContent {
            Shell { SongSheetsHost(sheets, LibraryUi(ui.state, ui.settings, ui.playlists, ledgerState = ledger)) }
        }
        LyricsStatus.entries.forEach { each ->
            compose.runOnIdle { ledger.value = withStatus(each) }
            compose.waitForIdle()
            compose.onAllNodesWithText(text(R.string.check_search_myself)).assertCountEquals(if (each in searches) 1 else 0)
            compose.onAllNodesWithText(text(R.string.lib_make_synced)).assertCountEquals(if (each in plain) 1 else 0)
        }
        compose.runOnIdle { ledger.value = withStatus(LyricsStatus.NOT_FOUND) }
        compose.onNodeWithText(text(R.string.check_search_myself)).performClick()
        compose.waitForIdle()
        // Search myself for the song, its title in the field.
        compose.onNodeWithText(text(R.string.check_search_hint)).assertExists()
        compose.onNodeWithText("Tide Bell").assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun aChapteredM4aIsSuggestedAsABookAndOneWithNoneIsNot() {
        val folder = createTempDirectory("kjb-books").toFile()
        try {
            // The device tests' files (tools/make_book_fixtures.py), under a song's extension.
            val (tale, plain) = listOf("lantern-qt-only" to "Lantern Tale", "lantern-no-chapters" to "Plain Lantern").map { (file, title) ->
                bell.copy(ref = SongRef(File("src/androidTest/assets/books/$file.m4b").copyTo(File(folder, "$title.m4a")).path), title = title)
            }
            val books = LibraryUi(LibraryState.Ready(Library.of(listOf(lantern, tale, plain), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
            val sheets = SongSheets(OpenSheet.Menu(tale.ref, SheetPlace.List))
            // Set by the second song's read alone: KJB reads the first's QuickTime chapters itself, and asks Media3 when a file has none.
            val media3Asked = AtomicBoolean()
            val watched = object : ContextWrapper(compose.activity) {
                override fun getApplicationContext(): Context {
                    if (Thread.currentThread().stackTrace.any { it.className.startsWith("androidx.media3.") }) media3Asked.set(true)
                    return super.getApplicationContext()
                }
            }
            compose.setContent {
                Shell { CompositionLocalProvider(LocalContext provides watched) { CompositionLocalProvider(LocalUiGraph provides rememberAndroidUiGraph(LocalToasts.current)) { SongSheetsHost(sheets, books) } } }
            }
            fun words() = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            waitFor("the first song looks like a book", TIMEOUT_MS / 4, ::words) { sharedWords("book_looks_like") in words() }
            assertFalse("Media3 asked for the first song", media3Asked.get())
            compose.runOnIdle { sheets.show(OpenSheet.Menu(plain.ref, SheetPlace.List)) }
            waitFor("Media3 is asked for the second song", TIMEOUT_MS / 4, ::words) { compose.waitForIdle(); media3Asked.get() }
            // That read is on Dispatchers.IO now: filesRead returns only once it is over.
            filesRead()
            compose.onNodeWithText(sharedWords("book_mark")).assertExists()
            compose.onAllNodesWithText(sharedWords("book_looks_like")).assertCountEquals(0)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aReaderOfChaptersThatComesAfterTheSheetIsAsked() {
        val tale = bell.copy(ref = SongRef("/storage/emulated/0/Music/KJB test/Road Trip/Lantern Tale.m4a"), title = "Lantern Tale")
        val books = LibraryUi(LibraryState.Ready(Library.of(listOf(tale), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        var reader by mutableStateOf<(suspend (Song) -> Boolean)?>(null)
        compose.setContent {
            Shell {
                SongMenuSheet(tale, tale.title, emptyList(), sheetRows(SheetPlace.List, album = false, artist = false, coversTags = false), onArtist = {}, onAlbum = null, onShareLyrics = null, onDismiss = {}, ui = books, hasChapters = reader) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("book_mark")).assertExists()
        compose.onAllNodesWithText(sharedWords("book_looks_like")).assertCountEquals(0)
        reader = { true }
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("book_looks_like")).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun songInfoSaysTheSongsPlays() {
        val sheets = SongSheets(OpenSheet.Info(lantern.ref))
        compose.setContent { Shell { SongSheetsHost(sheets, ui) } }
        compose.waitUntil(TIMEOUT_MS / 4) { compose.onAllNodesWithText(text(R.string.stats_not_played)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(sharedWords("lib_info_plays")) and hasText(text(R.string.stats_not_played))).assertExists()
        compose.onNode(hasText(sharedWords("lib_info_last_played")) and hasText(sharedWords("stats_never"))).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun songInfoCountsTheSongsPlaysAndSaysWhenTheLastWas() {
        val yesterday = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        val log = FakePlayLog(List(3) { LoggedPlay(lantern.ref, yesterday - TimeUnit.DAYS.toMillis(it.toLong()), 200_000, counted = true) })
        // The plays' figures are made once per process, over the log and library of their time: made here over this log.
        val made = StatsGraph::class.java.getDeclaredField("stats").apply { isAccessible = true }
        val before = made.get(StatsGraph)
        made.set(StatsGraph, PlayStats(log, library = { (ui.state as LibraryState.Ready).library }))
        try {
            val sheets = SongSheets(OpenSheet.Info(lantern.ref))
            compose.setContent { Shell { SongSheetsHost(sheets, ui) } }
            val times = compose.activity.resources.getQuantityString(R.plurals.stats_played_times, 3, "3")
            compose.waitUntil(TIMEOUT_MS / 4) { compose.onAllNodesWithText(times).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasText(sharedWords("lib_info_plays")) and hasText(times)).assertExists()
            compose.onNode(hasText(sharedWords("lib_info_last_played")) and hasText(sharedWords("stats_yesterday"))).assertExists()
        } finally {
            made.set(StatsGraph, before)
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun songInfoWritesTheFileTypeTheSameInAnyPhoneLanguage() {
        val glass = bell.copy(ref = SongRef("/storage/emulated/0/Music/KJB test/Road Trip/Harbour Glass.aiff"), title = "Harbour Glass")
        val songs = LibraryUi(LibraryState.Ready(Library.of(listOf(glass), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
        val before = Locale.getDefault()
        try {
            // Turkish upper-cases "i" to a dotted "İ".
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val sheets = SongSheets(OpenSheet.Info(glass.ref))
            compose.setContent { Shell { SongSheetsHost(sheets, songs) } }
            compose.waitForIdle()
            compose.onNode(hasText(sharedWords("lib_info_format")) and hasText("AIFF", substring = true)).assertExists()
        } finally {
            Locale.setDefault(before)
        }
    }

    /** A made-up queue playing Paper Lantern, then Tide Bell, which Autoplay put there; none while the queues are not [read]. */
    private fun queue(read: Boolean = true) {
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); core.ready.value }
        val items = listOf(QueueItem(1, lantern.ref), QueueItem(2, bell.ref, suggested = Suggested.AUTOPLAY))
        compose.runOnUiThread { core.change { if (read) QueueBook(queues = listOf(Queue("made-up queue", QueueSource(SourceKind.SONGS, "made-up", "Made up"), items)), currentId = "made-up queue") else QueueBook() } }
        settle()
    }

    private fun book(): Queue = PlayerGraph.core(compose.activity).book.value.queue("made-up queue")!!

    /** Waits till [done]; a wait that ran out says what was [shown]. */
    private fun waitFor(what: String, millis: Long, shown: () -> List<String>, done: () -> Boolean) = try {
        compose.waitUntil(what, millis, done)
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("$what: not after $millis ms, shown was ${shown()}", e)
    }

    private fun settle() {
        compose.waitForIdleAnyTime()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdleAnyTime()
    }

    @Test(timeout = TIMEOUT_MS)
    fun theBigButtonsWorkFromAList() {
        list { list -> songRows(list) }
        // Add to: the Add to sheet, in the same window.
        more("Tide Bell")
        compose.onNodeWithText(sharedWords("player_menu_add_to")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("lib_add_to_title")).assertExists()
        compose.onAllNodesWithText(sharedWords("player_menu_go_to")).assertCountEquals(0)
        compose.activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()
        // Send to a friend: Huddle's sheet, its title the button's words.
        more("Tide Bell")
        compose.onNodeWithText(sharedWords("huddle_send")).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(sharedWords("player_menu_go_to")).assertCountEquals(0)
        // Huddle's sheet shows once its state is read.
        compose.waitUntil(10_000) { compose.onAllNodesWithText(sharedWords("huddle_send")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(sharedWords("huddle_send")).assertExists()
        compose.activity.onBackPressedDispatcher.onBackPressed()
        compose.waitForIdle()
        // Share: the phone's share sheet takes over, and the song sheet closes.
        more("Tide Bell")
        compose.onNodeWithText(sharedWords("share")).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(sharedWords("player_menu_go_to")).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun shareOnASongWithLyricsAsksSongOrLyricsThenSharesTheWordsOrTheFile() {
        val folder = createTempDirectory("kjb-lyrics").toFile()
        try {
            File(folder, "01 Paper Lantern.lrc").writeText("[00:01.00]First made-up line\n[00:04.00]Second made-up line\n")
            File(folder, "02 Tide Bell.lrc").writeText("Only made-up line\n")
            val synced = lantern.copy(ref = SongRef("$folder/01 Paper Lantern.mp3"))
            val plain = bell.copy(ref = SongRef("$folder/02 Tide Bell.mp3"))
            val both = LibraryUi(LibraryState.Ready(Library.of(listOf(synced, plain), Settings())), Settings(), PlaylistsState(), ledgerState = mutableStateOf(LedgerState()))
            val sheets = SongSheets(null)
            // The shell's graph, from the activity: a share sheet opens over it.
            compose.setContent { Shell { CompositionLocalProvider(LocalUiGraph provides rememberAndroidUiGraph(LocalToasts.current)) { SongSheetsHost(sheets, both) } } }

            fun shareLyrics(song: Song) {
                compose.runOnIdle { sheets.show(OpenSheet.Menu(song.ref, SheetPlace.List)) }
                filesRead()
                compose.onNodeWithText(sharedWords("share")).performClick()
                compose.waitForIdle()
                compose.onNodeWithText("Song").assertExists()
                compose.onNodeWithContentDescription("Share lyrics").performClick()
                compose.waitForIdle()
            }

            fun sent(): Intent {
                compose.waitUntil(TIMEOUT_MS / 4) { shadowOf(compose.activity).peekNextStartedActivity() != null }
                return checkNotNull(shadowOf(compose.activity).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            }

            shareLyrics(synced)
            compose.onNodeWithContentDescription("Lyrics file, The synced .lrc, as it is").assertExists()
            compose.onNodeWithContentDescription("As text, The words, without times").performClick()
            assertEquals("Paper Lantern · Kit Calloway\n\nFirst made-up line\nSecond made-up line", sent().getStringExtra(Intent.EXTRA_TEXT))
            shareLyrics(synced)
            compose.onNodeWithContentDescription("Lyrics file, The synced .lrc, as it is").performClick()
            assertEquals("01 Paper Lantern.lrc", sent().getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.lastPathSegment)
            // Plain lyrics have no times to keep, so no file.
            shareLyrics(plain)
            compose.onNodeWithContentDescription("As text, The words, without times").assertExists()
            compose.onAllNodesWithContentDescription("Lyrics file, The synced .lrc, as it is").assertCountEquals(0)
        } finally {
            folder.deleteRecursively()
        }
    }

    /** MediaStore with [ids]' songs, by path. */
    class Media : ContentProvider() {
        var ids: Map<String, Int> = emptyMap()

        override fun onCreate(): Boolean = true

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(projection).also { rows -> selectionArgs.orEmpty().forEach { path -> ids[path]?.let { rows.addRow(arrayOf<Any>(it, path, "audio/mpeg")) } } }

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    @Test(timeout = TIMEOUT_MS)
    fun theAppsGraphSharesSongsAsTheirFilesInMediaStoreAndNoneWhenOneIsGone() = runBlocking {
        val media = Robolectric.setupContentProvider(Media::class.java, MediaStore.AUTHORITY)
        media.ids = mapOf(lantern.path to 11, bell.path to 12)
        val sheet = AndroidUiGraph(compose.activity, compose.activity.resources, ToastState()).shareSheet
        assertEquals(Shared.Opened, sheet.shareSongs(listOf(bell, lantern), Song::title))
        val send = shadowOf(compose.activity).nextStartedActivity?.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, send?.action)
        assertEquals(listOf(12, 11).map { "content://media/external/audio/media/$it" }, send?.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.map(Uri::toString))
        assertEquals(Shared.Opened, sheet.shareSongs(listOf(lantern)) { "Rook's lantern" })
        assertEquals("Rook's lantern", shadowOf(compose.activity).nextStartedActivity?.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.getStringExtra(Intent.EXTRA_SUBJECT))
        media.ids = mapOf(lantern.path to 11)
        assertEquals(Shared.NotFound(1), sheet.shareSongs(listOf(bell, lantern), Song::title))
        assertEquals(null, shadowOf(compose.activity).nextStartedActivity)
    }

    @Test(timeout = TIMEOUT_MS)
    fun whatStoppedAShareIsSaidInItsOwnWordsAndAShareThatOpenedSaysNothing() = runBlocking {
        suspend fun said(shared: Shared): Toast? {
            val toasts = ToastState()
            val saying = launch { toasts.say(shared) }
            withTimeoutOrNull(5_000) { while (saying.isActive && toasts.current == null) delay(10) }
            return toasts.current?.toast.also { saying.cancel() }
        }
        val words = listOf(
            Shared.TooMany to "Share up to 500 songs at once",
            Shared.NotFound(1) to "1 song isn't on your phone now",
            Shared.NotFound(12) to "12 songs aren't on your phone now",
            Shared.NoLyrics to "Couldn't read the lyrics. Try again.",
            Shared.Failed(1) to "Couldn't share that song",
            Shared.Failed(3) to "Couldn't share those songs",
            Shared.NoPicture to "Couldn't make the picture",
        )
        words.forEach { (shared, text) -> assertEquals(Toast(text, R.drawable.ic_error, Tone.ERROR), said(shared)) }
        assertEquals(null, said(Shared.Opened))
    }

    @Test(timeout = TIMEOUT_MS)
    fun undoOfMarkAsBookTakesBackThatMarkAloneNotOneThatCameMeanwhile() {
        val books = BooksGraph.store(compose.activity)
        compose.waitUntil(30_000) { shadowOf(Looper.getMainLooper()).idle(); books.ready.value }
        val before = books.state.value
        val sheets = SongSheets(OpenSheet.Menu(bell.ref, SheetPlace.List))
        try {
            compose.setContent { Shell { Box { ToastSlot(); SongSheetsHost(sheets, ui) } } }
            compose.waitForIdle()
            compose.onNodeWithText(sharedWords("book_mark")).performScrollTo().performClick()
            settle()
            assertEquals(before.marks.songs + bell.path, books.state.value.marks.songs)
            // As the marks kept in books.json come, when it could not be read at first.
            compose.runOnUiThread { books.change { it.markFolder("Music/Rips", emptyList(), on = true) } }
            compose.onNodeWithText(sharedWords("player_undo")).performClick()
            settle()
            assertEquals(before.marks.copy(folders = before.marks.folders + "Music/Rips"), books.state.value.marks)
        } finally {
            compose.runOnUiThread { books.change { before } }
        }
    }

    /**
     * Returns once every file read begun on [Dispatchers.IO] is over, and what it read is drawn: the song sheet shows
     * nothing when it knows the song's `.lrc`, or that it has no chapters. IO runs this many at once, so with all of them
     * here no other is running.
     */
    private fun filesRead() {
        compose.waitForIdle()
        val slots = maxOf(64, Runtime.getRuntime().availableProcessors())
        val here = CountDownLatch(slots)
        repeat(slots) { CoroutineScope(Dispatchers.IO).launch { here.countDown(); here.await(TIMEOUT_MS / 4, TimeUnit.MILLISECONDS) } }
        compose.waitUntil(TIMEOUT_MS / 4) { shadowOf(Looper.getMainLooper()).idle(); here.count == 0L }
        settle()
    }

    @Test(timeout = TIMEOUT_MS)
    fun withNoSongSheetsARowHasNoMoreAHoldPicksNothingAndTheHeaderHasNoAddAll() {
        val app = uiGraph
        var sheets by mutableStateOf(true)
        compose.setContent {
            val graph = remember(sheets) {
                object : UiGraph by app {
                    override val features = app.features.copy(songSheets = sheets)
                }
            }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                Shell {
                    SongListFrame(ui, listOf(lantern, bell), QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }) { list ->
                        item { ListHeader(2, "songs", list::shuffle, { list.play() }, onAddAll = list::addAll) }
                        songRows(list)
                    }
                }
            }
        }
        fun holds() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)).fetchSemanticsNodes().size
        fun mores() = compose.onAllNodesWithContentDescription(sharedWords("lib_more_for", "Tide Bell")).fetchSemanticsNodes().size
        fun addAlls() = compose.onAllNodesWithContentDescription("Add all 2 songs").fetchSemanticsNodes().size
        compose.waitForIdle()
        assertEquals(1 to 2, mores() to holds())
        assertEquals(1, addAlls())
        sheets = false
        compose.waitForIdle()
        assertEquals(0 to 0, mores() to holds())
        assertEquals(0, addAlls())
        compose.onNodeWithContentDescription("Tide Bell", substring = true).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun aLongSheetsLastRowStandsClearOfAMessage() {
        lastRowClearOfAMessage(OpenSheet.Menu(bell.ref))
    }

    @Test(timeout = TIMEOUT_MS)
    @Config(fontScale = 1.5f)
    fun aLongSheetsLastRowStandsClearOfAMessageInLargeWords() {
        assertTrue(lastRowClearOfAMessage(OpenSheet.Menu(bell.ref)) > TOAST_HEIGHT)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aShortSheetsLastRowStandsClearOfAMessage() {
        lastRowClearOfAMessage(OpenSheet.More(listOf(bell.ref)))
    }

    @Test(timeout = TIMEOUT_MS)
    @Config(fontScale = 1.5f)
    fun aShortSheetsLastRowStandsClearOfAMessageInLargeWords() {
        assertTrue(lastRowClearOfAMessage(OpenSheet.More(listOf(bell.ref))) > TOAST_HEIGHT)
    }

    /**
     * Move to trash, the last row of [sheet], ends above a message, and a finger on its last dp, beside Undo, is the row's:
     * Undo's touch is higher than the message. Gives the message's height.
     */
    private fun lastRowClearOfAMessage(sheet: OpenSheet): Dp {
        val (sheets, row, message) = messageOver(sheet, "lib_move_to_trash")
        assertTrue("the last row to ${row.bottom}, the message from ${message.top}", row.bottom <= message.top)
        val undo = compose.onNodeWithText("Undo").getUnclippedBoundsInRoot()
        compose.onNodeWithText(sharedWords("lib_move_to_trash")).performTouchInput { click(Offset((undo.left + undo.width / 2 - row.left).toPx(), (row.height - 1.dp).toPx())) }
        compose.waitForIdle()
        assertEquals(OpenSheet.Trash(listOf(bell.ref)), sheets.open)
        return message.height
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSheetOfWordsKeepsNoRoomForAMessage() {
        // Song info: nothing under the message to tap, so its last line ends at the sheet's end as ever.
        val (_, line, message) = messageOver(OpenSheet.Info(bell.ref), "lib_lyrics")
        assertTrue("the last line to ${line.bottom}, the message from ${message.top}", line.bottom > message.top)
    }

    /**
     * [sheet] scrolled to its end, then a message over it: [last], its last line, stays where it was, so nothing moves under
     * a finger. Gives the sheets, and where that line and the message are.
     */
    private fun messageOver(sheet: OpenSheet, last: String): Triple<SongSheets, DpRect, DpRect> {
        val toasts = ToastState()
        val sheets = SongSheets(sheet)
        compose.setContent { Shell { CompositionLocalProvider(LocalToasts provides toasts) { SongSheetsHost(sheets, ui) } } }
        settle()
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        settle()
        val before = compose.onNodeWithText(sharedWords(last)).getUnclippedBoundsInRoot()
        compose.runOnIdle { compose.activity.lifecycleScope.launch { toasts.show(Toast("Back with Wren", action = "Undo")) } }
        compose.waitUntil(TIMEOUT_MS / 4) { compose.onAllNodesWithText("Back with Wren").fetchSemanticsNodes().isNotEmpty() }
        settle()
        assertEquals("the last line as the message comes", before, compose.onNodeWithText(sharedWords(last)).getUnclippedBoundsInRoot())
        return Triple(sheets, before, compose.onNodeWithText("Back with Wren").getUnclippedBoundsInRoot())
    }

    /** The songs as a list page shows them, with its song sheets. */
    private fun list(rows: androidx.compose.foundation.lazy.LazyListScope.(PageSongs) -> Unit) {
        compose.setContent {
            Shell {
                SongListFrame(ui, listOf(lantern, bell), QueueSource(SourceKind.SONGS, "made-up", "Made up"), topBar = { _, _ -> }) { list -> rows(list) }
            }
        }
        compose.waitForIdle()
    }

    private fun more(title: String) {
        compose.onNodeWithContentDescription(sharedWords("lib_more_for", title)).performClick()
        compose.waitForIdle()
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
        /** Each test ends within this or fails, never holding the build. */
        const val TIMEOUT_MS = 60_000L
    }
}

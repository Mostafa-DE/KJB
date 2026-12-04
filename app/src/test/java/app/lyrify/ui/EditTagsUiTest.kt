package app.lyrify.ui

import android.content.ComponentName
import android.graphics.Insets
import android.provider.Settings.Secure
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.Song
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.media.NowPlayingListener
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.tags.CoverEdit
import app.lyrify.tags.FRONT_COVER
import app.lyrify.tags.TagPicture
import app.lyrify.tags.TagsGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Edit tags: its fields with the keyboard up (the trace of 4.2's "the keyboard pushes the content up and down"), Reset
 * to original, "Also change the others" on Save, and the cover choice across a turn of the phone. Made-up names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xxhdpi")
class EditTagsUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    // Puts back the app's library that open() put a test's own in place of.
    private var libraryBack: () -> Unit = {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val lantern = song("Music/Harbour Glass/03 Paper Lantern.mp3", artist = "Kit Calloway", album = "Harbour Glass", albumArtist = "Kit Calloway", genre = "Ambient", year = 2019, id = 41)
    private val tide = song("Music/Harbour Glass/05 Northbound Tide.mp3", artist = "Mira Okafor", album = "Harbour Glass", albumArtist = "Kit Calloway", genre = "Folk", year = 2019, id = 42)
    private val porch = song("Music/Porch Wire/01 Porch Wire.mp3", artist = "Kit Calloway", album = "Porch Wire", genre = "Folk", id = 43)
    private val reed = song("Music/Porch Wire/02 Reed Gate.mp3", artist = "Kit Calloway", album = "Porch Wire", genre = "Folk", id = 44)
    private val moth = song("Music/Porch Wire/03 Moth Signal.mp3", artist = "kit calloway", album = "Porch Wire", genre = "Folk", id = 45)

    @After
    fun putBack() {
        libraryBack()
        scope.cancel()
    }

    // The keyboard

    @Test(timeout = TIMEOUT_MS)
    fun `the keyboard resizes KJB's window, so the editor's own padding is the one thing that moves its fields`() {
        val info = compose.activity.packageManager.getActivityInfo(ComponentName(compose.activity, MainActivity::class.java), 0)

        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE, info.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST)
    }

    @Test(timeout = TIMEOUT_MS)
    fun `suggestions that come and go while typing never move the field being typed in`() {
        open(listOf(lantern), library = listOf(lantern, porch))
        val genre = field(GENRE)
        genre.performScrollTo()
        genre.performClick()
        settle()
        val top = top(genre)

        genre.performTextReplacement("F")
        settle()
        compose.onNodeWithContentDescription(use("Folk")).assertExists()
        // The menu leaves the focus, and so the keyboard, on the field.
        genre.assertIsFocused()
        assertEquals(top, top(genre))

        genre.performTextReplacement("Fz")
        settle()
        compose.onNodeWithContentDescription(use("Folk")).assertDoesNotExist()
        assertEquals(top, top(genre))

        genre.performTextReplacement("Fo")
        settle()
        compose.onNodeWithContentDescription(use("Folk")).assertExists()
        assertEquals(top, top(genre))
    }

    @Test(timeout = TIMEOUT_MS)
    fun `with the keyboard up a field scrolls into sight once as it takes focus, and neither typing nor the keyboard settling moves it again`() {
        open(listOf(lantern), library = listOf(lantern, porch))
        keyboard(KEYBOARD_DP)
        val genre = field(GENRE)

        genre.performSemanticsAction(SemanticsActions.RequestFocus)
        settle()
        val top = top(genre)
        val above = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom - KEYBOARD_DP * density()
        assertTrue("the field is above the keyboard", genre.fetchSemanticsNode().boundsInRoot.bottom <= above + 1f)

        genre.performTextReplacement("F")
        settle()
        compose.onNodeWithContentDescription(use("Folk")).assertExists()
        assertEquals(top, top(genre))

        // The keyboard's own row of words goes: it settles a little lower.
        keyboard(KEYBOARD_DP - 10)
        keyboard(KEYBOARD_DP - 20)
        assertEquals(top, top(genre))
    }

    @Test(timeout = TIMEOUT_MS)
    fun `a suggestion picked fills the field and closes the list`() {
        open(listOf(lantern), library = listOf(lantern, porch))
        val genre = field(GENRE)
        genre.performScrollTo()
        genre.performClick()
        genre.performTextReplacement("Fo")
        settle()

        compose.onNodeWithContentDescription(use("Folk")).performClick()
        settle()

        assertEquals("Folk", text(field(GENRE)))
        compose.onNodeWithContentDescription(use("Folk")).assertDoesNotExist()
    }

    // Reset to original

    @Test(timeout = TIMEOUT_MS)
    fun `a field cleared comes back with Reset to original, and a field as it began has no reset`() {
        open(listOf(lantern), library = listOf(lantern, porch))
        compose.onNodeWithContentDescription(reset).assertDoesNotExist()

        field(ARTIST).performTextReplacement("")
        compose.waitForIdle()
        assertEquals("", text(field(ARTIST)))
        compose.onNodeWithContentDescription(reset).performClick()
        compose.waitForIdle()

        assertEquals("Kit Calloway", text(field(ARTIST)))
        compose.onNodeWithContentDescription(reset).assertDoesNotExist()

        field(ALBUM).performTextReplacement("Harbour Glass (Live)")
        compose.waitForIdle()
        compose.onNodeWithContentDescription(reset).performClick()
        compose.waitForIdle()
        assertEquals("Harbour Glass", text(field(ALBUM)))
    }

    @Test(timeout = TIMEOUT_MS)
    fun `Reset is a 48 dp touch target, and it coming and going moves no field`() {
        open(listOf(lantern), library = listOf(lantern, porch))
        val tops = (0..GENRE).map { top(field(it)) }

        field(ARTIST).performTextReplacement("")
        compose.waitForIdle()

        val target = compose.onNodeWithContentDescription(reset).fetchSemanticsNode().boundsInRoot
        assertTrue("the reset is ${target.width / density()} x ${target.height / density()} dp", target.width >= 48 * density() - 1f && target.height >= 48 * density() - 1f)
        assertEquals(tops, (0..GENRE).map { top(field(it)) })
    }

    @Test(timeout = TIMEOUT_MS)
    fun `several songs reset a shared field to the value they share, and a mixed one to Keep as is`() {
        open(listOf(lantern, tide), library = listOf(lantern, tide, porch))
        // Several songs: no title and no track, so Artist comes first.
        val artist = 0
        val album = 1

        field(album).performTextReplacement("")
        compose.waitForIdle()
        compose.onNodeWithContentDescription(reset).performClick()
        compose.waitForIdle()
        assertEquals("Harbour Glass", text(field(album)))

        field(artist).performTextReplacement("Kit Callaway")
        compose.waitForIdle()
        compose.onNodeWithContentDescription(reset).performClick()
        compose.waitForIdle()
        assertEquals("", text(field(artist)))
        compose.onNodeWithContentDescription(reset).assertDoesNotExist()
        compose.onAllNodesWithText(compose.activity.getString(R.string.edit_keep_as_is)).fetchSemanticsNodes().let { assertTrue(it.isNotEmpty()) }
    }

    // Also change the others

    @Test(timeout = TIMEOUT_MS)
    fun `a rename that other songs share asks once whether to change them too`() {
        open(listOf(lantern), library = listOf(lantern, porch, reed, moth))

        field(ARTIST).performTextReplacement("Kit Callaway")
        save()

        val question = compose.activity.resources.getQuantityString(R.plurals.edit_others_title, 2, 2, "Kit Calloway", "Kit Callaway")
        compose.onNodeWithText(question).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_others_all)).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_others_only_one)).assertExists()
        compose.onAllNodesWithText(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 1, 1)).fetchSemanticsNodes().let { assertEquals(0, it.size) }
    }

    @Test(timeout = TIMEOUT_MS)
    fun `leaving the question writes nothing, and Save asks it again about the edit as it is`() {
        open(listOf(lantern), library = listOf(lantern, porch, reed, moth))
        field(ARTIST).performTextReplacement("Kit Callaway")
        save()

        // A tap on the scrim, outside the card.
        compose.onAllNodes(isRoot()).onLast().performTouchInput { click(Offset(8f, 8f)) }
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_others_all)).assertDoesNotExist()

        field(ARTIST).performTextReplacement("Kit Kalloway")
        save()
        compose.onNodeWithText(compose.activity.resources.getQuantityString(R.plurals.edit_others_title, 2, 2, "Kit Calloway", "Kit Kalloway")).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun `a change no other song shares asks as before, with no Change all`() {
        open(listOf(lantern), library = listOf(lantern, porch, reed, moth))

        field(TITLE).performTextReplacement("Paper Lanterns")
        save()

        compose.onNodeWithText(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 1, 1)).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_others_all)).assertDoesNotExist()
    }

    // Save across a turn of the phone

    @Test(timeout = TIMEOUT_MS)
    fun `a turn of the phone during Save keeps the editor on Saving, with Save off`() {
        val restoration = StateRestorationTester(compose)
        open(listOf(lantern), library = listOf(lantern, porch), restoration)
        field(TITLE).performTextReplacement("Paper Lanterns")
        save()
        // The write waits for the one tag writer while the phone turns.
        synchronized(TagsGraph) {
            // The dialog's Change, not the cover's.
            compose.onAllNodesWithText(compose.activity.getString(R.string.edit_change)).onLast().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(compose.activity.getString(R.string.edit_saving)).assertIsNotEnabled()

            restoration.emulateSavedInstanceStateRestore()

            compose.onNodeWithText(compose.activity.getString(R.string.edit_saving)).assertIsNotEnabled()
            compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).assertDoesNotExist()
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun `the question Save asks comes back after a turn of the phone`() {
        val restoration = StateRestorationTester(compose)
        open(listOf(lantern), library = listOf(lantern, porch), restoration)
        field(TITLE).performTextReplacement("Paper Lanterns")
        save()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 1, 1)).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun `Also change comes back after a turn of the phone`() {
        val restoration = StateRestorationTester(compose)
        open(listOf(lantern), library = listOf(lantern, porch, reed, moth), restoration)
        field(ARTIST).performTextReplacement("Kit Callaway")
        save()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText(compose.activity.resources.getQuantityString(R.plurals.edit_others_title, 2, 2, "Kit Calloway", "Kit Callaway")).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun `Leave without saving comes back after a turn of the phone`() {
        val restoration = StateRestorationTester(compose)
        open(listOf(lantern), library = listOf(lantern, porch), restoration)
        field(TITLE).performTextReplacement("Paper Lanterns")
        compose.waitForIdle()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_close)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_leave_title)).assertExists()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText(compose.activity.getString(R.string.edit_leave_title)).assertExists()
    }

    // History

    /** Council u7 (2026-12-02): Undo was on again before the list showed it done, and History missed a Save still running. */
    @Test(timeout = TIMEOUT_MS)
    fun `History reads its list again after every write and Undo, and an Undo stays off until that list is in`() {
        val history = File("src/main/java/app/lyrify/ui/TagHistory.kt").readText()
        val page = history.substringAfter("fun TagHistoryPage(").substringBefore("\n}\n")
        val write = history.substringAfter("internal fun startWrite(").substringBefore("\n}\n")

        // Only a list read from the Undo's own end on turns its button on again: never a write that ended meanwhile.
        assertTrue(Regex("""produceState<List<HistoryRow>\?>\(null, finished\) \{\s+val from = finished\s+value = withContext\(Dispatchers\.IO\) \{[^\n]*\}\s+if \(undone\?\.let \{ from >= it \} == true\) \{\s+undoing = null\s+undone = null""").containsMatchIn(page))
        assertTrue(Regex("""undoEdit\(app, row\.id\)\s+undone = \+\+finished""").containsMatchIn(page))
        assertTrue(Regex("""val result = writeEdit\(app, plans, kind, label\)\s+finished\+\+""").containsMatchIn(write))
        assertTrue(Regex("""undoEdit\(app, entry\)\.also \{ finished\+\+ \}""").containsMatchIn(write))
    }

    // The keyboard's action

    @Test(timeout = TIMEOUT_MS)
    fun `each field's keyboard goes on to the next field, and the last one's is Done`() {
        open(listOf(lantern), library = listOf(lantern, porch))

        val actions = (0..GENRE).map { field(it).fetchSemanticsNode().config[SemanticsProperties.ImeAction] }

        assertEquals(List(GENRE) { ImeAction.Next } + ImeAction.Done, actions)
        field(TITLE).performSemanticsAction(SemanticsActions.RequestFocus)
        field(TITLE).performImeAction()
        compose.waitForIdle()
        field(ARTIST).assertIsFocused()
    }

    // The cover across a turn of the phone

    private val saverScope = SaverScope { true }
    private val drafts by lazy { File(compose.activity.cacheDir, "cover-drafts-test") }

    private fun roundTrip(token: String, cover: CoverEdit): CoverEdit? {
        val saver = coverSaver(token, drafts)
        val saved = with(saver) { saverScope.save(cover) } ?: return null
        return coverSaver(token, drafts).restore(saved)
    }

    @Test(timeout = TIMEOUT_MS)
    fun `a chosen cover survives the editor being made again, as do Remove and Keep`() {
        val picture = TagPicture(ByteArray(300 * 1024) { 7 }, "", FRONT_COVER, "image/jpeg")

        assertEquals(CoverEdit.Replace(picture), roundTrip("editor-1", CoverEdit.Replace(picture)))
        assertEquals(CoverEdit.Remove, roundTrip("editor-1", CoverEdit.Remove))
        assertEquals(CoverEdit.Keep, roundTrip("editor-1", CoverEdit.Keep))
    }

    @Test(timeout = TIMEOUT_MS)
    fun `the saved state holds a word, never the picture, and a picture lost with the process restores as Keep`() {
        val picture = TagPicture(ByteArray(300 * 1024) { 7 }, "", FRONT_COVER, "image/jpeg")

        val saved = with(coverSaver("editor-2", drafts)) { saverScope.save(CoverEdit.Replace(picture)) }

        assertEquals(true, saved!!.length < 64)
        assertEquals(CoverEdit.Keep, coverSaver("editor-from-a-dead-process", drafts).restore(saved))
    }

    @Test(timeout = TIMEOUT_MS)
    fun `a chosen cover comes back after the process ended, from the editor's own file, and only the last few files are kept`() {
        val picture = TagPicture(ByteArray(200 * 1024) { 5 }, "", FRONT_COVER, "image/jpeg")
        val saved = with(coverSaver("editor-3", drafts)) { saverScope.save(CoverEdit.Replace(picture)) }!!

        // A new process: nothing in memory.
        coverDrafts.clear()

        assertEquals(CoverEdit.Replace(picture), coverSaver("editor-3", drafts).restore(saved))
        (4..9).forEach { with(coverSaver("editor-$it", drafts)) { saverScope.save(CoverEdit.Replace(picture.copy(data = ByteArray(10) { _ -> it.toByte() }))) } }
        assertEquals(4, drafts.listFiles()!!.size)
        coverDrafts.clear()
        assertEquals(CoverEdit.Keep, coverSaver("editor-3", drafts).restore(saved))
    }

    // The editor on a made-up library

    private val reset get() = compose.activity.getString(R.string.edit_reset)

    private fun use(name: String) = compose.activity.getString(R.string.edit_suggestion_use, name)

    /** Edit tags for [edited], over [library], with notification access on and the window edge to edge as KJB's is. */
    private fun open(edited: List<Song>, library: List<Song>, restoration: StateRestorationTester? = null) {
        val source = object : LibrarySource {
            override fun read() = SongsRead.Songs(library)
            override fun stamp(): String? = "1"
            override val changes = emptyFlow<Unit>()
        }
        val before = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        libraryBack = { LibraryGraph.putRepository(before) }
        Secure.putString(compose.activity.contentResolver, "enabled_notification_listeners", ComponentName(compose.activity, NowPlayingListener::class.java).flattenToString())
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        val content: @Composable () -> Unit = {
            // Made again on a turn of the phone, as the app's are.
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            val toasts = remember { ToastState() }
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics(), LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides toasts) {
                EditTagsView(FullScreen.EditTags(edited.map { it.ref }))
            }
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
        compose.waitUntil(30_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The [index]th text field, in the editor's order. */
    private fun field(index: Int): SemanticsNodeInteraction = compose.onAllNodes(hasSetTextAction())[index]

    private fun text(field: SemanticsNodeInteraction): String = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun top(field: SemanticsNodeInteraction): Float = field.fetchSemanticsNode().boundsInRoot.top

    /** Lets the screen run on well past any wait it keeps (a keyboard settling), then waits for it to be still. */
    private fun settle() {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    private fun density(): Float = compose.activity.resources.displayMetrics.density

    /** Save, then waits for what it asks: the usual "Change 1 song?", or whether to change the others too. */
    private fun save() {
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        val asked = listOf(compose.activity.getString(R.string.edit_others_all), compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 1, 1))
        compose.waitUntil(10_000) { asked.any { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }
    }

    /** The keyboard up [dp] high, as a phone reports it to the window: an IME inset, visible (0: down). */
    private fun keyboard(dp: Int) {
        compose.runOnUiThread {
            val decor = compose.activity.window.decorView
            val px = (dp * density()).toInt()
            decor.setOnApplyWindowInsetsListener { view, insets ->
                view.onApplyWindowInsets(WindowInsets.Builder(insets).setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsets.Type.ime(), px > 0).build())
            }
            decor.requestApplyInsets()
        }
        settle()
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

    private companion object {
        // One song's fields, in the editor's order.
        const val TITLE = 0
        const val ARTIST = 1
        const val ALBUM = 2
        const val GENRE = 7
        const val KEYBOARD_DP = 280
        const val TIMEOUT_MS = 60_000L
    }
}

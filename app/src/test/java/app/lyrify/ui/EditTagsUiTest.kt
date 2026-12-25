package app.lyrify.ui

import android.content.ComponentName
import android.graphics.Insets
import android.os.Looper
import android.provider.Settings.Secure
import android.view.WindowInsets
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import app.lyrify.R
import app.lyrify.Lyrify
import app.lyrify.data.LedgerState
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.FavouritesPort
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.LibrarySource
import app.lyrify.library.Song
import app.lyrify.library.SongsRead
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.library.song
import app.lyrify.media.NowPlayingListener
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.tags.BatchResult
import app.lyrify.tags.CoverEdit
import app.lyrify.tags.EditKind
import app.lyrify.tags.FRONT_COVER
import app.lyrify.tags.TagEdits
import app.lyrify.tags.TagField
import app.lyrify.tags.TagForm
import app.lyrify.tags.TagPicture
import app.lyrify.tags.TagsGraph
import app.lyrify.tags.WriterRig
import app.lyrify.tags.report
import app.lyrify.tags.undoEdit
import app.lyrify.tags.writeEdit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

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

    @get:Rule
    val folder = TemporaryFolder()

    @After
    fun putBack() {
        // "" and a read: androidx caches the listener set and keeps it while the string is null, as after a reset.
        Secure.putString(compose.activity.contentResolver, "enabled_notification_listeners", "")
        assertFalse(hasNotificationAccess(compose.activity))
        libraryBack()
        writerBack()
        historyBack()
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

    // The end of a write

    /** Council u7 r2 (Grok P2, Opus P3-B): a write's end closed any editor of the same songs, by value, with what was typed. */
    @Test(timeout = TIMEOUT_MS)
    fun `a write that ends after its editor closed leaves a new editor of the same songs as it is`() {
        val lamp = written("Lamp Oil", 51)
        open(listOf(lamp), library = listOf(lamp, porch))
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        synchronized(TagsGraph) {
            change()
            // Close while it says Saving: no question, and the write goes on.
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_close)).performClick()
            compose.waitForIdle()
            assertEquals(0, fields())
            compose.runOnUiThread { navNow.show(FullScreen.EditTags(listOf(lamp.ref))) }
            waitForFields()
            field(ARTIST).performTextReplacement("Kit Callaway")
            compose.waitForIdle()
        }
        waitForToast(compose.activity.getString(R.string.edit_saved))
        compose.waitForIdle()

        assertEquals("Kit Callaway", text(field(ARTIST)))
        assertEquals(listOf(FullScreen.EditTags(listOf(lamp.ref))), navNow.state.views)
    }

    @Test(timeout = TIMEOUT_MS)
    fun `the album editor keeps what was typed when an earlier write renames its album under it, across a turn of the phone too`() {
        val restoration = StateRestorationTester(compose)
        open(emptyList(), library = listOf(lantern, tide, porch), restoration, view = FullScreen.EditAlbum(albumKey(lantern)!!))
        // Album, Album artist, Year, Genre.
        field(2).performTextReplacement("2020")
        compose.waitForIdle()

        shelf = listOf(lantern.copy(album = "Harbour Glass (Live)"), tide.copy(album = "Harbour Glass (Live)"), porch)
        repository.refresh()
        compose.waitUntil(10_000) { (repository.state.value as? LibraryState.Ready)?.library?.album(albumKey(lantern)!!) == null }
        compose.waitForIdle()
        assertEquals("2020", text(field(2)))

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertEquals("2020", text(field(2)))
    }

    /** Grok review of round 2: an album renamed into one the library already had left its page behind. */
    @Test(timeout = TIMEOUT_MS)
    fun `an album renamed into one the library already has takes its page there`() {
        val ember = written("Ember Road", 61, album = "Harbour Glas")
        val ash = written("Ash Line", 62, album = "Harbour Glas")
        val salt = song("Music/Harbour Glass/07 Salt Map.mp3", artist = "Kit Calloway", album = "Harbour Glass", id = 47)
        val key = albumKey(ember)!!
        open(emptyList(), library = listOf(ember, ash, salt), view = FullScreen.EditAlbum(key), page = Page.Album(key))
        field(0).performTextReplacement("Harbour Glass")
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        waitFor { compose.onAllNodesWithText(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 2, 2)).fetchSemanticsNodes().isNotEmpty() }
        // What the library reads once the songs are written: the old album is gone.
        shelf = listOf(ember, ash).map { it.copy(album = "Harbour Glass") } + salt

        change()

        waitForToast(compose.activity.getString(R.string.edit_album_saved))
        waitFor { navNow.state.pages.lastOrNull() == Page.Album(albumKey(salt)!!) }
        assertEquals(emptyList<FullScreen>(), navNow.state.views)
    }

    /** Council u7 r3 (Grok P2, Opus P3-5): a turn after the editor closed left the album's page on the old name. */
    @Test(timeout = TIMEOUT_MS)
    fun `an album renamed while the phone turns after its editor closed still takes its page to the new name`() {
        val ember = written("Ember Road", 63, album = "Harbour Glas")
        val ash = written("Ash Line", 64, album = "Harbour Glas")
        val key = albumKey(ember)!!
        open(emptyList(), library = listOf(ember, ash), view = FullScreen.EditAlbum(key), page = Page.Album(key))
        field(0).performTextReplacement("Harbour Glass")
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        waitFor { compose.onAllNodesWithText(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 2, 2)).fetchSemanticsNodes().isNotEmpty() }
        change()
        waitFor { navNow.state.views.isEmpty() }
        val before = navNow

        turn()
        // The library reads the new name only after the turn.
        val renamed = listOf(ember, ash).map { it.copy(album = "Harbour Glass") }
        shelf = renamed
        repository.refresh()

        assertTrue(navNow !== before)
        waitFor { navNow.state.pages.lastOrNull() == Page.Album(albumKey(renamed.first())!!) }
    }

    /** Council u7 r3 (Grok P2's pattern in Rename artist): the artist's page followed on the Navigator from before a turn. */
    @Test(timeout = TIMEOUT_MS)
    fun `an artist renamed while the phone turns still takes its page to the new name`() {
        val lamp = written("Lamp Oil", 65)
        open(listOf(lamp), library = listOf(lamp), page = Page.Artist("Kit Calloway"))
        compose.runOnUiThread {
            navNow.close(FullScreen.EditTags(listOf(lamp.ref)))
            openRename("Kit Calloway")
        }
        waitForFields()
        field(0).performTextReplacement("Kit Callaway")
        compose.onNodeWithText(compose.activity.getString(R.string.edit_next)).performClick()
        val rename = compose.activity.resources.getQuantityString(R.plurals.edit_rename_songs, 1, 1)
        waitFor { compose.onAllNodesWithText(rename).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(rename).performClick()
        waitFor { compose.onAllNodesWithText(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 1, 1)).fetchSemanticsNodes().isNotEmpty() }
        change()
        waitForToast(compose.activity.getString(R.string.edit_renamed))

        turn()
        shelf = listOf(lamp.copy(artist = "Kit Callaway"))
        repository.refresh()

        waitFor { navNow.state.pages.lastOrNull() == Page.Artist("Kit Callaway") }
    }

    /** Grok review of round 3: an album renamed while History was open left the page under it on the old name. */
    @Test(timeout = TIMEOUT_MS)
    fun `an album renamed while History is open takes its page to the new name under History`() {
        val ember = written("Ember Road", 66, album = "Harbour Glas")
        val ash = written("Ash Line", 67, album = "Harbour Glas")
        val salt = song("Music/Harbour Glass/07 Salt Map.mp3", artist = "Kit Calloway", album = "Harbour Glass", id = 48)
        val key = albumKey(ember)!!
        open(emptyList(), library = listOf(ember, ash, salt), view = FullScreen.EditAlbum(key), page = Page.Album(key))
        field(0).performTextReplacement("Harbour Glass")
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        waitFor { compose.onAllNodesWithText(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 2, 2)).fetchSemanticsNodes().isNotEmpty() }
        // What the library reads once the songs are written: the old album is gone.
        shelf = listOf(ember, ash).map { it.copy(album = "Harbour Glass") } + salt
        synchronized(TagsGraph) {
            change()
            // History while it says Saving: no question.
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_history)).performClick()
            waitFor { navNow.state.pages.lastOrNull() == Page.TagHistory }
        }
        waitForToast(compose.activity.getString(R.string.edit_album_saved))

        waitFor { navNow.state.stacks[DockTab.LIBRARY]?.lastOrNull()?.page == Page.Album(albumKey(salt)!!) }
        compose.runOnUiThread { navNow.back() }
        assertEquals(Page.Album(albumKey(salt)!!), navNow.state.pages.lastOrNull())
    }

    /** Council u7 r4 (Opus P2-1): an editor whose album went closed itself only in a back swipe's preview, so it stayed, empty. */
    @Test(timeout = TIMEOUT_MS)
    fun `an album editor whose album is gone closes once a back swipe from History shows it`() {
        val key = albumKey(lantern)!!
        val view = FullScreen.EditAlbum(key)
        open(emptyList(), library = listOf(lantern, tide, porch), view = view, page = Page.Album(key))
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_history)).performClick()
        waitFor { navNow.state.pages.lastOrNull() == Page.TagHistory }
        shelf = listOf(lantern.copy(album = "Harbour Glass (Live)"), tide.copy(album = "Harbour Glass (Live)"), porch)
        repository.refresh()
        compose.waitUntil(10_000) { (repository.state.value as? LibraryState.Ready)?.library?.album(key) == null }

        startSwipe()
        endSwipe(commit = true)

        assertEquals(emptyList<FullScreen>(), navNow.state.views)
    }

    /** Round 6 harness probe: a back swipe sent through the activity's dispatcher reaches the shell's own Back. */
    @Test(timeout = TIMEOUT_MS)
    fun `a back swipe from History draws the editor under it while the finger is down, and letting go shows it`() {
        val key = albumKey(lantern)!!
        val view = FullScreen.EditAlbum(key)
        open(emptyList(), library = listOf(lantern, tide, porch), view = view, page = Page.Album(key))
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_history)).performClick()
        waitFor { navNow.state.pages.lastOrNull() == Page.TagHistory }
        waitFor { compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.edit_close)).fetchSemanticsNodes().isEmpty() }

        startSwipe()
        assertEquals(Page.TagHistory, navNow.state.pages.lastOrNull())
        assertTrue(shown(compose.activity.getString(R.string.edit_close)))
        endSwipe(commit = true)

        assertEquals(listOf<FullScreen>(view), navNow.state.views)
    }

    /** Council u7 r4 (Opus P2-1, the Edit tags twin): the same with the songs gone. */
    @Test(timeout = TIMEOUT_MS)
    fun `a tag editor whose songs are gone closes once a back swipe from History shows it`() {
        val view = FullScreen.EditTags(listOf(lantern.ref))
        open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(albumKey(lantern)!!))
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_history)).performClick()
        waitFor { navNow.state.pages.lastOrNull() == Page.TagHistory }
        shelf = listOf(porch)
        repository.refresh()
        compose.waitUntil(10_000) { (repository.state.value as? LibraryState.Ready)?.library?.resolver?.find(lantern.ref) == null }

        startSwipe()
        endSwipe(commit = true)

        assertEquals(emptyList<FullScreen>(), navNow.state.views)
    }

    /** Council u7 r4 (Opus P3-1): History opened while saving kept the editor under it, so Back showed a fresh one. */
    @Test(timeout = TIMEOUT_MS)
    fun `History opened while saving closes the editor, and Back from History goes to the page it was over`() {
        val lamp = written("Lamp Oil", 69)
        val key = albumKey(lamp)!!
        open(listOf(lamp), library = listOf(lamp, porch), page = Page.Album(key))
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        synchronized(TagsGraph) {
            change()
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_history)).performClick()
            waitFor { navNow.state.pages.lastOrNull() == Page.TagHistory }
        }
        waitForToast(compose.activity.getString(R.string.edit_saved))

        compose.runOnUiThread { navNow.back() }
        compose.waitForIdle()

        assertEquals(DockTab.LIBRARY, navNow.state.tab)
        assertEquals(Page.Album(key), navNow.state.pages.lastOrNull())
        assertEquals(emptyList<FullScreen>(), navNow.state.views)
    }

    /** Council u7 r4 (Opus P3-2): an album editor opened again before the library read the new name kept the page old. */
    @Test(timeout = TIMEOUT_MS)
    fun `an album renamed while its editor is open again still takes its page to the new name`() {
        val ember = written("Ember Road", 71, album = "Harbour Glas")
        val ash = written("Ash Line", 72, album = "Harbour Glas")
        val key = albumKey(ember)!!
        val view = FullScreen.EditAlbum(key)
        open(emptyList(), library = listOf(ember, ash), view = view, page = Page.Album(key))
        field(0).performTextReplacement("Harbour Glass")
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        waitFor { compose.onAllNodesWithText(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 2, 2)).fetchSemanticsNodes().isNotEmpty() }
        change()
        waitFor { navNow.state.views.isEmpty() }

        compose.runOnUiThread { navNow.show(view) }
        waitForFields()
        val renamed = listOf(ember, ash).map { it.copy(album = "Harbour Glass") }
        shelf = renamed
        repository.refresh()

        waitFor { navNow.state.pages.lastOrNull() == Page.Album(albumKey(renamed.first())!!) }
    }

    /** Council u7 r3 (Opus P2-1): History from an editor closed the editor first, so Back went to Tools. */
    @Test(timeout = TIMEOUT_MS)
    fun `History opened from an editor goes back to the editor, over the page it was on`() {
        val key = albumKey(lantern)!!
        open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(key))

        compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_history)).performClick()
        waitFor { navNow.state.pages.lastOrNull() == Page.TagHistory }
        compose.runOnUiThread { navNow.back() }
        compose.waitForIdle()

        assertEquals(DockTab.LIBRARY, navNow.state.tab)
        assertEquals(Page.Album(key), navNow.state.pages.lastOrNull())
        assertEquals(listOf(FullScreen.EditTags(listOf(lantern.ref))), navNow.state.views)
    }

    /** Council u7 r2 (Opus P3-A): the end went to the Navigator and messages captured before a turn of the phone. */
    @Test(timeout = TIMEOUT_MS)
    fun `a write that ends after a turn of the phone closes the editor on the new screen`() {
        val restoration = StateRestorationTester(compose)
        val lamp = written("Lamp Oil", 52)
        open(listOf(lamp), library = listOf(lamp, porch), restoration)
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        synchronized(TagsGraph) {
            change()
            restoration.emulateSavedInstanceStateRestore()
        }
        waitForToast(compose.activity.getString(R.string.edit_saved))
        waitFor { navNow.state.views.isEmpty() }

        // The end is state each editor reads, closing with the Navigator it has then: never one a callback captured.
        val screen = File("src/main/java/app/lyrify/ui/EditTagsScreen.kt").readText()
        assertEquals(0, Regex("""run\.nav\.close\(""").findAll(screen).count())
        assertEquals(2, Regex("""LaunchedEffect\(run\.done, top\) \{""").findAll(screen).count())
    }

    /** Council u7 r2 (Grok P3): a turn while a write's message showed parked it for good, on a ToastState no screen had. */
    /** Grok review of round 2: once the editor had closed, a turn lost its Saved and Undo. */
    @Test(timeout = TIMEOUT_MS)
    fun `Saved and Undo cut short by a turn of the phone after the editor closed show again on the new screen`() {
        val restoration = StateRestorationTester(compose)
        val lamp = written("Lamp Oil", 55)
        open(listOf(lamp), library = listOf(lamp, porch), restoration)
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        change()
        val saved = compose.activity.getString(R.string.edit_saved)
        waitForToast(saved)
        waitFor { navNow.state.views.isEmpty() }
        val before = toastsNow

        restoration.emulateSavedInstanceStateRestore()

        assertTrue(before.ended)
        waitForToast(saved)
        assertTrue(toastsNow !== before)
    }

    @Test(timeout = TIMEOUT_MS)
    fun `a write's message cut short by a turn of the phone shows again on the new screen`() {
        val restoration = StateRestorationTester(compose)
        val lamp = written("Lamp Oil", 53)
        rig.busy.inUse += lamp.path
        open(listOf(lamp), library = listOf(lamp, porch), restoration)
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        change()
        val inUse = compose.activity.resources.getQuantityString(R.plurals.edit_in_use, 1, 1)
        waitForToast(inUse)
        val before = toastsNow

        restoration.emulateSavedInstanceStateRestore()

        assertTrue(before.ended)
        assertTrue(toastsNow !== before)
        waitForToast(inUse)
    }

    /** Council u7 r2 (Opus P3-E): a turn while Also change was looked up dropped the tap. */
    @Test(timeout = TIMEOUT_MS)
    fun `Also change still asks when the phone turns while the other songs are looked up`() {
        val restoration = StateRestorationTester(compose)
        open(listOf(lantern), library = listOf(lantern, porch, reed, moth), restoration)
        field(ARTIST).performTextReplacement("Kit Callaway")
        compose.waitForIdle()
        // The lookup's busy check waits for the app's lyrics pipeline while the phone turns.
        synchronized(Lyrify) {
            compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
            compose.waitForIdle()
            restoration.emulateSavedInstanceStateRestore()
        }

        val question = compose.activity.resources.getQuantityString(R.plurals.edit_others_title, 2, 2, "Kit Calloway", "Kit Callaway")
        waitFor { compose.onAllNodesWithText(question).fetchSemanticsNodes().isNotEmpty() }
    }

    // Round 6: the editor's life, rows of u7-editor-design.md (Revisions 2 and 3)

    /** B3, G4: a back swipe's preview of an editor is its frame, with no fields until the swipe is let go. */
    @Test(timeout = TIMEOUT_MS)
    fun `B3 a back swipe from History draws the editor's frame only, and its fields once let go`() {
        open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(albumKey(lantern)!!))
        toHistory()

        startSwipe()
        assertTrue(shown(compose.activity.getString(R.string.edit_close)))
        assertEquals(0, fields())
        endSwipe(commit = true)

        waitForFields()
    }

    /** B5, Claude r5 P2-1: once a back swipe brought the editor back, the shell's Back closed it without asking. */
    @Test(timeout = TIMEOUT_MS)
    fun `B5 after a back swipe from History brings the editor back, Back with something typed asks first`() {
        val view = FullScreen.EditTags(listOf(lantern.ref))
        open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(albumKey(lantern)!!))
        toHistory()
        startSwipe()
        endSwipe(commit = true)
        waitForFields()

        field(TITLE).performTextReplacement("Paper Lantern (Live)")
        compose.waitForIdle()
        back()
        waitFor { true }

        assertTrue(shows(compose.activity.getString(R.string.edit_leave_title)))
        assertEquals(listOf<FullScreen>(view), navNow.state.views)
    }

    /** B4: a back swipe from History given up left the editor's Back on top while it went, so the next Back did nothing. */
    @Test(timeout = TIMEOUT_MS)
    fun `B4 Back right after a back swipe from History is given up is History's own`() {
        val view = FullScreen.EditTags(listOf(lantern.ref))
        open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(albumKey(lantern)!!))
        toHistory()
        startSwipe()

        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.dispatchOnBackCancelled() }
        shadowOf(Looper.getMainLooper()).idle()
        back()
        compose.mainClock.autoAdvance = true
        waitFor { true }

        assertEquals(listOf<FullScreen>(view), navNow.state.views)
    }

    /** B7, Grok r5 P3: Back while the editor left for History during a save did nothing. */
    @Test(timeout = TIMEOUT_MS)
    fun `B7 Back while the editor leaves for History during a save is History's`() {
        val lamp = written("Lamp Oil", 81)
        val key = albumKey(lamp)!!
        open(listOf(lamp), library = listOf(lamp, porch), page = Page.Album(key))
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        synchronized(TagsGraph) {
            change()
            compose.mainClock.autoAdvance = false
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_history)).performClick()
            framesUntil { navNow.state.pages.lastOrNull() == Page.TagHistory }
            frame()
            back()
            compose.mainClock.autoAdvance = true
        }
        waitForToast(compose.activity.getString(R.string.edit_saved))
        waitFor { true }

        assertEquals(Page.Album(key), navNow.state.pages.lastOrNull())
        assertEquals(emptyList<FullScreen>(), navNow.state.views)
    }

    /** B8, Grok r5 P3: Back while a left editor went asked "Leave without saving?" again, over the page. */
    @Test(timeout = TIMEOUT_MS)
    fun `B8 Back while a left editor leaves is the page's, and never asks again`() {
        open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(albumKey(lantern)!!))
        field(TITLE).performTextReplacement("Paper Lantern (Live)")
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_close)).performClick()
        waitFor { shows(compose.activity.getString(R.string.edit_leave_title)) }

        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(compose.activity.getString(R.string.edit_leave)).performClick()
        framesUntil { navNow.state.views.isEmpty() }
        frame()
        back()
        compose.mainClock.autoAdvance = true
        waitFor { true }

        assertFalse(shows(compose.activity.getString(R.string.edit_leave_title)))
        assertEquals(emptyList<Page>(), navNow.state.pages)
    }

    /** B12, D9: an editor restored before the library is read drew nothing, with no Close. */
    @Test(timeout = TIMEOUT_MS)
    fun `B12 an editor shown before the library is read draws its frame, and Back closes it`() {
        reads = CountDownLatch(1)
        try {
            open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(albumKey(lantern)!!), fields = false)
            waitFor { shown(compose.activity.getString(R.string.edit_close)) }

            back()
            waitFor { navNow.state.views.isEmpty() }
        } finally {
            reads.countDown()
        }
    }

    /** B14: a back swipe on the editor when its own write ended finished on the editor and asked Leave over the page. */
    @Test(timeout = TIMEOUT_MS)
    fun `B14 a back swipe on the editor when its write ends asks nothing`() {
        val lamp = written("Lamp Oil", 82)
        open(listOf(lamp), library = listOf(lamp, porch), page = Page.Album(albumKey(lamp)!!))
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        synchronized(TagsGraph) {
            change()
            startSwipe()
            compose.mainClock.autoAdvance = false
        }
        // The write ends on the writer's thread: waited for in real time, the screen's clock still.
        val until = System.currentTimeMillis() + 10_000
        while (toastsNow.current == null && System.currentTimeMillis() < until) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idle()
        }
        framesUntil { navNow.state.views.isEmpty() }
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        // While the editor is still leaving.
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
        }
        val asked = shows(compose.activity.getString(R.string.edit_leave_title))
        compose.mainClock.autoAdvance = true
        waitFor { true }

        assertFalse(asked)
        assertEquals(Page.Album(albumKey(lamp)!!), navNow.state.pages.lastOrNull())
        assertEquals(emptyList<FullScreen>(), navNow.state.views)
    }

    /** E4: a notification's page opened over an edited editor kept it under the page, to come back fresh. */
    @Test(timeout = TIMEOUT_MS)
    fun `E4 a page a notification opens over an editor ends it, and Back goes to the page under the editor`() {
        val key = albumKey(lantern)!!
        open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(key))
        field(TITLE).performTextReplacement("Paper Lantern (Live)")

        compose.runOnUiThread { navNow.open(Page.Bookmarks) }
        waitFor { true }
        compose.runOnUiThread { navNow.back() }
        waitFor { true }

        assertEquals(Page.Album(key), navNow.state.pages.lastOrNull())
        assertEquals(emptyList<FullScreen>(), navNow.state.views)
    }

    /** E11, critique 2 (2.1): the player's link over an editor kept the editor under the new page. */
    @Test(timeout = TIMEOUT_MS)
    fun `E11 a link in the player over an editor ends the editor, and Back goes to the page under it`() {
        val key = albumKey(lantern)!!
        open(listOf(lantern), library = listOf(lantern, porch), page = Page.Album(key))
        field(TITLE).performTextReplacement("Paper Lantern (Live)")

        compose.runOnUiThread {
            navNow.show(FullScreen.Player)
            navNow.open(Page.Artist("Kit Calloway"))
        }
        waitFor { true }
        compose.runOnUiThread { navNow.back() }
        waitFor { true }

        assertEquals(Page.Album(key), navNow.state.pages.lastOrNull())
        assertEquals(emptyList<FullScreen>(), navNow.state.views)
    }

    /** E13, critique 2 (2.6): a write's end closed the editor and the player over it with it. */
    @Test(timeout = TIMEOUT_MS)
    fun `E13 an editor whose write ends under the player waits until the player closes`() {
        val lamp = written("Lamp Oil", 83)
        val view = FullScreen.EditTags(listOf(lamp.ref))
        open(listOf(lamp), library = listOf(lamp, porch), page = Page.Album(albumKey(lamp)!!))
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        synchronized(TagsGraph) {
            change()
            compose.runOnUiThread { navNow.show(FullScreen.Player) }
            waitFor { true }
        }
        waitForToast(compose.activity.getString(R.string.edit_saved))

        assertEquals(listOf(view, FullScreen.Player), navNow.state.views)
        compose.runOnUiThread { navNow.close(FullScreen.Player) }
        waitFor { navNow.state.views.isEmpty() }
    }

    /** N1, Claude r5 P2-2: a retry after a partly saved rename numbered the songs left from 1. */
    @Test(timeout = TIMEOUT_MS)
    fun `N1 a retry after a partly saved rename numbers the songs left by their places as first shown`() {
        val songs = listOf("Ash Line" to 84L, "Coal Path" to 85L, "Dune Weir" to 86L, "Elm Shade" to 87L).map { (title, id) -> written(title, id, album = "Harbour Glas") }
        val key = albumKey(songs.first())!!
        open(emptyList(), library = songs, view = FullScreen.EditAlbum(key), page = Page.Album(key))
        val order = (repository.state.value as LibraryState.Ready).library.album(key)!!.songs
        rig.busy.inUse += order[1].path
        rig.busy.inUse += order[3].path
        field(0).performTextReplacement("Harbour Glass")
        compose.onNodeWithText(compose.activity.getString(R.string.edit_track_order)).performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        waitFor { shows(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 4, 4)) }
        change()
        waitFor { shows(compose.activity.getString(R.string.edit_left_title)) }
        shelf = order.mapIndexed { at, song -> if (at % 2 == 0) song.copy(album = "Harbour Glass", track = at + 1) else song }
        repository.refresh()
        waitFor { (repository.state.value as LibraryState.Ready).library.album(key)?.songs?.size == 2 }

        rig.busy.inUse.clear()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        waitFor { shows(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 2, 2)) }
        change()
        waitForToast(compose.activity.getString(R.string.edit_album_saved))

        val retry = rig.undo.memory().entries.maxBy { it.id }
        assertEquals(mapOf(order[1].path to listOf("2"), order[3].path to listOf("4")), retry.songs.associate { edit -> edit.path to edit.fields.single { it.key == TagField.TRACK.key }.new })
    }

    /** N5: a song added to the album while its editor was open joined the edit. */
    @Test(timeout = TIMEOUT_MS)
    fun `N5 a song added to the album while its editor is open is left out of that edit`() {
        val ember = written("Ember Road", 88, album = "Harbour Glas")
        val ash = written("Ash Line", 89, album = "Harbour Glas")
        val key = albumKey(ember)!!
        open(emptyList(), library = listOf(ember, ash), view = FullScreen.EditAlbum(key), page = Page.Album(key))
        shelf = listOf(ember, ash, written("Coal Path", 90, album = "Harbour Glas"))
        repository.refresh()
        waitFor { (repository.state.value as LibraryState.Ready).library.album(key)?.songs?.size == 3 }

        field(0).performTextReplacement("Harbour Glass")
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()

        waitFor { shows(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 2, 2)) }
    }

    /** N7, Grok r6 P2: after a partly saved rename, another name typed left out the songs the first save had moved. */
    @Test(timeout = TIMEOUT_MS)
    fun `N7 after a partly saved rename, another name typed still renames the songs the first save moved`() {
        val songs = listOf("Ash Line" to 96L, "Coal Path" to 97L, "Dune Weir" to 98L).map { (title, id) -> written(title, id, album = "Harbour Glas") }
        val key = albumKey(songs.first())!!
        open(emptyList(), library = songs, view = FullScreen.EditAlbum(key), page = Page.Album(key))
        rig.busy.inUse += songs[1].path
        field(0).performTextReplacement("Harbour Glass")
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        waitFor { shows(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 3, 3)) }
        change()
        waitFor { shows(compose.activity.getString(R.string.edit_left_title)) }
        shelf = songs.mapIndexed { at, song -> if (at == 1) song else song.copy(album = "Harbour Glass") }
        repository.refresh()
        waitFor { (repository.state.value as LibraryState.Ready).library.album(key)?.songs?.size == 1 }

        rig.busy.inUse.clear()
        field(0).performTextReplacement("Harbour Glass (Live)")
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()

        waitFor { shows(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 3, 3)) }
    }

    /** Q1, Claude r5 P3-2: Back while the other songs were looked up asked Leave, then Also change on top of it. */
    @Test(timeout = TIMEOUT_MS)
    fun `Q1 Back while the other songs are looked up asks Leave only, and the lookup asks nothing after it`() {
        open(listOf(lantern), library = listOf(lantern, porch, reed, moth), page = Page.Album(albumKey(lantern)!!))
        field(ARTIST).performTextReplacement("Kit Callaway")
        compose.waitForIdle()
        // The lookup's busy check waits for the app's lyrics pipeline meanwhile.
        synchronized(Lyrify) {
            compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
            compose.waitForIdle()
            back()
            waitFor { shows(compose.activity.getString(R.string.edit_leave_title)) }
        }
        // Long enough for the lookup to end.
        repeat(20) {
            Thread.sleep(100)
            waitFor { true }
        }

        assertFalse(shows(compose.activity.resources.getQuantityString(R.plurals.edit_others_title, 2, 2, "Kit Calloway", "Kit Callaway")))
        assertTrue(shows(compose.activity.getString(R.string.edit_leave_title)))
    }

    /** Q8, critique 2 (2.2): a lookup cut short by Leave still asked, with the plans from before the retyping. */
    @Test(timeout = TIMEOUT_MS)
    fun `Q8 after Leave is cancelled and the name retyped, only the second lookup asks, with the new name`() {
        open(listOf(lantern), library = listOf(lantern, porch, reed, moth), page = Page.Album(albumKey(lantern)!!))
        field(ARTIST).performTextReplacement("Kit Callaway")
        compose.waitForIdle()
        synchronized(Lyrify) {
            compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
            compose.waitForIdle()
            back()
            waitFor { shows(compose.activity.getString(R.string.edit_leave_title)) }
            compose.onNodeWithText(compose.activity.getString(R.string.edit_cancel)).performClick()
            waitFor { !shows(compose.activity.getString(R.string.edit_leave_title)) }
            field(ARTIST).performTextReplacement("Kit Callowey")
            compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
            compose.waitForIdle()
        }

        waitFor { shows(compose.activity.resources.getQuantityString(R.plurals.edit_others_title, 2, 2, "Kit Calloway", "Kit Callowey")) }
        assertFalse(shows(compose.activity.resources.getQuantityString(R.plurals.edit_others_title, 2, 2, "Kit Calloway", "Kit Callaway")))
    }

    /** F5, Grok r5 P2: Undo of an album rename left its page on the new name, which no longer had songs. */
    @Test(timeout = TIMEOUT_MS)
    fun `F5 the Saved message's Undo of an album rename takes the page back to the old name`() {
        val ember = written("Ember Road", 91, album = "Harbour Glas")
        val ash = written("Ash Line", 92, album = "Harbour Glas")
        historyFromRig()
        val key = albumKey(ember)!!
        open(emptyList(), library = listOf(ember, ash), view = FullScreen.EditAlbum(key), page = Page.Album(key))
        field(0).performTextReplacement("Harbour Glass")
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).performClick()
        waitFor { shows(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, 2, 2)) }
        change()
        waitForToast(compose.activity.getString(R.string.edit_album_saved))
        val renamed = listOf(ember, ash).map { it.copy(album = "Harbour Glass") }
        shelf = renamed
        repository.refresh()
        waitFor { navNow.state.pages.lastOrNull() == Page.Album(albumKey(renamed.first())!!) }

        compose.runOnUiThread { toastsNow.current!!.dismiss(acted = true) }
        waitForToast(compose.activity.getString(R.string.edit_undone))
        shelf = listOf(ember, ash)
        repository.refresh()

        waitFor { navNow.state.pages.lastOrNull() == Page.Album(key) }
    }

    /** F7, Grok r5 P2: Undo of an artist rename left the artist's page on the new name. */
    @Test(timeout = TIMEOUT_MS)
    fun `F7 the message's Undo of an artist rename takes the page back to the old name`() {
        val lamp = written("Lamp Oil", 93)
        historyFromRig()
        open(listOf(lamp), library = listOf(lamp), page = Page.Artist("Kit Calloway"))
        renameArtist(lamp, "Kit Callaway", songs = 1)
        waitForToast(compose.activity.getString(R.string.edit_renamed))
        shelf = listOf(lamp.copy(artist = "Kit Callaway"))
        repository.refresh()
        waitFor { navNow.state.pages.lastOrNull() == Page.Artist("Kit Callaway") }

        compose.runOnUiThread { toastsNow.current!!.dismiss(acted = true) }
        waitForToast(compose.activity.getString(R.string.edit_undone))
        shelf = listOf(lamp)
        repository.refresh()

        waitFor { navNow.state.pages.lastOrNull() == Page.Artist("Kit Calloway") }
    }

    /** F13: an artist rename that left a song as it was took the page to the new name, though the old one still had it. */
    @Test(timeout = TIMEOUT_MS)
    fun `F13 an artist rename that leaves a song as it was keeps the page on the old name`() {
        val lamp = written("Lamp Oil", 94)
        val ash = written("Ash Line", 95)
        rig.busy.inUse += ash.path
        open(listOf(lamp), library = listOf(lamp, ash), page = Page.Artist("Kit Calloway"))
        renameArtist(lamp, "Kit Callaway", songs = 2)
        waitFor { rig.undo.memory().entries.size == 1 }
        shelf = listOf(lamp.copy(artist = "Kit Callaway"), ash)
        repository.refresh()
        waitFor { (repository.state.value as LibraryState.Ready).library.artist("Kit Callaway") != null }
        repeat(3) { waitFor { true } }

        assertEquals(Page.Artist("Kit Calloway"), navNow.state.pages.lastOrNull())
    }

    /** Opens History from the editor on screen. */
    private fun toHistory() {
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.edit_history)).performClick()
        waitFor { navNow.state.pages.lastOrNull() == Page.TagHistory && fields() == 0 }
    }

    /** Renames artist Kit Calloway to [to] from the artist page under the editor of [over], [songs] songs asked about. */
    private fun renameArtist(over: Song, to: String, songs: Int) {
        compose.runOnUiThread {
            navNow.close(FullScreen.EditTags(listOf(over.ref)))
            openRename("Kit Calloway")
        }
        waitForFields()
        field(0).performTextReplacement(to)
        compose.onNodeWithText(compose.activity.getString(R.string.edit_next)).performClick()
        val rename = compose.activity.resources.getQuantityString(R.plurals.edit_rename_songs, songs, songs)
        waitFor { shows(rename) }
        compose.onNodeWithText(rename).performClick()
        waitFor { shows(compose.activity.resources.getQuantityString(R.plurals.edit_confirm_title, songs, songs)) }
        change()
    }

    // Owner-approved words (2026-12-04)

    @Test(timeout = TIMEOUT_MS)
    fun `a write that fails unexpectedly says nothing new was written, and Save is on again`() {
        val lamp = written("Lamp Oil", 54)
        rig.ready = { throw IllegalStateException("made-up failure") }
        open(listOf(lamp), library = listOf(lamp, porch))
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()

        change()

        waitForToast("Couldn't save. Nothing new was written. Try again.")
        compose.waitForIdle()
        compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).assertIsEnabled()
    }

    @Test(timeout = TIMEOUT_MS)
    fun `Save says Reading, and stays off, while the Opus songs' headers are read`() {
        // A pipe: reading its header waits until the test lets it end.
        val pipe = File(folder.root, "Signal Fire.opus")
        assertEquals(0, ProcessBuilder("mkfifo", pipe.path).start().waitFor())
        val fire = song("Music/Porch Wire/Signal Fire.opus", album = "Porch Wire", id = 46).copy(ref = SongRef(pipe.path, 46))
        try {
            open(listOf(fire), library = listOf(fire, porch))

            compose.onNodeWithText("Reading").assertIsNotEnabled()
            compose.onNodeWithText(compose.activity.getString(R.string.edit_save)).assertDoesNotExist()
        } finally {
            FileOutputStream(pipe).close()
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText(compose.activity.getString(R.string.edit_save)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reading").assertDoesNotExist()
    }

    @Test(timeout = TIMEOUT_MS)
    fun `a picked cover lost with the process says so under the cover, and the cover the songs have shows`() {
        val picture = TagPicture(ByteArray(200 * 1024) { 5 }, "", FRONT_COVER, "image/jpeg")
        val saved = with(coverSaver("editor-lost")) { saverScope.save(CoverEdit.Replace(picture)) }!!
        // A new process: nothing in memory, and no draft on disk.
        coverDrafts.clear()
        drafts.deleteRecursively()

        assertEquals(CoverEdit.Keep, coverSaver("editor-lost").restore(saved))
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                CoverEditor(listOf(lantern), emptyMap(), CoverEdit.Keep, {}, "Harbour Glass", "Kit Calloway", token = "editor-lost", drafts = drafts)
            }
        }

        waitFor { compose.onAllNodesWithText("The cover you picked was lost. Pick it again.").fetchSemanticsNodes().isNotEmpty() }
    }

    /** Grok, council u7 r3: a draft cut short by the process's end came back as a cover, and was read on the main thread. */
    @Test(timeout = TIMEOUT_MS)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a draft that is no picture comes back as the songs' own cover, saying the picked one was lost`() {
        val saved = with(coverSaver("editor-broken")) { saverScope.save(CoverEdit.Replace(TagPicture(jpeg(), "", FRONT_COVER, "image/jpeg"))) }!!
        coverDrafts.clear()
        drafts.mkdirs()
        File(drafts, "editor-broken").writeBytes(ByteArray(4096) { 9 })
        var cover by mutableStateOf(coverSaver("editor-broken").restore(saved)!!)

        compose.setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                CoverEditor(listOf(lantern), emptyMap(), cover, { cover = it }, "Harbour Glass", "Kit Calloway", token = "editor-broken", drafts = drafts)
            }
        }

        waitFor { compose.onAllNodesWithText("The cover you picked was lost. Pick it again.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(CoverEdit.Keep, cover)
    }

    /** Grok review of round 3: a Remove tapped while the draft was read lost to the draft. */
    @Test(timeout = TIMEOUT_MS)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a cover choice made while the draft is read wins over the draft`() {
        val picture = TagPicture(jpeg(), "", FRONT_COVER, "image/jpeg")
        val saved = with(coverSaver("editor-slow")) { saverScope.save(CoverEdit.Replace(picture)) }!!
        coverDrafts.clear()
        drafts.mkdirs()
        // A pipe: reading the draft waits until the test writes it.
        val pipe = File(drafts, "editor-slow")
        assertEquals(0, ProcessBuilder("mkfifo", pipe.path).start().waitFor())
        var cover by mutableStateOf(coverSaver("editor-slow").restore(saved)!!)
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                CoverEditor(listOf(lantern), emptyMap(), cover, { cover = it }, "Harbour Glass", "Kit Calloway", token = "editor-slow", drafts = drafts)
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText(compose.activity.getString(R.string.edit_cover_remove)).performClick()
        // Read-write never waits for a reader, and the picture fits in the pipe.
        RandomAccessFile(pipe, "rw").use { it.write(picture.data) }
        waitFor { "editor-slow" !in unreadDrafts }

        assertEquals(CoverEdit.Remove, cover)
    }

    /** Grok review of round 3: a draft write still running when its editor ended put the file back after it was deleted. */
    @Test(timeout = TIMEOUT_MS)
    fun `a draft dropped while it is still being written is gone once both end`() {
        val picture = TagPicture(ByteArray(8 shl 20) { 4 }, "", FRONT_COVER, "image/jpeg")

        edits.launch { keepDraft(drafts, "editor-11", picture) }
        dropDraft(drafts, "editor-11")
        waitFor { drafts.list().orEmpty().none { it.endsWith(".part") } && !File(drafts, "editor-11").exists() }
        Thread.sleep(500)
        waitFor { true }

        assertFalse(File(drafts, "editor-11").exists())
    }

    /** A real JPEG, as the cover pipeline makes one. */
    private fun jpeg(): ByteArray = ByteArrayOutputStream().also { createBitmap(8, 8).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()

    // History

    /** Council u7 r3 (both): History's Undo said nothing when the phone turned while it ran. */
    @Test(timeout = TIMEOUT_MS)
    fun `History's Undo says how it went on the new screen when the phone turns while it runs`() {
        val lamp = written("Lamp Oil", 57)
        historyFromRig()
        open(listOf(lamp), library = listOf(lamp, porch))
        val undo = undoInHistory()

        synchronized(TagsGraph) {
            compose.onNodeWithContentDescription(undo).performClick()
            compose.waitForIdle()
            turn()
        }

        waitForToast(compose.activity.getString(R.string.edit_undone))
    }

    /** H1: History opened from a clean editor, its Undo tapped, the phone turned while it runs. */
    @Test(timeout = TIMEOUT_MS)
    fun `H1 History's Undo over a parked editor says how it went after a turn, and Back comes back to the editor`() {
        val lamp = written("Lamp Oil", 100)
        historyFromRig()
        open(listOf(lamp), library = listOf(lamp, porch))
        val undo = undoInHistory()
        compose.runOnUiThread { navNow.back() }
        waitFor { navNow.state.pages.isEmpty() }
        val view = FullScreen.EditTags(listOf(lamp.ref))
        compose.runOnUiThread { navNow.show(view) }
        waitForFields()
        toHistory()
        waitFor { compose.onAllNodes(hasContentDescription(undo) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }

        synchronized(TagsGraph) {
            compose.onNodeWithContentDescription(undo).performClick()
            compose.waitForIdle()
            turn()
        }
        waitForToast(compose.activity.getString(R.string.edit_undone))
        compose.runOnUiThread { navNow.back() }
        waitForFields()

        assertEquals(listOf<FullScreen>(view), navNow.state.views)
    }

    /** H4: the Saved message's Undo tapped, the phone turned while it runs. */
    @Test(timeout = TIMEOUT_MS)
    fun `H4 the Saved message's Undo says how it went on the new screen when the phone turns while it runs`() {
        val lamp = written("Lamp Oil", 101)
        historyFromRig()
        open(listOf(lamp), library = listOf(lamp, porch))
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        change()
        waitForToast(compose.activity.getString(R.string.edit_saved))

        synchronized(TagsGraph) {
            compose.runOnUiThread { toastsNow.current!!.dismiss(acted = true) }
            waitFor { true }
            turn()
        }

        waitForToast(compose.activity.getString(R.string.edit_undone))
    }

    /** Council u7 r3 (both): an Undo that failed unexpectedly said nothing at all. */
    @Test(timeout = TIMEOUT_MS)
    fun `History's Undo that fails unexpectedly says it couldn't undo`() {
        val lamp = written("Lamp Oil", 58)
        historyFromRig()
        open(listOf(lamp), library = listOf(lamp, porch))
        val undo = undoInHistory()
        rig.ready = { throw IllegalStateException("made-up failure") }

        compose.onNodeWithContentDescription(undo).performClick()

        waitForToast(compose.activity.getString(R.string.tags_undo_failed))
    }

    /** Council u7 r4 (Opus P3-4): the Saved message's Undo ran beside History's own Undo for the same edit. */
    @Test(timeout = TIMEOUT_MS)
    fun `while the Saved message's Undo runs, History's Undo buttons stay off`() {
        val lamp = written("Lamp Oil", 73)
        historyFromRig()
        open(listOf(lamp), library = listOf(lamp, porch))
        val undo = undoInHistory()

        synchronized(TagsGraph) {
            compose.runOnUiThread { toastsNow.current!!.dismiss(acted = true) }
            waitFor { true }
            compose.onNodeWithContentDescription(undo).assertIsNotEnabled()
        }

        waitForToast(compose.activity.getString(R.string.edit_undone))
    }

    /** Grok review of round 4: the first of two Undos to end turned History's Undo buttons on while the other ran. */
    @Test(timeout = TIMEOUT_MS)
    fun `with History's Undo and the message's Undo both running, the buttons stay off until both end`() {
        val lamp = written("Lamp Oil", 74)
        val ash = written("Ash Line", 75)
        historyFromRig()
        open(listOf(lamp), library = listOf(lamp, ash, porch))
        val first = undoInHistory()
        compose.runOnUiThread {
            toastsNow.current!!.dismiss()
            navNow.show(FullScreen.EditTags(listOf(ash.ref)))
        }
        waitForFields()
        field(TITLE).performTextReplacement("Ash Line (Live)")
        save()
        change()
        waitForToast(compose.activity.getString(R.string.edit_saved))
        waitFor { navNow.state.views.isEmpty() }
        val second = compose.activity.getString(R.string.edit_undo_named, compose.activity.getString(R.string.edit_label_song, "Ash Line (Live)"))
        waitFor { compose.onAllNodesWithContentDescription(second).fetchSemanticsNodes().isNotEmpty() }
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val calls = AtomicInteger()
        // Each Undo waits for the writer twice: its first wait is held.
        rig.ready = { gates.getOrNull(calls.getAndIncrement())?.await() }

        // History's Undo for the first edit, then the message's for the second, each held.
        compose.onNodeWithContentDescription(first).performClick()
        waitFor { calls.get() == 1 }
        compose.runOnUiThread { toastsNow.current!!.dismiss(acted = true) }
        waitFor { calls.get() == 2 }
        gates[0].complete(Unit)
        waitForToast(compose.activity.getString(R.string.edit_undone))

        compose.onNodeWithContentDescription(second).assertIsNotEnabled()
        // The second Undo's own message: it has ended. One left running would keep the Undo count of every later test.
        compose.runOnUiThread { toastsNow.current!!.dismiss() }
        gates[1].complete(Unit)
        waitForToast(compose.activity.getString(R.string.edit_undone))
    }

    /** Saves "Lamp Oil (Live)" in the open editor and opens History: the Undo button's name for that edit. */
    private fun undoInHistory(): String {
        field(TITLE).performTextReplacement("Lamp Oil (Live)")
        save()
        change()
        waitForToast(compose.activity.getString(R.string.edit_saved))
        waitFor { navNow.state.views.isEmpty() }
        compose.runOnUiThread { navNow.open(Page.TagHistory) }
        val undo = compose.activity.getString(R.string.edit_undo_named, compose.activity.getString(R.string.edit_label_song, "Lamp Oil (Live)"))
        // On, not only there: a tap on it while off does nothing.
        waitFor { compose.onAllNodes(hasContentDescription(undo) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        return undo
    }

    /** Council u7 r3 (Opus P3-3): what runs after the songs are written never makes the save read as failed. */
    @Test(timeout = TIMEOUT_MS)
    fun `a step after the songs are written that fails is logged, and the write and its Undo still say what they wrote`() {
        val lamp = written("Lamp Oil", 59)
        val plans = TagEdits.songs(listOf(lamp), TagForm.of(listOf(lamp)).with(TagField.TITLE, "Lamp Oil II"), CoverEdit.Replace(TagPicture(byteArrayOf(1, 2, 3), "", FRONT_COVER, "image/jpeg")))
        val hearts = object : FavouritesPort {
            override val songs: Flow<List<SongRef>> = flowOf(emptyList())
            override val collections: Flow<List<FavouriteCollection>> = flow { throw IllegalStateException("made-up failure") }
            override suspend fun setSongs(songs: List<SongRef>, favourite: Boolean): Boolean = true
            override suspend fun setCollection(collection: FavouriteCollection, favourite: Boolean): Boolean = true
        }
        val versions: (Collection<String>) -> Unit = { throw IllegalStateException("made-up failure") }
        val library = Library.of(listOf(lamp), Settings())

        val written = runBlocking { writeEdit(rig.writer, hearts, library, plans.mapNotNull { it.job }, plans.map { it.song to it.after }, EditKind.SONG, "Lamp Oil", coversChanged = versions) }
        val entry = checkNotNull((written as BatchResult.Done).entryId)
        val undone = runBlocking { undoEdit(rig.writer, rig.undo, hearts, library, entry, coversChanged = versions) }

        assertEquals(1, (undone as BatchResult.Done).report().written)
    }

    /** Council u7 r3 (Opus P3-1): every editor said Reading on its first frames, also with no Opus song. */
    @Test(timeout = TIMEOUT_MS)
    fun `an editor with no Opus song says Save from its first frame`() {
        open(listOf(lantern), library = listOf(lantern, porch))
        val one = fields()
        compose.mainClock.autoAdvance = false

        compose.runOnUiThread { navNow.show(FullScreen.EditTags(listOf(porch.ref))) }
        // A frame at a time, until the new editor's first frame.
        val until = System.currentTimeMillis() + 10_000
        while (fields() == one && System.currentTimeMillis() < until) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeByFrame()
        }

        assertEquals(2 * one, fields())
        // Said by the new editor: the one under it says nothing.
        assertEquals(1, compose.onAllNodesWithText(compose.activity.getString(R.string.edit_save)).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Reading", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /**
     * Council u7 (2026-12-02): Undo was on again before the list showed it done, and History missed a Save still running.
     * Round 2 (both): a turn during an Undo turned every Undo on again, and one that threw left them all off.
     */
    @Test(timeout = TIMEOUT_MS)
    fun `History reads its list again after every write and Undo, and an Undo running anywhere keeps every Undo off until that list is in`() {
        val history = File("src/main/java/app/lyrify/ui/TagHistory.kt").readText()
        val page = history.substringAfter("fun TagHistoryPage(").substringBefore("\n}\n")
        val write = history.substringAfter("internal fun startWrite(").substringBefore("\n}\n")

        // The Undo running is the process's, as the writes are, so a new page after a turn of the phone sees it.
        assertTrue(Regex("""\nprivate var undoing by mutableIntStateOf\(0\)""").containsMatchIn(history))
        assertTrue(Regex("""\nprivate var undoneAt by mutableIntStateOf\(0\)""").containsMatchIn(history))
        // Only a list read from the Undo's own end on turns its button on again: never a write that ended meanwhile.
        assertTrue(Regex("""produceState<List<HistoryRow>\?>\(null, finished\) \{\s+val from = finished\s+value = withContext\(Dispatchers\.IO\) \{[^\n]*\}\s+readFrom = from""").containsMatchIn(page))
        assertTrue(page.contains("enabled = access && undoing == 0 && readFrom >= undoneAt"))
        // Set before the Undo, and cleared however it ends.
        assertTrue(Regex("""undoing\+\+\s+val app = context\.applicationContext\s+edits\.launch \{\s+val result = try \{\s+undoOrNull\(app, row\.id, row\.kind\)\s+\} finally \{\s+undoneAt = \+\+finished\s+undoing--""").containsMatchIn(page))
        assertTrue(Regex("""writeEdit\(app, plans, kind, label\)""").containsMatchIn(write))
        // The message's Undo, too.
        assertTrue(Regex("""undoing\+\+\s+val undone = try \{\s+undoOrNull\(app, entry, kind\)\s+\} finally \{\s+undoneAt = \+\+finished\s+undoing--""").containsMatchIn(write))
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
        val saver = coverSaver(token)
        val saved = with(saver) { saverScope.save(cover) } ?: return null
        return coverSaver(token).restore(saved)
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

        val saved = with(coverSaver("editor-2")) { saverScope.save(CoverEdit.Replace(picture)) }

        assertEquals(true, saved!!.length < 64)
        assertEquals(CoverEdit.Keep, coverSaver("editor-from-a-dead-process").restore(saved))
    }

    @Test(timeout = TIMEOUT_MS)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a chosen cover comes back after the process ended, read from the editor's own file off the main thread, and only the last few files are kept`() {
        val picture = TagPicture(jpeg(), "", FRONT_COVER, "image/jpeg")
        runBlocking { keepDraft(drafts, "editor-3", picture) }
        val saved = with(coverSaver("editor-3")) { saverScope.save(CoverEdit.Replace(picture)) }!!

        // A new process: nothing in memory. The saved state comes back at once; the file is read after.
        coverDrafts.clear()
        var cover by mutableStateOf(coverSaver("editor-3").restore(saved)!!)
        assertEquals(CoverEdit.Keep, cover)
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
                CoverEditor(listOf(lantern), emptyMap(), cover, { cover = it }, "Harbour Glass", "Kit Calloway", token = "editor-3", drafts = drafts)
            }
        }
        waitFor { cover == CoverEdit.Replace(picture) }

        (4..9).forEach { runBlocking { keepDraft(drafts, "editor-$it", picture.copy(data = ByteArray(10) { _ -> it.toByte() })) } }
        assertEquals(4, drafts.listFiles()!!.size)
        assertFalse(File(drafts, "editor-3").exists())
    }

    /** Council u7 r2 (both): the Saver wrote the draft on the main thread, and the file stayed after the editor left. */
    @Test(timeout = TIMEOUT_MS)
    fun `the saved state writes no file, the picked cover's draft is written off the main thread, and it goes when its editor ends`() {
        val picture = TagPicture(ByteArray(100 * 1024) { 3 }, "", FRONT_COVER, "image/jpeg")
        val draft = File(drafts, "editor-10")

        with(coverSaver("editor-10")) { saverScope.save(CoverEdit.Replace(picture)) }
        assertFalse(draft.exists())

        runBlocking { keepDraft(drafts, "editor-10", picture) }
        assertTrue(draft.isFile)
        // Written whole under another name first, then named: a write cut short is never read as the draft.
        assertEquals(listOf("editor-10"), drafts.list()!!.toList())

        dropDraft(drafts, "editor-10")
        waitFor { !draft.exists() }
        assertNull(coverDrafts["editor-10"])
    }

    // The editor on a made-up library

    private val reset get() = compose.activity.getString(R.string.edit_reset)

    private fun use(name: String) = compose.activity.getString(R.string.edit_suggestion_use, name)

    // The library a test reads, and changes under an open editor.
    private var shelf = emptyList<Song>()

    // Each read of the songs waits for this: a test holds it to keep the library Loading.
    private var reads = CountDownLatch(0)
    private lateinit var repository: LibraryRepository

    // What the test draws, as the app's shell would; drawn again by a new activity on a real turn of the phone.
    private lateinit var content: @Composable () -> Unit

    // The navigator and messages on screen now: made again on a turn of the phone, as the app's are.
    private lateinit var navNow: Navigator
    private lateinit var toastsNow: ToastState

    /**
     * Edit tags for [edited] (or [view]), over [library], with notification access on and the window edge to edge as
     * KJB's is; the view drawn from the navigator, as the app draws it.
     */
    private fun open(edited: List<Song>, library: List<Song>, restoration: StateRestorationTester? = null, view: FullScreen = FullScreen.EditTags(edited.map { it.ref }), page: Page? = null, fields: Boolean = true) {
        shelf = library
        val source = object : LibrarySource {
            override fun read(): SongsRead {
                reads.await()
                return SongsRead.Songs(shelf)
            }
            override fun stamp(): String? = shelf.hashCode().toString()
            override val changes = emptyFlow<Unit>()
        }
        repository = LibraryRepository(source, flowOf(Settings()), scope)
        val before = LibraryGraph.putRepository(repository)
        libraryBack = { LibraryGraph.putRepository(before) }
        Secure.putString(compose.activity.contentResolver, "enabled_notification_listeners", ComponentName(compose.activity, NowPlayingListener::class.java).flattenToString())
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
        content = {
            val nav = rememberNavigator(DockTab.LIBRARY) { NavState.start(DockTab.LIBRARY).let { start -> page?.let(start::open) ?: start }.show(view) }
            val toasts = rememberToastState(null)
            navNow = nav
            toastsNow = toasts
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics(), LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides toasts) {
                // The shell's own Back and view layers: a back swipe from a page draws the views it goes back to.
                val pages = remember { SeekableTransitionState(pageLayerOf(nav.state)) }
                val swipe = remember { BackSwipe() }
                PagesBack(nav, pages, swipe, reduced = false)
                val top = nav.state.pages.lastOrNull().takeIf { nav.state.views.isEmpty() }
                if (top == Page.TagHistory) TagHistoryPage()
                if (top is Page.Artist) rememberLibraryUi()?.library?.let { ArtistEditHost(it, top.name) }
                SharedTransitionLayout {
                    ViewsBack(nav, swipe, reduced = false)
                    ViewLayers(nav.state.views, (swipe.taking as? BackTaking.Pages)?.views.orEmpty(), barOnScreen = false, swipe, reduced = false, remember { Kept(0f) }) { shown ->
                        when (shown) {
                            is FullScreen.EditTags -> EditTagsView(shown)
                            is FullScreen.EditAlbum -> EditAlbumView(shown)
                            else -> Unit
                        }
                    }
                }
                // A slot of the test's own, newer than the editor's, as the shell's is.
                key(nav.state.views) { ToastSlot() }
            }
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
        if (fields) waitForFields()
    }

    /** A back swipe from the left edge as the platform sends one, through the activity's dispatcher: started, then moved halfway. */
    private fun startSwipe() {
        compose.runOnUiThread {
            val back = compose.activity.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.5f, BackEventCompat.EDGE_LEFT))
        }
        waitFor { true }
    }

    /** The swipe [startSwipe] began, let go of ([commit]) or given up. */
    private fun endSwipe(commit: Boolean) {
        compose.runOnUiThread {
            val back = compose.activity.onBackPressedDispatcher
            if (commit) back.onBackPressed() else back.dispatchOnBackCancelled()
        }
        waitFor { true }
    }

    /** The phone's Back, as a key or three-button press: through the activity's dispatcher, the clock left as it is. */
    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** With the clock paused: a frame at a time until [done], for at most [frames]. */
    private fun framesUntil(frames: Int = 30, done: () -> Boolean) {
        repeat(frames) {
            if (done()) return
            frame()
        }
        assertTrue("not within $frames frames", done())
    }

    /** With the clock paused: one frame, drawing the state as it is now. */
    private fun frame() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun shows(text: String): Boolean = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Drawn, said or not: an editor under another view or under a page says nothing to TalkBack, which only the unmerged tree still has. */
    private fun shown(description: String): Boolean = compose.onAllNodesWithContentDescription(description, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** A real turn of the phone: the activity is made again and draws [content] from what the old one saved. */
    private fun turn() {
        compose.activityRule.scenario.recreate()
        compose.runOnUiThread { compose.activity.setContent(content = content) }
        waitFor { true }
    }

    /** History's list is the [rig]'s, as the app's History reads the app writer's. */
    private fun historyFromRig() {
        TagsGraph.undo(compose.activity)
        val parts = TagsGraph::class.java.getDeclaredField("parts").apply { isAccessible = true }.get(TagsGraph)!!
        val undo = parts.javaClass.getDeclaredField("undo").apply { isAccessible = true }
        val before = undo.get(parts)
        undo.set(parts, rig.undo)
        historyBack = { undo.set(parts, before) }
    }

    private var historyBack: () -> Unit = {}

    private fun waitForFields() {
        compose.waitUntil(30_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The fields drawn, as [shown]. */
    private fun fields(): Int = compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).fetchSemanticsNodes().size

    /** The confirm question's Change, not the cover's. */
    private fun change() {
        compose.onAllNodesWithText(compose.activity.getString(R.string.edit_change)).onLast().performClick()
        compose.waitForIdle()
    }

    /** Until the message on screen now says [text]. */
    private fun waitForToast(text: String) {
        waitFor { toastsNow.current?.toast?.text == text }
    }

    /**
     * Until [done], running what the app's own Main dispatcher has queued meanwhile (a write's and a lookup's ends), and
     * the screen's frames after it: the test's clock runs only the screen's.
     */
    private fun waitFor(done: () -> Boolean) {
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            done()
        }
    }

    // A tag writer over made-up files in a temporary folder, put in place of the app's for one test.
    private val rig by lazy { WriterRig(folder.root) }
    private var writerBack: () -> Unit = {}

    /** [title] as a made-up file the [rig] writes, and as the library lists it; the app's writer is the rig's from now. */
    private fun written(title: String, id: Long, album: String = "Harbour Glass"): Song {
        val target = rig.song(title, id, mapOf("TITLE" to listOf(title), "ARTIST" to listOf("Kit Calloway"), "ALBUM" to listOf(album)))
        val field = TagsGraph::class.java.getDeclaredField("writer").apply { isAccessible = true }
        val before = field.get(TagsGraph)
        if (before !== rig.writer) {
            field.set(TagsGraph, rig.writer)
            writerBack = { field.set(TagsGraph, before) }
        }
        return song("Music/KJB test/Harbour Glass/$title.mp3", title = title, artist = "Kit Calloway", album = album, id = id).copy(ref = SongRef(target.path, id))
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

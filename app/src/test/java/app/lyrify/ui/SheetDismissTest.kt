package app.lyrify.ui

import android.net.Uri
import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import app.lyrify.R
import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.BackupSnapshot
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.PlaylistsState
import app.lyrify.library.SongsRead
import app.lyrify.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Every way to put a sheet away but its own buttons. */
internal val SHEET_WAYS: List<String> = listOf("content", "handle", "scrim", "back")

/** Whether the sheet that says [text] is on the screen. */
internal fun ComposeTestRule.sheetShows(text: String): Boolean = runCatching { onNodeWithText(text).assertIsDisplayed() }.isSuccess

/** The sheet that says [text] put away [way] ([SHEET_WAYS]), as far as it has that way, and the screen left to settle. */
internal fun ComposeTestRule.putSheetAway(way: String, text: String) {
    dismissSheet(way, text)
    settle()
}

internal fun ComposeTestRule.dismissSheet(way: String, text: String) {
    fun SemanticsNodeInteraction.dragAway() = performTouchInput { swipeDown(startY = centerY, endY = centerY + 1_500f, durationMillis = 150) }
    val handle = onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true)
    val scrim = onNode(hasContentDescription("Close sheet"))
    when (way) {
        "content" -> if (sheetShows(text)) onNodeWithText(text).dragAway()
        "handle" -> if (runCatching { handle.assertIsDisplayed() }.isSuccess) handle.dragAway()
        "scrim" -> if (runCatching { scrim.assertExists() }.isSuccess) scrim.performSemanticsAction(SemanticsActions.OnClick)
        "back" -> (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        else -> error("no such way: $way")
    }
}

/** Well short of the second after which a sheet still asked for comes back. */
private fun ComposeTestRule.settle() {
    repeat(3) {
        waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        mainClock.advanceTimeBy(250)
    }
    waitForIdle()
}

/** The time after which a sheet put away and still asked for is back, and the screen left to settle. */
internal fun ComposeTestRule.sheetTimeToComeBack() {
    mainClock.advanceTimeBy(1_000)
    settle()
}

/** A sheet that stays up while what it asks changes, one put away and still asked for, and one that stays while it works (restore, Import from app and its Undo). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class SheetDismissTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var putBack: () -> Unit = {}

    @After
    fun putThePhoneBack() {
        putBack()
        scope.cancel()
    }

    private fun text(id: Int) = compose.activity.getString(id)

    private fun waitFor(what: String, shown: () -> Boolean) {
        runCatching {
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idle()
                shown()
            }
        }
        assertTrue(what, shown())
    }

    /** Whether the sheet's button [words] can be tapped. */
    private fun button(words: String): Boolean = compose.onAllNodes(hasText(words) and hasClickAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty()

    private fun tap(words: String) = compose.onNode(hasText(words) and hasClickAction()).performClick()

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalToasts provides remember { ToastState() }) { LyrifyTheme(content = content) }
    }

    @Test
    fun aSheetPutAwayAnswersForWhatItShowsNowAndNotForWhatItOpenedWith() {
        var asked by mutableStateOf<String?>(null)
        val turnedAway = mutableListOf<String>()
        show {
            asked?.let { name ->
                LyrifySheet(
                    onDismiss = {
                        turnedAway += name
                        asked = null
                    },
                ) { Text("$name asks to join") }
            }
        }
        val answered = SHEET_WAYS.associateWith { way ->
            turnedAway.clear()
            for (name in listOf("Wren", "Auk")) {
                asked = name
                compose.settle()
                compose.onNodeWithText("$name asks to join").assertIsDisplayed()
            }
            compose.putSheetAway(way, "Auk asks to join")
            turnedAway.toList()
        }

        assertEquals(SHEET_WAYS.associateWith { listOf("Auk") }, answered)
    }

    @Test
    fun aSheetStillAskedForOnceItIsPutAwayComesBackAndNoneIsLeftUnseen() {
        var asked by mutableStateOf(true)
        show { if (asked) LyrifySheet(onDismiss = {}) { Text("Wren asks to join") } }
        // Twice each: one that came back once can be put away, and comes back, again.
        val back = SHEET_WAYS.associateWith { way ->
            List(2) {
                compose.putSheetAway(way, "Wren asks to join")
                val seen = compose.sheetShows("Wren asks to join")
                compose.sheetTimeToComeBack()
                seen to compose.sheetShows("Wren asks to join")
            }
        }

        assertEquals("seen once put away, and a second later", SHEET_WAYS.associateWith { listOf(false to true, false to true) }, back)
        asked = false
        compose.settle()
        assertFalse("its window is gone", ShadowDialog.getLatestDialog().isShowing)
    }

    @Test
    fun aSheetSwipedAwayAndStillAskedForComesBackWhole() {
        show { LyrifySheet(onDismiss = {}) { Text("Wren asks to join") } }
        compose.settle()
        fun width() = compose.onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        val whole = width()
        val back = (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher
        compose.runOnUiThread {
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 1f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        assertEquals("under the finger", whole * BACK_SCALE, width(), 0.5f)
        compose.runOnUiThread { back.onBackPressed() }
        compose.settle()
        assertFalse(compose.sheetShows("Wren asks to join"))
        compose.sheetTimeToComeBack()
        compose.onNodeWithText("Wren asks to join").assertIsDisplayed()
        assertEquals("come back", whole, width(), 0.5f)
    }

    @Test
    fun aBackSwipeLeavesASheetAtWorkAsItIs() {
        show { LyrifySheet(onDismiss = {}, dismissible = false) { Text("Wren asks to join") } }
        compose.settle()
        // It has no handle to measure.
        fun place() = compose.onNodeWithText("Wren asks to join").fetchSemanticsNode().boundsInRoot
        val before = place()
        val back = (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher
        compose.runOnUiThread {
            back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 1f, BackEventCompat.EDGE_LEFT))
        }
        compose.waitForIdle()
        assertEquals(before, place())
    }

    @Test
    fun theNextOfTheAisAsksShowsOnceTheOneBeforeItIsPutAway() {
        // One window for all of them, so the ask that follows is in the sheet just put away.
        var asks by mutableStateOf(emptyList<AiAsk>())
        show { AiAskSheets(asks.firstOrNull(), onAllow = {}, onOpenAppInfo = {}, onAllowAddon = {}, onNotNow = { asks = asks.drop(1) }) }
        val next = SHEET_WAYS.associateWith { way ->
            asks = listOf(AiAsk.PROGRESS, AiAsk.BATTERY)
            compose.settle()
            compose.putSheetAway(way, text(R.string.ask_progress_title))
            compose.sheetTimeToComeBack()
            val shown = asks to compose.sheetShows(text(R.string.setup_battery_title))
            compose.putSheetAway(way, text(R.string.setup_battery_title))
            shown to asks
        }

        assertEquals(SHEET_WAYS.associateWith { (listOf(AiAsk.BATTERY) to true) to emptyList<AiAsk>() }, next)
        assertFalse("its window is gone", ShadowDialog.getLatestDialog().isShowing)
    }

    @Test
    fun aSecondTapOrBackOnASheetJustPutAwayDoesNotAnswerTheNextAskNobodySaw() {
        val battery = text(R.string.setup_battery_title)
        var asks by mutableStateOf(emptyList<AiAsk>())
        show { AiAskSheets(asks.firstOrNull(), onAllow = {}, onOpenAppInfo = {}, onAllowAddon = {}, onNotNow = { asks = asks.drop(1) }) }
        // As a double tap, while the sheet still slides away, and once it is away, when Material takes no Back.
        val again = listOf(0L, 50L, 100L, 300L, 900L).map { "scrim" to it } + listOf(0L, 50L, 100L).map { "back" to it }
        val next = again.associateWith { (way, later) ->
            asks = listOf(AiAsk.BATTERY, AiAsk.ADDON)
            compose.settle()
            compose.mainClock.autoAdvance = false
            compose.dismissSheet("scrim", battery)
            compose.mainClock.advanceTimeBy(later)
            compose.dismissSheet(way, battery)
            compose.mainClock.advanceTimeBy(50)
            compose.mainClock.autoAdvance = true
            compose.sheetTimeToComeBack()
            (asks to compose.sheetShows(text(R.string.addon_locked_title))).also {
                asks = emptyList()
                compose.settle()
            }
        }

        assertEquals(again.associateWith { listOf(AiAsk.ADDON) to true }, next)
    }

    @Test
    fun aSheetPutAwayWhileItComesBackIsAnsweredAndComesBackAgain() {
        var away = 0
        show { LyrifySheet(onDismiss = { away++ }) { Text("Wren asks to join") } }
        compose.settle()
        compose.putSheetAway("scrim", "Wren asks to join")
        compose.mainClock.autoAdvance = false
        fun top() = compose.onNodeWithText("Wren asks to join").getUnclippedBoundsInRoot().top
        val unseen = top()
        var frames = 0
        while (top() == unseen && frames++ < 200) compose.mainClock.advanceTimeByFrame()
        assertTrue("it comes back", top() < unseen)
        compose.dismissSheet("scrim", "Wren asks to join")
        compose.mainClock.advanceTimeBy(500)
        assertEquals("put away twice", 2 to false, away to compose.sheetShows("Wren asks to join"))
        compose.mainClock.autoAdvance = true
        compose.sheetTimeToComeBack()
        assertTrue("back again", compose.sheetShows("Wren asks to join"))
    }

    @Test
    fun aSheetWhoseWorkBeginsAsItSlidesAwayComesUpAgainUnansweredAndIsPutAwayOnceItIsDone() {
        val words = "Bring back the playlists"
        var busy by mutableStateOf(false)
        var away = 0
        show { LyrifySheet(onDismiss = { away++ }, dismissible = !busy) { Text(words) } }
        compose.settle()
        fun top() = compose.onNodeWithText(words).getUnclippedBoundsInRoot().top
        val rest = top()
        val bottom = compose.onNode(hasContentDescription("Close sheet")).getUnclippedBoundsInRoot().bottom
        // Material takes a sheet for hidden from half of its way down. Work of half a second ends while the sheet is away.
        val slid = listOf("flick", "scrim", "back").flatMap { way -> listOf(0.1f, 0.7f).flatMap { part -> listOf(500L, 3_000L).map { Triple(way, part, it) } } }
        for ((way, part, work) in slid) {
            val row = "$way, work of $work ms from $part of its way"
            away = 0
            compose.mainClock.autoAdvance = false
            if (way == "flick") compose.onNodeWithText(words).performTouchInput { swipeDown(startY = centerY, endY = centerY + 90f, durationMillis = 50) } else compose.dismissSheet(way, words)
            var frames = 0
            while (top() < rest + (bottom - rest) * part && frames++ < 200) compose.mainClock.advanceTimeByFrame()
            assertTrue("$row: it slid that far", top() >= rest + (bottom - rest) * part)
            assertEquals("$row: answered before it", 0, away)
            busy = true
            compose.mainClock.advanceTimeBy(500)
            assertFalse("$row: it left", compose.sheetShows(words))
            compose.mainClock.advanceTimeBy(work - 500)
            busy = false
            compose.mainClock.autoAdvance = true
            compose.sheetTimeToComeBack()
            assertEquals("$row: asks answered and in sight, back", 0 to true, away to compose.sheetShows(words))
            compose.putSheetAway("scrim", words)
            assertEquals("$row: asks answered and in sight, put away", 1 to false, away to compose.sheetShows(words))
            compose.sheetTimeToComeBack()
        }
    }

    @Test
    fun aSheetThatCannotBePutAwayFlickedDownAsItRisesIsNotLeftUnseen() {
        // A newer KJB's update sheet from the start; a restore begun as its sheet rises.
        val words = "Update KJB"
        var asked by mutableStateOf(false)
        var works by mutableStateOf(true)
        show { if (asked) LyrifySheet(onDismiss = {}, dismissible = !works) { Text(words) } }
        // By one finger, or with a second one still on it: that one's lift, so many frames after the sheet left, can stop the show that brings it back.
        val rises = listOf(true to null, false to null) + (58..66).map { true to it }
        val lifts = mutableListOf<Pair<Boolean, Boolean>>()
        val up = rises.associateWith { (fromTheStart, lift) ->
            works = fromTheStart
            compose.settle()
            compose.mainClock.autoAdvance = false
            asked = true
            var frames = 0
            while (!compose.sheetShows(words) && frames++ < 60) compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeBy(80)
            works = true
            compose.mainClock.advanceTimeByFrame()
            if (lift == null) {
                compose.onNodeWithText(words).performTouchInput { swipeDown(startY = centerY, endY = centerY + 600f, durationMillis = 100) }
            } else {
                compose.onNodeWithText(words).performTouchInput {
                    down(0, center - Offset(20f, 0f))
                    down(1, center + Offset(20f, 0f))
                    repeat(6) { moveBy(0, Offset(0f, 100f)) }
                    up(0)
                    repeat(3) { moveBy(1, Offset(0f, 60f)) }
                }
            }
            val left = (1..40).any {
                compose.mainClock.advanceTimeByFrame()
                !compose.sheetShows(words)
            }
            assertTrue("not to be put away from the start $fromTheStart, a second finger's lift $lift: it left", left)
            lift?.let { frames ->
                repeat(frames) { compose.mainClock.advanceTimeByFrame() }
                val inSight = compose.sheetShows(words)
                compose.onNodeWithText(words).performTouchInput { up(1) }
                compose.mainClock.advanceTimeBy(300)
                lifts += inSight to compose.sheetShows(words)
            }
            compose.mainClock.advanceTimeBy(2_000)
            compose.sheetShows(words).also {
                asked = false
                compose.mainClock.autoAdvance = true
                compose.settle()
            }
        }

        assertEquals("up two seconds later", rises.associateWith { true }, up)
        // Without one of these, nothing here needs the sheet asked up again.
        assertTrue("a lift stopped the show unseen: $lifts", false to false in lifts)
        assertEquals("the first lift, too early to stop it: in sight then, and soon after", false to true, lifts.first())
        assertTrue("the last lift: it was in sight", lifts.last().first)
    }

    @Test
    fun aSheetItsCallerClosesALittleLaterIsNotSeenAgain() {
        // As an answer to a Camp's ask: written first, and the sheet goes once it is.
        var asked by mutableStateOf(true)
        show {
            val answers = rememberCoroutineScope()
            if (asked) {
                LyrifySheet(
                    onDismiss = {
                        answers.launch {
                            delay(700)
                            asked = false
                        }
                    },
                ) { Text("Wren asks to join") }
            }
        }
        compose.settle()
        compose.onNode(hasContentDescription("Close sheet")).performSemanticsAction(SemanticsActions.OnClick)
        val seen = (1..30).filter {
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(100)
            compose.sheetShows("Wren asks to join")
        }

        assertEquals("seen again, in tenths of a second", emptyList<Int>(), seen)
        assertFalse(asked)
        assertFalse("its window is gone", ShadowDialog.getLatestDialog().isShowing)
    }

    @Test
    fun aSheetWhoseScreenIsBeingLeftIsNotSeenAgainAndComesBackWithTheScreen() {
        // Save to KJB's screen finishes by its sheet's onDismiss, and is drawn on for a while.
        show { LyrifySheet(onDismiss = {}) { Text("Save to KJB") } }
        compose.settle()
        // By its place: a sheet can't be asked for on a screen that isn't in front, so as the screen is back, before a frame.
        fun top() = compose.onNodeWithText("Save to KJB").getUnclippedBoundsInRoot().top
        val rest = top()
        compose.putSheetAway("scrim", "Save to KJB")
        val away = top()
        assertTrue("put away, from $rest to $away", away > rest)
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.sheetTimeToComeBack()
        compose.mainClock.autoAdvance = false
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals("still away on a screen being left", away.value, top().value, 1f)

        compose.mainClock.autoAdvance = true
        compose.settle()
        assertTrue("back with its screen", compose.sheetShows("Save to KJB"))
    }

    /** The app's library holds one song, and its playlists are put back after the test. */
    private fun usePhone() {
        val source = object : LibrarySource {
            override fun read() = SongsRead.Songs(listOf(BackupFixtures.lantern))
            override fun stamp(): String? = "1"
            override val changes = emptyFlow<Unit>()
        }
        val library = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        val playlists = LibraryGraph.playlists(compose.activity)
        val before = runBlocking { playlists.stored() } ?: PlaylistsState()
        putBack = {
            runBlocking { playlists.update { before } }
            LibraryGraph.putRepository(library)
        }
    }

    /** The playlists' store held by another write, so what writes there next is at work until the answer is called. */
    private fun holdPlaylists(): () -> Unit {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Asked for here: Robolectric refuses compose.activity on any other thread.
        val playlists = LibraryGraph.playlists(compose.activity)
        scope.launch {
            playlists.update {
                held.countDown()
                release.await(60, TimeUnit.SECONDS)
                it
            }
        }
        assertTrue("the store is held", held.await(30, TimeUnit.SECONDS))
        return release::countDown
    }

    /** What the document [name] holds, as the picker's answer reads it. */
    private fun document(name: String, bytes: ByteArray): Uri {
        val uri = "content://kjb.test/$name".toUri()
        shadowOf(compose.activity.contentResolver).registerInputStreamSupplier(uri) { bytes.inputStream() }
        return uri
    }

    /** Whether the sheet that says [text] still shows after each way to put it away. */
    private fun stays(text: String): Map<String, Boolean> = SHEET_WAYS.associateWith { way ->
        compose.putSheetAway(way, text)
        compose.sheetShows(text)
    }

    private val always = SHEET_WAYS.associateWith { true }

    private fun assertPutAway(way: String, text: String) {
        compose.putSheetAway(way, text)
        compose.onNodeWithText(text).assertDoesNotExist()
        assertFalse("its window is gone", ShadowDialog.getLatestDialog().isShowing)
    }

    @Test(timeout = 120_000)
    fun anImportAndItsUndoStayInSightWhileTheyWorkAndTheSummaryIsPutAway() {
        usePhone()
        val list = document("Tide.m3u", "#EXTM3U\n${BackupFixtures.lantern.path}\n".encodeToByteArray())
        show { rememberImportFromApp() }
        val found = text(R.string.import_found_file)
        val done = compose.activity.resources.getQuantityString(R.plurals.import_done, 1, "1")
        fun import() {
            scope.launch { ImportHandoff.shared.hand(listOf(list.toString())) }
            waitFor("the preview") { button(text(R.string.import_now)) }
            tap(text(R.string.import_now))
        }

        val imported = holdPlaylists()
        import()
        waitFor("the import works") { !button(text(R.string.import_now)) }
        assertEquals("the import", always, stays(found))
        imported()
        waitFor("the summary") { compose.sheetShows(done) }

        val undone = holdPlaylists()
        tap(text(R.string.import_undo))
        waitFor("the Undo works") { !button(text(R.string.import_undo)) }
        assertEquals("its Undo", always, stays(done))
        undone()
        waitFor("undone") { compose.onAllNodes(hasText(done)).fetchSemanticsNodes().isEmpty() }

        import()
        waitFor("the summary again") { compose.sheetShows(done) }
        assertPutAway("content", done)
    }

    /** The restore sheet, opened by the answer: on the backup of [snapshot], picked in the phone's own picker. */
    private fun restoreOf(snapshot: BackupSnapshot): () -> Unit {
        usePhone()
        val backup = document("phone.kjb", BackupFixtures.zip(snapshot))
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    dispatchResult(requestCode, backup)
                }
            }
        }
        lateinit var actions: BackupActions
        show { CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) { actions = rememberBackupActions {} } }
        return {
            compose.runOnIdle { actions.restore() }
            waitFor("the summary") { button(text(R.string.restore_button)) }
        }
    }

    @Test(timeout = 120_000)
    fun aRestoreStaysInSightWhileItWorksAndWhatItBroughtBackIsPutAway() {
        restoreOf(BackupSnapshot(playlists = BackupFixtures.playlists)).invoke()
        val restored = holdPlaylists()
        tap(text(R.string.restore_button))
        waitFor("the restore works") { !button(text(R.string.restore_button)) }
        assertEquals("the restore", always, stays(text(R.string.restore_cancel)))
        restored()
        waitFor("what came back") { compose.sheetShows(text(R.string.restore_done)) }
        assertPutAway("content", text(R.string.restore_done))
    }

    /** The backup here has no Covers & tags part: the line shows with every backup. */
    @Test(timeout = 120_000)
    fun theRestoreSheetSaysPastCampsAndUndoHistoryAreNotIncludedBeforeAndAfterARestore() {
        val left = "Past Camps and the Undo history from Covers & tags aren't included."
        restoreOf(BackupSnapshot(playlists = BackupFixtures.playlists)).invoke()
        compose.onNodeWithText(left).assertIsDisplayed()
        tap(text(R.string.restore_button))
        waitFor("what came back") { compose.sheetShows(text(R.string.restore_done)) }
        compose.onNodeWithText(left).assertIsDisplayed()
    }

    @Test(timeout = 120_000)
    fun aRestoreAWrongPassphraseStoppedIsPutAwayAgain() {
        // Named as locked, and nothing opens it.
        val open = restoreOf(BackupSnapshot(playlists = BackupFixtures.playlists, huddle = """{"format":2,"kdf":"none"}"""))
        for (way in SHEET_WAYS) {
            open()
            tap(text(R.string.restore_button))
            waitFor("the wrong passphrase, $way") { compose.onAllNodes(hasText(sharedWords("huddle_restore_wrong"))).fetchSemanticsNodes().isNotEmpty() }
            assertPutAway(way, text(R.string.restore_cancel))
        }
    }
}

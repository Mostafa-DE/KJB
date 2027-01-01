package app.lyrify.ui

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.SnapSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import app.lyrify.audio.OutputKey
import app.lyrify.books.Book
import app.lyrify.books.BookStore
import app.lyrify.books.ChapterReader
import app.lyrify.cast.Tv
import app.lyrify.cast.TvState
import app.lyrify.data.LedgerEntry
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampLog
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.NoSongFiles
import app.lyrify.library.Deleted
import app.lyrify.library.FavouritesPort
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.NoFavourites
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.search.NoLyricsSearch
import app.lyrify.library.search.RecentSearches
import app.lyrify.lyrics.LocalTrack
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.Undo
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.nav_downloads
import app.lyrify.stats.NoInteractions
import app.lyrify.stats.NoPlays
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.YearMonth
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChromeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    // Toasts: the newest replaces the one on screen

    @Test
    fun `a newer message replaces the one on screen at once, never waiting behind it`() = runTest {
        val toasts = ToastState()
        val first = async { toasts.show(Toast("Added to a made-up list", action = "Undo")) }
        runCurrent()
        assertEquals("Added to a made-up list", toasts.current?.toast?.text)
        val second = async { toasts.show(Toast("Shuffle on")) }
        runCurrent()
        assertEquals("Shuffle on", toasts.current?.toast?.text)
        // Its Undo went away untapped; its caller hears so at the message's own time (the tests below).
        assertFalse(first.await())
        toasts.current?.dismiss()
        runCurrent()
        assertNull(toasts.current)
        assertFalse(second.isActive)
    }

    @Test
    fun `a replaced message ends once, and its late timer or tap does not touch the newer one`() = runTest {
        val toasts = ToastState()
        var ended = 0
        var acted: Boolean? = null
        launch {
            acted = toasts.show(Toast("Removed from a made-up list", action = "Undo"))
            ended++
        }
        runCurrent()
        val replaced = toasts.current!!
        val newer = async { toasts.show(Toast("Lyrics saved")) }
        runCurrent()
        // The replaced pill's own timer, or a tap on its Undo while it fades, arrives late: nothing changes.
        replaced.dismiss(acted = true)
        replaced.dismiss()
        advanceUntilIdle()
        assertEquals(1, ended)
        assertEquals(false, acted)
        assertEquals("Lyrics saved", toasts.current?.toast?.text)
        assertTrue(newer.isActive)
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `three quick messages leave only the last on screen, each earlier caller ended once`() = runTest {
        val toasts = ToastState()
        val calls = (1..3).map { n -> async { toasts.show(Toast("Message $n")) } }
        runCurrent()
        assertEquals("Message 3", toasts.current?.toast?.text)
        // Without an action there is nothing to keep: the replaced callers are done at once.
        assertFalse(calls[0].isActive)
        assertFalse(calls[1].isActive)
        assertTrue(calls[2].isActive)
        toasts.current?.dismiss()
        runCurrent()
        assertNull(toasts.current)
    }

    // Toasts: one that holds its place, as an iPhone's refused Play

    private val refusal = Toast("Can't play now.", holds = true)

    @Test
    fun `a message that comes while one holds its place waits and is shown once that one has gone`() = runTest {
        for (tapped in listOf(false, true)) {
            val toasts = ToastState()
            val refused = async { toasts.show(refusal) }
            runCurrent()
            val next = async { toasts.show(Toast("Your Camp is on", action = "Undo")) }
            advanceTimeBy(60_000)
            assertEquals(refusal, toasts.current?.toast)
            assertTrue(refused.isActive && next.isActive)
            toasts.current?.dismiss()
            runCurrent()
            assertFalse(refused.await())
            assertEquals("Your Camp is on", toasts.current?.toast?.text)
            toasts.current?.dismiss(acted = tapped)
            assertEquals(tapped, next.await())
            assertNull(toasts.current)
        }
    }

    @Test
    fun `of the messages that wait the newest is shown and the others' callers go as if replaced on screen`() = runTest {
        val toasts = ToastState()
        launch { toasts.show(refusal) }
        runCurrent()
        val plain = async { toasts.show("Shuffle on") }
        runCurrent()
        val undo = async { toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        assertFalse(plain.isActive)
        advanceTimeBy(10_000)
        val newest = async { toasts.show("Lyrics saved") }
        runCurrent()
        // Never on screen: what its Undo needs stays a message's whole time from here.
        advanceTimeBy(5_999)
        assertTrue(undo.isActive)
        advanceTimeBy(2)
        assertFalse(undo.isActive)
        assertFalse(undo.await())
        toasts.current?.dismiss()
        runCurrent()
        assertEquals("Lyrics saved", toasts.current?.toast?.text)
        toasts.current?.dismiss()
        assertFalse(newest.await())
    }

    @Test
    fun `a waited message's Undo has its whole time from when it is shown`() = runTest {
        val toasts = ToastState()
        launch { toasts.show(refusal) }
        runCurrent()
        val undo = async { toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        advanceTimeBy(6_000)
        toasts.current?.dismiss()
        advanceTimeBy(1_000)
        val newer = async { toasts.show("Shuffle on") }
        advanceTimeBy(4_900)
        assertTrue(undo.isActive)
        advanceTimeBy(200)
        assertFalse(undo.isActive)
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `a second refusal takes the first one's place and what waits still waits`() = runTest {
        val toasts = ToastState()
        val first = async { toasts.show(refusal) }
        runCurrent()
        val waits = async { toasts.show("Your last queue is in Recent") }
        runCurrent()
        val second = async { toasts.show(refusal) }
        runCurrent()
        assertFalse(first.isActive)
        assertEquals(refusal, toasts.current?.toast)
        toasts.current?.dismiss()
        runCurrent()
        assertFalse(second.isActive)
        assertEquals("Your last queue is in Recent", toasts.current?.toast?.text)
        toasts.current?.dismiss()
        assertFalse(waits.await())
    }

    @Test
    fun `a message already up gives way to one that holds its place and comes back once with its action`() = runTest {
        for (tapped in listOf(false, true)) {
            val toasts = ToastState()
            val up = async { toasts.show(Toast("Your Camp is on", action = "Undo")) }
            runCurrent()
            launch { toasts.show(refusal) }
            advanceTimeBy(60_000)
            assertEquals(refusal, toasts.current?.toast)
            assertTrue(up.isActive)
            toasts.current?.dismiss()
            runCurrent()
            assertEquals("Your Camp is on", toasts.current?.toast?.text)
            toasts.current?.dismiss(acted = tapped)
            assertEquals(tapped, up.await())
            assertNull(toasts.current)
        }
    }

    @Test
    fun `a message put behind one that holds its place makes way for a newer one`() = runTest {
        val toasts = ToastState()
        val up = async { toasts.show("Your last queue is in Recent") }
        runCurrent()
        launch { toasts.show(refusal) }
        runCurrent()
        assertTrue(up.isActive)
        val newer = async { toasts.show("Your Camp is on") }
        runCurrent()
        assertFalse(up.isActive)
        assertEquals(refusal, toasts.current?.toast)
        toasts.current?.dismiss()
        runCurrent()
        assertEquals("Your Camp is on", toasts.current?.toast?.text)
        toasts.current?.dismiss()
        assertFalse(newer.await())
        assertNull(toasts.current)
    }

    @Test
    fun `a waiting message whose caller went away is never shown and the screen's end lets one go`() = runTest {
        val toasts = ToastState()
        launch { toasts.show(refusal) }
        runCurrent()
        val gone = async { toasts.show("Tone deleted") }
        runCurrent()
        gone.cancel()
        runCurrent()
        toasts.current?.dismiss()
        runCurrent()
        assertNull(toasts.current)

        launch { toasts.show(refusal) }
        runCurrent()
        val waits = async { toasts.show(Toast("Saved", action = "Undo")) }
        runCurrent()
        toasts.end()
        assertEquals(false, withTimeoutOrNull(1_000) { waits.await() })
        assertNull(toasts.current)
    }

    /** On the main thread a caller goes on within the call that ends its message, so before [ToastState.end] has let the next go. */
    @Test
    fun `the screen's end lets the message on it and the waiting one go where callers go on at once`() {
        val toasts = ToastState()
        val callers = CoroutineScope(Dispatchers.Unconfined)
        val refused = callers.async { toasts.show(refusal) }
        val waits = callers.async { toasts.show("Your Camp is on") }
        assertEquals(refusal, toasts.current?.toast)

        toasts.end()

        assertFalse(refused.isActive)
        assertFalse(waits.isActive)
        assertNull(toasts.current)
    }

    /** What a [ToastSlot] shows of [toasts], its clock moved by the test alone; the scope for their callers. */
    private fun slot(toasts: ToastState): CoroutineScope {
        lateinit var callers: CoroutineScope
        compose.mainClock.autoAdvance = false
        compose.setContent {
            callers = rememberCoroutineScope()
            LyrifyTheme { Box { ToastSlot(state = toasts) } }
        }
        compose.waitForIdle()
        return callers
    }

    @Test
    fun `a message whose time ends as it fades behind a refusal comes back for its whole time, as one put behind sooner`() {
        val toasts = ToastState()
        val callers = slot(toasts)
        for (shownFor in listOf(2_000L, 2_950L)) {
            val hint = callers.async { toasts.show("Your last queue is in Recent") }
            compose.mainClock.advanceTimeBy(shownFor)
            callers.launch { toasts.show(refusal) }
            compose.mainClock.advanceTimeBy(500)
            assertEquals(refusal, toasts.current?.toast)
            compose.mainClock.advanceTimeBy(3_000)
            assertEquals("back after $shownFor ms", "Your last queue is in Recent", toasts.current?.toast?.text)
            compose.onNodeWithText("Your last queue is in Recent").assertExists()
            compose.mainClock.advanceTimeBy(2_400)
            assertTrue("its whole time after $shownFor ms", hint.isActive)
            compose.mainClock.advanceTimeBy(600)
            assertFalse("once after $shownFor ms", hint.isActive)
            assertNull(toasts.current)
        }
    }

    @Test
    fun `a message whose refusal goes while it still fades has its whole time again and then goes`() {
        val toasts = ToastState()
        val callers = slot(toasts)
        val hint = callers.async { toasts.show("Your last queue is in Recent") }
        compose.mainClock.advanceTimeBy(2_950)
        callers.launch { toasts.show(refusal) }
        // Past the hint's first time, within its fade.
        compose.mainClock.advanceTimeBy(112)
        assertEquals(refusal, toasts.current?.toast)
        toasts.current?.dismiss()
        compose.mainClock.advanceTimeBy(2_800)
        assertTrue(hint.isActive)
        compose.mainClock.advanceTimeBy(500)
        assertFalse(hint.isActive)
        assertNull(toasts.current)
    }

    @Test
    fun `a message sent away as it fades behind a refusal still comes back, and its action tapped there acts`() {
        val toasts = ToastState()
        val callers = slot(toasts)
        for (action in listOf(SemanticsActions.Dismiss, SemanticsActions.OnClick)) {
            val up = callers.async { toasts.show(Toast("Song moved to trash", action = "Undo")) }
            compose.mainClock.advanceTimeBy(1_000)
            callers.launch { toasts.show(refusal) }
            compose.mainClock.advanceTimeBy(48)
            assertEquals(refusal, toasts.current?.toast)
            compose.onNodeWithText(if (action == SemanticsActions.OnClick) "Undo" else "Song moved to trash").performSemanticsAction(action)
            compose.mainClock.advanceTimeBy(3_500)
            if (action == SemanticsActions.OnClick) {
                assertTrue(up.getCompleted())
            } else {
                assertEquals("Song moved to trash", toasts.current?.toast?.text)
                toasts.current?.dismiss()
                compose.mainClock.advanceTimeBy(500)
                assertFalse(up.getCompleted())
            }
            assertNull(toasts.current)
        }
    }

    @Test
    fun `a message swiped away as it fades behind a refusal comes back too`() {
        val toasts = ToastState()
        val callers = slot(toasts)
        fun swiped(): Deferred<Boolean> {
            val hint = callers.async { toasts.show("Your last queue is in Recent") }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithText("Your last queue is in Recent").performTouchInput { swipeRight() }
            return hint
        }
        // With no refusal: how long it slides once the finger is up, till it is gone.
        val alone = swiped()
        var slides = 0L
        while (alone.isActive && slides < 1_000) {
            compose.mainClock.advanceTimeByFrame()
            slides += 16
        }
        assertTrue("it slides $slides ms", slides in 64..<1_000)
        assertNull(toasts.current)
        compose.mainClock.advanceTimeBy(500)

        swiped()
        compose.mainClock.advanceTimeBy(slides - 48)
        assertEquals("Your last queue is in Recent", toasts.current?.toast?.text)
        callers.launch { toasts.show(refusal) }
        // Its slide ends within its fade.
        compose.mainClock.advanceTimeBy(500)
        assertEquals(refusal, toasts.current?.toast)
        compose.mainClock.advanceTimeBy(3_000)
        assertEquals("Your last queue is in Recent", toasts.current?.toast?.text)
    }

    // Toasts: a compact pill just above the Now bar or the dock (phone test 2026-11-11)

    @Test
    fun `a message is a one-line pill 40 dp high, centred, floating 10 dp above the bar and never over it`() {
        assertEquals(40f, TOAST_HEIGHT.value, 0f)
        assertEquals(10f, TOAST_GAP.value, 0f)
        // Up from its slot (the top of the Now bar, or of the dock when nothing plays): centred, its bottom edge the gap above.
        assertEquals(IntOffset(300, -(120 + 30)), toastPlace(ToastFloat.UP, slotWidth = 1000, size = IntSize(400, 120), gap = 30))
        // Down from its slot (under the player's top bar): centred, its top edge the gap below.
        assertEquals(IntOffset(300, 30), toastPlace(ToastFloat.DOWN, slotWidth = 1000, size = IntSize(400, 120), gap = 30))
        // As wide as its slot at most, never off its start.
        assertEquals(0, toastPlace(ToastFloat.UP, slotWidth = 1000, size = IntSize(1000, 120), gap = 30).x)
    }

    // Toasts: what an Undo needs is never let go sooner than its message's own time

    @Test
    fun `a replaced Undo message lets go of what its Undo needs no sooner than its own time`() = runTest {
        val toasts = ToastState()
        var letGo = false
        var undone = false
        // As the sync editor's Save: Undo tapped, it is undone; else its backup is deleted.
        launch {
            val acted = toasts.show(Toast("Synced lyrics saved", action = "Undo"))
            undone = acted
            letGo = !acted
        }
        runCurrent()
        val newer = async { toasts.show(Toast("Shuffle on")) }
        runCurrent()
        // Its Undo went away at once, as Snackbar's does; the backup stays until its 6 s are up.
        assertEquals("Shuffle on", toasts.current?.toast?.text)
        advanceTimeBy(5_999)
        assertFalse(letGo)
        advanceTimeBy(2)
        assertTrue(letGo)
        assertFalse(undone)
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `an Undo tapped still undoes at once, and one whose time ran out or was swiped away still lets go at once`() = runTest {
        val toasts = ToastState()
        val tapped = async { toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        toasts.current?.dismiss(acted = true)
        runCurrent()
        assertFalse(tapped.isActive)
        assertTrue(tapped.await())
        val gone = async { toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        toasts.current?.dismiss()
        runCurrent()
        assertFalse(gone.isActive)
        assertFalse(gone.await())
    }

    @Test
    fun `with a longer accessibility timeout a replaced Undo message keeps what its Undo needs that long`() = runTest {
        val toasts = ToastState(phone { own, controls -> if (controls) 30_000L else own })
        var letGo = false
        launch { letGo = !toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        // The pill on screen waits the same time.
        assertEquals(30_000L, toasts.current?.millis)
        val newer = async { toasts.show(Toast("Shuffle on")) }
        runCurrent()
        assertEquals(3_000L, toasts.current?.millis)
        advanceTimeBy(29_999)
        assertFalse(letGo)
        advanceTimeBy(2)
        assertTrue(letGo)
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `a message replaced after its own time was up ends for its caller at once`() = runTest {
        val toasts = ToastState()
        val held = async { toasts.show(Toast("Synced lyrics saved", action = "Undo")) }
        runCurrent()
        // Held under a finger past its 6 s, then replaced.
        advanceTimeBy(7_000)
        val newer = async { toasts.show("Shuffle on") }
        runCurrent()
        assertFalse(held.isActive)
        assertFalse(held.await())
        toasts.current?.dismiss()
        assertFalse(newer.await())
    }

    @Test
    fun `the caller hears whether the message's action was tapped`() = runTest {
        val toasts = ToastState()
        val acted = async { toasts.show(Toast("Song moved to trash", action = "Undo")) }
        runCurrent()
        toasts.current?.dismiss(acted = true)
        assertTrue(acted.await())
        val timedOut = async { toasts.show("Tone deleted") }
        runCurrent()
        toasts.current?.dismiss()
        assertFalse(timedOut.await())
    }

    @Test
    fun `a message whose caller went away leaves the screen`() = runTest {
        val toasts = ToastState()
        val shown = async { toasts.show("Tone deleted") }
        runCurrent()
        shown.cancel()
        runCurrent()
        assertNull(toasts.current)
    }

    @Test
    fun `the newest slot on screen shows the message, and the one under it takes over when it leaves`() {
        val toasts = ToastState()
        val shell = mutableStateOf(LayerPlace.TOP)
        val recap = mutableStateOf(LayerPlace.TOP)
        toasts.register(shell)
        assertTrue(toasts.showsIn(shell))
        toasts.register(recap)
        assertFalse(toasts.showsIn(shell))
        assertTrue(toasts.showsIn(recap))
        // The player under it, brought back by Android, comes last.
        val player = mutableStateOf(LayerPlace.COVERED)
        toasts.register(player)
        assertEquals("a view covers the newest", listOf(false, true, false), listOf(shell, recap, player).map(toasts::showsIn))
        val sheet = mutableStateOf(LayerPlace.WINDOW)
        toasts.register(sheet)
        assertTrue(toasts.showsIn(sheet))
        val view = mutableStateOf(LayerPlace.TOP)
        toasts.register(view)
        assertEquals("a view opens under the sheet", listOf(false, false, false, true, false), listOf(shell, recap, player, sheet, view).map(toasts::showsIn))
        toasts.unregister(view)
        toasts.unregister(sheet)
        assertTrue(toasts.showsIn(recap))
        toasts.unregister(recap)
        player.value = LayerPlace.TOP
        assertTrue("the view over the player closed", toasts.showsIn(player))
        toasts.unregister(player)
        assertTrue(toasts.showsIn(shell))
        toasts.unregister(shell)
        assertFalse(toasts.showsIn(shell))
    }

    /** Council u7 r2 (Grok P3): a turn of the phone left a message's caller waiting for ever on a state no screen had. */
    @Test
    fun `a ToastState that ended lets its message's caller go, and drops any message shown after`() = runTest {
        val toasts = ToastState()
        val shown = async { toasts.show(Toast("Saved", action = "Undo")) }
        runCurrent()

        toasts.end()

        assertFalse(shown.await())
        assertTrue(toasts.ended)
        assertEquals(false, withTimeoutOrNull(1_000) { toasts.show(Toast("Lyrics saved")) })
        assertNull(toasts.current)
    }

    @Test
    fun `say shows a shared string's words as a plain message`() = runTest {
        val toasts = ToastState()
        val said = async { toasts.say(Res.string.nav_downloads) }
        // The words are read off the main thread, so wait for them in real time.
        val shown = withContext(Dispatchers.Default) { withTimeoutOrNull(5_000) { while (toasts.current == null) delay(10); toasts.current?.toast } }
        assertEquals(Toast("Downloads"), shown)
        toasts.current?.dismiss()
        assertFalse(said.await())
    }

    /** The lock screen and an editor not yet on screen (EditTagsScreen) hold Detached: no slot ends a message there. */
    @Test
    fun `Detached drops a message at once instead of waiting for ever`() = runTest {
        val shown = async { ToastState.Detached.show(Toast("Tone deleted", action = "Undo")) }
        runCurrent()
        assertEquals(false, shown.await())
        assertEquals(0L, testScheduler.currentTime)
        assertNull(ToastState.Detached.current)
    }

    @Test
    fun `a screen with no ToastState above it fails loud in any build`() {
        assertThrows(IllegalStateException::class.java) { compose.setContent { LocalToasts.current } }
    }

    @Test
    fun `a message stays 3 seconds, 6 with an action or two lines`() {
        assertEquals(3_000L, toastMillis(Toast("Tone deleted"), a11y = null))
        assertEquals(6_000L, toastMillis(Toast("Tone deleted", action = "Undo"), a11y = null))
        assertEquals(6_000L, toastMillis(Toast("Couldn't open your Clock app. Open it from your home screen."), a11y = null))
    }

    @Test
    fun `the phone's accessibility timeout stretches a message, an action asked as controls, and never shortens it`() {
        val asked = mutableListOf<Boolean>()
        // As Android's: one time for controls, another for text alone.
        val slow = phone { own, controls ->
            asked += controls
            if (controls) 30_000L else maxOf(own, 10_000L)
        }
        assertEquals(30_000L, toastMillis(Toast("Song moved to trash", action = "Undo"), slow))
        assertEquals(10_000L, toastMillis(Toast("Tone deleted"), slow))
        assertEquals(listOf(true, false), asked)
        // A phone that answers less than the message's own time never cuts it short.
        val hasty = phone { _, _ -> 1_000L }
        assertEquals(6_000L, toastMillis(Toast("Song moved to trash", action = "Undo"), hasty))
        assertEquals(3_000L, toastMillis(Toast("Tone deleted"), hasty))
    }

    @Test
    fun `a new tab slides in from the side of the tab tapped`() {
        assertEquals(1, tabSlide(DockTab.LIBRARY, DockTab.SEARCH))
        assertEquals(-1, tabSlide(DockTab.TOOLS, DockTab.LIBRARY))
        assertEquals(0, tabSlide(DockTab.SEARCH, DockTab.SEARCH))
        // Playlists sits between Library and Search.
        assertEquals(1, tabSlide(DockTab.LIBRARY, DockTab.PLAYLISTS))
        assertEquals(-1, tabSlide(DockTab.SEARCH, DockTab.PLAYLISTS))
        assertEquals(1, tabSlide(DockTab.PLAYLISTS, DockTab.TOOLS))
    }

    @Test
    fun `on the user's own bar a new tab slides in from its side there, and one off the bar from the end`() {
        val bar = listOf(DockTab.FAVOURITES, DockTab.LIBRARY, DockTab.TOOLS)
        assertEquals(-1, tabSlide(DockTab.LIBRARY, DockTab.FAVOURITES, bar))
        assertEquals(1, tabSlide(DockTab.FAVOURITES, DockTab.TOOLS, bar))
        // Search, off this bar (Library's top bar opens it): from the end, and back from it from the start.
        assertEquals(1, tabSlide(DockTab.TOOLS, DockTab.SEARCH, bar))
        assertEquals(-1, tabSlide(DockTab.SEARCH, DockTab.TOOLS, bar))
    }

    // Dialogs

    @Test
    fun `a dialog's buttons read Cancel first, then the confirm, stacked or side by side`() {
        assertEquals(listOf(DialogButton.DISMISS, DialogButton.CONFIRM), DIALOG_BUTTONS)
    }

    // Covers

    @Test
    fun `a song's cover is drawn by the app's covers at its version in this process`() {
        val old = appCovers
        val covers = FakeCovers()
        appCovers = covers
        try {
            compose.setContent { SongCover(SongArt("/music/Wren.mp3", 7), at = CoverAt.PLAYER) }
            compose.waitForIdle()
            assertEquals("a song's cover is drawn by the app's covers at its version in this process", SongArt("/music/Wren.mp3", 7, 2) to CoverAt.PLAYER, covers.drawn.lastOrNull())
            covers.versions.value = mapOf("/music/Wren.mp3" to 3, "/music/Auk.mp3" to 4)
            compose.waitForIdle()
            assertEquals("a song's cover is drawn by the app's covers at its version in this process", SongArt("/music/Wren.mp3", 7, 3) to CoverAt.PLAYER, covers.drawn.lastOrNull())
        } finally {
            appCovers = old
        }
    }

    @Test
    fun `a collection's head glows with the backdrop's small cover, at its version in this process`() {
        val old = appCovers
        val covers = FakeCovers()
        appCovers = covers
        try {
            compose.setContent { Hero("Night Ferry", "2 songs", art = {}, glow = SongArt("/music/Wren.mp3", 7)) }
            compose.waitForIdle()
            assertEquals("a collection's head glows with the backdrop's small cover, at its version in this process", SongArt("/music/Wren.mp3", 7, 2) to CoverAt.BACKDROP, covers.drawn.lastOrNull())
            covers.versions.value = mapOf("/music/Wren.mp3" to 3, "/music/Auk.mp3" to 4)
            compose.waitForIdle()
            assertEquals("a collection's head glows with the backdrop's small cover, at its version in this process", SongArt("/music/Wren.mp3", 7, 3) to CoverAt.BACKDROP, covers.drawn.lastOrNull())
        } finally {
            appCovers = old
        }
    }

    @Test
    fun `a friend's song glows behind their card from the app's covers, asked as the backdrop at its version`() {
        val old = appCovers
        val covers = FakeCovers()
        appCovers = covers
        val song = Song(SongRef("/music/Wren.mp3", 7), "Paper Lantern", "Kit Calloway", "Harbour Glass", null, 200_000, null, null, null, null, "Music/", 7, 7, 4_000_000, "audio/mpeg")
        try {
            compose.setContent { Box { FriendGlow(song, Color(0xFF884422), 22.dp) } }
            compose.waitForIdle()
            assertEquals(SongArt("/music/Wren.mp3", null, 2) to CoverAt.BACKDROP, covers.drawn.lastOrNull())
        } finally {
            appCovers = old
        }
    }

    @Test
    @Config(sdk = [30])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `on Android 11, which has no blur, a collection's head stands on the page alone and a friend's card on their colour`() {
        val old = appCovers
        val covers = FakeCovers()
        appCovers = covers
        val song = Song(SongRef("/music/Wren.mp3", 7), "Paper Lantern", "Kit Calloway", "Harbour Glass", null, 200_000, null, null, null, null, "Music/", 7, 7, 4_000_000, "audio/mpeg")
        try {
            var friend by mutableStateOf(false)
            compose.setContent { if (friend) Box(Modifier.size(80.dp).testTag("card")) { FriendGlow(song, Color(0xFF884422), 22.dp) } else Box(Modifier.background(Color(0xFF204060)).testTag("page")) { Hero("Night Ferry", "2 songs", art = {}, glow = SongArt("/music/Wren.mp3", 7)) } }
            compose.waitForIdle()
            assertEquals("a collection's head", emptyList<Any>(), covers.drawn)
            compose.onNodeWithText("Night Ferry").assertIsDisplayed()
            // Down the head's side, clear of its words.
            val page = compose.onNodeWithTag("page").captureToImage().toPixelMap()
            assertEquals("the page behind the head", setOf(Color(0xFF204060)), (0 until page.height).map { page[1, it] }.toSet())
            friend = true
            compose.waitForIdle()
            assertEquals("a friend's card", emptyList<Any>(), covers.drawn)
            val middle = compose.onNodeWithTag("card").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }
            val theirs = lerp(Color(0xFF884422), BrandLilac, 0.25f)
            assertTrue("$middle for $theirs", listOf(middle.red - theirs.red, middle.green - theirs.green, middle.blue - theirs.blue).all { abs(it) < 0.05f })
        } finally {
            appCovers = old
        }
    }

    @Test
    fun `no cover asks nothing of the app's covers`() {
        val old = appCovers
        val covers = FakeCovers()
        appCovers = covers
        try {
            compose.setContent { SongCover(null) }
            compose.waitForIdle()
            assertEquals("no cover asks nothing of the app's covers", emptyList<Pair<Any, CoverAt>>(), covers.drawn)
        } finally {
            appCovers = old
        }
    }

    @Test
    fun `covers read before the app sets them fail loudly`() {
        val old = appCovers
        appCovers = null
        try {
            val failed = assertThrows(IllegalStateException::class.java) { coverPort }
            assertTrue(failed.message.orEmpty(), failed.message.orEmpty().contains("coverPort"))
        } finally {
            appCovers = old
        }
    }

    @Test
    fun `covers are set once, again to the same port, never to another`() {
        val old = appCovers
        appCovers = null
        try {
            val covers = FakeCovers()
            coverPort = covers
            coverPort = covers
            assertSame(covers, coverPort)
            assertThrows(IllegalStateException::class.java) { coverPort = FakeCovers() }
            assertSame(covers, coverPort)
        } finally {
            appCovers = old
        }
    }

    @Test
    fun `the iPhone sets its covers in MainViewController before its first composition`() {
        // Read from the source: an iPhone test cannot make a controller (its Info.plist check aborts the test run).
        val start = File("src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt").readText().substringAfter("fun MainViewController(): UIViewController {")
        assertTrue(start, start.indexOf("coverPort = IosCovers") in 0..<start.indexOf("kjbViewController {"))
    }

    // The app's graph

    @Test
    fun `a screen given no graph before the app sets one fails loudly`() {
        val old = appGraph
        appGraph = null
        try {
            val failed = assertThrows(IllegalStateException::class.java) {
                compose.setContent { LocalUiGraph.current }
                compose.waitForIdle()
            }
            assertTrue(failed.message.orEmpty(), failed.message.orEmpty().contains("set uiGraph at app start"))
        } finally {
            appGraph = old
        }
    }

    @Test
    fun `the iPhone sets its graph in MainViewController before its first composition, and provides none`() {
        val start = File("src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt").readText().substringAfter("fun MainViewController(): UIViewController {")
        assertTrue(start, start.indexOf("uiGraph = IosUiGraph") in 0..<start.indexOf("kjbViewController {"))
        assertFalse(start, "LocalUiGraph provides" in start)
    }

    @Test
    fun `the iPhone's Settings ask whether notifications were refused, and Turn on opens KJB's notifications in the phone's settings`() {
        // iOS's own answer and the way out of KJB end a test binary, so this wiring is read here.
        val ui = File("src/iosMain/kotlin/app/lyrify/ui")
        assertTrue("is Page.Settings -> { { IosSettingsScreen(it, page.section) } }" in File(ui, "MainViewController.kt").readText())
        val settings = File(ui, "IosTools.kt").readText().substringAfter("internal fun IosSettingsScreen(").substringBefore("\n}\n")
        assertTrue(settings, "onTurnOn: () -> Unit = ::openNoticeSettings)" in settings)
        assertTrue(settings, "graph.noticesRefused()" in settings && "noticesUndecided" !in settings)
        val graph = File(ui, "UiGraph.ios.kt").readText()
        assertTrue("override suspend fun noticesRefused(): Boolean = refused(noticesStatus())" in graph)
        assertTrue("noticesStatus(): UNAuthorizationStatus? = suspendCancellableCoroutine {" in graph)
        val opens = File(ui, "AddMusic.ios.kt").readText().substringAfter("internal fun openNoticeSettings() {").substringBefore("\n}\n")
        assertTrue(opens, "UIApplicationOpenNotificationSettingsURLString" in opens && "{ opened -> if (!opened) openSettings() }" in opens)
    }

    @Test
    fun `the iPhone's photo picker tells the sheet it reads a photo, through the reads PhotosIosTest tests`() {
        // A test binary has no window to open the picker over, so its one line of wiring is read here.
        val picker = File("src/iosMain/kotlin/app/lyrify/ui/Photos.ios.kt").readText().substringAfter("internal actual fun rememberPhotoPicker(").substringBefore("\n}\n")
        assertTrue(picker, "val read = rememberPhotoReads(px, onReading, onPicked)" in picker && "PhotoPick(read)" in picker)
        val sheet = File("src/commonMain/kotlin/app/lyrify/ui/HuddleProfile.kt").readText()
        assertTrue("{ px, onReading, onPicked -> rememberPhotoPicker(px, onReading, onPicked) }" in sheet)
    }

    @Test
    fun `a graph provided above a screen overrides the app's, and the shared helpers read its settings`() {
        val graph = FakeGraph()
        var read: UiGraph? = null
        var store: SettingsStore? = null
        var settings: Settings? = null
        compose.setContent {
            CompositionLocalProvider(LocalUiGraph provides graph) {
                read = LocalUiGraph.current
                store = rememberSettingsStore()
                settings = rememberSettings()
            }
        }
        compose.waitForIdle()
        assertSame(graph, read)
        assertSame(graph.settings, store)
        assertEquals(graph.now.value, settings)
    }

    @Test
    fun `a settings change is stored in the graph's settings, and one that could not be says so`() {
        listOf(true, false).forEach { stores ->
            val graph = FakeGraph(stores)
            val toasts = ToastState()
            var change: (((Settings) -> Settings) -> Unit)? = null
            compose.runOnUiThread { compose.activity.setContent { CompositionLocalProvider(LocalUiGraph provides graph, LocalToasts provides toasts) { change = rememberSettingsChange() } } }
            compose.runOnIdle { change?.invoke { it.copy(nav = it.nav.copy(setupDone = false)) } }
            runCatching { compose.waitUntil { if (stores) !graph.now.value.nav.setupDone else toasts.current != null } }
            assertEquals("$stores", if (stores) null else Toast("Couldn't save that setting. Try again."), toasts.current?.toast)
            assertEquals("$stores", !stores, graph.now.value.nav.setupDone)
        }
    }

    @Test
    fun `a song's heart makes it a favourite and says so with Undo, and says when that could not be stored`() {
        listOf(true, false).forEach { stores ->
            val graph = FakeGraph(stores)
            val toasts = ToastState()
            var heart: Pair<Boolean, () -> Unit>? = null
            compose.runOnUiThread { compose.activity.setContent { CompositionLocalProvider(LocalUiGraph provides graph, LocalToasts provides toasts) { heart = rememberHeart(SongRef("/music/Kit.mp3")) } } }
            compose.runOnIdle { heart?.second?.invoke() }
            runCatching { compose.waitUntil { toasts.current != null } }
            val said = if (stores) Toast("Added to Favourites", glyph(Glyph.FAVORITE), action = "Undo") else Toast("Favourites could not be saved.", glyph(Glyph.SYNC_PROBLEM), Tone.ERROR)
            assertEquals("$stores", said, toasts.current?.toast)
            assertEquals("$stores", if (stores) listOf(SongRef("/music/Kit.mp3")) else emptyList(), graph.hearts.value)
            runCatching { compose.waitUntil { heart?.first == stores } }
            assertEquals("$stores", stores, heart?.first)
        }
    }

    @Test
    fun `a heart that shows off after a failed read offers no Undo on a song that is a favourite already`() {
        val kit = SongRef("/music/Kit.mp3")
        listOf(true, false).forEach { readAtTheTap ->
            val kept = FakeGraph(readable = readAtTheTap).also { it.hearts.value = listOf(kit) }
            var reads = 0
            val graph = object : UiGraph by kept {
                override val favourites = object : FavouritesPort by kept.favourites {
                    // The player's own read failed and waits for its next try.
                    override val songs: Flow<List<SongRef>> = flow { if (reads++ == 0 || !readAtTheTap) emit(emptyList()).also { awaitCancellation() } else emitAll(kept.hearts) }
                }
            }
            val toasts = ToastState()
            var heart: Pair<Boolean, () -> Unit>? = null
            compose.runOnUiThread { compose.activity.setContent { CompositionLocalProvider(LocalUiGraph provides graph, LocalToasts provides toasts) { heart = rememberHeart(kit) } } }
            compose.runOnIdle {
                assertEquals("$readAtTheTap", false, heart?.first)
                heart?.second?.invoke()
            }
            compose.waitUntil("the heart is said", 5_000) { toasts.current != null }
            assertEquals("$readAtTheTap", Toast("Added to Favourites", glyph(Glyph.FAVORITE)), toasts.current?.toast)
            assertTrue("$readAtTheTap", kit in kept.hearts.value)
        }
    }

    @Test
    fun `Undo turns a song's heart back, one taken off also when nothing could be read right before`() {
        val kit = SongRef("/music/Kit.mp3")
        listOf(false to true, true to true, true to false).forEach { (was, readable) ->
            val case = "a favourite $was, read $readable"
            val graph = FakeGraph(readable = readable).also { if (was) it.hearts.value = listOf(kit) }
            val toasts = ToastState()
            var heart: Pair<Boolean, () -> Unit>? = null
            compose.runOnUiThread { compose.activity.setContent { CompositionLocalProvider(LocalUiGraph provides graph, LocalToasts provides toasts) { heart = rememberHeart(kit) } } }
            compose.waitUntil(case, 5_000) { heart?.first == was }
            compose.runOnIdle { heart?.second?.invoke() }
            compose.waitUntil(case, 5_000) { toasts.current != null }
            assertEquals(case, Toast(if (was) "Removed from Favourites" else "Added to Favourites", glyph(Glyph.FAVORITE), action = "Undo"), toasts.current?.toast)
            assertEquals(case, !was, kit in graph.hearts.value)
            compose.runOnIdle { toasts.current?.dismiss(acted = true) }
            compose.waitUntil(case, 5_000) { toasts.current == null && (kit in graph.hearts.value) == was }
        }
    }

    @Test
    fun `a selection's bar says how many are selected and what a Camp takes, and All selects all`() {
        var all = 0
        compose.runOnUiThread {
            compose.activity.setContent {
                CompositionLocalProvider(LocalUiGraph provides FakeGraph()) {
                    LyrifyTheme { SelectionTopBar(12, all = false, under = false, backdrop = null, cap = 10, onLeave = {}) { all++ } }
                }
            }
        }
        compose.onNodeWithText("12 selected").assertExists()
        compose.onNodeWithText("Camp takes 10").assertExists()
        compose.onNodeWithText("All").performClick()
        compose.runOnIdle { assertEquals(1, all) }
    }

    /** The header's chip named [name] on screen, not the copies measured only for their width, never placed. */
    private fun chip(name: String) = compose.onAllNodes(hasContentDescription(name) and SemanticsMatcher("placed") { it.layoutInfo.isPlaced })

    @Test
    fun `a main page's header ends with Insights and Huddle, each opening its page and Back coming back, only where the phone has it`() {
        val chips = listOf("Insights" to Page.Listening, "Huddle" to Page.Huddle())
        for ((insights, huddle) in listOf(true to true, true to false, false to true, false to false)) {
            for ((name, page) in chips) {
                // From Search both open on another tab, so only the origin they keep brings Back here.
                val nav = Navigator(NavState.start(DockTab.SEARCH))
                compose.runOnUiThread {
                    compose.activity.setContent {
                        CompositionLocalProvider(LocalUiGraph provides FakeGraph(huddle = huddle, insights = insights), LocalNavigator provides nav) {
                            LyrifyTheme { MainTopBar(DockTab.SEARCH, under = false, backdrop = null) }
                        }
                    }
                }
                val has = if (name == "Insights") insights else huddle
                assertEquals("$name, insights $insights, huddle $huddle", if (has) 1 else 0, chip(name).fetchSemanticsNodes().size)
                if (has) {
                    val before = nav.state
                    chip(name).onFirst().performClick()
                    compose.runOnIdle {
                        assertEquals(listOf(page), nav.state.pages)
                        assertEquals(before, nav.state.back())
                    }
                }
            }
        }
    }

    /** A header to show: the screen's [width], the root [tab], its font and direction. */
    private data class Header(val width: Dp, val tab: DockTab, val fontScale: Float = 1f, val rtl: Boolean = false)

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun `on every width and font, both ways round, the header gives way in order and never cuts the title while Insights shows`() {
        // Wider than a pill with its glyph alone (the chip's 48 dp tap) and narrower than any with a word.
        val word = 56
        val graph = FakeGraph(huddle = true, insights = true)
        val nav = Navigator(NavState.start(DockTab.LIBRARY))
        var shown by mutableStateOf(Header(412.dp, DockTab.LIBRARY))
        var px = 1f
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val scale = constraints.maxWidth / shown.width.value
                SideEffect { px = scale }
                CompositionLocalProvider(
                    LocalDensity provides Density(scale, shown.fontScale),
                    LocalLayoutDirection provides if (shown.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                    LocalUiGraph provides graph,
                    LocalNavigator provides nav,
                ) {
                    LyrifyTheme {
                        key(shown) {
                            Box(Modifier.fillMaxWidth().testTag("header")) {
                                MainTopBar(shown.tab, under = false, backdrop = null, actions = {
                                    if (shown.tab == DockTab.FAVOURITES || shown.tab == DockTab.HUDDLE) ChromeIconButton(glyph(Glyph.MORE_HORIZ), "Page button", {})
                                })
                            }
                        }
                    }
                }
            }
        }
        fun placed(node: SemanticsNode) = Rect(node.positionInRoot, node.size.toSize())
        fun chipAt(name: String) = chip(name).fetchSemanticsNodes().singleOrNull()?.let(::placed)
        compose.waitForIdle()
        assertTrue("both words at the phone's own font on 412 dp", listOf("Insights", "Huddle").all { (chipAt(it)?.width ?: 0f) > word * px })
        val met = mutableSetOf<GiveWay>()
        for (width in listOf(320.dp, 360.dp, 390.dp, 412.dp)) for (font in listOf(1f, 2f)) for (rtl in listOf(false, true)) for (tab in listOf(DockTab.LIBRARY, DockTab.FAVOURITES, DockTab.INSIGHTS, DockTab.HUDDLE)) {
            val now = Header(width, tab, font, rtl)
            compose.runOnIdle { shown = now }
            compose.waitForIdle()
            val line = placed(compose.onNodeWithTag("header").fetchSemanticsNode())
            val heading = compose.onNode(isHeading()).fetchSemanticsNode()
            val insights = chipAt("Insights")
            val huddle = chipAt("Huddle")
            // Each one's own root has none of it; Huddle's glyph stays everywhere else.
            if (tab == DockTab.INSIGHTS) assertNull("$now: Insights on its own root", insights)
            assertEquals("$now: Huddle", tab != DockTab.HUDDLE, huddle != null)
            listOfNotNull(insights, huddle).forEach { assertTrue("$now: a tap of $it", it.width >= 48 * px - 1f && it.height >= 48 * px - 1f) }
            val insightsWord = insights != null && insights.width > word * px
            val huddleWord = huddle != null && huddle.width > word * px
            // The order things give way in: Insights' word, then Huddle's word, then the Insights chip.
            if (insightsWord && huddle != null) assertTrue("$now: Huddle's word gone before Insights' word", huddleWord)
            if (insights == null && tab != DockTab.INSIGHTS) assertFalse("$now: the Insights chip gone before Huddle's word", huddleWord)
            if (tab != DockTab.INSIGHTS && tab != DockTab.HUDDLE) met += if (insightsWord) GiveWay.NOTHING else if (huddleWord) GiveWay.INSIGHTS_WORD else if (insights != null) GiveWay.HUDDLE_WORD else GiveWay.INSIGHTS
            // Only then a letter of the title.
            val title = mutableListOf<TextLayoutResult>().also { compose.onNode(hasAnyAncestor(isHeading()) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
            if (insights != null || huddleWord) assertFalse("$now: the title cut while Insights or a word shows", title.isLineEllipsized(0))
            // Reading order, mirrored right to left: the title, the page's button, Insights, Huddle, none over the next, the
            // last at the line's end inside its 12 dp, and Insights clear of Huddle's live ring by 4 dp.
            val inOrder = listOfNotNull(placed(heading), chipAt("Page button"), insights, huddle)
            val reading = if (rtl) inOrder.map { -it.right to -it.left } else inOrder.map { it.left to it.right }
            reading.zipWithNext().forEach { (before, after) -> assertTrue("$now: $before then $after", after.first >= before.second - 1f) }
            if (insights != null && huddle != null) assertTrue("$now: $insights then $huddle", (if (rtl) insights.left - huddle.right else huddle.left - insights.right) >= 4 * px - 1f)
            assertEquals("$now: at the end", 12 * px, if (rtl) inOrder.last().left - line.left else line.right - inOrder.last().right, 1.5f)
        }
        assertEquals("each step met", GiveWay.entries.toSet(), met)
    }

    @Test
    fun `the backdrop's art carries the cover's version`() {
        val old = appCovers
        val covers = FakeCovers()
        appCovers = covers
        try {
            var art: SongArt? = null
            compose.setContent { art = backdropArt("/music/Auk.mp3", 5) }
            compose.waitForIdle()
            assertEquals("the backdrop's art carries the cover's version", SongArt("/music/Auk.mp3", 5, 4), art)
        } finally {
            appCovers = old
        }
    }

    // Foundations

    @Test
    fun `contrast is the WCAG ratio`() {
        assertEquals(21f, contrast(Color.Black, Color.White), 0.01f)
        assertEquals(21f, contrast(Color.White, Color.Black), 0.01f)
        assertEquals(1f, contrast(Color.White, Color.White), 0.001f)
    }

    @Test
    fun `glass keeps text at 4_5 to 1 and the coral at 3 to 1 over the brightest or the darkest content, light and dark`() {
        listOf(Triple(LightColors, LightBrandColors, false), Triple(DarkColors, DarkBrandColors, true)).forEach { (scheme, brand, dark) ->
            val chrome = chromeColors(scheme, brand, dark)
            // The worst content for the glass: white under dark glass, black under light glass.
            val worst = if (dark) Color.White else Color.Black
            listOf(chrome.glass, chrome.glassSolid).forEach { glass ->
                val tint = glass.compositeOver(worst)
                val name = "dark $dark, glass ${glass.alpha}"
                assertTrue("$name: muted text ${contrast(scheme.onSurfaceVariant, tint)}", contrast(scheme.onSurfaceVariant, tint) >= 4.5f)
                assertTrue("$name: text ${contrast(scheme.onSurface, tint)}", contrast(scheme.onSurface, tint) >= 4.5f)
                assertTrue("$name: coral ${contrast(brand.highlight, tint)}", contrast(brand.highlight, tint) >= 3f)
            }
            assertTrue(chrome.glass.alpha >= 0.72f)
        }
    }

    @Test
    fun `glass is no more opaque than it needs to be`() {
        assertEquals(0.72f, glassAlpha(Color.White, text = Color.Black, mark = Color.Black, behind = Color.Black), 0.001f)
        assertEquals(1f, glassAlpha(Color.Gray, text = Color.Gray, mark = Color.Gray, behind = Color.White), 0.001f)
    }

    @Test
    fun `glass blurs on Android 12 and later, not in Battery Saver or with raised contrast`() {
        assertTrue(glassBlurs(Build.VERSION_CODES.S, powerSave = false, contrast = 0f))
        assertFalse(glassBlurs(Build.VERSION_CODES.R, powerSave = false, contrast = 0f))
        assertFalse(glassBlurs(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, powerSave = true, contrast = 0f))
        assertFalse(glassBlurs(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, powerSave = false, contrast = 0.5f))
    }

    @Test
    fun `with reduced motion every motion snaps and nothing squashes`() {
        assertTrue(motion(Motion.indicator, reduced = true) is SnapSpec)
        assertTrue(motion(tween<Float>(180), reduced = true) is SnapSpec)
        assertSame(Motion.indicator, motion(Motion.indicator, reduced = false))
        assertEquals(1f, pressScale(0.92f, reduced = true))
        assertEquals(0.92f, pressScale(0.92f, reduced = false))
    }

    /** A graph of its own, keeping its settings and Favourites, or with [stores] false storing neither; with [readable] false playlists.json can't be read. */
    private class FakeGraph(val stores: Boolean = true, huddle: Boolean = false, readable: Boolean = true, insights: Boolean = false) : UiGraph {
        val now = MutableStateFlow(Settings(nav = NavSettings(setupDone = true)))
        val hearts = MutableStateFlow(emptyList<SongRef>())
        override val features = UiFeatures(
            ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
            lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
            insights = insights, huddle = huddle, photos = false, camp = false, sendSongs = false, songFiles = false, player = false, playCounts = false, lyricsSearch = false, otherPlayers = false, songSheets = false, suggestions = false,
            books = false, newPlaylists = false, backupFiles = false, playerSound = false, mediaService = false, phoneAccess = false, crashReports = false,
            lyricsLookup = false, selectLyrics = false, equalizer = false, outputPicker = false, wakesItself = false, tools = false, casting = false, googleTvs = false,
        )

        override val settings = object : SettingsStore {
            override val settings: Flow<Settings> = now

            override suspend fun update(change: (Settings) -> Settings): Boolean = stores.also { if (it) now.value = change(now.value) }
        }
        override val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
        override val playlists = Proxy.newProxyInstance(PlaylistStore::class.java.classLoader, arrayOf(PlaylistStore::class.java)) { _, method, _ ->
            if (method.name == "stored") PlaylistsState(favouriteSongs = hearts.value).takeIf { readable } else error("ChromeTest shows no playlists")
        } as PlaylistStore
        override val plays = NoPlays
        override val playsWritten = MutableStateFlow(0)
        override val recentSearches: RecentSearches get() = error("ChromeTest searches nothing")
        override val lyricsSearch = NoLyricsSearch
        override fun refreshLyrics() = error("ChromeTest searches nothing")
        override val interactions = NoInteractions
        override val favourites = object : FavouritesPort by NoFavourites {
            override val songs: Flow<List<SongRef>> = hearts

            override suspend fun setSongs(songs: List<SongRef>, favourite: Boolean): Boolean = stores.also {
                if (it) hearts.value = if (favourite) songs + hearts.value else hearts.value - songs.toSet()
            }
        }
        override val huddle: Huddle get() = error("ChromeTest reads no Huddle")
        override val camp: Camp get() = error("ChromeTest reads no Camp")
        override val campLog: CampLog get() = error("ChromeTest reads no Camp log")
        override val shareSheet: ShareSheet get() = error("ChromeTest shares nothing")

        override fun copyText(label: String, text: String): Boolean = error("ChromeTest copies nothing")
        override fun plays(ending: String): Boolean = error("ChromeTest plays nothing")
        override val cardMatcher = MutableStateFlow<CardMatcher?>(null)
        override val songFiles = NoSongFiles
        override val unmetered = MutableStateFlow(false)
        override fun huddleInFront(): Job = Job()
        override suspend fun noticesUndecided(): Boolean = false
        override suspend fun noticesRefused(): Boolean = false

        @Composable
        override fun rememberNoticeAsk(): () -> Unit = error("ChromeTest asks to notify of nothing")
        override val player: PlayerUiPort get() = error("ChromeTest plays nothing")
        override val extras: PlayerExtras get() = error("ChromeTest plays nothing")
        override val books: BookStore get() = error("ChromeTest reads no books")
        override val output = MutableStateFlow(OutputKey.SPEAKER)

        override val songTools: SongTools? get() = error("ChromeTest opens no song sheet")
        override val deleteSongs: (suspend (List<Song>) -> Deleted?)? get() = error("ChromeTest opens no song sheet")

        override suspend fun shareLyrics(song: Song, title: String, entry: LedgerEntry?, file: Boolean): Shared = error("ChromeTest shares nothing")

        @Composable
        override fun RecapCard(month: YearMonth, modifier: Modifier) = error("ChromeTest shows no recap")

        @Composable
        override fun SameNamesLine(tab: LibraryTab, library: Library, modifier: Modifier) = error("ChromeTest shows no names")

        @Composable
        override fun rememberArtistEdits(library: Library, name: String): ArtistEdits = error("ChromeTest shows no artist")

        override fun openAlbumCoversTags(song: Song, nav: Navigator) = error("ChromeTest shows no album")

        @Composable
        override fun rememberOtherAppIcon(packageName: String, size: Dp): ImageBitmap? = error("ChromeTest shows no other app")

        @Composable
        override fun rememberWhyThis(ui: PlayerUi): WhyThis = error("ChromeTest suggests nothing")

        @Composable
        override fun SelectableLyrics(
            lines: List<String>,
            style: TextStyle,
            align: TextAlign,
            gap: Dp,
            padding: PaddingValues,
            ui: PlayerUi,
            entry: LedgerEntry?,
            quote: MutableState<Quote?>,
            enabled: Boolean,
            fade: Boolean,
            held: HeldLine?,
            onDone: (() -> Unit)?,
        ) = error("ChromeTest shows no lyrics")

        @Composable
        override fun rememberSongLyrics(path: String, entries: Map<String, LedgerEntry>, book: Boolean?): PanelLyrics? = error("ChromeTest shows no lyrics")

        @Composable
        override fun rememberLyricsShare(path: String, entry: LedgerEntry?): LyricsShare? = error("ChromeTest shows no lyrics")

        @Composable
        override fun LyricsSearchSheet(track: LocalTrack, onDismiss: () -> Unit) = error("ChromeTest shows no lyrics")

        @Composable
        override fun QuoteSheet(quote: Quote, onDismiss: () -> Unit) = error("ChromeTest shows no lyrics")

        @Composable
        override fun rememberReason(queue: Queue, item: QueueItem): String? = error("ChromeTest suggests nothing")

        @Composable
        override fun SmartShuffleCard() = error("ChromeTest suggests nothing")

        @Composable
        override fun AutoplayCard(queue: Queue) = error("ChromeTest suggests nothing")

        @Composable
        override fun AutoplayMessage(ui: PlayerUi?) = error("ChromeTest suggests nothing")

        override suspend fun smartShuffleOneIn(): Int = error("ChromeTest shuffles nothing")

        @Composable
        override fun rememberRecapDue(settings: Settings): State<RecapDue?> = error("ChromeTest shows no Library")

        @Composable
        override fun BuiltForYouShelf(ui: LibraryUi) = error("ChromeTest shows no Library")

        @Composable
        override fun rememberWeeklyLine(library: Library, settings: SuggestionSettings): String = error("ChromeTest shows no Library")

        @Composable
        override fun rememberOnRepeatLine(library: Library): String = error("ChromeTest shows no Library")

        override fun readChapters(book: Book) = error("ChromeTest shows no Library")
        override val chaptersFailed get() = error("ChromeTest reads no books")
        override val chapterReader: ChapterReader get() = error("ChromeTest reads no books")

        @Composable
        override fun rememberPlaylistFileRows(): @Composable (close: () -> Unit) -> Unit = error("ChromeTest shows no Library")

        @Composable
        override fun rememberPlaylistExportRow(): @Composable (playlist: Playlist, close: () -> Unit) -> Unit = error("ChromeTest shows no Library")

        @Composable
        override fun LibraryUnavailable(state: LibraryState, modifier: Modifier) = error("ChromeTest shows no Library")

        override fun answerDownload(song: CardSong, path: String, yes: Boolean) = error("ChromeTest answers nothing")

        override fun songOpened(path: String) = error("ChromeTest opens no song")

        override fun playOn(): Boolean = error("ChromeTest plays nothing")

        override val outputButton: (@Composable (Modifier, Color) -> Unit)? get() = error("ChromeTest plays nothing")

        override val tv: StateFlow<Tv?> = MutableStateFlow(null)

        @Composable
        override fun TvIcon(state: TvState, tint: Color) = error("ChromeTest plays nothing")

        override fun pickTv(onFailed: () -> Unit) = error("ChromeTest plays nothing")
    }

    private class FakeCovers : CoverPort {
        val drawn = mutableListOf<Pair<Any, CoverAt>>()
        override val versions = MutableStateFlow(mapOf("/music/Wren.mp3" to 2, "/music/Auk.mp3" to 4))

        @Composable
        override fun Cover(model: Any, at: CoverAt, modifier: Modifier) {
            drawn += model to at
        }

        @Composable
        override fun backdropReady(art: SongArt): Boolean = false

        @Composable
        override fun ReadAhead(covers: List<SongArt>, playerPx: Int, barPx: Int) = error("ChromeTest plays nothing")
    }

    /** A phone whose accessibility timeout is [answer], given a message's own time and whether it has controls; it always has text. */
    private fun phone(answer: (own: Long, controls: Boolean) -> Long) = object : AccessibilityManager {
        override fun calculateRecommendedTimeoutMillis(originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean): Long {
            assertTrue(containsText)
            return answer(originalTimeoutMillis, containsControls)
        }
    }
}

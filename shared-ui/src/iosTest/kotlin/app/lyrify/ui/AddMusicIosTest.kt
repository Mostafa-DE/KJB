package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lyrify.library.Adding
import app.lyrify.library.Imported
import app.lyrify.library.MusicAppSong
import app.lyrify.library.SongRef
import platform.Foundation.NSURL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The Add music sheet over a made-up import; the pickers and the Music app's own list are for a real iPhone (I6). */
@OptIn(ExperimentalTestApi::class)
class AddMusicIosTest {
    private var open by mutableStateOf(true)
    private var adding by mutableStateOf<Adding?>(null)
    private val told = mutableListOf<String>()
    private val nothing = Imported(emptyList(), emptyList(), emptyList(), emptyList())

    private fun ComposeUiTest.show(songs: List<MusicAppSong>? = emptyList(), restricted: Boolean = false, width: Dp = Dp.Unspecified) = setContent {
        CompositionLocalProvider(LocalToasts provides rememberToastState(null)) {
            LyrifyTheme {
                Box(Modifier.widthIn(max = width).fillMaxSize()) {
                    ToastSlot(Modifier.align(Alignment.BottomCenter))
                    AddMusicSheet(
                        open, adding, { songs }, { restricted },
                        onFiles = { told += "files" },
                        onSongs = { picked -> told += "songs ${picked.map { it.id }}" },
                        onStop = { told += "stop" },
                        onSeen = {
                            told += "seen"
                            adding = null
                        },
                        onDismiss = { open = false },
                    )
                }
            }
        }
    }

    private fun ComposeUiTest.await(text: String) = waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(text).fetchSemanticsNodes().size == 1 }

    private fun song(id: Int, title: String, artist: String?, here: Boolean = true) = MusicAppSong(id.toULong(), title, artist, 201_000, if (here) NSURL.fileURLWithPath("/$id") else null)

    @Test
    fun `songs of the Music app are picked by a tap or all at once and one it keeps says why`() = runComposeUiTest {
        show(listOf(song(1, "Glass Harbour", "Kit"), song(2, "Paper Lantern", "Wren", here = false), song(3, "Tide Bell", "Wren")))
        onNodeWithText("From Files").performClick()
        onNodeWithText("From your Music app").performClick()
        await("Tide Bell")
        onNodeWithText("Add").assertIsNotEnabled()
        onNodeWithText("Protected or not downloaded, so KJB can't play it").assertIsNotEnabled()

        // Only what the search shows, and only what can be added.
        onNode(hasSetTextAction()).performTextInput("wren")
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Glass Harbour").fetchSemanticsNodes().isEmpty() }
        onNodeWithText("All").performClick()
        onNodeWithText("Tide Bell").assertIsOn()
        onNodeWithText("Paper Lantern").assertIsOff()
        onNodeWithText("Add 1 song").assertIsEnabled().performClick()
        assertEquals(listOf("files", "songs [3]"), told)
    }

    @Test
    fun `without permission the Music app's list says so and where to allow it`() = runComposeUiTest {
        show(songs = null)
        onNodeWithText("From your Music app").performClick()
        await("Open settings")
        onNodeWithText("KJB isn't allowed to see the songs in your Music app.", substring = true).assertExists()
    }

    @Test
    fun `a permission the person can't give isn't asked of them`() = runComposeUiTest {
        show(songs = null, restricted = true)
        onNodeWithText("From your Music app").performClick()
        await("Your phone's restrictions keep KJB from seeing the songs in your Music app. You can still add songs from Files.")
        onNodeWithText("Open settings").assertDoesNotExist()
    }

    @Test
    fun `an import under way shows how far it is and can be stopped or left to go on`() = runComposeUiTest {
        adding = Adding.Running(0, 0)
        show()
        await("Getting the files ready")
        adding = Adding.Running(12, 40)
        await("12 of 40")
        onNodeWithText("Stop").performClick()
        assertEquals(listOf("stop"), told)
        // It may take a while: a copy under way isn't cut.
        onNodeWithText("Stop").assertIsNotEnabled()

        open = false
        waitForIdle()
        onNodeWithTag(SHEET_HANDLE_TAG).assertDoesNotExist()
        open = true
        await("12 of 40")
    }

    @Test
    fun `the end says what came in and each thing that did not`() = runComposeUiTest {
        adding = Adding.Ended(
            Imported(
                List(2) { SongRef("kjb-docs:/$it.mp3") }, listOf(SongRef("kjb-docs:/Kite.mp3")),
                notPlayable = listOf("Kite.ogg"), failed = List(7) { "Rook $it.mp3" }, noRoom = 3, lyrics = 2,
            ),
            stopped = false,
        )
        show()
        await("Added 2 songs")
        onNodeWithText("Added 2 lyrics files").assertExists()
        onNodeWithText("1 song was here already").assertExists()
        onNodeWithText("No room for 3 more. Free up some space, then add them again.").assertExists()
        onNodeWithText("KJB can't play this kind of file:\nKite.ogg").assertExists()
        onNodeWithText("These files couldn't be added:\nRook 0.mp3\nRook 1.mp3\nRook 2.mp3\nRook 3.mp3\nRook 4.mp3\nand 2 more").assertExists()
        assertEquals(0, onAllNodesWithText("You stopped it. The songs already added stay.").fetchSemanticsNodes().size)

        onNodeWithText("Close").performClick()
        waitForIdle()
        assertEquals(listOf("seen"), told)
        onNodeWithTag(SHEET_HANDLE_TAG).assertDoesNotExist()
    }

    @Test
    fun `an import that ends with the sheet closed says so in a message that opens it`() = runComposeUiTest {
        open = false
        adding = Adding.Running(0, 1)
        show()
        waitForIdle()
        adding = Adding.Ended(nothing.copy(failed = listOf("Tide Bell.mp3")), stopped = true)
        await("No new songs, 1 left out")
        onNodeWithText("Details").performClick()
        await("You stopped it. The songs already added stay.")
        onNodeWithText("This file couldn't be added:\nTide Bell.mp3").assertExists()
        assertEquals(emptyList(), told)
    }

    @Test
    fun `the message counts what was left out and only an end with nothing left out goes with it`() = runComposeUiTest {
        open = false
        show()
        adding = Adding.Ended(nothing.copy(songs = List(2) { SongRef("kjb-docs:/$it.mp3") }, notPlayable = listOf("Kite.ogg"), failed = listOf("Rook.mp3"), noRoom = 3), stopped = false)
        await("Added 2 songs, 5 left out")
        mainClock.advanceTimeBy(10_000)
        waitForIdle()
        onNodeWithText("Added 2 songs, 5 left out").assertDoesNotExist()
        assertEquals(emptyList(), told)

        adding = Adding.Ended(nothing.copy(songs = listOf(SongRef("kjb-docs:/Kite.mp3"))), stopped = false)
        await("Added 1 song")
        mainClock.advanceTimeBy(10_000)
        waitForIdle()
        assertEquals(listOf("seen"), told)
    }

    @Test
    fun `songs that were all here already are told of in the message`() = runComposeUiTest {
        open = false
        show()
        adding = Adding.Ended(nothing.copy(alreadyThere = List(5) { SongRef("kjb-docs:/$it.mp3") }), stopped = false)
        await("5 songs were here already")
        mainClock.advanceTimeBy(10_000)
        waitForIdle()
        assertEquals(listOf("seen"), told)

        adding = Adding.Ended(nothing.copy(alreadyThere = listOf(SongRef("kjb-docs:/Kite.mp3")), failed = listOf("Rook.mp3")), stopped = false)
        await("1 song was here already, 1 left out")
        mainClock.advanceTimeBy(10_000)
        waitForIdle()
        onNodeWithText("1 song was here already, 1 left out").assertDoesNotExist()
        assertEquals(listOf("seen"), told, "let go with a song left out")
    }

    @Test
    fun `no room for songs nobody could count is told without a number`() = runComposeUiTest {
        open = false
        show()
        adding = Adding.Ended(nothing.copy(failed = listOf("Rook.mp3"), noRoom = null), stopped = false)
        await("No room for everything")
        onNodeWithText("Details").performClick()
        await("No room for everything. Free up some space, then add the rest again.")
        assertEquals(emptyList(), told)
    }

    @Test
    fun `songs that came before the room ran out are told of on one line and the end waits for the sheet`() = runComposeUiTest {
        open = false
        // The narrowest iPhone.
        show(width = 375.dp)
        for (count in listOf(1_200, 12)) {
            adding = Adding.Ended(nothing.copy(songs = List(count) { SongRef("kjb-docs:/$it.mp3") }, noRoom = null), stopped = false)
            await("Added $count, no more room")
            val laid = mutableListOf<TextLayoutResult>()
            onNodeWithText("Added $count, no more room", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(laid)
            // Not hasVisualOverflow: for a Text of plain words that says true of any that leave room beside them.
            assertFalse(laid.single().run { size.width < multiParagraph.maxIntrinsicWidth }, "$count cut")
        }
        mainClock.advanceTimeBy(10_000)
        waitForIdle()
        onNodeWithText("Added 12, no more room").assertDoesNotExist()
        assertEquals(emptyList(), told)

        open = true
        await("Added 12 songs")
        onNodeWithText("No room for everything. Free up some space, then add the rest again.").assertExists()
    }

    @Test
    fun `a stopped import keeps its count while its step fades out`() = runComposeUiTest {
        adding = Adding.Running(12, 40)
        show()
        await("12 of 40")
        mainClock.autoAdvance = false
        adding = Adding.Ended(nothing, stopped = true)
        Snapshot.sendApplyNotifications()
        repeat(3) { mainClock.advanceTimeByFrame() }

        onNodeWithText("You stopped it. The songs already added stay.").assertExists()
        onNodeWithText("12 of 40").assertExists()
    }

    @Test
    fun `an import that ends while its sheet slides away is told of in a message`() = runComposeUiTest {
        adding = Adding.Running(39, 40)
        show()
        await("39 of 40")
        mainClock.autoAdvance = false
        onNodeWithTag(SHEET_HANDLE_TAG).performTouchInput { swipeDown(startY = centerY, endY = centerY + 2_000f) }
        adding = Adding.Ended(nothing.copy(failed = listOf("Tide Bell.mp3")), stopped = false)
        mainClock.autoAdvance = true

        await("No new songs, 1 left out")
        onNodeWithTag(SHEET_HANDLE_TAG).assertDoesNotExist()
        assertEquals(emptyList(), told)
    }

    @Test
    fun `an end read in the sheet and swiped away is let go and not told again`() = runComposeUiTest {
        show()
        await("From Files")
        adding = Adding.Running(39, 40)
        await("39 of 40")
        adding = Adding.Ended(nothing.copy(failed = listOf("Tide Bell.mp3")), stopped = false)
        await("No new songs")
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithTag(SHEET_HANDLE_TAG).performTouchInput { swipeDown(startY = centerY, endY = centerY + 2_000f) }
        waitForIdle()

        onNodeWithTag(SHEET_HANDLE_TAG).assertDoesNotExist()
        assertEquals(listOf("seen"), told)
        onNodeWithText("No new songs, 1 left out").assertDoesNotExist()
    }

    @Test
    fun `lyrics that came without a song are told of`() = runComposeUiTest {
        open = false
        show()
        adding = Adding.Ended(nothing.copy(lyrics = 1), stopped = false)
        await("Added 1 lyrics file")
        onNodeWithText("Details").performClick()
        await("No new songs")
        await("Added 1 lyrics file")
    }
}

package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import app.lyrify.R
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Match
import app.lyrify.huddle.SongFile
import app.lyrify.settings.DockTab
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A friend's card opened (fx8, the owner's r5: Aya's card said Not in your library while its file came): the chip says
 * where the song's own file is, as the card opened gives it (HuddleSheets.kt, ReceivedSheet), and Not in your library
 * only for a card that came alone. Made-up names.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class ReceivedCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val file = SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 327_680, 1, 9_000_000)

    @Test
    fun theChipSaysWhereTheSongFileIsAtEachStageAndNotInYourLibraryOnlyForACardAlone() {
        var arriving by mutableStateOf<IncomingFile?>(null)
        var wifiOnly by mutableStateOf(false)
        compose.setContent { Shell { HaveChip(Match.Missing, file = arriving?.let { it.stage to copyWords(CopyState.File(it), "Wren", wifiOnly) }) } }
        val activity = compose.activity
        val notHere = activity.getString(R.string.huddle_not_found)
        // A card alone: Not in your library (the card opened adds Get Wren's copy).
        compose.onNodeWithText(notHere).assertExists()
        for ((stage, words) in listOf(
            FileStage.WAITING to "Waiting for the song file",
            FileStage.RECEIVING to "Getting the song file: 40%",
            FileStage.SAVED to "Saved, adding to your library",
            FileStage.FAILED to "Couldn't receive this song",
            FileStage.EXPIRED to "This song expired",
            FileStage.NO_ROOM to "No room on your phone for this song",
        )) {
            arriving = IncomingFile(file.fileId, "f-wren", lantern, file, stage, got = 2)
            compose.waitForIdle()
            compose.onNodeWithText(words).assertExists()
            assertEquals(stage.name, 0, compose.onAllNodes(hasText(notHere)).fetchSemanticsNodes().size)
        }
        arriving = IncomingFile(file.fileId, "f-wren", lantern, file, FileStage.WAITING)
        wifiOnly = true
        compose.waitForIdle()
        compose.onNodeWithText("Waiting for Wi-Fi to get the song file").assertExists()
    }

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme(content = content) }
    }
}

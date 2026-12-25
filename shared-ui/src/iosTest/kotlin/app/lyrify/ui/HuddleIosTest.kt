package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.Received
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Huddle tab's parts on the iPhone (U2d) that need no Huddle: a card a friend sent, the restore row, the new glyph.
 * The tab itself reads the Huddle, which the iPhone's graph has from U2h on.
 */
@OptIn(ExperimentalTestApi::class)
class HuddleIosTest {
    @Test
    fun aCardAFriendSentSaysWhoAndPlaysOrHides() = runComposeUiTest {
        val wren = Friend("f-wren", "Wren", "out-w", "in-w", "ok", "ik", "join-w", addedAt = 1)
        val card = Card(CardKind.SONG, listOf(CardSong("Made-up Tide", "Made-up Band", "Made-up Album", 200_000)))
        val taps = mutableListOf<String>()
        var plays by mutableStateOf(false)
        setContent {
            val graph = object : UiGraph by IosUiGraph {
                override val features = IosUiGraph.features.copy(player = plays)
            }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                LyrifyTheme {
                    FromCard(Received("m1", wren.id, 1_000, card), wren, 61_000, null, Modifier, onOpen = { taps += "open $it" }, onSendBack = { taps += "back" }, onHide = { taps += "hide" })
                }
            }
        }
        onNodeWithText("Wren sent you a song").assertExists()
        onNodeWithText("Made-up Tide").assertExists()
        // Changed on purpose (U2h-a): no Play until the iPhone has its player (U3h).
        onNodeWithText("Play").assertDoesNotExist()
        plays = true
        waitForIdle()
        onNodeWithText("Play").performClick()
        // Changed on purpose (U2h-a): no song picker on the iPhone until U4b, so nothing to send back with.
        onNodeWithText("Send back").assertDoesNotExist()
        onNodeWithText("Hide").performClick()
        waitForIdle()
        assertEquals(listOf("open true", "hide"), taps)
    }

    @Test
    fun theIphonePlaysWhatItsLibraryLists() {
        assertEquals(listOf("mp3", "FLAC", "m4b"), listOf("mp3", "opus", "FLAC", "ogg", "m4b", "webm", "").filter(IosUiGraph::plays))
    }

    @Test
    fun theRestoreRowAsksForThePassphraseOfALockedBackupAndSaysAWrongOne() = runComposeUiTest {
        val checks = mutableListOf<Boolean>()
        setContent {
            LyrifyTheme {
                HuddleRestoreRow(checked = true, passphrase = "", wrong = true, locked = true, enabled = true, onCheck = { checks += it }, onPassphrase = {})
            }
        }
        onNodeWithText("Passphrase").assertExists()
        onNodeWithText("That passphrase doesn't open your Huddle friends. Try again, or untick Huddle friends.").assertExists()
        onNodeWithText("Huddle friends").performClick()
        waitForIdle()
        assertEquals(listOf(false), checks)
    }

    @Test
    fun theChecklistGlyphDrawsPathsMovedIntoItsViewport() = runComposeUiTest {
        var group: VectorGroup? = null
        // Its paths sit in one group, which moves them down into the 960 viewport; without the move they draw above it.
        setContent { group = vectorOf(glyph(Glyph.CHECKLIST)).root.filterIsInstance<VectorGroup>().single() }
        waitForIdle()
        assertEquals(960f, group?.translationY)
        assertTrue(group!!.filterIsInstance<VectorPath>().isNotEmpty())
    }
}

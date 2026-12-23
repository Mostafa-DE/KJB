package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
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
        setContent {
            CompositionLocalProvider(LocalUiGraph provides IosUiGraph) {
                LyrifyTheme {
                    FromCard(Received("m1", wren.id, 1_000, card), wren, 61_000, null, Modifier, onOpen = { taps += "open $it" }, onSendBack = { taps += "back" }, onHide = { taps += "hide" })
                }
            }
        }
        onNodeWithText("Wren sent you a song").assertExists()
        onNodeWithText("Made-up Tide").assertExists()
        onNodeWithText("Play").performClick()
        onNodeWithText("Send back").performClick()
        onNodeWithText("Hide").performClick()
        waitForIdle()
        assertEquals(listOf("open true", "back", "hide"), taps)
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
    fun theChecklistGlyphDrawsPaths() = runComposeUiTest {
        var paths = 0
        // Its paths sit in one group, which moves them into the 960 viewport.
        setContent { paths = vectorOf(glyph(Glyph.CHECKLIST)).root.flatMap { (it as? VectorGroup)?.toList() ?: listOf(it) }.filterIsInstance<VectorPath>().size }
        waitForIdle()
        assertTrue(paths > 0)
    }
}

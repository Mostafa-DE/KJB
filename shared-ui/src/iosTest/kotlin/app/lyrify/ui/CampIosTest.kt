package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.Messages
import app.lyrify.stats.FriendName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Camp on the iPhone (U2f): its reactions' Noto art, each on its first frame, as Skia decodes a WebP or a PNG, and a
 * Camp's recap drawing its loudest cheers with that art. The Camp screen itself reads the Huddle, which the iPhone's
 * graph has from U2h on; its smoke test is U2h's.
 */
@OptIn(ExperimentalTestApi::class)
class CampIosTest {
    @Test
    fun eachReactionsArtIsItsFirstFrame128PxAcross() {
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_ART.size)
        REACTION_ART.forEachIndexed { at, art ->
            val picture = assertNotNull(reactionPicture(art), Messages.CAMP_REACTIONS[at])
            assertEquals(128 to 128, picture.width to picture.height, Messages.CAMP_REACTIONS[at])
        }
    }

    @Test
    fun aReactionDrawsItsArtNotThePhonesEmoji() = runComposeUiTest {
        setContent { LyrifyTheme { Box(Modifier.testTag("fire")) { ReactionEmoji("🔥", taps = 0, size = 48.dp) } } }
        waitForIdle()
        assertTrue(onAllNodesWithText("🔥", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), "the plain emoji")
        val pixels = onNodeWithTag("fire").captureToImage().toPixelMap()
        val drawn = (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y] } }
        // Noto's flame is coloured; the ground under it is not.
        assertTrue(drawn.any { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) > 0.4f }, "the fire's colours")
    }

    @Test
    fun aCampsRecapShowsItsLoudestCheersWithTheirArt() = runComposeUiTest {
        val wren = FriendName("f-wren", "Wren", past = false)
        val recap = CampRecap("c-1", 1_000, 601_000, hosted = true, friends = mapOf(wren.id to 600_000L), sent = mapOf("🔥" to 3), received = mapOf("😂" to 1))
        setContent {
            LyrifyTheme {
                CampRecapScreen(recap, listOf(wren), library = null, favourites = emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null)
            }
        }
        waitForIdle()
        onNodeWithText("You rocked it with Wren 🤘").assertExists()
        onNodeWithText("Loudest cheers 🤘").assertExists()
        assertTrue(onAllNodesWithText("🔥", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), "the plain emoji")
    }
}

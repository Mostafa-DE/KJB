package app.lyrify.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue

/** Onboarding on the iPhone: Welcome, then You're ready, with no Back, a glyph in its tint and the brand mark's gradient (u-plan.md, U1f). */
@OptIn(ExperimentalTestApi::class)
class OnboardingIosTest {
    @Test
    fun welcomeHasNoBackAndGetStartedReachesReady() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme {
                    OnboardingScreen(
                        access = Access(notifications = false, allFiles = true),
                        setupDone = false,
                        grants = false,
                        appName = "KJB",
                        onOpenAllFilesAccess = {},
                        onOpenNotificationAccess = {},
                        onOpenAppInfo = {},
                        onLeave = null,
                        onFinish = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(SETUP_WELCOME_TAG).assertTextEquals("KJB")
        onNodeWithContentDescription("Back").assertDoesNotExist()
        // What leaves the phone: Huddle's alone, by the features the iPhone's graph has on.
        onNodeWithText("KJB plays your songs and shows their lyrics as they are sung. Add your music, make playlists, and listen with friends in Huddle.").assertExists()
        onNodeWithText("Huddle sends what you share with friends through its server, sealed so only their phones can read it.").assertExists()
        onNodeWithText("LRCLIB", substring = true).assertDoesNotExist()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithTag(SETUP_READY_TAG).assertExists()
    }

    @Test
    fun aGlyphIconDrawsSomePixelOfItsTint() = runComposeUiTest {
        val tint = Color(0xFF3366CC)
        setContent {
            Icon(painterOf(glyph(Glyph.LOCK)), contentDescription = "lock", tint = tint, modifier = Modifier.size(24.dp))
        }
        waitForIdle()
        val pixels = onNodeWithContentDescription("lock").captureToImage().toPixelMap()
        val drawn = (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y].toArgb() } }.toSet()
        assertTrue(tint.toArgb() in drawn, "LOCK's tint")
    }

    @Test
    fun theBrandMarkDrawsItsGradientCoralArm() = runComposeUiTest {
        setContent { BrandMark(Modifier.testTag("mark"), size = 64.dp) }
        waitForIdle()
        val pixels = onNodeWithTag("mark").captureToImage().toPixelMap()
        val drawn = (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y] } }
        assertTrue(drawn.any { it.red > 0.9f && it.green < 0.6f && it.blue < 0.4f }, "BrandMark's coral")
    }
}

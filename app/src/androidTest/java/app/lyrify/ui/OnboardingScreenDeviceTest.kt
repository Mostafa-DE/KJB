package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.R
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The first run on the phone, the test clock held where a walk reaches You're ready (its waiting cover shimmers for ever):
 * its button stays in reach at font scale 2.0 on a short screen while the words scroll, Find your music has no Not now,
 * each screen's title takes the focus, and the walk to the tour's choice. Not run in the lane: the orchestrator runs it in
 * a phone session.
 */
@RunWith(AndroidJUnit4::class)
class OnboardingScreenDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun words(id: Int, vararg args: Any): String = context.getString(id, *args)

    /** :shared-ui's words for [name], filled with [args], as IndexStripDeviceTest reads them: its Res is internal. */
    private fun sharedWords(name: String, vararg args: Any): String {
        val res = Class.forName("app.lyrify.sharedui.Res")
        val all = Class.forName("app.lyrify.sharedui.ActualResourceCollectorsKt").getMethod("getAllStringResources", res).invoke(null, res.getField("INSTANCE").get(null))
        check(all is Map<*, *>)
        val words = all[name]
        check(words is StringResource) { name }
        return runBlocking { getString(words, *args) }
    }

    private val none = Access(notifications = false, allFiles = false)
    private val files = Access(notifications = false, allFiles = true)

    /** [holdClock]: a scroll by the test only moves while the clock runs, so a test that scrolls lets it run. */
    private fun show(access: Access, setupDone: Boolean = false, phone: DeviceConfigurationOverride? = null, holdClock: Boolean = true, onFinish: (Boolean) -> Unit = {}) {
        compose.mainClock.autoAdvance = !holdClock
        compose.setContent {
            val screen: @Composable () -> Unit = {
                LyrifyTheme {
                    CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                        OnboardingScreen(access, setupDone, grants = true, appName = "KJB dev", onOpenAllFilesAccess = {}, onOpenNotificationAccess = {}, onOpenAppInfo = {}, onLeave = {}, onFinish = onFinish)
                    }
                }
            }
            if (phone == null) screen() else DeviceConfigurationOverride(phone, screen)
        }
        settle()
    }

    private fun settle() {
        compose.mainClock.advanceTimeBy(SETTLE_MS)
        compose.waitForIdle()
    }

    private fun tap(id: Int) {
        compose.onNodeWithText(words(id)).performClick()
        settle()
    }

    private fun tapShared(name: String) {
        compose.onNodeWithText(sharedWords(name)).performClick()
        settle()
    }

    @Test
    fun atFontScale2OnAShortScreenTheButtonStaysInReachAndTheWordsScroll() {
        // Welcome and Find your music have nothing that moves for ever, so the clock runs: performScrollTo's scroll is
        // animated, and with the clock held it never moved and the test spun (phone session 9).
        show(none, phone = DeviceConfigurationOverride.FontScale(2f) then DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 480.dp)), holdClock = false)
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val button = compose.onNodeWithText(sharedWords("ob_get_started")).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Get started ${button.bottom} on screen ${root.bottom}", button.bottom <= root.bottom)
        compose.onNodeWithText(sharedWords("setup_privacy"), substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(sharedWords("ob_get_started")).assertIsDisplayed()
        // Find your music at the same size: its note and button stay under the scrolling words.
        tapShared("ob_get_started")
        compose.onNodeWithText(sharedWords("ob_open_settings")).assertIsDisplayed()
        compose.onNodeWithText(sharedWords("ob_files_note")).assertIsDisplayed()
    }

    @Test
    fun findYourMusicHasNoNotNowAndItsTitleTakesTheFocus() {
        show(none)
        tapShared("ob_get_started")
        compose.onNodeWithText(sharedWords("ob_files_title")).assertIsFocused()
        compose.onNodeWithText(sharedWords("step_count", 2, 4)).assertIsDisplayed()
        compose.onNodeWithText(words(R.string.setup_not_now)).assertDoesNotExist()
        compose.onNodeWithText(sharedWords("ob_files_note")).assertIsDisplayed()
    }

    @Test
    fun withAccessOnTheWalkEndsAtTheToursChoice() {
        var finished: Boolean? = null
        show(files) { finished = it }
        tapShared("ob_get_started")
        compose.onNodeWithText(words(R.string.setup_done)).assertIsDisplayed()
        tapShared("setup_continue")
        compose.onNodeWithText(sharedWords("ob_apps_title")).assertIsFocused()
        tap(R.string.setup_not_now)
        compose.onNodeWithText(sharedWords("ob_ready_title")).assertIsFocused()
        tapShared("ob_skip_tour")
        compose.runOnIdle { assertEquals(true, finished) }
    }

    @Test
    fun aPhoneThatSetUpBeforeGetsFindYourMusicAlone() {
        var finished: Boolean? = null
        show(files, setupDone = true) { finished = it }
        compose.onNodeWithText(sharedWords("ob_files_title")).assertIsDisplayed()
        compose.onNodeWithText(sharedWords("step_count", 1, 1)).assertDoesNotExist()
        tapShared("setup_continue")
        compose.runOnIdle { assertEquals(false, finished) }
    }

    private companion object {
        /** Enough for a screen to slide in and its title to take the focus. */
        const val SETTLE_MS = 800L
    }
}

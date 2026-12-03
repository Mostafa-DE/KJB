package app.lyrify.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import app.lyrify.R
import app.lyrify.addon.InstallFailure
import app.lyrify.addon.InstallState
import app.lyrify.addon.KjbAddons
import app.lyrify.update.AddonUpdate
import app.lyrify.update.Release
import app.lyrify.update.ReleaseApk
import app.lyrify.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * The update sheet (fu1, 4.3, owner): a newer KJB with a file KJB can install is the one way on, with Update and nothing
 * that puts it away (a drag down, back, a tap or TalkBack's on the scrim); after two failed installs Try later puts it off
 * for the day. An add-on's update alone stays put off with Not now, a drag, back or the scrim, as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class UpdateSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val newer = Release(
        "3.0.1",
        "• Made-up change one",
        ReleaseApk("https://github.com/Mostafa-DE/KJB/releases/download/v3.0.1/KJB-3.0.1.apk", 81_000_000, "ab".repeat(32)),
    )
    private val addon = UpdateState.Checked(null, listOf(AddonUpdate(KjbAddons.AI, "3.0.1")), ask = true)

    private var dismissed = 0
    private var later = 0

    /** The sheet shown, as UpdateHost shows it: gone once put away. */
    private var checked by mutableStateOf<UpdateState.Checked?>(null)
    private var set = false

    private fun text(id: Int) = compose.activity.getString(id)

    private fun show(shown: UpdateState.Checked) {
        if (!set) {
            set = true
            compose.setContent {
                CompositionLocalProvider(LocalToasts provides remember { ToastState() }) {
                    LyrifyTheme {
                        checked?.let { sheet ->
                            UpdateSheet(
                                sheet,
                                onDismiss = {
                                    dismissed++
                                    checked = null
                                },
                                onTryLater = {
                                    later++
                                    checked = null
                                },
                            )
                        }
                    }
                }
            }
        }
        compose.runOnIdle { checked = shown }
        settle()
    }

    private fun settle() {
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    /** Every way to put a sheet away: a drag down, back, a tap above it on the scrim, and TalkBack's close or dismiss. */
    private fun tryToPutAway(title: String) {
        compose.onNodeWithText(title).performTouchInput { swipeDown(startY = centerY, endY = centerY + 1_500f, durationMillis = 150) }
        settle()
        (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
        settle()
        compose.onAllNodes(isRoot()).fetchSemanticsNodes().indices.forEach { root ->
            compose.onAllNodes(isRoot())[root].performTouchInput { click(Offset(centerX, 40f)) }
        }
        settle()
        val closers = SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss) or (hasContentDescription("Close sheet") and hasClickAction())
        compose.onAllNodes(closers).fetchSemanticsNodes().forEach { node ->
            val action = if (SemanticsActions.Dismiss in node.config) SemanticsActions.Dismiss else SemanticsActions.OnClick
            compose.onNode(SemanticsMatcher("node ${node.id}") { it.id == node.id }).performSemanticsAction(action)
            settle()
        }
    }

    @Test
    fun aNewerKjbCannotBePutAwayItsOneWayIsUpdate() {
        show(UpdateState.Checked(newer, emptyList(), ask = true))
        val title = text(R.string.update_forced_title)
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.update_action)).assertHasClickAction()
        compose.onAllNodesWithText(text(R.string.update_not_now)).assertCountEquals(0)
        compose.onAllNodesWithText(text(R.string.update_try_later)).assertCountEquals(0)
        compose.onAllNodesWithText(text(R.string.update_failed_before)).assertCountEquals(0)

        // No handle: nothing says it can be dragged away (the lead's review of fu1).
        compose.onAllNodesWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).assertCountEquals(0)

        tryToPutAway(title)

        assertEquals(0, dismissed)
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.update_action)).assertIsDisplayed()
    }

    @Test
    fun anAddOnsUpdateAloneIsPutAwayAsBefore() {
        for (way in listOf("drag", "back", "scrim", "Not now")) {
            dismissed = 0
            show(addon)
            val title = compose.activity.getString(R.string.update_addon_title, "3.0.1")
            compose.onNodeWithText(title).assertIsDisplayed()
            compose.onAllNodesWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).assertCountEquals(1)
            when (way) {
                "drag" -> compose.onNodeWithText(title).performTouchInput { swipeDown(startY = centerY, endY = centerY + 1_500f, durationMillis = 150) }
                "back" -> (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed()
                "scrim" -> compose.onNode(hasContentDescription("Close sheet")).performSemanticsAction(SemanticsActions.OnClick)
                else -> compose.onNodeWithText(text(R.string.update_not_now)).performClick()
            }
            settle()
            assertEquals(way, 1, dismissed)
        }
    }

    @Test
    fun afterOneFailureItSaysSoAndAfterTwoTryLaterPutsItOff() {
        show(UpdateState.Checked(newer, emptyList(), ask = true, failures = 1))
        compose.onNodeWithText(text(R.string.update_failed_before)).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.update_try_later)).assertCountEquals(0)

        show(UpdateState.Checked(newer, emptyList(), ask = true, failures = 2))
        compose.onNodeWithText(text(R.string.update_failed_before)).assertIsDisplayed()
        // Reachable by TalkBack: a button with its words, as Update is.
        compose.onNodeWithText(text(R.string.update_action)).assertHasClickAction()
        compose.onNodeWithText(text(R.string.update_try_later)).assertIsDisplayed().assertHasClickAction().performClick()
        settle()

        assertEquals(1, later)
        assertEquals(0, dismissed)
    }

    @Test
    fun noRoomOnThePhoneSaysSoNotThatTheDownloadStopped() {
        compose.setContent { LyrifyTheme { InstallLine(InstallState.Failed(InstallFailure.NO_ROOM)) } }
        settle()

        compose.onNodeWithText(text(R.string.tags_no_space)).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.update_failed_network)).assertCountEquals(0)
    }
}

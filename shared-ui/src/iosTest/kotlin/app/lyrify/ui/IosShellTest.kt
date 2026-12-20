package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The iPhone's features, and its shell after onboarding: the bottom bar, each tab opening (u-plan.md U2b). */
@OptIn(ExperimentalTestApi::class)
class IosShellTest {
    @Test
    fun theIphoneHasNoneOfTheDroppedOrLaterFeatures() {
        // design.md section 7: AI 35, Downloads 45, Tones 41, Companion 36, Start when connected 19, Widgets 20, Lock screen
        // lyrics 17, Crossfade 14, Edit tags 39, Covers and tags 38, Updates 47, the trash 40.
        val none = UiFeatures(
            ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
            lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
        )
        assertEquals(none, IosUiGraph.features)
    }

    @Test
    fun afterOnboardingTheBarShowsTheDefaultTabsAndEachOpens() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                IosApp()
            }
        }
        waitForIdle()
        onNodeWithText("Get started").performClick()
        waitForIdle()
        onNodeWithText("Skip tour").performClick()
        waitForIdle()
        onNode(hasContentDescription("Library") and isSelectable()).assertIsSelected()
        for (tab in listOf("Playlists", "Search", "Tools", "Library")) {
            onNode(hasContentDescription(tab) and isSelectable()).performClick()
            waitForIdle()
            onNode(hasContentDescription(tab) and isSelectable()).assertIsSelected()
        }
        onNodeWithContentDescription("Downloads").assertDoesNotExist()
    }
}

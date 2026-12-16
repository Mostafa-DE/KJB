package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * That a screen's Robolectric tests run in this module as in :app (lyrify-bench handoff/ios/u-plan.md, D8), before the
 * first screen moves here with its own: one is drawn and tapped, and reads an Android resource.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class HostTestSetupTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test(timeout = 60_000)
    fun aScreenIsDrawnAndTappedAndReadsAnAndroidResource() {
        var taps = 0
        compose.setContent { BasicText(stringResource(R.string.close_sheet), Modifier.clickable { taps++ }) }
        compose.onNodeWithText("Close sheet").performClick()
        assertEquals(1, taps)
    }
}

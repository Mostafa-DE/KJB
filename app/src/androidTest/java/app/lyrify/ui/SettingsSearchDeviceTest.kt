package app.lyrify.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.R
import app.lyrify.settings.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings' search on the phone: what it lists for some words, a tap going to the row, and the line when nothing matches. */
@RunWith(AndroidJUnit4::class)
class SettingsSearchDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun theWordsListTheRowsTheyFindWithTheirSectionAndATapGoesThere() {
        val went = mutableListOf<SettingItem>()
        compose.setContent { SettingsResults("crossfade", SettingItem.entries, PaddingValues()) { went += it } }
        compose.onNodeWithText(context.getString(R.string.settings_playback)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.set_crossfade)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(SettingItem.CROSSFADE), went) }
    }

    @Test
    fun aRowThePhoneDoesNotShowIsNeverFound() {
        compose.setContent { SettingsResults(context.getString(R.string.set_autostart), SettingItem.entries - SettingItem.AUTOSTART, PaddingValues()) {} }
        compose.onNodeWithText(context.getString(R.string.set_search_none)).assertIsDisplayed()
    }

    @Test
    fun aRowSearchWentToIsInItsOpenSection() {
        var done = false
        compose.setContent {
            val sections = SettingsSections({ true }, FoundSetting(SettingItem.HEADSET) { done = true }) { _, _ -> }
            SettingsSectionCard(SettingsSection.PLAYBACK, sections) { SwitchRow(SettingItem.HEADSET, null, checked = false) {} }
        }
        compose.onNodeWithText(context.getString(R.string.set_headset)).assertIsDisplayed()
        compose.waitUntil(timeoutMillis = 5_000) { done }
    }
}

package app.lyrify.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.lyrify.settings.SettingsSection
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Settings' search on the phone: what it lists for some words, a tap going to the row, and the line when nothing matches. */
@RunWith(AndroidJUnit4::class)
class SettingsSearchDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theWordsListTheRowsTheyFindWithTheirSectionAndATapGoesThere() {
        val went = mutableListOf<SettingItem>()
        compose.setContent { SettingsResults("crossfade", SettingItem.entries, PaddingValues()) { went += it } }
        compose.onNodeWithText(runBlocking { getString(SettingsSection.PLAYBACK.title) }).assertIsDisplayed()
        compose.onNodeWithText(runBlocking { getString(SettingItem.CROSSFADE.title) }).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(SettingItem.CROSSFADE), went) }
    }

    @Test
    fun aRowThePhoneDoesNotShowIsNeverFound() {
        compose.setContent { SettingsResults(runBlocking { getString(SettingItem.AUTOSTART.title) }, SettingItem.entries - SettingItem.AUTOSTART, PaddingValues()) {} }
        compose.onNodeWithText("No setting matches").assertIsDisplayed()
    }

    @Test
    fun aRowSearchWentToIsInItsOpenSection() {
        var done = false
        compose.setContent {
            val sections = SettingsSections({ true }, FoundSetting(SettingItem.HEADSET) { done = true }) { _, _ -> }
            SettingsSectionCard(SettingsSection.PLAYBACK, sections) { SwitchRow(SettingItem.HEADSET, null, checked = false) {} }
        }
        compose.onNodeWithText(runBlocking { getString(SettingItem.HEADSET.title) }).assertIsDisplayed()
        compose.waitUntil(timeoutMillis = 5_000) { done }
    }
}

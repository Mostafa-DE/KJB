package app.lyrify.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import android.provider.Settings as SystemSettings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import app.lyrify.R
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

@RunWith(RobolectricTestRunner::class)
class AccessTest {
    @get:Rule
    val compose = createComposeRule()

    /** Council u7 (2026-12-02): on a phone with neither Settings screen, Open settings did nothing at all. */
    @Test
    fun `All files access and notification access end with App info, so their button always opens a screen`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertEquals(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, allFilesAccessIntents(context).last().action)
        assertEquals(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, notificationAccessIntents(context).last().action)
        assertEquals(SystemSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, allFilesAccessIntents(context).first().action)
    }

    @Test(timeout = 60_000)
    fun `when no Settings screen opens for a permission, a message says where to turn it on by hand`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val opened = ToastState()
        context.startFirst(appInfoIntents(context), opened)
        assertNull(opened.current)

        // A phone with no screen for any of them.
        shadowOf(context).checkActivities(true)
        val none = ToastState()
        context.startFirst(notificationAccessIntents(context), none)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Open Settings > Apps > KJB on your phone to turn this on.", none.current?.toast?.text)
    }

    @Test
    fun `every Settings screen KJB opens for its own permission passes the messages, so a phone without one says so`() {
        val calls = File("src/main/java/app/lyrify/ui").walk().filter { it.extension == "kt" }
            .flatMap { file -> Regex("""startFirst\(([^\n]*)""").findAll(file.readText()).map { "${file.name}: ${it.value}" } }
            .filter { call -> listOf("notificationAccessIntents", "allFilesAccessIntents", "appInfoIntents", "notificationSettingsIntents", "installSettings", "ACCESS_PERMISSION", "OVERLAY_PERMISSION").any { it in call } }
            .toList()

        assertTrue(calls.size >= 15)
        assertEquals(emptyList<String>(), calls.filterNot { ", toasts)" in it })
    }

    @Test
    fun `setup is complete with All files access alone`() {
        assertTrue(Access(notifications = false, allFiles = true).complete)
        assertTrue(Access(notifications = true, allFiles = true).complete)
    }

    @Test
    fun `without All files access setup stays open, whatever else is on`() {
        assertFalse(Access(notifications = true, allFiles = false).complete)
        assertFalse(Access(notifications = false, allFiles = false).complete)
    }

    // The first-run screen

    /** Council u7 r3 (Opus P3-2): during setup the message had no place to show, and showed later in the app. */
    @Test(timeout = 60_000)
    fun `during setup the message that no Settings screen opened shows on the setup screen`() {
        val toasts = ToastState()
        val text = "Open Settings > Apps > KJB on your phone to turn this on."
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides toasts) {
                OnboardingScreen(Access(notifications = false, allFiles = false), setupDone = false, {}, {}, {}, {})
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false

        compose.runOnUiThread {
            toasts.later(Toast(text, R.drawable.ic_settings, Tone.ERROR))
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()

        assertEquals(1, compose.onAllNodesWithText(text).fetchSemanticsNodes().size)
    }

    @Test
    fun `a new install keeps the setup screen after All files access until Continue, even with both grants`() {
        val none = Access(notifications = false, allFiles = false)
        assertTrue(setupShows(none, setupDone = false, was = null))
        assertTrue(setupShows(Access(notifications = false, allFiles = true), setupDone = false, was = true))
        assertTrue(setupShows(Access(notifications = true, allFiles = true), setupDone = false, was = true))
        // Continue needs All files access.
        assertFalse(none.complete)
    }

    @Test
    fun `a phone updated from 2_0 with both grants skips setup, and so does one that finished it`() {
        assertFalse(setupShows(Access(notifications = true, allFiles = true), setupDone = false, was = null))
        assertFalse(setupShows(Access(notifications = false, allFiles = true), setupDone = true, was = null))
        assertFalse(setupShows(Access(notifications = false, allFiles = true), setupDone = true, was = false))
    }

    @Test
    fun `without All files access setup comes back, however it ended`() {
        assertTrue(setupShows(Access(notifications = true, allFiles = false), setupDone = true, was = null))
        assertTrue(setupShows(Access(notifications = true, allFiles = false), setupDone = true, was = false))
    }

    @Test
    fun `whether setup was finished is kept in settings, and older settings read as not finished`() {
        val done = Settings(nav = NavSettings(setupDone = true))
        assertEquals(done, SettingsJson.decode(SettingsJson.encode(done)))
        assertFalse(SettingsJson.decode("""{"version":1,"nav":{"lastTab":"TOOLS"}}""")!!.nav.setupDone)
    }
}

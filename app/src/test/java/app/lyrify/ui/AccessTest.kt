package app.lyrify.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.provider.Settings as SystemSettings
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.player.PlaybackService
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.uiSources
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowEnvironment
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
        val calls = uiSources()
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
                OnboardingScreen(Access(notifications = false, allFiles = false), setupDone = false, grants = true, appName = "KJB", {}, {}, {}, onLeave = {}, {})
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
    fun `the first run's Welcome shows the name its host passes, and Android passes its app_name, KJB dev in a debug build`() {
        val name = ApplicationProvider.getApplicationContext<Context>().getString(R.string.app_name)
        assertEquals("KJB dev", name)
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides ToastState()) {
                OnboardingScreen(Access(notifications = false, allFiles = false), setupDone = false, grants = true, appName = stringResource(R.string.app_name), {}, {}, {}, onLeave = {}, {})
            }
        }
        compose.onNodeWithTag(SETUP_WELCOME_TAG).assertTextEquals(name)
        // The two hosts: Android passes its own app_name, the iPhone its name.
        val android = File("src/main/java/app/lyrify/ui/MainActivity.kt").readText().substringAfter("OnboardingScreen(").substringBefore("\n        )")
        assertTrue(android, "appName = stringResource(R.string.app_name)," in android)
        assertTrue("appName = \"KJB\"," in File("../shared-ui/src/iosMain/kotlin/app/lyrify/ui/MainViewController.kt").readText())
    }

    @Test
    fun `the iPhone's Ready says where its music goes, and Android's what it is doing`() {
        // U1g (u-plan.md U2b carry): design.md S-4 on Ready. What Welcome says leaves the phone has its own test, below.
        var grants by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalToasts provides ToastState()) {
                key(grants) { OnboardingScreen(Access(notifications = false, allFiles = true), setupDone = false, grants = grants, appName = "KJB", {}, {}, {}, onLeave = {}, {}) }
            }
        }
        compose.onNodeWithText("Get started").performClick()
        val folder = "Put your music in KJB's folder: open the Files app, tap Browse, pick your phone under Locations, then KJB. Or add songs from Files or your Music app."
        val scanning = "KJB is scanning your music now. Take a short tour, or start listening."
        val more = "You can turn on more in Settings. Lock screen lyrics, headphones and the AI each ask when you use them."
        compose.onNodeWithText(folder).assertExists()
        for (text in listOf(scanning, more)) compose.onNodeWithText(text).assertDoesNotExist()
        // The Files app shows that folder only with both keys in the app's Info.plist, which XcodeGen writes from project.yml:
        // this reads what it is told to write, not the built app's.
        val plist = File("../iosApp/project.yml").readText().substringAfter("      path: Info.plist\n").substringBefore("\n    settings:")
        for (key in listOf("UIFileSharingEnabled", "LSSupportsOpeningDocumentsInPlace")) assertTrue(key, "\n        $key: true" in plist)

        // Android's own stay as they were.
        grants = true
        compose.waitForIdle()
        for (button in listOf("Get started", "Continue", "Not now")) {
            compose.onNodeWithText(button).performClick()
            compose.waitForIdle()
        }
        for (text in listOf(scanning, more)) compose.onNodeWithText(text).assertExists()
        compose.onNodeWithText(folder).assertDoesNotExist()
    }

    // TEST CHANGED (4.7.1): every phone plays on TVs, so each says what one gets, and what Google hears only where its library is.
    @Test
    fun `Welcome names only what leaves the phone by the features that are on, and with all of them Android's words as they were`() {
        val app = uiGraph
        var on by mutableStateOf(app.features)
        compose.setContent {
            val graph = object : UiGraph by app { override val features = on }
            CompositionLocalProvider(LocalToasts provides ToastState(), LocalUiGraph provides graph) {
                key(on) { OnboardingScreen(Access(notifications = false, allFiles = true), setupDone = false, grants = true, appName = "KJB", {}, {}, {}, onLeave = {}, {}) }
            }
        }
        fun said(): String {
            compose.waitForIdle()
            return compose.onNode(hasText("For lyrics and covers, only names and lengths leave your phone.", substring = true) or hasText("Covers & tags sends", substring = true)).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()
        }
        // This computer has no Google Play services.
        assertEquals(false, app.features.googleTvs)
        val all = said()
        val tv = "When you tap the cast sign, KJB asks the devices on your Wi-Fi which of them can play music; the TV you pick then gets the song, its title and its cover straight from your phone. " +
            "A TV you play on gets each song's file as it is, with its tags, and its cover, unencrypted, over the Wi-Fi you are on. Others on that Wi-Fi may see and control what plays. "
        assertEquals(
            "For lyrics and covers, only names and lengths leave your phone. Lyrics lookups send the title, artist, album and length to LRCLIB. " +
                "Covers & tags sends album titles, artists, song titles, track counts and lengths to MusicBrainz, and gets covers from the Cover Art Archive and archive.org. " +
                "To find similar artists, KJB sends the names of artists you play to MusicBrainz and their ids to ListenBrainz. " +
                "Huddle sends what you share with friends through its server, sealed so only their phones can read it. " +
                tv +
                "While you use KJB, it asks github.com every hour for a newer version.",
            all,
        )
        for ((off, sentence) in listOf(
            app.features.copy(lyricsLookup = false) to "For lyrics and covers, only names and lengths leave your phone. Lyrics lookups send the title, artist, album and length to LRCLIB. ",
            app.features.copy(coversTags = false) to " Covers & tags sends album titles, artists, song titles, track counts and lengths to MusicBrainz, and gets covers from the Cover Art Archive and archive.org.",
            app.features.copy(suggestions = false) to " To find similar artists, KJB sends the names of artists you play to MusicBrainz and their ids to ListenBrainz.",
            app.features.copy(huddle = false) to " Huddle sends what you share with friends through its server, sealed so only their phones can read it.",
            app.features.copy(updates = false) to " While you use KJB, it asks github.com every hour for a newer version.",
            app.features.copy(casting = false) to tv,
        )) {
            on = off
            assertEquals(all.replace(sentence, ""), said())
        }
        on = app.features.copy(googleTvs = true)
        assertEquals(
            all.replace(
                tv,
                tv + "With a Google Cast TV, the Google Home app has a switch that takes the controls off their phones. The TV itself may send Google usage data, which you can switch off in Google Home, " +
                    "in the TV's settings or in its maker's app; some, like its model, is always sent. Once you tap the cast sign, Google's Cast library tells Google about your phone, KJB, " +
                    "its search for TVs and its connection to one, and nobody can switch that off. ",
            ),
            said(),
        )
    }

    @Test
    fun `Welcome says KJB finds music and saves lyrics only where it looks lyrics up`() {
        val app = uiGraph
        var lookup by mutableStateOf(true)
        compose.setContent {
            val graph = object : UiGraph by app { override val features get() = app.features.copy(lyricsLookup = lookup) }
            CompositionLocalProvider(LocalToasts provides ToastState(), LocalUiGraph provides graph) {
                key(lookup) { OnboardingScreen(Access(notifications = false, allFiles = true), setupDone = false, grants = true, appName = "KJB", {}, {}, {}, onLeave = {}, {}) }
            }
        }
        fun said() = compose.onNode(hasText("KJB plays your songs", substring = true)).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()
        assertEquals("KJB plays your songs and shows the lyrics as they are sung. It finds your music, saves lyrics next to each song, and keeps working in the background.", said())
        lookup = false
        compose.waitForIdle()
        assertEquals("KJB plays your songs and shows their lyrics as they are sung. Add your music, make playlists, and listen with friends in Huddle.", said())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [35])
    fun `the iPhone's Ready draws its folder on the brand's colour, not on the grey of a grant that is off`() {
        var brand = 0
        var grey = 0
        compose.setContent {
            LyrifyTheme {
                brand = LocalBrandColors.current.highlightContainer.toArgb()
                grey = MaterialTheme.colorScheme.surfaceContainerHighest.toArgb()
                CompositionLocalProvider(LocalToasts provides ToastState()) {
                    OnboardingScreen(Access(notifications = false, allFiles = true), setupDone = false, grants = false, appName = "KJB", {}, {}, {}, onLeave = {}, {})
                }
            }
        }
        compose.onNodeWithText("Get started").performClick()
        compose.onNodeWithTag(SETUP_READY_TAG).assertExists()
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val drawn = (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y].toArgb() } }.toSet()
        assertEquals("the brand's, the grey", true to false, (brand in drawn) to (grey in drawn))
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

    // Asked in context, once the AI is switched on

    @Test
    fun `notifications are asked for on Android 13 and later only, until allowed or denied for good`() {
        assertEquals(NotificationGrant.ON, notificationGrant(sdk = 32, granted = false, deniedForGood = false))
        assertEquals(NotificationGrant.ASK, notificationGrant(sdk = 33, granted = false, deniedForGood = false))
        assertEquals(NotificationGrant.ON, notificationGrant(sdk = 33, granted = true, deniedForGood = false))
        assertEquals(NotificationGrant.OFF, notificationGrant(sdk = 36, granted = false, deniedForGood = true))
        // Allowed later in the phone's settings: on, whatever was denied before.
        assertEquals(NotificationGrant.ON, notificationGrant(sdk = 36, granted = true, deniedForGood = true))
    }

    @Test
    fun `the second no is for good`() {
        // The usual way: the first no makes Android explain, the second ends it.
        assertFalse(deniedForGood(granted = false, rationaleBefore = false, rationaleAfter = true, denialsBefore = 0, answeredMs = 2_000))
        assertTrue(deniedForGood(granted = false, rationaleBefore = true, rationaleAfter = false, denialsBefore = 1, answeredMs = 2_000))
        // A no after the dialog was swiped away once: no explanation either time, still the second no.
        assertTrue(deniedForGood(granted = false, rationaleBefore = false, rationaleAfter = false, denialsBefore = 1, answeredMs = 2_000))
    }

    @Test
    fun `a request that comes back at once is for good, a first swipe away is not`() {
        // No dialog at all (turned off in the phone's settings): Android answered for the user.
        assertTrue(deniedForGood(granted = false, rationaleBefore = false, rationaleAfter = false, denialsBefore = 0, answeredMs = 40))
        // The first dialog swiped away: Android may ask again.
        assertFalse(deniedForGood(granted = false, rationaleBefore = false, rationaleAfter = false, denialsBefore = 0, answeredMs = 2_000))
        assertFalse(deniedForGood(granted = true, rationaleBefore = true, rationaleAfter = false, denialsBefore = 3, answeredMs = 40))
    }

    @Test
    fun `the nos are counted in settings, and older settings read none`() {
        val counted = app.lyrify.settings.Settings(nav = app.lyrify.settings.NavSettings(notificationDenials = 1))
        assertEquals(counted, app.lyrify.settings.SettingsJson.decode(app.lyrify.settings.SettingsJson.encode(counted)))
        assertEquals(0, app.lyrify.settings.SettingsJson.decode("""{"nav":{"notificationDenials":-2}}""")!!.nav.notificationDenials)
        assertEquals(0, app.lyrify.settings.SettingsJson.decode("""{"version":4,"nav":{}}""")!!.nav.notificationDenials)
        // Once for good: no more Show progress, and the AI screen's row instead.
        assertEquals(NotificationGrant.OFF, notificationGrant(sdk = 36, granted = false, deniedForGood = true))
        assertEquals(emptyList<AiAsk>(), aiAsks(switchedOn = false, NotificationGrant.OFF, unrestricted = true, addonOffer = false))
    }

    @Test
    fun `switching the AI on asks for progress then battery use, a download only for progress`() {
        assertEquals(listOf(AiAsk.PROGRESS, AiAsk.BATTERY), aiAsks(switchedOn = true, NotificationGrant.ASK, unrestricted = false, addonOffer = false))
        assertEquals(listOf(AiAsk.BATTERY), aiAsks(switchedOn = true, NotificationGrant.ON, unrestricted = false, addonOffer = false))
        assertEquals(listOf(AiAsk.PROGRESS), aiAsks(switchedOn = true, NotificationGrant.ASK, unrestricted = true, addonOffer = false))
        assertEquals(emptyList<AiAsk>(), aiAsks(switchedOn = true, NotificationGrant.OFF, unrestricted = true, addonOffer = false))
        assertEquals(listOf(AiAsk.PROGRESS), aiAsks(switchedOn = false, NotificationGrant.ASK, unrestricted = false, addonOffer = false))
        assertEquals(emptyList<AiAsk>(), aiAsks(switchedOn = false, NotificationGrant.OFF, unrestricted = false, addonOffer = false))
    }

    @Test
    fun `switching the AI on offers the add-on's battery exemption last, a download never`() {
        assertEquals(listOf(AiAsk.PROGRESS, AiAsk.BATTERY, AiAsk.ADDON), aiAsks(switchedOn = true, NotificationGrant.ASK, unrestricted = false, addonOffer = true))
        assertEquals(listOf(AiAsk.BATTERY, AiAsk.ADDON), aiAsks(switchedOn = true, NotificationGrant.OFF, unrestricted = false, addonOffer = true))
        assertEquals(listOf(AiAsk.ADDON), aiAsks(switchedOn = true, NotificationGrant.ON, unrestricted = true, addonOffer = true))
        // A download alone is not the AI switched on.
        assertEquals(listOf(AiAsk.PROGRESS), aiAsks(switchedOn = false, NotificationGrant.ASK, unrestricted = false, addonOffer = true))
        assertEquals(emptyList<AiAsk>(), aiAsks(switchedOn = false, NotificationGrant.ON, unrestricted = true, addonOffer = true))
    }

    @Test
    fun `the manifest declares notifications, for the AI only`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("android.permission.POST_NOTIFICATIONS" in manifest)
    }

    // The copy as it ships, for the tour and the AI's asks that stay in :app

    private val file = File("src/main/res/values/strings_onboarding.xml").readText() + File("../shared-ui/src/commonMain/composeResources/values/strings_onboarding.xml").readText()

    private fun string(name: String, text: String = file): String =
        checkNotNull(Regex("""<string name="$name">(.*?)</string>""").find(text)) { "no string $name" }.groupValues[1].replace("\\'", "'")

    @Test
    fun `tour and ask labels are three words or fewer`() {
        val labels = listOf(
            "tour_tabs_title", "tour_play_title", "tour_lyrics_title", "tour_search_title", "tour_tools_title",
            "tour_skip", "tour_back", "tour_next", "tour_done", "tour_open_player", "tour_show", "tour_show_line",
            "ask_progress_title", "ask_progress_off",
        )
        for (label in labels) {
            val words = string(label).split(' ').filter { it.isNotBlank() }
            assertTrue("$label: ${string(label)}", words.size <= 3)
        }
    }

    @Test
    fun `the tour and the asks have no em-dashes, and the phone is your phone`() {
        assertFalse("an em-dash", '—' in file)
        assertFalse("Android in the copy", Regex("""<string name="[^"]+">[^<]*Android""").containsMatchIn(file))
        for (name in listOf("tour_tabs_body", "ask_battery_text")) {
            assertTrue(name, "your phone" in string(name).lowercase())
        }
    }

    /** Sense audit M-16: Edit tags and Covers & tags write nothing without notification access (plan decision 1). */
    @Test
    fun `notification access says Wren needs it for tag changes too, in the first run and in Settings`() {
        val onboarding = File("../shared-ui/src/commonMain/composeResources/values/strings_onboarding.xml").readText()
        assertTrue(string("ob_apps_text", onboarding), "tags" in string("ob_apps_text", onboarding))
        val settings = File("src/main/res/values/strings_settings.xml").readText()
        assertEquals("Other apps and tag changes", string("set_notifications_detail", settings))
    }

    @Test
    fun `nothing in the tour or the asks mentions the AI add-on yet`() {
        assertFalse("add-on" in file.lowercase())
        assertFalse("add on" in file.lowercase())
    }
}

/** Council U1f r1 (Opus B1): MainActivity's own setup call, so its grants and onLeave are what is tested. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivitySetupTest {
    /**
     * Before KJB opens: a shared storage to ask about, the update check done a moment ago (no GitHub from a test), the
     * playback service binding to nothing (ReorderHandleTest), as a controller left by an earlier test binds at once, and
     * a new install's settings and notification access. With All files access, which Robolectric reports as allowed, KJB
     * skips Welcome when setup was finished or notification access is on, and both outlive a class: the settings' DataStore
     * and androidx's cached listener set live as long as the JVM. They are put back after.
     */
    @get:Rule(order = 0)
    val phone = object : ExternalResource() {
        private lateinit var kept: Settings
        private var listeners: String? = null

        override fun before() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            ShadowEnvironment.addExternalDir("music")
            app.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putLong("lastCheck", System.currentTimeMillis()).commit()
            shadowOf(app).setComponentNameAndServiceForBindService(ComponentName(app, PlaybackService::class.java), null)
            val store = Lyrify.settings(app)
            kept = runBlocking { store.settings.first() }
            listeners = SystemSettings.Secure.getString(app.contentResolver, "enabled_notification_listeners")
            assertTrue(runBlocking { store.update { Settings() } })
            // "" rather than null: androidx keeps its cached listener set while the string is null.
            SystemSettings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
            assertTrue("an earlier class left setup finished or notification access on", setupShows(accessOf(app), runBlocking { store.settings.first() }.nav.setupDone, was = null))
        }

        override fun after() {
            val app = ApplicationProvider.getApplicationContext<Application>()
            runBlocking { Lyrify.settings(app).update { kept } }
            SystemSettings.Secure.putString(app.contentResolver, "enabled_notification_listeners", listeners)
        }
    }

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun `a new install's Welcome names KJB dev and leaves with Back, and Get started reaches Find your music`() {
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Get started").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(SETUP_WELCOME_TAG).assertTextEquals("KJB dev")
        compose.onNodeWithContentDescription("Back").assertExists()
        compose.onNodeWithText("Get started").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Find your music").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Get started").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        assertTrue(compose.activity.isFinishing)
    }
}

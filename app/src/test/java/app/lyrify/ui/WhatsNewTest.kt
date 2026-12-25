package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lyrify.BuildConfig
import app.lyrify.R
import app.lyrify.huddle.CampPhase
import app.lyrify.settings.DockTab
import app.lyrify.settings.HuddleSettings
import app.lyrify.settings.NavSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.settings.SettingsSection
import app.lyrify.uiSources
import org.jetbrains.compose.resources.StringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * What's new (fx9, the owner's mockup whats-new-v1): once after an update, never on a new install, the releases since the
 * one last seen newest first, never over a Camp, and seen however it is closed; Next turns into Done on the last card,
 * Try it shows only where there is a place to try it, and Settings > About opens it again. Made-up releases.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class WhatsNewTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val strings = sharedResources<StringResource>("getAllStringResources")
    private val tide = WhatsNewCard(strings.getValue("whats_new_camp_title"), strings.getValue("whats_new_camp_text"), R.drawable.ic_local_fire_department, listOf(OwnFaceColor), TryIt.HUDDLE)
    private val wren = WhatsNewCard(strings.getValue("whats_new_mood_title"), strings.getValue("whats_new_mood_text"), R.drawable.ic_graphic_eq, listOf(OwnFaceColor), TryIt.PLAYER)
    private val moss = WhatsNewCard(strings.getValue("whats_new_send_title"), strings.getValue("whats_new_send_text"), R.drawable.ic_send, listOf(OwnFaceColor))
    private val older = Release(19, "4.2", listOf(tide, wren))
    private val newer = Release(20, "4.3", listOf(moss))

    // When it shows

    @Test
    fun `a new install stores its own version as seen and shows nothing, a phone updated from 18 shows 4_2's cards`() {
        // A new install: nothing stored, setup not finished yet.
        val fresh = SettingsJson.decode("{}")!!.nav
        val stored = whatsNewFirstSeen(fresh.whatsNewSeen, fresh.setupDone, setupShows = true, current = 19)
        assertEquals(19, stored)
        assertEquals(emptyList<Release>(), whatsNewDue(stored!!, current = 19, listOf(older)))
        // A 4.1 phone (versionCode 18): its setup finished, nothing stored for What's new.
        val updated = SettingsJson.decode("""{"version":4,"nav":{"lastTab":"TOOLS","setupDone":true,"tourSeen":true}}""")!!.nav
        assertNull(whatsNewFirstSeen(updated.whatsNewSeen, updated.setupDone, setupShows = false, current = 19))
        assertEquals(listOf(older), whatsNewDue(updated.whatsNewSeen, current = 19, listOf(older)))
        // A 4.1 test build installed new stored 18 itself: 4.2 shows all the same.
        assertEquals(listOf(older), whatsNewDue(18, current = 19, listOf(older)))
    }

    @Test
    fun `seen once, it never shows again, and a release not out yet never shows by itself`() {
        assertEquals(emptyList<Release>(), whatsNewDue(19, current = 19, listOf(older)))
        assertNull(whatsNewFirstSeen(19, setupDone = true, setupShows = false, current = 19))
        assertNull(whatsNewFirstSeen(19, setupDone = false, setupShows = true, current = 20))
        // 4.2's cards wait on a 4.1 build (18) for the release that brings them.
        assertEquals(emptyList<Release>(), whatsNewDue(0, current = 18, listOf(older)))
    }

    @Test
    fun `a phone updated from 2_0 with both grants skips setup without having finished it, and still sees 4_2's cards`() {
        val old = SettingsJson.decode("""{"version":1,"nav":{"lastTab":"TOOLS"}}""")!!.nav
        assertFalse(setupShows(Access(notifications = true, allFiles = true), old.setupDone, was = null))
        assertNull(whatsNewFirstSeen(old.whatsNewSeen, old.setupDone, setupShows = false, current = 19))
    }

    @Test
    fun `a phone that skipped a release sees both, the newest first`() {
        assertEquals(listOf(newer, older), whatsNewDue(18, current = 20, listOf(older, newer)))
        assertEquals(listOf(newer), whatsNewDue(19, current = 20, listOf(older, newer)))
    }

    @Test
    fun `KJB 4_6's release is this build's versionCode 26 with its cards, and 4_5's stays at 25`() {
        assertEquals(listOf(26, 25, 24, 23, 22, 21, 19), RELEASES.map { it.versionCode })
        assertEquals(BuildConfig.VERSION_CODE, RELEASES.first().versionCode)
        assertEquals(listOf("4.6", "4.5", "4.4.2", "4.4.1", "4.4", "4.3", "4.2"), RELEASES.map { it.name })
        val new = RELEASES.first()
        assertEquals(
            listOf(
                strings.getValue("whats_new_added_by_title"),
                strings.getValue("whats_new_stage_title"),
                strings.getValue("whats_new_crew_title"),
                strings.getValue("whats_new_pit_title"),
                strings.getValue("whats_new_one_row_title"),
            ),
            new.cards.map { it.title },
        )
        assertEquals(listOf(TryIt.HUDDLE, null, TryIt.HUDDLE, null, TryIt.PLAYER), new.cards.map { it.tryIt })
        assertEquals("A song you dedicate in a Camp now keeps your name and message, even when the host changes.", sharedWords("whats_new_stage_text"))
        val last = RELEASES.single { it.versionCode == 25 }
        assertEquals(
            listOf(
                strings.getValue("whats_new_shout_title"),
                strings.getValue("whats_new_dedicate_title"),
                strings.getValue("whats_new_suggest_title"),
                strings.getValue("whats_new_exit_title"),
                strings.getValue("whats_new_recap_title"),
                strings.getValue("whats_new_social_title"),
            ),
            last.cards.map { it.title },
        )
        assertEquals(listOf(TryIt.HUDDLE, TryIt.HUDDLE, TryIt.HUDDLE, TryIt.HUDDLE, null, null), last.cards.map { it.tryIt })
        assertEquals(
            "Friends on KJB 4.4 still join your Camp and stay in step, without the new Camp fun. If the host is on KJB 4.4, the fun waits until they update.",
            sharedWords("whats_new_social_text"),
        )
        val before = RELEASES.single { it.versionCode == 24 }
        assertEquals(
            listOf(strings.getValue("whats_new_speed_title"), strings.getValue("whats_new_listeners_title"), strings.getValue("whats_new_camp_queue_title"), strings.getValue("whats_new_fixes_title")),
            before.cards.map { it.title },
        )
        assertEquals(listOf(TryIt.PLAYER, TryIt.HUDDLE, TryIt.HUDDLE, null), before.cards.map { it.tryIt })
        val patch = RELEASES.single { it.versionCode == 23 }
        assertEquals(listOf(strings.getValue("whats_new_smooth_title"), strings.getValue("whats_new_sorted_title")), patch.cards.map { it.title })
        assertEquals(listOf(TryIt.HUDDLE, TryIt.HUDDLE), patch.cards.map { it.tryIt })
        val four = RELEASES.single { it.versionCode == 22 }
        assertEquals(
            listOf(strings.getValue("whats_new_together_title"), strings.getValue("whats_new_start_title"), strings.getValue("whats_new_pause_title"), strings.getValue("whats_new_queue_title"), strings.getValue("whats_new_react18_title"), strings.getValue("whats_new_steady_title"), strings.getValue("whats_new_share_title"), strings.getValue("whats_new_camps_title")),
            four.cards.map { it.title },
        )
        assertEquals(listOf(null, TryIt.HUDDLE, TryIt.HUDDLE, TryIt.HUDDLE, TryIt.HUDDLE, null, TryIt.HUDDLE, null), four.cards.map { it.tryIt })
        assertEquals("Every phone in a Camp must be on KJB 4.4 so you can all start together. A friend on an older KJB sees \"Needs KJB 4.4\" until they update.", sharedWords("whats_new_together_text"))
        val three = RELEASES.single { it.versionCode == 21 }
        assertEquals(
            listOf(strings.getValue("whats_new_join_title"), strings.getValue("whats_new_control_title"), strings.getValue("whats_new_react_title"), strings.getValue("whats_new_getting_title"), strings.getValue("whats_new_widget_title"), strings.getValue("whats_new_update_title"), strings.getValue("whats_new_photo_title"), strings.getValue("whats_new_face_title")),
            three.cards.map { it.title },
        )
        assertEquals(listOf(TryIt.HUDDLE, TryIt.HUDDLE, TryIt.HUDDLE, TryIt.HUDDLE, null, null, TryIt.PHOTO, TryIt.HUDDLE), three.cards.map { it.tryIt })
        // The owner's words for card 7 (av1).
        assertEquals("Your photo in Huddle", sharedWords("whats_new_photo_title"))
        assertEquals("Tap your name at the top of the Huddle page to add a photo. Your friends see it wherever your face shows.", sharedWords("whats_new_photo_text"))
    }

    @Test
    fun `4_3's last card says, in the owner's words, that a friend's face joins their Camp and hosts invite more (cj1)`() {
        val card = RELEASES.single { it.versionCode == 21 }.cards.last()
        assertEquals("Join from a friend's face", sharedWords(card.title))
        assertEquals("Tap a friend's face to join the Camp they're in, or ask to join. Hosts can invite more friends any time in Who's in the Camp.", sharedWords(card.text))
        assertEquals(TryIt.HUDDLE, card.tryIt)
    }

    @Test
    fun `KJB 4_2's release is versionCode 19 with its five cards in the mockup's order`() {
        val release = RELEASES.single { it.versionCode == 19 }
        assertEquals("4.2", release.name)
        assertEquals(
            listOf(strings.getValue("whats_new_camp_title"), strings.getValue("whats_new_send_title"), strings.getValue("whats_new_mood_title"), strings.getValue("whats_new_built_title"), strings.getValue("whats_new_lyrics_title")),
            release.cards.map { it.title },
        )
        assertEquals(listOf(TryIt.HUDDLE, TryIt.HUDDLE, TryIt.PLAYER, TryIt.FOR_YOU, TryIt.LYRICS), release.cards.map { it.tryIt })
    }

    @Test
    fun `a phone on 4_5 sees 4_6's cards once, one on 4_4_2 both, a new 4_6 install none`() {
        val new = RELEASES.first()
        assertEquals(listOf(new), whatsNewDue(25, current = 26))
        assertEquals(listOf(new, RELEASES[1]), whatsNewDue(24, current = 26))
        assertEquals(26, whatsNewFirstSeen(0, setupDone = false, setupShows = true, current = 26))
        assertEquals(emptyList<Release>(), whatsNewDue(26, current = 26))
    }

    @Test
    fun `each release's cards have their own art, the icon at 3 to 1 or more on all of it in both themes`() {
        for (release in RELEASES) {
            val arts = release.cards.map { it.art }
            assertEquals(release.name, release.cards.size, arts.toSet().size)
            // The same grounds in light and dark: one check covers both.
            for (art in arts) {
                assertTrue(art.size >= 2)
                art.forEach { stop -> assertTrue("$stop", contrast(BrandLilac, stop) >= 3f) }
            }
        }
    }

    @Test
    fun `the cards speak plainly, never of a platform or KJB's insides, and Settings names the newest release`() {
        val words = RELEASES.flatMap { it.cards }.flatMap { listOf(sharedWords(it.title), sharedWords(it.text)) }
        for (word in listOf("Android", "iPhone", "lane", "level", "signal", "\u2014")) {
            assertTrue(word, words.none { it.contains(word, ignoreCase = true) })
        }
        assertEquals("See what came in KJB 4.6", compose.activity.getString(R.string.whats_new_show_line, RELEASES.first().name))
    }

    @Test
    fun `Send a song says the file goes with it, as fx8's Send the song file too is on at first`() {
        assertTrue(HuddleSettings().sendFile)
        assertEquals(
            "Send a song to a friend. It lands on their phone, ready to play. Or get their copy of a song you don't have.",
            sharedWords("whats_new_send_text"),
        )
    }

    @Test
    fun `it waits for a calm moment, never in a Camp, over the tour, or while a sheet or dialog has the window`() {
        assertTrue(whatsNewOpens(due = true, camp = CampPhase.NONE, touring = false, focused = true))
        for (phase in listOf(CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT, CampPhase.HOSTING)) {
            assertFalse(phase.name, whatsNewOpens(due = true, camp = phase, touring = false, focused = true))
        }
        // An invite not taken, or a Camp left or ended, is no Camp.
        for (phase in listOf(CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED)) {
            assertTrue(phase.name, whatsNewOpens(due = true, camp = phase, touring = false, focused = true))
        }
        assertFalse(whatsNewOpens(due = true, camp = CampPhase.NONE, touring = true, focused = true))
        assertFalse(whatsNewOpens(due = true, camp = CampPhase.NONE, touring = false, focused = false))
        assertFalse(whatsNewOpens(due = false, camp = CampPhase.NONE, touring = false, focused = true))
    }

    @Test
    fun `what was seen is kept in settings, and older settings read 0`() {
        val seen = Settings(nav = NavSettings(setupDone = true, whatsNewSeen = 19))
        assertEquals(seen, SettingsJson.decode(SettingsJson.encode(seen)))
        assertEquals(0, SettingsJson.decode("""{"version":1,"nav":{"lastTab":"TOOLS"}}""")!!.nav.whatsNewSeen)
        assertEquals(0, SettingsJson.decode("""{"nav":{"whatsNewSeen":-4}}""")!!.nav.whatsNewSeen)
    }

    // On its own, in the shell

    @Composable
    private fun Shell(playing: String? = null, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }, LocalPlayingPath provides playing, content = content)
    }

    /** Long enough calm for What's new: what changed is composed first, then the clock goes past its wait. */
    private fun calm() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(CALM_MS * 2)
        compose.waitForIdle()
    }

    @Test
    fun `not in a Camp it opens and is stored as seen at once, and Skip closes it for good`() {
        var settings by mutableStateOf(Settings(nav = NavSettings(setupDone = true)))
        var phase by mutableStateOf(CampPhase.LISTENING)
        compose.setContent { Shell { WhatsNewHost(settings.nav.whatsNewSeen, tourSeen = true, phase, { change -> settings = change(settings) }, current = 19) } }
        calm()
        // In a Camp: not now.
        compose.onAllNodesWithText(sharedWords("whats_new_camp_title")).assertCountEquals(0)
        assertEquals(0, settings.nav.whatsNewSeen)
        phase = CampPhase.ENDED
        calm()
        compose.onNodeWithText(sharedWords("whats_new_camp_title")).assertExists()
        assertEquals(19, settings.nav.whatsNewSeen)
        compose.onNodeWithContentDescription(sharedWords("whats_new_skip")).performClick()
        calm()
        compose.onAllNodesWithText(sharedWords("whats_new_camp_title")).assertCountEquals(0)
        assertEquals(19, settings.nav.whatsNewSeen)
    }

    @Test
    fun `while the tour is still to come or showing it waits, and opens once the tour has ended`() {
        var settings by mutableStateOf(Settings(nav = NavSettings(setupDone = true)))
        val tour = Tour()
        compose.setContent {
            CompositionLocalProvider(LocalTour provides tour) {
                Shell { WhatsNewHost(settings.nav.whatsNewSeen, settings.nav.tourSeen, CampPhase.NONE, { change -> settings = change(settings) }, current = 19) }
            }
        }
        // Not seen yet, waiting for the library: the tour comes first.
        calm()
        compose.onAllNodesWithText(sharedWords("whats_new_camp_title")).assertCountEquals(0)
        compose.runOnUiThread { tour.start(listOf(TourStop.TABS)) }
        calm()
        compose.onAllNodesWithText(sharedWords("whats_new_camp_title")).assertCountEquals(0)
        compose.runOnUiThread { tour.skip() }
        calm()
        compose.onNodeWithText(sharedWords("whats_new_camp_title")).assertExists()
        assertEquals(19, settings.nav.whatsNewSeen)
    }

    // The sheet

    @Test
    fun `nothing over its buttons takes a tap, so it keeps no room there for a message`() {
        compose.setContent { Shell { WhatsNewSheet(listOf(older)) {} } }
        val dots = compose.onNodeWithContentDescription(sharedWords("whats_new_card_count", 1, 2)).getUnclippedBoundsInRoot()
        val next = compose.onNodeWithText(sharedWords("tour_next")).getUnclippedBoundsInRoot()
        assertTrue("the dots to ${dots.bottom}, Next from ${next.top}", next.top - dots.bottom < TOAST_HEIGHT)
    }

    @Test
    fun `TalkBack reaches only the card shown, the others measured but silent`() {
        compose.setContent { Shell { WhatsNewSheet(listOf(older)) {} } }
        compose.onNodeWithText(sharedWords("whats_new_camp_title")).assertExists()
        compose.onAllNodesWithText(sharedWords("whats_new_mood_title")).assertCountEquals(0)
        compose.onNodeWithText(sharedWords("tour_next")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("whats_new_mood_title")).assertExists()
        compose.onAllNodesWithText(sharedWords("whats_new_camp_title")).assertCountEquals(0)
    }

    @Test
    fun `Try it on the lyrics card shows the lyrics alone, so one Back comes back`() {
        lateinit var nav: Navigator
        compose.setContent {
            Shell(playing = "Music/Made up/Made-up Wren.mp3") {
                nav = LocalNavigator.current
                WhatsNewSheet(listOf(Release(19, "4.2", listOf(WhatsNewCard(strings.getValue("whats_new_lyrics_title"), strings.getValue("whats_new_lyrics_text"), R.drawable.ic_lyrics, listOf(OwnFaceColor), TryIt.LYRICS))))) {}
            }
        }
        compose.onNodeWithText(sharedWords("whats_new_try")).performClick()
        compose.waitForIdle()
        assertEquals(listOf<FullScreen>(FullScreen.FullLyrics), nav.state.views)
    }

    @Test
    fun `Next walks the cards and turns into Done on the last, which closes the sheet`() {
        var open by mutableStateOf(true)
        compose.setContent { Shell { if (open) WhatsNewSheet(listOf(newer, older)) { open = false } } }
        compose.onNodeWithText(sharedWords("whats_new_eyebrow", "4.3").uppercase()).assertExists()
        compose.onNodeWithText(sharedWords("tour_next")).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(sharedWords("whats_new_card_count", 2, 3)).assertExists()
        compose.onNodeWithText(sharedWords("whats_new_eyebrow", "4.2").uppercase()).assertExists()
        compose.onNodeWithText(sharedWords("tour_next")).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(sharedWords("whats_new_card_count", 3, 3)).assertExists()
        compose.onAllNodesWithText(sharedWords("tour_next")).assertCountEquals(0)
        compose.onNodeWithText(sharedWords("tour_done")).performClick()
        compose.waitForIdle()
        assertFalse(open)
    }

    @Test
    fun `Try it shows only with a place to try it, none on a card without one, and the player's only with a song loaded`() {
        compose.setContent { Shell { WhatsNewSheet(listOf(newer, older)) {} } }
        // Send a song here has no place: no Try it.
        compose.onAllNodesWithText(sharedWords("whats_new_try")).assertCountEquals(0)
        compose.onNodeWithText(sharedWords("tour_next")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("whats_new_try")).assertExists()
        // The player's card with nothing in KJB's player: no Try it.
        compose.onNodeWithText(sharedWords("tour_next")).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(sharedWords("whats_new_try")).assertCountEquals(0)
    }

    @Test
    fun `Try it closes the sheet and opens the player while a song is loaded`() {
        var open by mutableStateOf(true)
        lateinit var nav: Navigator
        compose.setContent {
            Shell(playing = "Music/Made up/Made-up Wren.mp3") {
                nav = LocalNavigator.current
                if (open) WhatsNewSheet(listOf(Release(19, "4.2", listOf(wren)))) { open = false }
            }
        }
        compose.onNodeWithText(sharedWords("whats_new_try")).performClick()
        compose.waitForIdle()
        assertFalse(open)
        assertEquals(listOf<FullScreen>(FullScreen.Player), nav.state.views)
    }

    @Test
    fun `Try it on Camp opens the Huddle page, and Back from it comes back where it was`() {
        lateinit var nav: Navigator
        compose.setContent {
            Shell {
                nav = LocalNavigator.current
                WhatsNewSheet(listOf(older)) {}
            }
        }
        compose.onNodeWithText(sharedWords("whats_new_try")).performClick()
        compose.waitForIdle()
        val entry = nav.state.stacks.values.flatten().single { it.page == Page.Huddle() }
        assertTrue(entry.origin != null)
    }

    @Test
    fun `Try it on Your photo opens the Huddle page at your photo and name, and Back from it comes back where it was (av1)`() {
        lateinit var nav: Navigator
        compose.setContent {
            Shell {
                nav = LocalNavigator.current
                WhatsNewSheet(listOf(Release(21, "4.3", listOf(RELEASES.single { it.versionCode == 21 }.cards.single { it.tryIt == TryIt.PHOTO })))) {}
            }
        }
        compose.onNodeWithText(sharedWords("whats_new_try")).performClick()
        compose.waitForIdle()
        val entry = nav.state.stacks.values.flatten().single { it.page == Page.Huddle(profile = true) }
        assertTrue(entry.origin != null)
        assertEquals(Page.Huddle(profile = true), nav.opened.page)
    }

    // Settings

    @Test
    fun `Settings' About row What's new opens the sheet with every release, and search finds it`() {
        val found = findSettings("new", listOf(SettingText(SettingItem.WHATS_NEW, sharedWords(SettingItem.WHATS_NEW.title), null, sharedWords(SettingsSection.ABOUT.title))))
        assertEquals(listOf(SettingItem.WHATS_NEW), found)
        assertEquals(SettingsSection.ABOUT, SettingItem.WHATS_NEW.section)
        val screen = uiSources().single { it.name == "SettingsScreen.kt" }.readText()
        val about = screen.substring(screen.indexOf("section(SettingsSection.ABOUT"), screen.indexOf("item(key = \"advanced\""))
        assertTrue(about.contains("phoneRow(SettingItem.WHATS_NEW"))
        val phone = File("src/main/java/app/lyrify/ui/AndroidSettings.kt").readText()
        assertTrue(phone.contains("SettingItem.WHATS_NEW -> ValueRow(item, stringResource(R.string.whats_new_show_line, RELEASES.first().name), first = first) { sheet = AndroidSettingsSheet.WHATS_NEW }"))
        assertTrue(phone.contains("AndroidSettingsSheet.WHATS_NEW -> WhatsNewSheet(RELEASES, close)"))
    }
}

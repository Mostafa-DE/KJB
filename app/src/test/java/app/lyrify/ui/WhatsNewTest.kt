package app.lyrify.ui

import android.graphics.Insets
import android.view.Window
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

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
        assertEquals(emptyList<Release>(), whatsNewDue(stored!!, current = 19, casting = true, listOf(older)))
        // A 4.1 phone (versionCode 18): its setup finished, nothing stored for What's new.
        val updated = SettingsJson.decode("""{"version":4,"nav":{"lastTab":"TOOLS","setupDone":true,"tourSeen":true}}""")!!.nav
        assertNull(whatsNewFirstSeen(updated.whatsNewSeen, updated.setupDone, setupShows = false, current = 19))
        assertEquals(listOf(older), whatsNewDue(updated.whatsNewSeen, current = 19, casting = true, listOf(older)))
        // A 4.1 test build installed new stored 18 itself: 4.2 shows all the same.
        assertEquals(listOf(older), whatsNewDue(18, current = 19, casting = true, listOf(older)))
    }

    @Test
    fun `seen once, it never shows again, and a release not out yet never shows by itself`() {
        assertEquals(emptyList<Release>(), whatsNewDue(19, current = 19, casting = true, listOf(older)))
        assertNull(whatsNewFirstSeen(19, setupDone = true, setupShows = false, current = 19))
        assertNull(whatsNewFirstSeen(19, setupDone = false, setupShows = true, current = 20))
        // 4.2's cards wait on a 4.1 build (18) for the release that brings them.
        assertEquals(emptyList<Release>(), whatsNewDue(0, current = 18, casting = true, listOf(older)))
    }

    @Test
    fun `a phone updated from 2_0 with both grants skips setup without having finished it, and still sees 4_2's cards`() {
        val old = SettingsJson.decode("""{"version":1,"nav":{"lastTab":"TOOLS"}}""")!!.nav
        assertFalse(setupShows(Access(notifications = true, allFiles = true), old.setupDone, was = null))
        assertNull(whatsNewFirstSeen(old.whatsNewSeen, old.setupDone, setupShows = false, current = 19))
    }

    @Test
    fun `a phone that skipped a release sees both, the newest first`() {
        assertEquals(listOf(newer, older), whatsNewDue(18, current = 20, casting = true, listOf(older, newer)))
        assertEquals(listOf(newer), whatsNewDue(19, current = 20, casting = true, listOf(older, newer)))
    }

    // TEST CHANGED: 4.7.1 is one release, 30, with the TV's card first and the five others after it.
    @Test
    fun `KJB 4_7_1's release is versionCode 30 with its six cards, and those before keep theirs`() {
        assertEquals(listOf(30, 27, 26, 25, 24, 23, 22, 21, 19), RELEASES.map { it.versionCode })
        assertEquals(listOf("4.7.1", "4.7", "4.6", "4.5", "4.4.2", "4.4.1", "4.4", "4.3", "4.2"), RELEASES.map { it.name })
        for (version in listOf(26, 27, 30)) assertEquals(version, whatsNewDue(0, version, casting = true).first().versionCode)
        val new = RELEASES.first()
        assertEquals(listOf("Take the stage on your TV", "Skip till it fits", "How far out tonight?", "The real reason", "A fresh set", "Small things, back in tune"), new.cards.map { sharedWords(it.title) })
        assertEquals(listOf(TryIt.PLAYER, TryIt.PLAYER, null, null, TryIt.FOR_YOU, null), new.cards.map { it.tryIt })
        assertEquals(
            listOf(
                "On Wi-Fi, tap the cast sign at the top, pick your TV and turn it up \uD83E\uDD18 Your phone is the remote. Works with Google Cast TVs and many others. Podcasts, audiobooks and Camps play on phones only.",
                "Autoplay follows the songs you stay with. Skip a few, stay with one, and it goes on with songs like that one. Skipping a song early isn't a dislike. KJB just gives it a rest.",
                "Familiar stays close to home. Discover heads further out, with more new and less familiar songs. Mix is the middle of the road. Pick one in Settings, Suggestions, and the songs Autoplay and Smart shuffle have lined up in your queue change with it.",
                "Why this? tells you what really brought a song up. When it has no clear reason to show, it says so. In For you, a song you haven't heard in a while may also say \"You played this 9 times, last in June\". No playing to the crowd.",
                "After about 20 songs, For you has a new set waiting. You'll find it in Insights, even when its card has left Library for the day. No need to wait for tomorrow's show.",
                "A finished audiobook stays finished. Going back right after a flick now closes a song's menu. Backups got small fixes, so make a new one after this update. Rock on \uD83E\uDD18",
            ),
            new.cards.map { sharedWords(it.text) },
        )
        // The build that ships it.
        assertEquals(30, BuildConfig.VERSION_CODE)
        assertTrue(BuildConfig.VERSION_NAME, Regex("4\\.7\\.1(-[a-z]+)?").matches(BuildConfig.VERSION_NAME))
    }

    // TEST CHANGED: the TV's card is one of six now, so a phone without one gets the five others, where it got nothing.
    @Test
    fun `a phone that can't play on a TV hears nothing of one, and gets 4_7_1's five other cards`() {
        val new = RELEASES.first()
        val others = new.copy(cards = new.cards.drop(1))
        assertEquals(listOf("Skip till it fits", "How far out tonight?", "The real reason", "A fresh set", "Small things, back in tune"), others.cards.map { sharedWords(it.title) })
        for (seen in listOf(27, 28, 29)) assertEquals("$seen", listOf(others), whatsNewDue(seen, current = 30, casting = false))
        assertEquals(listOf(others) + RELEASES.drop(1), whatsNewDue(0, current = 30, casting = false))
        assertEquals(RELEASES, whatsNewDue(0, current = 30, casting = true))
        // Every card about a TV is one of those left out, and a release of such cards alone is none there.
        assertTrue(whatsNewDue(0, current = 30, casting = false).flatMap { it.cards }.none { Regex("\\bTVs?\\b").containsMatchIn(sharedWords(it.title) + " " + sharedWords(it.text)) })
        val alone = listOf(Release(30, "4.7.1", new.cards.take(1)))
        assertEquals(emptyList<Release>(), whatsNewDue(27, current = 30, casting = false, alone))
        assertEquals(alone, whatsNewDue(27, current = 30, casting = true, alone))
    }

    @Test
    fun `KJB 4_7's release is versionCode 27 with its six cards`() {
        val next = RELEASES.single { it.versionCode == 27 }
        assertEquals(
            listOf("Every friend, any phone", "A friend sends a song?", "Who did that?", "Long titles move", "Chapters that read right", "Small things, tuned up"),
            next.cards.map { sharedWords(it.title) },
        )
        assertEquals(listOf(TryIt.HUDDLE, TryIt.HUDDLE, TryIt.HUDDLE, TryIt.PLAYER, null, null), next.cards.map { it.tryIt })
        assertEquals(
            listOf(
                "KJB plays on the other kind of phone now too. Not the same phone as your friend? Same Camp, same song, same moment. Backstage passes are few for now, so ask whoever gave you KJB. Turn it up \uD83E\uDD18",
                "With Listen first, you play it from its card. Tap Keep if it rocks, or it goes after 7 days. What KJB already saved stays. Want Always keep, or to be asked before each download? Pick it in Settings, Huddle.",
                "Someone skipped your song? Now the Camp says who. It also says who went back, jumped ahead or picked a song. The host needs KJB 4.7 for it. No hard feelings \uD83C\uDFB8",
                "A title or artist too long for the player now scrolls by, so you can read all of it. Yes, even that live version from 1987.",
                "Chapter titles that came out as boxes now read as words, and chapters missing from the end of some long audiobooks show up. A long one without any says so.",
                "Your favourites show a heart in your library and in Search. Insights sits at the top of your main pages. Lyrics over the lock screen close once you unlock your phone.",
            ),
            next.cards.map { sharedWords(it.text) },
        )
        val new = RELEASES.single { it.versionCode == 26 }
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

    // TEST CHANGED: from 27 on a phone gets the one release, where one on 27 or 28 got two.
    @Test
    fun `a phone on 4_7 sees 4_7_1's cards once, one on 4_6 4_7's after them, a new 4_7_1 install none`() {
        // 28 and 29 were test builds of 4.7.1: who saw their cards sees these too.
        for (seen in listOf(27, 28, 29)) assertEquals("$seen", RELEASES.take(1), whatsNewDue(seen, current = 30, casting = true))
        assertEquals(RELEASES.take(2), whatsNewDue(26, current = 30, casting = true))
        assertEquals(30, whatsNewFirstSeen(0, setupDone = false, setupShows = true, current = 30))
        assertEquals(emptyList<Release>(), whatsNewDue(30, current = 30, casting = true))
    }

    @Test
    fun `a build named 29 has none of 4_7_1's cards whatever it saw, and one named 30 has every release's`() {
        for (seen in 0..30) assertTrue("$seen", whatsNewDue(seen, current = 29, casting = true).none { it.versionCode == 30 })
        // Those before are there all the same, for who hasn't seen them.
        assertEquals(emptyList<Release>(), whatsNewDue(27, current = 29, casting = true))
        assertEquals(listOf(RELEASES[1]), whatsNewDue(26, current = 29, casting = true))
        assertEquals(RELEASES.drop(1), whatsNewDue(0, current = 29, casting = true))
        assertEquals(RELEASES, whatsNewDue(0, current = 30, casting = true))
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
    fun `the cards speak plainly, never of a platform or KJB's insides`() {
        val words = RELEASES.flatMap { it.cards }.flatMap { listOf(sharedWords(it.title), sharedWords(it.text)) }
        for (word in listOf("Android", "iPhone", "lane", "level", "signal", "\u2014")) {
            assertTrue(word, words.none { it.contains(word, ignoreCase = true) })
        }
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
        compose.setContent { Shell { WhatsNewHost(settings.nav.whatsNewSeen, tourSeen = true, phase, { change -> settings = change(settings) }, current = 19, casting = true) } }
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
    fun `a phone updated from 4_7 to 4_7_1 gets its six cards once`() =
        opensOnce(from = 27, to = 30, RELEASES.first().cards.map { sharedWords(it.title) })

    @Test
    fun `a phone updated from the test build 29 to 4_7_1 gets its six cards once, and the test build opens nothing`() =
        opensOnce(from = 29, to = 30, RELEASES.first().cards.map { sharedWords(it.title) })

    @Test
    fun `a phone updated from 4_7 to 4_7_1 that can't play on a TV gets the five others once`() =
        opensOnce(from = 27, to = 30, RELEASES.first().cards.drop(1).map { sharedWords(it.title) }, casting = false)

    @Test
    fun `a phone updated from 4_6 to 4_7_1 gets 4_7_1's cards and 4_7's after them, once`() =
        opensOnce(from = 26, to = 30, RELEASES.take(2).flatMap { it.cards }.map { sharedWords(it.title) })

    /** What's new on a phone updated [from] a version whose cards it saw [to] this one: [titles], one after the other, once. */
    private fun opensOnce(from: Int, to: Int, titles: List<String>, casting: Boolean = true) {
        var settings by mutableStateOf(Settings(nav = NavSettings(setupDone = true, tourSeen = true, whatsNewSeen = from)))
        var version by mutableStateOf(from)
        compose.setContent { Shell { key(version) { WhatsNewHost(settings.nav.whatsNewSeen, tourSeen = true, CampPhase.NONE, { change -> settings = change(settings) }, current = version, casting) } } }
        val skip = sharedWords("whats_new_skip")
        calm()
        compose.onAllNodesWithContentDescription(skip).assertCountEquals(0)
        version = to
        calm()
        assertEquals(to, settings.nav.whatsNewSeen)
        for ((at, title) in titles.withIndex()) {
            compose.onNodeWithText(title).assertExists()
            compose.onNodeWithContentDescription(sharedWords("whats_new_card_count", at + 1, titles.size)).assertExists()
            compose.onNodeWithText(sharedWords(if (at == titles.lastIndex) "tour_done" else "tour_next")).performClick()
            compose.waitForIdle()
        }
        calm()
        compose.onAllNodesWithContentDescription(skip).assertCountEquals(0)
        assertEquals(to, settings.nav.whatsNewSeen)
    }

    // TEST CHANGED: with five more cards in its release the sheet opens without a TV too and stays when one goes, one card less.
    @Test
    fun `the TV's card is there only on a phone that can play on one, goes where one no longer can, and never comes by itself later`() {
        var settings by mutableStateOf(Settings(nav = NavSettings(setupDone = true, tourSeen = true, whatsNewSeen = 27)))
        var casting by mutableStateOf(false)
        compose.setContent { Shell { WhatsNewHost(settings.nav.whatsNewSeen, tourSeen = true, CampPhase.NONE, { change -> settings = change(settings) }, current = 30, casting) } }
        val skip = sharedWords("whats_new_skip")
        for (can in listOf(false, true, false)) {
            casting = can
            calm()
            compose.onNodeWithText(if (can) "Take the stage on your TV" else "Skip till it fits").assertExists()
            compose.onAllNodesWithText("Take the stage on your TV").assertCountEquals(if (can) 1 else 0)
            compose.onNodeWithContentDescription(sharedWords("whats_new_card_count", 1, if (can) 6 else 5)).assertExists()
            assertEquals(30, settings.nav.whatsNewSeen)
        }
        compose.onNodeWithContentDescription(skip).performClick()
        for (can in listOf(false, true)) {
            casting = can
            calm()
            compose.onAllNodesWithContentDescription(skip).assertCountEquals(0)
        }
    }

    @Test
    fun `open on its last card, the sheet comes back on the last it still has once the TV's is gone`() {
        var settings by mutableStateOf(Settings(nav = NavSettings(setupDone = true, tourSeen = true, whatsNewSeen = 26)))
        var casting = true
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Shell { WhatsNewHost(settings.nav.whatsNewSeen, tourSeen = true, CampPhase.NONE, { change -> settings = change(settings) }, current = 30, casting) } }
        calm()
        repeat(11) {
            compose.onNodeWithText(sharedWords("tour_next")).performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithContentDescription(sharedWords("whats_new_card_count", 12, 12)).assertExists()
        casting = false
        assertEquals(null, runCatching { restoration.emulateSavedInstanceStateRestore(); calm() }.exceptionOrNull())
        compose.onNodeWithContentDescription(sharedWords("whats_new_card_count", 11, 11)).assertExists()
        // TalkBack reaches that card, and none beside it.
        val reached = listOf("Every friend, any phone", "Chapters that read right", "Small things, tuned up").filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("Small things, tuned up"), reached)
        compose.onNodeWithText(sharedWords("tour_done")).performClick()
        calm()
        compose.onAllNodesWithContentDescription(sharedWords("whats_new_skip")).assertCountEquals(0)
    }

    @Test
    fun `while the tour is still to come or showing it waits, and opens once the tour has ended`() {
        var settings by mutableStateOf(Settings(nav = NavSettings(setupDone = true)))
        val tour = Tour()
        compose.setContent {
            CompositionLocalProvider(LocalTour provides tour) {
                Shell { WhatsNewHost(settings.nav.whatsNewSeen, settings.nav.tourSeen, CampPhase.NONE, { change -> settings = change(settings) }, current = 19, casting = true) }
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
    @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `on a small phone with the largest text each of 4_7_1's and 4_7's cards can be read to its last word, in reading order`() = readsToTheEnd(fontScale = 2f)

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `on a small phone with the text as it comes each of 4_7_1's and 4_7's cards can be read to its last word, in reading order`() = readsToTheEnd(fontScale = 1f)

    @Test
    fun `4_7_1's first card names Google Cast TVs only on a phone that plays on them`() {
        var cast by mutableStateOf(true)
        compose.setContent { Shell { Google(cast) { WhatsNewSheet(RELEASES.take(1)) {} } } }
        compose.onNodeWithText("Works with Google Cast TVs and many others.", substring = true).assertExists()
        cast = false
        compose.waitForIdle()
        compose.onAllNodesWithText("Google", substring = true).assertCountEquals(0)
        compose.onNodeWithText("On Wi-Fi, tap the cast sign at the top, pick your TV and turn it up \uD83E\uDD18 Your phone is the remote. Works with many TVs. Podcasts, audiobooks and Camps play on phones only.").assertExists()
    }

    /** [content] on a phone that plays on Google Cast TVs ([cast]) or not. */
    @Composable
    private fun Google(cast: Boolean, content: @Composable () -> Unit) {
        val app = LocalUiGraph.current
        CompositionLocalProvider(LocalUiGraph provides remember(cast) { object : UiGraph by app { override val features = app.features.copy(googleTvs = cast) } }, content = content)
    }

    /** Each card turned to and scrolled to its end, between a status bar of 24 dp and a navigation bar of 48 dp. */
    private fun readsToTheEnd(fontScale: Float) {
        val cards = RELEASES.take(2).flatMap { it.cards }
        bars(compose.activity.window)
        compose.setContent { Shell(playing = "Music/Made up/Made-up Wren.mp3") { Google(cast = true) { WhatsNewSheet(RELEASES.take(2)) {} } } }
        compose.waitForIdle()
        bars(checkNotNull(ShadowDialog.getLatestDialog().window))
        compose.waitForIdle()
        val scroll = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        cards.forEachIndexed { at, card ->
            val next = sharedWords(if (at == cards.lastIndex) "tour_done" else "tour_next")
            val count = sharedWords("whats_new_card_count", at + 1, cards.size)
            val title = sharedWords(card.title)
            val text = sharedWords(card.text)
            compose.onNode(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
            val buttons = listOfNotNull(sharedWords("whats_new_try").takeIf { card.tryIt != null }, next)
            for (words in listOf(title, text) + buttons) {
                val laid = mutableListOf<TextLayoutResult>().also { compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
                assertEquals(words, fontScale, laid.layoutInput.density.fontScale)
                val widest = (0 until laid.lineCount).maxOf { laid.getLineRight(it) - laid.getLineLeft(it) }
                assertFalse("cut: $words, $widest in ${laid.size}, ${laid.didOverflowHeight}", laid.didOverflowHeight || widest > laid.size.width + 1f || (0 until laid.lineCount).any(laid::isLineEllipsized))
                // No line ends inside a word.
                for (line in 0 until laid.lineCount - 1) {
                    val end = laid.getLineEnd(line)
                    assertTrue("line $line of: $words", words[end - 1].isWhitespace() || words[end].isWhitespace())
                }
            }
            val order = listOf(compose.onNodeWithContentDescription(sharedWords("whats_new_skip")), compose.onNodeWithText(title), compose.onNodeWithText(text), compose.onNodeWithContentDescription(count)).map { it.getUnclippedBoundsInRoot() }
            assertTrue("$title: $order", order.zipWithNext().all { (above, below) -> above.bottom <= below.top })
            // Under the status bar: the sheet's gap (8 dp) and its handle (22 dp).
            assertTrue("$title: ${order.first()}", order.first().top >= 54.dp)
            val range = scroll.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue("$title: nothing to scroll", fontScale == 1f || range.maxValue() > 0f)
            scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, range.maxValue() - range.value()) }
            compose.waitForIdle()
            // Scrolled to its end, the card's last line stands over the buttons, which stay over the navigation bar.
            val button = compose.onNodeWithText(next).getUnclippedBoundsInRoot()
            val end = compose.onNodeWithText(text).getUnclippedBoundsInRoot().bottom
            assertTrue("$title: to $end, the button from ${button.top}", end <= button.top)
            assertTrue("$title: the button to ${button.bottom}", button.bottom <= 520.dp)
            compose.onNodeWithText(next).assertIsDisplayed()
            scroll.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -range.maxValue()) }
            if (at < cards.lastIndex) compose.onNodeWithText(next).performClick()
            compose.waitForIdle()
        }
    }

    /** Android's bars as a phone reports them to [window], drawn edge to edge as KJB is. */
    private fun bars(window: Window) = compose.runOnUiThread {
        compose.activity.enableEdgeToEdge()
        fun px(dp: Int) = (dp * compose.activity.resources.displayMetrics.density).toInt()
        window.decorView.setOnApplyWindowInsetsListener { view, insets ->
            view.onApplyWindowInsets(
                WindowInsets.Builder(insets)
                    .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, px(24), 0, 0))
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, px(48)))
                    .build(),
            )
        }
        window.decorView.requestApplyInsets()
    }

    @Test
    fun `Try it on each of 4_7_1's and 4_7's cards opens what the card is about, and those without a place have none`() {
        val cards = RELEASES.take(2).flatMap { it.cards }
        var card by mutableStateOf(cards.first())
        lateinit var nav: Navigator
        compose.setContent {
            key(card) {
                Shell(playing = "Music/Made up/Made-up Wren.mp3") {
                    nav = LocalNavigator.current
                    WhatsNewSheet(listOf(Release(30, "4.7.1", listOf(card)))) {}
                }
            }
        }
        val opened = cards.map {
            card = it
            compose.waitForIdle()
            val tryIt = compose.onAllNodesWithText(sharedWords("whats_new_try"))
            if (tryIt.fetchSemanticsNodes().isEmpty()) return@map null
            tryIt[0].performClick()
            compose.waitForIdle()
            nav.state.views.singleOrNull() ?: nav.opened.page
        }
        assertEquals(listOf(FullScreen.Player, FullScreen.Player, null, null, Page.ForYou, null, Page.Huddle(), Page.Huddle(), Page.Huddle(), FullScreen.Player, null, null), opened)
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
    fun `Settings has What's new in About, and search finds it`() {
        val found = findSettings("new", listOf(SettingText(SettingItem.WHATS_NEW, sharedWords(SettingItem.WHATS_NEW.title), null, sharedWords(SettingsSection.ABOUT.title))))
        assertEquals(listOf(SettingItem.WHATS_NEW), found)
        assertEquals(SettingsSection.ABOUT, SettingItem.WHATS_NEW.section)
        val screen = uiSources().single { it.name == "SettingsScreen.kt" }.readText()
        val about = screen.substring(screen.indexOf("section(SettingsSection.ABOUT"), screen.indexOf("item(key = \"advanced\""))
        assertTrue(about.contains("phoneRow(SettingItem.WHATS_NEW"))
    }
}

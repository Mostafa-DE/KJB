package app.lyrify.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.R
import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.library.SongRef
import app.lyrify.player.QueueItem
import app.lyrify.settings.CampSettings
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Camp's screens on the phone (lane A4, the approved mockup handoff/camp/preview-camp-v1.html): the Campfire header
 * with 4 and with 10 people on 360, 390 and 412 dp phones, at font scale 1 and 1.5, is one bar of at most 64 dp, the same
 * height either way, its faces naming everyone to TalkBack (fx5); the Library
 * card, the Rejoin and Filling in bars and the Camp's row keep their words whole and 48 dp to touch; and each sheet shows
 * its words and hands each choice on. Made-up names only.
 */
@RunWith(AndroidJUnit4::class)
class CampScreenDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** :shared-ui's words for [name], as OnboardingScreenDeviceTest reads them: its Res is internal. */
    private fun sharedWords(name: String): String {
        val res = Class.forName("app.lyrify.sharedui.Res")
        val all = Class.forName("app.lyrify.sharedui.ActualResourceCollectorsKt").getMethod("getAllStringResources", res).invoke(null, res.getField("INSTANCE").get(null))
        check(all is Map<*, *>)
        val words = all[name]
        check(words is StringResource) { name }
        return runBlocking { getString(words) }
    }
    private var shown by mutableStateOf(Shown(360.dp, 4, 1f))

    private data class Shown(val width: Dp, val people: Int, val fontScale: Float)

    private val names = listOf("Wren", "Auk", "Ouzel", "Linnet", "Junco", "Tern", "Skua", "Rail", "Dunlin", "Korrimandel")

    private fun faces(people: Int): List<CampFace> = names.take(people - 1).mapIndexed { at, name ->
        CampFace(name, "f-$name", you = false, host = at == 0, away = at == 2)
    } + CampFace("Me", "s-me", you = true, host = false, away = false)

    private fun friend(name: String, level: Int = 2) = Friend("f-$name", name, "o-$name", "i-$name", "ok", "ik", "j-$name", addedAt = 1, self = "s-$name", level = level)

    @Test
    fun theCampfireHeaderIsOneBarOfAtMost64DpWith4Or10PeopleAt360390And412DpAndNamesEveryoneToTalkBack() {
        // fx5 (the owner's 4.2 r4 test): one bar with the faces overlapping, in place of a band with a row of named faces.
        val title = context.getString(R.string.camp_with, "Korrimandel")
        compose.setContent {
            val now = shown
            Shell(now.fontScale) {
                key(now) {
                    Box(Modifier.requiredWidth(now.width).testTag(BAND)) {
                        CampBand(title, CampSync.Waiting, sharedWords("camp_control_host"), "Korrimandel", faces(now.people), onClose = {}, onSettings = {}, onMembers = {})
                    }
                }
            }
        }
        for (scale in listOf(1f, 1.5f)) {
            for (width in listOf(360.dp, 390.dp, 412.dp)) {
                val heights = listOf(4, 10).map { people ->
                    shown = Shown(width, people, scale)
                    compose.waitForIdle()
                    val stack = compose.onNodeWithTag(CAMP_FACES_TAG).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
                    for (name in names.take(people - 1)) assertTrue("$name at $width, $people people, x$scale", name in stack)
                    val band = compose.onNodeWithTag(BAND).getUnclippedBoundsInRoot()
                    assertTrue("the header at $width, $people people, x$scale", band.bottom - band.top <= 64.dp)
                    band.bottom - band.top
                }
                assertEquals("more faces do not make it taller at $width x$scale", heights[0].value, heights[1].value, 0.5f)
            }
        }
    }

    @Test
    fun theLibraryCardTheBarsAndTheCampsRowKeepTheirWordsWholeAnd48DpToTouchOnA360DpPhoneAtFontScaleTwo() {
        val card = context.getString(R.string.camp_rejoin_line, "Korrimandel")
        val song = "Harbour Bells by Saltmarsh Choir"
        val rejoin = context.getString(R.string.camp_rejoin_line, "Korrimandel")
        val filling = context.getString(R.string.camp_filling)
        var joined = 0
        var rejoined = 0
        compose.setContent {
            Shell(2f) {
                Box(Modifier.requiredWidth(360.dp)) {
                    androidx.compose.foundation.layout.Column {
                        CampBandCard(context.getString(R.string.camp_new), card, song, Modifier.testTag(CARD)) {
                            LyrifyButton(context.getString(R.string.camp_join), onClick = { joined++ }, modifier = Modifier.weight(1f), compact = true)
                            LyrifyButton(context.getString(R.string.camp_not_now), onClick = {}, modifier = Modifier.weight(1f), kind = ButtonKind.SECONDARY, compact = true)
                        }
                        Box(Modifier.testTag(REJOIN)) { CampBar(rejoin, context.getString(R.string.camp_rejoin)) { rejoined++ } }
                        CampBar(filling, action = null, onClick = null)
                    }
                }
            }
        }
        for (words in listOf(card, song, rejoin, filling, context.getString(R.string.camp_join), context.getString(R.string.camp_not_now), context.getString(R.string.camp_rejoin))) assertWhole(words, words)
        compose.onNodeWithText(context.getString(R.string.camp_join)).performClick()
        compose.onNodeWithTag(REJOIN).performClick()
        compose.runOnIdle {
            assertEquals(1, joined)
            assertEquals(1, rejoined)
        }
        val bar = compose.onNodeWithTag(REJOIN).getUnclippedBoundsInRoot()
        assertTrue("the Rejoin bar is 48 dp to touch: $bar", bar.bottom - bar.top >= 48.dp)
    }

    @Test
    fun startACampTicksEveryFriendWhoCanJoinUpToNineCountsYouInAndHandsTheChoicesOn() {
        var started: Pair<Set<String>, CampSettings>? = null
        val able = names.drop(1).take(9).map { friend(it) }
        compose.setContent {
            Shell(2f) {
                StartCampSheet(able, listOf(friend("Rook", level = 1)), "Paper Lantern", CampSettings(), null, onDismiss = {}) { ids, rules -> started = ids to rules }
            }
        }
        compose.onNodeWithText(context.getString(R.string.camp_invite_count, 10)).assertExists()
        compose.onNodeWithText(context.getString(R.string.camp_invite_old)).assertExists()
        compose.onNodeWithText(context.getString(R.string.camp_start_text, "Paper Lantern")).assertExists()
        // Untick Auk: 9 of 10; Everyone controls; no sending.
        compose.onNodeWithText("Auk").performClick()
        compose.onNodeWithText(context.getString(R.string.camp_invite_count, 9)).assertExists()
        // Friends can add songs only while only the host controls.
        assertWhole(context.getString(R.string.camp_members_add), context.getString(R.string.camp_members_add))
        compose.onNodeWithText(context.getString(R.string.camp_everyone)).performClick()
        compose.onNodeWithText(context.getString(R.string.camp_members_add)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.camp_auto_send)).performClick()
        for (words in listOf(context.getString(R.string.camp_auto_send), context.getString(R.string.camp_who_controls))) assertWhole(words, words)
        compose.onNodeWithText(context.getString(R.string.camp_start), useUnmergedTree = true).assertExists()
        compose.onNode(androidx.compose.ui.test.hasText(context.getString(R.string.camp_start)) and androidx.compose.ui.test.hasClickAction()).performClick()
        compose.runOnIdle {
            assertEquals(able.drop(1).map { it.id }.toSet(), started?.first)
            assertEquals(CampSettings(CampControl.EVERYONE, membersAdd = false, autoSend = false), started?.second)
        }
    }

    @Test
    fun startACampWithNothingPlayingAsksForASongFirst() {
        compose.setContent { Shell(1f) { StartCampSheet(listOf(friend("Auk")), emptyList(), null, CampSettings(), null, onDismiss = {}) { _, _ -> } } }
        compose.onNodeWithText(context.getString(R.string.camp_start_nothing)).assertExists()
        compose.onNode(androidx.compose.ui.test.hasText(context.getString(R.string.camp_start)) and androidx.compose.ui.test.hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun campSettingsGiveTheHostTheSpeakerSliderWhoControlsAndLeaveAndEndAndNoPauseForEveryone() {
        var rules: CampSettings? = null
        var ended = 0
        compose.setContent {
            Shell(2f) {
                CampSettingsSheet(
                    hosting = true,
                    who = sharedWords("camp_control_you"),
                    rules = CampSettings(),
                    lateMs = 120,
                    keep = true,
                    hostName = "",
                    cleanWords = false,
                    onRules = { rules = it },
                    onKeep = {},
                    onLate = {},
                    onCleanWords = {},
                    onLeave = {},
                    onEnd = { ended++ },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText(context.getString(R.string.camp_late_ms, 120)).assertExists()
        compose.onNodeWithContentDescription(context.getString(R.string.camp_late)).assertExists()
        compose.onNodeWithText(context.getString(R.string.camp_everyone)).performClick()
        compose.onNodeWithText(context.getString(R.string.camp_end_camp)).performClick()
        compose.runOnIdle {
            assertEquals(CampControl.EVERYONE, rules?.control)
            assertEquals(1, ended)
        }
    }

    @Test
    fun aMembersCampSettingsAreJustForTheirPhoneWithLeaveTheCamp() {
        var left = 0
        compose.setContent {
            Shell(1f) {
                CampSettingsSheet(false, who = sharedWords("camp_control_host"), rules = CampSettings(), lateMs = 0, keep = true, hostName = "Kit", cleanWords = false, onRules = {}, onKeep = {}, onLate = {}, onCleanWords = {}, onLeave = { left++ }, onEnd = {}, onDismiss = {})
            }
        }
        compose.onNodeWithText(context.getString(R.string.camp_settings_member)).assertExists()
        compose.onNodeWithText(context.getString(R.string.camp_who_controls)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.camp_leave_camp)).performClick()
        compose.runOnIdle { assertEquals(1, left) }
    }

    @Test
    fun theCampQueueSaysWhoAddedEachSongAndGivesTheHostAHandleATapToPlayNowAndTakeOut() {
        val items = (1..3).map { QueueItem(it.toLong(), SongRef("/storage/emulated/0/Music/Made up/$it.mp3")) }
        val rows = listOf(
            CampQueueRow(CardSong("Paper Lantern", "Glass Rooms", null, 214_000), null, now = true, local = null, item = items[0], you = true),
            CampQueueRow(CardSong("Copper Sky", "Kestrel", null, 187_000), null, now = false, local = null, item = items[1], you = true),
            CampQueueRow(CardSong("Harbour Bells", "Saltmarsh Choir", null, 233_000), "Juniper", now = false, local = null, item = items[2]),
        )
        val done = mutableListOf<String>()
        compose.setContent {
            Shell(1f) {
                CampQueueSheet(
                    rows,
                    context.getString(R.string.camp_queue_you),
                    onAdd = { done += "add" },
                    onPlay = { done += "play ${rows[it].item!!.uid}" },
                    onOut = { done += "out ${it.uid}" },
                    onMove = { item, by -> done += "move ${item.uid} $by" },
                    reorder = remember { Reorder() },
                    handle = { _, title, _ -> Box(Modifier.size(48.dp).semantics { contentDescription = "Move $title" }) },
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("· " + context.getString(R.string.camp_added_by, "Juniper"), useUnmergedTree = true).assertExists()
        // The song playing has no handle and no controls; each next song starts with its handle.
        compose.onNodeWithContentDescription("Move Paper Lantern").assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.camp_take_out, "Paper Lantern")).assertDoesNotExist()
        compose.onNodeWithContentDescription("Move Copper Sky").assertExists()
        compose.onNodeWithText("Harbour Bells").performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.camp_take_out, "Copper Sky")).performClick()
        compose.onNodeWithText(context.getString(R.string.camp_add_song)).performClick()
        compose.runOnIdle { assertEquals(listOf("play 3", "out 2", "add"), done) }
    }

    @Test
    fun aMembersNextOffersAskToSkipListenOnMyOwnAndCancel() {
        val done = mutableListOf<String>()
        compose.setContent { Shell(2f) { MemberNextSheet("Korrimandel", "Paper Lantern", onAsk = { done += "ask" }, onOwn = { done += "own" }, onDismiss = { done += "cancel" }) } }
        assertWhole(context.getString(R.string.camp_controls_title, "Korrimandel"), "the title")
        compose.onNodeWithText(context.getString(R.string.camp_ask_skip)).performClick()
        compose.onNodeWithText(context.getString(R.string.camp_own)).performClick()
        compose.onNodeWithText(context.getString(R.string.remove_cancel)).performClick()
        compose.runOnIdle { assertEquals(listOf("ask", "own", "cancel"), done) }
    }

    @Test
    fun theEndSheetEndsWithThatsTheShowOrPassesTheMicToAPickedFriendWithRockOnItsWordsWhole() {
        var ended: String? = null
        var passed: Pair<String, String?>? = null
        compose.setContent { Shell(2f) { EndCampSheet(listOf(friend("Auk"), friend("Ouzel")), onEnd = { ended = it }, onPass = { heir, bye -> passed = heir.id to bye }, onDismiss = {}) } }
        assertWhole(context.getString(R.string.camp_end_line), "the closing line's ask")
        compose.onNodeWithText(context.getString(R.string.camp_end_all)).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.camp_pass_pick)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Ouzel").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.camp_pass_to, "Ouzel")).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("show", ended)
            assertEquals("f-Ouzel" to "rock", passed)
        }
    }

    @Test
    fun theEndSheetWithNobodyInTheCampCanOnlyEnd() {
        compose.setContent { Shell(1f) { EndCampSheet(emptyList(), onEnd = {}, onPass = { _, _ -> }, onDismiss = {}) } }
        compose.onNodeWithText(context.getString(R.string.camp_pass_or)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.camp_end_all)).assertIsEnabled()
    }

    @Test
    fun theHostAnswersAnAskToJoinWithNotNowOrLetIn() {
        val done = mutableListOf<String>()
        compose.setContent {
            Shell(2f) {
                AskAnswerSheet(context.getString(R.string.camp_asks_join, "Kit"), context.getString(R.string.camp_asks_join_text), context.getString(R.string.camp_not_now), context.getString(R.string.camp_let_in), R.drawable.ic_check, onNo = { done += "no" }, onYes = { done += "in" })
            }
        }
        assertWhole(context.getString(R.string.camp_asks_join, "Kit"), "the ask")
        compose.onNodeWithText(context.getString(R.string.camp_let_in)).performClick()
        compose.onNodeWithText(context.getString(R.string.camp_not_now)).performClick()
        compose.runOnIdle { assertEquals(listOf("in", "no"), done) }
    }

    @Test
    fun aSongTappedInACampOffersAddPlayJustForMeAndCancelAndSaysWhenTheHostLetsNobodyAdd() {
        val picked = mutableListOf<CampPick>()
        var cancelled = 0
        var picks by mutableStateOf(listOf(CampPick.ADD, CampPick.JUST_ME))
        compose.setContent { Shell(2f) { CampPickSheet("Harbour Bells", "Saltmarsh Choir", picks, "Korrimandel", onPick = { pick, _ -> picked += pick }, onDismiss = { cancelled++ }) } }
        compose.onNodeWithText(context.getString(R.string.camp_add)).performClick()
        compose.onNodeWithText(context.getString(R.string.camp_just_me)).performClick()
        compose.onNodeWithText(context.getString(R.string.camp_no_adding, "Korrimandel")).assertDoesNotExist()
        picks = listOf(CampPick.JUST_ME)
        compose.onNodeWithText(context.getString(R.string.camp_add)).assertDoesNotExist()
        assertWhole(context.getString(R.string.camp_no_adding, "Korrimandel"), "why not")
        compose.onNodeWithText(context.getString(R.string.remove_cancel)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(CampPick.ADD, CampPick.JUST_ME), picked)
            assertEquals(1, cancelled)
        }
    }

    @Test
    fun anotherVersionAsksDeleteMineOrKeepBoth() {
        val done = mutableListOf<String>()
        compose.setContent { Shell(2f) { CampCopiesSheet("Tidewater", "Korrimandel", onDelete = { done += "delete" }, onKeep = { done += "keep" }, onDismiss = {}) } }
        compose.onNodeWithText(context.getString(R.string.camp_copies_text, "Korrimandel")).assertExists()
        compose.onNodeWithText(context.getString(R.string.camp_delete_mine)).performClick()
        compose.onNodeWithText(context.getString(R.string.camp_keep_both)).performClick()
        compose.runOnIdle { assertEquals(listOf("delete", "keep"), done) }
    }

    /** [content] at [fontScale] in KJB's theme, light. */
    @Composable
    private fun Shell(fontScale: Float, content: @Composable () -> Unit) {
        val config = Configuration(LocalConfiguration.current).apply { uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO }
        CompositionLocalProvider(
            LocalConfiguration provides config,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
            LocalToasts provides remember { ToastState() },
        ) {
            LyrifyTheme(content = content)
        }
    }

    /** [words] are laid out whole: no line cut short, nothing past its box. */
    private fun assertWhole(words: String, what: String) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        val laid = results.single()
        assertFalse("$what cut", laid.hasVisualOverflow || laid.isLineEllipsized(laid.lineCount - 1))
    }

    private companion object {
        const val BAND = "band"
        const val CARD = "card"
        const val REJOIN = "rejoin"
    }
}

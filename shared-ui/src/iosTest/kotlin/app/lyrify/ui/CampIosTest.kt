package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampKnock
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampReaction
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Messages
import app.lyrify.huddle.campLink
import app.lyrify.library.SongRef
import app.lyrify.settings.DockTab
import app.lyrify.stats.FriendName
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Camp on the iPhone (U2f): its reactions' Noto art, each on its first frame, as Skia decodes a WebP or a PNG, and a
 * Camp's recap drawing its loudest cheers with that art. Then the Camp's parts that read the graph (U2h-b): its header
 * and a friend's reaction, a host's friends asking to join, its sheet about your other version of a song, and its card
 * once it ended.
 */
@OptIn(ExperimentalTestApi::class)
class CampIosTest {
    private val own = OwnSettings()
    private val offline = OfflineGraph()

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() {
        offline.close()
        own.close()
    }

    @Test
    fun eachReactionsArtIsItsFirstFrame128PxAcross() {
        assertEquals(Messages.CAMP_REACTIONS.size, REACTION_ART.size)
        REACTION_ART.forEachIndexed { at, art ->
            val picture = assertNotNull(reactionPicture(art), Messages.CAMP_REACTIONS[at])
            assertEquals(128 to 128, picture.width to picture.height, Messages.CAMP_REACTIONS[at])
        }
    }

    @Test
    fun aReactionDrawsItsArtNotThePhonesEmoji() = runComposeUiTest {
        setContent { LyrifyTheme { Box(Modifier.testTag("fire")) { ReactionEmoji("🔥", taps = 0, size = 48.dp) } } }
        waitForIdle()
        assertTrue(onAllNodesWithText("🔥", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), "the plain emoji")
        val pixels = onNodeWithTag("fire").captureToImage().toPixelMap()
        val drawn = (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y] } }
        // Noto's flame is coloured; the ground under it is not.
        assertTrue(drawn.any { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) > 0.4f }, "the fire's colours")
    }

    @Test
    fun aCampsRecapShowsItsLoudestCheersWithTheirArt() = runComposeUiTest {
        val wren = FriendName("f-wren", "Wren", past = false)
        val recap = CampRecap("c-1", 1_000, 601_000, hosted = true, friends = mapOf(wren.id to 600_000L), sent = mapOf("🔥" to 3), received = mapOf("😂" to 1))
        setContent {
            LyrifyTheme {
                CampRecapScreen(recap, listOf(wren), library = null, favourites = emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null)
            }
        }
        waitForIdle()
        onNodeWithText("You rocked it with Wren 🤘").assertExists()
        onNodeWithText("Loudest cheers 🤘").assertExists()
        assertTrue(onAllNodesWithText("🔥", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), "the plain emoji")
    }

    @Test
    fun aReactionFloatsUnderTheCampsHeaderWithItsArt() = runComposeUiTest {
        val view = CampView(CampPhase.LISTENING, campId = "c-1", hostId = "f-wren", hostName = "Wren")
        offline.camp.putView(view)
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline) {
                LyrifyTheme {
                    Column {
                        CampHeader(view, onClose = {}, onSettings = {}, onMembers = {})
                        CampReactions(view, Modifier.size(300.dp), thump = null)
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithText("Camp with Wren").assertExists()
        // Frame by frame, so the reaction is seen before it fades. From no one the Camp knows, so no face is drawn on it.
        mainClock.autoAdvance = false
        offline.camp.putReaction(CampReaction("r-1", "🔥", at = 0))
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            onAllNodesWithTag(CAMP_REACTION_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        mainClock.advanceTimeBy(500)
        assertTrue(onAllNodesWithText("🔥", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), "the plain emoji")
        val pixels = onNodeWithTag(CAMP_REACTION_TAG, useUnmergedTree = true).captureToImage().toPixelMap()
        val drawn = (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y] } }
        assertTrue(drawn.any { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) > 0.4f }, "the fire's colours")
    }

    @Test
    fun aSecondFriendAskingToJoinIsSeenAndAnsweredOnceTheFirstIsPutAwayByTheScrim() = runComposeUiTest {
        val wren = IosShellTest.wren
        val kit = wren.copy(id = "f2", name = "Kit", outBox = "out-f2", inBox = "in-f2", joinId = "join-f2", self = "s-kit")
        val graph = OfflineGraph(state = HuddleState(name = "Auk", friends = listOf(wren, kit), self = "s-auk"))
        fun asking() = graph.camp.view.value.knocks.map { it.name }
        try {
            graph.camp.putView(CampView(CampPhase.HOSTING, campId = IosShellTest.CAMP, knocks = listOf(CampKnock(wren.id, "Wren"), CampKnock(kit.id, "Kit"))))
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides Navigator(NavState.start(DockTab.LIBRARY))) {
                    LyrifyTheme { CampHost() }
                }
            }
            waitFor(hasText("Wren asks to join"))
            waitForIdle()
            onNodeWithText("Wren asks to join").assertIsDisplayed()
            onNodeWithContentDescription("Close sheet").performClick()
            waitUntil(timeoutMillis = 5_000) { asking() == listOf("Kit") }
            waitForIdle()
            onNodeWithText("Wren asks to join").assertDoesNotExist()
            onNodeWithText("Kit asks to join").assertIsDisplayed()
            onNodeWithText("Not now").performClick()
            waitUntil(timeoutMillis = 5_000) { asking().isEmpty() }
            waitForIdle()
            onNodeWithText("Kit asks to join").assertDoesNotExist()
        } finally {
            graph.close()
        }
    }

    @Test
    fun yourOtherVersionOfACampsSongIsAskedAboutWithNoDeleteAndKeepBothSettlesIt() = runComposeUiTest {
        val scope = MainScope()
        // The host's copy saved, as I2d's song files will have it.
        val files = object : CampFiles by offline.camp.files {
            override fun playable(hash: String) = SongRef("kjb-docs:/Camp/Tide Line.mp3")
        }
        val made = Camp(campLink(offline.huddle), files, scope, ticks = { 0 }, bootMs = { 0 })
        val graph = object : UiGraph by offline {
            override val camp = made
        }
        try {
            made.putView(CampView(CampPhase.LISTENING, campId = "c-1", hostId = "f-wren", hostName = "Wren", duplicates = mapOf("h-tide" to SongRef("kjb-docs:/Music/Tide Line.mp3"))))
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides Navigator(NavState.start(DockTab.LIBRARY))) {
                    LyrifyTheme { CampHost() }
                }
            }
            waitForIdle()
            onNodeWithText("You have another version").assertExists()
            // No trash on the iPhone (design.md section 7, 40).
            onNodeWithText("Delete mine").assertDoesNotExist()
            onNodeWithText("Keep both").performClick()
            waitForIdle()
            assertEquals(emptyMap(), made.view.value.duplicates)
            onNodeWithText("You have another version").assertDoesNotExist()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun anEndedCampsCardShowsItsRecapAndNoInsights() = runComposeUiTest {
        // The iPhone has no Insights yet.
        assertTrue(runBlocking { offline.campLog.keepCamp(CampVisit("c-1", 1_000, hosted = false, endedAt = 601_000, lastSeen = 601_000)) })
        offline.camp.putView(CampView(CampPhase.ENDED, campId = "c-1", hostId = "f-wren", hostName = "Wren"))
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides offline, LocalNavigator provides Navigator(NavState.start(DockTab.LIBRARY))) {
                LyrifyTheme { CampCardHost(Modifier, start = true) }
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("See the recap").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Relive it in Insights").assertDoesNotExist()
    }
}

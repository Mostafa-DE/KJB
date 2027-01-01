package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampMoment
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampReaction
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Invites
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.campLink
import app.lyrify.library.Deleted
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.CampSettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.stats.FriendName
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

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
            CompositionLocalProvider(LocalUiGraph provides IosUiGraph) {
                LyrifyTheme {
                    CampRecapScreen(recap, listOf(wren), library = null, favourites = emptySet(), onClose = {}, onSave = { _, _ -> }, onInsights = null)
                }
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
    fun aLongNameGivesWayToWhatTheyDidInAMovesBubbleAndVoiceOverHearsItWhole() = runComposeUiTest {
        val long = CampFace("W".repeat(Invites.NAME_MAX), "f-auk", you = false, host = false, away = false)
        val skip = assertNotNull(campNote(CampMoment.Moved("c-1", "s-auk", CampAction.NEXT), "s-wren", clean = false, social = true, { long }, emptyList()))
        var note by mutableStateOf(IndexedValue(0, skip))
        mainClock.autoAdvance = false
        setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    Box(Modifier.width(360.dp)) { key(note.index) { CampBubble(note.value, tail = 100f, onReply = {}, onGone = {}) } }
                }
            }
        }
        /** The bubble's picture for [next], a second in. */
        fun drawn(next: CampNote): IntArray {
            runOnIdle { note = IndexedValue(note.index + 1, next) }
            waitForIdle()
            mainClock.advanceTimeBy(1_000)
            return onNodeWithTag(CAMP_BUBBLE_TAG, useUnmergedTree = true).captureToImage().toPixelMap().buffer
        }
        // What they did is drawn to its last sign: another there makes another picture. The name is not whole.
        assertContentEquals(drawn(skip), drawn(skip), "the same words, the same picture")
        assertFalse(drawn(skip).contentEquals(drawn(skip.copy(words = skip.words.replace("⏭", "⏮")))), "the skip's sign is drawn")
        assertFalse(drawn(skip).contentEquals(drawn(skip.copy(name = null))), "the name gives way")
        onNodeWithContentDescription(long.name + " skipped the track ⏭", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aSecondFriendAskingToJoinIsSeenAndAnsweredOnceTheFirstIsPutAwayByTheScrim() = runComposeUiTest {
        val wren = IosShellTest.wren
        val kit = wren.copy(id = "f2", name = "Kit", outBox = "out-f2", inBox = "in-f2", joinId = "join-f2", self = "s-kit")
        val graph = OfflineGraph(campServer(), HuddleState(name = "Auk", friends = listOf(wren, kit), self = "s-auk"))
        fun asking() = graph.camp.view.value.knocks.map { it.name }
        try {
            graph.camp.attach(Playing(IosShellTest.tide))
            runBlocking {
                assertTrue(graph.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
                listOf(wren, kit).forEach { graph.camp.received(it, Message.CampSignal("join-${it.id}", Clock.System.now().toEpochMilliseconds(), graph.camp.view.value.campId, CampSignalType.JOIN)) }
            }
            assertEquals(listOf("Wren", "Kit"), asking())
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides Navigator(NavState.start(DockTab.LIBRARY)), LocalLedger provides remember { mutableStateOf(LedgerState()) }) {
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
    fun yourOtherVersionOfACampsSongIsAskedAboutWithDeleteMineAndKeepBothSettlesIt() = anotherVersion { camp ->
        onNodeWithText("Delete mine").assertExists()
        onNodeWithText("Keep both").performClick()
        waitForIdle()
        assertEquals(emptyMap(), camp.view.value.duplicates)
        onNodeWithText("You have another version").assertDoesNotExist()
    }

    @Test
    fun deleteMineAsksFirstAndSettlesTheCampsSongOnlyOnceYourVersionIsDeleted() {
        val asked = mutableListOf<Song>()
        val answers = List(2) { CompletableDeferred<Deleted?>() }
        anotherVersion(deleting { songs -> asked += songs; answers[asked.size - 1].await() }) { camp ->
            fun shows(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            fun deleteMine(time: Int) {
                onNodeWithText("Delete mine").performClick()
                assertTrue(mainUntil(10.seconds) { shows("Delete “Tide Line”?") }, "no question before delete $time")
                assertEquals(time - 1, asked.size)
                onNodeWithText("Delete from phone").performClick()
                // The yes comes once the question has faded, which takes frames.
                assertTrue(mainUntil(10.seconds) { waitForIdle(); asked.size == time }, "delete $time is not made")
                assertEquals(setOf("h-tide"), camp.view.value.duplicates.keys, "settled before it is deleted")
            }
            try {
                deleteMine(1)
                answers[0].complete(null)
                assertTrue(mainUntil(10.seconds) { waitForIdle(); shows("Delete mine") }, "not asked about again after a delete that failed")
                assertEquals(setOf("h-tide"), camp.view.value.duplicates.keys, "settled by a delete that failed")

                deleteMine(2)
                answers[1].complete(Deleted(listOf(mine.ref), left = 0))
                assertTrue(mainUntil(10.seconds) { waitForIdle(); camp.view.value.duplicates.isEmpty() }, "the Camp's song is not settled")
                assertEquals(listOf(mine, mine), asked)
                assertFalse(shows("You have another version"))
            } finally {
                answers.forEach { it.complete(null) }
            }
        }
    }

    @Test
    fun cancelAtDeleteMineDeletesNothingAndLeavesTheCampsSongUnsettled() {
        val asked = mutableListOf<Song>()
        anotherVersion(deleting { songs -> asked += songs; null }) { camp ->
            fun shows(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            onNodeWithText("Delete mine").performClick()
            assertTrue(mainUntil(10.seconds) { shows("Delete “Tide Line”?") }, "no question before the delete")
            onNodeWithText("Cancel").performClick()
            assertTrue(mainUntil(10.seconds) { waitForIdle(); !shows("Delete “Tide Line”?") }, "the question stays")
            assertEquals(emptyList(), asked)
            assertEquals(setOf("h-tide"), camp.view.value.duplicates.keys, "settled by Cancel")
        }
    }

    /** The iPhone's own version of the Camp's song. */
    private val mine = Song(SongRef("kjb-docs:/Music/Tide Line.mp3"), "Tide Line", "Kit Calloway", "Harbour Glass", null, 201_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")

    /** An iPhone with [mine] in its library, whose deletes are [delete]'s. */
    private fun deleting(delete: suspend (List<Song>) -> Deleted?) = { iphone: UiGraph ->
        object : UiGraph by iphone {
            override val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(mine), Settings())))
            override val deleteSongs: suspend (List<Song>) -> Deleted? = delete
        }
    }

    /** The iPhone in Wren's Camp, whose copy of Tide Line is saved, asked about its own version of the song. */
    private fun anotherVersion(graph: (UiGraph) -> UiGraph = { it }, block: ComposeUiTest.(Camp) -> Unit) = runComposeUiTest {
        val scope = MainScope()
        // The host's copy, saved as the iPhone's song files save it.
        val files = object : CampFiles by offline.camp.files {
            override fun playable(hash: String) = SongRef("kjb-docs:/Camp/Tide Line.mp3")
        }
        val made = Camp(campLink(offline.huddle), files, scope, ticks = { 0 }, bootMs = { 0 })
        val shown = graph(object : UiGraph by offline {
            override val camp = made
        })
        try {
            made.putView(CampView(CampPhase.LISTENING, campId = "c-1", hostId = "f-wren", hostName = "Wren", duplicates = mapOf("h-tide" to mine.ref)))
            setContent {
                CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides shown, LocalNavigator provides Navigator(NavState.start(DockTab.LIBRARY)), LocalLedger provides remember { mutableStateOf(LedgerState()) }) {
                    LyrifyTheme { CampHost() }
                }
            }
            waitForIdle()
            onNodeWithText("You have another version").assertExists()
            block(made)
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

    /** A host's player with [song] on, which a Camp starts from. */
    private class Playing(private val song: CardSong) : CampPlayer {
        override suspend fun playing() = CampNow(song, "h-tide", 60_000, playing = true, next = emptyList(), queue = listOf(song to SongRef("kjb-docs:/Music/Tide Line.mp3")))
        override suspend fun copy(song: CardSong, hash: String): CampCopy? = null
        override suspend fun campSong(song: SongRef): CampSong? = null
        override fun control(action: CampAction, positionMs: Long?) = Unit
        override fun playNext(songs: List<SongRef>, play: Boolean) = Unit
        override fun endWith(songs: List<SongRef>, theirs: Set<String>) = Unit
        override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit
        override fun waitingMove(): Pair<Long, Long?>? = null
        override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit
        override fun pick(hash: String, nth: Int) = Unit
        override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
    }
}

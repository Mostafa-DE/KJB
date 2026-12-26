package app.lyrify.ui

import android.os.Looper
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import app.lyrify.Lyrify
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.downloads.Downloads
import app.lyrify.huddle.CampInvite
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardAnswer
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FakeServer
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleJson
import app.lyrify.huddle.HuddleServer
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Invite
import app.lyrify.huddle.Invites
import app.lyrify.huddle.JdbcHuddleLog
import app.lyrify.huddle.JoinAnswer
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowState
import app.lyrify.huddle.PastFriend
import app.lyrify.huddle.Received
import app.lyrify.huddle.SendAnswer
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFilesPort
import app.lyrify.huddle.Want
import app.lyrify.huddle.cardMatcher
import app.lyrify.huddle.huddleStore
import app.lyrify.huddle.tempPhotos
import app.lyrify.library.FolderSource
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.TagsRead
import app.lyrify.library.song
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import java.io.File
import java.security.SecureRandom
import java.util.Calendar
import java.util.Date
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A friend's song's sheet (fx13, the owner's redesign): one main button that says what you can do with their song, Play for
 * one you have, Get <name>'s copy for one you lack and each step of getting it, never Play along, Play it, Send back, Find
 * on YouTube or Ask <name>; "Shared between you" and "<name>'s recent plays" under it. It opens as it ends up (fx5, item
 * 16): the app keeps one matcher for friends' songs, ready before a sheet opens, and a match not known yet is never shown
 * as a song you lack. Made-up names.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class PeekSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "huddle.json") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun close() = scope.cancel()

    private val tide = song("Music/Made up/Made-up Tide.mp3", title = "Made-up Tide", artist = "Made-up Band", album = "Made-up Album", durationMs = 300_000)
    private val tideCard = CardSong("Made-up Tide", "Made-up Band", "Made-up Album", 300_000)
    private val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = Messages.LEVEL)

    /** What the sheet showed before fx13 and no longer does, in any state. */
    private val gone = listOf("Play along", "Play it", "Send back", "Find on YouTube", "Ask Wren")

    private fun state(playing: Boolean = true, friend: Friend = wren): HuddleState {
        val now = System.currentTimeMillis()
        val told = Message.Now("n-1", now - 10_000, tideCard, if (playing) NowState.PLAYING else NowState.PAUSED, 120_000)
        return HuddleState(name = "Me", self = "s-me", friends = listOf(friend), live = mapOf(friend.id to told))
    }

    private fun count(words: String): Int = compose.onAllNodes(hasText(words)).fetchSemanticsNodes().size

    private fun noneOfTheOldButtons() = gone.forEach { assertEquals(it, 0, count(it)) }

    @Test
    fun aSongYouHaveHasOnePlayButtonAndTheRowsSayWhereTheyGo() {
        compose.setContent { Shell { PeekSheet(wren, state(), cardMatcher(listOf(tide)), onPlayer = {}, onPage = {}, onSheet = {}) } }
        compose.onNodeWithText("Play").assertIsEnabled()
        noneOfTheOldButtons()
        // Neither the line on where Play along starts.
        assertEquals(0, compose.onAllNodes(hasText("where Wren is now", substring = true)).fetchSemanticsNodes().size)
        // The history's two pages, by what they hold: the cards and notes between you, and the friend's plays of a year.
        for (words in listOf("Shared between you", "Songs and notes you sent each other", "Wren's recent plays", "What Wren listened to this past year")) {
            compose.onNodeWithText(words).assertExists()
        }
        for (words in listOf("You and Wren", "What Wren played", "Every song and note between you", "Their plays of the last year")) assertEquals(words, 0, count(words))
    }

    @Test
    fun aSongYouLackOffersTheFriendsCopyAndAnOlderKjbSaysWhyNot() {
        compose.setContent { Shell { PeekSheet(wren, state(), cardMatcher(emptyList()), onPlayer = {}, onPage = {}, onSheet = {}) } }
        compose.onNodeWithText("Get Wren's copy").assertIsEnabled()
        noneOfTheOldButtons()
        assertEquals(0, count("Play"))
    }

    @Test
    fun aCopyAlreadyAskedForInTheGraphsSongFilesSaysSo() {
        val asked = Want(wren.id, tideCard, at = System.currentTimeMillis())
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val songFiles = object : SongFilesPort by app.songFiles { override val wants = MutableStateFlow(listOf(asked)) } } }) {
                PeekSheet(wren, state(), cardMatcher(emptyList()), onPlayer = {}, onPage = {}, onSheet = {})
            }
        }
        compose.onNodeWithText("Asked Wren").assertExists()
        assertEquals(0, count("Get Wren's copy"))
    }

    @Test
    fun aFriendOnAKjbBefore42GetsAButtonThatSaysTheyNeedIt() {
        val older = wren.copy(level = 1)
        compose.setContent { Shell { PeekSheet(older, state(friend = older), cardMatcher(emptyList()), onPlayer = {}, onPage = {}, onSheet = {}) } }
        compose.onNodeWithText("Wren needs KJB 4.2 to send songs").assertIsNotEnabled()
        noneOfTheOldButtons()
        assertEquals(0, count("Get Wren's copy"))
    }

    @Test
    fun theFriendsMenuSendsThemASongAndNamesTheirHistoryAsTheSheetDoes() {
        compose.setContent { Shell { FriendMenuSheet(wren, onPage = {}, onCamp = null, onSheet = {}) } }
        compose.onNodeWithText("Send Wren a song").assertExists()
        compose.onNodeWithText("Shared between you").assertExists()
        assertEquals(0, count("Find on YouTube"))
    }

    @Test
    fun theFriendsMenuSaysSinceWhenAsTheAppDidBeforeTheMove() {
        // The line before U2e: DateUtils' FORMAT_SHOW_DATE, which on a phone adds the year only for another year's day.
        // Robolectric's DateUtils reads its own clock, not today, so this year's leaves the year out by asking for it.
        val thisYear = Calendar.getInstance().apply { set(Calendar.MONTH, Calendar.JUNE); set(Calendar.DAY_OF_MONTH, 15) }.timeInMillis
        val lastYear = Calendar.getInstance().apply { add(Calendar.YEAR, -1); set(Calendar.MONTH, Calendar.JUNE); set(Calendar.DAY_OF_MONTH, 15) }.timeInMillis
        var friend by mutableStateOf(wren.copy(addedAt = thisYear, sharePlays = false))
        compose.setContent { Shell { FriendMenuSheet(friend, onPage = {}, onCamp = null, onSheet = {}) } }
        for (added in listOf(thisYear, lastYear)) {
            friend = friend.copy(addedAt = added)
            compose.waitForIdle()
            val flags = DateUtils.FORMAT_SHOW_DATE or (if (added == thisYear) DateUtils.FORMAT_NO_YEAR else 0)
            val line = "Friends since ${DateUtils.formatDateTime(compose.activity, added, flags)}"
            assertEquals(line, 1, compose.onAllNodes(hasText(line)).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun theFriendsMenuStartsACampWithThemAndAnOlderKjbSaysItNeeds44() {
        var friend by mutableStateOf(wren)
        var camp by mutableStateOf(true)
        var started = 0
        var closed = false
        compose.setContent { Shell { FriendMenuSheet(friend, onPage = {}, onCamp = { started += 1 }.takeIf { camp }, onSheet = { closed = it == null }) } }
        compose.onNodeWithText("Start a Camp with Wren").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, started)
            assertTrue(closed)
        }
        assertEquals(0, count("Needs KJB 4.4"))
        // A friend on KJB 4.3 cannot join a Camp (ss1): the row says why and does nothing.
        friend = wren.copy(level = Messages.LYRICS_LEVEL)
        compose.waitForIdle()
        compose.onNodeWithText("Start a Camp with Wren").assertIsNotEnabled().performClick()
        compose.onNodeWithText("Needs KJB 4.4").assertExists()
        compose.runOnIdle { assertEquals(1, started) }
        // In a Camp already, or outside the shell: no row.
        camp = false
        compose.waitForIdle()
        assertEquals(0, count("Start a Camp with Wren"))
    }

    @Test
    fun theHostsFaceJoinsTheirOpenCampOrAsksToAndAnInviteOnlyOneShowsNothing() {
        val camp = HuddleGraph.camp(compose.activity)
        val invite = CampInvite("Y2FtcC1vbmUtMTIzNDU2Nw", wren.id, "Wren", tideCard, System.currentTimeMillis() - 60_000, CampJoin.FREE)
        camp.putView(CampView(CampPhase.INVITED, invites = listOf(invite)))
        compose.setContent { Shell { PeekSheet(wren, state(), cardMatcher(listOf(tide)), onPlayer = {}, onPage = {}, onSheet = {}) } }
        compose.waitForIdle()
        compose.onNodeWithText("Wren's Camp").assertExists()
        compose.onNode(hasText("Join") and hasClickAction()).assertExists()
        camp.putView(CampView(CampPhase.INVITED, invites = listOf(invite.copy(join = CampJoin.ASK))))
        compose.waitForIdle()
        compose.onNode(hasText("Ask to join") and hasClickAction()).assertExists()
        assertEquals(0, count("Join"))
        camp.putView(CampView(CampPhase.INVITED, invites = listOf(invite.copy(join = CampJoin.INVITE))))
        compose.waitForIdle()
        for (words in listOf("Wren's Camp", "Join", "Ask to join")) assertEquals(words, 0, count(words))
        // The song's own button is there all along.
        compose.onNodeWithText("Play").assertExists()
        camp.putView(CampView())
    }

    @Test
    fun aHostOnAKjbBefore44ShowsItsOpenCampAsNeedingKjb44AndATapJoinsNothing() {
        // ss1: a Camp's moves start at one time on every phone, which a host before 4.4 cannot do.
        val camp = HuddleGraph.camp(compose.activity)
        val older = wren.copy(level = Messages.LYRICS_LEVEL)
        camp.putView(CampView(CampPhase.INVITED, invites = listOf(CampInvite("Y2FtcC1vbmUtMTIzNDU2Nw", older.id, "Wren", tideCard, System.currentTimeMillis() - 60_000, CampJoin.FREE))))
        compose.setContent { Shell { PeekSheet(older, state(friend = older), cardMatcher(listOf(tide)), onPlayer = {}, onPage = {}, onSheet = {}) } }
        compose.waitForIdle()
        compose.onNodeWithText("Wren's Camp").assertExists()
        // On this phone, already on 4.4, it is the host who needs it (ss1, Opus review).
        assertEquals(0, count("Needs KJB 4.4"))
        compose.onNode(hasText("Host needs KJB 4.4") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(0, count("Join"))
        assertEquals(CampPhase.INVITED, camp.view.value.phase)
        camp.putView(CampView())
    }

    @Test
    fun aMembersFaceJoinsTheOpenCampTheirNowNamesThroughItsHost() {
        val camp = HuddleGraph.camp(compose.activity)
        val id = "Y2FtcC1vbmUtMTIzNDU2Nw"
        // Kit hosts (a friend on 4.4 too); Wren, a member, plays along and says so in her now.
        camp.putView(CampView(CampPhase.INVITED, invites = listOf(CampInvite(id, "f-kit", "Kit", tideCard, System.currentTimeMillis() - 60_000, CampJoin.ASK))))
        var inCamp by mutableStateOf<String?>(id)
        compose.setContent {
            val now = System.currentTimeMillis()
            val state = state().let { it.copy(friends = it.friends + wren.copy(id = "f-kit", name = "Kit", self = "s-kit"), live = mapOf(wren.id to it.live.getValue(wren.id).copy(at = now - 10_000, openCamp = inCamp))) }
            Shell { PeekSheet(wren, state, cardMatcher(listOf(tide)), onPlayer = {}, onPage = {}, onSheet = {}) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Kit's Camp").assertExists()
        compose.onNode(hasText("Ask to join") and hasClickAction()).assertExists()
        // Her now names no Camp: nothing.
        inCamp = null
        compose.waitForIdle()
        assertEquals(0, count("Kit's Camp"))
        camp.putView(CampView())
    }

    @Test
    fun theMainButtonSaysEachStepOfGettingTheFriendsCopy() {
        val file = SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 327_680, 1, System.currentTimeMillis() + 3 * 24 * 60 * 60 * 1000L)
        fun arriving(stage: FileStage) = CopyState.File(IncomingFile(file.fileId, wren.id, tideCard, file, stage, got = 2))
        var copy by mutableStateOf<CopyState?>(CopyState.Offer)
        compose.setContent { Shell { FriendSongButton(wren, tideCard, PeekOffer.Missing, copy, onPlay = {}) } }
        for ((state, words, enabled) in listOf(
            Triple(CopyState.Offer, "Get Wren's copy", true),
            Triple(CopyState.Asked, "Asked Wren", false),
            Triple(arriving(FileStage.WAITING), "Getting the song…", false),
            Triple(arriving(FileStage.RECEIVING), "Getting the song… 40%", false),
            Triple(arriving(FileStage.SAVED), "Saved, adding to your library", false),
            Triple(CopyState.Declined, "Wren said not now", false),
            Triple(CopyState.NotHere, "Not on Wren's phone either", false),
            Triple(arriving(FileStage.FAILED), "Couldn't get it. Try again", true),
            Triple(arriving(FileStage.NO_ROOM), "No room for this song. Try again", true),
            Triple(arriving(FileStage.EXPIRED), "Ask Wren to send it again", true),
            Triple(arriving(FileStage.HELD), "Download", true),
            Triple(null, "Wren needs KJB 4.2 to send songs", false),
        )) {
            copy = state
            compose.waitForIdle()
            val button = compose.onNodeWithText(words)
            if (enabled) button.assertIsEnabled() else button.assertIsNotEnabled()
            gone.forEach { assertEquals("$state: $it", 0, count(it)) }
        }
    }

    @Test
    fun aMatchNotKnownYetShowsNoActionAndTheSheetKeepsItsHeightOnceKnown() {
        var matcher by mutableStateOf<CardMatcher?>(null)
        compose.setContent { Shell { PeekSheet(wren, state(), matcher, onPlayer = {}, onPage = {}, onSheet = {}) } }
        compose.waitForIdle()
        // Not known: neither Play nor anything for a song you lack, as if the song were missing.
        for (words in listOf("Play", "Get Wren's copy", "Wren needs KJB 4.2 to send songs")) assertEquals(words, 0, count(words))
        val before = compose.onNodeWithText("Wren").getBoundsInRoot().top
        matcher = cardMatcher(listOf(tide))
        compose.waitForIdle()
        compose.onNodeWithText("Play").assertExists()
        // The owner's 4.2 r4 sheet grew by some 120 px once the match came.
        assertEquals(before.value, compose.onNodeWithText("Wren").getBoundsInRoot().top.value, 1f)
    }

    @Test
    fun oneMatcherServesEverySheetAndTheFirstFrameHasItOnceItIsReady() {
        val activity = compose.activity
        assertSame(HuddleGraph.matcher(activity), HuddleGraph.matcher(activity))
        // The app's one matcher, ready before the sheet: a state of the test's own, put in its place for this test only,
        // as Robolectric's library may never be read (and its readiness raced the check before). The first frame holds
        // that very matcher, with no build of its own. Before it is ready a sheet shows a blank button:
        // aMatchNotKnownYetShowsNoAction..., on its own state.
        val ready = cardMatcher(listOf(tide))
        val kept = HuddleGraph.putMatcher(MutableStateFlow(ready))
        try {
            val first = mutableListOf<CardMatcher?>()
            compose.setContent {
                val got = rememberCardMatcher()
                if (first.isEmpty()) first += got
            }
            compose.waitForIdle()
            assertSame(ready, first.single())
        } finally {
            HuddleGraph.putMatcher(kept)
        }
    }

    @Test
    fun playPlaysAlongInTheFriendsOneQueueThroughTheGraphsPlayer() {
        // u-plan.md U2e: a friend's song plays on UiGraph's player, so the iPhone's sheet plays on its own.
        val along = mutableListOf<Triple<SongRef, Long, QueueSource>>()
        var shown = 0
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val player = object : PlayerUiPort by app.player { override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) { along += Triple(song, positionMs, source) } } } }) {
                PeekSheet(wren, state(), cardMatcher(listOf(tide)), onPlayer = { shown += 1 }, onPage = {}, onSheet = {})
            }
        }
        // Caught: Robolectric's own player cannot start its service, so a play that skips the graph fails by assertion.
        runCatching {
            compose.onNodeWithText("Play").performClick()
            compose.waitForIdle()
        }
        assertEquals(listOf(Triple(tide.ref, 0L, QueueSource(SourceKind.HUDDLE, "friend:f-wren", "Wren"))), along)
        assertEquals(1, shown)
    }

    @Test
    fun isThisTheSongsYesAndNoAreKeptThroughTheGraph() {
        // u-plan.md U2e: the answer is kept for good through UiGraph (Android's Downloads memory, item 142).
        val other = song("Music/Made up/Made-up Tide (live).mp3", title = "Made-up Tide", artist = "Made-up Band", album = "Made-up Live", durationMs = 300_000)
        val answers = mutableListOf<Triple<CardSong, String, Boolean>>()
        var round by mutableStateOf(0)
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override fun answerDownload(song: CardSong, path: String, yes: Boolean) { answers += Triple(song, path, yes) } } }) {
                key(round) { PeekSheet(wren, state(), cardMatcher(listOf(other)), onPlayer = {}, onPage = {}, onSheet = {}) }
            }
        }
        compose.onNodeWithText("Is this the song?").assertExists()
        compose.onNodeWithText("Yes").performClick()
        compose.runOnIdle { round += 1 }
        compose.onNodeWithText("No").performClick()
        compose.runOnIdle { assertEquals(listOf(Triple(tideCard, other.path, true), Triple(tideCard, other.path, false)), answers) }
    }

    /** huddle.json ([at]) holding [text], read on the thread that asks: no test waits for it. */
    private fun huddleFiles(text: String, at: File = file): HuddleFiles {
        at.writeText(text)
        return HuddleFiles(huddleStore(at, folder.root, scope, { 1L }) {}) {}
    }

    /** It can be read when KJB comes to the front again, with Wren in it. */
    private fun readAgain(at: File = file) {
        at.writeText(HuddleJson.encode(HuddleState(name = "Me", self = "s-me", friends = listOf(wren))))
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
    }

    @Composable
    private fun OnHuddle(files: HuddleFiles, log: JdbcHuddleLog = JdbcHuddleLog(), toasts: ToastState = remember { ToastState() }, server: HuddleServer = remember { FakeServer() }, content: @Composable () -> Unit) {
        val kept = remember {
            Huddle(files, server, "kjb-huddle.up.railway.app", listOf("kjb-huddle.up.railway.app"), { 0L }, SecureRandom(), scope, log, photos = tempPhotos(), opens = { true })
        }
        Shell(graph = { app -> object : UiGraph by app { override val huddle: Huddle get() = kept } }, toasts = toasts) {
            CompositionLocalProvider(LocalLedger provides remember { mutableStateOf(LedgerState()) }, content = content)
        }
    }

    /** The page with [sheet] asked for over it, Huddle on [files]. */
    @Composable
    private fun SheetOver(files: HuddleFiles, sheet: HuddleSheet?, onTap: () -> Unit = {}, onBack: () -> Unit = {}, onSheet: (HuddleSheet?) -> Unit) {
        OnHuddle(files) {
            BackHandler(onBack = onBack)
            LyrifyButton("The page", onClick = onTap)
            HuddleSheetsHost(sheet, remember { mutableStateOf(LedgerState()) }, onPlayer = {}, onPage = {}, onSheet = onSheet)
        }
    }

    /** [HuddleState.self] alone would pass this too: [aFriendsSheetClosesWhenHuddleStartedOver] is the one that needs [HuddleState.standIn]. */
    @Test
    fun aFriendsSheetWaitsUnseenWhileTheHuddleCannotBeReadAndClosesOnceTheyAreGone() {
        // A newer KJB's: it can't be read, and is left as it is.
        val files = huddleFiles("""{"schemaVersion":99}""")
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.Menu(wren.id))
        var taps = 0
        var backs = 0
        compose.setContent { SheetOver(files, sheet, onTap = { taps++ }, onBack = { backs++ }) { sheet = it } }
        // No window over the page, whose taps and Back are its own.
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodes(isRoot()).fetchSemanticsNodes().size)
        compose.onNodeWithText("The page").performClick()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(HuddleSheet.Menu(wren.id), sheet) }
        assertEquals(1 to 1, taps to backs)
        // Read, the sheet is there.
        readAgain()
        compose.waitForIdle()
        assertEquals(1, count("Rename"))
        // Wren, the only friend, really gone: a past friend, whose sheet closes all the same.
        runBlocking { assertTrue(files.change { it.copy(friends = emptyList(), past = listOf(PastFriend(wren.id, "Wren", leftAt = 1))) }) }
        compose.runOnIdle { assertNull(sheet) }
    }

    @Test
    fun aFriendsSheetClosesWhenHuddleStartedOver() {
        // Copied aside and started over: read, empty, and not yet anybody (no [HuddleState.self]).
        val files = huddleFiles("{ not a huddle")
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.Menu(wren.id))
        compose.setContent { SheetOver(files, sheet) { sheet = it } }
        runCatching { compose.waitUntil(5_000) { sheet == null } }
        compose.runOnIdle { assertNull(sheet) }
        assertTrue(files.readable)
    }

    @Test
    fun aCardOpenFromAFriendWaitsUnseenWhileTheHuddleCannotBeReadAndClosesOnceTheyAreGone() {
        // Its page restored with it open, while a newer KJB's huddle.json can't be read.
        val files = huddleFiles("""{"schemaVersion":99}""")
        val log = JdbcHuddleLog()
        runBlocking { assertTrue(log.keep(listOf(Received("c-tide", wren.id, 1, Card(CardKind.SONG, listOf(tideCard)))), playsFrom = 0)) }
        fun seen() = (runBlocking { log.card("c-tide") } as Received).opened
        var closed = 0
        compose.setContent { OnHuddle(files, log) { ReceivedHost("c-tide", onPlayer = {}, onSendBack = {}) { closed++ } } }
        // Not on screen, it is still New.
        runCatching { compose.waitUntil(5_000) { seen() } }
        assertFalse("opened before it is on screen", seen())
        assertEquals("closed", 0, closed)
        assertEquals(1, compose.onAllNodes(isRoot()).fetchSemanticsNodes().size)
        readAgain()
        runCatching { compose.waitUntil(5_000) { count("Made-up Tide") > 0 } }
        assertTrue("shown", count("Made-up Tide") > 0)
        runCatching { compose.waitUntil(5_000) { seen() } }
        assertTrue("opened", seen())
        assertEquals("closed", 0, closed)
        runBlocking { assertTrue(files.change { it.copy(friends = emptyList()) }) }
        runCatching { compose.waitUntil(5_000) { closed > 0 } }
        compose.runOnIdle { assertEquals("closed", 1, closed) }
    }

    @Test
    fun aCardOpenFromAFriendClosesWhenHuddleStartedOver() {
        // Read, empty, and not yet anybody, as in [aFriendsSheetClosesWhenHuddleStartedOver].
        val files = huddleFiles("{ not a huddle")
        val log = JdbcHuddleLog()
        runBlocking { assertTrue(log.keep(listOf(Received("c-tide", wren.id, 1, Card(CardKind.SONG, listOf(tideCard)))), playsFrom = 0)) }
        var closed = 0
        compose.setContent { OnHuddle(files, log) { ReceivedHost("c-tide", onPlayer = {}, onSendBack = {}) { closed++ } } }
        runCatching { compose.waitUntil(5_000) { closed > 0 } }
        compose.runOnIdle { assertEquals("closed", 1, closed) }
        assertTrue(files.readable)
    }

    @Test
    fun aFriendsPagesSayTheyAreGoneOnlyOnceTheHuddleIsRead() {
        // A notification opens the one, a restored screen either, while a newer KJB's huddle.json can't be read. Both stay
        // open through it all, so the page that waited is the one that shows them.
        val files = huddleFiles("""{"schemaVersion":99}""")
        compose.setContent {
            OnHuddle(files) {
                Column { listOf(Page.HuddleThread(wren.id), Page.HuddlePlays(wren.id)).forEach { page -> Box(Modifier.weight(1f)) { HuddleHistoryPage(page) } } }
            }
        }
        // Their titles, how many say it, and how many draw a list (whose words would name nobody).
        fun shown(): Triple<List<String>, Int, Int> = Triple(
            listOf("You and Wren", "Wren's recent plays").filter { count(it) > 0 },
            count("No longer friends"),
            compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size,
        )
        fun shows(told: Triple<List<String>, Int, Int>) {
            runCatching { compose.waitUntil(5_000) { shown() == told } }
            assertEquals(told, shown())
        }
        compose.waitForIdle()
        shows(Triple(emptyList(), 0, 0))
        readAgain()
        shows(Triple(listOf("You and Wren", "Wren's recent plays"), 0, 2))
        runBlocking { assertTrue(files.change { it.copy(friends = emptyList()) }) }
        shows(Triple(emptyList(), 2, 0))
        // Huddle started over: read, empty, and not yet anybody (no [HuddleState.self]).
        runBlocking { assertTrue(files.change { HuddleState() }) }
        compose.waitForIdle()
        shows(Triple(emptyList(), 2, 0))
    }

    @Test
    fun pastFriendsSayThereAreNoneOnlyOnceTheHuddleIsRead() {
        val files = huddleFiles("""{"schemaVersion":99}""")
        compose.setContent { OnHuddle(files) { HuddleHistoryPage(Page.HuddlePast) } }
        compose.waitForIdle()
        assertEquals(0, count("No past friends"))
        readAgain()
        runCatching { compose.waitUntil(5_000) { count("No past friends") > 0 } }
        assertEquals(1, count("No past friends"))
        runBlocking { assertTrue(files.change { it.copy(past = listOf(PastFriend("f-auk", "Auk", leftAt = 1))) }) }
        // A row says its words as one (NavRow), not as text.
        fun auks() = compose.onAllNodes(hasContentDescription("Auk", substring = true)).fetchSemanticsNodes().size
        runCatching { compose.waitUntil(5_000) { auks() > 0 } }
        assertEquals("Auk", 1, auks())
        assertEquals(0, count("No past friends"))
    }

    @Test
    fun theSenderPickedInSentToYouIsKeptWhileTheHuddleCannotBeRead() {
        val log = JdbcHuddleLog()
        runBlocking { assertTrue(log.keep(listOf(Received("c-tide", wren.id, 1, Card(CardKind.SONG, listOf(tideCard)))), playsFrom = 0)) }
        var files = huddleFiles(HuddleJson.encode(HuddleState(name = "Me", self = "s-me", friends = listOf(wren))))
        val restored = StateRestorationTester(compose)
        var unread = false
        restored.setContent {
            OnHuddle(files, log) {
                val state = rememberHuddleState()
                SideEffect { unread = state?.standIn == true }
                HuddleHistoryPage(Page.HuddleCards)
            }
        }
        fun from(name: String) = compose.onAllNodes(hasContentDescription(sharedWords("huddle_cards_from", name)))
        fun waits(done: () -> Boolean) = runCatching { compose.waitUntil(5_000, done) }
        waits { from("Everyone").fetchSemanticsNodes().isNotEmpty() }
        from("Everyone")[0].performSemanticsAction(SemanticsActions.OnClick)
        val wrens = hasText("Wren") and hasClickAction() and isSelectable()
        waits { compose.onAllNodes(wrens).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(wrens).performSemanticsAction(SemanticsActions.OnClick)
        waits { from("Wren").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("picked", from("Wren").fetchSemanticsNodes().isNotEmpty())
        fun counts(words: String) = compose.onAllNodes(hasText(words, substring = true) or hasContentDescription(words, substring = true)).fetchSemanticsNodes().size
        assertTrue("one card", counts("1 card") > 0)
        // KJB opens again on the page, its huddle.json a newer KJB's by now.
        val newer = File(folder.root, "newer.json")
        files = huddleFiles("""{"schemaVersion":99}""", newer)
        restored.emulateSavedInstanceStateRestore()
        waits { unread }
        compose.runOnIdle { assertTrue("drawn while it can't be read", unread) }
        assertEquals("cards counted while it can't be read", 0 to 0, counts("0 cards") to counts("1 card"))
        readAgain(newer)
        waits { from("Wren").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("kept", from("Wren").fetchSemanticsNodes().isNotEmpty())
    }

    /** [content] asks nobody's name while huddle.json can't be read, shows [read] and still asks none once it is, and asks a new person's. */
    private fun onlyANewPersonIsAskedForAName(read: SemanticsMatcher, content: @Composable () -> Unit) {
        val files = huddleFiles("""{"schemaVersion":99}""")
        compose.setContent { OnHuddle(files, content = content) }
        fun asked() = compose.onAllNodes(hasText(sharedWords("huddle_name_title")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        fun shown() = compose.onAllNodes(read).fetchSemanticsNodes().isNotEmpty()
        compose.waitForIdle()
        assertFalse("asked while it can't be read", asked())
        readAgain()
        runCatching { compose.waitUntil(5_000) { shown() } }
        assertTrue("read", shown())
        assertFalse("asked again", asked())
        // The name kept is still there, and no friend was told another.
        runBlocking { files.state.first() }.let { assertEquals("Me" to 0, it.name to it.outbox.size) }
        runBlocking { assertTrue(files.change { HuddleState() }) }
        runCatching { compose.waitUntil(5_000) { asked() } }
        assertTrue("a new person is asked", asked())
    }

    @Test
    fun theHuddlePageAsksNoNameWhileTheHuddleCannotBeRead() = onlyANewPersonIsAskedForAName(hasText("Me")) { HuddlePage(onBack = {}) }

    @Test
    fun sendToAFriendAsksNoNameWhileTheHuddleCannotBeRead() =
        onlyANewPersonIsAskedForAName(hasContentDescription(sharedWords("huddle_send_to", "Wren"))) { SendToFriendSheet(listOf(tide), CardKind.SONG, null, onDismiss = {}) }

    private fun inviteLink(from: String) = SecureRandom().let { random ->
        Invites.link("kjb-huddle.up.railway.app", Invite(HuddleCrypto.keyPair(random).public, ByteArray(Invites.TOKEN_BYTES) { it.toByte() }, from, null), random)
    }

    @Test
    fun anInviteAsksNoNameWhileTheHuddleCannotBeRead() {
        val link = inviteLink("Kit")
        onlyANewPersonIsAskedForAName(hasText(sharedWords("huddle_accept_title", "Kit"))) { AcceptInviteSheet(link, onDismiss = {}, onPlay = {}) }
    }

    /** Waits up to 5 s for [words], or for none of them ([there] false); then an assertion. */
    private fun waits(words: String, there: Boolean = true) {
        runCatching { compose.waitUntil(5_000) { (count(words) > 0) == there } }
        assertEquals(words, there, count(words) > 0)
    }

    /** An invite link KJB was opened with, as MainActivity hands it to HuddleHost and lets it go. */
    private var opened by mutableStateOf<String?>(null)

    @Composable
    private fun Host() = HuddleHost(opened, onInviteTaken = { opened = null }, onPlayer = {}, ledger = LedgerState())

    @Test
    fun anInviteThatOpenedKjbWaitsWhileTheHuddleCannotBeReadAndShowsOnceItIs() {
        val files = huddleFiles("""{"schemaVersion":99}""")
        // Its 3 s could end before the huddle is read again: on a phone set to keep messages, it is there to be seen.
        val toasts = ToastState(object : AccessibilityManager {
            override fun calculateRecommendedTimeoutMillis(originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean) = 3_600_000L
        })
        opened = inviteLink("Kit")
        compose.setContent {
            OnHuddle(files, toasts = toasts) {
                // The shell's, under the sheet.
                ToastSlot()
                Host()
            }
        }
        runCatching { compose.waitUntil(5_000) { opened == null } }
        assertNull("taken", opened)
        runCatching { compose.waitUntil(10_000) { count("Couldn't read Huddle") > 0 } }
        assertEquals("Couldn't read Huddle", toasts.current?.toast?.text)
        assertEquals("shown by the shell", 1, count("Couldn't read Huddle"))
        assertEquals(0, count(sharedWords("huddle_accept_title", "Kit")))
        readAgain()
        waits(sharedWords("huddle_accept_title", "Kit"))
        fun inTheSheet() = compose.onAllNodes(hasText("Couldn't read Huddle") and hasAnyAncestor(hasAnyDescendant(hasText(sharedWords("huddle_accept_title", "Kit"))))).fetchSemanticsNodes().size
        runCatching { compose.waitUntil(5_000) { inTheSheet() > 0 } }
        assertEquals("still said as the sheet comes, now by the sheet's own slot", 1, inTheSheet())
    }

    @Test
    fun theSameInviteOpenedAgainIsOneSheetAndShowsAgainAfterNotNow() {
        val files = huddleFiles(HuddleJson.encode(HuddleState(name = "Me", self = "s-me")))
        val link = inviteLink("Kit")
        val title = sharedWords("huddle_accept_title", "Kit")
        opened = link
        compose.setContent { OnHuddle(files) { Host() } }
        waits(title)
        compose.runOnIdle { opened = link }
        compose.waitForIdle()
        assertEquals(null to 1, opened to count(title))
        compose.onNodeWithText(sharedWords("huddle_not_now")).performClick()
        waits(title, there = false)
        compose.runOnIdle { opened = link }
        waits(title)
    }

    @Test
    fun anInviteOpenedOverAnotherOnesAnswerShowsNothingOfIt() {
        val files = huddleFiles(HuddleJson.encode(HuddleState(name = "Me", self = "s-me")))
        opened = inviteLink("Kit")
        compose.setContent { OnHuddle(files) { Host() } }
        waits(sharedWords("huddle_accept_title", "Kit"))
        // Huddle's server has no such invite any more.
        compose.onNodeWithText(sharedWords("huddle_join")).performClick()
        waits(sharedWords("huddle_accept_expired", "Kit"))
        compose.runOnIdle { opened = inviteLink("Rook") }
        waits(sharedWords("huddle_accept_title", "Rook"))
        assertEquals("Kit's answer under Rook's name", 0, count(sharedWords("huddle_accept_expired", "Rook")))
        assertEquals("Join", 1, count(sharedWords("huddle_join")))
    }

    @Test
    fun aJoinThatEndsAfterAnotherInviteOpenedLeavesThatOneOpen() {
        val files = huddleFiles(HuddleJson.encode(HuddleState(name = "Me", self = "s-me")))
        val first = inviteLink("Kit")
        val kits = FakeServer()
        runBlocking { checkNotNull(Invites.parse(first, listOf("kjb-huddle.up.railway.app"))).let { assertTrue(kits.createInvite(Invites.joinId(it.token, it.publicKey), "o-kit")) } }
        val answer = CompletableDeferred<Unit>()
        val server = object : HuddleServer by kits {
            override suspend fun acceptInvite(invite: String, data: String): JoinAnswer = answer.await().let { kits.acceptInvite(invite, data) }
        }
        opened = first
        compose.setContent { OnHuddle(files, server = server) { Host() } }
        waits(sharedWords("huddle_accept_title", "Kit"))
        compose.onNodeWithText(sharedWords("huddle_join")).performClick()
        compose.runOnIdle { opened = inviteLink("Rook") }
        waits(sharedWords("huddle_accept_title", "Rook"))
        answer.complete(Unit)
        runCatching { compose.waitUntil(5_000) { runBlocking { files.state.first() }.friends.isNotEmpty() } }
        assertEquals(listOf("Kit"), runBlocking { files.state.first() }.friends.map { it.name })
        compose.waitForIdle()
        assertEquals("Rook's invite", 1, count(sharedWords("huddle_accept_title", "Rook")))
    }

    @Test
    fun anInviteShowsOverAFriendsMenuWhichStaysOnceItIsPutAway() {
        val files = huddleFiles(HuddleJson.encode(HuddleState(name = "Me", self = "s-me", friends = listOf(wren))))
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.Menu(wren.id))
        compose.setContent {
            OnHuddle(files) {
                HuddleSheetsHost(sheet, remember { mutableStateOf(LedgerState()) }, onPlayer = {}, onPage = {}) { sheet = it }
                Host()
            }
        }
        val menu = sharedWords("huddle_remove")
        waits(menu)
        compose.runOnIdle { opened = inviteLink("Kit") }
        waits(sharedWords("huddle_accept_title", "Kit"))
        compose.onNodeWithText(sharedWords("huddle_not_now")).performClick()
        waits(sharedWords("huddle_accept_title", "Kit"), there = false)
        assertEquals(1, count(menu))
    }

    @Test
    fun sendToAFriendSaysSoAndClosesWhileTheHuddleCannotBeRead() {
        val files = huddleFiles("""{"schemaVersion":99}""")
        val toasts = ToastState()
        var sending by mutableStateOf(true)
        compose.setContent { OnHuddle(files, toasts = toasts) { if (sending) SendToFriendSheet(listOf(tide), CardKind.SONG, null, onDismiss = { sending = false }) } }
        runCatching { compose.waitUntil(5_000) { toasts.current != null } }
        assertEquals("Couldn't read Huddle", toasts.current?.toast?.text)
        compose.runOnIdle { assertFalse("closed", sending) }
    }

    @Test
    fun theHuddlePageSaysSoWhileTheHuddleCannotBeReadAndShowsItOnceItIs() {
        val files = huddleFiles("""{"schemaVersion":99}""")
        compose.setContent { OnHuddle(files) { HuddlePage(onBack = {}) } }
        waits("Couldn't read Huddle")
        readAgain()
        waits("Me")
        assertEquals(0, count("Couldn't read Huddle"))
    }

    @Test
    fun theHistoryPagesSaySoWhileTheHuddleCannotBeReadAndShowTheirsOnceItIs() {
        val files = huddleFiles("""{"schemaVersion":99}""")
        val pages = listOf(Page.HuddleThread(wren.id) to "You and Wren", Page.HuddlePlays(wren.id) to "Wren's recent plays", Page.HuddleCards to sharedWords("huddle_cards_empty"), Page.HuddlePast to "No past friends")
        var page by mutableStateOf<Page.HuddlePages>(Page.HuddlePast)
        compose.setContent { OnHuddle(files) { key(page) { HuddleHistoryPage(page) } } }
        // Whether each says it, and shows its own.
        fun says(told: Pair<Boolean, Boolean>) = pages.forEach { (to, own) ->
            compose.runOnIdle { page = to }
            fun shown() = (count("Couldn't read Huddle") > 0) to (count(own) > 0)
            runCatching { compose.waitUntil(5_000) { shown() == told } }
            assertEquals("$to", told, shown())
        }
        says(true to false)
        readAgain()
        says(false to true)
    }

    @Test
    fun aNameIsNotWrittenOverAHuddleThatCannotBeRead() {
        val newer = """{"schemaVersion":99,"name":"Me"}"""
        val files = huddleFiles(newer)
        assertFalse(runBlocking { files.change { it.copy(name = "Kit") } })
        assertEquals(newer, file.readText())
    }

    @Test
    fun sendWrenASongPicksItInTheSongPicker() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) } }
        val ledger = LedgerState(entries = mapOf(tide.path to LedgerEntry(tide.path, "Made-up Tide", "Made-up Band", durationMs = 300_000, status = LyricsStatus.SYNCED, updatedAt = 0)))
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.SendTo(wren.id))
        // The phone's own library is empty here, and once it is read the song picked would not be in it.
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val library = MutableStateFlow(LibraryState.Ready(Library.of(listOf(tide), Settings()))) } }) {
                HuddleSheetsHost(sheet, remember { mutableStateOf(ledger) }, onPlayer = {}, onPage = {}) { sheet = it }
            }
        }
        runCatching { compose.waitUntil(5_000) { count("Made-up Tide") > 0 } }
        compose.onNodeWithText("Made-up Tide").performClick()
        compose.runOnIdle { assertEquals(HuddleSheet.SendTo(wren.id, tide.path), sheet) }
    }

    @Test
    fun onAPhoneWithNoLedgerSendWrenASongPicksTheLibrarysFile() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) } }
        // The same title in another folder: the file's place says which one goes.
        val other = song("Music/Other/Made-up Tide.mp3", title = "Made-up Tide", artist = "Auk", durationMs = 300_000)
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.SendTo(wren.id))
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val features = app.features.copy(otherPlayers = false)
                    override val library = MutableStateFlow(LibraryState.Ready(Library.of(listOf(tide, other), Settings())))
                }
            }) { HuddleSheetsHost(sheet, remember { mutableStateOf(LedgerState()) }, onPlayer = {}, onPage = {}) { sheet = it } }
        }
        runCatching { compose.waitUntil(5_000) { count("Auk") > 0 } }
        compose.onNodeWithText("Auk").performClick()
        compose.runOnIdle { assertEquals(HuddleSheet.SendTo(wren.id, other.path), sheet) }
    }

    @Test
    fun aSongPickedOnTheIPhoneIsStillFoundOnceIosMovesKjbsFolder() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) } }
        val files = FileSystem.SYSTEM
        val base = compose.activity.cacheDir.path.toPath()
        val file = "Music/Made-up Tide.mp3"
        files.createDirectories(base / "before" / "Music")
        files.write(base / "before" / file) { write(ByteArray(3)) }
        fun source(root: String) = FolderSource(files, base / root, { _, song, _ -> TagsRead.Read(song.copy(durationMs = 300_000)) }, emptyFlow())
        fun read(root: String) = LibraryState.Ready(Library.of((source(root).read() as SongsRead.Songs).songs, Settings()))
        val folder = MutableStateFlow(read("before"))
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.SendTo(wren.id))
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val features = app.features.copy(otherPlayers = false)
                    override val library = folder
                }
            }) { HuddleSheetsHost(sheet, remember { mutableStateOf(LedgerState()) }, onPlayer = {}, onPage = {}) { sheet = it } }
        }
        runCatching { compose.waitUntil(5_000) { count("Made-up Tide") > 0 } }
        compose.onNodeWithText("Made-up Tide").performClick()
        val picked = compose.runOnIdle { checkNotNull((sheet as HuddleSheet.SendTo).song) }
        files.atomicMove(base / "before", base / "after")
        folder.value = read("after")
        val song = checkNotNull(folder.value.library.song(picked))
        assertEquals(base / "after" / file, source("after").fileOf(song.ref))
        // Send to stays on it; the picker would be back if the library had no such song.
        compose.waitForIdle()
        assertEquals(0, count("Search songs or artists"))
        assertEquals(HuddleSheet.SendTo(wren.id, picked), sheet)
    }

    @Test
    fun aSongSentToWrenWithItsFileGoesThroughTheGraphsSongFilesOnceItsToastGoes() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) } }
        val sent = mutableListOf<Pair<String, List<String>>>()
        val toasts = ToastState()
        compose.setContent {
            Shell(toasts = toasts, graph = { app ->
                object : UiGraph by app {
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override suspend fun send(song: Song, friendIds: List<String>, note: String?): SendAnswer = SendAnswer.SENT.also { sent += song.path to friendIds }
                    }
                }
            }) {
                SendToFriendSheet(listOf(tide), CardKind.SONG, null, onDismiss = {})
            }
        }
        // The row's description replaces its words for TalkBack.
        val row = hasContentDescription(sharedWords("huddle_send_to", "Wren"))
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNode(row).performSemanticsAction(SemanticsActions.OnClick)
        runCatching { compose.waitUntil(5_000) { toasts.current != null } }
        assertEquals(sharedWords("huddle_sent", "Wren"), toasts.current?.toast?.text)
        compose.runOnIdle { toasts.current?.dismiss() }
        runCatching {
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                sent.isNotEmpty()
            }
        }
        assertEquals(listOf(tide.path to listOf(wren.id)), sent)
        // The file's note was seen with it, so the switch's note shows no more.
        assertTrue(runBlocking { Lyrify.settings(compose.activity).settings.first().huddle.sendNoteSeen })
    }

    @Test
    fun sendToSaysTheFilesSizeAsTheAppDidBeforeTheMove() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) } }
        val big = tide.copy(sizeBytes = 5_400_000)
        compose.setContent { Shell { SendToFriendSheet(listOf(big), CardKind.SONG, null, onDismiss = {}) } }
        val row = "Send the song file too (${Formatter.formatShortFileSize(compose.activity, big.sizeBytes)})"
        runCatching { compose.waitUntil(5_000) { count(row) > 0 } }
        assertEquals(row, 1, count(row))
    }

    @Test
    fun sendToOffersNoFileOfAFormatThatNeverGoes() {
        val old = wren.copy(id = "f-auk", name = "Auk", level = 1)
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren, old)) } }
        var song by mutableStateOf(tide)
        val toasts = ToastState()
        val sent = mutableListOf<String>()
        compose.setContent {
            Shell(toasts = toasts, graph = { app ->
                object : UiGraph by app {
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override suspend fun send(song: Song, friendIds: List<String>, note: String?): SendAnswer = SendAnswer.SENT.also { sent += song.path }
                    }
                }
            }) { SendToFriendSheet(listOf(song), CardKind.SONG, null, onDismiss = {}) }
        }
        val toAuk = sharedWords("huddle_send_to", "Auk")
        // The switch, and the word that Auk's KJB takes no file.
        fun offered() = compose.onAllNodes(hasText("Send the song file too", substring = true)).fetchSemanticsNodes().size to compose.onAllNodes(hasContentDescription("$toAuk, ${sharedWords("camp_invite_old")}")).fetchSemanticsNodes().size
        fun drawn(title: String, offer: Pair<Int, Int>) {
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(title, substring = true)).fetchSemanticsNodes().isNotEmpty() && offered() == offer } }
            assertEquals(title, offer, offered())
        }
        drawn(tide.title, 1 to 1)
        for (ext in listOf("aif", "aiff", "m4b", "wma")) {
            song = song("Music/Made up/Made-up $ext.$ext")
            drawn("Made-up $ext", 0 to 0)
            assertEquals(ext, 1, compose.onAllNodes(hasContentDescription(toAuk)).fetchSemanticsNodes().size)
        }
        // To Wren, whose KJB takes files: it goes as a card (nothing can be sealed with Wren's made-up key, so none goes out),
        // and no file is asked for once the message is gone.
        compose.onNode(hasContentDescription(sharedWords("huddle_send_to", "Wren"))).performSemanticsAction(SemanticsActions.OnClick)
        runCatching {
            compose.waitUntil(5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                toasts.current != null
            }
        }
        assertEquals(sharedWords("lib_not_saved"), toasts.current?.toast?.text)
        compose.runOnIdle { toasts.current?.dismiss() }
        runCatching {
            compose.waitUntil(1_000) {
                shadowOf(Looper.getMainLooper()).idle()
                sent.isNotEmpty()
            }
        }
        assertEquals(emptyList<String>(), sent)
    }

    @Test
    fun listenPrivatelySaysWhenAnHourEndsAsTheAppDidBeforeTheMove() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) } }
        fun until() = "Until ${DateFormat.getTimeFormat(compose.activity).format(Date(System.currentTimeMillis() + Huddle.HOUR_MS))}"
        val before = until()
        compose.setContent { Shell { HuddleSheetsHost(HuddleSheet.Privately, remember { mutableStateOf(LedgerState()) }, onPlayer = {}, onPage = {}) {} } }
        runCatching { compose.waitUntil(5_000) { count("For an hour") > 0 } }
        // A minute may turn while the sheet opens.
        val words = setOf(before, until())
        assertEquals(words.toString(), 1, words.sumOf { count(it) })
    }

    @Test
    fun androidsAnswerDownloadKeepsTheAnswerWithDownloads() {
        val ember = CardSong("Made-up Ember", "Made-up Band", null, 200_000)
        AndroidUiGraph(compose.activity, compose.activity.resources, ToastState()).answerDownload(ember, "Music/Made up/Made-up Ember.mp3", yes = true)
        val kept = { Downloads.state.value.answers.filter { it.song == ember } }
        runCatching { compose.waitUntil(5_000) { kept().isNotEmpty() } }
        assertEquals(listOf(CardAnswer(ember, "Music/Made up/Made-up Ember.mp3", yes = true)), kept())
    }

    @Composable
    private fun Shell(graph: (UiGraph) -> UiGraph = { it }, toasts: ToastState = remember { ToastState() }, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val app = rememberAndroidUiGraph(toasts)
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides toasts, LocalUiGraph provides remember(app) { graph(app) }) { LyrifyTheme(content = content) }
    }
}

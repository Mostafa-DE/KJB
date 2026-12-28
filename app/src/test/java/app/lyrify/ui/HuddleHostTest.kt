package app.lyrify.ui

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Insets
import android.os.Looper
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.lifecycleScope
import app.lyrify.BuildConfig
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.SecureRandom
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.huddle.CampInvite
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CampView
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleLog
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Invite
import app.lyrify.huddle.Invites
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowState
import app.lyrify.huddle.PastFriend
import app.lyrify.huddle.Received
import app.lyrify.huddle.ResendAsk
import app.lyrify.huddle.Sent
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFilesPort
import app.lyrify.huddle.Want
import app.lyrify.huddle.cardMatcher
import app.lyrify.library.FakeLibrarySource
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/** What the Huddle page asks of the phone: an invite from the clipboard, and leave to notify once a friend is there. Made-up names. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-xxhdpi")
class HuddleHostTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val wren = Friend("f-wren", "Wren", "out-w", "in-w", "A".repeat(43) + "=", "A".repeat(43) + "=", "join-w", addedAt = 1)
    private val tide = song("Music/Made up/Made-up Tide.mp3", title = "Made-up Tide", artist = "Made-up Band", album = "Made-up Album", durationMs = 300_000)
    private val tideCard = CardSong("Made-up Tide", "Made-up Band", "Made-up Album", 300_000)

    @After
    fun forget() {
        // Off the screen first, which cancels its effects; a save one started then finishes while the main thread is pumped.
        val activity = compose.activity
        val history = history()
        compose.mainClock.autoAdvance = true
        compose.runOnUiThread { activity.setContent { } }
        compose.waitForIdle()
        nows().value = emptyMap()
        inTime("forget()'s clean-up") {
            HuddleFiles.of(activity).change { HuddleState() }
            Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = false), huddle = it.huddle.copy(wifiOnly = false)) }
            listOf(wren.id, "f-gone").forEach { history.forget(it) }
        }
    }

    /** Waits for [done] with the main thread pumped: Compose's own wait doesn't run what is posted there. */
    private fun pumped(ms: Long, done: () -> Boolean) = compose.waitUntil(ms) {
        shadowOf(Looper.getMainLooper()).idle()
        done()
    }

    /** [block] off the main thread for at most 10 s, the main thread pumped meanwhile: a screen's save runs its change there. */
    private fun <T> inTime(what: String, block: suspend () -> T): T {
        val done = CoroutineScope(Dispatchers.Default).async { block() }
        fun ended(ms: Long) = pumped(ms) { done.isCompleted }
        try {
            ended(10_000)
        } catch (_: ComposeTimeoutException) {
            done.cancel()
            runCatching { ended(2_000) }
            throw AssertionError("$what did not finish in 10 s")
        }
        return runBlocking { done.await() }
    }

    /** The Huddle's log of friends' plays, which "<name>'s recent plays" reads. */
    private fun history(): HuddleLog = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(HuddleGraph.huddle(compose.activity)) as HuddleLog

    @Suppress("UNCHECKED_CAST")
    private fun nows(): MutableStateFlow<Map<String, Message.Now>> =
        Huddle::class.java.getDeclaredField("live").apply { isAccessible = true }.get(HuddleGraph.huddle(compose.activity)) as MutableStateFlow<Map<String, Message.Now>>

    /** Wren on KJB [level] with one play of [song] [at] (an hour ago), then their recent plays drawn through [graph]. */
    private fun plays(song: CardSong, level: Int = 1, at: Long = System.currentTimeMillis() - 3_600_000, graph: (UiGraph) -> UiGraph = { it }) {
        runBlocking {
            HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren.copy(level = level))) }
            assertTrue(history().keep(emptyList(), listOf(FriendPlay(wren.id, at, song)), 0))
        }
        compose.setContent { Shell(graph) { HuddleHistoryPage(Page.HuddlePlays(wren.id)) } }
        waitFor(song.title)
    }

    /** [at]'s time as Android's own clock words put it: "3:04 PM". */
    private fun timeWords(at: Long) = DateFormat.getTimeFormat(compose.activity).format(Date(at))

    /** A row or button saying [words], in its text or, merged, in its description. */
    private fun says(words: String) = hasText(words, substring = true) or hasContentDescription(words, substring = true)

    private fun waitFor(words: String) = compose.waitUntil("$words on screen", 10_000) { compose.onAllNodes(says(words)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun aFriendsCardPlaysTheirSongThroughTheGraphsPlayer() {
        val along = mutableListOf<Pair<SongRef, QueueSource>>()
        val now = System.currentTimeMillis()
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        // Friends' nows live in memory only (Huddle.live): put there as a read would.
        nows().value = mapOf(wren.id to Message.Now("n-1", now - 10_000, tideCard, NowState.PLAYING, 120_000))
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val cardMatcher = MutableStateFlow(cardMatcher(listOf(tide)))
                    override val player = object : PlayerUiPort by app.player {
                        override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) { along += song to source }
                    }
                }
            }) { HuddlePage(onBack = {}) }
        }
        val play = sharedWords("huddle_play")
        waitFor(play)
        compose.onAllNodes(says(play) and hasClickAction()).onFirst().performClick()
        runCatching { pumped(5_000) { along.isNotEmpty() } }
        assertEquals(listOf(tide.ref to QueueSource(SourceKind.HUDDLE, "friend:${wren.id}", "Wren")), along)
    }

    @Test
    fun aRecentPlayHerePlaysThroughTheGraphsPlayer() {
        val along = mutableListOf<SongRef>()
        plays(tideCard) { app ->
            object : UiGraph by app {
                override val cardMatcher = MutableStateFlow(cardMatcher(listOf(tide)))
                override val player = object : PlayerUiPort by app.player {
                    override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) { along += song }
                }
            }
        }
        compose.onAllNodes(says(tideCard.title) and hasClickAction()).onFirst().performClick()
        runCatching { pumped(5_000) { along.isNotEmpty() } }
        assertEquals(listOf(tide.ref), along)
    }

    @Test
    fun isThisTheSongOnARecentPlayAnswersThroughTheGraph() {
        val other = tideCard.copy(album = "Another Album")
        val answers = mutableListOf<Triple<CardSong, String, Boolean>>()
        val along = mutableListOf<SongRef>()
        plays(other) { app ->
            object : UiGraph by app {
                override val cardMatcher = MutableStateFlow(cardMatcher(listOf(tide)))
                override val player = object : PlayerUiPort by app.player {
                    override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) { along += song }
                }
                override fun answerDownload(song: CardSong, path: String, yes: Boolean) { answers += Triple(song, path, yes) }
            }
        }
        val title = sharedWords("huddle_maybe_title")
        compose.onAllNodes(says(other.title) and hasClickAction()).onFirst().performClick()
        waitFor(title)
        compose.onNodeWithText(sharedWords("huddle_maybe_no")).performClick()
        runCatching { pumped(5_000) { answers.isNotEmpty() } }
        assertEquals(listOf(Triple(other, tide.path, false)), answers)
        compose.onAllNodes(says(other.title) and hasClickAction()).onFirst().performClick()
        waitFor(title)
        compose.onNodeWithText(sharedWords("huddle_yes")).performClick()
        runCatching { pumped(5_000) { along.isNotEmpty() } }
        assertEquals(listOf(Triple(other, tide.path, false), Triple(other, tide.path, true)), answers)
        assertEquals(listOf(tide.ref), along)
    }

    @Test
    fun aRecentPlayNotHereAsksForTheFriendsCopyThroughTheGraphsSongFiles() {
        val wants = MutableStateFlow(emptyList<Want>())
        val asked = mutableListOf<Pair<String, CardSong>>()
        plays(tideCard, level = Messages.FILE_LEVEL) { app ->
            object : UiGraph by app {
                override val cardMatcher = MutableStateFlow(cardMatcher(emptyList()))
                override val songFiles = object : SongFilesPort by app.songFiles {
                    override val wants = wants
                    override suspend fun getCopy(friendId: String, song: CardSong): Boolean = true.also { asked += friendId to song }
                }
            }
        }
        // A tap asks only once Huddle's friends reached the row: it then says so.
        waitFor(sharedWords("huddle_get_copy", "Wren"))
        compose.onAllNodes(says(tideCard.title) and hasClickAction()).onFirst().performClick()
        runCatching { pumped(5_000) { asked.isNotEmpty() } }
        assertEquals(listOf(wren.id to tideCard), asked)
        wants.value = listOf(Want(wren.id, tideCard, System.currentTimeMillis(), notHere = true))
        val notHere = sharedWords("huddle_copy_not_here", "Wren")
        waitFor(notHere)
        compose.onAllNodes(says(notHere)).onFirst().assertExists()
    }

    @Test
    fun aFriendsCopyOnItsWaySaysWhetherItWaitsForWiFiFromTheGraph() {
        val unmetered = MutableStateFlow(false)
        val file = IncomingFile("file-tide", wren.id, tideCard, SongFile("h-tide", "mp3", "file-tide", "host", 4_000_000, 1, Long.MAX_VALUE))
        runBlocking { Lyrify.settings(compose.activity).update { it.copy(huddle = it.huddle.copy(wifiOnly = true)) } }
        plays(tideCard, level = Messages.FILE_LEVEL) { app ->
            object : UiGraph by app {
                override val cardMatcher = MutableStateFlow(cardMatcher(emptyList()))
                override val unmetered = unmetered
                override val songFiles = object : SongFilesPort by app.songFiles {
                    override val cards = MutableStateFlow(mapOf(file.fileId to file))
                }
            }
        }
        val wifi = sharedWords("huddle_file_wifi")
        waitFor(wifi)
        compose.onAllNodes(says(wifi)).onFirst().assertExists()
        unmetered.value = true
        val waiting = sharedWords("huddle_file_waiting")
        waitFor(waiting)
        compose.onAllNodes(says(waiting)).onFirst().assertExists()
    }

    @Test
    fun aFriendsSongSavedAndDeletedSinceIsNoLongerSaidToBeBeingAddedOnItsCardOrInTheirPlays() {
        val activity = compose.activity
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // The app's own files, library and matcher, as both phones' screens have them.
        val repository = LibraryRepository(FakeLibrarySource(SongsRead.Songs(emptyList())), flowOf(Settings()), scope)
        val library = LibraryGraph.putRepository(repository)
        val matcher = HuddleGraph.putMatcher(null)
        val files = HuddleGraph.files(activity)
        val saved = File(activity.filesDir, "Made-up Tide.mp3").apply { writeText("audio") }
        val file = SongFile("h-tide", "mp3", "file-tide", "huddle.example", 4_000_000, 1, Long.MAX_VALUE)
        val now = System.currentTimeMillis()
        val log = history()
        try {
            inTime("the song saved") {
                HuddleGraph.filesStart!!.join()
                files.putIncoming(listOf(IncomingFile(file.fileId, wren.id, tideCard, file, FileStage.SAVED, saved = saved.path, at = now)))
                HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren.copy(level = Messages.FILE_LEVEL))) }
                assertTrue(log.keep(emptyList(), listOf(FriendPlay(wren.id, now - 3_600_000, tideCard)), 0))
            }
            lateinit var graph: UiGraph
            lateinit var toasts: ToastState
            compose.setContent {
                Shell(graph = { app ->
                    object : UiGraph by app {
                        override val player = object : PlayerUiPort by app.player {
                            override fun play(songs: List<SongRef>, start: Int, source: QueueSource) = Unit
                        }
                    }
                }) {
                    graph = LocalUiGraph.current
                    toasts = LocalToasts.current
                    Column {
                        Box(Modifier.testTag("card")) { KeptPostcard(Received("c-tide", wren.id, now, Card(CardKind.SONG, listOf(tideCard), file = file)), "Wren", friendColor(wren.id), rememberCardMatcher(), tilt = 0f, onOpen = {}, onPlay = {}) }
                        Box(Modifier.testTag("plays")) { HuddleHistoryPage(Page.HuddlePlays(wren.id)) }
                    }
                }
            }
            val adding = sharedWords("huddle_file_saved")
            val card = listOf(adding, sharedWords("huddle_not_found"))
            val plays = listOf(adding, sharedWords("huddle_get_copy", "Wren"))
            fun drawn(place: String, words: List<String>) = words.filter { compose.onAllNodes(says(it) and hasAnyAncestor(hasTestTag(place)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            fun said() = drawn("card", card) to drawn("plays", plays)
            fun says(told: Pair<List<String>, List<String>>, note: String, at: String) {
                runCatching { pumped(10_000) { said() == told } }
                assertEquals(at, told, said())
                val before = toasts.current
                val sent = listOf(ReadCard("c-tide", wren.id, opened = true, songs = listOf(song("Music/Made up/Birch Moss.mp3")), missing = listOf(tideCard)))
                compose.runOnUiThread { playCards(graph, activity.lifecycleScope, toasts, sent, cardsSource(sent, mapOf(wren.id to "Wren"), "Huddle"), shuffle = false) }
                runCatching { pumped(5_000) { toasts.current != null && toasts.current !== before } }
                assertEquals("Play's note, $at", note, toasts.current?.toast?.text)
            }
            says(card.take(1) to plays.take(1), sharedPlural("huddle_cards_coming", 1), "saved, the library still to list it")
            assertTrue(saved.delete())
            repository.refresh()
            says(card.drop(1) to plays.drop(1), sharedPlural("huddle_cards_skipped", 1, "1"), "deleted, and the library read again")
        } finally {
            compose.runOnUiThread { activity.setContent { } }
            HuddleGraph.putMatcher(matcher)
            LibraryGraph.putRepository(library)
            inTime("the song files' clean-up") { files.putIncoming(emptyList()) }
            scope.cancel()
        }
    }

    @Test
    fun aResendAskAsksAgainWhetherItsSongIsHereWhenTheGraphsLibraryChanges() {
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(emptyList(), Settings())))
        val asked = AtomicInteger(0)
        val ask = ResendAsk(wren.id, tideCard, "h-tide", "file-tide", 1)
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val library = library
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override val asks = MutableStateFlow(listOf(ask))
                        override suspend fun canSend(ask: ResendAsk): Boolean = asked.incrementAndGet() > 1
                    }
                }
            }) { HuddlePage(onBack = {}) }
        }
        runCatching { pumped(5_000) { asked.get() == 1 } }
        library.value = LibraryState.Ready(Library.of(listOf(tide), Settings()))
        val send = compose.activity.getString(R.string.huddle_file_send_again)
        waitFor(send)
        assertEquals(2, asked.get())
        compose.onNodeWithText(send).assertExists()
    }

    @Test
    fun aRecentPlaySaysTheTimeItWasPlayed() {
        val at = System.currentTimeMillis() - 2 * 3_600_000
        plays(tideCard, at = at)
        // The row's TalkBack words, which carry its time as the line under the title does.
        val line = "${tideCard.title}, ${tideCard.artist}, ${timeWords(at)}"
        waitFor(line)
        compose.onAllNodes(says(line)).onFirst().assertExists()
    }

    @Test
    fun pastFriendsSayUntilWhenWithTheYearOnlyWhenItIsNotThisYear() {
        val zone = ZoneId.systemDefault()
        val year = LocalDate.now(zone).year
        fun at(date: LocalDate) = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val auk = PastFriend("f-auk", "Auk", at(LocalDate.of(year, 1, 1)))
        val rook = PastFriend("f-rook", "Rook", at(LocalDate.of(year - 1, 6, 15)))
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", past = listOf(auk, rook)) } }
        compose.setContent { Shell { HuddleHistoryPage(Page.HuddlePast) } }
        // The words as Android writes the date with the year left out, or put in: whole lines, so a year too many fails.
        val thisYear = sharedWords("huddle_friends_until", DateUtils.formatDateTime(compose.activity, auk.leftAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR))
        val lastYear = sharedWords("huddle_friends_until", DateUtils.formatDateTime(compose.activity, rook.leftAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR))
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(lastYear), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNode(hasText(thisYear), useUnmergedTree = true).assertExists()
        compose.onNode(hasText(lastYear), useUnmergedTree = true).assertExists()
    }

    @Test
    fun listeningPrivatelySaysUntilWhenOnTheHuddlePageAndTheFriendsRow() {
        val until = System.currentTimeMillis() + 2 * 3_600_000
        val state = HuddleState(name = "Kit", friends = listOf(wren), privateUntil = until)
        runBlocking { HuddleFiles.of(compose.activity).change { state } }
        var row by mutableStateOf(false)
        compose.setContent { Shell { if (row) FriendsRow(state, System.currentTimeMillis(), Modifier, {}, {}, {}) else HuddlePage(onBack = {}) } }
        val page = sharedWords("huddle_private_row_until", timeWords(until))
        waitFor(page)
        compose.onAllNodes(says(page)).onFirst().assertExists()
        row = true
        val line = sharedWords("huddle_row_private_until", timeWords(until))
        waitFor(line)
        compose.onAllNodes(says(line)).onFirst().assertExists()
    }

    @Test
    fun pasteInviteOpensTheInviteOnTheClipboard() {
        val activity = compose.activity
        val random = SecureRandom()
        val link = Invites.link(BuildConfig.HUDDLE_HOST, Invite(HuddleCrypto.keyPair(random).public, ByteArray(Invites.TOKEN_BYTES) { it.toByte() }, "Wren", null), random)
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("invite", "Join me on Huddle: $link"))
        runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Kit") } }
        compose.setContent { Shell { HuddlePage(onBack = {}) } }
        // The start card's Paste invite, with no friend yet.
        waitFor(activity.getString(R.string.huddle_paste))
        compose.onNodeWithText(activity.getString(R.string.huddle_paste)).performClick()
        val title = sharedWords("huddle_accept_title", "Wren")
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(title).assertExists()
    }

    @Test
    fun huddleAsksToNotifyOnceItHasAFriendAndNotBefore() {
        val activity = compose.activity
        // Not asked yet, whatever a test before this one in the same JVM left in the settings.
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Kit") }
            Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = false)) }
        }
        compose.setContent { Shell { HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = LedgerState()) } }
        compose.waitForIdle()
        assertNull(shadowOf(activity).lastRequestedPermission)
        inTime("adding Wren") { HuddleFiles.of(activity).change { it.copy(friends = listOf(wren)) } }
        runCatching { pumped(5_000) { shadowOf(activity).lastRequestedPermission != null } }
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList())
        inTime("the stored asked mark") { Lyrify.settings(activity).settings.first { it.nav.huddleNotificationsAsked } }
    }

    @Test
    fun huddleAsksToNotifyEvenWhenTheAskedMarkReachesTheScreenBeforeItsWriteReturns() {
        val activity = compose.activity
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren)) }
            Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = false)) }
        }
        assertNull(shadowOf(activity).lastRequestedPermission)
        var updateCancelled = false
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val settings = object : SettingsStore by app.settings {
                        // Stored, then held until the screen has the stored mark: that restarts the ask's effect, which cancels this
                        // call, now and then already in the store's own update: DataStore shows a change before it answers.
                        override suspend fun update(change: (Settings) -> Settings) = try {
                            app.settings.update(change).also { withTimeoutOrNull(10_000) { awaitCancellation() } }
                        } catch (e: CancellationException) {
                            updateCancelled = true
                            throw e
                        }
                    }
                }
            }) { HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = LedgerState()) }
        }
        runCatching { pumped(5_000) { shadowOf(activity).lastRequestedPermission != null } }
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList())
        inTime("the stored asked mark") { Lyrify.settings(activity).settings.first { it.nav.huddleNotificationsAsked } }
        runCatching { pumped(5_000) { updateCancelled } }
        assertTrue("the hold ends as the stored mark restarts the ask's effect, not by its 10 s", updateCancelled)
    }

    @Test
    fun huddleDoesNotAskToNotifyAgainOnceItHasAsked() {
        val activity = compose.activity
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren)) }
            Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = true)) }
        }
        compose.setContent { Shell { HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = LedgerState()) } }
        runCatching { pumped(5_000) { shadowOf(activity).lastRequestedPermission != null } }
        assertNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test
    fun huddleAsksToNotifyWhileThePhoneItselfHasNotWhateverTheAskedMarkSays() {
        val activity = compose.activity
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren)) }
            Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = true)) }
        }
        // An iPhone restored from an iCloud backup: the asked mark came back, iOS's own answer did not.
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override suspend fun noticesUndecided() = true } }) {
                HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = LedgerState())
            }
        }
        runCatching { pumped(5_000) { shadowOf(activity).lastRequestedPermission != null } }
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList())
    }

    @Test
    fun huddleAsksToNotifyOnceARunWhileThePhoneItselfHasNotAnswered() {
        // U2h-a council r1 D and r3: iOS says "not determined" while its question is up, and its answer comes back late, even
        // to an ask the stored mark restarted meanwhile.
        val activity = compose.activity
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren)) }
            Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = true)) }
        }
        val asked = mutableListOf<Any?>()
        val answers = mutableListOf<Continuation<Boolean>>()
        val registry = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                    asked += input
                }
            }
        }
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override suspend fun noticesUndecided(): Boolean = suspendCoroutine { answers += it } } }) {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
                    HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = LedgerState())
                }
            }
        }
        runCatching { pumped(5_000) { answers.size == 1 } }
        // Not asked yet after all, read while the first answer is on its way: KJB asks, and the mark it then stores looks again.
        inTime("the asked mark") { Lyrify.settings(activity).update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = false)) } }
        runCatching { pumped(5_000) { answers.size == 2 } }
        // The first too: an answer may come back to a wait already cancelled, which must not ask again.
        answers.toList().forEach { it.resume(true) }
        compose.waitForIdle()
        assertEquals(listOf<Any?>(Manifest.permission.POST_NOTIFICATIONS), asked)
        assertEquals("iOS asked before and after the mark", 2, answers.size)
    }

    @Test
    fun aPhoneWithoutTheCampOffersNoCampToStart() = startEntries(camp = false)

    @Test
    fun aPhoneWithTheCampOffersToStartOneOnTheHuddlePageAndInAFriendsMenu() = startEntries(camp = true)

    /** The Huddle page's Start a Camp and a friend's menu's Start a Camp with them, both there only with [camp] (U2h-a). */
    private fun startEntries(camp: Boolean) {
        val activity = compose.activity
        runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val features = app.features.copy(camp = camp) } }) { HuddlePage(onBack = {}) }
        }
        val more = sharedWords("huddle_friend_more", "Wren")
        showing(sharedWords("huddle_inbox_title"))
        assertEquals(camp, compose.onAllNodes(hasText(activity.getString(R.string.camp_start)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty())
        // Wren, not playing, further down the page.
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasContentDescription(more))
        compose.onNodeWithContentDescription(more).performClick()
        // The menu is open once its Send row shows.
        showing(sharedWords("huddle_send_song_to", "Wren"))
        assertEquals(camp, compose.onAllNodes(says(sharedWords("camp_start_with", "Wren"))).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun aPhoneWithoutTheCampShowsNoJoinOnTheHostsFace() = joinEntry(camp = false)

    @Test
    fun aPhoneWithTheCampShowsJoinOnTheHostsFace() = joinEntry(camp = true)

    /** T1's Join (council r1 E): Wren's open Camp on their sheet, there only with [camp]; the idle Camp never has an invite. */
    private fun joinEntry(camp: Boolean) {
        val camps = HuddleGraph.camp(compose.activity)
        try {
            compose.setContent {
                Shell(graph = { app -> object : UiGraph by app { override val features = app.features.copy(camp = camp) } }) {
                    PeekSheet(wren, HuddleState(name = "Kit", friends = listOf(wren)), cardMatcher(emptyList()), onPlayer = {}, onPage = {}, onSheet = {})
                }
            }
            showing(sharedWords("huddle_send_song_to", "Wren"))
            // Wren's open Camp, once the sheet is up: its row, Join or what the host's KJB needs first.
            camps.putView(CampView(CampPhase.INVITED, invites = listOf(CampInvite("Y2FtcC1vbmUtMTIzNDU2Nw", wren.id, "Wren", tideCard, System.currentTimeMillis() - 60_000, CampJoin.FREE))))
            compose.waitForIdle()
            assertEquals(camp, shown(sharedWords("camp_queue", "Wren")))
        } finally {
            camps.putView(CampView())
        }
    }

    @Test
    fun aPhoneWithoutTheCampShowsNoOpenCampOnTheHuddlePage() = inviteCard(camp = false)

    @Test
    fun aPhoneWithTheCampShowsAnOpenCampOnTheHuddlePage() = inviteCard(camp = true)

    /** Wren's open Camp in the Huddle page's card, there only with [camp] (U2h-b). */
    private fun inviteCard(camp: Boolean) {
        val activity = compose.activity
        val camps = HuddleGraph.camp(activity)
        runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        try {
            camps.putView(CampView(CampPhase.INVITED, invites = listOf(CampInvite("Y2FtcC1vbmUtMTIzNDU2Nw", wren.id, "Wren", tideCard, System.currentTimeMillis() - 60_000, CampJoin.FREE))))
            compose.setContent {
                Shell(graph = { app -> object : UiGraph by app { override val features = app.features.copy(camp = camp) } }) { HuddlePage(onBack = {}) }
            }
            showing(sharedWords("huddle_inbox_title"))
            assertEquals(camp, shown(sharedWords("camp_queue", "Wren")))
        } finally {
            camps.putView(CampView())
        }
    }

    @Test
    fun aPhoneWithoutTheSongPickerOffersNoSongToSendAnywhere() = sendEntries(sendSongs = false)

    @Test
    fun aPhoneWithTheSongPickerOffersASongToSendOnEachOfItsPlaces() = sendEntries(sendSongs = true)

    /**
     * Each place that sends a friend a song picked from the library, there only with [sendSongs] (U2h-a): the joined
     * dialog, a friend's card and menu, an empty thread, a friend's sheet with nothing played, and Send back on a card
     * they sent, in a song's and an album's sheet and in Library's friends.
     */
    private fun sendEntries(sendSongs: Boolean) {
        val activity = compose.activity
        val auk = wren.copy(id = "f-auk", name = "Auk", self = "s-auk")
        val card = Received("c-tide", wren.id, System.currentTimeMillis(), Card(CardKind.SONG, listOf(tideCard)))
        val album = Received("c-album", wren.id, System.currentTimeMillis(), Card(CardKind.ALBUM, listOf(tideCard, tideCard.copy(title = "Made-up Shore"))))
        val toWren = sharedWords("huddle_send_song_to", "Wren")
        val toAuk = sharedWords("huddle_send_song_to", "Auk")
        val back = sharedWords("huddle_send_back")
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren, auk), joined = listOf(auk.id)) }
            assertTrue(history().keep(listOf(card, album), playsFrom = 0))
        }
        nows().value = mapOf(wren.id to Message.Now("n-1", System.currentTimeMillis() - 10_000, tideCard, NowState.PLAYING, 120_000))
        var at by mutableStateOf("host")
        compose.setContent {
            // Tide is here, so its card's sheet offers Play and Send back.
            Shell(
                graph = { app ->
                    object : UiGraph by app {
                        override val features = app.features.copy(sendSongs = sendSongs)
                        override val cardMatcher = MutableStateFlow(cardMatcher(listOf(tide)))
                    }
                },
            ) {
                when (at) {
                    "host" -> HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = LedgerState())
                    "page" -> HuddlePage(onBack = {})
                    "thread" -> HuddleHistoryPage(Page.HuddleThread(auk.id))
                    "peek" -> PeekSheet(auk, runBlocking { HuddleFiles.of(activity).state.first() }, null, onPlayer = {}, onPage = {}, onSheet = {})
                    "sheet" -> ReceivedHost(card.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "album" -> ReceivedHost(album.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "from" -> FromCard(card, wren, System.currentTimeMillis(), null, Modifier, onOpen = {}, onSendBack = {}, onHide = {})
                }
            }
        }
        // Auk joined: the dialog, then the Huddle page with Wren's card and Auk not playing.
        val done = sharedWords("huddle_done")
        showing(done)
        assertEquals("the joined dialog", sendSongs, shown(toAuk))
        at = "page"
        showing(tideCard.title)
        assertEquals("Wren's card", sendSongs, shown(toWren))
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasContentDescription(sharedWords("huddle_friend_more", "Auk")))
        compose.onNodeWithContentDescription(sharedWords("huddle_friend_more", "Auk")).performClick()
        showing(sharedWords("huddle_remove"))
        assertEquals("Auk's menu", sendSongs, shown(toAuk))
        at = "thread"
        showing(sharedWords("huddle_thread_empty"))
        assertEquals("Auk's empty thread", sendSongs, shown(toAuk))
        at = "peek"
        showing(sharedWords("huddle_friend_more", "Auk"))
        assertEquals("Auk's sheet", sendSongs, shown(toAuk))
        at = "sheet"
        showing(tideCard.title)
        assertEquals("the song's sheet", sendSongs, shown(back))
        at = "album"
        showing("Made-up Shore")
        assertEquals("the album's sheet", sendSongs, shown(back))
        at = "from"
        showing(sharedWords("huddle_play"))
        assertEquals("the card in Library's friends", sendSongs, shown(back))
    }

    @Test
    fun aSongPickedForAFriendThatIsNotInTheLibrarySaysSoAndTheSongPickerIsBack() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        // Its file goes once it is picked; the lyrics list still has it.
        val gone = song("Music/Made up/Made-up Shore.mp3", artist = "Made-up Band")
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(tide, gone), Settings())))
        val steps = mutableListOf<HuddleSheet?>()
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.SendTo(wren.id))
        lateinit var toasts: ToastState
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val library = library } }) {
                toasts = LocalToasts.current
                HuddleSheetsHost(sheet, remember { mutableStateOf(heard(tide, gone)) }, onPlayer = {}, onPage = null) {
                    steps += it
                    sheet = it
                }
            }
        }
        waitFor(gone.title)
        compose.onAllNodes(says(gone.title) and hasClickAction()).onFirst().performClick()
        waitFor(sharedWords("huddle_send_to", "Wren"))
        library.value = LibraryState.Ready(Library.of(listOf(tide), Settings()))
        runCatching { pumped(5_000) { toasts.current != null } }
        assertEquals(sharedWords("huddle_file_gone"), toasts.current?.toast?.text)
        waitFor(tide.title)
        assertEquals("once, and the picker is asked for again", listOf(HuddleSheet.SendTo(wren.id, gone.path), HuddleSheet.SendTo(wren.id)), steps)
    }

    @Test
    fun aLibraryThatCantBeReadAfterThePickBringsTheSongPickerBack() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        val ready = LibraryState.Ready(Library.of(listOf(tide), Settings()))
        val library = MutableStateFlow<LibraryState>(ready)
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.SendTo(wren.id, tide.path))
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val library = library } }) {
                HuddleSheetsHost(sheet, remember { mutableStateOf(heard(tide)) }, onPlayer = {}, onPage = null) { sheet = it }
            }
        }
        val sendTo = sharedWords("huddle_send_to", "Wren")
        val search = sharedWords("search_hint")
        fun says(told: List<String>, at: String) {
            fun said() = listOf(sendTo, search).filter(::shown)
            runCatching { pumped(5_000) { said() == told } }
            assertEquals(at, told, said())
        }
        says(listOf(sendTo), "picked")
        library.value = LibraryState.Unreadable
        says(listOf(search), "the library can't be read")
        library.value = ready
        says(listOf(sendTo), "read again")
    }

    @Test
    fun aLibraryStillBeingReadAfterThePickShowsTheSongPickerTillSendToIsThere() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        val ready = LibraryState.Ready(Library.of(listOf(tide), Settings()))
        // As KJB comes back with a song picked: the library is read anew.
        val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val picked = HuddleSheet.SendTo(wren.id, tide.path)
        var sheet by mutableStateOf<HuddleSheet?>(picked)
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val library = library } }) {
                HuddleSheetsHost(sheet, remember { mutableStateOf(heard(tide)) }, onPlayer = {}, onPage = null) { sheet = it }
            }
        }
        val sendTo = sharedWords("huddle_send_to", "Wren")
        val search = sharedWords("search_hint")
        val none = sharedWords("lib_playlist_none_shown_title")
        for ((state, told) in listOf(LibraryState.Loading to search, ready to sendTo, LibraryState.Loading to search, ready to sendTo)) {
            library.value = state
            fun said() = listOf(sendTo, search, none).filter(::shown)
            runCatching { pumped(5_000) { said() == listOf(told) } }
            // A list made of the unread library would say it has none within this second.
            if (told == search) runCatching { pumped(1_000) { shown(none) } }
            assertEquals("$state", listOf(told), said())
            assertEquals("the pick is kept", picked, sheet)
        }
    }

    /** The lyrics list keeps songs the library leaves out, and Send to finds none of those. */
    @Test
    fun theSongPickerForAFriendHasNoSongTheLibraryLeavesOut() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        val hidden = song("Music/Made up/Made-up Shore.mp3")
        val skipped = song("Music/Skipped/Made-up Ember.mp3")
        val clip = song("Music/Made up/Made-up Bell.mp3", durationMs = 20_000)
        val all = listOf(tide, hidden, skipped, clip)
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(all, Settings(library = LibrarySettings(foldersToSkip = listOf("Music/Skipped"), hiddenSongs = listOf(hidden.ref))))))
        var sheet by mutableStateOf<HuddleSheet?>(HuddleSheet.SendTo(wren.id))
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val library = library } }) {
                HuddleSheetsHost(sheet, remember { mutableStateOf(heard(*all.toTypedArray())) }, onPlayer = {}, onPage = null) { sheet = it }
            }
        }
        waitFor(tide.title)
        assertEquals(listOf(tide.title), all.map { it.title }.filter(::shown))
        compose.onAllNodes(says(tide.title) and hasClickAction()).onFirst().performClick()
        waitFor(sharedWords("huddle_send_to", "Wren"))
        assertEquals(HuddleSheet.SendTo(wren.id, tide.path), sheet)
    }

    @Test
    fun theSongPickerForAFriendSaysNoSongsToShowWhenTheLibraryLeavesThemAllOut() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        val none = sharedWords("lib_playlist_none_shown_title")
        val yet = sharedWords("songs_empty_title")
        val hides = LibraryState.Ready(Library.of(listOf(tide), Settings(library = LibrarySettings(hiddenSongs = listOf(tide.ref)))))
        val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val ledger = mutableStateOf(heard(tide))
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val library = library } }) {
                HuddleSheetsHost(HuddleSheet.SendTo(wren.id), ledger, onPlayer = {}, onPage = null) {}
            }
        }
        // What the picker says, of the song and the two words for none.
        fun says(told: List<String>, at: String) {
            fun said() = listOf(tide.title, none, yet).filter(::shown)
            runCatching { pumped(5_000) { said() == told } }
            assertEquals(at, told, said())
        }
        waitFor(sharedWords("search_hint"))
        // A list made of the unread library would say so within this second.
        runCatching { pumped(1_000) { shown(none) || shown(yet) } }
        says(emptyList(), "the library is being read")
        library.value = hides
        says(listOf(none), "its song is hidden")
        library.value = LibraryState.Ready(Library.of(listOf(tide), Settings()))
        says(listOf(tide.title), "shown again")
        library.value = LibraryState.Unreadable
        says(listOf(none), "the library can't be read")
        ledger.value = LedgerState()
        says(listOf(yet), "no song heard yet")
    }

    /** The lyrics list with [songs] in it. */
    private fun heard(vararg songs: Song) = LedgerState(entries = songs.associate { it.path to LedgerEntry(it.path, it.title, it.artist, durationMs = it.durationMs, status = LyricsStatus.SYNCED, updatedAt = 1) })

    @Test
    fun sendToAFriendForASongGoneMeanwhileSaysSoAndCloses() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        var closed = 0
        var songs by mutableStateOf(listOf(tide))
        lateinit var toasts: ToastState
        compose.setContent {
            Shell {
                toasts = LocalToasts.current
                SendToFriendSheet(songs, CardKind.SONG, null) { closed++ }
            }
        }
        waitFor(sharedWords("huddle_send_to", "Wren"))
        assertEquals("open with its song", 0, closed)
        songs = emptyList()
        // Now, not by Compose's own message on the main thread, which an earlier test's end can lose for good.
        Snapshot.sendApplyNotifications()
        runCatching { pumped(5_000) { toasts.current != null } }
        assertEquals(sharedWords("huddle_file_gone"), toasts.current?.toast?.text)
        assertEquals(1, closed)
    }

    @Test
    fun aPhoneWithoutThePlayerOffersNoPlayAnywhere() = playEntries(withPlayer = false)

    @Test
    fun aPhoneWithThePlayerOffersPlayOnEachOfItsPlaces() = playEntries(withPlayer = true)

    /**
     * Each way from Huddle to the player, there only [withPlayer] (U2h-a council r1 I and r2 B1; the iPhone's player comes
     * at U3h): Play and "Is this the song?" on Listening now's card, on a friend's song's sheet and on a song's sheet; Play
     * on an album's sheet, a past friend's card, a postcard and Library's card from a friend; a card opened to play at once;
     * Sent to you's Shuffle and Play, and its Select, whose only actions play; a recent play's tap, and its "Is this the
     * song?"; Join and play in a song's invite, whose main button is Join without it. Send back stays on a found song's
     * sheet, and a recent play not here still asks for its copy. The Camp's ways in are behind its own switch (startEntries,
     * joinEntry); the player's own friends are on the player.
     */
    private fun playEntries(withPlayer: Boolean) {
        val activity = compose.activity
        val now = System.currentTimeMillis()
        val card = Received("c-tide", wren.id, now, Card(CardKind.SONG, listOf(tideCard)))
        val past = Received("c-past", "f-gone", now, Card(CardKind.SONG, listOf(tideCard.copy(title = "Made-up Shore"))))
        val album = Received("c-album", wren.id, now, Card(CardKind.ALBUM, listOf(tideCard, tideCard.copy(title = "Made-up Reef"))))
        // The same song on another album, which asks "Is this the song?".
        val other = tideCard.copy(album = "Another Album")
        val loose = Received("c-loose", wren.id, now - 1, Card(CardKind.SONG, listOf(other)))
        // More than one page of cards, so Sent to you's count says when its read of every card is done.
        val older = List(60) { Received("c-older-$it", wren.id, now - 2 - it, Card(CardKind.SONG, listOf(tideCard))) }
        val playing = FriendNow(wren, FriendPlay(wren.id, now, tideCard), playing = true)
        val played = mutableListOf<String>()
        // Its words alone: "Playing now" says Play too.
        fun plays(words: String) = compose.onAllNodes(hasText(words) or hasContentDescription(words)).fetchSemanticsNodes().isNotEmpty()
        val play = sharedWords("huddle_play")
        val back = sharedWords("huddle_send_back")
        val maybe = sharedWords("huddle_maybe")
        val asks = sharedWords("huddle_maybe_title")
        val random = SecureRandom()
        fun inviteLink(from: String, card: Card) = Invites.link(BuildConfig.HUDDLE_HOST, Invite(HuddleCrypto.keyPair(random).public, ByteArray(Invites.TOKEN_BYTES) { it.toByte() }, from, card), random)
        val link = inviteLink("Auk", card.card)
        val albumLink = inviteLink("Rook", album.card)
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren.copy(level = Messages.FILE_LEVEL)), past = listOf(PastFriend("f-gone", "Rook", 1))) }
            // Three of Wren's plays: Tide, here, the one on another album, and Reef, not here.
            val plays = listOf(tideCard, other, tideCard.copy(title = "Made-up Reef")).mapIndexed { hour, song -> FriendPlay(wren.id, now - (hour + 1) * 3_600_000, song) }
            assertTrue(history().keep(listOf(card, past, album, loose) + older, plays, playsFrom = 0))
        }
        var at by mutableStateOf("peek")
        var sends by mutableStateOf(true)
        var mainWords = Color.Unspecified
        compose.setContent {
            Shell(
                graph = { app ->
                    object : UiGraph by app {
                        override val features get() = app.features.copy(player = withPlayer, sendSongs = sends)
                        override val cardMatcher = MutableStateFlow(cardMatcher(listOf(tide)))
                        override val songFiles = object : SongFilesPort by app.songFiles {
                            override suspend fun getCopy(friendId: String, song: CardSong): Boolean = true.also { played += "copy of ${song.title}" }
                        }
                        override val player = object : PlayerUiPort by app.player {
                            override fun play(songs: List<SongRef>, start: Int, source: QueueSource) { played += "play" }

                            override fun shuffle(songs: List<SongRef>, source: QueueSource) { played += "shuffle" }

                            override fun playAlong(song: SongRef, positionMs: Long, source: QueueSource) { played += "along" }
                        }
                    }
                },
            ) {
                mainWords = LocalChromeColors.current.onAction
                when (at) {
                    "peek" -> PeekSheet(wren, HuddleState(name = "Kit", friends = listOf(wren), live = mapOf(wren.id to Message.Now("n-1", now - 10_000, tideCard, NowState.PLAYING, 120_000))), cardMatcher(listOf(tide)), onPlayer = {}, onPage = {}, onSheet = {})
                    "loose peek" -> PeekSheet(wren, HuddleState(name = "Kit", friends = listOf(wren), live = mapOf(wren.id to Message.Now("n-1", now - 10_000, other, NowState.PLAYING, 120_000))), cardMatcher(listOf(tide)), onPlayer = {}, onPage = {}, onSheet = {})
                    "card" -> FriendCard(playing, PeekOffer.Play(tide), null, "Wren", onPlay = {}, onOpen = {}, onSend = {}, onMore = {})
                    "ask" -> FriendCard(playing, PeekOffer.Ask(tide), null, "Wren", onPlay = {}, onOpen = {}, onSend = {}, onMore = {})
                    "sheet" -> ReceivedHost(card.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "loose sheet" -> ReceivedHost(loose.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "album" -> ReceivedHost(album.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "past" -> ReceivedHost(past.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    // Sent to you's postcards, on the Huddle page, a thread and every card's list.
                    "postcard" -> KeptPostcard(card, "Wren", friendColor(wren.id), cardMatcher(listOf(tide)), tilt = 0f, onOpen = {}, onPlay = {})
                    "from" -> FromCard(card, wren, now, null, Modifier, onOpen = {}, onSendBack = {}, onHide = {})
                    // As the Huddle tab opens a card a notification or an invite brought.
                    "now" -> ReceivedHost(card.id, onPlayer = {}, onSendBack = {}, playNow = true, onClose = {})
                    "cards" -> HuddleHistoryPage(Page.HuddleCards)
                    "plays" -> HuddleHistoryPage(Page.HuddlePlays(wren.id))
                    // Its question closed.
                    "plays again" -> HuddleHistoryPage(Page.HuddlePlays(wren.id))
                    "invite" -> AcceptInviteSheet(link, onDismiss = {}, onPlay = {})
                    "album invite" -> AcceptInviteSheet(albumLink, onDismiss = {}, onPlay = {})
                }
            }
        }
        // Every way that is wrong, named, so one run tells them all; each stage waits on words its gate doesn't change.
        val wrong = mutableListOf<String>()
        fun way(name: String, offered: Boolean, expected: Boolean = withPlayer) {
            if (offered != expected) wrong += "$name: " + if (offered) "offered" else "missing"
        }
        waitFor(tideCard.title)
        way("Play on Wren's song's sheet", plays(play))
        at = "loose peek"
        waitFor(tideCard.title)
        way("Is this the song? on Wren's song's sheet", shown(asks))
        at = "card"
        waitFor(sharedWords("huddle_friend_more", "Wren"))
        way("Play on Listening now's card", plays(play))
        at = "ask"
        waitFor(sharedWords("huddle_friend_more", "Wren"))
        way("Is this the song? on Listening now's card", shown(asks))
        at = "sheet"
        waitFor(tideCard.title)
        waitFor(back)
        way("Send back on a found song's sheet", shown(back), expected = true)
        way("Play on a song's sheet", plays(play))
        // From here on as the iPhone has it: without the player no song to send either.
        sends = withPlayer
        compose.waitForIdle()
        way("Send back on the sheet of a phone that sends no songs", shown(back))
        at = "loose sheet"
        waitFor(maybe)
        way("Is this the song? on a song's sheet", shown(asks))
        way("Yes, play it on a song's sheet", plays(sharedWords("huddle_maybe_yes")))
        at = "album"
        // Made-up Reef is not here: said once the album's songs are matched.
        waitFor(sharedPlural("huddle_missing_some", 1, "1"))
        way("Play on an album's sheet", shown(sharedPlural("huddle_play_found", 1)))
        at = "past"
        waitFor("Made-up Shore")
        way("Play on a past friend's card", plays(play))
        at = "postcard"
        waitFor("From Wren")
        way("Play on a postcard", plays(sharedWords("huddle_play_card", "${tideCard.title} · ${tideCard.artist}")))
        at = "from"
        showing(sharedWords("huddle_hide"))
        way("Play on Library's card from a friend", plays(play))
        at = "now"
        // Made-up Tide is matched by the time its sheet says so (or after the wait), which is when it would play.
        waitFor(sharedWords("huddle_found"))
        compose.waitForIdle()
        way("a card opened to play at once", "play" in played)
        at = "cards"
        waitFor("From Rook")
        // Every card read, past the first page: from then on Select and a card held to pick are there, or never.
        showing("64 ${sharedPlural("huddle_noun_cards", 64)}")
        way("Shuffle in Sent to you", plays(sharedWords("lib_shuffle")))
        way("Play in Sent to you", plays(sharedWords("lib_play")))
        way("Select in Sent to you", shown(sharedWords("huddle_select_cards")))
        val held = says("From Wren") and SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)
        // Held, a card starts picking once Sent to you is read.
        if (withPlayer) runCatching { compose.waitUntil(5_000) { compose.onAllNodes(held).fetchSemanticsNodes().isNotEmpty() } }
        way("a card held to pick in Sent to you", compose.onAllNodes(held).fetchSemanticsNodes().isNotEmpty())
        at = "plays"
        waitFor(maybe)
        played.clear()
        // A row that would do nothing is no button; one that is, is tapped.
        fun tap(row: SemanticsMatcher): Boolean {
            val button = compose.onAllNodes(row and hasClickAction())
            if (button.fetchSemanticsNodes().isEmpty()) return false
            button.onFirst().performClick()
            compose.waitForIdle()
            return true
        }
        way("a recent play as a button", tap(says(tideCard.title) and !says(maybe)))
        way("a recent play's tap", "along" in played)
        way("a loose recent play as a button", tap(says(maybe)))
        way("Is this the song? on a recent play", shown(asks))
        at = "plays again"
        waitFor(maybe)
        way("a recent play not here as a button", tap(says("Made-up Reef")), expected = true)
        way("a recent play not here asks for the friend's copy", "copy of Made-up Reef" in played, expected = true)
        at = "invite"
        waitFor(sharedWords("huddle_accept_title", "Auk"))
        way("Join and play in an invite", shown(sharedWords("huddle_join_play", tideCard.title)))
        val join = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(sharedWords("huddle_join"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(join)
        way("Join as an invite's main button", join.single().layoutInput.style.color == mainWords, expected = !withPlayer)
        at = "album invite"
        waitFor(sharedWords("huddle_accept_title", "Rook"))
        way("Join and play in an album's invite", shown(sharedWords("huddle_join_play", tideCard.title)), expected = false)
        assertEquals(if (withPlayer) "ways to the player missing" else "ways to the player offered without it", emptyList<String>(), wrong)
    }

    @Test
    fun aFriendsCardWithNoButtonLeavesNoEmptyRow() {
        // U2h-a council r2 nit 4: a song still matched shows Play's 40 dp place only with the player; without it and Send,
        // the card ends under the song, with no 12 dp gap over an empty row.
        var withPlayer by mutableStateOf(true)
        val playing = FriendNow(wren, FriendPlay(wren.id, System.currentTimeMillis(), tideCard), playing = true)
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val features get() = app.features.copy(player = withPlayer, sendSongs = false) } }) {
                Box(Modifier.testTag("card")) { FriendCard(playing, PeekOffer.Waiting, null, "Wren", onPlay = {}, onOpen = {}, onSend = {}, onMore = {}) }
            }
        }
        val tall = compose.onNodeWithTag("card").fetchSemanticsNode().size.height
        withPlayer = false
        compose.waitForIdle()
        val short = compose.onNodeWithTag("card").fetchSemanticsNode().size.height
        assertEquals(with(compose.density) { (40.dp + 12.dp).roundToPx() }, tall - short)
    }

    @Test
    fun aFriendsSongNotHereIsOfferedOnEachOfItsPlacesExactlyWhereThePhoneHasSongFiles() {
        // A phone without them: no ask, no fetch and no words of one, nor room or a tap for it.
        val near = wren.copy(level = Messages.FILE_LEVEL)
        val now = System.currentTimeMillis()
        val card = Received("c-tide", wren.id, now, Card(CardKind.SONG, listOf(tideCard)))
        val album = Received("c-album", wren.id, now, Card(CardKind.ALBUM, listOf(tideCard, tideCard.copy(title = "Made-up Reef"))))
        fun playing(friend: Friend) = HuddleState(name = "Kit", friends = listOf(friend), live = mapOf(friend.id to Message.Now("n-1", now - 10_000, tideCard, NowState.PLAYING, 120_000)))
        var has by mutableStateOf(true)
        var at by mutableStateOf("")
        runBlocking {
            HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(near)) }
            assertTrue(history().keep(listOf(card, album), listOf(FriendPlay(wren.id, now - 3_600_000, tideCard)), playsFrom = 0))
        }
        compose.setContent {
            Shell(
                graph = { app ->
                    object : UiGraph by app {
                        override val features get() = app.features.copy(songFiles = has, sendSongs = false)
                        override val cardMatcher = MutableStateFlow(cardMatcher(emptyList()))
                    }
                },
            ) {
                when (at) {
                    "their sheet" -> PeekSheet(near, playing(near), cardMatcher(emptyList()), onPlayer = {}, onPage = {}, onSheet = {})
                    "an older KJB's sheet" -> PeekSheet(wren, playing(wren), cardMatcher(emptyList()), onPlayer = {}, onPage = {}, onSheet = {})
                    "playing now" -> Box(Modifier.testTag("card")) { FriendCard(FriendNow(near, FriendPlay(wren.id, now, tideCard), playing = true), PeekOffer.Missing, CopyState.Offer, "Wren", onPlay = {}, onOpen = {}, onSend = {}, onMore = {}) }
                    "a card's sheet" -> ReceivedHost(card.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "an album's rows" -> ReceivedHost(album.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "a recent play" -> HuddleHistoryPage(Page.HuddlePlays(wren.id))
                }
            }
        }
        val copy = sharedWords("huddle_get_copy", "Wren")
        val get = sharedWords("huddle_get_it")
        val older = sharedWords("huddle_get_old", "Wren")
        val missing = sharedWords("huddle_copy_missing", "Wren")
        val row = says(tideCard.title) and hasClickAction()
        fun offered() = listOf(copy, get, older, missing).filter(::shown) + listOf("a tap").filter { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        fun size() = compose.waitForIdle().let {
            when (at) {
                "playing now" -> compose.onNodeWithTag("card").fetchSemanticsNode().size.height.toFloat()
                "a card's sheet" -> -compose.onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
                else -> 0f
            }
        }
        val places = listOf("their sheet" to listOf(copy), "an older KJB's sheet" to listOf(older), "playing now" to listOf(copy), "a card's sheet" to listOf(copy, missing), "an album's rows" to listOf(get), "a recent play" to listOf(copy, "a tap"))
        val said = mutableListOf<String>()
        for ((place, words) in places) {
            has = true
            at = place
            compose.waitForIdle()
            waitFor(words.first())
            said += "$place, with: ${offered()}"
            val tall = size()
            val line = if (place == "a card's sheet") compose.onNodeWithText(missing).fetchSemanticsNode().size.height else 0
            has = false
            compose.waitForIdle()
            said += "$place, without: ${offered()}"
            val room = with(compose.density) { mapOf("playing now" to (48.dp + 12.dp).toPx(), "a card's sheet" to (52.dp + 24.dp + 10.dp).toPx() + line)[place] ?: 0f }
            if (abs(tall - size() - room) > 1f) said += "$place keeps the button's room: ${tall - size()} of $room px gone"
        }
        assertEquals(places.flatMap { (place, words) -> listOf("$place, with: $words", "$place, without: []") }.joinToString("\n"), said.joinToString("\n"))
    }

    @Test
    fun withoutThePlayerACardsSheetStillGetsASongNotHereAndAsksAboutAnotherCopy() {
        // U2h-c council r1: neither needs the player nor Send, so the sheet keeps its buttons.
        // The history keeps a card's file only with an id as phones make them and the parts its size takes (Messages.cardOf).
        val file = SongFile("h-tide", "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "host", 4_000_000, 4, Long.MAX_VALUE)
        val matcher = MutableStateFlow(cardMatcher(emptyList()))
        val cards = MutableStateFlow(emptyMap<String, IncomingFile>())
        val done = mutableListOf<String>()
        var plays by mutableStateOf(true)
        var player by mutableStateOf(false)
        runBlocking {
            HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren.copy(level = Messages.FILE_LEVEL))) }
            assertTrue(history().keep(listOf(Received("c-tide", wren.id, System.currentTimeMillis(), Card(CardKind.SONG, listOf(tideCard), file = file))), playsFrom = 0))
        }
        compose.setContent {
            Shell(
                graph = { app ->
                    object : UiGraph by app {
                        override val features get() = app.features.copy(player = player, sendSongs = false)
                        override val cardMatcher = matcher
                        override fun plays(ending: String) = plays
                        override val songFiles = object : SongFilesPort by app.songFiles {
                            override val cards = cards
                            override suspend fun getCopy(friendId: String, song: CardSong): Boolean = true.also { done += "copy" }
                            override suspend fun download(fileId: String) { done += "get $fileId" }
                            override suspend fun decline(fileId: String): Boolean = true.also { done += "no $fileId" }
                        }
                    }
                },
            ) { ReceivedHost("c-tide", onPlayer = {}, onSendBack = {}, onClose = {}) }
        }
        val copy = sharedWords("huddle_get_copy", "Wren")
        val get = sharedWords("huddle_get_it")
        val no = sharedWords("huddle_file_no_thanks")
        showing(copy)
        compose.onNodeWithText(copy).performClick()
        compose.waitForIdle()
        // Another copy of it is here by now, so the sheet asks about theirs.
        matcher.value = cardMatcher(listOf(tide))
        cards.value = mapOf(file.fileId to IncomingFile(file.fileId, wren.id, tideCard, file, FileStage.OTHER_COPY))
        showing(get)
        for (button in listOf(no, get)) {
            compose.onNodeWithText(button).performClick()
            compose.waitForIdle()
        }
        assertEquals(listOf("copy", "no ${file.fileId}", "get ${file.fileId}"), done)
        // Theirs in a format this phone can't play: not asked about, the song here as any, and without it here the button says why.
        plays = false
        compose.waitForIdle()
        val question = sharedWords("huddle_file_other_copy")
        assertEquals(emptyList<String>(), listOf(get, no, question).filter(::shown))
        assertTrue(shown(sharedWords("huddle_found")))
        matcher.value = cardMatcher(emptyList())
        showing(sharedWords("huddle_file_never_plays"))
        assertEquals(emptyList<String>(), listOf(get, no, question).filter(::shown))
        // The song here on another album: maybe it, and with the player that is what is asked.
        matcher.value = cardMatcher(listOf(tide.copy(album = "Another Album")))
        showing(sharedWords("huddle_maybe"))
        assertEquals(emptyList<String>(), listOf(get, no, question).filter(::shown))
        player = true
        showing(sharedWords("huddle_maybe_title"))
        assertEquals(emptyList<String>(), listOf(get, no, question).filter(::shown))
    }

    @Test
    fun aSongHereAlreadyThatThisPhoneCannotPlaySaysSoOnItsCardItsSheetAnAlbumsRowAndARecentPlay() {
        // U2h-c council r2: the same audio came before in a format the iPhone can't play, so it is not in the library, and
        // getting it again would bring the same. In a format it plays, all four are as they were.
        val file = SongFile("h-tide", "opus", "Zm9vYmFyYmF6cXV4MTIzNA", "host", 4_000_000, 4, Long.MAX_VALUE)
        val now = System.currentTimeMillis()
        val card = Received("c-tide", wren.id, now, Card(CardKind.SONG, listOf(tideCard), file = file))
        val album = Received("c-album", wren.id, now, Card(CardKind.ALBUM, listOf(tideCard, tideCard.copy(title = "Made-up Reef"))))
        val incoming = MutableStateFlow(emptyMap<String, IncomingFile>())
        var at by mutableStateOf("postcard")
        runBlocking {
            HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren.copy(level = Messages.FILE_LEVEL))) }
            assertTrue(history().keep(listOf(card, album), listOf(FriendPlay(wren.id, now - 3_600_000, tideCard)), playsFrom = 0))
        }
        compose.setContent {
            Shell(
                graph = { app ->
                    object : UiGraph by app {
                        override val cardMatcher = MutableStateFlow(cardMatcher(emptyList()))
                        override val songFiles = object : SongFilesPort by app.songFiles { override val cards = incoming }
                    }
                },
            ) {
                when (at) {
                    "postcard" -> KeptPostcard(card, "Wren", friendColor(wren.id), cardMatcher(emptyList()), tilt = 0f, onOpen = {}, onPlay = {})
                    "sheet" -> ReceivedHost(card.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "album" -> ReceivedHost(album.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "play" -> HuddleHistoryPage(Page.HuddlePlays(wren.id))
                }
            }
        }
        val cannotPlay = sharedWords("huddle_file_cannot_play")
        val found = sharedWords("huddle_found")
        val notHere = sharedWords("huddle_not_found")
        val copy = sharedWords("huddle_get_copy", "Wren")
        // An album's row says Not in your library of any song not matched, before its file's words.
        val expected = listOf(
            "postcard opus" to listOf(cannotPlay),
            "sheet opus" to listOf(cannotPlay),
            "album opus" to listOf(cannotPlay, notHere),
            "play opus" to listOf(cannotPlay),
            "postcard mp3" to listOf(notHere),
            "sheet mp3" to listOf(copy, notHere),
            "album mp3" to listOf(found, notHere),
            "play mp3" to listOf(found),
        )
        val said = expected.map { (name, words) ->
            val (place, ext) = name.split(' ')
            at = place
            incoming.value = mapOf(file.fileId to IncomingFile(file.fileId, wren.id, tideCard, file, FileStage.SAVED, saved = "kjb-docs:/Made-up Tide.$ext", at = now, had = true))
            compose.waitForIdle()
            compose.waitUntil("$name says ${words.first()}", 5_000) { shown(words.first()) }
            name to listOf(cannotPlay, found, copy, notHere).filter(::shown)
        }
        assertEquals(expected, said)
    }

    @Test
    fun aSongThatDidNotComeAndThatThisPhoneCannotPlayIsNotAskedForAgainAnywhere() {
        // U2h-c2: the friend's phone would send the same file. A format the iPhone plays, and Android, ask as before.
        val file = SongFile("h-tide", "opus", "Zm9vYmFyYmF6cXV4MTIzNA", "host", 4_000_000, 4, Long.MAX_VALUE)
        val now = System.currentTimeMillis()
        val card = Received("c-tide", wren.id, now, Card(CardKind.SONG, listOf(tideCard), file = file))
        // The album's other song is here, so the one Get it a row can show is the first song's.
        val here = song("Music/Auk/Harbour.mp3", title = "Harbour", artist = "Auk", album = "Lights", durationMs = 200_000)
        val album = Received("c-album", wren.id, now, Card(CardKind.ALBUM, listOf(tideCard, CardSong("Harbour", "Auk", "Lights", 200_000))))
        val incoming = MutableStateFlow(emptyMap<String, IncomingFile>())
        val done = mutableListOf<String>()
        var at by mutableStateOf("postcard")
        var iphone by mutableStateOf(true)
        runBlocking {
            HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren.copy(level = Messages.FILE_LEVEL))) }
            assertTrue(history().keep(listOf(card, album), listOf(FriendPlay(wren.id, now - 3_600_000, tideCard)), playsFrom = 0))
        }
        compose.setContent {
            Shell(
                graph = { app ->
                    object : UiGraph by app {
                        override val cardMatcher = MutableStateFlow(cardMatcher(listOf(here)))
                        override fun plays(ending: String) = if (iphone) ending != "opus" else app.plays(ending)
                        override val songFiles = object : SongFilesPort by app.songFiles {
                            override val cards = incoming
                            override suspend fun getCopy(friendId: String, song: CardSong): Boolean = true.also { done += "copy" }
                            override suspend fun askAgain(fileId: String): Boolean = true.also { done += "ask again" }
                        }
                    }
                },
            ) {
                when (at) {
                    "postcard" -> KeptPostcard(card, "Wren", friendColor(wren.id), cardMatcher(emptyList()), tilt = 0f, onOpen = {}, onPlay = {})
                    "sheet" -> ReceivedHost(card.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "album" -> ReceivedHost(album.id, onPlayer = {}, onSendBack = {}, onClose = {})
                    "play" -> HuddleHistoryPage(Page.HuddlePlays(wren.id))
                }
            }
        }
        val never = sharedWords("huddle_file_never_plays")
        val notHere = sharedWords("huddle_not_found")
        val getIt = sharedWords("huddle_get_it")
        val copy = sharedWords("huddle_get_copy", "Wren")
        val expected = mutableListOf<Pair<String, List<String>>>()
        val said = mutableListOf<Pair<String, List<String>>>()
        for ((stage, why, button) in listOf(
            Triple(FileStage.FAILED, sharedWords("huddle_file_failed"), sharedWords("huddle_get_failed")),
            Triple(FileStage.NO_ROOM, sharedWords("huddle_file_no_room"), sharedWords("huddle_get_no_room")),
            Triple(FileStage.EXPIRED, sharedWords("huddle_file_expired"), sharedWords("huddle_file_ask_again", "Wren")),
        )) for ((phone, ext) in listOf(true to "opus", true to "mp3", false to "opus")) for (place in listOf("postcard", "sheet", "album", "play")) {
            val name = "$stage $ext, an iPhone: $phone, $place"
            // What it says, then what a tap does.
            expected += name to if (phone && ext == "opus") {
                listOfNotNull(never, notHere.takeIf { place == "album" })
            } else {
                when (place) {
                    "postcard" -> listOf(why)
                    "sheet" -> listOf(why, button, if (stage == FileStage.EXPIRED) "ask again" else "copy")
                    "album" -> listOf(why, notHere, getIt, "copy")
                    else -> listOf(why, copy, "copy")
                }
            }
            done.clear()
            at = place
            iphone = phone
            incoming.value = mapOf(file.fileId to IncomingFile(file.fileId, wren.id, tideCard, file.copy(ext = ext), stage, at = now))
            compose.waitForIdle()
            compose.waitUntil("$name says why", 5_000) { shown(never) || shown(why) }
            val words = listOf(never, why, button, notHere, getIt, copy).filter(::shown)
            when (place) {
                "sheet" -> compose.onAllNodes(hasText(button) or hasText(never)).onLast().performClick()
                "album" -> if (getIt in words) compose.onNodeWithText(getIt).performClick()
                "play" -> compose.onAllNodes(hasContentDescription(tideCard.title, substring = true)).onFirst().performClick()
            }
            compose.waitForIdle()
            said += name to words + done
        }
        assertEquals(expected.joinToString("\n"), said.joinToString("\n"))
    }

    @Test
    fun aCardsSheetWithNoButtonLeavesNoRoomForOne() {
        // U2h-a council r3 nit 6: a song still matched, one found, and an album, on a phone with neither the player nor Send.
        // With them, a song's Play has its 52 dp place, an album Send back, over the 24 dp round them.
        var withBoth by mutableStateOf(true)
        val matcher = MutableStateFlow<CardMatcher?>(null)
        var id by mutableStateOf("c-tide")
        val now = System.currentTimeMillis()
        runBlocking {
            HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) }
            assertTrue(history().keep(listOf(Received("c-tide", wren.id, now, Card(CardKind.SONG, listOf(tideCard))), Received("c-album", wren.id, now, Card(CardKind.ALBUM, listOf(tideCard, tideCard.copy(title = "Made-up Reef"))))), playsFrom = 0))
        }
        compose.setContent {
            Shell(
                graph = { app ->
                    object : UiGraph by app {
                        override val features get() = app.features.copy(player = withBoth, sendSongs = withBoth && id == "c-album")
                        override val cardMatcher = matcher
                    }
                },
            ) { ReceivedHost(id, onPlayer = {}, onSendBack = {}, onClose = {}) }
        }
        fun top() = compose.waitForIdle().let { compose.onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y }
        for ((card, words, here) in listOf(Triple("c-tide", tideCard.title, null), Triple("c-tide", tideCard.title, cardMatcher(listOf(tide))), Triple("c-album", "Made-up Reef", null))) {
            withBoth = true
            id = card
            matcher.value = here
            showing(words)
            val offered = top()
            withBoth = false
            assertEquals("$card, here: ${here != null}", with(compose.density) { (52.dp + 24.dp).toPx() }, top() - offered, 1f)
        }
    }

    @Test
    fun anAlbumsOrPlaylistsCardWithNoneOfItsSongsHereLeavesNoRoomForPlay() {
        // Where Send back doesn't show either: from a friend on the iPhone, and on Android a card you sent or a past
        // friend's. With a song of it here, Play shows, in its 52 dp place and the 24 dp round it.
        var plays by mutableStateOf(false)
        var sends by mutableStateOf(false)
        var id by mutableStateOf("c-album")
        val matcher = MutableStateFlow<CardMatcher?>(null)
        val now = System.currentTimeMillis()
        fun album(id: String) = Card(CardKind.ALBUM, listOf(tideCard, tideCard.copy(title = "Made-up $id")))
        val playlist = album("c-playlist").copy(kind = CardKind.PLAYLIST, name = "Night drive")
        runBlocking {
            HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren), past = listOf(PastFriend("f-gone", "Auk", now))) }
            assertTrue(history().keep(listOf(Received("c-album", wren.id, now, album("c-album")), Sent("c-sent", wren.id, now, album("c-sent"), delivered = true), Received("c-past", "f-gone", now, album("c-past")), Received("c-playlist", wren.id, now, playlist)), playsFrom = 0))
        }
        compose.setContent {
            Shell(
                graph = { app ->
                    object : UiGraph by app {
                        override val features get() = app.features.copy(player = plays, sendSongs = sends)
                        override val cardMatcher = matcher
                    }
                },
            ) { ReceivedHost(id, onPlayer = {}, onSendBack = {}, onClose = {}) }
        }
        fun top() = compose.waitForIdle().let { compose.onNodeWithTag(SHEET_HANDLE_TAG, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y }
        val said = mutableListOf<String>()
        val cards = listOf("c-album" to false, "c-sent" to true, "c-past" to true, "c-playlist" to false)
        val play = sharedPlural("huddle_play_found", 1)
        for ((card, send) in cards) {
            for (here in listOf(emptyList(), listOf(tide))) {
                plays = false
                sends = send
                id = card
                matcher.value = cardMatcher(here)
                showing("Made-up $card")
                val without = top()
                plays = true
                said += "$card, ${here.size} here: ${((without - top()) / compose.density.density).roundToInt()} dp${if (shown(play)) ", $play" else ""}"
            }
        }
        // A friend's, with none of its songs here and Play on: Send back keeps its own.
        id = "c-album"
        matcher.value = cardMatcher(emptyList())
        showing("Made-up c-album")
        sends = false
        val without = top()
        sends = true
        showing(sharedWords("huddle_send_back"))
        said += "Send back: ${((without - top()) / compose.density.density).roundToInt()} dp"
        assertEquals((cards.flatMap { (card) -> listOf("$card, 0 here: 0 dp", "$card, 1 here: 76 dp, $play") } + "Send back: 76 dp").joinToString("\n"), said.joinToString("\n"))
    }

    private fun shown(words: String) = compose.onAllNodes(says(words)).fetchSemanticsNodes().isNotEmpty()

    /** Waits for [words] on the screen, and fails if they never come. */
    private fun showing(words: String) {
        waitFor(words)
        assertTrue("$words shows", shown(words))
    }

    @Test
    fun huddleKeepsTheGraphsHuddleInFrontWhileItIsShown() {
        val fronts = mutableListOf<Job>()
        var shown by mutableStateOf(true)
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override fun huddleInFront(): Job = Job().also { fronts += it } } }) {
                if (shown) HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = LedgerState())
            }
        }
        compose.waitForIdle()
        assertEquals(1, fronts.size)
        assertTrue(fronts.single().isActive)
        shown = false
        compose.waitForIdle()
        assertTrue(fronts.single().isCancelled)
    }

    @Test
    fun androidsHuddleInFrontKeepsHuddlePushQuietTillItIsCancelled() {
        val activity = compose.activity
        shadowOf(activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifications = shadowOf(activity.getSystemService(NotificationManager::class.java))
        val push = HuddleGraph.push(activity)
        val card = Card(CardKind.SONG, listOf(CardSong("Made-up Tide", "Made-up Band", "Made-up Album", 300_000)))
        val front = AndroidUiGraph(activity, activity.resources, ToastState()).huddleInFront()
        // A card that comes while KJB is in front shows in KJB, with no notification.
        runBlocking { push.received(wren, Message.Share("m-1", 1, card)) }
        assertTrue(notifications.allNotifications.none { it.extras.getString(Notification.EXTRA_TITLE) == "Wren" })
        runBlocking { front.cancelAndJoin() }
        runBlocking { push.received(wren, Message.Share("m-2", 2, card)) }
        assertTrue(notifications.allNotifications.any { it.extras.getString(Notification.EXTRA_TITLE) == "Wren" })
    }

    @Test
    fun anAskThatWaitsShowsItsNotificationAndASendOfItThatDoesNotGoSaysSo() {
        val activity = compose.activity
        val wma = song("Music/Made up/Made-up Tide.wma", title = tideCard.title, artist = tideCard.artist, album = tideCard.album, durationMs = tideCard.durationMs)
        shadowOf(activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifications = shadowOf(activity.getSystemService(NotificationManager::class.java))
        fun asked(name: String) = notifications.allNotifications.filter { it.extras.getString(Notification.EXTRA_TITLE) == activity.getString(R.string.huddle_file_wants, name, tideCard.title) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        fun library(read: SongsRead) = LibraryGraph.putRepository(LibraryRepository(FakeLibrarySource(read), flowOf(Settings()), scope))
        /** A friend of this test alone, as their ask can stay in the song files' book. Nothing can be sealed for them, so nothing goes to a server. */
        fun asks(name: String) = wren.copy(id = "f-asks-$name", name = name, outKey = "k").also { friend ->
            val want = Message.CampSignal("m-want", 1, null, CampSignalType.WANT, song = tideCard)
            inTime("$name's ask") {
                HuddleFiles.of(activity).change { it.copy(name = "Kit", friends = it.friends + friend) }
                HuddleGraph.files(activity).received(friend, want)
                HuddleGraph.push(activity).received(friend, want)
            }
        }
        val before = library(SongsRead.Unavailable("made up: no All files access"))
        try {
            asks("Rook")
            val send = asked("Rook").single().actions.first()
            assertEquals(activity.getString(R.string.huddle_file_send_again), send.title.toString())
            // Read now, and a song no KJB plays: here, so not gone, but none to send.
            library(SongsRead.Songs(listOf(wma)))
            inTime("the look for the song") { assertNull(HuddleGraph.files(activity).canSend(HuddleGraph.files(activity).asks.value.single { it.friendId == "f-asks-Rook" })) }
            send.actionIntent.send()
            runCatching { pumped(10_000) { ShadowToast.shownToastCount() > 0 } }
            assertEquals(sharedWords("huddle_file_not_sent"), ShadowToast.getTextOfLatestToast())
            assertEquals("there to be tried again", 1, asked("Rook").size)
            // Asked for once the library is read, it is answered at once: nothing to choose.
            val auk = asks("Auk")
            assertEquals("Auk's notification", 0, asked("Auk").size)
            assertEquals("Auk's ask", emptyList<ResendAsk>(), HuddleGraph.files(activity).asks.value.filter { it.friendId == auk.id })
        } finally {
            LibraryGraph.putRepository(before)
            scope.cancel()
        }
    }

    @Test
    fun anAskWhoseSongCantBeSentHasNotNowAlone() {
        val activity = compose.activity
        val wants = ResendAsk(wren.id, tideCard, null, null, 1)
        runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        val looked = AtomicInteger()
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override val asks = MutableStateFlow(listOf(wants))
                        override suspend fun canSend(ask: ResendAsk): Boolean? = null.also { looked.incrementAndGet() }
                    }
                }
            }) { HuddlePage(onBack = {}) }
        }
        waitFor(sharedWords("huddle_file_wants", "Wren", tideCard.title))
        pumped(5_000) { looked.get() > 0 }
        compose.waitForIdle()
        assertEquals(listOf(sharedWords("huddle_file_not_now")), listOf("huddle_file_send_again", "huddle_file_gone", "huddle_file_not_now").map { sharedWords(it) }.filter { compose.onAllNodes(hasText(it)).fetchSemanticsNodes().isNotEmpty() })
    }

    @Test
    fun aFriendsResendAskSendsAndANotNowGoesThroughTheGraphsSongFiles() {
        val activity = compose.activity
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
        val again = ResendAsk(wren.id, lantern, "h-lantern", "file-lantern", 1)
        val wants = ResendAsk(wren.id, lantern.copy(title = "Brass Bell"), null, null, 2)
        val asks = MutableStateFlow(listOf(again))
        val sent = mutableListOf<ResendAsk>()
        val dismissed = mutableListOf<ResendAsk>()
        runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override val asks = asks
                        override suspend fun canSend(ask: ResendAsk): Boolean = ask == again
                        override suspend fun sendAgain(ask: ResendAsk): Boolean = true.also { sent += ask }
                        override suspend fun dismiss(ask: ResendAsk): Boolean = true.also { dismissed += ask }
                    }
                }
            }) { HuddlePage(onBack = {}) }
        }
        val asking = activity.getString(R.string.huddle_file_asks, "Wren", "Paper Lantern")
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(asking)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(asking).assertExists()
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(activity.getString(R.string.huddle_file_send_again))).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(activity.getString(R.string.huddle_file_send_again)).performClick()
        runCatching { pumped(5_000) { sent.isNotEmpty() } }
        assertEquals(listOf(again), sent)
        asks.value = listOf(wants)
        val wanting = activity.getString(R.string.huddle_file_wants, "Wren", "Brass Bell")
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(wanting)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(activity.getString(R.string.huddle_file_not_now)).performClick()
        runCatching { pumped(5_000) { dismissed.isNotEmpty() } }
        assertEquals(listOf(wants), dismissed)
    }

    @Test
    fun whatLeavesYourPhoneSaysEachThingOnlyWhereItIsTrue() {
        var change by mutableStateOf<(UiFeatures) -> UiFeatures>({ it })
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit") } }
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val features get() = change(app.features) } }) { HuddlePage(onBack = {}) }
        }
        showing(sharedWords("huddle_paste"))
        compose.onNodeWithContentDescription(sharedWords("menu_more")).performClick()
        compose.onNodeWithText(sharedWords("huddle_privacy_title")).performClick()
        val all = listOf("", "_songs", "_files", "_copy", "_tells", "_plays", "_server", "_wake", "_wake_iphone", "_address", "_camp", "_camp_songs", "_camp_open", "_camp_files", "_camp_requests", "_invite")
        fun saysAllBut(vararg left: String) {
            val said = all - left.toSet()
            // By its whole text: one that is part of another is not taken for it.
            fun drawn() = all.filter { compose.onAllNodes(hasText(sharedWords("huddle_privacy$it"))).fetchSemanticsNodes().isNotEmpty() }
            runCatching { compose.waitUntil(5_000) { drawn() == said } }
            assertEquals(said, drawn())
        }
        // Android as it is.
        saysAllBut("_wake_iphone")
        // The iPhone as it is: its Camps, songs, song files and Settings on.
        change = { it.copy(camp = true, wakesItself = false, sendSongs = true, songFiles = true, tools = true) }
        saysAllBut("_wake")
        // No Settings, so no word of a choice there.
        change = { it.copy(camp = true, wakesItself = false, sendSongs = true, songFiles = true, tools = false) }
        saysAllBut("_wake", "_copy")
        change = { it.copy(camp = true, wakesItself = true, sendSongs = false, songFiles = true, tools = true) }
        saysAllBut("_wake_iphone", "_songs")
        change = { it.copy(camp = true, wakesItself = true, sendSongs = true, songFiles = false, tools = true) }
        saysAllBut("_wake_iphone", "_files", "_copy")
        // Without the Camp.
        change = { it.copy(camp = false, wakesItself = false, sendSongs = true, songFiles = true, tools = true) }
        saysAllBut("_wake", "_camp", "_camp_songs", "_camp_open", "_camp_files", "_camp_requests")
    }

    @Test
    fun aPhoneWithNoBackupFileOffersNoBackupPassphrase() {
        var backups by mutableStateOf(true)
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit") } }
        compose.setContent {
            Shell(graph = { app -> object : UiGraph by app { override val features get() = app.features.copy(backupFiles = backups) } }) { HuddlePage(onBack = {}) }
        }
        showing(sharedWords("huddle_paste"))
        compose.onNodeWithContentDescription(sharedWords("menu_more")).performClick()
        compose.onNodeWithText(sharedWords("huddle_passphrase_title")).assertExists()
        backups = false
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("huddle_passphrase_title")).assertDoesNotExist()
        compose.onNodeWithText(sharedWords("huddle_privacy_title")).assertExists()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    fun theBackupPassphrasesFieldsAndButtonsAreReachedOnASmallPhoneWithTheLargestText() = passphraseReached()

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun theBackupPassphrasesFieldsAndButtonsAreReachedOnASmallPhone() = passphraseReached()

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun theBackupPassphrasesFieldsAndButtonsAreReachedOnASmallPhoneOverTheKeyboard() = passphraseReached(keyboard = 260.dp)

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    fun theBackupPassphrasesFieldsAndButtonsAreReachedOnASmallPhoneOverTheKeyboardWithTheLargestText() = passphraseReached(keyboard = 260.dp)

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    fun theBackupPassphrasesFieldsAndButtonsAreReachedOnASmallPhoneAsTheKeyboardComesUpToAField() = passphraseReached(keyboard = 260.dp, typing = true)

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun theBackupPassphrasesCardLiesBetweenTheBarsOnASmallPhone() = passphraseReached(bars = true)

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    fun theBackupPassphrasesCardLiesBetweenTheBarsOnASmallPhoneWithTheLargestText() = passphraseReached(bars = true)

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    fun theBackupPassphrasesCardLiesBetweenTheBarsOnASmallPhoneOverTheKeyboard() = passphraseReached(keyboard = 260.dp, bars = true)

    @Test
    @Config(qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2f)
    fun theBackupPassphrasesCardLiesBetweenTheBarsOnASmallPhoneOverTheKeyboardWithTheLargestText() = passphraseReached(keyboard = 260.dp, bars = true)

    /**
     * The passphrase dialog's two fields and two buttons, each whole on what [keyboard] and [bars] (a status bar of 24 dp and a
     * button bar of 48 dp) leave of the screen, after one scroll of the card: never performScrollTo, which goes on for ever where
     * a card stays put. The card keeps its 24 dp from them. [typing]: the first field has focus.
     */
    private fun passphraseReached(keyboard: Dp = 0.dp, typing: Boolean = false, bars: Boolean = false) {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit") } }
        compose.setContent { Shell { HuddlePage(onBack = {}) } }
        waitFor(sharedWords("menu_more"))
        compose.onNodeWithContentDescription(sharedWords("menu_more")).performClick()
        compose.onNodeWithText(sharedWords("huddle_passphrase_title")).performClick()
        waitFor(sharedWords("huddle_passphrase_text"))
        val decor = ShadowDialog.getLatestDialog().window!!.decorView
        assertEquals("the window", 320.dp to 568.dp, with(compose.density) { decor.width.toDp() to decor.height.toDp() })
        fun scrolledTo(name: String): SemanticsNodeInteraction {
            val node = compose.onNodeWithText(sharedWords(name))
            val card = compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(sharedWords(name))))
            val (at, room) = node.getUnclippedBoundsInRoot() to card.getBoundsInRoot()
            val by = with(compose.density) { (if (at.top < room.top) at.top - room.top else (at.bottom - room.bottom).coerceAtLeast(0.dp)).toPx() }
            card.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
            return node
        }
        if (typing) scrolledTo("huddle_passphrase_field").performClick().assertIsFocused()
        val (status, buttons) = if (bars) 24.dp to 48.dp else 0.dp to 0.dp
        if (bars || keyboard > 0.dp) {
            compose.runOnUiThread {
                decor.setOnApplyWindowInsetsListener { view, insets ->
                    val given = WindowInsets.Builder(insets)
                    with(compose.density) {
                        if (bars) given.setInsets(WindowInsets.Type.statusBars(), Insets.of(0, status.roundToPx(), 0, 0)).setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, buttons.roundToPx()))
                        if (keyboard > 0.dp) given.setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard.roundToPx())).setVisible(WindowInsets.Type.ime(), true)
                    }
                    view.onApplyWindowInsets(given.build())
                }
                decor.requestApplyInsets()
            }
            compose.waitForIdle()
        }
        val screen = compose.onNode(isRoot() and hasAnyDescendant(hasText(sharedWords("huddle_passphrase_text")))).getUnclippedBoundsInRoot()
        assertTrue("the root in a window of 568 dp: $screen", screen.bottom in 567.dp..569.dp)
        val free = DpRect(screen.left, screen.top + status, screen.right, screen.bottom - maxOf(buttons, keyboard))
        fun DpRect.within(room: DpRect) = left >= room.left && top >= room.top && right <= room.right && bottom <= room.bottom
        val whole = listOf("huddle_passphrase_field", "huddle_passphrase_again", "remove_cancel", "huddle_passphrase_set").map { name ->
            val node = scrolledTo(name)
            val at = node.getUnclippedBoundsInRoot()
            // Cut off by nothing, on no side.
            Triple(name, at.bottom - at.top >= 48.dp, at == node.getBoundsInRoot() && at.within(free))
        }
        assertEquals(whole.map { (name) -> Triple(name, true, true) }, whole)
        val card = compose.onNode(hasScrollAction() and hasAnyDescendant(hasText(sharedWords("huddle_passphrase_set")))).getUnclippedBoundsInRoot()
        assertTrue("the card at $card, free is $free", card.within(DpRect(free.left + 24.dp, free.top + 24.dp, free.right - 24.dp, free.bottom - 24.dp)))
    }

    @Test
    fun theExamplePostcardSaysWhatItIsToTalkBack() {
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState(name = "Kit", friends = listOf(wren)) } }
        compose.setContent { Shell { HuddlePage(onBack = {}) } }
        val example = sharedWords("huddle_example")
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasContentDescription(example)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNode(hasContentDescription(example)).assertExists()
    }

    @Composable
    private fun Shell(graph: (UiGraph) -> UiGraph = { it }, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val toasts = remember { ToastState() }
        val app = rememberAndroidUiGraph(toasts)
        CompositionLocalProvider(
            LocalNavigator provides nav,
            LocalLedger provides rememberUpdatedState(LedgerState()),
            LocalToasts provides toasts,
            LocalUiGraph provides remember(app) { graph(app) },
        ) { LyrifyTheme(content = content) }
    }
}

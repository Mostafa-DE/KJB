package app.lyrify.ui

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lyrify.BuildConfig
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.SecureRandom
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Invite
import app.lyrify.huddle.Invites
import app.lyrify.huddle.Message
import app.lyrify.huddle.ResendAsk
import app.lyrify.huddle.SongFilesPort
import app.lyrify.settings.DockTab
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/** What the Huddle page asks of the phone: an invite from the clipboard, and leave to notify once a friend is there. Made-up names. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-xxhdpi")
class HuddleHostTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val wren = Friend("f-wren", "Wren", "out-w", "in-w", "ok", "ik", "join-w", addedAt = 1)

    @After
    fun forget() = runBlocking {
        HuddleFiles.of(compose.activity).change { HuddleState() }
        Lyrify.settings(compose.activity).update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = false)) }
        Unit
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
        compose.onNodeWithText(activity.getString(R.string.huddle_paste)).performClick()
        val title = sharedWords("huddle_accept_title", "Wren")
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(title).assertExists()
    }

    @Test
    fun huddleAsksToNotifyOnceItHasAFriendAndNotBefore() {
        val activity = compose.activity
        runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Kit") } }
        compose.setContent { Shell { HuddleHost(invite = null, onInviteTaken = {}, onPlayer = {}, ledger = LedgerState()) } }
        compose.waitForIdle()
        assertNull(shadowOf(activity).lastRequestedPermission)
        runBlocking { HuddleFiles.of(activity).change { it.copy(friends = listOf(wren)) } }
        runCatching { compose.waitUntil(5_000) { shadowOf(activity).lastRequestedPermission != null } }
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList())
        assertTrue(runBlocking { Lyrify.settings(activity).settings.first().nav.huddleNotificationsAsked })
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
        runCatching { compose.waitUntil(5_000) { sent.isNotEmpty() } }
        assertEquals(listOf(again), sent)
        asks.value = listOf(wants)
        val wanting = activity.getString(R.string.huddle_file_wants, "Wren", "Brass Bell")
        runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText(wanting)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(activity.getString(R.string.huddle_file_not_now)).performClick()
        runCatching { compose.waitUntil(5_000) { dismissed.isNotEmpty() } }
        assertEquals(listOf(wants), dismissed)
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

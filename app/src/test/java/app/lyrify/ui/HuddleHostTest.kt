package app.lyrify.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lyrify.BuildConfig
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.SecureRandom
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Invite
import app.lyrify.huddle.Invites
import app.lyrify.settings.DockTab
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

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        CompositionLocalProvider(LocalNavigator provides nav, LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides remember { ToastState() }) { LyrifyTheme(content = content) }
    }
}

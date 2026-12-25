@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Cancelled
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleBackup
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Invites
import app.lyrify.huddle.Match
import app.lyrify.huddle.PendingInvite
import app.lyrify.huddle.Received
import app.lyrify.lyrics.TrackNames
import app.lyrify.settings.DockTab
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.huddle_backup_off
import app.lyrify.sharedui.huddle_backup_on
import app.lyrify.sharedui.huddle_cancel_invite
import app.lyrify.sharedui.huddle_cancel_joined
import app.lyrify.sharedui.huddle_example
import app.lyrify.sharedui.huddle_example_friend
import app.lyrify.sharedui.huddle_example_note
import app.lyrify.sharedui.huddle_example_song
import app.lyrify.sharedui.huddle_file_asks
import app.lyrify.sharedui.huddle_file_gone
import app.lyrify.sharedui.huddle_file_not_now
import app.lyrify.sharedui.huddle_file_not_sent
import app.lyrify.sharedui.huddle_file_send_again
import app.lyrify.sharedui.huddle_file_wants
import app.lyrify.sharedui.huddle_friend_more
import app.lyrify.sharedui.huddle_from
import app.lyrify.sharedui.huddle_gate_text
import app.lyrify.sharedui.huddle_gate_title
import app.lyrify.sharedui.huddle_inbox_title
import app.lyrify.sharedui.huddle_invite
import app.lyrify.sharedui.huddle_invite_card_text
import app.lyrify.sharedui.huddle_listening_now
import app.lyrify.sharedui.huddle_name_title
import app.lyrify.sharedui.huddle_new_count
import app.lyrify.sharedui.huddle_new_name_action
import app.lyrify.sharedui.huddle_new_name_text
import app.lyrify.sharedui.huddle_new_name_title
import app.lyrify.sharedui.huddle_no_answer
import app.lyrify.sharedui.huddle_nobody_playing
import app.lyrify.sharedui.huddle_nobody_playing_text
import app.lyrify.sharedui.huddle_not_playing
import app.lyrify.sharedui.huddle_not_read
import app.lyrify.sharedui.huddle_nothing_yet
import app.lyrify.sharedui.huddle_passphrase_again
import app.lyrify.sharedui.huddle_passphrase_differ
import app.lyrify.sharedui.huddle_passphrase_field
import app.lyrify.sharedui.huddle_passphrase_saved
import app.lyrify.sharedui.huddle_passphrase_set
import app.lyrify.sharedui.huddle_passphrase_short
import app.lyrify.sharedui.huddle_passphrase_text
import app.lyrify.sharedui.huddle_passphrase_title
import app.lyrify.sharedui.huddle_past_title
import app.lyrify.sharedui.huddle_paste
import app.lyrify.sharedui.huddle_paste_none
import app.lyrify.sharedui.huddle_played
import app.lyrify.sharedui.huddle_privacy
import app.lyrify.sharedui.huddle_privacy_address
import app.lyrify.sharedui.huddle_privacy_camp
import app.lyrify.sharedui.huddle_privacy_camp_files
import app.lyrify.sharedui.huddle_privacy_camp_files_iphone
import app.lyrify.sharedui.huddle_privacy_camp_open
import app.lyrify.sharedui.huddle_privacy_camp_requests
import app.lyrify.sharedui.huddle_privacy_camp_songs
import app.lyrify.sharedui.huddle_privacy_copy
import app.lyrify.sharedui.huddle_privacy_files
import app.lyrify.sharedui.huddle_privacy_invite
import app.lyrify.sharedui.huddle_privacy_plays
import app.lyrify.sharedui.huddle_privacy_server
import app.lyrify.sharedui.huddle_privacy_songs
import app.lyrify.sharedui.huddle_privacy_tells
import app.lyrify.sharedui.huddle_privacy_title
import app.lyrify.sharedui.huddle_privacy_wake
import app.lyrify.sharedui.huddle_privacy_wake_iphone
import app.lyrify.sharedui.huddle_private
import app.lyrify.sharedui.huddle_private_nobody
import app.lyrify.sharedui.huddle_private_row_forever
import app.lyrify.sharedui.huddle_private_row_until
import app.lyrify.sharedui.huddle_private_sees
import app.lyrify.sharedui.huddle_profile_title
import app.lyrify.sharedui.huddle_restore_failed
import app.lyrify.sharedui.huddle_restore_one_phone
import app.lyrify.sharedui.huddle_restore_row
import app.lyrify.sharedui.huddle_restore_wrong
import app.lyrify.sharedui.huddle_row_invite
import app.lyrify.sharedui.huddle_save
import app.lyrify.sharedui.huddle_sent
import app.lyrify.sharedui.huddle_title
import app.lyrify.sharedui.huddle_tool_waiting
import app.lyrify.sharedui.huddle_waiting_row
import app.lyrify.sharedui.huddle_waiting_title
import app.lyrify.sharedui.lib_not_saved
import app.lyrify.sharedui.lib_view_all
import app.lyrify.sharedui.menu_more
import app.lyrify.sharedui.remove_cancel
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// Huddle's page (Mix 2 of the approved mockup, handoff/huddle/preview-huddle-v4.html: friends playing now as big cards,
// what they sent as postcards, the others below), Library's friends row with the newest card a friend
// sent, and Huddle's host in the app (plan part 3 and 3b, user decisions 2026-11-22).

/**
 * The card the start screen's "From <name>" row shows of the newest friends sent ([inbox], [Huddle.inbox]), from a friend
 * still here: the newest not opened yet, else the newest card, opened, until it is dismissed (an older one never takes its
 * place); null for none.
 */
@HiddenFromObjC
fun newestCard(state: HuddleState, inbox: List<Received>): Received? {
    val here = state.friends.mapTo(HashSet()) { it.id }
    return inbox.filter { !it.opened && it.friend in here }.maxByOrNull { it.at }
        ?: inbox.filter { it.friend in here }.maxByOrNull { it.at }?.takeUnless { it.dismissed }
}

/** A friend playing now what you play: the same song, or another of the same artist ([sameSong] false). */
@HiddenFromObjC
data class FriendOn(val friend: FriendNow, val sameSong: Boolean)

/**
 * The friends playing now the song [title] by [artist] (case, accents and punctuation aside, [TrackNames.normalize]), then
 * those on another song of that artist: the player's and the Now bar's faces. A song without an artist meets only the
 * same song without one. Those in this phone's Camp ([camp], [campMemberIds]) are left out: they play it with you.
 */
@HiddenFromObjC
fun friendsOn(state: HuddleState, now: Long, title: String, artist: String?, camp: Set<String> = emptySet()): List<FriendOn> {
    val song = TrackNames.normalize(title)
    val by = artist?.let(TrackNames::normalize)?.takeIf(String::isNotEmpty)
    return friendsNow(state, now).filter { it.playing && it.friend.id !in camp }.mapNotNull { friend ->
        val play = friend.play ?: return@mapNotNull null
        when {
            play.song.artist?.let(TrackNames::normalize)?.takeIf(String::isNotEmpty) != by -> null
            TrackNames.normalize(play.song.title) == song -> FriendOn(friend, sameSong = true)
            by != null -> FriendOn(friend, sameSong = false)
            else -> null
        }
    }.sortedByDescending { it.sameSong }
}

/** What Huddle asks before anything else: your name ([NAME], the first time), or another one ([NEW_NAME], taken in a friend's list). */
@HiddenFromObjC
enum class NameGate { NAME, NEW_NAME }

/** The question [state] needs answered first ([NameGate]); null for none. */
@HiddenFromObjC
fun nameGate(state: HuddleState): NameGate? = when {
    state.name == null -> NameGate.NAME
    state.friends.any { it.asksNewName } -> NameGate.NEW_NAME
    else -> null
}

/** [HuddleLive] for [state] at [now] ([friendsNow]); one that can't be read says nothing of a name. */
internal fun huddleLive(state: HuddleState, now: Long): HuddleLive =
    HuddleLive(joined = state.standIn || state.name != null, playing = friendsNow(state, now).filter { it.playing }.map { it.friend.shownName })


// In the composition

/** The newest cards friends sent, as they are kept and opened ([Huddle.inbox]); null until they are read. */
@Composable
fun rememberHuddleInbox(): List<Received>? = rememberHuddle().inbox.collectAsStateWithLifecycle(initialValue = null).value

/**
 * Huddle in the app, once (MainActivity, outside the shell): it syncs while KJB is in front (when it comes to the front,
 * then every 30 s), with no notification of what friends send meanwhile (huddle/HuddlePush.kt), and an [invite] link
 * another app opened asks whether to join ([AcceptInviteSheet]); [onInviteTaken] once it is shown. A song that came with
 * it plays after it ([ReceivedHost]), and [onPlayer] shows the player (the shell's navigator is not here). A friend who
 * joined your invite is greeted once ([JoinedDialog]), with Send a song (the song picker reads [ledger]); a friend who
 * says your name is taken in their list asks for another, once a run of KJB (the Huddle page keeps asking until it is
 * done). Android 13 and later asks once for notifications when the first friend is here (or KJB 4.2 first opens with
 * friends), so their songs and Camps reach the phone while KJB is closed; the iPhone asks again while iOS itself has not
 * ([UiGraph.noticesUndecided]).
 */
@Composable
fun HuddleHost(invite: String?, onInviteTaken: () -> Unit, onPlayer: () -> Unit, ledger: LedgerState) {
    val graph = LocalUiGraph.current
    val huddle = rememberHuddle()
    val scope = rememberCoroutineScope()
    LifecycleStartEffect(huddle, graph) {
        val front = huddle.syncWhileInFront()
        val shown = graph.huddleInFront()
        onStopOrDispose {
            front.cancel()
            shown.cancel()
        }
    }
    val settings = rememberSettingsStore()
    val notificationsAsked by remember(settings) { settings.settings.map { it.nav.huddleNotificationsAsked } }.collectAsStateWithLifecycle(initialValue = true)
    val askNotifications = graph.rememberNoticeAsk()
    var link by rememberSaveable { mutableStateOf<String?>(null) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var sheet by rememberSaveable(stateSaver = HuddleSheetSaver) { mutableStateOf<HuddleSheet?>(null) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var noticeAsked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(invite) {
        if (invite != null) {
            link = invite
            onInviteTaken()
        }
    }
    // Each invite its own sheet: another one's answer isn't this one's, nor does its join, still on its way, close this.
    link?.let { shown -> key(shown) { AcceptInviteSheet(shown, onDismiss = { if (link == shown) link = null }) { received -> opened = received } } }
    ReceivedHost(opened, onPlayer, onSendBack = { sheet = HuddleSheet.SendTo(it) }, playNow = true) { opened = null }
    HuddleSheetsHost(sheet, rememberUpdatedState(ledger), onPlayer, onPage = null) { sheet = it }
    val state = rememberHuddleState() ?: return
    LaunchedEffect(state.friends.isNotEmpty(), notificationsAsked) {
        // noticeAsked last: iOS's answer comes back even to an effect cancelled meanwhile, which must not ask again.
        if (state.friends.isEmpty() || notificationsAsked && !graph.noticesUndecided() || noticeAsked) return@LaunchedEffect
        // Asks first: the stored mark reaching the screen restarts this effect, which may be before update returns. Once a
        // run: iOS says "not determined" until its question is answered.
        noticeAsked = true
        askNotifications()
        settings.update { it.copy(nav = it.nav.copy(huddleNotificationsAsked = true)) }
    }
    state.joined.firstNotNullOfOrNull { id -> state.friends.firstOrNull { it.id == id } }?.let { friend ->
        JoinedDialog(
            friend,
            onSend = {
                scope.launch { huddle.celebrated(friend.id) }
                sheet = HuddleSheet.SendTo(friend.id)
            },
            onDone = { scope.launch { huddle.celebrated(friend.id) } },
        )
    }
    if (!asked && nameGate(state) == NameGate.NEW_NAME) NewNameDialog(state) { asked = true }
}

/** A friend says your name is the name of another of their friends: pick another ([Huddle.setName] tells every friend). */
@Composable
private fun NewNameDialog(state: HuddleState, onDone: () -> Unit) {
    val huddle = rememberHuddle()
    val scope = rememberCoroutineScope()
    val friend = state.friends.firstOrNull { it.asksNewName } ?: return
    NameDialog(
        stringResource(Res.string.huddle_new_name_title),
        state.name.orEmpty(),
        glyph(Glyph.PERSON),
        onDismiss = onDone,
        confirm = stringResource(Res.string.huddle_save),
        text = stringResource(Res.string.huddle_new_name_text, friend.shownName, state.name.orEmpty()),
    ) { name ->
        onDone()
        scope.launch { huddle.setName(name) }
    }
}

/**
 * Huddle's page (Mix 2 of the approved mockup): your name first of all, the first time ([NameGate]); then Listen
 * privately, Listening now (each friend playing as a big card, then Invite), Sent to you (what friends sent as postcards,
 * the newest first), the friends not playing, Past friends (once one left), and the invites waiting. Its "⋯" holds Paste
 * invite, Your name, Backup passphrase (where KJB makes backups) and What leaves your phone. With no friend yet, an empty
 * card invites, and an example postcard shows what a song from a friend looks like. On the bar ([onBack] null) it is a
 * root; from Tools it has Back.
 */
@Composable
fun HuddlePage(onBack: (() -> Unit)?) {
    val toasts = LocalToasts.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    val graph = LocalUiGraph.current
    val files = graph.songFiles
    val asks by files.asks.collectAsStateWithLifecycle()
    val wants by files.wants.collectAsStateWithLifecycle()
    val incoming by files.cards.collectAsStateWithLifecycle()
    // A friend's ask asks again whether its song is here once the library can be read (fx16).
    val library by graph.library.collectAsStateWithLifecycle()
    // While huddle.json can't be read the page waits and says so: nobody is asked their name again.
    val read = rememberHuddleState()
    val state = read?.takeUnless { it.standIn }
    val cards = rememberHuddleInbox()
    val now by rememberNow()
    val matcher = rememberCardMatcher()
    val list = rememberLazyListState()
    val player = { nav.show(FullScreen.Player) }
    if (onBack == null) ReselectToTop(nav.state.reselectsOf(DockTab.HUDDLE)) { list.animateScrollToItem(0) }
    var sheet by rememberSaveable(stateSaver = HuddleSheetSaver) { mutableStateOf<HuddleSheet?>(null) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var playNow by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var profile by rememberSaveable { mutableStateOf(false) }
    // Opened at your photo and name (What's new's Try it): the sheet opens, once for each time it is asked.
    val ask = nav.opened
    var asked by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(ask) {
        if (ask.count != asked && ask.page == Page.Huddle(profile = true)) profile = true
        asked = ask.count
    }
    var passphrase by rememberSaveable { mutableStateOf(false) }
    var privacy by rememberSaveable { mutableStateOf(false) }
    // Never in the saved state: the clipboard may hold more than the invite.
    var pasted by remember { mutableStateOf<String?>(null) }
    val paste: () -> Unit = {
        val text = clipText()
        if (text != null && huddle.parse(text) != null) pasted = text else scope.launch { toasts.show(getString(Res.string.huddle_paste_none)) }
    }
    val gate = state?.let(::nameGate)
    PageFrame(
        topBar = { under, backdrop ->
            val menu: @Composable RowScope.() -> Unit = {
                if (state != null && gate != NameGate.NAME) {
                    // Your face and name (4.3, av1): your photo and name in a sheet.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClickLabel = stringResource(Res.string.huddle_profile_title)) { profile = true }
                            .heightIn(min = 48.dp)
                            .padding(start = 4.dp, end = 10.dp),
                    ) {
                        FriendFace(state.name.orEmpty(), OwnFaceColor, 32.dp, id = HuddlePhotos.OWN)
                        Text(state.name.orEmpty(), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 120.dp))
                    }
                    var open by remember { mutableStateOf(false) }
                    Box {
                        ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.menu_more), { open = true })
                        LyrifyMenu(expanded = open, onDismiss = { open = false }) {
                            MenuRow(stringResource(Res.string.huddle_paste), glyph(Glyph.CONTENT_PASTE), onClick = {
                                open = false
                                paste()
                            })
                            MenuRow(stringResource(Res.string.huddle_name_title), glyph(Glyph.PERSON), detail = state.name, onClick = {
                                open = false
                                profile = true
                            })
                            if (graph.features.backupFiles) {
                                MenuRow(stringResource(Res.string.huddle_passphrase_title), glyph(Glyph.LOCK), detail = stringResource(if (state.backupKey != null) Res.string.huddle_backup_on else Res.string.huddle_backup_off), onClick = {
                                    open = false
                                    passphrase = true
                                })
                            }
                            MenuRow(stringResource(Res.string.huddle_privacy_title), glyph(Glyph.INFO), onClick = {
                                open = false
                                privacy = true
                            })
                        }
                    }
                }
            }
            if (onBack == null) {
                MainTopBar(DockTab.HUDDLE, under, backdrop, actions = menu)
            } else {
                BackTopBar(stringResource(Res.string.huddle_title), under, backdrop, actions = menu, onBack = onBack)
            }
        },
    ) { padding ->
        if (read?.standIn == true) EmptyState(EmptyArt.Icon(glyph(Glyph.ERROR)), stringResource(Res.string.huddle_not_read), Modifier.padding(padding))
        val shown = state ?: return@PageFrame
        if (gate == NameGate.NAME) {
            NameGatePage(Modifier.padding(padding))
            return@PageFrame
        }
        val friends = friendsNow(shown, now, rememberCampView(), rememberCamp().serverNow() ?: now)
        // The friends row's order (faceOrder), so no card moves as nows come; the idle list's order is their latest play's
        // start, which a tick never moves.
        val listening = faceOrder(shown, friends.filter { it.playing || it.paused })
        val names = shown.friends.associate { it.id to it.shownName }
        val inbox = cards?.filter { it.friend in names }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (gate == NameGate.NEW_NAME) {
                item(key = "new name", contentType = "banner") {
                    val asking = shown.friends.first { it.asksNewName }
                    LyrifyCard(Modifier.padding(horizontal = ScreenPadding).fillMaxWidth(), color = LocalBrandColors.current.highlightContainer, contentColor = LocalBrandColors.current.onHighlightContainer) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(stringResource(Res.string.huddle_new_name_text, asking.shownName, shown.name.orEmpty()), style = MaterialTheme.typography.bodyLarge)
                            LyrifyButton(stringResource(Res.string.huddle_new_name_action), onClick = { naming = true }, compact = true)
                        }
                    }
                }
            }
            // A friend's "Ask <name> to send it again" for a song file that expired (item 110), or their "Get <name>'s copy"
            // with Song requests from friends on Ask me (item 140, fx13): Send, if the song is here, or Not now.
            items(asks.filter { it.friendId in names }, key = { "ask ${it.friendId} ${it.fileId} ${it.song}" }, contentType = { "banner" }) { ask ->
                val name = names.getValue(ask.friendId)
                val have by produceState<Boolean?>(null, ask, library) { value = files.canSend(ask) }
                // One answer at a time: a second tap while Send goes is not a second card, nor Not now after it (u6).
                var busy by remember { mutableStateOf(false) }
                LyrifyCard(Modifier.padding(horizontal = ScreenPadding).fillMaxWidth(), color = LocalBrandColors.current.highlightContainer, contentColor = LocalBrandColors.current.onHighlightContainer) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(if (ask.fileId == null) Res.string.huddle_file_wants else Res.string.huddle_file_asks, name, ask.song.title), style = MaterialTheme.typography.bodyLarge)
                        if (have == false) Text(stringResource(Res.string.huddle_file_gone), style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (have == true) {
                                LyrifyButton(stringResource(Res.string.huddle_file_send_again), onClick = {
                                    if (!busy) {
                                        busy = true
                                        scope.launch {
                                            when (files.sendAgain(ask)) {
                                                true -> toasts.show(getString(Res.string.huddle_sent, name))
                                                false -> toasts.say(Res.string.huddle_file_not_sent)
                                                null -> {}
                                            }
                                            busy = false
                                        }
                                    }
                                }, compact = true, icon = glyph(Glyph.SEND))
                            }
                            LyrifyButton(stringResource(Res.string.huddle_file_not_now), onClick = {
                                if (!busy) {
                                    busy = true
                                    scope.launch {
                                        if (!files.dismiss(ask)) toasts.say(Res.string.huddle_no_answer)
                                        busy = false
                                    }
                                }
                            }, compact = true, kind = ButtonKind.SECONDARY)
                        }
                    }
                }
            }
            if (shown.friends.isNotEmpty()) {
                item(key = "private", contentType = "private") {
                    val until = shown.privateUntil?.takeIf { now < it }
                    val chrome = LocalChromeColors.current
                    val colors = MaterialTheme.colorScheme
                    val sharing = shown.friends.count { it.sharePlays }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .padding(horizontal = ScreenPadding)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (until != null) chrome.action else colors.surfaceContainerLow)
                            .toggleable(value = until != null, role = Role.Switch) { on -> if (on) sheet = HuddleSheet.Privately else scope.launch { huddle.listenPrivately(null) } }
                            .heightIn(min = 60.dp)
                            .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    ) {
                        val ink = if (until != null) chrome.onAction else colors.onSurface
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(40.dp).background(if (until != null) lerp(chrome.action, chrome.onAction, 0.16f) else colors.background, RoundedCornerShape(14.dp)),
                        ) {
                            Icon(painterOf(if (until != null) glyph(Glyph.LOCK) else glyph(Glyph.HEADPHONES)), contentDescription = null, tint = if (until != null) ink else colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(Res.string.huddle_private), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), color = ink)
                            Text(
                                when (until) {
                                    null -> if (sharing == 0) stringResource(Res.string.huddle_private_nobody) else pluralStringResource(Res.plurals.huddle_private_sees, sharing, plainNumber(sharing.toLong()))
                                    HuddleState.FOREVER -> stringResource(Res.string.huddle_private_row_forever)
                                    else -> stringResource(Res.string.huddle_private_row_until, clockTime(until))
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (until != null) ink.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                            )
                        }
                        LyrifySwitch(until != null)
                    }
                }
            }
            if (shown.friends.isNotEmpty()) {
                item(key = "camp", contentType = "camp") { CampCardHost(Modifier.padding(horizontal = ScreenPadding), start = true) }
            }
            item(key = "listening", contentType = "heading") {
                HuddleHeading(stringResource(Res.string.huddle_listening_now), listening.size.takeIf { it > 0 }?.toString()) {
                    if (shown.friends.isNotEmpty()) LyrifyButton(stringResource(Res.string.huddle_row_invite), onClick = { sheet = HuddleSheet.Ticket }, kind = ButtonKind.SECONDARY, icon = glyph(Glyph.ADD), compact = true)
                }
            }
            item(key = "cards", contentType = "cards") {
                if (shown.friends.isEmpty()) {
                    EmptyCard(onInvite = { sheet = HuddleSheet.Ticket }, onPaste = paste)
                } else {
                    LazyRow(contentPadding = PaddingValues(horizontal = ScreenPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(listening, key = { it.friend.id }) { friend ->
                            val play = friend.play ?: return@items
                            val offer = remember(matcher, play.song) { peekOffer(matcher?.match(play.song), null) }
                            FriendCard(
                                friend,
                                offer,
                                copyState(friend.friend, play.song, wants, incoming.values).takeIf { offer == PeekOffer.Missing },
                                friend.friend.shownName,
                                // Play, from the top in their one queue, playing or paused (fx13).
                                onPlay = { song -> playIt(graph.player, song, play, friend.friend.shownName, player) },
                                onOpen = { sheet = HuddleSheet.Peek(friend.friend.id) },
                                onSend = { sheet = HuddleSheet.SendTo(friend.friend.id) },
                                onMore = { sheet = HuddleSheet.Menu(friend.friend.id) },
                            )
                        }
                        if (listening.isEmpty()) {
                            item(key = "nobody") {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                                    modifier = Modifier.width(FRIEND_CARD_WIDTH).heightIn(min = INVITE_CARD_HEIGHT).clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(18.dp),
                                ) {
                                    Equaliser(MaterialTheme.colorScheme.outline, Modifier.size(20.dp, 16.dp))
                                    Text(stringResource(Res.string.huddle_nobody_playing), style = MaterialTheme.typography.titleMedium)
                                    Text(stringResource(Res.string.huddle_nobody_playing_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        item(key = "invite") {
                            val outline = MaterialTheme.colorScheme.outline
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                                modifier = Modifier
                                    .width(150.dp)
                                    .heightIn(min = INVITE_CARD_HEIGHT)
                                    .clip(RoundedCornerShape(28.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .drawBehind {
                                        val width = 2.dp.toPx()
                                        drawRoundRect(outline, Offset(width / 2, width / 2), Size(size.width - width, size.height - width), CornerRadius(28.dp.toPx()), Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
                                    }
                                    .clickable(role = Role.Button, onClick = { sheet = HuddleSheet.Ticket })
                                    .padding(14.dp),
                            ) {
                                SeatFace(48.dp)
                                Text(stringResource(Res.string.huddle_invite), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                                Text(stringResource(Res.string.huddle_invite_card_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
            item(key = "sent", contentType = "heading") {
                val fresh = inbox.orEmpty().count { !it.opened }
                HuddleHeading(stringResource(Res.string.huddle_inbox_title), fresh.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.huddle_new_count, it, plainNumber(it.toLong())) }) {
                    // Every card friends sent, kept on the phone, a past friend's too: the row shows the newest of friends here.
                    if (!cards.isNullOrEmpty()) LyrifyButton(stringResource(Res.string.lib_view_all), onClick = { nav.open(Page.HuddleCards) }, kind = ButtonKind.GHOST, compact = true)
                }
            }
            item(key = "postcards", contentType = "postcards") {
                LazyRow(contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = 8.dp, bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (inbox?.isEmpty() == true) {
                        item(key = "example") {
                            val example = stringResource(Res.string.huddle_example)
                            Column(Modifier.alpha(EXAMPLE_ALPHA).clearAndSetSemantics { contentDescription = example }) {
                                Text(example.uppercase(), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                                Postcard(
                                    stringResource(Res.string.huddle_example_note),
                                    stringResource(Res.string.huddle_example_friend),
                                    FriendColors.first(),
                                    stringResource(Res.string.huddle_example_song),
                                    song = null,
                                    have = Match.Missing,
                                    some = null,
                                    fresh = false,
                                    tilt = -1.6f,
                                    line = stringResource(Res.string.huddle_from, stringResource(Res.string.huddle_example_friend)),
                                    onOpen = {},
                                    onPlay = {},
                                )
                            }
                        }
                    }
                    itemsIndexed(inbox.orEmpty(), key = { _, it -> it.id }) { at, received ->
                        KeptPostcard(
                            received,
                            names.getValue(received.friend),
                            friendColor(received.friend),
                            matcher,
                            tilt = if (at % 2 == 0) -1.6f else 1.4f,
                            onOpen = {
                                playNow = false
                                opened = received.id
                            },
                            onPlay = {
                                playNow = true
                                opened = received.id
                            },
                        )
                    }
                }
            }
            val idle = friends.filter { !it.playing && !it.paused }
            if (idle.isNotEmpty()) {
                item(key = "idle", contentType = "heading") { HuddleHeading(stringResource(Res.string.huddle_not_playing)) }
                items(idle, key = { "friend " + it.friend.id }, contentType = { "friend" }) { friend ->
                    val name = friend.friend.shownName
                    NavRow(
                        title = name,
                        sub = friend.play?.let { play -> stringResource(Res.string.huddle_played, songBy(play.song), ago(play.at, now)) } ?: stringResource(Res.string.huddle_nothing_yet),
                        lead = { FriendFace(name, friendColor(friend.friend.id), 44.dp, ring = FaceRing.IDLE, id = friend.friend.id) },
                        trailing = { ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.huddle_friend_more, name), { sheet = HuddleSheet.Menu(friend.friend.id) }, glass = false) },
                    ) { sheet = HuddleSheet.Menu(friend.friend.id) }
                }
            }
            // The friends list's end: friends who left, their history kept on the phone (HY2).
            if (shown.past.isNotEmpty()) {
                item(key = "past", contentType = "past") {
                    NavRow(
                        title = stringResource(Res.string.huddle_past_title),
                        sub = shown.past.sortedByDescending { it.leftAt }.joinToString(", ") { it.name },
                        lead = { Tile(glyph(Glyph.PERSON_OFF), size = 44.dp) },
                    ) { nav.open(Page.HuddlePast) }
                }
            }
            if (shown.invites.any { it.forSelf == null }) {
                item(key = "invites", contentType = "heading") { HuddleHeading(stringResource(Res.string.huddle_waiting_title)) }
                items(shown.invites.filter { it.forSelf == null }, key = { "invite " + it.token }, contentType = { "invite" }) { waiting ->
                    // Asked for, it is done even if the page closes meanwhile.
                    InviteRow(waiting, now) {
                        scope.launch {
                            when (val cancelled = withContext(NonCancellable) { huddle.cancel(waiting.token) }) {
                                Cancelled.Done -> Unit
                                // A friend accepted it before the tap: added, and said so.
                                is Cancelled.Joined -> toasts.show(Toast(getString(Res.string.huddle_cancel_joined, cancelled.friend.shownName), glyph(Glyph.PERSON)))
                                Cancelled.NoAnswer -> toasts.show(Toast(getString(Res.string.huddle_no_answer), glyph(Glyph.ERROR), Tone.ERROR))
                            }
                        }
                    }
                }
            }
        }
    }
    val shown = state ?: return
    if (naming && gate == NameGate.NEW_NAME) NewNameDialog(shown) { naming = false }
    if (profile) {
        val photo = LocalPhotos.current[HuddlePhotos.OWN]
        ProfileSheet(shown.name.orEmpty(), photo, onDismiss = { profile = false }) { name, chosen ->
            profile = false
            scope.launch {
                // Asked for, it is kept even if the page closes meanwhile: the photo first, so the new name's profile carries it.
                val kept = withContext(NonCancellable) { (chosen === photo || huddle.setPhoto(chosen)) && huddle.setName(name) }
                if (!kept) toasts.say(Res.string.lib_not_saved)
            }
        }
    }
    if (passphrase) PassphraseDialog(onDismiss = { passphrase = false })
    if (privacy) {
        val features = graph.features
        val leaves = listOfNotNull(
            Res.string.huddle_privacy,
            Res.string.huddle_privacy_songs.takeIf { features.sendSongs },
            Res.string.huddle_privacy_files.takeIf { features.songFiles },
            Res.string.huddle_privacy_copy.takeIf { features.songFiles && features.tools },
            Res.string.huddle_privacy_tells,
            Res.string.huddle_privacy_plays,
            Res.string.huddle_privacy_server,
            if (features.wakesItself) Res.string.huddle_privacy_wake else Res.string.huddle_privacy_wake_iphone,
            Res.string.huddle_privacy_address,
            Res.string.huddle_privacy_camp.takeIf { features.camp },
            Res.string.huddle_privacy_camp_songs.takeIf { features.camp },
            Res.string.huddle_privacy_camp_open.takeIf { features.camp },
            (if (features.ai) Res.string.huddle_privacy_camp_files else Res.string.huddle_privacy_camp_files_iphone).takeIf { features.camp },
            Res.string.huddle_privacy_camp_requests.takeIf { features.camp },
            Res.string.huddle_privacy_invite,
        )
        HelpSheet(
            stringResource(Res.string.huddle_privacy_title),
            *leaves.map { stringResource(it) }.toTypedArray(),
            onDismiss = { privacy = false },
        )
    }
    pasted?.let {
        AcceptInviteSheet(it, onDismiss = { pasted = null }) { received ->
            playNow = true
            opened = received
        }
    }
    HuddleSheetsHost(sheet, LocalLedger.current, player, nav::open) { sheet = it }
    ReceivedHost(opened, player, onSendBack = { sheet = HuddleSheet.SendTo(it) }, playNow = playNow) { opened = null }
}

/**
 * Huddle's first door: your name, before anything else (user 2026-11-22). No skip and no way to clear it later, only to
 * change it; Back leaves the page.
 */
@Composable
private fun NameGatePage(modifier: Modifier) {
    val huddle = rememberHuddle()
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 24.dp, vertical = 32.dp),
    ) {
        FriendFace(typed.ifBlank { "?" }, OwnFaceColor, 76.dp, ring = FaceRing.LIVE)
        Text(stringResource(Res.string.huddle_gate_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp).semantics { heading() })
        Text(stringResource(Res.string.huddle_gate_text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        LyrifyField(typed, { typed = it.take(Invites.NAME_MAX) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = stringResource(Res.string.huddle_name_title))
        LyrifyButton(
            stringResource(Res.string.huddle_save),
            onClick = {
                saving = true
                scope.launch {
                    // Asked for, it is kept even if the page closes meanwhile.
                    withContext(NonCancellable) { huddle.setName(typed) }
                    saving = false
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !saving && Invites.cleanName(typed) != null,
        )
    }
}

/** An invite no friend joined yet: when it was sent, and Cancel, which takes the link back. 48 dp at least. */
@Composable
private fun InviteRow(invite: PendingInvite, now: Long, onCancel: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = ScreenPadding),
    ) {
        Tile(glyph(Glyph.SEND))
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(stringResource(Res.string.huddle_tool_waiting), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stringResource(Res.string.huddle_waiting_row, ago(invite.madeAt, now)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LyrifyButton(stringResource(Res.string.huddle_cancel_invite), onClick = onCancel, kind = ButtonKind.GHOST, compact = true)
    }
}

/** The backup passphrase, typed twice and hidden; at least 8 characters. Its key is worked out off the main thread (slow on purpose). */
@Composable
private fun PassphraseDialog(onDismiss: () -> Unit) {
    val toasts = LocalToasts.current
    val huddle = rememberHuddle()
    // The key is worked out on the activity's scope: it is set even if the page closes meanwhile.
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    // Never in the saved state: a passphrase lives only while it is typed.
    var first by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val short = first.isNotEmpty() && first.length < HuddleBackup.PASSPHRASE_MIN
    val differ = again.isNotEmpty() && again != first
    ConfirmDialog(
        title = stringResource(Res.string.huddle_passphrase_title),
        text = stringResource(Res.string.huddle_passphrase_text),
        confirm = stringResource(Res.string.huddle_passphrase_set),
        dismiss = stringResource(Res.string.remove_cancel),
        icon = glyph(Glyph.LOCK),
        destructive = false,
        confirmEnabled = first.length >= HuddleBackup.PASSPHRASE_MIN && again == first,
        onConfirm = {
            val typed = first.toCharArray()
            onDismiss()
            lifecycle.launch {
                // Set even if KJB turns or closes meanwhile; the typed characters are wiped either way.
                val set = withContext(NonCancellable + Dispatchers.Default) {
                    try {
                        huddle.setPassphrase(typed)
                    } finally {
                        typed.fill(' ')
                    }
                }
                toasts.show(if (set) Toast(getString(Res.string.huddle_passphrase_saved), glyph(Glyph.LOCK)) else Toast(getString(Res.string.lib_not_saved), glyph(Glyph.ERROR), Tone.ERROR))
            }
        },
        onDismiss = onDismiss,
    ) {
        PassphraseField(first, { first = it }, stringResource(Res.string.huddle_passphrase_field), isError = short)
        if (short) Text(stringResource(Res.string.huddle_passphrase_short), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        PassphraseField(again, { again = it }, stringResource(Res.string.huddle_passphrase_again), isError = differ)
        if (differ) Text(stringResource(Res.string.huddle_passphrase_differ), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

/** A passphrase field: hidden as it is typed, the keyboard's password layout, no suggestions. */
@Composable
internal fun PassphraseField(value: String, onValue: (String) -> Unit, label: String, isError: Boolean = false) {
    LyrifyField(
        value,
        onValue,
        Modifier.fillMaxWidth(),
        label = label,
        isError = isError,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        visualTransformation = PasswordVisualTransformation(),
    )
}

/**
 * The restore summary's Huddle friends (plan Q3.3), under the sections: a check box, and while it is ticked the passphrase
 * they were [locked] with, if they were; [wrong] after they did not come back (that passphrase did not open them).
 * Unticked, the rest restores and Huddle starts over.
 */
@Composable
fun HuddleRestoreRow(
    checked: Boolean,
    passphrase: String,
    wrong: Boolean,
    locked: Boolean,
    enabled: Boolean,
    onCheck: (Boolean) -> Unit,
    onPassphrase: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheck),
        ) {
            LyrifyCheckbox(checked)
            Text(stringResource(Res.string.huddle_restore_row), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        }
        if (checked && locked) PassphraseField(passphrase, onPassphrase, stringResource(Res.string.huddle_passphrase_field), isError = wrong)
        if (checked) {
            if (wrong) Text(stringResource(if (locked) Res.string.huddle_restore_wrong else Res.string.huddle_restore_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Fact(glyph(Glyph.INFO), stringResource(Res.string.huddle_restore_one_phone))
        }
    }
}

/** The invite card and the "nobody's playing" card stand as tall as a friend's card. */
private val INVITE_CARD_HEIGHT = 210.dp

/** The example postcard is faded: it is no song anyone sent. */
private const val EXAMPLE_ALPHA = 0.6f

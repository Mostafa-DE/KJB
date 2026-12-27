@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Match
import app.lyrify.huddle.PushNotice
import app.lyrify.huddle.Received
import app.lyrify.settings.LibraryTab
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.huddle_camp_started
import app.lyrify.sharedui.huddle_file_asks
import app.lyrify.sharedui.huddle_file_wants
import app.lyrify.sharedui.huddle_hide
import app.lyrify.sharedui.huddle_invite
import app.lyrify.sharedui.huddle_note_quoted
import app.lyrify.sharedui.huddle_on_artist
import app.lyrify.sharedui.huddle_on_song
import app.lyrify.sharedui.huddle_open_card
import app.lyrify.sharedui.huddle_paused
import app.lyrify.sharedui.huddle_play
import app.lyrify.sharedui.huddle_private_desc
import app.lyrify.sharedui.huddle_row_invite
import app.lyrify.sharedui.huddle_row_invite_line
import app.lyrify.sharedui.huddle_row_paused
import app.lyrify.sharedui.huddle_row_played
import app.lyrify.sharedui.huddle_row_playing
import app.lyrify.sharedui.huddle_row_private
import app.lyrify.sharedui.huddle_row_private_on
import app.lyrify.sharedui.huddle_row_private_until
import app.lyrify.sharedui.huddle_send_back
import app.lyrify.sharedui.huddle_sent_album
import app.lyrify.sharedui.huddle_sent_playlist
import app.lyrify.sharedui.huddle_sent_song
import app.lyrify.sharedui.huddle_sent_you
import app.lyrify.sharedui.lib_songs
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// Friends everywhere (the approved mockup's part 1, user 2026-11-22: seeing what friends play must not need the Huddle
// page): Library's friends row with the newest card a friend sent, their faces on the player and the Now bar, and the
// bar's Huddle item's live dot.

/** Huddle's friends row and the newest card a friend sent ([HuddleFriends]), as the first row of Library's [tab] list while [head] has it there. */
@HiddenFromObjC
fun LazyListScope.huddleFriends(tab: LibraryTab, head: LibraryHead) {
    if (tab == head.opensOn && head.friends) item(key = "huddle", contentType = "huddle") { HuddleFriends(head, rowMotion(LocalReducedMotion.current)) }
}

/** The same as the first row of Library's [tab] grid (Albums, Books): the friends row reaches past the grid's sides. */
@HiddenFromObjC
fun LazyGridScope.huddleFriends(tab: LibraryTab, head: LibraryHead) {
    if (tab == head.opensOn && head.friends) item(key = "huddle", span = { GridItemSpan(maxLineSpan) }, contentType = "huddle") { HuddleFriends(head, rowMotion(LocalReducedMotion.current), bleed = ScreenPadding) }
}

/**
 * Library's friends (the approved mockup's parts 1 and 4.1), on the tab Library opens on once there is a friend
 * ([LibraryHead]): the friends row (Invite first, a lock while you listen privately, then friends playing now with
 * their live rings, then the others), and under it the newest card a friend sent ([newestCard]) with Play, Send back and
 * Hide. A face opens that friend's song ([HuddleSheet.Peek]). [bleed]: how far past the list's sides the row reaches.
 */
@Composable
private fun HuddleFriends(head: LibraryHead, modifier: Modifier, bleed: Dp = 0.dp) {
    val nav = LocalNavigator.current
    val huddle = rememberHuddle()
    val scope = rememberCoroutineScope()
    var sheet by rememberSaveable(stateSaver = HuddleSheetSaver) { mutableStateOf<HuddleSheet?>(null) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var playNow by rememberSaveable { mutableStateOf(false) }
    val player = { nav.show(FullScreen.Player) }
    HuddleSheetsHost(sheet, LocalLedger.current, player, nav::open) { sheet = it }
    ReceivedHost(opened, player, onSendBack = { sheet = HuddleSheet.SendTo(it) }, playNow = playNow) { opened = null }
    val state = head.huddle.value ?: return
    val now by rememberNow()
    val matcher = rememberCardMatcher()
    Column(modifier.fillMaxWidth()) {
        // A Camp: a friend's invite, your own, or the one you are in (CampScreen.kt).
        CampCardHost(Modifier.padding(start = ScreenPadding - bleed, end = ScreenPadding - bleed, top = 6.dp))
        FriendsRow(
            state,
            now,
            Modifier.layout { measurable, constraints ->
                val side = bleed.roundToPx()
                val placeable = measurable.measure(constraints.copy(minWidth = constraints.minWidth + 2 * side, maxWidth = constraints.maxWidth + 2 * side))
                layout(constraints.maxWidth, placeable.height) { placeable.place(-side, 0) }
            },
            onFriend = { sheet = HuddleSheet.Peek(it) },
            onInvite = { sheet = HuddleSheet.Ticket },
            onPrivately = { sheet = HuddleSheet.Privately },
        )
        newestCard(state, head.inbox.value.orEmpty())?.let { received ->
            val friend = state.friends.firstOrNull { it.id == received.friend } ?: return@let
            FromCard(
                received,
                friend,
                now,
                matcher,
                Modifier.padding(horizontal = ScreenPadding - bleed, vertical = 6.dp),
                onOpen = { play ->
                    playNow = play
                    opened = received.id
                },
                onSendBack = { sheet = HuddleSheet.SendTo(friend.id) },
                onHide = { scope.launch { huddle.opened(received.id, dismissed = true) } },
            )
        }
        Box(Modifier.padding(start = 20.dp - bleed, end = 20.dp - bleed, top = 4.dp, bottom = 2.dp).fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
    }
}

/**
 * The friends row: a lock first while you listen privately (until when), Invite, then every friend in [faceOrder], so a
 * face moves only when someone starts or stops playing, each a 56 dp face over their name and a short line. Playing now
 * shows their song's cover in the face when their KJB sent one (else their letter, in colour) with the live ring, the bars
 * and their song's title; paused, their letter greyed through, still, with a pause mark and "Paused"; not playing, greyed
 * and still, and when they last played. A card not opened yet wiggles a badge on its sender's face.
 */
@Composable
fun FriendsRow(state: HuddleState, now: Long, modifier: Modifier, onFriend: (String) -> Unit, onInvite: () -> Unit, onPrivately: () -> Unit) {
    val chrome = LocalChromeColors.current
    val waiting = rememberHuddleInbox().orEmpty().filter { !it.opened }.mapTo(HashSet()) { it.friend }
    val until = state.privateUntil?.takeIf { now < it }
    // On Library's tabs a sideways finger on the row scrolls it, and turns the tab only at its ends (LocalSidewaysRows).
    val list = rememberLazyListState()
    val rows = LocalSidewaysRows.current
    DisposableEffect(rows, list) { onDispose { rows?.remove(list) } }
    // Friends listening in this phone's Camp play its song (cj1).
    val campView = rememberCampView()
    val campNow = rememberCamp().serverNow() ?: now
    LazyRow(modifier.onGloballyPositioned { rows?.set(list, it.boundsInWindow()) }, state = list, contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (until != null) {
            item(key = "private") {
                val line = if (until == HuddleState.FOREVER) stringResource(Res.string.huddle_row_private_on) else stringResource(Res.string.huddle_row_private_until, clockTime(until))
                RowFace(stringResource(Res.string.huddle_row_private), line, strong = false, description = stringResource(Res.string.huddle_private_desc, line), onClick = onPrivately) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(56.dp).background(chrome.action, CircleShape)) {
                        Icon(painterOf(glyph(Glyph.LOCK)), contentDescription = null, tint = chrome.onAction, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
        item(key = "invite") {
            RowFace(stringResource(Res.string.huddle_row_invite), stringResource(Res.string.huddle_row_invite_line), strong = false, description = stringResource(Res.string.huddle_invite), onClick = onInvite) { SeatFace(56.dp) }
        }
        items(faceOrder(state, friendsNow(state, now, campView, campNow)), key = { it.friend.id }) { friend ->
            val name = friend.friend.shownName
            val play = friend.play
            val sent = friend.friend.id in waiting
            val said = when {
                play == null -> name
                friend.playing -> stringResource(Res.string.huddle_row_playing, name, songBy(play.song))
                friend.paused -> stringResource(Res.string.huddle_row_paused, name)
                else -> stringResource(Res.string.huddle_row_played, name, ago(play.at, now))
            }
            RowFace(
                name,
                when {
                    play == null -> null
                    friend.playing -> play.song.title
                    friend.paused -> stringResource(Res.string.huddle_paused)
                    else -> relativeTimeShort(play.at, now)
                },
                strong = friend.playing,
                description = if (sent) listOf(said, stringResource(Res.string.huddle_sent_you)).joinToString(", ") else said,
                onClick = { onFriend(friend.friend.id) },
            ) {
                FriendFace(name, friendColor(friend.friend.id), 56.dp, ring = if (friend.playing) FaceRing.LIVE else FaceRing.AWAY, playing = friend.playing, paused = friend.paused, mail = sent, cover = friend.cover?.takeIf { friend.playing }?.picture, id = friend.friend.id)
            }
        }
    }
}

/**
 * A card a friend sent, at the top of Library (the mockup's 4.1): who sent it and when (New until it is opened), its
 * cover tilted like a photo (yours, else their colour's pattern), what it is (a song with its length) and the note, then
 * Play (plays a song you have at once, else opens the card), Send back and Hide (it stays on the Huddle page). A tap opens
 * it.
 */
@Composable
fun FromCard(received: Received, friend: Friend, now: Long, matcher: CardMatcher?, modifier: Modifier, onOpen: (Boolean) -> Unit, onSendBack: () -> Unit, onHide: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val card = received.card
    val first = card.songs.first()
    val name = friend.shownName
    val color = friendColor(friend.id)
    val found = remember(matcher, first) { matcher?.match(first) }
    val who = stringResource(
        when (card.kind) {
            CardKind.SONG -> Res.string.huddle_sent_song
            CardKind.ALBUM -> Res.string.huddle_sent_album
            CardKind.PLAYLIST -> Res.string.huddle_sent_playlist
        },
        name,
    )
    val title = if (card.kind == CardKind.SONG) first.title else card.name ?: first.album.orEmpty()
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(listOf(lerp(colors.background, color, 0.22f), lerp(colors.background, HuddleGold, 0.2f))))
            .clickable(role = Role.Button, onClickLabel = stringResource(Res.string.huddle_open_card)) { onOpen(false) }
            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FriendFace(name, color, 28.dp, gap = Color.Transparent, id = friend.id)
            Text(who, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = lerp(color, colors.onSurface, 0.38f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text("· " + whenSent(received.at, now), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1)
            if (!received.opened) NewMark()
            Spacer(Modifier.weight(1f))
            LyrifyButton(stringResource(Res.string.huddle_hide), onClick = onHide, kind = ButtonKind.GHOST, compact = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 4.dp, end = 8.dp)) {
            Box(
                Modifier
                    .padding(top = 4.dp)
                    .rotate(-5f)
                    .shadow(6.dp, RoundedCornerShape(6.dp), ambientColor = LocalChromeColors.current.shadow, spotColor = LocalChromeColors.current.shadow)
                    .background(BrandLilac, RoundedCornerShape(6.dp))
                    .padding(start = 4.dp, top = 4.dp, end = 4.dp, bottom = 12.dp),
            ) { FriendArt((found as? Match.Found)?.song ?: (found as? Match.Maybe)?.song, color, 56.dp, RoundedCornerShape(3.dp)) }
            Column(Modifier.weight(1f)) {
                Text(title, style = FromTitle, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (card.kind == CardKind.SONG) first.artist.orEmpty() else pluralStringResource(Res.plurals.lib_songs, card.songs.size, plainNumber(card.songs.size.toLong())),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (card.kind == CardKind.SONG) SongLength(first.durationMs)
                }
                card.note?.let {
                    Text(
                        stringResource(Res.string.huddle_note_quoted, it),
                        style = NoteStyle,
                        color = colors.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp).background(colors.background, RoundedCornerShape(6.dp, 18.dp, 18.dp, 18.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
        val features = LocalUiGraph.current.features
        if (features.player || features.sendSongs) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp, end = 8.dp)) {
            if (features.player) LyrifyButton(stringResource(Res.string.huddle_play), onClick = { onOpen(true) }, icon = glyph(Glyph.PLAY_ARROW_FILL), compact = true)
            if (features.sendSongs) LyrifyButton(stringResource(Res.string.huddle_send_back), onClick = onSendBack, kind = ButtonKind.SECONDARY, icon = glyph(Glyph.SEND), compact = true)
        }
    }
}


/**
 * The Now bar's friend (the mockup's 1.4): the face, with its live ring, of the first friend playing now your song [title]
 * by [artist], or another of that artist's ([friendsOn]); a tap opens their song. Nothing while nobody is, nor for someone in
 * this phone's Camp.
 */
@Composable
fun NowBarFriend(title: String, artist: String?) {
    val nav = LocalNavigator.current
    var sheet by rememberSaveable(stateSaver = HuddleSheetSaver) { mutableStateOf<HuddleSheet?>(null) }
    HuddleSheetsHost(sheet, LocalLedger.current, { nav.show(FullScreen.Player) }, nav::open) { sheet = it }
    val state = rememberHuddleState() ?: return
    val now by rememberNow()
    // Not someone in this phone's Camp (fx5, item 14), as on the player.
    val on = friendsOn(state, now, title, artist, campMemberIds(rememberCampView(), state)).firstOrNull() ?: return
    val friend = on.friend.friend
    val name = friend.shownName
    val label = if (on.sameSong) stringResource(Res.string.huddle_on_song, name) else stringResource(Res.string.huddle_on_artist, name, artist.orEmpty())
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button) { sheet = HuddleSheet.Peek(friend.id) }
            .semantics { contentDescription = label },
    ) {
        FriendFace(name, friendColor(friend.id), 36.dp, ring = FaceRing.LIVE, gap = LocalChromeColors.current.bar, id = friend.id)
    }
}

/**
 * The player's friends (the mockup's 1.3) under the song's title: "Wren is playing this too", or "Ouzel is playing Kestrel
 * too", with their face, for the first friend playing now your song [title] by [artist] or another of that artist's; a
 * tap opens their song. Nothing while nobody is, nor for someone in this phone's Camp.
 */
@Composable
fun PlayerFriendChip(title: String, artist: String?) {
    val nav = LocalNavigator.current
    var sheet by rememberSaveable(stateSaver = HuddleSheetSaver) { mutableStateOf<HuddleSheet?>(null) }
    HuddleSheetsHost(sheet, LocalLedger.current, { nav.show(FullScreen.Player) }, nav::open) { sheet = it }
    val state = rememberHuddleState() ?: return
    val now by rememberNow()
    // Not someone in this phone's Camp: they play it with you (fx5).
    val on = friendsOn(state, now, title, artist, campMemberIds(rememberCampView(), state)).firstOrNull() ?: return
    val friend = on.friend.friend
    val name = friend.shownName
    val color = friendColor(friend.id)
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .background(lerp(MaterialTheme.colorScheme.background, color, 0.18f))
                .clickable(role = Role.Button) { sheet = HuddleSheet.Peek(friend.id) }
                .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        ) {
            FriendFace(name, color, 32.dp, gap = Color.Transparent, id = friend.id)
            Text(
                if (on.sameSong) stringResource(Res.string.huddle_on_song, name) else stringResource(Res.string.huddle_on_artist, name, artist.orEmpty()),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Friends playing this very song now, as faces stuck on the corner of the player's cover (the mockup's 1.3), two at most,
 * their live rings turning; never someone in this phone's Camp. Decorative: the line under the title says so.
 */
@Composable
fun CoverFriends(title: String, artist: String?, modifier: Modifier) {
    val state = rememberHuddleState() ?: return
    val now by rememberNow()
    val same = friendsOn(state, now, title, artist, campMemberIds(rememberCampView(), state)).filter { it.sameSong }.take(2)
    if (same.isEmpty()) return
    Row(modifier) {
        same.forEachIndexed { at, on ->
            FriendFace(on.friend.friend.shownName, friendColor(on.friend.friend.id), 52.dp, Modifier.offset(x = (-14 * at).dp), ring = FaceRing.LIVE, id = on.friend.friend.id)
        }
    }
}

/**
 * What the bar's Huddle item and the headers' Huddle show ([huddleLive]), for the shell to read once: a State that
 * changes only when that does; joined with nobody playing until Huddle is read.
 */
@Composable
fun rememberHuddleLive(): State<HuddleLive> {
    val state = rememberHuddle().state.collectAsStateWithLifecycle(initialValue = null)
    val now = rememberNow()
    return remember { derivedStateOf { state.value?.let { huddleLive(it, now.value) } ?: HuddleLive() } }
}

/** The title and text of the iPhone's own notification of [notice], as Android's PhoneNotices says it. */
suspend fun noticeWords(notice: PushNotice): Pair<String, String> = when (notice) {
    is PushNotice.CampStarted -> getString(Res.string.huddle_camp_started, notice.name) to notice.song.title
    is PushNotice.CardSent -> getString(
        when (notice.card.kind) {
            CardKind.SONG -> Res.string.huddle_sent_song
            CardKind.ALBUM -> Res.string.huddle_sent_album
            CardKind.PLAYLIST -> Res.string.huddle_sent_playlist
        },
        notice.name,
    ) to listOfNotNull(notice.card.name ?: notice.card.songs.firstOrNull()?.title, notice.card.note).joinToString("\n")
    is PushNotice.SongAsked -> getString(if (notice.copy) Res.string.huddle_file_wants else Res.string.huddle_file_asks, notice.name, notice.song.title) to notice.song.artist.orEmpty()
}

private val FromTitle = display(18, 23, weight = 650)
private val NoteStyle = body(15f, 20, 500)

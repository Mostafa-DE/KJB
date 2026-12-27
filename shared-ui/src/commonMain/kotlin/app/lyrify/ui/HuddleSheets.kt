@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.cut.CutFormats
import app.lyrify.data.LedgerState
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Invites
import app.lyrify.huddle.KeptCard
import app.lyrify.huddle.Match
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SONG_FILE_SCHEME
import app.lyrify.huddle.SendAnswer
import app.lyrify.huddle.Sent
import app.lyrify.huddle.campJoins
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_host_newer
import app.lyrify.sharedui.camp_host_old
import app.lyrify.sharedui.camp_invite_newer
import app.lyrify.sharedui.camp_invite_old
import app.lyrify.sharedui.camp_join
import app.lyrify.sharedui.camp_join_ask
import app.lyrify.sharedui.camp_keep
import app.lyrify.sharedui.camp_not_joined
import app.lyrify.sharedui.camp_queue
import app.lyrify.sharedui.camp_start_with
import app.lyrify.sharedui.huddle_copy_asked
import app.lyrify.sharedui.huddle_file_gone
import app.lyrify.sharedui.huddle_file_no_thanks
import app.lyrify.sharedui.huddle_file_not_sent
import app.lyrify.sharedui.huddle_file_note
import app.lyrify.sharedui.huddle_file_other_copy
import app.lyrify.sharedui.huddle_file_send
import app.lyrify.sharedui.huddle_file_too_big
import app.lyrify.sharedui.huddle_found
import app.lyrify.sharedui.huddle_friend_more
import app.lyrify.sharedui.huddle_friends_since
import app.lyrify.sharedui.huddle_friends_since_sees
import app.lyrify.sharedui.huddle_get_it
import app.lyrify.sharedui.huddle_invite
import app.lyrify.sharedui.huddle_invite_gets_it
import app.lyrify.sharedui.huddle_listen_note
import app.lyrify.sharedui.huddle_maybe
import app.lyrify.sharedui.huddle_maybe_no
import app.lyrify.sharedui.huddle_maybe_title
import app.lyrify.sharedui.huddle_maybe_yes
import app.lyrify.sharedui.huddle_missing_some
import app.lyrify.sharedui.huddle_name_text
import app.lyrify.sharedui.huddle_name_title
import app.lyrify.sharedui.huddle_no_answer
import app.lyrify.sharedui.huddle_not_found
import app.lyrify.sharedui.huddle_note
import app.lyrify.sharedui.huddle_note_quoted
import app.lyrify.sharedui.huddle_not_read
import app.lyrify.sharedui.huddle_nothing_yet
import app.lyrify.sharedui.huddle_paused
import app.lyrify.sharedui.huddle_play
import app.lyrify.sharedui.huddle_play_found
import app.lyrify.sharedui.huddle_played_row_text
import app.lyrify.sharedui.huddle_played_title
import app.lyrify.sharedui.huddle_playing_now
import app.lyrify.sharedui.huddle_private
import app.lyrify.sharedui.huddle_private_always
import app.lyrify.sharedui.huddle_private_always_text
import app.lyrify.sharedui.huddle_private_hour
import app.lyrify.sharedui.huddle_private_hour_until
import app.lyrify.sharedui.huddle_private_off
import app.lyrify.sharedui.huddle_private_stop
import app.lyrify.sharedui.huddle_private_text
import app.lyrify.sharedui.huddle_remove
import app.lyrify.sharedui.huddle_remove_row_text
import app.lyrify.sharedui.huddle_remove_text
import app.lyrify.sharedui.huddle_remove_title
import app.lyrify.sharedui.huddle_removed
import app.lyrify.sharedui.huddle_rename_text
import app.lyrify.sharedui.huddle_rename_title
import app.lyrify.sharedui.huddle_send
import app.lyrify.sharedui.huddle_send_back
import app.lyrify.sharedui.huddle_send_song_to
import app.lyrify.sharedui.huddle_send_to
import app.lyrify.sharedui.huddle_sent
import app.lyrify.sharedui.huddle_sent_album
import app.lyrify.sharedui.huddle_sent_no_file
import app.lyrify.sharedui.huddle_sent_playlist
import app.lyrify.sharedui.huddle_sent_song
import app.lyrify.sharedui.huddle_share_again
import app.lyrify.sharedui.huddle_share_plays_off
import app.lyrify.sharedui.huddle_share_plays_on
import app.lyrify.sharedui.huddle_shared_title
import app.lyrify.sharedui.huddle_stop_sharing
import app.lyrify.sharedui.huddle_stop_sharing_text
import app.lyrify.sharedui.huddle_taken_note
import app.lyrify.sharedui.huddle_their_favourite
import app.lyrify.sharedui.huddle_thread_row_text
import app.lyrify.sharedui.huddle_yes
import app.lyrify.sharedui.huddle_you_sent_album
import app.lyrify.sharedui.huddle_you_sent_playlist
import app.lyrify.sharedui.huddle_you_sent_song
import app.lyrify.sharedui.lib_not_saved
import app.lyrify.sharedui.lib_rename
import app.lyrify.sharedui.lib_source_album
import app.lyrify.sharedui.lib_source_playlist
import app.lyrify.sharedui.player_undo
import app.lyrify.sharedui.remove_cancel
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// Huddle's sheets: Send to a friend, a card a friend sent, a friend's song and their "⋯", Listen privately, and the
// restore's Huddle friends.

/**
 * Send to a friend (plan Q3.5), from a song's sheet, the player, an album's and a playlist's "⋯", or to one friend [to]
 * (Send back, a friend's "⋯"): [songs] as one card of [kind] with the album's or playlist's [name], and a note. Your name
 * first when it is not set yet (typed once, Q3.4). A friend's row sends at once, with "Sent to <name>" and Undo for as long
 * as the message shows (the card waits that long); the one you sent to last comes first. Invite a friend hands over the
 * invite ticket with the card on it ([InviteTicketSheet]). The toast runs on the activity's scope, so it outlives the sheet.
 * A song can go with its own file (spec 3.6, "Send the song file too", as last chosen) to friends on KJB 4.2 or later,
 * once the toast is gone; "Send only songs you are allowed to share." shows until the first song file is sent.
 */
@Composable
fun SendToFriendSheet(songs: List<Song>, kind: CardKind, name: String?, to: String? = null, onDismiss: () -> Unit) {
    val toasts = LocalToasts.current
    val a11y = LocalAccessibilityManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val brand = LocalBrandColors.current
    val huddle = rememberHuddle()
    val graph = LocalUiGraph.current
    val files = graph.songFiles
    val settings = rememberSettings()
    val change = rememberSettingsChange()
    val state = rememberHuddleState() ?: return
    if (state.standIn) {
        // huddle.json can't be read: said, and nobody is asked their name again.
        LaunchedEffect(Unit) {
            lifecycle.launch { toasts.say(Res.string.huddle_not_read) }
            onDismiss()
        }
        return
    }
    if (songs.isEmpty()) {
        // Nothing to send: the songs left the library meanwhile.
        LaunchedEffect(Unit) {
            if (kind == CardKind.SONG) lifecycle.launch { toasts.say(Res.string.huddle_file_gone) }
            onDismiss()
        }
        return
    }
    var note by rememberSaveable { mutableStateOf("") }
    var typed by rememberSaveable { mutableStateOf("") }
    var nameMissing by remember { mutableStateOf(false) }
    var ticket by rememberSaveable { mutableStateOf(false) }
    // One send per sheet: a second tap while the first goes is not a second card.
    var busy by remember { mutableStateOf(false) }
    val needsName = state.name == null
    // Your name set first when it was not; false while the field holds none.
    suspend fun named(): Boolean = !needsName || huddle.setName(typed)
    fun card() = Messages.card(kind, songs, name, note)
    fun ready(): Boolean = (!needsName || Invites.cleanName(typed) != null).also { nameMissing = !it }
    if (ticket) {
        InviteTicketSheet(card(), onDismiss = onDismiss)
        return
    }
    val first = songs.first()
    val friends = sendOrder(state.friends).filter { to == null || it.id == to }
    LyrifySheet(onDismiss = onDismiss, spacing = 12.dp) {
        Text(friends.singleOrNull()?.takeIf { to != null }?.let { stringResource(Res.string.huddle_send_to, it.shownName) } ?: stringResource(Res.string.huddle_send), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Column {
            Text(
                when (kind) {
                    CardKind.SONG -> listOfNotNull(first.title, first.artist).joinToString(" · ")
                    CardKind.ALBUM -> stringResource(Res.string.lib_source_album, name.orEmpty())
                    CardKind.PLAYLIST -> stringResource(Res.string.lib_source_playlist, name.orEmpty())
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (kind == CardKind.SONG) SongLength(first.durationMs)
        }
        if (needsName) {
            LyrifyField(typed, { typed = it.take(Invites.NAME_MAX) }, Modifier.fillMaxWidth(), label = stringResource(Res.string.huddle_name_title), isError = nameMissing)
            Text(stringResource(Res.string.huddle_name_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LyrifyField(note, { note = it.take(Messages.NOTE_MAX) }, Modifier.fillMaxWidth(), label = stringResource(Res.string.huddle_note))
        // A song's own file, to friends whose KJB takes one (spec 3.1); one before 4.2 gets the card alone, and says so
        // (fx8), the switch shown or not. A format no KJB takes ([CutFormats]) goes as its card, with no word of a file.
        val fileable = kind == CardKind.SONG && songs.size == 1 && CutFormats.reads(first.path) && friends.any { it.level >= Messages.FILE_LEVEL }
        val tooBig = first.sizeBytes > Messages.FILE_MAX_BYTES
        val sendsFile = kind == CardKind.SONG && songs.size == 1 && !tooBig && CutFormats.reads(first.path) && settings.huddle.sendFile
        val withFile = fileable && sendsFile
        if (fileable) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .toggleable(value = withFile, enabled = !tooBig, role = Role.Switch) { on -> change { it.copy(huddle = it.huddle.copy(sendFile = on)) } }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        if (tooBig) stringResource(Res.string.huddle_file_too_big) else stringResource(Res.string.huddle_file_send, shortFileSize(first.sizeBytes)),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (tooBig) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    LyrifySwitch(withFile, enabled = !tooBig)
                }
                if (withFile && !settings.huddle.sendNoteSeen) {
                    Text(stringResource(Res.string.huddle_file_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        Column {
            friends.forEach { friend ->
                NavRow(
                    title = friend.shownName,
                    sub = if (withoutFile(friend, sendsFile)) stringResource(Res.string.camp_invite_old) else null,
                    description = listOfNotNull(stringResource(Res.string.huddle_send_to, friend.shownName), stringResource(Res.string.camp_invite_old).takeIf { withoutFile(friend, sendsFile) }).joinToString(", "),
                    lead = { FriendFace(friend.shownName, friendColor(friend.id), 44.dp, id = friend.id) },
                    trailing = { Icon(painterOf(glyph(Glyph.SEND)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp)) },
                ) {
                    if (!busy && ready()) {
                        busy = true
                        val card = card()
                        onDismiss()
                        lifecycle.launch {
                            if (!named()) return@launch
                            val toast = Toast(getString(if (withoutFile(friend, sendsFile)) Res.string.huddle_sent_no_file else Res.string.huddle_sent, friend.shownName), glyph(Glyph.SEND), action = getString(Res.string.player_undo))
                            if (withFile && friend.level >= Messages.FILE_LEVEL) {
                                // Nothing goes until the toast is gone: Undo sends nothing.
                                if (toasts.show(toast)) return@launch
                                graph.settings.update { it.copy(huddle = it.huddle.copy(sendNoteSeen = true)) }
                                if (files.send(first, listOf(friend.id), card.note) != SendAnswer.SENT) toasts.say(Res.string.huddle_file_not_sent)
                                return@launch
                            }
                            val id = huddle.send(friend.id, card, holdMs = toastMillis(toast, a11y))
                            if (id == null) toasts.say(Res.string.lib_not_saved) else if (toasts.show(toast)) huddle.unsend(id)
                        }
                    }
                }
            }
            if (to == null) {
                NavRow(
                    title = stringResource(Res.string.huddle_invite),
                    sub = stringResource(Res.string.huddle_invite_gets_it),
                    titleColor = brand.highlight,
                    lead = { Tile(glyph(Glyph.ADD), MaterialTheme.colorScheme.surfaceContainerHigh, brand.highlight) },
                    trailing = null,
                ) {
                    if (!busy && ready()) {
                        busy = true
                        lifecycle.launch {
                            if (named()) ticket = true
                            busy = false
                        }
                    }
                }
            }
        }
    }
}

/**
 * A card a friend sent ([id] in Huddle's history; one you sent, from "You and <name>", too), opened from Library's card,
 * the Huddle page, its lists or an invite: the sheet ([ReceivedSheet]). [playNow]: a song you have plays at once.
 * [onPlayer] shows the player; [onSendBack] answers the friend with a song of your own.
 */
@Composable
fun ReceivedHost(id: String?, onPlayer: () -> Unit, onSendBack: (String) -> Unit, playNow: Boolean = false, onClose: () -> Unit) {
    if (id != null) ReceivedSheet(id, playNow, onPlayer = onPlayer, onSendBack = onSendBack, onDismiss = onClose)
}

/**
 * The card, opened (the mockup's 4.2 and 4.3): who sent it and when (to whom, for one you sent: then without Send back,
 * as for a past friend's), the cover tilted like a gift (yours, else their
 * colour's pattern) with their note stuck on it, what it is, and whether you have it ([CardMatcher.match]): a song found
 * plays (Play, Send back); one found only loosely asks "Is this the song?" first; one not here has the friend's sheet's
 * button ([FriendSongButton], fx13): its own file's step, else Get <name>'s copy. An album or a playlist lists each song
 * with how it was found, plays the ones you have, and gets the rest from the friend's phone, one by one. What plays is the
 * card's own queue, "From <name>", and the player shows.
 */
@Composable
private fun ReceivedSheet(id: String, playNow: Boolean, onPlayer: () -> Unit, onSendBack: (String) -> Unit, onDismiss: () -> Unit) {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    val files = graph.songFiles
    val incoming by files.cards.collectAsStateWithLifecycle()
    val wants by files.wants.collectAsStateWithLifecycle()
    // Its file waits for Wi-Fi only off Wi-Fi (council).
    val wifiOnly = rememberSettings().huddle.wifiOnly && !graph.unmetered.collectAsState().value
    // Answers to "Is this the song?", by the song's place in the card.
    var said by rememberSaveable(id) { mutableStateOf(emptyMap<Int, Boolean>()) }
    val state = rememberHuddleState() ?: return
    val written by huddle.cardsWritten.collectAsStateWithLifecycle()
    // From the history, read again as cards are kept or opened: null until it is read, empty once it is gone.
    val read by produceState<List<KeptCard>?>(null, id, written) { value = listOfNotNull(huddle.card(id)) }
    val kept = (read ?: return).firstOrNull()
    // A card you sent ("You and <name>"): yours to play again, with nothing to send back or ask for.
    val mine = kept is Sent
    val friend = kept?.let { card -> state.friends.firstOrNull { it.id == card.friend } }
    // A past friend's (they left, or you removed them): still yours to play, under the name you saw them by.
    val past = kept?.let { card -> state.past.firstOrNull { it.id == card.friend } }
    // Send back and Get <name>'s copy: a card from a friend still here.
    val answerable = !mine && friend != null
    val matcher = rememberCardMatcher()
    val found = remember(matcher, kept?.card) { kept?.card?.let { card -> matcher?.let { card.songs.map(it::match) } } }
    var asking by rememberSaveable { mutableStateOf<Int?>(null) }
    // One Get it, or No thanks, at a time: a second tap while one goes does nothing (u6).
    var getting by remember { mutableStateOf(false) }
    if (kept == null || (friend == null && past == null)) {
        // Gone meanwhile (Delete history let it go with the rest of theirs), or it waits till its friend can be read.
        if (kept == null || state.gone(kept.friend)) LaunchedEffect(id) { onDismiss() }
        return
    }
    // No longer New once it is on screen, not before.
    LaunchedEffect(id) { if (!mine) huddle.opened(id) }
    val card = kept.card
    val from = friend?.shownName ?: past?.name.orEmpty()
    // Who it is from, on its face and as the queue it plays as: the friend, or you.
    val sender = if (mine) state.name ?: from else from
    val color = if (mine) OwnFaceColor else friendColor(kept.friend)
    val have = found?.mapIndexedNotNull { at, match ->
        when (match) {
            is Match.Found -> match.song
            is Match.Maybe -> match.song.takeIf { said[at] == true }
            Match.Missing -> null
        }
    }.orEmpty()
    val missing = found?.indices?.filter { at -> found[at] == Match.Missing || (found[at] is Match.Maybe && said[at] == false) }.orEmpty()
    val play = { songs: List<Song> ->
        graph.player.play(songs.map { it.ref }, 0, QueueSource(SourceKind.HUDDLE, kept.id, sender))
        onDismiss()
        onPlayer()
    }
    // "Is this the song?" for the card's song [at] and its copy [song] here: now, and kept for good (item 142).
    val say = { at: Int, song: Song, yes: Boolean ->
        said = said + (at to yes)
        graph.answerDownload(card.songs[at], song.path, yes)
    }
    val sendBack = {
        onDismiss()
        onSendBack(kept.friend)
    }
    if (card.kind == CardKind.SONG) {
        val song = card.songs.first()
        val match = found?.firstOrNull()
        // Play, "Is this the song?", or not here, as a friend's song's sheet reads it.
        val offer = peekOffer(match, said[0])
        // Get <name>'s copy (item 140), from a friend here on KJB 4.2 or later: asked, not on their phone, or their file.
        val copy = friend?.takeIf { answerable }?.let { copyState(it, song, wants, incoming.values) }
        // Their file, asked for or come with the card (spec 3.3): on its way, saved, or not to be had.
        val arriving = (if (copy != null) (copy as? CopyState.File)?.file else card.file?.let { incoming[it.fileId] })?.takeIf { match !is Match.Found }
        // The card's file, with another version of the song here (u6): theirs only on Get it, and not offered if this phone can't play it.
        val other = card.file?.let { incoming[it.fileId] }?.takeIf { it.stage == FileStage.OTHER_COPY && !it.cannotPlay(graph::plays) }
        // Keep on a Listen first copy: kept at once, asking only when another version is here (u6).
        var keeping by remember { mutableStateOf(false) }
        // The postcard's Play: a song you have, or a Listen first copy here, plays at once; one still coming opens the sheet.
        if (playNow && graph.features.player) {
            LaunchedEffect(found) {
                found ?: return@LaunchedEffect
                ((found.singleOrNull() as? Match.Found)?.song ?: arriving?.let(files::listen))?.let { play(listOf(it)) }
            }
        }
        LyrifySheet(
            onDismiss = onDismiss,
            spacing = 10.dp,
            room = false,
            // No room for buttons where none shows: without the player, only Send back and, with song files, a song not here have one.
            footer = if (other == null && if (answerable && offer == PeekOffer.Missing) !graph.features.songFiles else !graph.features.player && !(answerable && offer is PeekOffer.Play && graph.features.sendSongs)) null else ({
                when {
                    // Asked for, it is done even if the sheet closes meanwhile, as Download is.
                    other != null -> {
                        LyrifyButton(
                            stringResource(Res.string.huddle_get_it),
                            onClick = {
                                if (!getting) {
                                    getting = true
                                    scope.launch {
                                        withContext(NonCancellable) { files.download(other.fileId) }
                                        getting = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            icon = glyph(Glyph.DOWNLOAD),
                        )
                        LyrifyButton(
                            stringResource(Res.string.huddle_file_no_thanks),
                            onClick = {
                                if (!getting) {
                                    getting = true
                                    scope.launch {
                                        withContext(NonCancellable) { if (!files.decline(other.fileId)) toasts.say(Res.string.huddle_no_answer) }
                                        getting = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            kind = ButtonKind.SECONDARY,
                        )
                    }
                    // A Listen first copy: played from the card, kept into the library only on Keep.
                    arriving?.listen == true && arriving.stage == FileStage.SAVED -> {
                        LyrifyButton(stringResource(Res.string.huddle_play), onClick = { files.listen(arriving)?.let { play(listOf(it)) } }, modifier = Modifier.fillMaxWidth(), icon = glyph(Glyph.PLAY_ARROW_FILL))
                        if (answerable && graph.features.sendSongs) LyrifyButton(stringResource(Res.string.huddle_send_back), onClick = sendBack, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.SEND))
                        LyrifyButton(stringResource(Res.string.camp_keep), onClick = { keeping = true }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.DOWNLOAD))
                        if (keeping) CampSaveAsk(SongRef("$SONG_FILE_SCHEME://${arriving.fileId}"), onDismiss = { keeping = false }, asked = true) {}
                    }
                    offer is PeekOffer.Play -> {
                        if (graph.features.player) LyrifyButton(stringResource(Res.string.huddle_play), onClick = { play(listOf(offer.song)) }, modifier = Modifier.fillMaxWidth(), icon = glyph(Glyph.PLAY_ARROW_FILL))
                        if (answerable && graph.features.sendSongs) LyrifyButton(stringResource(Res.string.huddle_send_back), onClick = sendBack, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.SEND))
                    }
                    offer is PeekOffer.Ask -> {
                        LyrifyButton(
                            stringResource(Res.string.huddle_maybe_yes),
                            onClick = {
                                say(0, offer.song, true)
                                play(listOf(offer.song))
                            },
                            modifier = Modifier.fillMaxWidth(),
                            icon = glyph(Glyph.PLAY_ARROW_FILL),
                        )
                        LyrifyButton(stringResource(Res.string.huddle_maybe_no), onClick = { say(0, offer.song, false) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY)
                    }
                    // Not here, from a friend still here (fx13): its own file's step, else Get <name>'s copy, as their song's sheet.
                    answerable -> FriendSongButton(checkNotNull(friend), song, offer, copy, Modifier.fillMaxWidth()) { found -> play(listOf(found)) }
                    // A past friend's card, or one you sent: nothing to play until it is here.
                    else -> LyrifyButton(stringResource(Res.string.huddle_play), onClick = {}, modifier = Modifier.fillMaxWidth(), enabled = false)
                }
            }),
        ) {
            SentBy(card.kind, sender, color, kept.at, to = from.takeIf { mine }, id = if (mine) HuddlePhotos.OWN else kept.friend)
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)) {
                Box(Modifier.rotate(-4f).shadow(14.dp, RoundedCornerShape(26.dp), ambientColor = LocalChromeColors.current.shadowStrong, spotColor = LocalChromeColors.current.shadowStrong)) {
                    FriendArt((match as? Match.Found)?.song ?: (match as? Match.Maybe)?.song, color, RECEIVED_COVER, RoundedCornerShape(26.dp))
                }
                card.note?.let {
                    Text(
                        stringResource(Res.string.huddle_note_quoted, it),
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        color = BrandLilac,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(y = 6.dp)
                            .widthIn(max = 200.dp)
                            .rotate(2f)
                            .background(lerp(color, BrandBlack, 0.16f), RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
            Text(song.title, style = ReceivedTitle, textAlign = TextAlign.Center, maxLines = 100, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
                song.artist?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 100, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
                SongLength(song.durationMs)
            }
            // Its file's words on the chip, not Not in your library, while it comes, once saved, or why it cannot come (fx8).
            if (match != null || arriving != null) {
                HaveChip(if (match is Match.Maybe && said[0] == false) Match.Missing else match, Modifier.align(Alignment.CenterHorizontally), had = arriving?.hadHere == true, file = arriving?.let { it.shown(graph::plays) to copyWords(CopyState.File(it), from, wifiOnly) })
            }
            when {
                // The question, where the chip says the song is here (a chip of its file says it itself).
                other != null && (match is Match.Found || match is Match.Maybe) -> Text(stringResource(Res.string.huddle_file_other_copy), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                offer is PeekOffer.Ask && graph.features.player -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp),
                ) {
                    SongCover(SongArt(offer.song.path, offer.song.ref.mediaStoreId), size = 48.dp)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(Res.string.huddle_maybe_title), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                        Text(localSong(offer.song), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                // Said where Keep is, from the first day on.
                arriving?.listen == true && arriving.stage == FileStage.SAVED -> if (goes(arriving)) Text(stringResource(Res.string.huddle_listen_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                // What Get <name>'s copy does; every later step is on the button, its file's on the chip too.
                arriving == null && copy == CopyState.Offer && offer == PeekOffer.Missing && graph.features.songFiles -> Text(copyWords(copy, from, wifiOnly), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
        return
    }
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 12.dp,
        // No room for buttons where neither shows, as a song's.
        footer = if ((have.isEmpty() || !graph.features.player) && !(answerable && graph.features.sendSongs)) null else ({
            if (have.isNotEmpty() && graph.features.player) {
                LyrifyButton(pluralStringResource(Res.plurals.huddle_play_found, have.size, plainNumber(have.size.toLong())), onClick = { play(have) }, modifier = Modifier.fillMaxWidth(), icon = glyph(Glyph.PLAY_ARROW_FILL))
            }
            if (answerable && graph.features.sendSongs) LyrifyButton(stringResource(Res.string.huddle_send_back), onClick = sendBack, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.SEND))
        }),
    ) {
        SentBy(card.kind, sender, color, kept.at, to = from.takeIf { mine }, id = if (mine) HuddlePhotos.OWN else kept.friend)
        Fact(if (card.kind == CardKind.ALBUM) glyph(Glyph.ALBUM) else glyph(Glyph.QUEUE_MUSIC), cardLine(card))
        card.note?.let { Fact(glyph(Glyph.NOTES), stringResource(Res.string.huddle_note_quoted, it)) }
        if (missing.isNotEmpty()) Text(pluralStringResource(Res.plurals.huddle_missing_some, missing.size, plainNumber(missing.size.toLong())), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            card.songs.forEachIndexed { at, song ->
                // Get it: their phone's copy (item 140) while it can be asked for; nothing while it is asked or on its way.
                val copy = friend?.takeIf { answerable && graph.features.songFiles }?.let { copyState(it, song, wants, incoming.values) }
                CardSongRow(
                    song,
                    match = found?.getOrNull(at),
                    said = said[at],
                    status = copy?.takeIf { it != CopyState.Offer }?.let { copyWords(it, from, wifiOnly) },
                    onAsk = { asking = at },
                    getIt = if (copy?.offered(graph::plays) == true) {
                        {
                            if (!getting) {
                                getting = true
                                scope.launch {
                                    if (files.getCopy(kept.friend, song)) toasts.show(getString(Res.string.huddle_copy_asked, from)) else toasts.say(Res.string.huddle_no_answer)
                                    getting = false
                                }
                            }
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
    asking?.let { at ->
        (found?.getOrNull(at) as? Match.Maybe)?.let { maybe ->
            ConfirmDialog(
                title = stringResource(Res.string.huddle_maybe_title),
                text = localSong(maybe.song),
                confirm = stringResource(Res.string.huddle_yes),
                dismiss = stringResource(Res.string.huddle_maybe_no),
                icon = glyph(Glyph.HELP),
                destructive = false,
                onConfirm = {
                    say(at, maybe.song, true)
                    asking = null
                },
                onDismiss = { asking = null },
                onDismissButton = {
                    say(at, maybe.song, false)
                    asking = null
                },
            )
        }
    }
}

/**
 * Who sent a card ("Wren sent you a song", on their face), or to whom you sent it ([to]: "You sent Wren a song", on
 * yours), and when: the top of the card opened, a heading for TalkBack. [id]: whose face, for its photo ([FriendFace]).
 */
@Composable
private fun SentBy(kind: CardKind, from: String, color: Color, at: Long, to: String? = null, id: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            FriendFace(from, color, 40.dp, gap = LocalChromeColors.current.sheet, id = id)
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(
                        when (kind) {
                            CardKind.SONG -> if (to == null) Res.string.huddle_sent_song else Res.string.huddle_you_sent_song
                            CardKind.ALBUM -> if (to == null) Res.string.huddle_sent_album else Res.string.huddle_you_sent_album
                            CardKind.PLAYLIST -> if (to == null) Res.string.huddle_sent_playlist else Res.string.huddle_you_sent_playlist
                        },
                        to ?: from,
                    ),
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(whenSent(at, Clock.System.now().toEpochMilliseconds()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** A song of this library in one line, for "Is this the song?": its title, artist, album and length (none unknown). */
@Composable
fun localSong(song: Song): String = listOfNotNull(song.title, song.artist, song.album, rowLength(song.durationMs)).joinToString(" · ")

/**
 * A song of an album or playlist a friend sent: how it was found here (an icon, read by TalkBack with the song), its title
 * and artist, its length under them with where their copy is ([status], item 140), and what to do: "Is this it?" for a
 * loose match not answered yet, or Get it from their phone ([getIt]) for one not here; none while their copy is asked for
 * or on its way, nor where their phone cannot help.
 */
@Composable
private fun CardSongRow(song: CardSong, match: Match?, said: Boolean?, status: String?, onAsk: () -> Unit, getIt: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val here = match is Match.Found || (match is Match.Maybe && said == true)
    val unsure = match is Match.Maybe && said == null
    val (icon, words) = when {
        match == null -> null to null
        here -> glyph(Glyph.CHECK_CIRCLE) to stringResource(Res.string.huddle_found)
        unsure -> glyph(Glyph.HELP) to stringResource(Res.string.huddle_maybe)
        else -> glyph(Glyph.SEARCH_OFF) to stringResource(Res.string.huddle_not_found)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        val line = listOfNotNull(song.title, song.artist).joinToString(" · ")
        val description = listOfNotNull(line, lengthWords(song.durationMs).ifEmpty { null }, words, status?.takeIf { match != null && !here }).joinToString(", ")
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = description },
        ) {
            icon?.let { Icon(painterOf(it), contentDescription = null, tint = if (here) LocalBrandColors.current.suggestion else colors.onSurfaceVariant, modifier = Modifier.size(20.dp)) }
            Column {
                Text(line, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                SongLength(song.durationMs)
                if (match != null && !here) status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            }
        }
        when {
            unsure -> LyrifyButton(stringResource(Res.string.huddle_maybe_title), onClick = onAsk, kind = ButtonKind.GHOST, compact = true)
            match != null && !here && getIt != null -> LyrifyButton(stringResource(Res.string.huddle_get_it), onClick = getIt, kind = ButtonKind.GHOST, compact = true)
        }
    }
}

/** A Huddle sheet asked for from the page, Library's friends row or the host ([HuddleSheetsHost]); kept across a turn of the phone. */
@HiddenFromObjC
@Serializable
sealed interface HuddleSheet {
    /** A friend's song, from their face or their card: Play, or Get <name>'s copy ([PeekSheet]). */
    @Serializable @SerialName("peek")
    data class Peek(val friend: String) : HuddleSheet

    /** A friend's "⋯": Send a song, Start a Camp, Shared between you, Stop sharing, Rename, Remove ([FriendMenuSheet]). */
    @Serializable @SerialName("menu")
    data class Menu(val friend: String) : HuddleSheet

    /** Invite a friend: the ticket ([InviteTicketSheet]). */
    @Serializable @SerialName("ticket")
    data object Ticket : HuddleSheet

    /** Listen privately's lengths ([PrivatelySheet]). */
    @Serializable @SerialName("private")
    data object Privately : HuddleSheet

    /** A song for [friend]: the song picker while [song] (its path) is not picked yet, then Send to with it. */
    @Serializable @SerialName("send")
    data class SendTo(val friend: String, val song: String? = null) : HuddleSheet

    @Serializable @SerialName("rename")
    data class Rename(val friend: String) : HuddleSheet

    @Serializable @SerialName("remove")
    data class Remove(val friend: String) : HuddleSheet
}

/** A [HuddleSheet] in the saved state: its JSON; one this version cannot read again is no sheet. */
@HiddenFromObjC
val HuddleSheetSaver: Saver<HuddleSheet?, String> = jsonSaver(HuddleSheet.serializer())

/** A value kept as its JSON ([serializer]); one that no longer reads (from another KJB) is none. */
private fun <T : Any> jsonSaver(serializer: KSerializer<T>): Saver<T?, String> = Saver(
    save = { value -> value?.let { Json.encodeToString(serializer, it) } },
    restore = { saved ->
        try {
            Json.decodeFromString(serializer, saved)
        } catch (_: SerializationException) {
            null
        }
    },
)

/**
 * The [sheet] asked for (a friend's song or "⋯", the ticket, Listen privately, a song for a friend, Rename, Remove);
 * [onSheet] moves to another or closes (null). A friend gone meanwhile closes theirs. [ledger] feeds the song picker,
 * read only while it shows, so a ledger write draws no friends row or page again (council round 2);
 * [onPlayer] shows the player; [onPage] opens the history's pages from a friend's song and "⋯" (null outside the shell,
 * HuddleHost, where no page opens: those rows do not show, nor Start a Camp with them).
 */
@Composable
fun HuddleSheetsHost(sheet: HuddleSheet?, ledger: State<LedgerState>, onPlayer: () -> Unit, onPage: ((Page) -> Unit)?, onSheet: (HuddleSheet?) -> Unit) {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    val state = rememberHuddleState() ?: return
    val close = { onSheet(null) }
    // A Camp started from a friend's "⋯" (fx16): the Camp's sheets, here so the first send's note outlives the start
    // sheet. In the shell only, as they use its navigator; HuddleHost, outside it, opens no "⋯".
    val campView = rememberCampView()
    var campSheet by rememberSaveable(stateSaver = CampSheetSaver) { mutableStateOf<CampSheet?>(null) }
    if (onPage != null) CampSheetsHost(campSheet) { campSheet = it }
    val friend = when (sheet) {
        is HuddleSheet.Peek -> sheet.friend
        is HuddleSheet.Menu -> sheet.friend
        is HuddleSheet.SendTo -> sheet.friend
        is HuddleSheet.Rename -> sheet.friend
        is HuddleSheet.Remove -> sheet.friend
        HuddleSheet.Ticket, HuddleSheet.Privately, null -> null
    }?.let { id ->
        state.friends.firstOrNull { it.id == id } ?: run {
            // Gone meanwhile: they removed you, or you removed them, or Huddle started over.
            if (state.gone(id, past = false)) LaunchedEffect(id) { close() }
            return
        }
    }
    when (sheet) {
        null -> Unit
        is HuddleSheet.Peek -> PeekSheet(checkNotNull(friend), state, rememberCardMatcher(), onPlayer, onPage, onSheet)
        is HuddleSheet.Menu -> FriendMenuSheet(checkNotNull(friend), onPage, { campSheet = CampSheet.Start(friend.id) }.takeIf { graph.features.camp && onPage != null && !campPlayer(campView) && !campRejoin(campView) }, onSheet)
        HuddleSheet.Ticket -> InviteTicketSheet(card = null, onDismiss = close)
        HuddleSheet.Privately -> PrivatelySheet(state, onDismiss = close)
        is HuddleSheet.SendTo -> {
            val library by graph.library.collectAsStateWithLifecycle()
            val read = (library as? LibraryState.Ready)?.library
            val picked = sheet.song
            val song = picked?.let { read?.song(it) }
            when {
                // A library still being read shows the picker, one that can't be read says so there; the picked song is back with it.
                picked == null || read == null -> SongPickerScreen(ledger.value, onDismiss = close, toSend = true) { onSheet(sheet.copy(song = it.path)) }
                song != null -> SendToFriendSheet(listOf(song), CardKind.SONG, null, to = sheet.friend, onDismiss = close)
                // Not in the library (any more): said, and pick again.
                else -> LaunchedEffect(picked) {
                    scope.launch { toasts.say(Res.string.huddle_file_gone) }
                    onSheet(sheet.copy(song = null))
                }
            }
        }
        is HuddleSheet.Rename -> {
            val renamed = checkNotNull(friend)
            NameDialog(stringResource(Res.string.huddle_rename_title, renamed.shownName), renamed.shownName, glyph(Glyph.EDIT), onDismiss = close, confirm = stringResource(Res.string.lib_rename)) { name ->
                close()
                // The name they gave back when the field is left as it is.
                scope.launch { huddle.rename(renamed.id, name.takeUnless { it == renamed.name }) }
            }
        }
        is HuddleSheet.Remove -> {
            val removed = checkNotNull(friend)
            ConfirmDialog(
                title = stringResource(Res.string.huddle_remove_title, removed.shownName),
                text = stringResource(Res.string.huddle_remove_text),
                confirm = stringResource(Res.string.huddle_remove),
                dismiss = stringResource(Res.string.remove_cancel),
                icon = glyph(Glyph.PERSON_OFF),
                onConfirm = {
                    close()
                    scope.launch {
                        // Asked for, it is done even if the page closes meanwhile.
                        if (withContext(NonCancellable) { huddle.remove(removed.id) }) {
                            toasts.show(Toast(getString(Res.string.huddle_removed, removed.shownName), glyph(Glyph.PERSON_OFF)))
                        } else {
                            toasts.show(Toast(getString(Res.string.huddle_no_answer), glyph(Glyph.ERROR), Tone.ERROR))
                        }
                    }
                },
                onDismiss = close,
            )
        }
    }
}

/**
 * Plays [song], [play]'s friend's song, from the top in their one queue named [name] (playing, in Recent, or new:
 * QueueBook.playAlong, user 2026-11-25), and shows the player ([onPlayer]): a friend's song's Play.
 */
@HiddenFromObjC
fun playIt(player: PlayerUiPort, song: Song, play: FriendPlay, name: String, onPlayer: () -> Unit) {
    player.playAlong(song.ref, 0, QueueSource(SourceKind.HUDDLE, "friend:${play.friend}", name))
    onPlayer()
}

/**
 * A friend's song (the mockup's 1.2; fx13's redesign), from their face or their card: their face, name and whether they
 * play now (with the bars) or when they last did, and their "⋯"; their song with its cover glowing behind (yours, else
 * their colour), "Artist · Album" on one line, its length, and where they are in it while they play; then one main button
 * ([FriendSongButton]): Play for a song you have, from the top in their one queue ([playIt]), else Get <name>'s copy and
 * each step of getting it. A loose match asks "Is this the song?" first. Nothing shared yet: Send <name> a song. Over it,
 * the open Camp they host or are in, to Join or Ask to join (cj1, [campJoinable]). Under it, "Shared between you" and
 * "<name>'s recent plays" open the history ([onPage]).
 */
@Composable
fun PeekSheet(friend: Friend, state: HuddleState, matcher: CardMatcher?, onPlayer: () -> Unit, onPage: ((Page) -> Unit)?, onSheet: (HuddleSheet?) -> Unit) {
    val graph = LocalUiGraph.current
    val sheet = LocalChromeColors.current.sheet
    val colors = MaterialTheme.colorScheme
    val now by rememberNow(PEEK_TICK_MS)
    val files = graph.songFiles
    val wants by files.wants.collectAsStateWithLifecycle()
    val incoming by files.cards.collectAsStateWithLifecycle()
    val camp = rememberCamp()
    val campView = rememberCampView()
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val toasts = LocalToasts.current
    val current = friendsNow(state, now, campView, camp.serverNow() ?: now).firstOrNull { it.friend.id == friend.id }
    val play = current?.play
    val playing = current?.playing == true
    val found = remember(matcher, play) { play?.let { matcher?.match(it.song) } }
    // The answer to "Is this the song?" for a loose match of this play.
    var said by rememberSaveable(play?.at) { mutableStateOf<Boolean?>(null) }
    val offer = peekOffer(found, said)
    // Get <name>'s copy of their song you do not have (item 140); null for a friend on a KJB before 4.2.
    val copy = play?.takeIf { offer == PeekOffer.Missing }?.let { copyState(friend, it.song, wants, incoming.values) }
    val song = (offer as? PeekOffer.Play)?.song
    val name = friend.shownName
    val color = friendColor(friend.id)
    val close = { onSheet(null) }
    LyrifySheet(onDismiss = close, spacing = 0.dp, padding = 0.dp) {
        Box(Modifier.fillMaxWidth().clipToBounds()) {
            FriendGlow(song, color, 30.dp, Modifier.alpha(0.75f))
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(sheet.copy(alpha = 0.42f), sheet.copy(alpha = 0.92f)))))
            Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FriendFace(name, color, 44.dp, ring = if (playing) FaceRing.LIVE else FaceRing.IDLE, gap = sheet, id = friend.id)
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                        Text(name, style = PeekName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (playing) Equaliser(lerp(color, colors.onSurface, 0.3f), Modifier.size(15.dp, 12.dp))
                            Text(
                                when {
                                    playing -> stringResource(Res.string.huddle_playing_now)
                                    current?.paused == true -> stringResource(Res.string.huddle_paused)
                                    play != null -> ago(play.at, now)
                                    else -> stringResource(Res.string.huddle_nothing_yet)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.huddle_friend_more, name), { onSheet(HuddleSheet.Menu(friend.id)) }, glass = false)
                }
                if (play != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 14.dp, end = 12.dp).semantics(mergeDescendants = true) {}) {
                        Box(Modifier.shadow(12.dp, RoundedCornerShape(22.dp), ambientColor = LocalChromeColors.current.shadow, spotColor = LocalChromeColors.current.shadow)) {
                            // Not known yet: a plain tile, never the note of a song you lack (fx5, item 16).
                            if (offer == PeekOffer.Waiting) Box(Modifier.size(104.dp).clip(RoundedCornerShape(22.dp)).background(colors.surfaceContainerHigh)) else FriendArt(song, color, 104.dp, RoundedCornerShape(22.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(play.song.title, style = PeekTitle, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(listOfNotNull(play.song.artist, play.song.album).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                // While they play, the bar under the song ends with its length instead.
                                if (!playing) SongLength(play.song.durationMs)
                            }
                            if (play.favourite) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 6.dp)) {
                                    Icon(painterOf(glyph(Glyph.FAVORITE_FILL)), contentDescription = null, tint = lerp(color, colors.onSurface, 0.3f), modifier = Modifier.size(16.dp))
                                    Text(stringResource(Res.string.huddle_their_favourite, name), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = lerp(color, colors.onSurface, 0.3f))
                                }
                            }
                        }
                    }
                }
                if (play != null && playing && play.song.durationMs > 0) {
                    val at = playAlongMs(play, now)
                    Box(Modifier.padding(top = 14.dp, end = 12.dp).fillMaxWidth().height(6.dp).clip(CircleShape).background(lerp(sheet, color, 0.2f))) {
                        Box(Modifier.fillMaxWidth(at.toFloat() / play.song.durationMs).height(6.dp).background(color, CircleShape))
                    }
                    Row(Modifier.padding(top = 6.dp, end = 12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(clock(at), style = MaterialTheme.typography.bodySmall.tabular(), color = colors.onSurfaceVariant)
                        Text(clock(play.song.durationMs), style = MaterialTheme.typography.bodySmall.tabular(), color = colors.onSurfaceVariant)
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            // Their open Camp, or the one they are in (cj1): Join or Ask to join, as the Library card's Join does; with its
            // host on a KJB before 4.4, "Needs KJB 4.4" (ss1).
            campJoinable(campView, friend, state.live[friend.id]?.openCamp, now)?.takeIf { graph.features.camp }?.let { invite ->
                val joins = campJoins(invite, state)
                CampCardRow(stringResource(Res.string.camp_queue, invite.hostName), invite.song, stringResource(if (!joins) Res.string.camp_host_old else if (invite.join == CampJoin.ASK) Res.string.camp_join_ask else Res.string.camp_join), Modifier) {
                    if (!joins) {
                        lifecycle.launch { toasts.show(Toast(getString(Res.string.camp_host_newer, invite.hostName), glyph(Glyph.ERROR), Tone.ERROR)) }
                    } else {
                        close()
                        // On the activity's scope: the join outlives the sheet.
                        lifecycle.launch {
                            if (camp.join(invite.campId)) onPlayer() else toasts.show(Toast(getString(Res.string.camp_not_joined), glyph(Glyph.ERROR), Tone.ERROR))
                        }
                    }
                }
            }
            when {
                // Nothing shared yet: a song of yours for them.
                play == null -> if (graph.features.sendSongs) LyrifyButton(stringResource(Res.string.huddle_send_song_to, name), onClick = { onSheet(HuddleSheet.SendTo(friend.id)) }, modifier = Modifier.fillMaxWidth(), icon = glyph(Glyph.SEND))
                offer is PeekOffer.Ask -> if (graph.features.player) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainerHigh).padding(12.dp).semantics(mergeDescendants = true) {},
                    ) {
                        SongCover(SongArt(offer.song.path, offer.song.ref.mediaStoreId), size = 48.dp)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(Res.string.huddle_maybe_title), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                            Text(localSong(offer.song), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LyrifyButton(
                            stringResource(Res.string.huddle_maybe_no),
                            onClick = {
                                said = false
                                graph.answerDownload(play.song, offer.song.path, false)
                            },
                            modifier = Modifier.weight(1f),
                            kind = ButtonKind.SECONDARY,
                        )
                        LyrifyButton(
                            stringResource(Res.string.huddle_yes),
                            onClick = {
                                said = true
                                graph.answerDownload(play.song, offer.song.path, true)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                else -> FriendSongButton(friend, play.song, offer, copy) { mine ->
                    close()
                    playIt(graph.player, mine, play, name, onPlayer)
                }
            }
        }
        onPage?.let { open ->
            Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
                ActionRow(glyph(Glyph.SWAP_HORIZ), stringResource(Res.string.huddle_shared_title), supporting = stringResource(Res.string.huddle_thread_row_text), chevron = true) {
                    close()
                    open(Page.HuddleThread(friend.id))
                }
                ActionRow(glyph(Glyph.HISTORY), stringResource(Res.string.huddle_played_title, name), supporting = stringResource(Res.string.huddle_played_row_text, name), chevron = true) {
                    close()
                    open(Page.HuddlePlays(friend.id))
                }
            }
        }
    }
}

/**
 * A tile, a third of a row: an icon over its words, 80 dp tall. The player's "⋯" has three on top (Add to, Share, Send);
 * one in a box of its own (Share's) fills it ([modifier]).
 */
@Composable
fun RowScope.PeekTile(icon: Int, text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        modifier = Modifier
            .weight(1f)
            .then(modifier)
            .heightIn(min = 80.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(colors.surfaceContainerHigh)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    ) {
        Icon(painterOf(icon), contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(26.dp))
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = colors.onSurface, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A friend's "⋯" (the mockup's 5.1): their face and name, since when you are friends and whether they see what you play
 * (never while you listen privately), then Send <name> a song, Start a Camp with <name> ([onCamp], fx16: greyed with
 * "Needs KJB 4.2" for a KJB that cannot join; none in a Camp), "Shared between you" (the history, [onPage]), Stop
 * sharing with them (or Share with them again; songs go both ways either way), Rename (on this phone only) and Remove
 * (asked first). A friend under a stand-in name says so.
 */
@Composable
fun FriendMenuSheet(friend: Friend, onPage: ((Page) -> Unit)?, onCamp: (() -> Unit)?, onSheet: (HuddleSheet?) -> Unit) {
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    val name = friend.shownName
    val sharing = friend.sharePlays
    val now by rememberNow()
    // Listening privately, no friend sees a play, whatever their switch (Huddle.listening).
    val private = rememberHuddleState()?.privateUntil?.let { now < it } == true
    LyrifySheet(onDismiss = { onSheet(null) }, spacing = 4.dp, padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(start = 8.dp, bottom = 8.dp).semantics(mergeDescendants = true) { heading() }) {
            FriendFace(name, friendColor(friend.id), 48.dp, gap = LocalChromeColors.current.sheet, id = friend.id)
            Column(Modifier.weight(1f)) {
                Text(name, style = PeekName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(
                        if (sharing && !private) Res.string.huddle_friends_since_sees else Res.string.huddle_friends_since,
                        fullDate(friend.addedAt, now),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                friend.taken?.let { Text(stringResource(Res.string.huddle_taken_note, it, friend.name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (LocalUiGraph.current.features.sendSongs) ActionRow(glyph(Glyph.SEND), stringResource(Res.string.huddle_send_song_to, name)) { onSheet(HuddleSheet.SendTo(friend.id)) }
        // The Camp's start sheet with them ticked (fx16); a KJB before 4.4 cannot join (ss1), as the start sheet says too.
        onCamp?.let { camp ->
            ActionRow(
                glyph(Glyph.LOCAL_FIRE_DEPARTMENT),
                stringResource(Res.string.camp_start_with, name),
                supporting = stringResource(Res.string.camp_invite_newer).takeIf { friend.level < Messages.CAMP_LEVEL },
                enabled = friend.level >= Messages.CAMP_LEVEL,
            ) {
                onSheet(null)
                camp()
            }
        }
        onPage?.let { open ->
            ActionRow(glyph(Glyph.SWAP_HORIZ), stringResource(Res.string.huddle_shared_title), supporting = stringResource(Res.string.huddle_thread_row_text), chevron = true) {
                onSheet(null)
                open(Page.HuddleThread(friend.id))
            }
        }
        ActionRow(
            if (sharing) glyph(Glyph.VISIBILITY_OFF) else glyph(Glyph.VISIBILITY),
            stringResource(if (sharing) Res.string.huddle_stop_sharing else Res.string.huddle_share_again, name),
            supporting = stringResource(if (sharing) Res.string.huddle_stop_sharing_text else Res.string.huddle_share_plays_off, name),
        ) {
            onSheet(null)
            scope.launch {
                if (huddle.sharePlays(friend.id, !sharing)) {
                    toasts.show(Toast(getString(if (sharing) Res.string.huddle_share_plays_off else Res.string.huddle_share_plays_on, name), if (sharing) glyph(Glyph.VISIBILITY_OFF) else glyph(Glyph.VISIBILITY)))
                } else {
                    toasts.say(Res.string.lib_not_saved)
                }
            }
        }
        ActionRow(glyph(Glyph.EDIT), stringResource(Res.string.lib_rename), supporting = stringResource(Res.string.huddle_rename_text)) { onSheet(HuddleSheet.Rename(friend.id)) }
        ActionRow(glyph(Glyph.PERSON_OFF), stringResource(Res.string.huddle_remove), supporting = stringResource(Res.string.huddle_remove_row_text, name), danger = true) { onSheet(HuddleSheet.Remove(friend.id)) }
    }
}

/**
 * Listen privately (the mockup's 5.2): friends stop seeing what you play, songs they send still arrive; for an hour or
 * until you turn it off, and, while it is on, Share again now.
 */
@Composable
private fun PrivatelySheet(state: HuddleState, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    val hour = Clock.System.now().toEpochMilliseconds() + Huddle.HOUR_MS
    val pick = { until: Long? ->
        onDismiss()
        scope.launch { huddle.listenPrivately(until) }
    }
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(stringResource(Res.string.huddle_private), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
        Text(stringResource(Res.string.huddle_private_text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp))
        ActionRow(glyph(Glyph.HEADPHONES), stringResource(Res.string.huddle_private_hour), supporting = stringResource(Res.string.huddle_private_hour_until, clockTime(hour))) { pick(hour) }
        ActionRow(glyph(Glyph.LOCK), stringResource(Res.string.huddle_private_always), supporting = stringResource(Res.string.huddle_private_always_text)) { pick(HuddleState.FOREVER) }
        if (state.privateUntil?.let { Clock.System.now().toEpochMilliseconds() < it } == true) {
            ActionRow(glyph(Glyph.VISIBILITY), stringResource(Res.string.huddle_private_stop), supporting = stringResource(Res.string.huddle_private_off)) { pick(null) }
        }
    }
}

/** How often a friend's song's place moves on while it is open: each second, as a player's does. */
private const val PEEK_TICK_MS: Long = 1_000

/** The received card's tilted cover. */
private val RECEIVED_COVER = 168.dp

private val ReceivedTitle = display(24, 30, -0.01, weight = 700)
private val PeekName = display(18, 24, weight = 650)
private val PeekTitle = display(22, 28, -0.01, weight = 650)

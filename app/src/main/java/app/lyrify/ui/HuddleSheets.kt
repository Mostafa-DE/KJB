package app.lyrify.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.downloads.Downloads
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileSeal
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Invites
import app.lyrify.huddle.KeptCard
import app.lyrify.huddle.Match
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SendAnswer
import app.lyrify.huddle.Sent
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import java.util.Date
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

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
internal fun SendToFriendSheet(songs: List<Song>, kind: CardKind, name: String?, to: String? = null, onDismiss: () -> Unit) {
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val a11y = LocalAccessibilityManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val brand = LocalBrandColors.current
    val huddle = rememberHuddle()
    val context = LocalContext.current
    val files = remember(context) { HuddleGraph.files(context) }
    val settings = rememberSettings()
    val change = rememberSettingsChange()
    val state = rememberHuddleState() ?: return
    if (songs.isEmpty()) {
        // Nothing to send: the songs left the library meanwhile, or the playlist is empty.
        LaunchedEffect(Unit) { onDismiss() }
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
        Text(friends.singleOrNull()?.takeIf { to != null }?.let { stringResource(R.string.huddle_send_to, it.shownName) } ?: stringResource(R.string.huddle_send), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Column {
            Text(
                when (kind) {
                    CardKind.SONG -> listOfNotNull(first.title, first.artist).joinToString(" · ")
                    CardKind.ALBUM -> stringResource(R.string.lib_source_album, name.orEmpty())
                    CardKind.PLAYLIST -> stringResource(R.string.lib_source_playlist, name.orEmpty())
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (kind == CardKind.SONG) SongLength(first.durationMs)
        }
        if (needsName) {
            LyrifyField(typed, { typed = it.take(Invites.NAME_MAX) }, Modifier.fillMaxWidth(), label = stringResource(R.string.huddle_name_title), isError = nameMissing)
            Text(stringResource(R.string.huddle_name_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LyrifyField(note, { note = it.take(Messages.NOTE_MAX) }, Modifier.fillMaxWidth(), label = stringResource(R.string.huddle_note))
        // A song's own file, to friends whose KJB takes one (spec 3.1); one before 4.2 gets the card alone, and says so
        // (fx8), the switch shown or not.
        val fileable = kind == CardKind.SONG && songs.size == 1 && friends.any { it.level >= Messages.LEVEL }
        val tooBig = first.sizeBytes > Messages.FILE_MAX_BYTES
        val sendsFile = kind == CardKind.SONG && songs.size == 1 && !tooBig && settings.huddle.sendFile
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
                        if (tooBig) stringResource(R.string.huddle_file_too_big) else stringResource(R.string.huddle_file_send, Formatter.formatShortFileSize(context, first.sizeBytes)),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (tooBig) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    LyrifySwitch(withFile, enabled = !tooBig)
                }
                if (withFile && !settings.huddle.sendNoteSeen) {
                    Text(stringResource(R.string.huddle_file_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        Column {
            friends.forEach { friend ->
                NavRow(
                    title = friend.shownName,
                    sub = if (withoutFile(friend, sendsFile)) stringResource(R.string.camp_invite_old) else null,
                    description = listOfNotNull(stringResource(R.string.huddle_send_to, friend.shownName), stringResource(R.string.camp_invite_old).takeIf { withoutFile(friend, sendsFile) }).joinToString(", "),
                    lead = { FriendFace(friend.shownName, friendColor(friend.id), 44.dp) },
                    trailing = { Icon(painterResource(R.drawable.ic_send), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp)) },
                ) {
                    if (!busy && ready()) {
                        busy = true
                        val card = card()
                        onDismiss()
                        lifecycle.launch {
                            if (!named()) return@launch
                            val toast = Toast(resources.getString(if (withoutFile(friend, sendsFile)) R.string.huddle_sent_no_file else R.string.huddle_sent, friend.shownName), R.drawable.ic_send, action = resources.getString(R.string.player_undo))
                            if (withFile && friend.level >= Messages.LEVEL) {
                                // Nothing goes until the toast is gone: Undo sends nothing.
                                if (toasts.show(toast)) return@launch
                                Lyrify.settings(context).update { it.copy(huddle = it.huddle.copy(sendNoteSeen = true)) }
                                if (files.send(first, listOf(friend.id), card.note) != SendAnswer.SENT) toasts.say(resources, R.string.huddle_file_not_sent)
                                return@launch
                            }
                            val id = huddle.send(friend.id, card, holdMs = toastMillis(toast, a11y))
                            if (id == null) toasts.say(resources, R.string.lib_not_saved) else if (toasts.show(toast)) huddle.unsend(id)
                        }
                    }
                }
            }
            if (to == null) {
                NavRow(
                    title = stringResource(R.string.huddle_invite),
                    sub = stringResource(R.string.huddle_invite_gets_it),
                    titleColor = brand.highlight,
                    lead = { Tile(R.drawable.ic_add, MaterialTheme.colorScheme.surfaceContainerHigh, brand.highlight) },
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
 * the Huddle page, its lists or an invite: the sheet
 * ([ReceivedSheet]), and over it, for a song you do not have, YouTube's search ([YouTubeSearchSheet], KJB Downloads); back
 * from the search the card shows again, with the answers to "Is this the song?" given before. [playNow]: a song you have
 * plays at once. [onPlayer] shows the player; [onSendBack] answers the friend with a song of your own.
 */
@Composable
internal fun ReceivedHost(id: String?, onPlayer: () -> Unit, onSendBack: (String) -> Unit, playNow: Boolean = false, onClose: () -> Unit) {
    var youtube by rememberSaveable(stateSaver = CardSongSaver) { mutableStateOf<CardSong?>(null) }
    // Answers to "Is this the song?", by the song's place in the card; here, so they outlast the search.
    var said by rememberSaveable(id) { mutableStateOf(emptyMap<Int, Boolean>()) }
    val song = youtube
    if (song != null) {
        YouTubeSearchSheet(youTubeQuery(song), card = song, onDismiss = { youtube = null }, onStarted = { youtube = null })
        return
    }
    if (id != null) ReceivedSheet(id, playNow, said, onSaid = { said = said + it }, onYouTube = { youtube = it }, onPlayer = onPlayer, onSendBack = onSendBack, onDismiss = onClose)
}

/**
 * The card, opened (the mockup's 4.2 and 4.3): who sent it and when (to whom, for one you sent: then with neither Send
 * back nor Ask, as for a past friend's), the cover tilted like a gift (yours, else their
 * colour's pattern) with their note stuck on it, what it is, and whether you have it ([CardMatcher.match]): a song found
 * plays (Play, Send back); one found only loosely asks "Is this the song?" first; one not here says so, with Ask <name>
 * (your phone's share sheet, any chat) and Search on YouTube, whose song saved then plays here at once. An album or a
 * playlist lists each song with how it was found, plays the ones you have, and asks for the rest at once. What plays is
 * the card's own queue, "From <name>", and the player shows.
 */
@Composable
private fun ReceivedSheet(
    id: String,
    playNow: Boolean,
    said: Map<Int, Boolean>,
    onSaid: (Pair<Int, Boolean>) -> Unit,
    onYouTube: (CardSong) -> Unit,
    onPlayer: () -> Unit,
    onSendBack: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    val files = remember(context) { HuddleGraph.files(context) }
    val incoming by files.incoming.collectAsStateWithLifecycle()
    val wants by files.wants.collectAsStateWithLifecycle()
    val wifiOnly = rememberSettings().huddle.wifiOnly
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
    // Send back and Ask: a card from a friend still here.
    val answerable = !mine && friend != null
    val matcher = rememberCardMatcher()
    val found = remember(matcher, kept?.card) { kept?.card?.let { card -> matcher?.let { card.songs.map(it::match) } } }
    var asking by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(id) { if (!mine) huddle.opened(id) }
    if (kept == null || (friend == null && past == null)) {
        // Gone meanwhile: Delete history let it go with the rest of theirs.
        LaunchedEffect(id) { onDismiss() }
        return
    }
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
        Lyrify.playback(context).play(songs.map { it.ref }, 0, QueueSource(SourceKind.HUDDLE, kept.id, sender))
        onDismiss()
        onPlayer()
    }
    // "Is this the song?" for the card's song [at] and its copy [song] here: now, and kept for good (item 142).
    val say = { at: Int, song: Song, yes: Boolean ->
        onSaid(at to yes)
        Downloads.answer(context, card.songs[at], song.path, yes)
    }
    // Ask <name>: the songs not here, in one message for any chat.
    val askAll: () -> Unit = {
        val songs = missing.map { card.songs[it] }
        val text = songs.singleOrNull()?.let { resources.getString(R.string.huddle_ask_message, songBy(resources, it)) }
            ?: resources.getString(R.string.huddle_ask_message_many, songs.joinToString("\n") { songBy(resources, it) })
        scope.launch { toasts.say(resources, shareMessage(context, text)) }
    }
    val sendBack = {
        onDismiss()
        onSendBack(kept.friend)
    }
    if (playNow && card.kind == CardKind.SONG) {
        LaunchedEffect(found) { (found?.singleOrNull() as? Match.Found)?.let { play(listOf(it.song)) } }
    }
    if (card.kind == CardKind.SONG) {
        val song = card.songs.first()
        val match = found?.firstOrNull()
        val unsure = match is Match.Maybe && said[0] == null
        // Get <name>'s copy (item 140), from a friend here on KJB 4.2 or later: asked, not on their phone, or their file.
        val copy = friend?.takeIf { answerable }?.let { copyState(it, song, wants, incoming.values) }
        // Their file, asked for or come with the card (spec 3.3): on its way, saved, or not to be had.
        val arriving = (if (copy != null) (copy as? CopyState.File)?.file else card.file?.let { incoming[it.fileId] })?.takeIf { match !is Match.Found }
        LyrifySheet(
            onDismiss = onDismiss,
            spacing = 10.dp,
            footer = {
                when {
                    match is Match.Found -> {
                        LyrifyButton(stringResource(R.string.huddle_play), onClick = { play(listOf(match.song)) }, modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_play_arrow_fill)
                        if (answerable) LyrifyButton(stringResource(R.string.huddle_send_back), onClick = sendBack, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_send)
                    }
                    match is Match.Maybe && unsure -> {
                        LyrifyButton(
                            stringResource(R.string.huddle_maybe_yes),
                            onClick = {
                                say(0, match.song, true)
                                play(listOf(match.song))
                            },
                            modifier = Modifier.fillMaxWidth(),
                            icon = R.drawable.ic_play_arrow_fill,
                        )
                        LyrifyButton(stringResource(R.string.huddle_maybe_no), onClick = { say(0, match.song, false) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY)
                    }
                    // Expired before it came (item 110): Ask <name> to send it again, which wakes their phone.
                    arriving?.stage == FileStage.EXPIRED && answerable -> LyrifyButton(
                        stringResource(R.string.huddle_file_ask_again, from),
                        onClick = { scope.launch { if (files.askAgain(arriving.fileId)) toasts.show(resources.getString(R.string.huddle_file_asked, from)) else toasts.say(resources, R.string.huddle_no_answer) } },
                        modifier = Modifier.fillMaxWidth(),
                        icon = R.drawable.ic_send,
                    )
                    // On its way, or saved and not in the library yet: nothing to play until it is.
                    arriving?.stage in setOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.SAVED) ->
                        LyrifyButton(stringResource(R.string.huddle_play), onClick = {}, modifier = Modifier.fillMaxWidth(), enabled = false)
                    // Not here: their phone sends its copy (item 140), again after one that failed or found no room, or an ask
                    // with no answer yet.
                    match != null && copy?.offered == true -> LyrifyButton(
                        stringResource(R.string.huddle_get_copy, from),
                        onClick = { scope.launch { if (files.getCopy(kept.friend, song)) toasts.show(resources.getString(R.string.huddle_copy_asked, from)) else toasts.say(resources, R.string.huddle_no_answer) } },
                        modifier = Modifier.fillMaxWidth(),
                        icon = R.drawable.ic_download,
                    )
                    // Not on their phone either, a friend on an older KJB (Ask <name> in any chat), or a past friend's card: YouTube is left.
                    match != null -> {
                        if (answerable && copy == null) LyrifyButton(stringResource(R.string.huddle_ask, from), onClick = askAll, modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_send)
                        LyrifyButton(stringResource(R.string.huddle_find_youtube), onClick = { onYouTube(song) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_search)
                    }
                    else -> LyrifyButton(stringResource(R.string.huddle_play), onClick = {}, modifier = Modifier.fillMaxWidth(), enabled = false)
                }
            },
        ) {
            // Find on YouTube, the last resort, in the card's "⋯" while the song is not here (item 140).
            SentBy(card.kind, sender, color, kept.at, to = from.takeIf { mine }, onYouTube = { onYouTube(song) }.takeIf { match != null && match !is Match.Found })
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)) {
                Box(Modifier.rotate(-4f).shadow(14.dp, RoundedCornerShape(26.dp), ambientColor = LocalChromeColors.current.shadowStrong, spotColor = LocalChromeColors.current.shadowStrong)) {
                    FriendArt((match as? Match.Found)?.song ?: (match as? Match.Maybe)?.song, color, RECEIVED_COVER, RoundedCornerShape(26.dp))
                }
                card.note?.let {
                    Text(
                        stringResource(R.string.huddle_note_quoted, it),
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
            Text(song.title, style = ReceivedTitle, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
                song.artist?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.weight(1f, fill = false)) }
                SongLength(song.durationMs)
            }
            // Its file's words on the chip, not Not in your library, while it comes, once saved, or why it cannot come (fx8).
            if (match != null || arriving != null) {
                HaveChip(if (match is Match.Maybe && said[0] == false) Match.Missing else match, Modifier.align(Alignment.CenterHorizontally), file = arriving?.let { it.stage to copyWords(CopyState.File(it), from, wifiOnly) })
            }
            when {
                match is Match.Maybe && unsure -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp),
                ) {
                    SongCover(SongArt(match.song.path, match.song.ref.mediaStoreId), size = 48.dp)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.huddle_maybe_title), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                        Text(localSong(match.song), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                // Said on the chip.
                arriving != null -> Unit
                match != null && match !is Match.Found && copy != null -> Text(copyWords(copy, from, wifiOnly), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                match != null && match !is Match.Found && answerable -> Text(stringResource(R.string.huddle_missing, from), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
        return
    }
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 12.dp,
        footer = {
            if (have.isNotEmpty()) {
                LyrifyButton(pluralStringResource(R.plurals.huddle_play_found, have.size, have.size), onClick = { play(have) }, modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_play_arrow_fill)
            }
            if (answerable && missing.isNotEmpty()) LyrifyButton(stringResource(R.string.huddle_ask, from), onClick = askAll, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY)
            if (answerable) LyrifyButton(stringResource(R.string.huddle_send_back), onClick = sendBack, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_send)
        },
    ) {
        SentBy(card.kind, sender, color, kept.at, to = from.takeIf { mine })
        Fact(if (card.kind == CardKind.ALBUM) R.drawable.ic_album else R.drawable.ic_queue_music, cardLine(card))
        card.note?.let { Fact(R.drawable.ic_notes, stringResource(R.string.huddle_note_quoted, it)) }
        if (missing.isNotEmpty()) Text(pluralStringResource(R.plurals.huddle_missing_some, missing.size, missing.size), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            card.songs.forEachIndexed { at, song ->
                // Get it: their phone's copy (item 140) while it can be asked for, else YouTube; nothing while it is asked or on its way.
                val copy = friend?.takeIf { answerable }?.let { copyState(it, song, wants, incoming.values) }
                CardSongRow(
                    song,
                    match = found?.getOrNull(at),
                    said = said[at],
                    status = copy?.takeIf { it != CopyState.Offer }?.let { copyWords(it, from, wifiOnly) },
                    onAsk = { asking = at },
                    getIt = when {
                        copy?.offered == true -> R.string.huddle_get_it to {
                            scope.launch { if (files.getCopy(kept.friend, song)) toasts.show(resources.getString(R.string.huddle_copy_asked, from)) else toasts.say(resources, R.string.huddle_no_answer) }
                        }
                        copy == null || copy == CopyState.NotHere -> R.string.huddle_find_youtube to { onYouTube(song) }
                        else -> null
                    },
                )
            }
        }
    }
    asking?.let { at ->
        (found?.getOrNull(at) as? Match.Maybe)?.let { maybe ->
            ConfirmDialog(
                title = stringResource(R.string.huddle_maybe_title),
                text = localSong(maybe.song),
                confirm = stringResource(R.string.huddle_yes),
                dismiss = stringResource(R.string.huddle_maybe_no),
                icon = R.drawable.ic_help,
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
 * yours), and when: the top of the card opened, a heading for TalkBack. With [onYouTube], the card's "⋯" holds Find on
 * YouTube (item 140).
 */
@Composable
private fun SentBy(kind: CardKind, from: String, color: Color, at: Long, to: String? = null, onYouTube: (() -> Unit)? = null) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
            FriendFace(from, color, 40.dp, gap = LocalChromeColors.current.sheet)
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(
                        when (kind) {
                            CardKind.SONG -> if (to == null) R.string.huddle_sent_song else R.string.huddle_you_sent_song
                            CardKind.ALBUM -> if (to == null) R.string.huddle_sent_album else R.string.huddle_you_sent_album
                            CardKind.PLAYLIST -> if (to == null) R.string.huddle_sent_playlist else R.string.huddle_you_sent_playlist
                        },
                        to ?: from,
                    ),
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(whenSent(context, at, System.currentTimeMillis()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        onYouTube?.let { find ->
            var open by remember { mutableStateOf(false) }
            Box {
                ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.menu_more), { open = true }, glass = false)
                LyrifyMenu(expanded = open, onDismiss = { open = false }) {
                    MenuRow(stringResource(R.string.huddle_find_youtube), R.drawable.ic_search, onClick = {
                        open = false
                        find()
                    })
                }
            }
        }
    }
}

/** What YouTube is asked for a song a friend sent or played: its artist and title. */
internal fun youTubeQuery(song: CardSong): String = listOfNotNull(song.artist, song.title).joinToString(" ")

/** A song of this library in one line, for "Is this the song?": its title, artist, album and length (none unknown). */
@Composable
internal fun localSong(song: Song): String = listOfNotNull(song.title, song.artist, song.album, rowLength(song.durationMs)).joinToString(" · ")

/**
 * What a friend's song you do not have says of their copy ([copy], item 140; their [name]): how to get it, asked, not on
 * their phone, or where their file is (waiting for Wi-Fi with [wifiOnly] on).
 */
@Composable
internal fun copyWords(copy: CopyState, name: String, wifiOnly: Boolean): String = when (copy) {
    CopyState.Offer -> stringResource(R.string.huddle_copy_missing, name)
    CopyState.Asked -> stringResource(R.string.huddle_copy_asked, name)
    CopyState.NotHere -> stringResource(R.string.huddle_copy_not_here, name)
    CopyState.Declined -> stringResource(R.string.huddle_copy_not_here, name)
    is CopyState.File -> when (copy.file.stage) {
        FileStage.WAITING -> stringResource(if (wifiOnly) R.string.huddle_file_wifi else R.string.huddle_file_waiting)
        FileStage.RECEIVING -> stringResource(R.string.huddle_file_getting, copy.file.got * 100 / FileSeal.records(copy.file.file.size).coerceAtLeast(1))
        FileStage.SAVED -> stringResource(R.string.huddle_file_saved)
        FileStage.EXPIRED -> stringResource(R.string.huddle_file_expired)
        FileStage.FAILED -> stringResource(R.string.huddle_file_failed)
        FileStage.NO_ROOM -> stringResource(R.string.huddle_file_no_room)
        FileStage.HELD -> stringResource(R.string.huddle_file_waiting)
    }
}

@Composable
internal fun FriendSongButton(friend: Friend, song: CardSong, offer: PeekOffer, copy: CopyState?, modifier: Modifier = Modifier, compact: Boolean = false, onPlay: (Song) -> Unit) = Unit

/**
 * A song of an album or playlist a friend sent: how it was found here (an icon, read by TalkBack with the song), its title
 * and artist, its length under them with where their copy is ([status], item 140), and what to do: "Is this it?" for a
 * loose match not answered yet, or [getIt]'s words and tap for one not here: Get it from their phone (again while an ask
 * has no answer), Find on YouTube where their phone cannot help, none while their copy is on its way.
 */
@Composable
private fun CardSongRow(song: CardSong, match: Match?, said: Boolean?, status: String?, onAsk: () -> Unit, getIt: Pair<Int, () -> Unit>?) {
    val colors = MaterialTheme.colorScheme
    val here = match is Match.Found || (match is Match.Maybe && said == true)
    val unsure = match is Match.Maybe && said == null
    val (icon, words) = when {
        match == null -> null to null
        here -> R.drawable.ic_check_circle to stringResource(R.string.huddle_found)
        unsure -> R.drawable.ic_help to stringResource(R.string.huddle_maybe)
        else -> R.drawable.ic_search_off to stringResource(R.string.huddle_not_found)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        val line = listOfNotNull(song.title, song.artist).joinToString(" · ")
        val description = listOfNotNull(line, lengthWords(song.durationMs).ifEmpty { null }, words, status?.takeIf { match != null && !here }).joinToString(", ")
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = description },
        ) {
            icon?.let { Icon(painterResource(it), contentDescription = null, tint = if (here) LocalBrandColors.current.suggestion else colors.onSurfaceVariant, modifier = Modifier.size(20.dp)) }
            Column {
                Text(line, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                SongLength(song.durationMs)
                if (match != null && !here) status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            }
        }
        when {
            unsure -> LyrifyButton(stringResource(R.string.huddle_maybe_title), onClick = onAsk, kind = ButtonKind.GHOST, compact = true)
            match != null && !here && getIt != null -> LyrifyButton(stringResource(getIt.first), onClick = getIt.second, kind = ButtonKind.GHOST, compact = true)
        }
    }
}

/** A Huddle sheet asked for from the page, Library's friends row or the host ([HuddleSheetsHost]); kept across a turn of the phone. */
@Serializable
sealed interface HuddleSheet {
    /** A friend's song, from their face or their card: Play along, Play it, Send back ([PeekSheet]). */
    @Serializable @SerialName("peek")
    data class Peek(val friend: String) : HuddleSheet

    /**
     * A friend's "⋯": Send a song, Stop sharing, Rename, Remove ([FriendMenuSheet]); from their song you do not have
     * ([song]), Find on YouTube first (item 140).
     */
    @Serializable @SerialName("menu")
    data class Menu(val friend: String, val song: CardSong? = null) : HuddleSheet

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
internal val HuddleSheetSaver: Saver<HuddleSheet?, String> = jsonSaver(HuddleSheet.serializer())

/** A friend's song whose YouTube search is open over its sheet ([YouTubeSearchSheet]), kept as [HuddleSheetSaver] keeps a sheet. */
internal val CardSongSaver: Saver<CardSong?, String> = jsonSaver(CardSong.serializer())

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
 * The [sheet] asked for (a friend's song or "⋯", the ticket, Listen privately, a song for a friend, Rename, Remove), and
 * YouTube's search over a friend's song you do not have; [onSheet] moves to another or closes (null). A friend gone
 * meanwhile closes theirs. [ledger] feeds the song picker; [onPlayer] shows the player; [onPage] opens the history's pages
 * from a friend's song and "⋯" (null outside the shell, HuddleHost, where no page opens: those rows do not show).
 */
@Composable
internal fun HuddleSheetsHost(sheet: HuddleSheet?, ledger: LedgerState, onPlayer: () -> Unit, onPage: ((Page) -> Unit)?, onSheet: (HuddleSheet?) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    var youtube by rememberSaveable(stateSaver = CardSongSaver) { mutableStateOf<CardSong?>(null) }
    youtube?.let { song ->
        YouTubeSearchSheet(youTubeQuery(song), card = song, onDismiss = { youtube = null }, onStarted = { youtube = null })
        return
    }
    val state = rememberHuddleState() ?: return
    val close = { onSheet(null) }
    val friend = when (sheet) {
        is HuddleSheet.Peek -> sheet.friend
        is HuddleSheet.Menu -> sheet.friend
        is HuddleSheet.SendTo -> sheet.friend
        is HuddleSheet.Rename -> sheet.friend
        is HuddleSheet.Remove -> sheet.friend
        HuddleSheet.Ticket, HuddleSheet.Privately, null -> null
    }?.let { id ->
        state.friends.firstOrNull { it.id == id } ?: run {
            // Gone meanwhile: they removed you, or you removed them.
            LaunchedEffect(id) { close() }
            return
        }
    }
    when (sheet) {
        null -> Unit
        is HuddleSheet.Peek -> PeekSheet(checkNotNull(friend), state, rememberCardMatcher(), onPlayer, onPage, onSheet, onYouTube = { youtube = it })
        is HuddleSheet.Menu -> FriendMenuSheet(checkNotNull(friend), sheet.song, onPage, onSheet) { song ->
            // Back from the search, their song again.
            onSheet(HuddleSheet.Peek(sheet.friend))
            youtube = song
        }
        HuddleSheet.Ticket -> InviteTicketSheet(card = null, onDismiss = close)
        HuddleSheet.Privately -> PrivatelySheet(state, onDismiss = close)
        is HuddleSheet.SendTo -> {
            val library by remember(context) { LibraryGraph.repository(context).state }.collectAsStateWithLifecycle()
            val read = (library as? LibraryState.Ready)?.library
            val picked = sheet.song
            when {
                picked == null -> SongPickerScreen(ledger, onDismiss = close) { entry -> onSheet(sheet.copy(song = entry.path)) }
                // Picked while the library is read: Send to waits for it.
                read == null -> Unit
                // Gone from the library meanwhile: pick again.
                else -> read.song(picked)?.let { SendToFriendSheet(listOf(it), CardKind.SONG, null, to = sheet.friend, onDismiss = close) }
                    ?: SongPickerScreen(ledger, onDismiss = close) { entry -> onSheet(sheet.copy(song = entry.path)) }
            }
        }
        is HuddleSheet.Rename -> {
            val renamed = checkNotNull(friend)
            NameDialog(stringResource(R.string.huddle_rename_title, renamed.shownName), renamed.shownName, R.drawable.ic_edit, onDismiss = close, confirm = R.string.lib_rename) { name ->
                close()
                // The name they gave back when the field is left as it is.
                scope.launch { huddle.rename(renamed.id, name.takeUnless { it == renamed.name }) }
            }
        }
        is HuddleSheet.Remove -> {
            val removed = checkNotNull(friend)
            ConfirmDialog(
                title = stringResource(R.string.huddle_remove_title, removed.shownName),
                text = stringResource(R.string.huddle_remove_text),
                confirm = stringResource(R.string.huddle_remove),
                dismiss = stringResource(R.string.remove_cancel),
                icon = R.drawable.ic_person_off,
                onConfirm = {
                    close()
                    scope.launch {
                        // Asked for, it is done even if the page closes meanwhile.
                        if (withContext(NonCancellable) { huddle.remove(removed.id) }) {
                            toasts.show(Toast(resources.getString(R.string.huddle_removed, removed.shownName), R.drawable.ic_person_off))
                        } else {
                            toasts.show(Toast(resources.getString(R.string.huddle_no_answer), R.drawable.ic_error, Tone.ERROR))
                        }
                    }
                },
                onDismiss = close,
            )
        }
    }
}

/**
 * Plays [song] from where [play]'s friend is in it ([playAlongMs]), in their one queue named [name] (playing, in Recent,
 * or new: QueueBook.playAlong, user 2026-11-25), and shows the player.
 */
internal fun playAlong(context: Context, song: Song, play: FriendPlay, name: String, onPlayer: () -> Unit) {
    PlayerGraph.connection(context).playAlong(song.ref, playAlongMs(play, System.currentTimeMillis()), QueueSource(SourceKind.HUDDLE, "friend:${play.friend}", name))
    onPlayer()
}

/** Plays [song], [play]'s friend's song, from the top in their one queue named [name] ([playAlong]), and shows the player ([onPlayer]): Play it. */
internal fun playIt(context: Context, song: Song, play: FriendPlay, name: String, onPlayer: () -> Unit) {
    PlayerGraph.connection(context).playAlong(song.ref, 0, QueueSource(SourceKind.HUDDLE, "friend:${play.friend}", name))
    onPlayer()
}

/**
 * A friend's song (the mockup's 1.2), from their face or their card: their song big, its cover glowing behind (yours,
 * else their colour), where they are in it while they play ("Paused" while paused; its length after the artist while they
 * do not play), and tiles: Play along (from where
 * they are, while they play), Play it (from the top) and Send back; for a song you do not have, Ask <name> and Search on
 * YouTube in place of the first two. Their "⋯" sits at the top. Nothing shared yet: only Send a song. Under them, "You
 * and <name>" and "What <name> played" open the history ([onPage]).
 */
@Composable
internal fun PeekSheet(friend: Friend, state: HuddleState, matcher: CardMatcher?, onPlayer: () -> Unit, onPage: ((Page) -> Unit)?, onSheet: (HuddleSheet?) -> Unit, onYouTube: (CardSong) -> Unit = {}) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val sheet = LocalChromeColors.current.sheet
    val colors = MaterialTheme.colorScheme
    val now by rememberNow(PEEK_TICK_MS)
    val files = remember(context) { HuddleGraph.files(context) }
    val wants by files.wants.collectAsStateWithLifecycle()
    val incoming by files.incoming.collectAsStateWithLifecycle()
    val wifiOnly = rememberSettings().huddle.wifiOnly
    val current = friendsNow(state, now).firstOrNull { it.friend.id == friend.id }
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
                    FriendFace(name, color, 44.dp, ring = if (playing) FaceRing.LIVE else FaceRing.IDLE, gap = sheet)
                    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                        Text(name, style = PeekName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (playing) Equaliser(lerp(color, colors.onSurface, 0.3f), Modifier.size(15.dp, 12.dp))
                            Text(
                                when {
                                    playing -> stringResource(R.string.huddle_playing_now)
                                    current?.paused == true -> stringResource(R.string.huddle_paused)
                                    play != null -> ago(play.at, now)
                                    else -> stringResource(R.string.huddle_nothing_yet)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.huddle_friend_more, name), { onSheet(HuddleSheet.Menu(friend.id, play?.song?.takeIf { offer == PeekOffer.Missing })) }, glass = false)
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
                                Text(listOfNotNull(play.song.artist, play.song.album).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                // While they play, the bar under the song ends with its length instead.
                                if (!playing) SongLength(play.song.durationMs)
                            }
                            if (play.favourite) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 6.dp)) {
                                    Icon(painterResource(R.drawable.ic_favorite_fill), contentDescription = null, tint = lerp(color, colors.onSurface, 0.3f), modifier = Modifier.size(16.dp))
                                    Text(stringResource(R.string.huddle_their_favourite, name), style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = lerp(color, colors.onSurface, 0.3f))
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
        if (play != null && offer is PeekOffer.Ask) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.surfaceContainerHigh).padding(12.dp).semantics(mergeDescendants = true) {},
                ) {
                    SongCover(SongArt(offer.song.path, offer.song.ref.mediaStoreId), size = 48.dp)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.huddle_maybe_title), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                        Text(localSong(offer.song), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LyrifyButton(
                        stringResource(R.string.huddle_maybe_no),
                        onClick = {
                            said = false
                            Downloads.answer(context, play.song, offer.song.path, false)
                        },
                        modifier = Modifier.weight(1f),
                        kind = ButtonKind.SECONDARY,
                    )
                    LyrifyButton(
                        stringResource(R.string.huddle_yes),
                        onClick = {
                            said = true
                            Downloads.answer(context, play.song, offer.song.path, true)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp)) {
            // Not known yet (fx5, item 16): blank tiles where Play along and Play it may come, so nothing moves once known.
            if (play != null && offer == PeekOffer.Waiting) repeat(if (playing) 2 else 1) { Box(Modifier.weight(1f).heightIn(min = 80.dp).clip(RoundedCornerShape(22.dp)).background(colors.surfaceContainerHigh.copy(alpha = 0.5f))) }
            if (play != null && song != null) {
                if (playing) {
                    PeekTile(R.drawable.ic_headphones, stringResource(R.string.huddle_play_along), hot = color) {
                        close()
                        playAlong(context, song, play, name, onPlayer)
                    }
                }
                PeekTile(R.drawable.ic_replay, stringResource(R.string.huddle_play_it)) {
                    close()
                    playIt(context, song, play, name, onPlayer)
                }
            }
            // Only once it is known not to be here: before the library is matched, nothing to ask for. Their phone sends its
            // copy (item 140); a KJB before 4.2 is asked in any chat. YouTube is the last resort, in their "⋯" too.
            if (play != null && offer == PeekOffer.Missing) {
                when {
                    copy == null -> {
                        PeekTile(R.drawable.ic_send, stringResource(R.string.huddle_ask, name)) { scope.launch { toasts.say(resources, shareMessage(context, resources.getString(R.string.huddle_ask_message, songBy(resources, play.song)))) } }
                        PeekTile(R.drawable.ic_search, stringResource(R.string.huddle_find_youtube)) { onYouTube(play.song) }
                    }
                    copy.offered -> PeekTile(R.drawable.ic_download, stringResource(R.string.huddle_get_copy, name), hot = color) {
                        scope.launch { if (files.getCopy(friend.id, play.song)) toasts.show(resources.getString(R.string.huddle_copy_asked, name)) else toasts.say(resources, R.string.huddle_no_answer) }
                    }
                    copy == CopyState.NotHere -> PeekTile(R.drawable.ic_search, stringResource(R.string.huddle_find_youtube)) { onYouTube(play.song) }
                }
            }
            PeekTile(R.drawable.ic_send, stringResource(if (play == null) R.string.huddle_send_song else R.string.huddle_send_back)) { onSheet(HuddleSheet.SendTo(friend.id)) }
        }
        copy?.let {
            Text(
                copyWords(it, name, wifiOnly),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 8.dp),
            )
        }
        // Kept in its place, unseen, while the match is not known, so the sheet does not grow once it is (fx5, item 16).
        if (play != null && playing && (song != null || offer == PeekOffer.Waiting)) {
            Text(
                stringResource(R.string.huddle_play_along_foot, clock(playAlongMs(play, now)), name),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 8.dp)
                    .then(if (song == null) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier),
            )
        }
        onPage?.let { open ->
            Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
                ActionRow(R.drawable.ic_swap_horiz, stringResource(R.string.huddle_thread_title, name), supporting = stringResource(R.string.huddle_thread_row_text), chevron = true) {
                    close()
                    open(Page.HuddleThread(friend.id))
                }
                ActionRow(R.drawable.ic_history, stringResource(R.string.huddle_played_title, name), supporting = stringResource(R.string.huddle_played_row_text), chevron = true) {
                    close()
                    open(Page.HuddlePlays(friend.id))
                }
            }
        }
    }
}

/**
 * One of a friend's song's tiles, a third of the row: an icon over its words, 80 dp tall; [hot] in the friend's colour
 * (Play along). The player's "⋯" has three on top (Add to, Share, Send); one in a box of its own (Share's) fills it ([modifier]).
 */
@Composable
internal fun RowScope.PeekTile(@DrawableRes icon: Int, text: String, modifier: Modifier = Modifier, hot: Color? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ground = hot?.let { lerp(it, BrandBlack, 0.16f) } ?: colors.surfaceContainerHigh
    val ink = if (hot != null) BrandLilac else colors.onSurface
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        modifier = Modifier
            .weight(1f)
            .then(modifier)
            .heightIn(min = 80.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(ground)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(26.dp))
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = ink, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A friend's "⋯" (the mockup's 5.1): their face and name, since when you are friends and whether they see what you play,
 * then Send a song, "You and <name>" (the history, [onPage]), Stop sharing with them (or Share with them again; songs go
 * both ways either way), Rename (on this phone only) and Remove (asked first). A friend under a stand-in name says so.
 * Over their [song] you do not have, Find on YouTube comes first ([onYouTube], the last resort, item 140).
 */
@Composable
internal fun FriendMenuSheet(friend: Friend, song: CardSong? = null, onPage: ((Page) -> Unit)?, onSheet: (HuddleSheet?) -> Unit, onYouTube: (CardSong) -> Unit = {}) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    val name = friend.shownName
    val sharing = friend.sharePlays
    LyrifySheet(onDismiss = { onSheet(null) }, spacing = 4.dp, padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(start = 8.dp, bottom = 8.dp).semantics(mergeDescendants = true) { heading() }) {
            FriendFace(name, friendColor(friend.id), 48.dp, gap = LocalChromeColors.current.sheet)
            Column(Modifier.weight(1f)) {
                Text(name, style = PeekName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(
                        if (sharing) R.string.huddle_friends_since_sees else R.string.huddle_friends_since,
                        DateUtils.formatDateTime(context, friend.addedAt, DateUtils.FORMAT_SHOW_DATE),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                friend.taken?.let { Text(stringResource(R.string.huddle_taken_note, it, friend.name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        song?.let { ActionRow(R.drawable.ic_search, stringResource(R.string.huddle_find_youtube), supporting = it.title) { onYouTube(it) } }
        ActionRow(R.drawable.ic_send, stringResource(R.string.huddle_send_song_to, name)) { onSheet(HuddleSheet.SendTo(friend.id)) }
        onPage?.let { open ->
            ActionRow(R.drawable.ic_swap_horiz, stringResource(R.string.huddle_thread_title, name), supporting = stringResource(R.string.huddle_thread_row_text), chevron = true) {
                onSheet(null)
                open(Page.HuddleThread(friend.id))
            }
        }
        ActionRow(
            if (sharing) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
            stringResource(if (sharing) R.string.huddle_stop_sharing else R.string.huddle_share_again, name),
            supporting = stringResource(if (sharing) R.string.huddle_stop_sharing_text else R.string.huddle_share_plays_off, name),
        ) {
            onSheet(null)
            scope.launch {
                if (huddle.sharePlays(friend.id, !sharing)) {
                    toasts.show(Toast(resources.getString(if (sharing) R.string.huddle_share_plays_off else R.string.huddle_share_plays_on, name), if (sharing) R.drawable.ic_visibility_off else R.drawable.ic_visibility))
                } else {
                    toasts.say(resources, R.string.lib_not_saved)
                }
            }
        }
        ActionRow(R.drawable.ic_edit, stringResource(R.string.lib_rename), supporting = stringResource(R.string.huddle_rename_text)) { onSheet(HuddleSheet.Rename(friend.id)) }
        ActionRow(R.drawable.ic_person_off, stringResource(R.string.huddle_remove), supporting = stringResource(R.string.huddle_remove_row_text, name), danger = true) { onSheet(HuddleSheet.Remove(friend.id)) }
    }
}

/**
 * Listen privately (the mockup's 5.2): friends stop seeing what you play, songs they send still arrive; for an hour or
 * until you turn it off, and, while it is on, Share again now.
 */
@Composable
private fun PrivatelySheet(state: HuddleState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddle()
    val hour = System.currentTimeMillis() + Huddle.HOUR_MS
    val pick = { until: Long? ->
        onDismiss()
        scope.launch { huddle.listenPrivately(until) }
    }
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(stringResource(R.string.huddle_private), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
        Text(stringResource(R.string.huddle_private_text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp))
        ActionRow(R.drawable.ic_headphones, stringResource(R.string.huddle_private_hour), supporting = stringResource(R.string.huddle_private_hour_until, DateFormat.getTimeFormat(context).format(Date(hour)))) { pick(hour) }
        ActionRow(R.drawable.ic_lock, stringResource(R.string.huddle_private_always), supporting = stringResource(R.string.huddle_private_always_text)) { pick(HuddleState.FOREVER) }
        if (state.privateUntil?.let { System.currentTimeMillis() < it } == true) {
            ActionRow(R.drawable.ic_visibility, stringResource(R.string.huddle_private_stop), supporting = stringResource(R.string.huddle_private_off)) { pick(null) }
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

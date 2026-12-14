package app.lyrify.ui

import android.icu.text.ListFormatter
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.audio.LiveEq
import app.lyrify.huddle.CampControl
import app.lyrify.huddle.CampDedication
import app.lyrify.huddle.CampSuggested
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampMeet
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.KeepAnswer
import app.lyrify.huddle.Match
import app.lyrify.huddle.MeetState
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SongFiles
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.Timeline
import app.lyrify.huddle.campBringRoom
import app.lyrify.huddle.campBrings
import app.lyrify.huddle.campMeet
import app.lyrify.huddle.campPlace
import app.lyrify.huddle.campQueueTaps
import app.lyrify.huddle.campSocial
import app.lyrify.huddle.rebased
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerGraph
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.CampSettings
import app.lyrify.settings.DockTab
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt
import java.text.BreakIterator

// The Camp's sheets (lane A4, the approved mockup's flows 1, 3, 4, 6, 7, 8, 9 and 10): Start a Camp with its invites and
// switches and the first send's note, Camp settings with "My speaker is late", the Camp queue, a member's Next, the
// host's End (a closing line, or pass the mic) and a member's Leave with a goodbye (4.5); and, from anywhere (CampHost), a
// song tapped in a Camp, and Delete mine or Keep both. Each sheet is drawn from what it is handed; its host
// reads the Camp and acts.

/** A Camp sheet asked for from the player or a card ([CampSheetsHost]); kept across a turn of the phone. */
@Serializable
sealed interface CampSheet {
    /** Start a Camp; from a friend's "⋯" (fx16), that [friend] alone is ticked at first. */
    @Serializable @SerialName("start")
    data class Start(val friend: String? = null) : CampSheet

    @Serializable @SerialName("settings")
    data object Settings : CampSheet

    @Serializable @SerialName("queue")
    data object Queue : CampSheet

    /** A member's Next while only the host controls: Ask to skip, Listen on my own. */
    @Serializable @SerialName("next")
    data object Next : CampSheet

    /** A member's Leave in a Camp with its social side (4.5): a goodbye, then Leave. */
    @Serializable @SerialName("leave")
    data object Leave : CampSheet

    /** The host's End (4.5): a closing line and End for everyone, or pass the mic and leave. */
    @Serializable @SerialName("end")
    data object End : CampSheet

    /** Who's in the Camp, from the header's faces (cm1). */
    @Serializable @SerialName("members")
    data object Members : CampSheet

    /** The host's Invite a friend, from Who's in the Camp (cj1). */
    @Serializable @SerialName("invite")
    data object Invite : CampSheet

    /** A member's friend request to this phone, opened again from their row's Accept (F2): who sent it, [self] as [name]. */
    @Serializable @SerialName("request")
    data class Request(val self: String, val name: String) : CampSheet
}

/** A [CampSheet] in the saved state: its JSON; one this version cannot read again is no sheet. */
internal val CampSheetSaver: Saver<CampSheet?, String> = Saver(
    save = { sheet -> sheet?.let { Json.encodeToString(CampSheet.serializer(), it) } },
    restore = { saved ->
        try {
            Json.decodeFromString(CampSheet.serializer(), saved)
        } catch (_: SerializationException) {
            null
        }
    },
)

/**
 * The [sheet] asked for, acting on the Camp; [onSheet] moves to another or closes (null). A start that sends songs shows
 * "Send only songs you're allowed to share." first, once (item 113; Huddle's `sendNoteSeen`, shared with a sent song
 * file). What a start, a leave or an end says outlives the sheet (the activity's scope).
 */
@Composable
internal fun CampSheetsHost(sheet: CampSheet?, onSheet: (CampSheet?) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val scope = rememberCoroutineScope()
    val camp = rememberCamp()
    val view = rememberCampView()
    val store = rememberSettingsStore()
    val settings by store.settings.collectAsStateWithLifecycle(initialValue = null)
    val connection = remember(context) { PlayerGraph.connection(context) }
    val ui by connection.ui.collectAsStateWithLifecycle()
    val huddle = rememberHuddleState() ?: HuddleState()
    val nav = LocalNavigator.current
    // A start waiting for the first send's note: the friends and the rules picked.
    var noted by remember { mutableStateOf<Pair<Set<String>, CampSettings>?>(null) }
    val close = { onSheet(null) }
    val start = { ids: Set<String>, rules: CampSettings ->
        lifecycle.launch {
            store.update { it.copy(camp = it.camp.copy(control = rules.control, membersAdd = rules.membersAdd, autoSend = rules.autoSend, membersKeep = rules.membersKeep, join = rules.join, membersInvite = rules.membersInvite)) }
            if (camp.start(ids.toList(), rules)) {
                val words = if (rules.join == CampJoin.INVITE) resources.getQuantityString(R.plurals.camp_is_on, ids.size, ids.size) else resources.getString(R.string.camp_is_open)
                toasts.show(Toast(words, R.drawable.ic_local_fire_department))
            } else {
                toasts.show(Toast(resources.getString(R.string.camp_not_started), R.drawable.ic_error, Tone.ERROR))
            }
        }
    }
    noted?.let { (ids, rules) ->
        ConfirmDialog(
            title = stringResource(R.string.camp_note_title),
            text = stringResource(R.string.camp_note_text),
            confirm = stringResource(R.string.camp_note_ok),
            dismiss = stringResource(R.string.remove_cancel),
            icon = R.drawable.ic_send,
            destructive = false,
            onConfirm = {
                noted = null
                lifecycle.launch { store.update { it.copy(huddle = it.huddle.copy(sendNoteSeen = true)) } }
                start(ids, rules)
            },
            onDismiss = { noted = null },
        )
    }
    val host = view.hostName.orEmpty()
    when (sheet) {
        null -> Unit
        is CampSheet.Start -> {
            val read = settings ?: return
            val (able, unable) = campFriends(huddle)
            StartCampSheet(able, unable, ui?.let { shownTitle(it, read.library) }.takeIf { ui?.song != null }, read.camp, sheet.friend, onDismiss = close) { ids, rules ->
                close()
                if (rules.autoSend && !read.huddle.sendNoteSeen) noted = ids to rules else start(ids, rules)
            }
        }
        CampSheet.Settings -> {
            val read = settings ?: return
            val output by remember(context) { LiveEq.of(context.applicationContext).output }.collectAsStateWithLifecycle()
            val state = view.state
            CampSettingsSheet(
                hosting = view.phase == CampPhase.HOSTING,
                who = stringResource(campControlWords(view, huddle.self)),
                rules = CampSettings(state?.control ?: read.camp.control, state?.membersAdd ?: read.camp.membersAdd, state?.autoSend ?: read.camp.autoSend, state?.membersKeep ?: read.camp.membersKeep, join = state?.join ?: read.camp.join, membersInvite = state?.membersInvite ?: read.camp.membersInvite),
                lateMs = read.camp.lateMs[output.id] ?: 0,
                keep = view.keep ?: read.camp.keep,
                hostName = host,
                cleanWords = read.camp.cleanWords,
                onRules = { rules ->
                    scope.launch {
                        camp.changeRules(rules)
                        store.update { it.copy(camp = it.camp.copy(control = rules.control, membersAdd = rules.membersAdd, autoSend = rules.autoSend, membersKeep = rules.membersKeep, join = rules.join, membersInvite = rules.membersInvite)) }
                    }
                },
                onKeep = { keep ->
                    camp.keep(keep)
                    scope.launch { store.update { it.copy(camp = it.camp.copy(keep = keep)) } }
                },
                onLate = { ms -> scope.launch { store.update { it.copy(camp = it.camp.copy(lateMs = it.camp.lateMs + (output.id to ms))) } } },
                onCleanWords = { on -> scope.launch { store.update { it.copy(camp = it.camp.copy(cleanWords = on)) } } },
                onLeave = {
                    when {
                        view.phase == CampPhase.HOSTING -> onSheet(CampSheet.End)
                        campSocial(view, huddle) -> onSheet(CampSheet.Leave)
                        else -> {
                            close()
                            lifecycle.launch {
                                camp.leave()
                                toasts.show(Toast(resources.getString(R.string.camp_left), R.drawable.ic_logout))
                            }
                        }
                    }
                },
                onEnd = { onSheet(CampSheet.End) },
                onDismiss = close,
            )
        }
        CampSheet.Queue -> {
            settings ?: return
            CampQueue(onClose = close)
        }
        CampSheet.Next -> {
            val title = view.state?.let { state -> state.rebased(camp.serverNow() ?: state.serverMs).song?.title }.orEmpty()
            MemberNextSheet(
                host,
                title,
                onAsk = {
                    close()
                    scope.launch {
                        if (camp.askSkip()) toasts.show(Toast(resources.getString(R.string.camp_asked_skip, host), R.drawable.ic_skip_next_fill))
                    }
                },
                onOwn = {
                    close()
                    lifecycle.launch {
                        // Nothing to step out of once the Camp ended meanwhile (or before the join): the song plays on.
                        if (camp.stepOut(StepOut.OWN)) {
                            connection.ownCopy()
                            connection.next()
                            toasts.show(Toast(resources.getString(R.string.camp_stepped_out), R.drawable.ic_headphones))
                        }
                    }
                },
                onDismiss = close,
            )
        }
        CampSheet.Leave -> LeaveCampSheet(
            onLeave = { bye ->
                close()
                lifecycle.launch {
                    camp.leave(bye = bye)
                    toasts.show(Toast(resources.getString(R.string.camp_left), R.drawable.ic_logout))
                }
            },
            onDismiss = close,
        )
        CampSheet.End -> EndCampSheet(
            campHeirs(view, huddle),
            onEnd = { closing ->
                close()
                lifecycle.launch {
                    camp.end(closing)
                    toasts.show(Toast(resources.getString(R.string.camp_ended), R.drawable.ic_local_fire_department))
                }
            },
            onPass = { friend, bye ->
                close()
                lifecycle.launch {
                    // One who left a moment ago is handed nothing: the Camp stays yours, and the toast says so, with the info icon (fx17).
                    if (camp.leave(friend.id, bye)) {
                        toasts.show(Toast(resources.getString(R.string.camp_handed, friend.shownName), R.drawable.ic_logout))
                    } else {
                        toasts.show(Toast(resources.getString(R.string.camp_not_handed, friend.shownName), R.drawable.ic_info))
                    }
                }
            },
            onDismiss = close,
        )
        CampSheet.Members -> {
            val now by rememberNow()
            val playing = view.state?.let { state -> campPlace(state, camp.serverNow() ?: now)?.hash }
            val faces = campFaces(view, huddle)
            // A member's HERE tells the host a gap later: their own row shows the tap at once.
            var drinking by remember { mutableStateOf(faces.any { it.you && it.drink }) }
            CampMembersSheet(
                faces.map { if (it.you) it.copy(drink = drinking) else it },
                getting = campMissing(view, playing, camp.files),
                onControl = if (view.phase == CampPhase.HOSTING) { face, on -> scope.launch { camp.letControl(face.key, on) } } else null,
                onInvite = if (view.phase == CampPhase.HOSTING || campBrings(view, huddle)) { { onSheet(CampSheet.Invite) } } else null,
                onDrink = if (view.phase != CampPhase.HOSTING && campSocial(view, huddle)) { on -> scope.launch { if (camp.drink(on)) drinking = on } } else null,
                // Camp.addFriend runs on the Camp's own scope: the request is kept and sent even if this screen goes.
                onAddFriend = { face -> if (face.meet == MeetState.ACCEPT) onSheet(CampSheet.Request(face.key, face.name)) else lifecycle.launch { camp.addFriend(face.key) } },
                onDismiss = close,
            )
        }
        CampSheet.Invite -> {
            val (able, invited) = campInvitable(view, huddle)
            // A member asks the host (F1), told only that the host heard it.
            if (view.phase != CampPhase.HOSTING) {
                InviteCampSheet(
                    able,
                    invited,
                    campBringRoom(view),
                    title = stringResource(R.string.camp_ask_invite_title, host),
                    text = stringResource(R.string.camp_ask_invite_text, host),
                    everyone = stringResource(R.string.camp_ask_invite_everyone),
                    full = if (view.state?.members.orEmpty().size >= Messages.CAMP_MEMBERS_MAX) stringResource(R.string.camp_ask_invite_full) else stringResource(R.string.camp_ask_invite_used, Messages.CAMP_BRINGS_MAX),
                    group = stringResource(R.string.camp_ask_invite_group),
                    button = stringResource(R.string.camp_ask_invite_button),
                    onDismiss = close,
                ) { ids ->
                    close()
                    lifecycle.launch { camp.bring(ids) }
                }
                return
            }
            InviteCampSheet(able, invited, Messages.CAMP_MEMBERS_MAX - view.state?.members.orEmpty().size, onDismiss = close) { ids ->
                close()
                lifecycle.launch {
                    val sent = ids.count { camp.invite(it) }
                    if (sent > 0) {
                        toasts.show(Toast(resources.getQuantityString(R.plurals.camp_invited_count, sent, sent), R.drawable.ic_local_fire_department))
                    } else {
                        toasts.show(Toast(resources.getString(R.string.camp_not_invited), R.drawable.ic_error, Tone.ERROR))
                    }
                }
            }
        }
        is CampSheet.Request -> CampRequestSheet(sheet.self, sheet.name, onClose = close)
    }
}

/**
 * The Camp queue's songs on this phone, as [CampQueue] lists them, for its page's Add all and Save as playlist: a host's
 * every song to come from the one playing, a member's the timeline's, the song playing first. Songs not on this phone are
 * left out. Matched again as the Camp or the song playing changes, not on every tick of the clock.
 */
@Composable
internal fun rememberCampSongs(): List<SongRef> {
    val camp = rememberCamp()
    val view = rememberCampView()
    val matcher = rememberCardMatcher()
    val now = rememberNow().value
    val line by camp.lines.collectAsStateWithLifecycle()
    val at = camp.serverNow() ?: now
    return remember(view, line, matcher, view.state?.rebased(at)?.song) {
        campSongs(view, at, { camp.queue(line, at).map { it.second } }) { (matcher?.match(it) as? Match.Found)?.song?.ref }
    }
}

/**
 * [rememberCampSongs] at [at]: a host on its Timeline, its Camp queue's songs ([hostRefs], each null or blank when not on
 * this phone); anyone else, [view]'s timeline, the song playing first, each its verified copy here or as [match] finds it.
 * Songs not here are left out, and each song is there once.
 */
internal fun campSongs(view: CampView, at: Long, hostRefs: () -> List<SongRef?>, match: (CardSong) -> SongRef?): List<SongRef> {
    if (view.phase == CampPhase.HOSTING && !view.ownQueue) return hostRefs().mapNotNull { ref -> ref?.takeIf { it.path.isNotEmpty() } }.distinctBy { it.path }
    val state = view.state?.rebased(at) ?: return emptyList()
    // A song's verified copy here first (the one the player plays, [CampView.copies]), else as its tags find it.
    val songs = listOfNotNull(state.song?.let { it to state.hash }) + state.next.map { it.song to it.hash }
    return songs.mapNotNull { (song, hash) -> hash?.let(view.copies::get) ?: match(song) }.distinctBy { it.path }
}

/**
 * The Camp queue ([CampQueueSheet]) in its sheet, or where the host's copy of it would show ([window] false: the Queue
 * sheet, the copy's page; u3 fix 2), so the host sees and edits the Camp's own queue there; the page says its messages in
 * its own slot ([toasts] false). [onClose] goes as Add a song opens the Library.
 */
@Composable
internal fun CampQueue(onClose: () -> Unit, window: Boolean = true, toasts: Boolean = true) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val camp = rememberCamp()
    val view = rememberCampView()
    val connection = remember(context) { PlayerGraph.connection(context) }
    val ui by connection.ui.collectAsStateWithLifecycle()
    val huddle = rememberHuddleState() ?: HuddleState()
    val nav = LocalNavigator.current
    val host = view.hostName.orEmpty()
    val matcher = rememberCardMatcher()
    // Read at every draw, not only with no clock, so the rows follow the clock between sends.
    val now = rememberNow().value
    val line by camp.lines.collectAsStateWithLifecycle()
    val incoming by remember(context) { HuddleGraph.files(context).incoming }.collectAsStateWithLifecycle()
    val streaming by remember(context) { HuddleGraph.files(context).streaming }.collectAsStateWithLifecycle()
    val taps = LocalDoubleTaps.current
    // A heart's Save on the song playing's temporary copy (fx14): asked first, as the Camp row's heart does.
    var saving by remember { mutableStateOf(false) }
    // A host's Camp queue (tl3): every song to come from the one its Timeline names (a move's song through its wait),
    // each row with its handle, a tap that plays it now and Take out, in the order a drag shows; its rows by entry id.
    // A member's: the Camp's timeline now, the song playing first.
    fun hostQueue(of: List<Pair<Timeline.Entry, SongRef?>>) = Queue(view.campId.orEmpty(), QueueSource(SourceKind.CAMP, view.campId.orEmpty(), view.hostName.orEmpty()), of.map { (entry, ref) -> QueueItem(entry.id, ref ?: SongRef("")) })
    val songs = camp.queue(line, camp.serverNow() ?: now)
    // The song playing by the live line, not a drag's first row: a drag shows the rows it started with.
    val playing = songs.firstOrNull()?.first?.id
    val queue = hostQueue(songs).takeIf { view.phase == CampPhase.HOSTING && !view.ownQueue }
    val list = rememberLazyListState()
    val reorder = remember(list) { Reorder(list::keepPlace, { list.layoutInfo }) }
    SettleReorder(queue?.items, reorder)
    EdgeScroll(list, reorder.finger, { reorder.held.takeIf { reorder.holding } }, { reorder.offset }) { dy, row, _ -> queue?.let { reorder.drag(it, dy, row) } }
    val timeline = view.state?.takeIf { queue == null }?.let { state -> state.rebased(camp.serverNow() ?: now) }?.let { state -> listOfNotNull(state.song?.let { CampSong(it, state.hash.orEmpty(), state.by, state.favourite, dedication = state.dedication) }) + state.next }.orEmpty()
    val entries = songs.associateBy { it.first.id }
    val rows = if (queue != null) {
        // The song playing first, even under a song a drag put above it before it came to play.
        reorder.shown(queue).sortedByDescending { it.uid == playing }.mapNotNull { item -> entries[item.uid]?.let { (entry, ref) -> campQueueRow(CampSong(entry.card, entry.hash.orEmpty(), entry.by, entry.favourite, dedication = entry.dedication), view, huddle, now = item.uid == playing, ref?.let { ui?.library?.song(it.path) }, item) } }
    } else {
        timeline.mapIndexed { at, next ->
            val local = (matcher?.match(next.song) as? Match.Found)?.song
            val file = ui?.item?.song?.takeIf { at == 0 && it.path.startsWith("${SongFiles.SCHEME}://") }
            // Why one not here has no heart yet (4.5, design 3.6): the song playing as the Camp row's heart says, one to come
            // once downloaded while the host sends songs.
            val wait = when {
                local != null -> null
                file != null -> campWaitWords(file, incoming, streaming, view)
                view.phase != CampPhase.HOSTING && view.state?.autoSend == true -> R.string.camp_wait_download
                else -> null
            }
            campQueueRow(next, view, huddle, now = at == 0, local, wait = wait)
        }
    }
    // A song moved [from] to [to] of the host's Camp queue [of]: before the song it lands above, last at the end.
    fun move(of: Queue, from: Int, to: Int) {
        lifecycle.launch { camp.move(of.items[from].uid, of.items.getOrNull(if (to < from) to else to + 1)?.uid) }
    }
    // Who controls it beside the host, unless everyone does: the members it lets ("you" on their own phone, cm1).
    val also = campFaces(view, huddle).filter { it.controls }.map { if (it.you) stringResource(R.string.camp_you_in_list) else it.name }
    CampQueueSheet(
        rows = rows,
        text = when {
            view.state?.control == CampControl.EVERYONE -> stringResource(R.string.camp_queue_all)
            also.isNotEmpty() -> stringResource(R.string.camp_queue_with, ListFormatter.getInstance().format(listOf(if (view.phase == CampPhase.HOSTING) stringResource(R.string.camp_you) else host) + also))
            view.phase == CampPhase.HOSTING -> stringResource(R.string.camp_queue_you)
            else -> stringResource(R.string.camp_queue_host, host)
        },
        end = stringResource(R.string.camp_ran_out_text).takeIf { camp.ranOutAt(line, camp.serverNow() ?: now) },
        onAdd = if (view.phase == CampPhase.HOSTING || CampPick.ADD in campPicks(view, huddle.self)) {
            {
                onClose()
                nav.select(DockTab.LIBRARY)
            }
        } else {
            null
        },
        onPlay = when {
            queue != null -> { at: Int -> rows[at].item?.let { item -> lifecycle.launch { camp.pick(item.uid) } } }
            // A tap on the timeline's song (pk1): how many of it come after it, as the same song may come twice.
            campQueueTaps(view, huddle) -> { at: Int -> timeline[at].let { song -> lifecycle.launch { camp.pick(song.hash, timeline.drop(at + 1).count { it.hash == song.hash }) } } }
            else -> null
        },
        onOut = queue?.let { { item -> lifecycle.launch { camp.remove(item.uid, now = item.uid == playing) } } },
        // TalkBack's Move up and Move down, in the Camp queue as it is now, under its first song.
        onMove = queue?.let { { item, by -> hostQueue(camp.queue()).let { of -> of.items.indexOfFirst { it.uid == item.uid }.takeIf { it > 0 }?.let { from -> move(of, from, (from + by).coerceIn(1, of.items.lastIndex)) } } } },
        reorder = reorder.takeIf { queue != null },
        handle = { item, title, row ->
            queue?.let { QueueHandle(it, item.uid, title, reorder, connection, MaterialTheme.colorScheme.onSurfaceVariant, { of -> 1..of.items.lastIndex }, now = { hostQueue(camp.queue()) }, move = ::move, row = row) }
        },
        onDismiss = onClose,
        window = window,
        toasts = toasts,
        onSaveAsk = { saving = true },
        list = list,
    )
    if (saving) ui?.let { CampSaveAsk(it.item.song, onDismiss = { saving = false }) { saved -> taps?.favourite(FavouriteTarget.Song(saved)) } }
}

/**
 * Invite a friend while the Camp runs (cj1, the host's, from Who's in the Camp): the friends whose KJB can join and who are
 * not in it ([campInvitable]), ticked up to the [room] left, and apart the [invited] ones, greyed as Invited. Each one
 * invited gets a notification and joins without asking, in any way in. A member's asks its host (F1) in its own words
 * ([title] to [button]), the friends asked for apart.
 */
@Composable
internal fun InviteCampSheet(
    able: List<Friend>,
    invited: List<Friend>,
    room: Int,
    title: String = stringResource(R.string.camp_invite_friend),
    text: String = stringResource(R.string.camp_invite_more_text),
    everyone: String = stringResource(R.string.camp_invite_everyone),
    full: String = stringResource(R.string.camp_invite_full),
    group: String = stringResource(R.string.camp_invited),
    button: String = stringResource(R.string.camp_invite),
    onDismiss: () -> Unit,
    onInvite: (List<String>) -> Unit,
) {
    var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
    val colors = MaterialTheme.colorScheme
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 12.dp,
        footer = {
            LyrifyButton(button, onClick = { onInvite(picked) }, modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_send, enabled = picked.isNotEmpty())
        },
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(
            when {
                room <= 0 -> full
                able.isEmpty() -> everyone
                else -> text
            },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        CampFriendPicker(able, invited, group, picked, room) { picked = it }
    }
}

/**
 * Start a Camp (flow 1): the song it starts with ([song]; none, and it asks for one first), Who can join (cm1: Invite
 * only, Ask to join, Free to join), for Invite only every friend whose KJB can join ticked (up to 9, "4 of 10 people";
 * from a friend's "⋯", that [friend] alone, fx16) and the others greyed with "Needs KJB 4.4" (an open Camp picks no one:
 * every friend whose KJB can join sees it), Who controls, while only the host does, Friends can add songs, Send songs friends
 * don't have and, while it sends them, Friends can keep the songs (fx14), from the host's last choices ([defaults]); Start a Camp hands them on.
 */
@Composable
internal fun StartCampSheet(able: List<Friend>, unable: List<Friend>, song: String?, defaults: CampSettings, friend: String?, onDismiss: () -> Unit, onStart: (Set<String>, CampSettings) -> Unit) {
    var picked by rememberSaveable { mutableStateOf(campInvited(able, friend).toList()) }
    var control by rememberSaveable { mutableStateOf(defaults.control) }
    var add by rememberSaveable { mutableStateOf(defaults.membersAdd) }
    var send by rememberSaveable { mutableStateOf(defaults.autoSend) }
    var keep by rememberSaveable { mutableStateOf(defaults.membersKeep) }
    var join by rememberSaveable { mutableStateOf(defaults.join) }
    var invite by rememberSaveable { mutableStateOf(defaults.membersInvite) }
    val colors = MaterialTheme.colorScheme
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 12.dp,
        footer = {
            LyrifyButton(
                stringResource(R.string.camp_start),
                onClick = { onStart(if (join == CampJoin.INVITE) picked.toSet() else emptySet(), CampSettings(control, add, send, keep, join = join, membersInvite = invite)) },
                modifier = Modifier.fillMaxWidth(),
                icon = R.drawable.ic_local_fire_department,
                enabled = (if (join == CampJoin.INVITE) picked else able).isNotEmpty() && song != null,
            )
        },
    ) {
        Text(stringResource(R.string.camp_start), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(song?.let { stringResource(R.string.camp_start_text, it) } ?: stringResource(R.string.camp_start_nothing), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        CampJoinChoice(join) { join = it }
        if (able.isEmpty()) Text(stringResource(R.string.camp_invite_none), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        if (join == CampJoin.INVITE) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.semantics(mergeDescendants = true) { heading() }) {
                Text(stringResource(R.string.camp_invite), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.camp_invite_count, picked.size + 1), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = colors.onSurfaceVariant)
            }
            // Up to 9 friends: a tenth stays unticked.
            CampFriendPicker(able, unable, stringResource(R.string.camp_invite_newer), picked, Messages.CAMP_MEMBERS_MAX) { picked = it }
            Text(stringResource(R.string.camp_invite_text), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            SheetSwitch(R.drawable.ic_group, stringResource(R.string.camp_members_invite), stringResource(R.string.camp_members_invite_text), invite) { invite = it }
        }
        Text(stringResource(R.string.camp_who_controls), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        LyrifySegmented(listOf(stringResource(R.string.camp_only_me), stringResource(R.string.camp_everyone)), selected = control.ordinal, onSelect = { control = CampControl.entries[it] })
        Text(stringResource(if (control == CampControl.HOST) R.string.camp_only_me_text else R.string.camp_everyone_text), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (control == CampControl.HOST) SheetSwitch(R.drawable.ic_playlist_add, stringResource(R.string.camp_members_add), stringResource(R.string.camp_members_add_text), add) { add = it }
        SheetSwitch(R.drawable.ic_send, stringResource(R.string.camp_auto_send), stringResource(R.string.camp_auto_send_text), send) { send = it }
        if (send) SheetSwitch(R.drawable.ic_library_music, stringResource(R.string.camp_members_keep), stringResource(R.string.camp_members_keep_text), keep) { keep = it }
    }
}

/** Who can join a Camp (cm1): Invite only, Ask to join or Free to join, [join] picked, and what it means under it. */
@Composable
private fun CampJoinChoice(join: CampJoin, onJoin: (CampJoin) -> Unit) {
    Text(stringResource(R.string.camp_join_who), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    LyrifySegmented(listOf(stringResource(R.string.camp_join_invite), stringResource(R.string.camp_join_ask), stringResource(R.string.camp_join_free)), selected = join.ordinal, onSelect = { onJoin(CampJoin.entries[it]) })
    Text(
        stringResource(
            when (join) {
                CampJoin.INVITE -> R.string.camp_join_invite_text
                CampJoin.ASK -> R.string.camp_join_ask_text
                CampJoin.FREE -> R.string.camp_join_free_text
            },
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The friends a Camp can invite, as tiles ([CampInviteTile]): the [able] ones to tick, at most [max] of them ([picked]), a
 * friend more staying unticked; then the [others], greyed with their [line] ("Needs KJB 4.2", "Invited"), nothing to tick.
 */
@Composable
private fun CampFriendPicker(able: List<Friend>, others: List<Friend>, line: String, picked: List<String>, max: Int, onPicked: (List<String>) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        able.forEach { friend ->
            val on = friend.id in picked
            CampInviteTile(friend, on, line = null, Modifier.toggleable(on, role = Role.Checkbox) { want ->
                if (!want) onPicked(picked - friend.id) else if (picked.size < max) onPicked(picked + friend.id)
            })
        }
        others.forEach { friend -> CampInviteTile(friend, on = false, line = line, Modifier.alpha(0.6f)) }
    }
}

/** A friend to invite: their face with a check while ticked, their whole name under it, and a [line] ("Needs KJB 4.2"). */
@Composable
private fun CampInviteTile(friend: Friend, on: Boolean, line: String?, modifier: Modifier) {
    val brand = LocalBrandColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier.width(76.dp).clip(RoundedCornerShape(18.dp)).heightIn(min = 48.dp).padding(vertical = 4.dp)) {
        Box {
            FriendFace(friend.shownName, friendColor(friend.id), 52.dp, ring = if (on) FaceRing.LIVE else FaceRing.NONE, gap = LocalChromeColors.current.sheet, id = friend.id)
            if (on) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.align(Alignment.BottomEnd).offset(2.dp, 2.dp).size(20.dp).background(brand.highlight, CircleShape)) {
                    Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = brand.onHighlight, modifier = Modifier.size(14.dp))
                }
            }
        }
        Text(friend.shownName, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        line?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
    }
}

/**
 * Camp settings (flow 3): "My speaker is late" (0 to 500 ms in 10 ms steps, this phone's output's own, [lateMs]), Clean words
 * under "Just you" ([cleanWords], [onCleanWords]; 4.5, design 3.3), and for the host Who controls and the switches
 * ([rules], changed while the Camp runs; Friends can add songs while only the host controls, Friends can keep the songs
 * while it sends them, fx14), then Leave and End the
 * Camp; for a member, while the host sends songs, whether it [keep]s them ([onKeep], from the next song), or that the host
 * ([hostName]) keeps them temporary, then Leave the Camp.
 */
@Composable
internal fun CampSettingsSheet(
    hosting: Boolean,
    who: String,
    rules: CampSettings,
    lateMs: Int,
    keep: Boolean,
    hostName: String,
    cleanWords: Boolean,
    onRules: (CampSettings) -> Unit,
    onKeep: (Boolean) -> Unit,
    onLate: (Int) -> Unit,
    onCleanWords: (Boolean) -> Unit,
    onLeave: () -> Unit,
    onEnd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var sliding by remember { mutableStateOf<Int?>(null) }
    val late = sliding ?: lateMs
    LyrifySheet(onDismiss = onDismiss, spacing = 12.dp) {
        Text(stringResource(R.string.camp_settings), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        // Who can change songs, as the header says (fx5, item 11).
        Text(who, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
        Text(stringResource(if (hosting) R.string.camp_settings_host else R.string.camp_settings_member), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        val title = stringResource(R.string.camp_late)
        val value = stringResource(R.string.camp_late_ms, late)
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.clearAndSetSemantics {}) {
                Icon(painterResource(R.drawable.ic_bluetooth), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(value, style = MaterialTheme.typography.bodyLarge.tabular().copy(fontWeight = FontWeight.SemiBold))
            }
            Slider(
                value = late.toFloat(),
                onValueChange = { sliding = (it / LATE_STEP).roundToInt() * LATE_STEP },
                onValueChangeFinished = {
                    sliding?.let(onLate)
                    sliding = null
                },
                valueRange = CampSettings.LATE_MS.first.toFloat()..CampSettings.LATE_MS.last.toFloat(),
                steps = (CampSettings.LATE_MS.last - CampSettings.LATE_MS.first) / LATE_STEP - 1,
                colors = sliderColors(),
                modifier = Modifier.semantics {
                    contentDescription = title
                    stateDescription = value
                },
            )
            Text(stringResource(R.string.camp_late_text), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        Text(stringResource(R.string.camp_just_you), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        SheetSwitch(R.drawable.ic_voice_over_off, stringResource(R.string.camp_clean_words), stringResource(R.string.camp_clean_words_text), cleanWords, onCleanWords)
        if (hosting) {
            CampJoinChoice(rules.join) { onRules(rules.copy(join = it)) }
            if (rules.join == CampJoin.INVITE) SheetSwitch(R.drawable.ic_group, stringResource(R.string.camp_members_invite), stringResource(R.string.camp_members_invite_text), rules.membersInvite) { onRules(rules.copy(membersInvite = it)) }
            Text(stringResource(R.string.camp_who_controls), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            LyrifySegmented(listOf(stringResource(R.string.camp_only_me), stringResource(R.string.camp_everyone)), selected = rules.control.ordinal, onSelect = { onRules(rules.copy(control = CampControl.entries[it])) })
            Text(stringResource(if (rules.control == CampControl.HOST) R.string.camp_only_me_text else R.string.camp_everyone_text), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (rules.control == CampControl.HOST) SheetSwitch(R.drawable.ic_playlist_add, stringResource(R.string.camp_members_add), stringResource(R.string.camp_members_add_text), rules.membersAdd) { onRules(rules.copy(membersAdd = it)) }
            SheetSwitch(R.drawable.ic_send, stringResource(R.string.camp_auto_send), stringResource(R.string.camp_auto_send_text), rules.autoSend) { onRules(rules.copy(autoSend = it)) }
            if (rules.autoSend) SheetSwitch(R.drawable.ic_library_music, stringResource(R.string.camp_members_keep), stringResource(R.string.camp_members_keep_text), rules.membersKeep) { onRules(rules.copy(membersKeep = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                LyrifyButton(stringResource(R.string.camp_leave), onClick = onLeave, modifier = Modifier.weight(1f), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_logout)
                LyrifyButton(stringResource(R.string.camp_end_camp), onClick = onEnd, modifier = Modifier.weight(1f), kind = ButtonKind.DESTRUCTIVE, icon = R.drawable.ic_stop_circle)
            }
        } else {
            // What happens to the host's songs on this phone (fx14), as asked when it joined.
            if (rules.autoSend && rules.membersKeep) {
                SheetSwitch(R.drawable.ic_library_music, stringResource(R.string.camp_keep_songs), stringResource(R.string.camp_keep_songs_text), keep, onKeep)
            } else if (rules.autoSend) {
                Text(stringResource(R.string.camp_keep_host_off, hostName), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            LyrifyButton(stringResource(R.string.camp_leave_camp), onClick = onLeave, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_logout)
        }
    }
}

/**
 * A row of the Camp queue: its [song], who added it ([by] by name, or [you]; neither when this phone does not know), one of
 * their [favourite]s, playing [now], this library's copy ([local], for its cover and its heart), and on the host's own
 * queue its [item] there. With no [local], why its heart waits ([wait]; none: not on this phone). Who it is dedicated [to]
 * (4.5, design 3.2; none when not known).
 */
data class CampQueueRow(val song: CardSong, val by: String?, val now: Boolean, val local: Song?, val item: QueueItem? = null, val you: Boolean = false, val favourite: Boolean = false, @StringRes val wait: Int? = null, val to: CampFace? = null)

/**
 * [song]'s row in [view]'s Camp queue on this phone ([huddle]): who added it ([CampSong.by]) is you, a friend by the name
 * you call them, else a member by the host's name for them, as the Camp's faces ([campFaces]); none when not known (a KJB
 * 4.2 host's state, or one who left and is not your friend), and then no heart either. Who it is dedicated to as the
 * Camp's faces name them ([campReactor]; 4.5).
 */
fun campQueueRow(song: CampSong, view: CampView, huddle: HuddleState, now: Boolean, local: Song?, item: QueueItem? = null, @StringRes wait: Int? = null): CampQueueRow {
    val you = song.by != null && song.by == huddle.self
    val by = song.by?.takeUnless { you }?.let { self -> huddle.friends.singleOrNull { it.self == self }?.shownName ?: view.state?.members?.firstOrNull { it.self == self }?.name }
    return CampQueueRow(song.song, by, now, local, item, you, favourite = song.favourite && (you || by != null), wait = wait, to = song.dedication?.let { campReactor(view, huddle, it.to) })
}

/**
 * The Camp queue (flow 8): shared by everyone ([text] says who controls it), the song playing first with the bars, each
 * with who added it after its artist, on one line, and a heart when it is one of their favourites (v4.3), then who it is
 * for (4.5). On the host's
 * Camp queue each row is a queue's row (v4.3): the next songs start with their [handle], which moves a song through
 * [reorder] under the song playing (TalkBack's Move up and Move down, [onMove]), a tap plays it now ([onPlay], by its row)
 * and the X takes it out ([onOut]), the song playing's too (tl3), each on its own song whatever order a drag shows; the
 * title one line too. A next song's tap plays it now on the Camp's timeline too, for a member who controls (pk1). Add a
 * song while this phone may add ([onAdd]), and [end] under the last song (a host's Camp that ran out, tl3), which then shows
 * ended: no gold, no bars. A lazy list: a host's Camp queue lists every song to come (tl3). With no [window], it shows in
 * place ([LyrifySheet]), with no [toasts] its messages in the page's slot. Each row ends with this phone's heart (4.5,
 * design 3.6): on a song here it saves it to Favourites, on one not here it is greyed and a tap says why
 * ([CampQueueRow.wait]), or on the song playing's temporary copy asks to save it first ([onSaveAsk]).
 */
@Composable
internal fun CampQueueSheet(
    rows: List<CampQueueRow>,
    text: String,
    end: String? = null,
    onAdd: (() -> Unit)?,
    onPlay: ((Int) -> Unit)?,
    onOut: ((QueueItem) -> Unit)?,
    onMove: ((QueueItem, Int) -> Unit)?,
    reorder: Reorder?,
    handle: @Composable (item: QueueItem, title: String, row: () -> Float) -> Unit,
    onDismiss: () -> Unit,
    window: Boolean = true,
    toasts: Boolean = true,
    onSaveAsk: () -> Unit = {},
    list: LazyListState = rememberLazyListState(),
) {
    val colors = MaterialTheme.colorScheme
    val resources = LocalResources.current
    val reduced = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 4.dp,
        padding = 12.dp,
        list = list,
        window = window,
        toasts = toasts,
        footer = if (onAdd != null) {
            { LyrifyButton(stringResource(R.string.camp_add_song), onClick = onAdd, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_playlist_add) }
        } else {
            null
        },
    ) {
        LazyColumn(Modifier.weight(1f, fill = false), state = list, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { Text(stringResource(R.string.camp_queue_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() }) }
            item { Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) }
            // Keyed by the song in the host's queue, so a held row keeps its handle's drag as it passes others.
            itemsIndexed(rows, key = { at, row -> row.item?.uid ?: at }) { at, row ->
                // "added by Wren · For Auk" (4.5, design 3.2).
                val added = listOfNotNull(
                    if (row.you) stringResource(R.string.camp_added_by_you) else row.by?.let { stringResource(R.string.camp_added_by, it) },
                    row.to?.let { stringResource(R.string.camp_queue_for, if (it.you) stringResource(R.string.camp_you_in_list) else it.name) },
                ).joinToString(" · ").ifEmpty { null }
                val item = row.item
                val held = item != null && reorder?.held == item.uid
                val lift = animateFloatAsState(if (held) 1f else 0f, motion(Motion.press, reduced), label = "camp lift")
                var rowPx by remember { mutableFloatStateOf(0f) }
                val lines = if (item != null) 1 else Int.MAX_VALUE
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { rowPx = it.height.toFloat() }
                        .zIndex(if (held) 1f else 0f)
                        .graphicsLayer {
                            if (held) translationY = reorder.offset
                            val up = lift.value
                            scaleX = 1f + LIFT_SCALE * up
                            scaleY = 1f + LIFT_SCALE * up
                            shadowElevation = LIFT.toPx() * up
                            shape = RoundedCornerShape(16.dp)
                        }
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (row.now && end == null) lerp(colors.surfaceContainerHigh, HuddleGold, 0.14f) else LocalChromeColors.current.sheet)
                        .semantics {
                            if (item != null && !row.now && onMove != null) {
                                customActions = listOfNotNull(
                                    CustomAccessibilityAction(resources.getString(R.string.queue_move_up)) { onMove(item, -1); true }.takeIf { at > 1 },
                                    CustomAccessibilityAction(resources.getString(R.string.queue_move_down)) { onMove(item, 1); true }.takeIf { at < rows.lastIndex },
                                )
                            }
                        }
                        .heightIn(min = 60.dp)
                        .padding(start = if (item != null) 0.dp else 8.dp, end = if (item != null) 0.dp else 8.dp, top = 6.dp, bottom = 6.dp),
                ) {
                    // The handle starts a next song's row, as on the queue's rows; the song playing keeps its place. A held song that
                    // comes to play keeps its handle till let go, so the finger's drag goes on (and moves nothing).
                    if (item != null && reorder != null) {
                        // A place is the row and the gap after it, so a long drag keeps the row under the finger.
                        if (row.now && !held) Spacer(Modifier.size(48.dp)) else handle(item, row.song.title) { rowPx + list.layoutInfo.mainAxisItemSpacing }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .then(
                                if (!row.now && onPlay != null) {
                                    Modifier.clickable(onClickLabel = resources.getString(R.string.camp_play_row, row.song.title), role = Role.Button) { onPlay(at) }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(start = if (item != null && reorder != null) 8.dp else 0.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.clearAndSetSemantics {}) {
                            FriendArt(row.local, friendColor(row.song.title), 44.dp, RoundedCornerShape(10.dp))
                            if (row.now && end == null) Equaliser(BrandLilac, Modifier.size(16.dp, 14.dp))
                        }
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                            Text(row.song.title, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface, maxLines = lines, overflow = TextOverflow.Ellipsis)
                            // One line whatever the title: a long artist is cut first, so who added it and their heart stay in sight.
                            if (row.song.artist != null || added != null) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    row.song.artist?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)) }
                                    if (added != null) {
                                        // As wide as its words and heart, so the artist gets the rest; a name too long for the line is cut, never the heart.
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.width(IntrinsicSize.Max)) {
                                            Text(if (row.song.artist != null) "· $added" else added, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                            if (row.favourite) {
                                                Icon(
                                                    painterResource(R.drawable.ic_favorite_fill),
                                                    if (row.you) stringResource(R.string.camp_in_your_favourites) else stringResource(R.string.camp_in_favourites, row.by.orEmpty()),
                                                    tint = LocalBrandColors.current.highlight,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (row.local != null) {
                        val (favourite, heart) = rememberHeart(row.local.ref)
                        ChromeIconButton(if (favourite) R.drawable.ic_favorite_fill else R.drawable.ic_favorite, stringResource(heartLabel(favourite)), heart, glass = false, tint = if (favourite) LocalBrandColors.current.highlight else colors.onSurfaceVariant)
                    } else {
                        val wait = row.wait ?: R.string.player_not_on_phone
                        val toasts = LocalToasts.current
                        ChromeIconButton(R.drawable.ic_favorite, stringResource(wait), {
                            if (wait == R.string.camp_save_ask) onSaveAsk() else scope.launch { toasts.show(Toast(resources.getString(wait), if (wait == R.string.camp_wait_download) R.drawable.ic_download else R.drawable.ic_info)) }
                        }, glass = false, tint = colors.onSurface.copy(alpha = 0.38f))
                    }
                    if (item != null) onOut?.let { out -> ChromeIconButton(R.drawable.ic_close, resources.getString(R.string.camp_take_out, row.song.title), { out(item) }, glass = false) }
                }
            }
            end?.let { words -> item { Text(words, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) } }
        }
    }
}

/** A member's Next while only [host] controls (flow 4): Ask to skip [song], Listen on my own (the next song, stepped out), or Cancel. */
@Composable
internal fun MemberNextSheet(host: String, song: String, onAsk: () -> Unit, onOwn: () -> Unit, onDismiss: () -> Unit) {
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(stringResource(R.string.camp_controls_title, host), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
        Text(stringResource(R.string.camp_controls_text, host, song), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp))
        ActionRow(R.drawable.ic_skip_next_fill, stringResource(R.string.camp_ask_skip), supporting = stringResource(R.string.camp_ask_skip_text, host), onClick = onAsk)
        ActionRow(R.drawable.ic_headphones, stringResource(R.string.camp_own), supporting = stringResource(R.string.camp_own_text), onClick = onOwn)
        LyrifyButton(stringResource(R.string.remove_cancel), onClick = onDismiss, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.GHOST)
    }
}

/**
 * The host's End (4.5, design 3.7, the owner's mockup), from End and Camp settings' Leave and End the Camp (a host's Camp
 * always has its social side, [campSocial]): a closing line everyone sees ([Messages.CAMP_CLOSERS], That's the show
 * picked) or Just end; that it leaves a recap; End for everyone ([onEnd], with the line). Then, with friends in it
 * ([heirs], [campHeirs]), Or pass the mic and leave: who gets it (nobody picked at first), a goodbye ([Messages.CAMP_BYES],
 * Rock on picked) or Just leave, and Pass the mic to them ([onPass]).
 */
@Composable
internal fun EndCampSheet(heirs: List<Friend>, onEnd: (String?) -> Unit, onPass: (Friend, String?) -> Unit, onDismiss: () -> Unit) {
    var closing by rememberSaveable { mutableStateOf<String?>("show") }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var bye by rememberSaveable { mutableStateOf<String?>("rock") }
    val colors = MaterialTheme.colorScheme
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp) {
        Text(stringResource(R.string.camp_end_camp), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.camp_end_line), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        CampLineChips(Messages.CAMP_CLOSERS, CLOSING_WORDS, R.string.camp_closing_none, closing) { closing = it }
        Text(stringResource(R.string.camp_end_recap), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        LyrifyButton(stringResource(R.string.camp_end_all), onClick = { onEnd(closing) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.DESTRUCTIVE, icon = R.drawable.ic_stop_circle)
        if (heirs.isNotEmpty()) {
            Text(stringResource(R.string.camp_pass_or), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp).semantics { heading() })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
                heirs.forEach { friend ->
                    LyrifyChip(friend.id == picked, onClick = { picked = friend.id }, role = Role.RadioButton, leading = { FriendFace(friend.shownName, friendColor(friend.id), 28.dp, id = friend.id) }) {
                        Text(friend.shownName)
                    }
                }
            }
            Text(stringResource(R.string.camp_say_goodbye), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            CampLineChips(Messages.CAMP_BYES, BYE_WORDS, R.string.camp_bye_none, bye) { bye = it }
            val heir = heirs.firstOrNull { it.id == picked }
            LyrifyButton(
                heir?.let { stringResource(R.string.camp_pass_to, it.shownName) } ?: stringResource(R.string.camp_pass_pick),
                onClick = { heir?.let { onPass(it, bye) } },
                modifier = Modifier.fillMaxWidth(),
                kind = ButtonKind.SECONDARY,
                icon = R.drawable.ic_logout,
                enabled = heir != null,
            )
        }
    }
}

/** A member's Leave in a Camp with its social side (4.5, design 3.7): Say goodbye ([Messages.CAMP_BYES], Rock on picked) or Just leave, then Leave ([onLeave]). */
@Composable
internal fun LeaveCampSheet(onLeave: (String?) -> Unit, onDismiss: () -> Unit) {
    var bye by rememberSaveable { mutableStateOf<String?>("rock") }
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp) {
        Text(stringResource(R.string.camp_leave_camp), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.camp_say_goodbye), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        CampLineChips(Messages.CAMP_BYES, BYE_WORDS, R.string.camp_bye_none, bye) { bye = it }
        LyrifyButton(stringResource(R.string.camp_leave), onClick = { onLeave(bye) }, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_logout)
    }
}

/** One of a Camp's lines to pick: each of [codes] in its [words], or none ([none]: Just end, Just leave); [picked] is chosen. */
@Composable
private fun CampLineChips(codes: List<String>, words: List<Int>, @StringRes none: Int, picked: String?, onPick: (String?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
        codes.zip(words).forEach { (code, line) -> LyrifyChip(code == picked, onClick = { onPick(code) }, role = Role.RadioButton) { Text(stringResource(line)) } }
        LyrifyChip(picked == null, onClick = { onPick(null) }, role = Role.RadioButton) { Text(stringResource(none)) }
    }
}

/**
 * Who's in the Camp (cm1, the owner's 4.3 ask), from the header's faces: everyone in it ([faces], [campFaces]), the
 * host first, then the members as its state lists them (listening first, Q14), each with their face and, in plain
 * words, where they are: away (their own Pause or music, or not heard from for a while), getting the song (yours as
 * this phone knows it, [getting]; a member's as the host lists them), or listening, and whether they can control (cm1).
 * On the host's phone ([onControl]), while only the host controls, a member has Let them control, or Take back; and
 * below them all, Invite a friend ([onInvite], cj1). In place of where they are, one grabbing a drink or lost connection
 * (4.5); a member's own row in a Camp with its social side toggles their drink ([onDrink]), and another's offers Add
 * friend, Requested or Accept by its [CampFace.meet] ([onAddFriend], F2); one on a KJB before 4.5 needs an update for
 * hearts and phrases ([CampFace.oldSocial]). Names wrap, never cut; TalkBack reads each row
 * as one, its buttons apart.
 */
@Composable
internal fun CampMembersSheet(faces: List<CampFace>, getting: Boolean, onControl: ((CampFace, Boolean) -> Unit)? = null, onInvite: (() -> Unit)? = null, onDrink: ((Boolean) -> Unit)? = null, onAddFriend: ((CampFace) -> Unit)? = null, onDismiss: () -> Unit) {
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(stringResource(R.string.camp_members), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp).semantics { heading() })
        faces.forEach { face ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                FriendFace(face.name, if (face.you) OwnFaceColor else friendColor(face.key), 40.dp, ring = if (face.away) FaceRing.AWAY else FaceRing.LIVE, gap = LocalChromeColors.current.sheet, id = if (face.you) HuddlePhotos.OWN else face.key)
                Column(Modifier.weight(1f)) {
                    Text(face.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        listOfNotNull(
                            stringResource(R.string.camp_host).takeIf { face.host },
                            stringResource(R.string.camp_you).takeIf { face.you },
                            stringResource(
                                when {
                                    face.lost -> R.string.camp_lost
                                    face.drink -> R.string.camp_drink
                                    face.away -> R.string.camp_away
                                    face.getting || face.you && getting -> R.string.camp_getting_song
                                    else -> R.string.camp_listening
                                },
                            ),
                            stringResource(R.string.camp_member_controls).takeIf { face.controls },
                            stringResource(R.string.camp_member_old_social).takeIf { face.oldSocial },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (face.you && onDrink != null) {
                    LyrifyButton(stringResource(if (face.drink) R.string.camp_drink_back else R.string.camp_drink), onClick = { onDrink(!face.drink) }, kind = ButtonKind.SECONDARY, compact = true)
                }
                if (onControl != null && face.canControl) {
                    LyrifyButton(stringResource(if (face.controls) R.string.camp_take_control else R.string.camp_let_control), onClick = { onControl(face, !face.controls) }, kind = ButtonKind.SECONDARY, compact = true)
                }
                if (onAddFriend != null && face.meet != null) {
                    LyrifyButton(
                        stringResource(
                            when (face.meet) {
                                MeetState.ADD -> R.string.camp_add_friend
                                MeetState.REQUESTED -> R.string.camp_requested
                                MeetState.ACCEPT -> R.string.camp_request_accept
                            },
                        ),
                        onClick = { onAddFriend(face) },
                        kind = ButtonKind.SECONDARY,
                        enabled = face.meet != MeetState.REQUESTED,
                        compact = true,
                    )
                }
            }
        }
        onInvite?.let { ActionRow(R.drawable.ic_add, stringResource(R.string.camp_invite_friend), onClick = it) }
    }
}

/**
 * The host's answer to a friend's ask, while it lasts: "<name> asks to join" (cm1), Not now or Let in. [title] and [line] over [no] and [yes] ([yesIcon]); away is [onNo].
 * Under them, [extra] as a text button ([onExtra]); once the ask went ([closed]), only Close, which is [onNo] too.
 */
@Composable
internal fun AskAnswerSheet(title: String, line: String, no: String, yes: String, @DrawableRes yesIcon: Int, onNo: () -> Unit, onYes: () -> Unit, extra: String? = null, onExtra: () -> Unit = {}, closed: Boolean = false) {
    LyrifySheet(
        onDismiss = onNo,
        footer = {
            if (closed) {
                LyrifyButton(stringResource(R.string.insights_close), onClick = onNo, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    LyrifyButton(no, onClick = onNo, modifier = Modifier.weight(1f), kind = ButtonKind.SECONDARY)
                    LyrifyButton(yes, onClick = onYes, modifier = Modifier.weight(1f), icon = yesIcon)
                }
                extra?.let { LyrifyButton(it, onClick = onExtra, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.GHOST) }
            }
        },
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(line, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * A Camp member's friend request to this phone (F2, design 3.1 steps 4 to 8), from [self] as [name]: Decline (or away),
 * Accept, or Stop requests from them. Each answer puts it away first, so only its row's Accept opens it again (after
 * an Accept with no answer too). Its row read again as it shows (council r1 P3-6): with no Accept there (its sender
 * left, it ended, or a request of this phone's to them came first), it says why over Close alone.
 */
@Composable
internal fun CampRequestSheet(self: String, name: String, onClose: () -> Unit) {
    val camp = rememberCamp()
    val view = rememberCampView()
    val huddle = rememberHuddleState() ?: HuddleState()
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val member = view.state?.members?.firstOrNull { it.self == self }
    val meet = view.meets.firstOrNull { it.self == self }?.takeIf { member != null && campMeet(view, huddle, member) == MeetState.ACCEPT }
    AskAnswerSheet(
        stringResource(if (meet?.also == true) R.string.camp_also_asked else R.string.camp_wants_friends, name),
        when {
            meet != null -> stringResource(R.string.camp_wants_friends_text)
            huddle.friends.any { it.self == self } -> stringResource(R.string.huddle_joined, name)
            member == null && (view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT) -> stringResource(R.string.camp_request_left, name)
            else -> stringResource(R.string.camp_request_ended)
        },
        stringResource(R.string.camp_decline),
        stringResource(R.string.camp_request_accept),
        R.drawable.ic_person,
        onNo = {
            onClose()
            if (meet != null) camp.declineRequest(self)
        },
        onYes = {
            onClose()
            camp.declineRequest(self)
            lifecycle.launch { camp.acceptRequest(self) }
        },
        extra = stringResource(R.string.camp_stop_requests, name),
        onExtra = {
            onClose()
            camp.declineRequest(self)
            lifecycle.launch { camp.stopRequests(self, true) }
        },
        closed = meet == null,
    )
}

/**
 * A song tapped in a Camp (flow 6), or a selection's songs played (ma1): Add to the Camp, Play it now in the Camp (the
 * host on its own queue) or Play just for me ([picks], [campPicks]), with why a member cannot add when only [host] lets
 * them, or why these songs cannot go at once ([limit], [campAddLimit]); or Cancel. A member who may not add suggests it
 * to [host] instead ([CampPick.SUGGEST], 4.5, design 2.4). With someone to [dedicate] it to (one song added while the Camp
 * has its social side, [campDedicatees]), Dedicate to... first: nobody picked, a tap picks one or lets them go; then the
 * one-line note, which waits for a friend and is cut whole ([campNoteCut]); Add carries them (4.5, design 2.3 and 3.2).
 */
@Composable
internal fun CampPickSheet(title: String, line: String?, picks: List<CampPick>, host: String, limit: String? = null, dedicate: Map<String, CampFace> = emptyMap(), onPick: (CampPick, CampDedication?) -> Unit, onDismiss: () -> Unit) {
    var to by rememberSaveable { mutableStateOf<String?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
        line?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) }
        if (CampPick.ADD in picks && dedicate.isNotEmpty()) {
            Text(stringResource(R.string.camp_dedicate_to), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 8.dp).selectableGroup()) {
                dedicate.forEach { (self, face) ->
                    LyrifyChip(self == to, onClick = { to = self.takeUnless { it == to } }, role = Role.RadioButton, leading = { FriendFace(face.name, friendColor(face.key), 28.dp, id = face.key) }) {
                        Text(face.name)
                    }
                }
            }
            LyrifyField(
                if (to != null) note else "",
                { note = campNoteCut(it) },
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp),
                placeholder = stringResource(if (to != null) R.string.camp_dedicate_note else R.string.camp_dedicate_first),
                trailing = if (to != null) {
                    { Text(stringResource(R.string.sweep_count, note.length, Messages.CAMP_NOTE_MAX), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(end = 14.dp)) }
                } else {
                    null
                },
                enabled = to != null,
            )
            Text(stringResource(R.string.camp_dedicate_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp))
        }
        picks.forEach { pick ->
            when (pick) {
                CampPick.ADD -> ActionRow(R.drawable.ic_playlist_add, stringResource(R.string.camp_add), supporting = stringResource(R.string.camp_add_text)) {
                    onPick(pick, to?.let { CampDedication(it, note.trim().takeIf(String::isNotEmpty)) })
                }
                CampPick.NOW -> ActionRow(R.drawable.ic_local_fire_department, stringResource(R.string.camp_play_now), supporting = stringResource(R.string.camp_play_now_text)) { onPick(pick, null) }
                CampPick.JUST_ME -> ActionRow(R.drawable.ic_headphones, stringResource(R.string.camp_just_me), supporting = stringResource(R.string.camp_just_me_text)) { onPick(pick, null) }
                CampPick.SUGGEST -> ActionRow(R.drawable.ic_playlist_add, stringResource(R.string.camp_suggest), supporting = stringResource(R.string.camp_suggest_text, host)) { onPick(pick, null) }
            }
        }
        if (CampPick.ADD !in picks) Text(limit ?: stringResource(R.string.camp_no_adding, host), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
        LyrifyButton(stringResource(R.string.remove_cancel), onClick = onDismiss, modifier = Modifier.fillMaxWidth(), kind = ButtonKind.GHOST)
    }
}

/**
 * A dedication's [note] as its field takes it (4.5, design 2.3): at most [Messages.CAMP_NOTE_MAX] characters, cut where
 * a grapheme ends ([BreakIterator]), so an emoji of several (a ZWJ family, a flag) is never split.
 */
fun campNoteCut(note: String): String {
    if (note.length <= Messages.CAMP_NOTE_MAX) return note
    val graphemes = BreakIterator.getCharacterInstance().apply { setText(note) }
    return note.substring(0, graphemes.preceding(Messages.CAMP_NOTE_MAX + 1))
}

/**
 * Another version of a Camp song (flow 7, item 105), once [host]'s copy is here: Delete mine (KJB's Move to trash) or
 * Keep both; put away (Decide later), it asks again once the Camp ends.
 */
@Composable
internal fun CampCopiesSheet(title: String, host: String, onDelete: () -> Unit, onKeep: () -> Unit, onDismiss: () -> Unit) {
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(stringResource(R.string.camp_copies_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
        Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(horizontal = 8.dp))
        Text(stringResource(R.string.camp_copies_text, host), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp))
        ActionRow(R.drawable.ic_delete, stringResource(R.string.camp_delete_mine), supporting = stringResource(R.string.camp_delete_mine_text, host), onClick = onDelete)
        ActionRow(R.drawable.ic_content_copy, stringResource(R.string.camp_keep_both), supporting = stringResource(R.string.camp_keep_both_text), onClick = onKeep)
    }
}

/**
 * The Camp's sheets from anywhere ([CampHost]): a member's "Keep this Camp's songs on your phone?", once per join
 * ([campKeepAsk], fx14, in place of fx5's one-time note: the card's Join and the notification's join at once, with no step
 * before, so it comes as the Camp is joined; its last answer is the filled button and back's, and is kept for the next
 * join), a member's friend request to this phone ([CampRequestSheet], F2), a song tapped in a Camp waiting in the player
 * ([app.lyrify.player.PlayerConnection.campPick]; one left once the Camp is gone just plays), and Delete mine or Keep
 * both, one song at a time, once the host's copy of it is here.
 */
@Composable
internal fun CampAnswerSheets(view: CampView) {
    val store = rememberSettingsStore()
    val settings by store.settings.collectAsStateWithLifecycle(initialValue = null)
    val camp = rememberCamp()
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    if (campKeepAsk(view)) {
        val last = settings?.camp?.keep ?: return
        val answer = { keep: Boolean ->
            camp.keep(keep)
            lifecycle.launch { store.update { it.copy(camp = it.camp.copy(keep = keep)) } }
        }
        ConfirmDialog(
            title = stringResource(R.string.camp_keep_ask),
            text = stringResource(R.string.camp_keep_ask_text, view.hostName.orEmpty()),
            confirm = stringResource(if (last) R.string.camp_keep_yes else R.string.camp_keep_no),
            dismiss = stringResource(if (last) R.string.camp_keep_no else R.string.camp_keep_yes),
            icon = R.drawable.ic_download,
            destructive = false,
            onConfirm = { answer(last) },
            onDismiss = { answer(last) },
            onDismissButton = { answer(!last) },
        )
        return
    }
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val connection = remember(context) { PlayerGraph.connection(context) }
    val pick by connection.campPick.collectAsStateWithLifecycle()
    val sheets = rememberSongSheets()
    // Delete mine's song, settled once Move to trash goes ahead; Decide later's (and a trash put away), asked again once
    // this phone is out of the Camp (spec 2.6).
    var trashing by remember { mutableStateOf<String?>(null) }
    var later by rememberSaveable(campPlayer(view) || campRejoin(view)) { mutableStateOf(listOf<String>()) }
    rememberLibraryUi()?.let { SongSheetsHost(sheets, it, onActed = { trashing?.let(camp::settled) }) }
    val host = view.hostName.orEmpty()
    // A friend asking to join an Ask to join Camp (cm1), the first one first; it goes once their KJB stops waiting.
    view.knocks.firstOrNull()?.takeIf { view.phase == CampPhase.HOSTING }?.let { knock ->
        AskAnswerSheet(
            stringResource(R.string.camp_asks_join, knock.name),
            stringResource(R.string.camp_asks_join_text),
            stringResource(R.string.camp_not_now),
            stringResource(R.string.camp_let_in),
            R.drawable.ic_check,
            onNo = { scope.launch { camp.letIn(knock.friendId, false) } },
            onYes = { scope.launch { camp.letIn(knock.friendId, true) } },
        )
        return
    }
    // A member's ask to invite a friend (F1), after the knocks, the first one first.
    view.brings.firstOrNull()?.takeIf { view.phase == CampPhase.HOSTING }?.let { bring ->
        AskAnswerSheet(
            stringResource(R.string.camp_wants_invite, bring.byName, bring.name),
            stringResource(R.string.camp_asks_join_text),
            stringResource(R.string.camp_not_now),
            stringResource(R.string.camp_invite),
            R.drawable.ic_send,
            onNo = { scope.launch { camp.answerBring(bring.friendId, false) } },
            onYes = {
                scope.launch {
                    if (!camp.answerBring(bring.friendId, true)) {
                        toasts.show(Toast(resources.getString(if (camp.view.value.state?.members.orEmpty().size >= Messages.CAMP_MEMBERS_MAX) R.string.camp_invite_full else R.string.camp_not_invited), R.drawable.ic_error, Tone.ERROR))
                    }
                }
            },
        )
        return
    }
    // A member's friend request to this phone (F2), after the brings, the first one first; kept open to say why once it went.
    var request by remember(view.campId, view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT) { mutableStateOf<CampMeet?>(null) }
    val next = rememberHuddleState()?.let { huddle -> view.meets.firstOrNull { meet -> !meet.held && !meet.declined && view.state?.members.orEmpty().any { it.self == meet.self && campMeet(view, huddle, it) == MeetState.ACCEPT } } }
    LaunchedEffect(next) { if (request == null) request = next }
    (request ?: next)?.let { meet ->
        CampRequestSheet(meet.self, meet.name) { request = null }
        return
    }
    pick?.let { waiting ->
        if (!campPlayer(view)) {
            LaunchedEffect(waiting) {
                // In the sheets' scope: the pick let go ends this effect.
                connection.picked(play = true)?.let { played ->
                    scope.launch {
                        played.ahead?.invoke(played.songs)
                        played.note?.let { toasts.show(Toast(it, R.drawable.ic_info)) }
                    }
                }
            }
            return@let
        }
        // A selection's Play brings all its songs (ma1), a list's tap its one.
        val refs = campPickSongs(waiting)
        val ref = refs.firstOrNull() ?: return@let
        // What Add and Play it now take of them (Camp.add, Camp.playNow); Play just for me plays them all.
        val taken = refs.distinctBy { it.path }.take(Messages.CAMP_ADD_MAX)
        val library = rememberLibraryUi()?.library
        val song = library?.song(ref.path)
        val title = song?.title ?: ref.path.substringAfterLast('/')
        val huddle = rememberHuddleState()
        val social = huddle != null && campSocial(view, huddle)
        // Suggest goes for one song (4.5, design 2.4).
        val picks = campPicks(view, huddle?.self).let { if (refs.size == 1 && campSuggests(view, huddle?.self, social)) listOf(CampPick.SUGGEST) + it else it }
        val limit = campAddLimit(refs.size, view, huddle).takeIf { CampPick.ADD in picks }
        CampPickSheet(
            if (refs.size == 1) title else pluralStringResource(R.plurals.lib_songs, refs.size, refs.size),
            song?.artist?.takeIf { refs.size == 1 },
            if (limit == null) picks else picks - CampPick.ADD,
            host,
            limit?.let { campAddLimitWords(it, host) },
            if (social && refs.size == 1 && huddle != null) campDedicatees(view, huddle) else emptyMap(),
            onPick = { chosen, dedication ->
                if (chosen == CampPick.ADD) {
                    // The pick as it is now: its note and ahead may have come after this sheet was composed.
                    val gone = connection.picked(play = false)
                    scope.launch {
                        val dedicated = camp.add(refs, dedication)
                        // A dedication of this phone's still on its way, not in the Camp's state yet (design 2.3): the song
                        // goes in without this one.
                        val added = dedicated || dedication != null && camp.add(refs)
                        if (added) gone?.ahead?.invoke(taken)
                        // One toast, as a second would replace the first.
                        toasts.show(
                            Toast(
                                listOfNotNull(if (added && !dedicated) resources.getString(R.string.camp_dedicate_one, title) else campAddedWords(added, refs.size, title, resources), gone?.note?.takeIf { added }).joinToString(". "),
                                R.drawable.ic_playlist_add,
                            ),
                        )
                    }
                } else if (chosen == CampPick.SUGGEST) {
                    connection.picked(play = false)
                    scope.launch {
                        val words = when (camp.suggest(ref)) {
                            CampSuggested.SENT -> resources.getString(R.string.camp_suggest_sent, host)
                            CampSuggested.WAIT -> resources.getString(R.string.camp_suggest_wait)
                            CampSuggested.NOT_SENT -> resources.getString(R.string.camp_suggest_lost)
                        }
                        toasts.show(Toast(words, R.drawable.ic_playlist_add))
                    }
                } else if (chosen == CampPick.JUST_ME) {
                    // Out of the Camp first: the Play after a Pause of one's own would rejoin it.
                    scope.launch {
                        camp.stepOut(StepOut.OWN)
                        val played = connection.picked(play = true)
                        // No pick played: still on the Camp's copy, its own queue now as at Listen on my own. A pick's
                        // Resume may still be looking up a cached Opened file, and a split then would strand the copy.
                        if (played != null) {
                            played.ahead?.invoke(played.songs)
                            played.note?.let { toasts.show(Toast(it, R.drawable.ic_info)) }
                        } else {
                            connection.ownCopy()
                        }
                    }
                } else {
                    val gone = connection.picked(play = false)
                    scope.launch {
                        if (camp.playNow(refs)) {
                            nav.show(FullScreen.Player)
                            gone?.ahead?.invoke(taken)
                            gone?.note?.let { toasts.show(Toast(it, R.drawable.ic_info)) }
                        } else {
                            toasts.show(Toast(campAddedWords(false, refs.size, title, resources), R.drawable.ic_local_fire_department))
                        }
                    }
                }
            },
            onDismiss = { connection.picked(play = false) },
        )
        return
    }
    if (sheets.open != null) return
    val state = view.state
    // Once the host's copy is saved (spec 2.6), not while it arrives or a full disk only streams it (kjbfile://).
    val hash = view.duplicates.keys.firstOrNull { it !in later && camp.files.playable(it)?.path?.startsWith("${SongFiles.SCHEME}://") == false } ?: return
    val other = view.duplicates.getValue(hash)
    val title = state?.let { listOfNotNull(it.song?.takeIf { _ -> it.hash == hash }) + it.next.filter { next -> next.hash == hash }.map { next -> next.song } }?.firstOrNull()?.title
        ?: other.path.substringAfterLast('/')
    CampCopiesSheet(
        title,
        host,
        onDelete = {
            later = later + hash
            trashing = hash
            sheets.show(OpenSheet.Trash(listOf(other)))
        },
        onKeep = { camp.settled(hash) },
        onDismiss = { later = later + hash },
    )
}

/**
 * "Save this song to keep it?" (fx14) on a temporary copy of a Camp song ([playing], `kjbfile://<fileId>`) whose host lets
 * members keep songs, from the Camp's heart and More and the cover's double tap. Save keeps it as Keep would have
 * ([SongFiles.keep]: into the kjb folder now, or as its download lands; the heart and More wait greyed meanwhile, fx5), and
 * once it is saved [then] acts on the saved song: the love, or More with Add to. One that fails, expires or finds no room
 * says why on the heart instead; Cancel leaves it temporary. The wait is on the activity's scope, so a love asked for lands
 * even once the player is closed. The same audio here already saves nothing and says so, [then] acting on this phone's
 * copy; another version here asks first, as a friend's card does: Get it saves theirs, No thanks leaves it temporary (u6).
 * A friend's Listen first copy asks "Keep this song?" in its place; [asked]: Keep was tapped already, so it keeps at once.
 */
@Composable
internal fun CampSaveAsk(playing: SongRef, onDismiss: () -> Unit, asked: Boolean = false, then: (SongRef) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    var other by remember { mutableStateOf(false) }
    // Save, or Get it once asked about another version here ([anyway]).
    val save = { anyway: Boolean ->
        val files = HuddleGraph.files(context)
        val fileId = playing.path.substringAfter("://")
        lifecycle.launch {
            when (val answer = files.keep(fileId, anyway)) {
                KeepAnswer.OTHER_COPY -> other = true
                KeepAnswer.NOT_SAVED -> onDismiss()
                // Not a silent close (Grok review): a tap once it can be read saves it.
                KeepAnswer.NOT_READ -> {
                    onDismiss()
                    launch { toasts.say(resources, R.string.launch_unreadable) }
                }
                KeepAnswer.SAVED, KeepAnswer.HAD -> {
                    onDismiss()
                    if (answer == KeepAnswer.HAD) launch { toasts.show(Toast(resources.getString(R.string.huddle_file_had), R.drawable.ic_check)) } else if (asked) launch { toasts.show(Toast(resources.getString(R.string.huddle_file_saved), R.drawable.ic_check)) }
                    files.incoming.mapNotNull { it[fileId] }.first { it.stage != FileStage.WAITING && it.stage != FileStage.RECEIVING }.saved?.let { then(SongRef(it)) }
                }
            }
        }
    }
    if (other) {
        ConfirmDialog(
            title = stringResource(R.string.huddle_file_other_copy),
            confirm = stringResource(R.string.huddle_get_it),
            dismiss = stringResource(R.string.huddle_file_no_thanks),
            icon = R.drawable.ic_download,
            destructive = false,
            onConfirm = { save(true) },
            onDismiss = onDismiss,
        )
        return
    }
    if (asked) {
        LaunchedEffect(playing) { save(false) }
        return
    }
    val listen = HuddleGraph.files(context).incoming.collectAsStateWithLifecycle().value[playing.path.substringAfter("://")]?.listen == true
    ConfirmDialog(
        title = stringResource(if (listen) R.string.huddle_keep_ask else R.string.camp_save_ask),
        text = stringResource(if (listen) R.string.huddle_keep_ask_text else R.string.camp_save_ask_text),
        confirm = stringResource(if (listen) R.string.camp_keep else R.string.camp_save),
        dismiss = stringResource(R.string.remove_cancel),
        icon = R.drawable.ic_download,
        destructive = false,
        onConfirm = { save(false) },
        onDismiss = onDismiss,
    )
}

/** "My speaker is late" moves in steps of this many ms. */
private const val LATE_STEP = 10

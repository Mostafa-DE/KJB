package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.Match
import app.lyrify.huddle.Sent
import app.lyrify.library.Song
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.header_today
import app.lyrify.sharedui.header_yesterday
import app.lyrify.sharedui.huddle_cards_empty
import app.lyrify.sharedui.huddle_cards_empty_text
import app.lyrify.sharedui.huddle_copy_asked
import app.lyrify.sharedui.huddle_delete_history
import app.lyrify.sharedui.huddle_delete_history_text
import app.lyrify.sharedui.huddle_delete_history_title
import app.lyrify.sharedui.huddle_friends_until
import app.lyrify.sharedui.huddle_get_copy
import app.lyrify.sharedui.huddle_gone
import app.lyrify.sharedui.huddle_gone_title
import app.lyrify.sharedui.huddle_history_deleted
import app.lyrify.sharedui.huddle_inbox_title
import app.lyrify.sharedui.huddle_maybe
import app.lyrify.sharedui.huddle_maybe_no
import app.lyrify.sharedui.huddle_maybe_title
import app.lyrify.sharedui.huddle_no_answer
import app.lyrify.sharedui.huddle_not_found
import app.lyrify.sharedui.huddle_not_read
import app.lyrify.sharedui.huddle_past_empty
import app.lyrify.sharedui.huddle_past_note
import app.lyrify.sharedui.huddle_past_title
import app.lyrify.sharedui.huddle_played_empty
import app.lyrify.sharedui.huddle_played_empty_text
import app.lyrify.sharedui.huddle_played_title
import app.lyrify.sharedui.huddle_select_cards
import app.lyrify.sharedui.huddle_send_song_to
import app.lyrify.sharedui.huddle_their_favourite
import app.lyrify.sharedui.huddle_thread_empty
import app.lyrify.sharedui.huddle_thread_empty_text
import app.lyrify.sharedui.huddle_thread_title
import app.lyrify.sharedui.huddle_yes
import app.lyrify.sharedui.lib_delete
import app.lyrify.sharedui.lib_not_saved
import app.lyrify.sharedui.menu_more
import app.lyrify.sharedui.remove_cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

// Huddle's history, kept on the phone (user 2026-11-23, item 55; lane HY1): what went between you and a friend ("You
// and <name>"), every card friends sent (Sent to you's View all), and what a friend played in the last year, each read
// from plays.db in pages as the list scrolls. A friend who left keeps theirs, under Past friends (item 59; lane HY2).
// Each is in time order, the newest first, so a long one has Library's thumb, its bubble the month and year of the row at
// the top (IndexedList; lane az1); it reaches as far as the pages read so far.

/** Huddle's history pages ([Page.HuddlePages]). */
@Composable
fun HuddleHistoryPage(page: Page.HuddlePages) {
    val nav = LocalNavigator.current
    when (page) {
        is Page.HuddleThread -> ThreadPage(page.friend) { nav.back() }
        Page.HuddleCards -> CardsPage { nav.back() }
        is Page.HuddlePlays -> PlaysPage(page.friend) { nav.back() }
        Page.HuddlePast -> PastPage { nav.back() }
    }
}

/** [plays] (the newest first) by the day each began on the phone's clock ([zone]), the newest day first. */
internal fun playDays(plays: List<FriendPlay>, zone: TimeZone): List<Pair<LocalDate, List<FriendPlay>>> =
    plays.groupBy { dayOf(it.at, zone).date }.toList()

/**
 * "You and <name>": every song and note between you and the friend [friendId], the newest first, as postcards, yours at
 * the end ("From you", and Not delivered when one never got there) and theirs at the start, as a conversation reads. A
 * tap opens the card ([ReceivedHost]: Play, and Send back for theirs); its play button plays it. Nothing yet: Send <name>
 * a song. A past friend's (they left, or you removed them) stays under the name you saw them by, says they are no longer
 * friends, and its "⋯" opens What <name> played and Delete history, asked first. Once they are gone with their history,
 * the page says so under Back.
 */
@Composable
private fun ThreadPage(friendId: String, onBack: () -> Unit) {
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    // Delete history leaves the page first: it runs on the activity's scope, and its toast outlives the page.
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val huddle = rememberHuddle()
    val state = rememberHuddleState()
    val matcher = rememberCardMatcher()
    val list = rememberLazyListState()
    val written by huddle.cardsWritten.collectAsStateWithLifecycle()
    val cards = rememberPages(list, written, { it.id }) { from, limit -> huddle.thread(friendId, from, limit) }.rows
    var sheet by rememberSaveable(stateSaver = HuddleSheetSaver) { mutableStateOf<HuddleSheet?>(null) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var playNow by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val player = { nav.show(FullScreen.Player) }
    val friend = state?.friends?.firstOrNull { it.id == friendId }
    val past = state?.past?.firstOrNull { it.id == friendId }
    val name = friend?.shownName ?: past?.name.orEmpty()
    PageFrame(
        topBar = { under, backdrop ->
            BackTopBar(
                if (friend == null && past == null) "" else stringResource(Res.string.huddle_thread_title, name),
                under,
                backdrop,
                actions = {
                    if (past != null) {
                        var open by remember { mutableStateOf(false) }
                        Box {
                            ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.menu_more), { open = true })
                            LyrifyMenu(expanded = open, onDismiss = { open = false }) {
                                MenuRow(stringResource(Res.string.huddle_played_title, name), glyph(Glyph.HISTORY), onClick = {
                                    open = false
                                    nav.open(Page.HuddlePlays(friendId))
                                })
                                MenuRow(stringResource(Res.string.huddle_delete_history), glyph(Glyph.DELETE), destructive = true, onClick = {
                                    open = false
                                    deleting = true
                                })
                            }
                        }
                    }
                },
                onBack = onBack,
            )
        },
    ) { padding ->
        if (state != null && friend == null && past == null) {
            if (state.standIn) EmptyState(EmptyArt.Icon(glyph(Glyph.ERROR)), stringResource(Res.string.huddle_not_read), Modifier.padding(padding))
            // Gone meanwhile with their history (deleted): said under Back, as an album that went is (MissingPage).
            if (state.gone(friendId)) Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                EmptyState(EmptyArt.Icon(glyph(Glyph.PERSON_OFF)), stringResource(Res.string.huddle_gone_title), text = stringResource(Res.string.huddle_gone))
            }
        } else {
            IndexedList(rememberListIndex(cards.orEmpty(), rowKey = { it.id }) { IndexKey.Added(it.at) }, list, padding) {
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                ) {
                    if (past != null) {
                        item(key = "past", contentType = "past") { Fact(glyph(Glyph.PERSON_OFF), stringResource(Res.string.huddle_past_note), Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp)) }
                    }
                    if (cards?.isEmpty() == true) {
                        item(key = "empty", contentType = "empty") {
                            EmptyState(
                                EmptyArt.Icon(glyph(Glyph.SWAP_HORIZ)),
                                stringResource(Res.string.huddle_thread_empty),
                                text = stringResource(Res.string.huddle_thread_empty_text, name),
                                // Nothing goes to a past friend.
                                action = stringResource(Res.string.huddle_send_song_to, name).takeIf { past == null && LocalUiGraph.current.features.sendSongs },
                            ) { sheet = HuddleSheet.SendTo(friendId) }
                        }
                    }
                    itemsIndexed(cards.orEmpty(), key = { _, it -> it.id }, contentType = { _, _ -> "card" }) { at, kept ->
                        val mine = kept is Sent
                        Box(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 8.dp), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                            KeptPostcard(
                                kept,
                                if (mine) state?.name ?: name else name,
                                if (mine) OwnFaceColor else friendColor(friendId),
                                matcher,
                                tilt = if (at % 2 == 0) -1.6f else 1.4f,
                                onOpen = {
                                    playNow = false
                                    opened = kept.id
                                },
                                onPlay = {
                                    playNow = true
                                    opened = kept.id
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    HuddleSheetsHost(sheet, LocalLedger.current, player, nav::open) { sheet = it }
    ReceivedHost(opened, player, onSendBack = { sheet = HuddleSheet.SendTo(it) }, playNow = playNow) { opened = null }
    if (deleting && past != null) {
        ConfirmDialog(
            title = stringResource(Res.string.huddle_delete_history_title, name),
            text = stringResource(Res.string.huddle_delete_history_text),
            confirm = stringResource(Res.string.lib_delete),
            dismiss = stringResource(Res.string.remove_cancel),
            onConfirm = {
                deleting = false
                onBack()
                lifecycle.launch {
                    if (withContext(NonCancellable) { huddle.deleteHistory(friendId) }) {
                        toasts.show(Toast(getString(Res.string.huddle_history_deleted, name), glyph(Glyph.DELETE)))
                    } else {
                        toasts.show(Toast(getString(Res.string.lib_not_saved), glyph(Glyph.ERROR), Tone.ERROR))
                    }
                }
            },
            onDismiss = { deleting = false },
        )
    }
}

/**
 * Sent to you's View all: every card friends sent, kept on the phone, the newest first, as the page's postcards (New until
 * opened), a past friend's too. A tap opens the card, its play button plays it, Send back answers the friend.
 */
@Composable
private fun CardsPage(onBack: () -> Unit) {
    val nav = LocalNavigator.current
    val huddle = rememberHuddle()
    val state = rememberHuddleState()
    val matcher = rememberCardMatcher()
    val written by huddle.cardsWritten.collectAsStateWithLifecycle()
    var sheet by rememberSaveable(stateSaver = HuddleSheetSaver) { mutableStateOf<HuddleSheet?>(null) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var playNow by rememberSaveable { mutableStateOf(false) }
    val player = { nav.show(FullScreen.Player) }
    // Friends here and past friends, whose cards stay: each card under the name you saw them by.
    val names = state?.friends.orEmpty().associate { it.id to it.shownName } + state?.past.orEmpty().associate { it.id to it.name }
    // A sender's list is a list of its own, from its top. While huddle.json can't be read nobody is gone, so the sender stays.
    val sent = rememberSentToYou(names.takeIf { state?.standIn == false }, matcher)
    val filter = sent.filter
    val list = key(filter) { rememberLazyListState() }
    val pages = key(filter) { rememberPages(list, written, { it.id }, sent.retry) { from, limit -> if (filter != null) huddle.received(filter, from, limit) else huddle.received(from, limit) } }
    val cards = pages.rows
    PageFrame(
        topBar = { under, backdrop ->
            if (sent.selecting) {
                SentToYouSelectionBar(sent, under, backdrop)
            } else {
                BackTopBar(stringResource(Res.string.huddle_inbox_title), under, backdrop, actions = {
                    // Picking does nothing but Shuffle and Play: no Select without the player.
                    if (sent.canPick && LocalUiGraph.current.features.player) ChromeIconButton(glyph(Glyph.CHECKLIST), stringResource(Res.string.huddle_select_cards), { sent.startPicking() }, enabled = sent.pickReady)
                }, onBack = onBack)
            }
        },
    ) { padding ->
        // Once Huddle is read; a card whose history was deleted meanwhile goes as the list is read again. The thumb's index
        // is of these same rows.
        val shown = cards.orEmpty().filter { it.friend in names }
        LaunchedEffect(shown.isNotEmpty()) { if (shown.isNotEmpty()) sent.seen = true }
        IndexedList(rememberListIndex(shown, rowKey = { it.id }) { IndexKey.Added(it.at) }, list, padding, after = if (pages.failed && shown.isNotEmpty()) 1 else 0) {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            ) {
                // Nothing to count while huddle.json can't be read.
                if (state?.standIn == false && sent.headed(shown.size, pages, list)) {
                    item(key = SENT_HEADER_KEY, contentType = "sent header") { SentToYouHeader(sent, shown.size, names, sent.notRead(pages)) }
                }
                if (filter != null && state?.past.orEmpty().any { it.id == filter } && sent.headed(shown.size, pages, list)) {
                    item(key = SENT_PAST_KEY, contentType = "past") { Fact(glyph(Glyph.PERSON_OFF), stringResource(Res.string.huddle_past_note), Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp)) }
                }
                if (state?.standIn == true) {
                    item(key = "not read", contentType = "empty") { EmptyState(EmptyArt.Icon(glyph(Glyph.ERROR)), stringResource(Res.string.huddle_not_read)) }
                } else if (filter == null && !sent.emptyWaits(pages) && cards?.isEmpty() == true) {
                    item(key = "empty", contentType = "empty") {
                        EmptyState(EmptyArt.Icon(glyph(Glyph.SEND)), stringResource(Res.string.huddle_cards_empty), text = stringResource(Res.string.huddle_cards_empty_text))
                    }
                }
                itemsIndexed(shown, key = { _, it -> it.id }, contentType = { _, _ -> "card" }) { at, received ->
                    Box(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 8.dp)) {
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
                            onHold = if (sent.selecting || !sent.pickReady || !LocalUiGraph.current.features.player) null else ({ sent.startPicking(received.id) }),
                            onPick = if (sent.selecting) ({ sent.toggle(received.id) }) else null,
                            pick = sent.pickOf(received.id),
                        )
                    }
                }
                // A later page that failed is said where the list stops too: the header's may be far above.
                if (pages.failed && shown.isNotEmpty()) {
                    item(key = SENT_NOT_READ_KEY, contentType = "not read") { CardsNotRead(Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp)) { sent.retry++ } }
                }
            }
        }
    }
    HuddleSheetsHost(sheet, LocalLedger.current, player, nav::open) { sheet = it }
    ReceivedHost(opened, player, onSendBack = { sheet = HuddleSheet.SendTo(it) }, playNow = playNow) { opened = null }
    SentToYouHosts(sent, state, names)
}

/**
 * "<name>'s recent plays": the friend [friendId]'s plays of the last year, by day (Today, Yesterday, then the date), the
 * newest first, each with its time: your cover when you have the song, else their colour's pattern, with whether it is
 * here and when it was one of their favourites. A tap plays it as their song's Play does ([playIt]); a loose match asks
 * "Is this the song?" first, and one not here asks the friend's phone for its copy (item 140). A past friend's stays,
 * under the name you saw them by, and says they are no longer friends. Once they are gone with their history, the page
 * says so under Back.
 */
@Composable
private fun PlaysPage(friendId: String, onBack: () -> Unit) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val huddle = rememberHuddle()
    val state = rememberHuddleState()
    val matcher = rememberCardMatcher()
    val list = rememberLazyListState()
    val today = rememberToday()
    val written by huddle.playsWritten.collectAsStateWithLifecycle()
    val plays = rememberPages(list, written, { play -> "play ${play.at} ${play.song} ${play.favourite}" }) { from, limit -> huddle.friendPlays(friendId, from, limit) }.rows
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val files = graph.songFiles
    val wants by files.wants.collectAsStateWithLifecycle()
    val incoming by files.cards.collectAsStateWithLifecycle()
    val wifiOnly = rememberSettings().huddle.wifiOnly && !graph.unmetered.collectAsState().value
    // "Is this the song?" for a loose match: the play and the song it may be; not kept across a turn of the phone.
    var asking by remember { mutableStateOf<Pair<FriendPlay, Song>?>(null) }
    // One ask for a friend's copy at a time: a second tap while it goes is not a second ask (u6).
    var getting by remember { mutableStateOf(false) }
    val player = { nav.show(FullScreen.Player) }
    val friend = state?.friends?.firstOrNull { it.id == friendId }
    val past = state?.past?.firstOrNull { it.id == friendId }
    val name = friend?.shownName ?: past?.name.orEmpty()
    val color = friendColor(friendId)
    val zone = TimeZone.currentSystemDefault()
    PageFrame(topBar = { under, backdrop -> BackTopBar(if (friend == null && past == null) "" else stringResource(Res.string.huddle_played_title, name), under, backdrop, onBack = onBack) }) { padding ->
        if (state != null && friend == null && past == null) {
            if (state.standIn) EmptyState(EmptyArt.Icon(glyph(Glyph.ERROR)), stringResource(Res.string.huddle_not_read), Modifier.padding(padding))
            // Gone meanwhile with their history (deleted): said under Back, as an album that went is (MissingPage).
            if (state.gone(friendId)) Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                EmptyState(EmptyArt.Icon(glyph(Glyph.PERSON_OFF)), stringResource(Res.string.huddle_gone_title), text = stringResource(Res.string.huddle_gone))
            }
        } else {
            // A day's heading over its first play, as playDays groups them.
            val rows = plays.orEmpty()
            IndexedList(rememberListIndex(rows, zone, headed = { it == 0 || dayOf(rows[it].at, zone).date != dayOf(rows[it - 1].at, zone).date }, rowKey = { play -> "play ${play.at} ${play.song} ${play.favourite}" }) { IndexKey.Added(it.at) }, list, padding) {
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                ) {
                    if (past != null) {
                        item(key = "past", contentType = "past") { Fact(glyph(Glyph.PERSON_OFF), stringResource(Res.string.huddle_past_note), Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp)) }
                    }
                    if (plays?.isEmpty() == true) {
                        item(key = "empty", contentType = "empty") {
                            EmptyState(EmptyArt.Icon(glyph(Glyph.HISTORY)), stringResource(Res.string.huddle_played_empty), text = stringResource(Res.string.huddle_played_empty_text, name))
                        }
                    }
                    playDays(rows, zone).forEach { (day, onDay) ->
                        stickyHeader(key = "day $day", contentType = "day") {
                            SectionChip(
                                when (day) {
                                    today -> stringResource(Res.string.header_today)
                                    today.minus(1, DateTimeUnit.DAY) -> stringResource(Res.string.header_yesterday)
                                    else -> dateText(day.atStartOfDayIn(zone).toEpochMilliseconds())
                                },
                            )
                        }
                        // A play is one of its kind: two with all the same values are kept once (the history).
                        items(onDay, key = { play -> "play ${play.at} ${play.song} ${play.favourite}" }, contentType = { "play" }) { play ->
                            val match = remember(matcher, play.song) { matcher?.match(play.song) }
                            val time = clockTime(play.at)
                            // Get <name>'s copy of a song not here (item 140), from a friend here on KJB 4.2 or later.
                            val copy = friend?.takeIf { match == Match.Missing && graph.features.songFiles }?.let { copyState(it, play.song, wants, incoming.values) }
                            val status = copy?.takeIf { it != CopyState.Offer }?.let { copyWords(it, name, wifiOnly) }
                            NavRow(
                                title = play.song.title,
                                sub = listOfNotNull(play.song.artist, time, status).joinToString(" · "),
                                lengthMs = play.song.durationMs,
                                description = listOfNotNull(
                                    play.song.title,
                                    play.song.artist,
                                    time,
                                    lengthWords(play.song.durationMs).ifEmpty { null },
                                    stringResource(Res.string.huddle_their_favourite, name).takeIf { play.favourite },
                                    when (match) {
                                        is Match.Maybe -> stringResource(Res.string.huddle_maybe)
                                        Match.Missing -> stringResource(Res.string.huddle_not_found).takeIf { copy !is CopyState.File }
                                        is Match.Found, null -> null
                                    },
                                    status,
                                    // What a tap does: their phone's copy.
                                    stringResource(Res.string.huddle_get_copy, name).takeIf { match == Match.Missing && copy?.offered(graph::plays) == true },
                                ).joinToString(", "),
                                lead = { FriendArt((match as? Match.Found)?.song ?: (match as? Match.Maybe)?.song, color, 48.dp, RoundedCornerShape(12.dp)) },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (play.favourite) Icon(painterOf(glyph(Glyph.FAVORITE_FILL)), contentDescription = null, tint = lerp(color, MaterialTheme.colorScheme.onSurface, 0.3f), modifier = Modifier.size(16.dp))
                                        // Their copy on its way or come: the line under the title says where, never Not in your library (fx8).
                                        if (match != null && match !is Match.Found && copy !is CopyState.File) HaveChip(match)
                                    }
                                },
                                // No button where a tap does nothing: their phone's copy needs song files, the rest the player.
                                onClick = if (match == Match.Missing && !graph.features.songFiles || !graph.features.player && (match != Match.Missing || copy?.offered(graph::plays) != true)) null else ({
                                    when (match) {
                                        is Match.Found -> playIt(graph.player, match.song, play, name, player)
                                        is Match.Maybe -> asking = play to match.song
                                        // Their phone's copy while it can be asked for; asked for, on its way, or not to be had:
                                        // its line says so.
                                        Match.Missing -> if (copy?.offered(graph::plays) == true && !getting) {
                                            getting = true
                                            scope.launch {
                                                if (files.getCopy(friendId, play.song)) toasts.show(getString(Res.string.huddle_copy_asked, name)) else toasts.say(Res.string.huddle_no_answer)
                                                getting = false
                                            }
                                        }
                                        // Not matched yet (the library is being read): nothing to play or ask for.
                                        null -> Unit
                                    }
                                }),
                            )
                        }
                    }
                }
            }
        }
    }
    asking?.let { (play, song) ->
        ConfirmDialog(
            title = stringResource(Res.string.huddle_maybe_title),
            text = localSong(song),
            confirm = stringResource(Res.string.huddle_yes),
            dismiss = stringResource(Res.string.huddle_maybe_no),
            icon = glyph(Glyph.HELP),
            destructive = false,
            onConfirm = {
                asking = null
                graph.answerDownload(play.song, song.path, true)
                playIt(graph.player, song, play, name, player)
            },
            onDismiss = { asking = null },
            onDismissButton = {
                asking = null
                graph.answerDownload(play.song, song.path, false)
            },
        )
    }
}

/**
 * Past friends: friends who left Huddle or whom you removed, the last to leave first, under the name you saw them by and
 * until when you were friends, as the Huddle page lists friends; each opens "You and <name>", where your history with them
 * stays until you delete it.
 */
@Composable
private fun PastPage(onBack: () -> Unit) {
    val now by rememberNow()
    val nav = LocalNavigator.current
    val state = rememberHuddleState()
    PageFrame(topBar = { under, backdrop -> BackTopBar(stringResource(Res.string.huddle_past_title), under, backdrop, onBack = onBack) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
        ) {
            if (state?.standIn == true) {
                item(key = "not read", contentType = "empty") { EmptyState(EmptyArt.Icon(glyph(Glyph.ERROR)), stringResource(Res.string.huddle_not_read)) }
            } else if (state?.past?.isEmpty() == true) {
                item(key = "empty", contentType = "empty") { EmptyState(EmptyArt.Icon(glyph(Glyph.PERSON_OFF)), stringResource(Res.string.huddle_past_empty)) }
            }
            items(state?.past.orEmpty().sortedByDescending { it.leftAt }, key = { it.id }, contentType = { "friend" }) { past ->
                NavRow(
                    title = past.name,
                    sub = stringResource(Res.string.huddle_friends_until, fullDate(past.leftAt, now)),
                    lead = { FriendFace(past.name, friendColor(past.id), 44.dp, ring = FaceRing.IDLE) },
                ) { nav.open(Page.HuddleThread(past.id)) }
            }
        }
    }
}

/**
 * [read]'s rows in pages of [PAGE] as [list] scrolls (the next once it comes within half a page of the rows read), read
 * again from the top as [written] or [retry] changes, as many as were read before, so a card or a play coming in never
 * shortens the list under the user, and as many again after a turn of the phone. A row read twice (one kept at the top
 * between two pages moves the next page down by one) shows once: the lists' keys must not repeat. A null read is a failed
 * one: the pages stop there until [written] or [retry] changes.
 */
@Composable
private fun <T> rememberPages(list: LazyListState, written: Int, key: (T) -> Any, retry: Int = 0, read: suspend (from: Int, limit: Int) -> List<T>?): Pages<T> {
    // How many rows were read, kept across a turn of the phone: read again at once, the list comes back where it was.
    var reached by rememberSaveable { mutableIntStateOf(0) }
    return produceState(Pages<T>(null), written, retry) {
        val asked = maxOf(PAGE, value.rows?.size ?: reached)
        var rows = read(0, asked) ?: run {
            value = Pages(value.rows, failed = true)
            return@produceState
        }
        value = Pages(rows)
        reached = rows.size
        // A read short of what it asked for reached the end.
        var more = rows.size == asked
        while (more) {
            val shown = rows.size
            snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.first { it >= shown - PAGE / 2 }
            val page = read(shown, PAGE) ?: run {
                value = Pages(rows, failed = true)
                return@produceState
            }
            // One row per key the list keys it by (c5): a row read again, changed meanwhile, is not a second.
            rows = withContext(Dispatchers.Default) { (rows + page).distinctBy(key) }
            value = Pages(rows)
            reached = rows.size
            more = page.size == PAGE
        }
    }.value
}

/** Rows of the history read at a time: a few screens of postcards or plays. */
private const val PAGE: Int = 60

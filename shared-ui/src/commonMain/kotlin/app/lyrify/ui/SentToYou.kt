@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Match
import app.lyrify.huddle.Received
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.lyrics.TrackNames
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_everyone
import app.lyrify.sharedui.huddle_cards_coming
import app.lyrify.sharedui.huddle_cards_count
import app.lyrify.sharedui.huddle_cards_from
import app.lyrify.sharedui.huddle_cards_from_title
import app.lyrify.sharedui.huddle_cards_not_read
import app.lyrify.sharedui.huddle_cards_skipped
import app.lyrify.sharedui.huddle_everyone_line
import app.lyrify.sharedui.huddle_find_friend
import app.lyrify.sharedui.huddle_friends
import app.lyrify.sharedui.huddle_new_count
import app.lyrify.sharedui.huddle_noun_cards
import app.lyrify.sharedui.huddle_past_title
import app.lyrify.sharedui.huddle_title
import app.lyrify.sharedui.lib_play
import app.lyrify.sharedui.lib_shuffle
import app.lyrify.sharedui.retry_failed
import app.lyrify.sharedui.songs_no_match
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@HiddenFromObjC
data class ReadCard(val id: String, val friend: String, val opened: Boolean, val songs: List<Song>, val missing: List<CardSong> = emptyList())

@HiddenFromObjC
data class ReadKey(val filter: String?, val written: Int, val matcher: CardMatcher?, val eligible: Set<String>, val retry: Int)

@HiddenFromObjC
class CardsRead(val key: ReadKey, val cards: List<ReadCard>)

/** Only a [ready] read is acted on; a stale one of the same sender only shows its count meanwhile. */
@HiddenFromObjC
data class CardsReadState(val result: CardsRead?, val ready: Boolean, private val filter: String?, val failed: Boolean = false) {
    val cards: List<ReadCard>? get() = result?.takeIf { ready }?.cards

    /** Cards are read before the library is, so Play and Shuffle wait for a read with the matcher. */
    val matched: List<ReadCard>? get() = cards?.takeIf { result?.key?.matcher != null }

    val shown: List<ReadCard>? get() = result?.takeIf { ready || it.key.filter == filter }?.cards
}

/** A read that fails keeps the last result, so nothing is pruned on it. */
@Composable
internal fun rememberCardsRead(filter: String?, enabled: Boolean, eligible: Set<String>?, matcher: CardMatcher?, retry: Int): CardsReadState {
    val huddle = rememberHuddle()
    val written by huddle.cardsWritten.collectAsStateWithLifecycle()
    val key = eligible?.let { ReadKey(filter, written, matcher, it, retry) }
    var last by remember { mutableStateOf<CardsRead?>(null) }
    // A failed read is said only for its own sender, until one of theirs works.
    var failed by remember { mutableStateOf<ReadKey?>(null) }
    LaunchedEffect(key, enabled) {
        if (!enabled || key == null) return@LaunchedEffect
        if (failed != null && failed?.filter != key.filter) failed = null
        val read = huddle.everyReceived(filter)
        if (read == null) {
            failed = key
            return@LaunchedEffect
        }
        last = withContext(Dispatchers.Default) { CardsRead(key, read.filter { it.friend in key.eligible }.map { readCard(it, key.matcher) }) }
        if (failed?.filter == key.filter) failed = null
    }
    return CardsReadState(last, key != null && last?.key == key, filter, failed = enabled && failed != null && failed?.filter == filter)
}

/**
 * A Maybe answered yes is Found (the matcher keeps the answer); one not answered yet neither plays nor is missing, as
 * its card still asks.
 */
@HiddenFromObjC
fun readCard(received: Received, matcher: CardMatcher?): ReadCard {
    val matches = matcher?.let { received.card.songs.map(it::match) }.orEmpty()
    return ReadCard(received.id, received.friend, received.opened, matches.mapNotNull { (it as? Match.Found)?.song }, received.card.songs.filterIndexed { at, _ -> matches.getOrNull(at) == Match.Missing })
}

/** Each song once, COMING as the card's own chip says. */
internal fun cardsNote(cards: List<ReadCard>, incoming: Map<String, IncomingFile>, plays: (String) -> Boolean): Pair<Int, Int> {
    val (coming, skipped) = cards.flatMap { card -> card.missing.map { card.friend to it } }
        .partition { (friend, song) -> haveOf(Match.Missing, null, incoming.values.filter { it.friendId == friend && it.song == song }.maxByOrNull { it.at }?.shown(plays)) == Have.COMING }
    val on = coming.mapTo(HashSet()) { it.second }
    return skipped.map { it.second }.filterNot(on::contains).distinct().size to on.size
}

@HiddenFromObjC
fun songsOf(cards: List<ReadCard>): List<Song> = cards.flatMap { it.songs }.distinctBy { it.path }

/**
 * In [lifecycle] (the activity's scope, on the main thread), so the opened write and the note outlive the page. With
 * nothing to say it plays at once; with a note it plays once the note's words are read.
 */
@HiddenFromObjC
fun playCards(graph: UiGraph, lifecycle: CoroutineScope, toasts: ToastState, cards: List<ReadCard>, source: QueueSource, shuffle: Boolean) {
    val songs = songsOf(cards)
    if (songs.isEmpty()) return
    lifecycle.launch {
        val (skipped, coming) = cardsNote(cards, graph.songFiles.cards.value, graph::plays)
        val note = listOfNotNull(
            if (skipped > 0) getPluralString(Res.plurals.huddle_cards_skipped, skipped, plainNumber(skipped.toLong())) else null,
            if (coming > 0) getPluralString(Res.plurals.huddle_cards_coming, coming, plainNumber(coming.toLong())) else null,
        ).joinToString(" ").ifEmpty { null }
        val player = graph.player
        val before = player.campPick.value
        if (shuffle) player.shuffle(songs.map { it.ref }, source) else player.play(songs.map { it.ref }, 0, source)
        // What the player did, not a second look at the Camp, which may change in between: a tap held for its sheet is a new pick.
        val asked = player.campPick.value.let { it != null && it.tap !== before?.tap }
        // Play and Shuffle both wait for the Camp's sheet while this phone's Camp plays: only a play or add it lets through
        // says the note and clears New, never a Cancel.
        if (asked) return@launch player.campPickAhead(note) { went -> graph.huddle.opened(openedOnPlay(cards, went)) }
        graph.huddle.opened(openedOnPlay(cards, songs.map { it.ref }))
        note?.let { toasts.show(Toast(it, glyph(Glyph.INFO))) }
    }
}

/** The unopened cards with a song among those that [went]: the Camp takes only the first [app.lyrify.huddle.Messages.CAMP_ADD_MAX]. */
internal fun openedOnPlay(cards: List<ReadCard>, went: List<SongRef>): List<String> {
    val paths = went.mapTo(HashSet()) { it.path }
    return cards.filter { card -> !card.opened && card.songs.any { it.path in paths } }.map { it.id }
}

/**
 * Always the picked-songs key: never read as playing along with a friend, and Add to the Camp takes every song
 * ([campPickSongs]).
 */
@HiddenFromObjC
fun cardsSource(cards: List<ReadCard>, names: Map<String, String>, huddle: String): QueueSource {
    val sender = cards.filter { it.songs.isNotEmpty() }.map { it.friend }.distinct().singleOrNull()
    return QueueSource(SourceKind.HUDDLE, pickedSource("").key, sender?.let(names::get) ?: huddle)
}

/** Made at each composition with that composition's [read] and [everyone] (the reads of every card, a sender's sheet's too). */
@HiddenFromObjC
class SentToYouState(
    filter: MutableState<String?>,
    picked: MutableState<List<String>?>,
    sheet: MutableState<Boolean>,
    seen: MutableState<Boolean>,
    retry: MutableIntState,
    val read: CardsReadState,
    val everyone: CardsReadState,
) {
    var filter by filter
    var picked by picked
    var sheet by sheet
    var seen by seen

    var retry by retry

    /** Picks restored after a turn of the phone keep the bar while the cards are read again; All and Play wait for that read. */
    val selecting: Boolean get() = picked != null

    fun toggle(id: String) {
        val now = picked ?: return
        picked = if (id in now) now - id else now + id
    }

    /** Also on the last read while one is read again, so Select doesn't blink on each card written. */
    val canPick: Boolean get() = read.shown?.isNotEmpty() == true && !read.failed

    /** Only on a ready read, so All acts on the cards as they are. */
    val pickReady: Boolean get() = read.cards?.isNotEmpty() == true && !read.failed

    fun startPicking(id: String? = null) {
        if (pickReady && picked == null) picked = listOfNotNull(id)
    }

    private val places by derivedStateOf { this.picked?.withIndex()?.associate { (at, id) -> id to at + 1 } }

    fun pickOf(id: String): Int? = places?.get(id)
}

@Composable
fun rememberSentToYou(names: Map<String, String>?, matcher: CardMatcher?): SentToYouState {
    val filter = rememberSaveable { mutableStateOf<String?>(null) }
    val picked = rememberSaveable(stateSaver = PickedCards) { mutableStateOf<List<String>?>(null) }
    val sheet = rememberSaveable { mutableStateOf(false) }
    val seen = rememberSaveable { mutableStateOf(false) }
    val retry = rememberSaveable { mutableIntStateOf(0) }
    val eligible = names?.keys
    val read = rememberCardsRead(filter.value, true, eligible, matcher, retry.intValue)
    val everyone = rememberCardsRead(null, sheet.value && filter.value != null, eligible, matcher, retry.intValue)
    val state = SentToYouState(filter, picked, sheet, seen, retry, read, if (filter.value == null) read else everyone)
    LaunchedEffect(names, state.filter) {
        if (names != null && state.filter?.let { it !in names } == true) {
            // Gone with their history: back to everyone, and picking (of their cards) ends.
            state.filter = null
            state.picked = null
        }
    }
    val ready = state.read.cards
    LaunchedEffect(ready) {
        if (ready == null) return@LaunchedEffect
        if (ready.isEmpty()) {
            // Nothing left to pick: picking ends; a friend with no card left goes back to everyone.
            state.picked = null
            if (state.filter != null) state.filter = null
            return@LaunchedEffect
        }
        state.picked?.let { now ->
            val ids = ready.mapTo(HashSet()) { it.id }
            if (!now.all(ids::contains)) state.picked = now.filter(ids::contains)
        }
    }
    BackHandler(enabled = state.selecting) { state.picked = null }
    return state
}

/** Picks past [SAVED_SONGS_MAX] stay in memory only, as a song selection's do. */
private val PickedCards: Saver<List<String>?, Any> = run {
    val large = InMemory<List<String>>()
    Saver(
        save = { picked -> picked?.let { if (it.size <= SAVED_SONGS_MAX) ArrayList(it) else large.keep(it) } },
        restore = { saved -> if (saved is Long) large.find(saved) else (saved as List<*>).filterIsInstance<String>() },
    )
}

/**
 * The header stays while the cards can't be read or the two reads disagree, so its chip and Retry stay; else it is
 * added only at the list's top, so a list coming back scrolled after a turn of the phone keeps its place.
 */
@HiddenFromObjC
fun SentToYouState.headed(rows: Int, pages: Pages<Received>, list: LazyListState): Boolean =
    rows > 0 || emptyWaits(pages) || (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 && (filter != null || (seen && !(filter == null && pages.rows?.isEmpty() == true))))

/** Numbers, never a card's id (text), so they can't clash with a card's key. */
@HiddenFromObjC
const val SENT_HEADER_KEY: Int = -1
@HiddenFromObjC
const val SENT_PAST_KEY: Int = -2
@HiddenFromObjC
const val SENT_NOT_READ_KEY: Int = -3

@HiddenFromObjC
fun SentToYouState.notRead(pages: Pages<Received>): Boolean = read.failed || pages.failed

/** The page never says there are no cards while the two reads disagree. */
@HiddenFromObjC
fun SentToYouState.emptyWaits(pages: Pages<Received>): Boolean =
    notRead(pages) || (pages.rows?.isEmpty() == true && read.shown?.isNotEmpty() == true)

/** The chip sits beside the buttons when it fits, else on its own row above (a large font or a narrow phone). */
@Composable
fun SentToYouHeader(state: SentToYouState, rows: Int, names: Map<String, String>, notRead: Boolean) = Column {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val title = stringResource(Res.string.huddle_title)
    val filter = state.filter
    val shown = state.read.shown
    val count = shown?.size ?: rows
    // A stale read may only count, never play.
    val matched = state.read.matched
    val playable = remember(matched) { matched?.let { songsOf(it).size } ?: 0 }
    val songs = if (state.selecting) 0 else playable
    val play = { shuffle: Boolean ->
        state.read.matched?.let { cards ->
            playCards(graph, lifecycle, toasts, cards, cardsSource(cards, names, title), shuffle)
        }
        Unit
    }
    val chip = @Composable { beside: Boolean -> SenderChip(filter, filter?.let(names::get), hidden = state.selecting || (filter != null && filter !in names), beside) { state.sheet = true } }
    // No player on this phone: the count and the chip only, as no Shuffle or Play could ever play.
    val header = @Composable { beside: Boolean ->
        if (graph.features.player) {
            ListHeader(count, pluralStringResource(Res.plurals.huddle_noun_cards, count), onShuffle = { play(true) }, onPlay = { play(false) }, songs = songs, besideSort = { if (beside) chip(true) })
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding).heightIn(min = LIST_HEADER_HEIGHT)) {
                CountLabel(count, pluralStringResource(Res.plurals.huddle_noun_cards, count))
                if (beside) chip(true)
            }
        }
    }
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = 8.dp.roundToPx()
        fun width(slot: String, content: @Composable () -> Unit) = subcompose(slot, content).maxOfOrNull { it.measure(loose).width } ?: 0
        val needed = width("count") { CountLabel(count, pluralStringResource(Res.plurals.huddle_noun_cards, count)) } + width("chip") { chip(true) } + gap * 3 +
            if (graph.features.player) {
                width("shuffle") { HeaderButton(glyph(Glyph.SHUFFLE), stringResource(Res.string.lib_shuffle), true, primary = false, label = false) {} } +
                    width("play") { HeaderButton(glyph(Glyph.PLAY_ARROW_FILL), stringResource(Res.string.lib_play), true, primary = true, label = false) {} }
            } else {
                0
            }
        val beside = needed <= constraints.maxWidth - 2 * ScreenPadding.roundToPx()
        val placeables = subcompose("header $beside") {
            if (beside) {
                header(true)
            } else {
                Column {
                    Box(Modifier.padding(start = ScreenPadding, end = ScreenPadding, top = 8.dp)) { chip(false) }
                    header(false)
                }
            }
        }.map { it.measure(constraints.copy(minHeight = 0)) }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(constraints.maxWidth, height) { placeables.forEach { it.placeRelative(0, 0) } }
    }
    if (notRead) CardsNotRead(Modifier.padding(horizontal = ScreenPadding)) { state.retry++ }
}

@Composable
fun CardsNotRead(modifier: Modifier = Modifier, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxWidth()) {
        Fact(glyph(Glyph.ERROR), stringResource(Res.string.huddle_cards_not_read), Modifier.weight(1f))
        LyrifyButton(stringResource(Res.string.retry_failed), onRetry, kind = ButtonKind.GHOST, compact = true)
    }
}

/**
 * [hidden] (while picking) keeps the chip's place, unseen, a tap doing nothing and a drag still scrolling, so the header
 * doesn't jump. Capped in width only [beside] the buttons, so on its own row a large font doesn't cut it.
 */
@Composable
private fun SenderChip(filter: String?, name: String?, hidden: Boolean, beside: Boolean, onOpen: () -> Unit) {
    val label = if (filter == null || name == null) stringResource(Res.string.camp_everyone) else name
    val described = stringResource(Res.string.huddle_cards_from, label)
    val gap = MaterialTheme.colorScheme.surfaceContainerHigh
    LyrifyChip(
        selected = false,
        onClick = if (hidden) ({}) else onOpen,
        role = Role.Button,
        modifier = Modifier
            .then(if (beside) Modifier.widthIn(max = 136.dp) else Modifier)
            .then(
                if (hidden) {
                    Modifier.alpha(0f).clearAndSetSemantics {}
                } else {
                    Modifier.clearAndSetSemantics {
                        contentDescription = described
                        role = Role.Button
                        onClick { onOpen(); true }
                    }
                },
            ),
        icon = if (filter == null || name == null) glyph(Glyph.GROUP) else null,
        chevron = true,
        leading = if (filter != null && name != null) ({ FriendFace(name, friendColor(filter), 24.dp, gap = gap, id = filter) }) else null,
    ) {
        Text(label, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal data class SenderRow(val id: String, val name: String, val cards: Int, val fresh: Int)

private const val SENDERS_FIND = 8

/** Friends here in the friends row's order, then past friends, the one who left last first. */
internal fun senderRows(cards: List<ReadCard>, order: List<Pair<String, String>>, past: List<Pair<String, String>>): Pair<List<SenderRow>, List<SenderRow>> {
    val by = cards.groupBy { it.friend }
    fun rows(of: List<Pair<String, String>>) = of.mapNotNull { (id, name) -> by[id]?.let { SenderRow(id, name, it.size, it.count { card -> !card.opened }) } }
    return rows(order) to rows(past)
}

@Composable
internal fun SenderSheet(filter: String?, total: Int?, fresh: Int, friends: List<SenderRow>, past: List<SenderRow>, failed: Boolean, onRetry: () -> Unit, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val find = TrackNames.normalize(query)
    fun matching(rows: List<SenderRow>) = if (find.isEmpty()) rows else rows.filter { TrackNames.normalize(it.name).contains(find) }
    val here = matching(friends)
    val gone = matching(past)
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp) {
        Text(stringResource(Res.string.huddle_cards_from_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        if (failed) CardsNotRead(onRetry = onRetry)
        if (friends.size + past.size > SENDERS_FIND) {
            LyrifySearchField(query, { query = it }, stringResource(Res.string.huddle_find_friend), Modifier.fillMaxWidth())
        }
        Column(Modifier.selectableGroup()) {
            val senders = pluralStringResource(Res.plurals.huddle_friends, friends.size + past.size, plainNumber((friends.size + past.size).toLong()))
            val line = total?.let { stringResource(Res.string.huddle_everyone_line, pluralStringResource(Res.plurals.huddle_cards_count, it, plainNumber(it.toLong())), senders) }
            SenderLine(null, stringResource(Res.string.camp_everyone), line, fresh, filter == null) { onPick(null) }
            here.forEach { row -> SenderLine(row.id, row.name, pluralStringResource(Res.plurals.huddle_cards_count, row.cards, plainNumber(row.cards.toLong())), row.fresh, filter == row.id) { onPick(row.id) } }
            if (gone.isNotEmpty()) {
                Text(stringResource(Res.string.huddle_past_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() })
                gone.forEach { row -> SenderLine(row.id, row.name, pluralStringResource(Res.plurals.huddle_cards_count, row.cards, plainNumber(row.cards.toLong())), row.fresh, filter == row.id) { onPick(row.id) } }
            }
        }
        if (here.isEmpty() && gone.isEmpty() && find.isNotEmpty()) {
            Text(stringResource(Res.string.songs_no_match), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
        }
    }
}

@Composable
private fun SenderLine(id: String?, name: String, line: String?, fresh: Int, chosen: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (chosen) brand.highlightContainer else Color.Transparent)
            .selectable(chosen, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 8.dp),
    ) {
        if (id == null) {
            Box(Modifier.size(36.dp).background(colors.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
                Icon(painterOf(glyph(Glyph.GROUP)), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        } else {
            FriendFace(name, friendColor(id), 36.dp, gap = LocalChromeColors.current.sheet, id = id)
        }
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, color = if (chosen) brand.onHighlightContainer else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(line, style = MaterialTheme.typography.bodySmall, color = if (chosen) brand.onHighlightContainer else colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (fresh > 0) NewMark(pluralStringResource(Res.plurals.huddle_new_count, fresh, plainNumber(fresh.toLong())))
            }
        }
        if (chosen) Icon(painterOf(glyph(Glyph.CHECK)), contentDescription = null, tint = brand.highlight, modifier = Modifier.size(22.dp))
    }
}

/** The sender sheet lists friends in the friends row's order, read once as the page opens. */
@Composable
fun SentToYouHosts(state: SentToYouState, huddle: HuddleState?, names: Map<String, String>) {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val title = stringResource(Res.string.huddle_title)
    val nav = LocalNavigator.current
    val camp = rememberCampView()
    val serverNow = rememberCamp().serverNow()
    val order = remember(huddle != null) {
        huddle?.let { now -> Clock.System.now().toEpochMilliseconds().let { at -> faceOrder(now, friendsNow(now, at, camp, serverNow ?: at)).map { it.friend.id to it.friend.shownName } } }
    }
    if (state.sheet && !state.selecting) {
        val read = state.everyone.shown
        val cards = read.orEmpty()
        val here = huddle?.friends.orEmpty().associate { it.id to it.shownName }
        val listed = order.orEmpty().filter { it.first in here } + huddle?.friends.orEmpty().filter { friend -> order.orEmpty().none { it.first == friend.id } }.map { it.id to it.shownName }
        val past = huddle?.past.orEmpty().sortedByDescending { it.leftAt }.map { it.id to it.name }
        val (friends, gone) = senderRows(cards, listed.map { (id, _) -> id to here.getValue(id) }, past)
        SenderSheet(
            state.filter,
            read?.size,
            cards.count { !it.opened },
            friends,
            gone,
            failed = state.everyone.failed,
            onRetry = { state.retry++ },
            onPick = { picked ->
                // Picks waiting for their read (after a turn of the phone) are of the sender they were made under.
                if (picked != state.filter) state.picked = null
                state.filter = picked
                state.sheet = false
            },
            onDismiss = { state.sheet = false },
        )
    }
    val play = { shuffle: Boolean ->
        val ready = state.read.matched
        val picked = state.picked
        if (ready != null && picked != null) {
            val by = ready.associateBy { it.id }
            val cards = picked.mapNotNull(by::get)
            state.picked = null
            playCards(graph, lifecycle, toasts, cards, cardsSource(cards, names, title), shuffle)
        }
        Unit
    }
    val playable = state.read.matched?.let { ready -> state.picked.orEmpty().toSet().let { picked -> ready.any { it.id in picked && it.songs.isNotEmpty() } } } == true
    val bar: @Composable () -> Unit = {
        GlassSurface(null, CircleShape, Modifier.fillMaxWidth().padding(horizontal = 12.dp), solid = true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(8.dp)) {
                LyrifyButton(stringResource(Res.string.lib_shuffle), { play(true) }, Modifier.weight(1f), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.SHUFFLE), enabled = playable)
                LyrifyButton(stringResource(Res.string.lib_play), { play(false) }, Modifier.weight(1f), icon = glyph(Glyph.PLAY_ARROW_FILL), enabled = playable)
            }
        }
    }
    val current by rememberUpdatedState(bar)
    // As Queues: a page hidden behind another keeps its picks, but not the bottom chrome.
    val selecting = state.selecting && LocalLayerHeaded.current
    DisposableEffect(selecting) {
        if (selecting) nav.selectionBar = { current() }
        onDispose { if (selecting) nav.selectionBar = null }
    }
}

@Composable
fun SentToYouSelectionBar(state: SentToYouState, under: Boolean, backdrop: GlassBackdrop) {
    val picked = state.picked.orEmpty()
    // While a later read runs, All acts on the sender's last one (picking starts only from a ready read).
    val ready = state.read.shown
    val pickedIds = remember(picked) { picked.toHashSet() }
    val all = ready != null && ready.isNotEmpty() && ready.all { it.id in pickedIds }
    // On the last read while one is read again too, so the Camp's cap line doesn't blink.
    val songs = remember(picked, ready) { ready?.associateBy { it.id }?.let { by -> songsOf(picked.mapNotNull(by::get)).size } ?: 0 }
    val cap = campSelectedCap(songs, campAdds(rememberCampView(), rememberHuddleState()?.self))
    SelectionTopBar(picked.size, all, under, backdrop, cap, onLeave = { state.picked = null }) {
        if (ready != null) state.picked = if (all) emptyList() else picked + ready.map { it.id }.filterNot { it in pickedIds }
    }
}

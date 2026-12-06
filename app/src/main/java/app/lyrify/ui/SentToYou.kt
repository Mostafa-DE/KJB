package app.lyrify.ui

import android.content.Context
import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Match
import app.lyrify.huddle.Received
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.lyrics.TrackNames
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ReadCard(val id: String, val friend: String, val opened: Boolean, val songs: List<Song>, val missing: List<CardSong> = emptyList())

internal data class ReadKey(val filter: String?, val written: Int, val matcher: CardMatcher?, val eligible: Set<String>, val retry: Int)

internal class CardsRead(val key: ReadKey, val cards: List<ReadCard>)

/** Only a [ready] read is acted on; a stale one of the same sender only shows its count meanwhile. */
internal data class CardsReadState(val result: CardsRead?, val ready: Boolean, private val filter: String?, val failed: Boolean = false) {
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
internal fun readCard(received: Received, matcher: CardMatcher?): ReadCard {
    val matches = matcher?.let { received.card.songs.map(it::match) }.orEmpty()
    return ReadCard(received.id, received.friend, received.opened, matches.mapNotNull { (it as? Match.Found)?.song }, received.card.songs.filterIndexed { at, _ -> matches.getOrNull(at) == Match.Missing })
}

/** Each song once, COMING as the card's own chip says. */
internal fun cardsNote(cards: List<ReadCard>, incoming: Map<String, IncomingFile>): Pair<Int, Int> {
    val (coming, skipped) = cards.flatMap { card -> card.missing.map { card.friend to it } }
        .partition { (friend, song) -> haveOf(Match.Missing, null, incoming.values.filter { it.friendId == friend && it.song == song }.maxByOrNull { it.at }?.stage) == Have.COMING }
    val on = coming.mapTo(HashSet()) { it.second }
    return skipped.map { it.second }.filterNot(on::contains).distinct().size to on.size
}

internal fun songsOf(cards: List<ReadCard>): List<Song> = cards.flatMap { it.songs }.distinctBy { it.path }

/** In the activity's scope ([lifecycle]), so the opened write and the note outlive the page. */
internal fun playCards(context: Context, lifecycle: LifecycleCoroutineScope, toasts: ToastState, resources: Resources, cards: List<ReadCard>, source: QueueSource, shuffle: Boolean) {
    val songs = songsOf(cards)
    if (songs.isEmpty()) return
    val playback = Lyrify.playback(context)
    val connection = PlayerGraph.connection(context)
    val before = connection.campPick.value
    if (shuffle) playback.shuffle(songs.map { it.ref }, source) else playback.play(songs.map { it.ref }, 0, source)
    // What the connection did, not a second look at the Camp, which may change in between: a tap held for its sheet is a new pick.
    val asked = connection.campPick.value.let { it != null && it !== before }
    val huddle = HuddleGraph.huddle(context)
    val (skipped, coming) = cardsNote(cards, HuddleGraph.files(context).cards.value)
    val note = listOfNotNull(
        resources.getQuantityString(R.plurals.huddle_cards_skipped, skipped, skipped).takeIf { skipped > 0 },
        resources.getQuantityString(R.plurals.huddle_cards_coming, coming, coming).takeIf { coming > 0 },
    ).joinToString(" ").ifEmpty { null }
    // Play and Shuffle both wait for the Camp's sheet while this phone's Camp plays: only a play or add it lets through
    // says the note and clears New, never a Cancel.
    if (asked) return connection.campPickAhead(note) { went -> huddle.opened(openedOnPlay(cards, went)) }
    lifecycle.launch {
        huddle.opened(openedOnPlay(cards, songs.map { it.ref }))
        note?.let { toasts.show(Toast(it, R.drawable.ic_info)) }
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
internal fun cardsSource(cards: List<ReadCard>, names: Map<String, String>, huddle: String): QueueSource {
    val sender = cards.filter { it.songs.isNotEmpty() }.map { it.friend }.distinct().singleOrNull()
    return QueueSource(SourceKind.HUDDLE, pickedSource("").key, sender?.let(names::get) ?: huddle)
}

internal class SentToYouState(
    filter: MutableState<String?>,
    picked: MutableState<List<String>?>,
    sheet: MutableState<Boolean>,
    seen: MutableState<Boolean>,
    retry: MutableIntState,
) {
    var filter by filter
    var picked by picked
    var sheet by sheet
    var seen by seen

    var retry by retry

    var pagesMissed by mutableStateOf(false)

    var read by mutableStateOf(CardsReadState(null, false, null))
        internal set

    var everyone by mutableStateOf(CardsReadState(null, false, null))
        internal set

    /** Picks restored after a turn of the phone wait for a read with cards, so All and the bar have cards to act on. */
    val selecting: Boolean get() = picked != null && read.shown?.isNotEmpty() == true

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

    fun pickOf(id: String): Int? = picked?.indexOf(id)?.takeIf { it >= 0 }?.plus(1)
}

@Composable
internal fun rememberSentToYou(names: Map<String, String>?, matcher: CardMatcher?): SentToYouState {
    val filter = rememberSaveable { mutableStateOf<String?>(null) }
    val picked = rememberSaveable(stateSaver = PickedCards) { mutableStateOf<List<String>?>(null) }
    val sheet = rememberSaveable { mutableStateOf(false) }
    val seen = rememberSaveable { mutableStateOf(false) }
    val retry = rememberSaveable { mutableIntStateOf(0) }
    val state = remember { SentToYouState(filter, picked, sheet, seen, retry) }
    val eligible = names?.keys
    val read = rememberCardsRead(state.filter, true, eligible, matcher, state.retry)
    val everyone = rememberCardsRead(null, state.sheet && state.filter != null, eligible, matcher, state.retry)
    state.read = read
    state.everyone = if (state.filter == null) read else everyone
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
internal fun SentToYouState.headed(rows: Int, cards: List<Received>?, list: LazyListState): Boolean =
    rows > 0 || emptyWaits(cards) || (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 && (filter != null || (seen && !(filter == null && cards?.isEmpty() == true))))

/** Numbers, never a card's id (text), so they can't clash with a card's key. */
internal const val SENT_HEADER_KEY: Int = -1
internal const val SENT_PAST_KEY: Int = -2

internal fun SentToYouState.notRead(cards: List<Received>?): Boolean =
    read.failed || (pagesMissed && cards?.isNotEmpty() != true)

/** The page never says there are no cards while the two reads disagree. */
internal fun SentToYouState.emptyWaits(cards: List<Received>?): Boolean =
    notRead(cards) || (cards?.isEmpty() == true && read.shown?.isNotEmpty() == true)

/**
 * A page read that fails reads as empty, so the list staying empty for [PAGE_MISSED_MS] while the whole read has cards
 * counts as not read. A local read takes milliseconds, so a new card's own re-read is never taken for it.
 */
@Composable
internal fun SentToYouState.PagesRead(cards: List<Received>?) {
    val missing = cards?.let { it.isEmpty() && read.shown?.isNotEmpty() == true }
    LaunchedEffect(missing) {
        if (missing == false) {
            pagesMissed = false
        } else if (missing == true && !pagesMissed) {
            delay(PAGE_MISSED_MS)
            pagesMissed = true
        }
    }
}

private const val PAGE_MISSED_MS = 1_000L

/** The chip sits beside the buttons when it fits, else on its own row above (a large font or a narrow phone). */
@Composable
internal fun SentToYouHeader(state: SentToYouState, rows: Int, names: Map<String, String>, notRead: Boolean) = Column {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val filter = state.filter
    val shown = state.read.shown
    val count = shown?.size ?: rows
    // A stale read may only count, never play.
    val matched = state.read.matched
    val playable = remember(matched) { matched?.let { songsOf(it).size } ?: 0 }
    val songs = if (state.selecting) 0 else playable
    val play = { shuffle: Boolean ->
        state.read.matched?.let { cards ->
            playCards(context, lifecycle, toasts, resources, cards, cardsSource(cards, names, resources.getString(R.string.huddle_title)), shuffle)
        }
        Unit
    }
    val chip = @Composable { beside: Boolean -> SenderChip(filter, filter?.let(names::get), hidden = state.selecting || (filter != null && filter !in names), beside) { state.sheet = true } }
    val header = @Composable { beside: Boolean ->
        ListHeader(count, R.plurals.huddle_noun_cards, onShuffle = { play(true) }, onPlay = { play(false) }, songs = songs, besideSort = { if (beside) chip(true) })
    }
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = 8.dp.roundToPx()
        fun width(slot: String, content: @Composable () -> Unit) = subcompose(slot, content).maxOfOrNull { it.measure(loose).width } ?: 0
        val needed = width("count") { CountLabel(count, R.plurals.huddle_noun_cards) } + width("chip") { chip(true) } + gap * 3 +
            width("shuffle") { HeaderButton(R.drawable.ic_shuffle, stringResource(R.string.lib_shuffle), true, primary = false, label = false) {} } +
            width("play") { HeaderButton(R.drawable.ic_play_arrow_fill, stringResource(R.string.lib_play), true, primary = true, label = false) {} }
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
private fun CardsNotRead(modifier: Modifier = Modifier, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxWidth()) {
        Fact(R.drawable.ic_error, stringResource(R.string.huddle_cards_not_read), Modifier.weight(1f))
        LyrifyButton(stringResource(R.string.retry_failed), onRetry, kind = ButtonKind.GHOST, compact = true)
    }
}

/**
 * [hidden] (while picking) keeps the chip's place, unseen, a tap doing nothing and a drag still scrolling, so the header
 * doesn't jump. Capped in width only [beside] the buttons, so on its own row a large font doesn't cut it.
 */
@Composable
private fun SenderChip(filter: String?, name: String?, hidden: Boolean, beside: Boolean, onOpen: () -> Unit) {
    val label = if (filter == null || name == null) stringResource(R.string.camp_everyone) else name
    val described = stringResource(R.string.huddle_cards_from, label)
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
        icon = if (filter == null || name == null) R.drawable.ic_group else null,
        chevron = true,
        leading = if (filter != null && name != null) ({ FriendFace(name, friendColor(filter), 24.dp, gap = gap, id = filter) }) else null,
    ) {
        Text(label, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal data class SenderRow(val id: String, val name: String, val cards: Int, val fresh: Int)

private const val SENDERS_SHOWN = 50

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
    var limit by rememberSaveable(query) { mutableIntStateOf(SENDERS_SHOWN) }
    val find = TrackNames.normalize(query)
    fun matching(rows: List<SenderRow>) = if (find.isEmpty()) rows else rows.filter { TrackNames.normalize(it.name).contains(find) }
    val here = matching(friends)
    val gone = matching(past)
    val shownHere = here.take(limit)
    val shownGone = gone.take((limit - shownHere.size).coerceAtLeast(0))
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp) {
        Text(stringResource(R.string.huddle_cards_from_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        if (failed) CardsNotRead(onRetry = onRetry)
        if (friends.size + past.size > SENDERS_FIND) {
            LyrifySearchField(query, { query = it }, stringResource(R.string.huddle_find_friend), Modifier.fillMaxWidth())
        }
        Column(Modifier.selectableGroup()) {
            val senders = pluralStringResource(R.plurals.huddle_friends, friends.size + past.size, friends.size + past.size)
            val line = total?.let { stringResource(R.string.huddle_everyone_line, pluralStringResource(R.plurals.huddle_cards_count, it, it), senders) }
            SenderLine(null, stringResource(R.string.camp_everyone), line, fresh, filter == null) { onPick(null) }
            shownHere.forEach { row -> SenderLine(row.id, row.name, pluralStringResource(R.plurals.huddle_cards_count, row.cards, row.cards), row.fresh, filter == row.id) { onPick(row.id) } }
            if (shownGone.isNotEmpty()) {
                Text(stringResource(R.string.huddle_past_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() })
                shownGone.forEach { row -> SenderLine(row.id, row.name, pluralStringResource(R.plurals.huddle_cards_count, row.cards, row.cards), row.fresh, filter == row.id) { onPick(row.id) } }
            }
        }
        if (here.isEmpty() && gone.isEmpty() && find.isNotEmpty()) {
            Text(stringResource(R.string.songs_no_match), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
        }
        if (here.size + gone.size > limit) {
            LyrifyButton(stringResource(R.string.huddle_show_more), { limit += SENDERS_SHOWN }, Modifier.fillMaxWidth(), kind = ButtonKind.GHOST)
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
                Icon(painterResource(R.drawable.ic_group), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        } else {
            FriendFace(name, friendColor(id), 36.dp, gap = LocalChromeColors.current.sheet, id = id)
        }
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, color = if (chosen) brand.onHighlightContainer else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(line, style = MaterialTheme.typography.bodySmall, color = if (chosen) brand.onHighlightContainer else colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (fresh > 0) NewMark(pluralStringResource(R.plurals.huddle_new_count, fresh, fresh))
            }
        }
        if (chosen) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = brand.highlight, modifier = Modifier.size(22.dp))
    }
}

/** The sender sheet lists friends in the friends row's order, read once as the page opens. */
@Composable
internal fun SentToYouHosts(state: SentToYouState, huddle: HuddleState?, names: Map<String, String>) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val nav = LocalNavigator.current
    val camp = rememberCampView()
    val serverNow = rememberCamp().serverNow()
    val order = remember(huddle != null) {
        huddle?.let { now -> System.currentTimeMillis().let { at -> faceOrder(now, friendsNow(now, at, camp, serverNow ?: at)).map { it.friend.id to it.friend.shownName } } }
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
            playCards(context, lifecycle, toasts, resources, cards, cardsSource(cards, names, resources.getString(R.string.huddle_title)), shuffle)
        }
        Unit
    }
    val playable = state.read.matched?.let { ready -> state.picked.orEmpty().toSet().let { picked -> ready.any { it.id in picked && it.songs.isNotEmpty() } } } == true
    val bar: @Composable () -> Unit = {
        GlassSurface(null, CircleShape, Modifier.fillMaxWidth().padding(horizontal = 12.dp), solid = true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(8.dp)) {
                LyrifyButton(stringResource(R.string.lib_shuffle), { play(true) }, Modifier.weight(1f), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_shuffle, enabled = playable)
                LyrifyButton(stringResource(R.string.lib_play), { play(false) }, Modifier.weight(1f), icon = R.drawable.ic_play_arrow_fill, enabled = playable)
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
internal fun SentToYouSelectionBar(state: SentToYouState, under: Boolean, backdrop: GlassBackdrop) {
    val picked = state.picked.orEmpty()
    // While a later read runs, All acts on the sender's last one (picking starts only from a ready read).
    val ready = state.read.shown
    val pickedIds = remember(picked) { picked.toHashSet() }
    val all = ready != null && ready.isNotEmpty() && ready.all { it.id in pickedIds }
    val matched = state.read.matched
    val songs = remember(picked, matched) { matched?.associateBy { it.id }?.let { by -> songsOf(picked.mapNotNull(by::get)).size } ?: 0 }
    val cap = campSelectedCap(songs, campAdds(rememberCampView(), rememberHuddleState()?.self))
    SelectionTopBar(picked.size, all, under, backdrop, cap, onLeave = { state.picked = null }) {
        if (ready != null) state.picked = if (all) emptyList() else picked + ready.map { it.id }.filterNot { it in pickedIds }
    }
}

@Composable
internal fun Modifier.cardPicking(onHold: (() -> Unit)?, onPick: (() -> Unit)?, pick: Int?, onOpen: () -> Unit): Modifier {
    val hold = stringResource(R.string.lib_select)
    val tap = combinedClickable(role = if (onPick == null) Role.Button else null, onLongClickLabel = if (onHold != null) hold else null, onLongClick = onHold, onClick = onPick ?: onOpen)
    return if (onPick == null) tap else tap.semantics { selected = pick != null }
}

/** Unseen by TalkBack: the card says whether it is picked. */
@Composable
internal fun PickMark(pick: Int?) {
    val brand = LocalBrandColors.current
    Box(Modifier.size(48.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (pick == null) {
            Box(Modifier.size(28.dp).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape))
        } else {
            Box(Modifier.heightIn(min = 28.dp).widthIn(min = 28.dp).background(brand.highlight, CircleShape).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text(formatCount(pick), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold).tabular(), color = brand.onHighlight, maxLines = 1)
            }
        }
    }
}

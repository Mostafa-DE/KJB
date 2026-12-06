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
import androidx.compose.ui.semantics.stateDescription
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
import app.lyrify.lyrics.TrackNames
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.pickedSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Sent to you's filter by sender and its playing of several cards at once (the page's View all, CardsPage): the sender
 * chip in its list header and the sheet it opens, picking cards as Queues picks queues, and what Play and Shuffle play.
 */

/** A card of a whole read: who sent it, whether it was opened, its songs that play here in card order, and those not in this library. */
internal data class ReadCard(val id: String, val friend: String, val opened: Boolean, val songs: List<Song>, val missing: List<CardSong> = emptyList())

/**
 * What a whole read was read for: the sender (null: everyone), the cards' writes, the matcher, whose cards are listed and
 * how many times Retry was asked.
 */
internal data class ReadKey(val filter: String?, val written: Int, val matcher: CardMatcher?, val eligible: Set<String>, val retry: Int)

/** A whole read's result, the newest card first, with the [key] it was read for. */
internal class CardsRead(val key: ReadKey, val cards: List<ReadCard>)

/**
 * The latest whole read ([result], maybe of other inputs, or none yet), whether it is [ready] (read for the inputs as they
 * are now) and whether the read for them [failed]. Only a ready one is acted on; a stale one of the same sender only shows
 * its count meanwhile.
 */
internal data class CardsReadState(val result: CardsRead?, val ready: Boolean, private val filter: String?, val failed: Boolean = false) {
    /** The cards a ready read found, else null. */
    val cards: List<ReadCard>? get() = result?.takeIf { ready }?.cards

    /**
     * The cards a ready read found and matched in this library, else null: what Play and Shuffle act on. Cards and senders
     * are read without the matcher (null until the library is read), their songs only once it is there.
     */
    val matched: List<ReadCard>? get() = cards?.takeIf { result?.key?.matcher != null }

    /** The cards to show numbers of: ready, else a stale read of the same sender, else null. */
    val shown: List<ReadCard>? get() = result?.takeIf { ready || it.key.filter == filter }?.cards
}

/**
 * Every card [filter] sent (null: everyone), kept on the phone, matched in this library by [matcher] off the main thread,
 * of the friends in [eligible] (null until Huddle is read). Read while [enabled], again on every card written, every new
 * matcher and every Retry ([retry]). A read that fails keeps the last result, so nothing is pruned on it, and is said
 * [CardsReadState.failed] until a read works, through a Retry's own read too.
 */
@Composable
internal fun rememberCardsRead(filter: String?, enabled: Boolean, eligible: Set<String>?, matcher: CardMatcher?, retry: Int): CardsReadState {
    val huddle = rememberHuddle()
    val written by huddle.cardsWritten.collectAsStateWithLifecycle()
    val key = eligible?.let { ReadKey(filter, written, matcher, it, retry) }
    var last by remember { mutableStateOf<CardsRead?>(null) }
    // The sender whose read failed, until a read of theirs works (a Retry's own read too); another sender's is not theirs.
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
 * [received] as a whole read keeps it: its songs found here play, a Maybe answered yes among them (the matcher keeps the
 * answer); a Maybe not answered yet neither plays nor counts as missing, as its card still asks.
 */
internal fun readCard(received: Received, matcher: CardMatcher?): ReadCard {
    val matches = matcher?.let { received.card.songs.map(it::match) }.orEmpty()
    return ReadCard(received.id, received.friend, received.opened, matches.mapNotNull { (it as? Match.Found)?.song }, received.card.songs.filterIndexed { at, _ -> matches.getOrNull(at) == Match.Missing })
}

/**
 * How many songs of [cards] did not play, each song once: not in this library, and still on their way from the friend as
 * the card's chip says ([haveOf] COMING, by the newest of [incoming]'s files). None while the Camp's sheet asks first
 * ([campAsked]), as it may never play them.
 */
internal fun cardsNote(cards: List<ReadCard>, incoming: Map<String, IncomingFile>, campAsked: Boolean): Pair<Int, Int> {
    if (campAsked) return 0 to 0
    val (coming, skipped) = cards.flatMap { card -> card.missing.map { card.friend to it } }
        .partition { (friend, song) -> haveOf(Match.Missing, null, incoming.values.filter { it.friendId == friend && it.song == song }.maxByOrNull { it.at }?.stage) == Have.COMING }
    val on = coming.mapTo(HashSet()) { it.second }
    return skipped.map { it.second }.filterNot(on::contains).distinct().size to on.size
}

/** The playable songs of [cards] in their order, each once (the first card that has it). */
internal fun songsOf(cards: List<ReadCard>): List<Song> = cards.flatMap { it.songs }.distinctBy { it.path }

/**
 * Plays [cards] in their order through the app's Play or Shuffle, as [source]: the songs found here, each once. Picked
 * cards ([picked], a selection's) that play are marked opened, as opening one's sheet does ([openedOnPlay]); the header's
 * Play and Shuffle leave New as it is. The songs that did not play are said in a message. Both in the activity's
 * scope ([lifecycle]), so they outlive the page.
 */
internal fun playCards(context: Context, lifecycle: LifecycleCoroutineScope, toasts: ToastState, resources: Resources, cards: List<ReadCard>, source: QueueSource, shuffle: Boolean, picked: Boolean) {
    val songs = songsOf(cards)
    if (songs.isEmpty()) return
    val playback = Lyrify.playback(context)
    // Play and Shuffle both wait for the Camp's sheet while this phone's Camp plays, and it may never play them.
    val asked = campAsks(HuddleGraph.camp(context).view.value, source)
    if (shuffle) playback.shuffle(songs.map { it.ref }, source) else playback.play(songs.map { it.ref }, 0, source)
    val opened = openedOnPlay(cards, picked, asked)
    val (skipped, coming) = cardsNote(cards, HuddleGraph.files(context).cards.value, asked)
    val note = listOfNotNull(
        resources.getQuantityString(R.plurals.huddle_cards_skipped, skipped, skipped).takeIf { skipped > 0 },
        resources.getQuantityString(R.plurals.huddle_cards_coming, coming, coming).takeIf { coming > 0 },
    ).joinToString(" ")
    lifecycle.launch {
        if (opened.isNotEmpty()) HuddleGraph.huddle(context).opened(opened)
        if (note.isNotEmpty()) toasts.show(Toast(note, R.drawable.ic_info))
    }
}

/**
 * The cards of [cards] marked opened when they play: only a selection's ([picked]), and only those with a song that plays
 * and not opened yet; none when the Camp's sheet takes the tap ([campAsked]), which may never play them.
 */
internal fun openedOnPlay(cards: List<ReadCard>, picked: Boolean, campAsked: Boolean): List<String> =
    if (!picked || campAsked) emptyList() else cards.filter { it.songs.isNotEmpty() && !it.opened }.map { it.id }

/**
 * What Sent to you's cards play as: always a friend's card ([SourceKind.HUDDLE], so Insights counts it as Huddle),
 * "From <name>" when every card that plays is one friend's ([names]), else "From Huddle" ([huddle]). Always under a
 * selection's key, never read as playing along with a friend, so Add to the Camp takes all their songs ([campPickSongs]).
 */
internal fun cardsSource(cards: List<ReadCard>, names: Map<String, String>, huddle: String): QueueSource {
    val sender = cards.filter { it.songs.isNotEmpty() }.map { it.friend }.distinct().singleOrNull()
    return QueueSource(SourceKind.HUDDLE, pickedSource("").key, sender?.let(names::get) ?: huddle)
}

/**
 * Sent to you's own state: the sender shown ([filter], null for everyone), the cards picked in order ([picked], null while
 * not picking), whether the sender sheet is open, whether any card was seen on this visit, and the whole reads.
 */
internal class SentToYouState(
    filter: MutableState<String?>,
    picked: MutableState<List<String>?>,
    sheet: MutableState<Boolean>,
    seen: MutableState<Boolean>,
    retry: MutableState<Int>,
) {
    var filter by filter
    var picked by picked
    var sheet by sheet
    var seen by seen

    /** How many times Retry was asked: the reads and the page's list read again on each (kept, so is the list's place). */
    var retry by retry

    /** The page's list has stayed empty while the sender's ready whole read has cards ([pagesRead]): its read failed. */
    var pagesMissed by mutableStateOf(false)

    /** The whole read of [filter]'s cards. */
    var read by mutableStateOf(CardsReadState(null, false, null))
        internal set

    /** The whole read of everyone's cards: the sheet's numbers. */
    var everyone by mutableStateOf(CardsReadState(null, false, null))
        internal set

    /**
     * Picking, and shown so: picks restored after a turn of the phone wait, kept, for a read of the sender's with cards (Huddle
     * read first), so All and the bar always have cards to act on.
     */
    val selecting: Boolean get() = picked != null && read.shown?.isNotEmpty() == true

    /** [id] picked, or no longer. */
    fun toggle(id: String) {
        val now = picked ?: return
        picked = if (id in now) now - id else now + id
    }

    /**
     * Whether the Select button and touch and hold are offered: a whole read of the sender's has cards (ready, or their last
     * while it is read again, so they don't blink on each card written). Picking itself starts only on a ready one
     * ([startPicking]), so All always acts on the cards as they are.
     */
    val canPick: Boolean get() = read.shown?.isNotEmpty() == true && !read.failed

    /** Starts picking, with [id] picked first when given (touch and hold). */
    fun startPicking(id: String? = null) {
        if (read.cards?.isNotEmpty() == true && picked == null) picked = listOfNotNull(id)
    }

    /** Where [id] is in the pick order, from 1; null when not picked. */
    fun pickOf(id: String): Int? = picked?.indexOf(id)?.takeIf { it >= 0 }?.plus(1)
}

/**
 * Sent to you's state ([SentToYouState]) for the friends whose cards are listed ([names], null until Huddle is read):
 * kept across a turn of the phone. A sender gone with their history, or with no card left, goes back to everyone; cards
 * no longer there leave the selection once a read says so.
 */
@Composable
internal fun rememberSentToYou(names: Map<String, String>?, matcher: CardMatcher?): SentToYouState {
    val filter = rememberSaveable { mutableStateOf<String?>(null) }
    val picked = rememberSaveable(stateSaver = PickedCards) { mutableStateOf<List<String>?>(null) }
    val sheet = rememberSaveable { mutableStateOf(false) }
    val seen = rememberSaveable { mutableStateOf(false) }
    val retry = rememberSaveable { mutableStateOf(0) }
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

/** Picked cards in order: up to [SAVED_SONGS_MAX] in the saved state, more in memory only, as a song selection keeps. */
private val PickedCards: Saver<List<String>?, Any> = run {
    val large = HeldPicks()
    Saver(
        save = { picked -> picked?.let { if (it.size <= SAVED_SONGS_MAX) ArrayList(it) else large.keep(it) } },
        restore = { saved -> if (saved is Long) large.find(saved) else (saved as List<*>).filterIsInstance<String>() },
    )
}

/** The latest picks too many to save, held in memory under a key the saved state keeps (as SongActions' InMemory). Main thread only. */
private class HeldPicks {
    private var held: Pair<Long, List<String>>? = null
    private var keys = 0L

    fun keep(value: List<String>): Long = (++keys).also { held = it to value }

    fun find(key: Long): List<String>? = held?.takeIf { it.first == key }?.second
}

/**
 * Whether Sent to you shows its header: with cards, a sender picked, cards that could not be read or whose two reads
 * disagree (its chip, and its Retry under it, stay), or cards seen on this visit, but not once none are left.
 */
internal fun SentToYouState.headed(rows: Int, cards: List<Received>?, list: LazyListState): Boolean =
    rows > 0 || emptyWaits(cards) || (atTop(list) && (filter != null || (seen && !(filter == null && cards?.isEmpty() == true))))

/**
 * Whether [list] is at its top: before its rows come, the header is added only then, so a list coming back scrolled
 * after a turn of the phone keeps its place (a lone header would take it to the top). A read that failed shows its Retry
 * whatever the place.
 */
private fun atTop(list: LazyListState): Boolean = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0

/** The header's and the past friend's note's keys in Sent to you's list: numbers, never a card's id (text). */
internal const val SENT_HEADER_KEY: Int = -1
internal const val SENT_PAST_KEY: Int = -2

/**
 * Whether the cards could not be read: the whole read failed, or the page's list came back empty while the whole read
 * found cards (its read failed). Said with Retry, and the page never says there are no cards meanwhile.
 */
internal fun SentToYouState.notRead(cards: List<Received>?): Boolean =
    read.failed || (pagesMissed && cards?.isNotEmpty() != true)

/**
 * Whether the page's empty state waits: the cards could not be read, or the page's list is empty while a whole read of
 * the sender's has cards (the two disagree until one of them is read again), so it never says there are none meanwhile.
 */
internal fun SentToYouState.emptyWaits(cards: List<Received>?): Boolean =
    notRead(cards) || (cards?.isEmpty() == true && read.shown?.isNotEmpty() == true)

/**
 * Watches the page's list ([cards]) against the sender's whole read: empty for [PAGE_MISSED_MS] while a whole read of the
 * sender's has cards, its read failed (a local read takes milliseconds, so a new card's own re-read is never mistaken
 * for it). Said until the two agree again, through a Retry's own reads too.
 */
@Composable
internal fun SentToYouState.pagesRead(cards: List<Received>?) {
    // Unknown while the list is read again (a Retry's own read): as it was.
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

/** How long the page's list may stay empty while the whole read has cards before it counts as not read. */
private const val PAGE_MISSED_MS = 1_000L

/**
 * Sent to you's list header ([ListHeader]): how many cards, Shuffle and Play of the sender's cards, the newest first, and
 * the sender chip. The chip sits beside them when it fits, else on its own row above. While picking, Shuffle and Play
 * are off (the bar's are the ones) and the chip keeps its place, unseen.
 */
@Composable
internal fun SentToYouHeader(state: SentToYouState, rows: Int, names: Map<String, String>, notRead: Boolean) = Column {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val filter = state.filter
    val shown = state.read.shown
    val count = shown?.size ?: rows
    // Shuffle and Play only on a read for things as they are now (a stale one may only count).
    val matched = state.read.matched
    val playable = remember(matched) { matched?.let { songsOf(it).size } ?: 0 }
    val songs = if (state.selecting) 0 else playable
    val play = { shuffle: Boolean ->
        state.read.matched?.let { cards ->
            playCards(context, lifecycle, toasts, resources, cards, cardsSource(cards, names, resources.getString(R.string.huddle_title)), shuffle, picked = false)
        }
        Unit
    }
    val chip = @Composable { SenderChip(filter, filter?.let(names::get), hidden = state.selecting || (filter != null && filter !in names)) { state.sheet = true } }
    val header = @Composable { beside: Boolean ->
        ListHeader(count, R.plurals.huddle_noun_cards, onShuffle = { play(true) }, onPlay = { play(false) }, songs = songs, besideSort = { if (beside) chip() })
    }
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = 8.dp.roundToPx()
        fun width(slot: String, content: @Composable () -> Unit) = subcompose(slot, content).maxOfOrNull { it.measure(loose).width } ?: 0
        val needed = width("count") { HeaderCount(count) } + width("chip", chip) + gap * 3 +
            width("shuffle") { HeaderButton(R.drawable.ic_shuffle, stringResource(R.string.lib_shuffle), true, primary = false, label = false) {} } +
            width("play") { HeaderButton(R.drawable.ic_play_arrow_fill, stringResource(R.string.lib_play), true, primary = true, label = false) {} }
        val beside = needed <= constraints.maxWidth - 2 * ScreenPadding.roundToPx()
        val placeables = subcompose("header $beside") {
            if (beside) {
                header(true)
            } else {
                Column {
                    Box(Modifier.padding(start = ScreenPadding, end = ScreenPadding, top = 8.dp)) { chip() }
                    header(false)
                }
            }
        }.map { it.measure(constraints.copy(minHeight = 0)) }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(constraints.maxWidth, height) { placeables.forEach { it.placeRelative(0, 0) } }
    }
    if (notRead) CardsNotRead(Modifier.padding(horizontal = ScreenPadding)) { state.retry++ }
}

/** The cards could not be read: said, with Retry, until a read works (the header's and the sheet's). */
@Composable
private fun CardsNotRead(modifier: Modifier = Modifier, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier.fillMaxWidth()) {
        Fact(R.drawable.ic_error, stringResource(R.string.huddle_cards_not_read), Modifier.weight(1f))
        LyrifyButton(stringResource(R.string.retry_failed), onRetry, kind = ButtonKind.GHOST, compact = true)
    }
}

/** The list header's count as [ListHeader] sets it, measured only: its number over its word. */
@Composable
private fun HeaderCount(count: Int) {
    Column {
        Text(formatCount(count), style = display(19, 22, -0.01).tabular(), maxLines = 1)
        Text(pluralStringResource(R.plurals.huddle_noun_cards, count), style = MaterialTheme.typography.bodySmall, maxLines = 1)
    }
}

/**
 * The sender chip: "Everyone", or the friend [filter]'s face and [name]; a tap opens the sheet of senders. [hidden] keeps
 * its place unseen and silent, doing nothing (while picking).
 */
@Composable
private fun SenderChip(filter: String?, name: String?, hidden: Boolean, onOpen: () -> Unit) {
    val label = if (filter == null || name == null) stringResource(R.string.huddle_everyone) else name
    val described = stringResource(R.string.huddle_cards_from, label)
    val gap = MaterialTheme.colorScheme.surfaceContainerHigh
    LyrifyChip(
        selected = false,
        onClick = if (hidden) ({}) else onOpen,
        role = Role.Button,
        modifier = Modifier
            .widthIn(max = 136.dp)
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

/** A sender in the sheet: their [name], how many [cards] they sent, how many are [fresh] (not opened), past or not. */
internal data class SenderRow(val id: String, val name: String, val cards: Int, val fresh: Int)

/** Sender rows shown at first, and added by each Show more, as the merge sheet bounds its rows. */
private const val SENDERS_SHOWN = 50

/** The sheet's find field shows past this many senders. */
private const val SENDERS_FIND = 8

/**
 * The senders the sheet lists, from everyone's whole read ([cards]): friends here who sent a card in [order] (the friends
 * row's, [faceOrder]), then [past] friends who did, the one who left last first.
 */
internal fun senderRows(cards: List<ReadCard>, order: List<Pair<String, String>>, past: List<Pair<String, String>>): Pair<List<SenderRow>, List<SenderRow>> {
    val by = cards.groupBy { it.friend }
    fun rows(of: List<Pair<String, String>>) = of.mapNotNull { (id, name) -> by[id]?.let { SenderRow(id, name, it.size, it.count { card -> !card.opened }) } }
    return rows(order) to rows(past)
}

/**
 * "Show cards from": Everyone, then each friend who sent a card ([friends], the friends row's order), then [past] friends,
 * each with how many cards and how many are new; the one shown ([filter]) ticked. A find field past [SENDERS_FIND] senders;
 * [SENDERS_SHOWN] rows at first, more with Show more. Picking one shows their cards.
 */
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
            SenderLine(null, stringResource(R.string.huddle_everyone), line, fresh, filter == null) { onPick(null) }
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

/** A sender's row, as Leave the Camp's pick of a friend: face (or everyone's icon), name, its line and New, ticked when [chosen]. */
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
                if (fresh > 0) {
                    Text(
                        pluralStringResource(R.plurals.huddle_new_count, fresh, fresh).uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = brand.onHighlight,
                        maxLines = 1,
                        modifier = Modifier.background(brand.highlight, RoundedCornerShape(9.dp)).padding(horizontal = 7.dp, vertical = 1.dp),
                    )
                }
            }
        }
        if (chosen) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = brand.highlight, modifier = Modifier.size(22.dp))
    }
}

/**
 * The sheet of senders and the selection's bar, for Sent to you ([state]): the sheet lists friends here in the friends
 * row's order ([HuddleState], read once as the page opens) and past friends; the bar plays the picked cards in pick order.
 */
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
            playCards(context, lifecycle, toasts, resources, cards, cardsSource(cards, names, resources.getString(R.string.huddle_title)), shuffle, picked = true)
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

/**
 * Sent to you's top bar while picking: how many cards are picked, Leave, and All, which picks the sender's cards not yet
 * picked, the newest first, after those picked (or, all picked, none).
 */
@Composable
internal fun SentToYouSelectionBar(state: SentToYouState, under: Boolean, backdrop: GlassBackdrop) {
    val picked = state.picked.orEmpty()
    // While a later read runs, All acts on the sender's last one (picking starts only from a ready read).
    val ready = state.read.shown
    val pickedIds = remember(picked) { picked.toHashSet() }
    val all = ready != null && ready.isNotEmpty() && ready.all { it.id in pickedIds }
    SelectionTopBar(picked.size, all, under, backdrop, onLeave = { state.picked = null }) {
        if (ready != null) state.picked = if (all) emptyList() else picked + ready.map { it.id }.filterNot { it in pickedIds }
    }
}

/**
 * A postcard's tap and hold on Sent to you ([Postcard]): held, [onHold] starts picking; while picking ([onPick] not null) a
 * tap picks it or no longer, and TalkBack says whether it is picked ([pick], its place in the pick order); else a tap opens
 * it ([onOpen]).
 */
@Composable
internal fun cardPicking(onHold: (() -> Unit)?, onPick: (() -> Unit)?, pick: Int?, onOpen: () -> Unit): Modifier {
    val hold = stringResource(R.string.lib_select)
    val state = if (pick != null) stringResource(R.string.huddle_picked, pick) else stringResource(R.string.huddle_not_picked)
    val tap = Modifier.combinedClickable(role = if (onPick == null) Role.Button else null, onLongClickLabel = if (onHold != null) hold else null, onLongClick = onHold, onClick = onPick ?: onOpen)
    return if (onPick == null) tap else tap.semantics {
        selected = pick != null
        stateDescription = state
    }
}

/**
 * In a postcard's play button's place while picking: an empty ring, or a coral disc with [pick], the card's place in the
 * pick order. Unseen by TalkBack (the card says it).
 */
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

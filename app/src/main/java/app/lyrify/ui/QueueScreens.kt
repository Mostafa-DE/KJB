package app.lyrify.ui

import androidx.compose.ui.semantics.selected
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.Crossfade
import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.huddle.CampPhase
import app.lyrify.library.Library
import app.lyrify.library.displayTitle
import app.lyrify.player.PlayNextTo
import app.lyrify.player.PlayerConnection
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.ShuffleStep
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.Undo
import app.lyrify.player.campCopy
import app.lyrify.player.pickedSource
import app.lyrify.player.queueLabel
import app.lyrify.player.queueLabels
import app.lyrify.player.sourceLabel
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.DockTab
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Queues (P1, QF3): the Queue sheet from the player, the Queues page (the queue playing, then Recent; no Saved part
// since the user's first day with 3.0.0), and a queue's own page. Both open with the song here in view, the page under
// its pinned buttons; a queue's list reorders by dragging its handle and loses a song by a swipe to the start; "Remove
// from queue" is the visible twin.

/** Queues (the queue playing, then Recent), or one queue's page; [root]: Queues as the bar's own item (KJB 3.1). */
@Composable
fun QueuePage(page: Page.QueuePages, root: Boolean = false) {
    when (page) {
        Page.Queues -> QueuesPage(root)
        is Page.Queue -> OneQueuePage(page.id)
    }
}

/**
 * The first row a queue's list (the Queue sheet's, a queue's page's) shows as it opens, so the song at [index] is in
 * view with the song before it above it; while it is among the first two, the list opens at its top, its [head] rows
 * (those above the songs) showing.
 */
fun firstShown(index: Int, head: Int): Int = if (index <= 1) 0 else head + index - 1

/** A queue page's list: its head (row 0), then Resume and Play from start (row 1, pinned), then its songs. */
private const val BUTTONS_ROW = 1

/**
 * How a queue page's head shows with its list at [firstIndex] (the first row shown) and [firstOffset] px into it:
 * [folded] once the head (name, size, place) has scrolled away, the top bar naming the queue instead; [edge] while
 * songs run under the pinned buttons, which then show a hairline under them.
 */
data class QueueHeadFold(val folded: Boolean, val edge: Boolean)

fun queueHeadFold(firstIndex: Int, firstOffset: Int): QueueHeadFold =
    QueueHeadFold(folded = firstIndex >= BUTTONS_ROW, edge = firstIndex > BUTTONS_ROW || (firstIndex == BUTTONS_ROW && firstOffset > 0))

/**
 * The row a queue's page opens at, as before 3.1 (the user's ask once the buttons were pinned): the song here (the song
 * playing while it is the queue playing, [live], else the song it stopped at) in view with the song before it as the
 * first row, which [queuePageLift] then brings out from under the pinned buttons; while the song is among the first
 * two, or there is none, the page's top, its head showing.
 */
fun queuePageOpening(queue: Queue, live: PlayerUi?): Int {
    val index = hereIndex(queue, live)
    return if (index in queue.items.indices) firstShown(index, head = BUTTONS_ROW + 1) else 0
}

/**
 * How far back a queue page's list moves once laid out at its opening row ([queuePageOpening]), in px (negative: on):
 * so the song before the song here (its top at [before]) sits right under the pinned buttons, [buttons] tall, but never
 * so far that the song here, from [hereTop] to [hereEnd], goes past the list's [end]; in a window too short for the
 * buttons and the song here whole, the song here goes right under the buttons.
 */
fun queuePageLift(buttons: Int, before: Int, hereTop: Int, hereEnd: Int, end: Int): Int =
    (buttons - before).coerceAtMost(end - hereEnd).coerceAtLeast(buttons - hereTop)

/**
 * Brings a queue page's [list] to its [opening] row ([queuePageOpening]) and, once that row is laid out and the pinned
 * buttons measured ([buttons], px), moves it as [queuePageLift] says. When the song here is not laid out at all (the
 * song before taller than the window), the song here goes right under the buttons.
 */
internal suspend fun openQueuePage(list: LazyListState, opening: Int, buttons: () -> Int) {
    if (list.firstVisibleItemIndex != opening) list.scrollToItem(opening)
    val layout = snapshotFlow { list.layoutInfo.takeIf { info -> buttons() > 0 && info.visibleItemsInfo.any { it.index == opening } } }.filterNotNull().first()
    val before = layout.visibleItemsInfo.first { it.index == opening }
    val here = layout.visibleItemsInfo.firstOrNull { it.index == opening + 1 }
    if (here == null) {
        list.scrollToItem(opening + 1)
        list.scrollBy(-buttons().toFloat())
    } else {
        list.scrollBy(-queuePageLift(buttons(), before.offset, here.offset, here.offset + here.size, layout.viewportEndOffset - layout.afterContentPadding).toFloat())
    }
}

/** Where [queue] is: at the song playing while it is the queue playing ([ui]), else at the song it stopped at. */
private fun hereIndex(queue: Queue, ui: PlayerUi?): Int = ui?.takeIf { it.queue.id == queue.id }?.queue?.index ?: queue.index

/** "Song 4 of 12 · 1:42": where a queue is, for the queue playing at the live [ui] position. */
private fun place(context: Context, queue: Queue, ui: PlayerUi?): String {
    val live = ui?.takeIf { it.queue.id == queue.id }
    val position = live?.positionAt(SystemClock.elapsedRealtime()) ?: queue.positionMs
    return context.getString(R.string.queue_place, hereIndex(queue, ui) + 1, queue.items.size, clock(position))
}

/** A queue's name without its kind, the default name of a playlist saved from it ("Harbour Glass"). */
private fun plainName(context: Context, queue: Queue): String =
    queue.name ?: queue.source.name.takeIf { it.isNotBlank() && queue.source.kind != SourceKind.PICKED } ?: sourceLabel(context, queue.source, queue.items.size)

/**
 * The Queues page: the queue playing, then the pinned queues and Recent ([QueuesList]); each opens the queue's page. As
 * the bar's item ([root]) it has the bar's header and no Back, and its icon tapped again goes to the top. A queue swiped
 * to the start shows More (Rename, Pin, Play next) and Delete, whose toast has Undo (user feedback 2026-11-25, item 88).
 * Clear all, next to Recent, asks first and deletes every queue but the one playing and the pinned ones; Select (its top
 * bar button, or a queue held) ticks queues for Delete selected (Undo) or Keep selected (asks first), in a bar standing
 * in for the Now bar and the dock, as a song selection's does (item 89). The queue playing is never deleted.
 */
@Composable
private fun QueuesPage(root: Boolean) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val book by connection.book.collectAsStateWithLifecycle()
    val ui by connection.ui.collectAsStateWithLifecycle()
    val library by connection.library.collectAsStateWithLifecycle()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val names = rememberNames()
    val list = rememberLazyListState()
    // Select: null while not selecting, else the queues ticked (those still listed count).
    var picked by rememberSaveable(stateSaver = PickedQueues) { mutableStateOf<Set<String>?>(null) }
    val others = book.others.map { it.id }
    val ticked = picked.orEmpty().filter { it in others }
    var more by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<QueuesDialog?>(null) }
    // Messages in the activity's scope, as a queue page's Delete, so they and their Undo outlive the sheet, the dialog or
    // the bar that asked for them, and this page too when it was opened from the queue sheet and goes back.
    val say: (String, Int, Undo?) -> Unit = { text, icon, undo ->
        lifecycle.launch { if (toasts.show(Toast(text, icon, action = undo?.let { resources.getString(R.string.player_undo) }))) undo?.undo() }
    }
    if (root) ReselectToTop(nav.state.reselectsOf(DockTab.QUEUES)) { list.animateScrollToItem(0) }
    BackHandler(enabled = picked != null) { picked = null }
    // Everything ticked went, or the queues left: Select ends.
    LaunchedEffect(others.isEmpty()) { if (others.isEmpty()) picked = null }
    PageFrame(
        topBar = { under, backdrop ->
            val select: @Composable RowScope.() -> Unit = {
                if (others.isNotEmpty()) ChromeIconButton(R.drawable.ic_checklist, stringResource(R.string.queues_select), { picked = emptySet() })
            }
            when {
                picked != null -> SelectionTopBar(ticked.size, others.isNotEmpty() && ticked.size == others.size, under, backdrop, onLeave = { picked = null }) {
                    picked = if (ticked.size == others.size) emptySet() else others.toSet()
                }
                root -> MainTopBar(DockTab.QUEUES, under, backdrop, actions = select)
                else -> LyrifyTopBar(
                    title = { Text(stringResource(R.string.queues_title)) },
                    under = under,
                    backdrop = backdrop,
                    navigation = { ChromeIconButton(R.drawable.ic_arrow_back, stringResource(R.string.check_back), { nav.back() }) },
                    actions = select,
                )
            }
        },
    ) { padding ->
        QueuesList(
            book,
            ui,
            library,
            names,
            padding,
            list,
            picked = picked,
            onPick = { picked = it },
            onMore = { more = it.id },
            onDelete = { queue -> connection.delete(queue.id)?.let { say(resources.getString(R.string.queue_deleted), R.drawable.ic_delete, it) } },
            onClearAll = { dialog = QueuesDialog.CLEAR_ALL },
        ) { nav.open(Page.Queue(it)) }
    }
    // While it selects, Keep selected and Delete selected stand in for the Now bar and the dock.
    val bar: @Composable () -> Unit = {
        GlassSurface(null, CircleShape, Modifier.fillMaxWidth().padding(horizontal = 12.dp), solid = true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(8.dp)) {
                LyrifyButton(stringResource(R.string.queues_keep_selected), { dialog = QueuesDialog.KEEP }, Modifier.weight(1f), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_check, enabled = ticked.isNotEmpty())
                LyrifyButton(stringResource(R.string.queues_delete_selected), {
                    picked = null
                    connection.deleteAll(ticked)?.let { say(resources.getQuantityString(R.plurals.queues_deleted, ticked.size, ticked.size), R.drawable.ic_delete, it) }
                }, Modifier.weight(1f), kind = ButtonKind.DESTRUCTIVE, icon = R.drawable.ic_delete, enabled = ticked.isNotEmpty())
            }
        }
    }
    val current by rememberUpdatedState(bar)
    // A kept root hidden behind another dock destination keeps its selection, but not the bottom chrome.
    val selecting = picked != null && LocalLayerHeaded.current
    DisposableEffect(selecting) {
        if (selecting) nav.selectionBar = { current() }
        onDispose { if (selecting) nav.selectionBar = null }
    }
    more?.let { id -> book.queue(id)?.let { queue -> QueueMoreSheet(queue, book, connection, say, onDismiss = { more = null }) } }
    when (dialog) {
        QueuesDialog.CLEAR_ALL -> {
            val gone = book.clearable
            ConfirmDialog(
                title = stringResource(R.string.queues_clear_title),
                text = pluralStringResource(R.plurals.queues_clear_text, gone.size, gone.size),
                confirm = stringResource(R.string.queues_clear_all),
                dismiss = stringResource(R.string.queue_cancel),
                icon = R.drawable.ic_clear_all,
                onConfirm = {
                    dialog = null
                    connection.deleteAll(gone)?.let { say(resources.getQuantityString(R.plurals.queues_deleted, gone.size, gone.size), R.drawable.ic_delete, it) }
                },
                onDismiss = { dialog = null },
            )
        }
        QueuesDialog.KEEP -> {
            val gone = book.keepOnly(ticked.toSet())
            ConfirmDialog(
                title = pluralStringResource(R.plurals.queues_keep_title, ticked.size, ticked.size),
                text = pluralStringResource(R.plurals.queues_keep_text, gone.size, gone.size),
                confirm = pluralStringResource(R.plurals.queues_delete_others, gone.size, gone.size),
                dismiss = stringResource(R.string.queue_cancel),
                confirmEnabled = gone.isNotEmpty(),
                onConfirm = {
                    dialog = null
                    picked = null
                    connection.deleteAll(gone)?.let { say(resources.getQuantityString(R.plurals.queues_deleted, gone.size, gone.size), R.drawable.ic_delete, it) }
                },
                onDismiss = { dialog = null },
            )
        }
        null -> Unit
    }
}

/** The Queues page's two questions: Clear all, and Keep selected. */
private enum class QueuesDialog { CLEAR_ALL, KEEP }

/** The queues ticked in Select, kept across a turn of the phone; not selecting (null) is not kept. */
private val PickedQueues = Saver<Set<String>?, ArrayList<String>>(save = { it?.let(::ArrayList) }, restore = { it.toSet() })

/**
 * A queue's More on the Queues page (its row swiped to the start): Rename, Pin to the top (Unpin when pinned) and Play
 * next, which puts its songs next in the queue playing, as Play next does for a song or an album, or while this phone
 * hosts its Camp adds them to the Camp (tl3). The queue playing has Rename only, and says it is never deleted. What it
 * did is said in the activity's scope ([say]), as the sheet goes.
 */
@Composable
private fun QueueMoreSheet(queue: Queue, book: QueueBook, connection: PlayerConnection, say: (String, Int, Undo?) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val actions = rememberSongActions()
    val playNext = rememberPlayNextTo()
    val names = rememberNames()
    var renaming by remember { mutableStateOf(false) }
    val playing = queue.id == book.currentId
    val pinned = queue.id in book.pinned
    if (renaming) {
        QueueDialogs(QueueDialog.RENAME, queue, book, connection, onDone = onDismiss, onDeleting = {})
        return
    }
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp, padding = 12.dp) {
        Text(queueLabel(context, book, queue), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
        Column {
            ActionRow(R.drawable.ic_edit, stringResource(R.string.queue_rename)) { renaming = true }
            if (!playing) {
                ActionRow(R.drawable.ic_push_pin, stringResource(if (pinned) R.string.queue_unpin else R.string.queue_pin), supporting = stringResource(if (pinned) R.string.queue_unpin_line else R.string.queue_pin_line)) {
                    onDismiss()
                    connection.pin(queue.id, on = !pinned)
                    say(resources.getString(if (pinned) R.string.queue_unpinned_toast else R.string.queue_pinned_toast), R.drawable.ic_push_pin, null)
                }
                if (playNext != null) ActionRow(R.drawable.ic_queue_play_next, stringResource(R.string.lib_play_next), supporting = stringResource(R.string.queue_play_next_line)) {
                    onDismiss()
                    if (playNext == PlayNextTo.CAMP) {
                        lifecycle.launch { toasts.say(resources, actions.playNext(queue.items.map { it.song }, queue.items.firstOrNull()?.let { item -> connection.library.value?.resolver?.find(item.song)?.let { displayTitle(it, names) } ?: item.song.path.substringAfterLast('/') }.orEmpty())) }
                    } else {
                        connection.playNext(queue.items.map { it.song })?.let { say(resources.getString(R.string.queue_play_next_done), R.drawable.ic_queue_play_next, it) }
                    }
                }
            }
        }
        if (playing) Fact(R.drawable.ic_lock, stringResource(R.string.queue_playing_kept), Modifier.padding(horizontal = 8.dp))
    }
}

/**
 * The Queues page's list: "Playing now" with the queue playing ([PlayingCard]), then the pinned queues, then Recent,
 * every other queue ([QueueBook.others]), so no queue shows twice; Clear all ([onClearAll]) stands next to Recent. A
 * part with nothing in it is left out, and with no queue at all the page shows one empty state. [onOpen] opens a
 * queue's page by its id. Each queue swipes to the start for More ([onMore]) and Delete ([onDelete]; the queue playing
 * shows a lock there), one row open at a time, a tap shutting it. While [picked] is not null the page selects: a tap
 * ticks a queue ([onPick]) and the queue playing shows a lock instead of a box, with a line saying why; a queue held
 * starts Select with it ticked.
 */
@Composable
internal fun QueuesList(
    book: QueueBook,
    ui: PlayerUi?,
    library: Library?,
    names: LibrarySettings,
    padding: PaddingValues,
    state: LazyListState = rememberLazyListState(),
    picked: Set<String>? = null,
    onPick: (Set<String>?) -> Unit = {},
    onMore: (Queue) -> Unit = {},
    onDelete: (Queue) -> Unit = {},
    onClearAll: () -> Unit = {},
    onOpen: (String) -> Unit,
) {
    val playing = book.current
    val (pinned, recent) = book.others.partition { it.id in book.pinned }
    if (playing == null && pinned.isEmpty() && recent.isEmpty()) {
        // In a scroller of its own, though nothing scrolls: a pull down still reaches the shell, which brings back a bar
        // hidden while scrolling (KJB 3.1); on the bar's own Queues nothing else would.
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            EmptyState(EmptyArt.Icon(R.drawable.ic_queues), stringResource(R.string.queues_none), Modifier.padding(top = padding.calculateTopPadding()), text = stringResource(R.string.queues_none_text))
        }
        return
    }
    // The row swiped open, by its queue's id; Select shuts it.
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(picked != null) { if (picked != null) open = null }
    val reduced = LocalReducedMotion.current
    val tap: (Queue) -> Unit = { queue ->
        when {
            open != null -> open = null
            picked != null -> if (queue.id != playing?.id) onPick(if (queue.id in picked) picked - queue.id else picked + queue.id)
            else -> onOpen(queue.id)
        }
    }
    LazyColumn(state = state, contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 16.dp)) {
        if (playing != null) {
            item(key = "playing title") { SectionTitle(stringResource(R.string.queues_playing), Modifier.padding(vertical = 8.dp)) }
            item(key = "playing") {
                SwipeRow(playing.id, open, { open = it }, enabled = picked == null, onMore = { onMore(playing) }, onDelete = null) { actions ->
                    PlayingCard(playing, book, ui, library, names, selecting = picked != null, actions) { tap(playing) }
                }
            }
            if (picked != null) item(key = "playing kept") { Fact(R.drawable.ic_lock, stringResource(R.string.queue_playing_kept), Modifier.padding(top = 8.dp)) }
        }
        listOf(R.string.queues_pinned to pinned, R.string.queues_recent to recent).filter { it.second.isNotEmpty() }.forEachIndexed { at, (title, queues) ->
            item(key = "title $title") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = if (playing != null || at > 0) 20.dp else 8.dp, bottom = 8.dp).animateItem()) {
                    SectionTitle(stringResource(title), Modifier.weight(1f))
                    if (title == R.string.queues_recent && picked == null) LyrifyButton(stringResource(R.string.queues_clear_all), onClearAll, kind = ButtonKind.GHOST, compact = true, icon = R.drawable.ic_clear_all)
                }
            }
            items(queues, key = { it.id }) { queue ->
                SwipeRow(
                    queue.id,
                    open,
                    { open = it },
                    enabled = picked == null,
                    onMore = { onMore(queue) },
                    onDelete = { onDelete(queue) },
                    modifier = Modifier.animateItem(
                        fadeInSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_IN_MS),
                        placementSpec = if (reduced) null else spring(dampingRatio = 1f, stiffness = 300f, visibilityThreshold = IntOffset.VisibilityThreshold),
                        fadeOutSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_OUT_MS),
                    ),
                ) { actions ->
                    QueueLine(queue, book, picked?.contains(queue.id), actions, onHold = { onPick(setOf(queue.id)) }.takeIf { picked == null }) { tap(queue) }
                }
            }
        }
    }
}

/**
 * A queue's row that a swipe to the start opens (user feedback 2026-11-25, item 88): More, then Delete ([onDelete]) come
 * out from under it, or a lock saying "Playing" for the queue playing, which is never deleted. One row is open at a time
 * ([open], set through [onOpen] by the queue's [id]): another opening, or Select ([enabled] off), shuts it. TalkBack has
 * More and Delete as actions of the row [content] draws, the stop it reads. KJB's first row that swipes open to actions
 * rather than away ([SwipeToDismissBox] only goes all the way), so it settles on two anchors of its own
 * ([AnchoredDraggableState]); in a right-to-left language the drag and the offset both mirror on their own.
 */
@Composable
private fun SwipeRow(
    id: String,
    open: String?,
    onOpen: (String?) -> Unit,
    enabled: Boolean,
    onMore: () -> Unit,
    onDelete: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable (List<CustomAccessibilityAction>) -> Unit,
) {
    val resources = LocalResources.current
    val width = with(LocalDensity.current) { SWIPE_ACTIONS.toPx() }
    val state = remember(width) { AnchoredDraggableState(initialValue = false, anchors = DraggableAnchors { false at 0f; true at -width }) }
    val shown by remember(state) { derivedStateOf { state.offset < 0f } }
    LaunchedEffect(state.settledValue) {
        if (state.settledValue) onOpen(id) else if (open == id) onOpen(null)
    }
    LaunchedEffect(open == id) { if (open != id && state.settledValue) state.animateTo(false) }
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))) {
        if (shown) {
            Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.End) {
                val colors = MaterialTheme.colorScheme
                val brand = LocalBrandColors.current
                SwipeAction(R.drawable.ic_more_horiz, stringResource(R.string.lib_more), brand.highlightContainer, brand.onHighlightContainer) {
                    onOpen(null)
                    onMore()
                }
                if (onDelete != null) {
                    SwipeAction(R.drawable.ic_delete, stringResource(R.string.queue_delete), colors.error, colors.onError) {
                        onOpen(null)
                        onDelete()
                    }
                } else {
                    SwipeAction(R.drawable.ic_lock, stringResource(R.string.queue_locked), colors.surfaceContainerHighest, colors.onSurfaceVariant, onClick = null)
                }
            }
        }
        Box(
            Modifier
                .offset { IntOffset(state.requireOffset().roundToInt(), 0) }
                .anchoredDraggable(state, Orientation.Horizontal, enabled = enabled)
                .background(MaterialTheme.colorScheme.background),
        ) {
            content(
                listOfNotNull(
                    CustomAccessibilityAction(resources.getString(R.string.lib_more)) { onMore(); true },
                    onDelete?.let { CustomAccessibilityAction(resources.getString(R.string.queue_delete)) { it(); true } },
                ),
            )
        }
    }
}

/** One of a swiped row's actions, half of what the swipe opens: its icon over its word on its own [ground]; none to tap for the lock. */
@Composable
private fun SwipeAction(@DrawableRes icon: Int, label: String, ground: Color, ink: Color, onClick: (() -> Unit)?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        modifier = Modifier
            .width(SWIPE_ACTIONS / 2)
            .fillMaxHeight()
            .background(ground)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The queue playing, first on the Queues page, on the fill its song has in a queue's list: that song's cover, the
 * queue's name, the song, and where it is ("12 of 48"), live while it plays. One TalkBack stop, which says "Playing now"
 * while the song plays (the equalizer; paused, the chevron); a tap opens the queue's page at the song. While the page
 * [selecting], a lock stands where the others' boxes are: it is never deleted. [actions] are its swipe's, for TalkBack.
 */
@Composable
private fun PlayingCard(queue: Queue, book: QueueBook, ui: PlayerUi?, library: Library?, names: LibrarySettings, selecting: Boolean, actions: List<CustomAccessibilityAction>, onOpen: () -> Unit) {
    val context = LocalContext.current
    val brand = LocalBrandColors.current
    val live = ui?.takeIf { it.queue.id == queue.id }
    val item = live?.item ?: queue.current
    val title = playingTitle(item, live, library, names)
    val name = queueLabel(context, book, queue)
    val at = stringResource(R.string.queue_position, (live?.queue?.index ?: queue.index) + 1, queue.items.size)
    val on = live?.playing == true
    val playingNow = stringResource(R.string.queues_playing)
    val fill = brand.highlightContainer.copy(alpha = CURRENT_ALPHA).compositeOver(MaterialTheme.colorScheme.background)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(fill)
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) {
                contentDescription = listOfNotNull(name, title, at, playingNow.takeIf { on }).joinToString(", ")
                customActions = actions
            }
            .heightIn(min = 80.dp)
            .padding(12.dp),
    ) {
        SongCover(item?.song?.path?.let(::SongArt), size = 56.dp, shape = RoundedCornerShape(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, color = brand.onHighlightContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(title, style = MaterialTheme.typography.bodyMedium, color = brand.onHighlightContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(at, style = MaterialTheme.typography.bodySmall.tabular(), color = brand.onHighlightContainer, maxLines = 1)
        }
        Icon(
            painterResource(
                when {
                    selecting -> R.drawable.ic_lock
                    on -> R.drawable.ic_graphic_eq
                    else -> R.drawable.ic_chevron_right
                },
            ),
            contentDescription = null,
            tint = brand.onHighlightContainer,
        )
    }
}

/**
 * The song [PlayingCard] names, [item]: as the player names it while its queue plays ([PlayerUi.named], a file another
 * app opened by its own tags), else the library's, else the file's name.
 */
internal fun playingTitle(item: QueueItem?, live: PlayerUi?, library: Library?, names: LibrarySettings): String =
    (live?.named ?: item?.let { library?.resolver?.find(it.song) })?.let { displayTitle(it, names) } ?: item?.song?.path?.substringAfterLast('/').orEmpty()

/**
 * A queue's row: its current song's cover, its name, its size and place, and the chevron. While the page selects
 * ([ticked] not null) a tap ticks it, its box at the end where the chevron was, the two fading through each other as a
 * song row's "⋯" and box do; held ([onHold]), it starts Select with itself ticked. [actions] are its swipe's, for
 * TalkBack.
 */
@Composable
private fun QueueLine(queue: Queue, book: QueueBook, ticked: Boolean?, actions: List<CustomAccessibilityAction>, onHold: (() -> Unit)?, onOpen: () -> Unit) {
    val context = LocalContext.current
    val name = queueLabel(context, book, queue)
    val size = pluralStringResource(R.plurals.queue_songs, queue.items.size, queue.items.size)
    val line = stringResource(R.string.queue_line, size, place(context, queue, ui = null))
    val reduced = LocalReducedMotion.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onLongClickLabel = onHold?.let { stringResource(R.string.lib_select) }, onLongClick = onHold, onClick = onOpen)
            .semantics(mergeDescendants = true) {
                contentDescription = "$name, $line"
                if (ticked != null) selected = ticked
                customActions = actions
            }
            .heightIn(min = 72.dp)
            .padding(8.dp),
    ) {
        SongCover(queue.current?.song?.path?.let(::SongArt), size = 48.dp, shape = CircleShape)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Crossfade(ticked, animationSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_IN_MS), label = "queue row end") { box ->
            if (box != null) LyrifyCheckbox(box) else Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * A queue's own page: its name and place, then Resume (or Play/Pause while it plays) and Play from start, pinned under
 * the top bar while the songs scroll ([QueueButtons]), then its songs. It opens at the song here, the song before it
 * right under the pinned buttons ([queuePageOpening], [queuePageLift]); among the first two songs, or with none, at its
 * top. Once the head has scrolled away the top bar names the queue ([queueHeadFold]). Delete sits in the top bar beside
 * Add to; it goes back to where the page was opened from, and its toast's Undo brings the queue back and opens it again.
 * This phone's copy of its Camp queue (a host's or a member's) shows as the Camp queue ([CampQueue], u3 fix 2) under Play or Pause, or Rejoin.
 */
@Composable
private fun OneQueuePage(id: String) {
    // The rows sit on the page colour (.qpage .qin).
    val pageSurface = MaterialTheme.colorScheme.background
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val book by connection.book.collectAsStateWithLifecycle()
    val ui by connection.ui.collectAsStateWithLifecycle()
    val library by connection.library.collectAsStateWithLifecycle()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    // A removed song's message with Undo in the activity's scope, as the Queues page's, so it and its Undo outlive this page.
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    // Deleted here: the page keeps drawing it while it leaves.
    var leaving by remember { mutableStateOf<Queue?>(null) }
    val queue = book.queue(id) ?: leaving
    val camp = rememberCamp()
    val view = rememberCampView()
    val names = rememberNames()
    var dialog by remember { mutableStateOf<QueueDialog?>(null) }
    // Save as playlist saves the songs the page showed as it opened, though the Camp moves on or ends meanwhile.
    var saving by remember { mutableStateOf<Queue?>(null) }
    val sheets = rememberSongSheets()
    // Opened at the song here (openQueuePage): the list starts on the row before it when the queue is known at once,
    // and goes there once the queue is read otherwise. Only the first time: a turn of the phone keeps where it was.
    val list = rememberLazyListState(remember { queue?.let { queuePageOpening(it, ui) } ?: 0 })
    val reorder = remember(list) { Reorder(list::keepPlace, { list.layoutInfo }, pinned = "buttons") }
    SettleReorder(queue?.items, reorder)
    var opened by rememberSaveable { mutableStateOf(false) }
    var buttonsHeight by remember { mutableIntStateOf(0) }
    LaunchedEffect(list, queue != null) {
        if (opened || queue == null) return@LaunchedEffect
        val opening = queuePageOpening(queue, ui)
        if (opening > 0) openQueuePage(list, opening) { buttonsHeight }
        opened = true
    }
    val fold by remember(list) { derivedStateOf { queueHeadFold(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) } }
    val reduced = LocalReducedMotion.current
    // This phone's copy of its Camp queue shows the Camp queue: Add all and Save as playlist take the Camp's songs too,
    // never the copy's, which holds only the song playing and the next.
    val shown = queue?.let { if (campCopy(view, it, playing = id == book.currentId)) it.copy(items = rememberCampSongs().mapIndexed { at, song -> QueueItem(at.toLong(), song) }) else it }
    PageFrame(
        topBar = { under, backdrop ->
            LyrifyTopBar(
                title = {
                    AnimatedVisibility(queue != null && fold.folded, enter = fadeIn(motion(tween(Motion.QUICK_MS), reduced)), exit = fadeOut(motion(tween(Motion.QUICK_MS), reduced))) {
                        queue?.let { Text(queueLabel(context, book, it), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                },
                under = under,
                backdrop = backdrop,
                navigation = { ChromeIconButton(R.drawable.ic_arrow_back, stringResource(R.string.check_back), { nav.back() }) },
                actions = {
                    if (shown != null) {
                        QueueActions(
                            shown,
                            book,
                            // A new queue of the Camp's songs is this phone's own, never a Camp's copy.
                            onAddAll = { sheets.show(OpenSheet.AddTo(shown.items.map { it.song }, shown.source.takeUnless { it.kind == SourceKind.CAMP } ?: pickedSource(""), plainName(context, shown))) },
                            onRename = { dialog = QueueDialog.RENAME },
                            onSave = {
                                saving = shown
                                dialog = QueueDialog.SAVE_AS_PLAYLIST
                            },
                            onDelete = { dialog = QueueDialog.DELETE },
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (queue == null) {
            EmptyState(EmptyArt.Icon(R.drawable.ic_queues), stringResource(R.string.queue_gone), Modifier.padding(top = padding.calculateTopPadding()))
            return@PageFrame
        }
        val playing = id == book.currentId
        if (campCopy(view, queue, playing = playing)) {
            Column(Modifier.padding(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())) {
                // Playing: Play or Pause on this phone; stepped out (the copy in Recent): Rejoin, as the Camp's bar does.
                // Not shown while joining or already listening with a copy in Recent, where Rejoin would do nothing.
                val canRejoin = if (view.phase == CampPhase.HOSTING) view.away != null else view.phase == CampPhase.STEPPED_OUT
                if (playing || canRejoin) {
                    Box(Modifier.padding(horizontal = ScreenPadding, vertical = 10.dp)) {
                        val on = playing && ui?.playing == true
                        HeaderButton(if (on) R.drawable.ic_pause_fill else R.drawable.ic_play_arrow_fill, stringResource(if (!playing) R.string.camp_rejoin else if (on) R.string.player_pause else R.string.player_play), enabled = true, primary = true, label = true) {
                            if (playing) {
                                connection.playPause()
                            } else {
                                lifecycle.launch {
                                    camp.rejoin()
                                    toasts.show(Toast(resources.getString(R.string.camp_back), R.drawable.ic_local_fire_department))
                                }
                            }
                        }
                    }
                }
                CampQueue(onClose = {}, window = false, toasts = false)
            }
            return@PageFrame
        }
        // Under the top bar, not behind it: the pinned buttons sit right under the bar, nothing showing above them.
        // A long queue has the handle (item 146) below the pinned buttons, its bubble counting songs: Autoplay's card
        // among them is not one.
        val shownSongs = reorder.shown(queue)
        EdgeScroll(list, reorder.finger, { reorder.held.takeIf { reorder.holding } }, { reorder.offset }, pinned = "buttons") { dy, row, _ -> reorder.drag(queue, dy, row) }
        val cut = if (playing) autoplayCut(queue, shownSongs) else null
        IndexedList(rememberListIndex(shownSongs, cut, headed = { it == cut }, rowKey = { it.uid }) { null }, list, PaddingValues(top = padding.calculateTopPadding() + with(LocalDensity.current) { buttonsHeight.toDp() }, bottom = padding.calculateBottomPadding()), after = if (cut == shownSongs.size) 1 else 0) {
            LazyColumn(Modifier.padding(top = padding.calculateTopPadding()), state = list, contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 16.dp)) {
                item(key = "head", contentType = "head") {
                    Column(Modifier.fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (playing) StatusPill(stringResource(R.string.queues_playing), tone = null, icon = R.drawable.ic_graphic_eq)
                        Text(queueLabel(context, book, queue), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                        Text(pluralStringResource(R.plurals.queue_songs, queue.items.size, queue.items.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(place(context, queue, ui), style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                stickyHeader(key = "buttons", contentType = "buttons") {
                    // A hairline under the pinned buttons only while songs run under them, as Onboarding's pinned bar.
                    val line by animateColorAsState(if (fold.edge) MaterialTheme.colorScheme.outlineVariant else Color.Transparent, motion(tween(Motion.FADE_IN_MS), reduced), label = "queue buttons edge")
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .onSizeChanged { buttonsHeight = it.height }
                            .background(pageSurface)
                            .drawBehind { drawRect(line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) }
                            .padding(horizontal = ScreenPadding, vertical = 10.dp),
                    ) {
                        QueueButtons(
                            playing = playing,
                            on = playing && ui?.playing == true,
                            onResume = { if (playing) connection.playPause() else connection.resume(id) },
                            onFromStart = { connection.playFromStart(id) },
                        )
                    }
                }
                queueSongs(queue, playing, library, names, connection, reorder, pageSurface, sheets, onRemoved = { undo ->
                    lifecycle.launch { if (toasts.show(Toast(resources.getString(R.string.queue_removed), R.drawable.ic_playlist_remove, action = undo?.let { resources.getString(R.string.player_undo) }))) undo?.undo() }
                })
            }
        }
    }
    QueueDialogs(dialog, if (dialog == QueueDialog.SAVE_AS_PLAYLIST) saving ?: shown else queue, book, connection, onDone = { dialog = null }, onDeleting = { leaving = it })
    SongSheetsHost(sheets)
}

/**
 * A queue page's Resume (Play or Pause while the queue plays) and Play from start, as a list header's Play and Shuffle
 * ([ListHeader]): on a narrow screen or at a large font, Play from start drops its word first, then Resume
 * ([headerFit]), so both stay on one line; TalkBack hears each by its name.
 */
@Composable
internal fun QueueButtons(playing: Boolean, on: Boolean, onResume: () -> Unit, onFromStart: () -> Unit) {
    val resume = stringResource(
        when {
            !playing -> R.string.queue_resume
            on -> R.string.player_pause
            else -> R.string.player_play
        },
    )
    val resumeIcon = if (on) R.drawable.ic_pause_fill else R.drawable.ic_play_arrow_fill
    val fromStart = stringResource(R.string.queue_from_start)
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        fun measure(slot: String, content: @Composable () -> Unit) = subcompose(slot, content).map { it.measure(loose) }
        fun width(parts: Map<Boolean, List<Placeable>>) = PartWidth(parts.getValue(true).sumOf { it.width }, parts.getValue(false).sumOf { it.width })
        val gap = 8.dp.roundToPx()
        val resumes = listOf(true, false).associateWith { label ->
            measure("resume $label") { HeaderButton(resumeIcon, resume, enabled = true, primary = true, label = label, onClick = onResume) }
        }
        val starts = listOf(true, false).associateWith { label ->
            measure("start $label") { HeaderButton(R.drawable.ic_replay, fromStart, enabled = true, primary = false, label = label, onClick = onFromStart) }
        }
        // Play from start stands where a list header's Shuffle does: the first to drop its word.
        val fit = headerFit(constraints.maxWidth, fixed = gap, shuffle = width(starts), play = width(resumes), chip = null)
        val first = resumes.getValue(fit.playLabel)
        val second = starts.getValue(fit.shuffleLabel)
        val height = (first + second).maxOfOrNull { it.height } ?: 0
        layout(constraints.maxWidth, height) {
            first.forEach { it.placeRelative(0, (height - it.height) / 2) }
            val x = first.sumOf { it.width } + gap
            second.forEach { it.placeRelative(x, (height - it.height) / 2) }
        }
    }
}

/**
 * A queue page's top bar actions: Add all (the Add to sheet, L1's), Delete beside it (not for the queue playing), and
 * "⋯" with Rename and Save as playlist.
 */
@Composable
private fun QueueActions(
    queue: Queue,
    book: QueueBook,
    onAddAll: () -> Unit,
    onRename: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    // The Camp queue's page with none of its songs on this phone yet: nothing to add or save.
    val songs = queue.items.isNotEmpty()
    if (songs) ChromeIconButton(R.drawable.ic_playlist_add, stringResource(R.string.queue_add_all, pluralStringResource(R.plurals.queue_songs, queue.items.size, queue.items.size)), onAddAll)
    if (queueDeletable(queue, book)) ChromeIconButton(R.drawable.ic_delete, stringResource(R.string.queue_delete_button), onDelete)
    Box {
        ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.queue_more), { menu = true })
        LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
            MenuRow(stringResource(R.string.queue_rename), R.drawable.ic_edit, {
                menu = false
                onRename()
            })
            if (songs) {
                MenuRow(stringResource(R.string.queue_save_playlist), R.drawable.ic_playlist_add, {
                    menu = false
                    onSave()
                })
            }
        }
    }
}

/** Whether a queue's page offers Delete: every queue but the one playing, which is never deleted. */
fun queueDeletable(queue: Queue, book: QueueBook): Boolean = queue.id != book.currentId && book.queue(queue.id) != null

private enum class QueueDialog { RENAME, DELETE, SAVE_AS_PLAYLIST }

/**
 * Rename, Delete (asks first, removes only the queue) and Save as playlist. Delete leaves the page, [onDeleting] the
 * queue it keeps drawing as it goes. The toasts run in the activity's scope, so they and Delete's Undo outlive the
 * dialog, the page, and the More sheet Rename is opened from on the Queues page.
 */
@Composable
private fun QueueDialogs(dialog: QueueDialog?, queue: Queue?, book: QueueBook, connection: PlayerConnection, onDone: () -> Unit, onDeleting: (Queue) -> Unit) {
    if (dialog == null || queue == null) return
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    when (dialog) {
        QueueDialog.RENAME -> NameDialog(stringResource(R.string.queue_rename_title), stringResource(R.string.queue_name_field), queueLabel(context, book, queue), stringResource(R.string.queue_rename), R.drawable.ic_edit, onDone) { name ->
            connection.rename(queue.id, name)
            lifecycle.launch { toasts.show(Toast(resources.getString(R.string.queue_renamed), R.drawable.ic_edit)) }
        }
        QueueDialog.SAVE_AS_PLAYLIST -> SaveAsPlaylistDialog(queue, connection, onDone)
        QueueDialog.DELETE -> ConfirmDialog(
            title = stringResource(R.string.queue_delete_title),
            text = stringResource(R.string.queue_delete_text),
            confirm = stringResource(R.string.queue_delete),
            dismiss = stringResource(R.string.queue_cancel),
            onConfirm = {
                onDone()
                connection.delete(queue.id)?.let { undo ->
                    onDeleting(queue)
                    nav.back()
                    lifecycle.launch {
                        if (toasts.show(Toast(resources.getString(R.string.queue_deleted), R.drawable.ic_delete, action = resources.getString(R.string.player_undo)))) {
                            undo.undo()
                            nav.open(Page.Queue(queue.id))
                        }
                    }
                }
            },
            onDismiss = onDone,
        )
    }
}

@Composable
private fun SaveAsPlaylistDialog(queue: Queue, connection: PlayerConnection, onDone: () -> Unit) {
    val context = LocalContext.current
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    NameDialog(stringResource(R.string.queue_save_playlist), stringResource(R.string.queue_playlist_field), plainName(context, queue), stringResource(R.string.queue_save), R.drawable.ic_playlist_add, onDone) { name ->
        // No empty playlist: a Camp queue with none of its songs on this phone says it could not be saved.
        connection.saveAsPlaylist(queue.items.map { it.song }, name) { saved ->
            scope.launch {
                if (saved != null) toasts.show(Toast(resources.getString(R.string.queue_playlist_saved, saved), R.drawable.ic_playlist_add))
                else toasts.show(Toast(resources.getString(R.string.queue_playlist_failed), R.drawable.ic_sync_problem, Tone.ERROR))
            }
        }
    }
}

/** A dialog with one name field, starting at [start]; a blank name cannot be confirmed. */
@Composable
private fun NameDialog(title: String, field: String, start: String, confirm: String, icon: Int, onDismiss: () -> Unit, onName: (String) -> Unit) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(nameField(start)) }
    ConfirmDialog(
        title = title,
        confirm = confirm,
        dismiss = stringResource(R.string.queue_cancel),
        onConfirm = {
            onDismiss()
            onName(name.text.trim())
        },
        onDismiss = onDismiss,
        icon = icon,
        destructive = false,
        confirmEnabled = name.text.isNotBlank(),
        body = { NameField(name, { name = it }, field) },
    )
}

/**
 * The Queue sheet, in the player's queue panel ([QueuePanel], which follows the finger; PQ2): the queue's name and
 * where it is ("12 of 48") with "All queues", then the list, opening with the current song marked and in view; at the
 * foot ([QueueSheetFoot]), pinned whatever the list's scroll, "Save as playlist" and the other queues ([OtherQueues], as
 * the Queues page lists them; each opens that queue's page, and none shows without one). A lazy list: a queue may hold
 * the whole library. It hosts its songs' double taps itself ([doubleTapHost]). This phone's copy of its Camp queue (a
 * host's or a member's) playing shows as the Camp queue ([CampQueue], u3 fix 2).
 * [onClose] shuts the panel.
 */
@Composable
fun QueueSheet(onClose: () -> Unit) {
    // The rows sit on the sheet colour (.qin).
    val sheetSurface = LocalChromeColors.current.sheet
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val book by connection.book.collectAsStateWithLifecycle()
    if (campCopy(rememberCampView(), book.current, playing = true)) {
        CampQueue(onClose, window = false)
        return
    }
    val library by connection.library.collectAsStateWithLifecycle()
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    // A removed song's message with Undo in the activity's scope, as the Queues page's, so it and its Undo outlive the sheet.
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val colors = MaterialTheme.colorScheme
    var saving by remember { mutableStateOf(false) }
    val names = rememberNames()
    val doubleTaps = rememberDoubleTaps()
    // Its songs' "⋯" (the song sheet), over the player.
    val sheets = rememberSongSheets()
    val footMax = with(LocalDensity.current) { queueSheetFootMax(LocalWindowInfo.current.containerSize.height.toDp()) }
    val open: (Page) -> Unit = { page ->
        onClose()
        nav.open(page)
    }
    Column(Modifier.fillMaxSize().doubleTapHost(doubleTaps)) {
        val queue = book.current
        if (queue == null) {
            EmptyState(EmptyArt.Icon(R.drawable.ic_queues), stringResource(R.string.queue_nothing))
            return@Column
        }
        val others = book.others
        val labels = remember(context, book) { queueLabels(context, book) }
        // The sheet opens with the song playing in view, under the head.
        val list = rememberLazyListState(firstShown(queue.index, head = 1))
        val reorder = remember(list) { Reorder(list::keepPlace, { list.layoutInfo }) }
        SettleReorder(queue.items, reorder)
        EdgeScroll(list, reorder.finger, { reorder.held.takeIf { reorder.holding } }, { reorder.offset }) { dy, row, _ -> reorder.drag(queue, dy, row) }
        LazyColumn(Modifier.weight(1f), state = list) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.queue_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                        Text(
                            stringResource(R.string.queue_from, labels.getValue(queue.id), stringResource(R.string.queue_position, queue.index + 1, queue.items.size)),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            color = colors.onSurfaceVariant,
                        )
                    }
                    LyrifyButton(stringResource(R.string.queue_all), { open(Page.Queues) }, kind = ButtonKind.GHOST, compact = true)
                }
            }
            queueSongs(queue, playing = true, library, names, connection, reorder, sheetSurface, sheets, onRemoved = { undo ->
                lifecycle.launch { if (toasts.show(Toast(resources.getString(R.string.queue_removed), R.drawable.ic_playlist_remove, action = undo?.let { resources.getString(R.string.player_undo) }))) undo?.undo() }
            })
        }
        ToastSlot(Modifier.padding(horizontal = 12.dp), padding = PaddingValues(bottom = 8.dp))
        QueueSheetFoot(others, labels, footMax, onSave = { saving = true }) { open(Page.Queue(it)) }
        if (saving) SaveAsPlaylistDialog(queue, connection) { saving = false }
        HeartPops(doubleTaps)
    }
    SongSheetsHost(sheets)
}

/**
 * The Queue sheet's other queues (3.1), pinned at its foot under a line: their title, a line saying what they are (the
 * user took the chips under the old "Recent" for lyrics), then a chip for each ([RecentChips]), which opens that
 * queue's page ([onOpen], by its id).
 */
@Composable
internal fun OtherQueues(others: List<Queue>, labels: Map<String, String>, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        HorizontalDivider(Modifier.padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        SectionTitle(stringResource(R.string.queue_others), Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp))
        Text(
            stringResource(R.string.queue_others_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        RecentChips(others, labels, onOpen)
    }
}

/** The most of a window's height ([window]) the Queue sheet's foot takes ([QueueSheetFoot]); the songs get the rest. */
internal fun queueSheetFootMax(window: Dp): Dp = window * FOOT_SHARE

/**
 * The Queue sheet's foot: Save as playlist, then the other queues ([OtherQueues]). It keeps to [maxHeight] and scrolls
 * past it, so in a short window (a phone on its side, split screen, a large font) the songs above it keep their room.
 */
@Composable
internal fun QueueSheetFoot(others: List<Queue>, labels: Map<String, String>, maxHeight: Dp, onSave: () -> Unit, onOpen: (String) -> Unit) {
    Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState())) {
        LyrifyButton(stringResource(R.string.queue_save_playlist), onSave, Modifier.fillMaxWidth().padding(16.dp), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_playlist_add)
        if (others.isNotEmpty()) OtherQueues(others, labels, onOpen)
    }
}

/**
 * The Queue sheet's other queues as chips: [others] by their names in [labels] ([queueLabels]), each one capped in
 * width. A lazy row, as every kept queue shows here; a tap opens that queue's page by its id ([onOpen]).
 */
@Composable
internal fun RecentChips(others: List<Queue>, labels: Map<String, String>, onOpen: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp)) {
        items(others, key = { it.id }, contentType = { "chip" }) { other ->
            LyrifyChip(selected = false, onClick = { onOpen(other.id) }, role = Role.Button, icon = R.drawable.ic_queues) {
                Text(labels.getValue(other.id), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = CHIP_NAME_MAX))
            }
        }
    }
}

/**
 * A queue's songs, the place marked: a tap plays the queue from that song once a moment has passed with no second tap
 * ([WaitingTap]), and a double tap only makes the song a favourite ([doubleTapFavourite]); the handle at the row's
 * start, dragged, lifts a song at once with a tick and moves it to another place, the others sliding out of its way
 * ([Reorder]), while the rest of the row scrolls the list and never reorders (the owner's 4.2 report, fx15); a swipe to
 * the start, or "Remove from queue" under the row's "⋯" (the song sheet, [SheetPlace.Queue]; for a song not on the phone, a
 * small menu of that one row), takes it out (with Undo through [onRemoved]), the rows under it
 * closing up. Songs not on the phone stay listed, quietly marked, and are skipped (and have no double tap; their tap
 * acts at once). In the queue playing, Smart shuffle's card comes first while it is on, and where the queue's own songs
 * end, Autoplay's card with its switch, before the songs Autoplay put after them (or at the end, as the last song comes
 * near) ([autoplayCut]).
 */
@Suppress("LongParameterList")
private fun LazyListScope.queueSongs(
    queue: Queue,
    playing: Boolean,
    library: Library?,
    names: LibrarySettings,
    connection: PlayerConnection,
    reorder: Reorder,
    surface: Color,
    sheets: SongSheets,
    onRemoved: (Undo?) -> Unit,
) {
    // Each row acts on its place in the queue itself, also while a drag shows another order.
    val places = queue.items.withIndex().associate { (index, item) -> item.uid to index }
    val shown = reorder.shown(queue)
    val cut = if (playing) autoplayCut(queue, shown) else null
    if (playing && queue.shuffleStep == ShuffleStep.SMART) item(key = "smart shuffle", contentType = "suggestions") { SmartShuffleCard() }
    songs(queue, if (cut == null) shown else shown.take(cut), places, playing, library, names, connection, reorder, surface, sheets, onRemoved)
    if (cut != null) {
        item(key = "autoplay", contentType = "suggestions") { AutoplayCard(queue) }
        songs(queue, shown.drop(cut), places, playing, library, names, connection, reorder, surface, sheets, onRemoved)
    }
}

/** The rows of [shown], some of [queue]'s songs, each acting on its place in the queue ([places]). */
@Suppress("LongParameterList")
private fun LazyListScope.songs(
    queue: Queue,
    shown: List<QueueItem>,
    places: Map<Long, Int>,
    playing: Boolean,
    library: Library?,
    names: LibrarySettings,
    connection: PlayerConnection,
    reorder: Reorder,
    surface: Color,
    sheets: SongSheets,
    onRemoved: (Undo?) -> Unit,
) {
    items(shown, key = { it.uid }, contentType = { "song" }) { item ->
        val reduced = LocalReducedMotion.current
        // The held row follows the finger above the others; they move by their placement, a removed one fades.
        val motion = Modifier.animateItem(
            fadeInSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_IN_MS),
            placementSpec = if (reorder.held == item.uid || reduced) null else spring(dampingRatio = 1f, stiffness = 300f, visibilityThreshold = IntOffset.VisibilityThreshold),
            fadeOutSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_OUT_MS),
        )
        QueueSongRow(queue, item, places[item.uid] ?: -1, playing, library, names, connection, reorder, surface, motion, sheets, onRemoved)
    }
}

/**
 * Where a row held [offset] px from its place at [index] (of [size] rows, each [row] px tall) belongs: past half a
 * neighbour it takes that neighbour's place, as often as it has passed one; the offset left is from its new place. At
 * either end it stays, the finger's offset with it. A [card] px tall between places [gap] and the next (Autoplay's) is
 * passed with the row after it; not laid out (null), its height is not known and the row stays on its side.
 */
fun reorderStep(index: Int, size: Int, offset: Float, row: Float, gap: Int? = null, card: Float? = null): Pair<Int, Float> {
    fun pitch(from: Int) = if (from == gap) card?.let { row + it } else row
    var at = index
    var left = offset
    while (at < size - 1) {
        val step = pitch(at) ?: break
        if (left <= step / 2) break
        at++
        left -= step
    }
    while (at > 0) {
        val step = pitch(at - 1) ?: break
        if (left >= -step / 2) break
        at--
        left += step
    }
    return at to left
}

/**
 * A queue being reordered by a row's handle: while a row is [held] (by its uid) the list shows [order], in which the row
 * takes its neighbours' places as it passes them ([reorderStep]) while they slide out of its way (their placement
 * animates), within the places the queue as it is now gives it (the Camp queue's: under the song playing, even once
 * another song plays); the held row follows the [finger], [offset] px from its place, lifted, while the list scrolls under
 * it near its edges ([EdgeScroll]), passing Autoplay's card with the song under it, as the [layout] lays the card out.
 * Let go, it settles into its place and the queue as it is then moves it after the song it was let go under, so a song
 * added or taken out meanwhile (a friend's in a Camp, another row's Take out) moves no other; the order shown stays until
 * the queue's own order is the same, or a moment has passed.
 */
@Stable
internal class Reorder(private val keepPlace: () -> Unit, private val layout: () -> LazyListLayoutInfo, private val pinned: Any? = null) {
    var order: List<QueueItem>? by mutableStateOf(null)
        private set

    var held: Long? by mutableStateOf(null)
        private set

    /** The finger is on the [held] row: false once let go, as it settles, so the list stops scrolling under it. */
    var holding: Boolean by mutableStateOf(false)
        private set

    var offset: Float by mutableFloatStateOf(0f)
        private set

    val finger = FingerTravel()

    private var places: (Queue) -> IntRange = { it.items.indices }

    fun shown(queue: Queue): List<QueueItem> = order ?: queue.items

    fun start(queue: Queue, uid: Long, places: (Queue) -> IntRange) {
        order = queue.items
        this.places = places
        held = uid
        holding = true
        offset = 0f
        finger.lift(layout().travel(uid, pinned))
    }

    /** The finger moved [dy] px: the held row goes with it as far as the list keeps it laid out ([FingerTravel]). */
    fun follow(queue: Queue, dy: Float, row: Float) = drag(queue, finger.follow(dy), row)

    /** The held row moved [dy] px with the finger, each row [row] px tall, in [queue] as it is now. */
    fun drag(queue: Queue, dy: Float, row: Float) {
        val list = order ?: return
        val at = list.indexOfFirst { it.uid == held }
        // Within the rows shown too: a song added meanwhile joins them at the next layout.
        val within = places(queue).let { it.first..minOf(it.last, list.lastIndex) }
        if (at !in within) return
        // Autoplay's card sits over the first Autoplay song: a song of the queue's own passes it with that song. No card
        // while that song and the row before it are laid out without one; with neither laid out, its height is not known.
        val first = list.indexOfFirst { it.uid != held && it.suggested == Suggested.AUTOPLAY }
        val gap = if (first < 0 || list[at].suggested == Suggested.AUTOPLAY) null else if (first > at) first - 1 else first
        val card = gap?.let {
            layout().visibleItemsInfo.let { shown ->
                shown.firstOrNull { it.key == "autoplay" }?.size?.toFloat()
                    ?: shown.firstOrNull { it.key == list[first].uid }?.let { song -> 0f.takeIf { shown.any { it.index == song.index - 1 } } }
            }
        }
        val (to, left) = reorderStep(at - within.first, within.last - within.first + 1, offset + dy, row, gap?.minus(within.first), card)
        if (to + within.first != at) {
            keepPlace()
            order = list.toMutableList().apply { add(to + within.first, removeAt(at)) }
        }
        offset = left
    }

    /**
     * The held row let go in the queue as it is [now]: it eases into its place and lands ([move], from and to), unless
     * another row was taken meanwhile, which it then leaves held.
     */
    suspend fun drop(now: Queue, move: (Int, Int) -> Unit) {
        holding = false
        val uid = held ?: return
        val from = now.items.indexOfFirst { it.uid == uid }
        val here = now.items.mapTo(HashSet()) { it.uid }
        val shown = order.orEmpty().filter { it.uid in here }
        val under = shown.getOrNull(shown.indexOfFirst { it.uid == uid } - 1)?.let { above -> now.items.indexOfFirst { it.uid == above.uid } } ?: -1
        val within = places(now)
        // A song the queue has come to meanwhile (the Camp's song playing) stays where it is, and none goes above it.
        if (from in within) {
            order = shown
            move(from, (if (from > under) under + 1 else under).coerceIn(within))
        } else {
            order = null
        }
        try {
            animate(offset, 0f, animationSpec = tween(Motion.SHORT_MS, easing = Motion.Standard)) { value, _ -> if (held == uid) offset = value }
        } finally {
            if (held == uid) held = null
        }
    }

    /** The queue has caught up with the order shown, or will not: its own order shows again. */
    fun settle() {
        if (held == null) order = null
    }
}

/** After a drop, the queue's own order shows again once it says the same, or after a moment if the move did not take. */
@Composable
internal fun SettleReorder(items: List<QueueItem>?, reorder: Reorder) {
    LaunchedEffect(items, reorder.held) {
        val shown = reorder.order ?: return@LaunchedEffect
        if (reorder.held != null) return@LaunchedEffect
        if (items?.map { it.uid } != shown.map { it.uid }) delay(CATCH_UP_MS)
        reorder.settle()
    }
}

/** "Show file names", for the songs' titles. */
@Composable
private fun rememberNames(): LibrarySettings {
    val context = LocalContext.current
    val flow = remember(context) { Lyrify.settings(context).settings.map { it.library } }
    return flow.collectAsStateWithLifecycle(initialValue = LibrarySettings()).value
}

@Composable
private fun QueueSongRow(
    queue: Queue,
    item: QueueItem,
    index: Int,
    playing: Boolean,
    library: Library?,
    names: LibrarySettings,
    connection: PlayerConnection,
    reorder: Reorder,
    surface: Color,
    motion: Modifier,
    sheets: SongSheets,
    onRemoved: (Undo?) -> Unit,
) {
    val resources = LocalResources.current
    val song = library?.resolver?.find(item.song)
    // A suggestion's reason, after the song before it (Often follows ...).
    val before = queue.items.getOrNull(index - 1)?.let { library?.resolver?.find(it.song) }
    val reason = song?.takeIf { item.suggested != null }?.let { rememberReason(it, before) }
    val mark = if (item.suggested != null) stringResource(R.string.suggest_mark) else null
    val title = song?.let { displayTitle(it, names) } ?: item.song.path.substringAfterLast('/')
    val here = index == queue.index
    val sub = when {
        here && !playing -> stringResource(R.string.queue_left_at, clock(queue.positionMs))
        song == null && library != null -> stringResource(if (queue.source.kind == SourceKind.OPENED) R.string.open_queue else R.string.player_not_on_phone)
        else -> song?.artist ?: ""
    }
    // The row grows with its text at a large font scale, so a drag moves the song by the height the row is laid out at.
    val density = LocalDensity.current
    var rowPx by remember { mutableFloatStateOf(with(density) { ROW.toPx() }) }
    val held = reorder.held == item.uid
    val reduced = LocalReducedMotion.current
    val lift = animateFloatAsState(if (held) 1f else 0f, motion(Motion.press, reduced), label = "queue lift")
    val lifted = with(LocalDensity.current) { LIFT.toPx() }
    val remove = { onRemoved(connection.remove(queue.id, item.uid)) }
    val tap = rememberWaitingTap { connection.jump(queue.id, index) }
    // Remembered, not saved: the list keeps a gone row's saved state by its uid, so the song Undo puts back would come
    // back swiped away, and SwipeToDismissBox, seeing it so, would remove it again at once (fx6).
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    val state = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) }
    var menu by remember { mutableStateOf(false) }
    val label = when {
        here && playing -> resources.getString(R.string.queue_playing_now, title)
        here -> resources.getString(R.string.queue_your_place, title)
        else -> title
    }
    // TalkBack hears the length in words after the artist, as on a song row.
    val description = listOfNotNull(label, sub, lengthWords(song?.durationMs ?: 0).ifEmpty { null }, mark, reason).joinToString(", ")
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        onDismiss = { if (it == SwipeToDismissBoxValue.EndToStart) remove() },
        modifier = motion
            .onSizeChanged { rowPx = it.height.toFloat() }
            .zIndex(if (held) 1f else 0f)
            .graphicsLayer {
                if (held) translationY = reorder.offset
                val up = lift.value
                scaleX = 1f + LIFT_SCALE * up
                scaleY = 1f + LIFT_SCALE * up
                shadowElevation = lifted * up
                shape = RoundedCornerShape(16.dp)
            },
        backgroundContent = {
            Row(
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 24.dp),
            ) {
                Icon(painterResource(R.drawable.ic_playlist_remove), contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.queue_remove_swipe), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
    ) {
        val brand = LocalBrandColors.current
        val colors = MaterialTheme.colorScheme
        val fill by animateColorAsState(if (here) brand.highlightContainer.copy(alpha = CURRENT_ALPHA).compositeOver(surface) else surface, motion(tween(Motion.SETTLE_MS), reduced), label = "queue row")
        val words by animateColorAsState(if (here) brand.onHighlightContainer else colors.onSurface, motion(tween(Motion.SETTLE_MS), reduced), label = "queue words")
        val muted by animateColorAsState(if (here) brand.onHighlightContainer else colors.onSurfaceVariant, motion(tween(Motion.SETTLE_MS), reduced), label = "queue muted")
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ROW)
                .background(surface)
                // The song here has its own rounded fill, inset as a selected song row's ([rowFill]).
                .background(fill, RowFillShape)
                .semantics {
                    customActions = listOfNotNull(
                        CustomAccessibilityAction(resources.getString(R.string.queue_remove)) { remove(); true },
                        if (index > 0) CustomAccessibilityAction(resources.getString(R.string.queue_move_up)) { connection.move(queue.id, index, index - 1); true } else null,
                        if (index < queue.items.lastIndex) CustomAccessibilityAction(resources.getString(R.string.queue_move_down)) { connection.move(queue.id, index, index + 1); true } else null,
                    )
                }
                .padding(start = 8.dp),
        ) {
            // The handle starts the row where the cover would, the cover and the words moving over by its width (fx15).
            QueueHandle(queue, item.uid, title, reorder, connection, muted, { it.items.indices }) { rowPx }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = ROW)
                    .doubleTapFavourite(song?.let { FavouriteTarget.Song(item.song) }, waiting = tap)
                    .clickable(role = Role.Button, onClick = tap::click)
                    .semantics(mergeDescendants = true) { contentDescription = description }
                    .padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
            ) {
                Box {
                    SongCover(SongArt(item.song.path), size = 44.dp, shape = RoundedCornerShape(10.dp))
                    // The song here (.eqo): the cover dimmed under a white mark, playing or left at a place; it fades in and out.
                    val shade by animateFloatAsState(if (here) 1f else 0f, motion(tween(Motion.SETTLE_MS), reduced), label = "queue mark")
                    if (shade > 0f) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.matchParentSize().graphicsLayer { alpha = shade }.background(QueueOverlay, RoundedCornerShape(10.dp))) {
                            Icon(painterResource(if (playing) R.drawable.ic_graphic_eq else R.drawable.ic_resume), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = QueueTitle,
                        fontWeight = if (here) FontWeight.SemiBold else null,
                        color = if (!here && index < queue.index) colors.onSurfaceVariant else words,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (mark != null) SuggestedMark(mark, Modifier.padding(end = 6.dp))
                        Text(sub, style = QueueLine, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        // The song's length ends the line, as on a song row, so the title keeps its width.
                        song?.let { SongLength(it.durationMs, Modifier.padding(start = 8.dp), muted) }
                    }
                    if (reason != null) ReasonLine(reason)
                }
            }
            // The song sheet, as on every list (a suggestion's own choices in it); a song not on the phone can only leave the queue.
            Box {
                ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.queue_song_more, title), { if (song != null) sheets.show(OpenSheet.Menu(item.song, SheetPlace.Queue(queue.id, item.uid))) else menu = true }, glass = false, tint = muted)
                LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
                    MenuRow(stringResource(R.string.queue_remove), R.drawable.ic_playlist_remove, {
                        menu = false
                        remove()
                    })
                }
            }
        }
    }
}

/**
 * A queue row's handle (fx15), a 48 dp target at the row's start that TalkBack calls "Move [title]": dragged any way, it
 * lifts the song of [uid] at once with a tick and moves it through [reorder] within the [places] of [queue] it may take
 * (read as the queue is at each move), [row] px a place; let go, it is moved ([move], from and to) in the queue as it is
 * then ([now]), [connection]'s by default.
 */
@Composable
internal fun QueueHandle(
    queue: Queue,
    uid: Long,
    title: String,
    reorder: Reorder,
    connection: PlayerConnection,
    tint: Color,
    places: (Queue) -> IntRange,
    // The queue as it is now, not as the list last drew it: a row taken out a moment ago is gone from it.
    now: (Queue) -> Queue = { connection.book.value.queue(it.id) ?: it },
    move: (Queue, Int, Int) -> Unit = { queue, from, to -> connection.move(queue.id, from, to) },
    row: () -> Float,
) {
    val resources = LocalResources.current
    val latest by rememberUpdatedState(queue)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val fingers = LocalSheetFingers.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = resources.getString(R.string.queue_move, title) }
            // In a sheet (the Camp queue) a finger on the handle is the handle's, never the sheet's drag down.
            .pointerInput(fingers) {
                if (fingers != null) awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { if (it.changedToDownIgnoreConsumed()) fingers += it.id } }
            }
            .pointerInput(queue.id, uid) {
                // The gesture also ends when the row leaves the list, so it drops only a song it lifted.
                var lifted = false
                val drop = {
                    if (lifted) {
                        lifted = false
                        scope.launch { now(latest).let { queue -> reorder.drop(queue) { from, to -> move(queue, from, to) } } }
                    }
                }
                detectDragGestures(
                    onDragStart = {
                        lifted = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        reorder.start(latest, uid, places)
                    },
                    onDragEnd = { drop() },
                    onDragCancel = { drop() },
                ) { _, amount -> reorder.follow(latest, amount.y, row()) }
            },
    ) { Icon(painterResource(R.drawable.ic_drag_indicator), contentDescription = null, tint = tint, modifier = Modifier.size(20.dp)) }
}

/** What a queue's row swiped to the start shows: More and Delete (or the lock), each half of it (.qacts, 152 dp). */
private val SWIPE_ACTIONS = 152.dp

/** A queue row's height (.qrow, 60 dp), taller when its two lines need it at a large font scale; a drag moves a song by whole rows. */
private val ROW = 60.dp

/** The share of the window's height the Queue sheet's foot may take before it scrolls. */
private const val FOOT_SHARE = 0.4f

/** A Recent chip's widest name; a longer one ends in an ellipsis. */
private val CHIP_NAME_MAX = 220.dp

/** How long the order a drag left waits for the queue to say the same before the queue's own order shows. */
private const val CATCH_UP_MS = 1_500L

/** The current row's fill: the brand's container at 70% over the list's colour (.qrow.cur). */
private const val CURRENT_ALPHA = 0.7f

/** The dimming over the cover of the song here (--eqo-bg). */
private val QueueOverlay = Color(0x80141028)

/** A queue row's title (15.5/21) and line (13.5/19). */
private val QueueTitle = body(15.5f, 21)
private val QueueLine = body(13.5f, 19)

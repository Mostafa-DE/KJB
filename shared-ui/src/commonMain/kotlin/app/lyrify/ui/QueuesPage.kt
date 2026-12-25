package app.lyrify.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.huddle.Messages
import app.lyrify.library.Library
import app.lyrify.library.displayTitle
import app.lyrify.player.PlayNextTo
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.Undo
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.check_back
import app.lyrify.sharedui.lib_more
import app.lyrify.sharedui.lib_play_next
import app.lyrify.sharedui.lib_select
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.player_undo
import app.lyrify.sharedui.queue_cancel
import app.lyrify.sharedui.queue_delete
import app.lyrify.sharedui.queue_deleted
import app.lyrify.sharedui.queue_line
import app.lyrify.sharedui.queue_locked
import app.lyrify.sharedui.queue_pin
import app.lyrify.sharedui.queue_pin_line
import app.lyrify.sharedui.queue_pinned_toast
import app.lyrify.sharedui.queue_play_next_done
import app.lyrify.sharedui.queue_play_next_line
import app.lyrify.sharedui.queue_playing_kept
import app.lyrify.sharedui.queue_position
import app.lyrify.sharedui.queue_rename
import app.lyrify.sharedui.queue_unpin
import app.lyrify.sharedui.queue_unpin_line
import app.lyrify.sharedui.queue_unpinned_toast
import app.lyrify.sharedui.queues_clear_all
import app.lyrify.sharedui.queues_clear_text
import app.lyrify.sharedui.queues_clear_title
import app.lyrify.sharedui.queues_delete_others
import app.lyrify.sharedui.queues_delete_selected
import app.lyrify.sharedui.queues_deleted
import app.lyrify.sharedui.queues_keep_selected
import app.lyrify.sharedui.queues_keep_text
import app.lyrify.sharedui.queues_keep_title
import app.lyrify.sharedui.queues_none
import app.lyrify.sharedui.queues_none_text
import app.lyrify.sharedui.queues_pinned
import app.lyrify.sharedui.queues_playing
import app.lyrify.sharedui.queues_recent
import app.lyrify.sharedui.queues_select
import app.lyrify.sharedui.queues_title
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** Queues (the queue playing, then Recent), or one queue's page; [root]: Queues as the bar's own item (KJB 3.1). */
@Composable
fun QueuePage(page: Page.QueuePages, root: Boolean = false) {
    when (page) {
        Page.Queues -> QueuesPage(root)
        is Page.Queue -> OneQueuePage(page.id)
    }
}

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
    val graph = LocalUiGraph.current
    val connection = remember(graph) { graph.player }
    val book by connection.book.collectAsStateWithLifecycle()
    val ui by connection.ui.collectAsStateWithLifecycle()
    val library by connection.library.collectAsStateWithLifecycle()
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val names = rememberNames()
    val list = rememberLazyListState()
    // Select: null while not selecting, else the queues ticked (those still listed count).
    var picked by rememberSaveable(stateSaver = PickedQueues) { mutableStateOf<Set<String>?>(null) }
    val others = book.others.map { it.id }
    val ticked = picked.orEmpty().filter { it in others }
    var more by remember { mutableStateOf<String?>(null) }
    var dialog by remember { mutableStateOf<QueuesDialog?>(null) }
    // Messages in KJB's own screen's scope, as a queue page's Delete, so they and their Undo outlive the sheet, the dialog or
    // the bar that asked for them, and this page too when it was opened from the queue sheet and goes back. Their words are
    // read before the queues change, so a read that fails can't leave a queue gone with no Undo.
    val deleted = stringResource(Res.string.queue_deleted)
    val undoWord = stringResource(Res.string.player_undo)
    val say: (String, Int, Undo?) -> Unit = { text, icon, undo ->
        lifecycle.launch { if (toasts.show(Toast(text, icon, action = undoWord.takeIf { undo != null }))) undo?.undo() }
    }
    if (root) ReselectToTop(nav.state.reselectsOf(DockTab.QUEUES)) { list.animateScrollToItem(0) }
    BackHandler(enabled = picked != null) { picked = null }
    // Everything ticked went, or the queues left: Select ends.
    LaunchedEffect(others.isEmpty()) { if (others.isEmpty()) picked = null }
    PageFrame(
        topBar = { under, backdrop ->
            val select: @Composable RowScope.() -> Unit = {
                if (others.isNotEmpty()) ChromeIconButton(glyph(Glyph.CHECKLIST), stringResource(Res.string.queues_select), { picked = emptySet() })
            }
            when {
                picked != null -> SelectionTopBar(ticked.size, others.isNotEmpty() && ticked.size == others.size, under, backdrop, onLeave = { picked = null }) {
                    picked = if (ticked.size == others.size) emptySet() else others.toSet()
                }
                root -> MainTopBar(DockTab.QUEUES, under, backdrop, actions = select)
                else -> LyrifyTopBar(
                    title = { Text(stringResource(Res.string.queues_title)) },
                    under = under,
                    backdrop = backdrop,
                    navigation = { ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), { nav.back() }) },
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
            onDelete = { queue -> connection.delete(queue.id)?.let { say(deleted, glyph(Glyph.DELETE), it) } },
            onClearAll = { dialog = QueuesDialog.CLEAR_ALL },
        ) { nav.open(Page.Queue(it)) }
    }
    // While it selects, Keep selected and Delete selected stand in for the Now bar and the dock.
    val bar: @Composable () -> Unit = {
        val said = pluralStringResource(Res.plurals.queues_deleted, ticked.size, plainNumber(ticked.size.toLong()))
        GlassSurface(null, CircleShape, Modifier.fillMaxWidth().padding(horizontal = 12.dp), solid = true) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(8.dp)) {
                LyrifyButton(stringResource(Res.string.queues_keep_selected), { dialog = QueuesDialog.KEEP }, Modifier.weight(1f), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.CHECK), enabled = ticked.isNotEmpty())
                LyrifyButton(stringResource(Res.string.queues_delete_selected), {
                    picked = null
                    connection.deleteAll(ticked)?.let { say(said, glyph(Glyph.DELETE), it) }
                }, Modifier.weight(1f), kind = ButtonKind.DESTRUCTIVE, icon = glyph(Glyph.DELETE), enabled = ticked.isNotEmpty())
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
            val said = pluralStringResource(Res.plurals.queues_deleted, gone.size, plainNumber(gone.size.toLong()))
            ConfirmDialog(
                title = stringResource(Res.string.queues_clear_title),
                text = pluralStringResource(Res.plurals.queues_clear_text, gone.size, plainNumber(gone.size.toLong())),
                confirm = stringResource(Res.string.queues_clear_all),
                dismiss = stringResource(Res.string.queue_cancel),
                icon = glyph(Glyph.CLEAR_ALL),
                onConfirm = {
                    dialog = null
                    connection.deleteAll(gone)?.let { say(said, glyph(Glyph.DELETE), it) }
                },
                onDismiss = { dialog = null },
            )
        }
        QueuesDialog.KEEP -> {
            val gone = book.keepOnly(ticked.toSet())
            val said = pluralStringResource(Res.plurals.queues_deleted, gone.size, plainNumber(gone.size.toLong()))
            ConfirmDialog(
                title = pluralStringResource(Res.plurals.queues_keep_title, ticked.size, plainNumber(ticked.size.toLong())),
                text = pluralStringResource(Res.plurals.queues_keep_text, gone.size, plainNumber(gone.size.toLong())),
                confirm = pluralStringResource(Res.plurals.queues_delete_others, gone.size, plainNumber(gone.size.toLong())),
                dismiss = stringResource(Res.string.queue_cancel),
                confirmEnabled = gone.isNotEmpty(),
                onConfirm = {
                    dialog = null
                    picked = null
                    connection.deleteAll(gone)?.let { say(said, glyph(Glyph.DELETE), it) }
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
 * did is said by the page ([say]), as the sheet goes.
 */
@Composable
private fun QueueMoreSheet(queue: Queue, book: QueueBook, connection: PlayerUiPort, say: (String, Int, Undo?) -> Unit, onDismiss: () -> Unit) {
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    val camp = rememberCamp()
    val playNext = rememberPlayNextTo()
    val names = rememberNames()
    var renaming by remember { mutableStateOf(false) }
    val playing = queue.id == book.currentId
    val pinned = queue.id in book.pinned
    val pinSaid = stringResource(if (pinned) Res.string.queue_unpinned_toast else Res.string.queue_pinned_toast)
    val nextSaid = stringResource(Res.string.queue_play_next_done)
    if (renaming) {
        QueueDialogs(QueueDialog.RENAME, queue, book, connection, onDone = onDismiss, onDeleting = {})
        return
    }
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp, padding = 12.dp) {
        Text(queueLabel(book, queue), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() })
        Column {
            ActionRow(glyph(Glyph.EDIT), stringResource(Res.string.queue_rename)) { renaming = true }
            if (!playing) {
                ActionRow(glyph(Glyph.PUSH_PIN), stringResource(if (pinned) Res.string.queue_unpin else Res.string.queue_pin), supporting = stringResource(if (pinned) Res.string.queue_unpin_line else Res.string.queue_pin_line)) {
                    onDismiss()
                    connection.pin(queue.id, on = !pinned)
                    say(pinSaid, glyph(Glyph.PUSH_PIN), null)
                }
                if (playNext != null) ActionRow(glyph(Glyph.QUEUE_PLAY_NEXT), stringResource(Res.string.lib_play_next), supporting = stringResource(Res.string.queue_play_next_line)) {
                    onDismiss()
                    val songs = queue.items.map { it.song }
                    if (playNext == PlayNextTo.CAMP) {
                        val title = songs.firstOrNull()?.let { song -> connection.library.value?.resolver?.find(song)?.let { displayTitle(it, names) } ?: song.path.substringAfterLast('/') }.orEmpty()
                        lifecycle.launch {
                            val added = camp.add(songs)
                            toasts.show(Toast(campAddedWords(added, minOf(songs.distinctBy { it.path }.size, Messages.CAMP_ADD_MAX), title), glyph(Glyph.LOCAL_FIRE_DEPARTMENT)))
                        }
                    } else {
                        connection.playNext(songs)?.let { say(nextSaid, glyph(Glyph.QUEUE_PLAY_NEXT), it) }
                    }
                }
            }
        }
        if (playing) Fact(glyph(Glyph.LOCK), stringResource(Res.string.queue_playing_kept), Modifier.padding(horizontal = 8.dp))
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
fun QueuesList(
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
            EmptyState(EmptyArt.Icon(glyph(Glyph.QUEUES)), stringResource(Res.string.queues_none), Modifier.padding(top = padding.calculateTopPadding()), text = stringResource(Res.string.queues_none_text))
        }
        return
    }
    val labels = queueLabels(book)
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
            item(key = "playing title") { SectionTitle(stringResource(Res.string.queues_playing), Modifier.padding(vertical = 8.dp)) }
            item(key = "playing") {
                SwipeRow(playing.id, open, { open = it }, enabled = picked == null, onMore = { onMore(playing) }, onDelete = null) { actions ->
                    PlayingCard(playing, labels.getValue(playing.id), ui, library, names, selecting = picked != null, actions) { tap(playing) }
                }
            }
            if (picked != null) item(key = "playing kept") { Fact(glyph(Glyph.LOCK), stringResource(Res.string.queue_playing_kept), Modifier.padding(top = 8.dp)) }
        }
        listOf(Res.string.queues_pinned to pinned, Res.string.queues_recent to recent).filter { it.second.isNotEmpty() }.forEachIndexed { at, (title, queues) ->
            item(key = "title ${title.key}") {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = if (playing != null || at > 0) 20.dp else 8.dp, bottom = 8.dp).animateItem()) {
                    SectionTitle(stringResource(title), Modifier.weight(1f))
                    if (title == Res.string.queues_recent && picked == null) LyrifyButton(stringResource(Res.string.queues_clear_all), onClearAll, kind = ButtonKind.GHOST, compact = true, icon = glyph(Glyph.CLEAR_ALL))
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
                    QueueLine(queue, labels.getValue(queue.id), picked?.contains(queue.id), actions, onHold = { onPick(setOf(queue.id)) }.takeIf { picked == null }) { tap(queue) }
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
 * rather than away (`SwipeToDismissBox` only goes all the way), so it settles on two anchors of its own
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
    val more = stringResource(Res.string.lib_more)
    val delete = stringResource(Res.string.queue_delete)
    val width = with(LocalDensity.current) { SWIPE_ACTIONS.toPx() }
    val state = remember(width) { AnchoredDraggableState(initialValue = false, anchors = DraggableAnchors { false at 0f; true at -width }) }
    val shown by remember(state) { derivedStateOf { state.offset < 0f } }
    LaunchedEffect(state.settledValue) {
        if (state.settledValue) onOpen(id) else if (open == id) onOpen(null)
    }
    LaunchedEffect(open == id) { if (open != id && state.settledValue) state.animateTo(false) }
    // On the iPhone the box that stands still is dragged, not the one that slides: the finger's speed is read inside it.
    val drag = Modifier.anchoredDraggable(state, Orientation.Horizontal, enabled = enabled)
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).then(if (dragsReadTheScreen) Modifier else drag)) {
        if (shown) {
            Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.End) {
                val colors = MaterialTheme.colorScheme
                val brand = LocalBrandColors.current
                SwipeAction(glyph(Glyph.MORE_HORIZ), more, brand.highlightContainer, brand.onHighlightContainer) {
                    onOpen(null)
                    onMore()
                }
                if (onDelete != null) {
                    SwipeAction(glyph(Glyph.DELETE), delete, colors.error, colors.onError) {
                        onOpen(null)
                        onDelete()
                    }
                } else {
                    SwipeAction(glyph(Glyph.LOCK), stringResource(Res.string.queue_locked), colors.surfaceContainerHighest, colors.onSurfaceVariant, onClick = null)
                }
            }
        }
        Box(
            Modifier
                .offset { IntOffset(state.requireOffset().roundToInt(), 0) }
                .then(if (dragsReadTheScreen) drag else Modifier)
                .background(MaterialTheme.colorScheme.background),
        ) {
            content(
                listOfNotNull(
                    CustomAccessibilityAction(more) { onMore(); true },
                    onDelete?.let { CustomAccessibilityAction(delete) { it(); true } },
                ),
            )
        }
    }
}

/** One of a swiped row's actions, half of what the swipe opens: its icon over its word on its own [ground]; none to tap for the lock. */
@Composable
private fun SwipeAction(icon: Int, label: String, ground: Color, ink: Color, onClick: (() -> Unit)?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        modifier = Modifier
            .width(SWIPE_ACTIONS / 2)
            .fillMaxHeight()
            .background(ground)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
    ) {
        Icon(painterOf(icon), contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The queue playing, first on the Queues page, on the fill its song has in a queue's list: that song's cover, the
 * queue's [name], the song, and where it is ("12 of 48"), live while it plays. One TalkBack stop, which says "Playing now"
 * while the song plays (the equalizer; paused, the chevron); a tap opens the queue's page at the song. While the page
 * [selecting], a lock stands where the others' boxes are: it is never deleted. [actions] are its swipe's, for TalkBack.
 */
@Composable
private fun PlayingCard(queue: Queue, name: String, ui: PlayerUi?, library: Library?, names: LibrarySettings, selecting: Boolean, actions: List<CustomAccessibilityAction>, onOpen: () -> Unit) {
    val brand = LocalBrandColors.current
    val live = ui?.takeIf { it.queue.id == queue.id }
    val item = live?.item ?: queue.current
    val title = playingTitle(item, live, library, names)
    val at = stringResource(Res.string.queue_position, plainNumber((live?.queue?.index ?: queue.index) + 1L), plainNumber(queue.items.size.toLong()))
    val on = live?.playing == true
    val playingNow = stringResource(Res.string.queues_playing)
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
            painterOf(
                when {
                    selecting -> glyph(Glyph.LOCK)
                    on -> glyph(Glyph.GRAPHIC_EQ)
                    else -> glyph(Glyph.CHEVRON_RIGHT)
                },
            ),
            contentDescription = null,
            tint = brand.onHighlightContainer,
        )
    }
}

/**
 * A queue's row: its current song's cover, its [name], its size and place, and the chevron. While the page selects
 * ([ticked] not null) a tap ticks it, its box at the end where the chevron was, the two fading through each other as a
 * song row's "⋯" and box do; held ([onHold]), it starts Select with itself ticked. [actions] are its swipe's, for
 * TalkBack.
 */
@Composable
private fun QueueLine(queue: Queue, name: String, ticked: Boolean?, actions: List<CustomAccessibilityAction>, onHold: (() -> Unit)?, onOpen: () -> Unit) {
    val size = pluralStringResource(Res.plurals.lib_songs, queue.items.size, plainNumber(queue.items.size.toLong()))
    val line = stringResource(Res.string.queue_line, size, place(queue, ui = null))
    val reduced = LocalReducedMotion.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onLongClickLabel = onHold?.let { stringResource(Res.string.lib_select) }, onLongClick = onHold, onClick = onOpen)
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
            if (box != null) LyrifyCheckbox(box) else Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What a queue's row swiped to the start shows: More and Delete (or the lock), each half of it (.qacts, 152 dp). */
private val SWIPE_ACTIONS = 152.dp

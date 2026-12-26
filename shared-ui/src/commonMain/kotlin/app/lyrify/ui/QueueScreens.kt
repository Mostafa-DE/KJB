@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.huddle.CampPhase
import app.lyrify.library.Library
import app.lyrify.library.displayTitle
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.ShuffleStep
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.Undo
import app.lyrify.player.campCopy
import app.lyrify.player.pickedSource
import app.lyrify.player.queueNames
import app.lyrify.settings.LibrarySettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_back
import app.lyrify.sharedui.camp_rejoin
import app.lyrify.sharedui.check_back
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.lib_source_picked
import app.lyrify.sharedui.library_tab_songs
import app.lyrify.sharedui.open_queue
import app.lyrify.sharedui.player_not_on_phone
import app.lyrify.sharedui.player_pause
import app.lyrify.sharedui.player_play
import app.lyrify.sharedui.player_undo
import app.lyrify.sharedui.queue_add_all
import app.lyrify.sharedui.queue_all
import app.lyrify.sharedui.queue_cancel
import app.lyrify.sharedui.queue_delete
import app.lyrify.sharedui.queue_delete_button
import app.lyrify.sharedui.queue_delete_text
import app.lyrify.sharedui.queue_delete_title
import app.lyrify.sharedui.queue_deleted
import app.lyrify.sharedui.queue_from
import app.lyrify.sharedui.queue_from_start
import app.lyrify.sharedui.queue_gone
import app.lyrify.sharedui.queue_left_at
import app.lyrify.sharedui.queue_more
import app.lyrify.sharedui.queue_move_down
import app.lyrify.sharedui.queue_move_up
import app.lyrify.sharedui.queue_name_field
import app.lyrify.sharedui.queue_name_made
import app.lyrify.sharedui.queue_nothing
import app.lyrify.sharedui.queue_others
import app.lyrify.sharedui.queue_others_hint
import app.lyrify.sharedui.queue_place
import app.lyrify.sharedui.queue_playing_now
import app.lyrify.sharedui.queue_playlist_failed
import app.lyrify.sharedui.queue_playlist_field
import app.lyrify.sharedui.queue_playlist_saved
import app.lyrify.sharedui.queue_position
import app.lyrify.sharedui.queue_remove
import app.lyrify.sharedui.queue_remove_swipe
import app.lyrify.sharedui.queue_removed
import app.lyrify.sharedui.queue_rename
import app.lyrify.sharedui.queue_rename_title
import app.lyrify.sharedui.queue_renamed
import app.lyrify.sharedui.queue_resume
import app.lyrify.sharedui.queue_save
import app.lyrify.sharedui.queue_save_playlist
import app.lyrify.sharedui.queue_song_more
import app.lyrify.sharedui.queue_title
import app.lyrify.sharedui.queue_your_place
import app.lyrify.sharedui.queues_playing
import app.lyrify.sharedui.suggest_mark
import app.lyrify.sinceBootNanos
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// Queues (P1, QF3): the Queue sheet from the player, the Queues page (the queue playing, then Recent; no Saved part
// since the user's first day with 3.0.0), and a queue's own page. Both open with the song here in view, the page under
// its pinned buttons; a queue's list reorders by dragging its handle and loses a song by a swipe to the start; "Remove
// from queue" is the visible twin.

/**
 * The first row a queue's list (the Queue sheet's, a queue's page's) shows as it opens, so the song at [index] is in
 * view with the song before it above it; while it is among the first two, the list opens at its top, its [head] rows
 * (those above the songs) showing.
 */
@HiddenFromObjC
fun firstShown(index: Int, head: Int): Int = if (index <= 1) 0 else head + index - 1

/** A queue page's list: its head (row 0), then Resume and Play from start (row 1, pinned), then its songs. */
private const val BUTTONS_ROW = 1

/**
 * How a queue page's head shows with its list at [firstIndex] (the first row shown) and [firstOffset] px into it:
 * [folded] once the head (name, size, place) has scrolled away, the top bar naming the queue instead; [edge] while
 * songs run under the pinned buttons, which then show a hairline under them.
 */
@HiddenFromObjC
data class QueueHeadFold(val folded: Boolean, val edge: Boolean)

@HiddenFromObjC
fun queueHeadFold(firstIndex: Int, firstOffset: Int): QueueHeadFold =
    QueueHeadFold(folded = firstIndex >= BUTTONS_ROW, edge = firstIndex > BUTTONS_ROW || (firstIndex == BUTTONS_ROW && firstOffset > 0))

/**
 * The row a queue's page opens at, as before 3.1 (the user's ask once the buttons were pinned): the song here (the song
 * playing while it is the queue playing, [live], else the song it stopped at) in view with the song before it as the
 * first row, which [queuePageLift] then brings out from under the pinned buttons; while the song is among the first
 * two, or there is none, the page's top, its head showing.
 */
@HiddenFromObjC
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
@HiddenFromObjC
fun queuePageLift(buttons: Int, before: Int, hereTop: Int, hereEnd: Int, end: Int): Int =
    (buttons - before).coerceAtMost(end - hereEnd).coerceAtLeast(buttons - hereTop)

/**
 * Brings a queue page's [list] to its [opening] row ([queuePageOpening]) and, once that row is laid out and the pinned
 * buttons measured ([buttons], px), moves it as [queuePageLift] says. When the song here is not laid out at all (the
 * song before taller than the window), the song here goes right under the buttons.
 */
@HiddenFromObjC
suspend fun openQueuePage(list: LazyListState, opening: Int, buttons: () -> Int) {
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
@Composable
fun place(queue: Queue, ui: PlayerUi?): String {
    val live = ui?.takeIf { it.queue.id == queue.id }
    val position = live?.positionAt(sinceBootNanos() / 1_000_000) ?: queue.positionMs
    return stringResource(Res.string.queue_place, plainNumber(hereIndex(queue, ui) + 1L), plainNumber(queue.items.size.toLong()), clock(position))
}

/**
 * [queue]'s name as the app shows it, the same in every list: the user's name, else its source and the time it started
 * ("Album · Harbour Glass · 21:30", "Songs · 21:30"), numbered when another of [book]'s queues reads the same ([queueNames]).
 */
@Composable
fun queueLabel(book: QueueBook, queue: Queue): String = queueLabels(book)[queue.id] ?: madeName(queue)

/** Every queue's name in [book], by id ([queueLabel]). */
@Composable
fun queueLabels(book: QueueBook): Map<String, String> {
    val made = book.queues.associate { queue -> key(queue.id) { queue.id to madeName(queue) } }
    return remember(book, made) { queueNames(book.queues) { made.getValue(it.id) } }
}

/** An unnamed queue's name: its source and the time it started, in the phone's 12 or 24 hour clock. */
@Composable
private fun madeName(queue: Queue): String = stringResource(Res.string.queue_name_made, sourceLabel(queue.source, queue.items.size), clockTime(queue.startedAt))

/** A queue's source as its name has it: as [sourceLabel], but Songs by that word, and a picked queue by its size ("Picked · 3 songs"). */
@Composable
fun sourceLabel(source: QueueSource, songs: Int): String = when (source.kind) {
    SourceKind.SONGS -> stringResource(Res.string.library_tab_songs)
    SourceKind.PICKED -> stringResource(Res.string.lib_source_picked, pluralStringResource(Res.plurals.lib_songs, songs, plainNumber(songs.toLong())))
    else -> sourceLabel(source)
}

/** A queue's name without its kind, the default name of a playlist saved from it ("Harbour Glass"). */
@Composable
private fun plainName(queue: Queue): String =
    queue.name ?: queue.source.name.takeIf { it.isNotBlank() && queue.source.kind != SourceKind.PICKED } ?: sourceLabel(queue.source, queue.items.size)

/**
 * A queue's own page: its name and place, then Resume (or Play/Pause while it plays) and Play from start, pinned under
 * the top bar while the songs scroll ([QueueButtons]), then its songs. It opens at the song here, the song before it
 * right under the pinned buttons ([queuePageOpening], [queuePageLift]); among the first two songs, or with none, at its
 * top. Once the head has scrolled away the top bar names the queue ([queueHeadFold]). Delete sits in the top bar beside
 * Add to; it goes back to where the page was opened from, and its toast's Undo brings the queue back and opens it again.
 * This phone's copy of its Camp queue (a host's or a member's) shows as the Camp queue ([CampQueue], u3 fix 2) under Play or Pause, or Rejoin.
 */
@Composable
fun OneQueuePage(id: String) {
    // The rows sit on the page colour (.qpage .qin).
    val pageSurface = MaterialTheme.colorScheme.background
    val nav = LocalNavigator.current
    val graph = LocalUiGraph.current
    val connection = remember(graph) { graph.player }
    val book by connection.book.collectAsStateWithLifecycle()
    val ui by connection.ui.collectAsStateWithLifecycle()
    val library by connection.library.collectAsStateWithLifecycle()
    val toasts = LocalToasts.current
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
    val reorder = remember(list) { Reorder(list, pinned = "buttons") }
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
                        queue?.let { Text(queueLabel(book, it), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                },
                under = under,
                backdrop = backdrop,
                navigation = { ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), { nav.back() }) },
                actions = {
                    if (shown != null) {
                        val name = plainName(shown)
                        QueueActions(
                            shown,
                            book,
                            // A new queue of the Camp's songs is this phone's own, never a Camp's copy.
                            onAddAll = { sheets.show(OpenSheet.AddTo(shown.items.map { it.song }, shown.source.takeUnless { it.kind == SourceKind.CAMP } ?: pickedSource(""), name)) }.takeIf { graph.features.songSheets },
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
            EmptyState(EmptyArt.Icon(glyph(Glyph.QUEUES)), stringResource(Res.string.queue_gone), Modifier.padding(top = padding.calculateTopPadding()))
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
                        HeaderButton(if (on) glyph(Glyph.PAUSE_FILL) else glyph(Glyph.PLAY_ARROW_FILL), stringResource(if (!playing) Res.string.camp_rejoin else if (on) Res.string.player_pause else Res.string.player_play), enabled = true, primary = true, label = true) {
                            if (playing) {
                                connection.playPause()
                            } else {
                                lifecycle.launch {
                                    camp.rejoin()
                                    toasts.show(Toast(getString(Res.string.camp_back), glyph(Glyph.LOCAL_FIRE_DEPARTMENT)))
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
        val cut = if (playing && graph.features.suggestions) autoplayCut(queue, shownSongs) else null
        IndexedList(rememberListIndex(shownSongs, cut, headed = { it == cut }, rowKey = { it.uid }) { null }, list, PaddingValues(top = padding.calculateTopPadding() + with(LocalDensity.current) { buttonsHeight.toDp() }, bottom = padding.calculateBottomPadding()), after = if (cut == shownSongs.size) 1 else 0) {
            LazyColumn(Modifier.padding(top = padding.calculateTopPadding()), state = list, contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 16.dp)) {
                item(key = "head", contentType = "head") {
                    Column(Modifier.fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (playing) StatusPill(stringResource(Res.string.queues_playing), tone = null, icon = glyph(Glyph.GRAPHIC_EQ))
                        Text(queueLabel(book, queue), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                        Text(pluralStringResource(Res.plurals.lib_songs, queue.items.size, plainNumber(queue.items.size.toLong())), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(place(queue, ui), style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                queueSongs(queue, playing, library, names, connection, reorder, pageSurface, sheets, graph, onRemoved = { undo ->
                    lifecycle.launch { if (toasts.show(Toast(getString(Res.string.queue_removed), glyph(Glyph.PLAYLIST_REMOVE), action = undo?.let { getString(Res.string.player_undo) }))) undo?.undo() }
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
fun QueueButtons(playing: Boolean, on: Boolean, onResume: () -> Unit, onFromStart: () -> Unit) {
    val resume = stringResource(
        when {
            !playing -> Res.string.queue_resume
            on -> Res.string.player_pause
            else -> Res.string.player_play
        },
    )
    val resumeIcon = if (on) glyph(Glyph.PAUSE_FILL) else glyph(Glyph.PLAY_ARROW_FILL)
    val fromStart = stringResource(Res.string.queue_from_start)
    SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        fun measure(slot: String, content: @Composable () -> Unit) = subcompose(slot, content).map { it.measure(loose) }
        fun width(parts: Map<Boolean, List<Placeable>>) = PartWidth(parts.getValue(true).sumOf { it.width }, parts.getValue(false).sumOf { it.width })
        val gap = 8.dp.roundToPx()
        val resumes = listOf(true, false).associateWith { label ->
            measure("resume $label") { HeaderButton(resumeIcon, resume, enabled = true, primary = true, label = label, onClick = onResume) }
        }
        val starts = listOf(true, false).associateWith { label ->
            measure("start $label") { HeaderButton(glyph(Glyph.REPLAY), fromStart, enabled = true, primary = false, label = label, onClick = onFromStart) }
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
 * A queue page's top bar actions: Add all (the Add to sheet, L1's; none without [onAddAll]), Delete beside it (not for the queue playing), and
 * "⋯" with Rename and Save as playlist.
 */
@Composable
private fun QueueActions(
    queue: Queue,
    book: QueueBook,
    onAddAll: (() -> Unit)?,
    onRename: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    // The Camp queue's page with none of its songs on this phone yet: nothing to add or save.
    val songs = queue.items.isNotEmpty()
    if (songs && onAddAll != null) ChromeIconButton(glyph(Glyph.PLAYLIST_ADD), stringResource(Res.string.queue_add_all, pluralStringResource(Res.plurals.lib_songs, queue.items.size, plainNumber(queue.items.size.toLong()))), onAddAll)
    if (queueDeletable(queue, book)) ChromeIconButton(glyph(Glyph.DELETE), stringResource(Res.string.queue_delete_button), onDelete)
    Box {
        ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.queue_more), { menu = true })
        LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
            MenuRow(stringResource(Res.string.queue_rename), glyph(Glyph.EDIT), {
                menu = false
                onRename()
            })
            if (songs) {
                MenuRow(stringResource(Res.string.queue_save_playlist), glyph(Glyph.PLAYLIST_ADD), {
                    menu = false
                    onSave()
                })
            }
        }
    }
}

/** Whether a queue's page offers Delete: every queue but the one playing, which is never deleted. */
@HiddenFromObjC
fun queueDeletable(queue: Queue, book: QueueBook): Boolean = queue.id != book.currentId && book.queue(queue.id) != null

@HiddenFromObjC
enum class QueueDialog { RENAME, DELETE, SAVE_AS_PLAYLIST }

/**
 * Rename, Delete (asks first, removes only the queue) and Save as playlist. Delete leaves the page, [onDeleting] the
 * queue it keeps drawing as it goes. The toasts run in the activity's scope, so they and Delete's Undo outlive the
 * dialog, the page, and the More sheet Rename is opened from on the Queues page.
 */
@Composable
fun QueueDialogs(dialog: QueueDialog?, queue: Queue?, book: QueueBook, connection: PlayerUiPort, onDone: () -> Unit, onDeleting: (Queue) -> Unit) {
    if (dialog == null || queue == null) return
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycleScope
    when (dialog) {
        QueueDialog.RENAME -> NameDialog(stringResource(Res.string.queue_rename_title), stringResource(Res.string.queue_name_field), queueLabel(book, queue), stringResource(Res.string.queue_rename), glyph(Glyph.EDIT), onDone) { name ->
            connection.rename(queue.id, name)
            lifecycle.launch { toasts.show(Toast(getString(Res.string.queue_renamed), glyph(Glyph.EDIT))) }
        }
        QueueDialog.SAVE_AS_PLAYLIST -> SaveAsPlaylistDialog(queue, connection, onDone)
        QueueDialog.DELETE -> ConfirmDialog(
            title = stringResource(Res.string.queue_delete_title),
            text = stringResource(Res.string.queue_delete_text),
            confirm = stringResource(Res.string.queue_delete),
            dismiss = stringResource(Res.string.queue_cancel),
            onConfirm = {
                onDone()
                connection.delete(queue.id)?.let { undo ->
                    onDeleting(queue)
                    nav.back()
                    lifecycle.launch {
                        if (toasts.show(Toast(getString(Res.string.queue_deleted), glyph(Glyph.DELETE), action = getString(Res.string.player_undo)))) {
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
private fun SaveAsPlaylistDialog(queue: Queue, connection: PlayerUiPort, onDone: () -> Unit) {
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    NameDialog(stringResource(Res.string.queue_save_playlist), stringResource(Res.string.queue_playlist_field), plainName(queue), stringResource(Res.string.queue_save), glyph(Glyph.PLAYLIST_ADD), onDone) { name ->
        // No empty playlist: a Camp queue with none of its songs on this phone says it could not be saved.
        connection.saveAsPlaylist(queue.items.map { it.song }, name) { saved ->
            scope.launch {
                if (saved != null) toasts.show(Toast(getString(Res.string.queue_playlist_saved, saved), glyph(Glyph.PLAYLIST_ADD)))
                else toasts.show(Toast(getString(Res.string.queue_playlist_failed), glyph(Glyph.SYNC_PROBLEM), Tone.ERROR))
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
        dismiss = stringResource(Res.string.queue_cancel),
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
    val graph = LocalUiGraph.current
    val connection = remember(graph) { graph.player }
    val book by connection.book.collectAsStateWithLifecycle()
    if (campCopy(rememberCampView(), book.current, playing = true)) {
        CampQueue(onClose, window = false)
        return
    }
    val library by connection.library.collectAsStateWithLifecycle()
    val toasts = LocalToasts.current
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
            EmptyState(EmptyArt.Icon(glyph(Glyph.QUEUES)), stringResource(Res.string.queue_nothing))
            return@Column
        }
        val others = book.others
        val labels = queueLabels(book)
        // The sheet opens with the song playing in view, under the head.
        val list = rememberLazyListState(firstShown(queue.index, head = 1))
        // Another queue come to play has no song held: its own songs show, and the list stands.
        val reorder = remember(list, queue.id) { Reorder(list) }
        SettleReorder(queue.items, reorder)
        EdgeScroll(list, reorder.finger, { reorder.held.takeIf { reorder.holding } }, { reorder.offset }) { dy, row, _ -> reorder.drag(queue, dy, row) }
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(bottom = toastRoom())) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 20.dp, end = 12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(Res.string.queue_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                        Text(
                            stringResource(Res.string.queue_from, labels.getValue(queue.id), stringResource(Res.string.queue_position, plainNumber(queue.index + 1L), plainNumber(queue.items.size.toLong()))),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            color = colors.onSurfaceVariant,
                        )
                    }
                    LyrifyButton(stringResource(Res.string.queue_all), { open(Page.Queues) }, kind = ButtonKind.GHOST, compact = true)
                }
            }
            queueSongs(queue, playing = true, library, names, connection, reorder, sheetSurface, sheets, graph, onRemoved = { undo ->
                lifecycle.launch { if (toasts.show(Toast(getString(Res.string.queue_removed), glyph(Glyph.PLAYLIST_REMOVE), action = undo?.let { getString(Res.string.player_undo) }))) undo?.undo() }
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
fun OtherQueues(others: List<Queue>, labels: Map<String, String>, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        HorizontalDivider(Modifier.padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        SectionTitle(stringResource(Res.string.queue_others), Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp))
        Text(
            stringResource(Res.string.queue_others_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        RecentChips(others, labels, onOpen)
    }
}

/** The most of a window's height ([window]) the Queue sheet's foot takes ([QueueSheetFoot]); the songs get the rest. */
@HiddenFromObjC
fun queueSheetFootMax(window: Dp): Dp = window * FOOT_SHARE

/**
 * The Queue sheet's foot: Save as playlist, then the other queues ([OtherQueues]). It keeps to [maxHeight] and scrolls
 * past it, so in a short window (a phone on its side, split screen, a large font) the songs above it keep their room.
 */
@Composable
fun QueueSheetFoot(others: List<Queue>, labels: Map<String, String>, maxHeight: Dp, onSave: () -> Unit, onOpen: (String) -> Unit) {
    Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState())) {
        LyrifyButton(stringResource(Res.string.queue_save_playlist), onSave, Modifier.fillMaxWidth().padding(16.dp), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.PLAYLIST_ADD))
        if (others.isNotEmpty()) OtherQueues(others, labels, onOpen)
    }
}

/**
 * The Queue sheet's other queues as chips: [others] by their names in [labels] ([queueLabels]), each one capped in
 * width. A lazy row, as every kept queue shows here; a tap opens that queue's page by its id ([onOpen]).
 */
@Composable
fun RecentChips(others: List<Queue>, labels: Map<String, String>, onOpen: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp)) {
        items(others, key = { it.id }, contentType = { "chip" }) { other ->
            LyrifyChip(selected = false, onClick = { onOpen(other.id) }, role = Role.Button, icon = glyph(Glyph.QUEUES)) {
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
    connection: PlayerUiPort,
    reorder: Reorder,
    surface: Color,
    sheets: SongSheets,
    graph: UiGraph,
    onRemoved: (Undo?) -> Unit,
) {
    // Each row acts on its place in the queue itself, also while a drag shows another order.
    val places = queue.items.withIndex().associate { (index, item) -> item.uid to index }
    val shown = reorder.shown(queue)
    val cut = if (playing && graph.features.suggestions) autoplayCut(queue, shown) else null
    if (playing && graph.features.suggestions && queue.shuffleStep == ShuffleStep.SMART) item(key = "smart shuffle", contentType = "suggestions") { graph.SmartShuffleCard() }
    songs(queue, if (cut == null) shown else shown.take(cut), places, playing, library, names, connection, reorder, surface, sheets, onRemoved)
    if (cut != null) {
        item(key = "autoplay", contentType = "suggestions") { graph.AutoplayCard(queue) }
        songs(queue, shown.drop(cut), places, playing, library, names, connection, reorder, surface, sheets, onRemoved)
    }
}

/**
 * Where Autoplay's card goes among [shown] (the queue's songs in the order shown): before the first song Autoplay put
 * there; at the end while none is there yet and the queue's last song is near; null in a book's queue, and otherwise.
 */
@HiddenFromObjC
fun autoplayCut(queue: Queue, shown: List<QueueItem>): Int? {
    if (queue.source.kind == SourceKind.BOOK || shown.isEmpty()) return null
    val first = shown.indexOfFirst { it.suggested == Suggested.AUTOPLAY }
    return when {
        first >= 0 -> first
        queue.index >= queue.items.lastIndex - 1 -> shown.size
        else -> null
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
    connection: PlayerUiPort,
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

/** "Show file names", for the songs' titles. */
@Composable
fun rememberNames(): LibrarySettings {
    val graph = LocalUiGraph.current
    val flow = remember(graph) { graph.settings.settings.map { it.library } }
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
    connection: PlayerUiPort,
    reorder: Reorder,
    surface: Color,
    motion: Modifier,
    sheets: SongSheets,
    onRemoved: (Undo?) -> Unit,
) {
    val graph = LocalUiGraph.current
    val song = library?.resolver?.find(item.song)
    // A suggestion's reason, after the song before it (Often follows ...).
    val before = queue.items.getOrNull(index - 1)?.let { library?.resolver?.find(it.song) }
    val found = song?.takeIf { item.suggested != null && graph.features.suggestions }?.let { graph.rememberReason(it, before) }
    // A row keeps its height while a song is held: grown as its reason comes, it would move the held one off the finger.
    var kept by remember { mutableStateOf(found) }
    if (!reorder.holding) kept = found
    val reason = kept
    SideEffect { if (found != reason) reorder.grows = true }
    val mark = if (item.suggested != null) stringResource(Res.string.suggest_mark) else null
    val title = song?.let { displayTitle(it, names) } ?: item.song.path.substringAfterLast('/')
    val here = index == queue.index
    val sub = when {
        here && !playing -> stringResource(Res.string.queue_left_at, clock(queue.positionMs))
        song == null && library != null -> stringResource(if (queue.source.kind == SourceKind.OPENED) Res.string.open_queue else Res.string.player_not_on_phone)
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
        here && playing -> stringResource(Res.string.queue_playing_now, title)
        here -> stringResource(Res.string.queue_your_place, title)
        else -> title
    }
    // TalkBack hears the length in words after the artist, as on a song row.
    val description = listOfNotNull(label, sub, lengthWords(song?.durationMs ?: 0).ifEmpty { null }, mark, reason).joinToString(", ")
    val removeWord = stringResource(Res.string.queue_remove)
    val upWord = stringResource(Res.string.queue_move_up)
    val downWord = stringResource(Res.string.queue_move_down)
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
                Icon(painterOf(glyph(Glyph.PLAYLIST_REMOVE)), contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(Res.string.queue_remove_swipe), color = MaterialTheme.colorScheme.onErrorContainer)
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
                        CustomAccessibilityAction(removeWord) { remove(); true },
                        if (index > 0) CustomAccessibilityAction(upWord) { connection.move(queue.id, index, index - 1); true } else null,
                        if (index < queue.items.lastIndex) CustomAccessibilityAction(downWord) { connection.move(queue.id, index, index + 1); true } else null,
                    )
                }
                .padding(start = 8.dp),
        ) {
            // The handle starts the row where the cover would, the cover and the words moving over by its width (fx15).
            QueueHandle(queue, item.uid, title, reorder, connection, muted, { it.items.indices }, move = { q, f, t -> connection.move(q.id, f, t) }) { rowPx }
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
                            Icon(painterOf(if (playing) glyph(Glyph.GRAPHIC_EQ) else glyph(Glyph.RESUME)), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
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
            // The song sheet, as on every list (a suggestion's own choices in it); a song not on the phone, or a phone without the sheet, can only leave the queue.
            Box {
                ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.queue_song_more, title), { if (song != null && graph.features.songSheets) sheets.show(OpenSheet.Menu(item.song, SheetPlace.Queue(queue.id, item.uid))) else menu = true }, glass = false, tint = muted)
                LyrifyMenu(expanded = menu, onDismiss = { menu = false }) {
                    MenuRow(stringResource(Res.string.queue_remove), glyph(Glyph.PLAYLIST_REMOVE), {
                        menu = false
                        remove()
                    })
                }
            }
        }
    }
}

/** A queue row's height (.qrow, 60 dp), taller when its two lines need it at a large font scale; a drag moves a song by whole rows. */
private val ROW = 60.dp

/** The share of the window's height the Queue sheet's foot may take before it scrolls. */
private const val FOOT_SHARE = 0.4f

/** A Recent chip's widest name; a longer one ends in an ellipsis. */
private val CHIP_NAME_MAX = 220.dp

/** The current row's fill: the brand's container at 70% over the list's colour (.qrow.cur). */
@HiddenFromObjC
const val CURRENT_ALPHA = 0.7f

/** The dimming over the cover of the song here (--eqo-bg). */
private val QueueOverlay = Color(0x80141028)

/** A queue row's title (15.5/21) and line (13.5/19). */
private val QueueTitle = body(15.5f, 21)
private val QueueLine = body(13.5f, 19)

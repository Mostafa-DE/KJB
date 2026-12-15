package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.R
import app.lyrify.books.Book
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.marksOf
import app.lyrify.reading.Ask
import app.lyrify.reading.PDF
import app.lyrify.reading.PdfText
import app.lyrify.reading.Place
import app.lyrify.reading.ReadAlong
import app.lyrify.reading.ShelfGraph
import app.lyrify.reading.ShelfId
import app.lyrify.reading.ShelfView
import app.lyrify.reading.answered
import app.lyrify.reading.groupField
import app.lyrify.reading.groupParts
import app.lyrify.reading.resolved
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.ZoneId

// A book's page on the shelf (reader-design-r12a.md 4.2, reader S1b): the book as its record keeps it, here or not.

/** A book's page: the shelf's view of its record; it closes when the book leaves the shelf. */
@Composable
fun BookPageView(view: FullScreen.BookPage) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    // Answers, and Remove's toast with its Undo, outlive the page.
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val connection = remember(context) { PlayerGraph.connection(context) }
    val shown = ShelfGraph.view.collectAsStateWithLifecycle().value
    val library = rememberLibraryUi()?.library
    val books = library?.books.orEmpty().associateBy { it.id }
    val state = rememberBooks()
    val extras = remember(context) { PlayerExtras.of(context) }.state.collectAsStateWithLifecycle().value
    var menu by rememberSaveable { mutableStateOf(false) }
    var missing by remember { mutableStateOf<Book?>(null) }
    // 3.3: the highlights the reader could not find in this device's text.
    val unplaced = produceState(emptySet<ShelfId>(), shown) { value = withContext(Dispatchers.IO) { ShelfGraph.store(context).unplaced(PdfText.LAYER) }.orEmpty() }.value
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (shown == null) {
            // Before the first pass (a page restored at start) or with no store: the way back still shows.
            PageFrame(topBar = { under, backdrop -> BackTopBar("", under, backdrop) { nav.close(view) } }) {}
            return@Box
        }
        val shelf = shown
        val members = shelf.identity.groupOf(ShelfId(view.recordId))
        LaunchedEffect(shelf) { if (members.none { it in shelf.shelf.records && !shelf.shelf.shownRemoved(it) }) nav.close(view) }
        val book = shelf.attached.entries.firstOrNull { it.value in members }?.let { books[it.key] }
        BookPageScreen(
            shelf, members.first(), books,
            onBack = { nav.close(view) },
            // With no copy attached, Start over and Mark finished have no book to change: the one action is Remove, with its Undo.
            onMenu = { if (book != null) menu = true else scope.launch { toasts.removeFromShelf(resources, members, forget = { ReadAlong.forget(context, members) }) { ShelfGraph.change(context, change = it) } } },
            onListen = { if (!play(connection, it, state, library, nav)) missing = it },
            bookmarks = { book ->
                val marks = extras.marksOf(book.parts.first().path, book, library, state)
                if (marks.isNotEmpty()) {
                    SectionTitle(stringResource(R.string.bookmarks_title), Modifier.padding(top = 16.dp, bottom = 4.dp))
                    BookmarkList(marks, book) { at ->
                        jumpTo(context, at.song, at.mark.positionMs)
                        nav.show(FullScreen.Player)
                    }
                }
            },
            onAnswer = { x, y, same -> scope.launch { ShelfGraph.change(context) { stored, clock -> stored.answered(x, y, same, clock) } } },
            onPick = { scope.launch { ShelfGraph.pick(context, it) } },
            onRead = { nav.show(FullScreen.Reader(members.first().hex)) },
            onFind = { scope.launch { ShelfGraph.find(context) } },
            unplaced = unplaced,
        )
        // A book comes from the library, so with one shown the library is read.
        if (library != null) {
            if (menu && book != null) BookActionsSheet(book, state, library, members, onBookPage = null) { menu = false }
            missing?.let { MissingPartSheet(it, library) { missing = null } }
        }
    }
}

/**
 * The page of [id]'s group in [view]: its head, Listen or Continue while its files are here ([books], the library's by
 * id), the shelf's questions about it, its bookmarks while a copy is here ([bookmarks]), History by day
 * from every device, and each device's last place. A PDF's (4.2): Read or Continue in the reader ([onRead]) while its
 * file is here, else Look again ([onFind], 3.2's find), and its highlights, notes and quotes, each one 3.3 could not find
 * in this device's text ([unplaced]) kept and marked so.
 */
@Composable
internal fun BookPageScreen(
    view: ShelfView,
    id: ShelfId,
    books: Map<String, Book>,
    onBack: () -> Unit,
    onMenu: () -> Unit,
    onListen: (Book) -> Unit,
    bookmarks: @Composable (Book) -> Unit,
    onAnswer: (ShelfId, ShelfId, Boolean) -> Unit,
    onPick: (Map<Pair<String, ShelfId>, Boolean>) -> Unit,
    onRead: () -> Unit = {},
    onFind: () -> Unit = {},
    unplaced: Set<ShelfId> = emptySet(),
) {
    val shelf = view.shelf
    val pdf = view.text(id, "kind") == PDF
    val members = view.identity.groupOf(id)
    val live = view.attached.entries.firstOrNull { it.value in members }?.let { books[it.key] }
    val parts = shelf.groupParts(members).sortedBy { it.index ?: Long.MAX_VALUE }
    val total = parts.sumOf { it.length }
    // A spot's part number, and where it is in the whole book; null on a key the group doesn't hold.
    val spot = { at: Place.Audio -> parts.indexOfFirst { it.key == shelf.resolved(at.partKey) }.takeIf { it >= 0 }?.let { i -> i + 1 to parts.take(i).sumOf { it.length } + at.ms } }
    val place = shelf.groupPlace(members)?.place as? Place.Audio
    val page = shelf.groupPlace(members)?.place as? Place.Page
    val finishedAt = (shelf.groupField(members, "finishedAt") as? JsonPrimitive)?.longOrNull
    val readMs = shelf.readMs(members)
    val zone = ZoneId.systemDefault()
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    PageFrame(
        topBar = { under, backdrop ->
            BackTopBar("", under, backdrop, actions = {
                if (live != null) {
                    ChromeIconButton(R.drawable.ic_more_horiz, stringResource(R.string.books_more), onMenu)
                } else if (members.first() !in view.here && view.asks.none { it is Ask.Conflict && it.groups.any(members::contains) }) {
                    // Remove tombstones the record's keys: only once no copy of it may be in the library.
                    ChromeIconButton(R.drawable.ic_delete, stringResource(R.string.shelf_remove), onMenu)
                }
            }, onBack = onBack)
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = ScreenPadding, end = ScreenPadding, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                SongCover(rememberShelfCover(view, id), size = 120.dp, shape = RoundedCornerShape(20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(view.text(id, "title").orEmpty(), style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    view.text(id, "author")?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    listOfNotNull(
                        if (pdf) pluralStringResource(R.plurals.shelf_pdf, total.toInt(), total.toInt()) else stringResource(R.string.shelf_audiobook, duration(total)),
                        page?.takeIf { pdf && total > 0 }?.let { stringResource(R.string.reader_page_of, it.page + 1, total) },
                        stringResource(if (pdf) R.string.shelf_read else R.string.shelf_listened, duration(readMs)).takeIf { readMs > 0 },
                        finishedAt?.let { stringResource(R.string.shelf_finished_on, dayText(Instant.ofEpochMilli(it).atZone(zone).toLocalDate(), year = true)) },
                        stringResource(R.string.shelf_not_here).takeIf { members.first() !in view.here },
                    ).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
                    if (place != null && total > 0) spot(place)?.let { ThinProgress(it.second.toFloat() / total) }
                    if (page != null && pdf && total > 0) ThinProgress((page.page + 1).toFloat() / total)
                }
            }
            if (pdf) {
                if (members.first() in view.here) {
                    LyrifyButton(stringResource(if (page == null) R.string.reader_read else R.string.books_continue), onClick = onRead, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                } else {
                    LyrifyButton(stringResource(R.string.shelf_look_again), onClick = onFind, kind = ButtonKind.SECONDARY, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                }
                val marks = shelf.annotationsOf(members).mapNotNull { mark -> anchorOf(mark)?.let { mark to it } }.sortedBy { it.second.second.startPage }
                listOf(R.string.shelf_highlights to marks.filter { kindOf(it.first) != QUOTE }, R.string.shelf_quotes to marks.filter { kindOf(it.first) == QUOTE }).forEach { (title, rows) ->
                    if (rows.isNotEmpty()) SectionTitle(stringResource(title), Modifier.padding(top = 16.dp, bottom = 4.dp))
                    rows.forEach { (mark, anchor) ->
                        ShelfLine(
                            anchor.first.exact.take(SHELF_QUOTE_CHARS),
                            listOfNotNull(mark.note, stringResource(R.string.shelf_spot_not_found).takeIf { mark.id in unplaced }).joinToString("\n").ifEmpty { null },
                            stringResource(R.string.reader_page, anchor.second.startPage + 1),
                        )
                    }
                }
            }
            if (live != null && members.first() in view.here) {
                LyrifyButton(stringResource(if (place == null || finishedAt != null) R.string.shelf_listen else R.string.books_continue), onClick = { onListen(live) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
            }
            view.asks.forEach { ask ->
                when {
                    ask is Ask.Mixed && (ask.record in members || ask.other in members) -> {
                        val other = if (ask.record in members) ask.other else ask.record
                        ShelfAsk(stringResource(R.string.shelf_mixed, view.text(other, "title").orEmpty())) { onAnswer(ask.record, ask.other, it) }
                    }
                    ask is Ask.Conflict && ask.groups.any { it in members } -> {
                        val group = ask.groups.first { it in members }
                        val title = view.text(group, "title").orEmpty()
                        // Two copies of one book share its title: the copy's folder tells them apart.
                        ShelfAsk(stringResource(R.string.shelf_conflict, books[ask.book]?.let { copy -> copy.title.takeIf { it != title } ?: copy.folder } ?: ask.book.substringAfterLast('/'), title)) {
                            onPick(if (it) ask.groups.associate { other -> (ask.book to other) to (other == group) } else mapOf((ask.book to group) to false))
                        }
                    }
                }
            }
            live?.let { bookmarks(it) }
            val days = shelf.sessions.values.filter { it.recordId in members }.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() }.toSortedMap(reverseOrder())
            if (days.isNotEmpty()) SectionTitle(stringResource(R.string.edit_history), Modifier.padding(top = 16.dp, bottom = 4.dp))
            days.forEach { (day, runs) -> ShelfLine(dayText(day, weekday = true), null, duration(runs.sumOf { it.activeMs })) }
            val places = shelf.placesList(members).filter { it.place is Place.Audio || it.place is Place.Page }
            if (places.isNotEmpty()) SectionTitle(stringResource(R.string.shelf_places), Modifier.padding(top = 16.dp, bottom = 4.dp))
            places.forEach { line ->
                val at = line.place
                ShelfLine(
                    if (line.device == view.device) stringResource(R.string.shelf_this_device) else line.name,
                    if (at is Place.Audio) spot(at)?.let { stringResource(R.string.shelf_part_at, it.first, clock(at.ms)) } else stringResource(R.string.reader_page, (at as Place.Page).page + 1),
                    dayText(Instant.ofEpochMilli(line.savedAt.at).atZone(zone).toLocalDate()),
                )
            }
        }
    }
}

/** A question the shelf asks about this book (3.1, 13.4): "Same" answers it true, "Not the same" false. */
@Composable
private fun ShelfAsk(text: String, onAnswer: (Boolean) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LyrifyButton(stringResource(R.string.shelf_same), { onAnswer(true) }, kind = ButtonKind.SECONDARY, compact = true)
            LyrifyButton(stringResource(R.string.edit_not_same), { onAnswer(false) }, kind = ButtonKind.SECONDARY, compact = true)
        }
    }
}

/** A row of History or Places: what it is ([title], and [line] under it), and [end] at its end in the quieter ink. */
@Composable
private fun ShelfLine(title: String, line: String?, end: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            line?.let { Text(it, style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Text(end, style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A highlight's words in its row on the book page. */
private const val SHELF_QUOTE_CHARS = 140

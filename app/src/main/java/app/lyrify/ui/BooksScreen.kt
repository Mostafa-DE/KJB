package app.lyrify.ui

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.R
import app.lyrify.books.Book
import app.lyrify.books.BookNow
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStatus
import app.lyrify.books.BooksGraph
import app.lyrify.books.Chapter
import app.lyrify.books.bookNow
import app.lyrify.books.bookNowAt
import app.lyrify.books.bookSource
import app.lyrify.books.bookStatus
import app.lyrify.books.booksInOrder
import app.lyrify.books.chapterPlace
import app.lyrify.books.chapterTicks
import app.lyrify.books.continueBook
import app.lyrify.books.folderMarks
import app.lyrify.books.hoursAndMinutes
import app.lyrify.books.nextChapter
import app.lyrify.books.playPlaceOf
import app.lyrify.books.playingBook
import app.lyrify.books.previousChapter
import app.lyrify.library.Folder
import app.lyrify.library.Library
import app.lyrify.player.PlayerConnection
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.Speed
import app.lyrify.player.marksOf
import app.lyrify.reading.Shelf
import app.lyrify.reading.PDF
import app.lyrify.reading.ReadAlong
import app.lyrify.reading.ShelfGraph
import app.lyrify.reading.ShelfClock
import app.lyrify.reading.ShelfId
import app.lyrify.reading.ShelfView
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Audiobook mode on screen (features 2026-11-15, item 13): "Mark as book" and "Not a book" in the song and folder menus,
// the Books tab with its Continue row and cards, the chapter sheet, and the player's book parts.

/** Whether Library shows [tab] now: the Books tab only while the library holds a book, or the shelf ([view]) a not-here card. */
fun libraryTabShows(tab: LibraryTab, library: Library?, view: ShelfView?): Boolean =
    tab != LibraryTab.BOOKS || library?.books?.isNotEmpty() == true || view != null && shelfOf(emptyList(), view).second.isNotEmpty()

// The menus

/** A book row of the song or folder menu acted on: [change] to `books.json`, then its toast, whose Undo puts the marks back. */
internal suspend fun ToastState.markBooks(context: Context, resources: Resources, marked: Boolean, change: (BookState) -> BookState) {
    val store = BooksGraph.store(context)
    val before = store.state.value.marks
    store.change(change)
    val undo = show(Toast(resources.getString(if (marked) R.string.book_marked else R.string.book_unmarked), R.drawable.ic_auto_stories, action = resources.getString(R.string.player_undo)))
    if (undo) store.change { it.copy(marks = before) }
}

/**
 * A folder page's book row in its "⋯" ([FolderMenu]): "Mark as book", or "Not a book" while one of its own files is in a
 * book; [close] shuts the menu.
 */
@Composable
internal fun BookFolderRow(folder: Folder, library: Library, close: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    // The toast and its Undo outlive the menu: they run in the activity's scope, not the menu's.
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val holdsBook = remember(folder, library) { folder.allSongs.any { folder.path in folderMarks(it) && library.bookOf(it.path) != null } }
    MenuRow(stringResource(if (holdsBook) R.string.book_not else R.string.book_mark), R.drawable.ic_auto_stories, onClick = {
        close()
        val own = folder.allSongs.filter { folder.path in folderMarks(it) }.map { it.path }
        scope.launch { toasts.markBooks(context, resources, marked = !holdsBook) { it.toggledFolder(folder.path, own, holdsBook).withFiles(folder.allSongs) } }
    })
}

// The Books tab

/** `books.json` as it is now, for the screens. */
@Composable
internal fun rememberBooks(): BookState {
    val context = LocalContext.current
    return remember(context) { BooksGraph.store(context).state }.collectAsStateWithLifecycle().value
}

/**
 * [book] plays from where it stands in [library] ("Continue", a tap on its card, the book page's Listen), and the player
 * opens; false, nothing played, at an end shown only ([playPlaceOf]), for the missing-part notice ([MissingPartSheet]).
 */
internal fun play(connection: PlayerConnection, book: Book, state: BookState, library: Library?, nav: Navigator): Boolean {
    // The book page's library is null only before the first read, when it shows no book.
    library ?: return false
    val place = state.playPlaceOf(book, library) ?: return false
    connection.playFrom(book.parts.map { it.ref }, place.partIndex, place.positionMs, bookSource(book))
    nav.show(FullScreen.Player)
    return true
}

/** Books as the bar's own item (KJB 3.1): the Books tab's list under the bar's header; its icon tapped again goes to the top. */
@Composable
fun BooksPage() {
    val nav = LocalNavigator.current
    val ui = rememberLibraryUi() ?: return
    PageFrame(topBar = { under, backdrop -> MainTopBar(DockTab.BOOKS, under, backdrop) }) { padding ->
        ui.library?.let { BooksTab(it, padding, nav.state.reselectsOf(DockTab.BOOKS), inLibrary = false, head = null) }
    }
}

/**
 * Books, after Folders in Library, shown while the library holds a book: the Continue row (the book played last, not
 * finished), then every book as a card with its cover, title, author and where it stands, played ones first. A tap
 * plays from the book's place; a long press offers Start over, Mark finished and Not a book, and lists its bookmarks.
 */
@Composable
internal fun BooksTab(library: Library, padding: PaddingValues, reselect: Int, inLibrary: Boolean, head: LibraryHead?) {
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val state = rememberBooks()
    val chapters = remember(context) { BooksGraph.chapters(context) }
    val connection = remember(context) { PlayerGraph.connection(context) }
    val view = ShelfGraph.view.collectAsStateWithLifecycle().value
    // The single files' chapters, read once each for their cards.
    LaunchedEffect(library) { library.books.forEach { chapters.ensure(it, library) } }
    val (shelved, away) = remember(library, view) { shelfOf(library.books, view) }
    val books = remember(shelved, state, library) { booksInOrder(shelved, state, library) }
    val going = remember(shelved, state, library) { continueBook(shelved, state, library) }
    var acting by remember { mutableStateOf<Book?>(null) }
    var missing by remember { mutableStateOf<Book?>(null) }
    val grid = rememberLazyGridState()
    ReselectToTop(reselect) { grid.animateScrollToItem(0) }
    val reduced = LocalReducedMotion.current
    // Played first, in no order of letters: a long shelf has the handle (item 146), as Albums beside it has the strip.
    IndexedList(rememberListIndex(books, rowKey = { it.id }) { null }, grid, padding, after = away.size) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(BOOK_CARD_MIN),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (inLibrary) {
                // Nothing until what leads the shelf is known, so it never moves in above the books.
                if (head == null) return@LazyVerticalGrid
                recapCard(LibraryTab.BOOKS, head)
                huddleFriends(LibraryTab.BOOKS, head)
            }
            if (going != null) {
                item(key = "continue heading", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                    Box(rowMotion(reduced)) { BooksHeading(stringResource(R.string.books_continue)) }
                }
                item(key = "continue", span = { GridItemSpan(maxLineSpan) }, contentType = "continue") {
                    ContinueCard(going, bookStatus(going, state, library), rowMotion(reduced)) { if (!play(connection, going, state, library, nav)) missing = going }
                }
            }
            item(key = "books heading", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                Box(rowMotion(reduced)) { BooksHeading(stringResource(R.string.library_tab_books)) }
            }
            items(books, key = { "book ${it.id}" }, contentType = { "book" }) { book ->
                val status = bookStatus(book, state, library)
                BookCard(
                    SongArt(book.parts.first().path, book.parts.first().ref.mediaStoreId), book.title, book.author, statusWords(status), stringResource(R.string.player_play), rowMotion(reduced),
                    onLongPress = { acting = book },
                    onClick = { if (!play(connection, book, state, library, nav)) missing = book },
                ) { StatusLines(status) }
            }
            if (view != null) {
                items(away, key = { "away ${it.hex}" }, contentType = { "book" }) { id ->
                    if (id !in view.here) {
                        NotHereCard(view, id, rowMotion(reduced)) { nav.show(FullScreen.BookPage(id.hex)) }
                    } else {
                        val words = stringResource(R.string.reader_pdf)
                        BookCard(
                            rememberShelfCover(view, id), view.text(id, "title").orEmpty(), view.text(id, "author"), words, stringResource(R.string.reader_read), rowMotion(reduced),
                            onLongPress = { nav.show(FullScreen.BookPage(id.hex)) },
                            onClick = { nav.show(FullScreen.Reader(id.hex)) },
                        ) { Text(words, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                    }
                }
            }
        }
    }
    acting?.let { book ->
        val members = view?.attached?.get(book.id)?.let(view.identity::groupOf)
        BookActionsSheet(book, state, library, members, onBookPage = view?.pageOf(book.id)?.let { { nav.show(FullScreen.BookPage(it.hex)) } }) { acting = null }
    }
    missing?.let { MissingPartSheet(it, library) { missing = null } }
}

@Composable
private fun BooksHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 12.dp).semantics { heading() })
}

/** The Continue row: one wide card with the cover, the title, where it is, a thin progress bar and the time left. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCard(book: Book, status: BookStatus, modifier: Modifier, onPlay: () -> Unit) {
    val words = listOfNotNull(book.title, statusWords(status)).joinToString(", ")
    val action = stringResource(R.string.books_continue)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(role = Role.Button, onClickLabel = action, onClick = onPlay)
            .semantics(mergeDescendants = true) { contentDescription = words }
            .padding(12.dp),
    ) {
        Box(Modifier.clearAndSetSemantics {}) { SongCover(SongArt(book.parts.first().path, book.parts.first().ref.mediaStoreId), size = 72.dp, shape = RoundedCornerShape(16.dp)) }
        Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            StatusLines(status)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(48.dp).clip(CircleShape).background(LocalChromeColors.current.action).clearAndSetSemantics {},
        ) { PlayPauseIcon(false, tint = LocalChromeColors.current.onAction, modifier = Modifier.size(26.dp)) }
    }
}

/**
 * A book's card: its [cover] filling the width, its title, its author and [lines] on where it stands, which TalkBack
 * hears as [words]; a tap does [onClick] ([clickLabel]), a long press [onLongPress] when there is one.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookCard(cover: Any?, title: String, author: String?, words: String, clickLabel: String, modifier: Modifier, onLongPress: (() -> Unit)?, onClick: () -> Unit, lines: @Composable () -> Unit) {
    val more = stringResource(R.string.books_more)
    Column(
        modifier
            .clip(RoundedCornerShape(22.dp))
            .combinedClickable(role = Role.Button, onClickLabel = clickLabel, onLongClickLabel = onLongPress?.let { more }, onLongClick = onLongPress, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(title, author, words).joinToString(", ") }
            .padding(bottom = 8.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            SongCover(cover, size = maxWidth, shape = RoundedCornerShape(20.dp))
        }
        Column(Modifier.clearAndSetSemantics {}.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            author?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            lines()
        }
    }
}

/** Where a book stands, in the card's quieter ink: "Chapter 7 of 22", a thin progress bar and "2 h 10 m left". */
@Composable
private fun StatusLines(status: BookStatus) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.bodySmall.tabular()
    when (status) {
        is BookStatus.NotStarted -> Text(stringResource(R.string.lib_after, stringResource(R.string.book_not_started), duration(status.totalMs)), style = style, color = quiet, maxLines = 1)
        BookStatus.Finished -> Text(stringResource(R.string.book_finished), style = style, color = quiet, maxLines = 1)
        is BookStatus.Listening -> {
            status.chapter?.let { Text(stringResource(R.string.book_chapter_of, it, status.chapters), style = style, color = quiet, maxLines = 1) }
            ThinProgress(status.progress)
            Text(stringResource(R.string.book_left, duration(status.leftMs)), style = style, color = quiet, maxLines = 1)
        }
    }
}

/** What TalkBack reads for a book's state, one line. */
@Composable
private fun statusWords(status: BookStatus): String = when (status) {
    is BookStatus.NotStarted -> stringResource(R.string.lib_after, stringResource(R.string.book_not_started), duration(status.totalMs))
    BookStatus.Finished -> stringResource(R.string.book_finished)
    is BookStatus.Listening -> listOfNotNull(
        status.chapter?.let { stringResource(R.string.book_chapter_of, it, status.chapters) },
        stringResource(R.string.book_left, duration(status.leftMs)),
    ).joinToString(", ")
}

/** "2 h 10 m", or "45 m" under an hour. */
@Composable
internal fun duration(ms: Long): String {
    val (hours, minutes) = hoursAndMinutes(ms)
    return if (hours > 0) stringResource(R.string.book_hours_minutes, hours, minutes) else stringResource(R.string.book_minutes, minutes)
}

@Composable
internal fun ThinProgress(share: Float) {
    val highlight = LocalBrandColors.current.highlight
    Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(highlight.copy(alpha = TRACK_ALPHA))) {
        Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(highlight))
    }
}

/**
 * A long press on a card, and a book page's menu: Start over, Mark finished, Not a book, with its record ([members]) Book
 * page ([onBookPage], not on the page itself), Read along ([ReadAlongSheet] in its place) and Remove from shelf, then the
 * book's bookmarks, each playing it from there.
 */
@Composable
internal fun BookActionsSheet(book: Book, state: BookState, library: Library, members: List<ShelfId>?, onBookPage: (() -> Unit)?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    // Remove's toast and its Undo outlive the sheet and the book page.
    val lasting = LocalLifecycleOwner.current.lifecycleScope
    val store = remember(context) { BooksGraph.store(context) }
    val marks = remember(context) { PlayerExtras.of(context) }.state.collectAsStateWithLifecycle().value.marksOf(book.parts.first().path, book, library, state)
    val view = ShelfGraph.view.collectAsStateWithLifecycle().value
    var readAlong by remember { mutableStateOf(false) }
    if (readAlong && members != null && view != null) {
        ReadAlongSheet(
            view,
            members,
            // Read again when KJB at the front clears a model that did not load (MainActivity.onStart), and as a run marks
            // the battery held or its PDF unread, so an open sheet says so.
            hold = produceState<ReadAlong.Hold?>(null, ReadAlong.modelFailed.collectAsStateWithLifecycle().value, ReadAlong.held.collectAsStateWithLifecycle().value, ReadAlong.unread.collectAsStateWithLifecycle().value) { value = withContext(Dispatchers.IO) { ReadAlong.hold(context, members) } }.value,
            keepRunning = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isUnrestricted(context),
            onPair = { pdf -> lasting.launch { ReadAlong.pair(context, book.id, members, pdf, state.placeOf(book, library).partIndex) } },
            onOpenAppInfo = { context.startFirst(appInfoIntents(context), toasts) },
            onDismiss = onDismiss,
        )
        return
    }
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(book.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
        if (bookStatus(book, state, library) !is BookStatus.NotStarted) {
            SheetAction(R.drawable.ic_replay, stringResource(R.string.book_start_over)) {
                store.change { it.startOver(book, System.currentTimeMillis(), library) }
                onDismiss()
            }
        }
        if (state.entryOf(book, library)?.finished != true) {
            SheetAction(R.drawable.ic_check, stringResource(R.string.book_mark_finished)) {
                store.change { it.markFinished(book, System.currentTimeMillis(), library) }
                onDismiss()
            }
        }
        SheetAction(R.drawable.ic_auto_stories, stringResource(R.string.book_not)) {
            onDismiss()
            scope.launch { toasts.markBooks(context, resources, marked = false) { it.notABook(book).withFiles(book.parts) } }
        }
        onBookPage?.let { open ->
            SheetAction(R.drawable.ic_info, stringResource(R.string.shelf_book_page)) {
                onDismiss()
                open()
            }
        }
        if (members != null) {
            if (ReadAlong.on) {
                val paired = view?.let { shown -> ReadAlong.paired(shown.shelf, members)?.let { shown.shelf.records[it]?.title.orEmpty() } }
                SheetAction(R.drawable.ic_description, paired?.let { stringResource(R.string.read_along_paired, it) } ?: stringResource(R.string.read_along)) { readAlong = true }
            }
            SheetAction(R.drawable.ic_delete, stringResource(R.string.shelf_remove)) {
                onDismiss()
                lasting.launch { toasts.removeFromShelf(resources, members, forget = { ReadAlong.forget(context, members) }) { ShelfGraph.change(context, change = it) } }
            }
        }
        if (marks.isNotEmpty()) {
            SectionTitle(stringResource(R.string.bookmarks_title), Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
            BookmarkList(marks, book) { at ->
                onDismiss()
                jumpTo(context, at.song, at.mark.positionMs)
                nav.show(FullScreen.Player)
            }
        }
    }
}

/** Play on [book] at an end shown only (X8): nothing played, and a part of it missing, with Mark finished and Start over. */
@Composable
internal fun MissingPartSheet(book: Book, library: Library, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { BooksGraph.store(context) }
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(stringResource(R.string.book_part_missing), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
        SheetAction(R.drawable.ic_check, stringResource(R.string.book_mark_finished)) {
            store.change { it.markFinished(book, System.currentTimeMillis(), library) }
            onDismiss()
        }
        SheetAction(R.drawable.ic_replay, stringResource(R.string.book_start_over)) {
            store.change { it.startOver(book, System.currentTimeMillis(), library) }
            onDismiss()
        }
    }
}

/** Read-along's steps on an audiobook's sheet: its menu once paired, the PDFs, then Keep running. */
private enum class ReadAlongStep { MENU, PICK, KEEP_RUNNING }

/**
 * An audiobook's read-along ([members]): the PDFs to pair it with ([ReadAlong.pdfs]), a pick through [onPair], then the
 * AI's Keep running sheet with read-along's line while [keepRunning] (B1), once: as the AI asks when it is switched on,
 * it follows the first pairing, not a change. Paired, it says why its run waits ([hold]), with Change PDF and Stop
 * read-along (null to [onPair]).
 */
@Composable
internal fun ReadAlongSheet(view: ShelfView, members: List<ShelfId>, hold: ReadAlong.Hold?, keepRunning: Boolean, onPair: (ShelfId?) -> Unit, onOpenAppInfo: () -> Unit, onDismiss: () -> Unit) {
    val paired = ReadAlong.paired(view.shelf, members)
    var step by remember { mutableStateOf(if (paired == null) ReadAlongStep.PICK else ReadAlongStep.MENU) }
    SheetFlow(step, onDismiss) { at ->
        when (at) {
            ReadAlongStep.MENU -> LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
                Text(stringResource(R.string.read_along), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
                hold?.let {
                    val (title, detail) = when (it) {
                        ReadAlong.Hold.MODEL -> R.string.read_along_held_model to R.string.read_along_held_model_detail
                        ReadAlong.Hold.UNABLE -> R.string.read_along_held_unable to R.string.read_along_held_unable_detail
                        ReadAlong.Hold.STUCK -> R.string.read_along_held_stuck to R.string.read_along_held_stuck_detail
                        ReadAlong.Hold.TEXT -> R.string.read_along_held_text to R.string.read_along_held_text_detail
                        ReadAlong.Hold.LOCKED -> R.string.read_along_held_pdf to R.string.read_along_held_locked_detail
                        ReadAlong.Hold.TOO_BIG -> R.string.read_along_held_pdf to R.string.read_along_held_too_big_detail
                        ReadAlong.Hold.UNREADABLE -> R.string.read_along_held_pdf to R.string.read_along_held_unreadable_detail
                        ReadAlong.Hold.BATTERY -> R.string.read_along_held_battery to R.string.read_along_held_battery_detail
                        ReadAlong.Hold.LIMIT -> R.string.ai_held_limit to R.string.ai_held_limit_detail
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (it == ReadAlong.Hold.BATTERY) LyrifyButton(stringResource(R.string.open_app_info), onClick = onOpenAppInfo, modifier = Modifier.padding(top = 8.dp))
                    }
                }
                SheetAction(R.drawable.ic_swap_horiz, stringResource(R.string.read_along_change)) { step = ReadAlongStep.PICK }
                SheetAction(R.drawable.ic_link_off, stringResource(R.string.read_along_stop)) {
                    onPair(null)
                    onDismiss()
                }
            }
            ReadAlongStep.PICK -> LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
                Text(stringResource(R.string.read_along), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
                val pdfs = ReadAlong.pdfs(view, members)
                if (pdfs.isEmpty()) {
                    Text(stringResource(R.string.read_along_no_pdfs), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
                }
                pdfs.forEach { pdf ->
                    SheetAction(R.drawable.ic_description, view.shelf.records[pdf]?.title.orEmpty(), selected = pdf == paired) {
                        onPair(pdf)
                        if (keepRunning && paired == null) step = ReadAlongStep.KEEP_RUNNING else onDismiss()
                    }
                }
            }
            ReadAlongStep.KEEP_RUNNING -> AskSheet(
                R.drawable.ic_battery_full,
                R.string.setup_battery_title,
                R.string.read_along_ask_battery,
                R.string.open_app_info,
                onAction = {
                    onOpenAppInfo()
                    onDismiss()
                },
                onNotNow = onDismiss,
            )
        }
    }
}

/** A row of a book's sheets: its icon and words, 52 dp tall. */
@Composable
internal fun SheetAction(icon: Int, text: String, selected: Boolean = false, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val brand = LocalBrandColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) brand.highlightContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f))
            .combinedClickable(role = Role.Button, onClick = onClick)
            .then(if (selected) Modifier.semantics { this.selected = true } else Modifier)
            .heightIn(min = 52.dp)
            .padding(horizontal = 8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = if (selected) brand.onHighlightContainer else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = if (selected) brand.onHighlightContainer else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

// The shelf (reader S1, design 4.1)

/**
 * The shelf: the live [books] but those whose record was removed from it, and the records not removed with no file here
 * or no live book (a PDF, here or not), by title; with no shelf read yet, the live books.
 */
internal fun shelfOf(books: List<Book>, view: ShelfView?): Pair<List<Book>, List<ShelfId>> {
    if (view == null) return books to emptyList()
    val removed = { id: ShelfId -> view.identity.groupOf(id).all(view.shelf::shownRemoved) }
    val away = view.shelf.records.keys.map { view.identity.groupOf(it).first() }.distinct().filter { (it !in view.here || view.text(it, "kind") == PDF) && !removed(it) }
    return books.filter { book -> view.attached[book.id]?.let(removed) != true } to away.sortedBy { view.text(it, "title")?.lowercase() }
}

/** A record's card with no file here: its cover copy, title, author and a quiet "Not on this device"; a tap opens its book page. */
@Composable
internal fun NotHereCard(view: ShelfView, id: ShelfId, modifier: Modifier, onOpen: () -> Unit) {
    val away = stringResource(R.string.shelf_not_here)
    BookCard(rememberShelfCover(view, id), view.text(id, "title").orEmpty(), view.text(id, "author"), away, stringResource(R.string.shelf_book_page), modifier, onLongPress = null, onClick = onOpen) {
        Text(away, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** A record's cover copy (4.1), read off the main thread; null, KJB's default cover, until then or with none. */
@Composable
internal fun rememberShelfCover(view: ShelfView, id: ShelfId): File? {
    val context = LocalContext.current
    val sha = view.text(id, "coverSha")
    return produceState<File?>(null, sha) { value = sha?.let { withContext(Dispatchers.IO) { ShelfGraph.store(context).coverOf(it) } } }.value
}

/** Remove from shelf on [members] through [change], then its toast, whose Undo puts the book back with newer stamps (4.1); else [forget]. */
internal suspend fun ToastState.removeFromShelf(resources: Resources, members: List<ShelfId>, forget: suspend () -> Unit, change: suspend ((Shelf, ShelfClock) -> Shelf) -> Boolean) {
    if (!change { shelf, clock -> shelf.removal(members, true, clock) }) return
    val undo = show(Toast(resources.getString(R.string.shelf_removed), R.drawable.ic_delete, action = resources.getString(R.string.player_undo)))
    // Kept off the shelf, the book's read-along job, times and greedy words go (r2 R9).
    if (undo) change { shelf, clock -> shelf.removal(members, false, clock) } else forget()
}

// The player in book mode

/**
 * The book playing in the player now; null for music. It follows the chapter playing, looked at twice a second while it
 * plays, and changes (so its callers draw again) only when the chapter does: the player is not redrawn on every tick.
 */
@Composable
internal fun rememberBookNow(ui: PlayerUi): BookNow? {
    val state = rememberBooks()
    val library = ui.library ?: return null
    val playing = remember(ui.queue, ui.item, library) { playingBook(ui.queue, library, ui.item.uid) } ?: return null
    val latest by rememberUpdatedState(ui)
    fun look(): BookNow = bookNow(playing.book, playing.partIndex, latest.positionAt(SystemClock.elapsedRealtime()), state, library)
    val chapter by produceState(look().chapter, playing, state, ui) {
        while (true) {
            value = look().chapter
            if (!latest.playing) break
            delay(CHAPTER_LOOK_MS)
        }
    }
    return remember(playing, state, chapter) { look() }
}

/**
 * Chapter [index] of the book playing ([now]) plays: a seek in the part playing (a single file's chapters), or its part
 * from the start, put back first when it was taken out of the queue ([PlayerConnection.toChapter]).
 */
internal fun goToChapter(connection: PlayerConnection, now: BookNow, index: Int) {
    val place: BookPlace = chapterPlace(now, index)
    if (place.partIndex == now.partIndex) connection.seekTo(place.positionMs) else connection.toChapter(now, index)
}

/** The player's Previous and Next in a book: the chapter before (or this one's start) and the one after. */
internal fun chapterStep(connection: PlayerConnection, ui: PlayerUi, now: BookNow, forward: Boolean) {
    val fresh = bookNowAt(now, ui.positionAt(SystemClock.elapsedRealtime()))
    val target = if (forward) nextChapter(fresh) else previousChapter(fresh)
    if (target != null) goToChapter(connection, fresh, target) else if (!forward) connection.seekTo(0)
}

/** A chapter's title, or "Chapter 7" when the file names none. */
@Composable
internal fun chapterTitle(chapters: List<Chapter>, index: Int): String =
    chapters.getOrNull(index)?.title ?: stringResource(R.string.book_chapter, index + 1)

/** "Chapter 7 of 22" for the book playing; null without chapters. */
@Composable
internal fun chapterOf(now: BookNow): String? = now.chapter.takeIf { it >= 0 }?.let { stringResource(R.string.book_chapter_of, it + 1, now.chapters.size) }

/** On the progress bar of a single file with chapters: a tick where each chapter starts. Touches go to the bar. */
@Composable
internal fun ChapterTicks(ui: PlayerUi) {
    val now = rememberBookNow(ui) ?: return
    val ticks = remember(now.book, now.chapters, ui.durationMs) { chapterTicks(now, ui.durationMs) }
    if (ticks.isEmpty()) return
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.fillMaxWidth().height(TOUCH)) {
        val tick = Size(2.dp.toPx(), 10.dp.toPx())
        val mid = size.height / 2
        ticks.forEach { share -> drawRoundRect(ink.copy(alpha = TICK_ALPHA), Offset(size.width * share - tick.width / 2, mid - tick.height / 2), tick, CornerRadius(1.dp.toPx())) }
    }
}

/**
 * "Chapters", from the player: a row per chapter with its number, title and start, a check on those heard, the one
 * playing highlighted and in view. A tap plays it. Past the cap, the last row says how many more there are.
 */
@Composable
internal fun ChapterSheet(ui: PlayerUi, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val connection = remember(context) { PlayerGraph.connection(context) }
    val now = rememberBookNow(ui) ?: return onDismiss()
    val leftOut = rememberBooks().entryOf(now.book, ui.library ?: return onDismiss())?.chaptersLeftOut ?: 0
    val scroll = rememberScrollState()
    val row = with(LocalDensity.current) { CHAPTER_ROW.toPx() }
    // The chapter playing in view when the sheet opens.
    LaunchedEffect(Unit) { if (now.chapter > 2) scroll.scrollTo(((now.chapter - 2) * row).toInt()) }
    LyrifySheet(onDismiss = onDismiss, spacing = 0.dp, padding = 12.dp, scroll = scroll) {
        Text(stringResource(R.string.books_chapters), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
        now.chapters.forEachIndexed { index, chapter ->
            val heard = index < now.chapter
            val shown = chapterTitle(now.chapters, index)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = CHAPTER_ROW)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (index == now.chapter) LocalBrandColors.current.highlightContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f))
                    .combinedClickable(role = Role.Button) {
                        goToChapter(connection, now, index)
                        onDismiss()
                    }
                    .semantics(mergeDescendants = true) { if (index == now.chapter) selected = true }
                    .padding(horizontal = 8.dp),
            ) {
                val ink = if (index == now.chapter) LocalBrandColors.current.onHighlightContainer else MaterialTheme.colorScheme.onSurface
                Text("${index + 1}", style = MaterialTheme.typography.bodyMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 28.dp))
                Text(shown, style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(clock(chapter.startMs), style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (heard) {
                    Icon(painterResource(R.drawable.ic_check), contentDescription = stringResource(R.string.book_heard), tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                } else {
                    Box(Modifier.size(18.dp))
                }
            }
        }
        if (leftOut > 0) {
            Text(pluralStringResource(R.plurals.book_chapters_left_out, leftOut, leftOut), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp))
        }
    }
}

/** The speed of the book playing, for the speed sheet and its chip, and the change of it, kept as the book's own. */
internal class BookSpeedUi(val speed: Speed, val set: ((Speed) -> Speed) -> Unit)

/** The book playing's speed ([BookSpeedUi]); null while music plays. */
@Composable
internal fun rememberBookSpeed(ui: PlayerUi): BookSpeedUi? {
    val context = LocalContext.current
    val state = rememberBooks()
    val library = ui.library ?: return null
    val book = remember(ui.queue, ui.item, library) { playingBook(ui.queue, library, ui.item.uid)?.book } ?: return null
    val store = remember(context) { BooksGraph.store(context) }
    return BookSpeedUi(state.readOf(book, library).speed) { change -> store.change { it.withSpeed(book, change(it.readOf(book, library).speed), System.currentTimeMillis(), library) } }
}

/** A book card's least width: two columns on a phone held upright, more on a wide screen. */
private val BOOK_CARD_MIN = 150.dp

/** A row of the chapter sheet. */
private val CHAPTER_ROW = 52.dp

/** How often the player looks which chapter plays. */
private const val CHAPTER_LOOK_MS: Long = 500

private const val TRACK_ALPHA = 0.16f
private const val TICK_ALPHA = 0.7f

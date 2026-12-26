@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import app.lyrify.books.Book
import app.lyrify.books.BookState
import app.lyrify.books.BookStatus
import app.lyrify.books.BookStore
import app.lyrify.books.bookSource
import app.lyrify.books.bookStatus
import app.lyrify.books.booksInOrder
import app.lyrify.books.continueBook
import app.lyrify.books.hoursAndMinutes
import app.lyrify.library.Folder
import app.lyrify.library.Library
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.marksOf
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_chapter_of
import app.lyrify.sharedui.book_finished
import app.lyrify.sharedui.book_hours_minutes
import app.lyrify.sharedui.book_left
import app.lyrify.sharedui.book_mark
import app.lyrify.sharedui.book_mark_finished
import app.lyrify.sharedui.book_marked
import app.lyrify.sharedui.book_minutes
import app.lyrify.sharedui.book_not
import app.lyrify.sharedui.book_not_started
import app.lyrify.sharedui.book_start_over
import app.lyrify.sharedui.book_unmarked
import app.lyrify.sharedui.bookmarks_title
import app.lyrify.sharedui.books_continue
import app.lyrify.sharedui.books_more
import app.lyrify.sharedui.lib_after
import app.lyrify.sharedui.library_tab_books
import app.lyrify.sharedui.player_play
import app.lyrify.sharedui.player_undo
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

// Audiobook mode on screen (features 2026-11-15, item 13): "Mark as book" and "Not a book" in the song and folder menus,
// and the Books tab with its Continue row and cards. The player's book parts are in PlayerControls.kt, PlayerSheets.kt and PlayerChips.kt.

// The menus

/** A book row of the song or folder menu acted on: [change] to the books in [store], then its toast, whose Undo takes back what it changed. */
@HiddenFromObjC
suspend fun ToastState.markBooks(store: BookStore, marked: Boolean, change: (BookState) -> BookState) {
    val before = store.state.value.marks
    store.change(change)
    val undo = show(Toast(getString(if (marked) Res.string.book_marked else Res.string.book_unmarked), glyph(Glyph.AUTO_STORIES), action = getString(Res.string.player_undo)))
    if (undo) store.change { it.copy(marks = it.marks.undone(before, change(BookState(marks = before)).marks)) }
}

/**
 * A folder page's book row in its "⋯" ([FolderMenu]): "Mark as book", or "Not a book" while one of its own files is in a
 * book; [close] shuts the menu.
 */
@Composable
fun BookFolderRow(folder: Folder, library: Library, close: () -> Unit) {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    // The toast and its Undo outlive the menu: they run in the scope of the screens' lifecycle, not the menu's.
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val holdsBook = remember(folder, library) { folder.songs.any { library.bookOf(it.path) != null } }
    MenuRow(stringResource(if (holdsBook) Res.string.book_not else Res.string.book_mark), glyph(Glyph.AUTO_STORIES), onClick = {
        close()
        val own = folder.songs.map { it.path }
        scope.launch { toasts.markBooks(graph.books, marked = !holdsBook) { it.toggledFolder(folder.path, own, holdsBook) } }
    })
}

// The Books tab

/** [book] plays from where it stands ("Continue", a tap on its card), and the player opens. */
private fun play(player: PlayerUiPort, book: Book, state: BookState, nav: Navigator) {
    val place = state.placeOf(book)
    player.playFrom(book.parts.map { it.ref }, place.partIndex, place.positionMs, bookSource(book))
    nav.show(FullScreen.Player)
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
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val state = remember(graph) { graph.books }.state.collectAsStateWithLifecycle().value
    val player = remember(graph) { graph.player }
    // The single files' chapters, read once each for their cards.
    LaunchedEffect(library) { library.books.forEach(graph::readChapters) }
    val books = remember(library, state) { booksInOrder(library.books, state) }
    val going = remember(library, state) { continueBook(library.books, state) }
    var acting by remember { mutableStateOf<Book?>(null) }
    val grid = rememberLazyGridState()
    ReselectToTop(reselect) { grid.animateScrollToItem(0) }
    val reduced = LocalReducedMotion.current
    // Played first, in no order of letters: a long shelf has the handle (item 146), as Albums beside it has the strip.
    IndexedList(rememberListIndex(books, rowKey = { it.id }) { null }, grid, padding) {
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
                    Box(rowMotion(reduced)) { BooksHeading(stringResource(Res.string.books_continue)) }
                }
                item(key = "continue", span = { GridItemSpan(maxLineSpan) }, contentType = "continue") {
                    ContinueCard(going, bookStatus(going, state), rowMotion(reduced)) { play(player, going, state, nav) }
                }
            }
            item(key = "books heading", span = { GridItemSpan(maxLineSpan) }, contentType = "heading") {
                Box(rowMotion(reduced)) { BooksHeading(stringResource(Res.string.library_tab_books)) }
            }
            items(books, key = { "book ${it.id}" }, contentType = { "book" }) { book ->
                BookCard(book, bookStatus(book, state), rowMotion(reduced), onLongPress = { acting = book }) { play(player, book, state, nav) }
            }
        }
    }
    acting?.let { book -> BookActionsSheet(book, state) { acting = null } }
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
    val action = stringResource(Res.string.books_continue)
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

/** A book's card: its cover filling the width, its title, its author and where it stands. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookCard(book: Book, status: BookStatus, modifier: Modifier, onLongPress: () -> Unit, onPlay: () -> Unit) {
    val words = listOfNotNull(book.title, book.author, statusWords(status)).joinToString(", ")
    val play = stringResource(Res.string.player_play)
    val more = stringResource(Res.string.books_more)
    Column(
        modifier
            .clip(RoundedCornerShape(22.dp))
            .combinedClickable(role = Role.Button, onClickLabel = play, onLongClickLabel = more, onLongClick = onLongPress, onClick = onPlay)
            .semantics(mergeDescendants = true) { contentDescription = words }
            .padding(bottom = 8.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().clearAndSetSemantics {}) {
            SongCover(SongArt(book.parts.first().path, book.parts.first().ref.mediaStoreId), size = maxWidth, shape = RoundedCornerShape(20.dp))
        }
        Column(Modifier.clearAndSetSemantics {}.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(book.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            book.author?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            StatusLines(status)
        }
    }
}

/** Where a book stands, in the card's quieter ink: "Chapter 7 of 22", a thin progress bar and "2 h 10 m left". */
@Composable
private fun StatusLines(status: BookStatus) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.bodySmall.tabular()
    when (status) {
        is BookStatus.NotStarted -> Text(stringResource(Res.string.lib_after, stringResource(Res.string.book_not_started), duration(status.totalMs)), style = style, color = quiet, maxLines = 1)
        BookStatus.Finished -> Text(stringResource(Res.string.book_finished), style = style, color = quiet, maxLines = 1)
        is BookStatus.Listening -> {
            status.chapter?.let { Text(stringResource(Res.string.book_chapter_of, plainNumber(it.toLong()), plainNumber(status.chapters.toLong())), style = style, color = quiet, maxLines = 1) }
            ThinProgress(status.progress)
            Text(stringResource(Res.string.book_left, duration(status.leftMs)), style = style, color = quiet, maxLines = 1)
        }
    }
}

/** What TalkBack and VoiceOver read for a book's state, one line. */
@Composable
private fun statusWords(status: BookStatus): String = when (status) {
    is BookStatus.NotStarted -> stringResource(Res.string.lib_after, stringResource(Res.string.book_not_started), duration(status.totalMs))
    BookStatus.Finished -> stringResource(Res.string.book_finished)
    is BookStatus.Listening -> listOfNotNull(
        status.chapter?.let { stringResource(Res.string.book_chapter_of, plainNumber(it.toLong()), plainNumber(status.chapters.toLong())) },
        stringResource(Res.string.book_left, duration(status.leftMs)),
    ).joinToString(", ")
}

/** "2 h 10 m", or "45 m" under an hour. */
@Composable
private fun duration(ms: Long): String {
    val (hours, minutes) = hoursAndMinutes(ms)
    return if (hours > 0) stringResource(Res.string.book_hours_minutes, plainNumber(hours.toLong()), plainNumber(minutes.toLong())) else stringResource(Res.string.book_minutes, plainNumber(minutes.toLong()))
}

@Composable
private fun ThinProgress(share: Float) {
    val highlight = LocalBrandColors.current.highlight
    Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(highlight.copy(alpha = TRACK_ALPHA))) {
        Box(Modifier.fillMaxWidth(share.coerceIn(0f, 1f)).height(4.dp).clip(CircleShape).background(highlight))
    }
}

/** A long press on a card: Start over, Mark finished, Not a book, then the book's bookmarks, each playing it from there. */
@Composable
private fun BookActionsSheet(book: Book, state: BookState, onDismiss: () -> Unit) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    // The toast and its Undo outlive the sheet, as BookFolderRow's outlive the menu.
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val store = remember(graph) { graph.books }
    val marks = remember(graph) { graph.extras }.state.collectAsStateWithLifecycle().value.marksOf(book.parts.first().path, book)
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(book.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
        if (bookStatus(book, state) !is BookStatus.NotStarted) {
            SheetAction(glyph(Glyph.REPLAY), stringResource(Res.string.book_start_over)) {
                store.chose(book)
                store.change { it.startOver(book) }
                onDismiss()
            }
        }
        if (state.entryOf(book)?.finished != true) {
            SheetAction(glyph(Glyph.CHECK), stringResource(Res.string.book_mark_finished)) {
                store.chose(book)
                store.change { it.markFinished(book) }
                onDismiss()
            }
        }
        SheetAction(glyph(Glyph.AUTO_STORIES), stringResource(Res.string.book_not)) {
            onDismiss()
            scope.launch { toasts.markBooks(store, marked = false) { it.notABook(book) } }
        }
        if (marks.isNotEmpty()) {
            SectionTitle(stringResource(Res.string.bookmarks_title), Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
            BookmarkList(marks, book) { at ->
                onDismiss()
                graph.player.jumpTo(at.song, at.mark.positionMs)
                nav.show(FullScreen.Player)
            }
        }
    }
}

/** A row of a book's sheets: its icon and words, 52 dp tall. */
@Composable
private fun SheetAction(icon: Int, text: String, selected: Boolean = false, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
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
        Icon(painterOf(icon), contentDescription = null, tint = if (selected) brand.onHighlightContainer else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = if (selected) brand.onHighlightContainer else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/** A book card's least width: two columns on a phone held upright, more on a wide screen. */
private val BOOK_CARD_MIN = 150.dp

private const val TRACK_ALPHA = 0.16f

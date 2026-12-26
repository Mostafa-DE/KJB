@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.books.Book
import app.lyrify.books.BookKind
import app.lyrify.books.partTitle
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.Bookmark
import app.lyrify.player.PlayerUi
import app.lyrify.player.SongMark
import app.lyrify.player.SongState
import app.lyrify.player.marksOf
import app.lyrify.player.same
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.bookmark_at
import app.lyrify.sharedui.bookmark_cancel
import app.lyrify.sharedui.bookmark_edit
import app.lyrify.sharedui.bookmark_no_note
import app.lyrify.sharedui.bookmark_note
import app.lyrify.sharedui.bookmark_play_from
import app.lyrify.sharedui.bookmark_remove
import app.lyrify.sharedui.bookmark_removed
import app.lyrify.sharedui.bookmark_save
import app.lyrify.sharedui.bookmarks_empty_text
import app.lyrify.sharedui.bookmarks_title
import app.lyrify.sharedui.check_back
import app.lyrify.sharedui.player_undo
import app.lyrify.sharedui.tools_bookmarks_none
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

// Bookmarks: Tools > Bookmarks (BM1), every bookmark and its note, by book, episode or song, to find a spot again; the
// lists and the note dialog, shared with the player's, the song sheet's and a book's bookmarks.

// What the page shows

/**
 * A group of Tools > Bookmarks: the bookmarks of one [book] (every part's, in the book's order), or of one song or
 * episode ([song]; null for a file the library does not list), keyed by [key].
 */
@HiddenFromObjC
data class BookmarkGroup(val key: String, val book: Book?, val song: Song?, val marks: List<SongMark>)

/**
 * Every bookmark of [state] once, by book or song as [library] has them, the group with the newest bookmark first: by
 * when each was made, then by id, so those made before KJB kept the time ([Bookmark.addedAt] 0) follow, the latest
 * made first.
 */
@HiddenFromObjC
fun bookmarkGroups(state: SongState, library: Library): List<BookmarkGroup> {
    val newest = compareBy(Bookmark::addedAt, Bookmark::id)
    return state.bookmarks.keys
        .map { path -> library.bookOf(path) to path }
        .distinctBy { (book, path) -> book?.id ?: path }
        .map { (book, path) -> BookmarkGroup(book?.id ?: path, book, if (book == null) library.resolver.find(SongRef(path, state.ids[path])) else null, state.marksOf(path, book)) }
        .sortedWith(compareByDescending(newest) { group -> group.marks.map(SongMark::mark).maxWith(newest) })
}

// The page

/**
 * Tools > Bookmarks: its own top bar with a back arrow over a card per book, episode or song ([bookmarkGroups]), each
 * with its bookmarks: a tap plays from there and opens the player (a Tools page has no Now bar), the pencil changes the
 * note, × removes it with Undo. Says how to add one while there are none.
 */
@Composable
fun BookmarksPage(onBack: () -> Unit) {
    val graph = LocalUiGraph.current
    val nav = LocalNavigator.current
    val state by remember(graph) { graph.extras }.state.collectAsStateWithLifecycle()
    val ready by remember(graph) { graph.extras }.ready.collectAsStateWithLifecycle()
    val ui = rememberLibraryUi()
    val library = ui?.library
    // Null until the bookmarks and the library are read.
    val groups = remember(state, ready, library) { library?.takeIf { ready }?.let { bookmarkGroups(state, it) } }
    PageFrame(
        topBar = { under, backdrop ->
            LyrifyTopBar(
                title = { Text(stringResource(Res.string.bookmarks_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                under = under,
                backdrop = backdrop,
                navigation = { ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.check_back), onBack) },
            )
        },
    ) { padding ->
        FadeThrough(groups, Modifier.fillMaxSize(), kind = { it?.isEmpty() }) { shown ->
            when {
                shown == null || ui == null -> Unit
                shown.isEmpty() -> CenteredState(padding) {
                    EmptyState(EmptyArt.Icon(glyph(Glyph.BOOKMARK)), stringResource(Res.string.tools_bookmarks_none), text = stringResource(Res.string.bookmarks_empty_text))
                }
                else -> {
                    val reduced = LocalReducedMotion.current
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp)) {
                        // A card per group: its cover, title and author or artist (a heading for TalkBack and VoiceOver), then its list.
                        items(shown, key = { "group ${it.key}" }, contentType = { "group" }) { group ->
                            val cover = group.book?.parts?.first()?.ref ?: group.marks.first().song
                            val title = group.book?.title ?: group.song?.let(ui::title) ?: cover.path.substringAfterLast('/')
                            val line = group.book?.author ?: group.song?.artist
                            LyrifyCard(rowMotion(reduced).fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    modifier = Modifier.semantics(mergeDescendants = true) { heading() }.padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
                                ) {
                                    SongCover(SongArt(cover.path, cover.mediaStoreId), size = 48.dp)
                                    Column(Modifier.weight(1f)) {
                                        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            line?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)) }
                                            // A song's length at the line's end; a book's is not one song's.
                                            group.song?.let { SongLength(it.durationMs) }
                                        }
                                    }
                                }
                                Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp)) {
                                    BookmarkList(group.marks, group.book) { at ->
                                        graph.player.jumpTo(at.song, at.mark.positionMs)
                                        nav.show(FullScreen.Player)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// The lists, in the player, a song's and a book's sheet and Tools

/** "Bookmark at 1:02" with its note to write or change ([mark]'s own to start), the keyboard up at once. */
@Composable
fun BookmarkNoteDialog(mark: Bookmark, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var note by rememberSaveable { mutableStateOf(mark.note) }
    val focus = remember { FocusRequester() }
    FocusOnOpen(focus, opens = 1)
    val save = { onSave(note) }
    ConfirmDialog(
        title = stringResource(Res.string.bookmark_at, clock(mark.positionMs)),
        confirm = stringResource(Res.string.bookmark_save),
        dismiss = stringResource(Res.string.bookmark_cancel),
        onConfirm = save,
        onDismiss = onDismiss,
        icon = glyph(Glyph.BOOKMARK_ADD),
        destructive = false,
        body = {
            LyrifyField(
                note,
                { note = it.take(SongState.MAX_NOTE) },
                Modifier.fillMaxWidth().focusRequester(focus),
                label = stringResource(Res.string.bookmark_note),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
        },
    )
}

/** The bookmarks of what plays, or played as the player's menu was opened ([PlayerUi]): the song's, or every part's of the book it is a part of ([SongState.marksOf]). */
@Composable
fun rememberPlayingMarks(ui: PlayerUi): List<SongMark> {
    val graph = LocalUiGraph.current
    val state by remember(graph) { graph.extras }.state.collectAsStateWithLifecycle()
    val path = ui.path()
    return remember(state, path, ui.library) { state.marksOf(path, ui.library?.bookOf(path)) }
}

/** The player's "Bookmarks": what [ui]'s song has ([rememberPlayingMarks]), each playing from its spot. */
@Composable
fun BookmarksSheet(ui: PlayerUi, onDismiss: () -> Unit) {
    val player = LocalUiGraph.current.player
    val marks = rememberPlayingMarks(ui)
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Text(stringResource(Res.string.bookmarks_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).semantics { heading() })
        // The last one removed: the sheet stays open and says so, its Undo on screen.
        if (marks.isEmpty()) Text(stringResource(Res.string.tools_bookmarks_none), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
        BookmarkList(marks, ui.library?.bookOf(ui.path())) { at ->
            onDismiss()
            player.jumpTo(at.song, at.mark.positionMs)
        }
    }
}

/**
 * A song's bookmarks in its song sheet (L1's slot): each plays the song from there, inside the queue playing (a book's
 * file: its book's queue). Nothing shows for a song without bookmarks. [close] closes the sheet.
 */
@Composable
fun SongBookmarks(song: SongRef, close: () -> Unit) {
    val graph = LocalUiGraph.current
    val player = graph.player
    val marks = remember(graph) { graph.extras }.state.collectAsStateWithLifecycle().value.marksOf(song.path, null)
    if (marks.isEmpty()) return
    Column {
        SectionTitle(stringResource(Res.string.bookmarks_title), Modifier.padding(bottom = 4.dp))
        BookmarkList(marks, null) { at ->
            close()
            player.jumpTo(at.song, at.mark.positionMs)
        }
    }
}

/** The bookmark whose note is written, as a turned screen keeps it: what tells it from the others ([same]). */
private val BookmarkSaver = listSaver<Bookmark?, Long>({ mark -> mark?.let { listOf(it.id, it.positionMs, it.addedAt) }.orEmpty() }, { (id, positionMs, addedAt) -> Bookmark(id, positionMs, "", addedAt) })

/**
 * Bookmarks as a list ([marks]: a song's, or a [book]'s parts' in the book's order, a folder book's part named under
 * the note): a tap plays from the spot ([onPlay]); the pencil changes the note in the note dialog; × removes it, with
 * Undo, the bookmark back as it was.
 */
@Composable
fun BookmarkList(marks: List<SongMark>, book: Book?, onPlay: (SongMark) -> Unit) {
    val graph = LocalUiGraph.current
    val extras = remember(graph) { graph.extras }
    val toasts = LocalToasts.current
    // The toast outlives the sheet or page the bookmark was removed in: it runs in the scope of the screens' lifecycle, not theirs.
    val scope = LocalLifecycleOwner.current.lifecycleScope
    var editing by rememberSaveable(stateSaver = BookmarkSaver) { mutableStateOf<Bookmark?>(null) }
    val edited = editing?.let { mark -> marks.map { it.mark }.same(mark) }
    marks.forEach { at ->
        key(at.mark.id) {
            BookmarkRow(
                at.mark,
                part = book?.takeIf { it.kind == BookKind.FOLDER }?.parts?.firstOrNull { it.path == at.song.path }?.let(::partTitle),
                onPlay = { onPlay(at) },
                onEdit = { editing = at.mark },
                onRemove = {
                    extras.change { it.withoutBookmark(at.song.path, at.mark.id) }
                    scope.launch {
                        val undo = toasts.show(Toast(getString(Res.string.bookmark_removed), glyph(Glyph.BOOKMARK), action = getString(Res.string.player_undo)))
                        if (undo) extras.change { state -> state.withBookmark(at.song, at.mark.positionMs, at.mark.note, at.mark.addedAt)?.first ?: state }
                    }
                },
            )
        }
    }
    marks.firstOrNull { it.mark == edited }?.let { at ->
        BookmarkNoteDialog(at.mark, onDismiss = { editing = null }) { note ->
            editing = null
            extras.change { it.withNote(at.song.path, at.mark, note) }
        }
    }
}

/** A bookmark: its time and note (a folder book's [part] under it), one stop for TalkBack and VoiceOver that plays it; the pencil and ×. */
@Composable
private fun BookmarkRow(mark: Bookmark, part: String?, onPlay: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val time = clock(mark.positionMs)
    val note = mark.note.ifEmpty { stringResource(Res.string.bookmark_no_note) }
    val play = listOfNotNull(stringResource(Res.string.bookmark_play_from, time, note), part).joinToString(", ")
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(14.dp))
                .clickable(role = Role.Button, onClick = onPlay)
                .semantics(mergeDescendants = true) { contentDescription = play }
                .heightIn(min = TOUCH)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            Icon(painterOf(glyph(Glyph.BOOKMARK)), contentDescription = null, tint = LocalBrandColors.current.highlight, modifier = Modifier.size(20.dp))
            // An hour or more in, as podcasts and books often are, the time takes the room it needs.
            Text(time, style = MaterialTheme.typography.bodyLarge.tabular(), modifier = Modifier.widthIn(min = 56.dp))
            Column(Modifier.weight(1f)) {
                Text(note, style = MaterialTheme.typography.bodyLarge, color = if (mark.note.isEmpty()) colors.onSurfaceVariant else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                part?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        ChromeIconButton(glyph(Glyph.EDIT), stringResource(Res.string.bookmark_edit, time), onEdit, glass = false)
        ChromeIconButton(glyph(Glyph.CLOSE), stringResource(Res.string.bookmark_remove, time), onRemove, glass = false)
    }
}

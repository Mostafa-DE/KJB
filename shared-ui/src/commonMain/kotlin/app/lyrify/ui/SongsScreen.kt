package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.library.LibraryState
import app.lyrify.lyrics.TrackNames
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.check_no_artist
import app.lyrify.sharedui.filter_count
import app.lyrify.sharedui.header_earlier
import app.lyrify.sharedui.header_today
import app.lyrify.sharedui.header_week
import app.lyrify.sharedui.header_yesterday
import app.lyrify.sharedui.lib_playlist_none_shown_title
import app.lyrify.sharedui.search_clear
import app.lyrify.sharedui.search_hint
import app.lyrify.sharedui.songs_clear_all
import app.lyrify.sharedui.songs_clear_filters
import app.lyrify.sharedui.songs_count
import app.lyrify.sharedui.songs_empty
import app.lyrify.sharedui.songs_empty_folder
import app.lyrify.sharedui.songs_empty_title
import app.lyrify.sharedui.songs_no_match
import app.lyrify.sharedui.songs_title
import app.lyrify.sharedui.sort_cd
import app.lyrify.sharedui.tones_back
import app.lyrify.sharedui.tones_choose_song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The song picker: the songs with their search, filters and covers, full screen; a tap picks one (a tone's, a song for a
 * friend). They are [ledger]'s; on a phone KJB hears no other music app on, the library's ([librarySongs]), and one that
 * can't be read says what Library says. [toSend]: only those of [ledger]'s a friend can be sent ([songsToSend]).
 */
@Composable
fun SongPickerScreen(ledger: LedgerState, onDismiss: () -> Unit, toSend: Boolean = false, onPick: (LedgerEntry) -> Unit) {
    val graph = LocalUiGraph.current
    val heard = graph.features.otherPlayers
    val library = if (heard && !toSend) null else graph.library.collectAsStateWithLifecycle().value
    val songs = if (library == null) ledger else produceState(LedgerState(readable = false), library, ledger) { value = if (heard) songsToSend(ledger, library) else librarySongs(library) }.value
    FullScreen(onDismiss) {
        var query by rememberSaveable(stateSaver = SongQuery.Saver) { mutableStateOf(SongQuery()) }
        Column(Modifier.fillMaxSize()) {
            SongSearchBar(query, { query = it }, onBack = onDismiss)
            Box(Modifier.weight(1f)) {
                if (!heard && library == LibraryState.Unreadable) {
                    graph.LibraryUnavailable(LibraryState.Unreadable, Modifier)
                } else {
                    SongsScreen(songs, leftOut = heard && toSend && ledger.entries.isNotEmpty(), query, { query = it }, onPick)
                }
            }
            // Messages float over the end of the list, above the keyboard.
            ToastSlot(Modifier.navigationBarsPadding().imePadding().padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 12.dp))
        }
    }
}

/**
 * The song picker's top bar: [onBack]'s button, then a capsule search field that filters in place (no expanded search
 * view), with Clear while there is text, else Sort.
 */
@Composable
private fun SongSearchBar(query: SongQuery, onQuery: (SongQuery) -> Unit, onBack: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    var sortMenu by remember { mutableStateOf(false) }
    TopBand(under = false, backdrop = null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.statusBarsPadding().heightIn(min = 64.dp).padding(start = 12.dp, end = ScreenPadding, top = 4.dp, bottom = 8.dp),
        ) {
            ChromeIconButton(glyph(Glyph.ARROW_BACK), stringResource(Res.string.tones_back), onBack)
            Spacer(Modifier.width(4.dp))
            LyrifySearchField(
                value = query.text,
                onValueChange = { onQuery(query.copy(text = it)) },
                placeholder = stringResource(Res.string.search_hint),
                onSearch = { keyboard?.hide() },
                modifier = Modifier.weight(1f),
            ) {
                if (query.text.isNotEmpty()) {
                    ChromeIconButton(glyph(Glyph.CLOSE), stringResource(Res.string.search_clear), { onQuery(query.copy(text = "")) }, glass = false, size = 36.dp)
                } else {
                    Box {
                        ChromeIconButton(glyph(Glyph.SORT), stringResource(Res.string.sort_cd), { sortMenu = true }, glass = false, size = 36.dp)
                        SortMenu(sortMenu, query.sort, onDismiss = { sortMenu = false }) {
                            sortMenu = false
                            onQuery(query.copy(sort = it))
                        }
                    }
                }
            }
        }
    }
}

/** Recent first, Title A to Z, Artist A to Z; the selected one on the brand's container with a check. */
@Composable
private fun SortMenu(expanded: Boolean, selected: SongSort, onDismiss: () -> Unit, onSort: (SongSort) -> Unit) {
    LyrifyMenu(expanded = expanded, onDismiss = onDismiss) {
        SongSort.entries.forEach { sort -> MenuRow(stringResource(sort.label), icon = null, onClick = { onSort(sort) }, selected = sort == selected) }
    }
}

/**
 * The song picker's list: the four-part status bar, the status chips of a group with several statuses, the result line,
 * and the songs in sections (nothing while the song list cannot be read). A tap picks a song. [leftOut]: with no songs,
 * there are some that this list leaves out.
 */
@Composable
private fun SongsScreen(ledger: LedgerState, leftOut: Boolean, query: SongQuery, onQuery: (SongQuery) -> Unit, onPick: (LedgerEntry) -> Unit) {
    // Up to a few thousand songs: filtered off the main thread. Null until the first list is ready, and none is made of
    // songs not read yet: once they are, it would say there are none. With it, whether there was no song to filter: the
    // list stays till the next one is ready.
    val list by produceState<Pair<SongList, Boolean>?>(null, ledger, query) {
        value = if (ledger.readable) withContext(Dispatchers.Default) { songList(ledger, query) } to ledger.entries.isEmpty() else null
    }
    val listState = rememberLazyListState()
    // A new filter or order starts at the top; a rotation keeps the place.
    var shownQuery by rememberSaveable(stateSaver = SongQuery.Saver) { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query != shownQuery) {
            shownQuery = query
            listState.scrollToItem(0)
        }
    }
    val title = stringResource(Res.string.songs_title)

    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        // An unreadable song list is not an empty library: nothing is known, so nothing shows.
        list?.takeIf { ledger.readable }?.let { (songs, noSongs) ->
            if (LocalUiGraph.current.features.otherPlayers) StatusBar(songs, query, onQuery, Modifier.padding(horizontal = ScreenPadding))
            if (songs.statuses.isNotEmpty()) StatusChips(songs, query, onQuery)
            ResultLine(songs.shown, query, onQuery)
            SongSections(songs, noSongs, leftOut, query, onQuery, listState) { path -> ledger.entries[path]?.let(onPick) }
        }
    }
}

/** Four equal segments, one per group: icon and count over the label; tap to filter, tap again to clear. Empty groups wait. */
@Composable
private fun StatusBar(list: SongList, query: SongQuery, onQuery: (SongQuery) -> Unit, modifier: Modifier = Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(24.dp)).padding(4.dp),
    ) {
        SongGroup.entries.forEach { group ->
            val count = list.groupCounts.getValue(group)
            val selected = query.group == group
            StatusSegment(group, count, selected, Modifier.weight(1f)) {
                onQuery(query.copy(group = if (selected) null else group, status = null))
            }
        }
    }
}

@Composable
private fun StatusSegment(group: SongGroup, count: Int, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val tone = LocalStatusColors.current[group.tone]
    val highlight = LocalBrandColors.current.highlight
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val label = stringResource(group.label)
    val description = stringResource(Res.string.filter_count, label, formatCount(count))
    val enabled = count > 0 || selected
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) tone.container else Color.Transparent)
            .drawBehind {
                // The sung line, centred under the selected segment.
                if (selected) {
                    val line = Size(SUNG_LINE_WIDTH.toPx(), SUNG_LINE_HEIGHT.toPx())
                    drawRoundRect(highlight, Offset((size.width - line.width) / 2, size.height - line.height - 3.dp.toPx()), line, CornerRadius(line.height / 2))
                }
            }
            .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = description }
            .heightIn(min = 56.dp)
            .padding(start = 2.dp, end = 2.dp, top = 6.dp, bottom = 9.dp),
    ) {
        val content = when {
            selected -> tone.onContainer
            enabled -> MaterialTheme.colorScheme.onSurface
            else -> muted.copy(alpha = DISABLED)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(painterOf(group.icon), contentDescription = null, tint = if (selected) tone.onContainer else tone.accent.copy(alpha = if (enabled) 1f else DISABLED), modifier = Modifier.size(17.dp))
            Text(formatCount(count), style = MaterialTheme.typography.titleSmall.tabular(), color = content, maxLines = 1)
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (selected) tone.onContainer else muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The statuses of the selected group with songs; none selected means the whole group. */
@Composable
private fun StatusChips(list: SongList, query: SongQuery, onQuery: (SongQuery) -> Unit) {
    val reduced = LocalReducedMotion.current
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = ScreenPadding), modifier = Modifier.padding(top = 8.dp)) {
        items(list.statuses, key = { it.name }, contentType = { "chip" }) { status ->
            val style = status.style
            val selected = query.status?.let { sameChip(it, status) } == true
            val label = stringResource(style.label)
            val count = list.chipCount(status)
            val description = stringResource(Res.string.filter_count, label, formatCount(count))
            LyrifyChip(
                selected = selected,
                onClick = { onQuery(query.copy(status = if (selected) null else status)) },
                role = Role.Checkbox,
                tone = style.tone,
                icon = style.icon,
                iconTint = LocalStatusColors.current[style.tone].accent,
                count = count,
                modifier = rowMotion(reduced).semantics { contentDescription = description },
            ) { Text(label, maxLines = 1) }
        }
    }
}

/** "1,345 songs", and Clear while a search or filter narrows the list. */
@Composable
private fun ResultLine(shown: Int, query: SongQuery, onQuery: (SongQuery) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = ScreenPadding, end = 4.dp)) {
        Text(
            pluralStringResource(Res.plurals.songs_count, shown, formatCount(shown)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (query.filtered) LyrifyButton(stringResource(Res.string.songs_clear_filters), onClick = { onQuery(SongQuery(sort = query.sort)) }, kind = ButtonKind.GHOST, compact = true)
    }
}

@Composable
private fun SongSections(
    list: SongList,
    noSongs: Boolean,
    leftOut: Boolean,
    query: SongQuery,
    onQuery: (SongQuery) -> Unit,
    state: LazyListState,
    onOpen: (String) -> Unit,
) {
    val reduced = LocalReducedMotion.current
    LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (list.sections.isEmpty()) {
            item(key = "empty", contentType = "empty") {
                if (noSongs && leftOut) {
                    EmptyState(EmptyArt.Glyph, stringResource(Res.string.lib_playlist_none_shown_title), rowMotion(reduced))
                } else if (noSongs) {
                    EmptyState(EmptyArt.Glyph, stringResource(Res.string.songs_empty_title), rowMotion(reduced), text = stringResource(if (LocalUiGraph.current.features.otherPlayers) Res.string.songs_empty else Res.string.songs_empty_folder))
                } else {
                    EmptyState(
                        EmptyArt.Icon(glyph(Glyph.SEARCH_OFF)),
                        stringResource(Res.string.songs_no_match),
                        rowMotion(reduced),
                        action = stringResource(Res.string.songs_clear_all),
                        onAction = { onQuery(SongQuery(sort = query.sort)) },
                    )
                }
            }
        }
        list.sections.forEach { section ->
            stickyHeader(key = "section ${section.section}", contentType = "section") { SectionHeader(section.section) }
            items(section.songs, key = { it.path }, contentType = { "song" }) { entry -> SongRow(entry, rowMotion(reduced)) { onOpen(entry.path) } }
        }
    }
}

@Composable
private fun SectionHeader(section: Section) {
    val text = when (section) {
        Section.Today -> stringResource(Res.string.header_today)
        Section.Yesterday -> stringResource(Res.string.header_yesterday)
        Section.ThisWeek -> stringResource(Res.string.header_week)
        Section.Earlier -> stringResource(Res.string.header_earlier)
        is Section.Letter -> section.letter
    }
    // A small capsule at the start, over the rows as they scroll under it.
    Box(Modifier.fillMaxWidth().padding(horizontal = ScreenPadding, vertical = 6.dp)) {
        SectionTitle(
            text,
            Modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .heightIn(min = 28.dp)
                .wrapContentHeight()
                .padding(horizontal = 12.dp),
        )
    }
}

/** One TalkBack stop: "title, artist, status, length" (no status for [librarySongs]); the cover and its badge are decorative. */
@Composable
private fun SongRow(entry: LedgerEntry, modifier: Modifier, onOpen: () -> Unit) {
    val artist = artistOf(entry)
    val status = entry.status.takeIf { LocalUiGraph.current.features.otherPlayers }
    val description = listOfNotNull(entry.title, artist, status?.let { stringResource(it.style.label) }, lengthWords(entry.durationMs).ifEmpty { null }).joinToString(", ")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .fillMaxWidth()
            // The press tints a pill inside the gutter, not a band across the screen.
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = stringResource(Res.string.tones_choose_song), onClick = onOpen)
            .semantics { contentDescription = description }
            .heightIn(min = 64.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        SongCover(SongArt(entry.path), status = status)
        Column(Modifier.weight(1f)) {
            Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                SongLength(entry.durationMs, Modifier.padding(start = 8.dp))
            }
        }
    }
}

/** The song's artist, or "No artist" when its tags name none. */
@Composable
fun artistOf(entry: LedgerEntry): String = entry.artist?.takeIf { TrackNames.cleanArtist(it) != null } ?: stringResource(Res.string.check_no_artist)

private const val DISABLED = 0.38f

package app.lyrify.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.books.Media3Chapters
import app.lyrify.books.looksLikeBook
import app.lyrify.books.readsChaptersFor
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LyricsStatus
import app.lyrify.huddle.campAddsMany
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerGraph
import app.lyrify.player.PlayerUi
import app.lyrify.player.campCopyId
import app.lyrify.player.campPlayNext
import app.lyrify.tones.SavedTone
import app.lyrify.tones.ToneFiles
import app.lyrify.tones.TonePlayer
import kotlinx.coroutines.launch
import java.util.Locale

// The song sheet, Add to, Song info, the selection's More and their dialogs; [SongSheetsHost] opens them.

/**
 * The song sheet, every song's "⋯" (the player's since user feedback 2026-11-25 item 86, every list's since the owner's
 * 4.2 notes item 6): the song at its head (none for a file another app opened, which is not in the library), then Add
 * to, Share and Send to a friend as three big buttons, a suggestion's own choices and the heart across the sheet, then
 * Go to, Playback and Edit under their titles, two to a row (one left alone takes the whole row), the [bookmarks] slot,
 * and the rows that take the song out apart at the bottom, Move to trash in red. [rows] say which show ([sheetRows],
 * [playerMenuRows]), each in its part; [onRow] does what each says, but for Go to album and Go to artist, the head's
 * links ([onAlbum], [onArtist]; a tag of several artists asks which one first, [ArtistLink]). Share asks Song or Lyrics
 * first for a song with lyrics to share ([onShareLyrics], [ShareChoice]). [ui] gives a list's song its heart, its
 * lyrics' status and its book; [player], the song playing its own tiles' words (Sleep's time left, Stop the part).
 */
@Composable
internal fun SongMenuSheet(
    song: Song?,
    title: String,
    artists: List<String>,
    rows: List<SheetRow>,
    onArtist: (String) -> Unit,
    onAlbum: (() -> Unit)?,
    onShareLyrics: (() -> Unit)?,
    onDismiss: () -> Unit,
    ui: LibraryUi? = null,
    player: PlayerUi? = null,
    bookmarks: (@Composable () -> Unit)? = null,
    onRow: (SheetRow) -> Unit,
) {
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp, padding = 12.dp) {
        song?.let { SongSheetHeader(it, title, artists, onArtist, onAlbum, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp)) }
        rows.groupBy { it.part }.forEach { (part, inPart) ->
            key(part) {
                when (part) {
                    SheetPart.TOP -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        inPart.forEach { row ->
                            when (row) {
                                SheetRow.ADD_TO -> PeekTile(R.drawable.ic_playlist_add, stringResource(R.string.player_menu_add_to)) { onRow(row) }
                                // With lyrics to share, Song or Lyrics in a small menu under the button; else the song at once.
                                SheetRow.SHARE -> ShareChoice(onShareLyrics != null, onSong = { onRow(row) }, onLyrics = { onShareLyrics?.invoke() }, Modifier.weight(1f)) { tap ->
                                    PeekTile(R.drawable.ic_share, stringResource(R.string.share), modifier = Modifier.fillMaxWidth(), onClick = tap)
                                }
                                SheetRow.SEND -> PeekTile(R.drawable.ic_send, stringResource(R.string.huddle_send)) { onRow(row) }
                                else -> Unit
                            }
                        }
                    }
                    SheetPart.WIDE -> Column {
                        inPart.forEach { row ->
                            when (row) {
                                SheetRow.NOT_NOW -> ActionRow(R.drawable.ic_snooze, stringResource(R.string.suggest_not_now), supporting = stringResource(R.string.suggest_not_now_line), iconTint = LocalBrandColors.current.suggestion) { onRow(row) }
                                SheetRow.NEVER -> ActionRow(R.drawable.ic_block, stringResource(R.string.suggest_never), supporting = stringResource(R.string.suggest_never_line), iconTint = LocalBrandColors.current.suggestion) { onRow(row) }
                                // Why this? closes a suggestion's own choices; the heart follows under a line.
                                SheetRow.WHY -> {
                                    ActionRow(R.drawable.ic_help, stringResource(R.string.suggest_why), supporting = stringResource(R.string.suggest_why_line), chevron = true, iconTint = LocalBrandColors.current.suggestion) { onRow(row) }
                                    HorizontalDivider(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                }
                                SheetRow.FAVOURITE -> FavouriteRow(song != null && ui?.isFavourite(song) == true) { onRow(row) }
                                else -> Unit
                            }
                        }
                    }
                    // Under a line at the bottom: each takes the song out, of this playlist or queue, of KJB's lists, or off the phone.
                    SheetPart.TRASH -> {
                        bookmarks?.invoke()
                        HorizontalDivider(Modifier.padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Column {
                            inPart.forEach { row ->
                                when (row) {
                                    SheetRow.REMOVE_FROM_QUEUE -> ActionRow(R.drawable.ic_playlist_remove, stringResource(R.string.lib_remove_from_queue)) { onRow(row) }
                                    SheetRow.REMOVE_FROM_PLAYLIST -> ActionRow(R.drawable.ic_playlist_remove, stringResource(R.string.lib_remove_from_playlist)) { onRow(row) }
                                    SheetRow.HIDE -> ActionRow(R.drawable.ic_visibility_off, stringResource(R.string.lib_hide)) { onRow(row) }
                                    SheetRow.MOVE_TO_TRASH -> ActionRow(R.drawable.ic_delete, stringResource(R.string.lib_move_to_trash), danger = true) { onRow(row) }
                                    else -> Unit
                                }
                            }
                        }
                    }
                    else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionTitle(
                            stringResource(
                                when (part) {
                                    SheetPart.GO_TO -> R.string.player_menu_go_to
                                    SheetPart.PLAYBACK -> R.string.player_menu_playback
                                    else -> R.string.player_menu_edit
                                },
                            ),
                            Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
                        )
                        inPart.chunked(2).forEach { pair ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                                pair.forEach { row ->
                                    when (row) {
                                        SheetRow.ALBUM -> onAlbum?.let { MenuTile(R.drawable.ic_album, stringResource(R.string.player_menu_album), it) }
                                        // A tag of several artists asks which one, in a small menu under the tile.
                                        SheetRow.ARTIST -> ArtistLink(artists, onArtist, Modifier.weight(1f).fillMaxHeight()) { go ->
                                            go?.let { Row(Modifier.fillMaxHeight()) { MenuTile(R.drawable.ic_person, stringResource(R.string.player_menu_artist), it) } }
                                        }
                                        SheetRow.MORE_LIKE -> MenuTile(R.drawable.ic_explore, stringResource(R.string.suggest_more_like), onClick = { onRow(row) })
                                        SheetRow.PLAY_NEXT -> MenuTile(R.drawable.ic_queue_play_next, stringResource(R.string.lib_play_next), onClick = { onRow(row) })
                                        SheetRow.KEEP_MOOD -> MenuTile(R.drawable.ic_graphic_eq, stringResource(if (player?.queue?.mood != null) R.string.suggest_keep_mood_stop else R.string.suggest_keep_mood), onClick = { onRow(row) })
                                        SheetRow.SPEED -> MenuTile(R.drawable.ic_speed, stringResource(R.string.player_menu_speed), onClick = { onRow(row) })
                                        // Out of the player's second row since 3.1; what a running timer has left shows under its name.
                                        SheetRow.SLEEP -> player?.let { SleepTile(it) { onRow(row) } }
                                        SheetRow.REPEAT_PART -> MenuTile(R.drawable.ic_repeat, stringResource(if (player != null && rememberPartOn(player)) R.string.part_stop else R.string.player_menu_ab), onClick = { onRow(row) })
                                        SheetRow.BOOKMARK -> MenuTile(R.drawable.ic_bookmark_add, stringResource(R.string.player_menu_bookmark), onClick = { onRow(row) })
                                        SheetRow.BOOKMARKS -> MenuTile(R.drawable.ic_bookmark, stringResource(R.string.bookmarks_title), onClick = { onRow(row) })
                                        SheetRow.PLAY_ON -> MenuTile(R.drawable.ic_speaker, stringResource(R.string.player_menu_play_on), onClick = { onRow(row) })
                                        // KJB's equalizer (AudioScreens.kt); the phone's own sound effects open from inside it.
                                        SheetRow.EQUALIZER -> MenuTile(R.drawable.ic_equalizer, stringResource(R.string.player_menu_equalizer), onClick = { onRow(row) })
                                        // The lyrics' status under the word, as the row's pill said it.
                                        SheetRow.LYRICS -> MenuTile(R.drawable.ic_lyrics, stringResource(R.string.lib_lyrics), onClick = { onRow(row) }, supporting = song?.let { ui?.status(it) }?.let { stringResource(it.style.label) })
                                        SheetRow.TONE -> MenuTile(R.drawable.ic_ring_volume, stringResource(R.string.player_menu_tone), onClick = { onRow(row) })
                                        SheetRow.CUT -> MenuTile(R.drawable.ic_content_cut, stringResource(R.string.cut_row), onClick = { onRow(row) })
                                        // "Song info and tags" where Edit tags has no tile of its own (the player's): Song info has it at its foot.
                                        SheetRow.SONG_INFO -> MenuTile(R.drawable.ic_info, stringResource(if (SheetRow.EDIT_TAGS in rows) R.string.lib_song_info else R.string.player_menu_info), onClick = { onRow(row) })
                                        SheetRow.EDIT_TAGS -> MenuTile(R.drawable.ic_sell, stringResource(R.string.lib_edit_tags), onClick = { onRow(row) })
                                        SheetRow.COVERS_TAGS -> MenuTile(R.drawable.ic_album, stringResource(R.string.tools_covers), onClick = { onRow(row) })
                                        SheetRow.BOOK -> {
                                            val library = ui?.library
                                            val context = LocalContext.current
                                            // An .m4a with chapters, a podcast or a long lone file: Mark as book is suggested, never done by
                                            // itself (books/Books.kt). The chapters are read once the sheet is open.
                                            val chaptered by produceState(false, song?.path, library) {
                                                if (song != null && library != null && readsChaptersFor(song, library)) value = Media3Chapters(context).read(song.path, song.durationMs)?.isNotEmpty() == true
                                            }
                                            val looks = remember(song, library, chaptered) { song != null && library != null && looksLikeBook(song, library, chaptered) }
                                            MenuTile(
                                                R.drawable.ic_auto_stories,
                                                stringResource(if (song != null && library?.bookOf(song.path) != null) R.string.book_not else R.string.book_mark),
                                                onClick = { onRow(row) },
                                                supporting = if (looks) stringResource(R.string.book_looks_like) else null,
                                            )
                                        }
                                        else -> Unit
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

/**
 * An album's or an artist's "⋯", as the song sheet: [art], [title] and [line] at its head, then [rows] (Play next, Add
 * to, Shuffle, then the album's or the artist's own).
 */
@Composable
internal fun CollectionMenuSheet(title: String, line: String, art: @Composable () -> Unit, rows: List<CollectionRow>, onDismiss: () -> Unit, onRow: (CollectionRow) -> Unit) {
    LyrifySheet(onDismiss = onDismiss, spacing = 14.dp, padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(horizontal = 8.dp)) {
            art()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = SheetSongTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Column {
            rows.forEach { row ->
                when (row) {
                    CollectionRow.PLAY_NEXT -> ActionRow(R.drawable.ic_queue_play_next, stringResource(R.string.lib_play_next)) { onRow(row) }
                    CollectionRow.ADD_TO -> ActionRow(R.drawable.ic_playlist_add, stringResource(R.string.lib_add_to), chevron = true) { onRow(row) }
                    CollectionRow.SHUFFLE -> ActionRow(R.drawable.ic_shuffle, stringResource(R.string.lib_shuffle)) { onRow(row) }
                    CollectionRow.SEND -> ActionRow(R.drawable.ic_send, stringResource(R.string.huddle_send), chevron = true) { onRow(row) }
                    CollectionRow.GO_TO_ARTIST -> ActionRow(R.drawable.ic_person, stringResource(R.string.player_menu_artist)) { onRow(row) }
                    CollectionRow.COVERS_TAGS -> ActionRow(R.drawable.ic_album, stringResource(R.string.tools_covers)) { onRow(row) }
                    CollectionRow.EDIT_ALBUM -> ActionRow(R.drawable.ic_edit, stringResource(R.string.lib_edit_album)) { onRow(row) }
                    CollectionRow.RENAME_ARTIST -> ActionRow(R.drawable.ic_edit, stringResource(R.string.edit_rename_artist)) { onRow(row) }
                    CollectionRow.MERGE_WITH -> ActionRow(R.drawable.ic_merge, stringResource(R.string.edit_merge_with)) { onRow(row) }
                }
            }
        }
    }
}

/**
 * The sheet's head: the cover, the title, and the artist and album as links when their pages exist, with the length. A
 * tag of several [artists] asks which one first ([ArtistLink]).
 */
@Composable
internal fun SongSheetHeader(song: Song, title: String, artists: List<String>, onArtist: (String) -> Unit, onAlbum: (() -> Unit)?, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = modifier) {
        SongCover(SongArt(song.path, song.ref.mediaStoreId), size = 72.dp, shape = MaterialTheme.shapes.medium)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = SheetSongTitle, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            ArtistLink(artists, onArtist) { go -> LinkText(song.artist ?: stringResource(R.string.check_no_artist), go) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinkText(song.album ?: stringResource(R.string.lib_unknown_album), onAlbum, Modifier.weight(1f, fill = false))
                // As the rows write it, said in words to TalkBack; nothing for a length unknown.
                rowLength(song.durationMs)?.let { length ->
                    val words = lengthWords(song.durationMs)
                    Text(
                        stringResource(R.string.lib_after_dot, length),
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.semantics { contentDescription = words },
                    )
                }
            }
        }
    }
}

/**
 * An artist or album name: the prototype's link (.lnk, on-surface medium with a coral underline) when it opens a page,
 * else plain text. The line keeps its 20 dp; Compose widens a small target's touch to 48 dp.
 */
@Composable
internal fun LinkText(text: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.bodyMedium
    if (onClick == null) {
        Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
        return
    }
    Text(
        text,
        style = style,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clickable(role = Role.Button, onClick = onClick).linkUnderline(LocalBrandColors.current.highlight),
    )
}

/** The sheet's song title (.shh .t): Bricolage 21/26. */
private val SheetSongTitle = display(21, 26, -0.01)

/**
 * A row of a sheet: its icon, its words (and a [supporting] line under them), maybe a value and a chevron; 52 dp tall;
 * [danger] in red; dimmed and fixed when not [enabled], as CheckRow is.
 */
@Composable
internal fun ActionRow(
    @DrawableRes icon: Int,
    text: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    danger: Boolean = false,
    chevron: Boolean = false,
    iconTint: Color = Color.Unspecified,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val content = if (danger) colors.error else colors.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .padding(horizontal = 8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = iconTint.takeOrElse { if (danger) colors.error else colors.onSurfaceVariant }, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyLarge, color = content)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
        // The tail (.tail): its value and the chevron 6 dp apart.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            trailing?.invoke()
            if (chevron) Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

/** The heart as a sheet row: a filled coral heart and "On" while it is on; TalkBack hears what a tap does. */
@Composable
private fun FavouriteRow(on: Boolean, onToggle: () -> Unit) {
    val brand = LocalBrandColors.current
    val colors = MaterialTheme.colorScheme
    val label = stringResource(heartLabel(on))
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { contentDescription = label }
            .heightIn(min = 52.dp)
            .padding(horizontal = 8.dp),
    ) {
        Icon(
            painterResource(if (on) R.drawable.ic_favorite_fill else R.drawable.ic_favorite),
            contentDescription = null,
            tint = if (on) brand.highlight else colors.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Text(stringResource(R.string.lib_favourite), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        // "On" with a coral check (.tick), fading in and out with the heart.
        AnimatedVisibility(on, enter = fadeIn(tween(Motion.QUICK_MS)), exit = fadeOut(tween(Motion.QUICK_MS))) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = brand.highlight, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.lib_on), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            }
        }
    }
}

/**
 * Add to, the one door for one song or many. In a Camp this phone may add to, Add to the Camp first (ma1), all the songs
 * at once, or why it cannot take them (more than 10, several toward a host on 4.2: a tap says so, the songs stay
 * picked). Then queues: the queue playing by name, with Play next and Add to end (without one, Play next and Add to
 * queue), then the other queues and New queue; then Favourites, then the user's playlists and New playlist. A place that
 * already holds every song is ticked.
 */
@Composable
internal fun AddToSheet(songs: List<SongRef>, title: String, ui: LibraryUi, onDismiss: () -> Unit, onTarget: (AddTarget) -> Unit) {
    val view = rememberCampView()
    val huddle = rememberHuddleState()
    val camp = view.campId?.takeIf { campAdds(view, huddle?.self) }
    val copy = campCopyId(view, playing = false)
    val playingCopy = campCopyId(view, playing = true)
    val context = LocalContext.current
    val queues by remember(context) { Lyrify.playback(context).queues }.collectAsStateWithLifecycle()
    // The queue playing as Play next reads it on its tap (rememberSongActions); queues changes with it.
    val targets = remember(queues, ui.playlists.playlists, camp, copy, playingCopy, campPlayNext(view)) {
        addTargets(queues, ui.playlists.playlists, camp, copy, playingCopy, campNext = campPlayNext(view, PlayerGraph.core(context).book.value.current))
    }
    val playing = targets.firstNotNullOfOrNull { (it as? AddTarget.AddToQueue)?.playing }
    val paths = remember(songs) { songs.mapTo(HashSet()) { it.path } }
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    LyrifySheet(onDismiss = onDismiss, spacing = 4.dp, padding = 12.dp) {
        Column(Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.lib_add_to_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (AddTarget.Camp in targets) {
            // Huddle not read yet: Camp.add itself refuses several toward a host on 4.2.
            val limit = campAddLimit(songs.size, huddle?.let { campAddsMany(view, it) } ?: true)?.let { campAddLimitWords(it, view.hostName.orEmpty()) }
            val toasts = LocalToasts.current
            val scope = rememberCoroutineScope()
            NavRow(
                title = stringResource(R.string.camp_add),
                sub = limit ?: stringResource(R.string.camp_add_to_text),
                modifier = Modifier.padding(top = 12.dp),
                lead = { Tile(R.drawable.ic_local_fire_department, brand.highlightContainer, brand.highlight) },
                trailing = null,
            ) { if (limit == null) onTarget(AddTarget.Camp) else scope.launch { toasts.show(Toast(limit, R.drawable.ic_info)) } }
        }
        SectionTitle(stringResource(R.string.lib_queues), Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
        playing?.let { queue ->
            NavRow(
                title = queue.name,
                sub = pluralStringResource(R.plurals.lib_queue_playing, queue.songs, queue.songs),
                lead = { Tile(R.drawable.ic_graphic_eq, brand.highlightContainer, brand.highlight) },
                trailing = null,
            ) { onTarget(AddTarget.AddToQueue(queue)) }
        }
        if (targets.any { it == AddTarget.PlayNext || it is AddTarget.AddToQueue }) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
            if (AddTarget.PlayNext in targets) LyrifyButton(stringResource(R.string.lib_play_next), { onTarget(AddTarget.PlayNext) }, Modifier.weight(1f), kind = ButtonKind.SECONDARY)
            // Not listed while the Camp's copy plays: an add there would be dropped at its next song.
            if (targets.any { it is AddTarget.AddToQueue }) {
                LyrifyButton(
                    stringResource(if (playing != null) R.string.lib_add_to_end else R.string.lib_add_to_queue),
                    { onTarget(AddTarget.AddToQueue(playing)) },
                    Modifier.weight(1f),
                    kind = ButtonKind.SECONDARY,
                )
            }
        }
        var heading: Int? = R.string.lib_queues
        targets.forEach { target ->
            val section = when (target) {
                AddTarget.Camp, AddTarget.PlayNext, is AddTarget.AddToQueue -> null
                is AddTarget.Queue, AddTarget.NewQueue -> R.string.lib_queues
                AddTarget.Favourites -> R.string.lib_favourites
                is AddTarget.ToPlaylist, AddTarget.NewPlaylist -> R.string.lib_your_playlists
            }
            if (section != null && section != heading) {
                heading = section
                SectionTitle(stringResource(section), Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
            }
            when (target) {
                AddTarget.Camp, AddTarget.PlayNext, is AddTarget.AddToQueue -> Unit
                is AddTarget.Queue -> NavRow(
                    title = target.queue.name,
                    sub = pluralStringResource(R.plurals.lib_songs, target.queue.songs, target.queue.songs),
                    lead = { Tile(R.drawable.ic_queues) },
                    trailing = null,
                ) { onTarget(target) }
                AddTarget.NewQueue -> NewRow(stringResource(R.string.lib_new_queue)) { onTarget(target) }
                AddTarget.Favourites -> {
                    val favourites = ui.playlists.favouriteSongs
                    val all = remember(favourites, paths) { favourites.mapTo(HashSet()) { it.path }.containsAll(paths) }
                    NavRow(
                        title = stringResource(R.string.lib_favourites),
                        sub = pluralStringResource(R.plurals.lib_songs, favourites.size, favourites.size),
                        lead = { Tile(R.drawable.ic_favorite_fill, brand.highlightContainer, brand.highlight) },
                        trailing = if (all) ({ AddedTick() }) else null,
                    ) { onTarget(target) }
                }
                is AddTarget.ToPlaylist -> {
                    val all = remember(target.playlist.songs, paths) { target.playlist.songs.mapTo(HashSet()) { it.path }.containsAll(paths) }
                    NavRow(
                        title = target.playlist.name,
                        sub = pluralStringResource(R.plurals.lib_songs, target.playlist.songs.size, target.playlist.songs.size),
                        lead = { PlaylistTile(target.playlist) },
                        trailing = if (all) ({ AddedTick() }) else null,
                    ) { onTarget(target) }
                }
                AddTarget.NewPlaylist -> NewRow(stringResource(R.string.lib_new_playlist)) { onTarget(target) }
            }
        }
    }
}

/** "Added", on a place that holds every song already. */
@Composable
internal fun AddedTick() {
    val brand = LocalBrandColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(end = 8.dp)) {
        Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = brand.highlight, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.lib_added), style = MaterialTheme.typography.labelLarge, color = brand.highlight)
    }
}

/**
 * Song info: its tags, length, file, format, plays and last play (KJB's own player's, as Your listening says them), when
 * it was added, and its lyrics; Edit tags pinned at its foot ([onEditTags]), so the player's "Song info and tags" is one
 * row (user feedback 2026-11-25, item 86).
 */
@Composable
internal fun SongInfoSheet(song: Song, ui: LibraryUi, onEditTags: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val plays = songPlaysInfo(song.ref)
    val format = listOfNotNull(
        song.fileName.substringAfterLast('.', "").ifEmpty { song.mimeType?.substringAfterLast('/').orEmpty() }.uppercase(Locale.ROOT).ifEmpty { null },
        song.durationMs.takeIf { it > 0 }?.let { stringResource(R.string.lib_kbps, song.sizeBytes * BITS_PER_BYTE / it) },
        Formatter.formatShortFileSize(context, song.sizeBytes),
    ).joinToString(" · ")
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 0.dp,
        footer = { LyrifyButton(stringResource(R.string.lib_edit_tags), onEditTags, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = R.drawable.ic_sell) },
    ) {
        Text(stringResource(R.string.lib_song_info), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp).semantics { heading() })
        InfoRow(R.drawable.ic_music_note, R.string.lib_info_title, song.title)
        InfoRow(R.drawable.ic_person, R.string.lib_info_artist, song.artist ?: stringResource(R.string.check_no_artist))
        InfoRow(R.drawable.ic_album, R.string.lib_info_album, listOfNotNull(song.album ?: stringResource(R.string.lib_unknown_album), song.year?.toString()).joinToString(" · "))
        song.albumArtist?.let { InfoRow(R.drawable.ic_person, R.string.lib_info_album_artist, it) }
        song.genre?.let { InfoRow(R.drawable.ic_category, R.string.lib_info_genre, it) }
        song.track?.let { InfoRow(R.drawable.ic_queue_music, R.string.lib_info_track, listOfNotNull(it.toString(), song.disc?.let { disc -> stringResource(R.string.lib_disc, disc) }).joinToString(" · ")) }
        rowLength(song.durationMs)?.let { InfoRow(R.drawable.ic_schedule, R.string.lib_info_length, it, words = lengthWords(song.durationMs)) }
        InfoRow(R.drawable.ic_folder_open, R.string.lib_info_file, song.folder + song.fileName, middleEllipsis = true)
        InfoRow(R.drawable.ic_graphic_eq, R.string.lib_info_format, format)
        plays?.let {
            InfoRow(R.drawable.ic_bar_chart, R.string.lib_info_plays, it.plays)
            InfoRow(R.drawable.ic_history, R.string.lib_info_last_played, it.lastPlayed)
        }
        song.addedAt?.let { InfoRow(R.drawable.ic_download, R.string.lib_info_added, dateText(it)) }
        InfoRow(R.drawable.ic_lyrics, R.string.lib_lyrics, ui.status(song)?.let { stringResource(it.style.label) } ?: stringResource(R.string.lib_not_looked_up))
    }
}

/** One fact of Song info: its icon, what it is, and its value (said as [words] when given); one TalkBack stop. */
@Composable
private fun InfoRow(@DrawableRes icon: Int, @StringRes label: Int, value: String, middleEllipsis: Boolean = false, words: String? = null) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = 52.dp).padding(vertical = 4.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Text(
                value,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = if (middleEllipsis) 1 else 2,
                overflow = if (middleEllipsis) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
                modifier = Modifier.semantics { words?.let { contentDescription = it } },
            )
        }
    }
}

/** The selection's More: Song info (one song only), Edit tags and Move to trash. */
@Composable
internal fun SelectionMoreSheet(count: Int, onInfo: (() -> Unit)?, onEditTags: () -> Unit, onHide: () -> Unit, onTrash: () -> Unit, onDismiss: () -> Unit) {
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp, padding = 12.dp) {
        Text(
            pluralStringResource(R.plurals.lib_selected, count, count),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() },
        )
        Column {
            onInfo?.let { ActionRow(R.drawable.ic_info, stringResource(R.string.lib_song_info), onClick = it) }
            ActionRow(R.drawable.ic_sell, stringResource(R.string.lib_edit_tags), onClick = onEditTags)
            ActionRow(R.drawable.ic_visibility_off, stringResource(R.string.lib_hide), onClick = onHide)
            ActionRow(R.drawable.ic_delete, stringResource(R.string.lib_move_to_trash), danger = true, onClick = onTrash)
        }
    }
}

/**
 * A name for something new or renamed: a field that starts at [start] ([NameField]), maybe a [text] saying why; Create
 * (or [confirm]) waits for a name.
 */
@Composable
internal fun NameDialog(
    title: String,
    start: String,
    @DrawableRes icon: Int,
    onDismiss: () -> Unit,
    @StringRes confirm: Int = R.string.lib_create,
    text: String? = null,
    onName: (String) -> Unit,
) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(nameField(start)) }
    ConfirmDialog(
        title = title,
        confirm = stringResource(confirm),
        dismiss = stringResource(R.string.remove_cancel),
        onConfirm = { onName(name.text.trim()) },
        onDismiss = onDismiss,
        text = text,
        icon = icon,
        destructive = false,
        confirmEnabled = name.text.isNotBlank(),
    ) {
        NameField(name, { name = it.copy(text = it.text.take(MAX_NAME)) }, stringResource(R.string.lib_name))
    }
}

/**
 * A dialog's name field: focused with the keyboard up when the dialog opens, not again after a turn of the phone
 * ([FocusOnOpen]), so a name is typed at once; a rename's text starts selected ([nameField]).
 */
@Composable
internal fun NameField(name: TextFieldValue, onName: (TextFieldValue) -> Unit, label: String) {
    val focus = remember { FocusRequester() }
    FocusOnOpen(focus, opens = 1)
    LyrifyField(name, onName, Modifier.fillMaxWidth().focusRequester(focus), label = label)
}

/** A name field's start, and Search's words at each Search tap: [start] all selected, so typing replaces it; empty for a new name. */
fun nameField(start: String): TextFieldValue = TextFieldValue(start, TextRange(0, start.length))

/** KJB's own "Move 2 songs to trash?", before the phone's: from the song sheet, a selection, the player and Duplicates. */
@Composable
internal fun SongTrashDialog(count: Int, onCancel: () -> Unit, onConfirm: () -> Unit) {
    ConfirmDialog(
        title = pluralStringResource(R.plurals.dupes_trash_title, count, count),
        text = stringResource(R.string.lib_trash_text),
        confirm = stringResource(R.string.dupes_trash_confirm),
        dismiss = stringResource(R.string.remove_cancel),
        onConfirm = onConfirm,
        onDismiss = onCancel,
    )
}

/**
 * Today's Tone editor with a library song. The editor reads only the song's path, title and length, so a song KJB has
 * not looked up yet gets an entry made for it here, never stored.
 */
@Composable
internal fun ToneEditorFor(song: Song, entry: LedgerEntry?, onSaved: (SavedTone) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val files = remember(context) { ToneFiles.of(context.applicationContext) }
    val player = remember(context, scope) { TonePlayer(context, scope) }
    DisposableEffect(player) { onDispose { player.stop() } }
    val tone = entry ?: LedgerEntry(path = song.path, title = song.title, artist = song.artist, album = song.album, durationMs = song.durationMs, status = LyricsStatus.NOT_FOUND, updatedAt = 0)
    ToneEditor(song = tone, files = files, player = player, onSaved = onSaved, onClose = onClose)
}

private const val BITS_PER_BYTE: Long = 8

/** The longest playlist or queue name. */
private const val MAX_NAME = 80

/** A row that cannot act now ([ActionRow]'s enabled), at Material's disabled opacity as CheckRow's. */
private const val DISABLED_ALPHA = 0.38f

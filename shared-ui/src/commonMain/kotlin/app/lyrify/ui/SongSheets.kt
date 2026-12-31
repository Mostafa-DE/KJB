@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.books.looksLikeBook
import app.lyrify.books.readsChaptersFor
import app.lyrify.library.Deleted
import app.lyrify.library.Song
import app.lyrify.player.PlayerUi
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_looks_like
import app.lyrify.sharedui.book_mark
import app.lyrify.sharedui.book_not
import app.lyrify.sharedui.bookmarks_title
import app.lyrify.sharedui.check_no_artist
import app.lyrify.sharedui.cut_row
import app.lyrify.sharedui.dupes_trash_confirm
import app.lyrify.sharedui.dupes_trash_title
import app.lyrify.sharedui.edit_merge_with
import app.lyrify.sharedui.edit_rename_artist
import app.lyrify.sharedui.huddle_send
import app.lyrify.sharedui.lib_add_to
import app.lyrify.sharedui.lib_after_dot
import app.lyrify.sharedui.lib_disc
import app.lyrify.sharedui.lib_edit_album
import app.lyrify.sharedui.lib_edit_tags
import app.lyrify.sharedui.lib_favourite
import app.lyrify.sharedui.lib_hide
import app.lyrify.sharedui.lib_info_added
import app.lyrify.sharedui.lib_info_album
import app.lyrify.sharedui.lib_info_album_artist
import app.lyrify.sharedui.lib_info_artist
import app.lyrify.sharedui.lib_info_file
import app.lyrify.sharedui.lib_info_format
import app.lyrify.sharedui.lib_info_genre
import app.lyrify.sharedui.lib_info_last_played
import app.lyrify.sharedui.lib_info_length
import app.lyrify.sharedui.lib_info_plays
import app.lyrify.sharedui.lib_info_title
import app.lyrify.sharedui.lib_info_track
import app.lyrify.sharedui.lib_kbps
import app.lyrify.sharedui.lib_lyrics
import app.lyrify.sharedui.lib_move_to_trash
import app.lyrify.sharedui.lib_not_looked_up
import app.lyrify.sharedui.lib_on
import app.lyrify.sharedui.lib_play_next
import app.lyrify.sharedui.lib_remove_from_playlist
import app.lyrify.sharedui.lib_remove_from_queue
import app.lyrify.sharedui.lib_selected
import app.lyrify.sharedui.lib_shuffle
import app.lyrify.sharedui.lib_song_delete
import app.lyrify.sharedui.lib_song_delete_text
import app.lyrify.sharedui.lib_song_delete_title
import app.lyrify.sharedui.lib_song_deleted
import app.lyrify.sharedui.lib_song_deleted_none
import app.lyrify.sharedui.lib_song_deleted_some
import app.lyrify.sharedui.lib_song_info
import app.lyrify.sharedui.lib_trash_changed
import app.lyrify.sharedui.lib_trash_text
import app.lyrify.sharedui.lib_unknown_album
import app.lyrify.sharedui.part_stop
import app.lyrify.sharedui.player_menu_ab
import app.lyrify.sharedui.player_menu_add_to
import app.lyrify.sharedui.player_menu_album
import app.lyrify.sharedui.player_menu_artist
import app.lyrify.sharedui.player_menu_bookmark
import app.lyrify.sharedui.player_menu_edit
import app.lyrify.sharedui.player_menu_equalizer
import app.lyrify.sharedui.player_menu_go_to
import app.lyrify.sharedui.player_menu_info
import app.lyrify.sharedui.player_menu_play_on
import app.lyrify.sharedui.player_menu_playback
import app.lyrify.sharedui.player_menu_speed
import app.lyrify.sharedui.player_menu_tone
import app.lyrify.sharedui.remove_cancel
import app.lyrify.sharedui.share
import app.lyrify.sharedui.suggest_keep_mood
import app.lyrify.sharedui.suggest_keep_mood_stop
import app.lyrify.sharedui.suggest_more_like
import app.lyrify.sharedui.suggest_never
import app.lyrify.sharedui.suggest_never_line
import app.lyrify.sharedui.suggest_not_now
import app.lyrify.sharedui.suggest_not_now_line
import app.lyrify.sharedui.suggest_why
import app.lyrify.sharedui.suggest_why_line
import app.lyrify.sharedui.tools_covers
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// The song sheet, Song info, the selection's More and their dialogs; [SongSheetsHost] opens them.

/**
 * The song sheet, every song's "⋯" (the player's since user feedback 2026-11-25 item 86, every list's since the owner's
 * 4.2 notes item 6): the song at its head (none for a file another app opened, which is not in the library), then Add
 * to, Share and Send to a friend as three big buttons, a suggestion's own choices and the heart across the sheet, then
 * Go to, Playback and Edit under their titles, two to a row (one left alone takes the whole row), the [bookmarks] slot,
 * and the rows that take the song out apart at the bottom, Move to trash in red. [rows] say which show ([sheetRows],
 * [playerMenuRows]), each in its part; [onRow] does what each says, but for Go to album and Go to artist, the head's
 * links ([onAlbum], [onArtist]; a tag of several artists asks which one first, [ArtistLink]). Share asks Song or Lyrics
 * first for a song with lyrics to share ([onShareLyrics], [ShareChoice]). [ui] gives a list's song its heart, its
 * lyrics' status and its book; [player], the song playing its own tiles' words (Sleep's time left, Stop the part), and
 * [playing] says whether that is this song: the rows about its spot or its mood are dimmed, in their plain words, while
 * another one plays; [hasChapters] reads whether a song's file has any, for Mark as book, and leaves the main thread itself.
 */
@Composable
fun SongMenuSheet(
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
    playing: Boolean = true,
    bookmarks: (@Composable () -> Unit)? = null,
    hasChapters: (suspend (Song) -> Boolean)? = null,
    onRow: (SheetRow) -> Unit,
) {
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp, padding = 12.dp) {
        song?.let { SongSheetHeader(it, title, artists, onArtist, onAlbum, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp)) }
        val parts = rows.groupBy { it.part }
        (parts - SheetPart.TRASH).forEach { (part, inPart) ->
            key(part) {
                when (part) {
                    SheetPart.TOP -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        inPart.forEach { row ->
                            when (row) {
                                SheetRow.ADD_TO -> PeekTile(glyph(Glyph.PLAYLIST_ADD), stringResource(Res.string.player_menu_add_to)) { onRow(row) }
                                // With lyrics to share, Song or Lyrics in a small menu under the button; else the song at once.
                                SheetRow.SHARE -> ShareChoice(onShareLyrics != null, onSong = { onRow(row) }, onLyrics = { onShareLyrics?.invoke() }, Modifier.weight(1f)) { tap ->
                                    PeekTile(glyph(Glyph.SHARE), stringResource(Res.string.share), modifier = Modifier.fillMaxWidth(), onClick = tap)
                                }
                                SheetRow.SEND -> PeekTile(glyph(Glyph.SEND), stringResource(Res.string.huddle_send)) { onRow(row) }
                                else -> Unit
                            }
                        }
                    }
                    SheetPart.WIDE -> Column {
                        inPart.forEach { row ->
                            when (row) {
                                SheetRow.NOT_NOW -> ActionRow(glyph(Glyph.SNOOZE), stringResource(Res.string.suggest_not_now), supporting = stringResource(Res.string.suggest_not_now_line), iconTint = LocalBrandColors.current.suggestion) { onRow(row) }
                                SheetRow.NEVER -> ActionRow(glyph(Glyph.BLOCK), stringResource(Res.string.suggest_never), supporting = stringResource(Res.string.suggest_never_line), iconTint = LocalBrandColors.current.suggestion) { onRow(row) }
                                // Why this? closes a suggestion's own choices; the heart follows under a line.
                                SheetRow.WHY -> {
                                    ActionRow(glyph(Glyph.HELP), stringResource(Res.string.suggest_why), supporting = stringResource(Res.string.suggest_why_line), chevron = true, iconTint = LocalBrandColors.current.suggestion) { onRow(row) }
                                    HorizontalDivider(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
                                }
                                SheetRow.FAVOURITE -> FavouriteRow(song != null && ui?.isFavourite(song) == true) { onRow(row) }
                                else -> Unit
                            }
                        }
                    }
                    else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionTitle(
                            stringResource(
                                when (part) {
                                    SheetPart.GO_TO -> Res.string.player_menu_go_to
                                    SheetPart.PLAYBACK -> Res.string.player_menu_playback
                                    else -> Res.string.player_menu_edit
                                },
                            ),
                            Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
                        )
                        inPart.chunked(2).forEach { pair ->
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                                pair.forEach { row ->
                                    when (row) {
                                        SheetRow.ALBUM -> onAlbum?.let { MenuTile(glyph(Glyph.ALBUM), stringResource(Res.string.player_menu_album), it) }
                                        // A tag of several artists asks which one, in a small menu under the tile.
                                        SheetRow.ARTIST -> ArtistLink(artists, onArtist, Modifier.weight(1f).fillMaxHeight()) { go ->
                                            go?.let { Row(Modifier.fillMaxHeight()) { MenuTile(glyph(Glyph.PERSON), stringResource(Res.string.player_menu_artist), it) } }
                                        }
                                        SheetRow.MORE_LIKE -> MenuTile(glyph(Glyph.EXPLORE), stringResource(Res.string.suggest_more_like), onClick = { onRow(row) })
                                        SheetRow.PLAY_NEXT -> MenuTile(glyph(Glyph.QUEUE_PLAY_NEXT), stringResource(Res.string.lib_play_next), onClick = { onRow(row) })
                                        SheetRow.KEEP_MOOD -> MenuTile(glyph(Glyph.GRAPHIC_EQ), stringResource(if (playing && player?.queue?.mood != null) Res.string.suggest_keep_mood_stop else Res.string.suggest_keep_mood), onClick = { onRow(row) }, enabled = playing)
                                        SheetRow.SPEED -> tvOff().let { off -> MenuTile(glyph(Glyph.SPEED), stringResource(Res.string.player_menu_speed), onClick = { onRow(row) }, supporting = off, enabled = off == null) }
                                        // Out of the player's second row since 3.1; what a running timer has left shows under its name.
                                        SheetRow.SLEEP -> player?.let { SleepTile(it) { onRow(row) } }
                                        SheetRow.REPEAT_PART -> MenuTile(glyph(Glyph.REPEAT), stringResource(if (playing && player != null && rememberPartOn(player)) Res.string.part_stop else Res.string.player_menu_ab), onClick = { onRow(row) }, enabled = playing)
                                        SheetRow.BOOKMARK -> MenuTile(glyph(Glyph.BOOKMARK_ADD), stringResource(Res.string.player_menu_bookmark), onClick = { onRow(row) }, enabled = playing)
                                        SheetRow.BOOKMARKS -> MenuTile(glyph(Glyph.BOOKMARK), stringResource(Res.string.bookmarks_title), onClick = { onRow(row) })
                                        SheetRow.PLAY_ON -> tvOff().let { off -> MenuTile(glyph(Glyph.SPEAKER), stringResource(Res.string.player_menu_play_on), onClick = { onRow(row) }, supporting = off, enabled = off == null, button = LocalUiGraph.current.outputButton) }
                                        // KJB's equalizer (AudioScreens.kt); the phone's own sound effects open from inside it.
                                        SheetRow.EQUALIZER -> tvOff().let { off -> MenuTile(glyph(Glyph.EQUALIZER), stringResource(Res.string.player_menu_equalizer), onClick = { onRow(row) }, supporting = off, enabled = off == null) }
                                        // The lyrics' status under the word, as the row's pill said it.
                                        SheetRow.LYRICS -> MenuTile(glyph(Glyph.LYRICS), stringResource(Res.string.lib_lyrics), onClick = { onRow(row) }, supporting = song?.let { ui?.status(it) }?.let { stringResource(it.style.label) })
                                        SheetRow.TONE -> MenuTile(glyph(Glyph.RING_VOLUME), stringResource(Res.string.player_menu_tone), onClick = { onRow(row) })
                                        SheetRow.CUT -> MenuTile(glyph(Glyph.CONTENT_CUT), stringResource(Res.string.cut_row), onClick = { onRow(row) })
                                        // "Song info and tags" where Song info has Edit tags at its foot and it has no tile of its own (the player's).
                                        SheetRow.SONG_INFO -> MenuTile(glyph(Glyph.INFO), stringResource(if (SheetRow.EDIT_TAGS in rows || !LocalUiGraph.current.features.tagEditing) Res.string.lib_song_info else Res.string.player_menu_info), onClick = { onRow(row) })
                                        SheetRow.EDIT_TAGS -> MenuTile(glyph(Glyph.SELL), stringResource(Res.string.lib_edit_tags), onClick = { onRow(row) })
                                        SheetRow.COVERS_TAGS -> MenuTile(glyph(Glyph.ALBUM), stringResource(Res.string.tools_covers), onClick = { onRow(row) })
                                        SheetRow.BOOK -> {
                                            val library = ui?.library
                                            // An .m4a with chapters, a podcast or a long lone file: Mark as book is suggested, never done by
                                            // itself (books/Books.kt). The chapters are read once the sheet is open.
                                            val chaptered by produceState(false, song?.path, library, hasChapters != null) {
                                                if (song != null && library != null && hasChapters != null && readsChaptersFor(song, library)) value = hasChapters(song)
                                            }
                                            val looks = remember(song, library, chaptered) { song != null && library != null && looksLikeBook(song, library, chaptered) }
                                            MenuTile(
                                                glyph(Glyph.AUTO_STORIES),
                                                stringResource(if (song != null && library?.bookOf(song.path) != null) Res.string.book_not else Res.string.book_mark),
                                                onClick = { onRow(row) },
                                                supporting = if (looks) stringResource(Res.string.book_looks_like) else null,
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
        bookmarks?.invoke()
        // Under a line at the bottom: each takes the song out, of this playlist or queue, of KJB's lists, or off the phone.
        parts[SheetPart.TRASH]?.let { inPart ->
            HorizontalDivider(Modifier.padding(horizontal = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Column {
                inPart.forEach { row ->
                    when (row) {
                        SheetRow.REMOVE_FROM_QUEUE -> ActionRow(glyph(Glyph.PLAYLIST_REMOVE), stringResource(Res.string.lib_remove_from_queue)) { onRow(row) }
                        SheetRow.REMOVE_FROM_PLAYLIST -> ActionRow(glyph(Glyph.PLAYLIST_REMOVE), stringResource(Res.string.lib_remove_from_playlist)) { onRow(row) }
                        SheetRow.HIDE -> ActionRow(glyph(Glyph.VISIBILITY_OFF), stringResource(Res.string.lib_hide)) { onRow(row) }
                        SheetRow.MOVE_TO_TRASH -> ActionRow(glyph(Glyph.DELETE), stringResource(if (LocalUiGraph.current.deleteSongs == null) Res.string.lib_move_to_trash else Res.string.lib_song_delete), danger = true) { onRow(row) }
                        else -> Unit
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
fun CollectionMenuSheet(title: String, line: String, art: @Composable () -> Unit, rows: List<CollectionRow>, onDismiss: () -> Unit, onRow: (CollectionRow) -> Unit) {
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
                    CollectionRow.PLAY_NEXT -> ActionRow(glyph(Glyph.QUEUE_PLAY_NEXT), stringResource(Res.string.lib_play_next)) { onRow(row) }
                    CollectionRow.ADD_TO -> ActionRow(glyph(Glyph.PLAYLIST_ADD), stringResource(Res.string.lib_add_to), chevron = true) { onRow(row) }
                    CollectionRow.SHUFFLE -> ActionRow(glyph(Glyph.SHUFFLE), stringResource(Res.string.lib_shuffle)) { onRow(row) }
                    CollectionRow.SEND -> ActionRow(glyph(Glyph.SEND), stringResource(Res.string.huddle_send), chevron = true) { onRow(row) }
                    CollectionRow.GO_TO_ARTIST -> ActionRow(glyph(Glyph.PERSON), stringResource(Res.string.player_menu_artist)) { onRow(row) }
                    CollectionRow.COVERS_TAGS -> ActionRow(glyph(Glyph.ALBUM), stringResource(Res.string.tools_covers)) { onRow(row) }
                    CollectionRow.EDIT_ALBUM -> ActionRow(glyph(Glyph.EDIT), stringResource(Res.string.lib_edit_album)) { onRow(row) }
                    CollectionRow.RENAME_ARTIST -> ActionRow(glyph(Glyph.EDIT), stringResource(Res.string.edit_rename_artist)) { onRow(row) }
                    CollectionRow.MERGE_WITH -> ActionRow(glyph(Glyph.MERGE), stringResource(Res.string.edit_merge_with)) { onRow(row) }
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
            ArtistLink(artists, onArtist) { go -> LinkText(song.artist ?: stringResource(Res.string.check_no_artist), go) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinkText(song.album ?: stringResource(Res.string.lib_unknown_album), onAlbum, Modifier.weight(1f, fill = false))
                // As the rows write it, said in words to TalkBack; nothing for a length unknown.
                rowLength(song.durationMs)?.let { length ->
                    val words = lengthWords(song.durationMs)
                    Text(
                        stringResource(Res.string.lib_after_dot, length),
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
fun LinkText(text: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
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
            painterOf(if (on) glyph(Glyph.FAVORITE_FILL) else glyph(Glyph.FAVORITE)),
            contentDescription = null,
            tint = if (on) brand.highlight else colors.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Text(stringResource(Res.string.lib_favourite), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        // "On" with a coral check (.tick), fading in and out with the heart.
        AnimatedVisibility(on, enter = fadeIn(tween(Motion.QUICK_MS)), exit = fadeOut(tween(Motion.QUICK_MS))) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(painterOf(glyph(Glyph.CHECK)), contentDescription = null, tint = brand.highlight, modifier = Modifier.size(20.dp))
                Text(stringResource(Res.string.lib_on), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            }
        }
    }
}

/**
 * Song info: its tags, length, file, format, plays and last play ([plays], KJB's own player's, as Your listening says
 * them; null leaves them out), when it was added, and its lyrics where KJB looks them up ([UiFeatures.lyricsLookup]);
 * Edit tags pinned at its foot ([onEditTags], none without tag editing), so the player's "Song info and tags" is one row
 * (user feedback 2026-11-25, item 86).
 */
@Composable
fun SongInfoSheet(song: Song, ui: LibraryUi, plays: PlaysInfo?, onEditTags: (() -> Unit)?, onDismiss: () -> Unit) {
    val format = listOfNotNull(
        song.fileName.substringAfterLast('.', "").ifEmpty { song.mimeType?.substringAfterLast('/').orEmpty() }.uppercase().ifEmpty { null },
        song.durationMs.takeIf { it > 0 }?.let { stringResource(Res.string.lib_kbps, plainNumber(song.sizeBytes * BITS_PER_BYTE / it)) },
        shortFileSize(song.sizeBytes),
    ).joinToString(" · ")
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 0.dp,
        room = false,
        footer = onEditTags?.let { { LyrifyButton(stringResource(Res.string.lib_edit_tags), it, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = glyph(Glyph.SELL)) } },
    ) {
        Text(stringResource(Res.string.lib_song_info), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp).semantics { heading() })
        InfoRow(glyph(Glyph.MUSIC_NOTE), Res.string.lib_info_title, song.title)
        InfoRow(glyph(Glyph.PERSON), Res.string.lib_info_artist, song.artist ?: stringResource(Res.string.check_no_artist))
        InfoRow(glyph(Glyph.ALBUM), Res.string.lib_info_album, listOfNotNull(song.album ?: stringResource(Res.string.lib_unknown_album), song.year?.toString()).joinToString(" · "))
        song.albumArtist?.let { InfoRow(glyph(Glyph.PERSON), Res.string.lib_info_album_artist, it) }
        song.genre?.let { InfoRow(glyph(Glyph.CATEGORY), Res.string.lib_info_genre, it) }
        song.track?.let { InfoRow(glyph(Glyph.QUEUE_MUSIC), Res.string.lib_info_track, listOfNotNull(it.toString(), song.disc?.let { disc -> stringResource(Res.string.lib_disc, plainNumber(disc.toLong())) }).joinToString(" · ")) }
        rowLength(song.durationMs)?.let { InfoRow(glyph(Glyph.SCHEDULE), Res.string.lib_info_length, it, words = lengthWords(song.durationMs)) }
        InfoRow(glyph(Glyph.FOLDER_OPEN), Res.string.lib_info_file, song.folder + song.fileName, middleEllipsis = true)
        InfoRow(glyph(Glyph.GRAPHIC_EQ), Res.string.lib_info_format, format)
        plays?.let {
            InfoRow(glyph(Glyph.BAR_CHART), Res.string.lib_info_plays, it.plays)
            InfoRow(glyph(Glyph.HISTORY), Res.string.lib_info_last_played, it.lastPlayed)
        }
        song.addedAt?.let { InfoRow(glyph(Glyph.DOWNLOAD), Res.string.lib_info_added, dateText(it)) }
        if (LocalUiGraph.current.features.lyricsLookup) InfoRow(glyph(Glyph.LYRICS), Res.string.lib_lyrics, ui.status(song)?.let { stringResource(it.style.label) } ?: stringResource(Res.string.lib_not_looked_up))
    }
}

/** Song info's plays lines: [plays] "Played 23 times" or "Not played yet", [lastPlayed] "Today 14:05", "Never". */
@Immutable
@HiddenFromObjC
data class PlaysInfo(val plays: String, val lastPlayed: String)

/** One fact of Song info: its icon, what it is, and its value (said as [words] when given); one TalkBack stop. */
@Composable
private fun InfoRow(icon: Int, label: StringResource, value: String, middleEllipsis: Boolean = false, words: String? = null) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.heightIn(min = 52.dp).padding(vertical = 4.dp),
    ) {
        Icon(painterOf(icon), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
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

/** The selection's More: Song info (one song only), Edit tags, Hide and Move to trash; a null one has no row. */
@Composable
fun SelectionMoreSheet(count: Int, onInfo: (() -> Unit)?, onEditTags: (() -> Unit)?, onHide: (() -> Unit)?, onTrash: (() -> Unit)?, onDismiss: () -> Unit) {
    LyrifySheet(onDismiss = onDismiss, spacing = 8.dp, padding = 12.dp) {
        Text(
            pluralStringResource(Res.plurals.lib_selected, count, plainNumber(count.toLong())),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 8.dp).semantics { heading() },
        )
        Column {
            onInfo?.let { ActionRow(glyph(Glyph.INFO), stringResource(Res.string.lib_song_info), onClick = it) }
            onEditTags?.let { ActionRow(glyph(Glyph.SELL), stringResource(Res.string.lib_edit_tags), onClick = it) }
            onHide?.let { ActionRow(glyph(Glyph.VISIBILITY_OFF), stringResource(Res.string.lib_hide), onClick = it) }
            onTrash?.let { ActionRow(glyph(Glyph.DELETE), stringResource(if (LocalUiGraph.current.deleteSongs == null) Res.string.lib_move_to_trash else Res.string.lib_song_delete), danger = true, onClick = it) }
        }
    }
}

/**
 * KJB's own "Move 2 songs to trash?", before the phone's: from the song sheet, a selection, the player and Duplicates. On a
 * phone without a trash "Delete 2 songs?", or one song by its [title] ([UiGraph.deleteSongs]).
 */
@Composable
fun SongTrashDialog(count: Int, onCancel: () -> Unit, title: String = "", onConfirm: () -> Unit) {
    val forGood = LocalUiGraph.current.deleteSongs != null
    ConfirmDialog(
        title = if (forGood) pluralStringResource(Res.plurals.lib_song_delete_title, count, plainNumber(count.toLong()), title) else pluralStringResource(Res.plurals.dupes_trash_title, count, plainNumber(count.toLong())),
        text = if (forGood) pluralStringResource(Res.plurals.lib_song_delete_text, count) else stringResource(Res.string.lib_trash_text),
        confirm = stringResource(if (forGood) Res.string.lib_song_delete else Res.string.dupes_trash_confirm),
        dismiss = stringResource(Res.string.remove_cancel),
        onConfirm = onConfirm,
        onDismiss = onCancel,
        // A song's tag can be of any length, and the buttons must stay on the screen.
        titleLines = if (forGood) 2 else Int.MAX_VALUE,
    )
}

/** Says what a delete did ([UiGraph.deleteSongs]); null is a song that changed, so none was deleted. */
suspend fun ToastState.say(deleted: Deleted?) {
    val gone = deleted?.songs?.size ?: 0
    val text = when {
        deleted == null -> getString(Res.string.lib_trash_changed)
        deleted.left == 0 -> getPluralString(Res.plurals.lib_song_deleted, gone, plainNumber(gone.toLong()))
        gone == 0 -> getPluralString(Res.plurals.lib_song_deleted_none, deleted.left, plainNumber(deleted.left.toLong()))
        else -> getPluralString(Res.plurals.lib_song_deleted_some, deleted.left, plainNumber(gone.toLong()), plainNumber(deleted.left.toLong()))
    }
    show(if (deleted?.left == 0) Toast(text, glyph(Glyph.DELETE)) else Toast(text, glyph(Glyph.ERROR), Tone.ERROR))
}

private const val BITS_PER_BYTE: Long = 8

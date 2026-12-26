@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Artist
import app.lyrify.library.Playlist
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.check_no_artist
import app.lyrify.sharedui.lib_after_dot
import app.lyrify.sharedui.lib_favourite
import app.lyrify.sharedui.lib_mark_plain
import app.lyrify.sharedui.lib_mark_synced
import app.lyrify.sharedui.lib_more_for
import app.lyrify.sharedui.lib_play
import app.lyrify.sharedui.lib_playing
import app.lyrify.sharedui.lib_select
import app.lyrify.sharedui.lib_view_all
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.stringResource

// What every Library page's list is made of: a song's row, and the tiles, cards and headings.

/**
 * A song's row: its cover, title and artist, the lyrics icon after the artist for a song with lyrics, and for the song
 * playing its coral title, the equalizer mark and the green dot before the artist ([rowMarks]), which fade from row to
 * row as the song changes; a tap plays once a moment has passed with no second tap ([WaitingTap]), a double tap only
 * makes it a favourite ([doubleTapFavourite]; while selecting a tap acts at once), "⋯" opens the song sheet (none without
 * [onMore]), a long press selects (none without [onLongPress]). Search passes its [shownTitle] with the match
 * highlighted, and for a song found in its lyrics the matching [line] under the artist. While selecting, a tap on the
 * row or on its round check ([onCheck], 48 dp) picks or unpicks it, and a picked row has its own rounded fill
 * ([rowFill]). In a custom order the row starts with its [handle], before the cover, and TalkBack gets the row's
 * [moves]. A suggested song may carry its [reason] in grey under it ([ReasonLine]). The song's length ends the artist's
 * line ([SongLength]). A favourite song has the coral heart after its artist and lyrics icon, as Camp's queue rows show
 * theirs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    ui: LibraryUi,
    selecting: Boolean,
    selected: Boolean,
    onTap: () -> Unit,
    onLongPress: (() -> Unit)?,
    onMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onCheck: () -> Unit = onTap,
    handle: (@Composable () -> Unit)? = null,
    moves: List<CustomAccessibilityAction> = emptyList(),
    note: String? = null,
    shownTitle: AnnotatedString? = null,
    line: AnnotatedString? = null,
    reason: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val title = shownTitle?.text ?: ui.title(song)
    val artist = song.artist ?: stringResource(Res.string.check_no_artist)
    // Its own status only: a ledger write that leaves it as it was does not draw this row again.
    val status by remember(ui, song) { derivedStateOf { ui.status(song) } }
    val marks = rowMarks(status, song.path, LocalPlayingPath.current)
    val markWords = when (marks.lyrics) {
        LyricsMark.SYNCED -> stringResource(Res.string.lib_mark_synced)
        LyricsMark.PLAIN -> stringResource(Res.string.lib_mark_plain)
        LyricsMark.NONE -> null
    }
    val favourite = ui.isFavourite(song)
    // TalkBack says the length in words, "5 minutes 7 seconds".
    val description = songRowWords(title, artist, markWords, note, line?.text, if (marks.playing) stringResource(Res.string.lib_playing) else null, reason, lengthWords(song.durationMs).ifEmpty { null }, if (favourite) stringResource(Res.string.lib_favourite) else null)
    val tapLabel = stringResource(if (selecting) Res.string.lib_select else Res.string.lib_play)
    val holdLabel = if (onLongPress != null) stringResource(Res.string.lib_select) else null
    val tap = rememberWaitingTap(onTap)
    val brand = LocalBrandColors.current
    val playing = marks.playing
    val reduced = LocalReducedMotion.current
    val fill by animateColorAsState(if (selected) brand.highlightContainer.copy(alpha = SELECTED_ALPHA) else Color.Transparent, motion(tween(Motion.QUICK_MS), reduced), label = "row fill")
    val titleInk by animateColorAsState(
        when {
            playing && selected -> brand.onHighlightContainer
            playing -> brand.highlight
            else -> colors.onSurface
        },
        motion(tween(Motion.OPEN_MS), reduced),
        label = "row title",
    )
    // The fill is the whole row's, inset from its sides and ends ([rowFill]), so neighbours selected read as two rows.
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().drawBehind { drawRowFill(fill) }.padding(start = 8.dp, end = 4.dp)) {
        // The handle starts the row where the cover would, the cover and the words moving over by its width (fx15).
        handle?.invoke()
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(ROW_FILL_CORNER))
                .doubleTapFavourite(if (selecting) null else FavouriteTarget.Song(song.ref), waiting = tap)
                .combinedClickable(onClickLabel = tapLabel, onLongClickLabel = holdLabel, onLongClick = onLongPress?.takeUnless { selecting }, onClick = tap::click)
                .semantics {
                    contentDescription = description
                    if (selecting) this.selected = selected
                    if (moves.isNotEmpty()) customActions = moves
                }
                .heightIn(min = 64.dp)
                .padding(8.dp),
        ) {
            SongCover(SongArt(song.path, song.ref.mediaStoreId))
            Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The song playing (.srow.playing): the equalizer mark and its title in coral.
                    RowMark(playing, reduced) {
                        Icon(painterOf(glyph(Glyph.GRAPHIC_EQ)), contentDescription = null, tint = if (selected) brand.onHighlightContainer else brand.highlight, modifier = Modifier.padding(end = 4.dp).size(18.dp))
                    }
                    Text(
                        shownTitle ?: AnnotatedString(title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = titleInk,
                        fontWeight = if (playing) FontWeight.SemiBold else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The artist gives way first, then the note ("3 days ago"); the lyrics icon, heart and length are measured
                    // before either, so they always show whole.
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f, fill = false)) {
                            // Only the song playing has the green dot.
                            RowMark(playing, reduced) { PlayingDot(Modifier.padding(end = 6.dp)) }
                            Text(
                                artist,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (note != null) Text(stringResource(Res.string.lib_after_dot, note), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        // A song with lyrics, synced or plain: the lyrics icon right after its artist.
                        if (marks.lyrics != LyricsMark.NONE) LyricsIcon(Modifier.padding(start = 6.dp))
                        // On the artist's line, so the title keeps its room. Decorative: the row says "Favourite".
                        if (favourite) Icon(painterOf(glyph(Glyph.FAVORITE_FILL)), contentDescription = null, tint = if (selected) brand.onHighlightContainer else brand.highlight, modifier = Modifier.padding(start = 6.dp).size(14.dp))
                    }
                    // The song's length at the row's end, before "⋯": small print in the secondary ink, never wrapped or cut.
                    SongLength(song.durationMs, Modifier.padding(start = 8.dp))
                }
                if (line != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        Icon(painterOf(glyph(Glyph.LYRICS)), contentDescription = null, tint = LocalBrandColors.current.highlight, modifier = Modifier.padding(top = 2.dp).size(16.dp))
                        Text(line, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (reason != null) ReasonLine(reason)
            }
        }
        // Selection starts and ends with "⋯" and the checkbox fading through each other, never swapped at once.
        Crossfade(selecting, animationSpec = tween(if (reduced) Motion.REDUCED_MS else Motion.FADE_IN_MS), label = "row end") { checking ->
            if (checking) {
                // A tap on the check picks or unpicks the song, as a tap on the row does; TalkBack has it on the row.
                val press = remember { MutableInteractionSource() }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag(CHECK_TAG)
                        .clearAndSetSemantics {}
                        .clickable(interactionSource = press, indication = null, onClick = onCheck),
                ) { LyrifyCheckbox(selected, Modifier.indication(press, PressIndication(CircleShape, 0.9f))) }
            } else if (onMore != null) {
                ChromeIconButton(glyph(Glyph.MORE_HORIZ), stringResource(Res.string.lib_more_for, title), onMore, glass = false, tint = colors.onSurfaceVariant)
            }
        }
    }
}

/**
 * What TalkBack says for a song's row: its title, artist, lyrics, ([favourite]) that it is a favourite, note, [length] in
 * words and lyrics line, ([playing]) that it plays, and a suggestion's [reason].
 */
@HiddenFromObjC
fun songRowWords(title: String, artist: String, lyrics: String?, note: String?, line: String?, playing: String?, reason: String? = null, length: String? = null, favourite: String? = null): String =
    listOfNotNull(title, artist, lyrics, favourite, note, length, line, playing, reason).joinToString(", ")

/**
 * The path of the song KJB's own player has loaded; the shell provides it, so its row shows it playing. A song change
 * redraws the rows that read it, not the whole shell under it (area council u1).
 */
@HiddenFromObjC
val LocalPlayingPath = compositionLocalOf<String?> { null }

/** Whether a song has lyrics, as its row and the Songs filter see it: synced, plain, or none. */
@HiddenFromObjC
enum class LyricsMark { SYNCED, PLAIN, NONE }

/** The mark for a song whose ledger status is [status] (null: KJB has not looked it up). */
@HiddenFromObjC
fun lyricsMark(status: LyricsStatus?): LyricsMark = when (status) {
    LyricsStatus.SYNCED, LyricsStatus.EXISTING, LyricsStatus.AI_ALIGNED, LyricsStatus.AI_TRANSCRIBED -> LyricsMark.SYNCED
    LyricsStatus.PLAIN_ONLY, LyricsStatus.EXISTING_PLAIN -> LyricsMark.PLAIN
    else -> LyricsMark.NONE
}

/**
 * What a song's row marks besides its title: the lyrics icon after the artist ([lyrics]: synced or plain, none without
 * lyrics), and the green dot before it for the song [playing] now, which only one row of a list can have.
 */
@HiddenFromObjC
@Immutable
data class RowMarks(val lyrics: LyricsMark, val playing: Boolean)

/** The marks of the row of the song at [path], whose ledger status is [status], while the song at [playingPath] plays. */
@HiddenFromObjC
fun rowMarks(status: LyricsStatus?, path: String, playingPath: String?): RowMarks = RowMarks(lyricsMark(status), playing = path == playingPath)

/** A selected row's fill: the brand's container at 62% (.srow.sel). */
private const val SELECTED_ALPHA = 0.62f

/** A mark of the song playing that fades and slides in and out beside the words, never appearing at once. */
@Composable
private fun RowMark(shown: Boolean, reduced: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(shown, enter = chipIn(reduced), exit = chipOut(reduced)) { content() }
}

/** The green dot before the artist of the song playing. Decorative: the row is marked by its coral title. */
@Composable
private fun PlayingDot(modifier: Modifier) {
    val color = LocalStatusColors.current[Tone.SYNCED].accent
    Canvas(modifier.size(8.dp)) { drawCircle(color) }
}

/** The lyrics icon after a song's artist, in the secondary ink. Decorative: the row says "Synced lyrics" or "Lyrics". */
@Composable
fun LyricsIcon(modifier: Modifier = Modifier) {
    Icon(painterOf(glyph(Glyph.LYRICS)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.size(15.dp))
}

/** "New playlist", "New queue": a row with a plus tile and a coral title. */
@Composable
fun NewRow(title: String, onClick: () -> Unit) {
    val brand = LocalBrandColors.current
    NavRow(title = title, sub = null, titleColor = brand.highlight, lead = { Tile(glyph(Glyph.ADD), MaterialTheme.colorScheme.surfaceContainerHigh, brand.highlight) }, trailing = null, onClick = onClick)
}

/**
 * The covers of a list's mosaic (the prototype's .mosaic): the first song of each folder (an album, mostly), the first
 * four; two or three fill the four places in turn; one stays a single cover.
 */
@HiddenFromObjC
fun mosaicCovers(songs: List<SongRef>): List<SongRef> {
    val firsts = songs.distinctBy { it.path.substringBeforeLast('/') }.take(MOSAIC)
    return if (firsts.size in 2 until MOSAIC) List(MOSAIC) { firsts[it % firsts.size] } else firsts
}

private const val MOSAIC = 4

/** A playlist's tile: a 2x2 mosaic of its covers ([mosaicCovers]), one cover, or the playlist icon when it is empty. */
@Composable
fun PlaylistTile(playlist: Playlist, size: Dp = 48.dp) = MosaicTile(playlist.songs, size)

/**
 * A list's tile: a 2x2 mosaic of [songs]' covers ([mosaicCovers]), one cover, or the playlist icon when there is none; its
 * [corner] the prototype's, 14 dp at 48 dp (.mosaic) and 28 dp on a page's hero (.mosaic.big), unless a smaller tile says.
 */
@Composable
fun MosaicTile(songs: List<SongRef>, size: Dp = 48.dp, corner: Dp = if (size > 64.dp) 28.dp else 14.dp) {
    val covers = remember(songs) { mosaicCovers(songs) }
    val shape = RoundedCornerShape(corner)
    when (covers.size) {
        0 -> Tile(glyph(Glyph.QUEUE_MUSIC), size = size, corner = corner)
        1 -> covers.single().let { SongCover(SongArt(it.path, it.mediaStoreId), size = size, shape = shape) }
        else -> Column(Modifier.size(size).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            covers.chunked(2).forEach { pair ->
                Row {
                    pair.forEach { SongCover(SongArt(it.path, it.mediaStoreId), size = size / 2, shape = RectangleShape) }
                }
            }
        }
    }
}

/** An artist's round image: the cover of their newest album, or their initials. */
@Composable
fun ArtistAvatar(artist: Artist, size: Dp = 48.dp) {
    val cover = artist.albums.firstOrNull()?.songs?.firstOrNull() ?: artist.songs.firstOrNull()?.takeIf { artist.albums.isNotEmpty() }
    if (cover != null) {
        SongCover(SongArt(cover.path, cover.ref.mediaStoreId), size = size, shape = CircleShape)
        return
    }
    val initials = artist.name.split(' ').filter(String::isNotBlank).take(2).joinToString("") { it.take(1) }.uppercase()
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer)) {
        Text(initials, style = if (size > 64.dp) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

/**
 * An album as a card: its cover filling the width, its title and a line under it ([sub]: the artist, or the year). With
 * [favourite] a second tap soon after the one that opened it makes the album a favourite ([doubleTapFavourite]). Its
 * [ALBUM_CARD_TAG] reaches UiAutomator as a resource id, so a device test opens an album without knowing any.
 */
@Composable
fun AlbumCard(title: String, sub: String?, cover: Song?, modifier: Modifier = Modifier, favourite: FavouriteTarget? = null, onClick: () -> Unit) {
    val words = listOfNotNull(title, sub).joinToString(", ")
    Column(
        modifier
            .clip(RoundedCornerShape(22.dp))
            .doubleTapFavourite(favourite)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = words
                tagsAsResourceIds()
            }
            .testTag(ALBUM_CARD_TAG)
            .padding(bottom = 8.dp),
    ) {
        // Square across the card, without measuring its width in a subcomposition per card (council round 2).
        SongCover(cover?.let { SongArt(it.path, it.ref.mediaStoreId) }, Modifier.fillMaxWidth().aspectRatio(1f), shape = RoundedCornerShape(20.dp))
        Text(title, style = CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp).clearAndSetSemantics {})
        if (sub != null) Text(sub, style = CardLine, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
    }
}

/** An album card's test tag. */
@HiddenFromObjC
const val ALBUM_CARD_TAG: String = "album card"

/** An album card's title (.acard .at, 15/20 medium) and line (.aa, 13/18). */
private val CardTitle = body(15f, 20, 500)
private val CardLine = body(13f, 18)

/**
 * A section's title over a list, with its count and maybe "View all"; [top] dp above it (Built for you's less, fx5), at
 * least [height] tall (Built for you's lower, fx7).
 */
@Composable
fun ListHeading(title: String, count: Int? = null, top: Dp = 8.dp, height: Dp = 48.dp, onViewAll: (() -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = height).padding(start = ScreenPadding, end = 4.dp, top = top),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        if (count != null) {
            Text(
                formatCount(count),
                style = MaterialTheme.typography.labelLarge.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Box(Modifier.weight(1f))
        if (onViewAll != null) LyrifyButton(stringResource(Res.string.lib_view_all), onViewAll, kind = ButtonKind.GHOST, compact = true)
    }
}


package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.library.Adding
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.MusicAppSong
import app.lyrify.lyrics.TrackNames
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.add_added
import app.lyrify.sharedui.add_app
import app.lyrify.sharedui.add_app_empty
import app.lyrify.sharedui.add_app_line
import app.lyrify.sharedui.add_app_refused
import app.lyrify.sharedui.add_app_restricted
import app.lyrify.sharedui.add_button
import app.lyrify.sharedui.add_details
import app.lyrify.sharedui.add_failed
import app.lyrify.sharedui.add_fetching
import app.lyrify.sharedui.add_files
import app.lyrify.sharedui.add_files_line
import app.lyrify.sharedui.add_left_out
import app.lyrify.sharedui.add_lyrics
import app.lyrify.sharedui.add_more
import app.lyrify.sharedui.add_no_more_room
import app.lyrify.sharedui.add_no_room
import app.lyrify.sharedui.add_no_room_message
import app.lyrify.sharedui.add_no_room_rest
import app.lyrify.sharedui.add_none
import app.lyrify.sharedui.add_not_playable
import app.lyrify.sharedui.add_open_settings
import app.lyrify.sharedui.add_running
import app.lyrify.sharedui.add_running_line
import app.lyrify.sharedui.add_search
import app.lyrify.sharedui.add_stop
import app.lyrify.sharedui.add_stopped
import app.lyrify.sharedui.add_there
import app.lyrify.sharedui.add_title
import app.lyrify.sharedui.add_unavailable
import app.lyrify.sharedui.index_row_state
import app.lyrify.sharedui.insights_close
import app.lyrify.sharedui.lib_add
import app.lyrify.sharedui.lib_all
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenNotificationSettingsURLString
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.darwin.NSObject

/**
 * Add music (u-plan.md A15): its sheet while [open], and a message once an import has ended with the sheet closed. Placed
 * once in the shell, beside the pages, so it tells wherever the person is by then.
 */
@Composable
internal fun AddMusic(open: Boolean, onDismiss: () -> Unit) {
    val music = remember { IosLibraryGraph.graph().music }
    val adding by music.adding.collectAsStateWithLifecycle()
    AddMusicSheet(
        open, adding, music::musicApp, music::restricted,
        onFiles = rememberDocumentPicker(music::addFiles), onSongs = music::addSongs, onStop = music::stop, onSeen = music::seen, onDismiss = onDismiss,
    )
}

private enum class AddStep { CHOOSE, MUSIC_APP, RUNNING, ENDED }

/** [AddMusic] over what its import says ([adding]); [musicApp] gives the Music app's songs, null without permission, which the person can't give when it is [restricted]. */
@Composable
internal fun AddMusicSheet(
    open: Boolean,
    adding: Adding?,
    musicApp: suspend () -> List<MusicAppSong>?,
    restricted: () -> Boolean,
    onFiles: () -> Unit,
    onSongs: (List<MusicAppSong>) -> Unit,
    onStop: () -> Unit,
    onSeen: () -> Unit,
    onDismiss: () -> Unit,
) {
    var details by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf(false) }
    val shown by rememberUpdatedState(open || details)
    val seen by rememberUpdatedState(onSeen)
    // Material's sheet keeps the first onDismiss it got for a drag, so [close] can't go by its own [adding].
    val now by rememberUpdatedState(adding)
    val toasts = LocalToasts.current
    // An end that comes while the sheet slides away isn't read: its message tells it.
    var read by remember { mutableStateOf(false) }
    var unread by remember { mutableStateOf(0) }
    LaunchedEffect(adding, shown) {
        read = false
        if (adding is Adding.Ended && shown) {
            delay(READ_MS)
            read = true
        }
    }
    LaunchedEffect(adding, unread) {
        if (adding !is Adding.Ended || shown) return@LaunchedEffect
        val left = adding.imported
        val leftOut = left.noRoom?.let { it + left.notPlayable.size + left.failed.size }
        val came = when {
            left.songs.isNotEmpty() -> getPluralString(Res.plurals.add_added, left.songs.size, plainNumber(left.songs.size.toLong()))
            left.lyrics > 0 -> getPluralString(Res.plurals.add_lyrics, left.lyrics, plainNumber(left.lyrics.toLong()))
            left.alreadyThere.isNotEmpty() -> getPluralString(Res.plurals.add_there, left.alreadyThere.size, plainNumber(left.alreadyThere.size.toLong()))
            else -> getString(Res.string.add_none)
        }
        val text = when (leftOut) {
            null -> if (left.songs.isEmpty() && left.lyrics == 0) getString(Res.string.add_no_room_message) else getString(Res.string.add_no_more_room, came)
            0 -> came
            else -> getString(Res.string.add_left_out, came, plainNumber(leftOut.toLong()))
        }
        if (toasts.show(Toast(text, glyph(Glyph.LIBRARY_MUSIC), action = getString(Res.string.add_details)))) {
            details = true
        } else if (!shown && leftOut == 0) {
            // Something left out waits for the next time the sheet opens.
            seen()
        }
    }
    fun close(endRead: Boolean = read) {
        if (now is Adding.Ended) if (endRead) seen() else unread++
        details = false
        listing = false
        onDismiss()
    }
    SheetFlow(
        when {
            !open && !details -> null
            adding is Adding.Running -> AddStep.RUNNING
            adding is Adding.Ended -> AddStep.ENDED
            listing -> AddStep.MUSIC_APP
            else -> AddStep.CHOOSE
        },
        onDismiss = { close() },
    ) { step ->
        when (step) {
            AddStep.CHOOSE -> LyrifySheet(onDismiss = { close() }, spacing = 4.dp) {
                Text(stringResource(Res.string.add_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp).semantics { heading() })
                ActionRow(glyph(Glyph.FOLDER_OPEN), stringResource(Res.string.add_files), supporting = stringResource(Res.string.add_files_line), onClick = onFiles)
                ActionRow(glyph(Glyph.LIBRARY_MUSIC), stringResource(Res.string.add_app), supporting = stringResource(Res.string.add_app_line), chevron = true) { listing = true }
            }
            AddStep.MUSIC_APP -> MusicAppSheet(
                musicApp, restricted,
                onSongs = {
                    listing = false
                    onSongs(it)
                },
                onDismiss = { close() },
            )
            AddStep.RUNNING -> {
                // While the step fades out its import has ended: it stays as it was last.
                var last by remember { mutableStateOf(Adding.Running(0, 0)) }
                if (adding is Adding.Running) last = adding
                RunningSheet(last, onStop, { close() })
            }
            AddStep.ENDED -> (adding as? Adding.Ended)?.let { EndedSheet(it) { close(endRead = true) } }
        }
    }
}

/** The Music app's songs to pick from; one it won't give stays unticked and says why. */
@Composable
private fun MusicAppSheet(musicApp: suspend () -> List<MusicAppSong>?, restricted: () -> Boolean, onSongs: (List<MusicAppSong>) -> Unit, onDismiss: () -> Unit) {
    var asked by remember { mutableStateOf(false) }
    var songs by remember { mutableStateOf<List<MusicAppSong>?>(null) }
    LaunchedEffect(Unit) {
        songs = musicApp()
        asked = true
    }
    val title = stringResource(Res.string.add_app)
    val all = songs
    when {
        !asked -> LyrifySheet(onDismiss, room = false) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            SungBar(null, Modifier.fillMaxWidth())
        }
        all == null && restricted() -> HelpSheet(title, stringResource(Res.string.add_app_restricted), onDismiss = onDismiss)
        all == null -> HelpSheet(title, stringResource(Res.string.add_app_refused), action = stringResource(Res.string.add_open_settings), onAction = ::openSettings, onDismiss = onDismiss)
        all.isEmpty() -> HelpSheet(title, stringResource(Res.string.add_app_empty), onDismiss = onDismiss)
        else -> {
            var query by remember { mutableStateOf("") }
            var picked by remember { mutableStateOf(emptySet<ULong>()) }
            // Up to a few thousand songs: searched off the main thread, as the song picker's.
            val found by produceState(all, all, query) {
                val words = TrackNames.normalize(query)
                value = withContext(Dispatchers.Default) { all.filter { song -> listOf(song.title, song.artist).any { words in TrackNames.normalize(it.orEmpty()) } } }
            }
            val able = remember(found) { found.filter { it.audio != null }.map { it.id }.toSet() }
            val list = rememberLazyListState()
            LyrifySheet(
                onDismiss,
                footer = {
                    LyrifyButton(
                        if (picked.isEmpty()) stringResource(Res.string.lib_add) else pluralStringResource(Res.plurals.add_button, picked.size, plainNumber(picked.size.toLong())),
                        onClick = { onSongs(all.filter { it.id in picked }) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = picked.isNotEmpty(),
                    )
                },
                spacing = 8.dp,
                list = list,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() })
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .clip(CircleShape)
                            .toggleable(able.isNotEmpty() && picked.containsAll(able), enabled = able.isNotEmpty(), role = Role.Checkbox) { picked = if (it) picked + able else picked - able }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 8.dp),
                    ) {
                        Text(stringResource(Res.string.lib_all), style = MaterialTheme.typography.labelLarge)
                        LyrifyCheckbox(able.isNotEmpty() && picked.containsAll(able))
                    }
                }
                LyrifySearchField(query, { query = it }, stringResource(Res.string.add_search), Modifier.fillMaxWidth())
                LazyColumn(Modifier.weight(1f, fill = false), state = list, contentPadding = PaddingValues(bottom = toastRoom() - SHEET_END)) {
                    items(found, key = { it.id.toString() }) { song ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .toggleable(song.id in picked, enabled = song.audio != null, role = Role.Checkbox) { picked = if (it) picked + song.id else picked - song.id }
                                .heightIn(min = 52.dp)
                                .alpha(if (song.audio != null) 1f else DISABLED_ALPHA)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(song.title.orEmpty(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                (if (song.audio == null) stringResource(Res.string.add_unavailable) else song.artist)?.let {
                                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (song.audio == null) 2 else 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            LyrifyCheckbox(song.id in picked)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunningSheet(running: Adding.Running, onStop: () -> Unit, onDismiss: () -> Unit) {
    var stopping by remember { mutableStateOf(false) }
    LyrifySheet(
        onDismiss,
        footer = {
            LyrifyButton(
                stringResource(Res.string.add_stop),
                onClick = {
                    stopping = true
                    onStop()
                },
                modifier = Modifier.fillMaxWidth(),
                kind = ButtonKind.SECONDARY,
                enabled = !stopping,
            )
        },
        spacing = 12.dp,
        room = false,
    ) {
        Text(stringResource(Res.string.add_running), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        SungBar(if (running.of == 0) null else running.done.toFloat() / running.of, Modifier.fillMaxWidth())
        Text(
            if (running.of == 0) stringResource(Res.string.add_fetching) else stringResource(Res.string.index_row_state, plainNumber(running.done.toLong()), plainNumber(running.of.toLong())),
            style = MaterialTheme.typography.bodyLarge.tabular(),
        )
        Text(stringResource(Res.string.add_running_line), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What came in, then a line for each thing that did not and why. */
@Composable
private fun EndedSheet(ended: Adding.Ended, onDismiss: () -> Unit) {
    val (songs, there, notPlayable, failed, noRoom, lyrics) = ended.imported
    LyrifySheet(
        onDismiss,
        footer = { LyrifyButton(stringResource(Res.string.insights_close), onDismiss, Modifier.fillMaxWidth()) },
        spacing = 12.dp,
        room = false,
    ) {
        Text(
            if (songs.isEmpty()) stringResource(Res.string.add_none) else pluralStringResource(Res.plurals.add_added, songs.size, plainNumber(songs.size.toLong())),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        if (ended.stopped) Fact(glyph(Glyph.INFO), stringResource(Res.string.add_stopped))
        if (lyrics > 0) Fact(glyph(Glyph.LYRICS), pluralStringResource(Res.plurals.add_lyrics, lyrics, plainNumber(lyrics.toLong())))
        if (there.isNotEmpty()) Fact(glyph(Glyph.CHECK_CIRCLE), pluralStringResource(Res.plurals.add_there, there.size, plainNumber(there.size.toLong())))
        if (noRoom == null) Fact(glyph(Glyph.ERROR), stringResource(Res.string.add_no_room_rest)) else if (noRoom > 0) Fact(glyph(Glyph.ERROR), pluralStringResource(Res.plurals.add_no_room, noRoom, plainNumber(noRoom.toLong())))
        LeftOut(Res.plurals.add_not_playable, notPlayable)
        LeftOut(Res.plurals.add_failed, failed)
    }
}

@Composable
private fun LeftOut(why: PluralStringResource, names: List<String>) {
    if (names.isEmpty()) return
    val more = names.size - NAMES_SHOWN
    val lines = listOf(pluralStringResource(why, names.size)) + names.take(NAMES_SHOWN) + listOfNotNull(if (more > 0) stringResource(Res.string.add_more, plainNumber(more.toLong())) else null)
    Fact(glyph(Glyph.ERROR), lines.joinToString("\n"))
}

private const val NAMES_SHOWN = 5

/** Longer than a sheet takes to slide away. */
private const val READ_MS = 500L

/** KJB's notifications in the phone's settings; its own page there, which leads to them, when they can't be opened. */
internal fun openNoticeSettings() {
    UIApplication.sharedApplication.openURL(checkNotNull(NSURL.URLWithString(UIApplicationOpenNotificationSettingsURLString)), emptyMap<Any?, Any?>()) { opened -> if (!opened) openSettings() }
}

/** KJB's own page in the phone's settings, which has the Music app's switch and its notifications'. */
internal fun openSettings() {
    UIApplication.sharedApplication.openURL(checkNotNull(NSURL.URLWithString(UIApplicationOpenSettingsURLString)), emptyMap<Any?, Any?>(), null)
}

/**
 * UIDocumentPickerViewController over the key window's top screen, for songs, their .lrc files and whole folders, with no
 * permission asked. [onPicked] gets where they are, on the main thread; nothing on Cancel or a swipe down. It opens them in
 * place, as only so can a folder be picked, and KJB makes the one copy.
 */
@Composable
internal fun rememberDocumentPicker(onPicked: (List<NSURL>) -> Unit): () -> Unit {
    val picked by rememberUpdatedState(onPicked)
    // Remembered for as long as the picker may be open, as UIKit holds it weakly.
    val delegate = remember { DocumentPick { picked(it) } }
    return {
        topController(keyRoot())?.takeIf { it !is UIDocumentPickerViewController }?.let { top ->
            val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOfNotNull(UTTypeAudio, UTTypeFolder, UTType.typeWithFilenameExtension("lrc")))
            picker.allowsMultipleSelection = true
            picker.delegate = delegate
            top.presentViewController(picker, animated = true, completion = null)
        }
    }
}

private class DocumentPick(private val onPicked: (List<NSURL>) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        onPicked(didPickDocumentsAtURLs.filterIsInstance<NSURL>())
    }
}

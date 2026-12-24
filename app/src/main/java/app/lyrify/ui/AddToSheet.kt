package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.library.SongRef
import app.lyrify.player.campCopyId
import kotlinx.coroutines.launch

/**
 * Add to, the one door for one song or many. In a Camp this phone may add to, Add to the Camp first (ma1), all the songs
 * at once, or why it cannot take them (more than 10, several toward a host on 4.2: a tap says so, the songs stay
 * picked). Then queues: Play next and Add to end of the queue playing (without one, Play next and Add to queue), then
 * the other queues and New queue; then Favourites, then the user's playlists and New playlist. A place that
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
    val playNext = rememberPlayNextTo()
    val targets = remember(queues, ui.playlists.playlists, camp, copy, playingCopy, playNext) { addTargets(queues, ui.playlists.playlists, camp, copy, playingCopy, playNext) }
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
            val limit = campAddLimit(songs.size, view, huddle)?.let { campAddLimitWords(it, view.hostName.orEmpty()) }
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

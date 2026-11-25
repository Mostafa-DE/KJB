package app.lyrify.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.PlaylistsState
import app.lyrify.library.SongRef
import app.lyrify.library.displayTitle
import kotlinx.coroutines.launch

/**
 * The widget's Add to playlist (item 91): a small KJB sheet over the home screen for the song the widget showed. A tap on
 * a playlist puts the song in it, a tap on one that has it takes its last copy out, New playlist makes one holding it;
 * each says so with Undo. Done, or a tap outside, closes it: KJB itself stays closed. Its own task, never in recents,
 * as Save to KJB's sheet ([SaveToKjbActivity]).
 */
class WidgetAddActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val path = intent?.getStringExtra(EXTRA_PATH)
        if (path == null) {
            finish()
            return
        }
        val song = SongRef(path, intent.getLongExtra(EXTRA_ID, -1).takeIf { it >= 0 })
        setContent {
            LyrifyTheme {
                val a11y = LocalAccessibilityManager.current
                CompositionLocalProvider(LocalToasts provides remember { ToastState(a11y) }) {
                    WidgetAddSheet(song, onDismiss = ::finish)
                }
            }
        }
    }

    companion object {
        /** The song's path, and its MediaStore id when it has one (the widget's [SongRef]). */
        const val EXTRA_PATH: String = "app.lyrify.widget.path"
        const val EXTRA_ID: String = "app.lyrify.widget.id"
    }
}

/** The sheet: the song's name, then the user's playlists, each ticked when it has the song ([AddedTick]), then New playlist. */
@Composable
private fun WidgetAddSheet(song: SongRef, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val actions = rememberSongActions()
    val playlists by remember(context) { LibraryGraph.playlists(context).state }.collectAsStateWithLifecycle(PlaylistsState())
    val library by remember(context) { LibraryGraph.repository(context).state }.collectAsStateWithLifecycle()
    val settings by remember(context) { Lyrify.settings(context).settings }.collectAsStateWithLifecycle(null)
    var naming by rememberSaveable { mutableStateOf(false) }
    val found = (library as? LibraryState.Ready)?.library?.resolver?.find(song)
    val title = found?.let { found -> settings?.let { displayTitle(found, it.library) } ?: found.title } ?: song.path.substringAfterLast('/')
    LyrifySheet(
        onDismiss = onDismiss,
        spacing = 4.dp,
        padding = 12.dp,
        footer = { LyrifyButton(stringResource(R.string.lib_done), onDismiss, Modifier.fillMaxWidth().padding(horizontal = 8.dp)) },
    ) {
        Column(Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.widget_add), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        SectionTitle(stringResource(R.string.lib_your_playlists), Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
        playlists.playlists.forEach { playlist ->
            val at = playlist.songs.indexOfLast { it.path == song.path }
            NavRow(
                title = playlist.name,
                sub = pluralStringResource(R.plurals.lib_songs, playlist.songs.size, playlist.songs.size),
                lead = { PlaylistTile(playlist) },
                trailing = if (at >= 0) ({ AddedTick() }) else null,
            ) {
                scope.launch { toasts.say(resources, if (at >= 0) actions.removeFromPlaylist(playlist, at) else actions.addToPlaylist(playlist, listOf(song))) }
            }
        }
        NewRow(stringResource(R.string.lib_new_playlist)) { naming = true }
    }
    if (naming) {
        val start = nextName(stringResource(R.string.lib_new_playlist), playlists.playlists.map { it.name })
        NameDialog(stringResource(R.string.lib_new_playlist), start, R.drawable.ic_playlist_add, onDismiss = { naming = false }) { name ->
            naming = false
            scope.launch { toasts.say(resources, actions.newPlaylist(name, listOf(song))) }
        }
    }
}

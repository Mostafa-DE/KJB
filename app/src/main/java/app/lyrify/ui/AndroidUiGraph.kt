package app.lyrify.ui

import android.content.Context
import android.content.res.Resources
import app.lyrify.Lyrify
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import kotlinx.coroutines.flow.first

/** [UiGraph] on Android: each member forwards to the graphs its screen read before it moved, so what they own stays. */
class AndroidUiGraph(
    private val context: Context,
    private val resources: Resources,
    private val toasts: ToastState,
) : UiGraph {
    override val features: UiFeatures = UiFeatures(
        ai = true, downloads = true, tones = true, companion = true, startWhenConnected = true, widgets = true,
        lockLyrics = true, crossfade = true, tagEditing = true, coversTags = true, updates = true, trash = true, insights = true,
    )

    override suspend fun addFavourite(target: FavouriteTarget) {
        val playlists = LibraryGraph.playlists(context)
        val now = playlists.state.first()
        val library = (LibraryGraph.repository(context).state.value as? LibraryState.Ready)?.library
        toasts.say(resources, SongActions(Lyrify.playback(context), playlists).addFavourite(target, now, library))
    }
}

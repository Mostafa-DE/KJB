package app.lyrify.ui

import android.content.Context
import android.content.res.Resources
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import kotlinx.coroutines.flow.first

/** [UiGraph] on Android: the favourite a double tap stores, through the graphs the screen used before it moved. */
class AndroidUiGraph(
    private val context: Context,
    private val resources: Resources,
    private val toasts: ToastState,
    private val actions: SongActions,
) : UiGraph {
    override suspend fun addFavourite(target: FavouriteTarget) {
        val now = LibraryGraph.playlists(context).state.first()
        val library = (LibraryGraph.repository(context).state.value as? LibraryState.Ready)?.library
        toasts.say(resources, actions.addFavourite(target, now, library))
    }
}

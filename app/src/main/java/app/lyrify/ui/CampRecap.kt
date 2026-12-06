package app.lyrify.ui

import androidx.compose.runtime.Composable
import app.lyrify.huddle.CampRecap
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.stats.FriendName

internal fun recapSongsHere(recap: CampRecap, library: Library): Pair<List<Song>, Int> = emptyList<Song>() to 0 // STUB

@Composable
internal fun CampRecapScreen(
    recap: CampRecap,
    friends: List<FriendName>,
    library: Library?,
    favourites: Set<SongRef>,
    onClose: () -> Unit,
    onSave: (songs: List<Song>, missing: Int) -> Unit,
    onInsights: (() -> Unit)?,
) {
}

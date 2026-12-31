package app.lyrify.cast

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Casting in this process. */
object TvGraph {
    /** What casting stands on; null on a phone that can't cast, where the player is as it was without it. */
    var parts: (Context) -> TvParts? = { null }

    private val _tv = MutableStateFlow<Tv?>(null)

    /** The TV as the screens have it, while the player's service runs on a phone that can cast. */
    val tv: StateFlow<Tv?> = _tv.asStateFlow()

    internal fun put(tv: Tv?) {
        _tv.value = tv
    }
}

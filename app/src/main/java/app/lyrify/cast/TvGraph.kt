package app.lyrify.cast

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import app.lyrify.Lyrify
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Casting in this process. */
object TvGraph {
    /** What casting stands on; null on a phone that can't cast, where the player is as it was without it. */
    var parts: (Context) -> TvParts? = ::tvParts

    private val _tv = MutableStateFlow<Tv?>(null)

    /** The TV as the screens have it, while the player's service runs on a phone that can cast. */
    val tv: StateFlow<Tv?> = _tv.asStateFlow()

    internal fun put(tv: Tv?) {
        _tv.value = tv
    }
}

/** Google's Cast library, not started yet, and the songs from the phone's own server on its network; null without Google Play services. */
internal fun tvParts(context: Context): TvParts? = GoogleTv.of(context)?.let { tv ->
    val app = context.applicationContext
    val main = Handler(Looper.getMainLooper())
    val log = TvLog.of(app)::server
    TvParts(tv) { address, fetched ->
        flow {
            coroutineScope {
                val settings = Lyrify.settings(app).settings.stateIn(this)
                emitAll(
                    // Asked on the server's threads. A cover that came says nothing of the song.
                    songServer(app.getSystemService(ConnectivityManager::class.java), address, { if (it.kind != null && it.kind != "image") main.post(fetched) }, log)
                        .map { server -> server?.let { ServedSongs(app, it, { settings.value.library }, log = log) } },
                )
            }
        }
    }
}

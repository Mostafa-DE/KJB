package app.lyrify.cast

import android.app.Dialog
import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.lyrify.Lyrify
import app.lyrify.logFailures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Casting in this process. */
object TvGraph {
    /** What casting stands on; with null the player is as it was without it. */
    var parts: (Context) -> TvParts? = ::tvParts

    /** A VPN is on and no DLNA TV was found: the list of TVs says so. */
    internal val vpnHides = MutableStateFlow(false)

    private val _tv = MutableStateFlow<Tv?>(null)

    /** The TV as the screens have it, while the player's service runs. */
    val tv: StateFlow<Tv?> = _tv.asStateFlow()

    internal fun put(tv: Tv?) {
        _tv.value = tv
    }
}

/**
 * The TVs [port] reaches, and the one list of them. Making it searches for nothing and starts nothing of Google's; [dlna] is
 * made with the first DLNA TV picked. Main thread.
 */
internal class PhoneTvs(private val app: Context, private val side: DlnaSide, near: Flow<Boolean>, private val scope: CoroutineScope, dlna: () -> DlnaPort) {
    val port = BothTvs({ GoogleTv.of(app) }, dlna, near, scope)
    private var routes: DlnaRoutes? = null
    private var open: Dialog? = null

    /**
     * A tap on the cast sign, [dark] as KJB's theme is: the card of the DLNA TV picked, or KJB's own list, of DLNA TVs alone,
     * over [activity]. False where Google's side is there, for [GoogleTv.pick] to open the list with the DLNA TVs in it;
     * [alone] once that didn't start, which the list says.
     */
    fun open(activity: ComponentActivity, dark: Boolean, alone: Boolean = false): Boolean {
        if (open != null) return true
        val router = MediaRouter.getInstance(app)
        if (routes == null) routes = DlnaRoutes(app, side, port, { TvGraph.vpnHides.value = it }, scope).also(router::addProvider)
        val picked = port.card.value != null
        if (!picked && !alone && port.hasCast) return false
        // Google's library takes its time to give no answer, and the screen may be out of sight by then.
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return true
        val selector = MediaRouteSelector.Builder().addControlCategory(DLNA_CATEGORY).build()
        // Nothing of Google's is asked whether a route is a Cast TV: there are none.
        val shown = tvDialog(activity, dark, selector.takeUnless { picked }, notStarted = alone) { null }
        val gone = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) shown.dismiss() }
        shown.setOnDismissListener {
            open = null
            activity.lifecycle.removeObserver(gone)
        }
        open = shown
        activity.lifecycle.addObserver(gone)
        shown.show()
        return true
    }

    companion object {
        private var made: PhoneTvs? = null

        /** The one of this process, for the player's service and the screens alike. */
        fun of(context: Context): PhoneTvs = made ?: context.applicationContext.let { app ->
            val log = TvLog.of(app)::dlna
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures)
            val side = PhoneSide(app, log)
            PhoneTvs(app, side, side.near(), scope) { DlnaTv(side, scope, SystemClock::elapsedRealtime, log).let { DlnaPort(it, it.waitsForYes, it::connect) } }
        }.also { made = it }
    }
}

/** The TVs, none searched for yet, and the songs from the phone's own server on its network. */
internal fun tvParts(context: Context): TvParts {
    val app = context.applicationContext
    val main = Handler(Looper.getMainLooper())
    val log = TvLog.of(app)::server
    val port = PhoneTvs.of(app).port
    return TvParts(port, port.waitsForYes) { address, fetched ->
        // Asked for anew with each TV connected.
        val dlna = port.card.value != null
        flow {
            coroutineScope {
                val settings = Lyrify.settings(app).settings.stateIn(this)
                emitAll(
                    // Asked on the server's threads. A cover that came says nothing of the song.
                    songServer(app.getSystemService(ConnectivityManager::class.java), address, { if (it.kind != null && it.kind != "image") main.post(fetched) }, log)
                        .map { server -> server?.let { ServedSongs(app, it, { settings.value.library }, log = log, dlna = dlna) } },
                )
            }
        }
    }
}

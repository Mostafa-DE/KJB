package app.lyrify.cast

import android.content.Context
import android.content.IntentFilter
import android.os.Bundle
import androidx.mediarouter.media.MediaRouteDescriptor
import androidx.mediarouter.media.MediaRouteDiscoveryRequest
import androidx.mediarouter.media.MediaRouteProvider
import androidx.mediarouter.media.MediaRouteProviderDescriptor
import androidx.mediarouter.media.MediaRouter
import app.lyrify.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The kind of route a DLNA TV is, KJB's own: Google's library listens for its own kind alone. */
const val DLNA_CATEGORY = "app.lyrify.cast.DLNA"

/** Where a DLNA TV's route has its address. */
const val DLNA_ADDRESS = "address"

/** As many steps as the phone's own volume often has. */
private const val STEPS = 20

/** The most of them listed: a device that is new at each search must not hide the others. */
private const val FOUND_MAX = 64

/** Between two searches while the list is open. */
private const val AGAIN_MS = 2_000L

/**
 * The DLNA TVs as routes of AndroidX's MediaRouter, so they stand in the one list of TVs and have the same card as Google's.
 * They are searched for only while a list that wants them is open. The one picked is [tvs]' to connect, and stays a route
 * till it is left. [hidden] is told whether a search with a VPN on has found none, which stays true after the last one: the
 * list may be open still. Main thread.
 */
class DlnaRoutes(context: Context, private val side: DlnaSide, private val tvs: BothTvs, private val hidden: (Boolean) -> Unit, private val scope: CoroutineScope) : MediaRouteProvider(context) {
    private class Found(val id: String, val device: DlnaDevice)

    private var found = emptyList<Found>()
    private var picked: Found? = null
    private var made = 0
    private var searching: Job? = null

    init {
        scope.launch {
            tvs.card.collect { card ->
                if (card == null) free()
                show()
            }
        }
    }

    override fun onDiscoveryRequestChanged(request: MediaRouteDiscoveryRequest?) {
        val wanted = request?.selector?.hasControlCategory(DLNA_CATEGORY) == true
        // One that failed is no search any more.
        if (if (wanted) searching?.isActive == true else searching == null) return
        searching?.cancel()
        searching = null
        // Those of an earlier search may be gone.
        found = emptyList()
        show()
        if (!wanted) return
        hidden(false)
        searching = scope.launch { search() }
    }

    private suspend fun search() {
        while (true) {
            val net = withContext(Dispatchers.IO) { side.net() }
            if (net != null) {
                side.search(net).collect { devices ->
                    devices.forEach { device ->
                        val known = (listOfNotNull(picked) + found).firstOrNull { device.isAlso(it.device) }
                        found = (found.filterNot { it.id == known?.id } + Found(known?.id ?: "${++made}", device)).takeLast(FOUND_MAX)
                    }
                    show()
                }
                hidden(net.vpn && found.isEmpty())
            }
            delay(AGAIN_MS)
        }
    }

    private fun show() {
        val shown = found.filterNot { it.id == picked?.id } + listOfNotNull(picked)
        descriptor = MediaRouteProviderDescriptor.Builder().addRoutes(shown.map(::routeOf)).build()
    }

    private fun routeOf(tv: Found): MediaRouteDescriptor {
        val device = tv.device
        val card = tvs.card.value.takeIf { tv === picked }
        val volume = card?.volume
        return MediaRouteDescriptor.Builder(tv.id, device.name ?: device.model ?: device.maker ?: context.getString(R.string.cast_nameless))
            .addControlFilter(IntentFilter().apply { addCategory(DLNA_CATEGORY) })
            .setPlaybackType(MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE)
            .setConnectionState(
                when (card?.connected) {
                    null -> MediaRouter.RouteInfo.CONNECTION_STATE_DISCONNECTED
                    false -> MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTING
                    true -> MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTED
                },
            )
            .setVolumeHandling(if (volume == null) MediaRouter.RouteInfo.PLAYBACK_VOLUME_FIXED else MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE)
            .setVolumeMax(STEPS)
            .setVolume(((volume ?: 0f) * STEPS).roundToInt())
            .setExtras(Bundle().apply { putString(DLNA_ADDRESS, device.address.hostAddress) })
            .build()
    }

    /** The TV was left: still picked, a tap on it in the list would do nothing. */
    private fun free() {
        if (picked == null) return
        picked = null
        unselect()
    }

    private fun unselect() = MediaRouter.getInstance(context).run { if (picked == null && selectedRoute.supportsControlCategory(DLNA_CATEGORY)) unselect(MediaRouter.UNSELECT_REASON_STOPPED) }

    override fun onCreateRouteController(routeId: String): RouteController? {
        val tv = (found + listOfNotNull(picked)).firstOrNull { it.id == routeId } ?: return null
        return object : RouteController() {
            override fun onSelect() {
                picked = tv
                tvs.connect(tv.device)
                if (tvs.card.value != null) return
                // Refused at once: the router has it as the one selected only after this.
                picked = null
                scope.launch(Dispatchers.Main) { unselect() }
            }

            override fun onUnselect(reason: Int) {
                // Another DLNA TV picked is told before this one is left.
                if (picked !== tv) return
                picked = null
                tvs.leaveDlna()
            }

            override fun onSetVolume(volume: Int) {
                if (picked === tv) tvs.setVolume(volume.coerceIn(0, STEPS) / STEPS.toFloat())
            }

            override fun onUpdateVolume(delta: Int) {
                val volume = tvs.card.value?.volume ?: return
                onSetVolume((volume * STEPS).roundToInt() + delta)
            }
        }
    }
}

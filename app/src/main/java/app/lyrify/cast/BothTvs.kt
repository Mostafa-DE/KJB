package app.lyrify.cast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.net.Inet4Address

/**
 * The DLNA TVs' [port], whether the one connected may be asking on its screen for a yes, and [connect] to the one the person
 * picked. The end of the TV before is told before the new one's onConnecting, never after it.
 */
class DlnaPort(val port: TvPort, val waitsForYes: Flow<Boolean>, val connect: (DlnaDevice) -> Unit)

/** What the card says of the DLNA TV picked; [volume] is null where it is fixed or not known yet. */
data class DlnaCard(val connected: Boolean = false, val volume: Float? = null)

/**
 * Google Cast TVs and DLNA TVs as one [TvPort]: calls go to the kind whose TV was picked last, and only that one is heard.
 * [google] is asked for with each listener, null on a phone without Google Play services. [atHome] alone says whether a TV can
 * be picked, whatever Google's side has to say. The [dlna] side is made with the first DLNA TV picked. Main thread.
 */
class BothTvs(private val google: () -> TvPort?, dlna: () -> DlnaPort, private val atHome: Flow<Boolean>, private val scope: CoroutineScope) : TvPort {
    /** A kind of TV. Each counts its own calls from 1 on, and [before] makes one count of both. */
    private inner class Kind(val port: TvPort) : TvEvents {
        var before = 0L
        var own = 0L

        /** What its TV said last, or was asked for since. */
        var volume: Float? = null

        override fun onNear(near: Boolean) = Unit

        override fun onConnecting(name: String?) {
            turnTo(this)
            coming = false
            leaving = false
            on = true
            volume = null
            events?.onConnecting(name)
        }

        override fun onConnected(name: String?, address: Inet4Address?, back: Boolean) {
            // The same TV picked again in a break is back without an onConnecting.
            if (this === at) coming = false
            shown { it.copy(connected = true) }
            heard { onConnected(name, address, back) }
        }

        override fun onBroken() {
            shown { it.copy(connected = false) }
            heard { onBroken() }
        }

        override fun onEnded(asked: Boolean) {
            // Not at the end of the DLNA TV before, another one picked since.
            if (this === at && !coming) {
                on = false
                _card.value = null
            }
            heard { onEnded(asked) }
        }

        override fun onReport(report: TvReport) = heard { onReport(report.copy(answered = before + report.answered)) }

        override fun onFailed(uid: Long?, call: Long?, code: String?) = heard { onFailed(uid, call?.plus(before), code) }

        override fun onRefused(call: Long, unchanged: Boolean, code: String?) = heard { onRefused(before + call, unchanged, code) }

        override fun onVolume(volume: Float?) {
            this.volume = volume
            shown { it.copy(volume = volume) }
            heard { onVolume(volume) }
        }

        private fun heard(told: TvEvents.() -> Unit) {
            if (this === at) events?.told()
        }

        private fun shown(change: (DlnaCard) -> DlnaCard) {
            if (this === at && this !== cast) _card.value = _card.value?.let(change)
        }
    }

    private var events: TvEvents? = null
    private var cast: Kind? = null
    private val made = lazy { dlna() }
    private val dlna: Kind by lazy {
        // Nothing is asked for on a TV that was left.
        scope.launch { made.value.waitsForYes.combine(_card) { waits, card -> waits && card != null }.collect { _waitsForYes.value = it } }
        Kind(made.value.port).also { it.port.listen(it) }
    }

    /** The kind that calls go to. */
    private var at: Kind? = null

    /** A TV of it was picked, and that hasn't ended. */
    private var on = false

    /** A DLNA TV was picked, and hasn't said so itself yet. */
    private var coming = false

    /** The one picked was let go of, and its end hasn't come yet. */
    private var leaving = false
    private var calls = 0L
    private var home = false
    private var looking: Job? = null

    private val _card = MutableStateFlow<DlnaCard?>(null)

    /** The DLNA TV picked, for its card; null without one. */
    val card: StateFlow<DlnaCard?> = _card.asStateFlow()

    private val _waitsForYes = MutableStateFlow(false)

    /** The DLNA TV picked may be asking on its screen whether the phone may play there. */
    val waitsForYes: StateFlow<Boolean> = _waitsForYes.asStateFlow()

    /** Google's side is there, and a Cast TV picked would be heard. */
    val hasCast: Boolean get() = cast != null

    override fun listen(events: TvEvents?) {
        this.events = events
        if (events != null) {
            val port = google()
            if (port !== cast?.port) {
                if (at === cast) {
                    at = null
                    on = false
                }
                cast = port?.let(::Kind)
            }
            events.onNear(home)
            looking = looking ?: scope.launch {
                atHome.collect { near ->
                    if (near == home) return@collect
                    home = near
                    this@BothTvs.events?.onNear(near)
                }
            }
        }
        cast?.let { it.port.listen(it.takeIf { events != null }) }
        if (made.isInitialized()) dlna.port.listen(dlna.takeIf { events != null })
    }

    /** The person picked [device] in the list. */
    fun connect(device: DlnaDevice) {
        turnTo(dlna)
        on = true
        coming = true
        leaving = false
        _card.value = DlnaCard()
        made.value.connect(device)
    }

    /** Stop on the card of the DLNA TV; nothing for one left already. */
    fun leaveDlna() {
        if (_card.value != null) leave(stop = true)
    }

    /** The other kind's TV is let go of, and told as ended at once: what it says of that itself is no news any more. */
    private fun turnTo(kind: Kind) {
        val left = at
        if (left === kind) return
        kind.before = calls - kind.own
        at = kind
        if (!on) return
        on = false
        coming = false
        _card.value = null
        if (!leaving) left?.port?.leave(stop = true)
        leaving = false
        events?.onEnded(asked = true)
    }

    private fun call(send: TvPort.() -> Long): Long {
        val kind = at ?: (cast ?: dlna).also(::turnTo)
        kind.own = kind.port.send()
        calls = kind.before + kind.own
        return calls
    }

    override fun load(songs: List<TvSong>, positionMs: Long, play: Boolean): Long = call { load(songs, positionMs, play) }

    override fun append(songs: List<TvSong>): Long = call { append(songs) }

    override fun remove(uids: List<Long>): Long = call { remove(uids) }

    override fun seek(uid: Long, positionMs: Long): Long = call { seek(uid, positionMs) }

    override fun setPlaying(play: Boolean): Long = call { setPlaying(play) }

    override fun clear(): Long = call { clear() }

    override fun ask(): Long = call { ask() }

    override fun setVolume(volume: Float) {
        val kind = at ?: return
        // At 0 already, as a muted TV counts too: that one would lose the volume it had.
        if (volume == 0f && kind.volume == 0f) return
        kind.volume = volume
        // At once, so the next step goes on from it; a fixed one stays fixed.
        _card.value = _card.value?.run { if (this.volume == null) this else copy(volume = volume) }
        kind.port.setVolume(volume)
    }

    override fun leave(stop: Boolean) {
        // Its route is free at once, so the same TV can be picked again.
        _card.value = null
        coming = false
        leaving = true
        at?.port?.leave(stop)
    }
}

package app.lyrify.cast

import androidx.media3.common.MediaItem
import app.lyrify.player.EngineListener
import app.lyrify.player.PlaybackEngine
import app.lyrify.player.Projected
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.Inet4Address

/** How long the phone may take to find its address on the TV's network. */
private const val SERVE_MS: Long = 10_000

/** The phone stays awake this long from the TV's last news at most: longer than it waits for a lost one. */
const val AWAKE_MS: Long = 2 * LOST_MS

/** What casting stands on: the TV's [port], and the songs made ready for a TV at an address, null while the phone has none on its network. */
class TvParts(val port: TvPort, val songs: (tv: Inet4Address, fetched: () -> Unit) -> Flow<TvSongs?>)

/**
 * The service's casting: what the TV's connection says moves the music to the TV and back ([engine]) and is what the
 * screens see ([state]). [live] is whether a Camp is on, which never plays on a TV. The phone is kept [awake] while the TV
 * plays, as it reads the songs from it. Main thread.
 */
class TvCasting(
    private val parts: TvParts,
    phone: PlaybackEngine,
    itemOf: (Projected) -> MediaItem,
    phoneOnly: (Projected) -> Boolean,
    keep: () -> Unit,
    sync: () -> Unit,
    private val live: StateFlow<Boolean>,
    private val awake: (Boolean) -> Unit,
    private val scope: CoroutineScope,
    clock: () -> Long,
    private val log: (String) -> Unit,
) : Tv, TvEvents {
    private val tv = TvEngine(parts.port, itemOf, phoneOnly, scope, clock, log, ::fallBack)
    private val switch = SwitchEngine(phone, tv, keep, sync)
    private val _state = MutableStateFlow<TvState>(TvState.Phone())
    private val _volume = MutableStateFlow<Float?>(null)

    /** The TV's own volume, 0 to 1; null while none is connected or it hasn't said. */
    val volume: StateFlow<Float?> = _volume.asStateFlow()
    private var near = false
    private var address: Inet4Address? = null
    private var serving: Job? = null

    /** The wait for the phone's address, or for a broken connection. */
    private var waiting: Job? = null

    /** The player the music goes through. */
    val engine: PlaybackEngine get() = switch

    override val state: StateFlow<TvState> = _state.asStateFlow()

    init {
        parts.port.listen(this)
        switch.addListener(object : EngineListener {
            override fun onChanged() = awake(!_state.value.onPhone && engine.playWhenReady)
        })
        scope.launch {
            tv.stuck.collect { stuck -> _state.value.let { if (it is TvState.On) _state.value = it.copy(stuck = stuck) } }
        }
        scope.launch { live.collect { if (it) fallBack(TvLeft.CAMP) } }
    }

    override fun leave() = back(left = null, stop = true)

    /** The service ends: the TV stops with it. */
    fun stop() {
        if (_state.value !is TvState.Phone) parts.port.leave(stop = true)
        serving?.cancel()
        waiting?.cancel()
        awake(false)
    }

    override fun onNear(near: Boolean) {
        this.near = near
        _state.value.let { if (it is TvState.Phone) _state.value = it.copy(near = near) }
    }

    override fun onConnecting(name: String?) {
        if (_state.value is TvState.Phone) _state.value = TvState.Connecting(name)
    }

    override fun onConnected(name: String?, address: Inet4Address?, back: Boolean) {
        if (live.value) {
            _state.value = TvState.Connecting(name)
            return fallBack(TvLeft.CAMP)
        }
        if (address == null) {
            if (_state.value is TvState.Phone) _state.value = TvState.Connecting(name)
            return fallBack(TvLeft.NO_HOME_NETWORK)
        }
        val was = _state.value
        val same = address == this.address
        _state.value = when (was) {
            is TvState.On -> was.copy(name = name)
            is TvState.Lost -> TvState.On(name, tv.stuck.value)
            else -> TvState.Connecting(name)
        }
        if (was is TvState.Lost) waiting?.cancel()
        tv.back()
        if (!same || serving == null) serve(address)
    }

    override fun onBroken() {
        val on = _state.value as? TvState.On ?: return
        log("cast: the connection broke")
        tv.broken()
        _state.value = TvState.Lost(on.name)
        waitFor(LOST_MS, TvLeft.LOST)
    }

    override fun onEnded(asked: Boolean) {
        val left = if (_state.value is TvState.Connecting) TvLeft.NOT_CONNECTED else TvLeft.LOST
        back(left.takeUnless { asked }, stop = null)
    }

    override fun onReport(report: TvReport) = tv.report(report)

    override fun onFailed(uid: Long?, code: String?) = tv.failed(uid, code)

    override fun onRefused(call: Long, code: String?) = tv.refused(call, code)

    override fun onVolume(volume: Float) {
        _volume.value = volume
    }

    /** The volume keys while the TV has the music. */
    fun setVolume(volume: Float) {
        _volume.value = volume
        parts.port.setVolume(volume)
    }

    /** The songs handed out to the TV at [address]; the first time, the music goes over once they can be. */
    private fun serve(address: Inet4Address) {
        this.address = address
        serving?.cancel()
        waitFor(SERVE_MS, TvLeft.NO_HOME_NETWORK)
        serving = scope.launch {
            parts.songs(address, tv::fetched).collect { songs ->
                tv.serve(songs)
                if (songs == null) return@collect
                (_state.value as? TvState.Connecting)?.let { connecting ->
                    log("cast: to the TV")
                    // Before the music moves: a song that can't play there says so at once.
                    _state.value = TvState.On(connecting.name)
                    switch.toTv()
                }
                if (_state.value !is TvState.Lost) waiting?.cancel()
            }
        }
    }

    private fun waitFor(ms: Long, then: TvLeft) {
        waiting?.cancel()
        waiting = scope.launch {
            delay(ms)
            fallBack(then)
        }
    }

    private fun fallBack(why: TvLeft) = back(why, stop = why != TvLeft.TAKEN)

    /** The music back on the phone, paused; [stop] is whether the TV's music ends with the connection, null where that is gone already. */
    private fun back(left: TvLeft?, stop: Boolean?) {
        if (_state.value is TvState.Phone) return
        log("cast: back on the phone, ${left ?: "asked"}")
        switch.toPhone()
        // Before the port is asked: what it tells of the end is no news then.
        _state.value = TvState.Phone(near, left)
        _volume.value = null
        serving?.cancel()
        serving = null
        waiting?.cancel()
        tv.serve(null)
        stop?.let(parts.port::leave)
    }
}

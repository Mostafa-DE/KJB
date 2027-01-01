package app.lyrify.cast

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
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

/** Another TV picked within this time after one was left takes the music on as it played there. */
private const val FOLLOW_MS: Long = 10_000

/** The phone stays awake this long from the TV's last news at most: longer than it waits for a lost one. */
const val AWAKE_MS: Long = 2 * LOST_MS

/** What casting stands on: the TV's [port], whether that TV may be asking on its screen for a yes, and the songs made ready for a TV at an address, null while the phone has none on its network. */
class TvParts(val port: TvPort, val waitsForYes: StateFlow<Boolean> = MutableStateFlow(false), val songs: (tv: Inet4Address, fetched: () -> Unit) -> Flow<TvSongs?>)

/**
 * The service's casting: what the TV's connection says moves the music to the TV and back ([engine]) and is what the
 * screens see ([state]). [live] is whether a Camp is on, which never plays on a TV; [ahead] how many songs may play after the one playing. The phone is kept [awake] while the TV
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
    ahead: Flow<Int>,
    private val awake: (Boolean) -> Unit,
    private val scope: CoroutineScope,
    clock: () -> Long,
    private val log: TvLog,
) : Tv, TvEvents {
    override val waitsForYes: StateFlow<Boolean> get() = parts.waitsForYes
    private val tv = TvEngine(parts.port, itemOf, phoneOnly, scope, clock, log) { back(it) }
    private val switch = SwitchEngine(phone, tv, keep, sync)
    private val _state = MutableStateFlow<TvState>(TvState.Phone())
    private val _volume = MutableStateFlow<Float?>(null)

    /** The TV's own volume, 0 to 1; null while none is connected, it hasn't said, or its volume is fixed. */
    val volume: StateFlow<Float?> = _volume.asStateFlow()
    private var fixed: TvFixed? = null

    /** A volume key was pressed since the TV was picked. */
    private var pressed = false
    private var near = false
    private var address: Inet4Address? = null
    private var serving: Job? = null

    /** The music played on the TV just left, for another one picked at once. */
    private var follows = false

    /** The wait for the phone's address, for a broken connection, or for another TV. */
    private var waiting: Job? = null

    /** The player the music goes through. */
    val engine: PlaybackEngine get() = switch

    override val state: StateFlow<TvState> = _state.asStateFlow()

    /** As a song starts: the one before was stuck on the TV ([TvEngine.leftStuck]). */
    val leftStuck: Boolean get() = tv.leftStuck

    init {
        parts.port.listen(this)
        switch.addListener(object : EngineListener {
            override fun onChanged() {
                awake(!_state.value.onPhone && engine.playWhenReady && engine.playbackState != Player.STATE_IDLE)
                // Played on the phone since: what counts is how it stands there.
                if (_state.value.onPhone && engine.playWhenReady) follows = false
            }

            // The music that waited plays again. A Camp that took it off the TV plays here itself.
            override fun onPlayingChanged(playing: Boolean) = _state.value.let {
                if (playing && it is TvState.Phone && (it.left != TvLeft.CAMP || !live.value)) turnTo(it.copy(left = null))
            }
        })
        scope.launch {
            tv.stuck.collect { stuck -> _state.value.let { if (it is TvState.On) turnTo(it.copy(stuck = stuck)) } }
        }
        scope.launch { ahead.collect(tv::handAhead) }
        scope.launch { live.collect { if (it) back(TvLeft.CAMP) } }
    }

    override fun leave() = back(left = null)

    private fun turnTo(state: TvState) {
        _state.value = state
        log.state(state)
    }

    /** The service ends: the TV stops with it. */
    fun stop() {
        if (_state.value !is TvState.Phone) {
            parts.port.leave(stop = tv.ours)
            log.state(TvState.Phone())
        }
        parts.port.listen(null)
        serving?.cancel()
        waiting?.cancel()
        awake(false)
    }

    override fun onNear(near: Boolean) {
        this.near = near
        _state.value.let { if (it is TvState.Phone) turnTo(it.copy(near = near)) }
    }

    override fun onConnecting(name: String?) {
        if (_state.value is TvState.Phone) turnTo(TvState.Connecting(name))
    }

    override fun onConnected(name: String?, address: Inet4Address?, back: Boolean) {
        tv.connected(back)
        if (live.value) {
            turnTo(TvState.Connecting(name))
            return back(TvLeft.CAMP)
        }
        if (address == null) {
            if (_state.value is TvState.Phone) turnTo(TvState.Connecting(name))
            return back(TvLeft.NO_HOME_NETWORK)
        }
        val was = _state.value
        val same = address == this.address
        turnTo(
            when (was) {
                is TvState.On -> was.copy(name = name)
                is TvState.Lost -> TvState.On(name, tv.stuck.value, fixed)
                else -> TvState.Connecting(name)
            },
        )
        if (was is TvState.Lost) waiting?.cancel()
        if (!same || serving == null) serve(address)
    }

    override fun onBroken() {
        when (val was = _state.value) {
            is TvState.On -> {
                tv.broken()
                turnTo(TvState.Lost(was.name))
                waitFor(LOST_MS, TvLeft.LOST)
            }
            // The music hasn't gone over yet: it stays till the TV is there again.
            is TvState.Connecting -> {
                serving?.cancel()
                serving = null
                waitFor(LOST_MS, TvLeft.NOT_CONNECTED)
            }
            else -> Unit
        }
    }

    override fun onEnded(asked: Boolean) {
        val was = _state.value
        if (was is TvState.Phone) return
        val played = asked && was is TvState.On && engine.playWhenReady
        // Nothing is asked of a TV that isn't there.
        tv.broken()
        back((if (was is TvState.Connecting) TvLeft.NOT_CONNECTED else TvLeft.LOST).takeUnless { asked }, connected = false)
        if (!played) return
        follows = true
        waiting = scope.launch {
            delay(FOLLOW_MS)
            if (_state.value is TvState.Phone) follows = false
        }
    }

    override fun onReport(report: TvReport) = tv.report(report)

    override fun onFailed(uid: Long?, call: Long?, code: String?) = tv.failed(uid, call, code)

    override fun onRefused(call: Long, unchanged: Boolean, code: String?) = tv.refused(call, code)

    override fun onVolume(volume: Float?) {
        _volume.value = volume
        fixed = if (volume != null) null else if (pressed) TvFixed.FOUND else TvFixed.SAID
        _state.value.let { if (it is TvState.On) turnTo(it.copy(fixed = fixed)) }
    }

    /** The volume keys while the TV has the music. */
    fun setVolume(volume: Float) {
        _volume.value = volume
        pressed = true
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
                    // Before the music moves: a song that can't play there says so at once.
                    turnTo(TvState.On(connecting.name, fixed = fixed))
                    switch.toTv(play = follows)
                    follows = false
                }
                if (_state.value !is TvState.Lost) waiting?.cancel()
            }
        }
    }

    private fun waitFor(ms: Long, then: TvLeft) {
        waiting?.cancel()
        waiting = scope.launch {
            delay(ms)
            back(then)
        }
    }

    /** The music back on the phone, paused, and the TV let go of while [connected]: its music ends too where it is KJB's. */
    private fun back(left: TvLeft?, connected: Boolean = true) {
        if (_state.value is TvState.Phone) return
        switch.toPhone()
        // Before the port is asked: what it tells of the end is no news then.
        turnTo(TvState.Phone(near, left))
        _volume.value = null
        fixed = null
        pressed = false
        serving?.cancel()
        serving = null
        waiting?.cancel()
        tv.serve(null)
        follows = false
        if (connected) parts.port.leave(stop = tv.ours)
    }
}

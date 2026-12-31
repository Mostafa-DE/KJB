package app.lyrify.cast

import app.lyrify.player.Projected
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A TV behind the port, on virtual time: it takes each call [answerMs] after it was made and says how it stands, needs
 * [loadMs] for a load, plays each song [lengthOf] long and goes on to the next it has. It can't play the songs in
 * [refuses], keeps silent while [silent], and hears nothing while its connection is [cut]. [calls] notes what it was asked.
 */
class FakeTv(private val scope: CoroutineScope, private val clock: () -> Long, private val lengthOf: (Long) -> Long = { 200_000 }) : TvPort {
    val calls = mutableListOf<String>()
    var answerMs = 100L
    var loadMs = 300L
    var refuses = emptySet<Long>()
    var silent = false
    var cut = false

    /** Whether it asks the phone for a song it loads. */
    var asks = true
    var onFetch: () -> Unit = {}
    lateinit var events: TvEvents
        private set
    private var number = 0L
    var answered = 0L
        private set
    var has: List<TvSong> = emptyList()
        private set
    private var at = 0
    var doing = TvDoing.IDLE
        private set
    private var idle: TvIdle? = null
    private var base = 0L
    private var since = 0L
    private var going: Job? = null

    val uid: Long? get() = has.getOrNull(at)?.uid
    val aloud: Boolean get() = doing == TvDoing.PLAYING
    val positionMs: Long get() = if (aloud) base + clock() - since else base

    override fun listen(events: TvEvents) {
        this.events = events
    }

    override fun look(on: Boolean) {
        calls += "look $on"
    }

    override fun load(songs: List<TvSong>, positionMs: Long, play: Boolean): Long = call("load ${songs.map { it.uid }} $positionMs $play") {
        has = songs
        begin(0, positionMs, play)
    }

    override fun append(songs: List<TvSong>): Long = call("append ${songs.map { it.uid }}") { has = has + songs }

    override fun remove(uids: List<Long>): Long = call("remove $uids") {
        val now = uid
        has = has.filterNot { it.uid in uids }
        at = has.indexOfFirst { it.uid == now }
    }

    override fun seek(positionMs: Long): Long = call("seek $positionMs") { stand(doing, positionMs) }

    override fun setPlaying(play: Boolean): Long = call("play $play") { if (doing != TvDoing.IDLE) stand(if (play) TvDoing.PLAYING else TvDoing.PAUSED, positionMs) }

    override fun ask(): Long = call(null) {}

    override fun setVolume(volume: Float) {
        calls += "volume $volume"
    }

    override fun leave(stop: Boolean) {
        calls += "leave $stop"
        if (stop) stand(TvDoing.IDLE, 0)
    }

    /** Somebody at the TV: its remote, another phone. */
    fun remote(doing: TvDoing, positionMs: Long = this.positionMs, idle: TvIdle? = null) {
        this.idle = idle
        stand(doing, positionMs)
        say()
    }

    /** Tells how it stands, or [report] as it is. */
    fun say(report: TvReport = TvReport(answered, doing, uid, positionMs, uid?.let(lengthOf), idle)) {
        if (!silent && !cut) events.onReport(report)
    }

    private fun call(name: String?, change: () -> Unit): Long {
        name?.let { calls += it }
        val call = ++number
        scope.launch {
            delay(answerMs)
            if (cut || silent) return@launch
            change()
            answered = call
            say()
        }
        return call
    }

    private fun begin(at: Int, positionMs: Long, play: Boolean) {
        this.at = at
        stand(TvDoing.LOADING, positionMs)
        going = scope.launch {
            delay(loadMs)
            if (asks) onFetch()
            if (uid in refuses) {
                events.onFailed(uid, "refused")
                idle = TvIdle.FAILED
                stand(TvDoing.IDLE, 0)
            } else {
                stand(if (play) TvDoing.PLAYING else TvDoing.PAUSED, positionMs)
            }
            say()
        }
    }

    private fun stand(doing: TvDoing, positionMs: Long) {
        going?.cancel()
        base = positionMs
        since = clock()
        this.doing = doing
        if (doing != TvDoing.IDLE) idle = null
        if (doing == TvDoing.PLAYING) {
            going = scope.launch {
                delay(lengthOf(has[at].uid) - positionMs)
                if (at + 1 < has.size) {
                    begin(at + 1, 0, play = true)
                } else {
                    idle = TvIdle.FINISHED
                    stand(TvDoing.IDLE, 0)
                }
                say()
            }
        }
    }
}

/** Addresses for the songs: [live] ones not taken back yet, none for a song [missing] from the phone. */
class FakeTvSongs(private val readMs: Long = 50) : TvSongs {
    val live = mutableListOf<Long>()
    var missing = emptySet<Long>()
    private var made = 0

    override suspend fun ready(item: Projected): TvSong? {
        delay(readMs)
        if (item.uid in missing) return null
        live += item.uid
        return TvSong(item.uid, "http://phone/${++made}", "audio/mpeg", item.song.title, item.song.artist, item.song.album, null, item.song.durationMs)
    }

    override fun forget(song: TvSong) {
        live -= song.uid
    }
}

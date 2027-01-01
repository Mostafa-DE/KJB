package app.lyrify.cast

import app.lyrify.overnight.AiRunLog
import app.lyrify.player.Projected
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * A TV behind the port, on virtual time: it takes each call [answerMs] after it was made and says how it stands, needs
 * [loadMs] for a load, plays each song [lengthOf] long and goes on to the next it has. It can't play the songs in
 * [cantPlay]: there it stops, or with [goesOn] it plays the one after, and [names] says whether it tells which one failed.
 * It keeps silent while [silent], hears nothing while its connection is [cut], and refuses to be paused or moved while it
 * goes from a song to the next. [next] is what becomes of the next call. [calls] notes what it was asked.
 */
class FakeTv(private val scope: CoroutineScope, private val clock: () -> Long, private val lengthOf: (Long) -> Long = { 200_000 }) : TvPort {
    enum class Fate { DONE, REFUSED, ANSWER_LOST }

    val calls = mutableListOf<String>()
    var answerMs = 100L
    var loadMs = 300L
    var cantPlay = emptySet<Long>()
    var goesOn = false
    var names = true
    var silent = false
    var cut = false
    var next = Fate.DONE

    /** Whether it asks the phone for a song it loads. */
    var asks = true
    var onFetch: () -> Unit = {}
    var listener: TvEvents? = null
        private set
    val events: TvEvents get() = checkNotNull(listener)
    var number = 0L
        private set
    var answered = 0L
        private set
    var has: List<TvSong> = emptyList()
        private set

    /** The call that handed over each song, by its address. */
    private val handedBy = HashMap<String, Long>()
    private var at = 0
    var doing = TvDoing.IDLE
        private set
    private var idle: TvIdle? = null
    private var theirs = false
    private var trouble: TvTrouble? = null
    private var willPlay = false
    private var changing = false
    private var base = 0L
    private var since = 0L
    private var going: Job? = null
    private var ending: Job? = null

    val uid: Long? get() = has.getOrNull(at)?.uid
    val aloud: Boolean get() = doing == TvDoing.PLAYING && !theirs
    val positionMs: Long get() = if (aloud) base + clock() - since else base

    override fun listen(events: TvEvents?) {
        listener = events
    }

    override fun load(songs: List<TvSong>, positionMs: Long, play: Boolean): Long = call("load ${songs.map { it.uid }} $positionMs $play") { call ->
        songs.forEach { handedBy[it.url] = call }
        theirs = false
        has = songs
        begin(0, positionMs, play)
    }

    override fun append(songs: List<TvSong>): Long = call("append ${songs.map { it.uid }}", refuses = { idle == TvIdle.FINISHED }) { call ->
        songs.forEach { handedBy[it.url] = call }
        has = has + songs
    }

    override fun remove(uids: List<Long>): Long = call("remove $uids") {
        val now = uid
        has = has.filterNot { it.uid in uids && it.uid != now }
        at = has.indexOfFirst { it.uid == now }
    }

    /** Nothing for a song it isn't on as it is asked, nor for one it has left by the time it hears it. */
    override fun seek(uid: Long, positionMs: Long): Long {
        val on = this.uid
        return call("seek $uid $positionMs", refuses = { changing }) {
            if (uid == on && uid == this.uid) if (doing == TvDoing.LOADING) base = positionMs else stand(doing, positionMs)
        }
    }

    override fun setPlaying(play: Boolean): Long = call("play $play", refuses = { changing }) {
        when (doing) {
            TvDoing.IDLE -> Unit
            TvDoing.LOADING -> willPlay = play
            else -> stand(if (play) TvDoing.PLAYING else TvDoing.PAUSED, positionMs)
        }
    }

    override fun clear(): Long = call("clear") { if (!theirs) fresh() }

    override fun ask(): Long = call(null) {}

    override fun setVolume(volume: Float) {
        calls += "volume $volume"
    }

    override fun leave(stop: Boolean) {
        calls += "leave $stop"
        if (stop) fresh()
        ending = scope.launch {
            delay(answerMs)
            listener?.onEnded(asked = true)
        }
    }

    /** Another TV was picked: as [DlnaPort] promises, the end of the one let go of is told now if it hasn't come yet, and not later. */
    fun picked() {
        if (ending?.isActive != true) return
        ending?.cancel()
        listener?.onEnded(asked = true)
    }

    /** Somebody at the TV, by its remote. */
    fun remote(doing: TvDoing, positionMs: Long = this.positionMs, idle: TvIdle? = null) {
        this.idle = idle
        stand(doing, positionMs)
        say()
    }

    /** The song it is on stands there for [trouble], till it plays again. */
    fun stuck(trouble: TvTrouble) {
        stand(TvDoing.PAUSED, positionMs)
        this.trouble = trouble
        say()
    }

    /** Next on its remote; nothing after the last song it has. */
    fun remoteNext() {
        if (at + 1 >= has.size) return
        begin(at + 1, 0, play = true)
        changing = true
        say()
    }

    /** Somebody else's song playing there. */
    fun taken() {
        fresh()
        theirs = true
        doing = TvDoing.PLAYING
        say()
    }

    /** The song [uid], handed over already, turns out to be one it can't play. */
    fun fail(uid: Long) = events.onFailed(uid, handedBy.getValue(has.first { it.uid == uid }.url), "refused")

    /** With nothing on it, as another TV is. */
    fun fresh() {
        has = emptyList()
        theirs = false
        stand(TvDoing.IDLE, 0)
    }

    /** Tells how it stands, or [report] as it is. */
    fun say(report: TvReport = TvReport(answered, doing, uid, uid?.let { positionMs }, uid?.let(lengthOf), idle, willPlay, theirs, trouble)) {
        if (!silent && !cut) listener?.onReport(report)
    }

    private fun call(name: String?, refuses: () -> Boolean = { false }, change: (Long) -> Unit): Long {
        name?.let { calls += it }
        val call = ++number
        var fate = if (cut) Fate.REFUSED else next
        next = Fate.DONE
        scope.launch {
            delay(answerMs)
            // Of a call under way as the connection broke nothing is told.
            if (cut && fate == Fate.REFUSED) events.onRefused(call, unchanged = true, "no connection")
            if (cut || silent) return@launch
            if (refuses()) fate = Fate.REFUSED
            if (fate != Fate.REFUSED) change(call)
            if (fate != Fate.DONE) events.onRefused(call, unchanged = fate == Fate.REFUSED, "refused")
            answered = call
            say()
        }
        return call
    }

    private fun begin(at: Int, positionMs: Long, play: Boolean) {
        this.at = at
        stand(TvDoing.LOADING, positionMs)
        willPlay = play
        going = scope.launch {
            delay(loadMs)
            if (asks) onFetch()
            val song = has[at]
            if (song.uid in cantPlay) {
                if (goesOn && at + 1 < has.size) {
                    begin(at + 1, 0, play)
                    changing = true
                } else {
                    idle = TvIdle.FAILED
                    stand(TvDoing.IDLE, base)
                }
                listener?.onFailed(song.uid.takeIf { names }, handedBy.getValue(song.url).takeIf { names }, "refused")
            } else {
                stand(if (willPlay) TvDoing.PLAYING else TvDoing.PAUSED, base)
            }
            say()
        }
    }

    private fun stand(doing: TvDoing, positionMs: Long) {
        going?.cancel()
        changing = false
        trouble = null
        base = positionMs
        since = clock()
        this.doing = doing
        if (doing != TvDoing.IDLE) idle = null
        willPlay = doing == TvDoing.PLAYING
        if (doing == TvDoing.PLAYING) {
            going = scope.launch {
                val length = lengthOf(has[at].uid)
                delay(length - positionMs)
                if (at + 1 < has.size) {
                    begin(at + 1, 0, play = true)
                    changing = true
                } else {
                    idle = TvIdle.FINISHED
                    stand(TvDoing.IDLE, length)
                }
                say()
            }
        }
    }
}

/** A log of a file of its own, each line written at once. */
fun tvLog(clock: () -> Long): TvLog = TvLog(AiRunLog(File.createTempFile("cast", ".log").apply { deleteOnExit() }, clock), "KJB 1", CoroutineScope(Dispatchers.Unconfined), clock)

/** Addresses for the songs: [live] ones not taken back yet, none for a song [missing] from the phone. */
class FakeTvSongs(private val readMs: Long = 50) : TvSongs {
    val live = mutableListOf<Long>()
    var missing = emptySet<Long>()

    override suspend fun ready(item: Projected): TvSong? {
        delay(readMs)
        if (item.uid in missing) return null
        live += item.uid
        return TvSong(item.uid, "http://phone/${++made}", "audio/mpeg", item.song.title, item.song.artist, item.song.album, null, item.song.durationMs)
    }

    override fun forget(song: TvSong) {
        live -= song.uid
    }

    private companion object {
        /** No address twice, whichever server gave it. */
        var made = 0
    }
}

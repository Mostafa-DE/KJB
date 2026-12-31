package app.lyrify.cast

import java.net.Inet4Address

/**
 * A song as the TV gets it: the queue item's [uid], which comes back in every [TvReport]; the [SongServer]'s [url] of its
 * file and of its [cover], new for each hand-over and never logged; its MIME [type]; and what the TV shows.
 */
data class TvSong(
    val uid: Long,
    val url: String,
    val type: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val cover: String?,
    val durationMs: Long?,
)

/**
 * The TV under KJB's TV engine: one connection and the few songs handed to it, in the order they play. The person picks the
 * TV by the cast button, not here. It decides nothing: which song comes next, what an end means and how long to wait are the
 * engine's. Main thread, both ways, and no call blocks.
 *
 * - Each call to the TV's player ([load] to [ask]) returns its number, greater than every one before. A call never answers by
 *   itself: what it did is in the first [TvReport] whose [TvReport.answered] has reached its number, or in
 *   [TvEvents.onRefused]. With no TV connected it is refused, after it returned.
 * - The TV goes from a song to the next one handed by itself, and stands idle after the last. It never repeats or shuffles.
 * - The same uid is never handed twice at a time.
 */
interface TvPort {
    /** Its events from now on, to one listener; a TV near is told at once. A connection left over from an earlier run of KJB is let go of, never taken up. */
    fun listen(events: TvEvents)

    /** Looks for TVs near while [on] ([Tv.look]). What it needs is started at the first time, and never on a phone that lacks it: there no TV is ever near. */
    fun look(on: Boolean)

    /** [songs] in place of all it had: the first from [positionMs], playing or paused as [play] says. */
    fun load(songs: List<TvSong>, positionMs: Long, play: Boolean): Long

    /** [songs] after the last one it has; the song playing goes on undisturbed. */
    fun append(songs: List<TvSong>): Long

    /** The songs [uids] taken out; never the one playing. One it doesn't have any more is no fault. */
    fun remove(uids: List<Long>): Long

    /** To [positionMs] in the song playing. */
    fun seek(positionMs: Long): Long

    fun setPlaying(play: Boolean): Long

    /** Asks the TV how it stands: a fresh [TvReport], also when nothing changed. */
    fun ask(): Long

    /** The TV's own volume, 0 to 1. */
    fun setVolume(volume: Float)

    /** Ends the connection, or the attempt at one; [stop] also ends the TV's music, false where it is somebody else's by now. */
    fun leave(stop: Boolean)
}

/** What a [TvPort] tells. */
interface TvEvents {
    /** Whether a TV can be picked. */
    fun onNear(near: Boolean)

    /** The person picked the TV [name]. */
    fun onConnecting(name: String?)

    /**
     * The TV takes calls now: a new connection, the one that broke back again ([back]), or the same one with another [name]
     * or address. [address] is where the TV asks the phone from; null when it has no IPv4 address.
     */
    fun onConnected(name: String?, address: Inet4Address?, back: Boolean)

    /** The connection broke, and may come back by itself: [onConnected] or [onEnded] follows, how soon nobody promises. */
    fun onBroken()

    /** No connection any more, nor an attempt at one. [asked]: by [TvPort.leave] or the person's own "stop" in the cast button; else it failed or broke for good. */
    fun onEnded(asked: Boolean)

    /** Each time the TV says how it stands, and as the answer to a call. Not at even times: a TV that plays on may say nothing. */
    fun onReport(report: TvReport)

    /**
     * The TV couldn't load or play the song [uid] (null when it doesn't say which), with its own [code] for the log. It may
     * have gone on to the next song by itself, and one failure may be told more than once.
     */
    fun onFailed(uid: Long?, code: String?)

    /** The TV refused the call numbered [call], or couldn't be asked, with its [code] for the log: it stands as before. */
    fun onRefused(call: Long, code: String?)

    /** The TV's own volume, 0 to 1 (0 when muted): after connecting and whenever anybody changes it. */
    fun onVolume(volume: Float)
}

/**
 * How the TV stands as this is told. [answered] is the newest call it takes into account, with every one before: a report
 * older than a call says nothing of what that call asked for. [uid] is the song it is on; null when it has none, or something
 * KJB didn't hand it. [positionMs] is where it is now, not where it was when it last spoke. [durationMs] is the length it
 * found; null until known. [idle] says why it stands [TvDoing.IDLE], null when it doesn't say.
 */
data class TvReport(
    val answered: Long,
    val doing: TvDoing,
    val uid: Long?,
    val positionMs: Long,
    val durationMs: Long? = null,
    val idle: TvIdle? = null,
)

enum class TvDoing { LOADING, PLAYING, PAUSED, IDLE }

/** Why the TV plays nothing of KJB's, in its own words. */
enum class TvIdle {
    /** The last song handed to it played to its end. Not told of the songs before it, whose end is only the next one's start. */
    FINISHED,

    /** Somebody stopped it: the TV's remote, another phone. */
    STOPPED,

    /** It was given something else to play, not by KJB. */
    TAKEN,

    /** The song failed; [TvEvents.onFailed] is told too, before or after. */
    FAILED,
}

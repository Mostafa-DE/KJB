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
) {
    /** Never its addresses, never what the TV shows: a log or a test failure shows which song and its type only. */
    override fun toString(): String = "TvSong($uid, $type)"
}

/**
 * The TV under KJB's TV engine: one connection and the few songs handed to it, in the order they play. The person picks the
 * TV by the cast button, not here. It decides nothing: which song comes next, what an end means and how long to wait are the
 * engine's. Main thread, both ways, and no call blocks.
 *
 * - Each call to the TV's player ([load] to [ask]) returns its number, from 1 on, greater than every one before. It never
 *   answers from inside the call: what it did is in the first [TvReport] whose [TvReport.answered] has reached its number.
 * - One that went wrong is told by [TvEvents.onFailed] or [TvEvents.onRefused], never by both; the port then asks the TV,
 *   and the report that follows says how it stands. A TV gone silent gives none: how long to wait is the engine's.
 * - Of a call overtaken by a newer one of the same kind nothing is told, nor of one that a load or a clear came after before
 *   it had gone to the TV: the newer one's outcome counts.
 * - With no TV connected, or while the connection is broken, every call is refused, unchanged. Of the calls under way when
 *   it broke nothing is told: the first report after the return counts.
 * - The TV goes from a song to the next one handed by itself, or its port has it do so, and stands idle after the last. It
 *   never repeats or shuffles.
 * - The same uid is never handed twice at a time.
 */
interface TvPort {
    /**
     * Its events from now on, to one listener, none any more when null; whether a TV can be picked is told at once. Starts
     * nothing of Google's: that waits for the person's first tap on the cast button, and a connection left over from an
     * earlier run of KJB is let go of then, never taken up.
     */
    fun listen(events: TvEvents?)

    /** [songs], one at least, in place of all it had: the first from [positionMs], playing or paused as [play] says. */
    fun load(songs: List<TvSong>, positionMs: Long, play: Boolean): Long

    /** [songs] after the last one it has; the song playing goes on undisturbed. Refused, unchanged, by a TV that ran out already, or when the load before it failed. */
    fun append(songs: List<TvSong>): Long

    /** The songs [uids] taken out. One it has begun meanwhile stays, as the next report shows; one it doesn't have any more is no fault. Refused, not unchanged, when the TV doesn't say in time which songs it has. */
    fun remove(uids: List<Long>): Long

    /** To [positionMs] in the song [uid], as soon as it has begun where it still loads; nothing when the TV is on another one by then. Refused, not unchanged, when it doesn't begin in time. */
    fun seek(uid: Long, positionMs: Long): Long

    fun setPlaying(play: Boolean): Long

    /** Everything KJB handed it taken from the TV, so its remote can't start a song that is gone; the connection stays. */
    fun clear(): Long

    /** Asks the TV how it stands: a fresh [TvReport], also when nothing changed. */
    fun ask(): Long

    /** The TV's own volume, 0 to 1; above 0 a muted TV sounds again, but not one with DLNA, whose mute KJB neither reads nor sets. Nothing on a TV whose volume is fixed. */
    fun setVolume(volume: Float)

    /**
     * Ends the connection, or the attempt at one; [stop] also ends the TV's music, false where it is somebody else's by now.
     * [TvEvents.onEnded] never comes from inside this call, and not at all when there was neither.
     */
    fun leave(stop: Boolean)
}

/** What a [TvPort] tells. */
interface TvEvents {
    /** Whether a TV can be picked: Wi-Fi is on and the phone has what casting needs. Nothing is searched for to know it. */
    fun onNear(near: Boolean)

    /** The person picked the TV [name]. Picked while on another one, that one's [onEnded] (asked) comes first. */
    fun onConnecting(name: String?)

    /**
     * The TV takes calls now: a new connection, or the same one again ([back]), which broke before or has another [name] or
     * address. [address] is where the TV asks the phone from; null when it has no IPv4 address.
     */
    fun onConnected(name: String?, address: Inet4Address?, back: Boolean)

    /** The connection broke, or ended as the phone lost its Wi-Fi, and may come back by itself: [onConnected] or [onEnded] follows, how soon nobody promises. */
    fun onBroken()

    /** No connection any more, nor an attempt at one. [asked]: by [TvPort.leave], the person's own "stop" in the cast button or another TV picked there; else it failed or broke for good. One that another app took over, or whose player closed, is told as a report with [TvReport.theirs] first. */
    fun onEnded(asked: Boolean)

    /** Each time the TV says how it stands, and as the answer to a call. Not at even times: a TV that plays on may say nothing. */
    fun onReport(report: TvReport)

    /**
     * The TV couldn't load or play the song [uid] that the [load][TvPort.load] or [append][TvPort.append] numbered [call]
     * handed it, with its own [code] for the log. Both null for a later song when the TV doesn't say which. It may have gone
     * on to the next song by itself, which is reported after this; one failure may be told more than once, and one of an older load may come late.
     */
    fun onFailed(uid: Long?, call: Long?, code: String?)

    /**
     * The call numbered [call] went wrong, but for a song that failed, with its [code] for the log. [unchanged] where it
     * surely did nothing (no TV, not possible at that moment); false where nobody knows, as the answer may have been lost.
     */
    fun onRefused(call: Long, unchanged: Boolean, code: String?)

    /** The TV's own volume, 0 to 1 (0 when muted, but with DLNA as if it weren't): after connecting and whenever anybody changes it. Null on a TV whose volume is fixed; a number after that says that it follows after all. */
    fun onVolume(volume: Float?)
}

/**
 * How the TV stands as this is told.
 *
 * - [answered] is the newest call it takes into account, with every one before, the refused too; 0 before the first call. A
 *   report older than a call says nothing of what that call asked for.
 * - [uid] is the song it is on, of those this connection was handed, known by its address; kept when it is idle where known.
 *   Null when it has nothing of KJB's: something else ([theirs]), whatever it does and also right after connecting, or nothing.
 * - [willPlay] is whether it plays, or will once it has loaded.
 * - [positionMs] is where it is now, not where it was when it last spoke, and the last known place when idle; null when not
 *   known, never 0 for that. A TV may play, load at 0 and play again within a song's first second: one start.
 * - [durationMs] is the length it found; null until known. [idle] says why it stands [TvDoing.IDLE], null when it doesn't say.
 * - [trouble] is why the song stands [TvDoing.PAUSED] though nobody paused it. The TV keeps it, and the next report without
 *   one is of the song going on there. Null from a TV that says itself what became of a song.
 */
data class TvReport(
    val answered: Long,
    val doing: TvDoing,
    val uid: Long?,
    val positionMs: Long?,
    val durationMs: Long? = null,
    val idle: TvIdle? = null,
    val willPlay: Boolean = doing == TvDoing.PLAYING,
    val theirs: Boolean = false,
    val trouble: TvTrouble? = null,
)

enum class TvDoing {
    /** Loading a song, or waiting for more of it in its middle; [TvReport.willPlay] says whether it plays after. */
    LOADING,
    PLAYING,
    PAUSED,

    /** Nothing plays, and nothing goes on by itself. */
    IDLE,
}

/** Why the TV plays nothing any more, in its own words. */
enum class TvIdle {
    /** The last song handed to it played to its end. Not told of the songs before it, whose end is only the next one's start. */
    FINISHED,

    /** Somebody stopped it: the TV's remote, another phone. */
    STOPPED,

    /** The song failed; [TvEvents.onFailed] is told too, before or after. */
    FAILED,
}

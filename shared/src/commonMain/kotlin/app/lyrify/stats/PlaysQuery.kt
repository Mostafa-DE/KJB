@file:kotlin.jvm.JvmName("PlaysQueryShared")

package app.lyrify.stats

import app.lyrify.library.SongRef
import kotlinx.datetime.TimeZone

/** One song's plays: how many, the last one (wall-clock millis), and how long it was heard in all. */
data class SongPlays(val song: SongRef, val count: Int, val lastPlayedAt: Long?, val heardMs: Long)

/** A friend ([id]) by the [name] you see them by, [past] once they left. */
data class FriendName(val id: String, val name: String, val past: Boolean)

/**
 * On Repeat (KJB 4.2): its [songs], each played [ON_REPEAT_MIN_PLAYS] times or more in the [ON_REPEAT_DAYS] days before
 * today, the most played first, at most [ON_REPEAT_MAX]; and whether anything was [played] in those days. The same all
 * day: today's plays count from tomorrow.
 */
data class OnRepeat(val songs: List<SongPlays>, val played: Boolean) {
    /** On Repeat shows from [ON_REPEAT_FROM] songs; until then it counts up. */
    val ready: Boolean get() = songs.size >= ON_REPEAT_FROM
}

const val ON_REPEAT_DAYS: Long = 30
const val ON_REPEAT_MIN_PLAYS: Int = 3
const val ON_REPEAT_FROM: Int = 5
const val ON_REPEAT_MAX: Int = 25

/**
 * What the library asks of the play counter: the "Most played" and "Recently played" lists and Song info's plays line.
 * stats/ implements it over `plays.db` (PlayStats, in :app); [NoPlays] in tests and on the iPhone for now.
 */
interface PlaysQuery {
    /** "Most played": the songs played most since [since] (wall-clock millis; null: all time), the most first. */
    suspend fun mostPlayed(limit: Int = 50, since: Long? = null): List<SongPlays>

    /** "Recently played": the songs played last since [since] (null: all time), the latest first. */
    suspend fun recentlyPlayed(limit: Int = 50, since: Long? = null): List<SongPlays>

    /** [song]'s plays; null when it was never played. */
    suspend fun plays(song: SongRef): SongPlays?

    /**
     * Every song played, hidden ones too, by its path in the library now: what the lists sorted by plays go by. None
     * where a counter keeps no plays per song.
     */
    suspend fun everySong(): Map<String, SongPlays> = emptyMap()

    /** On Repeat as of [now], by the days of the phone's calendar ([zone]); none where a counter keeps no plays by date. */
    suspend fun onRepeat(now: Long, zone: TimeZone): OnRepeat = OnRepeat(emptyList(), played = false)
}

/** No song has been played: tests, and the iPhone's screens till its play counter is theirs. */
object NoPlays : PlaysQuery {
    override suspend fun mostPlayed(limit: Int, since: Long?): List<SongPlays> = emptyList()

    override suspend fun recentlyPlayed(limit: Int, since: Long?): List<SongPlays> = emptyList()

    override suspend fun plays(song: SongRef): SongPlays? = null
}

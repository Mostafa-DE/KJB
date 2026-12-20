@file:kotlin.jvm.JvmName("PlayerConnectionShared")

package app.lyrify.player

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef

/** Media3's C.TIME_UNSET: no length known yet; a test in :app pins the two equal. */
const val TIME_UNSET: Long = Long.MIN_VALUE + 1

/** What the session's player says, through the screens' MediaController: playing or not, where, and how long the song is. */
data class Transport(
    val connected: Boolean = false,
    val playing: Boolean = false,
    /** The song the player holds now, by its queue item's uid. */
    val uid: Long? = null,
    val positionMs: Long = 0,
    /** When [positionMs] was read, elapsed realtime. */
    val at: Long = 0,
    val speed: Float = 1f,
    val durationMs: Long = TIME_UNSET,
)

/**
 * KJB's own player as the screens show it: the queue playing and its current item, the library's song for it (null
 * while the library is read, or when the song is not on the phone), whether it plays, where it is, Repeat, and every
 * queue ([book]) for the queue pages.
 */
data class PlayerUi(
    val book: QueueBook,
    val queue: Queue,
    val item: QueueItem,
    val song: Song?,
    val playing: Boolean,
    /** The position at [at] (elapsed realtime); while [playing] it moves on at [speed]. */
    val positionMs: Long,
    val at: Long,
    val speed: Float,
    val durationMs: Long,
    val repeat: Repeat,
    val library: Library?,
    /** The tags of a file another app opened, while the library lacks it ([OpenedFiles]); [song] stays null: it is in no library. */
    val opened: Song? = null,
) {
    /** The tags the screens name the song by: the library's song, else an opened file's own ([opened]). */
    val named: Song? get() = song ?: opened

    /** Where the song is at [now] (elapsed realtime), within its length. */
    fun positionAt(now: Long): Long {
        val moved = if (playing) positionMs + ((now - at) * speed).toLong() else positionMs
        return moved.coerceIn(0, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }
}

/**
 * A list's tap made while this phone's Camp plays ([PlayerConnection.campPick]): [songs] from [start], made from [source].
 * [own] plays it just here when it is not a play of [songs] (a Shuffle, another queue, a mood, a friend's song); the Camp
 * then takes all [songs], in their order. [note] is said and [ahead] runs with the songs that went only once the sheet lets
 * it play or add, never on Cancel ([PlayerConnection.campPickAhead]). [tap] is this tap's own, so a tap equal to the one
 * waiting is still a new one.
 */
data class CampPicked(val songs: List<SongRef>, val start: Int, val source: QueueSource, val own: (() -> Unit)? = null, val note: String? = null, val ahead: (suspend (List<SongRef>) -> Unit)? = null, val tap: Any = Any())

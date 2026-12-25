package app.lyrify.huddle

import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.stats.HeardTime
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayEvents
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * The player's plays for Friends sharing ([Huddle.played]): a play is passed on once [SHARE_AFTER_MS] of it was heard
 * (half a shorter song), as the play counter hears it ([HeardTime]: the time played, not where the song stands, so a seek
 * or a play resumed at its place shares nothing yet), so skipping through songs shares nothing; each play once, and a lap
 * of Repeat one is a play of its own. A book's plays never come here (books/BookPlayFilter). One thread; never blocks.
 *
 * What the player does now goes to [now] ([Huddle.listening]) as it changes: a play or a resume, a pause, another song,
 * a seek, the end of the play friends see, and every [HEARTBEAT_MS] while it plays, from the place the player reports
 * every few seconds. An end tells friends it stopped: after a skip the next song's state follows in the same instant and
 * replaces it, after a switch to a book (whose plays never come here) or the queue's end it stands. A pause friends did
 * not see playing (a song KJB opened with, the queue's first waiting after it ended) tells nothing.
 */
class SharedPlays(private val share: (path: String, at: Long) -> Unit, private val now: (path: String, state: NowState, positionMs: Long, at: Long) -> Unit) : PlayEvents {
    private class Waiting(val path: String, val at: Long, val afterMs: Long, val heard: HeardTime)

    /** What friends were told last: of which play and song, the state, and when. */
    private class Told(val playId: Long, val path: String, val state: NowState, val at: Long)

    /** Plays begun and not shared yet, by play id. */
    private val waiting = LinkedHashMap<Long, Waiting>()

    private var told: Told? = null

    override fun onEvent(event: PlayEvent) {
        when (event) {
            is PlayEvent.Started -> {
                val afterMs = if (event.durationMs > 0) minOf(SHARE_AFTER_MS, event.durationMs / 2) else SHARE_AFTER_MS
                waiting[event.playId] = Waiting(event.song.path, event.at, afterMs, HeardTime(event.durationMs))
                while (waiting.size > MAX_WAITING) waiting.remove(waiting.keys.first())
            }
            is PlayEvent.Position -> {
                val state = if (event.playing) NowState.PLAYING else NowState.PAUSED
                val last = told
                // Another song, a play or a pause, or a minute playing since friends were told; paused, only while friends see you.
                if ((event.playing || (last != null && last.state != NowState.STOPPED)) &&
                    (last == null || last.playId != event.playId || last.state != state || (event.playing && event.at - last.at >= HEARTBEAT_MS))
                ) {
                    tell(event.playId, event.song.path, state, event.positionMs, event.at)
                }
                val play = waiting[event.playId] ?: return
                play.heard.position(event.positionMs, event.playing, event.at)
                if (play.heard.heardMs >= play.afterMs) {
                    waiting.remove(event.playId)
                    share(play.path, play.at)
                }
            }
            is PlayEvent.Seeked -> {
                waiting[event.playId]?.heard?.seeked(event.fromMs, event.toMs, event.at)
                told?.takeIf { it.playId == event.playId }?.let { tell(it.playId, it.path, it.state, event.toMs, event.at) }
            }
            is PlayEvent.Ended -> {
                waiting.remove(event.playId)
                val last = told
                if (last != null && last.playId == event.playId && last.state != NowState.STOPPED) {
                    // After a skip friends still see you: a pause shows on the next song. After the queue's end or a stop, nothing does.
                    if (event.how == PlayEnd.FINISHED || event.how == PlayEnd.STOPPED) {
                        tell(event.playId, event.song.path, NowState.STOPPED, event.positionMs, event.at)
                    } else {
                        now(event.song.path, NowState.STOPPED, event.positionMs, event.at)
                    }
                }
            }
        }
    }

    private fun tell(playId: Long, path: String, state: NowState, positionMs: Long, at: Long) {
        told = Told(playId, path, state, at)
        now(path, state, positionMs, at)
    }

    companion object {
        /** How long a play sounds before friends see it: past a skip, soon enough for "now playing". */
        const val SHARE_AFTER_MS: Long = 10_000

        /** While a song plays friends are told again this often, so a phone gone quiet stops showing as playing. */
        const val HEARTBEAT_MS: Long = 60_000

        /** Plays the player keeps open at once are two at most (a crossfade); a few more never pile up. */
        private const val MAX_WAITING = 8
    }
}

/**
 * The song at [path] as friends get it, and whether it is one of [favourites]: music only (no audiobook, podcast or book),
 * its tags as [library] reads them, once it is read (the player can start first). A path it doesn't have: the song
 * [arriving] there, else a Camp's this phone plays from a copy the host sent, as the Camp tells it ([inCamp],
 * [Camp.playingSong], cj1); both for a [Huddle.listening] only. Null for no song, and when no friend gets your plays
 * (nothing is read then).
 */
suspend fun Huddle.sharedSong(
    path: String,
    library: Flow<LibraryState>,
    favourites: Flow<List<SongRef>>,
    arriving: suspend () -> Song? = { null },
    inCamp: () -> CardSong? = { null },
): Pair<CardSong, Boolean>? {
    if (state.first().friends.none { it.sharePlays }) return null
    val songs = (library.first { it !is LibraryState.Loading } as? LibraryState.Ready)?.library ?: return null
    // What the library knows as a book's, in a book or hidden: such a play can start before the player had the library, and is
    // no song's, not a Camp's either. A path that only looks like a book's (isBookPart) is not one here.
    if (songs.bookOf(path) != null || songs.hiddenBook(path)) return null
    val song = songs.song(path) ?: arriving() ?: return inCamp()?.let { it to false }
    if (song.isAudiobook || song.isPodcast) return null
    return Messages.song(song) to favourites.first().any { it.path == path }
}

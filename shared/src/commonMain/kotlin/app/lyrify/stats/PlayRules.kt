package app.lyrify.stats

import app.lyrify.library.SongRef
import app.lyrify.settings.PlaybackSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlin.math.abs

/** "Count a play after": when a play counts. */
object PlayRules {
    /** Songs shorter than this never count, however much of them is heard. */
    const val MIN_SONG_MS: Long = 30_000

    /** The player's last position can fall a little short of the song's length: 100% is the end, give or take this. */
    const val END_SLACK_MS: Long = 1_000

    /**
     * Whether hearing [heardMs] of a song [durationMs] long counts as a play under "Count a play after" [sharePercent]
     * (one of [PlaybackSettings.PLAY_SHARES]). A song under [MIN_SONG_MS], or of unknown length, never counts.
     */
    fun counts(durationMs: Long, heardMs: Long, sharePercent: Int): Boolean {
        if (durationMs < MIN_SONG_MS) return false
        val share = sharePercent.coerceIn(PlaybackSettings.PLAY_SHARES.first(), PlaybackSettings.PLAY_SHARES.last())
        return heardMs >= minOf(durationMs * share / 100, durationMs - END_SLACK_MS)
    }
}

/** A part of a song heard: from [startMs] up to [endMs], in millis. */
data class HeardSpan(val startMs: Long, val endMs: Long)

/**
 * One play's time heard, worked out from the player's raw events ([PlayEvent]): the position moving on while playing is
 * heard; paused time and a seek's jump are not. [heardMs] is all the time played (listening time), [coveredMs] the part
 * of the song heard at least once (what "Count a play after" measures), so hearing a part again after seeking back adds
 * listening time but no share. A jump the player did not report (the position moving faster than [MAX_SPEED] times
 * the clock) counts only the time it took. [clockMs] is the real minutes (Insights, KJB 3.2): the clock's time while
 * the song played, so 2x counts half the song's length. A play the app kept before it stopped goes on from its
 * [heardMs], [spans] and [clockMs] (its [heardMs] when it kept none, as 3.1.1 did).
 */
class HeardTime(val durationMs: Long, heardMs: Long = 0, spans: List<HeardSpan> = emptyList(), clockMs: Long = heardMs) {
    var heardMs: Long = heardMs
        private set

    var clockMs: Long = clockMs
        private set

    /** The parts heard, in order and apart. */
    var spans: List<HeardSpan> = emptyList()
        private set

    /** Where the player last was; null until it said. */
    var positionMs: Long? = null
        private set

    var playing: Boolean = false
        private set

    private var at: Long = 0

    init {
        spans.forEach { cover(it.startMs, it.endMs) }
    }

    val coveredMs: Long get() = spans.sumOf { it.endMs - it.startMs }

    /** The player is at [positionMs], [playing] or not, at wall-clock [at]. */
    fun position(positionMs: Long, playing: Boolean, at: Long) {
        moveTo(positionMs, at)
        this.playing = playing
    }

    /** A seek from [fromMs] to [toMs]: heard up to [fromMs], then nothing in between. */
    fun seeked(fromMs: Long, toMs: Long, at: Long) {
        moveTo(fromMs, at)
        positionMs = toMs
    }

    /** The play stopped at [positionMs]; from [leftAtMs] on it fades out under the next song, heard though its time is still to come. */
    fun ended(positionMs: Long, at: Long, leftAtMs: Long = positionMs) {
        val fadesFrom = minOf(positionMs, maxOf(leftAtMs, this.positionMs ?: 0))
        moveTo(fadesFrom, at)
        if (playing) {
            heardMs += positionMs - fadesFrom
            cover(fadesFrom, positionMs)
        }
        playing = false
    }

    private fun moveTo(positionMs: Long, now: Long) {
        val from = this.positionMs
        if (playing && from != null && positionMs > from) {
            val moved = positionMs - from
            val took = (now - at).coerceAtLeast(0)
            val heard = if (moved <= took * MAX_SPEED + SLACK_MS) moved else minOf(moved, took)
            heardMs += heard
            // The clock's time, never more than the part moved takes at the slowest speed: a player that says it plays
            // while the song waits on its file is not heard meanwhile.
            clockMs += minOf(took, moved * SLOWEST_STRETCH)
            cover(from, from + heard)
        }
        this.positionMs = positionMs
        at = now
    }

    /** Adds the part from [start] to [end], within the song, to [spans], merged with the parts it touches. */
    private fun cover(start: Long, end: Long) {
        val length = durationMs.coerceAtLeast(0)
        var added = HeardSpan(start.coerceIn(0, length), end.coerceIn(0, length))
        if (added.endMs <= added.startMs) return
        // In order, so a part merged in can only reach the ones after it.
        val apart = spans.filter { span ->
            val touches = span.startMs <= added.endMs && added.startMs <= span.endMs
            if (touches) added = HeardSpan(minOf(span.startMs, added.startMs), maxOf(span.endMs, added.endMs))
            !touches
        }
        spans = (apart + added).sortedBy { it.startMs }
    }

    private companion object {
        /** Faster than the speed sheet goes (2x), so playing is never taken for a jump. */
        const val MAX_SPEED: Long = 4

        /** The clock's millis per millisecond of song at the speed sheet's slowest (0.5x). */
        const val SLOWEST_STRETCH: Long = 2

        /** Room for the player's position and the clock being read a moment apart. */
        const val SLACK_MS: Long = 2_000
    }
}

/**
 * A seek in a play: from [fromMs] to [toMs] in the song, [afterMs] after the play began (wall-clock): back (to before
 * where it was) or forward, and when. Kept since KJB 4.2, so Keep this mood can tell a chorus heard again from an intro
 * skipped.
 */
data class PlaySeek(val fromMs: Long, val toMs: Long, val afterMs: Long)

/** How a play ended ([how]), and where in the song it was left ([atMs]). */
data class PlayEnded(val how: PlayEnd, val atMs: Long)

/**
 * One play in the log: [song] started at [startedAt] (wall-clock millis), [heardMs] heard in all, and whether it
 * [counted]. Then what the log keeps of a play since it keeps more (none of it for a play from before): how it began
 * ([start]), how far the phone's clock was ahead of UTC then ([zoneOffsetMinutes]), and how it ended ([end]; none while it
 * goes on). [imported]: a play an import made (backup/ImportPlan.kt), a count from another app with nothing heard.
 * [clockMs]: its real minutes ([HeardTime.clockMs], KJB 3.2); none for a play from before, whose [heardMs] stands in.
 * Since KJB 4.2: its [seeks], at most [PlayCounter.MAX_SEEKS], and whether it was a [replay], the user playing the song
 * again on purpose (picked again or sent back by Previous right after a play of it, or sent back to its start from half
 * a minute in); none for a play from before.
 * [coveredMs]: how much of the song was heard at least once ([HeardTime.coveredMs]), a part heard again counted once; none
 * for a play from before, or of a song whose length the player did not know.
 */
data class LoggedPlay(
    val song: SongRef,
    val startedAt: Long,
    val heardMs: Long,
    val counted: Boolean,
    val start: PlayStart? = null,
    val zoneOffsetMinutes: Int? = null,
    val end: PlayEnded? = null,
    val imported: Boolean = false,
    val clockMs: Long? = null,
    val seeks: List<PlaySeek> = emptyList(),
    val replay: Boolean = false,
    val coveredMs: Long? = null,
) {
    /**
     * Heard under [PlayCounter.MIN_LOGGED_MS] and not counted: a skip, which the log keeps only since it keeps how plays
     * end. What read the log before leaves it out: the lists, the counts and totals, a backup's count.
     */
    val isShort: Boolean get() = !counted && heardMs < PlayCounter.MIN_LOGGED_MS
}

/**
 * The play counter: takes the player's raw events, keeps each play's [HeardTime], and writes the play to [store] once
 * its share ("Count a play after", [share]) is heard, so Recently played has it at once, then again when it ends.
 *
 * - Nothing is counted before the setting is read ([share] null): events wait. A change to the setting applies to the
 *   plays going on from their next event; a play counted stays counted.
 * - A play still going is kept, with where it stands, every [KEEP_EVERY_MS] while it plays and whenever it pauses, so
 *   a restart of the app loses little. After a restart, a play of the song a kept play was of, from within
 *   [RESUME_SLACK_MS] of where it stood, goes on as that play (one count, one row); any other play closes the kept ones
 *   as they stood.
 * - The same play started again (its id and song) is still one play. At most [MAX_OPEN] plays go on at once (a crossfade
 *   has two); one that never ended is closed, as it stands, when a newer one would be one too many.
 * - Each play keeps how it began ([PlayEvent.Started.start]) and the phone's time zone then ([zone]), and once closed how
 *   it ended and where the song was left ([PlayEvent.Ended]): a play closed without an end ends unknown where it stood,
 *   and a kept play a restart does not go on with ends as stopped where it was kept.
 * - A skip, a play that sounded but was heard under [MIN_LOGGED_MS] and never counted ([LoggedPlay.isShort]), is
 *   written once, as it closes, and never kept while it goes on; one that never sounded (a song loaded paused, then
 *   left) leaves nothing, nor does one this short left where a TV could not play it.
 * - Each play keeps its seeks ([PlaySeek], the first [MAX_SEEKS]) and whether it was a replay ([LoggedPlay.replay]):
 *   picked again or sent back by Previous within [REPLAY_GAP_MS] of the last play closed, of the same song, or sent
 *   back to its first [REPLAY_START_MS] from [REPLAY_FROM_MS] on. Each play closed and written is told on [closed].
 *
 * Events are handled in [scope], one at a time and in order, so the player never waits; [written] counts the writes
 * that landed, so pages showing plays can read them again. The log gets counts and exception names only.
 */
class PlayCounter(
    private val store: PlayLogStore,
    private val share: StateFlow<Int?>,
    scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) : PlayEvents {
    private class Live(val song: SongRef, var startedAt: Long, var heard: HeardTime, var resumable: StoredPlay?, val start: PlayStart?, val zoneOffsetMinutes: Int, val again: Boolean) {
        var counted: Boolean = false
        var keptAt: Long = startedAt

        /** When the latest event of this play came, wall-clock: when it closed, once it has. */
        var lastAt: Long = startedAt
        val seeks = ArrayList<PlaySeek>()

        /** Played again on purpose: started again right after a play of its song ([again]), or sent back to its start. */
        val replay: Boolean get() = again || seeks.any { it.toMs <= REPLAY_START_MS && it.fromMs >= REPLAY_FROM_MS }

        /** Whether sound came out at some point: a play that never did is no play, not even a skip. */
        var sounded: Boolean = false
        var end: PlayEnded? = null
    }

    private val events = Channel<PlayEvent>(Channel.UNLIMITED)
    private val live = LinkedHashMap<Long, Live>()
    private var kept: List<StoredPlay> = emptyList()

    /** The song of the last play closed, and when: a play of it picked again right after is a replay. */
    private var last: Pair<String, Long>? = null
    private val _written = MutableStateFlow(0)

    val written: StateFlow<Int> = _written.asStateFlow()

    private val _closed = MutableSharedFlow<LoggedPlay>(extraBufferCapacity = CLOSED_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Each play as it closes and is written (Keep this mood learns from them as they come). A listener that falls more
     * than [CLOSED_BUFFER] behind loses the oldest; Keep this mood only queues each one.
     */
    val closed: SharedFlow<LoggedPlay> = _closed.asSharedFlow()

    init {
        scope.launch {
            share.filterNotNull().first()
            kept = store.openPlays()
            for (event in events) handle(event)
        }
    }

    override fun onEvent(event: PlayEvent) {
        events.trySend(event)
    }

    private suspend fun handle(event: PlayEvent) {
        if (event is PlayEvent.Started) return start(event)
        val play = live[event.playId] ?: return
        play.resumable?.let { resume(play, it, positionOf(event)) }
        play.lastAt = event.at
        val wasPlaying = play.heard.playing
        when (event) {
            is PlayEvent.Position -> play.heard.position(event.positionMs, event.playing, event.at)
            is PlayEvent.Seeked -> {
                play.heard.seeked(event.fromMs, event.toMs, event.at)
                if (play.seeks.size < MAX_SEEKS) play.seeks += PlaySeek(event.fromMs, event.toMs, (event.at - play.startedAt).coerceAtLeast(0))
            }
            is PlayEvent.Ended -> {
                play.heard.ended(event.positionMs, event.at, event.leftAtMs)
                play.end = PlayEnded(event.how, event.leftAtMs)
                // Left where a TV couldn't play it: what was heard counts, not that it began.
                if (event.stuck) play.sounded = false
            }
        }
        if (play.heard.playing) play.sounded = true
        val countsNow = !play.counted && PlayRules.counts(play.heard.durationMs, play.heard.coveredMs, checkNotNull(share.value))
        if (countsNow) play.counted = true
        val paused = wasPlaying && !play.heard.playing
        when {
            event is PlayEvent.Ended -> {
                live.remove(event.playId)
                close(play)
            }
            countsNow || paused || event.at - play.keptAt >= KEEP_EVERY_MS -> keep(play, event.at)
        }
    }

    private suspend fun start(event: PlayEvent.Started) {
        val same = live[event.playId]
        if (same != null) {
            if (same.song.path == event.song.path) return
            live.remove(event.playId)
            close(same)
        }
        while (live.size >= MAX_OPEN) live.remove(live.keys.first())?.let { close(it) }
        val resumable = kept.firstOrNull { it.play.song.path == event.song.path }
        kept.filter { it !== resumable }.forEach { stop(it) }
        kept = emptyList()
        val by = event.start?.by
        val again = last?.let { (path, at) -> path == event.song.path && event.at - at <= REPLAY_GAP_MS } == true && (by == StartedBy.PICKED || by == StartedBy.BACK)
        live[event.playId] = Live(event.song, event.at, HeardTime(event.durationMs), resumable, event.start, zoneOffsetMinutes(zone(), event.at), again)
    }

    /** A play kept before the app stopped that no play goes on with: it stopped with the app, where it was kept. */
    private suspend fun stop(stored: StoredPlay) = write(stored.play.copy(end = PlayEnded(PlayEnd.STOPPED, stored.state.positionMs)), open = null)

    /** The first word from a play that may go on from [stored]: it does when it is where [stored] stood, else that one closes. */
    private suspend fun resume(play: Live, stored: StoredPlay, positionMs: Long) {
        play.resumable = null
        if (abs(positionMs - stored.state.positionMs) > RESUME_SLACK_MS) return stop(stored)
        // How it began and the time zone then stay as the store first kept them (PlaysSchema.PUT keeps the first).
        play.startedAt = stored.play.startedAt
        play.heard = HeardTime(play.heard.durationMs, stored.play.heardMs, stored.state.spans, stored.play.clockMs ?: stored.play.heardMs)
        play.counted = stored.play.counted
        play.keptAt = stored.play.startedAt
    }

    private fun positionOf(event: PlayEvent): Long = when (event) {
        is PlayEvent.Position -> event.positionMs
        is PlayEvent.Seeked -> event.fromMs
        is PlayEvent.Ended -> event.positionMs
        is PlayEvent.Started -> 0
    }

    /** Logged while it goes on: counted, or heard [MIN_LOGGED_MS] or more. A skip is written only as it closes. */
    private fun logged(play: Live): Boolean = play.counted || play.heard.heardMs >= MIN_LOGGED_MS

    private fun row(play: Live, end: PlayEnded? = null): LoggedPlay = LoggedPlay(
        play.song, play.startedAt, play.heard.heardMs, play.counted, play.start, play.zoneOffsetMinutes, end, clockMs = play.heard.clockMs, seeks = play.seeks.toList(),
        replay = play.replay, coveredMs = play.heard.coveredMs.takeIf { play.heard.durationMs > 0 },
    )

    private suspend fun keep(play: Live, at: Long) {
        if (!logged(play)) return
        play.keptAt = at
        write(row(play), OpenState(play.heard.durationMs, play.heard.positionMs ?: 0, play.heard.spans))
    }

    private suspend fun close(play: Live) {
        play.resumable?.let { stop(it) }
        last = play.song.path to play.lastAt
        if (!logged(play) && !play.sounded) return
        val row = row(play, play.end ?: PlayEnded(PlayEnd.UNKNOWN, play.heard.positionMs ?: 0))
        write(row, open = null)
        _closed.tryEmit(row)
    }

    private suspend fun write(play: LoggedPlay, open: OpenState?) {
        if (store.put(play, open)) _written.update { it + 1 } else log("plays: a play was not written")
    }

    companion object {
        /** A play keeps at most this many seeks, the first ones. */
        const val MAX_SEEKS: Int = 20

        /** A seek to here or before, from [REPLAY_FROM_MS] or later, sends the song back to its start: a replay. */
        private const val REPLAY_START_MS: Long = 3_000
        private const val REPLAY_FROM_MS: Long = 30_000

        /** The song picked again within this long of its last play is a replay. */
        private const val REPLAY_GAP_MS: Long = 30 * 60_000L

        /** A play heard less than this, and not counted, is a skip: written only as it closes ([LoggedPlay.isShort]). */
        const val MIN_LOGGED_MS: Long = 1_000

        const val MAX_OPEN: Int = 2

        private const val CLOSED_BUFFER: Int = 16

        /** How often a play going on is kept while it plays. */
        const val KEEP_EVERY_MS: Long = 15_000

        /**
         * How far from where a kept play stood a play of its song may start and still go on as it: the player keeps its
         * place every 10 s, the counter every [KEEP_EVERY_MS].
         */
        const val RESUME_SLACK_MS: Long = 30_000
    }
}

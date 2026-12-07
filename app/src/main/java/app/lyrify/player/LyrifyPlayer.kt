package app.lyrify.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import app.lyrify.books.inBook
import app.lyrify.huddle.CampAction
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * What the media session shows: the songs the player holds (by uid), the current one and its position, and the toggles;
 * [book] while a book's queue plays (book mode, books/BookPlayback.kt), [camp] while the live Camp's does
 * ([onLiveCamp]).
 */
data class SessionView(val uids: List<Long>, val index: Int, val positionMs: Long, val playing: Boolean, val shuffled: Boolean, val repeat: Repeat, val book: Boolean = false, val camp: Boolean = false)

/**
 * The session's view of KJB's player: the songs and place come from the player ([port]), Shuffle from the queue playing
 * (KJB shuffles the queue itself, never the player), Repeat from the app's setting as the player plays it
 * ([repeatPlayed]), the Camp live now being [liveCamp]. Nothing loaded never plays.
 */
fun sessionView(port: PlayerPort, playing: Boolean, book: QueueBook, repeat: Repeat, liveCamp: String? = null): SessionView =
    if (port.loaded.isEmpty()) {
        SessionView(emptyList(), -1, 0, playing = false, shuffled = false, repeat = repeat)
    } else {
        // A book never shuffles or repeats (books/BookPlayback.kt), nor does the live Camp's queue: the session says so
        // whatever the queue and Repeat hold.
        val inBook = inBook(book.current)
        val camp = onLiveCamp(book.current, liveCamp)
        SessionView(port.loaded, port.index, port.positionMs, playing, !inBook && !camp && book.current?.shuffled == true, repeatPlayed(book.current, repeat, liveCamp), book = inBook, camp = camp)
    }

/**
 * How long the session says the song [item] is: as long as the library says, whichever song plays, so a song change keeps
 * the session's timeline as it was. Media3 sends each new timeline whole to the phone's media session, and from there to
 * System UI, Bluetooth and the car: a queue of 7,000 songs once or twice per Next. Only the song [playing] that the
 * library has no length for is as long as it decoded ([decodedMs]; C.TIME_UNSET until known).
 */
fun sessionLengthMs(item: MediaItem, playing: Boolean, decodedMs: Long): Long = item.mediaMetadata.durationMs ?: if (playing) decodedMs else C.TIME_UNSET

/**
 * A controller's move (Auto's or Bluetooth's queue view): the songs the player holds ([loaded]) from [fromIndex] until
 * [toIndex] move so the first of them is at [newIndex], as `Player.moveMediaItems` does. In the queue playing each one
 * moves in turn to where the song at its new place is, so songs not on the phone stay near where they were. The song
 * playing stays current.
 */
fun controllerMove(book: QueueBook, loaded: List<Long>, fromIndex: Int, toIndex: Int, newIndex: Int): QueueBook {
    val queueId = book.currentId ?: return book
    val count = toIndex - fromIndex
    if (fromIndex < 0 || count <= 0 || toIndex > loaded.size || newIndex !in 0..loaded.size - count || newIndex == fromIndex) return book
    val order = loaded.toMutableList()
    var moved = book
    repeat(count) { k ->
        val from = if (newIndex < fromIndex) fromIndex + k else fromIndex
        val to = if (newIndex < fromIndex) newIndex + k else newIndex + count - 1
        val uid = order[from]
        val target = order[to]
        order.add(to, order.removeAt(from))
        val items = moved.queue(queueId)?.items ?: return moved
        moved = moved.move(queueId, items.indexOfFirst { it.uid == uid }, items.indexOfFirst { it.uid == target })
    }
    return moved
}

/**
 * What the session tells its controllers when the engine says a song started: a song that started by itself (the next
 * one, or Repeat one's lap) is an automatic transition, so a controller's place (the screens, the notification, the car)
 * goes to where the song is now; null for a move by the user, which its seek tells already.
 */
fun startedDiscontinuity(lap: Boolean, natural: Boolean): Int? = if (natural || lap) Player.DISCONTINUITY_REASON_AUTO_TRANSITION else null

/**
 * Where a seek goes, and whether the facade tells controllers of it itself ([tell]): Media3 tells of the seeks it planned
 * (an index it found), not of one that came without an index, the same song again included (Next in a queue of one).
 */
data class SessionSeek(val index: Int, val tell: Boolean)

/**
 * The seek for [mediaItemIndex] and [seekCommand], the song playing being [current]. Next with no song after it (the
 * last song with Repeat off, or with Repeat one, which Media3 reads as off for Next) comes without an index
 * ([C.INDEX_UNSET]) and goes to the first song of the queue, playing on if it played; any other seek without an index
 * stays in the song playing. A queue playing to its end by itself still stops there (PlaybackService's onEnded).
 */
fun sessionSeek(mediaItemIndex: Int, seekCommand: Int, current: Int): SessionSeek {
    val index = when {
        mediaItemIndex != C.INDEX_UNSET -> mediaItemIndex
        seekCommand == Player.COMMAND_SEEK_TO_NEXT || seekCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> 0
        else -> current
    }
    return SessionSeek(index, tell = mediaItemIndex == C.INDEX_UNSET)
}

/**
 * The player commands the session offers for [view] (Player.COMMAND_*): the seeks once a song is loaded, Next on the
 * last song too ([sessionSeek]), so the app, the notification, a headset, the widget and the car all go round to the first.
 * In a book, 30 s back and forward take the place of Previous and Next, and a book never shuffles or repeats; nor does
 * the live Camp's queue, whose Previous and Next are the Camp's.
 */
fun sessionCommands(view: SessionView): List<Int> {
    val offered = ALWAYS_OFFERED + if (view.uids.isNotEmpty()) SEEKS_OFFERED else emptyList()
    return when {
        view.book -> offered - NOT_IN_A_BOOK
        view.camp -> offered - NOT_ON_A_LIVE_CAMP
        else -> offered
    }
}

/** What a book's session leaves out ([sessionCommands]). */
private val NOT_IN_A_BOOK: Set<Int> = setOf(
    Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    Player.COMMAND_SET_SHUFFLE_MODE,
    Player.COMMAND_SET_REPEAT_MODE,
)

/** What the live Camp's queue's session leaves out ([sessionCommands]). */
private val NOT_ON_A_LIVE_CAMP: Set<Int> = setOf(Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE)

private val ALWAYS_OFFERED: List<Int> = listOf(
    Player.COMMAND_PLAY_PAUSE,
    Player.COMMAND_PREPARE,
    Player.COMMAND_STOP,
    Player.COMMAND_SET_SHUFFLE_MODE,
    Player.COMMAND_SET_REPEAT_MODE,
    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
    Player.COMMAND_GET_TIMELINE,
    Player.COMMAND_GET_METADATA,
    Player.COMMAND_GET_AUDIO_ATTRIBUTES,
    Player.COMMAND_SET_MEDIA_ITEM,
    Player.COMMAND_CHANGE_MEDIA_ITEMS,
    Player.COMMAND_RELEASE,
)

private val SEEKS_OFFERED: List<Int> = listOf(
    Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
    Player.COMMAND_SEEK_BACK,
    Player.COMMAND_SEEK_FORWARD,
    Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_NEXT,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
)

/**
 * The user's move a controller's seek ([seekCommand]) to another song is: Next, Previous, or a song picked (the car's
 * queue); null for a seek inside the song.
 */
fun moveOf(seekCommand: Int): Move? = when (seekCommand) {
    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> Move.NEXT
    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> Move.BACK
    Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_TO_DEFAULT_POSITION -> Move.PICK
    else -> null
}

/** The jumps of the seek buttons ("Skip amounts"), for the session's seek back and forward. */
data class SkipAmounts(val backMs: Long, val forwardMs: Long)

/**
 * The player the media session sees: a facade KJB owns over a [PlaybackEngine], so the notification, the lock screen,
 * Bluetooth, the widget and Auto all read one player that never changes identity, whichever engine plays (A2 adds a
 * crossfade engine behind it). Transport goes to the engine; Shuffle and Repeat, and the queue edits a controller asks
 * for, go to the queue model ([core]), which the bridge applies to the engine ([sync] applies it at once). Audio focus
 * is the engine's own (ExoPlayer's) in P1; a two-player engine owns one focus for both. Main thread.
 */
@OptIn(UnstableApi::class)
class LyrifyPlayer(
    looper: Looper,
    private val engine: PlaybackEngine,
    private val core: PlayerCore,
    private val skips: () -> SkipAmounts,
    private val sync: () -> Unit,
    /** Before a controller moves the player (Next, Previous, a seek): the play counter hears where it was. */
    private val beforeSeek: () -> Unit = {},
    /** A controller's move as its Camp's tap ([campIntents], 5.3): true when the Camp took it, the engine left as it is. */
    private val campTap: (CampAction, Long?) -> Boolean = { _, _ -> false },
    /**
     * A controller's queue edit as its Camp's ([campIntents], 5.3; u3 fix 2): a remove of the songs [ahead] of the one playing
     * (0 for it, 1 its next: the host's copy holds no more to come), a move with none. True when the Camp took it, the
     * queue left as it is.
     */
    private val campEdit: (ahead: List<Int>) -> Boolean = { false },
    /** The Camp live now ([CampPart.liveCamp]), whose queue the session offers no Shuffle or Repeat on. */
    private val liveCamp: () -> String? = { null },
    /** The host's own move waiting for its start in a live Camp ([CampPart.waiting]). */
    private val campWaiting: () -> HostMove? = { null },
) : SimpleBasePlayer(looper) {
    /**
     * A jump the engine made that the session's own state cannot see, told to the controllers with the next state: the
     * state's position is read live from the engine, so a song starting again (Repeat one, Next in a queue of one), a
     * jump inside the song the engine makes itself (Repeat a part, a kept place) or a wrap to the first song looks to
     * the session like no move at all.
     */
    private var discontinuity: Int? = null

    /**
     * A controller's seek is going on: Media3 tells of it itself, and reads the state as the seek returns ([handleSeek]).
     * Whatever changes meanwhile (the queue following the song starting, Crossfade's second player) waits for that read:
     * the session reads the state once in a Next's own turn.
     */
    private var seeking = false

    /** The timeline last handed to the session ([getState]), handed again while the songs and lengths it was made of stay. */
    private var kept: KeptTimeline? = null

    init {
        engine.addListener(object : EngineListener {
            override fun onChanged() = changed()

            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                discontinuity = startedDiscontinuity(lap, natural) ?: return
                invalidateState()
            }

            override fun onSeeked(fromMs: Long, toMs: Long) {
                if (seeking) return
                discontinuity = Player.DISCONTINUITY_REASON_SEEK
                invalidateState()
            }
        })
    }

    /**
     * The song the session shows and moves on from, and its place: while a live Camp's host waits for its own move's start
     * (ss1), the move's, so a second Next goes on from the song to come and the notification shows it (fx3 item 2); else the
     * engine's.
     */
    private val shownIndex: Int get() = campWaiting()?.let { move -> engine.loaded.indexOf(move.uid).takeIf { it >= 0 } } ?: engine.index
    private val shownMs: Long get() = campWaiting()?.takeIf { move -> move.uid == engine.loaded.getOrNull(shownIndex) }?.positionMs ?: engine.positionMs

    /** The queue model, the settings or the engine changed: the session reads the state again, once a seek going on returns. */
    fun changed() {
        if (!seeking) invalidateState()
    }

    override fun getState(): State {
        val view = sessionView(engine, engine.isPlaying, core.book.value, core.repeat.value, liveCamp())
        val items = engine.items
        val skips = skips()
        val state = State.Builder()
            .setAvailableCommands(commands(view))
            .setPlayWhenReady(engine.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackSuppressionReason(engine.suppression)
            .setPlayerError(engine.error)
            .setRepeatMode(repeatMode(view.repeat))
            .setShuffleModeEnabled(view.shuffled)
            .setIsLoading(engine.isLoading)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build())
            .setAudioSessionId(engine.audioSessionId)
            .setPlaybackParameters(engine.playbackParameters)
            .setSeekBackIncrementMs(skips.backMs)
            .setSeekForwardIncrementMs(skips.forwardMs)
            .setMaxSeekToPreviousPositionMs(MAX_SEEK_TO_PREVIOUS_MS)
        if (items.isEmpty() || view.index < 0) return state.setPlaybackState(Player.STATE_IDLE).build()
        discontinuity?.let { reason -> state.setPositionDiscontinuity(reason, engine.positionMs) }
        discontinuity = null
        // The engine's songs as they were (the same list: GaplessEngine keeps it until they change) and the same lengths
        // are the timeline as it was, handed again: nothing to build, and Media3's compare ends at once. Only a song the
        // library has no length for, playing, takes the decoded one ([sessionLengthMs]).
        val decoded = engine.durationMs
        val decodedAt = view.index.takeIf { items[it].mediaMetadata.durationMs == null }?.let { it to decoded }
        val timeline = kept?.takeIf { it.items === items && it.decodedAt == decodedAt }?.timeline
        if (timeline != null) {
            state.setPlaylist(timeline, Tracks.EMPTY, null)
        } else {
            state.setPlaylist(
                items.mapIndexed { i, item ->
                    val length = sessionLengthMs(item, i == view.index, decoded)
                    MediaItemData.Builder(item.mediaId)
                        .setMediaItem(item)
                        .setDurationUs(if (length == C.TIME_UNSET) C.TIME_UNSET else length * 1_000)
                        .setIsSeekable(true)
                        .build()
                },
            )
        }
        return state
            .setPlaybackState(engine.playbackState)
            .setCurrentMediaItemIndex(shownIndex)
            .setContentPositionMs { shownMs }
            .setContentBufferedPositionMs { engine.bufferedMs }
            .build()
            .also { built -> kept = KeptTimeline(items, decodedAt, built.timeline) }
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        engine.setPlayWhenReady(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        engine.prepare()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        engine.stop()
        return Futures.immediateVoidFuture()
    }

    /** The service releases the engine with the session. */
    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val current = shownIndex
        // The Camp's tap, from its Timeline's cursor, not this player's queue: a song picked after the one playing is its
        // Next, before it its Previous, the one playing a seek in it (5.3).
        val move = moveOf(seekCommand)
        val action = when {
            move == Move.NEXT || move == Move.PICK && mediaItemIndex > current -> CampAction.NEXT
            move == Move.BACK || move == Move.PICK && mediaItemIndex in 0 until current -> CampAction.PREVIOUS
            else -> CampAction.SEEK
        }
        if (campTap(action, if (action == CampAction.SEEK) positionMs.takeIf { it != C.TIME_UNSET } ?: 0 else null)) return Futures.immediateVoidFuture()
        val seek = sessionSeek(mediaItemIndex, seekCommand, current)
        // Next from the last song (to the first, or the same song again in a queue of one): a jump Media3 did not plan.
        if (seek.tell) discontinuity = Player.DISCONTINUITY_REASON_SEEK
        beforeSeek()
        // A move to another song: the play counter hears how the song before ended (Next, Previous, a pick).
        if (seek.index != current) moveOf(seekCommand)?.let { move -> engine.loaded.getOrNull(seek.index)?.let { core.moved(it, move) } }
        seeking = true
        try {
            engine.seek(seek.index, if (positionMs == C.TIME_UNSET) 0 else positionMs)
        } finally {
            seeking = false
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        core.setRepeat(
            when (repeatMode) {
                Player.REPEAT_MODE_ONE -> Repeat.ONE
                Player.REPEAT_MODE_ALL -> Repeat.ALL
                else -> Repeat.OFF
            },
        )
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (core.book.value.current?.shuffled != shuffleModeEnabled) core.change { it.toggleShuffle(core.shuffleRandom(), CampPart.liveCamp.value) }
        return Futures.immediateVoidFuture()
    }

    /**
     * Items a controller sets: playback resumption and the browse tree hand over the queue playing (the session's
     * callback put it in the model first), so the engine only moves to [startIndex]. Anything else changes nothing.
     */
    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        sync()
        val uids = mediaItems.map { it.mediaId.toLongOrNull() }
        if (uids.isNotEmpty() && uids == engine.loaded) {
            // No index and no place: the session's answer to a pick the Camp took. A seek to the same place would gap.
            if (startIndex == C.INDEX_UNSET && startPositionMs == C.TIME_UNSET) return Futures.immediateVoidFuture()
            val index = if (startIndex == C.INDEX_UNSET) engine.index else startIndex
            val position = if (startPositionMs == C.TIME_UNSET) engine.positionMs.takeIf { index == engine.index } ?: 0 else startPositionMs
            engine.seek(index, position)
        }
        return Futures.immediateVoidFuture()
    }

    /**
     * A controller's remove (Auto's queue view, say): those songs leave the queue playing, or the Camp's ([campEdit]); none
     * leave a member's copy of its Camp queue, which [PlayerCore.change] leaves as it is.
     */
    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        if (campEdit((fromIndex until toIndex).map { it - shownIndex }.filter { it == 0 || it == 1 })) return Futures.immediateVoidFuture()
        // The songs at the indices Media3 checked, in the session's last state: the engine may have moved on since.
        val uids = (fromIndex until toIndex).mapNotNullTo(HashSet()) { getMediaItemAt(it).mediaId.toLongOrNull() }
        core.change { book -> book.currentId?.let { book.removeUids(it, uids) } ?: book }
        return Futures.immediateVoidFuture()
    }

    /** A controller's move: the songs move in the queue playing; none in a copy of its Camp queue, the host's ([campEdit]) or a member's ([PlayerCore.change]). */
    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        if (campEdit(emptyList())) return Futures.immediateVoidFuture()
        val loaded = engine.loaded
        core.change { book -> controllerMove(book, loaded, fromIndex, toIndex, newIndex) }
        return Futures.immediateVoidFuture()
    }

    /** Adding songs from outside the app is not offered: nothing changes. */
    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>): ListenableFuture<*> = Futures.immediateVoidFuture()

    private fun commands(view: SessionView): Player.Commands = Player.Commands.Builder().apply { sessionCommands(view).forEach(::add) }.build()

    private fun repeatMode(repeat: Repeat): Int = when (repeat) {
        Repeat.OFF -> Player.REPEAT_MODE_OFF
        Repeat.ALL -> Player.REPEAT_MODE_ALL
        Repeat.ONE -> Player.REPEAT_MODE_ONE
    }

    /**
     * A timeline made of the engine's [items] (that very list), with the place and decoded length of the song playing
     * when the library has no length for it ([decodedAt], null when it has one).
     */
    private class KeptTimeline(val items: List<MediaItem>, val decodedAt: Pair<Int, Long>?, val timeline: Timeline)

    private companion object {
        /** Previous restarts the song once it has played this long, as the player's own Previous does. */
        const val MAX_SEEK_TO_PREVIOUS_MS: Long = 3_000
    }
}

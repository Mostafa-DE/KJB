package app.lyrify.player

import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import app.lyrify.books.inBook
import app.lyrify.cast.TvCasting
import app.lyrify.huddle.CampAction
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.roundToInt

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
 * System UI, Bluetooth and the car: every song it shows, once or twice per Next. Only the song [playing] that the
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

/** The most songs of a queue the session shows: Android is sent them all again at each change of one, 3.8 MB for 7,500. */
const val SESSION_QUEUE_MAX: Int = 200

/** Songs shown before the one playing when the session shows another part of a long queue. */
private const val SHOWN_BEFORE = 50

/** With fewer songs shown on a side of the one playing, and more in the queue there, the session shows another part. */
private const val SHOWN_LEFT = 25

/**
 * The place in a queue of [size] songs of the first one the session shows, [SESSION_QUEUE_MAX] at most, with the song
 * playing at [index]: [from], as before, while enough of them are left on both sides, as another part is a hand-over.
 */
fun shownFrom(from: Int, index: Int, size: Int): Int {
    val last = (size - SESSION_QUEUE_MAX).coerceAtLeast(0)
    val kept = from.coerceIn(0, last)
    return if (index - kept in SHOWN_LEFT until SESSION_QUEUE_MAX - SHOWN_LEFT) kept else (index - SHOWN_BEFORE).coerceIn(0, last)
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
    /** Before a controller moves the player (Next, Previous, a seek), [to] another song or inside this one (null): the play counter hears where it was. */
    private val beforeSeek: (to: Long?) -> Unit = {},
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
    /** The TV the music is on, whose volume the keys then change, or nothing's where it is fixed; null on the phone, whose own they change. */
    private val tv: () -> TvCasting? = { null },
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

    /** Added to the place at every other [EngineListener.onStood]: a controller drops a jump that is the same as the last one. */
    private var stoodMs = 0

    /**
     * A controller's seek is going on: Media3 tells of it itself, and reads the state as the seek returns ([handleSeek]).
     * Whatever changes meanwhile (the queue following the song starting, Crossfade's second player) waits for that read:
     * the session reads the state once in a Next's own turn.
     */
    private var seeking = false

    /** The timeline last handed to the session ([getState]), handed again while the songs, their lengths and the part of the queue shown stay. */
    private var kept: KeptTimeline? = null

    /** The queue's place of the song a controller has at [shown], in the songs last handed out; read before anything moves them. */
    private fun placeInQueue(shown: Int): Int = if (shown == C.INDEX_UNSET) shown else shown + (kept?.from ?: 0)

    /** The place among the songs handed out from [from] on of the one at [place] in the queue. */
    private fun placeShown(place: Int, from: Int): Int = place - from

    /**
     * Where the songs shown begin ([shownFrom]) in [items], the song shown as playing at [index]: they stay the same songs
     * when the queue changes before them.
     */
    private fun fromOf(items: List<MediaItem>, index: Int): Int {
        val from = kept?.let { last ->
            if (last.items === items) return@let last.from
            val first = last.items[last.from].mediaId
            items.indexOfFirst { it.mediaId == first }.takeIf { it >= 0 } ?: last.from
        }
        return shownFrom(from ?: 0, index, items.size)
    }

    private fun shownOf(items: List<MediaItem>, from: Int): List<MediaItem> = items.subList(from, minOf(from + SESSION_QUEUE_MAX, items.size))

    /** When the songs shown of a long queue last became others or changed their order, by elapsed realtime. */
    private var movedAt: Long? = null

    /**
     * Whether a controller may still have the songs shown before: Android names a song only by its place among them, so
     * for [OLD_PLACES_MS] a pick, a remove or a move does nothing rather than reach another song.
     */
    private fun placesMayBeOld(): Boolean = movedAt?.let { SystemClock.elapsedRealtime() - it < OLD_PLACES_MS } == true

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

            override fun onStood() {
                if (seeking) return
                stoodMs = 1 - stoodMs
                discontinuity = Player.DISCONTINUITY_REASON_INTERNAL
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
        if (tv() != null) state.setDeviceInfo(TV).setDeviceVolume(tvSteps() ?: 0)
        if (items.isEmpty() || view.index < 0) return state.setPlaybackState(Player.STATE_IDLE).build()
        // The engine's songs as they were (the same list: GaplessEngine keeps it until they change), the same of them shown
        // ([fromOf]) and the same lengths are the timeline as it was, handed again: nothing to build, and Media3's compare
        // ends at once. Only a song the library has no length for, playing, takes the decoded one ([sessionLengthMs]).
        val decoded = engine.durationMs
        val decodedAt = view.index.takeIf { items[it].mediaMetadata.durationMs == null }?.let { it to decoded }
        val current = shownIndex
        val from = fromOf(items, current)
        kept?.takeIf { maxOf(it.items.size, items.size) > SESSION_QUEUE_MAX && (it.items !== items || it.from != from) }?.let { last ->
            if (shownOf(last.items, last.from).map { it.mediaId } != shownOf(items, from).map { it.mediaId }) movedAt = SystemClock.elapsedRealtime()
        }
        // The same song at another place (Shuffle, a song before it gone): Media3 hands the phone the songs, not which plays.
        if (kept != null && currentMediaItem?.mediaId == items[current].mediaId && currentMediaItemIndex != placeShown(current, from)) discontinuity = discontinuity ?: Player.DISCONTINUITY_REASON_INTERNAL
        discontinuity?.let { reason -> state.setPositionDiscontinuity(reason, engine.positionMs + if (reason == Player.DISCONTINUITY_REASON_INTERNAL) stoodMs else 0) }
        discontinuity = null
        val timeline = kept?.takeIf { it.items === items && it.from == from && it.decodedAt == decodedAt }?.timeline
        if (timeline != null) {
            state.setPlaylist(timeline, Tracks.EMPTY, null)
        } else {
            state.setPlaylist(
                shownOf(items, from).mapIndexed { i, item ->
                    val length = sessionLengthMs(item, i == placeShown(view.index, from), decoded)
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
            .setCurrentMediaItemIndex(placeShown(current, from))
            .setContentPositionMs { shownMs }
            .setContentBufferedPositionMs { engine.bufferedMs }
            .build()
            .also { built -> kept = KeptTimeline(items, from, decodedAt, built.timeline) }
    }

    private fun tvSteps(): Int? = tv()?.volume?.value?.let { (it * TV.maxVolume).roundToInt() }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        tv()?.setVolume(deviceVolume.coerceIn(0, TV.maxVolume) / TV.maxVolume.toFloat())
        return Futures.immediateVoidFuture()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> = handleSetDeviceVolume((tvSteps() ?: 0) + 1, flags)

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> = handleSetDeviceVolume((tvSteps() ?: 0) - 1, flags)

    /** Nothing: the volume it had before would be lost. Media3 throws where this is missing. */
    override fun handleSetDeviceMuted(muted: Boolean, flags: Int): ListenableFuture<*> = Futures.immediateVoidFuture()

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
        if (seekCommand == Player.COMMAND_SEEK_TO_MEDIA_ITEM && placesMayBeOld()) return Futures.immediateVoidFuture()
        val current = shownIndex
        val move = moveOf(seekCommand)
        // Repeat all: Media3 goes round among the songs it is shown, KJB from one end of the queue to the other.
        val place = when {
            mediaItemIndex == C.INDEX_UNSET -> mediaItemIndex
            move == Move.NEXT && mediaItemIndex < currentMediaItemIndex -> 0
            move == Move.BACK && mediaItemIndex > currentMediaItemIndex -> engine.loaded.lastIndex
            else -> placeInQueue(mediaItemIndex)
        }
        // The Camp's tap, from its Timeline's cursor, not this player's queue: a song picked after the one playing is its
        // Next, before it its Previous, the one playing a seek in it (5.3).
        val action = when {
            move == Move.NEXT || move == Move.PICK && place > current -> CampAction.NEXT
            move == Move.BACK || move == Move.PICK && place in 0 until current -> CampAction.PREVIOUS
            else -> CampAction.SEEK
        }
        if (campTap(action, if (action == CampAction.SEEK) positionMs.takeIf { it != C.TIME_UNSET } ?: 0 else null)) return Futures.immediateVoidFuture()
        val seek = sessionSeek(place, seekCommand, current)
        // Next from the last song (to the first, or the same song again in a queue of one): a jump Media3 did not plan.
        if (seek.tell) discontinuity = Player.DISCONTINUITY_REASON_SEEK
        val other = if (seek.index != current) engine.loaded.getOrNull(seek.index) else null
        beforeSeek(other)
        // A move to another song: the play counter hears how the song before ended (Next, Previous, a pick).
        if (other != null) moveOf(seekCommand)?.let { core.moved(other, it) }
        seeking = true
        try {
            engine.jump(seek.index, if (positionMs == C.TIME_UNSET) 0 else positionMs)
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
        // All the songs shown: the queue is cleared, whichever part of it a controller sees.
        val all = fromIndex == 0 && toIndex == mediaItemCount
        if (!all && placesMayBeOld()) return Futures.immediateVoidFuture()
        // The songs at the indices Media3 checked, in the session's last state: the engine may have moved on since.
        val taken = kept?.items?.takeIf { all } ?: (fromIndex until toIndex).map(::getMediaItemAt)
        val uids = taken.mapNotNullTo(HashSet()) { it.mediaId.toLongOrNull() }
        if (campEdit((fromIndex until toIndex).map { placeInQueue(it) - shownIndex }.filter { it == 0 || it == 1 })) return Futures.immediateVoidFuture()
        core.change { book -> book.currentId?.let { book.removeUids(it, uids) } ?: book }
        return Futures.immediateVoidFuture()
    }

    /** A controller's move: the songs move in the queue playing; none in a copy of its Camp queue, the host's ([campEdit]) or a member's ([PlayerCore.change]). */
    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        if (placesMayBeOld()) return Futures.immediateVoidFuture()
        val loaded = engine.loaded
        val (from, to, new) = listOf(fromIndex, toIndex, newIndex).map(::placeInQueue)
        if (campEdit(emptyList())) return Futures.immediateVoidFuture()
        core.change { book -> controllerMove(book, loaded, from, to, new) }
        return Futures.immediateVoidFuture()
    }

    /** Adding songs from outside the app is not offered: nothing changes. */
    override fun handleAddMediaItems(index: Int, mediaItems: List<MediaItem>): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>): ListenableFuture<*> = Futures.immediateVoidFuture()

    private fun commands(view: SessionView): Player.Commands = Player.Commands.Builder().apply { (sessionCommands(view) + if (tvSteps() != null) TV_VOLUME else emptyList()).forEach(::add) }.build()

    private fun repeatMode(repeat: Repeat): Int = when (repeat) {
        Repeat.OFF -> Player.REPEAT_MODE_OFF
        Repeat.ALL -> Player.REPEAT_MODE_ALL
        Repeat.ONE -> Player.REPEAT_MODE_ONE
    }

    /**
     * A timeline made of the engine's [items] (that very list), those shown beginning at [from], with the place and decoded
     * length of the song playing when the library has no length for it ([decodedAt], null when it has one).
     */
    private class KeptTimeline(val items: List<MediaItem>, val from: Int, val decodedAt: Pair<Int, Long>?, val timeline: Timeline)

    private companion object {
        /** A TV, its volume in steps of a twentieth. */
        val TV: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(20).build()

        val TV_VOLUME: List<Int> = listOf(Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)

        /** How long a car or a watch may take to show the songs it was sent. */
        const val OLD_PLACES_MS: Long = 2_000
    }
}

package app.lyrify.player

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import app.lyrify.Lyrify
import app.lyrify.audio.CrossfadeEngine
import app.lyrify.audio.LiveEq
import app.lyrify.backup.SongMatcher
import app.lyrify.books.playsAsBook
import app.lyrify.dupes.AudioFile
import app.lyrify.dupes.ContentHasher
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampAt
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampSeek
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SPEED_FROM_MS
import app.lyrify.huddle.SongFiles
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.Timeline
import app.lyrify.huddle.campCrossfadeMs
import app.lyrify.huddle.campDip
import app.lyrify.huddle.campRamp
import app.lyrify.huddle.filler
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.Settings
import app.lyrify.suggestions.SuggestionsGraph
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

/**
 * Who paused a following phone's player, by Media3's [reason] for it ([PlaybackEngine.playWhenReady] gone false,
 * [app.lyrify.audio.CrossfadeEngine.pausedFor]): the player itself at its song's end (it pauses there while it follows) is
 * the Camp's, which goes on; another app's sound ([PausedBy.PHONE]: music of its own, a call held too long) holds a member
 * in the Camp, paused, till Play, and steps a host out as its Pause does (5.3, 14.10); anything else is the user's own
 * Pause (a tap, a headset, a controller, the sleep timer, headphones out), which steps them out
 * ([app.lyrify.huddle.Camp.paused]).
 */
fun pausedBy(reason: Int): PausedBy = when (reason) {
    Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> PausedBy.CAMP
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS, Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> PausedBy.PHONE
    else -> PausedBy.USER
}

/**
 * Whether a controller's moves on this phone (the notification, a headset, the car) are its Camp's taps (5.3): a host that
 * follows its Timeline, paused just for itself too (18.14); never its own music, nor a host on its own queue, whose player
 * leads.
 */
fun campIntents(view: CampView): Boolean = view.phase == CampPhase.HOSTING && !view.ownQueue && view.away != StepOut.OWN

/**
 * The id of the Camp whose copy this phone keeps now ([SourceKind.CAMP], [app.lyrify.player.QueueBook.campNext]): a host
 * on its Timeline, or a member joining, listening or stepped out (its copy kept for a Rejoin; while [playing] after
 * "Listen on my own", [StepOut.OWN], the member plays that queue on its own till Rejoin). Null with no live Camp, or a
 * host on its own queue, whose player leads.
 */
fun campCopyId(view: CampView, playing: Boolean = false): String? = view.campId?.takeIf {
    when (view.phase) {
        CampPhase.HOSTING -> !view.ownQueue
        CampPhase.JOINING, CampPhase.LISTENING -> true
        CampPhase.STEPPED_OUT -> !playing || view.away != StepOut.OWN
        CampPhase.NONE, CampPhase.INVITED, CampPhase.LEFT, CampPhase.ENDED -> false
    }
}

/**
 * Whether [queue] is this phone's copy of its Camp queue, [playing] or not, the host's or a member's ([campCopyId], u3
 * fix 2): it shows the Camp queue's rows, and the Camp's commands edit and play it, never this phone's own queue edits,
 * which the Camp's next song would put back.
 */
fun campCopy(view: CampView, queue: Queue?, playing: Boolean = false): Boolean =
    campCopyId(view, playing) != null && onLiveCamp(queue, view.campId)

/**
 * [queue] as this phone's own ([PlayerCore]): its copy of its Camp queue while a member plays it on its own after
 * "Listen on my own" ([StepOut.OWN], [playing]), split at that tap ([PlayerCore.ownCopy]) or, played on its own another
 * way, at its first edit here. Picked songs under a key of its own (`<campId>#<queue id>`, kept as it is when stored)
 * and the [name] it showed ("Wren's Camp · 21:30", [queueLabel]) unless it has one, so no two read the same in Recent;
 * it is no longer the Camp's copy but this phone's own queue, as a restored copy is: Shuffle, Repeat, Keep this mood
 * and the Camp's ask first treat it as any own queue at once; a Rejoin plays the Camp in a copy of its own again and
 * leaves this one, the songs added and moved here kept, in Recent, never pruned by the Camp's next song. Null for any
 * other queue.
 */
fun campSplit(view: CampView, queue: Queue, playing: Boolean, name: () -> String): Queue? = queue.source.takeIf {
    playing && view.phase == CampPhase.STEPPED_OUT && view.away == StepOut.OWN && onLiveCamp(queue, view.campId)
}?.let { queue.copy(source = QueueSource(SourceKind.PICKED, "${it.key}#${queue.id}", it.name), name = queue.name ?: name()) }

/**
 * Whether Play next on this phone goes to its Camp ([app.lyrify.huddle.Camp.add]) rather than a local queue: while it is
 * on its Camp's copy, host or listening member, paused just for itself too; never while joining (still on its own queue),
 * stepped out to its own music, nor a host on its own queue.
 */
fun campPlayNext(view: CampView): Boolean = when (view.phase) {
    CampPhase.HOSTING -> !view.ownQueue && view.away != StepOut.OWN
    CampPhase.LISTENING -> true
    CampPhase.STEPPED_OUT -> view.away != StepOut.OWN
    CampPhase.NONE, CampPhase.INVITED, CampPhase.JOINING, CampPhase.LEFT, CampPhase.ENDED -> false
}

/** Where Play next goes on this phone ([playNextTo]). */
enum class PlayNextTo { QUEUE, CAMP }

/**
 * Where Play next goes on this phone now, the one rule every Play next reads (a song's, a queue's, an album's or an
 * artist's, Add to's): to the Camp while [campPlayNext] holds and this phone [adds] to it, a member's only while its copy
 * plays ([onCopy]; its own queue playing on, the Camp's song not here yet, takes it as ever). Null, no Play next at all,
 * while its copy plays and the Camp takes nothing from it: the copy takes no edits of its own and the Camp would refuse
 * the songs. Else to the queue playing.
 */
fun playNextTo(view: CampView, onCopy: Boolean, adds: Boolean): PlayNextTo? = when {
    campPlayNext(view) && (view.phase == CampPhase.HOSTING || onCopy) -> PlayNextTo.CAMP.takeIf { adds }
    onCopy -> null
    else -> PlayNextTo.QUEUE
}

/** [playNextTo] with the queue playing now ([current]). */
fun playNextTo(view: CampView, current: Queue?, adds: Boolean): PlayNextTo? = playNextTo(view, campCopy(view, current, playing = true), adds)

/**
 * Whether [queue] is the queue of the Camp live now ([liveCamp], its id): it keeps the Camp's order and plays as Repeat
 * off, so nothing offers Shuffle, Repeat or Keep this mood on it. Once that Camp is over it is a queue like any other.
 */
fun onLiveCamp(queue: Queue?, liveCamp: String?): Boolean = queue?.source?.let { it.kind == SourceKind.CAMP && it.key == liveCamp } == true

/**
 * Whether a following player is asked to play or to pause for [step] now, as [playWhenReady] is: a Play goes once the
 * player is [onQueueSong] (the queue's change, a song put on, reaches it a moment later; a Play before would start the song
 * it was on, at a song's end the next one from its start); a pause at once. Null leaves it as it is.
 */
fun campPlay(step: CampStep, playWhenReady: Boolean, onQueueSong: Boolean): Boolean? = step.playing.takeIf { it != playWhenReady && (!it || onQueueSong) }

/**
 * Whether a following player's loop steps again at once for the Camp's view [now], [was] at its last step: a new state, a
 * Camp song found on this phone or known not to be, or the phone back in the Camp's timeline or out of it (a Rejoin).
 */
fun campWakes(was: CampView, now: CampView): Boolean = now.state != was.state || now.copies != was.copies || now.lookedUp != was.lookedUp || now.follows != was.follows

/**
 * Whether a following player stopped at its song's end by itself ([app.lyrify.huddle.CampAt.ended]): in [state] ended, or
 * paused there and not moved since ([atItemEnd], cs1 item 17), or, as a backup, paused there ([pausedFor],
 * [PausedBy.CAMP]) and still there at [positionMs] of its [durationMs]. A song put on after that pause is no end, though
 * the pause's reason stays the player's own till it plays.
 */
fun campEnded(state: Int, atItemEnd: Boolean, playWhenReady: Boolean, pausedFor: Int, positionMs: Long, durationMs: Long): Boolean =
    state == Player.STATE_ENDED || atItemEnd || !playWhenReady && pausedBy(pausedFor) == PausedBy.CAMP && durationMs > 0 && positionMs >= durationMs

/**
 * [song] as a host's Camp state names it: as long as its player decoded it ([decodedMs]; 0 or less when not known yet), not
 * as the library says, so every phone, 4.2's too, moves on to the next song where the host's player does (cs1 item 4).
 */
fun campCard(song: Song, decodedMs: Long): CardSong = Messages.song(song).let { if (decodedMs > 0) it.copy(durationMs = decodedMs) else it }

/**
 * A catch-up seek to [toMs] of the song at [index] heard as a dip on [engine]'s Camp gain ([campDip]) from where it stands,
 * back in once it plays after it (at once when the seek kept it playing). None once the player went on to another song
 * meanwhile (cs1 item 5), by its uid: a queue changed meanwhile can put another song at the same index.
 */
suspend fun campDipSeek(engine: CrossfadeEngine, index: Int, toMs: Long) {
    val uid = engine.loaded.getOrNull(index)
    campDip({ engine.campGain = it }, { if (uid != null && engine.loaded.getOrNull(engine.index) == uid) engine.seek(engine.index, toMs) }, engine.campGain) {
        delay(DIP_LOOK_MS)
        while (!engine.isPlaying) delay(DIP_LOOK_MS)
    }
}

/**
 * How long a move held for its start (ss1), its song put on, takes to be ready: from now till [engine] is [there] (on the
 * move's song) and ready to play, looked at every [DIP_LOOK_MS], at most [CampFollower.PREPARE_LOOK_MS] (one there and
 * slower counts as that); told to [follower], for its [CampSeek.PREPARE] lead. One never there (the player moved on, the
 * user's own queue) tells nothing (Grok review), nor one ready within [SPEED_FROM_MS]: no load, its song already buffered
 * (a Next read ahead), which would stand for the next cold load (council round 6, Grok P2); and one that quick could never
 * make a start late anyway ([campHostStep] plays it on). A fixed bound, never a lead that moves (Grok review of fx8, round
 * 2: the host's untimed seek lead dropped quick cold loads, a member's timed one let warm ones through).
 */
fun CoroutineScope.campPrepare(engine: CrossfadeEngine, follower: CampFollower, there: () -> Boolean): Job = launch {
    val from = SystemClock.elapsedRealtime()
    withTimeoutOrNull(CampFollower.PREPARE_LOOK_MS) {
        do delay(DIP_LOOK_MS) while (!there() || engine.playbackState != Player.STATE_READY)
    }
    val took = SystemClock.elapsedRealtime() - from
    if (there() && took > SPEED_FROM_MS) follower.prepared(took)
}

/**
 * A start's or a put-on's ([timed]) time to its first sound, for its leads ([CampFollower.sounded]): from its hold let go
 * ([CrossfadeEngine.campHold]) or its song put on, [engine] [there] (on the song put on) and ready; and from then, or from
 * its Play if later (a turn waiting for that Play is no time of the player's), heard. Media3 reads a ready player as
 * playing inside the Play itself, its listeners told there, but its place moves only as its audio plays out (the audio
 * sink's place), so heard at the first move of [engine]'s place from where it was then (a seek meanwhile is no sound;
 * Grok review). Looked at every [DIP_LOOK_MS] as [campPrepare] does, at most [CampFollower.PREPARE_LOOK_MS] (council round
 * 4, fx6 item 1, findings fx6-F1 to F3). None once it went to another song, paused or was held by the phone meanwhile.
 */
fun CoroutineScope.campSound(engine: CrossfadeEngine, follower: CampFollower, timed: CampSeek = CampSeek.START, there: () -> Boolean = { true }): Job = launch {
    // The move timed: a newer one made meanwhile takes none of this one's time ([CampFollower.moves]).
    val move = follower.moves
    val from = SystemClock.elapsedRealtime()
    val heard = withTimeoutOrNull(CampFollower.PREPARE_LOOK_MS) {
        while (!there()) delay(DIP_LOOK_MS)
        val uid = engine.loaded.getOrNull(engine.index)
        val stays = { engine.suppression == Player.PLAYBACK_SUPPRESSION_REASON_NONE && engine.loaded.getOrNull(engine.index) == uid }
        while (stays() && engine.playbackState != Player.STATE_READY) delay(DIP_LOOK_MS)
        val ready = SystemClock.elapsedRealtime()
        // A put-on's Play goes once the queue's change reached the player.
        while (stays() && !engine.playWhenReady) delay(DIP_LOOK_MS)
        val played = SystemClock.elapsedRealtime()
        val at = engine.positionMs
        while (stays() && engine.playWhenReady && engine.positionMs == at) delay(DIP_LOOK_MS)
        (ready to played).takeIf { stays() && engine.playWhenReady }
    }
    heard?.let { (ready, played) -> follower.sounded(timed, ready - from, SystemClock.elapsedRealtime() - played, move) }
}

/**
 * The host's own move waiting for its start (ss1): its [number] ([CampNow.move]), the song ([uid]) and place it goes to,
 * and whether its player went there yet ([made]: held, silent, till its start).
 */
data class HostMove(val number: Long, val uid: Long, val positionMs: Long, val made: Boolean = false)

/**
 * What the host's own player does now about its own [move] waiting for its start (ss1), in a [CampStep]'s words: the move
 * starts at [startsAt] on the Camp's clock ([app.lyrify.huddle.Camp.startOf]), now [serverNow]. What plays fades out
 * within [CampFollower.TAP_FADE_MS] ([CampStep.fadeOutMs]), silent till the move's time to be ready ([prepareLeadMs], [CampSeek.PREPARE]) before a start's lead
 * ([startLeadMs], [CampSeek.START]) before the start; then, silent, the move is made ([CampStep.seekTo]), held for its start
 * ([CampStep.held]); a start's lead before the start it plays (the step plays, nothing else). Its song at its [ended]
 * first: made at once, held. Without the Camp's clock, or as the Camp no longer [goes] (paused for everyone, the host's
 * own Pause, the host away): made now as it is, not held. [CampStep.wakeMs], its next look at the latest. Made and looked
 * at over [SPEED_FROM_MS] past a start's lead before its start (a long task on the main thread over it): sought, still held,
 * where the Camp is by the time it sounds, the seek made ready ([inSongLeadMs], [CampSeek.IN_SONG]) and then heard from its
 * hold ([startLeadMs]; council round 4, Grok, fx6 item 6), and played, so the host never
 * plays behind its members, its next state pulling them back (fx3 item 5, GPT P2); not made yet, it is made held first, so
 * the old song never comes back up (Grok review). Made and its song still [loading] at a start's lead before its start (a
 * load slower than its learnt time to be ready): still held, looked at again a frame on, so a load ready a moment late
 * plays on and a later one goes to the live place as above, never heard late from its held place (council round 6, Opus
 * F2, Fable F1); at most [CampFollower.PREPARE_LOOK_MS] past it, then as before, never held for good. Its output's "My
 * speaker is late" ([lateMs]): each time that much earlier, a seek let go late that much further on, so the host's speaker
 * sounds its start with its members' (council round 4, Opus P2).
 */
fun campHostStep(move: HostMove, startsAt: Long?, serverNow: Long?, goes: Boolean, ended: Boolean, loading: Boolean, startLeadMs: Long, prepareLeadMs: Long, inSongLeadMs: Long, lateMs: Long): CampStep {
    if (startsAt == null || serverNow == null || !goes) return CampStep(seekTo = move.positionMs)
    val go = startsAt - startLeadMs - lateMs - serverNow
    val ready = go - prepareLeadMs
    return when {
        move.made && loading && go > -CampFollower.PREPARE_LOOK_MS -> CampStep(playing = false, held = true, wakeMs = if (go > 0) go else DIP_LOOK_MS)
        go < -SPEED_FROM_MS && move.made -> CampStep(seekTo = move.positionMs + serverNow - startsAt + inSongLeadMs + startLeadMs + lateMs)
        !move.made && ready > 0 && !ended -> CampStep(fadeOutMs = minOf(ready, CampFollower.TAP_FADE_MS), wakeMs = ready)
        !move.made -> CampStep(seekTo = move.positionMs, playing = false, held = true, wakeMs = go.coerceAtLeast(0))
        go > 0 -> CampStep(playing = false, held = true, wakeMs = go)
        else -> CampStep()
    }
}

/**
 * Resume for everyone on the host's own queue (fx3 item 3, Opus P2-6): its song, paused at its place, starts there on every
 * phone at one time ([app.lyrify.huddle.Camp.startOf]) as a move does ([CampTurns.takes]), the player held silent till then
 * ([CrossfadeEngine.campHold]); a move the Camp does not take plays at once. None while a move of the host's own waits
 * (a Play would take its place) or the player plays already (council round 4).
 */
fun campResume(engine: CrossfadeEngine, turns: CampTurns, view: CampView, number: () -> Long) {
    if (turns.hostMove != null || engine.playWhenReady) return
    // Only a resume, its start stamped ([app.lyrify.huddle.Camp.resumeForEveryone]): the Camp's first Play has none (Grok review).
    val uid = engine.loaded.getOrNull(engine.index)?.takeIf { view.state?.startMs != null } ?: return
    if (turns.takes(view, uid, engine.positionMs, playWhenReady = true, left = false, number)) engine.campHold(true)
}

/**
 * Where the host's own queue goes back with its Camp after its own Pause ([CampPart.jump]): the Camp's place [positionMs]
 * as it sounds there, a seek in the song it is on ([ahead] 0, [CampSeek.IN_SONG]) or another song's put on
 * ([CampSeek.PUT_ON]) and "My speaker is late" ([lateMs]) on, so its next state never pulls its members back by that much
 * (council round 4, Fable P2-2).
 */
fun campRejoinMs(follower: CampFollower, ahead: Int, positionMs: Long, lateMs: Long): Long =
    positionMs + follower.leadMs(if (ahead == 0) CampSeek.IN_SONG else CampSeek.PUT_ON) + lateMs

/**
 * The index of [queue] the host's own queue goes back to with its Camp after its own Pause ([CampPart.jump]), by each song's
 * audio ([hashOf], null when not read): the song it is on now when that is the Camp's song's [hash] (its player went on to
 * it by itself before the Pause was stamped, or the host chose it); else, still on the song it paused on ([pausedOn]), the
 * first of the Camp's song after it, within the [ahead] songs the Camp moved on and its next songs ([Messages.CAMP_NEXT_MAX]),
 * past a song put next or moved meanwhile (council round 6, Opus F1), or else the nearest before it, dragged there (Grok
 * review of fx8, F2). Null for any other: a song the host chose while paused (a tap, Next, another queue) plays as chosen,
 * and its state names it to the Camp (council round 5, Fable P1).
 */
fun campRejoinAt(queue: Queue, ahead: Int, hash: String, pausedOn: String?, hashOf: (QueueItem) -> String?): Int? {
    val on = queue.items.getOrNull(queue.index)?.let(hashOf)
    if (on == hash) return queue.index
    if (on == null || on != pausedOn) return null
    return (queue.index + 1..minOf(queue.index + ahead + Messages.CAMP_NEXT_MAX, queue.items.lastIndex)).firstOrNull { hashOf(queue.items[it]) == hash }
        ?: (0 until queue.index).lastOrNull { hashOf(queue.items[it]) == hash }
}

/** A dip looks this often whether the player plays again after its seek. */
private const val DIP_LOOK_MS: Long = 10

/** A start's hold keeps the phone awake this long from each turn at most (a hold lasts under 2 s; fx3 item 7). */
private const val HOLD_AWAKE_MS: Long = 5_000

/**
 * Where a live Camp's follower loop runs (mt1, ss1-spec 4): on [main]'s thread, the player's application thread, which
 * every player call needs (Media3; PlayerCore and the session player are main-thread only too), but never behind the UI
 * work queued there. Its waits run on [wake]'s thread, and each step woken goes to the front of [main]'s queue, ahead of
 * an app switch's or a frame's tasks, in the order woken. Already on the main thread, it runs at once
 * (Dispatchers.Main.immediate's way). A single long task the main thread is in still holds it: nothing else may touch
 * the player meanwhile; the music itself plays on (ExoPlayer's own playback thread).
 */
@OptIn(InternalCoroutinesApi::class)
internal class CampFront(private val main: Handler, private val wake: Handler) : CoroutineDispatcher(), Delay {
    private val woken = ConcurrentLinkedQueue<Runnable>()
    private val posted = AtomicBoolean()

    /** Every step woken, in order: each post to the queue's front would go before the one posted just before it. */
    private val run = Runnable {
        posted.set(false)
        while (true) (woken.poll() ?: break).run()
    }

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = Looper.myLooper() != main.looper

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        woken += block
        if (!posted.getAndSet(true)) main.postAtFrontOfQueue(run)
    }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        // Resumed from [wake]'s thread: dispatched to the main thread's front.
        val resume = Runnable { continuation.resume(Unit) }
        wake.postDelayed(resume, timeMillis.coerceAtMost(MAX_WAIT_MS))
        continuation.invokeOnCancellation { wake.removeCallbacks(resume) }
    }

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
        wake.postDelayed(block, timeMillis.coerceAtMost(MAX_WAIT_MS))
        return DisposableHandle { wake.removeCallbacks(block) }
    }

    /**
     * Once the loop's scope is cancelled, on the main thread: no more waits, and every step woken meanwhile (a wait the
     * wake thread ended just before the cancel) ends here and now, so nothing touches the player after the service
     * releases it (Grok review).
     */
    fun close() {
        wake.looper.quitSafely()
        wake.looper.thread.join()
        run.run()
    }

    private companion object {
        /** Handler's postDelayed overflows past this (kotlinx's HandlerContext caps it the same). */
        const val MAX_WAIT_MS = Long.MAX_VALUE / 2
    }
}

/** Who paused a following phone's player ([pausedBy]). */
enum class PausedBy { CAMP, PHONE, USER }

/**
 * The Camp as CampPart's loop does what a turn asks of it ([CampHands], [CampCall]; [app.lyrify.huddle.Camp], a fake in
 * tests): the player's Play, the user's own Pause, a queue that ran out, a step out, other music filling in for the Camp's
 * song, the Camp's song files, a handed-over host's song as long as its player decoded it (cs2 item 1), and this phone's
 * time from a move to its sound (ss1), and from a seek in the song playing to it (sync441).
 */
interface CampSide {
    suspend fun played()

    suspend fun paused()

    suspend fun stepOut(why: StepOut): Boolean

    fun filling(on: Boolean)

    val files: CampFiles

    suspend fun decoded(hash: String, durationMs: Long)

    fun prepares(ms: Long, seekMs: Long)
}

/**
 * What a turn of a live Camp's loop asks of the Camp ([CampMoves.calls]): Play, the user's own Pause, a queue run out, a
 * step out to their own music, or away for a call (no Pause of theirs: the empty Camp's 15 minutes do not count it).
 */
enum class CampCall { PLAYED, PAUSED, STEP_OUT_OWN, STEP_OUT_HELD }

/**
 * A following phone's player as one turn of a live Camp's loop reads it ([CampTurns.turn]; [CampHands.now] in the app, a
 * fake in tests and the Camp simulation): asked to play or not ([playWhenReady]) and Media3's reason for its last pause
 * ([pausedFor]); a Pause that came while it waited at a song's end ([waitPause], cs1 item 19); held by the phone
 * ([suppressed]); playing, [buffering], its place, speed and decoded length, at its song's end by itself ([ended],
 * [campEnded]); the queue playing ([queue]), the uid of the song it is on ([uid]) and of the one it goes on to ([nextUid]);
 * the Camp's gain ([gain]) and whether a dip or a ramp of it is under way ([dipping]); held for a start ([holding],
 * [CrossfadeEngine.campHolding]).
 */
data class CampPlayerNow(
    val playWhenReady: Boolean,
    val pausedFor: Int,
    val waitPause: Boolean,
    val suppressed: Boolean,
    val playing: Boolean,
    val buffering: Boolean,
    val positionMs: Long,
    val speed: Float,
    val durationMs: Long,
    val ended: Boolean,
    val queue: Queue?,
    val uid: Long?,
    val nextUid: Long?,
    val gain: Float,
    val dipping: Boolean,
    val holding: Boolean,
)

/**
 * What one turn of a live Camp's loop asks ([CampTurns.turn]), done in this order ([CampHands.apply]): the Camp's [calls],
 * each on its own; each song pausing at its end or not ([pauseAtEnd]); the Camp's [speed] (before any move); a dip under
 * way let go ([cancelDip]); the Camp's [gain] set; the follower's [step], null off the timeline: its song put on in the
 * Camp's queue ([source]), its seek (a dip when [CampStep.dip]), the gain ramped back up ([rampUp]), its next song queued,
 * and Play or Pause ([campPlay]); then whether the player takes no Play but the loop's ([waits], cs1 item 19), other music
 * [CampStep.filling] in, the song left ([CampStep.done]) and [following]. The next turn [wakeMs] on at the latest. A
 * handed-over host's song as long as its player [decoded] it (cs2 item 1).
 *
 * A start ahead (ss1): this phone's time from a move to its sound told to the Camp ([prepares]), and from a seek in the
 * song playing ([seekPrepares], sync441); what plays fading out over
 * [fadeOutMs] (one fade, started once), or a fade under way let go ([cancelFade]); the player held for the start, silent
 * under a face that reads playing, or let go ([hold], null leaves it); the host's own move made now ([make]); and a held
 * move's time to be ready measured on the song it goes to ([prepareFor], a path; [make]'s song for the host's own), only
 * when it is put on: a load (council round 5, Opus F2).
 */
data class CampMoves(
    val wakeMs: Long = CampFollower.STEP_MS,
    val calls: List<CampCall> = emptyList(),
    val pauseAtEnd: Boolean = false,
    val speed: Speed? = null,
    val cancelDip: Boolean = false,
    val gain: Float? = null,
    val step: CampStep? = null,
    val source: QueueSource? = null,
    val rampUp: Boolean = false,
    val waits: Boolean = false,
    val following: Boolean = false,
    val decoded: Pair<String, Long>? = null,
    val prepares: Long? = null,
    val seekPrepares: Long? = null,
    val fadeOutMs: Long? = null,
    val cancelFade: Boolean = false,
    val hold: Boolean? = null,
    val make: HostMove? = null,
    val prepareFor: String? = null,
)

/**
 * A live Camp's loop in the player, one [turn] at a time: who paused the player, whether it follows the Camp's timeline,
 * and [follower]'s step, from a snapshot of the player in and its moves out ([CampMoves]), the loop's state kept here from
 * one turn to the next. A Camp song's copy is the view's or one of [files]; [filler], a filler for a Camp song not here.
 * [wanted] is the player's playWhenReady as the loop starts. CampPart applies the moves to its engine ([CampHands]); tests
 * and the Camp simulation to their fakes. The host's own move waiting, told to [waits] as it changes (the session's song).
 */
class CampTurns(
    private val follower: CampFollower,
    private val files: CampFiles,
    private val filler: (CardSong, Long, CampView, String?) -> SongRef?,
    private var wanted: Boolean,
    private val waits: (HostMove?) -> Unit = {},
) {
    /** Whether the Camp paused the player at the last turn, or another app's sound did ([PausedBy.PHONE]: it waits for Play, still in the Camp). */
    private var held = false
    private var heldByPhone = false

    /** The Camp's queue played at the last turn: another one now is the user's own. */
    private var wasOnCamp = false

    /**
     * The song (uid) the player runs on from into the Camp's next, in step near its end ([CampStep.runsOn]): no pause at its
     * end from then till it moved or went on, so a step as the timeline crosses, a moment either side, never sets the pause
     * again while ExoPlayer reads the next song (a flush: a gap). Council round 3, fx2 item 4.
     */
    private var runsOnFrom: Long? = null

    /**
     * The follower drove the player at the last turn; and [hushed], the player waits paused where its Play brings it back
     * into the timeline (the user's own Pause, another app's sound): the Camp's gain stays down from then till the follower
     * placed it ([CampFollower.placing]), so that Play is never heard at the old place (cs1 item 14).
     */
    private var followed = false
    private var hushed = false

    /**
     * A host's own queue was held by the phone (a call) at the last turn, the host away from its Camp for it (cs1 item 15);
     * and [hostQuiet], it stays silent from then till its Rejoin took it to the Camp's place, so the place the call held it
     * at is never heard (Grok review, round 2).
     */
    private var hostHeld = false
    private var hostQuiet = false

    /** The host's queue (its uids) at the last turn off the timeline: where a waiting move's song was, once it leaves. */
    private var queueSeen: List<Long> = emptyList()

    /**
     * The host's own move waiting for its start (ss1, [HostMove]): taken from its player ([takes]), made at its time to be
     * ready and let play at its start by the turns. On the main thread.
     */
    var hostMove: HostMove? = null
        private set(value) {
            field = value
            waits(value)
        }

    /**
     * A move of the host's own player to the song [uid] at [positionMs] while its Camp plays ([view]) and the player plays
     * ([playWhenReady]): true when the Camp takes it ([hostMove], numbered by [number]), which it makes itself at its start
     * (ss1), the music fading out meanwhile; false, the player moves now. Never the move off a song that [left] the host's
     * queue (the queue's own move, as without a Camp; Fable P3-3).
     */
    fun takes(view: CampView, uid: Long, positionMs: Long, playWhenReady: Boolean, left: Boolean, number: () -> Long): Boolean =
        (view.phase == CampPhase.HOSTING && view.ownQueue && view.away == null && view.state?.playing == true && playWhenReady && !left).also { takes ->
            if (takes) hostMove = HostMove(number(), uid, positionMs)
        }

    /**
     * The host's own move waiting as [queue] has it now: its song taken out of the queue meanwhile, the song that was after
     * it, still there, from its start at the same start, or none ([turn] puts it in its place; Opus P3-5, Grok round 4). A
     * read of the host's player in between names it too, never the song playing with no start (fx5's finding, fx6).
     */
    fun waitingIn(queue: Queue?): HostMove? = hostMove?.let { move ->
        if (queue?.items?.any { it.uid == move.uid } != false) return move
        val left = queue.items.mapTo(HashSet()) { it.uid }
        queueSeen.indexOf(move.uid).takeIf { it >= 0 }?.let { at -> queueSeen.drop(at + 1).firstOrNull { it in left } }?.let { next -> HostMove(move.number, next, 0) }
    }

    /** The host's own move waiting, let go to be made now as it is (the Camp over, the player stopping). */
    fun letGo(): HostMove? = hostMove.also { hostMove = null }

    /**
     * One turn for the Camp's [view] at [serverNow] (null while the clock is not settled), the output's "My speaker is late"
     * [lateMs], the player as it is [now], and the start of the host's own move waiting ([hostStartMs],
     * [app.lyrify.huddle.Camp.startOf]): what to do ([CampMoves]). Once done, [applied] with the player's playWhenReady.
     */
    fun turn(view: CampView, serverNow: Long?, lateMs: Long, now: CampPlayerNow, hostStartMs: Long? = null): CampMoves {
        val wants = now.playWhenReady
        // This phone's time from a move to its sound, for how far ahead its host starts each move (ss1), its speaker's
        // lateness too: a host's on its own queue is let go that much earlier (council round 4, Opus P2).
        val prepares = follower.leadMs(CampSeek.PREPARE) + follower.leadMs(CampSeek.START) + lateMs
        val seekPrepares = follower.leadMs(CampSeek.IN_SONG) + follower.leadMs(CampSeek.START) + lateMs
        // The user's own Pause, or another queue chosen while following the Camp (Play just for me): the Camp hears it, and
        // this turn leaves the player as the user left it. A pause the player made itself at a song's end is the Camp's;
        // one for another app's sound holds the player till Play. A Pause while the player waited at a song's end, paused
        // already (a headset's), is the user's own (cs1 item 19).
        val by = if (now.waitPause) PausedBy.USER else if (wants != wanted && !wants && !held) pausedBy(now.pausedFor) else null
        // Another app's sound pausing a host's player (its own queue, or its Timeline's: another app's music, a call held too
        // long) is its Pause too: away, the Camp plays on, and its Play brings it back at the Camp's place, never at the old
        // one (cs1 item 15; 5.3, 14.10).
        val ownPause = by == PausedBy.USER || by == PausedBy.PHONE && (!view.follows || view.phase == CampPhase.HOSTING)
        val calls = mutableListOf<CampCall>()
        if (wants != wanted || now.waitPause) {
            if (wants) calls += CampCall.PLAYED else if (ownPause) calls += CampCall.PAUSED
            wanted = wants
        }
        heldByPhone = !wants && (heldByPhone || by == PausedBy.PHONE && !ownPause)
        // A host's own queue held by the phone (a call), still asked to play: away while held, as for its Pause, and back at
        // the Camp's place once the call lets it go, never playing on from where the call held it (cs1 item 15).
        val hostHeldNow = wants && view.phase == CampPhase.HOSTING && view.ownQueue && now.suppressed
        if (hostHeldNow != hostHeld) {
            if (hostHeldNow) calls += CampCall.STEP_OUT_HELD else if (wants) calls += CampCall.PLAYED
            hostHeld = hostHeldNow
        }
        val wasQuiet = hostQuiet
        hostQuiet = hostHeldNow || hostQuiet && wants && view.away != null
        val source = view.campId?.let { QueueSource(SourceKind.CAMP, it, view.hostName.orEmpty()) }
        val onCamp = source != null && now.queue?.from(source) == true
        val ownQueue = view.follows && wasOnCamp && !onCamp
        if (ownQueue) calls += CampCall.STEP_OUT_OWN
        // The member follows the host's real timeline, never its own control guessed ahead of it (ss1).
        val state = view.timeline
        if (!view.follows || ownPause || heldByPhone || ownQueue || state == null || source == null || serverNow == null) {
            followed = false
            // Paused where its Play brings it back into the Camp's timeline: silent from now, and still after that Play
            // while its Rejoin is on its way.
            hushed = onCamp && if (wants) hushed && view.away == StepOut.PAUSED else ownPause || heldByPhone || view.away == StepOut.PAUSED
            held = false
            runsOnFrom = null
            wasOnCamp = onCamp
            // A host's own song plays into its next by itself, but not past a move waiting for its start (ss1).
            val pauseAtEnd = hostMove != null
            var wakeMs = CampFollower.STEP_MS
            var fadeOutMs: Long? = null
            var make: HostMove? = null
            var hold: Boolean? = null
            // Its song taken out of the queue meanwhile (Opus P3-5): the song that was after it, still in the queue, goes in its
            // place, from its start at the same start, as a Next would (Grok round 4: never the one after the song playing);
            // none after it, the move is let go, and the song playing comes back up from its fade.
            var letGo = false
            hostMove?.takeIf { move -> now.queue?.items?.none { it.uid == move.uid } == true }?.let {
                hostMove = waitingIn(now.queue)
                letGo = hostMove == null
            }
            queueSeen = now.queue?.items?.map { it.uid }.orEmpty()
            hostMove?.let { move ->
                val goes = view.phase == CampPhase.HOSTING && view.ownQueue && view.away == null && view.state?.playing == true && (wants || now.ended)
                // Its time to be ready: a seek's in the song playing (Resume for everyone, a scrub), else a load's (council
                // round 5, Opus F2).
                val step = campHostStep(move, hostStartMs, serverNow, goes, now.ended, now.buffering && now.uid == move.uid, follower.leadMs(CampSeek.START), follower.leadMs(if (move.uid == now.uid) CampSeek.IN_SONG else CampSeek.PREPARE), follower.leadMs(CampSeek.IN_SONG), lateMs)
                when {
                    step.fadeOutMs != null -> fadeOutMs = step.fadeOutMs
                    // Made now: silent and held for its start, its time to be ready measured; or as it is, or at the live place.
                    step.seekTo != null -> {
                        make = move.copy(positionMs = step.seekTo)
                        hold = step.held
                        hostMove = move.copy(made = true).takeIf { step.held }
                    }
                    step.held -> Unit
                    // Its start: at full gain, measured as a start.
                    else -> {
                        hostMove = null
                        follower.started()
                    }
                }
                step.wakeMs?.let { wakeMs = minOf(wakeMs, it) }
            }
            // Its move made held: silent till its start, the fade over.
            if (hostMove != null) return CampMoves(wakeMs, calls, pauseAtEnd, if (view.away != null) null else Speed(), cancelDip = true, gain = 0f.takeIf { hold == true }, prepares = prepares, seekPrepares = seekPrepares, fadeOutMs = fadeOutMs, cancelFade = make != null, hold = hold, make = make)
            // Back at the Camp's place after a call, or a move let go: heard again, coming up.
            val back = (letGo || wasQuiet && !hostQuiet) && wants && !hushed
            // The host plays its own queue at 1; one away plays at their own speeds. No move of its own waiting: a start
            // this phone held as it followed let go (Grok review, ss1: stepped out mid-wait, its own music stayed silent
            // under a face that read playing).
            return CampMoves(
                wakeMs = wakeMs,
                calls = calls,
                pauseAtEnd = pauseAtEnd,
                speed = if (view.away != null) null else Speed(),
                cancelDip = !back,
                gain = if (hushed || hostQuiet) 0f else 1f.takeIf { !back },
                rampUp = back,
                prepares = prepares,
                seekPrepares = seekPrepares,
                cancelFade = true,
                hold = false,
                make = make,
            )
        }
        // Back in the timeline: the follower's next step places the player at once.
        if (!followed) follower.back()
        followed = true
        hushed = false
        val items = now.queue?.takeIf { onCamp }?.items
        val at = CampAt(
            items?.firstOrNull { it.uid == now.uid }?.song?.path,
            now.positionMs,
            now.playing,
            now.buffering,
            now.speed,
            now.suppressed,
            now.durationMs,
            now.ended,
            // The song it goes on to when it plays (cs1 item 16).
            items?.firstOrNull { it.uid == now.nextUid }?.song?.path,
        )
        val step = follower.step(state, serverNow, lateMs, at, { hash -> view.copies[hash] ?: files.playable(hash) }, files::ready, { hash -> hash !in view.lookedUp }) { song, left ->
            // Another filler than the one that just ended.
            filler(song, left, view, at.path)
        }
        // A dip under way ends with the next move, a pause or a step out (cs1 item 5), the timeline moving (cs1 item 18), or
        // a hold by the phone (a call), which keeps the music silent till it is placed again (cs1 item 14). Paused, a dip cut
        // short is back to full, silent.
        val cancelDip = step.play != null || step.seekTo != null || !step.playing || follower.moved || at.suppressed
        // Held for a start (ss1): silent till it plays, the player paused under a face that still reads playing.
        val gain = if (at.suppressed || step.held) 0f else if (!step.playing) 1f else now.gain
        // Placed and playing, the gain comes back up (after a hush, a start's fade out cut short before its hold, or a dip cut
        // short by a song put on: as it comes in over its fade, never at once on the song going out), unless a dip brings it
        // up itself or the music fades out for a start. A start let go from its hold plays at full gain from its first note,
        // as the host's does (council round 3, fx2 item 1). Silent, a song put on comes up once it plays, not while it
        // loads: the song going out, one a Play resumed after the Camp moved on, is never heard (tl2b).
        val dipping = now.dipping && !cancelDip || step.play == null && step.seekTo != null && step.dip
        val rampUp = step.playing && step.fadeOutMs == null && !at.suppressed && !follower.placing && gain < 1f && !dipping && !now.holding && !(gain == 0f && (step.play != null || at.buffering))
        // Held for a start the player still reads as playing: no pause of the Camp's to tell apart from the user's.
        held = !step.playing && !step.held
        wasOnCamp = step.play != null || onCamp
        // A start ahead's fade out ends it too: no song goes on by itself while the Camp moves (council round 4, Fable P3-1,
        // fx6 item 4).
        runsOnFrom = if (step.play != null || step.seekTo != null || !step.playing || step.fadeOutMs != null) null else if (step.runsOn) now.uid else runsOnFrom
        return CampMoves(
            wakeMs = step.wakeMs?.let { minOf(CampFollower.STEP_MS, it) } ?: CampFollower.STEP_MS,
            calls = calls,
            // No song of the Camp's queue starts by itself while the Camp drives the player: the follower puts each one on,
            // but for the Camp's next song in step, which it runs on into (council round 3, fx2 item 4). The member's own
            // music playing on for a Camp song not here goes on as ever.
            pauseAtEnd = onCamp && (runsOnFrom == null || runsOnFrom != now.uid),
            // The Camp's speed before any move: a song started inside the queue's change is the Camp's, never resumed at a
            // place of its own ([ExtrasDriver]), back from a step-out too.
            speed = Speed(step.speed),
            cancelDip = cancelDip,
            gain = gain.takeIf { it != now.gain },
            step = step,
            source = source,
            rampUp = rampUp,
            // Waiting at a song's end for the timeline, the player takes no Play but this loop's: one now would start the
            // next song before the timeline (cs1 item 19). A start's hold takes none either, by the engine's hold.
            waits = !step.playing && !step.held && step.wakeMs != null,
            following = true,
            // A handed-over host's timeline names its song as long as this player decoded it (cs2 item 1), or where it ended
            // it; a member's too, from a complete copy (section 7, 14.8).
            decoded = follower.onSong?.takeIf { (view.phase == CampPhase.HOSTING || at.path?.startsWith(CampFollower.ARRIVING) == false) && at.durationMs > 0 }?.let { it to if (at.ended) at.positionMs else at.durationMs },
            prepares = prepares,
            seekPrepares = seekPrepares,
            fadeOutMs = step.fadeOutMs,
            cancelFade = step.fadeOutMs == null,
            hold = true.takeIf { step.held },
            // A song put on held for its start: its time to be ready, a load's. A seek in the song playing is ready at once,
            // no load's time (council round 5, Opus F2).
            prepareFor = step.play?.path?.takeIf { step.held },
        )
    }

    /** The moves of the last turn done: the player's [playWhenReady] now, as asked by the user or the Camp. */
    fun applied(playWhenReady: Boolean) {
        wanted = playWhenReady
    }
}

/**
 * CampPart's hands on its [engine] and the queues of [core] for a live Camp's loop ([CampTurns]): the player [now], and a
 * turn's moves [apply]d in their order, what they ask of the Camp going to [camp], each in [scope]; [crossfadeMs], how long
 * the Camp's song comes in over music that played on for it; the Camp's [speed] and whether the follower drives the
 * player ([following]) set; [end] once the Camp ends or the player stops. The phone kept [awake] while a start holds the
 * player, while it waits at a song's end for the timeline, or while it hosts and its player does not play: paused, the
 * player lets its own wake lock go, and a phone asleep would start late, or a host miss its members (fx3 item 7, Opus
 * P3-4; council round 4, Fable P3-7, fx6 item 4; 14.9, 16.3).
 */
internal class CampHands(
    private val engine: CrossfadeEngine,
    private val core: PlayerCore,
    private val camp: CampSide,
    private val follower: CampFollower,
    private val scope: CoroutineScope,
    private val crossfadeMs: () -> Long,
    private val make: (HostMove) -> Unit,
    private val awake: (Boolean) -> Unit,
    private val speed: (Speed?) -> Unit,
    private val following: (Boolean) -> Unit,
) {
    /** A catch-up seek's dip, or the gain coming back up, under way ([campDip]). */
    private var dip: Job? = null

    /**
     * The fade out over a start's wait (ss1), a held move's time to be ready being measured ([campPrepare]), and a start's
     * time to its first sound ([campSound]).
     */
    private var fade: Job? = null
    private var preparing: Job? = null
    private var sounding: Job? = null

    /** The player now, as a turn reads it (a Pause noted while it waited at a song's end is taken). */
    fun now(): CampPlayerNow = CampPlayerNow(
        playWhenReady = engine.playWhenReady,
        pausedFor = engine.pausedFor,
        waitPause = engine.takeWaitPause(),
        suppressed = engine.suppression != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
        playing = engine.isPlaying,
        buffering = engine.playbackState == Player.STATE_BUFFERING,
        positionMs = engine.positionMs,
        speed = engine.playbackParameters.speed,
        durationMs = engine.durationMs.coerceAtLeast(0),
        ended = campEnded(engine.playbackState, engine.atItemEnd, engine.playWhenReady, engine.pausedFor, engine.positionMs, engine.durationMs),
        queue = core.book.value.current,
        uid = engine.loaded.getOrNull(engine.index),
        nextUid = engine.loaded.getOrNull(engine.index + 1),
        gain = engine.campGain,
        dipping = dip?.isActive == true,
        holding = engine.campHolding,
    )

    /** A turn's [moves] done ([CampMoves], in its order), this phone [hosting] or not: the player's playWhenReady after them. */
    fun apply(moves: CampMoves, hosting: Boolean): Boolean {
        val holding = engine.campHolding
        // A start's first sound is no more to be timed once the player moves again.
        if (moves.hold == true || moves.make != null || moves.step?.let { it.play != null || it.seekTo != null } == true) sounding?.cancel()
        moves.calls.forEach { call ->
            scope.launch {
                when (call) {
                    CampCall.PLAYED -> camp.played()
                    CampCall.PAUSED -> camp.paused()
                    CampCall.STEP_OUT_OWN -> camp.stepOut(StepOut.OWN)
                    CampCall.STEP_OUT_HELD -> camp.stepOut(StepOut.PAUSED)
                }
            }
        }
        moves.decoded?.let { (hash, durationMs) -> scope.launch { camp.decoded(hash, durationMs) } }
        moves.prepares?.let { camp.prepares(it, moves.seekPrepares ?: it) }
        engine.setPauseAtEndOfItems(moves.pauseAtEnd)
        speed(moves.speed)
        if (moves.cancelDip) dip?.cancel()
        // A start's wait (ss1): the music fades out over it, once.
        if (moves.fadeOutMs != null) {
            if (fade?.isActive != true) fade = scope.launch { campRamp({ engine.campGain = it }, up = false, moves.fadeOutMs, engine.campGain) }
        } else if (moves.cancelFade) {
            fade?.cancel()
        }
        // A pause goes before the gain comes back from a fade or a dip, never a moment heard at full gain (fx2 item 6).
        if (moves.source != null && moves.step?.let { !it.held && campPlay(it, engine.playWhenReady, onQueueSong = false) == false } == true) engine.setPlayWhenReady(false)
        moves.gain?.let { engine.campGain = it }
        // Held before the host's own move is made (a plain move, no fade by hand), let go after it: a move let go late is
        // first heard at its place (fx3 item 5).
        if (moves.hold == true) engine.campHold(true)
        // The host's own move made now, silent and held for its start or as it is, its time to be ready measured.
        moves.make?.let { move ->
            val load = engine.loaded.getOrNull(engine.index) != move.uid
            make(move)
            if (moves.hold == true) {
                preparing?.cancel()
                // Only a load: a seek in the song playing is ready at once, no load's time (council round 5, Opus F2).
                if (load) preparing = scope.campPrepare(engine, follower) { engine.loaded.getOrNull(engine.index) == move.uid }
            }
        }
        if (moves.hold == false) engine.campHold(false)
        val step = moves.step
        val source = moves.source
        if (step != null && source != null) {
            when {
                step.play != null -> {
                    // A host's own song playing already (its Camp's start, 5.1): carried on into the Camp's queue, never put on.
                    // Only while it plays on: a paused one, or a move held for a start, is put on as asked.
                    val adopts = hosting && !step.held && engine.isPlaying && core.book.value.current?.current?.let { it.song.path == step.play.path && it.uid == engine.loaded.getOrNull(engine.index) } == true
                    // The Camp's song in over the music that played on for it (C), else over the short fade.
                    if (step.crossfade && !adopts) engine.fadeNextChange(crossfadeMs())
                    // With the Camp's next song after it in the same change: a change of its own after the switch would
                    // take the player's place back to the song it is leaving.
                    var adopted = false
                    core.campWrite(Move.PICK) { book -> ((if (adopts) book.adopt(source, core.now())?.also { adopted = true } else null) ?: book.playAlong(step.play, step.seekTo ?: 0, source, core.now())).let { it.copy(book = it.book.campNext(it.book.currentId!!, step.next) ?: it.book) } }
                    // Carried on, nothing loaded: no landing to dip, no put-on to time ([CampFollower.adopted]).
                    if (adopted) follower.adopted()
                    // Its time to its first sound (findings fx6-F1 to F3).
                    if (!step.held && !adopted) sounding = scope.campSound(engine, follower, CampSeek.PUT_ON) { core.book.value.current?.items?.firstOrNull { it.uid == engine.loaded.getOrNull(engine.index) }?.song?.path == step.play.path }
                }
                step.seekTo != null && step.dip -> {
                    val index = engine.index
                    dip = scope.launch { campDipSeek(engine, index, step.seekTo) }
                }
                step.seekTo != null -> engine.seek(engine.index, step.seekTo)
            }
        }
        // A move held for its start: its time to be ready, on the song it goes to.
        moves.prepareFor?.let { path ->
            preparing?.cancel()
            preparing = scope.campPrepare(engine, follower) { core.book.value.current?.items?.firstOrNull { it.uid == engine.loaded.getOrNull(engine.index) }?.song?.path == path }
        }
        if (moves.rampUp) dip = scope.launch { campRamp({ engine.campGain = it }, up = true, CampFollower.DIP_IN_MS, engine.campGain) }
        if (step != null && source != null) {
            // The Camp's next song right after the song playing, and no other ([QueueBook.campNext]).
            if (step.play == null) {
                core.book.value.let { book -> book.current?.takeIf { it.from(source) && book.campNext(it.id, step.next) != null } }?.let { ours -> core.campWrite { book -> Switched(book.campNext(ours.id, step.next) ?: book, toRecent = false) } }
            }
            engine.campWaits = false
            val onQueueSong = core.book.value.current?.current?.uid == engine.loaded.getOrNull(engine.index)
            when {
                step.held -> Unit
                // A start (ss1): at full gain, as the player plays, no ramp left running (fx2 item 1).
                engine.campHolding && step.playing -> if (onQueueSong) {
                    dip?.cancel()
                    engine.campGain = 1f
                    engine.campHold(false)
                }
                else -> campPlay(step, engine.playWhenReady, onQueueSong)?.let(engine::setPlayWhenReady)
            }
        }
        engine.campWaits = moves.waits
        // A start let go to play: its time to its first sound (council round 4, fx6 item 1).
        if (holding && !engine.campHolding && engine.playWhenReady) {
            sounding?.cancel()
            sounding = scope.campSound(engine, follower)
        }
        camp.filling(step?.filling == true)
        step?.done?.let(camp.files::played)
        following(moves.following)
        // Awake too while it waits at a song's end for the timeline (council round 4, Fable P3-7, fx6 item 4), and while it
        // hosts and its player does not play (14.9, 16.3): each turn renews it.
        awake(engine.campHolding || engine.campWaits || hosting && !engine.isPlaying)
        return engine.playWhenReady
    }

    /**
     * The Camp over, or the player stopping (mid-dip, mid-fade or with a start waiting, too): the player as it plays outside a
     * Camp, the host's own move waiting ([waiting]) made now.
     */
    fun end(waiting: HostMove?) {
        dip?.cancel()
        fade?.cancel()
        preparing?.cancel()
        sounding?.cancel()
        engine.campWaits = false
        engine.campGain = 1f
        engine.setPauseAtEndOfItems(false)
        engine.campHold(false)
        awake(false)
        waiting?.let(make)
    }
}

/**
 * A Camp in the player (spec 2.7, lane A3; the machines are huddle/Camp.kt's). While a Camp is live the player plays
 * without Crossfade ([live], PlaybackService) at the Camp's speed ([speed], ExtrasDriver). A member, or a host the Camp was
 * handed to, follows its shared timeline every [CampFollower.STEP_MS] in the Camp's own queue ([SourceKind.CAMP], filled by
 * [QueueBook.playAlong]), at the output's "My speaker is late" ([app.lyrify.settings.CampSettings.lateMs]). A Pause or Play
 * the user made (never one the Camp made) is a personal one ([app.lyrify.huddle.Camp.paused]); a member who plays another
 * queue steps out. The host's own queue tells the Camp each song, seek and queue change. As the Camp's [CampPlayer] it
 * reads what plays and finds copies by their audio's hash ([ContentHasher.full], kept by path, size and change time),
 * each song a favourite of this phone's or not (the Camp queue's hearts).
 */
class CampPart : ServicePart, CampPlayer {
    private var scope: CoroutineScope? = null
    private var onStop: () -> Unit = {}

    /** The follower loop's dispatcher ([CampFront]), while the player runs. */
    private var front: CampFront? = null
    private lateinit var service: PlaybackService
    private lateinit var session: MediaLibraryService.MediaLibrarySession
    private lateinit var core: PlayerCore
    private lateinit var library: StateFlow<LibraryState>

    private val hasher = ContentHasher()

    /** The live Camp's follower: its leads, measured as the player follows, place the host's own queue too ([jump]). */
    private val follower = CampFollower(System::nanoTime)

    /** Each song's audio hash by its path, size and change time: a file is read once while the player runs. */
    private val hashes = HashMap<Triple<String, Long, Long?>, String>()

    /** The title index of the library it was made from ([SongMatcher.nearest]). */
    @Volatile
    private var matcher: Pair<Library, SongMatcher>? = null

    /**
     * The live Camp's loop turns ([CampTurns], the host's own move waiting for its start among them; ss1), and the number of
     * the host's last move. Not the Camp's own move back to its place ([jump], [campJump]: the song it goes to), nor the move
     * this part makes at its start ([moving]). On the main thread.
     */
    private var turns: CampTurns? = null
    private var moveCount = 0L

    /** "My speaker is late" for the output now ([app.lyrify.settings.CampSettings.lateMs]), while the player runs. */
    private var lateMs: () -> Long = { 0 }
    private var campJump: Long? = null
    private var moving = false

    override fun start(service: PlaybackService, session: MediaLibraryService.MediaLibrarySession) {
        this.service = service
        this.session = session
        core = PlayerGraph.core(service)
        library = LibraryGraph.repository(service).state
        val scope = partScope().also { this.scope = it }
        val camp = HuddleGraph.camp(service)
        val engine = service.playbackEngine
        val settings = Lyrify.settings(service).settings.stateIn(scope, SharingStarted.Eagerly, Settings())
        val output = LiveEq.of(service).output
        lateMs = { settings.value.camp.lateMs[output.value.id]?.toLong() ?: 0 }
        // Awake while a start holds the player (fx3 item 7), Wi-Fi too (16.3): one wake lock, its time renewed each turn, let
        // go once it plays. A Wi-Fi lock that cannot be taken is left out; the wake lock still holds.
        val holdAwake = service.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KJB:camp-start").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        var wifi = runCatching { service.getSystemService(WifiManager::class.java)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "KJB:camp")?.apply { setReferenceCounted(false) } }.getOrNull()
        val awake: (Boolean) -> Unit = { on ->
            if (on) {
                holdAwake.acquire(HOLD_AWAKE_MS)
                runCatching { wifi?.acquire() }.onFailure { wifi = null }
            } else {
                if (holdAwake.isHeld) holdAwake.release()
                wifi?.takeIf { it.isHeld }?.release()
            }
        }
        val hostMoved = { if (camp.view.value.let { it.phase == CampPhase.HOSTING && it.ownQueue }) scope.launch { camp.changed() } }
        // The player moved by itself or as asked (a song started, it played or stopped, it ended): the follower steps at once.
        val stirred = MutableStateFlow(0L)
        // The host's own move, made now ([HostMove], the part's own at its start): its player goes there, a held one
        // silent, no fade by hand that would bring the song going out back; a song gone from its queue meanwhile, nowhere.
        val make: (HostMove) -> Unit = { move ->
            moving = true
            try {
                engine.loaded.indexOf(move.uid).takeIf { it >= 0 }?.let { engine.seek(it, move.positionMs) }
            } finally {
                moving = false
            }
        }
        val listener = object : EngineListener {
            override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                hostMoved()
                stirred.value++
            }

            override fun onSeeked(fromMs: Long, toMs: Long) {
                hostMoved()
            }

            override fun onPlayingChanged(playing: Boolean) {
                // A host's music moving again (a song loaded, a stall over): its state goes from where it is now.
                if (playing) {
                    follower.ready()
                    hostMoved()
                }
                stirred.value++
            }

            override fun onEnded() {
                stirred.value++
            }
        }
        engine.addListener(listener)
        // The output moved: the player's place settles on the new route before the follower reads it. A device in or out
        // at once (the equalizer's output follows it later, and one key holds every wired output), and a move in the
        // phone's output switcher by the equalizer's output. Registering tells every device there as added: no Camp
        // follows yet then.
        scope.launch { output.drop(1).collect { follower.rerouted() } }
        val audio = service.getSystemService(AudioManager::class.java)
        val devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = follower.rerouted()

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = follower.rerouted()
        }
        audio.registerAudioDeviceCallback(devices, Handler(Looper.getMainLooper()))
        // The host's queue changed after the song playing: the Camp's next songs; and the follower steps at once, so a move
        // waiting whose song left goes to the one after it now, its read not held back till the next step (fx5's finding, fx6).
        scope.launch {
            // Its source too: a member's copy made its own ([campSplit]) is off the Camp at once, before a Rejoin's turn.
            core.book.map { book -> book.current?.let { queue -> Triple(queue.id, queue.source, queue.items.drop(queue.index).take(Messages.CAMP_NEXT_MAX + 1).map { it.song.path }) } }
                .distinctUntilChanged().drop(1).collect {
                    hostMoved()
                    stirred.value++
                }
        }
        // The live Camp's id: only its own queue keeps the Camp's order (Shuffle, Keep this mood).
        scope.launch { camp.view.map { view -> view.campId?.takeIf { view.phase in LIVE } }.distinctUntilChanged().collect { _liveCamp.value = it } }
        // What a turn of the loop asks of the Camp.
        val side = object : CampSide {
            override suspend fun played() = camp.played()

            override suspend fun paused() = camp.paused()


            override suspend fun stepOut(why: StepOut) = camp.stepOut(why)

            override fun filling(on: Boolean) = camp.filling(on)

            override val files: CampFiles get() = camp.files

            override suspend fun decoded(hash: String, durationMs: Long) = camp.decoded(hash, durationMs)

            override fun prepares(ms: Long, seekMs: Long) = camp.prepares(ms, seekMs)
        }
        // The follower, woken off the main thread and stepping ahead of the UI work queued there (mt1).
        val front = CampFront(Handler.createAsync(service.mainLooper), Handler(HandlerThread("camp-wake").apply { start() }.looper)).also { this.front = it }
        scope.launch(front) {
            camp.view.map { it.phase in LIVE }.distinctUntilChanged().collectLatest { on ->
                _live.value = on
                if (!on) {
                    _speed.value = null
                    _following.value = false
                    return@collectLatest
                }
                val hands = CampHands(engine, core, side, follower, this@launch, { campCrossfadeMs(settings.value.audio.crossfadeSeconds) }, make, awake, { _speed.value = it }) { _following.value = it }
                val turns = CampTurns(follower, camp.files, ::fillerFor, engine.playWhenReady) { _waiting.value = it }.also { this@CampPart.turns = it }
                // A move of the host's own player to the Camp's music while its Camp plays (ss1): it waits for its start
                // ([HostMove]), the music fading out meanwhile, never a sound of it before then. Not the Camp's own jump back,
                // nor this part's own move.
                engine.campMoves = { uid, positionMs ->
                    val jumped = uid == campJump
                    campJump = null
                    // The song playing taken out of the queue: the queue's move off it to one of its songs.
                    val left = uid in engine.loaded && core.book.value.current?.items?.none { it.uid == engine.loaded.getOrNull(engine.index) } == true
                    // Only a move to the Camp's music (council round 4, P1): its state could never name a podcast, a book's
                    // part or a file not in the library, so its start would never come; those move at once, as in 4.3.
                    val music = core.book.value.current?.let { queue -> ready()?.let { lib -> campMusic(queue, lib, uid) } } != null
                    (!jumped && !moving && music && turns.takes(camp.view.value, uid, positionMs, engine.playWhenReady, left) { ++moveCount }).also { takes ->
                        if (takes) {
                            hostMoved()
                            stirred.value++
                        }
                    }
                }
                try {
                    while (true) {
                        val view = camp.view.value
                        // The start first: its lock may wait on a state going out, and the clock and the player are read
                        // after it, never that much old (council round 4).
                        val startMs = turns.hostMove?.let { camp.startOf(it.number) }
                        val moves = turns.turn(view, camp.serverNow(), lateMs(), hands.now(), startMs)
                        turns.applied(hands.apply(moves, view.phase == CampPhase.HOSTING))
                        // The next turn, or at once when the Camp's state changes (a host's state, a member's own control),
                        // a Camp song is found here, or the player moved.
                        withTimeoutOrNull(moves.wakeMs) { merge(camp.view.filter { campWakes(view, it) }, stirred.drop(1)).first() }
                    }
                } finally {
                    // The Camp over, or the player stopping, mid-dip, mid-fade or with a start waiting: it plays as it is, the
                    // host's own move made now.
                    engine.campMoves = null
                    hands.end(turns.letGo())
                    this@CampPart.turns = null
                }
            }
        }
        camp.attach(this)
        onStop = {
            audio.unregisterAudioDeviceCallback(devices)
            camp.attach(null)
            _live.value = false
            _liveCamp.value = null
            _speed.value = null
            _following.value = false
        }
    }

    override fun stop() {
        onStop()
        scope?.cancel()
        scope = null
        // After the cancel: a step woken meanwhile ends here, before the service releases the player.
        front?.close()
        front = null
    }

    override suspend fun playing(): CampNow? {
        val lib = ready() ?: return null
        // When the place was read (the Camp's clock since boot) and whether the player waits for data: the hashes below
        // take a while (camp-sync-audit.md 6), and a stalled host sends the timeline (7).
        var readMs = 0L
        var buffering = false
        var held = false
        var decodedMs = 0L
        var move: Long? = null
        var moveUid: Long? = null
        var around = emptyList<Pair<CardSong, SongRef>>()
        var aroundAt = 0
        var away = false
        val (song, next, place) = withContext(Dispatchers.Main.immediate) {
            val queue = core.book.value.current ?: return@withContext null
            // The host's own move waiting for its start (ss1): its song and its place then, as the Camp starts it. Playing,
            // the place its speaker sounds now, "My speaker is late" behind the player's (council round 4, Opus P2).
            val waiting = turns?.waitingIn(queue)
            val playingAt = waiting?.let { pending -> queue.items.indexOfFirst { it.uid == pending.uid }.takeIf { it >= 0 } } ?: queue.index
            val at = campStart(queue, lib, playingAt) ?: return@withContext null
            away = at != playingAt
            val item = queue.items[at]
            val song = campMusic(queue, lib, item.uid) ?: return@withContext null
            val engine = service.playbackEngine
            val positionMs = when {
                away -> 0
                waiting?.uid == item.uid -> waiting.positionMs
                engine.loaded.getOrNull(engine.index) == item.uid -> (engine.positionMs - if (engine.isPlaying) lateMs() else 0).coerceAtLeast(0)
                else -> queue.positionMs
            }
            readMs = SystemClock.elapsedRealtime()
            buffering = engine.playbackState == Player.STATE_BUFFERING
            move = waiting?.takeIf { it.uid == item.uid }?.number
            moveUid = waiting?.takeIf { it.uid == item.uid }?.uid
            held = engine.suppression != Player.PLAYBACK_SUPPRESSION_REASON_NONE
            if (engine.loaded.getOrNull(engine.index) == item.uid) decodedMs = engine.durationMs
            val next = queue.items.drop(at + 1).mapNotNull { lib.song(it.song.path) }.filter(::music).take(Messages.CAMP_NEXT_MAX)
            val music = queue.items.mapNotNull { queued -> lib.song(queued.song.path)?.takeIf(::music)?.let { queued.uid to it } }
            val mine = music.indexOfFirst { it.first == item.uid }
            val from = (mine - Timeline.CAMP_BEFORE_MAX).coerceAtLeast(0)
            around = music.drop(from).take(Timeline.CAMP_QUEUE_MAX).map { Messages.song(it.second) to it.second.ref }
            aroundAt = mine - from
            Triple(song, next, positionMs to (engine.playWhenReady || away))
        } ?: return null
        val hash = hashOf(song) ?: return null
        // This phone's favourites among them: the hearts in the Camp queue.
        val favourites = LibraryGraph.favourites(service).songs.first().mapTo(HashSet()) { it.path }
        return CampNow(campCard(song, decodedMs), hash, place.first, place.second, next.mapNotNull { s -> hashOf(s)?.let { CampSong(Messages.song(s), it, favourite = s.path in favourites) } }, readMs, buffering, song.path in favourites, move, held, moveUid, around, aroundAt, away)
    }

    override fun waitingMove(): Pair<Long, Long?>? = _waiting.value?.let { it.number to it.uid }

    override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> {
        if (!Lyrify.settings(service).settings.first().suggestions.autoplay) return emptyList()
        val lib = ready() ?: return emptyList()
        return SuggestionsGraph.suggestions(service).autoplay(songs.mapNotNull { lib.song(it.path) }, songs.mapTo(HashSet()) { it.path }).map { Messages.song(it.song) to it.song.ref }
    }

    override suspend fun copy(song: CardSong, hash: String): CampCopy? {
        val lib = ready() ?: return null
        // Of copies alike, the one in the kjb folder wins (items 105 and 139), as on a friend's card.
        val made = matcher?.takeIf { it.first === lib } ?: (lib to SongMatcher(lib.songs) { SongFiles.inKjbFolder(it.path) }).also { matcher = it }
        val near = made.second.nearest(song.title, song.artist.orEmpty(), song.durationMs) ?: return CampCopy()
        return if (hashOf(near) == hash) CampCopy(same = near.ref) else CampCopy(other = near.ref)
    }

    override suspend fun campSong(song: SongRef): CampSong? {
        val found = ready()?.song(song.path) ?: return null
        return CampSong(Messages.song(found), hashOf(found) ?: return null, favourite = LibraryGraph.favourites(service).songs.first().any { it.path == found.path })
    }

    override fun control(action: CampAction, positionMs: Long?) {
        scope?.launch {
            val player = session.player
            when (action) {
                CampAction.PLAY -> {
                    turns?.let { campResume(service.playbackEngine, it, HuddleGraph.camp(service).view.value) { ++moveCount } }
                    player.play()
                }
                CampAction.PAUSE -> player.pause()
                CampAction.NEXT -> player.seekToNext()
                CampAction.PREVIOUS -> player.seekToPrevious()
                CampAction.SEEK -> positionMs?.let { player.seekTo(it) }
            }
        }
    }

    override fun playNext(songs: List<SongRef>, play: Boolean) {
        scope?.launch {
            PlayerGraph.connection(service).playNext(songs)
            // The Camp's timeline ran out (cs1 item 12): the first of them that is music plays in this queue, unless the
            // player plays something; never as a book's part, which would leave the queue. At the Camp's start, held till
            // then, as Resume for everyone (fx4, fx2-F2).
            if (!play || service.playbackEngine.playWhenReady) return@launch
            val lib = ready() ?: return@launch
            val first = songs.firstOrNull { song -> lib.song(song.path)?.let(::music) == true } ?: return@launch
            core.campWrite(Move.PICK) { book -> book.current?.let { queue -> queue.items.indexOfFirst { it.song.path == first.path }.takeIf { it >= 0 }?.let { book.jump(queue.id, it, core.now()) } } }
            turns?.let { campResume(service.playbackEngine, it, HuddleGraph.camp(service).view.value) { ++moveCount } }
            session.player.play()
        }
    }

    override fun endWith(songs: List<SongRef>) {
        scope?.launch { PlayerGraph.connection(service).playNext(campPlaysOn(songs, core.book.value.current?.current?.song?.path)) }
    }

    override fun keep(campId: String, hostName: String, songs: List<SongRef>) {
        scope?.launch { core.campWrite { Switched(it.campLeft(songs, QueueSource(SourceKind.CAMP, campId, hostName), core.now()), toRecent = false) } }
    }

    override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) {
        scope?.launch {
            val lib = ready() ?: return@launch
            core.campWrite(Move.PICK) { book ->
                // Only onto the Camp's song, by its hash as the host's states read it (each song's read once, [hashOf]).
                book.current?.let { queue -> campRejoinAt(queue, ahead, hash, pausedOn) { item -> lib.song(item.song.path)?.let { song -> synchronized(hashes) { hashes[Triple(song.path, song.sizeBytes, song.modifiedAt)] } } }?.let { queue to it } }?.let { (queue, at) ->
                    // The Camp's own move back to its place: never one of the host's that waits for a start (ss1).
                    campJump = queue.items[at].uid
                    book.jump(queue.id, at, core.now()).let { it.copy(book = it.book.place(at, campRejoinMs(follower, at - queue.index, positionMs, lateMs()))) }
                }
            }
        }
    }

    override fun pick(hash: String, nth: Int) {
        scope?.launch {
            val lib = ready() ?: return@launch
            val queue = core.book.value.current ?: return@launch
            val uid = picked(queue, lib::song, ::hashOf, hash, nth) ?: return@launch
            // Found by its uid in the queue as it is once the hashes are read, as the host's own tap on its row finds it.
            val at = core.book.value.current?.takeIf { it.id == queue.id }?.items?.indexOfFirst { it.uid == uid }?.takeIf { it >= 0 } ?: return@launch
            PlayerGraph.connection(service).jump(queue.id, at)
        }
    }

    /**
     * A filler for a Camp's [song] not here yet, [left] ms of it to go: of this phone's music, near the Camp's genres;
     * never the song at [except] (the filler that just ended).
     */
    private fun fillerFor(song: CardSong, left: Long, view: CampView, except: String?): SongRef? {
        val lib = (library.value as? LibraryState.Ready)?.library ?: return null
        val genres = view.copies.values.mapNotNullTo(HashSet()) { lib.song(it.path)?.genre }
        return filler(song, left, lib.songs.filter { lib.bookOf(it.path) == null && it.path != except }, genres)?.ref
    }

    /** The library once it is read. */
    private fun ready(): Library? = (library.value as? LibraryState.Ready)?.library

    /** The audio's hash of [song] ([ContentHasher.full]), read off the main thread once per file as it is; null when it cannot be read. */
    private suspend fun hashOf(song: Song): String? = withContext(Dispatchers.IO) {
        val key = Triple(song.path, song.sizeBytes, song.modifiedAt)
        synchronized(hashes) { hashes[key] } ?: hasher.full(AudioFile(id = song.ref.mediaStoreId ?: 0, path = song.path, displayName = song.fileName, title = song.title, durationMs = song.durationMs, size = song.sizeBytes))
            ?.also { synchronized(hashes) { hashes[key] = it } }
    }

    companion object {
        private fun music(song: Song): Boolean = !song.isAudiobook && !song.isPodcast

        /**
         * The library's song of [queue]'s item [uid] when it is the Camp's: music in [lib], not a book's part
         * ([playsAsBook]); null for anything else (a podcast, an audiobook, an opened file, a song gone). What a host's state
         * names ([playing]), and the only move of the host's own its Camp takes (council round 4, P1).
         */
        internal fun campMusic(queue: Queue, lib: Library, uid: Long): Song? =
            queue.items.firstOrNull { it.uid == uid }?.takeUnless { playsAsBook(queue, lib, uid) }?.let { lib.song(it.song.path) }?.takeIf(::music)

        /** The index of [queue]'s item a Camp starts at from [at]: that one when it is music, else the next music after it (5.1: a podcast or a book plays); null for none. */
        internal fun campStart(queue: Queue, lib: Library, at: Int): Int? = (at until queue.items.size).firstOrNull { campMusic(queue, lib, queue.items[it].uid) != null }

        /** A Camp's [songs] its host plays on with at End past the one at [playing], the player's song: it ran on into it at a song's end. */
        internal fun campPlaysOn(songs: List<SongRef>, playing: String?): List<SongRef> = songs.drop(songs.indexOfFirst { it.path == playing } + 1)

        /**
         * The uid of [queue]'s next song of [hash] with [nth] more of it after it (pk1), among its next songs as the Camp's
         * state names them ([playing]): of [song]'s, by path, the music after the song playing, the first
         * [Messages.CAMP_NEXT_MAX]; null for none. Apart from the player, for tests.
         */
        internal suspend fun picked(queue: Queue, song: (String) -> Song?, hashOf: suspend (Song) -> String?, hash: String, nth: Int): Long? =
            queue.items.drop(queue.index + 1).mapNotNull { item -> song(item.song.path)?.takeIf(::music)?.let { item to it } }.take(Messages.CAMP_NEXT_MAX)
                .filter { (_, next) -> hashOf(next) == hash }.asReversed().getOrNull(nth)?.first?.uid

        private val LIVE = setOf(CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT, CampPhase.HOSTING)

        private val _live = MutableStateFlow(false)

        /** A Camp is live: the player plays without Crossfade (spec 2.7, PlaybackService). */
        val live: StateFlow<Boolean> = _live.asStateFlow()

        private val _liveCamp = MutableStateFlow<String?>(null)

        /** The live Camp's id, null outside one: its own queue keeps the Camp's order ([QueueBook.toggleShuffle]). */
        val liveCamp: StateFlow<String?> = _liveCamp.asStateFlow()

        private val _speed = MutableStateFlow<Speed?>(null)

        /** The speed a live Camp plays at: 1, or the drift loop's; null outside one (ExtrasDriver's campSpeed). */
        val speed: StateFlow<Speed?> = _speed.asStateFlow()

        private val _following = MutableStateFlow(false)

        private val _waiting = MutableStateFlow<HostMove?>(null)

        /**
         * The host's own move waiting for its start in a live Camp (ss1; null for none): the session shows its song and place
         * till then, and a Next or Previous goes on from it (fx3 item 2).
         */
        val waiting: StateFlow<HostMove?> = _waiting.asStateFlow()

        /** A live Camp's follower drives the player: a song that fails is left to it ([afterError]). */
        val following: StateFlow<Boolean> = _following.asStateFlow()
    }
}

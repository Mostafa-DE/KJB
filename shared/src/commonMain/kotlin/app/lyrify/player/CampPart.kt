@file:kotlin.jvm.JvmName("CampPartShared")

package app.lyrify.player

import app.lyrify.books.playsAsBook
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAt
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSeek
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SPEED_FROM_MS
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.campPlace
import app.lyrify.huddle.filler
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whether a controller's moves on this phone (the notification, a headset, the car) are its Camp's taps (5.3): a host that
 * follows its Timeline, paused just for itself too (18.14); never its own music, nor a host on its own queue, whose player
 * leads.
 */
fun campIntents(view: CampView): Boolean = view.phase == CampPhase.HOSTING && !view.ownQueue && view.away != StepOut.OWN

/**
 * Where a seek on this phone's player goes on the Camp's timeline ([state] at [serverNow]): as far from the Camp's place
 * now as [toMs] is from [fromMs], this phone's own place (paused just for itself it stands still, filling in it plays
 * another song), and within the Camp's song. Null while the Camp has no song.
 */
fun campSeek(state: Message.CampState, serverNow: Long, fromMs: Long, toMs: Long): Long? =
    campPlace(state, serverNow)?.let { place -> (place.positionMs + toMs - fromMs).coerceIn(0, place.song.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE) }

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
fun campEnded(state: PlayerState, atItemEnd: Boolean, playWhenReady: Boolean, pausedFor: PausedBy, positionMs: Long, durationMs: Long): Boolean =
    state == PlayerState.ENDED || atItemEnd || !playWhenReady && pausedFor == PausedBy.CAMP && durationMs > 0 && positionMs >= durationMs

/**
 * [song] as a host's Camp state names it: as long as its player decoded it ([decodedMs]; 0 or less when not known yet), not
 * as the library says, so every phone, 4.2's too, moves on to the next song where the host's player does (cs1 item 4).
 */
fun campCard(song: Song, decodedMs: Long): CardSong = Messages.song(song).let { if (decodedMs > 0) it.copy(durationMs = decodedMs) else it }

/** Whether [song] is a Camp's kind: no audiobook and no podcast. */
fun music(song: Song): Boolean = !song.isAudiobook && !song.isPodcast

/**
 * The library's song of [queue]'s item [uid] when it is the Camp's: music in [lib], not a book's part
 * ([playsAsBook]); null for anything else (a podcast, an audiobook, an opened file, a song gone). What a host's state
 * names ([app.lyrify.huddle.CampPlayer.playing]), and the only move of the host's own its Camp takes (council round 4, P1).
 */
fun campMusic(queue: Queue, lib: Library, uid: Long): Song? =
    queue.items.firstOrNull { it.uid == uid }?.takeUnless { playsAsBook(queue, lib, uid) }?.let { lib.song(it.song.path) }?.takeIf(::music)

/** The index of [queue]'s item a Camp starts at from [at]: that one when it is music, else the next music after it (5.1: a podcast or a book plays); null for none. */
fun campStart(queue: Queue, lib: Library, at: Int): Int? = (at until queue.items.size).firstOrNull { campMusic(queue, lib, queue.items[it].uid) != null }

/** A Camp's [songs] its host plays on with at End past the one at [playing], the player's song: it ran on into it at a song's end. */
fun campPlaysOn(songs: List<SongRef>, playing: String?): List<SongRef> = songs.drop(songs.indexOfFirst { it.path == playing } + 1)

/**
 * The uid of [queue]'s next song of [hash] with [nth] more of it after it (pk1), among its next songs as the Camp's
 * state names them ([app.lyrify.huddle.CampPlayer.playing]): of [song]'s, by path, the music after the song playing, the first
 * [Messages.CAMP_NEXT_MAX]; null for none. Apart from the player, for tests.
 */
suspend fun picked(queue: Queue, song: (String) -> Song?, hashOf: suspend (Song) -> String?, hash: String, nth: Int): Long? =
    queue.items.drop(queue.index + 1).mapNotNull { item -> song(item.song.path)?.takeIf(::music)?.let { item to it } }.take(Messages.CAMP_NEXT_MAX)
        .filter { (_, next) -> hashOf(next) == hash }.asReversed().getOrNull(nth)?.first?.uid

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
const val DIP_LOOK_MS: Long = 10

/** Who paused a following phone's player ([pausedBy]). */
enum class PausedBy { CAMP, PHONE, USER }

/** A following phone's player's state, as [playerState] reads Media3's in the app. */
enum class PlayerState { IDLE, BUFFERING, READY, ENDED }

/**
 * The Camp as CampPart's loop does what a turn asks of it ([CampHands], [CampCall]; [app.lyrify.huddle.Camp], a fake in
 * tests): the player's Play, the user's own Pause, a queue that ran out, a step out, other music filling in for the Camp's
 * song, the Camp's song files, a handed-over host's song as long as its player decoded it (cs2 item 1), and this phone's
 * time from a move to its sound (ss1), and from a seek in the song playing to it (sync441); and whether this phone, hosting,
 * chose the song at a path itself.
 */
interface CampSide {
    suspend fun played()

    suspend fun paused()

    suspend fun stepOut(why: StepOut): Boolean

    fun filling(on: Boolean)

    val files: CampFiles

    suspend fun decoded(hash: String, durationMs: Long)

    fun prepares(ms: Long, seekMs: Long)

    fun chose(path: String): Boolean
}

/**
 * What a turn of a live Camp's loop asks of the Camp ([CampMoves.calls]): Play, the user's own Pause, a queue run out, a
 * step out to their own music, or away for a call (no Pause of theirs: the empty Camp's 15 minutes do not count it).
 */
enum class CampCall { PLAYED, PAUSED, STEP_OUT_OWN, STEP_OUT_HELD }

/**
 * A following phone's player as one turn of a live Camp's loop reads it ([CampTurns.turn]; [CampHands.now] in the app, a
 * fake in tests and the Camp simulation): asked to play or not ([playWhenReady]) and who paused it last
 * ([pausedFor]); a Pause that came while it waited at a song's end ([waitPause], cs1 item 19); held by the phone
 * ([suppressed]); playing, [buffering], its place, speed and decoded length, at its song's end by itself ([ended],
 * [campEnded]); the queue playing ([queue]), the uid of the song it is on ([uid]) and of the one it goes on to ([nextUid]);
 * the Camp's gain ([gain]) and whether a dip or a ramp of it is under way ([dipping]); held for a start ([holding],
 * [CrossfadeEngine.campHolding]).
 */
data class CampPlayerNow(
    val playWhenReady: Boolean,
    val pausedFor: PausedBy,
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
     * placed it ([CampFollower.placing]), so that Play is never heard at the old place (cs1 item 14), but while the Camp's
     * song cannot play here: what plays then is heard.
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
        val by = if (now.waitPause) PausedBy.USER else if (wants != wanted && !wants && !held) now.pausedFor else null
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
                val seekTo = step.seekTo
                when {
                    step.fadeOutMs != null -> fadeOutMs = step.fadeOutMs
                    // Made now: silent and held for its start, its time to be ready measured; or as it is, or at the live place.
                    seekTo != null -> {
                        make = move.copy(positionMs = seekTo)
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
        // Back in the timeline: the follower places the player at its next step that finds the Camp's song playable here.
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
 * A following phone's player as a live Camp's loop drives it ([CampDriver]): the player [now], a turn's moves [apply]d in
 * their order, this phone hosting or not, its playWhenReady after them, whether it is [playing] after them, and [end] once
 * the Camp ends or the loop stops, the host's own move waiting made then. [CampHands] in the app.
 *
 * What a port owes the loop, on the iPhone as on Android:
 * - [now] takes the wait pause: a Pause noted while the player waited at a song's end is told once
 *   ([CampPlayerNow.waitPause]).
 * - A player suppressed (a call) for [SUPPRESS_LIMIT_MS] reads as paused by the phone ([PausedBy.PHONE]), as Media3 does.
 * - [apply] keeps CampHands.apply's order: a pause before the gain comes back from a fade or a dip; the hold before the
 *   host's own move is made and its release after it; a start let go only on the Camp's queue song.
 * - A song put on for a player not asked to play yet reads as [CampPlayerNow.buffering] while it loads: else a filler is no
 *   song to wait for, and the gain comes back up before the first note.
 */
interface FollowPort {
    fun now(): CampPlayerNow

    /**
     * Whether the player sounds now, read again after [apply]; unlike [now], it leaves the wait pause to be taken. A seek or
     * a song put on in [apply] reads as not playing while it buffers (AVPlayer's waiting to play too), so the phone [holds]
     * till the turn after it sounds.
     */
    val playing: Boolean

    fun apply(moves: CampMoves, hosting: Boolean): Boolean

    fun end(waiting: HostMove?)

    companion object {
        /** How long a player stays suppressed (a call) before it counts as paused by the phone (Media3 1.11.1, F-M1). */
        const val SUPPRESS_LIMIT_MS: Long = 600_000
    }
}

/**
 * A live Camp's follower loop over [port] ([run]): [turns] decides each turn from [camp]'s view and clock, the output's "My
 * speaker is late" ([lateMs]) and the player now, and the next turn comes a [CampMoves.wakeMs] on, or at once as the Camp's
 * view wakes it ([campWakes]) or the player moved. And whether the phone [holds] with its Camp, kept running in the
 * background with a silent player (state table S3h), up to [HOLD_CAP_MS] of that time on [bootMs] (F-25).
 */
class CampDriver(
    private val camp: Camp,
    private val turns: CampTurns,
    private val port: FollowPort,
    private val lateMs: () -> Long,
    private val bootMs: () -> Long,
) {
    /** Whether the player sounds after the last turn's moves ([FollowPort.playing]). */
    private var playing = false
    private var front = true

    /**
     * Since when ([bootMs]) the phone is held in the background, hosting or not ([hosting]); and whether the cap was reached
     * since it was last in front or played (the latch).
     */
    private var heldSince: Long? = null
    private var hosting = false
    private var latched = false

    /** Rule D after a host's cap ([capped]): its step 0, which the front stops, then its hand-over. */
    private var ruleD: Job? = null

    /**
     * The Camp live on this phone ([Camp.LIVE]) and its player silent after the last turn's moves: held at a start, a song's
     * end, a Pause, or a timeline run dry (S3h).
     */
    val holds: Boolean get() = camp.view.value.phase in Camp.LIVE && !playing

    /** Held in the background now (S3h): it [holds] away from the front, and its last hold there did not reach the cap. */
    val held: Boolean get() = !front && holds && !latched

    /** The phone left the front ([on] false, E11) or came back to it (E12): back in front, a hold's cap starts over. */
    fun front(on: Boolean) {
        front = on
        if (on) {
            heldSince = null
            latched = false
            ruleD?.cancel()
        }
    }

    /**
     * Back from a suspension (F-26), told next to [Camp.resumed] or seen by [run] itself: a hold starts over, as time
     * suspended is not held (F-25). A cap reached stays reached: only the front or a play holds again.
     */
    fun resumed() {
        heldSince = null
    }

    /** The loop, while the Camp is live: cancelled, the player plays as outside a Camp, the host's own move waiting made now. */
    suspend fun run(stirred: StateFlow<Long>) {
        try {
            coroutineScope {
                while (true) {
                    val view = camp.view.value
                    // The start first: its lock may wait on a state going out, and the clock and the player are read after it,
                    // never that much old (council round 4).
                    val startMs = turns.hostMove?.let { camp.startOf(it.number) }
                    val moves = turns.turn(view, camp.serverNow(), lateMs(), port.now(), startMs)
                    turns.applied(port.apply(moves, view.phase == CampPhase.HOSTING))
                    // As the moves left it: a hold or a pause they made is the wait's (E11 reads holds then).
                    playing = port.playing
                    capped()
                    // The next turn, or at once when the Camp's state changes (a host's state, a member's own control), a Camp
                    // song is found here, or the player moved.
                    val waited = bootMs()
                    withTimeoutOrNull(moves.wakeMs) { merge(camp.view.filter { campWakes(view, it) }, stirred.drop(1)).first() }
                    // Woken this late, it was suspended in the wait (F-26): a resume, whether the platform's [resumed] came first or not.
                    if (camp.resumeGapMs?.let { bootMs() - waited - moves.wakeMs >= it } == true) resumed()
                }
            }
        } finally {
            port.end(turns.letGo())
        }
    }

    /**
     * The hold's cap, after the turn: [HOLD_CAP_MS] held in the background, counted from when it was held there, or from a
     * role change (a member made host never inherits a spent cap). A member leaves then (LEAVE), so it never stays listed
     * as a first member nobody can wake; a host idle at the cap (silent for everyone, or nobody listening now) reads again
     * the longer of [Camp.HEARTBEAT_MS] and [Camp.HASH_STUCK_MS] after a state post since the cap reached the server
     * ([Camp.reachedSince]), and ends its Camp here alone if none did by [Camp.GONE_MS] from the cap or its last kept read
     * (a member may host it by then, F-26); idle then, it ends its Camp, else hands it to
     * the member listening now once its member set stood [Camp.HEARTBEAT_MS], at most that from the cap or that read (Rule
     * D, state table 2c, step 0 and the cap row; the front stops it). Idle again in step 0, or live again as its hand-over
     * finds nobody, it starts over from that read. The phone is not held again till it is back in front or its player plays.
     */
    private suspend fun CoroutineScope.capped() {
        if (playing) latched = false
        val hostingNow = camp.view.value.phase == CampPhase.HOSTING
        val boot = bootMs()
        val since = heldSince?.takeIf { hostingNow == hosting } ?: boot
        heldSince = since.takeIf { held }
        hosting = hostingNow
        if (!held || boot - since < HOLD_CAP_MS) return
        latched = true
        heldSince = null
        if (!hostingNow) {
            withContext(NonCancellable) { camp.leave() }
            return
        }
        ruleD = launch {
            var from = boot
            while (true) {
                // Idle, it reads again once a state post sent since then reached the server and the longer of HEARTBEAT_MS and
                // HASH_STUCK_MS passed: members quiet to a host offline, on a line a leave shrank, or in a boundary wait (M1 to M3).
                if (camp.idleNow()) {
                    var gone = false
                    while (true) {
                        if (camp.view.value.phase != CampPhase.HOSTING) return@launch
                        val reached = camp.reachedSince(from)
                        if (reached != null && bootMs() - reached >= maxOf(Camp.HEARTBEAT_MS, Camp.HASH_STUCK_MS)) break
                        gone = reached == null && bootMs() - from >= Camp.GONE_MS
                        if (gone) break
                        delay(CampFollower.STEP_MS)
                    }
                    withContext(NonCancellable) { camp.end(whenIdle = !gone, local = gone) }
                    if (camp.view.value.phase != CampPhase.HOSTING) return@launch
                    from = bootMs()
                }
                var idle = false
                while (!idle) {
                    val wait = minOf(Camp.HEARTBEAT_MS - camp.membersSteadyMs(), from + Camp.HEARTBEAT_MS - bootMs())
                    if (wait <= 0) break
                    delay(minOf(wait, CampFollower.STEP_MS))
                    if (camp.view.value.phase != CampPhase.HOSTING) return@launch
                    idle = camp.idleNow()
                }
                if (!idle && withContext(NonCancellable) { camp.handOver() }) return@launch
                // Idle in step 0, or live again as its hand-over found nobody: Rule D again from here.
                if (camp.resumeGapMs == null || camp.view.value.let { it.phase != CampPhase.HOSTING || it.state?.ended == true || it.handing }) return@launch
                from = bootMs()
            }
        }
    }

    companion object {
        /** The most a phone holds with its Camp in the background (F-25; owner question Q7, 15 minutes as Camp.EMPTY_PAUSED_MS). */
        const val HOLD_CAP_MS: Long = 15 * 60_000
    }
}

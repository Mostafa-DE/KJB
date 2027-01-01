@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampSeek
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.campDip
import app.lyrify.huddle.campRamp
import app.lyrify.library.SongRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * A live Camp's hands on the iPhone's player, as Android's CampHands: a turn's moves done on the [engine] and the queues of
 * [core] in CampHands' order, what they ask of the Camp going to [camp]. The Camp's [play], its release run before the Play,
 * and [pause] go through the session; a [play] that answers false changed nothing, as the phone keeps the sound, and one that
 * starts in none of its tries pauses later, for the phone. It tells [follower] each time the player is heard after a move, so
 * its owner does not.
 * A move of the host's own ([CampMoves.make], [end]'s) is not made: every host follows its Timeline, so none comes. Nor is
 * a held song's time to be ready told ([CampMoves.prepareFor]): the graph never says when one is, so a put-on's load stands
 * for it, and till one was heard the follower's longest lead: early, unless a load takes longer than that.
 */
@HiddenFromObjC
class SlotFollow(
    private val engine: SlotEngine,
    private val core: PlayerCore,
    private val phone: PhoneStates,
    private val camp: CampSide,
    private val follower: CampFollower,
    private val scope: CoroutineScope,
    private val play: (release: () -> Unit) -> Boolean,
    private val pause: () -> Unit,
    private val speed: (Speed?) -> Unit,
    private val following: (Boolean) -> Unit,
    private val nowMs: () -> Long,
) : FollowPort {
    /** A catch-up seek's dip, or the gain coming back up, under way. */
    private var dip: Job? = null

    /** The fade out over a start's wait. */
    private var fade: Job? = null

    /** A move's time till it is heard, being measured. */
    private var sounding: Job? = null

    /** The song put on for a player not asked to play yet ([now]). */
    private var loading: String? = null

    private val uid: Long? get() = engine.loaded.getOrNull(engine.index)
    private val path: String? get() = uid.let { at -> core.book.value.current?.items?.firstOrNull { it.uid == at }?.song?.path }

    override fun now(): CampPlayerNow {
        val playWhenReady = engine.playWhenReady
        val pausedFor = if (engine.pausedAtEnd) PausedBy.CAMP else phone.pausedFor
        val playing = engine.isPlaying
        val positionMs = engine.positionMs
        val durationMs = engine.durationMs
        val state = if (playWhenReady && !playing && durationMs > 0 && positionMs >= durationMs) PlayerState.ENDED else PlayerState.READY
        val ended = campEnded(state, engine.atItemEnd, playWhenReady, pausedFor, positionMs, durationMs)
        return CampPlayerNow(
            playWhenReady = playWhenReady,
            pausedFor = pausedFor,
            waitPause = engine.takeWaitPause(),
            suppressed = phone.suppressed,
            playing = playing,
            // From its start till its first render; one that cannot be read has no length, and no start under way. And a song
            // put on, till it is asked to play, as Android's player loads one meanwhile: else a filler is no song to wait for,
            // and the gain comes back up before the first note.
            buffering = !playing && !ended && !engine.campHolding && !phone.suppressed && if (playWhenReady) durationMs > 0 else loading != null && loading == path,
            positionMs = positionMs,
            speed = engine.speed,
            durationMs = durationMs,
            ended = ended,
            queue = core.book.value.current,
            uid = uid,
            nextUid = engine.loaded.getOrNull(engine.index + 1),
            gain = engine.campGain,
            dipping = dip?.isActive == true,
            holding = engine.campHolding,
        )
    }

    override val playing: Boolean get() = engine.isPlaying

    override fun apply(moves: CampMoves, hosting: Boolean): Boolean {
        val holding = engine.campHolding
        // A start's first sound is no more to be timed once the player moves again.
        if (moves.hold == true || moves.step?.let { it.play != null || it.seekTo != null } == true) sounding?.cancel()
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
        val fadeOutMs = moves.fadeOutMs
        if (fadeOutMs != null) {
            if (fade?.isActive != true) fade = scope.launch { campRamp({ engine.campGain = it }, up = false, fadeOutMs, engine.campGain) }
        } else if (moves.cancelFade) {
            fade?.cancel()
        }
        // A pause goes before the gain comes back from a fade or a dip.
        if (moves.source != null && moves.step?.let { !it.held && campPlay(it, engine.playWhenReady, onQueueSong = false) == false } == true) pause()
        moves.gain?.let { engine.campGain = it }
        moves.hold?.let(::hold)
        val step = moves.step
        val source = moves.source
        val theirs = { song: SongRef -> !hosting || !camp.chose(song.path) }
        if (step != null && source != null) {
            // Before the queue's change: a song that cannot be read fails inside it, and is then the Camp's to go on from.
            if (moves.following) following(true)
            val song = step.play
            val seekTo = step.seekTo
            if (!step.playing) loading = null else if (song != null) loading = song.path.takeIf { !engine.playWhenReady }
            when {
                song != null -> {
                    // A host's own song playing already is carried on into the Camp's queue, never put on.
                    val adopts = hosting && !step.held && engine.isPlaying && core.book.value.current?.current?.let { it.song.path == song.path && it.uid == uid } == true
                    var adopted = false
                    // The Camp's next song in the same change, as a change of its own would take the place back.
                    core.campWrite(Move.PICK) { book -> ((if (adopts) book.adopt(source, core.now())?.also { adopted = true } else null) ?: book.playAlong(song, seekTo ?: 0, source, core.now())).let { it.copy(book = it.book.campNext(it.book.currentId!!, step.next, theirs) ?: it.book) } }
                    if (adopted) follower.adopted() else if (!step.held) sound(CampSeek.PUT_ON) { path == song.path }
                }
                seekTo != null && step.dip -> dip = scope.launch { dipSeek(seekTo) }
                seekTo != null -> engine.seek(engine.index, seekTo)
            }
        }
        if (moves.rampUp) dip = scope.launch { campRamp({ engine.campGain = it }, up = true, CampFollower.DIP_IN_MS, engine.campGain) }
        if (step != null && source != null) {
            if (step.play == null) {
                core.book.value.let { book -> book.current?.takeIf { it.from(source) && book.campNext(it.id, step.next, theirs) != null } }?.let { ours -> core.campWrite { book -> Switched(book.campNext(ours.id, step.next, theirs) ?: book, toRecent = false) } }
            }
            engine.campWaits = false
            val onQueueSong = core.book.value.current?.current?.uid == uid
            when {
                step.held -> Unit
                // A start: at full gain, no ramp left running.
                engine.campHolding && step.playing -> if (onQueueSong) {
                    dip?.cancel()
                    engine.campGain = 1f
                    hold(false)
                }
                else -> campPlay(step, engine.playWhenReady, onQueueSong)?.let {
                    // One the phone refuses to play is put on anew at the Camp's place, but for a filler, which has none.
                    if (!step.filling) loading = null
                    if (it) play {} else pause()
                }
            }
        }
        if (engine.playWhenReady) loading = null
        engine.campWaits = moves.waits
        if (engine.playWhenReady && !engine.campHolding && !engine.isHeard) {
            if (holding) sound(CampSeek.START) else if (sounding?.isActive != true) sound()
        }
        camp.filling(step?.filling == true)
        step?.done?.let(camp.files::played)
        following(moves.following)
        return engine.playWhenReady
    }

    override fun end(waiting: HostMove?) {
        dip?.cancel()
        fade?.cancel()
        sounding?.cancel()
        engine.campWaits = false
        engine.campGain = 1f
        engine.setPauseAtEndOfItems(false)
        hold(false)
        if (engine.campHolding) pause()
    }

    /**
     * All a start's hold asks of the player: begun, or let go to play. In a call it is let go to play once that is over.
     * One the phone refuses stays as it was, and a later turn asks again.
     */
    private fun hold(on: Boolean) {
        if (on == engine.campHolding) return
        if (!on && phone.suppressed) engine.campHold(false) else play { engine.campHold(on) }
    }

    /** None once the player went on to another song meanwhile. */
    private suspend fun dipSeek(toMs: Long) {
        val song = uid
        campDip({ engine.campGain = it }, { if (uid == song) engine.seek(engine.index, toMs) }, engine.campGain) {
            sound()
            sounding?.join()
        }
    }

    /**
     * Tells the follower when the player, [there], is heard after a move, and how long a start's or a put-on's ([timed]) took.
     * Nothing once it went to another song, paused or was held by the phone meanwhile.
     */
    private fun sound(timed: CampSeek? = null, there: () -> Boolean = { true }) {
        // A newer move takes none of this one's time.
        val move = follower.moves
        val from = nowMs()
        sounding?.cancel()
        sounding = scope.launch {
            withTimeoutOrNull(CampFollower.PREPARE_LOOK_MS) {
                while (!there()) delay(DIP_LOOK_MS)
                val song = uid
                val ready = nowMs()
                while (uid == song && !engine.playWhenReady) delay(DIP_LOOK_MS)
                val played = nowMs()
                while (uid == song && engine.playWhenReady && !phone.suppressed && !engine.isHeard) delay(DIP_LOOK_MS)
                if (uid != song || phone.suppressed || !engine.isHeard) return@withTimeoutOrNull
                follower.ready()
                val took = nowMs() - played
                // What a put-on's sound took over the speaker's own delay was its load.
                val loadMs = if (timed == CampSeek.PUT_ON) (took - engine.pathDelayMs).coerceAtLeast(0) else 0L
                timed?.let { follower.sounded(it, ready - from + loadMs, took - loadMs, move) }
            }
        }
    }
}

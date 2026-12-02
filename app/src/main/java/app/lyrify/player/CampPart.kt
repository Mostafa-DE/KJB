package app.lyrify.player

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
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampAt
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SongFiles
import app.lyrify.huddle.StepOut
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

/**
 * Who paused a following phone's player, by Media3's [reason] for it ([PlaybackEngine.playWhenReady] gone false,
 * [app.lyrify.audio.CrossfadeEngine.pausedFor]): the player itself at its song's end (it pauses there while it follows) is
 * the Camp's, which goes on; another app's sound ([PausedBy.PHONE]: music of its own, a call held too long) holds it in the
 * Camp, paused, till Play; anything else is the user's own Pause (a tap, a headset, a controller, the sleep timer,
 * headphones out), which steps them out ([app.lyrify.huddle.Camp.paused]).
 */
fun pausedBy(reason: Int): PausedBy = when (reason) {
    Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> PausedBy.CAMP
    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS, Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> PausedBy.PHONE
    else -> PausedBy.USER
}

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
 * meanwhile (cs1 item 5).
 */
suspend fun campDipSeek(engine: CrossfadeEngine, index: Int, toMs: Long) {
    campDip({ engine.campGain = it }, { if (engine.index == index) engine.seek(index, toMs) }, engine.campGain) {
        delay(DIP_LOOK_MS)
        while (!engine.isPlaying) delay(DIP_LOOK_MS)
    }
}

/** A dip looks this often whether the player plays again after its seek. */
private const val DIP_LOOK_MS: Long = 10

/** Who paused a following phone's player ([pausedBy]). */
enum class PausedBy { CAMP, PHONE, USER }

/**
 * The Camp as CampPart's loop does what a turn asks of it ([CampHands], [CampCall]; [app.lyrify.huddle.Camp], a fake in
 * tests): the player's Play, the user's own Pause, a queue that ran out, a step out, other music filling in for the Camp's
 * song, and the Camp's song files.
 */
interface CampSide {
    suspend fun played()

    suspend fun paused()

    suspend fun stopped()

    suspend fun stepOut(why: StepOut): Boolean

    fun filling(on: Boolean)

    val files: CampFiles
}

/**
 * What a turn of a live Camp's loop asks of the Camp ([CampMoves.calls]): Play, the user's own Pause, a queue run out, a
 * step out to their own music, or away for a call (no Pause of theirs: the empty Camp's 15 minutes do not count it).
 */
enum class CampCall { PLAYED, PAUSED, STOPPED, STEP_OUT_OWN, STEP_OUT_HELD }

/**
 * A following phone's player as one turn of a live Camp's loop reads it ([CampTurns.turn]; [CampHands.now] in the app, a
 * fake in tests and the Camp simulation): asked to play or not ([playWhenReady]) and Media3's reason for its last pause
 * ([pausedFor]); a Pause that came while it waited at a song's end ([waitPause], cs1 item 19); held by the phone
 * ([suppressed]); playing, [buffering], its place, speed and decoded length, at its song's end by itself ([ended],
 * [campEnded]); the queue playing ([queue]), the uid of the song it is on ([uid]) and of the one it goes on to ([nextUid]);
 * the Camp's gain ([gain]) and whether a dip or a ramp of it is under way ([dipping]).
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
)

/**
 * What one turn of a live Camp's loop asks ([CampTurns.turn]), done in this order ([CampHands.apply]): the Camp's [calls],
 * each on its own; each song pausing at its end or not ([pauseAtEnd]); the Camp's [speed] (before any move); a dip under
 * way let go ([cancelDip]); the Camp's [gain] set; the follower's [step], null off the timeline: its song put on in the
 * Camp's queue ([source]), its seek (a dip when [CampStep.dip]), the gain ramped back up ([rampUp]), its next song queued,
 * and Play or Pause ([campPlay]); then whether the player takes no Play but the loop's ([waits], cs1 item 19), other music
 * [CampStep.filling] in, the song left ([CampStep.done]) and [following]. The next turn [wakeMs] on at the latest.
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
)

/**
 * A live Camp's loop in the player, one [turn] at a time: who paused the player, whether it follows the Camp's timeline,
 * and [follower]'s step, from a snapshot of the player in and its moves out ([CampMoves]), the loop's state kept here from
 * one turn to the next. A Camp song's copy is the view's or one of [files]; [filler], a filler for a Camp song not here.
 * [wanted] is the player's playWhenReady as the loop starts. CampPart applies the moves to its engine ([CampHands]); tests
 * and the Camp simulation to their fakes.
 */
class CampTurns(
    private val follower: CampFollower,
    private val files: CampFiles,
    private val filler: (CardSong, Long, CampView, String?) -> SongRef?,
    private var wanted: Boolean,
) {
    /** Whether the Camp paused the player at the last turn, or another app's sound did ([PausedBy.PHONE]: it waits for Play, still in the Camp). */
    private var held = false
    private var heldByPhone = false

    /** The Camp's queue played at the last turn: another one now is the user's own. */
    private var wasOnCamp = false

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

    /**
     * One turn for the Camp's [view] at [serverNow] (null while the clock is not settled), the output's "My speaker is late"
     * [lateMs], the player as it is [now]: what to do ([CampMoves]). Once done, [applied] with the player's playWhenReady.
     */
    fun turn(view: CampView, serverNow: Long?, lateMs: Long, now: CampPlayerNow): CampMoves {
        val wants = now.playWhenReady
        // The user's own Pause, or another queue chosen while following the Camp (Play just for me): the Camp hears it, and
        // this turn leaves the player as the user left it. A pause the player made itself at a song's end is the Camp's;
        // one for another app's sound holds the player till Play. A Pause while the player waited at a song's end, paused
        // already (a headset's), is the user's own (cs1 item 19).
        val by = if (now.waitPause) PausedBy.USER else if (wants != wanted && !wants && !held) pausedBy(now.pausedFor) else null
        // Another app's sound pausing a player off the timeline (a host's own queue) is its Pause too: away, the Camp plays
        // on, and its Play brings it back at the Camp's place, never at the old one (cs1 item 15).
        val ownPause = by == PausedBy.USER || by == PausedBy.PHONE && !view.follows
        val calls = mutableListOf<CampCall>()
        if (wants != wanted || now.waitPause) {
            // A queue played to its end off the Camp's timeline (a host's own): stopped, no Pause (cs1 item 12).
            if (wants) calls += CampCall.PLAYED else if (ownPause) calls += CampCall.PAUSED else if (by == PausedBy.CAMP && !view.follows) calls += CampCall.STOPPED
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
        val state = view.state
        if (!view.follows || ownPause || heldByPhone || ownQueue || state == null || source == null || serverNow == null) {
            followed = false
            // Paused where its Play brings it back into the Camp's timeline: silent from now, and still after that Play
            // while its Rejoin is on its way.
            hushed = onCamp && if (wants) hushed && view.away == StepOut.PAUSED else ownPause || heldByPhone || view.away == StepOut.PAUSED
            held = false
            wasOnCamp = onCamp
            // Back at the Camp's place after a call: heard again, coming up.
            val back = wasQuiet && !hostQuiet && wants && !hushed
            // The host plays its own queue at 1; one away plays at their own speeds.
            return CampMoves(calls = calls, speed = if (view.away != null) null else Speed(), cancelDip = !back, gain = if (hushed || hostQuiet) 0f else 1f.takeIf { !back }, rampUp = back)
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
        val gain = if (at.suppressed) 0f else if (!step.playing) 1f else now.gain
        // Placed and playing, the gain comes back up (after a hush, or a dip cut short by a song put on: as it comes in over
        // its fade, never at once on the song going out), unless a dip brings it up itself.
        val dipping = now.dipping && !cancelDip || step.play == null && step.seekTo != null && step.dip
        val rampUp = step.playing && !at.suppressed && !follower.placing && gain < 1f && !dipping
        held = !step.playing
        wasOnCamp = step.play != null || onCamp
        return CampMoves(
            wakeMs = step.wakeMs?.let { minOf(CampFollower.STEP_MS, it) } ?: CampFollower.STEP_MS,
            calls = calls,
            // No song of the Camp's queue starts by itself while the Camp drives the player: the follower puts each one on.
            // The member's own music playing on for a Camp song not here goes on as ever.
            pauseAtEnd = onCamp,
            // The Camp's speed before any move: a song started inside the queue's change is the Camp's, never resumed at a
            // place of its own ([ExtrasDriver]), back from a step-out too.
            speed = Speed(step.speed),
            cancelDip = cancelDip,
            gain = gain.takeIf { it != now.gain },
            step = step,
            source = source,
            rampUp = rampUp,
            // Waiting at a song's end for the timeline, the player takes no Play but this loop's: one now would start the
            // next song before the timeline (cs1 item 19).
            waits = !step.playing && step.wakeMs != null,
            following = true,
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
 * player ([following]) set; [end] once the Camp ends or the player stops.
 */
internal class CampHands(
    private val engine: CrossfadeEngine,
    private val core: PlayerCore,
    private val camp: CampSide,
    private val scope: CoroutineScope,
    private val crossfadeMs: () -> Long,
    private val speed: (Speed?) -> Unit,
    private val following: (Boolean) -> Unit,
) {
    /** A catch-up seek's dip, or the gain coming back up, under way ([campDip]). */
    private var dip: Job? = null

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
    )

    /** A turn's [moves] done ([CampMoves], in its order): the player's playWhenReady after them. */
    fun apply(moves: CampMoves): Boolean {
        moves.calls.forEach { call ->
            scope.launch {
                when (call) {
                    CampCall.PLAYED -> camp.played()
                    CampCall.PAUSED -> camp.paused()
                    CampCall.STOPPED -> camp.stopped()
                    CampCall.STEP_OUT_OWN -> camp.stepOut(StepOut.OWN)
                    CampCall.STEP_OUT_HELD -> camp.stepOut(StepOut.PAUSED)
                }
            }
        }
        engine.setPauseAtEndOfItems(moves.pauseAtEnd)
        speed(moves.speed)
        if (moves.cancelDip) dip?.cancel()
        moves.gain?.let { engine.campGain = it }
        val step = moves.step
        val source = moves.source
        if (step != null && source != null) {
            when {
                step.play != null -> {
                    // The Camp's song in over the music that played on for it (C), else over the short fade.
                    if (step.crossfade) engine.fadeNextChange(crossfadeMs())
                    // With the Camp's next song after it in the same change: a change of its own after the switch would
                    // take the player's place back to the song it is leaving.
                    core.switch { book -> book.playAlong(step.play, step.seekTo ?: 0, source, core.now()).let { it.copy(book = it.book.campNext(it.book.currentId!!, step.next) ?: it.book) } }
                }
                step.seekTo != null && step.dip -> {
                    val index = engine.index
                    dip = scope.launch { campDipSeek(engine, index, step.seekTo) }
                }
                step.seekTo != null -> engine.seek(engine.index, step.seekTo)
            }
        }
        if (moves.rampUp) dip = scope.launch { campRamp({ engine.campGain = it }, up = true, CampFollower.DIP_IN_MS, engine.campGain) }
        if (step != null && source != null) {
            // The Camp's next song right after the song playing, and no other ([QueueBook.campNext]).
            if (step.play == null) {
                core.book.value.let { book -> book.current?.takeIf { it.from(source) && book.campNext(it.id, step.next) != null } }?.let { ours -> core.change { book -> book.campNext(ours.id, step.next) ?: book } }
            }
            engine.campWaits = false
            campPlay(step, engine.playWhenReady, onQueueSong = core.book.value.current?.current?.uid == engine.loaded.getOrNull(engine.index))?.let(engine::setPlayWhenReady)
        }
        engine.campWaits = moves.waits
        camp.filling(step?.filling == true)
        step?.done?.let(camp.files::played)
        following(moves.following)
        return engine.playWhenReady
    }

    /** The Camp over, or the player stopping (mid-dip, too): the player as it plays outside a Camp. */
    fun end() {
        dip?.cancel()
        engine.campWaits = false
        engine.campGain = 1f
        engine.setPauseAtEndOfItems(false)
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
    private lateinit var service: PlaybackService
    private lateinit var session: MediaLibraryService.MediaLibrarySession
    private lateinit var core: PlayerCore
    private lateinit var library: StateFlow<LibraryState>

    private val hasher = ContentHasher()

    /** Each song's audio hash by its path, size and change time: a file is read once while the player runs. */
    private val hashes = HashMap<Triple<String, Long, Long?>, String>()

    /** The title index of the library it was made from ([SongMatcher.nearest]). */
    @Volatile
    private var matcher: Pair<Library, SongMatcher>? = null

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
        val follower = CampFollower(System::nanoTime)
        val hostMoved = { if (camp.view.value.let { it.phase == CampPhase.HOSTING && it.ownQueue }) scope.launch { camp.changed() } }
        // The player moved by itself or as asked (a song started, it played or stopped, it ended): the follower steps at once.
        val stirred = MutableStateFlow(0L)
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
        // The host's queue changed after the song playing: the Camp's next songs.
        scope.launch {
            core.book.map { book -> book.current?.let { queue -> queue.id to queue.items.drop(queue.index).take(Messages.CAMP_NEXT_MAX + 1).map { it.song.path } } }
                .distinctUntilChanged().drop(1).collect { hostMoved() }
        }
        // The live Camp's id: only its own queue keeps the Camp's order (Shuffle, Keep this mood).
        scope.launch { camp.view.map { view -> view.campId?.takeIf { view.phase in LIVE } }.distinctUntilChanged().collect { _liveCamp.value = it } }
        // What a turn of the loop asks of the Camp.
        val side = object : CampSide {
            override suspend fun played() = camp.played()

            override suspend fun paused() = camp.paused()

            override suspend fun stopped() = camp.stopped()

            override suspend fun stepOut(why: StepOut) = camp.stepOut(why)

            override fun filling(on: Boolean) = camp.filling(on)

            override val files: CampFiles get() = camp.files
        }
        scope.launch {
            camp.view.map { it.phase in LIVE }.distinctUntilChanged().collectLatest { on ->
                _live.value = on
                if (!on) {
                    _speed.value = null
                    _following.value = false
                    return@collectLatest
                }
                val hands = CampHands(engine, core, side, this@launch, { campCrossfadeMs(settings.value.audio.crossfadeSeconds) }, { _speed.value = it }) { _following.value = it }
                val turns = CampTurns(follower, camp.files, ::fillerFor, engine.playWhenReady)
                try {
                    while (true) {
                        val view = camp.view.value
                        val moves = turns.turn(view, camp.serverNow(), settings.value.camp.lateMs[output.value.id]?.toLong() ?: 0, hands.now())
                        turns.applied(hands.apply(moves))
                        // The next turn, or at once when the Camp's state changes (a host's state, a member's own control),
                        // a Camp song is found here, or the player moved.
                        withTimeoutOrNull(moves.wakeMs) { merge(camp.view.filter { campWakes(view, it) }, stirred.drop(1)).first() }
                    }
                } finally {
                    // The Camp over, or the player stopping, mid-dip.
                    hands.end()
                }
            }
        }
        camp.attach(this)
        onStop = {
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
    }

    override suspend fun playing(): CampNow? {
        val lib = ready() ?: return null
        // When the place was read (the Camp's clock since boot) and whether the player waits for data: the hashes below
        // take a while (camp-sync-audit.md 6), and a stalled host sends the timeline (7).
        var readMs = 0L
        var buffering = false
        var held = false
        var decodedMs = 0L
        val (song, next, place) = withContext(Dispatchers.Main.immediate) {
            val queue = core.book.value.current ?: return@withContext null
            val item = queue.current ?: return@withContext null
            if (playsAsBook(queue, lib, item.uid)) return@withContext null
            val engine = service.playbackEngine
            val positionMs = if (engine.loaded.getOrNull(engine.index) == item.uid) engine.positionMs else queue.positionMs
            readMs = SystemClock.elapsedRealtime()
            buffering = engine.playbackState == Player.STATE_BUFFERING
            held = engine.suppression != Player.PLAYBACK_SUPPRESSION_REASON_NONE
            if (engine.loaded.getOrNull(engine.index) == item.uid) decodedMs = engine.durationMs
            val next = queue.items.drop(queue.index + 1).mapNotNull { lib.song(it.song.path) }.filter(::music).take(Messages.CAMP_NEXT_MAX)
            Triple(lib.song(item.song.path)?.takeIf(::music) ?: return@withContext null, next, positionMs to engine.playWhenReady)
        } ?: return null
        val hash = hashOf(song) ?: return null
        // This phone's favourites among them: the hearts in the Camp queue.
        val favourites = LibraryGraph.favourites(service).songs.first().mapTo(HashSet()) { it.path }
        return CampNow(campCard(song, decodedMs), hash, place.first, place.second, next.mapNotNull { s -> hashOf(s)?.let { CampSong(Messages.song(s), it, favourite = s.path in favourites) } }, readMs, buffering, song.path in favourites, held)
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
                CampAction.PLAY -> player.play()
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
            // The Camp's timeline ran out (cs1 item 12): the first of them that is music plays now in this queue, unless the
            // player plays something; never as a book's part, which would leave the queue.
            if (!play || service.playbackEngine.playWhenReady) return@launch
            val lib = ready() ?: return@launch
            val first = songs.firstOrNull { song -> lib.song(song.path)?.let(::music) == true } ?: return@launch
            core.switch { book -> book.current?.let { queue -> queue.items.indexOfFirst { it.song.path == first.path }.takeIf { it >= 0 }?.let { book.jump(queue.id, it, core.now()) } } }
            session.player.play()
        }
    }

    override fun jump(ahead: Int, positionMs: Long) {
        scope?.launch {
            core.switch { book ->
                book.current?.takeIf { it.index + ahead in it.items.indices }?.let { queue ->
                    book.jump(queue.id, queue.index + ahead, core.now()).let { it.copy(book = it.book.place(queue.index + ahead, positionMs)) }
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

        /** A live Camp's follower drives the player: a song that fails is left to it ([afterError]). */
        val following: StateFlow<Boolean> = _following.asStateFlow()
    }
}

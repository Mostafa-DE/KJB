package app.lyrify.player

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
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
 * paused there ([pausedFor], [PausedBy.CAMP]) and still there at [positionMs] of its [durationMs]. A song put on after that
 * pause is no end, though the pause's reason stays the player's own till it plays.
 */
fun campEnded(state: Int, playWhenReady: Boolean, pausedFor: Int, positionMs: Long, durationMs: Long): Boolean =
    state == Player.STATE_ENDED || !playWhenReady && pausedBy(pausedFor) == PausedBy.CAMP && durationMs > 0 && positionMs >= durationMs

/**
 * [song] as a host's Camp state names it: as long as its player decoded it ([decodedMs]; 0 or less when not known yet), not
 * as the library says, so every phone, 4.2's too, moves on to the next song where the host's player does (cs1 item 4).
 */
fun campCard(song: Song, decodedMs: Long): CardSong = Messages.song(song).let { if (decodedMs > 0) it.copy(durationMs = decodedMs) else it }

/**
 * A catch-up seek to [toMs] of the song at [index] heard as a dip on [engine]'s Camp gain ([campDip]), back in once it plays
 * after it (at once when the seek kept it playing). None once the player went on to another song meanwhile (cs1 item 5).
 */
suspend fun campDipSeek(engine: CrossfadeEngine, index: Int, toMs: Long) {
    campDip({ engine.campGain = it }, { if (engine.index == index) engine.seek(index, toMs) }) {
        delay(DIP_LOOK_MS)
        while (!engine.isPlaying) delay(DIP_LOOK_MS)
    }
}

/**
 * How long a move held for its start (ss1) takes to be ready: from now till [engine] is [there] (on the move's song) and
 * ready to play, looked at every [DIP_LOOK_MS], at most [CampFollower.PREPARE_LOOK_MS] (one there and slower counts as that);
 * told to [follower], for its [CampSeek.PREPARE] lead. One never there (the player moved on, the user's own queue) tells
 * nothing (Grok review).
 */
fun CoroutineScope.campPrepare(engine: CrossfadeEngine, follower: CampFollower, there: () -> Boolean): Job = launch {
    val from = SystemClock.elapsedRealtime()
    withTimeoutOrNull(CampFollower.PREPARE_LOOK_MS) {
        do delay(DIP_LOOK_MS) while (!there() || engine.playbackState != Player.STATE_READY)
    }
    if (there()) follower.prepared(SystemClock.elapsedRealtime() - from)
}

/**
 * The host's own move waiting for its start (ss1): its [number] ([CampNow.move]), the song ([uid]) and place it goes to,
 * and whether its player went there yet ([made]: held, silent, till its start).
 */
data class HostMove(val number: Long, val uid: Long, val positionMs: Long, val made: Boolean = false)

/**
 * What the host's own player does now about its own [move] waiting for its start (ss1), in a [CampStep]'s words: the move
 * starts at [startsAt] on the Camp's clock ([app.lyrify.huddle.Camp.startOf]), now [serverNow]. What plays fades out
 * ([CampStep.fadeOutMs]) till the move's time to be ready ([prepareLeadMs], [CampSeek.PREPARE]) before a start's lead
 * ([startLeadMs], [CampSeek.START]) before the start; then, silent, the move is made ([CampStep.seekTo]), held for its start
 * ([CampStep.held]); a start's lead before the start it plays (the step plays, nothing else). Its song at its [ended]
 * first: made at once, held. Without the Camp's clock, or as the Camp no longer [goes] (paused for everyone, the host's
 * own Pause, the host away): made now as it is, not held. [CampStep.wakeMs], its next look at the latest.
 */
fun campHostStep(move: HostMove, startsAt: Long?, serverNow: Long?, goes: Boolean, ended: Boolean, startLeadMs: Long, prepareLeadMs: Long): CampStep {
    if (startsAt == null || serverNow == null || !goes) return CampStep(seekTo = move.positionMs)
    val go = startsAt - startLeadMs - serverNow
    val ready = go - prepareLeadMs
    return when {
        !move.made && ready > 0 && !ended -> CampStep(fadeOutMs = ready, wakeMs = ready)
        !move.made -> CampStep(seekTo = move.positionMs, playing = false, held = true, wakeMs = go.coerceAtLeast(0))
        go > 0 -> CampStep(playing = false, held = true, wakeMs = go)
        else -> CampStep()
    }
}

/** A dip looks this often whether the player plays again after its seek. */
private const val DIP_LOOK_MS: Long = 10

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

    /** Each song's audio hash by its path, size and change time: a file is read once while the player runs. */
    private val hashes = HashMap<Triple<String, Long, Long?>, String>()

    /** The title index of the library it was made from ([SongMatcher.nearest]). */
    @Volatile
    private var matcher: Pair<Library, SongMatcher>? = null

    /**
     * The host's own move waiting for its start (ss1, [HostMove]), and the number of the last one. Not the Camp's own move
     * back to its place ([jump], [campJump]: the song it goes to), nor the move this part makes at its start ([moving]).
     * On the main thread.
     */
    private var hostMove: HostMove? = null
    private var moves = 0L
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
        val follower = CampFollower(System::nanoTime)
        val hostMoved = { if (camp.view.value.let { it.phase == CampPhase.HOSTING && it.ownQueue }) scope.launch { camp.changed() } }
        // The player moved by itself or as asked (a song started, it played or stopped, it ended): the follower steps at once.
        val stirred = MutableStateFlow(0L)
        // The host's own move, made now ([HostMove], the part's own at its start): its player goes there, a held one
        // silent, no fade by hand that would bring the song going out back; a song gone from its queue meanwhile, nowhere.
        val make = { move: HostMove ->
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
        // The host's queue changed after the song playing: the Camp's next songs.
        scope.launch {
            core.book.map { book -> book.current?.let { queue -> queue.id to queue.items.drop(queue.index).take(Messages.CAMP_NEXT_MAX + 1).map { it.song.path } } }
                .distinctUntilChanged().drop(1).collect { hostMoved() }
        }
        // The live Camp's id: only its own queue keeps the Camp's order (Shuffle, Keep this mood).
        scope.launch { camp.view.map { view -> view.campId?.takeIf { view.phase in LIVE } }.distinctUntilChanged().collect { _liveCamp.value = it } }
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
                // What the player was last asked to do, by the user or the Camp, and whether the Camp paused it, or another
                // app's sound did ([PausedBy.PHONE]: it waits for Play, still in the Camp).
                var wanted = engine.playWhenReady
                var held = false
                var heldByPhone = false
                // The Camp's queue played at the last step: another one now is the user's own.
                var wasOnCamp = false
                // A catch-up seek's dip under way ([campDip]), the fade out over a start's wait (ss1), and a held move's
                // time to be ready being measured ([campPrepare]).
                var dip: Job? = null
                var fade: Job? = null
                var preparing: Job? = null
                // A move of the host's own player while its Camp plays (ss1): it waits for its start ([HostMove]), the music
                // fading out meanwhile, never a sound of it before then.
                engine.campMoves = { uid, positionMs ->
                    val view = camp.view.value
                    val jumped = uid == campJump
                    campJump = null
                    (view.phase == CampPhase.HOSTING && view.ownQueue && view.away == null && view.state?.playing == true && engine.playWhenReady && !jumped && !moving).also { takes ->
                        if (takes) {
                            hostMove = HostMove(++moves, uid, positionMs)
                            hostMoved()
                            stirred.value++
                        }
                    }
                }
                try {
                    while (true) {
                        val view = camp.view.value
                        val wants = engine.playWhenReady
                        // The user's own Pause, or another queue chosen while following the Camp (Play just for me): the
                        // Camp hears it, and this step leaves the player as the user left it. A pause the player made
                        // itself at a song's end is the Camp's; one for another app's sound holds the player till Play.
                        val by = if (wants != wanted && !wants && !held) pausedBy(engine.pausedFor) else null
                        val ownPause = by == PausedBy.USER
                        if (wants != wanted) {
                            if (wants) launch { camp.played() } else if (ownPause) launch { camp.paused() }
                            wanted = wants
                        }
                        heldByPhone = !wants && (heldByPhone || by == PausedBy.PHONE)
                        val source = view.campId?.let { QueueSource(SourceKind.CAMP, it, view.hostName.orEmpty()) }
                        val queue = core.book.value.current
                        val onCamp = source != null && queue?.from(source) == true
                        val ownQueue = view.follows && wasOnCamp && !onCamp
                        if (ownQueue) launch { camp.stepOut(StepOut.OWN) }
                        val state = view.timeline
                        val serverNow = camp.serverNow()
                        val late = settings.value.camp.lateMs[output.value.id]?.toLong() ?: 0
                        // This phone's time from a move to its sound, for how far ahead its host starts each move (ss1).
                        camp.prepares(follower.leadMs(CampSeek.PREPARE) + follower.leadMs(CampSeek.START) + if (view.follows) late else 0)
                        // The next step at the latest: the timeline at its next song while the player waits at a song's end.
                        var wakeMs = CampFollower.STEP_MS
                        if (view.follows && !ownPause && !heldByPhone && !ownQueue && state != null && source != null && serverNow != null) {
                            // No song of the Camp's queue starts by itself while the Camp drives the player: the follower
                            // puts each one on. The member's own music playing on for a Camp song not here goes on as ever.
                            engine.setPauseAtEndOfItems(onCamp)
                            val uid = engine.loaded.getOrNull(engine.index)
                            val at = CampAt(
                                queue?.takeIf { onCamp }?.items?.firstOrNull { it.uid == uid }?.song?.path,
                                engine.positionMs,
                                engine.isPlaying,
                                engine.playbackState == Player.STATE_BUFFERING,
                                engine.playbackParameters.speed,
                                engine.suppression != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                                engine.durationMs.coerceAtLeast(0),
                                campEnded(engine.playbackState, engine.playWhenReady, engine.pausedFor, engine.positionMs, engine.durationMs),
                            )
                            val step = follower.step(state, serverNow, late, at, { hash -> camp.view.value.copies[hash] ?: camp.files.playable(hash) }, camp.files::ready, { hash -> hash !in camp.view.value.lookedUp }) { song, left ->
                                // Another filler than the one that just ended.
                                fillerFor(song, left, camp.view.value, except = at.path)
                            }
                            // A handed-over host's timeline names its song as long as this player decoded it (cs2 item 1).
                            if (view.phase == CampPhase.HOSTING && at.durationMs > 0) follower.onSong?.let { hash -> launch { camp.decoded(hash, at.durationMs) } }
                            // The Camp's speed before any move: a song started inside the queue's change is the Camp's,
                            // never resumed at a place of its own ([ExtrasDriver]), back from a step-out too.
                            _speed.value = Speed(step.speed)
                            // A dip under way ends with the next move, a pause or a step out (cs1 item 5).
                            if (step.play != null || step.seekTo != null || !step.playing) dip?.cancel()
                            // A start's wait (ss1): the music fades out over it, once, and a move held for the start goes
                            // silent, the player paused under a face that still reads playing, its gain down till it plays.
                            if (step.fadeOutMs != null) {
                                if (fade?.isActive != true) fade = launch { campRamp({ engine.campGain = it }, up = false, step.fadeOutMs, engine.campGain) }
                            } else {
                                fade?.cancel()
                            }
                            if (step.held) {
                                engine.campGain = 0f
                                engine.campHold(true)
                            }
                            when {
                                step.play != null -> {
                                    // Cut short mid-dip, or a fade out for a start that came too near, the gain comes back up as
                                    // the song comes in over its fade, never at once on the song going out.
                                    if (step.playing && engine.campGain < 1f) dip = launch { campRamp({ engine.campGain = it }, up = true, CampFollower.DIP_IN_MS, engine.campGain) }
                                    // The Camp's song in over the music that played on for it (C), else over the short fade.
                                    if (step.crossfade) engine.fadeNextChange(campCrossfadeMs(settings.value.audio.crossfadeSeconds))
                                    // With the Camp's next song after it in the same change: a change of its own after the
                                    // switch would take the player's place back to the song it is leaving.
                                    core.switch { book -> book.playAlong(step.play, step.seekTo ?: 0, source, core.now()).let { it.copy(book = it.book.campNext(it.book.currentId!!, step.next) ?: it.book) } }
                                }
                                step.seekTo != null && step.dip -> {
                                    engine.campGain = 1f
                                    val index = engine.index
                                    dip = launch { campDipSeek(engine, index, step.seekTo) }
                                }
                                step.seekTo != null -> {
                                    if (!step.held) engine.campGain = 1f
                                    engine.seek(engine.index, step.seekTo)
                                }
                            }
                            // A move held for its start: its time to be ready, on the song it goes to.
                            if (step.held && (step.play != null || step.seekTo != null)) {
                                val path = step.play?.path ?: at.path
                                preparing?.cancel()
                                preparing = campPrepare(engine, follower) { core.book.value.current?.items?.firstOrNull { it.uid == engine.loaded.getOrNull(engine.index) }?.song?.path == path }
                            }
                            // The Camp's next song right after the song playing, and no other ([QueueBook.campNext]).
                            if (step.play == null) {
                                core.book.value.let { book -> book.current?.takeIf { it.from(source) && book.campNext(it.id, step.next) != null } }?.let { ours -> core.change { book -> book.campNext(ours.id, step.next) ?: book } }
                            }
                            val onQueueSong = core.book.value.current?.current?.uid == engine.loaded.getOrNull(engine.index)
                            when {
                                step.held -> Unit
                                // Its start: at full gain, as the player plays.
                                engine.campHolding && step.playing -> if (onQueueSong) {
                                    engine.campGain = 1f
                                    engine.campHold(false)
                                }
                                else -> campPlay(step, engine.playWhenReady, onQueueSong)?.let(engine::setPlayWhenReady)
                            }
                            // Paused, a dip cut short is back to full, silent; playing on after a start's fade out was cut
                            // short (the start no longer ahead of this phone), back up over a dip's way in.
                            if (!step.playing && !step.held) engine.campGain = 1f
                            if (step.playing && step.fadeOutMs == null && step.play == null && engine.campGain < 1f && dip?.isActive != true) dip = launch { campRamp({ engine.campGain = it }, up = true, CampFollower.DIP_IN_MS, engine.campGain) }
                            wanted = engine.playWhenReady
                            held = !step.playing && !step.held
                            step.wakeMs?.let { wakeMs = minOf(wakeMs, it) }
                            camp.filling(step.filling)
                            step.done?.let(camp.files::played)
                            _following.value = true
                        } else {
                            // A host's own song plays into its next by itself, but not past a move waiting for its start.
                            engine.setPauseAtEndOfItems(hostMove != null)
                            dip?.cancel()
                            hostMove?.let { move ->
                                val ended = campEnded(engine.playbackState, engine.playWhenReady, engine.pausedFor, engine.positionMs, engine.durationMs)
                                val goes = view.phase == CampPhase.HOSTING && view.ownQueue && view.away == null && view.state?.playing == true && (engine.playWhenReady || ended)
                                val step = campHostStep(move, camp.startOf(move.number), serverNow, goes, ended, follower.leadMs(CampSeek.START), follower.leadMs(CampSeek.PREPARE))
                                when {
                                    step.fadeOutMs != null -> if (fade?.isActive != true) fade = launch { campRamp({ engine.campGain = it }, up = false, step.fadeOutMs, engine.campGain) }
                                    // Made now: silent and held for its start, its time to be ready measured; or as it is.
                                    step.seekTo != null -> {
                                        fade?.cancel()
                                        if (step.held) {
                                            engine.campGain = 0f
                                            engine.campHold(true)
                                            hostMove = move.copy(made = true)
                                        } else {
                                            hostMove = null
                                            engine.campHold(false)
                                        }
                                        make(move)
                                        if (step.held) {
                                            preparing?.cancel()
                                            preparing = campPrepare(engine, follower) { engine.loaded.getOrNull(engine.index) == move.uid }
                                        }
                                    }
                                    step.held -> Unit
                                    // Its start: at full gain, measured as a start.
                                    else -> {
                                        hostMove = null
                                        follower.started()
                                        engine.campGain = 1f
                                        engine.campHold(false)
                                    }
                                }
                                step.wakeMs?.let { wakeMs = minOf(wakeMs, it) }
                            }
                            // No move of its own waiting: full gain, and a start this phone held as it followed let go (Grok
                            // review: stepped out mid-wait, its own music stayed silent under a face that read playing).
                            if (hostMove == null) {
                                fade?.cancel()
                                engine.campGain = 1f
                                engine.campHold(false)
                            }
                            wanted = engine.playWhenReady
                            held = false
                            camp.filling(false)
                            // The host plays its own queue at 1; one away plays at their own speeds.
                            _speed.value = if (view.away != null) null else Speed()
                            _following.value = false
                        }
                        wasOnCamp = source != null && core.book.value.current?.from(source) == true
                        // The next step, or at once when the Camp's state changes (a host's state, a member's own control),
                        // a Camp song is found here, or the player moved.
                        withTimeoutOrNull(wakeMs) { merge(camp.view.filter { campWakes(view, it) }, stirred.drop(1)).first() }
                    }
                } finally {
                    // The Camp over, or the player stopping, mid-dip, mid-fade or with a start waiting: it plays as it is, the
                    // host's own move made now.
                    engine.campMoves = null
                    dip?.cancel()
                    fade?.cancel()
                    preparing?.cancel()
                    engine.campGain = 1f
                    engine.setPauseAtEndOfItems(false)
                    engine.campHold(false)
                    hostMove?.let { move ->
                        hostMove = null
                        make(move)
                    }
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
        var decodedMs = 0L
        var move: Long? = null
        val (song, next, place) = withContext(Dispatchers.Main.immediate) {
            val queue = core.book.value.current ?: return@withContext null
            // The host's own move waiting for its start (ss1): its song and its place then, as the Camp starts it.
            val waiting = hostMove
            val at = waiting?.let { pending -> queue.items.indexOfFirst { it.uid == pending.uid }.takeIf { it >= 0 } } ?: queue.index
            val item = queue.items.getOrNull(at) ?: return@withContext null
            if (playsAsBook(queue, lib, item.uid)) return@withContext null
            val engine = service.playbackEngine
            val positionMs = when {
                waiting?.uid == item.uid -> waiting.positionMs
                engine.loaded.getOrNull(engine.index) == item.uid -> engine.positionMs
                else -> queue.positionMs
            }
            readMs = SystemClock.elapsedRealtime()
            buffering = engine.playbackState == Player.STATE_BUFFERING
            move = waiting?.takeIf { it.uid == item.uid }?.number
            if (engine.loaded.getOrNull(engine.index) == item.uid) decodedMs = engine.durationMs
            val next = queue.items.drop(at + 1).mapNotNull { lib.song(it.song.path) }.filter(::music).take(Messages.CAMP_NEXT_MAX)
            Triple(lib.song(item.song.path)?.takeIf(::music) ?: return@withContext null, next, positionMs to engine.playWhenReady)
        } ?: return null
        val hash = hashOf(song) ?: return null
        // This phone's favourites among them: the hearts in the Camp queue.
        val favourites = LibraryGraph.favourites(service).songs.first().mapTo(HashSet()) { it.path }
        return CampNow(campCard(song, decodedMs), hash, place.first, place.second, next.mapNotNull { s -> hashOf(s)?.let { CampSong(Messages.song(s), it, favourite = s.path in favourites) } }, readMs, buffering, song.path in favourites, move)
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

    override fun playNext(songs: List<SongRef>) {
        scope?.launch { PlayerGraph.connection(service).playNext(songs) }
    }

    override fun jump(ahead: Int, positionMs: Long) {
        scope?.launch {
            core.switch { book ->
                book.current?.takeIf { it.index + ahead in it.items.indices }?.let { queue ->
                    // The Camp's own move back to its place: never one of the host's that waits for a start (ss1).
                    campJump = queue.items[queue.index + ahead].uid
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

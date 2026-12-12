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
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampSeek
import app.lyrify.huddle.CampSong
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

/** A following phone's player's state by Media3's [state] for it ([PlaybackEngine.playbackState]). */
fun playerState(state: Int): PlayerState = when (state) {
    Player.STATE_BUFFERING -> PlayerState.BUFFERING
    Player.STATE_READY -> PlayerState.READY
    Player.STATE_ENDED -> PlayerState.ENDED
    else -> PlayerState.IDLE
}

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
        pausedFor = pausedBy(engine.pausedFor),
        waitPause = engine.takeWaitPause(),
        suppressed = engine.suppression != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
        playing = engine.isPlaying,
        buffering = engine.playbackState == Player.STATE_BUFFERING,
        positionMs = engine.positionMs,
        speed = engine.playbackParameters.speed,
        durationMs = engine.durationMs.coerceAtLeast(0),
        ended = campEnded(playerState(engine.playbackState), engine.atItemEnd, engine.playWhenReady, pausedBy(engine.pausedFor), engine.positionMs, engine.durationMs),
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
        val fadeOutMs = moves.fadeOutMs
        if (fadeOutMs != null) {
            if (fade?.isActive != true) fade = scope.launch { campRamp({ engine.campGain = it }, up = false, fadeOutMs, engine.campGain) }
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
            val play = step.play
            val seekTo = step.seekTo
            when {
                play != null -> {
                    // A host's own song playing already (its Camp's start, 5.1): carried on into the Camp's queue, never put on.
                    // Only while it plays on: a paused one, or a move held for a start, is put on as asked.
                    val adopts = hosting && !step.held && engine.isPlaying && core.book.value.current?.current?.let { it.song.path == play.path && it.uid == engine.loaded.getOrNull(engine.index) } == true
                    // The Camp's song in over the music that played on for it (C), else over the short fade.
                    if (step.crossfade && !adopts) engine.fadeNextChange(crossfadeMs())
                    // With the Camp's next song after it in the same change: a change of its own after the switch would
                    // take the player's place back to the song it is leaving.
                    var adopted = false
                    core.campWrite(Move.PICK) { book -> ((if (adopts) book.adopt(source, core.now())?.also { adopted = true } else null) ?: book.playAlong(play, seekTo ?: 0, source, core.now())).let { it.copy(book = it.book.campNext(it.book.currentId!!, step.next) ?: it.book) } }
                    // Carried on, nothing loaded: no landing to dip, no put-on to time ([CampFollower.adopted]).
                    if (adopted) follower.adopted()
                    // Its time to its first sound (findings fx6-F1 to F3).
                    if (!step.held && !adopted) sounding = scope.campSound(engine, follower, CampSeek.PUT_ON) { core.book.value.current?.items?.firstOrNull { it.uid == engine.loaded.getOrNull(engine.index) }?.song?.path == play.path }
                }
                seekTo != null && step.dip -> {
                    val index = engine.index
                    dip = scope.launch { campDipSeek(engine, index, seekTo) }
                }
                seekTo != null -> engine.seek(engine.index, seekTo)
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

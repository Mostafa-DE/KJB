@file:OptIn(UnstableApi::class)

package app.lyrify.audio

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioFocusManager
import androidx.media3.common.util.UnstableApi
import app.lyrify.library.Song
import app.lyrify.library.song
import app.lyrify.player.Edit
import app.lyrify.player.EngineListener
import app.lyrify.player.Projected
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlin.coroutines.CoroutineContext

/** A file that could not be read, as the player reports it. Made without the phone's clock. */
class LoadError : PlaybackException("unreadable", null, ERROR_CODE_IO_FILE_NOT_FOUND, Bundle.EMPTY, 0)

/**
 * One ExoPlayer as the crossfade engine drives it, on virtual time: the songs it holds by uid, each [lengthOf] long as
 * decoded, [tagOf] long as the library says, and ending at [endOf] (a file shorter than it says); a load or a jump to
 * another song buffers for [bufferMs] first (the song after the one playing for [warmNextMs] when set: read ahead, a warm
 * seek), a seek inside the song for [seekMs]; playing moves the position at its speed,
 * once its audio started [resumeMs] after it began to play (an AudioTrack starting: silent, the place standing),
 * and the end of a song goes on as ExoPlayer does (the next song, Repeat one's lap, the end of the queue, or a pause at
 * the end when asked). It tells its listeners as GaplessEngine does, through Media3's ListenerSet: a change made while a
 * listener hears another is told once every listener heard that one, its play-when-ready reason ([pausedFor],
 * [atItemEnd]) noted only then, a song change with the song it went to as it was made (Media3 hands the event its media
 * item then). [calls] notes what it was asked, for the Off path;
 * [handed] counts the songs it was handed (each one a media source ExoPlayer makes on the main thread) and [most] the
 * most it held at once. The phone can hold it ([hold]), its audio can run dry ([stall]) and its place read off ([misread]).
 */
class FakeSlot(
    val number: Int,
    private val clock: () -> Long,
    private val lengthOf: (Long) -> Long,
    private val tagOf: (Long) -> Long = lengthOf,
    private val endOf: (Long) -> Long = lengthOf,
    var bufferMs: Long = BUFFER_MS,
    private val seekMs: Long = 0,
    private val resumeMs: Long = 0,
) : FadeSlot {
    val calls = mutableListOf<String>()

    /** The song after the one playing is already buffered (Media3 reads ahead into it): a jump to it is ready this soon. */
    var warmNextMs: Long? = null
    private val listeners = mutableListOf<EngineListener>()
    var released: Boolean = false
        private set
    var pauseAtEnd: Boolean = false
        private set
    /**
     * Media3's reason for the last play-when-ready change, as GaplessEngine notes it when told ([pausedFor], [atItemEnd]);
     * [reason], the player's own at once.
     */
    override var pausedFor: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        private set
    override var atItemEnd: Boolean = false
        private set
    private var reason: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    var focusHandled: Boolean = true
        private set
    var sessionId: Int = 100 + number
        private set
    var repeat: Repeat = Repeat.OFF
        private set
    var offload: Boolean = false
        private set
    var gapless: Boolean = true
        private set
    var wakeMode: Int = C.WAKE_MODE_LOCAL
        private set

    var handed: Long = 0
        private set

    /** Every song it was handed, by its uid. */
    val songs = mutableMapOf<Long, Song>()
    var most: Int = 0
        private set

    /**
     * The song ExoPlayer's playback thread went on to at a song's end before the main thread heard of it (CR2), from
     * [goOnAhead]; null while the two agree. An edit taking it out makes the thread go on, as Media3 1.11.1 does, with the
     * first song after it, in the list before that edit, that the edit left, from its start ([restartedAhead]); with
     * none, playback ends ([endedAhead]). A Replace (another file) starts it again.
     */
    var ahead: Long? = null
        private set
    var restartedAhead: Boolean = false
        private set
    var endedAhead: Boolean = false
        private set

    override var loaded: List<Long> = emptyList()
        private set(value) {
            field = value
            most = maxOf(most, value.size)
        }
    override var index: Int = -1
        private set
    override var playWhenReady: Boolean = false
        private set
    override var playbackState: Int = Player.STATE_IDLE
        private set
    override var error: PlaybackException? = null
        private set
    override var playbackParameters: PlaybackParameters = PlaybackParameters.DEFAULT
        private set
    /** As in GaplessEngine, the volume alone is no news for the listeners; the same volume again is not a call. */
    override var volume: Float = 1f
        set(value) {
            if (value == field) return
            calls += "volume $value"
            field = value
        }

    private var base: Long = 0
    private var since: Long = 0
    private var readyAt: Long = 0

    /** Held by the phone ([hold]: a call), still asked to play: it plays on from there once let go, as ExoPlayer does. */
    var held: Boolean = false
        private set
    override val isPlaying: Boolean get() = playWhenReady && playbackState == Player.STATE_READY && !held

    /** The audio stops coming out till then ([stall]), the place standing: silent, though the player plays. */
    private var stalledUntil: Long = Long.MIN_VALUE
    val stalling: Boolean get() = isPlaying && clock() < stalledUntil

    /** The place of the music heard; [positionMs] reads it off by [misreadMs] for a while ([misread]). */
    val heardMs: Long get() = if (isPlaying) base + ((clock() - maxOf(since, stalledUntil)).coerceAtLeast(0) * playbackParameters.speed).toLong() else base
    private var misreadMs: Long = 0
    private var misreadAt: Long = 0
    private var misreadForMs: Long = 0
    override val positionMs: Long get() = heardMs + (clock() - misreadAt).let { since -> if (since < misreadForMs) misreadMs * (misreadForMs - since) / misreadForMs else 0 }

    /** Kept until its songs change, as GaplessEngine keeps them. */
    private var kept: Pair<List<Long>, List<MediaItem>>? = null
    override val items: List<MediaItem>
        get() = kept?.takeIf { it.first === loaded }?.second
            ?: loaded.map { uid -> MediaItem.Builder().setMediaId("$uid").setMediaMetadata(MediaMetadata.Builder().setDurationMs(tagOf(uid)).build()).build() }.also { kept = loaded to it }
    override val isLoading: Boolean get() = playbackState == Player.STATE_BUFFERING
    override val suppression: Int get() = if (held) Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS else Player.PLAYBACK_SUPPRESSION_REASON_NONE
    override val audioSessionId: Int get() = sessionId
    override val bufferedMs: Long get() = positionMs
    override val durationMs: Long get() = loaded.getOrNull(index)?.let(lengthOf) ?: C.TIME_UNSET
    val uid: Long? get() = loaded.getOrNull(index)

    override fun load(items: List<Projected>, index: Int, positionMs: Long) {
        calls += "load ${items.map { it.uid }} $index $positionMs"
        handed += items.size
        items.forEach { songs[it.uid] = it.song }
        loadUids(items.map { it.uid }, index, positionMs)
    }


    private fun loadUids(uids: List<Long>, at: Int, positionMs: Long) = changing {
        loaded = uids
        atItemEnd = false
        stalledUntil = Long.MIN_VALUE
        index = if (uids.isEmpty()) -1 else at
        error = null
        anchor(positionMs)
        if (uids.isEmpty()) {
            playbackState = Player.STATE_IDLE
        } else {
            buffer()
            emit { it.onSongStarted(uids[at], lap = false, natural = false) }
        }
    }

    override fun apply(edit: Edit) = changing {
        calls += "apply $edit"
        val playing = uid
        val before = loaded
        val list = loaded.toMutableList()
        when (edit) {
            is Edit.Remove -> list.subList(edit.at, edit.at + edit.count).clear()
            is Edit.Insert -> list.addAll(edit.at, edit.items.map { it.uid }).also {
                handed += edit.items.size
                edit.items.forEach { songs[it.uid] = it.song }
            }
            is Edit.Move -> list.add(edit.to, list.removeAt(edit.from))
            is Edit.Replace -> list[edit.at] = edit.item.uid
            is Edit.Refresh -> Unit
        }
        loaded = list
        index = list.indexOf(playing)
        when (edit) {
            is Edit.Remove -> walkAhead(before, (edit.at until edit.at + edit.count).toSet())
            is Edit.Replace -> if (before[edit.at] == ahead) restartedAhead = true
            is Edit.Insert, is Edit.Move, is Edit.Refresh -> Unit
        }
    }

    /** Headphones out: the player pauses itself, as ExoPlayer does with audio becoming noisy. */
    fun unplugged() = changing {
        anchor(heardMs)
        playWhenReady = false
        reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
    }

    /**
     * The audio runs dry for [ms] (an underrun, an output moving): the place stands, silent, then goes on from there. A
     * move ends it.
     */
    fun stall(ms: Long) {
        anchor(heardMs)
        stalledUntil = clock() + ms
    }

    /**
     * The output moved: the place reads [offMs] ahead of the music heard, less and less over [forMs] (Media3 finding the
     * new route's timestamp).
     */
    fun misread(offMs: Long, forMs: Long) {
        misreadMs = offMs
        misreadAt = clock()
        misreadForMs = forMs
    }

    /** A call: the phone holds the player ([on]), and lets it go after. */
    fun hold(on: Boolean) = changing { held = on }

    /** Another app plays: the player pauses itself for it, as ExoPlayer does on losing audio focus for good. */
    fun focusLost() = changing {
        anchor(heardMs)
        playWhenReady = false
        reason = Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
    }

    /**
     * The player went past the songs it holds before the main thread heard of them (songs shorter than its delay): it
     * ended on the last of them, as ExoPlayer does at the end of its list. The main thread hears that song start and the
     * end together, the end last, as ExoPlayer tells them: told even when a listener moved the player on hearing the start.
     */
    fun runsOut() = changing {
        val from = index
        index = loaded.lastIndex
        anchor(lengthOf(loaded[index]))
        playbackState = Player.STATE_ENDED
        val now = loaded[index]
        if (index != from) emit { it.onSongStarted(now, lap = false, natural = true) }
        emit { it.onEnded() }
    }

    /** The song playing ends on the playback thread, which goes on to the next song held; the main thread hears nothing yet. */
    fun goOnAhead() {
        ahead = loaded.getOrNull(index + 1) ?: loaded.firstOrNull()?.takeIf { repeat == Repeat.ALL }
    }

    /** The main thread hears where the playback thread went ([ahead]): that song started, as at a song's natural end. */
    fun wentOn() = changing {
        val now = checkNotNull(ahead)
        ahead = null
        index = loaded.indexOf(now)
        anchor(0)
        emit { it.onSongStarted(now, lap = false, natural = true) }
    }

    /** The songs at [goneAt] of [before] were taken out: the playback thread goes on as Media3 does if its song was one. */
    private fun walkAhead(before: List<Long>, goneAt: Set<Int>) {
        val now = ahead ?: return
        val at = before.indexOf(now)
        if (at !in goneAt) return
        restartedAhead = true
        ahead = (at + 1 until at + before.size).asSequence()
            .takeWhile { repeat == Repeat.ALL || it < before.size }
            .map { it % before.size }
            .firstOrNull { it !in goneAt }
            ?.let(before::get)
        if (ahead == null) endedAhead = true
    }

    override fun seek(index: Int, positionMs: Long) = changing {
        calls += "seek $index $positionMs"
        if (index !in loaded.indices) return@changing
        val from = this.positionMs
        val other = index != this.index
        val warm = warmNextMs?.takeIf { index == this.index + 1 && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED }
        atItemEnd = false
        stalledUntil = Long.MIN_VALUE
        this.index = index
        anchor(positionMs)
        if (other || playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            error = null
            buffer(warm ?: bufferMs)
        } else if (seekMs > 0) {
            buffer(seekMs)
        }
        if (other) {
            val now = loaded[index]
            emit { it.onSongStarted(now, lap = false, natural = false) }
        } else {
            emit { it.onSeeked(from, positionMs) }
        }
    }

    override fun setPlaybackParameters(parameters: PlaybackParameters) = changing {
        calls += "speed ${parameters.speed}"
        anchor(heardMs)
        playbackParameters = parameters
    }

    /** As GaplessEngine: a pause still untold when the queue's end parks the player stays the queue's end once told (fx3 item 1). */
    override fun pauseAtQueueEnd() {
        if (playWhenReady) setPlayWhenReady(false)
        parking = heardPlay
        pausedFor = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
    }

    private var heardPlay = false
    private var parking = false

    override fun setPlayWhenReady(play: Boolean) = changing {
        calls += "play $play"
        reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        // Played after its own pause at a song's end, it goes on to the next song from its start, as ExoPlayer does.
        if (play && atItemEnd && index < loaded.lastIndex) {
            index++
            anchor(0)
            val now = loaded[index]
            emit { it.onSongStarted(now, lap = false, natural = true) }
        }
        if (play) atItemEnd = false
        if (play && playbackState == Player.STATE_IDLE && loaded.isNotEmpty()) buffer()
        anchor(heardMs)
        playWhenReady = play
    }

    override fun prepare() = changing {
        calls += "prepare"
        if (playbackState == Player.STATE_IDLE && loaded.isNotEmpty()) buffer()
    }

    override fun stop() = changing {
        calls += "stop"
        anchor(heardMs)
        playbackState = Player.STATE_IDLE
    }

    override fun release() {
        calls += "release"
        released = true
        listeners.clear()
    }

    override fun setRepeat(repeat: Repeat) {
        calls += "repeat $repeat"
        this.repeat = repeat
    }

    override fun setOffload(allowed: Boolean) {
        calls += "offload $allowed"
        offload = allowed
    }

    override fun setGapless(on: Boolean) {
        calls += "gapless $on"
        gapless = on
    }

    override fun setPauseAtEndOfItems(pause: Boolean) {
        calls += "pauseAtEnd $pause"
        // Within [READ_AHEAD_MS] of its song's end, with a song after it, ExoPlayer reads that song already: pause-at-end
        // set then flushes the player, which buffers again where it was (Media3's setPauseAtEndOfWindowInternal): a gap.
        val readingAhead = isPlaying && uid?.let { endOf(it) - heardMs <= READ_AHEAD_MS } == true && (index < loaded.lastIndex || repeat == Repeat.ALL)
        if (pause && !pauseAtEnd && readingAhead) {
            changing {
                anchor(heardMs)
                buffer()
            }
        }
        pauseAtEnd = pause
    }

    override fun setFocusHandled(handled: Boolean) {
        calls += "focus $handled"
        focusHandled = handled
    }

    override fun setAudioSessionId(id: Int) {
        calls += "session $id"
        sessionId = id
    }

    override fun setWakeMode(mode: Int) {
        calls += "wake $mode"
        wakeMode = mode
    }

    override fun addListener(listener: EngineListener) {
        listeners += listener
    }

    /**
     * The song cannot be read: the player stops with an error, as ExoPlayer does, telling the song after it as its next
     * (GaplessEngine's nextMediaItemIndex): round to the first with Repeat all, Repeat one moving on as off does.
     */
    fun fail() = changing {
        anchor(heardMs)
        playbackState = Player.STATE_IDLE
        val failed = LoadError()
        error = failed
        val next = when {
            index < loaded.lastIndex -> index + 1
            repeat == Repeat.ALL -> 0
            else -> C.INDEX_UNSET
        }
        emit { it.onError(failed, next) }
    }

    /** Virtual time moved on: buffering ends, and a song that reached its end goes on as ExoPlayer would. */
    fun advance() {
        if (released) return
        if (playbackState == Player.STATE_BUFFERING && clock() >= readyAt) changing { playbackState = Player.STATE_READY }
        val length = uid?.let(endOf) ?: C.TIME_UNSET
        if (!isPlaying || length == C.TIME_UNSET || heardMs < length) return
        changing {
            val over = heardMs - length
            when {
                pauseAtEnd -> {
                    anchor(length)
                    playWhenReady = false
                    reason = Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
                }
                repeat == Repeat.ONE -> {
                    anchor(over)
                    val now = loaded[index]
                    emit { it.onSongStarted(now, lap = true, natural = true) }
                }
                index < loaded.lastIndex || repeat == Repeat.ALL -> {
                    index = if (index < loaded.lastIndex) index + 1 else 0
                    anchor(over)
                    val now = loaded[index]
                    emit { it.onSongStarted(now, lap = false, natural = true) }
                }
                else -> {
                    anchor(length)
                    playbackState = Player.STATE_ENDED
                    emit { it.onEnded() }
                }
            }
        }
    }

    /** The place set from now ([anchored]: how many times). */
    private var anchored = 0

    private fun anchor(positionMs: Long) {
        base = positionMs
        since = clock()
        anchored++
    }

    private fun buffer(ms: Long = bufferMs) {
        playbackState = Player.STATE_BUFFERING
        readyAt = clock() + ms
    }

    /**
     * [change], then the listeners hear about it, as ExoPlayer orders them: what the change told (a song started, an
     * error), then play-when-ready with its reason (noted as GaplessEngine notes it, and only when told), then playing or
     * not. Every event of the change is in line before the first is heard ([telling]).
     */
    private fun changing(change: () -> Unit) {
        if (released) return
        val wasPlaying = isPlaying
        val was = playWhenReady to reason
        // The place heard goes on from where it was as the player starts or stops playing, unless the change moved it: a
        // buffer's time is no time played, nor is a call's.
        val heard = heardMs
        val moves = anchored
        change()
        val play = playWhenReady
        val why = reason
        if (play to why != was) {
            telling.addLast {
                heardPlay = play
                if (!play) pausedFor = if (parking) Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM else why
                parking = false
                atItemEnd = !play && why == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
            }
        }
        if (isPlaying != wasPlaying) {
            if (anchored == moves) anchor(heard)
            if (isPlaying) stalledUntil = maxOf(stalledUntil, clock() + resumeMs)
            val playing = isPlaying
            emit { it.onPlayingChanged(playing) }
        }
        emit { it.onChanged() }
        tell()
    }

    private fun emit(event: (EngineListener) -> Unit) = telling.addLast { listeners.toList().forEach(event) }

    /**
     * Events in line and not yet heard by every listener, and whether they are being told now ([tell]): one put in line
     * meanwhile (a listener changed the player as it heard another) waits for every one before it, as Media3's ListenerSet
     * holds a recursive flush, so the player reads changed before its listeners hear of it.
     */
    private val telling = ArrayDeque<() -> Unit>()
    private var flushing = false

    private fun tell() {
        if (flushing) return
        flushing = true
        try {
            while (telling.isNotEmpty()) telling.removeFirst()()
        } finally {
            flushing = false
            telling.clear()
        }
    }

    companion object {
        const val BUFFER_MS: Long = 100

        /** How near its end a song's last samples are read, about Media3's longest audio track buffer (750 ms). */
        const val READ_AHEAD_MS: Long = 750
    }
}

/**
 * The main thread a live Camp's loop runs on ([app.lyrify.player.CampFront], mt1), on virtual time: a coroutine started or
 * woken there runs at once, up to its first wait, as on the main thread (a fade's first step set as the turn asks for it,
 * a turn woken by the player's event run inside that event); its waits on [dispatcher]'s virtual time.
 */
@kotlin.OptIn(InternalCoroutinesApi::class)
class MainFront(private val dispatcher: TestDispatcher) : CoroutineDispatcher(), Delay by dispatcher {
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = false

    override fun dispatch(context: CoroutineContext, block: Runnable) = dispatcher.dispatch(context, block)
}

/** Audio focus as Media3's AudioFocusManager gives it, by hand: granted unless [deny]; a call, ducking and losses on cue. */
class FakeFocus : FocusPort {
    lateinit var control: AudioFocusManager.PlayerControl
    var handled: Boolean = false
        private set
    var held: Boolean = false
        private set
    var requests: Int = 0
        private set
    var deny: Boolean = false
    var released: Boolean = false
        private set

    override fun setHandled(handled: Boolean) {
        this.handled = handled
    }

    override fun update(playWhenReady: Boolean, playbackState: Int): Int {
        if (!handled || playbackState == Player.STATE_IDLE) {
            held = false
            return AudioFocusManager.PLAYER_COMMAND_PLAY_WHEN_READY
        }
        if (!playWhenReady) return AudioFocusManager.PLAYER_COMMAND_PLAY_WHEN_READY
        if (held) return AudioFocusManager.PLAYER_COMMAND_PLAY_WHEN_READY
        requests++
        if (deny) return AudioFocusManager.PLAYER_COMMAND_DO_NOT_PLAY
        held = true
        return AudioFocusManager.PLAYER_COMMAND_PLAY_WHEN_READY
    }

    override fun release() {
        released = true
        held = false
    }

    /** A phone call: focus lost for a while. */
    fun callStarts() = control.executePlayerCommand(AudioFocusManager.PLAYER_COMMAND_WAIT_FOR_CALLBACK)

    fun callEnds() = control.executePlayerCommand(AudioFocusManager.PLAYER_COMMAND_PLAY_WHEN_READY)

    fun duck(on: Boolean) = control.setVolumeMultiplier(if (on) 0.2f else 1f)

    /** Another app plays: focus lost for good. */
    fun lose() {
        held = false
        control.executePlayerCommand(AudioFocusManager.PLAYER_COMMAND_DO_NOT_PLAY)
    }
}

/** What the engine told its listeners, in order. */
class Heard : EngineListener {
    val events = mutableListOf<String>()
    val starts get() = events.filter { it.startsWith("start") }

    /** How often the session was told to read the state again. */
    var changes: Int = 0
        private set

    override fun onChanged() {
        changes++
    }

    override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
        events += "start $uid" + (if (lap) " lap" else "") + (if (natural) " natural" else "")
    }

    override fun onSeeked(fromMs: Long, toMs: Long) {
        events += "seeked $toMs"
    }

    override fun onPlayingChanged(playing: Boolean) {
        events += "playing $playing"
    }

    override fun onEnded() {
        events += "ended"
    }

    override fun onError(error: PlaybackException, next: Int) {
        events += "error $next"
    }
}

/** [count] made-up test tones of [lengthMs] each, as an album's tracks when [album] is named. */
fun tones(count: Int, lengthMs: Long = 60_000, album: String? = null): List<Song> =
    (1..count).map { song("Music/Fade Test/%02d Tone %d.flac".format(it, it), album = album, track = it, durationMs = lengthMs) }

val PLAYLIST: QueueSource = QueueSource(SourceKind.PLAYLIST, "playlist:fade", "Fade test")
val ALBUM: QueueSource = QueueSource(SourceKind.ALBUM, "album:fade", "Fade Test")

/**
 * The crossfade engine over fake players on virtual time ([scope]'s scheduler): a queue of [songs] from [source],
 * loaded from its first song and playing unless [play] is false. A song's length is its library length unless [files]
 * gives the decoded one (by its place in [songs]), and its file ends there unless [ends] says sooner. [before] runs
 * before the load, to listen from the first song. The players' time runs every [STEP_MS].
 */
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class FadeRig(
    private val scope: TestScope,
    crossfadeSeconds: Int,
    val songs: List<Song> = tones(4),
    source: QueueSource = PLAYLIST,
    play: Boolean = true,
    private val files: Map<Int, Long> = emptyMap(),
    private val ends: Map<Int, Long> = emptyMap(),
    before: (FadeRig) -> Unit = {},
) {
    val clock: () -> Long = { scope.testScheduler.currentTime }
    val queue: Queue = QueueBook().play(songs.map { it.ref }, 0, source, now = 1).book.current!!
    val uids: List<Long> = queue.items.map { it.uid }
    private val byUid: Map<Long, Song> = songs.associateBy { it.ref }.let { byRef -> queue.items.associate { item -> item.uid to byRef.getValue(item.song) } }
    private val placeOf: Map<Long, Int> = uids.withIndex().associate { (at, uid) -> uid to at }
    val slots = mutableListOf<FakeSlot>()
    val focus = FakeFocus()
    var mayFade: (Long, Long) -> Boolean = { _, _ -> true }
    var speeds: (Long) -> PlaybackParameters? = { null }
    var places: (Long, Long) -> Long? = { _, _ -> null }
    val heard = Heard()
    private fun decoded(uid: Long): Long = files[placeOf[uid]] ?: songOf(uid).durationMs
    val engine = CrossfadeEngine(
        newSlot = {
            FakeSlot(slots.size, clock, ::decoded, tagOf = { songOf(it).durationMs }, endOf = { ends[placeOf[it]] ?: decoded(it) }).also { slots += it }
        },
        itemOf = { item -> MediaItem.Builder().setMediaId("${item.uid}").setMediaMetadata(MediaMetadata.Builder().setDurationMs(item.song.durationMs).build()).build() },
        rules = object : FadeRules {
            override fun mayFade(from: Long, to: Long): Boolean = this@FadeRig.mayFade(from, to)

            override fun parametersOf(uid: Long): PlaybackParameters? = speeds(uid)

            override fun placeOf(uid: Long, durationMs: Long): Long? = places(uid, durationMs)
        },
        focusOf = { control -> focus.also { it.control = control } },
        scope = scope.backgroundScope,
        clock = clock,
        later = { task -> scope.backgroundScope.launch { task() } },
    )

    init {
        engine.addListener(heard)
        engine.setCrossfade(crossfadeSeconds)
        scope.backgroundScope.launch {
            while (true) {
                delay(STEP_MS)
                slots.toList().forEach { it.advance() }
            }
        }
        before(this)
        engine.load(uids.map { Projected(it, songOf(it)) }, 0, 0)
        if (play) engine.setPlayWhenReady(true)
        scope.runCurrent()
    }

    fun songOf(uid: Long): Song = byUid[uid] ?: slots.firstNotNullOf { it.songs[uid] }

    /** The players not let go. */
    val live: List<FakeSlot> get() = slots.filterNot { it.released }

    /** The two players of a fade in [of], the older first; the test fails unless there are two. */
    fun two(of: List<FakeSlot>): Pair<FakeSlot, FakeSlot> {
        assertEquals("players", 2, of.size)
        return of[0] to of[1]
    }

    /** The player made [n]th (from 0); the test fails if it never was. */
    fun made(n: Int): FakeSlot {
        assertTrue("player ${n + 1} was never made", n < slots.size)
        return slots[n]
    }

    fun run(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    /** Runs until the song playing is [ms] of time from its end, at its speed, once it plays (a buffer's time is no time played). */
    fun runToLeft(ms: Long) {
        while (engine.playWhenReady && engine.isLoading) run(STEP_MS)
        run(((engine.durationMs - engine.positionMs) / engine.playbackParameters.speed).toLong() - ms)
    }

    /** "start <uid>" as [Heard] notes it, for song [n] of the queue (from 0). */
    fun start(n: Int, natural: Boolean = false, lap: Boolean = false): String =
        "start ${uids[n]}" + (if (lap) " lap" else "") + (if (natural) " natural" else "")

    companion object {
        const val STEP_MS: Long = 5
    }
}

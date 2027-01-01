package app.lyrify.cast

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import app.lyrify.audio.nextIndexFor
import app.lyrify.player.Edit
import app.lyrify.player.EngineListener
import app.lyrify.player.PlaybackEngine
import app.lyrify.player.Projected
import app.lyrify.player.Repeat
import app.lyrify.player.edited
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Songs handed to the TV after the one playing, so it goes on while the phone sleeps. */
private const val AHEAD: Int = 5

/** How often the TV is asked how it stands while it plays or loads. */
private const val LOOK_MS: Long = 5_000

/** A failure the TV doesn't name a song for is told this long before how it stands, at most. */
private const val FAILED_MS: Long = 2 * LOOK_MS

/** A song that hasn't begun on the TV after this doesn't play there. */
const val START_MS: Long = 20_000

/** A TV that has said nothing for this long is gone. */
const val LOST_MS: Long = 60_000

/** A song left this close to its length played to its end: the place is only as fresh as the TV's last word. */
private const val END_NEAR_MS: Long = LOOK_MS + 3_000

/** A song that waits on the TV is told again after this at the earliest. */
private const val WAITS_MS: Long = 1_000

/** A place this far from where it should be was moved to on the TV. */
private const val MOVED_MS: Long = 4_000

/** The songs of the queue made ready for the TV. */
interface TvSongs {
    /**
     * [item] at addresses of its own from now on; null when the phone has no file of it to give (gone, or still arriving).
     * Called on the main thread, works off it. Cancelled, it leaves no address behind.
     */
    suspend fun ready(item: Projected): TvSong?

    /** Takes back [song]'s addresses, the cover's too. */
    fun forget(song: TvSong)
}

/**
 * The player on a TV: the whole queue as KJB has it, the song playing and [AHEAD] more of it handed to the TV through
 * [port], and what the TV says of them told as a player's own events. Another song is always a new load. The place runs on
 * by the phone's [clock] between the TV's words. A song that can't go on there stands paused with its [stuck]; nothing is
 * skipped, and no [error] is told, which would. [phoneOnly] songs are never handed over. Whoever listens to the port
 * passes on what is said of the songs; [gone] is told when nothing of KJB's plays there any more. Main thread.
 */
@OptIn(UnstableApi::class)
class TvEngine(
    private val port: TvPort,
    private val itemOf: (Projected) -> MediaItem,
    private val phoneOnly: (Projected) -> Boolean,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val log: TvLog,
    private val gone: (TvLeft) -> Unit,
) : PlaybackEngine {
    private enum class Phase { IDLE, LOADING, PLAYING, PAUSED, ENDED, STUCK, LOST }

    /** A song the TV has, by the call that handed it over. */
    private class Given(val item: Projected, val song: TvSong, val call: Long)

    private val listeners = mutableListOf<EngineListener>()
    private val news = ArrayDeque<(EngineListener) -> Unit>()
    private var telling = false
    private var toldPlaying = false

    /** The connection to the TV is broken: nothing is asked of it. */
    private var lost = false

    private var queue: List<Projected> = emptyList()
    private var repeat = Repeat.OFF
    private var phase = Phase.IDLE

    /** Where the songs are made ready; null while the phone has no address the TV could read them at. */
    private var songs: TvSongs? = null

    /** What the TV has: the song playing first, then those after it. Empty while it has none of this queue. */
    private var given: List<Given> = emptyList()

    /** What the TV had as the phone's address went: it may play on from what it has loaded, and is asked once it is back. */
    private var left: List<Given> = emptyList()

    /** That question's call, 0 when there is none: the song goes over anew from where the TV says it is. */
    private var followCall = 0L

    /** Songs the TV is done with, taken back at its next word: it may still be reading them. */
    private var past: List<TvSong> = emptyList()

    /** Songs the TV couldn't take before their turn: none is handed over past one, and at its turn it is tried again. */
    private var bad: Set<Long> = emptySet()

    /** How many songs to come may be handed over. */
    private var most = AHEAD

    /** Songs to come whose details changed: handed over anew. */
    private var stale: Set<Long> = emptySet()

    /** When a song failed that the TV doesn't name, since the last load. */
    private var failedAt: Long? = null

    /** The TV was asked for its word on that failure by this call; the song playing going on after it, the failure is of one to come. */
    private var failedCall = 0L
    private var failedAhead = false

    /** The TV goes from the song before to the one playing by itself: it may take neither a pause nor a jump till that plays or stands paused. */
    private var changing = false

    /** The songs to come may not be on the TV as the queue has them: seen to once it says which song it is on. */
    private var behind = false

    /** The calls since the last load that took songs from the TV. */
    private var removals: Set<Long> = emptySet()

    /** Nobody knows which songs to come the TV has: at its next word it gets the one playing anew, and them after it. */
    private var anew = false

    /** The TV may have songs of KJB's: it is emptied before it is left with none. */
    private var holding = false

    /** The last load on this connection, 0 before the first: what is on the TV before it is not in its way. */
    private var handed = 0L

    /** What the TV has is somebody else's. */
    private var theirs = false

    /** What the TV plays is KJB's to stop: handed over on this connection, and not somebody else's by now. */
    val ours: Boolean get() = handed > 0 && !theirs

    /** The last load, and the last call that said whether to play: what the TV said before them says nothing of either. */
    private var loadCall = Long.MAX_VALUE
    private var playCall = 0L
    private var seekCall = 0L

    /** Asked since the load and before the TV answered it, or while the connection was broken: made once it takes calls. */
    private var playOwed = false
    private var seekOwed = false

    /** The TV refused the last pause, and is asked for it once more. */
    private var pausedAgain = false

    /** The TV waits with the song: paused, and it will play ([TvReport.willPlay]). Google's never says so. And when that was last told. */
    private var waits = false
    private var waitsAt = 0L

    /** The last load was refused, or its answer lost: the TV's next word says whether it took it. */
    private var loadRefused = false

    /** The newest call the TV has answered. */
    private var answered = 0L

    /** Whether the TV asked the phone for a song since the last load. */
    private var fetched = false
    private var heardAt = 0L
    private var baseMs = 0L
    private var since = 0L

    /** When the connection last broke. */
    private var lostAt = 0L

    /** When the connection broke while a song played, and how long it was broken, till the TV's first word after. */
    private var brokeAt: Long? = null
    private var awayMs = 0L
    private var lengthMs: Long? = null
    private var loading: Job? = null
    private var filling: Job? = null
    private var starting: Job? = null
    private var looking: Job? = null

    private val _stuck = MutableStateFlow<TvStuck?>(null)

    /** How often the song playing got stuck since it was picked or last played. */
    private var tries = 0

    /** The song playing was to play as it got stuck: the pause since is not the person's, so another song picked plays. */
    private var goesOn = false

    /** The song playing that can't go on, and why. */
    val stuck: StateFlow<TvStuck?> = _stuck.asStateFlow()

    /** The song before got stuck and hasn't played since: set while listeners hear of the new start, as [stuck] is gone by then. */
    var leftStuck = false
        private set

    override var items: List<MediaItem> = emptyList()
        private set
    override var loaded: List<Long> = emptyList()
        private set
    override var index: Int = -1
        private set
    override var playWhenReady: Boolean = false
        private set
    override val positionMs: Long
        get() = if (isPlaying) (baseMs + clock() - since).coerceAtMost(maxOf(baseMs, lengthMs ?: Long.MAX_VALUE)) else baseMs
    override val playbackState: Int
        get() = when (phase) {
            Phase.IDLE -> Player.STATE_IDLE
            Phase.LOADING, Phase.LOST -> Player.STATE_BUFFERING
            Phase.PLAYING, Phase.PAUSED, Phase.STUCK -> Player.STATE_READY
            Phase.ENDED -> Player.STATE_ENDED
        }
    override val isPlaying: Boolean get() = phase == Phase.PLAYING && playWhenReady
    override val isLoading: Boolean get() = phase == Phase.LOADING
    override val suppression: Int get() = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    override val error: PlaybackException? get() = null
    override val audioSessionId: Int get() = C.AUDIO_SESSION_ID_UNSET
    override val bufferedMs: Long get() = positionMs
    override val durationMs: Long get() = lengthMs ?: C.TIME_UNSET

    // The TV plays each song as it is; the sleep timer's fade must not turn the TV itself down.
    override val playbackParameters: PlaybackParameters get() = PlaybackParameters.DEFAULT
    override var volume: Float = 1f

    override fun setPlaybackParameters(parameters: PlaybackParameters) = Unit

    override fun setOffload(allowed: Boolean) = Unit

    override fun setGapless(on: Boolean) = Unit

    override fun addListener(listener: EngineListener) {
        listeners += listener
    }

    override fun carries(at: Int, item: Projected): Boolean = items[at] == itemOf(item)

    override fun load(items: List<Projected>, index: Int, positionMs: Long) = turn {
        val had = loaded.isNotEmpty()
        hold(items, items.map(itemOf))
        bad = emptySet()
        if (items.isEmpty() || index < 0) {
            this.index = -1
            quiet()
            stand(Phase.IDLE, 0)
            playWhenReady = false
            if (had) tell { it.onEnded() }
        } else {
            start(index, positionMs)
        }
    }

    override fun apply(edit: Edit) = applyAll(listOf(edit))

    override fun applyAll(edits: List<Edit>) = turn {
        val playing = queue.getOrNull(index)
        val rest = queue.drop(index + 1).map { it.uid }
        hold(queue.edited(edits) { it }, items.edited(edits, itemOf))
        val again = edits.flatMapTo(HashSet()) { edit ->
            when (edit) {
                is Edit.Replace -> listOf(edit.item.uid)
                is Edit.Refresh -> edit.items.map { it.uid }
                is Edit.Remove, is Edit.Insert, is Edit.Move -> emptyList()
            }
        }
        bad = bad - again
        stale = stale + again
        index = loaded.indexOf(playing?.uid)
        when {
            playing == null -> Unit
            // As a player goes on when its song is taken from under it; the bridge moves off it first.
            index < 0 -> rest.firstOrNull { it in loaded }?.let { start(loaded.indexOf(it), 0) } ?: ended(0)
            queue[index].song.path != playing.song.path && phase != Phase.IDLE -> {
                rest()
                give()
            }
            else -> fill()
        }
    }

    override fun seek(index: Int, positionMs: Long) = turn {
        if (index !in queue.indices) return@turn
        if (index != this.index) return@turn start(index, positionMs)
        val from = this.positionMs
        baseMs = positionMs
        since = clock()
        tell { it.onSeeked(from, positionMs) }
        when {
            phase == Phase.IDLE || phase == Phase.STUCK || loading?.isActive == true -> Unit
            given.isEmpty() -> give()
            else -> {
                seekOwed = true
                pay()
            }
        }
    }

    override fun jump(index: Int, positionMs: Long) = turn {
        if (phase == Phase.STUCK && index != this.index && index in queue.indices) playWhenReady = goesOn
        seek(index, positionMs)
    }

    override fun setPlayWhenReady(play: Boolean) = turn {
        goesOn = false
        // After Stop, as the phone's player: it makes itself ready.
        if (play && phase == Phase.IDLE && index >= 0) {
            playWhenReady = true
            return@turn give()
        }
        if (play == playWhenReady) return@turn
        rest()
        playWhenReady = play
        pausedAgain = false
        when {
            phase == Phase.IDLE || phase == Phase.ENDED || loading?.isActive == true -> Unit
            phase == Phase.STUCK || given.isEmpty() && left.isEmpty() -> if (play && index >= 0) give()
            else -> {
                playOwed = true
                pay()
            }
        }
    }

    override fun pauseAtQueueEnd() = setPlayWhenReady(false)

    override fun prepare() = turn { if (phase == Phase.IDLE && index >= 0) give() }

    override fun stop() = turn {
        if (phase == Phase.IDLE) return@turn
        rest()
        quiet()
        stand(Phase.IDLE, baseMs)
    }

    override fun release() {
        stopWaiting()
        listeners.clear()
        cutFrom(0)
        gaveBack()
    }

    override fun setRepeat(repeat: Repeat) = turn {
        this.repeat = repeat
        fill()
    }

    /** No more than [songs] after the one playing are on the TV from now on: the music doesn't go past them by itself. */
    fun handAhead(songs: Int) = turn {
        most = songs.coerceAtMost(AHEAD)
        fill()
    }

    // What the TV and its connection say

    /** Songs are made ready by [songs] from now on, none while null: the addresses before are gone, so the song playing is handed over anew at its place, after a break at the TV's. */
    fun serve(songs: TvSongs?) = turn {
        this.songs = songs
        if (followCall != 0L) return@turn
        if (phase == Phase.STUCK) {
            // Nothing of it can be read there any more: Play hands it over, and played there by its remote it would sound unseen.
            empty()
            given = emptyList()
            loadCall = Long.MAX_VALUE
        }
        val had = given.takeWhile { it.call <= answered }
        val played = isPlaying
        given = emptyList()
        past = emptyList()
        if (phase == Phase.LOADING || phase == Phase.PLAYING || phase == Phase.PAUSED) {
            rest()
            give()
        }
        // The phone's network may go a moment before the connection breaks.
        if (had.isNotEmpty() && (lost || songs == null)) {
            left = had
            if (!lost) brokeAt = if (played) clock() else null
        }
    }

    /**
     * The connection broke: the place stands where the song should be by now, as nobody knows how long it goes on. What the
     * TV hadn't answered is asked again once it is back.
     */
    fun broken() = turn {
        lost = true
        behind = true
        lostAt = clock()
        // Broken again before the TV has said a word: the time since the first break counts.
        if (left.isEmpty() && awayMs == 0L) brokeAt = if (isPlaying) clock() else null
        stopWaiting()
        val sure = given.takeWhile { it.call <= answered }.size
        if (sure < given.size || removals.any { it > answered }) anew = true
        cutFrom(sure)
        if (answered < seekCall) seekOwed = true
        if (answered < playCall) playOwed = true
        if (phase == Phase.LOADING || phase == Phase.PLAYING || phase == Phase.PAUSED) stand(Phase.LOST, positionMs)
    }

    /** The TV takes calls: a new connection, or the one from before ([back]), where it says how it stands. */
    fun connected(back: Boolean) = turn {
        // Nothing was heard meanwhile: a failure is as fresh as it was.
        if (lost) failedAt = failedAt?.let { it + clock() - lostAt }
        lost = false
        if (!back) {
            holding = false
            handed = 0
            theirs = false
        }
        when {
            // Nothing is told of a load under way as it broke: it is made anew.
            phase == Phase.LOST && given.isEmpty() && left.isEmpty() -> give()
            phase == Phase.LOST -> {
                stand(Phase.LOADING, baseMs)
                awayMs = brokeAt?.let { clock() - it } ?: 0
                await()
                val ask = port.ask()
                if (left.isNotEmpty() || followCall != 0L) followCall = ask
                if (left.isNotEmpty()) {
                    given = left
                    left = emptyList()
                    loadCall = given.first().call
                }
            }
            given.isEmpty() && loading?.isActive != true -> empty()
        }
    }

    /** The TV asked the phone for a song. */
    fun fetched() {
        fetched = true
    }

    /** The call numbered [call] did nothing, or nobody knows: the TV's next word says how it stands. */
    fun refused(call: Long, code: String?) = turn {
        log.refused(call, code)
        if (lost) return@turn
        if (call == loadCall) {
            loadRefused = true
        } else if (call == playCall && !playWhenReady && !pausedAgain) {
            // It was going to the next song, say: a sleep timer that is over by now asks no second time itself.
            pausedAgain = true
            playOwed = true
        }
        if (given.isNotEmpty() && call in removals) {
            anew = true
            // Alone, or a TV that takes no changes would get the song playing anew without end.
            ahead().firstOrNull()?.let { bad = bad + it.uid }
        }
        // Songs to come that may not be there: handed over again at the next change, and never twice. Till then the song playing
        // is the last there: at its end the next one is loaded, after a short silence.
        val at = given.indexOfFirst { it.call == call }
        if (at > 0) dropFrom(at)
    }

    /** The TV couldn't play the song [uid] that [call] handed it; one of a load that is gone by now is no news. */
    fun failed(uid: Long?, call: Long?, code: String?) = turn {
        val at = given.indexOfFirst { it.call == call && it.item.uid == uid }
        // The TV went on to that song before it said so. One no longer in the queue is no news: how the TV stands is told next.
        val next = at == 1 && endedItself() && uid in loaded
        log.failed(uid.takeIf { at == 0 || next }, code)
        // How it stands it says once it is back.
        if (lost || followCall != 0L) return@turn
        when {
            // Which one it doesn't say: how it stands does.
            call == null -> {
                failedAt = clock()
                failedAhead = false
                failedCall = port.ask()
            }
            at == 0 -> stick(refusal())
            next -> {
                goOn(natural = true, 0)
                stick(refusal())
            }
            at > 0 -> {
                bad = bad + given[at].item.uid
                fill()
            }
        }
    }

    fun report(report: TvReport) {
        log.report(report)
        if (lost) return
        if (report.answered >= handed) theirs = report.theirs
        if (theirs && handed > 0) {
            // Not even a pause is asked any more.
            turn {
                rest()
                cutFrom(0)
                holding = false
                handed = 0
                loadCall = Long.MAX_VALUE
            }
            return gone(TvLeft.TAKEN)
        }
        if (report.answered < loadCall) return
        answered = report.answered
        heardAt = clock()
        gaveBack()
        if (followCall != 0L) {
            if (report.answered < followCall) return
            // Without the phone it couldn't go on: no fault of the song, and none that has ended meanwhile is played over.
            // One that failed itself has not ended, whatever the clock says.
            val failed = report.idle == TvIdle.FAILED && report.uid == given.firstOrNull()?.item?.uid
            if (gaveUp(report) && (failed || seekOwed || awayMs == 0L || !endedItself())) return turn { give() }
        }
        if (loadRefused && followCall == 0L) {
            loadRefused = false
            // Idle, though on the same song: the round of Repeat one before this one.
            if (report.doing == TvDoing.IDLE || report.uid != given.first().item.uid) return turn { stick(TvTrouble.NO_ANSWER) }
        }
        val on = when {
            report.uid != null -> given.indexOfFirst { it.item.uid == report.uid }
            report.idle == TvIdle.FINISHED -> given.indexOfLast { it.call <= report.answered }
            else -> 0
        }
        val at = when {
            on >= 0 && given.take(on + 1).all { it.item.uid in loaded } -> on
            // Stopped, or idle without a word why, on a song KJB doesn't have there any more: nothing starts for it.
            report.doing == TvDoing.IDLE && (report.idle == null || report.idle == TvIdle.STOPPED) -> 0
            // Picked with a remote, or come up unheard, whether it plays, ended or failed. One that failed is loaded once more, and is then the one that is stuck.
            else -> return elsewhere(report)
        }
        // Left before its end, just after one failed: the TV couldn't play it and went past it. A next song after one that had played on is the remote's.
        val passed = failedAt?.let { clock() - it <= FAILED_MS } == true && (at > 1 || at == 1 && !failedAhead && !endedItself())
        // Songs that passed while the phone heard nothing: each is told of on its own.
        for ((hop, next) in given.drop(1).take(if (passed) at - 1 else at).withIndex()) {
            // Taken out by whoever heard of the one before.
            if (next.item.uid !in loaded) return elsewhere(report)
            turn { goOn(natural = hop > 0 || endedItself(), if (hop == at - 1) report.positionMs ?: 0 else 0) }
            // Whoever heard of it went to another song: what the TV says is of the one before.
            if (given.firstOrNull() !== next) return
        }
        if (passed) return turn { stick(TvTrouble.CANT_PLAY) }
        if (report.answered >= failedCall && (report.doing == TvDoing.PLAYING || report.doing == TvDoing.PAUSED)) failedAhead = true
        turn {
            when {
                report.trouble != null -> if (phase != Phase.STUCK) {
                    followCall = 0
                    starting?.cancel()
                    stick(report.trouble, report.positionMs ?: positionMs)
                }
                followCall != 0L && gaveUp(report) -> if (at == 0) finished() else give()
                report.doing != TvDoing.IDLE && followCall != 0L -> {
                    if (!seekOwed && report.answered >= seekCall) report.positionMs?.let { baseMs = it }
                    if (!playOwed && report.answered >= playCall) playWhenReady = report.willPlay
                    give()
                }
                report.doing != TvDoing.IDLE -> {
                    stands(report)
                    if (anew) {
                        give()
                    } else if (behind) {
                        behind = false
                        fill()
                    }
                }
                report.idle == TvIdle.FINISHED -> finished()
                // The song to come that it couldn't take, its turn come: tried once more, then it's the one that is stuck.
                report.idle == TvIdle.FAILED -> if (bad.isNotEmpty() && endedItself()) finished() else stick(refusal())
                // Stopped there, or it has nothing any more and doesn't say why; while a song loads that may still be the one before.
                report.idle == TvIdle.STOPPED || report.uid == null && (phase == Phase.PLAYING || phase == Phase.PAUSED) -> {
                    rest()
                    cutFrom(0)
                    holding = false
                    quiet()
                    playWhenReady = false
                    stand(Phase.PAUSED, baseMs)
                }
                // Idle on the song playing without a word why: it has as long to go on as to start.
                playWhenReady && (phase == Phase.PLAYING || phase == Phase.PAUSED) -> {
                    stand(Phase.LOADING, report.positionMs ?: positionMs)
                    await()
                }
            }
        }
    }

    /** The TV stands idle with a song it couldn't get, or with none and no word why. */
    private fun gaveUp(report: TvReport): Boolean = report.doing == TvDoing.IDLE && (report.idle == null || report.idle == TvIdle.FAILED)

    /** Whether the song playing ended by itself, not by a remote: it was near its length, or came near it while the connection was broken. */
    private fun endedItself(): Boolean = (lengthMs ?: queue.getOrNull(index)?.song?.durationMs)?.let { positionMs + awayMs >= it - END_NEAR_MS } == true

    /** On to the next song the TV has. */
    private fun goOn(natural: Boolean, positionMs: Long) {
        past = past + given.first().song
        given = given.drop(1)
        // What the TV said of the song before says nothing of this one.
        failedAhead = false
        changing = true
        seekOwed = false
        index = loaded.indexOf(given.first().item.uid)
        tries = 0
        lengthMs = null
        fetched = true
        baseMs = positionMs
        since = clock()
        val uid = loaded[index]
        tell { it.onSongStarted(uid, lap = false, natural = natural) }
        behind = true
    }

    /**
     * The TV is on a song KJB doesn't have there any more: one of the queue picked with a remote, or one taken out as it
     * began. One that failed before its turn and was passed now comes first: tried once more, it's the one that is stuck.
     * One that ended there unheard by the phone plays from its start. With nothing to come after the song playing, it plays
     * again on Repeat one; else the queue ends, or where that song can't have reached its end, it waits paused at its place.
     */
    private fun elsewhere(report: TvReport) = turn {
        val next = nextIndexFor(index, queue.size, repeat)
        val after = nextIndexFor(loaded.indexOf(given.last().item.uid), queue.size, repeat)
        val at = after?.takeIf { loaded[it] in bad } ?: loaded.indexOf(report.uid).takeIf { it >= 0 } ?: next ?: index.takeIf { repeat != Repeat.OFF }
        when {
            at != null -> start(at, if (loaded[at] == report.uid && report.idle != TvIdle.FINISHED) report.positionMs ?: 0 else 0, natural = at == next && endedItself())
            endedItself() -> ended(lengthMs ?: positionMs)
            else -> {
                rest()
                playWhenReady = false
                give()
            }
        }
    }

    private fun finished() {
        // It ran out: there is nothing to clear there.
        cutFrom(0)
        holding = false
        lengthMs?.let { baseMs = it }
        val next = nextIndexFor(index, queue.size, repeat)
        when {
            next != null -> start(next, 0, natural = true)
            repeat != Repeat.OFF -> start(index, 0, natural = true, lap = true)
            else -> ended(baseMs)
        }
    }

    private fun ended(positionMs: Long) {
        quiet()
        stand(Phase.ENDED, positionMs)
        tell { it.onEnded() }
    }

    /** The song playing as the TV has it. */
    private fun stands(report: TvReport) {
        val waited = waits
        if (report.doing != TvDoing.LOADING) changing = false
        if (seekOwed || playOwed) {
            pay()
        } else {
            val should = positionMs
            val settled = phase == Phase.PLAYING || phase == Phase.PAUSED
            val said = report.positionMs?.takeIf { report.answered >= seekCall }
            stand(phase, said ?: should)
            if (settled && !waited && said != null && abs(said - should) > MOVED_MS) tell { it.onSeeked(should, said) }
            if (report.answered >= playCall) playWhenReady = report.willPlay
        }
        report.durationMs?.let { lengthMs = it }
        _stuck.value = null
        val now = when (report.doing) {
            TvDoing.PLAYING -> Phase.PLAYING
            TvDoing.PAUSED -> Phase.PAUSED
            else -> Phase.LOADING
        }
        if (now != phase) {
            val at = if (now == Phase.PLAYING) baseMs else positionMs
            stand(now, at)
            if (now == Phase.PLAYING) tries = 0
            if (now == Phase.LOADING) await() else starting?.cancel()
        }
        waits = report.doing == TvDoing.PAUSED && report.willPlay
        if (waits && !waited) {
            waitsAt = clock()
        } else if (waited && (!waits || clock() - waitsAt >= WAITS_MS)) {
            waitsAt = clock()
            tell { it.onStood() }
        }
    }

    // What the TV is asked

    private fun start(at: Int, positionMs: Long, natural: Boolean = false, lap: Boolean = false) {
        val wasStuck = tries > 0
        index = at
        tries = 0
        lengthMs = null
        baseMs = positionMs
        val uid = loaded[at]
        tell {
            leftStuck = wasStuck
            it.onSongStarted(uid, lap, natural)
            leftStuck = false
        }
        give()
    }

    /** The song playing handed to the TV in place of all it had, at its place, playing or paused as asked. */
    private fun give() {
        stopWaiting()
        val item = queue[index]
        stand(Phase.LOADING, baseMs)
        _stuck.value = null
        bad = bad - item.uid
        left = emptyList()
        followCall = 0
        if (phoneOnly(item)) return stick(TvTrouble.PHONE_ONLY)
        cutFrom(0)
        loadCall = Long.MAX_VALUE
        if (lost) return stand(Phase.LOST, baseMs)
        await()
        val songs = songs ?: return
        loading = scope.launch {
            val song = songs.ready(item) ?: return@launch turn { stick(TvTrouble.NO_FILE) }
            fetched = false
            playOwed = false
            seekOwed = false
            loadCall = port.load(listOf(song), baseMs, playWhenReady)
            playCall = loadCall
            seekCall = loadCall
            handed = loadCall
            holding = true
            theirs = false
            loadRefused = false
            behind = false
            anew = false
            changing = false
            failedAt = null
            removals = emptySet()
            given = listOf(Given(item, song, loadCall))
            log.load(loadCall, song.type, item.song.sizeBytes, baseMs, playWhenReady)
            fill()
        }
    }

    /** What was asked while the TV couldn't be: now that it can. */
    private fun pay() {
        if (lost || changing || answered < loadCall) return
        if (seekOwed) seekCall = port.seek(loaded[index], baseMs)
        if (playOwed) playCall = port.setPlaying(playWhenReady)
        seekOwed = false
        playOwed = false
    }

    /** The songs after the one playing made to be on the TV what the queue has there. */
    private fun fill() {
        filling?.cancel()
        val songs = songs
        if (songs == null || given.isEmpty() || behind) return
        val wanted = ahead()
        val kept = given.drop(1).zip(wanted).takeWhile { (has, want) -> has.item.uid == want.uid && has.item.song.path == want.song.path && want.uid !in stale }.size
        stale = emptySet()
        if (given.size > 1 + kept) dropFrom(1 + kept)
        filling = scope.launch {
            for (item in wanted.drop(kept)) {
                val song = songs.ready(item) ?: break
                given = given + Given(item, song, port.append(listOf(song)))
                log.append(item.uid, song.type, item.song.sizeBytes)
            }
        }
    }

    /** The songs that come after the one playing on their own, as far as they can be handed over; none twice. */
    private fun ahead(): List<Projected> = generateSequence(nextIndexFor(index, queue.size, repeat)) { nextIndexFor(it, queue.size, repeat) }
        .takeWhile { it != index }
        .map { queue[it] }
        .takeWhile { it.uid !in bad && !phoneOnly(it) }
        .take(most)
        .toList()

    /** The songs the TV has from [at] on taken from it again; only [fill] hands over what is to be there. */
    private fun dropFrom(at: Int) {
        filling?.cancel()
        removals = removals + port.remove(given.drop(at).map { it.item.uid })
        cutFrom(at)
    }

    private fun cutFrom(at: Int) {
        past = past + given.drop(at).map { it.song }
        given = given.take(at)
    }

    /** The TV has nothing of KJB's any more; while the connection is broken, that waits till it is back. */
    private fun empty() {
        if (holding && !lost) {
            port.clear()
            holding = false
        }
    }

    /** The TV stops where it is, and what it had is taken back. */
    private fun quiet() {
        stopWaiting()
        empty()
        cutFrom(0)
        left = emptyList()
        followCall = 0
        loadCall = Long.MAX_VALUE
        _stuck.value = null
        gaveBack()
    }

    /** The song playing can't go on. With [there], its place on the TV, the TV keeps it: somebody may play it there. */
    private fun stick(why: TvTrouble, there: Long? = null) {
        val at = there ?: positionMs
        if (there == null) quiet()
        goesOn = playWhenReady
        playWhenReady = false
        stand(Phase.STUCK, at)
        _stuck.value = TvStuck(loaded[index], why, ++tries)
    }

    private fun refusal(): TvTrouble = if (fetched) TvTrouble.CANT_PLAY else TvTrouble.CANT_REACH

    private fun gaveBack() {
        songs?.let { past.forEach(it::forget) }
        past = emptyList()
    }

    /** The bounded wait for the song's start, and the looks at the TV while it loads or plays. */
    private fun await() {
        starting?.cancel()
        starting = scope.launch {
            delay(START_MS)
            turn { stick(if (answered < loadCall) TvTrouble.NO_ANSWER else refusal()) }
        }
        looking?.cancel()
        heardAt = clock()
        looking = scope.launch {
            while (true) {
                delay(LOOK_MS)
                when {
                    (phase == Phase.PAUSED || phase == Phase.STUCK) && !playWhenReady -> heardAt = clock()
                    clock() - heardAt > LOST_MS -> return@launch gone(TvLeft.LOST)
                    given.isNotEmpty() -> port.ask()
                }
            }
        }
    }

    private fun stopWaiting() {
        listOf(loading, filling, starting, looking).forEach { it?.cancel() }
    }

    // The player's own state

    private fun hold(queue: List<Projected>, items: List<MediaItem>) {
        this.queue = queue
        this.items = items
        loaded = queue.map { it.uid }
    }

    private fun stand(phase: Phase, positionMs: Long) {
        this.phase = phase
        waits = false
        awayMs = 0
        baseMs = positionMs
        since = clock()
    }

    /** The clock's place kept: what comes next stands or starts from there. */
    private fun rest() {
        baseMs = positionMs
        since = clock()
    }

    private fun tell(call: (EngineListener) -> Unit) {
        news += call
    }

    /** One change: made whole, then told; what a listener changes meanwhile is told after it. */
    private fun turn(change: () -> Unit) {
        change()
        val playing = isPlaying
        if (playing != toldPlaying) {
            toldPlaying = playing
            tell { it.onPlayingChanged(playing) }
        }
        tell { it.onChanged() }
        if (telling) return
        telling = true
        try {
            while (news.isNotEmpty()) news.removeFirst().let { call -> listeners.toList().forEach(call) }
        } finally {
            telling = false
        }
    }
}

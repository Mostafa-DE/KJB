package app.lyrify.huddle

import app.lyrify.library.SongRef
import app.lyrify.settings.CampSettings
import app.lyrify.player.CampCall
import app.lyrify.player.CampDriver
import app.lyrify.player.CampMoves
import app.lyrify.player.CampPlayerNow
import app.lyrify.player.CampTurns
import app.lyrify.player.FollowPort
import app.lyrify.player.HostMove
import app.lyrify.player.PausedBy
import app.lyrify.player.PlayerState
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.campEnded
import app.lyrify.player.campPlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlin.test.assertTrue

/**
 * A phone's player under a CampDriver, as CampHands drives Android's: the Camp's song put on in a queue of the Camp's
 * ([CampMoves.source]), sought, played or paused ([campPlay]) and held for a start, its place running on the test's [clock]
 * while it plays and stopping at its song's length ([lengthOf], 0 unknown), ended there as at its queue's end; what a turn
 * tells [camp] as CampHands tells it. Each turn's moves are kept, and what each end of the loop let go; [held] for a start;
 * [answers], when set, is the playWhenReady it tells after the moves; [waitPause], a Pause noted at a song's end, told once
 * by [now]. It stops at every song's end and ignores [CampMoves.pauseAtEnd] and [CampMoves.waits], where Android's player
 * pauses itself at the item's end or runs on into the next song.
 */
internal class FakeFollow(
    private val clock: () -> Long,
    private val camp: Camp,
    private val scope: CoroutineScope,
    private val lengthOf: (SongRef) -> Long = { 0 },
) : FollowPort {
    val applied = mutableListOf<CampMoves>()
    val hosting = mutableListOf<Boolean>()
    val ends = mutableListOf<HostMove?>()
    var answers: Boolean? = null
    var playWhenReady = false
        private set
    var queue: Queue? = null
        private set
    var held = false
    var waitPause = false
    private var placeMs = 0L
    private var since = 0L
    private var uids = 0L
    private var lengthMs = 0L
    private val sounds: Boolean get() = playWhenReady && !held && queue != null
    private val runMs: Long get() = placeMs + if (sounds) clock() - since else 0

    /** Played to its song's end, its length known. */
    val atEnd: Boolean get() = lengthMs > 0 && runMs >= lengthMs
    override val playing: Boolean get() = sounds && !atEnd
    val positionMs: Long get() = if (lengthMs > 0) minOf(runMs, lengthMs) else runMs

    /** The user's own Pause. */
    fun pause() {
        place()
        playWhenReady = false
    }

    private fun play() {
        place()
        playWhenReady = true
    }

    private fun place(toMs: Long = positionMs) {
        placeMs = toMs
        since = clock()
    }

    override fun now(): CampPlayerNow {
        val on = queue?.let { it.items.getOrNull(it.index) }
        val ended = campEnded(if (atEnd) PlayerState.ENDED else PlayerState.READY, false, playWhenReady, PausedBy.USER, positionMs, lengthMs)
        val noted = waitPause
        waitPause = false
        return CampPlayerNow(playWhenReady, PausedBy.USER, noted, false, playing, false, positionMs, 1f, lengthMs, ended, queue, on?.uid, queue?.items?.getOrNull(1)?.uid, 1f, false, held)
    }

    override fun apply(moves: CampMoves, hosting: Boolean): Boolean {
        applied += moves
        this.hosting += hosting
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
        moves.hold?.let { hold ->
            place()
            held = hold
        }
        val step = moves.step
        val source = moves.source
        if (step != null && source != null) {
            val song = step.play
            if (song != null) {
                lengthMs = lengthOf(song)
                place(step.seekTo ?: 0)
                queue = Queue("camp", source, listOfNotNull(song, step.next).map { QueueItem(++uids, it) })
            } else {
                step.seekTo?.let(::place)
            }
            when {
                step.held -> Unit
                held && step.playing -> {
                    place()
                    held = false
                }
                else -> campPlay(step, playWhenReady, onQueueSong = true)?.let { play -> if (play) play() else pause() }
            }
        }
        camp.filling(step?.filling == true)
        step?.done?.let(camp.files::played)
        return answers ?: playWhenReady
    }

    override fun end(waiting: HostMove?) {
        ends += waiting
        place()
        held = false
    }
}

/** One tick of [CampSim.moments]: hosts running as the tick began, hosts running at its end, listeners still running, and who sent a state. */
internal class CampTick(
    val at: Long,
    val began: Set<String>,
    val hosting: Set<String>,
    val listening: Set<String>,
    val stated: Set<String>,
)

/**
 * Net's phones (CampFakes.kt), each with a CampDriver over a [FakeFollow] while its Camp is live, as CampPart runs one on
 * Android (lyrify-bench handoff/ios/design.md 8.3 item 2): the Camp simulation for cases that give phones iPhone roles, on
 * the JVM and on the iOS simulator. [drivers], each phone's while its Camp is live; [stirred], its player moving by itself;
 * [lengths], each song's, unless a phone's own file is as long as [lengthsOn] says; only those in [heres] send HEREs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CampSim(
    private val scope: TestScope,
    names: List<String>,
    iphones: Set<String> = emptySet(),
    lengths: Map<SongRef, Long> = emptyMap(),
    lengthsOn: Map<String, Map<SongRef, Long>> = emptyMap(),
    heres: Set<String> = emptySet(),
) {
    val net = Net(scope, names, v43 = heres, iphones = iphones)
    val follows = names.associateWith { name ->
        FakeFollow(net[name].awakeMs, net[name].camp, scope.backgroundScope) { song -> lengthsOn[name]?.get(song) ?: lengths[song] ?: 0 }
    }
    val drivers = HashMap<String, CampDriver>()
    val stirred = names.associateWith { MutableStateFlow(0L) }

    init {
        names.forEach { name ->
            val camp = net[name].camp
            val follow = follows.getValue(name)
            scope.backgroundScope.launch {
                camp.view.map { it.phase in Camp.LIVE }.distinctUntilChanged().collectLatest { on ->
                    drivers.remove(name)
                    if (on) {
                        val turns = CampTurns(CampFollower { scope.currentTime * 1_000_000 }, net[name].files, { _, _, _, _ -> null }, follow.playWhenReady)
                        CampDriver(camp, turns, follow, { 0 }, net[name].bootMs).also { drivers[name] = it }.run(stirred.getValue(name))
                    }
                }
            }
        }
        scope.runCurrent()
    }

    operator fun get(name: String): Phone = net[name]

    /**
     * [ms] of the run, one tick at a time: who was already hosting and running, who is hosting and who is listening at its end, and who sent a state
     * during that tick. A frozen or offline phone is not running, so a host that stopped without a word holds nothing.
     * A frozen phone is not listening either: a suspended iPhone plays no audio.
     */
    fun moments(ms: Long): List<CampTick> {
        val out = ArrayList<CampTick>()
        var seen = net.sent.size
        var left = ms
        while (left > 0) {
            val began = runningHosts()
            val slice = minOf(TICK_MS, left)
            scope.advanceTimeBy(slice)
            scope.runCurrent()
            left -= slice
            val stated = net.sent.drop(seen).mapNotNull { sent -> (sent.message as? Message.CampState)?.let { sent.from } }.toSet()
            seen = net.sent.size
            out += CampTick(scope.currentTime, began, runningHosts(), listening(), stated)
        }
        return out
    }

    /** Hosting, and its process is running: online, not frozen. */
    private fun runningHosts(): Set<String> = net.phones.mapNotNull { (name, phone) ->
        name.takeIf { phone.view.phase == CampPhase.HOSTING && phone.link.online && !phone.link.frozen.value }
    }.toSet()

    /** Listening, and its process is running: not frozen, the same frozen test as [runningHosts]. */
    private fun listening(): Set<String> = net.phones.mapNotNull { (name, phone) ->
        name.takeIf { phone.view.phase == CampPhase.LISTENING && !phone.link.frozen.value }
    }.toSet()

    companion object {
        private const val TICK_MS: Long = 1_000
        val refs = listOf("Paper Lantern", "Brass Bell", "Copper Kettle", "Tin Whistle").map { SongRef("/Music/$it.mp3") }
        val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
        val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)
        val playing = CampNow(lantern, "h-lantern", 60_000, true, listOf(CampSong(bell, "h-bell")), queue = listOf(lantern to refs[0], bell to refs[1]))

        /**
         * Wren hosts on its Timeline from [now] and [members] listen, each phone's player under its CampDriver, the songs here
         * on all; those in [iphones] pass [RESUME_GAP_MS] (state table F-26), those in [heres] send HEREs; Wren's reads of
         * its songs take [songMs] by path; the [idle] phones are friends not in the Camp.
         */
        suspend fun TestScope.camped(
            members: List<String> = listOf("kit"),
            iphones: Set<String> = emptySet(),
            lengthsOn: Map<String, Map<SongRef, Long>> = emptyMap(),
            now: CampNow = playing,
            heres: Set<String> = emptySet(),
            songMs: Map<String, Long> = emptyMap(),
            idle: List<String> = emptyList(),
        ): CampSim {
            val sim = CampSim(this, listOf("wren") + members + idle, iphones, now.queue.associate { (song, ref) -> ref to song.durationMs }, lengthsOn, heres)
            (listOf("wren") + members + idle).forEach { sim[it].player.mine = mapOf("h-lantern" to refs[0], "h-bell" to refs[1]) }
            sim["wren"].player.now = now
            sim["wren"].player.songMs = songMs
            assertTrue(sim["wren"].camp.start(members.map { "f-$it" }, CampSettings()))
            runCurrent()
            members.forEach { member ->
                assertTrue(sim[member].camp.join(sim["wren"].view.campId!!))
                wait(2_000)
            }
            return sim
        }

        fun TestScope.wait(ms: Long) {
            advanceTimeBy(ms)
            runCurrent()
        }
    }
}

package app.lyrify.huddle

import app.lyrify.player.CampCall
import app.lyrify.player.CampDriver
import app.lyrify.player.CampMoves
import app.lyrify.player.CampPlayerNow
import app.lyrify.player.CampTurns
import app.lyrify.player.FollowPort
import app.lyrify.player.HostMove
import app.lyrify.player.PausedBy
import app.lyrify.player.Queue
import app.lyrify.player.QueueItem
import app.lyrify.player.campPlay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent

/**
 * A phone's player under a CampDriver, as CampHands drives Android's: the Camp's song put on in a queue of the Camp's
 * ([CampMoves.source]), sought, played or paused ([campPlay]) and held for a start, its place running on the test's [clock]
 * while it plays; what a turn tells [camp] as CampHands tells it. Each turn's moves are kept, and what each end of the
 * loop let go; [held] for a start; [answers], when set, is the playWhenReady it tells after the moves.
 */
internal class FakeFollow(private val clock: () -> Long, private val camp: Camp, private val scope: CoroutineScope) : FollowPort {
    val applied = mutableListOf<CampMoves>()
    val hosting = mutableListOf<Boolean>()
    val ends = mutableListOf<HostMove?>()
    var answers: Boolean? = null
    var playWhenReady = false
        private set
    var pausedFor = PausedBy.USER
        private set
    var queue: Queue? = null
        private set
    var held = false
    private var placeMs = 0L
    private var since = 0L
    private var uids = 0L

    val playing: Boolean get() = playWhenReady && !held && queue != null
    val positionMs: Long get() = placeMs + if (playing) clock() - since else 0

    /** The user's own Pause, or the player's own at a song's end ([PausedBy.CAMP]). */
    fun pause(by: PausedBy = PausedBy.USER) {
        place()
        playWhenReady = false
        pausedFor = by
    }

    fun play() {
        place()
        playWhenReady = true
    }

    private fun place(toMs: Long = positionMs) {
        placeMs = toMs
        since = clock()
    }

    override fun now(): CampPlayerNow {
        val on = queue?.let { it.items.getOrNull(it.index) }
        return CampPlayerNow(playWhenReady, pausedFor, false, false, playing, false, positionMs, 1f, 0, false, queue, on?.uid, queue?.items?.getOrNull(1)?.uid, 1f, false, held)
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

/**
 * Net's phones (CampFakes.kt), each with a CampDriver over a [FakeFollow] while its Camp is live, as CampPart runs one on
 * Android (lyrify-bench handoff/ios/design.md 8.3 item 2): the Camp simulation for cases that give phones iPhone roles, on the JVM and on the iOS
 * simulator. [drivers], each phone's while its Camp is live; [stirred], its player moving by itself.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CampSim(private val scope: TestScope, names: List<String>, iphones: Set<String> = emptySet()) {
    val net = Net(scope, names, iphones = iphones)
    val follows = names.associateWith { FakeFollow({ scope.currentTime }, net[it].camp, scope.backgroundScope) }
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
                        CampDriver(camp, turns, follow, { 0 }, { scope.currentTime + net.asleepMs }).also { drivers[name] = it }.run(stirred.getValue(name))
                    }
                }
            }
        }
        scope.runCurrent()
    }

    operator fun get(name: String): Phone = net[name]
}

@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.huddle.CampFollower
import kotlinx.coroutines.CoroutineScope
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** What became of the Camp's own Play: HELD, the phone keeps the sound and nothing changed; FAILED, KJB is paused for the phone. */
@HiddenFromObjC
enum class CampStart { STARTED, HELD, FAILED }

/**
 * A live Camp's hands on the iPhone's player, as Android's CampHands: a turn's moves done on the [engine] and the queues of
 * [core] in CampHands' order, what they ask of the Camp going to [camp]. The Camp's [play], its release run before the Play,
 * and [pause] go through the session. It tells [follower] each time the player is heard after a move, so its owner does not.
 * A move of the host's own ([CampMoves.make], [end]'s) is not made: every host follows its Timeline, so none comes.
 */
@HiddenFromObjC
class SlotFollow(
    private val engine: SlotEngine,
    private val core: PlayerCore,
    private val phone: PhoneStates,
    private val camp: CampSide,
    private val follower: CampFollower,
    private val scope: CoroutineScope,
    private val play: (release: () -> Unit) -> CampStart,
    private val pause: () -> Unit,
    private val speed: (Speed?) -> Unit,
    private val following: (Boolean) -> Unit,
    private val nowMs: () -> Long,
) : FollowPort {
    override fun now(): CampPlayerNow =
        CampPlayerNow(engine.playWhenReady, PausedBy.USER, false, false, engine.isPlaying, true, engine.positionMs, 1f, 0, false, core.book.value.current, null, null, 1f, false, false)

    override val playing: Boolean get() = false

    override fun apply(moves: CampMoves, hosting: Boolean): Boolean = engine.playWhenReady

    override fun end(waiting: HostMove?) = Unit
}

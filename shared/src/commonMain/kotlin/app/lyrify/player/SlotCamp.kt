@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Timeline
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** What the iPhone's player screen asks of a live Camp beside its view ([Camp.view]). */
@HiddenFromObjC
interface PlayerCamp {
    /** The live Camp's id, null outside one ([PlayerUiPort.liveCamp]). */
    val liveCamp: StateFlow<String?>

    /** The speed a live Camp plays at: 1, or the drift loop's; null outside one. */
    val speed: StateFlow<Speed?>
}

/**
 * The [camp] on the iPhone's player, as Android's CampPart: while it is live its loop ([CampDriver]) drives the [engine] and
 * the queues of [core] ([SlotFollow]), and what it asks of this phone's player and library is answered here. And KJB kept
 * running in the background while the Camp is live and silent ([CampHold]). A host always follows its Timeline, so the
 * calls to a host on its own queue ([CampView.ownQueue]) never come. [phone] is read once the player is made, as it takes
 * this for its own; [hashOf] reads a song's audio off the main thread; everything here runs on [scope]'s, but what the Camp
 * asks for.
 */
@HiddenFromObjC
class SlotCamp(
    private val camp: Camp,
    private val engine: SlotEngine,
    private val core: PlayerCore,
    private val phone: () -> PhoneStates,
    private val library: StateFlow<Library?>,
    private val favourites: Flow<List<SongRef>>,
    private val hashOf: suspend (Song) -> String?,
    /** Of copies alike, the one a Camp's song plays from (Android's, the one in the kjb folder). */
    private val preferred: (Song) -> Boolean,
    private val lateMs: () -> Long,
    private val scope: CoroutineScope,
    /** The clock that counts the phone's sleep. */
    private val bootMs: () -> Long,
    /** The clock that stands while the phone sleeps. */
    awakeNs: () -> Long,
) : CampPlayer, CampHold, PlayerCamp {
    val following = false
    override val liveCamp: StateFlow<String?> = MutableStateFlow(null)
    override val speed: StateFlow<Speed?> = MutableStateFlow(null)

    fun connect() = Unit

    fun stir() = Unit

    override val holds: Boolean get() = false

    override fun front(on: Boolean) = Unit

    override fun rerouted() = Unit

    override fun start(): Boolean = false

    override fun stop() = Unit

    override val spareMs: Long get() = PhoneStates.TASK_SPARE_MS

    override suspend fun callOutlived() = Unit

    override suspend fun playing(): CampNow? = null

    override suspend fun copy(song: CardSong, hash: String): CampCopy? = null

    override suspend fun campSong(song: SongRef): CampSong? = null

    override fun control(action: CampAction, positionMs: Long?) = Unit

    override fun endWith(songs: List<SongRef>) = Unit

    override fun keep(campId: String, hostName: String, songs: List<SongRef>) = Unit

    override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()

    override fun waitingMove(): Pair<Long, Long?>? = null

    override fun playNext(songs: List<SongRef>, play: Boolean) = Unit

    override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit

    override fun pick(hash: String, nth: Int) = Unit
}

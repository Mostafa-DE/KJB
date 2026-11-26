package app.lyrify.huddle

import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.CampSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

// STUB: the red step; the next commit fills it in.

data class CampPlace(val index: Int, val song: CardSong, val hash: String, val positionMs: Long, val startedAt: Long)

fun campPlace(state: Message.CampState, serverNow: Long): CampPlace? = null

fun Message.CampState.rebased(serverNow: Long): Message.CampState = this

class CampClock {
    val offsetMs: Long? get() = null
    val rttMs: Long? get() = null
    val weak: Boolean get() = false
    val ready: Boolean get() = false

    fun add(sample: ClockSample): Boolean = false

    fun serverNow(ticks: Long): Long? = null
}

data class Drift(val speed: Float, val seekTo: Long? = null)

fun drift(d: Long, speed: Float, aimMs: Long, leadMs: Long): Drift = Drift(1f)

fun seekLead(leadMs: Long, measuredMs: Long): Long = leadMs

fun filler(missing: CardSong, lengthMs: Long, songs: List<Song>, genres: Set<String>): Song? = null

data class CampAt(val path: String?, val positionMs: Long, val playing: Boolean, val buffering: Boolean, val speed: Float)

data class CampStep(
    val play: SongRef? = null,
    val seekTo: Long? = null,
    val speed: Float = 1f,
    val playing: Boolean = true,
    val volume: Float = 1f,
    val next: SongRef? = null,
    val filling: Boolean = false,
    val done: String? = null,
)

class CampFollower(private val ticks: () -> Long) {
    val seekLeadMs: Long get() = 0

    fun step(state: Message.CampState, serverNow: Long, lateMs: Long, at: CampAt, copyOf: (String) -> SongRef?, fill: (CardSong, Long) -> SongRef?): CampStep = CampStep()

    fun ready() = Unit
}

enum class CampPhase { NONE, INVITED, JOINING, LISTENING, STEPPED_OUT, HOSTING, LEFT, ENDED }

enum class StepOut { PAUSED, OWN }

data class CampInvite(val campId: String, val hostId: String, val hostName: String, val song: CardSong, val startedAt: Long)

data class CampAsk(val friendId: String, val name: String, val seq: Long)

sealed interface CampSaid {
    data class HostingNow(val name: String?) : CampSaid
    data class CouldNotReach(val name: String) : CampSaid
    data class AsksToSkip(val name: String) : CampSaid
    data class Added(val name: String, val song: CardSong) : CampSaid
    data class NotSending(val name: String) : CampSaid
}

data class CampView(
    val phase: CampPhase = CampPhase.NONE,
    val campId: String? = null,
    val hostId: String? = null,
    val hostName: String? = null,
    val state: Message.CampState? = null,
    val invites: List<CampInvite> = emptyList(),
    val away: StepOut? = null,
    val waiting: Boolean = false,
    val weak: Boolean = false,
    val asking: CampAsk? = null,
    val copies: Map<String, SongRef> = emptyMap(),
    val duplicates: Map<String, SongRef> = emptyMap(),
    val ownQueue: Boolean = false,
)

data class CampNow(val song: CardSong, val hash: String, val positionMs: Long, val playing: Boolean, val next: List<CampSong>)

data class CampCopy(val same: SongRef? = null, val other: SongRef? = null)

interface CampLink {
    suspend fun post(friendId: String, wake: Boolean = false, make: (id: String, at: Long) -> Message): PostAnswer?

    suspend fun serverClock(): ClockSample?

    fun hold(): Job

    suspend fun huddle(): HuddleState
}

interface CampPlayer {
    suspend fun playing(): CampNow?

    suspend fun copy(song: CardSong, hash: String): CampCopy

    suspend fun campSong(song: SongRef): CampSong?

    fun control(action: CampAction, positionMs: Long?)

    fun playNext(song: SongRef)

    fun jump(ahead: Int, positionMs: Long)
}

interface CampFiles {
    suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean

    fun room(size: Long): Boolean

    fun fetch(file: SongFile, keep: Boolean)

    fun playable(hash: String): SongRef?

    fun played(hash: String)
}

object NoSongFiles : CampFiles {
    override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean = false

    override fun room(size: Long): Boolean = true

    override fun fetch(file: SongFile, keep: Boolean) = Unit

    override fun playable(hash: String): SongRef? = null

    override fun played(hash: String) = Unit
}

class Camp(
    private val link: CampLink,
    private val files: CampFiles,
    private val scope: CoroutineScope,
    private val ticks: () -> Long = System::nanoTime,
    private val random: SecureRandom = SecureRandom(),
    private val log: (String) -> Unit = {},
) : HuddleFeatures {
    private val _view = MutableStateFlow(CampView())
    val view: StateFlow<CampView> = _view.asStateFlow()
    private val _said = MutableSharedFlow<CampSaid>(extraBufferCapacity = 8)
    val said: SharedFlow<CampSaid> = _said.asSharedFlow()

    fun attach(player: CampPlayer?) = Unit

    fun serverNow(): Long? = null

    suspend fun start(friendIds: List<String>, settings: CampSettings): Boolean = false

    suspend fun invite(friendId: String): Boolean = false

    suspend fun join(campId: String): Boolean = false

    fun notNow(campId: String) = Unit

    suspend fun leave(handTo: String? = null) = Unit

    suspend fun end() = Unit

    suspend fun stepOut(why: StepOut) = Unit

    suspend fun rejoin() = Unit

    suspend fun askSkip() = Unit

    suspend fun answerSkip(skip: Boolean) = Unit

    suspend fun add(song: SongRef): Boolean = false

    suspend fun control(action: CampAction, positionMs: Long? = null) = Unit

    suspend fun pauseForEveryone() = Unit

    suspend fun resumeForEveryone() = Unit

    suspend fun paused() = Unit

    suspend fun played() = Unit

    suspend fun changed() = Unit

    override suspend fun received(friend: Friend, message: Message) = Unit
}

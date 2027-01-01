@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.player

import app.lyrify.backup.SongMatcher
import app.lyrify.books.inBook
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampCopy
import app.lyrify.huddle.CampFiles
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampNow
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampPlayer
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Messages
import app.lyrify.huddle.StepOut
import app.lyrify.huddle.Timeline
import app.lyrify.huddle.filler
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.coroutines.ContinuationInterceptor
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * The person's Next, Previous or seek ([toMs]) on this phone's player: the Camp's when it takes it ([campTap], [PlayerCamp.tap]).
 * No Next or Previous in a book, as Android's session (sessionCommands). Whether the player itself moved.
 */
internal fun personMove(action: CampAction, toMs: Long?, core: PlayerCore, engine: SlotEngine, campTap: (CampAction, Long?) -> Boolean): Boolean {
    if (toMs == null && inBook(core.book.value.current) || campTap(action, toMs)) return false
    when {
        toMs != null -> engine.seek(engine.index, toMs)
        action == CampAction.NEXT -> engine.toNext()
        else -> engine.toPrevious(core.repeat.value)
    }
    return true
}

/** The Camp as the iPhone's player has it. */
@HiddenFromObjC
interface PlayerCamp : CampHold {
    /** [Camp.view]. */
    val view: StateFlow<CampView>

    /** The live Camp's id, null outside one ([PlayerUiPort.liveCamp]). */
    val liveCamp: StateFlow<String?>

    /**
     * The person's Next, Previous or seek ([toMs]) on this phone's player as its Camp's ([campIntents]), as on Android: true
     * when the Camp takes it, and the player is left as it is.
     */
    fun tap(action: CampAction, toMs: Long? = null): Boolean

    /** The player moved by itself or as asked (a song started, it played or stopped, it ended, a song failed): the follower steps at once. */
    fun stir()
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
    /** The speed a live Camp plays at: 1, or the drift loop's; null outside one. The player's, made before the Camp (ExtrasDriver's campSpeed). */
    private val speed: MutableStateFlow<Speed?>,
) : CampPlayer, PlayerCamp {
    private val follower = CampFollower(awakeNs)
    private val stirred = MutableStateFlow(0L)
    private var driver: CampDriver? = null

    /** The Camp's live link was let go as KJB went to sleep ([lastJobs]). */
    private var rested = false

    override val view: StateFlow<CampView> get() = camp.view

    /**
     * The follower drives the player: a song that fails or leaves the queue is left to it, and the queue's end does not park
     * it. No more once the Camp is over, though its loop has yet to let go.
     */
    override var following = false
        get() = field && camp.view.value.phase in Camp.LIVE
        private set(on) {
            // Empty here as it followed: a call's end, or a held start let go on no song, would play the next songs put on.
            if (field && !on && engine.loaded.isEmpty()) {
                if (engine.playWhenReady) phone().pause() else phone().emptied()
            }
            field = on
        }

    override val paused: Boolean get() = camp.view.value.run { phase in Camp.LIVE && away == StepOut.PAUSED }

    override val liveCamp: StateFlow<String?> = camp.view.map { view -> view.campId?.takeIf { view.phase in Camp.LIVE } }.stateIn(scope, SharingStarted.Eagerly, null)

    /** The title index of the library it was made from ([SongMatcher.nearest]). */
    @Volatile
    private var matcher: Pair<Library, SongMatcher>? = null

    private var front = true

    private val side = object : CampSide {
        override suspend fun played() = camp.played()

        override suspend fun paused() = camp.paused()

        override suspend fun stepOut(why: StepOut) = camp.stepOut(why)

        override fun filling(on: Boolean) = camp.filling(on)

        override val files: CampFiles get() = camp.files

        override suspend fun decoded(hash: String, durationMs: Long) = camp.decoded(hash, durationMs)

        override fun prepares(ms: Long, seekMs: Long) = camp.prepares(ms, seekMs)

        override fun chose(path: String) = camp.chose(path)
    }

    /** Once the player is made. */
    fun connect() {
        // As on Android, with the source: a member's copy made its own is off the Camp at once.
        scope.launch {
            core.book.map { book -> book.current?.let { queue -> Triple(queue.id, queue.source, queue.items.drop(queue.index).take(Messages.CAMP_NEXT_MAX + 1).map { it.song.path }) } }
                .distinctUntilChanged().drop(1).collect { stir() }
        }
        scope.launch {
            merge(camp.view, stirred).map { holds }.distinctUntilChanged().dropWhile { !it }.collect { if (it) phone().holdBegan() else phone().holdEnded() }
        }
        scope.launch { camp.view.map { it.phase in Camp.LIVE }.distinctUntilChanged().collectLatest { if (it) follow() } }
        camp.attach(this)
    }

    private suspend fun follow() {
        val states = phone()
        val hands = SlotFollow(engine, core, states, side, follower, scope, states::campPlay, states::campPause, ::speedTo, { following = it }, bootMs)
        try {
            CampDriver(camp, CampTurns(follower, camp.files, ::fillerFor, engine.playWhenReady), hands, lateMs, bootMs).also {
                it.front(front)
                driver = it
            }.run(stirred)
        } finally {
            driver = null
            following = false
            speedTo(null)
        }
    }

    override fun stir() {
        stirred.value++
        heldAgain()
    }

    override fun tap(action: CampAction, toMs: Long?): Boolean = campIntents(camp.view.value).also { taken ->
        val fromMs = engine.positionMs
        // A seek from the Camp's place, as the player's bar makes it ([campSeek]).
        if (taken) scope.launch { camp.control(action, toMs?.let { campSeek(camp.view.value.state ?: return@launch, camp.serverNow() ?: return@launch, fromMs, it) ?: return@launch }) }
    }

    private fun speedTo(speed: Speed?) {
        if (this.speed.value == speed) return
        // Before it is told: the song's own speed, back as the Camp ends, is the last word.
        engine.setSpeed(speed?.speed ?: 1f, 1f, keepPitch = true)
        this.speed.value = speed
    }

    /** As Android's: other music of this phone's for a Camp song not here yet, never the one at [except]. */
    private fun fillerFor(song: CardSong, left: Long, view: CampView, except: String?): SongRef? {
        val lib = library.value ?: return null
        val genres = view.copies.values.mapNotNullTo(HashSet()) { lib.song(it.path)?.genre }
        return filler(song, left, lib.songs.filter { lib.bookOf(it.path) == null && it.path != except }, genres)?.ref
    }

    // CampHold

    /** A hold that reached its cap ends the Camp here ([CampDriver]), and so itself. */
    override val holds: Boolean get() = camp.view.value.phase in Camp.LIVE && !engine.sounds

    override fun front(on: Boolean) {
        front = on
        driver?.front(on)
        if (!on) return
        when {
            // With nothing running in the background iOS may have suspended KJB.
            !engine.running -> if (!engine.sounds) {
                rested = false
                scope.launch { camp.resumed() }
            }
            // Else a pause's last sound may still be going out, and the ticking rests the graph once it is.
            !engine.ticking -> engine.rest()
        }
    }

    override fun rerouted() = follower.rerouted()

    override fun start(): Boolean = engine.stayAwake(true).also { heldAgain() }

    override fun stop() {
        engine.stayAwake(false)
    }

    /** A host's hand-over waits for its answer in that time too. */
    override val spareMs: Long get() = PhoneStates.TASK_SPARE_MS + if (camp.view.value.phase == CampPhase.HOSTING) Camp.ACK_WAIT_MS else 0

    /**
     * Rule D for a host (state table 2c, with no step 0); a member is only quiet, no step-out. Then the live link
     * is let go, that of a host whose Camp is over, or of whoever is still in one unless KJB was opened meanwhile.
     */
    override suspend fun lastJobs() {
        if (camp.view.value.phase == CampPhase.HOSTING) {
            if (camp.idleNow()) camp.end(whenIdle = true)
            if (camp.view.value.phase == CampPhase.HOSTING) camp.handOver()
            if (camp.view.value.phase !in Camp.LIVE) {
                // The link's close asks iOS for time of its own before the player's ends.
                camp.rest()
                return phone().emptied()
            }
        }
        if (front || camp.view.value.phase !in Camp.LIVE) return
        rested = true
        camp.rest()
        heldAgain()
    }

    /** KJB sounds again, or was opened: the live link is the Camp's once more. */
    private fun heldAgain() {
        if (!rested || !engine.running && !front) return
        rested = false
        scope.launch { camp.resumed() }
    }

    // CampPlayer

    override suspend fun asked() = withContext(scope.coroutineContext[ContinuationInterceptor]!!) { phone().askedForCamp() }

    override suspend fun playing(): CampNow? {
        val lib = library.value ?: return null
        val loved = favourites.first().mapTo(HashSet()) { it.path }
        return withContext(scope.coroutineContext[ContinuationInterceptor]!!) {
            val queue = core.book.value.current ?: return@withContext null
            val at = campStart(queue, lib, queue.index) ?: return@withContext null
            val item = queue.items[at]
            val song = campMusic(queue, lib, item.uid) ?: return@withContext null
            // A podcast or a book plays: the Camp starts from the music after it.
            val away = at != queue.index
            val loaded = engine.loaded.getOrNull(engine.index) == item.uid
            val music = queue.items.mapNotNull { queued -> lib.song(queued.song.path)?.takeIf(::music)?.let { queued to it } }
            val mine = music.indexOfFirst { it.first.uid == item.uid }
            val from = (mine - Timeline.CAMP_BEFORE_MAX).coerceAtLeast(0)
            val camps = music.drop(from).take(Timeline.CAMP_QUEUE_MAX)
            val now = CampNow(
                song = campCard(song, if (loaded) engine.durationMs else 0),
                hash = "",
                positionMs = when {
                    away -> 0
                    loaded -> (engine.positionMs - if (engine.isPlaying) lateMs() else 0).coerceAtLeast(0)
                    else -> queue.positionMs
                },
                playing = engine.playWhenReady || away,
                next = emptyList(),
                readMs = bootMs(),
                buffering = engine.sounds && !engine.isPlaying && !phone().suppressed,
                favourite = song.path in loved,
                held = phone().suppressed,
                queue = camps.map { Messages.song(it.second) to it.second.ref },
                at = mine - from,
                away = away,
                theirs = camps.indices.filterTo(HashSet()) { queue.othersChose(camps[it].first) },
            )
            // Read last: the hashes take a while, and the place is of now.
            val hash = hashOf(song) ?: return@withContext null
            now.copy(hash = hash, next = music.drop(mine + 1).take(Messages.CAMP_NEXT_MAX).mapNotNull { (_, next) -> hashOf(next)?.let { CampSong(Messages.song(next), it, favourite = next.path in loved) } })
        }
    }

    override suspend fun copy(song: CardSong, hash: String): CampCopy? {
        val lib = library.value ?: return null
        val made = matcher?.takeIf { it.first === lib } ?: (lib to SongMatcher(lib.songs, preferred)).also { matcher = it }
        val near = made.second.nearest(song.title, song.artist.orEmpty(), song.durationMs) ?: return CampCopy()
        return if (hashOf(near) == hash) CampCopy(same = near.ref) else CampCopy(other = near.ref)
    }

    override suspend fun campSong(song: SongRef): CampSong? {
        val found = library.value?.song(song.path) ?: return null
        return CampSong(Messages.song(found), hashOf(found) ?: return null, favourite = favourites.first().any { it.path == found.path })
    }

    /** A Camp started while paused plays: the person's own Start, which hears of a refusal as a tapped Play does. */
    override fun control(action: CampAction, positionMs: Long?) {
        if (action == CampAction.PLAY) scope.launch { phone().play(tapped = true) }
    }

    override fun endWith(songs: List<SongRef>, theirs: Set<String>) {
        scope.launch { core.edit { book -> book.campEnd(songs, theirs, pickedSource(""), core.now()) to Unit } }
    }

    override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) {
        scope.launch { core.campWrite { Switched(it.campLeft(songs, QueueSource(SourceKind.CAMP, campId, hostName), core.now(), theirs), toRecent = false) } }
    }

    /** Release 1 on the iPhone suggests nothing. */
    override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()

    // Asked of a host on its own queue alone.

    override fun waitingMove(): Pair<Long, Long?>? = null

    override fun playNext(songs: List<SongRef>, play: Boolean) = Unit

    override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit

    override fun pick(hash: String, nth: Int) = Unit
}

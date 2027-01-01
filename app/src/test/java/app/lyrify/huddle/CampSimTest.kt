package app.lyrify.huddle

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import app.lyrify.audio.CrossfadeEngine
import app.lyrify.audio.FadeRules
import app.lyrify.audio.FakeFocus
import app.lyrify.audio.FakeSlot
import app.lyrify.audio.MainFront
import app.lyrify.audio.SHORT_FADE_MS
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.CampHands
import app.lyrify.player.CampMoves
import app.lyrify.player.CampPart
import app.lyrify.player.CampSide
import app.lyrify.player.CampTurns
import app.lyrify.player.EngineListener
import app.lyrify.player.HostMove
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.PlayerCore
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueBridge
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueStorage
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.campCard
import app.lyrify.player.campCopy
import app.lyrify.player.campIntents
import app.lyrify.player.campMusic
import app.lyrify.player.campRejoinAt
import app.lyrify.player.campRejoinMs
import app.lyrify.player.campResume
import app.lyrify.player.campWakes
import app.lyrify.player.parkAtEnd
import app.lyrify.player.picked
import app.lyrify.settings.CampSettings
import app.lyrify.settings.Settings
import app.lyrify.ui.campFaces
import app.lyrify.ui.picture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.security.SecureRandom
import java.time.Duration
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

/**
 * Camp sync on several phones at once (sim1): one host and two members, each with its own clock offset, its own network
 * (delay each way, jitter, lost states) and its own player, stepped together on one virtual clock. Each phone runs the real
 * Camp machine (huddle/Camp.kt) and CampPart's own loop turn (player/CampPart.kt: [CampTurns] deciding, [CampHands] doing
 * it, the Camp told through a [CampSide]) on KJB's real [CrossfadeEngine] over fake players ([FakeSlot]), with its queues
 * ([PlayerCore]) and their [QueueBridge] as the service has them, as CampPartTest's Loop drives it. The fake players load
 * in each phone's own time, can be held by the phone, run dry for a while, and read their place off after the output
 * moved. What each phone plays is written down every [TICK_MS]: the audible result. Each scenario asserts what a listener
 * would notice: a song the Camp is not playing, a stale place, a gap, a jump, a phone out of step, a step out of the Camp.
 *
 * A test named "... (target)" asserts what a lane promised, on top of its twin without it, which asserts what held
 * before it. One the production loop fails is ignored with its finding ("finding in2-N"). Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CampSimTest {
    // The songs every phone has, the same audio by its hash.

    private class Tune(val card: CardSong, val hash: String, folder: String = "Music", podcast: Boolean = false) {
        val song = song("$folder/${card.title}.mp3", card.title, card.artist, card.album, durationMs = card.durationMs, isPodcast = podcast)
        val ref = song.ref
        val path = song.path
    }

    private val lanternTune = Tune(lantern, "h-lantern")
    private val bellTune = Tune(bell, "h-bell")
    private val ferryTune = Tune(CardSong("Night Ferry", "Kit Calloway", "Harbour Glass", 240_000), "h-ferry")
    private val tinTune = Tune(CardSong("Tin Roof", "Rook Avery", "Low Tide", 150_000), "h-tin")

    /** A second file of the lantern's audio, in another folder: the same song to the Camp. */
    private val lanternAgain = Tune(lantern, "h-lantern", "Download")

    /** A podcast's episode: no song of the Camp's. */
    private val talkTune = Tune(CardSong("Harbour Talk 7", "Juniper Vale", "Harbour Talk", 1_800_000), "h-talk", "Podcasts", podcast = true)
    private val tunes = listOf(lanternTune, bellTune, ferryTune, tinTune, lanternAgain, talkTune)

    /** The phones' library: every tune. */
    private val library = Library.of(tunes.map { it.song }, Settings())

    /** Every phone's Camp song files: each one ready, none sent or fetched. */
    private val files = object : CampFiles {
        override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean = true
        override suspend fun cardAgain(song: SongRef, friendId: String, campId: String): Boolean = true
        override fun uploading(hash: String): Boolean = false
        override fun room(size: Long): Boolean = true
        override fun fetch(file: SongFile, how: CampFetch, keep: suspend () -> Unit) = Unit
        override fun playable(hash: String): SongRef? = null
        override fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean = true
        override fun played(hash: String) = Unit
        override fun ended() = Unit
    }

    /** What a phone played at [atMs]: the song's hash and its place, or silence ([hash] null). */
    private data class Heard(val atMs: Long, val hash: String?, val positionMs: Long)

    /** A Camp state sent to a phone: when it was posted, and when it came (one lost on the live link, on reconnect). */
    private class Sent(val postedAt: Long, val state: Message.CampState, var arrivedAt: Long? = null)

    /**
     * A phone's network to the server: [upMs] there and [downMs] back, each plus up to [jitterMs] at random; [lossPct] of
     * the Camp states sent to it are lost on its live link, which drops and comes back ([RECONNECT_MS] to twice that): the
     * server keeps a Camp's newest state till a newer one replaces it (huddle-server/API.md, kind `camp`), so the state
     * comes then, unless a newer one came first (the Camp takes only a newer seq).
     */
    private data class Line(val upMs: Long, val downMs: Long, val jitterMs: Long = 0, val lossPct: Int = 0)

    /**
     * Phones that are each other's friends on 4.3 (HERE, many adds), stepped every [TICK_MS] of virtual time. Each phone's
     * clock since boot and monotonic clock are its own ([bootOffsets]), and its player loads a song in its own time
     * ([loads]) and sounds in its own time once it plays ([resumes], its audio output starting); the server's clock is
     * [SERVER] plus the virtual time.
     */
    private inner class Sim(val scope: TestScope, val lines: Map<String, Line>, bootOffsets: Map<String, Long>, loads: Map<String, Long>, resumes: Map<String, Long>, private val levels: Map<String, Int> = emptyMap()) {
        private val random = Random(41)
        val phones: Map<String, Phone> = lines.keys.associateWith { name -> Phone(name, lines.getValue(name), bootOffsets.getValue(name), loads.getValue(name), resumes.getValue(name)) }

        operator fun get(name: String): Phone = phones.getValue(name)

        val now: Long get() = scope.currentTime

        fun jitter(ms: Long): Long = if (ms <= 0) 0 else random.nextLong(ms + 1)

        fun lost(line: Line): Boolean = line.lossPct > 0 && random.nextInt(100) < line.lossPct

        init {
            phones.values.forEach { it.start() }
            // The world: every player plays on by a tick, and what each one sounds is written down. The clock since boot
            // the player part reads (SystemClock, a held move's time to be ready) moves with it.
            scope.backgroundScope.launch {
                while (true) {
                    delay(TICK_MS)
                    ShadowSystemClock.advanceBy(Duration.ofMillis(TICK_MS))
                    phones.values.forEach { it.tick() }
                }
            }
            scope.runCurrent()
        }

        /** Runs [ms] of virtual time. */
        fun run(ms: Long) {
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }

        /** One phone: its Camp, its player as the service has it, and CampPart's loop and [CampPlayer] over them. */
        inner class Phone(val name: String, var line: Line, private val bootOffset: Long, loadMs: Long, private val resumeMs: Long) : CampPlayer {
            /** How long this phone's player takes to load a song, from now on (a slow disk, a song not cached). */
            var loadMs: Long = loadMs
                set(value) {
                    field = value
                    slots.forEach { it.bufferMs = value }
                }

            /** The song after the one playing already buffered from now on ([FakeSlot.warmNextMs]): a Next to it is ready this soon. */
            var warmNextMs: Long? = null
                set(value) {
                    field = value
                    slots.forEach { it.warmNextMs = value }
                }
            private val friends = lines.keys.filter { it != name }.map { friendOf(it, levels[it] ?: Messages.LEVEL) }
            private val me = HuddleState(name = name, self = "s-$name", friends = friends)
            private var posts = 0

            /**
             * The next Camp states this phone sends to each friend (by name) that get no answer: the send never reached the
             * server, so the friend never gets it ([PostAnswer.NO_ANSWER]).
             */
            val failStates = HashMap<String, Int>()

            /** The next Camp states this phone sends to each friend (by name) that are lost on that friend's live link, as [Line.lossPct]'s are. */
            val loseStates = HashMap<String, Int>()

            /**
             * How much longer each post of this phone's to a friend (by name) takes while set: its answer hangs (a socket
             * slow to time out); and how long its player takes to read what plays ([playing]): a song's full audio hashed.
             */
            val slowTo = HashMap<String, Long>()
            var hashMs = 0L

            /** The songs (by hash) whose audio this phone cannot read ([playing]: CampPart's hash of it fails). */
            val unreadable = HashSet<String>()

            /** The songs (by hash) this phone has no copy of. */
            val lacks = HashSet<String>()

            /** "My speaker is late" for this phone's output: what it plays is heard that long after the player plays it. */
            var lateMs = 0L

            /** The next posts of this phone's to each friend (by name) whose answer, once made, is null: that friend's key read no more. */
            val nullAnswers = HashMap<String, Int>()

            /** Gone without a word while set (its battery dead, out of network): nothing it posts gets out, nothing reaches it, no server clock. */
            var down = false

            /** An older KJB host while set: the Camp states it posts list the members in this order of their selves (join order). */
            var joinOrder: List<String>? = null

            /** The next reads of what plays ([playing]) cut short (a read of the library failing): each throws. */
            var failReads = 0

            /**
             * How much later a change of the queues reaches the player (the service's collect, queued on the main thread behind
             * the loop's turn, which CampFront puts at its front): 0, at once.
             */
            var bridgeLagMs = 0L

            /** Each Camp state sent to this phone, as [Sent]. */
            val sentHere = mutableListOf<Sent>()
            val link = object : CampLink {
                override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer? {
                    if (friends.none { it.id == friendId }) return null
                    if (down) return PostAnswer.NO_ANSWER
                    // Its post time on the phone's own clock, as Huddle.post makes it, before it goes.
                    val at = boot()
                    val gone = (nullAnswers[friendId.removePrefix("f-")] ?: 0) > 0
                    if (gone) nullAnswers[friendId.removePrefix("f-")] = nullAnswers.getValue(friendId.removePrefix("f-")) - 1
                    delay(line.upMs + jitter(line.jitterMs) + (slowTo[friendId.removePrefix("f-")] ?: 0))
                    if (gone) return null
                    val order = joinOrder
                    val message = make("m-$name-${posts++}", at).let { made -> if (made is Message.CampState && order != null) made.copy(members = made.members.sortedBy { order.indexOf(it.self) }) else made }
                    val to = phones.getValue(friendId.removePrefix("f-"))
                    if (message is Message.CampState && (failStates[to.name] ?: 0) > 0) {
                        failStates[to.name] = failStates.getValue(to.name) - 1
                        return PostAnswer.NO_ANSWER
                    }
                    val forced = message is Message.CampState && (loseStates[to.name] ?: 0) > 0
                    if (forced) loseStates[to.name] = loseStates.getValue(to.name) - 1
                    val sent = (message as? Message.CampState)?.let { Sent(now, it).also { sent -> to.sentHere += sent } }
                    val reconnect = if (message is Message.CampState && (forced || lost(to.line))) RECONNECT_MS + jitter(RECONNECT_MS) else 0
                    scope.backgroundScope.launch {
                        delay(to.line.downMs + jitter(to.line.jitterMs) + reconnect)
                        if (to.down) return@launch
                        sent?.arrivedAt = now
                        to.camp.received(to.friends.first { it.id == "f-$name" }, message)
                    }
                    return PostAnswer.POSTED
                }

                override suspend fun serverClock(): ClockSample? {
                    if (down) return null
                    val sent = boot() * 1_000_000
                    delay(line.upMs + jitter(line.jitterMs))
                    // In ms with a fraction, as Huddle's own.
                    val server = SERVER + now + 0.456
                    delay(line.downMs + jitter(line.jitterMs))
                    return ClockSample(sent, server, boot() * 1_000_000)
                }

                override fun hold(): Job = Job()

                override suspend fun huddle(): HuddleState = me

                override suspend fun sync(): Boolean = !down

                // No friend requests in a Camp here (F2).
                override suspend fun requestFriend(forSelf: String, campId: String): Invited? = null

                override suspend fun cancelRequest(forSelf: String): Cancelled = Cancelled.Done

                override suspend fun endRequests(keepCampId: String?) = Unit

                override fun parse(code: String): Invite? = null

                override suspend fun accept(code: String): Accepted = Accepted.Expired

                override suspend fun stopRequests(self: String, on: Boolean): Boolean = false
            }

            /** The phone's clock since boot (ms) and its monotonic clock (ns): each its own, apart from the server's. */
            fun boot(): Long = now + bootOffset
            private fun ticks(): Long = (now + bootOffset / 2) * 1_000_000

            val camp: Camp = Camp(link, files, scope.backgroundScope, ::ticks, bootMs = ::boot)
            val follower = CampFollower(::ticks)

            // The player as the service has it: the queues kept nowhere, KJB's engine over fake players, the bridge between.

            private val core: PlayerCore = PlayerCore(
                object : QueueStorage {
                    override suspend fun load(): Pair<QueueBook, Repeat> = QueueBook() to Repeat.OFF

                    override suspend fun saveBook(book: QueueBook): Boolean = true

                    override suspend fun savePlace(place: PlaybackPlace) {}
                },
                scope.backgroundScope,
                wall = { now },
                copy = { campCopy(camp.view.value, it, playing = it.id == core.book.value.currentId) },
            )
            private val slots = mutableListOf<FakeSlot>()

            /** The song of the queue item [uid]. */
            /** Each item's song once looked up: the player plays on an item its queue let go of till its bridge loads the next one. */
            private val tuned = HashMap<Long, Tune>()

            private fun tuneOf(uid: Long): Tune = tuned.getOrPut(uid) { core.book.value.queues.flatMap { it.items }.first { it.uid == uid }.song.let { ref -> tunes.first { it.ref == ref } } }

            private val engine = CrossfadeEngine(
                newSlot = { FakeSlot(slots.size, { now }, { uid -> tuneOf(uid).card.durationMs }, bufferMs = loadMs, seekMs = SEEK_MS, resumeMs = resumeMs).also { it.warmNextMs = warmNextMs; slots += it } },
                itemOf = { item -> MediaItem.Builder().setMediaId("${item.uid}").build() },
                rules = object : FadeRules {
                    override fun mayFade(from: Long, to: Long): Boolean = false

                    override fun parametersOf(uid: Long): PlaybackParameters? = null

                    override fun placeOf(uid: Long, durationMs: Long): Long? = null
                },
                focusOf = { control -> FakeFocus().also { it.control = control } },
                scope = scope.backgroundScope,
                clock = { now },
                later = { task -> scope.backgroundScope.launch { task() } },
            )

            /**
             * The player playing: the newest one not let go (Crossfade off in a live Camp; a change by hand fades the song
             * going out on the one before for its short fade).
             */
            private val slot: FakeSlot get() = slots.last { !it.released }

            /** CampPart's `following`: the follower drives the player, so the queue's end does not park it ([parkAtEnd]). */
            private var following = false

            /**
             * CampPart's: the live Camp's loop turns, the number of the host's last move, the Camp's own move back to its place
             * ([jump]), and the move the part makes at its start ([moving]).
             */
            private var turns: CampTurns? = null
            private var moveCount = 0L
            private var campJump: Long? = null
            private var moving = false

            /** The main thread is in one long task till then: the loop's turn waits for it. */
            var mainBusyUntil = 0L

            /**
             * The main thread runs a queue of short UI tasks ([UI_TASK_MS] each) from [uiFrom] till [uiUntil] (an app switch):
             * CampFront puts each turn at the queue's front (mt1), so a turn waits only for the task in progress.
             */
            private var uiFrom = 0L
            private var uiUntil = 0L

            /** How late each turn ran after it was woken (ms): the main thread's task in progress. */
            val stepLate = mutableListOf<Pair<Long, Long>>()

            private val stirred = MutableStateFlow(0L)

            /** What the player plays every tick, and what is [heard]: that [lateMs] on, from the speaker. */
            private val played = ArrayList<Heard>()
            val heard = ArrayList<Heard>()
            val phases = mutableListOf<Pair<Long, CampPhase>>()
            val steps = mutableListOf<Pair<Long, CampMoves>>()

            init {
                engine.setCrossfade(0)
                // The stop is PlaybackService's.
                val bridge = QueueBridge(engine, following = { following }, liveCamp = { camp.view.value.run { campId.takeIf { phase in Camp.LIVE } } }) { engine.setPlayWhenReady(false) }
                // The test's clock: Dispatchers.Unconfined's delay runs on the real one, and a lag would never end in the virtual time.
                scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { core.book.collect { book ->
                    if (bridgeLagMs > 0) delay(bridgeLagMs)
                    bridge.sync(book) { ref -> tunes.firstOrNull { it.ref == ref }?.song }
                } }
                // The service's: the queue's place moves with each song started, and the queue played to its end waits at
                // its first song.
                engine.addListener(object : EngineListener {
                    override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                        if (!lap) core.change { it.at(uid, now) }
                    }

                    override fun onEnded() {
                        parkAtEnd(engine, following)
                    }
                })
            }

            private fun hostMoved() {
                if (camp.view.value.let { it.phase == CampPhase.HOSTING && it.ownQueue }) scope.backgroundScope.launch { camp.changed() }
            }

            /** The Camp's speed (null outside it) on the player, as ExtrasDriver sets it; a song's own speed is 1 here. */
            private fun campSpeed(speed: Speed?) {
                val to = (speed ?: Speed()).let { PlaybackParameters(it.speed, it.pitch) }
                if (engine.playbackParameters != to) engine.setPlaybackParameters(to)
            }

            /** What the phone sounds: the loudest of its players playing, at half its volume or more (council round 4, fx6 item 5). */
            fun tick() {
                slots.toList().forEach { it.advance() }
                val loudest = slots.filter { !it.released && it.isPlaying && !it.stalling && it.volume >= 0.5f }.maxByOrNull { it.volume }
                played += Heard(now, loudest?.uid?.let { tuneOf(it).hash }, loudest?.heardMs ?: slot.heardMs)
                heard += played.getOrNull(played.size - 1 - (lateMs / TICK_MS).toInt())?.copy(atMs = now) ?: Heard(now, null, 0)
            }

            /** player/CampPart.kt's start, as it is but for the dispatcher (the test's) and the main thread's work before each turn. */
            fun start() {
                camp.attach(this)
                scope.backgroundScope.launch { camp.view.map { it.phase }.distinctUntilChanged().collect { phases += now to it } }
                // The host's own move, made now ([HostMove], the part's own at its start).
                val make: (HostMove) -> Unit = { move ->
                    moving = true
                    try {
                        engine.loaded.indexOf(move.uid).takeIf { it >= 0 }?.let { engine.seek(it, move.positionMs) }
                    } finally {
                        moving = false
                    }
                }
                engine.addListener(object : EngineListener {
                    override fun onSongStarted(uid: Long, lap: Boolean, natural: Boolean) {
                        hostMoved()
                        stirred.value++
                    }

                    override fun onSeeked(fromMs: Long, toMs: Long) {
                        hostMoved()
                    }

                    override fun onPlayingChanged(playing: Boolean) {
                        if (playing) {
                            follower.ready()
                            hostMoved()
                        }
                        stirred.value++
                    }

                    override fun onEnded() {
                        stirred.value++
                    }
                })
                scope.backgroundScope.launch {
                    core.book.map { book -> book.current?.let { queue -> queue.id to queue.items.drop(queue.index).take(Messages.CAMP_NEXT_MAX + 1).map { it.song.path } } }
                        .distinctUntilChanged().drop(1).collect {
                            hostMoved()
                            stirred.value++
                        }
                }
                val side = object : CampSide {
                    override suspend fun played() = camp.played()

                    override suspend fun paused() = camp.paused()

                    override suspend fun stepOut(why: StepOut) = camp.stepOut(why)

                    override fun filling(on: Boolean) = camp.filling(on)

                    override val files: CampFiles get() = camp.files

                    override suspend fun decoded(hash: String, durationMs: Long) = camp.decoded(hash, durationMs)

                    override fun prepares(ms: Long, seekMs: Long) = camp.prepares(ms, seekMs)

                    override fun chose(path: String) = camp.chose(path)
                }
                // On the main thread as CampFront runs it (council round 3, fx2 7c): a ramp's first step as the turn asks for it,
                // a turn woken by the player's event run inside it.
                scope.backgroundScope.launch(MainFront(StandardTestDispatcher(scope.testScheduler))) {
                    camp.view.map { it.phase in Camp.LIVE }.distinctUntilChanged().collectLatest { on ->
                        // PlaybackService's: a live Camp's change by hand to another song fades over the short fade.
                        engine.handFadeMs = if (on) SHORT_FADE_MS else 0
                        if (!on) {
                            campSpeed(null)
                            following = false
                            return@collectLatest
                        }
                        val hands = CampHands(engine, core, side, follower, this@launch, { 0 }, make, {}, ::campSpeed) { following = it }
                        val turns = CampTurns(follower, camp.files, { _, _, _, _ -> null }, engine.playWhenReady).also { this@Phone.turns = it }
                        engine.campMoves = { uid, positionMs ->
                            val jumped = uid == campJump
                            campJump = null
                            val left = uid in engine.loaded && core.book.value.current?.items?.none { it.uid == engine.loaded.getOrNull(engine.index) } == true
                            val music = core.book.value.current?.let { queue -> campMusic(queue, library, uid) } != null
                            (!jumped && !moving && music && turns.takes(camp.view.value, uid, positionMs, engine.playWhenReady, left) { ++moveCount }).also { takes ->
                                if (takes) {
                                    hostMoved()
                                    stirred.value++
                                }
                            }
                        }
                        try {
                            while (true) {
                                val woken = now
                                if (now < mainBusyUntil) delay(mainBusyUntil - now)
                                if (now in uiFrom until uiUntil) delay(UI_TASK_MS - (now - uiFrom) % UI_TASK_MS)
                                stepLate += woken to now - woken
                                val view = camp.view.value
                                val startMs = turns.hostMove?.let { camp.startOf(it.number) }
                                val moves = turns.turn(view, camp.serverNow(), lateMs, hands.now(), startMs)
                                steps += now to moves
                                turns.applied(hands.apply(moves, view.phase == CampPhase.HOSTING))
                                withTimeoutOrNull(moves.wakeMs) { merge(camp.view.filter { campWakes(view, it) }, stirred.drop(1)).first() }
                            }
                        } finally {
                            hands.end(turns.letGo())
                            this@Phone.turns = null
                        }
                    }
                }
            }

            // What the phone's user and the phone itself do.

            /** The user's own queue of [songs], playing from [positionMs] (a host before it starts its Camp). */
            fun plays(songs: List<Tune>, positionMs: Long) {
                own = songs
                core.switch { book -> book.play(songs.map { it.ref }, 0, OWN, now).let { it.copy(book = it.book.place(0, positionMs)) } }
                engine.setPlayWhenReady(true)
            }

            fun userPause() = engine.setPlayWhenReady(false)

            fun userPlay() = engine.setPlayWhenReady(true)

            /** The user takes every song out of the queue playing, or only the one playing: false when refused. */
            fun userEmpties() = core.change { book -> book.removeUids(book.currentId!!, book.current!!.items.map { it.uid }) }

            fun userTakesOutPlaying() = core.change { book -> book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book }

            /** The songs of the user's own queue ([plays]). */
            private var own = emptyList<Tune>()

            /** The user's Next: the session's seek to the next song from its start; the Camp's Next on a host following its Timeline (5.3). */
            fun userNext() {
                if (campIntents(camp.view.value)) scope.backgroundScope.launch { camp.control(CampAction.NEXT) } else engine.seek(engine.index + 1, 0)
            }

            /**
             * The user's tap on the song at [index] of their own queue ([plays]): the session's seek to it, from its start; on a
             * host following its Timeline, a tap on that song's row of the Camp's queue.
             */
            fun userPick(index: Int) {
                if (!campIntents(camp.view.value)) return engine.seek(index, 0)
                // As the Camp queue sheet's row tap: by the entry of the row below the song playing.
                val entry = camp.queue().drop(1).first { it.first.hash == own[index].hash }.first.id
                scope.backgroundScope.launch { camp.pick(entry) }
            }

            /**
             * The user takes the Camp's song of [hash] out of its queue: a host following its Timeline from its Camp queue sheet
             * (tl3); a member let control by its REMOVE to the host, from the state it shows.
             */
            fun takeOut(hash: String) {
                val v = camp.view.value
                if (campIntents(v)) {
                    val queue = camp.queue()
                    val at = queue.indexOfFirst { it.first.hash == hash }
                    scope.backgroundScope.launch { camp.remove(queue[at].first.id, now = at == 0) }
                    return
                }
                val state = v.state ?: return
                val entry = if (state.hash == hash) state.c else state.next.first { it.hash == hash }.id
                scope.backgroundScope.launch {
                    link.post(v.hostId ?: return@launch) { id, at -> Message.CampSignal(id, at, v.campId, CampSignalType.REMOVE, entry = entry, t = SERVER + now, face = state.c?.let { Timeline.Start(it, state.cn ?: 0) }) }
                }
            }

            /**
             * The user drags the song at [from] of the queue playing to [to] (the song playing stays current); on a host following
             * its Timeline, that song's row in the Camp queue sheet, before the song it lands above (tl3).
             */
            fun userMove(from: Int, to: Int) {
                val queue = core.book.value.current ?: return
                if (!campIntents(camp.view.value)) {
                    core.change { it.move(queue.id, from, to) }
                    return
                }
                val entries = camp.queue().map { it.first }
                fun entry(at: Int) = queue.items.getOrNull(at)?.let { item -> tuneAt(item.song.path)?.hash }?.let { hash -> entries.firstOrNull { it.hash == hash } }
                val moved = entry(from) ?: return
                scope.backgroundScope.launch { camp.move(moved.id, entry(if (to < from) to else to + 1)?.id) }
            }

            /** Another app takes the audio focus for a while (a call, a voice note): Media3 suppresses playback, playWhenReady stays. */
            fun held(on: Boolean) = slot.hold(on)

            /** Headphones or a Bluetooth device out: Media3's pause for AUDIO_BECOMING_NOISY, and the output moves. */
            fun noisy() {
                slot.unplugged()
                follower.rerouted()
            }

            /**
             * The output moves (a Bluetooth device connects): the music stops [gapMs] while the new route opens and goes on
             * from where it was, and its place reads [readOff] ms off the music heard at first (Media3 smoothing to the new
             * route's audio timestamp over up to 2 s). CampPart's AudioDeviceCallback tells the follower at once.
             */
            fun rerouted(gapMs: Long, readOff: Long) {
                slot.stall(gapMs)
                slot.misread(readOff, CampFollower.ROUTE_SETTLE_MS)
                follower.rerouted()
            }

            /** The main thread busy with an app switch's UI work for [ms]: one short task after another. */
            fun uiWork(ms: Long) {
                uiFrom = now
                uiUntil = now + ms
            }

            /** The audio runs dry for [ms] (CPU taken by another app opening): the music stops that long and goes on from there. */
            fun underrun(ms: Long) = slot.stall(ms)

            // The Camp's view of the player and its steering (CampPart as CampPlayer).

            private fun tuneAt(path: String): Tune? = tunes.firstOrNull { it.path == path }

            override suspend fun playing(): CampNow? {
                if (failReads > 0) {
                    failReads--
                    throw CancellationException("read cut short")
                }
                val queue = core.book.value.current ?: return null
                // The host's own move waiting for its start (ss1): its song and its place then, as the Camp starts it.
                val waiting = turns?.waitingIn(queue)
                val at = waiting?.let { pending -> queue.items.indexOfFirst { it.uid == pending.uid }.takeIf { it >= 0 } } ?: queue.index
                val item = queue.items.getOrNull(at) ?: return null
                val tune = campMusic(queue, library, item.uid)?.let { tuneAt(it.path) }?.takeIf { it.hash !in unreadable } ?: return null
                val onIt = engine.loaded.getOrNull(engine.index) == item.uid
                val positionMs = when {
                    waiting?.uid == item.uid -> waiting.positionMs
                    onIt -> (engine.positionMs - if (engine.isPlaying) lateMs else 0).coerceAtLeast(0)
                    else -> queue.positionMs
                }
                val next = queue.items.drop(at + 1).mapNotNull { next -> campMusic(queue, library, next.uid)?.let { tuneAt(it.path) }?.takeIf { it.hash !in unreadable } }.take(Messages.CAMP_NEXT_MAX).map { CampSong(it.card, it.hash) }
                // Its queue's music, as CampPart reads it for a Camp's start (5.1).
                val music = queue.items.filter { campMusic(queue, library, it.uid) != null }
                val now = CampNow(
                    campCard(tune.song, if (onIt) engine.durationMs else 0), tune.hash, positionMs, engine.playWhenReady, next, readMs = boot(),
                    buffering = engine.playbackState == Player.STATE_BUFFERING, move = waiting?.takeIf { it.uid == item.uid }?.number,
                    held = engine.suppression != Player.PLAYBACK_SUPPRESSION_REASON_NONE, moveUid = waiting?.takeIf { it.uid == item.uid }?.uid,
                    queue = music.mapNotNull { queued -> tuneAt(queued.song.path)?.let { it.card to it.ref } }, at = music.indexOfFirst { it.uid == item.uid },
                )
                // As CampPart: the place read on the main thread first, then the songs' audio hashed off it (council round 4, fx6 item 5).
                delay(hashMs)
                return now
            }

            override fun waitingMove(): Pair<Long, Long?>? = turns?.hostMove?.let { it.number to it.uid }

            /** Autoplay off in the sim: a Camp runs out as its scenarios have it (tl0's harness note). */
            override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()

            override suspend fun copy(song: CardSong, hash: String): CampCopy = CampCopy(same = tunes.firstOrNull { it.hash == hash && hash !in lacks }?.ref)

            override suspend fun campSong(song: SongRef): CampSong? {
                delay(hashMs)
                if (failReads > 0) {
                    failReads--
                    return null
                }
                return tuneAt(song.path)?.takeIf { it.hash !in unreadable }?.let { CampSong(it.card, it.hash) }
            }

            /** As the session's player does it; Previous goes to the song's start, as it does past a song's first seconds. */
            override fun control(action: CampAction, positionMs: Long?) {
                scope.backgroundScope.launch {
                    when (action) {
                        CampAction.PLAY -> {
                            turns?.let { campResume(engine, it, camp.view.value) { ++moveCount } }
                            userPlay()
                        }
                        CampAction.PAUSE -> userPause()
                        CampAction.NEXT -> userNext()
                        CampAction.PREVIOUS -> engine.seek(engine.index, 0)
                        CampAction.SEEK -> positionMs?.let { engine.seek(engine.index, it) }
                    }
                }
            }

            override fun playNext(songs: List<SongRef>, play: Boolean) {
                scope.backgroundScope.launch {
                    core.edit { book -> book.playNext(songs, OWN, now)?.let { it.book to Unit } }
                    if (!play || engine.playWhenReady) return@launch
                    val first = songs.firstOrNull { tuneAt(it.path) != null } ?: return@launch
                    core.switch { book -> book.current?.let { queue -> queue.items.indexOfFirst { it.song.path == first.path }.takeIf { it >= 0 }?.let { book.jump(queue.id, it, now) } } }
                    turns?.let { campResume(engine, it, camp.view.value) { ++moveCount } }
                    userPlay()
                }
            }

            override fun endWith(songs: List<SongRef>, theirs: Set<String>) {
                scope.backgroundScope.launch { core.edit { book -> book.campEnd(songs, theirs, OWN, now) to Unit } }
            }

            override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit

            override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) {
                scope.backgroundScope.launch {
                    core.switch { book ->
                        book.current?.let { queue -> campRejoinAt(queue, ahead, hash, pausedOn) { item -> tuneAt(item.song.path)?.hash }?.let { queue to it } }?.let { (queue, at) ->
                            campJump = queue.items[at].uid
                            book.jump(queue.id, at, now).let { it.copy(book = it.book.place(at, campRejoinMs(follower, at - queue.index, positionMs, lateMs))) }
                        }
                    }
                }
            }

            override fun pick(hash: String, nth: Int) {
                scope.backgroundScope.launch {
                    val queue = core.book.value.current ?: return@launch
                    val uid = picked(queue, { path -> tuneAt(path)?.song }, { song -> tuneAt(song.path)?.hash }, hash, nth) ?: return@launch
                    core.switch { book -> book.jump(queue.id, queue.items.indexOfFirst { it.uid == uid }, now) }
                    userPlay()
                }
            }
        }
    }

    private fun friendOf(name: String, level: Int) = Friend("f-$name", name, "o-$name", "i-$name", "ok", "ik", "j-$name", addedAt = 1, self = "s-$name", level = level)

    /**
     * Wren hosts for Kit and Auk, playing [queue] from [startMs] into its first song; Kit's and Auk's networks a little
     * uneven each way (the clock's own error: (up - down) / 2), their clocks far from Wren's and the server's, each loading a
     * song in its own time ([loads]). Joined, the clock sampled, and [settleMs] run so every phone follows. Only [members]
     * join then (the others later, [joins]). Each phone's KJB as its friends know it at its [levels] (this KJB's unless named).
     */
    private fun TestScope.camp(queue: List<Tune>, startMs: Long, lines: Map<String, Line> = LINES, settleMs: Long = 12_000, lateMs: Map<String, Long> = emptyMap(), members: List<String> = listOf("kit", "auk"), loads: Map<String, Long> = LOADS, unreadable: Set<String> = emptySet(), levels: Map<String, Int> = emptyMap(), joined: (Sim) -> Unit = {}): Sim {
        val sim = Sim(this, lines, mapOf("wren" to 3_600_000L, "kit" to 91_234_567L, "auk" to 7_654_321L, "rook" to 33_333_333L), loads, RESUMES, levels)
        lateMs.forEach { (name, ms) -> sim[name].lateMs = ms }
        val host = sim["wren"]
        host.unreadable += unreadable
        host.plays(queue, startMs)
        sim.run(1_000)
        // Not a suspend call of the test's own: the Camp starts as the host's tap starts it.
        backgroundScope.launch { assertTrue(host.camp.start(listOf("f-kit", "f-auk"), CampSettings())) }
        sim.run(2_000)
        joined(sim)
        members.forEach { name -> joins(sim, name) }
        sim.run(settleMs)
        members.forEach { assertEquals("$it listens", CampPhase.LISTENING, sim[it].camp.view.value.phase) }
        return sim
    }

    /** [name] joins Wren's Camp now. */
    private fun TestScope.joins(sim: Sim, name: String) {
        val campId = sim["wren"].camp.view.value.campId!!
        backgroundScope.launch { assertTrue(sim[name].camp.join(campId)) }
    }

    // What a listener notices, from what each phone played.

    private fun Sim.Phone.at(t: Long): Heard? = heard.getOrNull(((t - heard.first().atMs) / TICK_MS).toInt())?.takeIf { it.atMs == t }

    private fun Sim.Phone.span(fromMs: Long, toMs: Long): List<Heard> = heard.filter { it.atMs in fromMs..toMs }

    /** Of [toMs] - [fromMs], how long [phone] played a song [ref] was not playing within 200 ms either way: another song's start, a song left. */
    private fun otherSongMs(phone: Sim.Phone, ref: Sim.Phone, fromMs: Long, toMs: Long): Long = phone.span(fromMs, toMs).count { h ->
        h.hash != null && (-BOUNDARY_SKEW_MS..BOUNDARY_SKEW_MS step TICK_MS).none { d -> ref.at(h.atMs + d)?.hash == h.hash }
    } * TICK_MS

    /**
     * The longest stretch [phone] played a stale place: while both play, another song than [ref], or the same one over
     * [offMs] off it. A step of the follow loop is [CampFollower.STEP_MS].
     */
    private fun staleMs(phone: Sim.Phone, ref: Sim.Phone, fromMs: Long, toMs: Long, offMs: Long = 400): Long {
        var longest = 0L
        var run = 0L
        phone.span(fromMs, toMs).forEach { h ->
            val r = ref.at(h.atMs)
            val stale = h.hash != null && r?.hash != null && (h.hash != r.hash || abs(h.positionMs - r.positionMs) > offMs)
            run = if (stale) run + TICK_MS else 0
            longest = maxOf(longest, run)
        }
        return longest
    }

    /** The longest silence of [phone] while [ref] played. */
    private fun gapMs(phone: Sim.Phone, ref: Sim.Phone, fromMs: Long, toMs: Long): Long {
        var longest = 0L
        var run = 0L
        phone.span(fromMs, toMs).forEach { h ->
            run = if (h.hash == null && ref.at(h.atMs)?.hash != null) run + TICK_MS else 0
            longest = maxOf(longest, run)
        }
        return longest
    }

    /** The most [phone] was off [ref] (ms, ahead or behind) while both played the same song. */
    private fun offMs(phone: Sim.Phone, ref: Sim.Phone, fromMs: Long, toMs: Long): Long = phone.span(fromMs, toMs).maxOfOrNull { h ->
        ref.at(h.atMs)?.takeIf { it.hash != null && it.hash == h.hash }?.let { abs(h.positionMs - it.positionMs) } ?: 0
    } ?: 0

    /** Each place [phone] heard again (a song's music heard twice: a replay), as how far back it went, over 30 ms. */
    private fun replays(phone: Sim.Phone, fromMs: Long, toMs: Long): List<Long> {
        val furthest = HashMap<String, Long>()
        return phone.span(fromMs, toMs).mapNotNull { h ->
            val hash = h.hash ?: return@mapNotNull null
            val back = (furthest[hash] ?: Long.MIN_VALUE).let { if (it > h.positionMs + JUMP_MS) it - h.positionMs else null }
            furthest[hash] = maxOf(furthest[hash] ?: Long.MIN_VALUE, h.positionMs)
            back
        }
    }

    /**
     * Each jump of [phone] inside a song (a seek heard), as how far: from one sound to the next the place moved over 30 ms
     * more than a tick's music. Music that stopped and goes on where it stopped (a hold, an underrun) is no jump.
     */
    private fun jumps(phone: Sim.Phone, fromMs: Long, toMs: Long): List<Long> = phone.span(fromMs, toMs).filter { it.hash != null }.zipWithNext().mapNotNull { (a, b) ->
        val moved = b.positionMs - a.positionMs - TICK_MS
        moved.takeIf { a.hash == b.hash && abs(it) > JUMP_MS }
    }

    /** Whether [phone], once in the Camp, left its timeline after [fromMs]: stepped out, left, or the Camp ended for it. */
    private fun Sim.Phone.steppedOut(fromMs: Long): Boolean = phases.dropWhile { it.second != CampPhase.LISTENING && it.second != CampPhase.HOSTING }
        .any { (t, phase) -> t >= fromMs && phase !in setOf(CampPhase.LISTENING, CampPhase.HOSTING) }

    /** What [phone] played from [fromMs] to [toMs], song by song: for the report (test output). */
    private fun Sim.story(fromMs: Long, toMs: Long, title: String) {
        val names = mapOf("h-lantern" to "Paper Lantern", "h-bell" to "Brass Bell", "h-ferry" to "Night Ferry", "h-tin" to "Tin Roof", "h-talk" to "Harbour Talk 7")
        println("== $title")
        phones.values.forEach { phone ->
            val runs = mutableListOf<String>()
            var start: Heard? = null
            var last: Heard? = null
            fun close() {
                val s = start ?: return
                val e = last!!
                runs += if (s.hash == null) "%.2f-%.2f s silent".format(s.atMs / 1000.0, (e.atMs + TICK_MS) / 1000.0) else "%.2f-%.2f s %s %.2f->%.2f".format(s.atMs / 1000.0, (e.atMs + TICK_MS) / 1000.0, names[s.hash], s.positionMs / 1000.0, e.positionMs / 1000.0)
            }
            phone.span(fromMs, toMs).forEach { h ->
                val l = last
                val cont = l != null && h.hash == l.hash && (h.hash == null || abs(h.positionMs - l.positionMs - (h.atMs - l.atMs)) <= JUMP_MS)
                if (!cont) {
                    close()
                    start = h
                }
                last = h
            }
            close()
            println("  ${phone.name}: ${runs.joinToString("; ")}")
        }
    }

    // 10. A natural song change, all phones in step

    /** All in step 9 s before the lantern's end; through the change to the bell and 10 s into it. */
    private fun TestScope.naturalChange(): Pair<Sim, Long> {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 180_000)
        // The lantern ends 21 s after Wren's start at 180 s, which was 1 s before the Camp: at 21 s of virtual time.
        val change = 21_000L
        sim.run(change + 10_000 - sim.now)
        sim.story(change - 2_000, change + 3_000, "natural song change")
        return sim to change
    }

    @Test
    fun `a natural song change with every phone in step plays no other song, nothing twice, and stays in step`() = runTest(timeout = 60.seconds) {
        val (sim, change) = naturalChange()
        val host = sim["wren"]
        for (name in listOf("kit", "auk")) {
            val member = sim[name]
            assertEquals("$name heard no song the Camp was not playing", 0L, otherSongMs(member, host, change - 5_000, change + 10_000))
            assertEquals("$name heard nothing twice", emptyList<Long>(), replays(member, change - 5_000, change + 10_000))
            assertTrue("$name never on a stale place", staleMs(member, host, change - 5_000, change + 10_000) <= CampFollower.STEP_MS)
            assertTrue("$name in step after the change: ${offMs(member, host, change + 3_000, change + 10_000)} ms", offMs(member, host, change + 3_000, change + 10_000) <= IN_STEP_MS)
            assertTrue("$name's gap at the change is under a load: ${gapMs(member, host, change - 1_000, change + 2_000)} ms", gapMs(member, host, change - 1_000, change + 2_000) <= GAP_NOW_MS)
            assertTrue(!member.steppedOut(0))
        }
    }

    @Test
    fun `a natural song change plays on with no gap on any phone (target)`() = runTest(timeout = 60.seconds) {
        val (sim, change) = naturalChange()
        for (name in listOf("kit", "auk")) {
            assertTrue("$name's gap at the change: ${gapMs(sim[name], sim["wren"], change - 1_000, change + 2_000)} ms", gapMs(sim[name], sim["wren"], change - 1_000, change + 2_000) <= NO_GAP_MS)
            assertEquals("$name's place through the change: no jump", emptyList<Long>(), jumps(sim[name], change - 1_000, change + 2_000))
        }
    }

    // In step at all

    @Test
    fun `three phones with their own clocks and networks play the same place within the bound, and stay so`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000)
        val from = sim.now
        sim.run(60_000)
        sim.story(from - 12_000, from + 2_000, "join and settle")
        for (name in listOf("kit", "auk")) {
            assertTrue("$name: ${offMs(sim[name], sim["wren"], from, from + 60_000)} ms", offMs(sim[name], sim["wren"], from, from + 60_000) <= IN_STEP_MS)
            assertEquals(0L, otherSongMs(sim[name], sim["wren"], from, from + 60_000))
            assertEquals(emptyList<Long>(), jumps(sim[name], from, from + 60_000))
            assertTrue(!sim[name].steppedOut(0))
        }
        assertTrue("the members within the bound of each other", offMs(sim["kit"], sim["auk"], from, from + 60_000) <= 2 * IN_STEP_MS)
    }

    // 1. An incoming call on a member; 2. a voice note

    /** Kit's phone takes the audio for [heldMs] (a call, a voice note) mid-song, then gives it back. */
    private fun TestScope.heldFor(heldMs: Long): Triple<Sim, Long, Long> {
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000)
        val kit = sim["kit"]
        sim.run(5_000)
        val from = sim.now
        kit.held(true)
        sim.run(heldMs)
        val back = sim.now
        kit.held(false)
        sim.run(15_000)
        sim.story(back - 1_000, back + 4_000, "kit held ${heldMs / 1000} s")
        return Triple(sim, from, back)
    }

    private fun assertHeldThrough(sim: Sim, from: Long, back: Long) {
        val kit = sim["kit"]
        val wren = sim["wren"]
        assertTrue("silent while held", kit.span(from + TICK_MS, back - TICK_MS).all { it.hash == null })
        assertTrue("still in the Camp: ${kit.phases}", !kit.steppedOut(0))
        assertEquals("no song the Camp was not playing", 0L, otherSongMs(kit, wren, back, back + 15_000))
        assertTrue("back in step: ${offMs(kit, wren, back + 4_000, back + 15_000)} ms", offMs(kit, wren, back + 4_000, back + 15_000) <= IN_STEP_MS)
        assertTrue("at most one correction once back", jumps(kit, back, back + 15_000).size <= 1)
        assertTrue("auk untouched", offMs(sim["auk"], wren, from, back + 15_000) <= IN_STEP_MS)
    }

    @Test
    fun `a member's incoming call holds its player in the Camp, silent, and it is back in step after the call`() = runTest(timeout = 60.seconds) {
        val (sim, from, back) = heldFor(20_000)
        assertHeldThrough(sim, from, back)
        assertTrue("the stale place after the call is short: ${staleMs(sim["kit"], sim["wren"], back, back + 15_000)} ms", staleMs(sim["kit"], sim["wren"], back, back + 15_000) <= STALE_NOW_MS)
    }

    @Test
    fun `after a call a member plays no stale place for more than one follow step (target)`() = runTest(timeout = 60.seconds) {
        val (sim, _, back) = heldFor(20_000)
        assertTrue("${staleMs(sim["kit"], sim["wren"], back, back + 15_000)} ms", staleMs(sim["kit"], sim["wren"], back, back + 15_000) <= CampFollower.STEP_MS)
    }

    @Test
    fun `a member's voice note holds its player a few seconds, and it is back in step after it`() = runTest(timeout = 60.seconds) {
        val (sim, from, back) = heldFor(6_000)
        assertHeldThrough(sim, from, back)
        assertTrue(staleMs(sim["kit"], sim["wren"], back, back + 15_000) <= STALE_NOW_MS)
    }

    @Test
    fun `after a voice note a member plays no stale place for more than one follow step (target)`() = runTest(timeout = 60.seconds) {
        val (sim, _, back) = heldFor(6_000)
        assertTrue("${staleMs(sim["kit"], sim["wren"], back, back + 15_000)} ms", staleMs(sim["kit"], sim["wren"], back, back + 15_000) <= CampFollower.STEP_MS)
    }

    /** Wren's phone takes the audio 30 s mid-song (a call), then gives it back; 10 s on. */
    private fun TestScope.hostHeld(): Pair<Sim, Long> {
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000)
        val from = sim.now
        sim["wren"].held(true)
        sim.run(30_000)
        sim["wren"].held(false)
        sim.run(10_000)
        sim.story(from, from + 40_000, "host held 30 s")
        return sim to from
    }

    @Test
    fun `a host's incoming call keeps its members in the Camp, together`() = runTest(timeout = 60.seconds) {
        // Not on the lead's list; the council's host-call finding (cs1 item 15), on three phones: what holds now.
        val (sim, from) = hostHeld()
        for (name in listOf("kit", "auk")) assertTrue("$name stayed in the Camp: ${sim[name].phases}", !sim[name].steppedOut(0))
        assertTrue("the members in step with each other: ${offMs(sim["kit"], sim["auk"], from, from + 40_000)} ms", offMs(sim["kit"], sim["auk"], from, from + 40_000) <= 2 * IN_STEP_MS)
        assertEquals(0L, otherSongMs(sim["kit"], sim["auk"], from, from + 40_000))
    }

    @Test
    fun `a host's incoming call does not send its members back to its held place (target)`() = runTest(timeout = 60.seconds) {
        val (sim, from) = hostHeld()
        for (name in listOf("kit", "auk")) assertEquals("$name: no jump back to the host's held place", emptyList<Long>(), replays(sim[name], from, from + 40_000))
    }

    // 3. A member switches to another app

    @Test
    fun `a member opening another app keeps the music in step, the step on time, a short underrun is caught up by speed, no jump`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000)
        val kit = sim["kit"]
        val wren = sim["wren"]
        val from = sim.now
        // The app switch: Main busy with UI work for about 1 s, and the audio running dry 250 ms as the other app opens.
        // CampFront runs each step ahead of the UI work queued (mt1): it waits only for the task in progress.
        kit.uiWork(1_000)
        kit.underrun(250)
        sim.run(15_000)
        sim.story(from - 500, from + 3_000, "kit opens another app")
        val during = kit.stepLate.filter { it.first in from until from + 1_000 }
        assertTrue("the steps went on during the UI work: $during", during.size >= 2)
        assertTrue("each step late by a UI task at most: $during", during.all { it.second <= UI_TASK_MS })
        assertEquals("no jump", emptyList<Long>(), jumps(kit, from, from + 15_000))
        assertTrue("the slip is the underrun's alone: ${gapMs(kit, wren, from, from + 15_000)} ms", gapMs(kit, wren, from, from + 15_000) <= 250)
        assertEquals("no song the Camp was not playing", 0L, otherSongMs(kit, wren, from, from + 15_000))
        assertTrue("no stale place: ${staleMs(kit, wren, from, from + 15_000)} ms", staleMs(kit, wren, from, from + 15_000) <= CampFollower.STEP_MS)
        assertTrue("in step again: ${offMs(kit, wren, from + 10_000, from + 15_000)} ms", offMs(kit, wren, from + 10_000, from + 15_000) <= IN_STEP_MS)
        assertTrue(!kit.steppedOut(0))
    }

    @Test
    fun `a member's main thread in one long task for a second holds the step, and the music plays on without a jump`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000)
        val kit = sim["kit"]
        val from = sim.now
        kit.mainBusyUntil = from + 1_000
        sim.run(10_000)
        assertEquals(emptyList<Long>(), jumps(kit, from, from + 10_000))
        assertEquals(0L, gapMs(kit, sim["wren"], from, from + 10_000))
        assertTrue(offMs(kit, sim["wren"], from, from + 10_000) <= IN_STEP_MS)
        assertTrue("steps went on after it", kit.steps.any { it.first > from + 1_000 })
    }

    // 4. Bluetooth in and out mid-song

    @Test
    fun `a Bluetooth device connecting mid-song costs the route's gap only, no seek on its first readings, then in step by speed`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000)
        val kit = sim["kit"]
        val wren = sim["wren"]
        val from = sim.now
        // The route opens in 200 ms; for 2 s the place reads up to 350 ms ahead of the music heard.
        kit.rerouted(gapMs = 200, readOff = 350)
        sim.run(20_000)
        sim.story(from - 500, from + 4_000, "kit's Bluetooth connects")
        assertEquals("no seek", emptyList<Long>(), jumps(kit, from, from + 20_000))
        assertTrue("one gap, the route's: ${gapMs(kit, wren, from, from + 20_000)} ms", gapMs(kit, wren, from, from + 20_000) <= 200)
        assertEquals("no song the Camp was not playing", 0L, otherSongMs(kit, wren, from, from + 20_000))
        assertTrue("no stale place: ${staleMs(kit, wren, from, from + 20_000)} ms", staleMs(kit, wren, from, from + 20_000) <= CampFollower.STEP_MS)
        assertTrue("in step again: ${offMs(kit, wren, from + 12_000, from + 20_000)} ms", offMs(kit, wren, from + 12_000, from + 20_000) <= IN_STEP_MS)
        assertTrue(!kit.steppedOut(0))
    }

    @Test
    fun `a Bluetooth device going away pauses that member as its own Pause, and Play brings it back in step`() = runTest(timeout = 60.seconds) {
        // By design (cs1 item 2 deviation): headphones or a speaker out is the user's own Pause (AUDIO_BECOMING_NOISY).
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000)
        val kit = sim["kit"]
        val wren = sim["wren"]
        kit.noisy()
        sim.run(5_000)
        assertEquals(StepOut.PAUSED, kit.camp.view.value.away)
        val back = sim.now
        kit.userPlay()
        sim.run(15_000)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        assertTrue(offMs(kit, wren, back + 5_000, back + 15_000) <= IN_STEP_MS)
        assertEquals(0L, otherSongMs(kit, wren, back, back + 15_000))
    }

    // 5. A slow, jittery network that loses some states

    private val slow = Line(upMs = 150, downMs = 150, jitterMs = 600, lossPct = 15)

    /**
     * Kit and Auk on 300 to 1500 ms through the server and back (150 to 750 ms each way), 15 percent of the states to them
     * lost on their live links and fetched again as they come back; the host taps Next after a minute.
     */
    private fun TestScope.slowNet(line: Line = slow, beforeNext: (Sim) -> Unit = {}): Triple<Sim, Long, Long> {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000, lines = LINES + mapOf("kit" to line, "auk" to line), settleMs = 20_000)
        val from = sim.now
        sim.run(60_000)
        val next = sim.now
        beforeNext(sim)
        sim["wren"].userNext()
        sim.run(30_000)
        sim.story(next - 500, next + 4_000, "slow network, host's Next")
        return Triple(sim, from, next)
    }

    @Test
    fun `on a slow jittery network that loses states the members stay in step, never step out, and follow the host's Next`() = runTest(timeout = 60.seconds) {
        val (sim, from, next) = slowNet()
        val wren = sim["wren"]
        for (name in listOf("kit", "auk")) {
            val member = sim[name]
            assertTrue("$name: ${offMs(member, wren, from, next)} ms", offMs(member, wren, from, next) <= IN_STEP_MS)
            assertEquals(emptyList<Long>(), jumps(member, from, next))
            assertTrue("$name never stepped out or waited", !member.steppedOut(0) && !member.camp.view.value.waiting)
            // The Next reaches a member up to 1.5 s late: the old song that long, never a third.
            assertTrue("$name on the old song after the Next: ${staleMs(member, wren, next, next + 30_000)} ms", staleMs(member, wren, next, next + 30_000) <= SLOW_NEXT_MS)
            assertTrue("$name in step after the Next: ${offMs(member, wren, next + 8_000, next + 30_000)} ms", offMs(member, wren, next + 8_000, next + 30_000) <= IN_STEP_MS)
            assertTrue("$name heard the bell's place twice: ${replays(member, next, next + 30_000)}", replays(member, next, next + 30_000).isEmpty())
        }
    }

    // Finding in2-2, split as the lead ruled (v44-lead-decisions.md 11): a member whose Next came late, lost and come again
    // later or come with less time left than its player takes to play it (11a), cannot start with the others (nobody waits
    // for it), so it joins at the live place; the others start together.

    @Test
    fun `on a slow network that delivers every state the host's Next starts the new song on every phone together, after a short fade, never twice (target)`() = runTest(timeout = 60.seconds) {
        val (sim, _, next) = slowNet(slow.copy(lossPct = 0))
        val starts = sim.phones.values.associate { phone -> phone.name to phone.span(next, next + 10_000).first { it.hash == "h-bell" } }
        val host = starts.getValue("wren")
        for (phone in sim.phones.values) {
            val start = starts.getValue(phone.name)
            assertTrue("${phone.name} starts the bell within $IN_STEP_MS ms of the host: $starts", abs(start.atMs - host.atMs) <= IN_STEP_MS)
            assertTrue("${phone.name} hears the bell's start: ${start.positionMs} ms", start.positionMs <= CampFollower.STEP_MS)
            assertTrue("${phone.name}: the old song ends in a short fade, silence at most $FADE_WAIT_MS ms", phone.span(next, start.atMs).count { it.hash == null } * TICK_MS <= FADE_WAIT_MS)
            assertTrue("${phone.name}: no old song after the bell starts", phone.span(start.atMs, next + 10_000).none { it.hash == "h-lantern" })
            assertEquals("${phone.name}: the bell's place heard once", emptyList<Long>(), replays(phone, next, next + 30_000))
        }
    }

    @Test
    fun `on a slow network that loses states a member whose Next came late joins the new song at the live place within the resend window, the others together (target)`() = runTest(timeout = 60.seconds) {
        val (sim, _, next) = slowNet { it["wren"].loseStates["kit"] = 1 }
        val wren = sim["wren"]
        val late = sim.lateFor(next)
        assertTrue("kit's state was lost: $late", "kit" in late)
        val starts = sim.phones.values.associate { phone -> phone.name to phone.span(next, next + 10_000).first { it.hash == "h-bell" } }
        val host = starts.getValue("wren")
        for (phone in sim.phones.values) {
            val start = starts.getValue(phone.name)
            if (phone.name in late) {
                assertTrue("${phone.name} joins the bell within $RESEND_WINDOW_MS ms of the host: $starts", start.atMs - host.atMs in 0..RESEND_WINDOW_MS)
                val live = wren.at(start.atMs)!!
                assertTrue("${phone.name} joins at the live place: ${start.positionMs} ms, the host ${live.positionMs} ms", live.hash == "h-bell" && abs(start.positionMs - live.positionMs) <= IN_STEP_MS)
            } else {
                assertTrue("${phone.name} hears the bell's start: ${start.positionMs} ms", start.positionMs <= CampFollower.STEP_MS)
                assertTrue("${phone.name}: the old song ends in a short fade, silence at most $FADE_WAIT_MS ms", phone.span(next, start.atMs).count { it.hash == null } * TICK_MS <= FADE_WAIT_MS)
            }
            assertTrue("${phone.name}: no old song after the bell starts", phone.span(start.atMs, next + 10_000).none { it.hash == "h-lantern" })
            assertEquals("${phone.name}: the bell's place heard once", emptyList<Long>(), replays(phone, next, next + 30_000))
        }
        assertWithHost(starts.filterKeys { it !in late }, first = true)
        sim.assertSecondStart()
    }

    @Test
    fun `a host's Next whose state send to one member got no answer still reaches that member soon`() = runTest(timeout = 60.seconds) {
        // F1 (rt1): one failed send on the host's side (the network blinked as it sent): the same state goes to that member
        // again half a second on, not at the heartbeat 15 s on.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        sim.run(5_000)
        val next = sim.now
        sim["wren"].failStates["kit"] = 1
        sim["wren"].userNext()
        sim.run(20_000)
        sim.story(next - 500, next + 4_000, "host's Next, its state to kit got no answer")
        assertTrue("kit on the old song after the Next: ${staleMs(sim["kit"], sim["wren"], next, next + 20_000)} ms", staleMs(sim["kit"], sim["wren"], next, next + 20_000) <= SLOW_NEXT_MS)
        assertTrue("kit in step after it: ${offMs(sim["kit"], sim["wren"], next + 8_000, next + 20_000)} ms", offMs(sim["kit"], sim["wren"], next + 8_000, next + 20_000) <= IN_STEP_MS)
        assertTrue(!sim["kit"].steppedOut(0))
        // The state sent again changes kit's song once, and its place is heard once.
        val songs = sim["kit"].span(next, next + 20_000).mapNotNull { it.hash }
        assertEquals("kit's songs after the Next", listOf("h-lantern", "h-bell"), songs.distinct())
        assertEquals("kit's song changed once", 1, songs.zipWithNext().count { (a, b) -> a != b })
        assertEquals("kit heard the bell's place once", emptyList<Long>(), replays(sim["kit"], next, next + 20_000))
    }

    @Test
    fun `a member whose join's first Camp state got no answer at the host still joins and plays the Camp's place`() = runTest(timeout = 60.seconds) {
        // F1 (rt1): the join on a flaky network: the host's state answering it never reached the server; it goes again
        // half a second on, so kit listens about as soon as auk, not after the heartbeat or "Could not reach".
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000, settleMs = 20_000) { it["wren"].failStates["kit"] = 1 }
        val joinedAt = 3_000L
        sim.story(joinedAt, joinedAt + 20_000, "kit's first state lost at its join")
        val heard = sim["kit"].span(joinedAt, joinedAt + 20_000).first { it.hash != null }
        val auk = sim["auk"].span(joinedAt, joinedAt + 20_000).first { it.hash != null }
        println("  kit plays ${heard.atMs - joinedAt} ms after the join, auk ${auk.atMs - joinedAt} ms")
        assertTrue("kit plays within $LOST_JOIN_MS ms of auk: ${heard.atMs - auk.atMs} ms", heard.atMs - auk.atMs <= LOST_JOIN_MS)
        assertTrue(offMs(sim["kit"], sim["wren"], heard.atMs + 5_000, joinedAt + 20_000) <= IN_STEP_MS)
        // One join: kit went from joining to listening once, never back to the invite, and the host lists it once.
        assertEquals(listOf(CampPhase.JOINING, CampPhase.LISTENING), sim["kit"].phases.map { it.second }.dropWhile { it != CampPhase.JOINING })
        assertEquals(1, sim["wren"].camp.view.value.state!!.members.count { it.self == "s-kit" })
        assertEquals("kit's songs", listOf("h-lantern"), sim["kit"].span(joinedAt, joinedAt + 20_000).mapNotNull { it.hash }.distinct())
    }

    // Council round 3 (fx1): delays on the host before its state is stamped, a song's audio hashed or a post in flight

    /** Every phone in step, the host's Next [before] ([Sim] set up) and 10 s on: when each phone starts the bell. */
    private fun TestScope.nextAfter(before: (Sim) -> Unit): Pair<Sim, Map<String, Heard>> {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        sim.run(5_000)
        val next = sim.now
        before(sim)
        sim["wren"].userNext()
        sim.run(10_000)
        sim.story(next - 500, next + 4_000, "host's Next, delayed on the host")
        return sim to sim.phones.values.associate { phone -> phone.name to phone.span(next, next + 10_000).first { it.hash == "h-bell" } }
    }

    @Test
    fun `a host whose player takes a second to read its song still starts its Next on every phone together`() = runTest(timeout = 60.seconds) {
        // Council round 3: the start was fixed at the host's first turn and its state stamped after the song's audio was
        // hashed, so the members got it that much late.
        val (sim, starts) = nextAfter { it["wren"].hashMs = 1_200 }
        assertWithHost(starts, first = true)
        for ((name, start) in starts) {
            assertTrue("$name hears the bell's start: ${start.positionMs} ms", start.positionMs <= CampFollower.STEP_MS)
        }
        sim.assertSecondStart()
    }

    @Test
    fun `a host's post to one member hanging as it taps Next keeps the others' start, and that member joins at the live place`() = runTest(timeout = 60.seconds) {
        // Council round 3: the host's states waited for every member's post, so one in flight held the Next back for all.
        lateinit var wren: Sim.Phone
        val (sim, starts) = nextAfter { set ->
            wren = set["wren"]
            // A heartbeat's post to auk hangs 2 s; the Next's goes after it, as quick as ever.
            wren.slowTo["auk"] = 2_000
            backgroundScope.launch { wren.camp.changed(player = false) }
            set.run(200)
            wren.slowTo.clear()
        }
        val host = starts.getValue("wren")
        val kit = starts.getValue("kit")
        val auk = starts.getValue("auk")
        assertWithHost(mapOf("wren" to host, "kit" to kit), first = true)
        assertTrue("kit hears the bell's start: ${kit.positionMs} ms", kit.positionMs <= CampFollower.STEP_MS)
        // Auk's states wait for the post in flight, the newest only then: it joins at the live place within the resend
        // window, a put-on's landing off it, and is in step a few seconds on.
        assertTrue("auk joins the bell within $RESEND_WINDOW_MS ms of the host: $starts", auk.atMs - host.atMs in 0..RESEND_WINDOW_MS)
        assertTrue("auk joins at the live place: ${auk.positionMs} ms, the host ${wren.at(auk.atMs)!!.positionMs} ms", abs(auk.positionMs - wren.at(auk.atMs)!!.positionMs) <= CampFollower.STEP_MS)
        assertTrue("auk in step: ${offMs(sim["auk"], wren, auk.atMs + 6_000, auk.atMs + 8_000)} ms", offMs(sim["auk"], wren, auk.atMs + 6_000, auk.atMs + 8_000) <= IN_STEP_MS)
        sim.assertSecondStart()
    }

    @Test
    fun `a member who joined a moment ago starts the host's Next with the others (target)`() = runTest(timeout = 60.seconds) {
        // Council round 4 (fx6 item 5): Auk joins once Kit and Wren play on, plays the Camp's place a few seconds, and the
        // host taps Next before Auk's first HERE told its own time to play: every phone still starts the bell together.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000, members = listOf("kit"))
        joins(sim, "auk")
        sim.run(6_000)
        assertEquals(CampPhase.LISTENING, sim["auk"].camp.view.value.phase)
        val next = sim.now
        sim["wren"].userNext()
        sim.run(10_000)
        sim.story(next - 500, next + 4_000, "auk joined 6 s before the host's Next")
        val starts = sim.phones.values.associate { phone -> phone.name to phone.span(next, next + 10_000).first { it.hash == "h-bell" } }
        assertWithHost(starts, first = true)
        for ((name, start) in starts) {
            assertTrue("$name hears the bell's start: ${start.positionMs} ms", start.positionMs <= CampFollower.STEP_MS)
            assertEquals("$name: the bell's place heard once", emptyList<Long>(), replays(sim[name], next, next + 10_000))
        }
        sim.assertSecondStart()
    }

    @Test
    fun `a member's ask brings a friend on KJB 4_4 into a Camp of mixed KJBs, in step with the others, and a 4_5 member's ask is never acked (F1)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000, lines = LINES + ("rook" to Line(60, 40, jitterMs = 20)), levels = mapOf("auk" to Messages.SOCIAL_LEVEL, "rook" to Messages.CAMP_LEVEL))
        val host = sim["wren"]
        backgroundScope.launch { sim["kit"].camp.bring(listOf("f-rook")) }
        backgroundScope.launch { sim["auk"].camp.bring(listOf("f-rook")) }
        sim.run(1_000)
        assertEquals(setOf("s-rook"), sim["kit"].camp.view.value.brought)
        assertEquals("Auk's KJB, as its host knows it, is 4.5", emptySet<String>(), sim["auk"].camp.view.value.brought)
        assertEquals(listOf(CampBring("f-kit", "kit", "f-rook", "rook")), host.camp.view.value.brings)
        backgroundScope.launch { assertTrue(host.camp.answerBring("f-rook", true)) }
        sim.run(1_000)
        assertEquals("wren", sim["rook"].camp.view.value.invites.single().hostName)
        joins(sim, "rook")
        sim.run(12_000)
        assertEquals(CampPhase.LISTENING, sim["rook"].camp.view.value.phase)
        val settled = sim.now
        sim.run(8_000)
        assertTrue("rook in step: ${offMs(sim["rook"], host, settled, sim.now)} ms", offMs(sim["rook"], host, settled, sim.now) <= IN_STEP_MS)
        assertTrue(sim["rook"].span(settled, sim.now).any { it.hash != null })
    }

    @Test
    fun `a member joining is in step with the host 2 s after its first sound, its put-on's landing dipped at once, never left to speed (fx6 item 7)`() = runTest(timeout = 60.seconds) {
        // fx4's measure (fx6 item 7): a member's first put-on, its put-on lead not learnt yet, landed 400 ms behind, just
        // under a seek, and took 13 s of speed to come in step.
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000, settleMs = 9_000)
        sim.story(3_000, 10_000, "join and settle")
        for (name in listOf("kit", "auk")) {
            val first = sim[name].span(3_000, 12_000).first { it.hash != null }
            assertTrue("$name in step 2 s after its first sound at ${first.atMs}: ${offMs(sim[name], sim["wren"], first.atMs + 2_000, first.atMs + 6_000)} ms", offMs(sim[name], sim["wren"], first.atMs + 2_000, first.atMs + 6_000) <= IN_STEP_MS)
        }
    }

    @Test
    fun `a member whose main thread is busy across the host's start is sought under its hold and comes in in step with the host (fx6 item 6)`() = runTest(timeout = 60.seconds) {
        // Grok round 4: woken after the start, a held member was sought to the live place a seek's lead on, but under its hold it
        // sounds a start's time after its seek is ready too: it came in that much behind and drew the others up.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        val kit = sim["kit"]
        sim.run(5_000)
        val tap = sim.now
        sim["wren"].userNext()
        while (kit.steps.lastOrNull()?.second?.hold != true && sim.now < tap + 3_000) sim.run(TICK_MS)
        val start = kit.sentHere.last { it.state.startMs != null }.state.startMs!! - SERVER
        // Held for its start: its main thread then busy till 300 ms past it.
        kit.mainBusyUntil = start + 300
        sim.run(10_000)
        sim.story(tap - 500, tap + 4_000, "kit's main thread busy across the start")
        val first = kit.span(start, start + 3_000).first { it.hash == "h-bell" }
        val host = sim["wren"].at(first.atMs)!!
        assertTrue("kit comes in at the host's place: ${first.positionMs} ms, the host ${host.positionMs} ms", host.hash == "h-bell" && abs(first.positionMs - host.positionMs) <= IN_STEP_MS)
        assertTrue("kit in step: ${offMs(kit, sim["wren"], first.atMs, first.atMs + 5_000)} ms", offMs(kit, sim["wren"], first.atMs, first.atMs + 5_000) <= IN_STEP_MS)
    }

    // 6. The host hands over mid-song

    @Test
    fun `a host handing over mid-song leaves the two members in step with no gap, and the next song change goes on`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune), startMs = 150_000)
        val kit = sim["kit"]
        val auk = sim["auk"]
        val from = sim.now
        backgroundScope.launch { assertTrue(sim["wren"].camp.leave("f-kit")) }
        sim.run(60_000)
        sim.story(from - 500, from + 3_000, "hand-over to kit")
        assertEquals(CampPhase.HOSTING, kit.camp.view.value.phase)
        assertEquals(CampPhase.LISTENING, auk.camp.view.value.phase)
        assertEquals("kit", auk.camp.view.value.hostName)
        // The lantern ends 40 s after the Camp started at 150 s into it: both cross to the bell together.
        for (member in listOf(kit, auk)) {
            val other = auk.takeIf { member == kit } ?: kit
            assertEquals("${member.name}: no gap at the hand-over", 0L, gapMs(member, other, from, from + 20_000))
            assertEquals(emptyList<Long>(), jumps(member, from, from + 20_000))
            assertTrue("${member.name}: no stale place: ${staleMs(member, other, from, from + 60_000)} ms", staleMs(member, other, from, from + 60_000) <= CampFollower.STEP_MS)
            assertTrue(!member.steppedOut(from - 10_000))
        }
        assertTrue("kit and auk in step: ${offMs(kit, auk, from, from + 60_000)} ms", offMs(kit, auk, from, from + 60_000) <= 2 * IN_STEP_MS)
        assertEquals("both cross to the bell", 0L, otherSongMs(kit, auk, from, from + 60_000))
        assertTrue("on the bell", kit.span(from + 50_000, from + 60_000).all { it.hash == "h-bell" })
    }

    // 7. The host's own queue runs out, then the host adds a song

    /** Wren's queue is the ferry alone, 8 s left at the Camp's start; once it ended, Wren adds the tin roof. */
    private fun TestScope.ranOut(): Pair<Sim, Long> {
        val sim = camp(listOf(ferryTune), startMs = 220_000)
        sim.run(30_000 - sim.now)
        assertTrue("the Camp's songs ran out: silent", listOf("wren", "kit", "auk").all { sim[it].at(sim.now - TICK_MS)?.hash == null })
        val added = sim.now
        backgroundScope.launch { assertTrue(sim["wren"].camp.add(listOf(tinTune.ref))) }
        sim.run(15_000)
        sim.story(added - 500, added + 4_000, "host adds a song once its queue ran out")
        return sim to added
    }

    @Test
    fun `songs added once the host's queue ran out play on every member from their start, together`() = runTest(timeout = 60.seconds) {
        val (sim, added) = ranOut()
        for (name in listOf("kit", "auk")) {
            val member = sim[name]
            val first = member.span(added, added + 15_000).first { it.hash != null }
            assertEquals("h-tin", first.hash)
            assertTrue("$name from its start: ${first.positionMs} ms", first.positionMs < 1_500)
            assertTrue("$name stayed in the Camp", !member.steppedOut(0))
        }
        assertTrue(offMs(sim["kit"], sim["auk"], added + 5_000, added + 15_000) <= 2 * IN_STEP_MS)
    }

    @Test
    fun `songs added once the host's queue ran out play on the host too, in step with its members (target)`() = runTest(timeout = 60.seconds) {
        val (sim, added) = ranOut()
        assertTrue("the host never stepped out", !sim["wren"].camp.view.value.let { it.away != null })
        assertTrue("the host hears its song", sim["wren"].span(added + 3_000, added + 15_000).all { it.hash == "h-tin" })
        // A start's landing off is read at rest first, then closed by speed: in step by 12 s on, near it before (sync441).
        sim.run(2_000)
        assertTrue("near in step before: ${offMs(sim["kit"], sim["wren"], added + 5_000, added + 12_000)} ms", offMs(sim["kit"], sim["wren"], added + 5_000, added + 12_000) <= NEAR_STEP_MS)
        assertTrue(offMs(sim["kit"], sim["wren"], added + 12_000, added + 17_000) <= IN_STEP_MS)
    }

    /**
     * The Camp played the ferry, then the tin roof to its end; then [by] adds the ferry again, each change of the queues
     * reaching the players [lagMs] late. What is wrong 15 s on, phone by phone.
     */
    private fun TestScope.addedAgain(by: String, lagMs: Long): List<String> {
        val sim = camp(listOf(ferryTune, tinTune), startMs = 220_000, joined = { sim -> sim.phones.values.forEach { it.bridgeLagMs = lagMs } })
        sim.run(180_000 - sim.now)
        assertTrue("the Camp's songs ran out", sim["wren"].camp.ranOutAt())
        assertTrue("silent", sim.phones.values.all { it.at(sim.now - TICK_MS)?.hash == null })
        assertTrue("nobody away before", sim.phones.values.all { it.camp.view.value.away == null })
        backgroundScope.launch { sim["wren"].camp.changeRules(CampSettings(CampControl.EVERYONE)) }
        sim.run(2_000)
        val added = sim.now
        var taken: Boolean? = null
        backgroundScope.launch { taken = sim[by].camp.add(listOf(ferryTune.ref)) }
        sim.run(15_000)
        assertEquals("the Camp took the song", true, taken)
        sim.story(added - 500, sim.now, "$by adds a song the Camp played before, lag $lagMs ms")
        return sim.phones.values.mapNotNull { phone ->
            val heard = phone.span(added + 5_000, added + 15_000).count { it.hash == "h-ferry" } * TICK_MS
            "${phone.name}: ferry heard $heard ms of 10010, away ${phone.camp.view.value.away}".takeIf { heard < 9_000 || phone.camp.view.value.away != null }
        }
    }

    @Test
    fun `a song the Camp played before is heard on every phone when its host adds it once the Camp ran out`() = runTest(timeout = 60.seconds) {
        assertEquals(emptyList<String>(), addedAgain(by = "wren", lagMs = 0))
    }

    @Test
    fun `a song the Camp played before is heard on every phone when its host adds it once the Camp ran out, the queue's change behind the loop's turn`() = runTest(timeout = 60.seconds) {
        assertEquals(emptyList<String>(), addedAgain(by = "wren", lagMs = 20))
    }

    @Test
    fun `a song the Camp played before is heard on every phone when a member adds it once the Camp ran out`() = runTest(timeout = 60.seconds) {
        assertEquals(emptyList<String>(), addedAgain(by = "kit", lagMs = 0))
    }

    @Test
    fun `a member cannot take the Camp's songs out of the queue here, and the Camp plays on`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(ferryTune, tinTune), startMs = 30_000)
        val kit = sim["kit"]
        assertFalse("refused", kit.userEmpties())
        sim.run(10_000)
        assertNull(kit.camp.view.value.away)
        assertTrue("the Camp's song", kit.span(sim.now - 8_000, sim.now).all { it.hash == "h-ferry" })
    }

    @Test
    fun `the last song of a member's own queue taken out while the Camp goes on stops this phone`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(ferryTune, tinTune), startMs = 30_000)
        val kit = sim["kit"]
        kit.plays(listOf(bellTune, lanternTune), 0)
        sim.run(3_000)
        kit.userPick(1)
        sim.run(3_000)
        assertEquals(StepOut.OWN, kit.camp.view.value.away)
        assertEquals("h-lantern", kit.at(sim.now - TICK_MS)?.hash)
        kit.userTakesOutPlaying()
        sim.run(5_000)
        assertTrue("silent", kit.span(sim.now - 3_000, sim.now).all { it.hash == null })
    }

    @Test
    fun `the last song of a member's own queue that plays on for a Camp's song not here stops this phone as it is taken out`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(ferryTune, tinTune), startMs = 30_000) { sim ->
            val kit = sim["kit"]
            kit.lacks += "h-ferry"
            kit.plays(listOf(bellTune, lanternTune), 0)
            sim.run(1_000)
            kit.userPick(1)
        }
        val kit = sim["kit"]
        assertEquals("h-lantern", kit.at(sim.now - TICK_MS)?.hash)
        assertNull(kit.camp.view.value.away)
        kit.userTakesOutPlaying()
        sim.run(5_000)
        assertTrue("silent", kit.span(sim.now - 3_000, sim.now).all { it.hash == null })
    }

    @Test
    fun `the Camp's last song taken out by its host leaves every phone silent in the Camp, and the next one added is heard`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(ferryTune, tinTune), startMs = 30_000)
        val wren = sim["wren"]
        wren.userNext()
        sim.run(8_000)
        wren.takeOut("h-tin")
        sim.run(5_000)
        assertTrue("the Camp ran out", wren.camp.ranOutAt())
        assertTrue("silent", sim.phones.values.all { it.at(sim.now - TICK_MS)?.hash == null })
        assertEquals(emptyList<String>(), sim.phones.values.filter { it.camp.view.value.away != null }.map { it.name })
        val added = sim.now
        backgroundScope.launch { assertTrue(wren.camp.add(listOf(bellTune.ref))) }
        sim.run(15_000)
        assertEquals(emptyList<String>(), sim.phones.values.filterNot { phone -> phone.span(added + 5_000, added + 15_000).all { it.hash == "h-bell" } }.map { it.name })
    }

    /** The Camp's last song plays, and [name] takes it out in the very moment [over] ends the Camp here. It must stop. */
    private fun TestScope.takenOutAsItEnds(name: String, over: suspend (Camp) -> Unit) {
        val sim = camp(listOf(ferryTune, tinTune), startMs = 30_000)
        val phone = sim[name]
        sim["wren"].userNext()
        sim.run(8_000)
        assertEquals("h-tin", phone.at(sim.now - TICK_MS)?.hash)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            phone.camp.view.first { it.phase !in Camp.LIVE }
            phone.userTakesOutPlaying()
        }
        backgroundScope.launch { over(phone.camp) }
        sim.run(5_000)
        assertTrue("silent", phone.span(sim.now - 3_000, sim.now).all { it.hash == null })
    }

    @Test
    fun `the last song taken out just as a member's Leave ends the Camp here stops this phone`() = runTest(timeout = 60.seconds) {
        takenOutAsItEnds("kit") { it.leave() }
    }

    @Test
    fun `the last song taken out just as the host's End ends the Camp stops this phone`() = runTest(timeout = 60.seconds) {
        takenOutAsItEnds("wren") { it.end() }
    }

    // Council round 4: the host's own moves the Camp cannot name, its late speaker, and its Play after its own Pause

    @Test
    fun `a host that taps a podcast plays it at once, never silent under a playing face, and its members play the Camp on (council round 4, P1, tl0 1260)`() = runTest(timeout = 60.seconds) {
        // Council round 4 (Opus, Fable P1): the move was taken for a start no state ever named, so the host's player faded
        // out and waited for good. The podcast is no song of the Camp's: the host is away on it (tl2b).
        val sim = camp(listOf(lanternTune, talkTune, bellTune), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        val tap = sim.now
        wren.plays(listOf(talkTune), 0)
        sim.run(5_000)
        sim.story(tap - 500, tap + 3_000, "the host taps a podcast")
        val first = wren.span(tap, tap + 5_000).firstOrNull { it.hash == "h-talk" }
        assertNotNull("the host plays the podcast", first)
        assertTrue("at once: ${first!!.atMs - tap} ms", first.atMs - tap <= 500)
        assertTrue("and goes on playing it", wren.span(tap + 1_000, tap + 5_000).all { it.hash == "h-talk" })
        assertEquals(StepOut.OWN, wren.camp.view.value.away)
        assertTrue("its members play the lantern on", listOf("kit", "auk").all { name -> sim[name].span(tap, tap + 5_000).all { it.hash == "h-lantern" } })
    }

    @Test
    fun `a host's Next past a song whose audio it cannot read starts the song after it on every phone together, and no phone plays the song unread (council round 4, P1, tl0 1277)`() = runTest(timeout = 60.seconds) {
        // Council round 4: the host played the unread song alone, silent on its members. Its hash fails twice, so the song is
        // dropped like a removed one (section 4, lead call 2).
        val sim = camp(listOf(lanternTune, bellTune, ferryTune, tinTune), startMs = 30_000, unreadable = setOf("h-bell"))
        val wren = sim["wren"]
        sim.run(3_000)
        val tap = sim.now
        wren.userNext()
        sim.run(10_000)
        sim.story(tap - 500, tap + 3_000, "the host's Next past a song it cannot read")
        assertTrue("no phone plays the bell", !sim.anyPlayed("h-bell", tap - 20_000, tap + 10_000))
        sim.assertTogether("h-ferry", tap, first = true)
        sim.assertSecondStart()
    }

    @Test
    fun `a host's fast double Next, each sent at once, plays no phone the song between, and the one after starts on every phone together (sync441)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        val tap = sim.now
        wren.userNext()
        sim.run(100)
        wren.userNext()
        sim.run(10_000)
        sim.story(tap - 500, tap + 3_000, "the host's fast double Next")
        assertTrue("no phone plays the bell", !sim.anyPlayed("h-bell", tap, tap + 10_000))
        sim.assertTogether("h-ferry", tap, first = true)
    }

    @Test
    fun `a host whose speaker is late is heard in step with its members, and its Next starts with theirs (council round 4, Opus P2)`() = runTest(timeout = 60.seconds) {
        // Council round 4 (Opus P2): the host's own "My speaker is late" counted for nothing on its own queue, so its members
        // played that much ahead of what its speaker played.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000, lateMs = mapOf("wren" to 300L))
        val wren = sim["wren"]
        sim.run(5_000)
        for (name in listOf("kit", "auk")) {
            assertTrue("$name in step with the host's speaker: ${offMs(sim[name], wren, sim.now - 3_000, sim.now)} ms", offMs(sim[name], wren, sim.now - 3_000, sim.now) <= IN_STEP_MS)
        }
        val next = sim.now
        wren.userNext()
        sim.run(17_000)
        sim.story(next - 500, next + 3_000, "a late speaker's host taps Next")
        val starts = sim.phones.values.associate { phone -> phone.name to phone.span(next, next + 10_000).first { it.hash == "h-bell" } }
        assertWithHost(starts, first = true)
        for (name in listOf("kit", "auk")) {
            // A start's landing off is read at rest first, then closed by speed: in step by 12 s on, near it before (sync441).
            assertTrue("$name near in step before: ${offMs(sim[name], wren, next + 5_000, next + 12_000)} ms", offMs(sim[name], wren, next + 5_000, next + 12_000) <= NEAR_STEP_MS)
            assertTrue("$name in step after it: ${offMs(sim[name], wren, next + 12_000, next + 17_000)} ms", offMs(sim[name], wren, next + 12_000, next + 17_000) <= IN_STEP_MS)
        }
        sim.assertSecondStart()
    }

    @Test
    fun `members whose speakers are late hear each start of the host's Nexts once, never cut and played again from its hold (start re-hold)`() = runTest(timeout = 60.seconds) {
        // A held start let go a start's lead and "My speaker is late" before its time was faded
        // out or held again by a step woken before it, once its lead was timed shorter (a phone's first start) or its clock
        // moved a little back: its first notes cut, then heard again from its place. A late Bluetooth speaker widens that wait.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000, lateMs = mapOf("kit" to 250L, "auk" to 450L))
        sim.run(5_000)
        for (hash in listOf("h-bell", "h-ferry")) {
            val next = sim.now
            sim["wren"].userNext()
            sim.run(10_000)
            sim.story(next - 500, next + 3_000, "the host taps Next, its members' speakers late")
            for (name in listOf("kit", "auk")) {
                val phone = sim[name]
                assertEquals("$name: $hash's start heard once", emptyList<Long>(), replays(phone, next, next + 10_000))
                val first = phone.span(next, next + 10_000).first { it.hash == hash }
                assertEquals("$name: no gap once $hash sounds", 0L, gapMs(phone, sim["wren"], first.atMs, next + 10_000))
            }
            // The host's first start in its Camp may sound before its members' (its own start not timed yet), as ever.
            sim.assertTogether(hash, next, first = hash == "h-bell")
        }
    }

    @Test
    fun `a host back from its own Pause comes in at the Camp's place, never pulling its members back (council round 4, Fable P2-2)`() = runTest(timeout = 60.seconds) {
        // Council round 4 (Fable P2-2): the host's queue went to the Camp's place as it was at its Play, and sounded a seek's
        // time later, behind it: its next state pulled every member back by that much.
        val sim = camp(listOf(ferryTune, bellTune), startMs = 30_000)
        val wren = sim["wren"]
        val kit = sim["kit"]
        sim.run(3_000)
        wren.userPause()
        sim.run(10_000)
        assertEquals(StepOut.PAUSED, wren.camp.view.value.away)
        val back = sim.now
        val before = kit.at(back - TICK_MS)!!
        wren.userPlay()
        sim.run(10_000)
        sim.story(back - 500, back + 3_000, "the host's Play after its own Pause")
        val after = kit.at(sim.now - TICK_MS)!!
        val pulled = before.positionMs + (after.atMs - before.atMs) - after.positionMs
        assertTrue("kit plays on as the Camp did, never pulled back: $pulled ms", abs(pulled) <= 30)
        assertNull(wren.camp.view.value.away)
        assertTrue("the host in step with it: ${offMs(wren, kit, back + 3_000, back + 10_000)} ms", offMs(wren, kit, back + 3_000, back + 10_000) <= IN_STEP_MS)
    }

    // Council round 5: the host back from its own Pause onto a song it chose meanwhile, and the host as the slowest loader

    @Test
    fun `a host that taps another song while paused on its own moves every phone to it at once, and its Play joins it at the live place (council round 5, Fable P1, 18_14)`() = runTest(timeout = 60.seconds) {
        // 18.14 (lead call 1, tl2b): a paused host's tap is a tap as usual, so its members start Tin Roof together at the tap,
        // from its start; the host stays silent till its Play, which rejoins the Camp where it is (tl0 :1342 changed).
        val sim = camp(listOf(ferryTune, bellTune, tinTune), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        wren.userPause()
        sim.run(5_000)
        assertEquals(StepOut.PAUSED, wren.camp.view.value.away)
        val tap = sim.now
        wren.userPick(2)
        sim.run(5_000)
        sim.story(tap - 500, tap + 4_000, "the host taps another song while paused")
        val firsts = sim.firsts("h-tin", tap)
        assertTrue("its members together, from its start: $firsts", listOf("kit", "auk").map { firsts.getValue(it)!! }.let { starts -> starts.maxOf { it.atMs } - starts.minOf { it.atMs } <= IN_STEP_MS && starts.all { it.positionMs <= CampFollower.STEP_MS } })
        assertTrue("the host silent till its Play", wren.span(tap, sim.now).all { it.hash == null })
        val back = sim.now
        val before = sim["kit"].at(back - TICK_MS)!!
        wren.userPlay()
        sim.run(10_000)
        sim.story(back - 500, back + 4_000, "the host's Play after its tap")
        sim.assertBackLive("h-tin", back, before, UNTIMED_PUT_ON_MS)
        assertNull(wren.camp.view.value.away)
    }

    @Test
    fun `a host back from its own Pause after the Camp moved on a song plays the Camp's song at the live place, every phone with it (council round 5, Fable P1 guard)`() = runTest(timeout = 60.seconds) {
        // The Night Ferry ends 25 s into the run, while the host is paused: its Play goes to the bell, where the Camp is.
        val sim = camp(listOf(ferryTune, bellTune, tinTune), startMs = 215_000)
        val wren = sim["wren"]
        val kit = sim["kit"]
        sim.run(2_000)
        wren.userPause()
        sim.run(15_000)
        assertEquals(StepOut.PAUSED, wren.camp.view.value.away)
        assertEquals("the Camp moved on", "h-bell", kit.at(sim.now - TICK_MS)?.hash)
        val back = sim.now
        val before = kit.at(back - TICK_MS)!!
        wren.userPlay()
        sim.run(10_000)
        sim.story(back - 500, back + 4_000, "the host's Play after the Camp moved on a song")
        // Today's values, pre-existing (Opus round 5 P3 F4, not needed for a 9; lead ruling, fx7): the ferry's place at the
        // Pause is heard ~170 ms on the host only, as the move to the bell is a change by hand, which a live Camp fades out
        // over the short fade; and the host's put-on lead is untimed (120 ms, its load and start 220), so it lands ~80 ms
        // behind the Camp and its next state pulls kit back that much.
        assertTrue("the paused ferry on the host a moment: ${wren.span(back, back + 10_000).count { it.hash == "h-ferry" } * TICK_MS} ms", wren.span(back, back + 10_000).count { it.hash == "h-ferry" } * TICK_MS <= 200)
        val host = wren.span(back, back + 10_000).first { it.hash == "h-bell" }
        assertTrue("the host on the Camp's song soon: ${host.atMs - back} ms", host.atMs - back <= 1_000)
        assertTrue("near the live place: $host, kit ${kit.at(host.atMs)}", abs(host.positionMs - kit.at(host.atMs)!!.positionMs) <= UNTIMED_PUT_ON_MS)
        assertTrue("and on it from then", wren.span(host.atMs, back + 10_000).all { it.hash == "h-bell" || it.hash == null })
        assertTrue("its follower's settling gap at most: ${wren.span(host.atMs, back + 10_000).count { it.hash == null } * TICK_MS} ms", wren.span(host.atMs, back + 10_000).count { it.hash == null } * TICK_MS <= GAP_NOW_MS)
        val after = kit.at(sim.now - TICK_MS)!!
        val pulled = before.positionMs + (after.atMs - before.atMs) - after.positionMs
        assertTrue("kit plays on, pulled back no more than that: $pulled ms", abs(pulled) <= UNTIMED_PUT_ON_MS)
        assertTrue("the host in step: ${offMs(wren, kit, back + 3_000, back + 10_000)} ms", offMs(wren, kit, back + 3_000, back + 10_000) <= IN_STEP_MS)
        assertTrue("no member hears the ferry again", listOf("kit", "auk").none { name -> sim[name].span(back, back + 10_000).any { it.hash == "h-ferry" } })
    }

    @Test
    fun `a host slower to load than its members starts its first Next on every phone together (council round 5, Opus F1)`() = runTest(timeout = 60.seconds) {
        // Council round 5 (Opus F1): a host that never timed a load made its move a default 120 ms before its start, and its
        // 420 ms load sounded ~300 ms after it, its next state pulling its members back.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000, loads = SLOW_HOST)
        sim.run(3_000)
        val tap = sim.now
        sim["wren"].userNext()
        sim.run(10_000)
        sim.story(tap - 500, tap + 3_000, "a host slow to load taps Next")
        sim.assertTogether("h-bell", tap, first = true)
        sim.assertSecondStart()
    }
    @Test
    fun `a host slower to load than its members starts its Next on every phone together after two Pauses and Plays of its own (council round 5, Opus F2, 18_14)`() = runTest(timeout = 60.seconds) {
        // Council round 5 (Opus F2): each Resume for everyone's hold, a seek in the song playing that is ready at once, was
        // timed as a load and pulled the host's time to be ready down, so its next song change sounded late. No group pause
        // since 18.14: the host's own Play rejoins with such a seek.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000, loads = SLOW_HOST)
        val wren = sim["wren"]
        sim.run(3_000)
        repeat(2) {
            wren.userPause()
            sim.run(5_000)
            wren.userPlay()
            sim.run(5_000)
        }
        val tap = sim.now
        wren.userNext()
        sim.run(10_000)
        sim.story(tap - 500, tap + 3_000, "a host slow to load taps Next after two Pauses and Plays of its own")
        // Its Plays rejoined with no start of the Camp's: this Next is its first start.
        sim.assertTogether("h-bell", tap, first = true)
    }

    // Council round 6: the host's load slower than the one it learnt, and the host back from its own Pause after its queue moved

    @Test
    fun `a host whose third load is slower than its first two is held till it is loaded and comes in at the live place, never pulling its members back (council round 6, Fable F1)`() = runTest(timeout = 60.seconds) {
        // Council round 6 (Fable F1): the host's move, made its learnt time to be ready before its time to play, was let go
        // then while it still loaded, and sounded late from its start; its next state pulled every member back to it.
        // Its quick loads cold, so each one is timed as a load (Grok round 6: a warm one is not).
        val sim = camp(listOf(lanternTune, bellTune, ferryTune, tinTune), startMs = 30_000, loads = LOADS + ("wren" to 150L))
        val wren = sim["wren"]
        sim.run(3_000)
        repeat(2) {
            wren.userNext()
            sim.run(8_000)
        }
        wren.loadMs = 400
        val tap = sim.now
        wren.userNext()
        sim.run(10_000)
        sim.story(tap - 500, tap + 3_000, "a host whose load is slower than the two before taps Next")
        sim.assertHostLoadsLate("h-tin", tap)
    }

    @Test
    fun `a host whose time to be ready was lowered by quick loads makes a cold one, held till it is loaded and at the live place, never pulling its members back (council round 6, Opus F2)`() = runTest(timeout = 60.seconds) {
        // Council round 6 (Opus F2): quick loads lowered the host's learnt time to be ready (each a third of the way), and a
        // cold load after them sounded late from its start, pulling every member back.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune, tinTune, lanternAgain), startMs = 30_000, loads = SLOW_HOST)
        val wren = sim["wren"]
        sim.run(3_000)
        wren.userNext()
        sim.run(8_000)
        wren.loadMs = 150
        repeat(3) {
            wren.userNext()
            sim.run(8_000)
        }
        // The bell again, next: a Timeline host has no row of a song played to tap (tl2b).
        backgroundScope.launch { assertTrue(wren.camp.add(listOf(bellTune.ref))) }
        sim.run(1_000)
        wren.loadMs = SLOW_HOST.getValue("wren")
        val tap = sim.now
        wren.userNext()
        sim.run(10_000)
        sim.story(tap - 500, tap + 3_000, "a host whose quick loads lowered its time to be ready makes a cold load")
        sim.assertHostLoadsLate("h-bell", tap)
    }

    @Test
    fun `a host whose Next went into a song already buffered still starts its next cold tap on every phone together (council round 6, Grok P2)`() = runTest(timeout = 60.seconds) {
        // Grok round 6 (P2): the warm Next was ready in tens of ms and taken at once as the host's time to be ready, so its
        // next cold load was made that late before its start and the host sounded it after its members.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune, tinTune), startMs = 30_000, loads = SLOW_HOST)
        val wren = sim["wren"]
        wren.warmNextMs = 20
        sim.run(3_000)
        wren.userNext()
        sim.run(8_000)
        val tap = sim.now
        wren.userPick(3)
        sim.run(10_000)
        sim.story(tap - 500, tap + 3_000, "a host's cold tap after a warm Next")
        sim.assertTogether("h-tin", tap)
    }

    /**
     * The host's tap at [tap] on the song of [hash], its load slower than its time to be ready: the members start it together
     * from its start; the host comes in once loaded at the live place, behind it no more than a move ready that late plays on
     * from its hold ([SPEED_FROM_MS], campHostStep), ahead at most by its untimed leads ([UNTIMED_IN_SONG_MS]); its states
     * never pull a member back (a jump's worth, [JUMP_MS]), nor push one on further; every phone in step after.
     */
    private fun Sim.assertHostLoadsLate(hash: String, tap: Long) {
        val firsts = firsts(hash, tap)
        assertTrue("every phone plays $hash: $firsts", firsts.values.all { it != null })
        val members = listOf("kit", "auk").associateWith { firsts.getValue(it)!! }
        assertTrue("the members together, from its start: $firsts", members.values.maxOf { it.atMs } - members.values.minOf { it.atMs } <= IN_STEP_MS && members.values.all { it.positionMs <= CampFollower.STEP_MS })
        val host = firsts.getValue("wren")!!
        val live = this["kit"].at(host.atMs)!!
        assertTrue("the host at the live place, never behind it: $firsts, kit then $live", live.hash == hash && host.positionMs - live.positionMs in -SPEED_FROM_MS..UNTIMED_IN_SONG_MS)
        for ((name, first) in members) {
            // From before the host's first state on the song to the end: played on as the Camp did.
            val before = this[name].at(first.atMs + 100)!!
            val after = this[name].at(tap + 10_000 - TICK_MS)!!
            val pulled = before.positionMs + (after.atMs - before.atMs) - after.positionMs
            assertTrue("$name never pulled back: $pulled ms", pulled in -UNTIMED_IN_SONG_MS..JUMP_MS)
            assertTrue("$name in step: ${offMs(this[name], this["wren"], tap + 5_000, tap + 10_000)} ms", offMs(this[name], this["wren"], tap + 5_000, tap + 10_000) <= IN_STEP_MS)
        }
    }

    @Test
    fun `a host that puts a song next while paused, the Camp moved on, plays the Camp's song at the live place, every phone with it (council round 6, Opus F1)`() = runTest(timeout = 60.seconds) {
        // Council round 6 (Opus F1): the host's Play looked for the Camp's song only at its queue's offset from its Pause; the
        // song put next took that place, so it resumed the ferry where it paused and pulled the whole Camp back to it.
        val sim = camp(listOf(ferryTune, bellTune, tinTune), startMs = 215_000)
        val wren = sim["wren"]
        sim.run(2_000)
        wren.userPause()
        sim.run(15_000)
        assertEquals(StepOut.PAUSED, wren.camp.view.value.away)
        assertEquals("the Camp moved on", "h-bell", sim["kit"].at(sim.now - TICK_MS)?.hash)
        backgroundScope.launch { wren.camp.add(listOf(lanternTune.ref)) }
        sim.run(1_000)
        val back = sim.now
        val before = sim["kit"].at(back - TICK_MS)!!
        wren.userPlay()
        sim.run(10_000)
        sim.story(back - 500, back + 4_000, "the host puts a song next while paused, then plays")
        sim.assertBackLive("h-bell", back, before, UNTIMED_PUT_ON_MS)
        // The paused ferry a moment on the host only, its move to the bell a change by hand (the guard above's).
        assertTrue("the paused ferry on the host a moment: ${wren.span(back, back + 10_000).count { it.hash == "h-ferry" } * TICK_MS} ms", wren.span(back, back + 10_000).count { it.hash == "h-ferry" } * TICK_MS <= 200)
        assertTrue("no member hears the ferry again", listOf("kit", "auk").none { name -> sim[name].span(back, back + 10_000).any { it.hash == "h-ferry" } })
        assertTrue("no phone plays the song put next", !sim.anyPlayed("h-lantern", back, back + 10_000))
    }

    @Test
    fun `a host that drags the Camp's song above the one it paused on plays the Camp's song at the live place, every phone with it (Grok review of fx8, F2)`() = runTest(timeout = 60.seconds) {
        // Grok review of fx8 (F2): the Camp's song moved before the paused one, its Play looked for it only after that one,
        // missed it, and resumed the ferry where it paused, pulling the whole Camp back to it.
        val sim = camp(listOf(ferryTune, bellTune, tinTune), startMs = 215_000)
        val wren = sim["wren"]
        sim.run(2_000)
        wren.userPause()
        sim.run(15_000)
        assertEquals(StepOut.PAUSED, wren.camp.view.value.away)
        assertEquals("the Camp moved on", "h-bell", sim["kit"].at(sim.now - TICK_MS)?.hash)
        wren.userMove(1, 0)
        sim.run(1_000)
        val back = sim.now
        val before = sim["kit"].at(back - TICK_MS)!!
        wren.userPlay()
        sim.run(10_000)
        sim.story(back - 500, back + 4_000, "the host drags the Camp's song above the paused one, then plays")
        sim.assertBackLive("h-bell", back, before, UNTIMED_PUT_ON_MS)
        assertTrue("no member hears the ferry again", listOf("kit", "auk").none { name -> sim[name].span(back, back + 10_000).any { it.hash == "h-ferry" } })
    }

    @Test
    fun `a host whose player went on to the next song just before its own Pause plays it at the live place, every phone with it (council round 6, Opus F1)`() = runTest(timeout = 60.seconds) {
        // Council round 6 (Opus F1): paused before its state named the bell, the host's Play looked for the bell one song past
        // the one it was on, missed it, and resumed the bell where it paused, pulling the whole Camp back to it.
        val sim = camp(listOf(ferryTune, bellTune, tinTune), startMs = 220_000)
        val wren = sim["wren"]
        while (wren.heard.last().hash != "h-bell") sim.run(TICK_MS)
        wren.userPause()
        sim.run(10_000)
        assertEquals(StepOut.PAUSED, wren.camp.view.value.away)
        val back = sim.now
        val before = sim["kit"].at(back - TICK_MS)!!
        assertEquals("the Camp on the bell", "h-bell", before.hash)
        wren.userPlay()
        sim.run(10_000)
        sim.story(back - 500, back + 4_000, "the host's player went on to the bell just before its Pause, then plays")
        sim.assertBackLive("h-bell", back, before, IN_STEP_MS)
    }

    /**
     * The host's Play at [back] after its own Pause, the Camp on the song of [hash] (kit [before] it): the host on it soon,
     * within [offMs] of the live place, never a moment of the song it paused on, and on it from then (silent [GAP_NOW_MS] at most while its follower settles, as a
     * member's Play); kit plays on, pulled back no more than that; in step after.
     */
    private fun Sim.assertBackLive(hash: String, back: Long, before: Heard, offMs: Long) {
        val wren = this["wren"]
        val kit = this["kit"]
        val host = wren.span(back, back + 10_000).firstOrNull { it.hash == hash }
        assertTrue("the host on the Camp's song soon: $host", host != null && host.atMs - back <= 1_000)
        assertTrue("near the live place: $host, kit ${kit.at(host!!.atMs)}", abs(host.positionMs - kit.at(host.atMs)!!.positionMs) <= offMs)
        assertTrue("and no other song heard from its Play: ${wren.span(back, back + 10_000).filter { it.hash != hash && it.hash != null }.take(1)}", wren.span(back, back + 10_000).all { it.hash == hash || it.hash == null })
        assertTrue("its follower's settling gap at most: ${wren.span(host.atMs, back + 10_000).count { it.hash == null } * TICK_MS} ms", wren.span(host.atMs, back + 10_000).count { it.hash == null } * TICK_MS <= GAP_NOW_MS)
        val after = kit.at(now - TICK_MS)!!
        val pulled = before.positionMs + (after.atMs - before.atMs) - after.positionMs
        assertTrue("kit plays on, pulled back no more than that: $pulled ms", after.hash == hash && abs(pulled) <= offMs)
        assertTrue("the host in step: ${offMs(wren, kit, back + 3_000, back + 10_000)} ms", offMs(wren, kit, back + 3_000, back + 10_000) <= IN_STEP_MS)
    }

    /** Each phone's first sound of the song of [hash] from [fromMs] on, 10 s at most, by name (null: never). */
    private fun Sim.firsts(hash: String, fromMs: Long): Map<String, Heard?> = phones.values.associate { phone -> phone.name to phone.span(fromMs, fromMs + 10_000).firstOrNull { it.hash == hash } }

    /**
     * Every phone of [names] starts the song of [hash] after [fromMs], from its start, with the others ([assertWithHost]; at
     * the host's [first] start in its Camp, the host up to [HOST_FIRST_START_MS] early).
     */
    private fun Sim.assertTogether(hash: String, fromMs: Long, first: Boolean = false, names: Set<String> = phones.keys) {
        val firsts = firsts(hash, fromMs).filterKeys { it in names }
        assertTrue("every phone plays $hash: $firsts", firsts.values.all { it != null })
        assertWithHost(firsts.mapValues { it.value!! }, first)
        assertTrue("from its start: $firsts", firsts.values.all { it!!.positionMs <= CampFollower.STEP_MS })
    }

    /**
     * The [starts] of a song by name, the host's ("wren") among them: the members within [IN_STEP_MS] of each other, and of
     * the host; at its [first] start in its Camp, the host up to [HOST_FIRST_START_MS] before them, never later.
     */
    private fun assertWithHost(starts: Map<String, Heard>, first: Boolean) {
        val host = starts.getValue("wren").atMs
        val members = starts.filterKeys { it != "wren" }.values.map { it.atMs }
        assertTrue("the members together: $starts", members.isEmpty() || members.max() - members.min() <= IN_STEP_MS)
        assertTrue("with the host${if (first) ", its first start" else ""}: $starts", members.all { it - host in -IN_STEP_MS..if (first) HOST_FIRST_START_MS else IN_STEP_MS })
    }

    /**
     * The members whose move after [fromMs] came late (in2-2, v44-lead-decisions.md 11a): the first of their states naming its
     * start came (one lost on its live link comes on reconnect, and any the network lost) with less time left than the
     * member's player takes from a move to its sound, as it last told its Camp. They join at the live place.
     */
    private fun Sim.lateFor(fromMs: Long): List<String> = phones.values.filter { phone ->
        val start = phone.sentHere.firstOrNull { it.postedAt >= fromMs && it.state.startMs != null }?.state?.startMs ?: return@filter false
        val came = phone.sentHere.filter { it.state.startMs == start }.minOf { it.arrivedAt!! }
        val prepares = phone.steps.lastOrNull { it.first <= came }?.second?.prepares
        assertNotNull("${phone.name} told its Camp its time to play", prepares)
        start - (SERVER + came) < prepares!!
    }.map { it.name }

    /**
     * The host's second tapped start in its Camp, 5 s on, its START lead timed by its first (lead ruling, fx7): its Next to
     * the Camp's next song starts it on every phone in the Camp together, within [IN_STEP_MS], in step on; a member whose
     * state came late on a lossy line ([lateFor]) at the live place. The Camp needs a song still to come for it.
     */
    private fun Sim.assertSecondStart(): Map<String, Heard?> {
        run(5_000)
        val tap = now
        val hash = this["wren"].camp.view.value.state!!.next.first().hash
        this["wren"].userNext()
        run(10_000)
        story(tap - 500, tap + 3_000, "the host's second start")
        val names = phones.filterValues { it.camp.view.value.phase in setOf(CampPhase.LISTENING, CampPhase.HOSTING) }.keys
        val late = lateFor(tap)
        assertTogether(hash, tap, names = names - late.toSet())
        for (name in late) {
            val first = this[name].span(tap, tap + 10_000).first { it.hash == hash }
            val live = this["wren"].at(first.atMs)!!
            assertTrue("$name, late, joins at the live place: ${first.positionMs} ms, the host ${live.positionMs} ms", live.hash == hash && abs(first.positionMs - live.positionMs) <= IN_STEP_MS)
        }
        for (name in names - "wren") {
            assertTrue("$name in step: ${offMs(this[name], this["wren"], tap + 2_000, tap + 6_000)} ms", offMs(this[name], this["wren"], tap + 2_000, tap + 6_000) <= IN_STEP_MS)
        }
        return firsts(hash, tap)
    }

    /**
     * Every phone plays the song of [hash] after [fromMs], the members in step with the host 2 to 6 s on. A member whose
     * held target changed at the same start (item 7) comes in at the host's place but ramps up from silence over its first
     * ~120 ms: a member-side finding (fx5 report), so no start-together bound here. After the host's [first] start in its
     * Camp, up to [HOST_FIRST_START_MS]: the members catch up by speed with a host that started that early.
     */
    private fun Sim.assertInStepOn(hash: String, fromMs: Long, first: Boolean = false) {
        val firsts = firsts(hash, fromMs)
        assertTrue("every phone plays $hash: $firsts", firsts.values.all { it != null })
        for (name in listOf("kit", "auk")) {
            assertTrue("$name in step: ${offMs(this[name], this["wren"], fromMs + 2_000, fromMs + 6_000)} ms", offMs(this[name], this["wren"], fromMs + 2_000, fromMs + 6_000) <= if (first) HOST_FIRST_START_MS else IN_STEP_MS)
        }
    }

    /** Whether any phone played the song of [hash] from [fromMs] to [toMs]. */
    private fun Sim.anyPlayed(hash: String, fromMs: Long, toMs: Long): Boolean = phones.values.any { phone -> phone.span(fromMs, toMs).any { it.hash == hash } }

    @Test
    fun `a host's Next within its own music still starts on every phone together after its wait (council round 4, item 1 regression)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        sim.run(3_000)
        val tap = sim.now
        sim["wren"].userNext()
        sim.run(10_000)
        sim.assertTogether("h-bell", tap, first = true)
        assertTrue("scheduled, never at once: ${sim.firsts("h-bell", tap)}", sim.firsts("h-bell", tap).getValue("wren")!!.atMs - tap >= 500)
        val second = sim.assertSecondStart()
        // Its START lead its first start's own time, at once (decision 31): its second start with its members', never ~56 ms
        // before them.
        val host = second.getValue("wren")!!.atMs
        assertTrue("the host's second start with its members: $second", listOf("kit", "auk").all { abs(second.getValue(it)!!.atMs - host) <= SECOND_START_MS })
    }
    @Test
    fun `a host back to its music after a podcast starts it on every phone together (council round 4, item 1 regression)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, talkTune, bellTune, ferryTune), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        val podcast = sim.now
        wren.plays(listOf(talkTune), 0)
        sim.run(5_000)
        assertEquals("the podcast plays on the host", "h-talk", wren.at(sim.now - TICK_MS)?.hash)
        assertTrue("its members play the lantern on (tl0 :1698)", listOf("kit", "auk").all { name -> sim[name].span(podcast, sim.now).all { it.hash == "h-lantern" } })
        // Back to the Camp (Rejoin), then its Next.
        backgroundScope.launch { wren.camp.rejoin() }
        sim.run(5_000)
        val tap = sim.now
        wren.userNext()
        sim.run(10_000)
        sim.story(tap - 500, tap + 3_000, "the host back to its music after a podcast")
        sim.assertTogether("h-bell", tap, first = true)
        sim.assertSecondStart()
    }
    @Test
    fun `a host whose songs take 2 s to read the first time still starts its Next on every phone together (council round 4, Grok review)`() = runTest(timeout = 60.seconds) {
        // Grok review: the 1.5 s backstop let the move go while its songs were still read, so the host started alone.
        val (sim, starts) = nextAfter { it["wren"].hashMs = 2_000 }
        assertWithHost(starts, first = true)
        for ((name, start) in starts) {
            assertTrue("$name hears the bell's start: ${start.positionMs} ms", start.positionMs <= CampFollower.STEP_MS)
        }
        sim.assertSecondStart()
    }

    @Test
    fun `a host's second tap while its first one's songs are read is the only one any phone plays (council round 4, GPT P1)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune, tinTune), startMs = 30_000)
        val wren = sim["wren"]
        wren.hashMs = 1_000
        sim.run(3_000)
        val tap = sim.now
        wren.userNext()
        sim.run(400)
        wren.userPick(2)
        sim.run(10_000)
        sim.story(tap - 500, tap + 4_000, "a second tap while the first one is read")
        assertTrue("no phone plays the first tap's song", !sim.anyPlayed("h-bell", tap, tap + 10_000))
        sim.assertTogether("h-ferry", tap, first = true)
        sim.assertSecondStart()
    }
    @Test
    fun `a host's song removed while its tap's songs are read is never played, the song after it is (council round 4, Grok F2)`() = runTest(timeout = 60.seconds) {
        // Grok review F2: the read of the removed song still in flight was stamped for the move, which kept its number.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune, tinTune, lanternAgain), startMs = 30_000)
        val wren = sim["wren"]
        wren.hashMs = 1_000
        sim.run(3_000)
        val tap = sim.now
        wren.userPick(2)
        sim.run(300)
        wren.takeOut("h-ferry")
        sim.run(10_000)
        sim.story(tap - 500, tap + 4_000, "the tapped song removed while it is read")
        assertTrue("no phone plays the song removed", !sim.anyPlayed("h-ferry", tap, tap + 10_000))
        sim.assertInStepOn("h-tin", tap, first = true)
        sim.assertSecondStart()
    }

    @Test
    fun `a host's post of its Camp before answering late never takes a member out of its new Camp (council round 4, GPT P2)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(ferryTune, bellTune, lanternTune), startMs = 30_000)
        val wren = sim["wren"]
        val kit = sim["kit"]
        // A state's post to Kit hangs 3 s, and its answer, once it comes, is null.
        wren.slowTo["kit"] = 3_000
        wren.nullAnswers["kit"] = 1
        backgroundScope.launch { wren.camp.changed(player = false) }
        sim.run(300)
        wren.slowTo.clear()
        backgroundScope.launch { kit.camp.leave() }
        sim.run(500)
        backgroundScope.launch { wren.camp.end() }
        sim.run(500)
        backgroundScope.launch { assertTrue(wren.camp.start(listOf("f-kit"), CampSettings())) }
        sim.run(1_000)
        val second = wren.camp.view.value.campId!!
        backgroundScope.launch { assertTrue(kit.camp.join(second)) }
        sim.run(12_000)
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        assertTrue("kit in the new Camp: ${wren.camp.view.value.state?.members}", wren.camp.view.value.state!!.members.any { it.name == "kit" })
        val tap = sim.now
        wren.userNext()
        sim.run(10_000)
        val firsts = sim.firsts("h-bell", tap)
        assertWithHost(mapOf("wren" to firsts.getValue("wren")!!, "kit" to firsts.getValue("kit")!!), first = true)
        sim.assertSecondStart()
    }

    @Test
    fun `a Play while the host's Next waits leaves the Next to start on every phone together (council round 4, P3)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        val tap = sim.now
        wren.userNext()
        sim.run(200)
        // The host's Play (a member's under Everyone controls, or the notification's) while the Next waits.
        backgroundScope.launch { wren.camp.control(CampAction.PLAY) }
        sim.run(10_000)
        sim.assertTogether("h-bell", tap, first = true)
        sim.assertSecondStart()
    }
    @Test
    fun `a host's read cut short once leaves its next Next to start on every phone together (council round 4, P3)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        wren.failReads = 1
        backgroundScope.launch { wren.camp.changed(player = false) }
        sim.run(1_000)
        val tap = sim.now
        wren.userNext()
        sim.run(10_000)
        sim.assertTogether("h-bell", tap, first = true)
        sim.assertSecondStart()
    }
    @Test
    fun `two states in a row a member got only when sent again leave the host's next Next as quick as before (council round 4, P3)`() = runTest(timeout = 60.seconds) {
        // Council round 4 (P3): the second read as the host's clock stepped, so its wait for the resend counted as Kit's
        // time to come, and the host's next move waited that much longer for everyone.
        val sim = camp(listOf(ferryTune, bellTune, lanternTune), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(5_000)
        repeat(2) {
            wren.failStates["kit"] = 1
            backgroundScope.launch { wren.camp.changed(player = false) }
            sim.run(2_000)
        }
        // Kit's next HERE tells its lead.
        sim.run(32_000)
        val tap = sim.now
        wren.userNext()
        sim.run(10_000)
        sim.assertTogether("h-bell", tap, first = true)
        val first = sim.firsts("h-bell", tap).getValue("wren")!!.atMs
        assertTrue("tap to sound ${first - tap} ms", first - tap <= TAP_TO_SOUND_MS)
        sim.assertSecondStart()
    }

    @Test
    fun `a host's tapped song removed during the wait plays the song after it in the queue, never the one after the song playing (council round 4, Grok item 7)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune, tinTune, lanternAgain), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        val tap = sim.now
        wren.userPick(2)
        sim.run(200)
        wren.takeOut("h-ferry")
        sim.run(10_000)
        sim.story(tap - 500, tap + 4_000, "the tapped song removed during the wait")
        assertTrue("no phone plays the song after the one playing", !sim.anyPlayed("h-bell", tap, tap + 10_000))
        sim.assertInStepOn("h-tin", tap, first = true)
        sim.assertSecondStart()
    }

    @Test
    fun `a host's tapped song removed during the wait starts the song after it on every phone together, at full volume (fx6, fx5's finding)`() = runTest(timeout = 60.seconds) {
        // fx5's finding (council round 4): a member whose held move changed song at the same start came in at the host's place
        // but up from silence over its first ~120 ms, 180 to 220 ms after the host.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune, tinTune, lanternAgain), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        val tap = sim.now
        wren.userPick(2)
        sim.run(200)
        wren.takeOut("h-ferry")
        sim.run(10_000)
        sim.story(tap - 500, tap + 4_000, "the tapped song removed during the wait, the song after it together")
        sim.assertTogether("h-tin", tap, first = true)
        sim.assertSecondStart()
    }
    @Test
    fun `a host's tapped last song removed during the wait lets the song playing play on, back up, on every phone (council round 4, Grok item 7)`() = runTest(timeout = 60.seconds) {
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        val wren = sim["wren"]
        sim.run(3_000)
        val tap = sim.now
        wren.userPick(2)
        sim.run(200)
        wren.takeOut("h-ferry")
        sim.run(8_000)
        sim.story(tap - 500, tap + 4_000, "the tapped last song removed during the wait")
        assertTrue("no phone plays another song", !sim.anyPlayed("h-bell", tap, tap + 8_000) && !sim.anyPlayed("h-ferry", tap, tap + 8_000))
        assertTrue("the host plays its song on", wren.span(tap + 2_000, tap + 8_000).all { it.hash == "h-lantern" })
        for (name in listOf("kit", "auk")) {
            assertTrue("$name in step: ${offMs(sim[name], wren, tap + 5_000, tap + 8_000)} ms", offMs(sim[name], wren, tap + 5_000, tap + 8_000) <= IN_STEP_MS)
        }
    }

    @Test
    fun `a host's Next whose song is removed before its player hears of it plays the song after it, never the old song alone (council round 4, Grok item 7)`() = runTest(timeout = 60.seconds) {
        // Grok round 4: the turn ran before the queue's change reached the player, took the removed song for the one after
        // the song playing, found it gone, and let the move go.
        val sim = camp(listOf(lanternTune, bellTune, ferryTune), startMs = 30_000)
        val wren = sim["wren"]
        wren.bridgeLagMs = 1_000
        sim.run(3_000)
        val tap = sim.now
        wren.userNext()
        sim.run(200)
        wren.takeOut("h-bell")
        sim.run(10_000)
        sim.story(tap - 500, tap + 4_000, "the Next's song removed before the player hears of it")
        assertTrue("no phone plays the song removed", !sim.anyPlayed("h-bell", tap, tap + 10_000))
        sim.assertInStepOn("h-ferry", tap, first = true)
        // No second start checked: the host's start went through the lagged bridge, and its player's measured start lead
        // (as any phone's after a slow start) plays its next start early till it settles.
    }

    // 8. The same song queued twice in a row

    /** Wren's queue plays the lantern, then the lantern again (another file of the same audio), then the bell. */
    private fun TestScope.sameTwice(): Pair<Sim, Long> {
                val sim = camp(listOf(lanternTune, lanternAgain, bellTune), startMs = 180_000)
        val change = 21_000L
        sim.run(change + 10_000 - sim.now)
        sim.story(change - 3_000, change + 3_000, "the same song twice in a row")
        return sim to change
    }

    @Test
    fun `the same song queued twice in a row plays twice on every member, its second start the Camp's`() = runTest(timeout = 60.seconds) {
        val (sim, change) = sameTwice()
        sim.run(7_000)
        for (name in listOf("kit", "auk")) {
            val member = sim[name]
            assertTrue("$name plays the lantern from its start again", member.span(change, change + 3_000).any { it.hash == "h-lantern" && it.positionMs < 2_000 })
            assertEquals("$name heard no song the Camp was not playing (the bell's start early)", 0L, otherSongMs(member, sim["wren"], change - 5_000, change + 10_000))
            // A start's landing off is read at rest first, then closed by speed: in step by 12 s on, near it before (sync441).
            assertTrue("$name near in step before: ${offMs(member, sim["wren"], change + 5_000, change + 12_000)} ms", offMs(member, sim["wren"], change + 5_000, change + 12_000) <= NEAR_STEP_MS)
            assertTrue("$name in step in the second play: ${offMs(member, sim["wren"], change + 12_000, change + 17_000)} ms", offMs(member, sim["wren"], change + 12_000, change + 17_000) <= IN_STEP_MS)
            assertTrue(!member.steppedOut(0))
        }
    }

    @Test
    fun `the same song queued twice in a row is heard to its end the first time, with no gap at the repeat (target)`() = runTest(timeout = 60.seconds) {
        val (sim, change) = sameTwice()
        for (name in listOf("kit", "auk")) assertTrue("${gapMs(sim[name], sim["wren"], change - 3_000, change + 2_000)} ms", gapMs(sim[name], sim["wren"], change - 3_000, change + 2_000) <= GAP_NOW_MS)
    }

    // 9. A member pauses, then plays once the Camp moved on 15 s

    private fun TestScope.pausedAway(): Pair<Sim, Long> {
        val sim = camp(listOf(lanternTune, bellTune), startMs = 30_000)
        val kit = sim["kit"]
        kit.userPause()
        sim.run(15_000)
        assertEquals(StepOut.PAUSED, kit.camp.view.value.away)
        val back = sim.now
        kit.userPlay()
        sim.run(15_000)
        sim.story(back - 500, back + 4_000, "kit's Play after 15 s paused")
        return sim to back
    }

    @Test
    fun `a member's Pause steps it out, and its Play 15 s on brings it back in step at the Camp's place`() = runTest(timeout = 60.seconds) {
        val (sim, back) = pausedAway()
        val kit = sim["kit"]
        val wren = sim["wren"]
        assertEquals(CampPhase.LISTENING, kit.camp.view.value.phase)
        assertEquals(0L, otherSongMs(kit, wren, back, back + 15_000))
        assertTrue("in step: ${offMs(kit, wren, back + 4_000, back + 15_000)} ms", offMs(kit, wren, back + 4_000, back + 15_000) <= IN_STEP_MS)
        assertTrue("the old place is short: ${staleMs(kit, wren, back, back + 15_000)} ms", staleMs(kit, wren, back, back + 15_000) <= STALE_NOW_MS)
    }

    @Test
    fun `a member's Play after a Pause plays no stale place for more than one follow step (target)`() = runTest(timeout = 60.seconds) {
        val (sim, back) = pausedAway()
        assertTrue("${staleMs(sim["kit"], sim["wren"], back, back + 15_000)} ms", staleMs(sim["kit"], sim["wren"], back, back + 15_000) <= CampFollower.STEP_MS)
    }

    // 11. The host stops without a word: who takes the Camp over (R20, Q14, T-A11-19)

    /**
     * Wren's Camp on the ferry and the tin roof, Kit joined first, then Auk; [before] runs, then Wren is gone without a word
     * ([Sim.Phone.down]) at the time returned.
     */
    private fun TestScope.hostGone(before: (Sim) -> Unit = {}): Pair<Sim, Long> {
        val sim = camp(listOf(ferryTune, tinTune), startMs = 0)
        before(sim)
        sim["wren"].down = true
        return sim to sim.now
    }

    /** [name]'s Camp, as its phone has it now. */
    private fun Sim.view(name: String): CampView = this[name].camp.view.value

    /** The members' selves in the order the last state [name] holds lists them. */
    private fun Sim.order(name: String): List<String?> = view(name).state!!.members.map { it.self }

    /** When [this] phone first hosted, if it did (Wren from its start). */
    private fun Sim.Phone.hostedAt(): Long? = phases.firstOrNull { it.second == CampPhase.HOSTING }?.first

    /** How long after the last state that reached [this] phone before it hosted, it hosted: its quiet at the take-over. */
    private fun Sim.Phone.quietAtTakeOver(): Long = hostedAt()!!.let { at -> at - sentHere.mapNotNull { it.arrivedAt }.filter { it <= at }.max() }

    private fun Sim.hosts(): List<String> = phones.values.filter { !it.down && it.camp.view.value.phase == CampPhase.HOSTING }.map { it.name }

    /** [phone] plays the Camp's music throughout the last [ms]. */
    private fun Sim.plays(phone: Sim.Phone, ms: Long = 5_000): Boolean = phone.span(now - ms, now - TICK_MS).all { it.hash != null }

    @Test
    fun `a host gone without a word, every member listening, the first takes over at 60 s, the other follows it, as today (T-A11-19)`() = runTest(timeout = 120.seconds) {
        val (sim, gone) = hostGone()
        sim.run(Camp.HAND_OVER_MS + 20_000)
        assertEquals(listOf("kit"), sim.hosts())
        assertTrue("${sim["kit"].quietAtTakeOver()} ms", sim["kit"].quietAtTakeOver() in Camp.HAND_OVER_MS..Camp.HAND_OVER_MS + 3_000)
        assertEquals(CampPhase.LISTENING, sim.view("auk").phase)
        assertEquals("kit", sim.view("auk").hostName)
        assertTrue("kit plays on", sim.plays(sim["kit"]))
        assertTrue("before ${gone + Camp.HAND_OVER_MS}", sim["kit"].hostedAt()!! < gone + Camp.HAND_OVER_MS + 3_000)
    }

    @Test
    fun `a stepped-out first member and a listening second, the second takes over at 60 s, the first, second on its new list, never hosts, as an older KJB reading it would not (T-A11-19, Q14) (target)`() = runTest(timeout = 120.seconds) {
        val (sim, _) = hostGone { sim ->
            sim["kit"].userPause()
            sim.run(3_000)
            assertEquals(CampPhase.STEPPED_OUT, sim.view("kit").phase)
            assertEquals("the listener first", listOf("s-auk", "s-kit"), sim.order("auk"))
            assertEquals(listOf("s-auk", "s-kit"), sim.order("kit"))
        }
        sim.run(Camp.HAND_OVER_MS + 20_000)
        assertEquals(listOf("auk"), sim.hosts())
        assertTrue("${sim["auk"].quietAtTakeOver()} ms", sim["auk"].quietAtTakeOver() in Camp.HAND_OVER_MS..Camp.HAND_OVER_MS + 3_000)
        assertEquals(CampPhase.STEPPED_OUT, sim.view("kit").phase)
        assertEquals("auk", sim.view("kit").hostName)
        assertTrue("auk plays on", sim.plays(sim["auk"]))
        sim.run(Camp.DEFER_MS + 10_000)
        assertEquals(listOf("auk"), sim.hosts())
        assertNull("kit never hosted", sim["kit"].hostedAt())
    }

    @Test
    fun `a first member gone quiet, then the host gone too, the listening second takes over and plays on past GONE_MS, where today the Camp ends (T-A11-19, Q14) (target)`() = runTest(timeout = 120.seconds) {
        val sim = camp(listOf(ferryTune, tinTune), startMs = 0)
        sim["kit"].down = true
        sim.run(95_000)
        assertEquals("kit away and lost, at the back", listOf(CampMember("auk", CampMemberState.LISTENING, "s-auk", meets = true), CampMember("kit", CampMemberState.STEPPED_OUT, "s-kit", lost = true, meets = true)), sim.view("auk").state!!.members.map { it.copy(getting = false) })
        sim["wren"].down = true
        val gone = sim.now
        sim.run(Camp.HAND_OVER_MS + 20_000)
        assertEquals(listOf("auk"), sim.hosts())
        assertTrue("kit still lost on the heir", sim.view("auk").state!!.members.single { it.self == "s-kit" }.lost)
        assertTrue("${sim["auk"].quietAtTakeOver()} ms", sim["auk"].quietAtTakeOver() in Camp.HAND_OVER_MS..Camp.HAND_OVER_MS + 3_000)
        sim.run(gone + Camp.GONE_MS + 5_000 - sim.now)
        assertEquals(CampPhase.HOSTING, sim.view("auk").phase)
        assertTrue("auk plays on past GONE_MS", sim.plays(sim["auk"]))
    }

    @Test
    fun `every member stepped out, then the host gone, the first takes over at 60 s, as today (T-A11-19)`() = runTest(timeout = 120.seconds) {
        val (sim, _) = hostGone { sim ->
            sim["kit"].userPause()
            sim["auk"].userPause()
            sim.run(3_000)
            assertEquals("no listener: join order", listOf("s-kit", "s-auk"), sim.order("kit"))
            assertTrue(sim.view("kit").state!!.members.all { it.state == CampMemberState.STEPPED_OUT })
        }
        sim.run(Camp.HAND_OVER_MS + 20_000)
        assertEquals(listOf("kit"), sim.hosts())
        assertTrue("${sim["kit"].quietAtTakeOver()} ms", sim["kit"].quietAtTakeOver() in Camp.HAND_OVER_MS..Camp.HAND_OVER_MS + 3_000)
        assertEquals("kit", sim.view("auk").hostName)
    }

    @Test
    fun `a stepped-out first member that missed its host's reorder waits, hears the listener's take-over and follows it, one host (T-A11-19, Q14) (target)`() = runTest(timeout = 120.seconds) {
        val (sim, _) = hostGone { sim ->
            sim["wren"].failStates["kit"] = 1_000
            sim["kit"].userPause()
            sim.run(3_000)
            assertEquals("auk has the new order", listOf("s-auk", "s-kit"), sim.order("auk"))
            assertEquals("kit holds the old one, auk listening", listOf(CampMemberState.LISTENING, CampMemberState.LISTENING), sim.view("kit").state!!.members.map { it.state })
            assertEquals(listOf("s-kit", "s-auk"), sim.order("kit"))
        }
        sim.run(Camp.HAND_OVER_MS + 20_000)
        assertEquals(listOf("auk"), sim.hosts())
        assertEquals("auk", sim.view("kit").hostName)
        assertEquals(CampPhase.STEPPED_OUT, sim.view("kit").phase)
        sim.run(Camp.DEFER_MS + 10_000)
        assertEquals("exactly one host, the listener", listOf("auk"), sim.hosts())
        assertNull(sim["kit"].hostedAt())
    }

    @Test
    fun `both members missed the host's reorder, the stepped-out first one takes over at 90 s, before GONE_MS, one host (T-A11-19, Q14)`() = runTest(timeout = 120.seconds) {
        val (sim, gone) = hostGone { sim ->
            sim["wren"].failStates["kit"] = 1_000
            sim["wren"].failStates["auk"] = 1_000
            sim["kit"].userPause()
            sim.run(3_000)
            assertEquals(listOf("s-kit", "s-auk"), sim.order("auk"))
            assertEquals(listOf("s-kit", "s-auk"), sim.order("kit"))
        }
        sim.run(Camp.HAND_OVER_MS + 10_000)
        assertEquals("kit waits, auk is not first", emptyList<String>(), sim.hosts())
        sim.run(gone + Camp.HAND_OVER_MS + Camp.DEFER_MS + 10_000 - sim.now)
        assertEquals(listOf("kit"), sim.hosts())
        assertTrue("${sim["kit"].quietAtTakeOver()} ms", sim["kit"].quietAtTakeOver() in Camp.HAND_OVER_MS + Camp.DEFER_MS..Camp.HAND_OVER_MS + Camp.DEFER_MS + 3_000)
        assertEquals("kit", sim.view("auk").hostName)
        assertEquals(CampPhase.LISTENING, sim.view("auk").phase)
        assertTrue(sim["kit"].hostedAt()!! < gone + Camp.GONE_MS)
    }

    @Test
    fun `the listener took over at 60 s but none of its states reached the stepped-out first member by 90 s, both host, Q14's stated two-host cost, and it folds back once they do (T-A11-19)`() = runTest(timeout = 120.seconds) {
        val (sim, gone) = hostGone { sim ->
            sim["wren"].failStates["kit"] = 1_000
            sim["auk"].failStates["kit"] = 1_000
            sim["kit"].userPause()
            sim.run(3_000)
            assertEquals(listOf("s-auk", "s-kit"), sim.order("auk"))
            assertEquals(listOf("s-kit", "s-auk"), sim.order("kit"))
        }
        sim.run(Camp.HAND_OVER_MS + Camp.DEFER_MS + 10_000)
        assertNotNull(sim["auk"].hostedAt())
        assertTrue("${sim["kit"].quietAtTakeOver()} ms", sim["kit"].quietAtTakeOver() in Camp.HAND_OVER_MS + Camp.DEFER_MS..Camp.HAND_OVER_MS + Camp.DEFER_MS + 3_000)
        assertTrue("nothing reached kit since its host went", sim["kit"].sentHere.none { (it.arrivedAt ?: 0) > gone })
        assertEquals("two hosts, pinned as the stated cost", listOf("kit", "auk"), sim.hosts())
        // Kit started from an older state than Auk: Auk's members never follow Kit, and Kit folds back on Auk's first state.
        assertTrue("kit hosts below auk: ${sim.view("kit").state!!.seq} < ${sim.view("auk").state!!.seq}", sim.view("kit").state!!.seq < sim.view("auk").state!!.seq)
        sim["auk"].failStates.clear()
        sim.run(Camp.HEARTBEAT_MS + 5_000)
        assertEquals(listOf("auk"), sim.hosts())
        assertEquals("auk", sim.view("kit").hostName)
        // Its take-over cleared its own Pause (takeOver), so it comes back listening.
        assertEquals(CampPhase.LISTENING, sim.view("kit").phase)
    }

    @Test
    fun `the listener missed the host's reorder and the stepped-out member got it, the stepped-out one takes over at 90 s, one host (T-A11-19, Q14)`() = runTest(timeout = 120.seconds) {
        // Grok round 1, P1: neither phone is first on the list it holds.
        val (sim, gone) = hostGone { sim ->
            sim["wren"].failStates["auk"] = 1_000
            sim["kit"].userPause()
            sim.run(3_000)
            assertEquals(listOf("s-auk", "s-kit"), sim.order("kit"))
            assertEquals(listOf("s-kit", "s-auk"), sim.order("auk"))
        }
        sim.run(Camp.HAND_OVER_MS + 10_000)
        assertEquals("kit waits, auk is not first", emptyList<String>(), sim.hosts())
        sim.run(gone + Camp.HAND_OVER_MS + Camp.DEFER_MS + 10_000 - sim.now)
        assertEquals(listOf("kit"), sim.hosts())
        assertTrue("${sim["kit"].quietAtTakeOver()} ms", sim["kit"].quietAtTakeOver() in Camp.HAND_OVER_MS + Camp.DEFER_MS..Camp.HAND_OVER_MS + Camp.DEFER_MS + 3_000)
        assertEquals("kit", sim.view("auk").hostName)
        assertEquals(CampPhase.LISTENING, sim.view("auk").phase)
    }

    @Test
    fun `the listener took over at 60 s but none of its states reached the stepped-out member behind it by 90 s, both host, the cost, and it folds back once they do (T-A11-19, Q14)`() = runTest(timeout = 120.seconds) {
        val (sim, _) = hostGone { sim ->
            sim["auk"].failStates["kit"] = 1_000
            sim["kit"].userPause()
            sim.run(3_000)
            assertEquals(listOf("s-auk", "s-kit"), sim.order("kit"))
            assertEquals(listOf("s-auk", "s-kit"), sim.order("auk"))
        }
        sim.run(Camp.HAND_OVER_MS + Camp.DEFER_MS + 10_000)
        assertEquals("two hosts, the stated cost", listOf("kit", "auk"), sim.hosts())
        assertTrue("${sim["auk"].quietAtTakeOver()} ms", sim["auk"].quietAtTakeOver() in Camp.HAND_OVER_MS..Camp.HAND_OVER_MS + 3_000)
        assertTrue("${sim["kit"].quietAtTakeOver()} ms", sim["kit"].quietAtTakeOver() in Camp.HAND_OVER_MS + Camp.DEFER_MS..Camp.HAND_OVER_MS + Camp.DEFER_MS + 3_000)
        assertTrue("kit hosts below auk: ${sim.view("kit").state!!.seq} < ${sim.view("auk").state!!.seq}", sim.view("kit").state!!.seq < sim.view("auk").state!!.seq)
        sim["auk"].failStates.clear()
        sim.run(Camp.HEARTBEAT_MS + 5_000)
        assertEquals(listOf("auk"), sim.hosts())
        assertEquals("auk", sim.view("kit").hostName)
        // Its take-over cleared its own Pause (takeOver), so it comes back listening.
        assertEquals(CampPhase.LISTENING, sim.view("kit").phase)
    }

    @Test
    fun `under an older KJB host that never reorders, a stepped-out first member takes over at 90 s, not 60 s (T-A11-19, Q14)`() = runTest(timeout = 120.seconds) {
        val (sim, _) = hostGone { sim ->
            sim["wren"].joinOrder = listOf("s-kit", "s-auk")
            sim["kit"].userPause()
            sim.run(3_000)
            assertEquals(listOf(CampMember("kit", CampMemberState.STEPPED_OUT, "s-kit", meets = true), CampMember("auk", CampMemberState.LISTENING, "s-auk", meets = true)), sim.view("auk").state!!.members.map { it.copy(getting = false) })
        }
        sim.run(Camp.HAND_OVER_MS + 10_000)
        assertEquals(emptyList<String>(), sim.hosts())
        sim.run(Camp.DEFER_MS + 10_000)
        assertEquals(listOf("kit"), sim.hosts())
        assertTrue("${sim["kit"].quietAtTakeOver()} ms", sim["kit"].quietAtTakeOver() in Camp.HAND_OVER_MS + Camp.DEFER_MS..Camp.HAND_OVER_MS + Camp.DEFER_MS + 3_000)
        assertEquals("kit", sim.view("auk").hostName)
    }

    // Friend requests in a Camp (F2) on real phones, design 7's CampSimTest cases: each phone's Huddle on one server, its Camp
    // over the app's own link ([campLink]), every message through the server by each phone's own syncs.

    private val server = FakeServer()
    private val random = SecureRandom()
    private val histories = ArrayList<JdbcHuddleLog>()

    /** The server's accepts when the Camp started ([camped]): those of Kit's friends' links. */
    private var acceptsBefore = 0

    @After
    fun close() = histories.forEach(JdbcHuddleLog::close)

    /**
     * A phone as the app makes it (HuddleGraph): Huddle on [storage] and the server, its Camp over [campLink] plugged in,
     * all of it running in [life], which a kill cancels; a phone started again finds [storage] as it was.
     */
    private inner class Pal(scope: TestScope, val storage: MemoryHuddle) {
        val life = CoroutineScope(scope.backgroundScope.coroutineContext + Job(scope.backgroundScope.coroutineContext.job))
        val huddle = Huddle(storage, server, HOST, listOf(HOST), { SERVER + scope.currentTime }, random, life, JdbcHuddleLog().also(histories::add), photos = tempPhotos(), opens = { it.picture != null })
        val camp = Camp(campLink(huddle), files, life, ticks = { scope.currentTime * 1_000_000 }, bootMs = { scope.currentTime }).also(huddle::plug)
        val said = mutableListOf<CampSaid>()

        /** Every view its Camp showed, in order. */
        val views = mutableListOf<CampView>()

        init {
            life.launch { camp.said.collect { said += it } }
            life.launch { camp.view.collect { views += it } }
        }

        val self: String get() = storage.now.self!!
        val view: CampView get() = camp.view.value

        fun friend(of: Pal): Friend? = storage.now.friends.firstOrNull { it.self == of.self }

        /** What this phone's row of [of] offers ([campMeet]). */
        fun row(of: Pal): MeetState? = campMeet(view, storage.now, view.state!!.members.single { it.self == of.self })

        /** What this phone posted as [data] into a friend's [box], opened as their phone opens it: a Camp signal, else null. */
        fun signalIn(box: String, data: String): Message.CampSignal? {
            val friend = storage.now.friends.firstOrNull { it.outBox == box } ?: return null
            val sealed = HuddleCrypto.decode(data) ?: return null
            return HuddleCrypto.decode(friend.outKey)?.let { HuddleCrypto.open(it, sealed, box.encodeToByteArray()) }?.let(Messages::decode) as? Message.CampSignal
        }
    }

    /**
     * Kit hosts Wren and Auk, and Rook too with [rook] (a friend of all three), its player on a song: Kit's friends by its
     * links, not each other's, all on this KJB but as [levels] says Kit's phone knows one (by name). Wren's self is the
     * higher one (R-CROSS). Each joined, listening.
     */
    private suspend fun TestScope.camped(rook: Boolean = false, levels: Map<String, Int> = emptyMap()): List<Pal> {
        server.clock = { SERVER + currentTime }
        server.ticks = { currentTime * 1_000_000 }
        val pals = listOfNotNull("Wren", "Auk", "Kit", "Rook".takeIf { rook }).map { Pal(this, MemoryHuddle(HuddleState(name = it, self = it.padEnd(22, '0')))) }
        val kit = pals[2]
        val members = pals - kit

        suspend fun friends(inviter: Pal, joiner: Pal) {
            val link = (inviter.huddle.invite(null) as Invited.Link).text
            assertTrue(joiner.huddle.accept(joiner.huddle.parse(link)!!) is Accepted.Joined)
            assertTrue(inviter.huddle.sync())
        }
        members.forEach { friends(kit, it) }
        if (rook) pals.take(2).forEach { friends(pals[3], it) }
        kit.storage.change { state -> state.copy(friends = state.friends.map { friend -> levels[friend.name]?.let { friend.copy(level = it) } ?: friend }) }
        kit.camp.attach(object : CampPlayer {
            override suspend fun playing(): CampNow = CampNow(lantern, "h-lantern", 60_000, true, emptyList(), readMs = currentTime, queue = listOf(lantern to lanternTune.ref))
            override suspend fun copy(song: CardSong, hash: String): CampCopy? = null
            override suspend fun campSong(song: SongRef): CampSong? = null
            override fun control(action: CampAction, positionMs: Long?) = Unit
            override fun playNext(songs: List<SongRef>, play: Boolean) = Unit
            override fun endWith(songs: List<SongRef>, theirs: Set<String>) = Unit
            override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) = Unit
            override fun waitingMove(): Pair<Long, Long?>? = null
            override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) = Unit
            override fun pick(hash: String, nth: Int) = Unit
            override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = emptyList()
        })
        assertTrue(kit.camp.start(kit.storage.now.friends.map { it.id }, CampSettings()))
        runCurrent()
        members.forEach { member ->
            assertTrue(member.huddle.sync())
            assertTrue(member.camp.join(kit.view.campId!!))
        }
        wait(5_000)
        members.forEach { assertEquals(CampPhase.LISTENING, it.view.phase) }
        acceptsBefore = server.invites.values.count { it.second != null } + server.used.size
        return pals
    }

    /** [ms] of virtual time run, and what is due now. */
    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** [pal] back in Kit's Camp: invited again, the invite read at a sync, joined. */
    private suspend fun TestScope.rejoined(pal: Pal, kit: Pal) {
        assertTrue(kit.camp.invite(kit.friend(pal)!!.id))
        runCurrent()
        pal.huddle.sync()
        assertTrue(pal.camp.join(kit.view.campId!!))
        wait(5_000)
        assertEquals(CampPhase.LISTENING, pal.view.phase)
    }

    /** [pal] killed where it is and started again on what it kept, back in Kit's Camp. */
    private suspend fun TestScope.restarted(pal: Pal, kit: Pal): Pal {
        pal.life.cancel()
        return Pal(this, pal.storage).also { rejoined(it, kit) }
    }

    /** Accepts the server took since the Camp started, requests' and links' alike. */
    private fun accepts(): Int = server.invites.values.count { it.second != null } + server.used.size - acceptsBefore

    /**
     * Wren and Auk at the end of a case: one accept at most since the Camp started, and friends by one mailbox pair (each
     * one's out box the other's in box, never mirrored pairs) with a card each way arriving, or friends on neither phone.
     */
    private suspend fun TestScope.assertOnePair(wren: Pal, auk: Pal, friends: Boolean) {
        assertTrue("never two accepts: ${accepts()}", accepts() <= 1)
        val onWren = wren.storage.now.friends.filter { it.self == auk.self }
        val onAuk = auk.storage.now.friends.filter { it.self == wren.self }
        if (!friends) {
            assertEquals(emptyList<Friend>(), onWren + onAuk)
            return
        }
        assertEquals(1, onWren.size)
        assertEquals(1, onAuk.size)
        assertEquals(onWren.single().outBox, onAuk.single().inBox)
        assertEquals(onWren.single().inBox, onAuk.single().outBox)
        val card = Card(CardKind.SONG, listOf(bell))
        assertNotNull(wren.huddle.send(onWren.single().id, card))
        assertNotNull(auk.huddle.send(onAuk.single().id, card))
        wait(Huddle.UNDO_MS + 1_000)
        wren.huddle.sync()
        auk.huddle.sync()
        assertTrue(wren.huddle.received(0, 10)!!.any { it.friend == onWren.single().id && it.card == card })
        assertTrue(auk.huddle.received(0, 10)!!.any { it.friend == onAuk.single().id && it.card == card })
    }

    @Test
    fun `a Camp's list names people as they named themselves, the host's own page as the host does`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        wren.camp.leave()
        wait(5_000)
        assertTrue(kit.huddle.rename(kit.friend(wren)!!.id, "Captain"))
        rejoined(wren, kit)
        assertEquals("on the host's own page", listOf("Kit", "Auk", "Captain"), campFaces(kit.view, kit.storage.now).map { it.name })
        assertEquals("on Auk's phone", listOf("Kit", "Auk", "Wren"), campFaces(auk.view, auk.storage.now).map { it.name })
    }

    @Test
    fun `a new name a member gives while in a Camp reaches the others' lists`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        assertTrue(wren.huddle.setName("Robin"))
        wait(5_000)
        assertTrue(kit.huddle.sync())
        wait(5_000)
        assertEquals("Robin", kit.friend(wren)!!.name)
        assertEquals("on Auk's phone", "Robin", auk.view.state!!.members.single { it.self == wren.self }.name)
    }

    @Test
    fun `F2 sim 1, both ask at once inside FAST_MS, the higher takes its own back and shows the other's, one accept, then one mailbox pair`() = runTest(timeout = 60.seconds) {
        val (wren, auk) = camped()
        val statuses = server.requests.count { it == "inviteStatus" }
        assertTrue(wren.camp.addFriend(auk.self))
        assertTrue(auk.camp.addFriend(wren.self))
        wait(1_000)
        assertEquals("Wren, the higher, took theirs back", MeetState.ACCEPT, wren.row(auk))
        assertEquals("Auk holds Wren's", MeetState.REQUESTED, auk.row(wren))
        listOf(wren to auk, auk to wren).filter { (from, to) -> from.row(to) == MeetState.ACCEPT }.forEach { (from, to) -> from.camp.acceptRequest(to.self) }
        runCurrent()
        assertEquals("no joins() meanwhile", statuses, server.requests.count { it == "inviteStatus" })
        assertEquals(listOf(CampSaid.Friends("Auk")), wren.said.filterIsInstance<CampSaid.Friends>())
        assertTrue(auk.views.none { v -> v.meets.any { !it.held } })
        wait(2 * Huddle.FAST_MS)
        assertTrue("Wren's request dropped on Auk", auk.view.meets.isEmpty())
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim 2, both acks lost and both passed-on requests late, both requests end, each shown late ends with This request ended, no accept`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        server.holdBack = { box, data -> kit.signalIn(box, data)?.type.let { it == CampSignalType.MEET || it == CampSignalType.HEARD } }
        assertTrue(wren.camp.addFriend(auk.self))
        assertTrue(auk.camp.addFriend(wren.self))
        wait(Camp.ASK_HEARD_MS * Camp.ASK_TRIES + 5_000)
        assertTrue("both requests ended", (wren.storage.now.invites + auk.storage.now.invites).none { it.forSelf != null })
        server.holdBack = { _, _ -> false }
        server.heldBack.filter { (box, data) -> kit.signalIn(box, data)?.type == CampSignalType.MEET }.forEach { (box, data) -> server.replay(box, data) }
        wait(1_000)
        assertEquals(MeetState.ACCEPT, wren.row(auk))
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        wren.camp.acceptRequest(auk.self)
        auk.camp.acceptRequest(wren.self)
        runCurrent()
        assertEquals(CampSaid.RequestEnded, wren.said.last())
        assertEquals(CampSaid.RequestEnded, auk.said.last())
        assertEquals(0, accepts())
        assertOnePair(wren, auk, friends = false)
    }

    @Test
    fun `F2 sim 3, Auk's accept of Wren's request lands after Wren's last status read, so Wren's take-back answers accepted and adds Auk, never accepting Auk's`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        // Auk's request reaches Wren late and its ack never reaches Auk: Auk gives up on it and shows Wren's.
        server.holdBack = { box, data -> kit.signalIn(box, data)?.let { it.type == CampSignalType.MEET && it.who == auk.self || it.type == CampSignalType.HEARD && it.who == wren.self } == true }
        assertTrue(wren.camp.addFriend(auk.self))
        assertTrue(auk.camp.addFriend(wren.self))
        wait(Camp.ASK_HEARD_MS * Camp.ASK_TRIES + 5_000)
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        assertEquals(MeetState.REQUESTED, wren.row(auk))
        server.holdBack = { _, _ -> false }
        val from = server.requests.size
        auk.camp.acceptRequest(wren.self)
        runCurrent()
        assertEquals(CampSaid.Friends("Wren"), auk.said.last())
        // Auk's request reaches Wren now: Wren, the higher, takes its own back.
        server.heldBack.filter { (box, data) -> kit.signalIn(box, data)?.type == CampSignalType.MEET }.forEach { (box, data) -> server.replay(box, data) }
        wait(1_000)
        assertEquals("no status read between the accept and the take-back", listOf("acceptInvite", "cancelInvite"), server.requests.drop(from).filter { it == "acceptInvite" || it == "cancelInvite" || it == "inviteStatus" })
        assertNotNull("added at its take-back", wren.friend(auk))
        assertTrue("Auk's never shown on Wren", wren.views.none { v -> v.meets.any { !it.held } })
        assertTrue(wren.view.meets.isEmpty())
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim 4, the higher's take-back gets no answer twice, then cancelled, and the other's request shows only after the third`() = runTest(timeout = 60.seconds) {
        val (wren, auk) = camped()
        server.silent = setOf("cancelInvite")
        val cancels = { server.requests.count { it == "cancelInvite" } }
        var shownAt: Int? = null
        backgroundScope.launch { wren.camp.view.first { v -> v.meets.any { it.self == auk.self && !it.held } }.also { shownAt = cancels() } }
        assertTrue(wren.camp.addFriend(auk.self))
        assertTrue(auk.camp.addFriend(wren.self))
        repeat(120) { if (cancels() < 2) wait(1_000) }
        assertEquals(2, cancels())
        assertEquals(MeetState.REQUESTED, wren.row(auk))
        assertTrue(wren.view.meets.single().held)
        server.silent = emptySet()
        repeat(120) { if (cancels() < 3) wait(1_000) }
        wait(Camp.HEARTBEAT_MS)
        assertEquals(3, shownAt)
        assertEquals(MeetState.ACCEPT, wren.row(auk))
        wren.camp.acceptRequest(auk.self)
        wait(2 * Huddle.FAST_MS)
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim 5a, killed after its request is stored and before it asks the host, the phone ends it as it starts again, nothing left on either`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        server.sendDelays = mapOf(wren.friend(kit)!!.outBox to 60_000L)
        wren.life.launch { wren.camp.addFriend(auk.self) }
        wait(1_000)
        val slot = wren.storage.now.invites.single { it.forSelf == auk.self }
        server.sendDelays = emptyMap()
        val again = restarted(wren, kit)
        assertTrue(again.storage.now.invites.isEmpty())
        assertTrue("taken back on the server", server.invites.values.none { it.first == slot.owner })
        assertTrue(auk.view.meets.isEmpty())
        assertEquals(MeetState.ADD, again.row(auk))
        assertEquals(MeetState.ADD, auk.row(again))
        assertOnePair(again, auk, friends = false)
    }

    @Test
    fun `F2 sim 5b, killed while its take-back waits for the server, the phone ends the request once started again, no Requested left`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        server.inviteDelay = 60_000
        assertTrue(wren.camp.leave())
        wait(1_000)
        val slot = wren.storage.now.invites.single { it.forSelf == auk.self }
        assertTrue(slot.ended)
        server.inviteDelay = 0
        val again = restarted(wren, kit)
        assertTrue(again.storage.now.invites.isEmpty())
        assertTrue(server.invites.values.none { it.first == slot.owner })
        assertTrue(auk.view.meets.isEmpty())
        assertEquals(MeetState.ADD, again.row(auk))
        assertEquals(MeetState.ADD, auk.row(again))
        assertOnePair(again, auk, friends = false)
    }

    @Test
    fun `F2 sim 5c, killed during its accept, the join is kept, the row reads Requested after the start, and the next sync lands it`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        server.acceptDelay = 60_000
        auk.life.launch { auk.camp.acceptRequest(wren.self) }
        wait(1_000)
        assertTrue(auk.storage.now.joins.single().let { it.code != null && it.self == wren.self })
        server.acceptDelay = 0
        // Sent again at the syncs after the start, it hears nothing back for a while.
        server.silent = setOf("acceptInvite")
        val again = restarted(auk, kit)
        assertEquals(MeetState.REQUESTED, again.row(wren))
        server.silent = emptySet()
        wait(Huddle.FAST_MS)
        assertTrue(again.storage.now.joins.isEmpty())
        wait(Huddle.FAST_MS)
        assertOnePair(wren, again, friends = true)
    }

    @Test
    fun `F2 sim 6, the Camp ends with both requests passed on, both dropped, both taken back, no accept`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        assertTrue(wren.camp.addFriend(auk.self))
        assertTrue(auk.camp.addFriend(wren.self))
        wait(1_000)
        assertTrue(wren.view.meets.isNotEmpty())
        assertTrue(auk.view.meets.isNotEmpty())
        kit.camp.end()
        wait(5_000)
        listOf(wren, auk).forEach { pal ->
            assertEquals(CampPhase.ENDED, pal.view.phase)
            assertTrue(pal.view.meets.isEmpty())
            assertTrue(pal.storage.now.invites.isEmpty())
        }
        assertTrue(server.invites.isEmpty())
        assertEquals(0, accepts())
        assertOnePair(wren, auk, friends = false)
    }

    @Test
    fun `F2 sim 7, the sender leaves and comes back to the same Camp, its request taken back and gone on both, and a new one is shown`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        val campId = kit.view.campId
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        val first = auk.view.meets.single().code
        assertTrue(wren.camp.leave())
        wait(5_000)
        assertTrue(wren.storage.now.invites.isEmpty())
        assertTrue(auk.view.meets.isEmpty())
        assertEquals(CampSaid.RequestLeft("Wren"), auk.said.last())
        rejoined(wren, kit)
        assertEquals(campId, wren.view.campId)
        assertEquals(MeetState.ADD, wren.row(auk))
        assertEquals(MeetState.ADD, auk.row(wren))
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        assertTrue(auk.view.meets.single().code != first)
        auk.camp.acceptRequest(wren.self)
        wait(Huddle.FAST_MS)
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim 8a, the Camp handed to a third member keeps the request, and it still makes the friends`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit, rook) = camped(rook = true)
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        assertTrue(kit.camp.leave(handTo = kit.friend(rook)!!.id))
        wait(10_000)
        assertEquals(CampPhase.HOSTING, rook.view.phase)
        listOf(wren, auk).forEach { assertEquals(rook.self, it.storage.now.friends.single { friend -> friend.id == it.view.hostId }.self) }
        assertEquals(MeetState.REQUESTED, wren.row(auk))
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        auk.camp.acceptRequest(wren.self)
        wait(Huddle.FAST_MS)
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim 8b, the Camp handed to the sender ends its request at its own edge, and the request shown ends`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        assertTrue(kit.camp.leave(handTo = kit.friend(wren)!!.id))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, wren.view.phase)
        assertTrue(wren.storage.now.invites.isEmpty())
        assertTrue(server.invites.isEmpty())
        auk.view.meets.forEach { auk.camp.acceptRequest(it.self) }
        assertOnePair(wren, auk, friends = false)
    }

    @Test
    fun `F2 sim 8c, the Camp handed to the one asked drops the request on it`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        assertTrue(kit.camp.leave(handTo = kit.friend(auk)!!.id))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, auk.view.phase)
        assertTrue(auk.view.meets.isEmpty())
        assertTrue(wren.camp.leave())
        wait(2_000)
        assertTrue(wren.storage.now.invites.isEmpty())
        assertOnePair(wren, auk, friends = false)
    }

    @Test
    fun `F2 sim 9, Wren takes Auk's own link while asking Auk, so its request is taken back first and Auk's Accept of it ends`() = runTest(timeout = 60.seconds) {
        val (wren, auk) = camped()
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        val link = (auk.huddle.invite(null) as Invited.Link).text
        assertTrue(wren.huddle.accept(wren.huddle.parse(link)!!) is Accepted.Joined)
        assertTrue("taken back first", wren.storage.now.invites.isEmpty())
        auk.camp.acceptRequest(wren.self)
        runCurrent()
        assertEquals(CampSaid.RequestEnded, auk.said.last())
        wait(Huddle.FAST_MS)
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim 10, the accept's answer lost and then the Camp ends, the take-back adds Auk on Wren and the next sync adds Wren on Auk`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        assertTrue(wren.camp.addFriend(auk.self))
        wait(1_000)
        server.lostAccepts = 1
        auk.camp.acceptRequest(wren.self)
        runCurrent()
        assertEquals(CampSaid.NoAnswer, auk.said.last())
        assertEquals(MeetState.ACCEPT, auk.row(wren))
        kit.camp.end()
        wait(5_000)
        assertEquals(CampPhase.ENDED, auk.view.phase)
        assertNotNull(wren.friend(auk))
        assertNull(auk.friend(wren))
        auk.huddle.sync()
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim 11, the higher stopped the lower, then both ask, and neither is left on a Requested that never ends`() = runTest(timeout = 60.seconds) {
        val (wren, auk) = camped()
        assertTrue(wren.camp.stopRequests(auk.self, on = true))
        assertTrue(auk.camp.addFriend(wren.self))
        wait(500)
        assertTrue(wren.camp.addFriend(auk.self))
        wait(Camp.ASK_HEARD_MS * Camp.ASK_TRIES + 5_000)
        assertFalse(auk.self in wren.storage.now.stopped)
        val rows = listOf(wren.row(auk), auk.row(wren))
        assertTrue("one of them can accept: $rows", MeetState.ACCEPT in rows)
        listOf(wren to auk, auk to wren).filter { (from, to) -> from.row(to) == MeetState.ACCEPT }.forEach { (from, to) -> from.camp.acceptRequest(to.self) }
        wait(2 * Huddle.FAST_MS)
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim, a sync that makes them friends while the lower holds the other's request, as its own take-back waits, drops it unseen (Grok P2)`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        // Auk's request is never acked: Auk, the lower, gives up on it after ASK_TRIES, holding Wren's.
        server.holdBack = { box, data -> kit.signalIn(box, data)?.let { it.type == CampSignalType.HEARD && it.who == wren.self } == true }
        assertTrue(wren.camp.addFriend(auk.self))
        assertTrue(auk.camp.addFriend(wren.self))
        val asked = currentTime
        wait(1_000)
        assertTrue(auk.view.meets.single().held)
        // Just before Auk gives up, a sync of Auk's asks after its request and hangs there; Wren accepts it meanwhile.
        wait(asked + Camp.ASK_HEARD_MS * Camp.ASK_TRIES - 5_000 - currentTime)
        server.inviteDelay = 15_000
        auk.life.launch { auk.huddle.sync() }
        runCurrent()
        wren.camp.acceptRequest(auk.self)
        runCurrent()
        assertEquals(CampSaid.Friends("Auk"), wren.said.last())
        wait(20_000)
        assertNotNull(auk.friend(wren))
        assertTrue("Wren's request never shown on Auk", auk.views.none { v -> v.meets.any { it.self == wren.self && !it.held } })
        assertFalse(CampSaid.NoAnswer in auk.said)
        server.inviteDelay = 0
        assertOnePair(wren, auk, friends = true)
    }

    @Test
    fun `F2 sim, the app's link reads a request code that does not parse as Expired, and nothing goes to the server`() = runTest(timeout = 60.seconds) {
        val (wren, auk) = camped()
        auk.camp.putView(auk.view.copy(meets = listOf(CampMeet(wren.self, "Wren", "not a request"))))
        val from = server.requests.size
        auk.camp.acceptRequest(wren.self)
        runCurrent()
        assertEquals(CampSaid.RequestEnded, auk.said.last())
        assertTrue(auk.view.meets.isEmpty())
        assertTrue(server.requests.drop(from).none { it == "acceptInvite" })
    }

    @Test
    fun `F2 sim, a member Kit knows on 4_6 is offered no Add friend and never gets a request passed on`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped(levels = mapOf("Auk" to Messages.MEET_LEVEL - 1))
        assertNull(wren.row(auk))
        assertFalse(wren.camp.addFriend(auk.self))
        // One asked for all the same, as a phone that thought otherwise would.
        val code = (wren.huddle.requestFriend(auk.self, kit.view.campId!!) as Invited.Link).text
        assertEquals(PostAnswer.POSTED, wren.huddle.post(wren.friend(kit)!!.id) { id, at -> Message.CampSignal(id, at, kit.view.campId, CampSignalType.MEET_ASK, who = auk.self, code = code) })
        wait(5_000)
        assertTrue(auk.view.meets.isEmpty())
        assertTrue(wren.said.none { it is CampSaid.RequestSent })
    }

    @Test
    fun `F2 sim, under a host on 4_6 no row offers Add friend and none is made`() = runTest(timeout = 60.seconds) {
        val (wren, auk, kit) = camped()
        listOf(wren, auk).forEach { pal -> pal.storage.change { state -> state.copy(friends = state.friends.map { if (it.self == kit.self) it.copy(level = Messages.MEET_LEVEL - 1) else it }) } }
        assertNull(wren.row(auk))
        assertNull(auk.row(wren))
        assertFalse(wren.camp.addFriend(auk.self))
        assertTrue(wren.storage.now.invites.isEmpty())
    }

    @Test
    fun `the follower loop copy here reads the start, makes the turn, applies it and waits in CampDriver's own order`() {
        // Kept by hand beside CampDriver.run, which has no seams for this copy's timing hooks (design.md row A11, ruling L2).
        val calls = listOf(
            "turns.hostMove?.let { camp.startOf(it.number) }",
            "turns.turn(view, camp.serverNow(), ",
            "turns.applied(",
            "withTimeoutOrNull(moves.wakeMs) { merge(camp.view.filter { campWakes(view, it) }, stirred.drop(1)).first() }",
        )
        val driver = File("../shared/src/commonMain/kotlin/app/lyrify/player/CampPart.kt").readText().substringAfter("suspend fun run(stirred: StateFlow<Long>)").substringBefore("        } finally {")
        val copy = File("src/test/java/app/lyrify/huddle/CampSimTest.kt").readText().substringAfter("                            while (true) {").substringBefore("                        } finally {")
        for ((name, source) in listOf("CampDriver" to driver, "the copy" to copy)) {
            val at = calls.map { source.indexOf(it) }
            assertTrue("$name: $at", at.all { it >= 0 } && at == at.sorted())
        }
    }

    private companion object {
        /** The world's step: each player plays on by this, and what it sounds is written down. */
        const val TICK_MS: Long = 10

        /** A seek inside the song playing takes this long to play (a load takes each phone's own time). */
        const val SEEK_MS: Long = 60


        /** Phones' clocks are read from the server on their own lines; a song's change on two phones may be this far apart and count as one. */
        const val BOUNDARY_SKEW_MS: Long = 200

        /** In step: the drift loop leaves under 50 ms, and the clock's own error ((up - down) / 2 on each phone, 15 ms here) on top. */
        const val IN_STEP_MS: Long = 80

        /** How far off a start's landing may be while it is read at rest and closed by speed (sync441: 91 to 99 ms seen). */
        const val NEAR_STEP_MS: Long = 120

        /** A place moved over this between two sounds is a jump heard. */
        const val JUMP_MS: Long = 30

        /** The gap now at a song's change on a follower (a load of the queued next item and a step), and none (a target). */
        const val GAP_NOW_MS: Long = 250
        const val NO_GAP_MS: Long = 30

        /** A stale place now after a hold or a Play: the settle (1 s), the confirm step (0.5 s) and the dip. */
        const val STALE_NOW_MS: Long = 2_000

        /** A host's change on the slow network: its delivery (up to 1.5 s) and a load. */
        const val SLOW_NEXT_MS: Long = 2_000

        /** A tapped change with scheduled starts (ss1, option C): the old song fades out over the wait, 1 to 1.6 s, then T. */
        const val FADE_WAIT_MS: Long = 2_000

        /**
         * A Next whose state was lost on a member's live link: it comes on reconnect ([RECONNECT_MS] to twice that) and its way
         * down (up to 750 ms here), as one with no answer comes again within rt1's resends (0.5, 1, 2 s): that member joins
         * the new song this soon after the host.
         */
        const val RESEND_WINDOW_MS: Long = 2_500

        /** A join whose answering state got no answer, after the other member's (rt1): the state again half a second on, and a load. */
        const val LOST_JOIN_MS: Long = 1_500

        /** A live link dropped comes back after this much at least (HuddleSocket's first backoff, 0.5 to 1 s, and its hello). */
        const val RECONNECT_MS: Long = 700

        /** One UI task of an app switch on the main thread. */
        const val UI_TASK_MS: Long = 40

        /**
         * Each phone's time to load a song, and how long after it begins to play its audio starts (an AudioTrack starting;
         * council round 3, fx2 7b): phones unlike each other (council round 4, fx6 item 5).
         */
        val LOADS = mapOf("wren" to 180L, "kit" to 420L, "auk" to 260L, "rook" to 300L)
        val RESUMES = mapOf("wren" to 40L, "kit" to 110L, "auk" to 25L, "rook" to 60L)

        /**
         * How far the host's first start in its Camp may be before its members (lead ruling, fx7): its START lead is untimed
         * till then (120 ms, as only a member's put-on seeds one; this host's audio starts in 40), so it lets its hold go that
         * much early. Its second start, timed, is within [IN_STEP_MS] ([assertSecondStart]). Resume for everyone's precedent.
         */
        const val HOST_FIRST_START_MS: Long = IN_STEP_MS + 120

        /** The host's second start off each member's, its START lead timed by its first (decision 31): the clock's error, two ticks. */
        const val SECOND_START_MS: Long = 30

        /** How far a host back from its own Pause onto another song lands off the Camp today: its put-on lead is untimed. */
        const val UNTIMED_PUT_ON_MS: Long = 120

        /**
         * How far ahead of the live place a host let go late lands today (council round 6, lead ruling: the existing late
         * branch): its in-song seek lead untimed (120 ms against this sim's 60 ms seek), its start's lead a little over its
         * 40 ms audio start.
         */
        const val UNTIMED_IN_SONG_MS: Long = 120

        /** [LOADS] with the host the slowest to load (council round 5, Opus F1: the host was always the quickest). */
        val SLOW_HOST = mapOf("wren" to 420L, "kit" to 180L, "auk" to 260L)

        /** A host's tap to its first sound with scheduled starts on [LINES]: the coalescing, the slowest member's lead and the load. */
        const val TAP_TO_SOUND_MS: Long = 1_000

        val LINES = mapOf("wren" to Line(30, 30, jitterMs = 10), "kit" to Line(50, 70, jitterMs = 20), "auk" to Line(90, 60, jitterMs = 20))

        val OWN = QueueSource(SourceKind.SONGS, "songs", "")
        const val SERVER: Long = 1_764_000_000_000
        const val HOST = "kjb-huddle.up.railway.app"
    }
}

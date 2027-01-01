package app.lyrify.huddle

import app.lyrify.library.SongRef
import kotlin.coroutines.Continuation
import kotlin.coroutines.suspendCoroutine
import kotlin.test.assertNotNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext

// The machines, on phones joined by a fake Huddle: CampTest's and CampTraceTest's (design.md row A10).

/** The server's clock at the test's start: CampTest's SERVER. */
internal const val SERVER_START_MS: Long = 1_764_000_000_000

/** The iPhone graph's `resumeGapMs` (state table F-26, a draft). */
internal const val RESUME_GAP_MS: Long = 5_000

internal class Delivered(val from: String, val to: String, val wake: Boolean, val message: Message)

internal class FakeLink(private val me: () -> HuddleState, private val ticks: () -> Long, private val server: () -> Long, private val change: ((HuddleState) -> HuddleState) -> Unit, private val deliver: (String, Boolean, Message) -> Unit) : CampLink {
    var online = true
    var rttMs = 40L

    /** How long each read of the server's clock takes; [rttMs] is only what its sample says. */
    var clockMs = 0L

    /** How far the server's clock answers are off the server's clock the Camp runs on (another server's, one stepped). */
    var skewMs = 0L

    /** How far this phone's own clock (a message's post time) is off the server's. */
    var wallMs = 0L

    /** How long a post takes to go, and how much longer one to each friend (by id) takes (an answer that hangs). */
    var slowMs = 0L
    val slowTo = HashMap<String, Long>()

    /** The friends (by id) a post to throws. */
    val throwsTo = HashSet<String>()

    /** A 4.4.0 phone: its HERE names no seek lead (sync441). */
    var noSeekLead = false

    /** How long a post takes once made: written to the network, a cancel no longer takes it back (rt1). */
    var sentMs = 0L
    var ids = 0
    val holds = mutableListOf<Job>()

    /** What a hold let go waits for before it is done. */
    var lettingGo: Job? = null
    val clockReads: Int get() = reads
    private var reads = 0

    /** The next Camp states to each friend (by id) that get no answer: the send never reached the server (rt1). */
    val failStates = HashMap<String, Int>()

    /** Each Camp state that got no answer, to whom. */
    val failed = mutableListOf<Pair<String, Message.CampState>>()

    /** The next posts to each friend (by id) whose answer, once made, is null: the friend's key read no more (Huddle.post). */
    val nullAnswers = HashMap<String, Int>()

    /** The next Camp signals of each type that never reach the server: NO_ANSWER, nothing delivered. */
    val signalsLost = HashMap<CampSignalType, Int>()

    /** The next Camp signals to each friend (by id) that reach it with their answer lost: NO_ANSWER all the same. */
    val answersLost = HashMap<String, Int>()

    /** The next Camp states to each friend (by id) that reach it with their answer lost: NO_ANSWER all the same. */
    val stateAnswersLost = HashMap<String, Int>()

    /** The phone's process frozen ([Net.freeze]): what comes for it waits in [mailbox], which only a sync that answers reads. */
    val frozen = MutableStateFlow(false)
    val mailbox = mutableListOf<suspend () -> Unit>()

    /**
     * Each sync's answer in turn, then [online]'s; how long each takes; one fetch at a time, as Huddle's are ([fetching]). A
     * frozen process starts none; one out across a freeze is read once thawed, with what came before its answer only. Each
     * hands what it read on [handMs] later in turn, outside [fetching] as Huddle.fetch does, so a later sync can answer first.
     */
    val syncAnswers = ArrayDeque<Boolean>()
    var syncMs = 0L
    val handMs = ArrayDeque<Long>()
    val fetching = Mutex()

    /** The Camp's calls after a freeze, in order: "drop" for the old socket dropped, "sync" for each sync. */
    val thawCalls = mutableListOf<String>()

    override suspend fun sync(): Boolean {
        val (answered, read) = fetching.withLock {
            frozen.first { !it }
            thawCalls += "sync"
            delay(syncMs)
            val answered = syncAnswers.removeFirstOrNull() ?: online
            answered to if (answered) mailbox.toList().also { mailbox.clear() } else emptyList()
        }
        delay(handMs.removeFirstOrNull() ?: 0)
        frozen.first { !it }
        read.forEach { it() }
        return answered
    }

    override suspend fun post(friendId: String, wake: Boolean, make: (id: String, at: Long) -> Message): PostAnswer? {
        if (me().friends.none { it.id == friendId }) return null
        check(friendId !in throwsTo) { "a post to $friendId" }
        if (!online || frozen.value) return PostAnswer.NO_ANSWER
        // Its post time, on the phone's own clock (the server's here), as Huddle.post makes it, before it goes.
        val at = server() + wallMs
        val gone = (nullAnswers[friendId] ?: 0) > 0
        if (gone) nullAnswers[friendId] = nullAnswers.getValue(friendId) - 1
        delay(slowMs + (slowTo[friendId] ?: 0))
        // A frozen process is back to its post only once thawed.
        frozen.first { !it }
        val message = make("m${ids++}", at).let { if (noSeekLead && it is Message.CampSignal) it.copy(seekLeadMs = null) else it }
        withContext(NonCancellable) { delay(sentMs) }
        if (gone) return null
        if (message is Message.CampState && (failStates[friendId] ?: 0) > 0) {
            failStates[friendId] = failStates.getValue(friendId) - 1
            failed += friendId to message
            return PostAnswer.NO_ANSWER
        }
        if (message is Message.CampSignal && (signalsLost[message.type] ?: 0) > 0) {
            signalsLost[message.type] = signalsLost.getValue(message.type) - 1
            return PostAnswer.NO_ANSWER
        }
        deliver(friendId, wake, message)
        if (message is Message.CampState && (stateAnswersLost[friendId] ?: 0) > 0) {
            stateAnswersLost[friendId] = stateAnswersLost.getValue(friendId) - 1
            return PostAnswer.NO_ANSWER
        }
        if (message is Message.CampSignal && (answersLost[friendId] ?: 0) > 0) {
            answersLost[friendId] = answersLost.getValue(friendId) - 1
            return PostAnswer.NO_ANSWER
        }
        return PostAnswer.POSTED
    }

    override suspend fun serverClock(): ClockSample? {
        reads++
        if (!online || frozen.value) return null
        delay(clockMs)
        val sent = ticks()
        return ClockSample(sent, server() + skewMs + rttMs / 2.0, sent + rttMs * 1_000_000)
    }

    override fun hold(): Job = CoroutineScope(Dispatchers.Unconfined).launch {
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { lettingGo?.join() }
        }
    }.also { holds += it }

    /** How often the Camp read its huddle: once a tick, and on most of its paths. */
    var huddleReads = 0

    /** What comes about as the Camp next reads its huddle, once: an end's read of it comes before the end stamps its state. */
    var atHuddle: (suspend () -> Unit)? = null

    override suspend fun huddle(): HuddleState {
        atHuddle?.let {
            atHuddle = null
            it()
        }
        return me().also { huddleReads++ }
    }

    /**
     * Friend requests (F2), as Huddle answers them: each call in order ("request s-auk", "cancel s-auk", "end null",
     * "accept <code>", "stop s-kit true"); a request makes its slot ([PendingInvite.forSelf]) and a code naming this
     * phone ("iv-<self>.<n>"), no answer while [noCodes], none past [Camp.REQUESTS_MAX] open; a take-back answers the
     * next of [cancels] (Done when none left), and all but no answer let the slot go; an accept the next of [accepts] (no
     * answer when none left). Requests and take-backs wait for the server till [requesting] and [cancelling]. A code
     * parses to an invite from the self it names, or as [parsed] says.
     */
    val calls = mutableListOf<String>()
    var noCodes = false
    val cancels = ArrayDeque<Cancelled>()
    val accepts = ArrayDeque<Accepted>()
    val parsed = HashMap<String, Invite?>()
    var requesting = CompletableDeferred(Unit)
    var cancelling = CompletableDeferred(Unit)

    override suspend fun requestFriend(forSelf: String, campId: String): Invited? {
        calls += "request $forSelf"
        requesting.await()
        if (noCodes) return Invited.NoAnswer
        if (me().invites.count { it.forSelf != null } >= Camp.REQUESTS_MAX) return Invited.Full
        change { it.copy(invites = it.invites + PendingInvite("pk", "sk", "t-$forSelf", "o-$forSelf", 0, forSelf = forSelf, campId = campId)) }
        return Invited.Link("iv-${me().self}.${calls.size}")
    }

    override suspend fun cancelRequest(forSelf: String): Cancelled {
        calls += "cancel $forSelf"
        cancelling.await()
        val answer = cancels.removeFirstOrNull() ?: Cancelled.Done
        change { it.copy(invites = it.invites.map { invite -> if (invite.forSelf == forSelf) invite.copy(ended = true) else invite }.filterNot { invite -> invite.forSelf == forSelf && answer != Cancelled.NoAnswer }) }
        return answer
    }

    override suspend fun endRequests(keepCampId: String?) {
        calls += "end $keepCampId"
    }

    override fun parse(code: String): Invite? = if (code in parsed) parsed[code] else Invite(ByteArray(32), ByteArray(16), "", null, self = code.removePrefix("iv-").substringBefore('.'))

    override suspend fun accept(code: String): Accepted {
        calls += "accept $code"
        return accepts.removeFirstOrNull() ?: Accepted.NoAnswer
    }

    override suspend fun stopRequests(self: String, on: Boolean): Boolean {
        calls += "stop $self $on"
        change { it.copy(stopped = it.stopped - self + listOfNotNull(self.takeIf { on })) }
        return true
    }
}

/**
 * A host's player: [now] plays on with [clock] while playing, as a real one does; its place is read on [boot] (the
 * phone's clock since boot), then its songs take [hashMs] to read; it may be [buffering].
 */
internal class FakePlayer(private val clock: () -> Long, private val boot: () -> Long = clock) : CampPlayer {
    private var setAt = 0L
    var now: CampNow? = null
        set(value) {
            field = value
            setAt = clock()
        }
    var mine = mapOf<String, SongRef>()
    var others = mapOf<String, SongRef>()
    var songs = mapOf<String, CampSong>()
    val controls = mutableListOf<Pair<CampAction, Long?>>()
    val playedNext = mutableListOf<SongRef>()
    val jumps = mutableListOf<Triple<Int, Long, String>>()
    val pausedOns = mutableListOf<String?>()
    val picks = mutableListOf<Pair<String, Int>>()
    var hashMs = 0L
    var buffering = false
    var reads = 0

    /** Held by the phone (a call): its place stands from now, though it is still asked to play. */
    var held = false
        set(value) {
            now = at()
            field = value
        }

    /** The next reads cut short (a read of the library failing): each throws. */
    var failReads = 0

    override suspend fun playing(): CampNow? {
        reads++
        if (failReads > 0) {
            failReads--
            throw CancellationException("read cut short")
        }
        // Its queue as the song playing and the next ones, each its own file here.
        val now = at()?.let { it.copy(readMs = boot(), buffering = buffering, held = held, queue = it.queue.ifEmpty { (listOf(it.song to it.hash) + it.next.map { next -> next.song to next.hash }).map { (song, hash) -> song to (mine[hash] ?: SongRef("/Music/$hash.mp3")) } }) }
        if (hashMs > 0) delay(hashMs)
        return now
    }

    private fun at(): CampNow? = now?.let { if (it.playing && !buffering && it.move == null && !held) it.copy(positionMs = it.positionMs + clock() - setAt) else it }

    override fun waitingMove(): Pair<Long, Long?>? = now?.let { now -> now.move?.let { it to now.moveUid } }

    /** Autoplay's songs, given as they came (Autoplay off: none); each list of the Camp's songs Autoplay was asked after. */
    var autoplays = emptyList<Pair<CardSong, SongRef>>()
    val autoplayed = mutableListOf<List<SongRef>>()

    override suspend fun autoplay(songs: List<SongRef>): List<Pair<CardSong, SongRef>> = autoplays.also { autoplayed += songs }

    /** The library read: till then no copy is known, found or not. */
    var libraryRead = true

    /** How long a song's hash takes to read, by hash, for [copy]. */
    var copyMs = mapOf<String, Long>()

    /** The next looks for a [copy] cut short, as by the system that stops the sync they run in. */
    var copyCuts = 0

    /** Whether a copy waits till the test goes on with [copyHeld]; a cancel meanwhile does not end it (its read under way). */
    var holdsCopy = false
    var copyHeld: Continuation<Unit>? = null

    override suspend fun copy(song: CardSong, hash: String): CampCopy? {
        copyMs[hash]?.let { delay(it) }
        if (copyCuts > 0) {
            copyCuts--
            currentCoroutineContext().cancel(CancellationException("the sync stopped"))
            currentCoroutineContext().ensureActive()
        }
        if (holdsCopy) suspendCoroutine { copyHeld = it }
        return CampCopy(mine[hash], others[hash]).takeIf { libraryRead }
    }

    /** How long each song's read takes, by path; the reads that fail before one does, by path; each read as it began (when, path). */
    var songMs = mapOf<String, Long>()
    val songFails = mutableMapOf<String, Int>()
    val songReads = mutableListOf<Pair<Long, String>>()

    override suspend fun campSong(song: SongRef): CampSong? {
        songReads += clock() to song.path
        songMs[song.path]?.let { delay(it) }
        val fails = songFails[song.path] ?: 0
        if (fails > 0) songFails[song.path] = fails - 1
        return songs[song.path].takeIf { fails == 0 }
    }

    override fun control(action: CampAction, positionMs: Long?) {
        controls += action to positionMs
        if (action == CampAction.PAUSE) now = at()?.copy(playing = false)
        if (action == CampAction.PLAY) now = at()?.copy(playing = true)
    }

    /** Each Play next as it came: one step each; those asked to play now ([CampPlayer.playNext]'s play). */
    val nexts = mutableListOf<List<SongRef>>()
    val playedNow = mutableListOf<List<SongRef>>()

    /** What its player does with songs asked to play now (CampPart's jump and hold): nothing by default. */
    var playNow: (List<SongRef>) -> Unit = {}

    override fun playNext(songs: List<SongRef>, play: Boolean) {
        playedNext += songs
        nexts.add(songs)
        if (play) {
            playedNow.add(songs)
            playNow(songs)
        }
    }

    /** Of a Camp's songs played on with at its end, or kept, those others chose, as they came. */
    val theirs = mutableListOf<Set<String>>()

    override fun endWith(songs: List<SongRef>, theirs: Set<String>) {
        this.theirs += theirs
        playNext(songs, play = false)
    }

    /** Each Camp's songs kept in its queue in Recent, as they came. */
    val kept = mutableListOf<Pair<String, List<SongRef>>>()

    override fun keep(campId: String, hostName: String, songs: List<SongRef>, theirs: Set<String>) {
        this.theirs += theirs
        kept += campId to songs
    }

    override fun jump(ahead: Int, positionMs: Long, hash: String, pausedOn: String?) {
        jumps += Triple(ahead, positionMs, hash)
        pausedOns += pausedOn
    }

    /** Its next song of [hash] with [nth] more of it after it plays from its start, as a tap on its row does; the songs before it passed. */
    override fun pick(hash: String, nth: Int) {
        picks += hash to nth
        val now = at() ?: return
        val at = now.next.withIndex().filter { it.value.hash == hash }.asReversed().getOrNull(nth)?.index ?: return
        this.now = now.copy(song = now.next[at].song, hash = hash, positionMs = 0, next = now.next.drop(at + 1))
    }
}

internal class FakeFiles : CampFiles {
    var room = true
    val sent = mutableListOf<Triple<SongRef, List<String>, String>>()
    val fetched = mutableListOf<Pair<SongFile, CampFetch>>()
    val here = mutableMapOf<String, SongRef>()
    val played = mutableListOf<String>()
    var ended = 0

    /** Run in [ended]: a Camp's end is under way, not told yet. */
    var atEnd = {}

    /** How long a send takes to put its file in the book (its hash read, the server's file made), then to post its card. */
    var sendMs = 0L
    var postMs = 0L

    /** Each song a send put in the book; [sent] those whose upload it queued after their card, as SongFiles.send does. */
    val booked = mutableListOf<SongRef>()

    /** Each card a send posts, to whom: none unset ([Net.cards]). */
    var cards: ((friendId: String, card: Card) -> Unit)? = null

    /** Its KJB is older and its songs have an ending KJB doesn't send: each goes as this card alone, as its library names it, with no file. */
    var alone: CardSong? = null

    /** Each card sent once more to a friend who asked again ([cardAgain]). */
    val again = mutableListOf<Triple<SongRef, List<String>, String>>()

    /** How often the disk was looked at ([playableNow]), and how long each look takes. */
    var looks = 0
    var looksMs = 0L

    /** The next sends the server gives no answer to: no file made, no card. */
    var sendsLost = 0

    /** The sends begun, a card's again too. */
    var tries = 0

    private suspend fun answered(): Boolean {
        tries++
        delay(sendMs)
        if (sendsLost == 0) return true
        sendsLost--
        return false
    }

    override suspend fun send(song: SongRef, friendIds: List<String>, campId: String): Boolean {
        if (!answered()) return false
        booked += song
        delay(postMs)
        friendIds.forEach { card(song, it, campId) }
        return sent.add(Triple(song, friendIds, campId))
    }

    override suspend fun cardAgain(song: SongRef, friendId: String, campId: String): Boolean {
        if (!answered()) return false
        card(song, friendId, campId)
        return again.add(Triple(song, listOf(friendId), campId))
    }

    private fun card(song: SongRef, friendId: String, campId: String) {
        val file = SongFile(song.path, "mp3", "f".repeat(22), "files.example", 1, 1, 1, campId = campId).takeIf { alone == null }
        cards?.invoke(friendId, Card(CardKind.SONG, listOf(alone ?: CardSong(song.path, "", null, 0)), file = file))
    }

    /** Songs whose upload this phone has under way. */
    val uploading = mutableSetOf<String>()

    override fun uploading(hash: String): Boolean = hash in uploading

    override fun room(size: Long): Boolean = room

    /** What each fetch to keep a song would ask of a friend's copy, asked by the test. */
    val keeps = mutableListOf<suspend () -> Unit>()

    override fun fetch(file: SongFile, how: CampFetch, keep: suspend () -> Unit) {
        fetched += file to how
        if (how == CampFetch.KEEP) keeps += keep
    }

    override fun playable(hash: String): SongRef? = here[hash]

    /** Songs [playable] still names from an earlier look, though their files were deleted since. */
    val gone = mutableSetOf<String>()

    /** Friends' copies on Listen first ([keepHere]), and each time one was asked to be kept. */
    val listenFirst = mutableSetOf<String>()
    val keepAsks = mutableListOf<String>()

    override suspend fun keepHere(hash: String): Boolean {
        keepAsks += hash
        return hash in listenFirst
    }

    override suspend fun playableNow(hash: String): SongRef? {
        looks++
        delay(looksMs)
        return here[hash]?.takeIf { hash !in gone }
    }

    override fun ready(hash: String, fromMs: Long, lengthMs: Long): Boolean = hash in here

    override fun played(hash: String) {
        played += hash
    }

    override fun ended() {
        ended++
        atEnd()
    }
}

/**
 * A phone of [Net]: its Camp, its fakes, and its clocks since boot ([bootMs]) and awake ([awakeMs]), still while frozen.
 */
internal class Phone(
    val name: String,
    private val huddle: () -> HuddleState,
    val camp: Camp,
    val player: FakePlayer,
    val files: FakeFiles,
    val link: FakeLink,
    val bootMs: () -> Long,
    val awakeMs: () -> Long,
) {
    val state: HuddleState get() = huddle()
    val said = mutableListOf<CampSaid>()

    /** The reactions its Camp screen floats, in order. */
    val shown = mutableListOf<CampReaction>()

    /** The Camp's moments as it tells them, in order (4.5). */
    val moments = mutableListOf<CampMoment>()
    val view: CampView get() = camp.view.value
}

internal fun friendOf(name: String, level: Int = Messages.LEVEL) =
    Friend("f-$name", name, "o-$name", "i-$name", "ok", "ik", "j-$name", addedAt = 1, self = "s-$name", level = level)

/**
 * Phones that are each other's friends, at this KJB's level ([Messages.LEVEL], 4.4) unless named in [old] (1) or
 * [levels] (a KJB before, as each one's friends know it); a phone not in [v43] never sends a HERE (cm1), as KJB 4.2.0
 * has none. [phoneOffsetMs] apart on their monotonic clocks. Those in [iphones] pass [RESUME_GAP_MS] (state table F-26).
 */
internal class Net(private val scope: TestScope, names: List<String>, old: Set<String> = emptySet(), v43: Set<String> = emptySet(), levels: Map<String, Int> = emptyMap(), iphones: Set<String> = emptySet()) {
    val sent = mutableListOf<Delivered>()

    /** Each phone's last answer to "Keep this Camp's songs on your phone?" (Keep unless set). */
    val keeps = mutableMapOf<String, Boolean>()

    /** How long the phones slept: their clocks since boot and the server's ran on while their monotonic ones stood. */
    var asleepMs = 0L

    /** Each phone frozen now ([freeze]), since when on the test's clock; how far each one's awake clock stood in its freezes. */
    private val frozenAt = HashMap<String, Long>()
    private val stood = HashMap<String, Long>()

    /** What comes about as each phone's Camp next reads its monotonic clock, once: inside the lock it reads it under. */
    val atTicks = HashMap<String, () -> Unit>()

    /** Each phone's Huddle: its friends as it knows them ([relevel]). */
    private val huddles = names.associateWithTo(HashMap()) { name -> HuddleState(name = name, self = "s-$name", friends = names.filter { it != name }.map { friendOf(it, levels[it] ?: if (it in old) 1 else Messages.LEVEL) }) }
    val phones: Map<String, Phone> = names.withIndex().associate { (i, name) ->
        val me = { huddles.getValue(name) }
        val at = { frozenAt[name] ?: scope.currentTime }
        val awake = { at() - (stood[name] ?: 0) }
        val ticks = {
            atTicks.remove(name)?.invoke()
            (awake() + i * 7_000_000L) * 1_000_000
        }
        val files = FakeFiles()
        val boot = { at() + asleepMs }
        lateinit var link: FakeLink
        // Clock samples are taken on the clock since boot (SystemClock.elapsedRealtimeNanos), as the Camp reads them.
        link = FakeLink(me, { boot() * 1_000_000 }, { SERVER_START_MS + scope.currentTime + asleepMs }, { change(name, it) }) { friendId, wake, message ->
            if (name !in v43 && (message as? Message.CampSignal)?.type == CampSignalType.HERE) return@FakeLink
            val to = friendId.removePrefix("f-")
            sent += Delivered(name, to, wake, message)
            scope.launch {
                phones.getValue(to).let { phone ->
                    val read: suspend () -> Unit = { phone.camp.received(phone.state.friends.first { it.id == "f-$name" }, message) }
                    if (phone.link.frozen.value) phone.link.mailbox += read else if (phone.link.online) read()
                }
            }
        }
        val camp = Camp(link, files, scope.backgroundScope, ticks, bootMs = boot, keeps = { keeps[name] ?: true }, resumeGapMs = RESUME_GAP_MS.takeIf { name in iphones }, dropSocket = { link.thawCalls += "drop" })
        val player = FakePlayer({ scope.currentTime }, boot)
        camp.attach(player)
        name to Phone(name, me, camp, player, files, link, boot, awake).also { phone ->
            scope.backgroundScope.launch { camp.said.collect { phone.said += it } }
            scope.backgroundScope.launch { camp.reactions.collect { phone.shown += it } }
            scope.backgroundScope.launch { camp.moments.collect { phone.moments += it } }
        }
    }

    init {
        // Each phone's said is heard from the start.
        scope.runCurrent()
    }

    /**
     * [name]'s sends post their cards as Huddle.send does: each held [Huddle.UNDO_MS], then posted on its own, its file named
     * by the song's hash as SongFiles names it.
     */
    fun cards(name: String) {
        val phone = phones.getValue(name)
        phone.files.cards = { friendId, card ->
            scope.backgroundScope.launch {
                delay(Huddle.UNDO_MS)
                val file = card.file?.let { file -> file.copy(hash = assertNotNull(phone.player.mine.entries.firstOrNull { it.value.path == file.hash }, "$name sent ${file.hash}, no song of theirs").key) }
                phone.link.post(friendId) { id, at -> Message.Share(id, at, card.copy(file = file)) }
            }
        }
    }

    /** [name]'s process frozen: its clocks stand (its ticks see no time go by), nothing goes out, and what comes waits in its mailbox. */
    fun freeze(name: String) {
        frozenAt[name] = scope.currentTime
        this[name].link.frozen.value = true
    }

    /** [name] runs again, its clock since boot on by the freeze and its awake clock by [awakeMs] of it (all: frozen awake; 0: asleep). */
    fun thaw(name: String, awakeMs: Long? = null) {
        val ms = scope.currentTime - frozenAt.remove(name)!!
        stood[name] = (stood[name] ?: 0) + ms - (awakeMs ?: ms)
        this[name].link.frozen.value = false
    }

    /** [name]'s Huddle as [how] changes it: a friend let go, a request of theirs kept, a stop list. */
    fun change(name: String, how: (HuddleState) -> HuddleState) {
        huddles[name] = how(huddles.getValue(name))
    }

    /** Every other phone knows [name]'s KJB at [level] from now on, as a profile from it tells. */
    fun relevel(name: String, level: Int) = huddles.entries.forEach { entry -> entry.setValue(entry.value.copy(friends = entry.value.friends.map { if (it.name == name) it.copy(level = level) else it })) }

    fun signals(type: CampSignalType, to: String? = null): List<Delivered> = sent.filter { (it.message as? Message.CampSignal)?.type == type && (to == null || it.to == to) }

    fun states(to: String): List<Message.CampState> = sent.filter { it.to == to }.mapNotNull { it.message as? Message.CampState }

    operator fun get(name: String): Phone = phones.getValue(name)
}

package app.lyrify.huddle

import app.lyrify.stats.JdbcPlayLog
import app.lyrify.stats.PlayRow
import app.lyrify.stats.PlaysSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.file.Files
import java.sql.SQLException

/** Android's runs, which have no turn to give back. */
internal suspend fun SongFiles.upload(fileId: String, progress: suspend (done: Int, parts: Int) -> Unit = { _, _ -> }): FileStep = upload(fileId, null, progress)

internal suspend fun SongFiles.receive(fileId: String, progress: suspend (got: Int, records: Int) -> Unit = { _, _ -> }): FileStep = receive(fileId, null, progress)

/**
 * Huddle's server in memory, as huddle-server/API.md has it: invite slots made by their owner, accepted once, read and
 * deleted by the owner; mailboxes of numbered messages, cards and plays there until acknowledged, a new now in
 * place of the one waiting and read by every read until then (an acknowledgement leaves it); mailboxes deleted on
 * request. A read asks each box after a seq; one with a wait is held until a message after it waits in one of its
 * boxes, or the wait is up. Each message is dated by [clock], the server's, as a phone with that clock reads it.
 * [online] false answers nothing, and the calls named in [silent] answer nothing (one route the server holds back), the
 * ones in [refusing] the server's no (a 4xx);
 * [requests] names each call; [woken] each wake-up address a send came with, and one of [goneWakes] answers it is gone.
 * A Camp's state replaces the one waiting, as a now does, and no acknowledgement deletes either. An accept sent again with the same data answers as joined (huddle-server makes it safe
 * to retry); [lostAccepts] accepts are stored but their answer is lost. An accepted invite its owner deletes is [used]
 * (huddle-server 4.3): another accept of it answers USED, the same one again still joined. The inbox answers after [slowMs], as a server
 * KJB waits on until its timeout.
 */
class FakeServer : HuddleServer {
    var online: Boolean = true
    var silent: Set<String> = emptySet()
    var refusing: Set<String> = emptySet()
    var lostAccepts: Int = 0
    var goneWakes: Set<String> = emptySet()
    val woken = ArrayList<String>()

    /** How long an accept's answer takes (virtual time): two joins of one link can run at once. */
    var acceptDelay: Long = 0

    /** How long an invite's status or cancel takes (virtual time): a sync and a guarded accept can ask at once. */
    var inviteDelay: Long = 0

    /** False for a server from before `invites/cancel`: it answers its own not_found, as for any unknown path. */
    var cancelRoute: Boolean = true

    /** By box, how long a send into it takes (virtual time) before it lands: one friend's slow network. */
    var sendDelays: Map<String, Long> = emptyMap()

    /** How long an inbox read's answer takes to come back once the server read it (virtual time): it lands after a later read's. */
    var answerDelay: Long = 0
    var slowMs: Long = 0
    var clock: () -> Long = { 0 }

    /** The phones' clock since boot (nanos) its clock answers are timed on: a Camp's clock reads them on it. */
    var ticks: () -> Long = { 0 }

    /** Sends this picks (by box and data) are taken and kept back in [heldBack], delivered later ([replay]) or never. */
    var holdBack: (box: String, data: String) -> Boolean = { _, _ -> false }
    val heldBack = ArrayList<Pair<String, String>>()
    /** Invite id to its owner id and the accept's data, null while waiting. */
    val invites = HashMap<String, Pair<String, String?>>()

    /** Invite id to the accept's data, for an accepted invite its owner deleted. */
    val used = HashMap<String, String>()

    /** The owners of the invites in [used]. */
    private val usedOwners = HashSet<String>()
    val boxes = HashMap<String, MutableList<Posted>>()
    val kinds = LinkedHashMap<Long, Kind>()
    val requests = ArrayList<String>()
    private var seq = 0L

    /** The newest message's seq: a held read looks again at each. */
    private val landed = MutableStateFlow(0L)

    /** The inbox reads so far: one per sync that had friends to ask for. */
    val fetches: Int get() = requests.count { it == "inbox" }

    override suspend fun createInvite(invite: String, owner: String): Boolean {
        requests += "createInvite"
        if (!online || invite in invites) return false
        invites[invite] = owner to null
        return true
    }

    override suspend fun acceptInvite(invite: String, data: String): JoinAnswer {
        requests += "acceptInvite"
        if (acceptDelay > 0) delay(acceptDelay)
        if (!online || "acceptInvite" in silent) return JoinAnswer.NO_ANSWER
        used[invite]?.let { return if (it == data) JoinAnswer.JOINED else JoinAnswer.USED }
        val (owner, accepted) = invites[invite] ?: return JoinAnswer.GONE
        if (accepted != null) return if (accepted == data) JoinAnswer.JOINED else JoinAnswer.TAKEN
        invites[invite] = owner to data
        if (lostAccepts > 0) {
            lostAccepts--
            return JoinAnswer.NO_ANSWER
        }
        return JoinAnswer.JOINED
    }

    override suspend fun inviteStatus(owner: String): InviteStatus? {
        requests += "inviteStatus"
        if (inviteDelay > 0) delay(inviteDelay)
        if (!online || "inviteStatus" in silent) return null
        val accepted = invites.values.firstOrNull { it.first == owner } ?: return InviteStatus.Gone
        return accepted.second?.let { InviteStatus.Accepted(it) } ?: InviteStatus.Waiting
    }

    override suspend fun deleteInvite(owner: String): Boolean {
        requests += "deleteInvite"
        if (!online || "deleteInvite" in silent) return false
        invites.filterValues { it.first == owner }.forEach { (invite, slot) ->
            slot.second?.let {
                used[invite] = it
                usedOwners += owner
            }
        }
        invites.entries.removeAll { it.value.first == owner }
        return true
    }

    override suspend fun cancelInvite(owner: String): CancelAnswer? {
        requests += "cancelInvite"
        if (inviteDelay > 0) delay(inviteDelay)
        if (!online || "cancelInvite" in silent) return null
        if (!cancelRoute) return CancelAnswer.NoRoute
        val (invite, slot) = invites.entries.firstOrNull { it.value.first == owner } ?: return if (owner in usedOwners) CancelAnswer.Used else CancelAnswer.Gone
        val data = slot.second ?: return CancelAnswer.Gone.also { invites.remove(invite) }
        return CancelAnswer.Accepted(data)
    }

    override suspend fun send(box: String, kind: Kind, data: String, wake: String?): PostAnswer {
        requests += "send"
        sendDelays[box]?.let { delay(it) }
        if (!online || "send" in silent) return PostAnswer.NO_ANSWER
        if ("send" in refusing) return PostAnswer.REFUSED
        if (holdBack(box, data)) {
            heldBack += box to data
            return PostAnswer.POSTED
        }
        val next = ++seq
        val posted = boxes.getOrPut(box) { ArrayList() }
        if (kind == Kind.NOW || kind == Kind.CAMP) posted.removeAll { kinds[it.seq] == kind }
        posted += Posted(next, data, clock())
        kinds[next] = kind
        landed.value = next
        wake?.let { woken += it }
        return if (wake != null && wake in goneWakes) PostAnswer.WAKE_GONE else PostAnswer.POSTED
    }

    override suspend fun inbox(boxes: List<String>, after: Map<String, Long>, waitMs: Long): Map<String, List<Posted>>? {
        requests += "inbox"
        delay(slowMs)
        if (!online || "inbox" in silent) return null
        val newer = { boxes.associateWith { box -> this.boxes[box].orEmpty().filter { it.seq > (after[box] ?: 0) } }.filterValues { it.isNotEmpty() } }
        if (waitMs > 0) withTimeoutOrNull(waitMs) { landed.first { newer().isNotEmpty() } }
        val read = newer()
        // As the server answers a KJB that acks plays: each stays until the ack (D12).
        delay(answerDelay)
        return read
    }

    override suspend fun ack(upTo: Map<String, Long>): Boolean {
        requests += "ack"
        if (!online || "ack" in silent) return false
        upTo.forEach { (box, last) -> boxes[box]?.removeAll { it.seq <= last && kinds[it.seq] != Kind.NOW && kinds[it.seq] != Kind.CAMP } }
        return true
    }

    override suspend fun dropBoxes(boxes: List<String>): PostAnswer {
        requests += "dropBoxes"
        if (!online || "dropBoxes" in silent) return PostAnswer.NO_ANSWER
        if ("dropBoxes" in refusing) return PostAnswer.REFUSED
        boxes.forEach { this.boxes.remove(it) }
        return PostAnswer.POSTED
    }

    override suspend fun serverClock(): ClockSample? {
        requests += "clock"
        // In ms with a fraction, as Huddle's own.
        return if (online) ClockSample(ticks(), clock() + 0.456, ticks()) else null
    }

    /** Puts [data] in [box] again as a card, as a server replaying an old message would. */
    fun replay(box: String, data: String) {
        val next = ++seq
        boxes.getOrPut(box) { ArrayList() } += Posted(next, data, clock())
        kinds[next] = Kind.CARD
        landed.value = next
    }

    fun waiting(box: String): List<Posted> = boxes[box].orEmpty()
}

/**
 * Huddle's state in memory; [writable] false fails every change, as a full disk would. The next [standIns] reads begin
 * with an empty Huddle, as those of a huddle.json that cannot be read.
 */
class MemoryHuddle(initial: HuddleState = HuddleState()) : HuddleStorage {
    private val held = MutableStateFlow(initial)
    var writable: Boolean = true
    var standIns: Int = 0
    override val state: Flow<HuddleState> = flow {
        if (standIns > 0) {
            standIns--
            emit(HuddleState(standIn = true))
        }
        emitAll(held)
    }
    val now: HuddleState get() = held.value

    override suspend fun change(change: (HuddleState) -> HuddleState): Boolean {
        if (writable) held.value = change(held.value)
        return writable
    }
}

/**
 * Photos (4.3, av1) in [dir], a new folder of the laptop's temporary files by default: a phone of the tests' own, its
 * files read and written in place, so a test's virtual time never runs on while they are.
 */
fun tempPhotos(dir: File = Files.createTempDirectory("kjb-photos").toFile().apply { deleteOnExit() }): HuddlePhotos = HuddlePhotoFiles(dir, io = Dispatchers.Unconfined)

val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)

/** A Camp as large as one may come back from a backup ([CampRecap.withinLimits]), with the friend f-wren. */
fun fullCamp(campId: String): CampRecap {
    fun text(n: Int) = "$n ".padEnd(Messages.TEXT_MAX, 'x')
    val list = 0 until CampRecap.LIST_MAX
    return CampRecap(
        campId, CampRecap.TIME_MAX, CampRecap.TIME_MAX, hosted = true, host = text(0), togetherMs = CampRecap.MS_MAX, inMs = CampRecap.MS_MAX,
        friends = list.associate { (if (it == 0) "f-wren" else "f-$it") to CampRecap.MS_MAX }, others = CampRecap.COUNT_MAX,
        sent = list.associate { text(it) to 100 }, received = mapOf("🔥" to CampRecap.COUNT_MAX), loved = list.associate { "h-$it" to CampRecap.COUNT_MAX },
        songs = list.map { RecapSong("h-$it", CardSong(text(it), null, null, CampRecap.MS_MAX), CampRecap.TIME_MAX, CampRecap.MS_MAX) },
        dedications = list.map { RecapDedication("f-wren", HuddleBackup.OWN, "h-$it", "\n".repeat(Messages.CAMP_NOTE_MAX), thanked = true) }, otherDedications = CampRecap.COUNT_MAX,
        goodbyes = list.map { RecapGoodbye("f-wren", "rock") }, joins = CampRecap.COUNT_MAX, breaks = CampRecap.COUNT_MAX, lost = CampRecap.COUNT_MAX, celebrations = CampRecap.COUNT_MAX,
        newHost = "f-wren", closing = text(0),
    )
}

/**
 * Huddle's history and the Camp log on plays.db's own SQL ([PlaysSchema], versions 6 and 10) on the laptop's SQLite, in
 * memory ([db]): what [SqlHuddleLog] runs on the phone, the same statements with the same values ([keptCardArgs],
 * [friendPlayArgs], [campVisitArgs]...), a query's values bound as text as the phone binds them, and rows read the same
 * way ([keptCardOf], [friendPlayOf], [campVisitOf]...). [failing]: every write and read fails, as a full or damaged
 * plays.db would; [forgetFails]: only letting a friend go fails; [readsFail]: only reads fail.
 */
class JdbcHuddleLog(val db: JdbcPlayLog = JdbcPlayLog()) : HuddleLog, CampLog, AutoCloseable {
    var failing: Boolean = false
    var forgetFails: Boolean = false
    var readsFail: Boolean = false

    override suspend fun keep(cards: List<KeptCard>, plays: List<FriendPlay>, playsFrom: Long, camps: List<CampRecap>): Boolean = write {
        cards.forEach { db.update(PlaysSchema.KEEP_CARD, *keptCardArgs(it)) }
        plays.forEach { db.update(PlaysSchema.KEEP_FRIEND_PLAY, *friendPlayArgs(it)) }
        db.update(PlaysSchema.FRIEND_PLAYS_BEFORE, playsFrom)
        plays.mapTo(HashSet()) { it.friend }.forEach { db.update(PlaysSchema.FRIEND_PLAYS_PAST, it, HuddleLog.PLAYS_PER_FRIEND) }
        camps.forEach { db.update(PlaysSchema.CAMP_BACK, *campRecapArgs(it)) }
    }

    override suspend fun card(id: String): KeptCard? = read(PlaysSchema.CARD, id, row = ::keptCardOf)?.firstOrNull()

    override suspend fun thread(friend: String, from: Int, limit: Int): List<KeptCard>? = read(PlaysSchema.THREAD, friend, limit.toString(), from.toString(), row = ::keptCardOf)

    override suspend fun received(from: Int, limit: Int): List<Received>? = read(PlaysSchema.RECEIVED, limit.toString(), from.toString()) { keptCardOf(it) as? Received }

    override suspend fun received(friend: String, from: Int, limit: Int): List<Received>? = read(PlaysSchema.RECEIVED_FROM, friend, limit.toString(), from.toString()) { keptCardOf(it) as? Received }

    override suspend fun cards(from: Int, limit: Int): List<KeptCard>? = read(PlaysSchema.CARDS, limit.toString(), from.toString(), row = ::keptCardOf)

    override suspend fun plays(friend: String?, from: Int, limit: Int): List<FriendPlay>? = if (friend == null) {
        read(PlaysSchema.ALL_FRIEND_PLAYS, limit.toString(), from.toString(), row = ::friendPlayOf)
    } else {
        read(PlaysSchema.FRIEND_PLAYS, friend, limit.toString(), from.toString(), row = ::friendPlayOf)
    }

    override suspend fun playsSince(from: Long): List<FriendPlay>? = read(PlaysSchema.FRIEND_PLAYS_SINCE, from.toString(), row = ::friendPlayOf)

    override suspend fun opened(id: String, dismissed: Boolean): Boolean = write { db.update(PlaysSchema.CARD_OPENED, if (dismissed) 1L else 0L, id) }

    override suspend fun opened(ids: List<String>): Boolean = write { ids.forEach { db.update(PlaysSchema.CARD_OPENED, 0L, it) } }

    override suspend fun unplayed(): List<Received>? = read(PlaysSchema.UNPLAYED) { keptCardOf(it) as? Received }

    override suspend fun cardsPlayed(ids: List<String>): Boolean = write { ids.forEach { db.update(PlaysSchema.CARD_PLAYED, it) } }

    override suspend fun forget(friend: String): Boolean = !forgetFails && write {
        db.update(PlaysSchema.FORGET_FRIEND_CARDS, friend)
        db.update(PlaysSchema.FORGET_FRIEND_PLAYS, friend)
        db.update(PlaysSchema.FORGET_FRIEND_PEOPLE, friend, friend)
        db.update(PlaysSchema.FORGET_FRIEND_CAMPS, friend)
        db.update(PlaysSchema.FORGET_FRIEND_REACTIONS, friend)
        db.update(PlaysSchema.FORGET_FRIEND_HOST, friend)
        db.update(PlaysSchema.FORGET_FRIEND_MOMENTS, friend)
        db.update(PlaysSchema.FORGET_FRIEND_DEDICATED, CampRecap.DEDICATED, friend)
    } && forgetInRecaps(friend)

    override suspend fun keepCamp(visit: CampVisit): Boolean = write {
        db.update(PlaysSchema.CAMP_VISIT, *campVisitArgs(visit))
        visit.friends.forEach { (friend, ms) -> db.update(PlaysSchema.CAMP_FRIEND, visit.campId, friend, ms) }
    }

    override suspend fun keepReaction(reaction: KeptReaction): Boolean = write { db.update(PlaysSchema.CAMP_REACTION, *keptReactionArgs(reaction)) }

    override suspend fun keepCampSong(song: KeptCampSong): Boolean = write { db.update(PlaysSchema.CAMP_SONG, *keptCampSongArgs(song)) }

    override suspend fun closeCamps(): Boolean = write { db.update(PlaysSchema.CLOSE_CAMPS) }

    override suspend fun keepMoment(moment: KeptMoment): Boolean = write { db.update(PlaysSchema.CAMP_MOMENT, *keptMomentArgs(moment)) }

    override suspend fun foldCamps(skip: Set<String>): Boolean {
        val camps = read(PlaysSchema.CAMPS_TO_FOLD) { it.text("camp_id") } ?: return false
        return camps.filterNot(skip::contains).map { campId ->
            // As SqlHuddleLog's write: a Camp that cannot be folded is false, its rows kept.
            try {
                write {
                    val recap = campRecapsOf(campRows(campId)).singleOrNull()
                    if (recap == null) {
                        db.update(PlaysSchema.CAMP_MOMENTS_DROPPED, campId)
                    } else {
                        db.update(PlaysSchema.CAMP_RECAP, *campRecapArgs(recap))
                        PlaysSchema.CAMP_FOLDED.forEach { db.update(it, campId) }
                    }
                }
            } catch (e: SQLException) {
                false
            }
        }.all { it }
    }

    override suspend fun recapOf(campId: String): CampRecap? = if (failing || readsFail) null else campRecapsOf(campRows(campId)).singleOrNull()

    override suspend fun campHistorySince(from: Long): CampHistory? = if (failing || readsFail) null else campsSinceOf(from, ::rows)

    private suspend fun forgetInRecaps(friend: String): Boolean {
        val camps = read(PlaysSchema.RECAPS_WITH, friend) { it.text("camp_id") } ?: return false
        return camps.map { campId ->
            write {
                val recap = campRows(campId).recaps.singleOrNull()
                if (recap == null) db.update(PlaysSchema.CAMP_RECAP_DROPPED, campId) else db.update(PlaysSchema.CAMP_RECAP, *campRecapArgs(recap.without(friend)))
            }
        }.all { it }
    }

    private fun campRows(campId: String): CampHistory = campRowsOf(campId, ::rows)

    private fun rows(sql: String, args: Array<String>, each: (PlayRow) -> Unit) = db.query(sql, *args) { rows ->
        val at = JdbcPlayLog.ResultRow(rows)
        while (rows.next()) each(at)
    }

    override fun close() = db.close()

    private fun write(work: () -> Unit): Boolean {
        if (failing) return false
        db.transaction(work)
        return true
    }

    private fun <T> read(sql: String, vararg args: String, row: (PlayRow) -> T?): List<T>? = if (failing || readsFail) {
        null
    } else {
        db.query(sql, *args) { rows ->
            val at = JdbcPlayLog.ResultRow(rows)
            buildList { while (rows.next()) row(at)?.let(::add) }
        }
    }
}

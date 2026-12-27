package app.lyrify.huddle

import app.lyrify.stats.PlayRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.builtins.serializer
import okio.utf8Size

// The Camp log (KJB 4.4, ci1): what Insights' Camp card counts, kept in plays.db beside Huddle's history (PlaysSchema
// version 10) and written by watching the Camp from outside (Camp.view and Camp.reactions, as the Camp screen reads
// them), so huddle/Camp.kt has no part in it. On the phone only: nothing of it is sent, and KJB writes it in no backup
// yet; a restore brings back the past Camps of one that has them ([HuddleBackup]).

/**
 * A Camp this phone was in, by its [campId] (a rejoin after Leave is the same Camp): when it [startedAt] here, whether this
 * phone [hosted] it (started it; one handed to it was joined), when it ended here ([endedAt]; none while it goes on, the
 * last look after a crash or a kill), the [lastSeen] look, the time a friend was in it with this phone ([togetherMs]),
 * and each friend's time in it with this phone ([friends], by friend id), and the time this phone was in it ([inMs]: from
 * each join to its leave, stepped out too, never the time between a leave and a rejoin). Written again as it goes
 * ([CampLog.keepCamp]), its times are added to those kept.
 */
data class CampVisit(
    val campId: String,
    val startedAt: Long,
    val hosted: Boolean,
    val endedAt: Long?,
    val lastSeen: Long,
    val togetherMs: Long = 0,
    val friends: Map<String, Long> = emptyMap(),
    val host: String? = null,
    val others: Int = 0,
    val inMs: Long = 0,
)

/**
 * A reaction of the Camp [campId], by its [id]: its [emoji], when this phone saw it ([at]), whether this phone [sent] it,
 * else the [friend] (their id) who did (none for a member who is no friend of yours), and the [hash] of the song playing
 * then, if any.
 */
data class KeptReaction(val id: String, val campId: String, val at: Long, val emoji: String, val sent: Boolean, val friend: String?, val hash: String?)

/** A [song] (its audio's [hash]) the Camp [campId] played with this phone in it, from [at]. */
data class KeptCampSong(val campId: String, val at: Long, val hash: String, val song: CardSong)

/**
 * A moment of the Camp [campId] (KJB 4.5), at [at]: its [kind] ([CampRecap]'s words), who it was ([friend]: a friend id,
 * [HuddleBackup.OWN] for this phone, as your photo's key, none for a member who is no friend of yours), its [code] (a goodbye, a celebration, a closing
 * line, or a dedication's other side, told as [friend] is), a dedication's [note] and the [hash] of its song.
 */
data class KeptMoment(val campId: String, val at: Long, val kind: String, val friend: String?, val code: String? = null, val note: String? = null, val hash: String? = null)

/** The Camp log from a time on: the Camps started, the reactions, the songs played and the moments, each the oldest first, and the [recaps] of Camps folded. */
data class CampHistory(
    val visits: List<CampVisit> = emptyList(),
    val reactions: List<KeptReaction> = emptyList(),
    val songs: List<KeptCampSong> = emptyList(),
    val moments: List<KeptMoment> = emptyList(),
    val recaps: List<CampRecap> = emptyList(),
)

/** A song a Camp played with this phone in it: its audio's [hash], the [song] as the Camp told it, from [at], for [heardMs] (until the next song or the Camp's end, never more than its length). */
@Serializable
data class RecapSong(val hash: String, val song: CardSong, val at: Long, val heardMs: Long)

/** A dedication [from] one to another ([to]), each a friend id or [HuddleBackup.OWN], of the song [hash], with its [note], and whether it was [thanked]. */
@Serializable
data class RecapDedication(val from: String, val to: String, val hash: String?, val note: String?, val thanked: Boolean = false)

/** A friend's goodbye: their [friend] id and the [bye] they left with. */
@Serializable
data class RecapGoodbye(val friend: String, val bye: String)

/**
 * All a Camp leaves once it ends (KJB 4.5): its raw rows folded into one ([plus]), kept as JSON in `camp_recaps`. Each
 * Insights Camp card input as [CampVisit] and the rows have it: when it [startedAt] and [endedAt] here (none while it goes
 * on), whether this phone [hosted] it, its [host] (a friend id), the time together and each friend's, its length (the
 * time this phone was in it, [inMs], each stay added up), the [others] in it
 * who are no friend; the reactions [sent] and [received] per emoji, and per song ([loved], by hash); the [songs] in their
 * order; the [dedications] between you and friends (one with a stranger counted only, [otherDedications]); the
 * [goodbyes], [joins], drink [breaks], [lost] connections and [celebrations]; who you passed the mic to ([newHost]); and the
 * [closing] line.
 */
@Serializable
data class CampRecap(
    val campId: String,
    val startedAt: Long,
    val endedAt: Long?,
    val hosted: Boolean,
    val host: String? = null,
    val togetherMs: Long = 0,
    val inMs: Long = 0,
    val friends: Map<String, Long> = emptyMap(),
    val others: Int = 0,
    val sent: Map<String, Int> = emptyMap(),
    val received: Map<String, Int> = emptyMap(),
    val loved: Map<String, Int> = emptyMap(),
    val songs: List<RecapSong> = emptyList(),
    val dedications: List<RecapDedication> = emptyList(),
    val otherDedications: Int = 0,
    val goodbyes: List<RecapGoodbye> = emptyList(),
    val joins: Int = 0,
    val breaks: Int = 0,
    val lost: Int = 0,
    val celebrations: Int = 0,
    val newHost: String? = null,
    val closing: String? = null,
) {
    /**
     * This recap with [rows], the raw rows of the same Camp kept after it (a rejoin, a moment that came late). Their first
     * song is this recap's last going on when it is the same song started before that one's start plus its length: one play,
     * its times added up to its length. The Camp keeps its first start, even when the clock was set back for the rejoin.
     */
    operator fun plus(rows: CampHistory): CampRecap {
        val visit = rows.visits.firstOrNull()
        val end = visit?.let { it.endedAt ?: it.lastSeen }
        val inOrder = rows.songs.sortedBy { it.at }
        val played = inOrder.mapIndexed { i, kept ->
            val until = inOrder.getOrNull(i + 1)?.at ?: end ?: kept.at
            RecapSong(kept.hash, kept.song, kept.at, (until - kept.at).coerceIn(0, kept.song.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE))
        }
        val last = songs.lastOrNull()
        val first = played.firstOrNull()
        val moments = rows.moments.sortedBy { it.at }.groupBy { it.kind }
        val (dedicated, strangers) = moments[DEDICATED].orEmpty().partition { it.friend != null && it.code != null }
        val thanked = moments[THANKED].orEmpty().mapNotNullTo(HashSet()) { it.hash }
        val sentNow = rows.reactions.filter { it.sent }.groupingBy { it.emoji }.eachCount()
        val receivedNow = rows.reactions.filterNot { it.sent }.groupingBy { it.emoji }.eachCount()
        val lovedNow = rows.reactions.mapNotNull { it.hash }.groupingBy { it }.eachCount()
        return copy(
            endedAt = if (visit == null) endedAt else visit.endedAt,
            host = host ?: visit?.host,
            togetherMs = togetherMs + (visit?.togetherMs ?: 0),
            inMs = inMs + (visit?.inMs ?: 0),
            friends = friends + visit?.friends.orEmpty().mapValues { (friend, ms) -> (friends[friend] ?: 0) + ms },
            others = maxOf(others, visit?.others ?: 0),
            sent = sent + sentNow.mapValues { (emoji, times) -> (sent[emoji] ?: 0) + times },
            received = received + receivedNow.mapValues { (emoji, times) -> (received[emoji] ?: 0) + times },
            loved = loved + lovedNow.mapValues { (hash, times) -> (loved[hash] ?: 0) + times },
            // The song playing at a leave and still at the rejoin: one play.
            songs = if (last != null && first != null && first.hash == last.hash && first.at < last.at + last.song.durationMs) {
                songs.dropLast(1) + last.copy(heardMs = (last.heardMs + first.heardMs).coerceAtMost(last.song.durationMs)) + played.drop(1)
            } else {
                songs + played
            },
            dedications = (dedications + dedicated.map { RecapDedication(checkNotNull(it.friend), checkNotNull(it.code), it.hash, it.note) })
                .map { if (it.hash in thanked) it.copy(thanked = true) else it },
            otherDedications = otherDedications + strangers.size,
            goodbyes = goodbyes + moments[LEFT].orEmpty().mapNotNull { left -> left.code?.let { bye -> left.friend?.takeIf { it != HuddleBackup.OWN }?.let { RecapGoodbye(it, bye) } } },
            joins = joins + moments[JOINED].orEmpty().size,
            breaks = breaks + moments[BREAK].orEmpty().size,
            lost = lost + moments[LOST].orEmpty().size,
            celebrations = celebrations + moments[CELEBRATED].orEmpty().size,
            newHost = moments[NEW_HOST]?.lastOrNull()?.friend ?: newHost,
            closing = moments[CLOSED]?.lastOrNull()?.code ?: closing,
        )
    }

    /** This recap without the friend [friend] (forgotten): their time, dedications, goodbye and mic go; the counts stay. */
    fun without(friend: String): CampRecap {
        val (theirs, kept) = dedications.partition { it.from == friend || it.to == friend }
        return copy(
            host = host?.takeIf { it != friend },
            friends = friends - friend,
            // They still count among the people in it, as one who is no friend.
            others = if (friend in friends || friend == host) others + 1 else others,
            dedications = kept,
            otherDedications = otherDedications + theirs.size,
            goodbyes = goodbyes.filter { it.friend != friend },
            newHost = newHost?.takeIf { it != friend },
        )
    }

    /**
     * This Camp as a backup may bring it back: each time, count and list within what the screens show, one past it brought
     * inside (a clock set on during a Camp adds years to it; one set back ends it before it started, and it stays so), with
     * as many of its first songs as [BYTES_MAX] has room for, and of the loved ones those among them. Null for one that
     * hasn't ended, has no room without its songs either, or whose texts KJB never writes: too long, or with half an emoji,
     * whose row can't be read again.
     */
    fun withinLimits(): CampRecap? {
        fun time(of: Long) = of.coerceIn(0, TIME_MAX)
        fun length(of: Long) = of.coerceIn(0, MS_MAX)
        fun count(of: Int) = of.coerceIn(0, COUNT_MAX)
        fun counts(of: Map<String, Int>): Map<String, Int> {
            var room = COUNT_MAX
            return of.entries.take(LIST_MAX).associate { (emoji, times) -> emoji to times.coerceIn(0, room).also { room -= it } }
        }
        fun texts(of: Iterable<String?>, max: Int = Messages.TEXT_MAX) = of.all { it == null || it.length <= max && it.encodeToByteArray().decodeToString() == it }
        val camp = copy(
            startedAt = time(startedAt), endedAt = time(endedAt ?: return null), togetherMs = length(togetherMs), inMs = length(inMs),
            friends = friends.entries.take(LIST_MAX).associate { (friend, ms) -> friend to length(ms) }, others = count(others),
            sent = counts(sent), received = counts(received), loved = loved.mapValues { count(it.value) },
            songs = songs.take(LIST_MAX).map { it.copy(song = it.song.copy(durationMs = length(it.song.durationMs)), at = time(it.at), heardMs = length(it.heardMs)) },
            dedications = dedications.take(LIST_MAX), otherDedications = count(otherDedications), goodbyes = goodbyes.take(LIST_MAX),
            joins = count(joins), breaks = count(breaks), lost = count(lost), celebrations = count(celebrations),
        )
        val written = campId.isNotEmpty() && texts(listOf(campId, host, newHost, closing) + camp.friends.keys + camp.sent.keys + camp.received.keys) &&
            texts(camp.songs.flatMap { listOf(it.hash, it.song.title, it.song.artist, it.song.album) }) &&
            texts(camp.dedications.flatMap { listOf(it.from, it.to, it.hash) } + camp.goodbyes.flatMap { listOf(it.friend, it.bye) }) &&
            texts(camp.dedications.map { it.note }, Messages.CAMP_NOTE_MAX)
        return if (written) camp.withinBytes() else null
    }

    /** This Camp with the songs it has room for ([withinLimits]). Each is measured once: a file of large Camps must not take minutes. */
    private fun withinBytes(): CampRecap? {
        fun <T> bytes(of: SerializationStrategy<T>, what: T) = HuddleJson.json.encodeToString(of, what).utf8Size()
        var room = BYTES_MAX - bytes(CampRecap.serializer(), copy(loved = emptyMap(), songs = emptyList()))
        if (room < 0) return null
        val hearts = HashSet<String>()
        val kept = songs.takeWhile { song ->
            // The song, its comma, and with its first play its loved count ("hash":3) and that one's comma.
            room -= bytes(RecapSong.serializer(), song) + if (song === songs.first()) 0 else 1
            loved[song.hash]?.takeIf { song.hash !in hearts }?.let { times ->
                room -= bytes(String.serializer(), song.hash) + 1 + "$times".length + if (hearts.isEmpty()) 0 else 1
                hearts += song.hash
            }
            room >= 0
        }
        val hashes = kept.mapTo(HashSet()) { it.hash }
        return copy(songs = kept, loved = loved.filterKeys { it in hashes })
    }

    companion object {
        /** [KeptMoment.kind]'s words. */
        const val JOINED: String = "joined"
        const val LEFT: String = "left"
        const val BREAK: String = "break"
        const val LOST: String = "lost"
        const val CELEBRATED: String = "celebrated"
        const val DEDICATED: String = "dedicated"
        const val THANKED: String = "thanked"
        const val NEW_HOST: String = "new_host"
        const val CLOSED: String = "closed"

        /** What a Camp from a backup may hold ([withinLimits]): no more than Insights and the recap can show. */
        const val LIST_MAX: Int = 1_000
        const val COUNT_MAX: Int = 100_000
        const val MS_MAX: Long = 366L * 24 * 60 * 60 * 1_000

        /** A day before the year 10000, which has begun in no time zone then. */
        const val TIME_MAX: Long = 253_402_214_399_999

        /** The largest recap as JSON, in bytes: half of what Android reads of one row. */
        const val BYTES_MAX: Int = 1024 * 1024
    }
}

/** Each Camp of [history] once, as one recap: its recap with its raw rows ([CampRecap.plus]), or its raw rows alone; moments of no Camp kept are left out. */
fun campRecapsOf(history: CampHistory): List<CampRecap> {
    val visits = history.visits.groupBy { it.campId }
    val reactions = history.reactions.groupBy { it.campId }
    val songs = history.songs.groupBy { it.campId }
    val moments = history.moments.groupBy { it.campId }
    val recaps = history.recaps.associateBy { it.campId }
    return (recaps.keys + visits.keys).mapNotNull { campId ->
        val rows = CampHistory(visits[campId].orEmpty(), reactions[campId].orEmpty(), songs[campId].orEmpty(), moments[campId].orEmpty())
        (recaps[campId] ?: rows.visits.firstOrNull()?.let { CampRecap(campId, it.startedAt, it.endedAt, it.hosted) })?.plus(rows)
    }.sortedBy { it.startedAt }
}

/** The Camp log in plays.db ([SqlHuddleLog], Huddle's history's own helper). Never throws: a write that fails is false, a read that fails null. */
interface CampLog {
    /** Writes [visit] as it stands now, adding its times to those of the same Camp (PlaysSchema.CAMP_VISIT); all in one go or none. */
    suspend fun keepCamp(visit: CampVisit): Boolean

    /** Keeps [reaction] once, by its id. */
    suspend fun keepReaction(reaction: KeptReaction): Boolean

    /** Keeps [song] once, by its Camp and time. */
    suspend fun keepCampSong(song: KeptCampSong): Boolean

    /** The Camps still going when the app last stopped (a crash, a kill) end at their last look. */
    suspend fun closeCamps(): Boolean

    /** Keeps [moment] (KJB 4.5) for its Camp's recap. */
    suspend fun keepMoment(moment: KeptMoment): Boolean

    /**
     * Folds each Camp with raw rows and none going on, but those of [skip] (the Camp this phone is in), into its recap
     * ([CampRecap.plus]) and deletes its raw rows, one Camp at a time. A Camp with neither a visit nor a recap loses only
     * its moments: its songs and reactions wait for a visit. False when a Camp could not be folded: its rows stay for the
     * next sweep.
     */
    suspend fun foldCamps(skip: Set<String>): Boolean

    /** The Camp [campId]'s recap with its raw rows not folded yet; none for a Camp with neither, null when it cannot be read. */
    suspend fun recapOf(campId: String): CampRecap?

    /**
     * Insights' Camps from [from] (wall-clock millis, inclusive) in one read: the raw rows of the Camps started from then
     * with the reactions and songs from then, and the recaps of the Camps started from then and of each Camp with raw rows
     * started from then (a rejoin), the oldest first. Null when any of it cannot be read.
     */
    suspend fun campHistorySince(from: Long): CampHistory?
}

/** [visit]'s values in PlaysSchema.CAMP_VISIT's order. */
fun campVisitArgs(visit: CampVisit): Array<Any?> =
    arrayOf(visit.campId, visit.startedAt, if (visit.hosted) 1L else 0L, visit.endedAt, visit.lastSeen, visit.togetherMs, visit.host, visit.others.toLong(), visit.inMs)

/** [reaction]'s values in PlaysSchema.CAMP_REACTION's order. */
fun keptReactionArgs(reaction: KeptReaction): Array<Any?> =
    arrayOf(reaction.id, reaction.campId, reaction.at, reaction.emoji, if (reaction.sent) 1L else 0L, reaction.friend, reaction.hash)

/** [song]'s values in PlaysSchema.CAMP_SONG's order. */
fun keptCampSongArgs(song: KeptCampSong): Array<Any?> =
    arrayOf(song.campId, song.at, song.hash, song.song.title, song.song.artist, song.song.album, song.song.durationMs)

/** [recap]'s values in PlaysSchema.CAMP_RECAP's order, the recap itself as JSON. */
fun campRecapArgs(recap: CampRecap): Array<Any?> =
    arrayOf(recap.campId, recap.startedAt, recap.endedAt, if (recap.hosted) 1L else 0L, HuddleJson.json.encodeToString(CampRecap.serializer(), recap))

/** A recap as a row of PlaysSchema.CAMP_RECAPS has it, read leniently: keys it does not know are passed over, one that cannot be read is dropped. */
fun campRecapOf(row: PlayRow): CampRecap? = try {
    row.text("recap")?.let { HuddleJson.json.decodeFromString(CampRecap.serializer(), it) }
} catch (e: SerializationException) {
    null
}

/** [moment]'s values in PlaysSchema.CAMP_MOMENT's order. */
fun keptMomentArgs(moment: KeptMoment): Array<Any?> = arrayOf(moment.campId, moment.at, moment.kind, moment.friend, moment.code, moment.note, moment.hash)

/** A moment as a row of PlaysSchema.CAMP_MOMENTS_OF has it, read leniently: one without its Camp, time or kind is dropped. */
fun keptMomentOf(row: PlayRow): KeptMoment? = KeptMoment(
    campId = row.text("camp_id")?.takeIf(String::isNotEmpty) ?: return null,
    at = row.number("at") ?: return null,
    kind = row.text("kind")?.takeIf(String::isNotEmpty) ?: return null,
    friend = row.text("friend")?.takeIf(String::isNotEmpty),
    code = row.text("code")?.takeIf(String::isNotEmpty),
    note = row.text("note")?.takeIf(String::isNotEmpty),
    hash = row.text("hash")?.takeIf(String::isNotEmpty),
)

/**
 * A Camp as a row of PlaysSchema.CAMP_VISITS has it, with the one friend of that row, read leniently: one without its id
 * or start is dropped, a time below 0 is 0, a last look missing its start. [campVisitsOf] joins a Camp's rows.
 */
fun campVisitOf(row: PlayRow): CampVisit? {
    val campId = row.text("camp_id")?.takeIf(String::isNotEmpty) ?: return null
    val startedAt = row.number("started_at") ?: return null
    return CampVisit(
        campId = campId,
        startedAt = startedAt,
        hosted = (row.number("hosted") ?: 0) != 0L,
        endedAt = row.number("ended_at"),
        lastSeen = row.number("last_seen") ?: startedAt,
        togetherMs = (row.number("together_ms") ?: 0).coerceAtLeast(0),
        friends = row.text("friend")?.takeIf(String::isNotEmpty)?.let { mapOf(it to (row.number("friend_ms") ?: 0).coerceAtLeast(0)) }.orEmpty(),
        host = row.text("host")?.takeIf(String::isNotEmpty),
        others = (row.number("others") ?: 0).coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
        inMs = (row.number("in_ms") ?: 0).coerceAtLeast(0),
    )
}

/** [rows], a row a friend of each Camp ([campVisitOf]), as one Camp each with all its friends, in their order. */
fun campVisitsOf(rows: List<CampVisit>): List<CampVisit> =
    rows.groupBy { it.campId }.values.map { its -> its.first().copy(friends = its.fold(emptyMap()) { all, row -> all + row.friends }) }

/** A reaction as a row of PlaysSchema.CAMP_REACTIONS has it, read leniently: one without its id, Camp, time or emoji is dropped. */
fun keptReactionOf(row: PlayRow): KeptReaction? = KeptReaction(
    id = row.text("id")?.takeIf(String::isNotEmpty) ?: return null,
    campId = row.text("camp_id")?.takeIf(String::isNotEmpty) ?: return null,
    at = row.number("at") ?: return null,
    emoji = row.text("emoji")?.takeIf(String::isNotEmpty) ?: return null,
    sent = (row.number("sent") ?: 0) != 0L,
    friend = row.text("friend")?.takeIf(String::isNotEmpty),
    hash = row.text("hash")?.takeIf(String::isNotEmpty),
)

/** A Camp's song as a row of PlaysSchema.CAMP_SONGS has it, read leniently: one without its Camp, time, hash or title is dropped; a length below 0 is 0. */
fun keptCampSongOf(row: PlayRow): KeptCampSong? = KeptCampSong(
    campId = row.text("camp_id")?.takeIf(String::isNotEmpty) ?: return null,
    at = row.number("at") ?: return null,
    hash = row.text("hash")?.takeIf(String::isNotEmpty) ?: return null,
    song = CardSong(row.text("title")?.takeIf(String::isNotEmpty) ?: return null, row.text("artist"), row.text("album"), (row.number("duration_ms") ?: 0).coerceAtLeast(0)),
)

/**
 * What the Camp log takes from one look at the Camp ([CampView]) and you and your friends ([huddle]): the Camp this phone
 * is in ([campId]: listening, stepped out or hosting; a join not answered yet is not in), whether it [hosts] it, the
 * friends in it with this phone ([together], by friend id), and the song it plays with this phone ([hash], [song]). With
 * this phone stepped out, or a host away, no one is together and nothing plays here; a host away leaves the others
 * together. A member is known by who they are ([CampMember.self]) among your friends; one who is no friend of yours is
 * left out of [together] and counted in [others]. A member's [host] is the friend who hosts (KJB 4.5), while they are a friend.
 */
data class CampSeen(val campId: String, val hosts: Boolean, val together: Set<String>, val hash: String?, val song: CardSong?, val host: String? = null, val others: Int = 0)

/** [view] as the Camp log takes it ([CampSeen]); none out of a Camp. */
fun campSeenOf(view: CampView, huddle: HuddleState): CampSeen? {
    val campId = view.campId?.takeIf { view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT || view.phase == CampPhase.HOSTING } ?: return null
    val here = view.phase == CampPhase.LISTENING || view.phase == CampPhase.HOSTING && view.away == null
    val friends = huddle.friends.filter { it.self != null }.associateBy({ it.self }, { it.id })
    val members = view.state?.members.orEmpty().filter { it.state == CampMemberState.LISTENING }.mapNotNull { friends[it.self] }
    val hostId = view.hostId?.takeIf { id -> view.phase != CampPhase.HOSTING && huddle.friends.any { it.id == id } }
    val host = hostId?.takeIf { !view.hostAway }
    val playing = view.state?.takeIf { here }
    val others = view.state?.members.orEmpty().count { it.self != huddle.self && it.self !in friends }
    return CampSeen(campId, view.phase == CampPhase.HOSTING, if (here) (members + listOfNotNull(host)).toSet() else emptySet(), playing?.hash, playing?.song, hostId, others)
}

/**
 * Keeps the Camp log ([log]) of the Camp this phone is in, from its [views] (Camp.view) and [reactions] (Camp.reactions:
 * this phone's own and those it hears), with you and your friends ([huddle]) to tell who is who. Each change of what the
 * log takes ([campSeenOf]) is a look, and while in a Camp one every [LOOK_MS]: the time since the last look goes to the
 * Camp and each friend in it then, a Camp left ends at the look that finds it gone, and a song is kept as it starts: once,
 * never again for stepping out, the host away or a rejoin while it plays on. A reaction is kept with the song playing as
 * it came. First, a Camp a crash or a kill left going ends at its last look. Writes go one
 * at a time, in order, off the flows ([InteractionLog]'s way), so a reaction never waits on plays.db. Each Camp ended is
 * folded into its recap ([CampLog.foldCamps], KJB 4.5): as the watch starts, as this phone's Camp ends here and
 * [FOLD_AGAIN_MS] later, never the Camp this phone is in or joining.
 *
 * On iPhone a look overdue by [resumeGapMs] ([Camp.resumeGapMs]) means a freeze since the look before, which counts as a kill
 * does: no time since that look is kept, so up to [LOOK_MS] of the Camp from before it goes too, while a freeze that leaves
 * the next look less late counts as time in the Camp, at most [LOOK_MS] and [resumeGapMs]. Till the Camp is known to go on
 * ([CampView.thawing], once its own [gapCheck] saw the freeze) it may have ended in it: its end, whoever makes it, a host's
 * End and a Leave too, is the look before, of several freezes the first one's, and no new song is kept. Once it goes on, the
 * time since the first look back counts. Null on Android.
 */
fun watchCamp(views: Flow<CampView>, reactions: Flow<CampReaction>, huddle: Flow<HuddleState>, log: CampLog, scope: CoroutineScope, resumeGapMs: Long?, gapCheck: suspend () -> Unit, clock: () -> Long) {
    val work = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    var seen: CampSeen? = null
    var kept: KeptCampSong? = null
    var lookedAt = 0L
    var countedAt = 0L
    var startedAt = 0L
    // The look before a freeze, while the Camp may have ended in it.
    var before: Long? = null
    val fold: suspend () -> Unit = {
        // The newest view's Camp too: one joining, or one a look has not found yet, is not in seen.
        val skip = setOfNotNull(seen?.campId, views.first().takeIf { it.phase == CampPhase.JOINING || it.phase == CampPhase.LISTENING || it.phase == CampPhase.STEPPED_OUT || it.phase == CampPhase.HOSTING }?.campId)
        // A Camp folded logs the song playing again on a rejoin, which its recap joins to the play it has.
        if (log.foldCamps(skip) && kept?.campId !in skip) kept = null
    }
    scope.launch {
        log.closeCamps()
        fold()
        for (job in work) job()
    }
    scope.launch {
        reactions.collect { reaction ->
            val now = clock()
            work.trySend {
                val camp = seen ?: return@trySend
                val state = huddle.first()
                val sent = reaction.self != null && reaction.self == state.self
                val friend = state.friends.firstOrNull { !sent && it.self != null && it.self == reaction.self }?.id
                log.keepReaction(KeptReaction(reaction.id, camp.campId, now, reaction.emoji, sent, friend, camp.hash))
            }
        }
    }
    scope.launch {
        combine(views, huddle) { view, state -> campSeenOf(view, state) to view.thawing }.distinctUntilChanged().collectLatest { (next, told) ->
            while (true) {
                // This look may come before the Camp's own check, each second, has seen the freeze.
                val thawing = told || resumeGapMs != null && run {
                    gapCheck()
                    views.first().thawing
                }
                val now = clock()
                work.trySend {
                    // A friend let go since this look was taken, and maybe forgotten since, is not written back.
                    val friends = huddle.first().friends.mapTo(HashSet()) { it.id }
                    val last = seen
                    val frozen = last != null && resumeGapMs != null && now - lookedAt >= LOOK_MS + resumeGapMs
                    before = if (thawing) before ?: lookedAt.takeIf { frozen } else null
                    val same = last != null && next?.campId == last.campId
                    val endedBefore = before?.takeIf { !same }
                    val waits = same && before != null && !frozen
                    val ms = if (frozen || waits || endedBefore != null) 0 else (now - countedAt).coerceAtLeast(0)
                    // The time since the last look was with the friends in then; a Camp gone ends now, or where a freeze it may have ended in began.
                    if (last != null && !same) {
                        val end = endedBefore ?: now
                        log.keepCamp(CampVisit(last.campId, startedAt, last.hosts, end, end, if (last.together.isEmpty()) 0 else ms, last.together.filter(friends::contains).associateWith { ms }, last.host?.takeIf(friends::contains), last.others, inMs = ms))
                        work.trySend(fold)
                        scope.launch {
                            delay(FOLD_AGAIN_MS)
                            work.trySend(fold)
                        }
                    }
                    if (next != null) {
                        if (!same) {
                            startedAt = now
                            before = null
                        }
                        val with = last?.together?.takeIf { same }.orEmpty()
                        log.keepCamp(CampVisit(next.campId, startedAt, next.hosts, null, before ?: now, if (with.isEmpty()) 0 else ms, with.filter(friends::contains).associateWith { ms }, next.host?.takeIf(friends::contains), next.others, inMs = if (same) ms else 0))
                        if (before == null && next.hash != null && next.song != null && (next.campId != kept?.campId || next.hash != kept?.hash)) {
                            kept = KeptCampSong(next.campId, now, next.hash, next.song).also { log.keepCampSong(it) }
                        }
                    }
                    seen = next
                    lookedAt = now
                    if (!waits) countedAt = now
                }
                if (next == null) break
                delay(LOOK_MS)
            }
        }
    }
}

/** A sweep runs again this long after a Camp ends here, for a closing line that comes after the end. */
const val FOLD_AGAIN_MS: Long = 10_000

/** While in a Camp the log looks at it this often: a crash or a kill loses at most this much of it. */
const val LOOK_MS: Long = 60_000

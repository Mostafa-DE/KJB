package app.lyrify.huddle

import app.lyrify.stats.PlayRow
import app.lyrify.stats.PlaysSchema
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

// The Camp log (KJB 4.4, ci1): what Insights' Camp card counts, kept in plays.db beside Huddle's history ([PlaysSchema]
// version 10) and written by watching the Camp from outside (Camp.view and Camp.reactions, as the Camp screen reads
// them), so huddle/Camp.kt has no part in it. On the phone only: nothing of it is sent, and it is in no backup.

/**
 * A Camp this phone was in, by its [campId] (a rejoin after Leave is the same Camp): when it [startedAt] here, whether this
 * phone [hosted] it (started it; one handed to it was joined), when it ended here ([endedAt]; none while it goes on, the
 * last look after a crash or a kill), the [lastSeen] look, the time a friend was in it with this phone ([togetherMs]),
 * and each friend's time in it with this phone ([friends], by friend id). Written again as it goes ([CampLog.keepCamp]),
 * its times are added to those kept.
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
 * [YOU] for this phone, none for a member who is no friend of yours), its [code] (a goodbye, a celebration, a closing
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

/** A dedication [from] one to another ([to]), each a friend id or [YOU], of the song [hash], with its [note], and whether it was [thanked]. */
@Serializable
data class RecapDedication(val from: String, val to: String, val hash: String?, val note: String?, val thanked: Boolean = false)

/** A friend's goodbye: their [friend] id and the [bye] they left with. */
@Serializable
data class RecapGoodbye(val friend: String, val bye: String)

/**
 * All a Camp leaves once it ends (KJB 4.5): its raw rows folded into one ([plus]), kept as JSON in `camp_recaps`. Each
 * Insights Camp card input as [CampVisit] and the rows have it: when it [startedAt] and [endedAt] here (none while it goes
 * on), whether this phone [hosted] it, its [host] (a friend id), the time together and each friend's, the [others] in it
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
     * its times added up to its length.
     */
    operator fun plus(rows: CampHistory): CampRecap = this
}

/** Each Camp of [history] once, as one recap: its recap with its raw rows ([CampRecap.plus]), or its raw rows alone; moments of no Camp kept are left out. */
internal fun campRecapsOf(history: CampHistory): List<CampRecap> = emptyList()

/** [KeptMoment.friend] for this phone itself. */
const val YOU: String = "you"

/** The Camp log in plays.db ([SqlHuddleLog], Huddle's history's own helper). Never throws: a write that fails is false, a read that fails null. */
interface CampLog {
    /** Writes [visit] as it stands now, adding its times to those of the same Camp ([PlaysSchema.CAMP_VISIT]); all in one go or none. */
    suspend fun keepCamp(visit: CampVisit): Boolean

    /** Keeps [reaction] once, by its id. */
    suspend fun keepReaction(reaction: KeptReaction): Boolean

    /** Keeps [song] once, by its Camp and time. */
    suspend fun keepCampSong(song: KeptCampSong): Boolean

    /** The Camps still going when the app last stopped (a crash, a kill) end at their last look. */
    suspend fun closeCamps(): Boolean

    /** The Camps started from [from] (wall-clock millis, inclusive), and the reactions and songs from then. */
    suspend fun campsSince(from: Long): CampHistory?

    /** Keeps [moment] (KJB 4.5) for its Camp's recap. */
    suspend fun keepMoment(moment: KeptMoment): Boolean

    /**
     * Folds each Camp with raw rows and none going on, but those of [skip] (the Camp this phone is in), into its recap
     * ([CampRecap.plus]) and deletes its raw rows, one Camp at a time; moments of a Camp with neither are deleted. False
     * when a Camp could not be folded: its rows stay for the next sweep.
     */
    suspend fun foldCamps(skip: Set<String>): Boolean

    /** The Camp [campId]'s recap with its raw rows not folded yet; none for a Camp with neither, null when it cannot be read. */
    suspend fun recapOf(campId: String): CampRecap?

    /** The recaps of the Camps started from [from], and of each Camp with raw rows started from then (a rejoin), the oldest first. */
    suspend fun recapsSince(from: Long): List<CampRecap>?
}

/** [visit]'s values in [PlaysSchema.CAMP_VISIT]'s order. */
internal fun campVisitArgs(visit: CampVisit): Array<Any?> =
    arrayOf(visit.campId, visit.startedAt, if (visit.hosted) 1L else 0L, visit.endedAt, visit.lastSeen, visit.togetherMs)

/** [reaction]'s values in [PlaysSchema.CAMP_REACTION]'s order. */
internal fun keptReactionArgs(reaction: KeptReaction): Array<Any?> =
    arrayOf(reaction.id, reaction.campId, reaction.at, reaction.emoji, if (reaction.sent) 1L else 0L, reaction.friend, reaction.hash)

/** [song]'s values in [PlaysSchema.CAMP_SONG]'s order. */
internal fun keptCampSongArgs(song: KeptCampSong): Array<Any?> =
    arrayOf(song.campId, song.at, song.hash, song.song.title, song.song.artist, song.song.album, song.song.durationMs)

/** [recap]'s values in [PlaysSchema.CAMP_RECAP]'s order, the recap itself as JSON. */
internal fun campRecapArgs(recap: CampRecap): Array<Any?> = emptyArray()

/** A recap as a row of [PlaysSchema.CAMP_RECAPS] has it, read leniently: keys it does not know are passed over, one that cannot be read is dropped. */
internal fun campRecapOf(row: PlayRow): CampRecap? = null

/**
 * A Camp as a row of [PlaysSchema.CAMP_VISITS] has it, with the one friend of that row, read leniently: one without its id
 * or start is dropped, a time below 0 is 0, a last look missing its start. [campVisitsOf] joins a Camp's rows.
 */
internal fun campVisitOf(row: PlayRow): CampVisit? {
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
    )
}

/** [rows], a row a friend of each Camp ([campVisitOf]), as one Camp each with all its friends, in their order. */
internal fun campVisitsOf(rows: List<CampVisit>): List<CampVisit> =
    rows.groupBy { it.campId }.values.map { its -> its.first().copy(friends = its.fold(emptyMap()) { all, row -> all + row.friends }) }

/** A reaction as a row of [PlaysSchema.CAMP_REACTIONS] has it, read leniently: one without its id, Camp, time or emoji is dropped. */
internal fun keptReactionOf(row: PlayRow): KeptReaction? = KeptReaction(
    id = row.text("id")?.takeIf(String::isNotEmpty) ?: return null,
    campId = row.text("camp_id")?.takeIf(String::isNotEmpty) ?: return null,
    at = row.number("at") ?: return null,
    emoji = row.text("emoji")?.takeIf(String::isNotEmpty) ?: return null,
    sent = (row.number("sent") ?: 0) != 0L,
    friend = row.text("friend")?.takeIf(String::isNotEmpty),
    hash = row.text("hash")?.takeIf(String::isNotEmpty),
)

/** A Camp's song as a row of [PlaysSchema.CAMP_SONGS] has it, read leniently: one without its Camp, time, hash or title is dropped; a length below 0 is 0. */
internal fun keptCampSongOf(row: PlayRow): KeptCampSong? = KeptCampSong(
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
 * left out.
 */
internal data class CampSeen(val campId: String, val hosts: Boolean, val together: Set<String>, val hash: String?, val song: CardSong?)

/** [view] as the Camp log takes it ([CampSeen]); none out of a Camp. */
internal fun campSeenOf(view: CampView, huddle: HuddleState): CampSeen? {
    val campId = view.campId?.takeIf { view.phase == CampPhase.LISTENING || view.phase == CampPhase.STEPPED_OUT || view.phase == CampPhase.HOSTING } ?: return null
    val here = view.phase == CampPhase.LISTENING || view.phase == CampPhase.HOSTING && view.away == null
    val friends = huddle.friends.filter { it.self != null }.associateBy({ it.self }, { it.id })
    val members = view.state?.members.orEmpty().filter { it.state == CampMemberState.LISTENING }.mapNotNull { friends[it.self] }
    val host = view.hostId?.takeIf { view.phase != CampPhase.HOSTING && !view.hostAway }
    val playing = view.state?.takeIf { here }
    return CampSeen(campId, view.phase == CampPhase.HOSTING, if (here) (members + listOfNotNull(host)).toSet() else emptySet(), playing?.hash, playing?.song)
}

/**
 * Keeps the Camp log ([log]) of the Camp this phone is in, from its [views] (Camp.view) and [reactions] (Camp.reactions:
 * this phone's own and those it hears), with you and your friends ([huddle]) to tell who is who. Each change of what the
 * log takes ([campSeenOf]) is a look, and while in a Camp one every [LOOK_MS]: the time since the last look goes to the
 * Camp and each friend in it then, a Camp left ends at the look that finds it gone, and a song is kept as it starts: once,
 * never again for stepping out, the host away or a rejoin while it plays on. A reaction is kept with the song playing as
 * it came. First, a Camp a crash or a kill left going ends at its last look. Writes go one
 * at a time, in order, off the flows ([InteractionLog]'s way), so a reaction never waits on plays.db.
 */
fun watchCamp(views: Flow<CampView>, reactions: Flow<CampReaction>, huddle: Flow<HuddleState>, log: CampLog, scope: CoroutineScope, clock: () -> Long = System::currentTimeMillis) {
    val work = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    var seen: CampSeen? = null
    var kept: KeptCampSong? = null
    var lookedAt = 0L
    var startedAt = 0L
    scope.launch {
        log.closeCamps()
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
        combine(views, huddle, ::campSeenOf).distinctUntilChanged().collectLatest { next ->
            while (true) {
                val now = clock()
                work.trySend {
                    val last = seen
                    val ms = (now - lookedAt).coerceAtLeast(0)
                    val same = last != null && next?.campId == last.campId
                    // The time since the last look was with the friends in then; a Camp gone ends now.
                    if (last != null && !same) log.keepCamp(CampVisit(last.campId, startedAt, last.hosts, now, now, if (last.together.isEmpty()) 0 else ms, last.together.associateWith { ms }))
                    if (next != null) {
                        if (!same) startedAt = now
                        val with = last?.together?.takeIf { same }.orEmpty()
                        log.keepCamp(CampVisit(next.campId, startedAt, next.hosts, null, now, if (with.isEmpty()) 0 else ms, with.associateWith { ms }))
                        if (next.hash != null && next.song != null && (next.campId != kept?.campId || next.hash != kept?.hash)) {
                            kept = KeptCampSong(next.campId, now, next.hash, next.song).also { log.keepCampSong(it) }
                        }
                    }
                    seen = next
                    lookedAt = now
                }
                if (next == null) break
                delay(LOOK_MS)
            }
        }
    }
}

/** A sweep runs again this long after a Camp ends here, for a closing line that comes after the end. */
internal const val FOLD_AGAIN_MS: Long = 10_000

/** While in a Camp the log looks at it this often: a crash or a kill loses at most this much of it. */
internal const val LOOK_MS: Long = 60_000

@file:OptIn(ExperimentalAtomicApi::class)

package app.lyrify.huddle

import app.lyrify.ConcurrentMap
import app.lyrify.SecureRandom
import app.lyrify.SnapshotList
import app.lyrify.player.CoverFound
import app.lyrify.suggestions.FriendsSource
import app.lyrify.suggestions.FriendPlay as SuggestionsPlay
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndIncrement
import kotlin.concurrent.atomics.incrementAndFetch

/** What [Huddle.restore] brought back: how many [friends] the backup holds, and how many of its past Camps are past the limit and left out. */
data class BroughtBack(val friends: Int, val campsLeftOut: Int = 0)

/**
 * Huddle (plan part 3, 3b): friends by invite, cards and plays through the server's mailboxes, all sealed on the phone.
 *
 * - Cards go after [UNDO_MS] (the toast's Undo), plays at once from the player (screen off or not), each sealed with
 *   the friend's key for their mailbox; what cannot go waits in [HuddleState.outbox] and goes at the next [sync], a play
 *   within a day only. A card or a play without an answer is tried again after each of [RETRY_MS]'s waits, one set of
 *   tries at a time, started over for one that joined them.
 * - What your player does now ([listening]) goes to each friend at once, never stored, a song's cover once it kept playing
 *   [COVER_AFTER_MS]: one without an answer goes again after each of [NOW_RETRY_MS]'s waits while it is the newest.
 *   Friends' nows are kept in memory only ([HuddleState.live]); each friend's mailbox is read on from where this run of
 *   KJB got to ([readTo]).
 * - A play or a now goes only to friends you share plays with ([Friend.sharePlays], on from the join), never while you
 *   listen privately.
 * - Names are one per friend list: a newcomer whose name another friend goes by shows under a stand-in ([Friend.taken])
 *   and is asked for another through a [Message.Profile], the message that also carries each new name of yours.
 * - [sync] asks the server only when there is something to ask: invites waiting for a join, friends' mailboxes, the outbox,
 *   each whatever the others answered. Each message is read once ([Friend.seen]) and acknowledged so the server deletes it.
 * - [syncWhileInFront]: when KJB comes to the front (or a Camp is live), then one inbox read always held ([WAIT_MS]), the
 *   next asked as soon as one answers, through the live link ([HuddleSocket]) while it is open, else HTTP; after a sync
 *   without an answer, after each of [RETRY_MS]'s waits, then hourly. Nothing while KJB is not in front.
 * - From KJB 4.2: a Camp's states and signals go to a friend at once ([post]), and what friends send of them, with cards
 *   that carry a song's file, goes to the parts plugged in ([plug], [HuddleFeatures]). A card, a Camp invite and a RESEND
 *   wake the friend's phone ([Friend.push]); your profile tells friends your wake-up address ([setPush]) and what this
 *   KJB speaks ([Messages.LEVEL]).
 * - The history stays on the phone (user 2026-11-23, the server keeps a message only till it is acknowledged or too old):
 *   every card both ways, for good, and friends' plays of [PLAYS_KEPT_MS], in plays.db ([HuddleLog]); huddle.json keeps
 *   each friend's latest play.
 *   A friend who leaves (their goodbye, or removed) is a past friend ([HuddleState.past]): their keys and mailboxes go,
 *   nothing of theirs is read again, their plays reach no Suggestions, and the history stays until [deleteHistory].
 *
 * Nothing here logs a name, a title, a note, a key or a mailbox: a step that did not go logs a reason code. One sync step
 * or send at a time; a held inbox read waits outside that, and your nows go one at a time apart from it.
 */
class Huddle(
    private val storage: HuddleStorage,
    private val server: HuddleServer,
    /** The host new invite links name: Huddle's address. */
    private val host: String,
    /** The hosts KJB opens invite links of (AndroidManifest.xml). */
    private val hosts: List<String>,
    private val clock: () -> Long,
    private val random: SecureRandom,
    private val scope: CoroutineScope,
    /** Every card both ways and friends' plays of the last year, in plays.db: read through [moved]. */
    private val history: HuddleLog,
    private val log: (String) -> Unit = {},
    /** The server's live link while KJB is in front ([syncWhileInFront]); none: HTTP only. */
    private val socket: HuddleSocket? = null,
    /** The open Camp this phone is in ([Camp.openCampId]), read for each now (cj1); none: no Camp. */
    private val openCamp: () -> String? = { null },
    /** Your photo and friends' (4.3, av1): told in your profile, kept as friends' profiles bring theirs. */
    val photos: HuddlePhotos,
    /** Whether a photo opens as a picture on this phone: one that does not is kept as none. */
    private val opens: (NowCover) -> Boolean,
    /** The message an opened box holds; one it throws an [IllegalArgumentException] on counts as one that does not open. */
    private val decode: (ByteArray) -> Message? = Messages::decode,
    /** Whether this phone counts plays: a friend's card is not played yet till one of its song counts; without, each comes as played. */
    private val countsPlays: Boolean = true,
) {
    /** Friends' newest nows, by friend id: in memory only. */
    private val live = MutableStateFlow<Map<String, Message.Now>>(emptyMap())

    /** When this phone first saw each friend start playing, by friend id ([HuddleState.playingSince]): in memory only. */
    private val since = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * When each friend last played, as the nows read tell it ([Friend.lastPlayed]), by friend id: huddle.json gets it only
     * once they stop ([fetch]), never at each heartbeat.
     */
    private val played = MutableStateFlow<Map<String, Long>>(emptyMap())

    /**
     * What Huddle keeps, with friends' nows, when they began playing and when they last played from memory
     * ([HuddleState.live], [HuddleState.playingSince], [Friend.lastPlayed]).
     */
    val state: Flow<HuddleState> = combine(storage.state, live, since, played) { kept, nows, starts, last ->
        kept.copy(friends = kept.friends.map { friend -> last[friend.id]?.let { friend.copy(lastPlayed = it) } ?: friend }, live = nows, playingSince = starts)
    }

    private val _cardsWritten = MutableStateFlow(0)

    /** Cards kept in the history or opened, counted: what shows cards reads them again. */
    val cardsWritten: StateFlow<Int> = _cardsWritten.asStateFlow()

    private val _playsWritten = MutableStateFlow(0)

    /** Friends' plays kept in the history, counted: "What <name> played" reads them again. */
    val playsWritten: StateFlow<Int> = _playsWritten.asStateFlow()

    /**
     * The newest cards friends sent ([INBOX_MAX]), read again as cards are kept or opened: the page's Sent to you, its
     * badges and the start screen's card.
     */
    val inbox: Flow<List<Received>> = cardsWritten.map { received(0, INBOX_MAX).orEmpty() }

    /** Whether what huddle.json kept before the history ([moved]) is in it. */
    @Volatile
    private var inHistory = false
    private val moving = Mutex()

    private val one = Mutex()

    /**
     * Friend requests in a Camp (F2), taken before [one] and never inside it: [requestFriend], [accept]'s guard and the
     * take-backs ([cancelRequest], [endRequests]), so an accept of a member's code goes only once no request of yours to
     * them is left (R-CROSS).
     */
    private val requests = Mutex()

    /** Your nows told so far ([listening]): one goes only while it is the newest. */
    private val nows = AtomicLong(0)

    /** One now made at a time, in the order told ([shown], [songCover]); each friend's sends wait on [nowSends] only. */
    private val nowLock = Mutex()

    /**
     * By friend id: one now at a time to each friend, so their server keeps the newest, and one friend's slow send holds
     * back only that friend's next now (council c2 round 2).
     */
    private val nowSends = ConcurrentMap<String, Mutex>()

    /** The newest now made ([listening]), sent or not: when this playing began and last stopped. Under [nowLock]. */
    private var shown: Message.Now? = null

    /**
     * By friend id: the song their KJB may still show from you, the last now handed to the server for them, `at` then. A
     * stop takes it back when there is none of yours to share. Under their lock in [nowSends]. In memory only: after a
     * restart nothing is taken back, and their KJB lets it go by itself ([playsAt], [pausedAt]).
     */
    private val handed = ConcurrentMap<String, Message.Now>()

    /**
     * The song your nows play and its cover's read, started once the song kept playing [COVER_AFTER_MS] ([listening]): a
     * read of none once a now carried it to every friend it was for, so the song's next nows carry none. None for another song; after
     * a stop, so the song playing again brings it again; and after a read that found nothing now, so it is read again.
     * Under [nowLock].
     */
    private var songCover: Pair<CardSong, Deferred<CoverFound<ByteArray>?>>? = null

    /**
     * Each friend's mailbox as far as this run of KJB read it, by box: its last seq. A read asks only what came after, so
     * a friend's now (on the server until a newer one) answers a held read once; KJB started again reads all that waits.
     */
    private val readTo = ConcurrentMap<String, Long>()

    /**
     * One [fetch] at a time, from its read to its keep: the linger keep, a held read that outlived the front and a wake
     * sync each read from where the one before kept, so an older now never goes back over a newer one (council c2 round 3,
     * Grok). A held read waits [WAIT_MS] at most, so one behind it waits no longer.
     */
    private val reading = Mutex()

    /** The sync [syncWhileInFront] runs, its inbox read held: KJB back in front waits for it, never holding a second. */
    @Volatile
    private var holding: Job? = null

    /** When a sync with a held read last asked about the invites ([sync]): at most every [FAST_MS]. Under [one]. */
    private var invitesAsked = 0L

    /** The parts of 4.2 plugged in ([plug]): each gets friends' Camp states and signals and song files' cards. */
    private val plugged = SnapshotList<HuddleFeatures>()

    /**
     * How many hold reads open ([syncWhileInFront]: KJB in front, a live Camp), and the one loop they share, under
     * [fronts]' own lock.
     */
    private val fronts = SynchronizedObject()
    private var holders = 0
    private var frontLoop: Job? = null

    /** The links of the invite tickets shown in this run ([ticketLink]), by the ticket's id. */
    private val tickets = ConcurrentMap<String, String>()

    /**
     * Cards and plays without an answer whose tries ([tryAgain]) are under way: the first one's job tries for them all; 0
     * for none.
     */
    private val waiting = AtomicInt(0)

    init {
        // A play the live link took after KJB left is kept as it comes, by the read a sync makes (by HTTP then, with what the
        // socket took: [HuddleSocket.waiting]): an older server let it go as it pushed it (council c2 round 2, Grok).
        socket?.let { link -> scope.launch { link.lingered.collect { if (it > 0) fetch(0) } } }
    }

    /**
     * Sets your name as friends see it; false when nothing is left of [name] ([Invites.cleanName]). A new one goes to
     * every friend ([Message.Profile]), and nobody is waiting for another any more: a friend whose list it is taken in
     * says so again.
     */
    suspend fun setName(name: String): Boolean {
        val clean = Invites.cleanName(name) ?: return false
        val now = clock()
        photos.load()
        var changed = false
        val kept = storage.change { state ->
            changed = clean != state.name
            if (!changed) {
                state
            } else {
                state.copy(name = clean, friends = state.friends.map { it.copy(asksNewName = false) }).toldEveryFriend(now)
            }
        }
        if (kept && changed) flush()
        return kept
    }

    /**
     * A new invite's link, with [card] in it when it fits ([LINK_CARD_MAX_BYTES]), else sent once a friend joins. The
     * server gets the invite's slot first, so a friend can accept it. With [forSelf], a friend request in the Camp [campId]
     * (F2): only that member's accept makes a friend ([accepted]), and it ends with the Camp stay ([endRequests]).
     */
    suspend fun invite(card: Card?, forSelf: String? = null, campId: String? = null): Invited {
        val name = now().name ?: return Invited.NoName
        val self = self() ?: return Invited.NoAnswer
        val pair = HuddleCrypto.keyPair(random)
        val token = ByteArray(Invites.TOKEN_BYTES).also(random::nextBytes)
        val inLink = card?.takeIf { Messages.cardJson(it).toString().encodeToByteArray().size <= LINK_CARD_MAX_BYTES }
        val pending = PendingInvite(HuddleCrypto.encode(pair.public), HuddleCrypto.encode(pair.private), HuddleCrypto.encode(token), newId(OWNER_ID_BYTES), clock(), card.takeIf { inLink == null }, inLink, forSelf, campId)
        if (!server.createInvite(Invites.joinId(token, pair.public), pending.owner)) return Invited.NoAnswer
        // The link tells what this KJB speaks: with no friend yet, every friend knows it from their invite or join on.
        // Past the newest INVITES_MAX, the oldest go at the next sync ([joins]), once the server says nobody joined them.
        if (!storage.change { it.copy(invites = it.invites + pending, level = if (it.friends.isEmpty()) Messages.LEVEL else it.level) }) {
            server.deleteInvite(pending.owner)
            return Invited.NoAnswer
        }
        return Invited.Link(Invites.link(host, Invite(pair.public, token, name, inLink, self, Messages.LEVEL), random))
    }

    /**
     * The link of the invite ticket [ticket] (the sheet's own id, kept across a turn of the phone): made with [card] at the
     * first Share or Copy ([invite]), the same link after, so one ticket is one seat. Kept in memory only: the link opens a
     * friendship, so it is never in saved state or on disk.
     */
    suspend fun ticketLink(ticket: String, card: Card?): Invited =
        tickets[ticket]?.let(Invited::Link) ?: invite(card).also { if (it is Invited.Link) tickets[ticket] = it.text }

    /** The invite in [text] (a link on Huddle's hosts, or a pasted code); null for anything else. */
    fun parse(text: String): Invite? = Invites.parse(text, hosts)

    /**
     * Joins [invite]: the inviter becomes your friend, and the song in it waits in your inbox. Needs the server's answer.
     * The join ([PendingJoin]) is kept before its accept goes, one per invite (two taps at once send the one kept first),
     * and sent again as it was when the answer was lost or the friend could not be written, so the server knows it and both
     * phones keep the same keys. Sent again and gone from the server: within [INVITE_KEPT_MS] of the join the server still
     * answers an accept it kept as joined (huddle-server/API.md), so the first never landed and nobody is added; past
     * that, it most likely reached the inviter and the server let the used invite go: this phone joins too. A Camp's
     * friend request's [code] (F2) makes it a Camp join: sent again at each sync until the server answers ([joins]), gone
     * ends it whenever, and it is never one of the oldest let go. A request of yours to the inviter is taken back first
     * (R-CROSS): theirs accepted makes you friends already, and with no answer nothing is sent.
     */
    suspend fun accept(invite: Invite, code: String? = null): Accepted {
        requests.withLock {
            invite.self?.let { inviter ->
                when (val ended = one.withLock { cancelRequestNow { it.forSelf == inviter } }) {
                    is Cancelled.Joined -> return Accepted.Already(ended.friend)
                    Cancelled.NoAnswer -> return Accepted.NoAnswer
                    Cancelled.Done -> Unit
                }
            }
            val state = now()
            val joinId = Invites.joinId(invite.token, invite.publicKey)
            state.friendBy(invite)?.let { return Accepted.Already(it) }
            if (state.invites.any { it.token == HuddleCrypto.encode(invite.token) }) return Accepted.Own
            val name = state.name ?: return Accepted.NoName
            val earlier = state.joins.firstOrNull { it.joinId == joinId }
            val join = earlier ?: run {
                val self = self() ?: return Accepted.NoAnswer
                // A parsed invite's key is a point of the curve (Invites.parse), so this joins; one that is not cannot be joined by anyone.
                val joining = Invites.join(invite, name, self, random) ?: return Accepted.Taken
                val keys = joining.keys
                val made = PendingJoin(joinId, HuddleCrypto.encode(joining.publicKey + joining.hello), keys.outBox, keys.inBox, HuddleCrypto.encode(keys.outKey), HuddleCrypto.encode(keys.inKey), invite.name, invite.card, invite.self, invite.level, clock(), code)
                // A second tap read no join before the first kept one: it sends the first's (council c2, Grok).
                var kept = made
                if (!storage.change { state -> state.joins.firstOrNull { it.joinId == joinId }?.let { stored -> state.also { kept = stored } } ?: state.copy(joins = (state.joins + made).let { joins -> joins - joins.filter { it.code == null }.dropLast(JOINS_MAX).toSet() }).also { kept = made } }) return Accepted.NoAnswer
                kept
            }
            when (server.acceptInvite(joinId, join.data)) {
                JoinAnswer.NO_ANSWER -> return Accepted.NoAnswer
                JoinAnswer.TAKEN -> {
                    endJoin(join)
                    return Accepted.Taken
                }
                JoinAnswer.USED -> {
                    endJoin(join)
                    return Accepted.Used
                }
                JoinAnswer.GONE -> if (join.code != null || clock() - join.madeAt <= INVITE_KEPT_MS) {
                    endJoin(join)
                    return Accepted.Expired
                }
                JoinAnswer.JOINED -> Unit
            }
            return joined(join)
        }
    }

    /**
     * Your friend request to the Camp member [forSelf] in the Camp [campId] (F2): a [Invited.Link] whose text is its code,
     * the link's part after `#`. None to a friend, while your accept of theirs waits for the server, or while one of yours
     * to them is still open, ended or not (R-CROSS); [Invited.Full] while [Camp.REQUESTS_MAX] are; else as [invite]
     * answers. One made takes them off your stop list.
     */
    suspend fun requestFriend(forSelf: String, campId: String): Invited? = requests.withLock {
        val state = now()
        if (state.friends.any { it.self == forSelf } || state.joins.any { it.self == forSelf } || state.invites.any { it.forSelf == forSelf }) return@withLock null
        if (state.invites.count { it.forSelf != null } >= Camp.REQUESTS_MAX) return@withLock Invited.Full
        val made = invite(null, forSelf, campId)
        if (made !is Invited.Link) return@withLock made
        if (forSelf in now().stopped) stopRequests(forSelf, on = false)
        Invited.Link(made.text.substringAfter('#'))
    }

    /**
     * The [join] the server took ([accept], or a Camp join sent again at a sync, [joins]): the inviter is added with the
     * song that came with the invite, in the write that lets the join go; one a friend already (a second tap, or the join
     * read twice) is not added again.
     */
    private suspend fun joined(join: PendingJoin): Accepted {
        val now = clock()
        photos.load()
        var friend = friendOf(join.name, join.outBox, join.inBox, join.outKey, join.inKey, join.joinId).copy(self = join.self, level = join.level)
        val card = join.card?.let { Received(newId(MESSAGE_ID_BYTES), friend.id, now, it, played = !countsPlays) }
        var asked = false
        // The same join answered twice (a second tap, the sheet again after a turn of the phone): one friend.
        var already: Friend? = null
        val kept = storage.change { state ->
            already = state.friends.firstOrNull { it.joinId == join.joinId || (join.self != null && it.self == join.self) }
            if (already != null) return@change state.copy(joins = state.joins.filterNot { it.joinId == join.joinId })
            // The inviter is the newcomer to this phone's list: a name taken here is asked for again, as on theirs, and this
            // phone's wake-up address and photo are told.
            friend = newcomer(friend, state.friends)
            val ask = if (friend.taken != null || state.push != null || shows(friend) != null) profile(friend, state, now) else null
            asked = ask != null
            state.copy(
                friends = state.friends + friend,
                inbox = listOfNotNull(card) + state.inbox,
                joins = state.joins.filterNot { it.joinId == join.joinId },
                outbox = state.outbox + listOfNotNull(ask),
                // The join told the inviter what this KJB speaks: with no other friend, every friend knows it.
                level = if (state.friends.isEmpty()) Messages.LEVEL else state.level,
            )
        }
        already?.let { return if (kept) Accepted.Already(it) else Accepted.NoAnswer }
        if (kept && card != null) {
            // Written with the friend, so neither is kept without the other: into the history now, or at its next read.
            moving.withLock { inHistory = false }
            moved()
        }
        if (kept && asked) scope.launch { flush() }
        return if (kept) Accepted.Joined(friend, card?.id) else Accepted.NoAnswer
    }

    /**
     * Sends [card] to the friend [friendId] once [holdMs] is over (the toast's time, its Undo; [UNDO_MS] at least), a song
     * file's synced [lyrics] beside it (4.3): its message's id (for [unsend]), or null for a friend gone.
     */
    suspend fun send(friendId: String, card: Card, holdMs: Long = UNDO_MS, lyrics: CardLyrics? = null): String? {
        val now = clock()
        val friend = now().friends.firstOrNull { it.id == friendId } ?: return null
        val message = Message.Share(newId(MESSAGE_ID_BYTES), now, card, lyrics)
        val hold = holdMs.coerceAtLeast(UNDO_MS)
        val out = outgoing(friend, message, Kind.CARD, notBefore = now + hold) ?: return null
        val kept = storage.change { state ->
            if (state.friends.none { it.id == friendId }) state else state.copy(outbox = state.outbox + out, friends = state.friends.map { if (it.id == friendId) it.copy(lastSentAt = now) else it })
        }
        if (!kept) return null
        scope.launch {
            delay(hold)
            if (!flush()) tryAgain()
        }
        return message.id
    }

    /** Undo: the card [messageId] stays on the phone and is forgotten, when it has not gone yet. */
    suspend fun unsend(messageId: String): Boolean = one.withLock {
        if (now().outbox.none { it.id == messageId }) return@withLock false
        storage.change { state -> state.copy(outbox = state.outbox.filterNot { it.id == messageId }) }
    }

    /** The card [messageId] goes now, its Undo over (the iPhone's KJB leaving the front); false when the server did not answer. */
    suspend fun sendNow(messageId: String): Boolean = one.withLock {
        if (now().outbox.none { it.id == messageId }) return@withLock true
        storage.change { state -> state.copy(outbox = state.outbox.map { if (it.id == messageId) it.copy(notBefore = it.at) else it }) } && flushNow()
    }

    /** Posts what waits to go and is due; false when the server did not answer. */
    suspend fun flush(): Boolean = one.withLock { flushNow() }

    /**
     * Joins, the outbox, then friends' mailboxes, each whatever the others answered; false when the server did not answer
     * one. Asks nothing when there is nothing to ask. With [waitMs] the inbox read is held until a message lands
     * ([HuddleServer.inbox]), as [syncWhileInFront]'s are: then invites are asked at most every [FAST_MS], their answer left
     * out of what it returns, so a check that failed never holds friends' news back (council c2).
     */
    suspend fun sync(waitMs: Long = 0): Boolean {
        // Friends from before KJB 4.1 learn who you are at the first sync, and friends from before 4.2 what this KJB speaks.
        if (now().let { it.self == null && it.friends.isNotEmpty() }) self()
        if (now().let { it.level < Messages.LEVEL && it.friends.isNotEmpty() }) {
            photos.load()
            storage.change { state -> if (state.level >= Messages.LEVEL) state else state.copy(level = Messages.LEVEL).toldEveryFriend(clock()) }
        }
        // `and`, not `&&`: a step without an answer never keeps the next from running.
        val asked = one.withLock {
            if (waitMs <= 0) return@withLock joins() and flushNow()
            if (clock() - invitesAsked !in 0 until FAST_MS) {
                invitesAsked = clock()
                joins()
            }
            flushNow()
        }
        val read = fetch(waitMs)
        // Mailboxes of friends who went that the server did not drop yet, with those of a goodbye this read brought (a wake
        // makes one sync): asked once a sync, never in what it returns.
        one.withLock { dropBoxes() }
        return read and asked
    }

    /** You played [song], from [at], a [favourite] of yours or not: each friend you share plays with gets it, unless you listen privately. */
    suspend fun played(song: CardSong, at: Long, favourite: Boolean = false) {
        val now = clock()
        val state = now()
        if (state.listensPrivately()) return
        val outs = state.friends.filter { it.sharePlays }.mapNotNull { outgoing(it, Message.Play(newId(MESSAGE_ID_BYTES), at, song, favourite), Kind.PLAY, notBefore = now) }
        // From the player, KJB in front or not (music mostly plays with the screen off): one without an answer is tried
        // again as a card is.
        if (outs.isNotEmpty() && storage.change { it.copy(outbox = it.outbox + outs) } && !flush()) scope.launch { tryAgain() }
    }

    /**
     * Your player is in [state] at [positionMs], [at] (a play, a pause, a resume, a skip, a seek, a stop, or a minute
     * playing): after [NOW_GAP_MS], when nothing newer came (a burst of skips goes as its last), each friend you share
     * plays with gets it at once, side by side. [songOf] gives what plays and whether it is a favourite, read only then;
     * null for none to share (a book, a podcast): then, as while you listen privately, a friend who saw your last song
     * sees it stop, and nothing more. Never stored: one without an answer goes again to the friends it missed after each
     * of [NOW_RETRY_MS]'s waits while it is the newest, then the next change or heartbeat replaces it (and a friend lets
     * a "playing" go 150 s after the last). A song's cover ([Message.Now.cover]) goes once the song kept playing
     * [COVER_AFTER_MS] with nothing newer told, so a song skipped sooner sends none: read once then with [coverOf]
     * ([CoverFound.NoArt] for none; null when it could not be read now, as for a read that throws, and read again once the
     * song keeps playing [COVER_AFTER_MS] from its next now that plays), and one read within [COVER_WAIT_MS] goes at once
     * with a now of its own; one read later, or one a friend did not get, goes with the song's next now that plays.
     * Called in the player's order. Its job is over once each friend got it, a newer one replaced it, or its last try is made.
     */
    fun listening(state: NowState, positionMs: Long, at: Long, coverOf: suspend () -> CoverFound<ByteArray>? = { CoverFound.NoArt }, songOf: suspend () -> Pair<CardSong, Boolean>?): Job =
        tell(nows.incrementAndFetch(), state, positionMs, at, coverOf, songOf)

    /** Tells friends the now numbered [told] ([listening]): the player's, or its song's cover's own. */
    private fun tell(told: Long, state: NowState, positionMs: Long, at: Long, coverOf: suspend () -> CoverFound<ByteArray>?, songOf: suspend () -> Pair<CardSong, Boolean>?): Job =
        scope.launch {
            delay(NOW_GAP_MS)
            if (nows.load() != told) return@launch
            val now = clock()
            // Read outside the lock: a song read late (the library still being read) never holds up a newer now.
            val yours = if (now().listensPrivately()) null else songOf()
            // The song's cover, once read for it ([songCover]), waited for outside the lock.
            val read = yours?.takeIf { state == NowState.PLAYING }?.let { (song) -> nowLock.withLock { songCover?.takeIf { it.first == song } }?.second }
            val found = read?.let { withTimeoutOrNull(COVER_WAIT_MS) { it.await() } }
            val message = nowLock.withLock {
                if (nows.load() != told) return@launch
                // When this playing began, kept through new songs, seeks and heartbeats; when playing last stopped or paused.
                // Neither while you listen privately or play what is not shared: that stop tells nothing of when.
                if (yours == null) {
                    // Nor does the next one's playing begin with a song hidden here.
                    if (shown?.state != NowState.STOPPED) shown = null
                    songCover = null
                    return@withLock null
                }
                val (song, favourite) = yours
                val played = shown?.state == NowState.PLAYING
                val next = Message.Now(
                    newId(MESSAGE_ID_BYTES), at, song, state, positionMs, favourite, (found as? CoverFound.Own)?.cover?.let(::NowCover),
                    playingSince = if (state != NowState.PLAYING) null else shown?.playingSince?.takeIf { played } ?: at,
                    lastPlayed = if (state == NowState.PLAYING) null else if (played) at else shown?.lastPlayed,
                    openCamp = openCamp(),
                )
                shown = next
                when {
                    next.state == NowState.STOPPED -> songCover = null
                    // Not read now (not a song without one), or another song: read once the song keeps playing.
                    read?.isCompleted == true && read.await() == null || songCover?.first != next.song -> songCover = null
                }
                next
            }
            // Once the song kept playing COVER_AFTER_MS (this now waited NOW_GAP_MS of it) with nothing newer told, its cover
            // not read yet: read it then, and one found goes with a now of its own.
            if (message?.state == NowState.PLAYING) {
                scope.launch {
                    delay(COVER_AFTER_MS - NOW_GAP_MS)
                    val cover = nowLock.withLock {
                        if (nows.load() != told || songCover?.first == message.song) return@launch
                        scope.async {
                            // Whatever a read throws fails that read only, never the song's nows: as one not read now.
                            try {
                                coverOf()
                            } catch (e: Throwable) {
                                log("huddle: cover not read (${e::class.simpleName})")
                                null
                            }
                        }.also { songCover = message.song to it }
                    }
                    if (withTimeoutOrNull(COVER_WAIT_MS) { cover.await() } is CoverFound.Own && nows.compareAndSet(told, told + 1)) {
                        tell(told + 1, state, positionMs + COVER_AFTER_MS, at + COVER_AFTER_MS, coverOf, songOf)
                    }
                }
            }
            val stopId = newId(MESSAGE_ID_BYTES)
            // The friends it was for and those it reached, by id: a try again goes to the others.
            val meant = HashSet<String>()
            val reached = HashSet<String>()
            for (wait in listOf(0L) + NOW_RETRY_MS) {
                delay(wait)
                // A newer one replaces it.
                if (nows.load() != told) return@launch
                // The friends and whether you listen privately from one read: the one before could have been of a huddle.json
                // that could not be read.
                val kept = now()
                if (message != null && kept.listensPrivately()) {
                    nowLock.withLock { if (shown?.id == message.id) shown = null }
                    return@launch
                }
                val unreached = kept.friends.filter { it.sharePlays && it.id !in reached }
                unreached.mapTo(meant) { it.id }
                val answers = coroutineScope {
                    unreached.map { friend ->
                        async {
                            // Checked again once this friend's last send is through: they never get an older now after a newer one.
                            nowSends.getOrPutAtomic(friend.id) { Mutex() }.withLock {
                                // Still shared with them once their last send is through.
                                val shared = message == null || now().sharesWith(friend.outBox)
                                val next = message ?: handed[friend.id]?.copy(id = stopId, at = at, state = NowState.STOPPED, playingSince = null, lastPlayed = null, openCamp = null)
                                // The open Camp only to a friend whose KJB can join it (ss1): a KJB before 4.4 shows no Join it cannot use.
                                if (next != null && shared && nows.load() == told) outgoing(friend, if (friend.level >= Messages.CAMP_LEVEL) next else next.copy(openCamp = null), Kind.NOW, notBefore = clock())?.let {
                                    val answer = sendTo(it.box, Kind.NOW, it.data, wake = null)
                                    if (next.state != NowState.STOPPED) {
                                        // Without an answer too: the server may have it. Refused, they never got it.
                                        if (answer != PostAnswer.REFUSED) handed[friend.id] = next.copy(at = clock(), cover = null)
                                    } else if (answer != PostAnswer.NO_ANSWER || handed[friend.id]?.let { old -> playsAt(old, clock()) || pausedAt(old, clock()) } == false) {
                                        // A stop without an answer goes again with the next word, while they may still see the song.
                                        handed.remove(friend.id)
                                    }
                                    answer
                                } else null
                            }
                        }
                    }.awaitAll()
                }
                unreached.zip(answers).forEach { (friend, answer) -> if (answer != null && answer != PostAnswer.NO_ANSWER) reached += friend.id }
                val missed = answers.count { it == PostAnswer.NO_ANSWER }
                if (missed == 0) {
                    // A cover every friend it was for got: the song's next nows carry none. Until then they carry it.
                    if (message?.cover != null && reached.isNotEmpty() && reached == meant) nowLock.withLock { if (nows.load() == told) songCover = message.song to CompletableDeferred<CoverFound<ByteArray>?>(CoverFound.NoArt) }
                    return@launch
                }
                log("huddle: now not sent to $missed (no_answer)")
            }
        }

    /**
     * After a card or a play without an answer: the outbox is posted again after each of [RETRY_MS]'s waits, one set of
     * tries at a time. One without an answer while they run joins them (a flush posts the whole outbox), and they start
     * over for it once they are through.
     */
    private suspend fun tryAgain() {
        if (waiting.fetchAndIncrement() > 0) return
        try {
            do {
                val joined = waiting.load()
                for (wait in RETRY_MS) {
                    // Sent by a try or a sync, taken back, or let go (a play past its day, or not to share): nothing left to try.
                    val left = now().outbox
                    if (left.isEmpty()) break
                    log("huddle: ${if (left.any { it.kind == Kind.CARD }) "card" else "play"} not sent, next try in ${wait / 1_000} s")
                    delay(wait)
                    if (flush()) break
                }
            } while (!waiting.compareAndSet(joined, 0))
        } catch (e: Throwable) {
            // Stopped by an error, or with the process: the next one without an answer starts the tries again.
            waiting.store(0)
            throw e
        }
    }

    /** Your own name for the friend [friendId], on this phone only; null takes it back. */
    suspend fun rename(friendId: String, name: String?): Boolean = changeFriend(friendId) { it.copy(rename = name?.let(Invites::cleanName)) }

    /** Friends sharing, per friend: [on] sends them each play from now. */
    suspend fun sharePlays(friendId: String, on: Boolean): Boolean = withContext(NonCancellable) { changeFriend(friendId) { it.copy(sharePlays = on) } }

    /**
     * Removes the friend [friendId]: they are told (and their KJB removes you too), your mailbox from them is dropped
     * ([dropBoxes]), and they are a past friend ([parted]), your history with them kept.
     */
    suspend fun remove(friendId: String): Boolean {
        val friend = now().friends.firstOrNull { it.id == friendId } ?: return false
        val bye = outgoing(friend, Message.Bye(newId(MESSAGE_ID_BYTES), clock()), Kind.CARD, notBefore = clock())
        // After a sync under way, which may still keep what they sent last, or read their goodbye (then they left already).
        val kept = one.withLock {
            storage.change { state ->
                val here = state.friends.firstOrNull { it.id == friendId } ?: return@change state
                state.parted(here, clock(), listOf(here.inBox)).let { it.copy(outbox = it.outbox + listOfNotNull(bye)) }
            }
        }
        if (!kept) return false
        live.update { it - friendId }
        since.update { it - friendId }
        played.update { it - friendId }
        handed.remove(friendId)
        photos.put(friendId, null)
        one.withLock {
            flushNow()
            dropBoxes()
        }
        return true
    }

    /**
     * Delete history, on the past friend [friendId]'s page: every card and play between you goes from this phone, then
     * they leave Past friends. False for anyone else, or when it could not be done: when the history could not be let go
     * nothing changes; when only Past friends could not be written, they stay listed with nothing left to show. Either
     * way, asked again it finishes.
     */
    suspend fun deleteHistory(friendId: String): Boolean =
        now().past.any { it.id == friendId } && forgetHistory(friendId) && storage.change { state -> state.copy(past = state.past.filterNot { it.id == friendId }) }

    /** Hands friends' Camp states and signals and their cards to [features] from now on ([HuddleFeatures]). */
    fun plug(features: HuddleFeatures) {
        plugged += features
    }

    /**
     * Sends a Camp's state or signal, or a member's reactions (as the server's kind `camp`, 4.3), [make] given its id and
     * time, to the friend [friendId] at once, never stored: through the live link when it is open, else HTTP; [wake] wakes
     * their phone (a Camp invite or a RESEND, spec 4). Null for a friend gone.
     */
    suspend fun post(friendId: String, wake: Boolean = false, make: (id: String, at: Long) -> Message): PostAnswer? {
        val friend = now().friends.firstOrNull { it.id == friendId } ?: return null
        val message = make(newId(MESSAGE_ID_BYTES), clock())
        require(message is Message.CampState || message is Message.CampSignal || message is Message.CampReact) { "a Camp's state, signal or reactions only" }
        val kind = if (message is Message.CampSignal) Kind.SIGNAL else Kind.CAMP
        val out = outgoing(friend, message, kind, notBefore = message.at) ?: return null
        return sendTo(out.box, kind, out.data, friend.push?.takeIf { wake })
    }

    /**
     * Your photo as friends see it (4.3, av1), null for none: kept, then told to every friend whose KJB shows it
     * ([Message.Profile.photo]). False when it could not be kept.
     */
    suspend fun setPhoto(photo: NowCover?): Boolean {
        val before = photos.load()[HuddlePhotos.OWN]
        if (!photos.put(HuddlePhotos.OWN, photo)) return false
        val kept = storage.change { it.toldEveryFriend(clock()) }
        // Not told: the photo before stays, as friends have it.
        if (kept) flush() else photos.put(HuddlePhotos.OWN, before)
        return kept
    }

    /**
     * The friends gone in this run of KJB, counted as each goes: an address asked for before the last one went is asked for
     * again ([setPush]), which the state alone does not show when none is kept before and after. It may count too
     * many (a change tried again, or not written), never too few.
     */
    @Volatile
    var partings: Int = 0
        private set

    /**
     * This phone's wake-up address (its Firebase token, lane A5), null for none: told to every friend in a profile when it
     * changes, so their KJB wakes this phone with a card ([Friend.push]); kept on this phone only, never in a backup.
     * False when it could not be written, or when it comes too late: the address kept is no longer that of [over], the state
     * it was asked for in, or a friend went since [gone], [partings] by then.
     */
    suspend fun setPush(token: String?, over: HuddleState? = null, gone: Int = partings): Boolean {
        photos.load()
        var changed = false
        var late = false
        val kept = storage.change { state ->
            changed = token != state.push
            late = changed && (gone != partings || over != null && state.push != over.push)
            if (changed && !late) state.copy(push = token).toldEveryFriend(clock()) else state
        }
        if (kept && changed && !late) flush()
        return kept && !late
    }

    /** One reading of the server's clock for a Camp ([ClockSample]): through the live link when it is open, else HTTP. */
    suspend fun serverClock(): ClockSample? = socket?.serverClock() ?: server.serverClock()

    /**
     * Cancels your invite with [token] (base64url): it goes from the phone and the server, so the link no longer works. One a
     * friend accepted meanwhile is not taken back: they are added as at the next sync, never a friendship only their phone
     * keeps (council c2). A server before `invites/cancel` is asked the way it was then: the status, then the delete.
     */
    suspend fun cancel(token: String): Cancelled = one.withLock {
        val invite = now().invites.firstOrNull { it.token == token && it.forSelf == null } ?: return@withLock Cancelled.NoAnswer
        val data = when (val answer = server.cancelInvite(invite.owner)) {
            null -> return@withLock Cancelled.NoAnswer
            CancelAnswer.NoRoute -> when (val status = server.inviteStatus(invite.owner)) {
                null -> return@withLock Cancelled.NoAnswer
                is InviteStatus.Accepted -> status.data
                else -> return@withLock if (server.deleteInvite(invite.owner) && forget(listOf(invite))) Cancelled.Done else Cancelled.NoAnswer
            }
            is CancelAnswer.Accepted -> answer.data
            else -> return@withLock if (forget(listOf(invite))) Cancelled.Done else Cancelled.NoAnswer
        }
        accepted(invite, data)?.let { return@withLock Cancelled.Joined(it) }
        if (now().invites.none { it.token == token }) Cancelled.Done else Cancelled.NoAnswer
    }

    /**
     * Ends your friend requests (F2) but those in the Camp [keepCampId]: each is taken back on the server ([takeBack]), and
     * one without an answer stays, ended, until a sync hears it ([joins]); an accept that beat the end still makes the friend.
     * Waits while huddle.json cannot be read (an iPhone not unlocked since its restart), as it would find none to end.
     */
    suspend fun endRequests(keepCampId: String? = null) {
        storage.untilRead()
        requests.withLock { one.withLock { cancelRequestNow { it.campId != keepCampId } } }
    }

    /**
     * Takes back your friend requests to the member [forSelf]: Done once the server says nobody accepted them (none left is
     * done too), Joined when they had (added now, or a friend already), NoAnswer while it does not answer: ended, it is
     * asked again at each sync.
     */
    suspend fun cancelRequest(forSelf: String): Cancelled = requests.withLock {
        val answer = one.withLock { cancelRequestNow { it.forSelf == forSelf } }
        now().friends.firstOrNull { it.self == forSelf }?.takeIf { answer == Cancelled.Done }?.let { Cancelled.Joined(it) } ?: answer
    }

    /** Stop requests: the member [self] ([Friend.self]) sends you no friend request in a Camp any more; [on] false is its Undo. */
    suspend fun stopRequests(self: String, on: Boolean): Boolean = withContext(NonCancellable) {
        storage.change { state -> state.copy(stopped = (state.stopped - self + listOfNotNull(self.takeIf { on })).takeLast(HuddleState.STOPPED_MAX)) }
    }

    /**
     * The backup's Huddle section now, the history with it ([HuddleBackup.seal]): sealed with the backup passphrase, plain
     * without one; null when the history cannot be read.
     */
    suspend fun backupSection(): String? = HuddleBackup.seal(now(), moved(), random, photos = photos.load())

    /**
     * Restores a backup's Huddle [section] into what this phone has, opened with [passphrase] when it is sealed (a plain
     * one needs none): its history first (each card, play and past Camp once, so a restore made twice adds nothing), then the rest
     * ([restored]), a sealed one's key kept for the next backups. What it brought back, or null when the passphrase
     * does not open it (or it could not be read or written). Slow, as [HuddleBackup.open]: off the main thread.
     */
    suspend fun restore(section: String, passphrase: CharArray): BroughtBack? {
        val backup = HuddleBackup.open(section, passphrase) ?: return null
        if (!keep(backup.cards, backup.plays, backup.camps)) return null
        if (!storage.change { it.restored(backup.state, backup.state.backupKey) }) return null
        // Photos this phone has none of (yours kept when set, as your name), of friends it has now; one that does not open is none.
        val held = photos.load()
        val friends = now().friends.mapTo(HashSet()) { it.id }
        backup.photos.filter { (id, photo) -> id !in held && (id == HuddlePhotos.OWN || id in friends) && opens(photo) }.forEach { (id, photo) -> photos.put(id, photo) }
        return BroughtBack(backup.state.friends.size, backup.campsLeftOut)
    }

    /**
     * Listen privately until [until] (wall-clock millis; [HuddleState.FOREVER] until turned back on), or no longer (null).
     * Turned on, a friend who saw your last song sees it stop ([listening]).
     */
    suspend fun listenPrivately(until: Long?): Boolean = withContext(NonCancellable) {
        storage.change { it.copy(privateUntil = until) }.also { kept -> if (kept && until != null) listening(NowState.STOPPED, 0, clock()) { null } }
    }

    /** The friend [friendId] who joined your invite was greeted ("<name> joined your Huddle!"): never again. */
    suspend fun celebrated(friendId: String): Boolean = withContext(NonCancellable) { storage.change { it.copy(joined = it.joined - friendId) } }

    /** The card [receivedId] was played or looked at; [dismissed]: put away, it also leaves the start screen. */
    suspend fun opened(receivedId: String, dismissed: Boolean = false): Boolean = withContext(NonCancellable) {
        moved().opened(receivedId, dismissed).also { if (it) _cardsWritten.update { count -> count + 1 } }
    }

    /** One write, so the cards are read again once. */
    suspend fun opened(ids: List<String>): Boolean = withContext(NonCancellable) {
        if (ids.isEmpty()) return@withContext true
        moved().opened(ids).also { if (it) _cardsWritten.update { count -> count + 1 } }
    }

    /**
     * The backup passphrase: kept as its key only ([HuddleBackup.newKey]), so each backup from now holds your friends and
     * keys sealed with it. False for one shorter than [HuddleBackup.PASSPHRASE_MIN]. Slow on purpose: off the main thread.
     */
    suspend fun setPassphrase(passphrase: CharArray): Boolean {
        if (passphrase.size < HuddleBackup.PASSPHRASE_MIN) return false
        val key = HuddleBackup.newKey(passphrase, random)
        return storage.change { it.copy(backupKey = key) }
    }

    /**
     * KJB is in front, or a Camp is live (lane A3), until the job returned is cancelled: syncs now, its inbox read held up
     * to [WAIT_MS], and again as soon as one answers, so a friend's play or pause shows in a second (in Library, on the
     * player and the Now bar too); without friends every [FAST_MS]. Both at once share one loop, which stops once both let
     * go. While it runs the live link ([HuddleSocket]) is open, and reads go through it (news pushed the moment it lands),
     * else the held HTTP read; it closes [SocketTimes.lingerMs] after. A sync without an answer is tried again after each of [RETRY_MS]'s
     * waits from its end, then each hour until one answers. Each sync is a job of its own in [scope], so one under way
     * runs on when KJB goes, and KJB back in front waits for its answer before asking again ([holding]).
     */
    fun syncWhileInFront(): Job = scope.launch {
        synchronized(fronts) {
            if (holders++ == 0) {
                socket?.open()
                frontLoop = scope.launch {
                    holding?.join()
                    // Syncs in a row without an answer (or that broke off): the next waits the step of RETRY_MS they reached.
                    var failed = 0
                    while (true) {
                        var answered = false
                        scope.launch { answered = sync(WAIT_MS) }.also { holding = it }.join()
                        failed = if (answered) 0 else failed + 1
                        val wait = when {
                            failed > 0 -> RETRY_MS.getOrNull(failed - 1) ?: HOUR_MS
                            now().friends.isEmpty() -> FAST_MS
                            else -> 0
                        }
                        if (failed > 0) log("huddle: sync failed $failed in a row, next try in ${wait / 1_000} s")
                        delay(wait)
                    }
                }
            }
        }
        try {
            awaitCancellation()
        } finally {
            synchronized(fronts) {
                if (--holders == 0) {
                    frontLoop?.cancel()
                    socket?.close()
                }
            }
        }
    }

    /** The cards between you and the friend [friendId], both ways, the newest first: [limit] from the [from]th ("You and <name>"). */
    suspend fun thread(friendId: String, from: Int, limit: Int): List<KeptCard> = moved().thread(friendId, from, limit).orEmpty()

    /** Every card friends sent you, the newest first: [limit] from the [from]th (Sent to you's View all); null when the history cannot be read. */
    suspend fun received(from: Int, limit: Int): List<Received>? = moved().received(from, limit)

    suspend fun received(friendId: String, from: Int, limit: Int): List<Received>? = moved().received(friendId, from, limit)

    /** Null when the history cannot be read, so a failed read is never taken for no cards. */
    suspend fun everyReceived(friendId: String?): List<Received>? =
        if (friendId == null) moved().received(0, Int.MAX_VALUE) else moved().received(friendId, 0, Int.MAX_VALUE)

    /** The card [id], either way: the card opened from a list; null for none. */
    suspend fun card(id: String): KeptCard? = moved().card(id)

    /** The cards friends sent not played yet; empty when the history cannot be read. */
    suspend fun unplayed(): List<Received> = moved().unplayed().orEmpty()

    /** The play log was read for cards not played yet up to its [write] (its own count): the next pass reads only the plays written after it. */
    suspend fun playsRead(write: Long): Boolean = withContext(NonCancellable) { storage.change { it.copy(playsRead = write) } }

    /** The cards [ids] played ("Not played yet" goes): one write, so the cards are read again once. */
    suspend fun cardsPlayed(ids: List<String>): Boolean = withContext(NonCancellable) {
        moved().cardsPlayed(ids).also { if (it) _cardsWritten.update { count -> count + 1 } }
    }

    /** The friend [friendId]'s plays of the last year, the newest first: [limit] from the [from]th ("What <name> played"). */
    suspend fun friendPlays(friendId: String, from: Int, limit: Int): List<FriendPlay> = moved().plays(friendId, from, limit).orEmpty()

    /**
     * Every friend's plays from [from] on, the oldest first, of friends still here only (never a past friend's, nor those
     * of a restore whose friends could not be written): Suggestions' friends source ([HuddleFriends]).
     */
    suspend fun playsSince(from: Long): List<FriendPlay> {
        val plays = moved().playsSince(from).orEmpty()
        // Read after the plays: a friend who left meanwhile is left out too.
        val here = now().friends.mapTo(HashSet()) { it.id }
        return plays.filter { it.friend in here }
    }

    /** Every friend's plays from [from] on, past friends' too, the oldest first, as Suggestions read them: Insights' You and your friends (stats/). */
    suspend fun historySince(from: Long): List<SuggestionsPlay> = moved().playsSince(from).orEmpty().map(::suggestionsPlayOf)

    /** Every card both ways, the newest first: Insights' You and your friends (stats/). */
    suspend fun everyCard(): List<KeptCard> = moved().cards(0, Int.MAX_VALUE).orEmpty()

    private suspend fun now(): HuddleState = storage.state.first()

    /**
     * The history, once what huddle.json holds outside it is in it: what KJB kept there before the history (KJB v4 test
     * builds: the newest 100 cards, every play of 30 days), and the card an accepted invite brought ([accept]). Written to
     * plays.db first, then the cards leave huddle.json and its plays keep each friend's latest, so a write that fails loses
     * nothing and is tried again at the next read, and a second run adds nothing (each card and play is kept once).
     */
    private suspend fun moved(): HuddleLog {
        if (!inHistory) {
            moving.withLock {
                if (inHistory) return@withLock
                val old = now()
                if (!history.keep(old.inbox, old.plays, clock() - PLAYS_KEPT_MS)) return@withLock
                inHistory = (old.inbox.isEmpty() && latestPlays(old.plays).size == old.plays.size) ||
                    storage.change { state -> state.copy(inbox = state.inbox - old.inbox.toSet(), plays = latestPlays(state.plays)) }
                if (old.inbox.isNotEmpty()) _cardsWritten.update { it + 1 }
            }
        }
        return history
    }

    /**
     * [cards], [plays] and [camps] kept in the history ([HuddleLog.keep]: plays past [PLAYS_KEPT_MS] let go), the cards and
     * plays told to what shows them; the restore tells Insights of the Camps.
     */
    private suspend fun keep(cards: List<KeptCard> = emptyList(), plays: List<FriendPlay> = emptyList(), camps: List<CampRecap> = emptyList()): Boolean =
        moved().keep(cards, plays, clock() - PLAYS_KEPT_MS, camps).also { kept ->
            if (kept && cards.isNotEmpty()) _cardsWritten.update { it + 1 }
            if (kept && plays.isNotEmpty()) _playsWritten.update { it + 1 }
        }

    /**
     * The friend [friendId]'s cards and plays let go from the history (Delete history, or a friend who could not be
     * written); false when they could not be.
     */
    private suspend fun forgetHistory(friendId: String): Boolean = moved().forget(friendId).also { forgot ->
        if (forgot) {
            _cardsWritten.update { it + 1 }
            _playsWritten.update { it + 1 }
        }
    }

    private suspend fun changeFriend(friendId: String, change: (Friend) -> Friend): Boolean {
        if (now().friends.none { it.id == friendId }) return false
        return storage.change { state -> state.copy(friends = state.friends.map { if (it.id == friendId) change(it) else it }) }
    }

    /** A new friend [name], with the friendship's mailboxes and keys (base64url) and the [joinId] that made it. */
    private fun friendOf(name: String, outBox: String, inBox: String, outKey: String, inKey: String, joinId: String): Friend =
        Friend(id = newId(FRIEND_ID_BYTES), name = name, outBox = outBox, inBox = inBox, outKey = outKey, inKey = inKey, joinId = joinId, addedAt = clock())

    /**
     * [friend] as a newcomer to [friends]: under a stand-in name ([Friend.taken]) when one of them goes by theirs, else under
     * their own, also when a write runs this again ([HuddleStorage.change]) after that friend went.
     */
    private fun newcomer(friend: Friend, friends: List<Friend>): Friend =
        friend.copy(taken = if (friends.any { sameName(it.shownName, friend.name) }) standIn(friend.name, friends) else null)

    /**
     * Your name in [state] for [friend], whether theirs is taken in your list ([Friend.taken]), who you are, your wake-up
     * address, what this KJB speaks and your photo when their KJB shows it ([shows]), sealed for their mailbox; null
     * without a name.
     */
    private fun profile(friend: Friend, state: HuddleState, now: Long): Outgoing? = state.name?.let { name ->
        val profile = Message.Profile(newId(MESSAGE_ID_BYTES), now, name, taken = friend.taken != null, self = state.self, push = state.push, level = Messages.LEVEL, photo = shows(friend))
        outgoing(friend, profile, Kind.PROFILE, notBefore = now)
    }

    /**
     * Your photo ([HuddlePhotos.OWN]) for [friend] (av1): only to a KJB at [Messages.LYRICS_LEVEL] (4.3), as one before
     * cannot show it. Read as it is now, also when a write runs its change again; every step that makes a profile reads the
     * photos first ([HuddlePhotos.load]), as a profile without it takes it back from friends.
     */
    private fun shows(friend: Friend): NowCover? = photos.shown.value[HuddlePhotos.OWN]?.takeIf { friend.level >= Messages.LYRICS_LEVEL }

    /** This state with a new profile ([profile]) waiting for every friend, in place of any waiting before. */
    private fun HuddleState.toldEveryFriend(now: Long): HuddleState =
        copy(outbox = outbox.filterNot { it.kind == Kind.PROFILE } + friends.mapNotNull { profile(it, this, now) })

    /**
     * Who this phone is ([HuddleState.self]): made once and told to every friend with your name ([Message.Profile]), so
     * their KJB knows a new invite or join from you (user 2026-11-25); null when it could not be written.
     */
    private suspend fun self(): String? {
        val made = newId(SELF_BYTES)
        val at = clock()
        photos.load()
        val kept = storage.change { state ->
            if (state.self != null) {
                state
            } else {
                state.copy(self = made).toldEveryFriend(at)
            }
        }
        return now().self.takeIf { kept }
    }

    /** The [join] refused for good (taken, used or gone): it goes, nothing is left to send again; another for the invite stays. */
    private suspend fun endJoin(join: PendingJoin) {
        storage.change { state -> state.copy(joins = state.joins - join) }
    }

    /**
     * Posts [data] of [kind] in [box] through the live link when it is open, else HTTP; with [wake] (the friend's
     * [Friend.push]) the server wakes their phone, and an address Firebase says is gone is forgotten until their next
     * profile.
     */
    private suspend fun sendTo(box: String, kind: Kind, data: String, wake: String?): PostAnswer {
        val answer = socket?.send(box, kind, data, wake) ?: server.send(box, kind, data, wake)
        if (answer == PostAnswer.WAKE_GONE) {
            log("huddle: a wake-up address is gone, forgotten")
            storage.change { state -> state.copy(friends = state.friends.map { if (it.outBox == box && it.push == wake) it.copy(push = null) else it }) }
        }
        return answer
    }

    private fun HuddleState.listensPrivately(): Boolean = privateUntil?.let { clock() < it } == true

    /** Whether what you play goes to the friend at [box]. */
    private fun HuddleState.sharesWith(box: String): Boolean = !listensPrivately() && friends.any { it.sharePlays && it.outBox == box }

    /** [message] sealed for [friend]'s mailbox, bound to it; null when the friend's key is not readable. */
    private fun outgoing(friend: Friend, message: Message, kind: Kind, notBefore: Long): Outgoing? {
        val key = HuddleCrypto.decode(friend.outKey) ?: return null
        val sealed = HuddleCrypto.seal(key, Messages.encode(message), friend.outBox.encodeToByteArray(), random)
        return Outgoing(message.id, friend.outBox, HuddleCrypto.encode(sealed), kind, message.at, notBefore, (message as? Message.Share)?.card)
    }

    /**
     * Pending invites: the server says waiting, accepted (the friend is added, with the card that did not fit the link, and
     * the slot deleted) or gone (it expired there). Asked also past their week by this phone's clock, so a join late in
     * the week is still seen; the server ends them by its own. Past the newest [INVITES_MAX] plain invites still waiting,
     * the oldest go from the server first, so nobody joins one this phone stopped asking about; one whose delete it did not
     * hear stays. An ended friend request is asked only by its take-back ([takeBack]), never a delete that could wipe an
     * accept. Then the Camp joins without an answer are sent again as they were (1.7). One without an answer never keeps
     * the others from being asked. Under [one].
     */
    private suspend fun joins(): Boolean {
        var answered = true
        val waiting = ArrayList<PendingInvite>()
        for (invite in now().invites) {
            if (invite.ended) {
                if (takeBack(invite) == Cancelled.NoAnswer) answered = false
                continue
            }
            when (val status = server.inviteStatus(invite.owner)) {
                null -> answered = false
                InviteStatus.Waiting -> if (invite.forSelf == null) waiting += invite
                InviteStatus.Gone -> forget(listOf(invite))
                is InviteStatus.Accepted -> accepted(invite, status.data)
            }
        }
        forget(waiting.dropLast(INVITES_MAX).filter { server.deleteInvite(it.owner) })
        // Gone ends a Camp join whenever: the server lets an accepted invite go only at its expiry.
        for (join in now().joins.filter { it.code != null }) {
            when (server.acceptInvite(join.joinId, join.data)) {
                JoinAnswer.NO_ANSWER -> answered = false
                JoinAnswer.JOINED -> joined(join)
                else -> endJoin(join)
            }
        }
        if (!answered) log("huddle: invites not checked (no_answer)")
        return answered
    }

    /**
     * Your friend requests that [ends] picks, ended ([PendingInvite.ended]) and each taken back ([takeBack]), under [one]:
     * Joined when a member had accepted one, else NoAnswer when one is left for a sync, else Done (none at all at once).
     */
    private suspend fun cancelRequestNow(ends: (PendingInvite) -> Boolean): Cancelled {
        val ending = now().invites.filter { it.forSelf != null && ends(it) }
        if (ending.isEmpty()) return Cancelled.Done
        val tokens = ending.map { it.token }.toSet()
        // Not written: a later NoAnswer would leave it unended, never taken back at a sync.
        if (!storage.change { state -> state.copy(invites = state.invites.map { if (it.token in tokens) it.copy(ended = true) else it }) }) return Cancelled.NoAnswer
        val answers = ending.map { takeBack(it) }
        return answers.firstOrNull { it is Cancelled.Joined } ?: answers.firstOrNull { it == Cancelled.NoAnswer } ?: Cancelled.Done
    }

    /**
     * Your friend request [invite] taken back on the server (`invites/cancel`), under [one]: Done once its slot is gone
     * there (nobody accepted it, or it expired), Joined when its member had accepted it (added now, or a friend already),
     * NoAnswer while the server does not answer or the friend could not be written: it stays, for the next sync. A server
     * before the route is no answer: a request never falls back to a delete, which could wipe an accept.
     */
    private suspend fun takeBack(invite: PendingInvite): Cancelled {
        when (val answer = server.cancelInvite(invite.owner)) {
            null, CancelAnswer.NoRoute -> return Cancelled.NoAnswer
            CancelAnswer.Gone -> forget(listOf(invite))
            // Read here already: a slot a restore brought back, refused then or its member a friend since.
            CancelAnswer.Used -> {
                forget(listOf(invite))
                now().friends.firstOrNull { it.self == invite.forSelf }?.let { return Cancelled.Joined(it) }
            }
            is CancelAnswer.Accepted -> {
                accepted(invite, answer.data)?.let { return Cancelled.Joined(it) }
                if (now().invites.any { it.token == invite.token }) return Cancelled.NoAnswer
                now().friends.firstOrNull { it.self == invite.forSelf }?.let { return Cancelled.Joined(it) }
            }
        }
        return Cancelled.Done
    }

    /**
     * [invite], which a friend accepted with [data] ([joins], or [cancel] too late): they are added, with the card that did
     * not fit the link, and the slot deleted; an accept that does not open, one from a friend already, or a friend request's
     * from another than its member, ends the invite with nobody added. The friend added, as written; null when nobody was.
     */
    private suspend fun accepted(invite: PendingInvite, data: String): Friend? {
        val now = clock()
        // Your photo, in the profile that tells them your wake-up address ([shows]).
        photos.load()
        val joined = joinedOf(invite, data)
        if (joined == null) {
            // Not a hello for this invite: the slot is used up, so the invite ends and nobody is added.
            log("huddle: an accept that does not open, invite ended")
            if (forget(listOf(invite))) server.deleteInvite(invite.owner)
            return null
        } else if (joined.self != null && now().friends.any { it.self == joined.self }) {
            // A friend already, whose KJB did not know the invite was yours (user 2026-11-25): the slot is used up and
            // nobody is added; their KJB lets its new one go once it learns who you are ([twinless]).
            log("huddle: an accept from a friend already, invite ended")
            if (forget(listOf(invite))) server.deleteInvite(invite.owner)
            return null
        } else if (invite.forSelf != null && joined.self != invite.forSelf) {
            // A friend request is the member's it was for: the host who relayed its code, or anyone, takes it from nobody.
            log("huddle: an accept from another than the one asked, invite ended")
            if (forget(listOf(invite))) server.deleteInvite(invite.owner)
            return null
        } else {
            val joinId = Invites.joinId(HuddleCrypto.decode(invite.token) ?: return null, HuddleCrypto.decode(invite.publicKey) ?: return null)
            val keys = joined.keys
            val friend = friendOf(joined.name, keys.outBox, keys.inBox, HuddleCrypto.encode(keys.outKey), HuddleCrypto.encode(keys.inKey), joinId).copy(self = joined.self, level = joined.level)
            val card = invite.card?.let { outgoing(friend, Message.Share(newId(MESSAGE_ID_BYTES), now, it), Kind.CARD, notBefore = now) }
            // The card the link carried reached them with it: kept first, so the invite goes only once it is (or at the
            // next sync); a friend who could not be written takes it back.
            val linked = invite.linked?.let { Sent(newId(MESSAGE_ID_BYTES), friend.id, invite.madeAt, it) }
            if (linked != null && !keep(listOf(linked))) return null
            var added: Friend? = null
            val kept = storage.change { state ->
                val named = newcomer(friend, state.friends).also { added = it }
                // A name taken here is asked for again, and this phone's wake-up address and photo are told.
                val ask = if (named.taken != null || state.push != null || shows(named) != null) profile(named, state, now) else null
                state.copy(
                    friends = state.friends + named,
                    invites = state.invites.filterNot { it.token == invite.token },
                    outbox = state.outbox + listOfNotNull(card, ask),
                    joined = state.joined + named.id,
                )
            }
            if (kept) server.deleteInvite(invite.owner) else if (linked != null) forgetHistory(friend.id)
            return added.takeIf { kept }
        }
    }

    /**
     * The mailboxes of friends who went ([HuddleState.dropping]) dropped from the server, each forgotten once it answered, so
     * none stays there for a drop without an answer (council c2), and one it refused is not asked again and again (council
     * c2 round 2). Once a sync ([sync]). Under [one].
     */
    private suspend fun dropBoxes() {
        val boxes = now().dropping
        if (boxes.isEmpty()) return
        val answer = server.dropBoxes(boxes)
        if (answer == PostAnswer.REFUSED) log("huddle: mailboxes not dropped (refused), let go")
        if (answer != PostAnswer.NO_ANSWER) storage.change { state -> state.copy(dropping = state.dropping - boxes.toSet()) }
    }

    /** [invites] forgotten on this phone; false when that could not be written. */
    private suspend fun forget(invites: List<PendingInvite>): Boolean {
        if (invites.isEmpty()) return true
        val tokens = invites.map { it.token }.toSet()
        return storage.change { state -> state.copy(invites = state.invites.filterNot { it.token in tokens }) }
    }

    /** The friend who accepted [invite] with [data] (their public key, then their sealed hello); null when it does not open. */
    private fun joinedOf(invite: PendingInvite, data: String): Joined? {
        val own = KeyPairBytes(HuddleCrypto.decode(invite.publicKey) ?: return null, HuddleCrypto.decode(invite.privateKey) ?: return null)
        val token = HuddleCrypto.decode(invite.token) ?: return null
        val bytes = HuddleCrypto.decode(data)?.takeIf { it.size > HuddleCrypto.PUBLIC_KEY_BYTES } ?: return null
        val key = bytes.copyOfRange(0, HuddleCrypto.PUBLIC_KEY_BYTES)
        return Invites.joined(own, token, key, bytes.copyOfRange(HuddleCrypto.PUBLIC_KEY_BYTES, bytes.size))
    }

    /** Posts the outbox's due messages in order, dropping those older than the server would keep; stops at the first unanswered. */
    private suspend fun flushNow(): Boolean {
        val now = clock()
        val state = now()
        val outbox = state.outbox
        // A play still waiting goes only while you share with that friend and do not listen privately.
        val gone = outbox.filter { now - it.at > keptMs(it.kind) || (it.kind == Kind.PLAY && !state.sharesWith(it.box)) }.mapTo(HashSet()) { it.id }
        var answered = true
        val posted = HashSet<String>()
        for (out in outbox.filter { it.id !in gone && it.notBefore <= now }) {
            // Asked again as each goes: the sends before it can take a while.
            if (out.kind == Kind.PLAY && !now().sharesWith(out.box)) {
                gone += out.id
                continue
            }
            // A card wakes the friend's phone (spec 4); a play, a profile or a goodbye never does.
            val wake = if (out.kind == Kind.CARD) state.friends.firstOrNull { it.outBox == out.box }?.push else null
            when (sendTo(out.box, out.kind, out.data, wake)) {
                PostAnswer.POSTED, PostAnswer.WAKE_GONE -> {
                    gone += out.id
                    posted += out.id
                }
                // A play the friend's full mailbox refused is not tried again; a card is, until the server would have dropped it.
                PostAnswer.REFUSED -> if (out.kind == Kind.PLAY) gone += out.id
                PostAnswer.NO_ANSWER -> {
                    log("huddle: outbox stopped (no_answer)")
                    answered = false
                    break
                }
            }
        }
        // A card that went is kept in the history as sent; one let go (no answer, or refused, as long as the server would
        // have kept it) as not delivered. One the history could not keep stays, to be kept at the next go (sent again if it
        // went: the friend keeps a card once, by its id).
        val sent = outbox.filter { it.id in gone }.mapNotNull { out ->
            val card = out.card ?: return@mapNotNull null
            state.friends.firstOrNull { it.outBox == out.box }?.let { Sent(out.id, it.id, out.at, card, delivered = out.id in posted) }
        }
        val leaving = if (sent.isEmpty() || keep(sent)) gone else gone - sent.mapTo(HashSet()) { it.id }
        if (leaving.isNotEmpty()) storage.change { state -> state.copy(outbox = state.outbox.filterNot { it.id in leaving }) }
        return answered
    }

    /**
     * Friends' mailboxes, the read held up to [waitMs] (through the live link when it is open, else HTTP): each message
     * opened with its friend's key, kept once, then acknowledged; a goodbye makes the friend a past friend, and what came
     * after it is not read; a now goes to [live] only. One that does not open, or a profile whose photo this phone could not
     * write (cf2), is read again at [NOT_OPENED_RETRIES] syncs, unacknowledged with what came after it, then acknowledged
     * too. A play is acknowledged as a card is, as the server keeps it until then (D12), and one it hands again is dropped
     * by its id ([Friend.seenPlays]); a now or a
     * Camp's state (or a member's reactions, 4.3) stays until a newer one: a box of only those asks no acknowledgement. Each box is read after where this
     * run got to ([readTo]), once kept. Then, outside the lock, each Camp's state read and each new Camp signal and song
     * file's card go to the parts plugged in ([plugged]), as the server got them. False when the server did not answer, the
     * acknowledgement included.
     */
    private suspend fun fetch(waitMs: Long): Boolean {
        var heard = true
        // What goes to the parts plugged in once the locks are let go, by friend.
        val handOn = ArrayList<Pair<Friend, Message>>()
        // By friend and message id: its seq, higher for a later one whichever friend sent it.
        val places = HashMap<Pair<String, String>, Long>()
        val answered = reading.withLock {
            val friends = now().friends
            if (friends.isEmpty()) return true
            val boxes = friends.map { it.inBox }
            // Held outside [one]: a card, a play or a now of yours goes meanwhile, and Undo answers at once. By HTTP, with what
            // the live link took that is not kept yet ([HuddleSocket.waiting]): a play an older server let go as it pushed it.
            // Not held once KJB left the link: the linger keep waits behind this read.
            val posted = socket?.inbox(boxes, readTo, waitMs) ?: server.inbox(boxes, readTo, if (socket?.wanted == false) 0 else waitMs)?.let { read ->
                val took = socket?.waiting(boxes, readTo).orEmpty()
                (read.keys + took.keys).associateWith { box -> (read[box].orEmpty() + took[box].orEmpty()).distinctBy { it.seq } }
            } ?: run {
                log("huddle: inbox not read (no_answer)")
                // What the live link took is kept all the same, the server's no answer told: it is only in memory (council c2
                // round 2 review, Grok).
                heard = false
                socket?.waiting(boxes, readTo)?.takeIf { it.isNotEmpty() } ?: return false
            }
            // Your photo, in any profile that answers one of theirs.
            photos.load()
            one.withLock {
                val now = clock()
                // Nothing new and no count of messages that did not open to start over: only plays past their time go.
                if (posted.isEmpty() && friends.none { it.notOpenedReads > 0 }) {
                    keep()
                    return now().plays.none { now - it.at > PLAYS_KEPT_MS } || storage.change { it.received(emptyList(), now) }
                }
                // The friends still here once the read is back: what it brings from one removed meanwhile is dropped unread.
                val stillHere = now().friends.filter { friend -> friends.any { it.id == friend.id } }
                val upTo = HashMap<String, Long>()
                // By box: the seq this read got to, the next read's cursor once kept.
                val through = HashMap<String, Long>()
                val read = ArrayList<Pair<String, Message>>()
                // By friend: their Friend.notOpenedReads after this read.
                val notOpened = HashMap<String, Int>()
                var kept = 0
                var dropped = 0
                // Seen before this read: a Camp signal the server sends again goes to no part twice, a profile's photo is written
                // once, a play is kept once.
                val seen = now().friends.associate { it.id to it.seen.toSet() + it.seenPlays }
                for (friend in stillHere) {
                    // A mailbox with nothing in it is read too: it found none that does not open. Only past what was kept already:
                    // an answer older than that never covers a newer now.
                    val box = posted[friend.inBox]?.filter { it.seq > (readTo[friend.inBox] ?: 0) }?.sortedBy { it.seq }.orEmpty()
                    // A key that does not read opens nothing: its box is let go as any that does not open, never read again and again.
                    val key = HuddleCrypto.decode(friend.inKey)
                    // A box that does not open (another key, sealed for the other way, changed, a newer KJB's): its seq.
                    val closed = ArrayList<Long>()
                    // A now goes when a newer one comes: only a box with anything else is acknowledged, one of plays too (D12).
                    var acks = false
                    // Their newest profile not seen before, with its seq.
                    var profile: Pair<Long, Message.Profile>? = null
                    for (one in box) {
                        val message = key?.let { HuddleCrypto.decode(one.data)?.let { data -> HuddleCrypto.open(key, data, friend.inBox.encodeToByteArray()) } }?.let { plain ->
                            try {
                                decode(plain)
                            } catch (_: IllegalArgumentException) {
                                null
                            }
                        }
                        // A now as of when the server got it: as old as the server says, whatever either phone's clock says. A play
                        // no later than that, so one read again (the live link hands it until it is kept) is dated the same.
                        if (message == null) {
                            closed += one.seq
                        } else if (message !is Message.Play || message.id !in seen[friend.id].orEmpty()) {
                            places.getOrPut(friend.id to message.id) { one.seq }
                            read += friend.id to when (message) {
                                is Message.Now -> message.copy(at = one.at)
                                is Message.Play -> message.copy(at = minOf(message.at, one.at))
                                else -> message
                            }
                        }
                        if (message !is Message.Now && message !is Message.CampState && message !is Message.CampReact) acks = true
                        if (message is Message.Profile && message.id !in seen[friend.id].orEmpty()) profile = one.seq to message
                        // Their last word: what came after it is never read, so a past friend's history takes nothing new.
                        if (message is Message.Bye) break
                    }
                    // Their photo as their newest profile tells it (4.3, av1): none, or one that does not open as a picture, takes
                    // theirs away, so their face shows its letter. One this phone could not write is read again with its profile,
                    // as one that does not open (cf2), until it is let go: then the profile reads without it.
                    profile?.let { (seq, told) ->
                        if (!photos.put(friend.id, told.photo?.takeIf(opens)) && friend.notOpenedReads < NOT_OPENED_RETRIES) {
                            closed += seq
                            closed.sort()
                            read.remove(friend.id to told)
                        }
                    }
                    val reads = if (closed.isEmpty()) 0 else friend.notOpenedReads + 1
                    val again = reads in 1..NOT_OPENED_RETRIES
                    // Let go, it stays past NOT_OPENED_RETRIES until the server takes the acknowledgement, so a lost one goes again.
                    notOpened[friend.id] = reads
                    if (again) kept += closed.size else dropped += closed.size
                    // Read again: acknowledged and read on only up to the first that did not open, so it and what came after it wait.
                    val last = (if (again) box.lastOrNull { it.seq < closed.first() } else box.lastOrNull())?.seq ?: continue
                    through[friend.inBox] = last
                    if (acks) upTo[friend.inBox] = last
                }
                if (kept > 0) log("huddle: inbox kept $kept that did not open, to read again (not_opened)")
                if (dropped > 0) log("huddle: inbox dropped $dropped that did not open (not_opened)")
                // The cards and plays go to the history first, each once: a huddle.json write that fails after it reads them again.
                val cards = read.mapNotNull { (friendId, message) -> (message as? Message.Share)?.let { Received(it.id, friendId, minOf(it.at, now), it.card, played = !countsPlays) } }
                val plays = read.mapNotNull { (friendId, message) -> (message as? Message.Play)?.let { FriendPlay(friendId, minOf(it.at, now), it.song, it.favourite) } }
                // The cards neither seen nor in the history before this read go to the parts, each once: one the server sends
                // again long after the newest seen, or one read again after huddle.json could not be written, is there already
                // (council c2); seen still answers when the history cannot be read.
                val fresh = cards.filter { it.id !in seen[it.friend].orEmpty() && moved().card(it.id) == null }.mapTo(HashSet()) { it.id }
                if (!keep(cards, plays)) {
                    log("huddle: inbox not kept (not_written)")
                    return false
                }
                val byes = read.filter { it.second is Message.Bye }.mapTo(HashSet()) { it.first }
                // Whether what came asks for an answer (a name taken in your list or free again, a newer level): it goes in this sync.
                var answers = false
                // Friends who went as one you had already (twinless): neither a friend nor a past friend.
                var twins = emptyList<Friend>()
                // When each friend last played, with this read's nows: as their KJB says (4.3, as told), else when one plays, as
                // the server got it. Kept in memory ([played]) at once, before any write, so a cancel never leaves memory older
                // than huddle.json (Grok review 4); written once they stop: a stop, a pause, or a now let go.
                val lastPlayed = played.updateAndGet { held ->
                    held + read.mapNotNull { (id, message) ->
                        (message as? Message.Now)?.let { told -> (told.lastPlayed ?: minOf(told.at, now).takeIf { told.state == NowState.PLAYING })?.let { id to it } }
                    }
                }
                val newest = live.value + read.mapNotNull { (id, message) -> (message as? Message.Now)?.let { id to it } }
                val written = storage.change { state ->
                    state.copy(
                        friends = state.friends.map { friend ->
                            val stopped = lastPlayed[friend.id]?.takeIf { newest[friend.id]?.let { playsAt(it, now) } != true }
                            friend.copy(notOpenedReads = notOpened[friend.id] ?: friend.notOpenedReads, lastPlayed = stopped ?: friend.lastPlayed)
                        },
                    )
                        .received(read, now)
                        .also { next -> answers = next.outbox.any { out -> state.outbox.none { it.id == out.id } } }
                        .also { next -> twins = state.friends.filter { friend -> next.friends.none { it.id == friend.id } && next.past.none { it.id == friend.id } } }
                }
                if (!written) {
                    log("huddle: inbox not kept (not_written)")
                    // Its cards are in the history: they go to the parts now, as the next read finds them there.
                    read.forEach { (friendId, message) -> if (message is Message.Share && fresh.remove(message.id)) stillHere.firstOrNull { it.id == friendId }?.let { handOn += it to message } }
                    return@withLock false
                }
                // A friend's now shows live, in memory only; one who left (a goodbye in this read, or removed meanwhile) goes.
                // Only a song's first now brings its cover: the next ones keep the one held for the same song.
                val here = now().friends.mapTo(HashSet()) { it.id }
                played.update { held -> held.filterKeys { it in here } }
                (handed.keys - here).forEach { handed.remove(it) }
                // A friend whose now plays began playing when their KJB says (4.3), as told: a clock ahead cut to this phone's
                // would move them at each now; else now, unless the one held played still (a new song, a heartbeat). The server
                // keeps only their newest now, so one each. Before [live], so nobody shows playing without it.
                since.update { held ->
                    val began = read.mapNotNull { (id, message) ->
                        val told = (message as? Message.Now)?.takeIf { playsAt(it, now) } ?: return@mapNotNull null
                        told.playingSince?.let { id to it } ?: (id to now).takeIf { live.value[id]?.let { old -> playsAt(old, now) } != true }
                    }
                    (held + began).filterKeys { it in here }
                }
                live.update { held ->
                    (held + read.mapNotNull { (id, message) -> (message as? Message.Now)?.let { id to it.copy(cover = it.cover ?: held[id]?.takeIf { old -> old.song == it.song }?.cover) } })
                        .filterKeys { it in here }
                }
                val friendsAfter = now().friends.associateBy { it.id }
                // A friend who went takes their photo with them.
                if (byes.isNotEmpty() || twins.isNotEmpty()) photos.keep(here)
                for ((friendId, message) in read) {
                    val friend = friendsAfter[friendId] ?: continue
                    val once = message is Message.CampSignal && message.id !in seen[friendId].orEmpty() && handOn.none { it.second.id == message.id }
                    if (message is Message.CampState || message is Message.CampReact || once || (message is Message.Share && fresh.remove(message.id))) handOn += friend to message
                }
                val acknowledged = upTo.isEmpty() || (socket?.ack(upTo) ?: server.ack(upTo))
                if (!acknowledged) log("huddle: inbox not acknowledged (no_answer)")
                // Read on past what was kept, and acknowledged where it had to be: one whose acknowledgement got no answer is read again.
                through.filterKeys { acknowledged || it !in upTo }.forEach { (box, seq) -> readTo.mergeAtomic(box, seq) { old, new -> maxOf(old, new) } }
                // What was let go is gone: the next one that does not open gets its reads again.
                if (acknowledged && dropped > 0) storage.change { state -> state.copy(friends = state.friends.map { if (it.notOpenedReads > NOT_OPENED_RETRIES) it.copy(notOpenedReads = 0) else it }) }
                twins.forEach { twin -> if (!forgetHistory(twin.id)) log("huddle: a second friend's history not let go (not_written)") }
                if (answers) flushNow()
                acknowledged
            }
        }
        // In the caller's coroutine: the Camp reads from it which gate a sync's answer is for (F-26).
        for ((friend, message) in handOn.sortedBy { (friend, message) -> places[friend.id to message.id] }) {
            for (part in plugged) {
                // A part that fails fails its own work only, never the sync or the other parts.
                try {
                    part.received(friend, message)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("huddle: a part failed on a message (${e::class.simpleName})")
                }
            }
        }
        return answered && heard
    }

    /**
     * This state with [read] messages kept: each once, from friends still here; of plays, each friend's latest within
     * [PLAYS_KEPT_MS] (the cards and every play are in the history).
     */
    private fun HuddleState.received(read: List<Pair<String, Message>>, now: Long): HuddleState {
        var state = this
        for ((friendId, message) in read) {
            val friend = state.friends.firstOrNull { it.id == friendId } ?: continue
            // A friend's clock may be ahead: nothing is kept as from later than now.
            val at = minOf(message.at, now)
            // A now is live only ([live]), and when they last played once they stop ([fetch]); a Camp's state goes to the
            // Camp only ([plugged]), each one read; so does a member's HERE (cm1): one heard twice says the same, and its id
            // kept every 30 s would write and push others out; and a member's reactions, so a burst of them never pushes a
            // card's out of [Friend.seen].
            if (message is Message.Now || message is Message.CampState || message is Message.CampReact || (message as? Message.CampSignal)?.type == CampSignalType.HERE) continue
            if (message is Message.Play) {
                // Each friend's latest play only (every play is in the history, [fetch]); the one just read first, so it wins
                // a tie (two cut to now from a clock ahead: read in order, the later is the newer). Plays are many: their ids go
                // apart from those of cards and goodbyes.
                state = state.copy(
                    plays = latestPlays(listOf(FriendPlay(friendId, at, message.song, message.favourite)) + state.plays),
                    friends = state.friends.map { if (it.id == friendId) it.copy(seenPlays = (it.seenPlays + message.id).takeLast(SEEN_PLAYS_MAX)) else it },
                )
                continue
            }
            if (message.id in friend.seen) continue
            val seen = friend.copy(seen = (friend.seen + message.id).takeLast(SEEN_MAX))
            state = state.copy(friends = state.friends.map { if (it.id == friendId) seen else it })
            state = when (message) {
                // In the history already ([fetch]).
                is Message.Share -> state
                is Message.Play, is Message.Now -> state
                is Message.Profile -> state.profiled(seen, message, now)
                is Message.Bye -> state.parted(seen, now, listOf(seen.inBox, seen.outBox))
                is Message.CampState, is Message.CampSignal, is Message.CampReact -> state
            }
        }
        return state.copy(plays = state.plays.filter { now - it.at <= PLAYS_KEPT_MS })
    }

    /**
     * This state with [friend] gone [at] (their goodbye, or removed): a past friend under the name you saw them by, their
     * keys and mailboxes, their latest play (it is in the history) and what waits to go to them let go, [boxes] to be
     * dropped from the server ([HuddleState.dropping]). A card of theirs
     * not in the history yet stays to move there ([moved]), as the history is kept. They know this phone's wake-up address:
     * it is let go too, so a new one is made and told to the friends left ([PushAddress]), and [partings] counts them.
     */
    private fun HuddleState.parted(friend: Friend, at: Long, boxes: List<String>): HuddleState = copy(
        friends = friends.filterNot { it.id == friend.id },
        past = past + PastFriend(friend.id, friend.shownName, at),
        plays = plays.filterNot { it.friend == friend.id },
        outbox = outbox.filterNot { it.box == friend.outBox },
        joined = joined - friend.id,
        push = null,
        dropping = dropping + boxes,
    ).also { partings++ }

    /**
     * This state with [friend]'s [profile]: their new name, under a stand-in while another friend goes by it, and asked for
     * another (again) when it changed to a taken one; told once it is free again; whether they ask you for another; and
     * answered with yours when they first say who they are or tell a newer level than you knew.
     */
    private fun HuddleState.profiled(friend: Friend, profile: Message.Profile, now: Long): HuddleState {
        val others = friends.filter { it.id != friend.id }
        val taken = when {
            others.none { sameName(it.shownName, profile.name) } -> null
            // The same name again (case aside): as it was, never a newcomer's stand-in for a name they had before you named
            // another so.
            sameName(profile.name, friend.name) -> friend.taken
            // Another friend's name: a stand-in of that one, not of the name they had.
            else -> standIn(profile.name, others)
        }
        // Who they are is set once, from their first word of it: a later profile never makes them someone else (another friend).
        // Their wake-up address and level as their newest profile tells: none is none (no Firebase on their phone).
        val updated = friend.copy(name = profile.name, taken = taken, asksNewName = profile.taken, self = friend.self ?: profile.self, push = profile.push, level = profile.level)
        // Told who they are for the first time, or a newer level than you knew (they updated): told who you are back, as an
        // older KJB of theirs may have let yours go. Their answer tells a level you know by then, so it is not answered.
        val learned = friend.self == null && profile.self != null && self != null
        val answer = if (learned || profile.level > friend.level || (profile.name != friend.name && taken != null) || (friend.taken != null && taken == null)) profile(updated, this, now) else null
        return copy(
            friends = friends.map { if (it.id == friend.id) updated else it },
            outbox = if (answer == null) outbox else outbox.filterNot { it.kind == Kind.PROFILE && it.box == friend.outBox } + answer,
        ).twinless(now)
    }

    /**
     * This state without a second friend who is one you had already ([Friend.self], user 2026-11-25): from a new invite
     * one of you joined before their KJB knew who the other was. The one added first stays, with your history; the other,
     * added within [INVITE_KEPT_MS] of [now] (as such a join is; never a friend of long standing, whatever another
     * friend's KJB says), goes quietly: no past friend, nothing sent, the card their invite brought with them ([fetch]
     * lets their history go), their mailboxes dropped ([HuddleState.dropping]), as the friend's KJB lets its own go once it
     * learns who you are.
     */
    private fun HuddleState.twinless(now: Long): HuddleState {
        val twins = friends.filterIndexed { at, friend -> friend.self != null && now - friend.addedAt <= INVITE_KEPT_MS && friends.take(at).any { it.self == friend.self } }
        if (twins.isEmpty()) return this
        val ids = twins.map { it.id }.toSet()
        val boxes = twins.map { it.outBox }.toSet()
        return copy(
            friends = friends - twins.toSet(),
            inbox = inbox.filterNot { it.friend in ids },
            plays = plays.filterNot { it.friend in ids },
            outbox = outbox.filterNot { it.box in boxes },
            joined = joined - ids,
            dropping = dropping + twins.flatMap { listOf(it.inBox, it.outBox) },
        )
    }

    private fun newId(bytes: Int): String = HuddleCrypto.encode(ByteArray(bytes).also(random::nextBytes))

    private fun keptMs(kind: Kind): Long = when (kind) {
        // A now never waits in the outbox ([listening]).
        Kind.PLAY, Kind.NOW, Kind.CAMP, Kind.SIGNAL -> DAY_MS
        Kind.CARD, Kind.PROFILE -> MONTH_MS
    }

    companion object {
        /** How often KJB asks while in front without a read to hold: no friends yet (user 2026-11-22). */
        const val FAST_MS: Long = 30_000

        /** How long an inbox read is held while KJB is in front, at most (huddle-server holds up to 25 s). */
        const val WAIT_MS: Long = 25_000

        /** Your nows within this of each other go as the last of them: a burst of skips, a pause and a play. */
        const val NOW_GAP_MS: Long = 500

        /** How long a now waits for its song's cover read; one read later goes with the song's next now that plays. */
        const val COVER_WAIT_MS: Long = 300

        /** A song's cover goes once it kept playing this long: a song skipped sooner sends none. */
        const val COVER_AFTER_MS: Long = 5_000

        /**
         * After a now without an answer, the waits before each new try to the friends it missed: 2 s, 5 s, 15 s, 30 s, 60 s,
         * the last under 2 minutes after it, so a pause still lands before a friend lets the "playing" before it go (150 s).
         */
        private val NOW_RETRY_MS: List<Long> = listOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L)
        const val HOUR_MS: Long = 60 * 60_000L
        private const val DAY_MS: Long = 24 * HOUR_MS
        private const val MONTH_MS: Long = 30 * DAY_MS

        /** How long a sent card waits for Undo before it goes: the toast's time. */
        const val UNDO_MS: Long = 5_000

        /** After a sync or a card without an answer, the waits before each new try: 30 s, 2 min, 10 min; then as usual. */
        val RETRY_MS: List<Long> = listOf(30_000L, 2 * 60_000L, 10 * 60_000L)

        /** A message that does not open is read again at this many syncs, unacknowledged, before it goes. */
        const val NOT_OPENED_RETRIES: Int = 3

        /** An invite nobody joined goes after a week, as the server's does. */
        const val INVITE_KEPT_MS: Long = 7 * DAY_MS

        /**
         * Friends' plays are kept a year in the history (user 2026-11-23, "What <name> played"); Suggestions read the last
         * 30 days of them ("this week", "a friend loves this").
         */
        const val PLAYS_KEPT_MS: Long = 365 * DAY_MS

        /** A card fits the link when its JSON is at most this long: about one song with a note. */
        private const val LINK_CARD_MAX_BYTES: Int = 600
        private const val INVITES_MAX: Int = 20

        /** Joins waiting for the server's answer: a few at most, the oldest let go. */
        private const val JOINS_MAX: Int = 20

        /** The newest cards friends sent that [inbox] reads: the page's Sent to you, its badges and the start screen's card. */
        private const val INBOX_MAX: Int = 100
        private const val SEEN_MAX: Int = 200

        /** As many as the server keeps of a box's plays (huddle-server LIMITS.mailboxPlays): any it can hand again. */
        private const val SEEN_PLAYS_MAX: Int = 500
        private const val MESSAGE_ID_BYTES: Int = 16
        private const val FRIEND_ID_BYTES: Int = 8

        /** Who a phone is ([HuddleState.self]): as [Invites.SELF] reads it. */
        private const val SELF_BYTES: Int = 16

        /** An invite's owner id: random, as the server's ids are 32 bytes (43 characters). */
        private const val OWNER_ID_BYTES: Int = 32
    }
}

/**
 * The friend [invite] is from, already: its own join (a second tap on the link), or who made it ([Invite.self]: a new
 * invite from a friend, user 2026-11-25), never by name; null for someone new.
 */
fun HuddleState.friendBy(invite: Invite): Friend? {
    val joinId = Invites.joinId(invite.token, invite.publicKey)
    return friends.firstOrNull { it.joinId == joinId || (invite.self != null && it.self == invite.self) }
}

/** Whether two names are one in a friend list: case aside (both are clean already, [Invites.cleanName]). */
private fun sameName(a: String, b: String): Boolean = a.equals(b, ignoreCase = true)

/**
 * The name KJB shows for a newcomer whose [name] one of [friends] goes by: "<name> 2", or the first number free, also of
 * a stand-in under the name you gave a friend (shown again once you take that back).
 */
private fun standIn(name: String, friends: List<Friend>): String =
    generateSequence(2) { it + 1 }.map { "$name $it" }.first { candidate ->
        friends.none { friend -> listOfNotNull(friend.shownName, friend.taken).any { sameName(it, candidate) } }
    }

/**
 * Friends' plays for Suggestions (handoff/sg1-interfaces.md, section 3): what [huddle]'s history keeps, mapped to
 * Suggestions' own form.
 */
class HuddleFriends(private val huddle: Huddle) : FriendsSource {
    override suspend fun since(from: Long): List<SuggestionsPlay> = huddle.playsSince(from).map(::suggestionsPlayOf)
}

/** A friend's [play] in Suggestions' form (Insights read it so too): a length not known is none. */
private fun suggestionsPlayOf(play: FriendPlay): SuggestionsPlay =
    SuggestionsPlay(play.friend, play.song.title, play.song.artist, play.song.album, play.song.durationMs.takeIf { it > 0 }, play.at, play.favourite)

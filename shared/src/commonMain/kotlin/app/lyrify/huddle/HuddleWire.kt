package app.lyrify.huddle

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * A message waiting in a mailbox: the server's [seq] in it (its message id), the sealed [data] (base64url), and [at] when
 * the server got it, on this phone's clock (from the server's own clock, so a phone clock that is off changes nothing).
 */
data class Posted(val seq: Long, val data: String, val at: Long)

/** How an invite stands on the server. */
sealed interface InviteStatus {
    data object Waiting : InviteStatus

    /** A friend accepted it, with [data]: their public key and sealed hello. */
    data class Accepted(val data: String) : InviteStatus

    /** Expired, deleted, or never made. */
    data object Gone : InviteStatus
}

/**
 * How taking an invite back on the server went (`invites/cancel`): [Gone] nobody had accepted it, and now nobody can
 * (taken back here, expired or never made); [Accepted] a friend did first, with [Accepted.data] as a status gives it;
 * [Used] its maker's KJB read that accept already. [NoRoute]: a server from before the route answered its own not_found.
 */
sealed interface CancelAnswer {
    data class Accepted(val data: String) : CancelAnswer

    data object Used : CancelAnswer

    data object Gone : CancelAnswer

    data object NoRoute : CancelAnswer
}

/**
 * How accepting an invite on the server went: [TAKEN] someone accepted first, [USED] someone accepted first and its maker
 * read it, [GONE] it expired or its maker took it back.
 */
enum class JoinAnswer { JOINED, TAKEN, USED, GONE, NO_ANSWER }

/**
 * How a send (or a mailbox drop, [HuddleServer.dropBoxes]) went: [REFUSED] is the server's no (the friend's mailbox is
 * full, or the message too big), not a missing answer. [WAKE_GONE]: posted, but the wake-up address sent with it is no
 * phone's any more (Firebase's UNREGISTERED, spec 4): KJB forgets it until the friend's next profile.
 */
enum class PostAnswer { POSTED, REFUSED, NO_ANSWER, WAKE_GONE }

/**
 * One reading of the server's clock (spec 2.4, a Camp's clock samples): asked at [sentNanos], the server's [serverMs]
 * (its epoch millis, a fraction of one too), back at [backNanos]; both nanos on this phone's monotonic clock. Its round
 * trip is `backNanos - sentNanos`, the server's clock `serverMs - (sentNanos + backNanos) / 2` ahead of the phone's.
 */
data class ClockSample(val sentNanos: Long, val serverMs: Double, val backNanos: Long)

/**
 * The server's clock, as the mailbox answers KJB gets anyway say it (their `now`), run on by [ticks], this phone's nanos since
 * boot, which nobody sets. In memory only: unknown till the first answer since KJB started.
 */
class ServerTime(private val ticks: () -> Long) {
    /** The server's epoch millis when [ticks] began. */
    private val began = MutableStateFlow<Long?>(null)

    fun heard(now: Long?) {
        if (now != null) began.value = now - ticks() / 1_000_000
    }

    fun now(): Long? = began.value?.let { it + ticks() / 1_000_000 }

    /** Returns once an answer said it. */
    suspend fun known() {
        began.first { it != null }
    }
}

/**
 * Where 4.2's parts plug into Huddle (spec 7, lane A1): a friend's Camp state ([Message.CampState], each one read) and
 * signal ([Message.CampSignal], once), and each card ([Message.Share], once, after it is in the history), are handed to
 * every part plugged in ([Huddle.plug]): the Camp (lane A3), song files (lane A2, the cards with a file) and the
 * notifications (lane A5, huddle/HuddlePush.kt). Called after the sync step that read them, as the server got them, outside
 * Huddle's lock.
 */
fun interface HuddleFeatures {
    suspend fun received(friend: Friend, message: Message)
}

/**
 * Huddle's server as KJB uses it (huddle-server/API.md, lane hs1): invite slots and mailboxes of sealed messages, no
 * accounts. Knowing an id is the right to use it. Never throws: no answer reads as null, false or NO_ANSWER.
 */
interface HuddleServer {
    /** Makes the invite slot [invite], which only [owner] reads and deletes; false without it. */
    suspend fun createInvite(invite: String, owner: String): Boolean

    suspend fun acceptInvite(invite: String, data: String): JoinAnswer

    suspend fun inviteStatus(owner: String): InviteStatus?

    suspend fun deleteInvite(owner: String): Boolean

    /** Takes the invite [owner] made back, saying whether a friend accepted it first; null without an answer. */
    suspend fun cancelInvite(owner: String): CancelAnswer?

    /** Posts [data] of [kind] in [box]; with [wake] (the friend's [Friend.push]) the server wakes their phone (spec 4). */
    suspend fun send(box: String, kind: Kind, data: String, wake: String? = null): PostAnswer

    /**
     * The messages waiting in [boxes], by box (a box without any is left out), oldest first, each box's only [after] its
     * seq there. With [waitMs] and none waiting, it answers once one lands in a box, or empty after [waitMs].
     */
    suspend fun inbox(boxes: List<String>, after: Map<String, Long> = emptyMap(), waitMs: Long = 0): Map<String, List<Posted>>?

    /** Deletes each box's messages up to its seq. */
    suspend fun ack(upTo: Map<String, Long>): Boolean

    /** Deletes [boxes] and what waits in them: POSTED, or REFUSED when the server will never take the request. */
    suspend fun dropBoxes(boxes: List<String>): PostAnswer

    /** One reading of the server's clock (`clock`), for a Camp's clock samples; null without an answer. */
    suspend fun serverClock(): ClockSample?
}

/** How making an invite went. */
sealed interface Invited {
    data class Link(val text: String) : Invited

    /** Your name is not set yet: KJB asks for it first. */
    data object NoName : Invited

    /** Huddle's server did not answer: no invite was made. */
    data object NoAnswer : Invited

    /** A friend request in a Camp (F2) not made: [Camp.REQUESTS_MAX] of yours are open already. */
    data object Full : Invited
}

/** How accepting an invite went. */
sealed interface Accepted {
    /** Friends now; [received]: the id of the card that came with the invite, in your inbox. */
    data class Joined(val friend: Friend, val received: String? = null) : Accepted

    /** Already friends: through this invite (a second tap on the link), or with whoever made it, a friend's new invite ([friendBy]). */
    data class Already(val friend: Friend) : Accepted

    /** Someone else used the invite first. */
    data object Taken : Accepted

    /** The invite was used, and its maker's KJB read who joined: this link opens nothing any more. */
    data object Used : Accepted

    /** The invite is older than a week, or its maker took it back. */
    data object Expired : Accepted

    /** Your own invite. */
    data object Own : Accepted

    /** Your name is not set yet: KJB asks for it first. */
    data object NoName : Accepted

    /** Huddle's server did not answer: nothing was made, the link can be tried again. */
    data object NoAnswer : Accepted
}

/** How cancelling an invite went. */
sealed interface Cancelled {
    /** Gone from this phone and the server: the link opens nothing any more. */
    data object Done : Cancelled

    /**
     * A friend had accepted it already: they are added, as at the next sync, not taken back. A friend request's says so
     * of a friend you had already too.
     */
    data class Joined(val friend: Friend) : Cancelled

    /** Huddle's server did not answer, or the friend could not be written: the invite stays. */
    data object NoAnswer : Cancelled
}

package app.lyrify.huddle

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Firebase's addresses as KJB's wake-ups use them (Android's FirebaseTokens; a fake in tests). Never throws. */
interface PushTokens {
    /** Firebase was started in this run of KJB, or is asked to and has not answered yet, so an address it gave may be known to friends. */
    val started: Boolean

    /** This phone's wake-up address, made when there is none; null without one (no setup, no network). */
    suspend fun token(): String?

    /** Deletes this phone's address, so the next [token] is a new one; false when it could not be deleted. */
    suspend fun deleteToken(): Boolean
}

/**
 * This phone's wake-up address ([Friend.push] on friends' phones): made once Huddle has a friend (Firebase is not started
 * before), told to every friend in a profile ([Huddle.setPush]) and to each new one at the join. A friend who goes knows
 * it, so Huddle lets it go ([HuddleState.push] null) and a new one is made ([PushTokens.deleteToken]) and told to the
 * friends left.
 */
class PushAddress(
    private val huddle: Huddle,
    private val tokens: PushTokens,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) {
    /** One [check] at a time: two at once (KJB starting as it comes to the front) would each make one and delete the other's. */
    private val addressing = Mutex()

    /** Held by [newToken]'s one retry: a new address that comes while it waits joins it, never starts another. */
    private val retrying = Mutex()

    /**
     * Firebase's new address for this phone, as it tells of one by itself: kept and told to every friend on this part's
     * scope, so Firebase's thread, which also brings the wake-ups, never waits on the server (council c2). One huddle.json
     * could not keep is tried again as [keep] tries, with the address Firebase has then, so an older one never
     * replaces a newer (council c2 round 2): by one retry at a time, the first after [RETRY_MS], and only while an address
     * is kept. With none kept, [keep] is already trying, and a retry here would delete the new address
     * ([check]), so Firebase would make another and call this again (council c2 round 3). One kept that the server did
     * not take is told by [keep], which the changed address starts (council c2 round 4). One told before the last goodbye
     * is not kept after it. [counts]: asked of Huddle's state first ([SwiftTokens.telling]).
     */
    fun newToken(token: String, counts: (HuddleState) -> Boolean = { true }): Job {
        val gone = huddle.partings
        return scope.launch {
            val state = huddle.state.first()
            if (!counts(state) || huddle.setPush(token, over = state, gone = gone) || huddle.state.first().push == null || !retrying.tryLock()) return@launch
            try {
                delay(RETRY_MS)
                untilAddressed(whileKept = true)
            } finally {
                retrying.unlock()
            }
        }
    }

    /**
     * Keeps this phone's wake-up address made and told as Huddle's friends and address change; runs until cancelled. An
     * old address that could not be deleted, or one Firebase did not give (no network), is tried again after [RETRY_MS],
     * then twice as long each time up to [RETRY_MAX_MS]: a friend who went must not keep one that wakes this phone, and
     * friends learn the new one without KJB being opened.
     */
    suspend fun keep() = untilAddressed()

    /**
     * [check] until it is done, after [RETRY_MS], then twice as long each time up to [RETRY_MAX_MS], or at once when the
     * friends or the address change, also when one went during the try: a friend who goes must not keep a live address for
     * the rest of a wait. Once done, the same change is waited for, but [whileKept] ends there.
     */
    private suspend fun untilAddressed(whileKept: Boolean = false) {
        var wait = RETRY_MS
        while (true) {
            // Read before the try, so a change while it tells the address ends the wait at once (one it made does too, once).
            val key = huddle.state.first().let { it.friends.isNotEmpty() to it.push }
            val gone = huddle.partings
            // Planted, never to land: what changes next comes between the two looks at the friends.
            if (lookBetween && (!tokens.started || key.second != null)) withTimeoutOrNull(10_000) { huddle.state.first { (it.friends.isNotEmpty() to it.push) != key } }
            val done = check(whileKept)
            if (done && whileKept) return
            val changed: suspend () -> Unit = { huddle.state.first { huddle.partings != gone || (it.friends.isNotEmpty() to it.push) != key } }
            // No time limit once done: off the main thread the iPhone wakes ten times a second for as long as one runs.
            if (done) changed() else withTimeoutOrNull(wait) { changed() }
            wait = if (done) RETRY_MS else (wait * 2).coerceAtMost(RETRY_MAX_MS)
        }
    }

    /**
     * Without an address ([HuddleState.push] null: none yet, or a friend who went knew it) Firebase's goes and a new one is
     * made, once Firebase runs; then, with friends as the try began and still after the delete, the address Firebase has now
     * is told ([Huddle.setPush], nothing when it is the one told) and the outbox posted, so a profile the server did not
     * take is sent with [keep]'s waits (council c2 round 4). False when the old address could not be deleted, or, with
     * friends, Firebase gave none, it could not be written or the server did not answer. [whileKept] ([newToken]'s
     * retry): done once none is kept, as [keep] makes one then and a second try beside it would delete one more (Grok
     * review, c2fix round 3).
     */
    suspend fun check(whileKept: Boolean = false): Boolean = addressing.withLock {
        val gone = huddle.partings
        val state = huddle.state.first()
        if (whileKept && state.push == null) return@withLock true
        if (state.push == null && (state.friends.isNotEmpty() || tokens.started) && !tokens.deleteToken()) {
            log("huddle push: the old wake-up address could not be deleted, tried again later")
            return@withLock false
        }
        // None as the try began: maybe nothing was deleted, so who joined since is told by the next try, not the old address.
        if (state.friends.isEmpty() || huddle.state.first().friends.isEmpty()) return@withLock true
        val token = tokens.token() ?: run {
            log("huddle push: no wake-up address (no_answer), tried again later")
            return@withLock false
        }
        if (!huddle.setPush(token, over = state, gone = gone)) {
            log("huddle push: wake-up address not kept (not_written, or a friend went), tried again")
            return@withLock false
        }
        // Told once the profile went: setPush of the address kept tells nobody, so one the server did not take is sent here,
        // and one a friend's full mailbox refused stays in the outbox, tried again with these waits (c2 r5).
        (huddle.flush() && huddle.state.first().outbox.none { it.kind == Kind.PROFILE }).also { told -> if (!told) log("huddle push: wake-up address not told (no_answer or refused), tried again later") }
    }

    companion object {
        /** The first wait before an old address is deleted again ([keep]), and the longest. */
        const val RETRY_MS: Long = 60_000
        private const val RETRY_MAX_MS: Long = 60 * 60_000
    }
}

@kotlin.concurrent.Volatile
internal var lookBetween = false

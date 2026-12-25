package app.lyrify.huddle

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/**
 * Firebase Messaging on the iPhone, as KJBApp.swift holds it: Kotlin cannot reach the SDK, so Swift asks for each step on
 * the main thread and answers by a call, on any.
 */
interface SwiftFirebase {
    /** Starts Firebase, once however often it is asked; false on a build without its config. */
    fun start(answer: (Boolean) -> Unit)

    /**
     * Asks Apple for this phone's push token and hands it to Firebase; with no network iOS may never answer. Asked again
     * before each address: also true once Firebase holds the token, whenever that came.
     */
    fun register(answer: (Boolean) -> Unit)

    /** Firebase's address for this phone, made when there is none; null without one. */
    fun token(answer: (String?) -> Unit)

    /**
     * Messaging.deleteToken's error, null once the address is deleted: its raw NSError.code, also one outside the public
     * enum ([SwiftTokens] reads 6), and 0 for an error of another domain.
     */
    fun deleteToken(answer: (Int?) -> Unit)
}

/**
 * The iPhone's [PushTokens], over [firebase]. Each step is waited for only so long, as one that never answers would keep
 * [PushAddress] from its next try; an answer that comes later is let go, but for whether Firebase runs ([started]).
 */
class SwiftTokens(private val firebase: SwiftFirebase) : PushTokens {
    @Volatile
    override var started = false
        private set

    /**
     * No address is left that friends may know: one Firebase tells by itself is new. As it starts, it tells again the one
     * kept from a run before.
     */
    @Volatile
    private var deleted = false

    /** Those done in this run of KJB. */
    @Volatile
    private var deletes = 0

    /**
     * Asked as Firebase tells an address by itself, answered once Huddle's state is read: whether it counts. With none kept
     * it does only once the one before was deleted; one told before a delete done meanwhile went with it.
     */
    fun telling(): (HuddleState) -> Boolean {
        val before = deletes
        return { state -> deletes == before && (state.push != null || deleted) }
    }

    override suspend fun token(): String? {
        if (!start() || answered(REGISTER_MS, firebase::register) != true) return null
        return answered(ANSWER_MS, firebase::token)?.also { deleted = false }
    }

    override suspend fun deleteToken(): Boolean {
        val done = start() && answered(ANSWER_MS) { answer -> firebase.deleteToken { error -> answer(error == null || error == NO_CHECK_IN) } } == true
        if (done) {
            deletes++
            deleted = true
        }
        return done
    }

    private suspend fun start(): Boolean {
        started = true
        return answered(ANSWER_MS) { answer ->
            firebase.start { runs ->
                started = runs
                answer(runs)
            }
        } == true
    }

    private suspend fun <T> answered(withinMs: Long, ask: ((T) -> Unit) -> Unit): T? = withTimeoutOrNull(withinMs) {
        CompletableDeferred<T>().also { answer -> ask { answer.complete(it) } }.await()
    }

    private companion object {
        /**
         * Firebase holds no check-in: it was never asked for an address here, so there is none to delete
         * (FIRMessagingTokenOperation.m; not in its public errors). It reads the check-in from the keychain as it starts, which
         * is closed until the first unlock after a restart: started before that, it says so with an address live.
         */
        const val NO_CHECK_IN: Int = 6
        const val REGISTER_MS: Long = 10_000

        /**
         * Past Firebase's own minute for a request. A first address takes two of them, so on a bad network it may come later:
         * it is kept then only if Firebase tells it by itself ([PushAddress.newToken]), as the next try deletes it.
         */
        const val ANSWER_MS: Long = 90_000
    }
}

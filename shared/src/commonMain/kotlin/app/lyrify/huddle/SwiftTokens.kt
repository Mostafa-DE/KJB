package app.lyrify.huddle

import kotlinx.coroutines.CompletableDeferred

/**
 * Firebase Messaging on the iPhone, as KJBApp.swift holds it: Kotlin cannot reach the SDK, so Swift does each step on the
 * main thread and answers by a call.
 */
interface SwiftFirebase {
    /** Firebase was started in this run of KJB. */
    val started: Boolean

    /** Starts Firebase, once; false on a build without its config. */
    fun start(answer: (Boolean) -> Unit)

    /** Asks Apple for this phone's push token and hands it to Firebase; with no network iOS may never answer. */
    fun register(answer: (Boolean) -> Unit)

    /** Firebase's address for this phone, made when there is none; null without one. */
    fun token(answer: (String?) -> Unit)

    fun deleteToken(answer: (Boolean) -> Unit)
}

/** The iPhone's [PushTokens], over [firebase]. */
class SwiftTokens(private val firebase: SwiftFirebase) : PushTokens {
    override val started: Boolean get() = firebase.started

    override suspend fun token(): String? = answered(firebase::token)

    override suspend fun deleteToken(): Boolean = answered(firebase::deleteToken)

    private suspend fun <T> answered(ask: ((T) -> Unit) -> Unit): T = CompletableDeferred<T>().also { answer -> ask { answer.complete(it) } }.await()
}

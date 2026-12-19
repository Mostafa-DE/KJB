package app.lyrify.player

import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The answer to a headset's or a car's play after KJB was closed: [items] once [ready] says the queues and the library
 * are read, [none] when it says the library cannot be read, when that takes longer than [timeoutMs], or when [scope]
 * ends first. Never left waiting.
 */
fun <T> resumption(scope: CoroutineScope, timeoutMs: Long, none: T, ready: suspend () -> Boolean, items: () -> T): ListenableFuture<T> {
    val result = SettableFuture.create<T>()
    scope.launch { result.set(if (withTimeoutOrNull(timeoutMs) { ready() } == true) items() else none) }
        // Cancelled (the service ended), or set already: set does nothing then.
        .invokeOnCompletion { result.set(none) }
    return result
}

/** How long a headset's play after KJB was closed waits for the queues and the library. */
const val RESUME_WAIT_MS: Long = 10_000

/** [afterError] done on [engine]: on to the next song from its start, or stopped where it is, or nothing while a Camp's follower drives it. */
fun skipAfterError(engine: PlaybackEngine, next: Int, failedInARow: Int, following: Boolean = false): AfterError =
    afterError(next, failedInARow, engine.loaded.size, following).also { step ->
        when (step) {
            is AfterError.Skip -> engine.seek(step.index, 0)
            AfterError.Stop -> engine.setPlayWhenReady(false)
            AfterError.Wait -> Unit
        }
    }

/**
 * The queue played to its end with Repeat off ([EngineListener.onEnded]) on [engine]: it waits at its first song, paused,
 * a pause of the player's own, never the user's (a host's Camp goes on, cs1 item 12). While a live Camp's follower drives
 * it ([following]), as it is: the end is the Camp's to go on from (the follower puts the Camp's next song on), and a pause
 * made here would be taken for the member's own (camp-sync-audit.md 8).
 */
fun parkAtEnd(engine: PlaybackEngine, following: Boolean) {
    if (following) return
    engine.pauseAtQueueEnd()
    engine.seek(0, 0)
}

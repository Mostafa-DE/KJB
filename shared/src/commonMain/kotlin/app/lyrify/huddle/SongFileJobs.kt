package app.lyrify.huddle

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** The phone's network as song files use it: none, one paid by use (mobile data, a hotspot), or Wi-Fi. */
internal enum class FileNetwork { NONE, METERED, WIFI }

/**
 * Song files' uploads and downloads on the iPhone, where Android has a WorkManager job for each (SongFileWorker): one runner
 * per file and direction, in [scope], so only while KJB runs; [SongFiles.resume] asks for them all again. A runner waits for
 * its [network], and stops as that goes. It begins no part while KJB is not [open], in front or playing (F-22): what is under
 * way is finished, and the run goes on from there. A run to be tried again waits a minute, then twice as long each time, up
 * to an hour. [AT_ONCE] run at a time, uploads and downloads together, in the order they were asked for; a Camp's song is
 * not among them, as [SongFiles.fetch] runs its own download.
 */
internal class SongFileJobs(
    private val scope: CoroutineScope,
    private val network: StateFlow<FileNetwork>,
    private val open: StateFlow<Boolean>,
    private val log: (String) -> Unit,
    /** The first wait before a run is tried again. */
    private val retryMs: Long = RETRY_MS,
    /** One run of a file ([SongFiles.upload], [SongFiles.receive]), which calls `between` where it may stop. */
    private val run: suspend (fileId: String, sending: Boolean, between: suspend () -> Unit) -> FileStep,
) {
    private data class Transfer(val fileId: String, val sending: Boolean)

    private class Runner(var wifiOnly: Boolean) {
        var job: Job? = null

        /** A run is under way: else it waits, and the next ask starts it again, unless it is [queued]. */
        var running = false

        /** It waits for its turn only, and keeps its place when asked for again. */
        var queued = false

        /** The run asked for after this one: whether on Wi-Fi only. */
        var next: Boolean? = null
    }

    private val lock = SynchronizedObject()

    /** Under [lock], as all they hold. */
    private val runners = HashMap<Transfer, Runner>()

    private val turns = Semaphore(AT_ONCE)

    /**
     * [fileId]'s download: one waiting starts again now, on the new network; one running takes it for its next try, but is
     * followed by another run when asked to ([follow]), or when it may use any network and the new ask is for Wi-Fi only
     * (a have it's ack, then the file itself), as Android's jobs are.
     */
    fun receive(fileId: String, wifiOnly: Boolean, follow: Boolean) = ask(Transfer(fileId, sending = false), wifiOnly, follow)

    /** [fileId]'s upload, on any network: one waiting starts again now, one running goes on. */
    fun send(fileId: String) = ask(Transfer(fileId, sending = true), wifiOnly = false, follow = false)

    private fun ask(transfer: Transfer, wifiOnly: Boolean, follow: Boolean) = synchronized(lock) {
        val now = runners[transfer]
        if (now?.running == true) {
            if (follow || (wifiOnly && !now.wifiOnly)) now.next = wifiOnly else now.wifiOnly = wifiOnly
        } else if (now?.queued == true) {
            now.wifiOnly = wifiOnly
        } else {
            now?.job?.cancel()
            val runner = Runner(wifiOnly)
            runners[transfer] = runner
            runner.job = scope.launch {
                try {
                    go(transfer, runner)
                } finally {
                    synchronized(lock) { if (runners[transfer] === runner) runners.remove(transfer) }
                }
            }
        }
    }

    private suspend fun go(transfer: Transfer, runner: Runner) {
        var wait = retryMs
        while (true) {
            combine(network, open) { network, open -> open && network.takes(runner) }.first { it }
            // Another took its place meanwhile.
            if (!synchronized(lock) { (runners[transfer] === runner).also { runner.queued = it } }) return
            val step = turns.withPermit {
                synchronized(lock) {
                    runner.queued = false
                    runner.running = true
                }
                // Its network may have gone while it stood in line, or KJB from the front.
                if (open.value && network.value.takes(runner)) attempt(transfer, runner) else null
            }
            val over = synchronized(lock) {
                runner.running = false
                if (step == FileStep.DONE || step == FileStep.FAILED) {
                    val next = runner.next
                    // Under one lock with the look, so an ask that comes now starts a runner of its own.
                    if (next == null) runners.remove(transfer) else runner.wifiOnly = next
                    runner.next = null
                    wait = retryMs
                    next == null
                } else {
                    false
                }
            }
            if (over) return
            if (step == FileStep.RETRY) {
                delay(wait)
                wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
            }
        }
    }

    /** One run; null for one its network left, which goes on as soon as there is one again. */
    private suspend fun attempt(transfer: Transfer, runner: Runner): FileStep? = try {
        coroutineScope {
            var left = false
            val work = async { run(transfer.fileId, transfer.sending) { open.first { it } } }
            val watch = launch {
                network.first { !it.takes(runner) }
                left = true
                work.cancel()
            }
            try {
                work.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                if (left) null else FileStep.RETRY
            } finally {
                watch.cancel()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("song file: its run failed (${e::class.simpleName})")
        FileStep.FAILED
    }

    private fun FileNetwork.takes(runner: Runner): Boolean = this == FileNetwork.WIFI || (this == FileNetwork.METERED && !synchronized(lock) { runner.wifiOnly })

    private companion object {
        const val AT_ONCE = 3
        const val RETRY_MS: Long = 60_000
        const val RETRY_MAX_MS: Long = 60 * 60_000
    }
}

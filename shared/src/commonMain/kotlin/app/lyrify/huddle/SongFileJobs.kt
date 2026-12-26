package app.lyrify.huddle

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import okio.IOException

/** The phone's network as song files use it: none, one paid by use (mobile data, a hotspot) or in Low Data Mode, or Wi-Fi. */
internal enum class FileNetwork { NONE, METERED, WIFI }

/**
 * Song files' uploads and downloads on the iPhone, where Android has a WorkManager job for each (SongFileWorker): one runner
 * per file and direction, in [scope], so only while KJB runs; [SongFiles.resume] asks for them all again. A runner waits for
 * its [network], and stops as that goes. It begins no part while KJB is not [open], in front or playing (F-22): what is under
 * way is finished, and the run goes on from there. A run to be tried again waits a minute, then twice as long each time, up
 * to an hour. [AT_ONCE] move bytes at a time, uploads and downloads together, nearly in the order they were asked for, as each
 * runner gets in line on its own. One that only waits, for an answer or for a part not uploaded yet, gives its place back and
 * gets in line again ([Turn]). A Camp's files don't stand in that line: its download is run by [SongFiles.fetch], and its
 * upload takes one of the Camp's own [AT_ONCE] places beside it ([send]), the one it plays soonest first ([order]).
 */
internal class SongFileJobs(
    private val scope: CoroutineScope,
    private val network: StateFlow<FileNetwork>,
    private val open: StateFlow<Boolean>,
    private val log: (String) -> Unit,
    /** The first wait before a run is tried again. */
    private val retryMs: Long = RETRY_MS,
    /** The files sent, as a Camp comes to need them: read each time one of its places is free, as its queue is then. */
    private val order: () -> List<String> = { emptyList() },
    /** One run of a file ([SongFiles.upload], [SongFiles.receive]) in its turn, which calls `between` where it may stop. */
    private val run: suspend (fileId: String, sending: Boolean, turn: FileTurn, between: suspend () -> Unit) -> FileStep,
) {
    private data class Transfer(val fileId: String, val sending: Boolean)

    private enum class Place { LINE, CAMP }

    private inner class Runner(fileId: String, wifiOnly: Boolean, first: Boolean) {
        val wifiOnly = MutableStateFlow(wifiOnly)

        /** A Camp needs it: it goes by the Camp's places, also when it is asked for again without the Camp. */
        val first = MutableStateFlow(first)
        val turn = Turn(fileId, this.first)
        var job: Job? = null

        /** Its run under way began on Wi-Fi only. */
        var beganOnWifi = false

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

    /** How many uploads hold one of a Camp's places, beside the [turns], and those that wait for one, as they were asked for. */
    private var camps = 0
    private val waiting = ArrayList<Turn>()

    /**
     * [fileId]'s download: one waiting starts again now, on the new network; one running takes it for its next try, but is
     * followed by another run when asked to ([follow]), or when it began on any network and the new ask is for Wi-Fi only
     * (a have it's ack, then the file itself), as Android's jobs are. One that began on Wi-Fi only is so again at once.
     */
    fun receive(fileId: String, wifiOnly: Boolean, follow: Boolean) = ask(Transfer(fileId, sending = false), wifiOnly, follow)

    /**
     * [fileId]'s upload, on any network: one waiting starts again now, one running goes on. [first]: a Camp needs it, so it
     * takes one of the Camp's places, also one in line already; one that has a place there keeps it while the Camp has none free.
     */
    fun send(fileId: String, first: Boolean = false) = ask(Transfer(fileId, sending = true), wifiOnly = false, follow = false, first)

    private fun ask(transfer: Transfer, wifiOnly: Boolean, follow: Boolean, first: Boolean = false) = synchronized(lock) {
        val now = runners[transfer]
        if (first && now != null) {
            now.first.value = true
            now.turn.toCamp()
        }
        if (now?.running == true) {
            if (wifiOnly && now.beganOnWifi) now.wifiOnly.value = true
            if (follow || (wifiOnly && !now.wifiOnly.value)) now.next = wifiOnly else now.wifiOnly.value = wifiOnly
        } else if (now?.queued == true) {
            now.wifiOnly.value = wifiOnly
        } else {
            now?.job?.cancel()
            val runner = Runner(transfer.fileId, wifiOnly, first || now?.first?.value == true)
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
            combine(network, open, runner.wifiOnly) { network, open, wifiOnly -> open && network.takes(wifiOnly) }.first { it }
            synchronized(lock) { runner.queued = true }
            val step = try {
                runner.turn.take()
                synchronized(lock) {
                    runner.queued = false
                    runner.running = true
                    runner.beganOnWifi = runner.wifiOnly.value
                }
                // Its network may have gone while it stood in line.
                if (network.value.takes(runner.wifiOnly.value)) attempt(transfer, runner) else null
            } finally {
                runner.turn.leave()
            }
            val over = synchronized(lock) {
                runner.running = false
                if (step == FileStep.DONE || step == FileStep.FAILED) {
                    val next = runner.next
                    // Under one lock with the look, so an ask that comes now starts a runner of its own.
                    if (next == null) runners.remove(transfer) else runner.wifiOnly.value = next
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
            val work = async { run(transfer.fileId, transfer.sending, runner.turn) { open.first { it } } }
            val watch = launch {
                combine(network, runner.wifiOnly) { network, wifiOnly -> network.takes(wifiOnly) }.first { !it }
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
    } catch (e: IOException) {
        // A disk full or a part out of reach: over in a while, maybe.
        log("song file: its run stopped (${e::class.simpleName})")
        FileStep.RETRY
    } catch (e: Exception) {
        log("song file: its run failed (${e::class.simpleName})")
        FileStep.FAILED
    }

    private fun FileNetwork.takes(wifiOnly: Boolean): Boolean = this == FileNetwork.WIFI || (this == FileNetwork.METERED && !wifiOnly)

    /** Under [lock]: each free place of a Camp's to the one it plays soonest, then to the one asked for first. */
    private fun next() {
        while (camps < AT_ONCE && waiting.isNotEmpty()) {
            val order = order()
            waiting.minBy { turn -> order.indexOf(turn.fileId).let { if (it < 0) order.size else it } }.give()
        }
    }

    /** One runner's place among the [turns], or among a Camp's for one that goes [first], taken by one coroutine at a time. */
    private inner class Turn(val fileId: String, private val first: StateFlow<Boolean>) : FileTurn {
        /** Under [lock], as [first] turns true. */
        private var held: Place? = null

        /** Completed as it is given one of a Camp's places. */
        private var given = CompletableDeferred<Unit>()

        override fun leave() = synchronized(lock) {
            val was = held
            held = null
            if (was == Place.LINE) turns.release()
            if (was == Place.CAMP) {
                camps--
                next()
            }
        }

        /** Under [lock]: one of a Camp's places is its own. */
        fun give() {
            waiting -= this
            camps++
            held = Place.CAMP
            given.complete(Unit)
        }

        /** Under [lock]: its run under way goes on in one of a Camp's places, or where it is with none free. */
        fun toCamp() {
            if (held == Place.LINE && camps < AT_ONCE) {
                turns.release()
                give()
            }
        }

        override suspend fun take() {
            if (synchronized(lock) { held == null && !first.value }) {
                coroutineScope {
                    val taking = launch {
                        turns.acquire()
                        synchronized(lock) { if (first.value) turns.release() else held = Place.LINE }
                    }
                    val past = launch {
                        first.first { it }
                        taking.cancel()
                    }
                    taking.join()
                    past.cancel()
                }
            }
            val place = synchronized(lock) {
                if (held != null) return@synchronized null
                given = CompletableDeferred()
                waiting += this
                next()
                given
            }
            try {
                place?.await()
            } finally {
                synchronized(lock) { waiting -= this }
            }
            // KJB may have left the front meanwhile; no other could go on then either.
            open.first { it }
        }
    }

    private companion object {
        const val AT_ONCE = 3
        const val RETRY_MS: Long = 60_000
        const val RETRY_MAX_MS: Long = 60 * 60_000
    }
}

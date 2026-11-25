package app.lyrify.huddle

import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** How long [HuddleSocket] waits for each thing (spec 1.4); shorter in tests. */
data class SocketTimes(
    val pingMs: Long = 20_000,
    val stepMs: Long = 1_000,
    val maxStepMs: Long = 30_000,
    val steadyMs: Long = 60_000,
    val failWindowMs: Long = 2 * 60_000L,
    val fallbackMs: Long = 5 * 60_000L,
    val lingerMs: Long = 60_000,
    val answerMs: Long = 15_000,
    val readyMs: Long = 10_000,
)

class HuddleSocket(
    private val url: String,
    private val userAgent: String,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val ticks: () -> Long = System::nanoTime,
    private val jitter: () -> Double = Math::random,
    private val times: SocketTimes = SocketTimes(),
    private val client: OkHttpClient = OkHttpClient.Builder().pingInterval(times.pingMs, TimeUnit.MILLISECONDS).build(),
) {
    fun open() {
    }

    fun close() {
    }

    fun networkChanged() {
    }

    suspend fun inbox(boxes: List<String>, after: Map<String, Long>, waitMs: Long): Map<String, List<Posted>>? = null

    suspend fun send(box: String, kind: Kind, data: String, wake: String?): PostAnswer? = null

    suspend fun ack(upTo: Map<String, Long>): Boolean? = null

    suspend fun serverClock(): ClockSample? = null

    companion object {
        fun backoffMs(failures: Int, jitter: Double, times: SocketTimes = SocketTimes()): Long = 0
    }
}

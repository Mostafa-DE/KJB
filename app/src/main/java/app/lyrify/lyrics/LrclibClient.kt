package app.lyrify.lyrics

import app.lyrify.huddle.HttpAnswer
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HttpRequest
import app.lyrify.huddle.UrlConnectionHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/** One LRCLIB record, as returned by `/api/get` and `/api/search`. Durations are in seconds. */
@Serializable
data class LrclibRecord(
    val id: Long,
    val trackName: String = "",
    val artistName: String = "",
    val albumName: String? = null,
    val duration: Double? = null,
    val instrumental: Boolean = false,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
) {
    val hasSyncedLyrics: Boolean get() = !instrumental && !syncedLyrics.isNullOrBlank()
    val hasPlainLyrics: Boolean get() = !plainLyrics.isNullOrBlank()
}

/** An LRCLIB answer. Failures that are expected (overload, network) are values, not exceptions. */
sealed interface LrclibResult {
    data class Found(val records: List<LrclibRecord>) : LrclibResult

    /**
     * `/api/get` has no such track, or LRCLIB refused the request for good ([LrclibResponses.refused]): asked again, it
     * would answer the same.
     */
    data object NotFound : LrclibResult

    /**
     * Overloaded, offline or garbled: worth asking again later. [cause] is for the log: a status code or an exception
     * class name, never an exception's message (it can quote the address, which holds the song).
     */
    data class Transient(val cause: String) : LrclibResult
}

/**
 * How urgent a lookup is. HIGH: the track playing and the next few; LOW: the rest of the
 * queue, swept in the background and spaced wider to go easy on LRCLIB.
 */
enum class Lane(val spacingMs: Long) {
    HIGH(spacingMs = 500),
    LOW(spacingMs = 1_500),
}

/**
 * LRCLIB (https://lrclib.net). Requests carry only artist, title, album and duration;
 * nothing that identifies the user. [Lane] sets how far apart requests are.
 */
interface LrclibClient {
    /** Exact lookup by signature; LRCLIB accepts durations within about 2 s. */
    suspend fun get(artist: String, title: String, album: String?, durationSeconds: Long, lane: Lane): LrclibResult

    /** Search by title and artist, or by title alone when [artist] is null (up to about 20 records). */
    suspend fun search(title: String, artist: String?, lane: Lane): LrclibResult

    /** One record by its LRCLIB id (`/api/get/{id}`): the request carries the id alone. */
    suspend fun byId(id: Long, lane: Lane): LrclibResult
}

/**
 * The app's LRCLIB client over [http], one request at a time app-wide (one instance per process), each
 * [Lane.spacingMs] after the previous one. Redirects are not followed, so requests never leave [base]. A cancelled
 * request ends its exchange at once, so it frees the gate at once instead of at its timeout.
 */
class HttpLrclibClient(
    private val userAgent: String,
    private val base: String = LrclibUrls.BASE,
    private val gate: RequestGate = RequestGate { System.nanoTime() / NANOS_PER_MILLI },
    private val http: HttpPort = UrlConnectionHttp(),
    /** A refused request's status code; never the address, which holds the song. */
    private val log: (String) -> Unit = {},
) : LrclibClient {
    override suspend fun get(artist: String, title: String, album: String?, durationSeconds: Long, lane: Lane): LrclibResult =
        fetch(LrclibUrls.get(base, artist, title, album, durationSeconds), lane, LrclibResponses::get)

    override suspend fun search(title: String, artist: String?, lane: Lane): LrclibResult =
        fetch(LrclibUrls.search(base, title, artist), lane, LrclibResponses::search)

    override suspend fun byId(id: Long, lane: Lane): LrclibResult = fetch(LrclibUrls.byId(base, id), lane, LrclibResponses::get)

    private suspend fun fetch(url: String, lane: Lane, interpret: (Int, String?) -> LrclibResult): LrclibResult =
        gate.run(lane.spacingMs) { request(url, interpret) }

    private suspend fun request(url: String, interpret: (Int, String?) -> LrclibResult): LrclibResult {
        val headers = mapOf("User-Agent" to userAgent, "Accept" to "application/json")
        val request = HttpRequest("GET", url, headers, null, TIMEOUT_MS, TIMEOUT_MS, MAX_BODY_BYTES) { it == HttpURLConnection.HTTP_OK }
        return when (val answer = http.exchange(request)) {
            is HttpAnswer.Answered -> {
                val code = answer.status
                if (code != HttpURLConnection.HTTP_NOT_FOUND && LrclibResponses.refused(code)) log("LRCLIB refused a request (HTTP $code): not found, not asked again")
                when {
                    code != HttpURLConnection.HTTP_OK -> interpret(code, null)
                    else -> answer.body?.let { interpret(code, it.decodeToString()) } ?: LrclibResult.Transient("response over $MAX_BODY_BYTES bytes")
                }
            }
            HttpAnswer.Unsent -> LrclibResult.Transient("unsent")
            is HttpAnswer.Failed -> LrclibResult.Transient(answer.cause.toString())
        }
    }

    companion object {
        /** A record is a few KiB and a search at most ~20 of them; anything near this is not LRCLIB answering. */
        const val MAX_BODY_BYTES: Int = 2 * 1024 * 1024
        private const val TIMEOUT_MS: Int = 15_000
        private const val NANOS_PER_MILLI: Long = 1_000_000

        /** The port the client asks through: it disconnects every exchange when it ends. Tests pass a fake [open]. */
        fun http(open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection }): HttpPort =
            UrlConnectionHttp(keepsConnections = true, open = open)
    }
}

/** All of [input] if it holds at most [maxBytes], else null (reading stops just past the cap). */
internal fun readCapped(input: InputStream, maxBytes: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(BUFFER_BYTES)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return out.toByteArray()
        out.write(buffer, 0, read)
        if (out.size() > maxBytes) return null
    }
}

private const val BUFFER_BYTES: Int = 8 * 1024

/** Runs [run] blocks one at a time, each starting at least its spacing after the previous one ended. */
class RequestGate(private val now: () -> Long) {
    private val mutex = Mutex()

    /** End of the previous block; only read and written while holding [mutex]. */
    private var lastEnd: Long? = null

    /** Held for the spacing and [block] only: callers back off outside it. */
    suspend fun <T> run(spacingMs: Long, block: suspend () -> T): T = mutex.withLock {
        lastEnd?.let { delay(it + spacingMs - now()) }
        try {
            block()
        } finally {
            lastEnd = now()
        }
    }
}

internal object LrclibUrls {
    const val BASE: String = "https://lrclib.net"

    fun get(base: String, artist: String, title: String, album: String?, durationSeconds: Long): String =
        "$base/api/get?" + query("artist_name" to artist, "track_name" to title, "album_name" to album, "duration" to durationSeconds.toString())

    fun byId(base: String, id: Long): String = "$base/api/get/$id"

    fun search(base: String, title: String, artist: String?): String =
        "$base/api/search?" + if (artist == null) query("q" to title) else query("track_name" to title, "artist_name" to artist)

    private fun query(vararg params: Pair<String, String?>): String =
        params.mapNotNull { (name, value) -> value?.let { "$name=${URLEncoder.encode(it, "UTF-8")}" } }.joinToString("&")
}

private const val HTTP_UNPROCESSABLE: Int = 422

/** HTTP status and body to a result: a readable 200 is found, a [refused] request not found, anything else transient. */
internal object LrclibResponses {
    fun get(code: Int, body: String?): LrclibResult = when {
        code == HttpURLConnection.HTTP_OK -> parse(body) { listOf(LrclibJson.record(it)) }
        refused(code) -> LrclibResult.NotFound
        else -> LrclibResult.Transient("HTTP $code")
    }

    fun search(code: Int, body: String?): LrclibResult = when {
        code == HttpURLConnection.HTTP_OK -> parse(body, LrclibJson::records)
        refused(code) -> LrclibResult.NotFound
        else -> LrclibResult.Transient("HTTP $code")
    }

    /**
     * A status LRCLIB answers the same however often it is asked: the lookup takes it as not found, never retried. Any
     * other 4xx means later, as a 5xx does: a CDN in front of LRCLIB can answer 403 while it blocks bots or rate-limits.
     */
    fun refused(code: Int): Boolean = code in REFUSED

    /** Bad request, not found, gone, address too long, unprocessable. */
    private val REFUSED: Set<Int> = setOf(
        HttpURLConnection.HTTP_BAD_REQUEST,
        HttpURLConnection.HTTP_NOT_FOUND,
        HttpURLConnection.HTTP_GONE,
        HttpURLConnection.HTTP_REQ_TOO_LONG,
        HTTP_UNPROCESSABLE,
    )

    private inline fun parse(body: String?, read: (String) -> List<LrclibRecord>): LrclibResult {
        if (body == null) return LrclibResult.Transient("no body")
        return try {
            LrclibResult.Found(read(body))
        } catch (e: IllegalArgumentException) {
            // SerializationException is an IllegalArgumentException: an HTML error page, a wrong shape.
            LrclibResult.Transient("unreadable response: ${e.javaClass.simpleName}")
        }
    }
}

internal object LrclibJson {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    fun record(body: String): LrclibRecord = json.decodeFromString(LrclibRecord.serializer(), body)

    fun records(body: String): List<LrclibRecord> = json.decodeFromString(ListSerializer(LrclibRecord.serializer()), body)
}

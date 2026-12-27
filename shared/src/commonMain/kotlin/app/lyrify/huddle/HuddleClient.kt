@file:kotlin.jvm.JvmName("HuddleClientShared")

package app.lyrify.huddle

import app.lyrify.ConcurrentMap
import app.lyrify.backup.JsonFields.flag
import app.lyrify.backup.JsonFields.int
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.long
import app.lyrify.backup.JsonFields.text
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * One HTTP exchange as the shared clients ask it (design 5.4): [method] to [url] with [headers] and [body], [connectMs] to
 * connect and [readMs] for the answer, at most [maxBytes] of the answer read, and only for a status [readsBodyOf] takes;
 * never a cache, never a redirect followed. A PUT's body (a bucket part) streams with its length; any other goes
 * buffered, so the platform may send it again on a stale connection.
 */
class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray?,
    val connectMs: Int,
    val readMs: Int,
    val maxBytes: Int,
    val readsBodyOf: (status: Int) -> Boolean,
)

/** What an [HttpPort] exchange came to. */
sealed interface HttpAnswer {
    /**
     * The server's [status] and [headers] (by lower-case name, the last value of each), and its [body]: empty for none and
     * for one not read, null when it was longer than the request's maxBytes.
     */
    class Answered(val status: Int, val headers: Map<String, String>, val body: ByteArray?) : HttpAnswer

    /** Nothing went: not a URL with a host, or the platform could not start the request. */
    data object Unsent : HttpAnswer

    /**
     * It went and no answer came (no network, a timeout), or the body failed to read after the [status] and [headers]
     * came (null and empty before them); [cause] names the error, for the log, and [timedOut] says the platform gave up
     * waiting (to connect or to read).
     */
    class Failed(val cause: String?, val status: Int? = null, val headers: Map<String, String> = emptyMap(), val timedOut: Boolean = false) : HttpAnswer
}

/** HTTP under the shared clients (design 5.4): each phone's own, one call per exchange, never throwing but to cancel. */
fun interface HttpPort {
    suspend fun exchange(request: HttpRequest): HttpAnswer
}

/**
 * [HuddleServer] over HTTPS on [host], as huddle-server/API.md has it: every call a POST of JSON to `/api/v1/...`, ids
 * only in the body (never in a URL a log could keep), 15 s timeouts (a held inbox read gets its wait on top), no redirect
 * followed, at most [MAX_ANSWER_BYTES] read. A 502, or a 503 without the server's own error, is Railway restarting: tried
 * once more after [RETRY_MS]. A 5xx or no network is no answer, and the next sync tries again; a 429 is no answer, and
 * that endpoint is not asked again until its Retry-After is over ([MAX_WAIT_MS] at most), the others as before (a send
 * of a now, a Camp's state or a signal apart from the other sends, as the server counts them apart). The log gets the
 * call's name, its status and a reason code only. Song files' routes ([FileServer], from 4.2) go the same way; their
 * parts go to and come from the bucket's presigned links ([Bucket]): HTTPS only, as they are, a minute at most, the link
 * never logged.
 */
class HuddleClient(
    private val host: String,
    private val userAgent: String,
    private val http: HttpPort,
    private val clock: () -> Long,
    /** The phone's clock in nanos (KJB's: since boot, deep sleep counted), around a reading of the server's ([clock]). */
    private val ticks: () -> Long,
    private val log: (String) -> Unit = {},
    /** Told the server's clock by each inbox answer. */
    private val time: ServerTime = ServerTime(ticks),
) : HuddleServer, FileServer, Bucket {
    override suspend fun createInvite(invite: String, owner: String): Boolean =
        call("invites/create", body(INVITE to JsonPrimitive(invite), OWNER to JsonPrimitive(owner)))?.code == CREATED

    override suspend fun acceptInvite(invite: String, data: String): JoinAnswer {
        val answer = call("invites/accept", body(INVITE to JsonPrimitive(invite), DATA to JsonPrimitive(data))) ?: return JoinAnswer.NO_ANSWER
        return when {
            answer.code == OK -> JoinAnswer.JOINED
            // Used and read by its maker (a 4.3 server); any other 409 is taken, as before.
            answer.code == CONFLICT && answer.json?.text(ERROR) == USED -> JoinAnswer.USED
            answer.code == CONFLICT -> JoinAnswer.TAKEN
            // The server's own not_found only: a 404 without it (Railway's edge) never reached the server.
            answer.code == NOT_FOUND && answer.json?.text(ERROR) == NOT_FOUND_ERROR -> JoinAnswer.GONE
            else -> JoinAnswer.NO_ANSWER
        }
    }

    override suspend fun inviteStatus(owner: String): InviteStatus? {
        val answer = call("invites/status", body(OWNER to JsonPrimitive(owner))) ?: return null
        if (answer.code == NOT_FOUND && answer.json?.text(ERROR) == NOT_FOUND_ERROR) return InviteStatus.Gone
        val json = answer.json?.takeIf { answer.code == OK } ?: return null
        return when (json.text(STATE)) {
            WAITING -> InviteStatus.Waiting
            ACCEPTED -> json.text(DATA)?.let { InviteStatus.Accepted(it) }
            else -> null
        }
    }

    override suspend fun deleteInvite(owner: String): Boolean = call("invites/delete", body(OWNER to JsonPrimitive(owner)))?.code == OK

    override suspend fun cancelInvite(owner: String): CancelAnswer? {
        val answer = call("invites/cancel", body(OWNER to JsonPrimitive(owner))) ?: return null
        // A server before the route answers its own not_found, as for any unknown path; a 404 without it never reached it.
        if (answer.code == NOT_FOUND && answer.json?.text(ERROR) == NOT_FOUND_ERROR) return CancelAnswer.NoRoute
        val json = answer.json?.takeIf { answer.code == OK } ?: return null
        return when (json.text(STATE)) {
            ACCEPTED -> json.text(DATA)?.let(CancelAnswer::Accepted)
            USED -> CancelAnswer.Used
            CANCELLED, GONE -> CancelAnswer.Gone
            else -> null
        }
    }

    override suspend fun send(box: String, kind: Kind, data: String, wake: String?): PostAnswer {
        val answer = call(
            "messages/send",
            JsonObject(
                buildMap {
                    put(MAILBOX, JsonPrimitive(box))
                    put(KIND, JsonPrimitive(kind.name.lowercase()))
                    put(DATA, JsonPrimitive(data))
                    wake?.let { put(WAKE, JsonPrimitive(it)) }
                },
            ).toString(),
            quiet = if (kind in COUNTED_APART) "messages/send ${kind.name.lowercase()}" else "messages/send",
        )
        return when {
            answer == null -> PostAnswer.NO_ANSWER
            // Firebase said the address is no phone's any more (spec 4): posted all the same.
            answer.code == CREATED && answer.json?.text(WAKE) == GONE -> PostAnswer.WAKE_GONE
            answer.code == CREATED -> PostAnswer.POSTED
            // A full mailbox, a message too big, a request the server cannot take: the same send would fail again soon. A full
            // store is no answer for now: the server takes messages again once it has cleared old ones.
            answer.code in REFUSALS -> PostAnswer.REFUSED
            else -> PostAnswer.NO_ANSWER
        }
    }

    override suspend fun inbox(boxes: List<String>, after: Map<String, Long>, waitMs: Long): Map<String, List<Posted>>? {
        val began = ticks()
        val read = LinkedHashMap<String, MutableList<Posted>>()
        // Once a page came, what was read is kept, and the next sync asks again: the server keeps a play until its ack (D12).
        var answered = false
        // Held on the server only by the first call, and only when one call asks every box.
        var wait = if (boxes.distinct().size <= MAX_IDS) waitMs else 0
        for (chunk in boxes.distinct().chunked(MAX_IDS)) {
            // Each box's cursor ("after"): the seq it was read to, then the server's last while it has more for it; a box is
            // asked again only then.
            var asking: Map<String, String?> = chunk.associateWith { after[it]?.toString() }
            repeat(MAX_PAGES) {
                if (asking.isEmpty()) return@repeat
                val ask = JsonArray(asking.map { (box, after) -> JsonObject(buildMap { put(MAILBOX, JsonPrimitive(box)); after?.let { put(AFTER, JsonPrimitive(it)) } }) })
                // It acks plays once Huddle kept them, so no page's after lets one go (D12).
                val json = call("messages/inbox", JsonObject(buildMap { put(MAILBOXES, ask); put(ACKS, JsonArray(listOf(JsonPrimitive(PLAYS)))); if (wait > 0) put(WAIT, JsonPrimitive(wait)) }).toString(), waitMs = wait)?.takeIf { it.code == OK }?.json
                wait = 0
                val pages = json?.get(MAILBOXES) as? JsonArray ?: return read.takeIf { answered }
                answered = true
                val serverNow = json.long(NOW).also(time::heard)
                val more = HashMap<String, String?>()
                for (element in pages) {
                    val one = element as? JsonObject ?: continue
                    val box = one.text(MAILBOX)?.takeIf { it in asking } ?: continue
                    val messages = (one[MESSAGES] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    messages.forEach { message ->
                        val seq = message.text(ID)?.toLongOrNull() ?: return@forEach
                        // Its age by the server's own clock, so a phone clock that is off changes nothing.
                        val ageMs = serverNow?.let { now -> message.long(SENT_AT)?.let { now - it } }?.coerceAtLeast(0) ?: 0
                        message.text(DATA)?.let { read.getOrPut(box) { ArrayList() } += Posted(seq, it, clock() - ageMs) }
                    }
                    if ((one[MORE] as? JsonPrimitive)?.content == "true") more[box] = messages.lastOrNull()?.text(ID) ?: asking[box]
                }
                asking = more
            }
        }
        // Nothing came well before the wait was up: a server that holds no read (one before `wait`, or one holding all it
        // can) is waited out here, so KJB never asks again and again. On the phone's monotonic clock, never past waitMs: a
        // wall clock set back or on changes nothing (council c2).
        if (read.isEmpty() && waitMs > 0) delay((waitMs - (ticks() - began) / 1_000_000).coerceAtMost(waitMs))
        return read
    }

    override suspend fun ack(upTo: Map<String, Long>): Boolean = upTo.entries.chunked(MAX_IDS).all { chunk ->
        val acks = JsonArray(chunk.map { (box, last) -> JsonObject(mapOf(MAILBOX to JsonPrimitive(box), UP_TO to JsonPrimitive(last.toString()))) })
        call("messages/ack", body(ACKS to acks))?.code == OK
    }

    override suspend fun dropBoxes(boxes: List<String>): PostAnswer {
        val answers = boxes.distinct().chunked(MAX_IDS).map { chunk -> call("mailboxes/delete", body(MAILBOXES to JsonArray(chunk.map(::JsonPrimitive)))) }
        return when {
            answers.all { it?.code == OK } -> PostAnswer.POSTED
            // A request the server cannot take is refused for good, as a send's (council c2 round 2): never asked again. A 404
            // only with the server's not_found, a 401/403/410 only with its error: one without (Railway's edge, a captive
            // portal) never reached the server.
            answers.all { it?.code == OK || it?.code in REFUSALS || (it?.code in DROP_REFUSALS && it?.json?.text(ERROR) != null) || (it?.code == NOT_FOUND && it.json?.text(ERROR) == NOT_FOUND_ERROR) } -> PostAnswer.REFUSED
            else -> PostAnswer.NO_ANSWER
        }
    }

    override suspend fun serverClock(): ClockSample? {
        val sent = ticks()
        val answer = call("clock", body())?.takeIf { it.code == OK } ?: return null
        val back = ticks()
        return (answer.json?.get(NOW) as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.let { ClockSample(sent, it, back) }
    }

    override suspend fun createFile(owner: String, size: Long, recipients: List<FileRecipient>): FileMade {
        val recipientsJson = JsonArray(recipients.map { JsonObject(mapOf(MAILBOX to JsonPrimitive(it.mailbox), TOKEN to JsonPrimitive(it.token))) })
        val answer = call("files/create", body(OWNER to JsonPrimitive(owner), SIZE to JsonPrimitive(size), RECIPIENTS to recipientsJson)) ?: return FileMade.NoAnswer
        val json = answer.json
        return when {
            answer.code == CREATED && json != null -> {
                val urls = links(json) ?: return FileMade.NoAnswer
                FileMade.Made(json.text(FILE) ?: return FileMade.NoAnswer, json.int(PARTS) ?: return FileMade.NoAnswer, json.long(EXPIRES_AT) ?: return FileMade.NoAnswer, urls)
            }
            // Too large, a daily amount used up, the bucket full or not there: the server's no.
            answer.code in FILE_REFUSALS -> FileMade.Refused(json?.text(ERROR))
            else -> FileMade.NoAnswer
        }
    }

    override suspend fun grantFile(owner: String, file: String, recipient: FileRecipient): FileGrant =
        when (call("files/grant", body(OWNER to JsonPrimitive(owner), FILE to JsonPrimitive(file), MAILBOX to JsonPrimitive(recipient.mailbox), TOKEN to JsonPrimitive(recipient.token)))?.code) {
            OK -> FileGrant.GRANTED
            NOT_FOUND -> FileGrant.GONE
            CONFLICT -> FileGrant.FULL
            else -> FileGrant.NO_ANSWER
        }

    override suspend fun doneFile(owner: String, file: String): FileDone {
        val answer = call("files/done", body(OWNER to JsonPrimitive(owner), FILE to JsonPrimitive(file))) ?: return FileDone.NoAnswer
        return when (answer.code) {
            OK -> FileDone.Complete
            NOT_FOUND -> FileDone.Gone
            CONFLICT -> {
                val json = answer.json ?: return FileDone.NoAnswer
                val missing = (json[MISSING] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.content?.toIntOrNull() ?: return FileDone.NoAnswer } ?: return FileDone.NoAnswer
                val urls = links(json)?.takeIf { it.size == missing.size } ?: return FileDone.NoAnswer
                FileDone.Missing(missing, urls)
            }
            else -> FileDone.NoAnswer
        }
    }

    override suspend fun downloadFile(file: String, token: String): FileLinks {
        val answer = call("files/download", body(FILE to JsonPrimitive(file), TOKEN to JsonPrimitive(token))) ?: return FileLinks.NoAnswer
        val json = answer.json
        return when {
            answer.code == OK && json != null -> FileLinks.Ready(
                size = json.long(SIZE) ?: return FileLinks.NoAnswer,
                parts = json.int(PARTS) ?: return FileLinks.NoAnswer,
                expiresAt = json.long(EXPIRES_AT) ?: return FileLinks.NoAnswer,
                complete = json.flag(COMPLETE) == true,
                urls = links(json) ?: return FileLinks.NoAnswer,
            )
            answer.code == NOT_FOUND -> FileLinks.Gone
            else -> FileLinks.NoAnswer
        }
    }

    override suspend fun ackFile(file: String, token: String): Boolean = call("files/ack", body(FILE to JsonPrimitive(file), TOKEN to JsonPrimitive(token)))?.code == OK

    override suspend fun deleteFile(owner: String, file: String): Boolean = call("files/delete", body(OWNER to JsonPrimitive(owner), FILE to JsonPrimitive(file)))?.code == OK

    /** [json]'s `urls`, each text; null when one is not. */
    private fun links(json: JsonObject): List<String>? = (json[URLS] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return null }

    override suspend fun put(url: String, body: ByteArray): Int? = bucket(url, "PUT", mapOf("User-Agent" to userAgent), body) { false }?.status

    // A range is a part at most (1 MiB): within what an answer may be.
    override suspend fun get(url: String, from: Long, to: Long): Got? =
        bucket(url, "GET", mapOf("User-Agent" to userAgent, "Range" to "bytes=$from-$to"), null) { true }?.let { answer -> answer.body?.let { Got(answer.status, it) } }

    /**
     * [method] on the bucket's presigned [url], as it is, under KJB's own User-Agent, never the phone's (no header of
     * KJB's is signed in the link); null for a link that is not HTTPS, or no answer. A redirect is not
     * followed: its status is the answer. The log gets the method and why only, never the link.
     */
    private suspend fun bucket(url: String, method: String, headers: Map<String, String>, body: ByteArray?, readsBodyOf: (Int) -> Boolean): HttpAnswer.Answered? {
        if (!url.startsWith("https://")) return null
        return when (val answer = http.exchange(HttpRequest(method, url, headers, body, TIMEOUT_MS, BUCKET_TIMEOUT_MS, MAX_ANSWER_BYTES, readsBodyOf))) {
            is HttpAnswer.Answered -> answer
            HttpAnswer.Unsent -> null
            is HttpAnswer.Failed -> {
                log("huddle: bucket $method got no answer (${answer.cause})")
                null
            }
        }
    }

    /** By endpoint, no call to it before this time (wall-clock millis): the server asked it to wait (429, Retry-After). */
    private val quietUntil = ConcurrentMap<String, Long>()

    /** What one call answered: its status and its JSON, if any. */
    private class Answer(val code: Int, val json: JsonObject?)

    private fun body(vararg fields: Pair<String, JsonElement>): String = JsonObject(mapOf(*fields)).toString()

    /**
     * POSTs [body] to [endpoint] (`/api/v1/<endpoint>`), once more after a restart's 502 or bare 503; null without an
     * answer. A 429 holds back the calls of its [quiet] name; [waitMs] is how long the server may hold the answer.
     */
    private suspend fun call(endpoint: String, body: String, quiet: String = endpoint, waitMs: Long = 0): Answer? {
        val left = (quietUntil[quiet] ?: 0L) - clock()
        if (left > 0) {
            log("huddle: $quiet not asked (retry_after, ${(left + 999) / 1_000} s left)")
            return null
        }
        val first = exchange(endpoint, body, quiet, waitMs)
        if (first == null || !restarting(first)) return first
        delay(RETRY_MS)
        return exchange(endpoint, body, quiet, waitMs)
    }

    private fun restarting(answer: Answer): Boolean = answer.code == BAD_GATEWAY || (answer.code == SERVICE_UNAVAILABLE && answer.json?.text(ERROR) == null)

    /** One POST; null when nothing usable came back (no network, a redirect, an answer too long). */
    private suspend fun exchange(endpoint: String, body: String, quiet: String, waitMs: Long): Answer? {
        val headers = mapOf("Content-Type" to JSON_TYPE, "Accept" to JSON_TYPE, "User-Agent" to userAgent)
        val request = HttpRequest(POST, "https://$host$API/$endpoint", headers, body.encodeToByteArray(), TIMEOUT_MS, TIMEOUT_MS + waitMs.toInt(), MAX_ANSWER_BYTES) { it !in REDIRECTS }
        val answer = when (val sent = http.exchange(request)) {
            is HttpAnswer.Answered -> sent
            HttpAnswer.Unsent -> return null
            is HttpAnswer.Failed -> {
                // As before A7, a 429's wait counts from its status and headers, whether or not its body then reads.
                holdBack(quiet, sent.status, sent.headers)
                log("huddle: $endpoint got no answer (${sent.cause})")
                return null
            }
        }
        val code = answer.status
        holdBack(quiet, code, answer.headers)
        if (code in REDIRECTS) {
            log("huddle: $endpoint redirected, not followed")
            return null
        }
        val text = answer.body?.decodeToString() ?: run {
            log("huddle: $endpoint answer too long")
            return null
        }
        if (code != OK && code != CREATED) log("huddle: $endpoint answered $code")
        return Answer(code, jsonObject(text))
    }

    /** After a 429, no call of [quiet]'s until its Retry-After is over ([MAX_WAIT_MS] at most). */
    private fun holdBack(quiet: String, status: Int?, headers: Map<String, String>) {
        if (status != TOO_MANY_REQUESTS) return
        headers[RETRY_AFTER]?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { seconds ->
            quietUntil[quiet] = clock() + minOf(seconds, MAX_WAIT_MS / 1_000) * 1_000
        }
    }

    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

    companion object {
        /** The inbox answers about 1 MiB at most (API.md); twice that is not Huddle's server. */
        const val MAX_ANSWER_BYTES: Int = 2 * 1024 * 1024

        /** How long after a restart's 502 or 503 the call is tried again. */
        const val RETRY_MS: Long = 3_000

        /** The longest wait a 429's Retry-After can ask: a day. */
        const val MAX_WAIT_MS: Long = 24 * 60 * 60_000L
        private const val TOO_MANY_REQUESTS = 429
        private const val RETRY_AFTER = "retry-after"
        private const val API = "/api/v1"
        private const val POST = "POST"
        private const val JSON_TYPE = "application/json"
        internal const val TIMEOUT_MS = 15_000

        /** A part's PUT or GET: 1 MiB on a slow network. */
        private const val BUCKET_TIMEOUT_MS = 60_000

        /** Ids one call takes at most (inbox, ack, mailboxes/delete). */
        private const val MAX_IDS = 64

        /** Pages of one inbox read: 100 messages a box each, far more than friends send between two syncs. */
        private const val MAX_PAGES = 10
        private const val OK = 200
        private const val CREATED = 201
        private const val BAD_REQUEST = 400
        private const val UNAUTHORIZED = 401
        private const val FORBIDDEN = 403
        private const val NOT_FOUND = 404
        private const val CONFLICT = 409
        private const val GONE_STATUS = 410
        private const val TOO_LARGE = 413
        private const val UNSUPPORTED_TYPE = 415
        private const val BAD_GATEWAY = 502
        private const val SERVICE_UNAVAILABLE = 503
        private val REDIRECTS = 300..399

        /** Bad request, mailbox full, too large, wrong type: the server's no to this very send. */
        private val REFUSALS = setOf(BAD_REQUEST, CONFLICT, TOO_LARGE, UNSUPPORTED_TYPE)

        /**
         * A drop not allowed or gone (council c2 round 3), as the server's own 404 ([dropBoxes]): a drop is best effort, the
         * server lets the boxes go anyway, so asking again at every sync gains nothing.
         */
        private val DROP_REFUSALS = setOf(UNAUTHORIZED, FORBIDDEN, GONE_STATUS)
        private const val INVITE = "invite"
        private const val OWNER = "owner"
        private const val DATA = "data"
        private const val STATE = "state"
        private const val WAITING = "waiting"
        private const val ACCEPTED = "accepted"
        private const val CANCELLED = "cancelled"
        private const val MAILBOX = "mailbox"
        private const val MAILBOXES = "mailboxes"
        private const val KIND = "kind"
        private const val MESSAGES = "messages"
        private const val ID = "id"
        private const val AFTER = "after"
        private const val MORE = "more"
        private const val ACKS = "acks"
        private const val PLAYS = "plays"
        private const val UP_TO = "upTo"
        private const val WAIT = "wait"
        private const val NOW = "now"
        private const val SENT_AT = "sentAt"
        private const val ERROR = "error"
        private const val NOT_FOUND_ERROR = "not_found"
        private const val USED = "used"
        private const val WAKE = "wake"
        private const val GONE = "gone"
        private const val TOKEN = "token"
        private const val FILE = "file"
        private const val SIZE = "size"
        private const val PARTS = "parts"
        private const val RECIPIENTS = "recipients"
        private const val EXPIRES_AT = "expiresAt"
        private const val URLS = "urls"
        private const val MISSING = "missing"
        private const val COMPLETE = "complete"

        /** `files/create`'s no: bad, too large, a daily amount used up, the bucket full or not there. */
        private val FILE_REFUSALS = setOf(BAD_REQUEST, CONFLICT, TOO_LARGE, TOO_MANY_REQUESTS, SERVICE_UNAVAILABLE)

        /**
         * The kinds whose 429 holds back only their own sends. Nows, Camp states and signals have a window per mailbox of their
         * own; plays share the cards' and profiles' window but have their own day's cap of bytes, the likelier 429, and a
         * card that meets the shared window gets its own 429.
         */
        private val COUNTED_APART = setOf(Kind.NOW, Kind.CAMP, Kind.SIGNAL, Kind.PLAY)
    }
}

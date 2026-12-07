package app.lyrify.huddle

import app.lyrify.backup.SectionJson.flag
import app.lyrify.backup.SectionJson.int
import app.lyrify.backup.SectionJson.jsonObject
import app.lyrify.backup.SectionJson.long
import app.lyrify.backup.SectionJson.text
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.ConcurrentHashMap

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
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    /** The phone's clock in nanos (KJB's: since boot, deep sleep counted), around a reading of the server's ([clock]). */
    private val ticks: () -> Long = System::nanoTime,
    private val open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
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
        // The server lets plays go as it hands them out: once a page came, what was read is kept, and the next sync asks again.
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
                val json = call("messages/inbox", JsonObject(buildMap { put(MAILBOXES, ask); if (wait > 0) put(WAIT, JsonPrimitive(wait)) }).toString(), waitMs = wait)?.takeIf { it.code == OK }?.json
                wait = 0
                val pages = json?.get(MAILBOXES) as? JsonArray ?: return read.takeIf { answered }
                answered = true
                val serverNow = json.long(NOW)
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

    override suspend fun put(url: String, body: ByteArray): Int? = withContext(io) {
        bucket(url, "PUT") { connection ->
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            connection.responseCode
        }
    }

    override suspend fun get(url: String, from: Long, to: Long): Got? = withContext(io) {
        bucket(url, "GET") { connection ->
            connection.setRequestProperty("Range", "bytes=$from-$to")
            val code = connection.responseCode
            val stream = if (code >= HttpURLConnection.HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream
            // A range is a part at most (1 MiB): within what an answer may be.
            Got(code, stream?.use { read(it) ?: return@bucket null } ?: ByteArray(0))
        }
    }

    /**
     * [method] on the bucket's presigned [url], as it is (no header of KJB's is signed in it), [exchange] on the
     * connection; null for a link that is not HTTPS, a redirect, or no answer. The log gets the method and status only,
     * never the link.
     */
    private fun <T> bucket(url: String, method: String, exchange: (HttpURLConnection) -> T?): T? {
        val uri = try {
            URI(url).takeIf { it.scheme == "https" && it.host != null }
        } catch (_: URISyntaxException) {
            null
        } ?: return null
        val connection = try {
            open(uri)
        } catch (_: IOException) {
            return null
        }
        return try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = BUCKET_TIMEOUT_MS
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            // A redirect is not followed: its status is the answer.
            exchange(connection)
        } catch (e: IOException) {
            log("huddle: bucket $method got no answer (${e.javaClass.simpleName})")
            null
        } finally {
            connection.disconnect()
        }
    }

    /** By endpoint, no call to it before this time (wall-clock millis): the server asked it to wait (429, Retry-After). */
    private val quietUntil = ConcurrentHashMap<String, Long>()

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
        val first = withContext(io) { exchange(endpoint, body, quiet, waitMs) }
        if (first == null || !restarting(first)) return first
        delay(RETRY_MS)
        return withContext(io) { exchange(endpoint, body, quiet, waitMs) }
    }

    private fun restarting(answer: Answer): Boolean = answer.code == BAD_GATEWAY || (answer.code == SERVICE_UNAVAILABLE && answer.json?.text(ERROR) == null)

    /** One POST, blocking; null when nothing usable came back (no network, a redirect, an answer too long). */
    private fun exchange(endpoint: String, body: String, quiet: String, waitMs: Long): Answer? {
        val uri = try {
            URI("https", host, "$API/$endpoint", null)
        } catch (_: URISyntaxException) {
            return null
        }
        val connection = try {
            open(uri)
        } catch (_: IOException) {
            return null
        }
        return try {
            connection.requestMethod = POST
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS + waitMs.toInt()
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", JSON_TYPE)
            connection.setRequestProperty("Accept", JSON_TYPE)
            connection.setRequestProperty("User-Agent", userAgent)
            connection.outputStream.use { it.write(body.encodeToByteArray()) }
            val code = connection.responseCode
            if (code == TOO_MANY_REQUESTS) {
                connection.getHeaderField(RETRY_AFTER)?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { seconds ->
                    quietUntil[quiet] = clock() + minOf(seconds, MAX_WAIT_MS / 1_000) * 1_000
                }
            }
            if (code in REDIRECTS) {
                log("huddle: $endpoint redirected, not followed")
                return null
            }
            val stream = if (code >= HttpURLConnection.HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream
            val text = stream?.use {
                read(it)?.decodeToString() ?: run {
                    log("huddle: $endpoint answer too long")
                    return null
                }
            }
            if (code != OK && code != CREATED) log("huddle: $endpoint answered $code")
            Answer(code, text?.let(::jsonObject))
        } catch (e: IOException) {
            log("huddle: $endpoint got no answer (${e.javaClass.simpleName})")
            null
        } finally {
            connection.disconnect()
        }
    }

    /** [input]'s bytes; null when they are more than [MAX_ANSWER_BYTES]. */
    private fun read(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (out.size() + count > MAX_ANSWER_BYTES) return null
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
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
        private const val RETRY_AFTER = "Retry-After"
        private const val API = "/api/v1"
        private const val POST = "POST"
        private const val JSON_TYPE = "application/json"
        private const val TIMEOUT_MS = 15_000

        /** A part's PUT or GET: 1 MiB on a slow network. */
        private const val BUCKET_TIMEOUT_MS = 60_000
        private const val BUFFER_BYTES = 16 * 1024

        /** Ids one call takes at most (inbox, ack, mailboxes/delete). */
        private const val MAX_IDS = 64

        /** Pages of one inbox read: 100 messages a box each, far more than friends send between two syncs. */
        private const val MAX_PAGES = 10
        private const val OK = HttpURLConnection.HTTP_OK
        private const val CREATED = HttpURLConnection.HTTP_CREATED
        private const val NOT_FOUND = HttpURLConnection.HTTP_NOT_FOUND
        private const val CONFLICT = HttpURLConnection.HTTP_CONFLICT
        private const val BAD_GATEWAY = HttpURLConnection.HTTP_BAD_GATEWAY
        private const val SERVICE_UNAVAILABLE = HttpURLConnection.HTTP_UNAVAILABLE
        private val REDIRECTS = 300..399

        /** Bad request, mailbox full, too large, wrong type: the server's no to this very send. */
        private val REFUSALS = setOf(HttpURLConnection.HTTP_BAD_REQUEST, CONFLICT, HttpURLConnection.HTTP_ENTITY_TOO_LARGE, HttpURLConnection.HTTP_UNSUPPORTED_TYPE)

        /**
         * A drop not allowed or gone (council c2 round 3), as the server's own 404 ([dropBoxes]): a drop is best effort, the
         * server lets the boxes go anyway, so asking again at every sync gains nothing.
         */
        private val DROP_REFUSALS = setOf(HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN, HttpURLConnection.HTTP_GONE)
        private const val INVITE = "invite"
        private const val OWNER = "owner"
        private const val DATA = "data"
        private const val STATE = "state"
        private const val WAITING = "waiting"
        private const val ACCEPTED = "accepted"
        private const val MAILBOX = "mailbox"
        private const val MAILBOXES = "mailboxes"
        private const val KIND = "kind"
        private const val MESSAGES = "messages"
        private const val ID = "id"
        private const val AFTER = "after"
        private const val MORE = "more"
        private const val ACKS = "acks"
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
        private val FILE_REFUSALS = setOf(HttpURLConnection.HTTP_BAD_REQUEST, CONFLICT, HttpURLConnection.HTTP_ENTITY_TOO_LARGE, TOO_MANY_REQUESTS, SERVICE_UNAVAILABLE)

        /**
         * The kinds whose 429 holds back only their own sends. Nows, Camp states and signals have a window per mailbox of their
         * own; plays share the cards' and profiles' window but have their own day's cap of bytes, the likelier 429, and a
         * card that meets the shared window gets its own 429.
         */
        private val COUNTED_APART = setOf(Kind.NOW, Kind.CAMP, Kind.SIGNAL, Kind.PLAY)
    }
}

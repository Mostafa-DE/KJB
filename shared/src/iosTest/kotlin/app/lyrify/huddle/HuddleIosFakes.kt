package app.lyrify.huddle

import app.lyrify.sinceBootNanos
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.time.Clock

/** [use] with the port of a stand-in server on 127.0.0.1 made by [module], stopped after. */
internal fun <T> serve(module: Application.() -> Unit, use: suspend (port: Int) -> T): T = runBlocking {
    val server = embeddedServer(CIO, port = 0, host = "127.0.0.1", module = module).start(wait = false)
    try {
        use(server.engine.resolvedConnectors().first().port)
    } finally {
        server.stop(0, 0)
    }
}

/**
 * A stand-in Huddle server in memory (huddle-server/API.md): invite slots and mailboxes, enough for two phones to become
 * friends and post to each other. A message stays until it is acknowledged; a read with a `wait` is held till one lands.
 */
internal fun standInHuddle(): Application.() -> Unit {
    val lock = Mutex()
    // An invite's id: its owner, and what its friend left as they accepted it.
    val invites = HashMap<String, Pair<String, String?>>()
    val boxes = HashMap<String, MutableList<Pair<Long, String>>>()
    val seq = MutableStateFlow(0L)
    // Its clock keeps pace with this phone's own: a date being corrected runs off it.
    val ahead = Clock.System.now().toEpochMilliseconds() * 1_000_000 - sinceBootNanos()
    val empty = JsonObject(emptyMap())
    val notFound = buildJsonObject { put("error", "not_found") }
    return {
        routing {
            post("/api/v1/{endpoint...}") {
                val body = Json.parseToJsonElement(call.receiveText().ifEmpty { "{}" }).jsonObject
                fun text(key: String) = body[key]?.jsonPrimitive?.content
                // A phone waits out the rest of a read not held, and its next read waits behind that one.
                body["wait"]?.jsonPrimitive?.long?.let { wait ->
                    val asks = body["mailboxes"]!!.jsonArray.map { it.jsonObject }.associate { it["mailbox"]!!.jsonPrimitive.content to (it["after"]?.jsonPrimitive?.content?.toLong() ?: 0) }
                    withTimeoutOrNull(wait) { seq.first { lock.withLock { asks.any { (box, after) -> boxes[box].orEmpty().any { it.first > after } } } } }
                }
                val now = Clock.System.now().toEpochMilliseconds()
                val (status, answer) = lock.withLock {
                    val owned = invites.entries.firstOrNull { it.value.first == text("owner") }
                    when (call.parameters.getAll("endpoint")?.joinToString("/")) {
                        "clock" -> 200 to buildJsonObject { put("now", (ahead + sinceBootNanos()) / 1e6) }
                        "invites/create" -> 201 to empty.also { invites[text("invite")!!] = text("owner")!! to null }
                        "invites/accept" -> invites[text("invite")]?.takeIf { it.second == null }?.let { (owner, _) ->
                            invites[text("invite")!!] = owner to text("data")
                            200 to empty
                        } ?: (404 to notFound)
                        "invites/status" -> owned?.value?.let { (_, data) ->
                            200 to buildJsonObject {
                                put("state", if (data == null) "waiting" else "accepted")
                                data?.let { put("data", it) }
                            }
                        } ?: (404 to notFound)
                        "invites/delete" -> 200 to empty.also { owned?.let { invites.remove(it.key) } }
                        "messages/send" -> 201 to empty.also { boxes.getOrPut(text("mailbox")!!) { ArrayList() } += seq.value + 1 to text("data")!!; seq.value++ }
                        "messages/inbox" -> 200 to buildJsonObject {
                            put("now", now)
                            putJsonArray("mailboxes") {
                                for (ask in body["mailboxes"]!!.jsonArray.map { it.jsonObject }) {
                                    val box = ask["mailbox"]!!.jsonPrimitive.content
                                    val after = ask["after"]?.jsonPrimitive?.content?.toLong() ?: 0
                                    val waiting = boxes[box].orEmpty().filter { it.first > after }
                                    if (waiting.isNotEmpty()) addJsonObject {
                                        put("mailbox", box)
                                        putJsonArray("messages") { waiting.forEach { (id, data) -> addJsonObject { put("id", id.toString()); put("data", data); put("sentAt", now) } } }
                                    }
                                }
                            }
                        }
                        "messages/ack" -> 200 to empty.also {
                            for (ack in body["acks"]!!.jsonArray.map { it.jsonObject }) {
                                val upTo = ack["upTo"]!!.jsonPrimitive.content.toLong()
                                boxes[ack["mailbox"]!!.jsonPrimitive.content]?.removeAll { it.first <= upTo }
                            }
                        }
                        "mailboxes/delete" -> 200 to empty.also { body["mailboxes"]!!.jsonArray.forEach { boxes.remove(it.jsonPrimitive.content) } }
                        else -> 404 to notFound
                    }
                }
                call.respondText(answer.toString(), ContentType.Application.Json, HttpStatusCode.fromValue(status))
            }
        }
    }
}

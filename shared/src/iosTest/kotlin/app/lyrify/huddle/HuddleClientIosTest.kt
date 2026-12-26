package app.lyrify.huddle

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.readBuffer
import io.ktor.utils.io.writeByte
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * T-A7-1, P1 to P7 and T-A12-4 for the iPhone's [HttpPort], [KtorHttp], against a stand-in server in the test process
 * (design row I2): HuddleClientTest's port tests in :app, as far as NSURLSession lets them hold, and each named deviation
 * (design 5.4, D1 to D5) pinned where it differs. They run on CI only, on the simulator.
 */
class HuddleClientIosTest {
    @Test
    fun `the HTTP port sends what it is asked and reads the status and headers and body following no redirect`() = serve({
        routing {
            route("/api/v1/invites/create") {
                handle {
                    seen += Seen(call)
                    call.response.header(HttpHeaders.RetryAfter, "7")
                    call.respondText("""{"ok":true}""", status = HttpStatusCode.Created)
                }
            }
            route("/f") { handle { call.response.header(HttpHeaders.Location, "/elsewhere"); call.respondText("moved", status = HttpStatusCode.Found) } }
            route("/elsewhere") { handle { seen += Seen(call); call.respondText("followed") } }
        }
    }) { port ->
        val headers = mapOf("Content-Type" to "application/json", "User-Agent" to "KJB/test")
        val body = """{"invite":"i"}""".encodeToByteArray()
        val made = KtorHttp().exchange(HttpRequest("POST", "http://127.0.0.1:$port/api/v1/invites/create", headers, body, 1_000, 1_000, 1_024) { true }) as HttpAnswer.Answered
        val request = seen.single()
        assertEquals("POST /api/v1/invites/create", request.line)
        assertEquals("application/json", request.headers[HttpHeaders.ContentType])
        assertEquals("KJB/test", request.headers[HttpHeaders.UserAgent])
        assertEquals("${body.size}", request.headers[HttpHeaders.ContentLength])
        assertContentEquals(body, request.body)
        assertEquals(201, made.status)
        assertEquals("7", made.headers["retry-after"])
        assertEquals("""{"ok":true}""", made.body?.decodeToString())

        val moved = KtorHttp().exchange(ask(port, "/f") { it != 302 }) as HttpAnswer.Answered
        assertEquals(302, moved.status)
        assertEquals(0, moved.body?.size, "a body the request does not read")
        assertEquals(1, seen.size, "not followed")
    }

    @Test
    fun `the HTTP port tells neither Huddle's server nor the storage the phone's languages`() = serve({
        routing { route("{...}") { handle { seen += Seen(call); call.respondText("{}") } } }
    }) { port ->
        // As HuddleClient makes them: a call to Huddle's server and a part put on the storage and got from it.
        KtorHttp().exchange(HttpRequest("POST", "http://127.0.0.1:$port/api/v1/messages/inbox", mapOf("Content-Type" to "application/json", "Accept" to "application/json", "User-Agent" to "KJB/test"), "{}".encodeToByteArray(), 1_000, 1_000, 1_024) { true })
        KtorHttp().exchange(HttpRequest("PUT", "http://127.0.0.1:$port/f/x/0000", mapOf("User-Agent" to "KJB/test"), byteArrayOf(1), 1_000, 1_000, 0) { false })
        KtorHttp().exchange(HttpRequest("GET", "http://127.0.0.1:$port/f/x/0000", mapOf("User-Agent" to "KJB/test", "Range" to "bytes=0-1"), null, 1_000, 1_000, 1_024) { true })
        // CI's log shows what else they carry, as it shows no assertion message.
        seen.forEach { println("sent ${it.line} ${it.headers}") }
        assertEquals(listOf("*", "*", "*"), seen.map { it.headers[HttpHeaders.AcceptLanguage] })
    }

    @Test
    fun `the HTTP port reads an error's body and none past its limit and tells no answer from nothing sent`() = serve({
        routing {
            route("/missing") { handle { call.respondText("""{"error":"not_found"}""", status = HttpStatusCode.NotFound) } }
            route("/chunked") { handle { call.respondBytesWriter { writeFully(ByteArray(2_048) { 'a'.code.toByte() }) } } }
        }
    }) { port ->
        val error = KtorHttp().exchange(ask(port, "/missing")) as HttpAnswer.Answered
        assertEquals(404, error.status)
        assertEquals("""{"error":"not_found"}""", error.body?.decodeToString())
        val long = KtorHttp().exchange(ask(port, "/chunked")) as HttpAnswer.Answered
        assertEquals(200, long.status)
        assertNull(long.body, "longer than its limit, with no length header")
        assertEquals(HttpAnswer.Unsent, KtorHttp().exchange(ask(port, "/x", url = "https:///no-host")))
        assertEquals(HttpAnswer.Unsent, KtorHttp().exchange(ask(port, "/x", url = "not a url")))
    }

    @Test
    fun `an exchange never blocks the caller's thread`() {
        val arrived = CompletableDeferred<Unit>()
        val ticked = CompletableDeferred<Unit>()
        serve({
            routing {
                route("/slow") {
                    handle {
                        arrived.complete(Unit)
                        if (withTimeoutOrNull(5_000) { ticked.await() } == null) call.respond(HttpStatusCode.ServiceUnavailable) else call.respondText("ok")
                    }
                }
            }
        }) { port ->
            // P1 on the iPhone (D5): no dispatcher, as NSURLSession never blocks; the server answers only once this one
            // thread has ticked ten times with the request at the server, so a slow runner makes no false failure.
            coroutineScope {
                launch {
                    arrived.await()
                    repeat(10) { delay(10) }
                    ticked.complete(Unit)
                }
                assertEquals(200, (KtorHttp().exchange(ask(port, "/slow", readMs = 10_000)) as HttpAnswer.Answered).status)
            }
        }
    }

    @Test
    fun `a part's PUT reads no answer and an API redirect's is not read and a range reads whatever came`() = serve({
        routing {
            route("/part") { handle { cut(call, HttpStatusCode.OK) } }
            route("/redirect") { handle { cut(call, HttpStatusCode.Found) } }
        }
    }) { port ->
        // P2: each body is read only where the request reads it, so one that fails to read fails only those.
        val part = KtorHttp().exchange(ask(port, "/part", method = "PUT", body = byteArrayOf(1)) { false }) as HttpAnswer.Answered
        assertEquals(200 to 0, part.status to part.body?.size)
        val api = KtorHttp().exchange(ask(port, "/redirect", method = "POST", body = byteArrayOf(1)) { it != 302 }) as HttpAnswer.Answered
        assertEquals(302 to 0, api.status to api.body?.size)
        val range = KtorHttp().exchange(ask(port, "/redirect")) as HttpAnswer.Failed
        assertEquals(302 to false, range.status to range.timedOut)
    }

    @Test
    fun `every body goes with its length`() = serve({
        routing { route("/body") { handle { seen += Seen(call); call.respondText("ok") } } }
    }) { port ->
        // P3 on the iPhone (D4): NSURLSession sends a part and an API call's body alike, each with its length.
        KtorHttp().exchange(ask(port, "/body", method = "PUT", body = byteArrayOf(1, 2, 3)))
        KtorHttp().exchange(ask(port, "/body", method = "POST", body = ByteArray(110)))
        assertEquals(listOf("3" to null, "110" to null), seen.map { it.headers[HttpHeaders.ContentLength] to it.headers[HttpHeaders.TransferEncoding] })
    }

    @Test
    fun `a header sent twice comes joined as NSURLSession joins it`() = serve({
        routing {
            route("/limited") {
                handle {
                    call.response.headers.append(HttpHeaders.RetryAfter, "1")
                    call.response.headers.append(HttpHeaders.RetryAfter, "120")
                    call.respondText("""{"error":"rate_limited"}""", status = HttpStatusCode.TooManyRequests)
                }
            }
        }
    }) { port ->
        // P6 on the iPhone (D2): Android reads the last value, 120; here both come in one, which HuddleClient reads as no wait.
        assertEquals("1, 120", (KtorHttp().exchange(ask(port, "/limited")) as HttpAnswer.Answered).headers["retry-after"])
    }

    @Test
    fun `a status comes with its body's first byte so a body that fails before it has none unless NSURLSession ends it with no error`() = serve({
        routing {
            route("/byte") { handle { call.response.header(HttpHeaders.RetryAfter, "120"); cut(call, HttpStatusCode.TooManyRequests) } }
            route("/none") { handle { call.response.header(HttpHeaders.RetryAfter, "120"); cut(call, HttpStatusCode.TooManyRequests, first = false) } }
        }
    }) { port ->
        // P7 on the iPhone (D1): the status and headers ride along once a byte of the body came; with none, only if
        // NSURLSession ends the cut body with no error, as it did the /byte one on CI.
        val byte = KtorHttp().exchange(ask(port, "/byte")) as HttpAnswer.Failed
        assertEquals(429 to "120", byte.status to byte.headers["retry-after"])
        val none = KtorHttp().exchange(ask(port, "/none")) as HttpAnswer.Failed
        assertContains(setOf(null to null, 429 to "120"), none.status to none.headers["retry-after"])
    }

    @Test
    fun `the HTTP port ends a cancelled exchange at once so a blocked read ends`() = serve({
        routing {
            route("/stuck") {
                handle {
                    call.respondBytesWriter(contentLength = 1_000) {
                        try {
                            repeat(1_000) {
                                writeByte(0)
                                flush()
                                started.complete(Unit)
                                delay(100)
                            }
                        } catch (e: Exception) {
                            dropped.complete(Unit)
                            throw e
                        }
                    }
                }
            }
        }
    }) { port ->
        coroutineScope {
            val exchange = launch { KtorHttp().exchange(ask(port, "/stuck", maxBytes = 1_048_576)) }
            withTimeout(5_000) { started.await() }
            delay(300)
            withTimeout(1_000) { exchange.cancelAndJoin() }
        }
        withTimeout(5_000) { dropped.await() }
    }

    @Test
    fun `the HTTP port tells a timeout before the status or in the body from other failures`() = serve({
        routing {
            route("/late") { handle { delay(2_000); call.respondText("late") } }
            route("/stall") {
                handle {
                    call.respondBytesWriter(contentLength = 10) {
                        writeByte(1)
                        flush()
                        delay(5_000)
                    }
                }
            }
            route("/cut") { handle { cut(call, HttpStatusCode.OK) { answered.await() } } }
        }
    }) { port ->
        val closed = serve({}) { it }
        // G2: readMs alone bounds the wait, with connectMs above the server's 2 s. The two that must not time out get 5 s,
        // and /cut is cut once its status is here, so a slow runner changes neither.
        val cutOff = ask(port, "/cut", readMs = 5_000) { answered.complete(Unit); true }
        val answers = listOf(ask(port, "/late", connectMs = 5_000, readMs = 300), ask(port, "/stall", readMs = 1_000), ask(port, "/x", url = "http://127.0.0.1:$closed/x", readMs = 5_000), cutOff).map { request ->
            KtorHttp().exchange(request) as HttpAnswer.Failed
        }
        assertEquals(listOf(true to null, true to 200, false to null, false to 200), answers.map { it.timedOut to it.status })
    }

    @Test
    fun `the HTTP port reads no body whose length header is over its limit`() = serve({
        routing {
            route("/huge") {
                handle {
                    call.respondBytesWriter(contentLength = 10L * 1_048_576) {
                        try {
                            repeat(160) {
                                writeFully(ByteArray(65_536))
                                flush()
                                delay(50)
                            }
                        } catch (e: Exception) {
                            dropped.complete(Unit)
                            throw e
                        }
                    }
                }
            }
        }
    }) { port ->
        val from = TimeSource.Monotonic.markNow()
        val answer = KtorHttp().exchange(ask(port, "/huge", readMs = 10_000)) as HttpAnswer.Answered
        assertEquals(200, answer.status)
        assertNull(answer.body)
        assertTrue(from.elapsedNow().inWholeMilliseconds < 2_000, "not read to its end")
        withTimeout(5_000) { dropped.await() }
    }

    @Test
    fun `the HTTP port keeps a connection whose answer it read to its end for the next exchange`() = serve({
        routing { route("/a") { handle { seen += Seen(call); call.respondText("read") } } }
    }) { port ->
        // T-A12-4 as far as a test sees URLSession's pool: the second exchange comes from the first one's port.
        val http = KtorHttp()
        repeat(2) { assertEquals("read", (http.exchange(ask(port, "/a")) as HttpAnswer.Answered).body?.decodeToString()) }
        assertEquals(1, seen.map { it.remotePort }.toSet().size, "ports ${seen.map { it.remotePort }}")
    }

    /** What the stand-in server saw of one request. */
    private class Seen(val line: String, val headers: Map<String, String>, val body: ByteArray, val remotePort: Int) {
        companion object {
            suspend operator fun invoke(call: ApplicationCall) = Seen(
                "${call.request.httpMethod.value} ${call.request.uri}",
                call.request.headers.names().associateWith { call.request.headers[it]!! },
                call.receiveChannel().readBuffer().readByteArray(),
                call.request.local.remotePort,
            )
        }
    }

    private val seen = mutableListOf<Seen>()
    private val started = CompletableDeferred<Unit>()
    private val dropped = CompletableDeferred<Unit>()
    private val answered = CompletableDeferred<Unit>()

    /** [status] with 100 bytes said and [first] of them sent, then the connection cut after [wait]. */
    private suspend fun cut(call: ApplicationCall, status: HttpStatusCode, first: Boolean = true, wait: suspend () -> Unit = { delay(100) }) = call.respondBytesWriter(status = status, contentLength = 100) {
        if (first) writeByte(1)
        flush()
        wait()
        error("cut")
    }

    private fun ask(port: Int, path: String, method: String = "GET", body: ByteArray? = null, url: String = "http://127.0.0.1:$port$path", maxBytes: Int = 1_024, connectMs: Int = 1_000, readMs: Int = 1_000, reads: (Int) -> Boolean = { true }) =
        HttpRequest(method, url, emptyMap(), body, connectMs, readMs, maxBytes, reads)
}

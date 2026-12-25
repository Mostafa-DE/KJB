package app.lyrify.huddle

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.contentLength
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.EOFException
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import platform.Foundation.NSURL

/** Any: with no Accept-Language of KJB's own, NSURLSession tells the server the phone's languages. */
internal const val ANY_LANGUAGE = "*"

/**
 * [HttpPort] over Ktor's Darwin engine (NSURLSession), which never blocks the caller and pools its own connections
 * (design 5.4): no redirect followed (Ktor's session delegate refuses them), a body read only for a status the request
 * reads it for, none whose length header is over the request's maxBytes, and each header by its lower-case name. The read
 * timeout is the request's timeoutInterval, an idle timeout that bounds the connect too: Darwin has no connect timeout
 * (ktor.io client-timeout.html, Limitations), so connectMs goes unused. Named deviations (design 5.4, D1 to D5): the
 * status comes with the body's first byte or the task's end, so a body whose task fails before it is Failed with no
 * status; a header sent twice comes joined with ", "; every body goes with its length. Ktor hands a body that fails on as
 * a cancel or as a channel closed with a cause, and NSURLSession can end a body shorter than its length header with no
 * error (design 5.4, F-K19), so anything but the caller's own cancel is a failure after the status, and so is a body
 * short of its length.
 */
internal class KtorHttp : HttpPort {
    private val client = HttpClient(Darwin) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout)
    }

    override suspend fun exchange(request: HttpRequest): HttpAnswer {
        if (NSURL.URLWithString(request.url)?.host.isNullOrEmpty()) return HttpAnswer.Unsent
        return try {
            client.prepareRequest {
                method = HttpMethod.parse(request.method)
                url(request.url)
                timeout { socketTimeoutMillis = request.readMs.toLong() }
                // Ktor sets the content type from the body, never from a header.
                val type = request.headers.entries.firstOrNull { it.key.equals(HttpHeaders.ContentType, ignoreCase = true) }
                request.headers.forEach { (name, value) -> if (name != type?.key) header(name, value) }
                header(HttpHeaders.AcceptLanguage, ANY_LANGUAGE)
                request.body?.let { setBody(ByteArrayContent(it, type?.let { header -> ContentType.parse(header.value) })) }
            }.execute { response ->
                val status = response.status.value
                val headers = response.headers.names().associate { name -> name.lowercase() to response.headers.getAll(name).orEmpty().last() }
                try {
                    val body = when {
                        !request.readsBodyOf(status) -> ByteArray(0)
                        (response.contentLength() ?: 0) > request.maxBytes -> null
                        // readBuffer stops with no throw at a channel closed with a cause, so a cut body is not read as whole.
                        else -> response.bodyAsChannel().let { channel ->
                            channel.readBuffer(request.maxBytes + 1L).also { channel.closedCause?.let { throw it } }
                        }.readByteArray().also { body ->
                            // NSURLSession can end a body cut short with no error, so its length decides, as Ktor's
                            // checkContentLength does, which skips a HEAD; a 304 is skipped too (RFC 9110 8.6), which
                            // Android's stack does not, and no call here gets one.
                            response.contentLength()?.let {
                                if (request.method != "HEAD" && status != 304 && body.size < it) throw EOFException("$it bytes said, ${body.size} came")
                            }
                        }.takeIf { it.size <= request.maxBytes }
                    }
                    HttpAnswer.Answered(status, headers, body)
                } catch (e: Throwable) {
                    currentCoroutineContext().ensureActive()
                    failed(e, status, headers)
                }
            }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            failed(e)
        } catch (e: IOException) {
            // Ktor can hand the caller's own cancel on as an IOException too.
            currentCoroutineContext().ensureActive()
            failed(e)
        } catch (_: Exception) {
            // Thrown before the request went: a method, URL or content type Ktor refuses.
            HttpAnswer.Unsent
        }
    }

    /** [e] as a failure, named by its root cause and timed out when a timeout is anywhere in its chain. */
    private fun failed(e: Throwable, status: Int? = null, headers: Map<String, String> = emptyMap()): HttpAnswer.Failed {
        val chain = generateSequence(e) { it.cause }
        return HttpAnswer.Failed(chain.last()::class.simpleName, status, headers, timedOut = chain.any { it is SocketTimeoutException })
    }
}

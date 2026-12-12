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
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import platform.Foundation.NSURL

/**
 * [HttpPort] over Ktor's Darwin engine (NSURLSession), which never blocks the caller and pools its own connections
 * (design 5.4): no redirect followed (Ktor's session delegate refuses them), a body read only for a status the request
 * reads it for, none whose length header is over the request's maxBytes, and each header by its lower-case name. The read
 * timeout is the request's timeoutInterval, an idle timeout that bounds the connect too: Darwin has no connect timeout
 * (ktor.io client-timeout.html, Limitations), so connectMs goes unused. Named deviations (design 5.4, D1 to D5): the
 * status comes with the body's first byte, so a body that fails before it is Failed with no status; a header sent twice
 * comes joined with ", "; every body goes with its length.
 */
class KtorHttp : HttpPort {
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
                request.body?.let { setBody(ByteArrayContent(it, type?.let { header -> ContentType.parse(header.value) })) }
            }.execute { response ->
                val status = response.status.value
                val headers = response.headers.names().associate { name -> name.lowercase() to response.headers.getAll(name).orEmpty().last() }
                try {
                    val body = when {
                        !request.readsBodyOf(status) -> ByteArray(0)
                        (response.contentLength() ?: 0) > request.maxBytes -> null
                        else -> response.bodyAsChannel().readBuffer(request.maxBytes + 1L).readByteArray().takeIf { it.size <= request.maxBytes }
                    }
                    HttpAnswer.Answered(status, headers, body)
                } catch (e: IOException) {
                    HttpAnswer.Failed(e::class.simpleName, status, headers, timedOut = e is SocketTimeoutException)
                }
            }
        } catch (e: IOException) {
            HttpAnswer.Failed(e::class.simpleName, timedOut = e is SocketTimeoutException)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Anything else is thrown before the request went: a method, URL or content type Ktor refuses.
            HttpAnswer.Unsent
        }
    }
}

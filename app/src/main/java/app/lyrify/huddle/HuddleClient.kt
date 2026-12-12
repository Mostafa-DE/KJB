package app.lyrify.huddle

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.atomic.AtomicReference

/**
 * [HttpPort] over Android's [HttpURLConnection], each exchange blocking on [io]: no cache, no redirect followed, a body
 * read only for a status the request reads it for, from the error stream for 400 or more, none whose length header is
 * over the request's maxBytes, and each header's value as [HttpURLConnection.getHeaderField] reads it (the last one of
 * its name). A cancel disconnects at once, so a blocked read ends. Every exchange disconnects when it ends, unless
 * [keepsConnections] and its answer was read to its end: that connection is left for the next request to its host
 * (keep-alive, no new TLS handshake).
 */
class UrlConnectionHttp(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val keepsConnections: Boolean = false,
    private val open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) : HttpPort {
    override suspend fun exchange(request: HttpRequest): HttpAnswer = coroutineScope {
        val opened = AtomicReference<HttpURLConnection>()
        val answer = async(io) {
            val uri = try {
                URI(request.url).takeIf { it.host != null }
            } catch (_: URISyntaxException) {
                null
            } ?: return@async HttpAnswer.Unsent
            val connection = try {
                open(uri)
            } catch (_: IOException) {
                return@async HttpAnswer.Unsent
            }
            opened.set(connection)
            // A cancel that came before the connection was known could not disconnect it.
            ensureActive()
            send(connection, request)
        }
        try {
            answer.await()
        } catch (e: CancellationException) {
            // A blocked read does not notice a cancel, but a disconnect ends it at once, from any thread.
            opened.get()?.disconnect()
            throw e
        }
    }

    /** Blocking: sends [request] on [connection] and reads its answer. */
    private fun send(connection: HttpURLConnection, request: HttpRequest): HttpAnswer {
        var kept = false
        try {
            connection.requestMethod = request.method
            connection.connectTimeout = request.connectMs
            connection.readTimeout = request.readMs
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            request.headers.forEach(connection::setRequestProperty)
            request.body?.let { body ->
                connection.doOutput = true
                // A bucket part streams with its length; other bodies go buffered, so the connection may send them again.
                if (request.method == "PUT") connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val headers = connection.headerFields.keys.filterNotNull().mapNotNull { name -> connection.getHeaderField(name)?.let { name.lowercase() to it } }.toMap()
            return try {
                val reads = request.readsBodyOf(status)
                val body = when {
                    !reads -> ByteArray(0)
                    connection.contentLengthLong > request.maxBytes -> null
                    else -> when (val stream = if (status >= HttpURLConnection.HTTP_BAD_REQUEST) connection.errorStream else connection.inputStream) {
                        null -> ByteArray(0)
                        else -> stream.use { read(it, request.maxBytes) }
                    }
                }
                kept = keepsConnections && reads && body != null
                HttpAnswer.Answered(status, headers, body)
            } catch (e: IOException) {
                HttpAnswer.Failed(e.javaClass.simpleName, status, headers, timedOut = e is SocketTimeoutException)
            }
        } catch (e: IOException) {
            return HttpAnswer.Failed(e.javaClass.simpleName, timedOut = e is SocketTimeoutException)
        } finally {
            if (!kept) connection.disconnect()
        }
    }

    /** [input]'s bytes; null when they are more than [maxBytes]. */
    private fun read(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (out.size() + count > maxBytes) return null
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private companion object {
        const val BUFFER_BYTES = 16 * 1024
    }
}

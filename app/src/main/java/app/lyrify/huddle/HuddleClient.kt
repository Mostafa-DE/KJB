package app.lyrify.huddle

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException

/**
 * [HttpPort] over Android's [HttpURLConnection], each exchange blocking on [io]: no cache, no redirect followed, a body
 * read only for a status the request reads it for, from the error stream for 400 or more, and each header's value as
 * [HttpURLConnection.getHeaderField] reads it (the last one of its name).
 */
class UrlConnectionHttp(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val keepsConnections: Boolean = false,
    private val open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) : HttpPort {
    override suspend fun exchange(request: HttpRequest): HttpAnswer = withContext(io) {
        val uri = try {
            URI(request.url).takeIf { it.host != null }
        } catch (_: URISyntaxException) {
            null
        } ?: return@withContext HttpAnswer.Unsent
        val connection = try {
            open(uri)
        } catch (_: IOException) {
            return@withContext HttpAnswer.Unsent
        }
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
            try {
                val stream = when {
                    !request.readsBodyOf(status) -> null
                    status >= HttpURLConnection.HTTP_BAD_REQUEST -> connection.errorStream
                    else -> connection.inputStream
                }
                HttpAnswer.Answered(status, headers, if (stream == null) ByteArray(0) else stream.use { read(it, request.maxBytes) })
            } catch (e: IOException) {
                HttpAnswer.Failed(e.javaClass.simpleName, status, headers)
            }
        } catch (e: IOException) {
            HttpAnswer.Failed(e.javaClass.simpleName)
        } finally {
            connection.disconnect()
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

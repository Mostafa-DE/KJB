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
 * [HttpPort] over Android's [HttpURLConnection], each exchange blocking on [io]: no cache, no redirect followed, the body
 * of a status of 400 or more read from the error stream.
 */
class UrlConnectionHttp(
    private val io: CoroutineDispatcher = Dispatchers.IO,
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
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val headers = connection.headerFields.entries.mapNotNull { (name, values) -> name?.let { it.lowercase() to values.firstOrNull().orEmpty() } }.toMap()
            val stream = when {
                status in REDIRECTS -> null
                status >= HttpURLConnection.HTTP_BAD_REQUEST -> connection.errorStream
                else -> connection.inputStream
            }
            HttpAnswer.Answered(status, headers, if (stream == null) ByteArray(0) else stream.use { read(it, request.maxBytes) })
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
        val REDIRECTS = 300..399
        const val BUFFER_BYTES = 16 * 1024
    }
}

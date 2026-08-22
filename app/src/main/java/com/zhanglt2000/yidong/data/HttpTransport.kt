package com.zhanglt2000.yidong.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset

data class HttpRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val connectTimeoutMillis: Int = 3_500,
    val readTimeoutMillis: Int = 3_500
) {
    init {
        require(url.startsWith("https://")) { "only HTTPS requests are allowed" }
        require(connectTimeoutMillis > 0) { "connectTimeoutMillis must be positive" }
        require(readTimeoutMillis > 0) { "readTimeoutMillis must be positive" }
    }
}

data class HttpResponse(
    val statusCode: Int,
    val body: String,
    val fetchedAtMillis: Long,
    val headers: Map<String, String> = emptyMap()
) {
    init {
        require(fetchedAtMillis >= 0L) { "fetchedAtMillis must not be negative" }
    }

    val isSuccessful: Boolean
        get() = statusCode in 200..299
}

interface HttpTransport {
    @Throws(IOException::class)
    fun get(request: HttpRequest): HttpResponse
}

fun interface TimeProvider {
    fun nowMillis(): Long
}

object SystemTimeProvider : TimeProvider {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

class HttpTransportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Android/JDK-only HTTP implementation. It deliberately exposes a small
 * interface so all source adapters can be tested without a network.
 */
class JavaNetHttpTransport(
    private val clock: TimeProvider = SystemTimeProvider
) : HttpTransport {
    override fun get(request: HttpRequest): HttpResponse {
        val connection = try {
            URL(request.url).openConnection() as HttpURLConnection
        } catch (error: Exception) {
            throw HttpTransportException("cannot open ${request.url}", error)
        }

        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = request.connectTimeoutMillis
            connection.readTimeout = request.readTimeoutMillis
            connection.instanceFollowRedirects = true
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.setRequestProperty("Accept-Encoding", "identity")

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { readAll(it) } ?: ByteArray(0)
            val charset = responseCharset(connection.contentType)
            val responseHeaders = LinkedHashMap<String, String>()
            for (entry in connection.headerFields.entries) {
                val key = entry.key ?: continue
                responseHeaders[key] = entry.value.firstOrNull().orEmpty()
            }
            HttpResponse(
                statusCode = statusCode,
                body = String(bytes, charset),
                fetchedAtMillis = clock.nowMillis(),
                headers = responseHeaders
            )
        } catch (error: HttpTransportException) {
            throw error
        } catch (error: IOException) {
            throw HttpTransportException("GET failed: ${request.url}", error)
        } catch (error: RuntimeException) {
            throw HttpTransportException("GET failed: ${request.url}", error)
        } finally {
            connection.disconnect()
        }
    }

    private fun readAll(input: java.io.InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count > 0) output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun responseCharset(contentType: String?): Charset {
        val declared = contentType
            ?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
            ?.substringAfter('=')
            ?.trim('"', '\'')
        return try {
            Charset.forName(declared ?: "GB18030")
        } catch (_: Exception) {
            Charset.forName("GB18030")
        }
    }
}

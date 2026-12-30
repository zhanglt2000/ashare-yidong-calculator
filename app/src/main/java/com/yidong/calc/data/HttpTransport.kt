package com.yidong.calc.data

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream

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
 * Android/JDK-only HTTP implementation with HTTP/1.1 keep-alive connection reuse,
 * transparent gzip decompression, and zero-double-copy body decoding.
 */
class JavaNetHttpTransport(
    private val clock: TimeProvider = SystemTimeProvider
) : HttpTransport {

    private class ExposedByteArrayOutputStream(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
        fun toDecodedString(charset: Charset): String = String(buf, 0, count, charset)
    }

    override fun get(request: HttpRequest): HttpResponse {
        val connection = try {
            URL(request.url).openConnection() as HttpURLConnection
        } catch (error: Exception) {
            throw HttpTransportException("cannot open ${request.url}", error)
        }

        var shouldDisconnect = true
        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = request.connectTimeoutMillis
            connection.readTimeout = request.readTimeoutMillis
            connection.instanceFollowRedirects = true
            var hasAcceptEncoding = false
            for ((name, value) in request.headers) {
                if (name.equals("Accept-Encoding", ignoreCase = true)) hasAcceptEncoding = true
                connection.setRequestProperty(name, value)
            }
            if (!hasAcceptEncoding) {
                connection.setRequestProperty("Accept-Encoding", "gzip")
            }

            val statusCode = connection.responseCode
            val rawStream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
            val isGzip = connection.contentEncoding?.contains("gzip", ignoreCase = true) == true
            val charset = responseCharset(connection.contentType)
            val contentLength = if (!isGzip) connection.contentLength else -1

            val body = if (rawStream == null) {
                ""
            } else {
                rawStream.use { raw ->
                    val stream: InputStream = if (isGzip) GZIPInputStream(raw, 8192) else raw
                    readBodyString(stream, charset, contentLength)
                }
            }

            val responseHeaders = LinkedHashMap<String, String>()
            for (entry in connection.headerFields.entries) {
                val key = entry.key ?: continue
                responseHeaders[key] = entry.value.firstOrNull().orEmpty()
            }
            // Stream was drained and closed cleanly; leave connection pooled for HTTP/1.1 keep-alive.
            shouldDisconnect = false
            HttpResponse(
                statusCode = statusCode,
                body = body,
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
            if (shouldDisconnect) {
                connection.disconnect()
            }
        }
    }

    private fun readBodyString(input: InputStream, charset: Charset, contentLength: Int): String {
        if (contentLength in 1..MAX_DIRECT_ALLOC) {
            val bytes = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val n = input.read(bytes, offset, contentLength - offset)
                if (n < 0) break
                offset += n
            }
            // Check if stream unexpectedly has extra bytes
            val extra = input.read()
            if (extra < 0) {
                return String(bytes, 0, offset, charset)
            }
            val output = ExposedByteArrayOutputStream(offset + 4096)
            output.write(bytes, 0, offset)
            output.write(extra)
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) output.write(buffer, 0, count)
            }
            return output.toDecodedString(charset)
        }
        val output = ExposedByteArrayOutputStream(8192)
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count > 0) output.write(buffer, 0, count)
        }
        return output.toDecodedString(charset)
    }

    private fun responseCharset(contentType: String?): Charset {
        if (contentType == null) return GB18030_CHARSET
        val idx = contentType.indexOf("charset=", ignoreCase = true)
        if (idx < 0) {
            return if (contentType.contains("json", ignoreCase = true)) UTF8_CHARSET else GB18030_CHARSET
        }
        var start = idx + 8
        var end = contentType.indexOf(';', start)
        if (end < 0) end = contentType.length
        while (start < end && (contentType[start] <= ' ' || contentType[start] == '"' || contentType[start] == '\'')) start++
        while (end > start && (contentType[end - 1] <= ' ' || contentType[end - 1] == '"' || contentType[end - 1] == '\'')) end--
        if (start >= end) return GB18030_CHARSET
        val declared = contentType.substring(start, end)
        return when {
            declared.equals("utf-8", ignoreCase = true) || declared.equals("utf8", ignoreCase = true) -> UTF8_CHARSET
            declared.equals("gb18030", ignoreCase = true) || declared.equals("gbk", ignoreCase = true) ||
                declared.equals("gb2312", ignoreCase = true) -> GB18030_CHARSET
            else -> try {
                Charset.forName(declared)
            } catch (_: Exception) {
                GB18030_CHARSET
            }
        }
    }

    companion object {
        private const val MAX_DIRECT_ALLOC = 2 * 1024 * 1024
        private val UTF8_CHARSET: Charset = Charsets.UTF_8
        private val GB18030_CHARSET: Charset = Charset.forName("GB18030")

        /** Shared keep-alive transport reused across app network adapters. */
        val shared: JavaNetHttpTransport by lazy(LazyThreadSafetyMode.PUBLICATION) {
            JavaNetHttpTransport()
        }
    }
}

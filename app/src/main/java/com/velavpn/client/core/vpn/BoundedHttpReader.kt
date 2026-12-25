package com.velavpn.client.core.vpn

import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection

class ResponseTooLargeException(message: String) : IOException(message)

/**
 * Shared bounded HTTP response reader used across network helpers and local
 * control API clients to prevent unbounded memory growth.
 */
object BoundedHttpReader {
    const val REAL_IP_MAX_BYTES: Long = 64L * 1024L
    const val CLASH_API_MAX_BYTES: Long = 512L * 1024L

    fun readStreamLimited(
        input: InputStream,
        maxBytes: Long,
        declaredContentLength: Long = -1L,
        label: String = "response",
    ): ByteArray {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        if (declaredContentLength > maxBytes) {
            throw ResponseTooLargeException(
                "Response $label declared $declaredContentLength bytes (limit $maxBytes bytes)",
            )
        }
        val initialCap = if (declaredContentLength in 1L..maxBytes && declaredContentLength <= 64L * 1024L) {
            declaredContentLength.toInt()
        } else {
            minOf(4096L, maxBytes).toInt()
        }
        val out = ByteArrayOutputStream(initialCap)
        val buf = ByteArray(minOf(8192L, maxBytes).toInt())
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw ResponseTooLargeException(
                    "Response $label exceeded limit ($maxBytes bytes)",
                )
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun readResponseBytesLimited(
        response: Response,
        maxBytes: Long,
        label: String = "response",
    ): ByteArray {
        val body = response.body ?: return ByteArray(0)
        val declared = body.contentLength()
        if (declared > maxBytes) {
            throw ResponseTooLargeException(
                "Response $label declared $declared bytes (limit $maxBytes bytes)",
            )
        }
        body.byteStream().use { stream ->
            return readStreamLimited(stream, maxBytes, declared, label)
        }
    }

    fun readResponseTextLimited(
        response: Response,
        maxBytes: Long,
        label: String = "response",
    ): String {
        val bytes = readResponseBytesLimited(response, maxBytes, label)
        return bytes.toString(Charsets.UTF_8)
    }

    fun readHttpUrlConnectionTextLimited(
        connection: HttpURLConnection,
        maxBytes: Long,
        label: String = "response",
    ): String {
        val declared = connection.contentLengthLong
        if (declared > maxBytes) {
            throw ResponseTooLargeException(
                "Response $label declared $declared bytes (limit $maxBytes bytes)",
            )
        }
        connection.inputStream.use { stream ->
            val bytes = readStreamLimited(stream, maxBytes, declared, label)
            return bytes.toString(Charsets.UTF_8)
        }
    }
}

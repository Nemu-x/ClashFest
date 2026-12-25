package com.github.kr328.clash.service.icon

import okhttp3.Dns
import okhttp3.HttpUrl
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Timer
import java.util.concurrent.TimeUnit
import kotlin.concurrent.schedule

/**
 * One anonymous `GET` over plain HTTP, for icons a subscription links as `http://`.
 *
 * The app permits no cleartext traffic, so OkHttp refuses such URLs. Permitting it in the network
 * security config would permit it for subscriptions and everything else as well; this keeps the
 * exception to a public picture.
 */
internal object PlainHttp {
    class Response(val code: Int, val location: String?, val body: ByteArray?)

    private const val MAX_HEADER_BYTES = 16 * 1024

    fun get(url: HttpUrl, dns: Dns, timeoutSeconds: Long, callTimeoutSeconds: Long, maxBytes: Int): Response {
        val timeoutMs = TimeUnit.SECONDS.toMillis(timeoutSeconds).toInt()
        val address = dns.lookup(url.host).first()
        val watchdog = Timer("group-icon", true)
        try {
            Socket().use { socket ->
                // Closing the socket is the only way to end a read that keeps trickling.
                watchdog.schedule(TimeUnit.SECONDS.toMillis(callTimeoutSeconds)) { socket.close() }
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress(address, url.port), timeoutMs)
                val host = if (':' in url.host) "[${url.host}]" else url.host
                val port = if (url.port == HttpUrl.defaultPort("http")) "" else ":${url.port}"
                val target = url.encodedPath + url.encodedQuery?.let { "?$it" }.orEmpty()
                // HTTP/1.0: the server must neither chunk the body nor keep the connection open.
                socket.getOutputStream().apply {
                    write("GET $target HTTP/1.0\r\nHost: $host$port\r\nAccept: image/*\r\nConnection: close\r\n\r\n".toByteArray())
                    flush()
                }
                return read(socket.getInputStream().buffered(), maxBytes)
            }
        } finally {
            watchdog.cancel()
        }
    }

    private fun read(input: InputStream, maxBytes: Int): Response {
        val lines = readHead(input).split("\r\n")
        val status = lines.first().split(' ')
        val code = status.getOrNull(1)?.toIntOrNull()
        if (!status[0].startsWith("HTTP/1.") || code == null) throw IOException("Not an HTTP response")
        val headers = lines.drop(1).mapNotNull { line ->
            line.indexOf(':').takeIf { it > 0 }?.let { line.take(it).trim().lowercase() to line.substring(it + 1).trim() }
        }.toMap()
        if (code != 200) return Response(code, headers["location"], null)
        if (headers["transfer-encoding"]?.equals("identity", ignoreCase = true) == false) {
            throw IOException("Unsupported transfer encoding")
        }
        val body = input.readCapped(maxBytes)
        val length = headers["content-length"]?.toLongOrNull()
        if (body != null && length != null && body.size < length) throw IOException("Truncated body")
        return Response(code, null, body)
    }

    private fun readHead(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) break
            out.write(b)
            if (b == '\n'.code) {
                val text = out.toString("ISO-8859-1")
                if (text.endsWith("\r\n\r\n")) return text.dropLast(4)
            }
        }
        throw IOException("Bad HTTP head")
    }
}

/** The whole stream, or null when it is longer than [maxBytes]. */
internal fun InputStream.readCapped(maxBytes: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val read = read(buffer)
        if (read < 0) return out.toByteArray()
        if (out.size() + read > maxBytes) return null
        out.write(buffer, 0, read)
    }
}

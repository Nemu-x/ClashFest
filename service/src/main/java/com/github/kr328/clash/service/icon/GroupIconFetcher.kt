package com.github.kr328.clash.service.icon

import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.service.branding.BrandLogoFetcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Downloads proxy-group icons and keeps them on disk.
 *
 * The URL comes from a subscription, so it is untrusted: only public addresses are contacted (also
 * after a redirect), size, redirects and time are capped, and what arrives counts only if the
 * caller's `decode` makes an image of it. The request carries nothing of the subscription: no
 * authorization, HWID, cookies or referer, and `user:password@` in the URL is not sent either.
 *
 * Blocking; call from an I/O dispatcher.
 */
class GroupIconFetcher internal constructor(
    private val dir: File,
    private val dns: Dns,
    private val allowHost: (String) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(cacheDir: File) : this(
        dir = File(cacheDir, "group-icons"),
        dns = BrandLogoFetcher.PublicOnlyDns,
        allowHost = BrandLogoFetcher::isAllowedLiteralHost,
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .dns(dns)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    /**
     * The image at [url] as [decode] returns it, or null when there is none to show. An expired
     * copy is downloaded again and still used when that fails.
     */
    fun <T : Any> load(url: String, decode: (ByteArray) -> T?): T? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val file = File(dir, sha256Hex(url))
        val cached = readCached(file)
        if (cached != null && now() - file.lastModified() in 0 until TTL_MS) {
            decode(cached)?.let { return it }
        }

        val fresh = try {
            download(parsed, 0)
        } catch (e: Exception) {
            // The URL may carry a token: log the kind of failure only.
            Log.d("Group icon: ${e.javaClass.simpleName}")
            null
        }
        val image = fresh?.let(decode)
        if (fresh != null && image != null) {
            store(file, fresh)
            return image
        }
        return cached?.let(decode)
    }

    private fun download(url: HttpUrl, hop: Int): ByteArray? {
        if (hop > MAX_REDIRECTS || !allowHost(url.host)) return null
        val clean = url.newBuilder().username("").password("").fragment(null).build()
        val location = if (clean.isHttps) {
            client.newCall(Request.Builder().url(clean).build()).execute().use { response ->
                when (response.code) {
                    200 -> return response.body?.byteStream()?.readCapped(MAX_BYTES)
                    in REDIRECTS -> response.header("Location")
                    else -> null
                }
            }
        } else {
            val response = PlainHttp.get(clean, dns, TIMEOUT_SECONDS, CALL_TIMEOUT_SECONDS, MAX_BYTES)
            when (response.code) {
                200 -> return response.body
                in REDIRECTS -> response.location
                else -> null
            }
        } ?: return null
        val next = clean.resolve(location) ?: return null
        if (clean.isHttps && !next.isHttps) return null
        return download(next, hop + 1)
    }

    private fun readCached(file: File): ByteArray? = try {
        file.takeIf { it.isFile && it.length() in 1..MAX_BYTES.toLong() }?.readBytes()
    } catch (_: IOException) {
        null
    }

    private fun store(file: File, bytes: ByteArray) {
        try {
            dir.mkdirs()
            val tmp = File.createTempFile("icon", ".tmp", dir)
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return
            }
            trim(keep = file)
        } catch (e: IOException) {
            Log.d("Group icon cache: ${e.javaClass.simpleName}")
        }
    }

    /** Oldest first, until the cache is within its limits again. */
    @Synchronized
    private fun trim(keep: File) {
        val files = dir.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.lastModified() }
        var count = files.size
        var bytes = files.sumOf { it.length() }
        for (f in files) {
            if (count <= MAX_FILES && bytes <= MAX_CACHE_BYTES) return
            if (f == keep) continue
            val size = f.length()
            if (f.delete()) {
                count--
                bytes -= size
            }
        }
    }

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            .joinToString("") { "%02x".format(it) }

    companion object {
        internal const val MAX_BYTES = 512 * 1024
        internal const val MAX_FILES = 256
        internal const val TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val MAX_CACHE_BYTES = 8L * 1024 * 1024
        private const val MAX_REDIRECTS = 3
        private const val TIMEOUT_SECONDS = 10L
        private const val CALL_TIMEOUT_SECONDS = 20L
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}

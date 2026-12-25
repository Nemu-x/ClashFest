package com.github.kr328.clash.service.icon

import com.github.kr328.clash.service.branding.BrandLogoFetcher
import okhttp3.Dns
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GroupIconFetcherTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: ServerSocket
    private val requests = CopyOnWriteArrayList<String>()

    @Volatile
    private var answer: (String) -> String = { ok("image") }
    // Ahead of the clock that stamps the files, so a file is never "from the future".
    private var now = System.currentTimeMillis() + 60_000

    private val base get() = "http://127.0.0.1:${server.localPort}"
    private val decode: (ByteArray) -> String? = { b -> String(b).takeUnless { it.startsWith("<html") } }

    @Before
    fun start() {
        server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: Exception) { return@thread }
                socket.use {
                    val reader = it.getInputStream().bufferedReader()
                    val head = generateSequence { reader.readLine() }.takeWhile(String::isNotEmpty).joinToString("\n")
                    requests += head
                    it.getOutputStream().write(answer(head).toByteArray())
                }
            }
        }
    }

    @After
    fun stop() = server.close()

    private fun ok(body: String) = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body"

    private fun fetcher(allow: (String) -> Boolean = { true }) =
        GroupIconFetcher(File(temp.root, "icons"), Dns.SYSTEM, allow) { now }

    @Test
    fun `plain http image is loaded and then served from disk`() {
        assertEquals("image", fetcher().load("$base/a.png?x=1", decode))
        assertEquals("image", fetcher().load("$base/a.png?x=1", decode))
        assertEquals(1, requests.size)
        assertTrue(requests[0].startsWith("GET /a.png?x=1 HTTP/1.0"))
    }

    @Test
    fun `request carries no credentials`() {
        fetcher().load("http://user:secret@127.0.0.1:${server.localPort}/a.png#frag", decode)
        val head = requests.single().lowercase()
        listOf("authorization", "cookie", "referer", "hwid", "user-agent", "secret", "frag").forEach {
            assertFalse(it in head, it)
        }
    }

    @Test
    fun `expired copy is refreshed and kept when the server fails`() {
        fetcher().load("$base/a.png", decode)
        now += GroupIconFetcher.TTL_MS + 1000
        answer = { "HTTP/1.1 500 Oops\r\n\r\n" }
        assertEquals("image", fetcher().load("$base/a.png", decode))
        answer = { ok("newer") }
        assertEquals("newer", fetcher().load("$base/a.png", decode))
    }

    @Test
    fun `an answer that is no image is neither shown nor stored`() {
        answer = { ok("<html>login</html>") }
        assertNull(fetcher().load("$base/a.png", decode))
        assertTrue(File(temp.root, "icons").listFiles().isNullOrEmpty())
    }

    @Test
    fun `too large and truncated bodies are refused`() {
        answer = { ok("x".repeat(GroupIconFetcher.MAX_BYTES + 1)) }
        assertNull(fetcher().load("$base/a.png", decode))
        answer = { "HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nshort" }
        assertNull(fetcher().load("$base/b.png", decode))
    }

    @Test
    fun `redirects are followed but not endlessly`() {
        answer = { if ("/old" in it) "HTTP/1.1 302 Found\r\nLocation: /new\r\n\r\n" else ok("image") }
        assertEquals("image", fetcher().load("$base/old", decode))
        answer = { "HTTP/1.1 302 Found\r\nLocation: /loop\r\n\r\n" }
        requests.clear()
        assertNull(fetcher().load("$base/loop", decode))
        assertEquals(4, requests.size)
    }

    @Test
    fun `a redirect to a refused host is not followed`() {
        answer = { "HTTP/1.1 302 Found\r\nLocation: http://localhost:${server.localPort}/x\r\n\r\n" }
        assertNull(fetcher { it == "127.0.0.1" }.load("$base/a.png", decode))
        assertEquals(1, requests.size)
    }

    @Test
    fun `the app only contacts public addresses`() {
        listOf("127.0.0.1", "10.0.0.1", "192.168.1.1", "169.254.1.1", "::1").forEach {
            assertFalse(BrandLogoFetcher.isAllowedLiteralHost(it), it)
        }
        assertNull(GroupIconFetcher(temp.root).load("$base/a.png", decode))
        assertNull(GroupIconFetcher(temp.root).load("http://localhost:${server.localPort}/a.png", decode))
        assertTrue(requests.isEmpty())
    }
}

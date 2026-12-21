package app.small.airlive

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * 4.1b: a mock Groq server on this machine for the AI tests (no real key, no network). It answers every request with
 * [code], [headers] and [body] after [delayMs], and keeps what it was sent: the path, the Authorization header, the body.
 */
class MockGroq(private val code: Int, private val body: String, private val headers: Map<String, String> = emptyMap(), private val delayMs: Long = 0) : AutoCloseable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort
    val base: String get() = "http://127.0.0.1:$port/openai/v1"
    val calls = AtomicInteger(0)
    @Volatile var path: String? = null
    @Volatile var auth: String? = null
    @Volatile var sent: String? = null

    init {
        thread(isDaemon = true, name = "mock-groq") {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: Exception) { break }
                try { serve(s) } catch (_: Exception) {} finally { try { s.close() } catch (_: Exception) {} }
            }
        }
    }

    private fun line(inp: BufferedInputStream): String {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = inp.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
        }
        return b.toString(Charsets.UTF_8.name())
    }

    private fun serve(s: Socket) {
        val inp = BufferedInputStream(s.getInputStream())
        val first = line(inp)
        if (first.isBlank()) return
        calls.incrementAndGet()
        path = first.split(' ').getOrNull(1)
        var len = 0
        while (true) {
            val h = line(inp)
            if (h.isEmpty()) break
            val k = h.substringBefore(':').trim().lowercase()
            val v = h.substringAfter(':').trim()
            if (k == "authorization") auth = v
            if (k == "content-length") len = v.toIntOrNull() ?: 0
        }
        val got = ByteArray(len)
        var n = 0
        while (n < len) { val r = inp.read(got, n, len - n); if (r < 0) break; n += r }
        sent = if (len > 0) String(got, 0, n, Charsets.UTF_8) else null
        if (delayMs > 0) Thread.sleep(delayMs)
        val out = body.toByteArray(Charsets.UTF_8)
        val head = StringBuilder("HTTP/1.1 $code Mock\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\nConnection: close\r\n")
        headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
        head.append("\r\n")
        val os = s.getOutputStream()
        os.write(head.toString().toByteArray(Charsets.UTF_8)); os.write(out); os.flush()
    }

    fun client(timeoutMs: Int = 1_000) = GroqClient(base, timeoutMs)

    override fun close() { try { server.close() } catch (_: Exception) {} }
}

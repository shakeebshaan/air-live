package app.small.airlive

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * 4.4: a fake Google on this machine for the Google account tests (no real client, token or network). [route] answers
 * each request from its method and path; every request is kept (method, path with query, headers, body bytes).
 */
class MockGoogle(private val route: (method: String, path: String, body: ByteArray) -> Reply) : AutoCloseable {
    class Reply(val code: Int, val body: ByteArray, val type: String = "application/json") {
        constructor(code: Int, text: String) : this(code, text.toByteArray(Charsets.UTF_8))
    }

    class Req(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray) {
        val text: String get() = String(body, Charsets.UTF_8)
    }

    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val base: String get() = "http://127.0.0.1:${server.localPort}"
    val reqs: MutableList<Req> = Collections.synchronizedList(ArrayList())

    /** Where a [CloudCore] sends everything. */
    val urls: CloudUrls get() = CloudUrls(token = "$base/token", revoke = "$base/revoke", health = "$base/v4", drive = "$base/drive/v3", upload = "$base/upload/drive/v3")

    init {
        thread(isDaemon = true, name = "mock-google") {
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
        val method = first.substringBefore(' ')
        val path = first.split(' ').getOrNull(1).orEmpty()
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val h = line(inp)
            if (h.isEmpty()) break
            headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val got = ByteArray(len)
        var n = 0
        while (n < len) { val r = inp.read(got, n, len - n); if (r < 0) break; n += r }
        reqs += Req(method, path, headers, got)
        val reply = route(method, path, got)
        val head = "HTTP/1.1 ${reply.code} Mock\r\nContent-Type: ${reply.type}\r\nContent-Length: ${reply.body.size}\r\nConnection: close\r\n\r\n"
        val os = s.getOutputStream()
        os.write(head.toByteArray(Charsets.UTF_8)); os.write(reply.body); os.flush()
    }

    fun of(pathStart: String): List<Req> = synchronized(reqs) { reqs.filter { it.path.startsWith(pathStart) } }

    override fun close() { try { server.close() } catch (_: Exception) {} }
}

/** A key store in memory for the tests (the phone uses the Android Keystore). */
class MemVault(var value: String? = null) : KeyVault {
    override fun save(key: String) { value = key }
    override fun load(): String? = value
    override fun remove() { value = null }
}

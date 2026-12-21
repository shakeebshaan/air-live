package app.small.airlive

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.concurrent.thread

/*
 * 4.4 I1 / I4: the network side of the Google account. One HTTP client for Google's token, Health and Drive endpoints
 * (the access token goes only in the Authorization header, never in a log, an error text or the screen's state), and the
 * one-shot catcher on 127.0.0.1 that receives Google's redirect after the sign-in page. Pure java.net: the unit tests
 * run all of it against a fake Google on this machine.
 */

/** Why a Google call gave nothing, in the words the account screen shows. Nothing is retried by itself. */
sealed class CloudError(val text: String) {
    data object NotSetUp : CloudError("Save your OAuth client first (the steps above).")
    data object SignedOut : CloudError("Sign in with Google first.")
    data object SignIn : CloudError("Google asks you to sign in again.")
    data object Ended : CloudError("Google ended the sign-in. While your Cloud project is in Testing, Google ends each sign-in after 7 days. Sign in again.")
    data object Client : CloudError("Google did not accept the client ID or secret. Check both on your Cloud project's Credentials page, then save them again.")
    data object BadClient : CloudError("That does not look like a Web application client: the ID ends in .apps.googleusercontent.com and the secret has no spaces.")
    class Refused(val code: Int, what: String) : CloudError(
        "Google refused ($code). Check that the $what is enabled in your Cloud project, that its scopes are on the Data access page, " +
            "that your address is a test user, and that your band's data reaches Google Health (sign in to the Fitbit app with this Google account).",
    )
    data object Limit : CloudError("Google's limit is reached for now. Try again later.")
    class Server(val code: Int) : CloudError("Google had a problem ($code). Try again later.")
    data object Timeout : CloudError("Google did not answer within 20 seconds. Try again later.")
    data object Offline : CloudError("No connection to Google. Check the phone's internet.")
    data object BadAnswer : CloudError("Google's answer was not in the expected form, so nothing is shown.")
    data object Denied : CloudError("The sign-in was cancelled on Google's page. Nothing was saved.")
    data object NoAnswer : CloudError("No answer from Google's page within 5 minutes. Tap Sign in to try again.")
    data object PortBusy : CloudError("Another app on this phone is using the sign-in port (47615). Close it and try again.")
    data object NoBrowser : CloudError("No browser on this phone could open Google's sign-in page.")
    data object NoScope : CloudError("You left this permission unticked on Google's page. Sign in again and tick it.")
    class Saving(val why: String) : CloudError("The backup could not be made on this phone: $why")
}

/** HTTP for Google's endpoints. [timeoutMs] for connect and each read. */
class CloudHttp(private val timeoutMs: Int = 20_000) {
    class Resp(val code: Int, val body: String)

    sealed interface Out {
        class Ok(val resp: Resp) : Out
        class Fail(val err: CloudError, val resp: Resp? = null) : Out
    }

    /** A call with an optional bearer token and body; [what] names the API in a 403's words. */
    fun call(method: String, url: String, bearer: String?, contentType: String? = null, body: ByteArray? = null, what: String = "Google Health API"): Out =
        // 4.14 Z3 / Z4: a line in the request ledger first (the token named, never copied); none at all in the zero-network build
        if (!NetGate.note(ledgerKind(what), url, method, listOfNotNull(Ledger.body(contentType, body).ifEmpty { null }, bearer?.let { Ledger.TOKEN_HEADER }).joinToString("; "))) Out.Fail(CloudError.Offline)
        else run(url, what) { c ->
            c.requestMethod = method
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType ?: "application/json; charset=UTF-8")
                // small bodies stay buffered: a streamed request loses the error body of a 401 (invalid_client)
                c.outputStream.use { it.write(body) }
            }
        }

    /** A streamed upload of [length] bytes written by [write] (the backup zip): never all in memory. */
    fun upload(url: String, bearer: String, contentType: String, length: Long, write: (OutputStream) -> Unit, what: String = "Google Drive API"): Out =
        // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
        if (!NetGate.note(ledgerKind(what), url, "POST", "the backup file with its name, ${length} bytes of $contentType; ${Ledger.TOKEN_HEADER}")) Out.Fail(CloudError.Offline)
        else run(url, what) { c ->
            c.requestMethod = "POST"
            c.setRequestProperty("Authorization", "Bearer $bearer")
            c.doOutput = true
            c.setRequestProperty("Content-Type", contentType)
            c.setFixedLengthStreamingMode(length)
            c.outputStream.use { write(it) }
        }

    /** A download: [sink] reads the body of a 200 answer (the bytes are not kept here). */
    fun download(url: String, bearer: String, sink: (InputStream) -> Unit, what: String = "Google Drive API"): Out {
        // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
        if (!NetGate.note(ledgerKind(what), url, "GET", Ledger.TOKEN_HEADER)) return Out.Fail(CloudError.Offline)
        var c: HttpURLConnection? = null
        return try {
            c = open(url)
            c.requestMethod = "GET"
            c.setRequestProperty("Authorization", "Bearer $bearer")
            val code = c.responseCode
            if (code in 200..299) {
                c.inputStream.use { sink(it) }
                Out.Ok(Resp(code, ""))
            } else {
                val text = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                Out.Fail(fail(code, text, what), Resp(code, text))
            }
        } catch (e: Exception) {
            Out.Fail(netError(e, what))
        } finally {
            c?.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = timeoutMs; readTimeout = timeoutMs
        useCaches = false
        instanceFollowRedirects = true
        setRequestProperty("Accept", "application/json")
        setRequestProperty("User-Agent", "AirLive")
        setRequestProperty("Connection", "close")
    }

    private fun run(url: String, what: String, setup: (HttpURLConnection) -> Unit): Out {
        var c: HttpURLConnection? = null
        return try {
            c = open(url)
            setup(c)
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val resp = Resp(code, text)
            if (code in 200..299) Out.Ok(resp) else Out.Fail(fail(code, text, what), resp)
        } catch (e: Exception) {
            Out.Fail(netError(e, what))
        } finally {
            c?.disconnect()
        }
    }

    companion object {
        /** 4.14 Z4: the request ledger's kind for [what] ("sign-in", "Google Health API", "Google Drive API"). */
        fun ledgerKind(what: String): String = when {
            what.contains("Drive") -> "Google Drive"
            what.contains("Health") -> "Google Health"
            else -> "Google sign-in"
        }

        /** An HTTP error in words. invalid_grant = the refresh token ended (Testing: 7 days) or was revoked. */
        fun fail(code: Int, text: String, what: String): CloudError = when {
            text.contains("invalid_grant") -> CloudError.Ended
            text.contains("invalid_client") || text.contains("unauthorized_client") -> CloudError.Client
            code == 401 -> CloudError.SignIn
            code == 403 || code == 404 -> CloudError.Refused(code, what)
            code == 429 -> CloudError.Limit
            code >= 500 -> CloudError.Server(code)
            else -> CloudError.Refused(code, what)
        }

        fun netError(e: Exception, what: String = "Google Health API"): CloudError = when (e) {
            // a streamed upload answered 401 / 407: the code without a body
            is HttpRetryException -> fail(e.responseCode(), "", what)
            is SocketTimeoutException -> CloudError.Timeout
            is UnknownHostException, is ConnectException, is SSLException -> CloudError.Offline
            is IOException -> CloudError.Offline
            else -> CloudError.BadAnswer
        }
    }
}

/**
 * Catches Google's redirect on 127.0.0.1:[port] for one sign-in: answers every request (a browser may open extra
 * connections or ask for an icon), and hands [done] the first redirect that carries [state] with a code or an error.
 * [done] gets null when [timeoutMs] passes or [stop] is called. Only this phone can reach 127.0.0.1.
 */
class LoopbackCatcher(private val port: Int, private val state: String, private val timeoutMs: Long = 300_000, private val done: (OAuth.Redirect?) -> Unit) {
    @Volatile private var server: ServerSocket? = null
    val boundPort: Int get() = server?.localPort ?: -1

    /** Opens the port and starts listening; false = the port is taken. */
    fun start(): Boolean {
        val s = try {
            ServerSocket(port, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 500 }
        } catch (_: IOException) { return false }
        server = s
        thread(isDaemon = true, name = "airlive-signin") { serve(s) }
        return true
    }

    fun stop() { try { server?.close() } catch (_: Exception) {} }

    private fun serve(s: ServerSocket) {
        val end = System.currentTimeMillis() + timeoutMs
        var got: OAuth.Redirect? = null
        try {
            while (!s.isClosed && System.currentTimeMillis() < end && got == null) {
                val sock = try { s.accept() } catch (_: SocketTimeoutException) { continue } catch (_: IOException) { break }
                try {
                    sock.soTimeout = 5_000
                    val inp = BufferedInputStream(sock.getInputStream())
                    val first = line(inp)
                    // read the headers too, so closing does not reset the connection before the page arrives
                    while (true) { val h = line(inp); if (h.isEmpty()) break }
                    val r = OAuth.parseRedirect(first)
                    val ok = r != null && r.state == state && (r.code != null || r.error != null)
                    val (code, page) = when {
                        !ok -> 404 to CloudPage.OTHER
                        r!!.code != null -> 200 to CloudPage.DONE
                        else -> 200 to CloudPage.CANCELLED
                    }
                    val bytes = page.toByteArray(Charsets.UTF_8)
                    val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
                    val os = sock.getOutputStream()
                    os.write(head.toByteArray(Charsets.UTF_8)); os.write(bytes); os.flush()
                    if (ok) got = r
                } catch (_: Exception) {
                } finally {
                    try { sock.close() } catch (_: Exception) {}
                }
            }
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
        done(got)
    }

    private fun line(inp: InputStream): String {
        val b = ByteArrayOutputStream()
        while (b.size() < 8_192) {
            val c = inp.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
        }
        return b.toString(Charsets.UTF_8.name())
    }
}

/** The pages the phone's browser shows after Google's sign-in page (CLEAR colours, light and dark, no script needed). */
object CloudPage {
    const val BACK = "airlive://signin"

    private fun page(title: String, body: String, button: Boolean) = """
        <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>$title</title><style>
        :root{color-scheme:light dark;--bg:#F6F7F9;--fg:#14171C;--fg2:#5B6370;--acc:#1F6FEB;--on:#FFFFFF}
        @media (prefers-color-scheme:dark){:root{--bg:#0E1116;--fg:#E8EBF0;--fg2:#A2AAB6;--acc:#6EA8FF;--on:#0E1116}}
        body{margin:0;padding:48px 24px;background:var(--bg);color:var(--fg);font:16px/1.5 Inter,system-ui,sans-serif}
        h1{font-size:22px;font-weight:600;margin:0 0 12px}p{color:var(--fg2);margin:0 0 24px}
        a{display:inline-block;min-height:48px;line-height:48px;padding:0 24px;border-radius:24px;background:var(--acc);color:var(--on);text-decoration:none;font-weight:600}
        </style></head><body><h1>$title</h1><p>$body</p>${if (button) "<a href=\"$BACK\">Back to Air Live</a>" else ""}</body></html>
    """.trimIndent()

    val DONE = page("Signed in to Google", "Air Live received the sign-in. Go back to the app to see your cloud-only readings and backups.", true)
    val CANCELLED = page("Sign-in cancelled", "Nothing was saved. You can try again from Air Live, Settings, Google account.", true)
    val OTHER = page("Air Live sign-in", "This address only answers Google's sign-in for Air Live.", false)
}

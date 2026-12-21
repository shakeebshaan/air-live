package app.small.airlive

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.time.LocalDate
import javax.net.ssl.SSLException
import kotlin.math.ceil

/*
 * 4.1b: the Groq client (OpenAI-compatible endpoints) and one AI run: mask -> audit -> send -> number check.
 * The key goes only in the Authorization header; it is never in a request body, a log, an error text or the sent log.
 */

/** Why an AI run gave nothing, in the words the card shows. No retry loop: the user taps again. */
sealed class AiError(val text: String) {
    data object Key : AiError("Groq did not accept this key. Check it in Settings > AI insights, or remove it and paste it again.")
    class Refused(code: Int) : AiError("Groq refused the request ($code). The key may not have access to this model.")
    data object Model : AiError("This model is not on Groq any more. Pick another in Settings > AI insights.")
    data object TooBig : AiError("Too much for this model's free limit. Try a shorter question or another model.")
    class Limit(val retryS: Int?) : AiError("Groq's free limit is reached. Try again " + when {
        retryS == null -> "later"
        retryS < 90 -> "in $retryS s"
        retryS < 5400 -> "in ${ceil(retryS / 60.0).toInt()} min"
        else -> "in ${ceil(retryS / 3600.0).toInt()} h"
    } + ". Nothing is retried by itself.")
    class Server(code: Int) : AiError("Groq had a problem ($code). Try again later.")
    data object Timeout : AiError("Groq did not answer within 20 seconds. Try again later.")
    data object Offline : AiError("No connection to Groq. Check the phone's internet.")
    data object BadAnswer : AiError("Groq's answer was not in the expected form, so nothing is shown.")
    class Blocked(val problems: List<String>) : AiError("Not sent: the request held something that is not on the allow-list.")
    data object NoKey : AiError("Add your Groq key in Settings > AI insights first.")
    data object Off : AiError("AI insights are off.")
    // 4.14 Z3 / Z8
    data object NoNet : AiError(NO_NET_LINE)
    data object NothingLeft : AiError("Not sent: every number this question needs is in a group you keep out (Settings > AI insights > Never send).")
    data object NotApproved : AiError("Not sent: it was not approved within 10 minutes, so it was dropped.")
    data object Declined : AiError("Not sent: you chose Don't send.")
}

/** 4.14 Z3: the one line every online-only screen shows in the zero-network build. */
const val NO_NET_LINE = "Not in the zero-network build: it has no Internet access."

/**
 * [gate] is asked just before each request connects (4.14 Z3 / Z4: [NetGate.note] writes the ledger line and says no in
 * the zero-network build); tests pass their own to try the "no" branch without BuildConfig.
 */
class GroqClient(
    val base: String = BASE, private val timeoutMs: Int = 20_000,
    private val gate: (kind: String, url: String, method: String, sent: String) -> Boolean = { k, u, m, x -> NetGate.note(k, u, m, x) },
) {
    companion object {
        const val BASE = "https://api.groq.com/openai/v1"
        const val DOCS_DATA = "https://console.groq.com/docs/your-data"
        const val KEYS_PAGE = "https://console.groq.com/keys"
        /** The ledger's words for the key (4.14 Z4): the key itself is never written anywhere. */
        const val KEY_LINE = "Authorization: key sent in a header, not shown"
    }

    /** One HTTP answer: code, body, Groq's limit headers (daily requests left / limit, seconds to wait after a 429). */
    class Resp(val code: Int, val body: String, val retryAfterS: Int?, val leftToday: Int?, val limitToday: Int?)

    sealed interface Out {
        class Ok(val resp: Resp) : Out
        class Fail(val err: AiError, val resp: Resp? = null) : Out
    }

    fun models(key: String): Out = call("GET", "$base/models", key, null, "AI model list")

    fun chat(key: String, body: String): Out = call("POST", "$base/chat/completions", key, body, "AI question")

    private fun call(method: String, url: String, key: String, body: String?, kind: String): Out {
        // 4.14 Z3 / Z4: the ledger line (what is sent, never the key), and no request at all in the zero-network build
        val sent = if (body == null) KEY_LINE else "$KEY_LINE\n$body"
        val go = try { gate(kind, url, method, sent) } catch (_: Throwable) { NetGate.on }
        if (!go) return Out.Fail(AiError.NoNet)
        var c: HttpURLConnection? = null
        return try {
            c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = timeoutMs; readTimeout = timeoutMs
                useCaches = false
                setRequestProperty("Authorization", "Bearer $key")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "AirLive")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val resp = Resp(code, text, c.getHeaderField("retry-after")?.trim()?.toDoubleOrNull()?.let { ceil(it).toInt() },
                c.getHeaderField("x-ratelimit-remaining-requests")?.trim()?.toIntOrNull(), c.getHeaderField("x-ratelimit-limit-requests")?.trim()?.toIntOrNull())
            when {
                code in 200..299 -> Out.Ok(resp)
                code == 401 -> Out.Fail(AiError.Key, resp)
                code == 403 -> Out.Fail(AiError.Refused(code), resp)
                code == 404 -> Out.Fail(AiError.Model, resp)
                code == 413 -> Out.Fail(AiError.TooBig, resp)
                code == 429 -> Out.Fail(AiError.Limit(resp.retryAfterS), resp)
                code == 400 && Regex("(?i)too large|context|max.*tokens|reduce").containsMatchIn(text) -> Out.Fail(AiError.TooBig, resp)
                code == 400 && Regex("(?i)model").containsMatchIn(text) -> Out.Fail(AiError.Model, resp)
                code >= 500 -> Out.Fail(AiError.Server(code), resp)
                else -> Out.Fail(AiError.Refused(code), resp)
            }
        } catch (_: SocketTimeoutException) {
            Out.Fail(AiError.Timeout)
        } catch (_: UnknownHostException) {
            Out.Fail(AiError.Offline)
        } catch (_: ConnectException) {
            Out.Fail(AiError.Offline)
        } catch (_: SSLException) {
            Out.Fail(AiError.Offline)
        } catch (_: IOException) {
            Out.Fail(AiError.Offline)
        } finally {
            c?.disconnect()
        }
    }

    /** The model ids in a /models answer (inactive ones left out). */
    fun modelIds(body: String): List<String> = try {
        ((Json.parse(body) as? J.Obj)?.arr("data")?.l ?: emptyList()).mapNotNull { m ->
            val o = m as? J.Obj ?: return@mapNotNull null
            if (o["active"] == J.Bool(false)) null else o.str("id")
        }
    } catch (_: Exception) { emptyList() }
}

/** One AI run's result: the answer or the error, the exact body sent (null = nothing was sent), Groq's daily request headers. */
class AiOutcome(val answer: AiAnswer?, val error: AiError?, val sentBody: String?, val leftToday: Int?, val limitToday: Int?)

/** 4.14 Z8: one request made and audited, not sent yet (held for the user's Send when "Approve each request" is on). */
class AiPrep(val q: AiQ, val model: String, val payload: J.Obj, val reg: Registry, val body: String)

object AiRun {
    /** The exact body the next request for [q] would send (the What is sent screen shows it). */
    fun preview(q: AiQ, input: AiInput, model: String, off: Set<String> = emptySet()): Pair<J.Obj, String> {
        val (payload, _) = AiMask.build(q, input, off)
        return payload to Json.write(AiPrompt.body(model, payload))
    }

    /**
     * Masks and audits one question: the request ready to send, or why it may not go (a word off the lists, or Z8's
     * never-send groups [off] left nothing of what it needs). Nothing is sent here.
     */
    fun prepare(q: AiQ, input: AiInput, model: String, off: Set<String> = emptySet()): Pair<AiPrep?, AiError?> {
        val (payload, reg) = AiMask.build(q, input, off)
        val problems = AiMask.audit(payload, q)
        if (problems.isNotEmpty()) return null to AiError.Blocked(problems)
        if (off.isNotEmpty() && AiMask.nothingLeft(payload)) return null to AiError.NothingLeft
        return AiPrep(q, model, payload, reg, Json.write(AiPrompt.body(model, payload))) to null
    }

    /**
     * Masks, audits, sends and checks one question. [sentId] names the request in the sent log. Never throws; never
     * puts [key] anywhere but the Authorization header.
     */
    fun ask(q: AiQ, input: AiInput, model: String, key: String, client: GroqClient, now: Long, sentId: Long, day: LocalDate, off: Set<String> = emptySet()): AiOutcome {
        val (p, err) = prepare(q, input, model, off)
        if (p == null) return AiOutcome(null, err, null, null, null)
        return send(p, key, client, now, sentId, day)
    }

    /** Sends one prepared request and checks the answer (the second half of [ask]; Z8 calls it after Send). */
    fun send(p: AiPrep, key: String, client: GroqClient, now: Long, sentId: Long, day: LocalDate): AiOutcome {
        val q = p.q; val model = p.model; val reg = p.reg; val body = p.body
        return when (val out = client.chat(key, body)) {
            // the zero-network build's gate said no: nothing left the phone, so nothing goes in the sent log
            is GroqClient.Out.Fail -> AiOutcome(null, out.err, if (out.err == AiError.NoNet) null else body, out.resp?.leftToday, out.resp?.limitToday)
            is GroqClient.Out.Ok -> {
                val content = try {
                    ((((Json.parse(out.resp.body) as? J.Obj)?.arr("choices")?.l?.firstOrNull() as? J.Obj)?.obj("message"))?.str("content"))
                } catch (_: Exception) { null }
                val points = try { content?.let { AiCheck.parse(it) } } catch (_: Exception) { null }
                if (points == null) AiOutcome(null, AiError.BadAnswer, body, out.resp.leftToday, out.resp.limitToday)
                else {
                    val r = AiCheck.check(points, reg)
                    AiOutcome(AiAnswer(q.key, q.text, model, r.kept, r.dropped, now, sentId, day), null, body, out.resp.leftToday, out.resp.limitToday)
                }
            }
        }
    }
}

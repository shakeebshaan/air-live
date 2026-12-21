package app.small.airlive

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.roundToInt

/*
 * Air Live 4.14 fork B: Z11 push to your own server. Off until you switch it on, save a server and approve the first send on a
 * preview of the exact bytes. Then once a day, after 08:00, yesterday's day totals (steps, distance, calories burned, resting
 * heart rate, HRV, minutes asleep, active zone minutes, readiness; never minutes, places, notes or names) go, signed with
 * HMAC-SHA256 under a secret made on this phone, to the one address you typed:
 * - a web address: HTTPS POST of the JSON (Home Assistant's webhook URL is one such), the signature in the header
 *   X-Air-Live-Signature; plain http only to an address on your own network (192.168/16, 10/8, 172.16/12, .local), over this
 *   file's own minimal HTTP/1.1 on a socket (Android blocks cleartext HttpURLConnection) and labelled "not encrypted";
 * - MQTT 3.1.1: this file's own CONNECT / PUBLISH (QoS 1, retained) / DISCONNECT over a socket, TLS on unless the broker is on
 *   your own network; the payload {"body": "<the signed JSON as a string>", "sig": "sha256=<hex>"}.
 * Every send asks [NetGate.note] first (a line in the request ledger; absent in the zero-network build). The address, the user
 * name, the password and the secret live in the private preferences "push" (PushAndroid.kt), the list of sends in
 * filesDir/push/log.tsv. Pure logic and the java.net clients here (tested on this machine against loopback fakes).
 */

/** Where the totals go. */
enum class PushWay(val code: String, val label: String) {
    WEB("web", "Web address"), MQTT("mqtt", "MQTT");

    companion object {
        fun of(code: String?): PushWay = entries.firstOrNull { it.code == code } ?: WEB
    }
}

/** Your server: a web address, or an MQTT broker (host, port: 0 = 8883 with TLS / 1883 without, topic, optional user name). */
data class PushTarget(
    val way: PushWay = PushWay.WEB,
    val url: String = "",
    val host: String = "",
    val port: Int = 0,
    val tls: Boolean = true,
    val topic: String = Push.TOPIC,
    val user: String = "",
)

/** The address rule's answer: [Ok] with what is connected to ([plain] = no encryption), or [Bad] with why not. */
sealed interface TargetCheck {
    data class Ok(val plain: Boolean, val host: String, val port: Int, val path: String) : TargetCheck
    data class Bad(val why: String) : TargetCheck
}

/** One day's totals (null = the day did not have it; left out of the payload, never sent as 0). */
data class PushTotals(
    val day: LocalDate,
    val steps: Int? = null,
    val distanceM: Int? = null,
    val caloriesKcal: Int? = null,
    val restingBpm: Int? = null,
    val hrvMs: Int? = null,
    val sleepMin: Int? = null,
    val activeZoneMin: Int? = null,
    val readiness: Int? = null,
)

/** The exact payload for [day]: the signed [body], its [sig] (null until the secret is made), the request as text. */
data class PushPreview(val day: LocalDate, val body: String, val sig: String?, val wire: String?, val missing: List<String> = emptyList())

/** One send: when, which day, whether your server took it, in words, and the body's size. */
data class PushSend(val at: Long, val day: LocalDate, val ok: Boolean, val words: String, val bytes: Int)

/** The tries for one day (at most [Push.MAX_TRIES], [Push.RETRY_MS] apart). */
data class Tries(val day: LocalDate, val count: Int, val last: Long) {
    fun text(): String = "$day,$count,$last"

    companion object {
        fun parse(s: String?): Tries? = s?.split(',')?.takeIf { it.size == 3 }?.let { p ->
            try { Tries(LocalDate.parse(p[0]), p[1].toInt(), p[2].toLong()) } catch (_: Exception) { null }
        }

        fun after(t: Tries?, day: LocalDate, now: Long): Tries = if (t != null && t.day == day) t.copy(count = t.count + 1, last = now) else Tries(day, 1, now)
    }
}

/** What this part draws (OutUi.push). Secrets never sit here, except the new secret once, right after it is made. */
data class PushUi(
    val ready: Boolean = false,
    val target: PushTarget = PushTarget(),
    val hasPass: Boolean = false,
    /** The secret's last 4 characters (null = none made yet). */
    val secretTail: String? = null,
    /** The whole new secret, shown once until "I copied it". */
    val secretOnce: String? = null,
    /** C-50 (b): the phone's key store did not keep the last new secret (the kept one, or none, still stands). */
    val secretNotKept: Boolean = false,
    /** The server the first send was approved for ([Push.print]); another server asks again. */
    val approvedFor: String? = null,
    val sentDay: LocalDate? = null,
    val preview: PushPreview? = null,
    val previewWhy: String? = null,
    /** Newest first. */
    val log: List<PushSend> = emptyList(),
    val busy: Boolean = false,
    /** The daily job: true = scheduled, false = Android refused it (sends then run while the app is open), null = off. */
    val job: Boolean? = null,
) {
    val approved: Boolean get() = approvedFor != null && approvedFor == Push.print(target)
}

sealed interface PushCmd {
    /** Save the server ([pass]: null = keep the kept one, "" = remove it). */
    data class Save(val target: PushTarget, val pass: String?) : PushCmd
    /** Make a new secret (the old one stops matching at once). */
    data object NewSecret : PushCmd
    /** The new secret was copied: never shown whole again. */
    data object Copied : PushCmd
    /** Build the exact payload for yesterday. */
    data object Preview : PushCmd
    /** "Send this": approves this server and sends the previewed bytes now. */
    data object SendThis : PushCmd
    /** After approval: send yesterday's totals now. */
    data object SendNow : PushCmd
    /** Delete all data removed filesDir/push: drop the live state too. */
    data object Cleared : PushCmd
}

/** Somewhere to keep the server and the secrets (the private preferences "push" on the phone). */
interface PushKeep {
    fun get(k: String): String?
    fun put(k: String, v: String?)

    /** In memory only (before the part starts, and in tests). */
    class Mem : PushKeep {
        private val m = HashMap<String, String>()
        @Synchronized override fun get(k: String): String? = m[k]
        @Synchronized override fun put(k: String, v: String?) { if (v == null) m.remove(k) else m[k] = v }
    }
}

object Push {
    /** The switch (Out prefs). */
    const val ON = "z11.on"
    /** The ledger's kind. */
    const val KIND = "Push to your server"
    const val HEADER = "X-Air-Live-Signature"
    const val TOPIC = "airlive/day"
    /** The payload's format version. */
    const val VERSION = 1
    /** The day before is sent after 08:00 (the band's day has reached the phone by then). */
    const val SEND_AFTER_MIN = 8 * 60
    const val RETRY_MS = 30 * 60_000L
    const val MAX_TRIES = 4

    // the private preferences "push"
    const val K_WAY = "way"
    const val K_URL = "url"
    const val K_HOST = "host"
    const val K_PORT = "port"
    const val K_TLS = "tls"
    const val K_TOPIC = "topic"
    const val K_USER = "user"
    const val K_PASS = "pass"
    const val K_SECRET = "secret"
    const val K_CLIENT = "client"
    const val K_APPROVED = "approved"
    const val K_SENT = "sent"
    const val K_TRIES = "tries"

    /** Every field the payload can carry: JSON name, what it is, where it comes from. */
    val FIELDS: List<Triple<String, String, String>> = listOf(
        Triple("steps", "Steps", "Band synced"),
        Triple("distance_m", "Distance, metres", "Band synced"),
        Triple("calories_kcal", "Calories burned, kcal", "Band synced"),
        Triple("resting_hr_bpm", "Resting heart rate, bpm", "Band synced"),
        Triple("hrv_ms", "Heart rate variability, ms", "Band synced"),
        Triple("sleep_min", "Minutes asleep in the night that ended that day", "Band synced"),
        Triple("active_zone_min", "Active zone minutes: moderate once, vigorous twice, from the band's minute heart rate", "Worked out"),
        Triple("readiness", "Readiness, 0 to 100, for that morning", "Worked out"),
    )

    const val PLAIN_WEB = "Plain http only to an address on your own network: 192.168.x.x, 10.x.x.x, 172.16.x.x to 172.31.x.x, or a name " +
        "ending in .local. Anything else needs https://."
    const val PLAIN_MQTT = "Without TLS only to a broker on your own network: 192.168.x.x, 10.x.x.x, 172.16.x.x to 172.31.x.x, or a name " +
        "ending in .local. Switch TLS on for anything else."

    /** The receiver's check for a web address (Python 3; SECRET is the text you copied). */
    const val CHECK_WEB = "import hmac, hashlib\n" +
        "want = \"sha256=\" + hmac.new(SECRET.encode(), raw_body, hashlib.sha256).hexdigest()\n" +
        "ok = hmac.compare_digest(want, headers[\"X-Air-Live-Signature\"])"

    /** The receiver's check for MQTT. */
    const val CHECK_MQTT = "import hmac, hashlib, json\n" +
        "m = json.loads(payload)\n" +
        "want = \"sha256=\" + hmac.new(SECRET.encode(), m[\"body\"].encode(), hashlib.sha256).hexdigest()\n" +
        "ok = hmac.compare_digest(want, m[\"sig\"]); totals = json.loads(m[\"body\"])"

    // ------------------------------------------------------------ the server rule

    /** The private-range rule: 10/8, 172.16/12, 192.168/16 as written (no leading zeros) or a name ending in .local. */
    fun private(host: String): Boolean {
        val h = host.trim().lowercase(Locale.ROOT).removeSuffix(".")
        if (h.endsWith(".local")) return h.length > 6 && h.matches(Regex("[a-z0-9.-]+")) && !h.startsWith(".")
        val p = h.split('.')
        if (p.size != 4) return false
        val n = p.map { s -> s.toIntOrNull()?.takeIf { it in 0..255 && s == it.toString() } ?: return false }
        return n[0] == 10 || (n[0] == 192 && n[1] == 168) || (n[0] == 172 && n[1] in 16..31)
    }

    private val BAD_CHARS = Regex("[\\s\"<>\\\\^`{|}]")

    fun check(t: PushTarget): TargetCheck = when (t.way) {
        PushWay.WEB -> web(t.url)
        PushWay.MQTT -> mqtt(t)
    }

    private fun hostPort(a: String, def: Int): Pair<String, Int>? {
        if (a.isEmpty()) return null
        val hp: Pair<String, String?> = when {
            a.startsWith("[") -> {
                val e = a.indexOf(']')
                if (e < 0) return null
                a.substring(1, e) to a.substring(e + 1).removePrefix(":").ifEmpty { null }
            }
            a.count { it == ':' } == 1 -> a.substringBefore(':') to a.substringAfter(':')
            ':' in a -> return null
            else -> a to null
        }
        if (hp.first.isEmpty()) return null
        val port = if (hp.second == null) def else hp.second?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return hp.first.lowercase(Locale.ROOT) to port
    }

    /** A web address: https:// anywhere, http:// only to your own network. */
    fun web(url: String): TargetCheck {
        val u = url.trim()
        if (u.isEmpty()) return TargetCheck.Bad("Type your server's address first.")
        if (BAD_CHARS.containsMatchIn(u)) return TargetCheck.Bad("The address has a space or a character an address cannot have.")
        val i = u.indexOf("://")
        if (i <= 0) return TargetCheck.Bad("Start the address with https:// (or http:// for an address on your own network).")
        val scheme = u.substring(0, i).lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") return TargetCheck.Bad("Only https:// or http:// addresses.")
        val rest = u.substring(i + 3)
        if ('#' in rest) return TargetCheck.Bad("Leave out the # part of the address.")
        val end = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
        val auth = rest.substring(0, end)
        if ('@' in auth) return TargetCheck.Bad("Put no user name or password in the address.")
        val (host, port) = hostPort(auth, if (scheme == "https") 443 else 80)
            ?: return TargetCheck.Bad("The address needs a server name, and a port (if any) from 1 to 65535.")
        val tail = rest.substring(end)
        val path = if (tail.isEmpty()) "/" else if (tail.startsWith("?")) "/$tail" else tail
        val plain = scheme == "http"
        if (plain && !private(host)) return TargetCheck.Bad(PLAIN_WEB)
        return TargetCheck.Ok(plain, host, port, path)
    }

    /** An MQTT broker: TLS anywhere, without TLS only on your own network; a topic with no wildcards. */
    fun mqtt(t: PushTarget): TargetCheck {
        val h = t.host.trim().lowercase(Locale.ROOT)
        if (h.isEmpty()) return TargetCheck.Bad("Type your broker's name or IP address first (no mqtt:// in front).")
        if (BAD_CHARS.containsMatchIn(h) || '/' in h || ':' in h || '@' in h) {
            return TargetCheck.Bad("Type only the broker's name or IP address here: the port has its own box, and no mqtt:// in front.")
        }
        val port = if (t.port == 0) (if (t.tls) 8883 else 1883) else t.port
        if (port !in 1..65535) return TargetCheck.Bad("The port is a number from 1 to 65535.")
        val topic = t.topic.trim()
        if (topic.isEmpty() || topic.length > 200 || '+' in topic || '#' in topic || topic.any { it.code < 32 }) {
            return TargetCheck.Bad("The topic is 1 to 200 characters with no + or # (for example $TOPIC).")
        }
        if (!t.tls && !private(h)) return TargetCheck.Bad(PLAIN_MQTT)
        return TargetCheck.Ok(!t.tls, h, port, topic)
    }

    /** The words for the connection's protection. */
    fun security(t: PushTarget, c: TargetCheck.Ok): String = when {
        c.plain -> "Not encrypted on your Wi-Fi"
        t.way == PushWay.WEB -> "Encrypted (HTTPS)"
        else -> "Encrypted (TLS)"
    }

    /** What the first send was approved for: another server (or broker, topic, user) asks again. */
    fun print(t: PushTarget): String = when (t.way) {
        PushWay.WEB -> "web|${t.url.trim()}"
        PushWay.MQTT -> "mqtt|${t.host.trim().lowercase(Locale.ROOT)}|${t.port}|${t.tls}|${t.topic.trim()}|${t.user.trim()}"
    }

    fun target(k: PushKeep): PushTarget = PushTarget(
        way = PushWay.of(k.get(K_WAY)),
        url = k.get(K_URL).orEmpty(),
        host = k.get(K_HOST).orEmpty(),
        port = k.get(K_PORT)?.toIntOrNull() ?: 0,
        tls = k.get(K_TLS) != "0",
        topic = k.get(K_TOPIC) ?: TOPIC,
        user = k.get(K_USER).orEmpty(),
    )

    fun save(k: PushKeep, t: PushTarget) {
        k.put(K_WAY, t.way.code)
        k.put(K_URL, t.url.trim().ifEmpty { null })
        k.put(K_HOST, t.host.trim().ifEmpty { null })
        k.put(K_PORT, if (t.port == 0) null else t.port.toString())
        k.put(K_TLS, if (t.tls) null else "0")
        k.put(K_TOPIC, t.topic.trim().ifEmpty { null })
        k.put(K_USER, t.user.trim().ifEmpty { null })
    }

    // ------------------------------------------------------------ the totals and the payload

    /** One day's totals from its day line, its active zone minutes and readiness (worked out elsewhere). */
    fun totals(day: LocalDate, rec: DayRec?, active: Int?, readiness: Int?): PushTotals = PushTotals(
        day = day,
        steps = rec?.steps,
        distanceM = rec?.distM?.roundToInt(),
        caloriesKcal = rec?.kcal?.roundToInt(),
        restingBpm = rec?.rest?.roundToInt(),
        hrvMs = rec?.hrv?.roundToInt(),
        sleepMin = rec?.night?.asleep,
        activeZoneMin = active,
        readiness = readiness,
    )

    /** [day]'s totals from the app's day table; null = no line for that day yet. */
    fun totalsFrom(s: UiState, day: LocalDate): PushTotals? {
        val ins = s.ins ?: return null
        val rec = ins.year.firstOrNull { it.date == day } ?: return null
        val active = ins.active?.perDay?.firstOrNull { it.first == day }?.second
        val ready = try { Insights.readiness(ins.year, day, s.sleepNeed)?.score } catch (_: Exception) { null }
        return totals(day, rec, active, ready)
    }

    private fun values(t: PushTotals): List<Int?> =
        listOf(t.steps, t.distanceM, t.caloriesKcal, t.restingBpm, t.hrvMs, t.sleepMin, t.activeZoneMin, t.readiness)

    /** The exact JSON that is signed and sent: app, format version, day, then each total the day has, in [FIELDS]' order. */
    fun body(t: PushTotals): String {
        val o = jObj("app" to jStr("Air Live"), "v" to jNum(VERSION), "day" to jStr(t.day.toString()))
        FIELDS.zip(values(t)).forEach { (f, v) -> if (v != null) o[f.first] = jNum(v) }
        return Json.write(o)
    }

    /** The totals the day lacks (by their words), left out of the payload. */
    fun missing(t: PushTotals): List<String> = FIELDS.zip(values(t)).filter { it.second == null }.map { it.first.second }

    fun noDay(day: LocalDate): String =
        "No day line for ${Fmt.date(day)} yet: the band's day reaches this phone through Health Connect. Nothing was sent."

    // ------------------------------------------------------------ signing

    fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }

    fun hex(b: ByteArray): String = b.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }

    /** HMAC-SHA256 of the body's UTF-8 bytes under the secret's text (as you copied it), lower-case hex. */
    fun sign(secret: String, body: String): String = hex(hmac(secret.toByteArray(Charsets.UTF_8), body.toByteArray(Charsets.UTF_8)))

    /** 32 random bytes as 64 hex characters. */
    fun newSecret(rnd: SecureRandom = SecureRandom()): String = hex(ByteArray(32).also { rnd.nextBytes(it) })

    /** C-50 (b): the new secret [made] is the one kept ([kept], read back from its vault). */
    fun kept(made: String, kept: String?): Boolean = kept == made

    fun newClient(rnd: SecureRandom = SecureRandom()): String = "airlive-" + hex(ByteArray(4).also { rnd.nextBytes(it) })

    // ------------------------------------------------------------ when

    /** The last complete day at [now] (the day before today, with your day's end). */
    fun lastDay(now: Long, zone: ZoneId, end: Int): LocalDate = DayClock.dayOf(Instant.ofEpochMilli(now), zone, end).minusDays(1)

    /** The day to send now: after 08:00, yesterday if not sent yet, at most [MAX_TRIES] tries [RETRY_MS] apart; null = none. */
    fun due(now: Long, zone: ZoneId, end: Int, sent: LocalDate?, tries: Tries?): LocalDate? {
        val z = Instant.ofEpochMilli(now).atZone(zone)
        if (z.hour * 60 + z.minute < SEND_AFTER_MIN) return null
        val day = lastDay(now, zone, end)
        if (sent != null && !sent.isBefore(day)) return null
        if (tries != null && tries.day == day && (tries.count >= MAX_TRIES || now - tries.last < RETRY_MS)) return null
        return day
    }

    // ------------------------------------------------------------ the wire

    fun headers(sig: String): List<Pair<String, String>> = listOf(
        "Content-Type" to "application/json; charset=utf-8",
        "User-Agent" to "AirLive",
        HEADER to "sha256=$sig",
    )

    /** The Host header: the name, with the port when it is not the scheme's own. */
    fun hostHeader(c: TargetCheck.Ok, defPort: Int): String = (if (':' in c.host) "[${c.host}]" else c.host) + (if (c.port == defPort) "" else ":${c.port}")

    fun mqttUrl(t: PushTarget, c: TargetCheck.Ok): String = (if (c.plain) "mqtt" else "mqtts") + "://" + c.host + ":" + c.port + "/" + t.topic.trim()

    /** The request as text for the preview: the HTTP request with its headers and body, or the MQTT packets in words and the payload. */
    fun wire(t: PushTarget, c: TargetCheck.Ok, body: String, sig: String, clientId: String): String = when (t.way) {
        PushWay.WEB -> String(Http1.request(hostHeader(c, if (c.plain) 80 else 443), c.path, headers(sig), body.toByteArray(Charsets.UTF_8)), Charsets.UTF_8).replace("\r\n", "\n")
        PushWay.MQTT -> buildString {
            append("CONNECT client id ").append(clientId)
            if (t.user.isNotBlank()) append(", user name ").append(t.user.trim()).append(", password ").append(Ledger.HIDDEN)
            append(", keep alive ").append(Mqtt.KEEP_ALIVE).append(" s\n")
            append("PUBLISH topic ").append(t.topic.trim()).append(", QoS 1, kept by the broker (retain)\n")
            append(Mqtt.payload(body, sig)).append('\n')
            append("DISCONNECT")
        }
    }

    /** What the ledger keeps for one send (the password never; the signature is not a secret). */
    fun sentWords(t: PushTarget, body: String, sig: String, clientId: String): String = when (t.way) {
        PushWay.WEB -> "JSON: $body; header $HEADER: sha256=$sig"
        PushWay.MQTT -> "CONNECT client id $clientId" + (if (t.user.isNotBlank()) ", user name ${t.user.trim()}, password ${Ledger.HIDDEN}" else "") +
            "; PUBLISH to ${t.topic.trim()} (QoS 1, retained): ${Mqtt.payload(body, sig)}; DISCONNECT"
    }
}

/** The minimal HTTP/1.1 for plain http to your own network (Android refuses cleartext HttpURLConnection). */
object Http1 {
    fun request(hostHeader: String, path: String, headers: List<Pair<String, String>>, body: ByteArray): ByteArray {
        val sb = StringBuilder()
        sb.append("POST ").append(path).append(" HTTP/1.1\r\n")
        sb.append("Host: ").append(hostHeader).append("\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        return sb.toString().toByteArray(Charsets.UTF_8) + body
    }

    /** "HTTP/1.1 204 No Content" -> 204. */
    fun status(line: String?): Int? = line?.let { Regex("^HTTP/1\\.[01] (\\d{3})").find(it)?.groupValues?.get(1)?.toIntOrNull() }

    fun readLine(i: InputStream, max: Int = 8192): String? {
        val b = ByteArrayOutputStream()
        while (b.size() < max) {
            val c = i.read()
            if (c < 0 || c == '\n'.code) break
            b.write(c)
        }
        return if (b.size() == 0) null else String(b.toByteArray(), Charsets.UTF_8).trimEnd('\r')
    }
}

/** MQTT 3.1.1 (OASIS standard, 29 October 2014), the three packets a send needs and the two answers it reads. */
object Mqtt {
    const val KEEP_ALIVE = 30

    /** 2.2.3 Remaining Length: 7 bits a byte, least significant first, the top bit = more bytes follow (at most 4). */
    fun len(n: Int): ByteArray {
        require(n in 0..268_435_455)
        val out = ByteArrayOutputStream()
        var x = n
        do {
            var b = x % 128
            x /= 128
            if (x > 0) b = b or 0x80
            out.write(b)
        } while (x > 0)
        return out.toByteArray()
    }

    /** 1.5.3 a UTF-8 string: its byte length (2 bytes, most significant first), then the bytes. */
    fun str(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        require(b.size <= 65_535)
        return byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b
    }

    /** 3.1 CONNECT: protocol "MQTT", level 4, clean session, the user name and password flags, keep alive; then the client id,
     *  user name, password. A password needs a user name (3.1.2.9). */
    fun connect(clientId: String, user: String?, pass: String?, keepAlive: Int = KEEP_ALIVE): ByteArray {
        val pw = if (user != null) pass else null
        var flags = 0x02
        if (user != null) flags = flags or 0x80
        if (pw != null) flags = flags or 0x40
        val vh = str("MQTT") + byteArrayOf(4, flags.toByte(), (keepAlive shr 8).toByte(), keepAlive.toByte())
        var pl = str(clientId)
        if (user != null) pl += str(user)
        if (pw != null) pl += str(pw)
        val rest = vh + pl
        return byteArrayOf(0x10) + len(rest.size) + rest
    }

    /** 3.3 PUBLISH: the topic, the packet id (QoS 1 and 2 only), the payload. */
    fun publish(topic: String, payload: ByteArray, id: Int, qos: Int = 1, retain: Boolean = true): ByteArray {
        val h = 0x30 or (qos shl 1) or (if (retain) 1 else 0)
        val vh = str(topic) + (if (qos > 0) byteArrayOf((id shr 8).toByte(), id.toByte()) else ByteArray(0))
        val rest = vh + payload
        return byteArrayOf(h.toByte()) + len(rest.size) + rest
    }

    /** 3.14 DISCONNECT. */
    fun disconnect(): ByteArray = byteArrayOf(0xE0.toByte(), 0)

    /** 3.2 CONNACK: its return code (0 = accepted); null = not a CONNACK. */
    fun connack(b: ByteArray): Int? = if (b.size == 4 && b[0] == 0x20.toByte() && b[1] == 2.toByte()) b[3].toInt() and 0xFF else null

    /** 3.4 PUBACK for packet [id]. */
    fun puback(b: ByteArray, id: Int): Boolean =
        b.size == 4 && b[0] == 0x40.toByte() && b[1] == 2.toByte() && (((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)) == id

    /** 3.2.2.3 the return codes in words. */
    fun refused(rc: Int): String = when (rc) {
        1 -> "it does not speak MQTT 3.1.1"
        2 -> "it did not accept the client id"
        3 -> "the MQTT service is not available"
        4 -> "it did not accept the user name or password"
        5 -> "this client is not allowed"
        else -> "code $rc"
    }

    /** The MQTT payload: the signed JSON as a string, and its signature. */
    fun payload(body: String, sig: String): String = "{\"body\":" + Json.write(jStr(body)) + ",\"sig\":\"sha256=" + sig + "\"}"
}

/** The java.net clients (no library): HTTPS through HttpURLConnection, plain HTTP and MQTT over this file's own sockets. */
object PushNet {
    data class Result(val ok: Boolean, val words: String)

    /** An address on your own network once resolved (for a .local name or a private IP). */
    fun local(a: InetAddress): Boolean =
        a.isSiteLocalAddress || a.isLinkLocalAddress || (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)

    fun send(
        t: PushTarget, c: TargetCheck.Ok, body: String, sig: String, pass: String?, clientId: String,
        timeoutMs: Int = 15_000, plainOk: (InetAddress) -> Boolean = { local(it) },
    ): Result = try {
        when (t.way) {
            PushWay.WEB -> web(t, c, body, sig, timeoutMs, plainOk)
            PushWay.MQTT -> mqtt(t, c, body, sig, pass, clientId, timeoutMs, plainOk)
        }
    } catch (e: Exception) {
        Result(false, why(e, c))
    }

    fun why(e: Exception, c: TargetCheck.Ok): String = when (e) {
        is UnknownHostException -> "${c.host} was not found: check the address, and that the phone is on the network your server is on."
        is ConnectException -> "Nothing answered at ${c.host}:${c.port}: is your server running?"
        is SocketTimeoutException -> "No answer from ${c.host} within 15 seconds."
        is SSLException -> "The secure connection failed: this phone does not trust the server's certificate, or it is not for ${c.host}."
        is IOException -> "The connection broke: ${e.message ?: e.javaClass.simpleName}."
        else -> "Not sent (${e.javaClass.simpleName})."
    }

    private fun answer(code: Int): Result = when (code) {
        in 200..299 -> Result(true, "Your server answered $code")
        401, 403 -> Result(false, "Your server refused it ($code): check the address and anything it expects")
        404 -> Result(false, "Your server has no such address (404): check the path")
        in 300..399 -> Result(false, "Your server pointed elsewhere ($code); Air Live follows no redirect: use the final address")
        else -> Result(false, "Your server answered $code")
    }

    private fun web(t: PushTarget, c: TargetCheck.Ok, body: String, sig: String, timeoutMs: Int, plainOk: (InetAddress) -> Boolean): Result {
        val bytes = body.toByteArray(Charsets.UTF_8)
        if (c.plain) {
            val addr = InetAddress.getByName(c.host)
            if (!plainOk(addr)) return Result(false, "${c.host} is not on your own network, so plain http is not used: use https://.")
            if (!NetGate.note(Push.KIND, t.url.trim(), "POST", Push.sentWords(t, body, sig, ""))) return Result(false, NetGate.OFF_WORDS)
            Socket().use { so ->
                so.connect(InetSocketAddress(addr, c.port), timeoutMs)
                so.soTimeout = timeoutMs
                val out = so.getOutputStream()
                out.write(Http1.request(Push.hostHeader(c, 80), c.path, Push.headers(sig), bytes))
                out.flush()
                val code = Http1.status(Http1.readLine(so.getInputStream())) ?: return Result(false, "The answer from ${c.host} was not HTTP.")
                return answer(code)
            }
        }
        if (!NetGate.note(Push.KIND, t.url.trim(), "POST", Push.sentWords(t, body, sig, ""))) return Result(false, NetGate.OFF_WORDS)
        val h = URL(t.url.trim()).openConnection() as HttpURLConnection
        try {
            h.requestMethod = "POST"
            h.doOutput = true
            h.instanceFollowRedirects = false
            h.useCaches = false
            h.connectTimeout = timeoutMs
            h.readTimeout = timeoutMs
            for ((k, v) in Push.headers(sig)) h.setRequestProperty(k, v)
            h.setFixedLengthStreamingMode(bytes.size)
            h.outputStream.use { it.write(bytes) }
            return answer(h.responseCode)
        } finally {
            h.disconnect()
        }
    }

    private fun mqtt(
        t: PushTarget, c: TargetCheck.Ok, body: String, sig: String, pass: String?, clientId: String, timeoutMs: Int,
        plainOk: (InetAddress) -> Boolean,
    ): Result {
        val user = t.user.trim().ifEmpty { null }
        val pw = if (user != null) pass?.ifEmpty { null } else null
        val payload = Mqtt.payload(body, sig).toByteArray(Charsets.UTF_8)
        val addr = InetAddress.getByName(c.host)
        if (c.plain && !plainOk(addr)) return Result(false, "${c.host} is not on your own network, so MQTT without TLS is not used: switch TLS on.")
        if (!NetGate.note(Push.KIND, Push.mqttUrl(t, c), "PUBLISH", Push.sentWords(t, body, sig, clientId))) return Result(false, NetGate.OFF_WORDS)
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(addr, c.port), timeoutMs)
            raw.soTimeout = timeoutMs
            val so: Socket = if (c.plain) raw else {
                val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, c.host, c.port, true) as SSLSocket
                s.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(c.host, s.session)) {
                    s.close()
                    return Result(false, "The broker's certificate is not for ${c.host}.")
                }
                s
            }
            so.use { k ->
                val out = k.getOutputStream()
                val inp = DataInputStream(k.getInputStream())
                out.write(Mqtt.connect(clientId, user, pw))
                out.flush()
                val ack = ByteArray(4).also { inp.readFully(it) }
                val rc = Mqtt.connack(ack) ?: return Result(false, "The answer from ${c.host} was not MQTT 3.1.1.")
                if (rc != 0) return Result(false, "The broker refused: ${Mqtt.refused(rc)}.")
                out.write(Mqtt.publish(t.topic.trim(), payload, 1))
                out.flush()
                val pa = ByteArray(4).also { inp.readFully(it) }
                if (!Mqtt.puback(pa, 1)) return Result(false, "The broker did not confirm the message.")
                out.write(Mqtt.disconnect())
                out.flush()
                return Result(true, "The broker took it (QoS 1)")
            }
        } catch (e: Exception) {
            try { raw.close() } catch (_: Exception) {}
            throw e
        }
    }
}

/** The list of sends: filesDir/push/log.tsv, newest first, the last [KEEP], written whole and atomically. */
object PushLog {
    const val KEEP = 60

    fun line(p: PushSend): String = listOf(p.at.toString(), p.day.toString(), if (p.ok) "1" else "0", p.bytes.toString(),
        p.words.replace(Regex("[\\t\\r\\n]+"), " ")).joinToString("\t")

    fun parse(l: String): PushSend? {
        val p = l.split('\t')
        if (p.size < 5) return null
        return try { PushSend(p[0].toLong(), LocalDate.parse(p[1]), p[2] == "1", p[4], p[3].toInt()) } catch (_: Exception) { null }
    }

    fun read(dir: File): List<PushSend> =
        try { File(dir, "log.tsv").takeIf { it.exists() }?.zLines()?.mapNotNull(::parse) } catch (_: Exception) { null }.orEmpty()
            .sortedByDescending { it.at }.take(KEEP)

    fun write(dir: File, list: List<PushSend>) {
        dir.mkdirs()
        val f = File(dir, "log.tsv")
        val tmp = File(dir, "log.tsv.tmp")
        SafeIo.writeAtomic(f, (list.take(KEEP).joinToString("") { line(it) + "\n" }).toByteArray(), tmp)
    }
}

object PushText {
    /** One privacy paragraph. */
    const val PRIVACY = "Push to your own server (4.14), off until you switch it on, save a server and approve the first send on a preview of " +
        "its exact bytes: then once a day, after 08:00, Air Live sends the day before's totals (steps, distance, calories burned, " +
        "resting heart rate, heart rate variability, minutes asleep, active zone minutes and readiness, each only when the day has " +
        "it) with that date, signed with a secret made on this phone, to the one address you typed: a web address you run (HTTPS, " +
        "or plain HTTP only to an address on your own network) or your own MQTT broker. Never minutes, places, notes or names, and " +
        "nowhere else. The address, the optional user name and password and the secret are kept in the app's private preferences on " +
        "this phone; the list of sends (time, day, result, size) in its private storage (filesDir/push) until Delete all history. Each " +
        "send is also a line in the request ledger."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Yesterday's day totals, signed, sent once a day" to "push to your own server: daily totals to a machine you run",
    )
    val NUMS: List<Num> = emptyList()
}

/** The part: the server and secrets (PushKeep), the preview, the first send on your "Send this", then the daily send. */
object PushPart : OutPart {
    private var app: Context? = null
    @Volatile private var keep: PushKeep = PushKeep.Mem()
    private var dir: File? = null
    private val io by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "push").apply { isDaemon = true } } }
    private val sending = AtomicBoolean(false)
    @Volatile private var lastCheck = 0L
    private val zone: ZoneId get() = ZoneId.systemDefault()

    override fun init(app: Context) {
        this.app = app
        keep = PushDroid.keep(app)
        val d = File(app.filesDir, "push")
        dir = d
        val log = try { PushLog.read(d) } catch (_: Exception) { emptyList() }
        val k = keep
        Out.set {
            it.copy(push = PushUi(
                ready = true, target = Push.target(k), approvedFor = k.get(Push.K_APPROVED),
                sentDay = k.get(Push.K_SENT)?.let { s -> try { LocalDate.parse(s) } catch (_: Exception) { null } }, log = log,
            ))
        }
        // C-50 (b) (critic round 2): the password and the secret are sealed (two Keystore decrypts): read off the main
        // thread, not on every cold start's first frame
        io.execute {
            val pass = try { !k.get(Push.K_PASS).isNullOrEmpty() } catch (_: Exception) { false }
            val tail = try { k.get(Push.K_SECRET)?.takeLast(4) } catch (_: Exception) { null }
            Out.set { it.copy(push = it.push.copy(hasPass = pass, secretTail = tail)) }
        }
        if (Out.on(Push.ON)) schedule(true)
    }

    private fun schedule(on: Boolean) {
        val a = app ?: return
        io.execute {
            val ok = try { PushDroid.schedule(a, on) } catch (_: Exception) { false }
            Out.set { it.copy(push = it.push.copy(job = if (on) ok else null)) }
        }
    }

    private fun clientId(): String = keep.get(Push.K_CLIENT) ?: Push.newClient().also { keep.put(Push.K_CLIENT, it) }

    /** Tests: the settings from [k] (in memory) instead of the phone's preferences. */
    internal fun useKeep(k: PushKeep) { keep = k }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Switch && c.key == Push.ON) { schedule(c.on); return }
        if (c is OutCmd.Pref && c.key == Push.ON) { schedule(c.value == "1"); return }
        if (c !is OutCmd.Push) return
        when (val x = c.c) {
            is PushCmd.Save -> {
                Push.save(keep, x.target)
                if (x.pass != null) keep.put(Push.K_PASS, x.pass.ifEmpty { null })
                val has = !keep.get(Push.K_PASS).isNullOrEmpty()
                Out.set { it.copy(push = it.push.copy(target = x.target, hasPass = has, preview = null, previewWhy = null)) }
            }
            PushCmd.NewSecret -> {
                val s = Push.newSecret()
                keep.put(Push.K_SECRET, s)
                // C-50 (b) (critic round 2): read back. A key store that refused to seal it keeps the old secret (or
                // none): the screen showed the new one's last 4 and every send then said "Make the secret first"
                val kept = keep.get(Push.K_SECRET)
                Out.set {
                    it.copy(push = if (Push.kept(s, kept)) it.push.copy(secretTail = s.takeLast(4), secretOnce = s, secretNotKept = false, preview = null)
                    else it.push.copy(secretTail = kept?.takeLast(4), secretOnce = null, secretNotKept = true))
                }
            }
            PushCmd.Copied -> Out.set { it.copy(push = it.push.copy(secretOnce = null)) }
            PushCmd.Preview -> io.execute { preview() }
            PushCmd.SendThis -> {
                val p = Out.state.push.preview ?: return
                val t = Out.state.push.target
                if (Push.check(t) !is TargetCheck.Ok || keep.get(Push.K_SECRET) == null) return
                val print = Push.print(t)
                keep.put(Push.K_APPROVED, print)
                Out.set { it.copy(push = it.push.copy(approvedFor = print)) }
                io.execute { sendNow(p.day, p.body) }
            }
            PushCmd.SendNow -> io.execute {
                val day = Push.lastDay(System.currentTimeMillis(), zone, DayClock.endMin)
                val tot = Push.totalsFrom(Out.ui(), day)
                if (tot == null) noDay(day) else sendNow(day, Push.body(tot))
            }
            PushCmd.Cleared -> Out.set { it.copy(push = it.push.copy(log = emptyList(), preview = null, previewWhy = null)) }
        }
    }

    /** The exact payload for yesterday, from the app's day table (the push thread). */
    private fun preview() {
        val t = Out.state.push.target
        val day = Push.lastDay(System.currentTimeMillis(), zone, DayClock.endMin)
        val tot = try { Push.totalsFrom(Out.ui(), day) } catch (_: Exception) { null }
        if (tot == null) {
            Out.set { it.copy(push = it.push.copy(preview = null, previewWhy = Push.noDay(day))) }
            return
        }
        val body = Push.body(tot)
        val sig = keep.get(Push.K_SECRET)?.let { Push.sign(it, body) }
        val c = Push.check(t) as? TargetCheck.Ok
        val wire = if (c != null && sig != null) Push.wire(t, c, body, sig, clientId()) else null
        Out.set { it.copy(push = it.push.copy(preview = PushPreview(day, body, sig, wire, Push.missing(tot)), previewWhy = null)) }
    }

    private fun record(p: PushSend): List<PushSend> {
        val list = (listOf(p) + Out.state.push.log).take(PushLog.KEEP)
        dir?.let { d -> try { PushLog.write(d, list) } catch (_: Exception) {} }
        return list
    }

    private fun noDay(day: LocalDate) {
        val now = System.currentTimeMillis()
        keep.put(Push.K_TRIES, Tries.after(Tries.parse(keep.get(Push.K_TRIES)), day, now).text())
        val log = record(PushSend(now, day, false, Push.noDay(day), 0))
        Out.set { it.copy(push = it.push.copy(log = log)) }
    }

    /** Sends [body] for [day] now (never two at once); true = your server took it. */
    private fun sendNow(day: LocalDate, body: String): Boolean {
        if (!sending.compareAndSet(false, true)) return false
        Out.set { it.copy(push = it.push.copy(busy = true)) }
        try {
            val t = Push.target(keep)
            val secret = keep.get(Push.K_SECRET)
            val now = System.currentTimeMillis()
            val r = when (val c = Push.check(t)) {
                is TargetCheck.Bad -> PushNet.Result(false, c.why)
                is TargetCheck.Ok -> when {
                    !NetGate.on -> PushNet.Result(false, NetGate.OFF_WORDS)
                    secret == null -> PushNet.Result(false, "Make the secret first.")
                    else -> PushNet.send(t, c, body, Push.sign(secret, body), keep.get(Push.K_PASS), clientId())
                }
            }
            keep.put(Push.K_TRIES, Tries.after(Tries.parse(keep.get(Push.K_TRIES)), day, now).text())
            if (r.ok) keep.put(Push.K_SENT, day.toString())
            val log = record(PushSend(now, day, r.ok, r.words, body.toByteArray(Charsets.UTF_8).size))
            Out.set { it.copy(push = it.push.copy(busy = false, log = log, sentDay = if (r.ok) day else it.push.sentDay)) }
            return r.ok
        } catch (_: Exception) {
            Out.set { it.copy(push = it.push.copy(busy = false)) }
            return false
        } finally {
            sending.set(false)
        }
    }

    /** The day to send now from the settings alone (nothing read yet): switch on, a good server, a secret, approved, due. */
    fun dueDay(now: Long): LocalDate? {
        if (!NetGate.on || !Out.on(Push.ON)) return null
        val t = Push.target(keep)
        if (Push.check(t) !is TargetCheck.Ok || keep.get(Push.K_SECRET) == null) return null
        if (keep.get(Push.K_APPROVED) != Push.print(t)) return null
        val sent = keep.get(Push.K_SENT)?.let { try { LocalDate.parse(it) } catch (_: Exception) { null } }
        return Push.due(now, zone, DayClock.endMin, sent, Tries.parse(keep.get(Push.K_TRIES)))
    }

    /** The daily send ([PushJob]'s thread, or the push thread while the app ticks); [wait] = the app may still be loading. */
    fun runDue(ui: () -> UiState, wait: Boolean): Boolean {
        val day = dueDay(System.currentTimeMillis()) ?: return false
        var s = ui()
        if (wait) {
            var w = 0
            while (s.ins == null && w < 90_000) { Thread.sleep(3_000); w += 3_000; s = ui() }
        }
        val tot = Push.totalsFrom(s, day)
        if (tot == null) { noDay(day); return false }
        return sendNow(day, Push.body(tot))
    }

    override fun onSecond(now: Long, s: UiState) {
        if (now - lastCheck < 60_000) return
        lastCheck = now
        if (s.ins == null || sending.get() || dueDay(now) == null) return
        io.execute { try { runDue({ s }, wait = false) } catch (_: Exception) {} }
    }
}

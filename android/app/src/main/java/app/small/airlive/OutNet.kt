package app.small.airlive

import androidx.compose.ui.graphics.toArgb
import java.util.Locale
import kotlin.math.roundToInt

/*
 * Air Live 4.3, fork DEVICES: H7 TV or laptop screen, H14 two hearts, H18 hooks for automation apps, H20 heart rate
 * repeater, H22 wakes when the band appears, I6 room lights follow your zone. This file is the state the screens draw
 * and every decision, kept free of Android so the unit tests run it as it runs on the phone. The sockets, Bluetooth and
 * Android's companion service are in OutNetAndroid.kt ([NetOut]).
 *
 * Privacy (each one only after its switch is on): the TV page stays on the home Wi-Fi behind a 6-digit PIN; the
 * repeater sends only the bpm (and beat gaps) to a device that connects; the lights get only a colour and a brightness
 * over the local network; the hooks are broadcasts on this phone; two hearts and band wake only listen.
 */

// ================================================================ state

data class NetUi(
    val tv: TvUi = TvUi(),
    val two: TwoUi = TwoUi(),
    val hooks: HookUi = HookUi(),
    val rep: RepUi = RepUi(),
    val wake: BandWakeUi = BandWakeUi(),
    val lights: LightsUi = LightsUi(),
)

/** H7: the page on the home Wi-Fi. [url] and [pin] only while it serves; [why] = why it does not. */
data class TvUi(val on: Boolean = false, val url: String? = null, val pin: String? = null, val watching: Int = 0, val why: String? = null)

/** H14: a device seen sharing heart rate (not the band). */
data class StrapFound(val address: String, val name: String, val rssi: Int)

enum class StrapState { OFF, SCANNING, CONNECTING, LINKED, LOST }

/**
 * H14: the second heart. [mine] / [theirs] = the last 10 minutes a second at a time (0 = no fresh reading), oldest
 * first; [z2Mine] / [z2Theirs] = seconds at zone 2 or above since linked; [low] = their lowest 60-second average so far.
 */
data class TwoUi(
    val state: StrapState = StrapState.OFF,
    val found: List<StrapFound> = emptyList(),
    val name: String? = null,
    val bpm: Int? = null,
    val mine: IntArray? = null,
    val theirs: IntArray? = null,
    val z2Mine: Int = 0,
    val z2Theirs: Int = 0,
    val low: Int? = null,
    val since: Long? = null,
    val why: String? = null,
)

/** H18: what the hooks sent since the app started. */
data class HookUi(val sent: Int = 0, val last: String? = null, val lastAt: Long? = null)

/** H20: the repeater. [clients] = names of devices connected now; [subscribed] = how many take the heart rate. */
data class RepUi(val on: Boolean = false, val advertising: Boolean = false, val clients: List<String> = emptyList(), val subscribed: Int = 0, val why: String? = null)

/** H22: the companion pairing. [paired] = the band's name when Android watches for it. */
data class BandWakeUi(val paired: String? = null, val appearedAt: Long? = null, val goneAt: Long? = null, val why: String? = null)

/** I6: the bulbs and the last command. */
data class LightsUi(val bulbs: List<Bulb> = emptyList(), val finding: Boolean = false, val found: Int? = null, val last: String? = null, val lastAt: Long? = null, val why: String? = null)

sealed interface NetCmd {
    // H7
    data object TvNewPin : NetCmd
    // H14
    data object TwoScan : NetCmd
    data class TwoLink(val f: StrapFound) : NetCmd
    data object TwoUnlink : NetCmd
    // I6
    data object LightsFind : NetCmd
    data class LightsAdd(val b: Bulb) : NetCmd
    data class LightsRemove(val ip: String) : NetCmd
    data object LightsTest : NetCmd
    // H22
    data object WakeUnpair : NetCmd
    data object WakeCheck : NetCmd
}

/** The 4.3 switch keys of this part. */
object NetKeys {
    const val TV = "h7.on"
    const val TWO_LABEL = "h14.label"
    const val TWO_AGE = "h14.age"
    const val TWO_ADDR = "h14.addr"
    const val HOOKS = "h18.on"
    const val HOOK_ABOVE = "h18.above"
    const val REP = "h20.on"
    const val REP_NAME = "h20.name"
    const val WAKE_REC = "h22.rec"
    const val LIGHTS = "i6.on"
    const val LIGHTS_MODE = "i6.mode"
    const val LIGHTS_BULBS = "i6.bulbs"

    /** Switches that end with the process: a page, a radio or a light left on by itself after a restart would surprise. */
    val SESSION = listOf(TV, REP, LIGHTS)
}

/** One second's fresh bpm for the 10-minute lines: the band's live value under 5 s old, else 0. */
fun freshBpm(s: UiState): Int = if (s.connected && s.bpm != null && s.hrStaleS < 5) s.bpm else 0

/** Append [v] to a 600-second line (oldest first), as a new array. */
fun line600(old: IntArray?, v: Int): IntArray {
    val n = 600
    val out = IntArray(n)
    if (old != null && old.size == n) System.arraycopy(old, 1, out, 0, n - 1)
    out[n - 1] = v
    return out
}

// ================================================================ H7 TV or laptop screen

/** A request head as the server read it (no body). */
data class TvReq(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>) {
    val cookies: Map<String, String> get() = headers["cookie"]?.split(';')?.mapNotNull { p ->
        val i = p.indexOf('='); if (i <= 0) null else p.substring(0, i).trim() to p.substring(i + 1).trim()
    }?.toMap().orEmpty()
    val length: Int get() = headers["content-length"]?.trim()?.toIntOrNull()?.coerceIn(0, TvHttp.MAX_BODY) ?: 0
}

/** What the server writes back. */
class TvResp(val status: Int, val type: String, val body: ByteArray, val extra: List<String> = emptyList()) {
    val text: String get() = String(body, Charsets.UTF_8)
}

/** The live numbers the page shows, built on the main thread once a second. */
data class TvSnap(val bpm: Int?, val zone: Int?, val zoneWord: String?, val rest: Int?, val rec: String?, val line: IntArray?, val at: Long, val linked: Boolean) {
    fun json(): String = Json.write(jObj(
        "bpm" to (bpm?.let { jNum(it) } ?: J.Null),
        "zone" to (zone?.let { jNum(it) } ?: J.Null),
        "zoneWord" to (zoneWord?.let { jStr(it) } ?: J.Null),
        "rest" to (rest?.let { jNum(it) } ?: J.Null),
        "rec" to (rec?.let { jStr(it) } ?: J.Null),
        "linked" to J.Bool(linked),
        "at" to jNum(at.toDouble()),
        "line" to jArr((line ?: IntArray(0)).map { jNum(it) }),
    ))

    companion object {
        fun of(s: UiState, line: IntArray?, now: Long): TvSnap {
            if (Demo.active) return TvSnap(null, null, null, null, null, null, 0, false) // 4.14 W5: the TV page shows nothing real in demo mode
            val b = freshBpm(s).takeIf { it > 0 }
            val z = s.zones
            val zone = if (b != null && z != null) z.zoneOf(b) else null
            return TvSnap(
                b, zone, zone?.let { ZONE_WORDS.getOrNull(it) },
                s.history?.restingHr ?: s.restLatest?.first,
                if (s.recording) TrackMath.clock(s.recordS) else null, line, now, s.connected,
            )
        }
    }
}

object TvHttp {
    /** The page's port on the home Wi-Fi. */
    const val PORT = 8787
    const val MAX_HEAD = 8_192
    const val MAX_BODY = 256
    const val COOKIE = "airlive"

    /** The request line and headers (the text before the empty line); null = not HTTP. */
    fun parse(head: String): TvReq? {
        val lines = head.split("\r\n", "\n").filter { it.isNotEmpty() }
        val first = lines.firstOrNull()?.split(' ') ?: return null
        if (first.size < 3 || !first[2].startsWith("HTTP/")) return null
        val method = first[0].uppercase(Locale.US)
        if (method !in setOf("GET", "POST", "HEAD")) return null
        val target = first[1]
        if (!target.startsWith("/")) return null
        val path = target.substringBefore('?')
        val query = if ('?' in target) form(target.substringAfter('?')) else emptyMap()
        val headers = lines.drop(1).mapNotNull { l ->
            val i = l.indexOf(':'); if (i <= 0) null else l.substring(0, i).trim().lowercase(Locale.US) to l.substring(i + 1).trim()
        }.toMap()
        return TvReq(method, path, query, headers)
    }

    /** "a=1&b=2" (the PIN form's body or a query), percent-decoded. */
    fun form(s: String): Map<String, String> = s.split('&').mapNotNull { p ->
        val i = p.indexOf('=')
        if (i <= 0) null else dec(p.substring(0, i)) to dec(p.substring(i + 1))
    }.toMap()

    private fun dec(s: String): String = try { java.net.URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    /** Same answer time for a right and a wrong PIN of the same length. */
    fun same(a: String?, b: String?): Boolean {
        if (a == null || b == null || a.length != b.length) return false
        var d = 0
        for (i in a.indices) d = d or (a[i].code xor b[i].code)
        return d == 0
    }

    /**
     * The whole server's answer to one request: [pin] = this start's PIN, [token] = the cookie a right PIN gets, [snap] =
     * the live numbers now, [guard] = wrong-PIN counting per address, [from] = the caller's address.
     */
    fun route(r: TvReq, body: String, pin: String, token: String, snap: () -> TvSnap, guard: TvGuard, from: String, now: Long): TvResp {
        val authed = same(r.cookies[COOKIE], token)
        return when {
            r.path == "/pin" && r.method == "POST" -> {
                if (guard.locked(from, now)) return page(429, TvPage.pinForm("Too many wrong PINs. Wait a minute, then try again."))
                val given = form(body)["pin"]?.filter { it.isDigit() }
                if (same(given, pin)) {
                    guard.clear(from)
                    TvResp(303, "text/plain; charset=utf-8", "See /".toByteArray(), listOf("Location: /", "Set-Cookie: $COOKIE=$token; Path=/; HttpOnly; SameSite=Strict"))
                } else {
                    guard.wrong(from, now)
                    page(401, TvPage.pinForm("That PIN is not right. It is on the phone, under TV or laptop screen."))
                }
            }
            r.path == "/" && (r.method == "GET" || r.method == "HEAD") -> if (authed) page(200, TvPage.live()) else page(200, TvPage.pinForm(null))
            r.path == "/live.json" && r.method == "GET" ->
                if (authed) TvResp(200, "application/json; charset=utf-8", snap().json().toByteArray(), listOf("Cache-Control: no-store"))
                else TvResp(401, "application/json; charset=utf-8", "{\"error\":\"pin\"}".toByteArray())
            else -> TvResp(404, "text/plain; charset=utf-8", "Not found".toByteArray())
        }
    }

    private fun page(code: Int, html: String) = TvResp(code, "text/html; charset=utf-8", html.toByteArray(), listOf("Cache-Control: no-store"))

    /** The bytes on the wire: status line, headers, body (HEAD keeps the length, drops the body). */
    fun write(resp: TvResp, head: Boolean = false): ByteArray {
        val reason = mapOf(200 to "OK", 303 to "See Other", 401 to "Unauthorized", 404 to "Not Found", 429 to "Too Many Requests", 403 to "Forbidden")[resp.status] ?: "OK"
        val h = StringBuilder("HTTP/1.1 ${resp.status} $reason\r\n")
        h.append("Content-Type: ${resp.type}\r\n").append("Content-Length: ${resp.body.size}\r\n")
        h.append("Connection: close\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n")
        h.append("Content-Security-Policy: default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; img-src 'self' data:\r\n")
        resp.extra.forEach { h.append(it).append("\r\n") }
        h.append("\r\n")
        val hb = h.toString().toByteArray(Charsets.UTF_8)
        return if (head) hb else hb + resp.body
    }

    /** A fresh 6-digit PIN (leading zeros kept). */
    fun pin(r: java.util.Random): String = String.format(Locale.US, "%06d", r.nextInt(1_000_000))

    /** The cookie a right PIN gets: 32 hex characters. */
    fun token(r: java.util.Random): String = (1..16).joinToString("") { String.format(Locale.US, "%02x", r.nextInt(256)) }
}

/** Wrong PINs per address: 5 in a minute lock that address out for a minute. */
class TvGuard {
    private val wrong = HashMap<String, MutableList<Long>>()
    private val until = HashMap<String, Long>()

    @Synchronized fun locked(ip: String, now: Long): Boolean = (until[ip] ?: 0L) > now

    @Synchronized fun wrong(ip: String, now: Long) {
        val l = wrong.getOrPut(ip) { ArrayList() }
        l.removeAll { now - it > 60_000 }
        l += now
        if (l.size >= 5) { until[ip] = now + 60_000; l.clear() }
    }

    @Synchronized fun clear(ip: String) { wrong.remove(ip); until.remove(ip) }
}

/** The phone's network interfaces as the address picker sees them. */
data class Iface(val name: String, val up: Boolean, val loopback: Boolean, val v4: List<ByteArray>)

object TvAddr {
    /** C-25 (b): why no port opened: the build without network has none to open; otherwise another app holds it. */
    fun noPortWhy(hasInternet: Boolean): String =
        if (!hasInternet) "This build has no network, so the TV page cannot open."
        else "Another app holds the page's port on this phone; try again in a minute."

    /** A private IPv4 address (10/8, 172.16/12, 192.168/16, 169.254/16 link-local): the only callers the page answers. */
    fun private(a: ByteArray): Boolean {
        if (a.size != 4) return false
        val b0 = a[0].toInt() and 0xFF
        val b1 = a[1].toInt() and 0xFF
        return b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) || (b0 == 169 && b1 == 254)
    }

    /** The Wi-Fi address to serve on: a private IPv4 on an interface named like Wi-Fi (wlan, swlan for a hotspot) or a
     *  wired one (eth); mobile data (rmnet, ccmni ...) never. Null = not on Wi-Fi. */
    fun pick(ifaces: List<Iface>): ByteArray? {
        val ok = ifaces.filter { it.up && !it.loopback && (it.name.startsWith("wlan") || it.name.startsWith("swlan") || it.name.startsWith("ap") || it.name.startsWith("eth")) }
        val ordered = ok.sortedBy { if (it.name.startsWith("wlan")) 0 else if (it.name.startsWith("eth")) 1 else 2 }
        return ordered.firstNotNullOfOrNull { f -> f.v4.firstOrNull { private(it) } }
    }

    fun text(a: ByteArray): String = a.joinToString(".") { (it.toInt() and 0xFF).toString() }
}

/** The page: one file, CLEAR's colours in both themes (the TV's or laptop's dark setting), Inter served by the phone. */
object TvPage {
    private const val STYLE = """
@font-face{font-family:Inter;src:url(/inter.ttf)}
@font-face{font-family:InterSemi;src:url(/inter-semibold.ttf)}
:root{--bg:#F2F4F7;--surface:#FFFFFF;--text:#12151A;--text2:#4A5362;--accent:#1F5AD1;--grid:#D3D8DF;--live:#C4302B;
--z1:#B56B33;--z2:#C25A2E;--z3:#B23A2A;--z4:#8F2230;--z5:#5E1630}
@media (prefers-color-scheme:dark){:root{--bg:#0D0F12;--surface:#171A1F;--text:#F1F3F6;--text2:#B7BFCB;--accent:#8DB3FF;--grid:#2E333B;--live:#FF6B63;
--z1:#9C6A44;--z2:#C77A4F;--z3:#E8875F;--z4:#FF9E86;--z5:#FFC2B3}}
*{box-sizing:border-box}html,body{margin:0;height:100%;background:var(--bg);color:var(--text);font-family:Inter,system-ui,sans-serif}
main{min-height:100%;display:flex;flex-direction:column;justify-content:center;padding:4vh 6vw;gap:3vh}
.k{font-size:clamp(16px,2.2vw,28px);color:var(--text2)}
.n{font-family:InterSemi,Inter,sans-serif;font-weight:600;font-size:clamp(96px,22vw,320px);line-height:1;font-variant-numeric:tabular-nums}
.u{font-size:clamp(20px,3vw,44px);color:var(--text2);margin-left:.3em}
.row{display:flex;gap:4vw;flex-wrap:wrap;font-size:clamp(18px,2.6vw,36px)}
.chip{display:inline-flex;align-items:center;gap:.5em;background:var(--surface);border-radius:999px;padding:.3em .9em}
.dot{width:.7em;height:.7em;border-radius:50%;background:var(--grid)}
svg{width:100%;height:28vh;background:var(--surface);border-radius:16px}
form{display:flex;flex-direction:column;gap:16px;max-width:420px}
input{font:inherit;font-size:40px;letter-spacing:.3em;padding:12px 16px;border-radius:12px;border:1px solid var(--text2);background:var(--surface);color:var(--text)}
button{font:inherit;font-size:22px;padding:14px;border:0;border-radius:12px;background:var(--accent);color:var(--bg)}
"""

    /** The PIN form; [error] = why the last try failed. */
    fun pinForm(error: String?): String = """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Air Live</title><style>$STYLE</style></head><body><main>
<div class="k">Air Live · your band's heart rate on this screen</div>
<form method="post" action="/pin"><label class="k" for="p">PIN shown on the phone</label>
<input id="p" name="pin" inputmode="numeric" autocomplete="off" maxlength="6" pattern="[0-9]{6}" required autofocus>
<button type="submit">Show my heart rate</button></form>
${if (error != null) "<div class=\"k\" role=\"alert\">${esc(error)}</div>" else ""}
<div class="k">The page stays on your Wi-Fi. Nothing is sent anywhere else.</div>
</main></body></html>"""

    /** The live page: polls /live.json once a second; the line is the last 10 minutes. */
    fun live(): String = """<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Air Live heart rate</title><style>$STYLE</style></head><body><main>
<div class="k" id="state">Heart rate · from your band</div>
<div><span class="n" id="bpm">–</span><span class="u">bpm</span></div>
<div class="row"><span class="chip"><span class="dot" id="dot"></span><span id="zone">No zone yet</span></span><span class="chip" id="rest">Resting –</span><span class="chip" id="rec" hidden></span></div>
<svg id="line" viewBox="0 0 600 200" preserveAspectRatio="none" role="img" aria-label="Last 10 minutes"><polyline id="pl" fill="none" stroke="var(--live)" stroke-width="3" vector-effect="non-scaling-stroke" points=""/></svg>
<div class="k">Last 10 minutes · gaps are seconds with no reading</div>
</main><script>
function seg(l){var lo=1e9,hi=0;l.forEach(function(v){if(v>0){lo=Math.min(lo,v);hi=Math.max(hi,v)}});if(hi==0)return [];lo-=5;hi+=5;var out=[],cur=[];
l.forEach(function(v,i){if(v>0){cur.push(i+','+(200-(v-lo)/(hi-lo)*200).toFixed(1))}else if(cur.length){out.push(cur.join(' '));cur=[]}});if(cur.length)out.push(cur.join(' '));return out}
function draw(d){document.getElementById('bpm').textContent=d.bpm==null?'–':d.bpm;
document.getElementById('state').textContent=d.bpm==null?(d.linked?'Waiting for the band\'s beat':'Band not linked to the phone'):'Heart rate · from your band, now';
document.getElementById('zone').textContent=d.zone==null?'No zone yet':(d.zone>0?'Zone '+d.zone+' · '+d.zoneWord:d.zoneWord);
document.getElementById('dot').style.background=d.zone>0?'var(--z'+d.zone+')':'var(--grid)';
document.getElementById('rest').textContent='Resting '+(d.rest==null?'–':d.rest+' bpm');
var r=document.getElementById('rec');if(d.rec){r.hidden=false;r.textContent='Recording '+d.rec}else r.hidden=true;
var svg=document.getElementById('line');svg.querySelectorAll('polyline.x').forEach(function(e){e.remove()});var p=seg(d.line);
document.getElementById('pl').setAttribute('points',p.length?p[p.length-1]:'');
for(var i=0;i<p.length-1;i++){var e=document.createElementNS('http://www.w3.org/2000/svg','polyline');e.setAttribute('class','x');e.setAttribute('fill','none');e.setAttribute('stroke','var(--live)');e.setAttribute('stroke-width','3');e.setAttribute('vector-effect','non-scaling-stroke');e.setAttribute('points',p[i]);svg.appendChild(e)}}
function tick(){fetch('/live.json',{cache:'no-store'}).then(function(r){if(r.status==401){location.reload();throw 0}return r.json()}).then(draw).catch(function(){document.getElementById('state').textContent='The phone stopped the page or left the Wi-Fi'})}
tick();setInterval(tick,1000);
</script></body></html>"""

    fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}

/** Who watched in the last 10 seconds (one per address). */
class TvWatchers {
    private val seen = HashMap<String, Long>()
    @Synchronized fun saw(ip: String, now: Long) { seen[ip] = now }
    @Synchronized fun count(now: Long): Int { seen.entries.removeAll { now - it.value > 10_000 }; return seen.size }
}

// ================================================================ H18 hooks for automation apps

data class HookEvent(val action: String, val bpm: Int?, val zone: Int?, val at: Long)

/**
 * H18: what to announce. ZONE_CHANGED once a new zone has held for [HOLD_MS]; HR_ABOVE on crossing [above] upward
 * (armed again once the heart is 5 bpm below it); SESSION_STARTED / SESSION_ENDED when a recording starts or stops.
 */
class HookDetector {
    private var zone: Int? = null
    private var cand: Int? = null
    private var candAt = 0L
    private var armed = true
    private var rec: Boolean? = null

    fun feed(now: Long, bpm: Int?, z: Zones?, recording: Boolean, above: Int?): List<HookEvent> {
        val out = ArrayList<HookEvent>(2)
        val zn = if (bpm != null && z != null) z.zoneOf(bpm) else null
        if (zn != null) {
            if (zn == zone) cand = null
            else if (zn != cand) { cand = zn; candAt = now }
            else if (now - candAt >= HOLD_MS) {
                if (zone != null) out += HookEvent(ZONE_CHANGED, bpm, zn, now)
                zone = zn; cand = null
            }
        }
        if (bpm != null && above != null) {
            if (armed && bpm > above) { out += HookEvent(HR_ABOVE, bpm, zn, now); armed = false }
            else if (!armed && bpm <= above - 5) armed = true
        }
        val was = rec
        rec = recording
        if (was != null && was != recording) out += HookEvent(if (recording) SESSION_STARTED else SESSION_ENDED, bpm, zn, now)
        return out
    }

    companion object {
        const val HOLD_MS = 20_000L
        const val ZONE_CHANGED = "app.small.airlive.ZONE_CHANGED"
        const val HR_ABOVE = "app.small.airlive.HR_ABOVE"
        const val SESSION_STARTED = "app.small.airlive.SESSION_STARTED"
        const val SESSION_ENDED = "app.small.airlive.SESSION_ENDED"
        val ACTIONS = listOf(ZONE_CHANGED, HR_ABOVE, SESSION_STARTED, SESSION_ENDED)
        /** The extras on every broadcast: bpm (int, -1 = none), zone (int 0-5, -1 = none), at (long, epoch ms). */
        const val EXTRAS = "bpm (int, -1 = none), zone (int 0-5, -1 = none), at (long, epoch ms)"
        const val DEFAULT_ABOVE = 150

        fun short(action: String): String = action.substringAfterLast('.')

        /** Plain words for an action (full or short name). */
        fun label(action: String): String = when (short(action)) {
            short(ZONE_CHANGED) -> "Zone changed"
            short(HR_ABOVE) -> "Heart rate above your number"
            short(SESSION_STARTED) -> "Recording started"
            short(SESSION_ENDED) -> "Recording ended"
            else -> short(action)
        }
    }
}

// ================================================================ H20 heart rate repeater

object HrPacket {
    /** Body sensor location (0x2A38): 2 = wrist. */
    const val WRIST: Byte = 2

    /**
     * A Heart Rate Measurement (0x2A37) for the band's bpm: 8-bit value when it fits, skin contact when the band says it,
     * beat gaps (ms -> 1/1024 s) when given, at most 9 so the packet fits the default 20-byte payload.
     */
    fun encode(bpm: Int, rrMs: List<Int>, contact: Boolean?): ByteArray {
        val wide = bpm > 255
        val rr = rrMs.filter { it in 200..3000 }.takeLast(if (wide) 8 else 9)
        var flags = if (wide) 0x01 else 0
        if (contact != null) flags = flags or 0x04 or (if (contact) 0x02 else 0)
        if (rr.isNotEmpty()) flags = flags or 0x10
        val out = ArrayList<Byte>()
        out += flags.toByte()
        if (wide) { out += (bpm and 0xFF).toByte(); out += ((bpm shr 8) and 0xFF).toByte() } else out += bpm.coerceIn(0, 255).toByte()
        rr.forEach { ms -> val v = (ms * 1024 + 500) / 1000; out += (v and 0xFF).toByte(); out += ((v shr 8) and 0xFF).toByte() }
        return out.toByteArray()
    }
}

// ================================================================ H14 two hearts

object Duel {
    /** "You are 12 lower than Gym strap" / "Same as ..." / waiting words. */
    fun words(mine: Int?, theirs: Int?, label: String): String = when {
        mine == null && theirs == null -> "Waiting for both heart rates"
        mine == null -> "Waiting for your band's heart rate"
        theirs == null -> "Waiting for $label's heart rate"
        mine == theirs -> "Level with $label"
        mine < theirs -> "You are ${theirs - mine} lower than $label"
        else -> "You are ${mine - theirs} higher than $label"
    }

    /** The lowest 60-second average of a 1-per-second line (0 = no reading; a minute needs 45 readings); null = none yet. */
    fun lowestMinute(line: IntArray?): Int? {
        if (line == null) return null
        var best: Double? = null
        for (end in 60..line.size) {
            var sum = 0; var n = 0
            for (i in end - 60 until end) if (line[i] > 0) { sum += line[i]; n++ }
            if (n >= 45) { val a = sum.toDouble() / n; if (best == null || a < best) best = a }
        }
        return best?.roundToInt()
    }

    /** Zones for the second heart: from its age (typed) and its lowest minute so far as the resting value. */
    fun zones(age: Int?, low: Int?): Zones? = Zones.of(age, low)

    /** The label shown for the second heart: the typed one, else the device's name, else "Second heart". */
    fun label(typed: String?, name: String?): String = typed?.trim()?.takeIf { it.isNotEmpty() }?.take(24) ?: name?.takeIf { it.isNotBlank() }?.take(24) ?: "Second heart"
}

// ================================================================ I6 room lights

enum class BulbKind(val label: String, val port: Int) { WIZ("WiZ", 38899), YEELIGHT("Yeelight", 55443), GOVEE("Govee", 4003) }

data class Bulb(val kind: BulbKind, val ip: String, val name: String) {
    fun line(): String = "${kind.name}|$ip|${name.replace('|', ' ').replace(';', ' ').take(32)}"

    companion object {
        fun parse(l: String): Bulb? {
            val p = l.split('|')
            if (p.size < 2) return null
            val k = BulbKind.entries.firstOrNull { it.name == p[0] } ?: return null
            if (!Lights.ipOk(p[1])) return null
            return Bulb(k, p[1], p.getOrNull(2).orEmpty().ifBlank { k.label })
        }

        fun list(s: String?): List<Bulb> = s?.split(';')?.mapNotNull { parse(it) }.orEmpty()
        fun line(l: List<Bulb>): String = l.joinToString(";") { it.line() }
    }
}

enum class LightMode(val label: String) { ZONE("Zone colours"), NIGHT("Night dimming") }

/** What the bulbs should show: a colour ([rgb]) or a white ([kelvin]) at [bright] percent; [zone] = the zone whose colour it is. */
data class LightTarget(val rgb: Int?, val kelvin: Int?, val bright: Int, val zone: Int? = null) {
    fun words(): String = when {
        zone != null && rgb != null -> "zone $zone colour"
        rgb != null -> String.format(Locale.US, "colour #%06X", rgb and 0xFFFFFF)
        (kelvin ?: 0) <= 3000 -> "warm white"
        else -> "white"
    } + " at $bright %"
}

object Lights {
    const val MIN_GAP_MS = 2_000L
    const val ZONE_BRIGHT = 70
    const val NIGHT_KELVIN = 2200

    /** A private IPv4 address typed or found (the bulbs live on the home network only). */
    fun ipOk(ip: String): Boolean {
        val p = ip.trim().split('.')
        if (p.size != 4) return false
        val b = p.map { it.toIntOrNull() ?: return false }
        if (b.any { it !in 0..255 }) return false
        return TvAddr.private(b.map { it.toByte() }.toByteArray())
    }

    /** Zone 1-5 -> CLEAR's zone colour (light theme, the more saturated set) brought to full strength for a bulb; zone 0
     *  (below the zones) -> warm white. */
    fun zoneTarget(zone: Int): LightTarget {
        if (zone !in 1..5) return LightTarget(null, 2700, ZONE_BRIGHT)
        return LightTarget(full(LightAir.z[zone - 1].toArgb() and 0xFFFFFF), null, ZONE_BRIGHT, zone)
    }

    /** Scale a colour so its strongest channel is 255 (a bulb's brightness is set apart from its colour). */
    fun full(rgb: Int): Int {
        val r = (rgb shr 16) and 0xFF; val g = (rgb shr 8) and 0xFF; val b = rgb and 0xFF
        val m = maxOf(r, g, b)
        if (m == 0) return 0xFFFFFF
        fun s(v: Int) = (v * 255.0 / m).roundToInt().coerceIn(0, 255)
        return (s(r) shl 16) or (s(g) shl 8) or s(b)
    }

    /** Night: warm white whose brightness follows how far the heart is above resting: 1 % at resting, 60 % at 20 above. */
    fun nightTarget(bpm: Int, rest: Int): LightTarget =
        LightTarget(null, NIGHT_KELVIN, (1 + (bpm - rest).coerceAtLeast(0) * 3).coerceIn(1, 60))

    /** WiZ: one UDP datagram (dimming 10-100, its own floor). */
    fun wiz(t: LightTarget): String {
        val dim = t.bright.coerceIn(10, 100)
        val params = if (t.rgb != null) "\"r\":${(t.rgb shr 16) and 0xFF},\"g\":${(t.rgb shr 8) and 0xFF},\"b\":${t.rgb and 0xFF},\"dimming\":$dim"
            else "\"temp\":${(t.kelvin ?: 2700).coerceIn(2200, 6500)},\"dimming\":$dim"
        return "{\"id\":1,\"method\":\"setPilot\",\"params\":{$params}}"
    }

    /** Yeelight: one line over TCP (LAN control on); set_scene sets colour and brightness in one command. */
    fun yeelight(t: LightTarget, id: Int = 1): String {
        val b = t.bright.coerceIn(1, 100)
        val p = if (t.rgb != null) "[\"color\",${t.rgb and 0xFFFFFF},$b]" else "[\"ct\",${(t.kelvin ?: 2700).coerceIn(1700, 6500)},$b]"
        return "{\"id\":$id,\"method\":\"set_scene\",\"params\":$p}\r\n"
    }

    /** Govee LAN API: on, the colour (or white), the brightness: three UDP datagrams to port 4003. */
    fun govee(t: LightTarget): List<String> = listOf(
        "{\"msg\":{\"cmd\":\"turn\",\"data\":{\"value\":1}}}",
        if (t.rgb != null) "{\"msg\":{\"cmd\":\"colorwc\",\"data\":{\"color\":{\"r\":${(t.rgb shr 16) and 0xFF},\"g\":${(t.rgb shr 8) and 0xFF},\"b\":${t.rgb and 0xFF}},\"colorTemInKelvin\":0}}}"
        else "{\"msg\":{\"cmd\":\"colorwc\",\"data\":{\"color\":{\"r\":0,\"g\":0,\"b\":0},\"colorTemInKelvin\":${(t.kelvin ?: 2700).coerceIn(2000, 9000)}}}}",
        "{\"msg\":{\"cmd\":\"brightness\",\"data\":{\"value\":${t.bright.coerceIn(1, 100)}}}}",
    )

    // discovery: each asks on the Wi-Fi, the bulbs answer straight to the asking socket (no multicast lock needed)
    const val WIZ_PROBE = "{\"method\":\"getPilot\",\"params\":{}}"
    const val YEE_SEARCH = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1982\r\nMAN: \"ssdp:discover\"\r\nST: wifi_bulb\r\n"
    const val GOVEE_SCAN = "{\"msg\":{\"cmd\":\"scan\",\"data\":{\"account_topic\":\"reserve\"}}}"
    const val MULTICAST = "239.255.255.250"
    const val YEE_PORT = 1982
    const val GOVEE_SCAN_PORT = 4001
    const val GOVEE_REPLY_PORT = 4002

    /** A WiZ answer to the probe from [ip]. */
    fun parseWiz(text: String, ip: String): Bulb? {
        if (!ipOk(ip)) return null
        val o = try { Json.parse(text) as? J.Obj } catch (_: Exception) { null } ?: return null
        if (o.obj("result") == null) return null
        return Bulb(BulbKind.WIZ, ip, "WiZ bulb")
    }

    /** A Yeelight search answer: Location yeelight://ip:55443 and its name or model. */
    fun parseYee(text: String): Bulb? {
        val lines = text.split("\r\n", "\n")
        fun h(k: String) = lines.firstOrNull { it.lowercase(Locale.US).startsWith("$k:") }?.substringAfter(':')?.trim()
        val loc = h("location") ?: return null
        val ip = loc.removePrefix("yeelight://").substringBefore(':')
        if (!ipOk(ip)) return null
        val name = h("name")?.takeIf { it.isNotBlank() } ?: h("model")?.let { "Yeelight $it" } ?: "Yeelight bulb"
        return Bulb(BulbKind.YEELIGHT, ip, name)
    }

    /** A Govee scan answer: {"msg":{"cmd":"scan","data":{"ip":...,"sku":...}}}. */
    fun parseGovee(text: String): Bulb? {
        val o = try { Json.parse(text) as? J.Obj } catch (_: Exception) { null } ?: return null
        val d = o.obj("msg")?.takeIf { it.str("cmd") == "scan" }?.obj("data") ?: return null
        val ip = d.str("ip") ?: return null
        if (!ipOk(ip)) return null
        return Bulb(BulbKind.GOVEE, ip, d.str("sku")?.let { "Govee $it" } ?: "Govee light")
    }

    /** Add found bulbs to a list without doubles (same address = the same bulb, the newest name kept). */
    fun merge(old: List<Bulb>, found: List<Bulb>): List<Bulb> {
        val m = LinkedHashMap<String, Bulb>()
        old.forEach { m[it.ip] = it }
        found.forEach { m[it.ip] = it }
        return m.values.toList()
    }
}

/**
 * I6: when to send. Zone colours: only on a zone change (the new zone held 10 s); night: when the brightness moves 3
 * points or more; never more often than every [Lights.MIN_GAP_MS]. Null = send nothing now.
 */
class LightPlanner {
    private var sent: LightTarget? = null
    private var sentAt = Long.MIN_VALUE / 2
    private var cand: Int? = null
    private var candAt = 0L

    fun next(now: Long, mode: LightMode, bpm: Int?, z: Zones?, rest: Int?): LightTarget? {
        if (bpm == null) return null
        val want = when (mode) {
            LightMode.ZONE -> {
                val zn = z?.zoneOf(bpm) ?: return null
                val cur = sent
                if (cur != null && cur == Lights.zoneTarget(zn)) { cand = null; return null }
                if (zn != cand) { cand = zn; candAt = now }
                if (cur != null && now - candAt < 10_000) return null
                Lights.zoneTarget(zn)
            }
            LightMode.NIGHT -> {
                val r = rest ?: return null
                val t = Lights.nightTarget(bpm, r)
                val cur = sent
                if (cur != null && cur.kelvin == t.kelvin && kotlin.math.abs(cur.bright - t.bright) < 3) return null
                t
            }
        }
        if (now - sentAt < Lights.MIN_GAP_MS) return null
        sent = want
        sentAt = now
        return want
    }

    fun reset() { sent = null; cand = null; sentAt = Long.MIN_VALUE / 2 }
}

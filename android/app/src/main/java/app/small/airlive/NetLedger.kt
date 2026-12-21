package app.small.airlive

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/*
 * Air Live 4.14 fork B: Z4 the outbound request ledger, Z3 the zero-network build (this build's network line and the gate
 * every online call asks first), Z5 verify your download (this copy's signing certificate and the installed file's SHA-256).
 *
 * Every request to the Internet asks [NetGate.note] at its call site just before it connects: the gate writes one line to
 * filesDir/ledger/<day>.tsv (private, no backup) and says whether the request may go (false in the zero-network build, which
 * has no INTERNET permission at all). Keys, sign-in tokens, passwords and secret values never reach a line: a header that
 * carries one is named, not copied, and a query or body field whose name says "secret", "token", "key", "code", "password"
 * and the like is written "(not shown)". Traffic on your own Wi-Fi (the TV page, lights) and over Bluetooth is not
 * Internet traffic and is not logged; the ledger page names it.
 * Pure logic here (the line format, the redaction, grouping, search, the file store); the Android glue in NetLedgerAndroid.kt.
 */

/** One outbound request as the ledger keeps it. [went] false = the zero-network build stopped it before it connected. */
data class NetLine(
    val at: Long, val kind: String, val method: String, val scheme: String, val host: String,
    val path: String = "", val query: String = "", val sent: String = "", val went: Boolean = true,
) {
    /** "https://tile.openstreetmap.org/15/1/2.png" with its (redacted) query. */
    val address: String get() = (if (scheme.isEmpty()) "" else "$scheme://") + host + path + (if (query.isEmpty()) "" else "?$query")
}

/** One day and kind on the ledger page: the requests, how many the zero-network build held back, the first and last. */
data class LedgerGroup(val date: LocalDate, val kind: String, val count: Int, val held: Int, val first: Long, val last: Long)

/** A day and kind opened to its lines (newest first, at most [Ledger.SHOW]; [more] older ones of that day not shown). */
data class LedgerLines(val date: LocalDate, val kind: String, val lines: List<NetLine>, val more: Int, val busy: Boolean = false)

/** A search over every kept line: the newest [Ledger.FIND_MAX] matches and how many match in all. */
data class LedgerFind(val query: String, val lines: List<NetLine> = emptyList(), val total: Int = 0, val busy: Boolean = false)

/** Z5: this copy's signing certificate (SHA-256) and, on tap, the installed APK file's SHA-256. */
data class CopyCheck(
    val version: String = "",
    val cert: String? = null,
    val certWhy: String? = null,
    val apkSha: String? = null,
    val apkBytes: Long? = null,
    val apkBusy: Boolean = false,
    val apkWhy: String? = null,
)

/** What this part draws (OutUi.ledger). */
data class LedgerUi(
    val ready: Boolean = false,
    /** Newest day first, then the kinds by count. */
    val groups: List<LedgerGroup> = emptyList(),
    val open: LedgerLines? = null,
    val find: LedgerFind? = null,
    val check: CopyCheck = CopyCheck(),
) {
    val total: Int get() = groups.sumOf { it.count }
}

sealed interface LedgerCmd {
    /** Read one day and kind's lines (the lines screen). */
    data class Open(val date: LocalDate, val kind: String) : LedgerCmd
    /** Search every kept line (blank = no search). */
    data class Find(val query: String) : LedgerCmd
    /** Delete the whole ledger (the page's Delete, asked twice). */
    data object Forget : LedgerCmd
    /** Z5: read this copy's signing certificate. */
    data object CheckCopy : LedgerCmd
    /** Z5: work out the installed APK file's SHA-256 (a few seconds, off the main thread). */
    data object HashApk : LedgerCmd
    /** Delete all data removed filesDir/ledger: drop the live state too. */
    data object Cleared : LedgerCmd
}

/** The ledger's words and rules, pure. */
object Ledger {
    /** The most lines one day and kind shows (the rest: search). */
    const val SHOW = 300
    /** The most lines a search shows. */
    const val FIND_MAX = 200
    /** Days listed before "Show older days". */
    const val DAYS = 14
    const val HIDDEN = "(not shown)"
    /** What a call site writes for a key it sends in a header (the AI key). */
    const val KEY_HEADER = "key sent in a header, not shown"
    /** What a call site writes for a sign-in token it sends in a header (Google). */
    const val TOKEN_HEADER = "sign-in token sent in a header, not shown"
    const val ADDRESS_ONLY = "the address only"
    /** The local traffic that is never logged here (Z4: "on your Wi-Fi only"). */
    const val LOCAL = "On your Wi-Fi only, never logged here: the TV or laptop page this phone serves, the room lights and the search for " +
        "them. Over Bluetooth, also not here: your band, a chest strap you paired and the heart rate repeater."

    // the words of a field name that mark a secret value (a name is split at _ - . and lower-to-upper case changes)
    private val SECRET_WORDS = setOf(
        "secret", "token", "password", "passwd", "pass", "pwd", "key", "apikey", "code", "verifier", "assertion",
        "signature", "sig", "cookie", "session", "auth", "authorization", "credential", "credentials", "bearer",
    )

    /** True when a query, form or JSON field named [name] carries a value that must not be kept ("refresh_token", "pageToken"). */
    fun secret(name: String): Boolean {
        val words = name.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+"))
        return words.any { it in SECRET_WORDS }
    }

    private fun dec(s: String): String = try { java.net.URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }

    /** "a=1&refresh_token=abc" -> "a=1&refresh_token=(not shown)". */
    fun query(q: String): String = if (q.isEmpty()) "" else q.split('&').joinToString("&") { p ->
        val eq = p.indexOf('=')
        if (eq > 0 && secret(dec(p.substring(0, eq)))) p.substring(0, eq + 1) + HIDDEN else p
    }

    /** JSON text with the value of every secret-named field replaced; not JSON = its length only. */
    fun json(text: String): String = try { Json.write(hide(Json.parse(text))) } catch (_: Exception) { "${text.length} characters that are not JSON" }

    private fun hide(v: J): J = when (v) {
        is J.Obj -> J.Obj(LinkedHashMap<String, J>().apply { for ((k, x) in v.m) put(k, if (secret(k)) J.Str(HIDDEN) else hide(x)) })
        is J.Arr -> J.Arr(v.l.map { hide(it) }.toMutableList())
        else -> v
    }

    /** A request body in the ledger's words: a form or JSON with secrets hidden, anything else by its size and type. */
    fun body(type: String?, bytes: ByteArray?): String {
        if (bytes == null || bytes.isEmpty()) return ""
        val t = type.orEmpty().lowercase(Locale.ROOT)
        val text = String(bytes, Charsets.UTF_8)
        return when {
            "x-www-form-urlencoded" in t -> "form: " + query(text)
            "json" in t -> "JSON: " + json(text)
            else -> "${Fmt.count(bytes.size)} bytes of ${type ?: "data"}"
        }
    }

    /** A ledger line for a request to [url] (its user info dropped, its query redacted). */
    fun of(at: Long, kind: String, url: String, method: String, sent: String, went: Boolean): NetLine {
        val u = url.trim().substringBefore('#')
        val i = u.indexOf("://")
        val scheme = if (i > 0) u.substring(0, i).lowercase(Locale.ROOT) else ""
        val rest = if (i > 0) u.substring(i + 3) else u
        val end = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
        val host = rest.substring(0, end).substringAfterLast('@')
        val tail = rest.substring(end)
        val path = tail.substringBefore('?')
        val q = if ('?' in tail) tail.substringAfter('?') else ""
        return NetLine(at, kind.trim(), method.trim().uppercase(Locale.ROOT), scheme, host, path, query(q), sent.trim(), went)
    }

    private fun esc(s: String): String = buildString {
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(c)
        }
    }

    private fun unesc(s: String): String {
        if ('\\' !in s) return s
        val b = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) { 't' -> b.append('\t'); 'n' -> b.append('\n'); 'r' -> b.append('\r'); else -> b.append(n) }
                i += 2
            } else { b.append(c); i++ }
        }
        return b.toString()
    }

    /** One file line: time (ms), went (1/0), kind, method, scheme, host, path, query, sent; tab-separated, escaped. */
    fun line(n: NetLine): String =
        listOf(n.at.toString(), if (n.went) "1" else "0", n.kind, n.method, n.scheme, n.host, n.path, n.query, n.sent).joinToString("\t") { esc(it) }

    /** A file line back; anything that does not read (a torn last line) = null. */
    fun parse(l: String): NetLine? {
        val p = l.split('\t')
        if (p.size < 9) return null
        val at = p[0].toLongOrNull() ?: return null
        return NetLine(at, unesc(p[2]), unesc(p[3]), unesc(p[4]), unesc(p[5]), unesc(p[6]), unesc(p[7]), unesc(p[8]), p[1] != "0")
    }

    fun dayOf(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

    /** Counts [l] into its day and kind. */
    fun add(m: MutableMap<Pair<LocalDate, String>, LedgerGroup>, l: NetLine, zone: ZoneId) {
        val k = dayOf(l.at, zone) to l.kind
        val held = if (l.went) 0 else 1
        val g = m[k]
        m[k] = if (g == null) LedgerGroup(k.first, l.kind, 1, held, l.at, l.at)
        else g.copy(count = g.count + 1, held = g.held + held, first = minOf(g.first, l.at), last = maxOf(g.last, l.at))
    }

    /** Newest day first, then the kinds with the most requests. */
    fun sorted(gs: Collection<LedgerGroup>): List<LedgerGroup> =
        gs.sortedWith(compareByDescending<LedgerGroup> { it.date }.thenByDescending { it.count }.thenBy { it.kind })

    fun groups(lines: Iterable<NetLine>, zone: ZoneId): List<LedgerGroup> {
        val m = LinkedHashMap<Pair<LocalDate, String>, LedgerGroup>()
        for (l in lines) add(m, l, zone)
        return sorted(m.values)
    }

    /** The groups by day, newest day first. */
    fun days(gs: List<LedgerGroup>): List<Pair<LocalDate, List<LedgerGroup>>> = gs.groupBy { it.date }.toList().sortedByDescending { it.first }

    /** Plain case-insensitive "contains" on the kind, method, address and what was sent; blank = every line. */
    fun matches(l: NetLine, q: String): Boolean {
        val t = q.trim()
        if (t.isEmpty()) return true
        return listOf(l.kind, l.method, l.host, l.path, l.query, l.sent).any { it.contains(t, ignoreCase = true) }
    }

    /** "1 request", "1,204 requests". */
    fun count(n: Int): String = if (n == 1) "1 request" else "${Fmt.count(n)} requests"

    /** Z3: this build's line in Settings > Privacy and licences. */
    fun buildWords(net: Boolean): String =
        if (net) "This build: can go online when you switch a feature on" else "This build has no Internet permission: Android's App info shows it"

    /** The ledger row's words in Settings. */
    fun rowWords(u: LedgerUi, today: LocalDate): String {
        if (u.total == 0) return "Empty: nothing has gone online yet"
        val t = u.groups.filter { it.date == today }.sumOf { it.count }
        val held = u.groups.sumOf { it.held }
        return listOfNotNull("${count(u.total)} kept", "${Fmt.count(t)} today", if (held > 0) "${Fmt.count(held)} held back" else null).joinToString(" · ")
    }

    /** Lower-case hex, as apksigner and sha256sum print it. */
    fun hex(b: ByteArray): String = b.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }

    /** Hex in groups of 8 for reading ("3f2a1b0c 9d8e7f60 ..."). */
    fun spaced(hex: String): String = hex.chunked(8).joinToString(" ")

    /** The SHA-256 of a stream and how many bytes it read. */
    fun sha256(input: InputStream): Pair<String, Long> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var n = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            md.update(buf, 0, r)
            n += r
        }
        return hex(md.digest()) to n
    }
}

/**
 * The ledger's files: filesDir/ledger/<day>.tsv, one line per request, appended (a torn last line is skipped on reading).
 * Kept until you delete the ledger or every data; no age limit. Pure java.io so it is tested off the phone.
 */
class LedgerStore(private val dir: File, private val zone: ZoneId = ZoneId.systemDefault()) {
    private fun file(d: LocalDate) = File(dir, "$d.tsv")

    @Synchronized
    fun append(l: NetLine) {
        dir.mkdirs()
        SafeIo.append(file(Ledger.dayOf(l.at, zone)), (Ledger.line(l) + "\n").toByteArray(Charsets.UTF_8))
    }

    /** The days with a file, newest first. */
    fun dates(): List<LocalDate> = dir.listFiles()?.mapNotNull { f ->
        if (!f.name.endsWith(".tsv")) null else try { LocalDate.parse(f.name.removeSuffix(".tsv")) } catch (_: Exception) { null }
    }.orEmpty().sortedDescending()

    /** One day's lines in the order written. */
    @Synchronized
    fun read(d: LocalDate): List<NetLine> =
        try { file(d).takeIf { it.exists() }?.zLines()?.mapNotNull(Ledger::parse) } catch (_: Exception) { null }.orEmpty()

    fun groups(): List<LedgerGroup> {
        val m = LinkedHashMap<Pair<LocalDate, String>, LedgerGroup>()
        for (d in dates()) for (l in read(d)) Ledger.add(m, l, zone)
        return Ledger.sorted(m.values)
    }

    /** One day and kind, newest first. */
    fun lines(d: LocalDate, kind: String): LedgerLines {
        val all = read(d).filter { it.kind == kind }.sortedByDescending { it.at }
        return LedgerLines(d, kind, all.take(Ledger.SHOW), (all.size - Ledger.SHOW).coerceAtLeast(0))
    }

    /** Every line that matches [q], newest first. */
    fun find(q: String): LedgerFind {
        var total = 0
        val out = ArrayList<NetLine>()
        for (d in dates()) for (l in read(d).sortedByDescending { it.at }) {
            if (!Ledger.matches(l, q)) continue
            total++
            if (out.size < Ledger.FIND_MAX) out += l
        }
        return LedgerFind(q.trim(), out, total)
    }

    @Synchronized
    fun forget() {
        dir.listFiles()?.forEach { if (it.name.endsWith(".tsv")) it.delete() }
    }
}

object LedgerText {
    /** One privacy paragraph. */
    const val PRIVACY = "Request ledger and checking your copy (4.14): before Air Live makes any request to the Internet (a map tile, a " +
        "weather or forecast call, a place name, the offline map download, the Google account, AI insights or the push to your own " +
        "server) it writes one line to a list in the app's private storage (filesDir/ledger): the time, what it was for, the method, " +
        "the address with its query, and what was sent. Keys, sign-in tokens, passwords and other secret values are never written " +
        "there: the line says one was sent, not what it is. The list stays on this phone until you delete it on its page or with " +
        "Delete all history, and it is never sent anywhere. The zero-network build of Air Live has no Internet permission at all. Check " +
        "this copy reads the app's own signing certificate and, when you tap, the installed file, on this phone only."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Every request Air Live made to the Internet" to "the outbound request ledger: each request, when, where and with what",
        "Two fingerprints of the copy of Air Live on this phone" to "checking this copy against its release page",
    )
    val NUMS: List<Num> = emptyList()
}

/** The part: the ledger's file store, its counts for the screens (pushed at most once a second) and the Z5 checks. */
object LedgerPart : OutPart {
    private var store: LedgerStore? = null
    private var app: Context? = null
    private val io: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ledger").apply { isDaemon = true } }
    }
    private val counts = LinkedHashMap<Pair<LocalDate, String>, LedgerGroup>()
    @Volatile private var queued = false
    private val zone: ZoneId get() = ZoneId.systemDefault()

    override fun init(app: Context) {
        this.app = app
        val st = LedgerStore(File(app.filesDir, "ledger"))
        store = st
        Out.set { it.copy(ledger = it.ledger.copy(ready = true, check = it.ledger.check.copy(version = LedgerDroid.version()))) }
        io.execute {
            val gs = try { st.groups() } catch (_: Exception) { emptyList() }
            synchronized(counts) { counts.clear(); for (g in gs) counts[g.date to g.kind] = g }
            show()
            // from here on every request is written and counted (the few before wait in the gate)
            NetGate.attach(::record)
        }
    }

    /** One request (any thread): appended at once, counted, the screens told within a second. */
    private fun record(l: NetLine) {
        val st = store ?: return
        try { st.append(l) } catch (_: Exception) {}
        synchronized(counts) { Ledger.add(counts, l, zone) }
        if (queued) return
        queued = true
        io.schedule({ queued = false; show() }, 1, TimeUnit.SECONDS)
    }

    private fun show() {
        val gs = synchronized(counts) { Ledger.sorted(counts.values.toList()) }
        Out.set { it.copy(ledger = it.ledger.copy(groups = gs)) }
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Ledger) return
        val st = store
        when (val x = c.c) {
            is LedgerCmd.Open -> {
                Out.set { it.copy(ledger = it.ledger.copy(open = LedgerLines(x.date, x.kind, emptyList(), 0, busy = true))) }
                if (st != null) io.execute {
                    val r = try { st.lines(x.date, x.kind) } catch (_: Exception) { LedgerLines(x.date, x.kind, emptyList(), 0) }
                    Out.set { u -> if (u.ledger.open?.let { it.date == x.date && it.kind == x.kind } == true) u.copy(ledger = u.ledger.copy(open = r)) else u }
                }
            }
            is LedgerCmd.Find -> {
                val q = x.query.trim()
                if (q.isEmpty() || st == null) { Out.set { it.copy(ledger = it.ledger.copy(find = null)) }; return }
                Out.set { it.copy(ledger = it.ledger.copy(find = LedgerFind(q, busy = true))) }
                io.execute {
                    val r = try { st.find(q) } catch (_: Exception) { LedgerFind(q) }
                    Out.set { u -> if (u.ledger.find?.query == q) u.copy(ledger = u.ledger.copy(find = r)) else u }
                }
            }
            LedgerCmd.Forget -> io.execute {
                try { st?.forget() } catch (_: Exception) {}
                synchronized(counts) { counts.clear() }
                Out.set { it.copy(ledger = it.ledger.copy(groups = emptyList(), open = null, find = null)) }
            }
            LedgerCmd.CheckCopy -> app?.let { a ->
                io.execute {
                    val (cert, why) = LedgerDroid.cert(a)
                    Out.set { it.copy(ledger = it.ledger.copy(check = it.ledger.check.copy(cert = cert, certWhy = why))) }
                }
            }
            LedgerCmd.HashApk -> app?.let { a ->
                if (Out.state.ledger.check.apkBusy) return
                Out.set { it.copy(ledger = it.ledger.copy(check = it.ledger.check.copy(apkBusy = true, apkWhy = null))) }
                io.execute {
                    val r = LedgerDroid.apk(a)
                    Out.set { it.copy(ledger = it.ledger.copy(check = it.ledger.check.copy(apkBusy = false, apkSha = r.first, apkBytes = r.second, apkWhy = r.third))) }
                }
            }
            LedgerCmd.Cleared -> {
                synchronized(counts) { counts.clear() }
                Out.set { it.copy(ledger = LedgerUi(ready = true, check = it.ledger.check)) }
            }
        }
    }
}

/**
 * Z3 + Z4 (hub API, fixed names): every outbound request asks here first, at its call site, just before it connects.
 * [kind] says what it is for in the ledger's words ("Map tile", "Weather", "AI question" ...), [sent] is exactly what
 * leaves the phone beyond the URL itself (the body, or a summary of it that names every field). Returns false in the
 * zero-network build: the caller then skips the request and its screen says why.
 */
object NetGate {
    /** Z3: false in the zero-network build (build type "offline": no INTERNET permission at all). */
    val on: Boolean get() = testOn ?: BuildConfig.NET

    /** Renders and tests of the off branch only (null = this build's own answer). */
    @Volatile internal var testOn: Boolean? = null

    /** The one line an online-only screen shows in the zero-network build instead of its controls. */
    const val OFF_WORDS = "Not in the zero-network build: it has no Internet access."

    @Volatile private var sink: ((NetLine) -> Unit)? = null
    // requests noted before the ledger's files were read (a handful at start-up); kept and written once it is
    private val early = ArrayList<NetLine>()

    /** Z4: one line in the outbound ledger; true = the request may go. */
    fun note(kind: String, url: String, method: String = "GET", sent: String = ""): Boolean =
        gate(on, kind, url, method, sent, System.currentTimeMillis())

    /** [note] with this build's answer as a parameter (the tests run both branches on the debug build). */
    internal fun gate(net: Boolean, kind: String, url: String, method: String, sent: String, now: Long): Boolean {
        val l = try { Ledger.of(now, kind, url, method, sent, net) } catch (_: Exception) { null }
        if (l != null) {
            val k = sink
            if (k != null) try { k(l) } catch (_: Exception) {}
            else synchronized(early) { if (early.size < 500) early += l }
        }
        return net
    }

    /** The ledger is ready ([LedgerPart]); null detaches it (tests). Lines noted before are written now. */
    internal fun attach(k: ((NetLine) -> Unit)?) {
        sink = k
        if (k == null) return
        val e = synchronized(early) { early.toList().also { early.clear() } }
        for (l in e) try { k(l) } catch (_: Exception) {}
    }
}

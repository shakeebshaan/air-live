package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executor

/*
 * Air Live 5.1 C: the Wi-Fi scans for rooms at home. A teach is 60 s in the foreground: Android lets an app on screen scan
 * 4 times in 2 minutes (WifiManager.startScan), and every scan the phone or another app makes reaches us too (the
 * SCAN_RESULTS_AVAILABLE broadcast and the passive getScanResults); only results newer than the teach's start count. In the
 * background (each still fix, A2) all apps together get one scan in 30 minutes, so the guess also reads the passive results.
 * Scans need precise location and location switched on (Android 10+); NEARBY_WIFI_DEVICES is not needed for scans (the docs:
 * startScan and getScanResults still require ACCESS_FINE_LOCATION on Android 13+), only for Wi-Fi RTT ranging.
 * Every BSSID is hashed with an install salt (prefs "rooms") before it is stored; none is ever shown.
 */

private object RoomFiles {
    fun dir(ctx: Context) = File(ctx.filesDir, "rooms").apply { mkdirs() }
    fun scans(ctx: Context) = File(dir(ctx), "scans.csv")
    fun day(ctx: Context, d: LocalDate) = File(dir(ctx), "${dayKey(d)}.csv")
    fun prefs(ctx: Context) = ctx.getSharedPreferences("rooms", Context.MODE_PRIVATE)

    /** The install salt (made once, kept in prefs; never leaves the phone). */
    fun salt(ctx: Context): String {
        val p = prefs(ctx)
        p.getString("salt", null)?.let { return it }
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val s = b.joinToString("") { "%02x".format(it) }
        p.edit().putString("salt", s).apply()
        return s
    }

    fun loadScans(ctx: Context): List<RoomScan> = try { scans(ctx).takeIf { it.exists() }?.zLines()?.mapNotNull(RoomScan::parse).orEmpty() } catch (_: Exception) { emptyList() }
    fun saveScans(ctx: Context, s: List<RoomScan>) = try { scans(ctx).zWrite(s.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}

    fun guesses(ctx: Context, d: LocalDate): List<Pair<Long, String>> = try {
        day(ctx, d).takeIf { it.exists() }?.zLines()?.mapNotNull { l -> val i = l.indexOf(','); if (i <= 0) null else l.substring(0, i).toLongOrNull()?.let { it to l.substring(i + 1).trim() } }.orEmpty()
    } catch (_: Exception) { emptyList() }

    fun log(ctx: Context, t: Long, room: String?) {
        val d = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).toLocalDate()
        try { day(ctx, d).zAppend("$t,${room?.let { RoomMath.clean(it) } ?: ""}\n") } catch (_: Exception) {}
    }

    fun smooth(ctx: Context): RoomMath.Smooth {
        val p = prefs(ctx)
        // a waiting guess older than 40 minutes no longer counts as "in a row"
        val fresh = System.currentTimeMillis() - p.getLong("pendingAt", 0) < 40 * 60_000L
        return RoomMath.Smooth(p.getString("shown", null), p.getString("pending", null).takeIf { fresh }, p.getBoolean("pendingSet", false) && fresh)
    }

    fun saveSmooth(ctx: Context, s: RoomMath.Smooth) {
        val p = prefs(ctx).edit().putString("shown", s.shown).putString("pending", s.pending).putBoolean("pendingSet", s.pendingSet)
        if (s.pendingSet) p.putLong("pendingAt", System.currentTimeMillis())
        p.apply()
    }
}

/** The Wi-Fi side: permissions, scans, hashing, the home check and RTT. */
internal object RoomWifi {
    fun wifi(ctx: Context) = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    fun fine(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun locationOn(ctx: Context): Boolean = locationOnOrNull(ctx) ?: false

    /**
     * Location switched on, or null when this context cannot say: a render without a location service (the test renderer
     * throws an Error there, not an Exception). Screens treat null as "not known" and leave the refusal to Start.
     */
    fun locationOnOrNull(ctx: Context): Boolean? = try {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        when {
            lm == null -> null
            Build.VERSION.SDK_INT >= 28 -> lm.isLocationEnabled
            else -> lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) || lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        }
    } catch (_: Throwable) { null }

    /** Scan results Android hands out now (needs precise location, location on). */
    fun canScan(ctx: Context) = fine(ctx) && locationOn(ctx)

    @Suppress("DEPRECATION") // startScan is deprecated but is the only way to ask for a scan; Android throttles it
    fun startScan(ctx: Context): Boolean = try { canScan(ctx) && wifi(ctx).startScan() } catch (_: Exception) { false }

    @SuppressLint("MissingPermission") // checked in canScan
    fun results(ctx: Context): List<ScanResult> = try { if (canScan(ctx)) wifi(ctx).scanResults.orEmpty() else emptyList() } catch (_: Exception) { emptyList() }

    /** ScanResult.timestamp is microseconds since boot: its age now, in ms. */
    fun ageMs(r: ScanResult): Long = SystemClock.elapsedRealtime() - r.timestamp / 1000

    /** A scan from results not older than [maxAgeMs] (hashed ids), or null when none. */
    fun scan(ctx: Context, rs: List<ScanResult>, maxAgeMs: Long, room: String = "", teach: Int = 0, rtt: Map<String, Int> = emptyMap()): RoomScan? {
        val salt = RoomFiles.salt(ctx)
        val fresh = rs.filter { ageMs(it) in -5_000..maxAgeMs && !it.BSSID.isNullOrBlank() }
        if (fresh.isEmpty()) return null
        val ap = HashMap<String, Int>()
        for (r in fresh) { val h = RoomMath.hash(salt, r.BSSID); ap[h] = maxOf(ap[h] ?: Int.MIN_VALUE, r.level) }
        return RoomScan(System.currentTimeMillis(), room, teach, ap, rtt)
    }

    /**
     * At home: within [PlaceMath.R] of the home place, or connected to the home Wi-Fi (E11's wifi.csv maps the connected
     * network's hash to the place it was seen at).
     */
    fun atHome(ctx: Context, here: Pair<Double, Double>?, home: Pair<Double, Double>?): Boolean {
        if (here != null && home != null && TrackMath.dist(here.first, here.second, home.first, home.second) <= PlaceMath.R) return true
        val homeId = Trails.places(ctx).firstOrNull { it.kind == PlaceKind.HOME }?.id ?: return false
        val id = try { @Suppress("DEPRECATION") wifi(ctx).connectionInfo?.bssid } catch (_: Exception) { null }
        if (id == null || id == "02:00:00:00:00:00") return false
        // 5.2 B4: the map goes through SafeIo (WifiLog), like its other readers
        return WifiLog.map(ctx)[WifiMath.hash(id)] == homeId
    }

    // ------------------------------------------------------------ Wi-Fi RTT (only where the phone and an access point offer it)

    fun rttPhone(ctx: Context): Boolean = Build.VERSION.SDK_INT >= 28 && ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT)

    /** Android 13+ ranging needs NEARBY_WIFI_DEVICES (declared in the manifest by the hub; asked on the Teach button). */
    fun rttDeclared(ctx: Context): Boolean = Build.VERSION.SDK_INT < 33 || try {
        ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions?.contains(NEARBY) == true
    } catch (_: Exception) { false }

    fun rttAllowed(ctx: Context): Boolean = if (Build.VERSION.SDK_INT >= 33) ctx.checkSelfPermission(NEARBY) == PackageManager.PERMISSION_GRANTED else fine(ctx)

    const val NEARBY = "android.permission.NEARBY_WIFI_DEVICES"

    fun rttState(ctx: Context, rs: List<ScanResult>): RoomRtt = when {
        !rttPhone(ctx) -> RoomRtt.NONE
        rs.none { it.is80211mcResponder } -> RoomRtt.NO_AP
        !rttDeclared(ctx) || !rttAllowed(ctx) -> RoomRtt.NO_PERM
        else -> RoomRtt.USED
    }

    /** Ranges to the access points that answer RTT (foreground only); [done] gets hashed id -> decimetres. */
    @SuppressLint("MissingPermission") // checked in rttState
    fun range(ctx: Context, rs: List<ScanResult>, done: (Map<String, Int>) -> Unit) {
        if (Build.VERSION.SDK_INT < 28 || rttState(ctx, rs) != RoomRtt.USED) return
        try {
            val mgr = ctx.getSystemService(Context.WIFI_RTT_RANGING_SERVICE) as? android.net.wifi.rtt.WifiRttManager ?: return
            if (!mgr.isAvailable) return
            val aps = rs.filter { it.is80211mcResponder }.sortedByDescending { it.level }.take(android.net.wifi.rtt.RangingRequest.getMaxPeers())
            val req = android.net.wifi.rtt.RangingRequest.Builder().addAccessPoints(aps).build()
            val salt = RoomFiles.salt(ctx)
            val main = Executor { r -> android.os.Handler(android.os.Looper.getMainLooper()).post(r) }
            mgr.startRanging(req, main, object : android.net.wifi.rtt.RangingResultCallback() {
                override fun onRangingFailure(code: Int) {}
                override fun onRangingResults(results: List<android.net.wifi.rtt.RangingResult>) {
                    val out = HashMap<String, Int>()
                    for (r in results) if (r.status == android.net.wifi.rtt.RangingResult.STATUS_SUCCESS) {
                        val mac = r.macAddress?.toString() ?: continue
                        out[RoomMath.hash(salt, mac)] = (r.distanceMm / 100).coerceAtLeast(0)
                    }
                    if (out.isNotEmpty()) done(out)
                }
            })
        } catch (_: Exception) {}
    }
}

/** Runs ROOMS inside the trail controller: [get] / [set] read and write TrailUi.rooms. */
class RoomCtl(
    private val app: Context, private val get: () -> RoomsUi, private val set: (RoomsUi) -> Unit, private val ask: (Array<String>) -> Unit,
    /** The phone's place now (the app's live fix), and the home place (named or guessed), for "at home". */
    private val where: () -> Pair<Double, Double>?, private val home: () -> Pair<Double, Double>?,
) {
    private var scans: List<RoomScan> = emptyList()
    private var model: RoomModel? = null
    private var teachEnd = 0L
    private var teachStart = 0L
    private var teachStartElapsed = 0L
    private var teachName: String? = null
    private val collected = ArrayList<RoomScan>()
    private val seen = HashSet<Long>()
    private var lastScanAsk = 0L
    private var lastGuess = 0L
    private var rtt: Map<String, Int> = emptyMap()
    private var rttAt = 0L
    private var receiver: BroadcastReceiver? = null
    private var from: LocalDate? = null
    private var to: LocalDate? = null

    private fun on() = RoomFiles.prefs(app).getBoolean("on", true)

    private fun ui(base: RoomsUi = get()): RoomsUi {
        val m = model
        return base.copy(
            on = on(), rooms = RoomMath.sums(scans, m),
            overall = m?.takeIf { it.groups.size >= 2 && it.loo.of > 0 }?.let { it.loo.right to it.loo.of },
            merged = m?.groups?.filter { it.size > 1 }.orEmpty(), names = scans.sortedBy { it.t }.map { it.room }.distinct(),
            noScans = !RoomWifi.canScan(app),
        )
    }

    private fun rebuild() { model = RoomMath.model(scans) }

    fun load(): RoomsUi {
        scans = RoomFiles.loadScans(app)
        rebuild()
        return ui(RoomsUi())
    }

    fun cmd(c: RoomCmd) {
        when (c) {
            is RoomCmd.Teach -> teach(RoomMath.clean(c.name))
            RoomCmd.StopTeach -> endTeach(keep = false)
            is RoomCmd.Delete -> {
                val g = model?.groups?.firstOrNull { it.joinToString(" / ") == c.name } ?: listOf(c.name)
                scans = scans.filter { it.room !in g }
                RoomFiles.saveScans(app, scans); rebuild(); set(ui())
            }
            RoomCmd.DeleteAll -> {
                scans = emptyList(); RoomFiles.saveScans(app, scans)
                RoomFiles.dir(app).listFiles()?.forEach { it.delete() }
                RoomFiles.prefs(app).edit().remove("shown").remove("pending").remove("pendingSet").apply()
                rebuild(); set(ui().copy(segs = emptyMap(), now = null))
            }
            is RoomCmd.On -> { RoomFiles.prefs(app).edit().putBoolean("on", c.on).apply(); set(ui().copy(now = if (c.on) get().now else null)) }
        }
    }

    private fun teach(name: String) {
        if (name.isEmpty() || teachName != null) return
        if (!RoomWifi.fine(app)) { ask(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)); set(ui()); return }
        // RTT ranging on Android 13+ needs Nearby devices: asked here, on the Teach button, only when this phone has RTT
        if (Build.VERSION.SDK_INT >= 33 && RoomWifi.rttPhone(app) && RoomWifi.rttDeclared(app) && !RoomWifi.rttAllowed(app)) ask(arrayOf(RoomWifi.NEARBY))
        val now = System.currentTimeMillis()
        teachName = name; teachStart = now; teachEnd = now + 60_000L; teachStartElapsed = SystemClock.elapsedRealtime()
        collected.clear(); seen.clear(); rtt = emptyMap()
        listen(true)
        lastScanAsk = 0L
        askScan(now)
        set(ui().copy(teaching = name, teachLeft = 60, teachScans = 0, teachFailed = false))
    }

    private fun listen(on: Boolean) {
        receiver?.let { try { app.unregisterReceiver(it) } catch (_: Exception) {} }
        receiver = null
        if (!on) return
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { collect() } }
        try { ContextCompat.registerReceiver(app, r, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED); receiver = r } catch (_: Exception) {}
    }

    /** Asks for a scan at most every 15 s (4 in a minute keeps within Android's 4 per 2 minutes). */
    private fun askScan(now: Long) {
        if (now - lastScanAsk < 15_000L) return
        lastScanAsk = now
        Pwr.count(app, PwrPart.WIFI_ROOMS)
        RoomWifi.startScan(app)
    }

    /** A teach: takes the results newer than its start that it has not taken yet (a scan = one set of result timestamps). */
    private fun collect() {
        val name = teachName ?: return
        val rs = RoomWifi.results(app).filter { it.timestamp / 1000 >= teachStartElapsed }
        if (rs.isEmpty()) return
        val key = rs.maxOf { it.timestamp }
        if (!seen.add(key)) return
        RoomWifi.range(app, rs) { m -> rtt = m; rttAt = System.currentTimeMillis() }
        val keepRtt = if (System.currentTimeMillis() - rttAt < 10_000L) rtt else emptyMap()
        val teachNo = (scans.filter { it.room == name }.maxOfOrNull { it.teach } ?: 0) + 1
        RoomWifi.scan(app, rs, 120_000L, name, teachNo, keepRtt)?.let { collected += it }
        set(get().copy(teachScans = collected.size, rtt = RoomWifi.rttState(app, rs)))
    }

    private fun endTeach(keep: Boolean) {
        if (teachName == null) return
        listen(false)
        teachName = null
        val failed = keep && collected.isEmpty()
        if (keep && collected.isNotEmpty()) {
            scans = scans + collected
            RoomFiles.saveScans(app, scans)
            rebuild()
        }
        collected.clear()
        set(ui().copy(teaching = null, teachLeft = 0, teachScans = 0, teachFailed = failed))
    }

    /** Every second: the teach's countdown; while TRAILS is open at home, a guess every 30 s within Android's throttle. */
    fun second(nowMs: Long, trailsOpen: Boolean) {
        if (teachName != null) {
            collect()
            if (nowMs >= teachEnd) { endTeach(keep = true); return }
            askScan(nowMs)
            val left = ((teachEnd - nowMs + 999) / 1000).toInt()
            if (left != get().teachLeft) set(get().copy(teachLeft = left))
            return
        }
        if (!trailsOpen || nowMs - lastGuess < 30_000L) return
        lastGuess = nowMs
        val home = RoomWifi.atHome(app, where(), home())
        if (!home || !on() || model?.good != true) {
            if (get().atHome != home || get().now != null) set(get().copy(atHome = home, now = null))
            return
        }
        askScan(nowMs)
        val rs = RoomWifi.results(app)
        RoomWifi.range(app, rs) { m -> rtt = m; rttAt = System.currentTimeMillis() }
        val scan = RoomWifi.scan(app, rs, 60_000L, rtt = if (nowMs - rttAt < 30_000L) rtt else emptyMap()) ?: return
        val shown = Rooms.step(app, scan, scans, model)
        val r = get().copy(atHome = true, now = shown, rtt = RoomWifi.rttState(app, rs))
        set(r)
        val f = from; val t = to
        if (f != null && t != null) period(f, t)
    }

    /** The days TRAILS shows: load their room segments into [RoomsUi.segs]. */
    fun period(from: LocalDate, to: LocalDate) {
        this.from = from; this.to = to
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val out = LinkedHashMap<LocalDate, List<RoomSeg>>()
        var d = from
        var n = 0
        while (!d.isAfter(to) && n < 400) {
            val g = RoomFiles.guesses(app, d)
            if (g.isNotEmpty()) out[d] = RoomMath.segments(g, minOf(now, d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()))
            d = d.plusDays(1); n++
        }
        set(get().copy(segs = out))
    }
}

/** The guess step shared by the screen and the background: kNN, the threshold, two in a row, the day's log. */
internal object Rooms {
    fun step(ctx: Context, scan: RoomScan, scans: List<RoomScan>, m: RoomModel?): String? {
        val g = RoomMath.confident(scan, scans, m)
        val s = RoomMath.smooth(RoomFiles.smooth(ctx), g)
        RoomFiles.saveSmooth(ctx, s)
        RoomFiles.log(ctx, scan.t, s.shown)
        return s.shown
    }
}

/** Background: called on each still fix (A2), at home only. */
object RoomsBg {
    fun onStill(ctx: Context, lat: Double?, lon: Double?, acc: Float?) {
        try {
            if (!RoomFiles.prefs(ctx).getBoolean("on", true) || !RoomWifi.canScan(ctx)) return
            val home = Trails.places(ctx).firstOrNull { it.kind == PlaceKind.HOME }?.let { it.lat to it.lon }
            val here = if (lat != null && lon != null && (acc ?: 0f) <= 150f) lat to lon else null
            if (!RoomWifi.atHome(ctx, here, home)) return
            val scans = RoomFiles.loadScans(ctx)
            val m = RoomMath.model(scans) ?: return
            if (!m.good) return
            // the passive results (any scan in the last 2 minutes), then one scan for the next fix (all background apps
            // together get one scan in 30 minutes; a refused one costs nothing). 5.1.2 part 2: only when the phone moved
            // since the last ask (its step counter), never under 15 % off the charger (RoomsScanPlan)
            val scan = RoomWifi.scan(ctx, RoomWifi.results(ctx), 120_000L)
            val p = RoomFiles.prefs(ctx)
            val cur = PhoneCounter.all(ctx).lastOrNull()
            val (pct, charging) = AutoRec.battery(ctx)
            if (RoomsScanPlan.ask(CounterSample.parse(p.getString("askAt", null) ?: ""), cur, pct, charging)) {
                Pwr.count(ctx, PwrPart.WIFI_ROOMS_BG)
                RoomWifi.startScan(ctx)
                cur?.let { p.edit().putString("askAt", it.line()).apply() }
            }
            if (scan != null) Rooms.step(ctx, scan, scans, m)
        } catch (_: Exception) {}
    }
}

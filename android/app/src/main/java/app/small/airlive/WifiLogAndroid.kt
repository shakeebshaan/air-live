package app.small.airlive

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/*
 * 5.2 B4 (E11), the Android side of the Wi-Fi place log (WifiLog.kt): a network callback by PendingIntent (Android keeps it
 * while Air Live is closed and sends it each time the phone joins a Wi-Fi) and a look every 15 minutes (the leaves, and a stay
 * that goes on), which since row 9b (battery) rides Air Live's 15-minute check (RecCheckJob) instead of a job of its own. Both only read the connected access point (ACCESS_FINE_LOCATION + ACCESS_BACKGROUND_LOCATION, both
 * declared for the trail; no new permission) and write one short line. While TRAILS is open, the trail's own minute look
 * writes too. Its switch: yours once flipped, else the trail's; Pause on the trail pauses it.
 */
object WifiLog {
    private const val REQ = 3209
    private const val ACTION = "app.small.airlive.WIFI"
    const val JOB_ID = 3210
    private const val KEY = "wifiLog"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("trail", Context.MODE_PRIVATE)
    fun logFile(ctx: Context) = File(ctx.filesDir, "wifilog.csv")
    fun mapFile(ctx: Context) = File(ctx.filesDir, "wifi.csv")

    /** The background log's switch: yours once flipped, else the trail's. */
    fun on(ctx: Context): Boolean { val p = prefs(ctx); return if (p.contains(KEY)) p.getBoolean(KEY, true) else Trails.cfg(ctx).on }
    fun isSet(ctx: Context): Boolean = prefs(ctx).contains(KEY)

    fun setOn(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY, on).apply()
        arm(ctx)
    }

    /** A line may be written now: the switch on (or Air Live open, [fg]), the trail not paused, precise location. */
    private fun wanted(ctx: Context, fg: Boolean): Boolean =
        (fg || on(ctx)) && System.currentTimeMillis() >= Trails.cfg(ctx).pausedUntil && Trails.fine(ctx)

    private fun pending(ctx: Context, create: Boolean): PendingIntent? {
        val i = Intent(ctx, WifiLogReceiver::class.java).setAction(ACTION)
        // the network's extras are not needed (the receiver reads the connected access point itself)
        return PendingIntent.getBroadcast(ctx, REQ, i, PendingIntent.FLAG_IMMUTABLE or if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE)
    }

    /**
     * The callback follows the switch and precise location (at each start, a restart, an update and a flip). The 15-minute
     * look rides RecCheckJob (row 9b): the old job of its own is cancelled wherever an earlier build scheduled it.
     */
    fun arm(ctx: Context) {
        val app = ctx.applicationContext
        val js = try { app.getSystemService(JobScheduler::class.java) } catch (_: Exception) { null }
        val cm = try { app.getSystemService(ConnectivityManager::class.java) } catch (_: Exception) { null }
        try { if (js?.getPendingJob(JOB_ID) != null) js.cancel(JOB_ID) } catch (_: Exception) {}
        if (!on(app) || !Trails.fine(app)) {
            try { pending(app, false)?.let { pi -> cm?.unregisterNetworkCallback(pi); pi.cancel() } } catch (_: Exception) {}
            return
        }
        try {
            val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            pending(app, true)?.let { pi ->
                try { cm?.unregisterNetworkCallback(pi) } catch (_: Exception) {}
                cm?.registerNetworkCallback(req, pi)
            }
        } catch (_: Exception) {
            // Android refused (too many requests): the 15-minute check still notes the place
        }
    }

    /** The log (oldest first); empty when there is none or it cannot be opened. */
    fun read(ctx: Context): List<WifiSeen> = try { SafeIo.lines(logFile(ctx))?.mapNotNull(WifiSeen::parse)?.sortedBy { it.t }.orEmpty() } catch (_: Exception) { emptyList() }

    fun map(ctx: Context): Map<String, Int> = try { SafeIo.lines(mapFile(ctx))?.let(WifiMath::parseMap).orEmpty() } catch (_: Exception) { emptyMap() }

    /** The newest trail point of today (the moving line or a still fix). */
    private fun lastFix(ctx: Context, zone: ZoneId): Pt? {
        val d = LocalDate.now(zone)
        return listOfNotNull(Trails.pts(ctx, d).maxByOrNull { it.t }, StayFix.pts(ctx, d).maxByOrNull { it.t }).maxByOrNull { it.t }
    }

    /**
     * One look at the connected Wi-Fi: learn it from a fresh trail point at a named place, then write the line it means (if
     * any). [fg] = Air Live is open (the trail's minute look). Returns the line written or that would repeat the last.
     */
    @SuppressLint("MissingPermission") // wanted() checks precise location
    @Synchronized
    fun check(ctx: Context, fg: Boolean = false, now: Long = System.currentTimeMillis()): WifiSeen? {
        val app = ctx.applicationContext
        if (!wanted(app, fg)) return null
        val bssid = try {
            @Suppress("DEPRECATION") (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo?.bssid
        } catch (_: Exception) { return null }
        val named = Trails.places(app)
        var map = map(app)
        try {
            WifiMath.learn(map, bssid, lastFix(app, java.time.ZoneId.systemDefault()), named, now)?.let { m ->
                SafeIo.writeAtomic(mapFile(app), WifiMath.mapText(m).toByteArray())
                map = m
            }
        } catch (_: Exception) {}
        val e = WifiMath.seen(now, bssid, map, named) ?: return null
        val f = logFile(app)
        try {
            val log = read(app)
            if (!WifiMath.worth(log.lastOrNull(), e)) return e
            if (WifiMath.stale(log, now)) SafeIo.writeAtomic(f, (WifiMath.kept(log, now) + e).joinToString("") { it.line() + "\n" }.toByteArray())
            else SafeIo.append(f, (e.line() + "\n").toByteArray())
        } catch (_: Exception) {}
        return e
    }

    /** Delete a day, a week or a month on TRAILS: the lines of [from]..[to] go too (the rest stay). */
    @Synchronized
    fun deleteRange(ctx: Context, from: LocalDate, to: LocalDate, zone: ZoneId = ZoneId.systemDefault()) {
        try {
            val f = logFile(ctx)
            if (!f.exists()) return
            val log = read(ctx)
            val keep = WifiMath.without(log, from, to, zone)
            if (keep.size != log.size) SafeIo.writeAtomic(f, keep.joinToString("") { it.line() + "\n" }.toByteArray())
        } catch (_: Exception) {}
    }

    /** Forget a place: its Wi-Fi codes go, and its lines become "no known place" (a later place may get its number). */
    @Synchronized
    fun forget(ctx: Context, id: Int) {
        try {
            val m = map(ctx)
            if (m.values.any { it == id }) SafeIo.writeAtomic(mapFile(ctx), WifiMath.mapText(m.filterValues { it != id }).toByteArray())
            val log = read(ctx)
            if (log.any { it.place == id }) SafeIo.writeAtomic(logFile(ctx), WifiMath.forget(log, id).joinToString("") { it.line() + "\n" }.toByteArray())
        } catch (_: Exception) {}
    }

    /** What the Wi-Fi places block shows (read off the main thread). */
    fun ui(ctx: Context, log: List<WifiSeen>, visits: List<WifiVisit>, wifiDays: Int, wifiMin: Int, named: List<Place>, now: Long): WifiLogUi = WifiLogUi(
        on = on(ctx), set = isSet(ctx), fine = Trails.fine(ctx), bg = Trails.background(ctx),
        known = map(ctx).values.count { id -> named.any { it.id == id } },
        arrivals = WifiMath.arrivals(visits, now - 7 * 86_400_000L), days = wifiDays, minutes = wifiMin, lastAt = log.lastOrNull()?.t,
    )
}

/** E11: Android sends this each time the phone joins a Wi-Fi (registered by [WifiLog.arm]). */
class WifiLogReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val app = c.applicationContext
        if (!WifiLog.on(app)) { WifiLog.arm(app); return }
        val r = goAsync()
        val t0 = android.os.SystemClock.elapsedRealtime()
        Thread {
            try { WifiLog.check(app) } catch (_: Exception) {} finally {
                Pwr.ran(app, PwrPart.RCV_WIFI, android.os.SystemClock.elapsedRealtime() - t0) // 5.2 row 9b: Battery use
                r.finish()
            }
        }.start()
    }
}

/** E11: the old 15-minute job (row 9b folded it into RecCheckJob; [WifiLog.arm] cancels it, kept for a job still pending). */
class WifiLogJob : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        val app = applicationContext
        if (!WifiLog.on(app) || !Trails.fine(app)) { WifiLog.arm(app); return false }
        Thread {
            try { WifiLog.check(app) } catch (_: Exception) {}
            jobFinished(params, false)
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}

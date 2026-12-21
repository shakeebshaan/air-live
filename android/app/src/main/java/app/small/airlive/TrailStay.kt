package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 5.1 A (track always): the day's trail is on by default and keeps the phone's place all day. While the phone
 * moves, the D26 GPS service records the line as before; while it is still, a low-power Fused location request (Wi-Fi and
 * cell, no GPS spin-up), asked by PendingIntent on each change to still, brings a place fix about every 15 minutes, also
 * with Air Live closed ("Allow all the time"). No new always-running service. Still fixes go to the day's own `.stay` file,
 * never into the moving line, and place the day's stays ([StayMath]). The one-time 5.1 switch-on, what stops the trail
 * (one line each on TRAILS) and the trails' size are here too.
 */

/** What can stop the day's trail, one line each on TRAILS (none = no line). */
enum class TrailBlock { ALWAYS, LOCATION_OFF, SAVER, RESTRICTED }

/** What [TrailBlocks.of] reads: the trail on, background location, location on, battery saver, the app set to Restricted. */
data class BlockSnap(val on: Boolean, val always: Boolean, val locationOn: Boolean, val saver: Boolean, val restricted: Boolean)

/** A4: the lines TRAILS shows, in this order; none while the trail is off (Off is said by its own switch). */
object TrailBlocks {
    fun of(s: BlockSnap): List<TrailBlock> {
        if (!s.on) return emptyList()
        val out = ArrayList<TrailBlock>()
        if (!s.always) out += TrailBlock.ALWAYS
        if (!s.locationOn) out += TrailBlock.LOCATION_OFF
        if (s.saver) out += TrailBlock.SAVER
        if (s.restricted) out += TrailBlock.RESTRICTED
        return out
    }

    /** The line and its button's word. */
    fun words(b: TrailBlock): Pair<String, String> = when (b) {
        TrailBlock.ALWAYS -> "Location is not set to “Allow all the time”, so the trail stops when Air Live closes." to "Turn on"
        TrailBlock.LOCATION_OFF -> "The phone's location is off, so no place is kept." to "Turn on"
        TrailBlock.SAVER -> "Battery saver is on: Android may hold back the trail's fixes." to "Turn off"
        TrailBlock.RESTRICTED -> "Air Live's battery use is set to Restricted, so Android stops the trail in the background." to "Turn on"
    }

    /** The one action: Setup's own step where it has one ([Perm]), else the system page (an intent action). */
    fun action(b: TrailBlock): Pair<Perm?, String?> = when (b) {
        TrailBlock.ALWAYS -> Perm.LOCATION_ALWAYS to null
        // Setup's battery step covers "Restricted" too (it opens the app's page when the one-tap dialog cannot undo it)
        TrailBlock.RESTRICTED -> Perm.BATTERY to null
        TrailBlock.LOCATION_OFF -> null to Settings.ACTION_LOCATION_SOURCE_SETTINGS
        TrailBlock.SAVER -> null to Settings.ACTION_BATTERY_SAVER_SETTINGS
    }
}

/**
 * A2: still fixes merged into the day's stays (pure). A still fix stands for up to [STAND_MS] after it; consecutive fixes
 * within [PlaceMath.R] of their group's first fix (with no leg between them) are one stay, joined however far apart they
 * are: Android only defers fixes (Doze) while the phone lies still, and a move starts the GPS service, which makes a leg.
 */
object StayMath {
    const val STAND_MS = 15 * 60_000L
    const val MAX_ACC = 250f
    private const val MIN_PART_MS = 60_000L

    /**
     * Round 4 C-100: after a restart Play services has dropped the 15-minute still-fix request (a PendingIntent request does
     * not survive a reboot), so a day spent in one place after it had no place. Armed again at boot unless the last activity
     * change is a move of the last 30 minutes (then the next change to still arms it, as always).
     */
    fun rearmAtBoot(last: DoingMark?, now: Long): Boolean = last == null || last.what == Doing.STILL || now - last.t > 30 * 60_000L

    /** The still fixes worth keeping: accurate to [MAX_ACC] or better, in [from, to), in time order. */
    fun usable(pts: List<Pt>, from: Long, to: Long): List<Pt> = pts.filter { it.acc <= MAX_ACC && it.t >= from && it.t < to }.sortedBy { it.t }

    /**
     * Groups of consecutive still fixes as stays: each group at the average of its fixes, from its first fix to its last
     * plus [STAND_MS] (capped at the next group's first fix, at a leg's start and at [to]). A leg between two fixes ends
     * the group ([legs] = start..end of each leg).
     */
    fun groups(pts: List<Pt>, from: Long, to: Long, legs: List<LongRange> = emptyList()): List<Stay> {
        val ps = usable(pts, from, to)
        if (ps.isEmpty()) return emptyList()
        val gs = ArrayList<MutableList<Pt>>()
        for (p in ps) {
            val g = gs.lastOrNull()
            val legBetween = g != null && legs.any { it.first >= g.last().t && it.first <= p.t }
            if (g != null && !legBetween && TrackMath.dist(g.first().lat, g.first().lon, p.lat, p.lon) <= PlaceMath.R) g += p else gs += mutableListOf(p)
        }
        return gs.mapIndexed { i, g ->
            val next = gs.getOrNull(i + 1)?.first()?.t ?: Long.MAX_VALUE
            val legStart = legs.map { it.first }.filter { it >= g.last().t }.minOrNull() ?: Long.MAX_VALUE
            val end = minOf(g.last().t + STAND_MS, next, legStart, to)
            Stay(g.sumOf { it.lat } / g.size, g.sumOf { it.lon } / g.size, g.first().t, maxOf(end, g.first().t))
        }
    }

    /** [s] with the span [a, b) cut out: the pieces before and after (each a minute or more). */
    private fun cut(s: Stay, a: Long, b: Long): List<Stay> {
        if (b <= s.from || a >= s.to) return listOf(s)
        val out = ArrayList<Stay>(2)
        if (a - s.from >= MIN_PART_MS) out += s.copy(to = a)
        if (s.to - b >= MIN_PART_MS) out += s.copy(from = b)
        return out
    }

    /** [r] minus every leg's span: the parts of a still group outside the moving stretches. */
    private fun outsideLegs(r: Stay, legs: List<LongRange>): List<Stay> {
        var parts = listOf(r)
        for (l in legs) parts = parts.flatMap { cut(it, l.first, l.last) }
        return parts.filter { it.to - it.from >= MIN_PART_MS }
    }

    /**
     * The day's stays from the legs ([legStays], [legs]) and the still fixes in [from, to). No legs: the still groups. With
     * legs: the leg stays stand where the still fixes agree (within [PlaceMath.R]); a still group farther away wins for its
     * own span (the leg stay is cut around it); a still group in time no leg stay covers is added. Still fixes during a leg
     * (a late delivery) are left out.
     */
    fun merge(legStays: List<Stay>, legs: List<LongRange>, stayPts: List<Pt>, from: Long, to: Long): List<Stay> {
        val gs = groups(stayPts, from, to, legs)
        if (legs.isEmpty()) return gs
        var out = legStays.toList()
        for (g in gs) for (part in outsideLegs(g, legs)) {
            val over = out.filter { it.from < part.to && it.to > part.from }
            val far = over.filter { TrackMath.dist(it.lat, it.lon, part.lat, part.lon) > PlaceMath.R }
            if (over.isNotEmpty() && far.isEmpty()) continue
            out = out.flatMap { if (it in far) cut(it, part.from, part.to) else listOf(it) }
            // the part fills only time no remaining stay covers (an agreeing leg stay keeps its own span)
            var pieces = listOf(part)
            for (o in out.filter { it.from < part.to && it.to > part.from }) pieces = pieces.flatMap { cut(it, o.from, o.to) }
            out = out + pieces
        }
        return out.sortedBy { it.from }
    }

    /** The hours (0-23) of [day] that a stay covers at least partly, for "every hour has a place". */
    fun hours(stays: List<Stay>, day: LocalDate, zone: ZoneId): Set<Int> {
        val s0 = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val out = HashSet<Int>()
        for (h in 0 until 24) {
            val a = s0 + h * 3_600_000L; val b = a + 3_600_000L
            if (stays.any { it.from < b && it.to > a }) out += h
        }
        return out
    }
}

object StayFix {
    private const val EVERY_MS = 15 * 60_000L
    private const val REQ = 3205
    private const val ACTION = "app.small.airlive.STAY"
    private const val FLAG = "m51"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("trail", Context.MODE_PRIVATE)

    private fun pending(ctx: Context, create: Boolean): PendingIntent? {
        val i = Intent(ctx, StayReceiver::class.java).setAction(ACTION)
        // location results are added to the intent by Play services, so it must be mutable on Android 12+
        val mut = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(ctx, REQ, i, mut or if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE)
    }

    /** On, not paused, precise location granted. */
    private fun wanted(ctx: Context): Boolean {
        val c = Trails.cfg(ctx)
        return c.on && System.currentTimeMillis() >= c.pausedUntil && Trails.fine(ctx)
    }

    /** A change to still: ask for a low-power fix now and every 15 minutes while still (no GPS spin-up). */
    @SuppressLint("MissingPermission") // checked in wanted()
    fun arm(ctx: Context) {
        if (!wanted(ctx)) return
        val app = ctx.applicationContext
        try {
            val flp = LocationServices.getFusedLocationProviderClient(app)
            val req = LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, EVERY_MS)
                .setMinUpdateIntervalMillis(EVERY_MS) // round 4 C-100: no faster than the asked rate (EVERY_MS / 3 woke the phone up to 3 times as often)
                .build()
            pending(app, true)?.let { Pwr.on(app, PwrPart.LOC_STILL); flp.requestLocationUpdates(req, it) }
            // a place for the moment the phone settled: Wi-Fi / cell (balanced), a fix up to 2 minutes old is fine; best effort
            // (from a closed app the process may end first; then the request's first delivery brings it)
            val now = CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY).setMaxUpdateAgeMillis(2 * 60_000L).setDurationMillis(30_000L).build()
            Pwr.ran(app, PwrPart.LOC_NOW, 0)
            flp.getCurrentLocation(now, null).addOnSuccessListener { loc -> if (loc != null && wanted(app) && !TrailService.running) write(app, listOf(loc)) }
        } catch (_: Exception) {
            // no Play services, or Android refused: the moving trail goes on without still fixes
        }
    }

    /** Moving again: the moving GPS service (D26) takes over; the still request stops. */
    fun disarm(ctx: Context) {
        val app = ctx.applicationContext
        try {
            val p = pending(app, false) ?: return
            Pwr.off(app, PwrPart.LOC_STILL)
            LocationServices.getFusedLocationProviderClient(app).removeLocationUpdates(p)
            p.cancel()
        } catch (_: Exception) {}
    }

    /** Appends usable fixes to their day's `.stay` file (the day of each fix in the phone's zone). */
    @Synchronized
    internal fun write(ctx: Context, locs: List<Location>) {
        val zone = ZoneId.systemDefault()
        val bpm = Engine.peek()?.freshBpm()
        for (l in locs) {
            val acc = if (l.hasAccuracy()) l.accuracy else 999f
            if (acc > StayMath.MAX_ACC) continue
            val t = if (l.time > 0) l.time else System.currentTimeMillis()
            val p = Pt(t, l.latitude, l.longitude, acc, if (l.hasAltitude()) l.altitude else null, null, bpm)
            try { Trails.file(ctx, TrailRanges.dayOf(t, zone), "stay").zAppend(p.line() + "\n") } catch (_: Exception) {}
        }
    }

    /** The day's still fixes (the day's `.stay` file next to its `.csv`, never joined into the moving line). */
    fun pts(ctx: Context, d: LocalDate): List<Pt> = try {
        Trails.file(ctx, d, "stay").takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty()
    } catch (_: Exception) { emptyList() }

    /** Deletes the day's still fixes (with the rest of the day). */
    fun delete(ctx: Context, d: LocalDate) { try { Trails.file(ctx, d, "stay").delete() } catch (_: Exception) {} }

    /** The 5.1 switch-on, once per install (a flag stops a second flip). Call before reading the trail's settings. */
    fun migrate(ctx: Context) {
        val p = prefs(ctx)
        val (write, flag) = TrailCfg.migrate51(p.getString("cfg", null), p.getBoolean(FLAG, false))
        if (write == null && p.getBoolean(FLAG, false) == flag) return
        p.edit().apply { if (write != null) putString("cfg", write.line()); putBoolean(FLAG, flag) }.apply()
    }

    /** What stops the trail now (permission, location off, battery saver, Restricted), for the TRAILS page. */
    fun blocks(ctx: Context): List<TrailBlock> {
        val on = Trails.cfg(ctx).on
        if (!on) return emptyList()
        val loc = try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
            else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Exception) { true }
        val saver = try { (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode } catch (_: Exception) { false }
        val restricted = Build.VERSION.SDK_INT >= 28 && try { (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isBackgroundRestricted } catch (_: Exception) { false }
        val always = Trails.fine(ctx) && (Build.VERSION.SDK_INT < 29 || ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED)
        return TrailBlocks.of(BlockSnap(on, always, loc, saver, restricted))
    }

    /** Bytes the trails keep on the phone (every day's files), for TRAILS and the Privacy page. */
    fun bytes(ctx: Context): Long = try { Trails.dir(ctx).walkTopDown().filter(File::isFile).sumOf { it.length() } } catch (_: Exception) { 0L }

    /** The one Turn on for [b]: Setup's own step ([turnOn]) where it has one, else the system page ([open]). */
    fun fix(ctx: Context, b: TrailBlock, open: (Intent) -> Unit, turnOn: (Perm) -> Unit) {
        val (perm, action) = TrailBlocks.action(b)
        if (perm != null) { turnOn(perm); return }
        if (action != null) try { open(Intent(action)) } catch (_: Exception) { try { open(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {} }
    }

    /** The line TRAILS shows for [b] and its button's word. */
    fun words(b: TrailBlock): Pair<String, String> = TrailBlocks.words(b)
}

/** The still fixes arrive here (PendingIntent), also with Air Live closed. */
class StayReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val r = try { LocationResult.extractResult(i) } catch (_: Exception) { null } ?: return
        val app = c.applicationContext
        val t0 = android.os.SystemClock.elapsedRealtime()
        val cfg = Trails.cfg(app)
        // switched off since it was armed: stop asking (a pause only skips; still goes on after it)
        if (!cfg.on) { StayFix.disarm(app); return }
        val skip = System.currentTimeMillis() < cfg.pausedUntil || TrailService.running
        val last = r.lastLocation
        // 5.1.2: a still fix also reads the step counter (and a walk it saw starts the trail), off the main thread; then
        // (5.1 C) rooms at home piggyback on it, with that fresh step count (5.1.2 part 2: a scan only after the phone moved)
        val pr = goAsync()
        Thread {
            try {
                RecLogFile.add(app, RecEv.STILL); RecCheck.run(app, "still")
                if (!skip) RoomsBg.onStill(app, last?.latitude, last?.longitude, last?.takeIf { it.hasAccuracy() }?.accuracy)
            } catch (_: Exception) {
            } finally {
                Pwr.ran(app, PwrPart.RCV_STILL, android.os.SystemClock.elapsedRealtime() - t0)
                try { pr.finish() } catch (_: Exception) {}
            }
        }.start()
        if (skip) return
        StayFix.write(app, r.locations)
    }
}

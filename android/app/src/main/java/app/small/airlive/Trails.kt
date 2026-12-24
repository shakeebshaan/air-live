package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Geocoder
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.SmsManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/*
 * Air Live 3.2 D26: every day's trail, recorded by itself. Play services' activity recognition says when you start to
 * walk, run, cycle or ride ([Trails.onDoing]); that starts [TrailService], a location foreground service that runs GPS
 * only while you move and stops when you stay put. Fixes go to the app's private files, one file a day. Starting it
 * with the app closed needs the "Allow all the time" location tap (Android 10+).
 */

/** What the PLACES page shows. */
data class TrailUi(
    val cfg: TrailCfg = TrailCfg(),
    val allowed: Boolean = false,
    val bgAllowed: Boolean = false,
    val running: Boolean = false,
    val date: LocalDate? = null,
    val day: DayTrail? = null,
    val days: Map<LocalDate, Double> = emptyMap(),
    val gpsMin: Int = 0,
    val places: List<PlaceSum> = emptyList(),
    val named: List<Place> = emptyList(),
    val commutes: List<Commute> = emptyList(),
    val heat: List<HeatCell> = emptyList(),
    val sats: List<Sat> = emptyList(),
    val acc: Float? = null,
    val autos: List<AutoRun> = emptyList(),
    val travel: List<TravelDay> = emptyList(),
    val profile: List<Pair<Double, Double>> = emptyList(),
    val baro: Boolean = false,
    val sun: List<SunDay> = emptyList(),
    val sunR: Double? = null,
    val wxOn: Boolean = false,
    val wx: Wx? = null,
    val wxDays: List<Pair<LocalDate, Wx>> = emptyList(),
    val bandSpot: Triple<Long, Double, Double>? = null,
    /** D16 (C-36): when the band was last linked to this phone (the spot above holds the last place known with it). */
    val bandLast: Long? = null,
    val finding: Boolean = false,
    val rssi: Int? = null,
    val ghost: Long? = null,
    val ghostGap: Pair<Int, Int?>? = null,
    val segments: List<Segment> = emptyList(),
    val fog: List<Pair<Double, Double>> = emptyList(),
    val fogShare: Double? = null,
    val fogCentre: Pair<Double, Double>? = null,
    val safety: SafetyCfg = SafetyCfg(),
    val askAt: Long = 0,
    /** D21: seconds left to answer "OK?" (worked out each second while asking). */
    val askLeft: Int = 0,
    val sent: Boolean = false,
    /** 6.0.2: Safety is on and its question could not be shown (notifications, or its channel, off). */
    val askOff: Boolean = false,
    val turn: TurnCfg = TurnCfg(),
    val turned: Boolean = false,
    val arrow: Double? = null,
    val wifiPlace: String? = null,
    val hasSms: Boolean = true,
    // 5.1 TRAILS: the range on show, its view (worked out off the main thread), the first kept day, the colour picker
    val range: TrailRange = TrailRange.DAY,
    val ref: LocalDate? = null,
    /** 5.1.2 B: a WEEK that starts on this day (the last 7 days, opened from ACTIVITY's TRAILS card); null = Monday. */
    val weekFrom: LocalDate? = null,
    val colour: TrailColour = TrailColour.ZONE,
    val view: RangeView? = null,
    /** 6.0 C-69: the last view job failed (the page says so, with Try again, instead of "Working out…" for ever). */
    val viewFailed: Boolean = false,
    /** This week's view, for the ACTIVITY page's TRAILS block (the same as [view] while TRAILS shows this week). */
    val week: RangeView? = null,
    val first: LocalDate? = null,
    /** 5.1 A4: what stops the trail now (one line each on TRAILS); A3: the trails' size on the phone. */
    val blocks: List<TrailBlock> = emptyList(),
    val bytes: Long = 0L,
    /** 5.1 C: rooms at home (a Wi-Fi guess, shown only at 70 % or better). */
    val rooms: RoomsUi = RoomsUi(),
    /** 5.2 B4 (E11): the Wi-Fi place log. */
    val wifiLog: WifiLogUi = WifiLogUi(),
)

/**
 * The cards worked out off the main thread (this) start from the page as it was then: what the page itself changes comes from
 * [now], the page as it is when they land. 6.0.2: the Safety switch, number and minutes too (airC-B02: a change made
 * meanwhile jumped back until the next start). The turn-around, ghost, weather and band-spot half of airC-B02 is 6.1's.
 */
fun TrailUi.keeping(now: TrailUi): TrailUi = copy(
    cfg = now.cfg, sats = now.sats, rssi = now.rssi, finding = now.finding, askAt = now.askAt, askLeft = now.askLeft, sent = now.sent, askOff = now.askOff,
    turned = now.turned, arrow = now.arrow, ghostGap = now.ghostGap, wifiPlace = now.wifiPlace, safety = now.safety,
    range = now.range, ref = now.ref, weekFrom = now.weekFrom, colour = now.colour, view = now.view, week = now.week, first = now.first,
    blocks = now.blocks, bytes = now.bytes, rooms = now.rooms,
)

data class AutoRun(val date: LocalDate, val start: Long, val end: Long, val mode: Doing, val metres: Double, val avgBpm: Int?, val flatPace: Double?)
data class TravelDay(val date: LocalDate, val foot: Double, val bike: Double, val vehicle: Double, val towns: List<String>?)
data class SunDay(val date: LocalDate, val rise: Long?, val set: Long?, val outdoor: Int, val sleep: Int?)

sealed interface TrailCmd {
    data object Toggle : TrailCmd
    /** 6.0 C-69: work the view out again after a failed try. */
    data object Retry : TrailCmd
    data object AllowBackground : TrailCmd
    data class Pause(val hours: Int) : TrailCmd
    data class Day(val date: LocalDate) : TrailCmd
    data class Delete(val date: LocalDate) : TrailCmd
    data class Name(val lat: Double, val lon: Double, val kind: PlaceKind) : TrailCmd
    data class Forget(val id: Int) : TrailCmd
    data class Autos(val on: Boolean) : TrailCmd
    data class Towns(val date: LocalDate) : TrailCmd
    data class Weather(val on: Boolean) : TrailCmd
    data class Find(val on: Boolean) : TrailCmd
    data class Ghost(val start: Long?) : TrailCmd
    data class SetSafety(val cfg: SafetyCfg) : TrailCmd
    data object SafeOk : TrailCmd
    data class SetTurn(val cfg: TurnCfg) : TrailCmd
    data class Export(val date: LocalDate) : TrailCmd
    /** 5.1: show [range] holding [ref] (null = today) on TRAILS; 5.1.2: a WEEK from [weekFrom] (null = Monday). */
    data class Range(val range: TrailRange, val ref: LocalDate? = null, val weekFrom: LocalDate? = null) : TrailCmd
    /** 5.1: the next (1) or previous (-1) period. */
    data class Step(val dir: Int) : TrailCmd
    data class Colour(val c: TrailColour) : TrailCmd
    /** 5.1 A3: delete every kept day from [from] to [to] (a week or a month, after a confirm). */
    data class DeleteRange(val from: LocalDate, val to: LocalDate) : TrailCmd
    data class Room(val c: RoomCmd) : TrailCmd
    /** 5.1 A4: the one Turn on for a line of what stops the trail. */
    data class Fix(val b: TrailBlock) : TrailCmd
    /** 5.2 B4 (E11): Wi-Fi places kept with Air Live closed. */
    data class WifiBg(val on: Boolean) : TrailCmd
}

object Trails {
    fun dir(ctx: Context) = File(ctx.filesDir, "trails").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("trail", Context.MODE_PRIVATE)
    fun cfg(ctx: Context) = TrailCfg.parse(prefs(ctx).getString("cfg", null))

    /** Round 6 C-148: when the trail last stopped itself for not moving (epoch ms; 0 = never): no resume brings it back
     *  for the same move mark. */
    fun stillStopAt(ctx: Context): Long = try { prefs(ctx).getLong("stillStopAt", 0L) } catch (_: Exception) { 0L }
    fun markStillStop(ctx: Context, at: Long) { try { prefs(ctx).edit().putLong("stillStopAt", at).apply() } catch (_: Exception) {} }

    /** Round 6 C-148: a resume (app open, after a recording, after cooling) only for a move mark the trail has not already
     *  stopped after for not moving: each open within 30 min of one walk no longer restarts the GPS (about 5 min each). */
    fun resumes(last: DoingMark, now: Long, stillStopAt: Long): Boolean = TrailMath.resumeAfterRecording(last, now) && stillStopAt < last.t

    /** Round 6 / 7 C-148: the recording's barometer rows for the day's trail (BaroFeed: each fed fix's own reading). */
    private val baroFeed = BaroFeed()
    fun setCfg(ctx: Context, c: TrailCfg) = prefs(ctx).edit().putString("cfg", c.line()).apply()

    fun fine(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun background(ctx: Context) = Build.VERSION.SDK_INT < 29 || ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** From the activity changes: moving starts the day's trail, still lets it stop. */
    fun onDoing(ctx: Context, marks: List<DoingMark>) {
        val last = marks.maxByOrNull { it.t } ?: return
        val c = cfg(ctx)
        if (!c.on || System.currentTimeMillis() < c.pausedUntil || !fine(ctx)) return
        val moving = last.what != Doing.STILL
        // 5.1 A2: still = a low-power place fix now and every 15 minutes; moving = the GPS service below takes over
        if (moving) StayFix.disarm(ctx) else StayFix.arm(ctx)
        if (moving) return startMoving(ctx, last.what)
        val i = Intent(ctx, TrailService::class.java).setAction(TrailService.STILL).putExtra("mode", last.what.name)
        try { if (TrailService.running) ctx.startService(i) } catch (_: Exception) {}
    }

    /**
     * Moving ([mode]) starts the day's trail GPS: from an activity change, or (5.1.2) a walk the step counter saw. Every
     * try and every refusal goes in the recording health log ("Why didn't it record?"; the service logs its own start).
     */
    fun startMoving(ctx: Context, mode: Doing) {
        // round 4 C-100: one walk, one GPS: while a recording runs, its fixes draw the day's trail (fromRecording)
        if (TrailMath.gpsOwner(Engine.peek()?.ui?.recording == true) == TrailGps.RECORDING) {
            if (!TrailService.running) RecLogFile.add(ctx, RecEv.STATE, "trail:fed_by_recording")
            return
        }
        val i = Intent(ctx, TrailService::class.java).setAction(TrailService.MOVE).putExtra("mode", mode.name)
        val fresh = !TrailService.running
        // 5.1.3: the heat and battery guards: a new trail waits (one already running goes on, at its lowest when warm)
        if (fresh) AutoRec.resting(ctx)?.let { why ->
            RecLogFile.add(ctx, RecEv.REFUSED, "trail:rest:" + why.replace(' ', '_'))
            return
        }
        // from the background Android 10+ needs "Allow all the time"; with the app open, "while using" is enough
        if (!background(ctx) && Engine.peek()?.isVisible() != true) {
            if (fresh) RecLogFile.add(ctx, RecEv.REFUSED, "trail:NoAllTheTimeLocation")
            return
        }
        if (fresh) RecLogFile.add(ctx, RecEv.TRY, "trail")
        try {
            ContextCompat.startForegroundService(ctx, i)
        } catch (e: Exception) {
            // Android refused the start (Android 12+ from the background, a missing permission): the trail waits for the
            // next change, and the log says why
            RecLogFile.add(ctx, RecEv.REFUSED, "trail:" + e.javaClass.simpleName)
        }
    }

    /** After a restart nothing records until the next activity change (Activity Recognition is re-armed there). */
    fun onBoot(ctx: Context) { TrailService.running = false }

    /** Round 4 C-100: the last recording fix drawn on the day's trail (the line keeps the trail's own spacing). */
    @Volatile private var fed: Pt? = null

    /**
     * Round 4 C-100: a recording started: a running trail hands its GPS over (its batched fixes first) and stops, so one
     * walk runs one GPS service, one notification and one pressure listener; the recording's fixes draw the trail.
     */
    fun yieldToRecording(ctx: Context) {
        fed = null
        baroFeed.reset()
        if (!TrailService.running) return
        try { ctx.startService(Intent(ctx, TrailService::class.java).setAction(TrailService.YIELD)) } catch (_: Exception) {}
    }

    /** Round 4 C-100: a recording's kept fix also goes on the day's trail (trail on, not paused), at the trail's spacing. */
    fun fromRecording(ctx: Context, p: Pt) {
        val c = cfg(ctx)
        if (!c.on || p.t < c.pausedUntil) return
        if (!TrailMath.feedKeep(fed, p)) return
        fed = p
        val zone = ZoneId.systemDefault()
        val day = TrailRanges.dayOf(p.t, zone)
        try { file(ctx, day, "csv").zAppend(p.line() + "\n") } catch (_: Exception) {}
        // round 6 C-148: the recording's barometer goes on the day's trail too, so its hill profile is not GPS height only;
        // round 7 C-148: each fix takes its own reading (a screen-off batch's fixes too), not only a fix near the newest one
        for ((t, v) in baroFeed.onFix(p.t, RecBaro.recent())) try { file(ctx, TrailRanges.dayOf(t, zone), "hpa").zAppend(BaroFeed.row(t, v) + "\n") } catch (_: Exception) {}
    }

    /** Round 4 C-100: a recording ended while the day's last activity change is still a move: the trail takes GPS back. */
    fun afterRecording(ctx: Context) {
        fed = null
        baroFeed.reset()
        resume(ctx, "recording")
    }

    /**
     * Round 5 C-124: the trail comes back while the last activity change is still a move (in the last 30 min): after a
     * recording, when the phone cools from a heat stop, and when Air Live opens after Android ended the process mid-walk.
     * startMoving's own guards still hold (heat, the battery budget's rest day, the location permission).
     */
    fun resume(ctx: Context, why: String) {
        if (TrailService.running) return
        val c = cfg(ctx)
        if (!c.on || System.currentTimeMillis() < c.pausedUntil || !fine(ctx)) return
        val last = Doings.load(ctx).lastOrNull() ?: return
        if (!resumes(last, System.currentTimeMillis(), stillStopAt(ctx))) return
        RecLogFile.add(ctx, RecEv.STATE, "trail:resume_$why")
        startMoving(ctx, last.what)
    }

    fun file(ctx: Context, d: LocalDate, ext: String) = File(dir(ctx), "${dayKey(d)}.$ext")

    /** Every kept day: a moving line (.csv) or, 5.1, only still fixes (.stay: a day spent in one place still counts). */
    fun days(ctx: Context): List<LocalDate> = dir(ctx).list()?.filter { it.endsWith(".csv") || it.endsWith(".stay") }
        ?.mapNotNull { runCatching { LocalDate.parse(it.substringBefore('.')) }.getOrNull() }?.distinct()?.sorted().orEmpty()

    fun pts(ctx: Context, d: LocalDate): List<Pt> = try { file(ctx, d, "csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty() } catch (_: Exception) { emptyList() }
    fun modes(ctx: Context, d: LocalDate): List<DoingMark> = try { file(ctx, d, "mode").takeIf { it.exists() }?.zLines()?.mapNotNull(DoingMark::parse).orEmpty() } catch (_: Exception) { emptyList() }
    fun hpa(ctx: Context, d: LocalDate): List<Pair<Long, Float>> = try {
        file(ctx, d, "hpa").takeIf { it.exists() }?.zLines()?.mapNotNull { l -> l.split(',').takeIf { it.size == 2 }?.let { p -> p[0].toLongOrNull()?.let { t -> p[1].toFloatOrNull()?.let { t to it } } } }.orEmpty()
    } catch (_: Exception) { emptyList() }

    fun delete(ctx: Context, d: LocalDate) { listOf("csv", "mode", "hpa").forEach { file(ctx, d, it).delete() }; StayFix.delete(ctx, d) }

    /**
     * Round 6 C-131: the arrival nudges ("At the gym", "Home for the night") at the last fix of a stop for stillness: the
     * trail's own still stop and, since round 5 C-103 gave the walk to the recording, the auto recording's still stop too.
     */
    fun arrivedAt(ctx: Context, lat: Double, lon: Double, t: Long) {
        val pl = PlaceMath.near(lat, lon, places(ctx)) ?: return
        val (title, text, open) = Arrival.nudge(pl.kind, Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).hour) ?: return
        Nudges.nudge(ctx, title, text, open = open)
    }

    fun places(ctx: Context): List<Place> = try { File(ctx.filesDir, "places.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Place::parse).orEmpty() } catch (_: Exception) { emptyList() }
    fun savePlaces(ctx: Context, p: List<Place>) = try { File(ctx.filesDir, "places.csv").zWrite(p.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
}

/**
 * Round 7 C-148: the barometer rows a recording writes on the day's trail (its hill profile). Each fed fix takes the
 * recording's reading nearest its own time, within [NEAR_MS]; so a screen-off batch (2 min of fixes handed over at once)
 * gets a row per fix, not only the fix within 10 s of the newest reading, and Height.profile's barometer share no longer
 * sits at its 50 % line. A fix whose reading has not come in yet waits (up to [WAIT_MS]) and is matched at a later fix;
 * once a newer reading is past it, none will come. Rows keep the trail's 5 s spacing ([GAP_MS]). Pure: no sensor, no
 * timer (it runs only on the fixes the recording hands over).
 */
class BaroFeed {
    private val wait = ArrayDeque<Long>()
    private val rows = ArrayDeque<Long>()

    @Synchronized fun reset() { wait.clear(); rows.clear() }

    /** The readings ("t to hPa", oldest first) to write for a fix at [at], from the recording's [readings] (oldest first). */
    @Synchronized fun onFix(at: Long, readings: List<Pair<Long, Float>>): List<Pair<Long, Float>> {
        wait.addLast(at)
        while (wait.size > MAX_WAIT) wait.removeFirst()
        val newest = readings.lastOrNull()?.first
        val out = ArrayList<Pair<Long, Float>>()
        val left = ArrayDeque<Long>()
        for (w in wait) {
            val r = nearest(readings, w)
            if (r != null) {
                if (rows.none { kotlin.math.abs(it - r.first) < GAP_MS }) { rows.addLast(r.first); out += r }
            } else if ((newest == null || newest <= w + NEAR_MS) && at - w <= WAIT_MS) left.addLast(w)
        }
        wait.clear()
        wait.addAll(left)
        rows.removeAll { it < at - RecBaro.KEEP_MS }
        while (rows.size > MAX_ROWS) rows.removeFirst()
        return out.sortedBy { it.first }
    }

    companion object {
        /** The reading nearest a fix counts within this (the recording reads once a second). */
        const val NEAR_MS = 10_000L
        /** Rows at most one each 5 s (the trail's own spacing). */
        const val GAP_MS = 5_000L
        /** A fix waits this long for its reading (a reading handed over a batch later). */
        const val WAIT_MS = 6 * 60_000L
        const val MAX_WAIT = 400
        const val MAX_ROWS = 400

        /** The line kept in trails/<day>.hpa. */
        fun row(t: Long, v: Float): String = "$t,${String.format(java.util.Locale.US, "%.2f", v)}"

        /** The reading of [readings] (sorted by time) nearest [t], within [NEAR_MS]; null = none. */
        fun nearest(readings: List<Pair<Long, Float>>, t: Long): Pair<Long, Float>? {
            if (readings.isEmpty()) return null
            var lo = 0
            var hi = readings.size - 1
            while (lo < hi) { val mid = (lo + hi) / 2; if (readings[mid].first < t) lo = mid + 1 else hi = mid }
            val near = listOfNotNull(readings.getOrNull(lo), readings.getOrNull(lo - 1)).minByOrNull { kotlin.math.abs(it.first - t) } ?: return null
            return near.takeIf { kotlin.math.abs(it.first - t) <= NEAR_MS }
        }
    }
}

/** D26: GPS while you move, for the day's trail. Runs only between an activity change to moving and staying put. */
class TrailService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var mode: Doing? = null
    private var last: Pt? = null
    private var anchor: Pt? = null
    private var movedAt = 0L
    private var stillAt = 0L
    private var started = false
    private var hpaAt = 0L
    private var lastHpa: Float? = null
    private var fixN = 0
    private var fixHour = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val now = System.currentTimeMillis()
        when (intent?.action) {
            // 5.1.3: Air Live came on or off screen, or heat / the budget changed: GPS in its new mode
            RELISTEN -> {
                if (!started) { stopSelf(); return START_NOT_STICKY }
                if (mode != null) listen()
                return START_NOT_STICKY
            }
            // 5.1.3: severe heat: the trail stops (what it recorded is kept; HeatPart's note says why)
            HOT -> {
                if (!started) { stopSelf(); return START_NOT_STICKY }
                RecLogFile.add(this, RecEv.STATE, "trail:hot")
                stopping = true
                finish()
                return START_NOT_STICKY
            }
            // round 4 C-100: a recording took over the walk's GPS: hand over the batched fixes, then stop
            YIELD -> {
                if (!started) { stopSelf(); return START_NOT_STICKY }
                RecLogFile.add(this, RecEv.STATE, "trail:yield_to_recording")
                stopping = true
                finish()
                return START_NOT_STICKY
            }
            PAUSE -> {
                Trails.setCfg(this, Trails.cfg(this).copy(pausedUntil = now + 3_600_000L))
                Engine.peek()?.trails?.reload()
                finish()
                return START_NOT_STICKY
            }
            STILL -> {
                if (!started) { stopSelf(); return START_NOT_STICKY }
                stillAt = now
                mark(Doing.STILL, now)
                main.removeCallbacks(check)
                main.postDelayed(check, 2 * 60_000L)
                armWake() // 6.0 C-93
                return START_NOT_STICKY
            }
        }
        val m = intent?.getStringExtra("mode")?.let { runCatching { Doing.valueOf(it) }.getOrNull() } ?: Doing.WALK
        val cfg = Trails.cfg(this)
        if (!cfg.on || now < cfg.pausedUntil || !Trails.fine(this)) {
            // critic C-1: started with startForegroundService (a walk began just as Trails was paused or switched off):
            // go foreground before stopping, or Android ends the app
            if (!started) try { ServiceCompat.startForeground(this, ID, note(), RecordPlan.LOCATION) } catch (_: Exception) {}
            finish()
            return START_NOT_STICKY
        }
        // round 5 C-103: a recording that came up between the trail's start and now owns the walk's GPS: go foreground as
        // Android asks of a startForegroundService, then stop before any GPS or pressure listener starts (a running trail
        // hands over its batched fixes first, as YIELD does). Round 5 C-124: the recording itself, never the record service
        // being up (it also runs for the floating heart, and stops only after a finished recording has asked for the trail)
        if (Engine.peek()?.ui?.recording == true) {
            if (!started) try { ServiceCompat.startForeground(this, ID, note(), RecordPlan.LOCATION) } catch (_: Exception) {}
            RecLogFile.add(this, RecEv.STATE, if (started) "trail:yield_to_recording" else "trail:fed_by_recording")
            if (started) stopping = true
            finish()
            return START_NOT_STICKY
        }
        // round 5 C-124: a walk that starts again inside the last flush (up to 3 s after a still stop) calls the stop off,
        // so the move is not dropped
        if (started && finishing && stillStop) {
            finishing = false; stopping = false; stillStop = false
            Trails.markStillStop(this, 0L) // round 6 C-148: the stop was called off
            main.removeCallbacks(endNow)
            movedAt = now
            RecLogFile.add(this, RecEv.STATE, "trail:stop_called_off")
        }
        if (!started) {
            try {
                ServiceCompat.startForeground(this, ID, note(), RecordPlan.LOCATION)
            } catch (e: Exception) {
                RecLogFile.add(this, RecEv.REFUSED, "trail:" + e.javaClass.simpleName)
                finish()
                return START_NOT_STICKY
            }
            RecLogFile.add(this, RecEv.STARTED, "trail")
            Pwr.on(this, PwrPart.FGS_TRAIL)
            started = true
            running = true
            fixHour = now
            movedAt = now
            startBaro()
            // 5.1.2 part 2: the screen going off or on changes how the fixes are handed over (TrailMath.batchMs, Android 12+ only)
            if (Build.VERSION.SDK_INT >= 31) try {
                ContextCompat.registerReceiver(this, screen, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }, ContextCompat.RECEIVER_NOT_EXPORTED)
                screenOn = true
            } catch (_: Exception) {}
        }
        stillAt = 0
        if (m != mode) {
            mode = m
            mark(m, now)
            listen()
        }
        main.removeCallbacks(check)
        main.postDelayed(check, 60_000L)
        armWake()
        return START_NOT_STICKY
    }

    /**
     * 6.0 C-93: the stop test on an inexact alarm too, about once a minute. The Handler counts no time while the phone
     * sleeps, and with no fix coming (indoors, screen off) [tested] never runs, so GPS searched on for hours; recordings
     * have had the same alarm since 4.13.
     */
    private val wake = android.app.AlarmManager.OnAlarmListener {
        if (!stopDue(System.currentTimeMillis())) { HeatPart.checkSoon(this@TrailService); armWake() }
    }

    private fun armWake() {
        val am = getSystemService(ALARM_SERVICE) as? android.app.AlarmManager ?: return
        try {
            am.cancel(wake)
            am.set(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + 60_000L, "AirLive:trail", wake, main)
        } catch (_: Exception) {}
    }

    private fun mark(d: Doing, t: Long) {
        try { Trails.file(this, LocalDate.now(), "mode").zAppend(DoingMark(t, d, 'g').line() + "\n") } catch (_: Exception) {}
    }

    private var screenOn = false
    private var gpsOn = false

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { if (mode != null) listen() }
    }

    /**
     * GPS at the mode's interval. 5.1.2 part 2: with the screen off (Android 12+) the fixes are still taken every 2 to 5 s but
     * handed over a minute at a time, so the phone sleeps between (each fix keeps its own time); on screen, one by one.
     */
    @SuppressLint("MissingPermission") // checked in onStartCommand
    private fun listen(flushed: Boolean = false) {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        main.removeCallbacks(relisten)
        // 5.1.2 part 2 (review): removing a batched request drops the fixes it holds; hand them over first, then ask again
        if (batched && !flushed && Build.VERSION.SDK_INT >= 31) {
            try {
                lm.requestFlush(LocationManager.GPS_PROVIDER, fixes, FLUSH)
                main.postDelayed(relisten, 3_000L) // in case the flush never answers
                return
            } catch (_: Exception) {}
        }
        // 5.1.3 (Heat.kt): only with an Air Live screen open at the way-of-moving pace (2 to 5 s, one by one); else every 10 s
        // handed over every 2 minutes (stepped down or warm: every 30 s, also every 2 minutes)
        val dark = try { (getSystemService(POWER_SERVICE) as? PowerManager)?.isInteractive == false } catch (_: Exception) { false }
        val low = LowPower.trail(!dark && Engine.peek()?.isVisible() == true, mode, HeatPart.step, HeatPart.stepped)
        val every = low?.everyMs ?: TrailMath.intervalMs(mode)
        val batch = low?.batchMs ?: 0L
        val part = when (low) { null -> PwrPart.GPS_TRAIL; LocMode.LOWEST -> PwrPart.TRAIL_LOWEST; else -> PwrPart.TRAIL_LOW }
        try {
            lm.removeUpdates(fixes)
            batched = false
            if (gpsPart != part) { gpsPart?.let { Pwr.off(this, it) }; Pwr.on(this, part); gpsPart = part }
            gpsOn = true
            if (batch > 0 && Build.VERSION.SDK_INT >= 31) {
                val req = android.location.LocationRequest.Builder(every).setMinUpdateIntervalMillis(every).setMaxUpdateDelayMillis(batch).build()
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, req, ContextCompat.getMainExecutor(this), fixes)
                batched = true
            } else {
                // one by one: on screen at the full pace, or (Android 11 and older) every 10 or 30 s
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, every, low?.minM ?: 0f, fixes, Looper.getMainLooper())
            }
        } catch (_: Exception) {}
    }

    /** 5.1.3: the power log's part for the GPS asked now (null = none). */
    private var gpsPart: String? = null

    private var batched = false
    private val relisten = Runnable { if (mode != null) listen(flushed = true) }

    // All four methods spelled out: on Android 10 and older they are abstract.
    private val fixes = object : LocationListener {
        override fun onLocationChanged(loc: Location) { take(loc); tested() }

        // a batch (Android 12+): every fix in it first, then one stop test
        override fun onLocationChanged(locations: List<Location>) { for (l in locations) take(l); tested() }

        override fun onFlushComplete(requestCode: Int) {
            if (requestCode == FLUSH) { main.removeCallbacks(relisten); if (mode != null) listen(flushed = true) }
            if (requestCode == FLUSH_END) { main.removeCallbacks(endNow); if (finishing) endNow.run() }
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun take(loc: Location) {
        val now = System.currentTimeMillis()
        fixN++
        Pwr.count(this, PwrPart.FIX_TRAIL)
        if (now - fixHour >= 3_600_000L) logFixes(now)
        // 5.1.2 part 2: the fix's own time (a batch hands over up to a minute of fixes at once)
        val at = TrailMath.fixTime(loc.time, now)
        val p = Pt(
            at, loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else 99f, if (loc.hasAltitude()) loc.altitude else null,
            if (loc.hasSpeed()) loc.speed else null, Engine.peek()?.freshBpm(),
        )
        if (!TrailMath.keep(last, p, mode?.takeIf { it != Doing.STILL })) return
        last = p
        try { Trails.file(this, TrailRanges.dayOf(at, ZoneId.systemDefault()), "csv").zAppend(p.line() + "\n") } catch (_: Exception) {}
        val a = anchor
        if (a == null || TrackMath.dist(a, p) > 40) { anchor = p; movedAt = at }
    }

    private var testedAt = 0L

    /**
     * 5.1.2 part 2 (review): the stop test also runs as fixes come in, at most once a minute. The Handler below counts only
     * the time the phone is awake, so with the fixes handed over a minute at a time it could come many minutes late and keep
     * GPS on after the walk.
     */
    private fun tested() {
        val now = System.currentTimeMillis()
        if (!started || stopping || now - testedAt < 60_000L) return
        testedAt = now
        stopDue(now)
    }

    /** Stops after 2 minutes still (activity recognition) or 5 minutes without moving 40 m (no change came); true = stopping. */
    private fun stopDue(now: Long): Boolean {
        if (stopping) return true
        val cfg = Trails.cfg(this)
        val paused = !cfg.on || now < cfg.pausedUntil
        val still = (stillAt > 0 && now - stillAt >= 2 * 60_000L) || now - movedAt >= 5 * 60_000L
        if (!paused && !still) return false
        stopping = true
        stillStop = !paused
        if (!paused) { arrived(); Trails.markStillStop(this, now) } // round 6 C-148: no resume for this walk's mark
        finish()
        return true
    }

    private var stopping = false
    /** Round 5 C-124: the stop under way is the still one (not heat, a pause or a recording), so a walk can call it off. */
    private var stillStop = false

    private val check = object : Runnable {
        override fun run() {
            if (stopDue(System.currentTimeMillis())) return
            // 5.1.3: the hourly budget while the trail runs (at most every 10 minutes, off the main thread)
            HeatPart.checkSoon(this@TrailService)
            main.postDelayed(this, 60_000L)
        }
    }

    /** D15: arriving at the gym, or home in the evening: a tap opens what fits (nothing starts by itself). */
    private fun arrived() {
        val p = last ?: return
        Trails.arrivedAt(this, p.lat, p.lon, p.t) // round 6 C-131: one helper for both still stops
    }

    private val baro = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            // the reading's own time (5.1.2 part 2: delivered a minute at a time)
            val now = SensorTime.wall(e.timestamp)
            lastHpa = e.values[0]
            if (now - hpaAt < 5_000) return
            hpaAt = now
            try { Trails.file(this@TrailService, LocalDate.now(), "hpa").zAppend("$now,${String.format(Locale.US, "%.2f", e.values[0])}\n") } catch (_: Exception) {}
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    /** 5.1.2 part 2: once a second (a row is kept every 5 s), handed over a minute at a time: a non-waking sensor, no wake-ups. */
    private fun startBaro() {
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { if (sm.registerListener(baro, it, 1_000_000, 60_000_000)) Pwr.on(this, PwrPart.SENS_BARO_TRAIL) }
    }

    private var finishing = false
    private val endNow = Runnable { try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}; stopSelf() }

    /** Round 4 C-100: a batched request holds up to 2 minutes of the route: they are handed over before the service ends. */
    @SuppressLint("MissingPermission")
    private fun finish() {
        if (batched && !finishing && Build.VERSION.SDK_INT >= 31) {
            finishing = true
            try {
                (getSystemService(LOCATION_SERVICE) as LocationManager).requestFlush(LocationManager.GPS_PROVIDER, fixes, FLUSH_END)
                main.postDelayed(endNow, 3_000L) // in case the flush never answers
                return
            } catch (_: Exception) {}
        }
        main.removeCallbacks(endNow)
        endNow.run()
    }

    private fun note(): Notification {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("Day's trail").setDescription("Shown while GPS records the day's trail (only while you move)").setShowBadge(false).build(),
        )
        val open = PendingIntent.getActivity(this, 30, Intent(this, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 31, Intent(this, TrailService::class.java).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_rec)
            .setContentTitle("Recording today's trail")
            .setContentText("GPS runs while you move and stops when you stay put")
            .setColor(0xFFECE4D4.toInt())
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Pause 1 hour", pause)
            .build()
    }

    /** 5.1.2 C: GPS fixes received in the hour (or part of it) the health log closes now. */
    private fun logFixes(now: Long) {
        if (fixHour > 0) RecLogFile.add(this, RecEvent(now, RecEv.FIXES, "trail", fixN))
        fixN = 0
        fixHour = now
    }

    override fun onDestroy() {
        if (started) logFixes(System.currentTimeMillis())
        main.removeCallbacks(check)
        try { (getSystemService(ALARM_SERVICE) as? android.app.AlarmManager)?.cancel(wake) } catch (_: Exception) {} // 6.0 C-93
        main.removeCallbacks(relisten)
        main.removeCallbacks(endNow)
        if (gpsOn) gpsPart?.let { Pwr.off(this, it) }
        gpsPart = null
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(fixes) } catch (_: Exception) {}
        try { (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(baro) } catch (_: Exception) {}
        if (started) { Pwr.off(this, PwrPart.SENS_BARO_TRAIL); Pwr.off(this, PwrPart.FGS_TRAIL) }
        if (screenOn) try { unregisterReceiver(screen) } catch (_: Exception) {}
        screenOn = false
        running = false
        Engine.peek()?.trails?.reload()
        super.onDestroy()
    }

    companion object {
        const val ID = 3204
        private const val FLUSH = 3205 // 5.1.2 part 2: the batch hand-over's request code
        private const val FLUSH_END = 3206 // round 4 C-100: the last hand-over before the trail stops
        const val CHANNEL = "trail"
        const val OPEN = "app.small.airlive.TRAIL"
        const val MOVE = "app.small.airlive.MOVE"
        const val STILL = "app.small.airlive.STILL"
        const val PAUSE = "app.small.airlive.PAUSE"
        const val RELISTEN = "app.small.airlive.RELISTEN"
        const val HOT = "app.small.airlive.HOT"
        const val YIELD = "app.small.airlive.TRAIL_YIELD"
        @Volatile var running = false

        /** 5.1.3: GPS in its new mode (only a running trail; a running foreground service may be started from the background). */
        fun relisten(c: Context) { if (running) try { c.startService(Intent(c, TrailService::class.java).setAction(RELISTEN)) } catch (_: Exception) {} }

        /** 5.1.3: severe heat stops the trail. */
        fun stopHot(c: Context) { if (running) try { c.startService(Intent(c, TrailService::class.java).setAction(HOT)) } catch (_: Exception) {} }
    }
}

/** 3.2 D26 + D5-D25 inside [Engine]: loads the trails, works the cards out off the main thread, runs the live parts. */
class TrailCtl(private val app: Context, private val host: Engine) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = app.getSharedPreferences("trail", Context.MODE_PRIVATE)
    private var visible = false
    private var tick = 0L
    private var ghostPts: List<Pt> = emptyList()
    private var gnss: GnssStatus.Callback? = null
    private var scanCb: ScanCallback? = null
    private var busy = false
    private var again = false
    private var wxAt = 0L

    private var t: TrailUi
        get() = host.ui.trail
        set(v) = host.setTrail(v)

    /** 6.0.2: D21's state and rules ([SafetyRun]); what it asks for on the phone. */
    private val safe = SafetyRun(System.currentTimeMillis(), object : SafetyRun.Out {
        override fun kept(): String? = prefs.getString("safetyRun", null)

        @SuppressLint("ApplySharedPref") // on disk before the text goes: an app killed right after never texts twice
        override fun keep(line: String) { prefs.edit().putString("safetyRun", line).commit() }

        override fun ask(minutes: Int): Boolean =
            Nudges.safety(app, "OK?", "No movement for $minutes minutes. Tap I'm OK within a minute, or one text goes to your contact.", question = true)

        override fun text(number: String): Boolean {
            val s = host.ui
            val here = s.track.lastOrNull()
            return sendSms(number, Safety.text(s.lat ?: here?.lat, s.lon ?: here?.lon))
        }

        override fun waiting() { Nudges.safety(app, "Safety is waiting for GPS", "It cannot tell if you stopped.") }

        override fun clear() = Nudges.dropQuestion(app)
    })

    private fun showSafe() {
        if (t.askAt != safe.askAt || t.askLeft != safe.left || t.sent != safe.sent) t = t.copy(askAt = safe.askAt, askLeft = safe.left, sent = safe.sent)
    }

    /** The card's line that the question cannot be shown now: Safety is never off without a word. */
    private fun showAskOff() {
        val off = t.safety.on && !Nudges.canSafety(app)
        if (off != t.askOff) t = t.copy(askOff = off)
    }

    /** 5.1 C: rooms at home, run inside this controller (reads and writes TrailUi.rooms). */
    val rooms = RoomCtl(
        app, { t.rooms }, { r -> t = t.copy(rooms = r) }, { p -> host.hostAskPerms(p) },
        where = { host.ui.let { u -> if (u.lat != null && u.lon != null) u.lat to u.lon else null } },
        home = { t.named.firstOrNull { it.kind == PlaceKind.HOME }?.let { it.lat to it.lon } ?: t.places.firstOrNull { it.guess == PlaceKind.HOME }?.let { it.lat to it.lon } },
    )

    fun load(): TrailUi = TrailUi(
        cfg = Trails.cfg(app.also { StayFix.migrate(it) }), allowed = Trails.fine(app), bgAllowed = Trails.background(app), running = TrailService.running,
        rooms = rooms.load(),
        wxOn = prefs.getBoolean("wx", false), safety = SafetyCfg.parse(prefs.getString("safety", null)), turn = TurnCfg.parse(prefs.getString("turn", null)),
        ghost = prefs.getLong("ghost", 0).takeIf { it > 0 }, named = Trails.places(app),
        bandSpot = prefs.getString("bandSpot", null)?.split(',')?.takeIf { it.size == 3 }?.let { p -> Triple(p[0].toLong(), p[1].toDouble(), p[2].toDouble()) },
        bandLast = prefs.getLong("bandLast", 0L).takeIf { it > 0 },
        hasSms = app.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
        wifiLog = WifiLogUi(on = WifiLog.on(app), set = WifiLog.isSet(app), fine = Trails.fine(app), bg = Trails.background(app)),
    ).also { WifiLog.arm(app) }

    /** The service started or stopped, or the settings changed outside the page. */
    fun reload() = scope.launch { t = t.copy(cfg = Trails.cfg(app), running = TrailService.running); recompute() }

    fun onVisible(v: Boolean) {
        visible = v
        if (v) {
            t = t.copy(allowed = Trails.fine(app), bgAllowed = Trails.background(app), running = TrailService.running,
                wifiLog = t.wifiLog.copy(on = WifiLog.on(app), set = WifiLog.isSet(app), fine = Trails.fine(app), bg = Trails.background(app)))
            // E11: a permission given since (or taken away) starts or stops the Wi-Fi place log
            WifiLog.arm(app)
            showAskOff()
            refreshFacts()
            startSky()
        } else {
            stopSky()
            if (t.finding) find(false)
        }
    }

    fun onDoing(marks: List<DoingMark>) = Trails.onDoing(app, marks)

    fun cmd(c: TrailCmd) {
        val now = System.currentTimeMillis()
        when (c) {
            TrailCmd.Toggle -> {
                val on = !t.cfg.on
                if (on && !Trails.fine(app)) host.hostAskPerms(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                if (on && !Doings.allowed(app) && Build.VERSION.SDK_INT >= 29) host.hostAskPerms(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION))
                val cfg = t.cfg.copy(on = on, pausedUntil = 0)
                Trails.setCfg(app, cfg)
                t = t.copy(cfg = cfg)
                if (!on && TrailService.running) app.stopService(Intent(app, TrailService::class.java))
                // 5.1 A2: the still fixes stop with the switch at once (and start now when it goes on while still)
                if (!on) StayFix.disarm(app) else if (!TrailService.running) StayFix.arm(app)
                // already moving when it is switched on: start now (the app is on screen)
                if (on) host.ui.marks.lastOrNull()?.takeIf { it.what != Doing.STILL }?.let { Trails.onDoing(app, listOf(it)) }
                // E11: the Wi-Fi place log follows the trail's switch until you flip its own
                WifiLog.arm(app)
                t = t.copy(wifiLog = t.wifiLog.copy(on = WifiLog.on(app)))
            }
            TrailCmd.AllowBackground -> if (Build.VERSION.SDK_INT >= 29) {
                if (!Trails.fine(app)) host.hostAskPerms(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                else host.hostAskPerms(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
            }
            is TrailCmd.Pause -> {
                val cfg = t.cfg.copy(pausedUntil = if (c.hours <= 0) 0 else now + c.hours * 3_600_000L)
                Trails.setCfg(app, cfg)
                t = t.copy(cfg = cfg)
                if (c.hours > 0 && TrailService.running) app.stopService(Intent(app, TrailService::class.java))
                // a pause stops the still fixes; Resume now starts them again while still (a pause that runs out: at the next still)
                if (c.hours > 0) StayFix.disarm(app) else if (!TrailService.running) StayFix.arm(app)
            }
            is TrailCmd.Day -> { t = t.copy(date = c.date); recompute() }
            is TrailCmd.Delete -> {
                Trails.delete(app, c.date)
                t = t.copy(date = null)
                recompute()
                // E11: the day's Wi-Fi place lines too (off the main thread, then worked out again)
                scope.launch { withContext(Dispatchers.IO) { WifiLog.deleteRange(app, c.date, c.date) }; recompute() }
            }
            is TrailCmd.Name -> {
                val ps = Trails.places(app).filter { TrackMath.dist(it.lat, it.lon, c.lat, c.lon) > PlaceMath.R && (c.kind == PlaceKind.OTHER || it.kind != c.kind) }
                val np = ps + Place((ps.maxOfOrNull { it.id } ?: 0) + 1, c.lat, c.lon, c.kind)
                Trails.savePlaces(app, np)
                t = t.copy(named = np)
                recompute()
            }
            is TrailCmd.Forget -> {
                val np = Trails.places(app).filter { it.id != c.id }
                Trails.savePlaces(app, np)
                scope.launch(Dispatchers.IO) { WifiLog.forget(app, c.id) }
                t = t.copy(named = np)
                recompute()
            }
            is TrailCmd.Autos -> { val cfg = t.cfg.copy(autoWorkouts = c.on); Trails.setCfg(app, cfg); t = t.copy(cfg = cfg) }
            is TrailCmd.Towns -> towns(c.date)
            is TrailCmd.Weather -> { prefs.edit().putBoolean("wx", c.on).apply(); t = t.copy(wxOn = c.on); if (c.on) { wxAt = 0; weather() } }
            is TrailCmd.Find -> find(c.on)
            is TrailCmd.Ghost -> {
                prefs.edit().putLong("ghost", c.start ?: 0).apply()
                ghostPts = c.start?.let { loadTrack(it) }.orEmpty()
                t = t.copy(ghost = c.start, ghostGap = null)
            }
            is TrailCmd.SetSafety -> {
                prefs.edit().putString("safety", c.cfg.line()).apply()
                // its question is a notification: both asked for (Android 13 on)
                if (c.cfg.on && !t.safety.on) host.hostAskPerms(
                    if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.POST_NOTIFICATIONS) else arrayOf(Manifest.permission.SEND_SMS),
                )
                t = t.copy(safety = c.cfg)
                showAskOff()
            }
            TrailCmd.SafeOk -> { safe.ok(SystemClock.elapsedRealtime()); showSafe() }
            is TrailCmd.SetTurn -> { prefs.edit().putString("turn", c.cfg.line()).apply(); t = t.copy(turn = c.cfg, turned = false) }
            is TrailCmd.Export -> export(c.date)
            TrailCmd.Retry -> { t = t.copy(viewFailed = false); view() }
            is TrailCmd.Range -> {
                val wf = c.weekFrom?.takeIf { c.range == TrailRange.WEEK }
                t = t.copy(range = c.range, ref = c.ref, weekFrom = wf, view = t.view?.takeIf { it.period.range == c.range && c.ref != null && it.period.has(c.ref) && (wf == null || it.period.from == wf) })
                if (c.range == TrailRange.DAY) { t = t.copy(date = c.ref ?: LocalDate.now()); recompute() }
                view()
            }
            is TrailCmd.Step -> {
                val today = LocalDate.now()
                val p = TrailRanges.period(t.range, t.ref ?: today, t.first, today, t.weekFrom)
                // 5.1.2 B: a week keeps its first day (the last 7 days step back 7 days at a time)
                TrailRanges.step(p, c.dir, t.first, today)?.let { n -> cmd(TrailCmd.Range(t.range, if (n.has(today)) today else n.from, n.from.takeIf { t.weekFrom != null })) }
            }
            is TrailCmd.Colour -> t = t.copy(colour = c.c)
            is TrailCmd.DeleteRange -> {
                Trails.days(app).filter { !it.isBefore(c.from) && !it.isAfter(c.to) }.forEach { Trails.delete(app, it) }
                // E11: the Wi-Fi place lines of those days too, days with no trail included (off the main thread)
                scope.launch { withContext(Dispatchers.IO) { WifiLog.deleteRange(app, c.from, c.to) }; recompute() }
                synchronized(bases) { bases.keys.removeAll { !it.isBefore(c.from) && !it.isAfter(c.to) } }
                t = t.copy(date = null)
                recompute(); view(); refreshFacts()
            }
            is TrailCmd.Room -> rooms.cmd(c.c)
            is TrailCmd.Fix -> StayFix.fix(app, c.b, { i -> host.hostOpen(i) }, { p -> host.setup(SetupCmd.TurnOn(p)) })
            is TrailCmd.WifiBg -> {
                if (c.on && !Trails.fine(app)) host.hostAskPerms(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                WifiLog.setOn(app, c.on)
                t = t.copy(wifiLog = t.wifiLog.copy(on = c.on, set = true))
                recompute()
            }
        }
        if (c is TrailCmd.Delete) { synchronized(bases) { bases.remove(c.date) }; view(); refreshFacts() }
    }

    /** 5.1 A3 / A4: what stops the trail and the trails' size (read off the main thread). */
    private fun refreshFacts() = scope.launch {
        val (b, n) = withContext(Dispatchers.IO) { StayFix.blocks(app) to StayFix.bytes(app) }
        t = t.copy(blocks = b, bytes = n)
    }

    // ------------------------------------------------------------ 5.1 TRAILS: the range view

    /** Each kept day boiled down once ([DayBase]), keyed by its files' sizes and times, so a year opens fast the second time. */
    private class Cached(val sig: String, val base: DayBase)
    private val bases = HashMap<LocalDate, Cached>()
    private var viewJob: kotlinx.coroutines.Job? = null
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val one = Dispatchers.Default.limitedParallelism(1)

    private fun sig(d: LocalDate, zones: Zones?, hasMin: Boolean): String {
        val f = Trails.file(app, d, "csv"); val s = Trails.file(app, d, "stay"); val m = Trails.file(app, d, "mode")
        return "${f.length()}.${f.lastModified()}.${s.length()}.${m.length()}.${zones?.bounds}.$hasMin"
    }

    /** The day's boiled-down trail (null = nothing kept that day). Runs on [one] only. */
    private fun base(d: LocalDate, zone: ZoneId, zones: Zones?, mins: Map<LocalDate, Minutes>, marks: List<DoingMark>, now: Long): DayBase? {
        val f = Trails.file(app, d, "csv"); val s = Trails.file(app, d, "stay")
        if (!f.exists() && !s.exists()) return null
        val key = sig(d, zones, mins[d] != null)
        synchronized(bases) { bases[d]?.takeIf { it.sig == key }?.let { return it.base } }
        val day = TrailMath.day(d, Trails.pts(app, d), (Trails.modes(app, d) + marks.filter { m -> Instant.ofEpochMilli(m.t).atZone(zone).toLocalDate() == d }).sortedBy { it.t }, mins[d], zone, StayFix.pts(app, d))
        val b = DayBase.of(day, PlaceMath.stays(day, zone, now), zones)
        synchronized(bases) { bases[d] = Cached(key, b) }
        return b
    }

    /** Works out the view of the range on show off the main thread (the newest ask wins). */
    fun view() {
        viewJob?.cancel()
        val u = t
        val zones = host.ui.zones
        viewJob = scope.launch {
            val v = try {
                withContext(one) {
                    val zone = ZoneId.systemDefault()
                    val now = System.currentTimeMillis()
                    val today = LocalDate.now(zone)
                    val kept = Trails.days(app)
                    val first = kept.firstOrNull()
                    val keptSet = kept.toSet()
                    val marks = Doings.load(app)
                    val named = Trails.places(app)
                    val home = named.firstOrNull { it.kind == PlaceKind.HOME }?.let { it.lat to it.lon }
                        ?: u.places.firstOrNull { it.guess == PlaceKind.HOME }?.let { it.lat to it.lon }
                    fun make(p: Period): RangeView {
                        val cmp = TrailRanges.compare(p, today, now, zone)
                        val want = TrailRanges.days(p, today).toSet() + cmp?.first.orEmpty()
                        val lo = (listOf(p.from) + cmp?.first.orEmpty()).min()
                        val mins = host.minutesRange(maxOf(lo, today.minusDays(400)), today)
                        val got = want.filter { it in keptSet }.mapNotNull { base(it, zone, zones, mins, marks, now) }
                        // D20's lit cells before the period, for "new streets" (every kept day before it, cached)
                        val before = HashSet<Long>()
                        for (d in kept) { if (!d.isBefore(p.from)) break; base(d, zone, zones, mins, marks, now)?.let { before += it.cells.keys } }
                        val walkOn = { d: LocalDate -> d in keptSet && base(d, zone, zones, mins, marks, now)?.walk == true }
                        val v = RangeMath.view(p, today, got.filter { p.has(it.date) }, got, cmp, home, before, first, walkOn)
                        // DAY: the day's full line for the taps (time, km so far, heart there)
                        if (p.range != TrailRange.DAY || p.from !in keptSet) return v
                        val d = p.from
                        val full = TrailMath.day(d, Trails.pts(app, d), (Trails.modes(app, d) + marks.filter { m -> Instant.ofEpochMilli(m.t).atZone(zone).toLocalDate() == d }).sortedBy { it.t }, mins[d], zone, StayFix.pts(app, d))
                        return v.withFull(full)
                    }
                    val p = TrailRanges.period(u.range, u.ref ?: today, first, today, u.weekFrom)
                    val v = make(p)
                    kotlinx.coroutines.yield()
                    // 5.1.2 B: Activity's TRAILS card shows the last 7 days ending today
                    val wk = TrailRanges.last7(today)
                    Triple(v, if (v.period == wk) v else make(wk), first)
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
            if (v == null) t = t.copy(viewFailed = true) // 6.0 C-69
            if (v != null) {
                t = t.copy(view = v.first, week = v.second, first = v.third, viewFailed = false)
                rooms.period(v.first.period.from, v.first.period.to)
            }
        }
    }

    private fun loadTrack(start: Long): List<Pt> = try {
        File(app.filesDir, "tracks/$start.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Pt::parse).orEmpty()
    } catch (_: Exception) { emptyList() }

    // ------------------------------------------------------------ every second (from the engine's tick)

    fun second(nowMs: Long) {
        tick++
        val s = host.ui
        // D16: when the band was last linked, and the last place the phone was while linked: from a fix under a minute
        // old only (C-36, critic round 2: GPS runs only on some screens since C-10, and ui.lat stays when it stops), with
        // the fix's own time
        if (s.connected && tick % 30 == 0L) {
            val e = prefs.edit().putLong("bandLast", nowMs)
            val la = s.lat; val lo = s.lon
            val spot = if (la != null && lo != null && BandSpot.fresh(s.fixAgeS)) Triple(nowMs - s.fixAgeS!! * 1000L, la, lo) else null
            spot?.let { e.putString("bandSpot", String.format(Locale.US, "%d,%.6f,%.6f", it.first, it.second, it.third)) }
            e.apply()
            t = t.copy(bandLast = nowMs, bandSpot = spot ?: t.bandSpot)
        }
        if (visible && tick % 15 == 0L && (TrailService.running != t.running || TrailService.running)) { t = t.copy(running = TrailService.running); recompute() }
        if (visible && tick % 60 == 1L) wifi()
        rooms.second(nowMs, visible && host.screenNow() == "places")
        if (visible && t.wxOn && nowMs - wxAt > 3_600_000L) weather()
        if (s.recording) live(s) else if (t.turned || t.ghostGap != null || t.arrow != null) t = t.copy(turned = false, ghostGap = null, arrow = null)
        // D21, also with no recording (Stop tapped counts as none): that clears it
        safe.second(SystemClock.elapsedRealtime(), nowMs, s.trackStart.takeIf { s.recording && !host.stopping }, t.safety, s.track)
        showSafe()
        if (visible && tick % 5 == 0L) showAskOff()
    }

    /** D18 ghost, D25 turn-around: only during a recording. */
    private fun live(s: UiState) {
        val track = s.track
        val metres = s.trackStats?.distanceM ?: 0.0
        // D18
        if (t.ghost != null) {
            if (ghostPts.isEmpty()) ghostPts = loadTrack(t.ghost!!)
            val gap = Ghost.compare(ghostPts, metres, s.recordS.toDouble(), s.bpm)
            if (gap != t.ghostGap) t = t.copy(ghostGap = gap)
        }
        // D25
        val turn = t.turn
        if (turn.on) {
            val arrow = Turn.arrow(track)
            if (!t.turned && Turn.half(turn, s.recordS, metres)) {
                t = t.copy(turned = true, arrow = arrow)
                Nudges.nudge(app, "Half-way: turn around", "The arrow on PLACES points back to the start.", open = TrailService.OPEN)
            } else if (t.turned && arrow != t.arrow) t = t.copy(arrow = arrow)
        }
    }

    /** The one safety text ([Safety.hand]): true = handed to Android. */
    @SuppressLint("MissingPermission")
    private fun sendSms(number: String, text: String): Boolean =
        Safety.hand(app.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED, { title, line -> Nudges.safety(app, title, line) }) {
            val sm = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            sm.sendTextMessage(number, null, text, null, null)
        }

    // ------------------------------------------------------------ D8 satellites

    @SuppressLint("MissingPermission")
    private fun startSky() {
        if (gnss != null || !Trails.fine(app) || Build.VERSION.SDK_INT < 24) return
        val cb = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(st: GnssStatus) {
                val sats = (0 until st.satelliteCount).map { k -> Sat(st.getConstellationType(k), st.getSvid(k), st.getAzimuthDegrees(k), st.getElevationDegrees(k), st.getCn0DbHz(k), st.usedInFix(k)) }
                t = t.copy(sats = sats, acc = host.ui.accuracyM)
            }
        }
        try {
            (app.getSystemService(Context.LOCATION_SERVICE) as LocationManager).registerGnssStatusCallback(cb, Handler(Looper.getMainLooper()))
            gnss = cb
        } catch (_: Exception) {}
    }

    private fun stopSky() {
        gnss?.let { try { (app.getSystemService(Context.LOCATION_SERVICE) as LocationManager).unregisterGnssStatusCallback(it) } catch (_: Exception) {} }
        gnss = null
    }

    // ------------------------------------------------------------ D16 find the band

    @SuppressLint("MissingPermission")
    private fun find(on: Boolean) {
        val bt = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        val scanner = try { bt?.bluetoothLeScanner } catch (_: Exception) { null }
        scanCb?.let { try { scanner?.stopScan(it) } catch (_: Exception) {}; Pwr.off(app, PwrPart.SCAN_FIND) }
        scanCb = null
        if (!on) { t = t.copy(finding = false, rssi = null); return }
        val addr = app.getSharedPreferences("airlive", Context.MODE_PRIVATE).getString("band", null)
        if (addr == null || scanner == null || (Build.VERSION.SDK_INT >= 31 && app.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED)) {
            t = t.copy(finding = false)
            return
        }
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) { t = t.copy(rssi = r.rssi) }
        }
        try {
            scanner.startScan(listOf(ScanFilter.Builder().setDeviceAddress(addr).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            Pwr.on(app, PwrPart.SCAN_FIND) // once it started (find(false) logs the off)
            scanCb = cb
            t = t.copy(finding = true, rssi = null)
            scope.launch { kotlinx.coroutines.delay(120_000); if (scanCb === cb) find(false) }
        } catch (_: Exception) {
            t = t.copy(finding = false)
        }
    }

    // ------------------------------------------------------------ E11 Wi-Fi as a place

    /**
     * Each minute while TRAILS is open: the place of the connected Wi-Fi (learned while GPS is near a named place), written
     * to the Wi-Fi place log (5.2 B4) like the background look. Off the main thread (the log and the map go through SafeIo).
     */
    @SuppressLint("MissingPermission")
    private fun wifi() {
        if (!Trails.fine(app)) return
        val s = host.ui
        val here = if (s.lat != null && s.lon != null) PlaceMath.near(s.lat, s.lon, t.named) else null
        val named = t.named
        scope.launch {
            val name = withContext(Dispatchers.IO) {
                try {
                    val id = try {
                        @Suppress("DEPRECATION") (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo?.bssid
                    } catch (_: Exception) { null }
                    val h = id?.takeIf { it != WifiMath.HIDDEN }?.let(WifiMath::hash)
                    var known = WifiLog.map(app)
                    if (h != null && here != null && known[h] != here.id) {
                        known = known + (h to here.id)
                        SafeIo.writeAtomic(WifiLog.mapFile(app), WifiMath.mapText(known).toByteArray())
                    }
                    // the line (a leave too: no Wi-Fi, or one of no named place)
                    WifiLog.check(app, fg = true)
                    if (h == null) return@withContext null
                    val pid = here?.id ?: known[h]
                    named.firstOrNull { it.id == pid }?.name
                } catch (_: Exception) { null }
            }
            if (t.wifiPlace != name) t = t.copy(wifiPlace = name)
        }
    }

    // ------------------------------------------------------------ D14 weather, D11 towns, D17 export

    private fun weather() {
        val s = host.ui
        val lat = s.lat ?: return
        val lon = s.lon ?: return
        wxAt = System.currentTimeMillis()
        scope.launch {
            val wx = withContext(Dispatchers.IO) {
                fun get(u: String): String? = try {
                    // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
                    if (!NetGate.note("Weather", u, "GET", "User-Agent header: AirLive")) null else (URL(u).openConnection() as HttpURLConnection).run {
                        connectTimeout = 8_000; readTimeout = 8_000
                        setRequestProperty("User-Agent", "AirLive")
                        if (responseCode == 200) inputStream.bufferedReader().readText() else null
                    }
                } catch (_: Exception) { null }
                Weather.parse(System.currentTimeMillis(), get(Weather.url(lat, lon)), get(Weather.airUrl(lat, lon)))?.also { w ->
                    try { File(app.filesDir, "weather.csv").zAppend(w.line() + "\n") } catch (_: Exception) {}
                }
            }
            if (wx != null) { t = t.copy(wx = wx); recompute() }
        }
    }

    private fun towns(d: LocalDate) {
        val day = t.day?.takeIf { it.date == d } ?: return
        scope.launch {
            val names = withContext(Dispatchers.IO) {
                if (!Geocoder.isPresent()) return@withContext null
                val g = Geocoder(app, Locale.getDefault())
                val out = LinkedHashSet<String>()
                var acc = 0.0
                var last: Pt? = null
                for (p in day.pts) {
                    val l = last
                    if (l != null) acc += TrackMath.dist(l, p)
                    if (l == null || acc >= 5_000) {
                        acc = 0.0
                        // 4.14 Z3 / Z4: Android's geocoder sends the place on (Google Play services on most phones): ledger first, none in the zero-network build
                        if (NetGate.note("Place names", "geocoder://android/getFromLocation?lat=${Weather.round(p.lat)}&lon=${Weather.round(p.lon)}", "LOOKUP",
                                "your place rounded to about 1 km, asked through Android's geocoder (on most phones Google Play services sends it)")) try {
                            @Suppress("DEPRECATION")
                            val a = g.getFromLocation(Weather.round(p.lat).toDouble(), Weather.round(p.lon).toDouble(), 1)?.firstOrNull()
                            (a?.locality ?: a?.subAdminArea)?.let { out += it }
                        } catch (_: Exception) {}
                    }
                    last = p
                }
                out.toList().also { try { File(app.filesDir, "towns.csv").zAppend("${dayKey(d)}|${it.joinToString(";") { n -> n.replace("|", " ").replace(";", " ") }}\n") } catch (_: Exception) {} }
            }
            if (names != null) recompute()
        }
    }

    private fun export(d: LocalDate) {
        val day = t.day?.takeIf { it.date == d } ?: return
        try {
            val dir = AppFiles.share(app) // C-7: private; deleted after the share sheet closes
            val f = File(dir, "air-live-${dayKey(d)}.gpx")
            f.writeText(TrailMath.gpx(day.pts, "Air Live ${dayKey(d)}"))
            val uri: Uri = AppFiles.uri(app, f)
            val send = Intent(Intent.ACTION_SEND).setType("application/gpx+xml").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            host.hostOpen(Intent.createChooser(send, "Send ${f.name}"))
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------ the cards, worked out off the main thread

    fun recompute() {
        if (busy) { again = true; return }
        busy = true
        scope.launch {
            do {
                again = false
                val ui0 = t
                val sessions = host.ui.sessions
                // 4.15.2: the recording running now (D9 leaves its time to it)
                val running = host.ui.let { if (it.recording) it.trackStart else null }
                val zone = ZoneId.systemDefault()
                val r = try { withContext(Dispatchers.Default) { work(ui0, sessions, zone, running) } } catch (_: Exception) { null }
                if (r != null) {
                    t = r.first.keeping(t).copy(running = TrailService.running)
                    host.addSessions(r.second)
                }
            } while (again)
            busy = false
            // 5.1: the range on show and this week follow the new trail (each kept day is worked out once, then cached)
            view()
        }
    }

    private fun work(u: TrailUi, sessions: List<SessionMeta>, zone: ZoneId, running: Long? = null): Pair<TrailUi, List<SessionMeta>> {
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val all = Trails.days(app).filter { !it.isBefore(today.minusDays(60)) }
        val mins = host.minutesRange(today.minusDays(60), today)
        val recs = host.dayRecs().associateBy { it.date }
        fun hrAt(t: Long): Int? { val z = Instant.ofEpochMilli(t).atZone(zone); return mins[z.toLocalDate()]?.hr?.getOrNull(z.hour * 60 + z.minute)?.takeIf { it > 0 } }
        fun stepsAt(t: Long): Int? { val z = Instant.ofEpochMilli(t).atZone(zone); return mins[z.toLocalDate()]?.steps?.getOrNull(z.hour * 60 + z.minute) }
        val marks = Doings.load(app)
        val days = all.map { d -> TrailMath.day(d, Trails.pts(app, d), (Trails.modes(app, d) + marks.filter { m -> Instant.ofEpochMilli(m.t).atZone(zone).toLocalDate() == d }).sortedBy { it.t }, mins[d], zone, StayFix.pts(app, d)) }
        val sel = u.date?.let { d -> days.firstOrNull { it.date == d } } ?: days.lastOrNull()
        val named = Trails.places(app)
        val stays = days.flatMap { PlaceMath.stays(it, zone, now) }
        // 5.2 B4 (E11): days with no trail are placed by the Wi-Fi place log (your places' time, the calm at the door)
        val wlog = WifiLog.read(app)
        val visits = WifiMath.visits(wlog, now)
        val trailSet = all.toSet()
        val wifiDays = WifiMath.dates(wlog, zone).filter { it !in trailSet && !it.isBefore(today.minusDays(60)) }
            .associateWith { WifiMath.stays(visits, named, it, zone) }.filterValues { it.isNotEmpty() }
        val wifiStays = wifiDays.values.flatten().map { it.copy(to = minOf(it.to, now)) }.filter { it.to > it.from }
        val placeStays = stays + wifiStays
        val rest = recs.values.mapNotNull { it.rest }.takeIf { it.isNotEmpty() }?.sorted()?.let { it[it.size / 2].toInt() }
        var places = PlaceMath.places(placeStays, named, zone, ::hrAt, ::stepsAt)
        if (rest != null) places = places.map { p ->
            val arrivals = placeStays.filter { TrackMath.dist(it.lat, it.lon, p.lat, p.lon) <= PlaceMath.R && it.minutes >= 30 && it.from > Instant.ofEpochMilli(it.from).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli() + 60_000 }
            val st = arrivals.mapNotNull { PlaceMath.settle(it.from, rest, ::hrAt) }
            p.copy(calmMin = st.takeIf { it.size >= 2 }?.average())
        }
        // D9: workouts that started themselves, saved like a recording (once); 4.15.2: never over a recording already
        // saved (one that Record by itself or you started) or the one running
        val autos = days.flatMap { d -> AutoWorkout.of(d).map { l -> d to l } }
        val newSessions = ArrayList<SessionMeta>()
        if (u.cfg.autoWorkouts) for ((d, l) in autos) {
            if (AutoRecMachine.overlaps(sessions, l.start, l.end, running) || l.end > now - 10 * 60_000L) continue
            val pts = d.legPts(l)
            val dir = File(app.filesDir, "tracks").apply { mkdirs() }
            val f = File(dir, "${l.start}.csv")
            if (f.exists()) continue
            try {
                f.zWrite(pts.joinToString("") { it.line() + "\n" })
                val meta = SessionMeta(l.start, l.end, l.metres, pts.size)
                File(dir, "index.csv").zAppend(meta.line() + "\n")
                newSessions += meta
            } catch (_: Exception) {}
        }
        // round 5 P-81: one run, one record: an auto workout over a band workout or a recording is not listed again
        val bandWs = host.ui.let { u -> u.history?.workouts.orEmpty() + u.insight?.workouts?.items?.map { it.w }.orEmpty() }
        val autoRuns = AutoWorkout.shown(days, sessions, running, bandWs) // round 6 P-81: the one filter, the samples' too
        // D11
        val towns = try { File(app.filesDir, "towns.csv").takeIf { it.exists() }?.zLines()?.mapNotNull { l -> l.split('|').takeIf { it.size == 2 }?.let { runCatching { LocalDate.parse(it[0]) }.getOrNull()?.to(it[1].split(';').filter { n -> n.isNotBlank() }) } }?.toMap().orEmpty() } catch (_: Exception) { emptyMap() }
        val travel = days.takeLast(14).map { d -> TravelDay(d.date, (d.km[Doing.WALK] ?: 0.0) + (d.km[Doing.RUN] ?: 0.0), d.km[Doing.BIKE] ?: 0.0, d.km[Doing.VEHICLE] ?: 0.0, towns[d.date]) }
        // D12 on the selected day's longest leg
        val longest = sel?.legs?.filter { it.mode != Doing.VEHICLE }?.maxByOrNull { it.metres }
        val hp = sel?.let { Trails.hpa(app, it.date) }.orEmpty()
        val profile = if (sel != null && longest != null) Height.profile(sel.legPts(longest), hp) else emptyList()
        // D13
        val sun = days.takeLast(14).map { d ->
            val p = d.pts.firstOrNull()
            val rs = p?.let { Sun.times(d.date, it.lat, it.lon, zone) }
            SunDay(d.date, rs?.first, rs?.second, rs?.let { Sun.outdoorMinutes(d, it.first, it.second) } ?: 0, recs[d.date.plusDays(1)]?.night?.asleep)
        }
        val sunPairs = sun.filter { it.sleep != null && it.rise != null }
        // D14
        val wx = try { File(app.filesDir, "weather.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Wx::parse).orEmpty() } catch (_: Exception) { emptyList() }
        val wxDays = wx.groupBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }.map { (d, w) -> d to w.last() }.sortedBy { it.first }.takeLast(14)
        // D5, D20
        val allPts = days.flatMap { it.pts }
        val heat = Grid.heat(allPts, stays, ::hrAt)
        val home = named.firstOrNull { it.kind == PlaceKind.HOME }?.let { it.lat to it.lon } ?: places.firstOrNull { it.guess == PlaceKind.HOME }?.let { it.lat to it.lon }
            ?: allPts.firstOrNull()?.let { it.lat to it.lon }
        val foot = days.flatMap { d -> d.legs.filter { it.mode != Doing.VEHICLE }.flatMap { d.legPts(it) } }
        val fog = home?.let { Grid.fog(foot, it.first, it.second) }
        val fogPts = fog?.let { (_, _) -> foot.filter { p -> TrackMath.dist(home.first, home.second, p.lat, p.lon) <= 2_000 } }.orEmpty()
        // D19 and its buzz for a new best
        val runs = days.flatMap { d -> d.legs.filter { it.mode != Doing.VEHICLE && it.metres >= 400 }.map { d.legPts(it) } }
        val segs = Segments.find(runs)
        val announced = prefs.getLong("segBest", 0)
        segs.filter { it.newBest && it.last.first > announced }.maxByOrNull { it.last.first }?.let { s ->
            prefs.edit().putLong("segBest", s.last.first).apply()
            Nudges.nudge(app, "New best on a stretch you repeat", "${(s.metres / 1000).let { String.format(Locale.US, "%.1f", it) }} km in ${TrackMath.clock(s.best.toLong())}.", open = TrailService.OPEN)
        }
        val gps = sel?.legs?.sumOf { it.secs }?.div(60)?.toInt() ?: 0
        return u.copy(
            allowed = Trails.fine(app), bgAllowed = Trails.background(app), date = sel?.date, day = sel, days = days.associate { it.date to it.totalKm },
            gpsMin = gps, places = places, named = named, commutes = PlaceMath.commutes(days, named, zone, now), heat = heat, autos = autoRuns,
            travel = travel, profile = profile, baro = hp.isNotEmpty(), sun = sun,
            sunR = pearson(sunPairs.map { it.outdoor.toDouble() }, sunPairs.map { it.sleep!!.toDouble() }),
            wx = wx.lastOrNull(), wxDays = wxDays, segments = segs, fog = fogPts.map { it.lat to it.lon }, fogShare = fog?.second, fogCentre = home,
            wifiLog = WifiLog.ui(app, wlog, visits, wifiDays.size, wifiStays.sumOf { it.minutes }, named, now),
        ) to newSessions
    }
}

/**
 * D16 find my band (critic C-36, round 2): the Find my band line. Before, the spot was written every 30 s while linked
 * from the screen's last position with no age check, and "N m from here" came from the same stale position: GPS runs
 * only while recording or on the map, places and sensor screens since C-10, and ui.lat stays when it stops, so a band
 * lost in the afternoon read "0 m from here" at the morning's place.
 */
object BandSpot {
    /** A fix this many seconds old or newer is where the phone is now. */
    const val FRESH_S = 60
    /** The spot's own time is named when it is this much older than the last link. */
    const val OLDER_MS = 2 * 60_000L

    fun fresh(fixAgeS: Int?): Boolean = fixAgeS != null && fixAgeS in 0..FRESH_S

    /**
     * "Last linked <day> at <time>", then the last place known with the band (with its own time when older than the
     * link) and how far it is from [here] (only from a fresh fix: null otherwise). Null when the band was never linked.
     */
    fun line(lastLinked: Long?, spot: Triple<Long, Double, Double>?, here: Pair<Double, Double>?, zone: ZoneId): String? {
        val last = maxOf(lastLinked ?: 0L, spot?.first ?: 0L).takeIf { it > 0 } ?: return null
        fun whenOf(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).let { "${Fmt.date(it.toLocalDate())} at ${Fmt.clock(it.toLocalTime())}" }
        val b = StringBuilder("Last linked ${whenOf(last)}")
        if (spot != null) {
            if (last - spot.first > OLDER_MS) {
                val sameDay = Instant.ofEpochMilli(last).atZone(zone).toLocalDate() == Instant.ofEpochMilli(spot.first).atZone(zone).toLocalDate()
                b.append(". Last place known with it: " + if (sameDay) Fmt.clock(Instant.ofEpochMilli(spot.first).atZone(zone).toLocalTime()) else whenOf(spot.first))
            }
            here?.let { (la, lo) -> b.append(" · ${Fmt.dist(TrackMath.dist(spot.second, spot.third, la, lo))} from here") }
        }
        return "$b."
    }
}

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
import android.content.Context
import android.content.Intent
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
import android.telephony.SmsManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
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
    val turn: TurnCfg = TurnCfg(),
    val turned: Boolean = false,
    val arrow: Double? = null,
    val wifiPlace: String? = null,
    val hasSms: Boolean = true,
)

data class AutoRun(val date: LocalDate, val start: Long, val end: Long, val mode: Doing, val metres: Double, val avgBpm: Int?, val flatPace: Double?)
data class TravelDay(val date: LocalDate, val foot: Double, val bike: Double, val vehicle: Double, val towns: List<String>?)
data class SunDay(val date: LocalDate, val rise: Long?, val set: Long?, val outdoor: Int, val sleep: Int?)

sealed interface TrailCmd {
    data object Toggle : TrailCmd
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
}

object Trails {
    fun dir(ctx: Context) = File(ctx.filesDir, "trails").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("trail", Context.MODE_PRIVATE)
    fun cfg(ctx: Context) = TrailCfg.parse(prefs(ctx).getString("cfg", null))
    fun setCfg(ctx: Context, c: TrailCfg) = prefs(ctx).edit().putString("cfg", c.line()).apply()

    fun fine(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    fun background(ctx: Context) = Build.VERSION.SDK_INT < 29 || ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** From the activity changes: moving starts the day's trail, still lets it stop. */
    fun onDoing(ctx: Context, marks: List<DoingMark>) {
        val last = marks.maxByOrNull { it.t } ?: return
        val c = cfg(ctx)
        if (!c.on || System.currentTimeMillis() < c.pausedUntil || !fine(ctx)) return
        val moving = last.what != Doing.STILL
        val i = Intent(ctx, TrailService::class.java).setAction(if (moving) TrailService.MOVE else TrailService.STILL).putExtra("mode", last.what.name)
        try {
            if (moving) {
                // from the background Android 10+ needs "Allow all the time"; with the app open, "while using" is enough
                if (background(ctx) || Engine.peek()?.isVisible() == true) ContextCompat.startForegroundService(ctx, i)
            } else if (TrailService.running) ctx.startService(i)
        } catch (_: Exception) {
            // Android refused the start (for example a missing permission): the trail waits for the next change
        }
    }

    /** After a restart nothing records until the next activity change (Activity Recognition is re-armed there). */
    fun onBoot(ctx: Context) { TrailService.running = false }

    fun file(ctx: Context, d: LocalDate, ext: String) = File(dir(ctx), "${dayKey(d)}.$ext")

    fun days(ctx: Context): List<LocalDate> = dir(ctx).list()?.filter { it.endsWith(".csv") }?.mapNotNull { runCatching { LocalDate.parse(it.removeSuffix(".csv")) }.getOrNull() }?.sorted().orEmpty()

    fun pts(ctx: Context, d: LocalDate): List<Pt> = try { file(ctx, d, "csv").takeIf { it.exists() }?.readLines()?.mapNotNull(Pt::parse).orEmpty() } catch (_: Exception) { emptyList() }
    fun modes(ctx: Context, d: LocalDate): List<DoingMark> = try { file(ctx, d, "mode").takeIf { it.exists() }?.readLines()?.mapNotNull(DoingMark::parse).orEmpty() } catch (_: Exception) { emptyList() }
    fun hpa(ctx: Context, d: LocalDate): List<Pair<Long, Float>> = try {
        file(ctx, d, "hpa").takeIf { it.exists() }?.readLines()?.mapNotNull { l -> l.split(',').takeIf { it.size == 2 }?.let { p -> p[0].toLongOrNull()?.let { t -> p[1].toFloatOrNull()?.let { t to it } } } }.orEmpty()
    } catch (_: Exception) { emptyList() }

    fun delete(ctx: Context, d: LocalDate) { listOf("csv", "mode", "hpa").forEach { file(ctx, d, it).delete() } }

    fun places(ctx: Context): List<Place> = try { File(ctx.filesDir, "places.csv").takeIf { it.exists() }?.readLines()?.mapNotNull(Place::parse).orEmpty() } catch (_: Exception) { emptyList() }
    fun savePlaces(ctx: Context, p: List<Place>) = try { File(ctx.filesDir, "places.csv").writeText(p.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val now = System.currentTimeMillis()
        when (intent?.action) {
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
                return START_NOT_STICKY
            }
        }
        val m = intent?.getStringExtra("mode")?.let { runCatching { Doing.valueOf(it) }.getOrNull() } ?: Doing.WALK
        val cfg = Trails.cfg(this)
        if (!cfg.on || now < cfg.pausedUntil || !Trails.fine(this)) { finish(); return START_NOT_STICKY }
        if (!started) {
            try {
                ServiceCompat.startForeground(this, ID, note(), RecordPlan.LOCATION)
            } catch (_: Exception) {
                stopSelf()
                return START_NOT_STICKY
            }
            started = true
            running = true
            movedAt = now
            startBaro()
        }
        stillAt = 0
        if (m != mode) {
            mode = m
            mark(m, now)
            listen()
        }
        main.removeCallbacks(check)
        main.postDelayed(check, 60_000L)
        return START_NOT_STICKY
    }

    private fun mark(d: Doing, t: Long) {
        try { Trails.file(this, LocalDate.now(), "mode").appendText(DoingMark(t, d, 'g').line() + "\n") } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission") // checked in onStartCommand
    private fun listen() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        try {
            lm.removeUpdates(fixes)
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, TrailMath.intervalMs(mode), 0f, fixes, Looper.getMainLooper())
        } catch (_: Exception) {}
    }

    // All four methods spelled out: on Android 10 and older they are abstract.
    private val fixes = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            val now = System.currentTimeMillis()
            val p = Pt(
                now, loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else 99f, if (loc.hasAltitude()) loc.altitude else null,
                if (loc.hasSpeed()) loc.speed else null, Engine.peek()?.freshBpm(),
            )
            if (!TrailMath.keep(last, p, mode?.takeIf { it != Doing.STILL })) return
            last = p
            try { Trails.file(this@TrailService, LocalDate.now(), "csv").appendText(p.line() + "\n") } catch (_: Exception) {}
            val a = anchor
            if (a == null || TrackMath.dist(a, p) > 40) { anchor = p; movedAt = now }
        }

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    /** Stops after 2 minutes still (activity recognition) or 5 minutes without moving 40 m (no change came). */
    private val check = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val cfg = Trails.cfg(this@TrailService)
            if (!cfg.on || now < cfg.pausedUntil) return finish()
            if ((stillAt > 0 && now - stillAt >= 2 * 60_000L) || now - movedAt >= 5 * 60_000L) {
                arrived()
                return finish()
            }
            main.postDelayed(this, 60_000L)
        }
    }

    /** D15: arriving at the gym, or home in the evening: a tap opens what fits (nothing starts by itself). */
    private fun arrived() {
        val p = last ?: return
        val pl = PlaceMath.near(p.lat, p.lon, Trails.places(this)) ?: return
        val hour = Instant.ofEpochMilli(p.t).atZone(ZoneId.systemDefault()).hour
        when {
            pl.kind == PlaceKind.GYM -> Nudges.nudge(this, "At the gym", "Tap to open Air Live's map and record.", open = Nudges.OPEN_MAP)
            pl.kind == PlaceKind.HOME && (hour >= 20 || hour < 3) -> Nudges.nudge(this, "Home for the night", "Tap to start the bedroom check on the PHONE page.", open = Nudges.OPEN_PHONE)
        }
    }

    private val baro = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val now = System.currentTimeMillis()
            lastHpa = e.values[0]
            if (now - hpaAt < 5_000) return
            hpaAt = now
            try { Trails.file(this@TrailService, LocalDate.now(), "hpa").appendText("$now,${String.format(Locale.US, "%.2f", e.values[0])}\n") } catch (_: Exception) {}
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun startBaro() {
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { sm.registerListener(baro, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    private fun finish() {
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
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

    override fun onDestroy() {
        main.removeCallbacks(check)
        try { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(fixes) } catch (_: Exception) {}
        try { (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(baro) } catch (_: Exception) {}
        running = false
        Engine.peek()?.trails?.reload()
        super.onDestroy()
    }

    companion object {
        const val ID = 3204
        const val CHANNEL = "trail"
        const val OPEN = "app.small.airlive.TRAIL"
        const val MOVE = "app.small.airlive.MOVE"
        const val STILL = "app.small.airlive.STILL"
        const val PAUSE = "app.small.airlive.PAUSE"
        @Volatile var running = false
    }
}

/** 3.2 D26 + D5-D25 inside [Engine]: loads the trails, works the cards out off the main thread, runs the live parts. */
class TrailCtl(private val app: Context, private val host: Engine) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = app.getSharedPreferences("trail", Context.MODE_PRIVATE)
    private var visible = false
    private var tick = 0L
    private var ghostPts: List<Pt> = emptyList()
    private var stillSince: Long? = null
    private var lastMoveP: Pt? = null
    private var gnss: GnssStatus.Callback? = null
    private var scanCb: ScanCallback? = null
    private var busy = false
    private var again = false
    private var wxAt = 0L

    private var t: TrailUi
        get() = host.ui.trail
        set(v) = host.setTrail(v)

    fun load(): TrailUi = TrailUi(
        cfg = Trails.cfg(app), allowed = Trails.fine(app), bgAllowed = Trails.background(app), running = TrailService.running,
        wxOn = prefs.getBoolean("wx", false), safety = SafetyCfg.parse(prefs.getString("safety", null)), turn = TurnCfg.parse(prefs.getString("turn", null)),
        ghost = prefs.getLong("ghost", 0).takeIf { it > 0 }, named = Trails.places(app),
        bandSpot = prefs.getString("bandSpot", null)?.split(',')?.takeIf { it.size == 3 }?.let { p -> Triple(p[0].toLong(), p[1].toDouble(), p[2].toDouble()) },
        hasSms = app.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
    )

    /** The service started or stopped, or the settings changed outside the page. */
    fun reload() = scope.launch { t = t.copy(cfg = Trails.cfg(app), running = TrailService.running); recompute() }

    fun onVisible(v: Boolean) {
        visible = v
        if (v) {
            t = t.copy(allowed = Trails.fine(app), bgAllowed = Trails.background(app), running = TrailService.running)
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
                // already moving when it is switched on: start now (the app is on screen)
                if (on) host.ui.marks.lastOrNull()?.takeIf { it.what != Doing.STILL }?.let { Trails.onDoing(app, listOf(it)) }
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
            }
            is TrailCmd.Day -> { t = t.copy(date = c.date); recompute() }
            is TrailCmd.Delete -> {
                Trails.delete(app, c.date)
                t = t.copy(date = null)
                recompute()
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
                if (c.cfg.on && !t.safety.on) host.hostAskPerms(arrayOf(Manifest.permission.SEND_SMS))
                t = t.copy(safety = c.cfg)
            }
            TrailCmd.SafeOk -> { stillSince = now; t = t.copy(askAt = 0) }
            is TrailCmd.SetTurn -> { prefs.edit().putString("turn", c.cfg.line()).apply(); t = t.copy(turn = c.cfg, turned = false) }
            is TrailCmd.Export -> export(c.date)
        }
    }

    private fun loadTrack(start: Long): List<Pt> = try {
        File(app.filesDir, "tracks/$start.csv").takeIf { it.exists() }?.readLines()?.mapNotNull(Pt::parse).orEmpty()
    } catch (_: Exception) { emptyList() }

    // ------------------------------------------------------------ every second (from the engine's tick)

    fun second(nowMs: Long) {
        tick++
        val s = host.ui
        // D16: the last place the phone was linked to the band
        if (s.connected && s.lat != null && s.lon != null && tick % 30 == 0L) {
            prefs.edit().putString("bandSpot", String.format(Locale.US, "%d,%.6f,%.6f", nowMs, s.lat, s.lon)).apply()
            t = t.copy(bandSpot = Triple(nowMs, s.lat, s.lon))
        }
        if (visible && tick % 15 == 0L && (TrailService.running != t.running || TrailService.running)) { t = t.copy(running = TrailService.running); recompute() }
        if (visible && tick % 60 == 1L) wifi()
        if (visible && t.wxOn && nowMs - wxAt > 3_600_000L) weather()
        if (s.recording) live(nowMs, s) else if (t.askAt != 0L || t.turned || t.ghostGap != null || t.arrow != null) {
            stillSince = null
            t = t.copy(askAt = 0, sent = false, turned = false, ghostGap = null, arrow = null)
        }
    }

    /** D18 ghost, D21 safety, D25 turn-around: only during a recording. */
    private fun live(now: Long, s: UiState) {
        val track = s.track
        val here = track.lastOrNull()
        val lm = lastMoveP
        if (here != null && (lm == null || TrackMath.dist(lm, here) > 25)) { lastMoveP = here; stillSince = now }
        if (stillSince == null) stillSince = now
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
        // D21
        when (Safety.step(t.safety, s.recording, stillSince, now, t.askAt, t.sent)) {
            Safety.Step.ASK -> {
                t = t.copy(askAt = now)
                Nudges.nudge(app, "OK?", "No movement for ${t.safety.minutes} minutes. Open Air Live and tap I'm OK within a minute, or one text goes to your contact.", open = TrailService.OPEN)
            }
            Safety.Step.SEND -> {
                t = t.copy(sent = true, askAt = 0)
                sendSms(t.safety.number, Safety.text(s.lat ?: here?.lat, s.lon ?: here?.lon))
            }
            Safety.Step.NONE -> {}
        }
        if (t.askAt != 0L) {
            val left = (Safety.COUNTDOWN_S - ((now - t.askAt) / 1000).toInt()).coerceAtLeast(0)
            if (left != t.askLeft) t = t.copy(askLeft = left)
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendSms(number: String, text: String) {
        if (app.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Nudges.nudge(app, "Safety text not sent", "Air Live may not send texts: allow SMS for it on the PLACES page.", open = TrailService.OPEN)
            return
        }
        try {
            val sm = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
            sm.sendTextMessage(number, null, text, null, null)
            Nudges.nudge(app, "Safety text sent", "One text with your last place went to your contact.", open = TrailService.OPEN)
        } catch (e: Exception) {
            Nudges.nudge(app, "Safety text failed", e.javaClass.simpleName, open = TrailService.OPEN)
        }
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
        scanCb?.let { try { scanner?.stopScan(it) } catch (_: Exception) {} }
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
            scanCb = cb
            t = t.copy(finding = true, rssi = null)
            scope.launch { kotlinx.coroutines.delay(120_000); if (scanCb === cb) find(false) }
        } catch (_: Exception) {
            t = t.copy(finding = false)
        }
    }

    // ------------------------------------------------------------ E11 Wi-Fi as a place

    @SuppressLint("MissingPermission")
    private fun wifi() {
        if (!Trails.fine(app)) return
        val id = try {
            @Suppress("DEPRECATION") (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo?.bssid
        } catch (_: Exception) { null }
        if (id == null || id == "02:00:00:00:00:00") { if (t.wifiPlace != null) t = t.copy(wifiPlace = null); return }
        val h = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
        val f = File(app.filesDir, "wifi.csv")
        val known = try { if (f.exists()) f.readLines().mapNotNull { l -> l.split(',').takeIf { it.size == 2 }?.let { it[0] to it[1].toIntOrNull() } }.toMap() else emptyMap() } catch (_: Exception) { emptyMap() }
        val s = host.ui
        val here = if (s.lat != null && s.lon != null) PlaceMath.near(s.lat, s.lon, t.named) else null
        if (here != null && known[h] != here.id) try { f.writeText((known + (h to here.id)).entries.joinToString("") { "${it.key},${it.value}\n" }) } catch (_: Exception) {}
        val pid = here?.id ?: known[h]
        t = t.copy(wifiPlace = t.named.firstOrNull { it.id == pid }?.name)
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
                    (URL(u).openConnection() as HttpURLConnection).run {
                        connectTimeout = 8_000; readTimeout = 8_000
                        setRequestProperty("User-Agent", "AirLive")
                        if (responseCode == 200) inputStream.bufferedReader().readText() else null
                    }
                } catch (_: Exception) { null }
                Weather.parse(System.currentTimeMillis(), get(Weather.url(lat, lon)), get(Weather.airUrl(lat, lon)))?.also { w ->
                    try { File(app.filesDir, "weather.csv").appendText(w.line() + "\n") } catch (_: Exception) {}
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
                        try {
                            @Suppress("DEPRECATION")
                            val a = g.getFromLocation(Weather.round(p.lat).toDouble(), Weather.round(p.lon).toDouble(), 1)?.firstOrNull()
                            (a?.locality ?: a?.subAdminArea)?.let { out += it }
                        } catch (_: Exception) {}
                    }
                    last = p
                }
                out.toList().also { try { File(app.filesDir, "towns.csv").appendText("${dayKey(d)}|${it.joinToString(";") { n -> n.replace("|", " ").replace(";", " ") }}\n") } catch (_: Exception) {} }
            }
            if (names != null) recompute()
        }
    }

    private fun export(d: LocalDate) {
        val day = t.day?.takeIf { it.date == d } ?: return
        try {
            val dir = app.getExternalFilesDir(null) ?: return
            val f = File(dir, "air-live-${dayKey(d)}.gpx")
            f.writeText(TrailMath.gpx(day.pts, "Air Live ${dayKey(d)}"))
            val uri: Uri = FileProvider.getUriForFile(app, "app.small.airlive.files", f)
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
                val zone = ZoneId.systemDefault()
                val r = try { withContext(Dispatchers.Default) { work(ui0, sessions, zone) } } catch (_: Exception) { null }
                if (r != null) {
                    t = r.first.copy(cfg = t.cfg, running = TrailService.running, sats = t.sats, rssi = t.rssi, finding = t.finding, askAt = t.askAt, askLeft = t.askLeft, sent = t.sent, turned = t.turned, arrow = t.arrow, ghostGap = t.ghostGap, wifiPlace = t.wifiPlace)
                    host.addSessions(r.second)
                }
            } while (again)
            busy = false
        }
    }

    private fun work(u: TrailUi, sessions: List<SessionMeta>, zone: ZoneId): Pair<TrailUi, List<SessionMeta>> {
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val all = Trails.days(app).filter { !it.isBefore(today.minusDays(60)) }
        val mins = host.minutesRange(today.minusDays(60), today)
        val recs = host.dayRecs().associateBy { it.date }
        fun hrAt(t: Long): Int? { val z = Instant.ofEpochMilli(t).atZone(zone); return mins[z.toLocalDate()]?.hr?.getOrNull(z.hour * 60 + z.minute)?.takeIf { it > 0 } }
        fun stepsAt(t: Long): Int? { val z = Instant.ofEpochMilli(t).atZone(zone); return mins[z.toLocalDate()]?.steps?.getOrNull(z.hour * 60 + z.minute) }
        val marks = Doings.load(app)
        val days = all.map { d -> TrailMath.day(d, Trails.pts(app, d), (Trails.modes(app, d) + marks.filter { m -> Instant.ofEpochMilli(m.t).atZone(zone).toLocalDate() == d }).sortedBy { it.t }, mins[d], zone) }
        val sel = u.date?.let { d -> days.firstOrNull { it.date == d } } ?: days.lastOrNull()
        val named = Trails.places(app)
        val stays = days.flatMap { PlaceMath.stays(it, zone, now) }
        val rest = recs.values.mapNotNull { it.rest }.takeIf { it.isNotEmpty() }?.sorted()?.let { it[it.size / 2].toInt() }
        var places = PlaceMath.places(stays, named, zone, ::hrAt, ::stepsAt)
        if (rest != null) places = places.map { p ->
            val arrivals = stays.filter { TrackMath.dist(it.lat, it.lon, p.lat, p.lon) <= PlaceMath.R && it.minutes >= 30 && it.from > Instant.ofEpochMilli(it.from).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli() + 60_000 }
            val st = arrivals.mapNotNull { PlaceMath.settle(it.from, rest, ::hrAt) }
            p.copy(calmMin = st.takeIf { it.size >= 2 }?.average())
        }
        // D9: workouts that started themselves, saved like a recording (once)
        val autos = days.flatMap { d -> AutoWorkout.of(d).map { l -> d to l } }
        val newSessions = ArrayList<SessionMeta>()
        if (u.cfg.autoWorkouts) for ((d, l) in autos) {
            if (sessions.any { it.start == l.start } || l.end > now - 10 * 60_000L) continue
            val pts = d.legPts(l)
            val dir = File(app.filesDir, "tracks").apply { mkdirs() }
            val f = File(dir, "${l.start}.csv")
            if (f.exists()) continue
            try {
                f.writeText(pts.joinToString("") { it.line() + "\n" })
                val meta = SessionMeta(l.start, l.end, l.metres, pts.size)
                File(dir, "index.csv").appendText(meta.line() + "\n")
                newSessions += meta
            } catch (_: Exception) {}
        }
        val autoRuns = autos.map { (d, l) -> val p = d.legPts(l); AutoRun(d.date, l.start, l.end, l.mode, l.metres, p.mapNotNull { it.bpm }.takeIf { it.size >= 5 }?.average()?.toInt(), if (l.mode == Doing.BIKE) null else Height.flatPace(p)) }.sortedByDescending { it.start }
        // D11
        val towns = try { File(app.filesDir, "towns.csv").takeIf { it.exists() }?.readLines()?.mapNotNull { l -> l.split('|').takeIf { it.size == 2 }?.let { runCatching { LocalDate.parse(it[0]) }.getOrNull()?.to(it[1].split(';').filter { n -> n.isNotBlank() }) } }?.toMap().orEmpty() } catch (_: Exception) { emptyMap() }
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
        val wx = try { File(app.filesDir, "weather.csv").takeIf { it.exists() }?.readLines()?.mapNotNull(Wx::parse).orEmpty() } catch (_: Exception) { emptyList() }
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
        ) to newSessions
    }
}

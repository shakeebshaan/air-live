package app.small.airlive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.10 fork P, the Android side: the samplers behind T9, T10, T12 and T14 and the battery readings that measure them.
 * - Every 15 minutes (a main-thread tick while Air Live's process runs; with T9 on, also an inexact repeating alarm that
 *   wakes the phone, so the small hours have readings): one battery reading, and with T9 on one pressure reading (the
 *   sensor is registered, its first value kept, and unregistered at once).
 * - T10: while the screen is on (a screen on/off receiver living with the process), one gravity reading every 10 s
 *   (registered, one value, unregistered); the accelerometer stands in on phones without a gravity sensor.
 * - T12: while headphones are connected (an audio device callback), the media volume once a minute; nothing while they are
 *   not.
 * - T14: the pressure sensor once a second in batches of up to a minute (the phone is not woken for it), and the step
 *   counter beside it, into the climb finder.
 * Nothing samples with its switch off. Files: filesDir/gauges (GaugesFiles).
 */
object GaugeSampler : SensorEventListener {
    private const val MIN_MS = 60_000L
    private const val DAY_MS = 86_400_000L
    private const val TICK_MS = 15 * MIN_MS
    private const val ALARM = "app.small.airlive.d45.gauges.tick"
    private const val ALARM_CODE = 4101
    private const val READ_TIMEOUT_MS = 5_000L

    private var app: Context? = null
    private var sm: SensorManager? = null
    private var am: AudioManager? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "gauges-io").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private var inited = false
    @Volatile private var screenOn = false
    private var phonesOn = false

    /** Changes each time a sampler writes a line (the part works the numbers out again). */
    @Volatile var stamp = 0L
        private set

    private fun dir(): File? = app?.let { File(it.filesDir, "gauges") }

    // ------------------------------------------------------------ start, switches

    fun init(a: Context) {
        if (inited) return
        inited = true
        app = a.applicationContext ?: a
        val m = a.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        sm = m
        am = a.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        screenOn = (a.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: false
        val baro = m?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null
        val grav = m?.getDefaultSensor(Sensor.TYPE_GRAVITY) != null || m?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
        val steps = m?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null
        Out.set { it.copy(gauges = it.gauges.copy(baro = baro, gravity = grav, stepCounter = steps)) }
        try {
            val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
            ContextCompat.registerReceiver(a, screenRcv, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (_: Exception) {}
        try { am?.registerAudioDeviceCallback(audioCb, main) } catch (_: Exception) {}
        phonesOn = phones()
        io.execute { prune() }
        main.postDelayed(tick, 30_000L)
        check()
    }

    /** Start or stop each sampler from its switch (main thread). */
    fun check() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { check() }; return }
        val a = app ?: return
        armAlarm(a, Out.on(GaugesKeys.T9_ON) && Out.state.gauges.baro == true)
        // T10
        main.removeCallbacks(tiltTick)
        if (!(Out.on(GaugesKeys.T10_ON) && screenOn)) { run.reset(); flushTilt() } else main.postDelayed(tiltTick, TiltMath.EVERY_S * 1000L)
        // T12
        main.removeCallbacks(loudTick)
        if (Out.on(GaugesKeys.T12_ON) && phonesOn) main.postDelayed(loudTick, 1_000L)
        // T14
        climbListen(Out.on(GaugesKeys.T14_ON))
    }

    /** Delete all data removed the folder: drop what is held in memory. */
    fun cleared() {
        main.post {
            tiltMin = -1L; tiltN = 0; tiltLow = 0
            run.reset()
            counter.clear()
            finder = ClimbFinder()
            stamp++
        }
    }

    // ------------------------------------------------------------ the 15-minute tick: battery, T9

    private val tick = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            try { quarter() } catch (_: Exception) {}
            main.postDelayed(this, TICK_MS)
        }
    }

    private var lastQuarter = 0L

    /** One battery reading and, with T9 on, one pressure reading (at most once in 10 minutes, from the tick or the alarm). */
    private fun quarter() {
        val now = System.currentTimeMillis()
        if (now - lastQuarter < 10 * MIN_MS) return
        lastQuarter = now
        battery(now)
        if (Out.on(GaugesKeys.T9_ON)) readPressureOnce()
    }

    private fun battery(now: Long) {
        val a = app ?: return
        val i = try { a.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { null } ?: return
        val pct = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (pct !in 0..100) return
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val uah = try {
            (a.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager)?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
                ?.takeIf { it > 0 && it != Long.MIN_VALUE }
        } catch (_: Exception) { null }
        val on = GaugesKeys.SAMPLERS.filter { Out.on(it) }.toSet()
        val line = BattMark(now, pct, uah, plugged, on).line()
        io.execute { dir()?.let { GaugesFiles.append(it, GaugesFiles.BATT, line) } }
    }

    // T9: one reading; the listener is removed at the first value or after 5 s
    private var pressureOnce: SensorEventListener? = null

    private fun readPressureOnce() {
        val m = sm ?: return
        val s = m.getDefaultSensor(Sensor.TYPE_PRESSURE) ?: return
        if (pressureOnce != null) return
        val wl = try {
            (app?.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "airlive:gauges")?.apply { app?.let { Pwr.on(it, PwrPart.WAKE_GAUGES) }; acquire(READ_TIMEOUT_MS + 1_000) }
        } catch (_: Exception) { null }
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                stopOnce(this, wl)
                val v = e.values.firstOrNull()?.toDouble() ?: return
                if (v !in PressureMath.VALID) return
                val line = Hpa(System.currentTimeMillis(), v).line()
                io.execute { dir()?.let { GaugesFiles.append(it, GaugesFiles.PRESSURE, line) }; stamp++ }
            }

            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        pressureOnce = l
        try { m.registerListener(l, s, SensorManager.SENSOR_DELAY_NORMAL, main) } catch (_: Exception) { stopOnce(l, wl); return }
        main.postDelayed({ stopOnce(l, wl) }, READ_TIMEOUT_MS)
    }

    private fun stopOnce(l: SensorEventListener, wl: PowerManager.WakeLock?) {
        if (pressureOnce !== l) return
        pressureOnce = null
        try { sm?.unregisterListener(l) } catch (_: Exception) {}
        if (wl != null) app?.let { Pwr.off(it, PwrPart.WAKE_GAUGES) }
        try { if (wl?.isHeld == true) wl.release() } catch (_: Exception) {}
    }

    private fun alarmPi(a: Context): PendingIntent =
        PendingIntent.getBroadcast(a, ALARM_CODE, Daily.intent(a, ALARM), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** T9 on: an inexact repeating alarm every 15 minutes (Android may bunch them up while the phone dozes). */
    private fun armAlarm(a: Context, on: Boolean) {
        val m = a.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            if (on) m.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + TICK_MS, TICK_MS, alarmPi(a))
            else m.cancel(alarmPi(a))
        } catch (_: Exception) {}
    }

    fun alarm(a: Context, i: Intent): Boolean {
        if (i.action != ALARM) return false
        init(a)
        main.post { if (Out.on(GaugesKeys.T9_ON)) try { quarter() } catch (_: Exception) {} else armAlarm(a, false) }
        return true
    }

    // ------------------------------------------------------------ T10 phone held low

    private val screenRcv = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_ON -> screenOn = true
                Intent.ACTION_SCREEN_OFF -> screenOn = false
            }
            check()
        }
    }

    private val run = TiltRun()
    private var tiltMin = -1L
    private var tiltN = 0
    private var tiltLow = 0
    private var tiltOnce: SensorEventListener? = null
    private val prefs by lazy { app?.getSharedPreferences("gauges", Context.MODE_PRIVATE) }

    private val tiltTick = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            if (!(Out.on(GaugesKeys.T10_ON) && screenOn)) return
            readTiltOnce()
            main.postDelayed(this, TiltMath.EVERY_S * 1000L)
        }
    }

    private fun readTiltOnce() {
        val m = sm ?: return
        val s = m.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        if (tiltOnce != null) return
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                if (tiltOnce !== this) return
                tiltOnce = null
                try { m.unregisterListener(this) } catch (_: Exception) {}
                if (e.values.size < 3) return
                val ang = TiltMath.angle(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble()) ?: return
                tilt(System.currentTimeMillis(), TiltMath.low(ang))
            }

            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        tiltOnce = l
        try { m.registerListener(l, s, SensorManager.SENSOR_DELAY_NORMAL, main) } catch (_: Exception) { tiltOnce = null; return }
        main.postDelayed({ if (tiltOnce === l) { tiltOnce = null; try { m.unregisterListener(l) } catch (_: Exception) {} } }, 2_000L)
    }

    private fun tilt(now: Long, low: Boolean) {
        val minute = now / MIN_MS
        if (minute != tiltMin) { flushTilt(); tiltMin = minute }
        tiltN++
        if (low) tiltLow++
        val sec = run.feed(now, low)
        val last = prefs?.getLong("t10Nudged", 0L) ?: 0L
        if (TiltMath.nudgeDue(Out.on(GaugesKeys.T10_NUDGE), sec, last, now)) {
            prefs?.edit()?.putLong("t10Nudged", now)?.apply()
            app?.let { Nudges.nudge(it, "Phone held low for ${sec / 60} min", "Lift it to eye level or look up for a minute. This is the phone's angle, not your neck's.", open = Nudges.OPEN_PHONE) }
        }
    }

    private fun flushTilt() {
        if (tiltMin < 0 || tiltN == 0) return
        val line = TiltMin(tiltMin, tiltN.coerceAtMost(12), tiltLow.coerceAtMost(tiltN.coerceAtMost(12))).line()
        tiltMin = -1L; tiltN = 0; tiltLow = 0
        io.execute { dir()?.let { GaugesFiles.append(it, GaugesFiles.TILT, line) }; stamp++ }
    }

    // ------------------------------------------------------------ T12 loud listening

    private val HEADPHONES: Set<Int> = buildSet {
        add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES); add(AudioDeviceInfo.TYPE_WIRED_HEADSET); add(AudioDeviceInfo.TYPE_USB_HEADSET)
        add(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        if (Build.VERSION.SDK_INT >= 28) add(AudioDeviceInfo.TYPE_HEARING_AID)
        if (Build.VERSION.SDK_INT >= 31) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
    }

    private fun phones(): Boolean = try {
        am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { it.type in HEADPHONES } == true
    } catch (_: Exception) { false }

    private val audioCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) { phonesOn = phones(); check() }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) { phonesOn = phones(); check() }
    }

    private var lastLoudMin = -1L

    private val loudTick = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            if (!(Out.on(GaugesKeys.T12_ON) && phonesOn)) return
            val now = System.currentTimeMillis()
            val minute = now / MIN_MS
            if (minute != lastLoudMin) {
                lastLoudMin = minute
                val m = am
                val pct = try { LoudMath.pct(m!!.getStreamVolume(AudioManager.STREAM_MUSIC), m.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) } catch (_: Exception) { null }
                if (pct != null) {
                    val line = LoudMin(minute, pct).line()
                    io.execute { dir()?.let { GaugesFiles.append(it, GaugesFiles.LOUD, line) }; stamp++ }
                }
            }
            main.postDelayed(this, MIN_MS - now % MIN_MS + 500)
        }
    }

    // ------------------------------------------------------------ T14 lift or stairs

    private var climbing = false
    private var finder = ClimbFinder()
    /** The step counter's readings of the last 10 minutes (epoch ms, its running count). */
    private val counter = ArrayDeque<Pair<Long, Long>>()

    private fun climbListen(want: Boolean) {
        val m = sm ?: return
        val baro = m.getDefaultSensor(Sensor.TYPE_PRESSURE)
        val on = want && baro != null
        if (on && !climbing) {
            climbing = true
            app?.let { Pwr.on(it, PwrPart.SENS_CLIMB) }
            try {
                // once a second, delivered in batches of up to a minute (a non-waking sensor: the phone is not woken for it)
                m.registerListener(this, baro, 1_000_000, 60_000_000, main)
                m.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL, 60_000_000, main) }
            } catch (_: Exception) { climbing = false }
        } else if (!on && climbing) {
            climbing = false
            app?.let { Pwr.off(it, PwrPart.SENS_CLIMB) }
            try { m.unregisterListener(this) } catch (_: Exception) {}
            finder.finish()?.let { saveClimb(it) }
            finder = ClimbFinder()
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        // event time (boot-based nanoseconds) to wall-clock ms
        val t = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1_000_000
        when (e.sensor.type) {
            Sensor.TYPE_STEP_COUNTER -> {
                counter.addLast(t to e.values[0].toLong())
                while (counter.size > 2 && counter.first().first < t - 10 * MIN_MS) counter.removeFirst()
            }
            Sensor.TYPE_PRESSURE -> finder.feed(t, e.values[0].toDouble())?.let { saveClimb(it) }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun saveClimb(c0: Climb) {
        val s = try { Out.ui() } catch (_: Exception) { null }
        // in a car or on a bike the road climbs too: not a lift or the stairs
        if (s?.doing == Doing.VEHICLE || s?.doing == Doing.BIKE) return
        val steps = if (Out.state.gauges.stepCounter == true) ClimbMath.stepsBetween(counter.toList(), c0.t0, c0.t1) else null
        val place = s?.let { st ->
            st.trail.wifiPlace ?: if (st.trail.cfg.on && st.lat != null && st.lon != null) PlaceMath.near(st.lat, st.lon, st.trail.named)?.name else null
        }
        val line = c0.copy(steps = steps, place = place).line()
        io.execute { dir()?.let { GaugesFiles.append(it, GaugesFiles.CLIMBS, line) }; stamp++ }
    }

    // ------------------------------------------------------------ pruning (once a day)

    private var prunedOn: LocalDate? = null

    private fun prune() {
        val d = dir() ?: return
        val today = LocalDate.now()
        if (prunedOn == today) return
        prunedOn = today
        val now = System.currentTimeMillis()
        fun keep(name: String, days: Long, t: (String) -> Long?) {
            val ls = GaugesFiles.lines(d, name)
            val kept = ls.filter { l -> t(l)?.let { it >= now - days * DAY_MS } ?: false }
            if (kept.size != ls.size) GaugesFiles.write(d, name, kept.joinToString("") { "$it\n" })
        }
        keep(GaugesFiles.PRESSURE, PressureMath.KEEP_DAYS) { Hpa.parse(it)?.t }
        keep(GaugesFiles.WXPRESSURE, PressureMath.KEEP_DAYS) { Hpa.parse(it)?.t }
        keep(GaugesFiles.TILT, TiltMath.KEEP_DAYS) { TiltMin.parse(it)?.minute?.times(MIN_MS) }
        keep(GaugesFiles.LOUD, LoudMath.KEEP_DAYS) { LoudMin.parse(it)?.minute?.times(MIN_MS) }
        keep(GaugesFiles.CLIMBS, ClimbMath.KEEP_DAYS) { Climb.parse(it)?.t0 }
        keep(GaugesFiles.BATT, BattMath.KEEP_DAYS) { BattMark.parse(it)?.t }
    }

    fun pruneDaily() { io.execute { prune() } }
}

/** Works fork P's numbers out on one background thread (never per frame). */
object GaugesWork {
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "gauges-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)

    /** Start a run unless one is going (then one more run follows it). */
    fun start(s: UiState) {
        if (!busy.compareAndSet(false, true)) { again.set(true); return }
        pool.execute {
            try {
                var st = s
                do {
                    again.set(false)
                    run(st)
                    st = Out.ui()
                } while (again.get())
            } catch (_: Exception) {
            } finally {
                busy.set(false)
            }
        }
    }

    private fun run(s: UiState) {
        val a = Out.app() ?: return
        val d = File(a.filesDir, "gauges")
        val z = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(z)
        GaugeSampler.pruneDaily()
        val rs = PressureMath.keep(GaugesFiles.lines(d, GaugesFiles.PRESSURE).mapNotNull(Hpa::parse).sortedBy { it.t }, now)
        var wx = PressureMath.keep(GaugesFiles.lines(d, GaugesFiles.WXPRESSURE).mapNotNull(Hpa::parse).sortedBy { it.t }, now)
        if (s.out.on(GaugesKeys.T9_ON)) wx = askWeather(s, d, rs, wx, now, z)
        val pressure = if (rs.isEmpty() && wx.isEmpty()) null else {
            val (nights, ch) = PressureMath.both(rs, wx, z)
            val recs = try { Engine.peek()?.dayRecs().orEmpty() } catch (_: Exception) { emptyList() }
            val from = now - 14 * 86_400_000L
            PressureRes(rs.filter { it.t >= from }, nights, ch, PressureMath.compare(ch, recs, s.phone.habits, DayTags.now.keys, z), wx.filter { it.t >= from })
        }
        val tiltMins = GaugesFiles.lines(d, GaugesFiles.TILT).mapNotNull(TiltMin::parse)
        val tilt = if (tiltMins.isEmpty()) null else TiltRes(TiltMath.days(tiltMins, today, z))
        val loudMins = GaugesFiles.lines(d, GaugesFiles.LOUD).mapNotNull(LoudMin::parse)
        val loud = if (loudMins.isEmpty()) null else LoudRes(LoudMath.days(loudMins, today, z))
        val climbs = GaugesFiles.lines(d, GaugesFiles.CLIMBS).mapNotNull(Climb::parse).sortedBy { it.t0 }
        val marks = GaugesFiles.lines(d, GaugesFiles.BATT).mapNotNull(BattMark::parse)
        val costs = GaugesKeys.SAMPLERS.associateWith { BattMath.cost(marks, it) }
        val res = GaugesRes(now, pressure, tilt, loud, if (climbs.isEmpty()) null else ClimbRes(climbs), costs)
        Out.set { it.copy(gauges = it.gauges.copy(res = res)) }
    }

    @Volatile private var wxAt = 0L

    /**
     * 5.2 B5 (T9): with the weather on (Today's trail and places), one of the last two small hours with no night from the
     * sensor or the hours kept asks Open-Meteo for the last [PressureMath.WX_PAST_H] hours' sea-level pressure, at most once
     * an hour, for the place the phone last knew (else Home, else the place of most nights), rounded to about 1 km.
     */
    private fun askWeather(s: UiState, d: File, rs: List<Hpa>, wx: List<Hpa>, now: Long, z: ZoneId): List<Hpa> {
        if (!s.trail.wxOn || now - wxAt < PressureMath.WX_RETRY_MS) return wx
        if (!PressureMath.wxWanted(PressureMath.nights(rs, z), wx, now, z)) return wx
        val (lat, lon) = place(s) ?: return wx
        wxAt = now
        val u = Weather.pressureUrl(lat, lon)
        val got = try {
            // 4.14 Z3 / Z4: a line in the request ledger first; none at all in the zero-network build
            if (!NetGate.note("Weather", u, "GET", "User-Agent header: AirLive")) null else (URL(u).openConnection() as HttpURLConnection).run {
                connectTimeout = 8_000; readTimeout = 8_000
                setRequestProperty("User-Agent", "AirLive")
                if (responseCode == 200) Weather.pressure(inputStream.bufferedReader().readText()) else null
            }
        } catch (_: Exception) { null }
        if (got.isNullOrEmpty()) return wx
        val all = PressureMath.mergeWx(wx, got, now)
        GaugesFiles.write(d, GaugesFiles.WXPRESSURE, all.joinToString("") { it.line() + "\n" })
        return all
    }

    private fun place(s: UiState): Pair<Double, Double>? {
        val lat = s.lat
        val lon = s.lon
        if (lat != null && lon != null) return lat to lon
        s.trail.named.firstOrNull { it.kind == PlaceKind.HOME }?.let { return it.lat to it.lon }
        return s.trail.places.filter { it.nightMin > 0 }.maxByOrNull { it.nightMin }?.let { it.lat to it.lon }
    }
}

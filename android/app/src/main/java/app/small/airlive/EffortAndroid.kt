package app.small.airlive

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.11 fork E, the Android side.
 * - [EffortSensors]: O17's accelerometer while the stand-ups switch is on (about 5 samples a second, batched up to 10 s
 *   so the phone's processor can sleep between batches), fed to [EffortPart] on the main thread; and the phone's battery
 *   charge (the sticky battery broadcast, no new permission) every 10 minutes for the measured cost.
 * - [EffortWork]: S10 and O10's past effort on one background thread: the band's minutes of the last 90 days (live
 *   readings over synced, as the heart graph merges them) and the live seconds Air Live kept. Nothing leaves the phone.
 */
object EffortSensors {
    /** About 5 samples a second: enough to see a stand-up, the lowest rate that resolves the turn. */
    private const val RATE_US = 200_000
    private const val BATCH_US = 10_000_000
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var on = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val wall = System.currentTimeMillis() - SystemClock.elapsedRealtime() + e.timestamp / 1_000_000L
            EffortPart.onAccel(wall, e.values[0], e.values[1], e.values[2])
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    fun on(app: Context, want: Boolean) {
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        if (want && !on) {
            val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            on = try { sm.registerListener(listener, acc, RATE_US, BATCH_US, main) } catch (_: Exception) { false }
            if (on) Pwr.on(app, PwrPart.SENS_EFFORT)
        } else if (!want && on) {
            Pwr.off(app, PwrPart.SENS_EFFORT)
            try { sm.unregisterListener(listener) } catch (_: Exception) {}
            on = false
        }
    }

    /** True when this phone has an accelerometer (renders and unknown phones: assume yes). */
    fun has(app: Context?): Boolean {
        val sm = app?.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return true
        return sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }

    /** The phone's charge now (%), and whether it is on a charger; null when the phone does not say. */
    fun battery(now: Long): BatSample? = try {
        val app = Out.app()
        val i: Intent? = app?.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        i?.let {
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val plugged = it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (level < 0 || scale <= 0) null else BatSample(now, level * 100 / scale, plugged)
        }
    } catch (_: Exception) { null }
}

object EffortWork {
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "effort-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)
    /** Past days' bests, kept while what they come from is unchanged (date -> (key, best)). */
    private val cache = HashMap<LocalDate, Pair<String, DayBest>>()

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

    /** Y7: one day's merged minutes for the picker. */
    fun loadDay(d: LocalDate) {
        pool.execute {
            try {
                val p = day(d, Out.ui()) ?: return@execute
                main.post { Out.set { it.copy(effort = it.effort.copy(pick = PickDay(d, p.startMs, p.bpm, p.upTo))) } }
            } catch (_: Exception) {}
        }
    }

    private fun live(): LiveHeartStore? = Out.app()?.let { LiveHeartStore(File(it.filesDir, "liveheart")) }

    /**
     * A day's minutes merged as the heart graph does (live readings over synced, never averaged), with its seconds; 5.2 V10:
     * the day you lived, joined from the calendar days it spans ([mins] = [d]'s calendar minutes when the caller has them).
     */
    private fun day(d: LocalDate, s: UiState, mins: Minutes? = null, store: LiveHeartStore? = live()): HeartDay? {
        val zone = ZoneId.systemDefault()
        s.heartToday?.takeIf { it.date == d }?.let { return it }
        val eng = Engine.peek() ?: return null
        val hc: (LocalDate) -> Minutes? = { c -> (if (c == d) mins else null) ?: try { eng.minutesRange(c, c)[c] } catch (_: Exception) { null } }
        val secs: (LocalDate) -> ByteArray? = { c -> try { store?.seconds(c) } catch (_: Exception) { null } }
        return HeartMerge.day(d, zone, secs, hc, null, System.currentTimeMillis())
    }

    private fun run(s: UiState) {
        val eng = Engine.peek() ?: return
        val app = Out.app() ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        // 5.2 V10: the days you lived (DayClock), each joined from the calendar days it spans
        val dayEnd = DayClock.endMin
        val today = DayClock.dayOfMs(now, zone, dayEnd)
        val from = today.minusDays(Effort.SPAN_DAYS - 1L)
        val mins = try { eng.minutesRange(from, if (dayEnd == 0) today else today.plusDays(1)) } catch (_: Exception) { emptyMap() }
        val store = LiveHeartStore(File(app.filesDir, "liveheart"))
        val liveDir = File(app.filesDir, "liveheart")
        val bests = ArrayList<DayBest>()
        val minutes = HashMap<LocalDate, IntArray>()
        var secDays = 0
        var d = from
        while (!d.isAfter(today)) {
            val hc = mins[d]
            val f = File(liveDir, "$d.bin")
            fun part(m: Minutes?, f: File) = "${m?.worn()}:${m?.hr?.sum()}:${if (f.exists()) f.length().toString() + "/" + f.lastModified() else "-"}"
            val key = part(hc, f) + if (dayEnd == 0) "" else "|$dayEnd|" + part(mins[d.plusDays(1)], File(liveDir, "${d.plusDays(1)}.bin"))
            val cached = if (d != today) synchronized(cache) { cache[d]?.takeIf { it.first == key }?.second } else null
            val hd = day(d, s, hc, store)
            if (hd != null && hd.has()) {
                val upTo = if (d == today) hd.upTo else hd.bpm.size
                val hr = hd.bpm.copyOf(upTo)
                minutes[d] = hr
                val b = cached ?: Effort.dayBest(d, hd.startMs, hr, hd.secs)
                if (d != today) synchronized(cache) { cache[d] = key to b }
                if (b.pts.first() != null) secDays++
                bests += b
            }
            d = d.plusDays(1)
        }
        synchronized(cache) { cache.keys.removeAll { it.isBefore(from) } }
        val curve = if (bests.isEmpty()) null else Effort.curve(bests, today, secDays)
        val past = Effort.hardestSteady(minutes)
        main.post { EffortPart.worked(now, curve, past, minutes.size) }
    }
}

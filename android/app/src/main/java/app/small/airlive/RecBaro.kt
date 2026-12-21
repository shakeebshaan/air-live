package app.small.airlive

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import java.io.BufferedWriter
import java.io.File

/**
 * Critic C-17 (round 1): the barometer while a recording runs (phones that have one), one reading a second, kept next to
 * the route as tracks/<start>.hpa ("epoch ms,hPa" lines). The climb then comes from its changes, not from GPS height.
 */
class RecBaro(private val app: Context) : SensorEventListener {
    private val list = ArrayList<Pair<Long, Float>>()
    private var out: BufferedWriter? = null
    private var on = false
    private var n = 0

    @Synchronized
    fun start(start: Long, append: Boolean) {
        stop()
        list.clear()
        if (append) list.addAll(load(app, start))
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val s = sm.getDefaultSensor(Sensor.TYPE_PRESSURE) ?: return
        out = try { SafeIo.appender(file(app, start), fresh = !append).bufferedWriter() } catch (_: Exception) { null } // 5.2 B8: through Z1
        on = try { sm.registerListener(this, s, 1_000_000) } catch (_: Exception) { false }
        if (on) Pwr.on(app, PwrPart.SENS_BARO_REC)
    }

    @Synchronized
    fun stop() {
        if (on) { Pwr.off(app, PwrPart.SENS_BARO_REC); try { (app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(this) } catch (_: Exception) {} }
        on = false
        clearRecent()
        try { out?.close() } catch (_: Exception) {}
        out = null
    }

    @Synchronized
    fun snapshot(): List<Pair<Long, Float>> = list.toList()

    @Synchronized
    override fun onSensorChanged(e: SensorEvent) {
        // round 7 C-148: each reading at its own time (the event's), so readings handed over together after the phone slept
        // keep their seconds and the day's trail can match each fix of a GPS batch to its own reading
        val t = BaroTime.of(System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos(), e.timestamp)
        if (list.isNotEmpty() && t - list.last().first < 1_000) return
        val v = e.values.firstOrNull() ?: return
        list.add(t to v)
        keep(t to v) // round 6 / 7 C-148: for the day's trail while this recording feeds it
        try { out?.write("$t,$v\n"); if (++n % 30 == 0) out?.flush() } catch (_: Exception) {}
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    companion object {
        /** Round 7 C-148: how long the running recording's readings stay at hand for the day's trail (a screen-off GPS
         *  batch is 2 min of fixes; a fix may wait a batch for its reading). */
        const val KEEP_MS = 8 * 60_000L
        private val recent = ArrayDeque<Pair<Long, Float>>()

        /** Round 7 C-148: the recording running now: its readings of the last [KEEP_MS], oldest first (empty = none). */
        fun recent(): List<Pair<Long, Float>> = synchronized(recent) { recent.toList() }

        private fun keep(r: Pair<Long, Float>) = synchronized(recent) {
            recent.addLast(r)
            while (recent.first().first < r.first - KEEP_MS) recent.removeFirst()
        }

        private fun clearRecent() = synchronized(recent) { recent.clear() }

        fun file(c: Context, start: Long) = File(File(c.filesDir, "tracks").apply { mkdirs() }, "$start.hpa")

        fun load(c: Context, start: Long): List<Pair<Long, Float>> = try {
            file(c, start).takeIf { it.exists() }?.zLines()?.mapNotNull { l ->
                val p = l.split(',')
                if (p.size != 2) null else p[0].toLongOrNull()?.let { t -> p[1].toFloatOrNull()?.let { t to it } }
            }.orEmpty()
        } catch (_: Exception) { emptyList() }
    }
}

/**
 * Round 7 C-148: a sensor reading's wall-clock time from its own event time ([eventNs], on the elapsedRealtimeNanos
 * clock): now ([nowMs]) less its age. An event on another clock, from the future or over [MAX_AGE_NS] old reads as now.
 */
object BaroTime {
    const val MAX_AGE_NS = 5 * 60_000_000_000L

    fun of(nowMs: Long, nowElapsedNs: Long, eventNs: Long): Long {
        val age = nowElapsedNs - eventNs
        return if (age in 0..MAX_AGE_NS) nowMs - age / 1_000_000L else nowMs
    }
}

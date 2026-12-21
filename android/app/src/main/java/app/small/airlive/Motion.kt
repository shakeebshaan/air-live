package app.small.airlive

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 3.0: C1-C4, the phone's own motion. The band shares no raw motion (1.4), so the phone measures it: x/y/z from
 * its accelerometer and gyroscope, its step sensors, and Google Play services' activity recognition. Phone steps are
 * always labelled "phone" and never added to the band's totals (the 1.1 rule).
 */

/**
 * C1: the last [size] accelerometer and gyroscope samples in ring buffers. The sensor thread writes; the motion screen
 * reads them inside its draw block every frame, so 100 samples a second never recompose anything.
 */
class MotionFeed(val size: Int = 512) {
    /** Accelerometer in g (gravity included), linear acceleration in g (gravity removed), gyroscope in rad/s. */
    val ax = FloatArray(size); val ay = FloatArray(size); val az = FloatArray(size)
    val lx = FloatArray(size); val ly = FloatArray(size); val lz = FloatArray(size)
    val at = LongArray(size)
    val gx = FloatArray(size); val gy = FloatArray(size); val gz = FloatArray(size)
    val gt = LongArray(size)

    /** Samples written so far (the newest is at (na - 1) % size). */
    @Volatile var na = 0L
        private set
    @Volatile var ng = 0L
        private set
    private val grav = FloatArray(3)
    private var gravSet = false

    /** tNs = the sensor's timestamp in nanoseconds; x/y/z in m/s². */
    fun accel(tNs: Long, x: Float, y: Float, z: Float) {
        val i = (na % size).toInt()
        val g = 9.80665f
        ax[i] = x / g; ay[i] = y / g; az[i] = z / g
        if (!gravSet) { grav[0] = ax[i]; grav[1] = ay[i]; grav[2] = az[i]; gravSet = true }
        // gravity = a slow low-pass of the accelerometer; what is left is the force of the movement itself
        grav[0] += (ax[i] - grav[0]) * 0.08f; grav[1] += (ay[i] - grav[1]) * 0.08f; grav[2] += (az[i] - grav[2]) * 0.08f
        lx[i] = ax[i] - grav[0]; ly[i] = ay[i] - grav[1]; lz[i] = az[i] - grav[2]
        at[i] = tNs
        na++
    }

    fun gyro(tNs: Long, x: Float, y: Float, z: Float) {
        val i = (ng % size).toInt()
        gx[i] = x; gy[i] = y; gz[i] = z; gt[i] = tNs
        ng++
    }

    /** Index of the k-th newest accelerometer sample (k = 0 newest), or -1. */
    fun a(k: Int): Int = if (k >= na || k >= size) -1 else ((na - 1 - k) % size).toInt()
    fun g(k: Int): Int = if (k >= ng || k >= size) -1 else ((ng - 1 - k) % size).toInt()

    /** Samples a second over the newest second of accelerometer readings. */
    fun hz(): Int {
        val n = min(na, size.toLong()).toInt()
        if (n < 10) return 0
        val newest = at[a(0)]
        var c = 0
        for (k in 0 until n) if (newest - at[a(k)] <= 1_000_000_000L) c++ else break
        return c
    }

    /** Peak of total acceleration (g, gravity included) over the newest [ms] milliseconds: the g-meter's peak hold. */
    fun peakG(ms: Long = 2_500): Float {
        val n = min(na, size.toLong()).toInt()
        if (n == 0) return 0f
        val newest = at[a(0)]
        var p = 0f
        for (k in 0 until n) {
            val i = a(k)
            if (newest - at[i] > ms * 1_000_000L) break
            p = max(p, sqrt(ax[i] * ax[i] + ay[i] * ay[i] + az[i] * az[i]))
        }
        return p
    }

    /** How much the phone is moving: standard deviation of total acceleration (g) over the newest [n] samples. */
    fun shake(n: Int = 200): Float? {
        val m = min(min(na, size.toLong()).toInt(), n)
        if (m < 20) return null
        var s = 0.0
        var s2 = 0.0
        for (k in 0 until m) {
            val i = a(k)
            val v = sqrt(ax[i] * ax[i] + ay[i] * ay[i] + az[i] * az[i]).toDouble()
            s += v; s2 += v * v
        }
        val mean = s / m
        return sqrt(max(0.0, s2 / m - mean * mean)).toFloat()
    }
}

/** C2: live steps a minute from the phone's step detector (one event per step). */
class Cadence(private val windowMs: Long = 15_000) {
    private val steps = ArrayDeque<Long>()

    fun step(tMs: Long) {
        steps.addLast(tMs)
        while (steps.isNotEmpty() && steps.first() < tMs - windowMs) steps.removeFirst()
    }

    /** Steps a minute over the window; null when walking stopped (no step for 4 s) or fewer than 4 steps. */
    fun spm(nowMs: Long): Int? {
        while (steps.isNotEmpty() && steps.first() < nowMs - windowMs) steps.removeFirst()
        if (steps.size < 4 || nowMs - steps.last() > 4_000) return null
        val span = steps.last() - steps.first()
        if (span <= 0) return null
        return ((steps.size - 1) * 60_000.0 / span).roundToInt()
    }

    companion object {
        /** C2: heartbeats per step (bpm over steps a minute), e.g. 0.82. */
        fun beatsPerStep(bpm: Int?, spm: Int?): Double? = if (bpm == null || spm == null || spm < 20) null else bpm.toDouble() / spm
    }
}

/**
 * C4: one reading of the phone's step counter (steps since the phone started; it starts again from 0 after a restart).
 * 5.1.2 A: [boot] = Android's boot count when it was read (null in older lines), so a restart shows even when the new count
 * has passed the old one.
 */
data class CounterSample(val t: Long, val count: Long, val boot: Int? = null) {
    fun line() = if (boot == null) "$t,$count" else "$t,$count,$boot"

    companion object {
        fun parse(line: String): CounterSample? {
            val p = line.trim().split(',')
            return if (p.size < 2) null else try { CounterSample(p[0].toLong(), p[1].toLong(), p.getOrNull(2)?.toIntOrNull()) } catch (_: NumberFormatException) { null }
        }
    }
}

/**
 * C4: phone steps after the band's newest synced steps. exact = false when the phone's readings start after that moment;
 * [about] = true when the readings either side of it are more than [PhoneSteps.NEAR_MS] apart, so the part after it is
 * an even-pace share of that gap (critic C-15: shown as "about", never as an exact count).
 */
data class PhoneGap(val steps: Long, val since: Long, val exact: Boolean, val about: Boolean = false)

object PhoneSteps {
    /** C-15: readings either side of the sync at most this far apart count as exact. */
    const val NEAR_MS = 15 * 60_000L
    /** C-15: the engine re-reads the counter at least this often while it listens. */
    const val SAMPLE_MS = 10 * 60_000L

    /**
     * Steps the phone counted between [since] (epoch ms: the end of the band's newest steps record) and the newest
     * sample, from the counter readings. A reading lower than the one before = the phone restarted; counting goes on
     * from that reading. Null with no readings after [since].
     */
    fun since(samples: List<CounterSample>, since: Long): PhoneGap? {
        val s = samples.sortedBy { it.t }
        if (s.isEmpty() || s.last().t <= since) return null
        var total = 0.0
        var exact = false
        var about = false
        for (k in 1 until s.size) {
            val a = s[k - 1]
            val b = s[k]
            if (b.t <= since) continue
            val restart = PhoneCount.restarted(a, b)
            val inc = PhoneCount.inc(a, b).toDouble() // restart: counted from 0
            if (a.t < since) {
                if (b.t - a.t <= NEAR_MS) exact = true else about = true
                // only the part after [since], assuming an even pace between the two readings
                total += if (!restart && b.t > a.t) inc * (b.t - since) / (b.t - a.t) else inc
            } else {
                if (a.t == since) exact = true
                total += inc
            }
        }
        if (s.first().t >= since && s.first().t != since) exact = false
        return PhoneGap(total.roundToInt().toLong(), since, exact && !about, about)
    }

    /** Keeps one reading a minute; 5.1.2 A: kept for good, older than 2 days thinned to one each 15 minutes (PhoneCount.thin). */
    fun prune(samples: List<CounterSample>, now: Long): List<CounterSample> =
        PhoneCount.thin(samples.groupBy { it.t / 60_000 }.map { it.value.last() }.sortedBy { it.t }, now)
}

/** C3: what the phone thinks the wearer is doing now. */
enum class Doing(val label: String) {
    STILL("still"), WALK("walking"), RUN("running"), BIKE("cycling"), VEHICLE("in a vehicle");

    companion object {
        fun of(name: String): Doing? = entries.firstOrNull { it.name == name }
    }
}

/** One change of activity: at t (epoch ms), from Play services ("g") or the phone's own guess ("p"). */
data class DoingMark(val t: Long, val what: Doing, val src: Char) {
    fun line() = "$t,${what.name},$src"

    companion object {
        fun parse(line: String): DoingMark? {
            val p = line.trim().split(',')
            if (p.size < 3) return null
            val w = Doing.of(p[1]) ?: return null
            return try { DoingMark(p[0].toLong(), w, p[2].firstOrNull() ?: 'g') } catch (_: NumberFormatException) { null }
        }
    }
}

/** A stretch of the day in one activity, with the band's average heart rate over it (synced, per minute). */
data class DoingSeg(val from: Long, val to: Long, val what: Doing, val avgBpm: Int?)

object DoingMath {
    /**
     * C3 fallback when Google Play services are missing: speed (km/h, GPS), phone steps a minute and how much the phone
     * moves (g). Null = not enough to tell.
     */
    fun guess(speedKmh: Float?, spm: Int?, shakeG: Float?): Doing? {
        val v = speedKmh ?: 0f
        return when {
            v > 30f -> Doing.VEHICLE
            spm != null && spm >= 140 -> Doing.RUN
            v in 8f..17f && spm != null && spm >= 100 -> Doing.RUN
            v in 10f..30f && (spm == null || spm < 60) -> if ((shakeG ?: 0f) > 0.12f) Doing.BIKE else Doing.VEHICLE
            spm != null && spm >= 50 -> Doing.WALK
            v in 2f..7f -> Doing.WALK
            shakeG != null && shakeG < 0.03f && v < 1.5f -> Doing.STILL
            speedKmh == null && spm == null && shakeG == null -> null
            v < 1.5f && (shakeG ?: 0f) < 0.08f -> Doing.STILL
            else -> null
        }
    }

    /**
     * The day from [dayStart] to [now] (epoch ms) as same-activity stretches; the activity before the first mark of the
     * day carries over from the night before. Heart rate from [perMinute] (index 0 = the minute starting at dayStart).
     */
    fun segments(marks: List<DoingMark>, dayStart: Long, now: Long, perMinute: List<Int?>): List<DoingSeg> {
        val s = marks.sortedBy { it.t }
        val out = ArrayList<DoingSeg>()
        for (k in s.indices) {
            val from = max(s[k].t, dayStart)
            val to = if (k + 1 < s.size) min(s[k + 1].t, now) else now
            if (to <= from) continue
            val prev = out.lastOrNull()
            if (prev != null && prev.what == s[k].what && prev.to == from) out[out.size - 1] = prev.copy(to = to)
            else out += DoingSeg(from, to, s[k].what, null)
        }
        return out.map { seg ->
            val i0 = ((seg.from - dayStart) / 60_000).toInt().coerceAtLeast(0)
            val i1 = ((seg.to - dayStart + 59_999) / 60_000).toInt().coerceAtMost(perMinute.size)
            val v = if (i1 > i0) perMinute.subList(i0, i1).filterNotNull() else emptyList()
            seg.copy(avgBpm = v.takeIf { it.isNotEmpty() }?.average()?.roundToInt())
        }
    }
}

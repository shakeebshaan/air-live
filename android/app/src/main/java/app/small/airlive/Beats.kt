package app.small.airlive

import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.max

/*
 * The real beats (from 3.3): the band's beat-to-beat intervals become beats on one clock, so the heart on Heart now pulses
 * once per beat the band reported and never without a packet (DESIGN.md 1.6).
 */

/**
 * The beats the band reported, on one monotonic clock in seconds. A Heart Rate packet carries the beat-to-beat (RR)
 * intervals of the beats since the one before, so its last beat ended about when it arrived; every beat is shown
 * [DELAY] later, in its own measured spacing (uneven beats stay uneven). A band that sends no RR gives beats at its
 * bpm, only for the time its packets cover. Nothing is added when packets stop: no reading, no beat.
 */
class BeatLine(private val cap: Int = 32) {
    private val t = DoubleArray(cap)
    private var n = 0
    private var last = Double.NEGATIVE_INFINITY

    @Synchronized
    fun feed(now: Double, bpm: Int, rrMs: List<Int>) {
        if (rrMs.isNotEmpty()) {
            val times = DoubleArray(rrMs.size)
            var tail = 0.0
            for (i in rrMs.indices.reversed()) { times[i] = now - tail; tail += rrMs[i] / 1000.0 }
            for (i in times.indices) {
                val rr = (rrMs[i] / 1000.0).coerceIn(MIN_GAP, 2.5)
                add(max(times[i] + DELAY, last + rr * 0.75))
            }
        } else if (bpm in 25..240) {
            val period = 60.0 / bpm
            var next = if (last.isFinite()) last - DELAY + period else now - 1.0 + period
            if (next < now - 1.6) next = now - 1.0 + period // a gap: start again from this packet's second
            while (next <= now + 1e-9) { add(next + DELAY); next += period }
        }
    }

    private fun add(x: Double) {
        if (x < last + MIN_GAP) return
        t[n % cap] = x; n++; last = x
    }

    /** Ages in seconds of the newest beats that have happened by [now], newest first; returns how many were written. */
    @Synchronized
    fun ages(now: Double, out: FloatArray): Int {
        var k = 0
        var i = n - 1
        while (i >= 0 && i >= n - cap && k < out.size) {
            val b = t[i % cap]
            if (b <= now) out[k++] = (now - b).toFloat()
            i--
        }
        return k
    }

    /** How many beats have happened by [now] since the line began. */
    @Synchronized
    fun count(now: Double): Long {
        var c = n.toLong()
        var i = n - 1
        while (i >= 0 && i >= n - cap && t[i % cap] > now) { c--; i-- }
        return c
    }

    /** Seconds until the next beat already known (it is shown [DELAY] after it happened), or -1. */
    @Synchronized
    fun next(now: Double): Float {
        var best = -1.0
        var i = n - 1
        while (i >= 0 && i >= n - cap) { val b = t[i % cap]; if (b > now) best = b else break; i-- }
        return if (best < 0) -1f else (best - now).toFloat()
    }

    /** The interval before the newest beat shown by [now] (s), or 0 with fewer than two. */
    @Synchronized
    fun lastRr(now: Double): Float {
        var i = n - 1
        while (i >= 1 && i >= n - cap + 1) {
            if (t[i % cap] <= now) return (t[i % cap] - t[(i - 1) % cap]).toFloat()
            i--
        }
        return 0f
    }

    companion object {
        const val DELAY = 1.0
        const val MIN_GAP = 0.25
    }
}

/** What the drawing reads: beats against the page clock (seconds since the screen opened). */
interface BeatFeed {
    fun ages(t: Float, out: FloatArray): Int
    fun count(t: Float): Long
    fun rr(t: Float): Float
    /** Seconds until the next beat already known, or -1. */
    fun next(t: Float): Float = -1f
    /** A beat within the last 2.5 s (or two intervals): the band is reading. */
    fun live(t: Float): Boolean {
        val a = FloatArray(1)
        return ages(t, a) == 1 && a[0] < max(2.5f, 2f * rr(t))
    }
}

/** The band's beats, fed by the engine on each Heart Rate packet. */
internal object Band {
    val beats = BeatLine()
    /** C-23: the beat clock's zero, set when the clock first runs (from 0 a float clock lost its precision after long uptime). */
    @Volatile var clockStartNanos = System.nanoTime()

    fun onPacket(bpm: Int, rrMs: List<Int>) = beats.feed(System.nanoTime() / 1e9, bpm, rrMs)

    val feed = object : BeatFeed {
        private fun now(t: Float) = clockStartNanos / 1e9 + t
        override fun ages(t: Float, out: FloatArray) = beats.ages(now(t), out)
        override fun count(t: Float) = beats.count(now(t))
        override fun rr(t: Float) = beats.lastRr(now(t))
        override fun next(t: Float) = beats.next(now(t))
    }
}

/** Made-up beats for screen renders and the demo clip: these intervals, repeated, from 20 s before the clock's 0. */
class SampleBeats(private val rrMs: IntArray) : BeatFeed {
    private val times: DoubleArray = run {
        val out = ArrayList<Double>()
        var x = -20.0
        var i = 0
        while (x < 200.0) { out += x; x += rrMs[i++ % rrMs.size] / 1000.0 }
        out.toDoubleArray()
    }

    private fun idx(t: Float): Int { // the newest beat at or before t
        var lo = 0
        var hi = times.size - 1
        if (times[0] > t) return -1
        while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (times[m] <= t) lo = m else hi = m }
        return if (times[hi] <= t) hi else lo
    }

    override fun ages(t: Float, out: FloatArray): Int {
        val i = idx(t)
        var k = 0
        while (k < out.size && i - k >= 0) { out[k] = (t - times[i - k]).toFloat(); k++ }
        return k
    }

    override fun count(t: Float) = (idx(t) + 1).toLong()
    override fun rr(t: Float) = idx(t).let { if (it < 1) 0f else (times[it] - times[it - 1]).toFloat() }
    override fun next(t: Float) = idx(t).let { if (it + 1 < times.size) (times[it + 1] - t).toFloat() else -1f }
}

/** No band: nothing beats. */
object NoBeats : BeatFeed {
    override fun ages(t: Float, out: FloatArray) = 0
    override fun count(t: Float) = 0L
    override fun rr(t: Float) = 0f
}

internal val LocalBeats = staticCompositionLocalOf<BeatFeed> { Band.feed }

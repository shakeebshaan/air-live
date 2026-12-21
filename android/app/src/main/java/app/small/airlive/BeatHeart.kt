package app.small.airlive

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * G2 "Beating heart" (Show, critic round 1): the maths of one heart cycle and of the blood moving through the heart.
 * Pure Kotlin, tested on the computer (BeatHeartTest); ClearShowBeat.kt draws it.
 *
 * A cycle starts at a beat the band reported and lasts that beat's own interval (RR), so uneven beats stay uneven.
 * Without a beat nothing moves: the cycle waits at the end of filling until the next real beat.
 */

/** Where a cycle is: f = 0 at the beat, 1 at the next one. */
enum class BeatPhase { ISO_CONTRACT, EJECT, ISO_RELAX, FILL, ATRIAL_KICK }

object BeatHeart {
    /** Share of systole spent squeezing with every valve shut (isovolumic contraction), before the outflow valves open. */
    const val ISO_C = 0.12f
    /** Share of the cycle after systole with every valve shut (isovolumic relaxation), before the inflow valves open. */
    const val ISO_R = 0.08f
    /** The last share of the cycle: the atria squeeze (the atrial kick), inflow valves still open. */
    const val ATRIA = 0.16f
    /** How long a valve takes to swing (share of a cycle), so nothing pops from shut to open. */
    const val SWING = 0.035f

    /**
     * Ventricular systole as a share of the cycle. Its length in seconds follows Bazett's form, 0.39 x sqrt(RR in s), so
     * the share 0.39 / sqrt(RR) grows as the rate rises; clamped to 0.30..0.60 (60 bpm: 0.39, 150 bpm: 0.60).
     */
    fun systoleShare(rrS: Float): Float {
        val rr = rrS.coerceIn(0.25f, 2.5f)
        return (0.39f * sqrt(rr) / rr).coerceIn(0.30f, 0.60f)
    }

    fun phase(f: Float, sys: Float): BeatPhase = when {
        f < sys * ISO_C -> BeatPhase.ISO_CONTRACT
        f < sys -> BeatPhase.EJECT
        f < sys + ISO_R -> BeatPhase.ISO_RELAX
        f < 1f - ATRIA -> BeatPhase.FILL
        else -> BeatPhase.ATRIAL_KICK
    }

    /** Tricuspid and mitral: open while the ventricles fill (relaxation over to the next beat); they shut at the beat (lub). */
    fun inflowOpen(p: BeatPhase) = p == BeatPhase.FILL || p == BeatPhase.ATRIAL_KICK

    /** Pulmonary and aortic: open only while the ventricles eject; they shut at the end of systole (dub). */
    fun outflowOpen(p: BeatPhase) = p == BeatPhase.EJECT

    /** How open the inflow valves are (0 shut .. 1 open), swinging over [SWING] at each change. */
    fun inflowOpening(f: Float, sys: Float): Float {
        val open = sys + ISO_R
        return when {
            f < SWING -> 1f - f / SWING // the beat: they swing shut (lub)
            f < open -> 0f
            else -> ((f - open) / SWING).coerceIn(0f, 1f)
        }
    }

    /** How open the outflow valves are (0 shut .. 1 open). */
    fun outflowOpening(f: Float, sys: Float): Float {
        val open = sys * ISO_C
        return when {
            f < open -> 0f
            f < sys - SWING -> ((f - open) / SWING).coerceIn(0f, 1f)
            f < sys -> (sys - f) / SWING // the end of ejection: they swing shut (dub)
            else -> 0f
        }
    }

    /** How far the ventricles have squeezed (0 relaxed .. 1 fully squeezed): up through systole, back in relaxation and early filling. */
    fun ventricles(f: Float, sys: Float): Float = when {
        f < sys -> ease(f / sys)
        else -> {
            val back = ((f - sys) / (ISO_R + 0.18f)).coerceIn(0f, 1f)
            1f - ease(back)
        }
    }

    /** The atria's squeeze (0..1): a smooth bump over the last [ATRIA] of the cycle. */
    fun atria(f: Float): Float {
        val k = 1f - ATRIA
        if (f < k) return 0f
        return sin(((f - k) / ATRIA) * PI.toFloat()).coerceAtLeast(0f)
    }

    /** Smooth step 0..1. */
    private fun ease(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3f - 2f * t) }

    /**
     * The cycle fraction now from the newest real beat's age and the interval it closed: f = age / RR. A late next beat
     * holds the cycle at the end of filling (never a beat the band did not report); null = no beat yet (a still heart).
     */
    fun fraction(newestAgeS: Float?, rrS: Float): Float? {
        if (newestAgeS == null || newestAgeS < 0f || rrS <= 0f) return null
        return (newestAgeS / rrS).coerceAtMost(0.999f)
    }

    /** C-49 (b): seconds with no Heart Rate packet after which the heart holds still and the screen says how long. */
    const val STALE_S = 5

    /**
     * C-49 (b): a beat recent enough to move the heart: [count] beats read, the newest [newestAgeS] old, within 2.5 s or two
     * intervals (BeatFeed.live without its array). Packets stopped = no fresh beat = the blood stops.
     */
    fun fresh(count: Int, newestAgeS: Float, rrS: Float): Boolean = count > 0 && newestAgeS >= 0f && newestAgeS < max(2.5f, 2f * rrS)

    /** P-19: the light on the muscle: from the upper left, in front (unit vector). */
    const val LIGHT_X = -0.451f
    const val LIGHT_Y = -0.551f
    const val LIGHT_Z = 0.702f

    /** P-19: which of [shades] shades (0 = turned away .. shades - 1 = facing the light) a surface with normal (nx, ny, nz) takes. */
    fun shadeOf(nx: Float, ny: Float, nz: Float, shades: Int): Int {
        val lit = (nx * LIGHT_X + ny * LIGHT_Y + nz * LIGHT_Z).coerceIn(0f, 1f)
        return (lit * shades).toInt().coerceAtMost(shades - 1)
    }
}

/** C-35: seconds on the band's beat clock (since [Band.clockStartNanos]), the clock [Band.feed] reads; never the absolute nanoTime. */
internal fun Band.pageSeconds(nowNanos: Long = System.nanoTime()): Float = ((nowNanos - clockStartNanos) / 1e9).toFloat()

/**
 * The blood: [n] cells on two loops through the heart, the oxygen-poor right side ([RIGHT]: the venae cavae, right
 * atrium, tricuspid, right ventricle, pulmonary valve, pulmonary arteries) and the oxygen-rich left side ([LEFT]:
 * pulmonary veins, left atrium, mitral, left ventricle, aortic valve, aorta). A cell's place [s] runs 0..1 along its loop;
 * past 1 it goes round the body or the lungs (off the picture) and comes back in at 0. The valves sit at [inflowAt] and
 * [outflowAt] of each loop: a cell never crosses a shut valve, it waits at it, so blood bunches behind a shut valve.
 * Speeds are in loops a second at 60 bpm and scale with the rate, so the blood flows faster as the heart beats faster.
 */
class BloodCells(val n: Int, private val inflowAt: FloatArray, private val outflowAt: FloatArray, seed: Int = 7) {
    val s = FloatArray(n)
    val side = IntArray(n) { it % 2 }
    /** Each cell's place across its vessel (-1..1), fixed: it keeps its lane. */
    val lane = FloatArray(n)
    /** Where each cell stops behind a shut valve (0 = at the valve .. 1 = [POOL] back): a pool, not a blob. */
    private val hold = FloatArray(n)

    init {
        var r = seed
        fun rnd(): Float { r = r * 1103515245 + 12345; return ((r ushr 8) and 0xFFFF) / 65535f }
        for (i in 0 until n) { s[i] = (i / 2 + rnd()) / ((n + 1) / 2); lane[i] = rnd() * 2f - 1f; hold[i] = rnd() }
        for (i in 0 until n) if (s[i] >= 1f) s[i] -= 1f
    }

    /** Move every cell by [dt] seconds at cycle fraction [f] (null = no beat: blood at rest). */
    fun step(dt: Float, f: Float?, sys: Float, rrS: Float) {
        if (f == null || dt <= 0f) return
        val p = BeatHeart.phase(f, sys)
        val inOpen = BeatHeart.inflowOpen(p)
        val outOpen = BeatHeart.outflowOpen(p)
        val k = (1f / rrS.coerceIn(0.25f, 2.5f)) // beats a second: 1 at 60 bpm
        val kick = BeatHeart.atria(f)
        for (i in 0 until n) {
            val a = inflowAt[side[i]]
            val b = outflowAt[side[i]]
            val x = s[i]
            val v = when {
                x < a -> (if (inOpen) 0.10f + 0.16f * kick else 0.05f) // veins and atrium: steady return, a push on the kick
                x < b -> when (p) {
                    BeatPhase.EJECT -> 0.42f
                    BeatPhase.FILL, BeatPhase.ATRIAL_KICK -> 0.05f
                    else -> 0.01f // every valve shut: a slow swirl
                }
                else -> if (outOpen) 0.55f else 0.07f // arteries: the surge on ejection, then runoff
            } * k
            var y = x + v * dt
            // a shut valve holds the cells behind it, each at its own stop in the pool before it (so they fill the chamber
            // behind the valve instead of piling on one spot); never backwards: a cell already past its stop keeps its place
            val stopA = a - 0.004f - POOL * hold[i]
            val stopB = b - 0.004f - POOL * hold[i]
            if (x < a && y >= stopA && !inOpen) y = maxOf(stopA, x)
            else if (x >= a && x < b && y >= stopB && !outOpen) y = maxOf(stopB, x)
            if (y >= 1f) y -= 1f
            s[i] = y.coerceAtLeast(0f)
        }
    }

    /** Run the blood forward [seconds] at a steady [rrS] (a still frame's starting point; also the tests). */
    fun settle(seconds: Float, rrS: Float, frame: Float = 1f / 60f) {
        val sys = BeatHeart.systoleShare(rrS)
        var t = 0f
        while (t < seconds) { step(frame, (t % rrS) / rrS, sys, rrS); t += frame }
    }

    companion object {
        const val RIGHT = 0
        const val LEFT = 1
        /** How far back (a share of the loop) the pool behind a shut valve reaches. */
        const val POOL = 0.06f
    }
}

/** A small turn of the heart by a finger: yaw (radians) kept within +-0.6 (about 35 degrees). */
object HeartTurn {
    const val MAX = 0.6f
    fun by(yaw: Float, dragPx: Float, widthPx: Float): Float =
        if (widthPx <= 0f) yaw else (yaw + dragPx / widthPx * 1.4f).coerceIn(-MAX, MAX)

    /** A point's screen x after turning: its x and its depth z (both in heart units) seen at [yaw]. */
    fun x(x: Float, z: Float, yaw: Float): Float = x * cos(yaw) + z * sin(yaw)
}

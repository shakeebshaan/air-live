package app.small.airlive

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * G2 "Beating heart" (Show > Beating heart, critic round 1): a heart drawn in CLEAR's flat look. It beats only on the
 * beats your band reports (each cycle as long as that beat's interval, BeatHeart.kt), the valves open and shut in order
 * (tricuspid and mitral shut at the beat, pulmonary and aortic open to eject and shut at its end) and the blood moves
 * through it: oxygen-poor dark red on the right side, oxygen-rich red on the left, waiting at a shut valve, faster as the
 * rate rises. A finger turns it. Nothing flashes or pops: the beat is a squeeze of the shape, the valves swing. No band,
 * readings stopped, Remove animations or battery saver: a still heart. It is never on the daily screens.
 *
 * 5.2 row 16 (critic round 2):
 * - P-19: the muscle is a particle heart, about 1,200 points filling the walls between the outline and the four cavities,
 *   each shaded by the light on its own surface (a dome, lit from the upper left in front), all moved by the same beat
 *   warp. The vessels sit behind the body, flare where they open into their chamber and read as tubes (a tint of the blood
 *   they carry, a darker shade further back, a light stripe along the lit side); the inferior vena cava enters under the
 *   right atrium; the artery to the right lung passes behind the superior vena cava.
 * - C-49 (a): a frame builds no object: the strokes, paints, paths and point buffers live in [HeartPainter], made once per
 *   screen; the dots go out in seven drawPoints calls (five shades of muscle, two of blood) instead of ~500 circles.
 * - C-49 (b): with the band linked but packets stopped, the blood stops and the line says how long since a reading.
 * - C-25: the Colour row names the zones' own source (threshold, measured maximum, or 220 − age), [ZoneFrom].
 */

/**
 * C-25 (critic round 2): where the zones come from, in the words of the source in use (a threshold heart rate you set,
 * the measured maximum, or 220 − age), as Zones.howWords says on Heart > Zones today; never always "your age".
 */
internal object ZoneFrom {
    /** "your age and resting heart rate", "your measured maximum and resting heart rate" or "your threshold heart rate". */
    fun of(z: Zones?): String = when {
        z != null && z.threshold != null -> "your threshold heart rate"
        z != null && z.realMax != null -> "your measured maximum and resting heart rate"
        else -> "your age and resting heart rate"
    }

    /** Show > Beating heart, the Colour row. */
    fun colourRow(z: Zones?): String = when {
        z != null && z.threshold != null -> "Your heart zone, from your threshold heart rate"
        z != null && z.realMax != null -> "Your heart zone, from your measured maximum and resting heart rate"
        else -> "Your heart zone, from your age and resting heart rate"
    }

    /** Show > Monitor mode, the Zone row. */
    fun monitorRow(z: Zones?): String = when {
        z != null && z.threshold != null -> "Worked out from your threshold heart rate"
        z != null && z.realMax != null -> "Worked out from your measured maximum and resting heart rate"
        else -> "Worked out from your age and resting heart rate"
    }

    /** Show > Living background (i), its From line: the zone, and the reserve (always maximum − resting). */
    fun livingFrom(z: Zones?): String = when {
        z != null && z.threshold != null ->
            "Beats and heart rate: your band, live. Zone: worked out by Air Live from your threshold heart rate. Reserve: from " +
                (if (z.realMax != null) "your measured maximum" else "your age") + " and resting heart rate."
        z != null && z.realMax != null ->
            "Beats and heart rate: your band, live. Zone and reserve: worked out by Air Live from your measured maximum and resting heart rate."
        else -> "Beats and heart rate: your band, live. Zone and reserve: worked out by Air Live from your age and resting heart rate."
    }
}

/** C-49 (b): the line under the heart: "live" only while packets arrive; how long since one when they stopped. */
internal fun beatStatus(reading: Boolean, connected: Boolean, staleS: Int): String = when {
    reading && staleS < BeatHeart.STALE_S -> "From your band, live"
    reading -> "Linked; no reading for $staleS s"
    connected -> "Linked; no reading yet"
    else -> "Band not linked"
}

/** The drawing in heart units: x across (-1 left .. 1 right as you look), y down (-1 top .. 1 bottom), z towards you. */
internal object HeartArt {
    // the heart's outline (the right atrium top left, the apex low on the right, as a heart is seen from the front)
    val outline = floatArrayOf(
        -0.40f, -0.42f, -0.60f, -0.24f, -0.64f, 0.02f, -0.52f, 0.32f, -0.22f, 0.58f, 0.18f, 0.78f, 0.36f, 0.74f,
        0.56f, 0.46f, 0.64f, 0.12f, 0.56f, -0.20f, 0.30f, -0.36f, 0.02f, -0.34f, -0.18f, -0.42f,
    )
    const val OUTLINE_Z = 0.1f

    // the four chambers' cavities (loops of x, y) and their depths
    val ra = floatArrayOf(-0.52f, -0.30f, -0.56f, -0.08f, -0.44f, 0.02f, -0.24f, -0.02f, -0.20f, -0.20f, -0.32f, -0.32f)
    val la = floatArrayOf(0.18f, -0.30f, 0.44f, -0.30f, 0.54f, -0.14f, 0.44f, -0.02f, 0.20f, -0.02f, 0.12f, -0.16f)
    val rv = floatArrayOf(-0.46f, 0.08f, -0.18f, 0.04f, 0.02f, 0.08f, 0.00f, 0.32f, -0.16f, 0.50f, -0.40f, 0.36f)
    val lv = floatArrayOf(0.08f, 0.06f, 0.42f, 0.04f, 0.54f, 0.24f, 0.40f, 0.56f, 0.24f, 0.66f, 0.10f, 0.40f)
    const val RA_Z = 0.15f
    const val LA_Z = -0.35f
    const val RV_Z = 0.35f
    const val LV_Z = 0.05f
    val chamberLoops: Array<FloatArray> = arrayOf(la, ra, lv, rv)
    val chamberZ = floatArrayOf(LA_Z, RA_Z, LV_Z, RV_Z)

    /**
     * A vessel: a polyline of (x, y, z) points, [w] wide, its width scaled from [w0] at the first point to [w1] at the last
     * (a vein flares where it opens into its atrium, an artery where it leaves its ventricle). [rich] = oxygen-rich blood.
     */
    class Vessel(val pts: FloatArray, val w: Float, val w0: Float, val w1: Float, val rich: Boolean) {
        val n = pts.size / 3
        /** Each point's share of the length (0..1), for the taper. */
        private val along = FloatArray(n)
        /** The unit normal at each point (the two segments' directions averaged at a joint), heart units. */
        val nx = FloatArray(n)
        val ny = FloatArray(n)
        /** +1 / -1: which side of the vessel faces the light (the upper left), for its highlight. */
        val lit = FloatArray(n)
        /** A darker shade for a vessel further back (its mean depth). */
        val shade: Float

        init {
            for (i in 1 until n) along[i] = along[i - 1] + hypot(pts[i * 3] - pts[i * 3 - 3], pts[i * 3 + 1] - pts[i * 3 - 2])
            val tot = along[n - 1]
            var zs = 0f
            for (i in 0 until n) {
                along[i] /= tot
                val a = max(0, i - 1); val b = min(n - 1, i + 1)
                val dx = pts[b * 3] - pts[a * 3]; val dy = pts[b * 3 + 1] - pts[a * 3 + 1]
                val d = hypot(dx, dy).coerceAtLeast(1e-4f)
                nx[i] = -dy / d; ny[i] = dx / d
                lit[i] = if (nx[i] * -0.6f + ny[i] * -0.8f >= 0f) 1f else -1f
                zs += pts[i * 3 + 2]
            }
            shade = 0.03f + 0.10f * ((0.30f - zs / n) / 0.75f).coerceIn(0f, 1f)
        }

        /** Half the width at point [i]. */
        fun half(i: Int): Float = w * (w0 + (w1 - w0) * along[i]) / 2f
    }

    /** Drawn back to front, all behind the heart's body (each frame reads this array; nothing is built per frame). */
    val vessels: Array<Vessel> = arrayOf(
        // the pulmonary veins, the furthest back, into the left atrium (they flare where they open into it)
        Vessel(floatArrayOf(1.05f, -0.30f, -0.45f, 0.46f, -0.20f, -0.40f), 0.09f, 0.9f, 1.35f, rich = true),
        Vessel(floatArrayOf(1.05f, -0.08f, -0.45f, 0.46f, -0.10f, -0.40f), 0.08f, 0.9f, 1.35f, rich = true),
        // the artery to the left lung (your right as you look), behind the aorta
        Vessel(floatArrayOf(0.00f, -0.48f, 0.0f, 0.30f, -0.56f, -0.30f), 0.10f, 1.0f, 0.85f, rich = false),
        // the aorta's three branches, under its arch
        Vessel(floatArrayOf(0.14f, -0.78f, -0.25f, 0.10f, -1.05f, -0.25f), 0.06f, 1.1f, 0.85f, rich = true),
        Vessel(floatArrayOf(0.25f, -0.84f, -0.25f, 0.25f, -1.05f, -0.25f), 0.055f, 1.1f, 0.85f, rich = true),
        Vessel(floatArrayOf(0.37f, -0.83f, -0.25f, 0.42f, -1.05f, -0.25f), 0.055f, 1.1f, 0.85f, rich = true),
        // the aorta: up from the left ventricle, over the arch and down behind
        Vessel(
            floatArrayOf(0.13f, -0.16f, -0.25f, 0.10f, -0.58f, -0.25f, 0.20f, -0.82f, -0.25f, 0.40f, -0.82f, -0.25f, 0.50f, -0.56f, -0.25f, 0.52f, -0.20f, -0.25f),
            0.14f, 1.25f, 0.92f, rich = true,
        ),
        // the artery to the right lung (your left as you look): back, behind the superior vena cava
        Vessel(floatArrayOf(0.00f, -0.48f, 0.10f, -0.36f, -0.62f, -0.10f, -0.80f, -0.62f, -0.20f), 0.10f, 1.0f, 0.85f, rich = false),
        // the superior vena cava down into the right atrium, the inferior vena cava up into it from under it
        Vessel(floatArrayOf(SVC_X, -1.05f, -0.05f, SVC_X, -0.30f, -0.05f), 0.13f, 0.92f, 1.30f, rich = false),
        Vessel(floatArrayOf(-0.46f, 0.68f, -0.10f, -0.44f, 0.06f, 0.10f), 0.14f, 0.92f, 1.30f, rich = false),
        // the pulmonary trunk, the front-most: up out of the right ventricle
        Vessel(floatArrayOf(-0.02f, -0.18f, 0.25f, 0.00f, -0.48f, 0.10f), 0.12f, 1.25f, 1.0f, rich = false),
    )
    const val SVC_X = -0.40f
    /** Half the superior vena cava's width where the artery to the right lung passes behind it (its blood hides there). */
    const val SVC_HALF = 0.07f

    // the blood's two loops (x, y, z per point); the valves are points of them
    val rightLoop = floatArrayOf(
        -0.40f, -1.05f, -0.05f, -0.40f, -0.36f, -0.05f, -0.38f, -0.16f, RA_Z, -0.32f, 0.02f, RA_Z, // in, right atrium, tricuspid
        -0.30f, 0.24f, RV_Z, -0.12f, 0.36f, RV_Z, -0.02f, 0.10f, RV_Z, -0.02f, -0.18f, 0.25f, // right ventricle, pulmonary valve
        0.00f, -0.48f, 0.10f, -0.36f, -0.62f, -0.10f, -0.80f, -0.62f, -0.20f, // out to the right lung, behind the vena cava
    )
    const val R_INFLOW_NODE = 3
    const val R_OUTFLOW_NODE = 7
    val leftLoop = floatArrayOf(
        1.05f, -0.30f, -0.45f, 0.50f, -0.18f, -0.45f, 0.34f, -0.16f, LA_Z, 0.28f, 0.02f, LA_Z, // in, left atrium, mitral
        0.26f, 0.30f, LV_Z, 0.30f, 0.54f, LV_Z, 0.14f, 0.18f, LV_Z, 0.13f, -0.16f, -0.25f, // left ventricle, aortic valve
        0.10f, -0.58f, -0.25f, 0.20f, -0.82f, -0.25f, 0.40f, -0.82f, -0.25f, 0.50f, -0.56f, -0.25f, 0.52f, -0.20f, -0.25f, // aorta
    )
    const val L_INFLOW_NODE = 3
    const val L_OUTFLOW_NODE = 7

    /** Cumulative length (0..1) of a loop at each node. */
    fun cum(l: FloatArray): FloatArray {
        val n = l.size / 3
        val c = FloatArray(n)
        for (i in 1 until n) c[i] = c[i - 1] + hypot(l[i * 3] - l[i * 3 - 3], l[i * 3 + 1] - l[i * 3 - 2])
        val tot = c[n - 1]
        for (i in 0 until n) c[i] /= tot
        return c
    }
    val rightCum = cum(rightLoop)
    val leftCum = cum(leftLoop)
    val inflowAt = floatArrayOf(rightCum[R_INFLOW_NODE], leftCum[L_INFLOW_NODE])
    val outflowAt = floatArrayOf(rightCum[R_OUTFLOW_NODE], leftCum[L_OUTFLOW_NODE])
    /** Past this place on the right loop the blood is in the artery to the right lung (behind the superior vena cava). */
    val behindSvcFrom = rightCum[R_OUTFLOW_NODE + 1]

    /** The place [s] (0..1) along a loop, into [o] (x, y, z, and the direction's angle). */
    fun at(l: FloatArray, c: FloatArray, s: Float, o: FloatArray) {
        var i = 1
        while (i < c.size - 1 && c[i] < s) i++
        val f = if (c[i] > c[i - 1]) ((s - c[i - 1]) / (c[i] - c[i - 1])).coerceIn(0f, 1f) else 0f
        val ax = l[i * 3 - 3]; val ay = l[i * 3 - 2]; val az = l[i * 3 - 1]
        val bx = l[i * 3]; val by = l[i * 3 + 1]; val bz = l[i * 3 + 2]
        o[0] = ax + (bx - ax) * f; o[1] = ay + (by - ay) * f; o[2] = az + (bz - az) * f
        o[3] = atan2(by - ay, bx - ax)
    }

    /** A closed loop of (x, y) points sampled along the smooth shape [HeartPainter] draws through the corners of [l]. */
    fun smooth(l: FloatArray, k: Int = 8): FloatArray {
        val n = l.size / 2
        val out = FloatArray(n * k * 2)
        var j = 0
        for (i in 0 until n) {
            val p = (i + n - 1) % n; val q = (i + 1) % n
            val x0 = (l[p * 2] + l[i * 2]) / 2f; val y0 = (l[p * 2 + 1] + l[i * 2 + 1]) / 2f
            val x2 = (l[i * 2] + l[q * 2]) / 2f; val y2 = (l[i * 2 + 1] + l[q * 2 + 1]) / 2f
            for (s in 0 until k) {
                val t = s / k.toFloat(); val u = 1f - t
                out[j++] = u * u * x0 + 2f * u * t * l[i * 2] + t * t * x2
                out[j++] = u * u * y0 + 2f * u * t * l[i * 2 + 1] + t * t * y2
            }
        }
        return out
    }

    /** Inside a closed loop of (x, y) points (even-odd). */
    fun inside(x: Float, y: Float, poly: FloatArray): Boolean {
        val n = poly.size / 2
        var c = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = poly[i * 2]; val yi = poly[i * 2 + 1]; val xj = poly[j * 2]; val yj = poly[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
            j = i
        }
        return c
    }

    /** Distance from (x, y) to the nearest edge of a closed loop. */
    fun edgeDist(x: Float, y: Float, poly: FloatArray): Float {
        val n = poly.size / 2
        var best = Float.MAX_VALUE
        for (i in 0 until n) {
            val ax = poly[i * 2]; val ay = poly[i * 2 + 1]
            val bx = poly[(i + 1) % n * 2]; val by = poly[(i + 1) % n * 2 + 1]
            val dx = bx - ax; val dy = by - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 > 0f) (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0f, 1f) else 0f
            best = min(best, hypot(x - (ax + dx * t), y - (ay + dy * t)))
        }
        return best
    }

    /** The muscle's points: where each sits (x, y), its depth (z) and its surface's normal (for the light). */
    class Dots(val x: FloatArray, val y: FloatArray, val z: FloatArray, val nx: FloatArray, val ny: FloatArray, val nz: FloatArray) {
        val n = x.size
    }

    /** Spacing of the wall's points, their clearance from the outline, and the rim's spacing and inset (heart units). */
    const val GRID = 0.021f
    const val EDGE = 0.045f
    const val RIM = 0.022f
    const val RIM_IN = 0.025f

    /**
     * P-19: the muscle as particles: a jittered grid filling the wall (inside the outline, clear of its edge, outside the
     * four cavities) and one row just inside the outline. Each point sits on a dome (nearer you towards the middle) and
     * keeps that dome's normal, so the light shades it as a curved surface; made once, moved by the beat's warp.
     */
    val wall: Dots by lazy {
        val body = smooth(outline)
        val holes = chamberLoops.map { smooth(it) }
        val xs = ArrayList<Float>(1600); val ys = ArrayList<Float>(1600)
        var seed = 11
        fun rnd(): Float { seed = seed * 1103515245 + 12345; return ((seed ushr 8) and 0xFFFF) / 65535f }
        var gy = -0.46f
        while (gy < 0.82f) {
            var gx = -0.68f
            while (gx < 0.68f) {
                val x = gx + rnd() * GRID * 0.8f; val y = gy + rnd() * GRID * 0.8f
                if (inside(x, y, body) && edgeDist(x, y, body) > EDGE && holes.none { inside(x, y, it) }) { xs += x; ys += y }
                gx += GRID
            }
            gy += GRID
        }
        // the rim: a dot every RIM along the smooth outline, RIM_IN inside it (towards the heart's middle)
        val n = body.size / 2
        var carry = 0f
        for (i in 0 until n) {
            val ax = body[i * 2]; val ay = body[i * 2 + 1]
            val bx = body[(i + 1) % n * 2]; val by = body[(i + 1) % n * 2 + 1]
            val len = hypot(bx - ax, by - ay)
            var t = carry
            while (t < len) {
                val f = t / len
                val x = ax + (bx - ax) * f; val y = ay + (by - ay) * f
                val cx = MID_X - x; val cy = MID_Y - y; val d = hypot(cx, cy).coerceAtLeast(1e-3f)
                xs += x + cx / d * RIM_IN; ys += y + cy / d * RIM_IN
                t += RIM
            }
            carry = t - len
        }
        val m = xs.size
        val z = FloatArray(m); val nx = FloatArray(m); val ny = FloatArray(m); val nz = FloatArray(m)
        for (i in 0 until m) {
            val u = (xs[i] - MID_X) / DOME_RX; val v = (ys[i] - MID_Y) / DOME_RY
            val dome = sqrt((1f - u * u - v * v).coerceAtLeast(0f))
            val h = max(dome, 0.2f)
            val l = sqrt(u * u + v * v + h * h)
            nx[i] = u / l; ny[i] = v / l; nz[i] = h / l
            z[i] = OUTLINE_Z + DOME_Z * dome
        }
        Dots(xs.toFloatArray(), ys.toFloatArray(), z, nx, ny, nz)
    }
    /** The dome the muscle sits on: its middle, its half-widths, how far its top stands out towards you. */
    const val MID_X = 0.0f
    const val MID_Y = 0.18f
    const val DOME_RX = 0.66f
    const val DOME_RY = 0.62f
    const val DOME_Z = 0.10f

    /** The beat's squeeze: the ventricles pull in towards their middle and the apex lifts; the atria pull in on their kick. */
    fun warp(x: Float, y: Float, v: Float, a: Float, o: FloatArray) {
        if (y > -0.02f) {
            val k = 0.13f * v * ((y + 0.02f) / 0.8f).coerceIn(0.35f, 1f)
            o[0] = x + (0.06f - x) * k
            o[1] = y + (0.30f - y) * k - 0.05f * v * (y.coerceAtLeast(0f))
        } else {
            val cx = if (x < -0.05f) -0.38f else 0.33f
            val k = 0.10f * a
            o[0] = x + (cx - x) * k
            o[1] = y + (-0.16f - y) * k
        }
    }
}

private val POOR_BLOOD = Color(0xFF7A2230)
private val RICH_BLOOD = Color(0xFFD23A47)

@Composable
fun ShowBeatingHeart(s: UiState) {
    val beats = LocalBeats.current
    val real = beats === Band.feed
    val live = heartLive(s)
    val bpm = s.bpm?.takeIf { live }
    // C-49 (b): linked, but no packet for a while: the heart holds still and the line says so
    val stale = bpm != null && s.hrStaleS >= BeatHeart.STALE_S
    val z = s.zones
    val zn = if (bpm != null && z != null) z.zoneOf(bpm) else null
    val rrMs = s.rrMs?.takeIf { live }
    val inspect = LocalInspectionMode.current
    val t0 = remember { System.nanoTime() }
    DisposableEffect(real) { if (real && !inspect) Band.clockStartNanos = t0; onDispose {} }
    val status = beatStatus(bpm != null, s.connected, s.hrStaleS)
    val info = InfoText(
        what = "A drawn heart that beats with the beats your band reports, with the blood moving through its four chambers and valves.",
        how = "Each beat starts when your band reports one and lasts that beat's own interval, so uneven beats stay uneven. In each " +
            "beat the tricuspid and mitral valves shut, the ventricles squeeze and the pulmonary and aortic valves open, then shut; " +
            "the ventricles relax and fill, and the atria squeeze last. Squeezing takes a bigger share of each beat as your rate " +
            "rises (0.39 × the square root of the beat interval in seconds). The blood moves faster as your heart beats faster and " +
            "waits at a shut valve. The heart's colour is your heart zone's. Drag to turn it." +
            (bpm?.let { " Now: ${Fmt.bpm(it)}" + (rrMs?.let { r -> ", the last beat interval $r ms" } ?: "") + "." } ?: ""),
        from = "Heart rate and beat timing: your band over Bluetooth. The heart's shape and the blood's paths: drawn by Air Live, the same for everyone.",
        good = "A picture, not a scan: the band does not see inside your heart, so the shape, the valves and the blood say nothing about your heart's health.",
    )
    val driven = listOf(
        Triple("Heart rate", "Your band, live", bpm?.let { Fmt.bpm(it) } ?: "No reading"),
        Triple("Beat interval", if (rrMs != null) "Your band's beat-to-beat timing" else "From the heart rate (no beat timing sent)", rrMs?.let { "$it ms" } ?: HeartRate.beatMs(bpm)?.let { "$it ms" } ?: "–"),
        Triple("Colour", ZoneFrom.colourRow(z), if (zn != null) (if (zn in 1..5) "Zone $zn · ${ZONE_WORDS[zn]}" else ZONE_WORDS[0]) else "–"),
    )
    val c = air
    val muscleCol = if (bpm == null) c.text2 else if (zn != null && zn in 1..5) c.z[zn - 1] else c.live
    val moving = live && !stale
    ShowFrame(
        "heart", info, driven,
        notes = listOf("A drawing moved by your beats, not an image of your own heart.", "It beats only on beats your band reports; with no reading it holds still."),
        stageH = 480.dp,
        stageLabel = if (bpm != null && !stale) "Beating heart: ${Fmt.bpm(bpm)}, the blood moving with each beat." else "Beating heart: still. $status.",
    ) { env ->
        val yaw = remember { mutableFloatStateOf(-0.18f) }
        val rr0 = (rrMs?.let { it / 1000f } ?: bpm?.let { 60f / it } ?: 1f).coerceIn(0.3f, 2f)
        val cells = remember { BloodCells(240, HeartArt.inflowAt, HeartArt.outflowAt).also { it.settle(3f, rr0) } }
        val painter = remember { HeartPainter(cells.n) }
        val ages = remember { FloatArray(2) }
        val lastT = remember { floatArrayOf(Float.NaN) }
        Column(Modifier.fillMaxWidth()) {
            Canvas(
                Modifier.fillMaxWidth().height(360.dp).pointerInput(Unit) {
                    detectHorizontalDragGestures { ch, dx -> ch.consume(); yaw.floatValue = HeartTurn.by(yaw.floatValue, dx, size.width.toFloat()) }
                },
            ) {
                if (env.motion && moving) env.time()
                val bt = if (real && !inspect) Band.pageSeconds() else env.time()
                val n = if (moving) beats.ages(bt, ages) else 0
                val rr = (beats.rr(bt).takeIf { it > 0f } ?: rr0).coerceIn(0.3f, 2f)
                // still (Remove animations, battery saver, Motion in Show off): a relaxed heart; a render draws its fixed
                // moment. C-49 (b): only a beat from the last 2.5 s (or two intervals) moves it, so stopped packets stop it.
                val f = if (BeatHeart.fresh(n, ages[0], rr) && (env.motion || inspect)) BeatHeart.fraction(ages[0], rr) else null
                val sys = BeatHeart.systoleShare(rr)
                if (env.motion && moving && f != null) {
                    val dt = if (lastT[0].isNaN()) 0f else (bt - lastT[0]).coerceIn(0f, 0.05f)
                    cells.step(dt, f, sys, rr)
                }
                lastT[0] = bt
                with(painter) { frame(f, sys, yaw.floatValue, cells, muscleCol, c) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                T(bpm?.toString() ?: "–", AirType.numL, color = if (bpm != null && !stale) c.text else c.text2)
                Spacer(Modifier.width(6.dp))
                T("bpm", AirType.unit, color = c.text2)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    if (zn != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (zn in 1..5) { Box(Modifier.size(10.dp).clip(CircleShape).background(c.z[zn - 1])); Spacer(Modifier.width(6.dp)) }
                        T(if (zn in 1..5) "Zone $zn · ${ZONE_WORDS[zn]}" else ZONE_WORDS[0], AirType.label, color = c.text)
                    }
                    T("$status · drag to turn", AirType.secondary, color = c.text2)
                }
            }
        }
    }
}

/**
 * C-49 (a): everything one frame of the heart needs, made once per screen: the path, the strokes (remade only when the
 * density changes), the paints and point buffers for the dots, the frame's projection. A frame allocates nothing: no
 * Stroke, no function reference, no array.
 */
private class HeartPainter(cellCount: Int) {
    private val path = Path()
    private val buf = FloatArray(4)
    private val o = FloatArray(4)
    private val corners = FloatArray(64)
    private val wallPts = Array(SHADES) { FloatArray(HeartArt.wall.n * 2) }
    private val wallN = IntArray(SHADES)
    private val wallPaint = Array(SHADES) { dotPaint() }
    private val bloodPts = Array(2) { FloatArray(cellCount * 2) }
    private val bloodN = IntArray(2)
    private val bloodPaint = Array(2) { dotPaint() }
    private var dpKey = 0f
    private var edge = Stroke(1f)
    private var hair = Stroke(1f)
    // the frame's projection: the middle, the scale and the turn
    private var cx = 0f
    private var cy = 0f
    private var sc = 1f
    private var cosY = 1f
    private var sinY = 0f

    private fun dotPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    /** A point's screen x after the turn (HeartTurn.x with the frame's cosine and sine), and its screen y. */
    private fun sx(x: Float, z: Float) = cx + (x * cosY + z * sinY) * sc
    private fun sy(y: Float) = cy + y * sc

    /** One frame at cycle fraction [f] (null = still), turned by [yaw]. */
    fun DrawScope.frame(f: Float?, sys: Float, yaw: Float, cells: BloodCells, muscle: Color, c: AirColors) {
        val v = if (f == null) 0f else BeatHeart.ventricles(f, sys)
        val a = if (f == null) 0f else BeatHeart.atria(f)
        val inO = if (f == null) 1f else BeatHeart.inflowOpening(f, sys)
        val outO = if (f == null) 0f else BeatHeart.outflowOpening(f, sys)
        val dp = density
        sc = min(size.width, size.height) * 0.40f
        cx = size.width / 2f
        cy = size.height * 0.52f
        cosY = cos(yaw)
        sinY = sin(yaw)
        if (dp != dpKey) {
            dpKey = dp
            edge = Stroke(1.5f * dp)
            hair = Stroke(1f * dp)
            for (k in 0 until SHADES) wallPaint[k].strokeWidth = WALL_DP[k] * dp
            for (k in 0 until 2) bloodPaint[k].strokeWidth = 4.6f * dp
        }
        // the vessels, back to front, all behind the body
        val vs = HeartArt.vessels
        for (i in vs.indices) vessel(vs[i], c)
        // the body: the surface with a faint tint of the zone colour, its outline squeezed with the beat
        loop(HeartArt.outline, HeartArt.OUTLINE_Z, v, a)
        drawPath(path, c.surface)
        drawPath(path, muscle.copy(alpha = 0.10f))
        // the muscle: the wall's particles, each shaded by the light on its own surface (the beat moves them, it never blinks them)
        wallDots(v, a, muscle)
        drawPath(path, muscle.copy(alpha = 0.55f), style = edge)
        // the chambers' cavities, cut open
        val ch = HeartArt.chamberLoops
        for (k in ch.indices) {
            loop(ch[k], HeartArt.chamberZ[k], v, a)
            drawPath(path, c.surface2)
            drawPath(path, muscle.copy(alpha = 0.25f), style = hair)
        }
        // the blood: each cell on its loop, warped with the chamber it is in
        bloodDots(cells, v, a)
        // the four valves: two leaflets each, swinging open with the flow
        valve(-0.32f, 0.02f, HeartArt.RA_Z, 0.09f, inO, v, a, c.text2, up = false) // tricuspid
        valve(0.28f, 0.02f, HeartArt.LA_Z, 0.08f, inO, v, a, c.text2, up = false) // mitral
        valve(-0.02f, -0.18f, 0.25f, 0.06f, outO, v, a, c.text2, up = true) // pulmonary
        valve(0.13f, -0.16f, -0.25f, 0.065f, outO, v, a, c.text2, up = true) // aortic
    }

    /** A vessel as a tube: its outline at each point's width, a tint of its blood, a deeper shade further back, a hairline
     * edge and a light stripe along the side that faces the light. */
    private fun DrawScope.vessel(ves: HeartArt.Vessel, c: AirColors) {
        val p = ves.pts
        val n = ves.n
        path.reset()
        for (i in 0 until n) {
            val hw = ves.half(i)
            val x = sx(p[i * 3] + ves.nx[i] * hw, p[i * 3 + 2]); val y = sy(p[i * 3 + 1] + ves.ny[i] * hw)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        for (i in n - 1 downTo 0) {
            val hw = ves.half(i)
            path.lineTo(sx(p[i * 3] - ves.nx[i] * hw, p[i * 3 + 2]), sy(p[i * 3 + 1] - ves.ny[i] * hw))
        }
        path.close()
        drawPath(path, c.surface2)
        drawPath(path, (if (ves.rich) RICH_BLOOD else POOR_BLOOD).copy(alpha = 0.20f))
        drawPath(path, c.text.copy(alpha = ves.shade))
        drawPath(path, c.outline.copy(alpha = 0.45f), style = hair)
        val hl = if (c.dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.60f)
        for (i in 0 until n - 1) {
            val h0 = ves.half(i); val h1 = ves.half(i + 1)
            val k0 = 0.35f * h0 * ves.lit[i]; val k1 = 0.35f * h1 * ves.lit[i + 1]
            drawLine(
                hl,
                Offset(sx(p[i * 3] + ves.nx[i] * k0, p[i * 3 + 2]), sy(p[i * 3 + 1] + ves.ny[i] * k0)),
                Offset(sx(p[i * 3 + 3] + ves.nx[i + 1] * k1, p[i * 3 + 5]), sy(p[i * 3 + 4] + ves.ny[i + 1] * k1)),
                strokeWidth = 0.56f * min(h0, h1) * sc,
                cap = StrokeCap.Butt,
            )
        }
    }

    /** A smooth closed shape through the corners of [l] (x, y pairs), squeezed by the beat, into [path]. */
    private fun loop(l: FloatArray, zz: Float, v: Float, a: Float) {
        val n = l.size / 2
        for (i in 0 until n) {
            HeartArt.warp(l[i * 2], l[i * 2 + 1], v, a, buf)
            corners[i * 2] = sx(buf[0], zz); corners[i * 2 + 1] = sy(buf[1])
        }
        path.reset()
        path.moveTo((corners[(n - 1) * 2] + corners[0]) / 2f, (corners[(n - 1) * 2 + 1] + corners[1]) / 2f)
        for (i in 0 until n) {
            val k = (i + 1) % n
            path.quadraticTo(corners[i * 2], corners[i * 2 + 1], (corners[i * 2] + corners[k * 2]) / 2f, (corners[i * 2 + 1] + corners[k * 2 + 1]) / 2f)
        }
        path.close()
    }

    /** P-19: the wall's particles in [SHADES] shades of the zone colour by the light on their surface (turned with the heart). */
    private fun DrawScope.wallDots(v: Float, a: Float, muscle: Color) {
        val d = HeartArt.wall
        for (k in 0 until SHADES) wallN[k] = 0
        for (i in 0 until d.n) {
            HeartArt.warp(d.x[i], d.y[i], v, a, buf)
            val nx = d.nx[i] * cosY + d.nz[i] * sinY
            val nz = -d.nx[i] * sinY + d.nz[i] * cosY
            val k = BeatHeart.shadeOf(nx, d.ny[i], nz, SHADES)
            val m = wallN[k]
            wallPts[k][m] = sx(buf[0], d.z[i]); wallPts[k][m + 1] = sy(buf[1])
            wallN[k] = m + 2
        }
        drawIntoCanvas { cv ->
            val nc = cv.nativeCanvas
            for (k in 0 until SHADES) if (wallN[k] > 0) {
                wallPaint[k].color = muscle.copy(alpha = WALL_ALPHA[k]).toArgb()
                nc.drawPoints(wallPts[k], 0, wallN[k], wallPaint[k])
            }
        }
    }

    /** The blood cells, oxygen-poor and oxygen-rich, each on its loop and warped with the chamber it is in. */
    private fun DrawScope.bloodDots(cells: BloodCells, v: Float, a: Float) {
        bloodN[0] = 0; bloodN[1] = 0
        for (i in 0 until cells.n) {
            val right = cells.side[i] == BloodCells.RIGHT
            if (right) HeartArt.at(HeartArt.rightLoop, HeartArt.rightCum, cells.s[i], o) else HeartArt.at(HeartArt.leftLoop, HeartArt.leftCum, cells.s[i], o)
            val off = cells.lane[i] * 0.035f
            val px = o[0] - sin(o[3]) * off
            val py = o[1] + cos(o[3]) * off
            // the artery to the right lung runs behind the superior vena cava: its blood is hidden there
            if (right && cells.s[i] > HeartArt.behindSvcFrom && abs(px - HeartArt.SVC_X) < HeartArt.SVC_HALF) continue
            HeartArt.warp(px, py, v, a, buf)
            val k = if (right) 0 else 1
            val m = bloodN[k]
            bloodPts[k][m] = sx(buf[0], o[2]); bloodPts[k][m + 1] = sy(buf[1])
            bloodN[k] = m + 2
        }
        drawIntoCanvas { cv ->
            val nc = cv.nativeCanvas
            bloodPaint[0].color = POOR_BLOOD.toArgb()
            bloodPaint[1].color = RICH_BLOOD.toArgb()
            for (k in 0 until 2) if (bloodN[k] > 0) nc.drawPoints(bloodPts[k], 0, bloodN[k], bloodPaint[k])
        }
    }

    /** A valve across the flow at ([x], [y]): two leaflets [half] long, shut = a line across, open = swung by 70 degrees. */
    private fun DrawScope.valve(x: Float, y: Float, zz: Float, half: Float, open: Float, v: Float, a: Float, col: Color, up: Boolean) {
        HeartArt.warp(x, y, v, a, buf)
        val ox = buf[0]; val oy = buf[1]
        val swing = open * 1.22f * (if (up) -1f else 1f) // 70 degrees towards the flow (down into a ventricle, up out of it)
        var side = -1
        while (side <= 1) {
            val hx = ox + side * half
            val ang = if (side < 0) swing else -swing
            val ex = hx - side * half * cos(ang)
            val ey = oy + half * sin(abs(ang)) * (if (up) -1f else 1f)
            drawLine(col, Offset(sx(hx, zz), sy(oy)), Offset(sx(ex, zz), sy(ey)), 2f * density, cap = StrokeCap.Round)
            side += 2
        }
    }

    companion object {
        /** The muscle's shades, darkest (turned away from the light) to brightest, with each shade's alpha and dot size. */
        const val SHADES = 5
        val WALL_ALPHA = floatArrayOf(0.30f, 0.46f, 0.62f, 0.80f, 1f)
        val WALL_DP = floatArrayOf(1.6f, 1.8f, 2.0f, 2.2f, 2.4f)
    }
}

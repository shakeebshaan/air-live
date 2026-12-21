package app.small.airlive

import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 4.2 Show, fork A: the pure logic behind ClearShowFx.kt (tested in ShowFxTest). G1 the living background's inputs and
 * shader, G5 the sparks' simulation and the shake, G17 the music made from the heart, G19 the depth cards and the tilt,
 * G21 the words over the camera. Nothing here reads a sensor, plays a sound or draws.
 */

// ---------------------------------------------------------------- G1 living background

/**
 * G1's flat bands (5.2: the screen below Android 13, in Lite and in battery saver; [AuroraSky] on 13+): bands of the
 * zone's tint over the surface (posterized: a few fixed tints, no smooth gradient), their wavy edges moved one step by
 * each real beat. Deeper bands take a stronger tint; how strong the strongest one gets follows the share of heart-rate
 * reserve in use.
 */
object PosterBands {
    const val BANDS = 6
    /** The tint steps: a band is the surface mixed with the zone colour by a multiple of this. */
    const val STEP = 0.12f

    /** How strong the tints get: from the share of heart-rate reserve in use; no reading = faint. */
    fun level(reservePct: Int?, live: Boolean): Float = when {
        !live -> 0.35f
        reservePct == null -> 0.6f
        else -> 0.45f + 0.55f * (reservePct.coerceIn(0, 100) / 100f)
    }

    /** Edge [j] (0 = the top one) at [x] (0..1) for the beat [phase] (beats so far, eased within a beat): 0..1 of the height. */
    fun edge(j: Int, x: Float, phase: Float, bands: Int = BANDS): Float {
        val fj = j.toFloat()
        return (fj + 1f) / (bands + 1f) + 0.035f * sin(x * 4.2f + phase * 0.6f + fj * 1.3f) + 0.02f * sin(x * 9.1f - phase * 0.4f + fj)
    }

    /** Band [j]'s tint (0 = the surface itself), always a whole number of [STEP]s. */
    fun tint(j: Int, level: Float, bands: Int = BANDS): Float = kotlin.math.floor(j.toFloat() / bands * level * 5f + 0.5f) * STEP

    /** Within a beat the edges move for 250 ms (the CLEAR long token, decelerate) and then hold still until the next. */
    fun phase(beats: Long, ageS: Float?): Float {
        if (ageS == null || ageS >= 0.25f) return beats.toFloat()
        val u = (ageS / 0.25f).coerceIn(0f, 1f)
        val eased = 1f - (1f - u) * (1f - u) * (1f - u)
        return beats - 1 + eased
    }
}

/**
 * 5.2 G-b, G1 as the ideas page writes it: an aurora drawn by the graphics chip (AGSL, Android 13+), driven by the heart
 * rate and the zone. Three curtains of light hang over a night sky above a dark ridge: each has a sharp, bright lower
 * edge in the zone's colour that fades upward into the top tint, with fine vertical rays and slow folds along it. The
 * curtains drift at a speed set by the heart rate ([speed]: 120 bpm moves twice as fast as 60), each real beat lifts
 * their glow for a moment ([pulse]), and the share of heart-rate reserve in use sets how tall and bright they stand
 * ([height], [brightness]). The functions below are the shader's own formulas (tested in ShowFxTest); [AGSL] is built
 * from the same constants. Below Android 13, in Lite and in battery saver the screen keeps the flat [PosterBands].
 * Units: x 0..1 across the stage, y 0..1 down it.
 */
object AuroraSky {
    const val LAYERS = 3
    /** The lowest curtain's resting edge, and how much higher each next one hangs. */
    const val EDGE0 = 0.66f
    const val EDGE_STEP = 0.09f
    /** Below its edge a curtain falls off within about this much of the height (the sharp lower edge of an aurora). */
    const val UNDER = 0.012f
    /** The dark ridge along the foot of the sky. */
    const val RIDGE = 0.9f
    /** Flow units a second per beat a second: 60 bpm drifts at 0.5 a second. */
    const val FLOW_PER_BEAT = 0.5f
    /** A beat's lift decays with this time constant (s) and is gone after [PULSE_LEN]. */
    const val PULSE_TAU = 0.15f
    const val PULSE_LEN = 0.6f
    /**
     * [c]'s hue at full brightness and at least 0.8 saturation: CLEAR's zone colour made to glow on a night sky (its
     * light-theme zone colours carry the hue; the dark theme's are pale, so their aurora read white).
     */
    fun vivid(c: Color): Color {
        val r = c.red; val g = c.green; val b = c.blue
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn
        if (d <= 0f) return Color.hsv(0f, 0f, 1f)
        var h = 60f * when (mx) { r -> ((g - b) / d) % 6f; g -> (b - r) / d + 2f; else -> (r - g) / d + 4f }
        if (h < 0f) h += 360f
        return Color.hsv(h, max(d / mx, 0.8f), 1f)
    }

    /** The flow wraps here (long sessions keep the shader's float precision; one small jump every few hours). */
    const val FLOW_WRAP = 10_000f

    /** How fast the curtains drift (flow units a second) at [bpm]; no reading = still. */
    fun speed(bpm: Int?): Float = if (bpm == null || bpm <= 0) 0f else bpm / 60f * FLOW_PER_BEAT

    /** The flow after [dtS] more seconds at [bpm] (a dropped frame or a pause never jumps more than 0.1 s). */
    fun advance(flow: Float, dtS: Float, bpm: Int?): Float = (flow + dtS.coerceIn(0f, 0.1f) * speed(bpm)) % FLOW_WRAP

    /** The lift from the last real beat [ageS] seconds ago: 1 on the beat, decelerating to 0 by [PULSE_LEN]; none = 0. */
    fun pulse(ageS: Float?): Float = if (ageS == null || ageS < 0f || ageS >= PULSE_LEN) 0f else exp(-ageS / PULSE_TAU) * (1f - ageS / PULSE_LEN)

    /** Curtain [i]'s height scale: taller with more reserve in use ([lvl] = PosterBands.level), the back ones shorter. */
    fun height(i: Int, lvl: Float): Float = (0.12f + 0.2f * lvl) * (1f - 0.22f * i)

    /** The overall brightness: brighter with more reserve and on a beat. */
    fun brightness(lvl: Float, pulse: Float): Float = (0.5f + 0.5f * lvl) * (1f + 0.3f * pulse)

    /** Curtain [i]'s lower edge at [x] for [flow]. */
    fun edge(i: Int, x: Float, flow: Float): Float =
        EDGE0 - EDGE_STEP * i + 0.07f * sin(x * 2.3f + flow * 0.31f + i * 1.9f) + 0.025f * sin(x * 6.1f - flow * 0.53f + i * 2.7f)

    /** The fine vertical rays along curtain [i]: 0.3..1. */
    fun rays(i: Int, x: Float, flow: Float): Float {
        val a = sin(x * 57f + i * 11f + flow * 0.9f)
        val b = sin(x * 23f - i * 5f - flow * 0.6f)
        val c = sin(x * 131f + i * 3f + flow * 1.7f)
        return 0.55f + 0.25f * a * b + 0.2f * c * c
    }

    /** The slow folds: how bright curtain [i] is along its length, 0.1..1 (two waves, so no stretch repeats). */
    fun fold(i: Int, x: Float, flow: Float): Float = 0.55f + 0.3f * sin(x * 3.1f + flow * 0.42f + i * 2.2f) + 0.15f * sin(x * 7.7f - flow * 0.29f + i * 1.3f)

    /** How much light curtain [i] gives at ([x], [y]) before colour and tone (the shader's per-curtain weight). */
    fun curtain(i: Int, x: Float, y: Float, flow: Float, lvl: Float): Float {
        val d = edge(i, x, flow) - y
        val up = if (d >= 0f) exp(-d / height(i, lvl)) else exp(d / UNDER)
        return up * rays(i, x, flow) * fold(i, x, flow) * (1f - 0.3f * i)
    }

    /** All the curtains' light at ([x], [y]) after the shader's tone curve (0..1, no colour), as the shader adds them up. */
    fun light(x: Float, y: Float, flow: Float, lvl: Float, pulse: Float = 0f): Float {
        var acc = 0f
        for (i in 0 until LAYERS) acc += curtain(i, x, y, flow, lvl)
        return 1f - exp(-acc * brightness(lvl, pulse) * 1.15f)
    }

    /** The shader, from the constants above (the formulas are the functions above, line for line). */
    val AGSL = """
uniform float2 res;
uniform float flow;
uniform float lvl;
uniform float pulse;
uniform float3 zc;
uniform float3 tc;
uniform float3 sky0;
uniform float3 sky1;
uniform float3 gnd;

float edgeY(float x, float fi, float fl) {
    return $EDGE0 - $EDGE_STEP * fi + 0.07 * sin(x * 2.3 + fl * 0.31 + fi * 1.9) + 0.025 * sin(x * 6.1 - fl * 0.53 + fi * 2.7);
}

float rays(float x, float fi, float fl) {
    float a = sin(x * 57.0 + fi * 11.0 + fl * 0.9);
    float b = sin(x * 23.0 - fi * 5.0 - fl * 0.6);
    float c = sin(x * 131.0 + fi * 3.0 + fl * 1.7);
    return 0.55 + 0.25 * a * b + 0.2 * c * c;
}

float hash(float2 g) { return fract(sin(dot(g, float2(12.9898, 78.233))) * 43758.5453); }

half4 main(float2 p) {
    float2 uv = p / res;
    float3 acc = float3(0.0);
    for (int i = 0; i < $LAYERS; i++) {
        float fi = float(i);
        float h = (0.12 + 0.2 * lvl) * (1.0 - 0.22 * fi);
        float d = edgeY(uv.x, fi, flow) - uv.y;
        float up = d >= 0.0 ? exp(-d / h) : exp(d / $UNDER);
        float fold = 0.55 + 0.3 * sin(uv.x * 3.1 + flow * 0.42 + fi * 2.2) + 0.15 * sin(uv.x * 7.7 - flow * 0.29 + fi * 1.3);
        float core = 1.0 - smoothstep(0.0, 0.035, abs(d));
        float3 lc = mix(zc, tc, smoothstep(0.02, h * 1.8, d)) + core * 0.35;
        acc += lc * up * rays(uv.x, fi, flow) * fold * (1.0 - 0.3 * fi);
    }
    float b = (0.5 + 0.5 * lvl) * (1.0 + 0.3 * pulse);
    float3 au = 1.0 - exp(-acc * b * 1.15);
    float3 sky = mix(sky0, sky1, smoothstep(0.0, 1.0, uv.y));
    // stars: one point in some cells of a square grid, only up the sky, hidden where the aurora is bright
    float2 q = float2(uv.x * res.x / res.y, uv.y) * 70.0;
    float2 g = floor(q);
    float2 f = fract(q) - 0.5 - (float2(hash(g + 7.0), hash(g + 19.0)) - 0.5) * 0.6;
    float st = step(0.93, hash(g)) * smoothstep(0.09, 0.0, length(f)) * (1.0 - smoothstep(0.1, 0.75, uv.y));
    st *= 0.6 * (1.0 - clamp(max(au.r, max(au.g, au.b)) * 1.4, 0.0, 1.0));
    float ridge = $RIDGE + 0.025 * sin(uv.x * 5.0 + 1.3) + 0.015 * sin(uv.x * 13.0 + 0.4);
    float under = smoothstep(ridge - 0.002, ridge + 0.002, uv.y);
    float3 c = mix(sky + au + st, gnd, under);
    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
}
"""
}

// ---------------------------------------------------------------- G5 real-gravity sparks

/**
 * G5: a fixed pool of sparks (arrays, nothing allocated per frame). Each lives in a [w] x [h] box, falls along the
 * gravity it is given (screen axes, m/s²), bounces off the walls losing energy, and settles where gravity points.
 * A full pool replaces its oldest spark. Seeded, so a run is the same each time.
 */
class SparkSim(val capacity: Int = 240, seed: Long = 0x5EED5L) {
    val x = FloatArray(capacity)
    val y = FloatArray(capacity)
    val vx = FloatArray(capacity)
    val vy = FloatArray(capacity)
    /** The heart zone each spark was born in (its colour). */
    val zone = IntArray(capacity)
    /** Seconds since birth (the newest glow brightest). */
    val age = FloatArray(capacity)
    var count = 0
        private set
    private var next = 0
    private var rnd = seed

    /** 0..1, the same sequence for the same seed. */
    fun r(): Float { rnd = rnd * 6364136223846793005L + 1442695040888963407L; return ((rnd ushr 33) % 100_000).toFloat() / 100_000f }

    /** A new spark at ([px], [py]) thrown upward a little, in [z]'s colour. */
    fun spawn(px: Float, py: Float, z: Int, speed: Float = 260f) {
        val i = next
        next = (next + 1) % capacity
        if (count < capacity) count++
        val a = (-PI / 2 + (r() - 0.5f) * 1.6).toFloat()
        val v = speed * (0.6f + 0.6f * r())
        x[i] = px; y[i] = py; vx[i] = cos(a) * v; vy[i] = sin(a) * v; zone[i] = z; age[i] = 0f
    }

    /** Throws every spark outward from the middle (a shake). */
    fun burst(w: Float, h: Float, strength: Float = 900f) {
        val cx = w / 2; val cy = h / 2
        for (i in 0 until count) {
            var dx = x[i] - cx; var dy = y[i] - cy
            val d = sqrt(dx * dx + dy * dy)
            if (d < 1f) { dx = r() - 0.5f; dy = r() - 0.5f } else { dx /= d; dy /= d }
            val k = strength * (0.5f + r())
            vx[i] += dx * k; vy[i] += dy * k - strength * 0.3f
        }
    }

    /**
     * One step of [dt] seconds under gravity ([gx], [gy] in m/s², screen axes, x right, y down), [pxPerM] pixels a metre.
     * Walls bounce at 45 % and rub at 2 % a step, so sparks come to rest on the low side.
     */
    fun step(dt: Float, gx: Float, gy: Float, w: Float, h: Float, pxPerM: Float = 120f) {
        val d = dt.coerceIn(0f, 0.05f)
        if (d == 0f) return
        val ax = gx * pxPerM; val ay = gy * pxPerM
        for (i in 0 until count) {
            vx[i] += ax * d; vy[i] += ay * d
            vx[i] *= 0.995f; vy[i] *= 0.995f
            x[i] += vx[i] * d; y[i] += vy[i] * d
            if (x[i] < 0f) { x[i] = 0f; vx[i] = -vx[i] * 0.45f; vy[i] *= 0.98f }
            if (x[i] > w) { x[i] = w; vx[i] = -vx[i] * 0.45f; vy[i] *= 0.98f }
            if (y[i] < 0f) { y[i] = 0f; vy[i] = -vy[i] * 0.45f; vx[i] *= 0.98f }
            if (y[i] > h) { y[i] = h; vy[i] = -vy[i] * 0.45f; vx[i] *= 0.98f }
            age[i] += d
        }
    }

    /** Speed of the fastest spark (px/s): near 0 = everything has settled. */
    fun fastest(): Float { var m = 0f; for (i in 0 until count) m = max(m, sqrt(vx[i] * vx[i] + vy[i] * vy[i])); return m }

    /**
     * The still frame: [n] sparks lying in a heap against the wall gravity points to, the most recent on top (the
     * newest are the brightest), colours from [zones] (oldest first).
     */
    fun settle(n: Int, gx: Float, gy: Float, w: Float, h: Float, gap: Float = 9f, zones: (Int) -> Int) {
        count = 0; next = 0
        val k = min(n, capacity)
        val down = if (abs(gy) >= abs(gx)) (if (gy >= 0) 0 else 1) else (if (gx >= 0) 2 else 3) // 0 bottom, 1 top, 2 right, 3 left
        val span = if (down < 2) w else h
        val perRow = max(1, (span / gap).toInt())
        for (j in 0 until k) {
            val row = j / perRow; val col = j % perRow
            val along = (col + 0.5f + (r() - 0.5f) * 0.6f) * span / perRow
            // a heap: rows get shorter towards the top, so the pile is rounded
            val lift = gap * 0.6f + row * gap * 0.85f + gap * (1f - sin(PI.toFloat() * along / span)) * row / 3f
            spawn(0f, 0f, zones(j), 0f)
            val i = (next - 1 + capacity) % capacity
            when (down) {
                0 -> { x[i] = along; y[i] = h - lift }
                1 -> { x[i] = along; y[i] = lift }
                2 -> { x[i] = w - lift; y[i] = along }
                else -> { x[i] = lift; y[i] = along }
            }
            vx[i] = 0f; vy[i] = 0f; age[i] = (k - j) * 0.4f
        }
    }

    companion object {
        /** Where gravity points, in words (the still frame's line). */
        fun downWords(gx: Float, gy: Float): String = when {
            abs(gx) < 1f && abs(gy) < 1f -> "flat: no way is down"
            abs(gy) >= abs(gx) -> if (gy > 0) "to the bottom of the screen" else "to the top of the screen"
            else -> if (gx > 0) "to the right edge" else "to the left edge"
        }

        /** Phone sensor axes (x right, y up the screen) to the screen's (x right, y down): gravity falls toward −y. */
        fun toScreen(ax: Float, ay: Float): Pair<Float, Float> = -ax to ay
    }
}

/** G5: a shake = linear acceleration over [thresholdG] g, at most one every [gapS] seconds. */
class ShakeDetect(private val thresholdG: Float = 2.2f, private val gapS: Float = 0.6f) {
    private var last = -1e9

    fun feed(tS: Double, linearMs2: Float): Boolean {
        if (linearMs2 < thresholdG * 9.81f) return false
        if (tS - last < gapS) return false
        last = tS
        return true
    }
}

/** A first-order low-pass (the accelerometer's slow part = gravity, on phones without a gravity sensor). */
class LowPass(private val alpha: Float = 0.8f) {
    private var v: FloatArray? = null
    fun feed(x: Float, y: Float, z: Float): FloatArray {
        val o = v ?: floatArrayOf(x, y, z).also { v = it; return it }
        o[0] = alpha * o[0] + (1 - alpha) * x; o[1] = alpha * o[1] + (1 - alpha) * y; o[2] = alpha * o[2] + (1 - alpha) * z
        return o
    }
}

// ---------------------------------------------------------------- G17 music from your heart

/** A key: its name, the root note (Hz) and the five notes of its pentatonic scale (semitones above the root). */
data class MusicKey(val name: String, val rootHz: Double, val steps: IntArray)

object HeartMusic {
    private val MINOR = intArrayOf(0, 3, 5, 7, 10)
    private val MAJOR = intArrayOf(0, 2, 4, 7, 9)

    /** Each zone its own key: calm minor keys low down, brighter major keys as the effort rises. */
    val KEYS = listOf(
        MusicKey("A minor", 220.00, MINOR),   // below zones
        MusicKey("C major", 261.63, MAJOR),   // zone 1 warm-up
        MusicKey("D minor", 293.66, MINOR),   // zone 2 easy
        MusicKey("E major", 329.63, MAJOR),   // zone 3 aerobic
        MusicKey("F♯ minor", 369.99, MINOR),  // zone 4 threshold
        MusicKey("A major", 440.00, MAJOR),   // zone 5 max
    )

    fun key(zone: Int): MusicKey = KEYS[zone.coerceIn(0, KEYS.lastIndex)]

    /** One beat of the music = one heartbeat. */
    fun beatSec(bpm: Int): Double = 60.0 / bpm.coerceIn(30, 220)

    /** The phone's steps a minute make the drums: one kick a step; none below 40 (not walking). */
    fun stepSec(spm: Int?): Double? = spm?.takeIf { it >= 40 }?.let { 60.0 / it.coerceAtMost(240) }

    /** The scale degree (0..4) played on beat [n]: a slow walking tune that rises and falls, the same every time. */
    fun degree(n: Long): Int {
        val bar = (n / 8).toInt()
        val inBar = (n % 8).toInt()
        val shape = intArrayOf(0, 2, 4, 2, 3, 1, 2, 0)
        return (shape[inBar] + (bar % 3)) % 5
    }

    /** The note on beat [n] in [key] (Hz): an octave up on every fourth bar's second half. */
    fun noteHz(key: MusicKey, n: Long): Double {
        val oct = if ((n / 8) % 4 == 3L && n % 8 >= 4) 2.0 else 1.0
        return key.rootHz * 2.0.pow(key.steps[degree(n)] / 12.0) * oct
    }

    /** The name of scale degree [degree] (0..4) in [key] ("C", "E" ...), for the stage. */
    fun noteName(key: MusicKey, degree: Int): String {
        val names = listOf("A", "A♯", "B", "C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯")
        val rootIdx = ((12 * kotlin.math.ln(key.rootHz / 220.0) / kotlin.math.ln(2.0)).roundToInt() % 12 + 12) % 12
        return names[(rootIdx + key.steps[degree.coerceIn(0, 4)]) % 12]
    }
}

/**
 * G17: the music, a block at a time (16-bit mono at [rate]): a soft pad on the key's root and fifth, a plucked note on
 * every heartbeat, a kick on every step and a hat between steps. [bpm], [zone], [spm] may change between blocks (the
 * next beat and the next step take them). Pure: the same inputs give the same samples.
 */
class HeartSynth(val rate: Int = Sonic.RATE) {
    @Volatile var bpm: Int = 60
    @Volatile var zone: Int = 0
    @Volatile var spm: Int? = null

    private var i = 0L
    private var nextBeat = 0L
    private var beatN = -1L
    private var noteAt = -1_000_000L
    private var noteHz = 220.0
    private var nextStep = 0L
    private var kickAt = -1_000_000L
    private var hatAt = -1_000_000L
    private var hatDue = -1L
    private var padPh = 0.0
    private var padPh2 = 0.0
    private var notePh = 0.0
    private var kickPh = 0.0
    private var noise = 0x1234567L
    /** Counts for the tests: notes plucked, kicks, the key in use. */
    var notes = 0L; private set
    var kicks = 0L; private set
    var keyName = HeartMusic.key(0).name; private set

    fun render(out: ShortArray, n: Int = out.size) {
        for (k in 0 until n) {
            val key = HeartMusic.key(zone)
            if (i >= nextBeat) {
                beatN++
                noteHz = HeartMusic.noteHz(key, beatN)
                keyName = key.name
                noteAt = i; notePh = 0.0; notes++
                nextBeat = i + (HeartMusic.beatSec(bpm) * rate).toLong()
            }
            val st = HeartMusic.stepSec(spm)
            if (st == null) nextStep = i + rate / 4
            else if (i >= nextStep) {
                kickAt = i; kickPh = 0.0; kicks++
                val len = (st * rate).toLong()
                hatDue = i + len / 2
                nextStep = i + len
            }
            if (hatDue in 0..i) { hatAt = i; hatDue = -1 }
            var v = 0.0
            // the pad: root and fifth, quiet, slowly breathing with the heart
            val pf = key.rootHz / 2
            padPh += 2 * PI * pf / rate; padPh2 += 2 * PI * pf * 1.5 / rate
            v += 0.06 * (sin(padPh) + 0.6 * sin(padPh2)) * (0.8 + 0.2 * sin(2 * PI * i / (HeartMusic.beatSec(bpm) * rate * 4)))
            // the plucked note on each beat
            val nu = (i - noteAt).toDouble() / rate
            if (nu < 1.6) {
                notePh += 2 * PI * noteHz / rate
                val env = (1 - exp(-nu * 400)) * exp(-nu * 3.2)
                v += 0.22 * env * (sin(notePh) + 0.3 * sin(2 * notePh) * exp(-nu * 6))
            }
            // the kick on each step: a falling sine
            val ku = (i - kickAt).toDouble() / rate
            if (ku < 0.25) {
                kickPh += 2 * PI * (50 + 90 * exp(-ku * 30)) / rate
                v += 0.35 * exp(-ku * 18) * sin(kickPh)
            }
            // the hat between steps: a short burst of seeded noise
            val hu = (i - hatAt).toDouble() / rate
            if (hu < 0.05) {
                noise = noise * 6364136223846793005L + 1442695040888963407L
                v += 0.05 * exp(-hu * 90) * (((noise ushr 33) % 2000) / 1000.0 - 1.0)
            }
            out[k] = (v.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort()
            i++
        }
    }
}

// ---------------------------------------------------------------- G19 depth cards

/** One card of today's numbers: what, its value and unit, where it comes from, and the screen it opens (IA.md id). */
data class DepthCard(val id: String, val title: String, val value: String, val unit: String, val source: String, val route: String)

/** 6.0 C-56: today's steps for Show, as every screen reads them (StepsNow on the system clock). */
internal fun stepsToday(s: UiState): Long? {
    val zone = java.time.ZoneId.systemDefault()
    return StepsNow.steps(s, DayClock.today(java.time.Clock.system(zone)), zone)
}

object DepthStack {
    /** Today's numbers that exist now, most alive first; a missing number has no card. */
    fun cards(s: UiState, live: Boolean): List<DepthCard> = listOfNotNull(
        s.bpm?.takeIf { live }?.let { DepthCard("live", "Heart now", "$it", "bpm", "Your band, live", "live") },
        // 6.0 C-56: the one steps number (StepsNow, today's read with the phone's after it)
        stepsToday(s)?.let { DepthCard("steps", "Steps today", Fmt.count(it), "", "Your band, through Health Connect", "steps") },
        s.day?.restingHr?.let { DepthCard("rest", "Resting heart rate", "$it", "bpm", "Your band, today", "history") },
        s.day?.sleepMin?.let { DepthCard("sleep", "Last night", Fmt.dur(it), "", "Your band's sleep", "night") },
        s.insight?.readiness?.let { DepthCard("ready", "Readiness", "${it.score}", "of 100", "Worked out by Air Live from your band", "readiness") },
    )

    /**
     * The phone's tilt from its rotation vector (a unit quaternion x, y, z, w): pitch (forward / back) and roll (side to
     * side) in degrees.
     */
    fun tilt(x: Float, y: Float, z: Float, w: Float): Pair<Float, Float> {
        val sinP = (2 * (w * x + y * z)).coerceIn(-1f, 1f)
        val pitch = Math.toDegrees(asin(sinP.toDouble())).toFloat()
        val roll = Math.toDegrees(atan2(2.0 * (w * y - z * x), 1.0 - 2.0 * (x * x + y * y))).toFloat()
        return pitch to roll
    }

    /** The cards turn at most this far (degrees): past it they would show their edge. */
    const val MAX_TURN = 24f

    /** How far a card turns for a tilt measured from where the phone was held when the screen opened. */
    fun turn(now: Float, ref: Float): Float = ((now - ref) * 0.8f).coerceIn(-MAX_TURN, MAX_TURN)

    /** Cards deeper in the stack slide further for the same turn (parallax), in dp. */
    fun shift(turnDeg: Float, depth: Int): Float = turnDeg * (0.6f + depth * 0.55f)
}

// ---------------------------------------------------------------- G21 camera view

object CamWords {
    /** What floats over the camera: live heart rate, zone, today's steps (only those that exist). */
    fun lines(s: UiState, live: Boolean): List<Pair<String, String>> = listOfNotNull(
        if (live && s.bpm != null) "Heart now" to "${s.bpm} bpm" else "Heart now" to "No reading",
        s.bpm?.takeIf { live }?.let { b -> s.zones?.let { z -> z.zoneOf(b).let { "Zone" to (if (it == 0) "Below zones" else "Zone $it · ${ZONE_WORDS[it]}") } } },
        stepsToday(s)?.let { "Steps today" to Fmt.count(it) },
    )
}

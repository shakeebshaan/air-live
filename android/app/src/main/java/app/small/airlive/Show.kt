package app.small.airlive

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.VibrationEffect
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.2 "Show": the pure parts the G ideas share. Skins (G20) and the sky's phase (G15) for the theme, the slow-phone watch
 * that turns Show's motion off by itself (G20), the zone shift and the moments' types (G12, G13, G18), the buzz language
 * (G18), and the chart's feel (G22) and tone (G23). Nothing here reads a sensor or the network.
 */

// ---------------------------------------------------------------- G20 skins

/** G20: the app's skins, all inside CLEAR's colours: the accent changes, nothing else; Black saver is pure black (dark only, OLED). */
enum class Skin(val label: String, val line: String) {
    CLEAR("Clear", "The standard colours"),
    NEON("Neon", "The green accent"),
    BLOOD("Blood", "The red accent"),
    ICE("Ice", "The cold blue accent"),
    BLACK("Black saver", "Pure black, saves power on OLED screens"),
}

// ---------------------------------------------------------------- G15 the real sky

enum class SkyPhase(val words: String) { NIGHT("night"), DAWN("sunrise"), DAY("daylight"), DUSK("sunset") }

object SkyNow {
    /** Dawn and dusk last this long either side of sunrise and sunset. */
    const val EDGE_MS = 40 * 60_000L

    /** G15: the sky's phase at [nowMs] where the phone is (NOAA sunrise and sunset, D13); null = polar day or night. */
    fun phase(nowMs: Long, lat: Double, lon: Double, zone: ZoneId): SkyPhase? {
        val date = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val (rise, set) = Sun.times(date, lat, lon, zone) ?: return null
        return when {
            kotlin.math.abs(nowMs - rise) <= EDGE_MS -> SkyPhase.DAWN
            kotlin.math.abs(nowMs - set) <= EDGE_MS -> SkyPhase.DUSK
            nowMs in rise..set -> SkyPhase.DAY
            else -> SkyPhase.NIGHT
        }
    }

    /** A rough place for the sky: the phone's last fix, else where the band was last linked; null = none yet. */
    fun place(s: UiState): Pair<Double, Double>? {
        val la = s.lat; val lo = s.lon
        if (la != null && lo != null) return la to lo
        return s.trail.bandSpot?.let { it.second to it.third }
    }

    fun of(s: UiState, nowMs: Long, zone: ZoneId): SkyPhase? = place(s)?.let { (la, lo) -> phase(nowMs, la, lo, zone) }

    /** G15: rain on screen while the last weather reading (D14, under 2 hours old) has rain falling. */
    fun raining(wx: Wx?, nowMs: Long): Boolean = wx?.rain != null && wx.rain > 0.0 && nowMs - wx.t < 2 * 3_600_000L
}

// ---------------------------------------------------------------- G15 sky colours (5.2 G-d, its own switch, off by default)

/** The sun's height over the horizon where the phone is: NOAA's approximation (as [Sun.times]), at the minute asked. */
object SunAngle {
    /** Degrees above the horizon (below = negative) at [nowMs], and true while the sun is still rising (before solar noon). */
    fun at(nowMs: Long, lat: Double, lon: Double): Pair<Double, Boolean> {
        val t = Instant.ofEpochMilli(nowMs).atZone(java.time.ZoneOffset.UTC)
        val hour = t.hour + t.minute / 60.0 + t.second / 3600.0
        val g = 2 * PI / 365 * (t.dayOfYear - 1 + (hour - 12) / 24)
        val eqTime = 229.18 * (0.000075 + 0.001868 * cos(g) - 0.032077 * sin(g) - 0.014615 * cos(2 * g) - 0.040849 * sin(2 * g))
        val decl = 0.006918 - 0.399912 * cos(g) + 0.070257 * sin(g) - 0.006758 * cos(2 * g) + 0.000907 * sin(2 * g) - 0.002697 * cos(3 * g) + 0.00148 * sin(3 * g)
        val solarMin = hour * 60 + eqTime + 4 * lon // true solar time
        val haDeg = ((solarMin / 4 - 180) % 360 + 540) % 360 - 180 // the hour angle, -180..180 (0 = solar noon)
        val phi = Math.toRadians(lat)
        val cosZ = (sin(phi) * sin(decl) + cos(phi) * cos(decl) * cos(Math.toRadians(haDeg))).coerceIn(-1.0, 1.0)
        return 90 - Math.toDegrees(acos(cosZ)) to (haDeg < 0)
    }
}

/** The top bar's and the ground's colours under Sky colours, with the words for what the sky is doing. */
@Immutable
data class SkyTone(val bar: Color, val ground: Color, val words: String)

/**
 * 5.2 G15 "colours that follow sunrise, daylight and sunset": the top bar and the ground take a tint from the sun's height
 * where you are. Rose round sunrise, amber round sunset (a plum glow once Sky has turned dark: orange over near-black
 * reads as brown), most at 2 degrees up, none 9 degrees either side, a faint
 * blue by day (from 6 degrees up, full at 20), nothing at night. Light or dark still comes from Sky's phase; the cards
 * and the text keep CLEAR's colours (ShowTest checks the contrast at every height, in every skin).
 */
object SkyTint {
    val DAWN_LIGHT = Color(0xFFFF967A); val DAWN_DARK = Color(0xFFE0766A)
    val DUSK_LIGHT = Color(0xFFFF9848); val DUSK_DARK = Color(0xFFC85A86)
    val DAY_LIGHT = Color(0xFF79B4F2); val DAY_DARK = Color(0xFF3C7CC4)
    const val BAR_LIGHT = 0.26f; const val BAR_DARK = 0.30f
    const val GROUND_LIGHT = 0.10f; const val GROUND_DARK = 0.12f

    /** How warm the sky is at [elev] degrees: 1 at 2 degrees up, 0 at 9 degrees either side. */
    fun warm(elev: Double): Float = (1 - abs(elev - 2) / 9).coerceIn(0.0, 1.0).toFloat()

    /** How blue the daylight is: 0 up to 6 degrees, 1 from 20. */
    fun day(elev: Double): Float = ((elev - 6) / 14).coerceIn(0.0, 1.0).toFloat()

    /** The tone at [elev] degrees ([rising] = the morning side) over the theme [base]; null at night (no tint). */
    fun tone(elev: Double, rising: Boolean, base: AirColors): SkyTone? {
        val w = warm(elev); val d = day(elev)
        val k = max(w, d)
        if (k <= 0f) return null
        val dark = base.dark
        val warmC = if (rising) (if (dark) DAWN_DARK else DAWN_LIGHT) else (if (dark) DUSK_DARK else DUSK_LIGHT)
        val sky = lerp(if (dark) DAY_DARK else DAY_LIGHT, warmC, w / (w + d))
        return SkyTone(
            bar = lerp(base.surface, sky, k * (if (dark) BAR_DARK else BAR_LIGHT)),
            ground = lerp(base.bg, sky, k * (if (dark) GROUND_DARK else GROUND_LIGHT)),
            words = if (w < d) "daylight" else if (rising) "sunrise" else "sunset",
        )
    }

    /** The tone now where the phone is (null = no place yet, or night). */
    fun now(s: UiState, nowMs: Long, base: AirColors): SkyTone? =
        SkyNow.place(s)?.let { (la, lo) -> SunAngle.at(nowMs, la, lo).let { (e, up) -> tone(e, up, base) } }
}

// ---------------------------------------------------------------- G4 liquid rings (5.2 G-d)

/** 5.2 G4: goal rings as round vessels of liquid. Levels in radius units: -1 = the bottom, 0 = the middle, 1 = the top. */
object LiquidRing {
    /** The share of the vessel below a level line at [h]: a circular segment, (theta - sin theta) / 2 pi. */
    fun area(h: Float): Float {
        val th = 2 * acos(-h.coerceIn(-1f, 1f).toDouble())
        return ((th - sin(th)) / (2 * PI)).toFloat()
    }

    /**
     * The level that holds [fill] (0..1) of the vessel, by halving (area grows with the level). A circle's segment
     * depends only on the line's distance from the centre, so a tilted surface through the same distance holds the same
     * liquid: the level stays true at any tilt.
     */
    fun level(fill: Float): Float {
        val f = fill.coerceIn(0f, 1f)
        if (f <= 0f) return -1f
        if (f >= 1f) return 1f
        var lo = -1f; var hi = 1f
        repeat(40) { val m = (lo + hi) / 2; if (area(m) < f) lo = m else hi = m }
        return (lo + hi) / 2
    }

    /** How full a goal's vessel is (over the goal = full); null with no reading or no goal. */
    fun fill(value: Double?, goal: Double?): Float? =
        if (value == null || goal == null || goal <= 0.0) null else (value / goal).toFloat().coerceIn(0f, 1f)

    /**
     * The surface's tilt (radians, 0 = level with the screen's bottom edge) for gravity on the screen's axes (x right,
     * y down: [SparkSim.toScreen]). A phone lying nearly flat has almost no gravity in the screen: the last tilt holds.
     */
    fun tilt(gx: Float, gy: Float, last: Float): Float = if (hypot(gx, gy) < 1.5f) last else atan2(gx, gy)
}

/**
 * 5.2 G4: the liquid's surface as a damped spring. The tilt follows gravity with a lag and an overshoot (it sloshes past
 * level and back); its swing and any sideways jolt (a shake) raise a standing wave that dies away in about 2 s.
 */
class Slosh(private val stiff: Float = 40f, private val damp: Float = 4.6f) {
    /** The surface's tilt, radians. */
    var angle = 0f; private set
    var vel = 0f; private set
    /** The standing wave's height, radius units. */
    var wave = 0f; private set
    var phase = 0f; private set

    /** Straight to [target], still (a still frame, or the first reading). */
    fun snap(target: Float) { angle = target; vel = 0f; wave = 0f }

    /** One step of [dt] seconds towards [target] radians; [push] = the phone's sideways acceleration (m/s², screen x). */
    fun step(dt: Float, target: Float, push: Float = 0f) {
        val h = dt.coerceIn(0f, 1f / 30f)
        val acc = stiff * wrap(target - angle) - damp * vel - push * PUSH
        vel += acc * h
        angle = wrap(angle + vel * h)
        wave = min(MAX_WAVE, wave * exp(-h / WAVE_TAU) + abs(acc) * h * WAVE_GAIN + abs(push) * h * SHAKE_GAIN)
        phase = ((phase + h * WAVE_W) % (2 * PI)).toFloat()
    }

    /** The surface's height above the level line at [x] (-1..1 across the vessel), radius units. */
    fun surface(x: Float): Float = surface(x, wave, phase)

    companion object {
        const val PUSH = 0.35f
        const val MAX_WAVE = 0.22f
        const val WAVE_TAU = 0.7f
        const val WAVE_GAIN = 0.012f
        const val SHAKE_GAIN = 0.05f
        const val WAVE_W = 9f

        /** The first two sloshing modes: one side up and the other down, and a shorter ripple; both cancel out across the vessel. */
        fun surface(x: Float, wave: Float, phase: Float): Float =
            wave * (sin(PI * x / 2).toFloat() * cos(phase) + 0.35f * sin(PI * x * 1.5).toFloat() * cos(phase * 1.8f + 1f))

        fun wrap(a: Float): Float { var r = a % (2 * PI).toFloat(); if (r > PI) r -= (2 * PI).toFloat(); if (r < -PI) r += (2 * PI).toFloat(); return r }
    }
}

// ---------------------------------------------------------------- G20 lite when slow

/**
 * G20: watches Show's own animation clock. When more than [share] of the last [window] frames took over 1.5x the
 * display's frame time, the phone is running slow and Show stops moving (until Motion is switched on again).
 */
class SlowWatch(private val window: Int = 120, private val share: Double = 0.25) {
    private val late = BooleanArray(window)
    private var n = 0
    private var lateCount = 0

    /** One frame of [dtNs] at [hz]; true once the phone counts as slow. */
    fun frame(dtNs: Long, hz: Float): Boolean {
        if (dtNs <= 0 || dtNs > 1_000_000_000L) return false // the first frame or a pause: no measure
        val budget = 1e9 / max(30f, hz)
        val isLate = dtNs > budget * 1.5
        val i = n % window
        if (n >= window && late[i]) lateCount--
        late[i] = isLate
        if (isLate) lateCount++
        n++
        return n >= window && lateCount > window * share
    }

    fun reset() { late.fill(false); n = 0; lateCount = 0 }
}

/** G20: the app-wide lite state: battery saver, or Show found the phone slow (with Lite when slow on). */
object Lite {
    var saver by mutableStateOf(false)
    var slow by mutableStateOf(false)
    /** 5.1.3: Android says the phone is warm or hot (HeatPart): motion off, as with battery saver. */
    var hot by mutableStateOf(false)
    private val watch = SlowWatch()

    val on: Boolean get() = saver || slow || hot

    fun frame(dtNs: Long, hz: Float, enabled: Boolean) {
        if (!enabled || slow) return
        if (watch.frame(dtNs, hz)) slow = true
    }

    fun reset() { slow = false; watch.reset() }
}

// ---------------------------------------------------------------- G12 / G13 / G18 moments

/**
 * The zone a heart rate has held: a change counts only once the new zone has held [holdS] seconds, so a reading that
 * flickers across a boundary makes no moment. Returns the new zone when a change is confirmed.
 */
class ZoneShift(private val holdS: Int = 15) {
    var zone: Int? = null
        private set
    private var cand: Int? = null
    private var since = 0L

    /** One reading's zone (null = no live reading: the watch starts over); the confirmed new zone or null. */
    fun feed(tS: Long, z: Int?): Int? {
        if (z == null) { cand = null; return null }
        if (zone == null) { zone = z; cand = null; return null }
        if (z == zone) { cand = null; return null }
        if (z != cand) { cand = z; since = tS; return null }
        if (tS - since >= holdS) { zone = z; cand = null; return z }
        return null
    }
}

enum class MomentKind { ZONE_UP, ZONE_DOWN, TOP_ZONE, REST, GOAL, RECORD }

/** One moment: what happened, the zone it is about (0 = below zone 1), when, its words and a counter (same moment twice). */
data class Moment(val kind: MomentKind, val zone: Int, val at: Long, val words: String, val n: Int)

enum class BuzzKind(val label: String) { ZONE_UP("Zone up"), ZONE_DOWN("Zone down"), GOAL("Goal reached"), ALERT("Alert") }

/** G18: a vibration for each kind, told apart without looking: rising, falling, a quick triple and a long, and firm pulses. */
object BuzzLang {
    fun pattern(k: BuzzKind): LongArray = when (k) {
        BuzzKind.ZONE_UP -> longArrayOf(0, 60, 70, 90, 70, 140)
        BuzzKind.ZONE_DOWN -> longArrayOf(0, 140, 70, 90, 70, 60)
        BuzzKind.GOAL -> longArrayOf(0, 60, 60, 60, 60, 60, 120, 320)
        BuzzKind.ALERT -> Buzz.HEART
    }

    /** Strengths (0 = pause) for phones that can set them: up rises, down falls. */
    fun amps(k: BuzzKind): IntArray? = when (k) {
        BuzzKind.ZONE_UP -> intArrayOf(0, 90, 0, 170, 0, 255)
        BuzzKind.ZONE_DOWN -> intArrayOf(0, 255, 0, 170, 0, 90)
        BuzzKind.GOAL -> intArrayOf(0, 200, 0, 200, 0, 200, 0, 255)
        BuzzKind.ALERT -> null
    }

    fun kindOf(m: MomentKind): BuzzKind? = when (m) {
        MomentKind.ZONE_UP, MomentKind.TOP_ZONE -> BuzzKind.ZONE_UP
        MomentKind.ZONE_DOWN, MomentKind.REST -> BuzzKind.ZONE_DOWN
        MomentKind.GOAL, MomentKind.RECORD -> BuzzKind.GOAL
    }
}

// ---------------------------------------------------------------- G22 feel the chart

object ChartFeel {
    /** Where [v] sits between [lo] and [hi], 0..1. */
    fun frac(v: Double, lo: Double, hi: Double): Float = if (hi <= lo) 0.5f else ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f)

    /** The strength for a value: never so weak it cannot be felt, the top value at full strength. */
    fun amp(frac: Float): Int = (40 + 215 * frac.coerceIn(0f, 1f).toDouble().pow(1.5)).roundToInt().coerceIn(1, 255)

    /** One short pulse for a value; phones without strength control tick instead. */
    fun pulse(ctx: Context, view: View, frac: Float) {
        try {
            val v = Buzz.vibrator(ctx)
            if (v.hasAmplitudeControl()) v.vibrate(VibrationEffect.createOneShot(22, amp(frac)))
            else view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        } catch (_: Exception) {}
    }
}

// ---------------------------------------------------------------- G23 hear the chart

object ChartTone {
    const val LOW_HZ = 220.0
    const val HIGH_HZ = 880.0

    /** A value's pitch: two octaves from 220 to 880 Hz, equal steps for equal changes (log scale). */
    fun freq(frac: Float): Double = LOW_HZ * 2.0.pow(2.0 * frac.coerceIn(0f, 1f))

    /** The frequency a pitch stands for, back again (tests). */
    fun fracOf(f: Double): Float = (ln(f / LOW_HZ) / ln(2.0) / 2.0).toFloat()

    /**
     * The chart read out as one tone, left to right, in [seconds]: each slot its pitch, glided between neighbours, a gap
     * silent (with soft fades so nothing clicks), a short tick at each start so the listener can count the slots.
     */
    fun pcm(values: List<Double?>, seconds: Double = 3.0, rate: Int = Sonic.RATE): ShortArray {
        val nums = values.filterNotNull()
        if (nums.isEmpty()) return ShortArray(0)
        val lo = nums.min(); val hi = nums.max()
        val n = (rate * seconds).toInt()
        val per = n.toDouble() / values.size
        val out = ShortArray(n)
        var phase = 0.0
        var gain = 0.0
        for (i in 0 until n) {
            val slot = min(values.size - 1, (i / per).toInt())
            val v = values[slot]
            val target = if (v == null) 0.0 else 1.0
            gain += (target - gain) * 0.004 // about 5 ms to fade in or out
            val f = if (v == null) null else {
                val u = (i - slot * per) / per
                val next = values.getOrNull(slot + 1)
                val a = freq(frac(v, lo, hi)); val b = next?.let { freq(frac(it, lo, hi)) } ?: a
                a + (b - a) * smooth(u)
            }
            if (f != null) phase += 2 * PI * f / rate
            val u = i - slot * per
            val tick = if (values.size <= 60 && u < rate * 0.006) 0.25 * exp(-u / (rate * 0.0015)) else 0.0
            val s = 0.32 * gain * (sin(phase) + 0.2 * sin(2 * phase)) + tick * (if (v == null) 0.0 else 1.0)
            val fade = min(1.0, min(i, n - 1 - i) / (rate * 0.02))
            out[i] = (s * fade).coerceIn(-1.0, 1.0).let { (it * Short.MAX_VALUE).toInt().toShort() }
        }
        return out
    }

    private fun frac(v: Double, lo: Double, hi: Double) = ChartFeel.frac(v, lo, hi)
    /** The pitch holds for most of a slot and glides to the next one over its last 30 %. */
    private fun smooth(u: Double): Double { val x = ((u - 0.7) / 0.3).coerceIn(0.0, 1.0); return x * x * (3 - 2 * x) }
}

// ---------------------------------------------------------------- one sound at a time, made in code

/** Plays one made-in-code sound (16-bit mono PCM at Sonic.RATE); a new one stops the last. */
object PcmPlayer {
    private var track: AudioTrack? = null

    @Synchronized
    fun play(pcm: ShortArray) {
        stop()
        if (pcm.isEmpty()) return
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Sonic.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
        t.write(pcm, 0, pcm.size)
        t.setNotificationMarkerPosition(pcm.size)
        t.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
            override fun onMarkerReached(a: AudioTrack?) { synchronized(this@PcmPlayer) { if (track === a) stop() } }
            override fun onPeriodicNotification(a: AudioTrack?) {}
        })
        t.play()
        track = t
    }

    @Synchronized
    fun stop() {
        track?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        track = null
    }
}

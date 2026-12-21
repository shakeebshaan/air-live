package app.small.airlive

import android.content.Context
import android.hardware.Sensor
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Air Live 4.4 the phone's own sensing. C15 step metronome, C16 bed motion, C18 where the phone is, C19 indoor pace and
 * C20 shake to mark are the [PhoneSense] part of the outside hub ([Out]); C17 3-minute step test and C21 flip to start
 * run as heart tests ([LabTest], through [Lab]). This file holds the pure parts (each tested on made-up readings) and the
 * part's state; SenseAndroid.kt listens to the sensors, plays the clicks and keeps the files. Everything stays on the
 * phone. Heart values come from the band only; what the phone counts is said to be counted by the phone.
 */

// ---------------------------------------------------------------- state and commands

/** C18: where the phone is. */
enum class PhoneSpot(val word: String, val line: String) {
    POCKET("In a pocket", "dark and covered"),
    HAND("In your hand", "lit and moving a little all the time"),
    BAG("In a bag", "dark, but not pressed against anything"),
    DESK("On a desk", "lying still on something firm"),
}

/** C15: one metronome run kept for the "where your heart works least" list. */
data class MetroRun(val at: Long, val target: Int, val cadence: Int, val beatsPerStep: Double, val minutes: Int) {
    fun line() = "$at;$target;$cadence;${"%.3f".format(java.util.Locale.US, beatsPerStep)};$minutes"

    companion object {
        fun parse(s: String): MetroRun? {
            val p = s.split(';')
            if (p.size < 5) return null
            return try { MetroRun(p[0].toLong(), p[1].toInt(), p[2].toInt(), p[3].toDouble(), p[4].toInt()) } catch (_: Exception) { null }
        }

        fun list(s: String?): List<MetroRun> = s.orEmpty().split('|').mapNotNull { parse(it) }
        fun join(l: List<MetroRun>): String = l.joinToString("|") { it.line() }
    }
}

data class MetroUi(
    val on: Boolean = false,
    val target: Int = SenseMath.METRO_DEFAULT,
    val since: Long? = null,
    /** The last 10 s of steps, counted by the phone (null = not enough steps yet). */
    val cadence: Int? = null,
    /** The band's live bpm ÷ the cadence (null without a fresh bpm or a cadence). */
    val beatsPerStep: Double? = null,
    val steps: Int = 0,
    val runs: List<MetroRun> = emptyList(),
    val why: String? = null,
)

/** C16: one night of tosses: [counts] = tosses in each minute from [start]. */
data class BedNight(val start: Long, val end: Long, val counts: IntArray) {
    val tosses: Int get() = counts.sum()
    fun line() = "$start,$end," + counts.joinToString(" ")

    /** Tosses in each [minutes]-long block from [from] (epoch ms) for [blocks] blocks (0 outside the night). */
    fun blocks(from: Long, blocks: Int, minutes: Int = 10): IntArray = IntArray(blocks) { b ->
        var n = 0
        val a = from + b * minutes * 60_000L
        for (m in 0 until minutes) {
            val i = ((a + m * 60_000L - start) / 60_000L).toInt()
            if (i in counts.indices) n += counts[i]
        }
        n
    }

    override fun equals(other: Any?) = other is BedNight && other.start == start && other.end == end && other.counts.contentEquals(counts)
    override fun hashCode() = (start * 31 + end).hashCode() * 31 + counts.contentHashCode()

    companion object {
        fun parse(s: String): BedNight? {
            val p = s.trim().split(',', limit = 3)
            if (p.size < 3) return null
            return try {
                BedNight(p[0].toLong(), p[1].toLong(), if (p[2].isBlank()) IntArray(0) else p[2].trim().split(' ').map { it.toInt() }.toIntArray())
            } catch (_: Exception) { null }
        }
    }
}

data class BedUi(val on: Boolean = false, val since: Long? = null, val tosses: Int = 0, val nights: List<BedNight> = emptyList(), val why: String? = null)

/** C19: the stride walk outdoors and the indoor session. */
data class PaceUi(
    /** Metres a step: calibrated, else from the Google Health profile, else null. */
    val strideM: Double? = null,
    /** "calibrated" / "profile". */
    val strideFrom: String? = null,
    val strideAt: Long? = null,
    val calibrating: Boolean = false,
    val calM: Double = 0.0,
    val calSteps: Int = 0,
    /** The GPS accuracy of the newest fix (m). */
    val calAcc: Float? = null,
    val indoor: Boolean = false,
    val since: Long? = null,
    val steps: Int = 0,
    val cadence: Int? = null,
    val why: String? = null,
) {
    val distM: Double? get() = strideM?.let { it * steps }
    val kmh: Double? get() = strideM?.let { st -> cadence?.let { SenseMath.kmh(it, st) } }
}

/** C20: the last marker and how many today. */
data class MarkUi(val lastAt: Long? = null, val today: Int = 0, val how: String? = null)

data class SenseUi(
    val place: PhoneSpot? = null,
    val placeAt: Long = 0L,
    /** The place sensors this phone lacks ("light"), shown under the place. */
    val placeMissing: List<String> = emptyList(),
    val metro: MetroUi = MetroUi(),
    val bed: BedUi = BedUi(),
    val pace: PaceUi = PaceUi(),
    val mark: MarkUi = MarkUi(),
)

sealed interface SenseCmd {
    data class Metro(val on: Boolean) : SenseCmd
    data class MetroTarget(val spm: Int) : SenseCmd
    data object MetroForget : SenseCmd
    data class Bed(val on: Boolean) : SenseCmd
    data class DeleteNight(val start: Long) : SenseCmd
    /** C19: the 400 m stride walk outdoors. */
    data class Calibrate(val on: Boolean) : SenseCmd
    data class Indoor(val on: Boolean) : SenseCmd
    data object ForgetStride : SenseCmd
    /** C20: a marker now (the section's button), or name the last one. */
    data object Mark : SenseCmd
    data class NameMark(val at: Long, val kind: NoteKind) : SenseCmd
}

/** The part's switches and small settings in [OutUi.prefs]. */
object SenseKeys {
    const val METRO_TARGET = "c15.spm"
    const val METRO_RUNS = "c15.runs"
    const val STRIDE = "c19.stride"
    const val STRIDE_AT = "c19.strideAt"
    const val SHAKE = "c20.on"
    const val VOLUME = "c20.key"
    /** 5.2 B6: volume down marks during a recording with the screen off (off unless switched on). */
    const val VOLUME_OFF = "c20.keyOff"
    /** C18: "<desk since>,<seen at>" while the phone was last seen lying on a desk. */
    const val DESK = "c18.desk"
}

// ---------------------------------------------------------------- the part

/**
 * The 4.4 phone sensing part of the [Out] hub. It only routes: the Android side (SenseAndroid.kt, [SenseDroid]) does
 * the listening once [init] has run; in plain JVM tests nothing listens.
 */
object PhoneSense : OutPart {
    /** Set by SenseAndroid.kt on the phone. */
    internal var droid: SenseHooks? = null

    override fun init(app: Context) { droid = SenseDroid.also { it.init(app) } }
    override fun onSecond(now: Long, s: UiState) { droid?.second(now, s) }
    override fun onKey(code: Int, down: Boolean, repeat: Int): Boolean = droid?.key(code, down, repeat) == true
    override fun cmd(c: OutCmd) { if (c is OutCmd.Sense) droid?.cmd(c.c) }
    override fun stopHolds() {
        droid?.stopAll()
        // round 7 C-165: the notification's Stop ends a circuit that holds it, as the circuit's own Stop does
        Engine.peek()?.takeIf { it.ui.burn.hold }?.burn(BurnCmd.Stop)
    }

    override fun holds(s: UiState): String? {
        val x = s.out.sense
        return listOfNotNull(
            if (x.metro.on) "Step metronome ${x.metro.target} a minute" else null,
            if (x.bed.on) "Bed motion" else null,
            if (x.pace.calibrating) "Stride walk" else null,
            if (x.pace.indoor) "Indoor pace" else null,
            // round 7 C-165: a circuit's counting and clocks with the screen off in a pocket (the phone's sensors; capped)
            if (s.burn.hold) CircuitHold.WORDS else null,
        ).takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun set(f: (SenseUi) -> SenseUi) = Out.set { it.copy(sense = f(it.sense)) }
}

/** What the part asks of its Android side. */
interface SenseHooks {
    fun second(now: Long, s: UiState)
    fun key(code: Int, down: Boolean, repeat: Int): Boolean
    fun cmd(c: SenseCmd)
    fun stopAll()
}

// ---------------------------------------------------------------- C18 where is the phone

/** One second of the place sensors: gravity (m/s², low-passed), [jitterMg] = how much the phone shook (RMS of the
 *  acceleration's size around its mean, milli-g), [lux] (null = no light sensor), [near] (null = no proximity sensor). */
data class PlaceIn(val gx: Float, val gy: Float, val gz: Float, val jitterMg: Float, val lux: Float?, val near: Boolean?)

object PlaceRules {
    /** Under this a phone is lying on something (a hand is never this still; the sensor's own noise is about 2 mg). */
    const val STILL_MG = 4f
    /** A covered phone this still is face down on a desk (a pocket moves with breathing). */
    const val COVERED_STILL_MG = 3f
    const val DARK_LUX = 8f

    /**
     * Desk: still and flat (within about 20° of level), or still and lit. Pocket: covered and dark (or covered, with no
     * light sensor). Bag: dark but not covered. Hand: lit, uncovered and shaking a little. Null = cannot tell (in free
     * motion, or no gravity yet).
     */
    fun classify(r: PlaceIn): PhoneSpot? {
        val g = sqrt(r.gx * r.gx + r.gy * r.gy + r.gz * r.gz)
        if (g < 7f || g > 12.5f) return null
        val flat = abs(r.gz) / g
        val dark = r.lux != null && r.lux < DARK_LUX
        val covered = r.near ?: dark
        if (flat > 0.94f && r.jitterMg < (if (covered) COVERED_STILL_MG else STILL_MG)) return PhoneSpot.DESK
        if (covered && (dark || r.lux == null)) return PhoneSpot.POCKET
        if (dark) return PhoneSpot.BAG
        if (covered) return PhoneSpot.HAND // a hand or a cheek over the sensor in the light
        return if (r.jitterMg < STILL_MG) PhoneSpot.DESK else PhoneSpot.HAND
    }
}

/** The same answer 3 seconds in a row before the place changes (a brief cover or a bump does not move it). */
class PlaceTracker(private val need: Int = 3) {
    var place: PhoneSpot? = null
        private set
    private var cand: PhoneSpot? = null
    private var n = 0

    /** One second's answer; true when [place] changed. */
    fun feed(p: PhoneSpot?): Boolean {
        if (p == null) return false
        if (p == place) { cand = null; n = 0; return false }
        if (p == cand) n++ else { cand = p; n = 1 }
        if (n >= need) { place = p; cand = null; n = 0; return true }
        return false
    }
}

/** Shake in milli-g over a window of the acceleration's size (m/s²): the RMS around its mean. */
object Jitter {
    fun mg(mags: FloatArray, n: Int = mags.size): Float {
        if (n < 2) return 0f
        var m = 0.0
        for (i in 0 until n) m += mags[i]
        m /= n
        var v = 0.0
        for (i in 0 until n) { val d = mags[i] - m; v += d * d }
        return (sqrt(v / n) / GRAV * 1000).toFloat()
    }
}

/** C18 for the rest of the app: the place now, and the gates. */
object PhonePlace {
    @Volatile private var place: PhoneSpot? = null
    @Volatile private var at = 0L
    @Volatile private var deskFrom = 0L

    /** The place now; null = unknown or older than 10 s (the sensors only run while the app is on screen or a counter
     *  needs them). */
    fun now(t: Long = System.currentTimeMillis()): PhoneSpot? = place?.takeIf { t - at in 0..10_000 }

    /** From the sensors (SenseAndroid.kt) or a test. */
    fun put(p: PhoneSpot?, t: Long) {
        if (p == PhoneSpot.DESK && place != PhoneSpot.DESK) deskFrom = t
        place = p
        at = t
    }

    fun reset() { place = null; at = 0L; deskFrom = 0L }

    /** C7: the rep counter does not count while the phone lies on a desk or sits in a bag. */
    fun blocksReps(t: Long = System.currentTimeMillis()): Boolean = now(t).let { it == PhoneSpot.DESK || it == PhoneSpot.BAG }

    /** The words for the rep counter while it is paused (null = it counts). */
    fun repWords(t: Long = System.currentTimeMillis()): String? = when (now(t)) {
        PhoneSpot.DESK -> "Paused: the phone seems to be lying on a desk. Hold it or put it in a pocket."
        PhoneSpot.BAG -> "Paused: the phone seems to be in a bag. Hold it or put it in a pocket."
        else -> null
    }

    /** The desk sighting to keep (so the still alert can read it with the app closed): "<from>,<seen>" or null. */
    fun deskLine(t: Long = System.currentTimeMillis()): String? = if (now(t) == PhoneSpot.DESK) "$deskFrom,$at" else null

    /**
     * L1: the phone was seen lying on a desk inside the still stretch that began at [stillSince] (a minute of slack for
     * Android's activity report), so it has not moved since: its stillness says nothing about its owner. [line] = the
     * kept sighting ([SenseKeys.DESK]) when this process has none of its own.
     */
    fun onDeskThrough(stillSince: Long, now: Long, line: String? = null): Boolean {
        val seen = if (place == PhoneSpot.DESK && at > 0) at else line?.split(',')?.getOrNull(1)?.toLongOrNull() ?: return false
        if (place != null && place != PhoneSpot.DESK && at > seen) return false
        return seen >= stillSince - 60_000 && seen <= now
    }
}

// ---------------------------------------------------------------- C15, C19 step rhythm, the clicks, the stride

object SenseMath {
    const val METRO_MIN = 140
    const val METRO_MAX = 190
    const val METRO_DEFAULT = 165
    const val WINDOW_MS = 10_000L

    /** Steps a minute over the last [WINDOW_MS] (null = fewer than 5 steps or under 3 s of them). */
    fun cadence(steps: List<Long>, now: Long): Int? {
        val w = steps.filter { it in (now - WINDOW_MS)..now }
        if (w.size < 5) return null
        val span = w.last() - w.first()
        if (span < 3_000) return null
        return ((w.size - 1) * 60_000.0 / span).roundToInt()
    }

    /** Heartbeats a step: the band's bpm ÷ steps a minute. */
    fun beatsPerStep(bpm: Int?, spm: Int?): Double? = if (bpm == null || spm == null || spm < 40 || bpm < 30) null else bpm.toDouble() / spm

    /** km/h from steps a minute and a stride (m). */
    fun kmh(spm: Int, strideM: Double): Double = spm * strideM * 60 / 1000

    /** A short tick: a 1.6 kHz tone that dies away in about 25 ms, at [rate] samples a second. */
    fun tick(rate: Int = 44_100, hz: Double = 1_600.0, ms: Int = 25): ShortArray = ShortArray(rate * ms / 1000) { i ->
        val t = i.toDouble() / rate
        (sin(2 * PI * hz * t) * exp(-t * 180) * 0.55 * Short.MAX_VALUE).roundToInt().toShort()
    }

    /** Fill [out] with the click track from sample [pos] on: a [tick] at the start of every beat ([bpm] beats a minute,
     *  sample-exact, so the tempo never drifts). */
    fun fill(out: ShortArray, pos: Long, bpm: Int, rate: Int, tick: ShortArray) {
        val period = rate * 60.0 / bpm
        for (i in out.indices) {
            val g = pos + i
            val beat = kotlin.math.floor(g / period)
            val into = (g - beat * period).toInt()
            out[i] = if (into in tick.indices) tick[into] else 0
        }
    }

    /** The lowest beats a step among the kept runs (the cadence where the heart worked least), at least 3 minutes each. */
    fun easiest(runs: List<MetroRun>): MetroRun? = runs.filter { it.minutes >= 3 }.minByOrNull { it.beatsPerStep }

    /** Keep the newest 8 runs. */
    fun keepRun(runs: List<MetroRun>, r: MetroRun): List<MetroRun> = (runs + r).sortedBy { it.at }.takeLast(8)

    /** A run's summary from its seconds of (cadence, bpm): only seconds with both, after the first minute; null = under
     *  3 minutes of them. */
    fun summary(at: Long, target: Int, secs: List<Pair<Int, Int>>): MetroRun? {
        val ok = secs.drop(60).filter { it.first in 40..250 && it.second in 30..230 }
        if (ok.size < 180) return null
        val cad = ok.map { it.first }.average()
        val bps = ok.map { it.second.toDouble() / it.first }.average()
        return MetroRun(at, target, cad.roundToInt(), bps, ok.size / 60)
    }

    // C19
    const val CAL_M = 400.0

    /** Metres between two points on the earth (haversine). */
    fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = p2 - p1; val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * asin(min(1.0, sqrt(a)))
    }

    /** The stride from a walk: metres ÷ steps, kept only between 0.4 and 1.6 m (else null). */
    fun stride(m: Double, steps: Int): Double? = if (steps < 100) null else (m / steps).takeIf { it in 0.4..1.6 }
}

/** C19: the distance of the stride walk from GPS fixes: fixes over 20 m accuracy are skipped, and so is a jump faster
 *  than 4 m/s (walking pace is under 2.5 m/s). */
class GpsWalk {
    var metres = 0.0
        private set
    private var last: LabFix? = null

    /** True when the fix counted. */
    fun feed(f: LabFix): Boolean {
        val acc = f.accM ?: return false
        if (acc > 20f) return false
        val l = last
        if (l == null) { last = f; return true }
        val d = SenseMath.metres(l.lat, l.lon, f.lat, f.lon)
        val dt = (f.t - l.t) / 1000.0
        if (dt <= 0) return false
        if (d / dt > 4.0) return false
        if (d < max(2.0, acc / 4.0)) return false // standing still: GPS wander is not distance
        metres += d
        last = f
        return true
    }
}

// ---------------------------------------------------------------- C16 bed motion

/**
 * C16: a toss = the start of a movement after at least [quietMs] still: the change of the acceleration between readings
 * (gravity included, so a turn that tilts the mattress counts) over [thresholdG]. The first [settleMs] after Start are
 * left out (lying down). Tosses are counted per minute from the start.
 */
class TossCounter(private val start: Long, private val thresholdG: Float = 0.04f, private val quietMs: Long = 5_000, private val settleMs: Long = 60_000) {
    private var px = Float.NaN
    private var py = 0f
    private var pz = 0f
    private var lastMove = Long.MIN_VALUE / 2
    private val counts = ArrayList<Int>()
    var total = 0
        private set

    /** One reading (wall ms, m/s²); true when it started a toss. */
    fun feed(t: Long, x: Float, y: Float, z: Float): Boolean {
        if (px.isNaN()) { px = x; py = y; pz = z; return false }
        val d = sqrt((x - px) * (x - px) + (y - py) * (y - py) + (z - pz) * (z - pz)) / GRAV.toFloat()
        px = x; py = y; pz = z
        if (d < thresholdG) return false
        val toss = t - start >= settleMs && t - lastMove >= quietMs
        lastMove = t
        if (!toss) return false
        val i = ((t - start) / 60_000L).toInt()
        while (counts.size <= i) counts.add(0)
        counts[i]++
        total++
        return true
    }

    fun night(end: Long): BedNight {
        val mins = ((end - start) / 60_000L).toInt().coerceAtLeast(0) + 1
        return BedNight(start, end, IntArray(mins) { counts.getOrElse(it) { 0 } })
    }
}

object BedMath {
    /** The night ends by itself at noon or after 14 hours. */
    fun ends(start: Long, now: Long, zone: ZoneId): Boolean {
        if (now - start >= 14 * 3600_000L) return true
        val s = Instant.ofEpochMilli(start).atZone(zone)
        val n = Instant.ofEpochMilli(now).atZone(zone)
        val noon = (if (s.toLocalTime().isBefore(LocalTime.NOON)) s.toLocalDate() else s.toLocalDate().plusDays(1)).atTime(LocalTime.NOON).atZone(zone)
        return !n.isBefore(noon)
    }

    /** The newest 14 nights, one per start. */
    fun keep(nights: List<BedNight>, n: BedNight): List<BedNight> = (nights.filter { it.start != n.start } + n).sortedBy { it.start }.takeLast(14)

    /** The kept night that overlaps [from]..[to] most (null = none). */
    fun overlapping(nights: List<BedNight>, from: Long, to: Long): BedNight? =
        nights.map { it to (min(it.end, to) - max(it.start, from)) }.filter { it.second > 30 * 60_000L }.maxByOrNull { it.second }?.first

    /**
     * Restless blocks against the band's awake stretches: of the 10-minute blocks with 2 or more tosses, how many hold
     * a minute the band called awake. [awake] = the band's awake stretches (epoch ms). Null = no restless block.
     */
    fun restlessAwake(blocks: IntArray, from: Long, awake: List<LongRange>, minutes: Int = 10): Pair<Int, Int>? {
        val restless = blocks.indices.filter { blocks[it] >= 2 }
        if (restless.isEmpty()) return null
        val hit = restless.count { b ->
            val a = from + b * minutes * 60_000L
            val z = a + minutes * 60_000L
            awake.any { it.first < z && it.last > a }
        }
        return hit to restless.size
    }
}

// ---------------------------------------------------------------- C20 shake to mark

/** C20: a firm double shake: two peaks over [peakG] (the acceleration's size) within [withinMs], with a drop under
 *  [dropG] between them; at most one every [gapMs]. */
class ShakeDetector(private val peakG: Float = 2.5f, private val dropG: Float = 1.5f, private val withinMs: Long = 1_000, private val gapMs: Long = 3_000) {
    private var firstAt = Long.MIN_VALUE / 2
    private var inPeak = false
    private var lastMark = Long.MIN_VALUE / 2

    /** One reading (ms, size of the acceleration in g); true = a double shake now. */
    fun feed(t: Long, g: Float): Boolean {
        if (g > peakG) {
            if (inPeak) return false
            inPeak = true
            if (t - firstAt <= withinMs && t - lastMark >= gapMs) {
                lastMark = t
                firstAt = Long.MIN_VALUE / 2
                return true
            }
            firstAt = t
            return false
        }
        if (g < dropG) inPeak = false
        return false
    }
}

/**
 * C20 (5.2 B6): volume down during a recording with the screen off (the phone in a pocket). Android sends the volume keys
 * of a dark screen to the media session it plays through, so while [hold] is true the app holds one whose volume is
 * "remote": volume down drops a marker, volume up still turns the media volume up. With the screen on the keys are the
 * phone's again (and Air Live on screen has its own "Volume down marks").
 */
object VolumeMark {
    /** A held key repeats: one marker per press (a press = no key for [QUIET_MS] before it), at most one every [GAP_MS]. */
    const val QUIET_MS = 400L
    const val GAP_MS = 1_500L

    fun hold(switchOn: Boolean, recording: Boolean, screenOn: Boolean, phoneTest: Boolean): Boolean =
        switchOn && recording && !screenOn && !phoneTest

    /** The presses of one hold: [press] is called for each volume-down step Android sends; true = a marker now. */
    class Presses {
        private var seen = Long.MIN_VALUE / 2
        private var marked = Long.MIN_VALUE / 2

        fun press(t: Long): Boolean {
            val fresh = t - seen >= QUIET_MS
            seen = t
            if (!fresh || t - marked < GAP_MS) return false
            marked = t
            return true
        }
    }
}

// ---------------------------------------------------------------- C17 3-minute step test

enum class StepPhase { READY, STEP, SIT, DONE }

data class StepRun(
    override val kind: String = "steptest",
    val phase: StepPhase = StepPhase.READY,
    val left: Int = StepTest.READY_S,
    val bpm: Int? = null,
    /** The highest bpm while stepping (band). */
    val peak: Int? = null,
    /** The average bpm of the minute after (band): the score. */
    val score: Int? = null,
    /** Seconds of the minute after with a fresh band reading. */
    val covered: Int = 0,
    val line: List<Int> = emptyList(),
    val problem: String? = null,
) : LabRun

/**
 * C17, the YMCA 3-minute step test: a 30 cm step, 96 beats a minute (up, up, down, down = 24 steps a minute) for 3
 * minutes, then sit at once; the score = the band's average heart rate over the next minute (the test counts that
 * minute's beats). Lower = the heart settles sooner. The clicks are the phone's ([SenseTests.beat]).
 */
class StepTest(private val env: LabEnv) : LabTest {
    companion object {
        const val READY_S = 10
        const val STEP_S = 180
        const val SIT_S = 60
        const val BEAT = 96
        const val MIN_COVERED = 40

        /** The minute after: the average of the seconds with a reading; null = under [MIN_COVERED] of them. */
        fun score(secs: List<Int>): Int? = secs.filter { it > 0 }.takeIf { it.size >= MIN_COVERED }?.average()?.roundToInt()
    }

    override val kind = "steptest"
    override val keepAlive = true
    private var t0 = -1L
    private var now = 0L
    private var stopped = false
    private var bpm: Int? = null
    private var bpmAt = 0L
    private var peak: Int? = null
    private val sit = ArrayList<Int>()
    private val line = ArrayList<Int>()
    private var phase = StepPhase.READY
    override val done: Boolean get() = stopped || phase == StepPhase.DONE

    override fun start(t: Long) { t0 = t; now = t }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) { this.bpm = bpm; bpmAt = t }

    override fun onTick(t: Long) {
        if (done) return
        now = t
        val e = ((t - t0) / 1000).toInt()
        val p = when {
            e < READY_S -> StepPhase.READY
            e < READY_S + STEP_S -> StepPhase.STEP
            e < READY_S + STEP_S + SIT_S -> StepPhase.SIT
            else -> StepPhase.DONE
        }
        if (p != phase) {
            when (p) {
                StepPhase.STEP -> { SenseTests.beat(BEAT); env.buzz(longArrayOf(0, 120)) }
                StepPhase.SIT -> { SenseTests.beat(null); env.say("Stop and sit down."); env.buzz(longArrayOf(0, 120, 100, 120)) }
                StepPhase.DONE -> env.sound(UiSound.CHIME)
                else -> {}
            }
            phase = p
        }
        val fresh = bpm?.takeIf { t - bpmAt <= 5_000 }
        if (phase == StepPhase.STEP) fresh?.let { b -> peak = max(peak ?: 0, b) }
        if (phase == StepPhase.SIT) sit.add(fresh ?: 0)
        if (phase != StepPhase.READY) line.add(fresh ?: 0)
        if (done) SenseTests.beat(null)
    }

    override fun stop(t: Long) { stopped = true; SenseTests.beat(null) }

    private fun left(): Int {
        val e = ((now - t0) / 1000).toInt()
        return when (phase) {
            StepPhase.READY -> READY_S - e
            StepPhase.STEP -> READY_S + STEP_S - e
            StepPhase.SIT -> READY_S + STEP_S + SIT_S - e
            StepPhase.DONE -> 0
        }.coerceAtLeast(0)
    }

    override fun view(): StepRun {
        val sc = if (phase == StepPhase.DONE) score(sit) else null
        val problem = when {
            phase == StepPhase.DONE && sc == null -> "The band sent its heart rate for only ${sit.count { it > 0 }} seconds of the minute after: nothing kept. Keep the band snug and try again."
            stopped && phase != StepPhase.DONE -> "Stopped before the minute after ended: nothing kept."
            else -> null
        }
        return StepRun(
            phase = if (stopped) StepPhase.DONE else phase, left = left(), bpm = bpm?.takeIf { now - bpmAt <= 5_000 }, peak = peak, score = sc,
            covered = sit.count { it > 0 }, line = line.toList(), problem = problem,
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        val sc = v.score ?: return emptyList()
        return listOf(LabResult(env.now(), "lab.stepTest", sc.toDouble(), listOfNotNull(v.peak?.let { "highest while stepping $it bpm" }, "30 cm step; 96 beats a minute").joinToString("; ")))
    }
}

// ---------------------------------------------------------------- C21 flip to start

enum class FlipPhase { WAITING, RUNNING, DONE }

/** C21's sensor rule: face down = gravity's z under −8 m/s² and the proximity sensor covered, both for 2 s; lifted =
 *  either gone for 1 s. */
class FlipDetector(private val downMs: Long = 2_000, private val upMs: Long = 1_000) {
    private var gz = 0f
    private var near = false
    private var downSince = -1L
    private var upSince = -1L
    var faceDown = false
        private set

    fun gravity(t: Long, z: Float) { gz = gz + (z - gz) * 0.3f; update(t) }
    fun proximity(t: Long, isNear: Boolean) { near = isNear; update(t) }

    private fun update(t: Long) {
        val down = gz < -8f && near
        if (!faceDown) {
            if (down) { if (downSince < 0) downSince = t; if (t - downSince >= downMs) { faceDown = true; upSince = -1 } } else downSince = -1
        } else {
            if (!down) { if (upSince < 0) upSince = t; if (t - upSince >= upMs) { faceDown = false; downSince = -1 } } else upSince = -1
        }
    }
}

data class FlipRun(
    override val kind: String = "flip",
    val phase: FlipPhase = FlipPhase.WAITING,
    /** "breathe" (a pace, a buzz at each in-breath) or "sit" (no cues). */
    val mode: String = "breathe",
    val seconds: Int = 0,
    val bpmStart: Int? = null,
    val bpmEnd: Int? = null,
    val bpm: Int? = null,
    val problem: String? = null,
) : LabRun

/**
 * C21: lay the phone face down to start breathing (6 breaths a minute: in 4 s, out 6 s, a soft buzz at each in-breath
 * with Settings > Vibrate on) or a quiet sit; lift it to end. With a live band: the heart rate at the start (the first
 * 15 s) and at the end (the last 30 s).
 */
class FlipTest(private val env: LabEnv, arg: String) : LabTest {
    companion object {
        const val BREATH_S = 10
        const val MIN_S = 30
        val MODES = listOf("breathe", "sit")
        /** Round 6 C-145 (battery rule): waiting to be laid face down ends by itself after 2 min, a run after 60 min. */
        const val WAIT_MS = 2 * 60_000L
        const val RUN_MS = 60 * 60_000L
    }

    override val kind = "flip"
    override val sensors = intArrayOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_PROXIMITY)
    override val rateUs = 100_000
    override val keepAlive = true
    private val mode = arg.takeIf { it in MODES } ?: "breathe"
    private val det = FlipDetector()
    private var phase = FlipPhase.WAITING
    private var from = -1L
    private var to = -1L
    private var now = 0L
    private var stopped = false
    private var bpm: Int? = null
    private var bpmAt = 0L
    private val beats = ArrayList<Pair<Long, Int>>()
    private var lastBreath = -1L
    private var begun = -1L
    private var timedOut = false
    override val done: Boolean get() = stopped || phase == FlipPhase.DONE

    override fun start(t: Long) { now = t; begun = t }

    /** Round 6 C-145: the wake lock, the sensors and the notification never stay past the caps (phone never laid down, or never lifted). */
    private fun cap(t: Long) {
        if (phase == FlipPhase.WAITING && !stopped && begun >= 0 && t - begun >= WAIT_MS) { stopped = true; timedOut = true }
        else if (phase == FlipPhase.RUNNING && t - from >= RUN_MS) { phase = FlipPhase.DONE; to = from + RUN_MS; env.buzz(longArrayOf(0, 60, 80, 60)) }
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        this.bpm = bpm; bpmAt = t
        if (phase == FlipPhase.RUNNING) beats.add(t to bpm)
    }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        val t = env.now()
        when (type) {
            Sensor.TYPE_ACCELEROMETER -> if (v.size >= 3) det.gravity(t, v[2])
            Sensor.TYPE_PROXIMITY -> if (v.isNotEmpty()) det.proximity(t, v[0] < 2f)
        }
        step(t)
    }

    /** Also for tests: the detector's verdict at [t]. */
    internal fun step(t: Long) {
        now = t
        cap(t)
        if (done) return
        if (phase == FlipPhase.WAITING && det.faceDown) { phase = FlipPhase.RUNNING; from = t; lastBreath = -1; env.buzz(longArrayOf(0, 60)) }
        else if (phase == FlipPhase.RUNNING && !det.faceDown) { phase = FlipPhase.DONE; to = t; env.buzz(longArrayOf(0, 60, 80, 60)) }
    }

    internal fun feed(t: Long, gz: Float, near: Boolean) { det.gravity(t, gz); det.proximity(t, near); step(t) }

    override fun onTick(t: Long) {
        now = t
        cap(t)
        if (phase == FlipPhase.RUNNING && mode == "breathe" && (lastBreath < 0 || t - lastBreath >= BREATH_S * 1000L)) {
            lastBreath = t
            env.buzz(longArrayOf(0, 40))
        }
    }

    override fun stop(t: Long) {
        stopped = true
        if (phase == FlipPhase.RUNNING) { phase = FlipPhase.DONE; to = t }
    }

    private fun seconds(): Int = when {
        from < 0 -> 0
        to >= 0 -> ((to - from) / 1000).toInt()
        else -> ((now - from) / 1000).toInt()
    }

    override fun view(): FlipRun {
        val s = seconds()
        val start = beats.filter { it.first - from <= 15_000 }.map { it.second }.takeIf { it.size >= 3 }?.average()?.roundToInt()
        val end = if (to >= 0) beats.filter { to - it.first <= 30_000 }.map { it.second }.takeIf { it.size >= 5 }?.average()?.roundToInt() else null
        return FlipRun(
            phase = if (stopped && phase == FlipPhase.WAITING) FlipPhase.DONE else phase, mode = mode, seconds = s,
            bpmStart = start, bpmEnd = end, bpm = bpm?.takeIf { now - bpmAt <= 5_000 },
            problem = when {
                from < 0 && timedOut -> "The phone was not laid face down within 2 minutes, so it stopped by itself: nothing kept."
                from < 0 && done -> "The phone was never laid face down: nothing kept."
                done && s < MIN_S -> "Under $MIN_S seconds: nothing kept."
                else -> null
            },
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        if (v.problem != null || v.seconds < MIN_S) return emptyList()
        val heart = if (v.bpmStart != null && v.bpmEnd != null) "heart ${v.bpmStart} to ${v.bpmEnd} bpm" else null
        return listOf(LabResult(env.now(), "lab.flip", (v.seconds / 6) / 10.0, listOfNotNull(if (mode == "breathe") "breathing 6 a minute" else "quiet sit", heart).joinToString("; ")))
    }
}

/** Which class runs C17 / C21; [BAND] = the ones that need the band's live heart rate. */
object SenseTests {
    val BAND: Set<String> = setOf("steptest")

    /** The step test's click track: a beat rate to play, or null to stop (the phone's clicks, set by SenseAndroid.kt). */
    @Volatile var beat: (Int?) -> Unit = {}

    fun create(kind: String, env: LabEnv, arg: String): LabTest? = when (kind) {
        "steptest" -> StepTest(env)
        "flip" -> FlipTest(env, arg)
        else -> null
    }
}

/** C17 / C21's kept numbers (each with a history). */
object SenseMetrics {
    val all: List<SeriesDef> = listOf(
        SeriesDef("lab.stepTest", "Step test heart rate", "bpm", Fam.BODY, false, "the band's average heart rate in the minute after 3 minutes of stepping on a 30 cm step at 96 beats a minute (the YMCA 3-minute step test); lower = your heart settled sooner", lab = true),
        SeriesDef("lab.flip", "Flip to start", "min", Fam.BODY, null, "minutes from laying the phone face down to lifting it", 1, lab = true),
    )
}

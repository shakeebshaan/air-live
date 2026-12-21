package app.small.airlive

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 4.2 Show, fork B: the pure logic behind ClearShowViz.kt (tested in ShowVizTest). Every picture here is built from the
 * band's own numbers; a part without a number is said to be missing, never filled in. Positions that look random come
 * from a seed (the day), so the same day always draws the same.
 */

/** A small seeded generator (the same seed, the same sequence) for dot positions. */
internal class Seeded(seed: Long) {
    private var s = seed * 6364136223846793005L + 1442695040888963407L
    fun next(): Float {
        s = s * 6364136223846793005L + 1442695040888963407L
        return ((s ushr 33) % 100_000).toFloat() / 100_000f
    }
}

// ---------------------------------------------------------------- G3 body hologram

enum class HoloId { HEAD, HEART, LUNGS, SKIN, LEGS }

/** What the figure reads: the band's live heart rate (with its zone) or today's resting, breathing, steps, sleep, skin. */
data class HoloIn(
    val liveBpm: Int? = null, val liveZone: Int? = null,
    val rest: Int? = null, val restUsual: Norm? = null,
    val breath: Double? = null, val breathUsual: Norm? = null,
    val steps: Long? = null, val goal: Int = 10_000,
    val sleepMin: Int? = null, val need: Int = 480,
    val skinDelta: Double? = null,
)

/**
 * One part: [level] 0..1 is how strong its tint is (null = no reading: outline only), [value] the reading, [word] what it
 * means against the usual or the goal, [watch] = outside the usual the way that asks for attention, [route] the page a
 * tap opens.
 */
data class HoloPart(
    val id: HoloId, val title: String, val value: String?, val level: Float?, val word: String, val source: String, val route: String,
    val watch: Boolean = false,
)

object Hologram {
    /** How strong a reading against its usual band is tinted: 0.6 inside it, stronger above, lighter below. */
    fun vsUsual(v: Double, n: Norm?): Float = if (n == null) 0.6f else (0.6 + 0.12 * n.z(v)).toFloat().coerceIn(0.3f, 1f)

    /** The tint in four flat steps (no smooth ramp): 0..3. */
    fun step(level: Float): Int = when { level < 0.4f -> 0; level < 0.6f -> 1; level < 0.8f -> 2; else -> 3 }

    /** 5.2 G-b, G3 "a glowing figure": how strong a part's glow is, in the tint's four steps; no reading = no glow. */
    private val GLOW = floatArrayOf(0.35f, 0.55f, 0.78f, 1f)
    fun glow(level: Float?): Float = if (level == null) 0f else GLOW[step(level)]

    /** The glow is this many strokes, each this strong at full glow (they add up to about a third near the part's edge). */
    const val GLOW_RINGS = 8
    const val GLOW_ALPHA = 0.05f

    /** The live heart's glow from its beat scale (pulseScale, 1..1.15): 0.6 between beats, 1 at the top of a beat. */
    fun heartGlow(pulse: Float): Float = 0.6f + 0.4f * ((pulse - 1f) / 0.15f).coerceIn(0f, 1f)

    fun parts(i: HoloIn): List<HoloPart> = listOf(
        // head = last night's sleep against the need
        i.sleepMin?.let { m ->
            HoloPart(HoloId.HEAD, "Head · sleep", Fmt.dur(m), (0.2f + 0.8f * min(1f, m.toFloat() / i.need)), "of the ${Fmt.dur(i.need)} you need", "Band, last night", "night")
        } ?: HoloPart(HoloId.HEAD, "Head · sleep", null, null, "No night synced yet", "Band, last night", "night"),
        // heart = live heart rate while linked (zone), else today's resting against the usual
        when {
            i.liveBpm != null -> HoloPart(HoloId.HEART, "Heart · live", Fmt.bpm(i.liveBpm), i.liveZone?.let { 0.35f + 0.13f * it.coerceIn(0, 5) } ?: 0.6f,
                i.liveZone?.let { if (it == 0) "Below zone 1" else "Zone $it" } ?: "Live", "Band, live", "live")
            i.rest != null -> HoloPart(HoloId.HEART, "Heart · resting", Fmt.bpm(i.rest), vsUsual(i.rest.toDouble(), i.restUsual),
                i.restUsual?.let { Fmt.vsUsual(i.rest.toDouble(), it.lo, it.hi) } ?: "Resting, today", "Band, today", "number:rest",
                watch = i.restUsual?.let { i.rest > it.hi } ?: false)
            else -> HoloPart(HoloId.HEART, "Heart", null, null, "No heart reading yet", "Band", "live")
        },
        i.breath?.let { b ->
            HoloPart(HoloId.LUNGS, "Lungs · breathing", "${Fmt.num(b, 1)} a minute", vsUsual(b, i.breathUsual),
                i.breathUsual?.let { Fmt.vsUsual(b, it.lo, it.hi, dec = 1) } ?: "Last night", "Band, last night", "number:breath",
                watch = i.breathUsual?.let { b > it.hi } ?: false)
        } ?: HoloPart(HoloId.LUNGS, "Lungs · breathing", null, null, "No breathing rate synced yet", "Band, last night", "number:breath"),
        i.skinDelta?.let { d ->
            HoloPart(HoloId.SKIN, "Skin · temperature", Fmt.change(d, 1, "°C"), (0.6 + 0.4 * (d / 1.0).coerceIn(-1.0, 1.0)).toFloat(),
                "against your usual", "Band, last night", "number:skin", watch = abs(d) >= 0.5)
        } ?: HoloPart(HoloId.SKIN, "Skin · temperature", null, null, "No skin temperature synced yet", "Band, last night", "number:skin"),
        i.steps?.let { st ->
            HoloPart(HoloId.LEGS, "Legs · steps", Fmt.count(st), 0.2f + 0.8f * min(1f, st.toFloat() / i.goal), "of ${Fmt.count(i.goal)} today", "Band, today", "steps")
        } ?: HoloPart(HoloId.LEGS, "Legs · steps", null, null, "No steps synced today", "Band, today", "steps"),
    )
}

// ---------------------------------------------------------------- G9 sleep as a night sky

/** One night's totals (null stage = shared without stages). */
data class NightIn(val date: LocalDate, val asleep: Int, val deep: Int?, val light: Int?, val rem: Int?, val awake: Int?) {
    val staged: Boolean get() = deep != null && light != null && rem != null
}

/** A star in its constellation's own space (-1..1), [mag] 0..1 brightness, [stage] 3 deep, 2 light (core), 1 REM, 0 unstaged. */
data class Star(val x: Float, val y: Float, val mag: Float, val stage: Int)

/** A night placed in the galaxy: centre (-1..1), [size] in the overview, [depth] along the flight (0 = the newest). */
data class Constellation(val night: NightIn, val stars: List<Star>, val links: List<Pair<Int, Int>>, val cx: Float, val cy: Float, val size: Float, val depth: Float)

object NightSky {
    /** Minutes per star: deep 6, light 15, REM 10, unstaged sleep 15; at most 16 / 18 / 14 / 24. */
    fun counts(n: NightIn): IntArray = if (n.staged) intArrayOf(
        min(16, (n.deep!! + 3) / 6), min(18, (n.light!! + 7) / 15), min(14, (n.rem!! + 5) / 10), 0,
    ) else intArrayOf(0, 0, 0, min(24, (n.asleep + 7) / 15))

    fun stars(n: NightIn): List<Star> {
        val r = Seeded(n.date.toEpochDay())
        val c = counts(n)
        val out = ArrayList<Star>()
        fun put(k: Int, reach: Float, mag: () -> Float, stage: Int) = repeat(k) {
            val a = r.next() * 2 * PI.toFloat()
            val d = reach * sqrt(r.next())
            out += Star(d * cos(a), d * sin(a), mag(), stage)
        }
        // deep sleep: the brightest stars, near the middle; light dimmer and wider; REM faint, widest
        put(c[0], 0.6f, { 0.82f + 0.18f * r.next() }, 3)
        put(c[1], 0.9f, { 0.45f + 0.2f * r.next() }, 2)
        put(c[2], 1f, { 0.2f + 0.15f * r.next() }, 1)
        put(c[3], 0.9f, { 0.4f + 0.3f * r.next() }, 0)
        return out
    }

    /** The constellation's lines: the brightest stars joined nearest-first (deep, or the brightest unstaged). */
    fun links(stars: List<Star>): List<Pair<Int, Int>> {
        val bright = stars.indices.filter { stars[it].stage == 3 }.ifEmpty { stars.indices.sortedByDescending { stars[it].mag }.take(6) }
        if (bright.size < 2) return emptyList()
        val left = bright.toMutableList()
        var cur = left.minByOrNull { stars[it].x }!!
        left.remove(cur)
        val out = ArrayList<Pair<Int, Int>>()
        while (left.isNotEmpty()) {
            val nx = left.minByOrNull { hypot(stars[it].x - stars[cur].x, stars[it].y - stars[cur].y) }!!
            out += cur to nx
            left.remove(nx)
            cur = nx
        }
        return out
    }

    /** Up to 30 nights (newest first) on a spiral: the newest in the middle and largest, older ones further out and smaller. */
    fun galaxy(nights: List<NightIn>): List<Constellation> {
        val list = nights.sortedByDescending { it.date }.take(30)
        return list.mapIndexed { i, n ->
            val st = stars(n)
            val a = i * 2.39996f + 0.6f // the golden angle: no two land on one line
            val rad = if (i == 0) 0f else 0.2f + 0.78f * sqrt(i / 29f)
            Constellation(n, st, links(st), rad * cos(a), rad * sin(a) * 0.82f, if (i == 0) 0.34f else max(0.07f, 0.17f - 0.0035f * i), i.toFloat())
        }
    }

    /** The open draw-in: night [i] (0 = newest) starts its 150 ms fade at this time (s), newest first; all in by 600 ms. */
    fun appearAt(i: Int, n: Int): Float = if (n <= 1) 0f else 0.45f * i / (n - 1)
    const val APPEAR = 0.15f
}

// ---------------------------------------------------------------- G10 30 days as a landscape

enum class RidgeKind { MINUTES, SUMMARY, NONE }

/**
 * One day's ridge: its heart rate in 48 half hours ([pts], NaN = no reading that half hour) from the minute data; or only
 * the day's average (SUMMARY: a low even ridge); or nothing (NONE: a flat dashed line).
 */
class Ridge(val date: LocalDate, val pts: FloatArray, val lo: Int?, val hi: Int?, val avg: Int?, val kind: RidgeKind)

object Landscape {
    const val BINS = 48
    /** A half hour needs this many minutes with a reading. */
    const val MIN_READ = 5

    fun ridge(date: LocalDate, bpm: IntArray?, avg: Int?): Ridge {
        val pts = FloatArray(BINS) { Float.NaN }
        if (bpm != null && bpm.any { it > 0 }) {
            val per = bpm.size / BINS.toFloat()
            var lo = Int.MAX_VALUE; var hi = 0; var sum = 0L; var n = 0
            for (b in 0 until BINS) {
                val a = (b * per).toInt(); val e = min(bpm.size, ((b + 1) * per).toInt())
                var s = 0; var k = 0
                for (m in a until e) { val v = bpm[m]; if (v > 0) { s += v; k++; if (v < lo) lo = v; if (v > hi) hi = v; sum += v; n++ } }
                if (k >= MIN_READ) pts[b] = s.toFloat() / k
            }
            if (pts.any { !it.isNaN() }) return Ridge(date, pts, lo, hi, (sum / n).toInt(), RidgeKind.MINUTES)
        }
        return if (avg != null) Ridge(date, pts, null, null, avg, RidgeKind.SUMMARY) else Ridge(date, pts, null, null, null, RidgeKind.NONE)
    }

    /** The heart-rate span every ridge is drawn against (half-hour means and day averages), padded to round tens. */
    fun span(ridges: List<Ridge>): Pair<Int, Int> {
        val v = ridges.flatMap { r -> r.pts.filter { !it.isNaN() } + listOfNotNull(r.avg?.toFloat()) }
        if (v.isEmpty()) return 50 to 120
        val lo = (v.min() / 10).toInt() * 10
        val hi = ((v.max() + 9.99f) / 10).toInt() * 10
        return lo to max(hi, lo + 20)
    }

    /** How far a drag may move the range forward: the front can go back to the 6th-oldest day, never past it. */
    fun clampShift(shift: Float, n: Int): Float = shift.coerceIn(0f, max(0f, n - 6f))
}

/**
 * 5.2 G-c, G10 "fly over it": a camera flies over the 30 ridges forward in time, from behind the oldest day to just in
 * front of today, in [SECONDS], easing in and out, then holds with today ahead. The ridges stand in a 3D world: across
 * = the time of day (x -[HALF_W]..[HALF_W], the day's end to the next: midnight to midnight with midnight set), up = the heart rate (0..[RIDGE_H] for the shared
 * span), deep = the day ([DZ] a day, day 0 the oldest). The camera sits [CAM_Y] up, above every ridge, and looks along
 * the days; a plain perspective (no tilt) puts the horizon at [HORIZON] of the stage. A drag scrubs the camera; with
 * Motion in Show off the flight does not run by itself, the drag still moves it.
 */
object FlyOver {
    const val SECONDS = 14f
    /** At the end today stands this many days ahead of the camera, the last week in front of it. */
    const val AHEAD = 7f
    /** The camera's day at the start: as far behind the oldest day, so the flight looks at it first. */
    const val START = -AHEAD
    const val DZ = 0.2f
    const val HALF_W = 1.4f
    const val RIDGE_H = 0.5f
    const val CAM_Y = 1f
    const val HORIZON = 0.2f
    /** Ridges nearer than this (world units) are not drawn; they fade in over [FADE_IN] beyond it. */
    const val NEAR = 0.16f
    const val FADE_IN = 0.24f

    /** Where the flight ends for [n] ridges (today [AHEAD] days ahead), never before it starts. */
    fun end(n: Int): Float = max(START, n - 1 - AHEAD)

    /** The camera's day [t] s into the flight: smoothstep from [START] to [end], then held there. */
    fun camAt(t: Float, n: Int): Float {
        val u = (t / SECONDS).coerceIn(0f, 1f)
        return START + (end(n) - START) * u * u * (3f - 2f * u)
    }

    /** A dragged camera stays within the flight. */
    fun clamp(cam: Float, n: Int): Float = cam.coerceIn(START, end(n))

    /**
     * World ([x], [y], [day]) on a [w] x [h] stage seen from camera day [cam]: [out] = screen x, y. False = at or behind
     * the near plane (not drawn).
     */
    fun project(x: Float, y: Float, day: Float, cam: Float, w: Float, h: Float, out: FloatArray): Boolean {
        val d = (day - cam) * DZ
        if (d < NEAR) return false
        val f = w * 0.5f
        out[0] = w / 2f + f * x / d
        out[1] = h * HORIZON + f * (CAM_Y - y) / d
        return true
    }

    /** The world x of half hour [b] of [bins] (the day's start at the left edge, the last half hour at the right). */
    fun x(b: Int, bins: Int = Landscape.BINS): Float = -HALF_W + 2f * HALF_W * b / (bins - 1)

    /** A heart rate [v] on the shared [lo]..[hi] span as a world height. */
    fun y(v: Float, lo: Int, hi: Int): Float = RIDGE_H * ((v - lo) / (hi - lo).coerceAtLeast(1)).coerceIn(0f, 1f)

    /** How strongly ridge [day] shows from [cam]: fades in just past the near plane, and into the haze far away (0..1). */
    fun fade(day: Float, cam: Float): Float {
        val d = (day - cam) * DZ
        if (d < NEAR) return 0f
        val near = ((d - NEAR) / FADE_IN).coerceIn(0f, 1f)
        val far = 1f - 0.7f * ((d - 1.5f) / 4.5f).coerceIn(0f, 1f)
        return near * near * (3f - 2f * near) * far
    }

    /** The ridge the flight looks at, [AHEAD] days in front of the camera (the HUD's day; today at the flight's end): 0..n-1. */
    fun dayAhead(cam: Float, n: Int): Int = (cam + AHEAD).roundToInt().coerceIn(0, max(0, n - 1))
}

// ---------------------------------------------------------------- G11 steps skyline

/** One hour's tower: steps that hour, [part] of the hour gone (1 = whole, under 1 = the hour now), [future] = not yet. */
data class Tower(val hour: Int, val steps: Int, val part: Float, val future: Boolean)

object Skyline {
    /**
     * Today's 24 towers from the band's 10-minute step bins; hours after [nowMin] are future (no tower yet). 5.2 V10 (B12):
     * the caller passes the bins and [nowMin] from the day's start, so tower 0 is the day's first hour (00:00 with midnight).
     */
    fun towers(stepBins: List<Int>, nowMin: Int?): List<Tower> {
        val per = 60 / BandHistory.BIN_MIN
        return (0 until 24).map { h ->
            val steps = (h * per until (h + 1) * per).sumOf { stepBins.getOrElse(it) { 0 } }
            when {
                nowMin == null -> Tower(h, steps, 1f, false)
                h * 60 > nowMin -> Tower(h, 0, 0f, true)
                (h + 1) * 60 > nowMin -> Tower(h, steps, (nowMin - h * 60) / 60f, false)
                else -> Tower(h, steps, 1f, false)
            }
        }
    }

    /** The replay the user starts: the minute of the day the city has grown to [t] seconds in (00:00 to [nowMin] in [len] s, then held). */
    fun grownTo(t: Float, nowMin: Int, len: Float = 4f): Int = if (t >= len) nowMin else (nowMin * (t.coerceAtLeast(0f) / len)).roundToInt()
}

// ---------------------------------------------------------------- G25 year as tree rings

/** One month in a year's ring: its average steps a day (null = no day held), days held, and its band's [thick]ness 0..1. */
data class MonthBand(val month: Int, val avg: Double?, val days: Int, val thick: Float)

/** A week cut into the ring: [low] = well under the usual week (else no data at all), at an angle (0 = top, clockwise, degrees). */
data class Scar(val weekStart: LocalDate, val angle: Float, val low: Boolean)

data class YearRing(val year: Int, val months: List<MonthBand>, val scars: List<Scar>, val days: Int)

object TreeRings {
    /** A week counts as a scar under this share of the usual (median) week. */
    const val LOW_SHARE = 0.5

    /** The angle of a day in its year: 1 Jan at the top, clockwise, degrees. */
    fun angle(d: LocalDate): Float = (d.dayOfYear - 1) * 360f / d.lengthOfYear()

    /** The angle of a month's middle. */
    fun monthMid(year: Int, month: Int): Float = angle(LocalDate.of(year, month, 15))

    /**
     * The rings from day values (steps): one per year held, oldest first. Each month's band is as thick as its average
     * against the busiest month held (never thinner than 0.25, so a quiet month is still a band); empty months have no band
     * (thick 0). Scars: whole weeks (Monday to Sunday, inside what is held) under half the usual week, or with no data.
     */
    fun build(days: List<Pair<LocalDate, Double>>, today: LocalDate): List<YearRing> {
        if (days.isEmpty()) return emptyList()
        val byDay = days.associate { it.first to it.second }
        val first = days.minOf { it.first }
        val months = days.groupBy { YearMonth.from(it.first) }.mapValues { (_, v) -> v.map { it.second }.average() to v.size }
        val top = months.values.maxOf { it.first }.coerceAtLeast(1.0)
        // weeks fully inside the held span
        val weeks = ArrayList<Pair<LocalDate, Double?>>()
        var w = first.with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
        while (!w.plusDays(6).isAfter(today)) {
            val vals = (0L..6L).mapNotNull { byDay[w.plusDays(it)] }
            weeks += w to (if (vals.isEmpty()) null else vals.sum() * 7 / vals.size)
            w = w.plusWeeks(1)
        }
        val usual = Stats.median(weeks.mapNotNull { it.second })
        return (first.year..today.year).map { y ->
            val bands = (1..12).map { m ->
                months[YearMonth.of(y, m)]?.let { (avg, n) -> MonthBand(m, avg, n, (0.25 + 0.75 * avg / top).toFloat()) } ?: MonthBand(m, null, 0, 0f)
            }
            val scars = weeks.filter { it.first.year == y }.mapNotNull { (ws, v) ->
                when {
                    v == null -> Scar(ws, angle(ws.plusDays(3)), false)
                    usual != null && v < usual * LOW_SHARE -> Scar(ws, angle(ws.plusDays(3)), true)
                    else -> null
                }
            }
            YearRing(y, bands, scars, bands.sumOf { it.days })
        }.filter { it.days > 0 }
    }

    /** A band's tint in four flat steps by its thickness (activity): 0..3. */
    fun step(thick: Float): Int = when { thick <= 0f -> -1; thick < 0.45f -> 0; thick < 0.65f -> 1; thick < 0.85f -> 2; else -> 3 }

    /** The month under an angle (degrees, 0 = top, clockwise) in [year]. */
    fun monthAt(angleDeg: Float, year: Int): Int {
        val a = ((angleDeg % 360f) + 360f) % 360f
        val day = (a / 360f * LocalDate.of(year, 1, 1).lengthOfYear()).toInt()
        return LocalDate.ofYearDay(year, (day + 1).coerceIn(1, LocalDate.of(year, 1, 1).lengthOfYear())).monthValue
    }

    /**
     * A band's thickness at an angle: each month's own thickness at its middle, eased into its neighbours' (cosine), so
     * the ring swells and narrows like wood. Empty months count as thin (0.1).
     */
    fun thickAt(ring: YearRing, angleDeg: Float): Float {
        val a = ((angleDeg % 360f) + 360f) % 360f
        val mids = (1..12).map { monthMid(ring.year, it) }
        fun th(m: Int) = ring.months[(m + 12) % 12].thick.let { if (it <= 0f) 0.1f else it }
        val i = mids.indexOfLast { it <= a }
        val (m0, a0, a1) = if (i < 0) Triple(11, mids[11] - 360f, mids[0]) else if (i == 11) Triple(11, mids[11], mids[0] + 360f) else Triple(i, mids[i], mids[i + 1])
        val u = ((a - a0) / (a1 - a0)).coerceIn(0f, 1f)
        val k = (1 - cos(u * PI.toFloat())) / 2
        return th(m0) * (1 - k) + th(m0 + 1) * k
    }
}

// ---------------------------------------------------------------- G26 body weather

/**
 * The sky of the day's call. Round 7 P-111: each line names the call the sky follows (ReadyWords.word), never the score's
 * height: a READY score under a "Take it easy" call is clouded over, and its line says take it easy, not "readiness is low".
 */
enum class BodySky(val title: String, val line: String) {
    CLEAR("Clear sky", "Ready today: a bright day."),
    FAIR("Fair, a few clouds", "Steady today: a normal day."),
    CLOUD("Clouded over", "Take it easy today: keep it light."),
    STORM("Storm", "Off-day signs this morning: resting heart rate up while HRV is down."),
}

object BodyWeather {
    /** The readiness label (the app's own: READY 75+, STEADY 55-74, else TAKE IT EASY) as a sky; off-day signs = a storm. */
    fun sky(label: String?, off: Boolean): BodySky? = when {
        label == null -> null
        off -> BodySky.STORM
        label == "READY" -> BodySky.CLEAR
        label == "STEADY" -> BodySky.FAIR
        else -> BodySky.CLOUD
    }
}


package app.small.airlive

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * Air Live 4.10 "Your day in context", fork B (Ways): places and moving.
 * - T1 office days against home days: each finished day's kind from its stays on the day's trail and your places (Work and
 *   Home, named or found), and the day's numbers side by side for each kind.
 * - T4 when to leave: your trips between home and work by the time you set off, in 15-minute steps.
 * - T5 your usual walking speed: the time-weighted middle speed of everyday walking stretches on the day's trail, by month.
 * - S5 what heat costs you: on the steady part of walks and runs, the band's heart rate at the same pace against the hour's
 *   temperature.
 * Pure functions here (tested off the phone); the reading of trails, minutes and weather is in WaysAndroid.kt. Files under
 * filesDir/ways (private, no backup): caches of finished days and sessions, and the hours of temperature read.
 */

// ---------------------------------------------------------------- shared

/** A place's centre (Work or Home, named or found). */
data class Pin(val lat: Double, val lon: Double) {
    fun near(lat: Double, lon: Double): Boolean = TrackMath.dist(this.lat, this.lon, lat, lon) <= PlaceMath.R
    fun key(): String = String.format(Locale.US, "%.4f;%.4f", lat, lon)
}

/** A count and a mean. */
data class KindAvg(val n: Int, val mean: Double)

private fun avg(v: List<Double>): KindAvg? = if (v.isEmpty()) null else KindAvg(v.size, v.average())

// ---------------------------------------------------------------- T1 office days against home days

enum class DayKind(val word: String, val code: Char) {
    OFFICE("Office", 'o'), HOME("Home", 'h'), OTHER("Other", 'x');

    companion object {
        fun of(c: Char): DayKind? = entries.firstOrNull { it.code == c }
    }
}

/**
 * T1: one finished day. [kind] null = not known (no trail that day, or too little of 08:00-20:00 placed). [workMin] = the
 * day's minutes at Work, [homeMin] and [knownMin] = minutes of 08:00-20:00 at Home and at any known place. [carried] = no
 * trail that day, but the day before ended at Home and the day after began there. [startsHome] / [endsHome]: the day's trail
 * began at midnight at Home / ended at midnight at Home (what the carrying reads). [sitBlocks] = sitting blocks of 20 minutes
 * or more (null = under 8 h of band wear). [wifi] = 5.2 B4: no trail that day, placed by the Wi-Fi place log instead (it then
 * counts as a placed day: [trail] true, so it is never carried and its ends carry the days around it).
 */
data class KindDay(
    val date: LocalDate, val kind: DayKind?, val workMin: Int = 0, val homeMin: Int = 0, val knownMin: Int = 0,
    val trail: Boolean = true, val carried: Boolean = false, val startsHome: Boolean = false, val endsHome: Boolean = false,
    val sitBlocks: Int? = null, val wifi: Boolean = false,
) {
    fun line(): String = listOf(
        date, kind?.code ?: if (trail) '-' else 'n', workMin, homeMin, knownMin,
        (if (startsHome) "s" else "") + (if (endsHome) "e" else "") + (if (wifi) "w" else ""), sitBlocks ?: "",
    ).joinToString(",")

    companion object {
        fun parse(s: String): KindDay? {
            val p = s.trim().split(',')
            if (p.size < 7) return null
            return try {
                val c = p[1].firstOrNull() ?: return null
                KindDay(
                    LocalDate.parse(p[0]), DayKind.of(c), p[2].toInt(), p[3].toInt(), p[4].toInt(), trail = c != 'n',
                    startsHome = 's' in p[5], endsHome = 'e' in p[5], sitBlocks = p[6].toIntOrNull(), wifi = 'w' in p[5],
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** T1: the numbers set side by side for each kind of day. */
enum class KindMetric(val label: String, val unit: String) {
    STEPS("Steps", "steps"),
    SITTING("Sitting blocks", "blocks"),
    STRESS("Stressed minutes", "min"),
    HEART("Day's average heart rate", "bpm"),
    SLEEP("That night's sleep", "min");

    fun fmt(v: Double): String = when (this) {
        STEPS -> Fmt.count(v)
        SITTING -> Fmt.num(v, 1)
        STRESS -> Fmt.dur(v.roundToInt())
        HEART -> Fmt.bpm(v)
        SLEEP -> Fmt.dur(v.roundToInt())
    }
}

/** One metric for each kind; [diff] = office minus home, [p] its Welch p, [clear] after the Benjamini-Hochberg correction. */
data class KindRow(
    val metric: KindMetric, val office: KindAvg?, val home: KindAvg?, val other: KindAvg?,
    val diff: Double? = null, val p: Double? = null, val clear: Boolean = false,
)

data class DayKinds(
    val days: List<KindDay>, val rows: List<KindRow>, val lead: String?,
    val office: Int, val home: Int, val other: Int, val unknown: Int, val tagged: Int,
    val workKnown: Boolean, val homeKnown: Boolean,
    /** 5.2 B4: days with a kind that the Wi-Fi place log placed (no trail that day). */
    val byWifi: Int = 0,
)

object DayKindMath {
    /** An office day: this long at Work (minutes). */
    const val OFFICE_MIN = 120
    /** The part of the day that decides a home day: 08:00 to 20:00. */
    const val DAY_FROM = 8 * 60
    const val DAY_TO = 20 * 60
    /** A day is known when at least this much of 08:00-20:00 has a place (minutes). */
    const val KNOWN_MIN = 360
    /** The lead line and each comparison show from this many days of each kind. */
    const val MIN_KIND = 5
    /** A day with no trail is carried as Home across a gap of at most this many days. */
    const val CARRY_DAYS = 3
    /** Days looked back. */
    const val WINDOW = 120L
    /** Sitting is judged on days with the band worn this long (minutes). */
    const val SIT_WORN = 8 * 60

    /** A finished day may be worked out for good once this long has passed since its end, night known or not. */
    const val FINAL_MS = 36 * 3_600_000L

    /**
     * Critic C-41: may [date]'s row be kept in the cache (worked out once for good)? Only once its inputs are whole: the night
     * that starts that evening is known ([nextNightKnown]: the band has synced it, so the minutes asleep before midnight are
     * left out of sitting), or 36 h have passed since the day's end (no night that late will still come). Until then the row
     * is worked out again on every run and never written, so a run just after midnight cannot fix a wrong count for good.
     */
    fun final(date: LocalDate, nextNightKnown: Boolean, zone: ZoneId, now: Long): Boolean =
        nextNightKnown || now - date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() >= FINAL_MS

    /** The day's stays: from the trail's legs, else (a trail with no move) one stay at the middle point all day. */
    fun stays(d: DayTrail, zone: ZoneId, upto: Long): List<Stay> {
        if (d.legs.isNotEmpty()) return PlaceMath.stays(d, zone, upto)
        if (d.pts.isEmpty()) return emptyList()
        val s0 = d.date.atStartOfDay(zone).toInstant().toEpochMilli()
        val s1 = minOf(upto, d.date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        val lat = Stats.median(d.pts.map { it.lat })!!
        val lon = Stats.median(d.pts.map { it.lon })!!
        return listOf(Stay(lat, lon, s0, s1))
    }

    /**
     * 5.2 B4: a day with no trail, from the Wi-Fi place log's stays at your named places ([wifiStays]); null when the log
     * placed none of it (the day then stays "no trail" and may be carried).
     */
    fun fromWifi(date: LocalDate, wifiStays: List<Stay>, home: Pin?, work: Pin?, zone: ZoneId, sitBlocks: Int? = null): KindDay? =
        if (wifiStays.isEmpty()) null else classify(date, wifiStays, home, work, zone, sitBlocks).copy(wifi = true)

    /** T1: the kind of [date] from its [stays] ([work] / [home] null = not named or found). */
    fun classify(date: LocalDate, stays: List<Stay>, home: Pin?, work: Pin?, zone: ZoneId, sitBlocks: Int? = null): KindDay {
        val s0 = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val s1 = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        // C-50 f: 08:00 and 20:00 on the wall clock (midnight plus N minutes is an hour off on a clock-change day)
        val a = WallClock.at(date, DAY_FROM, zone)
        val b = WallClock.at(date, DAY_TO, zone)
        var workMin = 0L
        var known = 0L
        var homeMin = 0L
        for (st in stays) {
            val f = maxOf(st.from, s0)
            val t = minOf(st.to, s1)
            if (t <= f) continue
            val atWork = work?.near(st.lat, st.lon) == true
            val atHome = home?.near(st.lat, st.lon) == true
            if (atWork) workMin += (t - f) / 60_000L
            val df = maxOf(f, a)
            val dt = minOf(t, b)
            if (dt > df) {
                known += (dt - df) / 60_000L
                if (atHome) homeMin += (dt - df) / 60_000L
            }
        }
        val first = stays.minByOrNull { it.from }
        val last = stays.maxByOrNull { it.to }
        val starts = first != null && first.from <= s0 + 60_000L && home?.near(first.lat, first.lon) == true
        val ends = last != null && last.to >= s1 - 60_000L && home?.near(last.lat, last.lon) == true
        val kind = when {
            work != null && workMin >= OFFICE_MIN -> DayKind.OFFICE
            known < KNOWN_MIN -> null
            workMin == 0L && home != null && homeMin * 2 > known -> DayKind.HOME
            work == null && home == null -> null
            else -> DayKind.OTHER
        }
        return KindDay(date, kind, workMin.toInt(), homeMin.toInt(), known.toInt(), startsHome = starts, endsHome = ends, sitBlocks = sitBlocks)
    }

    /**
     * T1: a day with no trail becomes a Home day when the nearest trail day before it (at most [CARRY_DAYS] back) ended at
     * Home and the nearest after it (at most [CARRY_DAYS] on) began at Home: the phone stayed put and recorded nothing.
     */
    fun carry(days: List<KindDay>): List<KindDay> {
        val by = days.associateBy { it.date }
        return days.map { d ->
            if (d.trail) return@map d
            val before = (1..CARRY_DAYS).map { d.date.minusDays(it.toLong()) }.firstNotNullOfOrNull { by[it]?.takeIf { x -> x.trail } }
            val after = (1..CARRY_DAYS).map { d.date.plusDays(it.toLong()) }.firstNotNullOfOrNull { by[it]?.takeIf { x -> x.trail } }
            if (before?.endsHome == true && after?.startsHome == true) d.copy(kind = DayKind.HOME, carried = true, homeMin = DAY_TO - DAY_FROM, knownMin = DAY_TO - DAY_FROM)
            else d
        }
    }

    /** The value of [m] on [d] from the band's day lines ([recs]) and the day's sitting. */
    fun value(m: KindMetric, d: KindDay, recs: Map<LocalDate, DayRec>): Double? = when (m) {
        KindMetric.STEPS -> recs[d.date]?.steps?.toDouble()
        KindMetric.SITTING -> d.sitBlocks?.toDouble()
        KindMetric.STRESS -> recs[d.date]?.stress?.toDouble()
        KindMetric.HEART -> recs[d.date]?.hrAvg?.toDouble()
        KindMetric.SLEEP -> recs[d.date.plusDays(1)]?.night?.asleep?.toDouble()
    }

    /** T1: each metric for each kind, office against home from [MIN_KIND] days a side; tagged days ([tags]) out and counted. */
    fun compare(days: List<KindDay>, recs: Map<LocalDate, DayRec>, tags: Set<LocalDate>, workKnown: Boolean, homeKnown: Boolean): DayKinds {
        val carried = carry(days)
        val tagged = carried.count { it.date in tags && it.kind != null }
        val use = carried.filter { it.date !in tags && it.kind != null }
        val rows = KindMetric.entries.map { m ->
            fun of(k: DayKind) = use.filter { it.kind == k }.mapNotNull { value(m, it, recs) }
            val o = of(DayKind.OFFICE)
            val h = of(DayKind.HOME)
            val both = o.size >= MIN_KIND && h.size >= MIN_KIND
            KindRow(m, avg(o), avg(h), avg(of(DayKind.OTHER)), if (both) o.average() - h.average() else null, if (both) Chance.welchP(o, h) else null)
        }
        val tested = rows.filter { it.p != null }
        val sig = Chance.bh(tested.map { it.p!! })
        val done = rows.map { r -> val i = tested.indexOf(r); if (i >= 0) r.copy(clear = sig[i]) else r }
        return DayKinds(
            carried, done, lead(done),
            use.count { it.kind == DayKind.OFFICE }, use.count { it.kind == DayKind.HOME }, use.count { it.kind == DayKind.OTHER },
            carried.count { it.kind == null }, tagged, workKnown, homeKnown, use.count { it.wifi },
        )
    }

    /** "Office days: 3,100 fewer steps, 22 more stressed minutes" (steps rounded to 100); null until both sides have days enough. */
    fun lead(rows: List<KindRow>): String? {
        val parts = ArrayList<String>()
        rows.firstOrNull { it.metric == KindMetric.STEPS }?.diff?.let { d ->
            val r = (abs(d) / 100).roundToInt() * 100
            parts += if (r == 0) "about the same steps" else "${Fmt.count(r)} ${if (d < 0) "fewer" else "more"} steps"
        }
        rows.firstOrNull { it.metric == KindMetric.STRESS }?.diff?.let { d ->
            val r = abs(d).roundToInt()
            parts += if (r == 0) "about the same stressed minutes" else "$r ${if (d < 0) "fewer" else "more"} stressed minutes"
        }
        return if (parts.isEmpty()) null else "Office days: " + parts.joinToString(", ")
    }
}

// ---------------------------------------------------------------- T4 when to leave

/** T4: one departure slot (its start, minute of the day) in one direction: trips, door-to-door minutes, heart on the way. */
data class LeaveSlot(val toWork: Boolean, val slot: Int, val trips: Int, val avgMin: Double, val hr: Double?, val hrN: Int)

/** T4: leaving at [best] instead of your usual [usual] saves [savesMin] minutes; [hrDiff] = best's heart minus usual's (bpm). */
data class LeaveTip(val toWork: Boolean, val usual: LeaveSlot, val best: LeaveSlot, val savesMin: Int, val hrDiff: Int?)

data class LeavePlan(val slots: List<LeaveSlot>, val tips: List<LeaveTip>, val trips: Int)

object LeaveMath {
    /** Departure slots are this many minutes wide. */
    const val STEP = 15
    /** A slot shows from this many trips. */
    const val MIN_TRIPS = 4
    /** The tip shows when a slot saves at least this many minutes. */
    const val MIN_SAVE = 3
    /** A slot's heart rate shows from this many trips with one. */
    const val MIN_HR = 2

    fun slotOf(t: Long, zone: ZoneId): Int {
        val z = Instant.ofEpochMilli(t).atZone(zone)
        return (z.hour * 60 + z.minute) / STEP * STEP
    }

    fun plan(cm: List<Commute>, zone: ZoneId): LeavePlan {
        val slots = cm.filter { it.minutes > 0 }.groupBy { it.toWork to slotOf(it.leave, zone) }.map { (k, v) ->
            val hrs = v.mapNotNull { it.hr }
            LeaveSlot(k.first, k.second, v.size, v.map { it.minutes.toDouble() }.average(), if (hrs.size >= MIN_HR) hrs.average() else null, hrs.size)
        }.sortedWith(compareBy({ !it.toWork }, { it.slot }))
        val tips = listOf(true, false).mapNotNull { w ->
            val ok = slots.filter { it.toWork == w && it.trips >= MIN_TRIPS }
            val usual = ok.maxWithOrNull(compareBy<LeaveSlot> { it.trips }.thenByDescending { it.slot }) ?: return@mapNotNull null
            val best = ok.filter { it !== usual }.minByOrNull { it.avgMin } ?: return@mapNotNull null
            val saves = (usual.avgMin - best.avgMin).roundToInt()
            if (saves < MIN_SAVE) return@mapNotNull null
            LeaveTip(w, usual, best, saves, if (usual.hr != null && best.hr != null) (best.hr - usual.hr).roundToInt() else null)
        }
        return LeavePlan(slots, tips, cm.size)
    }

    /** "08:15" to "08:30". */
    fun span(slot: Int): String = "${Fmt.clock(slot)}–${Fmt.clock(slot + STEP)}"

    /** "Leaving at 08:15 instead of 08:45 saves 14 minutes, and your heart on the way runs 6 bpm lower." */
    fun words(t: LeaveTip): String {
        val head = "Leaving at ${Fmt.clock(t.best.slot)} instead of ${Fmt.clock(t.usual.slot)} saves ${t.savesMin} minutes"
        val hr = t.hrDiff?.let { d ->
            when {
                d < 0 -> ", and your heart on the way runs ${-d} bpm lower"
                d > 0 -> ", though your heart on the way runs $d bpm higher"
                else -> ", with your heart on the way the same"
            }
        } ?: ""
        return "$head$hr (${if (t.toWork) "to work" else "home"}, ${t.best.trips} and ${t.usual.trips} trips)."
    }
}

// ---------------------------------------------------------------- T5 your usual walking speed

/** T5: one stretch of everyday walking on the day's trail: its time and distance. */
data class WalkStretch(val date: LocalDate, val secs: Long, val metres: Double) {
    val kmh: Double get() = if (secs > 0) metres / secs * 3.6 else 0.0
    fun line(): String = String.format(Locale.US, "%s,%d,%.0f", date, secs, metres)

    companion object {
        fun parse(s: String): WalkStretch? {
            val p = s.trim().split(',')
            if (p.size < 3) return null
            return try { WalkStretch(LocalDate.parse(p[0]), p[1].toLong(), p[2].toDouble()) } catch (_: Exception) { null }
        }
    }
}

/** T5: a month's usual walking speed ([kmh] null = under [WalkMath.MIN_N] stretches), from [n] stretches and [minutes]. */
data class WalkMonth(val month: YearMonth, val kmh: Double?, val n: Int, val minutes: Int)

data class WalkSpeed(val months: List<WalkMonth>, val stretches: Int)

object WalkMath {
    /** A stretch counts from 2 minutes. */
    const val MIN_SECS = 120L
    /** Slower or faster than this is not walking (km/h). */
    const val MIN_KMH = 2.0
    const val MAX_KMH = 7.5
    /** Slower than this between two fixes is a pause, which ends a stretch (m/s). */
    const val PAUSE_MPS = 0.5
    /** Fixes further apart than this end a stretch. */
    const val MAX_GAP_MS = 60_000L
    /** Good fixes only: accurate to this or better (metres). */
    const val ACC = 20f
    /** A month's speed shows from this many stretches. */
    const val MIN_N = 10

    /** T5: the walking stretches of a day's trail: walking legs cut at pauses, gaps and poor fixes, 2 minutes or more, 2 to 7.5 km/h. */
    fun stretches(d: DayTrail): List<WalkStretch> {
        val out = ArrayList<WalkStretch>()
        for (l in d.legs) {
            if (l.mode != Doing.WALK) continue
            val pts = d.legPts(l)
            var a = 0
            var m = 0.0
            fun close(b: Int) {
                if (b > a) {
                    val secs = (pts[b].t - pts[a].t) / 1000
                    if (secs >= MIN_SECS) {
                        val kmh = m / secs * 3.6
                        if (kmh in MIN_KMH..MAX_KMH) out += WalkStretch(d.date, secs, m)
                    }
                }
            }
            for (i in 1 until pts.size) {
                val p = pts[i - 1]
                val q = pts[i]
                val dt = q.t - p.t
                val seg = TrackMath.dist(p, q)
                val bad = dt <= 0 || dt > MAX_GAP_MS || q.acc > ACC || p.acc > ACC || seg / (dt / 1000.0) < PAUSE_MPS
                if (bad) { close(i - 1); a = i; m = 0.0 } else m += seg
            }
            close(pts.size - 1)
        }
        return out
    }

    /** The middle of [v] (value, weight): the value where half the weight lies below. */
    fun weightedMedian(v: List<Pair<Double, Double>>): Double? {
        val s = v.filter { it.second > 0 }.sortedBy { it.first }
        if (s.isEmpty()) return null
        val half = s.sumOf { it.second } / 2
        var acc = 0.0
        for ((x, w) in s) { acc += w; if (acc >= half) return x }
        return s.last().first
    }

    /** T5: month by month, the time-weighted middle speed (from [MIN_N] stretches). */
    fun months(st: List<WalkStretch>): WalkSpeed {
        val ms = st.groupBy { YearMonth.from(it.date) }.toSortedMap().map { (ym, v) ->
            WalkMonth(ym, if (v.size >= MIN_N) weightedMedian(v.map { it.kmh to it.secs.toDouble() }) else null, v.size, (v.sumOf { it.secs } / 60).toInt())
        }
        return WalkSpeed(ms, st.size)
    }
}

// ---------------------------------------------------------------- S5 what heat costs you

enum class GaitKind(val word: String, val one: String) { WALK("walks", "walking"), RUN("runs", "running") }

/**
 * S5: the steady part of one walk or run: its minutes, mean speed (km/h), the band's mean heart rate, the middle time
 * (epoch ms), where it began (rounded to 2 decimals, about 1 km) and the hour's temperature (null = not known).
 */
data class HeatSession(
    val start: Long, val kind: GaitKind, val steadyMin: Int, val kmh: Double, val bpm: Double, val mid: Long,
    val lat: Double, val lon: Double, val tempC: Double? = null,
) {
    fun line(): String = String.format(Locale.US, "%d,%s,%d,%.2f,%.1f,%d,%.2f,%.2f,%s", start, kind.name, steadyMin, kmh, bpm, mid, lat, lon, tempC?.let { String.format(Locale.US, "%.1f", it) } ?: "")

    companion object {
        fun parse(s: String): HeatSession? {
            val p = s.trim().split(',')
            if (p.size < 9) return null
            return try {
                HeatSession(p[0].toLong(), GaitKind.valueOf(p[1]), p[2].toInt(), p[3].toDouble(), p[4].toDouble(), p[5].toLong(), p[6].toDouble(), p[7].toDouble(), p[8].toDoubleOrNull())
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** S5: the cost per 5 °C in each half of a band's sessions (in time order) once it has [HeatMath.HOT_N] hot ones. */
data class HeatTrend(val first: Int, val second: Int, val falling: Boolean)

/**
 * S5: one pace band ([band] x 0.5 km/h up to the next half) of one kind: sessions, their temperature span, the least-squares
 * slope of heart rate on temperature ([slope], bpm per °C; null under [HeatMath.MIN_N] sessions or [HeatMath.MIN_SPAN]
 * degrees), [cost5] = the slope x 5 rounded, [hot] = sessions at [HeatMath.HOT_C] or more.
 */
data class HeatBand(
    val kind: GaitKind, val band: Int, val n: Int, val lo: Double, val hi: Double, val slope: Double?, val intercept: Double?,
    val cost5: Int?, val hot: Int, val trend: HeatTrend?, val sessions: List<HeatSession>,
) {
    val span: Double get() = hi - lo
    val fromKmh: Double get() = band * HeatMath.BAND_KMH
}

data class HeatCost(val sessions: List<HeatSession>, val bands: List<HeatBand>, val noTemp: Int) {
    /** The band shown first: a fitted one with the most sessions, else the band with the most sessions. */
    val main: HeatBand? get() = bands.filter { it.slope != null }.maxByOrNull { it.n }
}

object HeatMath {
    /** The first minutes of a session are left out (the heart is still catching up). */
    const val WARM_MIN = 5
    /** A steady minute: within this share of the session's middle speed. */
    const val STEADY_PCT = 0.10
    /** Steady minutes count in runs of this many or more. */
    const val STEADY_RUN = 10
    /** A session needs this many steady minutes with a heart rate. */
    const val MIN_BPM_MIN = 8
    /** Pace bands are this wide (km/h). */
    const val BAND_KMH = 0.5
    /** A band's slope needs this many sessions over at least [MIN_SPAN] degrees. */
    const val MIN_N = 6
    const val MIN_SPAN = 8.0
    /** A hot session (°C) and how many before the halves are compared. */
    const val HOT_C = 28.0
    const val HOT_N = 10
    /** Walking ends and running begins here; faster than [MAX_KMH] is not a walk or run (km/h). */
    const val RUN_KMH = 7.5
    const val MAX_KMH = 20.0
    /** Moving minutes are at least this fast (m/s). */
    const val MOVE_MPS = 0.5
    /** Walks and runs carry the band's steps: the steady minutes' middle is at least this many a minute. */
    const val MIN_SPM = 60
    /** A temperature reading counts for a time this close to it. */
    const val TEMP_GAP_MS = 60 * 60_000L

    /** Speed in each whole minute from [start] (m/s; NaN = fixes missing around a minute's edge, 60 s or more apart). */
    fun minuteSpeeds(pts: List<Pt>, start: Long, end: Long): DoubleArray {
        val p = pts.filter { it.t in start..end }.sortedBy { it.t }
        val n = ((end - start) / 60_000L).toInt()
        val out = DoubleArray(maxOf(n, 0)) { Double.NaN }
        if (p.size < 2 || n <= 0) return out
        val cum = DoubleArray(p.size)
        for (i in 1 until p.size) cum[i] = cum[i - 1] + TrackMath.dist(p[i - 1], p[i])
        fun at(t: Long): Double? {
            var j = 0
            while (j < p.size && p[j].t < t) j++
            if (j < p.size && p[j].t == t) return cum[j]
            if (j == 0 || j >= p.size) return null
            val a = p[j - 1]
            val b = p[j]
            if (b.t - a.t >= 60_000L) return null
            return cum[j - 1] + (cum[j] - cum[j - 1]) * (t - a.t) / (b.t - a.t).toDouble()
        }
        for (k in 0 until n) {
            val a = at(start + k * 60_000L) ?: continue
            val b = at(start + (k + 1) * 60_000L) ?: continue
            out[k] = (b - a) / 60.0
        }
        return out
    }

    /** Steady minutes: after the warm-up, within [STEADY_PCT] of the middle moving speed, in runs of [STEADY_RUN]+. */
    fun steady(sp: DoubleArray): BooleanArray {
        val out = BooleanArray(sp.size)
        val moving = sp.indices.filter { it >= WARM_MIN && !sp[it].isNaN() && sp[it] >= MOVE_MPS }.map { sp[it] }
        val med = Stats.median(moving) ?: return out
        val ok = BooleanArray(sp.size) { it >= WARM_MIN && !sp[it].isNaN() && abs(sp[it] - med) <= med * STEADY_PCT }
        var i = 0
        while (i < sp.size) {
            if (!ok[i]) { i++; continue }
            var j = i
            while (j < sp.size && ok[j]) j++
            if (j - i >= STEADY_RUN) for (k in i until j) out[k] = true
            i = j
        }
        return out
    }

    /**
     * S5: the steady part of one session ([pts] from [start] to [end]); the band's heart rate and steps by minute from
     * [hrAt] / [stepsAt]; [hint] = the way of moving the trail saw (null for a recording: told from the speed). Null = no
     * steady part, not a walk or run, or too few minutes with a heart rate.
     */
    fun session(start: Long, end: Long, pts: List<Pt>, hrAt: (Long) -> Int?, stepsAt: (Long) -> Int?, hint: Doing?): HeatSession? {
        if (hint == Doing.BIKE || hint == Doing.VEHICLE) return null
        val sp = minuteSpeeds(pts, start, end)
        val st = steady(sp)
        val idx = st.indices.filter { st[it] }
        if (idx.isEmpty()) return null
        val kmh = idx.map { sp[it] }.average() * 3.6
        val kind = when (hint) {
            Doing.WALK -> GaitKind.WALK
            Doing.RUN -> GaitKind.RUN
            else -> when {
                kmh < RUN_KMH -> GaitKind.WALK
                kmh <= MAX_KMH -> GaitKind.RUN
                else -> return null
            }
        }
        if (kmh > MAX_KMH) return null
        val times = idx.map { start + it * 60_000L + 30_000L }
        val steps = times.mapNotNull { stepsAt(it) }
        if (steps.size * 2 >= times.size) { if ((Stats.median(steps.map { it.toDouble() }) ?: 0.0) < MIN_SPM) return null }
        else if (hint == null) return null
        val bpm = times.mapNotNull { t -> hrAt(t)?.takeIf { it > 0 } ?: pts.filter { it.t in (t - 30_000L) until (t + 30_000L) }.mapNotNull { it.bpm }.takeIf { it.isNotEmpty() }?.average()?.roundToInt() }
        if (bpm.size < MIN_BPM_MIN) return null
        val first = pts.filter { it.t >= start }.minByOrNull { it.t } ?: return null
        return HeatSession(start, kind, idx.size, kmh, bpm.average(), times.sum() / times.size, round2(first.lat), round2(first.lon))
    }

    fun round2(v: Double): Double = Math.round(v * 100) / 100.0

    /** The reading nearest [t] within [TEMP_GAP_MS] (null = none). */
    fun tempAt(t: Long, readings: List<Pair<Long, Double>>): Double? =
        readings.filter { abs(it.first - t) <= TEMP_GAP_MS }.minByOrNull { abs(it.first - t) }?.second

    /** Least-squares fit y = a + b x: (b, a); null under 2 points or no spread. */
    fun fit(xs: List<Double>, ys: List<Double>): Pair<Double, Double>? {
        val b = Stats.slope(xs, ys) ?: return null
        return b to (ys.average() - b * xs.average())
    }

    private fun bandOf(s: HeatSession): Int = floor(s.kmh / BAND_KMH).toInt()

    /** The cost per 5 °C of [ss] (from [MIN_N] sessions over [MIN_SPAN] degrees), rounded; null otherwise. */
    fun cost5(ss: List<HeatSession>): Int? {
        val t = ss.mapNotNull { it.tempC }
        if (ss.size < MIN_N || t.size < ss.size || t.max() - t.min() < MIN_SPAN) return null
        return fit(t, ss.map { it.bpm })?.let { (it.first * 5).roundToInt() }
    }

    /** S5: every session with a temperature grouped by kind and pace band, each band fitted where it can be. */
    fun cost(all: List<HeatSession>): HeatCost {
        val withT = all.filter { it.tempC != null }
        val bands = withT.groupBy { it.kind to bandOf(it) }.map { (k, v) ->
            val ss = v.sortedBy { it.start }
            val ts = ss.map { it.tempC!! }
            val f = if (ss.size >= MIN_N && ts.max() - ts.min() >= MIN_SPAN) fit(ts, ss.map { it.bpm }) else null
            val hot = ss.count { it.tempC!! >= HOT_C }
            val trend = if (hot >= HOT_N && f != null) {
                val h = ss.size / 2
                val a = cost5(ss.take(h))
                val b = cost5(ss.drop(h))
                if (a != null && b != null) HeatTrend(a, b, b <= a - 1) else null
            } else null
            HeatBand(k.first, k.second, ss.size, ts.min(), ts.max(), f?.first, f?.second, f?.let { (it.first * 5).roundToInt() }, hot, trend, ss)
        }.sortedWith(compareBy({ it.kind }, { it.band }))
        return HeatCost(all.sortedBy { it.start }, bands, all.size - withT.size)
    }

    /** "walking at 5.0–5.5 km/h" */
    fun bandWords(b: HeatBand): String = "${b.kind.one} at ${Fmt.num(b.fromKmh, 1)}–${Fmt.num(b.fromKmh + BAND_KMH, 1)} km/h"

    /** "Each 5 °C costs you 6 beats a minute" (or the honest other cases). */
    fun costWords(c: Int): String = when {
        c > 0 -> "Each 5 °C warmer costs you $c beat${if (c == 1) "" else "s"} a minute"
        c < 0 -> "Your heart ran ${-c} beat${if (c == -1) "" else "s"} a minute lower for each 5 °C warmer"
        else -> "No heat cost seen: your heart ran the same across the temperatures"
    }

    /**
     * Open-Meteo's hourly reply (timeformat=unixtime): the hours and their temperature (°C), hours with no value left out.
     * No JSON library: the two arrays inside "hourly" are read as text.
     */
    fun parseHourly(json: String): List<Pair<Long, Double>> {
        val i = Regex("\"hourly\"\\s*:\\s*\\{").find(json)?.range?.last ?: return emptyList()
        val rest = json.substring(i)
        val ts = Regex("\"time\"\\s*:\\s*\\[([^\\]]*)\\]").find(rest)?.groupValues?.get(1) ?: return emptyList()
        val vs = Regex("\"temperature_2m\"\\s*:\\s*\\[([^\\]]*)\\]").find(rest)?.groupValues?.get(1) ?: return emptyList()
        val t = ts.split(',').map { it.trim().toLongOrNull() }
        val v = vs.split(',').map { it.trim().toDoubleOrNull() }
        return t.indices.mapNotNull { k -> val a = t[k]; val b = v.getOrNull(k); if (a != null && b != null) a * 1000 to b else null }
    }

    /** The free hourly read for a rounded place: the last [PAST_DAYS] days, times in UTC seconds. */
    const val PAST_DAYS = 92

    fun url(lat: Double, lon: Double): String =
        "https://api.open-meteo.com/v1/forecast?latitude=${Weather.round(lat)}&longitude=${Weather.round(lon)}" +
            "&hourly=temperature_2m&past_days=$PAST_DAYS&forecast_days=1&timeformat=unixtime&timezone=GMT"
}

// ---------------------------------------------------------------- state, files, the part

data class WaysUi(
    val ready: Boolean = false,
    /** When the numbers were last worked out (epoch ms; 0 = not yet). */
    val at: Long = 0L,
    val kinds: DayKinds? = null,
    val walk: WalkSpeed? = null,
    val heat: HeatCost? = null,
)

sealed interface WaysCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/ways: drop this part's live state. */
    data object Cleared : WaysCmd
}

object WaysText {
    const val PRIVACY = "Places and moving (4.10): for each finished day, its kind (office, home or other), the minutes it " +
        "placed at Work and Home and its count of sitting blocks; the time and distance of each walking stretch; and for each " +
        "steady walk or run its pace, the band's heart rate, the hour's temperature and where it began rounded to about 1 km " +
        "are kept on this phone in private storage until you use Delete all history. With the weather on (WORKOUTS > Trails), " +
        "a walk or run with no temperature kept for its hour asks Open-Meteo (free, no account) once a day for that place's " +
        "past hourly temperatures, sending only the place rounded to about 1 km. Your trail, places, heart rate and steps are " +
        "read only to work the numbers out on this phone."
    val CARDS: Map<String, Src> = mapOf("Office and home days" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        "Office and home days" to "its line is two differences of averages, each from the days counted under it",
    )
    val FEATURES: Map<String, String> = mapOf(
        "Your office days against your home days" to "a view of your days grouped by where you spent them",
        "When to leave: your trips between home and work" to "a view of your commutes by the time you set off",
    )
    val NUMS: List<Num> = listOf(
        Num("t5WalkSpeed", Src.PHONE, listOf("Your usual walking speed"),
            "Not a fitness test or a health measure: the speed you happen to walk on everyday stretches, crowds, hills and company included.",
            "GPS speed over a few minutes is rough, and a month with few walks moves easily.",
            keys = listOf("Usual walking speed")),
        Num("s5HeatCost", Src.WORKED, listOf("What heat costs you"),
            "Not a measure of heat strain: a straight line through your own steady walks or runs at one pace, set against the hour's outdoor temperature.",
            "Hills, wind, sun, tiredness and the time of day move it too; the temperature is the hour's at about 1 km, not where you ran.",
            keys = listOf("What heat costs you")),
    )
}

/** Fork B's files: filesDir/ways (private, no backup), written whole through a tmp file and a rename. */
object WaysFiles {
    fun write(dir: File, name: String, text: String) {
        try {
            dir.mkdirs()
            val f = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    fun read(dir: File, name: String): String = try { File(dir, name).takeIf { it.exists() }?.zText().orEmpty() } catch (_: Exception) { "" }
}

object WaysPart : OutPart {
    private var lastKey: Any? = null
    private var lastAt = 0L
    private var runAt = 0L

    override fun init(app: Context) {
        Out.set { it.copy(ways = it.ways.copy(ready = true)) }
    }

    /** Works the numbers out again (off the main thread) at most once a minute when the inputs changed, else every 30 minutes. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        lastAt = now
        val key = listOf(
            LocalDate.now(ZoneId.systemDefault()), s.trail.days.size, s.trail.named, s.trail.places.map { it.guess }, s.sessions.size,
            s.ins?.year?.size, s.trail.wxOn, s.trail.wxDays.size, DayTags.now.size,
        )
        if (key == lastKey && s.out.ways.at != 0L && now - runAt < 30 * 60_000L) return
        lastKey = key
        runAt = now
        WaysWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Ways && c.c is WaysCmd.Cleared) {
            lastKey = null
            runAt = 0L
            WaysWork.forget()
            Out.set { it.copy(ways = WaysUi(ready = true)) }
        }
    }
}

package app.small.airlive

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * What the band recorded, as the Google Health app syncs it into Health Connect on the phone. Not live: it arrives
 * with each Google Health sync. Only records written by the Fitbit / Google Health app count as the band; steps the
 * phone itself counted (Google Fit, Samsung Health, Android's own counter) are listed as excluded, never added.
 */
enum class Kind {
    STEPS, DISTANCE, ACTIVE_KCAL, TOTAL_KCAL, FLOORS, HEART_RATE, RESTING_HR, HRV, SPO2, BREATHING, SLEEP, EXERCISE,
    // 1.3: the rest Health Connect can carry from a band
    SKIN_TEMP, VO2MAX, ELEVATION, CADENCE, DEEP, LIGHT, REM, AWAKE,
    // 1.5: every other type Google Health can put in Health Connect
    WEIGHT, HEIGHT, BODY_FAT, LEAN_MASS, BONE_MASS, BODY_WATER, BMR, BODY_TEMP, BP_SYS, BP_DIA, GLUCOSE,
    WATER, FOOD_KCAL, MINDFUL, SPEED, POWER;

    val label: String get() = when (this) {
        SKIN_TEMP -> "skin temperature"; VO2MAX -> "VO2 max"; CADENCE -> "cadence"
        DEEP, LIGHT, REM, AWAKE -> "sleep stages"
        BMR -> "BMR"; BODY_TEMP -> "body temperature"; BP_SYS, BP_DIA -> "blood pressure"; GLUCOSE -> "blood glucose"
        WATER -> "water"; FOOD_KCAL -> "food"; MINDFUL -> "mindfulness"
        else -> name.lowercase().replace('_', ' ')
    }

    companion object {
        /** Shown on the Sensors card (the sleep stages come with the sleep permission). */
        val SENSORS = setOf(SKIN_TEMP, VO2MAX, ELEVATION, CADENCE, DEEP, LIGHT, REM, AWAKE)
        /** Shown on the More card, in its order. Water, food and mindfulness are summed over today; speed and power are today's top. */
        val MORE = listOf(WEIGHT, BODY_FAT, HEIGHT, LEAN_MASS, BONE_MASS, BODY_WATER, BMR, BODY_TEMP, BP_SYS, BP_DIA, GLUCOSE, WATER, FOOD_KCAL, MINDFUL, SPEED, POWER)
        val SUMMED = setOf(WATER, FOOD_KCAL, MINDFUL)
        val PEAK = setOf(SPEED, POWER)
    }
}

/** 1.5: a workout the band recorded (Google Health's exercise session), with what the band measured during it. */
data class Workout(
    val type: String, val title: String?, val start: Instant, val end: Instant,
    val avgHr: Int? = null, val maxHr: Int? = null, val steps: Long? = null, val distanceM: Double? = null, val kcal: Double? = null,
    val laps: Int = 0, val route: Boolean = false,
)

/** 1.5: one day's value in the 30-day history. */
data class DayPoint(val date: LocalDate, val value: Double)

/**
 * One Health Connect record, flattened. value: steps, metres, kcal, floors, bpm, ms, %, breaths/min, minutes,
 * °C away from the wearer's usual skin temperature, ml/kg/min (VO2 max) or steps/min (cadence); 1.5: kg, cm, %, kcal/day (BMR),
 * °C (body), mmHg, mmol/L, litres, kcal (food), minutes (mindfulness), km/h, W.
 */
/** [of] (round 5 C-83): a sleep stage's own session (its start), so overlapping sessions keep their own stages; null elsewhere. */
data class HcRow(val kind: Kind, val origin: String, val start: Instant, val end: Instant, val value: Double, val of: Instant? = null)

data class BandDay(
    val source: String?,
    val excluded: Map<String, Int>,
    val steps: Long? = null,
    val distanceM: Double? = null,
    val activeKcal: Double? = null,
    val totalKcal: Double? = null,
    val floors: Double? = null,
    val hrCount: Int = 0,
    val hrLow: Int? = null,
    val hrHigh: Int? = null,
    val restingHr: Int? = null,
    val hrvMs: Double? = null,
    val spo2: Double? = null,
    val breathing: Double? = null,
    /**
     * Round 7 C-155: the end of the row each newest value comes from ([hrvMs], [spo2], [breathing], [skinTempDeltaC]); the
     * 48-hour read can hold an older night's row, so a page uses one only for the night it belongs to (HeartFacts.ofNight).
     */
    val hrvEnd: Instant? = null,
    val spo2End: Instant? = null,
    val breathingEnd: Instant? = null,
    val skinEnd: Instant? = null,
    val sleepMin: Int? = null,
    val sleepEnd: Instant? = null,
    /** Round 5 C-121: a short sleep ended today but is held back until the user is up ([DayMath.settled]); not "not synced". */
    val sleepHeld: Boolean = false,
    val exerciseMin: Int? = null,
    val exerciseCount: Int = 0,
    val skinTempDeltaC: Double? = null,
    val vo2max: Double? = null,
    val elevationM: Double? = null,
    val cadencePeak: Int? = null,
    val deepMin: Int? = null,
    val lightMin: Int? = null,
    val remMin: Int? = null,
    val awakeMin: Int? = null,
    val newest: Instant? = null,
    /**
     * 1.4: the accelerometer's output at the finest detail the phone
     * gets. stepBins = band steps per [BandHistory.BIN_MIN]-minute block since local midnight (5.2 V10, B12: the midnight of the
     * day you lived, the blocks before the day's end 0, running past 24:00 to its end: [BandHistory.livedBins]); stages = the latest night's
     * stages in order (sleepStart = its start); grainS = median seconds per record (blocks) or between readings (samples).
     */
    val stepBins: List<Int> = emptyList(),
    /** 2.0: the band's average heart rate per [BandHistory.BIN_MIN]-minute block since local midnight (null = no reading; 5.2 V10: as [stepBins]). */
    val hrBins: List<Int?> = emptyList(),
    /** 3.0: the same per minute (A1 time in zones today, C3 heart rate per activity). */
    val hrMin: List<Int?> = emptyList(),
    /** 3.0 C4: when the band's newest synced steps end (the phone fills the gap after it, labelled phone). */
    val stepsNewest: Instant? = null,
    val sleepStart: Instant? = null,
    val stages: List<HcRow> = emptyList(),
    val grainS: Map<Kind, Long> = emptyMap(),
    /** 1.5: the More card (newest of 30 days; [Kind.SUMMED] summed over today, [Kind.PEAK] today's top), workouts of 7 days, 30 days by day. */
    val more: Map<Kind, Double> = emptyMap(),
    val workouts: List<Workout> = emptyList(),
    val trends: Map<Kind, List<DayPoint>> = emptyMap(),
    /** Why the 30-day history or workouts could not be read (the last good ones stay on screen). */
    val slowError: String? = null,
    /** 3.1: the band's sleep sessions of the last 31 days, today minute by minute, and when the slow part was last read. */
    val sleeps: List<Sleep> = emptyList(),
    val todayMin: Minutes? = null,
    val slowAt: Instant? = null,
    val counts: Map<Kind, Int> = emptyMap(),
    val notAllowed: Set<Kind> = emptySet(),
    /** Types this phone's Health Connect cannot hold (skin temperature needs a newer Health Connect). */
    val unsupported: Set<Kind> = emptySet(),
    val readAt: Instant,
    /**
     * 4.1a: every app that wrote to Health Connect today, with its records per type (heart rate: readings), whether or
     * not it is the band; the newest heart rate reading the band's app has synced; when the resting heart rate was taken.
     */
    val originsToday: Map<String, Map<Kind, Int>> = emptyMap(),
    val hrNewest: Instant? = null,
    val restAt: Instant? = null,
    /**
     * 4.2c: today's band calories per local hour (NaN = none) and floors per minute from local midnight, for the heart
     * graph's lanes (Health Connect gives these only for the day read; the engine keeps them per day).
     */
    val kcalHour: FloatArray? = null,
    val floorMin: IntArray? = null,
)

object BandHistory {
    /**
     * The band's own writer. Google Health is the renamed Fitbit app and keeps its package name com.fitbit.FitbitMobile
     * (4.1a check: Play listing id after the rename), so "fitbit" still finds it; phone step counters and other apps never count.
     */
    fun isBand(origin: String) = origin.contains("fitbit", ignoreCase = true)

    /** 4.1a: today's records per app and type, every app (rows ending after local midnight, up to now). */
    fun originsToday(all: List<HcRow>, dayStart: Instant, now: Instant): Map<String, Map<Kind, Int>> =
        all.filter { it.end > dayStart && !it.start.isAfter(now) }.groupBy { it.origin }
            .mapValues { (_, rs) -> rs.groupingBy { it.kind }.eachCount().toSortedMap() }
            .toList().sortedByDescending { (_, m) -> m.values.sum() }.toMap()

    const val BIN_MIN = 10

    /** Minutes in the local day starting at [dayStart] (1,380 or 1,500 on a clock-change day). */
    fun dayMinutes(dayStart: Instant, zone: ZoneId = ZoneId.systemDefault()): Int = Minutes.minutesIn(dayStart.atZone(zone).toLocalDate(), zone)
    private val stageKinds = setOf(Kind.DEEP, Kind.LIGHT, Kind.REM, Kind.AWAKE)
    /** Kinds whose detail the Motion card reports, in its order. */
    val GRAIN_KINDS = listOf(Kind.STEPS, Kind.CADENCE, Kind.HEART_RATE, Kind.DISTANCE, Kind.TOTAL_KCAL, Kind.SPO2)

    /** Band steps spread over [BIN_MIN]-minute blocks from local midnight to now, in proportion to each record's overlap. */
    fun stepBins(steps: List<HcRow>, dayStart: Instant, now: Instant): List<Int> {
        val binS = BIN_MIN * 60.0
        val n = Math.ceil(Duration.between(dayStart, now).seconds / binS).toInt().coerceIn(0, MAX_H * 60 / BIN_MIN)
        val acc = DoubleArray(n)
        for (r in steps) {
            val s = Duration.between(dayStart, r.start).seconds.toDouble()
            val len = Duration.between(r.start, r.end).seconds.toDouble()
            if (len <= 0) {
                val i = Math.floor(s / binS).toInt()
                if (i in 0 until n) acc[i] += r.value
                continue
            }
            var t = maxOf(s, 0.0)
            val e = minOf(s + len, n * binS)
            while (t < e) {
                val i = (t / binS).toInt()
                val next = minOf((i + 1) * binS, e)
                acc[i] += r.value * (next - t) / len
                t = next
            }
        }
        return acc.map { it.roundToInt() }
    }

    /** Average bpm of the band's heart rate samples in each [BIN_MIN]-minute block from local midnight to now. */
    fun hrBins(hr: List<HcRow>, dayStart: Instant, now: Instant, binMin: Int = BIN_MIN): List<Int?> {
        val binS = binMin * 60L
        val n = Math.ceil(Duration.between(dayStart, now).seconds / binS.toDouble()).toInt().coerceIn(0, MAX_H * 60 / binMin)
        val sum = DoubleArray(n)
        val cnt = IntArray(n)
        for (r in hr) {
            if (r.start.isBefore(dayStart)) continue
            val i = (Duration.between(dayStart, r.start).seconds / binS).toInt()
            if (i in 0 until n) { sum[i] += r.value; cnt[i]++ }
        }
        return List(n) { if (cnt[it] == 0) null else (sum[it] / cnt[it]).roundToInt() }
    }

    /**
     * 5.2 V10 (B12): the longest a day's blocks run, in hours: from the midnight of the day you lived to the next day's end
     * (28 hours with 05:00 set) and a clock change (25 hours a day before V10).
     */
    const val MAX_H = 30

    /**
     * 5.2 V10 (B12): today's 10-minute step blocks, heart blocks and heart minutes ([BandDay.stepBins], [BandDay.hrBins],
     * [BandDay.hrMin]) of the day you lived: counted from [origin] (that day's local midnight, so an index still reads as its
     * clock time) to [now], the blocks and minutes before [lived] (the day's start: they are the day before's) 0 or no
     * reading. Only the band's rows ([BandDay.source]). [origin] == [lived] (midnight set) gives what [summarize] gave.
     */
    fun livedBins(d: BandDay, rows: List<HcRow>, origin: Instant, lived: Instant, now: Instant): BandDay {
        val band = rows.filter { it.origin == d.source && !it.start.isAfter(now) }
        val steps = band.filter { it.kind == Kind.STEPS && it.end > lived }
        val hr = band.filter { it.kind == Kind.HEART_RATE && !it.start.isBefore(lived) }
        val cut = Duration.between(origin, lived).toMinutes().toInt().coerceAtLeast(0)
        fun <T> blank(l: List<T>, unit: Int, none: T): List<T> = l.mapIndexed { i, v -> if ((i + 1) * unit <= cut) none else v }
        return d.copy(
            stepBins = if (steps.isEmpty()) emptyList() else blank(stepBins(steps, origin, now), BIN_MIN, 0),
            hrBins = if (hr.isEmpty()) emptyList() else blank(hrBins(hr, origin, now), BIN_MIN, null),
            hrMin = if (hr.isEmpty()) emptyList() else blank(hrBins(hr, origin, now, 1), 1, null),
        )
    }

    /** Median seconds per record for blocks (steps, distance, calories) or between readings for samples (heart rate, cadence, SpO2). */
    fun grain(rows: List<HcRow>): Long? {
        val gaps = if (rows.all { it.start == it.end }) rows.map { it.start }.distinct().sorted().zipWithNext { a, b -> Duration.between(a, b).seconds }
        else rows.map { Duration.between(it.start, it.end).seconds }.filter { it > 0 }
        return gaps.sorted().takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }
    }

    /** Kinds summed over today (rows ending after local midnight). The others show their latest value. */
    private val today = setOf(
        Kind.STEPS, Kind.DISTANCE, Kind.ACTIVE_KCAL, Kind.TOTAL_KCAL, Kind.FLOORS, Kind.HEART_RATE, Kind.EXERCISE,
        Kind.ELEVATION, Kind.CADENCE, Kind.WATER, Kind.FOOD_KCAL, Kind.MINDFUL, Kind.SPEED, Kind.POWER,
    )

    /** Kinds in the 30-day history, in the card's order. Sleep counts for the day it ended; steps, distance and calories are day totals. */
    val TREND_KINDS = listOf(
        Kind.STEPS, Kind.SLEEP, Kind.RESTING_HR, Kind.HRV, Kind.SPO2, Kind.BREATHING, Kind.SKIN_TEMP, Kind.TOTAL_KCAL, Kind.DISTANCE,
        Kind.VO2MAX, Kind.WEIGHT,
    )

    /** One value per local day from the band's records: sleep summed by the day it ended, the rest averaged by the day they were taken. */
    fun daily(rows: List<HcRow>, zone: ZoneId, source: String?): Map<Kind, List<DayPoint>> =
        rows.filter { it.origin == source }.groupBy { it.kind }.mapValues { (kind, rs) ->
            rs.groupBy { it.end.atZone(zone).toLocalDate() }
                .map { (d, v) -> DayPoint(d, if (kind == Kind.SLEEP) v.sumOf { it.value } else v.map { it.value }.average()) }
                .sortedBy { it.date }
        }

    /** The card's numbers for one row: the newest day, and the average of the days before it (today is still running for totals). */
    fun latestAndAverage(points: List<DayPoint>): Pair<DayPoint, Double?>? {
        val last = points.maxByOrNull { it.date } ?: return null
        return last to points.filter { it.date.isBefore(last.date) }.takeIf { it.isNotEmpty() }?.map { it.value }?.average()
    }

    /**
     * P-10: the night of the day that starts at [dayStart], as [DayMath.nightAndNaps] picks it. 6.0 C-63: sessions under an
     * hour apart are one night ([DayMath.join]); the longest that is not a nap or an evening doze ([DayMath.isNight]), so a
     * short night is a short night. The row's value is the minutes asleep of the joined night.
     */
    fun mainNight(
        sleeps: List<HcRow>, dayStart: Instant, zone: ZoneId = ZoneId.systemDefault(), now: Instant? = null, stepsAfter: (Instant) -> Int = { 0 },
    ): HcRow? {
        val n = nightOf(sleeps.map { Sleep(it.start, it.end, it.value.toInt()) }, dayStart, zone, now, stepsAfter) ?: return null
        return HcRow(Kind.SLEEP, sleeps.first().origin, n.start, n.end, n.asleep.toDouble())
    }

    /** [mainNight] on sessions that carry their stage sums ([sessionSleep]): the joined night with its stages. */
    fun nightOf(
        sessions: List<Sleep>, dayStart: Instant, zone: ZoneId = ZoneId.systemDefault(), now: Instant? = null, stepsAfter: (Instant) -> Int = { 0 },
    ): Sleep? {
        val date = DayClock.dayOf(dayStart, zone)
        // 6.0 C-82: a short sleep is today's night only once the user is up for the day (DayMath.settled)
        val joined = DayMath.join(sessions, zone)
        // round 7 C-152 / C-153: the same pick as the day lines (DayMath.pickNight)
        return DayMath.pickNight(joined, date, zone, now, stepsAfter) { it.end > dayStart }
    }

    /**
     * Round 5 C-83: a band session with its stage sums, as HealthReader.sleepOf builds the history's sessions (stages
     * when deep or REM is there; awake when any stage is), so Last night and the history's night join the same way.
     */
    fun sessionSleep(r: HcRow, stages: List<HcRow>): Sleep {
        val inS = stages.filter { st -> if (st.of != null) st.of == r.start else !st.start.isBefore(r.start) && !st.end.isAfter(r.end) }
        fun st(kd: Kind) = inS.filter { it.kind == kd }.sumOf { it.value }.toInt()
        val staged = inS.any { it.kind == Kind.DEEP || it.kind == Kind.REM }
        return Sleep(
            r.start, r.end, r.value.toInt(),
            if (staged) st(Kind.DEEP) else null, if (staged) st(Kind.LIGHT) else null, if (staged) st(Kind.REM) else null,
            awakeOf(inS.isNotEmpty(), st(Kind.AWAKE), java.time.Duration.between(r.start, r.end).toMinutes().toInt(), r.value.toInt()),
        )
    }

    /**
     * Round 6 C-149: a night's awake minutes, one rule for Last night ([sessionSleep]) and the history (HealthReader.sleepOf):
     * with a typed stage (deep, light, REM or awake) the band's awake stages; a night of "sleeping" only, its minutes in bed
     * that no sleeping covers (30 min on both pages, never unknown on one and 30 on the other); no stages at all: unknown.
     */
    fun awakeOf(typed: Boolean, awakeStages: Int, inBed: Int, asleep: Int): Int? =
        if (typed) awakeStages else (inBed - asleep).takeIf { it > 0 }

    /** 6.0 C-83: the minutes of the joined night [n] that no band session covers (the gaps between its parts: awake). */
    fun gapMin(sleeps: List<HcRow>, n: HcRow): Int {
        var covered = 0L
        var at = n.start
        for (r in sleeps.filter { it.end > n.start && it.start < n.end }.sortedBy { it.start }) {
            val a = if (r.start.isAfter(at)) r.start else at
            val b = if (r.end.isBefore(n.end)) r.end else n.end
            if (b.isAfter(a)) { covered += Duration.between(a, b).toMinutes(); at = b }
        }
        return (Duration.between(n.start, n.end).toMinutes() - covered).toInt().coerceAtLeast(0)
    }

    /** 6.0 C-83: stage records with any minute already counted by an earlier record (overlapping sessions) cut off, so no minute counts twice. */
    fun clipStages(rows: List<HcRow>): List<HcRow> {
        val out = ArrayList<HcRow>()
        var at: Instant? = null
        for (r in rows.sortedBy { it.start }) {
            val a = if (at != null && at.isAfter(r.start)) at else r.start
            if (!r.end.isAfter(a)) continue
            out += if (a == r.start) r else r.copy(start = a, value = Duration.between(a, r.end).toMinutes().toDouble())
            at = r.end
        }
        return out
    }

    fun summarize(
        all: List<HcRow>, dayStart: Instant, now: Instant, notAllowed: Set<Kind> = emptySet(), unsupported: Set<Kind> = emptySet(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): BandDay {
        val byOrigin = all.groupBy { it.origin }
        val source = byOrigin.keys.filter(::isBand).maxByOrNull { byOrigin.getValue(it).size }
        val excluded = byOrigin.filterKeys { it != source }.mapValues { it.value.size }.toSortedMap()
        val origins = originsToday(all, dayStart, now)
        val rows = (if (source == null) emptyList() else byOrigin.getValue(source))
            .filter { it.kind !in today || it.end > dayStart }
            .filter { !it.start.isAfter(now) }
        if (rows.isEmpty()) return BandDay(source, excluded, notAllowed = notAllowed, unsupported = unsupported, readAt = now, originsToday = origins)

        val k = rows.groupBy { it.kind }
        fun sum(kind: Kind) = k[kind]?.sumOf { it.value }
        fun latest(kind: Kind) = k[kind]?.maxByOrNull { it.end }
        val hr = k[Kind.HEART_RATE].orEmpty().map { it.value.toInt() }
        // P-10 (critic round 1): last night and today's resting heart rate are picked as the history's day line picks them
        // (DayMath.nightAndNaps: the longest sleep of 3 h or more that ended today; BandHistory.daily: the day's resting
        // records averaged), so Heart, Sleep, Trends and the dashboard show one value. C-29 (round 2): with nothing from
        // today (before the morning sync) both are null: yesterday's nap or resting rate is never shown as "last night" or
        // "this morning"; 6.0 C-63: a nap is never last night, a short night is
        val stepRows = k[Kind.STEPS].orEmpty()
        // round 5 C-83: the night and its stages from DayMath.join over the sessions with their stage sums, as the history's
        // night is joined: Last night and the score page say one asleep and one awake time
        val sessions = k[Kind.SLEEP].orEmpty()
        val stageRows = rows.filter { it.kind in stageKinds }
        val night = nightOf(sessions.map { sessionSleep(it, stageRows) }, dayStart, zone, now) { t -> stepRows.filter { !it.start.isBefore(t) }.sumOf { it.value }.toInt() }
        val sleep = night?.let { HcRow(Kind.SLEEP, sessions.first().origin, it.start, it.end, it.asleep.toDouble()) }
        // round 5 C-121: a night-like sleep that synced but is not settled yet (a short one while the user may still sleep)
        val held = night == null && DayMath.join(sessions.map { sessionSleep(it, stageRows) }, zone).any { it.end > dayStart && DayMath.isNight(it, zone) }
        // the night's stage records for its chart (overlapping sessions' records clipped so no minute is drawn twice)
        val nightStages = clipStages(stageRows.filter { r -> sleep != null && !r.start.isBefore(sleep.start) && !r.end.isAfter(sleep.end) })
        val restToday = k[Kind.RESTING_HR].orEmpty().filter { it.end > dayStart }
        return BandDay(
            source = source,
            excluded = excluded,
            steps = sum(Kind.STEPS)?.toLong(),
            distanceM = sum(Kind.DISTANCE),
            activeKcal = sum(Kind.ACTIVE_KCAL),
            totalKcal = sum(Kind.TOTAL_KCAL),
            floors = sum(Kind.FLOORS),
            hrCount = hr.size,
            hrLow = hr.minOrNull(),
            hrHigh = hr.maxOrNull(),
            restingHr = restToday.takeIf { it.isNotEmpty() }?.map { it.value }?.average()?.roundToInt(),
            hrvMs = latest(Kind.HRV)?.value,
            spo2 = latest(Kind.SPO2)?.value,
            breathing = latest(Kind.BREATHING)?.value,
            // round 7 C-155: each newest row's end, so it is never shown as another night's
            hrvEnd = latest(Kind.HRV)?.end,
            spo2End = latest(Kind.SPO2)?.end,
            breathingEnd = latest(Kind.BREATHING)?.end,
            skinEnd = latest(Kind.SKIN_TEMP)?.end,
            sleepMin = sleep?.value?.toInt(),
            sleepEnd = sleep?.end,
            sleepHeld = held,
            exerciseMin = sum(Kind.EXERCISE)?.toInt(),
            exerciseCount = k[Kind.EXERCISE]?.size ?: 0,
            skinTempDeltaC = latest(Kind.SKIN_TEMP)?.value,
            vo2max = latest(Kind.VO2MAX)?.value,
            elevationM = sum(Kind.ELEVATION),
            cadencePeak = k[Kind.CADENCE]?.maxOf { it.value }?.toInt(),
            deepMin = night?.deep,
            lightMin = night?.light,
            remMin = night?.rem,
            awakeMin = night?.awake,
            newest = rows.maxOf { it.end }.let { if (it.isAfter(now)) now else it },
            stepBins = k[Kind.STEPS]?.let { stepBins(it, dayStart, now) }.orEmpty(),
            hrBins = k[Kind.HEART_RATE]?.let { hrBins(it, dayStart, now) }.orEmpty(),
            hrMin = k[Kind.HEART_RATE]?.let { hrBins(it, dayStart, now, 1) }.orEmpty(),
            stepsNewest = k[Kind.STEPS]?.maxOf { it.end }?.let { if (it.isAfter(now)) now else it },
            sleepStart = sleep?.start,
            stages = nightStages,
            grainS = GRAIN_KINDS.mapNotNull { kind -> k[kind]?.let(::grain)?.let { kind to it } }.toMap(),
            more = Kind.MORE.mapNotNull { kind ->
                val r = k[kind] ?: return@mapNotNull null
                kind to when (kind) {
                    in Kind.SUMMED -> r.sumOf { it.value }
                    in Kind.PEAK -> r.maxOf { it.value }
                    else -> r.maxBy { it.end }.value
                }
            }.toMap(),
            counts = k.mapValues { it.value.size },
            notAllowed = notAllowed,
            unsupported = unsupported,
            readAt = now,
            originsToday = origins,
            hrNewest = k[Kind.HEART_RATE]?.maxOf { it.start },
            restAt = latest(Kind.RESTING_HR)?.end,
            kcalHour = k[Kind.TOTAL_KCAL]?.let { Lanes.perHour(it, dayStart.toEpochMilli()) },
            floorMin = k[Kind.FLOORS]?.let { Lanes.perMinute(it, dayStart.toEpochMilli(), dayMinutes(dayStart)) },
        )
    }
}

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
data class HcRow(val kind: Kind, val origin: String, val start: Instant, val end: Instant, val value: Double)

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
    val sleepMin: Int? = null,
    val sleepEnd: Instant? = null,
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
     * gets. stepBins = band steps per [BandHistory.BIN_MIN]-minute block since local midnight; stages = the latest night's
     * stages in order (sleepStart = its start); grainS = median seconds per record (blocks) or between readings (samples).
     */
    val stepBins: List<Int> = emptyList(),
    /** 2.0: the band's average heart rate per [BandHistory.BIN_MIN]-minute block since local midnight (null = no reading). */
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
)

object BandHistory {
    fun isBand(origin: String) = origin.contains("fitbit", ignoreCase = true)

    const val BIN_MIN = 10
    private val stageKinds = setOf(Kind.DEEP, Kind.LIGHT, Kind.REM, Kind.AWAKE)
    /** Kinds whose detail the Motion card reports, in its order. */
    val GRAIN_KINDS = listOf(Kind.STEPS, Kind.CADENCE, Kind.HEART_RATE, Kind.DISTANCE, Kind.TOTAL_KCAL, Kind.SPO2)

    /** Band steps spread over [BIN_MIN]-minute blocks from local midnight to now, in proportion to each record's overlap. */
    fun stepBins(steps: List<HcRow>, dayStart: Instant, now: Instant): List<Int> {
        val binS = BIN_MIN * 60.0
        val n = Math.ceil(Duration.between(dayStart, now).seconds / binS).toInt().coerceIn(0, 25 * 60 / BIN_MIN)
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
        val n = Math.ceil(Duration.between(dayStart, now).seconds / binS.toDouble()).toInt().coerceIn(0, 25 * 60 / binMin)
        val sum = DoubleArray(n)
        val cnt = IntArray(n)
        for (r in hr) {
            if (r.start.isBefore(dayStart)) continue
            val i = (Duration.between(dayStart, r.start).seconds / binS).toInt()
            if (i in 0 until n) { sum[i] += r.value; cnt[i]++ }
        }
        return List(n) { if (cnt[it] == 0) null else (sum[it] / cnt[it]).roundToInt() }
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

    fun summarize(
        all: List<HcRow>, dayStart: Instant, now: Instant, notAllowed: Set<Kind> = emptySet(), unsupported: Set<Kind> = emptySet(),
    ): BandDay {
        val byOrigin = all.groupBy { it.origin }
        val source = byOrigin.keys.filter(::isBand).maxByOrNull { byOrigin.getValue(it).size }
        val excluded = byOrigin.filterKeys { it != source }.mapValues { it.value.size }.toSortedMap()
        val rows = (if (source == null) emptyList() else byOrigin.getValue(source))
            .filter { it.kind !in today || it.end > dayStart }
            .filter { !it.start.isAfter(now) }
        if (rows.isEmpty()) return BandDay(source, excluded, notAllowed = notAllowed, unsupported = unsupported, readAt = now)

        val k = rows.groupBy { it.kind }
        fun sum(kind: Kind) = k[kind]?.sumOf { it.value }
        fun latest(kind: Kind) = k[kind]?.maxByOrNull { it.end }
        val hr = k[Kind.HEART_RATE].orEmpty().map { it.value.toInt() }
        val sleep = latest(Kind.SLEEP)
        // stage minutes of the latest night only (stages are written inside their sleep session)
        fun inNight(r: HcRow) = sleep != null && !r.start.isBefore(sleep.start) && !r.end.isAfter(sleep.end)
        fun stage(kind: Kind) = k[kind].orEmpty().filter(::inNight).takeIf { it.isNotEmpty() }?.sumOf { it.value }?.toInt()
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
            restingHr = latest(Kind.RESTING_HR)?.value?.toInt(),
            hrvMs = latest(Kind.HRV)?.value,
            spo2 = latest(Kind.SPO2)?.value,
            breathing = latest(Kind.BREATHING)?.value,
            sleepMin = sleep?.value?.toInt(),
            sleepEnd = sleep?.end,
            exerciseMin = sum(Kind.EXERCISE)?.toInt(),
            exerciseCount = k[Kind.EXERCISE]?.size ?: 0,
            skinTempDeltaC = latest(Kind.SKIN_TEMP)?.value,
            vo2max = latest(Kind.VO2MAX)?.value,
            elevationM = sum(Kind.ELEVATION),
            cadencePeak = k[Kind.CADENCE]?.maxOf { it.value }?.toInt(),
            deepMin = stage(Kind.DEEP),
            lightMin = stage(Kind.LIGHT),
            remMin = stage(Kind.REM),
            awakeMin = stage(Kind.AWAKE),
            newest = rows.maxOf { it.end }.let { if (it.isAfter(now)) now else it },
            stepBins = k[Kind.STEPS]?.let { stepBins(it, dayStart, now) }.orEmpty(),
            hrBins = k[Kind.HEART_RATE]?.let { hrBins(it, dayStart, now) }.orEmpty(),
            hrMin = k[Kind.HEART_RATE]?.let { hrBins(it, dayStart, now, 1) }.orEmpty(),
            stepsNewest = k[Kind.STEPS]?.maxOf { it.end }?.let { if (it.isAfter(now)) now else it },
            sleepStart = sleep?.start,
            stages = rows.filter { it.kind in stageKinds && inNight(it) }.sortedBy { it.start },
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
        )
    }
}

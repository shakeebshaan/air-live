package app.small.airlive

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.feature.ExperimentalMindfulnessSessionApi
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.BodyWaterMassRecord
import androidx.health.connect.client.records.BoneMassRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.MindfulnessSessionRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.health.connect.client.records.StepsCadenceRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.changes.DeletionChange
import androidx.health.connect.client.changes.UpsertionChange
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import java.time.YearMonth
import java.time.ZoneId
import kotlin.reflect.KClass

/** Reads the band's synced history from Health Connect, on the phone only. Nothing here leaves the phone. */
@OptIn(ExperimentalMindfulnessSessionApi::class) // mindfulness sessions: read only, asked for only where this phone supports them
class HealthReader(private val ctx: Context) {
    companion object {
        const val PROVIDER = "com.google.android.apps.healthdata"

        private val types: Map<Kind, KClass<out Record>> = linkedMapOf(
            Kind.STEPS to StepsRecord::class,
            Kind.DISTANCE to DistanceRecord::class,
            Kind.ACTIVE_KCAL to ActiveCaloriesBurnedRecord::class,
            Kind.TOTAL_KCAL to TotalCaloriesBurnedRecord::class,
            Kind.FLOORS to FloorsClimbedRecord::class,
            Kind.HEART_RATE to HeartRateRecord::class,
            Kind.RESTING_HR to RestingHeartRateRecord::class,
            Kind.HRV to HeartRateVariabilityRmssdRecord::class,
            Kind.SPO2 to OxygenSaturationRecord::class,
            Kind.BREATHING to RespiratoryRateRecord::class,
            Kind.SLEEP to SleepSessionRecord::class,
            Kind.EXERCISE to ExerciseSessionRecord::class,
            Kind.SKIN_TEMP to SkinTemperatureRecord::class,
            Kind.VO2MAX to Vo2MaxRecord::class,
            Kind.ELEVATION to ElevationGainedRecord::class,
            Kind.CADENCE to StepsCadenceRecord::class, // read with the steps permission
            // 1.5: every other type Google Health can write
            Kind.WEIGHT to WeightRecord::class,
            Kind.BODY_FAT to BodyFatRecord::class,
            Kind.HEIGHT to HeightRecord::class,
            Kind.LEAN_MASS to LeanBodyMassRecord::class,
            Kind.BONE_MASS to BoneMassRecord::class,
            Kind.BODY_WATER to BodyWaterMassRecord::class,
            Kind.BMR to BasalMetabolicRateRecord::class,
            Kind.BODY_TEMP to BodyTemperatureRecord::class,
            Kind.BP_SYS to BloodPressureRecord::class, // also gives BP_DIA
            Kind.GLUCOSE to BloodGlucoseRecord::class,
            Kind.WATER to HydrationRecord::class,
            Kind.FOOD_KCAL to NutritionRecord::class,
            Kind.MINDFUL to MindfulnessSessionRecord::class,
            Kind.SPEED to SpeedRecord::class,
            Kind.POWER to PowerRecord::class,
        )

        val PERMISSIONS: Set<String> = types.values.map { HealthPermission.getReadPermission(it) }.toSet()

        /** Types that exist only in newer Health Connect versions; asking for them on an older one would fail. */
        private val featureOf = mapOf(
            Kind.SKIN_TEMP to HealthConnectFeatures.FEATURE_SKIN_TEMPERATURE,
            Kind.MINDFUL to HealthConnectFeatures.FEATURE_MINDFULNESS_SESSION,
        )

        /** Summed over today; VO2 max and body measures change rarely (last 30 days); the rest: latest of the last 48 h. */
        private val dayKinds = setOf(
            Kind.STEPS, Kind.DISTANCE, Kind.ACTIVE_KCAL, Kind.TOTAL_KCAL, Kind.FLOORS, Kind.HEART_RATE, Kind.EXERCISE, Kind.ELEVATION,
            Kind.CADENCE, Kind.WATER, Kind.FOOD_KCAL, Kind.MINDFUL, Kind.SPEED, Kind.POWER,
        )
        private val monthKinds = setOf(
            Kind.VO2MAX, Kind.WEIGHT, Kind.BODY_FAT, Kind.HEIGHT, Kind.LEAN_MASS, Kind.BONE_MASS, Kind.BODY_WATER, Kind.BMR,
            Kind.BODY_TEMP, Kind.BP_SYS, Kind.GLUCOSE,
        )

        /** Read as records over 30 days for the history card (about one a day each); steps, distance and calories are summed by Health Connect. */
        private val trendRecordKinds = listOf(Kind.SLEEP, Kind.RESTING_HR, Kind.HRV, Kind.SPO2, Kind.BREATHING, Kind.SKIN_TEMP, Kind.VO2MAX, Kind.WEIGHT)
        private val trendSums: Map<Kind, Pair<KClass<out Record>, AggregateMetric<*>>> = linkedMapOf(
            Kind.STEPS to (StepsRecord::class to StepsRecord.COUNT_TOTAL),
            Kind.DISTANCE to (DistanceRecord::class to DistanceRecord.DISTANCE_TOTAL),
            Kind.TOTAL_KCAL to (TotalCaloriesBurnedRecord::class to TotalCaloriesBurnedRecord.ENERGY_TOTAL),
            // 3.2 L12: the band's active calories a day (everyday movement against workouts)
            Kind.ACTIVE_KCAL to (ActiveCaloriesBurnedRecord::class to ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
            // 3.1: food (F24) and climb (F20) a day, for the app's own day history
            Kind.FOOD_KCAL to (NutritionRecord::class to NutritionRecord.ENERGY_TOTAL),
            Kind.ELEVATION to (ElevationGainedRecord::class to ElevationGainedRecord.ELEVATION_GAINED_TOTAL),
        )
        /** 3.1 F23 / F35: Health Connect's permission to read days older than 30 before the first grant (asked only from those cards). */
        const val HISTORY = HealthPermission.PERMISSION_READ_HEALTH_DATA_HISTORY
        /** 3.2 L1: reading the band's steps while Air Live is closed (the still alert's band check); asked only from that card. */
        const val BACKGROUND = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
        /** 3.2 L11: weight, asked again only from the weight card when it was refused. */
        val WEIGHT: String = HealthPermission.getReadPermission(WeightRecord::class)
        /** The 30-day history and the week's workouts change slowly: read them at most this often (and on Check again). */
        private val SLOW_EVERY: Duration = Duration.ofMinutes(15)

        private val stageKind = mapOf(
            SleepSessionRecord.STAGE_TYPE_DEEP to Kind.DEEP, SleepSessionRecord.STAGE_TYPE_LIGHT to Kind.LIGHT,
            SleepSessionRecord.STAGE_TYPE_REM to Kind.REM, SleepSessionRecord.STAGE_TYPE_AWAKE to Kind.AWAKE,
            SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED to Kind.AWAKE,
        )

        private val asleep = setOf(
            SleepSessionRecord.STAGE_TYPE_SLEEPING, SleepSessionRecord.STAGE_TYPE_LIGHT,
            SleepSessionRecord.STAGE_TYPE_DEEP, SleepSessionRecord.STAGE_TYPE_REM,
        )
    }

    /** HealthConnectClient.SDK_AVAILABLE, SDK_UNAVAILABLE or SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED. */
    fun sdkStatus(): Int = HealthConnectClient.getSdkStatus(ctx, PROVIDER)

    private val client by lazy { HealthConnectClient.getOrCreate(ctx) }

    suspend fun granted(): Set<String> = client.permissionController.getGrantedPermissions()

    /** Kinds this phone's Health Connect cannot hold yet (skin temperature, mindfulness need a newer version). */
    fun unsupported(): Set<Kind> = featureOf.filterValues { f ->
        try {
            client.features.getFeatureStatus(f) != HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
        } catch (_: Exception) {
            true
        }
    }.keys

    /** What to ask Health Connect for on this phone. */
    fun permissions(): Set<String> = PERMISSIONS - unsupported().map { HealthPermission.getReadPermission(types.getValue(it)) }.toSet()

    /** 4.0 Setup: every type plus older days and reading with the app closed, when this phone's Health Connect has them (one sheet). */
    fun setupPermissions(): Set<String> = permissions() + buildSet {
        val f = try { client.features } catch (_: Exception) { null } ?: return@buildSet
        fun has(feature: Int) = try { f.getFeatureStatus(feature) == HealthConnectFeatures.FEATURE_STATUS_AVAILABLE } catch (_: Exception) { false }
        if (has(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY)) add(HISTORY)
        if (has(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND)) add(BACKGROUND)
    }

    private var slowAt: Instant? = null
    private var slow: Pair<List<Workout>, Map<Kind, List<DayPoint>>> = emptyList<Workout>() to emptyMap()
    private var slowSleeps: List<Sleep> = emptyList()
    /** 3.1: a workout's measured numbers do not change once synced: aggregated once per session (key: start, end). */
    private val workoutCache = HashMap<Pair<Instant, Instant>, Workout>()

    /** 3.1: null = this phone's Health Connect cannot give older days; else whether its history permission is granted. */
    suspend fun historyAllowed(): Boolean? = try {
        if (client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_HISTORY) != HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) null
        else HISTORY in granted()
    } catch (_: Exception) {
        null
    }
    private var slowError: String? = null

    /** 3.2 L1: null = this phone's Health Connect cannot read while the app is closed; else whether that is allowed. */
    suspend fun backgroundAllowed(): Boolean? = try {
        if (client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) != HealthConnectFeatures.FEATURE_STATUS_AVAILABLE) null
        else BACKGROUND in granted()
    } catch (_: Exception) {
        null
    }

    /**
     * 3.2 L1: the band's steps between [from] and [to] (epoch ms), read with Air Live closed. Null when that is not
     * allowed or not possible here (the still alert then uses the phone's signals only).
     */
    suspend fun bandStepsInBackground(source: String, from: Long, to: Long): Long? = try {
        val g = granted()
        if (BACKGROUND !in g || HealthPermission.getReadPermission(StepsRecord::class) !in g || to <= from) null
        else client.aggregate(
            AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), TimeRangeFilter.between(Instant.ofEpochMilli(from), Instant.ofEpochMilli(to)), setOf(DataOrigin(source))),
        )[StepsRecord.COUNT_TOTAL]
    } catch (_: Exception) {
        null
    }

    /** Drops the cached history and workouts, so the next read fetches them again (Check again, new permissions). */
    fun forget() {
        slowAt = null
    }

    suspend fun read(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): BandDay {
        val dayStart = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
        val recent = now.minus(Duration.ofHours(48))
        val allowed = granted()
        val rows = ArrayList<HcRow>()
        val notAllowed = HashSet<Kind>()
        val unsupported = unsupported()
        for ((kind, type) in types) {
            if (kind in unsupported) continue
            if (HealthPermission.getReadPermission(type) !in allowed) {
                notAllowed += kind
                continue
            }
            val from = when (kind) {
                in dayKinds -> dayStart
                in monthKinds -> now.minus(Duration.ofDays(30))
                else -> recent
            }
            try {
                for (r in all(type, from, now)) rows += flatten(kind, r)
            } catch (_: SecurityException) {
                notAllowed += kind
            }
        }
        val day = BandHistory.summarize(rows, dayStart, now, notAllowed, unsupported)
        val source = day.source ?: return day
        val last = slowAt
        if (last == null || Duration.between(last, now) > SLOW_EVERY || now.isBefore(last)) {
            // a failure here keeps the last good history instead of blanking the whole screen
            try {
                slow = workouts(source, now, allowed) to trends(source, now, zone, allowed, unsupported)
                slowSleeps = sleeps(source, now, zone, allowed)
                slowAt = now
                slowError = null
            } catch (e: Exception) {
                slowError = "${e.javaClass.simpleName}: ${e.message?.take(120)}"
            }
        }
        // 3.1: today minute by minute for the insights (the band's rows only)
        val band = rows.filter { it.origin == source }
        val todayMin = Minutes.of(now.atZone(zone).toLocalDate(), zone, band.filter { it.kind == Kind.HEART_RATE }, band.filter { it.kind == Kind.STEPS })
        return day.copy(workouts = slow.first, trends = slow.second, slowError = slowError, sleeps = slowSleeps, todayMin = todayMin, slowAt = slowAt)
    }

    /** 3.1: the band's sleep sessions ending in the last 31 days, each with its stages. */
    private suspend fun sleeps(source: String, now: Instant, zone: ZoneId, allowed: Set<String>): List<Sleep> {
        if (!can(SleepSessionRecord::class, allowed)) return emptyList()
        val from = now.atZone(zone).toLocalDate().minusDays(31).atStartOfDay(zone).toInstant()
        return all(SleepSessionRecord::class, from, now).filter { it.metadata.dataOrigin.packageName == source }.map(::sleepOf)
    }

    private fun sleepOf(r: SleepSessionRecord): Sleep {
        fun st(vararg t: Int) = r.stages.filter { it.stage in t }.sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }.toInt()
        val slept = if (r.stages.isEmpty()) Duration.between(r.startTime, r.endTime).toMinutes().toInt()
        else r.stages.filter { it.stage in asleep }.sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }.toInt()
        val staged = r.stages.any { it.stage == SleepSessionRecord.STAGE_TYPE_DEEP || it.stage == SleepSessionRecord.STAGE_TYPE_REM }
        return Sleep(
            r.startTime, r.endTime, slept,
            if (staged) st(SleepSessionRecord.STAGE_TYPE_DEEP) else null,
            if (staged) st(SleepSessionRecord.STAGE_TYPE_LIGHT) else null,
            if (staged) st(SleepSessionRecord.STAGE_TYPE_REM) else null,
            if (r.stages.isEmpty()) null else st(SleepSessionRecord.STAGE_TYPE_AWAKE, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED),
        )
    }

    /** 3.1: one past local day of the band's heart rate and steps, minute by minute (null = not allowed). */
    suspend fun minutes(date: LocalDate, zone: ZoneId, source: String): Minutes? {
        val allowed = granted()
        val from = date.atStartOfDay(zone).toInstant()
        val to = date.plusDays(1).atStartOfDay(zone).toInstant()
        if (!can(HeartRateRecord::class, allowed) && !can(StepsRecord::class, allowed)) return null
        val hr = if (can(HeartRateRecord::class, allowed)) all(HeartRateRecord::class, from, to).filter { it.metadata.dataOrigin.packageName == source }.flatMap { flatten(Kind.HEART_RATE, it) } else emptyList()
        val st = if (can(StepsRecord::class, allowed)) all(StepsRecord::class, from, to).filter { it.metadata.dataOrigin.packageName == source }.flatMap { flatten(Kind.STEPS, it) } else emptyList()
        return Minutes.of(date, zone, hr, st)
    }

    /**
     * 3.1 F23 / F35: with the history permission, the days from about a year ago up to 31 days ago as day summaries
     * (steps, distance, calories by day; resting heart rate, HRV and sleep sessions). Without it, Health Connect gives
     * nothing older than 30 days before the first grant, and this is not called.
     */
    suspend fun year(source: String, zone: ZoneId, now: Instant = Instant.now()): List<DayRec> {
        val allowed = granted()
        if (HISTORY !in allowed) return emptyList()
        val today = now.atZone(zone).toLocalDate()
        val fromDay = today.minusDays(400)
        val toDay = today.minusDays(31)
        val from = fromDay.atStartOfDay(zone).toInstant()
        val to = toDay.atStartOfDay(zone).toInstant()
        val out = HashMap<LocalDate, DayRec>()
        fun upd(d: LocalDate, f: (DayRec) -> DayRec) { out[d] = f(out[d] ?: DayRec(d)) }
        val sums = buildSet<AggregateMetric<*>> {
            if (can(StepsRecord::class, allowed)) add(StepsRecord.COUNT_TOTAL)
            if (can(DistanceRecord::class, allowed)) add(DistanceRecord.DISTANCE_TOTAL)
            if (can(TotalCaloriesBurnedRecord::class, allowed)) add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
        }
        if (sums.isNotEmpty()) {
            client.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(sums, TimeRangeFilter.between(fromDay.atStartOfDay(), toDay.atStartOfDay()), Period.ofDays(1), setOf(DataOrigin(source))),
            ).forEach { g ->
                val d = g.startTime.toLocalDate()
                upd(d) { r ->
                    r.copy(
                        steps = g.result[StepsRecord.COUNT_TOTAL]?.toInt()?.takeIf { it > 0 },
                        distM = g.result[DistanceRecord.DISTANCE_TOTAL]?.inMeters?.takeIf { it > 0 },
                        kcal = g.result[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories?.takeIf { it > 0 },
                    )
                }
            }
        }
        if (can(RestingHeartRateRecord::class, allowed)) {
            all(RestingHeartRateRecord::class, from, to).filter { it.metadata.dataOrigin.packageName == source }
                .groupBy { it.time.atZone(zone).toLocalDate() }.forEach { (d, l) -> upd(d) { it.copy(rest = l.map { r -> r.beatsPerMinute.toDouble() }.average()) } }
        }
        if (can(HeartRateVariabilityRmssdRecord::class, allowed)) {
            all(HeartRateVariabilityRmssdRecord::class, from, to).filter { it.metadata.dataOrigin.packageName == source }
                .groupBy { it.time.atZone(zone).toLocalDate() }.forEach { (d, l) -> upd(d) { it.copy(hrv = l.map { r -> r.heartRateVariabilityMillis }.average()) } }
        }
        if (can(SleepSessionRecord::class, allowed)) {
            val ss = all(SleepSessionRecord::class, from, to).filter { it.metadata.dataOrigin.packageName == source }.map(::sleepOf)
            ss.map { it.end.atZone(zone).toLocalDate() }.distinct().forEach { d ->
                val (n, naps) = DayMath.nightAndNaps(d, zone, ss)
                if (n != null || naps.isNotEmpty()) upd(d) { it.copy(night = n, naps = naps) }
            }
        }
        return out.values.filter { it.date.isBefore(toDay) }.sortedBy { it.date }
    }

    // ------------------------------------------------------------ 3.4: all of it, month by month (M1), and the change notes

    /** The record kinds the read-back keeps per day (the band's origin only, as every other read). */
    private val keptKinds = listOf(Kind.RESTING_HR, Kind.HRV, Kind.SPO2, Kind.BREATHING, Kind.SKIN_TEMP, Kind.VO2MAX, Kind.WEIGHT)

    /**
     * 3.4 M1: one month of the band's records: the day totals (steps, distance, calories, climb), the night values,
     * the sleep sessions and every day by the minute (heart rate low / mean / high and steps), read in weeks so no
     * single read is large. A rate-limit or quota answer from Health Connect becomes [TooFast] (the read-back waits).
     */
    suspend fun month(source: String, m: YearMonth, zone: ZoneId, today: LocalDate): MonthData = hcCall {
        val allowed = granted()
        val first = m.atDay(1)
        val last = minOf(m.atEndOfMonth(), today)
        if (last.isBefore(first)) return@hcCall MonthData(m, emptyList(), emptyList(), 0)
        val from = first.atStartOfDay(zone).toInstant()
        val to = last.plusDays(1).atStartOfDay(zone).toInstant()
        val origin = setOf(DataOrigin(source))
        var records = 0
        val out = HashMap<LocalDate, DayRec>()
        fun upd(d: LocalDate, f: (DayRec) -> DayRec) { if (!d.isBefore(first) && !d.isAfter(last)) out[d] = f(out[d] ?: DayRec(d)) }
        val sums = buildSet<AggregateMetric<*>> {
            if (can(StepsRecord::class, allowed)) add(StepsRecord.COUNT_TOTAL)
            if (can(DistanceRecord::class, allowed)) add(DistanceRecord.DISTANCE_TOTAL)
            if (can(TotalCaloriesBurnedRecord::class, allowed)) add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
            if (can(ElevationGainedRecord::class, allowed)) add(ElevationGainedRecord.ELEVATION_GAINED_TOTAL)
        }
        if (sums.isNotEmpty()) {
            client.aggregateGroupByPeriod(AggregateGroupByPeriodRequest(sums, TimeRangeFilter.between(first.atStartOfDay(), last.plusDays(1).atStartOfDay()), Period.ofDays(1), origin)).forEach { g ->
                val steps = g.result[StepsRecord.COUNT_TOTAL]?.toInt()?.takeIf { it > 0 }
                val dist = g.result[DistanceRecord.DISTANCE_TOTAL]?.inMeters?.takeIf { it > 0 }
                val kcal = g.result[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories?.takeIf { it > 0 }
                val climb = g.result[ElevationGainedRecord.ELEVATION_GAINED_TOTAL]?.inMeters?.takeIf { it > 0 }
                if (steps != null || dist != null || kcal != null || climb != null) {
                    records++
                    upd(g.startTime.toLocalDate()) { it.copy(steps = steps, distM = dist, kcal = kcal, climbM = climb) }
                }
            }
        }
        val rows = ArrayList<HcRow>()
        for (kind in keptKinds) {
            val type = types.getValue(kind)
            if (kind in unsupported() || !can(type, allowed)) continue
            val rs = all(type, from, to).filter { it.metadata.dataOrigin.packageName == source }
            records += rs.size
            for (r in rs) rows += flatten(kind, r).filter { it.kind == kind }
        }
        val daily = BandHistory.daily(rows, zone, source)
        fun v(k: Kind, d: LocalDate) = daily[k]?.firstOrNull { it.date == d }?.value
        daily.values.flatten().map { it.date }.distinct().forEach { d ->
            upd(d) { it.copy(rest = v(Kind.RESTING_HR, d), hrv = v(Kind.HRV, d), spo2 = v(Kind.SPO2, d), breath = v(Kind.BREATHING, d), skin = v(Kind.SKIN_TEMP, d), vo2 = v(Kind.VO2MAX, d), weight = v(Kind.WEIGHT, d)) }
        }
        val sleeps = if (can(SleepSessionRecord::class, allowed)) {
            // a night that ends on the 1st began in the month before: read from the evening before the month
            all(SleepSessionRecord::class, from.minus(Duration.ofHours(14)), to).filter { it.metadata.dataOrigin.packageName == source }.map(::sleepOf)
        } else emptyList()
        records += sleeps.size
        var d = first
        while (!d.isAfter(last)) {
            val (n, naps) = DayMath.nightAndNaps(d, zone, sleeps)
            if (n != null || naps.isNotEmpty()) upd(d) { it.copy(night = n, naps = naps) }
            d = d.plusDays(1)
        }
        val minutes = ArrayList<Minutes>()
        if (can(HeartRateRecord::class, allowed) || can(StepsRecord::class, allowed)) {
            var w = first
            while (!w.isAfter(last)) {
                val wEnd = minOf(w.plusDays(6), last)
                val a = w.atStartOfDay(zone).toInstant()
                val b = wEnd.plusDays(1).atStartOfDay(zone).toInstant()
                val hr = if (can(HeartRateRecord::class, allowed)) all(HeartRateRecord::class, a, b).filter { it.metadata.dataOrigin.packageName == source }.also { records += it.size }.flatMap { flatten(Kind.HEART_RATE, it) } else emptyList()
                val st = if (can(StepsRecord::class, allowed)) all(StepsRecord::class, a, b).filter { it.metadata.dataOrigin.packageName == source }.flatMap { flatten(Kind.STEPS, it) } else emptyList()
                var k = w
                while (!k.isAfter(wEnd)) {
                    val ks = k.atStartOfDay(zone).toInstant()
                    val ke = k.plusDays(1).atStartOfDay(zone).toInstant()
                    val mm = Minutes.of(k, zone, hr.filter { !it.start.isBefore(ks) && it.start.isBefore(ke) }, st.filter { it.end.isAfter(ks) && it.start.isBefore(ke) })
                    if (!mm.isEmpty()) minutes += mm
                    k = k.plusDays(1)
                }
                w = wEnd.plusDays(1)
            }
        }
        // the day lines also carry what the minutes say (wear, beats, stress, walking)
        val byDay = minutes.associateBy { it.date }
        val recs = out.values.map { r ->
            val mm = byDay[r.date] ?: return@map r
            val dv = DayMath.derive(mm, r.rest, listOfNotNull(r.night) + r.naps, zone)
            r.copy(wear = dv.wear, beats = dv.beats, stress = dv.stress, walkSteps = dv.walkSteps, walkBeats = dv.walkBeats, hrAvg = dv.hrAvg)
        } + minutes.filter { it.date !in out }.map { mm ->
            val dv = DayMath.derive(mm, null, emptyList(), zone)
            DayRec(mm.date, wear = dv.wear, beats = dv.beats, walkSteps = dv.walkSteps, walkBeats = dv.walkBeats, hrAvg = dv.hrAvg)
        }
        MonthData(m, recs.sortedBy { it.date }, minutes, records)
    }

    /** The types whose change notes the app follows (the ones the read-back keeps), with their read permission held. */
    private suspend fun noteTypes(): Set<KClass<out Record>> {
        val allowed = granted()
        val ks = keptKinds + listOf(Kind.STEPS, Kind.DISTANCE, Kind.TOTAL_KCAL, Kind.ELEVATION, Kind.HEART_RATE, Kind.SLEEP)
        return ks.filter { it !in unsupported() }.map { types.getValue(it) }.filter { can(it, allowed) }.toSet()
    }

    /** 3.4: a change token for the band's records (null = nothing to follow yet). */
    suspend fun changesToken(source: String): String? = hcCall {
        val t = noteTypes()
        if (t.isEmpty()) null else client.getChangesToken(ChangesTokenRequest(t, setOf(DataOrigin(source))))
    }

    /** The time a followed record covers (the library keeps its interval / instant interfaces internal). */
    private fun span(r: Record): Pair<Instant, Instant>? = when (r) {
        is StepsRecord -> r.startTime to r.endTime
        is DistanceRecord -> r.startTime to r.endTime
        is TotalCaloriesBurnedRecord -> r.startTime to r.endTime
        is ElevationGainedRecord -> r.startTime to r.endTime
        is HeartRateRecord -> r.startTime to r.endTime
        is SleepSessionRecord -> r.startTime to r.endTime
        is SkinTemperatureRecord -> r.startTime to r.endTime
        is RestingHeartRateRecord -> r.time to r.time
        is HeartRateVariabilityRmssdRecord -> r.time to r.time
        is OxygenSaturationRecord -> r.time to r.time
        is RespiratoryRateRecord -> r.time to r.time
        is Vo2MaxRecord -> r.time to r.time
        is WeightRecord -> r.time to r.time
        else -> null
    }

    /**
     * 3.4: what changed since [token]: written or edited records with their time span, deletions, the next token, and
     * whether the token had expired (then the caller reads the last 30 days again).
     */
    suspend fun changes(token: String): Triple<List<HcChange>, String?, Boolean> = hcCall {
        val out = ArrayList<HcChange>()
        var t = token
        while (true) {
            val r = client.getChanges(t)
            if (r.changesTokenExpired) return@hcCall Triple(out, null, true)
            for (c in r.changes) when (c) {
                is UpsertionChange -> out += span(c.record)?.let { (a, b) -> HcChange.Upsert(a, b) } ?: HcChange.Delete
                is DeletionChange -> out += HcChange.Delete
            }
            t = r.nextChangesToken
            if (!r.hasMore) break
        }
        Triple(out, t, false)
    }

    /**
     * 3.4: how many records each app has written to Health Connect, per type, all time (the types this app may read).
     * Counting only: nothing is kept. At most [cap] records are counted per type.
     */
    suspend fun originScan(now: Instant = Instant.now(), cap: Int = 200_000): Map<Kind, Map<String, Int>> = hcCall {
        val allowed = granted()
        val unsup = unsupported()
        val out = LinkedHashMap<Kind, Map<String, Int>>()
        for ((kind, type) in types) {
            if (kind in unsup || !can(type, allowed)) continue
            val counts = HashMap<String, Int>()
            var token: String? = null
            var n = 0
            do {
                val page = client.readRecords(ReadRecordsRequest(type, TimeRangeFilter.before(now), pageSize = 5000, pageToken = token))
                for (r in page.records) counts.merge(r.metadata.dataOrigin.packageName, 1, Int::plus)
                n += page.records.size
                token = page.pageToken
            } while (token != null && n < cap)
            if (counts.isNotEmpty()) out[kind] = counts
        }
        out
    }

    /** Health Connect calls of the read-back: a refused permission stays an error; anything else (rate limit, quota, a busy service) means wait and try again. */
    private suspend fun <R> hcCall(f: suspend () -> R): R = try {
        f()
    } catch (e: SecurityException) {
        throw e
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        throw TooFast("${e.javaClass.simpleName}: ${e.message?.take(120)}")
    }

    private suspend fun <T : Record> all(type: KClass<T>, from: Instant, to: Instant): List<T> {
        val out = ArrayList<T>()
        var token: String? = null
        do {
            val page = client.readRecords(ReadRecordsRequest(type, TimeRangeFilter.between(from, to), pageSize = 5000, pageToken = token))
            out += page.records
            token = page.pageToken
        } while (token != null && out.size < 50_000)
        return out
    }

    private fun can(type: KClass<out Record>, allowed: Set<String>) = HealthPermission.getReadPermission(type) in allowed

    /** The band's workouts of the last 7 days (newest first, at most 10), each with what the band measured during it. */
    private suspend fun workouts(source: String, now: Instant, allowed: Set<String>): List<Workout> {
        if (!can(ExerciseSessionRecord::class, allowed)) return emptyList()
        val origin = setOf(DataOrigin(source))
        val metrics = buildSet<AggregateMetric<*>> {
            if (can(HeartRateRecord::class, allowed)) { add(HeartRateRecord.BPM_AVG); add(HeartRateRecord.BPM_MAX) }
            if (can(StepsRecord::class, allowed)) add(StepsRecord.COUNT_TOTAL)
            if (can(DistanceRecord::class, allowed)) add(DistanceRecord.DISTANCE_TOTAL)
            if (can(TotalCaloriesBurnedRecord::class, allowed)) add(TotalCaloriesBurnedRecord.ENERGY_TOTAL)
        }
        // 3.1: 30 days (F14, F22, F27); the WORKOUTS card still lists the last 7
        return all(ExerciseSessionRecord::class, now.minus(Duration.ofDays(30)), now)
            .filter { it.metadata.dataOrigin.packageName == source }
            .sortedByDescending { it.startTime }
            .take(40)
            .map { s ->
                val key = s.startTime to s.endTime
                // a session that ended over an hour ago is settled: its numbers are kept, not aggregated again
                workoutCache[key]?.takeIf { Duration.between(s.endTime, now).toHours() >= 1 }?.let { return@map it }
                val w = Workout(
                    type = exerciseName(s.exerciseType),
                    title = s.title?.takeIf { it.isNotBlank() }, start = s.startTime, end = s.endTime,
                    laps = s.laps.size, route = s.exerciseRouteResult !is ExerciseRouteResult.NoData,
                )
                if (metrics.isEmpty()) return@map w
                val a = client.aggregate(AggregateRequest(metrics, TimeRangeFilter.between(s.startTime, s.endTime), origin))
                w.copy(
                    avgHr = a[HeartRateRecord.BPM_AVG]?.toInt(), maxHr = a[HeartRateRecord.BPM_MAX]?.toInt(),
                    steps = a[StepsRecord.COUNT_TOTAL], distanceM = a[DistanceRecord.DISTANCE_TOTAL]?.inMeters,
                    kcal = a[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories,
                ).also { workoutCache[key] = it }
            }
    }

    /** The last 30 days from the band, one value a day. */
    private suspend fun trends(source: String, now: Instant, zone: ZoneId, allowed: Set<String>, unsupported: Set<Kind>): Map<Kind, List<DayPoint>> {
        val today = now.atZone(zone).toLocalDate()
        val from = today.minusDays(29).atStartOfDay(zone).toInstant()
        val rows = ArrayList<HcRow>()
        for (kind in trendRecordKinds) {
            val type = types.getValue(kind)
            if (kind in unsupported || !can(type, allowed)) continue
            for (r in all(type, from, now)) rows += flatten(kind, r).filter { it.kind == kind }
        }
        val out = BandHistory.daily(rows, zone, source).toMutableMap()
        val sums = trendSums.filter { can(it.value.first, allowed) }
        if (sums.isNotEmpty()) {
            val groups = client.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    sums.values.map { it.second }.toSet(),
                    TimeRangeFilter.between(today.minusDays(29).atStartOfDay(), now.atZone(zone).toLocalDateTime()),
                    Period.ofDays(1),
                    setOf(DataOrigin(source)),
                ),
            )
            for (kind in sums.keys) {
                val pts = groups.mapNotNull { g ->
                    val v = when (kind) {
                        Kind.STEPS -> g.result[StepsRecord.COUNT_TOTAL]?.toDouble()
                        Kind.DISTANCE -> g.result[DistanceRecord.DISTANCE_TOTAL]?.inMeters
                        Kind.FOOD_KCAL -> g.result[NutritionRecord.ENERGY_TOTAL]?.inKilocalories
                        Kind.ELEVATION -> g.result[ElevationGainedRecord.ELEVATION_GAINED_TOTAL]?.inMeters
                        Kind.ACTIVE_KCAL -> g.result[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
                        else -> g.result[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories
                    }
                    v?.takeIf { it > 0 }?.let { DayPoint(g.startTime.toLocalDate(), it) }
                }
                if (pts.isNotEmpty()) out[kind] = pts
            }
        }
        return out
    }

    private fun flatten(kind: Kind, r: Record): List<HcRow> {
        val o = r.metadata.dataOrigin.packageName
        return when (r) {
            is StepsRecord -> listOf(HcRow(kind, o, r.startTime, r.endTime, r.count.toDouble()))
            is DistanceRecord -> listOf(HcRow(kind, o, r.startTime, r.endTime, r.distance.inMeters))
            is ActiveCaloriesBurnedRecord -> listOf(HcRow(kind, o, r.startTime, r.endTime, r.energy.inKilocalories))
            is TotalCaloriesBurnedRecord -> listOf(HcRow(kind, o, r.startTime, r.endTime, r.energy.inKilocalories))
            is FloorsClimbedRecord -> listOf(HcRow(kind, o, r.startTime, r.endTime, r.floors))
            is HeartRateRecord -> r.samples.map { HcRow(kind, o, it.time, it.time, it.beatsPerMinute.toDouble()) }
            is RestingHeartRateRecord -> listOf(HcRow(kind, o, r.time, r.time, r.beatsPerMinute.toDouble()))
            is HeartRateVariabilityRmssdRecord -> listOf(HcRow(kind, o, r.time, r.time, r.heartRateVariabilityMillis))
            is OxygenSaturationRecord -> listOf(HcRow(kind, o, r.time, r.time, r.percentage.value))
            is RespiratoryRateRecord -> listOf(HcRow(kind, o, r.time, r.time, r.rate))
            is SleepSessionRecord -> {
                val mins = if (r.stages.isEmpty()) Duration.between(r.startTime, r.endTime).toMinutes()
                else r.stages.filter { it.stage in asleep }.sumOf { Duration.between(it.startTime, it.endTime).toMinutes() }
                listOf(HcRow(kind, o, r.startTime, r.endTime, mins.toDouble())) +
                    r.stages.mapNotNull { st ->
                        stageKind[st.stage]?.let { HcRow(it, o, st.startTime, st.endTime, Duration.between(st.startTime, st.endTime).toMinutes().toDouble()) }
                    }
            }
            is SkinTemperatureRecord ->
                if (r.deltas.isEmpty()) emptyList()
                else listOf(HcRow(kind, o, r.startTime, r.endTime, r.deltas.map { it.delta.inCelsius }.average()))
            is Vo2MaxRecord -> listOf(HcRow(kind, o, r.time, r.time, r.vo2MillilitersPerMinuteKilogram))
            is ElevationGainedRecord -> listOf(HcRow(kind, o, r.startTime, r.endTime, r.elevation.inMeters))
            is StepsCadenceRecord -> r.samples.map { HcRow(kind, o, it.time, it.time, it.rate) }
            is ExerciseSessionRecord ->
                listOf(HcRow(kind, o, r.startTime, r.endTime, Duration.between(r.startTime, r.endTime).toMinutes().toDouble()))
            is WeightRecord -> listOf(HcRow(kind, o, r.time, r.time, r.weight.inKilograms))
            is BodyFatRecord -> listOf(HcRow(kind, o, r.time, r.time, r.percentage.value))
            is HeightRecord -> listOf(HcRow(kind, o, r.time, r.time, r.height.inMeters * 100))
            is LeanBodyMassRecord -> listOf(HcRow(kind, o, r.time, r.time, r.mass.inKilograms))
            is BoneMassRecord -> listOf(HcRow(kind, o, r.time, r.time, r.mass.inKilograms))
            is BodyWaterMassRecord -> listOf(HcRow(kind, o, r.time, r.time, r.mass.inKilograms))
            is BasalMetabolicRateRecord -> listOf(HcRow(kind, o, r.time, r.time, r.basalMetabolicRate.inKilocaloriesPerDay))
            is BodyTemperatureRecord -> listOf(HcRow(kind, o, r.time, r.time, r.temperature.inCelsius))
            is BloodPressureRecord -> listOf(
                HcRow(Kind.BP_SYS, o, r.time, r.time, r.systolic.inMillimetersOfMercury),
                HcRow(Kind.BP_DIA, o, r.time, r.time, r.diastolic.inMillimetersOfMercury),
            )
            is BloodGlucoseRecord -> listOf(HcRow(kind, o, r.time, r.time, r.level.inMillimolesPerLiter))
            is HydrationRecord -> listOf(HcRow(kind, o, r.startTime, r.endTime, r.volume.inLiters))
            is NutritionRecord -> r.energy?.let { listOf(HcRow(kind, o, r.startTime, r.endTime, it.inKilocalories)) }.orEmpty()
            is MindfulnessSessionRecord ->
                listOf(HcRow(kind, o, r.startTime, r.endTime, Duration.between(r.startTime, r.endTime).toMinutes().toDouble()))
            is SpeedRecord -> r.samples.map { HcRow(kind, o, it.time, it.time, it.speed.inKilometersPerHour) }
            is PowerRecord -> r.samples.map { HcRow(kind, o, it.time, it.time, it.power.inWatts) }
            else -> emptyList()
        }
    }

    /** A workout's name from public Health Connect constants (the library's own name map is internal to it). */
    private fun exerciseName(type: Int): String = when (type) {
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING -> "run"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "treadmill run"
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "walk"
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "hike"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING -> "ride"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "stationary bike"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "pool swim"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "open water swim"
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "yoga"
        ExerciseSessionRecord.EXERCISE_TYPE_PILATES -> "pilates"
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING -> "strength training"
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "weightlifting"
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> "HIIT"
        ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL -> "elliptical"
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> "rowing machine"
        ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING -> "stair climbing"
        ExerciseSessionRecord.EXERCISE_TYPE_DANCING -> "dancing"
        ExerciseSessionRecord.EXERCISE_TYPE_BADMINTON -> "badminton"
        ExerciseSessionRecord.EXERCISE_TYPE_CRICKET -> "cricket"
        ExerciseSessionRecord.EXERCISE_TYPE_TENNIS -> "tennis"
        ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS -> "martial arts"
        else -> "workout"
    }
}

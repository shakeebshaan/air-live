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
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.Period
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
        )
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

    private var slowAt: Instant? = null
    private var slow: Pair<List<Workout>, Map<Kind, List<DayPoint>>> = emptyList<Workout>() to emptyMap()
    private var slowError: String? = null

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
                slowAt = now
                slowError = null
            } catch (e: Exception) {
                slowError = "${e.javaClass.simpleName}: ${e.message?.take(120)}"
            }
        }
        return day.copy(workouts = slow.first, trends = slow.second, slowError = slowError)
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
        return all(ExerciseSessionRecord::class, now.minus(Duration.ofDays(7)), now)
            .filter { it.metadata.dataOrigin.packageName == source }
            .sortedByDescending { it.startTime }
            .take(10)
            .map { s ->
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
                )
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

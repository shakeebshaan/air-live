package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** A full sample day (no real data): 19:30 on 6 Dec, a morning walk, an evening run, a 7 h night, 30 days of history. */
object Sample {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val day: LocalDate = LocalDate.of(2026, 12, 6)
    private val dayStart: Instant = day.atStartOfDay(zone).toInstant()
    val now: Instant = dayStart.plusSeconds((19 * 60 + 30) * 60L)
    private fun noise(i: Int) = fract(sin(i * 12.9898f) * 43758.547f)
    private fun at(min: Int): Instant = dayStart.plusSeconds(min * 60L)

    private val stepBins = List(117) { i ->
        val m = i * 10
        when {
            m < 7 * 60 + 10 -> 0
            m < 7 * 60 + 50 -> 880 + (noise(i) * 260).toInt()
            m in 9 * 60 until 9 * 60 + 20 -> 420 + (noise(i) * 120).toInt()
            m in 13 * 60 until 13 * 60 + 30 -> 600 + (noise(i) * 150).toInt()
            m in 18 * 60 until 18 * 60 + 40 -> 1450 + (noise(i) * 220).toInt()
            noise(i + 500) < 0.35f -> 0
            else -> (noise(i) * 140).toInt()
        }
    }
    private val hrBins: List<Int?> = List(117) { i ->
        val m = i * 10
        when {
            m < 7 * 60 + 5 -> 53 + (noise(i) * 6).toInt()
            m < 7 * 60 + 50 -> 98 + (noise(i) * 10).toInt()
            m in 18 * 60 until 18 * 60 + 40 -> 142 + (noise(i) * 26).toInt()
            m in 13 * 60 until 13 * 60 + 30 -> 92 + (noise(i) * 8).toInt()
            noise(i + 900) < 0.05f -> null
            else -> 67 + (noise(i) * 14).toInt()
        }
    }
    private val sleepStart = at(-50)
    private val sleepEnd = at(7 * 60 + 5)
    val stages: List<HcRow> = run {
        val plan = listOf(
            Kind.LIGHT to 24, Kind.DEEP to 52, Kind.LIGHT to 38, Kind.REM to 20, Kind.AWAKE to 6, Kind.LIGHT to 50, Kind.DEEP to 30,
            Kind.LIGHT to 36, Kind.REM to 34, Kind.AWAKE to 8, Kind.LIGHT to 58, Kind.REM to 48, Kind.LIGHT to 46, Kind.AWAKE to 25,
        )
        var t = sleepStart
        plan.map { (k, m) -> HcRow(k, "com.fitbit.FitbitMobile", t, t.plusSeconds(m * 60L).also { t = it }, m.toDouble()) }
    }
    private fun series(base: Double, amp: Double, jitter: Double, latest: Double) =
        List(30) { d -> DayPoint(day.minusDays(29L - d), if (d == 29) latest else base + amp * sin(d * 0.7) + jitter * (noise(d * 7) - 0.5)) }
    private val trends = mapOf(
        Kind.STEPS to series(8200.0, 2400.0, 2600.0, 9284.0),
        Kind.SLEEP to series(405.0, 40.0, 50.0, 436.0),
        Kind.RESTING_HR to series(60.0, 2.5, 3.0, 58.0),
        Kind.HRV to series(42.0, 5.0, 7.0, 49.0),
        Kind.SPO2 to series(95.6, 0.4, 0.8, 96.4),
        Kind.BREATHING to series(14.6, 0.5, 0.6, 14.0),
        Kind.SKIN_TEMP to series(0.0, 0.3, 0.4, -0.2),
        Kind.TOTAL_KCAL to series(2350.0, 180.0, 220.0, 2140.0),
        Kind.DISTANCE to series(6100.0, 1800.0, 1600.0, 6900.0),
        Kind.VO2MAX to List(30) { d -> DayPoint(day.minusDays(29L - d), 43.5 + d * 0.02) },
    )
    private val workouts = listOf(
        Workout("running", "Evening run", at(18 * 60), at(18 * 60 + 40), avgHr = 148, maxHr = 171, steps = 4980, distanceM = 5600.0, kcal = 412.0),
        Workout("walking", null, at(-24 * 60 + 7 * 60 + 15), at(-24 * 60 + 7 * 60 + 55), avgHr = 104, maxHr = 118, steps = 4300, distanceM = 3100.0, kcal = 190.0),
    )
    val history = BandDay(
        source = "com.fitbit.FitbitMobile", excluded = emptyMap(),
        steps = 9284, distanceM = 6900.0, activeKcal = 640.0, totalKcal = 2140.0, floors = null,
        hrCount = 4120, hrLow = 51, hrHigh = 171, restingHr = 58, hrvMs = 49.0, spo2 = 96.4, breathing = 14.0,
        sleepMin = 436, sleepEnd = sleepEnd, exerciseMin = 40, exerciseCount = 1, skinTempDeltaC = -0.2, vo2max = 44.1,
        elevationM = 18.0, cadencePeak = 164, deepMin = 82, lightMin = 252, remMin = 102, awakeMin = 39,
        newest = now.minusSeconds(9 * 60), stepBins = stepBins, hrBins = hrBins, sleepStart = sleepStart, stages = stages,
        grainS = mapOf(Kind.STEPS to 60L, Kind.HEART_RATE to 5L), workouts = workouts, trends = trends, readAt = now,
    )
    private val hist = List(180) { i -> (100 + 10 * sin(i / 19.0) + 3 * sin(i / 4.3) + i * 0.05).roundToInt() }
    private val band = listOf(
        BandService(Gatt.uuid(0x180A), "Device information", true, listOf(BandChar(Gatt.uuid(0x2A24), "Model", "read", "Fitbit Air"))),
        BandService(HeartRate.SERVICE, "Heart rate", true, listOf(BandChar(HeartRate.MEASUREMENT, "Heart rate", "notify", "${hist.last()} bpm", 2417))),
        BandService(Gatt.uuid(0x180F), "Battery", true, listOf(BandChar(Gatt.uuid(0x2A19), "Battery level", "read/notify", "71%"))),
        BandService(UUID.fromString("adabfb00-6e7d-4601-bda2-bffaa68956ba"), "Private service adabfb00", false, emptyList()),
    )
    val live = UiState(
        status = "Live from Google Fitbit Air", device = "Google Fitbit Air", connected = true, bpm = hist.last(), contact = true,
        hrHistory = hist, hrPackets = 2417, band = band, batteryPct = 71, hc = HcState.READY, history = history,
        lat = 46.5012, lon = 9.5034, accuracyM = 5f, fixAgeS = 0, locationSource = "GPS",
    )
}

/**
 * Renders the real screens with the sample day (no phone, no band), with every effect frozen at one moment. Since 3.0
 * the pager has seven pages: LIVE 0, MOVE 1, MAP 2, DAY 3, SLEEP 4, TRENDS 5, DATA 6. The 2.0 renders keep 2.0's sample
 * (no age: plain bpm bands); the 3.0 ones use [Sample3]'s made-up run.
 */
class AirShotsTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5, useDeviceResolution = true)

    private val noop = object : Actions {
        override fun scan() {}
        override fun connect(f: Found) {}
        override fun disconnect() {}
        override fun toggleRecord() {}
        override fun share() {}
        override fun openMap() {}
        override fun allowHistory() {}
        override fun refreshHistory() {}
    }

    private fun shot(page: Int, s: UiState = Sample.live, t: Float = 3.4f, name: String? = null, gravity: Float = 0.25f) = paparazzi.snapshot(name) {
        CompositionLocalProvider(
            LocalFxTime provides t, LocalTilt provides remember { mutableStateOf(Offset(5f, -4f)) },
            LocalGravity provides remember { mutableFloatStateOf(gravity) }, LocalMotion provides remember { Sample3.motion(t) },
        ) { AirApp(s, noop, page) }
    }

    // 2.0's pages, still there
    @Test fun live() = shot(0)
    @Test fun day() = shot(3)
    @Test fun sleep() = shot(4)
    @Test fun trends() = shot(5)
    @Test fun data() = shot(6)
    @Test fun searching() = shot(0, UiState(scanning = true, hc = HcState.READY, history = Sample.history), 1.1f)
    @Test fun noHistory() = shot(3, Sample.live.copy(history = null, hc = HcState.ASK))

    // 3.0: zones, MOVE, MAP, liquid rings, recording
    @Test fun live3() = shot(0, Sample3.ui)
    @Test fun move() = shot(1, Sample3.ui)
    @Test fun map() = shot(2, Sample3.ui)
    @Test fun mapRecording() = shot(2, Sample3.recording, 5f)
    @Test fun day3() = shot(3, Sample3.ui, 2.2f)
    @Test fun trends3() = shot(5, Sample3.ui)

    /**
     * Frames for the 3.0 demo clip (AIR_FRAMES=1 only), 15 a second: LIVE 3 s, MOVE 3 s, MAP 3.4 s (the trail draws in),
     * DAY 2.6 s (the liquid sloshes as the phone tips). Sounds are laid on afterwards from the app's own WAVs.
     */
    @Test fun frames() {
        if (System.getenv("AIR_FRAMES") != "1") return
        var n = 0
        for ((page, secs) in listOf(0 to 3.0f, 1 to 3.0f, 2 to 3.4f, 3 to 2.6f)) {
            for (f in 0 until (secs * 15).toInt()) {
                val t = f / 15f
                paparazzi.snapshot(name = "f%03d".format(n++)) {
                    CompositionLocalProvider(
                        LocalFxTime provides t,
                        LocalTilt provides remember(t) { mutableStateOf(Offset(7f * sin(t * 1.3f), 5f * cos(t * 0.9f))) },
                        LocalGravity provides remember(t) { mutableFloatStateOf(0.45f * sin(t * 1.6f)) },
                        LocalMotion provides remember(t) { Sample3.motion(t + 2f) },
                    ) { AirApp(if (page == 2) Sample3.recording else Sample3.ui, noop, page) }
                }
            }
        }
    }
}

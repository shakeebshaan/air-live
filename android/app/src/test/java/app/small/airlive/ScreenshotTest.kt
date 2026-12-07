package app.small.airlive

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sin

/** Renders the real screen code with sample numbers (no phone, no band). */
class ScreenshotTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 7400), useDeviceResolution = true) // tall: the whole scrolling screen in one picture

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

    private fun c(id: Int, name: String, props: String, value: String? = null, n: Int = 0) = BandChar(Gatt.uuid(id), name, props, value, n)

    private val band = listOf(
        BandService(Gatt.uuid(0x1800), "Generic access", true, listOf(c(0x2A00, "Device name", "read", "Fitbit Air"))),
        BandService(Gatt.uuid(0x180A), "Device information", true, listOf(
            c(0x2A29, "Maker", "read", "Google"), c(0x2A24, "Model", "read", "Fitbit Air"), c(0x2A26, "Firmware", "read", "1.4.2"),
        )),
        BandService(HeartRate.SERVICE, "Heart rate", true, listOf(
            c(0x2A37, "Heart rate", "notify", "78 bpm", 1284), c(0x2A38, "Worn on", "read", "wrist"),
        )),
        BandService(Gatt.uuid(0x180F), "Battery", true, listOf(c(0x2A19, "Battery level", "read/notify", "64%"))),
        BandService(UUID.fromString("adabfb00-6e7d-4601-bda2-bffaa68956ba"), "Private service adabfb00", false, listOf(
            BandChar(UUID.fromString("adabfb01-6e7d-4601-bda2-bffaa68956ba"), "private adabfb01", "write"),
        )),
    )

    // 08:00 on a sample day: 48 blocks of 10 min (a short walk at 07:00, quiet night)
    private val bins = List(48) { i -> when (i) { in 36..38 -> 40 + i * 3; in 42..44 -> 820 + (i - 42) * 140; in 45..47 -> 210 - (i - 45) * 50; else -> if (i % 7 == 3) 12 else 0 } }

    private val night: List<HcRow> = run {
        val plan = listOf(Kind.LIGHT to 22, Kind.DEEP to 48, Kind.LIGHT to 40, Kind.REM to 18, Kind.AWAKE to 6, Kind.LIGHT to 55, Kind.DEEP to 24,
            Kind.LIGHT to 38, Kind.REM to 32, Kind.AWAKE to 9, Kind.LIGHT to 60, Kind.REM to 55, Kind.LIGHT to 40, Kind.AWAKE to 16)
        var t = Instant.parse("2026-12-05T17:29:00Z")
        plan.map { (k, m) -> HcRow(k, "com.fitbit.FitbitMobile", t, t.plusSeconds(m * 60L).also { t = it }, m.toDouble()) }
    }

    private val day = BandDay(
        source = "com.fitbit.FitbitMobile", excluded = mapOf("com.google.android.apps.fitness" to 12),
        steps = 6412, distanceM = 4630.0, activeKcal = 312.0, totalKcal = 1784.0, floors = 7.0,
        hrCount = 1093, hrLow = 54, hrHigh = 132, restingHr = 61, hrvMs = 42.0, spo2 = 96.0, breathing = 14.6,
        sleepMin = 432, sleepEnd = Instant.parse("2026-12-06T01:12:00Z"), exerciseMin = 34, exerciseCount = 1,
        skinTempDeltaC = -0.3, vo2max = 42.5, elevationM = 12.0, cadencePeak = 118, deepMin = 72, lightMin = 255, remMin = 105, awakeMin = 31,
        stepBins = bins, sleepStart = night.first().start, stages = night,
        grainS = mapOf(Kind.STEPS to 60L, Kind.CADENCE to 60L, Kind.HEART_RATE to 5L, Kind.DISTANCE to 60L, Kind.TOTAL_KCAL to 60L, Kind.SPO2 to 86_400L),
        newest = Instant.parse("2026-12-06T07:48:00Z"), readAt = Instant.parse("2026-12-06T08:00:00Z"),
        more = mapOf(Kind.WEIGHT to 70.0, Kind.HEIGHT to 175.0, Kind.BMR to 1652.0, Kind.WATER to 1.25, Kind.SPEED to 6.8),
        workouts = listOf(
            Workout("walking", null, Instant.parse("2026-12-06T01:30:00Z"), Instant.parse("2026-12-06T02:04:00Z"), 112, 141, 3120, 2410.0, 186.0, route = true),
            Workout("running", "Evening run", Instant.parse("2026-12-03T12:40:00Z"), Instant.parse("2026-12-03T13:12:00Z"), 151, 172, 4890, 5120.0, 362.0, laps = 5),
        ),
        trends = run {
            val end = LocalDate.parse("2026-12-06")
            fun series(n: Int, f: (Int) -> Double) = List(n) { i -> DayPoint(end.minusDays((n - 1 - i).toLong()), f(i)) }
            mapOf(
                Kind.STEPS to series(30) { i -> if (i == 29) 6412.0 else 7000 + 2600 * sin(i / 2.3) + (i % 5) * 300 },
                Kind.SLEEP to series(30) { i -> 400 + 45 * sin(i / 1.7) },
                Kind.RESTING_HR to series(30) { i -> 63 - i * 0.07 + sin(i / 2.0) },
                Kind.HRV to series(28) { i -> 40 + 6 * sin(i / 3.0) },
                Kind.SPO2 to series(26) { i -> 95.5 + 0.8 * sin(i / 2.5) },
                Kind.BREATHING to series(30) { i -> 14.4 + 0.5 * sin(i / 4.0) },
                Kind.SKIN_TEMP to series(30) { i -> 0.4 * sin(i / 3.3) },
                Kind.TOTAL_KCAL to series(30) { i -> if (i == 29) 1784.0 else 2300 + 280 * sin(i / 2.3) },
                Kind.DISTANCE to series(30) { i -> if (i == 29) 4630.0 else 5200 + 1900 * sin(i / 2.3) },
                Kind.VO2MAX to series(4) { i -> 42.0 + i * 0.2 },
            )
        },
    )

    @Test fun live() {
        val hist = List(150) { i -> (80 + 12 * sin(i / 22.0) + 2 * sin(i / 3.1)).roundToInt() }
        paparazzi.snapshot {
            LiveScreen(
                UiState(
                    status = "Live from Fitbit Air", device = "Fitbit Air", connected = true,
                    bpm = hist.last(), contact = true, rrMs = 60_000 / hist.last(), hrHistory = hist, hrPackets = 1284,
                    lat = 51.50072, lon = -0.12462, accuracyM = 4f, speedMps = 1.4f, fixAgeS = 0, locationSource = "GPS",
                    band = band, batteryPct = 64, hc = HcState.READY, history = day, recording = true, rows = 1279,
                ),
                noop,
            )
        }
    }

    @Test fun askHistory() {
        paparazzi.snapshot {
            LiveScreen(
                UiState(status = "Live from Fitbit Air", device = "Fitbit Air", connected = true, bpm = 72, hrHistory = List(40) { 70 + it % 5 },
                    hrPackets = 40, band = band, batteryPct = 64, hc = HcState.ASK),
                noop,
            )
        }
    }

    @Test fun pickBand() {
        paparazzi.snapshot {
            LiveScreen(
                UiState(
                    status = "Tap your band to connect", scanning = true,
                    found = listOf(Found("Google Fitbit Air", "AA", -58, true, paired = true), Found("Google Fitbit Air", "CC", 0, false, paired = true), Found("Treadmill HR", "BB", -81, true)),
                ),
                noop,
            )
        }
    }
}

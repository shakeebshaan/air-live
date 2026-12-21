package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test

/*
 * 4.10 fork P renders: T9 air pressure (Your heart in your day section, Trends card, its screen), T10 phone held low (Phone
 * sensors), T12 loud listening (inside Calls and headphones), T14 lift or stairs (Steps, the climbs screen), each switched
 * off and without its sensor too. Made-up readings and made-up place names only.
 */
private val zone: ZoneId = ZoneId.systemDefault()
private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

internal object GaugesSamples {
    private const val MIN = 60_000L
    private const val DAY = 86_400_000L
    private val now = Sample.now.toEpochMilli()
    private fun ms(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** One front: 8 hPa down over a day, then back up over three. */
    private fun front(x: Double): Double = when {
        x < 0 -> 0.0
        x < 1 -> -8.0 * x
        x < 4 -> -8.0 + 8.0 * (x - 1) / 3
        else -> 0.0
    }

    /**
     * 48 days every 15 minutes up to now: a slow swing, a small daily tide and seven fronts (the last two days ago), so 47
     * night-to-night changes with 7 drop days; the screen keeps the last 14 days of readings, as the app does.
     */
    private val all: List<Hpa> = run {
        val t0 = (now - 48 * DAY) / (15 * MIN) * (15 * MIN)
        val fronts = listOf(44, 37, 31, 24, 17, 9, 2).map { ms(today.minusDays(it.toLong()), 4) }
        (0..(48 * 96)).map { k ->
            val t = t0 + k * 15 * MIN
            val d = (t - t0) / DAY.toDouble()
            val f = fronts.sumOf { front((t - it).toDouble() / DAY) }
            Hpa(t, 1013.0 + 3.0 * sin(d / 2.2) + f + 0.6 * sin(2 * PI * (t % DAY) / DAY))
        }.filter { it.t <= now }
    }
    val readings: List<Hpa> = all.filter { it.t > now - 14 * DAY }
    val nights = PressureMath.nights(all, zone)
    val changes = PressureMath.changes(nights)
    val cmp = PressureCmp(
        listOf(
            CmpRow("Mood", "of 5", 2.9, 7, 3.6, 38, 0.02, true, dec = 1),
            CmpRow("A headache", "of days", 43.0, 7, 11.0, 38, 0.03, true, share = true),
            CmpRow("Energy", "of 5", 2.8, 6, 3.3, 35, 0.11, false, dec = 1),
            CmpRow("That night's sleep", "asleep", 418.0, 7, 431.0, 38, 0.4, false),
            CmpRow("Next morning's resting rate", "bpm", 59.0, 7, 57.0, 38, 0.21, false),
            CmpRow("Next morning's HRV", "ms", null, 3, null, 30, null, false),
        ),
        7, 38, 2,
    )
    val pressure = PressureRes(readings, nights, changes, cmp)

    val tilt = TiltRes((13 downTo 0).map { k ->
        TiltDay(today.minusDays(k.toLong()), (25 + (k * 17) % 50) * 60, (140 + (k * 23) % 90) * 60, 6 + (k * 5) % 18)
    })
    val loud = LoudRes((6 downTo 0).map { k -> LoudDay(today.minusDays(k.toLong()), 40 + (k * 13) % 70, 6 + (k * 11) % 30) })

    val climbs = ClimbRes(listOf(
        Climb(ms(today.minusDays(6), 9, 2), ms(today.minusDays(6), 9, 2) + 38_000, 3.2, 19, "Office"),
        Climb(ms(today.minusDays(5), 9, 5), ms(today.minusDays(5), 9, 5) + 24_000, 12.4, 1, "Office"),
        Climb(ms(today.minusDays(4), 18, 40), ms(today.minusDays(4), 18, 40) + 30_000, 3.0, 17, "Home"),
        Climb(ms(today.minusDays(3), 9, 1), ms(today.minusDays(3), 9, 1) + 26_000, 12.1, 0, "Office"),
        Climb(ms(today.minusDays(2), 13, 15), ms(today.minusDays(2), 13, 15) + 41_000, 5.8, 5, null),
        Climb(ms(today.minusDays(1), 9, 4), ms(today.minusDays(1), 9, 4) + 25_000, 12.3, 2, "Office"),
        Climb(ms(today, 9, 3), ms(today, 9, 3) + 52_000, 9.1, 31, "Office"),
        Climb(ms(today, 12, 30), ms(today, 12, 30) + 22_000, 12.2, 0, "Office"),
        Climb(ms(today, 18, 55), ms(today, 18, 55) + 33_000, 3.1, 18, "Home"),
    ))

    val costs = mapOf(
        GaugesKeys.T9_ON to BattCost(31.0, 22.5, 2.31, 2.05, false),
        GaugesKeys.T10_ON to BattCost(1.2, 22.5, 2.4, 2.05, false),
        GaugesKeys.T12_ON to BattCost(12.0, 22.5, 2.1, 2.05, false),
        GaugesKeys.T14_ON to BattCost(26.0, 22.5, 2.42, 2.05, false),
    )

    val full = GaugesRes(now, pressure, tilt, loud, climbs, costs)

    fun gauges(
        st: UiState = CS.ui, res: GaugesRes? = full, on: Set<String> = GaugesKeys.SAMPLERS.toSet() + GaugesKeys.T10_NUDGE,
        baro: Boolean = true, gravity: Boolean = true, steps: Boolean = true,
    ): UiState = st.copy(out = st.out.copy(
        gauges = GaugesUi(true, baro, gravity, steps, res),
        prefs = st.out.prefs - (GaugesKeys.SAMPLERS + GaugesKeys.T10_NUDGE).toSet() + on.associateWith { "1" },
    ))
}

/** A section alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.gaugesAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearGaugesShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val pressure = X410.ROUTE + "gauges/pressure"
    private val climbs = X410.ROUTE + "gauges/climbs"

    // T9 on Your heart in your day, the Trends card, the screen
    @Test fun pressureSection() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Your heart in your day") { PressureSection(it) }
    @Test fun pressureSectionOff() = paparazzi.gaugesAlone(GaugesSamples.gauges(res = null, on = emptySet()), "Your heart in your day", only = false) { PressureSection(it) }
    @Test fun pressureNoSensor() = paparazzi.gaugesAlone(GaugesSamples.gauges(res = null, baro = false), "Your heart in your day", only = false) { PressureSection(it) }
    @Test fun pressureTrendsCard() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Trends") { PressureTrendsCard(it) }
    @Test fun pressureTrendsCardNotYet() = paparazzi.gaugesAlone(GaugesSamples.gauges(res = GaugesSamples.full.copy(pressure = GaugesSamples.pressure.copy(changes = emptyList(), nights = GaugesSamples.nights.take(1)))), "Trends", only = false) { PressureTrendsCard(it) }
    @Test fun pressureScreen() = paparazzi.both(GaugesSamples.gauges(), tab = 1, stack = listOf(pressure))

    // T10 on Phone sensors
    @Test fun phoneLowSection() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Phone sensors") { PhoneLowSection(it) }
    @Test fun phoneLowOff() = paparazzi.gaugesAlone(GaugesSamples.gauges(res = null, on = emptySet()), "Phone sensors", only = false) { PhoneLowSection(it) }

    // T12 inside Calls and headphones
    @Test fun loudRows() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Your heart in your day") { Section("Calls and headphones") { LoudListeningRows(it) } }
    @Test fun loudRowsOff() = paparazzi.gaugesAlone(GaugesSamples.gauges(res = null, on = emptySet()), "Your heart in your day", only = false) { Section("Calls and headphones") { LoudListeningRows(it) } }

    // T14 on Steps, the climbs screen
    @Test fun liftStairsSection() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Steps") { LiftStairsSection(it) }
    @Test fun liftStairsNoStepCounter() = paparazzi.gaugesAlone(
        GaugesSamples.gauges(steps = false, res = GaugesSamples.full.copy(climbs = ClimbRes(GaugesSamples.climbs.climbs.map { it.copy(steps = null) }))),
        "Steps", only = false,
    ) { LiftStairsSection(it) }
    @Test fun liftStairsOff() = paparazzi.gaugesAlone(GaugesSamples.gauges(res = null, on = emptySet()), "Steps", only = false) { LiftStairsSection(it) }
    @Test fun climbsScreen() = paparazzi.both(GaugesSamples.gauges(), tab = 2, stack = listOf(climbs))
}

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
 * 5.2 row B5 (Pressure sensor) renders, CLEAR light, CLEAR dark and REDLINE: T9 air pressure with nights the sensor missed
 * filled from the weather service (section and screen), on a phone with no pressure sensor (weather on, weather off), R8's
 * price list with flights from the phone's stairs climbs and with neither source, and O5's spikes with a stairs label.
 * Made-up readings only.
 */
private object B5 {
    private const val MIN = 60_000L
    private const val HOUR = 3_600_000L
    private const val DAY = 86_400_000L
    private val zone: ZoneId = ZoneId.systemDefault()
    private val now = Sample.now.toEpochMilli()
    private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
    private fun ms(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private fun front(x: Double): Double = when {
        x < 0 -> 0.0
        x < 1 -> -8.0 * x
        x < 4 -> -8.0 + 8.0 * (x - 1) / 3
        else -> 0.0
    }

    /** The same made-up weather as the 4.10 renders: a slow swing, seven fronts and a small daily tide, where the phone is. */
    private val t0 = (now - 48 * DAY) / (15 * MIN) * (15 * MIN)
    private val fronts = listOf(44, 37, 31, 24, 17, 9, 2).map { ms(today.minusDays(it.toLong()), 4) }
    private fun at(t: Long): Double {
        val d = (t - t0) / DAY.toDouble()
        return 1013.0 + 3.0 * sin(d / 2.2) + fronts.sumOf { front((t - it).toDouble() / DAY) } + 0.6 * sin(2 * PI * (t % DAY) / DAY)
    }

    /** The phone sits 120 m up: the weather service's sea-level pressure reads about 14 hPa higher. */
    private const val SEA = 14.0

    private fun smallHours(t: Long, dates: Set<LocalDate>): Boolean {
        val z = java.time.Instant.ofEpochMilli(t).atZone(zone)
        return z.toLocalDate() in dates && z.hour in PressureMath.NIGHT_FROM until PressureMath.NIGHT_TO
    }

    /** The sensor every 15 minutes for 48 days, with no readings in the small hours of today, yesterday and 4 days ago. */
    private val missed = setOf(today, today.minusDays(1), today.minusDays(4))
    private val sensor: List<Hpa> = (0..(48 * 96)).map { k -> t0 + k * 15 * MIN }.filter { it <= now && !smallHours(it, missed) }.map { Hpa(it, at(it)) }

    /** The weather service's hours for the last 14 days (sea level). */
    private val wx14: List<Hpa> = ((now - 14 * DAY) / HOUR * HOUR).let { h0 -> (0..(14 * 24)).map { h0 + it * HOUR } }.filter { it <= now }.map { Hpa(it, at(it) + SEA) }

    val mixed: PressureRes = run {
        val (ns, ch) = PressureMath.both(sensor, wx14, zone)
        val drops = ch.count { it.drop }
        PressureRes(sensor.filter { it.t > now - 14 * DAY }, ns, ch, GaugesSamples.cmp.copy(dropDays = drops, otherDays = ch.size - drops - 2, tagged = 2), wx14)
    }

    /** A phone with no pressure sensor: 30 days of the weather service's hours only. */
    val wxOnly: PressureRes = run {
        val wx = ((now - 30 * DAY) / HOUR * HOUR).let { h0 -> (0..(30 * 24)).map { h0 + it * HOUR } }.filter { it <= now }.map { Hpa(it, at(it) + SEA) }
        val (ns, ch) = PressureMath.both(emptyList(), wx, zone)
        PressureRes(emptyList(), ns, ch, PressureMath.compare(ch, emptyList(), emptyList(), emptySet(), zone), wx.filter { it.t > now - 14 * DAY })
    }

    fun gauges(p: PressureRes?, baro: Boolean = true, wxOn: Boolean = true): UiState {
        val st = GaugesSamples.gauges(res = p?.let { GaugesSamples.full.copy(pressure = it) }, baro = baro)
        return st.copy(trail = st.trail.copy(wxOn = wxOn))
    }

    fun price(climbs: Boolean): UiState {
        val prices = PriceSamples.full.prices!!.map { if (it.kind == PriceKind.FLIGHT && climbs) Price(PriceKind.FLIGHT, 3.6, 14) else it }
        return PriceSamples.price(u = PriceSamples.full.copy(prices = prices, floors = false, climbs = climbs))
    }

    /** Today's spikes with one on the stairs (the phone's pressure sensor saw the climb) and a few stairs days before. */
    val spikes: UiState = run {
        val base = PlanSamples.spikes.map { if (it.phone == "Walking · band steps" && it.t >= ms(today, 0)) it.copy(phone = "Stairs · phone pressure") else it }
        val earlier = (1..5).map { k -> Spike(ms(today.minusDays(k.toLong() * 2), 8, 52), 69, 97, 'L', phone = "Stairs · phone pressure") }
        PlanSamples.ui(PlanSamples.plans().copy(spikes = (base + earlier).sortedBy { it.t }))
    }
}

/** A section alone: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.b5Alone(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides true, LocalState provides st) {
                    Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

/** A whole screen: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.b5App(st: UiState, tab: Int, stack: List<String>) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
                ClearApp(st, noop40, tab, stack, null, null)
            }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides true) {
                    ClearApp(st, noop40, tab, stack, null, null)
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

class PressureB5ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // T9: the sensor missed three small hours; the weather service filled them
    @Test fun pressureFilledFromTheWeather() = paparazzi.b5Alone(B5.gauges(B5.mixed), "Your heart in your day") { PressureSection(it) }
    @Test fun pressureScreenFilledFromTheWeather() = paparazzi.b5App(B5.gauges(B5.mixed), tab = 1, stack = listOf(X410.ROUTE + "gauges/pressure"))

    // T9 on a phone with no pressure sensor: the weather service only; and with the weather off
    @Test fun pressureNoSensorFromTheWeather() = paparazzi.b5Alone(B5.gauges(B5.wxOnly, baro = false), "Your heart in your day") { PressureSection(it) }
    @Test fun pressureNoSensorWeatherOff() = paparazzi.b5Alone(B5.gauges(null, baro = false, wxOn = false), "Your heart in your day") { PressureSection(it) }
    @Test fun pressureTrendsCardFromTheWeather() = paparazzi.b5Alone(B5.gauges(B5.wxOnly, baro = false), "Trends") { PressureTrendsCard(it) }

    // R8: flights from the stairs climbs, and with neither the band's floors nor the climbs
    @Test fun priceListFlightsFromClimbs() = paparazzi.b5Alone(B5.price(climbs = true), "Calories burned") { PriceCaloriesSections(it) }
    @Test fun priceListNoFloorsNoClimbs() = paparazzi.b5Alone(B5.price(climbs = false), "Calories burned") { PriceCaloriesSections(it) }

    // O5: a spike on the stairs labelled by the phone
    @Test fun spikesWithAStairsLabel() = paparazzi.b5Alone(B5.spikes, "Stress") { SpikesSection(it) }
}

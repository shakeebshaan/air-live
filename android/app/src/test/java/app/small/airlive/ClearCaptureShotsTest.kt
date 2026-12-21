package app.small.airlive

import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import kotlin.math.cos
import kotlin.math.sin

/*
 * 4.14b fork D renders: X8 the zone capture map with made-up routes around a made-up spot (lat 0.5, lon 0.5): the territory,
 * a route recording now, nothing yet, no age set, the zero-network build; light and dark.
 */
internal object CapShots {
    val today: LocalDate = Sample34.today
    private val zone = Sample34.zone
    val band = 111 to 130 // 60-70 % of 220 - 35

    /** A made-up loop walked on [day] around (lat, lon): warm-up and cool-down under the band, the middle in it. */
    private fun loop(day: LocalDate, lat: Double, lon: Double, w: Double, h: Double, n: Int = 160): List<Pt> {
        val t0 = day.atTime(7, 0).atZone(zone).toInstant().toEpochMilli()
        return (0 until n).map { i ->
            val a = 2 * Math.PI * i / n
            Pt(
                t0 + i * 12_000L, lat + h * sin(a) + 0.0003 * sin(5 * a), lon + w * cos(a), acc = 8f,
                bpm = if (i < 18 || i > n - 14) 98 + i % 5 else 112 + i % 15,
            )
        }
    }

    private val routes: List<List<Pt>> by lazy {
        listOf(
            loop(today.minusWeeks(9), 0.5, 0.5, 0.004, 0.003),
            loop(today.minusWeeks(8), 0.502, 0.497, 0.003, 0.004),
            loop(today.minusWeeks(7), 0.499, 0.505, 0.0045, 0.0025),
            loop(today.minusWeeks(6), 0.5, 0.5, 0.004, 0.003),
            loop(today.minusWeeks(5), 0.495, 0.498, 0.005, 0.003),
            loop(today.minusWeeks(4), 0.504, 0.503, 0.003, 0.003),
            loop(today.minusWeeks(3), 0.497, 0.493, 0.004, 0.004),
            loop(today.minusWeeks(2), 0.506, 0.495, 0.0035, 0.0025),
            loop(today.minusWeeks(1), 0.493, 0.506, 0.004, 0.003),
            loop(today.minusDays(4), 0.508, 0.502, 0.004, 0.0025),
            loop(today.minusDays(1), 0.49, 0.5, 0.0045, 0.003),
        )
    }

    val claims: Map<String, Claim> by lazy { routes.fold(emptyMap()) { acc, r -> Capture.merge(acc, Capture.claims(r, band.first, band.second)) } }

    /** Today's route, still recording: the hexes it has claimed that were not yours yet. */
    private val live: Set<String> by lazy { Capture.claims(loop(today, 0.512, 0.497, 0.003, 0.002, 90), band.first, band.second).keys - claims.keys }

    private fun state(c: CaptureUi, recording: Boolean = false): UiState = CS.ui.copy(out = CS.ui.out.copy(capture = c), recording = recording)

    val ui: UiState by lazy { state(CaptureUi(ready = true, claims = claims, read = routes.size, band = band)) }
    val recording: UiState by lazy { state(CaptureUi(ready = true, claims = claims, read = routes.size, waiting = 0, live = live, band = band), recording = true) }
    val none: UiState by lazy { state(CaptureUi(ready = true, band = band)) }
    val noAge: UiState by lazy { state(CaptureUi(ready = true, read = 2, waiting = 1, needAge = true)) }

    val screen = listOf(X414b.ROUTE + "capture")
}

class ClearCaptureShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun online() { NetGate.testOn = null }

    @Test fun zoneCaptureMap() = paparazzi.both(CapShots.ui, tab = 2, stack = CapShots.screen)
    @Test fun zoneCaptureMapRecording() = paparazzi.both(CapShots.recording, tab = 2, stack = CapShots.screen)
    @Test fun zoneCaptureMapNothingYet() = paparazzi.both(CapShots.none, tab = 2, stack = CapShots.screen)
    @Test fun zoneCaptureMapNoAge() = paparazzi.both(CapShots.noAge, tab = 2, stack = CapShots.screen)

    @Test fun zoneCaptureMapOffline() {
        NetGate.testOn = false
        paparazzi.both(CapShots.ui, tab = 2, stack = CapShots.screen)
    }
}

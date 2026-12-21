package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId

/*
 * 5.2 B1 renders: REDLINE Today at its moments (the moment slot, U13) and the guess before readiness (U2), and the two new
 * Today cards (T13 last time you looked like this, N8 after yesterday) on CLEAR's Today. Made-up data only: the sample's
 * invented history, AfterSamples' invented after-effect lines (the hard workout day moved to yesterday), invented alarm,
 * spikes and calorie gap; clocks set to each moment.
 */

internal object RedMoments {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = BS.today

    fun at(h: Int, m: Int = 0): Clock = BS.at(h, m)

    /** The sample's band day as it stood [min] minutes after midnight: steps, heart minutes, distance and calories so far. */
    fun dayAt(h: BandDay, min: Int): BandDay {
        val bins = h.stepBins.mapIndexed { i, v -> if ((i + 1) * BandHistory.BIN_MIN <= min) v else 0 }
        val f = bins.sum().toDouble() / h.stepBins.sum().coerceAtLeast(1)
        val cut = today.atStartOfDay(zone).plusMinutes(min.toLong()).toInstant()
        return h.copy(
            steps = h.steps?.let { bins.sum().toLong() },
            stepBins = bins,
            hrMin = h.hrMin.mapIndexed { i, v -> if (i < min) v else null },
            hrBins = h.hrBins.mapIndexed { i, v -> if ((i + 1) * BandHistory.BIN_MIN <= min) v else null },
            distanceM = h.distanceM?.times(f),
            activeKcal = h.activeKcal?.times(f),
            totalKcal = h.totalKcal?.let { it * min / 1440.0 },
            workouts = h.workouts.filter { !it.end.isAfter(cut) },
            // round 4 P-73: built from its own clock: the band never synced after the moment shown
            newest = h.newest?.let { minOf(it, cut) }, stepsNewest = h.stepsNewest?.let { minOf(it, cut) },
            hrNewest = h.hrNewest?.let { minOf(it, cut) }, readAt = minOf(h.readAt, cut),
        )
    }

    /** The hours-moved tiles up to [hour], each hour's steps from the band day's 10-minute bins. */
    private fun tilesAt(b: BurnUi, day: BandDay?, hour: Int): BurnUi {
        val ins = b.ins ?: return b
        val t = ins.tiles ?: return b
        val bins = day?.stepBins.orEmpty()
        val ts = t.tiles.filter { it.hour < hour }.map { x -> x.copy(steps = (0 until 6).sumOf { bins.getOrElse(x.hour * 6 + it) { 0 } }) }
        return b.copy(ins = ins.copy(tiles = t.copy(tiles = ts, lit = ts.count { it.lit })))
    }

    /** N8: AfterSamples' sets with the hard workout day's newest event moved to yesterday (7 events, so it shows). */
    val after: AfterUi = AfterUi(
        ready = true,
        sets = AfterSamples.sets.map { if (it.kind == AfterEvent.HARD) it.copy(events = (it.events.dropLast(1) + today.minusDays(1)).sorted()) else it },
    )

    /** 08:10: readiness is in and waits for the five ratings; yesterday was a hard workout day; the first hour and the fact. */
    val morning: UiState by lazy { morningOf(BS.morning) }

    /** 08:10, rated: readiness shows with the line under it. */
    val rated: UiState by lazy { morningOf(BS.rated) }

    private fun morningOf(b: UiState): UiState {
        val st = HabitsSamples.habits(b)
        val day = st.history?.let { dayAt(it, 8 * 60 + 10) }
        // round 4 P-73: the streak as it stands at 08:10: today counts only once its goal is reached (Insights.records)
        val ins = st.ins?.let { i ->
            val year = i.year.map { r -> if (r.date == today) r.copy(steps = day?.steps?.toInt()) else r }
            i.copy(forecast = null, year = year, records = i.records?.let { Insights.records(year, today, goal = it.goal) })
        }
        return st.copy(
            history = day,
            burn = tilesAt(st.burn, day, 8),
            ins = ins,
            out = st.out.copy(after = after),
        )
    }

    /**
     * The evening sample (the board's own 19:30 day): lights out just after midnight (an alarm at 08:30 tomorrow), so at
     * 21:30 (2 h after the evening run) lights out shows and the data check not yet, at 23:00 both; a calorie gap to close
     * and three spikes still to label; no promise and no floor miss, so the evening's own cards lead.
     */
    val evening: UiState by lazy {
        val base = RedSample.full
        val plans = PlanSamples.plans().copy(promises = emptyList(), floor = emptyList())
        val p = PriceSamples.price(base.copy(out = base.out.copy(plans = plans)), rain = false)
        val alarm = today.plusDays(1).atTime(8, 30).atZone(zone).toInstant().toEpochMilli()
        EveSamples.ui(EveSamples.eve(next = alarm), p)
    }

    /** U13 off: the same evening, the slot in the fixed order under "Now". */
    val eveningFixed: UiState by lazy { evening.copy(out = evening.out.copy(prefs = evening.out.prefs + (BoardKeys.U13_OFF to "1"))) }
}

/** CLEAR's Today at [clock], light then dark. */
private fun Paparazzi.clearAt(clock: Clock, st: UiState, stack: List<String> = emptyList()) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
                ClearApp(st, noop40, 0, stack, null, null)
            }
        }
    }
}

/*
 * Round 4 P-73 (4): the moment slot ("Now") left MOVE in 6.0 for Tools, so the moments are shot on Tools at phone height;
 * the whole-MOVE moment shots (7,300 to 9,400 px of a board with no slot on it) are gone.
 */

/** REDLINE Tools at each moment, phone height (the moment slot at the top). */
class RedlineMomentShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun morning() = paparazzi.redShot("redline", RedMoments.morning, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(8, 10))
    @Test fun morningRated() = paparazzi.redShot("redline", RedMoments.rated, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(8, 10))
    @Test fun evening() = paparazzi.redShot("redline", RedMoments.evening, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(21, 30))
    @Test fun beforeBed() = paparazzi.redShot("redline", RedMoments.evening, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(23, 0))
    @Test fun eveningMomentsOff() = paparazzi.redShot("redline", RedMoments.eveningFixed, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(21, 30))
}

/** Large text 2x: the morning's moment cards on Tools. */
class RedlineMomentHugeShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(fontScale = 2f)

    @Test fun morningGuess() = paparazzi.redShot("redline", RedMoments.morning, stack = listOf(RL_TOOLS_ROUTE), clock = RedMoments.at(8, 10))
}

/** CLEAR's Today with the new morning cards (after yesterday, the look-alike morning) and before bed (the data check first). */
class ClearMomentShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun todayMorning() = paparazzi.clearAt(RedMoments.at(8, 10), RedMoments.rated)
    @Test fun todayBeforeBed() = paparazzi.clearAt(RedMoments.at(23, 0), RedMoments.evening)
    // the cards' own screens: the side-by-side mornings, After effects
    @Test fun lookAlikeScreen() = paparazzi.clearAt(RedMoments.at(8, 10), RedMoments.rated, listOf(X410.ROUTE + "pulse/lookalike"))
}

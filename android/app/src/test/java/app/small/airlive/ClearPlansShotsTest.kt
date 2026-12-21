package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.5 fork P renders: the day's plans cards on Today (evening and morning, and their other states), each section on its
 * own frame where IA.md puts it (Workouts, Record a route, Stress, Records and streaks, Alerts and reminders), the
 * "outdoors" and "promises" screens, and 200 % text. Made-up spikes, days, forecast, calendar and promises only.
 */
private val zone: ZoneId = ZoneId.systemDefault()
private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
private fun at(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
private fun clockAt(h: Int, m: Int): Clock = Clock.fixed(Instant.ofEpochMilli(at(today, h, m)), zone)

internal object PlanSamples {
    val morning: Clock = clockAt(10, 30)

    /** 13 made-up earlier days and today's five spikes (three still open). */
    val spikes: List<Spike> = buildList {
        val phones = listOf(null, "Walking · band steps", "Call", null, "Calendar event")
        val mine = listOf("Stress", "Caffeine", null, "Talk or argument", "Don't know", null, "Startle")
        for (b in 13 downTo 1) {
            val d = today.minusDays(b.toLong())
            repeat((b * 7) % 4) { i -> add(Spike(at(d, 9 + i * 3, 10 + b), 68 + i, 96 + b % 9, if (i % 2 == 0) 'L' else 'M', phones[(b + i) % 5], mine[(b + i) % 7])) }
        }
        add(Spike(at(today, 9, 12), 71, 103, 'L', phone = "Walking · band steps"))
        add(Spike(at(today, 11, 40), 66, 97, 'L'))
        add(Spike(at(today, 14, 5), 68, 101, 'M'))
        add(Spike(at(today, 16, 20), 72, 99, 'L', mine = "Caffeine"))
        add(Spike(at(today, 17, 55), 70, 98, 'L'))
    }

    /** 45 made-up days: a hard effort 12 days ago, a long walk 3, a rest day 2, a long night 4, no strength day. */
    val since: List<SinceItem> = DaysSince.compute((0..44).map { b ->
        val d = today.minusDays(b.toLong())
        SinceDay(
            d, hardMin = if (b == 12) 14 else 2, z2Min = if (b == 2) 4 else 35, worn = 900,
            workouts = if (b == 3) listOf(SinceWork("Walk", 72, 2)) else emptyList(), asleep = if (b == 4 || b == 20) 470 else 405,
        )
    }, today, emptyMap())

    private val feels = listOf(15, 14, 14, 13, 13, 14, 15, 17, 20, 23, 26, 29, 31, 33, 34, 33, 31, 28, 25, 23, 21, 20, 19, 18)
    private val uv = listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.3, 1.0, 2.0, 4.0, 6.0, 7.0, 8.0, 7.0, 6.0, 4.0, 2.0, 0.8, 0.0, 0.0, 0.0, 0.0, 0.0)
    private val aqi = listOf(62, 60, 58, 55, 52, 48, 45, 47, 52, 58, 64, 70, 74, 78, 80, 82, 85, 95, 110, 120, 115, 100, 90, 80)
    private val rain = listOf(5, 5, 5, 5, 5, 5, 5, 5, 10, 10, 10, 15, 20, 25, 35, 40, 30, 20, 10, 5, 5, 5, 5, 5)
    private val rise = at(today, 6, 40)
    private val set = at(today, 17, 50)

    /** Today's made-up forecast: hot from noon to 16:00, poor air from 18:00. */
    val wx = WxDay(at(today, 9, 50), 12.25, 56.75, (0..23).map { h ->
        val t = at(today, h)
        WxHour(t, h, feels[h] - 1.0, feels[h].toDouble(), 60.0, uv[h], rain[h].toDouble(), aqi[h].toDouble(), t + 3_600_000L <= rise || t >= set)
    }, rise, set)

    /** The calendar's made-up events: 11:00 to 12:30 and 13:00 to 16:45. */
    val slot: Slot? = BestSlot.pick(
        BestSlot.gaps(listOf(at(today, 11) to at(today, 12, 30), at(today, 13) to at(today, 16, 45)), at(today, 10, 45), at(today, 21)),
        wx, OutLimits(), rise, set,
    )

    /** The same calendar with Best hour off: no forecast, so the longest gap's first quarter. */
    val slotNoForecast: Slot? = BestSlot.pick(
        BestSlot.gaps(listOf(at(today, 11) to at(today, 12, 30), at(today, 13) to at(today, 16, 45)), at(today, 10, 45), at(today, 21)),
        null, OutLimits(), null, null,
    )

    /** Two made-up weeks of promises and today's walk, kept. */
    val promises: List<Promise> = (14 downTo 1).map { b ->
        val d = today.minusDays(b.toLong())
        val kept = b % 4 != 0
        when (b % 3) {
            0 -> Promise(d, PromiseKind.WALK, 7 * 60 + 30, 0L, kept, if (kept) "1,180 band steps from 07:15 to 08:15" else "420 band steps from 07:15 to 08:15")
            1 -> Promise(d, PromiseKind.CIRCUIT, 18 * 60, 0L, kept, if (kept) "circuit started 18:10" else "no circuit within an hour of 18:00")
            else -> Promise(d, PromiseKind.BED, 23 * 60, 0L, kept, if (kept) "in bed 22:55 by your band" else "in bed 23:40 by your band")
        }
    } + Promise(today, PromiseKind.WALK, 7 * 60 + 30, 0L, true, "1,240 band steps from 07:15 to 08:15")

    /** 62 made-up days against the default floor: misses 16 and 9 days ago and yesterday, one day not synced, today under way. */
    val floor: List<FloorDay> = (61 downTo 0).map { b ->
        val d = today.minusDays(b.toLong())
        val steps = when (b) { 0 -> 2450; 1 -> 3120; 9 -> 2800; 23 -> null; else -> 4200 + (b * 389) % 5000 }
        val bed = when (b) { 16 -> 300; else -> 380 + (b * 17) % 90 }
        Floor.day(d, today, steps, 0, bed, FloorCfg())
    }

    val on = mapOf(PlanKeys.S6_ON to "1", PlanKeys.T3_ON to "1", PlanKeys.U10_ON to "1")

    fun plans(): PlansUi = PlansUi(
        ready = true, spikes = spikes, since = since, sinceLooked = 45, wx = wx, place = true, calendar = true, slot = slot,
        promises = promises, floor = floor, sent = "08:00 · Today's promise: walk at 07:30",
    )

    fun ui(p: PlansUi = plans(), prefs: Map<String, String> = on): UiState = CS.ui.copy(out = CS.ui.out.copy(prefs = CS.ui.out.prefs + prefs, plans = p))
}

@Composable
private fun PlanCards(content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(Space.cardGap)) { content() }

/** A piece alone on a detail frame at [clock] (light then dark, or one when [only] is set). */
private fun Paparazzi.planAlone(st: UiState, title: String, clock: Clock = sampleClock, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides clock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

/** The whole app at [clock] on [stack]. */
private fun Paparazzi.planApp(st: UiState, stack: List<String>, clock: Clock, only: Boolean? = null) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
                ClearApp(st, noop40, 0, stack, null, null)
            }
        }
    }
}

private val outdoors = listOf(Daily.ROUTE + "outdoors")

class ClearPlansShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // Today
    @Test fun todayEvening() = paparazzi.planAlone(PlanSamples.ui(), "Today") { st ->
        PlanCards { SpikesCard(st); PromiseCard(st); FloorCard(st); DaysSinceCard(st); BestHourCard(st); BestSlotCard(st) }
    }

    @Test fun todayMorning() = paparazzi.planAlone(PlanSamples.ui(), "Today", PlanSamples.morning) { st ->
        PlanCards { SpikesCard(st); PromiseCard(st); FloorCard(st); DaysSinceCard(st); BestHourCard(st); BestSlotCard(st) }
    }

    @Test fun todayOtherStates() {
        val p = PlanSamples.plans()
        paparazzi.planAlone(PlanSamples.ui(), "Today", PlanSamples.morning) {
            PlanCards {
                BestHourCard(PlanSamples.ui(p.copy(wx = null, place = false)))
                BestHourCard(PlanSamples.ui(p.copy(wx = null, wxBusy = true)))
                BestHourCard(PlanSamples.ui(p.copy(wx = null, wxError = PlansText.WX_ERROR)))
                BestSlotCard(PlanSamples.ui(p.copy(calendar = false)))
                BestSlotCard(PlanSamples.ui(p.copy(slot = null, slotNone = "No free half hour in good weather and daylight left today.")))
                BestSlotCard(PlanSamples.ui(p.copy(remindAt = at(today, 16, 50))))
                BestSlotCard(PlanSamples.ui(p.copy(slot = PlanSamples.slotNoForecast), prefs = mapOf(PlanKeys.T3_ON to "1")))
            }
        }
    }

    @Test fun promiseSetForTomorrow() {
        val p = PlanSamples.plans()
        val st = PlanSamples.ui(p.copy(promises = p.promises.dropLast(1) + Promise(today, PromiseKind.CIRCUIT, 18 * 60, 0L) + Promise(today.plusDays(1), PromiseKind.BED, 23 * 60, 0L),
            promiseWhy = "Checked after 19:00"))
        paparazzi.planAlone(st, "Today") { PromiseCard(it) }
    }

    @Test fun notReadyDrawsNothing() = paparazzi.planAlone(CS.ui, "Today", only = false) { st ->
        PlanCards {
            SpikesCard(st); PromiseCard(st); FloorCard(st); DaysSinceCard(st); BestHourCard(st); BestSlotCard(st)
            DaysSinceSection(st); BestHourSection(st); SpikesSection(st); FloorSection(st); OneADaySection(st)
        }
    }

    // Sections where IA.md puts them
    @Test fun daysSince() = paparazzi.planAlone(PlanSamples.ui(), "Workouts") { DaysSinceSection(it) }

    @Test fun bestHourSection() = paparazzi.planAlone(PlanSamples.ui(), "Record a route", PlanSamples.morning) { BestHourSection(it) }

    @Test fun bestHourSectionOff() = paparazzi.planAlone(PlanSamples.ui(prefs = emptyMap()), "Record a route", only = false) { BestHourSection(it) }

    @Test fun spikes() = paparazzi.planAlone(PlanSamples.ui(), "Stress") { SpikesSection(it) }

    @Test fun spikesNone() = paparazzi.planAlone(PlanSamples.ui(PlanSamples.plans().copy(spikes = emptyList())), "Stress", only = true) { SpikesSection(it) }

    @Test fun floor() = paparazzi.planAlone(PlanSamples.ui(), "Records and streaks") { FloorSection(it) }

    @Test fun oneADay() = paparazzi.planAlone(PlanSamples.ui(), "Alerts and reminders") { OneADaySection(it) }

    @Test fun oneADayOff() = paparazzi.planAlone(PlanSamples.ui(prefs = emptyMap()), "Alerts and reminders", only = false) { OneADaySection(it) }

    // Screens
    @Test fun outdoorsMorning() = paparazzi.planApp(PlanSamples.ui(PlanSamples.plans().copy(remindAt = at(today, 16, 50))), outdoors, PlanSamples.morning)

    @Test fun outdoorsEvening() = paparazzi.both(PlanSamples.ui(), stack = outdoors)

    @Test fun outdoorsNoPlace() = paparazzi.planApp(PlanSamples.ui(PlanSamples.plans().copy(wx = null, place = false, calendar = false)), outdoors, PlanSamples.morning, only = true)

    @Test fun promisesScreen() = paparazzi.both(PlanSamples.ui(), stack = listOf(Daily.ROUTE + "promises"))
}

/** 200 % text: the evening cards and the outdoors screen. */
class ClearPlansBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun todayEveningBigText() = paparazzi.planAlone(PlanSamples.ui(), "Today", only = false) { st ->
        PlanCards { SpikesCard(st); PromiseCard(st); FloorCard(st); DaysSinceCard(st) }
    }

    @Test fun outdoorsBigText() = paparazzi.planApp(PlanSamples.ui(), outdoors, PlanSamples.morning, only = false)
}

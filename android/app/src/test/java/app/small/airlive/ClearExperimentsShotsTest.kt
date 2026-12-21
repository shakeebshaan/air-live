package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.7 fork X renders: the Today card (test day, normal day, your own habit asking and tapped, all days done, Sunday's
 * offers), the Trends card (running, finished, intro), Sleep rhythm's worst night of the week (stands out, none stands
 * out, too few nights), and the screens: Experiments (running with offers and the playbook; none running with Test again),
 * the builder, and one experiment (running, finished, your own habit, stopped). Made-up values only.
 */
internal object ExpSamples {
    val zone: ZoneId = ZoneId.systemDefault()
    /** Sunday 6 Dec 2026 (the render clock). */
    val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

    private fun h(d: LocalDate, k: Int, m: Int): Int = Math.floorMod(d.toEpochDay() * k, m.toLong()).toInt()
    private fun ms(d: LocalDate, hr: Int, m: Int): Long = d.atTime(hr, m).atZone(zone).toInstant().toEpochMilli()

    private val bedStart = LocalDate.of(2026, 9, 21)
    private val lateEve = LocalDate.of(2026, 10, 4)
    /** The bed experiment's test evenings kept (in bed before 22:45), but one. */
    private val bedTest = (7L..20L).map { bedStart.plusDays(it) }.filter { it != lateEve }.toSet()
    private val coffeeStart: LocalDate = today.minusDays(12)
    private val coffeeDay: LocalDate = today.minusDays(3)
    private val coffeeTest = (7L..20L).map { coffeeStart.plusDays(it) }.filter { it != coffeeDay }.toSet()

    /** A made-up lift of deep sleep on the nights after kept test days. */
    private fun lift(eve: LocalDate): Int = when (eve) {
        in bedTest -> 11
        in coffeeTest -> 8
        else -> 0
    }

    /** [days] made-up days up to today; Sunday evenings start after midnight and run short when [sundayShort]. */
    fun makeYear(days: Int = 170, sundayShort: Boolean = true): List<DayRec> = (days - 1 downTo 0).map { b ->
        val d = today.minusDays(b.toLong())
        val eve = d.minusDays(1)
        val sun = sundayShort && eve.dayOfWeek == DayOfWeek.SUNDAY
        val start = when {
            eve in bedTest -> eve.atStartOfDay(zone).plusMinutes(22 * 60L + 25 + h(d, 7, 18))
            sun -> d.atStartOfDay(zone).plusMinutes(25L + h(d, 7, 21))
            else -> eve.atStartOfDay(zone).plusMinutes(22 * 60L + 50 + h(d, 7, 31))
        }.toInstant()
        val asleep = 405 + h(d, 13, 41) - (if (sun) 55 else 0)
        val deep = 58 + h(d, 5, 13) + lift(eve)
        DayRec(
            d, steps = 7400 + h(d, 19, 2600), rest = 54.0 + h(d, 11, 5), hrv = 42.0 + h(d, 3, 9), stress = 20 + h(d, 17, 21),
            night = Sleep(start, start.plusSeconds((asleep + 24) * 60L), asleep, deep, asleep - deep - 95, 95, 24),
        )
    }

    val year: List<DayRec> = makeYear()
    val by: Map<LocalDate, DayRec> = year.associateBy { it.date }
    val scores: Map<LocalDate, Double> = year.filter { !it.date.isBefore(today.minusDays(55)) }.associate { r ->
        r.date to 74.0 + h(r.date, 7, 15) - (if (r.date.minusDays(1).dayOfWeek == DayOfWeek.SUNDAY) 9 else 0)
    }

    val helps = Helps(listOf(
        Link("coffee after 3 pm", "deep sleep", 56.0, 70.0, 9, 41, "min", 0.004),
        Link("a late meal", "deep sleep", 58.0, 68.0, 7, 43, "min", 0.02),
        Link("a workout day", "HRV next morning", 47.0, 45.0, 14, 36, "ms", 0.03),
    ), 50, 14)

    val week = WeekGrid(
        List(7) { w -> List(24) { hr -> when { hr < 7 -> 20.0; hr < 9 -> 420.0; hr == 15 -> 180.0 + w * 6; hr <= 20 -> 640.0 + ((w * 7 + hr * 13) % 9) * 30; else -> 140.0 } } },
        List(7) { List(24) { null } }, 2, 18, emptyList(), 56,
    )

    private fun ticked(e: Experiment, at: LocalDate, habits: List<Pair<Long, String>> = emptyList(), taps: Map<LocalDate, Boolean> = emptyMap()) =
        ExpMath.tick(e, ExpCheckIn(zone, at, by, habits, taps = taps))

    val walk = Experiment(
        101, ExpHabit(HabitKind.WALK), ExpOutcome.HRV, ExpPlan(PlanKind.BLOCK, 14), LocalDate.of(2026, 3, 29),
        result = ExpResult(ExpVerdict.HELPS, 13, 7, 49.2, 45.1, 4.1, 1.6, 6.5, 9, 0.005, 5.2, notKept = 1), done = LocalDate.of(2026, 4, 20),
    )
    val alcohol = Experiment(
        102, ExpHabit(HabitKind.NO_ALCOHOL), ExpOutcome.HRV, ExpPlan(PlanKind.COIN, 21), LocalDate.of(2026, 8, 22),
        result = ExpResult(ExpVerdict.NONE, 11, 10, 46.3, 46.0, 0.3, -1.2, 1.7, 1490, 0.745, 4.1), done = LocalDate.of(2026, 9, 13),
    )
    val bed: Experiment = ExpMath.finishIfDue(
        ticked(Experiment(103, ExpHabit(HabitKind.BED, 645), ExpOutcome.DEEP, ExpPlan(PlanKind.BLOCK, 14), bedStart), bedStart.plusDays(22)),
        by, emptySet(), bedStart.plusDays(22),
    )
    private val phoneStart = LocalDate.of(2026, 10, 26)
    val phone: Experiment = ExpMath.stop(
        ticked(Experiment(104, ExpHabit(HabitKind.PHONE), ExpOutcome.SLEEP, ExpPlan(PlanKind.BLOCK, 14), phoneStart), phoneStart.plusDays(6)),
        by, emptySet(), phoneStart.plusDays(6),
    )
    val coffee: Experiment = ticked(
        Experiment(105, ExpHabit(HabitKind.NO_COFFEE), ExpOutcome.DEEP, ExpPlan(PlanKind.BLOCK, 14), coffeeStart), today,
        habits = listOf(ms(coffeeDay, 15, 20) to "coffee", ms(today.minusDays(5), 9, 10) to "coffee"),
    )
    private val own0 = Experiment(106, ExpHabit(HabitKind.OWN, own = "No screens after 22:00"), ExpOutcome.SLEEP, ExpPlan(PlanKind.BLOCK, 14), today.minusDays(9))
    val ownAsk: Experiment = ticked(own0, today, taps = mapOf(today.minusDays(2) to true, today.minusDays(1) to false))
    val ownTapped: Experiment = ownAsk.copy(ticks = ownAsk.ticks + (today to Tick(Kept.KEPT, "your tap")))
    val coffeeNormal: Experiment = ticked(Experiment(107, ExpHabit(HabitKind.NO_COFFEE), ExpOutcome.DEEP, ExpPlan(PlanKind.BLOCK, 14), today.minusDays(3)), today)
    val coffeeDone: Experiment = ticked(Experiment(108, ExpHabit(HabitKind.NO_COFFEE), ExpOutcome.HRV, ExpPlan(PlanKind.BLOCK, 14), today.minusDays(21)), today)

    val history: List<Experiment> = listOf(walk, alcohol, bed, phone)

    fun ui(list: List<Experiment>): ExpUi = ExpUi(true, list, list.associate { it.id to ExpMath.view(it, by, emptySet(), today) }, scores, today)

    val full: ExpUi by lazy { ui(history + coffee) }
    val noRun: ExpUi by lazy { ui(history) }

    fun st(u: ExpUi, yr: List<DayRec> = year): UiState = CS.ui.copy(
        out = CS.ui.out.copy(exp = u),
        ins = CS.ui.ins!!.copy(year = yr, helps = helps, week = week),
    )
}

/** Cards or sections alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.expAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable () -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body() } }
            }
        }
    }
}

class ClearExperimentsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)
    private val x = ExpSamples
    private val running by lazy { x.st(x.full) }

    // N1, N2, N3 on Today; N4 on Sundays
    @Test fun todayCards() = paparazzi.expAlone(running, "Today") {
        ExperimentTodayCard(running)
        ExperimentTodayCard(x.st(x.ui(x.history + x.coffeeNormal)))
        ExperimentTodayCard(x.st(x.ui(x.history + x.ownAsk)))
        ExperimentTodayCard(x.st(x.ui(x.history + x.ownTapped)))
        ExperimentTodayCard(x.st(x.ui(x.history + x.coffeeDone)))
        ExperimentTodayCard(x.st(x.noRun))
    }

    @Test fun trendsCards() = paparazzi.expAlone(running, "Trends") {
        ExperimentsTrendsCard(running)
        ExperimentsTrendsCard(x.st(x.noRun))
        ExperimentsTrendsCard(x.st(ExpUi(true)))
    }

    // P8
    @Test fun worstNight() = paparazzi.expAlone(running, "Sleep rhythm") {
        WorstNightSection(running)
        WorstNightSection(x.st(x.full, x.makeYear(sundayShort = false)))
        WorstNightSection(x.st(x.full, x.makeYear(days = 12)))
    }

    // the screens
    @Test fun listRunning() = paparazzi.both(running, stack = listOf(X47.ROUTE + "exp"))
    @Test fun listNoneRunning() = paparazzi.both(x.st(x.noRun), stack = listOf(X47.ROUTE + "exp"))
    @Test fun builder() = paparazzi.both(x.st(x.noRun), stack = listOf(X47.ROUTE + "exp", X47.ROUTE + "exp-new"))
    @Test fun oneRunning() = paparazzi.both(running, stack = listOf(X47.ROUTE + "exp", X47.ROUTE + "exp/${x.coffee.id}"))
    @Test fun oneFinished() = paparazzi.both(running, stack = listOf(X47.ROUTE + "exp", X47.ROUTE + "exp/${x.bed.id}"))
    @Test fun oneOwnHabit() = paparazzi.both(x.st(x.ui(x.history + x.ownAsk)), stack = listOf(X47.ROUTE + "exp/${x.ownAsk.id}"))
    @Test fun oneStopped() = paparazzi.both(running, stack = listOf(X47.ROUTE + "exp", X47.ROUTE + "exp/${x.phone.id}"))
}

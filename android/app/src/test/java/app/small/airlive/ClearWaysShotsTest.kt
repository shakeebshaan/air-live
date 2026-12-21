package app.small.airlive

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test

/*
 * 4.10 fork B renders (places and moving): T1 the Trends card (shown, too few days, no Work) and its screen, T4 when to leave
 * (with a tip, too few trips), T5 usual walking speed (Fitness in full, the Steps line, too few stretches), S5 what heat costs
 * you (shown with its trend, too few sessions) and its screen. Every day, trip, walk and session is made up here.
 */
internal object WaySamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
    private fun noise(i: Int): Double = (sin(i * 12.9898) * 43758.5453).let { it - kotlin.math.floor(it) }
    private fun at(d: LocalDate, h: Int, m: Int): Long = d.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 60L + m) * 60_000L

    /** 60 made-up finished days: weekdays mostly at the office, weekends at home, a few elsewhere, a few without a trail. */
    private fun kindDays(n: Int, officeShare: Int = 5): Pair<List<KindDay>, Map<LocalDate, DayRec>> {
        val days = ArrayList<KindDay>()
        val recs = HashMap<LocalDate, DayRec>()
        for (k in 1..n) {
            val d = today.minusDays(k.toLong())
            val j = noise(k)
            val weekend = d.dayOfWeek.value >= 6
            val kind = when {
                k % 11 == 0 -> null
                weekend -> if (j < 0.8) DayKind.HOME else DayKind.OTHER
                j < officeShare / 7.0 -> DayKind.OFFICE
                j < 0.9 -> DayKind.HOME
                else -> DayKind.OTHER
            }
            days += when (kind) {
                DayKind.OFFICE -> KindDay(d, kind, 480 + (j * 90).toInt(), 60, 720, sitBlocks = 6 + (j * 3).toInt())
                DayKind.HOME -> KindDay(d, kind, 0, 560 + (j * 100).toInt(), 700, sitBlocks = 4 + (j * 3).toInt())
                DayKind.OTHER -> KindDay(d, kind, 0, 120, 640, sitBlocks = 3)
                null -> KindDay(d, null, trail = false)
            }
            val office = kind == DayKind.OFFICE
            // the night that ends on this day (a day's "night after" is the next day's line)
            val asleep = 400 + (noise(k + 300) * 70).toInt()
            val wake = java.time.Instant.ofEpochMilli(at(d, 6, 40))
            recs[d] = DayRec(
                d, steps = (if (office) 6_200 else 9_300) + (j * 1_800).toInt(), stress = (if (office) 64 else 41) + (j * 14).toInt(),
                hrAvg = (if (office) 79 else 74) + (j * 4).toInt(), night = Sleep(wake.minusSeconds((asleep + 25) * 60L), wake, asleep),
            )
        }
        return days to recs
    }

    private fun kinds(n: Int, workKnown: Boolean = true): DayKinds {
        val (d, r) = kindDays(n)
        return DayKindMath.compare(d, r, emptySet(), workKnown, true)
    }

    private val trips: List<Commute> = buildList {
        for (k in 1..8) add(Commute(today.minusDays(k * 2L), at(today.minusDays(k * 2L), 8, 46 + k % 3), at(today.minusDays(k * 2L), 9, 30 + k % 3), true, 104 + k % 4))
        for (k in 1..5) add(Commute(today.minusDays(k * 2L + 1), at(today.minusDays(k * 2L + 1), 8, 17 + k % 3), at(today.minusDays(k * 2L + 1), 8, 47 + k % 3), true, 98 + k % 3))
        for (k in 1..2) add(Commute(today.minusDays(k * 3L), at(today.minusDays(k * 3L), 9, 5), at(today.minusDays(k * 3L), 9, 41), true, null))
        for (k in 1..7) add(Commute(today.minusDays(k * 2L), at(today.minusDays(k * 2L), 18, 2 + k % 5), at(today.minusDays(k * 2L), 18, 40 + k % 5), false, 92 + k % 3))
        for (k in 1..4) add(Commute(today.minusDays(k * 2L + 1), at(today.minusDays(k * 2L + 1), 18, 33), at(today.minusDays(k * 2L + 1), 19, 6), false, 90))
    }

    private val fewTrips: List<Commute> = trips.filter { it.toWork }.take(3)

    /** 12 made-up months; [rest] set = every earlier month has that few stretches too. */
    private fun walk(thisMonth: Int = 18, rest: Int? = null): WalkSpeed {
        val months = (11 downTo 0).map { k ->
            val m = YearMonth.from(today).minusMonths(k.toLong())
            val n = when { k == 0 -> thisMonth; rest != null -> rest; k == 9 -> 6; else -> 14 + (noise(k) * 20).toInt() }
            WalkMonth(m, if (n >= WalkMath.MIN_N) 4.55 + k * -0.02 + noise(k + 40) * 0.25 else null, n, n * 6)
        }
        return WalkSpeed(months, months.sumOf { it.n })
    }

    private fun sessions(n: Int): List<HeatSession> = (0 until n).map { i ->
        val t = 12.0 + (noise(i + 7) * 24)
        val run = i % 7 == 6
        val kmh = if (run) 9.6 + noise(i) * 0.3 else 5.1 + noise(i + 3) * 0.35
        val slope = if (i < n / 2) 1.5 else 1.0
        val bpm = (if (run) 140.0 else 96.0) + slope * t + (noise(i + 99) - 0.5) * 3
        HeatSession(at(today.minusDays((n - i).toLong()), 7, 0), if (run) GaitKind.RUN else GaitKind.WALK, 22 + (noise(i) * 20).toInt(), kmh, bpm, at(today.minusDays((n - i).toLong()), 7, 20), 0.0, -30.0, t)
    }

    val full = WaysUi(true, Sample.now.toEpochMilli(), kinds(60), walk(), HeatMath.cost(sessions(46) + sessions(2).map { it.copy(start = it.start + 1, tempC = null) }))
    val few = WaysUi(true, Sample.now.toEpochMilli(), kinds(9), walk(thisMonth = 4, rest = 3), HeatMath.cost(sessions(4)))
    val noWork = WaysUi(true, Sample.now.toEpochMilli(), kinds(30, workKnown = false), walk(), null)

    fun st(u: WaysUi, commutes: List<Commute> = trips): UiState =
        CS.ui.copy(out = CS.ui.out.copy(ways = u), trail = CS.ui.trail.copy(cfg = TrailCfg(on = true), commutes = commutes))

    val fewCommutes: List<Commute> get() = fewTrips
}

class ClearWaysShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // T1
    @Test fun officeHomeCard() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Trends") { DayKindTrendsCard(it) }
    @Test fun officeHomeCardTooFew() = paparazzi.afterAlone(WaySamples.st(WaySamples.few), "Trends") { DayKindTrendsCard(it) }
    @Test fun officeHomeCardNoWork() = paparazzi.afterAlone(WaySamples.st(WaySamples.noWork), "Trends") { DayKindTrendsCard(it) }
    @Test fun officeHomeScreen() = paparazzi.both(WaySamples.st(WaySamples.full), tab = 4, stack = listOf(X410.ROUTE + "ways/daykinds"))

    // T4
    @Test fun whenToLeave() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Today's trail and places") { LeaveTimeSection(it) }
    @Test fun whenToLeaveTooFew() = paparazzi.afterAlone(WaySamples.st(WaySamples.full, WaySamples.fewCommutes), "Today's trail and places") { LeaveTimeSection(it) }

    // T5
    @Test fun walkingSpeedOnFitness() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Fitness") { WalkSpeedSection(it, full = true) }
    @Test fun walkingSpeedOnSteps() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Steps") { WalkSpeedSection(it, full = false) }
    @Test fun walkingSpeedTooFew() = paparazzi.afterAlone(WaySamples.st(WaySamples.few), "Fitness") { WalkSpeedSection(it, full = true) }

    // S5
    @Test fun heatCost() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Workouts") { HeatCostSection(it) }
    @Test fun heatCostTooFew() = paparazzi.afterAlone(WaySamples.st(WaySamples.few), "Workouts") { HeatCostSection(it) }
    @Test fun heatScreen() = paparazzi.both(WaySamples.st(WaySamples.full), tab = 2, stack = listOf(X410.ROUTE + "ways/heat"))
}

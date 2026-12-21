package app.small.airlive

import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.11 fork E renders: the threshold test before, during and after (and a failed one), the hardest steady 20 minutes,
 * stand-ups through the day off and on, the best-effort curve (Fitness section, Workouts row, its screen), where the
 * zones come from, a session added afterwards and a night's times corrected; light and dark. Made-up data only.
 */
internal object ES {
    val now = Sample.now.toEpochMilli()
    val today: LocalDate = Sample31.today
    private val zone = Sample34.zone
    private const val DAY = 86_400_000L
    private const val MIN = 60_000L

    private fun at(d: LocalDate, h: Int, m: Int) = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** The test's 10-second slots: the climb while settling, then an even effort with a slow drift. */
    val line: List<Int?> = List(180) { i ->
        if (i in 131..133) null
        else if (i < 60) (118 + 40 * (1 - exp(-i / 18.0)) + 2 * sin(i / 3.0)).roundToInt()
        else (160 + 3 * sin(i / 7.0) + (i - 60) * 0.03).roundToInt()
    }

    val past = PastEffort(today.minusDays(9), 18 * 60 + 5, 156.4, 88)
    private val oldTest = LabResult(now - 35 * DAY, ThresholdTest.KEY, 158.0, "average of minutes 10 to 30; readings in 96 % of it")
    private val newTest = LabResult(now - 30 * MIN, ThresholdTest.KEY, 163.0, "average of minutes 10 to 30; readings in 97 % of it")
    private val pastKept = LabResult(now - 2 * DAY, EffortTests.PAST_KEY, 156.0, past.extra())
    private val realMax = LabResult(now - 20 * DAY, "lab.realMax", 186.0)

    private val effort = EffortUi(ready = true, at = now - 10 * MIN, past = past, pastDays = 88)

    fun lab(run: LabRun?, running: Boolean, results: List<LabResult> = emptyList(), kept: List<LabResult> = emptyList(), prefs: Map<String, String> = emptyMap(),
            e: EffortUi = effort, outPrefs: Map<String, String> = emptyMap()): UiState =
        CS.ui.copy(bpm = 163, connected = true, hrStaleS = 0, lab = LabUi(run = run, running = running, results = results, justKept = kept, prefs = prefs), out = OutUi(prefs = outPrefs, effort = e))

    val thIntro = lab(null, false, listOf(oldTest, pastKept))
    val thRunning = lab(ThresholdRun(elapsedS = 1140, bpm = 163, avgAll = 155, avgLast = 161, coverPct = 98, line = line.take(114)), true, listOf(oldTest))
    val thResult = lab(ThresholdRun(elapsedS = 1800, bpm = 165, avgAll = 157, avgLast = 163, coverPct = 97, line = line, result = 163, done = true), false, listOf(oldTest, newTest), listOf(newTest))
    val thFailed = lab(
        ThresholdRun(elapsedS = 1800, bpm = 160, avgAll = 154, avgLast = 161, coverPct = 72, line = line.mapIndexed { i, v -> if (i in 90..139) null else v }, done = true,
            problem = "The band sent readings in only 72 % of the last 20 minutes (90 % needed): nothing kept. Keep the band snug and try again."),
        false, listOf(oldTest),
    )
    val noPast = lab(null, false, emptyList(), e = EffortUi(ready = true, at = now - 10 * MIN, pastDays = 61))

    // O17
    private val jumps = listOf(21, 18, 26, 23, 19, 24)
    private val times = listOf(9 to 12, 10 to 47, 12 to 30, 14 to 5, 15 to 40, 17 to 22)
    val stands: List<StandUp> = (6 downTo 0).flatMap { b ->
        val d = today.minusDays(b.toLong())
        val n = if (b == 0) 6 else 3 + b % 3
        (0 until n).map { k -> val j = jumps[(k + b) % jumps.size] + b % 2; val before = 68 + (k + b) % 5; StandUp(at(d, times[k].first, times[k].second), j, before, before + j) }
    }
    val missed = listOf(
        StandMiss(at(today, 9, 40), StandWhy.TURN), StandMiss(at(today, 11, 3), StandWhy.TURN), StandMiss(at(today, 13, 15), StandWhy.TURN),
        StandMiss(at(today, 13, 58), StandWhy.STEPS), StandMiss(at(today, 16, 20), StandWhy.STEPS), StandMiss(at(today, 18, 2), StandWhy.BAND),
    )
    val battery = (0..24).map { k -> BatSample(now - (24 - k) * 10 * MIN, 82 - k / 2, false) }
    private val standResults = stands.map { LabResult(it.t, EffortTests.STAND_KEY, it.jump.toDouble(), "before ${it.before} bpm; highest ${it.peak} bpm") }
    val standOff = lab(null, false, standResults.dropLast(6), e = effort.copy(stands = stands.dropLast(6)))
    val standOn = lab(null, false, standResults, e = effort.copy(stands = stands, missed = missed, stillS = 420, battery = battery), outPrefs = mapOf(EffortPart.ON_KEY to "1"))
    val standNew = lab(null, false, emptyList(), e = effort, outPrefs = mapOf(EffortPart.ON_KEY to "1"))

    // S10
    private val m0 = today.withDayOfMonth(1)
    private fun inThis(k: Int) = at(maxOf(m0, today.minusDays(k.toLong())), 18, 10 + k)
    private fun inLast(k: Int) = at(m0.minusDays(4L + k), 7, 30 + k)
    val best = BestCurve(
        all = listOf(BestPt(181.0, inLast(0)), BestPt(171.0, inThis(2)), BestPt(163.0, inThis(5)), BestPt(157.0, inThis(5)), BestPt(148.0, inThis(9))),
        thisMonth = listOf(BestPt(178.0, inThis(2)), BestPt(171.0, inThis(2)), BestPt(163.0, inThis(5)), BestPt(157.0, inThis(5)), BestPt(148.0, inThis(9))),
        lastMonth = listOf(BestPt(181.0, inLast(0)), BestPt(168.0, inLast(3)), BestPt(160.0, inLast(3)), BestPt(152.0, inLast(8)), null),
        from = today.minusDays(89), to = today, days = 84, secDays = 23,
    )
    private val bestUntested = best.copy(
        all = listOf(null) + best.all.drop(1).dropLast(1) + listOf(null),
        thisMonth = listOf(null) + best.thisMonth.drop(1).dropLast(1) + listOf(null),
        lastMonth = listOf(null) + best.lastMonth.drop(1),
        secDays = 0,
    )
    val bestOn = lab(null, false, listOf(realMax), e = effort.copy(best = best))
    val bestGaps = lab(null, false, emptyList(), e = effort.copy(best = bestUntested))
    val bestWaiting = lab(null, false, emptyList(), e = EffortUi())

    // O10 zones
    val zonesMax = lab(null, false, listOf(oldTest, pastKept))
    val zonesTest = lab(null, false, listOf(oldTest, newTest, pastKept), prefs = mapOf(EffortTests.THRESHOLD_PREF to ThresholdTest.KEY))
    val zonesPast = lab(null, false, listOf(pastKept), prefs = mapOf(EffortTests.THRESHOLD_PREF to EffortTests.PAST_KEY))

    // Y7
    private val h = CS.ui.heartToday!!
    private val added: SessionRec = AddLater.rec(h.startMs, h.bpm, 7 * 60 + 40, 8 * 60 + 25, minOf(h.upTo, h.bpm.size), "commute")!!
    private val addedKept = LabResult(added.t, SessionTest.KEY, added.during.toDouble(), added.extra())
    val night: Sleep? = CS.ui.insight?.year?.firstOrNull { it.date == today }?.night
    private val nightEdit = night?.let { n -> NightEdit(today, n.start.toEpochMilli() - 40 * MIN, n.end.toEpochMilli(), n.start.toEpochMilli(), n.end.toEpochMilli(), now - 3 * 3_600_000L) }
    val addDay = lab(null, false, listOf(addedKept), e = effort.copy(added = setOf(added.t)))
    val addEdited = lab(null, false, listOf(addedKept), e = effort.copy(added = setOf(added.t), nights = nightEdit?.let { mapOf(today to it) } ?: emptyMap()))
    val addNoDay = lab(null, false, emptyList(), e = effort).copy(heartToday = null)
}

class ClearEffortShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val th = listOf("tests", "test:threshold")
    private val sd = listOf("tests", "test:standday")

    // O10 the test, and the hardest steady 20 minutes below it
    @Test fun thresholdIntro() = paparazzi.both(ES.thIntro, tab = 1, stack = th)
    @Test fun thresholdRunning() = paparazzi.both(ES.thRunning, tab = 1, stack = th)
    @Test fun thresholdResult() = paparazzi.both(ES.thResult, tab = 1, stack = th)
    @Test fun thresholdTooFewReadings() = paparazzi.both(ES.thFailed, tab = 1, stack = th)
    @Test fun thresholdNoSteadyPast() = paparazzi.both(ES.noPast, tab = 1, stack = th)

    // O10 where the zones come from (Settings > Your body and goals)
    @Test fun zonesFromMaximum() = paparazzi.afterAlone(ES.zonesMax, "Your body and goals") { androidx.compose.foundation.layout.Column { ThresholdZonesRow(it) } }
    @Test fun zonesFromTheTest() = paparazzi.afterAlone(ES.zonesTest, "Your body and goals") { androidx.compose.foundation.layout.Column { ThresholdZonesRow(it) } }
    @Test fun zonesFromHardest20() = paparazzi.afterAlone(ES.zonesPast, "Your body and goals") { androidx.compose.foundation.layout.Column { ThresholdZonesRow(it) } }

    // O17
    @Test fun standOff() = paparazzi.both(ES.standOff, tab = 1, stack = sd)
    @Test fun standOnWithADay() = paparazzi.both(ES.standOn, tab = 1, stack = sd)
    @Test fun standOnFirstDay() = paparazzi.both(ES.standNew, tab = 1, stack = sd)

    // S10
    @Test fun bestFitnessSection() = paparazzi.afterAlone(ES.bestOn, "Fitness") { BestEffortSection(it, full = true) }
    @Test fun bestWorkoutsRow() = paparazzi.afterAlone(ES.bestOn, "Workouts") { BestEffortSection(it, full = false) }
    @Test fun bestScreen() = paparazzi.both(ES.bestOn, tab = 1, stack = listOf(X411.ROUTE + "effort/best"))
    @Test fun bestScreenUntested() = paparazzi.both(ES.bestGaps, tab = 1, stack = listOf(X411.ROUTE + "effort/best"))
    @Test fun bestWorkingOut() = paparazzi.afterAlone(ES.bestWaiting, "Fitness") { BestEffortSection(it, full = true) }

    // Y7
    @Test fun addOnGoToADay() = paparazzi.afterAlone(ES.addDay, "Go to a day") { AddSessionSection(it) }
    @Test fun addNightEdited() = paparazzi.afterAlone(ES.addEdited, "Go to a day") { AddSessionSection(it) }
    @Test fun addScreen() = paparazzi.both(ES.addDay, tab = 1, stack = listOf("tests", "test:addsession"))
    @Test fun addReadingTheDay() = paparazzi.afterAlone(ES.addNoDay, "Go to a day", only = false) { AddSessionSection(it) }
}

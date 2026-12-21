package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** 4.11 fork T: the morning check, the downshift, the slow breath out, the chest breathing count and the check-up day, on made-up values. */
class ChecksTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 12, 6)
    private fun at(h: Int, m: Int, s: Int = 0): Long = day.atTime(h, m, s).atZone(zone).toInstant().toEpochMilli()

    /** A test's environment with a clock the test moves. */
    private class Clock(var t: Long)

    private fun env(c: Clock, ui: UiState = UiState(), results: List<LabResult> = emptyList()) =
        LabEnv(ui = { ui }, now = { c.t }, results = { results })

    // ---------------------------------------------------------------- O1

    @Test fun lowestMinuteFindsTheLowestFullWindow() {
        val v = MutableList<Int?>(180) { 70 }
        for (i in 100 until 160) v[i] = 62
        val (avg, at) = Checks.lowestMinute(v)!!
        assertEquals(62.0, avg, 1e-9)
        assertEquals(100, at)
    }

    @Test fun lowestMinuteSkipsWindowsWithTooFewReadings() {
        val v = MutableList<Int?>(180) { 70 }
        // a low stretch full of gaps: only 40 readings in its minute
        for (i in 100 until 160) v[i] = if (i % 3 == 0) null else 55
        for (i in 100 until 160) if (i % 3 != 0 && i > 140) v[i] = null
        val r = Checks.lowestMinute(v)!!
        assertTrue(r.first > 60.0)
        // under a minute of data: nothing
        assertNull(Checks.lowestMinute(List(50) { 60 }))
        // a minute with 49 readings: nothing
        assertNull(Checks.lowestMinute(List(60) { if (it < 49) 60 else null }))
        assertNotNull(Checks.lowestMinute(List(60) { if (it < 50) 60 else null }))
    }

    @Test fun usualHourIsTheMedianOfTheLastSeven() {
        fun r(h: Int, m: Int) = LabResult(at(h, m) + 180_000L, "lab.morning", 60.0)
        assertNull(Checks.usualStart(listOf(r(7, 0), r(7, 10)), zone))
        assertEquals(7 * 60 + 10, Checks.usualStart(listOf(r(7, 0), r(7, 10), r(7, 20)), zone))
        // only the last 7 count
        val many = listOf(r(5, 0), r(5, 0), r(5, 0)) + (0 until 7).map { r(8, it) }
        assertEquals(8 * 60 + 3, Checks.usualStart(many.mapIndexed { i, x -> x.copy(t = x.t + i) }, zone))
        assertEquals(81, Checks.offBy(8 * 60 + 31, 7 * 60 + 10))
        assertEquals(-70, Checks.offBy(6 * 60, 7 * 60 + 10))
        assertNull(Checks.offBy(8 * 60, 7 * 60 + 10))
        assertNull(Checks.offBy(8 * 60, null))
    }

    private fun runMorning(startH: Int, startM: Int, low: Int = 60, every: Int = 1, stopAt: Int? = null, ui: UiState = UiState(restLatest = 56 to day)): MorningTest {
        val c = Clock(at(startH, startM))
        val t = MorningTest(env(c, ui), zone)
        t.start(c.t)
        for (s in 0 until 180) {
            if (stopAt != null && s == stopAt) { t.stop(c.t); break }
            if (s % every == 0) t.onBpm(c.t, if (s in 90 until 150) low else 68, emptyList())
            c.t += 1000
            t.onTick(c.t)
        }
        return t
    }

    @Test fun morningCheckKeepsTheLowestMinuteBesideTheBandsResting() {
        val t = runMorning(7, 5)
        assertTrue(t.done)
        val r = t.view()
        assertEquals(60.0, r.low!!, 1e-9)
        assertEquals(4.0, r.gap!!, 1e-9)
        assertFalse(r.notMorning)
        val kept = t.results().single()
        assertEquals("lab.morning", kept.key)
        assertEquals(60.0, kept.value, 1e-9)
        assertTrue(kept.extra, kept.extra.contains("band resting 56 bpm"))
        assertTrue(kept.extra, kept.extra.contains("at 07:05"))
        assertEquals(56, Checks.restOf(kept.extra))
        assertFalse(kept.extra.contains(','))
    }

    @Test fun morningCheckMarksNotMorningAndAnOddHour() {
        val prior = (1..3).map { LabResult(at(7, 0) - it * 86_400_000L + 180_000L, "lab.morning", 61.0) }
        val c = Clock(at(11, 30))
        val t = MorningTest(env(c, UiState(restLatest = 56 to day.minusDays(1)), prior), zone)
        t.start(c.t)
        repeat(181) { t.onBpm(c.t, 64, emptyList()); c.t += 1000; t.onTick(c.t) }
        val r = t.view()
        assertTrue(r.notMorning)
        assertEquals(270, r.offBy)
        val extra = t.results().single().extra
        assertTrue(extra, extra.contains("not morning"))
        assertTrue(extra, extra.contains("later than usual"))
        assertTrue(extra, extra.contains("band resting 56 bpm from Sat 5 Dec"))
    }

    @Test fun morningCheckStoppedEarlyOrThinKeepsNothing() {
        val early = runMorning(7, 0, stopAt = 120)
        assertTrue(early.done)
        assertTrue(early.view().problem!!.startsWith("Stopped"))
        assertTrue(early.results().isEmpty())
        val thin = runMorning(7, 0, every = 2)
        assertNull(thin.view().low)
        assertTrue(thin.results().isEmpty())
        assertNotNull(thin.view().problem)
    }

    @Test fun bandRestPrefersTheNewestOfThirtyDays() {
        assertEquals(58 to day.minusDays(2), Checks.bandRest(UiState(restLatest = 58 to day.minusDays(2)), day))
        assertNull(Checks.bandRest(UiState(), day))
    }

    // ---------------------------------------------------------------- O6

    @Test fun downshiftIsTheStartMinusTheLowestFiveSeconds() {
        val v = List<Int?>(60) { s -> if (s < 5) 82 else (82 - s / 3).coerceAtLeast(66) }
        val d = Checks.downshift(v)!!
        assertEquals(82.0, d.start, 1e-9)
        assertEquals(66.0, d.low, 1e-9)
        assertEquals(16.0, d.drop, 1e-9)
        assertEquals(48, d.lowAt)
        // too few readings at the start: nothing
        assertNull(Checks.downshift(List(60) { s -> if (s < 5 && s % 2 == 0) null else 70 }.toMutableList().also { it[0] = null; it[1] = null; it[2] = null }))
    }

    @Test fun downshiftTestKeepsTheDropAndNeedsFortyFiveReadings() {
        fun run(every: Int): DownTest {
            val c = Clock(at(9, 0))
            val t = DownTest(env(c))
            t.start(c.t)
            for (s in 0 until 60) {
                if (s % every == 0) t.onBpm(c.t, if (s < 5) 80 else (80 - s / 4).coerceAtLeast(68), emptyList())
                c.t += 1000
                t.onTick(c.t)
            }
            return t
        }
        val ok = run(1)
        assertTrue(ok.done)
        val kept = ok.results().single()
        assertEquals("lab.downshift", kept.key)
        assertEquals(12.0, kept.value, 0.01)
        val thin = run(2)
        assertTrue(thin.results().isEmpty())
        assertTrue(thin.view().problem!!.contains("30 of the 60"))
    }

    @Test fun guideBreathesInForFourAndOutForSix() {
        assertEquals(true to 4, Checks.guide(0))
        assertEquals(true to 1, Checks.guide(3))
        assertEquals(false to 6, Checks.guide(4))
        assertEquals(false to 1, Checks.guide(9))
        assertEquals(true to 4, Checks.guide(10))
    }

    @Test fun theDaysValueIsTheDaysBestDownshift() {
        val rs = listOf(
            LabResult(at(8, 0), "lab.downshift", 9.0), LabResult(at(12, 0), "lab.downshift", 14.0), LabResult(at(20, 0), "lab.downshift", 11.0),
            LabResult(at(8, 0) - 86_400_000L, "lab.downshift", 7.0),
        )
        val byDay = LabMetrics.byDay(rs, zone)
        assertEquals(14.0, byDay[day]!!["lab.downshift"]!!, 1e-9)
        assertEquals(listOf(day.minusDays(1) to 7.0, day to 14.0), Checks.dailyBests(rs, zone))
    }

    // ---------------------------------------------------------------- O8

    @Test fun slowBreathOutTimesTheTwoTapsWithTheHeart() {
        val c = Clock(at(10, 0))
        val t = BreathOutTest(env(c))
        t.start(c.t)
        fun sec(n: Int, bpm: (Int) -> Int?) = repeat(n) { i -> bpm(i)?.let { t.onBpm(c.t, it, emptyList()) }; c.t += 1000; t.onTick(c.t) }
        sec(4) { 72 }; t.act("tap")
        sec(4) { 72 }; t.act("tap")
        assertEquals(OutPhase.NORMAL, t.view().phase)
        sec(4) { 72 }; t.act("tap")
        assertEquals(OutPhase.READY, t.view().phase)
        sec(2) { 74 }; t.act("tap")
        assertEquals(OutPhase.OUT, t.view().phase)
        sec(24) { i -> 76 - i / 3 }
        c.t += 500
        t.act("tap")
        assertTrue(t.done)
        val r = t.view()
        assertEquals(24.5, r.seconds, 1e-9)
        assertEquals(76, r.hrStart)
        assertEquals(69, r.hrLow)
        val kept = t.results().single()
        assertEquals("lab.breathOut", kept.key)
        assertEquals(24.5, kept.value, 1e-9)
        assertTrue(kept.extra, kept.extra.startsWith("heart 76 at the start; lowest 69"))
    }

    @Test fun slowBreathOutStopsAtTwoMinutesAndDropsASlip() {
        val c = Clock(at(10, 0))
        val t = BreathOutTest(env(c))
        t.start(c.t)
        repeat(3) { t.act("tap") }
        t.act("tap")
        repeat(130) { t.onBpm(c.t, 70, emptyList()); c.t += 1000; t.onTick(c.t) }
        assertTrue(t.done)
        assertEquals(120.0, t.view().seconds, 1e-9)
        assertTrue(t.view().capped)
        assertTrue(t.results().single().extra.contains("2-minute cap"))

        val c2 = Clock(at(11, 0))
        val slip = BreathOutTest(env(c2))
        slip.start(c2.t)
        repeat(4) { slip.act("tap") }
        c2.t += 1500
        slip.act("tap")
        assertTrue(slip.done)
        assertTrue(slip.results().isEmpty())
        assertTrue(slip.view().problem!!.contains("slip"))

        val c3 = Clock(at(12, 0))
        val stopped = BreathOutTest(env(c3))
        stopped.start(c3.t)
        repeat(4) { stopped.act("tap") }
        c3.t += 10_000
        stopped.stop(c3.t)
        assertTrue(stopped.done)
        assertTrue(stopped.results().isEmpty())
    }

    // ---------------------------------------------------------------- O9

    /** A made-up minute on a chest: gravity on z, the breath tilting x, a little jitter (seeded). */
    private fun trace(perMin: Double, amp: Double = 0.25, noise: Double = 0.02, secs: Double = 60.0, seed: Long = 7, kick: Double? = null): List<Checks.Acc> {
        val rnd = java.util.Random(seed)
        val n = (secs * 25).toInt()
        return (0 until n).map { i ->
            val s = i / 25.0
            val b = amp * sin(2 * PI * perMin / 60.0 * s)
            val k = if (kick != null && abs(s - kick) < 0.1) 3.0 else 0.0
            Checks.Acc(s, (b + noise * rnd.nextGaussian()).toFloat(), (noise * rnd.nextGaussian()).toFloat(), (9.81 + noise * rnd.nextGaussian() + k).toFloat())
        }
    }

    @Test fun chestCountsACleanTwelveAMinute() {
        val c = Checks.chest(trace(12.0))
        assertTrue(c.why ?: "", c.clean)
        assertEquals(12.0, c.rate!!, 0.4)
        assertTrue(c.peaks.size in 11..13)
        assertTrue(c.swing > 3 * c.noise)
        assertTrue(c.trace.size in 119..121)
    }

    @Test fun chestCountsASlowSixAMinute() {
        val c = Checks.chest(trace(6.0, amp = 0.3))
        assertTrue(c.why ?: "", c.clean)
        assertEquals(6.0, c.rate!!, 0.3)
    }

    @Test fun chestShowsNothingForANoisyTrace() {
        val c = Checks.chest(trace(12.0, amp = 0.005, noise = 0.08))
        assertFalse(c.clean)
        assertNull(c.rate)
        assertTrue(c.why, c.why in setOf(Checks.FAINT, Checks.UNEVEN, Checks.TOO_FEW))
    }

    @Test fun chestShowsNothingAfterAMove() {
        val c = Checks.chest(trace(12.0, kick = 30.0))
        assertFalse(c.clean)
        assertEquals(Checks.MOVED, c.why)
    }

    @Test fun chestShowsNothingWithTooFewBreaths() {
        val c = Checks.chest(trace(3.0, amp = 0.3))
        assertFalse(c.clean)
        assertEquals(Checks.TOO_FEW, c.why)
        assertEquals(Checks.SHORT, Checks.chest(trace(12.0, secs = 20.0)).why)
    }

    @Test fun chestTestCountsOnlyAFullMinute() {
        val c = Clock(at(22, 0))
        val t = ChestTest(env(c))
        t.start(c.t)
        val tr = trace(12.0)
        var k = 0
        for (s in 0 until 60) {
            t.onBpm(c.t, 64 + s % 5, emptyList())
            while (k < tr.size && tr[k].s < s + 1) { val a = tr[k]; t.onSensor(android.hardware.Sensor.TYPE_ACCELEROMETER, (a.s * 1e9).toLong(), floatArrayOf(a.x, a.y, a.z)); k++ }
            c.t += 1000
            t.onTick(c.t)
        }
        assertTrue(t.done)
        val kept = t.results().single()
        assertEquals("lab.chestBreath", kept.key)
        assertEquals(12.0, kept.value, 0.4)
        assertTrue(kept.extra, kept.extra.contains("counted by the phone"))
        // stopped early: nothing counted
        val c2 = Clock(at(22, 5))
        val t2 = ChestTest(env(c2))
        t2.start(c2.t)
        c2.t += 20_000
        t2.stop(c2.t)
        assertTrue(t2.results().isEmpty())
        assertNotNull(t2.view().problem)
    }

    // ---------------------------------------------------------------- U8

    @Test fun checkupDayFollowsItsRule() {
        val dec = YearMonth.of(2026, 12)
        assertEquals(LocalDate.of(2026, 12, 5), Checks.planned(dec, null))
        assertEquals(LocalDate.of(2026, 12, 5), Checks.planned(dec, "sat1"))
        assertEquals(LocalDate.of(2027, 1, 2), Checks.planned(YearMonth.of(2027, 1), null))
        assertEquals(LocalDate.of(2026, 12, 15), Checks.planned(dec, "15"))
        assertEquals(LocalDate.of(2026, 12, 5), Checks.planned(dec, "31")) // out of range: the first Saturday
        assertTrue(Checks.isDay(LocalDate.of(2026, 12, 5), null, null))
        assertFalse(Checks.isDay(LocalDate.of(2026, 12, 6), null, null))
        assertEquals(LocalDate.of(2027, 1, 2), Checks.next(LocalDate.of(2026, 12, 6), null, null))
        assertEquals(LocalDate.of(2026, 12, 15), Checks.next(LocalDate.of(2026, 12, 6), "15", null))
    }

    @Test fun movingToTomorrowMovesOnlyThisMonth() {
        val mv = Checks.moveToTomorrow(LocalDate.of(2026, 12, 5), null, null)
        assertEquals("2026-12:2026-12-06", mv)
        assertTrue(Checks.isDay(LocalDate.of(2026, 12, 6), null, mv))
        assertFalse(Checks.isDay(LocalDate.of(2026, 12, 5), null, mv))
        assertTrue(Checks.isDay(LocalDate.of(2027, 1, 2), null, mv))
        // a move across the month's end still belongs to its own month
        val end = Checks.moveToTomorrow(LocalDate.of(2026, 11, 28), "28", null)
        assertEquals("2026-11:2026-11-29", end)
        val late = Checks.moveToTomorrow(LocalDate.of(2026, 11, 29), "28", end)
        assertEquals("2026-11:2026-11-30", late)
        val over = Checks.moveToTomorrow(LocalDate.of(2026, 11, 30), "28", late)
        assertEquals("2026-11:2026-12-01", over)
        assertTrue(Checks.isDay(LocalDate.of(2026, 12, 1), "28", over))
        assertTrue(Checks.isDay(LocalDate.of(2026, 12, 28), "28", over))
        assertNull(Checks.moved(YearMonth.of(2026, 12), "bad"))
    }

    @Test fun stepsAreDoneByTheirResultsThatDay() {
        val lab = listOf(
            LabResult(at(7, 10), "lab.morning", 61.0), LabResult(at(7, 20), "lab.standup", 18.0),
            LabResult(at(7, 20) - 86_400_000L, "lab.stepTest", 110.0),
        )
        val waists = listOf(day to 84.5)
        val weighs = listOf(ScaleWeighIn(at(7, 40), 72.4, true), ScaleWeighIn(at(6, 0), 72.8, false, "Scale app"))
        val done = Checks.done(day, zone, lab, waists, weighs)
        assertEquals(setOf("morning", "standup", "waist", "weight"), done)
        val w = CheckupSteps.list.first { it.id == "weight" }
        assertEquals(72.4, Checks.stepValue(w, day, zone, lab, waists, weighs)!!, 1e-9)
        assertNull(Checks.stepValue(CheckupSteps.list.first { it.id == "steptest" }, day, zone, lab, waists, weighs))
        assertEquals("about the same", Checks.direction(61.0, 62.0, 2.0))
        assertEquals("lower", Checks.direction(58.0, 62.0, 2.0))
        assertEquals("higher", Checks.direction(84.9, 84.0, 0.5))
        // 4.12 Q3: the six strength benchmarks join after the step test
        assertEquals(listOf("morning", "standup", "steptest") + Benchmarks.CHECKUP.map { it.id } + listOf("waist", "weight"), CheckupSteps.list.map { it.id })
        assertEquals(11, CheckupSteps.list.size)
        assertEquals(18 + Benchmarks.CHECKUP.sumOf { it.mins }, CheckupSteps.minutes)
        assertEquals(32, CheckupSteps.minutes)
    }

    @Test fun aShortNightOffersToMove() {
        fun rec(d: LocalDate, asleep: Int) = DayRec(d, night = Sleep(d.atTime(0, 0).atZone(zone).toInstant(), d.atTime(8, 0).atZone(zone).toInstant(), asleep))
        val nights = (1..10).map { rec(day.minusDays(it.toLong()), 450) }
        assertEquals(90, Checks.shortNight(nights + rec(day, 360), day))
        assertNull(Checks.shortNight(nights + rec(day, 400), day))
        assertNull(Checks.shortNight(nights.take(4) + rec(day, 300), day))
        assertNull(Checks.shortNight(nights, day))
    }

    @Test fun theCardShowsOnTheDayUntilDone() {
        assertTrue(Checks.cardShows(true, 0, 8 * 60))
        assertFalse(Checks.cardShows(true, 0, 15 * 60))
        assertTrue(Checks.cardShows(true, 2, 19 * 60))
        assertFalse(Checks.cardShows(true, CheckupSteps.list.size, 9 * 60))
        assertFalse(Checks.cardShows(false, 0, 8 * 60))
    }

    @Test fun keptDaysRoundTrip() {
        val l = listOf(Checkup(LocalDate.of(2026, 11, 7), setOf("morning", "weight")), Checkup(LocalDate.of(2026, 10, 3), emptySet()))
        val back = Checks.parseCheckups(Checks.formatCheckups(l))
        assertEquals(l.sortedBy { it.date }, back)
        val up = Checks.upsert(back, LocalDate.of(2026, 11, 7), setOf("morning", "waist", "weight"))
        assertEquals(2, up.size)
        assertEquals(setOf("morning", "waist", "weight"), up.last().done)
        assertEquals(emptyList<Checkup>(), Checks.parseCheckups("nonsense\n,\n"))
    }

    @Test fun theChecksRunThroughTheLab() {
        val e = LabEnv()
        assertTrue(ChecksTests.create("morning", e, "") is MorningTest)
        assertTrue(ChecksTests.create("downshift", e, "") is DownTest)
        assertTrue(ChecksTests.create("breathout", e, "") is BreathOutTest)
        assertTrue(ChecksTests.create("chestbreath", e, "") is ChestTest)
        assertNull(ChecksTests.create("checkup", e, ""))
        assertEquals(setOf("morning", "downshift", "breathout", "chestbreath", "checkup"), ChecksTests.IDS)
        for (k in ChecksTests.KINDS) k.key?.let { assertNotNull(it, LabMetrics.byKey[it]) }
        assertTrue(LabKinds.checks.map { it.id }.containsAll(ChecksTests.IDS))
    }
}

package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.8 fork W: R1, R2, R3, R4, R9, R10 and the L11 weigh-in merge, on made-up days only. */
class ScaleTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 18) // a Wednesday
    private fun ms(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun days(n: Int): List<LocalDate> = (n downTo 1).map { today.minusDays(it.toLong()) }

    /** A straight trend: [start] kg [n] days ago, [perDay] kg a day after. */
    private fun line(n: Int, start: Double, perDay: Double) = days(n).mapIndexed { i, d -> d to start + perDay * i } + (today to start + perDay * n)

    private fun weighsEvery(k: Int, trend: List<Pair<LocalDate, Double>>) = trend.filterIndexed { i, _ -> i % k == 0 }.map { Weigh(it.first, it.second, true) }

    // ------------------------------------------------------------ R1

    @Test fun realBurnIsEatenMinusTheTrendAtSevenThousandSevenHundred() {
        val trend = line(28, 82.0, -0.05)
        val eaten = days(28).associateWith { 2000.0 }
        val band = days(28).associateWith { 2600.0 }
        val b = ScaleMath.realBurn(trend, weighsEvery(2, trend), eaten, band, today)!!
        assertEquals(28, b.days)
        assertEquals(28, b.logged)
        assertEquals(2000.0 + 0.05 * 7700, b.real!!, 0.5)
        assertEquals(-0.35, b.perWeek!!, 1e-6)
        assertEquals(2600.0 - 2385.0, b.diff!!, 0.5)
        assertEquals("The band reads 215 kcal high", ScaleMath.burnLine(b))
        // the window never runs past 42 days and never counts today
        val long = line(60, 85.0, -0.03)
        val b2 = ScaleMath.realBurn(long, weighsEvery(3, long), (1..60).associate { today.minusDays(it.toLong()) to 1900.0 }, emptyMap(), today)!!
        assertEquals(42, b2.days)
        assertEquals(today.minusDays(1), b2.to)
        assertNull(b2.diff)
    }

    @Test fun realBurnFloors() {
        val eat = days(40).associateWith { 2100.0 }
        // 20 days of trend: hidden, says 20 of 21
        val t20 = line(20, 80.0, -0.04)
        val b20 = ScaleMath.realBurn(t20, weighsEvery(2, t20), eat, emptyMap(), today)!!
        assertEquals(20, b20.days)
        assertFalse(b20.shown)
        // 21 days with food on 16: needs 17 (8 in 10), so hidden; with 17 shown
        val t21 = line(21, 80.0, -0.04)
        val ds = days(21)
        val on16 = ds.take(16).associateWith { 2100.0 }
        assertFalse(ScaleMath.realBurn(t21, weighsEvery(2, t21), on16, emptyMap(), today)!!.shown)
        assertEquals(17, ScaleMath.realBurn(t21, weighsEvery(2, t21), on16, emptyMap(), today)!!.needLogged)
        assertTrue(ScaleMath.realBurn(t21, weighsEvery(2, t21), ds.take(17).associateWith { 2100.0 }, emptyMap(), today)!!.shown)
        // 2 weigh-in days: hidden
        assertFalse(ScaleMath.realBurn(t21, weighsEvery(2, t21).take(2), eat, emptyMap(), today)!!.shown)
        // no trend at all
        assertNull(ScaleMath.realBurn(emptyList(), emptyList(), eat, emptyMap(), today))
    }

    @Test fun aBurnThatDoesNotAddUpIsLeftOut() {
        val trend = line(28, 82.0, -0.05)
        val b = ScaleMath.realBurn(trend, weighsEvery(2, trend), days(28).associateWith { 500.0 }, emptyMap(), today)!!
        assertTrue(b.odd)
        assertNull(b.real)
    }

    @Test fun weeklyRealBurnFromThreeSundays() {
        val trend = line(56, 86.0, -0.04)
        val b = ScaleMath.realBurn(trend, weighsEvery(2, trend), days(56).associateWith { 2200.0 }, days(56).associateWith { 2500.0 }, today)!!
        assertTrue(b.weeks.size >= ScaleMath.WEEK_POINTS)
        assertEquals(b.weeks.size, b.bandWeeks.size)
        b.weeks.forEach { (d, v) -> assertEquals(DayOfWeek.SUNDAY, d.dayOfWeek); assertEquals(2200.0 + 0.04 * 7700, v, 0.5) }
    }

    // ------------------------------------------------------------ R2

    private fun dayRecs(n: Int, steps: (Int) -> Int, kcal: Double, sleep: Int) = (n downTo 1).map { k ->
        val d = today.minusDays(k.toLong())
        DayRec(d, steps = steps(k), kcal = kcal, night = Sleep(ms(d.minusDays(1), 23).let { Instant.ofEpochMilli(it) }, ms(d, 7).let { Instant.ofEpochMilli(it) }, sleep))
    }

    @Test fun plateauWhenFlatWhileTheGapSaysFall() {
        // 30 days losing 0.5 kg a week, then 14 flat days
        val losing = (44 downTo 15).mapIndexed { i, k -> today.minusDays(k.toLong()) to 84.0 - 0.5 / 7 * i }
        val flat = (14 downTo 0).map { k -> today.minusDays(k.toLong()) to losing.last().second }
        val trend = losing + flat
        val kept = weighsEvery(2, trend)
        val recs = dayRecs(44, { k -> if (k > 14) 9000 else 6000 }, 2500.0, 420)
        val eaten = days(44).associateWith { 2100.0 }
        val p = ScaleMath.plateau(trend, kept, recs, eaten, today)!!
        assertEquals(ScalePlateauState.PLATEAU, p.state)
        assertEquals(-400.0, p.gap!!, 1e-6)
        val b = p.before!!
        assertTrue(b.perWeek!! <= -ScaleMath.LOSE_KG_WEEK)
        assertEquals(9000.0, b.steps!!, 1e-6)
        assertEquals(6000.0, p.now.steps!!, 1e-6)
        assertEquals(14, p.now.logged)
        assertEquals(420.0, p.now.sleep!!, 1e-6)
    }

    @Test fun plateauStates() {
        val recs = dayRecs(30, { 7000 }, 2500.0, 400)
        // moving: 0.3 kg a week down
        val moving = line(30, 84.0, -0.3 / 7)
        assertEquals(ScalePlateauState.MOVING, ScaleMath.plateau(moving, weighsEvery(2, moving), recs, days(30).associateWith { 2100.0 }, today)!!.state)
        // flat with a small gap: not a stall
        val flat = line(30, 80.0, 0.0)
        val p = ScaleMath.plateau(flat, weighsEvery(2, flat), recs, days(30).associateWith { 2400.0 }, today)!!
        assertEquals(ScalePlateauState.NO_GAP, p.state)
        assertEquals(-100.0, p.gap!!, 1e-6)
        // flat, gap says fall, but no losing stretch before it
        val p2 = ScaleMath.plateau(flat, weighsEvery(2, flat), recs, days(30).associateWith { 2100.0 }, today)!!
        assertEquals(ScalePlateauState.PLATEAU, p2.state)
        assertNull(p2.before)
        // 2 weigh-ins in the 14 days: thin
        assertEquals(ScalePlateauState.THIN, ScaleMath.plateau(flat, weighsEvery(5, flat), recs, emptyMap(), today)!!.state)
    }

    // ------------------------------------------------------------ R3

    @Test fun waistTrendAndRatio() {
        val es = listOf(28L, 21L, 14L, 7L).mapIndexed { i, k -> today.minusDays(k) to 90.0 - i }
        val w = ScaleMath.waist(es, TimedVal(Instant.ofEpochMilli(ms(today, 8)), 174.0, "com.example.scale"), 180.0)
        assertEquals(-30.0 / 7, w.perMonth!!, 1e-6)
        assertEquals(174.0, w.height!!, 1e-9)
        assertEquals("Health Connect (com.example.scale)", w.heightFrom)
        assertEquals(87.0 / 174.0, w.ratio!!, 1e-9)
        // typed height when Health Connect has none; no trend from 2 entries
        val w2 = ScaleMath.waist(es.take(2), null, 170.0)
        assertEquals("typed here", w2.heightFrom)
        assertNull(w2.perMonth)
        assertNull(ScaleMath.waist(es, null, null).ratio)
        // a file round trip keeps one entry a day, the last
        val text = ScaleMath.formatWaists(es) + "${es[0].first},95.5\nnot a line\n"
        val back = ScaleMath.parseWaists(text)
        assertEquals(4, back.size)
        assertEquals(95.5, back.first().second, 1e-9)
        assertEquals(86.4, ScaleMath.cleanCm("86,4")!!, 1e-9)
        assertNull(ScaleMath.cleanCm("12"))
    }

    // ------------------------------------------------------------ R4

    @Test fun fatAndLeanSplit() {
        val ds = (0 until 7).map { today.minusDays(60L - it * 10) }
        val weighs = ds.mapIndexed { i, d -> ScaleWeighIn(ms(d, 7), 82.0 - 0.4 * i, false, "com.example.scale") } +
            ds.map { ScaleWeighIn(ms(it, 20), 90.0, true) } // an evening weigh-in the same day: the morning one is nearer the body fat reading
        val fats = ds.mapIndexed { i, d -> TimedVal(Instant.ofEpochMilli(ms(d, 7, 1)), 25.0 - 0.3 * i, "com.example.scale") }
        val pts = ScaleMath.fatPairs(weighs, fats, zone)
        assertEquals(7, pts.size)
        assertEquals(82.0 * 0.25, pts.first().fat, 1e-9)
        val f = ScaleMath.split(pts, today, "com.example.scale")!!
        assertTrue(f.shown)
        // the first smoothed point is the first pair; the last averages the pairs of its 14 days (the last two)
        val lastTwo = pts.takeLast(2)
        assertEquals(lastTwo.map { it.kg }.average() - pts.first().kg, f.change!!, 1e-9)
        assertEquals(lastTwo.map { it.fat }.average() - pts.first().fat, f.fatChange!!, 1e-9)
        val line = ScaleMath.splitLine(f, today)!!
        assertTrue(line, line.startsWith("Of 2.2 kg lost since") && line.endsWith("was fat (the scale's estimate)"))
        // two pairs: not shown
        assertFalse(ScaleMath.split(pts.take(2), today, null)!!.shown)
        assertNull(ScaleMath.split(emptyList(), today, null))
    }

    // ------------------------------------------------------------ R9

    @Test fun weekendLeakAndMondayBump() {
        val to = today.minusDays(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val dates = (0 until 28).map { to.minusDays(27L - it) }
        fun we(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
        val recs = dates.map { DayRec(it, steps = if (we(it)) 5000 else 9000, kcal = 2500.0) }
        val eaten = dates.associateWith { if (we(it)) 2800.0 else 2000.0 }
        val weigh = dates.filter { it.dayOfWeek == DayOfWeek.MONDAY || it.dayOfWeek == DayOfWeek.FRIDAY }.associateWith { if (it.dayOfWeek == DayOfWeek.MONDAY) 80.6 else 80.0 }
        val win = dates.associateWith { if (we(it)) 12.0 else 9.0 }
        val l = ScaleMath.leak(recs, eaten, win, weigh, today)
        assertEquals(DayOfWeek.MONDAY, l.from.dayOfWeek)
        assertEquals(to, l.to)
        val g = l.row("gap")!!
        assertEquals(-500.0, g.wd!!, 1e-9)
        assertEquals(300.0, g.we!!, 1e-9)
        assertEquals(20, g.wdN)
        assertEquals(8, g.weN)
        assertEquals(600.0 / 2500.0, l.undo!!, 1e-9)
        assertEquals("Weekends undo ${Fmt.pct(24)} of the weekday gap", ScaleMath.leakLine(l))
        assertEquals(3.0, l.row("window")!!.we!! - l.row("window")!!.wd!!, 1e-9)
        // the first Monday's Friday is before the 4 weeks: 3 pairs
        assertEquals(3, l.bumpN)
        assertEquals(0.6, l.bump!!, 1e-9)
        // weekends with a gap too: nothing given back
        val l2 = ScaleMath.leak(recs, dates.associateWith { 2000.0 }, win, emptyMap(), today)
        assertEquals(0.0, l2.undo!!, 1e-9)
        assertNull(l2.bump)
        // too few weekend days: the row hides
        val few = ScaleMath.leak(recs.filter { !we(it.date) || it.date == to }, eaten, win, weigh, today)
        assertFalse(few.row("steps")!!.shown)
        assertNull(few.undo)
    }

    @Test fun eatingWindowsFromBiteTaps() {
        val d = today.minusDays(2)
        val marks = listOf(FastMark(ms(d, 9), true), FastMark(ms(d, 13), true), FastMark(ms(d.plusDays(1), 1, 30), false))
        val w = ScaleMath.windows(marks, listOf(ms(d.minusDays(1), 8), ms(d.minusDays(1), 19, 30), ms(today, 12)), zone)
        assertEquals(16.5, w[d]!!, 1e-9) // the last bite at 01:30 counts for the evening before
        assertEquals(11.5, w[d.minusDays(1)]!!, 1e-9) // meal taps when there are no bite taps
        assertNull(w[today]) // one tap is no window
    }

    // ------------------------------------------------------------ R10

    @Test fun clockMedianOnTheCircle() {
        assertEquals(0, ScaleMath.clockMedian(listOf(23 * 60 + 50, 10, 0)))
        assertEquals(7 * 60, ScaleMath.clockMedian(listOf(420, 420, 420, 420, 420, 450, 1200)))
        assertEquals(23 * 60 + 55, ScaleMath.clockMedian(listOf(23 * 60 + 50, 23 * 60 + 55, 23 * 60 + 58)))
        assertNull(ScaleMath.clockMedian(emptyList()))
        assertEquals(20, ScaleMath.clockDist(23 * 60 + 50, 10))
        assertEquals(720, ScaleMath.clockDist(0, 720))
    }

    @Test fun routineMarksWeighInsFarFromYourUsualTime() {
        val ds = days(10)
        val morning = ds.map { ScaleWeighIn(ms(it, 7, 10), 80.0, false, "com.example.scale") }
        val evening = ScaleWeighIn(ms(ds[8], 20, 0), 81.2, true)
        val close = ScaleWeighIn(ms(ds[9], 9, 0), 80.1, true) // 1 h 50 min after: inside
        val nights = ds.map { d -> Sleep(Instant.ofEpochMilli(ms(d.minusDays(1), 23)), Instant.ofEpochMilli(ms(d, 6, 45)), 440) }
        val r = ScaleMath.routine(morning + evening + close, emptySet(), nights, zone)
        assertEquals(7 * 60 + 10, r.usual)
        assertEquals(listOf(evening), r.outside)
        assertEquals(setOf(evening.t), r.skip)
        assertEquals(6 * 60 + 45, r.wake)
        assertEquals(7 * 60, r.nudgeAt)
        // included = back in the trend
        assertTrue(ScaleMath.routine(morning + evening, setOf(evening.t), nights, zone).skip.isEmpty())
        // under 5 weigh-ins: no usual time, nothing marked; under 7 nights: no wake time
        val few = ScaleMath.routine(morning.take(3) + evening, emptySet(), nights.take(5), zone)
        assertNull(few.usual)
        assertTrue(few.skip.isEmpty())
        assertNull(few.wake)
        assertNull(few.nudgeAt)
    }

    @Test fun weighInsCountOnceAndCopiesStayOut() {
        val d = today.minusDays(1)
        val typed = listOf(ms(d, 7, 0) to 80.0)
        val hc = listOf(TimedVal(Instant.ofEpochMilli(ms(d, 7, 3)), 80.1, "com.example.scale"), TimedVal(Instant.ofEpochMilli(ms(d, 20)), 81.0, "com.example.scale"))
        val ins = ScaleMath.weighIns(typed, hc)
        assertEquals(2, ins.size)
        assertTrue(ins.first().typed)
        // a kept-out typed weigh-in takes its Health Connect copy with it
        val skip = ScaleMath.withCopies(setOf(ms(d, 7, 0)), ins, hc)
        assertEquals(setOf(ms(d, 7, 0), ms(d, 7, 3)), skip)
        assertTrue(ScaleMath.weighedOn(ins, d, zone))
        assertFalse(ScaleMath.weighedOn(ins, today, zone))
    }

    @Test fun nudgeTimes() {
        val now = ms(today, 10) // Wednesday 10:00
        assertEquals(ms(today.plusDays(5), 9), ScaleMath.nextWeekly(now, DayOfWeek.MONDAY, 9 * 60, zone))
        assertEquals(ms(today.plusDays(7), 9), ScaleMath.nextWeekly(now, DayOfWeek.WEDNESDAY, 9 * 60, zone))
        assertEquals(ms(today, 11), ScaleMath.nextWeekly(now, DayOfWeek.WEDNESDAY, 11 * 60, zone))
    }

    // ------------------------------------------------------------ the L10 / L11 inputs

    @Test fun trendWeighInsMergeAndSkip() {
        val first = today.minusDays(5)
        val legacy = listOf(Weigh(today.minusDays(9), 82.0, false), Weigh(today.minusDays(2), 79.0, false))
        val hc = ScaleWeighs(first, listOf(TimedVal(Instant.ofEpochMilli(ms(today.minusDays(2), 7)), 80.5, "com.example.scale"), TimedVal(Instant.ofEpochMilli(ms(today.minusDays(1), 21)), 81.5, "com.example.scale")))
        val typed = listOf(ms(today.minusDays(3), 7) to 80.8)
        val w = BurnMath.weighsFrom(hc, legacy, typed, setOf(ms(today.minusDays(1), 21)), zone)
        // the old point before the scale's first day stays; the band app's point after it is replaced; the skipped one goes
        assertEquals(listOf(today.minusDays(9), today.minusDays(2), today.minusDays(3)), w.map { it.date })
        assertEquals("com.example.scale", w[1].origin)
        assertTrue(w[2].typed)
        assertEquals(legacy.size + typed.size, BurnMath.weighsFrom(null, legacy, typed, emptySet(), zone).size)
        // BurnIn without the 4.8 inputs reads as before
        val i = BurnIn(ms(today, 12), zone, emptyMap(), emptyList(), emptyList(), emptyList(), emptyList(), MealCfg(), emptyList(), emptyList(),
            typed, null, Plan.DEFAULT, StillCfg(), BurnBand(), null, hcWeights = listOf(DayPoint(today.minusDays(2), 79.0)))
        assertEquals(2, BurnMath.weighsOf(i).size)
    }

    @Test fun eatenTypedWinsThenAnyAppThenTheBandApp() {
        val d1 = today.minusDays(1)
        val d2 = today.minusDays(2)
        val d3 = today.minusDays(3)
        val recs = listOf(DayRec(d1, food = 1500.0), DayRec(d2, food = 1600.0), DayRec(d3, food = 1700.0))
        val hcRows = listOf(
            TimedVal(Instant.ofEpochMilli(ms(d2, 8)), 600.0, "com.example.food"), TimedVal(Instant.ofEpochMilli(ms(d2, 13)), 900.0, "com.example.food"),
            TimedVal(Instant.ofEpochMilli(ms(d2, 13)), 900.0, "com.example.band"), // a copy of one meal in a second app
            TimedVal(Instant.ofEpochMilli(ms(d1, 9)), 1800.0, "com.example.food"),
        )
        val hcFood = ScaleMath.hcFoodByDay(hcRows, zone)
        assertEquals(1500.0, hcFood[d2]!!, 1e-9)
        val e = ScaleMath.eaten(listOf(ms(d1, 12) to 1000, ms(d1, 19) to 900), hcFood, recs, zone)
        assertEquals(1900.0, e[d1]!!, 1e-9)
        assertEquals(1500.0, e[d2]!!, 1e-9)
        assertEquals(1700.0, e[d3]!!, 1e-9)
    }

    @Test fun includeFileRoundTrip() {
        val s = setOf(3L, 1L, 2L)
        assertEquals(s, ScaleMath.parseInclude(ScaleMath.formatInclude(s) + "x\n"))
    }

    @Test fun trustLinesArePlain() {
        assertNotNull(Explain.num(InfoText("What you really burn a day, worked out", "", "")))
        assertTrue(ScaleText.PRIVACY.contains("on this phone"))
        assertFalse(ScaleText.PRIVACY.contains('!'))
    }
}

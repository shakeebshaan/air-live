package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** 4.13 fork C: V3 ranks, V4 month moves and the Today card window, U9 marks, paces and runs, U12's four rules. Made-up values only. */
class RanksTest {
    private val z = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 6, 30)

    /** [n] days ending on [end], value f(k) for k = 0 (oldest) .. n - 1 (the end day). */
    private fun series(end: LocalDate, n: Int, f: (Int) -> Double): Map<LocalDate, Double> =
        (0 until n).associate { k -> end.minusDays((n - 1 - k).toLong()) to f(k) }

    // ------------------------------------------------------------ V3

    @Test fun rankCountsBelowAboveAndTiesHalf() {
        // 20 days: values 1..19 on the others, the day = 10, plus one more 10 among the others
        val m = HashMap(series(day.minusDays(1), 19) { (it + 1).toDouble() })
        m[day.minusDays(30)] = 10.0
        m[day] = 10.0
        val r = Ranks.rank(m, day, true)
        assertEquals(9, r.below)
        assertEquals(9, r.above)
        assertEquals(2, r.same)
        assertEquals(20, r.others)
        assertEquals(21, r.n)
        // (9 below + 2 ties / 2) / 20 others
        assertEquals(50.0, r.share!!, 1e-9)
        assertEquals("Better than ${Fmt.pct(50)} of your last 31 days", Ranks.rankLine(r, true))
    }

    @Test fun rankDirections() {
        val m = series(day, 21) { it.toDouble() } // the day is the highest
        val hi = Ranks.rank(m, day, true)
        assertEquals(100.0, hi.share!!, 1e-9)
        assertEquals("Better than ${Fmt.pct(100)} of your last 21 days", Ranks.rankLine(hi, true))
        // lower is better: "better than" counts the days above it
        val lo = Ranks.rank(m, day, false)
        assertEquals(0.0, lo.share!!, 1e-9)
        assertEquals("Better than ${Fmt.pct(0)} of your last 21 days", Ranks.rankLine(lo, false))
        val neither = Ranks.rank(m, day.minusDays(5), null)
        assertEquals("Higher than ${Fmt.pct(100)} of your last 16 days", Ranks.rankLine(neither, null))
    }

    @Test fun rankNeedsFourteenDaysAndAValue() {
        val few = Ranks.rank(series(day, 13) { it.toDouble() }, day, true)
        assertNull(few.share)
        assertEquals(13, few.n)
        val ok = Ranks.rank(series(day, 14) { it.toDouble() }, day, true)
        assertNotNull(ok.share)
        val none = Ranks.rank(series(day.minusDays(1), 30) { it.toDouble() }, day, true)
        assertNull(none.value)
        assertNull(none.share)
        assertTrue(none.bins.isEmpty())
    }

    @Test fun rankLeavesTaggedDaysOutAndCountsThem() {
        val m = series(day, 30) { if (it < 5) 100.0 else it.toDouble() }
        val tags = (0..4).map { day.minusDays(29L - it) }.toSet()
        val r = Ranks.rank(m, day, true, tags)
        assertEquals(5, r.tagged)
        assertEquals(24, r.others)
        assertEquals(100.0, r.share!!, 1e-9)
        // untagged, the five 100s sit above it
        assertEquals(5, Ranks.rank(m, day, true).above)
    }

    @Test fun rankWindowIs365DaysIncludingTheDay() {
        val m = series(day, 400) { it.toDouble() }
        val r = Ranks.rank(m, day, true)
        assertEquals(364, r.others)
        assertEquals(365, r.span)
        assertEquals(day.minusDays(364), r.first)
    }

    @Test fun rankBinsAreTwelveEqualSteps() {
        val m = series(day, 25) { it.toDouble() } // 0..24
        val r = Ranks.rank(m, day.minusDays(12), true) // the day = 12, window 0..12
        assertEquals(Ranks.BINS, r.bins.size)
        assertEquals(13, r.bins.sum())
        assertEquals(0.0, r.lo, 1e-9)
        assertEquals(12.0, r.hi, 1e-9)
        assertEquals(11, r.dayBin) // the highest value falls in the last step
        assertEquals(0, Ranks.bin(0.0, 0.0, 12.0, 12))
        assertEquals(6, Ranks.bin(6.0, 0.0, 12.0, 12))
        // every value the same: one step
        val flat = Ranks.rank(series(day, 20) { 5.0 }, day, true)
        assertEquals(listOf(20), flat.bins)
        assertEquals(50.0, flat.share!!, 1e-9)
    }

    // ------------------------------------------------------------ V4

    private val nov1 = LocalDate.of(2026, 11, 1)
    private val oct1 = LocalDate.of(2026, 10, 1)

    private fun monthValues(key: String, before: (Int) -> Double, now: (Int) -> Double, nBefore: Int = 31, nNow: Int = 30): Map<LocalDate, Double> =
        (0 until nBefore).associate { oct1.plusDays(it.toLong()) to before(it) } + (0 until nNow).associate { nov1.plusDays(it.toLong()) to now(it) }

    @Test fun monthAveragesInUnitsOfTheUsualSpread() {
        // October: 8,000 .. 9,500 steps spread evenly (middle half 750 wide); November 750 more each day
        val v = mapOf("steps" to monthValues("steps", { 8000.0 + 50 * it }, { 8750.0 + 50 * it }))
        val m = Ranks.moved(v, nov1, nov1.plusDays(29), oct1, oct1.plusDays(30))
        val s = m.all.single()
        assertEquals(30, s.nNow)
        assertEquals(31, s.nBefore)
        assertEquals(750.0, s.spread, 1e-9)
        assertEquals(725.0 / 750.0, s.effect, 1e-9) // 9,475 against 8,750 averages
        assertEquals(1, s.way)
        assertEquals(true, s.better)
        assertEquals(listOf(s), m.best)
        assertEquals("Up", Ranks.wayWord(s.way))
        assertTrue(Ranks.moveLine(s), Ranks.moveLine(s).endsWith("up 1.0 of your usual spread"))
    }

    @Test fun aboutTheSameUnderAQuarterAndNeverUnderHalfAStep() {
        // a flat count: the middle half is 0 wide, so the spread is half its step (rest: 0.5 bpm)
        val v = mapOf("rest" to monthValues("rest", { 58.0 }, { 58.1 }))
        val s = Ranks.moved(v, nov1, nov1.plusDays(29), oct1, oct1.plusDays(30)).all.single()
        assertEquals(0.5, s.spread, 1e-9)
        assertEquals(0, s.way)
        assertNull(s.better)
        assertEquals("About the same", Ranks.wayWord(0))
    }

    @Test fun threeBestThreeWorstThenTheRestBySize() {
        val keys = listOf("steps", "distance", "hrv", "vo2", "sleep", "deep", "rem", "rest", "stress", "kcal", "breath")
        // each key moves by its own step x (index + 1) / 2 relative to a flat month: effect = (index + 1)
        val v = HashMap<String, Map<LocalDate, Double>>()
        keys.forEachIndexed { i, k ->
            val step = Ranks.STEP.getValue(k)
            val up = if (k in setOf("rest", "stress")) 1.0 else if (i % 2 == 0) 1.0 else -1.0
            v[k] = monthValues(k, { 10.0 }, { 10.0 + up * (i + 1) * step / 2 })
        }
        val m = Ranks.moved(v, nov1, nov1.plusDays(29), oct1, oct1.plusDays(30))
        assertEquals(3, m.best.size)
        assertEquals(3, m.worst.size)
        assertTrue(m.best.all { it.better == true })
        assertTrue(m.worst.all { it.better == false })
        // largest first in each group
        assertEquals(m.best.sortedByDescending { kotlin.math.abs(it.effect) }, m.best)
        assertEquals(listOf("stress", "rest"), m.worst.take(2).map { it.key }) // rest and stress up = worse, the biggest moves
        // the rest by size, a number with no better way (kcal, breath) among them
        assertTrue(m.rest.any { it.key == "kcal" } && m.rest.any { it.key == "breath" })
        assertEquals(m.rest.sortedByDescending { kotlin.math.abs(it.effect) }, m.rest)
        assertEquals(keys.size, m.all.size)
    }

    @Test fun fewDaysListedApartAndTaggedDaysCounted() {
        val v = mapOf(
            "weight" to monthValues("weight", { 70.0 }, { 69.0 }, nBefore = 4, nNow = 3),
            "steps" to monthValues("steps", { 8000.0 }, { 9000.0 }),
        )
        val tags = setOf(nov1.plusDays(3), nov1.plusDays(4), oct1.plusDays(10))
        val m = Ranks.moved(v, nov1, nov1.plusDays(29), oct1, oct1.plusDays(30), tags)
        assertEquals(listOf(Triple("weight", 3, 4)), m.few)
        assertEquals(3, m.tagged)
        assertEquals(28, m.all.single().nNow)
        assertEquals(30, m.all.single().nBefore)
    }

    @Test fun monthsOnTheFirstAndSoFar() {
        val v = mapOf("steps" to monthValues("steps", { 8000.0 }, { 9000.0 }))
        val (ended, soFar) = Ranks.months(v, LocalDate.of(2026, 12, 1))
        assertEquals(nov1, ended.nowFrom)
        assertEquals(oct1, ended.beforeFrom)
        assertEquals("November against October", Ranks.movedTitle(ended))
        assertEquals(0, soFar.nowDays)
        assertEquals("This month so far against November", Ranks.movedTitle(soFar))
        assertEquals(listOf(Triple("steps", 0, 30)), soFar.few)
        val (_, mid) = Ranks.months(v, LocalDate.of(2026, 12, 6))
        assertEquals(5, mid.nowDays)
        assertEquals("1–5 Dec so far against November", Ranks.movedTitle(mid))
    }

    @Test fun todayCardFromTheFirstUntilOpenedOrTheSeventh() {
        val v = mapOf("steps" to monthValues("steps", { 8000.0 }, { 9000.0 }))
        val m = Ranks.months(v, LocalDate.of(2026, 12, 1)).first
        val at = LocalDate.of(2026, 12, 1)
        assertTrue(Ranks.cardShows(LocalDate.of(2026, 12, 1), null, m, at))
        assertTrue(Ranks.cardShows(LocalDate.of(2026, 12, 7), "2026-11", m, at))
        assertFalse(Ranks.cardShows(LocalDate.of(2026, 12, 8), null, m, at))
        assertFalse(Ranks.cardShows(LocalDate.of(2026, 12, 3), "2026-12", m, at))
        // worked out last month: stale, not shown
        assertFalse(Ranks.cardShows(LocalDate.of(2026, 12, 2), null, m, LocalDate.of(2026, 11, 30)))
        assertFalse(Ranks.cardShows(LocalDate.of(2026, 12, 2), null, null, at))
        // the seen file
        assertEquals("2026-12", RanksStore.seen(RanksStore.seenText("2026-12")))
        assertNull(RanksStore.seen("not a month"))
        assertNull(RanksStore.seen(""))
    }

    @Test fun valuesTakeDayLinesAndScores() {
        val days = listOf(DayRec(day, steps = 9000, rest = 58.0), DayRec(day.minusDays(1), steps = 8000))
        val scores = mapOf(day to mapOf("readiness" to 71.0))
        val v = Ranks.values(days, scores)
        assertEquals(25, v.size)
        assertEquals(9000.0, v.getValue("steps").getValue(day), 1e-9)
        assertEquals(71.0, v.getValue("readiness").getValue(day), 1e-9)
        assertTrue(v.getValue("hrv").isEmpty())
    }

    // ------------------------------------------------------------ U9

    @Test fun roundMarks() {
        assertEquals(1.0, Ranks.nextMark(0.0), 1e-9)
        assertEquals(1.0, Ranks.nextMark(0.4), 1e-9)
        assertEquals(2.0, Ranks.nextMark(1.0), 1e-9)
        assertEquals(5.0, Ranks.nextMark(2.0), 1e-9)
        assertEquals(500.0, Ranks.nextMark(311.0), 1e-9)
        assertEquals(1000.0, Ranks.nextMark(689.0), 1e-9)
        assertEquals(2000.0, Ranks.nextMark(1000.0), 1e-9)
        assertEquals(5_000_000.0, Ranks.nextMark(2_400_000.0), 1e-9)
        assertEquals(7, Ranks.nextRun(0))
        assertEquals(14, Ranks.nextRun(7))
        assertEquals(30, Ranks.nextRun(29))
        assertEquals(365, Ranks.nextRun(200))
        assertEquals(730, Ranks.nextRun(365))
        assertEquals(1095, Ranks.nextRun(800))
    }

    @Test fun paceOfTheLastFourteenFullDays() {
        val today = LocalDate.of(2026, 12, 6)
        val v = series(today, 30) { if (it == 29) 99_999.0 else 10.0 } // today's value is left out
        assertEquals(10.0, Ranks.pace(v, today).first!!, 1e-9)
        assertEquals(14, Ranks.pace(v, today).second)
        val thin = series(today.minusDays(1), 6) { 10.0 }
        assertNull(Ranks.pace(thin, today).first)
        assertEquals(6, Ranks.pace(thin, today).second)
        // what is left ÷ pace, rounded up, today the first day
        assertEquals(today.plusDays(9), Ranks.reachDate(100.0, 10.0, today))
        assertEquals(today.plusDays(10), Ranks.reachDate(101.0, 10.0, today))
        assertEquals(today, Ranks.reachDate(3.0, 10.0, today))
        assertNull(Ranks.reachDate(5.0, 0.0, today))
        assertNull(Ranks.reachDate(5.0, null, today))
    }

    private fun yearDays(today: LocalDate, n: Int, km: Double, steps: Int?): List<DayRec> =
        (0 until n).map { k -> today.minusDays((n - 1 - k).toLong()) }.map { d -> DayRec(d, steps = steps, distM = km * 1000) }

    @Test fun totalsThisYearAndTheYearEnd() {
        val today = LocalDate.of(2026, 12, 6)
        // 340 days this year at 2 km: 680 km, next mark 1,000; 320 left at 2 a day = 160 days: after the year ends
        val days = yearDays(today, 340, 2.0, null)
        val miles = Ranks.miles(MileIn(today, days))
        val km = miles.single { it.id == "distance.year" }
        // round 6 P-105: out of reach this year = where the pace lands on 31 Dec (680 + 2 x 26 days), the mark under it
        assertEquals(732.0, km.mark, 1e-9)
        assertEquals("About 732 km by 31 Dec", km.title)
        assertEquals("at your pace", km.whenText)
        assertTrue(km.sub.endsWith("next mark 1,000 km"))
        assertNull(km.date)
        // steps: 340 x 9,000 = 3,060,000, next 5,000,000, not this year either; a near mark gets a date
        val near = Ranks.miles(MileIn(today, yearDays(today, 340, 2.0, 2_900)))
        val st = near.single { it.id == "steps.year" }
        assertEquals("14,000 steps to 1,000,000 steps this year", st.title)
        assertEquals(today.plusDays(4), st.date) // 14,000 ÷ 2,900 = 4.8, rounded up to 5 days, today the first
        assertEquals("about ${Fmt.date(today.plusDays(4), today)}", st.whenText)
        // no heartbeats kept: no line
        assertTrue(near.none { it.id.startsWith("beats") })
    }

    @Test fun allTimeOnlyWhenBiggerNewsWithinAYear() {
        val today = LocalDate.of(2026, 12, 6)
        val days = yearDays(today, 340, 10.0, null) // 3,400 km this year, next 5,000 in 160 days: not this year
        val old = Total("distance", 4_900.0, 800, LocalDate.of(2024, 9, 1))
        val miles = Ranks.miles(MileIn(today, days, listOf(old)))
        val all = miles.single { it.id == "distance.all" }
        assertEquals("100 km to 5,000 km all time", all.title)
        assertEquals(today.plusDays(9), all.date)
        // kept days only from this year: no all-time line
        assertTrue(Ranks.miles(MileIn(today, days, listOf(old.copy(first = LocalDate.of(2026, 1, 5))))).none { it.id == "distance.all" })
        // the soonest first
        assertEquals(miles.filter { it.date != null }.sortedBy { it.date }, miles.filter { it.date != null })
    }

    @Test fun runsNeedOneMoreDayPerDay() {
        val today = LocalDate.of(2026, 12, 6)
        // the 8,000+ step run: 5 days, today not yet at 8,000 (it still counts) -> 2 more, the second tomorrow
        val days = yearDays(today, 20, 5.0, 6000)
        val m = Ranks.miles(MileIn(today, days, stepRun = 5, stepGoal = 8000)).single { it.id == "run.steps" }
        assertEquals("2 more days for a 7-day run of 8,000+ steps", m.title)
        assertEquals(today.plusDays(1), m.date)
        // today already in: tomorrow is the next qualifying day
        val done = yearDays(today, 20, 5.0, 9000)
        assertEquals(today.plusDays(1), Ranks.miles(MileIn(today, done, stepRun = 6, stepGoal = 8000)).single { it.id == "run.steps" }.date)
        assertEquals("1 more day for a 7-day run of 8,000+ steps", Ranks.miles(MileIn(today, done, stepRun = 6, stepGoal = 8000)).single { it.id == "run.steps" }.title)
        // a tagged today freezes the run: it cannot count
        assertEquals(today.plusDays(2), Ranks.miles(MileIn(today, days, stepRun = 5, stepGoal = 8000, tags = setOf(today))).single { it.id == "run.steps" }.date)
    }

    @Test fun bedtimeAndFloorRuns() {
        val today = LocalDate.of(2026, 12, 6)
        val ps = (1..5).map { Promise(today.minusDays(it.toLong()), PromiseKind.BED, 23 * 60, 0L, true) } +
            Promise(today.minusDays(6), PromiseKind.BED, 23 * 60, 0L, false) +
            Promise(today, PromiseKind.BED, 23 * 60, 0L, null)
        assertEquals(Triple(5, false, true), Ranks.bedRun(ps, today))
        val m = Ranks.miles(MileIn(today, emptyList(), promises = ps)).single { it.id == "run.bed" }
        assertEquals("2 more nights for a 7-night bedtime run", m.title)
        assertEquals(today.plusDays(1), m.date)
        // walk promises only: no bedtime run
        assertNull(Ranks.bedRun(listOf(Promise(today, PromiseKind.WALK, 450, 0L, true)), today))
        // the floor: 3 days met before today, today met too -> 4 in a row
        val floor = (6 downTo 0).map { k -> today.minusDays(k.toLong()) }.map { d ->
            FloorDay(d, 5000, 0, 400, met = d.isAfter(today.minusDays(4)), short = emptyList())
        }
        val f = Ranks.miles(MileIn(today, emptyList(), floor = floor, floorWords = "4,000 steps")).single { it.id == "run.floor" }
        assertEquals("3 more days for a 7-day floor run", f.title)
        assertEquals(today.plusDays(3), f.date)
        assertTrue(f.sub, f.sub.contains("(4,000 steps)"))
    }

    // ------------------------------------------------------------ U12

    private val today: LocalDate = LocalDate.of(2026, 12, 6)

    /** 60 made-up days: resting heart rate around 58, HRV around 45, sleep 7 h, steps 8,000, VO2 max on some days. */
    private fun calm(n: Int = 60, f: (Int, DayRec) -> DayRec = { _, r -> r }): List<DayRec> = (0 until n).map { k ->
        val d = today.minusDays((n - 1 - k).toLong())
        val w = (k % 5) - 2 // -2..2
        val start = d.minusDays(1).atTime(23, 0).toInstant(z)
        f(k, DayRec(d, steps = 8000 + 100 * w, rest = 58.0 + 0.5 * w, hrv = 45.0 + w, breath = 14.5 + 0.1 * w, spo2 = 96.0, skin = 0.0 + 0.05 * w,
            vo2 = if (k % 6 == 0) 42.0 else null, night = Sleep(start, start.plusSeconds(450 * 60L), 420 + 5 * w)))
    }

    private fun four(days: List<DayRec>, d: LocalDate = today, load: Load? = null, off: OffDay? = null, offFirst: OffDay? = null,
                     spikes: List<Spike>? = emptyList(), alert: Pair<String, Long>? = null, fitAge: Int? = null) =
        Ranks.four(FourIn(d, today, days.filter { !it.date.isAfter(d) }, emptySet(), fitAge, load, off, offFirst, spikes, alert, true, z))

    @Test fun heartAsUsualOneOffBothOffAndTooFew() {
        val a = four(calm())[0]
        assertEquals("heart", a.id)
        assertEquals("As usual", a.word)
        assertEquals(Tone.GOOD, a.tone)
        assertTrue(a.sentence, a.sentence.startsWith("Your heart is as usual: resting heart rate is inside your usual range and HRV is inside your usual range"))
        assertEquals("58 bpm · 45 ms · 7-day average", a.number) // 5.2 row 16 (P-16)
        // the last 7 days: resting heart rate 6 higher
        val one = four(calm { k, r -> if (k >= 53) r.copy(rest = 64.0) else r })[0]
        assertEquals(Tone.WATCH, one.tone)
        assertEquals("One off usual", one.word)
        assertTrue(one.sentence.contains("resting heart rate is above your usual"))
        val both = four(calm { k, r -> if (k >= 53) r.copy(rest = 64.0, hrv = 35.0) else r })[0]
        assertEquals(Tone.LOW, both.tone)
        assertEquals("Both off usual", both.word)
        // a lower resting heart rate is the better side
        val better = four(calm { k, r -> if (k >= 53) r.copy(rest = 54.0) else r })[0]
        assertEquals("Better than usual", better.word)
        val few = four(calm(12))[0]
        assertFalse(few.enough)
        assertEquals("Too few days", few.word)
        assertEquals(Tone.NEUTRAL, few.tone)
        assertTrue(few.sentence.startsWith("Too little to say yet"))
    }

    @Test fun fitRisingHoldingSlippingLoadAndTooFew() {
        val rising = four(calm { k, r -> r.copy(vo2 = if (k % 6 == 0) 40.0 + k * 0.05 else null) })[1]
        assertEquals("fit", rising.id)
        assertEquals("Rising", rising.word)
        assertEquals(Tone.GOOD, rising.tone)
        val holding = four(calm(), fitAge = 38)[1]
        assertEquals("Holding", holding.word)
        assertTrue(holding.sentence, holding.sentence.contains("Fitness age 38."))
        assertEquals("42.0 VO2 max", holding.number)
        val slipping = four(calm { k, r -> r.copy(vo2 = if (k % 6 == 0) 45.0 - k * 0.05 else null) })[1]
        assertEquals("Slipping", slipping.word)
        assertEquals(Tone.WATCH, slipping.tone)
        val load = four(calm(), load = Load(listOf(1, 2, 3, 4, 5), 700, 400, 1.75, "BUILDING FAST", 30))[1]
        assertEquals("Building fast", load.word)
        assertTrue(load.sentence.contains("Training load is building fast (1.75× your usual week)."))
        val noDir = four(calm(20))[1] // 4 readings only
        assertEquals("No direction yet", noDir.word)
        val none = four(calm { _, r -> r.copy(vo2 = null) })[1]
        assertFalse(none.enough)
        assertEquals("Too few readings", none.word)
    }

    @Test fun somethingOffEachStatus() {
        val nothing = four(calm())[2]
        assertEquals("off", nothing.id)
        assertEquals("Nothing off", nothing.word)
        assertEquals("0 signs", nothing.number)
        assertTrue(nothing.sentence.startsWith("Nothing stands out"))
        // breathing up two nights in a row (no better way: either side counts)
        val breath = four(calm { k, r -> if (k >= 58) r.copy(breath = 16.5) else r })[2]
        assertEquals("Worth a look", breath.word)
        assertTrue(breath.sentence, breath.sentence.contains("breathing above its usual two days in a row"))
        // one night only: not two in a row
        assertEquals("Nothing off", four(calm { k, r -> if (k == 59) r.copy(breath = 16.5) else r })[2].word)
        // HRV higher two days in a row is the better side: not off
        assertEquals("Nothing off", four(calm { k, r -> if (k >= 58) r.copy(hrv = 60.0) else r })[2].word)
        // an open spike today and an alert
        val t = today.atTime(14, 20).toInstant(z).toEpochMilli()
        val spiky = four(calm(), spikes = listOf(Spike(t, 70, 118, 'b')), alert = "high while still" to t)[2]
        assertEquals("Worth a look", spiky.word)
        assertEquals("2 signs", spiky.number)
        assertTrue(spiky.sentence, spiky.sentence.contains("1 unexplained heart rate spike today") && spiky.sentence.contains("a heart alert at 14:20 (high while still)"))
        // a named spike is explained
        assertEquals("Nothing off", four(calm(), spikes = listOf(Spike(t, 70, 118, 'b', mine = "Stairs")))[2].word)
        val off = four(calm(), off = OffDay(today, listOf("resting heart rate +7 bpm", "HRV −22 %")))[2]
        assertEquals("Off-day signs", off.word)
        assertEquals(Tone.LOW, off.tone)
        val first = four(calm(), offFirst = OffDay(today, listOf("resting heart rate +7 bpm")))[2]
        assertEquals("Worth a look", first.word)
        assertTrue(first.sentence.contains("night 1 of 2"))
        val few = four(calm(5))[2]
        assertFalse(few.enough)
    }

    @Test fun headingBetterWorseSteadyAndTooFew() {
        val steady = four(calm())[3]
        assertEquals("heading", steady.id)
        assertEquals("Steady", steady.word)
        assertEquals("All steady", steady.number)
        assertTrue(steady.sentence, steady.sentence.startsWith("Over the last 30 days steps, resting heart rate and sleep all held steady"))
        assertTrue(steady.sentence.contains("too few days for weight"))
        // steps climbing 100 a day: +2,900 over the window
        val better = four(calm { k, r -> r.copy(steps = 6000 + 100 * k) })[3]
        assertEquals("Better way", better.word)
        assertEquals(Tone.GOOD, better.tone)
        assertEquals("+2,900 steps a day", better.number)
        assertTrue(better.sentence.contains("your steps went up about 2,900 a day"))
        // resting heart rate climbing 0.1 a day: +2.9 bpm = the worse way
        val worse = four(calm { k, r -> r.copy(rest = 55.0 + 0.1 * k) })[3]
        assertEquals("Worse way", worse.word)
        // weight going down is said, not judged
        val weight = four(calm { k, r -> r.copy(weight = if (k % 7 == 0) 80.0 - 0.05 * k else null) })[3]
        assertEquals("Steady", weight.word)
        assertTrue(weight.sentence, weight.sentence.contains("weight went down about"))
        val few = four(calm(10))[3]
        assertFalse(few.enough)
        assertEquals("Too few days", few.word)
    }

    @Test fun aPastDayAnswersForThatDay() {
        val past = today.minusDays(3)
        val a = four(calm(), d = past)
        assertTrue(a.all { it.past != null && it.past!!.startsWith("For ") })
        assertTrue(a[2].past!!.contains("Heart alerts are kept for today only"))
        // an alert is never read for a past day
        val t = today.atTime(9, 0).toInstant(z).toEpochMilli()
        assertEquals("Nothing off", four(calm(), d = past, alert = "high while still" to t)[2].word)
        assertNull(four(calm())[0].past)
    }

    @Test fun rulesAndTextsArePlain() {
        assertEquals(setOf("heart", "fit", "off", "heading"), RanksText.RULES.keys)
        assertEquals(RanksText.RULES.keys, RanksText.FROM.keys)
        assertEquals(listOf("How is my heart?", "How fit am I?", "Is something off?", "Where am I heading?"), Ranks.QUESTIONS.map { it.second })
        val words = RanksText.RULES.values + RanksText.FROM.values + RanksText.PRIVACY + RanksText.NUMS.flatMap { listOf(it.not, it.weak) }
        for (t in words) {
            assertFalse(t, t.contains('!'))
            assertFalse(t, Regex("\\b(level|points|diagnos\\w*)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t))
        }
        assertEquals("What moved this month", RanksText.CARDS.keys.single())
        assertEquals(RanksText.CARDS.keys, RanksText.NO_SUM.keys)
    }
}

package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.7 fork R: the day table, N6 before and after, N7 sweet spots, V1 find days, V2 any two numbers, the files. Made-up values only. */
class ReadingTest {
    private val z = ZoneOffset.UTC
    private val d0: LocalDate = LocalDate.of(2026, 10, 1)

    private fun at(d: LocalDate, h: Int, m: Int = 0): Instant = d.atTime(h, m).atZone(z).toInstant()
    private fun ms(d: LocalDate, h: Int, m: Int = 0): Long = at(d, h, m).toEpochMilli()
    private fun table(days: List<DayRec>, today: LocalDate, habits: List<Pair<Long, String>> = emptyList(), bites: List<Long> = emptyList(), screen: Map<LocalDate, Int> = emptyMap()) =
        Reading.table(ReadIn(days, habits, bites, screen, z, today, emptyMap()))

    private fun rows(from: LocalDate, n: Int, f: (Int) -> Map<String, Double>): Map<LocalDate, Map<String, Double>> =
        (0 until n).associate { from.plusDays(it.toLong()) to f(it) }

    // ------------------------------------------------------------ the day table

    @Test fun bedtimeAcrossMidnightAndWakeTime() {
        val d = d0
        val days = listOf(
            DayRec(d, steps = 9000),
            DayRec(d.plusDays(1), night = Sleep(at(d.plusDays(1), 1, 0), at(d.plusDays(1), 8, 30), 420)),
            DayRec(d.plusDays(2), night = Sleep(at(d.plusDays(1), 23, 30), at(d.plusDays(2), 7, 15), 400)),
            DayRec(d.plusDays(3), night = Sleep(at(d.plusDays(3), 13, 0), at(d.plusDays(3), 15, 0), 100)),
        )
        val t = table(days, d.plusDays(10))
        assertEquals(780.0, t.v(d, "bed")!!, 1e-9)
        assertEquals("01:00", ReadNums.fmt("bed", 780.0))
        assertEquals(690.0, t.v(d.plusDays(1), "bed")!!, 1e-9)
        assertEquals("23:30", ReadNums.fmt("bed", 690.0))
        assertEquals(510.0, t.v(d.plusDays(1), "wake")!!, 1e-9)
        assertEquals(435.0, t.v(d.plusDays(2), "wake")!!, 1e-9)
        // a sleep that starts after noon the next day is not that evening's bedtime
        assertNull(t.v(d.plusDays(2), "bed"))
        // a later bedtime is a bigger number, across midnight too
        assertTrue(t.v(d, "bed")!! > t.v(d.plusDays(1), "bed")!!)
        assertEquals(7.0, t.v(d.plusDays(1), "sleep")!!, 1e-9)
    }

    @Test fun coffeesAndDrinksPerDayOnlyOnDaysWithTaps() {
        val d = d0
        val days = (0..2).map { DayRec(d.plusDays(it.toLong()), steps = 5000) }
        val habits = listOf(
            ms(d, 8) to "coffee", ms(d, 14) to "coffee", ms(d, 21) to "alcohol", ms(d, 23, 59) to "coffee",
            ms(d.plusDays(1), 9) to "water",
        )
        val t = table(days, d.plusDays(5), habits)
        assertEquals(3.0, t.v(d, "coffees")!!, 1e-9)
        assertEquals(1.0, t.v(d, "drinks")!!, 1e-9)
        assertEquals(0.0, t.v(d.plusDays(1), "coffees")!!, 1e-9)
        assertEquals(0.0, t.v(d.plusDays(1), "drinks")!!, 1e-9)
        // no tap at all that day = not known, never zero
        assertNull(t.v(d.plusDays(2), "coffees"))
    }

    @Test fun hoursFromLastBiteToSleepStart() {
        val d = d0
        val days = listOf(
            DayRec(d),
            DayRec(d.plusDays(1), steps = 1, night = Sleep(at(d, 23, 30), at(d.plusDays(1), 7, 0), 420)),
            DayRec(d.plusDays(2), steps = 1, night = Sleep(at(d.plusDays(1), 23, 0), at(d.plusDays(2), 7, 0), 420)),
            DayRec(d.plusDays(3), steps = 1, night = Sleep(at(d.plusDays(2), 22, 0), at(d.plusDays(3), 6, 0), 420)),
        )
        val bites = listOf(ms(d, 13), ms(d, 20), ms(d.plusDays(1), 9))
        val habits = listOf(ms(d.plusDays(2), 21, 30) to "late meal", ms(d.plusDays(2), 23) to "late meal")
        val t = table(days, d.plusDays(5), habits, bites)
        assertEquals(3.5, t.v(d, "lastBite")!!, 1e-9)
        // the only bite was 14 hours before sleep: nothing
        assertNull(t.v(d.plusDays(1), "lastBite"))
        // a late-meal tap counts; one after the sleep start does not
        assertEquals(0.5, t.v(d.plusDays(2), "lastBite")!!, 1e-9)
    }

    @Test fun todayKeepsOnlyCompleteNumbersAndScreenMinutes() {
        val d = d0
        val days = listOf(
            DayRec(d, steps = 8000),
            DayRec(d.plusDays(1), steps = 3000, rest = 55.0, night = Sleep(at(d, 23, 0), at(d.plusDays(1), 7, 0), 420, deep = 70)),
            DayRec(d.plusDays(2), steps = 4000),
        )
        val t = table(days, d.plusDays(1), habits = listOf(ms(d.plusDays(1), 8) to "coffee"), screen = mapOf(d to 200))
        assertEquals(200.0, t.v(d, "screen")!!, 1e-9)
        assertEquals(8000.0, t.v(d, "steps")!!, 1e-9)
        val today = d.plusDays(1)
        assertNull(t.v(today, "steps"))
        assertNull(t.v(today, "coffees"))
        assertEquals(55.0, t.v(today, "rest")!!, 1e-9)
        assertEquals(70.0, t.v(today, "deep")!!, 1e-9)
        assertEquals(420.0, t.v(today, "wake")!!, 1e-9)
        // a day after today is never in the table
        assertFalse(d.plusDays(2) in t.dates)
    }

    // ------------------------------------------------------------ N6 before and after

    private val mk = d0.plusDays(40)

    /** 30 days before: steps 8,000-8,800, deep 60/65/70; 30 days from the mark: steps 2,000 higher, deep 2 min higher. */
    private fun baRows(afterN: Int = 30): Map<LocalDate, Map<String, Double>> {
        val m = HashMap<LocalDate, Map<String, Double>>()
        m[mk.minusDays(31)] = mapOf("steps" to 50_000.0, "deep" to 300.0)
        for (i in 1..30) m[mk.minusDays(i.toLong())] = mapOf("steps" to 8000.0 + (i % 5) * 200, "deep" to 60.0 + (i % 3) * 5, "hrv" to 40.0)
        for (i in 0 until afterN) m[mk.plusDays(i.toLong())] = mapOf("steps" to 10_000.0 + (i % 5) * 200, "deep" to 62.0 + (i % 3) * 5) +
            (if (i < 9) mapOf("hrv" to 45.0) else emptyMap())
        m[mk.plusDays(30)] = mapOf("steps" to 0.0, "deep" to 0.0)
        return m
    }

    @Test fun beforeAndAfterWindowsSpreadUnitsAndOrder() {
        val t = DayTable(mk.plusDays(40), baRows(), emptyMap())
        val ba = Reading.beforeAfter(t, Mark(mk, "New mattress"))
        assertEquals(30, ba.afterDays)
        val steps = ba.shifts.first()
        assertEquals("steps", steps.key)
        assertEquals(8400.0, steps.before, 1e-9)
        assertEquals(10_400.0, steps.after, 1e-9)
        assertEquals(30, steps.nB)
        assertEquals(30, steps.nA)
        // usual spread before: the middle half 8,200 to 8,600 read as a spread (297) is under half a step of 1,000: 500
        assertEquals(500.0, steps.sd, 1e-9)
        assertEquals(4.0, steps.effect, 1e-9)
        assertEquals("Large", Reading.effectWord(steps.effect))
        assertEquals(true, steps.better)
        val deep = ba.shifts.first { it.key == "deep" }
        assertEquals(2.0, deep.diff, 1e-9)
        assertEquals(10.0 / 1.349, deep.sd, 1e-6)
        assertEquals("About the same", Reading.effectWord(deep.effect))
        assertNull(deep.better)
        // biggest change first
        assertEquals(ba.shifts.sortedByDescending { abs(it.effect) }.map { it.key }, ba.shifts.map { it.key })
        assertEquals("Moderate", Reading.effectWord(-0.7))
        assertEquals("1.3 of your usual spread", Reading.spreads(-1.3))
    }

    @Test fun aCountThatIsNearlyAlwaysZeroKeepsAFloor() {
        val r = HashMap<LocalDate, Map<String, Double>>()
        for (i in 1..30) r[mk.minusDays(i.toLong())] = mapOf("drinks" to if (i <= 2) 1.0 else 0.0)
        for (i in 0 until 30) r[mk.plusDays(i.toLong())] = mapOf("drinks" to if (i < 9) 1.0 else 0.0)
        val d = Reading.beforeAfter(DayTable(mk.plusDays(40), r, emptyMap()), Mark(mk, "New job")).shifts.single()
        assertEquals(0.5, d.sd, 1e-9)
        assertEquals((0.3 - 2.0 / 30) / 0.5, d.effect, 1e-9)
        assertNull(d.better)
    }

    @Test fun beforeAndAfterNeedsTenDaysEachSide() {
        val t = DayTable(mk.plusDays(40), baRows(), emptyMap())
        val ba = Reading.beforeAfter(t, Mark(mk, "New job"))
        assertNull(ba.shifts.firstOrNull { it.key == "hrv" })
        assertEquals(Triple("hrv", 30, 9), ba.thin.first { it.first == "hrv" })
    }

    @Test fun beforeAndAfterFillsDayByDay() {
        val filling = Reading.beforeAfter(DayTable(mk.plusDays(11), baRows(12), emptyMap()), Mark(mk, "Started the gym"))
        assertEquals(12, filling.afterDays)
        assertEquals(12, filling.shifts.first { it.key == "steps" }.nA)
        val early = Reading.beforeAfter(DayTable(mk.plusDays(8), baRows(9), emptyMap()), Mark(mk, "Started the gym"))
        assertEquals(9, early.afterDays)
        assertTrue(early.shifts.isEmpty())
        assertEquals(Triple("steps", 30, 9), early.thin.first { it.first == "steps" })
        assertEquals(0, Reading.beforeAfter(DayTable(mk.minusDays(1), baRows(0), emptyMap()), Mark(mk, "Later")).afterDays)
    }

    @Test fun beforeAndAfterLeavesTaggedDaysOut() {
        val r = baRows().toMutableMap()
        r[mk.minusDays(2)] = mapOf("steps" to 90_000.0, "deep" to 60.0)
        r[mk.plusDays(3)] = mapOf("steps" to 0.0, "deep" to 60.0)
        val tags = mapOf(mk.minusDays(2) to "sick", mk.plusDays(3) to "travel")
        val ba = Reading.beforeAfter(DayTable(mk.plusDays(40), r, tags), Mark(mk, "New mattress"))
        val s = ba.shifts.first { it.key == "steps" }
        assertEquals(29, s.nB)
        assertEquals(29, s.nA)
        assertTrue(s.before < 9000)
        assertTrue(s.after > 10_000)
        assertEquals(2, ba.tagged)
    }

    // ------------------------------------------------------------ N7 sweet spots

    @Test fun edgesRoundToStepsYouCanActOn() {
        val steps = Reading.edges((0 until 60).map { 2000.0 + it * 190 }, "steps")
        assertEquals(4, steps.size)
        assertTrue(steps.all { it % 1000 == 0.0 })
        assertEquals(steps.sorted(), steps)
        assertTrue(steps.all { it > 2000 && it <= 2000.0 + 59 * 190 })
        val r = java.util.Random(47)
        val bed = Reading.edges((0 until 40).map { 600.0 + r.nextInt(150) }, "bed")
        assertTrue(bed.isNotEmpty())
        assertTrue(bed.all { it % 30 == 0.0 })
        assertEquals(listOf(1.0, 2.0), Reading.edges(listOf(0.0, 0.0, 1.0, 2.0), "coffees"))
        assertTrue(Reading.edges(emptyList(), "steps").isEmpty())
        // all the same: no edge splits the days
        assertTrue(Reading.edges(List(20) { 5000.0 }, "steps").isEmpty())
    }

    @Test fun stepLabels() {
        assertEquals("under 4,000", Reading.stepLabel("steps", null, 4000.0))
        assertEquals("8,000 to 11,000", Reading.stepLabel("steps", 8000.0, 11_000.0))
        assertEquals("12,000 or more", Reading.stepLabel("steps", 12_000.0, null))
        assertEquals("22:30 to 23:00", Reading.stepLabel("bed", 630.0, 660.0))
        assertEquals("before 22:30", Reading.stepLabel("bed", null, 630.0))
        assertEquals("23:30 or later", Reading.stepLabel("bed", 690.0, null))
        assertEquals("0", Reading.stepLabel("coffees", null, 1.0))
        assertEquals("1", Reading.stepLabel("coffees", 1.0, 2.0))
        assertEquals("3 or more", Reading.stepLabel("coffees", 3.0, null))
    }

    /** [n] days; day i's cause from [cause], the next day's result from [res]. */
    private fun sweetTable(n: Int, causeKey: String, resKey: String, cause: (Int) -> Double, res: (Int, Double) -> Double, tags: Map<LocalDate, String> = emptyMap()): DayTable {
        val m = HashMap<LocalDate, MutableMap<String, Double>>()
        for (i in 0 until n) m.getOrPut(d0.plusDays(i.toLong())) { HashMap() }[causeKey] = cause(i)
        for (i in 0 until n) m.getOrPut(d0.plusDays(i.toLong() + 1)) { HashMap() }[resKey] = res(i, cause(i))
        return DayTable(d0.plusDays(n.toLong() + 5), m, tags)
    }

    @Test fun sweetSpotMarkedWhenTheTestPasses() {
        val r = java.util.Random(7)
        val c = listOf(3000.0, 6000.0, 9000.0, 9500.0, 12_000.0)
        val w = Reading.sweet(sweetTable(60, "steps", "hrv", { c[it % 5] }, { _, s -> (if (s in 8000.0..11_000.0) 70.0 else 50.0) + r.nextInt(5) }), "steps", "hrv")
        assertTrue(w.ready)
        assertEquals(60, w.days)
        val b = assertNotNullI(w.best)
        val st = w.steps[b]
        assertTrue((st.lo ?: 0.0) <= 9000.0 && (st.hi ?: Double.MAX_VALUE) > 9500.0)
        assertTrue(w.p!! < Reading.P)
        assertTrue(st.avg!! > 69)
        // step days add up to all the days
        assertEquals(60, w.steps.sumOf { it.n })
        assertTrue(Reading.sweetLine(w)!!.startsWith("HRV next morning is highest after "))
    }

    @Test fun noStepStandsOutWhenTheWelchTestFails() {
        val c = listOf(3000.0, 6000.0, 9000.0, 12_000.0)
        val w = Reading.sweet(sweetTable(40, "steps", "hrv", { c[it % 4] }, { _, _ -> 60.0 }), "steps", "hrv")
        assertTrue(w.ready)
        assertNotNull(w.candidate)
        assertNull(w.best)
        assertEquals(1.0, w.p!!, 1e-9)
        assertNull(Reading.sweetLine(w))
    }

    @Test fun stepUnderFiveDaysIsNeverMarked() {
        val r = java.util.Random(11)
        val cause = { i: Int -> if (i < 30) (i % 3).toDouble() else 3.0 }
        val w = Reading.sweet(sweetTable(34, "coffees", "hrv", cause, { _, c -> if (c >= 3) 120.0 else 50.0 + r.nextInt(4) }), "coffees", "hrv")
        val last = w.steps.last()
        assertEquals("3 or more", last.label)
        assertEquals(4, last.n)
        assertTrue(last.avg!! > 100)
        assertFalse(w.candidate == w.steps.lastIndex)
        assertFalse(w.best == w.steps.lastIndex)
    }

    @Test fun sweetReadsTheNextDayAndLeavesTaggedDaysOut() {
        val tags = mapOf(d0.plusDays(3) to "sick")
        val t = sweetTable(30, "steps", "deep", { 4000.0 + it * 300 }, { _, _ -> 60.0 }, tags)
        // day 2's result is on the tagged day 3, and day 3 itself is tagged
        assertEquals(28, Reading.sweet(t, "steps", "deep").days)
        // the result is read the next day: on the same day the cause has no partner
        val same = DayTable(d0.plusDays(40), rows(d0, 30) { mapOf("steps" to 5000.0 + it, "rest" to 55.0) }, emptyMap())
        assertEquals(29, Reading.sweet(same, "steps", "rest").days)
    }

    @Test fun bedtimeRuleInWords() {
        val r = java.util.Random(3)
        val beds = listOf(600.0, 630.0, 660.0, 690.0, 720.0)
        val w = Reading.sweet(sweetTable(40, "bed", "deep", { beds[it % 5] }, { _, b -> (if (b == 630.0) 90.0 else 60.0) + r.nextInt(5) }), "bed", "deep")
        assertEquals("Your deep sleep is highest when you go to bed 22:30 to 23:00 (8 nights)", Reading.sweetLine(w))
    }

    private fun <T> assertNotNullI(v: T?): T { assertNotNull(v); return v!! }

    // ------------------------------------------------------------ V1 find days

    /** 28 days from a Monday: sleep 5, 6, 7, 8 h in turn, steps 4,000 + 1,000 a day, resting 50 + day % 7; day 9 has no sleep. */
    private val mon: LocalDate = LocalDate.of(2026, 11, 2)
    private fun findTable(tags: Map<LocalDate, String> = emptyMap()) = DayTable(mon.plusDays(40), rows(mon, 28) { i ->
        mapOf("steps" to 4000.0 + i * 1000, "rest" to 50.0 + i % 7) + (if (i == 9) emptyMap() else mapOf("sleep" to 5.0 + i % 4))
    }, tags)

    @Test fun everyOperator() {
        assertEquals(DayOfWeek.MONDAY, mon.dayOfWeek)
        val t = findTable()
        val under = Reading.find(t, listOf(FRow("num", "sleep", Op.UNDER, 6.0)))
        assertEquals((0 until 28).filter { it % 4 == 0 }.map { mon.plusDays(it.toLong()) }.sortedDescending(), under.days)
        assertEquals(1, under.unknown)
        assertEquals(28 - 7 - 1, under.others)
        val over = Reading.find(t, listOf(FRow("num", "steps", Op.OVER, 10_000.0)))
        assertEquals(21, over.days.size)
        assertFalse(mon.plusDays(6) in over.days)
        // between takes both ends and either order
        val between = Reading.find(t, listOf(FRow("num", "sleep", Op.BETWEEN, 8.0, 6.0)))
        assertEquals((0 until 28).count { it != 9 && it % 4 != 0 }, between.days.size)
        assertEquals(20, Reading.find(t, listOf(FRow("weekday"))).days.size)
        assertEquals(8, Reading.find(t, listOf(FRow("weekend"))).days.size)
        assertTrue(Reading.find(t, listOf(FRow("weekend"))).days.all { it.dayOfWeek == DayOfWeek.SATURDAY || it.dayOfWeek == DayOfWeek.SUNDAY })
        assertEquals("sleep under 6\u00A0h", Reading.rowWords(FRow("num", "sleep", Op.UNDER, 6.0)))
        assertEquals("steps over 10,000", Reading.rowWords(FRow("num", "steps", Op.OVER, 10_000.0)))
        assertEquals("bedtime before 23:00", Reading.rowWords(FRow("num", "bed", Op.UNDER, 660.0)))
        assertEquals("sleep between 6\u00A0h and 8\u00A0h", Reading.rowWords(FRow("num", "sleep", Op.BETWEEN, 8.0, 6.0)))
        assertEquals("tagged travel", Reading.rowWords(FRow("tag", "travel")))
    }

    @Test fun rowsJoinedByAndAndTheOtherNumbers() {
        val t = findTable()
        val f = Reading.find(t, listOf(FRow("num", "sleep", Op.UNDER, 6.0), FRow("weekday")))
        val want = (0 until 28).filter { it % 4 == 0 && mon.plusDays(it.toLong()).dayOfWeek.value <= 5 }.map { mon.plusDays(it.toLong()) }
        assertEquals(want.sortedDescending(), f.days)
        // sleep is a row: not compared; steps and resting heart rate are
        assertNull(f.cmp.firstOrNull { it.key == "sleep" })
        val steps = f.cmp.first { it.key == "steps" }
        val off = (0 until 28).filter { it != 9 && mon.plusDays(it.toLong()) !in want }
        assertEquals(want.map { 4000.0 + (it.toEpochDay() - mon.toEpochDay()) * 1000 }.average(), steps.on, 1e-9)
        assertEquals(off.map { 4000.0 + it * 1000 }.average(), steps.off, 1e-9)
        assertEquals(steps.on - steps.off, steps.diff, 1e-9)
        assertEquals(want.size, steps.nOn)
        // biggest gap in its usual spread first; the spread never under half a step
        assertEquals(f.cmp.sortedByDescending { abs(it.effect) }, f.cmp)
        assertTrue(steps.sd >= 500.0)
        assertEquals(steps.diff / steps.sd, steps.effect, 1e-12)
    }

    @Test fun threeDayFloorAndTags() {
        val t = findTable(mapOf(mon.plusDays(4) to "travel", mon.plusDays(8) to "travel"))
        // two matching days only: every number hidden with its counts
        val two = Reading.find(t, listOf(FRow("num", "steps", Op.UNDER, 6000.0)))
        assertEquals(2, two.days.size)
        assertTrue(two.cmp.isEmpty())
        assertEquals(2, two.hidden.first { it.first == "rest" }.second)
        // tagged days are left out unless a row asks for a tag
        val all = Reading.find(t, listOf(FRow("num", "steps", Op.OVER, 0.0)))
        assertEquals(26, all.days.size)
        assertEquals(2, all.tagged)
        val tag = Reading.find(t, listOf(FRow("tag", "travel")))
        assertEquals(listOf(mon.plusDays(8), mon.plusDays(4)), tag.days)
        assertEquals(0, tag.tagged)
        assertEquals(26, tag.others)
        assertEquals(18_000.0, Reading.defaultValue(t, "steps"), 1e-9)
    }

    // ------------------------------------------------------------ V2 any two numbers

    @Test fun ranksAndSpearmanWithTies() {
        assertEquals(listOf(1.0, 2.5, 2.5, 4.0), Reading.ranks(listOf(10.0, 20.0, 20.0, 30.0)).toList())
        assertEquals(0.9486833, Reading.spearman(listOf(1.0, 2.0, 2.0, 3.0), listOf(1.0, 2.0, 3.0, 4.0))!!, 1e-6)
        val x = (1..10).map { it.toDouble() }
        assertEquals(1.0, Reading.spearman(x, x.map { it * it * it })!!, 1e-12)
        assertEquals(-1.0, Reading.spearman(x, x.map { -it })!!, 1e-12)
        assertNull(Reading.spearman(x, x.map { 5.0 }))
        assertNull(Reading.spearman(listOf(1.0, 2.0), listOf(1.0, 2.0)))
    }

    @Test fun pValueAndWords() {
        assertEquals(1.0, Reading.rhoP(0.0, 40), 1e-9)
        assertTrue(Reading.rhoP(0.5, 62) < 0.001)
        assertTrue(Reading.rhoP(0.2, 30) > 0.05)
        assertEquals("none", Reading.strength(0.05))
        assertEquals("weak", Reading.strength(0.1))
        assertEquals("weak", Reading.strength(-0.29))
        assertEquals("medium", Reading.strength(0.3))
        assertEquals("medium", Reading.strength(-0.49))
        assertEquals("strong", Reading.strength(0.5))
    }

    @Test fun lagsFindTheNextDayLink() {
        val r = java.util.Random(47)
        val steps = (0 until 60).map { 4000.0 + r.nextInt(9000) }
        val m = HashMap<LocalDate, MutableMap<String, Double>>()
        for (i in 0 until 60) m.getOrPut(d0.plusDays(i.toLong())) { HashMap() }["steps"] = steps[i]
        for (i in 0 until 60) m.getOrPut(d0.plusDays(i.toLong() + 1)) { HashMap() }["deep"] = 40 + steps[i] / 200 + r.nextInt(5)
        val w = Reading.two(DayTable(d0.plusDays(70), m, emptyMap()), "steps", "deep")
        assertEquals(3, w.fits.size)
        val b = assertNotNullI(w.best)
        assertEquals(1, b.lag)
        assertTrue(b.rho!! > 0.9)
        assertEquals("strong", Reading.strength(b.rho!!))
        assertTrue(Reading.twoLine(w, b).startsWith("On days with more steps, your deep sleep the next day was higher: a strong link over "))
        // the pairs keep the first number's day
        assertEquals(steps[0], w.pairs.getValue(1).first { it.first == d0 }.second, 1e-9)
    }

    @Test fun nothingUnderTwentyPairs() {
        val t19 = DayTable(d0.plusDays(40), rows(d0, 19) { mapOf("steps" to 1000.0 * it, "deep" to 50.0 + it) }, emptyMap())
        val w19 = Reading.two(t19, "steps", "deep")
        assertTrue(w19.fits.all { it.rho == null && !it.pass })
        assertNull(w19.best)
        assertEquals(0, w19.tested)
        assertEquals(19, w19.most)
        val t20 = DayTable(d0.plusDays(40), rows(d0, 20) { mapOf("steps" to 1000.0 * it, "deep" to 50.0 + it) }, emptyMap())
        val w20 = Reading.two(t20, "steps", "deep")
        assertNotNull(w20.fits[0].rho)
        assertNull(w20.fits[1].rho)
        assertEquals(1, w20.tested)
        assertEquals(0, w20.best!!.lag)
    }

    @Test fun benjaminiHochbergOverTheLags() {
        val r = java.util.Random(5)
        val m = rows(d0, 45) { mapOf("steps" to 3000.0 + r.nextInt(8000), "rest" to 50.0 + r.nextInt(10)) }
        val w = Reading.two(DayTable(d0.plusDays(50), m, emptyMap()), "steps", "rest")
        val tested = w.fits.filter { it.rho != null }
        assertEquals(3, tested.size)
        val ok = Chance.bh(tested.map { it.p!! }, Chance.Q)
        tested.forEachIndexed { i, f -> assertEquals(ok[i], f.pass) }
        // one lag at p = 0.05 would pass alone but not as the best of three
        assertFalse(Chance.bh(listOf(0.05, 0.5, 0.6), Chance.Q).any { it })
        assertTrue(Chance.bh(listOf(0.03, 0.5, 0.6), Chance.Q)[0])
    }

    @Test fun twoLineInWords() {
        val f = Reading.LagFit(0, 0.4, 62, 0.001, true)
        assertEquals(
            "On days with more steps, your deep sleep the same day was higher: a medium link over 62 days.",
            Reading.twoLine(Reading.Two("steps", "deep", listOf(f), f, emptyMap()), f),
        )
        val g = Reading.LagFit(1, -0.6, 40, 0.0001, true)
        assertEquals(
            "On days with more coffees, your bedtime the next day was earlier: a strong link over 40 days.",
            Reading.twoLine(Reading.Two("coffees", "bed", listOf(g), g, emptyMap()), g),
        )
    }

    // ------------------------------------------------------------ the files and screen minutes

    @Test fun filesRoundTrip() {
        assertEquals("New job there", ReadStore.clean("New, job;\nthere"))
        assertEquals(40, ReadStore.clean("x".repeat(60)).length)
        val marks = listOf(Mark(d0, "New mattress"), Mark(d0.plusDays(5), "Started the gym"))
        assertEquals(marks, ReadStore.marks(ReadStore.marksText(marks.reversed())))
        assertEquals(listOf(Mark(d0, "Fine")), ReadStore.marks("bad line\n2026-13-01,No\n${d0},Fine\n${d0},\n"))
        val rows = listOf(FRow("num", "sleep", Op.UNDER, 6.0, 6.0), FRow("num", "steps", Op.BETWEEN, 8000.0, 11_000.0), FRow("weekday"), FRow("weekend"), FRow("tag", "sick"))
        assertEquals(rows, ReadStore.rows(ReadStore.rowsText(rows)))
        assertTrue(ReadStore.rows("num;nothing;UNDER;3\ntag;unknown\nnum;steps;SIDEWAYS;3\n").isEmpty())
        val screen = mapOf(d0 to 200, d0.plusDays(1) to 0)
        assertEquals(screen, ReadStore.screen(ReadStore.screenText(screen)))
        assertTrue(ReadStore.screen("${d0},2000\n${d0},-1\nnot,a\n").isEmpty())
    }

    @Test fun screenMinutesSplitAtMidnight() {
        val spans = listOf(ms(d0, 23) to ms(d0.plusDays(1), 1), ms(d0.plusDays(1), 10) to ms(d0.plusDays(1), 10, 30))
        val m = Reading.screenByDay(spans, z, ms(d0, 0), d0.plusDays(3))
        assertEquals(mapOf(d0 to 60, d0.plusDays(1) to 90, d0.plusDays(2) to 0), m)
        // events from midday on: that day is not whole, so it starts the next day
        assertEquals(listOf(d0.plusDays(1), d0.plusDays(2)), Reading.screenByDay(spans, z, ms(d0, 12), d0.plusDays(3)).keys.toList())
    }
}

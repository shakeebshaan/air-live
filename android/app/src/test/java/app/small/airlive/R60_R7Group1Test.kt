package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.LocalDate

/*
 * Critic round 7, group 1: the blocker C-151 on the path no earlier test ran (the store path of the phone's steps from a
 * cold start, before the insights exist), its one-time clean-up, and the page sample's round-6 gaps (C-120). Made-up
 * numbers, no real readings.
 */
class R60_R7Group1Test {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val zone = sampleClock.zone
    private val today: LocalDate = EdgeSample.today

    /** A day the band covered with 8,600 (it charged during a walk) while the phone counted 9,312 from midnight to midnight. */
    private val x: LocalDate = today.minusDays(5)
    private val pinned = RedSample.full.let { f -> f.copy(out = f.out.copy(prefs = f.out.prefs + (PriceKeys.U6_PIN_STEPS to "9000@2026-01-01"))) }
    private val samples = listOf(CounterSample(DayClock.startMs(x, zone), 100_000), CounterSample(DayClock.startMs(x.plusDays(1), zone), 109_312))

    /** The store as the phone holds it: the sample's band days, day [x] at 8,600 band steps. */
    private fun store(name: String): Archive = Archive(tmp.newFolder(name)).also { a ->
        a.load()
        Sample31.days.forEach { a.put(if (it.date == x) it.copy(steps = 8_600) else it) }
    }

    /** The pages' state once the insights are worked out from the store, as the Engine does (EdgeSample's way). */
    private fun pagesState(a: Archive, w: Map<LocalDate, DaySteps>): UiState {
        val f = pinned
        val pre = f.copy(phoneDays = w)
        val ins = Insights.compute(
            InsIn(
                a.days(), Sample31.mins, Sample.now, zone, Zones(35, 58), 480, f.history!!.workouts, Sample3.recoveries, f.history!!.trends,
                f.history!!.steps!!.toInt(), f.history!!.stepsNewest, LocalDate.of(2026, 10, 1), goal = stepGoal(pre), goalOf = stepGoalOf(pre),
                phone = w.mapNotNull { (d, v) -> v.total?.let { d to it } }.toMap(),
            ),
        ).copy(readiness = f.ins!!.readiness)
        return pre.copy(ins = ins)
    }

    private val shown = listOf("move" to (0 to emptyList<String>()), "records" to (0 to listOf("records")), "steps" to (0 to listOf("steps")))

    // ---------------------------------------------------------------- C-151

    @Test
    fun c151AColdStartKeepsABandDayTheBands() {
        val now = Sample.now.toEpochMilli()
        // warm: the insights already hold the store's year
        val warm = store("warm")
        val warmW = PhoneDaysStore.window(pinned.copy(ins = pinned.ins!!.copy(year = warm.days())), warm, samples, today, zone, now)
        PhoneDaysStore.keep(warm, warmW, today)
        // cold: the process was killed overnight; opening runs the store path before the insights are worked out
        val cold = store("cold")
        val coldS = pinned.copy(ins = null)
        assertNull("a cold start has no insights yet", coldS.insight)
        val coldW = PhoneDaysStore.window(coldS, cold, samples, today, zone, now)
        PhoneDaysStore.keep(cold, coldW, today)
        assertEquals("the band covered the day: the band's alone", 8_600, coldW.getValue(x).total)
        assertNull("nothing is kept for a band day", cold.day(x)!!.merged)
        assertEquals(8_600, cold.day(x)!!.stepsAll)
        // the pages read the same after a cold start as after a warm one, and the day stays missed against 9,000
        val warmSt = pagesState(warm, warmW)
        val coldSt = pagesState(cold, coldW)
        assertEquals(9_000, stepGoalOf(coldSt)(x))
        val by = GoalDays.steps(coldSt, coldSt.ins!!.year, null, zone)
        assertEquals(8_600, by[x])
        assertFalse("8,600 against a 9,000 goal is missed", GoalDays.met(by[x], 9_000))
        val r = Insights.records(coldSt.ins!!.year, today, goal = 9_000, phone = emptyMap(), goalOf = stepGoalOf(coldSt))!!
        assertFalse("the run does not reach back over the missed day", r.current > 5)
        for ((name, at) in shown) {
            val w = paparazzi.shownOf("c151warm_$name", warmSt, at.first, at.second)
            val c = paparazzi.shownOf("c151cold_$name", coldSt, at.first, at.second)
            assertEquals("$name reads the same after a cold start", w, c)
        }
    }

    @Test
    fun c151BTheFirstLoadClearsTheTotalsKeptOnBandDays() {
        val dir = tmp.newFolder("upgrade")
        // days.csv as 6.0.0 (vc40, 49053481) left it: a cold start kept the phone's whole-day count on a band day
        val band = DayRec(x, steps = 8_600, merged = 9_312)
        val phoneOnly = DayRec(x.minusDays(1), merged = 10_600)
        val plain = DayRec(x.minusDays(2), steps = 9_500)
        File(dir, "days.csv").writeText(DayRec.HEADER + "\n" + listOf(band, phoneOnly, plain).joinToString("") { it.line() + "\n" })
        val a = Archive(dir)
        a.load()
        assertNull("the band day's kept total is cleared", a.day(x)!!.merged)
        assertEquals(8_600, a.day(x)!!.stepsAll)
        assertEquals("a phone-only day keeps its total", 10_600, a.day(x.minusDays(1))!!.stepsAll)
        assertEquals(9_500, a.day(x.minusDays(2))!!.stepsAll)
        // saved at once: the file the backup copies holds the corrected line
        val saved = File(dir, "days.csv").readLines().drop(1).mapNotNull(DayRec::parse).associateBy { it.date }
        assertEquals(DayRec(x, steps = 8_600), saved[x])
        assertEquals(10_600, saved.getValue(x.minusDays(1)).merged)
        // once: a second load finds nothing to do and leaves the file as it is (no save, nothing noted beside it)
        val bytes = File(dir, "days.csv").readBytes().toList()
        Archive(dir).also { it.load() }
        assertEquals(bytes, File(dir, "days.csv").readBytes().toList())
        assertEquals(listOf("days.csv"), dir.list()!!.sorted())
        // a store that cannot be read is never written: nothing to clean, nothing saved
        val sealed = tmp.newFolder("unreadable")
        File(sealed, "days.csv").writeBytes(byteArrayOf(-1, 65, 90, 49, 1, 47))
        Archive(sealed).also { it.load() }
        assertEquals(listOf("days.csv"), sealed.list()!!.sorted())
        // an older backup restored later: its band days come in without the kept total
        val c = Archive(tmp.newFolder("restore"))
        c.load()
        assertEquals(1, c.addMissing(listOf(band)))
        assertNull(c.day(x)!!.merged)
        // and the store path never writes one on a band day, clearing one it finds
        val d = Archive(tmp.newFolder("keep"))
        d.load()
        d.put(band)
        assertEquals(1, d.keepMerged(mapOf(x to DaySteps(x, band = null, phone = 9_312, phoneFrom = DayClock.startMs(x, zone))), today))
        assertNull(d.day(x)!!.merged)
    }

    // ---------------------------------------------------------------- C-120: an after-midnight night and the 04:00 day end on the pages

    /**
     * The full sample with last night after midnight, their pattern: lights out 05:00 (stages and all moved with it), up
     * about 13:00; the insights worked out again at [now] as the Engine does.
     */
    private fun lateNight(now: java.time.Instant = Sample.now): UiState {
        val f = RedSample.full
        val h = f.history!!
        val sh = Duration.between(h.sleepStart!!, today.atTime(5, 0).atZone(zone).toInstant())
        fun Sleep.moved() = copy(start = start.plus(sh), end = end.plus(sh))
        val hist = h.copy(
            sleepStart = h.sleepStart!!.plus(sh), sleepEnd = h.sleepEnd!!.plus(sh),
            stages = h.stages.map { it.copy(start = it.start.plus(sh), end = it.end.plus(sh)) },
            sleeps = h.sleeps.map { if (it.end == h.sleepEnd) it.moved() else it },
        )
        val days = Sample31.days.map { if (it.date == today && it.night != null) it.copy(night = it.night!!.moved()) else it }
        val ins = Insights.compute(
            InsIn(
                days, Sample31.mins, now, zone, Zones(35, 58), 480, h.workouts, Sample3.recoveries, h.trends,
                h.steps!!.toInt(), h.stepsNewest, LocalDate.of(2026, 10, 1), goal = stepGoal(f), goalOf = stepGoalOf(f),
            ),
        )
        return f.copy(history = hist, ins = ins)
    }

    private fun page(p: List<String>, want: String, name: String) = assertTrue("$name: \"$want\" not in ${p.joinToString(" | ").take(700)}", p.any { it.contains(want) })

    @Test
    fun c120AfterMidnightNightPagesAgree() = EdgeSample.atDayEnd {
        val st = lateNight()
        val asleep = Fmt.dur(st.history!!.sleepMin!!)
        val p = listOf("sleep" to (3 to emptyList()), "night" to (3 to listOf("night")), "sleepNumber" to (3 to listOf("number:sleep")), "debt" to (3 to listOf("debt")))
            .associate { (n, at) -> n to paparazzi.shownOf("c120late_$n", st, at.first, at.second) }
        for (n in listOf("sleep", "night")) page(p.getValue(n), asleep, n)
        page(p.getValue("night"), "05:00", "night")
        assertFalse("the night is never a future night", p.getValue("night").any { it.contains("Mon", true) && it.contains("night", true) })
    }

    @Test
    fun c120BeforeTheDayEndTheDayIsStillYesterdays() = EdgeSample.atDayEnd {
        // Mon 02:30 with a 04:00 day end: the day you live is still Sun 6 Dec, on every page
        val late = Sample.now.plus(Duration.ofHours(7))
        val clock = Clock.fixed(late, zone)
        assertEquals(today, DayClock.dayOf(late, zone))
        val at1930 = lateNight()
        val at0230 = lateNight(late)
        assertEquals(today, at0230.ins!!.today)
        for ((n, at) in listOf("move" to (0 to emptyList<String>()), "week" to (4 to emptyList()), "sleep" to (3 to emptyList()), "steps" to (0 to listOf("steps")))) {
            val a = paparazzi.shownOf("c120eve_$n", at1930, at.first, at.second)
            val b = paparazzi.shownOf("c120night_$n", at0230, at.first, at.second, clock)
            if (n == "move") assertEquals("MOVE's steps", after(a, "STEPS"), after(b, "STEPS"))
            if (n == "steps") assertEquals("Steps today", after(a, "TODAY"), after(b, "TODAY"))
            if (n == "sleep") page(b, Fmt.dur(at0230.history!!.sleepMin!!), "sleep at 02:30")
            if (n == "week") assertEquals("WEEK's span", a.take(4), b.take(4))
        }
    }

    private fun after(p: List<String>, label: String): String = p[p.indexOfFirst { it.equals(label, true) }.also { assertTrue("$label missing", it >= 0) } + 1]
}

package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/*
 * Critic round 7, fork H: heart numbers. P-108 one usual recovery drop (HEART, the Recovery page, the Heart graph); P-109 +
 * C-127 one heart dip for last night (Last night, the sleep score, the Heart graph), its waking average leaving the day
 * before's own sleep out; C-156 the HRV range is the 30 days before the 7 nights it judges; C-155 an older night's HRV is
 * never last night's. Made-up numbers, no real readings.
 */
class R60_R7HTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val today: LocalDate = LocalDate.of(2026, 12, 18)

    private fun at(d: LocalDate, h: Int, m: Int = 0): Instant = LocalDateTime.of(d, LocalTime.of(h, m)).atZone(zone).toInstant()

    // ---------------------------------------------------------------- P-108

    @Test fun p108TheUsualDropCarriesItsSign() {
        val d = today
        val ws = (1..3).map { k ->
            val end = at(d.minusDays(k.toLong()), 18, 40)
            WorkoutIns(Workout("running", "Evening run", end.minusSeconds(2400), end), null, 18 + k, null)
        } + WorkoutIns(Workout("running", "Evening run", at(d, 18), at(d, 18, 40)), null, 19, null)
        val r = HeartFacts.recovery(HeartFacts.drops(emptyList(), ws), Instant.MAX, zone)!!
        assertEquals(20, r.usual) // the middle of 19, 20, 21
        val w = HeartFacts.recoveryWords(r, d, zone)
        assertTrue(w, w.endsWith(" · usual \u221220"))
        assertTrue("never signed twice", signedUsual(w) == w)
    }

    // ---------------------------------------------------------------- P-109 + C-127

    /**
     * The after-midnight pattern on both days: the day before asleep 05:00-13:30 at 56 and a nap 16:00-17:00 at 50, awake
     * otherwise at 74; the night judged 05:00-13:30 with its lowest stretch at 58, read at 14:00.
     */
    private val before = today.minusDays(1)
    private val hrBefore = IntArray(1440) { m ->
        when {
            m < 5 * 60 -> 70
            m < 13 * 60 + 30 -> 56
            m in 16 * 60 until 17 * 60 -> 50
            else -> 74
        }
    }
    private val hrToday = IntArray(1440) { m ->
        when {
            m < 5 * 60 -> 74
            m < 13 * 60 + 30 -> 58
            m < 14 * 60 -> 82
            else -> 0
        }
    }
    private val lateDays: List<DayRec> = (10 downTo 2).map { DayRec(today.minusDays(it.toLong()), steps = 9_000, rest = 58.0, hrAvg = 70) } +
        DayRec(before, night = Sleep(at(before, 5), at(before, 13, 30), 480), naps = listOf(Sleep(at(before, 16), at(before, 17), 55)), rest = 57.0, hrAvg = 66) +
        DayRec(today, night = Sleep(at(today, 5), at(today, 13, 30), 480, 90, 250, 110, 30), rest = 56.0)

    private fun lateCore(): Insights.Core {
        val mins = mapOf(before to Minutes(before, hrBefore, IntArray(1440)), today to Minutes(today, hrToday, IntArray(1440)))
        return Insights.core(InsIn(lateDays, mins, at(today, 14), zone, Zones(35, 58), end = 0, tags = emptyMap()), lateDays)
    }

    @Test fun c127TheWakingAverageLeavesTheDayBeforesOwnSleepOut() {
        val core = lateCore()
        val c = core.nightCurve!!
        assertEquals("08:00-22:00 of the day before, its own sleep to 13:30 and the nap left out", 74, c.dayAvg)
        assertEquals(today.minusDays(1), c.avgOn)
        assertEquals(58, c.low)
        // the sleep score's HEART DIP reads the same dip: 1 - 58 / 74 = 22 %, full marks (15 % and more)
        val part = core.sleepScore!!.parts.first { it.name == "HEART DIP" }
        assertEquals("22 % below the day", part.text)
        assertEquals(10, part.points)
        assertEquals(0.2162, Insights.dipOf(c)!!, 1e-4)
    }

    @Test fun p109TheGraphsNightDipIsTheOneFunctionOnItsOwnDays() {
        // the Heart graph's days and lanes over the same minutes: its Night dip is THE dip (the night that ended on the
        // day against the waking hours of the day before), never the day's sleeping average against its own waking one
        fun hd(d: LocalDate, hr: IntArray) = HeartDay(d, d.atStartOfDay(zone).toInstant().toEpochMilli(), hr, hr, hr, ByteArray(1440), null, 1440, emptyList())
        val days = mapOf(before to hd(before, hrBefore), today to hd(today, hrToday))
        val recs = lateDays.associateBy { it.date }
        val src = object : LaneSource {
            override fun lanes(d: LocalDate): DayLanes? = recs[d]?.let { DayLanes(d, d.atStartOfDay(zone).toInstant().toEpochMilli(), 1440, rec = it) }
        }
        val g = HrDataLoad.nightDip(today, zone, { days[it] }, src)!!
        val c = lateCore().nightCurve!!
        assertEquals(c.dayAvg, g.dayAvg)
        assertEquals(c.low, g.low)
        assertEquals(c.avgOn, g.avgOn)
        assertEquals(22, HrDataLoad.dipPct(g))
        assertEquals(22, HrDataLoad.dipPct(c))
        // the day's numbers carry that dip as given, never their own sleeping-against-waking figure
        val n = DayNumbers.of(hrToday, 14 * 60, days.getValue(today).startMs, { m -> m in 5 * 60 until 13 * 60 + 30 }, 56, HrDataLoad.dipPct(g))
        assertEquals(22, n.dip)
        assertNull("no night ended on that day: no dip", HrDataLoad.nightDip(before.minusDays(1), zone, { days[it] }, src))
    }

    // ---------------------------------------------------------------- P-108

    @Test fun p108TheGraphsWorkoutUsualIsHeartsMedianAndCount() {
        val d = today
        val ws = (1..5).map { k ->
            val end = at(d.minusDays(k.toLong()), 18, 40)
            WorkoutIns(Workout("running", "Evening run", end.minusSeconds(2400), end), null, 18 + k, null)
        } + WorkoutIns(Workout("running", "Evening run", at(d, 18), at(d, 18, 40)), null, 19, null)
        // recovery tests are their own kind: never in a workout's usual
        val tests = (1..3).map { RecoveryResult(at(d.minusDays(it.toLong()), 9).epochSecond, 170, 25, 40, false) }
        val st = UiState(recoveries = tests, ins = Ins(today, workouts = Workouts(ws, emptyMap())))
        val heart = HeartFacts.recovery(st, d, zone)!!
        val graph = HeartFacts.workoutRecovery(st, d, zone, open = true)!!
        assertEquals("Evening run", heart.newest.workout)
        assertEquals(21, heart.usual) // the middle of 19 to 23
        assertEquals(heart.usual, graph.usual)
        assertEquals(heart.n, graph.n)
        assertEquals(heart.before, graph.before)
        assertEquals(5, graph.before.size)
        // a past day on the graph: the usual as it stood that day (its own newest workout's)
        val past = HeartFacts.workoutRecovery(st, d.minusDays(1), zone, open = false)!!
        assertEquals(at(d.minusDays(1), 18, 40), past.newest.at)
        assertEquals(4, past.n)
    }

    // ---------------------------------------------------------------- C-155

    @Test fun c155ABandRowStandsForANightOnlyWhenItIsThatNights() {
        val night = Sleep(at(before, 23), at(today, 7), 440)
        assertTrue(HeartFacts.ofNight(at(today, 7), today, night, zone))
        assertTrue("a row stamped inside the night", HeartFacts.ofNight(at(before, 23, 30), today, night, zone))
        assertFalse("the night before's row", HeartFacts.ofNight(at(before, 6), today, night, zone))
        assertFalse("an undated value is never a night's", HeartFacts.ofNight(null, today, night, zone))
        assertNull(HeartFacts.onNight(44.0, at(before, 6), today, night, zone))
        assertEquals(44.0, HeartFacts.onNight(44.0, at(today, 6), today, night, zone)!!, 0.0)
    }

    // ---------------------------------------------------------------- C-156

    /** 14 nights: 7 at 44 to 46, then 7 at 40 (a clear drop). */
    private val fourteen: List<DayRec> = (13 downTo 0).map { k ->
        val d = today.minusDays(k.toLong())
        DayRec(d, hrv = if (k <= 6) 40.0 else listOf(44.0, 45.0, 46.0, 44.5, 45.5, 46.0, 45.0)[k - 7])
    }

    @Test fun c156TheRangeIsTheThirtyDaysBeforeTheSevenNights() {
        val hs = Insights.hrvStatus(fourteen, today)!!
        val want = Stats.norm(listOf(44.0, 45.0, 46.0, 44.5, 45.5, 46.0, 45.0), YourUsual.MIN)!!
        assertEquals("only the 7 nights before the 7 it judges", 7, hs.norm.n)
        assertEquals(want.lo, hs.norm.lo, 1e-9)
        assertEquals(want.hi, hs.norm.hi, 1e-9)
        assertEquals("BELOW YOUR RANGE", hs.label)
        // the worked-out insights read the same window
        val ins = Insights.compute(InsIn(fourteen, emptyMap(), at(today, 12), zone, null, end = 0, tags = emptyMap()))
        assertEquals(7, ins.hrvStatus!!.norm.n)
        assertEquals(want.lo, ins.hrvStatus!!.norm.lo, 1e-9)
        assertEquals("BELOW YOUR RANGE", ins.hrvStatus!!.label)
    }

    @Test fun c156SixNightsBeforeTheSevenAreNoRangeYet() {
        assertNull("6 nights before the 7: under the 7 the range needs", Insights.hrvStatus(fourteen.drop(1), today))
        assertNotNull(Insights.hrvStatus(fourteen, today))
    }
}

/** Round 7 fork H: the pages that show one quantity, built as the app builds them, print it the same. */
class R60_R7HPagesTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun sp(s: String) = s.replace('\u202F', ' ').replace('\u00A0', ' ')

    @Test fun p108OneUsualDropOnHeartTheRecoveryPageAndTheGraph() {
        val st = RedSample.full
        val zone = sampleClock.zone
        val today = DayClock.today(sampleClock)
        val r = HeartFacts.recovery(st, today, zone)!!
        assertNotNull("the sample's newest drop is a workout's", r.newest.workout)
        val u = Fmt.change(-r.usual!!.toDouble()) // "−20"
        val heart = paparazzi.shownOf("r7h-heart", st, 1, emptyList())
        val rec = paparazzi.shownOf("r7h-recovery", st, 1, listOf("recovery"))
        val graph = paparazzi.shownOf("r7h-heartgraph", st, 1, listOf("heartgraph"))
        assertTrue("HEART: " + heart.joinToString(" | ").take(1500), heart.any { it.endsWith(" · usual $u") })
        assertTrue("Recovery page: " + rec.joinToString(" | "), rec.any { it.endsWith(" · usual $u") })
        val i = graph.indexOf("Usual after a workout")
        assertTrue("graph: " + graph.joinToString(" | ").take(3000), i >= 0)
        assertEquals("the graph's 2-minute usual is HEART's", u, graph[i + 3])
        assertTrue(graph[i + 1], graph[i + 1].startsWith("${r.n} workouts in the 30 days before"))
    }

    @Test fun p109OneDipForLastNightOnLastNightTheScoreAndTheGraph() {
        val st = RedSample.full
        val c = st.insight!!.night!!
        val pct = sp(Fmt.pct((1 - c.low.toDouble() / c.dayAvg!!) * 100)) // "30 %"
        val night = paparazzi.shownOf("r7h-night", st, 3, listOf("night")).map(::sp)
        val score = paparazzi.shownOf("r7h-score", st, 3, listOf("score")).map(::sp)
        val graph = paparazzi.shownOf("r7h-heartgraph-dip", st, 1, listOf("heartgraph")).map(::sp)
        assertTrue("Last night: " + night.joinToString(" | ").take(2500), night.any { it.startsWith("$pct under your waking average") })
        assertTrue("Sleep score: " + score.joinToString(" | ").take(2500), score.any { it == "$pct lower than in the day" })
        val i = graph.indexOf("Night dip")
        assertTrue(i >= 0)
        val v = graph.drop(i + 1).first { Regex("^(\\d+ %|–)$").matches(it) }
        assertEquals("the graph's Night dip is last night's dip: " + graph.drop(i).take(5), pct, v)
        assertTrue("never today's waking average: " + graph.drop(i).take(5), graph[i + 1].contains(Fmt.weekday(c.avgOn!!)))
    }

    @Test fun c155AnOlderHrvReadIsNeverLastNights() {
        // last night synced without an HRV row; the band's newest HRV row (44 ms) is an older night's, undated here
        val f = RedSample.full
        val today = DayClock.today(sampleClock)
        val ins = f.ins!!
        val st = f.copy(ins = ins.copy(year = ins.year.map { if (it.date == today) it.copy(hrv = null) else it }), history = f.history!!.copy(hrvMs = 44.0))
        val night = paparazzi.shownOf("r7h-night-hrv", st, 3, listOf("night"))
        val i = night.indexOf("Heart rate variability")
        assertTrue(i >= 0)
        assertTrue("Last night's HRV row: " + night.drop(i).take(4), night[i + 1] == "no reading this night")
        assertTrue(night.drop(i).take(4).none { it == "44 ms" })
    }
}

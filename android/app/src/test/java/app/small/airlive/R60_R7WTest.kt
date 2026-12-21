package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.roundToInt

/*
 * Critic round 7, fork W: the week and steps numbers read one way. C-157 (the week catch-up counts the steps MOVE and
 * WEEK count), C-158 (MOVE eases its goal on the call HEART shows), C-169 (the week story's resting and HRV rows are
 * WEEK's 7 days, each % from the shown values), C-154 (a day with no night stores no sleep score), P-106 part 4 (Records
 * names which count it is) and C-137 (a pin kept from before round 6 gets the day it is first seen). Made-up numbers,
 * no real readings.
 */
class R60_R7WTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val utc = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 3, 18)

    private fun night(d: LocalDate, asleep: Int = 450): Sleep =
        Sleep(d.minusDays(1).atTime(23, 0).toInstant(utc), d.atTime(7, 0).toInstant(utc), asleep, 80, 250, 100, 20)

    // ---------------------------------------------------------------- C-157

    @Test fun c157ThePhoneOnlyDayCountsInTheWeekCatchUp() {
        val thu = day.minusDays(1)
        // a day the band kept no steps for; the phone carried it (the kept band + phone total, DayRec.merged)
        val both = DayRec(day.minusDays(2), steps = 9_000, merged = 9_800)
        val v = CatchMath.values(CatchKind.STEPS, listOf(DayRec(thu, merged = 10_600), both), emptyMap(), false)
        assertEquals(10_600.0, v[thu]!!, 0.0)
        // a day with both: the one rule every steps count reads (DayRec.stepsAll), never a rule of its own
        assertEquals(both.stepsAll!!.toDouble(), v[both.date]!!, 0.0)
        assertEquals(10_600.0, CatchMath.values(CatchKind.STEPS, listOf(DayRec(thu, merged = 10_600, wear = 600)), emptyMap(), true)[thu]!!, 0.0)
    }

    /**
     * The edge week (EdgeSample: Mon 30 Nov to Sun 6 Dec, a phone-only Thursday, the phone's steps on top of the band's
     * today): the catch-up's "so far" is the sum of the days as MOVE and WEEK count them (GoalDays.steps), on the page too.
     */
    @Test fun c157TheWeekCatchUpSoFarIsMovesAndWeeksCount() = EdgeSample.atDayEnd {
        val st = EdgeSample.state
        val zone = sampleClock.zone
        val today = EdgeSample.today
        val band = st.history!!.steps!!.toInt()
        // the input as CatchAndroid builds it (CatchMath.stepsOf)
        val (days, now) = CatchMath.stepsOf(st, st.ins!!.year, today, zone)
        val u = CatchMath.work(CatchIn(CatchToday(today, 19 * 60 + 30, bandSteps = band), today, days, emptyMap(), emptyMap(), null, now = 1L, stepsToday = now))
        val w = u.week(CatchKind.STEPS)!!
        val by = GoalDays.steps(st, st.ins!!.year, today, zone)
        val week = generateSequence(CatchMath.monday(today)) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.toList()
        assertTrue(EdgeSample.phoneOnly in week)
        val move = week.sumOf { (by[it] ?: 0).toDouble() }
        assertEquals(move, w.soFar, 0.0)
        assertEquals(EdgeSample.PHONE_ONLY.toDouble(), w.days.first { it.date == EdgeSample.phoneOnly }.value!!, 0.0)
        // today's is MOVE's number (band + the phone's 1,300); the race stays on the band's own steps
        assertEquals(StepsNow.steps(st, today, zone)!!.toDouble(), w.days.first { it.today }.value!!, 0.0)
        assertEquals((band + EdgeSample.PHONE).toDouble(), now!!, 0.0)
        assertEquals(band.toDouble(), u.row(CatchKind.STEPS)!!.now!!, 0.0)
        // a past day on view never stands in for today
        val past = st.copy(hist = st.hist.copy(past = Past(today.minusDays(9), st.history!!.copy(steps = 1L), st.ins!!)))
        assertEquals(now, CatchMath.stepsOf(past, st.ins!!.year, today, zone).second!!, 0.0)
        // the page prints that sum
        val p = paparazzi.shownOf("r7w-c157weekCatch", st.copy(out = st.out.copy(catchUp = u)), 4, listOf(X414b.ROUTE + "catch/week"))
        assertTrue(p.joinToString(" | ").take(600), p.any { it.startsWith(Fmt.count(move) + " ") })
    }

    // ---------------------------------------------------------------- C-158

    private fun readyState(score: Int, ratio: Double): UiState {
        val r = Readiness(score, Insights.label(score), emptyList(), day, 20)
        val ad = Insights.advice(r, Load(listOf(400, 400, 400, 400), 640, 400, ratio, "", 28), null, null, emptyMap(), day, null)
        return UiState(ins = Ins(day, readiness = r, advice = ad))
    }

    @Test fun c158TheGoalEasesOnTheCallHeartShows() {
        // scores 50-54: HEART says Steady, so MOVE's goal is not eased
        for (sc in 50..54) {
            val s = readyState(sc, 1.0)
            assertEquals("Steady", ReadyWords.word(s.ins!!.readiness!!, false, s.ins!!.advice))
            val g = dayGoal(s)
            assertFalse("score $sc: ${g.stepsWhy}", g.eased)
            assertEquals(PriceGoals.FIRST_STEPS, g.steps)
        }
        // score 80 with this week's effort 60 % over the usual: HEART says Take it easy, so the goal eases
        val s = readyState(80, 1.6)
        assertEquals("Take it easy", ReadyWords.word(s.ins!!.readiness!!, false, s.ins!!.advice))
        val g = dayGoal(s)
        assertTrue(g.eased)
        assertEquals(8_000, g.steps)
        // and says why in HEART's words
        val why = ReadyWords.why(s.ins!!.readiness!!, s.ins!!.advice)!!
        assertTrue(g.stepsWhy, g.stepsWhy.contains(why))
        assertEquals("Eased 20 % for today: readiness says take it easy ($why)", g.stepsWhy)
        assertEquals(g.stepsWhy, g.activeWhy)
        // a score under 50 still eases, as HEART's own word, and says it as before
        val low = dayGoal(readyState(45, 1.0))
        assertTrue(low.eased)
        assertEquals("Eased 20 % for today: readiness says take it easy", low.stepsWhy)
        // off-day signs: HEART says "Off-day signs: go easy", so the goal eases too
        val steady = readyState(60, 1.0)
        val off = steady.copy(ins = steady.ins!!.copy(offDay = OffDay(day, listOf("resting heart rate +6 bpm"))))
        assertEquals("Off-day signs: go easy", ReadyWords.word(off.ins!!.readiness!!, true, off.ins!!.advice))
        assertTrue(dayGoal(off).eased)
        assertEquals("Eased 20 % for today: readiness says go easy (off-day signs)", dayGoal(off).stepsWhy)
        assertFalse(dayGoal(steady).eased)
        // yesterday's call never eases today
        assertFalse(dayGoal(s, day.plusDays(1)).eased)
    }

    // ---------------------------------------------------------------- C-169

    @Test fun c169TheStoryReadsRestingAndHrvOverWeeksSevenDays() {
        // a morning ill: resting 71 today against 57 every day before; HRV 30 today against 44
        val days = (14 downTo 0).map { k ->
            val d = day.minusDays(k.toLong())
            DayRec(d, steps = 9_000, rest = if (k == 0) 71.0 else 57.0, hrv = if (k == 0) 30.0 else 44.0, night = night(d))
        }
        val st = Insights.story(days, day, open = true)!!
        val by = days.associateBy { it.date }
        val rest = RlWeekVs.ofKey("rest", day, true, by) { by[it]?.rest }!!
        val hrv = RlWeekVs.ofKey("hrv", day, true, by) { by[it]?.hrv }!!
        val r = st.changes.first { it.name == "RESTING HR" }
        val h = st.changes.first { it.name == "HRV" }
        assertEquals("WEEK's 7 mornings, this one included", rest.week, r.now!!, 1e-9)
        assertEquals(rest.prev!!, r.before!!, 1e-9)
        assertEquals(hrv.week, h.now!!, 1e-9)
        assertEquals(hrv.prev!!, h.before!!, 1e-9)
        assertEquals(59, r.now.roundToInt())
        // the tip reads the same rise WEEK shows (+2 bpm), never "Nothing slipped"
        assertTrue(st.tip, st.tip.startsWith("Resting heart rate rose 2 bpm"))
    }

    /** The story's row [label] on [p]: its sub line ("the week before: 56 bpm · +2 %") and its value ("57 bpm"). */
    private fun storyRow(p: List<String>, label: String): Pair<String, String> {
        val i = p.indexOfFirst { it.equals(label, true) }
        assertTrue("$label not in the story: ${p.take(30)}", i >= 0)
        return p[i + 1] to p[i + 2]
    }

    /** A shown value as the whole number it stands for: "16,350" 16350, "57 bpm" 57, "6 h 30 m" 390 (minutes), "39 ms" 39. */
    private fun whole(v: String): Int {
        val t = v.replace('\u00A0', ' ').replace(",", "")
        val hm = Regex("^(\\d+) h(?: (\\d+) m)?$").find(t)
        if (hm != null) return hm.groupValues[1].toInt() * 60 + (hm.groupValues[2].ifEmpty { "0" }).toInt()
        Regex("^(\\d+) min$").find(t)?.let { return it.groupValues[1].toInt() }
        return Regex("^(\\d+)").find(t)!!.groupValues[1].toInt()
    }

    /** The % a row should print from its two shown values. */
    private fun pctOf(now: Int, before: Int): String {
        val p = Math.round((now - before) * 100.0 / before).toInt()
        return if (p == 0) "level" else Fmt.change(p.toDouble()) + " %"
    }

    @Test fun c169TheStoryPageAgreesWithWeekAndItsPercentIsTheShownValues() = EdgeSample.atDayEnd {
        val st = EdgeSample.state
        val today = EdgeSample.today
        val week = paparazzi.shownOf("r7w-c169week", st, 4, emptyList())
        val story = paparazzi.shownOf("r7w-c169story", st, 4, listOf("week"))
        for (label in listOf("Steps, a day", "Sleep, a night", "Resting heart rate", "Heart rate variability")) {
            val (sub, value) = storyRow(story, label)
            val before = sub.substringAfter("the week before: ").substringBefore(" · ")
            assertEquals("$label: $sub", pctOf(whole(value), whole(before)), sub.substringAfter(" · "))
        }
        // resting: WEEK's value and WEEK's change ("+1 bpm against the 7 before"), the story's two shown values apart
        val (restSub, restValue) = storyRow(story, "Resting heart rate")
        val wi = week.indexOfFirst { it.equals("Resting heart", true) }
        assertEquals(week[wi + 1], restValue)
        val change = week[wi + 2].substringBefore(" against the 7 before")
        val d = whole(restValue) - whole(restSub.substringAfter("the week before: ").substringBefore(" · "))
        assertEquals(if (d == 0) "level" else (if (d > 0) "+" else "−") + "${kotlin.math.abs(d)} bpm", change)
        // HRV: WEEK's 7 mornings (RlWeekVs.ofKey, as Week against week counts it)
        val by = st.ins!!.year.associateBy { it.date }
        val hrv = RlWeekVs.ofKey("hrv", today, true, by) { by[it]?.hrv }!!
        assertEquals("${hrv.week.roundToInt()} ms", storyRow(story, "Heart rate variability").second)
    }

    // ---------------------------------------------------------------- C-154

    @Test fun c154ADayWithNoNightStoresNoSleepScore() {
        val tue = day.minusDays(1)
        // the band off on Tue night: no night ends on Wed
        val days = (12 downTo 1).map { k -> tue.minusDays(k.toLong()).let { d -> DayRec(d, steps = 9_000, rest = 57.0, night = night(d)) } } +
            DayRec(tue, steps = 9_000, rest = 57.0, night = night(tue)) + DayRec(day, steps = 8_000)
        val pTue = Insights.historyPoint(InsIn(days.filter { !it.date.isAfter(tue) }, emptyMap(), ScoreHistory.endOf(tue, utc), utc, null, tags = emptyMap(), end = 0))
        assertNotNull("Tue's own night is scored on Tue", pTue["sleepScore"])
        val pWed = Insights.historyPoint(InsIn(days, emptyMap(), ScoreHistory.endOf(day, utc), utc, null, tags = emptyMap(), end = 0))
        assertNull("Wed has no night: never Tue's score again", pWed["sleepScore"])
        // the morning before the night syncs: today's point never repeats yesterday's
        val morning = Insights.historyPoint(InsIn(days, emptyMap(), day.atTime(9, 0).toInstant(utc), utc, null, tags = emptyMap(), end = 0))
        assertNull(morning["sleepScore"])
    }

    // ---------------------------------------------------------------- P-106 part 4

    @Test fun p106MilestonesNameWhichCountTheyAre() {
        val today = LocalDate.of(2026, 12, 6)
        val year = (0L..339L).map { k -> today.minusDays(339 - k).let { d -> DayRec(d, steps = 9_000, beats = 100_000) } }
        val beats = Ranks.miles(MileIn(today, year)).single { it.id == "beats.year" }
        assertTrue(beats.sub, beats.sub.startsWith("${Fmt.count(340 * 100_000)} heartbeats this year so far · "))
        // all time: named by the first day kept (the Heartbeats page names its own count by its start)
        val first = LocalDate.of(2024, 9, 1)
        val all = Ranks.miles(MileIn(today, year, listOf(Total("beats", 49_500_000.0, 820, first)))).single { it.id == "beats.all" }
        assertTrue(all.sub, all.sub.startsWith("${Fmt.count(49_500_000)} heartbeats since ${Fmt.date(first, today)} · "))
    }

    @Test fun p106RecordsSaysWhereItsDaysComeFrom() {
        val st = RedSample.full
        val p = paparazzi.shownOf("r7w-p106records", st, 0, listOf("records"))
        val ins = st.insight!!
        val first = ins.onThisDay!!.first!!
        val n = ins.records!!.days
        val today = DayClock.today(sampleClock)
        assertTrue(p.joinToString(" | ").take(900), p.any { it.startsWith("From ${Fmt.count(n)} days kept (read from Health Connect, from ${Fmt.date(first, today)})") })
        assertTrue(p.none { it.contains("days kept on this phone") })
        assertTrue(p.any { it.contains("heartbeats this year so far") })
    }

    // ---------------------------------------------------------------- C-137

    @Test fun c137APinKeptFromBeforeRound6AppliesToEveryDayUntilItIsDated() {
        // the state the finding read: "6000" (no day) is in force on every day before today
        assertEquals(6_000, PinGoal.on("6000", day.minusDays(40)))
        assertNull(PinGoal.since("6000", day))
    }

    /** The finding's case: 41 days at 7,000 under a 6,000 pin kept from 6.0.0, the week's goal 10,000. */
    @Test fun c137AnOldPinGetsTheDayItIsFirstSeenOnceWithANote() {
        val days = (0L..40L).map { DayRec(day.minusDays(it), steps = 7_000) }
        fun run(pref: String?): Int = Insights.records(days, day, goal = PinGoal.on(pref, day) ?: 10_000, goalOf = { d -> PinGoal.on(pref, d) ?: 10_000 })!!.current
        assertEquals("the old pin re-judged every day", 41, run("6000"))
        // the first load of this build dates it today, once
        val w = PinGoal.firstLoad(mapOf(PriceKeys.U6_PIN_STEPS to "6000")::get, day)
        assertEquals(mapOf(PriceKeys.U6_PIN_STEPS to "6000@$day", PinGoal.DATED to "$day"), w)
        val dated = w.getValue(PriceKeys.U6_PIN_STEPS)
        assertEquals(6_000, PinGoal.on(dated, day))
        assertNull(PinGoal.on(dated, day.minusDays(1)))
        assertEquals(day, PinGoal.since(dated, day))
        assertEquals("the days before go back to their week's goal, here", 1, run(dated))
        // a later + tap moves nothing more (the jump the finding saw at the first tap)
        assertEquals(1, run(PinGoal.set(dated, 6_500, day)))
        // a dated pin, an old pin taken off, both pins: only what has no day is dated
        assertTrue(PinGoal.firstLoad(mapOf(PriceKeys.U6_PIN_STEPS to dated)::get, day.plusDays(1)).isEmpty())
        assertTrue(PinGoal.firstLoad(emptyMap<String, String>()::get, day).isEmpty())
        assertEquals("30@$day", PinGoal.firstLoad(mapOf(PriceKeys.U6_PIN_STEPS to dated, PriceKeys.U6_PIN_ACTIVE to "30")::get, day)[PriceKeys.U6_PIN_ACTIVE])
        // the one-time note: on that day only, naming the pin and its day
        val note = PinGoal.note("$day", 6_000, null, day)!!
        assertTrue(note, note.startsWith("Your pinned steps goal of 6,000 counts from ${Fmt.date(day, day)}"))
        assertNull(PinGoal.note("$day", 6_000, null, day.plusDays(1)))
        assertNull(PinGoal.note(null, 6_000, null, day))
        assertNull(PinGoal.note("$day", null, null, day))
        // Records shows it on that day
        val today = DayClock.today(sampleClock)
        val f = RedSample.full
        val st = f.copy(out = f.out.copy(prefs = f.out.prefs + (PriceKeys.U6_PIN_STEPS to "6000@$today") + (PinGoal.DATED to "$today")))
        val p = paparazzi.shownOf("r7w-c137records", st, 0, listOf("records"))
        assertTrue(p.take(12).joinToString(" | "), p.any { it.startsWith("Your pinned steps goal of 6,000 counts from ${Fmt.date(today, today)}") })
    }
}

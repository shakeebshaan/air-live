package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.5 fork T: the Today board's rules on made-up days only (no real person's data): U1 headline, U2 guess then see,
 * U5 facts and their pick, U11 the year, U13 moments, V6 the pin board's order.
 */
class BoardTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val today: LocalDate = LocalDate.of(2026, 12, 6)
    private fun at(d: LocalDate, h: Int, m: Int = 0): Instant = d.atStartOfDay(zone).plusMinutes(h * 60L + m).toInstant()
    private val now: Instant = at(today, 19, 30)

    /** A made-up day: steady numbers with a slow wave; the night ends on [d]'s morning. */
    private fun day(d: LocalDate, i: Int, rest: Double = 58 + 1.5 * sin(i / 3.0), steps: Int? = null, asleep: Int = 430 + (20 * sin(i / 4.0)).roundToInt()): DayRec {
        val weekend = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
        val st = steps ?: (8000 + 2500 * sin(i / 5.0) + if (weekend) 1500 else 0).roundToInt()
        val start = at(d.minusDays(1), 23, (i * 7) % 40)
        return DayRec(
            d, steps = st, distM = st * 0.75, climbM = 20.0 + (i % 9) * 5, rest = rest, hrv = 45 + 5 * sin(i / 6.0), breath = 14.5 + 0.3 * sin(i / 2.0),
            skin = 0.1 * sin(i / 3.0), vo2 = 40.0 + i * 0.005, weight = 72.0 - i * 0.004,
            night = Sleep(start, start.plusSeconds((asleep + 25) * 60L), asleep, deep = 80 + (i % 7) * 3, rem = 95 + (i % 5) * 4, awake = 25),
            naps = if (i % 23 == 0) listOf(Sleep(at(d, 14), at(d, 14, 40 + i % 30), 35 + i % 30)) else emptyList(),
            beats = 100_000L + i * 13, stress = 30 + (i % 11) * 3,
        )
    }

    /** [n] days ending today (today's steps and stress are a partial day like the app's). */
    private fun history(n: Int, end: LocalDate = today, f: (LocalDate, Int) -> DayRec = { d, i -> day(d, i) }): List<DayRec> =
        (n - 1 downTo 0).map { k -> end.minusDays(k.toLong()).let { f(it, n - 1 - k) } }

    // ------------------------------------------------------------ U1

    @Test fun headlineNamesTheFurthestNumberWithTheLog() {
        val days = history(40).map { if (it.date == today) it.copy(rest = 66.0) else it }
        val habits = listOf(now.toEpochMilli() - 20 * 3_600_000L to "alcohol", now.toEpochMilli() - 19 * 3_600_000L to "alcohol")
        val h = Headlines.pick(days, today, now, zone, habits, emptyList(), null, null)
        assertNotNull(h)
        val usual = Headlines.usual(days, today) { it.rest }!!
        // 5.2 row 16 (P-16): the gap from the top of the usual range, as Trends and the Heart tab write it
        val gap = Fmt.num(YourUsual.gap(66.0, usual.lo, usual.hi, 1.0))
        assertEquals("Resting heart rate $gap bpm above your usual, after 2 drinks logged", h!!.text)
        assertEquals("rest", h.key)
        assertTrue(h.sub.contains("furthest from usual of ${h.checked} numbers"))
        assertTrue(h.checked >= 6)
    }

    @Test fun headlineIsNullWhenEverythingIsUsual() {
        // steady steps (the wave-and-weekend steps of [day] put yesterday's Saturday outside its range)
        assertNull(Headlines.pick(history(40) { d, i -> day(d, i, steps = 8000 + (i % 5) * 200) }, today, now, zone, emptyList(), emptyList(), null, null))
    }

    @Test fun headlineNeedsARealGapNotJustOutsideTheRange() {
        // resting 2 bpm over a tight usual range: outside it, but under the 3 bpm minimum
        val days = history(40) { d, i -> day(d, i, rest = 58.0 + (i % 2) * 0.4) }.map { if (it.date == today) it.copy(rest = 60.0) else it }
        val h = Headlines.pick(days, today, now, zone, emptyList(), emptyList(), null, null)
        assertTrue(h == null || h.key != "rest")
    }

    @Test fun headlinePicksTheLargestDistanceAndSaysBelow() {
        val days = history(40).map { if (it.date == today) it.copy(night = it.night!!.copy(asleep = 250)) else it }
        val h = Headlines.pick(days, today, now, zone, emptyList(), emptyList(), null, null)!!
        assertEquals("sleep", h.key)
        assertTrue(h.text, h.text.startsWith("Sleep last night ") && h.text.endsWith(" below your usual"))
    }

    @Test fun headlineThinHistoryHasNoUsual() {
        val days = history(5).map { if (it.date == today) it.copy(rest = 70.0) else it }
        assertNull(Headlines.pick(days, today, now, zone, emptyList(), emptyList(), null, null))
    }

    @Test fun eventOrderLogsThenBedtimeThenWorkoutThenNap() {
        val days = history(10).map { if (it.date == today) it.copy(night = Sleep(at(today, 1, 15), at(today, 8, 0), 380), naps = listOf(Sleep(at(today, 13), at(today, 14), 55))) else it }
        val run = Workout("running", null, at(today, 7), at(today, 8, 10), avgHr = 150)
        val bedUsual = 690 // 23:30 as minutes after noon
        val ms = now.toEpochMilli()
        assertEquals("after a late meal logged", Headlines.event(days, today, now, zone, listOf(ms - 3_600_000L to "late meal", ms to "coffee"), listOf(run), bedUsual, null))
        assertEquals("after 1 coffee logged", Headlines.event(days, today, now, zone, listOf(ms to "coffee"), listOf(run), bedUsual, null))
        assertEquals("after a bedtime 1 h 45 m later than usual", Headlines.event(days, today, now, zone, emptyList(), listOf(run), bedUsual, null))
        assertEquals("after a 1 h 10 m run", Headlines.event(days, today, now, zone, emptyList(), listOf(run), null, null))
        assertEquals("after a 55 min nap", Headlines.event(days, today, now, zone, emptyList(), emptyList(), null, null))
        // a log older than 24 hours does not count
        assertNull(Headlines.event(history(10), today, now, zone, listOf(ms - 30 * 3_600_000L to "alcohol"), emptyList(), null, null))
    }

    @Test fun shortEasyWorkoutIsNotAnEvent() {
        val walk = Workout("walking", null, at(today, 12), at(today, 12, 25), avgHr = 100)
        val z = Zones(35, 60)
        assertNull(Headlines.event(history(10), today, now, zone, emptyList(), listOf(walk), null, z))
        val hard = walk.copy(avgHr = z.bounds[2] + 2)
        assertEquals("after a 25 min walk", Headlines.event(history(10), today, now, zone, emptyList(), listOf(hard), null, z))
    }

    // ------------------------------------------------------------ U2

    @Test fun guessLineRoundTrips() {
        val g = Guess(today, listOf(4, 3, 5, 2, 4), 72, listOf("HRV" to 81, "RESTING HR" to 64, "SLEEP" to 90))
        assertEquals(g, Guess.parse(g.line()))
        assertNull(Guess.parse("2026-12-06,4|3|5|2|9,72,"))
        assertNull(Guess.parse("2026-12-06,4|3|5,72,"))
        assertEquals(Guess(today, listOf(1, 1, 1, 1, 1), null), Guess.parse("2026-12-06,1|1|1|1|1,,"))
    }

    private fun guesses(): List<Guess> {
        // readiness feeling and score: agree on most mornings; SLEEP follows the feeling, HRV does not
        val feel = listOf(4, 2, 5, 3, 1, 4, 5, 2, 4, 3, 2, 5)
        val score = listOf(80, 50, 85, 66, 40, 55, 90, 70, 78, 66, 45, 88)
        return feel.indices.map { i ->
            val d = today.minusDays((12 - i).toLong())
            Guess(d, listOf(3, 3, 3, 3, feel[i]), score[i], listOf("SLEEP" to 40 + feel[i] * 10, "HRV" to 70 + (i % 3) * 5))
        }
    }

    @Test fun guessStatsNeedSevenMornings() {
        assertNull(GuessMath.stats(guesses().take(6), history(20), today))
        assertNotNull(GuessMath.stats(guesses().take(7), history(20), today))
    }

    @Test fun guessStatsCountAgreementPartsAndDisagreements() {
        val gs = guesses()
        // the day after a disagreement: feeling 4 / score 55 on index 5 (feeling high, score low); index 7: feeling 2, score 70
        val d5 = gs[5].date
        val d7 = gs[7].date
        val days = history(20).map {
            when (it.date) { d5 -> it.copy(steps = 14_000); d7 -> it.copy(steps = 3_000); else -> it.copy(steps = 8_000) }
        }
        val st = GuessMath.stats(gs, days, today)!!
        assertEquals(12, st.mornings)
        // feeling median 3.5, score median 68: index 3 and 9 (3 / 66) both below -> agree; 5 and 7 disagree
        assertEquals(10, st.agree)
        assertEquals(12, st.compared)
        assertEquals(2, st.disagreed)
        assertEquals(2, st.dayFeeling)
        assertEquals(0, st.dayScore)
        assertEquals("SLEEP", st.bestPart!!.name)
        assertEquals(12, st.bestPart!!.agree)
    }

    // ------------------------------------------------------------ U5, U11

    private val long = history(400)

    @Test fun factsCoverAboutSixtyPatternsEachNamingItsDays() {
        val all = Facts.all(long, today, zone)
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertTrue("only ${all.size}: ${all.map { it.id }}", all.size >= 55)
        for (f in all) {
            assertTrue(f.id, f.text.endsWith("."))
            assertTrue(f.id, f.how.isNotEmpty())
            assertFalse(f.id, f.text.contains("null") || f.text.contains("NaN"))
        }
        val rec = all.first { it.id == "rec.rest.lo" }
        val low = long.minBy { it.rest!! }
        assertTrue(rec.text, rec.text.startsWith("Your lowest resting heart rate: ${Fmt.num(low.rest!!)} bpm on ${Fmt.date(low.date, today)}, after 3 days"))
        assertTrue(all.first { it.id == "ann.year.steps" }.text.contains(Fmt.date(today.minusYears(1), today)))
    }

    @Test fun factsSayNothingOnThinData() {
        val few = history(10)
        val all = Facts.all(few, today, zone)
        assertTrue(all.none { it.id.startsWith("rec.") || it.id.startsWith("tot.") || it.id.startsWith("rng.") })
        assertTrue(Facts.all(emptyList(), today, zone).isEmpty())
    }

    @Test fun stepContextSaysOverWhenAllThreeDaysAreHigh() {
        val days = history(30) { d, i -> day(d, i, steps = if (i in 20..22) 12_500 else if (i == 23) 19_000 else 7_000) }
        val f = Facts.all(days, today, zone).first { it.id == "rec.steps.hi" }
        assertTrue(f.text, f.text.contains("19,000 steps") && f.text.endsWith("after 3 days over 12,000 steps."))
    }

    @Test fun pickIsStableForTheDayAndSkipsRecentPatterns() {
        val all = Facts.all(long, today, zone)
        val f = Facts.pick(all, today, emptyList())!!
        assertEquals(f, Facts.pick(all, today, emptyList()))
        // kept for today: the same one even when the date rule would choose another
        val other = all.first { it.id != f.id }
        assertEquals(other, Facts.pick(all, today, listOf(FactPick(today, other.id))))
        // shown within 60 days: never again
        val recent = all.map { FactPick(today.minusDays(10), it.id) }.filter { it.id != other.id }
        assertEquals(other, Facts.pick(all, today, recent))
        assertNull(Facts.pick(all, today, all.map { FactPick(today.minusDays(59), it.id) }))
        // 61 days ago is fine again
        assertNotNull(Facts.pick(all, today, all.map { FactPick(today.minusDays(61), it.id) }))
    }

    @Test fun factPickLineRoundTrips() {
        val p = FactPick(today, "rec.steps.hi")
        assertEquals(p, FactPick.parse(p.line()))
        assertNull(FactPick.parse("bad"))
    }

    @Test fun yearHasTwelveFactsBestMonthAndBiggestChange() {
        // resting heart rate falls from 62 to 55 across the year: the biggest change
        val days = history(340) { d, i -> day(d, i, rest = 62.0 - i * 0.02 + 0.5 * sin(i / 3.0)) }
        val y = Facts.year(days, 2026, today, zone)
        assertEquals(2026, y.year)
        assertEquals(days.count { it.date.year == 2026 }, y.days)
        assertEquals(12, y.facts.size)
        // the totals lead; the screen names the year, so no "Since <date>" lead
        assertEquals("tot.steps", y.facts.first().id)
        assertTrue(y.facts.first().text, y.facts.first().text[0].isDigit() && y.facts.first().text.endsWith(" steps on 339 kept days."))
        assertTrue(Facts.all(days, today, zone).first { it.id == "tot.steps" }.text.startsWith("Since Thu 1 Jan: "))
        assertNotNull(y.bestSteps)
        assertNotNull(y.bestSleep)
        assertEquals("Resting heart rate", y.change!!.name)
        assertEquals(YearMonth.of(2026, 1), y.change!!.fromMonth)
        assertEquals(YearMonth.of(2026, 11), y.change!!.toMonth)
        assertFalse(y.thin)
        assertTrue(y.experiments.isEmpty())
    }

    @Test fun yearOfIsLastYearInJanuarysFirstWeek() {
        assertEquals(2026, Facts.yearOf(LocalDate.of(2026, 12, 31)))
        assertEquals(2026, Facts.yearOf(LocalDate.of(2027, 1, 1)))
        assertEquals(2026, Facts.yearOf(LocalDate.of(2027, 1, 7)))
        assertEquals(2027, Facts.yearOf(LocalDate.of(2027, 1, 8)))
        assertTrue(Facts.year(history(12), 2026, today, zone).thin)
    }

    // ------------------------------------------------------------ U13

    @Test fun momentsFollowTheDay() {
        val wake = 6 * 60 + 40
        assertEquals(DayMoment.WAKING, Moments.of(7 * 60, wake, null, null, null))
        assertEquals(DayMoment.DAY, Moments.of(6 * 60, wake, null, null, null)) // before the band's wake
        assertEquals(DayMoment.DAY, Moments.of(10 * 60, wake, null, null, null)) // 3 h after waking
        assertEquals(DayMoment.WAKING, Moments.of(5 * 60 + 30, null, null, null, null)) // no wake yet: from 05:00
        assertEquals(DayMoment.MIDDAY, Moments.of(12 * 60, wake, null, null, null))
        assertEquals(DayMoment.EVENING, Moments.of(18 * 60, wake, null, null, null))
        assertEquals(DayMoment.EVENING, Moments.of(1 * 60, wake, null, null, null))
        // an early bedtime starts the evening 3 h before it
        assertEquals(DayMoment.EVENING, Moments.of(17 * 60 + 30, wake, null, null, 20 * 60 + 30))
        assertEquals(DayMoment.DAY, Moments.of(17 * 60 + 30, wake, null, null, 23 * 60))
        // the workout hour and after a workout win
        assertEquals(DayMoment.WORKOUT_HOUR, Moments.of(17 * 60 + 15, wake, 18, null, null))
        assertEquals(DayMoment.WORKOUT_HOUR, Moments.of(19 * 60, wake, 18, null, null))
        assertEquals(DayMoment.AFTER_WORKOUT, Moments.of(19 * 60, wake, 18, 20, null))
        assertEquals(DayMoment.EVENING, Moments.of(21 * 60, wake, 18, 150, null))
    }

    @Test fun usualWorkoutHourNeedsFourInFourWeeks() {
        val starts = (1..3).map { at(today.minusDays(it.toLong()), 18, 10) }
        assertNull(Moments.usualHour(starts, now, zone))
        assertEquals(18, Moments.usualHour(starts + at(today.minusDays(5), 17, 50) + at(today.minusDays(40), 6), now, zone))
        assertNull(Moments.usualHour(starts.map { it.minusSeconds(30L * 86_400) }, now, zone))
    }

    @Test fun momentsLeadAndOnlyCards() {
        assertEquals(listOf("lastnight", "readiness", "aftermath", "lookalike", "fact"), Moments.leads(DayMoment.WAKING))
        // 5.2 B1: before bed the data check comes first, then lights out, the gap, the spikes, the day in one line
        assertEquals(listOf("datacheck", "sleepop", "closegap", "spikes", "daysentence", "promise"), Moments.leads(DayMoment.EVENING))
        assertEquals(listOf("workout"), Moments.leads(DayMoment.AFTER_WORKOUT))
        assertTrue(Moments.leads(DayMoment.DAY).isEmpty())
        assertTrue(Moments.shows("effort", DayMoment.WORKOUT_HOUR, 600))
        assertFalse(Moments.shows("effort", DayMoment.EVENING, 600))
        assertFalse(Moments.shows("daysentence", DayMoment.DAY, 600))
        assertTrue(Moments.shows("fact", DayMoment.WAKING, 8 * 60))
        assertFalse(Moments.shows("fact", DayMoment.EVENING, 19 * 60))
        assertTrue(Moments.shows("steps", DayMoment.EVENING, 19 * 60))
        // 5.2 B1, T13: a morning card, 04:00 to noon
        assertTrue(Moments.shows("lookalike", DayMoment.WAKING, 7 * 60 + 40))
        assertTrue(Moments.shows("lookalike", DayMoment.DAY, 11 * 60 + 59))
        assertFalse(Moments.shows("lookalike", DayMoment.MIDDAY, 12 * 60))
        assertFalse(Moments.shows("lookalike", DayMoment.EVENING, 3 * 60 + 59))
    }

    // ------------------------------------------------------------ 5.2 B1: REDLINE's moment slot

    private val cards = TODAY_CARDS.map { it.first }

    @Test fun slotLeavesOutTheBoardsOwnCardsAndTheEveryDayOnes() {
        val ids = MomentSlot.ids(cards, emptyList(), emptyList(), emptySet(), false, emptyList())
        for (id in MomentSlot.ON_BOARD + MomentSlot.DAILY) assertFalse(id, id in ids)
        // every other Today card is a candidate, each once, the fix card first
        assertEquals(cards.size - (MomentSlot.ON_BOARD + MomentSlot.DAILY).count { it in cards }, ids.size)
        assertEquals("sharing", ids[0])
        assertTrue(ids.containsAll(listOf("lookalike", "aftermath", "sleepop", "datacheck", "closegap", "spikes", "bestslot", "firsthour", "fact", "checkup", "dayssince")))
    }

    @Test fun slotFollowsTheMomentThenTheUsersOrder() {
        // the morning: the day after, the look-alike morning, then the fact (last night and readiness are on the board)
        val morning = MomentSlot.ids(cards, emptyList(), emptyList(), emptySet(), false, Moments.leads(DayMoment.WAKING))
        assertEquals(listOf("sharing", "aftermath", "lookalike", "fact"), morning.take(4))
        // before bed: the data check, then lights out, then the gap to close and the spikes to label
        val evening = MomentSlot.ids(cards, emptyList(), emptyList(), emptySet(), false, Moments.leads(DayMoment.EVENING))
        assertEquals(listOf("sharing", "datacheck", "sleepop", "closegap", "spikes", "daysentence", "promise"), evening.take(7))
        // the floor after a miss leads the moment, as on CLEAR
        assertEquals(listOf("sharing", "floor", "datacheck"), MomentSlot.ids(cards, emptyList(), emptyList(), emptySet(), true, Moments.leads(DayMoment.EVENING)).take(3))
        // no moment (U13 off, or the plain day): the user's order of what is left
        val user = listOf("fact", "spikes") + cards
        assertEquals(listOf("sharing", "fact", "spikes"), MomentSlot.ids(cards, emptyList(), user, emptySet(), false, emptyList()).take(3))
    }

    @Test fun slotLeadsWithPinnedAndSkipsHiddenCards() {
        val ids = MomentSlot.ids(cards, listOf("sleepop", "steps"), emptyList(), setOf("datacheck", "sharing"), false, Moments.leads(DayMoment.EVENING))
        // round 5 C-125: REDLINE has no board to show pins under, so a pinned card leads the slot (once); "steps" is the board's own
        assertEquals("sleepop", ids.first())
        assertEquals(1, ids.count { it == "sleepop" })
        assertFalse("steps" in ids)
        assertFalse("datacheck" in ids || "sharing" in ids) // hidden
        assertEquals(listOf("sleepop", "closegap", "spikes", "daysentence"), ids.take(4))
    }

    @Test fun slotTitleNamesTheMoment() {
        assertEquals("This morning", MomentSlot.label(DayMoment.WAKING, true))
        assertEquals("This evening", MomentSlot.label(DayMoment.EVENING, true))
        assertNull(MomentSlot.label(DayMoment.DAY, true))
        assertNull(MomentSlot.label(DayMoment.EVENING, false))
        assertEquals(2, MomentSlot.MAX)
    }

    // ------------------------------------------------------------ V6

    private val all = listOf("sharing", "readiness", "heartnow", "steps", "lastnight", "floor", "fact", "quicklog")

    @Test fun defaultOrderIsTheCardsOwnOrder() {
        assertEquals(all, BoardOrder.order(all, emptyList(), emptyList(), emptySet(), false, emptyList()))
    }

    @Test fun pinsThenFloorThenMomentThenTheRestWithoutHidden() {
        val o = BoardOrder.order(all, listOf("quicklog", "steps"), listOf("lastnight", "readiness"), setOf("sharing", "fact"), true, listOf("fact", "lastnight"))
        assertEquals(listOf("quicklog", "steps", "floor", "lastnight", "readiness", "heartnow"), o)
    }

    @Test fun hiddenWinsOverPinAndOnlyFourPins() {
        assertFalse("steps" in BoardOrder.order(all, listOf("steps"), emptyList(), setOf("steps"), false, emptyList()))
        val five = listOf("sharing", "readiness", "heartnow", "steps", "lastnight")
        assertEquals(five.take(4), BoardOrder.order(all, five, emptyList(), emptySet(), false, emptyList()).take(4))
        assertEquals("sharing", BoardOrder.order(all, five, emptyList(), emptySet(), false, emptyList())[0])
        assertNull(BoardOrder.togglePin(five.take(4), "fact"))
        assertEquals(listOf("sharing", "heartnow"), BoardOrder.togglePin(listOf("sharing", "readiness", "heartnow"), "readiness"))
        assertEquals(listOf("sharing", "fact"), BoardOrder.togglePin(listOf("sharing"), "fact"))
    }

    @Test fun baseKeepsUserOrderAndSlotsNewCardsAfterTheirNeighbour() {
        // the user put lastnight first and never saw "floor" or "fact" (added later)
        val user = listOf("lastnight", "sharing", "readiness", "heartnow", "steps", "quicklog")
        assertEquals(listOf("lastnight", "floor", "fact", "sharing", "readiness", "heartnow", "steps", "quicklog"), BoardOrder.base(all, user))
        // unknown ids in the stored order are dropped
        assertEquals(all, BoardOrder.base(all, listOf("gone") + all))
    }

    @Test fun moveAndPrefsRoundTrip() {
        assertEquals(listOf("b", "a", "c"), BoardOrder.move(listOf("a", "b", "c"), "b", true))
        assertEquals(listOf("a", "c", "b"), BoardOrder.move(listOf("a", "b", "c"), "b", false))
        assertEquals(listOf("a", "b", "c"), BoardOrder.move(listOf("a", "b", "c"), "a", true))
        assertEquals(listOf("a", "b", "c"), BoardOrder.move(listOf("a", "b", "c"), "x", false))
        assertEquals(listOf("a", "b"), BoardOrder.parse(BoardOrder.join(listOf("a", "b", "a"))))
        assertNull(BoardOrder.join(emptyList()))
        assertTrue(BoardOrder.parse(null).isEmpty())
    }
}

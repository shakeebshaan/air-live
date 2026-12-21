package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 4.8 fork F: R5 protein and water, R6 meal clock, R7 cravings, R12 medicines and supplements, the N1 / N9 hooks and the
 * AI allow-list (no item, dose or craving can reach a request). Made-up values only, in a fixed zone.
 */
class FoodTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 11, 18) // a Wednesday
    private fun at(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun tv(d: LocalDate, h: Int, v: Double, app: String = "food.app") = TimedVal(Instant.ofEpochMilli(at(d, h)), v, app)

    // ------------------------------------------------------------ R5

    @Test fun intakeSumsByDayAndKnowsWhatIsNotAllowed() {
        val protein = listOf(tv(today, 8, 30.0), tv(today, 13, 42.5), tv(today.minusDays(1), 12, 60.0), tv(today.minusDays(20), 12, 99.0, "old.app"))
        val i = FoodMath.intake(null, protein, today, zone) { it.uppercase() }
        assertEquals(FoodMath.INTAKE_DAYS, i.days.size)
        assertEquals(today, i.days.last().date)
        assertEquals(72.5, i.on(today)!!.protein!!, 1e-9)
        assertEquals(60.0, i.on(today.minusDays(1))!!.protein!!, 1e-9)
        assertNull(i.on(today.minusDays(2))!!.protein)
        assertTrue(i.proteinOk)
        assertFalse("no hydration permission", i.waterOk)
        assertEquals(listOf("FOOD.APP"), i.proteinApps)
        assertTrue(i.any)
        assertFalse(FoodMath.intake(emptyList(), emptyList(), today, zone).any)
    }

    @Test fun proteinTargetIsPerKiloTimesTheNewestWeighIn() {
        assertEquals(128.0, FoodMath.proteinTarget(1.6, 80.0)!!, 1e-9)
        assertNull(FoodMath.proteinTarget(null, 80.0))
        assertNull(FoodMath.proteinTarget(1.6, null))
        assertEquals(1.6, FoodMath.parseTarget("1.6", FoodMath.PER_KG)!!, 1e-9)
        assertNull("only the offered targets", FoodMath.parseTarget("9.9", FoodMath.PER_KG))
    }

    @Test fun weekCountsLoggedDaysAndHitsFromMonday() {
        // Monday 16, Tuesday 17, Wednesday 18 Nov; Sunday 15 is last week
        val days = (0 until 14).map { today.minusDays(13L - it) }.map { d ->
            when (d) {
                today -> FoodIntakeDay(d, 130.0, 2.0)
                today.minusDays(1) -> FoodIntakeDay(d, 90.0, null)
                today.minusDays(2) -> FoodIntakeDay(d, null, 2.6)
                today.minusDays(3) -> FoodIntakeDay(d, 200.0, 3.0)
                else -> FoodIntakeDay(d, null, null)
            }
        }
        val w = FoodMath.week(FoodIntake(days, true, true), today, 128.0, 2.0)
        assertEquals(FoodIntakeWeek(1, 2, 2, 2), w)
        assertEquals("no target, no hits", 0, FoodMath.week(FoodIntake(days, true, true), today, null, null).proteinHit)
    }

    // ------------------------------------------------------------ R6

    @Test fun eatDaysUseBiteTapsAndMealTapsOnlyWhenThereAreNone() {
        val d1 = today.minusDays(1)
        val marks = listOf(FastMark(at(d1, 8, 15), true), FastMark(at(d1, 20, 0), false), FastMark(at(d1.plusDays(1), 0, 30), false))
        val meals = listOf(at(d1, 13), at(today, 9), at(today, 19, 45))
        val e = FoodMath.eatDays(marks, meals, zone, d1, today)
        assertEquals(2, e.size)
        assertEquals(FoodEatDay(d1, 8 * 60 + 15, 24 * 60 + 30, true), e[0]) // the 00:30 last bite belongs to the evening before
        assertEquals(FoodEatDay(today, 9 * 60, 19 * 60 + 45, false), e[1])
    }

    @Test fun spreadIsTheMiddleHalf() {
        val s = FoodMath.spread(listOf(480, 490, 500, 510, 520, 530, 540, 600))!!
        assertEquals(8, s.n)
        assertEquals(498, s.q1) // 490 + 0.75 x 10
        assertEquals(533, s.q3) // 530 + 0.25 x 10 = 532.5, rounded
        assertEquals(515, s.median)
        assertEquals(35, s.width)
        assertNull("under 7 days", FoodMath.spread(listOf(1, 2, 3)))
    }

    @Test fun clockShiftsAtWeekendsAndCountsLateDays() {
        // 14 days: weekdays first bite 08:00 / last 20:00, weekend 10:00 / 21:00
        val days = (0 until 14).map { today.minusDays(it.toLong()) }.map { d ->
            val we = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
            FoodEatDay(d, if (we) 600 else 480, if (we) 1260 else 1200, true)
        }
        // the band's sleep 22:59 on Monday, 23:01 on Tuesday (179 / 181 min after a 20:00 last bite), none else
        val mon = today.minusDays(2)
        val tue = today.minusDays(1)
        val sleep = mapOf(mon to at(mon, 22, 59), tue to at(tue, 23, 1))
        val c = FoodMath.clock(days, today, { sleep[it] }, zone)
        assertEquals(14, c.days)
        assertEquals(120, c.weekendFirst)
        assertEquals(60, c.weekendLast)
        assertEquals(4, c.weekendDays)
        assertEquals(10, c.weekDays)
        assertEquals(2, c.lateOf)
        assertEquals(1, c.late)
        assertEquals("120 min later", "2 h later", FoodMath.shiftWords(120))
        assertEquals("about the same", FoodMath.shiftWords(-3))
        assertEquals("00:30", FoodMath.clockOf(1470))
    }

    @Test fun clockNeedsEnoughWeekendDays() {
        val days = (0 until 9).map { today.minusDays(it.toLong()) }.filter { it.dayOfWeek != DayOfWeek.SATURDAY }.map { FoodEatDay(it, 480, 1200, true) }
        val c = FoodMath.clock(days, today, { null }, zone)
        assertNull(c.weekendFirst)
        assertNotNull(c.first)
        assertEquals(0, c.lateOf)
    }

    @Test fun nightHeartRateNeedsThirtyWornMinutes() {
        val d = today.minusDays(1)
        val hr = IntArray(1440).also { for (i in 23 * 60 until 24 * 60) it[i] = 58 }
        val hr2 = IntArray(1440).also { for (i in 0 until 6 * 60) it[i] = 52 }
        val mins = mapOf(d to Minutes(d, hr, IntArray(1440)), today to Minutes(today, hr2, IntArray(1440)))
        val avg = FoodMath.nightHr(at(d, 23), at(today, 6), mins, zone)!!
        assertEquals(53, avg) // (58 x 60 + 52 x 360) / 420 = 52.9, rounded
        assertNull(FoodMath.nightHr(at(d, 23), at(d, 23, 20), mins, zone))
    }

    @Test fun stripPutsTheNightsAndMealsOnTheirDays() {
        val d = today.minusDays(1)
        val nights = listOf(at(d.minusDays(1), 23) to at(d, 7), at(d, 23, 30) to at(today, 6, 45))
        val marks = listOf(FastMark(at(d, 9), true), FastMark(at(d, 19), false))
        val s = FoodMath.strip(marks, listOf(at(d, 13)), nights, emptyMap(), today, zone)
        assertEquals(7, s.size)
        val row = s.first { it.date == d }
        assertEquals(at(d, 9), row.first)
        assertEquals(at(d, 19), row.last)
        assertEquals(listOf(at(d, 13)), row.meals)
        assertEquals(nights[0], row.nightBefore)
        assertEquals(nights[1], row.nightAfter)
        assertEquals(at(d, 23, 30), FoodMath.sleepStartOn(d, nights, zone))
    }

    // ------------------------------------------------------------ R7

    @Test fun cravingsAreSetAgainstHowCommonEachConditionIs() {
        val now = at(today, 21)
        // 12 cravings over 12 days at 16:00; 9 of them after a short night; nights: 12 days, 4 short (+ the craving days)
        val asleep = HashMap<LocalDate, Int>()
        val taps = ArrayList<Long>()
        for (k in 0 until 24) asleep[today.minusDays(k.toLong())] = 450
        for (k in 0 until 12) {
            val d = today.minusDays(k.toLong())
            taps += at(d, 16)
            if (k < 9) asleep[d] = 300
        }
        // eating: a last bite at 10:00 every day = 6 h before 16:00
        val eats = (0 until 24).map { at(today.minusDays(it.toLong()), 10) }
        val c = FoodMath.cravings(taps, now, zone, asleep, eats) { t -> if (Instant.ofEpochMilli(t).atZone(zone).hour == 16) 6 to 60 else 0 to 60 }
        assertEquals(12, c.total)
        assertEquals(1, c.today)
        assertEquals(3, c.week) // Monday 16 to Wednesday 18
        assertEquals(12, c.hours[16])
        assertTrue(c.enough)
        val short = c.conds.first { it.key == "short" }
        assertEquals(12, short.known)
        assertEquals(9, short.hits)
        assertEquals(12, short.baseKnown) // the days from the first craving to today
        assertEquals(9, short.baseHits)
        assertFalse("as common in the days as in the cravings", short.more)
        val fast = c.conds.first { it.key == "fast" }
        assertEquals(12, fast.hits)
        assertTrue("every craving 6 h after food; 9 of 14 waking hours are that far", fast.more)
        assertEquals(12 * 14, fast.baseKnown)
        assertEquals(12 * 9, fast.baseHits)
        val stress = c.conds.first { it.key == "stress" }
        assertEquals(12, stress.hits)
        assertTrue(stress.more)
        assertTrue(FoodMath.condLine(stress)!!.contains("of cravings come after a stressed hour"))
    }

    @Test fun aLongFastIsNotKnownWithoutFoodInTheDayBefore() {
        val now = at(today, 21)
        val c = FoodMath.cravings(listOf(at(today, 16)), now, zone, emptyMap(), listOf(at(today.minusDays(3), 10))) { null }
        val fast = c.conds.first { it.key == "fast" }
        assertEquals(0, fast.known)
        assertNull(fast.share)
        assertFalse(c.enough)
        assertEquals(0, c.conds.first { it.key == "short" }.known)
    }

    @Test fun binomialTailIsExact() {
        assertEquals(0.125, FoodMath.binomUpper(3, 3, 0.5)!!, 1e-12)
        assertEquals(0.5, FoodMath.binomUpper(2, 3, 0.5)!!, 1e-12)
        assertEquals(1.0, FoodMath.binomUpper(0, 5, 0.3)!!, 1e-12)
        assertEquals(1 - 0.7 * 0.7 * 0.7, FoodMath.binomUpper(1, 3, 0.3)!!, 1e-12)
        assertNull(FoodMath.binomUpper(1, 0, 0.3))
    }

    @Test fun cravingsFileAndUndo() {
        val l = FoodMath.parseCravings(FoodMath.cravingsText(listOf(30L, 10L, 20L)) + "junk\n")
        assertEquals(listOf(10L, 20L, 30L), l)
        assertEquals(listOf(10L, 20L), FoodMath.undo(l))
        assertEquals(emptyList<Long>(), FoodMath.undo(emptyList()))
    }

    // ------------------------------------------------------------ R12

    private val vitD = MedItem(1, "Vitamin D", MedKind.SUPP, listOf(8 * 60, 20 * 60), left = 10)
    private val tabA = MedItem(2, "Tablet A", MedKind.MED, listOf(9 * 60), setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), remind = true)

    @Test fun itemsAndDosesRoundTripAndNamesAreCleaned() {
        assertEquals(listOf(vitD, tabA), MedMath.parseItems(MedMath.itemsText(listOf(vitD, tabA))))
        val doses = listOf(MedDose(5, 1, true, 4), MedDose(3, 2, false))
        assertEquals(doses.sortedBy { it.t }, MedMath.parseDoses(MedMath.dosesText(doses)))
        assertEquals("Magnesium 200 mg", MedMath.clean("  Magnesium|  200 mg!! "))
        assertNull(MedMath.clean("|||"))
        assertEquals("08:00, 20:00, every day", vitD.schedule)
        assertEquals("09:00, Mon, Fri", tabA.schedule)
        assertEquals(14, vitD.perWeek)
        assertEquals(2, tabA.perWeek)
    }

    @Test fun addRefusesDuplicatesAndAFullList() {
        assertNull(MedMath.add(listOf(vitD), 9, "vitamin d", MedKind.SUPP, listOf(480), emptySet(), null))
        val n = MedMath.add(listOf(vitD), 9, "Zinc", MedKind.SUPP, listOf(1200, 480, 480, 5000), DayOfWeek.entries.toSet(), 30)!!
        assertEquals(listOf(480, 1200), n.times)
        assertTrue("all seven days = every day", n.everyDay)
        assertNull(MedMath.add(List(MedMath.MAX_ITEMS) { vitD.copy(id = it.toLong(), name = "N$it") }, 9, "Zinc", MedKind.SUPP, listOf(480), emptySet(), null))
    }

    @Test fun aDaysDosesAreTakenLateSkippedNotLoggedOrToTake() {
        val d = today // Wednesday: Tablet A is not planned
        val now = at(d, 21, 30)
        val doses = listOf(
            MedDose(at(d, 8, 5), 1, true, at(d, 8)), // on time
            MedDose(at(d, 21, 10), 1, true, at(d, 20)), // 70 min late
        )
        val day = MedMath.day(listOf(vitD, tabA), doses, d, now, zone)
        assertEquals(2, day.size)
        assertEquals(MedDoseState.TAKEN, day[0].state)
        assertEquals(MedDoseState.LATE, day[1].state)
        val skip = MedMath.day(listOf(vitD), listOf(MedDose(at(d, 8, 1), 1, false, at(d, 8))), d, now, zone)
        assertEquals(MedDoseState.SKIPPED, skip[0].state)
        assertEquals("20:00 is under 3 h ago", MedDoseState.OPEN, skip[1].state)
        val later = MedMath.day(listOf(vitD), emptyList(), d, at(d, 22, 59), zone)
        assertEquals(MedDoseState.MISSED, later[0].state)
        assertEquals(MedDoseState.OPEN, later[1].state)
        // a dose with no planned time is matched to the nearest within 3 h
        val extra = MedMath.day(listOf(vitD), listOf(MedDose(at(d, 9, 30), 1, true)), d, now, zone)
        assertEquals(MedDoseState.LATE, extra[0].state)
        assertEquals(MedDoseState.OPEN, extra[1].state)
        // Friday: Tablet A planned
        assertEquals(1, MedMath.dueOn(tabA, LocalDate.of(2026, 11, 20), zone).size)
        assertEquals(0, MedMath.dueOn(tabA, d, zone).size)
    }

    @Test fun aTapAnswersTheNextDoseStillToTake() {
        val d = today
        assertEquals(at(d, 8), MedMath.nextFor(vitD, emptyList(), at(d, 7), zone))
        assertEquals(at(d, 20), MedMath.nextFor(vitD, listOf(MedDose(at(d, 8), 1, true, at(d, 8))), at(d, 12), zone))
        assertNull("both logged: an extra", MedMath.nextFor(vitD, listOf(MedDose(at(d, 8), 1, true, at(d, 8)), MedDose(at(d, 20), 1, true, at(d, 20))), at(d, 21), zone))
    }

    @Test fun weekCountsPlannedTakenAndExtras() {
        val mon = LocalDate.of(2026, 11, 16)
        val now = at(today, 12)
        // Mon 08 + 20, Tue 08 + 20, Wed 08 = 5 planned so far; 3 taken (1 late), 1 skipped, 1 not logged; 1 extra
        val doses = listOf(
            MedDose(at(mon, 8), 1, true, at(mon, 8)), MedDose(at(mon, 21, 30), 1, true, at(mon, 20)),
            MedDose(at(mon.plusDays(1), 8), 1, false, at(mon.plusDays(1), 8)),
            MedDose(at(today, 8), 1, true, at(today, 8)), MedDose(at(today, 11), 1, true),
        )
        val c = MedMath.count(listOf(vitD), doses, mon, now, zone).single()
        assertEquals(5, c.planned)
        assertEquals(3, c.taken)
        assertEquals(1, c.late)
        assertEquals(1, c.skipped)
        assertEquals(1, c.missed)
        assertEquals(1, c.extra)
        assertEquals("3 of 5 taken this week, 1 late, 1 skipped, 1 not logged, 1 extra", MedMath.countWords(c))
    }

    @Test fun countLeftAndRunningLow() {
        assertEquals(5, MedMath.daysLeft(vitD)) // 10 left at 2 a day
        assertTrue(MedMath.low(vitD))
        assertFalse(MedMath.low(vitD.copy(left = 40)))
        assertNull(MedMath.daysLeft(tabA))
        val after = MedMath.countDose(listOf(vitD, tabA), 1, true, -1)
        assertEquals(9, after[0].left)
        assertNull(after[1].left)
        assertEquals("a skip does not count", 10, MedMath.countDose(listOf(vitD), 1, false, -1)[0].left)
        assertEquals(0, MedMath.countDose(listOf(vitD.copy(left = 0)), 1, true, -1)[0].left)
    }

    @Test fun remindersFindTheNextTimeAndWhatIsDueNow() {
        val on = vitD.copy(remind = true)
        val d = today
        assertEquals(at(d, 20), MedMath.nextReminder(listOf(on, tabA), emptyList(), at(d, 9), zone))
        // 20:00 already logged: tomorrow 08:00
        assertEquals(at(d.plusDays(1), 8), MedMath.nextReminder(listOf(on), listOf(MedDose(at(d, 19, 50), 1, true, at(d, 20))), at(d, 9), zone))
        // Tablet A alone: Friday 09:00
        assertEquals(at(LocalDate.of(2026, 11, 20), 9), MedMath.nextReminder(listOf(tabA), emptyList(), at(d, 9), zone))
        assertNull("no reminder on", MedMath.nextReminder(listOf(vitD), emptyList(), at(d, 9), zone))
        assertEquals(listOf(at(d, 20)), MedMath.dueNow(listOf(on), emptyList(), at(d, 20, 2), zone).map { it.due })
        // round 8 C-177 replaced "over 30 min ago: nothing": an alarm Android delivers 45 min late still shows the dose
        // (saying how late, MedMath.remindText), unless the last reminder already covered it; over LATE_MAX_MIN, nothing
        assertEquals(listOf(at(d, 20)), MedMath.dueNow(listOf(on), emptyList(), at(d, 20, 45), zone).map { it.due })
        assertTrue("covered by the 20:02 reminder", MedMath.dueNow(listOf(on), emptyList(), at(d, 20, 45), zone, MedMath.reach(at(d, 20, 2))).isEmpty())
        assertTrue("over 2 h late", MedMath.dueNow(listOf(on), emptyList(), at(d, 22, 30), zone).isEmpty())
    }

    @Test fun doseTimesFeedTheExperimentsAndCurves() {
        val u = FoodUi(true, items = listOf(vitD, tabA), doses = listOf(MedDose(30, 1, true), MedDose(10, 1, true), MedDose(20, 1, false), MedDose(40, 2, true)))
        assertEquals(mapOf("Vitamin D" to listOf(10L, 30L), "Tablet A" to listOf(40L)), FoodMath.doseTimes(u))
        // N9: each item gets a curve kind, its taps are the doses taken
        val kinds = Responses.kinds(listOf("Cold shower"), listOf("Vitamin D"))
        assertEquals(Responses.MED + "Vitamin D" to "Vitamin D", kinds.last())
        assertEquals(listOf(10L, 30L), Responses.tapsOf(Responses.MED + "Vitamin D", emptyList(), emptyList(), FoodMath.doseTimes(u)))
        assertEquals("older calls unchanged", 4, Responses.kinds(listOf("Cold shower")).size)
    }

    @Test fun anItemCanBeAnExperimentsHabitCheckedByItsDoses() {
        val start = today.minusDays(20)
        val e = Experiment(1, ExpHabit(HabitKind.DOSE, own = "Vitamin D"), ExpOutcome.SLEEP, ExpPlan(PlanKind.BLOCK), start)
        assertEquals("Take Vitamin D", e.habit.title)
        assertTrue(e.habit.doing)
        assertEquals(e.habit, ExpHabit.parse(e.habit.code()))
        val normal = (0 until 20).map { start.plusDays(it.toLong()) }.first { e.armOf(it) == Arm.NORMAL }
        val test = (0 until 20).map { start.plusDays(it.toLong()) }.first { e.armOf(it) == Arm.TEST }
        val doses = mapOf("Vitamin D" to listOf(at(normal, 8), at(test, 8)))
        val i = ExpCheckIn(zone, today, emptyMap(), doses = doses)
        assertEquals(Kept.KEPT, ExpMath.check(e, test, i)!!.kept)
        assertEquals(Arm.TEST, e.armOf(test.plusDays(1)))
        assertEquals(Kept.NOT, ExpMath.check(e, test.plusDays(1), i)!!.kept)
        assertEquals("taken on a normal day: left out", Kept.NOT, ExpMath.check(e, normal, i)!!.kept)
        assertEquals(Arm.NORMAL, e.armOf(normal.plusDays(1)))
        assertEquals(Kept.KEPT, ExpMath.check(e, normal.plusDays(1), i)!!.kept)
        assertTrue(ExpMath.check(e, test, i)!!.src.startsWith("dose log"))
    }

    // ------------------------------------------------------------ privacy: never in an AI request

    @Test fun noItemDoseOrCravingCanReachAnAiRequest() {
        val names = listOf("Tablet A", "Magnesium Glycinate", "Vitamin D")
        val food = FoodUi(
            true, cravings = listOf(at(today, 15), at(today, 16)),
            items = names.mapIndexed { i, n -> MedItem(i + 1L, n, MedKind.MED, listOf(480)) },
            doses = (1..3L).map { MedDose(at(today, 8), it, true, at(today, 8)) },
        )
        val days = (0 until 21).map { k -> DayRec(today.minusDays(k.toLong()), steps = 7000 + k * 10, rest = 58.0, hrv = 45.0, kcal = 2100.0) }
        val habits = listOf(at(today, 9) to "coffee")
        val s = UiState().copy(out = OutUi(food = food), phone = UiState().phone.copy(habits = habits))
        val input = AiInput.from(s, days, emptyMap(), today, zone)
        val qs = AiQuestions.PRESETS.map { AiQ.Preset(it) } + AiQ.Preset(AiQuestions.TODAY) + AiQ.Free("what helps my sleep")
        for (q in qs) {
            val text = Json.write(AiMask.build(q, input).first).lowercase()
            for (n in names) assertFalse("${q.key}: $n", text.contains(n.lowercase()))
            for (w in listOf("dose", "craving", "medicine", "supplement", "tablet")) assertFalse("${q.key}: $w", text.contains(w))
        }
    }
}

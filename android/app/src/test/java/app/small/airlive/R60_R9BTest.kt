package app.small.airlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Critic round 9: P-124 partly (a closed band-then-phone day lost on the common cold-start morning), C-179 (a dose held
 * back more than 2 h dropped without a word) and P-129 (the morning ratings held readiness for 9 h). Each fix has its
 * before-and-after pair: the new case, and the old good case the previous rule protected. Made-up numbers only.
 */
class R60_R9BTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("UTC")
    private val d: LocalDate = LocalDate.of(2026, 12, 16)
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = Instant.ofEpochMilli(ms(day, h, m))

    @After fun midnightAgain() { DayClock.endMin = 0 }

    // ---------------------------------------------------------------- P-124: the cold-start morning after the band synced

    /**
     * The phone's counter: 92,000 at midnight, 100,000 at 18:00 (the band stops: flat), 104,000 at 22:00, 105,000 at 23:55
     * (5,000 after the band), nothing overnight, 105,300 at 08:00 the next day.
     */
    private val samples = listOf(
        CounterSample(ms(d, 0), 92_000), CounterSample(ms(d, 18), 100_000), CounterSample(ms(d, 22), 104_000),
        CounterSample(ms(d, 23, 55), 105_000), CounterSample(ms(d.plusDays(1), 7), 105_000), CounterSample(ms(d.plusDays(1), 8), 105_300),
    )

    private fun store(name: String): Pair<File, Archive> = tmp.newFolder(name).let { it to Archive(it, zone).also { a -> a.load() } }

    /** The band's read as the state holds it: today's steps so far and the end of its newest steps record. */
    private fun read(steps: Long, newest: Instant) =
        UiState(history = BandDay(null, emptyMap(), steps = steps, stepsNewest = newest, readAt = newest.plusSeconds(600)))

    /** A store with two days at the 10,000 goal before [d], and [d]'s band count: 7,000 to 18:00. */
    private fun week(name: String): Pair<File, Archive> = store(name).also { (_, a) ->
        a.put(DayRec(d.minusDays(2), steps = 10_500))
        a.put(DayRec(d.minusDays(1), steps = 11_000))
        a.put(DayRec(d, steps = 7_000))
    }

    @Test fun p124AColdStartAfterTheBandSyncedTheNextDayKeepsTheDayAt12000() {
        val (dir, a) = week("cold")
        // D, 23:55, Air Live open (the last refresh before Android kills it overnight): MOVE shows 12,000, goal reached
        val evening = PhoneDaysStore.window(read(7_000, at(d, 18)), a, samples, d, zone, ms(d, 23, 55))
        assertEquals(12_000, evening.getValue(d).total)
        PhoneDaysStore.keep(a, evening, d)
        // D+1, 08:00: a cold start (no read yet: history null), then the read (the band synced at 07:20 with D+1's steps)
        val cold = PhoneDaysStore.window(UiState(), a, samples, d.plusDays(1), zone, ms(d.plusDays(1), 8))
        assertEquals("no read yet: the band's count alone for D", 7_000, cold.getValue(d).total)
        PhoneDaysStore.keep(a, cold, d.plusDays(1))
        a.put(DayRec(d, steps = 7_000))
        a.put(DayRec(d.plusDays(1), steps = 300))
        val synced = PhoneDaysStore.window(read(300, at(d.plusDays(1), 7, 20)), a, samples, d.plusDays(1), zone, ms(d.plusDays(1), 8, 1))
        assertEquals("the band covers D now: its count alone in the window", 7_000, synced.getValue(d).total)
        PhoneDaysStore.keep(a, synced, d.plusDays(1))
        // D stays 12,000: the day line, WEEK and MOVE, Records' most steps, the streak and the goal
        assertEquals(12_000, a.day(d)!!.stepsAll)
        assertEquals("the phone's part from 18:00", 18 * 60, a.day(d)!!.mergedFrom)
        val by = GoalDays.steps(UiState(phoneDays = synced), a.stored(), null, zone)
        assertEquals("WEEK and MOVE", 12_000, by[d])
        assertTrue("the 10,000 goal stays met", GoalDays.met(by[d], 10_000))
        val r = Insights.records(a.stored(), d.plusDays(1), goal = 10_000, phone = synced.mapValues { it.value.total ?: 0 })!!
        assertEquals("Records' most steps", d to 12_000, r.steps)
        assertEquals("the streak runs through D", 3, r.current)
        // and after a reload
        assertEquals(12_000, Archive(dir, zone).also { it.load() }.day(d)!!.stepsAll)
    }

    @Test fun p124TodaysBandThenPhoneTotalIsKeptAsItGoesAndALaterHigherBandCountWins() {
        val (_, a) = week("today")
        val at22 = PhoneDaysStore.window(read(7_000, at(d, 18)), a, samples, d, zone, ms(d, 22))
        PhoneDaysStore.keep(a, at22, d)
        assertEquals(11_000, a.day(d)!!.merged)
        val at2355 = PhoneDaysStore.window(read(7_000, at(d, 18)), a, samples, d, zone, ms(d, 23, 55))
        PhoneDaysStore.keep(a, at2355, d)
        assertEquals("updated as it goes", 12_000, a.day(d)!!.merged)
        assertEquals(12_000, a.day(d)!!.stepsAll)
        // the band charged and synced the same evening, its newest record at 23:58, nothing on the phone after it: the
        // band's 7,200 never undercuts the kept 12,000 (the band was off 18:00 to 23:30)
        a.put(DayRec(d, steps = 7_200))
        val resync = PhoneDaysStore.window(read(7_200, at(d, 23, 58)), a, samples, d, zone, ms(d, 23, 59))
        assertEquals(7_200, resync.getValue(d).total)
        PhoneDaysStore.keep(a, resync, d)
        assertEquals(12_000, a.day(d)!!.stepsAll)
        // a later band count above it wins (the band had counted the evening after all): the higher, never both added
        a.put(DayRec(d, steps = 12_400))
        assertEquals(12_400, a.day(d)!!.stepsAll)
    }

    @Test fun c151OldGoodCaseTodaysWholeDayPhoneCountIsNeverKept() {
        // a cold start on D itself (no read yet): the window shows today as the phone's count from midnight (13,000)
        val (_, a) = week("c151today")
        val cold = PhoneDaysStore.window(UiState(), a, samples, d, zone, ms(d, 23, 55))
        assertEquals("the phone's whole day", 13_000, cold.getValue(d).total)
        PhoneDaysStore.keep(a, cold, d)
        assertNull("never kept on a band day", a.day(d)!!.merged)
        assertEquals(7_000, a.day(d)!!.stepsAll)
        // a day with no band line yet: today's phone count is not kept either (a closed day keeps it, as before)
        val (_, b) = store("phoneToday")
        PhoneDaysStore.keep(b, PhoneDaysStore.window(UiState(), b, samples, d, zone, ms(d, 23, 55)), d)
        assertNull(b.day(d))
        PhoneDaysStore.keep(b, PhoneDaysStore.window(UiState(), b, samples, d.plusDays(1), zone, ms(d.plusDays(1), 8)), d.plusDays(1))
        assertEquals("closed: the phone-only day keeps its count", 13_000, b.day(d)!!.stepsAll)
    }

    // ---------------------------------------------------------------- C-179: a dose held back more than 2 h is never silent

    private val tablet = MedItem(1, "Made-up tablet", MedKind.MED, listOf(8 * 60), remind = true)
    private val iron = MedItem(2, "Made-up iron", MedKind.SUPP, listOf(7 * 60, 9 * 60), remind = true)
    /** The last run: last evening's reminder at 21:00. */
    private val lastRun = MedMath.reach(ms(d.minusDays(1), 21))

    @Test fun c179ADoseHeldBackOver2HoursShowsAsOneLine() {
        val now = ms(d, 10, 30) // the 08:00 alarm comes at 10:30
        assertTrue("the finding: no card (over LATE_MAX_MIN)", MedMath.dueNow(listOf(tablet), emptyList(), now, zone, lastRun).isEmpty())
        val m = MedMath.missed(listOf(tablet), emptyList(), now, zone, lastRun)
        assertEquals(listOf(ms(d, 8)), m.map { it.due })
        assertEquals(
            "1 dose missed" to "Made-up tablet 08:00: no reminder came in time (the phone was off or Android held it back). Open Medicines to log it.",
            MedMath.missedText(m, now, zone),
        )
    }

    @Test fun c179SeveralHeldBackDosesShowAsOneLineAndADoseInside2HoursKeepsItsLateCard() {
        val now = ms(d, 10, 30)
        val items = listOf(tablet, iron)
        // iron 07:00 and the tablet 08:00 held back over 2 h: one line; iron 09:00 is 1 h 30 m late: its own card
        assertEquals(listOf(ms(d, 9)), MedMath.dueNow(items, emptyList(), now, zone, lastRun).map { it.due })
        assertEquals("The reminder you set, ${Fmt.dur(90)} late: Android held it back. Taken or Skip logs it.", MedMath.remindText(ms(d, 9), now))
        val m = MedMath.missed(items, emptyList(), now, zone, lastRun)
        assertEquals(listOf(ms(d, 7), ms(d, 8)), m.map { it.due })
        assertEquals("2 doses missed", MedMath.missedText(m, now, zone)!!.first)
        assertTrue(MedMath.missedText(m, now, zone)!!.second.startsWith("Made-up iron 07:00, Made-up tablet 08:00: "))
        assertTrue(MedMath.missedText(m, now, zone)!!.second.endsWith("Open Medicines to log them."))
    }

    @Test fun c179NothingShowsTwice() {
        val items = listOf(tablet, iron)
        val now = ms(d, 10, 30)
        val reach = MedMath.reach(now)
        // the next run (the 09:00 iron alarm is past; say the next item's at 13:00): neither the line nor a card again
        assertTrue(MedMath.missed(items, emptyList(), ms(d, 13), zone, reach).isEmpty())
        assertTrue(MedMath.dueNow(items, emptyList(), ms(d, 13), zone, reach).isEmpty())
        // the same run's card and line never share a dose
        val cards = MedMath.dueNow(items, emptyList(), now, zone, lastRun).map { it.due }.toSet()
        assertTrue(MedMath.missed(items, emptyList(), now, zone, lastRun).none { it.due in cards })
    }

    @Test fun c179ThePhoneOffForDaysIsOneLineNamingTheFirstThree() {
        // off from 21:00 three evenings back to 10:30: the tablet at 08:00 and iron at 07:00 and 09:00 on each of three days
        val now = ms(d, 10, 30)
        val since = MedMath.reach(ms(d.minusDays(3), 21))
        val m = MedMath.missed(listOf(tablet, iron), emptyList(), now, zone, since)
        assertEquals(8, m.size) // 3 days x 3 doses, less today's 09:00 iron (inside 2 h: its card)
        val (title, text) = MedMath.missedText(m, now, zone)!!
        assertEquals("8 doses missed", title)
        val day1 = Fmt.weekday(d.minusDays(2))
        assertTrue(text, text.startsWith("Made-up iron $day1 07:00, Made-up tablet $day1 08:00, Made-up iron $day1 09:00 and 5 more: "))
        // a week back at most: a phone off for a month is still one line, of the last 7 days
        assertTrue(MedMath.missed(listOf(tablet), emptyList(), now, zone, MedMath.reach(ms(d.minusDays(30), 21))).size <= 7)
    }

    @Test fun c179OldGoodCasesOnTimeLoggedSwitchedOffAndTheFirstRunAfterTheUpdate() {
        // on time (08:02): its card as before, and no missed line
        assertEquals(listOf(ms(d, 8)), MedMath.dueNow(listOf(tablet), emptyList(), ms(d, 8, 2), zone, lastRun).map { it.due })
        assertNull(MedMath.missedText(MedMath.missed(listOf(tablet), emptyList(), ms(d, 8, 2), zone, lastRun), ms(d, 8, 2), zone))
        // 45 min late: the round-8 card saying how late, no line
        assertEquals(1, MedMath.dueNow(listOf(tablet), emptyList(), ms(d, 8, 45), zone, lastRun).size)
        assertTrue(MedMath.missed(listOf(tablet), emptyList(), ms(d, 8, 45), zone, lastRun).isEmpty())
        // logged already, or its reminder off: never in the line
        val logged = listOf(MedDose(ms(d, 7, 55), 1, true, ms(d, 8)))
        assertTrue(MedMath.missed(listOf(tablet), logged, ms(d, 10, 30), zone, lastRun).isEmpty())
        assertTrue(MedMath.missed(listOf(tablet.copy(remind = false)), emptyList(), ms(d, 10, 30), zone, lastRun).isEmpty())
        // the first run after the update (no reach kept): no line (it cannot tell what an older build reminded)
        assertTrue(MedMath.missed(listOf(tablet), emptyList(), ms(d, 10, 30), zone, null).isEmpty())
    }

    // ---------------------------------------------------------------- P-129: the morning ratings hold readiness 5 h from the wake

    private fun s(a: Instant, b: Instant): Sleep {
        val bed = java.time.Duration.between(a, b).toMinutes().toInt()
        return Sleep(a, b, bed, bed / 6, bed / 2, bed - bed / 6 - bed / 2, 0)
    }

    private val ready = Readiness(74, "Ready", emptyList(), d, 14)

    @Test fun p129A0705WakerSeesTheScoreAt1215() {
        val year = listOf(DayRec(d, night = s(at(d.minusDays(1), 23), at(d, 7, 5))))
        assertEquals(5 * 60, Brief.RATE_MIN)
        assertTrue("asked in their morning", Brief.rateFirst(OutUi(), ready, ms(d, 9), zone, year))
        assertTrue(Brief.rateFirst(OutUi(), ready, ms(d, 12, 4), zone, year))
        assertFalse("the score shows at 12:15 (round 8: held to 16:05)", Brief.rateFirst(OutUi(), ready, ms(d, 12, 15), zone, year))
    }

    @Test fun p129C176OldGoodCaseHis1330WakeIsStillAskedAfterHeWakes() {
        val year = listOf(DayRec(d, night = s(at(d, 5), at(d, 13, 30))))
        assertFalse("not before the user woke", Brief.rateFirst(OutUi(), ready, ms(d, 12), zone, year))
        assertTrue(Brief.rateFirst(OutUi(), ready, ms(d, 14), zone, year))
        assertTrue(Brief.rateFirst(OutUi(), ready, ms(d, 18, 29), zone, year))
        assertFalse(Brief.rateFirst(OutUi(), ready, ms(d, 18, 30), zone, year))
        // nothing known yet: 03:00 to noon, as before
        assertTrue(Brief.rateFirst(OutUi(), ready, ms(d, 8), zone, emptyList()))
        assertFalse(Brief.rateFirst(OutUi(), ready, ms(d, 12), zone, emptyList()))
    }
}

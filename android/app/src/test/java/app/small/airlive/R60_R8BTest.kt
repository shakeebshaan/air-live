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
 * Critic round 8, groups 2 and 3: data that breaks streaks (P-124 a band-then-phone day's total, C-175 a night broken
 * across a 04:00 day end, C-152 back to bed after a short night, C-149 woke before the alarm) and their day, not the clock
 * (C-176 the morning ratings window, C-177 a medicine reminder Android delivers late). Each fix has its before-and-after
 * pair: the new case, and the old good case the previous rule protected. Made-up numbers only.
 */
class R60_R8BTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("UTC")
    private val d: LocalDate = LocalDate.of(2026, 12, 16)
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = Instant.ofEpochMilli(ms(day, h, m))

    @After fun midnightAgain() { DayClock.endMin = 0 }

    // ---------------------------------------------------------------- P-124: a closed band day keeps its band-then-phone total

    /** The phone's counter: 92,000 at midnight, 100,000 at 18:00 (the band stops), 105,000 at the next midnight (5,000 after it). */
    private val samples = listOf(
        CounterSample(ms(d, 0), 92_000), CounterSample(ms(d, 18), 100_000), CounterSample(ms(d.plusDays(1), 0), 105_000),
        CounterSample(ms(d.plusDays(1), 9), 106_200),
    )

    private fun store(name: String): Pair<File, Archive> = tmp.newFolder(name).let { it to Archive(it, zone).also { a -> a.load() } }

    @Test fun p124TheBandStopsAt18AndThePhoneCountsOnTheDayStays12000AfterTheBandSyncs() {
        val (dir, a) = store("p124")
        a.put(DayRec(d, steps = 7_000)) // the band's count: 7,000 to 18:00, then flat / charging
        // after midnight, before the band syncs again: the band's newest steps end at 18:00 on that day
        val night = StepsMerge.window(a.stored(), null, ms(d, 18), samples, d.plusDays(1), zone, ms(d.plusDays(1), 1))
        assertEquals("band then phone", 12_000, night.getValue(d).total)
        PhoneDaysStore.keep(a, night, d.plusDays(1))
        assertEquals(12_000, a.day(d)!!.merged)
        assertEquals("the phone's part starts at 18:00", 18 * 60, a.day(d)!!.mergedFrom)
        assertEquals(12_000, a.day(d)!!.stepsAll)
        // the band syncs the next morning: the window shows the band's alone for that day now
        val synced = StepsMerge.window(a.stored(), 1_200, ms(d.plusDays(1), 8, 55), samples, d.plusDays(1), zone, ms(d.plusDays(1), 9))
        assertEquals(7_000, synced.getValue(d).total)
        PhoneDaysStore.keep(a, synced, d.plusDays(1))
        assertEquals("the kept total stays", 12_000, a.day(d)!!.stepsAll)
        val by = RlWeekVs.merged(a.stored(), synced).associateBy { it.date }
        assertEquals("MOVE, WEEK, Records and the streak read 12,000", 12_000, by.getValue(d).steps)
        assertTrue("the 10,000 goal stays met", GoalDays.met(by.getValue(d).steps, 10_000))
        // after a reload (the clean-up runs at each load) and through the file
        val again = Archive(dir, zone).also { it.load() }
        assertEquals(12_000, again.day(d)!!.stepsAll)
        assertEquals(DayRec(d, steps = 7_000, merged = 12_000, mergedFrom = 1_080), DayRec.parse(again.day(d)!!.line()))
        // a later band count above the kept total wins (the band had counted the evening after all)
        a.put(DayRec(d, steps = 12_300))
        assertEquals(12_300, a.day(d)!!.stepsAll)
    }

    @Test fun c151OldGoodCaseAWholeDayPhoneCountIsNeverKeptOnABandDay() {
        // the band covered the day (its newest steps are past the day): the band's alone, nothing kept
        val (_, a) = store("c151")
        a.put(DayRec(d, steps = 8_600))
        val covered = StepsMerge.window(a.stored(), 1_200, ms(d.plusDays(1), 8), samples, d.plusDays(1), zone, ms(d.plusDays(1), 9))
        PhoneDaysStore.keep(a, covered, d.plusDays(1))
        assertNull(a.day(d)!!.merged)
        assertEquals(8_600, a.day(d)!!.stepsAll)
        // a whole-day phone count (the phone's part from the day's start: the cold start's) on a band day: never kept, and
        // one found is cleared
        a.put(DayRec(d, steps = 8_600, merged = 13_000, mergedFrom = 0))
        assertEquals("a whole-day count is not the day's total", 8_600, a.day(d)!!.stepsAll)
        assertEquals(1, a.keepMerged(mapOf(d to DaySteps(d, band = 8_600, phone = 13_000, phoneFrom = DayClock.startMs(d, zone))), d.plusDays(1)))
        assertNull(a.day(d)!!.merged)
        // a total kept by a build before this one (no start written) on a band day reads as the whole day: cleared at load
        val (dir, b) = store("old")
        b.put(DayRec(d, steps = 8_600, merged = 9_312))
        b.save()
        assertEquals(8_600, Archive(dir, zone).also { it.load() }.day(d)!!.stepsAll)
        assertNull(Archive(dir, zone).also { it.load() }.day(d)!!.merged)
        // a phone-only day keeps its count; when the band's steps for it arrive later, that whole-day count goes
        val (_, c) = store("phoneOnly")
        val phoneOnly = StepsMerge.window(c.stored(), null, ms(d.minusDays(1), 22), samples, d.plusDays(1), zone, ms(d.plusDays(1), 1))
        assertEquals("phone only from midnight", 13_000, phoneOnly.getValue(d).total)
        PhoneDaysStore.keep(c, phoneOnly, d.plusDays(1))
        assertEquals(13_000, c.day(d)!!.stepsAll)
        assertEquals(0, c.day(d)!!.mergedFrom)
        c.put(DayRec(d, steps = 8_600))
        val later = StepsMerge.window(c.stored(), 1_200, ms(d.plusDays(1), 8), samples, d.plusDays(1), zone, ms(d.plusDays(1), 9))
        PhoneDaysStore.keep(c, later, d.plusDays(1))
        assertNull(c.day(d)!!.merged)
        assertEquals(8_600, c.day(d)!!.stepsAll)
    }

    // ---------------------------------------------------------------- C-175 / C-153: a night broken across a 04:00 day end

    private fun s(a: Instant, b: Instant, awake: Int = 0): Sleep {
        val bed = java.time.Duration.between(a, b).toMinutes().toInt()
        return Sleep(a, b, bed - awake, bed / 6, bed / 2, bed - awake - bed / 6 - bed / 2, awake)
    }

    @Test fun c175HisLateNightBrokenAcross0400IsOneNightOnOneDay() {
        DayClock.endMin = 240
        val own = s(at(d.minusDays(1), 5), at(d.minusDays(1), 13, 30)) // the day before's own night
        val a = s(at(d, 1), at(d, 3, 30))
        val b = s(at(d, 4, 40), at(d, 11))
        val all = listOf(own, a, b)
        val n = DayMath.nightAndNaps(d, zone, all).first!!
        assertEquals(at(d, 1), n.start)
        assertEquals(at(d, 11), n.end)
        assertEquals("8 h 50 m asleep", 8 * 60 + 50, n.asleep)
        assertEquals("the 1 h 10 m up counted awake (C-153's rule)", 70, n.awake)
        // the day before keeps its own night: no minutes lost, none counted twice
        val before = DayMath.nightAndNaps(d.minusDays(1), zone, all).first!!
        assertEquals(own, before)
        assertEquals("the debt sees every minute once", own.asleep + a.asleep + b.asleep, before.asleep + n.asleep)
        // the history's night (Last night) is the same
        assertEquals(n, BandHistory.nightOf(all, DayClock.startOf(d, zone), zone))
        // the same night at midnight: one night too (C-153's old good case)
        DayClock.endMin = 0
        assertEquals(n, DayMath.nightAndNaps(d, zone, all).first)
    }

    @Test fun c175A2300To0200Then0450To0700NightAt0400IsTheSameAsAtMidnight() {
        val own = s(at(d.minusDays(2), 23), at(d.minusDays(1), 7))
        val a = s(at(d.minusDays(1), 23), at(d, 2))
        val b = s(at(d, 4, 50), at(d, 7))
        val all = listOf(own, a, b)
        val midnight = DayMath.nightAndNaps(d, zone, all).first!!
        assertEquals(at(d.minusDays(1), 23), midnight.start)
        DayClock.endMin = 240
        val late = DayMath.nightAndNaps(d, zone, all).first!!
        assertEquals("one night, as at midnight", midnight, late)
        assertEquals(170, late.awake)
        assertEquals(own, DayMath.nightAndNaps(d.minusDays(1), zone, all).first)
    }

    @Test fun c175OldGoodCasesADaysOwnNightNeverMovesAndPiecesFarApartStayApart() {
        DayClock.endMin = 240
        // the piece is the day before's only night: it stays there (counted once), the day keeps its own
        val a = s(at(d, 1), at(d, 3, 30))
        val b = s(at(d, 4, 40), at(d, 11))
        assertEquals(a, DayMath.nightAndNaps(d.minusDays(1), zone, listOf(a, b)).first)
        assertEquals(b, DayMath.nightAndNaps(d, zone, listOf(a, b)).first)
        // midnight: a sick day's sleep joined into its night (05:00-18:30) is not glued to the next night 2.5 h later
        DayClock.endMin = 0
        val m1 = s(at(d.minusDays(1), 5), at(d.minusDays(1), 13, 30))
        val m2 = s(at(d.minusDays(1), 15), at(d.minusDays(1), 18, 30))
        val next = s(at(d.minusDays(1), 21), at(d, 7))
        val all = listOf(m1, m2, next)
        assertEquals(next, DayMath.nightAndNaps(d, zone, all).first)
        assertEquals(at(d.minusDays(1), 5), DayMath.nightAndNaps(d.minusDays(1), zone, all).first!!.start)
        assertEquals(at(d.minusDays(1), 18, 30), DayMath.nightAndNaps(d.minusDays(1), zone, all).first!!.end)
        // a 3 h 30 m gap stays two sleeps (R60_5Test's rule)
        val x = s(at(d, 1), at(d, 3, 30))
        val y = s(at(d, 7), at(d, 11))
        assertEquals(y, DayMath.nightAndNaps(d, zone, listOf(x, y)).first)
    }

    // ---------------------------------------------------------------- C-152: back to bed after a short night

    private val steps: (Instant) -> Int = { t -> if (t.isBefore(at(d, 13))) 1_500 else 200 }

    @Test fun c152BackToBedWithin2HoursJoinsTheShortNightAndSettles() {
        val night = s(at(d, 5), at(d, 7, 40), awake = 10)
        val back = s(at(d, 9, 30), at(d, 10, 30), awake = 5)
        for (now in listOf(at(d, 11), at(d, 15), at(d, 23))) {
            val (n, naps) = DayMath.nightAndNaps(d, zone, listOf(night, back), now, steps)
            assertEquals("at $now: one night 05:00-10:30, never held", at(d, 5), n?.start)
            assertEquals(at(d, 10, 30), n!!.end)
            assertEquals("the 110 min up counted awake", 10 + 5 + 110, n.awake)
            assertEquals(night.asleep + back.asleep, n.asleep)
            assertTrue("not also a nap", naps.isEmpty())
        }
        assertEquals(at(d, 10, 30), BandHistory.nightOf(listOf(night, back), DayClock.startOf(d, zone), zone, at(d, 11), steps)?.end)
    }

    @Test fun c152OldGoodCasesANapHoursLaterAndANapAfterALongNightStayNaps() {
        val night = s(at(d, 5), at(d, 7, 40), awake = 10)
        val nap = s(at(d, 13), at(d, 14), awake = 5)
        val (n, naps) = DayMath.nightAndNaps(d, zone, listOf(night, nap), at(d, 15), steps)
        assertEquals(night, n)
        assertEquals(listOf(nap), naps)
        val long = s(at(d, 1), at(d, 9), awake = 20)
        val late = s(at(d, 10), at(d, 11), awake = 5)
        val (n2, naps2) = DayMath.nightAndNaps(d, zone, listOf(long, late), at(d, 12), steps)
        assertEquals(long, n2)
        assertEquals(listOf(late), naps2)
    }

    // ---------------------------------------------------------------- C-149: woke before the alarm

    private val need = 480

    @Test fun c149UpAt1100WithA1300AlarmStillSetIsNotLightsOut6h55mAgo() {
        val now = ms(d, 11)
        val alarm = ms(d, 13)
        val upAt = ms(d, 11) // last night 04:05-11:00
        assertEquals("the finding: the alarm counted", alarm, Brief.tonightAlarm(alarm, need, 13 * 60 + 30, now, zone))
        assertNull(Brief.tonightAlarm(alarm, need, 13 * 60 + 30, now, zone, upAt))
        val o = Eve.opportunity(alarm, need, null, 13 * 60 + 30, 14, now, zone, upAt = upAt)!!
        assertEquals("tomorrow's usual wake", ms(d.plusDays(1), 13, 30), o.wakeAt)
        assertFalse(o.fromAlarm)
        assertTrue("lights out is ahead, never hours ago", o.lightsOut > now)
        // the day lines give it: the night that ended today
        val year = listOf(DayRec(d, night = s(at(d, 4, 5), at(d, 11))))
        assertEquals(upAt, Brief.upAt(year, d))
        // no alarm: the usual 13:30 still to come is tomorrow's once the user is up from last night
        assertEquals(ms(d.plusDays(1), 13, 30), Eve.opportunity(null, need, null, 13 * 60 + 30, 14, now, zone, upAt = upAt)!!.wakeAt)
    }

    @Test fun c149OldGoodCasesTheLateNightKeepsTheAlarmAndAnEarlyWakerGetsTomorrow() {
        // still up at 03:00 with a 12:30 alarm, last night ended yesterday 13:30: the alarm is tonight's wake (round 6)
        val alarm = ms(d, 12, 30)
        assertEquals(alarm, Brief.tonightAlarm(alarm, need, 13 * 60 + 30, ms(d, 3), zone, upAt = ms(d.minusDays(1), 13, 30)))
        assertEquals(alarm, Eve.opportunity(alarm, need, null, 13 * 60 + 30, 14, ms(d, 3), zone, upAt = ms(d.minusDays(1), 13, 30))!!.wakeAt)
        // a 07:00 sleeper at 08:00 with a 09:30 alarm: a reminder (round 7)
        assertNull(Brief.tonightAlarm(ms(d, 9, 30), need, 7 * 60, ms(d, 8), zone, upAt = ms(d, 7)))
        // a 07:00 sleeper up early at 05:30: tomorrow's 07:00, not "lights out 22:35, 7 h ago"
        val early = Eve.opportunity(null, need, null, 7 * 60, 14, ms(d, 6), zone, upAt = ms(d, 5, 30))!!
        assertEquals(ms(d.plusDays(1), 7), early.wakeAt)
        assertEquals("without a night yet: today's 07:00 as before", ms(d, 7), Eve.opportunity(null, need, null, 7 * 60, 14, ms(d, 6), zone)!!.wakeAt)
        // an alarm far enough off for the need counts whatever the night
        assertEquals(ms(d, 23), Brief.tonightAlarm(ms(d, 23), need, 7 * 60, ms(d, 8), zone, upAt = ms(d, 7)))
    }

    // ---------------------------------------------------------------- C-176: the morning ratings follow their day

    private val ready = Readiness(74, "Ready", emptyList(), d, 14)

    @Test fun c176A1330WakeIsAskedFromHisWake() {
        val o = OutUi()
        val year = listOf(DayRec(d, night = s(at(d, 5), at(d, 13, 30))))
        assertFalse("the finding: 14:00 was never asked", Brief.rateFirst(o, ready, ms(d, 14), zone))
        assertTrue(Brief.rateFirst(o, ready, ms(d, 14), zone, year))
        // round 9 P-129: for 5 h from their wake (13:30 to 18:30; round 8 held it 9 h, to 22:30)
        assertTrue(Brief.rateFirst(o, ready, ms(d, 18, 29), zone, year))
        assertFalse(Brief.rateFirst(o, ready, ms(d, 18, 30), zone, year))
        assertFalse("not before the user woke", Brief.rateFirst(o, ready, ms(d, 12), zone, year))
        // before the night syncs: from their usual wake (the kept plan)
        val kept = OutUi(prefs = mapOf(EveKeys.PLAN to "480,20,0,14,810,14,0,0"))
        assertTrue(Brief.rateFirst(kept, ready, ms(d, 14), zone, emptyList()))
        assertFalse(Brief.rateFirst(kept, ready, ms(d, 8), zone, emptyList()))
        // with a 04:00 day end: never at 03:00-03:59 for a morning not come yet (the lived day's night ended at 13:30)
        DayClock.endMin = 240
        val yday = Readiness(74, "Ready", emptyList(), d.minusDays(1), 14)
        val y2 = listOf(DayRec(d.minusDays(1), night = s(at(d.minusDays(1), 5), at(d.minusDays(1), 13, 30))))
        assertFalse(Brief.rateFirst(o, yday, ms(d, 3, 30), zone, y2))
        assertTrue(Brief.rateFirst(o, ready, ms(d, 14), zone, year))
    }

    @Test fun c176OldGoodCaseA0700WakeIsStillAskedInTheMorning() {
        val o = OutUi()
        val year = listOf(DayRec(d, night = s(at(d.minusDays(1), 23), at(d, 7))))
        for (h in listOf(7 to 30, 8 to 0, 11 to 59)) assertTrue("at $h", Brief.rateFirst(o, ready, ms(d, h.first, h.second), zone, year))
        assertFalse("round 9 P-129: the score shows from noon again (round 8: 16:00)", Brief.rateFirst(o, ready, ms(d, 12, 1), zone, year))
        assertFalse(Brief.rateFirst(o, ready, ms(d, 6), zone, year))
        // nothing known yet (no night, no plan): 03:00 to noon, as before
        assertTrue(Brief.rateFirst(o, ready, ms(d, 8), zone, emptyList()))
        assertFalse(Brief.rateFirst(o, ready, ms(d, 14), zone, emptyList()))
        // rated, skipped or switched off: never
        assertFalse(Brief.rateFirst(OutUi(prefs = mapOf(BoardKeys.U2_OFF to "1")), ready, ms(d, 8), zone, year))
        assertFalse(Brief.rateFirst(OutUi(prefs = mapOf(BoardKeys.U2_SKIP to d.toString())), ready, ms(d, 8), zone, year))
    }

    // ---------------------------------------------------------------- C-177: a reminder Android delivers late

    private val med = MedItem(1, "Made-up tablet", MedKind.MED, listOf(8 * 60), remind = true)

    @Test fun c177An0800DoseWhoseAlarmLandsAt0840IsPostedSayingHowLate() {
        val now = ms(d, 8, 40)
        val lastRun = MedMath.reach(ms(d.minusDays(1), 21)) // last evening's reminder
        assertTrue("the finding: the old 30-minute window drops it", ms(d, 8) < now - 30 * 60_000L)
        val due = MedMath.dueNow(listOf(med), emptyList(), now, zone, lastRun)
        assertEquals(listOf(ms(d, 8)), due.map { it.due })
        assertEquals("The reminder you set, ${Fmt.dur(40)} late: Android held it back. Taken or Skip logs it.", MedMath.remindText(ms(d, 8), now))
        // nothing twice: the next run (another item's, at 09:10) does not post it again
        assertTrue(MedMath.dueNow(listOf(med), emptyList(), ms(d, 9, 10), zone, MedMath.reach(now)).isEmpty())
        // the first run after the update (no reach kept yet) catches it too
        assertEquals(1, MedMath.dueNow(listOf(med), emptyList(), now, zone).size)
    }

    @Test fun c177OldGoodCasesOnTimeReadsAsBeforeLoggedNeverAndNoFloodAfterHoursOff() {
        val lastRun = MedMath.reach(ms(d.minusDays(1), 21))
        assertEquals(listOf(ms(d, 8)), MedMath.dueNow(listOf(med), emptyList(), ms(d, 8, 2), zone, lastRun).map { it.due })
        assertEquals("The reminder you set. Taken or Skip logs it.", MedMath.remindText(ms(d, 8), ms(d, 8, 2)))
        // a dose logged already is never reminded
        assertTrue(MedMath.dueNow(listOf(med), listOf(MedDose(ms(d, 7, 55), 1, true, ms(d, 8))), ms(d, 8, 40), zone, lastRun).isEmpty())
        // the phone off until 10:30: no card 2 h 30 m late (more than LATE_MAX_MIN): round 9 C-179, one missed line instead
        assertTrue(MedMath.dueNow(listOf(med), emptyList(), ms(d, 10, 30), zone, lastRun).isEmpty())
        val missed = MedMath.missed(listOf(med), emptyList(), ms(d, 10, 30), zone, lastRun)
        assertEquals(listOf(ms(d, 8)), missed.map { it.due })
        assertEquals("1 dose missed", MedMath.missedText(missed, ms(d, 10, 30), zone)!!.first)
        assertTrue("never twice", MedMath.missed(listOf(med), emptyList(), ms(d, 11), zone, MedMath.reach(ms(d, 10, 30))).isEmpty())
        // a reminder switched off is never posted
        assertTrue(MedMath.dueNow(listOf(med.copy(remind = false)), emptyList(), ms(d, 8, 2), zone, lastRun).isEmpty())
    }
}

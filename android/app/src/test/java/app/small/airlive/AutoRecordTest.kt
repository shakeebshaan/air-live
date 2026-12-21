package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 5.1.2 "Auto record" (user ask, 14 Dec): phone steps with Air Live closed, the last 7 days, the health log and its reasons. */
class AutoRecordTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 12, 14)
    private val d0 = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private val m = 60_000L
    private fun at(h: Int, min: Int = 0) = d0 + (h * 60L + min) * m

    // ------------------------------------------------------------ A: band + phone steps, never both

    private val samples = listOf(
        CounterSample(at(12), 1_000, 5), CounterSample(at(13), 1_500, 5), CounterSample(at(13, 5), 1_540, 5), CounterSample(at(14), 2_700, 5),
    )

    @Test fun thePhoneFillsInAfterTheBandsNewestSyncAndNeverCountsTheSameMinutesTwice() {
        val d = StepsMerge.day(day, 444, at(13, 5), samples, zone, at(14, 30))
        assertEquals(444, d.band)
        assertEquals(1_160, d.phone)
        assertEquals(at(13, 5), d.phoneFrom)
        assertFalse(d.about)
        assertEquals(1_604, d.total)
        assertFalse(d.phoneOnly)
        assertEquals("+1,160 phone steps since the band's 13:05 sync", ArWords.phone(d, zone))
        // the band synced between two readings 55 min apart: an even-pace share, shown as "about"
        val half = StepsMerge.day(day, 444, at(13, 30), samples, zone, at(14, 30))
        assertEquals(633, half.phone) // 1,160 x 30/55
        assertTrue(half.about)
        assertEquals("+about 633 phone steps since the band's 13:30 sync", ArWords.phone(half, zone))
        // the band has synced past every reading: nothing to add
        assertEquals(0, StepsMerge.day(day, 444, at(14, 10), samples, zone, at(14, 30)).phone)
        assertNull(ArWords.phone(StepsMerge.day(day, 444, at(14, 10), samples, zone, at(14, 30)), zone))
        // a past day the band covered (its newest record is later): the band's alone
        assertEquals(DaySteps(day, 8_000), StepsMerge.day(day, 8_000, at(30), samples, zone, at(40)))
    }

    @Test fun aDayWithNoBandStepsIsThePhonesMarkedPhone() {
        val d = StepsMerge.day(day, null, null, samples, zone, at(15))
        assertEquals(1_700, d.phone)
        assertEquals(1_700, d.total)
        assertTrue(d.phoneOnly)
        assertEquals(d0, d.phoneFrom)
        assertEquals("1,700 steps counted by the phone: no band steps that day", ArWords.phone(d, zone))
        // a band 0 is no band steps too
        assertTrue(StepsMerge.day(day, 0, null, samples, zone, at(15)).phoneOnly)
        // no readings that day at all: nothing (never a guess)
        val none = StepsMerge.day(day.minusDays(3), null, null, samples, zone, at(15))
        assertNull(none.total)
        assertEquals(0, none.phone)
    }

    @Test fun aRestartCountsFromZeroAlsoWhenTheNewCountPassedTheOldOne() {
        // the count fell: restarted
        val r = listOf(CounterSample(at(8), 5_000, 1), CounterSample(at(9), 40, 2), CounterSample(at(10), 140, 2))
        assertEquals(PhoneSpan(140, false), PhoneCount.between(r, at(8), at(10)))
        // the count rose past the old one, but the boot number changed: still a restart (300 new steps, not 200)
        val b = listOf(CounterSample(at(8), 100, 1), CounterSample(at(9), 300, 2))
        assertTrue(PhoneCount.restarted(b[0], b[1]))
        assertEquals(300, PhoneCount.between(b, at(8), at(9))!!.steps)
        // older lines without a boot number: only a lower count is a restart
        assertFalse(PhoneCount.restarted(CounterSample(at(8), 100), CounterSample(at(9), 300, 2)))
        // the engine's C4 gap honours the boot number too
        assertEquals(300L, PhoneSteps.since(b, at(8))!!.steps)
    }

    @Test fun readingsAreKeptForGoodThinnedAfterTwoDays() {
        val now = at(24 * 5)
        val old = (0 until 60).map { CounterSample(at(it), 1_000L + it * 10, 3) } // one an hour
        val perMin = (0 until 45).map { CounterSample(at(10) + it * m, 2_000L + it, 3) } // 45 readings over 45 minutes, 5 days ago
        val restart = listOf(CounterSample(at(11, 1), 5_000, 3), CounterSample(at(11, 2), 10, 4)) // a restart inside one slot
        val recent = (0 until 5).map { CounterSample(now - (5 - it) * m, 9_000L + it, 4) }
        val kept = PhoneCount.thin(old.filter { it.t < at(10) } + perMin + restart + recent, now)
        // 45 minutes of minute readings 5 days ago: the last of each 15 minutes
        assertEquals(3, kept.count { it.t >= at(10) && it.t < at(10, 45) })
        // the reading before a restart is kept (no step lost at the restart)
        assertTrue(kept.any { it.t == at(11, 1) })
        // the last 2 days: every reading
        assertTrue(kept.containsAll(recent))
        // nothing is dropped for age
        assertTrue(kept.first().t == at(0))
    }

    // ------------------------------------------------------------ B: the last 7 days

    @Test fun aMondayShowsTheLastSevenDaysAgainstTheSevenBefore() {
        val mon = LocalDate.of(2026, 12, 14)
        val year = (1L..14L).map { DayRec(mon.minusDays(it), steps = 6_000 + it.toInt()) }
        val w = RlWeek.of(year, mon, 444)
        assertEquals(7, w.days.size)
        // 6.0 (C-55): the 7 finished days, Monday 7 to Sunday 13 (today, Monday 14, is open and stands apart)
        assertEquals(LocalDate.of(2026, 12, 7), w.first)
        assertEquals(mon to 444, w.today)
        assertEquals(7, w.counted)
        assertEquals((1..7).sumOf { 6_000 + it }, w.total)
        assertEquals((8..14).sumOf { 6_000 + it }, w.lastSame)
        // a day of the 7 before missing: no comparison (never a guess)
        assertNull(RlWeek.of(year.filter { it.date != mon.minusDays(10) }, mon, 444).lastSame)
        // the merge: today's total with the phone's part (apart, so far), and a phone-only day marked
        val merged = mapOf(
            mon to DaySteps(mon, 444, 1_240, at(13, 5)),
            mon.minusDays(2) to DaySteps(mon.minusDays(2), null, 3_100, mon.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()),
        )
        val m2 = RlWeek.of(year.filter { it.date != mon.minusDays(2) }, mon, 444, merged)
        assertEquals(1_684, m2.today?.second)
        assertEquals(3_100, m2.days.first { it.first == mon.minusDays(2) }.second)
        assertEquals(setOf(mon.minusDays(2)), m2.phoneOnly)
        assertEquals(4_340, m2.phoneAdded)
        assertEquals(7, m2.counted)
        assertEquals((1..7).filter { it != 2 }.sumOf { 6_000 + it } + 3_100, m2.total)
    }

    @Test fun theTrailsCardTakesTheLastSevenDays() {
        val p = TrailRanges.last7(day)
        assertEquals(Period(TrailRange.WEEK, day.minusDays(6), day), p)
        val c = TrailRanges.compare(p, day, at(10), zone)!!
        assertEquals(7, c.first.size)
        assertEquals(day.minusDays(13), c.first.first())
        assertEquals("vs the 7 days before", c.third)
        // the Monday week on TRAILS keeps its own words
        assertEquals("vs the same day last week by 10:00", TrailRanges.compare(TrailRanges.period(TrailRange.WEEK, day, null, day), day, at(10), zone)!!.third)
    }

    // ------------------------------------------------------------ C: a walk the step counter saw

    @Test fun aWalkTheStepCounterSawStartsTheTrail() {
        val a = CounterSample(at(9), 1_000)
        assertEquals(300, WalkTrigger.walking(listOf(a), CounterSample(at(9, 15), 1_300), null))
        // too slow (160 over 30 min) or too few (100 in 15)
        assertNull(WalkTrigger.walking(listOf(a), CounterSample(at(9, 30), 1_160), null))
        assertNull(WalkTrigger.walking(listOf(a), CounterSample(at(9, 15), 1_100), null))
        // no reading 5 to 30 minutes before (only an older one): no trigger
        assertNull(WalkTrigger.walking(listOf(a), CounterSample(at(9, 45), 2_000), null))
        // started less than 15 minutes ago: not again
        assertNull(WalkTrigger.walking(listOf(a), CounterSample(at(9, 15), 1_300), at(9, 5)))
        assertEquals(300, WalkTrigger.walking(listOf(a), CounterSample(at(9, 15), 1_300), at(8, 55)))
        // the newest reading in the window counts (not an older one with a bigger rise)
        val two = listOf(CounterSample(at(8, 50), 0), CounterSample(at(9, 5), 1_200))
        assertNull(WalkTrigger.walking(two, CounterSample(at(9, 15), 1_250), null))
        // after a restart the new count is all new
        assertEquals(400, WalkTrigger.walking(listOf(CounterSample(at(9), 8_000, 1)), CounterSample(at(9, 15), 400, 2), null))
    }

    // ------------------------------------------------------------ C: the log and its reasons

    @Test fun theLogKeepsItsLinesAndFourteenDays() {
        val e = RecEvent(at(9), RecEv.REFUSED, "trail:ForegroundServiceStartNotAllowedException", 0)
        assertEquals(e, RecEvent.parse(e.line()))
        assertEquals("STEPS", RecEvent.parse(RecEvent(at(9), RecEv.STEPS, "job/15", 220).line())!!.ev.name)
        assertEquals("a;b", RecEvent.parse(RecEvent(at(9), RecEv.TRY, "a,b").line())!!.what) // no comma breaks a line
        assertNull(RecEvent.parse("garbage"))
        assertNull(RecEvent.parse("1,NOPE,x,0"))
        val f = RecFacts(always = false, unrestricted = false, restricted = true, bucket = 40, saver = true, locationOn = false, activity = false, stepSensor = false)
        assertEquals(f, RecFacts.of(RecEvent(at(9), RecEv.STATE, f.line())))
        val now = at(24 * 20)
        val kept = RecLog.prune(listOf(RecEvent(at(0), RecEv.BOOT), RecEvent(now - 13 * 86_400_000L, RecEv.BOOT)), now)
        assertEquals(1, kept.size)
    }

    private fun state(t: Long, f: RecFacts) = RecEvent(t, RecEv.STATE, f.line())

    @Test fun whyDidntItRecordReadsTheLogInPlainWords() {
        val ok = RecFacts()
        val log = listOf(
            state(at(0, 1), ok),
            state(at(8), ok.copy(saver = true)),
            RecEvent(at(8, 30), RecEv.DOING, "WALK"),
            RecEvent(at(8, 30), RecEv.TRY, "trail"),
            RecEvent(at(8, 30), RecEv.REFUSED, "trail:ForegroundServiceStartNotAllowedException"),
            state(at(9, 30), ok),
            RecEvent(at(10), RecEv.STEPS, "job/15", 600), RecEvent(at(10), RecEv.CHECK, "job"),
            RecEvent(at(10), RecEv.TRIGGER, "steps", 600),
            RecEvent(at(10, 1), RecEv.STARTED, "trail"),
            RecEvent(at(11), RecEv.FIXES, "trail", 0),
            RecEvent(at(12), RecEv.STEPS, "boot/480", 900), // a night's count read at once: not a walk
        )
        val w = RecWhy.of(log, day, zone, at(13), 0, ok, trailOn = true).map { it.line }
        assertTrue(w.toString(), "Android refused to start the trail at 08:30: battery saver was on." in w)
        assertTrue(w.toString(), "The phone counted 600 steps by 10:00, but Play services reported no walk then." in w)
        assertTrue(w.toString(), "Air Live started the trail itself at 10:00 from the step count (600 steps)." in w)
        assertTrue(w.toString(), "The trail started at 10:01 but got no GPS fix (indoors, or location held back)." in w)
        assertTrue(w.toString(), "Battery saver was on from 08:00 to 09:30: Android holds back GPS and background starts then." in w)
        assertFalse(w.toString(), w.any { "900" in it })
        assertFalse(w.toString(), w.any { "15-minute check" in it }) // it ran
        val refused = RecWhy.of(log, day, zone, at(13), 0, ok, true).first { it.line.startsWith("Android refused") }
        assertEquals(RecFix.SAVER_OFF, refused.fix)
    }

    @Test fun whatStopsItNowAndASilentDay() {
        val bad = RecFacts(always = false, unrestricted = false, restricted = false, bucket = 40, autoStart = true)
        val w = RecWhy.of(emptyList(), day, zone, at(13), 0, bad, trailOn = false)
        val lines = w.map { it.line }
        assertTrue(lines.toString(), lines.first().startsWith("Play services reported no activity change today"))
        val check = w.first { it.line.startsWith("Air Live's 15-minute check has not run today") }
        assertEquals(RecFix.AUTO_START, check.fix)
        assertEquals(RecFix.ALLOW_ALWAYS, w.first { "Allow all the time" in it.line }.fix)
        assertEquals(RecFix.UNRESTRICTED, w.first { it.line.startsWith("Battery use is optimized") }.fix)
        assertTrue(lines.any { it.startsWith("Android has put Air Live among rarely used apps") })
        assertTrue(lines.any { it.startsWith("Your phone's maker stops background apps") })
        assertTrue(lines.any { it.startsWith("Trails are off") })
        // a good day with a recording: says so
        val good = listOf(RecEvent(at(9), RecEv.DOING, "WALK"), RecEvent(at(9, 15), RecEv.STEPS, "job/15", 40), RecEvent(at(9, 15), RecEv.CHECK, "job"))
        assertEquals(listOf("Nothing went wrong today."), RecWhy.of(good, day, zone, at(13), 1, RecFacts(), true).map { it.line })
        // early in the day the missing check is not a reason yet
        assertFalse(RecWhy.of(emptyList(), day, zone, at(1), 0, RecFacts(), true).any { "15-minute" in it.line })
        // Physical activity not allowed: said, with its fix (not blamed on the phone stopping the check)
        val noAct = RecWhy.of(listOf(RecEvent(at(9), RecEv.CHECK, "job:noperm")), day, zone, at(13), 0, RecFacts(activity = false), true)
        assertEquals(RecFix.ALLOW_ACTIVITY, noAct.first { it.line.startsWith("Physical activity is not allowed") }.fix)
        assertFalse(noAct.any { "15-minute check has not run" in it.line })
        // a saver spell the log only learned of at 09:30 does not start at midnight
        val late = listOf(state(at(9, 30), RecFacts(saver = true)), RecEvent(at(9, 31), RecEv.CHECK, "job"), RecEvent(at(9, 31), RecEv.DOING, "WALK"))
        assertTrue(RecWhy.of(late, day, zone, at(13), 0, RecFacts(saver = true), true).any { it.line == "Battery saver has been on since 09:30: Android holds back GPS and background starts while it is on." })
    }

    @Test fun bandNumbersReadBeforeMidnightAreNotTodays() {
        // the band's newest record is yesterday's 23:50: today is the phone's from midnight, yesterday gets the phone after 23:50
        val s = listOf(CounterSample(at(-1, 40), 5_000), CounterSample(at(0, 10), 5_260)) // 23:40 yesterday, 00:10 today
        val w = StepsMerge.window(listOf(DayRec(day.minusDays(1), steps = 11_000)), 11_000, at(-1, 50), s, day, zone, at(0, 10))
        assertEquals(DaySteps(day, null, 87, d0, true), w[day]) // 260 x 10/30 (about), never 11,000 + 87
        assertTrue(w[day]!!.phoneOnly)
        assertEquals(11_087, w[day.minusDays(1)]!!.total) // the band's, then 260 x 10/30 after 23:50
        assertEquals(14, w.size)
        // a fresh read: today's band then the phone after it
        val fresh = StepsMerge.window(emptyList(), 444, at(0, 5), s, day, zone, at(0, 10))
        assertEquals(444, fresh[day]!!.band)
    }

    @Test fun theDaysCountsForTheSheet() {
        val log = listOf(
            RecEvent(at(8), RecEv.DOING, "STILL;WALK"), RecEvent(at(9), RecEv.DOING, "VEHICLE"),
            RecEvent(at(9), RecEv.TRY, "trail"), RecEvent(at(9), RecEv.STARTED, "trail"), RecEvent(at(10), RecEv.REFUSED, "record:X"),
            RecEvent(at(10), RecEv.CHECK, "job"), RecEvent(at(10, 15), RecEv.CHECK, "job:noread"), RecEvent(at(10, 20), RecEv.CHECK, "still"),
            RecEvent(at(10), RecEv.STEPS, "job/15", 10),
            RecEvent(at(11), RecEv.FIXES, "trail", 120), RecEvent(at(11), RecEv.TRIGGER, "steps", 300),
            RecEvent(at(30), RecEv.DOING, "WALK"), // tomorrow: not counted
        )
        assertEquals(RecDay(3, 1, 1, 1, 1, 2, at(10, 15), 120, 1), RecDay.of(log, day, zone))
    }

    // ------------------------------------------------------------ C: the block and the maker's page

    @Test fun theBlocksStateAndItsOneFix() {
        val ok = RecFacts()
        assertEquals(ArState.RECORDING, AutoRecBlock.of(false, true, true, null, ok, false).state)
        assertEquals(ArState.OFF, AutoRecBlock.of(false, false, true, null, ok, false).state)
        assertEquals(ArState.WAITING, AutoRecBlock.of(true, false, true, null, ok, false).state)
        val perm = AutoRecBlock.of(true, false, true, Perm.LOCATION_ALWAYS, ok, false)
        assertEquals(ArState.BLOCKED, perm.state)
        assertEquals(Perm.LOCATION_ALWAYS, perm.perm)
        assertEquals(RecFix.SAVER_OFF, AutoRecBlock.of(true, false, true, null, ok.copy(saver = true), false).fix)
        assertEquals(RecFix.UNRESTRICTED, AutoRecBlock.of(true, false, true, null, ok.copy(restricted = true), false).fix)
        assertEquals(RecFix.LOCATION_ON, AutoRecBlock.of(true, false, true, null, ok.copy(locationOn = false), false).fix)
        assertTrue(AutoRecBlock.of(true, false, true, null, ok, true).reason!!.startsWith("Battery under 20 %")) // 5.1.3: the battery guard's 20 %
        assertTrue(AutoRecBlock.of(true, false, false, null, ok, false).reason!!.contains("Play services"))
        assertNull(AutoRecBlock.warn(ok))
        assertEquals(RecFix.UNRESTRICTED, AutoRecBlock.warn(ok.copy(unrestricted = false))!!.fix)
        assertEquals(RecFix.AUTO_START, AutoRecBlock.warn(ok.copy(autoStart = true))!!.fix)
        assertEquals("On, waiting for a walk", ArWords.state(ArState.WAITING))
        assertEquals("Allow auto-start", ArWords.fix(RecFix.AUTO_START))
        assertNull(ArWords.fix(RecFix.OPEN_APP))
    }

    @Test fun theMakersAutoStartPage() {
        assertEquals("com.miui.securitycenter", AutoStart.targets("Xiaomi").first().pkg)
        assertEquals(AutoStart.targets("xiaomi"), AutoStart.targets("POCO"))
        assertEquals(AutoStart.targets("Redmi"), AutoStart.targets(" redmi "))
        assertTrue(AutoStart.targets("OPPO").first().pkg.startsWith("com.coloros"))
        assertEquals(AutoStart.targets("oppo"), AutoStart.targets("realme"))
        assertTrue(AutoStart.targets("OnePlus").size > 1)
        assertTrue(AutoStart.targets("vivo").isNotEmpty())
        assertTrue(AutoStart.targets("HUAWEI").isNotEmpty())
        assertTrue(AutoStart.targets("Google").isEmpty())
        assertTrue(AutoStart.targets("samsung").isEmpty())
    }

    @Test fun theBlocksWords() {
        assertEquals("Band last synced 13:05", ArWords.synced(at(13, 5), day, zone))
        assertEquals("Band last synced Sun 21:40", ArWords.synced(at(-24 + 21, 40), day, zone))
        assertEquals("No band steps synced yet today", ArWords.synced(null, day, zone))
        assertEquals("Day trail today: 2.3 km on foot and by bike", ArWords.trail(true, false, 2.31)) // 6.0 C-71
        assertEquals("Day trail: recording now, 0.4 km on foot and by bike today", ArWords.trail(true, true, 0.4))
        assertEquals("Day trail: off", ArWords.trail(false, false, null))
        assertEquals("Day trail today: nothing yet", ArWords.trail(true, false, 0.0))
        assertEquals("2 routes started by themselves today", ArWords.routes(2))
        assertEquals("2 under 5 min left out", ArWords.left(2))
        assertNull(ArWords.left(0))
    }
}

package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Critic round 6, group 4 (fork E): the sleep, steps and week minors of C-149, P-102, P-104, P-105 and the Quick log
 * days and test gaps of C-150 (Reading.sweets, C-76 with even counts, sleep ids with a 04:00 day end). Made-up values only.
 */
class R60_R6Group4eTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 16) // a Wednesday
    private val band = "com.google.android.apps.fitbit"
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = day.atTime(h, m).atZone(zone).toInstant()
    private fun src(name: String): String = File("src/main/java/app/small/airlive/$name").readText()

    /** [body] with the day ending at [end] minutes past midnight (DayClock.endMin restored after). */
    private fun <T> withEnd(end: Int, body: () -> T): T {
        val was = DayClock.endMin
        DayClock.endMin = end
        try { return body() } finally { DayClock.endMin = was }
    }

    /** The body of `fun [name]` in [file] (to the next top-level function). */
    private fun body(file: String, name: String): String {
        val s = src(file)
        val i = s.indexOf("fun $name(")
        assertTrue("$name in $file", i >= 0)
        val j = s.indexOf("\n@Composable", i).let { if (it < 0) s.length else it }
        return s.substring(i, j)
    }

    // ---------------------------------------------------------------- C-149 sleep

    @Test fun c149ASleepingOnlyNightReadsOneAwakeOnTheTabAndTheScorePage() {
        // the rule: typed stages = the band's awake stages; "sleeping" only = the minutes in bed it does not cover; none = unknown
        assertEquals(30, BandHistory.awakeOf(false, 0, 480, 450))
        assertNull(BandHistory.awakeOf(false, 0, 480, 480))
        assertEquals(25, BandHistory.awakeOf(true, 25, 480, 440))
        // Last night's path: a session of "sleeping" stages (no stage rows), asleep 450 of 480 in bed -> 30 awake, as the history
        val s = BandHistory.sessionSleep(HcRow(Kind.SLEEP, band, at(d, 0), at(d, 8), 450.0), emptyList())
        assertEquals(30, s.awake)
        // a staged night keeps the band's awake stages
        val st = listOf(
            HcRow(Kind.DEEP, band, at(d, 1), at(d, 2), 60.0, of = at(d, 0)),
            HcRow(Kind.AWAKE, band, at(d, 3), at(d, 3, 20), 20.0, of = at(d, 0)),
        )
        assertEquals(20, BandHistory.sessionSleep(HcRow(Kind.SLEEP, band, at(d, 0), at(d, 8), 440.0), st).awake)
        // the history's reader uses the same rule (HealthReader.sleepOf)
        assertTrue(src("HealthReader.kt").contains("BandHistory.awakeOf("))
    }

    @Test fun c149HeldShortSleepWithA0400DayEnd() = withEnd(240) {
        // the day ends at 04:00: a short sleep 04:30 to 06:00 read at 06:10 is held (the user may still sleep), never "not synced"
        val b = BandHistory.summarize(listOf(HcRow(Kind.SLEEP, band, at(d, 4, 30), at(d, 6), 85.0)), at(d, 4), at(d, 6, 10), zone = zone)
        assertNull(b.sleepMin)
        assertTrue(b.sleepHeld)
        // HealthReader's lived-day copy keeps the label (it dropped it with a day end after midnight)
        assertTrue(src("HealthReader.kt").contains("sleepEnd = l.sleepEnd, sleepHeld = l.sleepHeld"))
    }

    @Test fun c149ADaytimeMainSleepHasOneDayWordWithA0400DayEnd() = withEnd(240) {
        // 06:30 to 14:00 on Wednesday: the span says "Wed", so the name says "Wed" too, never "Tue night"
        val day = Sleep(at(d, 6, 30), at(d, 14), 420)
        val n = SlNight(DayClock.dayOf(day.end, zone), day, emptyList(), null, older = true)
        assertEquals(d, n.date)
        assertEquals("Wed 06:30 to 14:00", slSpan(day, zone))
        assertEquals("Wed sleep", LastNight.name(n, zone))
        assertTrue(LastNight.showing(n, zone = zone).endsWith("showing Wed sleep"))
        // a night that began after midnight but before 06:00 is still the night before, in both
        val late = Sleep(at(d, 1, 30), at(d, 9), 420)
        val ln = SlNight(DayClock.dayOf(late.end, zone), late, emptyList(), null)
        assertEquals("Tue night", LastNight.name(ln, zone))
        assertTrue(slSpan(late, zone).startsWith("Tue night"))
        assertEquals("Tue night", LastNight.name(Sleep(at(d.minusDays(1), 23), at(d, 7), 450).let { SlNight(d, it, emptyList(), null) }, zone))
    }

    @Test fun c149APastDayIsNeverTitledLastNight() {
        val page = body("ClearSleep.kt", "SlNightScreen")
        assertTrue(page.contains("s.past -> LastNight.name(today)"))
        assertTrue(page.contains("LastNight.name(n, zone)"))
        assertTrue(src("RedlineSleep.kt").contains("LastNight.name(n, LocalClock.current.zone)"))
    }

    @Test fun c149APercentNeverBreaksFromItsNumber() {
        assertEquals("38\u202F%", Fmt.pct(38))
        assertEquals("<1\u202F%", Fmt.share(0.3))
        assertFalse(Fmt.pct(61).contains('\u2009'))
    }

    // ---------------------------------------------------------------- C-149 steps and week

    @Test fun c149RecordsMostStepsAndTotalsAreMerged() {
        val today = d
        val days = listOf(
            DayRec(today.minusDays(4), merged = 12_400), // a phone-only day the phone carried: 12,400 (round 7 C-151)
            DayRec(today.minusDays(3), steps = 11_000),
            DayRec(today.minusDays(2), steps = 8_000),
            DayRec(today, steps = 500),
        )
        val r = Insights.records(days, today, goal = 10_000)!!
        assertEquals(today.minusDays(4) to 12_400, r.steps)
        // a phone-only day (no band line) that counted more wins too
        val r2 = Insights.records(days, today, goal = 10_000, phone = mapOf(today.minusDays(1) to 13_100))!!
        assertEquals(today.minusDays(1) to 13_100, r2.steps)
        // the all-time total and the milestone sums read the merged day too
        assertEquals((12_400 + 11_000 + 8_000 + 500).toDouble(), Ranks.totals(days).single { it.key == "steps" }.sum, 0.0)
        assertEquals(12_400.0, Ranks.totalOf("steps", days[0])!!, 0.0)
        // today's steps as MOVE has them (StepsNow) join the year's total
        val year = (1..20).map { DayRec(today.minusDays(it.toLong()), steps = 8_000) } + DayRec(today, steps = 500)
        val mile = Ranks.miles(MileIn(today, year, todaySteps = 9_500)).single { it.id == "steps.year" }
        assertEquals((20 * 8_000 + 9_500).toDouble(), mile.have, 0.0)
    }

    @Test fun c149RecordsHeaderCountsTodayAsTheCalendarDoes() {
        val today = d
        val g = stepGoalOf(UiState(ins = Ins(today)))(today)
        val days = (3 downTo 1).map { DayRec(today.minusDays(it.toLong()), steps = g + 500) } + DayRec(today, steps = 500)
        // the insights' snapshot: today not met yet -> 3
        val snap = Insights.records(days, today, goal = g)!!
        assertEquals(3, snap.current)
        val ins = Ins(today, year = days, records = snap)
        // MOVE now has today over the goal (StepsNow): the header says 4, as the calendar fills today
        val s = UiState(ins = ins, history = BandDay(source = band, excluded = emptyMap(), steps = (g + 800).toLong(), readAt = at(today, 12)))
        val now = GoalDays.recordsNow(s, ins, zone)!!
        assertEquals(4, now.r.current)
        assertEquals(listOf(today, today.minusDays(1), today.minusDays(2), today.minusDays(3)), now.run)
        assertEquals(4, now.r.streak!!.third)
        // the (i) sum lists the same run, today included, never a day outside it
        val sum = Sums.records(snap, ins, s, zone)
        assertEquals("4 days", sum.result)
        assertEquals(4, sum.lines.count { it.endsWith(" steps") })
        // before today's steps reach the goal, today is left out of the list (it was listed while not met)
        val s0 = UiState(ins = ins, history = BandDay(source = band, excluded = emptyMap(), steps = 600L, readAt = at(today, 12)))
        val sum0 = Sums.records(snap, ins, s0, zone)
        assertEquals(3, sum0.lines.count { it.endsWith(" steps") })
        assertFalse(sum0.lines.any { it.startsWith(Fmt.dayMonth(today) + ":") })
        // the Records page and the milestones read this run
        assertTrue(body("ClearTrends.kt", "TrRecordsScreen").contains("GoalDays.recordsNow(s, it, zone)"))
        assertTrue(src("ClearRanks.kt").contains("GoalDays.recordsNow(s, ins, LocalClock.current.zone)"))
    }

    @Test fun c149WeekSumCountsOpenTodayOnlyOnceItIsMet() {
        val today = d
        val g = stepGoalOf(UiState(ins = Ins(today)))(today)
        val days = (6 downTo 1).map { DayRec(today.minusDays(it.toLong()), steps = g + 100) } + DayRec(today, steps = 500)
        val ins = Ins(today, year = days, story = Story(today.minusDays(6), today, emptyList(), null, null, "", true))
        val open = UiState(ins = ins, history = BandDay(source = band, excluded = emptyMap(), steps = 700L, readAt = at(today, 12)))
        assertEquals("6 of 6", Sums.week(ins, open, zone)!!.result) // never "6 of 7" while today is not over
        val met = UiState(ins = ins, history = BandDay(source = band, excluded = emptyMap(), steps = (g + 50).toLong(), readAt = at(today, 12)))
        assertEquals("7 of 7", Sums.week(ins, met, zone)!!.result)
    }

    @Test fun c149WeekStoryGoalLineIsTheDaysOwnGoal() {
        // the line is the goal most shown days had and says so when they differ; never today's eased goal alone
        val story = src("ClearTrends.kt")
        assertTrue(story.contains("goalN.maxWithOrNull(compareBy({ it.value }, { it.key }))?.key"))
        assertTrue(story.contains("\" most days\""))
        assertFalse(story.contains("val g = goalOf(if (st.to.isAfter(today)) today else st.to)"))
    }

    @Test fun c149YearAndMonthBucketsReadTheMergedValues() {
        val def = Metrics.byKey.getValue("steps")
        val first = d.minusDays(9)
        val data = SeriesData(def, first, DoubleArray(10) { 12_000.0 })
        val stored = listOf(Bucket(first.withDayOfMonth(1), 10, 90_000.0, 9_000.0, 9_000.0)) // made from band-only lines
        assertEquals(Rollups.of(data, Level.MONTH), Rollups.pick(stored, data, Level.MONTH, overlaid = true))
        assertEquals(stored, Rollups.pick(stored, data, Level.MONTH, overlaid = false))
        assertEquals(Rollups.of(data, Level.WEEK), Rollups.pick(emptyList(), data, Level.WEEK, overlaid = false))
        assertTrue(src("HistCtl.kt").contains("Rollups.pick(rollups.get(key, Level.MONTH), data, Level.MONTH, over.isNotEmpty())"))
    }

    @Test fun c149HoursMovedStartsWhereTheQuietTimeEnds() {
        val tiles = (6 until 23).map { HourTile(it, if (it < 12) 400 else 0, false) }
        val now = HoursMoved.of(tiles, 12 * 60, cfg = StillCfg(offFrom = 23 * 60, offTo = 6 * 60 + 30))!!
        assertTrue(now.window(), now.window().startsWith("of 06:30 to 23:00"))
        // a quiet time that ends on the hour keeps the hour
        val whole = HoursMoved.of((7 until 22).map { HourTile(it, 0, false) }, 9 * 60, cfg = StillCfg(offFrom = 22 * 60, offTo = 7 * 60))!!
        assertTrue(whole.window().startsWith("of 07:00 to 22:00"))
    }

    @Test fun c149CalendarTapsOnTodayOpenTodayBetweenMidnightAndTheDayEnd() {
        for (fn in listOf("TrRecordsScreen", "TrDayScreen")) {
            val b = body("ClearTrends.kt", fn)
            assertTrue(fn, b.contains("val real = DayClock.today(LocalClock.current)"))
            assertFalse(fn, b.contains("LocalDate.now(LocalClock.current)"))
        }
        // at 01:00 with a 04:00 day end the day you live is yesterday's date: the calendar's "today"
        withEnd(240) {
            val clock = java.time.Clock.fixed(at(d, 1), zone)
            assertEquals(d.minusDays(1), DayClock.today(clock))
        }
    }

    @Test fun c149TheCircuitStreakReadsEachOlderMinuteFileOnce() {
        val dir = Files.createTempDirectory("r6g4e").toFile()
        try {
            val old = d.minusDays(120)
            val steps = IntArray(1440) { if (it in 600 until 660) 40 else 0 }
            Archive(dir).also { it.load(); it.putMinutes(Minutes(old, IntArray(1440), steps)) }
            val b = Archive(dir)
            b.load()
            assertEquals(2_400, b.minutesPeek(old)!!.steps.sum())
            // the file goes; the peeked steps stay (no second read on the next compute)
            assertTrue(File(dir, "min/$old.bin").delete())
            assertEquals(2_400, b.minutesPeek(old)!!.steps.sum())
            // a day with no file is remembered as none, and a write replaces what was peeked
            val none = old.minusDays(1)
            assertNull(b.minutesPeek(none))
            b.putMinutes(Minutes(none, IntArray(1440), IntArray(1440) { if (it == 700) 99 else 0 }), save = false)
            assertEquals(99, b.minutesPeek(none)!!.steps.sum())
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- P-102, P-104, P-105

    @Test fun p102TheStepsLineEndsAtNowNotAtTheEndOfTheHour() {
        // 19:30 on a midnight day: blocks 0..117 read (the newest, 19:30 to 19:40, still filling)
        val bins = List(118) { if (it >= 114) 100 else 10 }
        val pts = StepsNow.line10(bins, 117, 2_000)
        assertEquals(145, pts.size)
        assertNotNull(pts[118]) // 19:40, the end of the block now is in
        assertNull(pts[119]) // never on to 20:00
        assertEquals(2_000.0, pts[118]!!, 0.0) // the hero (phone steps after the sync) on the newest point
        assertEquals(0.0, pts[0]!!, 0.0)
        assertEquals(10.0, pts[1]!!, 0.0)
        // the usual day's hours drawn straight between them
        val usual = StepsNow.spread(listOf(0.0, 600.0, 600.0), 6)
        assertEquals(13, usual.size)
        assertEquals(300.0, usual[3]!!, 1e-9)
        assertEquals(600.0, usual[6]!!, 0.0)
    }

    @Test fun p104EachClimbNamesItsSource() {
        assertEquals("Climbed, your band's floors", CLIMB_BAND)
        val why = gpsWander(45.0, true, 18.0)!!
        assertTrue(why.startsWith("GPS heights wander"))
        assertTrue(why.contains("18 m for the whole day"))
        assertNull(gpsWander(12.0, true, 18.0)) // GPS under the band: nothing to explain
        assertNull(gpsWander(45.0, false, 18.0)) // a barometer climb is not GPS
        assertNull(gpsWander(45.0, true, null))
        val route = src("ClearActivity.kt")
        assertTrue(route.contains("\"Climbed, GPS height\""))
        assertEquals(2, Regex("CLIMB_BAND to").findAll(route).count()) // Steps today and Burned today
    }

    @Test fun p105AMarkOutOfReachThisYearSaysWhereThePaceLands() {
        val today = LocalDate.of(2026, 12, 6)
        val year = (0 until 340).map { k -> DayRec(today.minusDays((339 - k).toLong()), steps = 9_000) }
        val miles = Ranks.miles(MileIn(today, year))
        val st = miles.single { it.id == "steps.year" }
        // 3,060,000 + 9,000 x 26 days = 3,294,000, to 3 figures
        assertEquals("About 3,290,000 steps by 31 Dec", st.title)
        assertEquals("at your pace", st.whenText)
        assertTrue(st.sub.endsWith("next mark 5,000,000 steps"))
        assertFalse(miles.any { it.whenText.contains("not at this pace this year") })
        assertEquals(3_290_000.0, Ranks.round3(3_294_000.0), 0.0)
        assertEquals(732.0, Ranks.round3(732.4), 0.0)
    }

    // ---------------------------------------------------------------- C-150

    @Test fun c150QuickLogCountsTheDayYouLive() = withEnd(240) {
        // a coffee at 01:00 on Thursday with the day ending at 04:00 counts on Wednesday, the day you are living
        val taps = listOf(at(d.plusDays(1), 1).toEpochMilli() to "coffee", at(d, 9).toEpochMilli() to "coffee", at(d.plusDays(1), 5).toEpochMilli() to "nap")
        assertEquals(2, tapsOn(taps, d, zone).size)
        assertEquals(listOf("nap"), tapsOn(taps, d.plusDays(1), zone).map { it.second })
        // the three counts read DayClock's day
        assertTrue(src("ClearAftermath.kt").contains("tapsOn(s.phone.habits, today, heartZone)"))
        assertTrue(src("ClearFood.kt").contains("u.cravings.count { DayClock.dayOfMs(it, heartZone) == today }"))
        assertTrue(body("ClearToday.kt", "QuickLogCard").contains("tapsOn(p.habits, today, heartZone)"))
    }

    @Test fun c150ReadingSweetsGateTheThreeBedtimeResultsTogether() {
        val rows = (0 until 90).associate { k ->
            val day = d.minusDays(90L - k)
            val bed = 22 * 60.0 + (k * 37 % 150)
            day to mapOf("bed" to bed, "hrv" to (if (bed < 23 * 60) 52.0 else 40.0) + (k * 13 % 5), "deep" to 80.0 + (k * 7 % 11), "sleep" to 420.0 + (k * 11 % 30))
        }
        val t = DayTable(d, rows, emptyMap())
        val alone = Reading.BED_RESULTS.map { Reading.sweet(t, "bed", it) }
        val all = Reading.sweets(t, "bed", Reading.BED_RESULTS)
        val pass = Chance.bh(alone.map { it.p ?: 1.0 }, Reading.P)
        assertEquals(3, all.size)
        for (i in alone.indices) {
            // the numbers stay; only "best" goes when the result does not pass the gate of the three
            assertEquals(alone[i].steps, all[i].steps)
            assertEquals(alone[i].p, all[i].p)
            assertEquals(if (pass[i]) alone[i].best else null, all[i].best)
        }
        // a real bedtime effect on HRV passes; noise does not
        assertNotNull(all[Reading.BED_RESULTS.indexOf("hrv")].best)
        assertNull(all[Reading.BED_RESULTS.indexOf("deep")].best)
    }

    /** A night that ended on [day] at [h]:[m] after [inBed] minutes in bed. */
    private fun nightRec(day: LocalDate, h: Int, m: Int, inBed: Int = 480): DayRec {
        val end = at(day, h, m)
        return DayRec(day, night = Sleep(end.minusSeconds(inBed * 60L), end, inBed - 20))
    }

    @Test fun c76EvenNightCountsReadTheBoardsUsualWake() {
        // 6 nights: the middle two are 11:50 and 12:00
        val six = listOf(11 to 30, 12 to 30, 11 to 40, 12 to 20, 12 to 0, 11 to 50)
        val days = six.mapIndexed { i, (h, m) -> nightRec(d.minusDays((6 - i).toLong()), h, m) }
        val plan = Brief.bedPlan(Brief.planNights(days, d), 480, 0, zone)!!
        val usual = Insights.usualNight(days, d, zone)!!
        assertEquals(Math.floorMod(usual.second + 720, 1440), plan.wakeMin)
        assertTrue(plan.wakeMin in 11 * 60 + 50..12 * 60)
        assertEquals(6, plan.nights)
        // 30 nights (even) spread 11:00 to 13:50, across noon
        val thirty = (0 until 30).map { k -> nightRec(d.minusDays(30L - k), 11 + (k * 7 % 3), (k * 13) % 60) }
        val p30 = Brief.bedPlan(Brief.planNights(thirty, d), 480, 0, zone)!!
        assertEquals(Math.floorMod(Insights.usualNight(thirty, d, zone)!!.second + 720, 1440), p30.wakeMin)
        // 4 nights all before noon, and 4 all after it
        for (base in listOf(10, 13)) {
            val four = (0 until 4).map { k -> nightRec(d.minusDays(4L - k), base, k * 10) }
            val p4 = Brief.bedPlan(Brief.planNights(four, d), 480, 0, zone)!!
            assertEquals(Math.floorMod(Insights.usualNight(four, d, zone)!!.second + 720, 1440), p4.wakeMin)
        }
    }
}

package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Critic round 5, group 3: every other major and the partly items, one test (or more) each. Made-up values only. */
class R60_R5Group3Test {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 11) // a Friday
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = day.atTime(h, m).atZone(zone).toInstant()
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = at(day, h, m).toEpochMilli()

    // ---------------------------------------------------------------- C-104: the second step judges the time since the first

    @Test fun c104TheDayRestsOnlyOnHalfAnHourOverBudgetAfterTheStepDown() {
        fun since(min: Int, pct: Double) = PwrHour(0L, min * 60_000L, 0.0, pct, null, 0.0, 0L, 0L, false)
        // 10 minutes after the step-down: too soon to judge, whatever the hour before did
        assertFalse(PowerBudget.restDay(true, since(10, 0.9)))
        // 30 minutes at 0.6 % = 1.2 % an hour: over
        assertTrue(PowerBudget.restDay(true, since(30, 0.6)))
        // an hour at 0.8 %: under
        assertFalse(PowerBudget.restDay(true, since(60, 0.8)))
        // never without the first step
        assertFalse(PowerBudget.restDay(false, since(60, 3.0)))
    }

    // ---------------------------------------------------------------- C-113 / C-114 / C-61: tonight's one plan

    @Test fun c113AnAlarmDaysAwayIsNotTonightsWake() {
        val plan = BedPlan(22 * 60 + 30, 7 * 60, 480, 0, 30, 10, 0)
        val now = ms(d, 21)
        // Monday 07:00 on a Friday evening: the usual wake stays
        val monday = ms(d.plusDays(3), 7)
        assertEquals(plan, Brief.withAlarm(plan, monday, now, zone))
        // tomorrow 06:00 (9 h away): the alarm is the wake and the bed moves with it
        val p = Brief.withAlarm(plan, ms(d.plusDays(1), 6), now, zone)!!
        assertTrue(p.alarm)
        assertEquals(6 * 60, p.wakeMin)
        assertEquals(21 * 60 + 30, p.bedMin)
        // the morning brief comes 30 minutes after the usual wake, or at the time the user set
        assertEquals(7 * 60 + 30, PingKeys.amAt(emptyMap(), plan))
        assertEquals(8 * 60, PingKeys.amAt(mapOf(PingKeys.H10_AM_AT to "480"), plan))
        assertEquals(PingKeys.AM_DEFAULT, PingKeys.amAt(emptyMap(), null))
    }

    // ---------------------------------------------------------------- C-111: a day outside the read is unknown

    @Test fun c111OldDaysAreNeverNoWorkoutDays() {
        val today = d
        // 60 nights: deep sleep 30 min higher in the newest 30 days (a season), workouts on every other recent day
        val days = (60 downTo 0).map { k ->
            val day = today.minusDays(k.toLong())
            val deep = (if (k <= 30) 90 else 60) + k % 3
            DayRec(day, steps = 8000, night = Sleep(at(day, 0), at(day, 7), 420, deep, 250, 80, 10))
        }
        val workouts = (1..28 step 2).map { k -> val day = today.minusDays(k.toLong()); Workout("run", null, at(day, 8), at(day, 9)) }
        val h = Insights.helps(days, emptyMap(), workouts, today, zone)
        assertTrue("links ${h.links.map { it.factor }}", h.links.none { it.factor == "a workout day" })
        // late activity with no minutes read is unknown too: never a "no"
        assertTrue(h.links.none { it.factor == "late activity" })
    }

    // ---------------------------------------------------------------- C-112: links need their test

    @Test fun c112ThePhoneLinkWaitsFor20NightsAndATest() {
        val few = (1..19).map { it to 100 - it }
        assertNull(PhoneMath.deepLink(few))
        val strong = (1..25).map { k -> (k * 3) to (110 - k * 2 + (k % 4)) }
        val l = PhoneMath.deepLink(strong)!!
        assertTrue(l.first < -0.5)
        assertTrue(l.second < 0.05)
        // no link: the screen minutes do not move with deep sleep
        val flat = (1..25).map { k -> (k * 3) to (80 + listOf(5, -4, 3, -6, 2)[k % 5]) }
        assertTrue(PhoneMath.deepLink(flat)!!.second > 0.05)
        // the nights are kept 60 days; the fresh read wins
        val night = NightUse(d, null, null, 25, 70, 10, null, 0L)
        val kept = PhoneMath.keepNights("${d.minusDays(70)}:10:60;${d.minusDays(2)}:30:80;$d:5:5", listOf(night), d)
        assertEquals(setOf(d.minusDays(2), d), kept.keys)
        assertEquals(25 to 70, kept[d])
        assertEquals(kept, PhoneMath.keepNights(PhoneMath.nightsText(kept), emptyList(), d))
    }

    @Test fun c112ABadNightsCostLeavesTaggedDaysOutAndIsTested() {
        val today = d
        val ds = (14 downTo 1).map { k ->
            val day = today.minusDays(k.toLong())
            if (k % 2 == 0) DayRec(day, rest = 64.0 + (k % 3) * 0.5, night = Sleep(at(day, 0), at(day, 6, 30), 360))
            else DayRec(day, rest = 58.0 + (k % 3) * 0.5, night = Sleep(at(day, 0), at(day, 8, 30), 480))
        }
        val c = Insights.cost(ds, today, 480)!!
        assertEquals(7, c.shortN)
        assertTrue("rest" in c.passed)
        assertTrue(c.p["rest"]!! < 0.05)
        // two short days tagged: they and the days after them are left out
        val skip = setOf(today.minusDays(2), today.minusDays(4))
        val t = Insights.cost(ds, today, 480, skip)!!
        assertEquals(5, t.shortN)
        assertTrue(t.goodN < c.goodN)
    }

    // ---------------------------------------------------------------- C-117: today waits for its end

    @Test fun c117TodayIsNeverCountedAsAWholeDay() {
        val start = d.minusDays(5)
        val e = Experiment(42L, ExpHabit(HabitKind.NO_COFFEE), ExpOutcome.STRESS, ExpPlan(PlanKind.BLOCK, 14), start)
            .copy(ticks = (0..5).associate { start.plusDays(it.toLong()) to Tick(Kept.KEPT, "x") })
        val by = (0..5).associate { k -> start.plusDays(k.toLong()).let { it to DayRec(it, stress = 30) } }
        val days = ExpMath.days(e, by, emptySet(), d)
        assertEquals(DayState.WAITING, days.first { it.date == d }.state)
        assertEquals(DayState.COUNTED, days.first { it.date == d.minusDays(1) }.state)
    }

    // ---------------------------------------------------------------- C-118: one meal-walk threshold

    @Test fun c118TheMealWalkNoteSaysWhatTheCodeCounts() {
        val src = File("src/main/java/app/small/airlive/ClearActivity.kt").readText()
        assertTrue(src.contains("counted ${BurnMath.WALK_STEPS} steps or more in 10 minutes"))
        val meal = ms(d, 13)
        fun walk(perMin: Int) = BurnMath.walk(meal, true, ms(d, 15)) { t -> if (t >= meal + 20 * 60_000L && t < meal + 30 * 60_000L) perMin else 0 }
        assertEquals(true, walk(80).done) // 800 in 10 minutes
        assertEquals(false, walk(70).done)
    }

    // ---------------------------------------------------------------- C-119: the streak passes 36

    @Test fun c119TheMoveStreakReadsOlderDaysOnDemand() {
        val today = d
        fun walkDay(day: LocalDate, hours: IntRange): Minutes {
            val steps = IntArray(1440)
            for (h in hours) for (k in 0 until 5) steps[h * 60 + k] = 60
            return Minutes(day, IntArray(1440) { 70 }, steps)
        }
        val mins = (0..BurnMath.MINS_DAYS).associate { k -> today.minusDays(k).let { it to walkDay(it, if (k == 0L) 9..10 else 9..17) } }
        fun input(older: (LocalDate) -> Minutes?) = BurnIn(
            ms(today, 18), zone, mins, emptyList(), emptyList(), emptyList(), emptyList(), MealCfg(), emptyList(), emptyList(), emptyList(), null,
            Plan.DEFAULT, StillCfg(), BurnBand(), 35, tags = emptySet(), olderMins = older,
        )
        assertEquals(BurnMath.MINS_DAYS.toInt(), BurnMath.tiles(input { null }, 9, 19).streak)
        val t = BurnMath.tiles(input { day -> if (day.isBefore(today.minusDays(50))) null else walkDay(day, 9..17) }, 9, 19)
        assertEquals(50, t.streak)
    }

    // ---------------------------------------------------------------- C-81 / C-82 / C-83: the night

    @Test fun c81TwoShortPiecesOfOneMorningAreOneNight() {
        val n = DayMath.join(listOf(Sleep(at(d, 6, 30), at(d, 9), 140), Sleep(at(d, 9, 30), at(d, 12), 140)), zone)
        assertEquals(1, n.size)
        assertEquals(at(d, 6, 30), n.single().start)
        // two naps stay two
        assertEquals(2, DayMath.join(listOf(Sleep(at(d, 13), at(d, 13, 40), 35), Sleep(at(d, 14), at(d, 14, 30), 25)), zone).size)
    }

    @Test fun c82AWalkInTheNightDoesNotMakeADozeTheNight() {
        val doze = Sleep(at(d, 0, 30), at(d, 1, 15), 45)
        // 1,200 steps between 01:15 and 01:30, then nothing (asleep again, not synced yet)
        val steps: (Instant) -> Int = { t -> if (t.isBefore(at(d, 1, 30))) 1200 else 0 }
        assertNull(DayMath.nightAndNaps(d, zone, listOf(doze), now = at(d, 8), stepsAfter = steps).first)
        // round 6 C-133: up for the day = still stepping 30 min after the end: at 02:30, walking since 01:15, the doze is the
        // night so far (the 01:15-01:30 walk alone, then back to bed, never settles it)
        assertNull(DayMath.nightAndNaps(d, zone, listOf(doze), now = at(d, 2, 30), stepsAfter = steps).first)
        val walking: (Instant) -> Int = { t -> if (t.isBefore(at(d, 2, 20))) 1200 else 0 }
        assertEquals(doze, DayMath.nightAndNaps(d, zone, listOf(doze), now = at(d, 2, 30), stepsAfter = walking).first)
    }

    @Test fun c83AnOverlappingStagedNightCountsEachMinuteOnceAndBothPagesAgree() {
        val o1 = Sleep(at(d, 0), at(d, 6), 340, 80, 200, 60, 20)
        val o2 = Sleep(at(d, 5), at(d, 8, 30), 200, 40, 120, 40, 10)
        val j = DayMath.join(listOf(o1, o2), zone).single()
        assertEquals(510, j.inBed)
        assertTrue("asleep ${j.asleep}", j.asleep < o1.asleep + o2.asleep && j.asleep <= j.inBed)
        assertTrue((j.deep!! + j.light!! + j.rem!! + j.awake!!) <= j.inBed)
        // the band's day (Last night) joins the same sessions with the same sums: one asleep, one awake
        val band = "com.google.android.apps.fitbit"
        fun row(k: Kind, a: Instant, b: Instant, v: Int, of: Instant? = null) = HcRow(k, band, a, b, v.toDouble(), of)
        val rows = listOf(
            row(Kind.SLEEP, o1.start, o1.end, 340), row(Kind.SLEEP, o2.start, o2.end, 200),
            // each stage carries its own session: the overlap (05:00-06:00) holds stages of both
            row(Kind.DEEP, at(d, 1), at(d, 2, 20), 80, o1.start), row(Kind.LIGHT, at(d, 2, 20), at(d, 5, 40), 200, o1.start), row(Kind.REM, at(d, 0), at(d, 1), 60, o1.start), row(Kind.AWAKE, at(d, 5, 40), at(d, 6), 20, o1.start),
            row(Kind.DEEP, at(d, 5), at(d, 5, 40), 40, o2.start), row(Kind.LIGHT, at(d, 5, 40), at(d, 7, 40), 120, o2.start), row(Kind.REM, at(d, 7, 40), at(d, 8, 20), 40, o2.start), row(Kind.AWAKE, at(d, 8, 20), at(d, 8, 30), 10, o2.start),
        )
        val b = BandHistory.summarize(rows, at(d, 0), at(d, 12), zone = zone)
        assertEquals(j.asleep, b.sleepMin)
        assertEquals(j.awake, b.awakeMin)
        assertEquals(j.deep, b.deepMin)
    }

    // ---------------------------------------------------------------- C-98 / C-63 / C-51

    @Test fun c98AnAfternoonSleepIsThatDaysOnEveryPage() {
        val n = Sleep(at(d, 13), at(d, 20), 400)
        assertEquals("${Fmt.weekday(d)} 13:00 to 20:00", slSpan(n, zone))
        val night = Sleep(at(d.minusDays(1), 23, 10), at(d, 7, 5), 420)
        assertEquals("${Fmt.weekday(d.minusDays(1))} night 23:10 to ${Fmt.weekday(d)} 07:05", slSpan(night, zone))
    }

    @Test fun c63TheEditNoteShowsOnlyWhenTheEditIsInTheNight() {
        val band = Sleep(at(d.minusDays(1), 23), at(d, 7), 420)
        val e = NightEdit(d, ms(d.minusDays(1), 23), ms(d, 7, 30), ms(d.minusDays(1), 23), ms(d, 7), 0L) // wake moved to 07:30
        val x = NightEdits.apply(band, e, null)
        assertTrue(x.edited)
        assertTrue(NightEdits.shows(x.sleep, e))
        // the band's night later changed (a joined night ending 09:00): not applied, no note
        val later = Sleep(at(d.minusDays(1), 23), at(d, 9), 520)
        val y = NightEdits.apply(later, e, null)
        assertFalse(y.edited)
        assertFalse(NightEdits.shows(y.sleep, e))
    }

    @Test fun c51TheSimulatedSourceIsNeverConnected() {
        val src = File("src/main/java/app/small/airlive/ClearApp.kt").readText()
        val sim = src.indexOf("\"Simulated · no band\"")
        assertTrue(sim > 0 && sim < src.indexOf("\"Connected · live\""))
    }

    // ---------------------------------------------------------------- P-68 / P-69(5) / P-81

    @Test fun p68TheReadinessLineNamesTheDefaultNeed() {
        val days = (20 downTo 0).map { k ->
            val day = d.minusDays(k.toLong())
            DayRec(day, rest = 58.0 + k % 3, hrv = 40.0 + k % 4, night = Sleep(at(day, 0), at(day, 7, 30), 436))
        }
        val def = Insights.readiness(days, d, 480, needSet = false)!!
        assertEquals("7\u00A0h\u00A016\u00A0m asleep of the 8\u00A0h default need", def.parts.first { it.name == "SLEEP" }.text)
        val own = Insights.readiness(days, d, 450, needSet = true)!!
        assertEquals("7\u00A0h\u00A016\u00A0m asleep of your 7\u00A0h\u00A030\u00A0m need", own.parts.first { it.name == "SLEEP" }.text)
    }

    @Test fun p69EffortIsInPlainWords() {
        assertEquals("this week's effort 33 % above your usual", Insights.effortWords(1.33))
        assertEquals("this week's effort 20 % below your usual", Insights.effortWords(0.8))
        assertEquals("this week's effort as usual", Insights.effortWords(1.0))
    }

    @Test fun p81ARecordedRouteGivesTheDistanceAndTheBandsIsItsEstimate() {
        val w = Workout("run", "Evening run", at(d, 18, 30), at(d, 19, 10), avgHr = 150, distanceM = 6400.0)
        val rec = SessionMeta(ms(d, 18, 32), ms(d, 19, 8), 5900.0, 400)
        val x = WorkoutDist.of(w, listOf(rec, SessionMeta(ms(d, 9), ms(d, 9, 30), 2000.0, 100)))
        assertEquals(5900.0, x.gps!!, 0.0)
        assertEquals(6400.0, x.band!!, 0.0)
        assertTrue(WorkoutDist.line(x)!!.endsWith("by GPS"))
        val alone = WorkoutDist.of(w, emptyList())
        assertNull(alone.gps)
        assertTrue(WorkoutDist.line(alone)!!.endsWith("band estimate"))
        assertNotNull(WorkoutDist.line(alone))
    }
}

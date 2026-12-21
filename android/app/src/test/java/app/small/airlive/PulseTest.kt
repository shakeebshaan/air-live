package app.small.airlive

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
 * 4.10 fork A (Pulse.kt): O2 minutes at each heart rate, O3 where your heartbeats went, O4 calm minutes, O15 the reset menu,
 * T2 meeting load, T13 last time you looked like this. Every day, minute and morning here is made up.
 */
class PulseTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val d0: LocalDate = LocalDate.of(2026, 3, 10)
    private val MIN = 60_000L
    private fun stamp(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun at(d: LocalDate, h: Int, m: Int = 0) = stamp(d) + (h * 60L + m) * MIN

    private fun day(d: LocalDate, hr: IntArray, tagged: Boolean = false, calm: Calm? = null) =
        PulseDay(d, Pulse.counts(hr), hr.count { it > 0 }, hr.size, stamp(d), emptyList(), calm, tagged)

    // ---------------------------------------------------------------- O2

    @Test fun countsPercentilesAndShareAbove() {
        val hr = IntArray(10) { 60 + it } // 60..69
        val c = Pulse.counts(hr)
        assertEquals(10, c.sum())
        assertEquals(64, Pulse.pctl(c, 0.5))
        assertEquals(69, Pulse.pctl(c, 1.0))
        assertEquals(68, Pulse.pctl(c, 0.9))
        assertEquals(30.0, Pulse.above(c, 66), 1e-9)
        assertNull(Pulse.pctl(IntArray(256), 0.5))
        // only the first upTo minutes count; 0 = no reading
        assertEquals(3, Pulse.counts(intArrayOf(70, 0, 71, 72, 99), 4).sum())
    }

    @Test fun usualNeedsThreeDaysAndLeavesTaggedOut() {
        val days = HashMap<LocalDate, PulseDay>()
        days[d0] = day(d0, IntArray(120) { 80 })
        days[d0.minusDays(1)] = day(d0.minusDays(1), IntArray(120) { 60 })
        days[d0.minusDays(2)] = day(d0.minusDays(2), IntArray(120) { 70 })
        assertNull(Pulse.usual(days, d0, emptySet()))
        assertEquals(2, Pulse.usualCount(days, d0, emptySet()))
        // a day with under 60 minutes does not count; a tagged one is left out and counted
        days[d0.minusDays(3)] = day(d0.minusDays(3), IntArray(59) { 65 })
        days[d0.minusDays(4)] = day(d0.minusDays(4), IntArray(120) { 90 }, tagged = true)
        assertNull(Pulse.usual(days, d0, emptySet()))
        days[d0.minusDays(5)] = day(d0.minusDays(5), IntArray(240) { 50 })
        val u = Pulse.usual(days, d0, emptySet())!!
        assertEquals(3, u.days)
        assertEquals(1, u.skipped)
        // each day weighs the same in the shape (shares averaged), however long it was worn
        assertEquals(1.0 / 3, u.shares[50], 1e-9)
        assertEquals(1.0 / 3, u.shares[60], 1e-9)
        assertEquals(0.0, u.shares[90], 1e-9)
        // a day in the skip set counts as tagged
        val v = Pulse.usual(days, d0, setOf(d0.minusDays(5)))
        assertNull(v)
        // days after the one shown never count
        days[d0.plusDays(1)] = day(d0.plusDays(1), IntArray(120) { 100 })
        assertEquals(0.0, Pulse.usual(days, d0, emptySet())!!.shares[100], 1e-9)
    }

    @Test fun histogramBinsByFiveAndScalesTheUsualToTheDay() {
        val days = HashMap<LocalDate, PulseDay>()
        val today = IntArray(200) { if (it < 100) 62 else 81 }
        days[d0] = day(d0, today)
        for (k in 1..3) days[d0.minusDays(k.toLong())] = day(d0.minusDays(k.toLong()), IntArray(300) { if (it < 270) 64 else 77 })
        val u = Pulse.usual(days, d0, emptySet())!!
        val h = Pulse.histo(days.getValue(d0), u)!!
        assertEquals(60, h.lo)
        // bins 60-64, 65-69, 70-74, 75-79, 80-84
        assertEquals(listOf(100, 0, 0, 0, 100), h.day)
        assertEquals(200.0, h.usual!!.sum(), 1e-6)
        assertEquals(180.0, h.usual!![0], 1e-6)
        assertEquals(20.0, h.usual!![3], 1e-6)
        assertEquals(62, h.dayMid)
        assertEquals(64, h.usualMid)
        // 90 % of the usual minutes are at or under 64: half of today is above it, a tenth of a usual day
        assertEquals(64, h.high)
        assertEquals(50.0, h.dayAbove!!, 1e-9)
        assertEquals(10.0, h.usualAbove!!, 1e-9)
        // under 60 minutes: nothing drawn
        assertNull(Pulse.histo(day(d0, IntArray(59) { 70 }), null))
        // no usual: the day alone
        val alone = Pulse.histo(days.getValue(d0), null)!!
        assertNull(alone.usual); assertNull(alone.high)
    }

    // ---------------------------------------------------------------- O3

    @Test fun blocksTakeTheFirstThatFits() {
        assertEquals(BeatBlock.ASLEEP, Pulse.blockOf(true, true, Doing.WALK, 100))
        assertEquals(BeatBlock.WORKOUT, Pulse.blockOf(false, true, Doing.STILL, 0))
        assertEquals(BeatBlock.WALK, Pulse.blockOf(false, false, Doing.RUN, 0))
        assertEquals(BeatBlock.BIKE, Pulse.blockOf(false, false, Doing.BIKE, 0))
        assertEquals(BeatBlock.VEHICLE, Pulse.blockOf(false, false, Doing.VEHICLE, 0))
        assertEquals(BeatBlock.STILL, Pulse.blockOf(false, false, Doing.STILL, 120))
        assertEquals(BeatBlock.WALK, Pulse.blockOf(false, false, null, Pulse.WALK_STEPS))
        assertEquals(BeatBlock.UNKNOWN, Pulse.blockOf(false, false, null, Pulse.WALK_STEPS - 1))
    }

    @Test fun blocksSumBeatsAndLeaveMinutesWithoutAReadingOut() {
        val hr = intArrayOf(50, 50, 100, 100, 0, 80, 70)
        val steps = intArrayOf(0, 0, 0, 0, 0, 90, 0)
        val asleep = booleanArrayOf(true, true, false, false, false, false, false)
        val work = booleanArrayOf(false, false, true, true, true, false, false)
        val doing = arrayOf<Doing?>(null, null, null, null, null, null, Doing.STILL)
        val b = Pulse.blocks(hr, steps, asleep, work, doing)
        assertEquals(listOf(BeatBlock.ASLEEP, BeatBlock.WORKOUT, BeatBlock.WALK, BeatBlock.STILL), b.map { it.block })
        assertEquals(BlockSum(BeatBlock.ASLEEP, 2, 100), b[0])
        assertEquals(BlockSum(BeatBlock.WORKOUT, 2, 200), b[1])
        assertEquals(100, b[1].avg)
        assertEquals(450L, b.sumOf { it.beats })
        // only up to now
        assertEquals(2, Pulse.blocks(hr, steps, asleep, work, doing, upTo = 2).single().minutes)
    }

    @Test fun activityChangesStandUntilTheNextOrTwelveHours() {
        val s = stamp(d0)
        val marks = listOf(
            DoingMark(s - 60 * MIN, Doing.STILL, 'g'), // before the day: carries in
            DoingMark(s + 120 * MIN, Doing.VEHICLE, 'g'),
            DoingMark(s + 150 * MIN, Doing.WALK, 'g'),
        )
        val d = Pulse.doings(s, 1440, marks)
        assertEquals(Doing.STILL, d[0])
        assertEquals(Doing.STILL, d[119])
        assertEquals(Doing.VEHICLE, d[120])
        assertEquals(Doing.VEHICLE, d[149])
        assertEquals(Doing.WALK, d[150])
        // the walk stands for at most 12 hours
        assertEquals(Doing.WALK, d[150 + 12 * 60 - 1])
        assertNull(d[150 + 12 * 60])
        // the mark before the day stands only up to 12 hours after it
        val old = Pulse.doings(s, 1440, listOf(DoingMark(s - 11 * 60 * MIN, Doing.STILL, 'g')))
        assertEquals(Doing.STILL, old[59]); assertNull(old[60])
        assertTrue(Pulse.doings(s, 1440, emptyList()).all { it == null })
    }

    @Test fun maskCoversWholeMinutesOfSpans() {
        val s = stamp(d0)
        val m = Pulse.mask(s, 1440, listOf(s + 10 * MIN + 30_000 to s + 12 * MIN + 1, s - 5 * MIN to s + MIN))
        assertTrue(m[0]); assertFalse(m[1]); assertTrue(m[10]); assertTrue(m[11]); assertTrue(m[12]); assertFalse(m[13])
    }

    // ---------------------------------------------------------------- O4

    @Test fun calmUsesTheStressedMinutesOwnStillRule() {
        val rest = 60.0
        // minutes 0-9: 65 bpm (calm range), minute 12 a step; minutes 20-24: 85 bpm (stressed), minutes 30-31 asleep at 55
        val hr = IntArray(40) { 65 }
        for (i in 20..24) hr[i] = 85
        hr[35] = 71 // 11 over resting: not calm
        hr[36] = 50 // under resting: calm
        val steps = IntArray(40)
        steps[12] = 30
        val asleep = BooleanArray(40).also { it[30] = true; it[31] = true }
        val m = Minutes(d0, hr, steps)
        val calm = Pulse.calmMask(m, rest, asleep)
        val stress = DayMath.stressMask(m, rest, asleep)
        // the step at 12 makes 10-14 neither calm nor (were they high) stressed
        for (i in 10..14) assertFalse("$i", calm[i])
        assertTrue(calm[9]); assertTrue(calm[15])
        for (i in 20..24) { assertTrue(stress[i]); assertFalse(calm[i]) }
        assertFalse(calm[30]); assertFalse(calm[31])
        assertFalse(calm[35]); assertTrue(calm[36])
        // never both
        for (i in 0 until 40) assertFalse("$i", calm[i] && stress[i])
        val c = Pulse.calm(m, rest, RestFrom.DAY, asleep)
        assertEquals(calm.count { it }, c.calm)
        assertEquals(stress.count { it }, c.stressed)
        assertEquals(10, c.longestLen) // 0-9
        assertEquals(0, c.longestFrom)
        assertEquals(60, c.rest)
    }

    @Test fun longestRunAndCalmUsual() {
        assertEquals(3 to 4, Pulse.longest(booleanArrayOf(true, false, false, true, true, true, true, false, true)))
        assertEquals(-1 to 0, Pulse.longest(BooleanArray(5)))
        val days = HashMap<LocalDate, PulseDay>()
        for (k in 1..4) days[d0.minusDays(k.toLong())] = day(d0.minusDays(k.toLong()), IntArray(400) { 60 }, calm = Calm(100 * k, 10, 0, 5, 60, RestFrom.DAY))
        assertNull(Pulse.calmUsual(days, d0, emptySet()).first)
        assertEquals(4, Pulse.calmUsual(days, d0, emptySet()).second)
        // a day with too little wear does not count; a tagged one is left out
        days[d0.minusDays(5)] = day(d0.minusDays(5), IntArray(300) { 60 }, calm = Calm(900, 0, 0, 0, 60, RestFrom.DAY))
        days[d0.minusDays(6)] = day(d0.minusDays(6), IntArray(400) { 60 }, tagged = true, calm = Calm(900, 0, 0, 0, 60, RestFrom.DAY))
        assertNull(Pulse.calmUsual(days, d0, emptySet()).first)
        days[d0.minusDays(7)] = day(d0.minusDays(7), IntArray(400) { 60 }, calm = Calm(500, 0, 0, 0, 60, RestFrom.DAY))
        val u = Pulse.calmUsual(days, d0, emptySet()).first!!
        assertEquals(300, u.value) // 100, 200, 300, 400, 500
        assertEquals(5, u.days)
        assertEquals(1, u.skipped)
    }

    // ---------------------------------------------------------------- O15

    @Test fun pileUpCountsTheLastHourOrASpike() {
        val stress = BooleanArray(600)
        for (i in 500 until 514) stress[i] = true
        assertEquals(Pile(14, false), Pulse.pile(stress, 560, emptyList(), 0L))
        assertFalse(Pulse.pile(stress, 560, emptyList(), 0L).on)
        stress[540] = true
        assertTrue(Pulse.pile(stress, 560, emptyList(), 0L).on)
        // minutes over an hour back do not count
        assertEquals(1, Pulse.pile(stress, 600, emptyList(), 0L).stressed)
        // a spike in the last hour is enough
        val now = 10_000_000L
        assertTrue(Pulse.pile(null, 0, listOf(now - 3_000_000L), now).on)
        assertFalse(Pulse.pile(null, 0, listOf(now - 3_700_000L), now).on)
        assertFalse(Pulse.pile(null, 0, listOf(now + 60_000L), now).on)
    }

    @Test fun changeTenMinutesLaterNeedsReadingsBothSides() {
        val t = at(d0, 12, 0) + 20_000
        val hr = HashMap<Long, Int>()
        for (k in 1..5) hr[at(d0, 11, 60 - k)] = 90
        for (k in 9..11) hr[at(d0, 12, k)] = 80
        val (b, a) = Pulse.change(t) { hr[it] ?: 0 }
        assertEquals(90, b); assertEquals(80, a)
        assertEquals(-10, ResetTake(t, "x", b, a).change)
        // 2 readings before are too few; 1 after is too few
        hr.remove(at(d0, 11, 59)); hr.remove(at(d0, 11, 58)); hr.remove(at(d0, 11, 57))
        assertNull(Pulse.change(t) { hr[it] ?: 0 }.first)
        hr.remove(at(d0, 12, 9)); hr.remove(at(d0, 12, 10))
        assertNull(Pulse.change(t) { hr[it] ?: 0 }.second)
    }

    @Test fun offerRanksKnownActionsThenTheLeastTried() {
        val acts = listOf("Walk", "Water", "Breathe", "Stretch")
        val takes = listOf(
            ResetTake(1, "Walk", 90, 82), ResetTake(2, "Walk", 90, 84), ResetTake(3, "Walk", 90, 80),
            ResetTake(4, "Breathe", 90, 88), ResetTake(5, "Breathe", 90, 87), ResetTake(6, "Breathe", 90, 89),
            ResetTake(7, "Water", 90, 70), ResetTake(8, "Water", 90, 70), // two known: not ranked yet
            ResetTake(9, "Water"),
        )
        val r = Pulse.records(acts, takes)
        assertEquals(3, r[0].taken); assertEquals(3, r[0].known); assertEquals(-8.0, r[0].avg!!, 1e-9)
        assertEquals(3, r[1].taken); assertEquals(2, r[1].known)
        assertEquals(0, r[3].taken); assertNull(r[3].avg)
        // ranked by the biggest fall (Walk -8, Breathe -2), then the least tried (Stretch 0, then Water 3)
        assertEquals(listOf("Walk", "Breathe", "Stretch"), Pulse.offer(acts, takes).map { it.action })
        assertEquals(listOf("Walk", "Breathe", "Stretch", "Water"), Pulse.offer(acts, takes, 4).map { it.action })
        assertTrue(Pulse.offer(emptyList(), takes).isEmpty())
    }

    @Test fun nudgeOnlyInTheDayAndTwoHoursApart() {
        val z = ZoneOffset.UTC
        val t = at(d0, 12)
        assertTrue(Pulse.mayNudge(t, 0L, z))
        assertFalse(Pulse.mayNudge(t, t - 2 * 3_600_000L + 1, z))
        assertTrue(Pulse.mayNudge(t, t - 2 * 3_600_000L, z))
        assertFalse(Pulse.mayNudge(at(d0, 7, 59), 0L, z))
        assertTrue(Pulse.mayNudge(at(d0, 8), 0L, z))
        assertTrue(Pulse.mayNudge(at(d0, 21, 59), 0L, z))
        assertFalse(Pulse.mayNudge(at(d0, 22), 0L, z))
    }

    @Test fun listEditsKeepItShortAndClean() {
        var l = emptyList<String>()
        l = Pulse.edit(l, PulseCmd.Add("  A walk, outside "))
        assertEquals(listOf("A walk  outside"), l)
        l = Pulse.edit(l, PulseCmd.Add("a walk  OUTSIDE"))
        assertEquals(1, l.size)
        l = Pulse.edit(l, PulseCmd.Add("   "))
        assertEquals(1, l.size)
        for (i in 1..10) l = Pulse.edit(l, PulseCmd.Add("Action $i"))
        assertEquals(Pulse.MAX_ACTIONS, l.size)
        l = Pulse.edit(l, PulseCmd.Move("Action 1", up = true))
        assertEquals("Action 1", l[0])
        l = Pulse.edit(l, PulseCmd.Move("Action 1", up = true))
        assertEquals("Action 1", l[0])
        l = Pulse.edit(l, PulseCmd.Move(l.last(), up = false))
        assertEquals(Pulse.MAX_ACTIONS, l.size)
        l = Pulse.edit(l, PulseCmd.Remove("Action 1"))
        assertFalse("Action 1" in l)
        // a tap's line keeps the action whole, even with a comma typed into it
        val t = ResetTake(123L, "Tea, then a walk")
        assertEquals(ResetTake(123L, "Tea  then a walk"), ResetTake.parse(t.line()))
        assertNull(ResetTake.parse("x,walk"))
        assertNull(ResetTake.parse("5,"))
    }

    // ---------------------------------------------------------------- T2

    private fun ev(d: LocalDate, h: Int, m: Int, len: Int) = MeetEv(at(d, h, m), at(d, h, m) + len * MIN)

    @Test fun meetingDaysCountOverlapsOnceAndFindBackToBackRuns() {
        val evs = listOf(
            ev(d0, 9, 0, 30), ev(d0, 9, 30, 30), ev(d0, 10, 4, 30), // a run of 3 (gaps 0 and 4 min)
            ev(d0, 11, 0, 60), ev(d0, 11, 30, 60), // overlapping: 90 min, back to back
            ev(d0, 15, 0, 30), // alone (gap 2 h)
            ev(d0.plusDays(1), 10, 0, 45),
        )
        val ds = Pulse.meetDays(evs, zone)
        assertEquals(2, ds.size)
        val a = ds[0]
        assertEquals(d0, a.date)
        assertEquals(6, a.count)
        assertEquals(30 + 30 + 30 + 90 + 30, a.minutes)
        assertEquals(2, a.runs)
        assertEquals(3, a.longest)
        assertEquals(MeetKind.HEAVY, a.kind) // 3 h 30 m
        assertEquals(MeetDay(d0.plusDays(1), 45, 1, 0, 1), ds[1])
        // a 6-minute gap is not back to back
        assertEquals(0, Pulse.meetDays(listOf(ev(d0, 9, 0, 30), ev(d0, 9, 36, 30)), zone).single().runs)
        assertEquals(MeetKind.NONE, Pulse.meetKind(0))
        assertEquals(MeetKind.LIGHT, Pulse.meetKind(59))
        assertEquals(MeetKind.MEDIUM, Pulse.meetKind(60))
        assertEquals(MeetKind.MEDIUM, Pulse.meetKind(180))
        assertEquals(MeetKind.HEAVY, Pulse.meetKind(181))
    }

    @Test fun meetingGroupsAverageEachValueWithItsOwnCount() {
        fun rec(d: LocalDate, stress: Int?, asleep: Int?) = DayRec(d, stress = stress,
            night = asleep?.let { Sleep(Instant.ofEpochMilli(at(d, 0)), Instant.ofEpochMilli(at(d, 7)), it) })
        val from = d0
        val to = d0.plusDays(5)
        val days = listOf(
            MeetDay(d0, 240, 6, 2, 3), MeetDay(d0.plusDays(1), 200, 5, 1, 2), MeetDay(d0.plusDays(2), 30, 1, 0, 1),
        )
        val recs = listOf(
            rec(d0, 60, null), rec(d0.plusDays(1), 40, 400), rec(d0.plusDays(2), 10, 420), rec(d0.plusDays(3), 5, 450),
            rec(d0.plusDays(4), 4, 460), rec(d0.plusDays(6), null, 470),
        ).associateBy { it.date }
        val ready = mapOf(d0.plusDays(1) to 50, d0.plusDays(2) to 60, d0.plusDays(3) to 80)
        val l = Pulse.meetLoad(days, recs, { ready[it] }, from, to, setOf(d0.plusDays(5)))
        // d0+5 is tagged; d0+3 and d0+4 have band data and no meetings; nothing else
        assertEquals(1, l.skipped)
        assertEquals(5, l.days.size)
        val g = l.groups.associateBy { it.kind }
        val heavy = g.getValue(MeetKind.HEAVY)
        assertEquals(2, heavy.days)
        assertEquals(50.0, heavy.stress!!, 1e-9); assertEquals(2, heavy.stressN)
        assertEquals(410.0, heavy.asleep!!, 1e-9); assertEquals(2, heavy.asleepN) // the nights after: 400 and 420
        assertEquals(55.0, heavy.ready!!, 1e-9); assertEquals(2, heavy.readyN)
        assertEquals(1, g.getValue(MeetKind.LIGHT).days)
        assertEquals(2, g.getValue(MeetKind.NONE).days)
        assertEquals(0, g.getValue(MeetKind.MEDIUM).days)
        assertNull(g.getValue(MeetKind.MEDIUM).stress)
        // none days: the night after d0+4 (on d0+5) is not kept, so one sleep only
        assertEquals(1, g.getValue(MeetKind.NONE).asleepN)
    }

    // ---------------------------------------------------------------- T13

    private fun morn(d: LocalDate, rest: Double?, hrv: Double?, asleep: Int?, skin: Double?, steps: Int? = null) = DayRec(
        d, steps = steps, rest = rest, hrv = hrv, skin = skin,
        night = asleep?.let { Sleep(Instant.ofEpochMilli(at(d, 0)), Instant.ofEpochMilli(at(d, 8)), it) },
    )

    @Test fun spreadIsTheMiddleHalfFromTenValues() {
        assertNull(Pulse.spread(List(9) { it.toDouble() }))
        assertEquals(4.5, Pulse.spread(List(10) { it.toDouble() })!!, 1e-9)
        assertNull(Pulse.spread(List(12) { 5.0 }))
    }

    @Test fun distanceUsesSharedNumbersAndNeedsThree() {
        val sp = listOf(2.0, 10.0, 30.0, 0.2)
        val a = LookMorning(d0, 60.0, 50.0, 420, 0.0)
        assertEquals(0.0, Pulse.distance(a, a, sp)!!, 1e-12)
        val b = LookMorning(d0, 62.0, 40.0, 450, null) // gaps 1, -1, 1 over three numbers
        assertEquals(1.0, Pulse.distance(a, b, sp)!!, 1e-12)
        assertNull(Pulse.distance(a, LookMorning(d0, 62.0, null, 450, null), sp))
        // a number with no spread is not used
        assertNull(Pulse.distance(a, b, listOf(2.0, null, 30.0, 0.2)))
    }

    @Test fun lookAlikeFindsTheClosestEarlierMorningsAndHowTheyWent() {
        val today = d0.plusDays(60)
        val recs = ArrayList<DayRec>()
        for (k in 60 downTo 1) {
            val d = today.minusDays(k.toLong())
            val j = (k * 37 % 11) - 5 // -5..5
            recs += morn(d, 58.0 + j, 45.0 - j, 430 + 3 * j, 0.1 * j, steps = 8000 + k)
        }
        // three mornings exactly like today, one of them inside the last 7 days (left out), one tagged
        val todayRec = morn(today, 61.5, 42.0, 439, 0.3)
        recs.replaceAll { r ->
            when (r.date) {
                today.minusDays(20), today.minusDays(30), today.minusDays(3), today.minusDays(40) -> morn(r.date, 61.5, 42.0, 439, 0.3, steps = 12_345)
                else -> r
            }
        }
        recs += todayRec
        // the day after the 30-days-back match: its night and resting rate
        recs.replaceAll { r -> if (r.date == today.minusDays(29)) morn(r.date, 57.0, 46.0, 455, 0.0) else r }
        val la = Pulse.lookAlike(recs, today, setOf(today.minusDays(40)))!!
        assertEquals(today, la.today.date)
        assertEquals(3, la.matches.size)
        assertEquals(listOf(today.minusDays(20), today.minusDays(30)), la.matches.take(2).map { it.m.date })
        assertEquals(0.0, la.matches[0].distance, 1e-12)
        assertTrue(la.matches.none { it.m.date == today.minusDays(3) || it.m.date == today.minusDays(40) })
        assertEquals(1, la.skipped)
        val m30 = la.matches[1]
        assertEquals(12_345, m30.steps)
        assertEquals(455, m30.nextAsleep)
        assertEquals(57.0, m30.nextRest!!, 1e-9)
        assertNotNull(la.spreadRest)
        // ordered by closeness
        assertTrue(la.matches.zipWithNext().all { (x, y) -> x.distance <= y.distance })
    }

    @Test fun lookAlikeNeedsThreeNumbersAndThirtyMornings() {
        val today = d0.plusDays(40)
        val few = (20 downTo 1).map { k -> morn(today.minusDays(k.toLong()), 60.0 + k % 5, 45.0 - k % 7, 420 + k, 0.1 * (k % 3)) } + morn(today, 60.0, 45.0, 420, 0.0)
        val la = Pulse.lookAlike(few, today, emptySet())!!
        assertTrue(la.matches.isEmpty())
        assertEquals(13, la.searched) // 20 earlier, the last 7 left out
        // a morning with only 2 of the 4 numbers is not searched for
        assertNull(Pulse.lookAlike(few.dropLast(1) + morn(today, 60.0, null, 420, null), today, emptySet()))
    }
}

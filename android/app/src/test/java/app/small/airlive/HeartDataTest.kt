package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * 4.2c: the heart graph's data (HeartData.kt) on made-up days: lanes, rise tags and their causes, the at-rest count,
 * recovery from live seconds and from minutes, zones by hour, the distribution, day numbers (and the coverage count),
 * the usual middle half, the heat map, day ranges, compare, notes, the kept lanes, live HRV and the CSV. Made-up numbers only.
 */
class HeartDataTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 3, 10)
    private val start: Long = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun ms(min: Int, sec: Int = 0) = start + min * 60_000L + sec * 1000L
    private val hm: (Long) -> String = { t -> Fmt.clock(((t - start) / 60_000L).toInt()) }
    /** Age 35, resting 58: zone 2 from 134 bpm, zone 3 from 147. */
    private val zones = Zones(35, 58)

    /** A day at [base] bpm up to [upTo], with [set] overriding minutes (0 = no reading). */
    private fun bpm(base: Int = 70, upTo: Int = 1440, set: Map<Int, Int> = emptyMap()): IntArray =
        IntArray(1440) { m -> if (m >= upTo) 0 else set[m] ?: base }

    /** A ramp 70 -> 100 over 600..604 (a 30 bpm rise peaking at 604), back to 72 at 605. */
    private val ramp = mapOf(601 to 80, 602 to 90, 603 to 100, 604 to 100, 605 to 72)

    private fun lanes(
        acts: List<ActSeg> = emptyList(), steps: Map<Int, Int> = emptyMap(), floors: Map<Int, Int> = emptyMap(),
        sleeps: List<Pair<Long, Long>> = emptyList(), stages: List<StageRun> = emptyList(),
    ) = DayLanes(
        day, start, 1440, acts, IntArray(1440) { steps[it] ?: 0 }, null, null, IntArray(1440) { floors[it] ?: 0 }, stages, sleeps,
    )

    // ------------------------------------------------------------------ rises

    @Test fun riseWithStepsIsWalking() {
        val r = Rises.of(bpm(set = ramp), 1440, start, zones, lanes(steps = (598..604).associateWith { 100 }), hm)
        assertEquals(1, r.size)
        val x = r[0]
        // the first minute at the top; up from the lowest of the 5 minutes before; steps from 3 minutes before the climb
        assertEquals(ms(603), x.atMs)
        assertEquals(100, x.bpm)
        assertEquals(30, x.up)
        assertEquals(3, x.mins)
        assertEquals(ms(600), x.fromMs)
        assertEquals(RiseCause.WALKING, x.cause)
        assertEquals("Walking · 600 steps", x.words)
        assertEquals("0 floors, 600 steps in 09:57–10:03", x.detail)
    }

    @Test fun aPlateauIsTaggedWhereItReachedTheTop() {
        val r = Rises.of(bpm(set = (600..610).associateWith { 100 }), 1440, start, zones, lanes(), hm)
        val x = r.single()
        assertEquals(ms(600), x.atMs)
        assertEquals(30, x.up)
        assertEquals(1, x.mins)
    }

    @Test fun riseInARecordedRunIsTheSession() {
        val run = ActSeg(ms(595), ms(640), "Run", ActSrc.RECORDED)
        val r = Rises.of(bpm(set = ramp), 1440, start, zones, lanes(acts = listOf(run), steps = (598..604).associateWith { 160 }, floors = mapOf(600 to 3)), hm)
        assertEquals(RiseCause.SESSION, r.single().cause)
        assertEquals("Run · recorded", r.single().words)
    }

    @Test fun floorsComeBeforeSteps() {
        val r = Rises.of(bpm(set = ramp), 1440, start, zones, lanes(steps = (598..604).associateWith { 100 }, floors = mapOf(601 to 2, 602 to 1)), hm)
        assertEquals(RiseCause.STAIRS, r.single().cause)
        assertEquals("Stairs · 3 floors", r.single().words)
    }

    @Test fun riseWithNothingIsAtRest() {
        val r = Rises.of(bpm(set = ramp), 1440, start, zones, lanes(steps = mapOf(600 to 23)), hm)
        assertEquals(RiseCause.REST, r.single().cause)
        assertEquals("At rest", r.single().words)
        assertEquals("0 floors, 23 steps in 09:57–10:03", r.single().detail)
    }

    @Test fun riseAsleepAndPhoneMotion() {
        val asleep = Rises.of(bpm(set = ramp), 1440, start, zones, lanes(sleeps = listOf(ms(500) to ms(700))), hm)
        assertEquals(RiseCause.ASLEEP, asleep.single().cause)
        val phone = Rises.of(bpm(set = ramp), 1440, start, zones, lanes(acts = listOf(ActSeg(ms(598), ms(620), "Walk", ActSrc.PHONE))), hm)
        assertEquals(RiseCause.PHONE, phone.single().cause)
        assertEquals("Walk · phone", phone.single().words)
        // a few steps under the 150 line do not make it walking
        val few = Rises.of(bpm(set = ramp), 1440, start, zones, lanes(steps = (598..604).associateWith { 21 }), hm)
        assertEquals(RiseCause.REST, few.single().cause)
    }

    @Test fun aRiseNeedsReadingsBeforeIt() {
        // a gap of ten minutes, then 110: nothing in the 5 minutes before to rise from
        val set = (591..600).associateWith { 0 } + mapOf(601 to 110)
        assertTrue(Rises.of(bpm(set = set), 1440, start, zones, lanes(), hm).isEmpty())
        // small wobbles are not rises
        assertTrue(Rises.of(bpm(set = mapOf(600 to 85, 601 to 90)), 1440, start, zones, lanes(), hm).isEmpty())
        // no lanes = no cause = no tag
        assertTrue(Rises.of(bpm(set = ramp), 1440, start, zones, null, hm).isEmpty())
    }

    @Test fun twoPeaksWithinTenMinutesAreOne() {
        val set = ramp + mapOf(606 to 70, 607 to 70, 608 to 70, 609 to 110, 610 to 112, 611 to 70)
        val r = Rises.of(bpm(set = set), 1440, start, zones, lanes(), hm)
        assertEquals(1, r.size)
        assertEquals(112, r[0].bpm)
        assertEquals(ms(610), r[0].atMs)
    }

    @Test fun aZone3PeakIsARiseWithoutTheJump() {
        // a slow climb to 150 (zone 3 from 147), never 25 bpm in 5 minutes
        val set = (0 until 80).associate { 500 + it to (70 + it).coerceAtMost(150) } + (580..585).associateWith { 150 } + mapOf(586 to 70)
        val r = Rises.of(bpm(set = set), 1440, start, zones, lanes(), hm)
        assertEquals(1, r.size)
        assertEquals(150, r[0].bpm)
        assertTrue(r[0].up < Rises.UP)
    }

    @Test fun restWordsAndUsual() {
        assertEquals("1 rise at rest today · usual 1 a day", Rises.restWords(1, 1, true))
        assertEquals("3 rises at rest this day", Rises.restWords(3, null, false))
        assertEquals(2, HrPro.median(listOf(1, 2, 2, 3, 0, 4, 2)))
    }

    // ------------------------------------------------------------------ recovery

    private val run = ActSeg(ms(600), ms(640), "Run", ActSrc.SESSION)
    private val runBpm = (600 until 640).associateWith { 150 } + mapOf(640 to 136, 641 to 130, 642 to 100)

    @Test fun recoveryFromMinutes() {
        val r = Recovery.of(lanes(acts = listOf(run)), bpm(set = runBpm), 1440, null, start, zones, ms(700), null)
        val x = r.first { it.name == "Run" }
        assertEquals(150, x.endBpm)
        assertEquals(14, x.drop1)
        assertEquals(20, x.drop2)
        assertFalse(x.beat)
        assertFalse(x.open)
        assertEquals("Per minute, as HEART counts its drop", x.srcWords)
        assertEquals("−14 bpm in 1 min", x.tag)
        assertEquals(40, x.minutes)
    }

    /** Round 5 C-78 / P-74: live seconds (about 7 bpm higher) no longer give the drop: the one minute rule, as HEART's card. */
    @Test fun recoveryFromLiveSeconds() {
        val secs = ByteArray(1440 * 60)
        for (s in 600 * 60 until 640 * 60) secs[s] = 150.toByte()
        secs[640 * 60 + 59] = 135.toByte()
        secs[641 * 60 + 59] = 128.toByte()
        val x = Recovery.of(lanes(acts = listOf(run)), bpm(set = runBpm), 1440, secs, start, zones, ms(700), null).first { it.name == "Run" }
        assertFalse(x.beat)
        assertEquals(14, x.drop1)
        assertEquals(20, x.drop2)
        assertEquals("Per minute, as HEART counts its drop", x.srcWords)
    }

    @Test fun recoveryOpenUntilTwoMinutes() {
        val early = Recovery.of(lanes(acts = listOf(run)), bpm(upTo = 641, set = runBpm), 641, null, start, zones, ms(640, 30), null).first { it.name == "Run" }
        assertTrue(early.open)
        assertNull(early.drop1)
        val one = Recovery.of(lanes(acts = listOf(run)), bpm(upTo = 641, set = runBpm), 641, null, start, zones, ms(641, 10), null).first { it.name == "Run" }
        assertTrue(one.open)
        assertEquals(14, one.drop1)
        assertNull(one.drop2)
        // a recording still running is listed as open
        val rec = Recovery.of(lanes(), bpm(), 700, null, start, zones, ms(700), ms(690))
        assertTrue(rec.any { it.name == "Recording" && it.open })
    }

    @Test fun aZone3EffortOutsideSessions() {
        val set = (300 until 305).associateWith { 150 } + mapOf(305 to 140, 306 to 128)
        val r = Recovery.of(lanes(), bpm(set = set), 1440, null, start, zones, ms(700), null)
        val x = r.single()
        assertEquals("Zone 3+ effort", x.name)
        assertEquals(ms(305), x.toMs)
        assertEquals(10, x.drop1)
        assertEquals(22, x.drop2)
        // inside a session it is not counted again; under 3 minutes it is not an effort
        assertTrue(Recovery.of(lanes(acts = listOf(ActSeg(ms(290), ms(310), "Walk", ActSrc.SESSION))), bpm(set = set), 1440, null, start, zones, ms(700), null).none { it.name == "Zone 3+ effort" })
        assertTrue(Recovery.of(lanes(), bpm(set = (300 until 302).associateWith { 150 }), 1440, null, start, zones, ms(700), null).isEmpty())
    }

    @Test fun usualRecoveryIsTheMedianOfThreeOrMore() {
        fun w(d1: Int, d2: Int) = Recov("Walk", 0, 1, 120, d1, d2, false, false)
        val u = Recovery.usual(listOf(w(10, 15), w(12, 17), w(14, 20), Recov("Zone 3+ effort", 0, 1, 160, 20, 30, false, false), w(9, 9).copy(open = true)))
        // round 5 C-78: like for like as HEART's usual: every band session is "a workout", a zone 3+ effort its own kind
        assertEquals(RecovUsual(12, 17, 3), u["Workout"])
        assertNull(u["Zone 3+ effort"])
        val all = Recovery.usual(listOf(w(10, 15), w(12, 17), Recov("Run", 0, 1, 160, 20, 30, false, false)))
        assertEquals(RecovUsual(12, 17, 3), all["Workout"])
        assertEquals("−14", minus(14))
        assertEquals("+3", minus(-3))
    }

    // ------------------------------------------------------------------ zones by hour, distribution

    @Test fun hourCellsHoldTheHighestZoneHeldTwoMinutes() {
        val set = mapOf(600 to 140, 601 to 140) + mapOf(660 to 150, 661 to 140, 662 to 140) + mapOf(720 to 150, 721 to 150, 722 to 150) + mapOf(780 to 150)
        val src = ByteArray(1440) { HrSrc.SYNCED.ordinal.toByte() }.also { for (m in 600..659) it[m] = HrSrc.LIVE.ordinal.toByte() }
        val c = HourZones.of(bpm(base = 70, upTo = 1335, set = set), src, 1335, zones)
        assertEquals(24, c.size)
        assertEquals(2, c[10].zone); assertEquals(2, c[10].held); assertEquals(60, c[10].live)
        assertEquals(2, c[11].zone); assertEquals(3, c[11].held)
        assertEquals(3, c[12].zone); assertEquals(3, c[12].held)
        // one minute of zone 3 alone is not held
        assertEquals(0, c[13].zone)
        assertEquals(60, c[13].data)
        // 22:00-22:15 is the hour's span so far; nothing after now
        assertEquals(15, c[22].span); assertEquals(15, c[22].data)
        assertEquals(0, c[23].span); assertEquals(0, c[23].data)
    }

    @Test fun distributionBinsAndUsual() {
        val today = IntArray(1440) { m -> when { m < 10 -> 62; m < 30 -> 81; m < 35 -> 99; else -> 0 } }
        val d = Dists.of(today, 1440, listOf(IntArray(1440) { if (it < 20) 81 else 0 }, IntArray(1440) { if (it < 40) 81 else 0 }))!!
        assertEquals(60, d.lo)
        assertEquals(10, d.counts[0])
        assertEquals(20, d.counts[(80 - 60) / 5])
        assertEquals(5, d.counts[(95 - 60) / 5])
        assertEquals(35, d.counts.sum())
        assertEquals(4, d.top)
        assertEquals(30f, d.usual!![4])
        assertEquals(81, d.median)
        assertEquals(62, d.lowest); assertEquals(99, d.highest)
        assertNull(Dists.of(IntArray(1440), 1440, emptyList()))
        assertNull(Dists.of(today, 1440, listOf(today))!!.usual)
    }

    // ------------------------------------------------------------------ day numbers

    @Test fun coverageCountsFromMidnightToNow() {
        // now 22:15: the span is 22 h 15 m (1,335 minutes), not 22 h 16 m
        val now = 22 * 60 + 15
        val missing = (100 until 174).toSet() // 74 minutes without a reading
        val b = IntArray(1440) { m -> if (m >= now || m in missing) 0 else 80 }
        val n = DayNumbers.of(b, now, start, { false }, 56)
        assertEquals(1335, n.span)
        assertEquals(1261, n.cover)
        assertEquals("21 h 01 m of 22 h 15 m", DayNumbers.coverWords(n))
        assertEquals(94, n.coverPct)
        assertEquals(23, n.hoursSpan)
        assertEquals(23, n.hours) // hour 1 and 2 still hold readings
        assertEquals(56, n.rest)
    }

    @Test fun dayNumbersAveragesDipAndBeats() {
        val b = IntArray(1440) { m -> when { m < 360 -> 55; m < 1200 -> 85; else -> 0 } }
        b[500] = 140; b[30] = 49
        val n = DayNumbers.of(b, 1440, start, { m -> m < 360 }, null)
        assertEquals(55, n.sleeping) // 359 minutes at 55 and one at 49 round to 55
        assertEquals(85, n.waking)
        // round 7 P-109: the Night dip is no longer this day's sleeping against its own waking average (1 - 55/85 = 35 %):
        // it is THE dip of the night that ended on the day (Insights.nightDip), passed in by the graph's load
        assertNull(n.dip)
        assertEquals(30, DayNumbers.of(b, 1440, start, { m -> m < 360 }, null, dip = 30).dip)
        assertEquals(49, n.low); assertEquals(ms(30), n.lowAt)
        assertEquals(140, n.high); assertEquals(ms(500), n.highAt)
        assertEquals(b.sumOf { it.toLong() }, n.beats)
        assertEquals(1200, n.cover)
        assertNull(DayNumbers.of(IntArray(1440) { 80 }, 1440, start, { false }, null).dip)
    }

    @Test fun usualIsTheMiddleHalfOfSevenOrMoreDays() {
        fun nums(avg: Int) = DayNums(avg, null, null, null, 0, null, 0, null, null, 0, 0, 0, 0, 0)
        val u = DayNumbers.usual((1..7).map { nums(it) })
        assertEquals(Usual(2.5, 5.5, 7), u[NumKey.AVG])
        assertNull(u[NumKey.WAKING])
        assertTrue(DayNumbers.usual((1..6).map { nums(it) }).isEmpty())
        assertEquals(VsMark.ABOVE to 2.5, DayNumbers.vs(8.0, u.getValue(NumKey.AVG)))
        assertEquals(VsMark.BELOW, DayNumbers.vs(1.0, u.getValue(NumKey.AVG)).first)
        assertEquals(VsMark.NORMAL, DayNumbers.vs(4.0, u.getValue(NumKey.AVG)).first)
        // less than a whole unit outside rounds to normal
        assertEquals(VsMark.NORMAL, DayNumbers.vs(5.9, u.getValue(NumKey.AVG)).first)
    }

    // ------------------------------------------------------------------ several days

    private fun hd(d: LocalDate, b: IntArray): HeartDay {
        val s = d.atStartOfDay(zone).toInstant().toEpochMilli()
        return HeartDay(d, s, b, b.copyOf(), b.copyOf(), ByteArray(b.size) { if (b[it] > 0) HrSrc.SYNCED.ordinal.toByte() else 0 }, null, b.size, emptyList())
    }

    @Test fun heatMapAndMostActiveDay() {
        val d1 = day.minusDays(1)
        val days = mapOf(
            day to hd(day, IntArray(1440) { m -> if (m in 480 until 540) 150 else if (m in 600 until 603) 90 else 70 }),
            d1 to hd(d1, IntArray(1440) { m -> if (m in 480 until 500) 140 else 0 }),
        )
        val g = HeatMap.of(listOf(d1, day), days::get)
        assertEquals(140f, g.at(0, 8))
        assertTrue(g.at(0, 9).isNaN())
        assertEquals(150f, g.at(1, 8))
        assertEquals(71f, g.at(1, 10)) // 57 minutes at 70 and 3 at 90
        val a = HeatMap.active(listOf(d1, day), days::get, zones)!!
        assertEquals(day, a.date); assertEquals(60, a.z2); assertEquals(8, a.hour); assertEquals(150, a.hourAvg)
        assertNull(HeatMap.active(listOf(d1), days::get, null))
        assertEquals(0, HeatMap.step(48f)); assertEquals(1, HeatMap.step(61f)); assertEquals(7, HeatMap.step(130f))
    }

    @Test fun dayRangesTakeEachDaysNumbers() {
        val b = IntArray(1440) { m -> when { m < 10 -> 50; m < 20 -> 140; m < 1000 -> 80; else -> 0 } }
        val l = lanes(acts = listOf(ActSeg(ms(100), ms(130), "Walk", ActSrc.PHONE), ActSeg(ms(200), ms(220), "Vehicle", ActSrc.PHONE)), steps = mapOf(5 to 300, 6 to 200))
        val r = DayRanges.of(day, hd(day, b), l, 57, zones)
        assertEquals(50, r.low); assertEquals(140, r.high); assertEquals(57, r.rest); assertEquals(10, r.z2)
        assertEquals((10 * 50 + 10 * 140 + 980 * 80) / 1000, r.avg)
        assertEquals(30, r.active) // the vehicle does not count
        assertEquals(500, r.steps)
        val empty = DayRanges.of(day, null, null, null, zones)
        assertNull(empty.low); assertNull(empty.z2); assertNull(empty.steps)
    }

    // ------------------------------------------------------------------ compare

    @Test fun compareShiftsADayOntoTheShownAxis() {
        val mon = day.minusDays(1)
        val b = IntArray(1440) { m -> if (m < 600) 70 else if (m < 665) 140 else 0 }
        val s = Compares.shifted(hd(mon, b), start)
        assertEquals(start, s.t0)
        assertEquals(70f, s.v[0])
        assertTrue(s.v[700].isNaN())
        val (z2, hi, lo) = Compares.nums(s, 1440, zones)
        assertEquals(65, z2); assertEquals(140, hi); assertEquals(70, lo)
        // by 10:30 only 30 of those minutes had happened
        assertEquals(30, Compares.nums(s, 630, zones).first)
        assertEquals("−39 vs Mon", Compares.delta(26, 65, "Mon"))
        assertEquals("same as Mon", Compares.delta(146, 146, "Mon"))
        assertEquals("+4 vs Mon", Compares.delta(60, 56, "Mon"))
        assertNull(Compares.delta(null, 3, "Mon"))
        assertEquals(mon, Compares.day(CompareKind.YESTERDAY, day, null, null))
        assertEquals(day.minusDays(9), Compares.day(CompareKind.DAY, day, day.minusDays(9), null))
        assertEquals(day.minusDays(3), Compares.day(CompareKind.ACTIVE, day, null, ActiveDay(day.minusDays(3), 90, 8, 151)))
        assertNull(Compares.day(CompareKind.USUAL, day, null, null))
        val g = Compares.ghost(FloatArray(288) { if (it < 100) 75f else Float.NaN }, start)
        assertEquals(start + 150_000L, g.t0)
        assertEquals(300_000L, g.stepMs)
    }

    // ------------------------------------------------------------------ lanes

    @Test fun activityLaneMergesSessionsRecordingsAndPhone() {
        val end = start + 86_400_000L
        val acts = Lanes.acts(
            start, end, listOf(Triple(ms(18 * 60), ms(18 * 60 + 40), "Run"), Triple(ms(7 * 60), ms(7 * 60 + 30), "Walk")),
            listOf(ms(18 * 60) to ms(18 * 60 + 41)),
            listOf(
                DoingMark(ms(9 * 60), Doing.WALK, 'g'), DoingMark(ms(9 * 60 + 30), Doing.STILL, 'g'),
                DoingMark(ms(11 * 60), Doing.WALK, 'g'), DoingMark(ms(11 * 60 + 1), Doing.STILL, 'g'),
                DoingMark(ms(12 * 60), Doing.VEHICLE, 'g'), DoingMark(ms(12 * 60 + 20), Doing.STILL, 'g'),
                DoingMark(ms(18 * 60), Doing.RUN, 'g'), DoingMark(ms(18 * 60 + 41), Doing.STILL, 'g'),
            ), end,
        )
        // the band's run session and the recording over it are one: the recording, named by the phone's motion
        assertEquals(listOf("Walk · band session", "Walk · phone", "Vehicle · phone", "Run · recorded", "Run · phone"), acts.map { it.words })
        assertTrue(acts.first { it.name == "Vehicle" }.vehicle)
        // a walk of one minute is dropped; a walk with no later change runs to now
        val open = Lanes.acts(start, end, emptyList(), emptyList(), listOf(DoingMark(ms(600), Doing.WALK, 'g')), ms(640))
        assertEquals(ms(640), open.single().toMs)
        // a change before midnight carries into the day
        val carried = Lanes.acts(start, end, emptyList(), emptyList(), listOf(DoingMark(start - 600_000L, Doing.WALK, 'g'), DoingMark(ms(5), Doing.STILL, 'g')), end)
        assertEquals(start, carried.single().fromMs)
    }

    @Test fun workoutNames() {
        assertEquals("Run", Lanes.workoutName("run", null))
        assertEquals("Run", Lanes.workoutName("treadmill run", null))
        assertEquals("Walk", Lanes.workoutName("walk", null))
        assertEquals("Hike", Lanes.workoutName("hike", null))
        assertEquals("Cycle", Lanes.workoutName("ride", null))
        assertEquals("Strength training", Lanes.workoutName("strength training", null))
        assertEquals("Evening session", Lanes.workoutName("workout", "Evening session"))
        assertEquals("Workout", Lanes.workoutName("workout", null))
    }

    @Test fun rowsSpreadOverHoursAndMinutes() {
        val r = HcRow(Kind.TOTAL_KCAL, "band", Instant.ofEpochMilli(ms(9 * 60 + 30)), Instant.ofEpochMilli(ms(10 * 60 + 30)), 100.0)
        val h = Lanes.perHour(listOf(r), start)
        assertEquals(50f, h[9], 0.01f); assertEquals(50f, h[10], 0.01f); assertTrue(h[11].isNaN())
        // a row from before midnight only adds its part inside the day
        val early = HcRow(Kind.TOTAL_KCAL, "band", Instant.ofEpochMilli(start - 1_800_000L), Instant.ofEpochMilli(start + 1_800_000L), 80.0)
        assertEquals(40f, Lanes.perHour(listOf(early), start)[0], 0.01f)
        val f = HcRow(Kind.FLOORS, "band", Instant.ofEpochMilli(ms(600)), Instant.ofEpochMilli(ms(602)), 3.0)
        val m = Lanes.perMinute(listOf(f), start, 1440)
        assertEquals(1, m[600]); assertEquals(2, m[601]); assertEquals(3, m.sum())
        val point = HcRow(Kind.FLOORS, "band", Instant.ofEpochMilli(ms(700)), Instant.ofEpochMilli(ms(700)), 2.0)
        assertEquals(2, Lanes.perMinute(listOf(point), start, 1440)[700])
        // a row's floors stay in its own minutes (no half floor carried into a later row's minute), float error included
        fun fl(a: Int, b: Int, v: Double) = HcRow(Kind.FLOORS, "band", Instant.ofEpochMilli(ms(a)), Instant.ofEpochMilli(ms(b)), v)
        val two = Lanes.perMinute(listOf(fl(100, 102, 1.0), fl(600, 601, 1.0)), start, 1440)
        assertEquals(1, two[101]); assertEquals(1, two[600]); assertEquals(2, two.sum())
        val seventh = Lanes.perMinute(listOf(fl(200, 207, 1.0)), start, 1440)
        assertEquals(1, seventh.sum()); assertEquals(1, (200 until 207).sumOf { seventh[it] })
        // a point from before midnight is not today's
        val before = HcRow(Kind.FLOORS, "band", Instant.ofEpochMilli(start - 30_000L), Instant.ofEpochMilli(start - 30_000L), 2.0)
        assertEquals(0, Lanes.perMinute(listOf(before), start, 1440).sum())
        val kBefore = HcRow(Kind.TOTAL_KCAL, "band", Instant.ofEpochMilli(start - 600_000L), Instant.ofEpochMilli(start - 600_000L), 9.0)
        assertTrue(Lanes.perHour(listOf(kBefore), start)[0].isNaN())
        assertEquals(listOf(StageRun(ms(0), ms(30), 2), StageRun(ms(30), ms(60), 3), StageRun(ms(60), ms(70), 0)), Lanes.stages(listOf(
            HcRow(Kind.DEEP, "band", Instant.ofEpochMilli(ms(30)), Instant.ofEpochMilli(ms(60)), 30.0),
            HcRow(Kind.LIGHT, "band", Instant.ofEpochMilli(ms(0)), Instant.ofEpochMilli(ms(30)), 30.0),
            HcRow(Kind.AWAKE, "band", Instant.ofEpochMilli(ms(60)), Instant.ofEpochMilli(ms(70)), 10.0),
            HcRow(Kind.STEPS, "band", Instant.ofEpochMilli(ms(60)), Instant.ofEpochMilli(ms(70)), 10.0),
        )))
        assertNull(Lanes.phone(IntArray(10) { -1 }))
        assertEquals(5, Lanes.phone(IntArray(10) { if (it == 3) 5 else -1 })!![3])
    }

    @Test fun dayLanesStepsPhoneSleepAndTotals() {
        val l = DayLanes(
            day, start, 1440,
            listOf(ActSeg(ms(100), ms(130), "Run", ActSrc.SESSION), ActSeg(ms(110), ms(140), "Run", ActSrc.PHONE), ActSeg(ms(300), ms(310), "Walk", ActSrc.PHONE)),
            IntArray(1440) { if (it in 100 until 110) 100 else 0 }, ms(600), IntArray(1440) { if (it >= 590) 10 else 0 }, null,
            listOf(StageRun(ms(0), ms(60), 2), StageRun(ms(60), ms(90), 3), StageRun(ms(90), ms(95), 0)), listOf(ms(0) to ms(95)),
            kcalHour = FloatArray(24) { if (it < 2) 80f else Float.NaN },
        )
        assertEquals(1000, l.stepsIn(100, 110))
        // phone steps count only after the band's newest synced steps
        assertEquals(10 * 10, l.stepsIn(590, 610))
        assertEquals(1000 + 840 * 10, l.stepsTotal)
        assertTrue(l.asleepAt(ms(70)))
        assertFalse(l.asleepAt(ms(200)))
        assertEquals(3, l.stageAt(ms(70)))
        assertEquals(listOf(5, 0, 60, 30), l.stageTotals!!.toList())
        assertEquals(30 + 10, l.activeMin) // the phone run inside the session is not counted twice
        assertEquals(160.0, l.kcalTotal!!, 0.01)
    }

    @Test fun emptyLaneWords() {
        val e = DayLanes(day, start, 1440)
        assertEquals("No sessions or phone motion yet", Lanes.empty(Lane.ACTIVITY, e, true, false))
        assertEquals("No steps from your band yet", Lanes.empty(Lane.STEPS, e, true, false))
        assertEquals("No sleep stages for this night", Lanes.empty(Lane.SLEEP, e, true, false))
        assertEquals("Band not connected", Lanes.empty(Lane.HRV, e, true, false))
        assertEquals("No HRV reading", Lanes.empty(Lane.HRV, e, false, false))
        assertEquals("No calories from your band yet", Lanes.empty(Lane.CALORIES, e, true, false))
        assertEquals("Places is off · Turn on", Lanes.empty(Lane.PLACES, e, true, false))
        assertEquals("Places show in Day view", Lanes.empty(Lane.PLACES, e, true, true))
        assertEquals("No saved place", Lanes.empty(Lane.PLACES, DayLanes(day, start, 1440, places = emptyList()), true, false))
        assertEquals("No night values: band not worn", Lanes.empty(Lane.NIGHT, e, true, false))
        assertNull(Lanes.empty(Lane.HRV, DayLanes(day, start, 1440, hrvNight = 44.0), true, false))
    }

    @Test fun laneSetLineParseMoveToggle() {
        val d = LaneSet()
        // 5.2 row 16a: two lanes by default
        assertEquals(listOf(Lane.STEPS, Lane.SLEEP), d.shown)
        assertEquals(d, LaneSet.parse(null))
        assertEquals(d, LaneSet.parse(d.line()))
        assertFalse(d.line().contains(','))
        val m = d.toggle(Lane.HRV).move(Lane.HRV, -10).toggle(Lane.STEPS)
        assertEquals(listOf(Lane.HRV, Lane.SLEEP), m.shown)
        assertEquals(m, LaneSet.parse(m.line()))
        assertEquals(m, m.move(Lane.HRV, -1))
        // a partial line of this version keeps the lanes it names and adds the rest (the rest at their default)
        val p = LaneSet.parse("v2;NIGHT+;BOGUS+;STEPS-")
        assertEquals(Lane.NIGHT, p.order.first())
        assertEquals(Lane.entries.size, p.order.size)
        assertTrue(Lane.NIGHT in p.on); assertFalse(Lane.STEPS in p.on); assertTrue(Lane.SLEEP in p.on); assertFalse(Lane.ACTIVITY in p.on)
    }

    @Test fun settingsKeepTheLanes() {
        val old = AppSettings().line().split(',').take(14).joinToString(",")
        assertEquals(LaneSet(), AppSettings.parse(old).lanes)
        val s = AppSettings(lanes = LaneSet().toggle(Lane.PLACES).move(Lane.PLACES, -6))
        assertEquals(s, AppSettings.parse(s.line()))
        assertEquals(s.lanes, AppSettings().with(SettingCmd.SetLanes(s.lanes)).lanes)
    }

    // ------------------------------------------------------------------ notes, kept lanes, live HRV, CSV

    @Test fun notesLineAndStore() {
        val n = HrNote(ms(650), NoteKind.CUSTOM, "tea, then\na walk")
        assertEquals(HrNote(ms(650), NoteKind.CUSTOM, "tea  then a walk"), HrNote.parse(n.line()))
        assertEquals("Coffee", HrNote(1, NoteKind.COFFEE).words)
        assertEquals("Custom", HrNote(1, NoteKind.CUSTOM).words)
        assertNull(HrNote.parse("x,COFFEE"))
        val f = tmp.newFile("notes.csv").also { it.delete() }
        val st = NoteStore(f)
        assertTrue(st.all().isEmpty())
        st.put(HrNote(ms(700), NoteKind.MEAL))
        st.put(HrNote(ms(650), NoteKind.COFFEE))
        st.put(HrNote(ms(700), NoteKind.STRESS)) // the same minute replaces
        assertEquals(listOf(NoteKind.COFFEE, NoteKind.STRESS), NoteStore(f).all().map { it.kind })
        st.remove(ms(650))
        assertEquals(1, NoteStore(f).all().size)
        val v = st.version
        st.deleteAll()
        assertTrue(st.all().isEmpty() && !f.exists() && st.version > v)
    }

    @Test fun keptLanesRoundTrip() {
        val st = LaneStore(tmp.newFolder("lanes"))
        assertNull(st.get(day))
        val kcal = FloatArray(24) { if (it < 3) 80.5f + it else Float.NaN }
        val floors = IntArray(1440).also { it[600] = 2; it[601] = 1 }
        st.put(day, LaneStore.Part(stages = listOf(StageRun(ms(0), ms(30), 2), StageRun(ms(30), ms(60), 3)), kcalHour = kcal))
        st.put(day, LaneStore.Part(floors = floors, workouts = listOf(Triple(ms(600), ms(640), "Run: easy; long"))))
        val p = st.get(day)!!
        assertEquals(listOf(StageRun(ms(0), ms(30), 2), StageRun(ms(30), ms(60), 3)), p.stages)
        assertEquals(81.5f, p.kcalHour!![1], 0.01f)
        assertTrue(p.kcalHour!![5].isNaN())
        assertEquals(24, p.kcalHour!!.size)
        assertEquals(2, p.floors!![600]); assertEquals(1440, p.floors!!.size); assertEquals(3, p.floors!!.sum())
        assertEquals(Triple(ms(600), ms(640), "Run  easy  long"), p.workouts!!.single())
        // a part given replaces the kept one; others stay
        st.put(day, LaneStore.Part(stages = emptyList()))
        assertTrue(st.get(day)!!.stages!!.isEmpty())
        assertEquals(1, st.get(day)!!.workouts!!.size)
        st.put(day.minusDays(3), LaneStore.Part(kcalHour = kcal))
        st.deleteBefore(day)
        assertNull(st.get(day.minusDays(3)))
        assertNotNull(st.get(day))
        assertTrue(st.bytes() > 0)
        st.deleteAll()
        assertNull(st.get(day))
    }

    @Test fun liveHrvFromBeatIntervals() {
        val dir = tmp.newFolder("hrv")
        val st = LiveHrvStore(dir, zone)
        // 41 beats alternating 800 / 820 ms: 40 differences of 20 ms -> RMSSD 20
        st.onRr(ms(600), List(41) { if (it % 2 == 0) 800 else 820 })
        val bin = 600 / 5
        assertEquals(20f, st.rmssd(day)!![bin], 0.01f)
        assertTrue(st.rmssd(day)!![bin + 1].isNaN())
        // a missed beat (more than 20 % jump) and an interval out of range are dropped
        st.onRr(ms(700), List(31) { if (it % 2 == 0) 800 else 810 } + listOf(1200, 2500, 810))
        assertEquals(10f, st.rmssd(day)!![700 / 5], 0.01f)
        // under 30 differences = no value for that 5 minutes
        st.onRr(ms(800), List(20) { 800 })
        assertTrue(st.rmssd(day)!![800 / 5].isNaN())
        st.flush()
        assertEquals(20f, LiveHrvStore(dir, zone).rmssd(day)!![bin], 0.01f)
        // a pause of more than 3 s between packets does not join two intervals
        val s2 = LiveHrvStore(tmp.newFolder("hrv2"), zone)
        s2.onRr(ms(900), listOf(800)); s2.onRr(ms(900) + 10_000L, listOf(950))
        assertNull(s2.rmssd(day))
        st.deleteAll()
        assertNull(LiveHrvStore(dir, zone).rmssd(day))
    }

    @Test fun csvOfTheMinutes() {
        val v = floatArrayOf(58f, Float.NaN, 140f)
        val s = HrSeries(ms(0), 60_000L, v, v, v, byteArrayOf(HrSrc.SYNCED.ordinal.toByte(), 0, HrSrc.LIVE.ordinal.toByte()), HrSeries.gapFlags(v, 60_000L))
        assertEquals("time,bpm,zone,source\n2026-03-10 00:00,58,0,band synced\n2026-03-10 00:02,140,2,band live\n", HrCsv.minutes(s, zones, zone))
        assertEquals("time,bpm,zone,source\n2026-03-10 00:00,58,,band synced\n2026-03-10 00:02,140,,band live\n", HrCsv.minutes(s, null, zone))
        assertEquals(2, HrCsv.rows(s))
    }

    // ------------------------------------------------------------------ the whole load on the made-up days

    private fun sampleView(p: HrPick, cmp: ComparePick = ComparePick()): Pair<HrView, DataExtra> {
        val z = SampleHeart.zone
        val now = Sample.now.toEpochMilli()
        val rests = SampleHeart.days.rests()
        val end = Instant.ofEpochMilli(HrRanges.window(p, now, z).toMs - 1).atZone(z).toLocalDate()
        val v = HrLoad.view(p, now, z, Sample34.zones, SampleHeart::day, RestPick.pick(end, rests), SampleHeart.live3, SampleHeart.days.marks())
        v.pro = HrPro.extra(v, Sample34.zones, z, SampleHeart::day, rests)
        val c12 = Clock12(true, z)
        return v to HrDataLoad.extra(v, Sample34.zones, z, SampleHeart::day, SampleHeart.days, rests, cmp, { c12.hm(it) }, null)
    }

    @Test fun loadTodayAgreesWithItself() {
        val (v, x) = sampleView(HrPick(), ComparePick(CompareKind.YESTERDAY))
        val today = SampleHeart.today
        assertEquals(listOf(today), x.lanes.map { it.date })
        val n = x.nums!!
        assertEquals(v.stats.high, n.high)
        assertEquals(v.stats.low, n.low)
        assertEquals(v.stats.highAt, n.highAt)
        val todayDay = SampleHeart.day(today)!!
        // every minute with a reading up to now is counted once, in the distribution and in the coverage
        assertEquals(n.cover, x.dist!!.counts.sum())
        assertEquals((0 until minOf(todayDay.upTo, todayDay.minutes)).count { todayDay.bpm[it] > 0 }, n.cover)
        assertEquals(24, x.hours!!.size)
        assertEquals(n.cover, x.hours!!.sumOf { it.data })
        // every rise is tagged with a cause from the lanes; the at-rest count matches the tags
        assertEquals(x.rises.count { it.cause == RiseCause.REST }, x.restRises)
        x.rises.forEach { assertTrue("${it.words} up ${it.up}", it.words.isNotEmpty() && it.up > 0 && it.fromMs < it.atMs) }
        // each band session or recording on the lanes has its recovery, named by the lane
        x.lanes.single().acts.filter { it.src != ActSrc.PHONE }.forEach { a -> assertTrue(a.words, x.recov.any { it.name == a.name && it.toMs == a.toMs }) }
        assertTrue(x.numsUsual.isNotEmpty())
        assertTrue(x.restTrend.size in 1..31 && x.restTrend.all { !it.first.isAfter(today) })
        assertTrue(x.hrvTrend.isNotEmpty() && x.hrvTrend.last().first <= today)
        assertNotNull(x.compare)
        assertEquals(Fmt.weekday(today.minusDays(1)), x.compare!!.label)
        assertEquals(2, x.notes.size)
        assertNull(x.heat)
        assertTrue(x.ranges.isEmpty())
        assertEquals(x.lanes.single(), x.lanesAt(Sample.now.toEpochMilli() - 1000L))
    }

    @Test fun loadSeveralDaysAndThirty() {
        val (_, five) = sampleView(HrPick(HrRange.D5))
        assertEquals(5, five.ranges.size)
        assertNull(five.nums)
        assertTrue(five.rises.isEmpty())
        five.ranges.filter { it.high != null }.forEach { assertTrue(it.low!! <= it.avg!! && it.avg <= it.high!!) }
        val (_, thirty) = sampleView(HrPick(HrRange.D30))
        assertEquals(30, thirty.heat!!.days.size)
        assertEquals(30 * 24, thirty.heat!!.avg.size)
        assertNotNull(thirty.active)
        val (_, usual) = sampleView(HrPick(), ComparePick(CompareKind.USUAL))
        usual.compare?.let { assertTrue(it.label.startsWith("usual ")) }
    }

    /** JVM timing on this PC of the whole data load for one Day (lanes, rises with 29 days of usual, recovery, numbers). */
    @Test fun loadTiming() {
        repeat(2) { sampleView(HrPick()) }
        val n = 5
        val t0 = System.nanoTime()
        repeat(n) { sampleView(HrPick()) }
        val ms = (System.nanoTime() - t0) / 1e6 / n
        println("HrDataLoad.extra + view for a Day (sample, 29 days back): %.1f ms".format(ms))
        assertTrue(ms < 5_000)
    }
}

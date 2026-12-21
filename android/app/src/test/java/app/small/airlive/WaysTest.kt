package app.small.airlive

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 4.10 fork B: T1 office days against home days, T4 when to leave, T5 usual walking speed, S5 what heat costs you, on
 * made-up stays, commutes, trails and sessions (UTC; every place is a made-up point in open sea). No real data.
 */
class WaysTest {
    private val z: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 3, 18)
    private val min = 60_000L
    private val home = Pin(0.0, -30.0)
    private val work = Pin(0.05, -30.0)
    private val elsewhere = Pin(0.1, -30.1)

    private fun t(d: LocalDate, clockMin: Int): Long = d.atStartOfDay(z).toInstant().toEpochMilli() + clockMin * min
    private fun stay(p: Pin, d: LocalDate, from: Int, to: Int) = Stay(p.lat, p.lon, t(d, from), t(d, to))

    // ------------------------------------------------------------ T1

    @Test fun officeDayFromTwoHoursAtWork() {
        val k = DayKindMath.classify(day, listOf(stay(home, day, 0, 480), stay(work, day, 510, 1020), stay(home, day, 1060, 1440)), home, work, z)
        assertEquals(DayKind.OFFICE, k.kind)
        assertEquals(510, k.workMin)
        assertTrue(k.startsHome)
        assertTrue(k.endsHome)
    }

    @Test fun homeDayIsMostOfTheDayAtHomeAndNoWork() {
        val k = DayKindMath.classify(day, listOf(stay(home, day, 0, 600), stay(elsewhere, day, 630, 720), stay(home, day, 740, 1440)), home, work, z)
        assertEquals(DayKind.HOME, k.kind)
        assertEquals(0, k.workMin)
        // 08:00-10:00 + 12:20-20:00 at home of 08:00-12:00 + 12:20-20:00 placed (the ride between is not placed)
        assertEquals(120 + 460, k.homeMin)
        assertEquals(120 + 90 + 460, k.knownMin)
    }

    @Test fun anHourAtWorkMakesAnOtherDayNotAHomeDay() {
        val k = DayKindMath.classify(day, listOf(stay(home, day, 0, 600), stay(work, day, 610, 670), stay(home, day, 680, 1440)), home, work, z)
        assertEquals(DayKind.OTHER, k.kind)
        assertEquals(60, k.workMin)
    }

    @Test fun aDayMostlyElsewhereIsOther() {
        val k = DayKindMath.classify(day, listOf(stay(home, day, 0, 500), stay(elsewhere, day, 520, 1300), stay(home, day, 1310, 1440)), home, work, z)
        assertEquals(DayKind.OTHER, k.kind)
    }

    @Test fun tooLittleOfTheDayPlacedIsNotCounted() {
        val k = DayKindMath.classify(day, listOf(stay(home, day, 0, 540), stay(home, day, 1300, 1440)), home, work, z)
        assertNull(k.kind)
        assertEquals(60, k.knownMin)
        // two hours at work still make an office day
        assertEquals(DayKind.OFFICE, DayKindMath.classify(day, listOf(stay(work, day, 600, 730)), home, work, z).kind)
    }

    @Test fun withoutWorkNoOfficeDays() {
        val k = DayKindMath.classify(day, listOf(stay(work, day, 0, 1440)), home, null, z)
        assertEquals(DayKind.OTHER, k.kind)
        assertNull(DayKindMath.classify(day, listOf(stay(work, day, 0, 1440)), null, null, z).kind)
    }

    @Test fun aTrailWithNoMoveIsOneStayAllDay() {
        val pts = listOf(Pt(t(day, 600), 0.0001, -30.0), Pt(t(day, 700), 0.0, -30.0001), Pt(t(day, 800), 0.0, -30.0))
        val d = DayTrail(day, pts, emptyList(), emptyList(), emptyMap(), 0, 0, 0, 0)
        val st = DayKindMath.stays(d, z, Long.MAX_VALUE)
        assertEquals(1, st.size)
        assertEquals(t(day, 0), st[0].from)
        assertEquals(t(day, 1440), st[0].to)
        assertEquals(DayKind.HOME, DayKindMath.classify(day, st, home, work, z).kind)
    }

    @Test fun aDayWithNoTrailIsCarriedHomeBetweenHomeEnds() {
        val d0 = KindDay(day, DayKind.OFFICE, 500, 0, 720, endsHome = true)
        val d1 = KindDay(day.plusDays(1), null, trail = false)
        val d2 = KindDay(day.plusDays(2), null, trail = false)
        val d3 = KindDay(day.plusDays(3), DayKind.HOME, 0, 700, 720, startsHome = true)
        val out = DayKindMath.carry(listOf(d0, d1, d2, d3))
        assertEquals(DayKind.HOME, out[1].kind)
        assertTrue(out[1].carried)
        assertEquals(DayKind.HOME, out[2].kind)
        // the day after does not begin at home: nothing carried
        assertNull(DayKindMath.carry(listOf(d0, d1, d3.copy(startsHome = false)))[1].kind)
        // more than 3 days to the next trail day: nothing carried
        val far = listOf(d0) + (1..4L).map { KindDay(day.plusDays(it), null, trail = false) } + KindDay(day.plusDays(5), DayKind.HOME, startsHome = true)
        assertNull(DayKindMath.carry(far)[1].kind)
    }

    private fun kindDays(kind: DayKind, n: Int, from: LocalDate, sit: Int = 4): List<KindDay> =
        (0 until n).map { KindDay(from.plusDays(it.toLong()), kind, if (kind == DayKind.OFFICE) 480 else 0, 600, 720, sitBlocks = sit + it % 2) }

    @Test fun officeAgainstHomeFromFiveDaysEach() {
        val office = kindDays(DayKind.OFFICE, 6, day)
        val homes = kindDays(DayKind.HOME, 5, day.plusDays(10), sit = 2)
        val recs = (office + homes).associate { d ->
            val o = d.kind == DayKind.OFFICE
            val i = d.date.dayOfMonth
            d.date to DayRec(d.date, steps = (if (o) 6_000 else 9_100) + i * 10, stress = (if (o) 60 else 38) + i % 3, hrAvg = if (o) 80 + i % 2 else 74 + i % 2)
        }
        val r = DayKindMath.compare(office + homes, recs, emptySet(), workKnown = true, homeKnown = true)
        assertEquals(6, r.office)
        assertEquals(5, r.home)
        val steps = r.rows.first { it.metric == KindMetric.STEPS }
        assertEquals(6, steps.office!!.n)
        assertNotNull(steps.diff)
        assertTrue(steps.diff!! < -3_000)
        assertTrue(steps.clear)
        assertEquals("Office days: 3,100 fewer steps, 22 more stressed minutes", r.lead)
        // the night after comes from the next day's line: none here
        assertNull(r.rows.first { it.metric == KindMetric.SLEEP }.office)
    }

    @Test fun fourHomeDaysAreTooFewAndTaggedDaysAreLeftOut() {
        val office = kindDays(DayKind.OFFICE, 5, day)
        val homes = kindDays(DayKind.HOME, 5, day.plusDays(10))
        val recs = (office + homes).associate { it.date to DayRec(it.date, steps = if (it.kind == DayKind.OFFICE) 5_000 else 8_000, stress = 30) }
        val tags = setOf(homes[0].date)
        val r = DayKindMath.compare(office + homes, recs, tags, true, true)
        assertEquals(4, r.home)
        assertEquals(1, r.tagged)
        assertNull(r.rows.first { it.metric == KindMetric.STEPS }.diff)
        assertNull(r.lead)
    }

    @Test fun theNightAfterIsTheNextDaysNight() {
        val d = KindDay(day, DayKind.HOME, 0, 600, 720)
        val night = Sleep(java.time.Instant.ofEpochMilli(t(day, 1380)), java.time.Instant.ofEpochMilli(t(day.plusDays(1), 420)), 455)
        assertEquals(455.0, DayKindMath.value(KindMetric.SLEEP, d, mapOf(day.plusDays(1) to DayRec(day.plusDays(1), night = night)))!!, 0.0)
    }

    @Test fun kindDayLinesRoundTrip() {
        val a = KindDay(day, DayKind.OFFICE, 500, 10, 700, startsHome = true, endsHome = true, sitBlocks = 3)
        assertEquals(a, KindDay.parse(a.line()))
        val b = KindDay(day, null, trail = false, sitBlocks = null)
        assertEquals(b, KindDay.parse(b.line()))
        val c = KindDay(day, null, 0, 0, 100)
        assertEquals(c, KindDay.parse(c.line()))
    }

    // ------------------------------------------------------------ T4

    private fun trip(d: LocalDate, leaveMin: Int, minutes: Int, toWork: Boolean, hr: Int?) = Commute(d, t(d, leaveMin), t(d, leaveMin + minutes), toWork, hr)

    @Test fun slotsAreQuarterHoursEachWay() {
        assertEquals(8 * 60 + 15, LeaveMath.slotOf(t(day, 8 * 60 + 29), z))
        assertEquals(8 * 60 + 30, LeaveMath.slotOf(t(day, 8 * 60 + 30), z))
        val cm = (0 until 4).map { trip(day.plusDays(it.toLong()), 8 * 60 + 20, 30, true, 100) } + (0 until 4).map { trip(day.plusDays(it.toLong()), 8 * 60 + 20, 35, false, null) }
        val p = LeaveMath.plan(cm, z)
        assertEquals(2, p.slots.size)
        assertEquals(listOf(true, false), p.slots.map { it.toWork })
        assertEquals(100.0, p.slots[0].hr!!, 0.0)
        assertNull(p.slots[1].hr)
    }

    @Test fun theQuickerSlotIsNamedFromFourTripsEach() {
        val usual = (0 until 6).map { trip(day.plusDays(it.toLong()), 8 * 60 + 47, 44, true, 106) }
        val early = (0 until 4).map { trip(day.plusDays(10L + it), 8 * 60 + 18, 30, true, 100) }
        val p = LeaveMath.plan(usual + early, z)
        assertEquals(1, p.tips.size)
        val tip = p.tips[0]
        assertEquals(8 * 60 + 45, tip.usual.slot)
        assertEquals(8 * 60 + 15, tip.best.slot)
        assertEquals(14, tip.savesMin)
        assertEquals(-6, tip.hrDiff)
        assertEquals("Leaving at 08:15 instead of 08:45 saves 14 minutes, and your heart on the way runs 6 bpm lower (to work, 4 and 6 trips).", LeaveMath.words(tip))
        // three trips are too few for a tip
        assertTrue(LeaveMath.plan(usual + early.take(3), z).tips.isEmpty())
        // two minutes quicker is not a tip
        val close = (0 until 4).map { trip(day.plusDays(10L + it), 8 * 60 + 18, 42, true, 100) }
        assertTrue(LeaveMath.plan(usual + close, z).tips.isEmpty())
    }

    // ------------------------------------------------------------ T5

    /** A walking trail from [startMin]: one fix every 5 s at [mps], with [pauseAt] seconds standing still from that second. */
    private fun walkPts(startMin: Int, secs: Int, mps: Double, pauseAt: Int? = null, pause: Int = 0, acc: Float = 5f): List<Pt> {
        val out = ArrayList<Pt>()
        var lat = 0.0
        var s = 0
        while (s <= secs + pause) {
            out += Pt(t(day, startMin) + s * 1000L, lat, -30.0, acc)
            val still = pauseAt != null && s >= pauseAt && s < pauseAt + pause
            if (!still) lat += mps * 5 / 111_195.0
            s += 5
        }
        return out
    }

    private fun trailOf(pts: List<Pt>, mode: Doing = Doing.WALK): DayTrail {
        val leg = Leg(0, pts.size - 1, mode, 0.0, (pts.last().t - pts.first().t) / 1000, pts.first().t, pts.last().t)
        return DayTrail(day, pts, listOf(leg), emptyList(), emptyMap(), 0, 0, 0, 0)
    }

    @Test fun aWalkingLegIsCutAtAPause() {
        val st = WalkMath.stretches(trailOf(walkPts(600, 600, 1.4, pauseAt = 300, pause = 60)))
        assertEquals(2, st.size)
        for (x in st) assertEquals(5.04, x.kmh, 0.15)
        assertTrue(st.all { it.secs >= WalkMath.MIN_SECS })
    }

    @Test fun shortSlowFastAndPoorStretchesAreLeftOut() {
        assertTrue(WalkMath.stretches(trailOf(walkPts(600, 100, 1.4))).isEmpty())
        assertTrue(WalkMath.stretches(trailOf(walkPts(600, 600, 2.5))).isEmpty())
        assertTrue(WalkMath.stretches(trailOf(walkPts(600, 600, 0.52))).isEmpty())
        assertTrue(WalkMath.stretches(trailOf(walkPts(600, 600, 1.4, acc = 30f))).isEmpty())
        assertTrue(WalkMath.stretches(trailOf(walkPts(600, 600, 1.4), Doing.BIKE)).isEmpty())
    }

    @Test fun theMonthsMiddleIsWeightedByMinutes() {
        assertEquals(5.0, WalkMath.weightedMedian(listOf(4.0 to 1.0, 5.0 to 10.0, 6.0 to 2.0))!!, 0.0)
        assertEquals(4.0, WalkMath.weightedMedian(listOf(4.0 to 10.0, 5.0 to 1.0, 6.0 to 2.0))!!, 0.0)
        assertNull(WalkMath.weightedMedian(emptyList()))
        val march = (1..10).map { WalkStretch(LocalDate.of(2026, 3, it), 300, 300 * 1.35) }
        val april = (1..9).map { WalkStretch(LocalDate.of(2026, 4, it), 300, 300 * 1.4) }
        val w = WalkMath.months(march + april)
        assertEquals(listOf(YearMonth.of(2026, 3), YearMonth.of(2026, 4)), w.months.map { it.month })
        assertEquals(4.86, w.months[0].kmh!!, 0.01)
        assertNull(w.months[1].kmh)
        assertEquals(9, w.months[1].n)
        assertEquals(19, w.stretches)
    }

    @Test fun walkStretchLinesRoundTrip() {
        val a = WalkStretch(day, 240, 330.0)
        assertEquals(a, WalkStretch.parse(a.line()))
    }

    // ------------------------------------------------------------ S5

    private fun steadyPts(start: Long, minutes: Int, mps: Double): List<Pt> {
        val out = ArrayList<Pt>()
        var lat = 0.0
        var s = 0
        while (s <= minutes * 60) {
            out += Pt(start + s * 1000L, lat, -30.0)
            lat += mps * 5 / 111_195.0
            s += 5
        }
        return out
    }

    @Test fun minuteSpeedsAndTheSteadyPart() {
        val s0 = t(day, 600)
        val sp = HeatMath.minuteSpeeds(steadyPts(s0, 30, 1.4), s0, s0 + 30 * min)
        assertEquals(30, sp.size)
        assertEquals(1.4, sp[10], 0.02)
        val st = HeatMath.steady(sp)
        assertFalse(st[4])
        assertTrue(st[5])
        assertEquals(25, st.count { it })
        // a run of 9 steady minutes is too short
        val short = DoubleArray(20) { if (it in 5 until 14) 1.4 else 3.0 }
        assertEquals(0, HeatMath.steady(short).count { it })
    }

    @Test fun aSteadyWalkIsOneSession() {
        val s0 = t(day, 600)
        val end = s0 + 40 * min
        val hs = HeatMath.session(s0, end, steadyPts(s0, 40, 1.4), { 110 }, { 110 }, null)!!
        assertEquals(GaitKind.WALK, hs.kind)
        assertEquals(35, hs.steadyMin)
        assertEquals(5.04, hs.kmh, 0.1)
        assertEquals(110.0, hs.bpm, 0.0)
        assertEquals(0.0, hs.lat, 0.0)
        assertEquals(-30.0, hs.lon, 0.0)
        // a run by its speed, a ride by the trail's word, no steps, no heart rate
        assertEquals(GaitKind.RUN, HeatMath.session(s0, end, steadyPts(s0, 40, 2.8), { 150 }, { 165 }, null)!!.kind)
        assertNull(HeatMath.session(s0, end, steadyPts(s0, 40, 2.8), { 150 }, { 165 }, Doing.BIKE))
        assertNull(HeatMath.session(s0, end, steadyPts(s0, 40, 1.4), { 110 }, { 10 }, null))
        assertNull(HeatMath.session(s0, end, steadyPts(s0, 40, 1.4), { null }, { 110 }, null))
        assertNull(HeatMath.session(s0, end, steadyPts(s0, 40, 6.0), { 150 }, { 90 }, null))
        // no step data: kept only when the trail named it a walk or run
        assertNull(HeatMath.session(s0, end, steadyPts(s0, 40, 1.4), { 110 }, { null }, null))
        assertNotNull(HeatMath.session(s0, end, steadyPts(s0, 40, 1.4), { 110 }, { null }, Doing.WALK))
    }

    @Test fun theHoursTemperatureIsTheNearestWithinAnHour() {
        val h = t(day, 600)
        val r = listOf(h to 20.0, h + 180 * min to 26.0)
        assertEquals(20.0, HeatMath.tempAt(h + 50 * min, r)!!, 0.0)
        assertEquals(26.0, HeatMath.tempAt(h + 150 * min, r)!!, 0.0)
        assertNull(HeatMath.tempAt(h + 90 * min, r))
    }

    private fun hs(i: Int, temp: Double, bpm: Double, kmh: Double = 5.2) =
        HeatSession(t(day, 0) + i * 86_400_000L, GaitKind.WALK, 30, kmh, bpm, t(day, 600) + i * 86_400_000L, 0.0, -30.0, temp)

    @Test fun eachFiveDegreesCostsTheSlopeTimesFive() {
        val ss = (0..10).map { hs(it, 10.0 + it * 2, 100 + 1.2 * (10.0 + it * 2)) }
        val c = HeatMath.cost(ss)
        assertEquals(1, c.bands.size)
        val b = c.main!!
        assertEquals(10, b.band)
        assertEquals(1.2, b.slope!!, 1e-9)
        assertEquals(6, b.cost5)
        assertEquals(2, b.hot)
        assertEquals("Each 5 °C warmer costs you 6 beats a minute", HeatMath.costWords(b.cost5!!))
        assertEquals("walking at 5.0–5.5 km/h", HeatMath.bandWords(b))
        // too few sessions, too little spread, another pace apart
        assertNull(HeatMath.cost(ss.take(5)).main)
        assertNull(HeatMath.cost((0..6).map { hs(it, 20.0 + it, 120.0 + it) }).main)
        assertEquals(2, HeatMath.cost(ss + hs(20, 25.0, 130.0, kmh = 6.1)).bands.size)
        // a session without a temperature is counted apart
        assertEquals(1, HeatMath.cost(ss + hs(30, 25.0, 130.0).copy(tempC = null)).noTemp)
    }

    @Test fun afterTenHotSessionsTheHalvesAreCompared() {
        val temps = listOf(18.0, 22.0, 26.0, 28.0, 30.0, 32.0, 34.0, 36.0, 20.0, 30.0)
        val first = temps.mapIndexed { i, tc -> hs(i, tc, 100 + 1.6 * tc) }
        val second = temps.mapIndexed { i, tc -> hs(20 + i, tc, 100 + 0.8 * tc) }
        val b = HeatMath.cost(first + second).main!!
        assertEquals(12, b.hot)
        val tr = b.trend!!
        assertEquals(8, tr.first)
        assertEquals(4, tr.second)
        assertTrue(tr.falling)
        // the same cost in both halves is not falling
        val flat = HeatMath.cost(first + temps.mapIndexed { i, tc -> hs(20 + i, tc, 100 + 1.6 * tc) }).main!!.trend!!
        assertFalse(flat.falling)
        // nine hot sessions: no comparison yet
        assertNull(HeatMath.cost(first + temps.take(6).mapIndexed { i, tc -> hs(20 + i, tc, 100 + 0.8 * tc) }).main!!.trend)
    }

    @Test fun hourlyRepliesAreReadWithoutAJsonLibrary() {
        val json = "{\"latitude\":0.0,\"hourly_units\":{\"time\":\"unixtime\",\"temperature_2m\":\"°C\"}," +
            "\"hourly\":{\"time\":[1700000000,1700003600,1700007200],\"temperature_2m\":[21.5,null,-1.0]}}"
        assertEquals(listOf(1_700_000_000_000L to 21.5, 1_700_007_200_000L to -1.0), HeatMath.parseHourly(json))
        assertTrue(HeatMath.parseHourly("{}").isEmpty())
        assertTrue(HeatMath.url(0.004, -30.006).contains("latitude=0.00&longitude=-30.01"))
        assertTrue(HeatMath.url(0.0, -30.0).contains("past_days=92"))
    }

    @Test fun heatSessionLinesRoundTrip() {
        val a = hs(1, 24.5, 121.3)
        assertEquals(a, HeatSession.parse(a.line()))
        val b = a.copy(tempC = null)
        assertEquals(b, HeatSession.parse(b.line()))
        assertTrue(abs(a.kmh - 5.2) < 1e-9)
    }
}

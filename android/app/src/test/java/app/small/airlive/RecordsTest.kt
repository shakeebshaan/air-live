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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 4.11 fork R: O11 blood pressure (usual range, the routine's slots and day-1 rule), O16 blood tests (the report's own range), O12 the sheet's rows. Made-up values only. */
class RecordsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneOffset.UTC
    private val start: LocalDate = LocalDate.of(2026, 3, 2)
    private fun at(d: LocalDate, h: Int, m: Int = 0): Long = d.atStartOfDay(zone).plusMinutes(h * 60L + m).toInstant().toEpochMilli()
    private fun bp(t: Long, sys: Int, dia: Int, src: String? = null) = BpReading(t, sys, dia, src = src)

    // ---------------------------------------------------------------- O11

    @Test fun bpLineRoundTripAndJunk() {
        val r = BpReading(1_700_000_000_000L, 124, 79, 66, "left")
        assertEquals(r, BpReading.parse(r.line()))
        val noPulse = BpReading(5L, 120, 80)
        assertEquals(noPulse, BpReading.parse(noPulse.line()))
        assertNull(BpReading.parse("x,1,2"))
        assertNull(BpReading.parse("5,120"))
        assertNull(BpReading.parse("5,120,80,,middle")?.arm)
    }

    @Test fun bpProblems() {
        assertNull(Recs.bpProblem(124, 79, null))
        assertNull(Recs.bpProblem(124, 79, 66))
        assertNotNull(Recs.bpProblem(null, 79, null))
        assertNotNull(Recs.bpProblem(300, 79, null))
        assertNotNull(Recs.bpProblem(124, 20, null))
        assertNotNull(Recs.bpProblem(80, 80, null))
        assertNotNull(Recs.bpProblem(124, 79, 10))
    }

    @Test fun typedDuplicateOfAnAppReadingCountsOnce() {
        val t = at(start, 7)
        val typed = listOf(bp(t + 60_000, 124, 79), bp(t + 3_600_000, 130, 85), bp(t + 10 * 60_000, 122, 78))
        val app = listOf(bp(t, 124, 79, "Cuff app"), bp(t + 10 * 60_000, 121, 78, "Cuff app"))
        val m = Recs.merge(typed, app)
        assertEquals(4, m.size)
        assertEquals(1, m.count { it.sys == 124 })
        assertEquals("Cuff app", m.first { it.sys == 124 }.src)
        // same time, different numbers: both stay
        assertTrue(m.any { it.sys == 122 && it.typed } && m.any { it.sys == 121 })
        assertEquals(m.sortedBy { it.t }, m)
    }

    @Test fun usualIsTheMiddleHalfOf30DaysFrom5Readings() {
        val now = at(start.plusDays(40), 12)
        val day = Recs.DAY
        val rs = listOf(110, 120, 130, 140, 150).mapIndexed { i, s -> bp(now - (i + 1) * day, s, s - 40) } + bp(now - 31 * day, 200, 120)
        val u = Recs.usual(rs, now)!!
        assertEquals(5, u.n)
        assertEquals(120, u.sysLo)
        assertEquals(140, u.sysHi)
        assertEquals(80, u.diaLo)
        assertEquals(100, u.diaHi)
        assertNull(Recs.usual(rs.take(4), now))
        // a reading after "now" (a past day shown) is not counted
        assertEquals(5, Recs.usual(rs + bp(now + day, 180, 110), now)!!.n)
    }

    @Test fun latestUpToAPastDay() {
        val rs = listOf(bp(10, 120, 80), bp(20, 125, 82), bp(30, 130, 85))
        assertEquals(125, Recs.latest(rs, 25)!!.sys)
        assertNull(Recs.latest(rs, 5))
    }

    @Test fun routineRunsSevenDays() {
        assertEquals(start, Recs.running(listOf(start), start))
        assertEquals(start, Recs.running(listOf(start), start.plusDays(6)))
        assertNull(Recs.running(listOf(start), start.plusDays(7)))
        assertNull(Recs.running(listOf(start), start.minusDays(1)))
        assertNull(Recs.running(emptyList(), start))
        assertEquals(start.plusDays(3), Recs.running(listOf(start, start.plusDays(3)), start.plusDays(4)))
    }

    @Test fun routineSlotsWindowsAndDayOneLeftOut() {
        val rs = ArrayList<BpReading>()
        // day 1 (index 0): two morning readings that are high; never in the averages
        rs += bp(at(start, 7), 160, 100); rs += bp(at(start, 7, 1), 158, 99)
        // window edges on day 2: 03:59 out, 04:00 morning, 12:00 out, 16:00 evening, 23:59 evening
        val d2 = start.plusDays(1)
        rs += bp(at(d2, 3, 59), 200, 120)
        rs += bp(at(d2, 4), 120, 80)
        rs += bp(at(d2, 12), 200, 120)
        rs += bp(at(d2, 16), 122, 82)
        rs += bp(at(d2, 23, 59), 124, 78)
        val r1 = Recs.routine(start, rs, start.plusDays(1), zone, emptyMap())
        assertEquals(1, r1.today)
        assertFalse(r1.finished)
        assertEquals(2, r1.fills.first { it.day == 0 && it.slot == BpSlot.MORNING }.n)
        assertEquals(1, r1.fills.first { it.day == 1 && it.slot == BpSlot.MORNING }.n)
        assertEquals(2, r1.fills.first { it.day == 1 && it.slot == BpSlot.EVENING }.n)
        assertEquals(3, r1.counted)
        assertNull(r1.result)
        assertEquals(14, r1.fills.size)
        // fill days 2-7 with two readings morning and evening: 24 more, an extra third in one slot counts in the averages but not twice in the grid
        val more = ArrayList(rs)
        for (d in 1..6) for (h in listOf(7, 21)) for (k in 0..1) more += bp(at(start.plusDays(d.toLong()), h, k), 120 + d, 80)
        val days = (1..6).associate { d -> start.plusDays(d.toLong()).let { it to DayRec(it, rest = 60.0 + d, night = Sleep(Instant.EPOCH, Instant.EPOCH.plusSeconds(3600), 400 + d * 10)) } }
        val r2 = Recs.routine(start, more, start.plusDays(9), zone, days)
        assertTrue(r2.finished)
        assertEquals(7, r2.today)
        val res = r2.result!!
        assertEquals(3 + 24, res.n)
        // the day-1 160/100 pair is out: every counted upper number is 120..126
        assertTrue(res.sys in 120.0..127.0)
        assertEquals(63.5, res.rest!!, 1e-9)
        assertEquals(6, res.restN)
        assertEquals(435.0, res.asleep!!, 1e-9)
        // day 1 evening was never filled: 13 full slots of 2
        assertEquals(26, r2.done)
    }

    @Test fun routineAveragesNeed12Readings() {
        val rs = (1..5).flatMap { d -> listOf(7, 21).map { h -> bp(at(start.plusDays(d.toLong()), h), 120, 80) } } // 10 readings
        assertNull(Recs.routine(start, rs, start.plusDays(6), zone, emptyMap()).result)
        val r = Recs.routine(start, rs + bp(at(start.plusDays(6), 7), 130, 90) + bp(at(start.plusDays(6), 7, 1), 130, 90), start.plusDays(6), zone, emptyMap())
        assertEquals(12, r.result!!.n)
        assertEquals((10 * 120 + 2 * 130) / 12.0, r.result!!.sys, 1e-9)
        assertNull(r.result!!.rest)
        assertNull(r.result!!.pulse)
    }

    @Test fun remindersAt7And21WhileTheRoutineRuns() {
        val t0 = at(start, 6)
        assertEquals(at(start, 7), Recs.nextRemind(start, t0, zone))
        assertEquals(at(start, 21), Recs.nextRemind(start, at(start, 7), zone))
        assertEquals(at(start.plusDays(1), 7), Recs.nextRemind(start, at(start, 22), zone))
        assertNull(Recs.nextRemind(start, at(start.plusDays(6), 21), zone))
        assertNull(Recs.nextRemind(null, t0, zone))
    }

    // ---------------------------------------------------------------- O16

    @Test fun labLineRoundTripCleansCommas() {
        val e = LabEntry(42L, start, Recs.OTHER, "Marker, made up", 5.25, "mg/dL", 1.5, null)
        val p = LabEntry.parse(e.line())!!
        assertEquals("Marker  made up", p.name)
        assertEquals(5.25, p.value, 1e-12)
        assertEquals(1.5, p.low!!, 1e-12)
        assertNull(p.high)
        assertEquals(start, p.date)
        assertNull(LabEntry.parse("1,not-a-date,hb,Hb,1,g,,"))
        assertNull(LabEntry.parse("1,2026-03-02,hb,Hb,NaN,g,,"))
    }

    @Test fun onlyTheReportsOwnRangeIsMarked() {
        assertEquals(LabMark.ABOVE, Recs.mark(5.0, 1.0, 4.0))
        assertEquals(LabMark.BELOW, Recs.mark(0.5, 1.0, 4.0))
        assertEquals(LabMark.INSIDE, Recs.mark(4.0, 1.0, 4.0))
        assertEquals(LabMark.INSIDE, Recs.mark(1.0, 1.0, 4.0))
        assertEquals(LabMark.ABOVE, Recs.mark(5.0, null, 4.0))
        assertEquals(LabMark.INSIDE, Recs.mark(0.1, null, 4.0))
        assertEquals(LabMark.BELOW, Recs.mark(0.1, 1.0, null))
        assertEquals(LabMark.NO_RANGE, Recs.mark(9.0, null, null))
        assertNull(LabMark.INSIDE.words)
        assertNull(LabMark.NO_RANGE.words)
    }

    @Test fun labProblemsAndDecimals() {
        assertNull(Recs.labProblem("Ferritin", 40.0, 20.0, 250.0))
        assertNotNull(Recs.labProblem(" ", 40.0, null, null))
        assertNotNull(Recs.labProblem("Ferritin", null, null, null))
        assertNotNull(Recs.labProblem("Ferritin", -1.0, null, null))
        assertNotNull(Recs.labProblem("Ferritin", 40.0, 250.0, 20.0))
        assertEquals(5.6, Recs.dec("5,6")!!, 1e-12)
        assertNull(Recs.dec(" "))
        assertNull(Recs.dec("x"))
        assertEquals("5.6", Recs.num(5.6))
        assertEquals("120", Recs.num(120.0))
    }

    @Test fun markersInListOrderAndTheNewestCounted() {
        assertTrue(Recs.MARKERS.size in 18..24)
        assertEquals(Recs.MARKERS.size, Recs.MARKERS.map { it.id }.toSet().size)
        val es = listOf(
            LabEntry(1, start, "tsh", "TSH", 5.0, "mIU/L", 0.4, 4.0),                 // outside, but not the newest
            LabEntry(2, start.plusDays(90), "tsh", "TSH", 3.1, "mIU/L", 0.4, 4.0),    // newest: inside
            LabEntry(3, start.plusDays(90), "hb", "Haemoglobin", 11.0, "g/dL", 12.0, 16.0), // newest: below
            LabEntry(4, start.plusDays(10), Recs.OTHER, "Made-up marker", 2.0, "u", null, null),
        )
        val g = Recs.byMarker(es)
        assertEquals(listOf("hb", "tsh", "other:made-up marker"), g.map { it.first })
        assertEquals(listOf(1L, 2L), g[1].second.map { it.added })
        val sum = Recs.labSum(es)!!
        assertEquals(start.plusDays(90), sum.newest)
        assertEquals(3, sum.markers)
        assertEquals(1, sum.outside)
        assertEquals(4, sum.entries)
        assertNull(Recs.labSum(emptyList()))
    }

    // ---------------------------------------------------------------- O12

    @Test fun directionIsTheSecondHalfAgainstTheFirst() {
        val from = start
        val to = start.plusDays(9) // middle day = from + 5
        fun v(vararg x: Pair<Int, Double>) = x.map { from.plusDays(it.first.toLong()) to it.second }
        assertEquals(Trend.STEADY, Recs.trend(SheetKind.REST, v(0 to 60.0, 1 to 61.0, 5 to 62.0, 6 to 62.0), from, to))
        assertEquals(Trend.RISING, Recs.trend(SheetKind.REST, v(0 to 60.0, 1 to 60.0, 5 to 63.0, 6 to 63.0), from, to))
        assertEquals(Trend.FALLING, Recs.trend(SheetKind.WEIGHT, v(0 to 80.0, 4 to 80.0, 5 to 79.0, 9 to 79.2), from, to))
        assertNull(Recs.trend(SheetKind.REST, v(0 to 60.0, 5 to 63.0, 6 to 63.0), from, to))
    }

    @Test fun rowAveragesLowsHighsInTheRangeOnly() {
        val vals = listOf(start.minusDays(1) to 99.0, start to 60.0, start.plusDays(1) to 64.0, start.plusDays(2) to 62.0)
        val r = Recs.row(SheetKind.REST, vals, start, start.plusDays(2))
        assertEquals(62.0, r.avg!!, 1e-9)
        assertEquals(60.0, r.low!!, 1e-9)
        assertEquals(64.0, r.high!!, 1e-9)
        assertEquals(3, r.n)
        assertNull(r.dir)
        val none = Recs.row(SheetKind.HRV, emptyList(), start, start, "why")
        assertEquals(0, none.n)
        assertEquals("why", none.why)
        assertEquals("7 h 5 m".replace(" ", " "), SheetKind.SLEEP.fmt(425.0))
        assertEquals("62 bpm", SheetKind.REST.fmt(62.2))
    }

    @Test fun bedTimeSpreadWrapsMidnight() {
        fun night(d: Int, h: Int, m: Int) = Sleep(start.plusDays(d.toLong()).atStartOfDay(zone).plusMinutes(h * 60L + m).toInstant(), Instant.EPOCH, 420)
        assertEquals(690, Recs.bedMin(night(0, 23, 30).start, zone))
        assertEquals(750, Recs.bedMin(night(0, 0, 30).start, zone))
        val ns = listOf(night(0, 23, 30), night(1, 0, 30), night(2, 23, 30), night(3, 0, 30), night(4, 23, 30), night(5, 0, 30))
        assertEquals(30, Recs.regular(ns, zone)!!.bedSd)
        assertEquals(6, Recs.regular(ns, zone)!!.nights)
        assertNull(Recs.regular(ns.take(4), zone))
    }

    @Test fun sheetUsesWeighInsActiveMinutesNotesAndTheRange() {
        val from = start
        val to = start.plusDays(13)
        val days = (0..20).map { k ->
            val d = start.minusDays(3).plusDays(k.toLong())
            DayRec(d, rest = 58.0 + k % 3, hrv = 40.0 + k % 5, breath = 14.2, spo2 = 96.5, weight = 81.0,
                night = Sleep(d.atStartOfDay(zone).minusMinutes(60).toInstant(), d.atStartOfDay(zone).plusHours(6).toInstant(), 400 + k))
        }
        val weighs = listOf(at(start.plusDays(2), 7) to 80.4, at(start.plusDays(2), 20) to 80.9, at(start.plusDays(9), 7) to 80.0)
        val notes = (0 until 12).map { SheetNote(at(start.plusDays(it.toLong()), 9), "note $it") } + SheetNote(at(start.minusDays(5), 9), "outside")
        val labs = listOf(LabEntry(1, start.plusDays(3), "hb", "Haemoglobin", 13.1, "g/dL", 12.0, 16.0), LabEntry(2, start.minusDays(40), "hb", "Haemoglobin", 12.5, "g/dL", 12.0, 16.0))
        val bps = listOf(bp(at(start.plusDays(1), 7), 120, 80), bp(at(start.plusDays(4), 7), 130, 84), bp(at(start.minusDays(2), 7), 190, 110))
        val sh = Recs.sheet(from, to, days, weighs, null, bps, labs, notes, zone)
        val rows = sh.rows.associateBy { it.kind }
        assertEquals(SheetKind.entries.toList(), sh.rows.map { it.kind })
        assertEquals(14, rows.getValue(SheetKind.REST).n)
        // weight: the day's last weigh-in, two days, not the day lines' 81 kg
        assertEquals(2, rows.getValue(SheetKind.WEIGHT).n)
        assertEquals(80.45, rows.getValue(SheetKind.WEIGHT).avg!!, 1e-9)
        assertEquals("needs your age for your heart zones", rows.getValue(SheetKind.ACTIVE).why)
        assertEquals(0, rows.getValue(SheetKind.ACTIVE).n)
        assertEquals(2, sh.bp!!.n)
        assertEquals(125.0, sh.bp!!.sys, 1e-9)
        assertEquals(listOf(1L), sh.labs.map { it.added })
        assertEquals(10, sh.notes.size)
        assertEquals("note 11", sh.notes.first().words)
        assertEquals(2, sh.notesMore)
        assertNotNull(sh.regular)
        // with zones: active minutes count
        val withActive = Recs.sheet(from, to, days, emptyList(), mapOf(start to 30, start.plusDays(1) to 50), emptyList(), emptyList(), emptyList(), zone)
        val act = withActive.rows.first { it.kind == SheetKind.ACTIVE }
        assertEquals(40.0, act.avg!!, 1e-9)
        assertEquals(81.0, withActive.rows.first { it.kind == SheetKind.WEIGHT }.avg!!, 1e-9)
        assertNull(withActive.bp)
    }

    @Test fun activeMinutesAre40PercentOfTheReserveOrMore() {
        // critic C-31 (round 2): the Activity tab's rule (Views.activeMinutes): 40-59 % of the reserve once, 60 % or more
        // twice, on whole days worn 8 hours or more; today is left out until it is over
        val z = Zones(40, 60) // max 180, reserve 120: 40 % = 108 bpm, 60 % = 132 bpm
        val hr = IntArray(1440).also { for (i in 0 until 600) it[i] = 70; it[0] = 107; it[1] = 108; it[2] = 150; it[3] = 0 }
        val m = mapOf(start to Minutes(start, hr, IntArray(1440)), start.plusDays(1) to Minutes(start.plusDays(1), IntArray(1440), IntArray(1440)))
        assertEquals(mapOf(start to 3), Recs.activeMinutes(m, z, start.plusDays(2)))
        // today, however much is worn, waits
        assertEquals(emptyMap<LocalDate, Int>(), Recs.activeMinutes(m, z, start))
    }

    @Test fun sheetNamesRoundTrip() {
        val n = Recs.sheetName(start, start.plusDays(29), 1234L)
        val f = Recs.parseSheetName(n)!!
        assertEquals(start, f.from)
        assertEquals(start.plusDays(29), f.to)
        assertEquals(1234L, f.at)
        assertNull(Recs.parseSheetName("other.pdf"))
    }

    // ---------------------------------------------------------------- files

    @Test fun filesRoundTrip() {
        val d = tmp.newFolder("records")
        val rs = listOf(BpReading(20, 130, 85), BpReading(10, 120, 80, 70, "right"))
        Recs.writeBp(d, rs)
        assertEquals(rs.sortedBy { it.t }, Recs.readBp(d))
        val labs = listOf(LabEntry(7, start, "ldl", "LDL cholesterol", 101.0, "mg/dL", null, 130.0))
        Recs.writeLabs(d, labs)
        assertEquals(labs, Recs.readLabs(d))
        Recs.writeRoutines(d, listOf(start.plusDays(10), start, start))
        assertEquals(listOf(start, start.plusDays(10)), Recs.readRoutines(d))
        assertEquals(emptyList<BpReading>(), Recs.readBp(tmp.newFolder("empty")))
    }
}

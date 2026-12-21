package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset

/** 4.14 fork D, W3 the best time to charge the band (made-up readings and days only). */
class ChargeTest {
    private val zone = ZoneOffset.UTC
    private val h = 3_600_000L
    private val t0 = LocalDate.of(2026, 11, 2).atStartOfDay(zone).toInstant().toEpochMilli()

    // ---------------------------------------------------------------- the battery log

    @Test fun aReadingIsKeptWhenItChangesAndEvery30Minutes() {
        assertTrue(ChargeLog.keep(null, 80, t0))
        val last = BattRead(t0, 80)
        assertFalse(ChargeLog.keep(last, 80, t0 + 29 * 60_000))
        assertTrue(ChargeLog.keep(last, 80, t0 + 30 * 60_000))
        assertTrue(ChargeLog.keep(last, 79, t0 + 60_000))
        assertFalse(ChargeLog.keep(last, 101, t0 + h))
        val rs = listOf(BattRead(t0 + h, 79), BattRead(t0, 80))
        assertEquals(rs.sortedBy { it.t }, ChargeLog.parse(rs.joinToString("") { ChargeLog.line(it) } + "bad line\n12,300\n"))
    }

    @Test fun aRecordingsBatteryColumnIsRead() {
        val head = "time_utc,bpm,beat_gaps_ms,on_skin,energy_kj,band_battery_pct,band_cadence_spm,band_speed_kmh,lat,lon,accuracy_m,speed_kmh,location_source"
        val rows = (0 until 7200).map { s ->
            val t = java.time.Instant.ofEpochMilli(t0 + s * 1_000L)
            val pct = if (s < 3600) 64 else 63
            "$t,120,,true,,$pct,,,,,,,"
        }
        val rs = ChargeLog.fromCsv((listOf(head) + rows).asSequence())
        // the first reading, the hold every 30 minutes, the change at the hour
        assertEquals(listOf(64, 64, 63, 63), rs.map { it.pct })
        assertEquals(listOf(t0, t0 + 30 * 60_000, t0 + h, t0 + h + 30 * 60_000), rs.map { it.t })
        // a file whose header has no battery column gives nothing; an empty cell is skipped
        assertTrue(ChargeLog.fromCsv(sequenceOf("time_utc,bpm", "2026-11-02T00:00:00Z,60")).isEmpty())
        assertTrue(ChargeLog.fromCsv(sequenceOf(head, "2026-11-02T00:00:00Z,60,,,,,,,,,,,")).isEmpty())
    }

    // ---------------------------------------------------------------- drain and charge rate

    /** A day: falls 1 % an hour for [fallH] hours from [from], then (with [charge]) rises 5 % every 5 minutes (60 % an hour) 4 times. */
    private fun day(start: Long, from: Int, fallH: Int, charge: Boolean = false): List<BattRead> {
        val out = ArrayList<BattRead>()
        for (k in 0..fallH) out += BattRead(start + k * h, from - k)
        if (charge) for (m in 1..4) out += BattRead(start + fallH * h + m * 5 * 60_000L, from - fallH + m * 5)
        return out
    }

    @Test fun stretchesSplitAtEachTurnAndEachGap() {
        val r = day(t0, 90, 10, charge = true) + day(t0 + 20 * h, 80, 5)
        val st = ChargeMath.stretches(r)
        assertEquals(3, st.size)
        assertEquals(-10, st[0].change)
        assertEquals(-1.0, st[0].perHour, 1e-9)
        assertEquals(20, st[1].change)
        assertEquals(60.0, st[1].perHour, 1e-9)
        // the 9 h with no reading between the two days ends a stretch: the second day's fall stands alone
        assertEquals(-5, st[2].change)
        assertTrue(ChargeMath.stretches(listOf(BattRead(t0, 50))).isEmpty())
    }

    @Test fun drainNeedsSixHoursAndChargeNeedsARise() {
        assertNull(ChargeMath.drain(ChargeMath.stretches(day(t0, 90, 5))))
        assertEquals(5.0, ChargeMath.drainHours(ChargeMath.stretches(day(t0, 90, 5))), 1e-9)
        val st = ChargeMath.stretches(day(t0, 90, 10, charge = true) + day(t0 + 30 * h, 85, 8))
        val dr = ChargeMath.drain(st)!!
        assertEquals(1.0, dr.perHour, 1e-9)
        assertEquals(2, dr.stretches)
        assertEquals(18.0, dr.hours, 1e-9)
        val ch = ChargeMath.charge(st)!!
        assertEquals(60.0, ch.perHour, 1e-9)
        // never seen charging: no rate, and none assumed
        assertNull(ChargeMath.charge(ChargeMath.stretches(day(t0, 90, 10))))
        // a day's drain is 24 %: 24 minutes at 60 % an hour, rounded up to 30
        assertEquals(30, ChargeMath.need(dr, ch))
        assertEquals(10, ChargeMath.need(BattRate(0.1, 1, 10.0), BattRate(80.0, 1, 1.0)))
    }

    @Test fun theDrainIsTheHoursWeightedSlope() {
        // 2 % an hour for 4 h and 1 % an hour for 12 h: (2 * 4 + 1 * 12) / 16 = 1.25
        val a = (0..4).map { BattRead(t0 + it * h, 90 - 2 * it) }
        val b = (0..12).map { BattRead(t0 + 10 * h + it * h, 70 - it) }
        assertEquals(1.25, ChargeMath.drain(ChargeMath.stretches(a + b))!!.perHour, 1e-9)
    }

    // ---------------------------------------------------------------- hours and the window

    private fun span(d: LocalDate, fromH: Int, fromM: Int, toH: Int, toM: Int, nextDay: Boolean = false): Pair<Long, Long> =
        d.atTime(fromH, fromM).toInstant(zone).toEpochMilli() to (if (nextDay) d.plusDays(1) else d).atTime(toH, toM).toInstant(zone).toEpochMilli()

    @Test fun aDayIsCountedByTheHour() {
        val d = LocalDate.of(2026, 11, 4)
        val steps = IntArray(1440).also { it[10 * 60 + 5] = 40; it[10 * 60 + 50] = 60; it[23 * 60 + 59] = 7 }
        val sleeps = listOf(span(d.minusDays(1), 23, 0, 7, 0, nextDay = true), span(d, 22, 30, 6, 30, nextDay = true))
        val works = listOf(span(d, 18, 15, 18, 45))
        val x = ChargeMath.hoursOf(d, zone, steps, sleeps, works)
        assertEquals(100, x.steps[10])
        assertEquals(7, x.steps[23])
        assertEquals(listOf(60, 60, 60, 60, 60, 60, 60, 0), x.sleep.take(8))
        assertEquals(30, x.sleep[22])
        assertEquals(60, x.sleep[23])
        assertEquals(30, x.work[18])
        assertEquals(30, x.work.sum())
    }

    /** Made-up days: asleep 23:00 to 07:00, steps every waking hour, few at [quiet]; a workout at 18:00 on every 3rd day. */
    private fun days(n: Int, quietWeekday: Int = 10, quietWeekend: Int = 14): List<DayHours> {
        val first = LocalDate.of(2026, 11, 2)
        return (0 until n).map { k ->
            val d = first.plusDays(k.toLong())
            val weekend = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
            val quiet = if (weekend) quietWeekend else quietWeekday
            val steps = IntArray(24) { hr -> if (hr < 7 || hr >= 23) 0 else if (hr == quiet) 40 + k % 3 else 600 + 10 * hr }
            val sleep = IntArray(24) { hr -> if (hr < 7 || hr >= 23) 60 else 0 }
            val work = IntArray(24) { hr -> if (hr == 18 && k % 3 == 0) 45 else 0 }
            DayHours(d, steps, sleep, work)
        }
    }

    @Test fun theWindowIsTheQuietestWakingHourWeekdaysAndWeekendsApart() {
        val ds = days(28)
        val wd = ChargeMath.window(ds, false, 40)!!
        assertEquals(10 * 60, wd.fromMin)
        assertEquals(10 * 60 + 40, wd.toMin)
        assertEquals(20, wd.days)
        assertEquals(0, wd.sleepDays)
        assertEquals(0, wd.workDays)
        val we = ChargeMath.window(ds, true, null)!!
        assertEquals(14 * 60, we.fromMin)
        assertEquals(15 * 60, we.toMin)
        assertEquals(8, we.days)
        assertEquals("Charge 10:00 to 10:40 on weekdays: no sleep and no workout is lost.", ChargeMath.sentence(wd))
        assertEquals("10:00–10:40", ChargeMath.span(wd))
        // 70 minutes on the charger take two whole hours: the pair with the fewest steps holds the quiet hour (09:00 and 10:00)
        val two = ChargeMath.window(ds, false, 70)!!
        assertEquals(9 * 60, two.fromMin)
        assertEquals(9 * 60 + 70, two.toMin)
        // the night never wins, however still it is
        assertTrue(ChargeMath.window(ds, false, null)!!.fromMin >= 7 * 60)
    }

    @Test fun whatAWindowCostsIsSaid() {
        // every waking hour holds a workout on some day: the window says which
        val ds = days(28).map { d -> DayHours(d.date, d.steps, d.sleep, IntArray(24) { hr -> if (hr in 7..22 && (hr + d.date.dayOfMonth) % 5 == 0) 30 else 0 }) }
        val w = ChargeMath.window(ds, false, null)!!
        assertTrue(w.workDays > 0)
        assertTrue(ChargeMath.sentence(w), ChargeMath.sentence(w).contains("a workout on ${w.workDays} of 20 weekdays fell in it."))
    }

    @Test fun fewerThan14DaysGiveNoSuggestion() {
        val reads = day(t0, 90, 10)
        val p = ChargeMath.plan(reads, days(9))
        assertFalse(p.enough)
        assertEquals(9, p.days)
        assertNull(p.weekday)
        assertNull(p.weekend)
        assertEquals("Needs 14 days of steps and sleep: has 9", chargeRowWords(ChargeUi(ready = true, plan = p)))
        assertEquals("Not worked out yet", chargeRowWords(ChargeUi(ready = true)))
        // 14 weekdays but too few weekend days: the weekday window only
        val ds = days(28).filter { !it.weekend } .take(14) + days(28).filter { it.weekend }.take(3)
        val q = ChargeMath.plan(reads, ds)
        assertTrue(q.enough)
        assertNotNull(q.weekday)
        assertNull(q.weekend)
        assertTrue(chargeWhy(ChargeUi(plan = q), true).contains("has 3"))
    }

    @Test fun thePlanUsesBothRatesForTheLength() {
        val reads = day(t0, 90, 10, charge = true) + day(t0 + 30 * h, 85, 8)
        val p = ChargeMath.plan(reads, days(28))
        assertEquals(30, p.minutes)
        assertEquals(10 * 60 + 30, p.weekday!!.toMin)
        assertEquals("Weekdays 10:00–10:30 · weekends 14:00–14:30", chargeRowWords(ChargeUi(ready = true, plan = p)))
        // no charge rate: the whole hour
        val q = ChargeMath.plan(day(t0, 90, 10), days(28))
        assertNull(q.minutes)
        assertEquals(11 * 60, q.weekday!!.toMin)
    }

    // ---------------------------------------------------------------- the reminder

    @Test fun theReminderGoesOnceADayAtTheWindowsStart() {
        val wd = 600 to 640
        val we = 840 to 900
        val mon = LocalDate.of(2026, 11, 2) // a Monday
        fun at(d: LocalDate, hh: Int, mm: Int) = d.atTime(hh, mm).toInstant(zone).toEpochMilli()
        assertEquals(at(mon, 10, 0), ChargeRemind.next(at(mon, 8, 0), zone, wd, we, null))
        // sent today: tomorrow's
        assertEquals(at(mon.plusDays(1), 10, 0), ChargeRemind.next(at(mon, 8, 0), zone, wd, we, mon))
        // past today's start: tomorrow's
        assertEquals(at(mon.plusDays(1), 10, 0), ChargeRemind.next(at(mon, 10, 1), zone, wd, we, null))
        // Friday evening: Saturday's weekend window; no weekend window: Monday's
        val fri = mon.plusDays(4)
        assertEquals(at(fri.plusDays(1), 14, 0), ChargeRemind.next(at(fri, 20, 0), zone, wd, we, null))
        assertEquals(at(fri.plusDays(3), 10, 0), ChargeRemind.next(at(fri, 20, 0), zone, wd, null, null))
        assertNull(ChargeRemind.next(at(mon, 8, 0), zone, null, null, null))
        // an alarm that comes late still posts inside the window, not after it, and not twice
        assertTrue(ChargeRemind.due(at(mon, 10, 12), zone, wd, we, null))
        assertFalse(ChargeRemind.due(at(mon, 10, 45), zone, wd, we, null))
        assertFalse(ChargeRemind.due(at(mon, 10, 12), zone, wd, we, mon))
        assertEquals("600-640", ChargeRemind.spanLine(ChargeWindow(false, 600, 640, 20, 0, 0, 40)))
        assertEquals(600 to 640, ChargeRemind.parseSpan("600-640"))
        assertNull(ChargeRemind.parseSpan(""))
        assertNull(ChargeRemind.parseSpan("640-600"))
    }
}

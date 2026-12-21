package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 5.2 row B2 (Sleep): P2's stage at the alarm minute for older mornings, P4 / P13's bedroom check kept beside each night for
 * 60 days, P9's sun times for every IANA zone. Made-up nights in UTC.
 */
class SleepB2Test {
    private val z: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 11, 20)
    private val min = 60_000L
    private fun at(d: LocalDate, h: Int, m: Int): Long = LocalDateTime.of(d, LocalTime.of(h, m)).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun plan(t0: Long, vararg p: Pair<Int, Int>): List<StageRun> {
        var t = t0
        return p.map { (s, m) -> StageRun(t, t + m * min, s).also { t += m * min } }
    }

    /** In bed 23:00 the day before [d]; wake-ups 00:55-01:01 and 03:11-03:19; the last sleep stage ends 05:29, the night 05:49. */
    private fun runs(d: LocalDate): List<StageRun> = plan(
        at(d.minusDays(1), 23, 0),
        0 to 10, 2 to 20, 3 to 50, 2 to 20, 1 to 15,
        0 to 6, 2 to 40, 3 to 30, 2 to 30, 1 to 30,
        0 to 8, 2 to 60, 1 to 40,
        2 to 30, 0 to 20,
    )

    private fun night(d: LocalDate, staged: Boolean = true): NightRead {
        val rs = runs(d)
        return NightRead(d, rs.first().fromMs, rs.last().toMs, if (staged) rs else emptyList(), Cycles.rounds(rs), if (staged) Cycles.wakeUps(rs) else emptyList())
    }

    // ---------------------------------------------------------------- P2: the stage for older mornings

    @Test fun stageAtRunsReadsTheRunAtTheAlarmMinute() {
        val rs = runs(day)
        assertEquals("deep", Eve.stageAtRuns(rs, at(day.minusDays(1), 23, 45), rs.last().toMs))
        assertEquals("REM", Eve.stageAtRuns(rs, at(day, 4, 30), rs.last().toMs))
        assertEquals("light", Eve.stageAtRuns(rs, at(day, 5, 10), rs.last().toMs))
        assertEquals("awake", Eve.stageAtRuns(rs, at(day, 5, 40), rs.last().toMs)) // the final awake run
        // the alarm at or after the night's end: awake
        assertEquals("awake", Eve.stageAtRuns(rs, rs.last().toMs, rs.last().toMs))
        // no sleep stage in the night: nothing to say
        assertNull(Eve.stageAtRuns(emptyList(), at(day, 5, 0), at(day, 6, 0)))
        assertNull(Eve.stageAtRuns(plan(at(day, 1, 0), 0 to 60), at(day, 1, 30), at(day, 2, 0)))
    }

    @Test fun fillStagesAddsOlderMorningsWhoseAlarmRang() {
        val nights = (0 until 5).map { night(day.minusDays(it.toLong())) }
        // an alarm each morning at 05:15 (into light sleep), read the evening before
        val alarms = nights.map { AlarmRead(it.startMs - 60 * min, at(it.date, 5, 15)) }
        val kept = mapOf(day to "REM") // the newest night's stage was already kept from Health Connect
        val out = Eve.fillStages(kept, nights, alarms)
        assertEquals(5, out.size)
        assertEquals("REM", out[day]) // a kept stage is never replaced
        assertEquals("light", out[day.minusDays(3)])
        // sorted by date, the newest kept
        assertEquals(nights.map { it.date }.sorted(), out.keys.toList())
        assertEquals(2, Eve.fillStages(kept, nights, alarms, keep = 2).size)
    }

    @Test fun fillStagesLeavesNightsWithoutStagesOrAnAlarm() {
        val withStages = night(day.minusDays(1))
        val noStages = night(day.minusDays(2), staged = false)
        val noAlarm = night(day.minusDays(3))
        val alarms = listOf(
            AlarmRead(withStages.startMs - 60 * min, at(withStages.date, 5, 15)),
            AlarmRead(noStages.startMs - 60 * min, at(noStages.date, 5, 15)),
        )
        val out = Eve.fillStages(emptyMap(), listOf(withStages, noStages, noAlarm), alarms)
        assertEquals(mapOf(withStages.date to "light"), out)
        // nothing to add: the same map comes back
        val same = mapOf(day to "deep")
        assertSame(same, Eve.fillStages(same, listOf(noStages), alarms))
    }

    @Test fun olderMorningsNowShowTheStageInWords() {
        val n = night(day.minusDays(4))
        val a = at(n.date, 5, 15)
        val alarms = listOf(AlarmRead(n.startMs - 60 * min, a))
        val stages = Eve.fillStages(emptyMap(), listOf(n), alarms)
        // the day line's night ends 5 min after the alarm, so the alarm ended it
        val rec = DayRec(n.date, night = Sleep(Instant.ofEpochMilli(n.startMs), Instant.ofEpochMilli(a + 5 * min), 400, rem = 85))
        val ms = Eve.mornings(listOf(rec), day, alarms, stages, emptyMap(), emptyMap())
        assertEquals(WakeKind.ALARM, ms.single().kind)
        assertEquals("light", ms.single().stage)
        assertTrue(Eve.morningLine(ms.single(), z).endsWith(", in light sleep"))
    }

    // ---------------------------------------------------------------- P4 / P13: the bedroom check kept beside each night

    private fun withBedroom(n: NightRead): NightRead = n.copy(
        bedroom = true,
        wakes = n.wakes.mapIndexed { i, w -> if (i == 0) w.copy(lux = 14f, db = 51f) else w.copy(lux = 0.4f, db = null) },
        fast = FastHeart(54, 9, listOf(FastStretch(at(n.date, 2, 57), at(n.date, 3, 4), 88, 0.3f, 33.5f), FastStretch(at(n.date, 4, 31), at(n.date, 4, 33), 80)), 380),
    )

    @Test fun keptLinesRoundTripAndSkipEmptyReadings() {
        val n = withBedroom(night(day))
        val ks = Cycles.keepOf(n)
        // the night's mark, two wake-ups, one stretch (the second had no reading in reach)
        assertEquals(listOf('n', 'w', 'w', 'f'), ks.map { it.kind })
        assertEquals(ks, ks.map { BedKept.parse(it.line())!! })
        assertEquals("2026-11-20,w,${n.wakes[1].fromMs},${n.wakes[1].toMs},0.4,", ks[2].line())
        assertTrue(Cycles.keepOf(night(day)).isEmpty()) // the check did not run
        assertNull(BedKept.parse("2026-11-20,x,1,2,,"))
        assertNull(BedKept.parse("garbage"))
    }

    @Test fun mergeKeptReplacesRecentNightsAndKeepsOlderOnes() {
        val now = at(day, 9, 0)
        val recent = withBedroom(night(day))
        val older = withBedroom(night(day.minusDays(4))) // began over 60 h ago: its samples may be cut short
        val old = Cycles.keepOf(older) + listOf(BedKept(day, 'w', 1L, 2L, 99f, 99f), BedKept(day.minusDays(61), 'n'))
        // the older night read again from a cut-short log has only its mark left
        val cut = older.copy(wakes = older.wakes.map { it.copy(lux = null, db = null) }, fast = null)
        val out = Cycles.mergeKept(old, listOf(recent, cut), now, day)
        // the recent night's lines are replaced, the older night's kept, the 61-day-old one dropped
        assertEquals(Cycles.keepOf(recent).toSet() + Cycles.keepOf(older).toSet(), out.toSet())
        assertFalse(out.any { it.lux == 99f })
        // a night with nothing kept yet is written even when it began long ago
        val fresh = Cycles.mergeKept(emptyList(), listOf(older), now, day)
        assertEquals(Cycles.keepOf(older).toSet(), fresh.toSet())
        // nights read without the check change nothing
        assertEquals(old.filter { it.date != day.minusDays(61) }.sortedWith(compareBy<BedKept>({ it.date }, { it.kind }, { it.fromMs })), Cycles.mergeKept(old, listOf(night(day.minusDays(1))), now, day))
    }

    @Test fun withKeptGivesOlderNightsTheirLightAndLoudness() {
        val then = withBedroom(night(day.minusDays(20)))
        val kept = Cycles.keepOf(then)
        // 20 days on, the check's own samples are gone: the night is read without them
        val bare = then.copy(bedroom = false, wakes = then.wakes.map { it.copy(lux = null, db = null) }, fast = then.fast!!.copy(stretches = then.fast!!.stretches.map { it.copy(lux = null, db = null) }))
        val back = Cycles.withKept(bare, kept)
        assertTrue(back.bedroom)
        assertEquals(then.wakes, back.wakes)
        assertEquals(then.fast, back.fast)
        // matched by overlap: a wake-up whose edges moved a minute still finds its line
        val shifted = bare.copy(wakes = bare.wakes.map { it.copy(fromMs = it.fromMs + min) })
        assertEquals(14f, Cycles.withKept(shifted, kept).wakes[0].lux)
        // a night read with its own samples, or with nothing kept, is left alone
        assertSame(then, Cycles.withKept(then, kept))
        val other = night(day.minusDays(21))
        assertSame(other, Cycles.withKept(other, kept))
        // the mark alone (no reading in reach) still says the check ran
        val markOnly = Cycles.withKept(other, listOf(BedKept(other.date, 'n')))
        assertTrue(markOnly.bedroom)
        assertEquals("bedroom check on", Cycles.bedBit(markOnly))
    }

    @Test fun busiestSlotShowsTheMiddleReadingOverItsNights() {
        // 9 nights with the 00:55 wake-up (the busiest slot, 00:40-01:00, the first from noon); the check ran on 3 of them
        val ns = (0 until 9).map { k ->
            val n = night(day.minusDays(k.toLong()))
            if (k % 3 != 0) n else n.copy(bedroom = true, wakes = n.wakes.map { w -> w.copy(lux = (k + 1).toFloat(), db = 30f + k) })
        }
        val wc = Cycles.wakeClock(ns, day, z)!!
        val slot = wc.busiest!!
        assertEquals(9, slot.nights)
        val b = Cycles.slotBedroom(ns, day, z, slot)!!
        assertEquals(3, b.nights)
        assertEquals(9, b.of)
        assertEquals(4f, b.lux) // the middle of 1, 4, 7
        assertEquals(33f, b.db) // the middle of 30, 33, 36
        assertEquals("Bedroom check on 3 of those 9 nights: light 4.0 lux and loudness 33 dB at those wake-ups (the middle night)", Cycles.slotBedLine(b))
        // no reading beside the slot's wake-ups: no line
        assertNull(Cycles.slotBedroom(ns.map { it.copy(bedroom = false, wakes = it.wakes.map { w -> w.copy(lux = null, db = null) }) }, day, z, slot))
    }

    @Test fun nightRowSaysTheBrightestAndLoudest() {
        val n = withBedroom(night(day))
        assertEquals(14f to 51f, Cycles.nightBedroom(n))
        assertEquals("bedroom check: up to 14 lux, 51 dB", Cycles.bedBit(n))
        assertNull(Cycles.bedBit(night(day)))
    }

    // ---------------------------------------------------------------- P9: sunrise for any destination

    @Test fun everyRegionZoneHasAPlace() {
        val areas = setOf("Africa", "America", "Antarctica", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")
        val region = ZoneId.getAvailableZoneIds().filter { '/' in it && it.substringBefore('/') in areas }
        val missing = region.filter { it !in TzCoords.ALL }
        // the JDK's zone list may hold a name or two the 2026 tables dropped; everything else has its place
        assertTrue("missing: $missing", missing.size <= 3)
        assertTrue(TzCoords.ALL.size >= 450)
        // every place on the globe
        assertTrue(TzCoords.ALL.values.all { (la, lo) -> la in -90.0..90.0 && lo in -180.0..180.0 })
        // Kolkata and its old name, Oslo (a link to Berlin's rules, its own place)
        assertEquals(22.53, TzCoords.ALL["Asia/Kolkata"]!!.first, 0.01)
        assertEquals(88.37, TzCoords.ALL["Asia/Kolkata"]!!.second, 0.01)
        assertEquals(TzCoords.ALL["Asia/Kolkata"], TzCoords.ALL["Asia/Calcutta"])
        assertEquals(59.92, TzCoords.ALL["Europe/Oslo"]!!.first, 0.01)
    }

    @Test fun aZoneOutsideTheOldTableNowHasSunTimes() {
        val home = ZoneId.of("Asia/Kolkata")
        val trip = Trip("Asia/Yekaterinburg", LocalDate.of(2026, 12, 20))
        assertFalse(trip.zone in JetLag.CITIES)
        val p = JetLag.plan(trip, home, 23 * 60, 7 * 60, 14)!!
        assertEquals("Yekaterinburg", p.city)
        assertNotNull(p.sun)
        val sun = p.sun!!
        val dz = ZoneId.of(trip.zone)
        val rise = Instant.ofEpochMilli(sun.first).atZone(dz).toLocalTime()
        val set = Instant.ofEpochMilli(sun.second).atZone(dz).toLocalTime()
        // Yekaterinburg (56.85 N, 60.60 E, UTC+5) near the solstice: solar noon about 12:55 local, a day of about 6 h 45 min,
        // so sunrise about 09:33 and sunset about 16:17 (worked by hand from the same geometry)
        assertTrue("rise $rise", rise.isAfter(LocalTime.of(9, 25)) && rise.isBefore(LocalTime.of(9, 42)))
        assertTrue("set $set", set.isAfter(LocalTime.of(16, 8)) && set.isBefore(LocalTime.of(16, 25)))
    }

    @Test fun polarDayGivesAPlaceButNoSunTimes() {
        val p = JetLag.plan(Trip("Antarctica/McMurdo", LocalDate.of(2026, 12, 21)), ZoneId.of("Asia/Kolkata"), 23 * 60, 7 * 60, 14)!!
        assertEquals("McMurdo", p.city)
        assertNull(p.sun)
    }
}

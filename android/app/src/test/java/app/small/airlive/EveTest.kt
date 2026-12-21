package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/* 4.5 fork E: P1, P2, P12, P17, W8, Y5 on made-up nights, alarms, steps and link states (UTC, so the times read as written). */
class EveTest {
    private val z: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 11, 20)
    private fun at(d: LocalDate, h: Int, m: Int): Long = LocalDateTime.of(d, java.time.LocalTime.of(h, m)).toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun inst(d: LocalDate, h: Int, m: Int): Instant = Instant.ofEpochMilli(at(d, h, m))
    private val nb = " "
    private val min = 60_000L

    /** A night that ends on [d] (from 23:00 the day before), [asleep] of [inBed]. */
    private fun night(d: LocalDate, endH: Int, endM: Int, asleep: Int = 420, rem: Int? = 90): Sleep {
        val end = inst(d, endH, endM)
        return Sleep(end.minusSeconds(asleep * 60L + 20 * 60L), end, asleep, 60, asleep - 150, rem, 20)
    }

    // ---------------------------------------------------------------- P1

    @Test fun fallAsleepFromTheTimerWithThreeResults() {
        val r = listOf(12.0, 30.0, 14.0, 16.0).mapIndexed { i, v -> LabResult(i.toLong(), Eve.A19_KEY, v) } + LabResult(9, "lab.other", 99.0)
        val f = Eve.fallAsleep(r, emptyList())!!
        assertTrue(f.a19)
        assertEquals(15, f.min)
        assertEquals(4, f.n)
    }

    @Test fun fallAsleepFallsBackToAwakeInBed() {
        val two = listOf(LabResult(1, Eve.A19_KEY, 10.0), LabResult(2, Eve.A19_KEY, 12.0))
        val ns = (1..5).map { night(day.plusDays(it.toLong()), 6, 30, asleep = 400 + it) }
        val f = Eve.fallAsleep(two, ns)!!
        assertFalse(f.a19)
        // in bed = asleep + 20, so awake in bed is 20 each night
        assertEquals(20, f.min)
        assertNull(Eve.fallAsleep(two, ns.take(2)))
    }

    @Test fun lightsOutIsAlarmMinusNeedMinusFall() {
        val now = at(day, 21, 54)
        val o = Eve.opportunity(at(day.plusDays(1), 6, 30), 450, Fall(14, true, 5), 7 * 60, 10, now, z)!!
        assertTrue(o.fromAlarm)
        assertEquals(at(day, 22, 46), o.lightsOut)
        assertEquals("Alarm 06:30. For 7${nb}h${nb}30${nb}m of sleep plus your usual 14${nb}min to fall asleep: lights out by 22:46, in 52${nb}min.", Eve.sentence(o, now, z))
        assertEquals("Alarm 06:30 · 7${nb}h${nb}30${nb}m of sleep + 14${nb}min to fall asleep · in 52${nb}min", Eve.cardLine(o, now, z))
    }

    @Test fun lightsOutWithAwakeInBedSaysSo() {
        val now = at(day, 23, 10)
        val o = Eve.opportunity(at(day.plusDays(1), 6, 30), 450, Fall(14, false, 9), null, 0, now, z)!!
        assertTrue(Eve.sentence(o, now, z).contains("awake in bed"))
        assertTrue(Eve.sentence(o, now, z).endsWith("24${nb}min ago."))
        assertTrue(Eve.how(o, z).contains("awake in bed over 9 nights"))
    }

    @Test fun noAlarmUsesTheUsualWakeAndAPastAlarmIsIgnored() {
        val now = at(day, 20, 0)
        val o = Eve.opportunity(at(day, 6, 30), 480, null, 6 * 60 + 40, 12, now, z)!!
        assertFalse(o.fromAlarm)
        assertEquals(at(day.plusDays(1), 6, 40), o.wakeAt)
        assertEquals(at(day, 22, 40), o.lightsOut)
        assertTrue(Eve.sentence(o, now, z).startsWith("No alarm for tonight; your usual wake time is 06:40."))
        assertNull(Eve.opportunity(null, 480, null, null, 0, now, z))
    }

    @Test fun theCardShowsOnlyInTheEvening() {
        val o = Eve.opportunity(at(day.plusDays(1), 6, 30), 450, Fall(14, true, 5), null, 0, at(day, 12, 0), z)!!
        assertFalse(Eve.eveningShows(o, at(day, 17, 59), z))
        assertTrue(Eve.eveningShows(o, at(day, 18, 0), z))
        assertTrue(Eve.eveningShows(o, at(day.plusDays(1), 0, 46), z))
        assertFalse(Eve.eveningShows(o, at(day.plusDays(1), 0, 47), z))
        // round 5 C-113: an alarm more than 20 h away is not tonight's wake: the usual wake time is, or no plan without one
        assertNull(Eve.opportunity(at(day.plusDays(2), 6, 30), 450, null, null, 0, at(day, 9, 0), z))
        val far = Eve.opportunity(at(day.plusDays(2), 6, 30), 450, null, 7 * 60, 10, at(day, 21, 0), z)!!
        assertFalse(far.fromAlarm)
        assertEquals(at(day.plusDays(1), 7, 0), far.wakeAt)
        assertTrue(Eve.sentence(far, at(day, 21, 0), z).startsWith("No alarm for tonight"))
    }

    // ---------------------------------------------------------------- P2

    @Test fun alarmReadsKeepOnlyChanges() {
        val a = Eve.keep(emptyList(), 100L, 10L)
        assertEquals(listOf(AlarmRead(10, 100)), a)
        assertEquals(a, Eve.keep(a, 100L, 20L))
        val b = Eve.keep(a, null, 30L)
        assertEquals(AlarmRead(30, 0), b.last())
        val old = Eve.keep(listOf(AlarmRead(0, 5)), 7L, Eve.KEEP_ALARMS_MS + 1)
        assertEquals(listOf(AlarmRead(Eve.KEEP_ALARMS_MS + 1, 7)), old)
        assertEquals(AlarmRead(5, 9), AlarmRead.parse(AlarmRead(5, 9).line()))
        assertNull(AlarmRead.parse("x,1"))
    }

    @Test fun howTheNightEnded() {
        val d = day.plusDays(1)
        val alarm = at(d, 6, 30)
        val log = listOf(AlarmRead(at(day, 21, 0), alarm))
        assertEquals(WakeKind.ALARM, Eve.kind(night(d, 6, 32), log))
        assertEquals(WakeKind.ALARM, Eve.kind(night(d, 6, 26), log))
        assertEquals(WakeKind.BEFORE, Eve.kind(night(d, 6, 10), log))
        assertEquals(WakeKind.AFTER, Eve.kind(night(d, 7, 0), log))
        // cancelled at 06:00: the newest read before 06:30 no longer has it
        val cancelled = log + AlarmRead(at(d, 6, 0), at(d.plusDays(1), 6, 30))
        assertEquals(WakeKind.NONE, Eve.kind(night(d, 7, 0), cancelled))
        // the log began after the night started: not known
        assertNull(Eve.kind(night(d, 6, 32), listOf(AlarmRead(at(d, 2, 0), alarm))))
        assertNull(Eve.kind(night(d, 6, 32), emptyList()))
    }

    @Test fun theFirstAlarmThatRangCounts() {
        val d = day.plusDays(1)
        val log = listOf(AlarmRead(at(day, 21, 0), at(d, 6, 0)), AlarmRead(at(d, 6, 0) + 1_000, at(d, 6, 30)))
        assertEquals(at(d, 6, 0), Eve.nightAlarm(night(d, 6, 31), log))
        assertEquals(WakeKind.AFTER, Eve.kind(night(d, 6, 31), log))
    }

    @Test fun stageAtTheAlarmMinute() {
        val d = day.plusDays(1)
        val rows = listOf(
            HcRow(Kind.DEEP, "band", inst(d, 5, 0), inst(d, 5, 40), 40.0),
            HcRow(Kind.REM, "band", inst(d, 5, 40), inst(d, 6, 20), 40.0),
            HcRow(Kind.LIGHT, "band", inst(d, 6, 20), inst(d, 6, 40), 20.0),
        )
        assertEquals("REM", Eve.stageAt(rows, at(d, 6, 0)))
        assertEquals("light", Eve.stageAt(rows, at(d, 6, 30)))
        assertEquals("deep", Eve.stageAt(rows, at(d, 5, 0)))
        assertNull(Eve.stageAt(rows, at(d, 6, 40)))
    }

    @Test fun morningsAndTheRemComparison() {
        val log = ArrayList<AlarmRead>()
        val days = (1..8).map { i ->
            val d = day.plusDays(i.toLong())
            val alarm = at(d, 6, 30)
            log += AlarmRead(at(d.minusDays(1), 21, 0), alarm)
            // odd days: the alarm ended it (less REM); even days: woke 20 min before
            val n = if (i % 2 == 1) night(d, 6, 31, rem = 70) else night(d, 6, 10, rem = 100)
            DayRec(d, night = n)
        }
        val ms = Eve.mornings(days, day.plusDays(8), log, mapOf(day.plusDays(1) to "light"), mapOf(day.plusDays(8) to 12), emptyMap())
        assertEquals(8, ms.size)
        assertEquals(day.plusDays(8), ms.first().date)
        assertEquals(WakeKind.BEFORE, ms.first().kind)
        assertEquals(12, ms.first().outOfBed)
        assertEquals("light", ms.last().stage)
        val r = Eve.remCompare(ms)!!
        assertEquals(70.0, r.alarmAvg, 1e-9)
        assertEquals(100.0, r.naturalAvg, 1e-9)
        assertEquals(30.0, r.less, 1e-9)
        assertEquals(4, r.nAlarm)
        assertNull(Eve.remCompare(ms.take(4)))
        assertEquals("Woke 06:10, 20${nb}min before the alarm (06:30)", Eve.morningLine(ms.first(), z))
        assertEquals("The alarm at 06:30 ended your sleep, in light sleep", Eve.morningLine(ms.last(), z))
        // a day in the future is not a morning yet
        assertEquals(7, Eve.mornings(days, day.plusDays(7), log, emptyMap(), emptyMap(), emptyMap()).size)
    }

    // ---------------------------------------------------------------- P12

    @Test fun outOfBedCountsFromTheWakeMinute() {
        val start = inst(day, 0, 0)
        val steps = IntArray(1440)
        steps[400] = 5; steps[401] = 5; steps[402] = 4; steps[403] = 9
        assertEquals(3, Eve.outOfBed(inst(day, 6, 40), start, steps))
        assertEquals(1, Eve.outOfBed(inst(day, 6, 40), start, steps, need = 10))
        steps[400] = 25
        assertEquals(0, Eve.outOfBed(inst(day, 6, 40), start, steps))
        assertNull(Eve.outOfBed(inst(day, 9, 0), start, steps))
        assertNull(Eve.outOfBed(inst(day.minusDays(1), 23, 0), start, steps))
        val m = Morning(day, inst(day, 6, 40), at(day, 6, 30), WakeKind.AFTER, null, null, 12, at(day, 6, 44))
        assertEquals("Out of bed 12${nb}min after waking · alarm 06:30 · first phone use 06:44", Eve.upLine(m, z, true))
        assertEquals("Out of bed 12${nb}min after waking · alarm 06:30 · first phone use needs usage access", Eve.upLine(m.copy(firstUse = null), z, false))
        assertNull(Eve.upLine(m.copy(outOfBed = null), z, true))
        assertEquals(12, Eve.medianInt(listOf(30, 12, 9)))
    }

    // ---------------------------------------------------------------- P17

    @Test fun theCheckShowsBeforeBedUntilThree() {
        val bed = at(day, 22, 46)
        assertFalse(Eve.checkShows(bed, at(day, 20, 45), z))
        assertTrue(Eve.checkShows(bed, at(day, 20, 46), z))
        assertTrue(Eve.checkShows(bed, at(day.plusDays(1), 3, 0), z))
        assertFalse(Eve.checkShows(bed, at(day.plusDays(1), 3, 1), z))
        assertTrue(Eve.checkShows(null, at(day, 21, 0), z))
        assertFalse(Eve.checkShows(null, at(day, 20, 59), z))
    }

    private fun checkIn(
        now: Long = at(day, 22, 0), battery: Int? = 64, batteryAt: Long = now - 30 * min, newest: Long? = now - 40 * min,
        connected: Boolean = true, live: Boolean = true, contact: Boolean? = true, hrNewest: Long? = null, share: ShareOff? = null,
    ) = CheckIn(now, z, battery, batteryAt, newest, true, connected, live, contact, hrNewest, share)

    @Test fun theOneThingToFixInOrder() {
        val ok = Eve.check(checkIn())
        assertNull(ok.fix)
        assertEquals("Tonight's data will be complete", ok.summary)
        assertEquals("Battery ${Fmt.pct(14)}: charge the band before bed", Eve.check(checkIn(battery = 14, newest = at(day, 10, 0))).summary)
        assertEquals(CheckItem.SYNC, Eve.check(checkIn(newest = at(day, 15, 0))).fix?.item)
        assertTrue(Eve.check(checkIn(newest = at(day, 15, 0))).summary.startsWith("Last sync 7${nb}h ago"))
        // the check and W8's sync line use the same 2 h: 3 h old is a fix, 1 h 50 m is not
        assertEquals(CheckItem.SYNC, Eve.check(checkIn(newest = at(day, 19, 0))).fix?.item)
        assertNull(Eve.check(checkIn(newest = at(day, 20, 10))).fix)
        assertTrue(Eve.stale(at(day, 19, 0), at(day, 22, 0)))
        assertEquals(CheckItem.WRIST, Eve.check(checkIn(contact = false, live = false)).fix?.item)
        assertEquals(CheckItem.SHARING, Eve.check(checkIn(live = false, share = ShareOff(ShareWhy.NEVER, 40))).fix?.item)
    }

    @Test fun whatTheCheckCannotKnowIsNotAFix() {
        val c = Eve.check(checkIn(battery = null, connected = false, live = false, contact = null))
        assertNull(c.fix)
        assertEquals("Nothing to fix that Air Live can see", c.summary)
        assertEquals(CheckState.UNKNOWN, c.lines[0].state)
        // an old battery reading is not trusted, a fresh synced heart minute counts as on the wrist
        val now = at(day, 22, 0)
        val d = Eve.check(checkIn(battery = 10, batteryAt = now - 13 * 3_600_000L, connected = false, live = false, hrNewest = now - 5 * min))
        assertEquals(CheckState.UNKNOWN, d.lines[0].state)
        assertEquals(CheckState.OK, d.lines[2].state)
        assertEquals(CheckState.UNKNOWN, Eve.check(checkIn(newest = null)).lines[1].state)
    }

    // ---------------------------------------------------------------- Y5

    private val hr = HeartRate.SERVICE
    private val other = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")

    @Test fun shareOffWhileLinked() {
        val now = 1_000_000L
        assertNull(Eve.shareOff(true, now - 20_000, now, 0, 0, listOf(hr), emptyList(), "Air"))
        assertEquals(ShareWhy.NEVER, Eve.shareOff(true, now - 31_000, now, 0, 0, listOf(hr), emptyList(), "Air")?.why)
        assertNull(Eve.shareOff(true, now - 31_000, now, 12, 2, listOf(hr), emptyList(), "Air"))
        assertEquals(ShareWhy.STOPPED, Eve.shareOff(true, now - 300_000, now, 12, 60, listOf(hr), emptyList(), "Air")?.why)
        assertEquals(ShareWhy.NO_SERVICE, Eve.shareOff(true, now - 1_000, now, 0, 0, listOf(other), emptyList(), "Air")?.why)
        // linked but its start not seen yet: nothing claimed
        assertNull(Eve.shareOff(true, null, now, 0, 0, emptyList(), emptyList(), null))
    }

    @Test fun shareOffFromAScanAndNeverForPlainNotLinked() {
        val now = 1_000_000L
        assertNull(Eve.shareOff(false, null, now, 0, 0, emptyList(), emptyList(), null))
        val seen = listOf(Found("Fitbit Air", "00:11", -60, heartRate = false))
        assertEquals(ShareWhy.ADVERT, Eve.shareOff(false, null, now, 0, 0, emptyList(), seen, null)?.why)
        assertNull(Eve.shareOff(false, null, now, 0, 0, emptyList(), listOf(Found("Fitbit Air", "00:11", -60, heartRate = true)), null))
        // listed from the paired devices only (rssi 0): not seen now
        assertNull(Eve.shareOff(false, null, now, 0, 0, emptyList(), listOf(Found("Fitbit Air", "00:11", 0, heartRate = false, paired = true)), null))
        assertNull(Eve.shareOff(false, null, now, 0, 0, emptyList(), listOf(Found("Kettle", "00:22", -50, heartRate = false)), null))
        assertTrue(Eve.shareWords(ShareOff(ShareWhy.NEVER, 45)).contains("45${nb}s"))
    }

    @Test fun shareOfReadsTheAppStateOnlyOnceReady() {
        val now = 2_000_000L
        val s = UiState(connected = true, hrPackets = 7, band = listOf(BandService(hr, "Heart rate", true, emptyList())))
        assertNull(Eve.shareOf(s, now))
        val ready = s.copy(out = OutUi(eve = EveUi(ready = true, linkSince = now - 40_000, pktsAtLink = 7)))
        assertEquals(ShareWhy.NEVER, Eve.shareOf(ready, now)?.why)
        assertNotNull(dataAlert(ready, now))
        assertNull(dataAlert(s, now))
    }

    // ---------------------------------------------------------------- W8

    @Test fun syncNoteAndFreshLine() {
        val now = at(day, 17, 0)
        assertNull(Eve.fresh(now - 119 * min, now, z))
        assertEquals("Fresh as of 14:05", Eve.fresh(at(day, 14, 5), now, z))
        assertEquals("Fresh as of ${Fmt.date(day.minusDays(1), day)} 14:05", Eve.fresh(at(day.minusDays(1), 14, 5), now, z))
        assertEquals("Air · synced 3${nb}h ago" to true, Eve.chipNote(false, null, null, 0, at(day, 14, 5), now))
        // the most urgent first: off the wrist, then a low battery read while not linked, then the sync
        assertEquals("Air · not on wrist" to true, Eve.chipNote(true, false, 10, now, at(day, 14, 5), now))
        assertEquals("Air · battery ${Fmt.pct(12)}" to true, Eve.chipNote(false, null, 12, now - min, at(day, 14, 5), now))
        assertEquals("Air · synced 3${nb}h ago" to true, Eve.chipNote(true, true, 12, now - min, at(day, 14, 5), now))
        assertNull(Eve.chipNote(true, true, 80, now, now - 10 * min, now))
        assertEquals("45${nb}min ago", Eve.ago(now - 45 * min, now))
        assertEquals("2 days ago", Eve.ago(now - 49 * 60 * min, now))
    }

    @Test fun syncAgesByType() {
        val h = BandDay(
            source = "band", excluded = emptyMap(), newest = inst(day, 16, 0), stepsNewest = inst(day, 15, 0),
            hrNewest = inst(day, 16, 0), sleepEnd = inst(day, 6, 40), readAt = inst(day, 16, 30),
        )
        val ages = Eve.syncAges(h)
        assertEquals(listOf("Newest record", "Steps", "Heart rate", "Sleep", "Resting heart rate"), ages.map { it.what })
        assertEquals(at(day, 15, 0), ages[1].at)
        assertNull(ages[4].at)
        assertTrue(Eve.syncAges(null).isEmpty())
    }
}

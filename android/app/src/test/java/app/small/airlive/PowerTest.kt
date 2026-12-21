package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/**
 * 5.1.2 part 2 (user ask, 14 Dec, battery page: 25 % of the phone, 353 mAh in the background): the power log, the measured mA
 * of each part (current step at its starts and stops, charge-counter hours on vs off), the 24 h report, and the cuts' rules.
 */
class PowerTest {
    private val t0 = 1_765_670_400_000L // 14 Dec 2025 00:00 UTC, any fixed day
    private val s = 1_000L
    private val m = 60_000L
    private val h = 3_600_000L
    private fun dark(cur: Long?, uah: Long? = null, pct: Int? = 50) = PwrRead(cur, uah, pct, plugged = false, screen = false)

    // ------------------------------------------------------------ the log line

    @Test fun aLineReadsBackTheSameWithAndWithoutAReading() {
        val a = PwrEvent(t0, PwrEv.ON, PwrPart.GPS_TRAIL, r = PwrRead(-180_000, 3_100_000, 47, false, false))
        assertEquals(a, PwrEvent.parse(a.line()))
        val b = PwrEvent(t0, PwrEv.COUNT, PwrPart.FIX_TRAIL, 420)
        assertEquals(b, PwrEvent.parse(b.line()))
        val c = PwrEvent(t0, PwrEv.CPU, "", 12_345, 9_876_543, PwrRead(null, null, null, true, true))
        assertEquals(c, PwrEvent.parse(c.line()))
        assertNull(PwrEvent.parse("garbage"))
        // a part name never breaks the columns
        assertEquals("a b", PwrEvent.parse(PwrEvent(t0, PwrEv.PAGE, "a,b", 5).line())!!.part)
    }

    // ------------------------------------------------------------ units and sign per phone

    @Test fun microampsNegativeAndMilliampsPositiveAreBothDrains() {
        val ua = PowerMath.scale(listOf(dark(-210_000), dark(-190_000), dark(-35_000)))!!
        assertEquals(0.001, ua.first, 1e-9); assertEquals(-1.0, ua.second, 0.0)
        val ma = PowerMath.scale(listOf(dark(210), dark(190), dark(35)))!!
        assertEquals(1.0, ma.first, 0.0); assertEquals(1.0, ma.second, 0.0)
        // readings on the charger do not decide
        assertNull(PowerMath.scale(listOf(PwrRead(900_000, null, 50, true, false))))
    }

    // ------------------------------------------------------------ on spans

    @Test fun aProcessStartEndsWhatItsLastProcessHadOnButNotTheStillFixes() {
        val ev = listOf(
            PwrEvent(t0, PwrEv.ON, PwrPart.LOC_STILL),
            PwrEvent(t0 + 1 * h, PwrEv.ON, PwrPart.GPS_TRAIL),
            PwrEvent(t0 + 1 * h + 20 * m, PwrEv.COUNT, PwrPart.FIX_TRAIL, 100), // the last line of that process
            PwrEvent(t0 + 3 * h, PwrEv.PROC),
            PwrEvent(t0 + 4 * h, PwrEv.ON, PwrPart.WAKE_RECORD),
            PwrEvent(t0 + 4 * h + 30 * m, PwrEv.OFF, PwrPart.WAKE_RECORD),
        )
        val sp = PowerMath.spans(ev, t0 + 6 * h)
        assertEquals(listOf((t0 + h)..(t0 + h + 20 * m)), sp[PwrPart.GPS_TRAIL])
        assertEquals(listOf(t0..(t0 + 6 * h)), sp[PwrPart.LOC_STILL])
        assertEquals(30 * m, sp[PwrPart.WAKE_RECORD]!!.single().let { it.last - it.first })
        // a restart ends everything, the still fixes too
        val b = PowerMath.spans(ev + PwrEvent(t0 + 5 * h, PwrEv.BOOT), t0 + 6 * h)
        assertEquals(t0 + 4 * h + 30 * m, b[PwrPart.LOC_STILL]!!.single().last)
    }

    @Test fun theScreensStateComesFromItsLinesAndEveryReading() {
        val ev = listOf(
            PwrEvent(t0, PwrEv.SCREEN, n = 1),
            PwrEvent(t0 + 10 * m, PwrEv.SCREEN, n = 0),
            PwrEvent(t0 + 50 * m, PwrEv.ON, PwrPart.GPS_APP, r = PwrRead(null, null, 40, false, true)),
        )
        val sc = PowerMath.screen(ev)
        assertEquals(10 * m, PowerMath.screenOnMs(sc, t0, t0 + 50 * m))
        assertEquals(15 * m, PowerMath.screenOnMs(sc, t0 + 5 * m, t0 + 60 * m))
    }

    // ------------------------------------------------------------ measured steps

    private fun step(part: String, on: Boolean, at: Long, before: Long, after: Long, afterAt: Long = at + 30 * s) = listOf(
        PwrEvent(at, if (on) PwrEv.ON else PwrEv.OFF, part, r = dark(before)),
        PwrEvent(afterAt, PwrEv.READ, part, if (on) 1 else 2, r = dark(after)),
    )

    @Test fun aPartsMaIsTheChangeInDrainAt30sAfterItsStartsAndStops() {
        val ev = step(PwrPart.GPS_TRAIL, true, t0, -150_000, -185_000) + // +35 mA at the start
            step(PwrPart.GPS_TRAIL, false, t0 + h, -190_000, -158_000) + // −32 mA at the stop = 32
            step(PwrPart.GPS_TRAIL, true, t0 + 2 * h, -150_000, -190_000) // +40
        val st = PowerMath.steps(ev, PowerMath.scale(ev.mapNotNull { it.r }))
        assertEquals(listOf(35.0, 32.0, 40.0), st[PwrPart.GPS_TRAIL]!!.map { Math.round(it * 10) / 10.0 })
    }

    @Test fun aStepWithSomethingElseChangingInBetweenOrOnTheChargerOrOnScreenDoesNotCount() {
        val busy = step(PwrPart.GPS_TRAIL, true, t0, -150_000, -185_000).toMutableList().apply { add(1, PwrEvent(t0 + 10 * s, PwrEv.ON, PwrPart.BT_BAND, r = dark(-170_000))) }
        val plugged = listOf(PwrEvent(t0 + h, PwrEv.ON, PwrPart.GPS_APP, r = PwrRead(-150_000, null, 50, true, false)), PwrEvent(t0 + h + 30 * s, PwrEv.READ, PwrPart.GPS_APP, 1, r = dark(-185_000)))
        val lit = listOf(PwrEvent(t0 + 2 * h, PwrEv.ON, PwrPart.NETLOC_APP, r = PwrRead(-150_000, null, 50, false, true)), PwrEvent(t0 + 2 * h + 30 * s, PwrEv.READ, PwrPart.NETLOC_APP, 1, r = dark(-185_000)))
        val tooSoon = step(PwrPart.SCAN_CROWD, true, t0 + 3 * h, -150_000, -185_000, afterAt = t0 + 3 * h + 5 * s)
        val wake = step(PwrPart.WAKE_RECORD, true, t0 + 4 * h, -150_000, -185_000)
        // something else started 10 s before: the current may still be settling
        val settling = listOf(PwrEvent(t0 + 5 * h - 10 * s, PwrEv.ON, PwrPart.BT_BAND, r = dark(-140_000))) + step(PwrPart.GPS_TRAIL, true, t0 + 5 * h, -150_000, -185_000)
        val ev = busy + plugged + lit + tooSoon + wake + settling
        val st = PowerMath.steps(ev, PowerMath.scale(ev.mapNotNull { it.r }))
        assertTrue(st.isEmpty())
        // 40 s before has settled: the step counts
        val settled = listOf(PwrEvent(t0 - 40 * s, PwrEv.ON, PwrPart.BT_BAND, r = dark(-140_000))) + step(PwrPart.GPS_TRAIL, true, t0, -150_000, -185_000)
        assertEquals(listOf(35.0), PowerMath.steps(settled, PowerMath.scale(settled.mapNotNull { it.r }))[PwrPart.GPS_TRAIL]!!.map { Math.round(it * 10) / 10.0 })
    }

    @Test fun aFollowUpIsTakenFrom20sToJustUnder2MinAfterItsChange() {
        assertNull(PowerMath.followDue(19 * s))
        assertEquals(true, PowerMath.followDue(20 * s))
        assertEquals(true, PowerMath.followDue(115 * s))
        assertEquals(false, PowerMath.followDue(116 * s))
    }

    @Test fun theChargeCounterComparesHoursWithAPartOnAgainstHoursWithItOff() {
        // 4 readings 30 min apart with the CPU lock on (fall 40 mAh an hour), then 4 with it off (fall 10 mAh an hour)
        val ev = ArrayList<PwrEvent>()
        ev += PwrEvent(t0, PwrEv.ON, PwrPart.WAKE_RECORD, r = dark(null, 3_000_000))
        for (i in 1..3) ev += PwrEvent(t0 + i * 30 * m, PwrEv.READ, "job", r = dark(null, 3_000_000L - i * 20_000))
        ev += PwrEvent(t0 + 90 * m + 1, PwrEv.OFF, PwrPart.WAKE_RECORD, r = dark(null, 2_940_000))
        for (i in 1..3) ev += PwrEvent(t0 + 90 * m + 1 + i * 30 * m, PwrEv.READ, "job", r = dark(null, 2_940_000L - i * 5_000))
        val sp = PowerMath.spans(ev, t0 + 4 * h)[PwrPart.WAKE_RECORD]!!
        val (ma, onH) = PowerMath.average(ev, sp, PowerMath.screen(ev))!!
        assertEquals(30.0, ma, 0.1)
        assertEquals(1.5, onH, 0.01)
        // under an hour on one side: not yet
        assertNull(PowerMath.average(ev.take(3), sp, PowerMath.screen(ev)))
    }

    @Test fun onlyAWakeLockGetsAnAverageAndItStaysOutOfTheTotal() {
        // the CPU lock and bed motion on together for 90 min (fall 40 mAh an hour), then both off (10 mAh an hour)
        val ev = ArrayList<PwrEvent>()
        ev += PwrEvent(t0, PwrEv.ON, PwrPart.WAKE_RECORD, r = dark(null, 3_000_000))
        ev += PwrEvent(t0, PwrEv.ON, PwrPart.SENS_BED, r = dark(null, 3_000_000))
        for (i in 1..3) ev += PwrEvent(t0 + i * 30 * m, PwrEv.READ, "job", r = dark(null, 3_000_000L - i * 20_000))
        ev += PwrEvent(t0 + 90 * m, PwrEv.OFF, PwrPart.WAKE_RECORD, r = dark(null, 2_940_000))
        ev += PwrEvent(t0 + 90 * m, PwrEv.OFF, PwrPart.SENS_BED, r = dark(null, 2_940_000))
        for (i in 1..3) ev += PwrEvent(t0 + 90 * m + i * 30 * m, PwrEv.READ, "job", r = dark(null, 2_940_000L - i * 5_000))
        // trail GPS, measured by its start: 1 h at +35 mA
        ev += step(PwrPart.GPS_TRAIL, true, t0 + 5 * h, -150_000, -185_000)
        ev += PwrEvent(t0 + 6 * h, PwrEv.OFF, PwrPart.GPS_TRAIL, r = dark(-185_000))
        val r = PowerMath.report(ev, t0 + 7 * h)
        val wake = r.parts.single { it.part == PwrPart.WAKE_RECORD }
        assertEquals(PwrHow.AVERAGE, wake.how)
        assertEquals(45.0, wake.mah!!, 0.1) // 30 mA for 1.5 h
        // bed motion shared those hours: no average of its own (it would count the lock too)
        assertEquals(PwrHow.TIME, r.parts.single { it.part == PwrPart.SENS_BED }.how)
        // the total: the measured steps only
        assertEquals(35.0, r.totalMah!!, 0.1)
        assertTrue(PwrWords.sub(wake).contains("not in the total"))
    }

    // ------------------------------------------------------------ the report

    @Test fun theReportRanksMeasuredPartsByMahThenTimeOnlyPartsByTime() {
        val now = t0 + 23 * h
        val ev = ArrayList<PwrEvent>()
        ev += PwrEvent(t0 + h, PwrEv.SCREEN, n = 0)
        // trail GPS: 2 h on, +35 mA measured = 70 mAh
        ev += step(PwrPart.GPS_TRAIL, true, t0 + 2 * h, -150_000, -185_000)
        ev += PwrEvent(t0 + 4 * h, PwrEv.OFF, PwrPart.GPS_TRAIL, r = dark(-190_000))
        // band link: 4 h on, +6 mA = 24 mAh
        ev += step(PwrPart.BT_BAND, true, t0 + 6 * h, -40_000, -46_000)
        ev += PwrEvent(t0 + 10 * h, PwrEv.OFF, PwrPart.BT_BAND, r = dark(-46_000))
        // the CPU lock: 3 h, time only
        ev += PwrEvent(t0 + 12 * h, PwrEv.ON, PwrPart.WAKE_RECORD, r = dark(-50_000))
        ev += PwrEvent(t0 + 15 * h, PwrEv.OFF, PwrPart.WAKE_RECORD, r = dark(-50_000))
        // a job ran twice, Wi-Fi asked 3 times
        ev += PwrEvent(t0 + 16 * h, PwrEv.RUN, PwrPart.JOB_CHECK, 800)
        ev += PwrEvent(t0 + 17 * h, PwrEv.RUN, PwrPart.JOB_CHECK, 1_200)
        ev += PwrEvent(t0 + 18 * h, PwrEv.COUNT, PwrPart.WIFI_ROOMS_BG, 3)
        // CPU: 60 s with the screen off, then 30 s with it on
        ev += PwrEvent(t0 + 19 * h, PwrEv.CPU, "", 10_000, 1_000_000)
        ev += PwrEvent(t0 + 20 * h, PwrEv.CPU, "", 70_000, 1_500_000)
        ev += PwrEvent(t0 + 20 * h, PwrEv.SCREEN, n = 1)
        ev += PwrEvent(t0 + 21 * h, PwrEv.CPU, "", 100_000, 2_500_000)
        ev += PwrEvent(t0 + 21 * h, PwrEv.FRAMES, "", 6_000, 60_000_000)
        ev += PwrEvent(t0 + 21 * h, PwrEv.PAGE, "Today", 9 * m)
        ev += PwrEvent(t0 + 21 * h, PwrEv.PAGE, "Activity", 4 * m)
        val r = PowerMath.report(ev, now)
        assertEquals(listOf(PwrPart.GPS_TRAIL, PwrPart.BT_BAND, PwrPart.WAKE_RECORD, PwrPart.JOB_CHECK, PwrPart.WIFI_ROOMS_BG), r.parts.map { it.part })
        assertEquals(70.0, r.parts[0].mah!!, 0.1)
        assertEquals(PwrHow.STEP, r.parts[0].how)
        assertEquals(24.0, r.parts[1].mah!!, 0.1)
        assertEquals(PwrHow.TIME, r.parts[2].how)
        assertNull(r.parts[2].mah)
        assertEquals(2, r.parts[3].runs)
        assertEquals(3L, r.parts[4].count)
        assertEquals(94.0, r.totalMah!!, 0.2)
        assertEquals(60_000L, r.cpuOffMs)
        assertEquals(30_000L, r.cpuOnMs)
        assertEquals(1_500_000L, r.netBytes)
        assertEquals(10.0, r.frameMs!!, 0.01)
        assertEquals("Today", r.pages.first().first)
        assertEquals("µA", r.unit)
        assertEquals(PwrPart.GPS_TRAIL, r.top!!.part)
    }

    @Test fun theWindowCutsOnTimeAtItsEdges() {
        val ev = listOf(PwrEvent(t0, PwrEv.ON, PwrPart.FGS_TRAIL), PwrEvent(t0 + 30 * h, PwrEv.OFF, PwrPart.FGS_TRAIL))
        val r = PowerMath.report(ev, t0 + 30 * h)
        assertEquals(24 * h, r.parts.single().onMs)
    }

    @Test fun theBatteryFallsPerHourByScreenState() {
        val ev = listOf(
            PwrEvent(t0, PwrEv.READ, "job", r = dark(null, pct = 80)),
            PwrEvent(t0 + 2 * h, PwrEv.READ, "job", r = dark(null, pct = 76)),
            PwrEvent(t0 + 2 * h + 1, PwrEv.SCREEN, n = 1, r = PwrRead(null, null, 76, false, true)),
            PwrEvent(t0 + 3 * h, PwrEv.READ, "x", r = PwrRead(null, null, 64, false, true)),
        )
        val b = PowerMath.batt(ev, t0, t0 + 4 * h, PowerMath.screen(ev))
        assertEquals(2.0, b.offPctH!!, 0.01)
        assertEquals(12.0, b.onPctH!!, 0.1)
    }

    @Test fun theHourlyTableSplitsOnTimeByScreenState() {
        val ev = listOf(
            PwrEvent(t0, PwrEv.SCREEN, n = 0),
            PwrEvent(t0 + 30 * m, PwrEv.ON, PwrPart.WAKE_RECORD),
            PwrEvent(t0 + 75 * m, PwrEv.SCREEN, n = 1),
            PwrEvent(t0 + 90 * m, PwrEv.OFF, PwrPart.WAKE_RECORD),
        )
        val hr = PowerMath.hourly(ev, t0, t0 + 2 * h).filter { it.part == PwrPart.WAKE_RECORD }
        assertEquals(2, hr.size)
        assertEquals(30 * m, hr[0].offMs); assertEquals(0L, hr[0].onMs)
        assertEquals(15 * m, hr[1].offMs); assertEquals(15 * m, hr[1].onMs)
    }

    @Test fun theShareCarriesThePageAndTheLogWithoutAnyPlace() {
        val ev = step(PwrPart.GPS_TRAIL, true, t0 + h, -150_000, -185_000) + PwrEvent(t0 + 2 * h, PwrEv.OFF, PwrPart.GPS_TRAIL, r = dark(-185_000))
        val r = PowerMath.report(ev, t0 + 3 * h)
        val txt = PwrWords.text(r, 353, "OPPO X, Android 15, Air Live 5.1.2", ZoneOffset.UTC)
        assertTrue(txt.contains("Android's figure: 353 mAh"))
        assertTrue(txt.contains("1. Trail GPS while you move: 35 mAh"))
        val csv = PwrWords.csv(ev, t0, t0 + 3 * h, ZoneOffset.UTC)
        assertTrue(csv.startsWith("hour,part,on_ms_screen_off"))
        assertTrue(csv.contains("time,event,part"))
        assertFalse(csv.contains("lat"))
        assertNotNull(PwrWords.blockLine(r))
        assertTrue(PwrWords.blockLine(r)!!.contains("35 mAh measured"))
        assertNull(PwrWords.blockLine(null))
    }

    @Test fun deleteAllHistoryRemovesThePowerLog() {
        val root = java.nio.file.Files.createTempDirectory("pwr").toFile()
        val f = java.io.File(root, "powerlog.csv").apply { writeText("x\n") }
        AppFiles.wipeHistory(root, emptySet())
        assertFalse(f.exists())
        root.deleteRecursively()
    }

    @Test fun eachPartHasWordsAndAGroup() {
        assertEquals("Record service, started by Record by itself", PwrPart.label("${PwrPart.FGS_RECORD}/${PwrPart.WHY_SELF}"))
        assertEquals(PwrGroup.WAKE, PwrPart.group(PwrPart.WAKE_RECORD))
        assertEquals(PwrGroup.LOCATION, PwrPart.group(PwrPart.NETLOC_APP))
        assertEquals(PwrGroup.BLUETOOTH, PwrPart.group(PwrPart.SCAN_CROWD))
        assertTrue(PwrPart.outlivesProcess(PwrPart.LOC_STILL))
        assertFalse(PwrPart.outlivesProcess(PwrPart.GPS_TRAIL))
    }

    // ------------------------------------------------------------ the cuts

    @Test fun networkLocationRunsOnlyUntilGpsDeliversTwoFixesInARowAndAfter15sOfQuiet() {
        // no GPS fix yet, or only one
        assertTrue(LocPlan.wantNetwork(gps = true, lastGpsAt = 0L, prevGpsAt = 0L, now = 50_000L))
        assertTrue(LocPlan.wantNetwork(true, 40_000L, 0L, 50_000L))
        // two fixes a second apart, the newest 10 s ago: off
        assertFalse(LocPlan.wantNetwork(true, 40_000L, 39_000L, 50_000L))
        // a stray fix 20 s after the one before: stays on (no off and on again)
        assertTrue(LocPlan.wantNetwork(true, 40_000L, 20_000L, 41_000L))
        // GPS quiet for 15 s: back on
        assertTrue(LocPlan.wantNetwork(true, 35_000L, 34_000L, 50_000L))
        // GPS off on the phone: network location is the only one
        assertTrue(LocPlan.wantNetwork(false, 49_000L, 48_000L, 50_000L))
    }

    @Test fun bedMotionIsBatchedOnlyByAnAccelerometerWhoseQueueHoldsAMinute() {
        assertTrue(BedBatch.fits(300))
        assertTrue(BedBatch.fits(3_000))
        assertFalse(BedBatch.fits(299))
        assertFalse(BedBatch.fits(0))
    }

    @Test fun roomsAskAWifiScanOnlyAfterThePhoneMovedAndNeverUnder15PercentOffTheCharger() {
        val last = CounterSample(t0, 5_000, 3)
        assertFalse(RoomsScanPlan.ask(last, CounterSample(t0 + 15 * m, 5_010, 3), 80, false))
        assertTrue(RoomsScanPlan.ask(last, CounterSample(t0 + 15 * m, 5_020, 3), 80, false))
        assertTrue(RoomsScanPlan.ask(last, CounterSample(t0 + 15 * m, 40, 4), 80, false)) // a restart
        assertTrue(RoomsScanPlan.ask(null, CounterSample(t0, 5_000, 3), 80, false))
        assertTrue(RoomsScanPlan.ask(last, null, 80, false)) // no step counter: as before
        assertFalse(RoomsScanPlan.ask(last, CounterSample(t0 + 15 * m, 9_000, 3), 14, false))
        assertTrue(RoomsScanPlan.ask(last, CounterSample(t0 + 15 * m, 9_000, 3), 14, true))
    }

    @Test fun theRecordingNotificationIsPostedOnceAMinuteWithNoAirLiveScreenAndEverySecondOnIt() {
        // 5.1.3: at most once a minute with no Air Live screen open (was every 30 s with the screen off)
        assertTrue(RecordPlan.noteDue(dark = false, sinceLastMs = 1_000))
        assertFalse(RecordPlan.noteDue(dark = true, sinceLastMs = 59_000))
        assertTrue(RecordPlan.noteDue(dark = true, sinceLastMs = 60_000))
    }

    @Test fun theRecordServiceSaysWhatHoldsIt() {
        assertEquals(PwrPart.WHY_SELF, RecordPlan.why(recording = true, byItself = true, labTest = false, bed = true))
        assertEquals(PwrPart.WHY_YOU, RecordPlan.why(true, false, false, false))
        assertEquals(PwrPart.WHY_TEST, RecordPlan.why(false, false, true, true))
        assertEquals(PwrPart.WHY_BED, RecordPlan.why(false, false, false, true))
        assertEquals(PwrPart.WHY_HOLD, RecordPlan.why(false, false, false, false))
        // bed motion batched by a wake-up accelerometer: no CPU lock for it
        assertFalse(RecordPlan.needsCpu(recording = false, labTest = false, bedMotion = false))
    }

    @Test fun theTrailsFixesComeAMinuteAtATimeWithTheScreenOffOnAndroid12Up() {
        assertEquals(60_000L, TrailMath.batchMs(screenOn = false, sdk = 31))
        assertEquals(0L, TrailMath.batchMs(screenOn = true, sdk = 34))
        assertEquals(0L, TrailMath.batchMs(screenOn = false, sdk = 30))
        // each fix keeps its own time; a missing or far-off one takes the arrival time
        assertEquals(t0 - 50 * s, TrailMath.fixTime(t0 - 50 * s, t0))
        assertEquals(t0, TrailMath.fixTime(0, t0))
        assertEquals(t0, TrailMath.fixTime(t0 - 2 * h, t0))
    }

    @Test fun aSensorReadingsOwnTimeIsItsBootTimeOnTheWallClock() {
        assertEquals(1_000_000L - 45_000L, SensorTime.wall(ts = 55_000_000_000L, nowMs = 1_000_000L, nowNanos = 100_000_000_000L))
        assertEquals(1_000_000L, SensorTime.wall(0L, 1_000_000L, 100_000_000_000L))
    }
}

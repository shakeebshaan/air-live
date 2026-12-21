package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.1.3 (Heat.kt): the low-power location plan, the heat and battery guards and the 1 % an hour budget. */
class HeatTest {
    private val t0 = 1_797_300_000_000L
    private val h = PowerBudget.HOUR_MS

    @Test fun androidsThermalStatusMapsToOkLowerAndStop() {
        assertEquals(HeatStep.OK, HeatRule.of(0))
        assertEquals(HeatStep.OK, HeatRule.of(1))
        assertEquals(HeatStep.LOWER, HeatRule.of(HeatRule.MODERATE))
        assertEquals(HeatStep.STOP, HeatRule.of(HeatRule.SEVERE))
        assertEquals(HeatStep.STOP, HeatRule.of(6))
        assertEquals("hot", HeatRule.words(3))
    }

    @Test fun gpsOnceASecondOnlyWithAnAirLiveScreenOpenElseEvery10sInBatches() {
        assertEquals(LocMode.FULL, LowPower.mode(appOnScreen = true, test = false, heat = HeatStep.OK, stepped = false))
        assertEquals(LocMode.LOW, LowPower.mode(false, false, HeatStep.OK, false))
        // an hour over the budget or a warm phone: the lowest, on screen too
        assertEquals(LocMode.LOWEST, LowPower.mode(false, false, HeatStep.OK, true))
        assertEquals(LocMode.LOWEST, LowPower.mode(true, false, HeatStep.LOWER, false))
        assertEquals(LocMode.LOWEST, LowPower.mode(true, false, HeatStep.OK, true))
        // a heart test that measures distance by GPS keeps its second-by-second fixes (minutes long, started by you), unless hot
        assertEquals(LocMode.FULL, LowPower.mode(false, true, HeatStep.LOWER, true))
        assertEquals(LocMode.LOWEST, LowPower.mode(false, true, HeatStep.STOP, false))
    }

    @Test fun noOneHertzGpsAndNoNetworkLocationOffScreen() {
        assertEquals(1_000L, LocMode.FULL.everyMs)
        for (m in listOf(LocMode.LOW, LocMode.LOWEST)) {
            assertTrue(m.everyMs >= 10_000L)
            // handed over every 2 minutes at most (the trail's 5-minute and Auto record's 3-minute stop rules see each
            // move in time), and no distance filter (Android 11 and older would hand over nothing while still)
            assertEquals(120_000L, m.batchMs)
            assertEquals(0f, m.minM)
            assertTrue(m.batchMs + m.everyMs < AutoRecRule.STILL_MS)
            assertFalse(m.network)
        }
        assertTrue(LocMode.FULL.network)
        assertEquals(PwrPart.GPS_LOW, LocMode.LOW.key)
        assertTrue(LowPower.resolution(LocMode.LOW).contains("every 10 s"))
    }

    @Test fun theTrailKeepsItsOwnPaceOnlyOnScreen() {
        assertNull(LowPower.trail(true, Doing.BIKE, HeatStep.OK, false))
        assertEquals(LocMode.LOW, LowPower.trail(false, Doing.BIKE, HeatStep.OK, false))
        assertEquals(LocMode.LOWEST, LowPower.trail(true, Doing.WALK, HeatStep.LOWER, false))
        assertEquals(LocMode.LOWEST, LowPower.trail(false, Doing.WALK, HeatStep.OK, true))
    }

    @Test fun aBatchedFixKeepsItsOwnTime() {
        val now = t0
        assertEquals(now - 115_000L, LowPower.fixTime(now - 115_000L, now, LocMode.LOW))
        assertEquals(now - 200_000L, LowPower.fixTime(now - 200_000L, now, LocMode.LOWEST))
        // too old for the mode: the oldest believable time (the route keeps its order); in the future: now; none: when it came
        assertEquals(now - 190_000L, LowPower.fixTime(now - 20 * 60_000L, now, LocMode.LOW))
        assertEquals(now, LowPower.fixTime(now + 120_000L, now, LocMode.LOW))
        assertEquals(now, LowPower.fixTime(0L, now, LocMode.FULL))
        assertEquals(now - 5_000L, LowPower.fixTime(now - 5_000L, now, LocMode.FULL))
    }

    @Test fun aRecordingNoLongerHoldsTheCpuAwake() {
        assertFalse(CpuRule.needs(labTest = false, bedUnbatched = false))
        assertTrue(CpuRule.needs(labTest = true, bedUnbatched = false))
        assertTrue(CpuRule.needs(labTest = false, bedUnbatched = true))
        assertTrue(CpuRule.rowDue(1_000L))
        assertFalse(CpuRule.rowDue(400L))
    }

    @Test fun under20PercentOffTheChargerOrBatterySaverRestsAutoRecord() {
        assertEquals(BatteryGuard.LOW_WORDS, BatteryGuard.why(19, charging = false, saver = false))
        assertNull(BatteryGuard.why(19, charging = true, saver = false))
        assertNull(BatteryGuard.why(20, charging = false, saver = false))
        assertNull(BatteryGuard.why(null, charging = false, saver = false))
        assertEquals(BatteryGuard.SAVER, BatteryGuard.why(80, charging = true, saver = true))
        assertEquals(20, AutoRecRule.LOW_BATTERY)
    }

    private val env = AutoRecEnv(t0, today = "2026-12-15")
    private fun walk(t: Long) = DoingMark(t, Doing.WALK, 'g')

    @Test fun theBatteryGuardHoldsForTheRestOfTheDay() {
        val low = AutoRecMachine.mark(AutoRecState(), walk(t0), env.copy(battery = 15))
        assertNull(low.start)
        assertEquals(NoStart.BATTERY, low.why)
        assertEquals(BatteryGuard.LOW_WORDS, low.st.restOn("2026-12-15"))
        // charged back up the same day: still resting
        val later = AutoRecMachine.mark(low.st, walk(t0 + 3_600_000L), env.copy(now = t0 + 3_600_000L, battery = 80, charging = true))
        assertNull(later.start)
        assertEquals(NoStart.BATTERY, later.why)
        // the next day it starts again
        val next = AutoRecMachine.mark(later.st, walk(t0 + 86_400_000L), env.copy(now = t0 + 86_400_000L, battery = 80, today = "2026-12-16"))
        assertEquals(Doing.WALK, next.start)
        // battery saver rests it too, with its own words
        val saver = AutoRecMachine.mark(AutoRecState(), walk(t0), env.copy(battery = 90, saver = true))
        assertEquals(BatteryGuard.SAVER, saver.st.restOn("2026-12-15"))
        // a hot phone: nothing starts, and nothing is kept for the day
        val hot = AutoRecMachine.mark(AutoRecState(), walk(t0), env.copy(battery = 90, hot = true))
        assertEquals(NoStart.HOT, hot.why)
        assertNull(hot.st.restOn("2026-12-15"))
        // Record by itself off: battery saver that morning keeps no rest (turned on later that day, it is not "paused")
        val off = AutoRecMachine.mark(AutoRecState(), walk(t0), env.copy(on = false, battery = 90, saver = true))
        assertNull(off.st.restOn("2026-12-15"))
    }

    @Test fun theRestIsKeptInTheStateLineAndOldLinesStillRead() {
        val st = AutoRecState(auto = null, kept = listOf(1L, 2L), rest = "2026-12-15|" + BatteryGuard.LOW_WORDS)
        val back = AutoRecState.parse(st.line())
        assertEquals(BatteryGuard.LOW_WORDS, back.restOn("2026-12-15"))
        assertNull(back.restOn("2026-12-16"))
        assertEquals(listOf(1L, 2L), back.kept)
        // a 5.1.2 line (7 fields) reads with no rest
        assertNull(AutoRecState.parse(",,,,0,1;2,").rest)
    }

    @Test fun theAutoRecordBlockSaysWhyItRests() {
        val ok = RecFacts()
        val rest = AutoRecBlock.of(true, false, true, null, ok, false, rest = BatteryGuard.LOW_WORDS)
        assertEquals(ArState.BLOCKED, rest.state)
        assertTrue(rest.reason!!.startsWith("Paused for today: the battery fell under 20\u202F%"))
        val hot = AutoRecBlock.of(true, false, true, null, ok, false, hot = true)
        assertTrue(hot.reason!!.startsWith("Paused while the phone is hot"))
        // a recording running shows as recording, rest or not
        assertEquals(ArState.RECORDING, AutoRecBlock.of(true, true, true, null, ok, false, rest = BatteryGuard.SAVER).state)
        val u = AutoRecUi(rest = BatteryGuard.SAVER)
        assertTrue(AutoRecWords.sub(true, null, u).startsWith("Paused for today: battery saver is on"))
        assertTrue(AutoRecWords.sub(true, null, AutoRecUi(hot = true)).startsWith("Paused while the phone is hot"))
    }

    @Test fun theBatterysCapacityFromItsChargeCounter() {
        assertEquals(5_000, PowerBudget.capacity(2_500_000L, 50))
        assertNull(PowerBudget.capacity(null, 50))
        assertNull(PowerBudget.capacity(2_500_000L, 5))
        assertNull(PowerBudget.capacity(100_000L, 100))
        assertEquals(50.0, PowerBudget.budgetMah(null), 1e-9)
        assertEquals(45.0, PowerBudget.budgetMah(4_500), 1e-9)
    }

    private fun on(t: Long, p: String) = PwrEvent(t, PwrEv.ON, p)
    private fun off(t: Long, p: String) = PwrEvent(t, PwrEv.OFF, p)

    @Test fun anHourIsEachPartsScreenOffTimeTimesItsMaPlusTheCpu() {
        // a 5.1.2 recording by itself for an hour, screen off: GPS once a second, network location, the CPU lock
        val ev = listOf(
            PwrEvent(t0, PwrEv.PROC), on(t0, PwrPart.GPS_APP), on(t0, PwrPart.NETLOC_APP), on(t0, PwrPart.WAKE_RECORD),
            on(t0, PwrPart.FGS_RECORD + "/self"), PwrEvent(t0, PwrEv.CPU, n = 0), PwrEvent(t0 + h, PwrEv.CPU, n = 180_000),
            off(t0 + h, PwrPart.GPS_APP), off(t0 + h, PwrPart.NETLOC_APP), off(t0 + h, PwrPart.WAKE_RECORD),
        )
        val x = PowerBudget.span(ev, t0, t0 + h, 5_000)
        // 30 + 15 + 15 mA for the hour, plus 180 s of CPU at 120 mA (6 mAh) = 66 mAh = 1.3 %
        assertEquals(66.0, x.mah, 0.01)
        assertEquals(1.32, x.pct, 0.001)
        assertTrue(x.over)
        assertTrue(x.typical)
        assertEquals(PwrPart.GPS_APP, x.top)
        // 5.1.3 for the same walk: GPS every 10 s in batches, no network location, no CPU lock, a tenth of the CPU
        val ev2 = listOf(
            PwrEvent(t0, PwrEv.PROC), on(t0, PwrPart.GPS_LOW), on(t0, PwrPart.FGS_RECORD + "/self"),
            PwrEvent(t0, PwrEv.CPU, n = 0), PwrEvent(t0 + h, PwrEv.CPU, n = 18_000), off(t0 + h, PwrPart.GPS_LOW),
        )
        val y = PowerBudget.span(ev2, t0, t0 + h, 5_000)
        assertEquals(10.6, y.mah, 0.01)
        assertFalse(y.over)
    }

    @Test fun timeWithTheScreenOnIsShownNotCounted() {
        val ev = listOf(
            PwrEvent(t0, PwrEv.PROC), on(t0, PwrPart.GPS_APP),
            PwrEvent(t0 + h / 2, PwrEv.SCREEN, n = 1), off(t0 + h, PwrPart.GPS_APP),
        )
        val x = PowerBudget.span(ev, t0, t0 + h, 5_000)
        assertEquals(15.0, x.mah, 0.01)
        assertEquals(h / 2, x.screenMs)
    }

    @Test fun theHoursOfADayAndTheStepDownWithItsHold() {
        val ev = listOf(PwrEvent(t0, PwrEv.PROC), on(t0, PwrPart.GPS_APP), off(t0 + 2 * h, PwrPart.GPS_APP))
        val hours = PowerBudget.hours(ev, t0, t0 + 3 * h, null)
        assertEquals(3, hours.size)
        assertEquals(60.0, hours.sumOf { it.mah }, 0.01)
        // a day back from inside an hour: 23 whole hours and the one now (the page says "of 24")
        val day = PowerBudget.hours(ev, t0 + h / 3 - 24 * h, t0 + h / 3, null)
        assertEquals(24, day.size)
        assertEquals(t0 - 23 * h, day.first().from)
        assertEquals(t0 + h / 3, day.last().to)
        // on the phone's clock hours: India (UTC+5:30) starts its bars at a whole hour there, not at hh:30
        val ist = java.time.ZoneId.of("Asia/Kolkata")
        val inIndia = PowerBudget.hours(ev, t0 - 24 * h, t0, null, ist)
        assertEquals(24, inIndia.size)
        assertEquals(0, java.time.Instant.ofEpochMilli(inIndia[1].from).atZone(ist).minute)
        fun hr(pct: Double, len: Long = h) = PwrHour(t0, t0 + len, pct * 50, pct, null, 0.0, 0L, 0L, false)
        assertTrue(PowerBudget.stepped(false, hr(1.2)))
        assertFalse(PowerBudget.stepped(false, hr(0.9)))
        // stepped down stays until an hour is back under 0.7 %
        assertTrue(PowerBudget.stepped(true, hr(0.8)))
        assertFalse(PowerBudget.stepped(true, hr(0.6)))
        // a log under half an hour (Air Live just started) is not judged
        assertTrue(PowerBudget.stepped(true, hr(0.1, len = h / 4)))
        assertFalse(PowerBudget.stepped(false, hr(3.0, len = h / 4)))
        assertTrue(PowerBudget.line(hr(1.2)).startsWith("1.2 %"))
    }

    @Test fun theGuardsNowLine() {
        assertTrue(GuardWords.now(HeatUi(), AutoRecUi()).startsWith("Within the budget"))
        assertTrue(GuardWords.now(HeatUi(stepped = true), AutoRecUi()).startsWith("Stepped down"))
        assertTrue(GuardWords.now(HeatUi(status = 2), AutoRecUi()).startsWith("Phone warm"))
        val both = GuardWords.now(HeatUi(status = 3), AutoRecUi(rest = BatteryGuard.SAVER))
        assertTrue(both.startsWith("Phone hot") && both.contains("Auto record paused for today: battery saver is on"))
    }

    @Test fun theNewPartsHaveWordsAndGroups() {
        for (p in listOf(PwrPart.GPS_LOW, PwrPart.GPS_LOWEST, PwrPart.TRAIL_LOW, PwrPart.TRAIL_LOWEST)) {
            assertEquals(PwrGroup.LOCATION, PwrPart.group(p))
            assertFalse(PwrPart.label(p) == p)
        }
        for (p in listOf(PwrPart.GUARD_BUDGET, PwrPart.GUARD_WARM, PwrPart.GUARD_HOT)) {
            assertEquals(PwrGroup.GUARDS, PwrPart.group(p))
            assertEquals(0.0, PwrTypical.ma(p), 0.0)
        }
        assertTrue(PwrTypical.ma(PwrPart.GPS_LOW) < PwrTypical.ma(PwrPart.GPS_APP) / 2)
    }
}

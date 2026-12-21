package app.small.airlive

import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * 5.1.3 renders (made-up data only, the pinned 19:30 sample clock): Settings > Battery use with the 1 % an hour budget (24
 * hourly bars; one red hour, a 5.1.2 walk recorded by itself with GPS once a second, network location and the CPU lock;
 * a 5.1.3 walk in low power after it), and the AUTO RECORD block paused for today by the battery guard and paused while
 * the phone is hot. CLEAR light, CLEAR dark, REDLINE.
 */
internal object HeatSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate = LocalDate.now(sampleClock)
    private fun t(h: Int, m: Int, s: Int = 0) = today.atTime(h, m, s).atZone(zone).toInstant().toEpochMilli()
    private val self = "${PwrPart.FGS_RECORD}/${PwrPart.WHY_SELF}"

    /** The 5.1.2 part 2 sample day, plus a 5.1.2-style walk by itself 10:00 to 11:00 and a 5.1.3 one 16:00 to 16:50. */
    val log: List<PwrEvent> = PwrSamples.log + listOf(
        PwrEvent(t(10, 0), PwrEv.ON, self), PwrEvent(t(10, 0, 1), PwrEv.ON, PwrPart.WAKE_RECORD),
        PwrEvent(t(10, 0, 2), PwrEv.ON, PwrPart.GPS_APP), PwrEvent(t(10, 0, 3), PwrEv.ON, PwrPart.NETLOC_APP),
        PwrEvent(t(10, 59, 57), PwrEv.OFF, PwrPart.NETLOC_APP), PwrEvent(t(10, 59, 58), PwrEv.OFF, PwrPart.GPS_APP),
        PwrEvent(t(10, 59, 59), PwrEv.OFF, PwrPart.WAKE_RECORD), PwrEvent(t(11, 0), PwrEv.OFF, self),
        PwrEvent(t(16, 0), PwrEv.ON, self), PwrEvent(t(16, 0, 2), PwrEv.ON, PwrPart.GPS_LOW),
        PwrEvent(t(16, 50), PwrEv.OFF, PwrPart.GPS_LOW), PwrEvent(t(16, 50, 1), PwrEv.OFF, self),
    ).sortedBy { it.t }

    private val now = sampleClock.millis()

    val day: UiState by lazy {
        val u = PwrUi(PowerMath.report(log, now), 353, t(19, 10), PowerBudget.hours(log, now - PowerMath.DAY_MS, now, null), null)
        CS.ui.let { it.copy(out = it.out.copy(power = u)) }
    }

    /** The block paused for the rest of today by the battery guard (18 %, not charging). */
    val restBattery: UiState by lazy { ArSamples.waiting.let { it.copy(out = it.out.copy(autoRec = it.out.autoRec.copy(battery = 18, rest = BatteryGuard.LOW_WORDS))) } }

    /** The block paused while Android says the phone is hot. */
    val hot: UiState by lazy {
        ArSamples.waiting.let { it.copy(out = it.out.copy(autoRec = it.out.autoRec.copy(hot = true), heat = HeatUi(status = HeatRule.SEVERE))) }
    }
}

class HeatShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun batteryUseWithTheBudget() {
        paparazzi.both(HeatSamples.day, tab = 4, stack = listOf(BATTERY_USE_ROUTE))
        paparazzi.redShot("redline", HeatSamples.day, tab = 4, stack = listOf(BATTERY_USE_ROUTE))
    }

    @Test fun autoRecordPausedForTheBattery() = paparazzi.threeLooks(HeatSamples.restBattery, "Activity") { AutoRecordBlock(it) }

    @Test fun autoRecordPausedForHeat() = paparazzi.threeLooks(HeatSamples.hot, "Activity") { AutoRecordBlock(it) }
}

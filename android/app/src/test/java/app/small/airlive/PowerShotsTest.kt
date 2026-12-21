package app.small.airlive

import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/*
 * 5.1.2 part 2 "Battery use" renders (made-up log only, the pinned 19:30 sample clock): Settings > Battery use with a day of
 * parts (the trail's GPS and a walk recorded by itself measured at their starts and stops, the CPU lock and the 15-minute
 * check time only), CPU, network, the battery's fall and the screens, Android's figure typed in; the page before anything was
 * logged; and the AUTO RECORD block with its battery line. CLEAR light, CLEAR dark, REDLINE.
 */
internal object PwrSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate = LocalDate.now(sampleClock)
    private fun t(h: Int, m: Int, s: Int = 0) = today.atTime(h, m, s).atZone(zone).toInstant().toEpochMilli()
    private fun dark(cur: Long?, uah: Long? = null, pct: Int = 60) = PwrRead(cur, uah, pct, plugged = false, screen = false)
    private fun lit(pct: Int) = PwrRead(-420_000, null, pct, plugged = false, screen = true)

    /** A made-up day: a commute walk recorded by itself, the trail, the band linked an hour, a night of still fixes. */
    val log: List<PwrEvent> = buildList {
        add(PwrEvent(t(0, 5), PwrEv.PROC, r = dark(-30_000, pct = 92)))
        add(PwrEvent(t(0, 5), PwrEv.ON, PwrPart.LOC_STILL, r = dark(-30_000, pct = 92)))
        for (i in 0 until 70) {
            val at = t(1, 0) + i * 15 * 60_000L
            add(PwrEvent(at, PwrEv.RUN, PwrPart.JOB_CHECK, 900))
            add(PwrEvent(at + 1, PwrEv.READ, "job", r = dark(-28_000, pct = (92 - i / 3).coerceAtLeast(20))))
        }
        // the trail: GPS 07:40 to 08:25, +34 mA measured
        add(PwrEvent(t(7, 40), PwrEv.ON, PwrPart.FGS_TRAIL, r = dark(-40_000, pct = 80)))
        add(PwrEvent(t(7, 40, 1), PwrEv.ON, PwrPart.GPS_TRAIL, r = dark(-40_000, pct = 80)))
        add(PwrEvent(t(7, 40, 31), PwrEv.READ, PwrPart.GPS_TRAIL, 1, r = dark(-74_000, pct = 80)))
        add(PwrEvent(t(8, 25), PwrEv.COUNT, PwrPart.FIX_TRAIL, 540))
        add(PwrEvent(t(8, 25), PwrEv.OFF, PwrPart.GPS_TRAIL, r = dark(-76_000, pct = 78)))
        add(PwrEvent(t(8, 25, 30), PwrEv.READ, PwrPart.GPS_TRAIL, 2, r = dark(-40_000, pct = 78)))
        add(PwrEvent(t(8, 26), PwrEv.OFF, PwrPart.FGS_TRAIL, r = dark(-40_000, pct = 78)))
        // a walk recorded by itself 13:05 to 13:50: the record service, the CPU lock, GPS (+31 mA), the band (+7 mA)
        add(PwrEvent(t(13, 5), PwrEv.ON, "${PwrPart.FGS_RECORD}/${PwrPart.WHY_SELF}", r = dark(-45_000, pct = 66)))
        add(PwrEvent(t(13, 5, 1), PwrEv.ON, PwrPart.WAKE_RECORD, r = dark(-45_000, pct = 66)))
        add(PwrEvent(t(13, 6), PwrEv.ON, PwrPart.GPS_APP, r = dark(-60_000, pct = 66)))
        add(PwrEvent(t(13, 6, 30), PwrEv.READ, PwrPart.GPS_APP, 1, r = dark(-91_000, pct = 66)))
        add(PwrEvent(t(13, 8), PwrEv.ON, PwrPart.BT_BAND, r = dark(-92_000, pct = 66)))
        add(PwrEvent(t(13, 8, 30), PwrEv.READ, PwrPart.BT_BAND, 1, r = dark(-99_000, pct = 66)))
        add(PwrEvent(t(13, 50), PwrEv.COUNT, PwrPart.BT_PACKETS, 2_520))
        add(PwrEvent(t(13, 50), PwrEv.OFF, PwrPart.GPS_APP, r = dark(-99_000, pct = 63)))
        add(PwrEvent(t(13, 50, 1), PwrEv.OFF, PwrPart.WAKE_RECORD, r = dark(-99_000, pct = 63)))
        add(PwrEvent(t(13, 50, 2), PwrEv.OFF, "${PwrPart.FGS_RECORD}/${PwrPart.WHY_SELF}", r = dark(-99_000, pct = 63)))
        add(PwrEvent(t(14, 10), PwrEv.OFF, PwrPart.BT_BAND, r = dark(-50_000, pct = 62)))
        add(PwrEvent(t(16, 0), PwrEv.COUNT, PwrPart.WIFI_ROOMS_BG, 3))
        // on screen 18:40 to 18:55
        add(PwrEvent(t(18, 40), PwrEv.SCREEN, n = 1, r = lit(30)))
        add(PwrEvent(t(18, 55), PwrEv.SCREEN, n = 0, r = dark(-30_000, pct = 27)))
        add(PwrEvent(t(18, 55), PwrEv.FRAMES, "", 41_000, 410_000_000))
        add(PwrEvent(t(18, 55), PwrEv.PAGE, "Today", 8 * 60_000L))
        add(PwrEvent(t(18, 55), PwrEv.PAGE, "Activity", 4 * 60_000L))
        add(PwrEvent(t(18, 55), PwrEv.PAGE, "Trails", 3 * 60_000L))
        // CPU and network
        add(PwrEvent(t(6, 0), PwrEv.CPU, "", 40_000, 2_000_000, dark(-28_000, pct = 82)))
        add(PwrEvent(t(14, 0), PwrEv.CPU, "", 260_000, 5_600_000, dark(-40_000, pct = 62)))
        add(PwrEvent(t(19, 0), PwrEv.CPU, "", 330_000, 9_100_000, dark(-28_000, pct = 26)))
    }

    private val now = sampleClock.millis()
    private val report: PwrReport = PowerMath.report(log, now)

    val day: UiState by lazy { CS.ui.let { it.copy(out = it.out.copy(power = PwrUi(report, 353, t(19, 10)))) } }
    val empty: UiState by lazy { CS.ui.let { it.copy(out = it.out.copy(power = PwrUi(PowerMath.report(emptyList(), now)))) } }
    val block: UiState by lazy { ArSamples.waiting.let { it.copy(out = it.out.copy(power = PwrUi(report))) } }
}

class PowerShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun batteryUse() {
        paparazzi.both(PwrSamples.day, tab = 4, stack = listOf(BATTERY_USE_ROUTE))
        paparazzi.redShot("redline", PwrSamples.day, tab = 4, stack = listOf(BATTERY_USE_ROUTE))
    }

    @Test fun batteryUseBeforeAnything() = paparazzi.both(PwrSamples.empty, tab = 4, stack = listOf(BATTERY_USE_ROUTE))

    @Test fun autoRecordBlockWithBatteryLine() = paparazzi.threeLooks(PwrSamples.block, "Activity") { AutoRecordBlock(it) }
}

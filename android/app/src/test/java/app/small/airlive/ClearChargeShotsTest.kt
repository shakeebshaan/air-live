package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * 4.14 W3 renders: the Band sheet's "Best time to charge" row (a plan; too few days) and its screen (both rates measured;
 * no charge rate yet; too few days; not worked out yet). Made-up rates and windows only.
 */
internal object ChargeSamples {
    private val now = Sample.now.toEpochMilli()

    val weekday = ChargeWindow(weekend = false, fromMin = 10 * 60, toMin = 10 * 60 + 40, days = 15, sleepDays = 0, workDays = 0, steps = 120)
    val weekend = ChargeWindow(weekend = true, fromMin = 14 * 60, toMin = 14 * 60 + 40, days = 6, sleepDays = 0, workDays = 1, steps = 310)
    val full = ChargePlan(
        days = 21, weekdays = 15, weekends = 6,
        drain = BattRate(1.25, 18, 96.0), charge = BattRate(48.0, 7, 3.5),
        minutes = 40, weekday = weekday, weekend = weekend, reads = 1420, drainHours = 96.0,
    )
    val noRate = full.copy(charge = null, minutes = null, reads = 610,
        weekday = weekday.copy(toMin = 11 * 60), weekend = weekend.copy(toMin = 15 * 60))
    val few = ChargePlan(days = 9, weekdays = 7, weekends = 2, drain = BattRate(1.3, 4, 7.5), charge = null,
        minutes = null, weekday = null, weekend = null, reads = 140, drainHours = 7.5)

    fun ui(plan: ChargePlan?, vararg p: Pair<String, String>): UiState = CS.ui.copy(
        out = CS.ui.out.copy(prefs = CS.ui.out.prefs + p.toMap(),
            charge = ChargeUi(ready = true, plan = plan, at = if (plan == null) 0L else now - 20 * 60_000L)))

    val screen = listOf("settings", X414.ROUTE + "charge")
}

class ClearChargeShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun bandSheetWithPlan() = paparazzi.both(ChargeSamples.ui(ChargeSamples.full), sheet = "band")
    @Test fun bandSheetTooFewDays() = paparazzi.both(ChargeSamples.ui(ChargeSamples.few), sheet = "band")

    @Test fun screenFullPlanReminderOn() = paparazzi.both(ChargeSamples.ui(ChargeSamples.full, ChargeKeys.REMIND to "1"), stack = ChargeSamples.screen)
    @Test fun screenNoChargeRateYet() = paparazzi.both(ChargeSamples.ui(ChargeSamples.noRate), stack = ChargeSamples.screen)
    @Test fun screenTooFewDays() = paparazzi.both(ChargeSamples.ui(ChargeSamples.few), stack = ChargeSamples.screen)
    @Test fun screenNotWorkedOutYet() = paparazzi.both(ChargeSamples.ui(null), stack = ChargeSamples.screen)
}

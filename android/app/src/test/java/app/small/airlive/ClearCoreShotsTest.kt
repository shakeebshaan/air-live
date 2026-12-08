package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/** 4.0 Setup: the overview, choose one by one, each guide step (its drawn frames), the Done tick, Not on yet, done. */
class ClearSetupShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    @Test fun overview() = paparazzi.both(SetupSamples.overview())
    @Test fun stepLocationAllTheTime() = paparazzi.both(SetupSamples.location)
    @Test fun stepBattery() = paparazzi.both(SetupSamples.battery)
    @Test fun stepUsageAccess() = paparazzi.both(SetupSamples.usage)
    /** Android 15, installed from a file: E before the step it blocked. */
    @Test fun stepRestrictedSettings() = paparazzi.both(SetupSamples.guide(GuideKind.RESTRICTED, SetupStep.RESTRICTED, setOf(SetupStep.DIALOGS, SetupStep.HEALTH), SetupSamples.afterDialogs.copy(sideloaded = true)))
    /** Android 13 without Health Connect: D first. */
    @Test fun stepGetHealthConnect() = paparazzi.both(SetupSamples.guide(GuideKind.HC_APP, SetupStep.HC_APP, emptySet(), SetupSamples.fresh.copy(sdk = 33, hc = HcApp.MISSING)))
    /** The battery step when the user had picked Restricted: App info frames. */
    @Test fun stepBatteryRestricted() = paparazzi.both(SetupSamples.guide(GuideKind.BATTERY, SetupStep.BATTERY, setOf(SetupStep.DIALOGS, SetupStep.HEALTH), SetupSamples.afterDialogs.copy(bgRestricted = true)))
    /** Back from Settings with it on: the tick for 800 ms. */
    @Test fun stepGranted() = paparazzi.both(SetupSamples.guide(GuideKind.USAGE, SetupStep.USAGE, setOf(SetupStep.DIALOGS, SetupStep.HEALTH), back = true))
    /** Back with it still off. */
    @Test fun stepNotOnYet() = paparazzi.both(SetupSamples.guide(GuideKind.LOCATION_ALWAYS, SetupStep.LOCATION_ALWAYS, setOf(SetupStep.DIALOGS, SetupStep.HEALTH), back = false))
    /** A card's Turn on for a permission Android will not ask again: one App info frame, no progress. */
    @Test fun turnOnBlocked() = paparazzi.both(SetupSamples.turnOn(GuideKind.APP_INFO, SetupSamples.afterDialogs, Perm.CALENDAR))
    @Test fun turnOnHealthConnect() = paparazzi.both(SetupSamples.turnOn(GuideKind.HC_PERMS, SetupSamples.afterDialogs, Perm.HEALTH))
    @Test fun done() = paparazzi.both(SetupSamples.done())
}

/** 4.0 Settings, Permissions, a number's history and its year grids, a past day. */
class ClearCoreShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    @Test fun settings() = paparazzi.both(stack = listOf("settings"))
    @Test fun permissions() = paparazzi.both(CS.ui.copy(setup = SetupUi(snap = SetupSamples.afterDialogs, seen = true)), stack = listOf("settings", "permissions"))
    @Test fun body() = paparazzi.both(CS.ui.copy(age = 35), stack = listOf("settings", "settings-body"))
    @Test fun alertsList() = paparazzi.both(stack = listOf("settings", "settings-alerts"))
    @Test fun privacy() = paparazzi.both(stack = listOf("settings", "settings-privacy"))
    /** The number detail pattern (4.6) on the resting heart rate, 30 days. */
    @Test fun numberRest() = paparazzi.both(CS.hist("rest"), stack = listOf("number:rest"))
    /** A count as bars with its goal line. */
    @Test fun numberSteps() = paparazzi.both(CS.hist("steps"), stack = listOf("number:steps"))
    /** A score with its parts (the (i) sheet reads them). */
    @Test fun numberReadiness() = paparazzi.both(CS.hist("readiness", inputsAt = Sample34.today), stack = listOf("number:readiness"))
    @Test fun years() = paparazzi.both(CS.hist("rest"), stack = listOf("years:rest"))
    /** Past-day mode: the banner on a number. */
    @Test fun pastDay() = paparazzi.both(CS.hist("rest", viewDay = Sample34.today.minusDays(9)), stack = listOf("number:rest"))
}

/** The Band sheet and the (i) sheet over Today, at phone height. */
class ClearSheetShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi()

    @Test fun bandSheet() = paparazzi.both(sheet = "band")
    @Test fun infoSheet() = paparazzi.both(info = InfoText(
        "How hard your heart is working: 0 % at rest, 100 % at your maximum.",
        "(now − resting) ÷ (maximum − resting). Today: (138 − 58) ÷ (185 − 58) = 63 %. Maximum = 220 − your age (35).",
        "Heart rate: your band, live. The percent and the zones: worked out by Air Live.",
        "Live numbers only work while the band is connected.",
    ))
}

/** Large text: the setup overview at font scale 2.0 (the tab and detail ones are in each tab's tests). */
class ClearBigTextShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun setupOverview() = paparazzi.both(SetupSamples.overview())
    @Test fun numberRest() = paparazzi.both(CS.hist("rest"), stack = listOf("number:rest"))
    @Test fun settings() = paparazzi.both(stack = listOf("settings"))
}

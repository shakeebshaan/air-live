package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.3 hub renders: Settings > Outside the app as a whole page (every part's section), off and with switches on. */
class ClearOutsideShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val route = listOf("settings", "settings-outside")

    @Test fun allOff() = paparazzi.both(stack = route)

    @Test fun someOn() = paparazzi.both(
        CS.ui.copy(out = OutUi(prefs = mapOf("h7.on" to "1", "h18.on" to "1", "h4.on" to "1", "h3.style" to "clock"))),
        stack = route,
    )

    @Test fun settingsHome() = paparazzi.both(stack = listOf("settings"))
}

/** 4.3 hub renders at 200 % text. */
class ClearOutsideLargeShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun allOff() = paparazzi.clearShot("light", false, CS.ui, 0, listOf("settings", "settings-outside"))
}

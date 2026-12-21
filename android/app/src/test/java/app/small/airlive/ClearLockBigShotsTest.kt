package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.14 fork E at 200 % text: the lock and demo sections, the lock's screen, the cover, the demo screen and Today in demo mode. */
class ClearLockBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun privacyBigText() = paparazzi.both(LockShots.shots, stack = listOf("settings", "settings-privacy"))
    @Test fun lockScreenBigText() = paparazzi.both(LockShots.on, stack = listOf("settings", X414.ROUTE + "lock"))
    @Test fun coverBigText() { paparazzi.coverShot("light", LockShots.refused, false); paparazzi.coverShot("dark", LockShots.refused, true) }
    @Test fun demoScreenBigText() = paparazzi.demoBoth(DemoShots.ui(), stack = listOf("settings", X414.ROUTE + "demo"))
    @Test fun todayDemoBigText() = paparazzi.demoShot("light", DemoShots.ui(), false)
}

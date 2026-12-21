package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/**
 * 5.2 row 11 (B8, Z1 over every store): the whole History encrypted screen (fourteen groups, then "Left plain, and why"
 * and the speed) on a taller page, in CLEAR light, CLEAR dark and REDLINE; REDLINE also half way and the privacy section.
 * Made-up counts and times only (SafeSamples).
 */
class ClearSafeB8ShotsTest {
    @get:Rule val paparazzi: Paparazzi = Paparazzi(deviceConfig = clearDevice(tall = true).copy(screenHeight = 7_400), useDeviceResolution = true)

    @Test fun safeOnWhole() = paparazzi.both(SafeSamples.on, stack = SafeSamples.safe)
    @Test fun safeOnRedline() = paparazzi.redShot("redline", SafeSamples.on, stack = SafeSamples.safe)
    @Test fun safeEncryptingRedline() = paparazzi.redShot("redline", SafeSamples.encrypting, stack = SafeSamples.safe)
    @Test fun privacyOnRedline() = paparazzi.redShot("redline", SafeSamples.on, stack = SafeSamples.privacy)
}

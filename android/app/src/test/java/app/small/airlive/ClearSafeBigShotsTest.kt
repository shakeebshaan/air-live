package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.14 fork A at 200 % text: the Z1 section on and after a lost key, the "x414:safe" screen, Make a backup file and a restore's result. */
class ClearSafeBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun sectionOnBigText() = paparazzi.afterAlone(SafeSamples.on, "Privacy and licences") { SafeSettings(it) }
    @Test fun sectionLostKeyBigText() = paparazzi.afterAlone(SafeSamples.lost, "Privacy and licences") { SafeSettings(it) }
    @Test fun safeOnBigText() = paparazzi.both(SafeSamples.on, stack = SafeSamples.safe)
    @Test fun backupSectionBigText() = paparazzi.afterAlone(SafeSamples.data, "Band and data") { BackupSection(it) }
    @Test fun makeBeforeBigText() = paparazzi.both(SafeSamples.makeBefore, stack = SafeSamples.backup)
    @Test fun restoreDoneBigText() = paparazzi.both(SafeSamples.restoreDone, stack = SafeSamples.restore)
}

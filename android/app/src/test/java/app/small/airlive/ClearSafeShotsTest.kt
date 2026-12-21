package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * 4.14 fork A renders: Z1 history encrypted (Settings > Privacy and licences with the switch off, encrypting, on and after a
 * lost key; the "x414:safe" screen in each of those) and W4 the backup file (Settings > Band and data's section; Make a backup
 * file before, running and made; Restore from a file before, picked, running, a wrong password and its result); light and dark.
 * Made-up counts and times only.
 */
internal object SafeSamples {
    private val at: Long = Sample.now.toEpochMilli() - 5 * 3_600_000L

    private fun groups(sealed: (Int) -> Int): List<SafeGroup> {
        val made = listOf(
            1 to 98_304L, 412 to 1_265_000L, 380 to 612_000L, 64 to 4_812_000L, 61 to 520_000L, 1 to 6_200L, 1 to 41_000L,
            3 to 182_000L, 36 to 2_940_000L, 183 to 3_120_000L, 1 to 12_400L, 6 to 846_000L, 11 to 262_000L, 214 to 1_610_000L,
        )
        return SafeInventory.GROUPS.mapIndexed { i, (id, name) -> SafeGroup(id, name, made[i].first, sealed(made[i].first).coerceAtMost(made[i].first), made[i].second) }
    }

    val plainGroups = groups { 0 }
    val halfGroups = groups { n -> if (n > 100) n / 2 else n }
    val sealedGroups = groups { it }

    fun ui(safe: SafeUi, on: Boolean = false): UiState =
        CS.ui.copy(out = CS.ui.out.copy(safe = safe, prefs = CS.ui.out.prefs + (if (on) mapOf(SafeText.KEY_ON to "1") else emptyMap())))

    val off: UiState get() = ui(SafeUi(ready = true, groups = plainGroups))
    val encrypting: UiState get() = ui(SafeUi(
        ready = true, phase = Z1Phase.ENCRYPTING, where = "StrongBox", whereWhy = "A 64 KB test there took 38 ms.", done = 524, total = 920,
        groups = halfGroups,
    ), on = true)
    val on: UiState get() = ui(SafeUi(
        ready = true, phase = Z1Phase.ON, where = "TEE",
        whereWhy = "This phone has StrongBox, but a 64 KB test there took 840 ms: too slow for every read, so the key is in the TEE.",
        groups = sealedGroups, speed = SafeSpeed(30, 152, 3_400_000, 46.2, 7.9, at),
    ), on = true)
    val lost: UiState get() = ui(SafeUi(
        ready = true, phase = Z1Phase.LOST,
        lost = LostKey("The key in this phone's secure hardware is gone. Some phones drop app keys when the screen lock is reset or removed.", 917, 7_350_000, at),
        groups = groups { 0 }.map { it.copy(files = minOf(it.files, 2), bytes = minOf(it.bytes, 9_000)) },
    ))

    val made = BackupMade(at, 4_404_019, 1_288, 412)
    val restored = Restored(at, 297, 115, 1_020, 14, 6, 9, 41, 37, 0)

    val makeBefore: UiState get() = ui(SafeUi(ready = true))
    val makeRunning: UiState get() = ui(SafeUi(ready = true, busy = "Making the backup file", busyBytes = 2_621_440))
    val makeDone: UiState get() = ui(SafeUi(ready = true, made = made))
    val restorePicked: UiState get() = ui(SafeUi(ready = true, picked = "airlive-backup-2026-12-06.albk", pickedUri = "content://made-up/1"))
    val restoreRunning: UiState get() = ui(SafeUi(ready = true, busy = "Reading the backup file", busyBytes = 3_145_728))
    val restoreWrong: UiState get() = ui(SafeUi(ready = true, picked = "airlive-backup-2026-12-06.albk", pickedUri = "content://made-up/1", fileMsg = BackupError.Kind.PASSWORD.words))
    val restoreDone: UiState get() = ui(SafeUi(ready = true, restored = restored, waiting = 37))
    val restoreNothingNew: UiState get() = ui(SafeUi(ready = true, restored = Restored(at, 0, 412, 0, 0, 0, 0, 0, 0, 0)))
    val data: UiState get() = ui(SafeUi(ready = true, made = made, restored = restored, waiting = 37))

    val privacy = listOf("settings", "settings-privacy")
    val safe = privacy + (X414.ROUTE + "safe")
    val backup = listOf("settings", "settings-data", X414.ROUTE + "backup")
    val restore = listOf("settings", "settings-data", X414.ROUTE + "backup/restore")
}

class ClearSafeShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // Z1 in Settings > Privacy and licences (the whole screen: it sits second, under the app lock)
    @Test fun privacyOff() = paparazzi.both(SafeSamples.off, stack = SafeSamples.privacy)
    @Test fun privacyEncrypting() = paparazzi.both(SafeSamples.encrypting, stack = SafeSamples.privacy)
    @Test fun privacyOn() = paparazzi.both(SafeSamples.on, stack = SafeSamples.privacy)
    @Test fun privacyLostKey() = paparazzi.both(SafeSamples.lost, stack = SafeSamples.privacy)

    // the Z1 section alone (each state)
    @Test fun sectionOff() = paparazzi.afterAlone(SafeSamples.off, "Privacy and licences") { SafeSettings(it) }
    @Test fun sectionEncrypting() = paparazzi.afterAlone(SafeSamples.encrypting, "Privacy and licences") { SafeSettings(it) }
    @Test fun sectionOn() = paparazzi.afterAlone(SafeSamples.on, "Privacy and licences") { SafeSettings(it) }
    @Test fun sectionLostKey() = paparazzi.afterAlone(SafeSamples.lost, "Privacy and licences") { SafeSettings(it) }

    // "x414:safe"
    @Test fun safeOff() = paparazzi.both(SafeSamples.off, stack = SafeSamples.safe)
    @Test fun safeEncrypting() = paparazzi.both(SafeSamples.encrypting, stack = SafeSamples.safe)
    @Test fun safeOn() = paparazzi.both(SafeSamples.on, stack = SafeSamples.safe)
    @Test fun safeLostKey() = paparazzi.both(SafeSamples.lost, stack = SafeSamples.safe)

    // W4 in Settings > Band and data (the section alone: it sits near the end of a long screen)
    @Test fun backupSectionFirstTime() = paparazzi.afterAlone(SafeSamples.makeBefore, "Band and data") { BackupSection(it) }
    @Test fun backupSectionAfterUse() = paparazzi.afterAlone(SafeSamples.data, "Band and data") { BackupSection(it) }

    // Make a backup file: before, running, made
    @Test fun makeBefore() = paparazzi.both(SafeSamples.makeBefore, stack = SafeSamples.backup)
    @Test fun makeRunning() = paparazzi.both(SafeSamples.makeRunning, stack = SafeSamples.backup)
    @Test fun makeDone() = paparazzi.both(SafeSamples.makeDone, stack = SafeSamples.backup)

    // Restore from a file: before, picked, running, a wrong password, the result (and one with nothing new)
    @Test fun restoreBefore() = paparazzi.both(SafeSamples.makeBefore, stack = SafeSamples.restore)
    @Test fun restorePicked() = paparazzi.both(SafeSamples.restorePicked, stack = SafeSamples.restore)
    @Test fun restoreRunning() = paparazzi.both(SafeSamples.restoreRunning, stack = SafeSamples.restore)
    @Test fun restoreWrongPassword() = paparazzi.both(SafeSamples.restoreWrong, stack = SafeSamples.restore)
    @Test fun restoreDone() = paparazzi.both(SafeSamples.restoreDone, stack = SafeSamples.restore)
    @Test fun restoreNothingNew() = paparazzi.both(SafeSamples.restoreNothingNew, stack = SafeSamples.restore)
}

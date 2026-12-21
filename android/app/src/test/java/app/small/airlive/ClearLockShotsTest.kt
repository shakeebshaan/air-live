package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 4.14 fork E renders, Z2 app lock and hidden previews: Settings > Privacy and licences with the lock on, with Allow
 * screenshots open, and on a phone with no screen lock; the lock's screen (on and off); the cover while locked (and after
 * a "no" from the phone's lock). Made-up states only.
 */
internal object LockShots {
    /** The renders' fixed "now" (19:30 on the sample day). */
    val now: Long = Sample.now.toEpochMilli()

    fun ui(vararg p: Pair<String, String>, lock: LockUi = LockUi(ready = true, secure = true)): UiState =
        CS.ui.copy(out = CS.ui.out.copy(prefs = CS.ui.out.prefs + p.toMap(), lock = lock))

    /** The lock on (at once) with hidden previews. */
    val on: UiState get() = ui(AppLock.ON to "1", AppLock.HIDE to "1")
    /** The lock on (1 min), the block lifted until 19:37. */
    val shots: UiState get() = ui(AppLock.ON to "1", AppLock.AFTER to "60", AppLock.HIDE to "1", AppLock.SHOTS to (now + 7 * 60_000L).toString())
    /** A phone with no screen lock, after trying to turn the lock on. */
    val noLock: UiState get() = ui(lock = LockUi(ready = true, secure = false, note = AppLock.NO_LOCK))
    val locked: UiState get() = ui(AppLock.ON to "1", lock = LockUi(ready = true, secure = true, locked = true))
    val refused: UiState get() = ui(AppLock.ON to "1", lock = LockUi(ready = true, secure = true, locked = true, note = AppLock.NOT_UNLOCKED))
}

/** The cover as MainActivity draws it (outside ClearApp). */
internal fun Paparazzi.coverShot(name: String, st: UiState, dark: Boolean) = snapshot(name) {
    AirTheme(dark) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark) { LockCover(st) }
    }
}

class ClearLockShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val privacy = listOf("settings", "settings-privacy")

    @Test fun privacyLockOn() = paparazzi.both(LockShots.on, stack = privacy)
    @Test fun privacyScreenshotsAllowed() = paparazzi.both(LockShots.shots, stack = privacy)
    @Test fun privacyNoScreenLock() = paparazzi.both(LockShots.noLock, stack = privacy)
    @Test fun lockScreenOn() = paparazzi.both(LockShots.shots, stack = listOf("settings", X414.ROUTE + "lock"))
    @Test fun lockScreenOff() = paparazzi.both(LockShots.ui(), stack = listOf("settings", X414.ROUTE + "lock"))
    @Test fun coverLocked() { paparazzi.coverShot("light", LockShots.locked, false); paparazzi.coverShot("dark", LockShots.locked, true) }
    @Test fun coverNotUnlocked() { paparazzi.coverShot("light", LockShots.refused, false); paparazzi.coverShot("dark", LockShots.refused, true) }
}

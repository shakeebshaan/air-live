package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.14 Z2: the lock's timing and the switches' rules, on made-up times (no phone, no clock). */
class LockTest {
    private val t0 = 1_800_000_000_000L
    private val min = 60_000L

    private fun prefs(vararg p: Pair<String, String>, secure: Boolean? = true) = OutUi(prefs = p.toMap(), lock = LockUi(ready = true, secure = secure))

    @Test fun locksAtStartOnlyWhenOn() {
        val c = LockClock()
        c.start(true)
        assertTrue(c.locked)
        c.start(false)
        assertFalse(c.locked)
    }

    @Test fun atOnceLocksOnAnyReturn() {
        val c = LockClock()
        c.start(true)
        c.unlocked()
        c.left(t0)
        assertTrue(c.back(t0 + 1, on = true, afterMs = 0))
        c.unlocked()
        // back at the same millisecond still counts as away
        c.left(t0)
        assertTrue(c.back(t0, on = true, afterMs = 0))
    }

    @Test fun oneMinuteWaitsAMinute() {
        val c = LockClock()
        c.start(true); c.unlocked()
        c.left(t0)
        assertFalse(c.back(t0 + 59_999, on = true, afterMs = min))
        c.left(t0)
        assertTrue(c.back(t0 + min, on = true, afterMs = min))
    }

    @Test fun fiveMinutesWaitsFiveMinutes() {
        val c = LockClock()
        c.start(true); c.unlocked()
        c.left(t0)
        assertFalse(c.back(t0 + 4 * min, on = true, afterMs = 5 * min))
        c.left(t0 + 4 * min + 30_000)
        assertTrue(c.back(t0 + 9 * min + 30_000, on = true, afterMs = 5 * min))
    }

    @Test fun aPickerTheAppOpenedIsNotLeaving() {
        val c = LockClock()
        c.start(true); c.unlocked()
        c.hop()
        c.left(t0)
        assertFalse("a picker for 2 minutes with At once", c.back(t0 + 2 * min, on = true, afterMs = 0))
        c.hop()
        c.left(t0)
        assertTrue("a picker left open past 5 minutes", c.back(t0 + AppLock.HOP_MS, on = true, afterMs = 0))
    }

    @Test fun aSeeThroughScreenIsForgottenOnResume() {
        val c = LockClock()
        c.start(true); c.unlocked()
        // the phone's lock sheet (see-through) never stopped the app: the hop must not shield a later Home press
        c.hop()
        c.resumed()
        c.left(t0)
        assertTrue(c.back(t0 + 2 * min, on = true, afterMs = 0))
    }

    @Test fun aHopKeepsTheLongerOwnTime() {
        val c = LockClock()
        c.start(true); c.unlocked()
        c.hop()
        c.left(t0)
        // 5 min setting through a picker: still 5 min
        assertFalse(c.back(t0 + 4 * min, on = true, afterMs = 5 * min))
    }

    @Test fun onlyUnlockingOpens() {
        val c = LockClock()
        c.start(true)
        c.left(t0)
        assertTrue(c.back(t0 + 1, on = true, afterMs = 5 * min))
        assertTrue("coming back without leaving keeps it locked", c.back(t0 + 2, on = true, afterMs = 5 * min))
        c.unlocked()
        assertFalse(c.locked)
        c.lockNow()
        assertTrue(c.locked)
    }

    @Test fun offNeverLocks() {
        val c = LockClock(locked = true)
        c.left(t0)
        assertFalse(c.back(t0 + 60 * min, on = false, afterMs = 0))
        assertFalse(c.locked)
    }

    @Test fun lockNeedsAScreenLock() {
        assertTrue(AppLock.on(prefs(AppLock.ON to "1")))
        assertTrue("not looked yet", AppLock.on(prefs(AppLock.ON to "1", secure = null)))
        assertFalse("no screen lock on the phone", AppLock.on(prefs(AppLock.ON to "1", secure = false)))
        assertFalse(AppLock.on(prefs()))
    }

    @Test fun afterIsOneOfThree() {
        assertEquals(0, AppLock.afterS(prefs()))
        assertEquals(60, AppLock.afterS(prefs(AppLock.AFTER to "60")))
        assertEquals(300, AppLock.afterS(prefs(AppLock.AFTER to "300")))
        assertEquals("a value not offered falls back to At once", 0, AppLock.afterS(prefs(AppLock.AFTER to "42")))
        assertEquals("5 min", AppLock.afterWords(prefs(AppLock.AFTER to "300")))
        assertEquals(AppLock.AFTERS.size, AppLock.AFTER_WORDS.size)
    }

    @Test fun screenshotBlockAndItsWindow() {
        val off = prefs()
        assertFalse(AppLock.secure(off, t0))
        val hide = prefs(AppLock.HIDE to "1")
        assertTrue(AppLock.secure(hide, t0))
        assertNull(AppLock.shotsUntil(hide))
        val until = t0 + AppLock.SHOTS_MS
        val lifted = prefs(AppLock.HIDE to "1", AppLock.SHOTS to until.toString())
        assertFalse("lifted for 10 minutes", AppLock.secure(lifted, t0 + 1))
        assertTrue(AppLock.shotsOpen(lifted, until - 1))
        assertTrue("back by itself at the end", AppLock.secure(lifted, until))
        assertEquals(10 * min, AppLock.SHOTS_MS)
    }

    @Test fun recentsHiddenWithTheLockOrTheBlock() {
        assertFalse(AppLock.hideRecents(prefs(), t0))
        assertTrue(AppLock.hideRecents(prefs(AppLock.ON to "1"), t0))
        assertTrue(AppLock.hideRecents(prefs(AppLock.HIDE to "1"), t0))
        assertFalse("no screen lock: the lock is paused", AppLock.hideRecents(prefs(AppLock.ON to "1", secure = false), t0))
    }

    @Test fun wordsArePlain() {
        for (w in listOf(LockText.PRIVACY, AppLock.NOT_UNLOCKED, AppLock.NOT_TURNED_ON, AppLock.NO_LOCK)) {
            assertFalse(w, w.contains('!'))
        }
        assertTrue(LockText.PRIVACY.contains("private storage"))
        assertTrue(LockText.PRIVACY.contains("nothing leaves the phone"))
        assertTrue(LockText.FEATURES.keys.all { it.isNotBlank() })
    }
}

package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.3 hub (Outside.kt): switches, the record service's hold words, routes. Made-up values only. */
class OutHubTest {
    @Test fun switchesDefaultOffAndRead() {
        val o = OutUi(prefs = mapOf("h7.on" to "1", "h3.style" to "clock", "h9.every" to "5", "h18.above" to "x"))
        assertTrue(o.on("h7.on"))
        assertFalse(o.on("h2.on"))
        assertEquals("clock", o.pref("h3.style"))
        assertEquals(5, o.int("h9.every", 1))
        assertEquals(150, o.int("h18.above", 150))
        assertNull(o.pref("missing"))
    }

    @Test fun commandsChangeTheSwitches() {
        Out.cmd(OutCmd.Switch("test.a", true))
        assertTrue(Out.on("test.a"))
        Out.cmd(OutCmd.Pref("test.b", "7"))
        assertEquals("7", Out.pref("test.b"))
        Out.cmd(OutCmd.Switch("test.a", false))
        assertFalse(Out.on("test.a"))
        assertNull(Out.state.prefs["test.a"])
        Out.cmd(OutCmd.Pref("test.b", null))
        assertNull(Out.pref("test.b"))
    }

    @Test fun nothingHoldsWithEverythingOff() {
        assertNull(Out.holdWords(UiState()))
        assertFalse(Out.keepAlive)
    }

    @Test fun holdNotificationText() {
        assertEquals("72 bpm · TV screen on" to "Tap Stop to end", RecordPlan.outText(72, true, "TV screen on"))
        assertEquals("Sleep sounds · waiting for the band's beat" to "Tap Stop to end", RecordPlan.outText(72, false, "Sleep sounds"))
        assertEquals("Sleep sounds · waiting for the band's beat" to "Tap Stop to end", RecordPlan.outText(null, true, "Sleep sounds"))
    }

    @Test fun outsideActionsAreDistinct() {
        val all = listOf(OutActions.RECORD, OutActions.SESSION, OutActions.BREATHE, OutActions.MARK, OutActions.CONNECT,
            OutActions.BEDTIME, OutActions.FOCUS, OutActions.WORKOUT, OutActions.SCREEN)
        assertEquals(all.size, all.toSet().size)
        assertTrue(all.all { it.startsWith("app.small.airlive.action.") })
    }
}

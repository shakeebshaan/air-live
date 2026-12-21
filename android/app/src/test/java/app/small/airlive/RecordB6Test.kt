package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 5.2 row B6 (Recording and heart record): C20 volume down during a screen-off recording, Y3 each recording's stretches. */
class RecordB6Test {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val MIN = 60_000L

    // ------------------------------------------------------------ C20 volume down with the screen off

    @Test fun theKeysAreHeldOnlyWhileARecordingRunsWithTheScreenDarkAndTheSwitchOn() {
        assertTrue(VolumeMark.hold(switchOn = true, recording = true, screenOn = false, phoneTest = false))
        assertFalse("off by default: the switch", VolumeMark.hold(switchOn = false, recording = true, screenOn = false, phoneTest = false))
        assertFalse("no recording", VolumeMark.hold(switchOn = true, recording = false, screenOn = false, phoneTest = false))
        assertFalse("the screen on: the keys are the phone's (or the on-screen switch's)", VolumeMark.hold(switchOn = true, recording = true, screenOn = true, phoneTest = false))
        assertFalse("never during a phone test", VolumeMark.hold(switchOn = true, recording = true, screenOn = false, phoneTest = true))
    }

    @Test fun onePressIsOneMarkerAndAHeldKeyDoesNotRepeat() {
        val p = VolumeMark.Presses()
        val t = 1_000_000L
        assertTrue(p.press(t))
        // the key held: Android repeats every ~50 ms for 3 s, nothing more
        for (k in 1..60) assertFalse(p.press(t + 500 + k * 50L))
        // let go, pressed again 2 s later: a new marker
        val t2 = t + 500 + 60 * 50L + 2_000
        assertTrue(p.press(t2))
    }

    @Test fun twoQuickPressesAreOneMarkerThenOneEvery1500ms() {
        val p = VolumeMark.Presses()
        val t = 5_000_000L
        assertTrue(p.press(t))
        assertFalse("a second press 0.6 s later (fresh, but under the gap)", p.press(t + 600))
        assertTrue("a press 1.6 s after the marker, 1 s after the last press", p.press(t + 1_600))
        assertFalse("a repeat 100 ms later", p.press(t + 1_700))
    }

    @Test fun theNewSwitchHasItsOwnKeyAndIsOffUntilSwitchedOn() {
        assertTrue(SenseKeys.VOLUME_OFF != SenseKeys.VOLUME && SenseKeys.VOLUME_OFF != SenseKeys.SHAKE)
        assertFalse(OutUi().on(SenseKeys.VOLUME_OFF))
    }

    // ------------------------------------------------------------ Y3 each recording's stretches

    private val day = LocalDate.of(2026, 12, 9)
    private val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun heartDay(d: LocalDate, srcOf: (Int) -> HrSrc, upTo: Int = 1440): HeartDay {
        val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
        val src = ByteArray(1440) { srcOf(it).ordinal.toByte() }
        val bpm = IntArray(1440) { if (src[it].toInt() == 0) 0 else 70 }
        return HeartDay(d, start, bpm, bpm.copyOf(), bpm.copyOf(), src, null, upTo, emptyList())
    }

    @Test fun aRecordingPastMidnightReadsBothDaysAndOnlyThose() {
        val next = day.plusDays(1)
        val asked = ArrayList<LocalDate>()
        val kept = mapOf(day to heartDay(day, { HrSrc.LIVE }), next to heartDay(next, { m -> if (m < 4) HrSrc.SYNCED else HrSrc.LIVE }))
        val s2 = dayStart + 1440 * MIN
        val h = GapHealer.recording(s2 - 20 * MIN, s2 + 10 * MIN, zone) { asked += it; kept[it] }!!
        assertEquals(listOf(day, next), asked)
        assertEquals(listOf(HrSrc.LIVE to 20, HrSrc.SYNCED to 4, HrSrc.LIVE to 6), h.stretches.map { it.src to it.minutes })
        assertEquals(4, h.healed)
        assertEquals(26, h.liveMin)
    }

    @Test fun aRecordingEndingAtMidnightDoesNotAskForTheNextDay() {
        val asked = ArrayList<LocalDate>()
        val d = heartDay(day, { HrSrc.LIVE })
        val end = dayStart + 1440 * MIN
        val h = GapHealer.recording(end - 30 * MIN, end, zone) { asked += it; if (it == day) d else null }!!
        assertEquals(listOf(day), asked)
        assertEquals(listOf(HrSrc.LIVE to 30), h.stretches.map { it.src to it.minutes })
    }

    @Test fun anOldRecordingWithNoKeptDayHasNoStretchesAndAnEmptySpanHasNone() {
        assertNull(GapHealer.recording(dayStart + 60 * MIN, dayStart + 90 * MIN, zone) { null })
        assertNull(GapHealer.recording(dayStart + 60 * MIN, dayStart + 60 * MIN, zone) { heartDay(day, { HrSrc.LIVE }) })
    }

    @Test fun aRecordingWithTheBandOffShowsTheGapAsNoReading() {
        // live 10 min, the band off for 8 (no reading, never synced), live again 12 min
        val d = heartDay(day, { m -> if (m in 610..617) HrSrc.NONE else HrSrc.LIVE })
        val h = GapHealer.recording(dayStart + 600 * MIN, dayStart + 630 * MIN, zone) { d }!!
        assertEquals(listOf(HrSrc.LIVE to 10, HrSrc.NONE to 8, HrSrc.LIVE to 12), h.stretches.map { it.src to it.minutes })
        assertEquals(0, h.healed)
        assertEquals(8, h.noneMin)
    }

    @Test fun recordAShowsOnlyTheStretchesOfTheRecordingOnTheMap() {
        val h = GapHealer.recording(dayStart, dayStart + 10 * MIN, zone) { heartDay(day, { HrSrc.LIVE }) }
        val g = GuardUi(rec = RecStretches(dayStart, h))
        assertEquals(h, g.recFor(dayStart, recording = false)?.heal)
        assertNull("another recording picked: wait for its own", g.recFor(dayStart + 1, recording = false))
        assertNull("none on the map", g.recFor(null, recording = false))
        assertNull("while recording the screen shows the live route", g.recFor(dayStart, recording = true))
        assertNull(GuardUi().recFor(dayStart, recording = false))
    }
}

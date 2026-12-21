package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * 6.0 row 1 fork A (critic round 3, C-51 and C-52): an old heart rate is never shown as live, and the PULSE block never
 * draws readings from hours ago under "last 3 min". Made-up values only.
 */
class R60_1ATest {
    private val live = UiState(connected = true, bpm = 120, contact = true, hrStaleS = 0)
    private val sim = UiState(connected = true, bpm = 90, out = OutUi(guard = GuardUi(sim = true)))

    // ---------------------------------------------------------------- C-51: heartLive gates on age and skin contact

    @Test fun aFreshBeatOnTheSkinIsLive() {
        assertTrue(heartLive(live))
        assertTrue("4 s old is still now", heartLive(live.copy(hrStaleS = LIVE_STALE_S - 1)))
        assertTrue("a band that does not report contact counts as on", heartLive(live.copy(contact = null)))
    }

    @Test fun anOldBeatIsNotLiveWhileTheLinkHolds() {
        assertFalse(heartLive(live.copy(hrStaleS = LIVE_STALE_S)))
        assertFalse(heartLive(live.copy(hrStaleS = 3_600)))
    }

    @Test fun offTheSkinIsNotLive() = assertFalse(heartLive(live.copy(contact = false)))

    @Test fun noLinkOrNoBpmIsNotLive() {
        assertFalse(heartLive(live.copy(connected = false)))
        assertFalse(heartLive(live.copy(bpm = null)))
    }

    @Test fun theSimulatedSourceIsLiveOnlyWhileFresh() {
        assertTrue(heartLive(sim))
        assertFalse(heartLive(sim.copy(hrStaleS = 9)))
    }

    // ---------------------------------------------------------------- C-51: the words when no live reading is on show

    @Test fun linkedWithNoBeatSaysSoAndNeverBandNotConnected() {
        val (t, l) = RlHeartGone.words(live.copy(hrStaleS = 125))
        assertEquals("No beat", t)
        assertTrue(l, l.contains("2 min") && l.contains("Share heart rate"))
        assertFalse(l.contains("not connected"))
    }

    @Test fun linkedOffTheSkinSaysNotOnYourWrist() =
        assertEquals("Not on your wrist", RlHeartGone.words(live.copy(contact = false)).first)

    @Test fun linkedWithNoHeartServiceYetNamesShareHeartRate() {
        // 6.0 C-68 (round 4): past the engine's 12 s wait for a new link's first beat
        val (t, l) = RlHeartGone.words(UiState(connected = true, bpm = null, linkS = 20))
        assertEquals("No heart rate yet", t)
        assertTrue(l.contains("Share heart rate"))
        // the first seconds of a link wait for its beat, never blame the setting
        assertEquals("Linked", RlHeartGone.words(UiState(connected = true, bpm = null, linkS = 3)).first)
    }

    @Test fun notLinkedSaysNotConnectedOrSearching() {
        assertTrue(RlHeartGone.words(UiState()).second.startsWith("Your band is not linked")) // 6.0 C-67: one set of link words
        assertTrue(RlHeartGone.words(UiState(scanning = true)).second.startsWith("Looking for your band"))
    }

    @Test fun staleWordsReadAsTime() {
        assertEquals("40 s", RlHeartGone.stale(40))
        assertEquals("3 min", RlHeartGone.stale(200))
        assertEquals("2 h", RlHeartGone.stale(7_200))
        assertEquals("2 h 5 min", RlHeartGone.stale(7_500))
    }

    // ---------------------------------------------------------------- C-52: "Last reading 72 · 14:05", always with its time

    @Test fun theLastReadingCarriesItsTimeAndItsDayWhenOlder() {
        val z = ZoneOffset.UTC
        val today = LocalDate.of(2026, 3, 4)
        val at = today.atTime(14, 5).toInstant(ZoneOffset.UTC).toEpochMilli()
        val s = UiState(lastHr = 72, lastHrAt = at)
        assertEquals("14:05", RlHeartGone.lastAt(s, today, z))
        assertEquals(Fmt.weekday(today) + " 14:05", RlHeartGone.lastAt(s, today.plusDays(1), z))
        assertNull("no reading, no line", RlHeartGone.lastAt(UiState(), today, z))
        assertNull("a reading with no time is never shown", RlHeartGone.lastAt(UiState(lastHr = 72), today, z))
        assertNull(RlHeartGone.lastAt(s.copy(lastHr = 0), today, ZoneId.of("UTC")))
    }

    // ---------------------------------------------------------------- C-52: PULSE from the live store only

    @Test fun pulseNeverFallsBackToOldReadings() {
        val old = List(180) { 100 + it % 7 }
        assertNull("hours-old readings under 'last 3 min'", RlPulse.last3(UiState(hrHistory = old, live3 = null)))
        assertNull(RlPulse.last3(UiState(hrHistory = old, live3 = IntArray(180))))
        val few = IntArray(180).also { for (i in 171 until 180) it[i] = 80 }
        assertNull("under 10 readings the block hides", RlPulse.last3(UiState(hrHistory = old, live3 = few)))
        val ten = IntArray(180).also { for (i in 170 until 180) it[i] = 80 }
        assertEquals(180, RlPulse.last3(UiState(live3 = ten))!!.size)
    }
}

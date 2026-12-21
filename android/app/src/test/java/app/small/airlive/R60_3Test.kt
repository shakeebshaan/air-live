package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 6.0 row 3: honest values (C-57, C-58, C-60, P-33, P-34, P-45). Made-up values only. */
class R60_3Test {
    private val z = Zones(35, 60) // estimated max 185, reserve 125

    @Test fun estimatedMaxSaysSo() {
        assertTrue(z.estimated)
        assertEquals("estimated max 185 bpm (220 − age)", z.topWords())
        assertEquals("maximum = 220 − your age (35) = 185 bpm, an estimate", z.maxFormula())
        val m = Zones(35, 60, realMax = 192)
        assertFalse(m.estimated)
        assertEquals("your measured max 192 bpm", m.topWords())
        assertTrue(m.maxFormula().startsWith("maximum = the highest heart rate you held"))
    }

    @Test fun percentInPlainWordsNeverPast100OrNegative() {
        // 6.0 C-58 (round 4): the top says when it is the 220 − age estimate
        assertEquals("64 % of the way from resting to your estimated max", z.pctWords(140))
        assertEquals("64 % to your est. max", z.pctShort(140))
        // above the maximum in use: never "108 % of reserve"
        assertEquals("above your estimated max (185 bpm)", z.pctWords(195))
        assertEquals("above your est. max", z.pctShort(195))
        assertEquals("above your measured max (192 bpm)", Zones(35, 60, realMax = 192).pctWords(195))
        // under resting: never a negative percent
        assertEquals("under your resting rate", z.pctWords(52))
        assertEquals("under resting", z.pctShort(52))
    }

    @Test fun zoneFiveNeverEndsBelowItsStart() {
        val t = Zones(35, 60, threshold = 190) // zone 5 starts at 190, over the 185 estimate
        val r = t.rangeOf(5)
        assertEquals(190, r.first)
        assertTrue(r.last >= r.first)
        assertEquals(185, z.rangeOf(5).last)
    }

    @Test fun defaultNeedSaysItIsOne() {
        val d = UiState()
        assertFalse(d.sleepNeedSet)
        assertEquals("the 8\u00A0h default (set yours)", SleepNeed.words(d))
        assertEquals("Default need", SleepNeed.label(d, true))
        assertTrue(SleepNeed.label(d, false).startsWith("Gap to ") && SleepNeed.label(d, false).endsWith(" default"))
        assertTrue(SleepNeed.target(d, "8h").startsWith("Default need, 8h a night"))
        val set = UiState(sleepNeed = 450, sleepNeedSet = true)
        assertEquals("your need of 7\u00A0h\u00A030\u00A0m", SleepNeed.words(set))
        assertEquals("Your need", SleepNeed.label(set, true))
        assertEquals("Gap to your need", SleepNeed.label(set, false))
        assertEquals("Your need, 7h 30m a night", SleepNeed.target(set, "7h 30m"))
    }

    @Test fun oneNeedRangeForBothPlaces() {
        assertEquals(300, SleepNeed.clamp(200))
        assertEquals(660, SleepNeed.clamp(700))
        assertEquals(480, SleepNeed.clamp(480))
    }

    @Test fun readinessInWordsDatedWithOffDay() {
        val today = LocalDate.of(2026, 3, 18) // a Wednesday
        val r = Readiness(83, "READY", emptyList(), today, 30)
        assertEquals("Ready · worked out by Air Live", ReadyWords.line(r, false, today)) // round 7 P-122: never a bare "worked out"
        assertEquals("Off-day signs: go easy · worked out by Air Live", ReadyWords.line(r, true, today))
        val old = r.copy(score = 60, label = "STEADY", date = today.minusDays(1))
        assertEquals("Steady · from Tue · worked out by Air Live", ReadyWords.line(old, false, today))
        assertEquals("Take it easy", ReadyWords.word(r.copy(label = "TAKE IT EASY"), false))
        // the effort call never explains readiness with readiness itself
        val ad = Advice("STEADY", listOf("readiness 83", "load 1.10 of your usual week", "sleep score 80"))
        assertEquals(listOf("load 1.10 of your usual week", "sleep score 80"), ReadyWords.reasons(ad))
    }

    @Test fun trustChipsAreWords() {
        assertEquals("From your band, 30 of 30 days", TrustWords.line(Src.SYNCED, 30, 30, false))
        assertEquals("Worked out on this phone, 12 of 30 days (thin)", TrustWords.line(Src.WORKED, 12, 30, true))
        assertEquals("From this phone", TrustWords.line(Src.PHONE, null, 30, false))
        for (s in Src.values()) assertFalse(TrustWords.of(s).contains("Σ"))
    }
}

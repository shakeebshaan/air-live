package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 6.0 row 6 (critic round 3: C-67, C-68, C-69, P-39, P-48): errors and empty states. "Not known yet" is not "off", a page
 * asks only for the Health Connect types it reads, one set of band-link words, and every error names its next step.
 */
class R60_6Test {
    private val hp = "android.permission.health."
    private val all = setOf(
        hp + "READ_STEPS", hp + "READ_SLEEP", hp + "READ_HEART_RATE", hp + "READ_RESTING_HEART_RATE", hp + "READ_HEART_RATE_VARIABILITY",
        hp + "READ_EXERCISE", hp + "READ_WEIGHT", hp + "READ_NUTRITION", hp + "READ_HEALTH_DATA_HISTORY", hp + "READ_HEALTH_DATA_IN_BACKGROUND",
    )
    private fun snap(granted: Set<String>, known: Boolean = true) = PermSnapshot(sdk = 35, hcWanted = all, hcGranted = granted, hcKnown = known)

    // ---------------------------------------------------------------- C-68

    @Test fun aColdStartNeverFlashesTurnOn() {
        // nothing read yet (the snapshot before the first grant read): no page asks for Health Connect
        val cold = snap(emptySet(), known = false)
        for (id in listOf("steps", "night", "numbers", "readiness", "history")) assertNull(id, PermNeeds.missing(id, cold))
        // once read and nothing granted: every Health Connect page asks
        val off = snap(emptySet())
        for (id in listOf("steps", "night", "numbers", "readiness", "history")) assertEquals(id, Perm.HEALTH, PermNeeds.missing(id, off))
        // Health Connect missing or out of date: asked even before the grants are known
        assertEquals(Perm.HEALTH, PermNeeds.missing("night", cold.copy(hc = HcApp.MISSING)))
    }

    @Test fun aPageAsksOnlyForTheTypesItReads() {
        // past data and background reads not granted: no page counts Health Connect as off
        val noHistory = snap(all - (hp + "READ_HEALTH_DATA_HISTORY") - (hp + "READ_HEALTH_DATA_IN_BACKGROUND"))
        for (id in listOf("steps", "night", "numbers", "readiness")) assertNull(id, PermNeeds.missing(id, noHistory))
        // sleep not granted: Sleep asks, Steps does not
        val noSleep = snap(all - (hp + "READ_SLEEP"))
        assertEquals(Perm.HEALTH, PermNeeds.missing("night", noSleep))
        assertEquals(Perm.HEALTH, PermNeeds.missing("debt", noSleep))
        assertNull(PermNeeds.missing("steps", noSleep))
        // a type this phone's Health Connect does not offer is never asked for
        val noWeightOffered = PermSnapshot(sdk = 35, hcWanted = all - (hp + "READ_WEIGHT"), hcGranted = all - (hp + "READ_WEIGHT"))
        assertNull(PermNeeds.missing("weight", noWeightOffered))
        // the band's steps need Health Connect alone, not Physical activity (the phone's own count)
        assertEquals(listOf(Perm.HEALTH), PermNeeds.of("steps", 35))
        assertNull(PermNeeds.missing("steps", snap(setOf(hp + "READ_STEPS"))))
    }

    // ---------------------------------------------------------------- C-67

    @Test fun oneSetOfBandLinkWords() {
        val (t, l) = RlHeartGone.words(UiState())
        assertEquals("Not linked", t)
        assertTrue(l.contains("tap Connect"))
        assertEquals("Searching", RlHeartGone.words(UiState(scanning = true)).first)
        // linked without beats is never "not linked" or "no signal"
        val linked = RlHeartGone.words(UiState(connected = true)).first
        assertFalse(linked == "Not linked" || linked == "No signal")
    }

    // ---------------------------------------------------------------- C-69

    @Test fun aFailedWorkOutSaysSoWithItsNextStep() {
        assertTrue(RlErr.INSIGHTS.contains("Try again"))
        assertFalse(RlErr.INSIGHTS.contains("Reading"))
    }
}

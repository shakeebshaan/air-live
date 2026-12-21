package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Round 7 group 4, air-dev's own item: P-117, the walk-to-run line is where zone 3 starts, never "the top of zone 2". */
class R60_R7Group4Test {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun p117TheLineIsWhereZone3StartsOnThePlanPage() {
        val z = MeasureSamples.walkIntro.zones!!
        val line = WalkToRun.line(z)!!
        assertEquals("the line is zone 3's first beat", 3, z.zoneOf(line))
        assertEquals("one beat under it is zone 2", 2, z.zoneOf(line - 1))
        val got = paparazzi.shownOf("r7g4_walkRunPlan", MeasureSamples.walkIntro, 2, listOf("workouts", X412.ROUTE + "measure/walkrun"))
        assertTrue(got.joinToString("\n"), got.any { it.contains("where your zone 3 starts") })
        assertTrue(got.joinToString("\n"), got.any { it.contains("under $line bpm") })
        assertTrue(got.joinToString("\n"), got.none { it.contains("top of your zone 2") || it.contains("top of zone 2") })
    }

    /** C-173 (Android 8): where Health Connect cannot run, the row says so, never "Needs a step" that does not exist. */
    @Test fun c173Android8SaysHealthConnectNeedsAndroid9() {
        assertEquals("Needs Android 9", PermLogic.label(Perm.HEALTH, PermSnapshot(sdk = 27, hc = HcApp.MISSING)))
        assertEquals("Needs a step", PermLogic.label(Perm.HEALTH, PermSnapshot(sdk = 28, hc = HcApp.MISSING)))
    }

    /** P-123 (4): a history page never says "Counted this way since" a day after the one it stands on. */
    @Test fun p123TheMethodDateIsNeverAfterTheDayShown() {
        val m = Methods.of("steps")!!
        assertTrue("steps has a changed method this round", m.v > 1)
        val zone = java.time.ZoneId.systemDefault()
        fun at(d: java.time.LocalDate) = java.time.Clock.fixed(d.atTime(12, 0).atZone(zone).toInstant(), zone)
        val st = EdgeSample.withHistory("steps")
        val before = paparazzi.shownOf("r7g4_stepsBeforeMethod", st, 0, listOf("number:steps"), at(m.now.date.minusDays(12)))
        val after = paparazzi.shownOf("r7g4_stepsAfterMethod", st, 0, listOf("number:steps"), at(m.now.date.plusDays(2)))
        val tag = { l: List<String> -> l.any { it.contains("counted this way since", ignoreCase = true) } }
        assertTrue(before.joinToString("\n"), !tag(before))
        assertTrue(after.joinToString("\n"), tag(after))
    }
}

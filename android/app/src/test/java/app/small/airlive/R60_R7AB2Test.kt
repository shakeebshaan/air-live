package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Critic round 7, fork A phase B2: C-172 (the last heart alert keeps its own field; HEART's alerts row and simulated
 * alerts; the Heart graph's usual and its "last night"; the Location title below Android 12; the method history) and
 * C-173's simulation refusal while a band test runs. The first test of each block ran red on the old code (r7ab1).
 * Made-up values only.
 */
class R60_R7AB2Test {
    private val src = File("src/main/java/app/small/airlive")
    private fun read(f: String) = File(src, f).readText(Charsets.UTF_8)
    private val today = LocalDate.of(2026, 12, 18)

    // ---------------------------------------------------------------- C-172 (1) the last alert keeps its own field

    @Test fun c172TheZoneCoachNeverWritesTheAlertsField() {
        val ctl = read("BurnCtl.kt")
        val coach = ctl.substringAfter("coach.feed(sec, f)").substringBefore("\n        }")
        assertFalse("a coach cue must not overwrite the last heart alert", coach.contains("cue = c to"))
        assertTrue(coach.contains("coach = c to nowMs"))
    }

    @Test fun c172AnAlertAt1402StaysAfterACoachBuzzAt1409() {
        val t1 = today.atTime(14, 2).atZone(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val t2 = t1 + 7 * 60_000L
        val b = BurnUi(cue = Cue.HIGH_STILL to t1).copy(coach = Cue.ABOVE to t2)
        assertEquals(Cue.HIGH_STILL to t1, b.cue)
        assertEquals(Cue.ABOVE to t2, b.coach)
        // the only writer of the alert's field is an alert from the band, never a simulated one
        val cues = read("BurnCtl.kt").substringAfter("private fun cues(").substringBefore("private fun stillStatus(")
        assertEquals(1, Regex("cue = c to nowMs").findAll(cues).count())
        assertTrue(cues.contains("if (!sim) set(b.copy(cue = c to nowMs))"))
    }

    // ---------------------------------------------------------------- C-172 (2) the row and simulated alerts

    @Test fun c172HeartsAlertsRowPromisesOnlyWhatTheAlertsPageHas() {
        val heart = read("RedlineHeart.kt")
        assertFalse("no band-off alert on the Alerts page", heart.contains("High, low and the band off"))
        assertTrue(heart.contains("RlDeep(\"Heart alerts\", \"High while still, below a floor, out of zone\""))
        val page = read("ClearHeart.kt")
        assertTrue(page.contains("StepRow(\"High while still\""))
        assertTrue(page.contains("StepRow(\"Below a floor\""))
        assertTrue(page.contains("T(\"Out of zone\""))
    }

    @Test fun c172ASimulatedReadingNeverSaysTheBandsLiveHeartRate() {
        val ctl = read("BurnCtl.kt")
        val cues = ctl.substringAfter("private fun cues(").substringBefore("private fun stillStatus(")
        assertFalse("the alert words are picked with the source in mind", cues.contains("the band's live heart rate\")"))
        assertTrue(cues.contains("alertWords(c, f ?: 0, b.alerts, sim)"))
        val cfg = AlertCfg(on = true, highStill = 110, floor = 40, zone = 2)
        for (c in listOf(Cue.HIGH_STILL, Cue.LOW, Cue.LEFT_ZONE)) {
            val (title, line) = BurnCtl.alertWords(c, 120, cfg, sim = true)
            assertTrue(title, title.startsWith("Simulated: "))
            assertFalse(line, line.contains("band's live heart rate"))
            assertTrue(line, line.endsWith(BurnCtl.SIM_SOURCE))
        }
        assertEquals("Simulated: heart 120 bpm while still" to "Over 110 for most of 2 minutes with no steps, ride or test · ${BurnCtl.SIM_SOURCE}",
            BurnCtl.alertWords(Cue.HIGH_STILL, 120, cfg, sim = true))
        // from the band: the words stay as they were
        assertEquals("Heart 120 bpm while still" to "Over 110 for most of 2 minutes with no steps, ride or test · the band's live heart rate",
            BurnCtl.alertWords(Cue.HIGH_STILL, 120, cfg, sim = false))
        assertEquals("Heart 38 bpm" to "At or under your floor of 40 for most of a minute · the band's live heart rate",
            BurnCtl.alertWords(Cue.LOW, 38, cfg, sim = false))
        assertEquals("Out of zone 2: 150 bpm" to "Outside the zone you picked for 30 seconds", BurnCtl.alertWords(Cue.LEFT_ZONE, 150, cfg, sim = false))
    }

    @Test fun c172SwitchingTheSourceStartsTheAlertsAfresh() {
        val cues = read("BurnCtl.kt").substringAfter("private fun cues(").substringBefore("private fun stillStatus(")
        assertTrue(cues.contains("if (sim != simWas) { simWas = sim; watch = HeartWatch(); moveGate = MoveGate(); coach.reset() }"))
    }

    // ---------------------------------------------------------------- C-172 (3) the Heart graph's usual and its night

    @Test fun c172TheHeartGraphHasNoSecondUsual() {
        assertFalse(read("ClearHeartData.kt").contains("middleHalf(before)"))
        assertFalse(read("ClearHeartLanes.kt").contains("qq(xs, 0.25) to qq(xs, 0.75)"))
        assertTrue(read("ClearHeartData.kt").contains("val usual = trendUsual(pts, DayTags.now.keys)"))
        assertTrue(read("ClearHeartLanes.kt").contains("hrvUsual = trendUsual(data.hrvTrend, DayTags.now.keys)"))
    }

    /** The old rule, as it was: the middle half of every point before the newest, tagged days in. */
    private fun oldMiddleHalf(xs: List<Double>): Pair<Double, Double>? {
        if (xs.size < 7) return null
        val s = xs.sorted()
        fun q(p: Double): Double { val r = p * (s.size - 1); val a = r.toInt(); val b = minOf(a + 1, s.size - 1); return s[a] + (s[b] - s[a]) * (r - a) }
        return q(0.25) to q(0.75)
    }

    @Test fun c172AfterSickDaysTheGraphsUsualIsHeartsUsual() {
        // 29 nights before today with made-up HRV 37..41, 8 of them tagged sick with 25..32; today's night 39
        val sick = (3..10).map { today.minusDays(it.toLong()) }.toSet()
        val pts = (29 downTo 1).map { k ->
            val d = today.minusDays(k.toLong())
            d to (if (d in sick) 25.0 + k % 8 else 37.0 + k % 5)
        } + (today to 39.0)
        val got = trendUsual(pts, sick)
        assertNotNull(got)
        // HEART's band: Insights.compute's YourUsual.of(today, the tags) over the same day values
        val by = pts.toMap()
        val heart = YourUsual.of(today, sick) { by[it] }!!
        assertEquals(heart.lo, got!!.lo, 1e-9)
        assertEquals(heart.hi, got.hi, 1e-9)
        assertEquals(heart.n, got.days)
        // the finding: the old graph's usual ran lower than HEART's after the sick days
        val old = oldMiddleHalf(pts.dropLast(1).map { it.second })!!
        assertTrue("old ${old.first} under HEART's ${heart.lo}", old.first < heart.lo - 1)
        assertNotEquals(old.first, got.lo, 0.5)
    }

    @Test fun c172TheTrendsUsualIsTheThirtyDaysBeforeItsNewestPoint() {
        val pts = (40 downTo 0).map { k -> today.minusDays(k.toLong()) to (if (k > 30) 100.0 else if (k == 0) 5.0 else 40.0 + k % 3) }
        val u = trendUsual(pts, emptySet())!!
        assertEquals(30, u.days)
        assertTrue("no day over 30 back and not the newest itself", u.lo >= 40.0 && u.hi <= 42.0)
        // under 7 values in the window: no usual, as HEART
        assertNull(trendUsual((6 downTo 0).map { today.minusDays(it.toLong()) to 40.0 }, emptySet()))
        assertNull(trendUsual(emptyList(), emptySet()))
    }

    @Test fun c172TheLaneSaysLastNightOnlyForLastNight() {
        val lanes = read("ClearHeartLanes.kt")
        assertFalse(lanes.contains("ms · band, last night\""))
        assertFalse(lanes.contains("milliseconds last night, from your band."))
        assertEquals("last night", nightWhen(today, today))
        assertEquals("the night to Tue 15 Dec", nightWhen(today.minusDays(3), today))
        assertEquals("the night to Tue 15 Dec 2026", nightWhen(today.minusDays(3), LocalDate.of(2027, 1, 2)))
        assertEquals("that night", nightWhen(today, null))
        assertTrue(lanes.contains("\"HRV \${night.roundToInt()} ms · band, \" + nightWhen(d.date, today)"))
        assertTrue(lanes.contains("milliseconds \${nightWhen(day.date, e.today)}, from your band."))
        assertTrue("the lanes' day is the readout's today", lanes.contains("today = k.today"))
    }

    // ---------------------------------------------------------------- C-172 (4) the Location title below Android 12

    @Test fun c172ALocationPermissionBelowAndroid12IsNeverTitledNearbyDevices() {
        val old = "Bluetooth permission is off: allow Location for Air Live (Android uses it to find Bluetooth bands), then tap Connect."
        assertEquals("Allow Location", RlHeartGone.words(UiState(status = old)).first)
        assertEquals("Allow Location", RlHeartGone.words(UiState(status = RlHeartGone.LOCATION_PERM_OFF)).first)
        assertEquals(RlHeartGone.LOCATION_PERM_OFF, RlHeartGone.words(UiState(status = RlHeartGone.LOCATION_PERM_OFF)).second)
        assertEquals(RlHeartGone.LOCATION_PERM_OFF, RlHeartGone.permOff(29))
        assertEquals(RlHeartGone.LOCATION_PERM_OFF, RlHeartGone.permOff(30))
        assertEquals(RlHeartGone.NEARBY_OFF, RlHeartGone.permOff(31))
        // from Android 12 the title stays Nearby devices; the Location switch keeps its own
        assertEquals("Nearby devices off", RlHeartGone.words(UiState(status = RlHeartGone.NEARBY_OFF)).first)
        assertEquals("Location is off", RlHeartGone.words(UiState(status = RlHeartGone.LOCATION_OFF)).first)
        assertTrue(RlHeartGone.LOCATION_PERM_OFF.contains("Allow Location for Air Live"))
        assertFalse(RlHeartGone.LOCATION_PERM_OFF.contains("Nearby"))
        assertFalse(RlHeartGone.LOCATION_PERM_OFF.contains(" - "))
    }

    // ---------------------------------------------------------------- C-172 (5) the method history

    @Test fun c172TheSixPointZeroChangesAreInTheMethodHistory() {
        assertTrue(Methods.of("sleepScore")!!.v >= 2)
        assertTrue(Methods.of("fitAge")!!.v >= 2)
        assertTrue(Methods.of("hrv7")!!.v >= 3)
        assertTrue("the steps rule has a history too", Methods.of("steps") != null)
    }

    @Test fun c172EachRowNamesWhatMovedTheStoredNumbers() {
        val d60 = LocalDate.of(2026, 12, 18)
        val sleep = Methods.of("sleepScore")!!
        assertEquals(2, sleep.v)
        assertEquals(d60, sleep.now.date)
        assertEquals("6.0", sleep.now.build)
        listOf("waking hours (08:00 to 22:00) of the day before the morning you woke", "own sleep left out", "no night of its own keeps no score",
            "one night on every kept day").forEach { assertTrue(it, sleep.now.what.contains(it)) }
        val hrv = Methods.of("hrv7")!!
        assertEquals(3, hrv.v)
        assertTrue(hrv.now.what.contains("30 days before the 7 nights"))
        assertTrue(hrv.now.what.contains("${YourUsual.MIN} nights"))
        val fit = Methods.of("fitAge")!!
        assertEquals(2, fit.v)
        assertTrue(fit.now.what.contains("the age you set"))
        val steps = Methods.of("steps")!!
        assertEquals(2, steps.v)
        // round 8 P-124 reworded the row: the band's count plus the phone's after the band stopped, never a whole-day count
        assertTrue(steps.now.what.contains("never this phone's whole-day count on top"))
        assertTrue(steps.now.what.contains("this phone's steps after the band's last steps that day"))
        assertTrue(steps.now.what.contains("this phone's count"))
        // the four untouched methods keep their versions; ALG moves from 15 to 20, so the saved score history is reworked once
        assertEquals(listOf(2, 3, 1, 2, 3), listOf("readiness", "stressScore", "debt", "load", "strain").map { Methods.of(it)!!.v })
        assertEquals(20, Methods.ALG)
        assertEquals("Method v2 since 18 Dec 2026 (6.0): " + sleep.now.what + ".", Methods.line(sleep))
        for (m in Methods.all) for (c in m.log) assertFalse("${m.key} v${c.v}", c.what.contains(" - "))
    }

    // ---------------------------------------------------------------- C-173 the simulation during a band test

    @Test fun c173TheSimulationIsRefusedWhileABandTestRuns() {
        val sim = read("LiveGuardAndroid.kt").substringAfter("is GuardCmd.Sim ->").substringBefore("is GuardCmd.Pattern")
        assertTrue(sim.contains("Lab.running"))
        assertTrue(sim.contains("SimGate.refusal(g.on, Lab.ui.run?.kind?.takeIf { Lab.running })"))
        assertTrue("refused: the switch stays off", sim.contains("if (no != null)"))
    }

    @Test fun c173TheRefusalHasItsReasonAndOnlyForBandTests() {
        assertEquals(SimGate.BAND_TEST, SimGate.refusal(true, "breathe"))
        assertEquals(SimGate.BAND_TEST, SimGate.refusal(true, "walk"))
        assertNull("no test running", SimGate.refusal(true, null))
        assertNull("switching it off is never refused", SimGate.refusal(false, "breathe"))
        val phoneOnly = LabKinds.tests.first { it.id !in LabTests.BAND && !it.takes.contains("band") }.id
        assertNull("a test that does not read the band ($phoneOnly)", SimGate.refusal(true, phoneOnly))
        assertTrue(SimGate.BAND_TEST.contains("Stop the test, then turn the simulation on"))
        // the other way round stays: a band test refuses to start while the simulation is on
        assertEquals(LabGate.SIM, LabGate.refusal("breathe", true, false, true, true))
    }
}

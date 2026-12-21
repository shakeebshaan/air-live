package app.small.airlive

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.max
import kotlin.math.min

/*
 * Air Live critic round 6, group 4 (fork F's share): C-150 (heart and empty-tab words), P-103 (one zone palette), P-106
 * (small words, the history's mark labels) and P-107 (the samples tell one day). Each test failed on cbb01cdb for the
 * reason its id names.
 */
class R60_R6Group4fTest {
    private fun src(name: String) = File("src/main/java/app/small/airlive/$name").readText()
    private fun testSrc(name: String) = File("src/test/java/app/small/airlive/$name").readText()
    private fun ratio(a: Color, b: Color): Double {
        val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    // ---------------------------------------------------------------- C-150: HEART's words

    @Test fun c150RecoveryUsualTakesTheDropsSign() {
        assertEquals("−19 bpm in 2 min · usual −20", signedUsual("−19 bpm in 2 min · usual 20"))
        assertEquals("−19 bpm · usual −20", signedUsual("−19 bpm · usual −20")) // never signed twice
        assertEquals("No usual yet", signedUsual("No usual yet"))
        assertTrue(src("RedlineHeart.kt").contains("n.words?.let { signedUsual(it) }"))
    }

    @Test fun c150LiveHeartDoesNotOfferToOpenItself() {
        val h = src("RedlineHeart.kt")
        assertTrue(h.contains("(if (onPage) \"\" else \"Opens Live heart.\")"))
        assertTrue(h.contains("(if (onPage) \"\" else \" Opens Live heart.\")"))
    }

    @Test fun c150TheBarNamesAnOlderRestingValueByItsDay() {
        val h = src("RedlineHeart.kt")
        assertTrue(h.contains("if (r.date == heartToday(s)) \"resting this morning\" else \"resting \" + Fmt.date(r.date, heartToday(s))"))
    }

    @Test fun c150AndP106OneNameForZoneTwoAndUp() {
        for (f in listOf("ClearHeartLanes.kt", "ClearHeartData.kt", "ClearHeartPro.kt", "ClearBoard.kt", "HeartPro.kt", "ClearDayHeart.kt", "RedlineHeart.kt", "ClearHeart.kt")) {
            val bad = src(f).lines().filter { it.contains("zone 2+", ignoreCase = true) }
            assertTrue("$f: $bad", bad.isEmpty())
        }
        assertTrue(src("ClearBoard.kt").contains("\"\${Fmt.dur(it)} in zone 2 and up\""))
        // the Day ranges row's gutter is measured for the whole new name, so it is never cut to "Zone 2 an…"
        assertTrue(src("ClearDayHeart.kt").contains("listOf(\"Zones\", \"Zone 2 and up\", \"30 Nov\", \"Today\")"))
    }

    @Test fun c150TheFlightPillLeavesTaggedDaysOut() {
        val day = LocalDate.of(2026, 12, 6)
        val rests = (1..20).associate { day.minusDays(it.toLong()) to (56 + it % 3) } + (day.minusDays(21) to 80)
        val sick = day.minusDays(21)
        val all = HrPro.restMark(58, rests, day, skip = emptySet())!!
        val untagged = HrPro.restMark(58, rests, day, skip = setOf(sick))!!
        assertEquals(all.days - 1, untagged.days)
        assertTrue(src("HeartPro.kt").contains("skip: Set<LocalDate> = DayTags.now.keys"))
    }

    @Test fun c150ZonesSaysNoUndefinedSessionAndStrainSaysSinceWhen() {
        val h = src("ClearHeart.kt")
        assertFalse(h.lines().any { it.contains("Note(") && it.contains("this session") })
        // round 7 P-116: since when AND what that start is (liveSince: "Since the recording started, 18:00")
        assertTrue(h.contains("Note(liveSince(s) + \": \$session points, not synced yet\")"))
    }

    @Test fun c150EveryLaneRowIsGone() {
        assertFalse(src("ClearLanes.kt").contains("fun EveryLaneRow"))
    }

    @Test fun c150EmptyTabsDropTheirWindows() {
        val s = RedPack.emptyHc
        assertTrue(rlWeekEmpty(s))
        val today = DayClock.today(sampleClock)
        val bar = rlWeekBar(s, today)
        assertTrue(bar, bar.endsWith("· no week yet"))
        assertFalse(bar, bar.contains(" vs ") || bar.contains("NIGHTS", ignoreCase = true))
        // the full day keeps its two weeks' window
        assertFalse(rlWeekBar(RedSample.full, today).contains("no week yet"))
        val move = src("RedlineToday.kt")
        assertTrue(move.contains("\" · no steps yet\""))
        assertTrue(move.contains("\" · your steps come through Health Connect\""))
        val wk = src("RedlineActivity.kt")
        assertTrue(wk.contains("\"Your workouts come through Health Connect\""))
        assertTrue(wk.contains("\"No active minutes yet\""))
    }

    // ---------------------------------------------------------------- P-103: one zone palette

    @Test fun p103OneZonePaletteOnEveryPage() {
        val was = Rl.sun
        try {
            Rl.sun = false
            assertEquals(RedlineAir.z, (1..5).map { Rl.zone(it) })
            Rl.sun = true
            assertEquals(RedlineSunAir.z, (1..5).map { Rl.zone(it) })
        } finally { Rl.sun = was }
        // HEART's zone strip and Live heart's zone minutes: solid zone colours, no yellow-black hatch for zone 4
        val h = src("RedlineHeart.kt")
        assertTrue(h.contains("drawPath(p, Rl.zone(z))"))
    }

    @Test fun c150SunlightZonesTellNeighboursApart() {
        val z = RedlineSunAir.z
        assertTrue("1/2 ${ratio(z[0], z[1])}", ratio(z[0], z[1]) >= 3.0)
        assertTrue("2/3 ${ratio(z[1], z[2])}", ratio(z[1], z[2]) >= 3.0)
    }

    // ---------------------------------------------------------------- P-106: small words

    @Test fun p106OneNameForTheStressScore() {
        assertTrue(src("RedlineHeart.kt").contains("\"Stress score (higher = handling it better) and stressed minutes\""))
        assertTrue(src("ClearHeartHome.kt").contains("\" · higher = handling it better · worked out\""))
        for (f in listOf("RedlineHeart.kt", "ClearHeartHome.kt")) assertFalse(f, src(f).contains("calm score", ignoreCase = true))
    }

    @Test fun p106SinceYouStartedAirLive() {
        assertTrue(src("ClearHeart.kt").contains("Triple(\"Since you started Air Live\""))
        assertFalse(src("ClearHeart.kt").contains("\"Since you started\","))
    }

    @Test fun p106OneEmptyZonesLine() {
        val wk = src("RedlineActivity.kt")
        assertTrue(wk.contains("\"No zones yet\", \"Active minutes count from your heart zones. \" + HeartFacts.zonesNeed(s.age)"))
        assertFalse(wk.contains("\"No zones\","))
        assertTrue(src("RedlineHeart.kt").contains("HeartFacts.zonesNeed(s.age) /* round 6 P-106 (5)"))
    }

    @Test fun p106MarkWordsSitOffTheLine() {
        // a peak near the plot's top: no room above, and the line runs through the spot below it
        val pts = listOf(0f to 60f, 10f to 50f, 20f to 8f, 30f to 58f, 40f to 58f, 50f to 58f)
        val (x, y) = markLabelSpot(20f, 8f, 30f, 12f, 10f, listOf(pts), 0f, 200f, 0f, 100f)
        assertFalse("not on the line", pts.zipWithNext().any { (a, b) -> segHitsBox(a.first, a.second, b.first, b.second, x - 2, y - 2, x + 32, y + 14) })
        assertTrue("inside the plot", x >= 0f && x + 30f <= 200f && y >= 0f && y + 12f <= 100f)
        // a low with room under it goes below (the line above it), a high with room above goes above
        val low = listOf(0f to 20f, 10f to 50f, 20f to 20f)
        assertEquals(60f, markLabelSpot(10f, 50f, 20f, 12f, 10f, listOf(low), 0f, 200f, 0f, 100f).second)
        val high = listOf(0f to 60f, 10f to 40f, 20f to 60f)
        assertEquals(18f, markLabelSpot(10f, 40f, 20f, 12f, 10f, listOf(high), 0f, 200f, 0f, 100f).second)
        // the clip test itself
        assertTrue(segHitsBox(0f, 0f, 10f, 10f, 4f, 4f, 6f, 6f))
        assertFalse(segHitsBox(0f, 0f, 10f, 0f, 0f, 2f, 10f, 4f))
    }

    // ---------------------------------------------------------------- P-107: the samples tell one day

    @Test fun p107OneMorningWalkTime() {
        val z = Sample34.zone
        val today = Sample31.today
        fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(z)
        // the marks (Steps' activity list), the trail's auto workout and the band's minutes: 10:00 to 11:10
        val walks = CS.ui.marks.filter { it.what == Doing.WALK && t(it.t).toLocalDate() == today && t(it.t).hour < 12 }
        assertEquals(listOf(LocalTime.of(10, 0)), walks.map { t(it.t).toLocalTime() })
        val autos = CS.ui.trail.autos.filter { it.date == today && it.mode == Doing.WALK }
        assertEquals(listOf(LocalTime.of(10, 0)), autos.map { t(it.start).toLocalTime() })
        val steps = Sample31.mins.getValue(today).steps
        assertTrue((600 until 670).all { steps[it] > 100 })
        val hr = CS.ui.history!!.hrMin
        assertTrue((600 until 670).all { (hr.getOrNull(it) ?: 0) >= 98 })
        assertTrue("no second walk at 07:10", (430 until 470).none { (hr.getOrNull(it) ?: 0) >= 98 })
    }

    @Test fun p107TheLiveGuardHasAStretchWhileTheMinutesCountLiveTime() {
        // Live heart's "Where each stretch comes from" (LiveTrustSection): the guard's pass, else lined up from the merged day
        val s = RedSample.full
        val day = s.heartToday
        assertNotNull(day)
        val t = s.out.guard.today ?: GapHealer.heal(listOf(day!!), day.startMs, sampleClock.millis(), afterFirstLive = true)
        assertNotNull("a stretch beside Zones' live minutes", t)
        assertTrue(t!!.liveMin > 0 && t.stretches.isNotEmpty())
    }

    @Test fun p107TrainingLoadSampleHasNoRecoveryWithoutAWorkout() {
        assertTrue(testSrc("InsightsB3ShotsTest.kt").contains("ins.copy(workouts = null, recover = null,"))
    }
}

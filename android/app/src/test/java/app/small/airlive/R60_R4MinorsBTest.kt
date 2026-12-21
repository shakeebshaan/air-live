package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * 6.0 critic round 4, group 5b (Small, 17 Dec ~22:45 UTC): C-98 (the 15 minutes after a sync), the three C-100 battery
 * and GPS items, P-65 (the sleep score's usual on SLEEP), P-66, P-67, P-73. Made-up data only.
 */
class R60_R4MinorsBTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 6)
    private fun at(d: LocalDate, h: Int, m: Int = 0): Instant = d.atTime(h, m).atZone(zone).toInstant()
    private val every: Duration = Duration.ofMinutes(15)

    // ---------------------------------------------------------------- C-98: the 15 minutes after a sync

    @Test fun c98NightSyncedAfterTheSlowReadIsReadAgainAtOnceInsideTheWindow() {
        // the slow read ran at 07:00 (kept nights end with yesterday's 06:55); last night (ends 06:50) syncs at 07:03
        val slowAt = at(today, 7, 0)
        val kept = listOf(at(today.minusDays(1), 6, 55), at(today.minusDays(2), 7, 10))
        val lastNight = at(today, 6, 50)
        // before the sync the fresh read has no new night: nothing to do until the 15 minutes are up
        assertFalse(HcSlow.due(slowAt, at(today, 7, 2), every, kept.first(), kept, null))
        // every read in the window 07:04..07:15 that sees last night re-reads the kept nights (was: none until 07:15)
        for (m in 4..14) assertTrue("07:$m", HcSlow.due(slowAt, at(today, 7, m), every, lastNight, kept, null))
        // once read again (kept now holds it), the next reads wait for the 15 minutes again
        val keptNow = listOf(lastNight) + kept
        assertFalse(HcSlow.due(at(today, 7, 4), at(today, 7, 5), every, lastNight, keptNow, lastNight))
        // a night the slow read cannot see (another app's) costs one extra read, never one a minute
        assertFalse(HcSlow.due(at(today, 7, 4), at(today, 7, 6), every, lastNight, kept, lastNight))
        // the schedule itself is unchanged
        assertTrue(HcSlow.due(null, at(today, 7, 0), every, null, emptyList(), null))
        assertTrue(HcSlow.due(slowAt, at(today, 7, 16), every, null, kept, null))
    }

    @Test fun c98DebtCountsLastNightOnceItsKeptNightIsIn() {
        // what the re-read fixes, end to end on the helper: last night short by 2 h shows in the debt at once
        val need = 480
        val past = (1L..6L).map { b -> DayRec(today.minusDays(b), night = Sleep(at(today.minusDays(b), 0, 0), at(today.minusDays(b), 8, 0), 480)) }
        val before = Insights.debt(past, today, need)!!
        val withNight = Insights.debt(past + DayRec(today, night = Sleep(at(today, 1, 0), at(today, 7, 0), 360)), today, need)!!
        assertEquals(0, before.owed)
        assertEquals(120, withNight.owed)
    }

    // ---------------------------------------------------------------- C-100: battery and GPS

    @Test fun c100FloatingHeartLetsTheBandLinkGoWithTheScreenOff() {
        assertEquals("Floating heart rate", Surfaces.surfHolds(floating = false, overlay = true, dreaming = false, screenOn = true))
        assertEquals("Floating heart rate", Surfaces.surfHolds(floating = true, overlay = false, dreaming = false, screenOn = true))
        // overnight, screen off: nothing holds the record service and the band link
        assertNull(Surfaces.surfHolds(floating = false, overlay = true, dreaming = false, screenOn = false))
        assertNull(Surfaces.surfHolds(floating = true, overlay = true, dreaming = false, screenOn = false))
        // the bedside screen saver shows with the screen on by itself: it still holds
        assertEquals("Bedside screen saver", Surfaces.surfHolds(floating = false, overlay = true, dreaming = true, screenOn = false))
    }

    @Test fun c100OneWalkRunsOneGpsService() {
        // a recording running owns the walk's GPS; the day trail draws from its fixes and starts no service of its own
        assertEquals(TrailGps.RECORDING, TrailMath.gpsOwner(recording = true))
        assertEquals(TrailGps.TRAIL, TrailMath.gpsOwner(recording = false))
        // the recording's 1 s fixes go on the trail at the trail's own walking spacing (5 s), accurate ones only
        val t0 = at(today, 18, 0).toEpochMilli()
        val fixes = (0 until 60).map { s -> Pt(t0 + s * 1000L, 51.5 + s * 0.00001, -0.12, 8f, null, null, null) }
        var last: Pt? = null
        val kept = fixes.filter { p -> TrailMath.feedKeep(last, p).also { if (it) last = p } }
        assertEquals(12, kept.size)
        assertFalse(TrailMath.feedKeep(null, fixes[0].copy(acc = 35f)))
        // after the recording, the trail takes GPS back only when the day's last change is a recent move
        val now = t0 + 3_600_000L
        assertTrue(TrailMath.resumeAfterRecording(DoingMark(now - 10 * 60_000L, Doing.WALK, 'g'), now))
        assertFalse(TrailMath.resumeAfterRecording(DoingMark(now - 10 * 60_000L, Doing.STILL, 'g'), now))
        assertFalse(TrailMath.resumeAfterRecording(DoingMark(now - 45 * 60_000L, Doing.WALK, 'g'), now))
    }

    @Test fun c100StillFixesAreArmedAgainAfterARestart() {
        val now = at(today, 9, 0).toEpochMilli()
        assertTrue(StayMath.rearmAtBoot(null, now))
        assertTrue(StayMath.rearmAtBoot(DoingMark(now - 5 * 60_000L, Doing.STILL, 'g'), now))
        // a move long ago with no change since: the phone has settled
        assertTrue(StayMath.rearmAtBoot(DoingMark(now - 2 * 3_600_000L, Doing.WALK, 'g'), now))
        // on the move just before the restart: the next change to still arms it
        assertFalse(StayMath.rearmAtBoot(DoingMark(now - 5 * 60_000L, Doing.RUN, 'g'), now))
    }

    // ---------------------------------------------------------------- P-65: the score's usual on SLEEP

    @Test fun p65SleepTabUsesThePagesUsualFromStoredScoresOnlyWithSevenNights() {
        val def = Metrics.byKey.getValue("sleepScore")
        val six = (1L..6L).associate { today.minusDays(it) to (80.0 + it) }
        // under 7 scored nights: no range, the score's own word (never a made-up range)
        assertNull(SeriesData.usualOn(def, six, today, emptySet()))
        assertEquals("very good · Air Live's own", sleepScoreVerdictFor(88, six))
        // 7 or more: the very range the score page shows (SeriesData.usual at that night over the same stored scores)
        val scores = (1L..20L).associate { today.minusDays(it) to (78.0 + (it * 7 % 12)) } + (today to 88.0)
        val tab = SeriesData.usualOn(def, scores, today, emptySet())
        assertNotNull(tab)
        val page = SeriesData.of(def, emptyList(), scores.mapValues { mapOf("sleepScore" to it.value) }, today)!!
        assertEquals(page.usual(page.size - 1, emptySet()), tab)
        val v = sleepScoreVerdictFor(88, scores)
        assertEquals(Fmt.vsUsual(88.0, tab!!.first, tab.second), v)
        assertTrue(v, v.contains("usual") || v.startsWith("normal for you"))
        // a past night's usual never reads nights after it
        assertEquals(SeriesData.usualOn(def, scores.filterKeys { it.isBefore(today.minusDays(3)) }, today.minusDays(3), emptySet()),
            SeriesData.usualOn(def, scores, today.minusDays(3), emptySet()))
    }

    private fun sleepScoreVerdictFor(score: Int, scores: Map<LocalDate, Double>): String = sleepScoreVerdict(score, scores, today)

    // ---------------------------------------------------------------- P-66: the sample's live values agree

    @Test fun p66SampleLiveSecondAndMinuteBothRead67() {
        assertEquals(Sample60.CALM, Sample60.calm.last())
        assertEquals(Sample60.CALM, Sample60.calm.takeLast(60).average().roundToInt())
        assertTrue(Sample60.calm.all { it in 64..70 })
    }

    // ---------------------------------------------------------------- P-67: one zone naming, active from

    @Test fun p67OneZoneNameEverywhereAndActiveFromOnHeart() {
        assertEquals("Zone 4 · Threshold", zoneName(4))
        assertEquals("Zone 5 · Peak", zoneName(5))
        assertEquals("Below zones", zoneName(0))
        assertEquals("Zone 1 · Warm-up from 122", zoneFrom(1, 122))
        assertFalse(ZONE_WORDS.any { it.equals("max", ignoreCase = true) })
        val z = Sample34.zones
        val a = ActiveRule.from(z, ActiveRule.MODERATE)
        assertTrue("active starts under zone 1 in the sample", a < z.bounds[0])
        assertEquals("Active minutes count from $a bpm, under zone 1 too", activeFromWords(z))
        // a minute between the two is below zones on HEART and active on WORKOUTS: both now say so
        val b = a + 1
        assertEquals(0, z.zoneOf(b))
        assertEquals(1, ActiveRule.points(b, z))
    }

    // ---------------------------------------------------------------- P-73: the sample's contradictions

    @Test fun p73RestingValuesAreWholeAndRanksCompareAsShown() {
        assertTrue(Sample34.days.mapNotNull { it.rest }.all { it == Math.round(it).toDouble() })
        assertTrue(Sample31.days.mapNotNull { it.rest }.all { it == Math.round(it).toDouble() })
        // two days that print "58" are the same value, never "no other day has the same value"
        val d = mapOf(today to 58.2, today.minusDays(1) to 57.8, today.minusDays(2) to 56.0, today.minusDays(3) to 60.0)
        val raw = Ranks.rank(d, today, false)
        val shown = Ranks.rank(d, today, false, shown = { "${it.roundToInt()} bpm" })
        assertEquals(0, raw.same)
        assertEquals(1, shown.same)
        assertEquals(1, shown.below)
        assertEquals(1, shown.above)
    }

    @Test fun p73MorningMomentIsBuiltFromItsOwnClock() {
        val st = RedMoments.morning
        val cut = BS.at(8, 10).instant()
        val h = st.history!!
        listOfNotNull(h.newest, h.stepsNewest, h.hrNewest, h.readAt).forEach { assertFalse("$it after 08:10", it.isAfter(cut)) }
        // the streak counts today only once its goal is reached: at 08:10 it is not
        val rec = st.insight!!.records!!
        val todaySteps = st.insight!!.year.first { it.date == RedMoments.today }.steps ?: 0
        assertTrue(todaySteps < rec.goal)
        assertEquals(Insights.records(st.insight!!.year, RedMoments.today, goal = rec.goal)!!.current, rec.current)
        val evening = RedSample.full.insight!!.records!!
        assertTrue("the evening counts today, the morning does not", rec.current <= evening.current)
    }
}

package app.small.airlive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Critic round 6, group 4 (fork D): the C-148 service and Heart-test leftovers, the C-149 alarm and widget sleep items, and
 * the C-150 copy, drawing and test gaps of its files. Made-up values only.
 */
class R60_R6Group4dTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 11) // a Friday
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private val src = File("src/main/java/app/small/airlive")
    private fun read(f: String) = File(src, f).readText(Charsets.UTF_8)

    // ---------------------------------------------------------------- C-148: the morning brief

    @Test fun c148ADaytimeAlarmNeverMovesTheMorningBrief() {
        val plan = BedPlan(22 * 60 + 30, 7 * 60, 480, 0, 30, 10, 0)
        // 09:00, a 15:00 alarm: 6 h off (under the 8 h need) and 8 h from the usual wake: not tonight's, the plan stands
        assertEquals(plan, Brief.withAlarm(plan, ms(d, 15), ms(d, 9), zone))
        // 20:00, tomorrow's 15:00 alarm (19 h off) is the wake, but the morning brief stays 30 min after the usual 07:00
        val pm = Brief.withAlarm(plan, ms(d.plusDays(1), 15), ms(d, 20), zone)!!
        assertTrue(pm.alarm)
        assertEquals(15 * 60, pm.wakeMin)
        assertEquals(7 * 60, PingKeys.morningWake(pm))
        assertEquals(7 * 60 + 30, PingKeys.amAt(emptyMap(), pm))
        // a morning alarm still moves it
        val am = Brief.withAlarm(plan, ms(d.plusDays(1), 6), ms(d, 21), zone)!!
        assertEquals(6 * 60 + 30, PingKeys.amAt(emptyMap(), am))
        // the time the user set wins over both
        assertEquals(8 * 60, PingKeys.amAt(mapOf(PingKeys.H10_AM_AT to "480"), pm))
    }

    @Test fun c148ReArmingOnOpenNeverPushesTodaysPendingBriefToTomorrow() {
        val at = 7 * 60 + 30
        // opened at 07:45 with today's brief not sent: it goes in a minute, not tomorrow at 07:30
        assertEquals(ms(d, 7, 45) + 60_000L, Brief.amNext(ms(d, 7, 45), at, zone, null))
        assertEquals(ms(d, 7, 45) + 60_000L, Brief.amNext(ms(d, 7, 45), at, zone, d.minusDays(1)))
        // already sent today: tomorrow
        assertEquals(ms(d.plusDays(1), 7, 30), Brief.amNext(ms(d, 7, 45), at, zone, d))
        // over 3 h late (11:00): tomorrow, never a stale "morning brief" near noon
        assertEquals(ms(d.plusDays(1), 7, 30), Brief.amNext(ms(d, 11), at, zone, null))
        // before its time: today's
        assertEquals(ms(d, 7, 30), Brief.amNext(ms(d, 6), at, zone, null))
        // the alarm's own run marks the day sent (so a brief with nothing to say never re-arms every minute) and the
        // re-arm reads it
        val a = read("OutPingAndroid.kt")
        assertTrue(a.contains("Out.setPref(PingKeys.H10_AM_SENT"))
        assertTrue(a.contains("Brief.amNext("))
    }

    // ---------------------------------------------------------------- C-148: the trail

    @Test fun c148TheTrailResumesOncePerWalkNotOnEveryOpen() {
        val walk = DoingMark(ms(d, 10), Doing.WALK, 'a')
        // within 30 min of a walk mark and no stop since: resume
        assertTrue(Trails.resumes(walk, ms(d, 10, 20), 0L))
        // the trail stopped itself for not moving after that mark: an open does not restart the GPS
        assertFalse(Trails.resumes(walk, ms(d, 10, 25), ms(d, 10, 15)))
        // a new walk after that stop: it resumes again
        assertTrue(Trails.resumes(DoingMark(ms(d, 10, 20), Doing.WALK, 'a'), ms(d, 10, 25), ms(d, 10, 15)))
        // over 30 min, or a still mark: never
        assertFalse(Trails.resumes(walk, ms(d, 10, 31), 0L))
        assertFalse(Trails.resumes(DoingMark(ms(d, 10), Doing.STILL, 'a'), ms(d, 10, 5), 0L))
        // the open's resume (it reads doing.csv) runs off the main thread
        assertTrue(read("Engine.kt").contains("Thread { try { Trails.resume(app, \"open\") }"))
        // the not-moving stop is written down; a called-off trail clears it
        val t = read("Trails.kt")
        assertTrue(t.contains("Trails.markStillStop(this, now)"))
        assertTrue(t.contains("Trails.markStillStop(this, 0L)"))
    }

    @Test fun c148WalksThatRecordByThemselvesKeepBarometerRows() {
        // round 7 C-148 (R60_R7MTest): each fix takes its own reading (BaroFeed), no longer only the newest one (baroRow)
        val t = ms(d, 9)
        assertEquals("$t,1013.25", BaroFeed.row(t, 1013.25f))
        assertEquals(listOf(t to 1013.25f), BaroFeed().onFix(t + 2_000L, listOf(t to 1013.25f)))
        // a reading over 10 s from the fix, or under 5 s after the last row: none
        assertEquals(emptyList<Pair<Long, Float>>(), BaroFeed().onFix(t + 11_000L, listOf(t to 1013.25f)))
        val f = BaroFeed()
        f.onFix(t, listOf(t - 3_000L to 1013.0f))
        assertEquals(emptyList<Pair<Long, Float>>(), f.onFix(t + 1_000L, listOf(t - 3_000L to 1013.0f, t to 1013.25f)))
        assertEquals(emptyList<Pair<Long, Float>>(), BaroFeed().onFix(t, emptyList()))
        // a recording's fixes write them to the day's hpa file
        assertTrue(read("Trails.kt").contains("baroFeed.onFix(p.t, RecBaro.recent())"))
        assertTrue(read("RecBaro.kt").contains("fun recent()"))
    }

    @Test fun c148ASavedStepDownKeepsItsTime() {
        assertEquals(0L to false, HeatRule.steppedSeed(false, 123L, 999L))
        // saved by an earlier process: kept, not re-seeded to now
        assertEquals(123L to false, HeatRule.steppedSeed(true, 123L, 999L))
        // stepped with nothing saved (6.0.0): now, and written back
        assertEquals(999L to true, HeatRule.steppedSeed(true, 0L, 999L))
        assertTrue(read("HeatAndroid.kt").contains("HeatRule.steppedSeed("))
    }

    @Test fun c148AThrowInAutoRecNeverSkipsTheTrail() {
        assertTrue(Regex("""try \{ AutoRec\.onMarks\(""").containsMatchIn(read("DoingReceiver.kt")))
    }

    // ---------------------------------------------------------------- C-148: Setup and the privacy page

    @Test fun c148TheLocationRowSaysTheBandNeedsItOnAndroid8To11() {
        for (sdk in 26..30) assertEquals(Perm.LOCATION_BAND, Perm.LOCATION.lineFor(sdk))
        assertEquals("Draw your routes and your day's trail", Perm.LOCATION.lineFor(31))
        assertEquals(Perm.ACTIVITY.lineFor(29), Perm.ACTIVITY.lineFor(31))
        assertTrue(Perm.LOCATION_BAND.contains("band"))
        for (t in listOf("LangHi.kt", "LangTe.kt", "LangUr.kt")) assertTrue(t, read(t).contains("\"" + Perm.LOCATION_BAND + "\""))
        assertTrue(read("SetupCtl.kt").contains("PermSdk.now = Build.VERSION.SDK_INT"))
    }

    @Test fun c148ThePrivacyPageWearsTheAppsLook() {
        assertEquals(AirLook.REDLINE, PrivacyLook.look)
        assertTrue(read("PrivacyActivity.kt").contains("look = PrivacyLook.look"))
    }

    // ---------------------------------------------------------------- C-148: Heart-test leftovers

    @Test fun c148ARefusalShowsOnItsOwnTestOnly() {
        val u = LabUi(refused = "No band connected.", refusedKind = "calm")
        assertEquals("No band connected.", u.refusal("calm"))
        assertNull(u.refusal("hiit"))
        assertNull(LabUi().refusal("calm"))
        assertTrue(read("ClearLab.kt").contains("s.lab.refusal(id)"))
        for (f in listOf("ClearLab.kt", "ClearArcade.kt", "ClearStrength.kt")) assertFalse(f, read(f).contains("s.lab.refused?."))
    }

    @Test fun c148TimeToCalmsRowSaysItIsTheLastSpike() {
        assertTrue(read("ClearLab.kt").contains("(if (k.id == \"calm\") \"Last spike, \" else \"\")"))
    }

    @Test fun c148AFailedVoiceIsSaid() {
        assertTrue(LabVoice.ok(true, 0))
        assertTrue(LabVoice.ok(true, 1))
        assertFalse(LabVoice.ok(false, 0))
        assertFalse(LabVoice.ok(true, -1)) // LANG_MISSING_DATA
        assertFalse(LabVoice.ok(true, -2)) // LANG_NOT_SUPPORTED
        assertTrue(LabUi().voiceOk)
        assertTrue(read("Lab.kt").contains("set(publish.copy(voiceOk = false))"))
        assertTrue(read("ClearLab.kt").contains("if (!s.lab.voiceOk) { ToneLine(\"This phone has no voice for its language"))
    }

    @Test fun c148AnotherTestRunningLinksToIt() {
        val link = "CardAction(\"Open\") { nv.open(\"test:\$k\") }"
        for (f in listOf("ClearLab.kt", "ClearArcade.kt", "ClearStrength.kt")) {
            val s = read(f)
            if (s.contains("Another test is running")) assertTrue(f, s.contains(link))
        }
    }

    @Test fun c148ACameraAllowedLaterIsNoticedOnReturn() {
        assertEquals(true to false, CamPerm.onResume(true, true))
        assertEquals(false to true, CamPerm.onResume(true, false))
        assertEquals(false to false, CamPerm.onResume(false, false))
        assertEquals(true to false, CamPerm.onResume(false, true))
        val fx = read("ClearShowFx.kt")
        assertTrue(fx.contains("Lifecycle.Event.ON_RESUME && !inspection"))
        assertTrue(fx.contains("CamPerm.onResume(refused, "))
    }

    // ---------------------------------------------------------------- C-149

    @Test fun c149AnAlarmSoonerThanTheNeedIsNotTonightsWake() {
        // 10:00, a 12:00 alarm, usual wake 07:00: a daytime alarm; the usual wake is tonight's (never "lights out 5 h ago")
        val o = Eve.opportunity(ms(d, 12), 450, null, 7 * 60, 10, ms(d, 10), zone)!!
        assertFalse(o.fromAlarm)
        assertEquals(ms(d.plusDays(1), 7), o.wakeAt)
        // 01:30, a 06:30 alarm (5 h off, under the need) near the usual 07:00: a late night; the alarm is the wake
        val late = Eve.opportunity(ms(d, 6, 30), 450, null, 7 * 60, 10, ms(d, 1, 30), zone)!!
        assertTrue(late.fromAlarm)
        assertEquals(ms(d, 6, 30), late.wakeAt)
        // no usual wake: a sooner alarm counts in the morning only
        assertNull(Brief.tonightAlarm(ms(d, 15), 450, null, ms(d, 10), zone))
        assertEquals(ms(d, 6, 30), Brief.tonightAlarm(ms(d, 6, 30), 450, null, ms(d, 1, 30), zone))
        // far enough off for the need: always, whatever the usual wake
        assertEquals(ms(d.plusDays(1), 6), Brief.tonightAlarm(ms(d.plusDays(1), 6), 450, 11 * 60, ms(d, 21), zone))
        // the 3 h nearness wraps round midnight: a 23:30 alarm near a 01:00 usual wake
        assertEquals(ms(d, 23, 30), Brief.tonightAlarm(ms(d, 23, 30), 450, 60, ms(d, 20), zone))
    }

    @Test fun c149TheWidgetSleepRingAppliesNightEdits() {
        val start = d.minusDays(1).atTime(23, 0).atZone(zone).toInstant()
        val end = d.atTime(7, 0).atZone(zone).toInstant()
        val day = BandDay(source = "org.example.band", excluded = emptyMap(), sleepMin = 420, sleepStart = start, sleepEnd = end, readAt = end)
        // no edit: the band's own night
        val raw = WidgetSleep.of(day, emptyMap(), zone)!!
        assertEquals(420, raw.asleep)
        assertEquals(start, raw.start)
        // the bed time corrected to 23:30: the ring starts at 23:30 and counts the part of the night kept
        val e = NightEdit(DayClock.dayOf(end, zone), start.toEpochMilli() + 30 * 60_000L, end.toEpochMilli(), start.toEpochMilli(), end.toEpochMilli(), ms(d, 9))
        val ed = WidgetSleep.of(day, mapOf(e.date to e), zone)!!
        assertEquals(start.plusSeconds(1800), ed.start)
        assertEquals(end, ed.end)
        assertEquals(Math.round(420 * 450 / 480.0).toInt(), ed.asleep)
        // an edit for another night is not applied
        assertEquals(420, WidgetSleep.of(day, mapOf(e.date.minusDays(1) to e.copy(date = e.date.minusDays(1))), zone)!!.asleep)
        assertNull(WidgetSleep.of(null, emptyMap(), zone))
        assertTrue(read("OutSurf.kt").contains("sleepMin = sl?.asleep, sleepFrom = sl?.start?.toEpochMilli(), sleepTo = sl?.end?.toEpochMilli()"))
    }

    // ---------------------------------------------------------------- C-150

    @Test fun c113CoversEveOpportunityToo() {
        // Friday 21:00, a Monday 07:00 alarm: not tonight's wake; the usual 06:45 is
        val far = Eve.opportunity(ms(d.plusDays(3), 7), 450, Fall(15, true, 5), 6 * 60 + 45, 10, ms(d, 21), zone)!!
        assertFalse(far.fromAlarm)
        assertEquals(ms(d.plusDays(1), 6, 45), far.wakeAt)
        assertTrue(Eve.sentence(far, ms(d, 21), zone).startsWith("No alarm for tonight"))
        // tomorrow 06:00 (9 h off): the alarm is the wake, lights out = wake - need - the usual time to fall asleep
        val near = Eve.opportunity(ms(d.plusDays(1), 6), 450, Fall(15, true, 5), 6 * 60 + 45, 10, ms(d, 21), zone)!!
        assertTrue(near.fromAlarm)
        assertEquals(ms(d.plusDays(1), 6) - (450 + 15) * 60_000L, near.lightsOut)
        // no plan with neither an alarm for tonight nor a usual wake
        assertNull(Eve.opportunity(ms(d.plusDays(3), 7), 450, null, null, 0, ms(d, 21), zone))
        // Brief's plan and Eve's card take the same alarm
        val plan = BedPlan(22 * 60 + 30, 6 * 60 + 45, 450, 0, 15, 10, 0)
        assertEquals(6 * 60, Brief.withAlarm(plan, ms(d.plusDays(1), 6), ms(d, 21), zone)!!.wakeMin)
        assertEquals(plan, Brief.withAlarm(plan, ms(d.plusDays(3), 7), ms(d, 21), zone))
    }

    @Test fun c150ZoneWordsFollowTheMaximumInUse() {
        assertTrue(ZoneSource.words(Zones(40, 60)).startsWith("220 − age"))
        assertTrue(ZoneSource.words(Zones(40, 60, realMax = 192)).startsWith("your measured maximum"))
        assertTrue(ZoneSource.words(Zones(40, 60, threshold = 170)).startsWith("your threshold heart rate"))
        assertFalse(read("ClearGames.kt").contains("Zone bands come from your zones (220 − age"))
        val w = Explain.NUMS.first { it.id == "reserve" }.weak
        assertTrue(w.startsWith("It rests on the maximum in use"))
    }

    @Test fun c150NightSkyNamesItsCaps() {
        // the caps the words name: 16 deep, 18 light, 14 REM, 24 grey
        assertArrayEquals(intArrayOf(16, 18, 14, 0), NightSky.counts(NightIn(d, 800, 200, 400, 200, 30)))
        assertArrayEquals(intArrayOf(0, 0, 0, 24), NightSky.counts(NightIn(d, 800, null, null, null, null)))
        // and the times they are reached at: 1 h 36 m deep, 4 h 30 m light, 2 h 20 m REM, 6 h unstaged
        assertArrayEquals(intArrayOf(16, 18, 14, 0), NightSky.counts(NightIn(d, 500, 96, 270, 140, 0)))
        assertArrayEquals(intArrayOf(0, 0, 0, 24), NightSky.counts(NightIn(d, 360, null, null, null, null)))
        val how = read("ClearShowViz.kt")
        assertTrue(how.contains("at most 16 deep, 18 light and 14 REM dots (24 grey), so past about 1 h 36 m deep, 4 h 30 m light or 2 h 20 m REM (6 h asleep without stages)"))
        assertFalse(how.contains("A longer night spreads wider"))
    }

    @Test fun c150LiquidRingsBuildTheirPathsOnce() {
        val s = read("ClearShow.kt")
        val body = s.substringAfter("DrawScope.drawVessel(").substringBefore("\n}")
        assertTrue(body.length > 500)
        assertFalse("no new Path in a frame", body.contains("Path()"))
        assertFalse("no new PathEffect in a frame", body.contains("dashPathEffect("))
        assertTrue(s.contains("remember { List(3) { VesselPaths() } }"))
    }

    @Test fun c150FatLossPointersNameRedlinePlaces() {
        val g = read("ClearDayGames.kt")
        assertFalse(g.contains("Fat loss > Fasting"))
        assertFalse(g.contains("Fat loss's band"))
        assertTrue(g.contains("(MOVE > Eating and fasting)"))
        assertTrue(g.contains("Start the clock with Last bite in MOVE > Eating and fasting."))
        assertTrue(g.contains("HEART > Heart alerts > Zone coach"))
        // the places exist in REDLINE
        assertTrue(read("RedlineToday.kt").contains("RlDeep(\"Eating and fasting\""))
        assertTrue(read("RedlineHeart.kt").contains("RlDeep(\"Heart alerts\""))
        assertTrue(read("ClearHeart.kt").contains("Section(\"Zone coach\")"))
    }
}

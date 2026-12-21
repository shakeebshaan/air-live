package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * Critic round 7, fork M: the round-6 partly rows C-130 (the widget's steps while the floating heart holds the tick),
 * C-148 (barometer rows for a screen-off batch, the running test's state across a kill, one morning brief a day) and
 * C-149 (a sooner alarm after the user is up, the widget's sleep ring from the day line). Made-up values only.
 */
class R60_R7MTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 15) // a Tuesday
    private fun ms(day: LocalDate, h: Int, m: Int = 0, s: Int = 0): Long = day.atTime(h, m, s).atZone(zone).toInstant().toEpochMilli()
    private val src = File("src/main/java/app/small/airlive")
    private fun read(f: String) = File(src, f).readText(Charsets.UTF_8)

    // ---------------------------------------------------------------- C-130: the widget never steps back

    @Test fun c130TheWidgetKeepsItsNewerStepsWhileTheFloatingHeartHoldsTheTick() {
        // the engine's band steps date from the last app open (4,300); the widget's 30-min background read says 6,000
        val engine = LiveSnap(at = ms(d, 10), steps = 4_300)
        val widget = LiveSnap(at = ms(d, 9, 20), steps = 6_000, stepsAt = ms(d, 9, 50))
        val held = engine.keepingSteps(widget, visible = false, zone = zone)
        assertEquals(6_000L, held.steps)
        assertEquals(ms(d, 9, 50), held.stepsAt)
        // each later tick keeps it (the snapshot pushed is the next tick's stored one): 6,000 -> 6,000, never 4,300
        var stored = held
        for (k in 1..5) {
            stored = LiveSnap(at = ms(d, 10, k), steps = 4_300).keepingSteps(stored, false, zone)
            assertEquals(6_000L, stored.steps)
        }
        // the engine's own count passing it (phone steps while held) wins
        assertEquals(6_100L, LiveSnap(at = ms(d, 10, 6), steps = 6_100).keepingSteps(stored, false, zone).steps)
        // on screen the engine reads Health Connect itself: its number is the pages' number
        assertEquals(4_300L, engine.keepingSteps(widget, visible = true, zone = zone).steps)
        // another lived day's read never fills today's ring
        assertEquals(4_300L, engine.keepingSteps(widget.copy(at = ms(d.minusDays(1), 22), stepsAt = ms(d.minusDays(1), 22)), false, zone).steps)
        // no engine steps yet: the stored ones
        assertEquals(6_000L, engine.copy(steps = null).keepingSteps(widget, false, zone).steps)
        // nothing stored, or a demo sample: unchanged
        assertEquals(engine, engine.keepingSteps(null, false, zone))
        assertEquals(engine, engine.keepingSteps(widget.copy(sample = true), false, zone))
        // the tick and the snapshot the widgets read both keep it (red at 49053481: both took the engine's alone)
        val s = read("OutSurf.kt")
        assertTrue(s.contains("LiveSnap.of(s, now).keepingSteps(snap, Engine.peek()?.isVisible() == true, ZoneId.systemDefault())"))
        assertTrue(s.contains("LiveSnap.of(e.ui, now).keepingSteps(snap, e.isVisible(), ZoneId.systemDefault())"))
    }

    // ---------------------------------------------------------------- C-148 (1): barometer rows for a screen-off batch

    /** A recording's readings, one a second from [from] to [to] (a slow rise of 0.01 hPa a second). */
    private fun baro(from: Long, to: Long): List<Pair<Long, Float>> = (from..to step 1_000L).map { it to (1_000f + (it - from) / 100_000f) }

    @Test fun c148EachFixOfAScreenOffBatchGetsItsOwnReading() {
        val t0 = ms(d, 9)
        val readings = baro(t0 - 5_000L, t0 + 121_000L)
        // a 2-min batch: 25 fixes 5 s apart handed over at once, after the readings
        val fixes = (0..24).map { t0 + it * 5_000L }
        val feed = BaroFeed()
        val rows = fixes.flatMap { feed.onFix(it, readings) }
        assertEquals(25, rows.size)
        for ((f, r) in fixes.zip(rows)) assertTrue(kotlin.math.abs(f - r.first) <= 1_000L)
        // round 6's rule (only a fix within 10 s of the newest reading) gave 2 of 25: under Height.profile's 50 % line
        assertEquals(2, fixes.count { kotlin.math.abs(it - readings.last().first) <= 10_000L })
        // the hill profile now reads the barometer (no GPS height in these fixes: without it there would be no profile)
        val pts = fixes.mapIndexed { i, t -> Pt(t, 0.01 * i / 100, 0.0) }
        assertTrue(Height.profile(pts, rows).isNotEmpty())
        assertTrue(Height.profile(pts, rows.filter { kotlin.math.abs(it.first - readings.last().first) <= 10_000L }).isEmpty())
    }

    @Test fun c148AFixWaitsForAReadingHandedOverLater() {
        val t0 = ms(d, 9)
        val feed = BaroFeed()
        // the batch's fixes come before its readings: they wait
        assertEquals(emptyList<Pair<Long, Float>>(), feed.onFix(t0, baro(t0 - 60_000L, t0 - 30_000L)))
        assertEquals(emptyList<Pair<Long, Float>>(), feed.onFix(t0 + 5_000L, baro(t0 - 60_000L, t0 - 30_000L)))
        // the next fix comes with them: all three get their rows, oldest first
        val rows = feed.onFix(t0 + 10_000L, baro(t0 - 60_000L, t0 + 12_000L))
        assertEquals(listOf(t0, t0 + 5_000L, t0 + 10_000L), rows.map { it.first })
        // a reading already past a fix with none near it: no row will come, it stops waiting
        val f2 = BaroFeed()
        val gap = baro(t0 - 30_000L, t0 - 20_000L) + baro(t0 + 20_000L, t0 + 30_000L)
        assertEquals(emptyList<Pair<Long, Float>>(), f2.onFix(t0, gap))
        assertEquals(listOf(t0 + 25_000L), f2.onFix(t0 + 25_000L, gap).map { it.first })
        // no barometer on the phone: nothing, and the waiting list stays bounded
        val f3 = BaroFeed()
        for (k in 0 until 1_000) assertEquals(emptyList<Pair<Long, Float>>(), f3.onFix(t0 + k * 1_000L, emptyList()))
        // rows keep the trail's 5 s spacing
        val f4 = BaroFeed()
        val dense = (0..9).flatMap { f4.onFix(t0 + it * 1_000L, baro(t0 - 5_000L, t0 + 20_000L)) }
        assertEquals(listOf(t0, t0 + 5_000L), dense.map { it.first })
    }

    @Test fun c148AReadingKeepsItsOwnTime() {
        val now = ms(d, 9, 2)
        val elapsed = 500_000_000_000L
        // handed over 90 s after it was read: it keeps its own time
        assertEquals(now - 90_000L, BaroTime.of(now, elapsed, elapsed - 90_000_000_000L))
        assertEquals(now, BaroTime.of(now, elapsed, elapsed))
        // an event on another clock (from the future, or older than 5 min): now
        assertEquals(now, BaroTime.of(now, elapsed, elapsed + 1_000_000L))
        assertEquals(now, BaroTime.of(now, elapsed, elapsed - 6 * 60_000_000_000L))
        // the recording reads it so, and the day's trail takes each fix's own reading (red at 49053481: RecBaro.latest)
        val r = read("RecBaro.kt")
        assertTrue(r.contains("BaroTime.of(System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos(), e.timestamp)"))
        assertTrue(r.contains("keep(t to v)"))
        val t = read("Trails.kt")
        assertTrue(t.contains("baroFeed.onFix(p.t, RecBaro.recent())"))
        assertFalse(t.contains("RecBaro.latest"))
        // no new sensor, timer or wake lock: the feed runs only on the fixes the recording hands over
        val feed = t.substringAfter("class BaroFeed {").substringBefore("\n}\n")
        for (w in listOf("registerListener", "Handler", "postDelayed", "WakeLock", "Thread")) assertFalse(w, feed.contains(w))
    }

    // ---------------------------------------------------------------- C-148 (2): the running test across a kill

    @Test fun c148TheRunningTestsStateRoundTrips() {
        val l = LabLive("intervals", "150,120", ms(d, 10, 5), "at round 3", ms(d, 10, 17, 30))
        assertEquals(l, LabLive.parse(l.line()))
        assertNull(LabLive.parse(null))
        assertNull(LabLive.parse("garbage"))
        assertNull(LabLive.parse("1||1|2|x|y"))
        // a session tag with the file's separator stays one field
        val s = LabLive("session", "a|b", 1L, "during the session", 2L)
        assertEquals("a b", LabLive.parse(s.line())!!.arg)
        // its step, from each test's view
        assertEquals("during the session", LabLive.stepOf(SessionRun(phase = 0)))
        assertEquals("in the after part", LabLive.stepOf(SessionRun(phase = 1)))
        assertEquals("at round 3", LabLive.stepOf(IntervalRun(round = 3)))
        assertEquals("warming up", LabLive.stepOf(WarmRun(phase = WarmPhase.WARMING)))
        assertEquals("at working level", LabLive.stepOf(WarmRun(phase = WarmPhase.WORKING)))
        assertEquals("cooling down", LabLive.stepOf(WarmRun(phase = WarmPhase.COOLING)))
        val b = WalkToRun.week(3)
        assertEquals("week 3 session 2, block 5 of ${b.size}", LabLive.stepOf(WalkRunRun(week = 3, n = 2, blocks = b, index = 4)))
        assertEquals("", LabLive.stepOf(null))
        // written at a new step, or once a minute: never each second
        assertTrue(LabLive.due(null, "", 0L))
        assertFalse(LabLive.due(l, "at round 3", l.seen + 59_000L))
        assertTrue(LabLive.due(l, "at round 3", l.seen + 60_000L))
        assertTrue(LabLive.due(l, "at round 4", l.seen + 1_000L))
    }

    @Test fun c148AKilledTestLeavesAStoppedRecordOnItsScreen() {
        val l = LabLive("intervals", "150,120", ms(d, 10, 5), "at round 3", ms(d, 10, 17, 30))
        val r = LabLive.record(l)
        assertEquals(LabLive.KEY, r.key)
        assertEquals(l.start, r.t)
        assertEquals(12.0, r.value, 0.0)
        // it survives lab.csv (its comma becomes the file's ';')
        val back = LabResult.parse(r.line())!!
        val words = "Interval trainer started Tue 10:05 and stopped (Air Live was closed) after at least 12\u00A0min, at round 3. Nothing from it was kept."
        assertEquals(words, LabLive.words(back, zone))
        assertEquals(words, LabLive.note(listOf(back), "intervals", zone))
        // the test's screen says it under Start (the phone's own time zone), on that test only, until a later result of that test
        assertEquals(LabLive.note(listOf(back), "intervals"), LabUi(results = listOf(back)).refusal("intervals"))
        assertNotNull(LabUi(results = listOf(back)).refusal("intervals"))
        assertNull(LabUi(results = listOf(back)).refusal("warmup"))
        assertNull(LabUi(results = listOf(back, LabResult(ms(d, 18), "lab.intervals", 40.0))).refusal("intervals"))
        // a refusal of its own still comes first
        assertEquals("No band connected.", LabUi(results = listOf(back), refused = "No band connected.", refusedKind = "intervals").refusal("intervals"))
        assertNull(LabUi().refusal("intervals"))
        // a session names its tag; under a minute says so
        val sw = LabLive.words(LabLive.record(LabLive("session", "cold shower", ms(d, 7), "during the session", ms(d, 7, 0, 40))), zone)!!
        assertTrue(sw, sw.startsWith("Session (cold shower) started Tue 07:00 and stopped (Air Live was closed) after under a minute, during the session."))
        assertNull(LabLive.words(LabResult(1L, "lab.intervals", 1.0), zone))
        // not a number: no chart, no day value, no history of its own
        assertFalse(LabMetrics.byKey.containsKey(LabLive.KEY))
        assertTrue(LabMetrics.byDay(listOf(back), zone).isEmpty())
    }

    @Test fun c148AKilledWalkToRunIsAStoppedSessionAndThePlanStays() {
        val plan = WalkPlan(week = 3, passed = 1)
        val l = LabLive("walkrun", "", ms(d, 8), "week 3 session 2, block 5 of 13", ms(d, 8, 9, 30))
        val s = LabLive.walkSession(l, plan)
        assertEquals(WalkVerdict.STOPPED, s.verdict)
        assertEquals(3, s.week)
        assertEquals(2, s.n)
        assertEquals(570, s.secs)
        val after = WalkToRun.record(plan, s)
        assertEquals(3, after.week)
        assertEquals(1, after.passed)
        assertEquals(listOf(s), after.sessions)
        assertTrue(WalkToRun.why(s).startsWith("Stopped after"))
    }

    @Test fun c148TheLabWritesTheStateAndReadsItAtTheNextStart() {
        val lab = read("Lab.kt")
        // written at the start of a screen-off test, at each step / minute inside its own ticker, gone when it ends
        assertTrue(lab.contains("val l = LabLive(kind, arg, t0, LabLive.stepOf(publish.run), t0)"))
        assertTrue(lab.contains("if (!t.done) { keepLive(t, now); main.postDelayed(this, 1_000) }"))
        assertTrue(lab.contains("clearLive() // round 7 C-148"))
        // read once at the next start: the record, and a walk-to-run session in its plan once the plan is read
        assertTrue(lab.contains("LabLive.parse(it.zText())"))
        assertTrue(lab.contains("kept = kept + r"))
        assertTrue(lab.contains("if (!Out.state.measure.ready) return@let"))
        assertTrue(lab.contains("MeasurePart.sessionDone(LabLive.walkSession(l, plan))"))
        // no timer of its own (battery): the state is written only from the running test's ticker
        val keep = lab.substringAfter("private fun keepLive(").substringBefore("\n    }\n")
        for (w in listOf("postDelayed", "Handler", "Thread", "WakeLock")) assertFalse(w, keep.contains(w))
    }

    // ---------------------------------------------------------------- C-148 edge: one morning brief a day

    @Test fun c148ABriefSentTodayIsNeverSentAgainForALaterAlarm() {
        // sent at 06:30 after a 06:00 alarm; at 06:40, before the usual 07:00 wake, the user sets a 09:00 alarm (back to sleep)
        val plan = BedPlan(23 * 60, 7 * 60, 480, 0, 30, 10, 0)
        val moved = Brief.withAlarm(plan, ms(d, 9), ms(d, 6, 40), zone)!!
        assertTrue(moved.alarm)
        val at = PingKeys.amAt(emptyMap(), moved)
        assertEquals(9 * 60 + 30, at)
        // today's brief already went: tomorrow's (red at 49053481: today 09:30, a second "morning brief")
        assertEquals(ms(d.plusDays(1), 9, 30), Brief.amNext(ms(d, 6, 40), at, zone, d))
        // the critic's case: sent 07:30, a 10:00 alarm set at 08:00
        assertEquals(ms(d.plusDays(1), 10, 30), Brief.amNext(ms(d, 8), 10 * 60 + 30, zone, d))
        // not sent today: today's, as before
        assertEquals(ms(d, 9, 30), Brief.amNext(ms(d, 6, 40), at, zone, d.minusDays(1)))
        assertEquals(ms(d, 6, 41), Brief.amNext(ms(d, 6, 40), 6 * 60 + 30, zone, null))
        assertTrue(Brief.amDue(null, d))
        assertTrue(Brief.amDue(d.minusDays(1), d))
        assertFalse(Brief.amDue(d, d))
        // an alarm armed earlier that fires after today's brief went sends nothing
        val a = read("OutPingAndroid.kt")
        assertTrue(a.contains("if (Brief.amDue(sentOn, day)) {"))
    }

    // ---------------------------------------------------------------- C-149 (1): a sooner alarm after the user is up

    @Test fun c149ASoonerAlarmIsTonightsWakeOnlyBeforeHeIsUp() {
        val fall = Fall(25, true, 5)
        // a 13:30 waker at 14:00 with a 16:00 alarm: a reminder, not tonight's wake (was "lights out 07:05, 6 h 55 m ago")
        val pm = Eve.opportunity(ms(d, 16), 480, fall, 13 * 60 + 30, 10, ms(d, 14), zone, extra = 30)!!
        assertFalse(pm.fromAlarm)
        assertEquals(ms(d.plusDays(1), 13, 30), pm.wakeAt)
        assertTrue(pm.lightsOut > ms(d, 14))
        assertFalse(Eve.sentence(pm, ms(d, 14), zone).contains(" ago"))
        // a 07:00 sleeper at 08:00 with a 09:30 alarm: the same (was "lights out by 00:35, 7 h 25 m ago")
        val am = Eve.opportunity(ms(d, 9, 30), 480, fall, 7 * 60, 10, ms(d, 8), zone, extra = 30)!!
        assertFalse(am.fromAlarm)
        assertEquals(ms(d.plusDays(1), 7), am.wakeAt)
        // before the user is up (a late night) a sooner alarm near the usual wake is still the wake: 06:00, a 12:30 alarm
        val late = Eve.opportunity(ms(d, 12, 30), 480, fall, 13 * 60 + 30, 10, ms(d, 6), zone, extra = 30)!!
        assertTrue(late.fromAlarm)
        assertEquals(ms(d, 12, 30), late.wakeAt)
        assertTrue(Eve.opportunity(ms(d, 9, 30), 480, fall, 7 * 60, 10, ms(d, 6), zone)!!.fromAlarm)
        // the brief's plan and the bed nudge take the same rule
        val plan = BedPlan(5 * 60, 13 * 60 + 30, 480, 0, 25, 10, 0)
        assertEquals(plan, Brief.withAlarm(plan, ms(d, 16), ms(d, 14), zone))
        assertNull(Brief.tonightAlarm(ms(d, 16), 480, 13 * 60 + 30, ms(d, 14), zone))
        // an alarm far enough off for the need is tonight's whatever the usual wake
        assertEquals(ms(d.plusDays(1), 7), Brief.tonightAlarm(ms(d.plusDays(1), 7), 480, 13 * 60 + 30, ms(d, 14), zone))
    }

    @Test fun c149TonightFromTheAppStateAfterALateWake() {
        // ten nights 05:00 to 13:30 (a made-up late sleeper), 14:00 now, a 16:00 alarm on the phone: Tonight's own plan
        val nights = (1..10).map { k ->
            val day = d.minusDays(k.toLong())
            DayRec(date = day, night = Sleep(day.atTime(5, 0).atZone(zone).toInstant(), day.atTime(13, 30).atZone(zone).toInstant(), 480))
        }
        val st = UiState(sleepNeed = 480, ins = Ins(today = d, year = nights), out = OutUi(eve = EveUi(nextAlarm = ms(d, 16))))
        val o = eveOpportunity(st, ms(d, 14), zone)!!
        assertFalse(o.fromAlarm)
        assertEquals(ms(d.plusDays(1), 13, 30), o.wakeAt)
        assertFalse(Eve.sentence(o, ms(d, 14), zone).contains(" ago"))
        // the brief's plan from the same state keeps the usual wake too
        assertFalse(Brief.tonight(st, d, ms(d, 14), zone)!!.alarm)
        // at 06:00 that night (before the 13:30 wake) a 12:30 alarm is the wake
        val early = st.copy(ins = Ins(today = d.plusDays(1), year = nights), out = OutUi(eve = EveUi(nextAlarm = ms(d.plusDays(1), 12, 30))))
        assertTrue(eveOpportunity(early, ms(d.plusDays(1), 6), zone)!!.fromAlarm)
    }

    // ---------------------------------------------------------------- C-149 (2): the widget's sleep ring

    @Test fun c149TheWidgetSleepRingReadsTheNightSleepShows() {
        val start = d.minusDays(1).atTime(23, 10).atZone(zone).toInstant()
        val end = d.atTime(6, 40).atZone(zone).toInstant()
        val night = Sleep(start, end, 412, 70, 230, 90, 38)
        val line = DayRec(date = d, night = night)
        val ui = UiState(ins = Ins(today = d, year = listOf(line)))
        // no band day read today: SLEEP takes the day line's night, and so does the widget (red at 49053481: "–")
        val sn = LiveSnap.of(ui, ms(d, 9), zone)
        assertEquals(412, sn.sleepMin)
        assertEquals(start.toEpochMilli(), sn.sleepFrom)
        assertEquals(end.toEpochMilli(), sn.sleepTo)
        assertEquals("6\u00A0h\u00A052\u00A0m asleep", SurfText.today(sn, ms(d, 9), zone).lines[2])
        // the same night the Sleep tab shows (slNight, ClearSleep.kt)
        assertEquals(slNight(ui, d, zone)!!.sleep.asleep, sn.sleepMin)
        assertEquals(LastNight.pick(null, listOf(line), d, zone).night!!.sleep, WidgetSleep.of(null, emptyMap(), zone, listOf(line), d))
        // a night that ended the day before is SLEEP's "showing" night, never last night: the ring stays empty
        assertNull(WidgetSleep.of(null, emptyMap(), zone, listOf(line.copy(date = d.minusDays(1))), d))
        // the band's own night first (it carries the stages and the edits)
        val band = BandDay(source = "org.example.band", excluded = emptyMap(), sleepMin = 400, sleepStart = start, sleepEnd = end, readAt = end)
        assertEquals(400, WidgetSleep.of(band, emptyMap(), zone, listOf(line), d)!!.asleep)
        assertTrue(read("OutSurf.kt").contains("WidgetSleep.of(day, s.out.effort.nights, zone, ins?.year.orEmpty(), today)"))
    }
}

package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Critic round 7, fork T: C-159, the evening and morning windows anchored on the plan (the usual wake and need, the alarm
 * when set): Tonight's data until lights out + 1 h, the Tools moment's EVENING and WAKING, the morning brief's window and
 * its arming. A made-up late plan (usual wake 13:30, need 8 h, 20 min awake in bed: lights out 05:10, or 04:10 with 90 min
 * of debt) and ordinary 23:00 to 07:00 plans, for which nothing changes. Made-up values only.
 */
class R60_R7TTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 15)
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun hm(h: Int, m: Int = 0) = h * 60 + m
    private val src = File("src/main/java/app/small/airlive")
    private fun read(f: String) = File(src, f).readText(Charsets.UTF_8).replace("\r\n", "\n")

    /** Ten made-up late nights: 05:00 to 13:30 (8 h 30 m in bed), 8 h 10 m asleep (20 min awake in bed). */
    private val lateNights = (1..10).map { k ->
        val day = d.minusDays(k.toLong())
        DayRec(date = day, night = Sleep(day.atTime(5, 0).atZone(zone).toInstant(), day.atTime(13, 30).atZone(zone).toInstant(), 490))
    }

    private fun late(owed: Int? = null, alarm: Long? = null) = UiState(
        sleepNeed = 480,
        ins = Ins(today = d, year = lateNights, debt = owed?.let { Debt(it, 7, 0, emptyList(), 480) }),
        out = OutUi(eve = EveUi(ready = true, nextAlarm = alarm)),
    )

    // ---------------------------------------------------------------- the round-6 rules, kept to prove nothing changes

    /** Eve.checkShows at 49053481. */
    private fun oldCheckShows(bedAt: Long?, now: Long): Boolean {
        val z = Instant.ofEpochMilli(now).atZone(zone)
        val night = if (z.hour < 12) z.toLocalDate().minusDays(1) else z.toLocalDate()
        val until = night.plusDays(1).atTime(3, 0).atZone(zone).toInstant().toEpochMilli()
        val nightStart = night.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val bed = bedAt?.takeIf { it in nightStart..until + 6 * 3_600_000L } ?: night.atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        return now >= bed - 2 * 3_600_000L && now <= until
    }

    /** Moments.of at 49053481. */
    private fun oldMoment(nowMin: Int, wakeMin: Int?, workoutHour: Int?, sinceWorkoutMin: Int?, bedMin: Int?): DayMoment {
        if (sinceWorkoutMin != null && sinceWorkoutMin in 0..120) return DayMoment.AFTER_WORKOUT
        if (workoutHour != null && kotlin.math.abs(nowMin - workoutHour * 60) <= 60) return DayMoment.WORKOUT_HOUR
        val wake = wakeMin ?: 300
        if (nowMin >= wake && nowMin < minOf(wake + 180, 660)) return DayMoment.WAKING
        val eveFrom = bedMin?.let { b -> if (b in 720..1439) minOf(1080, b - 180) else 1080 } ?: 1080
        if (nowMin >= eveFrom || nowMin < 240) return DayMoment.EVENING
        if (nowMin in 660 until 840) return DayMoment.MIDDAY
        return DayMoment.DAY
    }

    // ---------------------------------------------------------------- Tonight's data (Eve.checkShows)

    @Test fun c159TonightsDataShowsUntilAnHourAfterALateLightsOut() {
        // the late plan with no debt: lights out 05:10 (red at 49053481: from 03:10 "until 03:00", so never)
        val lo = ms(d, 5, 10)
        assertFalse(Eve.checkShows(lo, ms(d, 3, 9), zone))
        assertTrue(Eve.checkShows(lo, ms(d, 3, 10), zone))
        assertTrue(Eve.checkShows(lo, ms(d, 4, 30), zone)) // the hour before bed
        assertTrue(Eve.checkShows(lo, ms(d, 6, 10), zone))
        assertFalse(Eve.checkShows(lo, ms(d, 6, 11), zone))
        // 90 min of debt (an hour of it added): lights out 04:10, shown 02:10 to 05:10 (red: gone at 03:00)
        val debt = ms(d, 4, 10)
        assertFalse(Eve.checkShows(debt, ms(d, 2, 9), zone))
        assertTrue(Eve.checkShows(debt, ms(d, 2, 10), zone))
        assertTrue(Eve.checkShows(debt, ms(d, 3, 30), zone))
        assertTrue(Eve.checkShows(debt, ms(d, 5, 10), zone))
        assertFalse(Eve.checkShows(debt, ms(d, 5, 11), zone))
    }

    @Test fun c159TonightsDataFromTheAppStateOfALatePlan() {
        // the card reads Tonight's own plan (eveOpportunity): their nights give the usual wake 13:30 and lights out 05:10
        val o = eveOpportunity(late(), ms(d, 4, 30), zone)!!
        assertEquals(ms(d, 13, 30), o.wakeAt)
        assertEquals(ms(d, 5, 10), o.lightsOut)
        assertTrue(Eve.checkShows(o.lightsOut, ms(d, 4, 30), zone))
        // past lights out, before the wake: the same night's plan, still shown to 06:10
        val after = eveOpportunity(late(), ms(d, 5, 40), zone)!!
        assertEquals(ms(d, 5, 10), after.lightsOut)
        assertTrue(Eve.checkShows(after.lightsOut, ms(d, 5, 40), zone))
        assertFalse(Eve.checkShows(after.lightsOut, ms(d, 6, 20), zone))
        // 90 min of debt: lights out 04:10, shown at 04:50
        val debt = eveOpportunity(late(owed = 90), ms(d, 4, 50), zone)!!
        assertEquals(ms(d, 4, 10), debt.lightsOut)
        assertTrue(Eve.checkShows(debt.lightsOut, ms(d, 4, 50), zone))
        // a 12:30 alarm set the evening before is the wake: lights out 04:10, the card to 05:10
        val alarm = eveOpportunity(late(alarm = ms(d, 12, 30)), ms(d, 4, 50), zone)!!
        assertTrue(alarm.fromAlarm)
        assertEquals(ms(d, 4, 10), alarm.lightsOut)
        assertTrue(Eve.checkShows(alarm.lightsOut, ms(d, 4, 50), zone))
        assertFalse(Eve.checkShows(alarm.lightsOut, ms(d, 5, 11), zone))
        // after their wake the plan is the next night's: no card in their afternoon or at 22:00
        assertFalse(Eve.checkShows(eveOpportunity(late(), ms(d, 14), zone)!!.lightsOut, ms(d, 14), zone))
        assertFalse(Eve.checkShows(eveOpportunity(late(), ms(d, 22), zone)!!.lightsOut, ms(d, 22), zone))
        assertTrue(Eve.checkShows(eveOpportunity(late(), ms(d.plusDays(1), 3, 30), zone)!!.lightsOut, ms(d.plusDays(1), 3, 30), zone))
    }

    @Test fun c159AnOrdinaryPlanKeepsItsDataCardWindow() {
        // lights out from 22:30 to 02:00 (and none): every minute of two days gives what the round-6 rule gave
        val beds = listOf(ms(d, 22, 46), ms(d, 22, 30), ms(d, 23, 30), ms(d.plusDays(1), 0, 30), ms(d.plusDays(1), 2), null)
        for (bed in beds) {
            var t = ms(d, 0)
            while (t < ms(d.plusDays(2), 0)) {
                assertEquals("lights out $bed at $t", oldCheckShows(bed, t), Eve.checkShows(bed, t, zone))
                t += 60_000L
            }
        }
    }

    // ---------------------------------------------------------------- the Tools moment (Moments.of)

    @Test fun c159ToolsMomentsFollowALatePlan() {
        val bed = hm(5, 10)
        // "This evening" to an hour after lights out (red: DAY from 04:00 to their bed, "This morning" from 05:00)
        assertEquals(DayMoment.EVENING, Moments.of(hm(23), null, null, null, bed))
        assertEquals(DayMoment.EVENING, Moments.of(hm(4, 30), null, null, null, bed))
        assertEquals(DayMoment.EVENING, Moments.of(hm(5, 30), null, null, null, bed))
        assertEquals(DayMoment.EVENING, Moments.of(hm(6, 9), null, null, null, bed))
        // 90 min of debt: lights out 04:10, the evening to 05:10
        assertEquals(DayMoment.EVENING, Moments.of(hm(4, 30), null, null, null, hm(4, 10)))
        assertEquals(DayMoment.EVENING, Moments.of(hm(5, 9), null, null, null, hm(4, 10)))
        // "This morning" for 3 h from their band's wake, no 11:00 cap (red: MIDDAY / DAY)
        val wake = hm(13, 30)
        assertEquals(DayMoment.WAKING, Moments.of(hm(13, 30), wake, null, null, bed))
        assertEquals(DayMoment.WAKING, Moments.of(hm(14), wake, null, null, bed))
        assertEquals(DayMoment.WAKING, Moments.of(hm(16, 29), wake, null, null, bed))
        assertEquals(DayMoment.DAY, Moments.of(hm(16, 30), wake, null, null, bed))
        assertEquals(DayMoment.EVENING, Moments.of(hm(18), wake, null, null, bed))
    }

    @Test fun c159AnOrdinaryPlanKeepsItsMoments() {
        // bedtimes from 20:30 to 02:00 (and none), the band's wake or none, a workout hour, a workout just done: every minute
        // gives what the round-6 rule gave
        for (bed in listOf(null, hm(20, 30), hm(22, 30), hm(22, 46), hm(23), hm(0, 30), hm(2)))
            for (wake in listOf(null, hm(6, 40), hm(7)))
                for (hour in listOf(null, 18))
                    for (since in listOf(null, 20))
                        for (m in 0 until 1440)
                            assertEquals("bed $bed wake $wake at $m", oldMoment(m, wake, hour, since, bed), Moments.of(m, wake, hour, since, bed))
    }

    // ---------------------------------------------------------------- the morning brief (PingKeys)

    @Test fun c159AMorningAlarmNearALateWakeMovesTheBrief() {
        val plan = BedPlan(hm(5, 10), hm(13, 30), 480, 0, 20, 10, 0)
        assertEquals(hm(14), PingKeys.amAt(emptyMap(), plan))
        // set the evening before, a 12:30 alarm is tonight's wake and the brief follows it (red: 14:00 whatever the alarm)
        val a = Brief.withAlarm(plan, ms(d.plusDays(1), 12, 30), ms(d, 22), zone)!!
        assertTrue(a.alarm)
        assertEquals(hm(12, 30), PingKeys.morningWake(a))
        assertEquals(hm(13), PingKeys.amAt(emptyMap(), a))
        // set at 06:00, before the user is up: the same
        assertEquals(hm(13), PingKeys.amAt(emptyMap(), Brief.withAlarm(plan, ms(d, 12, 30), ms(d, 6), zone)))
        // within 3 h of the usual wake it moves the brief (16:00); 3 h 30 m after it (17:00) it does not
        assertEquals(hm(16, 30), PingKeys.amAt(emptyMap(), Brief.withAlarm(plan, ms(d.plusDays(1), 16), ms(d, 22), zone)))
        assertEquals(hm(14), PingKeys.amAt(emptyMap(), Brief.withAlarm(plan, ms(d.plusDays(1), 17), ms(d, 22), zone)))
        // the time the user set still wins
        assertEquals(hm(8), PingKeys.amAt(mapOf(PingKeys.H10_AM_AT to "480"), a))
        // armed at 22:00 after today's brief went: tomorrow 13:00
        assertEquals(ms(d.plusDays(1), 13), Brief.amNext(ms(d, 22), PingKeys.amAt(emptyMap(), a), zone, d))
    }

    @Test fun c159AnOrdinaryPlanKeepsItsBriefRule() {
        // a 07:00 wake: an alarm at any minute moves the brief exactly when the round-6 rule (03:00 to 12:00) did
        val plan = BedPlan(hm(22, 30), hm(7), 480, 0, 30, 10, 0)
        for (m in 0 until 1440) {
            val p = plan.copy(wakeMin = m, bedMin = Math.floorMod(m - 510, 1440), alarm = true, usualWakeMin = hm(7))
            assertEquals("alarm $m", if (m in hm(3) until hm(12)) m else hm(7), PingKeys.morningWake(p))
        }
        // a 06:00 alarm moves it, a 15:00 one does not, a 10:30 lie-in alarm still moves it (never a 07:30 brief in their sleep)
        assertEquals(hm(6, 30), PingKeys.amAt(emptyMap(), Brief.withAlarm(plan, ms(d.plusDays(1), 6), ms(d, 21), zone)))
        assertEquals(hm(7, 30), PingKeys.amAt(emptyMap(), Brief.withAlarm(plan, ms(d.plusDays(1), 15), ms(d, 20), zone)))
        assertEquals(hm(11), PingKeys.amAt(emptyMap(), Brief.withAlarm(plan, ms(d.plusDays(1), 10, 30), ms(d, 21), zone)))
    }

    @Test fun c159ABriefArmedBeforeTheInsightsKeepsTheUsualWake() {
        // a restart, or a cold start from another alarm, arms the brief before the insights exist (plan null): it reads the
        // usual wake the app keeps for the closed-app path, never 07:30 in their sleep (red: 07:30)
        val kept = mapOf(EveKeys.PLAN to "480,20,0,10,${hm(13, 30)},10,0,0")
        assertEquals(hm(14), PingKeys.amAt(kept, null))
        assertEquals(ms(d, 14), Brief.amNext(ms(d, 4, 40), PingKeys.amAt(kept, null), zone, d.minusDays(1)))
        // nothing kept yet: 07:30 as before; the time the user set wins
        assertEquals(PingKeys.AM_DEFAULT, PingKeys.amAt(emptyMap(), null))
        assertEquals(hm(8), PingKeys.amAt(kept + (PingKeys.H10_AM_AT to "480"), null))
        // the kept value is the one EveBand writes each tick: need, fall, a19, n, usual wake, nights, extra, owed
        // (round 7 C-171: the nights so far when there is no plan yet, for the alarm-only plan's words)
        val keep = read("EveAndroid.kt")
        assertTrue(keep.contains("plan?.wakeMin ?: \"\", plan?.nights ?: ns.size") && keep.contains("plan?.extra ?: 0, plan?.owed ?: 0).joinToString(\",\")"))
    }

    @Test fun c159ANewAlarmMovesTheBriefWithTheAppClosed() {
        // the phone's alarm change (a system broadcast EveBand already gets, and its 30-s read while the app runs) re-plans
        // the brief and the bed nudge from the kept plan: no new alarm, the same four are replaced (red: absent)
        val e = read("EveAndroid.kt")
        val ra = e.substringAfter("private fun readAlarm(").substringBefore("\n    }\n")
        assertTrue(ra.contains("Eve.alarmMoved(cur.nextAlarm, next, now)"))
        assertTrue(e.contains("PingDroid.armDaily(ctx, p, plan)"))
        // battery: the re-plan sets no alarm of its own and starts no timer
        val rp = e.substringAfter("private fun replan(").substringBefore("\n    }\n")
        for (w in listOf("setAndAllowWhileIdle", "setExact", "postDelayed", "Handler", "Thread", "WakeLock")) assertFalse(w, rp.contains(w))
    }

    @Test fun c159TheRingingAlarmLeavesTheBriefWhereItPutIt() {
        val now = ms(d, 4)
        // set, moved or cancelled while it is still ahead: re-plan
        assertTrue(Eve.alarmMoved(null, ms(d, 12, 30), now))
        assertTrue(Eve.alarmMoved(ms(d, 12, 30), ms(d, 11), now))
        assertTrue(Eve.alarmMoved(ms(d, 12, 30), null, now))
        // unchanged: nothing
        assertFalse(Eve.alarmMoved(ms(d, 12, 30), ms(d, 12, 30), now))
        assertFalse(Eve.alarmMoved(null, null, now))
        // the 12:30 alarm ringing (next is tomorrow's, or a snooze): the brief stays at 13:00, never back to 14:00
        assertFalse(Eve.alarmMoved(ms(d, 12, 30), ms(d.plusDays(1), 12, 30), ms(d, 12, 30)))
        assertFalse(Eve.alarmMoved(ms(d, 12, 30), ms(d, 12, 40), ms(d, 12, 30)))
        assertFalse(Eve.alarmMoved(ms(d, 12, 30), null, ms(d, 12, 30) + 30_000L))
    }

    @Test fun c159TheKeptPlanIsTheBriefsPlan() {
        // what EveBand keeps each tick, read back: the same BedPlan the brief, the bed nudge and Tonight use in the app
        val ns = Brief.planNights(lateNights, d)
        val fall = Brief.fall(emptyList(), ns)!!
        val live = Brief.bedPlan(ns, 480, 90, zone, fall)!!
        val v = listOf(480, fall.min, 0, fall.n, live.wakeMin, live.nights, live.extra, live.owed).joinToString(",")
        assertEquals(live, Eve.keptPlan(v))
        assertEquals(hm(4, 10), Eve.keptPlan(v)!!.bedMin)
        // with the phone's alarm: the brief follows a 12:30 alarm (13:00) as in the app
        val now = ms(d.minusDays(1), 22)
        assertEquals(Brief.withAlarm(live, ms(d, 12, 30), now, zone), Brief.withAlarm(Eve.keptPlan(v), ms(d, 12, 30), now, zone))
        assertEquals(hm(13), PingKeys.amAt(emptyMap(), Brief.withAlarm(Eve.keptPlan(v), ms(d, 12, 30), now, zone)))
        // under 3 nights (no usual wake kept) or nothing kept: no plan, so nothing is re-armed
        assertEquals(null, Eve.keptPlan("480,20,0,2,,0,0,0"))
        assertEquals(null, Eve.keptPlan(null))
        assertEquals(null, PingKeys.keptWake(mapOf(EveKeys.PLAN to "480,,0,0,,0,0,0")))
    }

    @Test fun c159ToolsMomentsWithTheUsualWake() {
        val bed = hm(5, 10)
        val usual = hm(13, 30)
        // no band wake yet: never "This morning" before the user has slept; from 2 h before their usual wake, for 3 h
        assertEquals(DayMoment.EVENING, Moments.of(hm(5, 30), null, null, null, bed, usual))
        assertEquals(DayMoment.DAY, Moments.of(hm(6, 10), null, null, null, bed, usual))
        assertEquals(DayMoment.DAY, Moments.of(hm(9), null, null, null, bed, usual))
        assertEquals(DayMoment.WAKING, Moments.of(hm(11, 30), null, null, null, bed, usual))
        assertEquals(DayMoment.WAKING, Moments.of(hm(14, 29), null, null, null, bed, usual))
        assertEquals(DayMoment.DAY, Moments.of(hm(14, 30), null, null, null, bed, usual))
        // the band's wake, once in, decides
        assertEquals(DayMoment.WAKING, Moments.of(hm(16), hm(13, 30), null, null, bed, usual))
        // a 07:00 usual wake: every minute as the round-6 rule gave (its 05:00 guess is 2 h before 07:00)
        for (b in listOf(null, hm(20, 30), hm(22, 30), hm(23), hm(0, 30), hm(2)))
            for (wake in listOf(null, hm(6, 40)))
                for (m in 0 until 1440)
                    assertEquals("bed $b wake $wake at $m", oldMoment(m, wake, null, null, b), Moments.of(m, wake, null, null, b, hm(7)))
    }

    // ---------------------------------------------------------------- the board wiring handed to air-dev (ClearBoard.kt:106)

    /** boardMoment (ClearBoard.kt:94-107) with the one-line wiring in this fork's report: tonight's plan with the phone's
     *  alarm ([Brief.withAlarm]) for lights out, and the plan's usual wake. */
    private fun wiredMoment(s: UiState, nowMs: Long, zone: ZoneId): DayMoment {
        val now = Instant.ofEpochMilli(nowMs)
        val z = now.atZone(zone)
        val today = z.toLocalDate()
        val wake = (s.insight?.year?.firstOrNull { it.date == today }?.night?.end ?: s.day?.sleepEnd)
            ?.takeIf { !it.isAfter(now) && it.atZone(zone).toLocalDate() == today }?.atZone(zone)?.let { it.hour * 60 + it.minute }
        val ws = boardWorkouts(s)
        val hour = Moments.usualHour(ws.map { it.start } + s.burn.runs.map { Instant.ofEpochMilli(it.start) }, now, zone)
        val lastEnd = (ws.map { it.end.toEpochMilli() } + s.burn.runs.map { it.end })
            .filter { it <= nowMs && Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today }.maxOrNull()
        val since = lastEnd?.let { ((nowMs - it) / 60_000).toInt() }
        val plan = boardBedPlan(s, today)
        return Moments.of(z.hour * 60 + z.minute, wake, hour, since, Brief.withAlarm(plan, s.out.eve.nextAlarm, nowMs, zone)?.bedMin, plan?.wakeMin)
    }

    @Test fun c159TheBoardWiringKeepsTheSampleMoments() {
        // the shot samples' clocks give the same moment with the wiring as without it (no render changes)
        val sys = ZoneId.systemDefault()
        for ((st, clock) in listOf(RedMoments.morning to RedMoments.at(8, 10), RedMoments.rated to RedMoments.at(8, 10),
            RedMoments.evening to RedMoments.at(21, 30), RedMoments.evening to RedMoments.at(23, 0))) {
            assertEquals(boardMoment(st, clock.millis()), wiredMoment(st, clock.millis(), sys))
        }
        // the late plan (built in the phone's zone, as the board reads it): the alarm's earlier lights out and the usual wake
        val day = RedMoments.today
        fun at(dd: LocalDate, h: Int, m: Int = 0) = dd.atTime(h, m).atZone(sys).toInstant().toEpochMilli()
        val nights = (1..10).map { k ->
            val n = day.minusDays(k.toLong())
            DayRec(date = n, night = Sleep(n.atTime(5, 0).atZone(sys).toInstant(), n.atTime(13, 30).atZone(sys).toInstant(), 490))
        }
        val st = UiState(sleepNeed = 480, ins = Ins(today = day, year = nights), out = OutUi(eve = EveUi(ready = true)))
        assertEquals(DayMoment.EVENING, boardMoment(st, at(day, 5, 30)))
        assertEquals(DayMoment.EVENING, wiredMoment(st, at(day, 5, 30), sys))
        assertEquals(DayMoment.WAKING, wiredMoment(st, at(day, 12), sys))
        // a 12:30 alarm set the evening before: lights out 04:10, so the evening ends 05:10
        val alarmed = st.copy(out = OutUi(eve = EveUi(ready = true, nextAlarm = at(day, 12, 30))))
        assertEquals(DayMoment.EVENING, wiredMoment(alarmed, at(day, 5), sys))
        assertEquals(DayMoment.DAY, wiredMoment(alarmed, at(day, 5, 30), sys))
        // their band's wake at 13:30 today: "This morning" to 16:30 either way
        val woke = st.copy(ins = Ins(today = day, year = nights + DayRec(date = day, night = Sleep(day.atTime(5, 0).atZone(sys).toInstant(), day.atTime(13, 30).atZone(sys).toInstant(), 490))))
        assertEquals(DayMoment.WAKING, boardMoment(woke, at(day, 16)))
        assertEquals(DayMoment.WAKING, wiredMoment(woke, at(day, 16), sys))
    }
}

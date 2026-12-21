package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Critic round 7, fork T, phase B2: Tonight, the brief and the sleep copy. C-170 (AWAKE's words match its math), C-171
 * (one plan: an alarm under 3 nights gives the brief and the bed nudge Tonight's alarm-only plan, said so), P-113 (Tonight's
 * method line names the debt hour), P-110 (the brief and the widget hold the readiness score back until the morning is
 * rated), P-122 (one source tag per card; the HEART row never ends in a bare "worked out"), C-173's C-53b text (a failed or
 * partial read never says "Wear your band tonight", never "Trying again." where nothing says how). Made-up values only.
 */
class R60_R7TB2Test {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 15)
    private fun ms(day: LocalDate, h: Int, m: Int = 0): Long = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun hm(h: Int, m: Int = 0) = h * 60 + m
    private fun minOf(t: Long) = Instant.ofEpochMilli(t).atZone(zone).let { it.hour * 60 + it.minute }
    private fun sp(s: String) = s.replace('\u00A0', ' ')
    private val src = File("src/main/java/app/small/airlive")
    private fun read(f: String) = File(src, f).readText(Charsets.UTF_8).replace("\r\n", "\n")

    // ---------------------------------------------------------------- C-170 AWAKE's words

    @Test fun c170AwakeLosesAPointEveryThreeMinutesAndItsWordsSaySo() {
        // the math (unchanged): 15 points, the first 15 minutes free, then one point every 3 minutes, none at 60 min
        fun awake(a: Int): Int {
            val n = Sleep(Instant.parse("2026-12-14T23:00:00Z"), Instant.parse("2026-12-15T07:00:00Z"), 420, 80, 250, 90, a)
            return Insights.sleepScore(n, d, 480, emptyList(), null, zone).parts.first { it.name == "AWAKE" }.points
        }
        assertEquals(15, awake(15)); assertEquals(14, awake(18)); assertEquals(10, awake(30)); assertEquals(0, awake(60))
        // the Sleep score page's (i) and the KDoc say the same (red at bd8e83c7: "a point lost each minute after the first 15")
        val page = read("ClearSleep.kt").substringAfter("private fun SlScoreScreen").substringBefore("\n}\n")
        assertTrue(page.contains("a point lost every 3 minutes after the first 15") && page.contains("none left at 60 min"))
        assertFalse(page.contains("a point lost each minute"))
        val kdoc = read("Insights.kt").substringBefore("fun sleepScore(").takeLast(700)
        assertTrue(kdoc, kdoc.contains("a point lost every 3 minutes after the first 15") && kdoc.contains("none left at 60 min"))
        assertFalse(kdoc.contains("a point a minute"))
    }

    // ---------------------------------------------------------------- C-171 one plan with an alarm under 3 nights

    /** Two made-up nights before [d] (under the 3 a usual wake needs): 23:30 to 07:00. */
    private val twoNights = (1..2).map { k ->
        val day = d.minusDays(k.toLong())
        DayRec(date = day, night = Sleep(day.minusDays(1).atTime(23, 30).atZone(zone).toInstant(), day.atTime(7, 0).atZone(zone).toInstant(), 430))
    }

    private fun firstNights(alarm: Long?, results: List<LabResult> = emptyList()) = UiState(
        sleepNeed = 480, ins = Ins(today = d, year = twoNights), out = OutUi(eve = EveUi(ready = true, nextAlarm = alarm)),
        lab = LabUi(results = results),
    )

    @Test fun c171AnAlarmUnderThreeNightsGivesTheBriefAndTheNudgeTonightsOwnPlan() {
        val now = ms(d, 21)
        val alarm = ms(d.plusDays(1), 6, 30)
        val st = firstNights(alarm)
        // Tonight: lights out 22:30 from the alarm alone
        val o = eveOpportunity(st, now, zone)!!
        assertTrue(o.fromAlarm)
        assertEquals(hm(22, 30), minOf(o.lightsOut))
        // the brief's and the bed nudge's plan is the same one (red at bd8e83c7: null, "A bedtime plan needs 3 nights")
        val plan = Brief.tonight(st, d, now, zone)
        assertNotNull("no plan for the brief and the bed nudge while Tonight gives lights out", plan)
        assertEquals(minOf(o.lightsOut), plan!!.bedMin)
        assertEquals(hm(6, 30), plan.wakeMin)
        assertTrue(plan.alarm)
        assertEquals(0, plan.extra)
        assertNull(plan.usualWakeMin)
        // each says it is the alarm's alone, and what the rest needs
        val pm = Brief.evening(plan, 2)
        assertEquals("In bed by 22:30 to wake at 06:30 (your alarm)", pm.title)
        assertTrue(sp(pm.text), sp(pm.text).contains("Alarm only") && pm.text.contains("(2 so far)") && sp(pm.text).contains("8 h asleep"))
        assertFalse(pm.text, pm.text.contains("0 min"))
        val bed = Brief.bedNudge(plan)
        assertEquals("Bed in 15 minutes", bed.title)
        assertTrue(bed.text, bed.text.startsWith("In bed by 22:30 to wake at 06:30 (your alarm)") && bed.text.contains("Alarm only"))
        assertTrue(sp(plan.how()), sp(plan.how()).contains("Alarm only") && plan.how().contains("(2 so far)") && !plan.how().contains("0 min"))
        // with 3 fall-asleep timer results the plan takes them, as Tonight does: 06:30 - 8 h - 14 min = 22:16
        val a19 = (1..3).map { LabResult(ms(d.minusDays(it.toLong()), 23), Eve.A19_KEY, 14.0) }
        val withFall = firstNights(alarm, a19)
        val o2 = eveOpportunity(withFall, now, zone)!!
        val p2 = Brief.tonight(withFall, d, now, zone)!!
        assertEquals(hm(22, 16), minOf(o2.lightsOut))
        assertEquals(hm(22, 16), p2.bedMin)
        assertTrue(sp(Brief.evening(p2, 2).text).contains("14 min to fall asleep"))
        // no alarm: no plan, and the brief says what it needs, as before
        assertNull(Brief.tonight(firstNights(null), d, now, zone))
        assertNull(eveOpportunity(firstNights(null), now, zone))
        assertTrue(Brief.evening(null, 2).text.contains("(2 so far)"))
        // a nap alarm (under the need away, afternoon) is no one's wake: still no plan
        assertNull(Brief.tonight(firstNights(ms(d, 15)), d, ms(d, 13), zone))
    }

    @Test fun c171TheClosedAppPathKeepsTheSamePlanAndTheBriefFollowsAMorningAlarm() {
        val now = ms(d, 21)
        val alarm = ms(d.plusDays(1), 6, 30)
        // kept under 3 nights (EveKeys.PLAN): need 8 h, no time to fall asleep, no usual wake, 2 nights so far
        val kept = "480,,0,0,,2,0,0"
        val p = Eve.keptTonight(kept, alarm, now, zone)!!
        assertTrue(p.alarmOnly)
        assertEquals(hm(22, 30), p.bedMin)
        assertEquals(p, Brief.tonight(firstNights(alarm), d, now, zone))
        // the timer's time to fall asleep kept: 22:16
        assertEquals(hm(22, 16), Eve.keptTonight("480,14,1,3,,2,0,0", alarm, now, zone)!!.bedMin)
        // the alarm cancelled: no plan, so the re-arm takes the bed nudge off; nothing kept: nothing
        assertNull(Eve.keptTonight(kept, null, now, zone))
        assertNull(Eve.keptTonight(null, alarm, now, zone))
        // a usual wake kept (3 nights or more): the usual plan with the alarm, as before (C-159)
        val full = Eve.keptTonight("480,20,0,10,420,10,0,0", alarm, now, zone)!!
        assertFalse(full.alarmOnly)
        assertTrue(full.alarm)
        assertEquals(hm(22, 10), full.bedMin)
        // the morning brief follows a morning alarm-only wake (07:00 for 06:30), never a 15:00 one (07:30 stands)
        assertEquals(hm(7), PingKeys.amAt(emptyMap(), p))
        val afternoon = Brief.alarmOnly(ms(d.plusDays(1), 15), 480, null, 2, now, zone)!!
        assertEquals(PingKeys.AM_DEFAULT, PingKeys.amAt(emptyMap(), afternoon))
        // the re-arm on an alarm change (app closed too) takes this plan, no longer the usual plan alone
        val replan = read("EveAndroid.kt").substringAfter("private fun replan").substringBefore("\n    }\n")
        assertTrue(replan, replan.contains("Eve.keptTonight(") && !replan.contains("keptPlan("))
    }

    // ---------------------------------------------------------------- P-113 Tonight's method line adds up

    @Test fun p113TonightsMethodLineNamesTheDebtHour() {
        // the shot's numbers: alarm 05:15, need 8 h, 1 h of a 17 h 37 m debt, 26 min awake in bed: lights out 19:49
        val now = ms(d, 19, 30)
        val alarm = ms(d.plusDays(1), 5, 15)
        val o = Eve.opportunity(alarm, 480, Fall(26, false, 9), hm(7), 9, now, zone, 60, 1057)!!
        assertEquals(ms(d, 19, 49), o.lightsOut)
        val how = sp(Eve.how(o, zone))
        assertTrue(how, how.contains("minus your sleep need (8 h), minus 1 h of your 17 h 37 m sleep debt, minus your usual minutes awake in bed"))
        // no debt: no debt words; no time to fall asleep: a sentence of its own
        val none = sp(Eve.how(Eve.opportunity(alarm, 480, null, hm(7), 9, now, zone)!!, zone))
        assertFalse(none, none.contains("sleep debt"))
        assertTrue(none, none.contains("(8 h). Your usual time to fall asleep needs"))
    }

    // ---------------------------------------------------------------- P-110 the widget holds the score back

    private val ready74 = Readiness(74, "STEADY", emptyList(), d, 20)

    @Test fun p110TheWidgetSaysRateFirstUntilTheMorningIsRated() {
        val st = UiState(ins = Ins(today = d, readiness = ready74))
        val at8 = ms(d, 8)
        val sn = LiveSnap.of(st, at8, zone)
        assertNull("the score on the home screen before the rating", sn.ready)
        assertEquals("Readiness: rate first", SurfText.today(sn, at8, zone).lines[3])
        assertFalse(SurfText.today(sn, at8, zone).desc.contains("74"))
        // kept on disk and read back the same (the widget draws from the kept line with the app closed)
        assertEquals("Readiness: rate first", SurfText.today(LiveSnap.parse(sn.line())!!, at8, zone).lines[3])
        // rated, switched off, skipped today, or past noon: the score shows
        val rated = st.copy(out = OutUi(board = BoardUi(guesses = listOf(Guess(d, listOf(4, 4, 4, 4, 4), null)))))
        assertEquals(74, LiveSnap.of(rated, at8, zone).ready)
        assertEquals(74, LiveSnap.of(st.copy(out = OutUi(prefs = mapOf(BoardKeys.U2_OFF to "1"))), at8, zone).ready)
        assertEquals(74, LiveSnap.of(st.copy(out = OutUi(prefs = mapOf(BoardKeys.U2_SKIP to d.toString()))), at8, zone).ready)
        assertEquals(74, LiveSnap.of(st, ms(d, 12), zone).ready)
        assertEquals("Readiness 74 today · Steady", SurfText.today(LiveSnap.of(rated, at8, zone), at8, zone).lines[3])
    }

    @Test fun p110TheMorningBriefSaysRateFirstWithNoScore() {
        val n = Sleep(d.minusDays(1).atTime(23, 20).atZone(zone).toInstant(), d.atTime(7, 0).atZone(zone).toInstant(), 432)
        val ins = Ins(today = d, readiness = ready74, sleepScore = SleepScore(81, emptyList(), d), debt = Debt(40, 9, 1, emptyList(), 480),
            offDay = OffDay(d, listOf("resting +6", "HRV -12 %")))
        val b = Brief.morning(ins, d to n, zone, rateFirst = true)!!
        assertEquals("Last night: 7 h 12 m asleep · Rate how you feel first", sp(b.title))
        val all = b.title + " " + b.text
        assertFalse(all, all.contains("74") || all.contains("Readiness ") || all.contains("Off-day") || all.contains("easy"))
        assertTrue(b.text, sp(b.text).startsWith("Slept 7 h 12 m (23:20–07:00), sleep score 81.") && b.text.contains("rate how you feel"))
        // before last night syncs: the ask alone
        assertEquals("Rate how you feel first", Brief.morning(ins, null, zone, rateFirst = true)!!.title)
        // rated (or not asked): as before
        assertTrue(Brief.morning(ins, d to n, zone)!!.title.startsWith("Readiness 74"))
        // the rule: guessAsk's (03:00 to noon, today's readiness, not off, not skipped today, not rated today)
        val o = OutUi()
        assertTrue(Brief.rateFirst(o, ready74, ms(d, 8), zone))
        assertFalse(Brief.rateFirst(o, ready74, ms(d, 2), zone))
        assertFalse(Brief.rateFirst(o, ready74, ms(d, 12), zone))
        assertFalse(Brief.rateFirst(o, null, ms(d, 8), zone))
        assertFalse(Brief.rateFirst(o, ready74.copy(date = d.minusDays(1)), ms(d, 8), zone))
        assertFalse(Brief.rateFirst(OutUi(prefs = mapOf(BoardKeys.U2_OFF to "1")), ready74, ms(d, 8), zone))
        assertFalse(Brief.rateFirst(OutUi(prefs = mapOf(BoardKeys.U2_SKIP to d.toString())), ready74, ms(d, 8), zone))
        assertFalse(Brief.rateFirst(OutUi(board = BoardUi(guesses = listOf(Guess(d, listOf(4, 4, 4, 4, 4), null)))), ready74, ms(d, 8), zone))
        // both morning briefs (the alarm's and "Show one now") pass it
        val droid = read("OutPingAndroid.kt")
        assertEquals(2, Regex("Brief\\.morning\\(").findAll(droid).count())
        assertEquals(2, Regex("Brief\\.rateFirst\\(s\\.out, ins\\?\\.readiness").findAll(droid).count())
    }

    // ---------------------------------------------------------------- P-122 one source tag per card

    @Test fun p122TheCountAloneWhereTheSourceIsAbove() {
        assertEquals("30 of 30 days", TrustWords.basis(30, 30, false))
        assertEquals("12 of 30 days (thin)", TrustWords.basis(12, 30, true))
        assertEquals("Worked out on this phone, 12 of 30 days (thin)", TrustWords.line(Src.WORKED, 12, 30, true))
        // only on a worked-out number's page, where the header names the source (NumberDetail: WorkedOut for ofDay == null)
        val trust = read("ClearExplain.kt").substringAfter("fun HistoryTrust").substringBefore("\n}\n")
        assertTrue(trust, trust.contains("src == Src.WORKED && def.ofDay == null && over == null"))
        assertTrue(read("NumberDetail.kt").contains("if (def.ofDay == null) WorkedOut("))
    }

    @Test fun p122TheHeartRowNeverEndsInABareWorkedOut() {
        val r = Readiness(84, "READY", emptyList(), d, 20)
        val ad = Advice("EASY", listOf("this week's effort 66 % above your usual"))
        for (line in listOf(ReadyWords.line(r, false, d), ReadyWords.line(r, false, d, ad), ReadyWords.line(r, true, d), ReadyWords.line(r.copy(date = d.minusDays(1)), false, d))) {
            assertTrue(line, line.endsWith(" · worked out by Air Live"))
        }
        val easy = ReadyWords.line(r, false, d, ad)
        assertTrue(easy, easy.startsWith("Take it easy: this week's effort 66") && easy.endsWith("above your usual · worked out by Air Live"))
    }

    @Test fun p122TonightsSleepCardNamesItsSourceOnce() {
        // the card's badge (CardTag: Tonight's sleep -> Worked out on this phone) is its one source tag; no line repeating it
        val card = read("ClearEve.kt").substringAfter("fun SleepOpportunityCard").substringBefore("\n}\n")
        assertEquals(Src.WORKED, Sources.card("Tonight's sleep"))
        assertFalse(card, card.contains("source ="))
    }

    // ---------------------------------------------------------------- C-173 (C-53b) the words after a failed read

    @Test fun c173TheSleepTabSaysWhatRetries() {
        val tab = read("RedlineSleep.kt")
        assertFalse(tab.contains("Trying again."))
        // a partial read lands as READY, and a READY state reads again each minute while Air Live is on screen
        val eng = read("Engine.kt")
        assertTrue(eng.contains("if (visible && ui.hc == HcState.READY && now - historyAt > 60_000) refreshHistory()"))
        assertTrue(tab.contains("Health Connect didn't answer for your sleep. Air Live asks again each minute while it is open, or tap Try again."))
    }
}

/** C-173 and P-122 on the pages as the app draws them (REDLINE dumps in %TEMP%/airlive-r4-pages). */
class R60_R7TB2PagesTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    /** The full sample with no night today or yesterday, nothing read today (history null): Last night has no night. */
    private val noNight: UiState by lazy {
        val f = RedSample.full
        val today = DayClock.today(sampleClock)
        val ins = f.ins!!
        f.copy(history = null, ins = ins.copy(year = ins.year.map { if (!it.date.isBefore(today.minusDays(1))) it.copy(night = null) else it }))
    }

    private val wear = "Wear your band tonight; your sleep shows here in the morning."

    @Test fun c173LastNightAfterAFailedReadSaysSoWithTryAgain() {
        val failed = paparazzi.shownOf("r7tb-c173-failed", noNight.copy(hc = HcState.ERROR, hcError = "made-up"), 3, listOf("night"))
        assertFalse(failed.joinToString(" | "), failed.contains(wear))
        assertTrue(failed.joinToString(" | "), failed.any { it.startsWith("Couldn't read Health Connect") && it.contains("tap Try again") })
        assertTrue(failed.contains("Try again"))
        val partial = paparazzi.shownOf("r7tb-c173-partial", noNight.copy(hcPartial = HcPartial(setOf(Kind.SLEEP), null)), 3, listOf("night"))
        assertFalse(partial.joinToString(" | "), partial.contains(wear))
        assertTrue(partial.joinToString(" | "), partial.any { it.startsWith("Health Connect didn't answer for your sleep") && it.contains("each minute") })
        assertTrue(partial.contains("Try again"))
        // a read that worked, with no night: the old words stand
        val ok = paparazzi.shownOf("r7tb-c173-ok", noNight, 3, listOf("night"))
        assertTrue(ok.joinToString(" | "), ok.contains(wear))
    }

    @Test fun c173TheSleepTabNeverSaysTryingAgain() {
        val tab = paparazzi.shownOf("r7tb-c173-tab", noNight.copy(hcPartial = HcPartial(setOf(Kind.SLEEP), null)), 3, emptyList())
        assertFalse(tab.joinToString(" | "), tab.any { it.contains("Trying again") })
        assertTrue(tab.joinToString(" | "), tab.any { it.contains("each minute while it is open") })
    }

    @Test fun p122SleepScoreNamesWorkedOutOnThisPhoneOnce() {
        val page = paparazzi.shownOf("r7tb-p122-score", CS.hist("sleepScore", inputsAt = Sample34.today), 3, listOf("score"))
        val tags = page.filter { it.contains("Worked out on this phone", ignoreCase = true) } // REDLINE draws the tag in capitals
        assertEquals(page.joinToString(" | ").take(2000), 1, tags.size)
        // what the score stands on is still said, once, without the source again
        assertTrue(page.joinToString(" | "), page.any { Regex("^\\d+ of 30 days", RegexOption.IGNORE_CASE).containsMatchIn(it) })
    }
}

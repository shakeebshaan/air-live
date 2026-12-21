package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/*
 * Critic round 8, group 4: P-125 (HRV's 7-night band is its "range", "usual" is only the nightly one), P-126 (Ready for
 * today: one verdict per score, top and History agree), P-127 (week catch-up with nothing kept; one name for the race),
 * P-128 (no bare "worked out" on the Heart graph; Total beats' gap from the shown numbers). Each fix has its pair: the
 * new case and the old good case the old rule protected, still holding. Made-up sample data only.
 */
class R60_R8GroupFourTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun src(name: String) = File("src/main/java/app/small/airlive/$name").readText(Charsets.UTF_8)

    // ---------------------------------------------------------------- P-125

    private fun hrv(label: String, lo: Double = 38.0, hi: Double = 42.0) =
        HrvStatus(39.0, 7, Norm((lo + hi) / 2, lo, hi, 20), label, emptyList())

    @Test fun p125TheHeartTileCallsTheSevenNightBandItsRange() {
        val hs = hrv("WITHIN YOUR RANGE")
        assertEquals("Balanced · range 38–42", hrvTileLine(hs))
        assertFalse("a second usual on HEART", hrvTileLine(hs).contains("usual"))
    }

    /** The old line's rule, still held: the word and the band are the 7-night status's own, never last night's. */
    @Test fun p125OldGoodCaseTheTileStillReadsTheSevenNightStatus() {
        assertEquals("Low · range 40–48", hrvTileLine(hrv("BELOW YOUR RANGE", 40.0, 48.0)))
        assertEquals("High · range 30–34", hrvTileLine(hrv("ABOVE YOUR RANGE", 30.0, 34.0)))
        // the HRV page and Today's card keep "your range" for the same band, as before
        assertEquals("within your range (38–42 ms)", hrvStatusWords(hrv("WITHIN YOUR RANGE")).third)
    }

    @Test fun p125OnTheHeartTabAndTheHrvPage() {
        val st = RedSample.full
        val hs = st.insight!!.hrvStatus!!
        val heart = paparazzi.shownOf("r8g4-p125heart", st, 1, emptyList())
        assertTrue("HEART: " + heart.joinToString(" | ").take(1500), heart.any { it == hrvTileLine(hs) })
        assertTrue(heart.none { it.contains(" · usual ${Fmt.range(hs.norm.lo, hs.norm.hi)}") })
        val page = paparazzi.shownOf("r8g4-p125hrv", st, 1, listOf("hrv"))
        assertTrue("the block names its window: " + page.joinToString(" | ").take(1500), page.any { it == HRV_RANGE_WINDOW })
        // the old good case: the 7-night line is still the status's own words
        assertTrue(page.any { it.startsWith("7-night average, " + hrvStatusWords(hs).third) })
    }

    // ---------------------------------------------------------------- P-126

    private val today: LocalDate = LocalDate.of(2026, 12, 6)
    private val r = Readiness(84, "READY", emptyList(), today, 30)
    private val easy = Advice("EASY", listOf("this week's effort 66 % above your usual"))

    @Test fun p126TheCallsDayShowsTheCallNotGood() {
        // 84 is above its usual 66–81, and the call weighing this week's effort says take it easy
        assertEquals(Tone.WATCH to "Take it easy", ReadyWords.historyPill(today, 84.0, 66.0, 81.0, 1.0, r, false, easy))
        assertEquals(ReadyWords.pill(r, false, easy), ReadyWords.historyPill(today, 84.0, 66.0, 81.0, 1.0, r, false, easy))
        assertEquals(Tone.WATCH to "Go easy", ReadyWords.historyPill(today, 84.0, 66.0, 81.0, 1.0, r, true, easy))
        // any other day: never "Good", whatever the value
        for (v in 40..100) {
            val w = ReadyWords.historyPill(today.minusDays(1), v.toDouble(), 66.0, 81.0, 1.0, r, false, easy).second
            assertTrue("$v: $w", w in setOf("Above usual", "Normal", "Below usual"))
        }
    }

    /** The old rule (toneWord against the shown band), still held for the other days and for every other number. */
    @Test fun p126OldGoodCaseOtherDaysAgainstTheirUsualAsShown() {
        val y = today.minusDays(1)
        assertEquals(Tone.GOOD to "Above usual", ReadyWords.historyPill(y, 84.0, 66.0, 81.0, 1.0, r, false, easy))
        assertEquals(Tone.GOOD to "Normal", ReadyWords.historyPill(y, 70.0, 66.0, 81.0, 1.0, r, false, easy))
        assertEquals(Tone.WATCH to "Below usual", ReadyWords.historyPill(y, 60.0, 66.0, 81.0, 1.0, r, false, easy))
        // compared as shown: 81.4 writes 81, inside the band
        assertEquals("Normal", ReadyWords.historyPill(y, 81.4, 66.0, 81.0, 1.0, r, false, easy).second)
        // no readiness yet: the side words
        assertEquals("Above usual", ReadyWords.historyPill(today, 84.0, 66.0, 81.0, 1.0, null, false, null).second)
        // other numbers keep their pill words (resting: lower is better)
        assertEquals("Good", toneWord(52.0, 55.0, 61.0, false))
        assertEquals("Good", toneWord(84.0, 66.0, 81.0, true, 1.0))
    }

    @Test fun p126TheReadinessHistoryAgreesWithTheTop() {
        val clock = RedMoments.at(8, 10)
        val st = R6Shots.rated
        val ins = st.insight!!
        val call = ReadyWords.pill(ins.readiness!!, ins.offDay != null, ins.advice).second
        val page = paparazzi.shownOf("r8g4-p126ready", st, 1, listOf("readiness"), clock)
        assertTrue("the top: " + page.take(6), page.take(6).any { it.equals(call, true) })
        val i = page.indexOfLast { it.equals("History", true) }
        assertTrue(page.joinToString(" | ").take(2000), i > 0)
        val head = page.drop(i + 1).take(3)
        assertEquals("History's pill for the same score: $head", call.lowercase(), head[1].lowercase())
        assertFalse(head.any { it.equals("Good", true) })
    }

    // ---------------------------------------------------------------- P-127

    private val mon: LocalDate = LocalDate.of(2026, 11, 30)

    private fun week(values: List<Double?>, usuals: List<UsualOf?>, todayAt: Int = 6, kind: CatchKind = CatchKind.ACTIVE): WeekCatch {
        val days = (0..6).map { k ->
            WeekDay(mon.plusDays(k.toLong()), values[k], usuals[k], k == todayAt, k < todayAt, null)
        }
        val thin = days.filter { it.usual == null || it.usual.thin }.map { it.date }
        return WeekCatch(kind, mon, days, days.sumOf { it.value ?: 0.0 }, null, null, 7 - todayAt, null, null, thin)
    }

    private fun usual(weeks: Int) = UsualOf(30.0, 25.0, 35.0, weeks, emptyList())

    @Test fun p127NothingKeptSaysSoAndNamesNoSevenDays() {
        val w = week(List(7) { null }, List(7) { null })
        assertEquals("No active minutes kept this week yet", thinWeekHead(w))
        assertEquals("Your usual week needs 3 weeks of each weekday; every weekday has fewer than 3 weeks.", thinWeekWords(w))
        assertFalse(thinWeekWords(w).contains("Mondays"))
    }

    /** The old words, still held: a week with values says what it holds, and a few thin weekdays are each named. */
    @Test fun p127OldGoodCaseAWeekWithValuesAndSomeThinDays() {
        val w = week(listOf(20.0, 0.0, 35.0, null, null, null, 12.0), listOf(usual(5), usual(2), usual(6), usual(1), usual(4), usual(4), usual(4)))
        assertEquals("67 min so far this week", thinWeekHead(w))
        assertEquals("Your usual week needs 3 weeks of each weekday; Tuesdays, Thursdays have fewer.", thinWeekWords(w))
        // a week of zeros the band kept is still a week with values
        assertEquals("0 min so far this week", thinWeekHead(week(List(7) { 0.0 }, List(7) { null })))
        // all seven thin with values kept: the head says what it holds, the note no longer lists seven names
        val allThin = week(listOf(20.0, 10.0, null, null, null, null, 5.0), List(7) { usual(1) })
        assertEquals("35 min so far this week", thinWeekHead(allThin))
        assertTrue(thinWeekWords(allThin).endsWith("every weekday has fewer than 3 weeks."))
    }

    /** The edge week's catch-up page (the product dump): no "0 min so far" over seven empty rows; Steps as before. */
    @Test fun p127TheWeekPageAndThePacePage() = EdgeSample.atDayEnd {
        val st = EdgeSample.state
        val zone = sampleClock.zone
        val today = EdgeSample.today
        val band = st.history!!.steps!!.toInt()
        val (days, now) = CatchMath.stepsOf(st, st.ins!!.year, today, zone)
        val u = CatchMath.work(CatchIn(CatchToday(today, 19 * 60 + 30, bandSteps = band), today, days, emptyMap(), emptyMap(), null, now = 1L, stepsToday = now))
        val withU = st.copy(out = st.out.copy(catchUp = u))
        val p = paparazzi.shownOf("r8g4-p127week", withU, 4, listOf(X414b.ROUTE + "catch/week"))
        val all = p.joinToString(" | ").take(2500)
        val active = u.week(CatchKind.ACTIVE)
        if (active != null && active.usualWeek == null && active.days.none { it.value != null }) {
            assertTrue(all, p.any { it == "No active minutes kept this week yet" })
            assertTrue(all, p.none { it == "0 min so far this week" })
            assertTrue(all, p.none { it == "no value · no usual yet" })
        }
        assertTrue(all, p.none { it.contains("Mondays, Tuesdays, Wednesdays, Thursdays, Fridays, Saturdays, Sundays") })
        // the old good case: the Steps week still reads its sum against the usual week
        val steps = u.week(CatchKind.STEPS)!!
        assertTrue(all, p.any { it.startsWith(Fmt.count(steps.soFar) + " ") })
        // P-127 (2): the race page is headed with the row's name
        val pace = paparazzi.shownOf("r8g4-p127pace", withU, 0, listOf(X414b.ROUTE + "catch"))
        assertTrue(pace.joinToString(" | ").take(1500), pace.any { it.equals(RlCatch.RACE_HEAD, true) })
        assertTrue(pace.none { it.contains("average day", true) })
    }

    @Test fun p127OneNameForTheRace() {
        assertEquals("Race your usual day", RlCatch.RACE_HEAD)
        // the old good case: the row that opens the page already said "your usual day" (round 7 P-119)
        assertTrue(RlCatch.PACE_SUB.startsWith(RlCatch.RACE_HEAD))
        assertTrue(CatchText.NUMS.single { it.id == "paceRace" }.keys == listOf(RlCatch.RACE_HEAD))
        assertFalse(CatchText.PRIVACY.contains("average day"))
    }

    // ---------------------------------------------------------------- P-128

    private val ist: ZoneId = ZoneId.of("Asia/Kolkata")
    private val day: LocalDate = LocalDate.of(2026, 12, 15)
    private val midnight = day.atStartOfDay(ist).toInstant().toEpochMilli()
    private fun at(h: Int, m: Int): Long = ZonedDateTime.of(day.atTime(h, m), ist).toInstant().toEpochMilli()
    private fun extra(lanes: List<DayLanes>) = DataExtra(
        lanes, emptyList(), 0, null, emptyList(), emptyMap(), null, null, null, emptyMap(),
        emptyList(), emptyList(), null, null, emptyList(), null, emptyList(),
    )

    @Test fun p128TheLiveHrvChipSaysWhoWorkedItOut() {
        val live = FloatArray(288) { Float.NaN }.also { it[10 * 12] = 36.4f } // 10:00 to 10:05
        val d = DayLanes(day, midnight, 1440, hrvLive = live)
        assertEquals(listOf("HRV 36 ms · worked out by Air Live"), HeartRead.facts(extra(listOf(d)), at(10, 2), true))
        assertFalse(src("ClearHeartLanes.kt").contains("ms · worked out, 5 min\""))
        assertTrue(src("ClearHeartLanes.kt").contains("ms · \${ReadyWords.BY_US}, 5 min\""))
    }

    /** The old chip, still held: the band's own night HRV has no tag (it is the band's), and only values that exist show. */
    @Test fun p128OldGoodCaseTheBandsNightHrvHasNoTag() {
        val d = DayLanes(day, midnight, 1440, night = NightVals(at(0, 40), at(7, 50), null, null, null), hrvNight = 52.4)
        assertEquals(listOf("HRV 52 ms"), HeartRead.facts(extra(listOf(d)), at(3, 0), true))
        assertTrue(HeartRead.facts(extra(listOf(d)), at(14, 0), true).isEmpty())
    }

    @Test fun p128TotalBeatsGapFromTheShownNumbers() {
        // the finding: about 85,073 against 81,203–84,901 (the bound 84,900.5): 172, never 173
        val (m, w) = vsWords(85_073.0, Usual(81_203.2, 84_900.5, 20), " beats") { Fmt.count(it) }
        assertEquals(VsMark.ABOVE, m)
        assertEquals("172 beats above your usual (81,203–84,901)", w)
        // below, from the shown low bound: 58.6 writes 59, 62 − 59 = 3
        assertEquals(VsMark.BELOW to "3 bpm below your usual (62–70)", vsWords(58.6, Usual(61.5, 70.0, 20), " bpm"))
        // the band's edge written 80 and the value written 80: normal, never "1 above (78–80)"
        assertEquals(VsMark.NORMAL to "Normal for you (78–80)", vsWords(80.4, Usual(78.0, 79.6, 20), " bpm"))
    }

    /** The old rule (DayNumbers.vs), still held: inside the band reads normal; a clear gap reads its size. */
    @Test fun p128OldGoodCaseInsideAndClearGaps() {
        assertEquals(VsMark.NORMAL to "Normal for you (78–79)", vsWords(78.5, Usual(78.0, 79.0, 20), " bpm"))
        assertEquals(VsMark.ABOVE to "3 bpm above your usual (78–79)", vsWords(82.0, Usual(78.0, 79.0, 20), " bpm"))
        assertEquals(VsMark.BELOW to "4 points below your usual (20–24 %)", vsWords(16.0, Usual(20.0, 24.0, 20), " points", " %"))
        assertEquals(VsMark.NORMAL, vsWords(79.4, Usual(78.0, 79.0, 20)).first)
    }

    @Test fun p128OnTheHeartGraph() {
        val graph = paparazzi.shownOf("r8g4-p128graph", RedSample.full, 1, listOf("heartgraph"))
        val all = graph.joinToString(" | ").take(3000)
        assertTrue(all, graph.none { it.endsWith(" · worked out") })
        assertTrue(all, graph.any { Regex("^HRV \\d+ ms · worked out by Air Live$").matches(it) })
        val i = graph.indexOfFirst { it.startsWith("Total beats") }
        assertTrue(all, i >= 0)
        val block = graph.drop(i).take(4)
        val about = block.firstNotNullOf { Regex("^about ([\\d,]+) \\(estimate\\)$").find(it) }.groupValues[1].replace(",", "").toInt()
        val vs = block.firstNotNullOfOrNull { Regex("^([\\d,]+) beats (above|below) your usual \\(([\\d,]+)–([\\d,]+)\\)$").find(it) }
        if (vs != null) {
            val (gap, side, lo, hi) = vs.destructured
            val want = if (side == "above") about - hi.replace(",", "").toInt() else lo.replace(",", "").toInt() - about
            assertEquals("the gap is the shown numbers' own: $block", want, gap.replace(",", "").toInt())
        } else assertNotNull(block.joinToString(), block.firstOrNull { it.startsWith("Normal for you") })
    }
}

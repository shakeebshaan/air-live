package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 5.2 row 16, fork D: critic round 2's P-16 (one usual), C-48 (rounding and labels), P-20 (days on target), P-23 (AI
 * durations) and the language choice named while it is hidden.
 */
class Row16DTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val today: LocalDate = LocalDate.of(2026, 12, 6)
    private val now: Instant = today.atStartOfDay(zone).plusSeconds(19 * 3600L).toInstant()

    /** 28 steady days before [today] (resting 58 to 61, everything else flat) and today with resting [rest]. */
    private fun days(rest: Double): List<DayRec> = (28 downTo 0).map { k ->
        val d = today.minusDays(k.toLong())
        val start = d.minusDays(1).atStartOfDay(zone).plusSeconds(23 * 3600L).toInstant()
        DayRec(
            d, steps = 8000, distM = 6000.0, rest = if (k == 0) rest else 58.0 + (k % 4), hrv = 45.0, breath = 14.5, skin = 0.0,
            night = Sleep(start, start.plusSeconds(455 * 60L), 430, deep = 80, rem = 95, awake = 25), stress = 30,
        )
    }

    /** One state as the app builds it: the kept day lines, Health Connect's resting points for the 29 days it reads, the day summary. */
    private fun state(rest: Int): UiState {
        val ds = days(rest.toDouble())
        val pts = ds.filter { !it.date.isBefore(today.minusDays(29)) }.map { DayPoint(it.date, it.rest!!) }
        val ins = Insights.compute(InsIn(ds, emptyMap(), now, zone, null, trends = mapOf(Kind.RESTING_HR to pts), tags = emptyMap(), end = 0))
        return UiState(history = BandDay(null, emptyMap(), restingHr = rest, readAt = now), ins = ins)
    }

    private fun lead(s: String): String = Regex("^(\\d+)").find(s)!!.groupValues[1]

    // ------------------------------------------------------------ P-16

    /** One state: the Heart tab (and Today's card), Trends and Today's headline give the same side and the same gap. */
    @Test fun p16_oneStateOneVerdictAndOneGapOnHeartTrendsAndTheHeadline() {
        DayTags.now = emptyMap()
        val s = state(64)
        val ins = s.insight!!
        val heart = YourUsual.rest(s)!!
        val trends = trRows(ins, 480, null).getValue("rest")
        val head = Headlines.pick(ins.year, ins.today, now, zone, emptyList(), emptyList(), null, null)
        assertNotNull(head)
        assertEquals("rest", head!!.key)
        val gap = lead(heart.line)
        assertTrue(heart.line, heart.line.startsWith("$gap above your usual ("))
        assertEquals("$gap bpm above your usual", trends.line)
        assertEquals("Resting heart rate $gap bpm above your usual", head.text)
        assertEquals(Tone.WATCH, heart.tone)
        assertEquals(heart.tone, trends.tone)
        assertEquals("Watch", heart.word)
        // the band is the 30 days before today from the kept day lines (YourUsual), as Trends reads them
        val n = ins.bands.getValue(Kind.RESTING_HR)
        val u = YourUsual.of(today, emptySet()) { d -> ins.year.firstOrNull { it.date == d }?.rest }!!
        assertEquals(u.lo, n.lo, 1e-9); assertEquals(u.hi, n.hi, 1e-9)
        assertEquals("${Fmt.num(64.0 - YourUsual.shown(n.hi, 1.0))}", gap)
    }

    /** Inside the usual on one screen = inside on all of them (no headline about it either). */
    @Test fun p16_insideIsNormalEverywhere() {
        DayTags.now = emptyMap()
        val s = state(60)
        val ins = s.insight!!
        assertEquals(0, YourUsual.rest(s)!!.side)
        assertTrue(YourUsual.rest(s)!!.line.startsWith("normal for you"))
        assertEquals("normal for you", trRows(ins, 480, null).getValue("rest").line)
        assertTrue(Headlines.pick(ins.year, ins.today, now, zone, emptyList(), emptyList(), null, null)?.key != "rest")
    }

    /** Four questions keeps its 7-day average (its own rule) and says so on its number. */
    @Test fun p16_fourQuestionsSaysItsNumbersAreSevenDayAverages() {
        val ds = days(64.0)
        val a = Ranks.four(FourIn(today, today, ds, emptySet()))[0]
        assertEquals("heart", a.id)
        assertTrue(a.number, a.number.endsWith(" · " + Ranks.AVG7))
    }

    // ------------------------------------------------------------ C-48

    @Test fun c48a_aGapThatRoundsToNothingIsNormal() {
        // the critic's case: a usual of 58.25 to 61.0 and a resting 58 read "Good · 0 below your usual (58–61)"
        assertEquals("normal for you (58–61)", Fmt.vsUsual(58.0, 58.25, 61.0))
        assertEquals(Tone.GOOD, toneOf(58.0, 58.25, 61.0, false, 1.0))
        assertEquals("Normal", toneWord(58.0, 58.25, 61.0, false, 1.0))
        val rest = Metrics.byKey.getValue("rest")
        assertEquals("normal for you", slVs(rest, 58.0, 58.25 to 61.0))
        // shown 57 against shown 58: one below, on the line and on the pill
        assertEquals("1 below your usual (58–61)", Fmt.vsUsual(57.4, 58.4, 61.0))
        assertEquals("1 bpm below your usual", slVs(rest, 57.4, 58.4 to 61.0))
        assertEquals("Good", toneWord(57.4, 58.4, 61.0, false, 1.0))
        // sleep in hours, written in minutes: 12 seconds over the top is not "0 min above"
        val sleep = Metrics.byKey.getValue("sleep")
        assertEquals("normal for you", slVs(sleep, 7.0 + 0.2 / 60, 6.5 to 7.0))
        assertEquals("${Fmt.dur(3)} above your usual", slVs(sleep, 7.0 + 3.0 / 60, 6.5 to 7.0))
        // a raw step (0) compares as before
        assertEquals(Tone.WATCH, toneOf(66.0, 55.0, 61.0, false))
    }

    @Test fun c48b_theWaistRatioSaysTheSideOfTheNumberItShows() {
        val (r, dec) = waistShown(89.9 / 180)
        assertEquals(3, dec)
        assertEquals("0.499", Fmt.num(89.9 / 180, dec))
        assertTrue(r < ScaleMath.WAIST_LINE)
        val (r2, dec2) = waistShown(0.4996)
        assertEquals("0.500", Fmt.num(0.4996, dec2))
        assertFalse(r2 < ScaleMath.WAIST_LINE - 1e-9) // "at or over", as written
        assertEquals(2, waistShown(0.47).second)
    }

    @Test fun c48c_theSleepDebtTileIsFourteenNights() {
        val debt = Metrics.byKey.getValue("debt")
        assertEquals("14 nights", Dash.seriesVal(debt, mapOf(today to 95.0), today).note)
        val sleep = Metrics.byKey.getValue("sleep")
        assertEquals("Last night", Dash.seriesVal(sleep, mapOf(today to 7.2), today).note)
    }

    // ------------------------------------------------------------ P-23

    @Test fun p23_aiAnswersWriteDurationsAsTheScreensDo() {
        assertEquals("you slept ${Fmt.dur(395)}", AiCheck.durations("you slept 395 min"))
        assertEquals("Sleep averaged ${Fmt.dur(390)} a night, inside your usual ${Fmt.dur(390)} to ${Fmt.dur(425)}.",
            AiCheck.durations("Sleep averaged 390 min a night, inside your usual 390 to 425 min."))
        assertEquals("Stress minutes were ${Fmt.dur(45)}.", AiCheck.durations("Stress minutes were 45 minutes."))
        assertEquals("A 6 min/km pace, 7.5 min, at 23:10 min", AiCheck.durations("A 6 min/km pace, 7.5 min, at 23:10 min"))
        assertEquals("Readiness 72 of 100", AiCheck.durations("Readiness 72 of 100"))
        // the check runs on the minutes as sent; the kept text is the screens' form
        val reg = Registry().apply { add("sleep", 435.0, 5.0, "min asleep"); names["sleep"] = "sleep"; dayOffsets += -1 }
        val r = AiCheck.check(listOf(AiPoint("You slept 435 min on day -1.", listOf("sleep"), listOf(435.0))), reg)
        assertEquals(1, r.kept.size)
        assertEquals("You slept ${Fmt.dur(435)} on day -1.", r.kept[0].text)
    }

    // ------------------------------------------------------------ the language choice while it is hidden

    @Test fun theLanguageChoiceIsNamedOnlyWhileItIsInTheApp() {
        if (Flags.LANGUAGES) return
        assertFalse(LookText.PRIVACY, LookText.PRIVACY.contains("anguage"))
        assertTrue(LookText.PRIVACY.startsWith("Sunlight mode"))
    }
}

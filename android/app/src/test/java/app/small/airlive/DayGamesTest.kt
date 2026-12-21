package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.min

/** 4.14b fork B: X1 raids and their grams, X2 quest minutes, X9 cards and ticks, X10 usual and verdicts, the runs, kept lines and words. Made-up traces only. */
class DayGamesTest {
    private val z = Zones(35, 58)
    private val day: LocalDate = LocalDate.of(2026, 12, 6)
    private val eps = 1e-6

    private fun hr(vararg spans: Triple<Int, Int, Int>): IntArray {
        val a = IntArray(1440)
        for ((from, to, bpm) in spans) for (i in from until to) a[i] = bpm
        return a
    }

    // ------------------------------------------------------------ the curve

    @Test fun crossoverCurveIsThePublishedPointsWithStraightLines() {
        assertEquals(0.15, Substrate.carb(20.0), eps)
        assertEquals(0.15, Substrate.carb(30.0), eps)
        assertEquals(0.40, Substrate.carb(50.0), eps)
        assertEquals(0.475, Substrate.carb(57.5), eps)
        assertEquals(0.90, Substrate.carb(95.0), eps)
        val (lo, hi) = Substrate.carbRange(95.0)
        assertEquals(0.75, lo, eps)
        assertEquals(1.0, hi, eps)
        val (flo, fhi) = Substrate.fatRange(50.0)
        assertEquals(1 - 0.55, flo, eps)
        assertEquals(1 - 0.25, fhi, eps)
    }

    // ------------------------------------------------------------ X10 active minutes

    @Test fun activeMinutesCountOnceFrom40AndTwiceFrom60PercentOfReserve() {
        assertEquals(0, DayGamesMath.activeWeight(0, z))
        assertEquals(0, DayGamesMath.activeWeight(100, z))
        assertEquals(1, DayGamesMath.activeWeight(109, z))
        assertEquals(2, DayGamesMath.activeWeight(135, z))
        val cum = DayGamesMath.activeCum(hr(Triple(600, 610, 120), Triple(610, 615, 150)), z)
        assertEquals(10 + 10, cum.last())
        assertEquals(1440, cum.size)
        assertEquals(DayGamesMath.reachMinute(cum, 10.0), 610)
        assertNull(DayGamesMath.reachMinute(cum, 21.0))
        assertEquals(25, DayGamesMath.worn(hr(Triple(0, 25, 70))))
    }

    @Test fun fifteenMinuteCurveReachesWithStraightLinesInside() {
        assertEquals(41, DayGamesMath.reachBlocks(listOf(0, 10, 30), 25.0))
        assertEquals(15, DayGamesMath.reachBlocks(listOf(10, 10), 10.0))
        assertNull(DayGamesMath.reachBlocks(listOf(0, 10, 30), 31.0))
        val cum = IntArray(40) { it + 1 }
        assertEquals(listOf(15, 30, 40), DayGamesMath.blocks(cum, 45))
    }

    // ------------------------------------------------------------ X1 raids

    @Test fun wakingHoursAreTheHoursNearestWakeAndBed() {
        assertEquals((7 until 23).toList(), DayGamesMath.slots(420, 1380))
        assertEquals((7 until 24).toList(), DayGamesMath.slots(395, 1410))
        assertEquals((6 until 24).toList(), DayGamesMath.slots(350, 1500))
        assertEquals(147, DayGamesMath.zone3(z))
    }

    @Test fun aRaidIsFiveMinutesInARowInZone3() {
        val h = hr(Triple(480, 485, 150), Triple(600, 604, 150), Triple(700, 703, 150), Triple(703, 705, 160))
        assertEquals(listOf(480 until 485, 700 until 705), DayGamesMath.zoneRuns(h, 1440, 147))
        assertEquals(listOf(480 until 485), DayGamesMath.zoneRuns(h, 690, 147))
        val merged = DayGamesMath.spans(listOf(600 until 610), listOf(605 until 621, 900 until 920))
        assertEquals(listOf((600..620) to true, (900 until 920) to true), merged)
    }

    @Test fun circuitsBecomeMinuteSpansOfTheDay() {
        val start = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val runs = listOf(
            CircuitRun(start + 600 * 60_000L, start + 612 * 60_000L + 30_000L, emptyList(), emptyList(), emptyList(), null, null, null),
            CircuitRun(start - 60_000L, start + 60_000L, emptyList(), emptyList(), emptyList(), null, null, null),
        )
        assertEquals(listOf(600 until 613), DayGamesMath.circuitSpans(runs, start, 1440))
    }

    @Test fun gramsFromBandCaloriesAreARangeFromTheCurve() {
        val h = hr(Triple(600, 605, 150))
        val band = DoubleArray(1440) { if (it in 600 until 605) 10.0 else Double.NaN }
        val r = DayGamesMath.raid(600 until 605, false, h, z, RaidEnergy(band))
        assertEquals(KcalFrom.BAND, r.from)
        assertEquals(50.0, r.kcal!!, eps)
        val (a, b) = Substrate.carbRange(z.hrr(150).toDouble())
        assertEquals(50.0 * a / 4, r.carbLo!!, eps)
        assertEquals(50.0 * b / 4, r.carbHi!!, eps)
        assertTrue(r.carbLo!! < r.carbHi!!)
        assertEquals(10, r.slot)
        assertEquals(5, r.minutes)
        assertEquals(150, r.avgBpm)
        assertEquals(3, r.topZone)
    }

    @Test fun withoutBandCaloriesKeytelIsWidenedBy20Percent() {
        val h = hr(Triple(600, 605, 150))
        val e = RaidEnergy(DoubleArray(1440) { Double.NaN }, 70.0, 35, true)
        val r = DayGamesMath.raid(600 until 605, false, h, z, e)
        assertEquals(KcalFrom.KEYTEL, r.from)
        val k = DayGamesMath.keytel(150, e)
        assertTrue(k > 10)
        val (a, b) = Substrate.carbRange(z.hrr(150).toDouble())
        assertEquals(5 * k * 0.8 * a / 4, r.carbLo!!, 1e-9)
        assertEquals(5 * k * 1.2 * b / 4, r.carbHi!!, 1e-9)
    }

    @Test fun noEstimateWithoutCaloriesOrAWholeHeartTrace() {
        val h = hr(Triple(600, 605, 150))
        val none = DayGamesMath.raid(600 until 605, false, h, z, null)
        assertNull(none.carbLo)
        assertNotNull(none.why)
        val gap = DayGamesMath.raid(598 until 605, true, h, z, RaidEnergy(DoubleArray(1440) { 10.0 }))
        assertNull(gap.carbLo)
        assertEquals("no heart reading in part of it", gap.why)
    }

    @Test fun theBoardFillsTheHourARaidStartsIn() {
        val h = hr(Triple(8 * 60 + 50, 8 * 60 + 58, 150), Triple(12 * 60, 12 * 60 + 6, 160))
        val b = DayGamesMath.board(day, h, 19 * 60, z, listOf(15 * 60 until 15 * 60 + 20), 420, 1380, "your band's sleep", "your usual", null)
        assertEquals(setOf(8, 12, 15), b.filled)
        assertEquals(3, b.raids.size)
        assertTrue(b.raids.last().circuit)
        assertFalse(b.full)
        assertNull(b.carbLo)
        assertEquals(3, b.noGrams)
        val all = hr(*(7 until 23).map { hh -> Triple(hh * 60 + 10, hh * 60 + 16, 150) }.toTypedArray())
        val full = DayGamesMath.board(day, all, 1440, z, emptyList(), 420, 1380, "", "", null)
        assertTrue(full.full)
        assertEquals(16, full.filled.size)
    }

    @Test fun bandCaloriesOnlyFromFineRecords() {
        val start = day.atStartOfDay(ZoneOffset.UTC).toInstant()
        val coarse = HcRow(Kind.TOTAL_KCAL, "band", start, start.plusSeconds(3600), 120.0)
        assertNull(DayGamesMath.bandKcal(listOf(coarse), start.toEpochMilli(), 1440))
        val fine = HcRow(Kind.TOTAL_KCAL, "band", start.plusSeconds(600 * 60), start.plusSeconds(610 * 60), 50.0)
        val per = DayGamesMath.bandKcal(listOf(coarse, fine, fine.copy(kind = Kind.ACTIVE_KCAL)), start.toEpochMilli(), 1440)!!
        assertEquals(5.0, per[605], eps)
        assertTrue(per[100].isNaN())
    }

    @Test fun wakeAndBedFromTheBandsNights() {
        val zone = ZoneOffset.UTC
        fun night(d: LocalDate, bedMin: Int, wakeMin: Int) = DayRec(
            d, night = Sleep(d.minusDays(1).atStartOfDay(zone).toInstant().plusSeconds(bedMin * 60L), d.atStartOfDay(zone).toInstant().plusSeconds(wakeMin * 60L), 420),
        )
        val recs = (0L..5L).associate { k -> day.minusDays(k).let { it to night(it, 1380 + k.toInt() * 5, 400 + k.toInt() * 10) } }
        assertEquals(400, DayGamesMath.wakeOn(day, recs, zone))
        assertEquals(1380, DayGamesMath.bedOn(day.minusDays(1), recs, zone))
        assertEquals(430, DayGamesMath.usualWake(recs, day, zone))
        assertNull(DayGamesMath.usualWake(recs, day.minusDays(4), zone))
    }

    // ------------------------------------------------------------ X2 quest

    @Test fun questCountsWholeMinutesInTheBandAndSkipsPauses() {
        val t0 = 1_800_000_000_000L
        val run = QuestRun(t0, 20, listOf(t0 + 5 * 60_000L to t0 + 10 * 60_000L))
        val (n, done, med) = DayGamesMath.questCount(run, t0 + 30 * 60_000L, 111, 130, { 120 }, z)
        assertEquals(20, n)
        assertEquals(t0 + 25 * 60_000L, done)
        assertEquals(z.hrr(120).toDouble(), med!!, eps)
        val (n2, done2, _) = DayGamesMath.questCount(run.copy(target = 45), t0 + 30 * 60_000L + 30_000L, 111, 130, { 120 }, z)
        assertEquals(25, n2)
        assertNull(done2)
        val (n3, _, med3) = DayGamesMath.questCount(QuestRun(t0, 20), t0 + 10 * 60_000L, 111, 130, { k -> if (k % 2 == 0L) 140 else 0 }, z)
        assertEquals(0, n3)
        assertNull(med3)
        val paused = QuestRun(t0, 20, listOf(t0 + 60_000L to null))
        assertTrue(paused.paused)
        assertEquals(1, DayGamesMath.questCount(paused, t0 + 30 * 60_000L, 111, 130, { 120 }, null).first)
    }

    @Test fun questLinesRoundTrip() {
        val r = QuestRun(1_800_000_000_000L, 30, listOf(1L to 2L, 3L to null), null)
        assertEquals(r, QuestRun.parse(r.line()))
        val ended = QuestRun(5L, 45, emptyList(), 9L)
        assertEquals(ended, QuestRun.parse(ended.line()))
        assertNull(QuestRun.parse("x,30,,"))
        assertNull(QuestRun.parse(null))
        val q = QuestDay(day, 30, 31, true)
        assertEquals(q, QuestDay.parse(q.line()))
        assertEquals(30, DayGamesMath.target(null))
        assertEquals(45, DayGamesMath.target("45"))
        assertEquals(30, DayGamesMath.target("25"))
        val v = QuestView(true, 1L, 111, 130, QuestRun(1L, 20), minutes = 20, medianHrr = 50.0)
        assertTrue(v.done)
        assertEquals(0.45, v.fat!!.first, eps)
        assertEquals(DayGamesMath.burnBand(35, BurnBand()), 111 to 130)
    }

    // ------------------------------------------------------------ X9 bingo

    private val all = BingoNeed.entries.toSet()

    @Test fun aDayAlwaysDrawsTheSameNineTasks() {
        val a = DayGamesMath.draw(day, all)!!
        assertEquals(a, DayGamesMath.draw(day, all))
        assertEquals(9, a.size)
        assertEquals(9, a.map { it.id }.toSet().size)
        assertNull(DayGamesMath.draw(day, emptySet()))
        val noSteps = DayGamesMath.draw(day, all - BingoNeed.STEPS)!!
        assertTrue(noSteps.none { it.need == BingoNeed.STEPS })
        val (have, lack) = DayGamesMath.drawable(emptySet())
        assertEquals(4, have)
        assertEquals(listOf(BingoNeed.MEALS, BingoNeed.FLOORS, BingoNeed.ZONES, BingoNeed.BEDGOAL, BingoNeed.SLEEP, BingoNeed.STEPS, BingoNeed.AGE), lack)
        assertEquals(16, DayGamesMath.POOL.size)
    }

    @Test fun tasksTickFromTheReadings() {
        val st = IntArray(1440)
        for (i in 480 until 540) st[i] = 100
        for (h in 10..16) st[h * 60 + 5] = 300
        val h = hr(Triple(600, 612, 150), Triple(700, 726, 120))
        val i = BingoIn(
            nowMin = 1170, steps = 9000, stepMin = st, hr = h, zones = z, burnLo = 111, burnHi = 130, circuits = listOf(600, 800),
            mealWalk = true, floors = 3.0, bedMin = 290, bedGoal = 300, asleep = 430, labKeys = setOf("lab.breath"), raids = 1,
        )
        for (t in DayGamesMath.POOL) assertTrue(t.id, DayGamesMath.tick(t, i))
        val early = BingoIn(nowMin = 605, stepMin = IntArray(1440) { if (it in 480 until 489) 120 else 0 }, hr = h, zones = z, burnLo = 111, burnHi = 130, bedMin = 320, bedGoal = 300, asleep = 419, circuits = listOf(800))
        for (id in listOf("zone10", "fatburn20", "active30", "brisk10", "hours8", "steps5k15", "steps8k", "bedtime", "sleep7", "circuits2", "circuitam", "breathe", "game", "raid", "floors3", "mealwalk"))
            assertFalse(id, DayGamesMath.tick(DayGamesMath.POOL_BY_ID.getValue(id), early))
    }

    @Test fun linesAreRowsColumnsAndDiagonals() {
        assertEquals(2, DayGamesMath.lines(setOf(0, 1, 2, 4, 8)))
        assertEquals(8, DayGamesMath.lines((0 until 9).toSet()))
        assertEquals(0, DayGamesMath.lines(setOf(0, 1, 5)))
        val m = DayGamesMath.mask(setOf(0, 4, 8, 12))
        assertEquals(setOf(0, 4, 8), DayGamesMath.cells(m))
    }

    @Test fun aKeptCardKeepsItsTasksAndTicks() {
        val tasks = DayGamesMath.draw(day, all)!!
        val kept = BingoKept(day, tasks.map { it.id }.reversed(), DayGamesMath.mask(setOf(0, 1, 2)))
        assertEquals(kept, BingoKept.parse(kept.line()))
        val c = DayGamesMath.card(day, kept, emptySet(), BingoIn(nowMin = 600))!!
        assertEquals(tasks.reversed(), c.tasks)
        assertEquals(setOf(0, 1, 2), c.ticked)
        assertEquals(1, c.lines)
        assertFalse(c.full)
        val fresh = DayGamesMath.card(day.plusDays(1), kept, all, BingoIn(nowMin = 600))!!
        assertEquals(DayGamesMath.draw(day.plusDays(1), all), fresh.tasks)
        assertNull(DayGamesMath.card(day.plusDays(1), kept, emptySet(), BingoIn(nowMin = 600)))
    }

    // ------------------------------------------------------------ X10 usual and verdicts

    /** A kept day: worn 10 h, [total] active minutes reached all at once in the 15 minutes from block [k]. */
    private fun log(d: LocalDate, total: Int, k: Int, worn: Int = 600) =
        GameDayLog(d, worn, total, List(96) { if (it < k) 0 else total }, 16, 0, 0)

    private val logs: Map<LocalDate, GameDayLog> = listOf(
        log(day.minusWeeks(1), 70, 48), log(day.minusWeeks(2), 60, 40), log(day.minusWeeks(3), 50, 44), log(day.minusWeeks(4), 40, 40),
    ).associateBy { it.date }

    @Test fun theTargetIsTheUsualAndItsUsualTime() {
        val cum = IntArray(700) { if (it < 600) 0 else min(it - 599, 100) }
        val b = DayGamesMath.boss(day, cum, 700, logs, emptySet())
        assertTrue(b.shown)
        assertEquals(55.0, b.usual!!.median, eps)
        assertEquals(4, b.usual!!.weeks)
        // 10:00 + 15 x 55/60 = 10:13.75 and 12:00 + 15 x 55/70 = 12:11.8: the middle is 11:13
        assertEquals(2, b.reachedDays)
        assertEquals(673, b.usualTime)
        assertEquals(655, b.beatenAt)
        assertTrue(b.ahead)
        assertEquals(100, b.today)
        val tagged = DayGamesMath.boss(day, cum, 700, logs, setOf(day))
        assertNull(tagged.beatenAt)
        val thin = DayGamesMath.boss(day, cum, 700, logs.filterKeys { it.isAfter(day.minusWeeks(3)) }, emptySet())
        assertFalse(thin.shown)
        assertNull(thin.beatenAt)
        val short = logs.mapValues { it.value.copy(worn = 400) }
        assertNull(DayGamesMath.boss(day, cum, 700, short, emptySet()).usual)
    }

    @Test fun finishedDaysAreJudgedOnce() {
        assertEquals('B', DayGamesMath.judge(day.minusWeeks(1), logs, emptySet()))
        assertEquals('F', DayGamesMath.judge(day.minusWeeks(2), logs, emptySet()))
        assertEquals('F', DayGamesMath.judge(day.minusWeeks(1), logs, setOf(day.minusWeeks(1))))
        assertEquals(' ', DayGamesMath.judge(day, logs, emptySet()))
        val early = logs + (day.minusWeeks(1) to log(day.minusWeeks(1), 70, 30))
        assertEquals('A', DayGamesMath.judge(day.minusWeeks(1), early, emptySet()))
        val low = logs + (day.minusWeeks(1) to log(day.minusWeeks(1), 30, 30))
        assertEquals('N', DayGamesMath.judge(day.minusWeeks(1), low, emptySet()))
        val offWrist = logs + (day.minusWeeks(1) to log(day.minusWeeks(1), 30, 30, worn = 300))
        assertEquals('F', DayGamesMath.judge(day.minusWeeks(1), offWrist, emptySet()))
    }

    @Test fun keptDayLinesRoundTrip() {
        val l = GameDayLog(day, 812, 64, listOf(0, 3, 9), 16, 12, 14, 'A')
        assertEquals(l, GameDayLog.parse(l.line()))
        val open = GameDayLog(day, 0, null, emptyList(), 0, 0, 0)
        assertEquals(open, GameDayLog.parse(open.line()))
        assertNull(GameDayLog.parse("2026-12-06,x"))
    }

    // ------------------------------------------------------------ runs

    @Test fun aFrozenDayPausesARunWithoutBreakingIt() {
        val s = mapOf(day.minusDays(1) to 1, day.minusDays(2) to -1, day.minusDays(3) to 1, day.minusDays(4) to 0, day.minusDays(5) to 1)
        assertEquals(2, DayGamesMath.streak(day, false) { s[it] })
        assertEquals(3, DayGamesMath.streak(day, true) { s[it] })
        assertEquals(0, DayGamesMath.streak(day, false) { null })
        assertEquals(3, DayGamesMath.bestStreak(mapOf(day to 1, day.plusDays(1) to 1, day.plusDays(2) to -1, day.plusDays(3) to 1, day.plusDays(4) to 0, day.plusDays(5) to 1)))
        assertEquals(1, DayGamesMath.bestStreak(mapOf(day to 1, day.plusDays(2) to 1)))
        assertEquals(0, DayGamesMath.bestStreak(emptyMap()))
    }

    @Test fun sumsGatherEveryGamesRunAndBest() {
        val past = listOf(
            GameDayLog(day.minusDays(1), 700, 50, emptyList(), 16, 16, 18, 'B'),
            GameDayLog(day.minusDays(2), 700, 50, emptyList(), 16, 16, 17, 'F'),
            GameDayLog(day.minusDays(3), 700, 50, emptyList(), 16, 16, 20, 'A'),
            GameDayLog(day.minusDays(4), 700, 20, emptyList(), 16, 9, 9, 'N'),
        ).associateBy { it.date }
        val quests = mapOf(day.minusDays(1) to QuestDay(day.minusDays(1), 30, 30, true), day.minusDays(2) to QuestDay(day.minusDays(2), 30, 12, false))
        val cards = mapOf(day.minusDays(1) to BingoKept(day.minusDays(1), List(9) { "game" }, DayGamesMath.mask((0 until 9).toSet())))
        val m = DayGamesMath.sums(day, past, quests, cards, setOf(day.minusDays(2)), null, null, null, null)
        assertEquals(2, m.fullRun)
        assertEquals(2, m.fullBoards)
        assertEquals(16, m.bestHours)
        assertEquals(day.minusDays(1), m.bestHoursOn)
        assertEquals(1, m.questRun)
        assertEquals(1, m.questDays)
        assertEquals(8, m.bestLines)
        assertEquals(1, m.fullCards)
        assertEquals(2, m.bossRun)
        assertEquals(2, m.bossBest)
        assertEquals(2, m.bossBeaten)
        assertEquals(1, m.bossAhead)
        assertEquals(3, m.bossJudged)
        val untagged = DayGamesMath.sums(day, past, quests, cards, emptySet(), null, null, null, null)
        assertEquals(3, untagged.fullRun)
        assertEquals(3, untagged.fullBoards)
        assertEquals(2, untagged.bossRun)
    }

    // ------------------------------------------------------------ words

    @Test fun wordsAreRangesWithSourcesAndNoGameTalk() {
        val texts = listOf(DayGamesText.PRIVACY, DayGamesText.RAID_METHOD) + DayGamesText.FEATURES.keys + DayGamesText.FEATURES.values +
            DayGamesText.NO_SUM.values + DayGamesMath.POOL.flatMap { listOf(it.title, it.how) } + BingoNeed.entries.map { it.words } +
            DayGamesText.NUMS.flatMap { it.whats + it.not + it.weak } + KcalFrom.entries.map { it.words }
        val banned = listOf("tank", "depleted", "score", "combo", "level", "xp", "points", "lives", "boss", "monster", "coins?", "used up")
        for (t in texts) {
            assertFalse(t, t.contains("!") || t.contains("% full"))
            for (w in banned) assertFalse("\"$w\" in: $t", Regex("\\b$w\\b").containsMatchIn(t.lowercase()))
        }
        for (n in DayGamesText.NUMS) {
            assertTrue(n.id, n.not.endsWith(".") && n.weak.endsWith("."))
            assertTrue(n.id, n.whats.isNotEmpty())
        }
        assertTrue(DayGamesText.PRIVACY.contains("filesDir/daygames"))
        assertTrue(DayGamesText.RAID_METHOD.contains(Substrate.SOURCE.substringBefore(';')))
        assertEquals(Src.WORKED, X414b.cards["Games"])
        assertTrue("Games" in X414b.noSum)
        for (k in DayGamesText.FEATURES.keys) assertTrue(k, X414b.features.containsKey(k))
    }
}

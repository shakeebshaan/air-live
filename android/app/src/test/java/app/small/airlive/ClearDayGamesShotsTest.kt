package app.small.airlive

import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/*
 * 4.14b fork B renders: the Games card on Today, the Games place, X1 carb-burn raids, X2 fasted zone quest (before, running,
 * paused, done, not fasting), X9 move bingo (lines, full card, no card) and X10 daily target (ahead, behind, thin), with two
 * method sheets; light and dark. Made-up numbers only, on the sample's day (Sunday 6 Dec 2026, 19:30).
 */
internal object DayGamesShots {
    val today: LocalDate = Sample34.today
    private val zone = Sample34.zone
    private fun at(h: Int, m: Int): Long = today.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private const val NOW = 19 * 60 + 30

    private fun raid(h0: Int, m0: Int, len: Int, avg: Int, top: Int, lo: Double?, hi: Double?, circuit: Boolean = false, from: KcalFrom? = KcalFrom.BAND, why: String? = null): Raid {
        val s = h0 * 60 + m0
        return Raid(s, s + len, circuit, h0, avg, top, lo?.let { it * 6 }, if (lo == null) null else from, lo, hi, why)
    }

    private val raids = listOf(
        raid(7, 40, 12, 151, 3, 7.4, 13.9),
        raid(8, 15, 6, 149, 3, 3.1, 6.0),
        raid(10, 5, 7, 156, 3, 4.6, 8.1, from = KcalFrom.KEYTEL),
        raid(12, 30, 14, 162, 4, 10.8, 17.2, circuit = true),
        raid(13, 2, 7, 150, 3, null, null, why = "no heart reading in part of it"),
        raid(17, 20, 28, 158, 4, 22.5, 36.0),
        raid(18, 55, 8, 153, 3, 5.2, 9.0),
    )

    val board = RaidBoard(
        today, (7 until 23).toList(), 412, 1395, "your band's sleep", "the middle of your last 14 nights", raids, 147,
        raids.mapNotNull { it.carbLo }.sum(), raids.mapNotNull { it.carbHi }.sum(), 1, NOW,
    )
    val morningBoard = RaidBoard(today, (7 until 23).toList(), 412, 1395, "your band's sleep", "the middle of your last 14 nights", emptyList(), 147, null, null, 0, 7 * 60 + 25)

    private val usual = UsualOf(38.0, 31.0, 52.0, 6, (1..8).filter { it != 3 && it != 6 }.map { today.minusWeeks(it.toLong()) })
    val ahead = BossView(today, 46, usual, 17 * 60 + 40, 4, 15 * 60 + 50, NOW)
    val behind = BossView(today, 22, usual, 17 * 60 + 40, 4, null, NOW)
    val thin = BossView(today, 22, UsualOf(30.0, 30.0, 30.0, 2, listOf(today.minusWeeks(1), today.minusWeeks(4))), null, 0, null, NOW)

    private val all = BingoNeed.entries.toSet()
    val card = BingoCard(today, DayGamesMath.draw(today, all)!!, setOf(0, 1, 2, 4, 6, 8))
    val fullCard = card.copy(ticked = (0 until 9).toSet())

    private val fastSince = at(5, 40)
    val questBefore = QuestView(true, fastSince, 111, 130)
    val questRunning = QuestView(true, fastSince, 111, 130, QuestRun(at(19, 2), 30), 17, null, 46.0)
    val questPaused = QuestView(true, fastSince, 111, 130, QuestRun(at(19, 2), 30, listOf(at(19, 24) to null)), 17, null, 46.0)
    val questDone = QuestView(true, fastSince, 111, 130, QuestRun(at(18, 20), 30, emptyList(), at(18, 58)), 30, at(18, 58), 47.5)
    val notFasting = QuestView(false, null, 111, 130)

    val sums = GameSums(
        fullRun = 0, fullBoards = 3, bestHours = 12, bestHoursOn = today.minusDays(9),
        questRun = 2, questDays = 9, questBest = 4,
        bestLines = 5, bestLinesOn = today.minusDays(4), fullCards = 1, cardDays = 21,
        bossRun = 3, bossBest = 7, bossBeaten = 19, bossAhead = 8, bossJudged = 34,
    )

    val games = DayGamesUi(true, today, true, board, questRunning, card, 16, emptyList(), ahead, sums)

    fun ui(g: DayGamesUi = games, bpm: Int? = null): UiState {
        val base = CS.ui
        val st = base.copy(out = base.out.copy(dayGames = g))
        return if (bpm == null) st else st.copy(bpm = bpm, connected = true)
    }
}

class ClearDayGamesShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val gr = X414b.ROUTE
    private val d = DayGamesShots

    // the Today card and the Games place
    @Test fun todayCard() = paparazzi.afterAlone(d.ui(), "Today") { GamesTodayCard(it) }
    @Test fun todayCardThinUsual() = paparazzi.afterAlone(d.ui(d.games.copy(boss = d.thin, quest = d.notFasting)), "Today") { GamesTodayCard(it) }
    @Test fun gamesPlace() = paparazzi.both(d.ui(), tab = 0, stack = listOf(gr + "games"))
    @Test fun gamesPlaceBeforeFirstLook() = paparazzi.both(d.ui(DayGamesUi()), tab = 0, stack = listOf(gr + "games"))
    @Test fun gamesPlaceSheet() = paparazzi.both(d.ui(), tab = 0, stack = listOf(gr + "games"), info = GAMES_PLACE_INFO)

    // X1
    @Test fun raids() = paparazzi.both(d.ui(), tab = 0, stack = listOf(gr + "raid"))
    @Test fun raidsMorning() = paparazzi.both(d.ui(d.games.copy(board = d.morningBoard)), tab = 0, stack = listOf(gr + "raid"))
    @Test fun raidsNoZones() = paparazzi.both(d.ui(d.games.copy(zones = false, board = null, boss = null)), tab = 0, stack = listOf(gr + "raid"))
    @Test fun raidsCarbSheet() = paparazzi.both(d.ui(), tab = 0, stack = listOf(gr + "raid"), info = carbInfo(d.board))

    // X2
    @Test fun questBefore() = paparazzi.both(d.ui(d.games.copy(quest = d.questBefore)), tab = 0, stack = listOf(gr + "quest"))
    @Test fun questRunning() = paparazzi.both(d.ui(bpm = 124), tab = 0, stack = listOf(gr + "quest"))
    @Test fun questPaused() = paparazzi.both(d.ui(d.games.copy(quest = d.questPaused), bpm = 138), tab = 0, stack = listOf(gr + "quest"))
    // A done quest counts today in the sums, as DayGamesMath.sums does.
    @Test fun questDone() = paparazzi.both(d.ui(d.games.copy(quest = d.questDone, sums = d.sums.copy(questRun = 3, questDays = 10))), tab = 0, stack = listOf(gr + "quest"))
    @Test fun questNotFasting() = paparazzi.both(d.ui(d.games.copy(quest = d.notFasting)), tab = 0, stack = listOf(gr + "quest"))
    @Test fun questFatSheet() = paparazzi.both(d.ui(bpm = 124), tab = 0, stack = listOf(gr + "quest"), info = fatInfo(d.questRunning))

    // X9
    @Test fun bingo() = paparazzi.both(d.ui(), tab = 0, stack = listOf(gr + "bingo"))
    // Today's full card is in the sums (8 lines today = the most; 2 full cards), as DayGamesMath.sums does.
    @Test fun bingoFullCard() = paparazzi.both(
        d.ui(d.games.copy(card = d.fullCard, sums = d.sums.copy(bestLines = 8, bestLinesOn = d.today, fullCards = 2))), tab = 0, stack = listOf(gr + "bingo"),
    )
    @Test fun bingoNoCard() = paparazzi.both(
        d.ui(d.games.copy(card = null, cardHave = 4, cardMissing = listOf(BingoNeed.MEALS, BingoNeed.STEPS, BingoNeed.SLEEP))), tab = 0, stack = listOf(gr + "bingo"),
    )

    // X10
    @Test fun targetAhead() = paparazzi.both(d.ui(), tab = 0, stack = listOf(gr + "boss"))
    @Test fun targetBehind() = paparazzi.both(d.ui(d.games.copy(boss = d.behind)), tab = 0, stack = listOf(gr + "boss"))
    @Test fun targetThin() = paparazzi.both(d.ui(d.games.copy(boss = d.thin)), tab = 0, stack = listOf(gr + "boss"))
    @Test fun targetUsualSheet() = paparazzi.both(d.ui(), tab = 0, stack = listOf(gr + "boss"), info = usualInfo(d.ahead))
}

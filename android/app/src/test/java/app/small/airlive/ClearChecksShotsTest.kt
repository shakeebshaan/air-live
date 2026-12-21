package app.small.airlive

import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.11 fork T renders: the morning check, the one-minute downshift, the slow breath out and the chest breathing count
 * before, during and after (and when nothing is kept), the check-up day routine, its Today card and the "then against
 * now" page, and the Heart tests list with its new Checks section; light and dark. Made-up data only.
 */
internal object ChecksSamples {
    val now = Sample.now.toEpochMilli()
    private val zone = ZoneId.systemDefault()
    val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
    private const val DAY = 86_400_000L
    private fun dayAt(d: LocalDate, h: Int, m: Int): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** Ten earlier morning checks around 07:00 with the band's resting figure each night. */
    val mornings: List<LabResult> = (1..10).map { k ->
        val d = today.minusDays(k.toLong() * 2)
        val rest = 55 + (k % 3)
        LabResult(dayAt(d, 7, (k * 4) % 20) + 180_000L, "lab.morning", rest + 4.0 + (k % 4) * 0.7, "band resting $rest bpm; at 07:${"%02d".format((k * 4) % 20)}")
    }.sortedBy { it.t }

    private fun lab(run: LabRun?, running: Boolean, results: List<LabResult> = emptyList(), kept: List<LabResult> = emptyList(), prefs: Map<String, String> = emptyMap(), out: OutUi = CS.ui.out) =
        CS.ui.copy(bpm = 64, connected = true, hrStaleS = 0, restLatest = 56 to today, lab = LabUi(run = run, running = running, results = results, justKept = kept, prefs = prefs), out = out)

    /** The heart while sitting: settling from 70 to about 60 with small waves. */
    private val sit: List<Int?> = List(180) { s -> (70 - 9.0 * (1 - Math.exp(-s / 50.0)) + 1.5 * sin(s / 6.0)).roundToInt() }

    val morningIntro = lab(null, false, mornings)
    val morningLive = lab(MorningRun(secs = 112, bpm = 62, trace = sit.take(113), low = 61.4, lowAt = 52, rest = 56, restDate = today, startMin = 7 * 60 + 6, usualMin = 7 * 60 + 8), true, mornings)
    private val mKept = LabResult(now, "lab.morning", 60.6, "band resting 56 bpm; at 08:31; 1 h 23 min later than usual")
    val morningDone = lab(
        MorningRun(secs = 180, trace = sit, low = 60.6, lowAt = 118, rest = 56, restDate = today, startMin = 8 * 60 + 31, usualMin = 7 * 60 + 8, done = true),
        false, mornings + mKept, listOf(mKept),
    )
    val morningThin = lab(
        MorningRun(secs = 180, trace = sit.mapIndexed { i, v -> if (i % 2 == 0) v else null }, rest = 56, restDate = today, startMin = 7 * 60, done = true,
            problem = "Too few readings: no minute had the band's heart rate in 50 of its 60 seconds. Keep the band snug and try again."),
        false, mornings,
    )

    /** A downshift minute: from 84 down to about 68. */
    private val down: List<Int?> = List(60) { s -> if (s < 5) 84 else (84 - 16 * (1 - Math.exp(-(s - 5) / 14.0)) + 1.2 * sin(s / 1.6)).roundToInt() }
    private val downs = (1..8).flatMap { k -> listOf(LabResult(now - k * 2 * DAY, "lab.downshift", 8.0 + k % 3, ""), LabResult(now - k * 2 * DAY + 3_600_000L, "lab.downshift", 9.0 + k % 4 + (8 - k) * 0.4, "")) }.sortedBy { it.t }
    val downIntro = lab(null, false, downs)
    private val d27 = Checks.downshift(down.take(28))!!
    val downLive = lab(DownRun(secs = 27, bpm = down[27], trace = down.take(28), start = d27.start, low = d27.low, lowAt = d27.lowAt, drop = d27.drop, readings = 28), true, downs)
    private val d60 = Checks.downshift(down)!!
    private val dKept = LabResult(now, "lab.downshift", Checks.round1(d60.drop), "from ${d60.start.roundToInt()} to ${d60.low.roundToInt()} bpm; lowest at ${d60.lowAt} s")
    val downDone = lab(DownRun(secs = 60, trace = down, start = d60.start, low = d60.low, lowAt = d60.lowAt, drop = d60.drop, readings = 60, done = true), false, downs + dKept, listOf(dKept))

    /** The slow breath out: heart rising then falling. */
    private val outLine: List<Int?> = List(27) { s -> (72 + 6 * sin(s / 8.0) - s * 0.25).roundToInt() }
    private val outs = (1..6).map { k -> LabResult(now - k * 3 * DAY, "lab.breathOut", 18.0 + k * 0.9, "heart 72 at the start; lowest 66; 70 at the end") }.sortedBy { it.t }
    val outIntro = lab(null, false, outs)
    val outNormal = lab(OutRun(phase = OutPhase.NORMAL, taps = 2, bpm = 72), true, outs)
    val outGoing = lab(OutRun(phase = OutPhase.OUT, taps = 3, seconds = 17.3, bpm = 69, trace = outLine.take(18)), true, outs)
    private val oKept = LabResult(now, "lab.breathOut", 26.4, "heart 72 at the start; lowest 66; 69 at the end")
    val outDone = lab(OutRun(phase = OutPhase.DONE, taps = 3, seconds = 26.4, trace = outLine, hrStart = 72, hrLow = 66, hrEnd = 69, done = true), false, outs + oKept, listOf(oKept))

    /** A made-up minute on a chest at 13 breaths a minute, worked out by the same arithmetic the phone uses. */
    val chest: Checks.Chest = Checks.chest((0 until 1500).map { i ->
        val s = i / 25.0
        Checks.Acc(s, (0.22 * sin(2 * PI * 13.0 / 60.0 * s) + 0.01 * sin(i * 1.7)).toFloat(), (0.01 * sin(i * 2.3)).toFloat(), 9.81f)
    })
    private val chestHeart: List<Int?> = List(60) { s -> (62 + 4 * sin(2 * PI * 13.0 / 60.0 * (s + 1.0))).roundToInt() }
    val chestIntro = lab(null, false)
    val chestLive = lab(ChestRun(secs = 38, bpm = 63, heart = chestHeart.take(39)), true)
    private val cKept = LabResult(now, "lab.chestBreath", chest.rate ?: 13.0, "13 breaths; counted by the phone")
    val chestDone = lab(ChestRun(secs = 60, heart = chestHeart, res = chest, done = true), false, listOf(cKept), listOf(cKept))
    val chestMoved = lab(ChestRun(secs = 60, heart = chestHeart, res = Checks.Chest(false, Checks.MOVED), problem = Checks.MOVED, done = true), false)

    // ---- U8: the sample day (Sunday 6 Dec) is the check-up day by the day-of-month rule

    private val dayRule = mapOf(Checks.U8_DAY to "${today.dayOfMonth}")
    private val firstDay = today.minusMonths(2).withDayOfMonth(today.dayOfMonth)
    private val lastDay = today.minusMonths(1).withDayOfMonth(today.dayOfMonth)
    private val checkLab = listOf(
        LabResult(dayAt(firstDay, 7, 10), "lab.morning", 63.2), LabResult(dayAt(firstDay, 7, 20), "lab.standup", 22.0), LabResult(dayAt(firstDay, 7, 35), "lab.stepTest", 121.0),
        LabResult(dayAt(lastDay, 7, 5), "lab.morning", 61.0), LabResult(dayAt(lastDay, 7, 15), "lab.standup", 19.0), LabResult(dayAt(lastDay, 7, 30), "lab.stepTest", 117.0),
        LabResult(dayAt(today, 7, 4), "lab.morning", 60.4), LabResult(dayAt(today, 7, 14), "lab.standup", 19.5),
    )
    private val scale = ScaleUi(
        ready = true,
        waists = listOf(firstDay to 86.5, lastDay to 85.6, today to 84.9),
        weighIns = listOf(ScaleWeighIn(dayAt(firstDay, 7, 45), 74.2, true), ScaleWeighIn(dayAt(lastDay, 7, 40), 73.5, true)),
    )
    private val kept = listOf(Checkup(firstDay, setOf("morning", "standup", "steptest", "waist", "weight")), Checkup(lastDay, setOf("morning", "standup", "steptest", "waist", "weight")), Checkup(today, setOf("morning", "standup", "waist")))
    private val outWith = CS.ui.out.copy(scale = scale, checks = ChecksUi(ready = true, checkups = kept))
    val checkupToday = lab(null, false, mornings + checkLab, prefs = dayRule, out = outWith)
    val checkupNext = lab(null, false, mornings, out = CS.ui.out.copy(checks = ChecksUi(ready = true)))
    val compare = checkupToday
    val testsList = lab(null, false, mornings + downs + outs)
}

class ClearChecksShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun test(st: UiState, id: String) = paparazzi.both(st, tab = 1, stack = listOf("tests", "test:$id"))

    // O1
    @Test fun morningIntro() = test(ChecksSamples.morningIntro, "morning")
    @Test fun morningRunning() = test(ChecksSamples.morningLive, "morning")
    @Test fun morningResultOffHour() = test(ChecksSamples.morningDone, "morning")
    @Test fun morningTooFewReadings() = test(ChecksSamples.morningThin, "morning")
    // O6
    @Test fun downshiftIntro() = test(ChecksSamples.downIntro, "downshift")
    @Test fun downshiftRunning() = test(ChecksSamples.downLive, "downshift")
    @Test fun downshiftResult() = test(ChecksSamples.downDone, "downshift")
    // O8
    @Test fun breathOutIntro() = test(ChecksSamples.outIntro, "breathout")
    @Test fun breathOutNormalBreaths() = test(ChecksSamples.outNormal, "breathout")
    @Test fun breathOutGoing() = test(ChecksSamples.outGoing, "breathout")
    @Test fun breathOutResult() = test(ChecksSamples.outDone, "breathout")
    // O9
    @Test fun chestIntro() = test(ChecksSamples.chestIntro, "chestbreath")
    @Test fun chestRunning() = test(ChecksSamples.chestLive, "chestbreath")
    @Test fun chestResult() = test(ChecksSamples.chestDone, "chestbreath")
    @Test fun chestMovedNothingShown() = test(ChecksSamples.chestMoved, "chestbreath")
    // U8
    @Test fun checkupToday() = paparazzi.both(ChecksSamples.checkupToday, tab = 1, stack = listOf("tests", "test:checkup"))
    @Test fun checkupNext() = paparazzi.both(ChecksSamples.checkupNext, tab = 1, stack = listOf("tests", "test:checkup"))
    @Test fun checkupCompare() = paparazzi.both(ChecksSamples.compare, tab = 1, stack = listOf("tests", "test:checkup", X411.ROUTE + "checks/compare"))
    @Test fun checkupTodayCard() = paparazzi.afterAlone(ChecksSamples.checkupToday, "Today") { CheckupTodayCard(it) }
    // the Heart tests list with its Checks section
    @Test fun testsListWithChecks() = paparazzi.both(ChecksSamples.testsList, tab = 1, stack = listOf("tests"))
}

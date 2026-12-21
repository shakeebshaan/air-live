package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * 4.1 renders of the hub's own parts: Heart tab card #9, the Heart tests list, A20 "is the band smoothing?" (before,
 * running, result, too few readings), L2 Buzz the band too (off, on and buzzed, switched itself off, busy, no library),
 * A16 link health in the Band sheet, and the band buzz licences. Made-up data only.
 */
internal object TL {
    private val day = 86_400_000L
    private val now = Sample.now.toEpochMilli()

    /** A few kept results over the last weeks, so the lists and histories show. */
    val kept = listOf(
        LabResult(now - 20 * day, "lab.repeat", 34.0, "41 values; biggest step 6 bpm; 118 readings"),
        LabResult(now - 9 * day, "lab.repeat", 41.0, "37 values; biggest step 5 bpm; 117 readings"),
        LabResult(now - 2 * day, "lab.repeat", 38.0, "39 values; biggest step 7 bpm; 119 readings"),
        LabResult(now - 6 * day, "lab.breath", 72.0, ""),
        LabResult(now - 3 * day, "lab.standup", 21.0, ""),
        LabResult(now - 1 * day, "lab.walk", 41.2, ""),
    )
    val withKept: UiState = CS.ui.copy(lab = LabUi(results = kept))

    private val smoothTrace = (1..74).map { 64 + it / 9 }
    val smoothRunning: UiState = withKept.copy(lab = LabUi(
        run = SmoothTest(LabEnv()).stats(smoothTrace, 74, rrSeen = true, done = false), running = true, results = kept,
    ))
    val smoothResult: UiState = withKept.copy(lab = LabUi(
        run = SmoothTest(LabEnv()).stats((1..118).map { 64 + it / 9 }, 120, rrSeen = true, done = true), running = false, results = kept,
    ))
    val smoothFew: UiState = withKept.copy(lab = LabUi(
        run = SmoothTest(LabEnv()).stats((1..12).map { 66 }, 120, rrSeen = false, done = true), running = false, results = kept,
    ))

    val buzzOn: UiState = CS.ui.copy(buzz = BuzzUi(on = true, last = "Buzzed", lastOk = true, lastAt = now - 40 * 60_000L))
    val buzzBusy: UiState = CS.ui.copy(buzz = BuzzUi(on = true, busy = true))
    val buzzSkipped: UiState = CS.ui.copy(buzz = BuzzUi(on = true, last = BuzzOutcome.BUSY.words, lastOk = false, lastAt = now - 5 * 60_000L))
    val buzzSelfOff: UiState = CS.ui.copy(buzz = BuzzRules.after(
        BuzzRules.after(BuzzUi(on = true), BuzzOutcome.REFUSED, now - 3 * 3_600_000L), BuzzOutcome.REFUSED, now - 60 * 60_000L,
    ))
    val buzzNoLib: UiState = CS.ui.copy(buzz = BuzzRules.after(BuzzUi(), BuzzOutcome.NO_LIBRARY, now - 60_000L))

    val linkGood: UiState = CS.ui.copy(link = LinkUi(rssi = -62, rssiAt = now, dropsToday = 1, gapsToday = 3, longestGapS = 24, linkedMin = 412))
    val linkFar: UiState = CS.ui.copy(link = LinkUi(rssi = -91, rssiAt = now, dropsToday = 4, gapsToday = 9, longestGapS = 71, linkedMin = 236, far = true))
    val linkDown: UiState = CS.ui.copy(connected = false, bpm = null, link = LinkUi(dropsToday = 2, gapsToday = 1, longestGapS = 13, linkedMin = 95))
}

class ClearLabShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // Heart tab card #9 and the list it opens
    @Test fun heartTabCard() = paparazzi.both(TL.withKept, tab = 1)
    @Test fun testsList() = paparazzi.both(TL.withKept, tab = 1, stack = listOf("tests"))
    @Test fun testsListEmpty() = paparazzi.both(tab = 1, stack = listOf("tests"))

    // A20
    @Test fun smoothBefore() = paparazzi.both(TL.withKept, tab = 4, stack = listOf("settings-data", "test:smooth"))
    @Test fun smoothRunning() = paparazzi.both(TL.smoothRunning, tab = 4, stack = listOf("settings-data", "test:smooth"))
    @Test fun smoothResult() = paparazzi.both(TL.smoothResult, tab = 4, stack = listOf("settings-data", "test:smooth"))
    @Test fun smoothTooFew() = paparazzi.both(TL.smoothFew, tab = 4, stack = listOf("settings-data", "test:smooth"))
    @Test fun smoothNoBand() = paparazzi.both(TL.withKept.copy(connected = false, bpm = null), tab = 4, stack = listOf("settings-data", "test:smooth"))
    @Test fun dataScreenRow() = paparazzi.both(TL.withKept, tab = 4, stack = listOf("settings-data"))

    // L2 on Move reminder
    @Test fun buzzOff() = paparazzi.both(tab = 2, stack = listOf("move"))
    @Test fun buzzOn() = paparazzi.both(TL.buzzOn, tab = 2, stack = listOf("move"))
    @Test fun buzzBusy() = paparazzi.both(TL.buzzBusy, tab = 2, stack = listOf("move"))
    @Test fun buzzSkipped() = paparazzi.both(TL.buzzSkipped, tab = 2, stack = listOf("move"))
    @Test fun buzzSwitchedItselfOff() = paparazzi.both(TL.buzzSelfOff, tab = 2, stack = listOf("move"))
    @Test fun buzzNoLibrary() = paparazzi.both(TL.buzzNoLib, tab = 2, stack = listOf("move"))

    // A16 in the Band sheet
    @Test fun linkHealth() = paparazzi.both(TL.linkGood, sheet = "band")
    @Test fun linkHealthFar() = paparazzi.both(TL.linkFar, sheet = "band")
    @Test fun linkHealthDown() = paparazzi.both(TL.linkDown, sheet = "band")

    // the licences the band buzz ships
    @Test fun licences() = paparazzi.both(tab = 4, stack = listOf("settings-privacy"))
}

/** The same at 2x text: the longest words of the hub's parts. */
class ClearLabLargeTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun testsList() = paparazzi.both(TL.withKept, tab = 1, stack = listOf("tests"))
    @Test fun buzzSwitchedItselfOff() = paparazzi.both(TL.buzzSelfOff, tab = 2, stack = listOf("move"))
    @Test fun linkHealthFar() = paparazzi.both(TL.linkFar, sheet = "band")
}

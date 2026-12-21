package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * 4.14 fork D renders: Settings > Outside the app's Doors for other apps section (all off with the band buzz not checked yet;
 * all on), the read-only door (off, open with nobody yet, with apps asked, allowed and reads), the automation commands (off,
 * on with commands received) and the buzz inbox (greyed: band buzz off; greyed: never buzzed; on with the coach and
 * requests). Made-up apps and values only.
 */
internal object DoorSamples {
    private val now = Sample.now.toEpochMilli()
    private const val MIN = 60_000L
    const val TIMER = "org.example.timer"
    const val BUILD = "org.example.buildwatch"
    const val AUTO = "org.example.automate"
    val labels = mapOf(TIMER to "Kitchen timer", BUILD to "Build watch", AUTO to "Automate it")

    /** The band buzz on and it buzzed this band once (2 hours ago). */
    val proven = BuzzUi(on = true, last = BuzzOutcome.DONE.words, lastOk = true, lastAt = now - 120 * MIN)
    val buzzOnNever = BuzzUi(on = true)

    val reads = listOf(
        DoorLog(now - 50 * MIN, TIMER, "scores", false, DoorRules.NOT_ALLOWED),
        DoorLog(now - 48 * MIN, AUTO, "zones", false, DoorRules.NOT_ALLOWED),
        DoorLog(now - 30 * MIN, TIMER, "scores", true, "5 rows from scores"),
        DoorLog(now - 5 * MIN, TIMER, "scores", true, "5 rows from scores"),
        DoorLog(now - 2 * MIN, BUILD, "write", false, "Refused: the door is read-only"),
    )
    val autos = listOf(
        DoorLog(now - 26 * 60 * MIN, AUTO, AutoCmd.RECORD_START.words, true, "Recording started"),
        DoorLog(now - 25 * 60 * MIN, AUTO, AutoCmd.RECORD_STOP.words, true, "Recording stopped"),
        DoorLog(now - 40 * MIN, AUTO, AutoCmd.SESSION_START.words, true, "Session started: Desk"),
        DoorLog(now - 3 * MIN, "", AutoCmd.SESSION_STOP.words, true, "Session stopped"),
    )
    val buzzes = listOf(
        DoorLog(now - 180 * MIN, BUILD, "build done", false, DoorRules.NOT_ALLOWED),
        DoorLog(now - 90 * MIN, TIMER, "timer done", true, BuzzOutcome.DONE.words),
        DoorLog(now - 89 * MIN, TIMER, "timer done", false, "Not buzzed: within 20 s of the last band buzz"),
        DoorLog(now - 20 * MIN, DoorLogs.COACH, "breath in", true, BuzzOutcome.DONE.words),
        DoorLog(now - 20 * MIN + 30_000, DoorLogs.COACH, "breath in", false, BuzzOutcome.BUSY.words),
    )
    val full = DoorsUi(ready = true, reads = reads, autos = autos, buzzes = buzzes, labels = labels, numbersAt = now - MIN)

    fun ui(vararg p: Pair<String, String>, doors: DoorsUi = DoorsUi(ready = true), buzz: BuzzUi = CS.ui.buzz): UiState =
        CS.ui.copy(buzz = buzz, out = CS.ui.out.copy(prefs = CS.ui.out.prefs + p.toMap(), doors = doors))

    val off: UiState get() = ui()
    val on: UiState get() = ui(
        DoorKeys.Z9 to "1", DoorKeys.Z10 to "1", DoorKeys.Z12 to "1", DoorKeys.Z12_COACH to "1",
        DoorKeys.Z9_ALLOW to DoorRules.item(TIMER, DoorGroup.SCORES), DoorKeys.Z12_ALLOW to TIMER,
        DoorKeys.Z12_PROVEN to (now - 2 * 24 * 60 * MIN).toString(), doors = full, buzz = proven,
    )
    val readEmpty: UiState get() = ui(DoorKeys.Z9 to "1")

    val doors = listOf("settings", "settings-outside", X414.ROUTE + "doors")
    val auto = listOf("settings", "settings-outside", X414.ROUTE + "doors-auto")
    val buzz = listOf("settings", "settings-outside", X414.ROUTE + "doors-buzz")
}

class ClearDoorsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // Settings > Outside the app: the section
    @Test fun sectionAllOff() = paparazzi.afterAlone(DoorSamples.off, "Outside the app") { DoorsSection(it) }
    @Test fun sectionAllOn() = paparazzi.afterAlone(DoorSamples.on, "Outside the app") { DoorsSection(it) }

    // Z9
    @Test fun readDoorOff() = paparazzi.both(DoorSamples.off, stack = DoorSamples.doors)
    @Test fun readDoorOpenNobodyYet() = paparazzi.both(DoorSamples.readEmpty, stack = DoorSamples.doors)
    @Test fun readDoorAskedAllowedAndReads() = paparazzi.both(DoorSamples.on, stack = DoorSamples.doors)

    // Z10
    @Test fun autoOff() = paparazzi.both(DoorSamples.off, stack = DoorSamples.auto)
    @Test fun autoOnWithCommands() = paparazzi.both(DoorSamples.on, stack = DoorSamples.auto)

    // Z12
    @Test fun buzzGreyedBandBuzzOff() = paparazzi.both(DoorSamples.off, stack = DoorSamples.buzz)
    @Test fun buzzGreyedNeverBuzzed() = paparazzi.both(DoorSamples.ui(buzz = DoorSamples.buzzOnNever), stack = DoorSamples.buzz)
    @Test fun buzzOnWithCoachAndRequests() = paparazzi.both(DoorSamples.on, stack = DoorSamples.buzz)
}

package app.small.airlive

import java.time.LocalDate

import java.util.Locale
import kotlin.math.max

/** rssi 0 = not seen in this scan (listed from the phone's paired or connected devices). */
data class Found(val name: String, val address: String, val rssi: Int, val heartRate: Boolean, val paired: Boolean = false)

data class UiState(
    val status: String = "Finding your Air. Keep Share heart rate on in Google Health > Fitbit Air.",
    val scanning: Boolean = false,
    val found: List<Found> = emptyList(),
    val device: String? = null,
    val connected: Boolean = false,
    val bpm: Int? = null,
    val contact: Boolean? = null,
    val energyKj: Int? = null,
    val rrMs: Int? = null,
    val hrHistory: List<Int> = emptyList(),
    val hrPackets: Int = 0,
    /** 6.0 C-68: seconds since the band link came up (0 when not linked): the first beat can take the engine's 12 s. */
    val linkS: Int = 0,
    val hrStaleS: Int = 0,
    /** 6.0 C-52: the band's newest real reading (never a simulated one) and its wall-clock time, kept when the link drops. */
    val lastHr: Int? = null,
    val lastHrAt: Long? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Float? = null,
    val speedMps: Float? = null,
    val fixAgeS: Int? = null,
    val locationSource: String? = null,
    val band: List<BandService> = emptyList(),
    val batteryPct: Int? = null,
    val rsc: Gatt.Rsc? = null,
    val hc: HcState = HcState.UNKNOWN,
    val history: BandDay? = null,
    val hcError: String? = null,
    /** 6.0 C-53 (b): the types the last Health Connect read could not read (their numbers older or missing), null = all read. */
    val hcPartial: HcPartial? = null,
    val recording: Boolean = false,
    val rows: Int = 0,
    val logName: String? = null,
    /** 2.0: buzz and thump on each beat. */
    val feel: Boolean = false,
    // 3.0 "Motion + Map": kept in the app's private storage only, never uploaded
    val altM: Double? = null,
    /** A1: the wearer's age and a typed resting heart rate (used when the band has none); asked once. */
    val age: Int? = null,
    val restTyped: Int? = null,
    val zonesAsked: Boolean = false,
    /** A1: seconds in each zone (0 = below zone 1) since [sessionFrom] (the last Record, or since the app started). */
    val zoneSecs: List<Int> = List(6) { 0 },
    val sessionFrom: Long? = null,
    /** A2: a recovery test running now, and the results kept on the phone. */
    val recov: RecoveryView? = null,
    val recoveries: List<RecoveryResult> = emptyList(),
    /** D1-D4: the track on the MAP page (live while recording, else a saved one) and its numbers. */
    val track: List<Pt> = emptyList(),
    val trackStats: TrackStats? = null,
    val trackStart: Long? = null,
    val recordS: Long = 0,
    val sessions: List<SessionMeta> = emptyList(),
    val shownSession: Long? = null,
    /** D10: the phone's track for each band workout (key: the workout's start, epoch ms). */
    val workoutTracks: Map<Long, List<Pt>> = emptyMap(),
    val noMap: Boolean = false,
    /** H1: why recording with the screen off is not available (null = it is). */
    val screenOff: String? = null,
    /** C1-C4: the phone's motion, steps and what the wearer is doing. */
    val motionHz: Int? = null,
    val hasGyro: Boolean = true,
    val spm: Int? = null,
    val spmHistory: List<Int> = emptyList(),
    val phoneGap: PhoneGap? = null,
    /** 5.1.2 A: the last 14 days' steps, band then phone (StepsMerge; empty until the engine has made them). */
    val phoneDays: Map<java.time.LocalDate, DaySteps> = emptyMap(),
    val stepsAllowed: Boolean = true,
    val hasStepSensor: Boolean = true,
    val marks: List<DoingMark> = emptyList(),
    val doingSrc: Char? = null,
    val doingNote: String? = null,
    // 3.1 Insights: worked out on the phone from the band's days and the app's own day history
    val ins: Ins? = null,
    /** Round 4 P-65: the stored back-dated sleep scores by night (ScoreHistory), for the score's usual range on SLEEP. */
    val sleepScores: Map<java.time.LocalDate, Double> = emptyMap(),
    /** 4.15.1: why the last work-out of the insights failed (InsErr.of), null when it worked. */
    val insErr: String? = null,
    /** F3: the sleep the wearer needs a night, in minutes (8 h until changed on the SLEEP DEBT card). */
    val sleepNeed: Int = 480,
    /** 6.0 row 3 (C-60): false while [sleepNeed] is the 8 h default (the screens say "default, set yours"). */
    val sleepNeedSet: Boolean = false,
    /** F23 / F35: null = this phone cannot give older days; false = Health Connect's history permission can be asked. */
    val historyPerm: Boolean? = null,
    /** A15: the day the app was installed (the heartbeat odometer counts from it). */
    val installedAt: LocalDate? = null,
    // 3.2 "Fat loss + places + phone": kept in the app's private storage only, never uploaded
    val burn: BurnUi = BurnUi(),
    val trail: TrailUi = TrailUi(),
    val phone: PhoneUi = PhoneUi(),
    // 3.4: the history, the past day and the frame meter
    val hist: HistUi = HistUi(),
    /** A page to show now (a notification opened the app on it): the page and a counter so the same page can be asked twice. */
    val goPage: Int? = null,
    val goNonce: Int = 0,
    /** 4.3: a tab and a screen id to show now (a shortcut, the tile, a widget, a tag, a 4.3 notification); id null = the tab itself. */
    val goScreen: Pair<Int, String?>? = null,
    // 4.0: the permission state (Setup, Turn on, Settings > Permissions) and Settings (appearance, sounds)
    val setup: SetupUi = SetupUi(),
    val settings: AppSettings = AppSettings(),
    // 4.1: the heart tests (Lab.kt): the running test, kept results, the tests' small settings
    val lab: LabUi = LabUi(),
    /** A21: the real maximum the zones use (null = 220 − age), set only while its switch is on. */
    val realMax: Int? = null,
    /** 4.11 O10: the threshold heart rate the zones use (null = from the maximum), set only while its setting picks one. */
    val threshold: Int? = null,
    /** L2 band buzz and A16 link health (LabBand.kt). */
    val buzz: BuzzUi = BuzzUi(),
    val link: LinkUi = LinkUi(),
    // 4.1a: the all-day heart graph (HeartDay.kt): today merged minute by minute from the band's live readings and
    // Health Connect, the last 3 minutes a second at a time (0 = no reading), the band's newest resting heart rate with
    // its day (last 30 days), and a stamp that moves when today's merged minutes change
    val heartToday: HeartDay? = null,
    val live3: IntArray? = null,
    val restLatest: Pair<Int, LocalDate>? = null,
    val heartStamp: Long = 0L,
    /** 4.2c: bumped when a note on the heart graph is added or removed (the graph reloads). */
    val notesStamp: Long = 0L,
    // 4.1b: AI insights from Groq (off by default; the key is never in the state, only its last 4 characters)
    val ai: AiUi = AiUi(),
    // 4.2: the last zone or win moment (G12, G13), shown for a moment by MomentsLayer while Zone and win moments is on
    val moment: Moment? = null,
    // 4.3: everything outside the app's screen (Outside.kt): the switches and each part's live state
    val out: OutUi = OutUi(),
) {
    /** A1: zones once the wearer's age and a resting heart rate (the band's today, else its newest of 30 days, else typed) are known. */
    val zones: Zones? get() = Zones.of(age, history?.restingHr ?: restLatest?.first ?: restTyped, realMax, threshold)
    val doing: Doing? get() = marks.lastOrNull()?.what
}

/** A2: a recovery test in progress: seconds since the effort ended, the peak, how far it has fallen now and at 60 s. */
data class RecoveryView(val secs: Int, val peak: Int, val dropNow: Int?, val drop60: Int?, val auto: Boolean)

interface Actions {
    fun scan()
    fun connect(f: Found)
    fun disconnect()
    fun toggleRecord()
    fun share()
    fun openMap()
    fun allowHistory()
    fun refreshHistory()
    fun toggleFeel() {}
    // 3.0
    fun setZones(age: Int?, rest: Int?) {}
    fun recoveryTest() {}
    fun pickSession(start: Long?) {}
    /** MAP-17: share a saved recording as a GPX file (long-press its tablet). */
    fun shareSession(start: Long) {}
    fun toggleMap() {}
    fun allowMotion() {}
    fun onPage(page: Int) {}
    // 3.1
    fun setSleepNeed(min: Int) {}
    fun allowOlder() {}
    // 3.2
    fun burn(c: BurnCmd) {}
    fun trail(c: TrailCmd) {}
    fun phone(c: PhoneCmd) {}
    // 3.3: the gallery's own sounds (stone page turn, valve click); they play only while the sound is on (Feel it)
    fun uiSound(kind: UiSound) {}
    // 3.4: the history (open a history view, go back to a day, the read-back, storage, the frame meter)
    fun hist(c: HistCmd) {}
    // 3.4b: an object that names another page (a number on the bench opens DAY) turns the drum to it
    fun goTo(page: Int) {}
    // 4.0: Setup and permissions (Setup.kt), Settings > Appearance and Sounds
    fun setup(c: SetupCmd) {}
    fun setting(c: SettingCmd) {}
    /** Heart now opened (true) or left: the heartbeat sound plays only while it is on screen. */
    fun heartNow(open: Boolean) {}
    /** 4.0: the screen on show (a tab name or an IA.md screen id). */
    fun onScreen(name: String) {}
    // 4.1: the heart tests, the band buzz (L2)
    fun lab(c: LabCmd) {}
    fun buzz(c: BuzzCmd) {}
    // 4.1b: AI insights and Ask your data
    fun ai(c: AiCmd) {}
    // 4.2c: notes on the heart graph; share a picture or a table through the Android share sheet (nothing uploaded)
    fun note(c: NoteCmd) {}
    fun shareFile(name: String, mime: String, bytes: ByteArray) {}
    // 4.3: outside the app (widgets, tile, wallpaper, notifications, TV page, devices, export ...): Outside.kt
    fun out(c: OutCmd) {}
}

/** 3.4b adds the objects' own sounds: a drip, a glug, a coin's chink, a ceramic clack, a wire's creak, the chime. */
/** 4.0: the sounds the screens may play (Settings > Sounds, off by default): the rep tick and the chime. */
enum class UiSound { TICK, CHIME }

enum class HcState { UNKNOWN, MISSING, UPDATE, ASK, READING, READY, ERROR }


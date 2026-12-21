package app.small.airlive

import android.content.Context
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/*
 * Air Live 4.1 "Heart tests": the one place every test runs through. A test ([LabTest]) gets the band's beats, the
 * phone's sensors, GPS fixes, phone steps and a once-a-second tick while it runs. [Lab] runs one test at a time, puts
 * its state on screen ([LabUi.run]), keeps a screen-off test alive through the record service's notification, and files
 * each result in lab.csv (app-private storage, no backup, never uploaded). Every kept number has a history
 * ([Metrics.lab]: the number history view). Watchers ([LabWatch]) listen whenever the band is linked (A5 time to calm).
 * Every heart value comes from the band; what a test works out is labelled as worked out on this phone.
 */

// ---------------------------------------------------------------- what a test is

/** A GPS fix as a test sees it. */
data class LabFix(val t: Long, val lat: Double, val lon: Double, val accM: Float?, val speedMps: Float?, val altM: Double?)

/** One kept result: [key] is a [Metrics.lab] key ("lab.jump"); [extra] is the test's own small detail (no commas). */
data class LabResult(val t: Long, val key: String, val value: Double, val extra: String = "") {
    fun line() = "$t,$key,$value,${extra.replace(',', ';').replace('\n', ' ')}"

    companion object {
        fun parse(l: String): LabResult? {
            val p = l.trim().split(',', limit = 4)
            if (p.size < 3) return null
            val t = p[0].toLongOrNull() ?: return null
            val v = p[2].toDoubleOrNull() ?: return null
            if (v.isNaN() || v.isInfinite()) return null
            return LabResult(t, p[1], v, p.getOrNull(3).orEmpty())
        }
    }
}

/** The state a test's screen draws (each test has its own class). */
interface LabRun {
    val kind: String
}

/** What a test may use. Built by [Lab] on the phone; unit tests build it with made-up values. */
class LabEnv(
    /** The app's state now (zones, age, the band's history, settings). */
    val ui: () -> UiState = { UiState() },
    val now: () -> Long = { System.currentTimeMillis() },
    /** The phone's own text-to-speech (A9's voice calls); nothing when the phone has no voice. */
    val say: (String) -> Unit = {},
    /** The phone's vibration (only with Settings > Vibrate on). */
    val buzz: (LongArray) -> Unit = {},
    /** The rep tick / chime (only with Settings > Sounds on). */
    val sound: (UiSound) -> Unit = {},
    /** Every kept result, oldest first. */
    val results: () -> List<LabResult> = { emptyList() },
    /** Keep a result now (watchers; a test's results are kept when it ends). */
    val keep: (LabResult) -> Unit = {},
    /** A test's own small settings (targets, tags), kept on the phone. */
    val pref: (String) -> String? = { null },
    val setPref: (String, String?) -> Unit = { _, _ -> },
)

/**
 * A test while it runs. [Lab] calls [start] once, then feeds it until [done]; [results] are kept then. All calls come
 * on the main thread. Sensor events arrive at [rateUs] for the types in [sensors] (missing sensors are skipped: check
 * [LabSensors.has] on the screen first).
 */
interface LabTest {
    val kind: String
    val sensors: IntArray get() = IntArray(0)
    val rateUs: Int get() = 20_000
    /** GPS on while it runs. */
    val needsFix: Boolean get() = false
    /** Runs with the screen off: the band link and the process stay up behind a notification with a Stop button. */
    val keepAlive: Boolean get() = false
    val done: Boolean
    fun start(t: Long) {}
    fun onBpm(t: Long, bpm: Int, rr: List<Int>) {}
    fun onSensor(type: Int, tNs: Long, v: FloatArray) {}
    fun onFix(f: LabFix) {}
    fun onStep(t: Long) {}
    fun onTick(t: Long) {}
    /** 4.11 I3: each packet from a paired external heart strap (standard Heart Rate service) while one is linked: its bpm
     *  and the true beat-to-beat gaps it carried (ms). The band's packets still come through [onBpm]. */
    fun onStrap(t: Long, bpm: Int, rr: List<Int>) {}
    /** A test's own button ("stand", "lap", "next"). */
    fun act(what: String) {}
    /** Stop pressed: end now (the test decides whether what it has is worth keeping). */
    fun stop(t: Long) {}
    fun view(): LabRun
    fun results(): List<LabResult> = emptyList()
}

/** Listens whenever the band is linked (A5 finds spikes by itself and keeps each settle time through [LabEnv.keep]). */
interface LabWatch {
    fun onBpm(t: Long, bpm: Int, rr: List<Int>) {}
    fun onTick(t: Long) {}
}

// ---------------------------------------------------------------- what the screens see

data class LabUi(
    /** The test on screen: running, or just finished (its result shown until closed). */
    val run: LabRun? = null,
    val running: Boolean = false,
    /** Results kept this session of the screen (shown under the finished test). */
    val justKept: List<LabResult> = emptyList(),
    /** Every kept result, oldest first. */
    val results: List<LabResult> = emptyList(),
    /** Small kept settings of the tests (targets, tags, A21's switch). */
    val prefs: Map<String, String> = emptyMap(),
    /** This phone's sensor types (C14, and the "this phone has no ..." notes). Empty in renders = all assumed present. */
    val sensorTypes: Set<Int> = emptySet(),
    /** A test refused to start (no band, no sensor): the words to show. */
    val refused: String? = null,
    /** Round 6 C-148: the test [refused] is about: its words show on that test's screen only, never the next one's. */
    val refusedKind: String? = null,
    /** Round 6 C-148: false once the phone's speech engine failed to start or has no voice for its language (voice calls go silent: the test screen says so). */
    val voiceOk: Boolean = true,
) {
    /** The words under the test's Start: its refusal, else (round 7 C-148) the run Android ended with the app (LabLive.note). */
    fun refusal(kind: String): String? = refused?.takeIf { refusedKind == kind } ?: LabLive.note(results, kind)
    fun last(key: String): LabResult? = results.lastOrNull { it.key == key }
    fun of(key: String): List<LabResult> = results.filter { it.key == key }
}

sealed interface LabCmd {
    /** Start a test ([LabKinds] id); [arg] = its option (a tag, a target pair). */
    data class Start(val kind: String, val arg: String = "") : LabCmd
    data class Act(val what: String) : LabCmd
    data object Stop : LabCmd
    /** Leave the finished test's result. */
    data object Close : LabCmd
    data class Delete(val t: Long, val key: String) : LabCmd
    data class Pref(val key: String, val value: String?) : LabCmd
    /** Keep a result worked out on a screen (A14 drift of a recorded workout, A21): one per (t, key), a new value replaces it. */
    data class Keep(val r: LabResult) : LabCmd
}

/** One entry of the Heart tests list (IA.md `tests`) or a test reached from another screen. */
data class LabKind(val id: String, val idea: String, val name: String, val what: String, val takes: String, val key: String?)

object LabKinds {
    /** IA.md `tests` > Tests, in its order. */
    val tests = listOf(
        LabKind("breathe", "A3", "Breathing coach", "Breathe with the pace; see how your heart rises and falls with each breath", "2 minutes · band", "lab.breath"),
        LabKind("standup", "A4", "Stand-up test", "Lie still, then stand: how far your heart jumps", "3 minutes · band", "lab.standup"),
        LabKind("calm", "A5", "Time to calm", "How long your heart takes to settle after a spike while you sit", "found by itself · band", "lab.calm"),
        LabKind("intervals", "A9", "Interval trainer", "Work until your heart reaches a number, rest until it falls to another", "as long as you like · band", "lab.intervals"),
        LabKind("session", "A10", "Session", "Tag anything (a cold shower, a talk, a game) and see your heart before, during and after", "as long as you like · band", null),
        LabKind("walk", "A11", "Fitness walk test", "Walk 1.6 km as fast as you can; a VO2 max estimate beside the band's", "about 15 minutes · band + GPS", "lab.walk"),
        LabKind("pattern", "A13", "Heart pattern", "Each second against the next, as dots", "1 minute or more · band", null),
        LabKind("warmup", "A18", "Warm-up and cool-down", "When your heart reaches working level, and when it is back near resting", "your workout · band", "lab.warmup"),
        LabKind("realmax", "A21", "Your real maximum", "The highest heart rate you held for 10 seconds in 90 days, for your zones", "worked out · band", "lab.realMax"),
        LabKind("steady", "C9", "Steady hand", "Hold the phone still for 15 seconds", "15 seconds · phone", "lab.steady"),
        LabKind("balance", "C10", "Balance", "Stand on one leg, phone at your chest, for 30 seconds", "30 seconds · phone", "lab.balance"),
        LabKind("jump", "C11", "Jump height", "Jump with the phone in your pocket", "a few seconds · phone", "lab.jump"),
        // 4.4
        LabKind("steptest", "C17", "3-minute step test", "Step up and down to a beat for 3 minutes, then sit: your heart rate in the next minute is the score", "4 minutes · band + a step", "lab.stepTest"),
        LabKind("flip", "C21", "Flip to start", "Lay the phone face down to start breathing or a quiet sit; lift it to end. The screen stays dark", "as long as you like · phone, band if linked", "lab.flip"),
    )

    /** 4.4: IA.md `tests` > Games, in its order (each opens its own screen, with its personal best and history); 4.14b adds the
     *  session games X3-X7 after K6 (Arcade.kt). */
    val games: List<LabKind> get() = GAMES_44 + ArcadeTests.KINDS
    private val GAMES_44 = listOf(
        LabKind("zonekeep", "K1", "Zone keeper", "Hold your heart inside a band for 5 minutes; every steady second counts", "5 minutes · band", "lab.zoneKeep"),
        LabKind("pursuer", "K2", "The pursuer", "A marker closes in while you are under your target pace or cadence, and drops back when you are over it", "as long as you like · phone + GPS", "lab.pursuer"),
        LabKind("reaction", "K4", "Reaction test", "One minute of tapping when the screen changes, set against last night's sleep and this morning's heart", "1 minute · phone", "lab.reaction"),
        LabKind("surfer", "K6", "Pulse surfer", "Your live heart rate draws the line; slow breathing smooths it. The smoothest run is kept", "2 minutes · band", "lab.surfer"),
    )

    /** Tests reached from other screens (Last night, Band and data). */
    val more = listOf(
        LabKind("asleep", "A19", "Fall-asleep timer", "How long your heart takes to settle to a sleeping level in bed", "until it settles · band", "lab.asleep"),
        LabKind("smooth", "A20", "Is the band smoothing?", "How the band's heart rate steps: distinct values, biggest jump, repeats", "2 minutes · band", "lab.repeat"),
        LabKind("gait", "C8", "Walk quality", "How even your steps are, and how alike left and right", "1 minute of walking · phone in a pocket", "lab.gait"),
        // 4.9 P15 (Last night)
        LabKind("winddown", "P15", "Wind-down exercises", "A word shuffle, a body scan or 4-7-8 breathing in bed, ending by itself when your heart settles", "until it settles · band", WindDown.KEY),
    )
    /** 4.11 "Heart checks" (Heart tests > Checks): O1, O6, O8, O9, U8 (Checks.kt), O10, O17, Y7 (Effort.kt), O7 (Strap.kt). */
    val checks: List<LabKind> get() = (ChecksTests.KINDS + EffortTests.KINDS + StrapTests.KINDS)
        .sortedBy { k -> CHECK_ORDER.indexOf(k.id).let { if (it < 0) CHECK_ORDER.size else it } }
    private val CHECK_ORDER = listOf("morning", "downshift", "pace", "breathout", "chestbreath", "threshold", "standday", "checkup", "addsession")
    /** 4.12 "Strength and movement" (Heart tests > Strength and movement): Q3 benchmarks (Strength.kt), Q6 angles, Q7 stair
     *  power, S7 walk-to-run sessions (Measure.kt). */
    val strength: List<LabKind> get() = StrengthTests.KINDS + MeasureTests.KINDS
    val all: List<LabKind> get() = tests + games + more + checks + strength
    fun of(id: String): LabKind? = all.firstOrNull { it.id == id }
}

/** The kept numbers of the tests, each with a history (the number history view, `number:<key>`). */
object LabMetrics {
    val all: List<SeriesDef> = listOf(
        SeriesDef("lab.breath", "Breathing sync", "", Fam.BODY, true, "how closely your heart rate rose and fell with the breathing pace in the breathing coach (0 to 100), the day's last try", lab = true),
        SeriesDef("lab.standup", "Stand-up rise", "bpm", Fam.BODY, false, "the highest heart rate in the 30 s after you stood, minus the average of the last 60 s lying still", lab = true),
        SeriesDef("lab.calm", "Time to calm", "s", Fam.BODY, false, "the day's average of the seconds your heart took to settle after each spike while you sat", lab = true),
        SeriesDef("lab.intervals", "Interval recovery", "s", Fam.BODY, false, "the average seconds per round to fall from the work number to the rest number", lab = true),
        SeriesDef("lab.walk", "Walk test VO2 max", "ml/kg/min", Fam.BODY, true, "the Rockport 1-mile walk test formula from your time, your heart rate at the end, age, sex and weight", 1, lab = true),
        SeriesDef("lab.warmup", "Warm-up time", "s", Fam.BODY, null, "seconds from the start until your heart reached working level", lab = true),
        SeriesDef("lab.cooldown", "Cool-down time", "s", Fam.BODY, false, "seconds from the stop until your heart was back within 10 bpm of resting", lab = true),
        SeriesDef("lab.asleep", "Heart settled in bed", "min", Fam.SLEEP, false, "minutes from lying down until your heart settled to a sleeping level", lab = true),
        SeriesDef("lab.repeat", "Repeated readings", "%", Fam.BODY, null, "how often the band sent the same value twice in a row during the smoothing test", lab = true),
        SeriesDef("lab.realMax", "Your real maximum", "bpm", Fam.BODY, null, "the highest heart rate held for 10 s in the 90 days before", lab = true),
        SeriesDef("lab.steady", "Steady hand", "", Fam.MOVE, true, "a score from how little the phone shook in 15 s (100 = no shake the sensor can feel)", lab = true),
        SeriesDef("lab.balance", "Balance", "", Fam.MOVE, true, "a score from how far the phone swayed in 30 s on one leg (100 = no sway the sensor can feel)", lab = true),
        SeriesDef("lab.jump", "Jump height", "cm", Fam.MOVE, true, "g × t² ÷ 8, with t your time in the air from the phone's accelerometer", lab = true),
        SeriesDef("lab.drift", "Heart drift", "%", Fam.BODY, false, "how much your heart rate per metre rose from the first half of a steady workout to the second", 1, lab = true),
        SeriesDef("lab.gait", "Step evenness", "%", Fam.MOVE, true, "how alike your steps were in a minute of walking with the phone in a pocket", lab = true),
        // 4.9 P15
        SeriesDef(WindDown.KEY, "Wind-down to settle", "min", Fam.SLEEP, false, "minutes from the start of a wind-down exercise until your heart settled to a sleeping level", lab = true),
    ) + GameMetrics.all + SenseMetrics.all + ChecksMetrics.all + EffortMetrics.all + StrapMetrics.all + StrengthMetrics.all + TrainingMetrics.all + MeasureMetrics.all + ArcadeMetrics.all
    val byKey = all.associateBy { it.key }

    /** Day -> key -> the day's value: the last result of the day, or the day's average for [AVERAGED] keys. */
    fun byDay(results: List<LabResult>, zone: ZoneId): Map<LocalDate, Map<String, Double>> {
        val out = HashMap<LocalDate, HashMap<String, Double>>()
        val grouped = results.filter { it.key in byKey }.groupBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() to it.key }
        val avg = AVERAGED
        val high = BEST_HIGH
        val low = BEST_LOW
        for ((k, rs) in grouped) {
            val v = when (k.second) {
                in avg -> rs.map { it.value }.average()
                in high -> rs.maxOf { it.value }
                in low -> rs.minOf { it.value }
                else -> rs.maxBy { it.t }.value
            }
            out.getOrPut(k.first) { HashMap() }[k.second] = v
        }
        return out
    }

    /** The day's value of these keys is the day's average; of [BEST_HIGH] its highest, of [BEST_LOW] its lowest (4.11). */
    private val AVERAGED: Set<String> get() = setOf("lab.calm") + ChecksMetrics.AVG + EffortMetrics.AVG + StrapMetrics.AVG +
        StrengthMetrics.AVG + TrainingMetrics.AVG + MeasureMetrics.AVG + ArcadeMetrics.AVG
    private val BEST_HIGH: Set<String> get() = ChecksMetrics.BEST_HIGH + EffortMetrics.BEST_HIGH + StrapMetrics.BEST_HIGH +
        StrengthMetrics.BEST_HIGH + TrainingMetrics.BEST_HIGH + MeasureMetrics.BEST_HIGH + ArcadeMetrics.BEST_HIGH
    private val BEST_LOW: Set<String> get() = ChecksMetrics.BEST_LOW + EffortMetrics.BEST_LOW + StrapMetrics.BEST_LOW +
        StrengthMetrics.BEST_LOW + TrainingMetrics.BEST_LOW + MeasureMetrics.BEST_LOW + ArcadeMetrics.BEST_LOW
}

/**
 * Round 7 C-148: the screen-off test running now, as kept on the phone (filesDir/[FILE]): which test, its option, its
 * start, its step (the session's part, the interval round, the warm-up phase, the walk-to-run block) and when it was last
 * seen running. Written at the start, at each new step and at most once a minute between (inside the test's own 1 s
 * ticker: no timer of its own, nothing while no test runs); deleted when the test ends. Android ending the process
 * mid-test (out of memory, a phone maker's task killer) used to leave nothing: the next start finds the file and keeps a
 * "stopped (Air Live was closed)" record ([KEY], lab.csv) that the test's screen shows under its Start.
 */
data class LabLive(val kind: String, val arg: String, val start: Long, val step: String, val seen: Long) {
    fun line(): String = listOf("1", kind, start, seen, clean(step), clean(arg)).joinToString("|")

    companion object {
        const val FILE = "lab-running.txt"
        /** The record's key in lab.csv (not a number: no chart, no best, no history of its own). */
        const val KEY = "lab.closed"
        /** The last-seen time is written at most this often between steps. */
        const val SEEN_MS = 60_000L

        private fun clean(s: String) = s.replace('|', ' ').replace('\n', ' ').replace('\r', ' ')

        fun parse(l: String?): LabLive? {
            val p = l?.trim()?.split('|', limit = 6)?.takeIf { it.size == 6 && it[0] == "1" } ?: return null
            val start = p[2].toLongOrNull() ?: return null
            val seen = p[3].toLongOrNull() ?: return null
            if (p[1].isBlank()) return null
            return LabLive(p[1], p[5], start, p[4], maxOf(seen, start))
        }

        /** The step a kill would lose, in words, from the test's view ("" for a test with no steps). */
        fun stepOf(r: LabRun?): String = when (r) {
            is SessionRun -> if (r.phase == 0) "during the session" else "in the after part"
            is IntervalRun -> "at round ${r.round}"
            is WarmRun -> when (r.phase) { WarmPhase.WARMING -> "warming up"; WarmPhase.WORKING -> "at working level"; WarmPhase.COOLING -> "cooling down" }
            is WalkRunRun -> "week ${r.week} session ${r.n}, block ${minOf(r.index + 1, r.blocks.size)} of ${r.blocks.size}"
            else -> ""
        }

        /** Write the file now: the first time, a new step, or a minute since the last write. */
        fun due(old: LabLive?, step: String, now: Long): Boolean = old == null || old.step != step || now - old.seen >= SEEN_MS

        /** The record kept at the next start: at the test's start, the whole minutes it was seen running (worked out from
         *  its start and the last time the file was written, so it ran at least that long), "kind;step;option". */
        fun record(l: LabLive): LabResult =
            LabResult(l.start, KEY, ((l.seen - l.start) / 60_000L).toDouble(), "${l.kind};${l.step.replace(';', ' ')};${l.arg}")

        /** "Interval trainer started Tue 10:05 and stopped (Air Live was closed) after at least 12 min, at round 3. Nothing
         *  from it was kept." for [r] (a [KEY] record); null for another record. */
        fun words(r: LabResult, zone: ZoneId = ZoneId.systemDefault()): String? {
            if (r.key != KEY) return null
            val p = r.extra.split(';', limit = 3)
            val kind = p.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
            val step = p.getOrNull(1).orEmpty().trim()
            val tag = SessionTest.clean(p.getOrNull(2).orEmpty()).takeIf { kind == "session" && it.isNotEmpty() }
            val name = (LabKinds.of(kind)?.name ?: kind) + (tag?.let { " ($it)" } ?: "")
            val at = Instant.ofEpochMilli(r.t).atZone(zone)
            val min = r.value.toInt().coerceAtLeast(0)
            return "$name started ${Fmt.weekday(at.toLocalDate())} ${Fmt.clock(at.toLocalTime())} and stopped (Air Live was closed) after " +
                (if (min < 1) "under a minute" else "at least ${Fmt.dur(min)}") + (if (step.isNotEmpty()) ", $step" else "") + ". Nothing from it was kept."
        }

        /** The newest such record for [kind] while no result of that test came after it (then the note has done its job). */
        fun note(results: List<LabResult>, kind: String, zone: ZoneId = ZoneId.systemDefault()): String? {
            val r = results.lastOrNull { it.key == KEY && it.extra.substringBefore(';') == kind } ?: return null
            val keys = setOfNotNull(LabKinds.of(kind)?.key, if (kind == "session") SessionTest.KEY else null)
            if (results.any { it.key in keys && it.t > r.t }) return null
            return words(r, zone)
        }

        /** The walk-to-run session Android ended, as a stopped session of [plan] (the plan does not move, as for Stop). */
        fun walkSession(l: LabLive, plan: WalkPlan): WalkSession {
            val total = WalkToRun.total(WalkToRun.week(plan.nextWeek))
            val secs = ((l.seen - l.start) / 1000L).toInt().coerceIn(0, total)
            return WalkSession(l.start, plan.nextWeek, plan.nextN, secs, WalkVerdict.STOPPED, emptyList(), null, null, plan.week, plan.done)
        }
    }
}

/** Round 6 C-148: the lab's voice works only when the engine started and has the phone's language (setLanguage >= 0). */
object LabVoice {
    fun ok(started: Boolean, langResult: Int): Boolean = started && langResult >= 0
}

// ---------------------------------------------------------------- the hub

object Lab {
    private val main = Handler(Looper.getMainLooper())
    private var ctx: Context? = null
    private var prefs: SharedPreferences? = null
    private var file: File? = null
    private var ui0: () -> UiState = { UiState() }
    private var onChange: (LabUi) -> Unit = {}
    /** Asks the record service to hold the process and the band link for a screen-off test (true) or let go. */
    private var hold: (Boolean, String) -> Unit = { _, _ -> }
    private var publish: LabUi = LabUi()
    private var test: LabTest? = null
    private var watches: List<LabWatch> = emptyList()
    private var sensorsOn = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastPush = 0L
    /** Round 7 C-148: the running screen-off test as last written to [LabLive.FILE]; a walk-to-run Android ended, for its plan. */
    private var liveFile: File? = null
    private var live: LabLive? = null
    private var closedWalk: LabLive? = null

    val ui: LabUi get() = publish
    val keepAlive: Boolean get() = test?.let { !it.done && it.keepAlive } == true
    val needsFix: Boolean get() = test?.let { !it.done && it.needsFix } == true
    val running: Boolean get() = test?.let { !it.done } == true
    val holdName: String get() = test?.let { LabKinds.of(it.kind)?.name } ?: "Test"

    fun init(app: Context, ui: () -> UiState, hold: (Boolean, String) -> Unit, onChange: (LabUi) -> Unit) {
        if (ctx != null) return
        ctx = app
        ui0 = ui
        this.hold = hold
        this.onChange = onChange
        prefs = app.getSharedPreferences("lab", Context.MODE_PRIVATE)
        file = File(app.filesDir, "lab.csv")
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val types = sm?.getSensorList(Sensor.TYPE_ALL)?.map { it.type }?.toSet().orEmpty()
        var kept = try { file?.takeIf { it.exists() }?.zLines()?.mapNotNull(LabResult::parse).orEmpty() } catch (_: Exception) { emptyList() }
        // round 7 C-148: a screen-off test was running when Android ended the process: keep its "stopped (Air Live was
        // closed)" record (once: the file goes), and a walk-to-run session goes in its plan as stopped
        val lf = File(app.filesDir, LabLive.FILE)
        liveFile = lf
        val closed = try { lf.takeIf { it.exists() }?.let { LabLive.parse(it.zText()) } } catch (_: Exception) { null }
        try { lf.delete() } catch (_: Exception) {}
        if (closed != null) {
            val r = LabLive.record(closed)
            if (kept.none { it.t == r.t && it.key == r.key }) {
                kept = kept + r
                try { file?.zAppend(r.line() + "\n") } catch (_: Exception) {}
            }
            if (closed.kind == "walkrun") closedWalk = closed
        }
        val p = prefs?.all?.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }?.toMap().orEmpty()
        watches = LabWatches.create(env())
        set(publish.copy(results = kept.sortedBy { it.t }, prefs = p, sensorTypes = types))
    }

    /** Round 7 C-148: write the running screen-off test's state when its step changed or a minute passed (see [LabLive]). */
    private fun keepLive(t: LabTest, now: Long) {
        val old = live ?: return
        val step = LabLive.stepOf(publish.run?.takeIf { it.kind == t.kind })
        if (!LabLive.due(old, step, now)) return
        val l = old.copy(step = step, seen = now)
        live = l
        try { liveFile?.zWrite(l.line()) } catch (_: Exception) {}
    }

    /** Round 7 C-148: the test ended (or never started): nothing is running any more. */
    private fun clearLive() {
        if (live == null) return
        live = null
        try { liveFile?.delete() } catch (_: Exception) {}
    }

    fun env() = LabEnv(
        ui = ui0,
        now = { System.currentTimeMillis() },
        say = ::say,
        buzz = { p -> if (ui0().settings.haptics) ctx?.let { Buzz.play(it, p) } },
        sound = { k -> LabSounds.play(k) },
        results = { publish.results },
        keep = { r -> keep(listOf(r)) },
        pref = { k -> publish.prefs[k] },
        setPref = { k, v -> setPref(k, v) },
    )

    fun cmd(c: LabCmd) { main.post { run(c) } }

    private fun run(c: LabCmd) {
        when (c) {
            is LabCmd.Start -> start(c.kind, c.arg)
            is LabCmd.Act -> test?.let { it.act(c.what); push(true) }
            LabCmd.Stop -> test?.let { it.stop(System.currentTimeMillis()); push(true); finishIfDone() }
            LabCmd.Close -> { if (test?.done != false) { test = null; set(publish.copy(run = null, running = false, justKept = emptyList(), refused = null)) } }
            is LabCmd.Delete -> {
                val left = publish.results.filterNot { it.t == c.t && it.key == c.key }
                save(left)
                set(publish.copy(results = left))
            }
            is LabCmd.Pref -> setPref(c.key, c.value)
            is LabCmd.Keep -> {
                val old = publish.results.firstOrNull { it.t == c.r.t && it.key == c.r.key }
                if (old == c.r) return
                if (old != null) {
                    val all = (publish.results - old + c.r).sortedBy { it.t }
                    save(all)
                    set(publish.copy(results = all))
                } else keep(listOf(c.r))
            }
        }
    }

    private fun start(kind: String, arg: String) {
        if (running) return
        val s = ui0()
        val t = LabTests.create(kind, env(), arg) ?: return
        val missing = t.sensors.filter { publish.sensorTypes.isNotEmpty() && it !in publish.sensorTypes }
        if (missing.isNotEmpty()) {
            set(publish.copy(refused = "This phone has no ${LabSensors.name(missing.first())} sensor, so this test cannot run here.", refusedKind = kind))
            return
        }
        // round 6 C-147: never a band test fed nothing (simulated heart rate), never a GPS test waiting on a fix that cannot come
        val c = ctx
        val locAllowed = c == null || c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val locOn = c == null || RoomWifi.locationOn(c)
        LabGate.refusal(kind, s.out.guard.sim || LiveGuard.simOn, t.needsFix, locAllowed, locOn)?.let {
            set(publish.copy(refused = it, refusedKind = kind))
            return
        }
        if (kind in LabTests.BAND && !(s.connected && s.bpm != null)) {
            set(publish.copy(refused = "Connect your band first: this test reads its live heart rate.", refusedKind = kind))
            return
        }
        test = t
        val t0 = System.currentTimeMillis()
        t.start(t0)
        sensors(true)
        if (t.keepAlive) hold(true, LabKinds.of(kind)?.name ?: "Test")
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 1_000)
        set(publish.copy(run = t.view(), running = true, justKept = emptyList(), refused = null))
        // round 7 C-148: a screen-off test is written down at its start, so a kill leaves a record
        if (t.keepAlive) {
            val l = LabLive(kind, arg, t0, LabLive.stepOf(publish.run), t0)
            live = l
            try { liveFile?.zWrite(l.line()) } catch (_: Exception) {}
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val t = test ?: return
            if (t.done) return
            val now = System.currentTimeMillis()
            t.onTick(now)
            push(true)
            finishIfDone()
            if (!t.done) { keepLive(t, now); main.postDelayed(this, 1_000) }
        }
    }

    private fun finishIfDone() {
        val t = test ?: return
        if (!t.done) return
        main.removeCallbacks(ticker)
        sensors(false)
        if (t.keepAlive) hold(false, "")
        clearLive() // round 7 C-148: ended here, so no "Air Live was closed" record
        val got = t.results()
        keep(got)
        set(publish.copy(run = t.view(), running = false, justKept = got))
    }

    // ---- feeds (from Engine, on the main thread)

    fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        for (w in watches) try { w.onBpm(t, bpm, rr) } catch (_: Exception) {}
        val x = test ?: return
        if (x.done) return
        x.onBpm(t, bpm, rr)
        push(false)
        finishIfDone()
    }

    fun onFix(f: LabFix) {
        val x = test ?: return
        if (x.done || !x.needsFix) return
        x.onFix(f)
        push(false)
        finishIfDone()
    }

    fun onStep(t: Long) {
        val x = test ?: return
        if (x.done) return
        x.onStep(t)
    }

    /** 4.11 I3: a strap packet (from [StrapPart], on the main thread) for the running test. */
    fun onStrap(t: Long, bpm: Int, rr: List<Int>) {
        val x = test ?: return
        if (x.done) return
        x.onStrap(t, bpm, rr)
        push(false)
        finishIfDone()
    }

    /** Once a second from Engine's tick (watchers only; a running test has its own ticker). */
    fun onSecond(t: Long) {
        for (w in watches) try { w.onTick(t) } catch (_: Exception) {}
        // round 7 C-148: a walk-to-run session Android ended goes in its plan as stopped (as Stop does: the plan stays),
        // once the plan file is read
        closedWalk?.let { l ->
            if (!Out.state.measure.ready) return@let
            closedWalk = null
            val plan = Out.state.measure.walk
            if (plan.sessions.none { it.t == l.start }) try { MeasurePart.sessionDone(LabLive.walkSession(l, plan)) } catch (_: Exception) {}
        }
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val x = test ?: return
            if (x.done) return
            x.onSensor(e.sensor.type, e.timestamp, e.values)
            push(false)
            finishIfDone()
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun sensors(on: Boolean) {
        val sm = ctx?.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        if (on && !sensorsOn) {
            val t = test ?: return
            for (type in t.sensors) sm.getDefaultSensor(type)?.let { sm.registerListener(listener, it, t.rateUs) }
            sensorsOn = t.sensors.isNotEmpty()
        } else if (!on && sensorsOn) {
            sm.unregisterListener(listener)
            sensorsOn = false
        }
    }

    /** At most 10 screen updates a second from fast feeds (sensors at 50-100 a second); [force] = now. */
    private fun push(force: Boolean) {
        val t = test ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastPush < 100) return
        lastPush = now
        set(publish.copy(run = t.view(), running = !t.done))
    }

    private fun keep(rs: List<LabResult>) {
        if (rs.isEmpty()) return
        val all = (publish.results + rs).sortedBy { it.t }
        try { file?.zAppend(rs.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
        set(publish.copy(results = all))
    }

    private fun save(all: List<LabResult>) {
        try { file?.zWrite(all.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
    }

    private fun setPref(k: String, v: String?) {
        prefs?.edit()?.apply { if (v == null) remove(k) else putString(k, v) }?.apply()
        set(publish.copy(prefs = if (v == null) publish.prefs - k else publish.prefs + (k to v)))
    }

    private fun set(v: LabUi) {
        publish = v
        onChange(v)
    }

    private fun say(text: String) {
        val c = ctx ?: return
        val t = tts
        if (t == null) {
            tts = TextToSpeech(c) { st ->
                val up = st == TextToSpeech.SUCCESS
                val lang = if (up) (try { tts?.setLanguage(Locale.getDefault()) } catch (_: Exception) { null } ?: TextToSpeech.LANG_NOT_SUPPORTED) else TextToSpeech.LANG_NOT_SUPPORTED
                ttsReady = LabVoice.ok(up, lang)
                if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "lab")
                else main.post { if (publish.voiceOk) set(publish.copy(voiceOk = false)) }
            }
            return
        }
        if (ttsReady) t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "lab")
    }

    /** The lab's days for the history engine. */
    fun byDay(zone: ZoneId) = LabMetrics.byDay(publish.results, zone)
}

/** Sound for the tests: [Lab] plays through the engine's sounds (only with Settings > Sounds on). */
/** Round 6 C-147: why a test may not start now (pure; R60_R6Group3bTest). */
internal object LabGate {
    const val SIM = "The simulated heart rate is on: band tests read only your band's real heart rate. Turn the simulation off, then start."
    const val LOC_PERM = "This test measures distance by GPS: allow Location for Air Live first."
    const val LOC_OFF = "This test measures distance by GPS: turn the phone's Location on first."

    /** Band tests while the heart rate is simulated; GPS tests without Location allowed (precise) or with it switched off. */
    fun refusal(kind: String, sim: Boolean, needsFix: Boolean, locAllowed: Boolean, locOn: Boolean): String? = when {
        sim && kind in LabTests.BAND -> SIM
        needsFix && !locAllowed -> LOC_PERM
        needsFix && !locOn -> LOC_OFF
        else -> null
    }
}

object LabSounds {
    var play: (UiSound) -> Unit = {}
}

/** Sensor names for the screens ("this phone has no barometer"). */
object LabSensors {
    fun name(type: Int): String = when (type) {
        Sensor.TYPE_ACCELEROMETER -> "motion (accelerometer)"
        Sensor.TYPE_LINEAR_ACCELERATION -> "motion (linear acceleration)"
        Sensor.TYPE_GYROSCOPE -> "rotation (gyroscope)"
        Sensor.TYPE_MAGNETIC_FIELD -> "compass (magnetometer)"
        Sensor.TYPE_ROTATION_VECTOR -> "orientation"
        Sensor.TYPE_PRESSURE -> "air pressure (barometer)"
        Sensor.TYPE_LIGHT -> "light"
        Sensor.TYPE_PROXIMITY -> "proximity"
        Sensor.TYPE_GRAVITY -> "gravity"
        else -> "required"
    }

    /** True when the phone has it (renders and unknown phones: assume yes). */
    fun has(s: UiState, type: Int): Boolean = s.lab.sensorTypes.isEmpty() || type in s.lab.sensorTypes
}

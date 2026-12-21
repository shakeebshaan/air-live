package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Random
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.9 "Sleep 2", fork B (at the bedside): P15 wind-down exercises that end when your heart settles, P16 wake
 * missions (the 4.3 H15 wake window's alarm asks for 20 steps or 10 squats before it stops), P18 wake proof from the wrist
 * (after Stop, the alarm rings again while the heart stays at its sleeping level and the phone lies still for 5 minutes).
 * This file is the pure part (BedsideTest); the Android side is BedsideAndroid.kt ([BedsidePart], [BedsideAlarm]); the
 * sections and screens are ClearBedside.kt. Every heart value is the band's live heart rate; the steps and squats are the
 * phone's own count while the alarm rings. Nothing here is a sleep or medical measure.
 */

// ---------------------------------------------------------------- keys

object BedsideKeys {
    /** P16: what Stop needs while the wake window's alarm rings: missing / "tap", "steps" or "squats". */
    const val MISSION = "p16.mission"
    /** P18: the wake proof after the alarm ("1" = on; off by default). */
    const val PROOF = "p18.on"
    /** P15: the way and the voice the wind-down starts with (the heart tests' own small settings, [LabCmd.Pref]). */
    const val WAY = "winddown.way"
    const val VOICE = "winddown.voice"
}

// ---------------------------------------------------------------- P15 wind-down exercises

enum class WindWay(val id: String, val label: String, val what: String) {
    WORDS("words", "Word shuffle", "One easy word every 10 seconds: picture it, then let it go"),
    SCAN("scan", "Body scan", "Rest your attention on one part of the body at a time, from the toes up"),
    BREATH("478", "4-7-8 breathing", "Breathe in for 4 seconds, hold for 7, breathe out for 8");

    companion object {
        fun of(id: String?): WindWay = entries.firstOrNull { it.id == id } ?: WORDS
    }
}

enum class BreathPhase(val word: String, val secs: Int) { IN("Breathe in", 4), HOLD("Hold", 7), OUT("Breathe out", 8) }

/** One cue: the words on screen ([text], [sub]), its number in the run, when it began and how long it lasts (ms from Start). */
data class WindCue(val index: Int, val text: String, val sub: String?, val fromMs: Long, val lenMs: Long, val phase: BreathPhase? = null)

/** P15: one way's results: runs kept and the median minutes to settle (null under [WindDown.MIN_RUNS]). */
data class WayStat(val way: WindWay, val n: Int, val median: Double?)

object WindDown {
    const val KEY = "lab.winddown"
    const val WORD_MS = 10_000L
    const val PART_MS = 20_000L
    val CYCLE_MS: Long = BreathPhase.entries.sumOf { it.secs } * 1000L
    /** The voice calls each breathing phase for the first this many breaths (about 2.5 minutes); the text pacer goes on. */
    const val SPOKEN_BREATHS = 8
    /** At most this long (the fall-asleep timer's limit). */
    const val MAX_MIN = AsleepTest.MAX_MIN
    /** Runs a way needs before its usual time shows. */
    const val MIN_RUNS = 3
    /** A word does not come back within this many words, even across passes through the list. */
    const val NO_REPEAT = 30

    /** Easy, neutral things to picture (written for Air Live). */
    val WORDS: List<String> = listOf(
        "apple", "river", "candle", "feather", "meadow", "pebble", "lantern", "cloud", "orchard", "teapot",
        "harbour", "violin", "blanket", "acorn", "lighthouse", "bicycle", "garden", "kettle", "mountain", "sailboat",
        "pillow", "sunflower", "library", "basket", "waterfall", "compass", "snowflake", "wheat field", "chimney", "raincoat",
        "pine cone", "seashell", "windmill", "notebook", "canoe", "cottage", "honey", "marble", "ribbon", "saucer",
        "tulip", "valley", "wagon", "owl", "rabbit", "dolphin", "swan", "sparrow", "tortoise", "lamb",
        "bread", "cinnamon", "lemon", "peach", "plum", "walnut", "carrot", "pumpkin", "cherry", "melon",
        "bridge", "fountain", "staircase", "balcony", "doorway", "attic", "piano", "flute", "guitar", "button",
        "thimble", "spoon", "teacup", "jug", "bowl", "mirror", "scarf", "mitten", "slipper", "umbrella",
        "hill", "island", "lake", "pond", "forest", "beach", "leaf", "fern", "moss", "ivy",
        "daisy", "clover", "bell", "kite", "balloon", "paintbrush", "envelope", "postcard", "map", "globe",
        "quilt", "cushion", "armchair", "rug", "curtain", "window", "shelf", "drawer", "lighthouse lamp", "rowing boat",
        "snail", "duck", "goose", "hedgehog", "squirrel", "pear", "fig", "olive", "oak tree", "willow",
    )

    /** From the toes up, about 20 seconds each, then again. */
    val PARTS: List<String> = listOf(
        "Your toes", "The soles of your feet", "Your ankles", "Your calves", "Your knees", "Your thighs", "Your hips",
        "Your belly", "Your lower back", "Your chest", "Your shoulders", "Your arms", "Your hands", "Your neck", "Your jaw",
        "Your face",
    )

    private fun shuffled(seed: Long, pass: Int): List<String> = WORDS.shuffled(Random(seed * 31 + pass))

    /** The word order of pass [pass]: a new shuffle, with the previous pass's last [NO_REPEAT] words moved to its end. */
    fun pass(seed: Long, pass: Int, prev: List<String>?): List<String> {
        val s = shuffled(seed, pass)
        if (prev == null) return s
        val tail = prev.takeLast(NO_REPEAT).toSet()
        return s.filter { it !in tail } + s.filter { it in tail }
    }

    /** The [i]th word of a run started with [seed]. */
    fun wordAt(i: Int, seed: Long): String {
        val n = WORDS.size
        var order = pass(seed, 0, null)
        for (p in 1..i / n) order = pass(seed, p, order)
        return order[i % n]
    }

    /** The cue [elapsedMs] into a run of [way]. */
    fun cue(way: WindWay, elapsedMs: Long, seed: Long): WindCue {
        val e = max(0L, elapsedMs)
        return when (way) {
            WindWay.WORDS -> {
                val i = (e / WORD_MS).toInt()
                WindCue(i, wordAt(i, seed), "Picture it for a moment, then let it go", i * WORD_MS, WORD_MS)
            }
            WindWay.SCAN -> {
                val i = (e / PART_MS).toInt()
                WindCue(i, PARTS[i % PARTS.size], "Notice it, and let it rest", i * PART_MS, PART_MS)
            }
            WindWay.BREATH -> {
                val cyc = (e / CYCLE_MS).toInt()
                var within = e % CYCLE_MS
                var from = cyc * CYCLE_MS
                var k = 0
                for ((j, ph) in BreathPhase.entries.withIndex()) {
                    val len = ph.secs * 1000L
                    if (within < len) { k = j; break }
                    within -= len
                    from += len
                }
                val ph = BreathPhase.entries[k]
                val left = ((ph.secs * 1000L - within + 999) / 1000).toInt()
                WindCue(cyc * 3 + k, ph.word, "$left s · breath ${cyc + 1}", from, ph.secs * 1000L, ph)
            }
        }
    }

    /** What the phone's voice says as cue [c] begins; null = nothing (breathing after the first [SPOKEN_BREATHS] breaths). */
    fun spoken(way: WindWay, c: WindCue): String? = when (way) {
        WindWay.WORDS -> c.text
        WindWay.SCAN -> c.text
        WindWay.BREATH -> when {
            c.index / 3 < SPOKEN_BREATHS -> c.text.removePrefix("Breathe ").replaceFirstChar { it.uppercase() }
            c.index == SPOKEN_BREATHS * 3 -> "Keep this rhythm, or breathe as you like"
            else -> null
        }
    }

    /** The way a kept result was done with (its extra starts with the way's label). */
    fun wayOf(r: LabResult): WindWay? = WindWay.entries.firstOrNull { r.extra.startsWith(it.label) }

    /** Per way, oldest-first results in: the runs and the median minutes from [MIN_RUNS] runs. */
    fun byWay(results: List<LabResult>): List<WayStat> {
        val mine = results.filter { it.key == KEY }
        return WindWay.entries.map { w ->
            val v = mine.filter { wayOf(it) == w }.map { it.value }
            WayStat(w, v.size, if (v.size >= MIN_RUNS) Stats.pctl(v.sorted(), 0.5) else null)
        }
    }

    /** "4-7-8 breathing settles you fastest: 14 min over 4 runs" once two ways have a usual; one way: its usual; else null. */
    fun fastestLine(stats: List<WayStat>): String? {
        val ok = stats.filter { it.median != null }.sortedBy { it.median }
        if (ok.isEmpty()) return null
        val f = ok.first()
        val m = Fmt.dur(f.median!!.roundToInt())
        return if (ok.size >= 2) "${f.way.label} settles you fastest: $m over ${f.n} runs (the middle value)."
        else "Your usual with ${f.way.label.replaceFirstChar { it.lowercase() }}: $m over ${f.n} runs (the middle value)."
    }

    /** The argument a run starts with: "<way id>" or "<way id>;voice". */
    fun arg(way: WindWay, voice: Boolean): String = way.id + if (voice) ";voice" else ""
}

/** P15 while it runs and after: what the screen draws. */
data class WindDownRun(
    override val kind: String = "winddown",
    val way: WindWay = WindWay.WORDS,
    val voice: Boolean = false,
    val elapsedS: Int = 0,
    /** The sleeping level (the band's resting heart rate; null = the test cannot run). */
    val level: Int? = null,
    val bpm: Int? = null,
    val mins: List<Int?> = emptyList(),
    val roll: Int? = null,
    /** Minutes from Start to the settle (pending until it held 10 minutes). */
    val settled: Int? = null,
    val confirmed: Boolean = false,
    /** The minute the heart first reached the level: the cues stop from then on. */
    val quietAt: Int? = null,
    val cue: WindCue? = null,
    val ended: Boolean = false,
    val why: String? = null,
) : LabRun

/**
 * P15: a wind-down exercise in bed that ends by itself when the live heart rate settles to a sleeping level: the fall-asleep
 * timer's rule (A19, [AsleepTest.settle]: the 5-minute average at or under the band's resting heart rate, held 10 minutes
 * within 3 bpm). The cues (on screen, and in the phone's voice when chosen) stop at the first minute the level is reached;
 * the time kept is the confirmed settle. At most 90 minutes (100 while a settle is being held).
 */
class WindDownTest(private val env: LabEnv, arg: String) : LabTest {
    private val way: WindWay
    private val voice: Boolean

    init {
        val p = arg.split(';')
        way = WindWay.of(p.getOrNull(0))
        voice = p.drop(1).contains("voice")
    }

    override val kind = "winddown"
    override val keepAlive = true
    private var t0 = 0L
    private var now = 0L
    private var started = false
    private var stopped = false
    private var level: Int? = null
    private val sum = ArrayList<Long>()
    private val cnt = ArrayList<Int>()
    private var last: Int? = null
    private var quietAt: Int? = null
    private var lastCue = -1

    private fun complete(): Int = ((now - t0) / 60_000).toInt().coerceAtLeast(0)

    private fun mins(): List<Int?> = (0 until complete()).map { k ->
        val c = cnt.getOrElse(k) { 0 }
        if (c < AsleepTest.MIN_READS) null else (sum[k].toDouble() / c).roundToInt()
    }

    private fun state(): Pair<Int, Boolean>? = level?.let { AsleepTest.settle(mins(), it, WindDown.MAX_MIN) }

    override val done: Boolean
        get() {
            if (!started) return false
            if (stopped || level == null) return true
            val st = state()
            if (st?.second == true) return true
            val m = complete()
            return (m >= WindDown.MAX_MIN && st == null) || m >= WindDown.MAX_MIN + AsleepTest.HOLD
        }

    override fun start(t: Long) {
        t0 = t
        now = t
        started = true
        level = AsleepTest.bandRest(env.ui())
        if (level != null) cueNow()
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (!started || t < t0) return
        now = max(now, t)
        if (bpm !in 25..240) return
        last = bpm
        val k = ((t - t0) / 60_000).toInt()
        while (sum.size <= k) { sum += 0L; cnt += 0 }
        sum[k] += bpm.toLong()
        cnt[k]++
    }

    override fun onTick(t: Long) {
        now = max(now, t)
        if (quietAt == null) state()?.let { quietAt = it.first }
        if (!done) cueNow()
    }

    /** Speaks a new cue as it begins (voice chosen, before the quiet). */
    private fun cueNow() {
        if (quietAt != null) return
        val c = WindDown.cue(way, now - t0, t0)
        if (c.index == lastCue) return
        lastCue = c.index
        if (voice) WindDown.spoken(way, c)?.let { env.say(it) }
    }

    override fun stop(t: Long) {
        now = max(now, t)
        stopped = true
    }

    override fun view(): WindDownRun {
        val ms = mins()
        val st = state()
        val ended = done
        val why = when {
            level == null -> "Your band has no resting heart rate yet, so there is no sleeping level to wait for."
            !ended || st?.second == true -> null
            stopped && st != null -> "Stopped before your heart held its sleeping level for 10 minutes: nothing kept."
            stopped -> "Stopped before your heart settled: nothing kept."
            else -> "Your heart did not settle to $level bpm within ${WindDown.MAX_MIN} minutes: nothing kept."
        }
        return WindDownRun(
            way = way, voice = voice, elapsedS = ((now - t0) / 1000).toInt().coerceAtLeast(0), level = level, bpm = last, mins = ms,
            roll = AsleepTest.rolling(ms).lastOrNull()?.roundToInt(), settled = st?.first, confirmed = st?.second == true,
            quietAt = quietAt, cue = if (quietAt == null && !ended && level != null) WindDown.cue(way, now - t0, t0) else null,
            ended = ended, why = why,
        )
    }

    override fun results(): List<LabResult> {
        val st = state() ?: return emptyList()
        if (!st.second || level == null) return emptyList()
        return listOf(LabResult(t0, WindDown.KEY, st.first.toDouble(), "${way.label}; sleeping level $level bpm"))
    }
}

// ---------------------------------------------------------------- P16 wake missions

enum class Mission(val id: String, val label: String, val goal: Int, val unit: String) {
    TAP("tap", "A tap", 0, ""),
    STEPS("steps", "20 steps", 20, "steps"),
    SQUATS("squats", "10 squats", 10, "squats");

    companion object {
        fun of(id: String?): Mission = entries.firstOrNull { it.id == id } ?: TAP
    }
}

/** P16: what the alarm screen and the section show while the alarm rings. */
data class MissionUi(
    val mission: Mission,
    val count: Int,
    val ringAt: Long,
    val done: Boolean = false,
    /** 10 minutes of ringing: Stop is back whatever the count. */
    val plainStop: Boolean = false,
    /** Why this phone cannot run the mission (Stop needs a tap); null = it runs. */
    val fallback: String? = null,
) {
    val canStop: Boolean get() = mission == Mission.TAP || done || plainStop || fallback != null
    val left: Int get() = max(0, mission.goal - count)
    /** When a plain Stop appears (epoch ms). */
    val plainAt: Long get() = ringAt + MissionRun.PLAIN_STOP_MS
}

/**
 * P16: one ring's mission. Steps come from the phone's step detector, squats from the C7 rep counter ([MotionReps]) on the
 * accelerometer (total acceleration in g). The mission starts again with every ring (a snooze, a proof ring).
 */
class MissionRun(val mission: Mission, val ringAt: Long, val fallback: String? = null) {
    companion object {
        /** Never trap the alarm: after this long ringing, a plain Stop appears. */
        const val PLAIN_STOP_MS = 10 * 60_000L
    }

    private val reps = MotionReps()
    var count = 0
        private set
    var doneAt: Long? = null
        private set

    private val counting: Boolean get() = fallback == null && doneAt == null && mission != Mission.TAP

    /** A step from the step detector; true when it completed the mission. */
    fun step(t: Long): Boolean {
        if (!counting || mission != Mission.STEPS) return false
        count++
        if (count >= mission.goal) { doneAt = t; return true }
        return false
    }

    /** An accelerometer sample (ms, total acceleration in g); true when it completed the mission. */
    fun accel(tMs: Long, g: Float): Boolean {
        if (!counting || mission != Mission.SQUATS) return false
        if (reps.feed(tMs, g)) {
            count = reps.reps
            if (count >= mission.goal) { doneAt = tMs; return true }
        }
        return false
    }

    fun plain(now: Long): Boolean = now - ringAt >= PLAIN_STOP_MS
    fun canStop(now: Long): Boolean = mission == Mission.TAP || fallback != null || doneAt != null || plain(now)
    fun ui(now: Long): MissionUi = MissionUi(mission, count, ringAt, doneAt != null, mission != Mission.TAP && fallback == null && doneAt == null && plain(now), fallback)

    /** How it ended for the log: "done" (the mission), "plain" (the 10-minute Stop), "tap" (a tap mission or the fallback). */
    fun how(now: Long): String = when {
        doneAt != null -> "done"
        mission == Mission.TAP || fallback != null -> "tap"
        plain(now) -> "plain"
        else -> "tap"
    }
}

object Missions {
    /** Why [m] falls back to a tap on this phone (null = it can run). */
    fun fallback(m: Mission, hasStepDetector: Boolean, stepsAllowed: Boolean, hasAccel: Boolean): String? = when (m) {
        Mission.TAP -> null
        Mission.STEPS -> when {
            !hasStepDetector -> "This phone has no step detector, so Stop needs a tap."
            !stepsAllowed -> "Step counting (Physical activity) is not allowed, so Stop needs a tap."
            else -> null
        }
        Mission.SQUATS -> if (!hasAccel) "This phone has no motion sensor, so Stop needs a tap." else null
    }

    /** The line above Stop when a mission did not hold it back (null = nothing to say). */
    fun stopNote(u: MissionUi): String? = when {
        u.mission == Mission.TAP || u.done -> null
        u.fallback != null -> u.fallback
        u.plainStop -> "${progress(u)} after ${MissionRun.PLAIN_STOP_MS / 60_000} minutes of ringing: Stop is back."
        else -> null
    }

    /** "12 of 20 steps". */
    fun progress(u: MissionUi): String = "${u.count} of ${u.mission.goal} ${u.mission.unit}"

    /** The words under the progress while Stop waits for the mission. */
    fun task(u: MissionUi): String = when (u.mission) {
        Mission.STEPS -> "Walk around: the alarm stops by itself at ${u.mission.goal} steps."
        Mission.SQUATS -> "Do squats with the phone in your hand or a pocket: the alarm stops by itself at ${u.mission.goal}."
        Mission.TAP -> ""
    }
}

/** P16: one finished mission: when the alarm rang, the mission, seconds from the ring to the stop, how it ended. */
data class MissionLog(val t: Long, val mission: Mission, val secs: Int, val how: String) {
    fun line() = "$t,${mission.id},$secs,$how"

    companion object {
        fun parse(l: String): MissionLog? {
            val p = l.trim().split(',')
            if (p.size < 4) return null
            val t = p[0].toLongOrNull() ?: return null
            val s = p[2].toIntOrNull() ?: return null
            return MissionLog(t, Mission.of(p[1]), s, p[3])
        }
    }
}

// ---------------------------------------------------------------- P18 wake proof from the wrist

enum class ProofState { WATCHING, NO_BEAT, RING, OVER }

/** P18: the live state the section draws while the proof watches. */
data class ProofUi(
    val stopAt: Long,
    val middle: Int,
    /** "live" = the middle of the band's live heart rate since the window was armed; "rest" = the band's resting heart rate. */
    val middleFrom: String,
    val state: ProofState = ProofState.WATCHING,
    val avg: Int? = null,
    val stillSince: Long = stopAt,
    /** Rings again so far this morning. */
    val rings: Int = 0,
) {
    val until: Long get() = stopAt + ProofWatch.WINDOW_MS
}

/**
 * P18: after the alarm stops, for [WINDOW_MS]: the 30-second average of the band's live heart rate no more than [SLACK]
 * bpm above the night's middle value AND no phone motion, both for [STILL_MS] in a row = ring again. A beat gap over 30 s
 * starts the still stretch again; with no beat in the last 30 s the check is off (it never rings on no data).
 */
class ProofWatch(val stopAt: Long, val middle: Int) {
    companion object {
        const val WINDOW_MS = 20 * 60_000L
        const val STILL_MS = 5 * 60_000L
        const val SLACK = 5
        const val AVG_MS = 30_000L
        const val GAP_MS = 30_000L
        /** At most this many rings again a morning. */
        const val MAX_RINGS = 3
    }

    private val beats = ArrayDeque<Pair<Long, Int>>()
    private var lastMove = stopAt
    private var lastHigh = stopAt
    private var gapEnd = stopAt
    var lastBeat: Long? = null
        private set
    var avg: Int? = null
        private set

    fun beat(t: Long, bpm: Int) {
        if (bpm !in 25..240 || t < stopAt) return
        val prev = lastBeat
        if (prev == null || t - prev > GAP_MS) gapEnd = t
        lastBeat = t
        beats.addLast(t to bpm)
        while (beats.isNotEmpty() && t - beats.first().first > AVG_MS) beats.removeFirst()
        val a = beats.map { it.second }.average()
        avg = a.roundToInt()
        if (a > middle + SLACK) lastHigh = t
    }

    /** A motion second from the wake window's motion listener. */
    fun moved(t: Long) { if (t > lastMove) lastMove = t }

    /** The start of the still stretch now. */
    val stillSince: Long get() = maxOf(stopAt, lastMove, lastHigh, gapEnd)

    /** True once it has rung: one watch rings at most once (the next stop starts a new watch). */
    var fired = false
        private set

    fun check(now: Long): ProofState {
        if (fired || now > stopAt + WINDOW_MS) return ProofState.OVER
        val b = lastBeat
        if (b == null || now - b > GAP_MS) return ProofState.NO_BEAT
        if (now - stillSince < STILL_MS) return ProofState.WATCHING
        fired = true
        return ProofState.RING
    }
}

/** P18's middle value: the median of the band's live heart rate since the window was armed, kept as a count per bpm. */
class LiveMiddle {
    private val counts = IntArray(256)
    var n = 0
        private set

    fun add(bpm: Int) { if (bpm in 25..240) { counts[bpm]++; n++ } }

    /** The median (null with no beats). */
    fun median(): Int? {
        if (n == 0) return null
        var seen = 0
        for (b in counts.indices) { seen += counts[b]; if (seen * 2 >= n) return b }
        return null
    }
}

object Proof {
    /** Live beats needed (about 10 minutes at one a second) before the live middle is used. */
    const val MIN_BEATS = 600

    /** The middle value and where it came from: the live median from [MIN_BEATS] beats, else the band's resting heart
     *  rate; null = neither (the proof cannot run). */
    fun middle(live: LiveMiddle?, rest: Int?): Pair<Int, String>? {
        val m = live?.takeIf { it.n >= MIN_BEATS }?.median()
        if (m != null) return m to "live"
        return rest?.let { it to "rest" }
    }
}

/** P18: one ring again: when, the middle value it used and the seconds after the stop. */
data class ProofLog(val t: Long, val middle: Int, val secs: Int) {
    fun line() = "$t,$middle,$secs"

    companion object {
        fun parse(l: String): ProofLog? {
            val p = l.trim().split(',')
            if (p.size < 3) return null
            return ProofLog(p[0].toLongOrNull() ?: return null, p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null)
        }
    }
}

object BedsideLogs {
    const val KEEP_DAYS = 120L

    fun parseMissions(text: String): List<MissionLog> = text.lineSequence().mapNotNull(MissionLog::parse).sortedBy { it.t }.toList()
    fun parseProofs(text: String): List<ProofLog> = text.lineSequence().mapNotNull(ProofLog::parse).sortedBy { it.t }.toList()

    /** Logs older than [KEEP_DAYS] days dropped. */
    fun <T> keep(l: List<T>, t: (T) -> Long, now: Long): List<T> = l.filter { now - t(it) <= KEEP_DAYS * 86_400_000L }

    /** The rings again in the 7 days to [now]. */
    fun proofsWeek(l: List<ProofLog>, now: Long): Int = l.count { now - it.t in 0..7 * 86_400_000L }

    fun day(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    /** "1 min 12 s" / "45 s" / "10 min". */
    fun secs(s: Int): String = when {
        s < 60 -> "$s s"
        s % 60 == 0 -> "${s / 60} min"
        else -> "${s / 60} min ${s % 60} s"
    }
}

// ---------------------------------------------------------------- the part's state, commands and words

/** Fork B's live state ([OutUi.bedside]). */
data class BedsideUi(
    val ready: Boolean = false,
    /** P16: the mission while the alarm rings (null = none ringing). */
    val mission: MissionUi? = null,
    /** P18: the wake proof while it watches (null = not watching). */
    val proof: ProofUi? = null,
    /** P18: why the proof did not start after the last stop (no band link, no level), shown in the section. */
    val proofNote: String? = null,
    val missions: List<MissionLog> = emptyList(),
    val proofs: List<ProofLog> = emptyList(),
)

sealed interface BedsideCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/bedside: drop this part's live state too. */
    data object Cleared : BedsideCmd
    /** P18: "I'm up": stop watching now. */
    data object EndProof : BedsideCmd
}

/** The 4.6 trust layer's lists for fork B's screens, and the privacy paragraph. */
object BedsideText {
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Three guided ways to switch off in bed" to "a guided exercise",
        "Wake missions make the alarm" to "an alarm setting",
        "After you stop the alarm, it rings again" to "an alarm setting",
        "Every wake mission and every time the alarm" to "a log",
    )
    val NUMS: List<Num> = listOf(
        Num("winddown", Src.WORKED, listOf("How long a wind-down exercise takes", "Wind-down to settle, "),
            "Not the time you fell asleep: the minutes until your heart settled to your band's resting heart rate during the exercise.",
            "The mark is your band's resting heart rate, so a day with a high one ends it sooner; a warm room or a late meal slows the settle.",
            keys = listOf("Wind-down to settle")),
    )
    const val PRIVACY = "At the bedside (4.9): the wind-down exercises keep the minutes your heart took to settle and the way you " +
        "used with the other heart test results; the wake missions (when the alarm rang, the mission and the seconds it took) and " +
        "the wake proof's rings (the time and the heart rate level it used) are kept in small files in private storage for 120 " +
        "days or until you use Delete all history. Steps and squats are counted on this phone only while the alarm rings, and the phone's " +
        "own voice reads the exercises out. Nothing leaves the phone."
}

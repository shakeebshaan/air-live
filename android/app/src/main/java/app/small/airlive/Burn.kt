package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 3.2 "Fat loss": L1, L3-L14 with C7 (rep counter), C13 (sitting blocks) and A8 (heart alerts). This file is
 * the pure part, tested off the phone. No phone or band measures glycogen or fat burned, so nothing here claims to:
 * the cards show reps, minutes, the band's heart rate and the band's calorie figures, and say how each is worked out.
 */

// ---------------------------------------------------------------- L3 the circuit, L4 how reps are counted

/** L4: how an exercise's reps are counted. */
enum class Counting(val how: String) {
    NEAR("phone on the floor under your chest: a rep each time you come down to it"),
    MOTION("phone in your pocket: a rep for each up-and-down of the body"),
    JUMP("phone in your pocket: a rep for each landing"),
    SECONDS("a clock: hold for the seconds"),
    TAP("no sensor: tap + for each rep"),
}

data class Exercise(val name: String, val reps: Int, val count: Counting) {
    val timed: Boolean get() = count == Counting.SECONDS
    fun line() = "${clean(name)}:$reps:${count.name}"

    companion object {
        fun clean(s: String) = s.replace(Regex("[,;:|\\n]"), " ").trim().take(24)

        fun parse(s: String): Exercise? {
            val p = s.split(':')
            if (p.size < 3 || p[0].isBlank()) return null
            val n = p[1].toIntOrNull() ?: return null
            val c = Counting.entries.firstOrNull { it.name == p[2] } ?: return null
            return Exercise(p[0], n.coerceIn(1, 999), c)
        }
    }
}

object Moves {
    val CATALOG = listOf(
        Exercise("Push-ups", 15, Counting.NEAR), Exercise("Incline push-ups", 15, Counting.NEAR), Exercise("Knee push-ups", 15, Counting.NEAR),
        Exercise("Squats", 15, Counting.MOTION), Exercise("Jump squats", 12, Counting.JUMP),
        Exercise("Pull-ups", 15, Counting.MOTION), Exercise("Assisted pull-ups", 15, Counting.MOTION),
        Exercise("Burpees", 10, Counting.MOTION), Exercise("Lunges", 16, Counting.MOTION), Exercise("Dips", 12, Counting.MOTION),
        Exercise("Jumping jacks", 30, Counting.JUMP), Exercise("Skips", 60, Counting.JUMP), Exercise("Plank", 45, Counting.SECONDS),
    )

    /** L14: the harder version of an exercise (read backwards: the easier one). */
    private val HARDER = linkedMapOf(
        "Knee push-ups" to "Incline push-ups", "Incline push-ups" to "Push-ups", "Assisted pull-ups" to "Pull-ups", "Squats" to "Jump squats",
    )

    fun harder(name: String): String? = HARDER[name]
    fun easier(name: String): String? = HARDER.entries.firstOrNull { it.value == name }?.key
    fun of(name: String): Exercise? = CATALOG.firstOrNull { it.name == name }
}

/** L3: the circuit in order, the rest between exercises (s) and the hours it is offered ([fromH] to [toH], local). */
data class Plan(val items: List<Exercise>, val restS: Int = 60, val fromH: Int = 9, val toH: Int = 19, val hourly: Boolean = true) {
    fun line() = items.joinToString(";") { it.line() } + "|$restS|$fromH|$toH|${if (hourly) 1 else 0}"
    fun summary() = items.joinToString(" · ") { if (it.timed) "${it.name} ${it.reps}s" else "${it.reps} ${it.name.lowercase()}" }

    companion object {
        val DEFAULT = Plan(listOf(Exercise("Push-ups", 15, Counting.NEAR), Exercise("Squats", 15, Counting.MOTION), Exercise("Pull-ups", 15, Counting.MOTION)))

        fun parse(s: String?): Plan? {
            if (s.isNullOrBlank()) return null
            val p = s.split('|')
            val items = p[0].split(';').mapNotNull(Exercise::parse)
            if (items.isEmpty()) return null
            fun n(i: Int, d: Int) = p.getOrNull(i)?.toIntOrNull() ?: d
            return Plan(items.take(12), n(1, 60).coerceIn(0, 600), n(2, 9).coerceIn(0, 23), n(3, 19).coerceIn(1, 24), n(4, 1) == 1)
        }
    }
}

// ---------------------------------------------------------------- C7 / L4 rep counters

/**
 * C7: reps from the phone's accelerometer in a pocket or hand. The size of the acceleration minus 1 g (so the way the
 * phone sits does not matter), smoothed twice at about [fc] Hz so slow movements (a squat, a pull-up) pass and quick
 * walking steps mostly do not. A rep = a rise over +[hi] g after a dip under [lo] g, at least [gapMs] after the last.
 * Rough by nature: the screen always offers + and -, and claims no accuracy.
 */
class MotionReps(private val hi: Float = 0.10f, private val lo: Float = -0.06f, private val gapMs: Long = 800, private val fc: Float = 1.2f) {
    private var s1 = 0f
    private var s2 = 0f
    private var lastT = -1L
    private var armed = false
    private var lastRep = Long.MIN_VALUE / 2
    var reps = 0
        private set
    /** The smoothed signal (g), for the screen's live line. */
    var level = 0f
        private set

    /** One sample: time (ms) and total acceleration (g, gravity included). True when it completed a rep. */
    fun feed(tMs: Long, g: Float): Boolean {
        val x = g - 1f
        if (lastT < 0) { lastT = tMs; s1 = 0f; s2 = 0f; return false }
        val dt = ((tMs - lastT) / 1000f).coerceIn(0.001f, 0.2f)
        lastT = tMs
        val rc = 1f / (2f * PI.toFloat() * fc)
        val a = dt / (rc + dt)
        s1 += (x - s1) * a
        s2 += (s1 - s2) * a
        level = s2
        if (s2 < lo) armed = true
        if (armed && s2 > hi && tMs - lastRep >= gapMs) {
            reps++
            lastRep = tMs
            armed = false
            return true
        }
        return false
    }

    fun reset() { s1 = 0f; s2 = 0f; lastT = -1L; armed = false; lastRep = Long.MIN_VALUE / 2; reps = 0; level = 0f }
}

/**
 * C7: jumps, skips and jumping jacks: a free fall (under 0.4 g for at least 50 ms) and then a landing over 1.6 g within
 * a second; reps at least 0.25 s apart.
 */
class JumpReps(private val fallG: Float = 0.4f, private val landG: Float = 1.6f, private val minFallMs: Long = 50, private val gapMs: Long = 250) {
    private var fallFrom = -1L
    private var airborneUntil = -1L
    private var lastRep = Long.MIN_VALUE / 2
    var reps = 0
        private set

    fun feed(tMs: Long, g: Float): Boolean {
        if (g < fallG) {
            if (fallFrom < 0) fallFrom = tMs
            return false
        }
        if (fallFrom >= 0) {
            if (tMs - fallFrom >= minFallMs) airborneUntil = tMs + 1_000
            fallFrom = -1
        }
        if (airborneUntil >= 0 && g > landG && tMs <= airborneUntil && tMs - lastRep >= gapMs) {
            reps++
            lastRep = tMs
            airborneUntil = -1
            return true
        }
        if (airborneUntil in 0 until tMs) airborneUntil = -1
        return false
    }

    fun reset() { fallFrom = -1; airborneUntil = -1; lastRep = Long.MIN_VALUE / 2; reps = 0 }
}

/**
 * L4: push-ups from the proximity sensor with the phone on the floor under the chest. A rep = "near" for at least
 * [minNearMs], then "far" that holds for [flickerMs] (shorter flickers are ignored), at least [gapMs] after the last rep.
 * The sensor reports only changes, so [tick] settles a pending "far" when nothing new arrives.
 */
class NearReps(private val minNearMs: Long = 150, private val flickerMs: Long = 80, private val gapMs: Long = 600) {
    private var nearAt = -1L
    private var farAt = -1L
    private var lastRep = Long.MIN_VALUE / 2
    var reps = 0
        private set
    var near = false
        private set

    /** A change from the sensor. Returns how many reps it settled (0 or 1). */
    fun feed(tMs: Long, isNear: Boolean): Int {
        var n = tick(tMs)
        near = isNear
        if (isNear) {
            if (farAt >= 0 && tMs - farAt < flickerMs) farAt = -1 // a flicker: the same near stretch goes on
            else if (nearAt < 0) nearAt = tMs
        } else if (nearAt >= 0 && farAt < 0) {
            farAt = tMs
        }
        if (n == 0 && farAt >= 0 && tMs - farAt >= flickerMs) n = tick(tMs)
        return n
    }

    fun tick(tMs: Long): Int {
        if (farAt < 0 || tMs - farAt < flickerMs) return 0
        val counted = nearAt >= 0 && farAt - nearAt >= minNearMs && farAt - lastRep >= gapMs
        if (counted) { reps++; lastRep = farAt }
        nearAt = -1
        farAt = -1
        return if (counted) 1 else 0
    }

    fun reset() { nearAt = -1; farAt = -1; lastRep = Long.MIN_VALUE / 2; reps = 0; near = false }
}

// ---------------------------------------------------------------- L1 still alert

data class StillCfg(
    val on: Boolean = true,
    val minutes: Int = 45,
    /** Off hours as minutes of the local day: from [offFrom] to [offTo] (may wrap past midnight). */
    val offFrom: Int = 22 * 60 + 30,
    val offTo: Int = 7 * 60,
    val snoozeUntil: Long = 0,
) {
    fun line() = "${if (on) 1 else 0},$minutes,$offFrom,$offTo,$snoozeUntil"

    companion object {
        val CHOICES = listOf(30, 45, 60, 90)

        fun parse(s: String?): StillCfg {
            val p = s?.split(',') ?: return StillCfg()
            fun n(i: Int) = p.getOrNull(i)?.toLongOrNull()
            return StillCfg(
                n(0) != 0L, (n(1)?.toInt() ?: 45).takeIf { it in CHOICES } ?: 45,
                (n(2)?.toInt() ?: (22 * 60 + 30)).coerceIn(0, 1439), (n(3)?.toInt() ?: (7 * 60)).coerceIn(0, 1439), n(4) ?: 0,
            )
        }
    }
}

/** Why an alert stays quiet. */
enum class Quiet(val why: String) {
    OFF("switched off"), MOVING("moving"), VEHICLE("in a vehicle"), RECORDING("recording a workout"), CIRCUIT("doing a circuit"),
    DND("Do Not Disturb is on"), OFF_HOURS("off hours"), ASLEEP("asleep"), SNOOZED("snoozed"), STEPS("steps since: counting again"),
}

/**
 * The check's answer: buzz now or not, why not, how long the phone has been still, when to look again (epoch ms,
 * null = only when the next activity change arrives) and whether the still stretch starts again now (steps were seen).
 */
data class StillNow(val alert: Boolean, val quiet: Quiet?, val stillMin: Int, val nextAt: Long?, val restart: Boolean = false)

object StillMath {
    const val PHONE_STEPS_MOVED = 15
    const val BAND_STEPS_MOVED = 30

    fun offHours(minOfDay: Int, from: Int, to: Int): Boolean = when {
        from == to -> false
        from < to -> minOfDay in from until to
        else -> minOfDay >= from || minOfDay < to
    }

    /** Milliseconds from [minOfDay] to the next time the clock reads [to]. */
    fun untilMinute(minOfDay: Int, to: Int): Long = (((to - minOfDay + 1440) % 1440).takeIf { it > 0 } ?: 1440) * 60_000L

    /**
     * L1: still = the phone has not moved since [stillSince] (Activity Recognition's still) and neither the phone nor
     * the band counted steps since ([phoneSteps], [bandSteps]: null = cannot tell, so not used). Quiet in a vehicle,
     * while recording or in a circuit, in Do Not Disturb, in the off hours, asleep and while snoozed. After an alert the
     * next one needs another full stretch ([lastAlert]).
     */
    fun decide(
        cfg: StillCfg, now: Long, minOfDay: Int, stillSince: Long?, doing: Doing?, phoneSteps: Long?, bandSteps: Long?,
        recording: Boolean, circuit: Boolean, dnd: Boolean, asleep: Boolean, lastAlert: Long,
    ): StillNow {
        if (!cfg.on) return StillNow(false, Quiet.OFF, 0, null)
        if (doing == Doing.VEHICLE) return StillNow(false, Quiet.VEHICLE, 0, null)
        if (stillSince == null || (doing != null && doing != Doing.STILL)) return StillNow(false, Quiet.MOVING, 0, null)
        val period = cfg.minutes * 60_000L
        if ((phoneSteps ?: 0) > PHONE_STEPS_MOVED || (bandSteps ?: 0) > BAND_STEPS_MOVED) return StillNow(false, Quiet.STEPS, 0, now + period, restart = true)
        val start = max(stillSince, lastAlert)
        val mins = ((now - start) / 60_000).toInt().coerceAtLeast(0)
        val due = start + period
        if (now < due) return StillNow(false, null, mins, due)
        if (now < cfg.snoozeUntil) return StillNow(false, Quiet.SNOOZED, mins, cfg.snoozeUntil)
        if (recording) return StillNow(false, Quiet.RECORDING, mins, now + 15 * 60_000L)
        if (circuit) return StillNow(false, Quiet.CIRCUIT, mins, now + 15 * 60_000L)
        if (offHours(minOfDay, cfg.offFrom, cfg.offTo)) return StillNow(false, Quiet.OFF_HOURS, mins, now + untilMinute(minOfDay, cfg.offTo))
        if (asleep) return StillNow(false, Quiet.ASLEEP, mins, now + 30 * 60_000L)
        if (dnd) return StillNow(false, Quiet.DND, mins, now + 15 * 60_000L)
        return StillNow(true, null, mins, now + period)
    }
}

// ---------------------------------------------------------------- C13 sitting blocks

/** A stretch of the day sitting still: from minute [from] of the local day, [len] minutes. */
data class Block(val from: Int, val len: Int)

data class Sitting(val blocks: List<Block>, val longest: Block?, val over60: Int, val sitMin: Int)

object SitMath {
    /**
     * C13 from the band's minutes: a still minute has a heart rate (worn) and under 10 steps, and is not asleep or in a
     * vehicle ([skip]: minutes to leave out). Blocks of [minLen]+ minutes are kept.
     */
    fun blocks(hr: IntArray, steps: IntArray, upto: Int = hr.size, skip: (Int) -> Boolean = { false }, minLen: Int = 20): Sitting {
        val out = ArrayList<Block>()
        var start = -1
        val end = min(upto, min(hr.size, steps.size))
        for (i in 0..end) {
            val still = i < end && hr[i] > 0 && steps[i] < 10 && !skip(i)
            if (still && start < 0) start = i
            if (!still && start >= 0) {
                if (i - start >= minLen) out += Block(start, i - start)
                start = -1
            }
        }
        return Sitting(out, out.maxByOrNull { it.len }, out.count { it.len >= 60 }, out.sumOf { it.len })
    }
}

// ---------------------------------------------------------------- L5 the heart in each circuit

/**
 * One finished circuit: exercises, reps done against the targets, the band's live heart rate at the start ([restHr]:
 * the lowest of the minute before), the peak, and how far it fell in the minute after (null without a live band).
 */
data class CircuitRun(
    val start: Long, val end: Long, val names: List<String>, val reps: List<Int>, val targets: List<Int>,
    val restHr: Int?, val peakHr: Int?, val drop60: Int?,
) {
    val complete: Boolean get() = names.indices.all { (reps.getOrNull(it) ?: 0) >= (targets.getOrNull(it) ?: 0) }
    val rise: Int? get() = if (restHr != null && peakHr != null) peakHr - restHr else null
    /** The same exercises in any order count as the same circuit (reps may change with L14). */
    val key: String get() = names.sorted().joinToString("+")
    /** Reps of the counted exercises (a plank's seconds are not reps). */
    val totalReps: Int get() = names.indices.sumOf { if (Moves.of(names[it])?.timed == true) 0 else reps.getOrElse(it) { 0 } }

    fun line() = listOf(start, end, names.joinToString("|") { Exercise.clean(it) }, reps.joinToString("|"), targets.joinToString("|"), restHr ?: "", peakHr ?: "", drop60 ?: "").joinToString(",")

    companion object {
        fun parse(s: String): CircuitRun? {
            val p = s.trim().split(',')
            if (p.size < 8) return null
            return try {
                CircuitRun(
                    p[0].toLong(), p[1].toLong(), p[2].split('|'), p[3].split('|').map { it.toInt() }, p[4].split('|').map { it.toInt() },
                    p[5].toIntOrNull(), p[6].toIntOrNull(), p[7].toIntOrNull(),
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** L5 over weeks: the most done circuit, its rise per run, and the average rise of the first and the latest runs. */
data class SameCircuit(val key: String, val pts: List<Pair<Long, Int>>, val early: Double?, val late: Double?, val n: Int)

/** L6: one waking hour: band or phone steps in it (the larger, never added) and whether a circuit was done. */
data class HourTile(val hour: Int, val steps: Int, val circuit: Boolean) {
    val lit: Boolean get() = circuit || steps >= 250
}

data class Tiles(
    val tiles: List<HourTile>, val lit: Int, val target: Int, val streak: Int,
    val repsToday: Map<String, Int>, val repsWeek: Map<String, Int>, val repsAll: Map<String, Int>,
)

/** L7 / A8: a cue from the heart-rate watchers. */
enum class Cue { ABOVE, BELOW, HIGH_STILL, LOW, LEFT_ZONE }

/**
 * L7: one buzz when the band's live heart rate goes above the fat-burn band ([lo]..[hi] bpm) and a different one when
 * it drops below, each after [holdS] seconds outside, at least [gapS] apart. Below only counts once the band has been
 * reached (no buzz at the start of a walk).
 */
class ZoneCoach(var lo: Int, var hi: Int, private val holdS: Int = 15, private val gapS: Int = 30) {
    private var reached = false
    private var outSince = -1L
    private var side = 0
    private var lastCue = Long.MIN_VALUE / 2
    private var cued = 0

    fun feed(sec: Long, bpm: Int?): Cue? {
        if (bpm == null) return null
        val s = when {
            bpm > hi -> 1
            bpm < lo -> -1
            else -> 0
        }
        if (s == 0) { reached = true; outSince = -1; side = 0; cued = 0; return null }
        if (s == -1 && !reached) return null
        if (s != side) { side = s; outSince = sec; cued = 0 }
        if (cued == s || sec - outSince < holdS || sec - lastCue < gapS) return null
        cued = s
        lastCue = sec
        return if (s > 0) Cue.ABOVE else Cue.BELOW
    }

    fun reset() { reached = false; outSince = -1; side = 0; cued = 0 }
}

/** A8 settings: on/off, the "high while still" level, the floor, and a zone to stay in (0 = none). */
data class AlertCfg(val on: Boolean = false, val highStill: Int = 110, val floor: Int = 40, val zone: Int = 0) {
    fun line() = "${if (on) 1 else 0},$highStill,$floor,$zone"

    companion object {
        fun parse(s: String?): AlertCfg {
            val p = s?.split(',') ?: return AlertCfg()
            fun n(i: Int, d: Int) = p.getOrNull(i)?.toIntOrNull() ?: d
            return AlertCfg(n(0, 0) == 1, n(1, 110).coerceIn(70, 200), n(2, 40).coerceIn(25, 80), n(3, 0).coerceIn(0, 5))
        }
    }
}

/**
 * A8: watches the band's live heart rate. High while still: at or over [AlertCfg.highStill] for 2 minutes without
 * moving. Low: at or under the floor for a minute. Left the zone: outside the chosen zone for 30 s after being in it.
 * Each kind at most once every 10 minutes.
 */
class HeartWatch {
    private var highFrom = -1L
    private var lowFrom = -1L
    private var outFrom = -1L
    private var inZone = false
    private val last = HashMap<Cue, Long>()

    fun feed(sec: Long, bpm: Int?, moving: Boolean, zones: Zones?, cfg: AlertCfg): Cue? {
        if (!cfg.on || bpm == null) { highFrom = -1; lowFrom = -1; outFrom = -1; return null }
        fun fire(c: Cue): Cue? {
            val l = last[c]
            if (l != null && sec - l < 600) return null
            last[c] = sec
            return c
        }
        highFrom = if (bpm >= cfg.highStill && !moving) (if (highFrom < 0) sec else highFrom) else -1
        lowFrom = if (bpm <= cfg.floor) (if (lowFrom < 0) sec else lowFrom) else -1
        if (highFrom >= 0 && sec - highFrom >= 120) fire(Cue.HIGH_STILL)?.let { highFrom = -1; return it }
        if (lowFrom >= 0 && sec - lowFrom >= 60) fire(Cue.LOW)?.let { lowFrom = -1; return it }
        val z = zones
        if (cfg.zone in 1..5 && z != null) {
            val inside = z.zoneOf(bpm) == cfg.zone
            if (inside) { inZone = true; outFrom = -1 } else if (inZone) {
                if (outFrom < 0) outFrom = sec
                if (sec - outFrom >= 30) fire(Cue.LEFT_ZONE)?.let { outFrom = -1; inZone = false; return it }
            }
        }
        return null
    }
}

/** L7: the fat-burn band as a share of the maximum heart rate (220 - age), 60-70 % unless changed. */
data class BurnBand(val loPct: Int = 60, val hiPct: Int = 70) {
    fun maxHr(age: Int) = 220 - age
    fun lo(age: Int) = (maxHr(age) * loPct / 100.0).roundToInt()
    fun hi(age: Int) = (maxHr(age) * hiPct / 100.0).roundToInt()
    fun line() = "$loPct,$hiPct"

    companion object {
        fun parse(s: String?): BurnBand {
            val p = s?.split(',') ?: return BurnBand()
            val a = p.getOrNull(0)?.toIntOrNull()?.coerceIn(40, 90) ?: 60
            val b = p.getOrNull(1)?.toIntOrNull()?.coerceIn(45, 95) ?: 70
            return if (b > a) BurnBand(a, b) else BurnBand()
        }
    }
}

// ---------------------------------------------------------------- L8 meals, L9 fasting, L10 food, L11 weight

/** L8: the set meal times (minutes of the day) and whether the walk nudge is on. */
data class MealCfg(val on: Boolean = false, val times: List<Int> = listOf(8 * 60 + 30, 13 * 60, 20 * 60)) {
    fun line() = "${if (on) 1 else 0}," + times.joinToString("|")

    companion object {
        fun parse(s: String?): MealCfg {
            val p = s?.split(',') ?: return MealCfg()
            val t = p.getOrNull(1)?.split('|')?.mapNotNull { it.toIntOrNull()?.takeIf { m -> m in 0..1439 } }?.sorted()
            return MealCfg(p[0] == "1", if (t.isNullOrEmpty()) MealCfg().times else t)
        }
    }
}

/** L8: one meal and the walk after it: done (null = not known yet) and the most steps in 10 minutes 15-60 min after. */
data class MealWalk(val meal: Long, val done: Boolean?, val steps: Int, val tapped: Boolean)

/** L9: a tap on "first bite" or "last bite". */
data class FastMark(val t: Long, val first: Boolean) {
    fun line() = "$t,${if (first) "first" else "last"}"

    companion object {
        fun parse(s: String): FastMark? {
            val p = s.trim().split(',')
            if (p.size < 2) return null
            return p[0].toLongOrNull()?.let { FastMark(it, p[1] == "first") }
        }
    }
}

/** L9: the planned eating window (minutes of the day) and whether it buzzes at its open and close. */
data class FastCfg(val buzz: Boolean = false, val open: Int = 12 * 60, val close: Int = 20 * 60) {
    fun line() = "${if (buzz) 1 else 0},$open,$close"

    companion object {
        fun parse(s: String?): FastCfg {
            val p = s?.split(',') ?: return FastCfg()
            return FastCfg(p[0] == "1", p.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 1439) ?: 720, p.getOrNull(2)?.toIntOrNull()?.coerceIn(0, 1439) ?: 1200)
        }
    }
}

data class Fasting(
    val since: Long?, val fasts: List<Pair<Long, Long>>, val weekAvgH: Double?, val longestH: Double?,
    val windowToday: Pair<Long, Long?>?, val windowAvgH: Double?,
)

/** L10: one day: band calories burned, calories eaten (typed, else what Health Connect holds), and the gap. */
data class Gap(val date: LocalDate, val burned: Double?, val eaten: Double?, val typed: Boolean) {
    val gap: Double? get() = if (burned != null && eaten != null) eaten - burned else null
}

data class FoodBalance(val today: Gap, val days: List<Gap>, val weekGap: Double?, val weekDays: Int, val kgEst: Double?)

data class Weigh(val date: LocalDate, val kg: Double, val typed: Boolean)

data class WeightTrend(val weighs: List<Weigh>, val trend: List<Pair<LocalDate, Double>>, val perWeek: Double?, val latest: Double?, val target: Double?, val eta: LocalDate?)

/** L12: movement outside workouts on one day: minutes moving, and the band's active calories minus its workouts' calories. */
data class Neat(val date: LocalDate, val minutes: Int, val kcal: Double?)

data class NeatView(val today: Neat?, val days: List<Neat>, val avgMin: Double?, val avgKcal: Double?)

/** L13: one week's numbers. */
data class WeekNums(
    val from: LocalDate, val circuits: Int, val reps: Int, val answered: Int, val ignored: Int, val snoozed: Int, val longestSit: Int?,
    val burnMin: Int?, val fastH: Double?, val gap: Double?, val weight: Double?,
)

/** L14: the suggestion after a week. */
data class LevelUp(val up: Boolean?, val changes: List<Pair<Exercise, Exercise>>, val why: String)

/** A still alert, a snooze, or a circuit start (for L13: alerts answered, ignored or snoozed). */
data class Nudged(val t: Long, val kind: String) {
    fun line() = "$t,$kind"

    companion object {
        fun parse(s: String): Nudged? {
            val p = s.trim().split(',')
            return if (p.size < 2) null else p[0].toLongOrNull()?.let { Nudged(it, p[1]) }
        }
    }
}

/** Everything the BURN page shows, worked out at once off the main thread. */
data class BurnIns(
    val sitting: Sitting? = null,
    val sitDays: List<Pair<LocalDate, Int>> = emptyList(),
    val tiles: Tiles? = null,
    val same: SameCircuit? = null,
    val lastRun: CircuitRun? = null,
    val burnToday: Int? = null,
    val burnWeek: Int? = null,
    val burnDays: List<Int> = emptyList(),
    val walks: List<MealWalk> = emptyList(),
    val walksDone: Int = 0,
    val walksAll: Int = 0,
    val fasting: Fasting? = null,
    val food: FoodBalance? = null,
    val weight: WeightTrend? = null,
    val neat: NeatView? = null,
    val week: WeekNums? = null,
    val weekBefore: WeekNums? = null,
    val level: LevelUp? = null,
)

class BurnIn(
    val now: Long,
    val zone: ZoneId,
    val mins: Map<LocalDate, Minutes>,
    val days: List<DayRec>,
    val runs: List<CircuitRun>,
    val nudged: List<Nudged>,
    val meals: List<Long>,
    val mealCfg: MealCfg,
    val fasts: List<FastMark>,
    val food: List<Pair<Long, Int>>,
    val weighs: List<Pair<Long, Double>>,
    val target: Double?,
    val plan: Plan,
    val still: StillCfg,
    val band: BurnBand,
    val age: Int?,
    val tileTarget: Int = 8,
    val phoneMinutes: (LocalDate) -> IntArray? = { null },
    val marks: List<DoingMark> = emptyList(),
    val activeKcal: List<DayPoint> = emptyList(),
    val todayBurned: Double? = null,
    val todayFoodHc: Double? = null,
    val workouts: List<Workout> = emptyList(),
    val hcWeights: List<DayPoint> = emptyList(),
) {
    val today: LocalDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    fun dayStart(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    fun dateOf(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
}

object BurnMath {
    const val KCAL_PER_KG = 7_700.0

    // ------------------------------------------------------------ L5

    fun same(runs: List<CircuitRun>): SameCircuit? {
        val key = runs.filter { it.rise != null }.groupBy { it.key }.maxByOrNull { it.value.size }?.key ?: return null
        val rs = runs.filter { it.key == key && it.rise != null }.sortedBy { it.start }
        if (rs.size < 2) return null
        val k = min(5, max(1, rs.size / 3))
        val early = rs.take(k).map { it.rise!!.toDouble() }.average()
        val late = rs.takeLast(k).map { it.rise!!.toDouble() }.average()
        return SameCircuit(key, rs.map { it.start to it.rise!! }, if (rs.size >= 4) early else null, if (rs.size >= 4) late else null, rs.size)
    }

    // ------------------------------------------------------------ L6

    /** Steps per local hour of [d]: the band's minutes or the phone's (whichever counted more, never both added). */
    fun hourSteps(band: Minutes?, phone: IntArray?): IntArray = IntArray(24) { h ->
        val b = band?.steps?.let { s -> (h * 60 until min(s.size, h * 60 + 60)).sumOf { s[it] } } ?: 0
        val p = phone?.let { s -> (h * 60 until min(s.size, h * 60 + 60)).sumOf { max(0, s[it]) } } ?: 0
        max(b, p)
    }

    fun litOn(hours: IntArray, runs: List<CircuitRun>, d: LocalDate, fromH: Int, toH: Int, zone: ZoneId): List<HourTile> {
        val circuitHours = runs.filter { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() == d }.map { Instant.ofEpochMilli(it.start).atZone(zone).hour }.toSet()
        return (fromH until max(fromH + 1, toH)).map { h -> HourTile(h, hours.getOrElse(h) { 0 }, h in circuitHours) }
    }

    fun tiles(i: BurnIn, fromH: Int, toH: Int): Tiles {
        val today = i.today
        val tilesToday = litOn(hourSteps(i.mins[today], i.phoneMinutes(today)), i.runs, today, fromH, toH, i.zone)
        // streak: days in a row at the target, counting back from yesterday (today joins once it reaches the target)
        var streak = 0
        var d = today.minusDays(1)
        while (true) {
            val m = i.mins[d]
            if (m == null && i.runs.none { i.dateOf(it.start) == d }) break
            val lit = litOn(hourSteps(m, i.phoneMinutes(d)), i.runs, d, fromH, toH, i.zone).count { it.lit }
            if (lit < i.tileTarget) break
            streak++
            d = d.minusDays(1)
        }
        val litToday = tilesToday.count { it.lit }
        if (litToday >= i.tileTarget) streak++
        val weekFrom = today.minusDays(6)
        fun reps(rs: List<CircuitRun>): Map<String, Int> {
            val m = LinkedHashMap<String, Int>()
            for (r in rs) r.names.forEachIndexed { k, n -> m[n] = (m[n] ?: 0) + (r.reps.getOrNull(k) ?: 0) }
            return m
        }
        return Tiles(
            tilesToday, litToday, i.tileTarget, streak,
            reps(i.runs.filter { i.dateOf(it.start) == today }),
            reps(i.runs.filter { !i.dateOf(it.start).isBefore(weekFrom) }),
            reps(i.runs),
        )
    }

    // ------------------------------------------------------------ L7

    fun minutesIn(m: Minutes?, lo: Int, hi: Int): Int? = m?.hr?.count { it in lo..hi }

    // ------------------------------------------------------------ L8

    /** Taps on "ate", plus the set meal times on days without a tap within 90 minutes of them (when the nudge is on). */
    fun meals(taps: List<Long>, cfg: MealCfg, from: LocalDate, to: LocalDate, now: Long, zone: ZoneId): List<Pair<Long, Boolean>> {
        val out = taps.filter { it <= now }.map { it to true }.toMutableList()
        if (cfg.on) {
            var d = from
            while (!d.isAfter(to)) {
                for (m in cfg.times) {
                    val t = d.atStartOfDay(zone).toInstant().toEpochMilli() + m * 60_000L
                    if (t > now) continue
                    if (taps.none { abs(it - t) <= 90 * 60_000L }) out += t to false
                }
                d = d.plusDays(1)
            }
        }
        return out.sortedBy { it.first }
    }

    /**
     * L8: the walk after a meal is done when some 10 minutes in a row, starting 15 to 60 minutes after it, hold 800+
     * steps ([stepsAt]: steps in the minute starting at an epoch ms, null = unknown). Not known yet while that window is
     * still open, or when no minute of it has step data.
     */
    fun walk(meal: Long, tapped: Boolean, now: Long, stepsAt: (Long) -> Int?): MealWalk {
        var best = 0
        var known = false
        for (s in 15..60) {
            var sum = 0
            for (k in 0 until 10) {
                val v = stepsAt(meal + (s + k) * 60_000L)
                if (v != null) { known = true; sum += v }
            }
            best = max(best, sum)
        }
        val done = when {
            best >= 800 -> true
            now < meal + 70 * 60_000L -> null
            !known -> null
            else -> false
        }
        return MealWalk(meal, done, best, tapped)
    }

    /** L8: the next walk nudge (epoch ms) after [now]: 20 minutes after a tap, or after a set meal time with no tap near it. */
    fun nextMealNudge(taps: List<Long>, cfg: MealCfg, now: Long, zone: ZoneId): Long? {
        val tapNext = taps.map { it + 20 * 60_000L }.filter { it > now }.minOrNull()
        if (!cfg.on) return tapNext
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val planned = listOf(today, today.plusDays(1)).flatMap { d -> cfg.times.map { d.atStartOfDay(zone).toInstant().toEpochMilli() + it * 60_000L } }
            .filter { t -> t + 20 * 60_000L > now && taps.none { abs(it - t) <= 90 * 60_000L } }
            .map { it + 20 * 60_000L }.minOrNull()
        return listOfNotNull(tapNext, planned).minOrNull()
    }

    // ------------------------------------------------------------ L9

    fun fasting(marks: List<FastMark>, now: Long, zone: ZoneId): Fasting {
        val m = marks.filter { it.t <= now }.sortedBy { it.t }
        val fasts = ArrayList<Pair<Long, Long>>()
        for (k in m.indices) {
            if (m[k].first) continue
            val next = m.drop(k + 1).firstOrNull() ?: continue
            if (next.first) fasts += m[k].t to next.t
        }
        val since = m.lastOrNull()?.takeIf { !it.first }?.t
        val weekAgo = now - 7 * 86_400_000L
        val week = fasts.filter { it.second >= weekAgo }
        fun h(p: Pair<Long, Long>) = (p.second - p.first) / 3_600_000.0
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        fun dayOf(t: Long) = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        val windows = m.groupBy { dayOf(it.t) }.mapNotNull { (d, ms) ->
            val first = ms.firstOrNull { it.first }?.t ?: return@mapNotNull null
            val last = ms.lastOrNull { !it.first && it.t > first }?.t
            d to (first to last)
        }.toMap()
        val closed = windows.filterKeys { !it.isBefore(today.minusDays(6)) }.values.mapNotNull { (a, b) -> b?.let { (it - a) / 3_600_000.0 } }
        return Fasting(
            since, fasts, week.takeIf { it.isNotEmpty() }?.map(::h)?.average(), fasts.maxOfOrNull(::h),
            windows[today], closed.takeIf { it.isNotEmpty() }?.average(),
        )
    }

    /** L9: the next open or close of the planned eating window after [now] (epoch ms) and which it is. */
    fun nextWindowNudge(cfg: FastCfg, now: Long, zone: ZoneId): Pair<Long, Boolean>? {
        if (!cfg.buzz) return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return listOf(today, today.plusDays(1)).flatMap { d ->
            val s = d.atStartOfDay(zone).toInstant().toEpochMilli()
            listOf(s + cfg.open * 60_000L to true, s + cfg.close * 60_000L to false)
        }.filter { it.first > now }.minByOrNull { it.first }
    }

    // ------------------------------------------------------------ L10

    fun food(i: BurnIn): FoodBalance {
        val typedBy = i.food.groupBy { i.dateOf(it.first) }.mapValues { (_, v) -> v.sumOf { it.second }.toDouble() }
        val byDate = i.days.associateBy { it.date }
        fun gapOf(d: LocalDate): Gap {
            val typed = typedBy[d]
            val burned = if (d == i.today) i.todayBurned ?: byDate[d]?.kcal else byDate[d]?.kcal
            val hc = if (d == i.today) i.todayFoodHc ?: byDate[d]?.food else byDate[d]?.food
            return Gap(d, burned, typed ?: hc, typed != null)
        }
        val days = (1..7L).map { gapOf(i.today.minusDays(it)) }.reversed()
        val withGap = days.filter { it.gap != null }
        val sum = withGap.takeIf { it.isNotEmpty() }?.sumOf { it.gap!! }
        return FoodBalance(gapOf(i.today), days, sum, withGap.size, sum?.let { it / KCAL_PER_KG })
    }

    // ------------------------------------------------------------ L11

    /**
     * L11: weigh-ins (Health Connect's and typed; a typed one wins on its day) smoothed with a 10 % daily moving
     * average, as the daily number jumps with water. The rate per week is the slope of that line over the last 28 days
     * (3+ weigh-ins over 10+ days), and the date the target is reached at that rate (only when moving towards it).
     */
    fun weight(weighs: List<Weigh>, today: LocalDate, target: Double?): WeightTrend? {
        val byDay = weighs.groupBy { it.date }.mapValues { (_, v) -> v.firstOrNull { it.typed } ?: v.last() }
        if (byDay.isEmpty()) return null
        val first = byDay.keys.min()
        val trend = ArrayList<Pair<LocalDate, Double>>()
        var t: Double? = null
        var d = first
        while (!d.isAfter(today)) {
            val w = byDay[d]
            t = if (t == null) w?.kg else if (w != null) t + 0.1 * (w.kg - t) else t
            t?.let { trend += d to it }
            d = d.plusDays(1)
        }
        val recent = trend.filter { !it.first.isBefore(today.minusDays(27)) }
        val recentW = byDay.values.filter { !it.date.isBefore(today.minusDays(27)) }
        var perWeek: Double? = null
        if (recentW.size >= 3 && ChronoUnit.DAYS.between(recentW.minOf { it.date }, recentW.maxOf { it.date }) >= 10 && recent.size >= 2) {
            val xs = recent.map { ChronoUnit.DAYS.between(today, it.first).toDouble() }
            val ys = recent.map { it.second }
            val mx = xs.average()
            val my = ys.average()
            val sxx = xs.sumOf { (it - mx) * (it - mx) }
            if (sxx > 0) perWeek = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / sxx * 7
        }
        val latest = trend.lastOrNull()?.second
        var eta: LocalDate? = null
        if (target != null && latest != null && perWeek != null && abs(perWeek) >= 0.05) {
            val need = target - latest
            if (need * perWeek > 0) {
                val days = need / (perWeek / 7)
                if (days in 0.0..730.0) eta = today.plusDays(days.roundToInt().toLong())
            }
        }
        return WeightTrend(byDay.values.sortedBy { it.date }, trend, perWeek, latest, target, eta)
    }

    // ------------------------------------------------------------ L12

    /** L12 for one day: minutes with 20+ steps outside the band's workouts, plus circuit minutes; calories as labelled. */
    fun neat(d: LocalDate, m: Minutes?, workouts: List<Workout>, runs: List<CircuitRun>, active: Double?, zone: ZoneId): Neat? {
        if (m == null && active == null) return null
        val start = d.atStartOfDay(zone).toInstant()
        val dayWorkouts = workouts.filter { it.start.atZone(zone).toLocalDate() == d }
        val inWorkout = BooleanArray(1440)
        for (w in dayWorkouts) {
            val a = ((w.start.toEpochMilli() - start.toEpochMilli()) / 60_000).toInt().coerceIn(0, 1440)
            val b = ((w.end.toEpochMilli() - start.toEpochMilli()) / 60_000).toInt().coerceIn(0, 1440)
            for (k in a until b) inWorkout[k] = true
        }
        val moving = m?.steps?.indices?.count { it < 1440 && !inWorkout[it] && m.steps[it] >= 20 } ?: 0
        val circuitMin = runs.filter { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() == d }.sumOf { ((it.end - it.start) / 60_000).toInt() }
        val wk = dayWorkouts.mapNotNull { it.kcal }.sum()
        return Neat(d, moving + circuitMin, active?.let { max(0.0, it - wk) })
    }

    fun neatView(i: BurnIn): NeatView {
        val act = i.activeKcal.associate { it.date to it.value }
        val days = (0..28L).mapNotNull { k ->
            val d = i.today.minusDays(k)
            neat(d, i.mins[d], i.workouts, i.runs, act[d], i.zone)
        }.reversed()
        val past = days.filter { it.date.isBefore(i.today) }
        return NeatView(
            days.lastOrNull { it.date == i.today },
            days,
            past.filter { it.minutes > 0 }.takeIf { it.size >= 3 }?.map { it.minutes.toDouble() }?.average(),
            past.mapNotNull { it.kcal }.takeIf { it.size >= 3 }?.average(),
        )
    }

    // ------------------------------------------------------------ L13

    fun week(i: BurnIn, from: LocalDate, lo: Int?, hi: Int?): WeekNums {
        val to = from.plusDays(7)
        fun inWeek(t: Long) = i.dateOf(t).let { !it.isBefore(from) && it.isBefore(to) }
        val runs = i.runs.filter { inWeek(it.start) }
        val alerts = i.nudged.filter { it.kind == "still" && inWeek(it.t) }
        var answered = 0
        var ignored = 0
        var snoozed = 0
        for (a in alerts) {
            when {
                i.nudged.any { it.kind == "snooze" && it.t in a.t..(a.t + 15 * 60_000L) } -> snoozed++
                i.runs.any { it.start in a.t..(a.t + 15 * 60_000L) } || stepsAfter(i, a.t, 15) >= 100 -> answered++
                else -> ignored++
            }
        }
        val days = (0 until 7L).map { from.plusDays(it) }
        val sit = days.mapNotNull { d -> i.mins[d]?.let { m -> SitMath.blocks(m.hr, m.steps, skip = sleepSkip(i, d)).longest?.len } }.maxOrNull()
        val burn = if (lo != null && hi != null) days.mapNotNull { minutesIn(i.mins[it], lo, hi) }.takeIf { it.isNotEmpty() }?.sum() else null
        val f = fasting(i.fasts, i.dayStart(to) - 1, i.zone)
        val weekFasts = f.fasts.filter { inWeek(it.second) }
        val fastH = weekFasts.takeIf { it.isNotEmpty() }?.map { (it.second - it.first) / 3_600_000.0 }?.average()
        val byDate = i.days.associateBy { it.date }
        val typedBy = i.food.groupBy { i.dateOf(it.first) }.mapValues { (_, v) -> v.sumOf { it.second }.toDouble() }
        val gaps = days.mapNotNull { d -> val b = byDate[d]?.kcal; val e = typedBy[d] ?: byDate[d]?.food; if (b != null && e != null) e - b else null }
        val w = weight(weighsOf(i), to.minusDays(1), null)
        return WeekNums(
            from, runs.size, runs.sumOf { it.totalReps }, answered, ignored, snoozed, sit, burn, fastH,
            gaps.takeIf { it.isNotEmpty() }?.sum(), w?.trend?.lastOrNull { !it.first.isBefore(from) }?.second,
        )
    }

    private fun stepsAfter(i: BurnIn, t: Long, minutes: Int): Int {
        val d = i.dateOf(t)
        val m = i.mins[d]
        val phone = i.phoneMinutes(d)
        val k0 = ((t - i.dayStart(d)) / 60_000).toInt()
        var band = 0
        var ph = 0
        for (k in k0 until k0 + minutes) {
            band += m?.steps?.getOrNull(k) ?: 0
            ph += max(0, phone?.getOrNull(k) ?: 0)
        }
        return max(band, ph)
    }

    /** Minutes of [d] inside the band's sleep (the night that ended on it, the one that started on it, naps). */
    fun sleepSkip(i: BurnIn, d: LocalDate): (Int) -> Boolean {
        val byDate = i.days.associateBy { it.date }
        val start = i.dayStart(d)
        val ranges = listOfNotNull(byDate[d]?.night, byDate[d.plusDays(1)]?.night).plus(byDate[d]?.naps.orEmpty()).map {
            ((it.start.toEpochMilli() - start) / 60_000).toInt()..((it.end.toEpochMilli() - start) / 60_000).toInt()
        }
        return { k -> ranges.any { k in it } }
    }

    fun weighsOf(i: BurnIn): List<Weigh> =
        i.hcWeights.map { Weigh(it.date, it.value, false) } + i.days.mapNotNull { d -> d.weight?.let { Weigh(d.date, it, false) } } +
            i.weighs.map { Weigh(i.dateOf(it.first), it.second, true) }

    // ------------------------------------------------------------ L14

    /**
     * L14, our own rule: a week with 5+ circuits, all done in full, and a smaller average heart-rate rise than the week
     * before = 2 more reps on each exercise, or its harder version where there is one. A week with fewer than 3
     * circuits or under half of them done in full = a step back (2 reps fewer, at least 4, or the easier version).
     */
    fun level(runs: List<CircuitRun>, plan: Plan, now: Long): LevelUp? {
        val week = runs.filter { it.start in (now - 7 * 86_400_000L)..now }
        val before = runs.filter { it.start in (now - 14 * 86_400_000L) until (now - 7 * 86_400_000L) }
        if (runs.none { it.start < now - 7 * 86_400_000L } && week.size < 5) return null
        val full = week.count { it.complete }
        val riseNow = week.mapNotNull { it.rise }.takeIf { it.isNotEmpty() }?.average()
        val riseBefore = before.mapNotNull { it.rise }.takeIf { it.size >= 3 }?.average()
        if (week.size >= 5 && full == week.size && (riseBefore == null || (riseNow != null && riseNow < riseBefore))) {
            val ch = plan.items.map { e ->
                val h = Moves.harder(e.name)?.let { n -> Moves.of(n)?.copy(reps = e.reps) }
                e to (h ?: e.copy(reps = e.reps + if (e.timed) 10 else 2))
            }
            val why = "${week.size} circuits this week, all done in full" + (if (riseBefore != null && riseNow != null) ", heart rise ${riseNow.roundToInt()} against ${riseBefore.roundToInt()} bpm the week before" else "")
            return LevelUp(true, ch, why)
        }
        if (week.size < 3 || full * 2 < week.size) {
            val ch = plan.items.mapNotNull { e ->
                val easier = Moves.easier(e.name)?.let { n -> Moves.of(n)?.copy(reps = e.reps) }
                val down = easier ?: if (e.timed) e.copy(reps = max(15, e.reps - 10)) else e.copy(reps = max(4, e.reps - 2))
                if (down == e) null else e to down
            }
            return LevelUp(false, ch, "${week.size} circuits this week, $full in full")
        }
        return LevelUp(null, emptyList(), "${week.size} circuits this week, $full in full: keep this level")
    }

    // ------------------------------------------------------------ all of it

    fun compute(i: BurnIn): BurnIns {
        val today = i.today
        val lo = i.age?.let { i.band.lo(it) }
        val hi = i.age?.let { i.band.hi(it) }
        val mToday = i.mins[today]
        val nowMin = ((i.now - i.dayStart(today)) / 60_000).toInt()
        val vehicle = vehicleMinutes(i.marks, i.dayStart(today), i.now)
        val skip = sleepSkip(i, today)
        val sitting = mToday?.let { SitMath.blocks(it.hr, it.steps, min(nowMin + 1, it.size), { k -> skip(k) || k in vehicle }) }
        val sitDays = (1..7L).mapNotNull { k ->
            val d = today.minusDays(k)
            i.mins[d]?.let { m -> d to (SitMath.blocks(m.hr, m.steps, skip = sleepSkip(i, d)).longest?.len ?: 0) }
        }.reversed()
        val fromH = (i.still.offTo + 59) / 60
        val toH = if (i.still.offFrom > i.still.offTo) i.still.offFrom / 60 else 24
        val burnDays = if (lo != null && hi != null) (6 downTo 0L).map { minutesIn(i.mins[today.minusDays(it)], lo, hi) ?: 0 } else emptyList()
        val mealList = meals(i.meals, i.mealCfg, today.minusDays(6), today, i.now, i.zone)
        val walks = mealList.map { (t, tapped) -> walk(t, tapped, i.now) { at -> stepsMinute(i, at) } }
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return BurnIns(
            sitting = sitting,
            sitDays = sitDays,
            tiles = tiles(i, fromH, toH),
            same = same(i.runs),
            lastRun = i.runs.maxByOrNull { it.start },
            burnToday = if (lo != null && hi != null) minutesIn(mToday, lo, hi) else null,
            burnWeek = burnDays.takeIf { it.isNotEmpty() }?.sum(),
            burnDays = burnDays,
            walks = walks,
            walksDone = walks.count { it.done == true },
            walksAll = walks.count { it.done != null },
            fasting = fasting(i.fasts, i.now, i.zone),
            food = food(i),
            weight = weight(weighsOf(i), today, i.target),
            neat = neatView(i),
            week = week(i, monday.minusWeeks(1), lo, hi),
            weekBefore = week(i, monday.minusWeeks(2), lo, hi),
            level = level(i.runs, i.plan, i.now),
        )
    }

    /** Steps in the minute starting at [t]: the band's or the phone's, whichever counted more (null = neither knows). */
    fun stepsMinute(i: BurnIn, t: Long): Int? {
        val d = i.dateOf(t)
        val k = ((t - i.dayStart(d)) / 60_000).toInt()
        val b = i.mins[d]?.steps?.getOrNull(k)
        val p = i.phoneMinutes(d)?.getOrNull(k)?.takeIf { it >= 0 }
        return if (b == null && p == null) null else max(b ?: 0, p ?: 0)
    }

    /** Minutes of the day (from [dayStart]) spent in a vehicle by Activity Recognition. */
    fun vehicleMinutes(marks: List<DoingMark>, dayStart: Long, now: Long): Set<Int> {
        val s = marks.sortedBy { it.t }
        val out = HashSet<Int>()
        for (k in s.indices) {
            if (s[k].what != Doing.VEHICLE) continue
            val a = max(s[k].t, dayStart)
            val b = if (k + 1 < s.size) min(s[k + 1].t, now) else now
            var t = a
            while (t < b) { out += ((t - dayStart) / 60_000).toInt(); t += 60_000 }
        }
        return out
    }
}

/**
 * The phone's step counter readings as steps per minute of one local day (-1 = unknown). Readings up to 10 minutes
 * apart are spread evenly over the minutes between them; a longer gap stays unknown rather than guessed.
 */
object PhoneMinutes {
    fun of(samples: List<CounterSample>, d: LocalDate, zone: ZoneId): IntArray? {
        val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = start + 86_400_000L
        val s = samples.filter { it.t in (start - 600_000L)..end }.sortedBy { it.t }
        if (s.size < 2) return null
        val out = IntArray(1440) { -1 }
        var any = false
        for (k in 1 until s.size) {
            val a = s[k - 1]
            val b = s[k]
            if (b.t - a.t > 600_000L || b.t <= a.t) continue
            val inc = if (b.count >= a.count) b.count - a.count else b.count
            val m0 = ((a.t - start) / 60_000).toInt()
            val m1 = ((b.t - start) / 60_000).toInt()
            val n = max(1, m1 - m0)
            for (m in m0 until m0 + n) {
                if (m !in 0 until 1440) continue
                out[m] = max(0, out[m]) + (inc / n).toInt()
                any = true
            }
        }
        return if (any) out else null
    }
}

/** Formatting shared by the BURN cards. */
internal fun hours1(h: Double) = String.format(Locale.US, "%.1f", h)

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
        // 4.4 C18: no reps while the phone lies on a desk or sits in a bag
        if (armed && s2 > hi && tMs - lastRep >= gapMs && !PhonePlace.blocksReps()) {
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
        if (airborneUntil >= 0 && g > landG && tMs <= airborneUntil && tMs - lastRep >= gapMs && !PhonePlace.blocksReps()) {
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
        /** Round 5 P-88: the first waking hour (the hour the quiet time ends in counts). */
        fun wakeFromH(c: StillCfg): Int = c.offTo / 60
        /** Round 5 P-88: the hour after the last waking one (the hour the quiet time starts in counts; 24 = midnight). */
        fun wakeToH(c: StillCfg): Int = if (c.offFrom > c.offTo) (c.offFrom + 59) / 60 else 24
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
    /** 4.4 C18: the phone lies on a desk, so its stillness says nothing about you. */
    PHONE_DOWN("the phone is lying on a desk: only your band's steps can tell"),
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

    /**
     * 5.1.3: when the still alert's alarm next checks: the stretch's end, the snooze's end, and (the last check was held
     * back: off hours, Do Not Disturb, a recording, a circuit, asleep, the phone down) the time that check said to look
     * again ([heldUntil], StillNow.nextAt kept for the same stretch: the off hours' end, else 15 or 30 minutes on). Never
     * sooner than a minute. Before 5.1.3 a held-back check came back every minute all night, each time reading files and
     * the band's steps in the background.
     */
    fun nextCheck(start: Long, minutes: Int, snoozeUntil: Long, heldUntil: Long?, now: Long): Long =
        maxOf(start + minutes * 60_000L, snoozeUntil, heldUntil ?: 0L, now + 60_000L)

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
        // 4.4 C18: a phone seen lying on a desk inside this still stretch has not moved since; without the band's steps
        // nothing says whether its owner sat still
        if (bandSteps == null && PhonePlace.onDeskThrough(stillSince, now, Out.pref(SenseKeys.DESK))) return StillNow(false, Quiet.PHONE_DOWN, 0, now + 15 * 60_000L)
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
    /** 4.12 Q1: each counted rep's time per exercise, ms after [start] (from the sensor that counted it; empty for a timed
     *  exercise, a typed count and circuits kept before 4.12). */
    val repT: List<List<Int>> = emptyList(),
    /** 4.12 Q5: each exercise's work span (ms after [start]: from, to); rest is the time between them. Empty before 4.12. */
    val work: List<Pair<Int, Int>> = emptyList(),
) {
    val complete: Boolean get() = names.indices.all { (reps.getOrNull(it) ?: 0) >= (targets.getOrNull(it) ?: 0) }
    val rise: Int? get() = if (restHr != null && peakHr != null) peakHr - restHr else null
    /** The same exercises in any order count as the same circuit (reps may change with L14). */
    val key: String get() = names.sorted().joinToString("+")
    /** Reps of the counted exercises (a plank's seconds are not reps). */
    val totalReps: Int get() = names.indices.sumOf { if (Moves.of(names[it])?.timed == true) 0 else reps.getOrElse(it) { 0 } }

    fun line() = (listOf(start, end, names.joinToString("|") { Exercise.clean(it) }, reps.joinToString("|"), targets.joinToString("|"), restHr ?: "", peakHr ?: "", drop60 ?: "") +
        (if (repT.isEmpty() && work.isEmpty()) emptyList() else listOf(repT.joinToString("|") { it.joinToString(";") }, work.joinToString("|") { "${it.first};${it.second}" }))).joinToString(",")

    companion object {
        fun parse(s: String): CircuitRun? {
            val p = s.trim().split(',')
            if (p.size < 8) return null
            return try {
                CircuitRun(
                    p[0].toLong(), p[1].toLong(), p[2].split('|'), p[3].split('|').map { it.toInt() }, p[4].split('|').map { it.toInt() },
                    p[5].toIntOrNull(), p[6].toIntOrNull(), p[7].toIntOrNull(),
                    if (p.size > 8 && p[8].isNotEmpty()) p[8].split('|').map { g -> if (g.isEmpty()) emptyList() else g.split(';').map { it.toInt() } } else emptyList(),
                    if (p.size > 9 && p[9].isNotEmpty()) p[9].split('|').map { w -> w.split(';').let { it[0].toInt() to it[1].toInt() } } else emptyList(),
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

/**
 * 6.0 C-86 / P-57: THE hours-moved number, read by MOVE, the Move reminder card and its page. Of the day's waking-hour
 * tiles, "so far" = the hours already over, plus the hour you are in once it is lit (it cannot be missed yet); the rest are
 * "to come", never counted as missed. [nowMin] = minutes since the lived day's date began (DayClock: past 24:00 when the
 * day ends after midnight), so a 04:00 day end at 01:30 still reads its whole day. A past day is over: every hour so far.
 */
internal object HoursMoved {
    data class Now(val lit: Int, val soFar: Int, val toCome: Int, val fromMin: Int, val toMin: Int, val done: Set<Int>, val asleep: Int = 0) {
        /** "of 07:00 to 22:00 so far · 3 to come · 1 h asleep, not counted" (spaces, so a narrow line breaks between times, never inside one) */
        fun window(): String = "of ${Fmt.clock(fromMin)} to ${Fmt.clock(Math.floorMod(toMin, 1440))}" + (if (toCome > 0) " so far · $toCome to come" else "") +
            if (asleep > 0) " · $asleep h asleep, not counted" else ""
        /** "10 of 12"; round 5 C-123: "0" while no hour is over yet (a late wake at 13:35 is not "0 of 0") */
        fun count(): String = if (soFar == 0) "0" else "$lit of $soFar"
    }

    /** Round 4 C-65: an unlit hour in [asleep] (at least half of it inside a night or a nap) is neither moved nor missed. */
    fun of(tiles: List<HourTile>, nowMin: Int?, asleep: Set<Int> = emptySet(), cfg: StillCfg? = null): Now? {
        if (tiles.isEmpty()) return null
        val awake = tiles.filter { it.lit || it.hour !in asleep }
        val done = awake.filter { t -> nowMin == null || (t.hour + 1) * 60 <= nowMin || (t.lit && t.hour * 60 <= nowMin) }.map { it.hour }.toSet()
        // round 5 P-88: the window ends where the quiet time starts (22:30), its last hour counted whole
        val end = (tiles.last().hour + 1) * 60
        val to = cfg?.offFrom?.takeIf { cfg.offFrom > cfg.offTo && it in (end - 59) until end } ?: end
        // round 6 C-149: and starts where the quiet time ends (06:30 for quiet 23:00 to 06:30), its first hour counted whole
        val start = tiles.first().hour * 60
        val from = cfg?.offTo?.takeIf { cfg.offFrom > cfg.offTo && it in (start + 1) until (start + 60) } ?: start
        return Now(awake.count { it.lit && it.hour in done }, done.size, awake.size - done.size, from, to, done, tiles.size - awake.size)
    }

    /** Round 4 C-65: the clock hours of [d] (24+ = after midnight) with at least half the hour inside one of [sleeps]. */
    fun asleepHours(d: LocalDate, zone: ZoneId, hours: Iterable<Int>, sleeps: List<Sleep>): Set<Int> =
        if (sleeps.isEmpty()) emptySet() else hours.filter { h ->
            val a = d.atStartOfDay().plusHours(h.toLong()).atZone(zone).toInstant().epochSecond
            val b = a + 3600
            sleeps.sumOf { sl -> max(0L, min(b, sl.end.epochSecond) - max(a, sl.start.epochSecond)) } >= 1800
        }.toSet()

    /** The sleeps that can reach into [d]'s waking hours: the night it woke from, the next one (an early bedtime) and its naps. */
    fun sleepsOf(s: UiState, d: LocalDate, zone: ZoneId): List<Sleep> {
        val by = s.insight?.year.orEmpty().associateBy { it.date }
        val read = HcFresh.day(s, d, zone)
        val own = read?.let { r -> r.sleepStart?.let { a -> r.sleepEnd?.let { b -> Sleep(a, b, r.sleepMin ?: 0) } } }
        return listOfNotNull(by[d]?.night ?: own, by[d.plusDays(1)]?.night) + by[d]?.naps.orEmpty()
    }

    /** Minutes since the lived day's date began, for [of] (today only). */
    fun nowMin(clock: java.time.Clock): Int =
        java.time.Duration.between(DayClock.today(clock).atStartOfDay(clock.zone).toInstant(), clock.instant()).toMinutes().toInt()
}

data class Tiles(
    val tiles: List<HourTile>, val lit: Int, val target: Int, val streak: Int,
    val repsToday: Map<String, Int>, val repsWeek: Map<String, Int>, val repsAll: Map<String, Int>,
    /** 4.6 W2: tagged days inside the streak (frozen: they neither break nor extend it). */
    val frozen: Int = 0,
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
 * A8: watches the band's live heart rate. High while still: at or over [AlertCfg.highStill] for most of 2 minutes without
 * moving ([MoveGate] says what counts as moving). Low: at or under the floor for most of a minute; round 7 C-164: never
 * inside the usual sleep window ([AlertSleep]) and once per low stretch (a stretch ends when the rate has stayed over the
 * floor for [LOW_ENDS_S], round 11 P-131: a missing reading neither ends nor restarts that count; one that began asleep
 * is a sleeping low and gets no alert, also after the wake). Left the zone:
 * outside the chosen zone for 30 s after being in it. High while still and left the zone at most once every 10 minutes
 * each.
 *
 * Round 10 C-180: high and low needed the whole span UNBROKEN: one second on the other side of the line, or a reading
 * missing for 3 s (a contact flicker), started the count over, so an uneven fast rhythm clearly over the line (155-195 at
 * a 160 line, 88 % of seconds over) never alerted. Now each is a [Span]: it fires when the last [HIGH_S] (low: [LOW_S])
 * seconds hold at least [HIGH_N] ([LOW_N]) fresh readings and [SHARE_PCT] % of them are over the line (under the floor).
 * A missing reading never resets it; moving does (high), as asleep and a spent low stretch do (low); an alert starts it
 * over.
 *
 * Round 10, the review's term 2: it is fed once per engine tick (BurnCtl.cues), and the tick is not always once a second
 * (with the screen off a recording ticks on band packets at least 950 ms apart, so 1 or 2 s; a hold with no CPU lock ticks
 * only while the phone is awake), so a fixed [HIGH_N] ([LOW_N]) could never be reached at a 2-s tick. "Enough readings" is
 * now [enough]: [HIGH_N] or 5 in 6 of the ticks the window holds, whichever is fewer; the share is [share].
 */
class HeartWatch {
    companion object {
        /** Round 7 C-164: 10 minutes over the floor end a low stretch (a beat or two over it does not). */
        const val LOW_ENDS_S = 600L
        /** Round 10 C-180: the high alert's window, the fresh readings it needs in it, and the low alert's. */
        const val HIGH_S = 120L
        const val HIGH_N = 100
        const val LOW_S = 60L
        const val LOW_N = 50
        /** Round 10 C-180: the share of the window's readings that must be over the line (under the floor). */
        const val SHARE_PCT = 80
        /** Term 2: under this many readings in the window the share must also beat chance ([share]). */
        const val CHANCE_N = 45

        /**
         * Term 2: the window's [fresh] readings are enough among the [ticks] it holds (readings and ticks with none) over
         * [span] seconds: [need], or 5 in 6 of the ticks ([need] / [span]) when that is fewer. Once a second a full window
         * holds [span] + 1 ticks, so that is [need] exactly, as before; at a 2-s tick 51 of the high window's 61.
         */
        fun enough(fresh: Int, ticks: Int, span: Long, need: Int): Boolean = fresh >= need || fresh * span >= ticks.toLong() * need

        /**
         * [hits] of the window's [fresh] readings over the line (under the floor): [SHARE_PCT] %, and term 2: with fewer
         * than [CHANCE_N] readings (a tick slower than once a second) the hits must also beat half of them by 2 x the
         * square root of their number (4 standard errors; at [CHANCE_N] and over the 80 % already does), so an about-half
         * rhythm cannot alert on a few samples: 34 of 41 (80 % is 33), 27 of 31 (25), 23 of 25 (20), and under 20 readings
         * every one (the rule 5.2 had for the whole window).
         */
        fun share(hits: Int, fresh: Int): Boolean {
            if (fresh <= 0 || hits * 100 < fresh * SHARE_PCT) return false
            if (fresh >= CHANCE_N || hits == fresh) return true
            val d = 2 * hits - fresh
            return d > 0 && d * d >= 16 * fresh
        }
    }

    /**
     * Round 10 C-180: one alert's window. It opens at the first reading over the line ([add] with a hit) and holds the
     * engine's ticks of the last [span] seconds (round 11 C-182: and the last tick at or before their start): readings over
     * the line, readings not over it and (term 2, [gap]) ticks with no fresh reading. It is ready once open for the whole
     * [span] with [enough] readings, [share] of them hits. A span with no hit left closes at its next reading (the next hit
     * opens it afresh, so a rise after a quiet spell alerts a whole span later, as before).
     */
    private class Span(val span: Long, val need: Int) {
        private var from = -1L
        /** (second, 1 = a reading over the line, 0 = a reading not over it, -1 = a tick with no fresh reading) */
        private val q = ArrayDeque<Pair<Long, Int>>()
        private var hits = 0
        private var fresh = 0

        fun reset() { from = -1L; q.clear(); hits = 0; fresh = 0 }

        /**
         * Round 11 C-182: the last tick at or before the window's start stays in it (what it read held until the next tick):
         * after a pause in ticks (path C, no CPU lock) the readings before the pause still count, so the first reading after
         * it is never the whole window. Once a second (or at any tick that divides the span) that tick is the start itself.
         */
        private fun drop(sec: Long) {
            while (q.size >= 2 && q[1].first <= sec - span) {
                val k = q.removeFirst().second
                if (k >= 0) fresh--
                if (k == 1) hits--
            }
        }

        /** Term 2: a tick with no fresh reading counts among the window's ticks; it never closes or restarts the window. */
        fun gap(sec: Long) {
            if (from < 0) return
            q.addLast(sec to -1)
            drop(sec)
        }

        fun add(sec: Long, hit: Boolean): Boolean {
            if (from < 0) { if (!hit) return false; from = sec }
            q.addLast(sec to if (hit) 1 else 0)
            fresh++
            if (hit) hits++
            drop(sec)
            if (hits == 0) { reset(); return false }
            return sec - from >= span && enough(fresh, q.size, span, need) && share(hits, fresh)
        }
    }

    private val high = Span(HIGH_S, HIGH_N)
    private val low = Span(LOW_S, LOW_N)
    private var outFrom = -1L
    private var inZone = false
    /** Round 7 C-164: this low stretch had its alert (or began asleep); [overFrom] = since when the rate is over the floor. */
    private var lowSpent = false
    private var overFrom = -1L
    private val last = HashMap<Cue, Long>()

    /** [asleep]: inside the usual sleep window now (round 7 C-164: no low alert then). */
    fun feed(sec: Long, bpm: Int?, moving: Boolean, zones: Zones?, cfg: AlertCfg, asleep: Boolean = false): Cue? {
        if (!cfg.on) { high.reset(); low.reset(); outFrom = -1; lowSpent = false; overFrom = -1; return null }
        // round 10 C-180: moving starts the high window over, with or without a reading; asleep the low one
        if (moving) high.reset()
        if (asleep) low.reset()
        // a missing reading no longer restarts high or low (the zone and the low stretch's end count from fresh readings);
        // term 2: it counts as one of the windows' ticks; round 11 P-131: it neither ends nor restarts the low stretch's 10
        // minutes over the floor (only a reading at or under the floor restarts them)
        if (bpm == null) { high.gap(sec); low.gap(sec); outFrom = -1; return null }
        fun fire(c: Cue): Cue? {
            val l = last[c]
            if (l != null && sec - l < 600) return null
            last[c] = sec
            return c
        }
        val highNow = !moving && high.add(sec, bpm >= cfg.highStill)
        if (bpm <= cfg.floor) {
            overFrom = -1
            if (asleep) lowSpent = true
        } else {
            if (overFrom < 0) overFrom = sec
            if (sec - overFrom >= LOW_ENDS_S) lowSpent = false
        }
        val lowNow = if (asleep || lowSpent) { low.reset(); false } else low.add(sec, bpm <= cfg.floor)
        if (highNow) fire(Cue.HIGH_STILL)?.let { high.reset(); return it }
        if (lowNow) fire(Cue.LOW)?.let { low.reset(); lowSpent = true; return it }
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

/**
 * What counts as moving for "High while still". Before round 7: a recording, the phone's steps, a walk, run or ride, a
 * circuit ([stepsOrRide]). Round 7 C-163 added the recovery test measuring ([measuring]: "stay still for 2 minutes"), a
 * running heart test ([testing]) and the [AFTER_S] after an effort in zone 3 or above, so their own recovery test and the
 * cool-down after a run no longer alert.
 *
 * Round 8 C-174: C-163 took any beat in zone 3 or above as that effort, so a still body at 150, 155 or 180 bpm (a fast
 * rhythm, a fever, a panic attack) counted as moving for ever and never alerted, nor anything from 120 up without zones.
 * The heart rate alone is never movement now: the [AFTER_S] window opens only after real movement, that is steps or a
 * ride (or a recording or circuit) in zone 3 or above ([effortAt]: a walk at 100 bpm opens nothing), or the recovery
 * test or a heart test ([testAt]: C-163's own case, whatever the rate). A spin bike or weights session with none of
 * these alerts as a still body does; recording it keeps it quiet (the alerts page says so). Zone 3's floor is the zones'
 * own: the recovery test's effort line (Engine's recovery.effortMin), [NO_ZONES_BPM] without zones.
 */
class MoveGate {
    companion object {
        const val AFTER_S = 600L
        const val NO_ZONES_BPM = 120

        /** The lowest bpm of zone 3 (as the recovery test's effort line). */
        fun hardFrom(zones: Zones?): Int = zones?.bounds?.getOrNull(2) ?: NO_ZONES_BPM
    }

    /** The last second of movement in zone 3 or above (steps or a ride with a hard beat). */
    private var effortAt = Long.MIN_VALUE / 2
    /** The last second a recovery test that counts measured, or a heart test ran. */
    private var testAt = Long.MIN_VALUE / 2
    /** Round 9 C-178: the automatic test measuring now began within [AFTER_S] of real movement (null = none measuring). */
    private var autoNear: Boolean? = null

    /**
     * One second: [bpm] the live beat (null = none); [measuring] the recovery test measuring, [auto] when it began by itself.
     * Round 9 C-178: the automatic test starts on the heart rate alone (120 s in zone 3, then a dip), so a still, uneven
     * fast heart (150 ± 5, drifting, an irregular rhythm) measured again and again and each one counted as moving for
     * [AFTER_S]: one alert at 2 minutes, then none. It counts only when it began within [AFTER_S] of real movement in zone
     * 3 ([effortAt]: the cool-down after a run or a ride), decided when it begins; the test the user starts with the button
     * counts whatever the rate (C-163), and a heart test too.
     */
    fun moving(sec: Long, bpm: Int?, zones: Zones?, stepsOrRide: Boolean, measuring: Boolean, testing: Boolean, auto: Boolean = false): Boolean {
        if (stepsOrRide && bpm != null && bpm >= hardFrom(zones)) effortAt = sec
        autoNear = if (measuring && auto) autoNear ?: (sec - effortAt <= AFTER_S) else null
        val test = measuring && (!auto || autoNear == true)
        if (test || testing) testAt = sec
        return stepsOrRide || test || testing || sec - effortAt <= AFTER_S || sec - testAt <= AFTER_S
    }

    /** BurnCtl's second: [recov] the recovery test as the live card shows it (RecoveryDetector.view), null = none measuring. */
    fun live(sec: Long, bpm: Int?, zones: Zones?, stepsOrRide: Boolean, recov: RecoveryView?, testing: Boolean): Boolean =
        moving(sec, bpm, zones, stepsOrRide, measuring = recov != null, testing = testing, auto = recov?.auto == true)
}

/**
 * Round 7 C-164: the low alert rests in the usual sleep window, the one the wrist reminder uses (Pings, H13: tonight's
 * plan from bed to wake, 23:00 to 07:00 before there is a plan, Reminders.asleepNow); never a window of its own.
 */
object AlertSleep {
    const val BED_DEFAULT = 23 * 60
    const val WAKE_DEFAULT = 7 * 60

    fun asleep(t: Long, zone: ZoneId, plan: BedPlan?): Boolean =
        Reminders.asleepNow(t, zone, plan?.bedMin ?: BED_DEFAULT, plan?.wakeMin ?: WAKE_DEFAULT)
}

/**
 * Round 7 C-165: a running circuit goes on with the screen off in a pocket, as a pocket bench does: its tick (timed
 * exercises, rest, the 60-s cool-down drop) stays on behind the record service (the hub's hold, [WORDS]), its counting
 * sensor listens and the CPU stays awake. Battery rule: the hold ends with the circuit or at the cap, whichever comes
 * first. The cap = the plan's own length ([planMs]: each timed exercise's seconds, [REP_MS] allowed for each counted rep,
 * the rests and the cool-down minute) plus [MARGIN_MS], never over [MAX_MS]. Past the cap the circuit waits, as before,
 * for Air Live on screen.
 */
object CircuitHold {
    /** An allowance for one counted rep (slow pull-ups take 3 to 4 s), not a measurement. */
    const val REP_MS = 5_000L
    const val COOL_MS = 60_000L
    const val MARGIN_MS = 10 * 60_000L
    const val MAX_MS = 90 * 60_000L
    /** The record service's words while a circuit holds it. */
    const val WORDS = "Circuit"

    fun planMs(p: Plan): Long = p.items.sumOf { if (it.timed) it.reps * 1_000L else it.reps * REP_MS } +
        p.restS * 1_000L * max(0, p.items.size - 1) + COOL_MS

    fun capMs(p: Plan): Long = min(planMs(p) + MARGIN_MS, MAX_MS)

    /** True while [l] runs and its cap has not passed at [now]. */
    fun holds(l: CircuitLive?, now: Long): Boolean = l != null && now - l.startedAt < capMs(l.plan)

    /** The counting sensor listens in a set ([work]) on screen, or off screen while held. */
    fun listens(work: Boolean, visible: Boolean, held: Boolean): Boolean = work && (visible || held)

    /** The CPU lock: off screen while held (on screen the phone is awake anyway). */
    fun lock(visible: Boolean, held: Boolean): Boolean = held && !visible

    /** How long the CPU lock may last from [now]: to the cap, where it lets go by itself whatever else happens. */
    fun lockMs(l: CircuitLive, now: Long): Long = max(1_000L, l.startedAt + capMs(l.plan) - now)
}

/**
 * L7: the fat-burn band as a share of the maximum heart rate, 60-70 % unless changed. 6.0 C-58: the maximum in use
 * ([max]: the zones' own, a measured one when its switch is on), 220 - age only without one.
 */
data class BurnBand(val loPct: Int = 60, val hiPct: Int = 70) {
    fun maxHr(age: Int) = 220 - age
    fun lo(age: Int, max: Int? = null) = ((max ?: maxHr(age)) * loPct / 100.0).roundToInt()
    fun hi(age: Int, max: Int? = null) = ((max ?: maxHr(age)) * hiPct / 100.0).roundToInt()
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

/** L11: one weigh-in. 4.8: [t] = its time when known (typed ones and Health Connect's), [origin] = the app that saved it. */
data class Weigh(val date: LocalDate, val kg: Double, val typed: Boolean, val t: Long? = null, val origin: String? = null)

/** Round 5 C-102: [latest] = the last weigh-in; [trendKg] = the smoothed line's end ("Trend"); [perWeek] = the weigh-ins' own line. */
data class WeightTrend(val weighs: List<Weigh>, val trend: List<Pair<LocalDate, Double>>, val perWeek: Double?, val latest: Double?, val target: Double?, val eta: LocalDate?, val trendKg: Double? = null)

/** L12: movement outside workouts on one day: minutes moving, and the band's active calories minus its workouts' calories. */
data class Neat(val date: LocalDate, val minutes: Int, val kcal: Double?)

data class NeatView(val today: Neat?, val days: List<Neat>, val avgMin: Double?, val avgKcal: Double?)

/** L13: one week's numbers. */
data class WeekNums(
    val from: LocalDate, val circuits: Int, val reps: Int, val answered: Int, val ignored: Int, val snoozed: Int, val longestSit: Int?,
    val burnMin: Int?, val fastH: Double?, val gap: Double?, val weight: Double?,
    /** C-18: [gap] is the average a day over this many days with both numbers. */
    val gapDays: Int = 0,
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
    /** 6.0 C-58: the maximum heart rate in use (Zones.max), null = 220 - age. */
    val maxHr: Int? = null,
    val phoneMinutes: (LocalDate) -> IntArray? = { null },
    val marks: List<DoingMark> = emptyList(),
    val activeKcal: List<DayPoint> = emptyList(),
    val todayBurned: Double? = null,
    val todayFoodHc: Double? = null,
    val workouts: List<Workout> = emptyList(),
    val hcWeights: List<DayPoint> = emptyList(),
    /** 4.6 W2: tagged days (sick, injured, travel, festival, band off): the streak is frozen over them. */
    val tags: Set<LocalDate> = DayTags.now.keys,
    /** 4.8: Health Connect weigh-ins from any app (a smart scale), with times; from their first day on they replace the band
     *  app's daily points ([hcWeights], the days' weight). Null = not read (the old points only). */
    val scaleWeighs: ScaleWeighs? = null,
    /** 4.8 R10: the weigh-ins kept out of the trend (outside your weigh-in routine and not included), epoch ms. */
    val skipWeighs: Set<Long> = emptySet(),
    /** 4.8: food eaten a day from any app in Health Connect (the app with the most that day); used where nothing was typed. */
    val hcFood: Map<LocalDate, Double>? = null,
    /**
     * 5.2 V10 (B11): the hour the day ends (DayClock; 0 = midnight). The fat-loss day follows it: [today], [dateOf] and the
     * days' minutes ([mins], [phoneMinutes]: DayClock.padded, minutes from the date's midnight running on past 24:00 to the
     * day's end) are the day you lived; [dayStart] stays the date's midnight, so a minute index still reads as its clock time.
     */
    val end: Int = DayClock.endMin,
    /** 6.0 C-119: a day older than [mins] holds ([BurnMath.MINS_DAYS]), read only when the streak walks back that far. */
    val olderMins: (LocalDate) -> Minutes? = { null },
) {
    val today: LocalDate = DayClock.dayOfMs(now, zone, end)
    fun dayStart(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    fun dateOf(t: Long): LocalDate = DayClock.dayOfMs(t, zone, end)
}

object BurnMath {
    const val KCAL_PER_KG = 7_700.0

    /** 6.0 C-119: days of minutes Engine hands BurnIn (today and the 35 before it). */
    const val MINS_DAYS = 35L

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

    fun litOn(hours: IntArray, runs: List<CircuitRun>, d: LocalDate, fromH: Int, toH: Int, zone: ZoneId, end: Int = DayClock.endMin): List<HourTile> {
        // 5.2 V10 (B11): the circuits of the day you lived, at their clock hour
        val circuitHours = runs.filter { DayClock.dayOfMs(it.start, zone, end) == d }.map { Instant.ofEpochMilli(it.start).atZone(zone).hour }.toSet()
        return (fromH until max(fromH + 1, toH)).map { h -> HourTile(h, hours.getOrElse(h) { 0 }, h in circuitHours) }
    }

    fun tiles(i: BurnIn, fromH: Int, toH: Int): Tiles {
        val today = i.today
        val tilesToday = litOn(hourSteps(i.mins[today], i.phoneMinutes(today)), i.runs, today, fromH, toH, i.zone, i.end)
        // streak: days in a row at the target, counting back from yesterday (today joins once it reaches the target)
        var streak = 0
        var frozen = 0
        var held = 0
        var d = today.minusDays(1)
        val oldest = today.minusDays(400)
        while (d.isAfter(oldest)) {
            // 4.6 W2: a tagged day neither breaks nor extends the streak
            if (d in i.tags) { held++; d = d.minusDays(1); continue }
            // 6.0 C-119: past the days in [BurnIn.mins] the streak reads older days one by one, so it can pass 36
            val m = i.mins[d] ?: if (d.isBefore(today.minusDays(MINS_DAYS))) i.olderMins(d) else null
            if (m == null && i.runs.none { i.dateOf(it.start) == d }) break
            val lit = litOn(hourSteps(m, i.phoneMinutes(d)), i.runs, d, fromH, toH, i.zone, i.end).count { it.lit }
            if (lit < i.tileTarget) break
            streak++
            frozen += held; held = 0
            d = d.minusDays(1)
        }
        val litToday = tilesToday.count { it.lit }
        if (litToday >= i.tileTarget && today !in i.tags) streak++
        // Round 5 C-116: "this week" on the Circuit page is one week: from Monday, as "Push, pull and legs" counts it
        val weekFrom = today.minusDays(today.dayOfWeek.value - 1L)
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
            if (streak > 0) frozen else 0,
        )
    }

    // ------------------------------------------------------------ L7

    fun minutesIn(m: Minutes?, lo: Int, hi: Int): Int? = m?.hr?.count { it in lo..hi }

    // ------------------------------------------------------------ L8

    /** Taps on "ate", plus the set meal times on days without a tap within 90 minutes of them (when the nudge is on). */
    fun meals(taps: List<Long>, cfg: MealCfg, from: LocalDate, to: LocalDate, now: Long, zone: ZoneId, end: Int = DayClock.endMin): List<Pair<Long, Boolean>> {
        val out = taps.filter { it <= now }.map { it to true }.toMutableList()
        if (cfg.on) {
            var d = from
            while (!d.isAfter(to)) {
                for (m in cfg.times) {
                    // 5.2 V10 (B11): a set time before the day's end is that night's (01:00 with 04:00 set = after midnight)
                    val t = DayClock.clockOn(d, m, zone, end)
                    if (t > now) continue
                    if (taps.none { abs(it - t) <= 90 * 60_000L }) out += t to false
                }
                d = d.plusDays(1)
            }
        }
        return out.sortedBy { it.first }
    }

    /** L8 / 6.0 C-118: steps in 10 minutes that make a walk after a meal (the Move page note and the bingo task say the same). */
    const val WALK_STEPS = 800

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
            best >= WALK_STEPS -> true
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
        // C-50 f: the set meal times on the wall clock (midnight plus N minutes is an hour off on a clock-change day)
        val planned = listOf(today, today.plusDays(1)).flatMap { d -> cfg.times.map { WallClock.at(d, it, zone) } }
            .filter { t -> t + 20 * 60_000L > now && taps.none { abs(it - t) <= 90 * 60_000L } }
            .map { it + 20 * 60_000L }.minOrNull()
        return listOfNotNull(tapNext, planned).minOrNull()
    }

    // ------------------------------------------------------------ L9

    fun fasting(marks: List<FastMark>, now: Long, zone: ZoneId, end: Int = DayClock.endMin): Fasting {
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
        // 5.2 V10 (B11): an eating window belongs to the day you lived (a late close at 01:00 stays on the evening's day)
        val today = DayClock.dayOfMs(now, zone, end)
        fun dayOf(t: Long) = DayClock.dayOfMs(t, zone, end)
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
            return Gap(d, burned, typed ?: i.hcFood?.get(d) ?: hc, typed != null)
        }
        val days = (1..7L).map { gapOf(i.today.minusDays(it)) }.reversed()
        val withGap = days.filter { it.gap != null }
        val sum = withGap.takeIf { it.isNotEmpty() }?.sumOf { it.gap!! }
        return FoodBalance(gapOf(i.today), days, sum, withGap.size, sum?.let { it / KCAL_PER_KG })
    }

    // ------------------------------------------------------------ L11

    /** Round 6 C-102: each day's one weigh-in (a typed one wins on its day, else the day's last): Weight, All numbers and
     *  Week against week all read this, so a typed weigh-in is the day's weight everywhere. */
    fun dayWeighs(weighs: List<Weigh>): Map<LocalDate, Weigh> = weighs.groupBy { it.date }.mapValues { (_, v) -> v.firstOrNull { it.typed } ?: v.last() }

    /**
     * L11: weigh-ins (Health Connect's and typed; a typed one wins on its day) smoothed with a 10 % daily moving
     * average, as the daily number jumps with water (the Trend). Round 5 C-102: Latest is the last weigh-in; the rate per
     * week is the straight line through the weigh-ins of the last 28 days (3+ over 10+ days, ScaleMath.weighSlope, the
     * Plateau check's method), and the date the target is reached from the last weigh-in at that rate (only when moving
     * towards it).
     */
    fun weight(weighs: List<Weigh>, today: LocalDate, target: Double?): WeightTrend? {
        val byDay = dayWeighs(weighs)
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
        val recentW = byDay.values.filter { !it.date.isBefore(today.minusDays(27)) && !it.date.isAfter(today) }
        // round 5 C-102: ONE rate, the straight line through the weigh-ins themselves (ScaleMath.weighSlope, as the Plateau
        // check), never the lagging smoothed line's slope (it read -0.26 kg a week beside Plateau's -0.50)
        val perWeek = if (recentW.size >= 3 && ChronoUnit.DAYS.between(recentW.minOf { it.date }, recentW.maxOf { it.date }) >= 10)
            ScaleMath.weighSlope(weighs, today.minusDays(27), today)?.times(7) else null
        // round 5 C-102: Latest = the last weigh-in itself; the smoothed line's end is the Trend
        val latest = byDay.values.filter { !it.date.isAfter(today) }.maxByOrNull { it.date }?.kg
        var eta: LocalDate? = null
        if (target != null && latest != null && perWeek != null && abs(perWeek) >= 0.05) {
            val need = target - latest
            if (need * perWeek > 0) {
                val days = need / (perWeek / 7)
                if (days in 0.0..730.0) eta = today.plusDays(days.roundToInt().toLong())
            }
        }
        return WeightTrend(byDay.values.sortedBy { it.date }, trend, perWeek, latest, target, eta, trend.lastOrNull()?.second)
    }

    // ------------------------------------------------------------ L12

    /** L12 for one day: minutes with 20+ steps outside the band's workouts, plus circuit minutes; calories as labelled. */
    fun neat(d: LocalDate, m: Minutes?, workouts: List<Workout>, runs: List<CircuitRun>, active: Double?, zone: ZoneId, end: Int = DayClock.endMin): Neat? {
        if (m == null && active == null) return null
        // 5.2 V10 (B11): [m] is the day you lived from [d]'s midnight (DayClock.padded); workouts and circuits of that day
        val start = d.atStartOfDay(zone).toInstant()
        val dayWorkouts = workouts.filter { DayClock.dayOf(it.start, zone, end) == d }
        val len = max(1440, m?.size ?: 0)
        val inWorkout = BooleanArray(len)
        for (w in dayWorkouts) {
            val a = ((w.start.toEpochMilli() - start.toEpochMilli()) / 60_000).toInt().coerceIn(0, len)
            val b = ((w.end.toEpochMilli() - start.toEpochMilli()) / 60_000).toInt().coerceIn(0, len)
            for (k in a until b) inWorkout[k] = true
        }
        val moving = m?.steps?.indices?.count { it < len && !inWorkout[it] && m.steps[it] >= 20 } ?: 0
        val circuitMin = runs.filter { DayClock.dayOfMs(it.start, zone, end) == d }.sumOf { ((it.end - it.start) / 60_000).toInt() }
        val wk = dayWorkouts.mapNotNull { it.kcal }.sum()
        return Neat(d, moving + circuitMin, active?.let { max(0.0, it - wk) })
    }

    fun neatView(i: BurnIn): NeatView {
        val act = i.activeKcal.associate { it.date to it.value }
        val days = (0..28L).mapNotNull { k ->
            val d = i.today.minusDays(k)
            neat(d, i.mins[d], i.workouts, i.runs, act[d], i.zone, i.end)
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
        val f = fasting(i.fasts, DayClock.startMs(to, i.zone, i.end) - 1, i.zone, i.end)
        val weekFasts = f.fasts.filter { inWeek(it.second) }
        val fastH = weekFasts.takeIf { it.isNotEmpty() }?.map { (it.second - it.first) / 3_600_000.0 }?.average()
        val byDate = i.days.associateBy { it.date }
        val typedBy = i.food.groupBy { i.dateOf(it.first) }.mapValues { (_, v) -> v.sumOf { it.second }.toDouble() }
        val gaps = days.mapNotNull { d -> val b = byDate[d]?.kcal; val e = typedBy[d] ?: byDate[d]?.food; if (b != null && e != null) e - b else null }
        val w = weight(weighsOf(i), to.minusDays(1), null)
        return WeekNums(
            from, runs.size, runs.sumOf { it.totalReps }, answered, ignored, snoozed, sit, burn, fastH,
            // C-18: an average a day (weeks with different numbers of logged days compare), with the day count
            gaps.takeIf { it.isNotEmpty() }?.average(), w?.trend?.lastOrNull { !it.first.isBefore(from) }?.second, gaps.size,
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

    fun weighsOf(i: BurnIn): List<Weigh> = weighsFrom(
        i.scaleWeighs, i.hcWeights.map { Weigh(it.date, it.value, false) } + i.days.mapNotNull { d -> d.weight?.let { Weigh(d.date, it, false) } },
        i.weighs, i.skipWeighs, i.zone, i.end,
    )

    /**
     * 4.8: the weigh-ins the L11 trend uses: [scale] (any app, with times) from its first day on, the band app's daily points
     * ([legacy]) before it (or all of them when [scale] is null), and the typed ones; a weigh-in whose time is in [skip]
     * (R10: outside your routine, not included) is left out.
     */
    fun weighsFrom(scale: ScaleWeighs?, legacy: List<Weigh>, typed: List<Pair<Long, Double>>, skip: Set<Long>, zone: ZoneId, end: Int = DayClock.endMin): List<Weigh> {
        val old = if (scale == null) legacy else legacy.filter { it.date.isBefore(scale.from) }
        // 5.2 V10 (B11): a weigh-in belongs to the day you lived
        val hc = scale?.rows.orEmpty().sortedBy { it.t }.filter { it.t.toEpochMilli() !in skip }
            .map { Weigh(DayClock.dayOf(it.t, zone, end), it.v, false, it.t.toEpochMilli(), it.origin) }
        val mine = typed.filter { it.first !in skip }.map { Weigh(DayClock.dayOfMs(it.first, zone, end), it.second, true, it.first) }
        return old + hc + mine
    }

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
        return LevelUp(null, emptyList(), "${week.size} circuits this week, $full in full: keep this plan")
    }

    // ------------------------------------------------------------ all of it

    fun compute(i: BurnIn): BurnIns {
        val today = i.today
        val lo = i.age?.let { i.band.lo(it, i.maxHr) }
        val hi = i.age?.let { i.band.hi(it, i.maxHr) }
        val mToday = i.mins[today]
        val nowMin = ((i.now - i.dayStart(today)) / 60_000).toInt()
        val vehicle = vehicleMinutes(i.marks, i.dayStart(today), i.now)
        val skip = sleepSkip(i, today)
        val sitting = mToday?.let { SitMath.blocks(it.hr, it.steps, min(nowMin + 1, it.size), { k -> skip(k) || k in vehicle }) }
        val sitDays = (1..7L).mapNotNull { k ->
            val d = today.minusDays(k)
            i.mins[d]?.let { m -> d to (SitMath.blocks(m.hr, m.steps, skip = sleepSkip(i, d)).longest?.len ?: 0) }
        }.reversed()
        // round 5 P-88: an hour partly awake counts (quiet 22:30 to 07:00: the 22:00 hour is a waking hour), so no
        // half hour falls between the hours moved and the quiet time
        val fromH = StillCfg.wakeFromH(i.still)
        val toH = StillCfg.wakeToH(i.still)
        val burnDays = if (lo != null && hi != null) (6 downTo 0L).map { minutesIn(i.mins[today.minusDays(it)], lo, hi) ?: 0 } else emptyList()
        val mealList = meals(i.meals, i.mealCfg, today.minusDays(6), today, i.now, i.zone, i.end)
        val walks = mealList.map { (t, tapped) -> walk(t, tapped, i.now) { at -> stepsMinute(i, at) } }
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
            fasting = fasting(i.fasts, i.now, i.zone, i.end),
            food = food(i),
            weight = weight(weighsOf(i), today, i.target),
            neat = neatView(i),
            // round 6 P-101: the fat-loss week is WEEK's own 7 finished days (Week7) against the 7 before, as the story
            week = week(i, Week7.days(today, true).first(), lo, hi),
            weekBefore = week(i, Week7.before(today, true).first(), lo, hi),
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
    // critic C-5: a day is midnight to midnight in its zone (23 or 25 hours on a DST change), not always 1440 minutes
    fun of(samples: List<CounterSample>, d: LocalDate, zone: ZoneId): IntArray? =
        of(samples, d.atStartOfDay(zone).toInstant().toEpochMilli(), Minutes.minutesIn(d, zone))

    /**
     * 5.2 V10 (B11): the phone's steps a minute of the day you lived [d], from [d]'s midnight as DayClock.padded counts it (the
     * minutes before the day's end belong to the day before: -1). [end] 0 = [of] ([d]) itself.
     */
    fun lived(samples: List<CounterSample>, d: LocalDate, zone: ZoneId, end: Int = DayClock.endMin): IntArray? =
        if (end == 0) of(samples, d, zone)
        else of(samples, DayClock.startMs(d, zone, end), DayClock.minutesIn(d, zone, end))?.let { DayClock.padInts(it, d, zone, end, -1) }

    /** The phone's steps a minute over [len] minutes from [start] (5.2 V10: the day you lived; -1 = no count that minute). */
    fun of(samples: List<CounterSample>, start: Long, len: Int): IntArray? {
        val end = start + len * 60_000L
        val s = samples.filter { it.t in (start - 600_000L)..end }.sortedBy { it.t }
        if (s.size < 2) return null
        val out = IntArray(len) { -1 }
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
                if (m !in 0 until len) continue
                out[m] = max(0, out[m]) + (inc / n).toInt()
                any = true
            }
        }
        return if (any) out else null
    }
}

/** Formatting shared by the BURN cards. */
internal fun hours1(h: Double) = String.format(Locale.US, "%.1f", h)

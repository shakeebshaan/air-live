package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.7 "Experiments", fork X: test one habit at a time against your own normal days.
 * - N1 experiment builder: one habit, one number, a plan (7 normal days then 7 to 14 test days, A-B-A-B weeks, or coin-flip
 *   days); the result is the average of the kept test days minus the kept normal days, 2,000 shuffles of the day labels
 *   for how often chance alone gives that gap, and a 90 % bootstrap range of the gap. All random numbers are seeded from
 *   the experiment's id, so a result is the same every time it is worked out.
 * - N2 coin-flip days: each day's test or normal comes from a hash of (experiment, date), fixed for good.
 * - N3 each day ticked by data (quick log, band steps by the minute, the band's sleep start, the phone's screen use) and
 *   kept with its source; days not kept, not known or tagged (W2) are left out and counted.
 * - N4 three offers from your own data (the strongest link on What helps your sleep, the stillest waking hour, the worst
 *   night of the week); N5 the playbook of finished experiments; P8 the worst night of the week; U11's wins of the year.
 * Pure logic here (JVM tests); the part and its files in ExperimentsAndroid.kt, the screens in ClearExperiments.kt.
 */

// ---------------------------------------------------------------- habits (N1) and their checks (N3)

enum class HabitKind(val key: String) {
    NO_COFFEE("nocoffee"), WALK("walk"), PHONE("phone"), BED("bed"), NO_ALCOHOL("noalcohol"), NO_LATE_MEAL("nolatemeal"),
    WALK_HOUR("walkhour"), NO_LATE_MOVE("nolate"), OWN("own"),
    /** 4.8 R12: taking a medicine or supplement from your dose log ([ExpHabit.own] = its name). */
    DOSE("dose");

    companion object {
        fun of(k: String): HabitKind? = entries.firstOrNull { it.key == k }
    }
}

/**
 * One habit. [at]: BED = the latest sleep start in minutes after noon (660 = 23:00, as Insights.bedMin), WALK_HOUR = the
 * hour of the walk; [own] = the name of your own habit.
 */
data class ExpHabit(val kind: HabitKind, val at: Int = 0, val own: String = "") {
    val title: String
        get() = when (kind) {
            HabitKind.NO_COFFEE -> "No coffee after 2 pm"
            HabitKind.WALK -> "A 10-minute walk after dinner"
            HabitKind.PHONE -> "Phone out of the bedroom"
            HabitKind.BED -> if (at == BED_11) "Bed by 11" else "Bed by ${clockOfNoon(at)}"
            HabitKind.NO_ALCOHOL -> "No alcohol"
            HabitKind.NO_LATE_MEAL -> "No late meal"
            HabitKind.WALK_HOUR -> "A 10-minute walk at ${Fmt.clock(at * 60)}"
            HabitKind.NO_LATE_MOVE -> "A quiet evening"
            HabitKind.OWN -> own
            HabitKind.DOSE -> "Take $own"
        }

    /** N3: how the day is ticked, in plain words. */
    val how: String
        get() = when (kind) {
            HabitKind.NO_COFFEE -> "Checked by your quick log: no coffee logged from 14:00."
            HabitKind.WALK -> "Checked by your band's steps: 10 minutes or more at 60+ steps a minute between 18:00 (or the meal you log that evening) and 22:00."
            HabitKind.PHONE -> "Checked by the phone's screen use (Usage access): no screen on inside the band's night."
            HabitKind.BED -> "Checked by your band: the night that starts that evening begins before ${clockOfNoon(at)}."
            HabitKind.NO_ALCOHOL -> "Checked by your quick log: no alcohol logged that day."
            HabitKind.NO_LATE_MEAL -> "Checked by your quick log and meal taps: no meal logged from 21:00."
            HabitKind.WALK_HOUR -> "Checked by your band's steps: 10 minutes or more at 60+ steps a minute between ${Fmt.clock(at * 60)} and ${Fmt.clock(at * 60 + 60)}."
            HabitKind.NO_LATE_MOVE -> "Checked by your band's steps: under ${Fmt.count(LATE_STEPS)} steps from 20:00."
            HabitKind.OWN -> "Checked by your tap, not the sensors: say each test day whether you kept it."
            HabitKind.DOSE -> "Checked by your dose log, not the sensors: a dose of $own logged as taken that day."
        }

    /** A habit you do (a walk, an early bed): a normal day on which the sensors show it done anyway is left out. A habit of
     *  leaving something out: normal days are your usual life and are not checked. */
    val doing: Boolean get() = kind == HabitKind.WALK || kind == HabitKind.BED || kind == HabitKind.WALK_HOUR || kind == HabitKind.DOSE

    fun code(): String = "${kind.key}|$at|${own.replace('|', ' ')}"

    companion object {
        const val BED_11 = 660
        const val LATE_STEPS = 1500

        fun parse(s: String): ExpHabit? {
            val p = s.split('|')
            val k = HabitKind.of(p.getOrNull(0) ?: return null) ?: return null
            return ExpHabit(k, p.getOrNull(1)?.toIntOrNull() ?: 0, p.getOrNull(2).orEmpty())
        }

        /** The builder's habits, in its order (your own habit last). */
        val PRESETS: List<ExpHabit> = listOf(
            ExpHabit(HabitKind.NO_COFFEE), ExpHabit(HabitKind.WALK), ExpHabit(HabitKind.PHONE), ExpHabit(HabitKind.BED, BED_11),
            ExpHabit(HabitKind.NO_ALCOHOL), ExpHabit(HabitKind.NO_LATE_MEAL),
        )

        /** Your own habit's name: letters, digits, spaces and a few marks, 30 characters at most (null = nothing left). */
        fun ownName(raw: String): String? =
            raw.filter { it.isLetterOrDigit() || it == ' ' || it in "-'.:/" }.replace(Regex(" +"), " ").trim().take(30).trim().ifEmpty { null }
    }
}

/** The number an experiment is read against. [night]: read on the night that ends the next morning; else the day itself. */
enum class ExpOutcome(val key: String, val title: String, val unit: String, val up: Boolean, val night: Boolean) {
    DEEP("deep", "Deep sleep", "min", true, true),
    HRV("hrv", "HRV", "ms", true, true),
    REST("rest", "Resting heart rate", "bpm", false, true),
    STRESS("stress", "Stressed minutes", "min", false, false),
    SLEEP("sleep", "Sleep", "min", true, true);

    /** Day [day]'s value: the night that ends on [next]'s date (deep, sleep), [next]'s morning HRV and resting heart
     *  rate, or [day]'s own stressed minutes. */
    fun of(day: DayRec?, next: DayRec?): Double? = when (this) {
        DEEP -> next?.night?.deep?.toDouble()
        HRV -> next?.hrv
        REST -> next?.rest
        STRESS -> day?.stress?.toDouble()
        SLEEP -> next?.night?.asleep?.toDouble()
    }

    /** "+9 min", "−2 bpm", "+1 h 5 m" for sleep. */
    fun change(v: Double): String = if (this == SLEEP && abs(v) >= 60) (if (v < 0) "−" else "+") + Fmt.dur(abs(v).roundToInt()) else Fmt.change(v, 0, unit)
    fun value(v: Double): String = if (this == SLEEP) Fmt.dur(v.roundToInt()) else "${Fmt.num(v)} $unit"
    val lower: String get() = if (this == HRV) "HRV" else title.lowercase()

    /** "the night after" / "the day itself", for the pairing note. */
    val pairing: String get() = when (this) {
        DEEP -> "deep sleep of the night after the day"
        HRV -> "HRV the next morning"
        REST -> "resting heart rate the next day"
        STRESS -> "stressed minutes of the day itself"
        SLEEP -> "sleep of the night after the day"
    }

    companion object {
        fun of(k: String): ExpOutcome? = entries.firstOrNull { it.key == k }
    }
}

enum class PlanKind(val key: String) { BLOCK("block"), ABAB("abab"), COIN("coin") }

enum class Arm { NORMAL, TEST }

/** BLOCK: 7 normal days then [n] test days (7 to 14). ABAB: four 7-day blocks, normal, test, normal, test. COIN: [n] days
 *  (14, 21 or 28), each a coin flip (N2). */
data class ExpPlan(val kind: PlanKind, val n: Int = 14) {
    val total: Int get() = when (kind) {
        PlanKind.BLOCK -> NORMAL_DAYS + n.coerceIn(7, 14)
        PlanKind.ABAB -> 4 * BLOCK_DAYS
        PlanKind.COIN -> n.coerceIn(14, 28)
    }

    val words: String get() = when (kind) {
        PlanKind.BLOCK -> "$NORMAL_DAYS normal days, then ${n.coerceIn(7, 14)} test days"
        PlanKind.ABAB -> "Normal week, test week, normal week, test week"
        PlanKind.COIN -> "$total days, each a coin flip"
    }

    fun code(): String = "${kind.key}|$n"

    companion object {
        const val NORMAL_DAYS = 7
        /** A-B-A-B blocks of 7 days: each block holds every weekday once, so weekday habits cancel out. */
        const val BLOCK_DAYS = 7

        fun parse(s: String): ExpPlan? {
            val p = s.split('|')
            val k = PlanKind.entries.firstOrNull { it.key == p.getOrNull(0) } ?: return null
            return ExpPlan(k, p.getOrNull(1)?.toIntOrNull() ?: 14)
        }
    }
}

enum class Kept(val key: String) { KEPT("K"), NOT("N"), UNKNOWN("U") }

/** N3: a day's tick and where it came from ("band sleep start 22:48", "quick log", "your tap"). */
data class Tick(val kept: Kept, val src: String)

/** One experiment. Ticks are kept as they come in (the phone's night use is on the phone for 7 nights only). */
data class Experiment(
    val id: Long,
    val habit: ExpHabit,
    val outcome: ExpOutcome,
    val plan: ExpPlan,
    val start: LocalDate,
    val ticks: Map<LocalDate, Tick> = emptyMap(),
    /** Stopped before its last day. */
    val stopped: LocalDate? = null,
    /** Stored once the plan is over (or at Stop). */
    val result: ExpResult? = null,
    val done: LocalDate? = null,
) {
    val total: Int get() = plan.total
    val end: LocalDate get() = start.plusDays(total - 1L)
    val running: Boolean get() = result == null
    fun dayNo(d: LocalDate): Int = ChronoUnit.DAYS.between(start, d).toInt() + 1
    fun inPlan(d: LocalDate): Boolean = !d.isBefore(start) && !d.isAfter(stopped ?: end)
    fun armOf(d: LocalDate): Arm = ExpMath.arm(this, d)
}

/** The answer (N1). */
enum class ExpVerdict(val word: String) { HELPS("Helps"), NONE("No clear effect"), MORE("Needs more days"), AGAINST("Works against it") }

/** A result, worked out as days land and stored at the end. */
data class ExpResult(
    val verdict: ExpVerdict,
    val nTest: Int, val nNormal: Int,
    val testMean: Double?, val normalMean: Double?,
    /** Test minus normal. */
    val diff: Double?,
    /** The 90 % bootstrap range of [diff]. */
    val lo: Double?, val hi: Double?,
    /** Shuffles (of [SHUFFLES]) whose gap was as big as [diff] or bigger, either way; p = (n + 1) / (SHUFFLES + 1). */
    val beat: Int?, val p: Double?,
    /** Your usual spread of the number (Norm.sd); half of it is the "too small to matter" line. */
    val spread: Double?,
    val notKept: Int = 0, val unknown: Int = 0, val noReading: Int = 0, val tagged: Int = 0,
)

/** Where a day of the plan stands. */
enum class DayState(val word: String) {
    COUNTED("counted"), NOT_KEPT("not kept"), NOT_KNOWN("not known"), NO_READING("no reading"), TAGGED("tagged"),
    WAITING("waiting"), FUTURE("to come"),
}

data class ExpDay(val date: LocalDate, val arm: Arm, val tick: Tick?, val value: Double?, val state: DayState)

/** A running or stored experiment ready to draw: its days and its result now. */
data class ExpView(val days: List<ExpDay>, val result: ExpResult)

// ---------------------------------------------------------------- what the checks read

/** What the N3 checks read: day lines, the quick log, meal taps, band minutes, the phone's night use. */
class ExpCheckIn(
    val zone: ZoneId,
    val today: LocalDate,
    val byDate: Map<LocalDate, DayRec>,
    val habits: List<Pair<Long, String>> = emptyList(),
    val meals: List<Long> = emptyList(),
    val minutes: Map<LocalDate, Minutes> = emptyMap(),
    /** Usage access granted. */
    val usage: Boolean = false,
    /** The phone's use around each band night (NightUse.date = the night's end date). */
    val nights: List<NightUse> = emptyList(),
    /** The first night end date the phone's use covers (Android keeps a week). */
    val usageFrom: LocalDate? = null,
    /** Your taps for your own habit, by date. */
    val taps: Map<LocalDate, Boolean> = emptyMap(),
    /** 4.8 R12: the times each item's doses were taken, by the item's name. */
    val doses: Map<String, List<Long>> = emptyMap(),
)

object ExpMath {
    const val SHUFFLES = 2000
    const val MIN_DAYS = 5
    const val P_CUT = 0.05
    const val WALK_MIN = 10
    const val WALK_SPM = 60
    /** A day's data is given 2 days to arrive before it is "not known". */
    const val WAIT_DAYS = 2L

    // ------------------------------------------------------------ N2 the coin

    /** SplitMix64's finaliser: neighbouring inputs give unrelated outputs (java.util.Random's first draw does not). */
    fun mix(x0: Long): Long {
        var x = x0 + -0x61c8864680b583ebL
        x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
        x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
        return x xor (x ushr 31)
    }

    /** N2: the coin for [date] in experiment [id]: true = test day. The same every time it is asked. */
    fun coin(id: Long, date: LocalDate): Boolean = mix(id xor mix(date.toEpochDay())) < 0

    /**
     * Round 5 C-125: 14 free coin flips leave fewer than [MIN_DAYS] on one side 18 % of the time, so the experiment could
     * never finish. A coin plan started from [BALANCED_FROM] deals its days from a shuffled deck instead, half test and half
     * normal (21 days: 10 and 11), the order still random and fixed by the experiment's id. Older ones keep their coin, so
     * no day already lived changes side.
     */
    val BALANCED_FROM: LocalDate = LocalDate.of(2026, 12, 18)

    /**
     * Round 6 C-125: a coin plan started before [BALANCED_FROM] keeps the coin for the days lived before it, and deals the
     * days left from a deck that brings each side as near half of [total] as the days allow; so a plan with days left
     * can finish, and no lived day changes side. Returns (days lived on the coin, the deck for the rest).
     */
    fun topUp(id: Long, start: LocalDate, total: Int): Pair<Int, BooleanArray> {
        val lived = ChronoUnit.DAYS.between(start, BALANCED_FROM).toInt().coerceIn(0, total)
        val tests = (0 until lived).count { coin(id, start.plusDays(it.toLong())) }
        val rest = total - lived
        val want = (total / 2 - tests).coerceIn(0, rest)
        val l = BooleanArray(rest) { it < want }
        val r = Random(mix(id xor 0x5EED))
        for (i in rest - 1 downTo 1) { val j = r.nextInt(i + 1); val t = l[i]; l[i] = l[j]; l[j] = t }
        return lived to l
    }

    /** The deck for a [total]-day coin plan: true = test day; a Fisher-Yates shuffle seeded from [id]. */
    fun deck(id: Long, total: Int): BooleanArray {
        val l = BooleanArray(total) { it < total / 2 }
        val r = Random(mix(id))
        for (i in total - 1 downTo 1) { val j = r.nextInt(i + 1); val t = l[i]; l[i] = l[j]; l[j] = t }
        return l
    }

    fun arm(e: Experiment, d: LocalDate): Arm {
        val i = ChronoUnit.DAYS.between(e.start, d).toInt()
        return when (e.plan.kind) {
            PlanKind.BLOCK -> if (i < ExpPlan.NORMAL_DAYS) Arm.NORMAL else Arm.TEST
            PlanKind.ABAB -> if ((i / ExpPlan.BLOCK_DAYS) % 2 == 1) Arm.TEST else Arm.NORMAL
            PlanKind.COIN -> {
                val total = e.plan.total
                val test = when {
                    i !in 0 until total -> coin(e.id, d)
                    !e.start.isBefore(BALANCED_FROM) -> deck(e.id, total)[i]
                    else -> topUp(e.id, e.start, total).let { (lived, rest) -> if (i < lived) coin(e.id, d) else rest[i - lived] }
                }
                if (test) Arm.TEST else Arm.NORMAL
            }
        }
    }

    // ------------------------------------------------------------ N3 the checks

    private fun localOf(ms: Long, zone: ZoneId) = Instant.ofEpochMilli(ms).atZone(zone)

    /** The first run of [WALK_MIN]+ minutes at [WALK_SPM]+ steps a minute in [from, to) (minutes of the day); one slower
     *  minute inside a run is allowed (not counted); null = none. */
    fun walkRun(steps: IntArray, from: Int, to: Int): IntRange? {
        var start = -1
        var count = 0
        var gap = 0
        var last = -1
        for (i in max(0, from) until min(to, steps.size)) {
            if (steps[i] >= WALK_SPM) {
                if (start < 0) { start = i; count = 0 }
                count++; gap = 0; last = i
            } else if (start >= 0) {
                gap++
                if (gap > 1) {
                    if (count >= WALK_MIN) return start..last
                    start = -1; count = 0; gap = 0
                }
            }
        }
        return if (start >= 0 && count >= WALK_MIN) start..last else null
    }

    private fun worn(m: Minutes, from: Int, to: Int): Boolean = (max(0, from) until min(to, m.size)).any { m.hr[it] > 0 || m.steps[it] > 0 }

    /** "19:42–19:56" for a walk run (its last minute counted to its end). */
    fun runWords(r: IntRange): String = "${Fmt.clock(r.first)}–${Fmt.clock(r.last + 1)}"

    /**
     * N3: day [d] of [e] ticked by data; null = the data is not in yet (the day is not over, or the band or the phone may
     * still send it). Normal days of a habit you leave out are your usual life: not checked.
     */
    fun check(e: Experiment, d: LocalDate, i: ExpCheckIn): Tick? {
        val h = e.habit
        val arm = e.armOf(d)
        if (arm == Arm.NORMAL && !h.doing) return Tick(Kept.KEPT, "normal day, not checked")
        if (!d.isBefore(i.today)) return null
        val late = ChronoUnit.DAYS.between(d, i.today) > WAIT_DAYS
        val z = i.zone
        fun tapsOn(kind: (String) -> Boolean, test: (java.time.ZonedDateTime) -> Boolean) =
            i.habits.filter { (t, k) -> kind(k) && localOf(t, z).let { it.toLocalDate() == d && test(it) } }
        return when (h.kind) {
            HabitKind.NO_COFFEE -> {
                val c = tapsOn({ it == "coffee" }) { it.hour >= 14 }.minByOrNull { it.first }
                if (c != null) Tick(Kept.NOT, "coffee logged at ${Fmt.clock(localOf(c.first, z).toLocalTime())}")
                else Tick(Kept.KEPT, "quick log: no coffee from 14:00")
            }
            HabitKind.NO_ALCOHOL -> {
                val c = tapsOn({ it == "alcohol" }) { true }.minByOrNull { it.first }
                if (c != null) Tick(Kept.NOT, "alcohol logged at ${Fmt.clock(localOf(c.first, z).toLocalTime())}")
                else Tick(Kept.KEPT, "quick log: no alcohol")
            }
            HabitKind.NO_LATE_MEAL -> {
                val from = d.atTime(21, 0).atZone(z).toInstant().toEpochMilli()
                val to = d.plusDays(1).atTime(4, 0).atZone(z).toInstant().toEpochMilli()
                val q = i.habits.filter { (t, k) ->
                    (k == "late meal" && localOf(t, z).toLocalDate() == d) || (k == "meal" && t in from until to)
                }.map { it.first }
                val m = i.meals.filter { it in from until to }
                val first = (q + m).minOrNull()
                if (first != null) Tick(Kept.NOT, "meal logged at ${Fmt.clock(localOf(first, z).toLocalTime())}")
                else Tick(Kept.KEPT, "quick log and meal taps: nothing from 21:00")
            }
            HabitKind.WALK, HabitKind.WALK_HOUR -> {
                val m = i.minutes[d] ?: return if (late) Tick(Kept.UNKNOWN, "no band minutes that day") else null
                val (from, to) = if (h.kind == HabitKind.WALK_HOUR) h.at * 60 to h.at * 60 + 60 else {
                    val meal = i.meals.map { localOf(it, z) }.filter { it.toLocalDate() == d && it.hour * 60 + it.minute in 17 * 60..21 * 60 + 30 }
                        .minOfOrNull { it.hour * 60 + it.minute }
                    (meal ?: 18 * 60) to 22 * 60
                }
                val window = "${Fmt.clock(from)}–${Fmt.clock(to)}"
                if (!worn(m, from, to)) return if (late) Tick(Kept.UNKNOWN, "band off $window") else null
                val r = walkRun(m.steps, from, to)
                when {
                    arm == Arm.TEST && r != null -> Tick(Kept.KEPT, "band steps ${runWords(r)}")
                    arm == Arm.TEST -> Tick(Kept.NOT, "no 10-minute walk in band steps $window")
                    r != null -> Tick(Kept.NOT, "walked anyway ${runWords(r)}: a normal day left out")
                    else -> Tick(Kept.KEPT, "normal day: no walk in band steps $window")
                }
            }
            HabitKind.NO_LATE_MOVE -> {
                val m = i.minutes[d] ?: return if (late) Tick(Kept.UNKNOWN, "no band minutes that day") else null
                if (!worn(m, 20 * 60, 24 * 60)) return if (late) Tick(Kept.UNKNOWN, "band off from 20:00") else null
                val n = (20 * 60 until m.size).sumOf { m.steps[it] }
                if (n < ExpHabit.LATE_STEPS) Tick(Kept.KEPT, "band steps from 20:00: ${Fmt.count(n)}")
                else Tick(Kept.NOT, "band steps from 20:00: ${Fmt.count(n)}")
            }
            HabitKind.BED -> {
                val n = i.byDate[d.plusDays(1)]?.night ?: return if (late) Tick(Kept.UNKNOWN, "no band night") else null
                val bed = Insights.bedMin(n, z)
                val at = slClockWords(n, z)
                val before = bed < h.at
                when {
                    arm == Arm.TEST && before -> Tick(Kept.KEPT, "band sleep start $at")
                    arm == Arm.TEST -> Tick(Kept.NOT, "band sleep start $at")
                    before -> Tick(Kept.NOT, "asleep by $at anyway: a normal day left out")
                    else -> Tick(Kept.KEPT, "normal day: band sleep start $at")
                }
            }
            HabitKind.PHONE -> {
                if (!i.usage) return Tick(Kept.UNKNOWN, "needs Usage access")
                val end = d.plusDays(1)
                i.byDate[end]?.night ?: return if (late) Tick(Kept.UNKNOWN, "no band night") else null
                if (i.usageFrom == null || end.isBefore(i.usageFrom)) return if (late) Tick(Kept.UNKNOWN, "the phone keeps its use for a week only") else null
                val nu = i.nights.firstOrNull { it.date == end }
                when {
                    nu == null -> Tick(Kept.KEPT, "no screen use near the night")
                    nu.inBed >= 1 -> Tick(Kept.NOT, "screen on ${Fmt.dur(nu.inBed)} inside the night")
                    else -> Tick(Kept.KEPT, "no screen use inside the night")
                }
            }
            HabitKind.DOSE -> {
                val t = i.doses[h.own].orEmpty().filter { localOf(it, z).toLocalDate() == d }.minOrNull()
                when {
                    arm == Arm.TEST && t != null -> Tick(Kept.KEPT, "dose log: taken at ${Fmt.clock(localOf(t, z).toLocalTime())}")
                    arm == Arm.TEST -> Tick(Kept.NOT, "dose log: no dose taken")
                    t != null -> Tick(Kept.NOT, "taken anyway at ${Fmt.clock(localOf(t, z).toLocalTime())}: a normal day left out")
                    else -> Tick(Kept.KEPT, "normal day: no dose in the dose log")
                }
            }
            HabitKind.OWN -> when (i.taps[d]) {
                true -> Tick(Kept.KEPT, "your tap")
                false -> Tick(Kept.NOT, "your tap: not kept")
                null -> if (late) Tick(Kept.UNKNOWN, "not tapped") else null
            }
        }
    }

    private fun slClockWords(n: Sleep, z: ZoneId): String = Fmt.clock(n.start.atZone(z).toLocalTime())

    /** The ticks of [e] brought up to date: a new tick replaces the old; a day whose data is gone keeps its old tick. */
    fun tick(e: Experiment, i: ExpCheckIn): Experiment {
        val last = minOf(e.stopped ?: e.end, i.today.minusDays(1))
        if (last.isBefore(e.start)) return e
        val out = java.util.TreeMap(e.ticks)
        var d = e.start
        while (!d.isAfter(last)) {
            val t = check(e, d, i)
            if (t != null && !(t.kept == Kept.UNKNOWN && out[d]?.kept?.let { it != Kept.UNKNOWN } == true)) out[d] = t
            d = d.plusDays(1)
        }
        return if (out == e.ticks) e else e.copy(ticks = out)
    }

    // ------------------------------------------------------------ N1 the result

    /** Every day of the plan up to [today] with its tick, value and state (tagged days left out first). */
    fun days(e: Experiment, byDate: Map<LocalDate, DayRec>, tags: Set<LocalDate>, today: LocalDate): List<ExpDay> {
        val out = ArrayList<ExpDay>()
        val last = e.stopped ?: e.end
        var d = e.start
        while (!d.isAfter(last)) {
            val arm = e.armOf(d)
            val tick = e.ticks[d]
            val v = e.outcome.of(byDate[d], byDate[d.plusDays(1)])
            val valueDay = if (e.outcome.night) d.plusDays(1) else d
            val state = when {
                d.isAfter(today) || (d == today && tick == null) -> DayState.FUTURE
                d in tags || (e.outcome.night && valueDay in tags) -> DayState.TAGGED
                // round 5 C-117: today is not over: a day number ("Stressed minutes") is the day so far, so a kept day
                // waits for the day's end and never counts in the test as a whole day
                d == today && !e.outcome.night && tick?.kept != Kept.NOT && tick?.kept != Kept.UNKNOWN -> DayState.WAITING
                tick?.kept == Kept.NOT -> DayState.NOT_KEPT
                tick?.kept == Kept.UNKNOWN -> DayState.NOT_KNOWN
                tick == null -> DayState.WAITING
                v == null -> if (ChronoUnit.DAYS.between(valueDay, today) > WAIT_DAYS) DayState.NO_READING else DayState.WAITING
                else -> DayState.COUNTED
            }
            out += ExpDay(d, arm, tick, v, state)
            d = d.plusDays(1)
        }
        return out
    }

    /** The sample standard deviation (null under 2 values). */
    fun sd(v: List<Double>): Double? {
        if (v.size < 2) return null
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
    }

    /** Shuffles of the day labels (seeded) whose gap is at least |[gap]| either way. */
    fun shuffles(test: List<Double>, normal: List<Double>, gap: Double, seed: Long, n: Int = SHUFFLES): Int {
        val all = (test + normal).toDoubleArray()
        val k = test.size
        val r = Random(seed)
        val total = all.sum()
        var beat = 0
        val cut = abs(gap) - 1e-9
        repeat(n) {
            // a Fisher-Yates shuffle of the first k places is enough: those are the "test" days
            for (j in 0 until k) {
                val x = j + r.nextInt(all.size - j)
                val t = all[j]; all[j] = all[x]; all[x] = t
            }
            var s = 0.0
            for (j in 0 until k) s += all[j]
            val g = s / k - (total - s) / (all.size - k)
            if (abs(g) >= cut) beat++
        }
        return beat
    }

    /** The 90 % bootstrap range of the gap: each side resampled with replacement [n] times (seeded); 5th and 95th percentile. */
    fun range(test: List<Double>, normal: List<Double>, seed: Long, n: Int = SHUFFLES): Pair<Double, Double> {
        val r = Random(seed)
        val g = DoubleArray(n)
        for (b in 0 until n) {
            var a = 0.0
            repeat(test.size) { a += test[r.nextInt(test.size)] }
            var c = 0.0
            repeat(normal.size) { c += normal[r.nextInt(normal.size)] }
            g[b] = a / test.size - c / normal.size
        }
        g.sort()
        val l = g.toList()
        return Stats.pctl(l, 0.05) to Stats.pctl(l, 0.95)
    }

    /** Your usual spread of [o]: Norm.sd of the 60 days before [start] (tagged days left out, 7 values at least). */
    fun spread(o: ExpOutcome, byDate: Map<LocalDate, DayRec>, start: LocalDate, tags: Set<LocalDate>): Double? {
        val v = (1L..60L).mapNotNull { k ->
            val d = start.minusDays(k)
            if (d in tags) null else o.of(byDate[d], byDate[d.plusDays(1)])
        }
        return Stats.norm(v)?.sd
    }

    /**
     * N1: the result of [days]. No verdict under [MIN_DAYS] counted days on each side. p < [P_CUT]: Helps (the better way
     * for the number) or Works against it. Else No clear effect only when the likely range stays within half your usual
     * spread both ways; otherwise Needs more days.
     */
    fun result(e: Experiment, days: List<ExpDay>, spread: Double?): ExpResult {
        val t = days.filter { it.state == DayState.COUNTED && it.arm == Arm.TEST }.mapNotNull { it.value }
        val n = days.filter { it.state == DayState.COUNTED && it.arm == Arm.NORMAL }.mapNotNull { it.value }
        val notKept = days.count { it.state == DayState.NOT_KEPT }
        val unknown = days.count { it.state == DayState.NOT_KNOWN }
        val noReading = days.count { it.state == DayState.NO_READING }
        val tagged = days.count { it.state == DayState.TAGGED }
        val sp = spread ?: sd(t + n)
        if (t.size < 2 || n.size < 2) return ExpResult(
            ExpVerdict.MORE, t.size, n.size, t.takeIf { it.isNotEmpty() }?.average(), n.takeIf { it.isNotEmpty() }?.average(),
            null, null, null, null, null, sp, notKept, unknown, noReading, tagged,
        )
        val diff = t.average() - n.average()
        val beat = shuffles(t, n, diff, e.id)
        val p = (beat + 1.0) / (SHUFFLES + 1.0)
        val (lo, hi) = range(t, n, e.id + 1)
        val enough = t.size >= MIN_DAYS && n.size >= MIN_DAYS
        val v = when {
            !enough -> ExpVerdict.MORE
            p < P_CUT -> if ((diff > 0) == e.outcome.up) ExpVerdict.HELPS else ExpVerdict.AGAINST
            sp != null && lo > -sp / 2 && hi < sp / 2 -> ExpVerdict.NONE
            else -> ExpVerdict.MORE
        }
        return ExpResult(v, t.size, n.size, t.average(), n.average(), diff, lo, hi, beat, p, sp, notKept, unknown, noReading, tagged)
    }

    /** The view of [e] now (a stored experiment keeps its stored result). */
    fun view(e: Experiment, byDate: Map<LocalDate, DayRec>, tags: Set<LocalDate>, today: LocalDate): ExpView {
        val days = days(e, byDate, tags, today)
        return ExpView(days, e.result ?: result(e, days, spread(e.outcome, byDate, e.start, tags)))
    }

    /** The plan is over and its last night had [WAIT_DAYS] days to sync: store the result. */
    fun finishIfDue(e: Experiment, byDate: Map<LocalDate, DayRec>, tags: Set<LocalDate>, today: LocalDate): Experiment {
        if (!e.running || ChronoUnit.DAYS.between(e.end, today) < WAIT_DAYS) return e
        return e.copy(result = view(e, byDate, tags, today).result, done = today)
    }

    /** Stop [e] on [today]: its result so far is stored as not finished. */
    fun stop(e: Experiment, byDate: Map<LocalDate, DayRec>, tags: Set<LocalDate>, today: LocalDate): Experiment {
        if (!e.running) return e
        val s = e.copy(stopped = maxOf(e.start, minOf(e.end, today.minusDays(1))))
        return s.copy(result = view(s, byDate, tags, today).result, done = today)
    }

    // ------------------------------------------------------------ words

    /** "Helps: deep sleep +9 min (likely +3 to +15 min) over 12 test and 7 normal days". */
    fun line(e: Experiment, r: ExpResult): String {
        val o = e.outcome
        val days = "${r.nTest} test and ${r.nNormal} normal day${if (r.nNormal == 1) "" else "s"}"
        val likely = if (r.lo != null && r.hi != null) " (likely ${o.change(r.lo)} to ${o.change(r.hi)})" else ""
        return when (r.verdict) {
            ExpVerdict.HELPS -> "Helps: ${o.lower} ${o.change(r.diff!!)}$likely over $days"
            ExpVerdict.AGAINST -> "Works against it: ${o.lower} ${o.change(r.diff!!)}$likely over $days"
            ExpVerdict.NONE -> "No clear effect on ${o.lower}: ${o.change(r.diff!!)}$likely over $days"
            ExpVerdict.MORE ->
                if (r.diff != null) "Needs more days: ${o.lower} ${o.change(r.diff)} so far$likely over $days"
                else "Needs more days: $days counted so far, $MIN_DAYS of each needed"
        }
    }

    /** "Chance alone gave a gap this big in 64 of 2,000 shuffles (p = 0.032)". */
    fun chanceWords(r: ExpResult): String? {
        val b = r.beat ?: return null
        return "Chance alone gave a gap this big in ${Fmt.count(b)} of ${Fmt.count(SHUFFLES)} shuffles (${Chance.pWords(r.p!!)})"
    }

    /** "2 not kept, 1 not known, 1 tagged left out" (null when nothing was left out). */
    fun leftOut(r: ExpResult): String? = listOfNotNull(
        r.notKept.takeIf { it > 0 }?.let { "$it not kept" },
        r.unknown.takeIf { it > 0 }?.let { "$it not known" },
        r.noReading.takeIf { it > 0 }?.let { "$it with no reading" },
        r.tagged.takeIf { it > 0 }?.let { "$it tagged" },
    ).takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "$it left out" }

    /** W11-style: the sum behind the result, step by step. */
    fun sum(e: Experiment, r: ExpResult): List<String> {
        val o = e.outcome
        val out = ArrayList<String>()
        r.testMean?.let { out += "Test days counted: ${r.nTest}, average ${o.value(it)}" }
        r.normalMean?.let { out += "Normal days counted: ${r.nNormal}, average ${o.value(it)}" }
        if (r.diff != null && r.testMean != null && r.normalMean != null) out += "Gap: ${o.value(r.testMean)} − ${o.value(r.normalMean)} = ${o.change(r.diff)}"
        chanceWords(r)?.let { out += "$it: the test and normal labels shuffled over the same days" }
        if (r.lo != null && r.hi != null) out += "Likely range: 90 % of ${Fmt.count(SHUFFLES)} resampled gaps fall between ${o.change(r.lo)} and ${o.change(r.hi)}"
        r.spread?.let { out += "Your usual spread: ${o.value(it)}; a change under half of it (${o.value(it / 2)}) is too small to matter" }
        leftOut(r)?.let { out += it.replaceFirstChar { c -> c.uppercase() } }
        out += "Rule: $MIN_DAYS counted days on each side, p under ${P_CUT}"
        return out
    }

    // ------------------------------------------------------------ N4 offers

    data class Offer(val habit: ExpHabit, val outcome: ExpOutcome, val plan: ExpPlan, val why: String)

    private fun linkHabit(l: Link): ExpHabit? {
        val better = l.yes > l.no
        val f = l.factor
        return when {
            f == "coffee after 3 pm" -> if (!better) ExpHabit(HabitKind.NO_COFFEE) else null
            f == "alcohol" -> if (!better) ExpHabit(HabitKind.NO_ALCOHOL) else null
            f == "a late meal" -> if (!better) ExpHabit(HabitKind.NO_LATE_MEAL) else null
            f == "late activity" -> if (!better) ExpHabit(HabitKind.NO_LATE_MOVE) else null
            f.startsWith("bed before ") -> if (better) bedAt(f.removePrefix("bed before "))?.let { ExpHabit(HabitKind.BED, it) } else null
            f.endsWith("+ steps") -> if (better) ExpHabit(HabitKind.WALK) else null
            f == "a workout day" -> ExpHabit(HabitKind.OWN, own = if (better) "A workout" else "No workout")
            f == "a nap" -> ExpHabit(HabitKind.OWN, own = if (better) "A nap" else "No nap")
            else -> null
        }
    }

    /** "23:10" -> minutes after noon (660 = 23:00); null when it does not read. */
    fun bedAt(hhmm: String): Int? {
        val p = hhmm.trim().split(':')
        val h = p.getOrNull(0)?.toIntOrNull() ?: return null
        val m = p.getOrNull(1)?.toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        val x = h * 60 + m
        return if (h >= 12) x - 720 else x + 720
    }

    /** The waking hour (9:00 to 20:00) with the fewest steps on average over the weekdays of the F9 grid (4 weekdays at least). */
    fun stillHour(w: WeekGrid?): Pair<Int, Double>? {
        w ?: return null
        var best: Pair<Int, Double>? = null
        for (h in 9..20) {
            val v = w.steps.mapNotNull { it.getOrNull(h) }
            if (v.size < 4) continue
            val m = v.average()
            if (best == null || m < best.second) best = h to m
        }
        return best
    }

    /**
     * N4: up to three offers: the strongest passing link on What helps your sleep (mapped to a habit when one fits), your
     * stillest waking hour, and your worst night of the week (a regular bedtime against your sleep). Habits in [skip] (the
     * running one, those answered in the last 6 months: [answered]) are not offered.
     */
    fun offers(helps: Helps?, week: WeekGrid?, worst: WorstNights?, skip: Set<ExpHabit> = emptySet()): List<Offer> {
        val out = ArrayList<Offer>()
        val plan = ExpPlan(PlanKind.BLOCK, 14)
        helps?.links.orEmpty()
            .sortedWith(compareByDescending<Link> { abs(it.yes - it.no) / max(1.0, abs(it.no)) }.thenByDescending { it.nYes + it.nNo })
            .firstNotNullOfOrNull { l -> linkHabit(l)?.takeIf { it !in skip }?.let { l to it } }
            ?.let { (l, h) ->
                val o = if (l.outcome == "deep sleep") ExpOutcome.DEEP else ExpOutcome.HRV
                val what = if (o == ExpOutcome.DEEP) "deep sleep" else "HRV the next morning"
                out += Offer(h, o, plan, "Your strongest link on What helps your sleep: $what ${Fmt.num(l.yes)} ${l.unit} after ${linkWords(l.factor)} against ${Fmt.num(l.no)} without (${l.nYes} and ${l.nNo} nights). A link, not yet a cause: the test tells.")
            }
        stillHour(week)?.let { (h, steps) ->
            out += Offer(ExpHabit(HabitKind.WALK_HOUR, h), ExpOutcome.HRV, plan,
                "Your stillest waking hour: ${Fmt.clock(h * 60)} to ${Fmt.clock(h * 60 + 60)}, ${Fmt.count(steps)} steps on average (${week!!.days} days).")
        }
        if (worst?.worst != null && worst.standsOut && worst.bedMed != null) {
            val at = ((worst.bedMed + 7) / 15) * 15
            out += Offer(ExpHabit(HabitKind.BED, at), ExpOutcome.SLEEP, plan,
                "Your worst night: ${worst.line()} (${worst.weeks} weeks). A regular bedtime, by your usual ${clockOfNoon(at)}, is the first thing to test.")
        }
        return out.distinctBy { it.habit }.filter { it.habit !in skip }
    }

    /** Habits not offered again: the running one and those with an answer (works, no effect, against) under 6 months old. */
    fun answered(list: List<Experiment>, today: LocalDate): Set<ExpHabit> = list.filter { e ->
        e.running || (shelf(e).let { it != null && it != Shelf.OPEN } && !stale(e, today))
    }.map { it.habit }.toSet()

    private fun linkWords(f: String): String = when {
        f == "a workout day" -> "workout days"
        f.startsWith("bed before ") -> "nights in bed before ${f.removePrefix("bed before ")}"
        f == "a late meal" -> "a late meal"
        f == "a nap" -> "days with a nap"
        f.endsWith("+ steps") -> "days with ${f.removeSuffix(" steps")} steps"
        else -> "days with $f"
    }

    // ------------------------------------------------------------ N5 playbook, U11

    enum class Shelf(val title: String) { WORKS("Works for you"), AGAINST("Works against you"), NONE("No effect"), OPEN("Not finished") }

    fun shelf(e: Experiment): Shelf? {
        val r = e.result ?: return null
        return when {
            e.stopped != null && r.verdict != ExpVerdict.HELPS && r.verdict != ExpVerdict.AGAINST -> Shelf.OPEN
            r.verdict == ExpVerdict.HELPS -> Shelf.WORKS
            r.verdict == ExpVerdict.AGAINST -> Shelf.AGAINST
            r.verdict == ExpVerdict.NONE -> Shelf.NONE
            else -> Shelf.OPEN
        }
    }

    /** N5: an answer older than 6 months is offered for a re-test. */
    fun stale(e: Experiment, today: LocalDate): Boolean = e.done != null && e.done.plusMonths(6).isBefore(today)

    fun monthWord(d: LocalDate): String = d.month.getDisplayName(TextStyle.FULL, Locale.UK)

    /** U11: "No coffee after 2 pm: deep sleep +9 min, May". */
    fun yearWins(list: List<Experiment>, year: Int): List<String> = list
        .filter { it.result?.verdict == ExpVerdict.HELPS && it.result.diff != null && it.done != null && it.done.year == year }
        .sortedBy { it.done }
        .map { e -> "${e.habit.title}: ${e.outcome.lower} ${e.outcome.change(e.result!!.diff!!)}, ${monthWord(e.done!!)}" }
}

// ---------------------------------------------------------------- P8 worst night of the week

/** One weekday's nights (the weekday of the evening each night starts). [bed] = median bedtime, minutes after noon. */
data class WdRow(val dow: DayOfWeek, val n: Int, val sleep: Double?, val score: Double?, val scoreN: Int, val bed: Int?)

data class WorstNights(
    val rows: List<WdRow>,
    val worst: WdRow?,
    /** The worst weekday's average minus the average of every other night. */
    val diff: Double?,
    val nights: Int,
    val weeks: Int,
    /** Median bedtime over all the nights, minutes after noon. */
    val bedMed: Int?,
) {
    val standsOut: Boolean get() = diff != null && diff <= -WorstNight.STANDS_OUT

    /** "Sunday nights: 52 min less than your other nights". */
    fun line(): String? {
        val w = worst ?: return null
        val d = diff ?: return null
        return "${WorstNight.dayWord(w.dow)} nights: ${Fmt.dur((-d).roundToInt())} less than your other nights"
    }
}

object WorstNight {
    const val WEEKS = 8
    /** A weekday needs this many nights to count. */
    const val MIN = 4
    /** Minutes less than the other nights before a weekday is named. */
    const val STANDS_OUT = 10.0

    fun dayWord(d: DayOfWeek): String = d.getDisplayName(TextStyle.FULL, Locale.UK)

    /** The evening a night starts on (a night starting after midnight belongs to the evening before). */
    fun evening(n: Sleep, zone: ZoneId): LocalDate {
        val z = n.start.atZone(zone)
        return if (z.hour >= 12) z.toLocalDate() else z.toLocalDate().minusDays(1)
    }

    /**
     * P8: sleep length, sleep score ([scores] by the night's end date, where kept) and bedtime by the weekday of the evening
     * over the last [WEEKS] weeks; a weekday counts from [MIN] nights. Tagged days (the night's end date or its evening)
     * are left out.
     */
    fun of(days: List<DayRec>, scores: Map<LocalDate, Double>, today: LocalDate, zone: ZoneId, skip: Set<LocalDate>): WorstNights {
        val from = today.minusDays(WEEKS * 7L - 1)
        val nights = days.filter { it.night != null && !it.date.isBefore(from) && !it.date.isAfter(today) && it.date !in skip }
            .filter { evening(it.night!!, zone) !in skip }
        val by = nights.groupBy { evening(it.night!!, zone).dayOfWeek }
        val rows = DayOfWeek.entries.map { dow ->
            val l = by[dow].orEmpty()
            val sc = l.mapNotNull { scores[it.date] }
            WdRow(
                dow, l.size, l.takeIf { it.isNotEmpty() }?.map { it.night!!.asleep.toDouble() }?.average(),
                sc.takeIf { it.isNotEmpty() }?.average(), sc.size,
                Insights.usualOf(l.map { Insights.bedMin(it.night!!, zone) }), // 6.0 C-62: on the circular run, never wrapped at noon
            )
        }
        val ok = rows.filter { it.n >= MIN && it.sleep != null }
        val worst = if (ok.size >= 2) ok.minBy { it.sleep!! } else null
        val others = worst?.let { w -> nights.filter { evening(it.night!!, zone).dayOfWeek != w.dow }.map { it.night!!.asleep.toDouble() } }.orEmpty()
        val diff = if (worst != null && others.isNotEmpty()) worst.sleep!! - others.average() else null
        val weeks = if (nights.isEmpty()) 0 else ((ChronoUnit.DAYS.between(nights.minOf { it.date }, today) + 7) / 7).toInt().coerceAtMost(WEEKS)
        val bed = Insights.usualOf(nights.map { Insights.bedMin(it.night!!, zone) })
        return WorstNights(rows, worst, diff, nights.size, weeks, bed)
    }
}

/** U11 Your year: this year's finished experiments that worked, one line each (4.5's Board reads it). */
fun expYearWins(e: ExpUi, year: Int): List<String> = ExpMath.yearWins(e.list, year)

// ---------------------------------------------------------------- the stored file

object ExpStore {
    private fun d(v: Double?): J = v?.let { jNum(it) } ?: J.Null

    fun toJson(list: List<Experiment>): String = Json.write(jObj(
        "v" to jNum(1),
        "list" to jArr(list.map { e ->
            jObj(
                "id" to J.Str(e.id.toString()), "habit" to jStr(e.habit.code()), "outcome" to jStr(e.outcome.key), "plan" to jStr(e.plan.code()),
                "start" to jStr(e.start.toString()), "stopped" to (e.stopped?.let { jStr(it.toString()) } ?: J.Null),
                "done" to (e.done?.let { jStr(it.toString()) } ?: J.Null),
                "ticks" to jArr(e.ticks.entries.sortedBy { it.key }.map { (k, t) -> jArr(listOf(jStr(k.toString()), jStr(t.kept.key), jStr(t.src))) }),
                "result" to (e.result?.let { r ->
                    jObj(
                        "verdict" to jStr(r.verdict.name), "nTest" to jNum(r.nTest), "nNormal" to jNum(r.nNormal),
                        "testMean" to d(r.testMean), "normalMean" to d(r.normalMean), "diff" to d(r.diff), "lo" to d(r.lo), "hi" to d(r.hi),
                        "beat" to d(r.beat?.toDouble()), "p" to d(r.p), "spread" to d(r.spread),
                        "notKept" to jNum(r.notKept), "unknown" to jNum(r.unknown), "noReading" to jNum(r.noReading), "tagged" to jNum(r.tagged),
                    )
                } ?: J.Null),
            )
        }),
    ))

    fun parse(text: String): List<Experiment> {
        val root = try { Json.parse(text) as? J.Obj } catch (_: Exception) { null } ?: return emptyList()
        return root.arr("list")?.l.orEmpty().mapNotNull { j ->
            val o = j as? J.Obj ?: return@mapNotNull null
            try {
                val ticks = java.util.TreeMap<LocalDate, Tick>()
                o.arr("ticks")?.l?.forEach { t ->
                    val a = (t as? J.Arr)?.l ?: return@forEach
                    val dt = LocalDate.parse((a.getOrNull(0) as? J.Str)?.v ?: return@forEach)
                    val k = Kept.entries.firstOrNull { it.key == (a.getOrNull(1) as? J.Str)?.v } ?: return@forEach
                    ticks[dt] = Tick(k, (a.getOrNull(2) as? J.Str)?.v.orEmpty())
                }
                val r = o.obj("result")?.let { r ->
                    ExpResult(
                        ExpVerdict.valueOf(r.str("verdict")!!), r.num("nTest")!!.toInt(), r.num("nNormal")!!.toInt(),
                        r.num("testMean"), r.num("normalMean"), r.num("diff"), r.num("lo"), r.num("hi"),
                        r.num("beat")?.toInt(), r.num("p"), r.num("spread"),
                        r.num("notKept")?.toInt() ?: 0, r.num("unknown")?.toInt() ?: 0, r.num("noReading")?.toInt() ?: 0, r.num("tagged")?.toInt() ?: 0,
                    )
                }
                Experiment(
                    o.str("id")!!.toLong(), ExpHabit.parse(o.str("habit")!!)!!, ExpOutcome.of(o.str("outcome")!!)!!, ExpPlan.parse(o.str("plan")!!)!!,
                    LocalDate.parse(o.str("start")!!), ticks, o.str("stopped")?.let(LocalDate::parse), r, o.str("done")?.let(LocalDate::parse),
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

// ---------------------------------------------------------------- the part's state and commands

/** What the experiment screens draw (OutUi.exp). */
data class ExpUi(
    val ready: Boolean = false,
    /** Every experiment, oldest first (one runs at a time). */
    val list: List<Experiment> = emptyList(),
    /** Each experiment's days and result now, by id (worked out off the main thread). */
    val views: Map<Long, ExpView> = emptyMap(),
    /** P8: the kept sleep scores of the last 8 weeks by the night's end date (from the score history). */
    val scores: Map<LocalDate, Double> = emptyMap(),
    /** The day the views were worked out for. */
    val today: LocalDate? = null,
) {
    val running: Experiment? get() = list.lastOrNull { it.running }
}

sealed interface ExpCmd {
    /** Start an experiment today (refused while one runs). */
    data class Start(val habit: ExpHabit, val outcome: ExpOutcome, val plan: ExpPlan) : ExpCmd
    data class Stop(val id: Long) : ExpCmd
    data class Delete(val id: Long) : ExpCmd
    /** Your own habit: kept ([kept] true), not kept (false) or no answer (null) on [date]. */
    data class Tap(val id: Long, val date: LocalDate, val kept: Boolean?) : ExpCmd
    /** Delete all data (Settings > Band and data) removed filesDir/exp: drop this part's live state too. */
    data object Cleared : ExpCmd
}

object ExpText {
    /** One privacy paragraph. */
    const val PRIVACY = "Experiments (4.7): each experiment you start is kept on this phone in private storage, in one small file " +
        "(the habit, the number, the plan, each day's tick with what it was checked by, and the result) until you delete it or " +
        "use Delete all history. The ticks read your band's days and minutes, your quick log and, for the phone-out-of-the-bedroom " +
        "habit only, the phone's screen use (Usage access); nothing leaves the phone."
    val CARDS: Map<String, Src> = mapOf("Experiment" to Src.WORKED, "Experiments" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        "Experiment" to "days counted against the plan; the result's sum is on the experiment's screen",
        "Experiments" to "a list; each result has its sum on its own screen",
    )
    val FEATURES: Map<String, String> = mapOf(
        "Test one habit at a time" to "a tool you set (each result has its own sheet)",
        "Build a test of one habit" to "a tool you set",
    )
    val NUMS: List<Num> = listOf(
        Num("expResult", Src.WORKED, listOf("The result of one experiment"),
            "Not proof that the habit works for everyone, and not a medical finding: what it did to one of your numbers over these days.",
            "A few days carry it: a cold, a trip or a change you did not log can open a gap; the shuffles show how often chance alone gives one."),
        Num("worstNight", Src.WORKED, listOf("Your sleep by the night of the week"),
            "Not a sleep check: averages of your own nights by the evening they start.",
            "Four or five nights a weekday is little: one late evening moves a weekday's average."),
    )
}

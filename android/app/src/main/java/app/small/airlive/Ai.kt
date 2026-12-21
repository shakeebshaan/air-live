package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/*
 * Air Live 4.1b: AI insights and "Ask your data" (I2) from Groq's free API, with the user's own key. Off by default.
 *
 * This file is the part that decides what may leave the phone and what may be shown:
 * - [AiMask] builds the request from an allow-list: rounded daily and weekly summaries, day offsets and weekday names
 *   (never calendar dates), the app's own scores with their usual ranges, workout type / length / heart rate. It has no
 *   way to read anything else, and [AiMask.audit] refuses any request with a key or a word not on its lists.
 * - [QuestionGuard] cleans a typed question (emails, phone numbers, links and dates come out) before it is sent.
 * - [AiCheck] keeps an AI point only when every number in it is one of the numbers sent (within its rounding) or a plain
 *   difference or ratio of two of them, recomputed here. A point that fails is dropped, never shown.
 * - 4.14 Z8: [AiGroups] cuts the allow-list into groups the user can keep out of every request (and out of the Z7 digest
 *   file, which is made by these same rules: [AiMask.RULES], [AiMask.masked]); [AiGate] holds a request for the user's
 *   Send when "Approve each request" is on, and drops it after 10 minutes.
 */

// ---------------------------------------------------------------- questions

sealed interface AiQ {
    /** The cache key (one answer per question per day). */
    val key: String
    /** The question as shown and sent. */
    val text: String

    data class Preset(val id: String) : AiQ {
        override val key: String get() = id
        override val text: String get() = AiQuestions.text(id)
    }

    /** "Explain this number" on a history view: only that metric's masked series is sent. */
    data class Explain(val metric: String) : AiQ {
        override val key: String get() = "explain:$metric"
        override val text: String get() = "Explain my ${AiMask.nameOf(metric).lowercase(Locale.UK)}: how it moved and what it rests on."
    }

    /** I2: a question in the user's own words, already through [QuestionGuard.clean]. */
    data class Free(val clean: String) : AiQ {
        override val key: String get() = "ask:" + Integer.toHexString(clean.lowercase(Locale.UK).hashCode())
        override val text: String get() = clean
    }
}

object AiQuestions {
    const val WEEK = "week"
    const val SLEEP = "sleep"
    const val RECOVERY = "recovery"
    /** The once-a-morning daily read (after the sleep sync, when its switch is on). */
    const val TODAY = "today"

    val PRESETS: List<String> = listOf(WEEK, SLEEP, RECOVERY)

    fun text(id: String): String = when (id) {
        WEEK -> "What changed this week?"
        SLEEP -> "Why was last night's sleep score low?"
        RECOVERY -> "How is my recovery trending?"
        TODAY -> "What stands out in last night's sleep and today's readiness?"
        else -> id
    }

    /** Short chip labels. */
    fun chip(id: String): String = when (id) {
        WEEK -> "This week"
        SLEEP -> "Last night's sleep"
        RECOVERY -> "Recovery trend"
        TODAY -> "Daily read"
        else -> id
    }
}

// ---------------------------------------------------------------- what the mask may read

/**
 * The only inputs the mask can see. Built by [from] from the app state: nothing here holds a name, a place, a device,
 * a note, a calendar date that is sent, a minute series or a beat stream.
 */
class AiInput(
    val today: LocalDate,
    val zone: ZoneId,
    val days: List<DayRec>,
    val scores: Map<LocalDate, Map<String, Double>>,
    val workouts: List<Workout> = emptyList(),
    val age: Int? = null,
    val sleepParts: List<Part>? = null,
    val readinessParts: List<Part>? = null,
    val alertHigh: Int = 110,
    val alertFloor: Int = 40,
    /** The band's lowest heart rate today: only for the alert check, never sent. */
    val todayLow: Int? = null,
    /** Explain on a test's kept number (4.1 lab metrics): its series from the open history view. */
    val series: SeriesData? = null,
) {
    companion object {
        fun from(s: UiState, days: List<DayRec>, scores: Map<LocalDate, Map<String, Double>>, today: LocalDate, zone: ZoneId, series: SeriesData? = null): AiInput {
            val ins = s.ins
            return AiInput(
                today, zone, days, scores,
                workouts = s.history?.workouts.orEmpty(),
                age = s.age,
                sleepParts = ins?.sleepScore?.takeIf { !it.date.isBefore(today.minusDays(1)) }?.parts,
                readinessParts = ins?.readiness?.takeIf { !it.date.isBefore(today.minusDays(1)) }?.parts,
                alertHigh = s.burn.alerts.highStill,
                alertFloor = s.burn.alerts.floor,
                todayLow = s.history?.hrLow,
                series = series,
            )
        }
    }
}

// ---------------------------------------------------------------- 4.14 Z8: never-send groups and approving each request

/**
 * Z8: the allow-list cut into groups. A group switched to "never send" (Settings > AI insights) is left out of every
 * request (the taps, the daily read, Ask your data, Explain this number) and out of the Z7 digest file, on top of the
 * fixed mask. Every key the mask can send belongs to exactly one group; a series key not named here (a test's kept
 * number, sent only by Explain on it) is in "tests".
 */
object AiGroups {
    // the request's parts that are not one daily key
    const val ALERTS = "alerts"
    const val WORKOUT_HR = "workout_hr"
    const val SLEEP_PARTS = "score_parts.sleepScore"
    const val READINESS_PARTS = "score_parts.readiness"
    const val SLEEP_TIMES = "sleep_times"
    const val WORKOUTS = "workouts"
    const val AGE_BAND = "age_band"
    const val WEIGHT_CHANGE = "weight_change_kg_per_week"
    const val TESTS = "tests"

    class Group(val id: String, val name: String, val what: String, val keys: Set<String>)

    val ALL: List<Group> = listOf(
        Group("activity", "Activity", "Steps, distance, calories burned and time worn", setOf("steps", "distance", "kcal", "wear")),
        Group("heart", "Heart", "Resting and average heart rate, HRV, HRV over 7 nights, heartbeats, workout heart rates and the alert lines",
            setOf("rest", "hrAvg", "hrv", "hrv7", "beats", ALERTS, WORKOUT_HR)),
        Group("sleep", "Sleep", "Minutes asleep, deep and REM sleep, the sleep score and its parts, sleep debt", setOf("sleep", "deep", "rem", "sleepScore", "debt", SLEEP_PARTS)),
        Group("sleeptimes", "Sleep times", "The clock times you fell asleep and woke", setOf(SLEEP_TIMES)),
        Group("night", "Breathing, SpO2 and skin", "Night-time breathing rate, blood oxygen and skin temperature change", setOf("breath", "spo2", "skin")),
        Group("stress", "Stress", "Stress minutes and the stress score", setOf("stress", "stressScore")),
        Group("readiness", "Readiness and load", "Readiness and its parts, training load and strain", setOf("readiness", READINESS_PARTS, "load", "strain")),
        Group("workouts", "Workouts", "Each workout's type and length", setOf(WORKOUTS)),
        Group("fitness", "Fitness and age", "VO2 max, fitness age and your 10-year age band", setOf("vo2", "fitAge", AGE_BAND)),
        Group("weight", "Weight", "The change in your weight per week (your weight itself is never sent)", setOf("weight", WEIGHT_CHANGE)),
        Group(TESTS, "Test results", "A heart test's kept number, sent only when you tap Explain on it", emptySet()),
    )

    val byId: Map<String, Group> = ALL.associateBy { it.id }

    /** The switch's key in the outside hub's settings ("z8.off.heart" = "1": the group is never sent). */
    fun pref(id: String) = "z8.off.$id"

    /** "Approve each request" (Z8): every AI run waits for Send in a sheet. */
    const val APPROVE = "z8.approve"

    /** The groups switched to never send. */
    fun offIn(o: OutUi): Set<String> = ALL.filter { o.on(pref(it.id)) }.mapTo(LinkedHashSet()) { it.id }

    /** The group a part of the request belongs to. */
    fun of(key: String): String = ALL.firstOrNull { key in it.keys }?.id ?: TESTS

    /** True when [key] may be sent with the groups [off] kept out. */
    fun allowed(key: String, off: Set<String>): Boolean = off.isEmpty() || of(key) !in off

    /** The groups kept out, in the switches' order, with their names. */
    fun named(off: Set<String>): List<Group> = ALL.filter { it.id in off }
}

/**
 * Z8 "Approve each request": requests waiting for the user's Send / Don't send. One not approved within [holdMs]
 * (10 minutes) is dropped and never sent. Pure (no Android), so the hold is tested off the phone.
 */
class AiGate<T>(val holdMs: Long = HOLD_MS) {
    companion object { const val HOLD_MS = 10 * 60_000L }

    class Held<T>(val id: Long, val at: Long, val v: T)

    private val held = LinkedHashMap<Long, Held<T>>()

    @Synchronized fun hold(id: Long, at: Long, v: T) { held[id] = Held(id, at, v) }

    /** Send was tapped: the request when it is still held and within its 10 minutes; null when dropped or too late. */
    @Synchronized fun take(id: Long, now: Long): T? {
        val h = held.remove(id) ?: return null
        return if (now - h.at <= holdMs) h.v else null
    }

    /** Don't send was tapped (or the AI insights went off): the request is dropped. */
    @Synchronized fun drop(id: Long): T? = held.remove(id)?.v

    /** The requests past their 10 minutes, taken out (dropped, never sent). */
    @Synchronized fun expired(now: Long): List<Held<T>> {
        val gone = held.values.filter { now - it.at > holdMs }
        gone.forEach { held.remove(it.id) }
        return gone
    }

    @Synchronized fun all(): List<Held<T>> = held.values.toList()
}

/** A number in the request, as the number check sees it: its metric, value, half its rounding step, unit. */
class PNum(val metric: String, val v: Double, val half: Double, val unit: String, val clock: Boolean = false)

/** The request's numbers by metric, plus the structural ones (day and week offsets, window sizes) any point may use. */
class Registry {
    val byMetric = LinkedHashMap<String, MutableList<PNum>>()
    /** Numbers any point may use: those in the typed question. */
    val structural = HashSet<Double>()
    /** Numbers that may stand before "days", "nights" or "weeks": the window sizes. */
    val spans = HashSet<Double>()
    val dayOffsets = HashSet<Int>()
    val weekOffsets = HashSet<Int>()
    /** Metric keys and display names (lower case) -> key, for the points' "metrics" lists. */
    val names = HashMap<String, String>()
    var alertCrossed = false

    fun add(metric: String, v: Double, step: Double, unit: String, clock: Boolean = false) {
        byMetric.getOrPut(metric) { ArrayList() } += PNum(metric, v, step / 2, unit, clock)
    }

    /** Numbers written inside the request's own words (a metric's name or how line), owned by that metric. */
    fun addWords(metric: String, text: String) {
        for (m in NUM.findAll(text)) m.value.replace(",", "").toDoubleOrNull()?.let { add(metric, it, 0.0, WORDS) }
    }

    fun metricOf(cited: String): String? {
        val c = cited.trim().lowercase(Locale.UK)
        return names[c] ?: byMetric.keys.firstOrNull { it.lowercase(Locale.UK) == c }
    }

    companion object {
        private val NUM = Regex("\\d+(?:\\.\\d+)?")
        /** The unit of a number written in the request's words: matched as given, never paired. */
        const val WORDS = "words"
        /** A count of days with a value: matched as given, never paired with the values. */
        const val COUNT = "count"
    }
}

// ---------------------------------------------------------------- the mask

object AiMask {
    /** A daily number on the allow-list: its key, the words sent with it, the rounding step and how it is read. */
    class Field(val key: String, val name: String, val unit: String, val step: Double, val how: String, val read: (DayRec) -> Double?)

    val DAY_FIELDS: List<Field> = listOf(
        Field("steps", "Steps", "steps", 100.0, "the band's steps for the day (day 0 = today so far)") { it.steps?.toDouble() },
        Field("distance", "Distance", "km", 0.1, "the band's distance for the day") { it.distM?.div(1000) },
        Field("kcal", "Calories burned", "kcal", 10.0, "the band's own estimate of the day's calories") { it.kcal },
        Field("rest", "Resting heart rate", "bpm", 1.0, "the band's resting heart rate for the day") { it.rest },
        Field("hrAvg", "Average heart rate", "bpm", 1.0, "the mean of the band's minutes with a reading") { it.hrAvg?.toDouble() },
        Field("hrv", "HRV", "ms", 1.0, "the band's night-time HRV (RMSSD)") { it.hrv },
        Field("breath", "Breathing rate", "breaths per minute", 0.1, "the band's night-time breathing rate") { it.breath },
        Field("spo2", "SpO2", "%", 1.0, "the band's night-time blood oxygen") { it.spo2 },
        Field("skin", "Skin temperature change", "°C from the usual", 0.1, "the band's skin temperature against its own usual") { it.skin },
        Field("vo2", "VO2 max", "ml/kg/min", 1.0, "the band's VO2 max estimate") { it.vo2 },
        Field("wear", "Time worn", "h", 0.1, "hours with a heart rate reading") { it.wear?.div(60.0) },
        Field("stress", "Stress minutes", "min", 5.0, "awake minutes with the heart 20+ bpm over resting while nothing moved") { it.stress?.toDouble() },
        Field("sleep", "Sleep", "min asleep", 5.0, "the band's main sleep that ended on the day, minutes asleep") { it.night?.asleep?.toDouble() },
        Field("deep", "Deep sleep", "min", 5.0, "the band's deep stage minutes") { it.night?.deep?.toDouble() },
        Field("rem", "REM sleep", "min", 5.0, "the band's REM stage minutes") { it.night?.rem?.toDouble() },
    )

    /** The app's own scores (worked out on the phone, kept per day): key, unit, rounding step. */
    val SCORE_FIELDS: List<Triple<String, String, Double>> = listOf(
        Triple("readiness", "of 100", 1.0), Triple("sleepScore", "of 100", 1.0), Triple("stressScore", "of 100", 1.0),
        Triple("debt", "min", 5.0), Triple("hrv7", "ms", 1.0), Triple("load", "x your usual week", 0.1),
        Triple("strain", "points", 1.0), Triple("fitAge", "years", 1.0),
    )

    private val dayByKey = DAY_FIELDS.associateBy { it.key }
    private val scoreByKey = SCORE_FIELDS.associateBy { it.first }

    /** Workout names the request may carry (HealthReader's names); anything else goes as "workout". */
    val WORKOUT_TYPES: Set<String> = setOf(
        "run", "treadmill run", "walk", "hike", "ride", "stationary bike", "pool swim", "open water swim", "yoga", "pilates",
        "strength training", "weightlifting", "HIIT", "elliptical", "rowing machine", "stair climbing", "dancing", "badminton",
        "cricket", "tennis", "martial arts", "workout",
    )

    const val ABOUT = "Rounded daily summaries from a fitness band and the app on its phone. Days are offsets from today " +
        "(0 = today so far, -1 = yesterday); weekdays gives each offset's weekday; there are no calendar dates. by_day maps a " +
        "day offset to the value; by_week maps a week offset (week 0 = day -6 to day 0) to that week's mean. usual is the " +
        "middle half of the 30 days before today."

    fun nameOf(key: String): String = dayByKey[key]?.name ?: Metrics.byKey[key]?.name ?: if (key == "weight") "Weight change" else key

    private fun weekday(d: LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.UK)

    /** What one question sends: the day window, the daily and score keys, weekly means, workouts, sleep times, parts. */
    class Plan(
        val days: Int, val keys: List<String>, val weeks: Int = 0, val weekKeys: List<String> = emptyList(),
        val workoutDays: Int = 0, val sleepTimes: Boolean = false, val sleepParts: Boolean = false, val readinessParts: Boolean = false,
        val ageBand: Boolean = false, val weight: Boolean = false,
    )

    private val WEEK_KEYS = listOf("steps", "distance", "kcal", "rest", "hrv", "sleep", "deep", "rem", "stress", "wear", "spo2", "breath", "skin",
        "readiness", "sleepScore", "stressScore", "debt", "hrv7", "load", "strain")

    fun plan(q: AiQ): Plan = when (q) {
        is AiQ.Preset -> when (q.id) {
            AiQuestions.SLEEP -> Plan(14, listOf("sleep", "deep", "rem", "sleepScore", "debt", "rest", "hrv", "steps", "stress"), 4, listOf("sleep", "sleepScore"),
                workoutDays = 3, sleepTimes = true, sleepParts = true)
            AiQuestions.RECOVERY -> Plan(14, listOf("readiness", "rest", "hrv", "hrv7", "sleep", "load", "strain", "stressScore"), 8, listOf("readiness", "rest", "hrv", "sleep"),
                workoutDays = 14, readinessParts = true)
            AiQuestions.TODAY -> Plan(7, listOf("readiness", "rest", "hrv", "sleep", "deep", "rem", "sleepScore", "debt", "skin", "breath"),
                sleepTimes = true, sleepParts = true, readinessParts = true)
            else -> Plan(14, WEEK_KEYS, 8, listOf("steps", "rest", "hrv", "sleep", "readiness", "sleepScore"), workoutDays = 14, sleepTimes = true)
        }
        is AiQ.Explain -> Plan(30, listOf(q.metric), 12, listOf(q.metric), ageBand = q.metric in setOf("vo2", "fitAge"), weight = q.metric == "weight")
        is AiQ.Free -> {
            val t = q.clean.lowercase(Locale.UK)
            Plan(14, WEEK_KEYS, 8, listOf("steps", "rest", "hrv", "sleep", "readiness", "sleepScore"), workoutDays = 14, sleepTimes = true,
                sleepParts = true, readinessParts = true,
                ageBand = Regex("\\b(age|old|fitness|vo2)").containsMatchIn(t),
                weight = Regex("\\b(weight|weigh|kg|fat|lose|losing|lost|gain)").containsMatchIn(t))
        }
    }

    /**
     * The request's data part for [q] and the numbers in it. 4.14 Z8: the never-send groups in [off] ([AiGroups] ids,
     * [AiGroups.offIn] the switches) are left out on top of the fixed mask; a setting, not data, so not in [AiInput].
     */
    fun build(q: AiQ, i: AiInput, off: Set<String> = emptySet()): Pair<J.Obj, Registry> {
        val reg = Registry()
        fun ok(key: String) = AiGroups.allowed(key, off)
        val p0 = plan(q)
        val p = if (off.isEmpty()) p0 else Plan(
            p0.days, p0.keys.filter { ok(it) }, p0.weeks, p0.weekKeys.filter { ok(it) }, if (ok(AiGroups.WORKOUTS)) p0.workoutDays else 0,
            p0.sleepTimes && ok(AiGroups.SLEEP_TIMES), p0.sleepParts && ok(AiGroups.SLEEP_PARTS), p0.readinessParts && ok(AiGroups.READINESS_PARTS),
            p0.ageBand && ok(AiGroups.AGE_BAND), p0.weight && ok(AiGroups.WEIGHT_CHANGE),
        )
        val root = J.Obj()
        root["about"] = jStr(ABOUT)
        root["question"] = jObj("id" to jStr(qid(q)), "text" to jStr(q.text))
        if (q is AiQ.Free) QuestionGuard.numbers(q.clean).forEach { reg.structural += it }
        root["window"] = jObj("days" to jNum(p.days), "weeks" to jNum(p.weeks))
        root["weekdays"] = J.Obj().also { w -> for (d in offsets(p)) w["$d"] = jStr(weekday(i.today.plusDays(d.toLong()))) }
        reg.spans += listOf(p.days.toDouble(), p.weeks.toDouble(), 7.0, 14.0, 28.0, 30.0)
        val byDate = i.days.associateBy { it.date }

        val metrics = J.Obj()
        for (key in p.keys) {
            val m = when {
                key == "weight" -> weightBlock(i, p, reg)
                dayByKey[key] != null -> dayBlock(dayByKey.getValue(key), byDate, i, p, reg)
                scoreByKey[key] != null -> scoreBlock(key, i, p, reg)
                i.series?.def?.key == key -> seriesBlock(i.series, i, p, reg)
                else -> null
            }
            if (m != null) metrics[key] = m
        }
        root["metrics"] = metrics

        if (p.sleepTimes) sleepTimes(byDate, i, p.days, reg)?.let { root["sleep_times"] = it }
        val parts = J.Obj()
        if (p.sleepParts) i.sleepParts?.takeIf { it.isNotEmpty() }?.let { parts["sleepScore"] = partList("sleepScore", it, reg) }
        if (p.readinessParts) i.readinessParts?.takeIf { it.isNotEmpty() }?.let { parts["readiness"] = partList("readiness", it, reg) }
        if (parts.m.isNotEmpty()) root["score_parts"] = parts
        if (p.workoutDays > 0) workouts(i, p.workoutDays, reg, heart = ok(AiGroups.WORKOUT_HR))?.let { root["workouts"] = it }

        val person = J.Obj()
        if (p.ageBand) i.age?.let { a -> ageBand(a)?.let { person["age_band"] = jStr(it) } }
        if (p.weight && q !is AiQ.Explain) weightPerWeek(byDate, i.today)?.let { w ->
            person["weight_change_kg_per_week"] = jNum(w); reg.add("person", w, 0.1, "kg")
        }
        if (person.m.isNotEmpty()) { root["person"] = person; reg.names["person"] = "person" }

        // the app's own alert levels (A8): the only case in which a point may mention a doctor (Z8: they go with the heart group)
        if (ok(AiGroups.ALERTS)) {
            val crossed = alertCrossed(i, p.days)
            reg.alertCrossed = crossed
            root["alerts"] = jObj("high_while_still_bpm" to jNum(i.alertHigh), "floor_bpm" to jNum(i.alertFloor), "crossed" to J.Bool(crossed))
            reg.add("alerts", i.alertHigh.toDouble(), 0.0, "bpm"); reg.add("alerts", i.alertFloor.toDouble(), 0.0, "bpm")
            reg.names["alerts"] = "alerts"
        }
        return root to reg
    }

    /** Z8: true when the never-send groups left nothing of the asked-for numbers (the request is then not sent). */
    fun nothingLeft(payload: J.Obj): Boolean =
        (payload.obj("metrics")?.m?.isEmpty() ?: true) && listOf("sleep_times", "score_parts", "workouts", "person").none { payload[it] != null }

    fun qid(q: AiQ): String = when (q) {
        is AiQ.Preset -> q.id
        is AiQ.Explain -> "explain"
        is AiQ.Free -> "ask"
    }

    private fun offsets(p: Plan): IntRange = -(p.days - 1)..0

    private fun named(key: String, name: String, unit: String, how: String, reg: Registry): J.Obj {
        reg.names[key.lowercase(Locale.UK)] = key
        reg.names[name.lowercase(Locale.UK)] = key
        reg.byMetric.getOrPut(key) { ArrayList() }
        reg.addWords(key, how)
        reg.addWords(key, name)
        return jObj("name" to jStr(name), "unit" to jStr(unit), "how" to jStr(how))
    }

    /** The middle half of the 30 days before [today]; 4.6 W2: tagged days are left out. */
    private fun usual(vals: Map<Int, Double>, today: LocalDate): Pair<Double, Double>? {
        val w = (-30..-1).filter { today.plusDays(it.toLong()) !in DayTags.now }.mapNotNull { vals[it] }.sorted()
        if (w.size < 7) return null
        return Stats.pctl(w, 0.25) to Stats.pctl(w, 0.75)
    }

    private fun weeksOf(vals: Map<Int, Double>, n: Int, step: Double, key: String, unit: String, reg: Registry): J.Obj? {
        if (n <= 0) return null
        val out = J.Obj()
        for (w in 0 downTo -(n - 1)) {
            val inWeek = (0..6).mapNotNull { vals[w * 7 - it] }
            if (inWeek.isEmpty()) continue
            val mean = Json.round(inWeek.average(), step)
            reg.add(key, mean, step, unit); reg.weekOffsets += w
            out["$w"] = jNum(mean)
        }
        return if (out.m.isEmpty()) null else out
    }

    /** Values by day offset (0 = today) back to 30 days before the window, for the usual and the weeks. */
    private fun dayVals(f: Field, byDate: Map<LocalDate, DayRec>, i: AiInput, back: Int): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        for (d in -back..0) byDate[i.today.plusDays(d.toLong())]?.let(f.read)?.takeIf { !it.isNaN() }?.let { out[d] = it }
        return out
    }

    private fun scoreVals(key: String, i: AiInput, back: Int): Map<Int, Double> {
        val out = HashMap<Int, Double>()
        for (d in -back..0) i.scores[i.today.plusDays(d.toLong())]?.get(key)?.takeIf { !it.isNaN() }?.let { out[d] = it }
        return out
    }

    private fun block(key: String, name: String, unit: String, how: String, step: Double, vals: Map<Int, Double>, i: AiInput, p: Plan, reg: Registry): J.Obj? {
        val rows = J.Obj()
        for (d in offsets(p)) vals[d]?.let { v -> val r = Json.round(v, step); reg.add(key, r, step, unit); reg.dayOffsets += d; rows["$d"] = jNum(r) }
        val weeks = if (key in p.weekKeys) weeksOf(vals, p.weeks, step, key, unit, reg) else null
        if (rows.m.isEmpty() && weeks == null) return null
        val o = named(key, name, unit, how, reg)
        usual(vals, i.today)?.let { (lo, hi) ->
            val a = Json.round(lo, step); val b = Json.round(hi, step)
            reg.add(key, a, step, unit); reg.add(key, b, step, unit)
            o["usual"] = jArr(listOf(jNum(a), jNum(b)))
        }
        if (rows.m.isNotEmpty()) o["by_day"] = rows
        weeks?.let { o["by_week"] = it }
        return o
    }

    private fun backOf(p: Plan) = max(p.days - 1, max(30, p.weeks * 7))

    private fun dayBlock(f: Field, byDate: Map<LocalDate, DayRec>, i: AiInput, p: Plan, reg: Registry): J.Obj? =
        block(f.key, f.name, f.unit, f.how, f.step, dayVals(f, byDate, i, backOf(p)), i, p, reg)

    private fun scoreBlock(key: String, i: AiInput, p: Plan, reg: Registry): J.Obj? {
        val (_, unit, step) = scoreByKey.getValue(key)
        val def = Metrics.byKey.getValue(key)
        return block(key, def.name, unit, def.how, step, scoreVals(key, i, backOf(p)), i, p, reg)
    }

    /** A test's kept number (4.1): the open history view's series, rounded by its unit. */
    private fun seriesBlock(s: SeriesData, i: AiInput, p: Plan, reg: Registry): J.Obj? {
        val def = s.def
        val step = when (def.unit) { "beats" -> 1000.0; "bpm", "ms", "s", "%", "spm", "steps" -> 1.0; else -> 10.0.pow(-def.dec.coerceIn(0, 2)) }
        val vals = HashMap<Int, Double>()
        for (d in -backOf(p)..0) s.at(i.today.plusDays(d.toLong()))?.let { vals[d] = it }
        return block(def.key, def.name, def.unit, def.how, step, vals, i, p, reg)
    }

    /** The mean of the logged weigh-ins in the 7-day block of week offset [w] (week 0 = day -6 to day 0). */
    private fun weekWeight(byDate: Map<LocalDate, DayRec>, today: LocalDate, w: Int): Double? =
        (0..6).mapNotNull { byDate[today.plusDays((w * 7 - it).toLong())]?.weight }.takeIf { it.isNotEmpty() }?.average()

    /** Weight as the mask sends it: the change from the block before week [w] to week [w] (kg, to 0.1); never a weigh-in. */
    fun weightChange(byDate: Map<LocalDate, DayRec>, today: LocalDate, w: Int): Double? {
        val a = weekWeight(byDate, today, w) ?: return null
        val b = weekWeight(byDate, today, w - 1) ?: return null
        return Json.round(a - b, 0.1)
    }

    /** Weight goes only as its change from one 7-day block to the one before (kg, 0.1), never a weigh-in itself. */
    private fun weightBlock(i: AiInput, p: Plan, reg: Registry): J.Obj? {
        val byDate = i.days.associateBy { it.date }
        val rows = J.Obj()
        for (w in 0 downTo -(p.weeks - 1)) {
            val c = weightChange(byDate, i.today, w) ?: continue
            reg.add("weight", c, 0.1, "kg"); reg.weekOffsets += w
            rows["$w"] = jNum(c)
        }
        if (rows.m.isEmpty()) return null
        val o = named("weight", "Weight change", "kg per week", "the change in the mean of logged weigh-ins from one 7-day block to the one before", reg)
        o["by_week"] = rows
        return o
    }

    private fun weightPerWeek(byDate: Map<LocalDate, DayRec>, today: LocalDate): Double? {
        fun mean(w: Int) = (0..6).mapNotNull { byDate[today.plusDays((w * 7 - it).toLong())]?.weight }.takeIf { it.isNotEmpty() }?.average()
        val now = mean(0) ?: mean(-1) ?: return null
        val then = mean(-4) ?: mean(-3) ?: return null
        return Json.round((now - then) / 4.0, 0.1)
    }

    fun ageBand(age: Int): String? = if (age < 10 || age > 109) null else "${age / 10 * 10}-${age / 10 * 10 + 9}"

    private fun minOfDay(t: java.time.Instant, zone: ZoneId): Int = t.atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
    private fun clock5(m: Int): Int = ((Math.round(m / 5.0) * 5).toInt()) % 1440
    private fun hhmm(m: Int) = String.format(Locale.US, "%02d:%02d", m / 60, m % 60)

    // ------------------------------------------------------------ 4.14 Z7: the same rules for the masked digest file

    /** A day's value of [f] as a request carries it (rounded to its step); null = no value. */
    fun masked(f: Field, d: DayRec): Double? = f.read(d)?.takeIf { !it.isNaN() }?.let { Json.round(it, f.step) }

    /** One of the app's scores as a request carries it (rounded to its step); null = not a listed score or no value. */
    fun maskedScore(key: String, v: Double?): Double? = scoreByKey[key]?.let { (_, _, step) -> v?.takeIf { !it.isNaN() }?.let { Json.round(it, step) } }

    /** A clock time as a request carries it: local time to the nearest 5 minutes ("23:15"). */
    fun clock(t: java.time.Instant, zone: ZoneId): String = hhmm(clock5(minOfDay(t, zone)))

    /** A workout's type as a request carries it: one of [WORKOUT_TYPES], else "workout" (a title never goes). */
    fun workoutType(w: Workout): String = if (w.type in WORKOUT_TYPES) w.type else "workout"

    /** A workout's length in whole minutes, as a request carries it. */
    fun workoutMinutes(w: Workout): Int = Math.round(java.time.Duration.between(w.start, w.end).seconds / 60.0).toInt()

    /** "to the nearest 100", "to the nearest 0.1": a rounding step in words. */
    fun stepWords(step: Double): String = "to the nearest ${Json.num(step)}"

    /**
     * The rounding rules, one line per thing a request (and the digest file) can carry, made from the lists above so
     * the words can never drift from what the mask does: "<key>: <name>, <unit>, to the nearest <step>".
     */
    val RULES: List<String> get() =
        DAY_FIELDS.map { "${it.key}: ${it.name}, ${it.unit}, ${stepWords(it.step)}" } +
            SCORE_FIELDS.map { (k, unit, step) -> "$k: ${Metrics.byKey[k]?.name ?: k}, $unit, ${stepWords(step)}" } + listOf(
            "bed, wake: the main sleep's start and end, local clock time ${stepWords(5.0)} min",
            "workouts: each workout's type (one of ${WORKOUT_TYPES.size} fixed words, else \"workout\") and its minutes ${stepWords(1.0)}",
            "workout_avg_hr, workout_max_hr: each workout's average and top heart rate, bpm, ${stepWords(1.0)}",
            "weight_change: the change in the mean of logged weigh-ins from one 7-day block to the one before, kg per week, ${stepWords(0.1)}; never a weigh-in itself",
        )

    /** What the mask never lets out (the digest file's "never" line). */
    const val NEVER_LINE = "names, places, routes or towns, notes, workout titles, the band's name or any id, calendar dates, your " +
        "time zone, minute-by-minute or beat-by-beat readings, your weight itself, age, birth date, sex, height"

    /** Bed and wake clock times (5 min) by night, and the usual (median of the 30 nights before). */
    private fun sleepTimes(byDate: Map<LocalDate, DayRec>, i: AiInput, days: Int, reg: Registry): J.Obj? {
        val nights = ArrayList<J>()
        val starts = ArrayList<Int>(); val ends = ArrayList<Int>()
        for (d in -30..0) {
            val n = byDate[i.today.plusDays(d.toLong())]?.night ?: continue
            val s = clock5(minOfDay(n.start, i.zone)); val e = clock5(minOfDay(n.end, i.zone))
            if (d < 0) { starts += s; ends += e }
            if (d > -days) {
                reg.add("sleep_times", s.toDouble(), 5.0, "clock", clock = true); reg.add("sleep_times", e.toDouble(), 5.0, "clock", clock = true)
                reg.dayOffsets += d
                nights += jObj("day" to jNum(d), "start" to jStr(hhmm(s)), "end" to jStr(hhmm(e)))
            }
        }
        if (nights.isEmpty()) return null
        reg.names["sleep_times"] = "sleep_times"; reg.names["sleep times"] = "sleep_times"; reg.names["sleep_start"] = "sleep_times"; reg.names["sleep_end"] = "sleep_times"
        val o = jObj("nights" to jArr(nights))
        if (starts.size >= 7) {
            // bed times wrap midnight: shift by 12 h for the median, then back
            val us = clock5(((Stats.median(starts.map { ((it + 720) % 1440).toDouble() })!!.toInt()) + 720) % 1440)
            val ue = clock5(Stats.median(ends.map { it.toDouble() })!!.toInt())
            reg.add("sleep_times", us.toDouble(), 5.0, "clock", clock = true); reg.add("sleep_times", ue.toDouble(), 5.0, "clock", clock = true)
            o["usual"] = jObj("start" to jStr(hhmm(us)), "end" to jStr(hhmm(ue)))
        }
        return o
    }

    val PART_NAMES: Set<String> = setOf("hrv", "resting hr", "sleep", "skin temp", "breathing", "length", "deep + rem", "awake", "regular", "heart dip",
        "responsiveness", "exertion balance", "sleep patterns")

    private fun partList(score: String, parts: List<Part>, reg: Registry): J.Arr {
        reg.names[score.lowercase(Locale.UK)] = score
        val out = ArrayList<J>()
        for (pt in parts) {
            val n = pt.name.lowercase(Locale.UK)
            if (n !in PART_NAMES) continue
            reg.add(score, pt.points.toDouble(), 1.0, "points"); reg.add(score, pt.max.toDouble(), 0.0, "points")
            out += jObj("part" to jStr(n), "points" to jNum(pt.points), "max" to jNum(pt.max))
        }
        return jArr(out)
    }

    /** [heart] false (Z8: the heart group kept out) = the workouts go without their heart rates. */
    private fun workouts(i: AiInput, days: Int, reg: Registry, heart: Boolean = true): J.Arr? {
        val out = ArrayList<J>()
        for (w in i.workouts.sortedBy { it.start }) {
            val d = ChronoUnit.DAYS.between(i.today, w.start.atZone(i.zone).toLocalDate()).toInt()
            if (d > 0 || d <= -days) continue
            val o = jObj("day" to jNum(d), "type" to jStr(workoutType(w)))
            val mins = workoutMinutes(w)
            o["minutes"] = jNum(mins); reg.add("workouts", mins.toDouble(), 1.0, "min")
            if (heart) w.avgHr?.let { o["avg_hr"] = jNum(it); reg.add("workouts", it.toDouble(), 1.0, "bpm") }
            if (heart) w.maxHr?.let { o["max_hr"] = jNum(it); reg.add("workouts", it.toDouble(), 1.0, "bpm") }
            reg.dayOffsets += d
            out += o
        }
        if (out.isEmpty()) return null
        reg.names["workouts"] = "workouts"; reg.names["workout"] = "workouts"
        reg.add("workouts", out.size.toDouble(), 0.0, Registry.COUNT)
        return jArr(out)
    }

    private fun alertCrossed(i: AiInput, days: Int): Boolean {
        val rest = (-(days - 1)..0).mapNotNull { d -> i.days.firstOrNull { it.date == i.today.plusDays(d.toLong()) }?.rest }
        return rest.any { it >= i.alertHigh || it <= i.alertFloor } || (i.todayLow != null && i.todayLow <= i.alertFloor)
    }

    // ------------------------------------------------------------ the audit: only listed keys and words leave the phone

    val KEYS: Set<String> = setOf(
        "about", "question", "id", "text", "window", "days", "weeks", "weekdays", "metrics", "name", "unit", "how",
        "usual", "by_day", "by_week", "day", "sleep_times", "nights", "start", "end", "score_parts",
        "part", "points", "max", "workouts", "type", "minutes", "avg_hr", "max_hr", "person", "age_band",
        "weight_change_kg_per_week", "alerts", "high_while_still_bpm", "floor_bpm", "crossed",
    ) + DAY_FIELDS.map { it.key } + SCORE_FIELDS.map { it.first } + "weight" + "sleepScore" + "readiness" + LabMetrics.all.map { it.key }

    private val WEEKDAYS = java.time.DayOfWeek.entries.map { it.getDisplayName(TextStyle.SHORT, Locale.UK) }.toSet()
    private val CLOCK = Regex("^\\d{2}:\\d{2}$")
    private val OFFSET = Regex("^-?\\d{1,3}$")
    private val AGE = Regex("^\\d{2,3}-\\d{2,3}$")

    private val WORDS: Set<String> by lazy {
        HashSet<String>().apply {
            add(ABOUT); addAll(WEEKDAYS); addAll(WORKOUT_TYPES); addAll(PART_NAMES)
            listOf("week", "sleep", "recovery", "today", "explain", "ask").forEach { add(it) }
            (AiQuestions.PRESETS + AiQuestions.TODAY).forEach { add(AiQuestions.text(it)) }
            for (f in DAY_FIELDS) { add(f.name); add(f.unit); add(f.how) }
            for ((_, unit, _) in SCORE_FIELDS) add(unit)
            for (d in Metrics.byKey.values) { add(d.name); add(d.unit); add(d.how) }
            add("Weight change"); add("kg per week"); add("the change in the mean of logged weigh-ins from one 7-day block to the one before")
        }
    }

    /**
     * Every key and every word in [payload] checked against the lists. An empty answer = the request may be sent.
     * [q] gives the one free text allowed: the cleaned question, or an Explain line for a listed metric.
     */
    fun audit(payload: J, q: AiQ): List<String> {
        val bad = ArrayList<String>()
        val allowedText = when (q) {
            is AiQ.Free -> q.clean.takeIf { QuestionGuard.isClean(it) }
            is AiQ.Explain -> q.text.takeIf { q.metric in KEYS }
            is AiQ.Preset -> null
        }
        fun walk(v: J, path: String) {
            when (v) {
                is J.Obj -> for ((k, x) in v.m) {
                    val offsetKey = OFFSET.matches(k) && (path.endsWith(".by_day") || path.endsWith(".by_week") || path == ".weekdays")
                    if (k !in KEYS && !offsetKey) bad += "key $path.$k"
                    walk(x, if (offsetKey) path else "$path.$k")
                }
                is J.Arr -> v.l.forEach { walk(it, path) }
                is J.Str -> {
                    val s = v.v
                    val ok = s in WORDS || CLOCK.matches(s) || (path.endsWith("age_band") && AGE.matches(s)) || (allowedText != null && s == allowedText && path == ".question.text")
                    if (!ok) bad += "word at $path"
                }
                else -> {}
            }
        }
        walk(payload, "")
        // and never a calendar date, anywhere
        if (QuestionGuard.hasDate(Json.write(payload))) bad += "a calendar date"
        return bad
    }
}

// ---------------------------------------------------------------- the typed question (I2)

object QuestionGuard {
    const val MAX = 200
    private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val URL = Regex("(?i)\\b(?:https?://|www\\.)\\S+")
    private val HANDLE = Regex("(?<![\\w])@\\w+")
    private val PHONE = Regex("\\+?\\d[\\d\\s().-]{5,}\\d")
    private val ISO = Regex("\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b")
    /** 12/03, 12/03/2026, 12.03.2026 (a decimal like 4.6 is not a date). */
    private val NUMERIC_DATE = Regex("\\b\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?\\b|\\b\\d{1,2}\\.\\d{1,2}\\.\\d{2,4}\\b")
    /** A month as a word: its full name or the usual short form ("5 marathons" is not a date). */
    private const val MON = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\.?(?![a-z])"
    private val DAY_MON = Regex("(?i)\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?$MON(?:,?\\s+(\\d{4}))?")
    private val MON_DAY = Regex("(?i)\\b$MON\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{4}))?\\b")
    private val NUM = Regex("\\d+(?:\\.\\d+)?")

    /** The question as it may be sent: emails, links, handles and phone numbers out; calendar dates as day offsets. */
    fun clean(raw: String, today: LocalDate): String {
        var s = raw.replace(Regex("\\s+"), " ").trim()
        s = EMAIL.replace(s, "[email removed]")
        s = URL.replace(s, "[link removed]")
        s = HANDLE.replace(s, "[name removed]")
        s = ISO.replace(s) { m -> offset(m.groupValues[1].toIntOrNull(), m.groupValues[2].toIntOrNull(), m.groupValues[3].toIntOrNull(), today) }
        s = DAY_MON.replace(s) { m -> offset(m.groupValues[3].toIntOrNull(), month(m.groupValues[2]), m.groupValues[1].toIntOrNull(), today) }
        s = MON_DAY.replace(s) { m -> offset(m.groupValues[3].toIntOrNull(), month(m.groupValues[1]), m.groupValues[2].toIntOrNull(), today) }
        s = PHONE.replace(s) { m -> if (m.value.count { it.isDigit() } >= 7) "[number removed]" else m.value }
        s = NUMERIC_DATE.replace(s, "[date removed]")
        if (s.length > MAX) s = s.substring(0, MAX).substringBeforeLast(' ').trimEnd() + "…"
        return s
    }

    /** True when [s] is a fixed point of [clean] (nothing left to take out). */
    fun isClean(s: String): Boolean = s.isNotBlank() && s.length <= MAX + 1 && !EMAIL.containsMatchIn(s) && !URL.containsMatchIn(s) &&
        !HANDLE.containsMatchIn(s) && !ISO.containsMatchIn(s) && !DAY_MON.containsMatchIn(s) && !MON_DAY.containsMatchIn(s) &&
        !NUMERIC_DATE.containsMatchIn(s) && PHONE.findAll(s).none { m -> m.value.count { it.isDigit() } >= 7 }

    fun hasDate(s: String): Boolean = ISO.containsMatchIn(s) || DAY_MON.containsMatchIn(s) || MON_DAY.containsMatchIn(s) || NUMERIC_DATE.containsMatchIn(s)

    fun numbers(s: String): List<Double> = NUM.findAll(s).mapNotNull { it.value.toDoubleOrNull() }.toList()

    private fun month(m: String): Int? = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        .indexOf(m.lowercase(Locale.UK).take(3)).takeIf { it >= 0 }?.plus(1)

    private fun offset(y: Int?, m: Int?, d: Int?, today: LocalDate): String {
        if (m == null || d == null) return "[date removed]"
        val date = try {
            if (y != null) LocalDate.of(y, m, d) else LocalDate.of(today.year, m, d).let { if (it.isAfter(today)) it.minusYears(1) else it }
        } catch (_: Exception) { return "[date removed]" }
        val off = ChronoUnit.DAYS.between(today, date)
        return if (off > 0 || off < -400) "[date removed]" else "day $off"
    }
}

// ---------------------------------------------------------------- the prompt and the request

object AiPrompt {
    val SYSTEM = """
        You explain a person's own fitness band numbers to them, in plain words.
        Rules:
        1. Use only the numbers in the data. Do not invent, estimate, count or average anything yourself. Quote a number exactly as it is given, or the difference between two numbers of the same metric.
        2. Every point rests on numbers: put the metric keys it uses in "metrics" and every number it quotes in "numbers". Write each number in the text as it appears in the data, with its unit.
        3. Days are offsets (day 0 = today, day -1 = yesterday) with weekday names. Name days by weekday or as today / yesterday. Never write a calendar date.
        4. No diagnosis, no medical advice, no medicines. Mention a doctor only when alerts.crossed is true.
        5. At most 5 points, each one or two short sentences.
        6. If the data cannot answer the question, give one point that says so, with empty "numbers".
        Answer only with JSON of this form: {"points":[{"text":"...","metrics":["key"],"numbers":[1]}]}
    """.trimIndent()

    /** Models with Groq's strict structured output (docs read 8 Dec 2026); the others get JSON object mode. */
    val STRICT: Set<String> = setOf("openai/gpt-oss-120b", "openai/gpt-oss-20b", "qwen/qwen3.8-27b", "meta-models/muse-spark-open")

    /** The default is the first of these the key can use (Groq's model list, read 8 Dec 2026). */
    val PREFER: List<String> = listOf("openai/gpt-oss-120b", "llama-3.3-70b-versatile", "openai/gpt-oss-20b", "qwen/qwen3.8-27b", "llama-3.1-8b-instant")

    /** Not chat models, or models that call outside tools (web search): never offered. */
    private val NOT_CHAT = Regex("(?i)whisper|orpheus|guard|tts|playai|compound|safeguard|embed")

    fun chatModels(ids: List<String>): List<String> {
        val ok = ids.filter { !NOT_CHAT.containsMatchIn(it) }.distinct()
        return PREFER.filter { it in ok } + ok.filter { it !in PREFER }.sorted()
    }

    fun defaultModel(ids: List<String>): String? = chatModels(ids).firstOrNull()

    fun schema(): J.Obj = jObj(
        "type" to jStr("object"),
        "properties" to jObj("points" to jObj(
            "type" to jStr("array"),
            "items" to jObj(
                "type" to jStr("object"),
                "properties" to jObj(
                    "text" to jObj("type" to jStr("string")),
                    "metrics" to jObj("type" to jStr("array"), "items" to jObj("type" to jStr("string"))),
                    "numbers" to jObj("type" to jStr("array"), "items" to jObj("type" to jStr("number"))),
                ),
                "required" to jArr(listOf(jStr("text"), jStr("metrics"), jStr("numbers"))),
                "additionalProperties" to J.Bool(false),
            ),
        )),
        "required" to jArr(listOf(jStr("points"))),
        "additionalProperties" to J.Bool(false),
    )

    /** The exact request body: the data goes as the user message (compact JSON). No key: that goes in a header only. */
    fun body(model: String, payload: J.Obj): J.Obj = jObj(
        "model" to jStr(model),
        "messages" to jArr(listOf(
            jObj("role" to jStr("system"), "content" to jStr(SYSTEM)),
            jObj("role" to jStr("user"), "content" to jStr(Json.write(payload))),
        )),
        "response_format" to if (model in STRICT) jObj("type" to jStr("json_schema"), "json_schema" to jObj("name" to jStr("points"), "strict" to J.Bool(true), "schema" to schema()))
        else jObj("type" to jStr("json_object")),
        "temperature" to jNum(0.2),
        "max_completion_tokens" to jNum(2000),
    )
}

// ---------------------------------------------------------------- the answer and the number check

data class AiPoint(val text: String, val metrics: List<String>, val numbers: List<Double>)

/** One answer, kept on the phone for the day. [sentId] = its request in the sent log. */
data class AiAnswer(val qKey: String, val question: String, val model: String, val points: List<AiPoint>, val dropped: Int, val at: Long, val sentId: Long, val day: LocalDate)

object AiCheck {
    class Result(val kept: List<AiPoint>, val dropped: Int, val reasons: List<String>)

    const val MAX_POINTS = 5
    const val MAX_CHARS = 400

    private val MEDICAL = Regex("(?i)diagnos|disease|disorder|arrhythmi|fibrillation|\\bafib\\b|apnoea|apnea|infection|covid|diabet|hypertension|medicat|medicine|prescri|\\bdrug")
    private val DOCTOR = Regex("(?i)doctor|physician|\\bgp\\b|clinic|cardiolog|medical (help|advice|attention)")

    /** Groq's answer text (the message content) to points; throws [Json.Bad] if it is not the asked-for JSON. */
    fun parse(content: String): List<AiPoint> {
        val t = content.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val root = Json.parse(t) as? J.Obj ?: throw Json.Bad("not an object")
        val arr = root.arr("points") ?: throw Json.Bad("no points")
        return arr.l.mapNotNull { p ->
            val o = p as? J.Obj ?: return@mapNotNull null
            val text = o.str("text") ?: return@mapNotNull null
            AiPoint(text, o.arr("metrics")?.l?.mapNotNull { (it as? J.Str)?.v }.orEmpty(), o.arr("numbers")?.l?.mapNotNull { (it as? J.Num)?.v }.orEmpty())
        }
    }

    fun check(points: List<AiPoint>, reg: Registry): Result {
        val kept = ArrayList<AiPoint>()
        val reasons = ArrayList<String>()
        for (p in points) {
            val why = why(p, reg)
            // 5.2 row 16 (P-23): checked as sent (minutes), then shown as every screen writes a duration ("6 h 35 m")
            if (why == null && kept.size < MAX_POINTS) kept += p.copy(text = durations(tidy(p.text)), metrics = p.metrics.mapNotNull { reg.metricOf(it) }.distinct())
            else reasons += why ?: "more than $MAX_POINTS points"
        }
        return Result(kept, points.size - kept.size, reasons)
    }

    fun tidy(s: String): String = s.replace(Regex("[*_#`]"), "").replace(Regex("\\s+"), " ").trim()

    private const val NUM_WORD = "(\\d{1,3}(?:,\\d{3})+|\\d+)"
    // "min" as a duration, not a pace ("6 min/km")
    private const val MIN_WORD = "\\s*(?:minutes|minute|mins|min)\\b(?!\\s*/)"
    private val DUR_RANGE = Regex("(?<![\\w.,:])$NUM_WORD\\s*(?:to|-|–)\\s*$NUM_WORD$MIN_WORD", RegexOption.IGNORE_CASE)
    private val DUR_ONE = Regex("(?<![\\w.,:])$NUM_WORD$MIN_WORD", RegexOption.IGNORE_CASE)

    /**
     * 5.2 row 16 (critic P-23): whole minutes in an answer that passed the number check, written with Fmt.dur as every
     * screen writes a duration: "you slept 395 min" -> "you slept 6 h 35 m", "390 to 425 min" -> "6 h 30 m to 7 h 5 m".
     */
    fun durations(s: String): String {
        fun d(x: String): String? = x.replace(",", "").toIntOrNull()?.let { Fmt.dur(it) }
        val r = DUR_RANGE.replace(s) { m -> val a = d(m.groupValues[1]); val b = d(m.groupValues[2]); if (a != null && b != null) "$a to $b" else m.value }
        return DUR_ONE.replace(r) { m -> d(m.groupValues[1]) ?: m.value }
    }

    /** Null = the point may be shown; else why it is dropped. */
    fun why(p: AiPoint, reg: Registry): String? {
        val text = tidy(p.text)
        if (text.isEmpty()) return "empty"
        if (text.length > MAX_CHARS) return "too long"
        if (MEDICAL.containsMatchIn(text)) return "medical words"
        if (DOCTOR.containsMatchIn(text) && !reg.alertCrossed) return "mentions a doctor with no alert crossed"
        val cited = p.metrics.mapNotNull { reg.metricOf(it) }.distinct()
        val cands = cited.flatMap { reg.byMetric[it].orEmpty() }
        val nums = numbersIn(text, reg) ?: return "a day or week not in the data"
        if (nums.isNotEmpty() && cited.isEmpty()) return "cites no metric from the data"
        for (n in nums) if (!matches(n, cands, reg)) return "number ${Json.num(n.v)} not in the data"
        for (x in p.numbers) {
            // a day offset listed as a number is not a claim about a value
            if (x <= 0 && x == Math.rint(x) && x.toInt() in reg.dayOffsets) continue
            if (!matches(Tok(x, 0.0), cands, reg)) return "number ${Json.num(x)} not in the data"
        }
        return null
    }

    /** A number found in the text: its value, half its own rounding, and what it is (minutes of a duration, a clock time, % or x). */
    class Tok(val v: Double, val half: Double, val minutes: Boolean = false, val clock: Boolean = false, val pct: Boolean = false, val times: Boolean = false, val span: Boolean = false)

    private val DAYREF = Regex("(?i)\\b(day|week)\\s*([-+]?\\d+)")
    private val ZONE = Regex("(?i)\\bzone\\s*[1-5]\\b")
    private val CLOCK = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b")
    private val HM = Regex("(?i)\\b(\\d+)\\s*(?:h|hr|hrs|hours?)\\s*(?:and\\s*)?(\\d+)\\s*(?:m|min|mins|minutes?)\\b")
    private val H = Regex("(?i)(?<![\\w.])(\\d+(?:\\.\\d+)?)\\s*(?:h|hr|hrs|hours?)\\b")
    private val SPAN = Regex("^\\s*-?\\s*(?:days?|nights?|weeks?)\\b", RegexOption.IGNORE_CASE)
    private val PLAIN = Regex("(?<![\\w.])([-+]?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?)(?!st\\b|nd\\b|rd\\b|th\\b)(\\s*%|\\s*k\\b|\\s*x\\b|\\s*times\\b)?")

    private fun halfOf(s: String): Double {
        val dot = s.indexOf('.')
        return if (dot < 0) 0.5 else 0.5 * 10.0.pow(-(s.length - dot - 1))
    }

    /** The numbers in [text] (null = it names a day or week offset that is not in the data). */
    fun numbersIn(raw: String, reg: Registry): List<Tok>? {
        var t = raw.replace('−', '-').replace('–', '-').replace(' ', ' ').replace(' ', ' ').replace(' ', ' ')
        val out = ArrayList<Tok>()
        for (m in DAYREF.findAll(t)) {
            val n = m.groupValues[2].toIntOrNull() ?: return null
            val isDay = m.groupValues[1].lowercase(Locale.UK) == "day"
            val set = if (isDay) reg.dayOffsets else reg.weekOffsets
            if (n !in set && -n !in set) return null
        }
        t = DAYREF.replace(t, " ")
        t = ZONE.replace(t, " ")
        for (m in CLOCK.findAll(t)) out += Tok(m.groupValues[1].toDouble() * 60 + m.groupValues[2].toDouble(), 0.0, clock = true)
        t = CLOCK.replace(t, " ")
        for (m in HM.findAll(t)) out += Tok(m.groupValues[1].toDouble() * 60 + m.groupValues[2].toDouble(), 0.5, minutes = true)
        t = HM.replace(t, " ")
        for (m in H.findAll(t)) { val s = m.groupValues[1]; out += Tok(s.toDouble() * 60, halfOf(s) * 60, minutes = true) }
        t = H.replace(t, " ")
        for (m in PLAIN.findAll(t)) {
            val s = m.groupValues[1].replace(",", "")
            val v = s.toDoubleOrNull() ?: continue
            val suf = m.groupValues[2].trim().lowercase(Locale.UK)
            out += when (suf) {
                "k" -> Tok(v * 1000, halfOf(s) * 1000)
                "%" -> Tok(v, halfOf(s), pct = true)
                "x", "times" -> Tok(v, halfOf(s), times = true)
                else -> Tok(v, halfOf(s), span = SPAN.containsMatchIn(t.substring(m.range.last + 1)))
            }
        }
        return out
    }

    private const val EPS = 1e-6

    private fun inMinutes(c: PNum): Pair<Double, Double>? = when {
        c.unit.startsWith("min") -> c.v to c.half
        c.unit == "h" -> c.v * 60 to c.half * 60
        else -> null
    }

    fun matches(n: Tok, cands: List<PNum>, reg: Registry): Boolean {
        val x = n.v
        val ax = abs(x)
        // the typed question's own numbers, and window sizes before "days" / "nights" / "weeks"
        if (!n.minutes && !n.clock && !n.pct && reg.structural.any { abs(it - ax) <= n.half + EPS }) return true
        if (n.span && reg.spans.any { abs(it - ax) <= n.half + EPS }) return true
        // a clock time can only be a sleep time, whichever metric the point cites
        if (n.clock) return reg.byMetric.values.any { l -> l.any { it.clock && circ(it.v, x) <= it.half + EPS } }
        // as given
        for (c in cands) {
            if (c.clock) continue
            if (n.minutes) { val (v, h) = inMinutes(c) ?: continue; if (abs(abs(v) - ax) <= h + n.half + EPS) return true; continue }
            if (n.pct && c.unit != "%") continue
            if (n.times) continue
            if (abs(c.v - x) <= c.half + n.half + EPS || abs(abs(c.v) - ax) <= c.half + n.half + EPS) return true
        }
        // a plain difference, ratio or change in % of two numbers of the same metric
        val byMetric = cands.groupBy { it.metric }
        for ((_, list) in byMetric) {
            for (a in list) for (b in list) {
                if (a === b || a.unit == Registry.WORDS || b.unit == Registry.WORDS || a.unit == Registry.COUNT || b.unit == Registry.COUNT) continue
                if (n.minutes) {
                    val (va, ha) = inMinutes(a) ?: continue
                    val (vb, hb) = inMinutes(b) ?: continue
                    if (abs(abs(va - vb) - ax) <= ha + hb + n.half + EPS) return true
                    continue
                }
                if (a.clock != b.clock) continue
                if (a.unit != b.unit && a.unit.isNotEmpty() && b.unit.isNotEmpty()) continue
                val d = if (a.clock) circ(a.v, b.v) else abs(a.v - b.v)
                if (!n.pct && !n.times && abs(d - ax) <= a.half + b.half + n.half + EPS) return true
                if (a.clock) continue
                // ratios: every corner of a ± half over b ± half
                val ra = listOf(a.v - a.half, a.v + a.half)
                val rb = listOf(b.v - b.half, b.v + b.half).filter { abs(it) > EPS }
                if (rb.isEmpty()) continue
                val ratios = ra.flatMap { p -> rb.map { q -> p / q } }
                val lo = ratios.min(); val hi = ratios.max()
                if (n.times && ax >= lo - n.half - EPS && ax <= hi + n.half + EPS) return true
                if (n.pct) {
                    val chLo = min(abs((lo - 1) * 100), abs((hi - 1) * 100)); val chHi = max(abs((lo - 1) * 100), abs((hi - 1) * 100))
                    val spans0 = (lo - 1) * (hi - 1) <= 0
                    if (ax >= (if (spans0) 0.0 else chLo) - n.half - EPS && ax <= chHi + n.half + EPS) return true
                    if (ax >= lo * 100 - n.half - EPS && ax <= hi * 100 + n.half + EPS) return true
                }
            }
        }
        return false
    }

    private fun circ(a: Double, b: Double): Double { val d = abs(a - b) % 1440; return min(d, 1440 - d) }
}

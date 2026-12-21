package app.small.airlive

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/*
 * Air Live 4.13 fork A: V5 one day, every lane. A day as stacked lanes on one time axis (sleep stages, heart rate, steps,
 * activity, place, phone use, meetings and your taps); touch any minute to read every lane at it. Pure logic here (the
 * day window, the lane model from what the app already keeps, the readout at a minute, the day's summary per lane; JVM
 * tests in LanesTest.kt); the Android reads in LanesAndroid.kt; the screens in ClearLanes.kt. Nothing is a model or a
 * guess: every lane shows what was measured or logged, a lane with nothing kept says so in its row.
 */

/** The eight lanes, top to bottom. */
enum class LaneId(val label: String) {
    SLEEP("Sleep"), HEART("Heart"), STEPS("Steps"), ACTIVITY("Activity"), PLACE("Place"), PHONE("Phone"), MEETINGS("Meetings"), TAPS("Taps"),
}

/** A stretch on a lane: minutes [from, to) after the day's start; [kind] per lane (see [LaneMath]); [words] for the readout. */
data class LSpan(val from: Int, val to: Int, val kind: Int, val words: String) {
    val minutes: Int get() = to - from
}

/** A tap on the taps lane at minute [at] after the day's start ([kind]: [LaneMath.TAP], [LaneMath.NOTE] or [LaneMath.DAY_NOTE]). */
data class LTick(val at: Int, val kind: Int, val words: String)

/**
 * One lane of the day. [none] = the lane has no data, with why ("no data", "needs Usage access"); [empty] = it has data and
 * nothing happened (the row says it: "No meetings"); [knownFrom] = the minute its data starts (the phone's screen events
 * Android still holds), 0 = all day.
 */
class LaneRow(
    val id: LaneId, val spans: List<LSpan> = emptyList(), val ticks: List<LTick> = emptyList(),
    val none: String? = null, val empty: String? = null, val knownFrom: Int = 0,
) {
    val has: Boolean get() = none == null
    /** The words the row shows instead of marks (null = it draws its marks). */
    val words: String? get() = none ?: empty?.takeIf { spans.isEmpty() && ticks.isEmpty() }
}

/**
 * One day on every lane: [minutes] from [startMs] (the day's start: local midnight, or the hour your day ends at, 4.13 V10).
 * [upTo] = minutes up to now (today), else all. [hr]: the band's heart rate per minute (0 = no reading; null = none all
 * day). [steps]: steps per minute (null = none kept); from [phoneFrom] on (today, after the band's newest synced minute)
 * they are the phone's (-1 = never). [hours]: each full local hour (minute, hour of day).
 */
class LaneDay(
    val date: LocalDate, val zone: ZoneId, val endMin: Int, val startMs: Long, val minutes: Int, val upTo: Int,
    val hr: IntArray?, val steps: IntArray?, val phoneFrom: Int, val rows: List<LaneRow>, val hours: List<Pair<Int, Int>>,
    /** The day is still going (today). */
    val today: Boolean,
) {
    fun row(id: LaneId): LaneRow = rows.first { it.id == id }
    /** The lanes with data (of 8). */
    val withData: Int get() = rows.count { it.has }
    val hrLo: Int get() = hr?.filter { it > 0 }?.minOrNull() ?: 0
    val hrHi: Int get() = hr?.maxOrNull() ?: 0
}

/** Everything the lanes are built from (the Android side reads it; tests make it up). */
class LaneIn(
    val date: LocalDate, val zone: ZoneId, val endMin: Int, val nowMs: Long,
    /** The band's minutes (live and synced, merged) of each local day the window touches. */
    val hearts: List<HeartDay> = emptyList(),
    /** The heart graph's lanes (4.2c) of each local day the window touches: workouts, recordings, steps, stages, places. */
    val lanes: List<DayLanes> = emptyList(),
    /** Your circuits (3.2). */
    val circuits: List<CircuitRun> = emptyList(),
    /** Screen-on spans (from, to); null = no Usage access. [screenFrom] = the oldest screen event Android still holds. */
    val screen: List<Pair<Long, Long>>? = null,
    val screenFrom: Long? = null,
    /** Calendar busy times (start, end; titles are never read); null = the calendar is not allowed. */
    val meetings: List<Pair<Long, Long>>? = null,
    /** Quick-log taps (time, kind: "coffee", "alcohol" ...). */
    val taps: List<Pair<Long, String>> = emptyList(),
    /** Notes on the heart graph (4.2c). */
    val notes: List<HrNote> = emptyList(),
    /** Day notes (4.13 V7) on this day: (the time written, or the day's start when written on another day; words). */
    val dayNotes: List<Pair<Long, String>> = emptyList(),
)

/** The readout at one minute: its clock, each lane's value (lane, words, has a value), and the whole as one line. */
class LaneRead(val minute: Int, val clock: String, val items: List<Triple<LaneId, String, Boolean>>, val line: String)

object LaneMath {
    const val MIN = 60_000L
    /** A hole of 1 or 2 minutes in the heart line is joined over; 3 minutes or more stays open (as 4.2a). */
    const val JOIN = 2
    /** Taps within this many minutes of the touched minute are named in the readout. */
    const val NEAR = 10
    /** Android keeps the screen's events for about a week. */
    const val SCREEN_DAYS = 6L

    // sleep kinds (4.2c's stage order) and asleep with no stage data
    const val AWAKE = 0
    const val REM = 1
    const val CORE = 2
    const val DEEP = 3
    const val ASLEEP = 4
    // activity kinds
    const val WORKOUT = 0
    const val ROUTE = 1
    const val CIRCUIT = 2
    // place kinds
    const val NAMED = 0
    const val UNNAMED = 1
    const val MOVING = 2
    // tap kinds
    const val TAP = 0
    const val NOTE = 1
    const val DAY_NOTE = 2

    const val NO_DATA = "no data"
    const val NEEDS_USAGE = "needs Usage access"
    const val NO_CALENDAR = "calendar not allowed"
    const val PLACES_OFF = "Places is off"

    // ------------------------------------------------------------ the day window

    /** The day's start and end (ms): [date] at [endMin] after midnight to the next day at the same clock time. */
    fun window(date: LocalDate, zone: ZoneId, endMin: Int): Pair<Long, Long> {
        val e = endMin.coerceIn(0, 23 * 60 + 59)
        if (e == 0) return date.atStartOfDay(zone).toInstant().toEpochMilli() to date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val t = LocalTime.of(e / 60, e % 60)
        return date.atTime(t).atZone(zone).toInstant().toEpochMilli() to date.plusDays(1).atTime(t).atZone(zone).toInstant().toEpochMilli()
    }

    /** The day an instant belongs to when days end at [endMin] after midnight (0 = midnight). */
    fun dayOf(ms: Long, zone: ZoneId, endMin: Int): LocalDate {
        val z = Instant.ofEpochMilli(ms).atZone(zone)
        val d = z.toLocalDate()
        return if (z.hour * 60 + z.minute < endMin.coerceIn(0, 23 * 60 + 59)) d.minusDays(1) else d
    }

    /** The local dates a window touches (the day itself, and the next when the day ends after midnight). */
    fun localDays(s0: Long, s1: Long, zone: ZoneId): List<LocalDate> {
        val a = Instant.ofEpochMilli(s0).atZone(zone).toLocalDate()
        val b = Instant.ofEpochMilli(s1 - 1).atZone(zone).toLocalDate()
        val out = ArrayList<LocalDate>()
        var d = a
        while (!d.isAfter(b)) { out += d; d = d.plusDays(1) }
        return out
    }

    /** The minute after the day's start at clock time [clockMin] (a clock before [endMin] is on the next calendar day); null = not in the day. */
    fun minuteOfClock(date: LocalDate, zone: ZoneId, endMin: Int, clockMin: Int): Int? {
        val (s0, s1) = window(date, zone, endMin)
        val c = clockMin.coerceIn(0, 23 * 60 + 59)
        val day = if (c < endMin) date.plusDays(1) else date
        val t = day.atTime(c / 60, c % 60).atZone(zone).toInstant().toEpochMilli()
        if (t < s0 || t >= s1) return null
        return ((t - s0) / MIN).toInt()
    }

    /** Each full local hour in the window: (minute after the start, hour of day). A clock change skips or repeats one. */
    fun hours(startMs: Long, minutes: Int, zone: ZoneId): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var z = Instant.ofEpochMilli(startMs).atZone(zone)
        if (z.minute != 0 || z.second != 0 || z.nano != 0) z = z.truncatedTo(ChronoUnit.HOURS).plusHours(1)
        val end = startMs + minutes * MIN
        while (true) {
            val t = z.toInstant().toEpochMilli()
            if (t >= end) break
            out += ((t - startMs) / MIN).toInt() to z.hour
            z = z.plusHours(1)
        }
        return out
    }

    /** "14:32" for an instant. */
    fun clock(ms: Long, zone: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime())

    /** The clock at a minute of the day. */
    fun clockAt(d: LaneDay, m: Int): String = clock(d.startMs + m * MIN, d.zone)

    // ------------------------------------------------------------ building the lanes

    /** Minutes [from, to) of an absolute span inside the day (clipped); null = outside it. */
    fun clip(fromMs: Long, toMs: Long, startMs: Long, n: Int): Pair<Int, Int>? {
        if (toMs <= fromMs) return null
        val a = Math.floorDiv(fromMs - startMs, MIN).coerceIn(0L, n.toLong()).toInt()
        val b = Math.floorDiv(toMs - startMs + MIN - 1, MIN).coerceIn(0L, n.toLong()).toInt()
        return if (b > a) a to b else null
    }

    /** Spans sorted, with touching or overlapping spans of the same kind and words joined into one. */
    fun join(spans: List<LSpan>): List<LSpan> {
        val out = ArrayList<LSpan>()
        for (s in spans.sortedWith(compareBy({ it.from }, { it.to }))) {
            val k = out.indexOfLast { it.kind == s.kind && it.words == s.words && s.from <= it.to }
            if (k >= 0) out[k] = out[k].copy(to = max(out[k].to, s.to)) else out += s
        }
        return out.sortedWith(compareBy({ it.from }, { it.to }))
    }

    private fun stageWords(k: Int): String = when (k) {
        AWAKE -> "Awake in the night"
        REM -> "REM sleep"
        CORE -> "Core sleep"
        DEEP -> "Deep sleep"
        else -> "Asleep (no stage data)"
    }

    /** "Run (band workout)", "Walk (route)", "Recorded route". */
    fun actWords(a: ActSeg): String = when (a.src) {
        ActSrc.RECORDED -> if (a.name == "Recording") "Recorded route" else "${a.name} (route)"
        else -> "${a.name} (band workout)"
    }

    /** "Circuit: Push-ups, Squats". */
    fun circuitWords(c: CircuitRun): String = if (c.names.isEmpty()) "Circuit" else "Circuit: " + c.names.joinToString(", ")

    /** The quick log's words for a tap kind ("coffee" -> "Coffee"). */
    fun tapWords(kind: String): String = PhoneMath.HABITS.firstOrNull { it.first == kind }?.second ?: kind.replaceFirstChar { it.uppercase() }

    /** Runs of heart readings, holes of up to [JOIN] minutes joined over; minutes before [upTo] only. */
    fun heartRuns(hr: IntArray, upTo: Int): List<IntRange> {
        val out = ArrayList<IntRange>()
        var a = -1
        var last = -1
        for (m in 0 until min(upTo, hr.size)) {
            if (hr[m] <= 0) continue
            if (a >= 0 && m - last - 1 <= JOIN) { last = m; continue }
            if (a >= 0) out += a..last
            a = m
            last = m
        }
        if (a >= 0) out += a..last
        return out
    }

    /** Steps per bin of [bin] minutes (the band's) and the phone's share ([phoneFrom] on); null without steps. */
    fun bins(d: LaneDay, bin: Int): Pair<FloatArray, FloatArray>? {
        val st = d.steps ?: return null
        val n = (d.minutes + bin - 1) / bin
        val band = FloatArray(n)
        val phone = FloatArray(n)
        for (m in 0 until min(d.upTo, st.size)) {
            val v = st[m]
            if (v <= 0) continue
            if (d.phoneFrom in 0..m) phone[m / bin] += v.toFloat() else band[m / bin] += v.toFloat()
        }
        return band to phone
    }

    /** The lanes of one day from [i]. */
    fun build(i: LaneIn): LaneDay {
        val (s0, s1) = window(i.date, i.zone, i.endMin)
        val n = ((s1 - s0) / MIN).toInt()
        val upTo = when {
            i.nowMs >= s1 -> n
            i.nowMs <= s0 -> 0
            else -> min(n, ((i.nowMs - s0) / MIN).toInt() + 1)
        }
        val today = i.nowMs in s0 until s1

        // heart: the band's minutes by absolute time
        val hr = IntArray(n)
        var hrAny = false
        for (h in i.hearts) for (k in 0 until min(h.bpm.size, h.minutes)) {
            val v = h.bpm[k]
            if (v <= 0) continue
            val m = Math.floorDiv(h.startMs + k * MIN - s0, MIN)
            if (m >= 0L && m < n) { hr[m.toInt()] = v; hrAny = true }
        }

        // steps: the band's per minute; today the phone's after the band's newest synced minute
        val steps = IntArray(n)
        var stepsAny = false
        var phoneFrom = -1
        for (l in i.lanes) {
            if (l.steps != null) stepsAny = true
            val to = l.stepsTo
            if (to != null && l.phoneSteps != null) {
                val pm = Math.floorDiv(to - s0, MIN)
                if (pm < n) { phoneFrom = pm.coerceAtLeast(0L).toInt(); stepsAny = true }
            }
            for (k in 0 until l.minutes) {
                val t = l.startMs + k * MIN
                val m = Math.floorDiv(t - s0, MIN)
                if (m < 0L || m >= n) continue
                val band = l.steps?.getOrNull(k) ?: 0
                val v = if (band > 0) band else if (to != null && t >= to) (l.phoneSteps?.getOrNull(k) ?: 0).coerceAtLeast(0) else 0
                if (v > 0) steps[m.toInt()] = v
            }
        }

        val rows = ArrayList<LaneRow>()
        val noBand = !hrAny && !stepsAny

        // sleep: the stage runs of the nights that touch the day, and nights shared without stages
        val runs = i.lanes.flatMap { it.stages }.distinctBy { Triple(it.fromMs, it.toMs, it.stage) }
        val sleepSpans = ArrayList<LSpan>()
        for (r in runs) clip(r.fromMs, r.toMs, s0, n)?.let { (a, b) -> sleepSpans += LSpan(a, b, r.stage.coerceIn(0, 3), stageWords(r.stage)) }
        val sessions = i.lanes.flatMap { it.sleeps }.distinct()
        for ((a0, b0) in sessions) {
            if (runs.any { it.fromMs < b0 && it.toMs > a0 }) continue
            clip(a0, b0, s0, n)?.let { (a, b) -> sleepSpans += LSpan(a, b, ASLEEP, stageWords(ASLEEP)) }
        }
        rows += if (sleepSpans.isEmpty() && (i.lanes.isEmpty() || noBand)) LaneRow(LaneId.SLEEP, none = NO_DATA)
        else LaneRow(LaneId.SLEEP, join(sleepSpans), empty = "No sleep logged")

        rows += if (hrAny) LaneRow(LaneId.HEART) else LaneRow(LaneId.HEART, none = NO_DATA)
        rows += if (stepsAny) LaneRow(LaneId.STEPS) else LaneRow(LaneId.STEPS, none = NO_DATA)

        // activity: the band's workouts, your recorded routes, your circuits
        val acts = ArrayList<LSpan>()
        for (l in i.lanes) for (a in l.acts) {
            if (a.src == ActSrc.PHONE) continue
            clip(a.fromMs, a.toMs, s0, n)?.let { (x, y) -> acts += LSpan(x, y, if (a.src == ActSrc.RECORDED) ROUTE else WORKOUT, actWords(a)) }
        }
        for (c in i.circuits) clip(c.start, c.end, s0, n)?.let { (x, y) -> acts += LSpan(x, y, CIRCUIT, circuitWords(c)) }
        rows += if (acts.isEmpty() && i.lanes.isEmpty()) LaneRow(LaneId.ACTIVITY, none = NO_DATA)
        else LaneRow(LaneId.ACTIVITY, join(acts), empty = "No workouts, circuits or routes")

        // place: stays at your saved places (or not), moving between two stays
        val segs = i.lanes.mapNotNull { it.places }
        rows += when {
            i.lanes.isEmpty() -> LaneRow(LaneId.PLACE, none = NO_DATA)
            segs.isEmpty() -> LaneRow(LaneId.PLACE, none = PLACES_OFF)
            else -> {
                val stays = join(segs.flatten().mapNotNull { p ->
                    clip(p.fromMs, p.toMs, s0, n)?.let { (a, b) -> LSpan(a, b, if (p.name == null) UNNAMED else NAMED, p.name ?: "A place not saved") }
                })
                if (stays.isEmpty()) LaneRow(LaneId.PLACE, none = "no trail kept")
                else {
                    val out = ArrayList(stays)
                    for (k in 0 until stays.size - 1) {
                        val a = stays[k].to
                        val b = stays[k + 1].from
                        if (b > a) out += LSpan(a, b, MOVING, "Moving")
                    }
                    LaneRow(LaneId.PLACE, out.sortedBy { it.from })
                }
            }
        }

        // phone use: screen on and off (never which apps)
        rows += when {
            i.screen == null -> LaneRow(LaneId.PHONE, none = NEEDS_USAGE)
            i.screenFrom == null || i.screenFrom >= min(s1, max(s0 + 1, i.nowMs)) -> {
                val old = ChronoUnit.DAYS.between(i.date, dayOf(i.nowMs, i.zone, i.endMin)) > SCREEN_DAYS
                LaneRow(LaneId.PHONE, none = if (old) "Android keeps screen events about a week" else "no screen events")
            }
            else -> {
                val spans = join(i.screen.mapNotNull { (a, b) -> clip(a, b, s0, n)?.let { (x, y) -> LSpan(x, y, 0, "Phone on") } })
                val known = Math.floorDiv(i.screenFrom - s0, MIN).coerceIn(0L, n.toLong()).toInt()
                LaneRow(LaneId.PHONE, spans, empty = if (known > 0) "Screen off from ${clock(i.screenFrom, i.zone)} (the oldest Android still holds)" else "Screen off all day", knownFrom = known)
            }
        }

        // meetings: busy times from your calendar, titles never read
        rows += if (i.meetings == null) LaneRow(LaneId.MEETINGS, none = NO_CALENDAR)
        else LaneRow(LaneId.MEETINGS, join(i.meetings.mapNotNull { (a, b) ->
            clip(a, b, s0, n)?.let { (x, y) -> LSpan(x, y, 0, "Meeting ${clock(a, i.zone)}–${clock(b, i.zone)}") }
        }), empty = "No meetings in your calendar")

        // your taps: the quick log, notes on the heart graph, day notes
        val ticks = ArrayList<LTick>()
        fun tick(t: Long, kind: Int, w: String) {
            if (t < s0 || t >= s1) return
            ticks += LTick(((t - s0) / MIN).toInt(), kind, w)
        }
        i.taps.forEach { (t, k) -> tick(t, TAP, tapWords(k)) }
        i.notes.forEach { tick(it.atMs, NOTE, "Note: ${it.words}") }
        i.dayNotes.forEach { (t, w) -> tick(t, DAY_NOTE, "Day note: $w") }
        rows += LaneRow(LaneId.TAPS, ticks = ticks.sortedBy { it.at }, empty = "No taps")

        return LaneDay(
            i.date, i.zone, i.endMin, s0, n, upTo, if (hrAny) hr else null, if (stepsAny) steps else null, phoneFrom, rows,
            hours(s0, n, i.zone), today,
        )
    }

    // ------------------------------------------------------------ reading the lanes

    private fun at(r: LaneRow, m: Int): List<LSpan> = r.spans.filter { m >= it.from && m < it.to }

    /** Every lane's value at minute [m]: (lane, words, has a value). */
    fun read(d: LaneDay, m0: Int): LaneRead {
        val m = m0.coerceIn(0, max(0, d.minutes - 1))
        val later = m >= d.upTo
        val items = ArrayList<Triple<LaneId, String, Boolean>>()
        for (r in d.rows) {
            val none = r.none
            val item: Pair<String, Boolean> = when {
                none != null -> none.replaceFirstChar { it.uppercase() } to false
                r.id == LaneId.HEART -> {
                    val v = d.hr?.getOrNull(m) ?: 0
                    when { later -> "Not yet" to false; v > 0 -> Fmt.bpm(v) to true; else -> "No reading" to false }
                }
                r.id == LaneId.STEPS -> {
                    val v = d.steps?.getOrNull(m) ?: 0
                    when {
                        later -> "Not yet" to false
                        v > 0 -> "${Fmt.count(v)} a min" + (if (d.phoneFrom in 0..m) " (phone)" else "") to true
                        else -> "None recorded" to false
                    }
                }
                r.id == LaneId.TAPS -> {
                    val near = r.ticks.filter { kotlin.math.abs(it.at - m) <= NEAR }
                    if (near.isEmpty()) "No taps" to false else near.joinToString(", ") { "${it.words} ${clockAt(d, it.at)}" } to true
                }
                r.id == LaneId.PHONE && m < r.knownFrom -> "No data (older than Android keeps)" to false
                else -> {
                    val sp = at(r, m)
                    when {
                        sp.isNotEmpty() -> sp.joinToString(" + ") { it.words } to true
                        later -> "Not yet" to false
                        else -> when (r.id) {
                            LaneId.SLEEP -> "None logged" to false
                            LaneId.ACTIVITY -> "None" to false
                            LaneId.PLACE -> "No trail then" to false
                            LaneId.PHONE -> "Off" to true
                            LaneId.MEETINGS -> "No meeting" to false
                            else -> "None" to false
                        }
                    }
                }
            }
            items += Triple(r.id, item.first, item.second)
        }
        val clock = clockAt(d, m)
        return LaneRead(m, clock, items, clock + " · " + items.joinToString(" · ") { (id, v, has) -> piece(id, v, has) })
    }

    /** One lane's piece of the readout line: "Heart 96 bpm", "Phone on", "Steps: none recorded", "No taps". */
    fun piece(id: LaneId, v: String, has: Boolean): String = when {
        has && id == LaneId.HEART -> "Heart $v"
        has && id == LaneId.STEPS -> "Steps $v"
        has && id == LaneId.PHONE -> if (v == "Off") "Phone off" else v
        has -> v
        (id == LaneId.TAPS || id == LaneId.MEETINGS) && v.startsWith("No ") -> v
        v.startsWith("Places") || v.startsWith("Android") -> "${id.label}: $v"
        else -> "${id.label}: ${v.replaceFirstChar { it.lowercase() }}"
    }

    /** The day per lane, in words: what each lane holds over the whole day (and the readings behind it). */
    fun summary(d: LaneDay): List<Pair<LaneId, String>> = d.rows.map { r ->
        val none = r.none
        r.id to when {
            none != null -> none.replaceFirstChar { it.uppercase() }
            r.id == LaneId.HEART -> {
                val hr = d.hr!!
                val n = hr.count { it > 0 }
                "${Fmt.range(d.hrLo, d.hrHi)} bpm over ${Fmt.count(n)} minute${if (n == 1) "" else "s"} with a reading"
            }
            r.id == LaneId.STEPS -> {
                val st = d.steps!!
                var band = 0
                var phone = 0
                for (m in 0 until min(d.upTo, st.size)) if (d.phoneFrom in 0..m) phone += st[m] else band += st[m]
                "${Fmt.count(band + phone)} steps" + if (phone > 0) " (${Fmt.count(phone)} from the phone)" else ""
            }
            r.words != null -> r.words!!
            r.id == LaneId.SLEEP -> {
                val by = IntArray(5)
                r.spans.forEach { by[it.kind.coerceIn(0, 4)] += it.minutes }
                val asleep = by[REM] + by[CORE] + by[DEEP] + by[ASLEEP]
                val parts = listOfNotNull(
                    by[DEEP].takeIf { it > 0 }?.let { "deep ${Fmt.dur(it)}" }, by[CORE].takeIf { it > 0 }?.let { "core ${Fmt.dur(it)}" },
                    by[REM].takeIf { it > 0 }?.let { "REM ${Fmt.dur(it)}" }, by[ASLEEP].takeIf { it > 0 }?.let { "no stages ${Fmt.dur(it)}" },
                )
                "${Fmt.dur(asleep)} asleep" + (if (parts.isNotEmpty()) " (${parts.joinToString(", ")})" else "") +
                    if (by[AWAKE] > 0) ", awake ${Fmt.dur(by[AWAKE])} in the night" else ""
            }
            r.id == LaneId.PHONE -> {
                val on = r.spans.sumOf { it.minutes }
                "On ${Fmt.dur(on)}, ${r.spans.size} time${if (r.spans.size == 1) "" else "s"}" +
                    if (r.knownFrom > 0) " (from ${clockAt(d, r.knownFrom)}, the oldest Android still holds)" else ""
            }
            r.id == LaneId.MEETINGS -> {
                val k = r.spans.size
                "$k meeting${if (k == 1) "" else "s"}, ${Fmt.dur(r.spans.sumOf { it.minutes })}"
            }
            r.id == LaneId.TAPS -> {
                val shown = r.ticks.take(4).joinToString(", ") { "${it.words} ${clockAt(d, it.at)}" }
                "${r.ticks.size}: $shown" + if (r.ticks.size > 4) ", and ${r.ticks.size - 4} more" else ""
            }
            else -> {
                // activity and place: time per name, longest first
                val by = LinkedHashMap<String, Int>()
                r.spans.forEach { by[it.words] = (by[it.words] ?: 0) + it.minutes }
                by.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${Fmt.dur(it.value)}" }
            }
        }
    }

    /** "00:00 to 24:00" or "04:00 to 04:00 the next day". */
    fun windowWords(endMin: Int): String = if (endMin <= 0) "00:00 to 24:00" else "${Fmt.clock(endMin)} to ${Fmt.clock(endMin)} the next day"

    /** The chart's TalkBack words with no minute touched: the day and each lane's summary. */
    fun overview(d: LaneDay): String = "One day on every lane, ${Fmt.date(d.date, d.date)}, ${windowWords(d.endMin)}. " +
        summary(d).joinToString(". ") { (id, w) -> "${id.label}: $w" } + "."
}

// ---------------------------------------------------------------- the part

/** What this part draws (OutUi.lanes): the days read for the screens, by date. */
data class LanesUi(
    val ready: Boolean = false,
    val days: Map<LocalDate, LaneDay> = emptyMap(),
)

sealed interface LanesCmd {
    /** A screen shows [date]: read its lanes (again). */
    data class Want(val date: LocalDate) : LanesCmd
    /** The screen showing [date] closed. */
    data class Leave(val date: LocalDate) : LanesCmd
    /** Delete all data (Settings > Band and data) removed this part's folder: drop the live state too. */
    data object Cleared : LanesCmd
}

object LanesText {
    /** One privacy paragraph (empty = nothing kept). */
    const val PRIVACY = "One day, every lane (4.13): keeps nothing of its own. While its screen is open it reads, on this phone, what " +
        "Air Live already keeps for that day (your band's minutes, sleep stages and workouts, your recorded routes, circuits, " +
        "trail and saved places, quick-log taps and notes), the screen turning on and off from Usage access when you have " +
        "allowed it (never which apps) and the start and end of your calendar's busy times when you have allowed the " +
        "calendar (titles are not read). The last days it read (4 at most) stay in memory only, until Air Live's process ends " +
        "or you use Delete all history; nothing is written to a file and nothing is sent."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "A day as stacked lanes on one time axis" to "a view of one day's kept data, lane by lane (each number has its own sheet)",
    )
    val NUMS: List<Num> = emptyList()
}

object LanesPart : OutPart {
    /** Days kept in memory at most. */
    const val KEEP = 4
    private val wanted = HashMap<LocalDate, Int>()
    private val queued = HashSet<LocalDate>()
    private var lastAt = 0L
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "lanes").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }

    override fun init(app: Context) {
        Out.set { it.copy(lanes = it.lanes.copy(ready = true)) }
    }

    /** Today's lanes keep filling: read again at most once a minute while a screen shows today. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        lastAt = now
        val today = LaneMath.dayOf(now, ZoneId.systemDefault(), DayClock.endMin)
        if (synchronized(wanted) { today in wanted }) load(today)
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Lanes) return
        when (val x = c.c) {
            is LanesCmd.Want -> {
                synchronized(wanted) { wanted[x.date] = (wanted[x.date] ?: 0) + 1 }
                load(x.date)
            }
            is LanesCmd.Leave -> synchronized(wanted) {
                val k = (wanted[x.date] ?: 0) - 1
                if (k <= 0) wanted.remove(x.date) else wanted[x.date] = k
            }
            LanesCmd.Cleared -> {
                synchronized(wanted) { wanted.clear() }
                Out.set { it.copy(lanes = LanesUi(true)) }
            }
        }
    }

    /** Reads [d]'s lanes on the part's one background thread (one read per date at a time). */
    private fun load(d: LocalDate) {
        synchronized(queued) { if (!queued.add(d)) return }
        try {
            pool.execute {
                try {
                    val day = LaneDroid.load(d)
                    if (day != null) Out.set { st ->
                        val keep = synchronized(wanted) { wanted.keys.toSet() }
                        var m = st.lanes.days + (d to day)
                        if (m.size > KEEP) m = m.filterKeys { it == d || it in keep }
                        if (m.size > KEEP) m = mapOf(d to day)
                        st.copy(lanes = st.lanes.copy(ready = true, days = m))
                    }
                } catch (_: Exception) {
                } finally {
                    synchronized(queued) { queued.remove(d) }
                }
            }
        } catch (_: Exception) {
            synchronized(queued) { queued.remove(d) }
        }
    }
}

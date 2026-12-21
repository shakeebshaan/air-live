package app.small.airlive

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

// 4.7 After effects and your heart in your day, fork H: N8 aftermath curves, N9 a response curve for every log button (and
// the log buttons you add yourself), N10 decision log with your state, O13 illness look-back. Pure logic here (JVM tests);
// the reads of the band's minutes in AftermathAndroid.kt, the screens in ClearAftermath.kt.

// ---------------------------------------------------------------- N8 aftermath curves

/** N8: the kinds of event whose next 3 days are lined up. [title] on rows; [after] starts the one-line answer. */
enum class AfterEvent(val key: String, val title: String, val after: String) {
    HARD("hard", "A hard workout day", "After a hard workout day"),
    SHORT("short", "A night under 6 hours", "After a night under 6 h"),
    DRINK("drink", "A drink", "After a drink"),
    TRAVEL("travel", "A travel day", "After a travel day"),
}

/** N8: the three numbers followed after each event ([up] = higher is better). */
enum class AfterNum(val title: String, val unit: String, val up: Boolean) {
    REST("Resting heart rate", "bpm", false),
    HRV("Heart rate variability", "ms", true),
    SLEEP("Sleep", "min", true);

    fun of(r: DayRec): Double? = when (this) {
        REST -> r.rest
        HRV -> r.hrv
        SLEEP -> r.night?.asleep?.toDouble()
    }

    /** "+3 bpm", "−6 ms", "−42 min". */
    fun change(v: Double): String = if (this == SLEEP) Fmt.change(v, 0, "min") else Fmt.change(v, 0, unit)

    /** "resting heart rate", for the middle of a sentence. */
    val lower: String get() = if (this == HRV) "HRV" else title.lowercase()
}

/**
 * One number's average change on days 1, 2 and 3 after the event ([delta], null = no event had both values), against the
 * usual of the 30 days before each event; [n] = events behind each day; [half] = half the width of the usual middle half
 * (from Norm.sd, so never zero), averaged over the events (inside it = "back to usual").
 */
data class AfterLine(val num: AfterNum, val delta: List<Double?>, val n: List<Int>, val half: Double?) {
    /** The first day (1 to 3) the average change is inside your usual middle half; null = not by day 3. */
    val backBy: Int?
        get() {
            val h = half ?: return null
            for (k in 0 until 3) { val d = delta[k] ?: continue; if (abs(d) <= h) return k + 1 }
            return null
        }

    /** How far day [k] (1-based) is from usual, in units of the usual half-width (0 when unknown). */
    fun size(k: Int): Double = delta.getOrNull(k - 1)?.let { d -> half?.takeIf { it > 0 }?.let { abs(d) / it } } ?: 0.0
}

/** N8: one kind of event: the event days found ([events], newest last) and the lines; shown only from [Aftermath.MIN] events with data. */
data class AfterSet(val kind: AfterEvent, val events: List<LocalDate>, val used: Int, val lines: List<AfterLine>) {
    val enough: Boolean get() = used >= Aftermath.MIN

    /** The line that moved most on its first day with data (the event's own night is never its first day). */
    fun lead(): AfterLine? = lines.filter { l -> l.delta.any { it != null } }.maxByOrNull { l -> l.size(firstDay(l)) }

    /** Day 1, except a short night's own sleep (that night is the event itself): day 2. */
    fun firstDay(l: AfterLine): Int = if (kind == AfterEvent.SHORT && l.num == AfterNum.SLEEP) 2 else 1
}

object Aftermath {
    /** Events with data before a kind is shown. */
    const val MIN = 5
    /** A hard workout day: this many minutes at zone 3 or above, in one band workout or in the day's band minutes. */
    const val HARD_MIN = 30
    /** A short night: under this many minutes asleep. */
    const val SHORT_NIGHT = 360
    /** The usual: the days before the event. */
    const val USUAL_DAYS = 30L
    /** Half the middle half of a normal spread, in spreads (the middle half is 1.349 spreads wide). */
    const val HALF = 0.6745

    /** A tap before 04:00 belongs to the evening before. */
    fun eveningOf(ms: Long, zone: ZoneId): LocalDate {
        val z = Instant.ofEpochMilli(ms).atZone(zone)
        return if (z.hour < 4) z.toLocalDate().minusDays(1) else z.toLocalDate()
    }

    /**
     * The event days of [kind] before [today] (day 1 after them is today or earlier):
     * hard = a band workout of [HARD_MIN]+ minutes whose average heart rate is in zone 3 or above, or [HARD_MIN]+ of the
     * day's band minutes at zone 3 or above ([zone3] = those minutes per day; no zones = none found);
     * short = the evening a night under 6 hours asleep started (day 1 = the morning it ended);
     * drink = a quick-log alcohol tap; travel = the last day of each run of days tagged travel (W2).
     */
    fun events(
        kind: AfterEvent, days: List<DayRec>, today: LocalDate, zone: ZoneId, workouts: List<Workout>, zones: Zones?,
        zone3: Map<LocalDate, Int>, habits: List<Pair<Long, String>>, tags: Map<LocalDate, String>,
    ): List<LocalDate> {
        val out = java.util.TreeSet<LocalDate>()
        when (kind) {
            AfterEvent.HARD -> {
                if (zones != null) {
                    for (w in workouts) {
                        val mins = ChronoUnit.MINUTES.between(w.start, w.end)
                        val hr = w.avgHr ?: continue
                        if (mins >= HARD_MIN && zones.zoneOf(hr) >= 3) out += w.start.atZone(zone).toLocalDate()
                    }
                    for ((d, m) in zone3) if (m >= HARD_MIN) out += d
                }
            }
            AfterEvent.SHORT -> for (r in days) { val n = r.night ?: continue; if (n.asleep < SHORT_NIGHT) out += r.date.minusDays(1) }
            AfterEvent.DRINK -> for ((t, k) in habits) if (k == "alcohol") out += eveningOf(t, zone)
            AfterEvent.TRAVEL -> {
                val travel = tags.filterValues { it == DayTag.TRAVEL.key }.keys
                for (d in travel) if (d.plusDays(1) !in travel) out += d
            }
        }
        return out.filter { it.isBefore(today) }
    }

    /**
     * N8: for each event day E, each number on E+1, E+2, E+3 minus the median of the [USUAL_DAYS] days before E (tagged
     * days left out, 7 values at least), averaged over the events. A short night's own sleep (day 1) is left out.
     */
    fun set(kind: AfterEvent, events: List<LocalDate>, days: List<DayRec>, skip: Set<LocalDate>): AfterSet {
        val by = days.associateBy { it.date }
        val sums = Array(AfterNum.entries.size) { DoubleArray(3) }
        val ns = Array(AfterNum.entries.size) { IntArray(3) }
        val halves = Array(AfterNum.entries.size) { ArrayList<Double>() }
        var used = 0
        for (e in events) {
            var any = false
            for (num in AfterNum.entries) {
                val base = (1L..USUAL_DAYS).mapNotNull { k -> e.minusDays(k).takeIf { it !in skip }?.let { by[it] }?.let(num::of) }
                val norm = Stats.norm(base) ?: continue
                var got = false
                for (k in 1..3) {
                    if (kind == AfterEvent.SHORT && num == AfterNum.SLEEP && k == 1) continue
                    val v = by[e.plusDays(k.toLong())]?.let(num::of) ?: continue
                    sums[num.ordinal][k - 1] += v - norm.med
                    ns[num.ordinal][k - 1]++
                    got = true
                }
                if (got) { halves[num.ordinal] += norm.sd * HALF; any = true }
            }
            if (any) used++
        }
        val lines = AfterNum.entries.map { num ->
            val i = num.ordinal
            AfterLine(num, (0 until 3).map { k -> if (ns[i][k] == 0) null else sums[i][k] / ns[i][k] }, ns[i].toList(), halves[i].takeIf { it.isNotEmpty() }?.average())
        }
        return AfterSet(kind, events, used, lines)
    }

    /** Every kind at once. */
    fun all(
        days: List<DayRec>, today: LocalDate, zone: ZoneId, workouts: List<Workout>, zones: Zones?, zone3: Map<LocalDate, Int>,
        habits: List<Pair<Long, String>>, tags: Map<LocalDate, String>,
    ): List<AfterSet> = AfterEvent.entries.map { k -> set(k, events(k, days, today, zone, workouts, zones, zone3, habits, tags), days, tags.keys) }

    /** Minutes at zone 3 or above in a day's band minutes (0 when no zones). */
    fun zone3(m: Minutes, zones: Zones?): Int = if (zones == null) 0 else m.hr.count { it > 0 && zones.zoneOf(it) >= 3 }

    /**
     * The one-line answer: "After a night under 6 h: resting heart rate +3 bpm the next day, back to usual by day 3 (7 events)";
     * null before [MIN] events.
     */
    fun line(s: AfterSet): String? {
        if (!s.enough) return null
        val l = s.lead() ?: return null
        val k = s.firstDay(l)
        val d = l.delta[k - 1] ?: return null
        val when1 = if (k == 1) "the next day" else "on day $k"
        val back = l.backBy
        val tail = when {
            back != null && back <= k -> "inside your usual range"
            back != null -> "back to usual by day $back"
            else -> l.delta[2]?.let { "still ${l.num.change(it)} on day 3" } ?: "not back to usual by day 3"
        }
        return "${s.kind.after}: ${l.num.lower} ${l.num.change(d)} $when1, $tail (${s.used} events)"
    }

    /** "3 of 5 events so far". */
    fun soFar(s: AfterSet): String = "${s.used} of $MIN events so far"

    /**
     * 5.2 B1 (N8 on Today): the kind whose event was yesterday, so today is day 1 after it, among the kinds shown (from
     * [MIN] events, with a line); of two or more, the one whose lead number moves most on its first day. Null otherwise.
     */
    fun dayAfter(sets: List<AfterSet>, today: LocalDate): AfterSet? {
        val y = today.minusDays(1)
        return sets.filter { it.enough && it.events.lastOrNull() == y && line(it) != null }
            .maxByOrNull { set -> set.lead()?.let { it.size(set.firstDay(it)) } ?: 0.0 }
    }
}

// ---------------------------------------------------------------- N9 response curves

/**
 * N9: one log button's curve. [bins] = the average difference (bpm) in 5-minute steps from 30 minutes before the tap to
 * 2 hours after (30 steps, step 6 starts at the tap; null = no data), against the same clock minutes on days without that
 * tap. [used] taps had enough still band minutes; [noData] taps were left out for lack of them. [p] = a one-sample t-test
 * of each tap's average difference over the first hour against 0. [peak] = the largest difference after the tap (signed);
 * [lasts] = minutes after the tap the difference stays at 2 bpm or more on the peak's side (null = it never reaches 2).
 */
data class Response(
    val kind: String, val title: String, val taps: Int, val used: Int, val noData: Int, val pool: Int,
    val bins: List<Double?>, val p: Double?, val peak: Double?, val lasts: Int?,
) {
    val enough: Boolean get() = used >= Responses.MIN_TAPS
    /** A change that clears both bars: 2 bpm or more and the chance check (p under 0.05). */
    val clear: Boolean get() = enough && p != null && p < 0.05 && peak != null && abs(peak) >= Responses.CLEAR && lasts != null
}

object Responses {
    const val MIN_TAPS = 8
    const val BEFORE = 30
    const val AFTER = 120
    const val BIN = 5
    const val BINS = (BEFORE + AFTER) / BIN
    /** The bin that starts at the tap. */
    const val AT = BEFORE / BIN
    /** Days without the tap the curve is set against. */
    const val MATCH_DAYS = 30
    /** Still minutes after a tap needed to use it. */
    const val MIN_STILL = 20
    /** A change this size or more counts (bpm). */
    const val CLEAR = 2.0

    const val MEAL = "meal"
    /** 4.8 R12: a medicine or supplement from the dose log ("med:<name>"). */
    const val MED = "med:"

    /** The buttons with a curve: coffee, a meal (meal taps and the quick log's late meal), alcohol, your own, then (4.8)
     *  each medicine or supplement of the dose log. */
    fun kinds(own: List<String>, meds: List<String> = emptyList()): List<Pair<String, String>> =
        listOf("coffee" to "Coffee", MEAL to "A meal", "alcohol" to "Alcohol") + own.map { OwnButtons.PREFIX + it to it } + meds.map { MED + it to it }

    /** The taps of [kind] (ms): the quick log's, for a meal also Eating and fasting's meal taps, for an item the doses taken. */
    fun tapsOf(kind: String, habits: List<Pair<Long, String>>, meals: List<Long>, doses: Map<String, List<Long>> = emptyMap()): List<Long> = when {
        kind == MEAL -> (habits.filter { it.second == "late meal" }.map { it.first } + meals).sorted()
        kind.startsWith(MED) -> doses[kind.removePrefix(MED)].orEmpty().sorted()
        else -> habits.filter { it.second == kind }.map { it.first }.sorted()
    }

    /** The band's heart rate at [date] minute [m] when that minute and the one before had no band steps; else null. */
    fun still(mins: Map<LocalDate, Minutes>, date: LocalDate, m: Int): Int? {
        var d = date
        var i = m
        if (i < 0) { d = d.minusDays(1); i += 1440 } else if (i >= 1440) { d = d.plusDays(1); i -= 1440 }
        val day = mins[d] ?: return null
        if (i !in 0 until day.size) return null
        val hr = day.hr[i]
        if (hr <= 0 || day.steps[i] > 0) return null
        val prevSteps = if (i > 0) day.steps[i - 1] else mins[d.minusDays(1)]?.steps?.lastOrNull() ?: return null
        return if (prevSteps > 0) null else hr
    }

    /**
     * N9: each tap's still minutes from [BEFORE] before to [AFTER] after, minus the average of the same clock minutes on the
     * [MATCH_DAYS] newest days with band minutes and no tap of this kind; averaged per tap in 5-minute steps, then over taps.
     */
    fun curve(kind: String, title: String, taps: List<Long>, mins: Map<LocalDate, Minutes>, zone: ZoneId): Response {
        val tapDays = taps.map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.toSet()
        val pool = mins.filter { (d, m) -> d !in tapDays && m.worn() >= 60 }.keys.sortedDescending().take(MATCH_DAYS)
        val cache = HashMap<Int, Double?>()
        fun matched(shift: Int, minute: Int): Double? = cache.getOrPut(shift * 1440 + minute) {
            val v = pool.mapNotNull { p -> still(mins, p.plusDays(shift.toLong()), minute) }
            if (v.size < 3) null else v.average()
        }
        val tapBins = ArrayList<Array<Double?>>()
        val firstHour = ArrayList<Double>()
        var noData = 0
        for (t in taps) {
            val z = Instant.ofEpochMilli(t).atZone(zone)
            val d0 = z.toLocalDate()
            val m0 = z.hour * 60 + z.minute
            val sums = DoubleArray(BINS)
            val ns = IntArray(BINS)
            var after = 0
            val hour = ArrayList<Double>()
            for (o in -BEFORE until AFTER) {
                val abs0 = m0 + o
                val shift = Math.floorDiv(abs0, 1440)
                val minute = Math.floorMod(abs0, 1440)
                val v = still(mins, d0.plusDays(shift.toLong()), minute) ?: continue
                val base = matched(shift, minute) ?: continue
                val diff = v - base
                val b = (o + BEFORE) / BIN
                sums[b] += diff; ns[b]++
                if (o >= 0) after++
                if (o in 0 until 60) hour += diff
            }
            if (after < MIN_STILL) { noData++; continue }
            tapBins += Array(BINS) { if (ns[it] == 0) null else sums[it] / ns[it] }
            if (hour.size >= 5) firstHour += hour.average()
        }
        val bins = (0 until BINS).map { b -> tapBins.mapNotNull { it[b] }.takeIf { it.isNotEmpty() }?.average() }
        val p = oneSampleP(firstHour)
        var peakB = -1
        for (b in AT until BINS) { val v = bins[b] ?: continue; if (peakB < 0 || abs(v) > abs(bins[peakB]!!)) peakB = b }
        val peak = if (peakB < 0) null else bins[peakB]
        var lasts: Int? = null
        if (peak != null && abs(peak) >= CLEAR) {
            var q = peakB
            while (q + 1 < BINS) { val v = bins[q + 1] ?: break; if (v * peak <= 0 || abs(v) < CLEAR) break; q++ }
            lasts = (q - AT + 1) * BIN
        }
        return Response(kind, title, taps.size, tapBins.size, noData, pool.size, bins, p, peak, lasts)
    }

    /** Two-sided p value of a one-sample t-test of [v] against 0 (3 values at least; null before). */
    fun oneSampleP(v: List<Double>): Double? {
        if (v.size < 3) return null
        val m = v.average()
        val sd = sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
        if (sd < 1e-9) return if (abs(m) < 1e-9) 1.0 else 0.0
        return Chance.tTwoSided(m / (sd / sqrt(v.size.toDouble())), (v.size - 1).toDouble())
    }

    /** "Coffee: +6 bpm for 70 minutes" / "No clear change: +1 bpm at most (p = 0.214)" / "5 of 8 taps so far". */
    fun line(r: Response): String = when {
        !r.enough -> "${r.used} of $MIN_TAPS taps so far" + (if (r.noData > 0) " · ${r.noData} left out" else "")
        r.clear -> "${r.title}: ${Fmt.change(r.peak!!, 0, "bpm")} for ${r.lasts} minutes"
        else -> "${r.title}: no clear change" + (r.peak?.let { " (${Fmt.change(it, 0, "bpm")} at most" + (r.p?.let { p -> ", ${Chance.pWords(p)}" } ?: "") + ")" } ?: "")
    }
}

// ---------------------------------------------------------------- own log buttons

/** N9: log buttons you add yourself (Today > Quick log), kept as names; a tap logs "own:<name>" in the quick log. */
object OwnButtons {
    const val MAX = 6
    const val LEN = 20
    const val PREFIX = "own:"

    /** Letters, digits and single spaces, at most [LEN] characters; null when nothing is left. */
    fun clean(raw: String): String? {
        val s = raw.filter { it.isLetterOrDigit() || it == ' ' }.split(' ').filter { it.isNotEmpty() }.joinToString(" ").take(LEN).trim()
        return s.ifEmpty { null }
    }

    /** [list] with [raw] added; null when it is empty after cleaning, already there (any case) or the list is full. */
    fun add(list: List<String>, raw: String): List<String>? {
        val n = clean(raw) ?: return null
        if (list.size >= MAX || list.any { it.equals(n, ignoreCase = true) }) return null
        return list + n
    }

    fun parse(text: String): List<String> = text.lineSequence().mapNotNull { clean(it) }.distinctBy { it.lowercase() }.take(MAX).toList()
    fun format(list: List<String>): String = list.joinToString("") { "$it\n" }
}

// ---------------------------------------------------------------- N10 decision log

/**
 * N10: one big decision and your state when you tapped: the band's heart rate (null = no live reading) against your usual
 * for that hour ([usual]), last night's minutes asleep, the sleep debt (minutes), the HRV status ("in", "below", "above"
 * your range, null = not known), and later your own [good] / bad tap (null = not rated yet).
 */
data class Decision(val at: Long, val bpm: Int?, val usual: Int?, val sleep: Int?, val debt: Int?, val hrv: String?, val good: Boolean? = null) {
    fun line(): String = listOf(at, bpm ?: "", usual ?: "", sleep ?: "", debt ?: "", hrv ?: "", when (good) { true -> "good"; false -> "bad"; null -> "" }).joinToString(",")

    companion object {
        fun parse(l: String): Decision? {
            val p = l.split(',')
            if (p.size < 7) return null
            val at = p[0].toLongOrNull() ?: return null
            return Decision(at, p[1].toIntOrNull(), p[2].toIntOrNull(), p[3].toIntOrNull(), p[4].toIntOrNull(), p[5].ifEmpty { null },
                when (p[6]) { "good" -> true; "bad" -> false; else -> null })
        }
    }
}

/** N10: one state and how your rated decisions in it went. */
data class DecisionGroup(val label: String, val good: Int, val n: Int) {
    val pct: Int get() = if (n == 0) 0 else (good * 100.0 / n).roundToInt()
}

object Decisions {
    /** Rated decisions before the counts by state show. */
    const val MIN = 20
    /** A group shows from this many rated decisions. */
    const val GROUP_MIN = 3
    /** Rested = sleep debt under this many minutes; "with 2 hours of sleep debt" = this many or more. */
    const val RESTED = 60
    const val DEBT = 120
    /** "Heart up" = this many bpm or more over the usual for that hour. */
    const val UP = 10

    /** The HRV status words of Insights' hrvStatus as kept here. */
    fun hrvKey(label: String?): String? = when (label) {
        "BELOW YOUR RANGE" -> "below"
        "ABOVE YOUR RANGE" -> "above"
        "IN RANGE" -> "in"
        else -> null
    }

    /**
     * The state at [at]: [bpm] only when the band is live; the usual for this weekday and hour (A12), else the hour over
     * all days, else the resting heart rate; last night = the newest night that ended today or yesterday.
     */
    fun snapshot(at: Long, zone: ZoneId, bpm: Int?, ins: Ins?, rest: Int?): Decision {
        val z = Instant.ofEpochMilli(at).atZone(zone)
        val wd = z.dayOfWeek.value - 1
        val usual = ins?.usual?.getOrNull(wd)?.getOrNull(z.hour) ?: ins?.usualAll?.getOrNull(z.hour) ?: rest?.toDouble()
        val today = z.toLocalDate()
        val night = ins?.year?.lastOrNull { (it.date == today || it.date == today.minusDays(1)) && it.night != null }?.night
        return Decision(at, bpm, usual?.roundToInt(), night?.asleep, ins?.debt?.owed, hrvKey(ins?.hrvStatus?.label))
    }

    fun rated(l: List<Decision>): List<Decision> = l.filter { it.good != null }

    /** The states, each with its rated decisions: rested, sleep debt 2 h+, heart up, heart at usual, HRV below, HRV in or above. */
    fun groups(l: List<Decision>): List<DecisionGroup> {
        val r = rated(l)
        fun g(label: String, f: (Decision) -> Boolean): DecisionGroup { val m = r.filter(f); return DecisionGroup(label, m.count { it.good == true }, m.size) }
        return listOf(
            g("When rested (sleep debt under 1 h)") { it.debt != null && it.debt < RESTED },
            g("With 2 hours of sleep debt or more") { it.debt != null && it.debt >= DEBT },
            g("Heart $UP+ bpm over your usual") { it.bpm != null && it.usual != null && it.bpm - it.usual >= UP },
            g("Heart near your usual") { it.bpm != null && it.usual != null && it.bpm - it.usual < UP },
            g("HRV below your range") { it.hrv == "below" },
            g("HRV in or above your range") { it.hrv == "in" || it.hrv == "above" },
        ).filter { it.n >= GROUP_MIN }
    }

    /** "Good calls: 71 % when rested, 44 % with 2 hours of sleep debt" (from [MIN] rated; null before or with no groups). */
    fun headline(l: List<Decision>): String? {
        if (rated(l).size < MIN) return null
        val gs = groups(l)
        val rested = gs.firstOrNull { it.label.startsWith("When rested") }
        val debt = gs.firstOrNull { it.label.startsWith("With 2 hours") }
        val parts = listOfNotNull(rested?.let { "${Fmt.pct(it.pct)} when rested" }, debt?.let { "${Fmt.pct(it.pct)} with 2 hours of sleep debt" })
        if (parts.isNotEmpty()) return "Good calls: " + parts.joinToString(", ")
        val all = rated(l)
        return "Good calls: ${Fmt.pct(all.count { it.good == true } * 100.0 / all.size)} of ${all.size}"
    }

    /** "12 of 20 rated". */
    fun soFar(l: List<Decision>): String = "${rated(l).size} of $MIN rated"

    /** "Heart 84 bpm, 12 over your usual · slept 6 h 10 m · sleep debt 1 h 30 m · HRV below your range". */
    fun stateWords(d: Decision): String = listOfNotNull(
        if (d.bpm == null) "no live heart reading" else "heart ${Fmt.bpm(d.bpm)}" + (d.usual?.let { u -> val x = d.bpm - u; if (x == 0) ", at your usual" else ", ${abs(x)} ${if (x > 0) "over" else "under"} your usual" } ?: ""),
        d.sleep?.let { "slept ${Fmt.dur(it)}" },
        d.debt?.let { "sleep debt ${Fmt.dur(it)}" },
        d.hrv?.let { "HRV ${if (it == "in") "in" else it} your range" },
    ).joinToString(" · ")
}

// ---------------------------------------------------------------- O13 illness look-back

/** O13: one day before a sick date ([back] days before it): each reading minus your usual, null = no reading. */
data class IllDay(val back: Int, val rest: Double?, val hrv: Double?, val skin: Double?, val breath: Double?)

/** O13: one sick date: the 7 days before it, how many days the usual stood on, and the first day the off-day flag was up in the 3 days before. */
data class IllLook(val date: LocalDate, val days: List<IllDay>, val usualDays: Int, val flag: LocalDate?) {
    val hasData: Boolean get() = days.any { d -> d.rest != null || d.hrv != null || d.skin != null || d.breath != null }
}

/** O13: your own picture over [n] sick dates (from 2): the average of each day before; [flagged] of [n] had the off-day flag up. */
data class IllPicture(val n: Int, val days: List<IllDay>, val flagged: Int)

object IllBack {
    const val DAYS = 7
    /** The off-day flag counts when it was up this many days before the date or fewer. */
    const val FLAG_DAYS = 3
    /** Sick dates with data before your own picture shows. */
    const val MIN = 2

    fun parse(text: String): List<LocalDate> = text.lineSequence().mapNotNull { runCatching { LocalDate.parse(it.trim()) }.getOrNull() }.distinct().sorted().toList()
    fun format(l: List<LocalDate>): String = l.sorted().joinToString("") { "$it\n" }

    /**
     * The 7 days before [date], each reading minus the median of the 30 days before that week (days 8 to 37 before;
     * tagged days left out, 7 values at least); skin temperature is already the band's own change from its usual, so it
     * is set against the same median of those changes.
     */
    fun look(date: LocalDate, days: List<DayRec>, skip: Set<LocalDate>): IllLook {
        val by = days.associateBy { it.date }
        val base = (8L..37L).mapNotNull { k -> date.minusDays(k).takeIf { it !in skip }?.let { by[it] } }
        fun med(f: (DayRec) -> Double?): Double? = Stats.norm(base.mapNotNull(f))?.med
        val mr = med { it.rest }
        val mh = med { it.hrv }
        val ms = med { it.skin }
        val mb = med { it.breath }
        val out = (DAYS downTo 1).map { k ->
            val r = by[date.minusDays(k.toLong())]
            fun d(v: Double?, m: Double?) = if (v == null || m == null) null else v - m
            IllDay(k, d(r?.rest, mr), d(r?.hrv, mh), d(r?.skin, ms), d(r?.breath, mb))
        }
        val flag = (FLAG_DAYS downTo 1).map { date.minusDays(it.toLong()) }.firstOrNull { Insights.offDayConfirmed(days, it, skip) != null }
        return IllLook(date, out, base.size, flag)
    }

    /** Your own picture from [MIN] dates with data: the average change of each day before. */
    fun picture(looks: List<IllLook>): IllPicture? {
        val l = looks.filter { it.hasData }
        if (l.size < MIN) return null
        fun avg(k: Int, f: (IllDay) -> Double?): Double? = l.mapNotNull { x -> x.days.firstOrNull { it.back == k }?.let(f) }.takeIf { it.isNotEmpty() }?.average()
        val days = (DAYS downTo 1).map { k -> IllDay(k, avg(k) { it.rest }, avg(k) { it.hrv }, avg(k) { it.skin }, avg(k) { it.breath }) }
        return IllPicture(l.size, days, l.count { it.flag != null })
    }

    /** "The off-day flag (two nights in a row) was up in the 3 days before 1 of 3 sick dates". */
    fun flagLine(p: IllPicture): String =
        "The off-day flag (two nights in a row) was up in the $FLAG_DAYS days before ${p.flagged} of ${p.n} sick dates"

    /** "Resting heart rate +4 bpm, HRV −9 ms" for one day (only the readings that moved, rounded); null = none. */
    fun dayWords(d: IllDay): String? = listOfNotNull(
        d.rest?.let { "resting heart rate ${Fmt.change(it, 0, "bpm")}" },
        d.hrv?.let { "HRV ${Fmt.change(it, 0, "ms")}" },
        d.skin?.let { "skin ${Fmt.change(tenth(it), 1, "°C")}" },
        d.breath?.let { "breathing ${Fmt.change(tenth(it), 1, "a minute")}" },
    ).takeIf { it.isNotEmpty() }?.joinToString(", ")

    /** Rounded to 0.1 first, so a change under 0.05 reads 0.0, not +0.0. */
    private fun tenth(v: Double): Double = Math.round(v * 10) / 10.0
}

// ---------------------------------------------------------------- the part

/** What the after-effect screens draw (OutUi.after). */
data class AfterUi(
    val ready: Boolean = false,
    /** N9: your own log buttons. */
    val buttons: List<String> = emptyList(),
    /** N10: the decisions, oldest first. */
    val decisions: List<Decision> = emptyList(),
    /** O13: the dates you got sick. */
    val ills: List<LocalDate> = emptyList(),
    /** N8 and N9, worked out off the main thread from the band's days and minutes (null = not yet). */
    val sets: List<AfterSet>? = null,
    val curves: List<Response>? = null,
    /** False = no zones yet (age), so hard workout days cannot be found. */
    val zones: Boolean = true,
)

sealed interface AfterCmd {
    data class AddButton(val name: String) : AfterCmd
    data class RemoveButton(val name: String) : AfterCmd
    /** N10: store a big decision now, with the state. */
    data object Decide : AfterCmd
    data class Rate(val at: Long, val good: Boolean?) : AfterCmd
    data class DeleteDecision(val at: Long) : AfterCmd
    data class AddIll(val date: LocalDate) : AfterCmd
    data class RemoveIll(val date: LocalDate) : AfterCmd
    /** Delete all data (Settings > Band and data) removed filesDir/after: drop this part's live state too. */
    data object Cleared : AfterCmd
}

object AfterText {
    /** One privacy paragraph. */
    const val PRIVACY = "After effects and decisions (4.7): the log buttons you add, the big decisions you tap (the time, the heart rate " +
        "then, your usual for that hour, last night's sleep, sleep debt, HRV status and your good or bad tap) and the dates you mark " +
        "as getting sick are kept on this phone in three small files until you delete them or use Delete all history. The curves after " +
        "events and log taps are worked out on this phone from the band's days and minutes already kept, and never leave it."
    val CARDS: Map<String, Src> = mapOf("After effects" to Src.WORKED, "After yesterday" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        "After effects" to "a list of events; each curve's averages are on its screen",
        // 5.2 B1: the Today card says After effects' own line for yesterday's kind; its averages are on that screen
        "After yesterday" to "After effects' line for yesterday's kind of event; each day's average is on its screen",
    )
    val FEATURES: Map<String, String> = mapOf("Log buttons you add yourself" to "a log setting")
    val NUMS: List<Num> = listOf(
        Num("afterEffects", Src.WORKED, listOf("What a hard workout day, a short night, a drink or a travel day"),
            "Not a recovery plan or a diagnosis: the average of your own days after each kind of event, against your usual before it.",
            "Few events make it shaky, and two events close together count in each other's days.", keys = listOf("After effects")),
        Num("logCurve", Src.WORKED, listOf("Your heart rate around each log button"),
            "Not what a coffee, a meal or a drink does to everyone: your own average around your taps.",
            "It rests on when you tapped: a tap long after the cup moves the curve. Only still minutes count.", keys = listOf("After each log button")),
        Num("decisions", Src.WORKED, listOf("Your state when you made big decisions"),
            "Not a judgement of the decisions: your own good and bad taps, counted by your state when you made them.",
            "Your own good or bad tap; 20 decisions is a small count, and a state with few decisions moves a lot with one more.",
            keys = listOf("Decisions and your state")),
        Num("illBack", Src.WORKED, listOf("The 7 days before each date you got sick"),
            "Not an illness detector or a diagnosis: your band's readings lined up by the days before a date you set.",
            "Skin temperature and breathing are night readings and are often missing; a few dates make the picture shaky.",
            keys = listOf("Before you got sick")),
    )
}

object AfterPart : OutPart {
    private var dir: File? = null
    private var lastKey: Any? = null
    private var lastAt = 0L

    override fun init(app: Context) {
        val d = File(app.filesDir, "after")
        dir = d
        fun read(n: String) = try { File(d, n).takeIf { it.exists() }?.zText().orEmpty() } catch (_: Exception) { "" }
        val buttons = OwnButtons.parse(read("buttons.csv"))
        val decisions = read("decisions.csv").lineSequence().mapNotNull { Decision.parse(it) }.toList()
        val ills = IllBack.parse(read("ill.csv"))
        Out.set { it.copy(after = it.after.copy(ready = true, buttons = buttons, decisions = decisions, ills = ills)) }
    }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    /** Works N8 and N9 out again (off the main thread) once a minute at most, when the days, the log or the buttons changed. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        val key = listOf(s.ins?.today, s.ins?.year?.size, s.ins?.year?.lastOrNull(), s.phone.habits.size, s.phone.habits.lastOrNull(), s.out.after.buttons, s.zones, s.out.tags.tags.size,
            s.out.food.items.map { it.name }, s.out.food.doses.size)
        lastAt = now
        if (key == lastKey && s.out.after.sets != null) return
        lastKey = key
        AfterWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.After) return
        val u = Out.state.after
        when (val x = c.c) {
            is AfterCmd.AddButton -> OwnButtons.add(u.buttons, x.name)?.let { b -> write("buttons.csv", OwnButtons.format(b)); Out.set { it.copy(after = it.after.copy(buttons = b)) } }
            is AfterCmd.RemoveButton -> { val b = u.buttons - x.name; write("buttons.csv", OwnButtons.format(b)); Out.set { it.copy(after = it.after.copy(buttons = b)) } }
            AfterCmd.Decide -> {
                val s = Out.ui()
                val live = (s.connected || s.out.guard.sim) && s.bpm != null && s.hrStaleS < 10
                val d = Decisions.snapshot(System.currentTimeMillis(), ZoneId.systemDefault(), if (live) s.bpm else null, s.ins, s.history?.restingHr ?: s.restLatest?.first)
                decisions(u.decisions + d)
            }
            is AfterCmd.Rate -> decisions(u.decisions.map { if (it.at == x.at) it.copy(good = x.good) else it })
            is AfterCmd.DeleteDecision -> decisions(u.decisions.filter { it.at != x.at })
            is AfterCmd.AddIll -> ills((u.ills + x.date).distinct().sorted())
            is AfterCmd.RemoveIll -> ills(u.ills - x.date)
            AfterCmd.Cleared -> { lastKey = null; Out.set { it.copy(after = AfterUi(true)) } }
        }
    }

    private fun decisions(l: List<Decision>) {
        write("decisions.csv", l.joinToString("") { it.line() + "\n" })
        Out.set { it.copy(after = it.after.copy(decisions = l)) }
    }

    private fun ills(l: List<LocalDate>) {
        write("ill.csv", IllBack.format(l))
        Out.set { it.copy(after = it.after.copy(ills = l)) }
    }
}

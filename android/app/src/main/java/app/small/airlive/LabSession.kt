package app.small.airlive

import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.1 fork B: tests that tell a story over time. A10 session mode (tag anything; the heart before, during and
 * after), A17 the ghost of the last session with the same tag, A11 the Rockport 1-mile walk test, A14 heart drift of a
 * recorded walk or run, A19 the fall-asleep timer. Every heart value comes from the band; distance from this phone's
 * GPS; everything else is worked out here, from the time each reading arrived (never the phone's clock inside the logic).
 */

// ---------------------------------------------------------------- shared

/** The readings (time, bpm) in [from, to) as slots of [stepS] seconds: each slot's average, null = no reading in it. */
internal fun sbSlots(reads: List<Pair<Long, Int>>, from: Long, to: Long, stepS: Int): List<Int?> {
    if (to <= from) return emptyList()
    val ms = stepS * 1000L
    val n = ceil((to - from) / ms.toDouble()).toInt()
    val sum = LongArray(n)
    val cnt = IntArray(n)
    for ((t, v) in reads) {
        if (t < from || t >= to) continue
        val i = ((t - from) / ms).toInt()
        if (i in 0 until n) { sum[i] += v.toLong(); cnt[i]++ }
    }
    return List(n) { if (cnt[it] == 0) null else (sum[it].toDouble() / cnt[it]).roundToInt() }
}

/** The median of earlier results, only with 3 or more (fewer says nothing about "your usual"). */
internal fun sbMedian(vs: List<Double>): Double? {
    if (vs.size < 3) return null
    val s = vs.sorted()
    return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
}

/** "14 min 32 s" (no-break spaces, so it never splits over two lines). */
internal fun sbMinSec(secs: Int): String {
    val s = secs.coerceAtLeast(0)
    return if (s < 60) "$s s" else if (s % 60 == 0) "${s / 60} min" else "${s / 60} min ${s % 60} s"
}

private fun round1(v: Double) = (v * 10).roundToInt() / 10.0

// ---------------------------------------------------------------- A10 session mode, A17 ghost heart

/**
 * One kept session (A10), from its [LabResult] (key [SessionTest.KEY], value = the average during). [curve] = slot
 * averages of [stepS] seconds: [nb] slots before Start, [nd] during, the rest after End (null = no reading).
 */
data class SessionRec(
    val t: Long,
    val tag: String,
    val stepS: Int,
    val durS: Int,
    val afterS: Int,
    val before: Int?,
    val during: Int,
    val after: Int?,
    val peak: Int,
    /** Seconds after End until the 30-second average was back within 5 bpm of the average before (null = not within the after part, or no before). */
    val backS: Int?,
    val nb: Int,
    val nd: Int,
    val curve: List<Int?>,
) {
    val na: Int get() = (curve.size - nb - nd).coerceAtLeast(0)

    /** Seconds from Start at the beginning of slot [k] (negative before Start; the after part starts at [durS]). */
    fun offsetOf(k: Int): Int = when {
        k < nb + nd -> (k - nb) * stepS
        else -> durS + (k - nb - nd) * stepS
    }

    /** The slot holding [offsetS] seconds from Start (null = outside the curve). */
    fun slotAt(offsetS: Double): Int? {
        val k = when {
            offsetS < 0 -> nb + floor(offsetS / stepS).toInt()
            offsetS < durS -> nb + floor(offsetS / stepS).toInt()
            offsetS < durS + afterS -> nb + nd + floor((offsetS - durS) / stepS).toInt()
            else -> return null
        }
        return k.takeIf { it in curve.indices && (offsetS >= 0 || it < nb) }
    }

    fun valueAt(offsetS: Double): Int? = slotAt(offsetS)?.let { curve[it] }

    /** The average of the "during" slots between [fromS] and [toS] seconds from Start (at least half the slots with a reading). */
    fun duringAvg(fromS: Double, toS: Double): Double? {
        if (fromS < 0 || toS > durS) return null
        val ks = (0 until nd).filter { k -> val o = k * stepS; o + stepS > fromS && o < toS }
        val vs = ks.mapNotNull { curve.getOrNull(nb + it) }
        if (ks.isEmpty() || vs.size * 2 < ks.size) return null
        return vs.average()
    }

    /** The extra field of the kept line: no commas, so it fits lab.csv. */
    fun extra(): String = listOf(
        "s1", tag, "$stepS", "$durS", "$afterS", before?.toString() ?: "-", "$during", after?.toString() ?: "-", "$peak",
        backS?.toString() ?: "-", "$nb", "$nd", curve.joinToString(" ") { it?.toString() ?: "-" },
    ).joinToString("|")

    companion object {
        fun of(r: LabResult): SessionRec? = if (r.key != SessionTest.KEY) null else parse(r.t, r.extra)

        /** Reads [extra] back ("s1|tag|step|dur|after|before|during|after avg|peak|back|nb|nd|curve"); null when it is not one. */
        fun parse(t: Long, extra: String): SessionRec? {
            val p = extra.split('|')
            if (p.size != 13 || p[0] != "s1") return null
            fun i(s: String) = s.toIntOrNull()
            val step = i(p[2])?.takeIf { it > 0 } ?: return null
            val nb = i(p[10]) ?: return null
            val nd = i(p[11]) ?: return null
            val curve = if (p[12].isBlank()) emptyList() else p[12].split(' ').map { i(it) }
            if (nb < 0 || nd < 0 || nb + nd > curve.size) return null
            return SessionRec(
                t, p[1], step, i(p[3]) ?: return null, i(p[4]) ?: return null, i(p[5]), i(p[6]) ?: return null, i(p[7]),
                i(p[8]) ?: return null, i(p[9]), nb, nd, curve,
            )
        }
    }
}

/** A10's screen state while it runs and when it ends. */
data class SessionRun(
    override val kind: String = "session",
    val tag: String = "",
    /** 0 during, 1 after (reading on after End), 2 ended. */
    val phase: Int = 0,
    val elapsedS: Int = 0,
    /** Seconds since End (the after part). */
    val sinceEndS: Int = 0,
    val bpm: Int? = null,
    /** The session so far (or as kept). */
    val rec: SessionRec? = null,
    /** A17: the last session with the same tag. */
    val ghost: SessionRec? = null,
    /** A17: (minute, this session's last minute minus the ghost's same minute) while it runs. */
    val ghostNow: Pair<Int, Int>? = null,
    /** True when the ended session is kept (long enough, with readings). */
    val kept: Boolean = false,
) : LabRun

class SessionTest(private val env: LabEnv, arg: String) : LabTest {
    companion object {
        const val KEY = "lab.session"
        const val BEFORE_S = 180
        const val AFTER_S = 300
        const val MIN_S = 30
        const val MAX_S = 12 * 3600
        const val BACK_BPM = 5
        const val END = "end"
        /** The tags offered on the screen (the wearer's own typed ones are added after them). */
        val TAGS = listOf("meditation", "cold shower", "sauna", "a talk", "work", "a film", "gaming")
        const val PREF_TAG = "session.tag"
        const val PREF_TAGS = "session.tags"

        /** A tag as kept: no separators, one line, at most 24 letters. */
        fun clean(s: String): String = s.replace(Regex("[|,;\\r\\n]"), " ").replace(Regex("\\s+"), " ").trim().take(24)

        /** 10-second slots up to an hour, 1-minute slots for longer sessions (the kept curve stays small). */
        fun stepFor(spanS: Int): Int = if (spanS <= 3600) 10 else 60

        /** Seconds after [tEnd] until the 30-second average of [after] is within [BACK_BPM] of [base] (10 readings or more). */
        fun backS(after: List<Pair<Long, Int>>, tEnd: Long, base: Double): Int? {
            var lo = 0
            var sum = 0L
            for (i in after.indices) {
                val t = after[i].first
                sum += after[i].second
                while (after[lo].first <= t - 30_000) { sum -= after[lo].second; lo++ }
                if (t - tEnd < 10_000) continue
                val n = i - lo + 1
                if (n < 10) continue
                if (abs(sum.toDouble() / n - base) <= BACK_BPM) return ((t - tEnd) / 1000).toInt()
            }
            return null
        }
    }

    override val kind = "session"
    override val keepAlive = true
    val tag: String = clean(arg).ifEmpty { "session" }
    private var t0 = 0L
    private var tEnd = 0L
    private var now = 0L
    private var started = false
    private var ended = false
    private var stopped = false
    private val before = ArrayList<Pair<Long, Int>>()
    private val reads = ArrayList<Pair<Long, Int>>()
    private var ghost: SessionRec? = null

    override val done: Boolean get() = stopped || (ended && now - tEnd >= AFTER_S * 1000L)

    private fun endAt(t: Long) { tEnd = t; ended = true }

    override fun start(t: Long) {
        t0 = t
        now = t
        started = true
        // before: the band's last readings (one a second, newest last), up to 3 minutes
        val h = env.ui().hrHistory.takeLast(BEFORE_S)
        h.forEachIndexed { i, v -> if (v in 25..240) before += (t - (h.size - i) * 1000L) to v }
        ghost = env.results().asReversed().firstNotNullOfOrNull { r -> SessionRec.of(r)?.takeIf { it.tag.equals(tag, ignoreCase = true) } }
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (!started || t < t0) return
        now = max(now, t)
        if (!ended && t - t0 >= MAX_S * 1000L) endAt(t0 + MAX_S * 1000L)
        if (bpm in 25..240 && (!ended || t < tEnd + AFTER_S * 1000L)) reads += t to bpm
    }

    override fun onTick(t: Long) {
        if (!started) return
        now = max(now, t)
        if (!ended && t - t0 >= MAX_S * 1000L) endAt(t0 + MAX_S * 1000L)
    }

    override fun act(what: String) {
        if (what != END || ended || !started) return
        endAt(max(env.now(), t0))
        now = max(now, tEnd)
    }

    /** Stop during the session ends it with no after part; Stop during the after part ends that early. */
    override fun stop(t: Long) {
        now = max(now, t)
        if (!ended) endAt(max(t, t0))
        stopped = true
    }

    /** The session so far (or as it ended); null with no reading since Start. */
    fun record(): SessionRec? {
        val end = if (ended) tEnd else now
        val during = reads.filter { it.first < end }
        if (during.isEmpty()) return null
        val after = if (ended) reads.filter { it.first >= tEnd } else emptyList()
        val afterEnd = if (ended) min(max(now, tEnd), tEnd + AFTER_S * 1000L) else end
        val bAvg = before.takeIf { it.size >= 30 }?.map { it.second }?.average()
        val aAvg = after.takeIf { it.size >= 30 }?.map { it.second }?.average()
        val step = stepFor(((end - t0) / 1000).toInt())
        val beforeS = if (before.isEmpty()) 0 else ((t0 - before.first().first + 999) / 1000).toInt()
        val nb = ceil(beforeS / step.toDouble()).toInt()
        val from = t0 - nb * step * 1000L
        val bc = sbSlots(before, from, t0, step)
        val dc = sbSlots(during, t0, end, step)
        val ac = if (ended) sbSlots(after, tEnd, afterEnd, step) else emptyList()
        return SessionRec(
            t = t0, tag = tag, stepS = step, durS = ((end - t0) / 1000).toInt(), afterS = if (ended) ((afterEnd - tEnd) / 1000).toInt() else 0,
            before = bAvg?.roundToInt(), during = during.map { it.second }.average().roundToInt(), after = aAvg?.roundToInt(),
            peak = during.maxOf { it.second }, backS = if (bAvg != null && ended) backS(after, tEnd, bAvg) else null,
            nb = bc.size, nd = dc.size, curve = bc + dc + ac,
        )
    }

    /** A17: this session's last minute against the ghost at the same minute from Start (during only; 20 readings or more). */
    fun ghostNow(): Pair<Int, Int>? {
        val g = ghost ?: return null
        if (ended || !started) return null
        val e = now - t0
        if (e < 60_000) return null
        val last = reads.filter { it.first > now - 60_000 }
        if (last.size < 20) return null
        val gv = g.duringAvg((e - 60_000) / 1000.0, e / 1000.0) ?: return null
        return (e / 60_000).toInt() to (last.map { it.second }.average() - gv).roundToInt()
    }

    private fun keepable(r: SessionRec?): Boolean = r != null && r.durS >= MIN_S && reads.count { it.first < tEnd } >= 20

    override fun view(): SessionRun {
        val r = record()
        return SessionRun(
            tag = tag, phase = if (done) 2 else if (ended) 1 else 0, elapsedS = ((now - t0) / 1000).toInt().coerceAtLeast(0),
            sinceEndS = if (ended) ((now - tEnd) / 1000).toInt().coerceIn(0, AFTER_S) else 0, bpm = reads.lastOrNull()?.second,
            rec = r, ghost = ghost, ghostNow = ghostNow(), kept = done && keepable(r),
        )
    }

    /** One result per session, kept only with 30 seconds or more of "during" and 20 readings in it. */
    override fun results(): List<LabResult> {
        if (!done) return emptyList()
        val r = record()
        if (r == null || !keepable(r)) return emptyList()
        return listOf(LabResult(t0, KEY, r.during.toDouble(), r.extra()))
    }
}

/** A17 on Heart now: each hour's average of the band's minutes ([mins], one a minute from midnight), up to [hour]. */
/**
 * Today's heart rate by clock hour (0 to 23) up to [hour] from the band's minutes [mins]. 5.2 V10 (B12): [mins] count from
 * the midnight of the day you lived, so an hour before the day's end [end] is the night after (index past 24:00, 01:00 with
 * 04:00 set is the night's) and the hours "up to now" go in the day's order; [end] 0 = 00:00 to [hour], as before.
 */
fun sbHourly(mins: List<Int?>, hour: Int, end: Int = DayClock.endMin): List<Double?> = (0..23).map { h ->
    if (DayClock.livedHour(h, end) > DayClock.livedHour(hour, end)) null
    else DayClock.padHour(h, end).let { i -> mins.subList(min(i, mins.size), min(i + 60, mins.size)) }.filterNotNull().takeIf { it.isNotEmpty() }?.average()
}

/** A17 on Heart now: (hour, today's average minus yesterday's at that hour) at [hour], else the latest earlier hour with both. */
fun ghostGap(today: List<Double?>, yest: List<Double?>, hour: Int): Pair<Int, Int>? {
    for (h in min(hour, 23) downTo 0) {
        val a = today.getOrNull(h) ?: continue
        val b = yest.getOrNull(h) ?: continue
        return h to (a - b).roundToInt()
    }
    return null
}

/** A10: the kept sessions, oldest first. */
fun sessionsOf(results: List<LabResult>): List<SessionRec> = results.mapNotNull { SessionRec.of(it) }.sortedBy { it.t }

/** A10: the tags on offer: the defaults, then the wearer's own (kept as a pref, separated by |). */
fun sessionTags(prefs: Map<String, String>): List<String> =
    (SessionTest.TAGS + prefs[SessionTest.PREF_TAGS].orEmpty().split('|').map { SessionTest.clean(it) }.filter { it.isNotEmpty() })
        .distinctBy { it.lowercase() }

// ---------------------------------------------------------------- A11 fitness walk test (Rockport 1-mile walk)

/** A11's state. [phase] 0 = waiting for a GPS fix of 20 m or better, 1 walking, 2 ended. */
data class WalkRun(
    override val kind: String = "walk",
    val phase: Int = 0,
    val metres: Double = 0.0,
    /** Seconds since Go (the first good fix). */
    val secs: Int = 0,
    val bpm: Int? = null,
    val accM: Float? = null,
    /** True while no good fix has come for over 10 s (the walk can no longer give a result). */
    val lostNow: Boolean = false,
    /** The longest stretch without a good fix (s). */
    val gapS: Int = 0,
    /** The 1-mile time (s) once passed. */
    val finishS: Int? = null,
    val endBpm: Int? = null,
    val vo2: Double? = null,
    /** Why there is no VO2 max (null when there is one, or while it runs). */
    val why: String? = null,
    val kg: Double? = null,
    val male: Boolean? = null,
    val age: Int? = null,
) : LabRun

class WalkTest(private val env: LabEnv) : LabTest {
    companion object {
        const val KEY = "lab.walk"
        /** One mile: the Rockport test's distance (shown as 1.6 km). */
        const val MILE_M = 1609.344
        const val ACC_M = 20f
        const val GAP_MS = 10_000L
        const val WAIT_MS = 120_000L
        const val MAX_MS = 45 * 60_000L
        const val END_MS = 15_000L
        /** Faster than this (minutes for the mile) is a jog: the formula is for walking. */
        const val MIN_MIN = 10.0
        /** The formula's typical error (ml/kg/min). */
        const val SEE = 5.0
        const val PREF_KG = "walk.kg"
        const val PREF_SEX = "walk.sex"
        const val LB = 2.20462

        /** The Rockport 1-mile walk test formula (1987): ml/kg/min. */
        fun vo2(kg: Double, age: Int, male: Boolean, minutes: Double, hr: Double): Double =
            132.853 - 0.0769 * (kg * LB) - 0.3877 * age + 6.315 * (if (male) 1 else 0) - 3.2649 * minutes - 0.1565 * hr

        /** The band's newest synced weight (kg) and its day; null when it has none. */
        fun bandWeight(s: UiState): Pair<Double, LocalDate?>? {
            val h = s.history ?: return null
            h.trends[Kind.WEIGHT]?.lastOrNull()?.takeIf { it.value in 25.0..300.0 }?.let { return it.value to it.date }
            return h.more[Kind.WEIGHT]?.takeIf { it in 25.0..300.0 }?.let { it to null }
        }

        /** The weight the test uses: the band's, else the one typed on the screen. */
        fun weight(s: UiState, typed: String?): Double? = bandWeight(s)?.first ?: typed?.toDoubleOrNull()?.takeIf { it in 25.0..300.0 }

        fun sexOf(pref: String?): Boolean? = when (pref) { "m" -> true; "f" -> false; else -> null }

        /** The band's own VO2 max, newest (ml/kg/min) and its day. */
        fun bandVo2(s: UiState): Pair<Double, LocalDate?>? {
            val h = s.history ?: return null
            h.trends[Kind.VO2MAX]?.lastOrNull()?.let { return it.value to it.date }
            return h.vo2max?.let { it to null }
        }
    }

    override val kind = "walk"
    override val needsFix = true
    override val keepAlive = true
    private var tPress = 0L
    private var tGo = 0L
    private var now = 0L
    private var pressed = false
    private var going = false
    private var finished = false
    private var stopped = false
    private var finishT = 0L
    private var gapMs = 0L
    private var lastGood: LabFix? = null
    private var anchor: LabFix? = null
    private var metres = 0.0
    private var accM: Float? = null
    private var timedOut: String? = null
    private val reads = ArrayList<Pair<Long, Int>>()
    private var kg: Double? = null
    private var male: Boolean? = null
    private var age: Int? = null

    override val done: Boolean get() = stopped || finished || timedOut != null || (pressed && missing() != null)

    /** What the formula still needs (asked on the screen; never guessed). */
    private fun missing(): String? = when {
        age == null -> "Needs your age (Your body and goals)."
        kg == null -> "Needs your weight."
        male == null -> "Needs your sex for the formula."
        else -> null
    }

    override fun start(t: Long) {
        tPress = t
        now = t
        pressed = true
        val s = env.ui()
        age = s.age
        kg = weight(s, env.pref(PREF_KG))
        male = sexOf(env.pref(PREF_SEX))
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm in 25..240) reads += t to bpm
    }

    override fun onFix(f: LabFix) {
        now = max(now, f.t)
        accM = f.accM
        val acc = f.accM ?: return
        if (acc > ACC_M || finished || !pressed) return
        if (!going) {
            going = true
            tGo = f.t
            lastGood = f
            anchor = f
            env.say("Go")
            env.buzz(longArrayOf(0, 200))
            return
        }
        val lg = lastGood
        if (lg != null && f.t - lg.t > GAP_MS) {
            // no distance across a gap: count again from this fix
            gapMs = max(gapMs, f.t - lg.t)
            anchor = f
        }
        lastGood = f
        val a = anchor ?: return
        val step = TrackMath.dist(a.lat, a.lon, f.lat, f.lon)
        // GPS jitters while standing: a fix counts once it is far enough from the last counted one (as Record a route)
        if (step < max(4.0, 0.8 * acc)) return
        val d0 = metres
        metres += step
        anchor = f
        if (metres >= MILE_M) {
            finishT = a.t + ((f.t - a.t) * ((MILE_M - d0) / step)).toLong()
            finished = true
            env.say("Done")
            env.buzz(longArrayOf(0, 200, 120, 200))
        }
    }

    override fun onTick(t: Long) {
        now = max(now, t)
        if (finished || !pressed) return
        val lg = lastGood
        if (going && lg != null && now - lg.t > GAP_MS) gapMs = max(gapMs, now - lg.t)
        if (!going && now - tPress >= WAIT_MS) timedOut = "No GPS fix of 20 m or better in 2 minutes: try again outside, away from tall buildings."
        if (going && now - tGo >= MAX_MS) timedOut = "Over 45 minutes without reaching 1.6 km: this test is for one fast walk of 1.6 km."
    }

    override fun stop(t: Long) {
        now = max(now, t)
        stopped = true
    }

    /** The 1-mile time (minutes), the band's heart rate at the end, and the VO2 max or why there is none. */
    private fun outcome(): Triple<Int?, Double?, String?> {
        missing()?.let { return Triple(null, null, it) }
        timedOut?.let { return Triple(null, null, it) }
        if (!finished) return Triple(null, null, if (stopped) "Stopped before 1.6 km: nothing kept." else null)
        val end = reads.filter { it.first in (finishT - END_MS)..finishT }
        val hr = end.takeIf { it.size >= 5 }?.map { it.second }?.average()?.roundToInt()
        if (gapMs > GAP_MS) return Triple(hr, null, "GPS lost you for ${sbMinSec((gapMs / 1000).toInt())} during the walk, so its time is not reliable: no result. Try again in the open.")
        if (hr == null) return Triple(null, null, "No band heart rate in the last 15 seconds of the walk: no result.")
        val minutes = (finishT - tGo) / 60_000.0
        if (minutes < MIN_MIN) return Triple(hr, null, "1.6 km in under 10 minutes is a jog; the formula is for walking, so no result.")
        val a = age!!
        if (a !in 20..69) return Triple(hr, null, "The formula was built on adults 20 to 69, so no result at $a.")
        val v = vo2(kg!!, a, male!!, minutes, hr.toDouble())
        if (v !in 10.0..90.0) return Triple(hr, null, "The formula gives an implausible ${Fmt.num(v, 1)} here, so no result.")
        return Triple(hr, round1(v), null)
    }

    override fun view(): WalkRun {
        val (hr, v, why) = outcome()
        val lg = lastGood
        return WalkRun(
            phase = if (done) 2 else if (!going) 0 else 1,
            metres = min(metres, MILE_M),
            secs = if (!going) 0 else (((if (finished) finishT else now) - tGo) / 1000).toInt().coerceAtLeast(0),
            bpm = reads.lastOrNull()?.second, accM = accM,
            lostNow = going && !finished && lg != null && now - lg.t > GAP_MS,
            gapS = (gapMs / 1000).toInt(),
            finishS = if (finished) ((finishT - tGo) / 1000).toInt() else null,
            endBpm = hr, vo2 = v, why = why, kg = kg, male = male, age = age,
        )
    }

    override fun results(): List<LabResult> {
        val (hr, v, _) = outcome()
        if (v == null || hr == null) return emptyList()
        val secs = ((finishT - tGo) / 1000).toInt()
        val extra = "1.6 km in ${TrackMath.clock(secs.toLong())}; $hr bpm at the end; ${Fmt.kg(kg!!)}; ${if (male == true) "male" else "female"}; age $age"
        return listOf(LabResult(finishT, KEY, v, extra))
    }
}

// ---------------------------------------------------------------- A19 fall-asleep timer

/** A19's state: complete minutes since Start, each minute's average, the sleeping level and when the heart settled. */
data class AsleepRun(
    override val kind: String = "asleep",
    val elapsedS: Int = 0,
    /** The band's resting heart rate = the sleeping level (null = the band has none: the test cannot run). */
    val level: Int? = null,
    val bpm: Int? = null,
    val mins: List<Int?> = emptyList(),
    /** The 5-minute average now. */
    val roll: Int? = null,
    /** Minutes from Start to the settle (pending until it held 10 minutes). */
    val settled: Int? = null,
    val confirmed: Boolean = false,
    val ended: Boolean = false,
    val why: String? = null,
) : LabRun

class AsleepTest(private val env: LabEnv) : LabTest {
    companion object {
        const val KEY = "lab.asleep"
        /** Minutes in the rolling average. */
        const val WIN = 5
        /** Minutes it must hold after reaching the level. */
        const val HOLD = 10
        /** bpm above the level allowed while it holds. */
        const val SLACK = 3
        const val MAX_MIN = 90
        /** Readings a minute needs to count. */
        const val MIN_READS = 20

        /** The band's own resting heart rate: today's, else its newest synced day. */
        fun bandRest(s: UiState): Int? = s.history?.restingHr ?: s.history?.trends?.get(Kind.RESTING_HR)?.lastOrNull()?.value?.roundToInt()

        /** The 5-minute rolling averages (null where a minute in the window has no average). */
        fun rolling(mins: List<Int?>): List<Double?> = mins.indices.map { k ->
            if (k < WIN - 1) null else (k - WIN + 1..k).map { mins[it] }.takeIf { w -> w.all { it != null } }?.map { it!! }?.average()
        }

        /**
         * The settle: the first minute k whose 5-minute average is at or below [level] and whose next [HOLD] averages stay
         * within [SLACK] of it (8 or more of them present). Returns (minutes from Start = k + 1, confirmed); a candidate
         * whose hold is still running is returned unconfirmed. Null = none yet.
         */
        fun settle(mins: List<Int?>, level: Int, limit: Int = MAX_MIN): Pair<Int, Boolean>? {
            val r = rolling(mins)
            for (k in r.indices) {
                if (k + 1 > limit) break
                val v = r[k] ?: continue
                if (v > level) continue
                val later = (k + 1..k + HOLD).map { r.getOrNull(it) }
                val seen = (k + 1..k + HOLD).filter { it < r.size }
                if (seen.any { r[it] != null && r[it]!! > level + SLACK }) continue
                if (k + HOLD >= r.size) return (k + 1) to false
                if (later.count { it != null } < HOLD - 2) continue
                return (k + 1) to true
            }
            return null
        }
    }

    override val kind = "asleep"
    override val keepAlive = true
    private var t0 = 0L
    private var now = 0L
    private var started = false
    private var stopped = false
    private var level: Int? = null
    private val sum = ArrayList<Long>()
    private val cnt = ArrayList<Int>()
    private var last: Int? = null

    private fun complete(): Int = ((now - t0) / 60_000).toInt().coerceAtLeast(0)

    private fun mins(): List<Int?> = (0 until complete()).map { k ->
        val c = cnt.getOrElse(k) { 0 }
        if (c < MIN_READS) null else (sum[k].toDouble() / c).roundToInt()
    }

    private fun state(): Pair<Int, Boolean>? = level?.let { settle(mins(), it) }

    override val done: Boolean
        get() {
            if (!started) return false
            if (stopped || level == null) return true
            val st = state()
            if (st?.second == true) return true
            val m = complete()
            return (m >= MAX_MIN && st == null) || m >= MAX_MIN + HOLD
        }

    override fun start(t: Long) {
        t0 = t
        now = t
        started = true
        level = bandRest(env.ui())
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

    override fun onTick(t: Long) { now = max(now, t) }

    override fun stop(t: Long) {
        now = max(now, t)
        stopped = true
    }

    override fun view(): AsleepRun {
        val ms = mins()
        val st = state()
        val ended = done
        val why = when {
            level == null -> "Your band has no resting heart rate yet, so there is no sleeping level to wait for."
            !ended || st?.second == true -> null
            stopped && st != null -> "Stopped before your heart held its sleeping level for 10 minutes: nothing kept."
            stopped -> "Stopped before your heart settled: nothing kept."
            else -> "Your heart did not settle to $level bpm within $MAX_MIN minutes: nothing kept."
        }
        return AsleepRun(
            elapsedS = ((now - t0) / 1000).toInt().coerceAtLeast(0), level = level, bpm = last, mins = ms,
            roll = rolling(ms).lastOrNull()?.roundToInt(), settled = st?.first, confirmed = st?.second == true, ended = ended, why = why,
        )
    }

    override fun results(): List<LabResult> {
        val st = state() ?: return emptyList()
        if (!st.second || level == null) return emptyList()
        val r = rolling(mins()).getOrNull(st.first - 1)?.roundToInt()
        return listOf(LabResult(t0, KEY, st.first.toDouble(), "sleeping level $level bpm; 5-minute average ${r ?: "-"} bpm"))
    }
}

// ---------------------------------------------------------------- A14 heart drift of a recorded walk or run

/** One half of the steady stretch: minutes from the recording's start, metres, seconds, the band's average heart rate. */
data class DriftHalf(val fromMin: Int, val toMin: Int, val metres: Double, val secs: Int, val bpm: Double) {
    /** m/s. */
    val speed: Double get() = metres / secs
    val beatsPerKm: Double get() = bpm / (speed * 60) * 1000
    val mPerBeat: Double get() = speed * 60 / bpm
}

/** A14 for one recording: the drift (%), or why it is left out, and what it was worked out from. */
data class DriftResult(
    val pct: Double?,
    val why: String?,
    /** The steady stretch, minutes from the recording's start (end exclusive). */
    val fromMin: Int = 0,
    val toMin: Int = 0,
    val a: DriftHalf? = null,
    val b: DriftHalf? = null,
    /** Beats per 100 m in each minute of the stretch (the chart). */
    val perMin: List<Double?> = emptyList(),
    val climbA: Double? = null,
    val climbB: Double? = null,
) {
    val mPerBeat: Double? get() = if (a != null && b != null) (a.metres + b.metres) / ((a.bpm * a.secs + b.bpm * b.secs) / 60) else null

    fun extra(): String = if (a == null || b == null) "" else String.format(
        Locale.US, "steady %d min; %.0f bpm then %.0f bpm; %s then %s; %.2f m a beat", toMin - fromMin, a.bpm, b.bpm,
        Fmt.pace(1000 / a.speed), Fmt.pace(1000 / b.speed), mPerBeat ?: 0.0,
    )
}

object Drift {
    const val KEY = "lab.drift"
    /** Warm-up minutes left out. */
    const val SKIP = 5
    /** The shortest steady stretch (minutes). */
    const val MIN_MIN = 20
    /** The fastest minute of a steady stretch is at most this times the slowest. */
    const val SPREAD = 1.2
    /** The two halves' average speeds differ by at most this share. */
    const val HALF_SPEED = 0.05
    /** The two halves' climbs (up and down) differ by at most this (m). */
    const val HILL_M = 10.0
    /** Slower than this (m/s) is not walking. */
    const val MIN_SPEED = 0.8
    /** Counted GPS points further apart than this are a gap or a stop. */
    const val GAP_MS = 20_000L
    /** Band readings a minute needs. */
    const val MIN_BPM = 20

    fun of(pts: List<Pt>): DriftResult {
        if (pts.size < 2) return DriftResult(null, "No GPS points on this recording.")
        if (pts.none { it.bpm != null }) return DriftResult(null, "No band heart rate on this recording: the band was not linked while it recorded.")
        val t0 = pts.first().t
        val n = ((pts.last().t - t0) / 60_000).toInt()
        if (n < SKIP + MIN_MIN) return DriftResult(null, "This recording is ${n} min long; drift needs ${SKIP + MIN_MIN} min or more (the first $SKIP are warm-up).")
        val anchors = TrackMath.anchors(pts)
        val metres = DoubleArray(n)
        val bad = BooleanArray(n)
        for (j in 1 until anchors.size) {
            val k = ((anchors[j].t - t0) / 60_000).toInt()
            if (k !in 0 until n) continue
            if (anchors[j].t - anchors[j - 1].t > GAP_MS) bad[k] = true else metres[k] += anchors[j].d - anchors[j - 1].d
        }
        val bs = LongArray(n)
        val bc = IntArray(n)
        for (p in pts) {
            val b = p.bpm ?: continue
            val k = ((p.t - t0) / 60_000).toInt()
            if (k in 0 until n) { bs[k] += b.toLong(); bc[k]++ }
        }
        val speed = DoubleArray(n) { metres[it] / 60 }
        val ok = BooleanArray(n) { !bad[it] && bc[it] >= MIN_BPM && speed[it] >= MIN_SPEED }
        // the longest run of good minutes after the warm-up whose fastest minute is at most 20 % faster than its slowest
        var bi = -1
        var bj = -1
        for (i in SKIP until n) {
            if (!ok[i]) continue
            var lo = speed[i]
            var hi = speed[i]
            var j = i
            while (j + 1 < n && ok[j + 1] && max(hi, speed[j + 1]) <= SPREAD * min(lo, speed[j + 1])) {
                j++
                lo = min(lo, speed[j]); hi = max(hi, speed[j])
            }
            if (bi < 0 || j - i > bj - bi) { bi = i; bj = j }
        }
        val len = if (bi < 0) 0 else bj - bi + 1
        if (len < MIN_MIN) return DriftResult(null, "No steady stretch of $MIN_MIN minutes: the longest was $len min. Steady = band heart rate every minute, no stop or GPS gap, and speed within 20 %.")
        val half = len / 2
        fun halfOf(from: Int, to: Int): DriftHalf {
            val m = (from until to).sumOf { metres[it] }
            val beats = (from until to).sumOf { bs[it] }
            val c = (from until to).sumOf { bc[it] }
            return DriftHalf(from, to, m, (to - from) * 60, beats.toDouble() / c)
        }
        val a = halfOf(bi, bi + half)
        val b = halfOf(bj - half + 1, bj + 1)
        val per = (bi..bj).map { k -> (bs[k].toDouble() / bc[k]) / (speed[k] * 60) * 100 }
        val base = DriftResult(null, null, bi, bj + 1, a, b, per)
        val dv = (b.speed - a.speed) / a.speed
        if (abs(dv) > HALF_SPEED) return base.copy(why = "Your speed changed by ${Fmt.pct(abs(dv) * 100)} between the halves (5 % at most), so a change in heart rate would be the speed, not drift.")
        // hills: both halves need GPS altitude, and their climbs up and down within 10 m of each other
        val inA = anchors.filter { it.t >= t0 + a.fromMin * 60_000L && it.t < t0 + a.toMin * 60_000L }
        val inB = anchors.filter { it.t >= t0 + b.fromMin * 60_000L && it.t < t0 + b.toMin * 60_000L }
        if (inA.count { it.alt != null } * 2 < inA.size || inB.count { it.alt != null } * 2 < inB.size)
            return base.copy(why = "This recording has too little GPS altitude to check for hills, so the drift is left out.")
        val (upA, downA) = upDown(inA)
        val (upB, downB) = upDown(inB)
        if (abs(upA - upB) > HILL_M || abs(downA - downB) > HILL_M)
            return base.copy(why = "The halves had different hills (up ${Fmt.num(upA)} and ${Fmt.num(upB)} m, down ${Fmt.num(downA)} and ${Fmt.num(downB)} m), so a change in heart rate would be the hill, not drift.", climbA = upA, climbB = upB)
        val pct = ((b.bpm / b.speed) / (a.bpm / a.speed) - 1) * 100
        return base.copy(pct = round1(pct), climbA = upA, climbB = upB)
    }

    /** Metres up and down over counted points, altitude smoothed over 5 points, with a 3 m dead band (as Record a route). */
    private fun upDown(a: List<TrackMath.Anchor>): Pair<Double, Double> {
        val sm = a.indices.map { i ->
            val near = (max(0, i - 2)..min(a.size - 1, i + 2)).mapNotNull { a[it].alt }
            a[i].copy(alt = if (near.isEmpty()) null else near.average())
        }
        return TrackMath.climb(sm) to TrackMath.climb(sm.reversed())
    }
}

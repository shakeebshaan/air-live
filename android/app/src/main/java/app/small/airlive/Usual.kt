package app.small.airlive

import android.content.Context
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

// 4.6 Numbers you can trust, your usual (fork I): N11 chance-link guard, O14 two-night rule, W2 tag days out of your
// usual, W7 your normal has changed, and the "<1 %" share fix. Pure logic here (JVM tests); the screens in ClearUsual.kt.

// ---------------------------------------------------------------- N11 the chance-link guard

/**
 * N11: before a link is shown on "What helps your sleep", each one is tested (a two-sided Welch t-test of the nights
 * after a "yes" day against the nights after a "no" day) and the Benjamini-Hochberg correction runs over every link
 * tested, at [Q] = 1 false find in 10.
 */
object Chance {
    const val Q = 0.1

    /** Two-sided p value of Welch's t-test between [a] and [b] (2+ values each). No spread on either side: 0 if the means differ, else 1. */
    fun welchP(a: List<Double>, b: List<Double>): Double {
        if (a.size < 2 || b.size < 2) return 1.0
        val ma = a.average()
        val mb = b.average()
        val va = a.sumOf { (it - ma) * (it - ma) } / (a.size - 1)
        val vb = b.sumOf { (it - mb) * (it - mb) } / (b.size - 1)
        val sa = va / a.size
        val sb = vb / b.size
        val se2 = sa + sb
        if (se2 <= 1e-12) return if (abs(ma - mb) < 1e-9) 1.0 else 0.0
        val t = (ma - mb) / sqrt(se2)
        val df = se2 * se2 / (sa * sa / (a.size - 1) + sb * sb / (b.size - 1))
        return tTwoSided(t, df)
    }

    /**
     * 6.0 round 5 (C-101): two-sided Fisher's exact test of a yes-no share, [a] of [n] against [b] of [m] (the 2 × 2 table):
     * the chance of a table at most as likely as this one with the same totals. Welch on 0/1 values collapsed to p ≈ 0 when
     * one side had no spread (3 of 3 runs at 50 % read "p < 0.001", exactly 0.25). 1 when a side is empty.
     */
    fun fisherP(a: Int, n: Int, b: Int, m: Int): Double {
        if (n <= 0 || m <= 0 || a !in 0..n || b !in 0..m) return 1.0
        val k = a + b
        val tot = n + m
        fun lnC(x: Int, y: Int): Double = lnGamma(x + 1.0) - lnGamma(y + 1.0) - lnGamma(x - y + 1.0)
        val den = lnC(tot, n)
        fun pr(x: Int): Double = exp(lnC(k, x) + lnC(tot - k, n - x) - den)
        val p0 = pr(a)
        var s = 0.0
        for (x in maxOf(0, n - (tot - k))..minOf(n, k)) { val q = pr(x); if (q <= p0 * (1 + 1e-7)) s += q }
        return s.coerceIn(0.0, 1.0)
    }

    /** P(|T| >= |t|) for Student's t with [df] degrees of freedom: the regularised incomplete beta I_x(df/2, 1/2), x = df/(df+t²). */
    fun tTwoSided(t: Double, df: Double): Double = ibeta(df / (df + t * t), df / 2, 0.5).coerceIn(0.0, 1.0)

    /** Benjamini-Hochberg: which of [p] pass at false-discovery rate [q] (the largest rank k with p(k) <= k/m x q, and every smaller p). */
    fun bh(p: List<Double>, q: Double = Q): BooleanArray {
        val m = p.size
        val out = BooleanArray(m)
        if (m == 0) return out
        val order = p.indices.sortedBy { p[it] }
        var k = -1
        for (r in order.indices) if (p[order[r]] <= (r + 1).toDouble() / m * q) k = r
        for (r in 0..k) out[order[r]] = true
        return out
    }

    /** ln Γ(x), x > 0 (Lanczos, g = 7, 9 terms). */
    fun lnGamma(x: Double): Double {
        if (x < 0.5) return ln(Math.PI / kotlin.math.sin(Math.PI * x)) - lnGamma(1 - x)
        val c = doubleArrayOf(
            0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313, -176.61502916214059,
            12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6, 1.5056327351493116e-7,
        )
        val z = x - 1
        var s = c[0]
        for (i in 1 until 9) s += c[i] / (z + i)
        val t = z + 7.5
        return 0.5 * ln(2 * Math.PI) + (z + 0.5) * ln(t) - t + ln(s)
    }

    /** The regularised incomplete beta function I_x(a, b), by its continued fraction (modified Lentz). */
    fun ibeta(x: Double, a: Double, b: Double): Double {
        if (x <= 0.0) return 0.0
        if (x >= 1.0) return 1.0
        val front = exp(lnGamma(a + b) - lnGamma(a) - lnGamma(b) + a * ln(x) + b * ln(1 - x))
        return if (x < (a + 1) / (a + b + 2)) front * cf(x, a, b) / a else 1 - front * cf(1 - x, b, a) / b
    }

    private fun cf(x: Double, a: Double, b: Double): Double {
        val tiny = 1e-300
        var c = 1.0
        var d = 1 - (a + b) * x / (a + 1)
        if (abs(d) < tiny) d = tiny
        d = 1 / d
        var h = d
        for (m in 1..300) {
            val m2 = 2 * m
            var aa = m * (b - m) * x / ((a + m2 - 1) * (a + m2))
            d = 1 + aa * d; if (abs(d) < tiny) d = tiny
            c = 1 + aa / c; if (abs(c) < tiny) c = tiny
            d = 1 / d; h *= d * c
            aa = -(a + m) * (a + b + m) * x / ((a + m2) * (a + m2 + 1))
            d = 1 + aa * d; if (abs(d) < tiny) d = tiny
            c = 1 + aa / c; if (abs(c) < tiny) c = tiny
            d = 1 / d
            val del = d * c
            h *= del
            if (abs(del - 1) < 1e-12) break
        }
        return h
    }

    /** "p = 0.004" (the test's p value; under 0.001 as "p < 0.001"). */
    fun pWords(p: Double): String = if (p < 0.001) "p < 0.001" else "p = " + String.format(java.util.Locale.US, "%.3f", p)

    /** "24 links tested, 3 passed the chance check" (null before any link could be tested). */
    fun line(h: Helps?): String? {
        if (h == null || h.tested == 0) return null
        val t = "${h.tested} link${if (h.tested == 1) "" else "s"} tested"
        return when (val n = h.links.size) {
            0 -> "$t, none passed the chance check yet"
            h.tested -> "$t, ${if (n == 1) "it" else "all $n"} passed the chance check"
            else -> "$t, $n passed the chance check"
        }
    }
}

// ---------------------------------------------------------------- W2 day tags

/** W2: what a day can be tagged as. [key] is kept in the file; [word] on the chip; [day] after "Goal paused:". */
enum class DayTag(val key: String, val word: String, val day: String) {
    SICK("sick", "Sick", "sick day"),
    INJURED("injured", "Injured", "injured"),
    TRAVEL("travel", "Travel", "travel day"),
    FESTIVAL("festival", "Festival", "festival day"),
    BAND_OFF("bandoff", "Band off", "band off");

    companion object {
        fun of(key: String?): DayTag? = entries.firstOrNull { it.key == key }
    }
}

/** W2: the tagged days the insights leave out of the usual ranges (set by [DayTagsPart] at start and on each change). */
object DayTags {
    @Volatile var now: Map<LocalDate, String> = emptyMap()

    /** "2026-12-04,sick" lines; a bad line or an unknown tag is skipped. */
    fun parse(text: String): Map<LocalDate, String> {
        val out = java.util.TreeMap<LocalDate, String>()
        for (l in text.lineSequence()) {
            val c = l.indexOf(',')
            if (c <= 0) continue
            val d = try { LocalDate.parse(l.substring(0, c).trim()) } catch (_: Exception) { continue }
            val t = DayTag.of(l.substring(c + 1).trim()) ?: continue
            out[d] = t.key
        }
        return out
    }

    fun format(m: Map<LocalDate, String>): String = m.toSortedMap().entries.joinToString("") { "${it.key},${it.value}\n" }

    /** [m] with [d] tagged [tag] (null = untagged). */
    fun set(m: Map<LocalDate, String>, d: LocalDate, tag: DayTag?): Map<LocalDate, String> =
        java.util.TreeMap(m).also { if (tag == null) it.remove(d) else it[d] = tag.key }

    /** "Goal paused: sick day" for a tagged [d], else null. */
    fun goalPause(d: LocalDate, m: Map<LocalDate, String>): String? = DayTag.of(m[d])?.let { "Goal paused: ${it.day}" }

    /** "1 sick, 1 travel" for the tagged days in [days] (tag order), or null when none. */
    fun countWords(days: Collection<LocalDate>, m: Map<LocalDate, String>): String? {
        val by = days.mapNotNull { DayTag.of(m[it]) }.groupingBy { it }.eachCount()
        if (by.isEmpty()) return null
        return DayTag.entries.filter { it in by }.joinToString(", ") { "${by.getValue(it)} ${it.word.lowercase()}" }
    }
}

/** What the day tags show (OutUi.tags): every tagged day. */
data class TagUi(
    val ready: Boolean = false,
    val tags: Map<LocalDate, String> = emptyMap(),
)

sealed interface TagCmd {
    /** Tag [date] (null tag = untag it). */
    data class Set(val date: LocalDate, val tag: DayTag?) : TagCmd
    /** Delete all data (Settings > Band and data) removed this part's files: drop its live state too. */
    data object Cleared : TagCmd
}

object TagsText {
    /** One privacy paragraph (empty = nothing to add). */
    const val PRIVACY = "Day tags (4.6): the days you tag as sick, injured, travel, festival or band off are kept on this phone " +
        "in one small file (the date and the tag, nothing else) until you change them or use Delete all history. They only take " +
        "those days out of your usual ranges, pause goals and freeze streaks; they never leave the phone."
}

object DayTagsPart : OutPart {
    private var file: File? = null

    override fun init(app: Context) {
        val f = File(File(app.filesDir, "tags"), "tags.csv")
        file = f
        val m = try { if (f.exists()) DayTags.parse(f.zText()) else emptyMap() } catch (_: Exception) { emptyMap() }
        DayTags.now = m
        Out.set { it.copy(tags = TagUi(true, m)) }
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Tags) return
        when (val t = c.c) {
            is TagCmd.Set -> {
                val m = DayTags.set(DayTags.now, t.date, t.tag)
                DayTags.now = m
                Out.set { it.copy(tags = TagUi(true, m)) }
                file?.let { f ->
                    try {
                        f.parentFile?.mkdirs()
                        val tmp = File(f.parentFile, f.name + ".tmp")
                        SafeIo.writeAtomic(f, (DayTags.format(m)).toByteArray(), tmp)
                    } catch (_: Exception) {}
                }
                // the usual ranges change: work the insights out again
                Out.again()
            }
            TagCmd.Cleared -> { DayTags.now = emptyMap(); Out.set { it.copy(tags = TagUi(true)) }; Out.again() }
        }
    }
}

// ---------------------------------------------------------------- W7 your normal has changed

/**
 * W7: this month's usual range of a day number (the middle half of the 30 full days before today, tagged days left
 * out, [MIN] values at least) against the same 30 days 6 weeks earlier (days 43 to 72 back). Moved = the new middle
 * value lies outside the old middle half.
 */
object UsualMoves {
    const val MIN = 14
    const val WINDOW = 30L
    const val SHIFT = 42L

    /** The day numbers with a usual range that can drift (counts, deviations, trends and part-day numbers left out). */
    val KEYS = listOf("rest", "hrv", "hrAvg", "breath", "spo2", "vo2", "sleep", "deep", "rem", "steps")

    data class Check(val key: String, val now: Norm?, val then: Norm?, val nowN: Int, val thenN: Int) {
        val thin: Boolean get() = now == null || then == null
        val moved: Boolean get() = now != null && then != null && (now.med < then.lo || now.med > then.hi)
    }

    private fun window(days: Map<LocalDate, DayRec>, f: (DayRec) -> Double?, from: LocalDate, to: LocalDate, skip: Set<LocalDate>): List<Double> {
        val out = ArrayList<Double>()
        var d = from
        while (!d.isAfter(to)) { if (d !in skip) days[d]?.let(f)?.let { out += it }; d = d.plusDays(1) }
        return out
    }

    fun check(def: SeriesDef, days: Map<LocalDate, DayRec>, today: LocalDate, skip: Set<LocalDate>): Check {
        val f = def.ofDay ?: return Check(def.key, null, null, 0, 0)
        val now = window(days, f, today.minusDays(WINDOW), today.minusDays(1), skip)
        val then = window(days, f, today.minusDays(WINDOW + SHIFT), today.minusDays(1 + SHIFT), skip)
        return Check(def.key, Stats.norm(now, MIN), Stats.norm(then, MIN), now.size, then.size)
    }

    fun all(days: List<DayRec>, today: LocalDate, skip: Set<LocalDate>): List<Check> {
        val by = days.associateBy { it.date }
        return KEYS.mapNotNull { Metrics.byKey[it] }.map { check(it, by, today, skip) }
    }

    /** A usual range in the number's own unit, as (numbers, unit): ("57–62", "bpm"), ("7 h 5 m–7 h 50 m", ""). */
    fun range(key: String, n: Norm): Pair<String, String> = when (key) {
        "sleep" -> "${Fmt.dur((n.lo * 60).roundToInt())}–${Fmt.dur((n.hi * 60).roundToInt())}" to ""
        "steps" -> "${Fmt.count(n.lo)}–${Fmt.count(n.hi)}" to "steps"
        "deep", "rem" -> Fmt.range(n.lo, n.hi) to "min"
        "breath" -> Fmt.range(n.lo, n.hi, 1) to "a minute"
        "spo2" -> Fmt.range(n.lo, n.hi, 1) to "%"
        "vo2" -> Fmt.range(n.lo, n.hi, 1) to "ml/kg/min"
        "hrv" -> Fmt.range(n.lo, n.hi) to "ms"
        else -> Fmt.range(n.lo, n.hi) to "bpm"
    }

    /** "Your usual resting heart rate went from 57–62 to 55–60 bpm over 6 weeks". */
    fun line(def: SeriesDef, c: Check): String {
        val name = when (def.key) {
            "hrv" -> "heart rate variability"
            "hrAvg" -> "average heart rate"
            "spo2" -> "blood oxygen"
            "vo2" -> "VO2 max"
            "breath" -> "breathing rate"
            "rem" -> "REM sleep"
            else -> def.name.lowercase()
        }
        val (a, _) = range(def.key, c.then!!)
        val (b, unit) = range(def.key, c.now!!)
        return "Your usual $name went from $a to $b${if (unit.isEmpty()) "" else " $unit"} over 6 weeks"
    }
}

// ---------------------------------------------------------------- "<1 %"

/** BACKLOG 8b: a share of a whole that is above 0 but rounds to 0 reads "<1 %" (never "0 %" for time that was there). */
object Share {
    fun pct(part: Double, whole: Double): String = if (whole <= 0) Fmt.pct(0) else Fmt.share(part * 100.0 / whole)
    /** For TalkBack: "less than 1 percent", "12 percent". */
    fun words(part: Double, whole: Double): String {
        val p = if (whole <= 0) 0.0 else part * 100.0 / whole
        return if (p > 0 && p.roundToInt() == 0) "less than 1 percent" else "${p.roundToInt()} percent"
    }
}

/** W2: " Frozen on 2 tagged days: they neither break nor extend it." (empty for 0). */
fun frozenWords(n: Int): String = if (n <= 0) "" else " Frozen on $n tagged day${if (n == 1) "" else "s"}: they neither break nor extend it."

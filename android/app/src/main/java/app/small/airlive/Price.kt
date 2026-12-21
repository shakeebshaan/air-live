package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// 4.8 fork M: R8 your price list, R11 close today's gap, T6 what weather does to your steps, T7 screen against steps, T8
// steps with the screen on, U6 goals that move with you, U7 weekly guideline check. Pure logic here (JVM tests); the
// Android reads and the part in PriceAndroid.kt, the screens in ClearPrice.kt. Nothing here measures fat burned: the
// band's calorie figure, its steps and minutes, the phone's screen and the weather are what the app has.

private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)

// ---------------------------------------------------------------- R8 your price list

/** R8: what is priced, and per what. */
enum class PriceKind(val key: String, val title: String, val per: String) {
    WALK10("walk10", "A 10-minute walk", "a 10-minute walk"),
    KM("km", "A kilometre walked", "a kilometre"),
    CIRCUIT("circuit", "One circuit", "a circuit"),
    FLIGHT("flight", "A flight of stairs", "a flight");

    companion object { fun of(k: String): PriceKind? = entries.firstOrNull { it.key == k } }
}

/** R8: one stretch of movement and the band's active calories in it; [amount] = minutes walked, km, 1 circuit or floors. */
data class PriceStretch(val kind: PriceKind, val start: Long, val kcal: Double, val amount: Double) {
    /** The price of one unit: kcal per 10 minutes, per km, per circuit, per flight. */
    val price: Double get() = if (amount <= 0) 0.0 else kcal / amount * (if (kind == PriceKind.WALK10) 10.0 else 1.0)

    fun line(): String = "${kind.key},$start,${f2(kcal)},${String.format(Locale.US, "%.3f", amount)}"

    companion object {
        fun parse(s: String): PriceStretch? {
            val p = s.trim().split(',')
            if (p.size < 4) return null
            val k = PriceKind.of(p[0]) ?: return null
            val t = p[1].toLongOrNull() ?: return null
            val kcal = p[2].toDoubleOrNull() ?: return null
            val a = p[3].toDoubleOrNull()?.takeIf { it > 0 } ?: return null
            return PriceStretch(k, t, kcal, a)
        }
    }
}

/** R8: one price: the middle of [n] stretches ([kcal] null = fewer than [PriceMath.MIN], hidden). */
data class Price(val kind: PriceKind, val kcal: Double?, val n: Int)

object PriceMath {
    /** Stretches behind a price before it shows. */
    const val MIN = 10
    /** The window the prices come from. */
    const val DAYS = 60L
    /** A walk: this many minutes or more in a row at [SPM_LO] to [SPM_HI] steps a minute. */
    const val WALK_MIN = 10
    const val SPM_LO = 60
    const val SPM_HI = 130
    /** A walk counts towards the kilometre price from this distance. */
    const val MIN_KM = 0.25

    /**
     * Spreads each block's value over the minutes of the day from [dayStart] that it covers, by time overlap (a block that
     * crosses a stretch's edge is split by time). A minute no block touches stays NaN (not known, never zero).
     */
    fun perMinute(rows: List<HcRow>, dayStart: Long, minutes: Int): DoubleArray {
        val out = DoubleArray(minutes) { Double.NaN }
        val dayEnd = dayStart + minutes * 60_000L
        fun add(k: Int, v: Double) { if (k in 0 until minutes) out[k] = (if (out[k].isNaN()) 0.0 else out[k]) + v }
        for (r in rows) {
            val a = r.start.toEpochMilli()
            val b = r.end.toEpochMilli()
            if (b < dayStart || a >= dayEnd) continue
            if (b <= a) { add(((a - dayStart) / 60_000L).toInt(), r.value); continue }
            if (b == dayStart) continue
            val per = r.value / (b - a)
            var k = ((max(a, dayStart) - dayStart) / 60_000L).toInt()
            while (k < minutes) {
                val m0 = dayStart + k * 60_000L
                if (m0 >= b) break
                val ov = min(b, m0 + 60_000L) - max(a, m0)
                if (ov > 0) add(k, per * ov)
                k++
            }
        }
        return out
    }

    /** Runs of [WALK_MIN]+ minutes in a row at [SPM_LO] to [SPM_HI] steps a minute (the band's minutes). */
    fun walkRuns(steps: IntArray): List<IntRange> {
        val out = ArrayList<IntRange>()
        var i = 0
        while (i < steps.size) {
            if (steps[i] !in SPM_LO..SPM_HI) { i++; continue }
            var j = i
            while (j < steps.size && steps[j] in SPM_LO..SPM_HI) j++
            if (j - i >= WALK_MIN) out += i until j
            i = j
        }
        return out
    }

    /** The sum of [v] over [r]; null when a minute in it is not covered by a block. */
    private fun sumCovered(v: DoubleArray, r: IntRange): Double? {
        var s = 0.0
        for (k in r) { if (k !in v.indices || v[k].isNaN()) return null; s += v[k] }
        return s
    }

    /**
     * R8: the stretches of one day. [active] = the band's active calories by the minute (NaN = no block), [steps] = band
     * steps by the minute, [floors] = the band's floors by the minute (null = none written), [metresPerStep] = the band's
     * distance over its steps that day, [circuits] = L3 runs (start, end ms). A stretch whose minutes the calorie blocks do
     * not all cover is left out. 5.2 B5: [climbs] = the climbs up stairs the phone's pressure sensor saw that day (T14:
     * start, top, metres up), used only when the band wrote no floors that day (never both, so no flight counts twice).
     */
    fun stretches(
        dayStart: Long, active: DoubleArray?, steps: IntArray?, floors: DoubleArray?, metresPerStep: Double?,
        circuits: List<Pair<Long, Long>>, climbs: List<Triple<Long, Long, Double>> = emptyList(),
    ): List<PriceStretch> {
        if (active == null) return emptyList()
        val out = ArrayList<PriceStretch>()
        if (steps != null) for (r in walkRuns(steps)) {
            val kcal = sumCovered(active, r) ?: continue
            val t = dayStart + r.first * 60_000L
            out += PriceStretch(PriceKind.WALK10, t, kcal, (r.last - r.first + 1).toDouble())
            if (metresPerStep != null && metresPerStep > 0) {
                val km = r.sumOf { steps[it] } * metresPerStep / 1000.0
                if (km >= MIN_KM) out += PriceStretch(PriceKind.KM, t, kcal, km)
            }
        }
        for ((a, b) in circuits) {
            if (b <= a) continue
            val k0 = ((a - dayStart) / 60_000L).toInt()
            val k1 = ((b - 1 - dayStart) / 60_000L).toInt()
            if (k0 < 0 || k1 >= active.size) continue
            var kcal = 0.0
            var ok = true
            for (k in k0..k1) {
                val v = active[k]
                if (v.isNaN()) { ok = false; break }
                val m0 = dayStart + k * 60_000L
                kcal += v * (min(b, m0 + 60_000L) - max(a, m0)) / 60_000.0
            }
            if (ok) out += PriceStretch(PriceKind.CIRCUIT, a, kcal, 1.0)
        }
        if (floors != null) {
            var i = 0
            while (i < floors.size) {
                if (floors[i].isNaN() || floors[i] <= 0) { i++; continue }
                var j = i
                var gap = 0
                var end = i
                while (j < floors.size) {
                    if (!floors[j].isNaN() && floors[j] > 0) { end = j; gap = 0 } else if (++gap > 1) break
                    j++
                }
                val r = i..end
                val fl = r.sumOf { if (floors[it].isNaN()) 0.0 else floors[it] }
                val kcal = sumCovered(active, r)
                if (fl >= 1 && kcal != null) out += PriceStretch(PriceKind.FLIGHT, dayStart + i * 60_000L, kcal, fl)
                i = end + 1
            }
        } else {
            for ((r, fl) in climbRuns(dayStart, active.size, climbs)) {
                val kcal = sumCovered(active, r) ?: continue
                out += PriceStretch(PriceKind.FLIGHT, dayStart + r.first * 60_000L, kcal, fl)
            }
        }
        return out
    }

    /**
     * 5.2 B5: the minutes of each climb up stairs (from its start's minute to its top's), climbs whose minutes touch or are a
     * minute apart joined (as the band's floors are), each with its flights: metres up over [ClimbMath.FLOOR_M].
     */
    fun climbRuns(dayStart: Long, minutes: Int, climbs: List<Triple<Long, Long, Double>>): List<Pair<IntRange, Double>> {
        val rs = climbs.filter { it.third > 0 && it.second >= it.first }.map { (a, b, m) ->
            val k0 = Math.floorDiv(a - dayStart, 60_000L).toInt()
            val k1 = max(k0, Math.floorDiv(b - 1 - dayStart, 60_000L).toInt())
            Triple(k0, k1, m / ClimbMath.FLOOR_M)
        }.filter { it.first >= 0 && it.second < minutes }.sortedBy { it.first }
        val out = ArrayList<Pair<IntRange, Double>>()
        var cur: Triple<Int, Int, Double>? = null
        for (r in rs) {
            val c = cur
            cur = if (c != null && r.first <= c.second + 2) Triple(c.first, max(c.second, r.second), c.third + r.third)
            else { if (c != null) out += (c.first..c.second) to c.third; r }
        }
        cur?.let { out += (it.first..it.second) to it.third }
        return out
    }

    /** R8: each price over the stretches of the last [DAYS] days before [now]: the middle value, from [MIN] stretches. */
    fun prices(all: List<PriceStretch>, now: Long): List<Price> {
        val from = now - DAYS * 86_400_000L
        return PriceKind.entries.map { k ->
            val v = all.filter { it.kind == k && it.start >= from && it.start <= now && it.amount > 0 }.map { it.price }
            Price(k, if (v.size >= MIN) Stats.median(v) else null, v.size)
        }
    }

    /** R8 the reverse: minutes of walking for [kcal] at your walking price; null = no price yet. */
    fun walkMinutes(kcal: Double, walk: Price?): Int? {
        val per10 = walk?.kcal?.takeIf { it > 0 } ?: return null
        if (kcal <= 0) return 0
        return ceil(kcal / (per10 / 10.0)).toInt()
    }

    /** "250 kcal = 52 minutes of walking for you". */
    fun reverse(kcal: Int, walk: Price?): String? = walkMinutes(kcal.toDouble(), walk)?.let { "${Fmt.kcal(kcal)} = ${Fmt.dur(it)} of walking for you" }
}

// ---------------------------------------------------------------- R11 close today's gap

/** R11: one day's band total calories by the hour, how many minutes its blocks cover, and the minute after the last covered one. */
data class PriceDayBurn(val date: LocalDate, val hours: List<Double>, val covered: Int, val upTo: Int) {
    val total: Double get() = hours.sum()
    val full: Boolean get() = covered >= PriceGapMath.FULL

    fun line(): String = "$date,$covered,$upTo," + hours.joinToString(";") { f2(it) }

    companion object {
        fun parse(s: String): PriceDayBurn? {
            val p = s.trim().split(',')
            if (p.size < 4) return null
            val d = runCatching { LocalDate.parse(p[0]) }.getOrNull() ?: return null
            val h = p[3].split(';').map { it.toDoubleOrNull() ?: return null }
            if (h.size != 24) return null
            return PriceDayBurn(d, h, p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null)
        }
    }
}

/** R11 now: the burn so far up to [upToMin] (minute of the day), the usual share of the day by then and its days, the pace and the gap's need. */
data class PriceGapNow(
    val soFar: Double, val upToMin: Int, val share: Double?, val days: Int, val onPace: Double?,
    val eaten: Double?, val target: Int?, val needed: Double?, val short: Double?, val walkMin: Int?,
)

object PriceGapMath {
    /** A day counts towards the usual share when its blocks cover this many minutes (23 h). */
    const val FULL = 1380
    /** The usual share: the newest this many full days. */
    const val DAYS = 14
    const val MIN_DAYS = 7
    /** The Today card and the nudge: from this hour. */
    const val FROM_HOUR = 18
    /** Under this share of the day the pace is not worked out (too early to say). */
    const val MIN_SHARE = 0.25

    /** One day from its total calories by the minute (NaN = no block): by the hour, minutes covered, the minute after the last covered. */
    fun dayBurn(date: LocalDate, total: DoubleArray): PriceDayBurn {
        val hours = DoubleArray(24)
        var covered = 0
        var last = 0
        val perHour = total.size / 24.0
        for (k in total.indices) {
            if (total[k].isNaN()) continue
            covered++
            last = k + 1
            hours[min(23, (k / perHour).toInt())] += total[k]
        }
        return PriceDayBurn(date, hours.toList(), covered, last)
    }

    /** The share of [d]'s burn done by [minOfDay] (the hour it falls in counted pro rata); null for an empty day. */
    fun shareAt(d: PriceDayBurn, minOfDay: Int): Double? {
        val tot = d.total
        if (tot <= 0) return null
        val m = minOfDay.coerceIn(0, 1440)
        val h = m / 60
        var cum = 0.0
        for (k in 0 until min(h, 24)) cum += d.hours[k]
        if (h < 24) cum += d.hours[h] * (m % 60) / 60.0
        return cum / tot
    }

    /** The middle share by [minOfDay] over the newest [DAYS] full days before [today]; null under [MIN_DAYS] (second = days used). */
    fun usualShare(days: List<PriceDayBurn>, today: LocalDate, minOfDay: Int): Pair<Double, Int>? {
        val use = days.filter { it.date.isBefore(today) && it.full }.sortedByDescending { it.date }.take(DAYS)
        val v = use.mapNotNull { shareAt(it, minOfDay) }
        if (v.size < MIN_DAYS) return null
        return Stats.median(v)!! to v.size
    }

    /**
     * Round 5 P-78: today's calorie blocks, scaled to the band's own day total when it has one (HcFresh: Energy's "Burned
     * today"), so the gap card, the 18:00 nudge and Energy say one burned-today number, never a third series.
     */
    fun todayBurn(s: UiState, today: LocalDate, zone: java.time.ZoneId): PriceDayBurn? {
        val t = s.out.price.burns.firstOrNull { it.date == today } ?: return null
        val band = HcFresh.day(s, today, zone)?.totalKcal?.takeIf { it > 0 } ?: return t
        val sum = t.total.takeIf { it > 0 } ?: return t
        return t.copy(hours = t.hours.map { it * band / sum })
    }

    /**
     * R11: [todayBurn] = today's blocks so far, [eaten] = today's eaten (typed, else Health Connect), [target] = the daily
     * gap you set (kcal), [walk] = R8's walking price. On pace = burn so far / your usual share by the newest covered
     * minute; needed = eaten + the gap; the walk = the shortfall at your walking price.
     */
    fun now(todayBurn: PriceDayBurn?, days: List<PriceDayBurn>, today: LocalDate, eaten: Double?, target: Int?, walk: Price?): PriceGapNow? {
        val t = todayBurn?.takeIf { it.date == today && it.covered > 0 } ?: return null
        val us = usualShare(days, today, t.upTo)
        val share = us?.first
        val onPace = share?.takeIf { it >= MIN_SHARE }?.let { t.total / it }
        val needed = if (eaten != null && target != null) eaten + target else null
        val short = if (needed != null && onPace != null) needed - onPace else null
        val walkMin = short?.takeIf { it > 0 }?.let { PriceMath.walkMinutes(it, walk) }
        return PriceGapNow(t.total, t.upTo, share, us?.second ?: 0, onPace, eaten, target, needed, short, walkMin)
    }

    /** "Burned 1,640 so far, on pace for 2,180. Your target gap needs 2,300: a 24-minute walk." */
    fun sentence(g: PriceGapNow): String = buildString {
        append("Burned ${Fmt.count(g.soFar)} so far")
        g.onPace?.let { append(", on pace for ${Fmt.count(it)}") }
        append(".")
        if (g.needed != null) {
            append(" Your target gap needs ${Fmt.count(g.needed)}")
            val sh = g.short
            when {
                sh == null -> append(".")
                sh <= 0 -> append(": you are on pace to close it.")
                g.walkMin != null -> append(": a ${g.walkMin}-minute walk.")
                else -> append(": ${Fmt.count(sh)} kcal more (your walking price is not known yet).")
            }
        }
    }
}

// ---------------------------------------------------------------- T6 what weather does to your steps

/** T6: a kind of weather day, and the rule that makes it. */
enum class PriceWxKind(val key: String, val title: String, val rule: String) {
    RAIN("rain", "Rainy days", "rain in 3 or more readings, or 1 mm or more in all"),
    HOT("hot", "Very hot days", "35 °C or more"),
    AIR("air", "Bad-air days", "an air quality index of 100 or more"),
    FINE("fine", "Fine days", "none of those"),
}

/** T6: one kind: its days with band steps, their middle and the difference to fine days (null = under [PriceWxSteps.MIN] days a side). */
data class PriceWxRow(val kind: PriceWxKind, val days: Int, val median: Int?, val diff: Int?)

object PriceWxSteps {
    /** Days of a kind (and fine days) before it shows. */
    const val MIN = 5
    /** A day counts with this many band steps or more (fewer = the band was off most of the day). */
    const val MIN_STEPS = 500
    const val HOT_C = 35.0
    const val BAD_AQI = 100.0
    const val RAIN_READINGS = 3
    const val RAIN_MM = 1.0

    /** Each day's kinds from the weather readings kept (an empty set = fine). */
    fun kinds(samples: List<Wx>, zone: ZoneId): Map<LocalDate, Set<PriceWxKind>> =
        samples.groupBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }.mapValues { (_, l) ->
            buildSet {
                val wet = l.mapNotNull { it.rain }.filter { it > 0 }
                if (wet.size >= RAIN_READINGS || wet.sum() >= RAIN_MM) add(PriceWxKind.RAIN)
                if (l.any { (it.tempC ?: -99.0) >= HOT_C || (it.tMax ?: -99.0) >= HOT_C }) add(PriceWxKind.HOT)
                if (l.any { (it.aqi ?: 0.0) >= BAD_AQI }) add(PriceWxKind.AIR)
            }
        }

    /** T6: the middle steps of each kind against fine days, over full days before [today] (tagged days left out). */
    fun rows(kinds: Map<LocalDate, Set<PriceWxKind>>, steps: Map<LocalDate, Int>, skip: Set<LocalDate>, today: LocalDate): List<PriceWxRow> {
        val days = kinds.filterKeys { it.isBefore(today) && it !in skip && (steps[it] ?: 0) >= MIN_STEPS }
        fun of(k: PriceWxKind): List<Int> = days.filter { (_, ks) -> if (k == PriceWxKind.FINE) ks.isEmpty() else k in ks }.keys.map { steps.getValue(it) }
        val fine = of(PriceWxKind.FINE)
        val fineMed = if (fine.size >= MIN) Stats.median(fine.map { it.toDouble() }) else null
        return PriceWxKind.entries.map { k ->
            val v = of(k)
            val med = if (v.size >= MIN) Stats.median(v.map { it.toDouble() }) else null
            PriceWxRow(k, v.size, med?.roundToInt(), if (k != PriceWxKind.FINE && med != null && fineMed != null) (med - fineMed).roundToInt() else null)
        }
    }

    /** "Rain costs you 2,300 steps over 9 rainy days" (fewer steps), or "Rainy days: 400 more steps than fine days (9 days)". */
    fun line(r: PriceWxRow): String? {
        val d = r.diff ?: return null
        val word = when (r.kind) { PriceWxKind.RAIN -> "Rain"; PriceWxKind.HOT -> "Heat"; PriceWxKind.AIR -> "Bad air"; PriceWxKind.FINE -> return null }
        val days = "${r.days} ${r.kind.title.lowercase()}"
        return if (d < 0) "$word costs you ${Fmt.count(-d)} steps over $days" else "${r.kind.title}: ${Fmt.count(d)} more steps than fine days over $days"
    }

    /** The first hour from [now] today with a chance of rain at or over [limitPct]; null = none forecast. */
    fun rainAhead(wx: WxDay?, now: Long, limitPct: Int): WxHour? =
        wx?.hours?.firstOrNull { it.t + 3_600_000L > now && (it.rainPct ?: 0.0) >= limitPct }
}

// ---------------------------------------------------------------- T7 screen against steps

/** T7: one day side by side: screen-on minutes, band steps, the longest sitting block, sleep (the night that ended on it). */
data class PriceScreenDay(val date: LocalDate, val screen: Int, val steps: Int?, val sit: Int?, val sleep: Int?)

/** T7: an hour with screen time and no steps: its day, hour, screen minutes. */
data class PriceIdleHour(val date: LocalDate, val hour: Int, val screen: Int)

/** T7: screen minutes against steps: Spearman's rank correlation over [n] days ([rho] null under [PriceScreenSteps.MIN_LINK]). */
data class PriceScreenLink(val rho: Double?, val n: Int, val p: Double?)

object PriceScreenSteps {
    /** Days with both numbers before a link is worked out. */
    const val MIN_LINK = 14
    /** An hour counts with this many screen minutes or more, the band worn this many minutes of it, and no band steps. */
    const val IDLE_SCREEN = 10
    const val WORN = 30

    fun days(screen: Map<LocalDate, Int>, recs: Map<LocalDate, DayRec>, sit: Map<LocalDate, Int?>): List<PriceScreenDay> =
        screen.toSortedMap().map { (d, m) -> PriceScreenDay(d, m, recs[d]?.steps, sit[d], recs[d]?.night?.asleep) }

    /** Screen minutes against band steps on the same day (days with both, tagged days left out). */
    fun link(days: List<PriceScreenDay>, skip: Set<LocalDate>): PriceScreenLink {
        val p = days.filter { it.steps != null && it.date !in skip }
        if (p.size < MIN_LINK) return PriceScreenLink(null, p.size, null)
        val rho = Reading.spearman(p.map { it.screen.toDouble() }, p.map { it.steps!!.toDouble() })
        return PriceScreenLink(rho, p.size, rho?.let { Reading.rhoP(it, p.size) })
    }

    /** "On days with more screen time you took fewer steps: a medium link over 23 days. A link, not a cause." */
    fun linkLine(l: PriceScreenLink): String {
        val r = l.rho ?: return "A link needs $MIN_LINK days with screen minutes and band steps; ${l.n} so far."
        val word = Reading.strength(r)
        if ((l.p ?: 1.0) >= 0.05 || word == "none") return "No clear link between screen time and steps over ${l.n} days."
        val dir = if (r < 0) "fewer" else "more"
        return "On days with more screen time you took $dir steps: a $word link over ${l.n} days. A link, not a cause."
    }

    /** Screen-on minutes in each hour of the day from [dayStart] ([spans]: from, to in ms). */
    fun perHour(spans: List<Pair<Long, Long>>, dayStart: Long, minutes: Int): IntArray {
        val hours = (minutes + 59) / 60
        val out = IntArray(hours)
        for (h in 0 until hours) {
            val a = dayStart + h * 3_600_000L
            val b = a + 3_600_000L
            out[h] = (spans.sumOf { (x, y) -> max(0L, min(y, b) - max(x, a)) } / 60_000L).toInt()
        }
        return out
    }

    /** T7: the hours of [dates] with [IDLE_SCREEN]+ screen minutes, the band worn [WORN]+ minutes of the hour and no band steps. */
    fun idle(spans: List<Pair<Long, Long>>, mins: Map<LocalDate, Minutes>, zone: ZoneId, dates: List<LocalDate>): List<PriceIdleHour> {
        val out = ArrayList<PriceIdleHour>()
        for (d in dates) {
            val m = mins[d] ?: continue
            val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val per = perHour(spans, start, m.size)
            for (h in per.indices) {
                if (per[h] < IDLE_SCREEN) continue
                val r = (h * 60) until min(m.size, h * 60 + 60)
                if (r.count { m.hr[it] > 0 } < WORN) continue
                if (r.sumOf { m.steps[it] } == 0) out += PriceIdleHour(d, h, per[h])
            }
        }
        return out
    }

    /** How many idle hours fell in each hour of the day. */
    fun byHour(idle: List<PriceIdleHour>): IntArray = IntArray(24).also { a -> for (i in idle) if (i.hour in 0..23) a[i.hour]++ }
}

// ---------------------------------------------------------------- T8 steps with the screen on

/** T8: one day: steps and walking minutes while the screen was on and unlocked, the band's steps that day, which counted each minute. */
data class PriceLookDay(val date: LocalDate, val steps: Int, val walkMin: Int, val looked: Int, val dayBand: Int?, val phoneMin: Int, val bandMin: Int) {
    /** The share of the day's band steps taken while looking (null = no band steps that day). */
    val share: Double? get() = dayBand?.takeIf { it > 0 }?.let { (steps * 100.0 / it).coerceAtMost(100.0) }

    /** "phone", "band" or "phone and band": what counted the minutes while looking. */
    val by: String get() = when {
        phoneMin > 0 && bandMin > 0 -> "phone and band"
        phoneMin > 0 -> "phone"
        else -> "band"
    }
}

object PriceLook {
    /** A minute counts as looking when the screen was on and unlocked for at least half of it. */
    const val HALF_MS = 30_000L
    /** A walking minute while looking: this many steps or more. */
    const val WALK_STEPS = 10
    /** Two phone counter readings this close are joined (their steps spread over the time between them). */
    const val JOIN_MS = 150_000L

    /**
     * Screen-on-and-unlocked spans from usage events (15 screen interactive, 16 not interactive, 17 lock screen shown,
     * 18 lock screen gone). Second = the phone reports its lock screen; when it never does, every screen-on span counts.
     */
    fun spans(ev: List<UseEv>, now: Long): Pair<List<Pair<Long, Long>>, Boolean> {
        val e = ev.filter { it.type in 15..18 }.sortedBy { it.t }
        val keyguard = e.any { it.type == 17 || it.type == 18 }
        val out = ArrayList<Pair<Long, Long>>()
        var on = false
        var locked = keyguard
        var from: Long? = null
        fun open() = on && !locked
        for (x in e) {
            val was = open()
            when (x.type) { 15 -> on = true; 16 -> on = false; 17 -> locked = true; 18 -> locked = false }
            val isOpen = open()
            if (!was && isOpen) from = x.t
            if (was && !isOpen) { from?.let { if (x.t > it) out += it to x.t }; from = null }
        }
        if (open()) from?.let { if (now > it) out += it to now }
        return out to keyguard
    }

    /** The phone's steps by the minute from its counter readings ([second] = the minute is covered by a joined pair). */
    fun phonePerMinute(samples: List<CounterSample>, dayStart: Long, minutes: Int): Pair<IntArray, BooleanArray> {
        val steps = DoubleArray(minutes)
        val cov = BooleanArray(minutes)
        val s = samples.sortedBy { it.t }
        for (i in 1 until s.size) {
            val a = s[i - 1]
            val b = s[i]
            if (b.t - a.t > JOIN_MS || b.t <= a.t || b.count < a.count) continue
            val per = (b.count - a.count).toDouble() / (b.t - a.t)
            var k = ((max(a.t, dayStart) - dayStart) / 60_000L).toInt()
            while (k < minutes) {
                val m0 = dayStart + k * 60_000L
                if (m0 >= b.t) break
                if (k >= 0) {
                    val ov = min(b.t, m0 + 60_000L) - max(a.t, m0)
                    if (ov > 0) { steps[k] += per * ov; if (ov >= HALF_MS) cov[k] = true }
                }
                k++
            }
        }
        return IntArray(minutes) { steps[it].roundToInt() } to cov
    }

    /**
     * T8 for one day: each minute the screen was on and unlocked for half of it or more counts its steps from the phone's
     * counter where the counter covers that minute, else from the band's minute; [dayBand] = the band's steps that day.
     */
    fun day(date: LocalDate, dayStart: Long, minutes: Int, spans: List<Pair<Long, Long>>, band: Minutes?, phone: List<CounterSample>, dayBand: Int?): PriceLookDay? {
        if (band == null && phone.isEmpty()) return null
        val (ph, cov) = phonePerMinute(phone, dayStart, minutes)
        var steps = 0
        var walk = 0
        var looked = 0
        var pm = 0
        var bm = 0
        for (k in 0 until minutes) {
            val m0 = dayStart + k * 60_000L
            val on = spans.sumOf { (a, b) -> max(0L, min(b, m0 + 60_000L) - max(a, m0)) }
            if (on < HALF_MS) continue
            looked++
            val v = when {
                cov[k] -> { pm++; ph[k] }
                band != null && k < band.size -> { bm++; band.steps[k] }
                else -> continue
            }
            steps += v
            if (v >= WALK_STEPS) walk++
        }
        return PriceLookDay(date, steps, walk, looked, dayBand ?: band?.steps?.sum(), pm, bm)
    }

    /** "12 % of your steps (1,040) were taken looking at the phone, 14 minutes in all, over 7 days". */
    fun line(days: List<PriceLookDay>): String? {
        val use = days.filter { it.share != null }
        if (use.isEmpty()) return null
        val steps = use.sumOf { it.steps }
        val all = use.sumOf { it.dayBand ?: 0 }
        if (all <= 0) return null
        return "${Fmt.share(steps * 100.0 / all)} of your steps (${Fmt.count(steps)}) were taken looking at the phone, " +
            "${Fmt.dur(use.sumOf { it.walkMin })} of walking in all, over ${use.size} ${if (use.size == 1) "day" else "days"}"
    }
}

// ---------------------------------------------------------------- U6 goals that move with you

/** U6: one week's goals, set on its Monday, and why each moved. */
data class PriceGoalWeek(val monday: LocalDate, val steps: Int, val active: Int, val stepsWhy: String, val activeWhy: String) {
    fun line(): String = "$monday|$steps|$active|${clean(stepsWhy)}|${clean(activeWhy)}"

    companion object {
        private fun clean(s: String) = s.replace(Regex("[|\\r\\n]"), " ")

        fun parse(s: String): PriceGoalWeek? {
            val p = s.trim().split('|')
            if (p.size < 5) return null
            val d = runCatching { LocalDate.parse(p[0]) }.getOrNull() ?: return null
            return PriceGoalWeek(d, p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null, p[3], p[4])
        }

        fun parseAll(text: String): List<PriceGoalWeek> = text.lineSequence().mapNotNull { parse(it) }.sortedBy { it.monday }.toList()
    }
}

/** U6: today's goals: [eased] = cut for a low-readiness day; [why] = the line the card shows. */
data class PriceDayGoal(
    val steps: Int, val active: Int, val eased: Boolean, val pinnedSteps: Boolean, val pinnedActive: Boolean,
    val stepsWhy: String, val activeWhy: String,
)

/** U6: the floor a goal never goes under, and how it is named on screen. */
data class PriceGoalFloor(val steps: Int, val active: Int, val own: Boolean) {
    val words: String get() = if (own) "your floor of ${Fmt.count(steps)} steps (Your floor)" else "the default floor of ${Fmt.count(steps)} steps and $active active minutes"
}

object PriceGoals {
    const val FIRST_STEPS = 10_000
    /** WHO 2020's 150 active minutes a week, shared over 7 days and rounded up. */
    const val FIRST_ACTIVE = 22
    const val LIFT = 1.05
    const val CAP = 0.10
    const val EASE = 0.20
    const val FLOOR_STEPS = 5_000
    const val FLOOR_ACTIVE = 20
    /** The days looked at, and how many of them need data before a goal moves. */
    const val WINDOW = 14
    const val MIN_DAYS = 10
    /** A day counts towards active minutes when the band was worn this many minutes. */
    const val WORN = 480
    /** Insights' readiness word for a low day. */
    const val LOW = "TAKE IT EASY"

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    fun floor(own: Int?): PriceGoalFloor = if (own != null) PriceGoalFloor(own, FLOOR_ACTIVE, true) else PriceGoalFloor(FLOOR_STEPS, FLOOR_ACTIVE, false)

    private fun roundTo(v: Double, step: Int): Int = ((v / step).roundToInt() * step)

    /**
     * One goal for the week: the middle of [values] (the [WINDOW] days before Monday that have data) x [LIFT], moved at
     * most [CAP] from [last] (or [first] when there is no goal yet), never under [floor]. Under [MIN_DAYS] values the goal
     * stays where it was. Second = why, in words.
     */
    fun move(last: Int?, values: List<Int>, floor: Int, first: Int, step: Int, unit: String): Pair<Int, String> {
        val fmt: (Number) -> String = { if (step >= 100) Fmt.count(it) else "${it.toDouble().roundToInt()}" }
        if (values.size < MIN_DAYS) {
            return if (last == null) max(first, floor) to "First goal: ${fmt(first)} $unit until $MIN_DAYS of the last $WINDOW days have band data (${values.size} so far)"
            else last to "Kept: only ${values.size} of the last $WINDOW days had band data ($MIN_DAYS needed)"
        }
        val med = Stats.median(values.map { it.toDouble() })!!
        val base = (last ?: first).toDouble()
        val want = med * LIFT
        val capped = want.coerceIn(base * (1 - CAP), base * (1 + CAP))
        val v0 = roundTo(capped, step)
        val mid = "your last $WINDOW days' middle was ${fmt(med)}"
        if (v0 < floor) return floor to "At your floor of ${fmt(floor)} $unit: $mid"
        val pct = ((v0 - base) / base * 100).roundToInt()
        val most = abs(capped - want) > 1e-9
        val why = when {
            pct > 0 -> "Up $pct %" + (if (most) ", the most it moves in a week" else "") + ": $mid"
            pct < 0 -> "Down ${-pct} %" + (if (most) ", the most it moves in a week" else "") + ": $mid"
            else -> "Same as last week: $mid"
        }
        return v0 to why
    }

    /** U6: this Monday's goals from the last row and the 14 days before Monday ([steps] / [active] per day with data). */
    fun next(monday: LocalDate, last: PriceGoalWeek?, steps: List<Int>, active: List<Int>, floor: PriceGoalFloor): PriceGoalWeek {
        val (s, sw) = move(last?.steps, steps, floor.steps, FIRST_STEPS, 100, "steps")
        val (a, aw) = move(last?.active, active, floor.active, FIRST_ACTIVE, 1, "minutes")
        return PriceGoalWeek(monday, s, a, sw, aw)
    }

    /**
     * Today's goals: the newest week on or before [today] (or the first goals), a pinned goal as pinned (it never moves or
     * eases), and minus [EASE] for the day when [readiness] for today says go easy (never under the floor). Round 7 C-158:
     * "go easy" is the call HEART shows (ReadyWords.easy: the day's call from readiness and this week's effort [advice], the
     * off-day signs [off]), so MOVE never eases beside a "Steady" on HEART, nor keeps the goal beside a "Take it easy"; the
     * words say why as HEART does. Without [advice] the score's own label ([LOW]) decides, as ReadyWords.word does.
     */
    fun today(
        weeks: List<PriceGoalWeek>, today: LocalDate, pinSteps: Int?, pinActive: Int?, readiness: Readiness?, floor: PriceGoalFloor,
        off: Boolean = false, advice: Advice? = null,
    ): PriceDayGoal {
        val w = weeks.filter { !it.monday.isAfter(today) }.maxByOrNull { it.monday }
        val low = readiness != null && readiness.date == today && ReadyWords.easy(readiness, off, advice)
        fun ease(v: Int, fl: Int, step: Int) = if (low) max(fl, roundTo(v * (1 - EASE), step)) else v
        val s = pinSteps ?: ease(w?.steps ?: FIRST_STEPS, floor.steps, 100)
        val a = pinActive ?: ease(w?.active ?: FIRST_ACTIVE, floor.active, 1)
        val easeWords = "Eased 20 % for today: " + (readiness?.let { ReadyWords.easeWhy(it, off, advice) } ?: "readiness says take it easy")
        val sw = when {
            pinSteps != null -> "Pinned by you: it does not move"
            low -> easeWords
            else -> w?.stepsWhy ?: "First goal: ${Fmt.count(FIRST_STEPS)} steps until the first Monday"
        }
        val aw = when {
            pinActive != null -> "Pinned by you: it does not move"
            low -> easeWords
            else -> w?.activeWhy ?: "First goal: $FIRST_ACTIVE minutes until the first Monday"
        }
        return PriceDayGoal(s, a, low && (pinSteps == null || pinActive == null), pinSteps != null, pinActive != null, sw, aw)
    }

    /** The 14 days before [monday] with data, tagged days left out. */
    fun window(monday: LocalDate, skip: Set<LocalDate>, f: (LocalDate) -> Int?): List<Int> =
        (1L..WINDOW).mapNotNull { k -> monday.minusDays(k).takeIf { it !in skip }?.let(f) }
}

// ---------------------------------------------------------------- U7 weekly guideline check (and the day numbers it needs)

/** One day from the band's minutes: steps, active minutes (moderate + 2 x vigorous; null = no zones), minutes worn, the longest sitting block (null = under 8 h worn). */
data class PriceDayStat(val date: LocalDate, val steps: Int, val active: Int?, val worn: Int, val sit: Int?)

object PriceDayStats {
    /** Sitting is judged on days with the band worn this long. */
    const val SIT_WORN = 480

    /**
     * F33's rule: a minute at 40 to 59 % of the heart rate reserve counts once, at 60 % or more twice (WHO 2020: 75
     * vigorous minutes count as 150 moderate); [skip] = minutes asleep or in a vehicle, left out of sitting.
     */
    fun of(date: LocalDate, m: Minutes, zones: Zones?, skip: (Int) -> Boolean, upto: Int = m.size): PriceDayStat {
        val end = min(upto, m.size)
        var act = 0
        if (zones != null) for (k in 0 until end) {
            val v = m.hr[k]
            if (v <= 0) continue
            act += ActiveRule.points(v, zones) // 6.0 C-59: the one rule
        }
        val worn = (0 until end).count { m.hr[it] > 0 }
        val sit = if (worn >= SIT_WORN) SitMath.blocks(m.hr, m.steps, end, skip).longest?.len ?: 0 else null
        return PriceDayStat(date, (0 until end).sumOf { m.steps[it] }, if (zones != null) act else null, worn, sit)
    }

    /** Minutes of [d] inside the band's sleeps (the night that ended on it, the one that started on it, its naps). */
    fun sleepSkip(d: LocalDate, dayStart: Long, recs: Map<LocalDate, DayRec>): (Int) -> Boolean {
        val ranges = listOfNotNull(recs[d]?.night, recs[d.plusDays(1)]?.night).plus(recs[d]?.naps.orEmpty()).map {
            ((it.start.toEpochMilli() - dayStart) / 60_000).toInt()..((it.end.toEpochMilli() - dayStart) / 60_000).toInt()
        }
        return { k -> ranges.any { k in it } }
    }
}

enum class PriceTickState { MET, OPEN, MISSED }

/** U7: one guideline this week: [have] says where you stand, [rule] the guideline and where it comes from. */
data class PriceTick(val key: String, val title: String, val state: PriceTickState, val have: String, val rule: String)

data class PriceGuideWeek(val monday: LocalDate, val ticks: List<PriceTick>, val done: Boolean) {
    val met: Int get() = ticks.count { it.state == PriceTickState.MET }
}

object PriceGuide {
    const val ACTIVE = 150
    const val STRENGTH = 2
    const val SLEEP = 420
    const val SIT = 60
    const val SIT_DAYS = 5
    const val WEEKS = 8

    /** A band workout named like strength (strength training, weightlifting) or a circuit. */
    fun strengthName(n: String): Boolean = n.contains("strength", true) || n.contains("weight", true) || n.contains("circuit", true)

    /**
     * U7 for the week from [monday] as of [today]: days after today are not counted as misses. [stats] by day, [strength]
     * = days with a circuit or a band strength workout, [sleep] = minutes asleep in the night that ended on each day.
     */
    fun week(monday: LocalDate, today: LocalDate, stats: Map<LocalDate, PriceDayStat>, strength: Set<LocalDate>, sleep: Map<LocalDate, Int>, zones: Boolean): PriceGuideWeek {
        val days = (0L..6L).map { monday.plusDays(it) }
        val past = days.filter { !it.isAfter(today) }
        val done = today.isAfter(days.last())
        val left = days.count { !it.isBefore(today) } // today and the days after it
        val ticks = ArrayList<PriceTick>()
        // 150 active minutes (WHO 2020)
        run {
            val v = past.mapNotNull { stats[it]?.active }
            val sum = v.sum()
            val st = when {
                !zones -> PriceTickState.OPEN
                sum >= ACTIVE -> PriceTickState.MET
                done -> PriceTickState.MISSED
                else -> PriceTickState.OPEN
            }
            val have = if (!zones) "Needs your age for the heart zones" else "$sum of $ACTIVE active minutes"
            ticks += PriceTick("active", "150 active minutes", st, have, "WHO 2020: 150 minutes a week of moderate effort, a vigorous minute counting twice")
        }
        // 2 strength days (WHO 2020)
        run {
            val n = past.count { it in strength }
            val st = when {
                n >= STRENGTH -> PriceTickState.MET
                done || n + left < STRENGTH -> PriceTickState.MISSED
                else -> PriceTickState.OPEN
            }
            ticks += PriceTick("strength", "2 strength days", st, "$n of $STRENGTH strength days", "WHO 2020: muscle-strengthening on 2 or more days a week")
        }
        // 7 hours of sleep on average
        run {
            val v = past.mapNotNull { sleep[it] }
            val avg = if (v.isEmpty()) null else v.average()
            val st = when {
                avg == null -> if (done) PriceTickState.MISSED else PriceTickState.OPEN
                avg >= SLEEP -> PriceTickState.MET
                done -> PriceTickState.MISSED
                else -> PriceTickState.OPEN
            }
            val have = avg?.let { "${Fmt.dur(it.roundToInt())} a night over ${v.size} ${if (v.size == 1) "night" else "nights"}" } ?: "No nights yet"
            ticks += PriceTick("sleep", "7 hours of sleep on average", st, have, "Adult sleep guidance: 7 hours or more a night")
        }
        // no sitting block over 60 minutes on 5 days (the app's own rule)
        run {
            val judged = past.filter { it.isBefore(today) }.mapNotNull { d -> stats[d]?.sit?.let { d to it } }
            val good = judged.count { it.second <= SIT }
            val st = when {
                good >= SIT_DAYS -> PriceTickState.MET
                done || good + left < SIT_DAYS -> PriceTickState.MISSED
                else -> PriceTickState.OPEN
            }
            ticks += PriceTick("sit", "No sitting block over 60 minutes on 5 days", st, "$good of $SIT_DAYS days" + if (judged.size > good) " (${judged.size - good} with a longer block)" else "",
                "Air Live's own rule, from the advice to break up long sitting; a day counts with the band worn 8 hours")
        }
        return PriceGuideWeek(monday, ticks, done)
    }

    /** "3 of 4 this week". */
    fun line(w: PriceGuideWeek): String = "${w.met} of ${w.ticks.size} " + if (w.done) "that week" else "this week"

    /** The [WEEKS] whole weeks before this one, oldest first. */
    fun past(today: LocalDate, stats: Map<LocalDate, PriceDayStat>, strength: Set<LocalDate>, sleep: Map<LocalDate, Int>, zones: Boolean): List<PriceGuideWeek> {
        val mon = PriceGoals.monday(today)
        return (WEEKS downTo 1).map { k -> week(mon.minusWeeks(k.toLong()), today, stats, strength, sleep, zones) }
    }
}

// ---------------------------------------------------------------- the part's state, keys and words

/**
 * Round 6 C-137: a pinned goal keeps the day it was set: "12000@2026-12-18" (segments joined by ";", oldest first; "-" = the
 * pin taken off that day). A pin applies from its day on, never to the days before it (C-77: a goal set now never re-judges
 * the days before). A value written before round 6 has no day; round 7 C-137 gives it the day it is first seen at the first
 * load ([PinGoal.firstLoad]), so the days before it go back to their week's goals once, with a note, never at a later tap.
 */
object PinGoal {
    private fun segs(v: String?): List<Pair<Int?, LocalDate?>> = v?.split(';')?.mapNotNull { p ->
        val t = p.trim()
        if (t.isEmpty()) return@mapNotNull null
        val at = t.indexOf('@')
        val num = if (at < 0) t else t.substring(0, at)
        val d = if (at < 0) null else try { LocalDate.parse(t.substring(at + 1)) } catch (_: Exception) { return@mapNotNull null }
        (if (num == "-") null else num.toIntOrNull() ?: return@mapNotNull null) to d
    }.orEmpty()

    /** The day the pin in force on [d] was set (null = not pinned, or pinned before round 6 kept the day). */
    fun since(v: String?, d: LocalDate): LocalDate? = segs(v).lastOrNull { (_, from) -> from == null || !from.isAfter(d) }?.takeIf { it.first != null }?.second

    /** The goal pinned on [d] (null = not pinned that day). */
    fun on(v: String?, d: LocalDate): Int? = segs(v).lastOrNull { (_, from) -> from == null || !from.isAfter(d) }?.first

    /** [v] with [value] pinned from [today] on (null = the pin taken off from today); null when no day is pinned at all. */
    fun set(v: String?, value: Int?, today: LocalDate): String? {
        val all = segs(v).filter { (_, from) -> from != null && from.isBefore(today) } + (value to today)
        if (all.all { it.first == null }) return null
        return all.joinToString(";") { (n, d) -> "${n ?: "-"}@$d" }
    }

    /**
     * Round 7 C-137: the pref key that keeps the day a pin saved before round 6 was dated ("2026-12-18"), for the one-time
     * note. Kept with the app's other settings; nothing else reads it.
     */
    const val DATED = "u6.pindated"

    /** Round 7 C-137: [v] with every segment that has no day given [today] (null = nothing without a day). */
    fun dated(v: String?, today: LocalDate): String? {
        val s = segs(v)
        if (s.none { it.second == null }) return null
        return s.joinToString(";") { (n, d) -> "${n ?: "-"}@${d ?: today}" }
    }

    /**
     * Round 7 C-137: the pref writes at the first load of this build: a pin saved before round 6 (no day: it applied to every
     * day) gets the day it is first seen ([today]), so the days before it go back to their own week's goals once, here and
     * not at a later + tap; [DATED] notes that day for the one-time note. Empty when nothing is without a day.
     */
    fun firstLoad(pref: (String) -> String?, today: LocalDate): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (k in listOf(PriceKeys.U6_PIN_STEPS, PriceKeys.U6_PIN_ACTIVE)) dated(pref(k), today)?.let { out[k] = it }
        if (out.isNotEmpty()) out[DATED] = today.toString()
        return out
    }

    /**
     * Round 7 C-137: the one-time note, on the day an old pin was dated ([dated], the [DATED] pref) only: "Your pinned steps
     * goal of 6,000 counts from Fri 18 Dec, ..." ([steps] / [active] = the pins in force, null when that one is not pinned).
     */
    fun note(dated: String?, steps: Int?, active: Int?, today: LocalDate): String? {
        val d = try { dated?.let { LocalDate.parse(it) } } catch (_: Exception) { null } ?: return null
        if (d != today) return null
        val what = listOfNotNull(steps?.let { "steps goal of ${Fmt.count(it)}" }, active?.let { "active-minutes goal of $it minutes" })
        if (what.isEmpty()) return null
        return "Your pinned " + what.joinToString(" and ") + " counts from ${Fmt.date(d, today)}, the day this version first read it " +
            "(a pin set before then kept no day). The days before it count at their own week's goal, so your run of days at your goal may be shorter than it was."
    }
}

object PriceKeys {
    /** R11: the daily gap you set (kcal); the 18:00 nudge. */
    const val R11_GAP = "r11.gap"
    const val R11_NUDGE = "r11.nudge"
    /** U6: a pinned steps goal and a pinned active-minutes goal. */
    const val U6_PIN_STEPS = "u6.pinsteps"
    const val U6_PIN_ACTIVE = "u6.pinactive"
}

/** What the 4.8 Price screens draw (OutUi.price). */
data class PriceUi(
    val ready: Boolean = false,
    /** R8: the prices (null = not worked out yet), the stretches kept, and whether the band wrote any floors. */
    val prices: List<Price>? = null,
    val stretches: Int = 0,
    val floors: Boolean = false,
    /** 5.2 B5: climbs up stairs from the phone's pressure sensor (T14) in the last [PriceMath.DAYS] days stand in for the band's floors. */
    val climbs: Boolean = false,
    /** R8 / R11: the band's calories could not be read (no Health Connect permission, or the band's app is not known yet). */
    val noKcal: Boolean = false,
    /** R11: the last 15 days' burn by the hour (today partial). */
    val burns: List<PriceDayBurn> = emptyList(),
    /** T6: the rows and the days with weather kept. */
    val wx: List<PriceWxRow>? = null,
    val wxDays: Int = 0,
    /** T7: screen minutes beside steps (days the phone kept), the link, the idle hours of the last 7 days (null = no Usage access). */
    val screen: List<PriceScreenDay> = emptyList(),
    val link: PriceScreenLink? = null,
    val idle: List<PriceIdleHour>? = null,
    /** T8: the last 7 days (null = no Usage access); false = the phone never reports its lock screen. */
    val look: List<PriceLookDay>? = null,
    val lockSeen: Boolean = true,
    /** U6: the goals by week, oldest first. */
    val goals: List<PriceGoalWeek> = emptyList(),
    /** U6 / U7 / T7: the band's day numbers of the last 63 days, oldest first; the strength days; zones known. */
    val stats: List<PriceDayStat> = emptyList(),
    val strength: Set<LocalDate> = emptySet(),
    val zones: Boolean = true,
)

sealed interface PriceCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/price: drop this part's live state too. */
    data object Cleared : PriceCmd
}

/** U6: today's goals for this state (cheap: read on every steps card). */
fun dayGoal(s: UiState, on: LocalDate? = null): PriceDayGoal {
    val p = s.out
    val today = on ?: s.ins?.today ?: LocalDate.now()
    val own = p.pref(PlanKeys.U4_STEPS)?.toIntOrNull()
    return PriceGoals.today(
        // round 6 C-137: a pin only from the day it was set
        p.price.goals, today, PinGoal.on(p.pref(PriceKeys.U6_PIN_STEPS), today), PinGoal.on(p.pref(PriceKeys.U6_PIN_ACTIVE), today),
        // round 7 C-158: eased on the call HEART shows (ReadyWords: the call and the off-day signs, as the HEART row reads them)
        s.ins?.readiness, PriceGoals.floor(own), s.ins?.offDay != null, s.ins?.advice,
    )
}

/** The 4.6 trust layer's lists for the Price screens, and the privacy paragraph. */
object PriceText {
    const val PRIVACY = "Your price list, goals and steps (4.8): the stretches the price list is worked out from (when, the band's " +
        "active calories in them and how far or how many), the band's calories by the hour for the last 15 days, your goals by " +
        "week and the gap you set are kept on this phone in a few small files, the stretches for 60 days, until you use Delete all " +
        "history. Screen time is read from Android's usage records on the phone only while Usage access is on: on and off times, " +
        "never which apps. Nothing here leaves the phone."
    val CARDS: Map<String, Src> = mapOf("Close today's gap" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf("Close today's gap" to "its line is the sum: burned so far, on pace, the gap's need and the walk")
    val FEATURES: Map<String, String> = emptyMap()
    val NUMS: List<Num> = listOf(
        Num("priceList", Src.WORKED, listOf("What one stretch of your own movement costs"),
            "Not calories from fat or a measure of fat burned: the band's own active-calorie estimate in your stretches.",
            "The band estimates calories from your heart rate and movement; the middle of 10 or more stretches steadies it, not makes it exact.",
            keys = listOf("Your price list")),
        Num("closeGap", Src.WORKED, listOf("Today's burn so far, where it is heading by midnight"),
            "Not fat burned and not a promise: the band's calories so far, scaled by how your usual day goes.",
            "A day unlike your usual ones (a late workout, a lazy evening) moves the pace; the calories come from the band's estimate.",
            keys = listOf("Close today's gap")),
        Num("wxSteps", Src.WORKED, listOf("How the weather moves your daily steps"),
            "Not the weather's effect on everyone: the middle of your own steps on each kind of day.",
            "Weather is kept only on days the app read it; a few days of a kind make it shaky, and other things happen on those days.",
            keys = listOf("Weather and your steps")),
        Num("screenSteps", Src.WORKED, listOf("Your screen minutes a day set beside your steps"),
            "Not proof that the phone keeps you still: a link between two of your own numbers, with its days.",
            "Android keeps about a week of screen events, so the history starts when Air Live starts keeping one number a day.",
            keys = listOf("Screen time and your steps")),
        Num("lookSteps", Src.WORKED, listOf("The share of your steps taken while the screen was on and unlocked"),
            "Not the steps you took reading: a minute counts when the screen was on and unlocked for half of it.",
            "The phone's counter covers only the minutes Air Live was listening; the rest come from the band's minutes.",
            keys = listOf("Steps with the screen on")),
        Num("goals", Src.WORKED, listOf("Your daily steps and active-minutes goals"),
            "Not a target from a guideline: the middle of your own last 14 days plus 5 %, moved at most 10 % a week.",
            "A week of illness or travel pulls it down unless the days are tagged; it follows you rather than leads you.",
            keys = listOf("Goals that move with you")),
        Num("guideline", Src.WORKED, listOf("Four ticks a week against public guidelines"),
            "Not a health check: four counts of your own week against public guidance.",
            "Active minutes need your age for the zones; strength days count circuits and band workouts named as strength only.",
            keys = listOf("Weekly guideline check")),
    )
}

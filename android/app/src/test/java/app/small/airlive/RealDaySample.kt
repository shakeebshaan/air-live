package app.small.airlive

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Random
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 5.2 row 16a: a REAL-LIKE heart day for the heart graph renders (made up, no real person's readings), shaped like the
 * day on the user's phone on Tue 15 Dec 2026 at 14:18 (a phone screenshot): up late after midnight (short
 * strolls about the house with a few steps, the band off on its charger 03:05 to 03:45), asleep 05:48 to 12:06 in
 * stage runs (light, deep, REM, short awake bits; light sleep at 11:59, as their card read), then a walk up to about
 * 120 bpm at 12:40 and a short run into zone 3 at 13:20. Health Connect gives a reading every 4 to 15 seconds with
 * noise and the odd spike (so the minute means are jagged, as a real band's are), synced up to 13:52; the band is live
 * only for the last 3 minutes, so "now" exists. The [BACK] days before it are plausible late-sleeper days of their own
 * (for 3 days and the usual band). Days are midnight to midnight (DayClock.endMin 0).
 */
internal object RealDay {
    val zone: ZoneId = ZoneId.systemDefault()
    /** Tue 15 Dec 2026, the day on their phone. */
    val today: LocalDate = LocalDate.of(2026, 12, 15)
    /** Days kept before today: 3 days needs two, the usual band reads them all. */
    const val BACK = 14

    private fun start(d: LocalDate): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun at(d: LocalDate, min: Int, sec: Int = 0): Long = start(d) + min * 60_000L + sec * 1_000L
    private fun hm(h: Int, m: Int) = h * 60 + m

    /** 14:18:30, the time on their screenshot. */
    val nowMs: Long = at(today, hm(14, 18), 30)
    val clock: Clock = Clock.fixed(Instant.ofEpochMilli(nowMs), zone)
    /** Health Connect's newest synced reading: 13:52 (the minutes after it are "not synced yet" until the live 3). */
    val hcNewestMs: Long = at(today, hm(13, 52))
    private val nowSec: Int = ((nowMs - start(today)) / 1000).toInt()

    /** A day's shape, in minutes from midnight: sleep, walks (up to ~120 bpm), a short run, strolls about the house, band off. */
    private class Plan(
        val sleep: IntRange, val walks: List<IntRange>, val run: IntRange?, val strolls: List<IntRange>, val off: IntRange?,
        val hrv: Double, val breath: Double, val skin: Double, val rest: Int, val seed: Long,
    ) {
        fun exercise(m: Int): Boolean = run?.contains(m) == true || walks.any { m in it }
    }

    private val todayPlan = Plan(
        sleep = hm(5, 48) until hm(12, 6),
        walks = listOf(hm(12, 40) until hm(13, 5)),
        run = hm(13, 20) until hm(13, 32),
        strolls = listOf(10 until 18, 90 until 96, 170 until 175, 245 until 252, 320 until 324, 732 until 736, 820 until 824),
        off = hm(3, 5) until hm(3, 45),
        // skin −0.02 °C: the value their card showed as "−0.0 °C"
        hrv = 22.0, breath = 18.6, skin = -0.02, rest = 61, seed = 15,
    )

    private val planCache = HashMap<LocalDate, Plan?>()

    private fun plan(d: LocalDate): Plan? = planCache.getOrPut(d) {
        if (d == today) return@getOrPut todayPlan
        val k = ChronoUnit.DAYS.between(d, today).toInt()
        if (k !in 1..BACK) return@getOrPut null
        val r = Random(100L + k)
        val from = hm(0, 50) + r.nextInt(150)
        val sleep = from until from + 400 + r.nextInt(90)
        val w0 = hm(17, 30) + r.nextInt(90)
        val walks = listOf(w0 until w0 + 25 + r.nextInt(16))
        val run = if (k % 3 == 1) (hm(19, 40) + r.nextInt(30)).let { it until it + 15 + r.nextInt(11) } else null
        val busy = listOf(sleep, walks[0]) + listOfNotNull(run)
        val strolls = ArrayList<IntRange>()
        while (strolls.size < 6) {
            val a = r.nextInt(1430)
            val s = a until min(1440, a + 3 + r.nextInt(6))
            if (busy.none { it.first < s.last + 1 && s.first < it.last + 1 } && strolls.none { it.first < s.last + 6 && s.first < it.last + 6 }) strolls += s
        }
        Plan(
            sleep, walks, run, strolls.sortedBy { it.first }, if (k == 2) hm(21, 10) until hm(21, 50) else null,
            hrv = 19.0 + r.nextInt(14), breath = ((17.8 + r.nextDouble()) * 10).roundToInt() / 10.0,
            skin = ((-0.4 + 0.8 * r.nextDouble()) * 10).roundToInt() / 10.0, rest = 59 + r.nextInt(5), seed = 100L + k,
        )
    }

    /** The night as stage runs (0 Awake, 1 REM, 2 Light, 3 Deep): deep early, REM late, short awake bits, waking from light. */
    private fun stagesOf(d: LocalDate, p: Plan): List<StageRun> {
        val r = Random(p.seed * 31 + 7)
        val a = p.sleep.first
        val b = p.sleep.last + 1
        val stop = b - 14
        val out = ArrayList<StageRun>()
        var t = a
        var cycle = 0
        fun add(st: Int, len: Int) {
            val e = min(t + len, stop)
            if (e <= t) return
            if (out.isNotEmpty() && out.last().stage == st) out[out.size - 1] = out.last().copy(toMs = at(d, e))
            else out += StageRun(at(d, t), at(d, e), st)
            t = e
        }
        while (t < stop) {
            val late = cycle >= 2
            add(2, 10 + r.nextInt(15))
            add(3, if (late) 8 + r.nextInt(12) else 22 + r.nextInt(18))
            add(2, 10 + r.nextInt(15))
            add(1, if (late) 18 + r.nextInt(14) else 6 + r.nextInt(10))
            if (cycle == 1 || r.nextInt(3) == 0) add(0, 2 + r.nextInt(4))
            cycle++
        }
        // waking from light sleep: the last 14 minutes (11:52 to 12:06 today)
        if (out.last().stage == 2) out[out.size - 1] = out.last().copy(toMs = at(d, b)) else out += StageRun(at(d, stop), at(d, b), 2)
        return out
    }

    private val stageCache = HashMap<LocalDate, IntArray>()

    /** Each minute's sleep stage, −1 = awake out of bed. */
    private fun stageMin(d: LocalDate, p: Plan): IntArray = stageCache.getOrPut(d) {
        val out = IntArray(Minutes.minutesIn(d, zone)) { -1 }
        val s0 = start(d)
        for (s in stagesOf(d, p)) for (m in ((s.fromMs - s0) / 60_000L).toInt() until ((s.toMs - s0) / 60_000L).toInt()) if (m in out.indices) out[m] = s.stage
        out
    }

    /** The heart rate the body ran at in minute [m] (before the band's noise). */
    private fun base(p: Plan, m: Int, stage: Int): Double {
        val wob = 4 * sin(m / 37.0 + p.seed) + 3 * sin(m / 11.0 + p.seed * 2)
        val b = when {
            stage == 3 -> p.rest - 3.0 + wob * 0.3
            stage == 2 -> p.rest + 1.0 + wob * 0.5
            stage == 1 -> p.rest + 6.0 + wob * 0.8
            stage == 0 -> p.rest + 11.0 + wob * 0.5
            p.run?.contains(m) == true -> 128 + 26 * min(1.0, (m - p.run!!.first) / 4.0) + wob * 0.6
            p.walks.any { m in it } -> p.walks.first { m in it }.let { w -> 98 + 18 * min(1.0, (m - w.first) / 6.0) + wob * 0.8 }
            p.strolls.any { m in it } -> 94 + wob
            else -> 77 + 5 * sin((m - 600) / 170.0) + wob
        }
        // the heart coming down after the run and the walks
        var after = 0.0
        p.run?.let { if (stage < 0 && m > it.last && m - it.last < 40) after += 52 * exp(-(m - it.last) / 5.0) }
        p.walks.forEach { if (stage < 0 && m > it.last && m - it.last < 20 && !p.exercise(m)) after += 20 * exp(-(m - it.last) / 3.0) }
        return b + after
    }

    private val minCache = HashMap<LocalDate, Minutes?>()

    /** Health Connect's minutes for [d]: the mean, lowest and highest of its readings and how many, and the band's steps. */
    fun minutes(d: LocalDate): Minutes? = minCache.getOrPut(d) {
        val p = plan(d) ?: return@getOrPut null
        val n = Minutes.minutesIn(d, zone)
        val synced = if (d == today) ((hcNewestMs - start(d)) / 60_000L).toInt() else n
        val st = stageMin(d, p)
        val r = Random(p.seed * 7919)
        val hr = IntArray(n); val lo = IntArray(n); val hi = IntArray(n); val cnt = IntArray(n); val steps = IntArray(n)
        for (m in 0 until synced) {
            val stage = st[m]
            val ex = p.exercise(m)
            // steps: walking, running, a stroll's few, the odd step about the house; none asleep
            steps[m] = when {
                stage >= 0 -> 0
                p.run?.contains(m) == true -> 150 + r.nextInt(23)
                ex -> 92 + r.nextInt(25)
                p.strolls.any { m in it } -> 15 + r.nextInt(41)
                r.nextInt(40) == 0 -> 4 + r.nextInt(17)
                else -> 0
            }
            if (p.off?.contains(m) == true) continue
            val mu = base(p, m, stage)
            val sd = when { stage >= 0 -> 1.8; ex -> 3.0; else -> 3.5 }
            var sec = r.nextInt(6)
            var sum = 0; var c = 0; var l = 255; var h = 0
            while (sec < 60) {
                var v = mu + r.nextGaussian() * sd
                if (stage < 0 && r.nextInt(70) == 0) v += (if (r.nextBoolean()) 1 else -1) * (8 + r.nextInt(9))
                val b = v.roundToInt().coerceIn(40, 200)
                sum += b; c++
                if (b < l) l = b
                if (b > h) h = b
                sec += when { stage >= 0 -> 10 + r.nextInt(6); ex -> 2 + r.nextInt(3); else -> 4 + r.nextInt(6) }
            }
            if (c > 0) { hr[m] = (sum.toDouble() / c).roundToInt(); lo[m] = l; hi[m] = h; cnt[m] = c }
        }
        Minutes(d, hr, steps, lo, hi, cnt)
    }

    private var liveToday: ByteArray? = null

    /** The band's live seconds: today's last 3 minutes only. */
    fun liveSecs(d: LocalDate): ByteArray? {
        if (d != today) return null
        liveToday?.let { return it }
        val out = ByteArray(Minutes.minutesIn(d, zone) * 60)
        val r = Random(4242)
        for (i in nowSec - 179..nowSec) {
            val v = base(todayPlan, i / 60, -1) + 2 * sin(i / 9.0) + r.nextGaussian() * 1.2
            out[i] = v.roundToInt().coerceIn(40, 200).toByte()
        }
        liveToday = out
        return out
    }

    /** The last 180 seconds, as the engine hands them to the screen. */
    val live3: IntArray by lazy { IntArray(180) { k -> (liveSecs(today)!![nowSec - 179 + k].toInt() and 0xFF) } }

    private val dayCache = HashMap<LocalDate, HeartDay?>()

    fun day(d: LocalDate): HeartDay? = dayCache.getOrPut(d) {
        if (plan(d) == null) null else HeartMerge.day(d, zone, ::liveSecs, ::minutes, Instant.ofEpochMilli(hcNewestMs), nowMs, 0)
    }

    private val laneCache = HashMap<LocalDate, DayLanes?>()

    fun lanes(d: LocalDate): DayLanes? = laneCache.getOrPut(d) {
        val p = plan(d) ?: return@getOrPut null
        val m = minutes(d)!!
        val s0 = start(d)
        val n = Minutes.minutesIn(d, zone)
        val isToday = d == today
        val upTo = if (isToday) ((nowMs - s0) / 60_000L).toInt() else n
        val acts = (p.walks.map { ActSeg(at(d, it.first), at(d, it.last + 1), "Walk", ActSrc.PHONE) } +
            listOfNotNull(p.run?.let { ActSeg(at(d, it.first), at(d, it.last + 1), "Run", ActSrc.SESSION) }))
            .filter { it.fromMs < nowMs }.sortedBy { it.fromMs }
        val kcal = FloatArray(24) { h ->
            if (h * 60 >= upTo) Float.NaN
            else (68f + (h * 60 until min((h + 1) * 60, upTo)).sumOf { m.steps[it] } * 0.045f) * min(60, upTo - h * 60) / 60f
        }
        val places = if (isToday) listOf(
            // as on their phone: home for a few minutes after midnight, then not a saved place
            PlaceSeg(at(d, 0), at(d, 20), "Home"), PlaceSeg(at(d, 30), at(d, 130), null), PlaceSeg(at(d, 160), at(d, hm(13, 55)), null),
        ) else listOf(
            PlaceSeg(s0, at(d, p.walks[0].first), "Home"), PlaceSeg(at(d, p.walks[0].last + 6), s0 + n * 60_000L, "Home"),
        )
        DayLanes(
            d, s0, n,
            acts = acts, steps = m.steps.copyOf(), stepsTo = if (isToday) hcNewestMs else null,
            stages = stagesOf(d, p), sleeps = listOf(at(d, p.sleep.first) to at(d, p.sleep.last + 1)),
            hrvNight = p.hrv, kcalHour = kcal, places = places,
            night = NightVals(at(d, p.sleep.first), at(d, p.sleep.last + 1), null, p.breath, p.skin),
            bandLinked = isToday,
        )
    }

    private fun kept(): List<LocalDate> = (0..BACK).map { today.minusDays(it.toLong()) }

    val days = object : HeartDays {
        override fun day(d: LocalDate): HeartDay? = RealDay.day(d)
        override fun first(): LocalDate = today.minusDays(BACK.toLong())
        override fun rests(): Map<LocalDate, Int> = kept().associateWith { plan(it)!!.rest }
        override fun marks(): List<HrMark> = kept().map { d -> plan(d)!!.let { p -> HrMark(at(d, p.sleep.first), at(d, p.sleep.last + 1), MarkKind.SLEEP) } }
            .filter { it.fromMs < nowMs }.sortedBy { it.fromMs }
        override val inline: Boolean get() = true
        override fun lanes(d: LocalDate): DayLanes? = RealDay.lanes(d)
        override fun hrvs(): Map<LocalDate, Double> = kept().associateWith { plan(it)!!.hrv }
    }

    /** The sample's state (the rest of the app as the made-up sample has it) with this day as today in [style]. */
    fun ui(style: HeartStyle = HeartStyle.BROADCAST): UiState = CS.ui.copy(
        heartToday = day(today), live3 = live3, bpm = live3.last(), restLatest = todayPlan.rest to today,
        settings = CS.ui.settings.copy(heartStyle = style),
    )

    /** [h]:[m] as a fraction of a Day plot (midnight to midnight), the middle of that minute: where a render scrubs. */
    fun dayAt(h: Int, m: Int): Float = (hm(h, m) + 0.5f) / Minutes.minutesIn(today, zone)

    /** The minute at [h]:[m] today, in ms (tests). */
    fun ms(h: Int, m: Int): Long = at(today, hm(h, m))
}

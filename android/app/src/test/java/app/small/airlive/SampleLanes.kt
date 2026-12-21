package app.small.airlive

import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 4.2c made-up lanes for the sample heart days (no real person's data), drawn from the same invented day as
 * Sample31 / Sample34 so the lanes and the line agree: a run 18:00-18:40 on run days (recorded in the app today, a band
 * session other days), walks to and from work on weekdays (08:05-08:35, 17:20-17:50) and a long walk on weekends, a short
 * walk at 13:00, the car in between, a still rise around 15:00 on some weekdays (at rest), the night's sleep stages built
 * from each night's stage totals, live HRV from 17:45 today, calories per hour, two places, and two notes today.
 */
internal object SampleLanes {
    private val zone = Sample34.zone
    val today: LocalDate = Sample31.today
    private val nowMs = Sample.now.toEpochMilli()
    private fun noise(i: Int) = fract(sin(i * 12.9898f) * 43758.547f)
    private fun weekend(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
    private fun at(d: LocalDate, min: Int) = d.atStartOfDay(zone).toInstant().toEpochMilli() + min * 60_000L
    private val recs = Sample34.days.associateBy { it.date }

    /** Run days in the sample: a band session at 18:00 whenever the minutes show one. */
    private fun ran(m: Minutes?): Boolean = m != null && (18 * 60 until 18 * 60 + 40).count { it < m.size && m.steps[it] >= 140 } >= 30

    /** Stage runs over a night from its stage totals, in light-deep-light-REM-awake cycles of about 90 minutes. */
    fun stagesOf(s: Sleep): List<StageRun> {
        val deep = s.deep ?: return emptyList()
        val rem = s.rem ?: 0; val light = s.light ?: 0; val awake = s.awake ?: 0
        val cycles = 5
        val out = ArrayList<StageRun>()
        var t = s.start.toEpochMilli()
        val end = s.end.toEpochMilli()
        for (c in 0 until cycles) {
            // deep sleep early in the night, REM late
            val dw = deep * (cycles - c) / 15.0; val rw = rem * (c + 1) / 15.0
            val plan = listOf(2 to light / (2.0 * cycles), 3 to dw, 2 to light / (2.0 * cycles), 1 to rw, 0 to awake / cycles.toDouble())
            for ((st, m) in plan) {
                val len = (m * 60_000L).toLong()
                if (len < 60_000L) continue
                val b = minOf(end, t + len)
                if (b > t) out += StageRun(t, b, st)
                t = b
            }
        }
        if (t < end) out += StageRun(t, end, 2)
        return out
    }

    private val cache = HashMap<LocalDate, DayLanes?>()
    private val livedCache = HashMap<Pair<LocalDate, Int>, DayLanes?>()

    /**
     * 5.2 V10: the day you lived's lanes (the day's end in DayClock.endMin), joined from the two calendar days' lanes the
     * way the engine joins its stores: spans kept by time, per-minute and per-hour arrays joined (DayClock).
     */
    fun lanes(d: LocalDate): DayLanes? {
        val end = DayClock.endMin
        if (end == 0) return calendar(d)
        return livedCache.getOrPut(d to end) {
            val a = calendar(d)
            val b = calendar(d.plusDays(1))
            if (a == null && b == null) return@getOrPut null
            val s0 = DayClock.startMs(d, zone, end)
            val s1 = DayClock.startMs(d.plusDays(1), zone, end)
            val both = listOfNotNull(a, b)
            fun inDay(f: Long, t: Long) = t > s0 && f < s1
            val upTo = minOf(nowMs, s1)
            DayLanes(
                d, s0, DayClock.minutesIn(d, zone, end),
                both.flatMap { it.acts }.filter { inDay(it.fromMs, it.toMs) && it.fromMs < upTo },
                DayClock.livedInts(d, zone, { c -> calendar(c)?.steps }, 1, end),
                if (d == today) nowMs - 9 * 60_000L else null,
                DayClock.livedInts(d, zone, { c -> calendar(c)?.phoneSteps }, 1, end),
                DayClock.livedInts(d, zone, { c -> calendar(c)?.floors }, 1, end),
                both.flatMap { it.stages }.filter { inDay(it.fromMs, it.toMs) }.distinctBy { Triple(it.fromMs, it.toMs, it.stage) },
                both.flatMap { it.sleeps }.filter { inDay(it.first, it.second) }.distinct(),
                a?.hrvNight, DayClock.livedFloats(d, zone, { c -> calendar(c)?.hrvLive }, 5, end),
                DayClock.livedFloats(d, zone, { c -> calendar(c)?.kcalHour }, 60, end),
                PlaceSeg.joined(both.flatMap { it.places.orEmpty() }.filter { inDay(it.fromMs, it.toMs) }.map { PlaceSeg(maxOf(it.fromMs, s0), minOf(it.toMs, s1), it.name) }),
                a?.night, a?.rec, bandLinked = d == today,
            )
        }
    }

    private fun calendar(d: LocalDate): DayLanes? = cache.getOrPut(d) {
        val m = Sample34.minutes(d) ?: return@getOrPut null
        val start = at(d, 0)
        val n = Minutes.minutesIn(d, zone)
        val isToday = d == today
        val wd = !weekend(d)
        val acts = ArrayList<ActSeg>()
        if (ran(m)) acts += if (isToday) ActSeg(at(d, 18 * 60), at(d, 18 * 60 + 40), "Run", ActSrc.RECORDED) else ActSeg(at(d, 18 * 60), at(d, 18 * 60 + 40), "Run", ActSrc.SESSION)
        if (wd) {
            acts += ActSeg(at(d, 8 * 60 + 5), at(d, 8 * 60 + 35), "Walk", ActSrc.PHONE)
            acts += ActSeg(at(d, 8 * 60 + 40), at(d, 9 * 60), "Vehicle", ActSrc.PHONE)
            if (!isToday || nowMs > at(d, 17 * 60 + 50)) acts += ActSeg(at(d, 17 * 60 + 20), at(d, 17 * 60 + 50), "Walk", ActSrc.PHONE)
        } else acts += ActSeg(at(d, 10 * 60), at(d, 11 * 60 + 10), "Walk", ActSrc.SESSION)
        acts += ActSeg(at(d, 13 * 60), at(d, 13 * 60 + 15), "Walk", ActSrc.PHONE)
        acts.sortBy { it.fromMs }
        val upTo = if (isToday) ((nowMs - start) / 60_000L).toInt() else n
        val stepsTo = if (isToday) nowMs - 9 * 60_000L else null
        val phone = if (isToday) IntArray(n) { i -> if (at(d, i) >= stepsTo!! && i < upTo) (40 + 60 * noise(i)).toInt() else 0 } else null
        val floors = IntArray(n).also { f -> if (wd) { f[8 * 60 + 9] = 1; f[8 * 60 + 10] = 1; f[13 * 60 + 16] = 2; f[13 * 60 + 17] = 1 } }
        val rec = recs[d]
        val nights = listOfNotNull(rec?.night, recs[d.plusDays(1)]?.night)
        val stages = nights.flatMap(::stagesOf).filter { it.toMs > start && it.fromMs < start + n * 60_000L }
        val sleeps = nights.map { it.start.toEpochMilli() to it.end.toEpochMilli() }
        val kcal = FloatArray(24) { h ->
            if (h * 60 >= upTo) Float.NaN
            else (78f + (h * 60 until minOf((h + 1) * 60, upTo)).sumOf { m.steps.getOrElse(it) { 0 } } * 0.042f + 6f * noise(h + d.dayOfYear)).let { it * minOf(60, upTo - h * 60) / 60f }
        }
        val hrvLive = if (isToday) FloatArray((n + 4) / 5) { b ->
            val min = b * 5
            when {
                min < 17 * 60 + 45 || min >= upTo -> Float.NaN
                min in 18 * 60 until 18 * 60 + 40 -> 9f + 5f * noise(b)
                else -> 26f + 14f * noise(b + 7)
            }
        } else null
        val places = when {
            weekend(d) -> listOf(PlaceSeg(start, at(d, 10 * 60), "Home"), PlaceSeg(at(d, 11 * 60 + 10), at(d, minOf(upTo, 24 * 60)), "Home"))
            else -> listOfNotNull(
                PlaceSeg(start, at(d, 8 * 60 + 5), "Home"), PlaceSeg(at(d, 9 * 60 + 5), at(d, 17 * 60 + 20), "Work"),
                PlaceSeg(at(d, 17 * 60 + 50), at(d, 18 * 60), "Home"),
                if (upTo > 18 * 60 + 45) PlaceSeg(at(d, 18 * 60 + 45), at(d, minOf(upTo, 24 * 60)), "Home") else null,
            )
        }.filter { it.toMs > it.fromMs }
        val nightVals = rec?.night?.let { s -> NightVals(s.start.toEpochMilli(), s.end.toEpochMilli(), rec.spo2, rec.breath, rec.skin) }
        DayLanes(
            d, start, n, acts, m.steps.copyOf(), stepsTo, phone, floors, stages, sleeps, rec?.hrv, hrvLive, kcal, places, nightVals, rec, bandLinked = isToday,
        )
    }

    val notes: List<HrNote> = listOf(HrNote(at(today, 10 * 60 + 50), NoteKind.COFFEE), HrNote(at(today, 13 * 60 + 20), NoteKind.MEAL))

    val hrvs: Map<LocalDate, Double> = Sample34.days.mapNotNull { r -> r.hrv?.let { r.date to (it * 10).roundToInt() / 10.0 } }.toMap()
}

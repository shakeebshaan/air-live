package app.small.airlive

import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 3.0's made-up session for the renders and the demo clip (never a real route or heart rate).
 * A 40-minute evening run on an invented 6 km loop with one hill, starting at 18:00 on the sample day, an invented heart
 * rate that follows the effort, age 35 (zones), a day of activities, phone steps and recovery tests. Drawn in the
 * no-map mode, so no place is shown.
 */
object Sample3 {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val now = Sample.now.toEpochMilli()
    private val dayStart = Sample.now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    private fun at(h: Int, m: Int) = dayStart + (h * 60 + m) * 60_000L
    private fun noise(i: Int) = fract(sin(i * 12.9898f) * 43758.547f)
    val runStart = at(18, 0)

    /** The invented loop: a wobbly oval around an arbitrary point, one hill on its north side. */
    val run: List<Pt> = run {
        val lat0 = 46.5
        val lon0 = 9.5
        val mLat = 111_195.0
        val mLon = mLat * cos(Math.toRadians(lat0))
        val n = 4000
        val xs = DoubleArray(n + 1)
        val ys = DoubleArray(n + 1)
        val alt = DoubleArray(n + 1)
        val cum = DoubleArray(n + 1)
        for (i in 0..n) {
            val th = 2 * PI * i / n
            val r = 930 + 230 * sin(3 * th) + 110 * cos(5 * th + 0.7)
            xs[i] = r * cos(th)
            ys[i] = 0.72 * r * sin(th)
            alt[i] = 412 + 38 * exp(-((th - 1.9) * (th - 1.9)) / 0.35) + 4 * sin(7 * th)
            if (i > 0) cum[i] = cum[i - 1] + Math.hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1])
        }
        val loop = cum[n]
        val out = ArrayList<Pt>()
        var d = 0.0
        var j = 0
        for (s in 0 until 2400) {
            while (j < n - 1 && cum[j + 1] < d) j++
            val f = ((d - cum[j]) / (cum[j + 1] - cum[j])).coerceIn(0.0, 1.0)
            val x = xs[j] + (xs[j + 1] - xs[j]) * f
            val y = ys[j] + (ys[j + 1] - ys[j]) * f
            val a = alt[j] + (alt[j + 1] - alt[j]) * f
            val grade = (alt[j + 1] - alt[j]) / (cum[j + 1] - cum[j]).coerceAtLeast(0.1) * 100
            val warm = 1 - exp(-s / 95.0)
            val bpm = (96 + 48 * warm + 2.6 * grade.coerceIn(-6.0, 12.0) + s * 0.004 + 3 * sin(s / 37.0) + 2 * noise(s)).roundToInt().coerceIn(90, 182)
            val v = (loop / 2400.0) * (1.08 - 0.035 * grade.coerceIn(-4.0, 10.0)) * (0.85 + 0.15 * warm)
            out += Pt(runStart + s * 1000L, lat0 + y / mLat, lon0 + x / mLon, 4f + 2 * noise(s + 7), a + 1.5 * (noise(s + 3) - 0.5), v.toFloat(), bpm)
            d = (d + v).coerceAtMost(loop - 0.5)
        }
        out
    }
    val runStats = TrackMath.stats(run)

    /** Per-minute heart rate for the day (the band's synced view), matching 2.0's sample day. */
    private val hrMin: List<Int?> = List(19 * 60 + 30) { i ->
        when {
            i < 7 * 60 + 5 -> 53 + (noise(i) * 6).toInt()
            // round 6 P-107 (1): Sunday's morning walk is the band minutes' 10:00-11:10 (Sample31), in the marks and the trail too
            i in 10 * 60 until 11 * 60 + 10 -> 98 + (noise(i) * 12).toInt()
            i in 18 * 60 until 18 * 60 + 40 -> run[((i - 18 * 60) * 60).coerceAtMost(run.size - 1)].bpm
            i in 13 * 60 until 13 * 60 + 30 -> 92 + (noise(i) * 10).toInt()
            noise(i + 900) < 0.04f -> null
            else -> 66 + (noise(i) * 16).toInt()
        }
    }
    val history = Sample.history.copy(hrMin = hrMin, stepsNewest = Sample.now.minusSeconds(9 * 60))

    val marks = listOf(
        // round 6 P-107 (1): one morning walk, 10:00-11:10, as the band's minutes, the lanes and the trail have it (no Sunday drive)
        DoingMark(at(-1, 0), Doing.STILL, 'g'), DoingMark(at(10, 0), Doing.WALK, 'g'), DoingMark(at(11, 10), Doing.STILL, 'g'),
        DoingMark(at(13, 0), Doing.WALK, 'g'), DoingMark(at(13, 32), Doing.STILL, 'g'), DoingMark(at(17, 52), Doing.WALK, 'g'),
        DoingMark(at(18, 0), Doing.RUN, 'g'), DoingMark(at(18, 41), Doing.WALK, 'g'), DoingMark(at(18, 52), Doing.STILL, 'g'),
        DoingMark(at(19, 12), Doing.WALK, 'g'),
    )

    val recoveries = listOf(22, 25, 21, 27, 26, 24, 29, 28).mapIndexed { i, d ->
        RecoveryResult(Sample.now.epochSecond - (8 - i) * 86_400L, 160 + (noise(i) * 12).toInt(), d, d + 12 + (noise(i + 4) * 6).toInt(), i % 3 != 0)
    }

    private val hist = List(180) { i -> (140 + 8 * sin(i / 17.0) + 3 * sin(i / 4.1) + i * 0.02).roundToInt() }
    private val session = run.first().t to run.last().t
    private val meta = SessionMeta(session.first, session.second, runStats.distanceM, run.size)
    private val older = SessionMeta(at(-24 * 2 + 7, 15), at(-24 * 2 + 7, 52), 4120.0, 2220)

    /** The day as on 2.0's sample, with 3.0 on: zones from age 35, the run saved and shown in the no-map mode. */
    val ui = Sample.live.copy(
        bpm = hist.last(), hrHistory = hist, history = history, age = 35, zonesAsked = true,
        zoneSecs = listOf(140, 310, 520, 860, 440, 70), sessionFrom = at(18, 0), recoveries = recoveries,
        track = run, trackStats = runStats, trackStart = run.first().t, shownSession = meta.start, sessions = listOf(meta, older),
        workoutTracks = mapOf(Sample.history.workouts.first().start.toEpochMilli() to TrackMath.clip(run, Sample.history.workouts.first().start.toEpochMilli(), Sample.history.workouts.first().end.toEpochMilli())),
        noMap = true, spm = 112, spmHistory = List(120) { i -> if (i < 20) 0 else (104 + 10 * sin(i / 9.0) + 4 * noise(i)).roundToInt() },
        phoneGap = PhoneGap(312, Sample.now.minusSeconds(9 * 60).toEpochMilli(), true), marks = marks, doingSrc = 'g', motionHz = 100,
        lat = run.last().lat, lon = run.last().lon,
    )

    /** Recording now: 26 minutes into the same run, the notification and the REC chip showing. */
    val recording = ui.copy(recording = true, recordS = 26 * 60 + 14, track = run.take(26 * 60 + 14), trackStats = TrackMath.stats(run.take(26 * 60 + 14)),
        lat = run[26 * 60 + 13].lat, lon = run[26 * 60 + 13].lon, fixAgeS = 0, bpm = run[26 * 60 + 13].bpm)

    /** Before the wearer's age is known: the zones card asks, 2.0's bands stay. */
    val askZones = ui.copy(age = null, zonesAsked = false)

    /** A recovery test running: 42 s after an effort that peaked at 168. */
    val recovering = ui.copy(recov = RecoveryView(42, 168, 21, null, true), bpm = 147)

    /** The phone walking in a pocket, for the motion page, as it would read at second [t]. */
    fun motion(t: Float): MotionFeed {
        val f = MotionFeed()
        val g = 9.80665f
        for (k in 0 until 512) {
            val s = t + (k - 511) * 0.01f
            val ns = ((s + 100f) * 1e9f).toLong()
            val step = 2 * PI.toFloat() * 1.85f * s
            val kick = (0.5f + 0.5f * sin(step)).let { it * it * it }
            val ax = 0.18f * sin(step * 0.5f + 0.4f) + 0.05f * sin(s * 23f)
            val ay = 1f + 0.42f * kick - 0.2f + 0.04f * sin(s * 31f)
            val az = 0.12f + 0.16f * sin(step + 1.1f) + 0.05f * cos(s * 17f)
            f.accel(ns, ax * g, ay * g, az * g)
            f.gyro(ns, 0.9f * sin(step * 0.5f), 0.5f * sin(step + 0.3f) + 0.2f * sin(s * 3f), 0.35f * cos(step * 0.5f + 0.8f))
        }
        return f
    }
}

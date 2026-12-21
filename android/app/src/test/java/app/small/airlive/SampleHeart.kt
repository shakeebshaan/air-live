package app.small.airlive

import java.time.LocalDate
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 4.1a made-up heart days for renders (no real readings): the band's synced minutes of the sample history, plus
 * made-up live seconds where Air Live held the link (17:45 to now today, 07:00-08:00 two days ago). The last three
 * minutes are the sample's live readings.
 */
internal object SampleHeart {
    val zone = Sample34.zone
    val today: LocalDate = Sample31.today
    private val nowMs = Sample.now.toEpochMilli()
    private val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
    private val hcNewest = Sample.now.minusSeconds(9 * 60)
    private fun noise(i: Int) = fract(sin(i * 12.9898f) * 43758.547f)
    private val nowSec = ((nowMs - dayStart) / 1000).toInt()
    private val last3: List<Int> = Sample60.calm

    private val liveCache = HashMap<LocalDate, ByteArray?>()

    fun liveSecs(d: LocalDate): ByteArray? = liveCache.getOrPut(d) {
        val (a, b) = when (d) {
            today -> 17 * 60 + 45 to (nowSec / 60)
            today.minusDays(2) -> 7 * 60 to 8 * 60
            else -> return@getOrPut null
        }
        val m = Sample34.minutes(d)
        val out = ByteArray(Minutes.minutesIn(d, zone) * 60)
        for (min in a until b) {
            // 6.0 P-44: after the band's last sync the user is still sitting (Sample60), so the live seconds stay calm
            val base = m?.hr?.getOrNull(min)?.takeIf { it > 0 } ?: Sample60.CALM
            for (s in 0 until 60) {
                val i = min * 60 + s
                out[i] = (base + 3 * sin(i / 9.0) + 2 * (noise(i) - 0.5)).roundToInt().coerceIn(40, Sample60.RUN_HIGH).toByte()
            }
        }
        if (d == today) last3.forEachIndexed { k, v -> val i = nowSec - (last3.size - 1) + k; if (i in out.indices) out[i] = v.toByte() }
        out
    }

    // 5.2 V10: kept per day's end too (a render with the day ending at 04:00 joins the calendar days, as the engine does)
    private val dayCache = HashMap<Pair<LocalDate, Int>, HeartDay?>()

    fun day(d: LocalDate): HeartDay? = dayCache.getOrPut(d to DayClock.endMin) {
        HeartMerge.day(d, zone, ::liveSecs, Sample34::minutes, hcNewest, nowMs)
    }

    /** The last 180 seconds, as the engine hands them to the screen. */
    val live3: IntArray get() = IntArray(180) { k -> liveSecs(today)?.getOrNull(nowSec - 179 + k)?.toInt()?.and(0xFF) ?: 0 }

    val days = object : HeartDays {
        override fun day(d: LocalDate): HeartDay? = SampleHeart.day(d)
        override fun first(): LocalDate? = Sample34.days.firstOrNull()?.date
        override fun rests(): Map<LocalDate, Int> = Sample34.days.mapNotNull { r -> r.rest?.let { r.date to it.roundToInt() } }.toMap()
        override fun marks(): List<HrMark> = HrMark.of(
            Sample34.days.flatMap { listOfNotNull(it.night) + it.naps } + Sample3.ui.history?.sleeps.orEmpty(), Sample3.ui.sessions,
        )
        override val inline: Boolean get() = true
        // 4.2c: the made-up lanes, notes and nightly HRV
        override fun lanes(d: LocalDate): DayLanes? = SampleLanes.lanes(d)
        override fun notes(): List<HrNote> = SampleLanes.notes
        override fun hrvs(): Map<LocalDate, Double> = SampleLanes.hrvs
    }
}

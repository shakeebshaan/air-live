package app.small.airlive

import android.os.Handler
import android.os.Looper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.12 fork C, the Android side: [StrengthWork] works out the beats each circuit of the last 90 days used (Q8) on one
 * background thread, from the band's minutes (Engine.minutesRange; today's from the merged heart line when it is there).
 * A circuit worked out once is kept in filesDir/strength/beats.csv; the last two days are read again each time (a late
 * sync fills their minutes). Nothing leaves the phone.
 */
object StrengthWork {
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "strength-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)

    fun start(s: UiState) {
        if (!busy.compareAndSet(false, true)) { again.set(true); return }
        pool.execute {
            try {
                var st = s
                do {
                    again.set(false)
                    run(st)
                    st = Out.ui()
                } while (again.get())
            } catch (_: Exception) {
            } finally {
                busy.set(false)
            }
        }
    }

    private fun run(s: UiState) {
        val eng = Engine.peek() ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = DayClock.dayOfMs(System.currentTimeMillis(), zone)
        val from = today.minusDays(TrainHour.DAYS - 1)
        fun dateOf(t: Long): LocalDate = DayClock.dayOfMs(t, zone)
        val runs = s.burn.runs.filter { !dateOf(it.start).isBefore(from) && it.start <= now }
        val have = Out.state.strength
        val beats = HashMap<Long, Double>()
        val thin = HashSet<Long>()
        val starts = runs.map { it.start }.toSet()
        // keep what was worked out for days that can no longer change
        for ((t, b) in have.beats) if (t in starts && dateOf(t).isBefore(today.minusDays(1))) beats[t] = b
        for (t in have.thin) if (t in starts && dateOf(t).isBefore(today.minusDays(1))) thin += t
        val need = runs.filter { it.start !in beats && it.start !in thin }
        if (need.isNotEmpty()) {
            val days = need.map { dateOf(it.start) }
            val mins = try { eng.minutesRange(days.min(), days.max()) } catch (_: Exception) { emptyMap() }
            val heart = s.heartToday?.takeIf { it.date == today && it.has() }
            for (r in need) {
                val d = dateOf(r.start)
                val dayStart = d.atStartOfDay(zone).toInstant().toEpochMilli()
                val (hr, start) = if (d == today && heart != null) heart.bpm to heart.startMs else (mins[d]?.hr ?: IntArray(0)) to dayStart
                val b = TrainHour.beatsUsed(r.start, r.end, hr, start)
                if (b != null) beats[r.start] = b else thin += r.start
            }
        }
        StrengthPart.file()?.let { Strength.write(it, Strength.beatsLines(beats, thin)) }
        main.post { StrengthPart.worked(now, beats, thin) }
    }
}

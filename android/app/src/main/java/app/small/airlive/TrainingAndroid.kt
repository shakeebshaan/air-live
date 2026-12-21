package app.small.airlive

import android.os.Handler
import android.os.Looper
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.12 fork L, the Android side ([TrainingWork]): S1, S2, S3, S11 and the circuit days' loads (Q4) on one background
 * thread, from the band's minutes of the 132 days up to the day shown (90 shown, 42 before them for the running averages),
 * the band's workouts (the 30 days the app reads now and the older ones kept per day in history/lanes) and the circuits;
 * and S9's hour temperature from what 4.10's weather already keeps (weather.csv and ways/hours.csv): read only, and only
 * with the weather on. No network here. Nothing leaves the phone.
 */
object TrainingWork {
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "training-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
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
        val app = Out.app() ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val anchor = (s.hist.past?.date ?: today).let { if (it.isAfter(today)) today else it }
        val mins = try { eng.minutesRange(anchor.minusDays(FreshMath.SPAN - 1L), anchor) } catch (_: Exception) { emptyMap() }
        val spans = workouts(app.filesDir, s, anchor.minusDays(Sketcher.TOP_WEEKS * 7L + 6), anchor)
        val ins = s.ins?.takeIf { it.today == today }
        val lived = DayClock.dayOfMs(now, zone).let { if (it.isAfter(today)) today else it }
        val inp = TrainIn(mins, spans, s.burn.runs, s.zones, anchor, today, zone, DayTags.now.keys, ins?.readiness?.score, ins?.load?.ratio, now, lived)
        val out = Training.compute(inp)
        main.post { TrainingPart.worked(now, anchor, today, out) }
    }

    /** The band's workouts (start, end) from [from] to [to]: the 30 days read now, and older ones kept per day. */
    private fun workouts(files: File, s: UiState, from: LocalDate, to: LocalDate): List<Pair<Long, Long>> {
        val out = LinkedHashMap<Long, Long>()
        s.history?.workouts?.forEach { out[it.start.toEpochMilli()] = it.end.toEpochMilli() }
        val lanes = LaneStore(File(files, "history/lanes"))
        var d = from
        while (!d.isAfter(to)) {
            try { lanes.get(d)?.workouts?.forEach { (a, b, _) -> out.putIfAbsent(a, b) } } catch (_: Exception) {}
            d = d.plusDays(1)
        }
        return out.entries.filter { it.value > it.key }.map { it.key to it.value }.sortedBy { it.first }
    }

    /** S9: the hour's temperature for [mid] from the weather Air Live already keeps; with the weather off, not known. */
    fun temp(mid: Long, wxOn: Boolean) {
        pool.execute {
            val t = try {
                val app = Out.app()
                if (!wxOn || app == null) null else {
                    val wx = File(app.filesDir, "weather.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(Wx::parse).orEmpty()
                    val hours = File(app.filesDir, "ways/hours.csv").takeIf { it.exists() }?.zLines().orEmpty()
                        .mapNotNull { l -> l.split(',').takeIf { it.size >= 2 }?.let { p -> p[0].toLongOrNull()?.let { t -> p[1].toDoubleOrNull()?.let { t to it } } } }
                    HeatMath.tempAt(mid, (wx.mapNotNull { w -> w.tempC?.let { w.t to it } } + hours).sortedBy { it.first })
                }
            } catch (_: Exception) { null }
            main.post { TrainingPart.temp(SweatTemp(mid, t)) }
        }
    }
}

package app.small.airlive

import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/*
 * 4.9 fork N, the Android side: reads the band's main nights of the last 60 days (the kept day lines, plus today's newest
 * night from the latest Health Connect read), their stage runs (Health Connect's sleep sessions, else the stages the heart
 * graph kept per day), the band's minutes around each night, its SpO2 readings, the bedroom check's samples and the meal,
 * last-bite and drink taps, and works P3, P4, P6, P10, P13 and P14 out on one background thread. One file is written (5.2 B2):
 * cycles/bednights.csv, the bedroom check's light and loudness beside each night's wake-ups and fast-heart stretches, 60 days,
 * so nights older than the check's own 3 days keep them ([BedKept], through SafeIo). Nothing leaves the phone.
 */
object CyclesWork {
    private const val MIN_MS = 60_000L
    private const val HC_EVERY = 15 * MIN_MS
    /** A Health Connect session belongs to a night when its start and end are this close to the night's. */
    private const val MATCH_MS = 10 * MIN_MS

    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "cycles-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)
    @Volatile private var hcAt = 0L
    @Volatile private var sessions: List<NightRuns>? = null
    @Volatile private var oxygen: List<HcRow>? = null
    /** 5.2 B2: the kept bedroom lines (null = not read from the file yet). */
    @Volatile private var kept: List<BedKept>? = null

    private fun keptFile(app: android.content.Context): File = File(app.filesDir, "cycles/bednights.csv")

    /** Delete all data: the folder is gone; read nothing back. */
    fun forget() { kept = emptyList() }

    /** True when Health Connect is due a fresh read. */
    fun due(now: Long): Boolean = now - hcAt >= HC_EVERY

    /** Start a run unless one is going (then one more run follows it). */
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

    /** The main nights of the last [Cycles.KEEP_DAYS] days by the day they ended: the kept day lines, plus the newest read. */
    private fun nights(days: List<DayRec>, h: BandDay?, today: LocalDate, zone: ZoneId): List<Pair<LocalDate, Sleep>> {
        val from = today.minusDays(Cycles.KEEP_DAYS.toLong())
        val out = days.filter { it.night != null && !it.date.isBefore(from) && !it.date.isAfter(today) }.associate { it.date to it.night!! }.toMutableMap()
        // the newest read's night fills a day the day lines do not have yet (a nap of under 3 h in bed never stands in for a night)
        if (h?.sleepStart != null && h.sleepEnd != null && h.sleepMin != null && Duration.between(h.sleepStart, h.sleepEnd).toMinutes() >= 180) {
            val d = h.sleepEnd.atZone(zone).toLocalDate()
            if (!d.isBefore(from) && !d.isAfter(today) && out[d] == null) out[d] = Sleep(h.sleepStart, h.sleepEnd, h.sleepMin, h.deepMin, h.lightMin, h.remMin, h.awakeMin)
        }
        return out.entries.sortedByDescending { it.key }.map { it.key to it.value }
    }

    private fun run(s: UiState) {
        val eng = Engine.peek() ?: return
        val app = Out.app()
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val nowI = Instant.ofEpochMilli(now)
        val from = today.minusDays(Cycles.KEEP_DAYS + 1L).atStartOfDay(zone).toInstant()
        if (due(now) || sessions == null) {
            hcAt = now
            runBlocking { withTimeoutOrNull(60_000L) { eng.nightStages(from, nowI) } }?.let { sessions = it }
            runBlocking { withTimeoutOrNull(60_000L) { eng.spo2(from.minus(Duration.ofDays(1)), nowI) } }?.let { oxygen = it }
        }
        val days = try { eng.dayRecs() } catch (_: Exception) { s.ins?.year.orEmpty() }
        val ns = nights(days, s.history, today, zone)
        if (ns.isEmpty()) { Out.set { it.copy(cycles = it.cycles.copy(nights = emptyList(), at = now, hcStages = sessions != null)) }; return }
        val mins = try { eng.minutesRange(ns.last().first.minusDays(1), today) } catch (_: Exception) { emptyMap() }
        val store = eng.burn.store
        val bites = try { store.fasts().filter { !it.first }.map { it.t } } catch (_: Exception) { emptyList() }
        val taps = try { store.mealTaps() } catch (_: Exception) { emptyList() }
        val drinks = s.phone.habits.filter { it.second == "alcohol" }.map { it.first }
        val bed = app?.let { a ->
            try {
                PhoneLog.read(a, "bedroom", 3).mapNotNull { r -> r[0].toLongOrNull()?.let { BedLog(it, r.getOrNull(1)?.toFloatOrNull(), r.getOrNull(2)?.toFloatOrNull()) } }
            } catch (_: Exception) { null }
        } ?: s.phone.bedLog
        val ses = sessions.orEmpty()
        val ox = oxygen?.map { it.start.toEpochMilli() to it.value }
        val out = ns.map { (d, n) ->
            val a = n.start.toEpochMilli()
            val b = n.end.toEpochMilli()
            val runs = ses.firstOrNull { kotlin.math.abs(it.startMs - a) <= MATCH_MS && kotlin.math.abs(it.endMs - b) <= MATCH_MS }?.runs?.takeIf { it.isNotEmpty() }
                ?: try { eng.keptStages(d)?.filter { it.toMs > a - MATCH_MS && it.fromMs < b + MATCH_MS } } catch (_: Exception) { null }
                ?: emptyList()
            val fromMs = Math.floorDiv(a, MIN_MS) * MIN_MS - Cycles.WIND_MIN * MIN_MS
            val len = ((b - fromMs) / MIN_MS).toInt() + Cycles.AFTER_MIN + 1
            val (hr, st) = Cycles.stitch(fromMs, len, zone) { mins[it] }
            Cycles.read(d, a, b, runs, fromMs, hr, st, ox, Cycles.context(a, bites, taps, drinks), bed)
        }
        // 5.2 B2: keep what the bedroom check showed beside each night, and give it back to the nights past its own 3 days
        val keep = app?.let { a ->
            val f = keptFile(a)
            val old = kept ?: try { SafeIo.lines(f)?.mapNotNull(BedKept::parse) } catch (_: Exception) { null }.orEmpty()
            val next = Cycles.mergeKept(old, out, now, today)
            if (next != old) try { f.parentFile?.mkdirs(); SafeIo.writeAtomic(f, next.joinToString("") { it.line() + "\n" }.toByteArray()) } catch (_: Exception) {}
            kept = next
            next
        }.orEmpty()
        val shown = if (keep.isEmpty()) out else out.map { Cycles.withKept(it, keep) }
        Out.set { it.copy(cycles = it.cycles.copy(ready = true, nights = shown, at = now, hcStages = sessions != null)) }
    }
}

package app.small.airlive

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 3.4: the controller behind the history. It reads everything Health Connect holds about the band back,
 * month by month (in the app while it is open, then as a background job with Health Connect's background read), follows
 * Health Connect's change notes so late syncs, edits and deletions land, keeps the back-dated scores and the rollups up
 * to date, opens a history view, and sets the whole app to a past day. Everything stays in the app's private storage.
 */

data class FillUi(val running: Boolean = false, val paused: Boolean = false, val state: FillState? = null, val allowed: Boolean? = null, val error: String? = null)
data class StoreUi(val first: LocalDate? = null, val days: Int = 0, val minuteDays: Int = 0, val bytes: Long = 0)

/** A past day as every page shows it: its kept day as the band's day, and the insights as they stood that evening. */
class Past(val date: LocalDate, val day: BandDay, val ins: Ins)

data class HistUi(
    /** The series in the open history view (null = closed). */
    val open: String? = null,
    val data: SeriesData? = null,
    val weeks: List<Bucket> = emptyList(),
    val months: List<Bucket> = emptyList(),
    /** A score's inputs at the scrubbed day (how it is worked out). */
    val inputs: Pair<LocalDate, List<Part>>? = null,
    /** Series that have data, for the year grid's keys. */
    val keys: List<String> = emptyList(),
    val fill: FillUi = FillUi(),
    val store: StoreUi = StoreUi(),
    val origins: Map<Kind, Map<String, Int>>? = null,
    val scanning: Boolean = false,
    val viewDay: LocalDate? = null,
    val past: Past? = null,
    val meter: MeterUi = MeterUi(),
)

sealed interface HistCmd {
    data class Open(val key: String) : HistCmd
    data object Close : HistCmd
    data class Scrub(val date: LocalDate) : HistCmd
    data class ViewDay(val date: LocalDate?) : HistCmd
    data class Fill(val on: Boolean) : HistCmd
    data class DeleteBefore(val date: LocalDate) : HistCmd
    data object DeleteAll : HistCmd
    data object Scan : HistCmd
    data class Meter(val on: Boolean) : HistCmd
    data object CopyMeter : HistCmd
}

class HistCtl(
    private val app: Context,
    private val archive: Archive,
    private val health: HealthReader,
    private val scope: CoroutineScope,
    private val ui: () -> UiState,
    private val set: (HistUi) -> Unit,
    private val source: () -> String?,
) {
    companion object {
        /** Days a score looks back (the HRV status base reaches 66 days): a changed day touches the scores up to this many days after it. */
        const val LOOKBACK = 70L
        const val JOB_ID = 3401
    }

    private val dir = File(app.filesDir, "history")
    private val scores = ScoreHistory(dir)
    private val rollups = RollupStore(dir)
    private val fillFile = File(dir, "fill.txt")
    private val tokenFile = File(dir, "changes.token")
    private var fillJob: Job? = null
    private var passJob: Job? = null
    private var paused = false
    private var dirty: java.util.TreeSet<LocalDate> = java.util.TreeSet()
    private val zone: ZoneId get() = ZoneId.systemDefault()
    val meter = FrameMeter(File(app.filesDir, "frames.txt"))

    private fun h(): HistUi = ui().hist
    private fun put(f: (HistUi) -> HistUi) = set(f(h()))

    fun state(): FillState? = try { fillFile.takeIf { it.exists() }?.readText()?.let(FillState::parse) } catch (_: Exception) { null }
    private fun save(s: FillState) = try { dir.mkdirs(); fillFile.writeText(s.line()) } catch (_: Exception) {}

    /** After the day history is loaded: the scores (worked out again if their formula changed), rollups, storage. */
    fun onLoaded() {
        scope.launch {
            val fresh = withContext(Dispatchers.IO) {
                rollups.load()
                meter.load()
                scores.load()
            }
            put { it.copy(fill = it.fill.copy(state = state()), meter = meter.ui()) }
            if (!fresh) {
                val days = archive.days()
                if (days.isNotEmpty()) markDirty(days.first().date, LocalDate.now(zone))
            }
            storage()
            passScores()
        }
    }

    private fun markDirty(from: LocalDate, to: LocalDate) {
        var d = from
        while (!d.isAfter(to)) { dirty += d; d = d.plusDays(1) }
    }

    /**
     * After the archive took new or changed days: the scores of those days and of the [LOOKBACK] days after each, and
     * the rollups of the buckets that hold them. Called by the engine after each read.
     */
    fun afterArchive() {
        val changed = archive.takeChanged()
        if (changed.isEmpty()) return
        val today = LocalDate.now(zone)
        for (d in changed) markDirty(d, minOf(today, d.plusDays(LOOKBACK)))
        scope.launch {
            withContext(Dispatchers.IO) {
                val days = archive.days()
                for (def in Metrics.all) if (def.ofDay != null) SeriesData.of(def, days, emptyMap(), today)?.let { rollups.update(it, changed) }
                rollups.save()
            }
            storage()
            if (fillJob?.isActive != true) passScores()
        }
    }

    /** Works out the dirty days' scores off the main thread, then their rollups. */
    private fun passScores() {
        if (passJob?.isActive == true || dirty.isEmpty()) return
        passJob = scope.launch {
            val todo = dirty
            dirty = java.util.TreeSet()
            withContext(Dispatchers.Default) {
                val s = ui()
                val days = archive.days()
                val first = days.firstOrNull()?.date
                val dates = if (first == null) emptyList() else todo.filter { !it.isBefore(first) }
                if (dates.isNotEmpty()) {
                    val got = ScoreHistory.pass(days, { archive.minutes(it) }, dates, zone, s.zones, s.sleepNeed)
                    scores.put(got)
                    scores.save()
                    val all = scores.all()
                    val today = LocalDate.now(zone)
                    for (k in Metrics.SCORES) SeriesData.of(Metrics.byKey.getValue(k), emptyList(), all, today)?.let { rollups.update(it, dates) }
                    rollups.save()
                }
            }
            h().open?.let { load(it) }
            if (dirty.isNotEmpty()) passScores()
        }
    }

    private fun storage() {
        scope.launch {
            val (st, keys) = withContext(Dispatchers.IO) {
                val days = archive.days()
                StoreUi(days.firstOrNull()?.date, days.size, archive.minuteDays().size, archive.bytes()) to
                    Metrics.all.filter { d -> d.ofDay == null || days.any { r -> d.ofDay.invoke(r) != null } }.map { d -> d.key }
            }
            put { it.copy(store = st, keys = keys) }
        }
    }

    // ---------------------------------------------------------------- M1: the read-back

    /**
     * Reads the band's history back month by month, from this month into the past, while the app is open. Only with
     * Health Connect's history permission (without it Health Connect gives 30 days and the read-back would stop there).
     */
    fun fill(allowed: Boolean?) {
        put { it.copy(fill = it.fill.copy(allowed = allowed)) }
        val src = source() ?: return
        if (allowed != true || paused || fillJob?.isActive == true) return
        val s0 = state() ?: Backfill.start(LocalDate.now(zone))
        if (s0.done) return
        fillJob = scope.launch {
            put { it.copy(fill = it.fill.copy(running = true, state = s0, error = null)) }
            val s = withContext(Dispatchers.IO) { runMonths(src, s0, 600) { !paused } }
            put { it.copy(fill = it.fill.copy(running = false, state = s)) }
            afterArchive()
            passScores()
            if (!s.done && s.waitUntil > System.currentTimeMillis() && !paused) {
                delay(s.waitUntil - System.currentTimeMillis() + 500)
                fill(true)
            }
        }
    }

    /** Runs the read-back for up to [months] months (in the app or in the background job), saving after each. */
    suspend fun runMonths(src: String, s0: FillState, months: Int, go: () -> Boolean): FillState {
        val today = LocalDate.now(zone)
        return Backfill.run(
            s0, { m -> health.month(src, m, zone, today) },
            { d ->
                // an older read only fills what the day history lacks; days without minutes get them
                d.days.forEach { archive.put(it, fill = true) }
                d.minutes.forEach { if (!archive.hasMinutes(it.date)) archive.putMinutes(it) }
                archive.save()
            },
            { st -> save(st); put { it.copy(fill = it.fill.copy(state = st)) } },
            months, { System.currentTimeMillis() }, go,
        )
    }

    /** The app went to the background with the read-back unfinished: let Android carry on with it (background read only). */
    fun scheduleBackground(bgAllowed: Boolean?) {
        val s = state() ?: return
        if (s.done || bgAllowed != true || paused) return
        try {
            val js = app.getSystemService(JobScheduler::class.java) ?: return
            js.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(app, FillJob::class.java))
                    .setRequiresBatteryNotLow(true)
                    .setRequiresDeviceIdle(false)
                    .setMinimumLatency(60_000L)
                    .setOverrideDeadline(6 * 3_600_000L)
                    .build(),
            )
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- change notes

    /**
     * Health Connect's change notes since the last read: the days they touch are read again (minutes and lines). An
     * expired token or a deletion means the last 30 days again. The first call only takes a token.
     */
    suspend fun followChanges(src: String) {
        val tok = try { tokenFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() } } catch (_: Exception) { null }
        if (tok == null) {
            health.changesToken(src)?.let { t -> dir.mkdirs(); tokenFile.writeText(t) }
            return
        }
        val (changes, next, expired) = health.changes(tok)
        val today = LocalDate.now(zone)
        val days = ChangePlan.days(changes, expired, today, zone)
        for (d in days) health.minutes(d, zone, src)?.let { archive.putMinutes(it) }
        val t = next ?: health.changesToken(src)
        if (t != null) { dir.mkdirs(); tokenFile.writeText(t) }
        if (days.isNotEmpty()) {
            // the day lines of older days come from the month read (the regular read covers the last 30 days)
            val months = days.filter { it.isBefore(today.minusDays(30)) }.map { java.time.YearMonth.from(it) }.distinct()
            for (m in months) health.month(src, m, zone, today).days.forEach { if (it.date in days) archive.put(it) }
            archive.save()
        }
    }

    // ---------------------------------------------------------------- the history view (M2-M5)

    private fun load(key: String) {
        scope.launch {
            val r = withContext(Dispatchers.Default) {
                val def = Metrics.byKey[key] ?: return@withContext null
                val today = LocalDate.now(zone)
                val data = SeriesData.of(def, archive.days(), scores.all(), today) ?: return@withContext null
                Triple(data, rollups.get(key, Level.WEEK).ifEmpty { Rollups.of(data, Level.WEEK) }, rollups.get(key, Level.MONTH).ifEmpty { Rollups.of(data, Level.MONTH) })
            }
            if (h().open == key) put { it.copy(data = r?.first, weeks = r?.second.orEmpty(), months = r?.third.orEmpty()) }
        }
    }

    /** A score's inputs as they stood at [date]: the same function, the data up to that day. */
    private fun inputs(key: String, date: LocalDate) {
        if (key !in Metrics.SCORES) return
        scope.launch {
            val parts = withContext(Dispatchers.Default) {
                val s = ui()
                val ins = pastIns(date, s) ?: return@withContext null
                when (key) {
                    "readiness" -> ins.readiness?.parts
                    "sleepScore" -> ins.sleepScore?.parts
                    "stressScore" -> ins.stressScore?.parts
                    else -> null
                }
            }
            if (h().open == key) put { it.copy(inputs = parts?.let { p -> date to p }) }
        }
    }

    private fun pastIns(date: LocalDate, s: UiState): Ins? {
        val days = archive.days().filter { !it.date.isAfter(date) }
        if (days.isEmpty()) return null
        val mins = archive.minutesRange(date.minusDays(ScoreHistory.MIN_WINDOW), date)
        return Insights.compute(InsIn(days, mins, ScoreHistory.endOf(date, zone), zone, s.zones, s.sleepNeed, installed = s.installedAt))
    }

    // ---------------------------------------------------------------- commands

    fun cmd(c: HistCmd, askHistory: () -> Unit) {
        when (c) {
            is HistCmd.Open -> { put { it.copy(open = c.key, data = null, inputs = null) }; load(c.key) }
            HistCmd.Close -> put { it.copy(open = null, data = null, inputs = null, weeks = emptyList(), months = emptyList()) }
            is HistCmd.Scrub -> h().open?.let { inputs(it, c.date) }
            is HistCmd.ViewDay -> viewDay(c.date)
            is HistCmd.Fill -> {
                paused = !c.on
                put { it.copy(fill = it.fill.copy(paused = paused)) }
                if (c.on) { if (h().fill.allowed == true) fill(true) else askHistory() }
            }
            is HistCmd.DeleteBefore -> scope.launch {
                withContext(Dispatchers.IO) { archive.deleteBefore(c.date); scores.dropBefore(c.date); scores.save(); rollups.clear(); rebuildRollups() }
                archive.takeChanged()
                storage()
            }
            HistCmd.DeleteAll -> scope.launch {
                fillJob?.cancel()
                withContext(Dispatchers.IO) {
                    archive.deleteAll(); scores.clear(); scores.save(); rollups.clear(); rollups.save()
                    fillFile.delete(); tokenFile.delete()
                }
                archive.takeChanged()
                put { it.copy(fill = FillUi(allowed = it.fill.allowed), viewDay = null, past = null) }
                storage()
            }
            HistCmd.Scan -> scan()
            is HistCmd.Meter -> { meter.on = c.on; meter.save(); put { it.copy(meter = meter.ui()) } }
            HistCmd.CopyMeter -> try {
                (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Air Live frame meter", meter.report()))
                Toast.makeText(app, "Frame report copied", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }
    }

    private fun rebuildRollups() {
        val days = archive.days()
        val today = LocalDate.now(zone)
        val all = scores.all()
        for (def in Metrics.all) SeriesData.of(def, days, all, today)?.let { rollups.rebuild(it) }
        rollups.save()
    }

    private fun scan() {
        val src = source() ?: return
        if (h().scanning) return
        put { it.copy(scanning = true) }
        scope.launch {
            val r = try { withContext(Dispatchers.IO) { health.originScan() } } catch (_: Exception) { null }
            put { it.copy(scanning = false, origins = r ?: it.origins) }
            // the band's own origin first in the readout
            if (r != null) put { it.copy(origins = r.mapValues { (_, m) -> m.entries.sortedByDescending { e -> if (e.key == src) Int.MAX_VALUE else e.value }.associate { e -> e.key to e.value } }) }
        }
    }

    // ---------------------------------------------------------------- M6: go back to any day

    private fun viewDay(date: LocalDate?) {
        val today = LocalDate.now(zone)
        if (date == null || !date.isBefore(today)) { put { it.copy(viewDay = null, past = null) }; return }
        put { it.copy(viewDay = date) }
        scope.launch {
            val p = withContext(Dispatchers.Default) {
                val s = ui()
                val ins = pastIns(date, s) ?: return@withContext null
                Past(date, PastDay.band(archive.day(date), archive.minutes(date), source(), date, zone), ins)
            }
            if (h().viewDay == date) put { it.copy(past = p) }
        }
    }
}

/** 3.4 M1: the read-back carried on by Android while the app is closed (Health Connect's background read). */
class FillJob : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val eng = Engine.get(applicationContext)
        job = CoroutineScope(Dispatchers.Main).launch {
            val more = try { eng.backgroundFill() } catch (_: Exception) { true }
            jobFinished(params, more)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }
}

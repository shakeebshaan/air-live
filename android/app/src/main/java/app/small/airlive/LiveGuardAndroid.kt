package app.small.airlive

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

// 4.6 the live link (fork L): the Out part (glitch counts, accuracy audit, dropout causes, simulated source). The engine
// calls [offer] for every band reading, [second] once a second, [beat] for each reading it used and [simReading] while
// the simulation runs; everything here runs on the main thread, files on [io].

object LiveGuard : OutPart {
    const val PATTERN = "y6.pattern"
    private const val DIR = "guard"
    private const val DAY_MS = 86_400_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io by lazy { Executors.newSingleThreadExecutor() }
    private var app: Context? = null
    private val zone: ZoneId get() = ZoneId.systemDefault()

    // W13
    private val glitches = ArrayList<Glitch>()
    private val filter = GlitchFilter<HeartRate.Reading>({ it.bpm }) { onGlitch(it) }

    // Y6
    @Volatile var simOn = false
        private set
    private var simPattern = SimPattern.REST
    private var simStart = 0L

    // Y4, Y3, W1
    private val tracker = DropoutTracker()
    private val dropouts = ArrayList<Dropout>()
    private var openJudged: Dropout? = null
    private var lastWork = 0L
    private var workBusy = false
    private var today: Heal? = null
    private var session: Heal? = null
    /** 5.2 B6 Y3: the stretches of the recording picked on Record a route, and which one was asked for. */
    private var rec: RecStretches? = null
    private var recAsked: Long? = null
    private var audit: Audit? = null
    private var auditAt = 0L
    private var auditBusy = false
    private var ready = false

    override fun init(app: Context) {
        this.app = app
        simPattern = Out.pref(PATTERN)?.let { p -> SimPattern.entries.firstOrNull { it.name == p } } ?: SimPattern.REST
        io.execute {
            val g = read(app, "glitches.csv", Glitch::parse)
            val d = read(app, "dropouts.csv", Dropout::parse)
            val now0 = System.currentTimeMillis()
            val kept = Glitches.keep(g, now0)
            if (kept.size < g.size) try { file(app, "glitches.csv").zWrite(kept.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
            main.post {
                val now = System.currentTimeMillis()
                val counted = ArrayList(glitches)
                glitches.clear(); glitches.addAll(Glitches.keep((kept + counted).distinctBy { it.t }.sortedBy { it.t }, now))
                dropouts.clear(); dropouts.addAll(Causes.keep(d, now))
                ready = true
                publish()
            }
        }
    }

    // ------------------------------------------------------------ from the engine (main thread)

    /**
     * W13: the band readings to use now (none while a jump waits for the next reading, or two when it is confirmed).
     * C-26: a reading outside 25..240 bpm (0 off the wrist) is no heart reading: dropped first, never a neighbour.
     */
    fun offer(now: Long, r: HeartRate.Reading): List<HeartRate.Reading> =
        if (!HeartRate.plausible(r.bpm)) emptyList() else filter.offer(now, r)

    /** The link fell or came back: the filter forgets its neighbours. */
    fun linkReset() = filter.reset()

    /** Y6: the made-up reading for this second (null when the simulation is off). */
    fun simReading(now: Long): HeartRate.Reading? {
        if (!simOn) return null
        val b = SimHeart.bpm(simPattern, ((now - simStart) / 1000).toInt())
        return HeartRate.Reading(b, true, null, listOf(SimHeart.rrMs(b)))
    }

    /** Y6: Heart now's last-3-minutes line while simulated (0 before the start). */
    fun simLast(now: Long, n: Int): IntArray = SimHeart.last(simPattern, ((now - simStart) / 1000).toInt(), n)

    fun simWords(): String = "Simulated heart rate · ${simPattern.words.lowercase()}"

    /** Y6 stops: switched off, the app left the screen, Delete all data, or the band was let go. */
    fun stopSim() {
        if (!simOn) return
        simOn = false
        publish()
    }

    /** Once a second: a held jump with no next reading is dropped; a dropout opens or closes. [lastBeat] = the newest real beat. */
    fun second(now: Long, wanted: Boolean, linked: Boolean, lastBeat: Long, btOn: Boolean, moving: Boolean) {
        filter.tick(now)
        val before = tracker.open
        tracker.second(now, wanted, linked, lastBeat, btOn, moving)?.let { closed(it) }
        if (tracker.open != before) { openJudged = null; lastWork = 0L; publish() }
    }

    /** A real band reading was used: an open dropout ends. */
    fun beat(now: Long) {
        if (tracker.open == null) return
        tracker.beat(now)?.let { closed(it) }
        openJudged = null
        publish()
    }

    /** The band was let go on purpose (Disconnect). */
    fun letGo(now: Long) {
        if (tracker.open == null) return
        tracker.letGo(now)?.let { closed(it) }
        openJudged = null
        publish()
    }

    private fun closed(d: Dropout) {
        dropouts += d
        lastWork = 0L
        saveDropouts()
    }

    private fun onGlitch(g: Glitch) {
        glitches += g
        val a = app
        if (a != null) io.execute { try { file(a, "glitches.csv").apply { parentFile?.mkdirs() }.zAppend(g.line() + "\n") } catch (_: Exception) {} }
        publish()
    }

    // ------------------------------------------------------------ the part

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Guard) return
        when (val g = c.c) {
            GuardCmd.Cleared -> {
                glitches.clear(); dropouts.clear(); tracker.clear(); filter.reset(); openJudged = null
                simOn = false; today = null; session = null; rec = null; audit = null; auditAt = 0L
                Out.set { it.copy(guard = GuardUi(ready = true, simPattern = simPattern)) }
            }
            is GuardCmd.Sim -> {
                // round 7 C-173: never while a band test runs (it reads only the band's real beats): refused, with the reason
                val no = SimGate.refusal(g.on, Lab.ui.run?.kind?.takeIf { Lab.running })
                if (no != null) app?.let { a -> try { Toast.makeText(a, no, Toast.LENGTH_LONG).show() } catch (_: Exception) {} }
                else if (g.on && !simOn) { simOn = true; simStart = System.currentTimeMillis() } else if (!g.on) simOn = false
                publish()
            }
            is GuardCmd.Pattern -> {
                Out.setPref(PATTERN, g.p.name)
                simPattern = g.p
                if (simOn) simStart = System.currentTimeMillis()
                publish()
            }
            GuardCmd.Audit -> runAudit()
        }
    }

    override fun onSecond(now: Long, s: UiState) {
        // 5.2 B6 Y3: a recording picked on Record a route gets its stretches now, not at the next minute
        val want = s.shownSession.takeIf { !s.recording }
        if (want != recAsked) { recAsked = want; lastWork = 0L }
        if (!ready || workBusy || now - lastWork < 60_000L) return
        lastWork = now
        work(now, s)
    }

    /** Y4 causes from the band's synced record, Y3 stretches: off the main thread, at most once a minute. */
    private fun work(now: Long, s: UiState) {
        val e = Engine.peek() ?: return
        val open = tracker.open
        val toJudge = dropouts.filter { !it.final } + listOfNotNull(open)
        val h = s.history
        val covered = listOfNotNull(h?.newest, h?.hrNewest, h?.stepsNewest).maxOrNull()?.toEpochMilli()
        val todayMin = h?.todayMin
        val heartToday = s.heartToday
        val last = s.sessions.maxByOrNull { it.start }?.takeIf { now - it.end < 7 * DAY_MS && it.end > it.start }
        val pick = recAsked?.let { k -> s.sessions.firstOrNull { it.start == k } }?.takeIf { it.end > it.start }
        workBusy = true
        io.execute {
            val judged = try { toJudge.map { judgeOne(e, it, covered, now, todayMin) } } catch (_: Exception) { toJudge }
            val t = try { heartToday?.let { GapHealer.heal(listOf(it), it.startMs, now, afterFirstLive = true) } } catch (_: Exception) { null }
            val ss = try {
                last?.let { m -> GapHealer.recording(m.start, m.end, zone) { e.heartDays.day(it) } }
            } catch (_: Exception) { null }
            val rs = pick?.let { m ->
                RecStretches(m.start, if (m == last) ss else try { GapHealer.recording(m.start, m.end, zone) { e.heartDays.day(it) } } catch (_: Exception) { null })
            }
            main.post {
                workBusy = false
                var changed = false
                for (j in judged) {
                    if (j.toMs == null) { if (tracker.open?.fromMs == j.fromMs) openJudged = j; continue }
                    val i = dropouts.indexOfFirst { it.fromMs == j.fromMs }
                    if (i >= 0 && dropouts[i] != j) { dropouts[i] = j; changed = true }
                }
                if (changed) saveDropouts()
                today = t; session = ss; rec = rs
                publish()
            }
        }
    }

    private fun judgeOne(e: Engine, d: Dropout, covered: Long?, now: Long, todayMin: Minutes?): Dropout {
        if (covered == null) return Causes.judge(d, emptyList(), null, now)
        val starts = Causes.minuteStarts(d, covered, now)
        if (starts.isEmpty()) return Causes.judge(d, emptyList(), covered, now)
        val z = zone
        val from = Instant.ofEpochMilli(starts.first()).atZone(z).toLocalDate()
        val to = Instant.ofEpochMilli(starts.last()).atZone(z).toLocalDate()
        val mins = HashMap(e.minutesRange(from, to))
        todayMin?.let { mins[it.date] = it }
        val pairs = starts.map { t ->
            val d0 = Instant.ofEpochMilli(t).atZone(z).toLocalDate()
            val m = ((t - d0.atStartOfDay(z).toInstant().toEpochMilli()) / 60_000L).toInt()
            val mm = mins[d0]
            (mm?.hr?.getOrNull(m) ?: 0) to (mm?.steps?.getOrNull(m) ?: 0)
        }
        return Causes.judge(d, pairs, covered, now)
    }

    /** W1: the last 7 days, live seconds against the synced minutes (off the main thread). */
    private fun runAudit() {
        val e = Engine.peek() ?: return
        if (auditBusy) return
        auditBusy = true
        publish()
        val todayMin = e.ui.history?.todayMin
        io.execute {
            val a = try {
                val z = zone
                val today = LocalDate.now(z)
                val from = today.minusDays((AccuracyAudit.DAYS - 1).toLong())
                val mins = HashMap(e.minutesRange(from, today))
                todayMin?.let { mins[it.date] = it }
                AccuracyAudit.audit((0 until AccuracyAudit.DAYS).map { from.plusDays(it.toLong()) }.map { d ->
                    AuditDay(d.atStartOfDay(z).toInstant().toEpochMilli(), e.heartDays.day(d)?.secs, mins[d]?.hr)
                })
            } catch (_: Exception) {
                null
            }
            main.post {
                auditBusy = false
                if (a != null) { audit = a; auditAt = System.currentTimeMillis() }
                publish()
            }
        }
    }

    /** W1 on screen: worked out again when the section opens and the last one is 10 minutes old or more. */
    fun auditIfOld(now: Long) { if (!auditBusy && now - auditAt >= 10 * 60_000L) runAudit() }

    private fun publish() {
        val now = System.currentTimeMillis()
        val d = LocalDate.now(zone)
        val todays = Glitches.today(glitches, d, zone)
        Out.set {
            it.copy(guard = GuardUi(
                ready = ready, sim = simOn, simPattern = simPattern, simSince = if (simOn) simStart else 0L,
                dropsToday = todays.size, lastDrops = todays.take(5), drops7 = Glitches.lastDays(glitches, d, zone),
                audit = audit, auditAt = auditAt, auditBusy = auditBusy, today = today, session = session, rec = rec,
                dropouts = (dropouts + listOfNotNull(openJudged ?: tracker.open)).filter { x -> now - (x.toMs ?: now) <= 7 * DAY_MS }.takeLast(10),
            ))
        }
    }

    private fun saveDropouts() {
        val a = app ?: return
        val lines = Causes.keep(dropouts, System.currentTimeMillis()).joinToString("") { it.line() + "\n" }
        io.execute {
            try {
                val f = file(a, "dropouts.csv")
                f.parentFile?.mkdirs()
                val tmp = File(f.path + ".tmp")
                SafeIo.writeAtomic(f, lines.toByteArray(), tmp)
            } catch (_: Exception) {}
        }
    }

    private fun file(a: Context, name: String) = File(File(a.filesDir, DIR), name)

    private fun <T> read(a: Context, name: String, parse: (String) -> T?): List<T> =
        try { file(a, name).takeIf { it.exists() }?.zLines()?.mapNotNull(parse).orEmpty() } catch (_: Exception) { emptyList() }
}

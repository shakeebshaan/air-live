package app.small.airlive

import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 4.15.2 "Record by itself", the phone side (the rules: AutoRec.kt). Play services' activity changes come in
 * through DoingReceiver (Air Live may be closed: Android 12+ lets an app start a foreground service from an activity
 * transition, and the record service's GPS then needs Location "Allow all the time"); the decision is AutoRecMachine's,
 * the start is the engine's own (Engine.recordByItself), the stop comes from the engine's 1-second tick (this part's
 * onSecond) and the keep rule from Engine.stopRecord. The state is one line in the app's private preferences ("autorec",
 * no backup, never uploaded).
 */
object AutoRec : OutPart {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var app: Context? = null
    @Volatile private var st: AutoRecState? = null
    private var bat: Pair<Int?, Boolean> = null to false
    private var batAt = 0L
    private var play = true
    /** The recording a stop has been posted for (one post per recording). */
    private var stopping: Long? = null
    /** The day the row's "left out today" count was made for (a new count after midnight). */
    private var day: LocalDate? = null
    /** 5.1.2 C: the phone's state and today's health log, read once a minute off the main thread. */
    @Volatile private var facts = RecFacts()
    @Volatile private var log: List<RecEvent> = emptyList()
    @Volatile private var reading = false

    private fun prefs(c: Context) = c.getSharedPreferences("autorec", Context.MODE_PRIVATE)

    private fun state(c: Context): AutoRecState = st ?: AutoRecState.parse(try { prefs(c).getString("st", null) } catch (_: Exception) { null }).also { st = it }

    private fun save(c: Context, n: AutoRecState) {
        if (n == st) return
        st = n
        // commit, not apply: the receiver's process may end right after it
        try { prefs(c).edit().putString("st", n.line()).commit() } catch (_: Exception) {}
        publish(c)
    }

    private fun publish(c: Context) {
        val s = state(c)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        day = today
        val u = AutoRecUi(s.auto, s.held, s.kept.toSet(), AutoRecMachine.leftOn(s, today, zone), bat.first, bat.second, play, facts, log,
            s.restOn(today.toString()), HeatPart.step == HeatStep.STOP)
        Out.set { if (it.autoRec == u) it else it.copy(autoRec = u) }
    }

    /** 5.1.3 review: the phone's heat changed (HeatPart): the block says so at once. */
    fun heatChanged(c: Context) = try { publish(c) } catch (_: Exception) {}

    /** 5.1.3: battery saver on now. */
    fun saver(c: Context): Boolean = try { (c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isPowerSaveMode } catch (_: Exception) { false }

    /**
     * 5.1.3: Auto record rests now (the day trail's automatic starts ask too): the phone hot, or the battery guard for today
     * (under 20 % off the charger or battery saver on sets it, and it holds for the rest of the day). Null = it may start.
     */
    fun resting(c: Context): String? {
        val a = c.applicationContext ?: c
        // 6.0 C-94: a fresh process reads the phone's heat first (it read 0, "cool", until a part started)
        HeatPart.init(a)
        if (HeatPart.step == HeatStep.STOP) return "hot"
        val today = LocalDate.now(ZoneId.systemDefault()).toString()
        val s = state(a)
        s.restOn(today)?.let { return it }
        val b = battery(a)
        val why = BatteryGuard.why(b.first, b.second, saver(a)) ?: return null
        save(a, s.copy(rest = "$today|$why"))
        return why
    }

    /** 6.0 C-95: the battery budget's second step: auto record rests for the rest of today, with [why]. */
    fun restToday(c: Context, why: String) {
        val a = c.applicationContext ?: c
        val today = LocalDate.now(ZoneId.systemDefault()).toString()
        save(a, state(a).copy(rest = "$today|$why"))
    }

    /** The notification and the list: the recording that started at [start] started by itself (running now). */
    fun byItself(start: Long?): Boolean = start != null && st?.auto == start

    fun battery(c: Context): Pair<Int?, Boolean> = try {
        val bm = c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } to bm.isCharging
    } catch (_: Exception) { null to false }

    /** The first permission missing now ([onScreen]: Air Live is open, so "while using the app" location is enough). */
    fun missing(c: Context, onScreen: Boolean): Perm? {
        val all = AutoRecRule.NEEDS.flatMap { it.runtime }.distinct()
        val snap = PermSnapshot(Build.VERSION.SDK_INT, granted = all.filter { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.toSet())
        return AutoRecRule.missing(snap, onScreen)
    }

    /** From [DoingReceiver]: Play services' activity changes (ENTER), Air Live open or closed. */
    fun onMarks(c: Context, marks: List<DoingMark>) {
        val a = c.applicationContext ?: c
        Out.ensure(a)
        val e = Engine.peek()
        bat = battery(a)
        val env = AutoRecEnv(
            System.currentTimeMillis(), AutoRecRule.on(Out.state), Demo.active, e?.ui?.recording == true,
            missing(a, e?.isVisible() == true), bat.first, bat.second,
            saver(a), LocalDate.now(ZoneId.systemDefault()).toString(), HeatPart.step == HeatStep.STOP,
        )
        var s = state(a)
        var go: Doing? = null
        for (m in marks.sortedBy { it.t }) {
            val step = AutoRecMachine.mark(s, m, env)
            s = step.st
            // a later still or vehicle in the same batch cancels an earlier move
            if (step.start != null) go = step.start else if (!AutoRecRule.moving(m.what)) go = null
        }
        save(a, s)
        if (go != null) start(a, go)
    }

    private fun start(a: Context, mode: Doing) {
        val e = Engine.get(a)
        if (!e.recordByItself()) return
        stopping = null
        save(a, state(a).copy(auto = e.ui.trackStart, mode = mode))
    }

    /**
     * Engine.stopRecord / closeStopped: the recording that started at [start] ended ([cut] != null: stopped by itself or
     * cut off by Android), its last point at [lastT], [metres] long in [movingS] seconds of moving (null = all of it).
     * False = it started by itself and fails D9's rule: the engine deletes it.
     */
    fun keep(c: Context, start: Long, cut: Long?, lastT: Long?, metres: Double, movingS: Long? = null): Boolean {
        val s = state(c)
        if (s.auto != start) return true
        val secs = ((lastT ?: start) - start).coerceAtLeast(0L) / 1000
        val (n, keep) = AutoRecMachine.stopped(s, start, cut, secs, metres, System.currentTimeMillis(), movingS ?: secs)
        save(c, n)
        return keep
    }

    // ---------------------------------------------------------------- the part

    override fun init(app: Context) {
        this.app = app
        play = Doings.playServices(app)
        bat = battery(app)
        publish(app)
        readLog(app)
    }

    /** 5.1.2 C: the state (logged on change) and today's log, off the main thread; then the block shows them. */
    private fun readLog(c: Context) {
        if (reading) return
        reading = true
        Thread {
            try {
                RecCheckJob.schedule(c)
                val f = RecCheck.state(c)
                val l = RecLogUi.today(c)
                if (f != facts || l != log) { facts = f; log = l; main.post { publish(c) } }
            } catch (_: Exception) {
            } finally { reading = false }
        }.apply { name = "airlive-reclog" }.start()
    }

    override fun onSecond(now: Long, s: UiState) {
        val c = app ?: return
        if (now - batAt >= 60_000L) {
            batAt = now
            val b = battery(c)
            if (b != bat) { bat = b; publish(c) }
            // after midnight "left out today" starts again
            else if (day != null && day != LocalDate.now(ZoneId.systemDefault())) publish(c)
            // 5.1.3: the block's log only while Air Live is on screen (it read the whole health log each minute all walk long)
            if (Engine.peek()?.isVisible() == true) readLog(c)
        }
        val cur = state(c)
        val a = cur.auto ?: return
        // not running: Android stopped it, and the engine's start-up closes it with the keep rule (closeStopped)
        if (!s.recording) return
        if (s.trackStart != a) {
            // another recording runs: the one that started by itself is long gone
            save(c, cur.copy(auto = null, mode = null))
            return
        }
        val o = s.out
        val paused = if (AutoPauseRule.on(o)) o.outing.pausedFrom else null
        // a ride Play services calls "in a vehicle" (or still at a long red light) goes on while the GPS still moves
        val moved = cur.stillSince?.let { AutoRecMachine.gpsMovedAt(s.track, it) }
        val cut = AutoRecMachine.stopAt(cur, now, true, a, paused, moved) ?: return
        if (stopping == a) return
        stopping = a
        // after this tick (a stop inside the tick would have it post itself again after quiet() took it off)
        main.post {
            val e = Engine.peek()
            if (e != null && e.ui.recording && e.ui.trackStart == a) {
                // round 6 C-131: the recording owns the walk (C-103), so its still stop brings the arrival nudges the trail's did
                val fix = e.ui.track.lastOrNull()
                e.stopRecord(cut)
                if (fix != null && Arrival.trailOn(Trails.cfg(c), System.currentTimeMillis())) try { Trails.arrivedAt(c, fix.lat, fix.lon, fix.t) } catch (_: Exception) {}
            }
        }
    }

    override fun cmd(c: OutCmd) {
        val a = app ?: return
        when {
            c is OutCmd.Pref && c.key == AutoRecRule.KEY && c.value == "0" -> save(a, AutoRecMachine.off(state(a)))
            // Delete all: the list marks and the left-out count go with the recordings
            c is OutCmd.Outing && c.c == OutingCmd.Cleared -> save(a, state(a).copy(kept = emptyList(), left = emptyList()))
            // 5.1.2 C: a fix from the AUTO RECORD block or "Why didn't it record?" (system pages; Setup's own steps go there)
            c is OutCmd.RecFixOpen -> { RecFixes.open(a, c.f); batAt = 0L }
        }
    }
}

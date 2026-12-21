package app.small.airlive

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/*
 * Air Live 5.1.3, the phone side of Heat.kt: Android's thermal status (a listener from the first part start in the process),
 * the hourly budget check (the record service and the trail every 10 minutes, the 15-minute check), and what a change does:
 * GPS is asked again in its new mode, motion stops while the phone is warm, and severe heat stops what runs by itself.
 */
object HeatPart : OutPart {
    private const val PREFS = "heat"
    private const val CHECK_MS = 10 * 60_000L
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @SuppressLint("StaticFieldLeak") private var app: Context? = null
    @Volatile var status = 0
        private set
    @Volatile var stepped = false
        private set
    /** The last hour checked (for the page and the notification). */
    @Volatile var lastHour: PwrHour? = null
        private set
    @Volatile private var checkedAt = 0L
    @Volatile private var checking = false
    /** 6.0 C-95: the day the budget's second step last rested auto record (once a day). */
    @Volatile private var restedDay: String? = null
    /** Round 5 C-104: when the step-down came (epoch ms; 0 = not stepped): the second step judges only the time since. */
    @Volatile private var steppedAt = 0L
    private var listener: Any? = null

    val step: HeatStep get() = HeatRule.of(status)

    @Synchronized // 5.1.3 review: the 15-minute check's thread and the parts' start on the main thread can meet here
    override fun init(app: Context) {
        // once per process (the 15-minute check may come first, then the parts start)
        if (this.app != null) return
        this.app = app
        stepped = try { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("stepped", false) } catch (_: Exception) { false }
        // round 5 C-104: a step-down kept from before this field (no time) is judged from now on. Round 6 C-148: that time is
        // written back, so the next process keeps it (it was re-seeded to "now" in every process and never judged)
        val saved = try { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("steppedAt", 0L) } catch (_: Exception) { 0L }
        val (at, write) = HeatRule.steppedSeed(stepped, saved, System.currentTimeMillis())
        steppedAt = at
        if (write) try { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("steppedAt", at).apply() } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= 29) try {
            val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
            status = pm.currentThermalStatus
            val l = PowerManager.OnThermalStatusChangedListener { st -> changed(app, st) }
            pm.addThermalStatusListener(ContextCompat.getMainExecutor(app), l)
            listener = l
        } catch (_: Exception) {}
        logParts(app, HeatStep.OK, step)
        val warm = step != HeatStep.OK
        main.post { Lite.hot = warm }
        if (stepped) Pwr.set(app, PwrPart.GUARD_BUDGET, true)
        // 6.0 C-94: the step in force now applies at once (a process started on a hot phone stops what runs by itself)
        val st = step
        if (st == HeatStep.STOP) main.post { stopByItself(app) }
        if (st != HeatStep.OK || stepped) reask(app)
    }

    /** Android's thermal status changed (main thread). */
    private fun changed(a: Context, st: Int) {
        val old = step
        status = st
        val now = step
        if (now == old) return
        logParts(a, old, now)
        Lite.hot = now != HeatStep.OK
        RecLogFile.add(a, RecEv.STATE, "heat:${HeatRule.words(st)}")
        if (now == HeatStep.STOP) stopByItself(a)
        reask(a)
        // round 5 C-124: cooled from a heat stop while still on the move: the day's trail comes back
        if (old == HeatStep.STOP) main.post { try { Trails.resume(a, "cool") } catch (_: Exception) {} }
    }

    private fun logParts(a: Context, old: HeatStep, now: HeatStep) {
        if ((old == HeatStep.LOWER) != (now == HeatStep.LOWER)) Pwr.set(a, PwrPart.GUARD_WARM, now == HeatStep.LOWER)
        if ((old == HeatStep.STOP) != (now == HeatStep.STOP)) Pwr.set(a, PwrPart.GUARD_HOT, now == HeatStep.STOP)
    }

    /** GPS in its new mode: the engine's (a recording, the map) and the trail's. */
    private fun reask(a: Context) {
        main.post {
            Engine.peek()?.relocate()
            TrailService.relisten(a)
            Out.set { it.copy(heat = HeatUi(status, stepped, lastHour)) }
            AutoRec.heatChanged(a) // the AUTO RECORD block's "paused while hot" now, not at its next change
        }
    }

    /** Severe heat: the day trail and a recording that started by itself stop (what was recorded is kept), and a note says why. */
    private fun stopByItself(a: Context, budget: Boolean = false) {
        val trail = TrailService.running
        if (trail) TrailService.stopHot(a)
        val e = Engine.peek()
        val rec = e != null && e.ui.recording && AutoRec.byItself(e.ui.trackStart)
        if (rec) e!!.stopRecord(System.currentTimeMillis())
        if (trail || rec) note(a, trail, rec, budget)
    }

    @SuppressLint("MissingPermission") // skipped when notifications are not allowed
    private fun note(a: Context, trail: Boolean, rec: Boolean, budget: Boolean = false) {
        val nm = NotificationManagerCompat.from(a)
        if (!nm.areNotificationsEnabled()) return
        try {
            nm.createNotificationChannel(
                NotificationChannelCompat.Builder(TrailService.CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName("Day's trail").setDescription("Shown while GPS records the day's trail (only while you move)").setShowBadge(false).build(),
            )
            val (title, text) = if (!budget) HeatRule.stopNote(trail, rec)
            else "Air Live stopped to save battery" to "An hour went over 1 % of your battery even after GPS slowed down, so what started by itself stopped (what it recorded is kept). Auto record rests for the rest of today."
            val n = NotificationCompat.Builder(a, TrailService.CHANNEL).setSmallIcon(R.drawable.ic_rec).setColor(0xFFAC101C.toInt())
                .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true).setSilent(true).build()
            nm.notify(NOTE_ID, n)
        } catch (_: Exception) {}
    }

    const val NOTE_ID = 3513

    /**
     * The hourly budget (blocking; off the main thread): the last hour of Air Live with the screen off against 1 % of the
     * battery; an hour over steps Air Live down until an hour is back under 0.7 %. At most every 10 minutes unless [force].
     */
    fun check(c: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - checkedAt < CHECK_MS) return
        checkedAt = now
        val a = c.applicationContext ?: c
        // a job's process may not have started the parts: the step-down kept and the thermal status first
        if (app == null) init(a)
        val ev = try { Pwr.load(a) } catch (_: Exception) { return }
        val cap = PowerBudget.capacity(ev)
        val h = PowerBudget.span(ev, now - PowerBudget.HOUR_MS, now, cap)
        lastHour = h
        // 6.0 C-95: still over after the step-down: auto record rests for today and what started by itself stops.
        // Round 5 C-104: judged only on the time since the step-down (at least 30 minutes of it), never on the hour that
        // caused it, so slowing GPS gets its chance first
        val day = java.time.LocalDate.now().toString()
        val since = if (stepped && steppedAt > 0) PowerBudget.span(ev, maxOf(steppedAt, now - PowerBudget.HOUR_MS), now, cap) else null
        if (PowerBudget.restDay(stepped, since) && restedDay != day) {
            restedDay = day
            RecLogFile.add(a, RecEv.STATE, "budget:rest:${Fmt.num(h.pct, 1)}")
            AutoRec.restToday(a, PowerBudget.REST_WHY)
            main.post { stopByItself(a, budget = true) }
        }
        val n = PowerBudget.stepped(stepped, h)
        if (n != stepped) {
            stepped = n
            steppedAt = if (n) now else 0L
            try { a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("stepped", n).putLong("steppedAt", steppedAt).apply() } catch (_: Exception) {}
            Pwr.set(a, PwrPart.GUARD_BUDGET, n)
            RecLogFile.add(a, RecEv.STATE, if (n) "budget:over:${Fmt.num(h.pct, 1)}" else "budget:under:${Fmt.num(h.pct, 1)}")
            reask(a)
        } else main.post { Out.set { it.copy(heat = HeatUi(status, stepped, lastHour)) } }
    }

    /** The same check from the main thread (off it, once at a time). */
    fun checkSoon(c: Context) {
        if (checking || System.currentTimeMillis() - checkedAt < CHECK_MS) return
        checking = true
        Thread { try { check(c) } catch (_: Exception) {} finally { checking = false } }.apply { name = "airlive-budget" }.start()
    }

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        // while something runs with the screen off (a recording, a test, a hold); the 15-minute check covers the rest
        if (s.recording || Lab.keepAlive || Out.keepAlive) checkSoon(a)
    }

    /** For the AUTO RECORD block and Record by itself: why it rests now for heat (null = not hot). */
    fun heatWhy(): String? = if (step == HeatStep.STOP) "the phone is hot" else null
}


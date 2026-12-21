package app.small.airlive

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import java.util.concurrent.atomic.AtomicLong
import androidx.core.content.ContextCompat
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 5.1.2 part 2, the power log's phone side (the rules: Power.kt). Each call appends one short line to a file in the
 * app's private folder ("powerlog.csv", 14 days, no place in it). Nothing here keeps a timer, a listener or a wake lock of
 * its own: the battery is read (a few binder calls) at each part's start and stop, and once more 30 s later by a Handler
 * post, or by the next log call that comes 20 s to just under 2 min after (a Handler counts only awake time, so with the
 * screen off it often comes late); counted things are added up in memory and written at most every 15 minutes; the
 * 15-minute check (RecCheckJob) adds a plain reading.
 */
@SuppressLint("StaticFieldLeak")
object Pwr {
    private const val FILE = "powerlog.csv"
    private const val CPU_EVERY_MS = 5 * 60_000L
    private const val COUNT_EVERY_MS = 15 * 60_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var app: Context? = null
    @Volatile private var cpuAt = 0L
    @Volatile private var countsAt = 0L
    private val counts = HashMap<String, Long>()
    private var prunedDay: LocalDate? = null

    /** A follow-up reading still to take: the part, on (1) or off (2), when it changed (elapsedRealtime, counts sleep too). */
    private class Due(val part: String, val kind: Long, val at: Long)
    private val due = ArrayList<Due>()

    fun file(c: Context) = File(c.filesDir, FILE)

    private fun now() = System.currentTimeMillis()

    /** The application context; the first call in a process writes the process line and listens for the screen. */
    private fun ctx(c: Context): Context {
        app?.let { return it }
        val a = c.applicationContext ?: c
        synchronized(this) {
            app?.let { return it }
            app = a
            write(a, PwrEvent(now(), PwrEv.PROC, r = read(a)))
            cpu(a, force = true)
            try {
                val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
                // system broadcasts reach a not-exported receiver; it lives as long as the process
                ContextCompat.registerReceiver(a, screen, f, ContextCompat.RECEIVER_NOT_EXPORTED)
            } catch (_: Exception) {}
        }
        return a
    }

    /** The battery now: current, charge counter, level, plugged in, screen on (null = nothing could be read). */
    fun read(c: Context): PwrRead? = try {
        val bm = c.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val cur = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Int.MIN_VALUE && it != 0 }?.toLong()
        val uah = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it > 0 }?.toLong()
        val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        val plugged = (c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val on = (c.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true
        PwrRead(cur, uah, pct, plugged, on)
    } catch (_: Exception) { null }

    /** Starts the log in this process (the process line, the screen receiver). */
    fun touch(c: Context) { try { ctx(c) } catch (_: Exception) {} }

    /** A part switched on (call it just before the part starts). */
    fun on(c: Context, part: String) = change(c, PwrEv.ON, part)

    /** A part switched off (call it just before the part stops). */
    fun off(c: Context, part: String) = change(c, PwrEv.OFF, part)

    /** [on] or [off] as [isOn] says. */
    fun set(c: Context, part: String, isOn: Boolean) = change(c, if (isOn) PwrEv.ON else PwrEv.OFF, part)

    private fun change(c: Context, ev: PwrEv, part: String) {
        try {
            val a = ctx(c)
            follow(a) // before this change moves the current
            val r = read(a)
            write(a, PwrEvent(now(), ev, part, r = r))
            cpu(a)
            // the follow-up reading measures the part's step: only on battery with the screen off
            if (r != null && r.cur != null && !r.plugged && !r.screen) {
                synchronized(due) { due += Due(part, if (ev == PwrEv.ON) 1L else 2L, SystemClock.elapsedRealtime()) }
                main.postDelayed({ follow(a) }, PowerMath.FOLLOW_MS)
            }
        } catch (_: Exception) {}
    }

    /** Takes the follow-up readings now due (20 s to just under 2 min after their change; older ones are dropped). */
    private fun follow(a: Context) {
        val t = SystemClock.elapsedRealtime()
        val take = synchronized(due) {
            if (due.isEmpty()) return
            val l = due.filter { PowerMath.followDue(t - it.at) != null }
            if (l.isEmpty()) return
            due.removeAll(l.toSet())
            l.filter { PowerMath.followDue(t - it.at) == true }
        }
        if (take.isEmpty()) return
        val r = read(a) ?: return
        val w = now()
        for (d in take) write(a, PwrEvent(w, PwrEv.READ, d.part, d.kind, r = r))
    }

    /** A job, receiver or one-off call ran [ms]. */
    fun ran(c: Context, part: String, ms: Long) {
        try {
            val a = ctx(c)
            follow(a)
            write(a, PwrEvent(now(), PwrEv.RUN, part, ms.coerceAtLeast(0)))
            cpu(a)
        } catch (_: Exception) {}
    }

    /** [n] more of a counted thing (GPS fixes, band packets, Wi-Fi scans asked); written at most every 15 minutes. */
    fun count(c: Context, part: String, n: Long = 1) {
        val a = try { ctx(c) } catch (_: Exception) { return }
        follow(a)
        synchronized(counts) { counts[part] = (counts[part] ?: 0L) + n }
        if (now() - countsAt >= COUNT_EVERY_MS) flush(a)
    }

    /** Writes the counts so far. */
    fun flush(c: Context) {
        val a = try { ctx(c) } catch (_: Exception) { return }
        val t = now()
        countsAt = t
        val l = synchronized(counts) { counts.entries.map { it.key to it.value }.also { counts.clear() } }
        for ((k, n) in l) if (n > 0) write(a, PwrEvent(t, PwrEv.COUNT, k, n))
    }

    /** The 15-minute check: one plain reading, CPU and network, the counts, and once a day the 14 days kept. */
    fun job(c: Context) {
        try {
            val a = ctx(c)
            follow(a)
            write(a, PwrEvent(now(), PwrEv.READ, "job", 0, r = read(a)))
            cpu(a, force = true)
            flush(a)
            prune(a)
        } catch (_: Exception) {}
    }

    /** The phone restarted: everything that was on ended. */
    fun boot(c: Context) { try { val a = ctx(c); write(a, PwrEvent(now(), PwrEv.BOOT, r = read(a))) } catch (_: Exception) {} }

    /** Frames drawn while Air Live was on screen, and their time together (µs). */
    fun frames(c: Context, n: Long, us: Long) { if (n > 0) try { write(ctx(c), PwrEvent(now(), PwrEv.FRAMES, "", n, us)) } catch (_: Exception) {} }

    /** [ms] on one screen of the app. */
    fun page(c: Context, name: String, ms: Long) { if (ms >= 1_000 && name.isNotEmpty()) try { write(ctx(c), PwrEvent(now(), PwrEv.PAGE, name, ms)) } catch (_: Exception) {} }

    private fun cpu(a: Context, force: Boolean = false) {
        val t = now()
        if (!force && t - cpuAt < CPU_EVERY_MS) return
        cpuAt = t
        val ms = try { Process.getElapsedCpuTime() } catch (_: Exception) { return }
        val uid = Process.myUid()
        val net = try {
            val rx = TrafficStats.getUidRxBytes(uid); val tx = TrafficStats.getUidTxBytes(uid)
            if (rx < 0 || tx < 0) 0L else rx + tx
        } catch (_: Exception) { 0L }
        write(a, PwrEvent(t, PwrEv.CPU, "", ms, net, read(a)))
    }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val a = app ?: return
            val on = i.action == Intent.ACTION_SCREEN_ON
            follow(a)
            write(a, PwrEvent(now(), PwrEv.SCREEN, "", if (on) 1 else 0, r = read(a)))
            cpu(a, force = true)
            flush(a)
            // round 4 C-100: holds that follow the screen (the floating heart) are worked out again at each change
            try { Out.recheck() } catch (_: Exception) {}
        }
    }

    @Synchronized private fun write(a: Context, e: PwrEvent) {
        try { file(a).zAppend(e.line() + "\n") } catch (_: Exception) {}
    }

    /** The log (read under the lock, parsed outside it, so the log calls wait only for the file read). */
    fun load(c: Context): List<PwrEvent> = lines(c).mapNotNull(PwrEvent::parse)

    @Synchronized private fun lines(c: Context): List<String> = try {
        file(c).takeIf { it.exists() }?.zLines().orEmpty()
    } catch (_: Exception) { emptyList() }

    @Synchronized private fun prune(a: Context) {
        val today = LocalDate.now()
        if (prunedDay == today) return
        prunedDay = today
        try {
            val all = load(a)
            val kept = PowerMath.prune(all, now())
            if (kept.size < all.size) file(a).zWrite(kept.joinToString("") { it.line() + "\n" })
        } catch (_: Exception) {}
    }
}

/**
 * The Battery use page's part: the report when Air Live comes on screen and every 5 minutes while it stays there (the page
 * asks for a fresh one when it opens), the typed figure, the Share. Nothing is read while Air Live is not on screen.
 */
object PowerPart : OutPart {
    private const val PREFS = "power"
    private val main by lazy { Handler(Looper.getMainLooper()) }
    @SuppressLint("StaticFieldLeak") private var app: Context? = null
    @Volatile private var busy = false
    private var at = 0L

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun init(app: Context) {
        this.app = app
        Pwr.touch(app)
    }

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        if (now - at < REFRESH_MS || Engine.peek()?.isVisible() != true) return
        refresh(a)
    }

    private const val REFRESH_MS = 5 * 60_000L

    private fun refresh(a: Context) {
        if (busy) return
        busy = true
        at = System.currentTimeMillis()
        Thread {
            try {
                val ev = Pwr.load(a)
                val now = System.currentTimeMillis()
                val r = PowerMath.report(ev, now)
                // 5.1.3: each hour of the last 24 against the 1 % budget (Heat.kt)
                val cap = PowerBudget.capacity(ev)
                val hours = PowerBudget.hours(ev, now - PowerMath.DAY_MS, now, cap, java.time.ZoneId.systemDefault())
                val p = prefs(a)
                val android = p.getInt("android", -1).takeIf { it > 0 }
                val androidAt = p.getLong("androidAt", 0L).takeIf { it > 0 }
                main.post { Out.set { it.copy(power = PwrUi(r, android, androidAt, hours, cap)) } }
            } catch (_: Exception) {
            } finally { busy = false }
        }.apply { name = "airlive-power" }.start()
    }

    override fun cmd(c: OutCmd) {
        val a = app ?: return
        when (c) {
            is OutCmd.PowerAndroid -> {
                val e = prefs(a).edit()
                if (c.mah == null) e.remove("android").remove("androidAt") else e.putInt("android", c.mah).putLong("androidAt", System.currentTimeMillis())
                e.apply()
                Out.set { it.copy(power = it.power.copy(android = c.mah, androidAt = if (c.mah == null) null else System.currentTimeMillis())) }
            }
            OutCmd.PowerShare -> share(a)
            OutCmd.PowerRefresh -> refresh(a)
            else -> {}
        }
    }

    /** Android's share sheet: the page as text, and the hourly table plus the raw log as a CSV. */
    private fun share(a: Context) {
        Thread {
            try {
                Pwr.flush(a)
                val now = System.currentTimeMillis()
                val ev = Pwr.load(a)
                val zone = ZoneId.systemDefault()
                val r = PowerMath.report(ev, now)
                val phone = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, Air Live ${BuildConfig.VERSION_NAME}"
                val text = PwrWords.text(r, prefs(a).getInt("android", -1).takeIf { it > 0 }, phone, zone)
                // only this page's own file is replaced (the folder holds other shares too)
                val f = File(AppFiles.share(a), "air-live-battery-use.csv").also { it.writeText(PwrWords.csv(ev, now - PowerMath.KEEP_MS, now, zone)) }
                val uri = AppFiles.uri(a, f)
                val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_TEXT, text)
                    .putExtra(Intent.EXTRA_SUBJECT, "Air Live battery use").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                main.post { Engine.peek()?.hostOpen(Intent.createChooser(send, "Share battery use")) }
            } catch (_: Exception) {}
        }.apply { name = "airlive-power-share" }.start()
    }
}

/** A sensor reading's own time (boot-based nanoseconds) as wall-clock ms: batched readings arrive late. */
object SensorTime {
    fun wall(ts: Long): Long = wall(ts, System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos())
    fun wall(ts: Long, nowMs: Long, nowNanos: Long): Long = if (ts <= 0 || ts > nowNanos) nowMs else nowMs - (nowNanos - ts) / 1_000_000
}

/** 5.1.2 part 2: frames drawn while Air Live is on screen and the time on each of its screens (written when it leaves). */
class PwrFrames {
    private var listener: Window.OnFrameMetricsAvailableListener? = null
    private var thread: android.os.HandlerThread? = null
    private val n = AtomicLong()
    private val us = AtomicLong()
    private var page = ""
    private var pageAt = 0L

    fun start(w: Window) {
        pageAt = SystemClock.elapsedRealtime()
        if (listener != null) return
        val th = android.os.HandlerThread("airlive-frames").apply { start() }
        val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            n.incrementAndGet()
            us.addAndGet(m.getMetric(FrameMetrics.TOTAL_DURATION) / 1000)
        }
        try { w.addOnFrameMetricsAvailableListener(l, Handler(th.looper)); listener = l; thread = th } catch (_: Exception) { th.quitSafely() }
    }

    fun stop(c: Context, w: Window) {
        listener?.let { try { w.removeOnFrameMetricsAvailableListener(it) } catch (_: Exception) {} }
        listener = null
        thread?.quitSafely()
        thread = null
        Pwr.frames(c, n.getAndSet(0), us.getAndSet(0))
        pageEnd(c)
    }

    fun page(c: Context, name: String) {
        if (name == page) return
        pageEnd(c)
        page = name
    }

    private fun pageEnd(c: Context) {
        val now = SystemClock.elapsedRealtime()
        if (pageAt > 0 && page.isNotEmpty()) Pwr.page(c, page, now - pageAt)
        pageAt = now
    }
}

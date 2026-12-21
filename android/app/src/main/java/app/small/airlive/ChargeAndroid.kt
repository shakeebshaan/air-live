package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/*
 * Air Live 4.14 fork D, W3's Android side: the battery log (filesDir/charge/battery.csv), the recordings' battery column,
 * 4 weeks of steps, sleep and workouts by hour from the app's own history, the plan worked out on one background thread,
 * and the reminder (an inexact alarm through DailyReceiver, one notification on the Smart reminders channel, once a day).
 */
object ChargeDroid {
    /** DailyReceiver's action for the reminder. */
    const val REMIND = "app.small.airlive.d45.charge.REMIND"
    private const val RC_ALARM = 41_431
    private const val RC_OPEN = 41_432
    private const val ID_NOTE = 41_433

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "charge").apply { isDaemon = true } }
    @Volatile private var app: Context? = null
    @Volatile private var working = false
    /** A recording's readings by file name and size (a recording does not change once it is closed). */
    private val csvCache = HashMap<String, Pair<Long, List<BattRead>>>()

    private fun dir(c: Context) = File(c.filesDir, "charge")
    private fun logFile(c: Context) = File(dir(c), "battery.csv")
    private fun remindFile(c: Context) = File(dir(c), "remind.txt")

    fun init(a: Context) {
        app = a
        io.execute {
            try { if (ChargePart.last == null) ChargePart.last = readLog(a).lastOrNull() } catch (_: Exception) {}
        }
    }

    fun append(r: BattRead) {
        val a = app ?: return
        io.execute {
            try {
                val f = logFile(a)
                f.parentFile?.mkdirs()
                f.zAppend(ChargeLog.line(r))
            } catch (_: Exception) {}
        }
    }

    private fun readLog(a: Context): List<BattRead> = try { logFile(a).takeIf { it.exists() }?.zText()?.let { ChargeLog.parse(it) } } catch (_: Exception) { null }.orEmpty()

    /** The band_battery_pct column of the recordings changed since [from] (the CSV logs the record button writes). */
    private fun recordings(a: Context, fromMs: Long): List<BattRead> {
        val d = AppFiles.rec(a) // C-7
        val files = d.listFiles { f -> f.name.startsWith("airlive-") && f.name.endsWith(".csv") && f.lastModified() >= fromMs }.orEmpty()
        val out = ArrayList<BattRead>()
        for (f in files) {
            val len = f.length()
            val hit = synchronized(csvCache) { csvCache[f.name]?.takeIf { it.first == len }?.second }
            val rs = hit ?: try { ChargeLog.fromCsv(f.zLines().asSequence()) } catch (_: Exception) { emptyList() }
            if (hit == null) synchronized(csvCache) { csvCache[f.name] = len to rs }
            out += rs
        }
        return out
    }

    /** Works the plan out on the background thread and shows it (and moves the reminder to the new window). */
    fun plan(s: UiState) {
        val a = app ?: return
        if (working) return
        working = true
        Out.set { it.copy(charge = it.charge.copy(working = true)) }
        io.execute {
            try {
                val zone = ZoneId.systemDefault()
                val now = System.currentTimeMillis()
                val today = LocalDate.now(zone)
                val from = today.minusDays(ChargeMath.SPAN_DAYS.toLong())
                val to = today.minusDays(1)
                val eng = Engine.peek()
                val mins = try { eng?.minutesRange(from, to) } catch (_: Exception) { null }.orEmpty()
                val recs = try { eng?.dayRecs() } catch (_: Exception) { null }.orEmpty().filter { !it.date.isBefore(from) && !it.date.isAfter(today) }
                val sleeps = (recs.flatMap { listOfNotNull(it.night) + it.naps } + s.history?.sleeps.orEmpty())
                    .map { it.start.toEpochMilli() to it.end.toEpochMilli() }.distinct()
                val works = ArrayList<Pair<Long, Long>>()
                val lanes = LaneStore(File(a.filesDir, "history/lanes"))
                var d = from
                while (!d.isAfter(to)) { try { lanes.get(d)?.workouts?.forEach { works += it.first to it.second } } catch (_: Exception) {}; d = d.plusDays(1) }
                s.history?.workouts?.forEach { works += it.start.toEpochMilli() to it.end.toEpochMilli() }
                s.sessions.forEach { works += it.start to it.end }
                // a day counts with the band's steps and its night (the night ending that morning) recorded
                val nights = recs.filter { it.night != null }.map { it.date }.toSet()
                val days = mins.filter { (day, m) -> day in nights && m.steps.any { it > 0 } }.toSortedMap()
                    .map { (day, m) -> ChargeMath.hoursOf(day, zone, m.steps, sleeps, works) }
                val reads = (readLog(a) + recordings(a, from.atStartOfDay(zone).toInstant().toEpochMilli()))
                    .filter { it.t >= from.atStartOfDay(zone).toInstant().toEpochMilli() }.sortedBy { it.t }.distinctBy { it.t }
                val plan = ChargeMath.plan(reads, days)
                saveWindows(a, plan)
                Out.set { it.copy(charge = it.charge.copy(plan = plan, at = now, working = false)) }
                armNow(a)
            } catch (_: Exception) {
                Out.set { it.copy(charge = it.charge.copy(working = false)) }
            } finally {
                working = false
            }
        }
    }

    // ------------------------------------------------------------ the reminder

    private data class Kept(val weekday: Pair<Int, Int>?, val weekend: Pair<Int, Int>?, val sent: LocalDate?)

    private fun readRemind(a: Context): Kept {
        val m = try { remindFile(a).takeIf { it.exists() }?.zLines().orEmpty() } catch (_: Exception) { emptyList() }
            .mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        return Kept(ChargeRemind.parseSpan(m["wd"]), ChargeRemind.parseSpan(m["we"]), m["sent"]?.let { try { LocalDate.parse(it) } catch (_: Exception) { null } })
    }

    private fun writeRemind(a: Context, wd: String, we: String, sent: LocalDate?) {
        try {
            val f = remindFile(a)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, ("wd=$wd\nwe=$we\n" + (sent?.let { "sent=$it\n" } ?: "")).toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    private fun saveWindows(a: Context, p: ChargePlan) {
        val k = readRemind(a)
        writeRemind(a, ChargeRemind.spanLine(p.weekday), ChargeRemind.spanLine(p.weekend), k.sent)
    }

    private fun bcast(a: Context): PendingIntent =
        PendingIntent.getBroadcast(a, RC_ALARM, Daily.intent(a, REMIND), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The switch changed: set or cancel the reminder. */
    fun arm() { app?.let { a -> io.execute { armNow(a) } } }

    /** The next window start while the reminder is on (inexact: Android may move it by a few minutes); cancelled when off. */
    private fun armNow(a: Context) {
        val am = a.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = bcast(a)
        try {
            val p = a.getSharedPreferences(DoorsDroid.PREFS, Context.MODE_PRIVATE)
            if (p.getString(ChargeKeys.REMIND, null) != "1") { am.cancel(pi); return }
            val k = readRemind(a)
            val t = ChargeRemind.next(System.currentTimeMillis(), ZoneId.systemDefault(), k.weekday, k.weekend, k.sent)
            if (t == null) am.cancel(pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        } catch (_: Exception) {}
    }

    fun alarm(a: Context, i: Intent): Boolean {
        if (i.action != REMIND) return false
        app = app ?: a
        io.execute { fire(a) }
        return true
    }

    private fun fire(a: Context) {
        try {
            val zone = ZoneId.systemDefault()
            val now = System.currentTimeMillis()
            val k = readRemind(a)
            val on = a.getSharedPreferences(DoorsDroid.PREFS, Context.MODE_PRIVATE).getString(ChargeKeys.REMIND, null) == "1"
            if (on && ChargeRemind.due(now, zone, k.weekday, k.weekend, k.sent)) {
                val today = LocalDate.now(zone)
                val weekend = ChargeRemind.weekendDay(today)
                val w = (if (weekend) k.weekend else k.weekday)
                if (w != null && post(a, "Charge the band now", "Your quiet waking time: ${Fmt.clock(w.first)} to ${Fmt.clock(w.second)} on ${if (weekend) "weekends" else "weekdays"}.")) {
                    writeRemind(a, k.weekday?.let { "${it.first}-${it.second}" }.orEmpty(), k.weekend?.let { "${it.first}-${it.second}" }.orEmpty(), today)
                }
            }
        } catch (_: Exception) {}
        armNow(a)
    }

    private fun canPost(a: Context) = NotificationManagerCompat.from(a).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /** One notification on the app's Smart reminders channel (held like the others while One notification a day is on). */
    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(a: Context, title: String, text: String): Boolean {
        if (!canPost(a) || OneADay.held(a, PingDroid.CH_REMIND)) return false
        PingDroid.channels(a)
        val open = Intent(a, MainActivity::class.java).setAction(OutActions.SCREEN).setData(Uri.parse(SurfOpen.screenUri(0, X414.ROUTE + "charge")))
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(a, RC_OPEN, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(a, PingDroid.CH_REMIND).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(pi).setAutoCancel(true).build()
        return try { NotificationManagerCompat.from(a).notify(ID_NOTE, n); true } catch (_: SecurityException) { false }
    }
}

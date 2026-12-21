package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaMetadata
import android.media.MediaRecorder
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.CalendarContract
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 3.2 "What your phone knows" (E1-E18): phone use and surroundings set against the band's heart rate and
 * sleep. Counts and times only: never a notification's text, a caller's number or any sound; app names and meeting
 * titles stay on the phone. Each source needs its own Android access, asked on its card at first use.
 */

// ---------------------------------------------------------------- the logs (app-private files, one line per event)

object PhoneLog {
    fun file(ctx: Context, name: String) = File(ctx.filesDir, "phone").apply { mkdirs() }.let { File(it, "$name.csv") }

    @Synchronized
    fun add(ctx: Context, name: String, line: String) {
        try { file(ctx, name).zAppend(line.replace("\n", " ") + "\n") } catch (_: Exception) {}
    }

    /** Lines of the last [days] days (older ones are dropped from the file now and then). */
    @Synchronized
    fun read(ctx: Context, name: String, days: Int = 60): List<List<String>> {
        val f = file(ctx, name)
        if (!f.exists()) return emptyList()
        val keep = System.currentTimeMillis() - days * 86_400_000L
        val all = try { f.zLines() } catch (_: Exception) { return emptyList() }
        val rows = all.map { it.split(',') }.filter { (it.firstOrNull()?.toLongOrNull() ?: 0) >= keep }
        if (rows.size < all.size - 200) try { f.zWrite(rows.joinToString("") { it.joinToString(",") + "\n" }) } catch (_: Exception) {}
        return rows
    }
}

// ---------------------------------------------------------------- pure logic

/** A phone use event: time, kind (UsageEvents types: 1 app to front, 2 to back, 15 screen on, 16 screen off, 18 unlock) and app. */
data class UseEv(val t: Long, val type: Int, val pkg: String)

data class Span(val from: Long, val to: Long, val what: String = "") {
    val minutes: Double get() = (to - from) / 60_000.0
}

/** E1 / E2 for one night: last use before it, first after, screen minutes in the hour before, deep sleep, minutes on the phone in bed. */
data class NightUse(val date: LocalDate, val lastUse: Long?, val firstUse: Long?, val hourBefore: Int, val deep: Int?, val inBed: Int, val lightsOut: Long?, val bedStart: Long)

data class AppHeart(val app: String, val minutes: Int, val bpm: Int)
data class Pickups(val perHour: IntArray, val today: Int, val medianGapMin: Int?, val bursts: List<Pair<Long, Int?>>, val dayBpm: Int?)
data class Meeting(val start: Long, val end: Long, val title: String, val bpm: Int?)
data class OnOff(val onMin: Int, val onBpm: Int?, val offBpm: Int?)
data class Song(val title: String, val peaks: Int, val bpm: Int)
data class ZoneHop(val t: Long, val from: String, val to: String)
data class Charge(val from: Long, val to: Long?, val fromPct: Int, val night: Boolean)
data class BedLog(val t: Long, val lux: Float?, val db: Float?)

object PhoneMath {
    /** 6.0 C-138: Undo takes back today's last tap only. The log without it, or null when today has none (an earlier day's tap is never dropped). */
    fun undoToday(h: List<Pair<Long, String>>, today: LocalDate, zone: ZoneId, end: Int = DayClock.endMin): List<Pair<Long, String>>? {
        val i = h.indices.filter { DayClock.dayOfMs(h[it].first, zone, end) == today }.maxByOrNull { h[it].first } ?: return null
        return h.filterIndexed { j, _ -> j != i }
    }

    /** Round 5 C-121: the bedroom chart shows one night, the last run of readings (a gap over [gapMs] starts a new run), not whatever the last 20 h hold. */
    fun lastRun(log: List<BedLog>, gapMs: Long = 2 * 3_600_000L): List<BedLog> {
        val l = log.sortedBy { it.t }
        val cut = (1 until l.size).lastOrNull { l[it].t - l[it - 1].t > gapMs } ?: 0
        return l.drop(cut)
    }

    /** Screen-on stretches from the screen on and off events (an open one ends at [now]). */
    fun screenOn(ev: List<UseEv>, now: Long): List<Span> {
        val out = ArrayList<Span>()
        var on: Long? = null
        for (e in ev.sortedBy { it.t }) {
            if (e.type == 15 && on == null) on = e.t
            if (e.type == 16 && on != null) { out += Span(on, e.t); on = null }
        }
        on?.let { out += Span(it, now) }
        return out
    }

    /** Each app's time in front: from its "to front" to the next "to back", the next app or the screen going off. */
    fun appSpans(ev: List<UseEv>): List<Span> {
        val out = ArrayList<Span>()
        var cur: UseEv? = null
        for (e in ev.sortedBy { it.t }) {
            val c = cur
            when {
                e.type == 1 -> { if (c != null && c.pkg != e.pkg) out += Span(c.t, e.t, c.pkg); if (c == null || c.pkg != e.pkg) cur = e }
                (e.type == 2 && c != null && c.pkg == e.pkg) || (e.type == 16 && c != null) -> { out += Span(c!!.t, e.t, c.pkg); cur = null }
            }
        }
        return out.filter { it.to > it.from && it.to - it.from < 6 * 3_600_000L }
    }

    fun overlap(a: Span, from: Long, to: Long): Long = max(0L, min(a.to, to) - max(a.from, from))

    /** E1, E2: phone use around each band night. */
    fun nights(nights: List<Pair<LocalDate, Sleep>>, screen: List<Span>): List<NightUse> = nights.mapNotNull { (d, n) ->
        val s = n.start.toEpochMilli()
        val e = n.end.toEpochMilli()
        if (screen.none { it.from < e + 6 * 3_600_000L && it.to > s - 6 * 3_600_000L }) return@mapNotNull null
        val before = screen.filter { it.from < s }.maxOfOrNull { min(it.to, s) }
        val after = screen.filter { it.to > e }.minOfOrNull { max(it.from, e) }
        val hour = (screen.sumOf { overlap(it, s - 3_600_000L, s) } / 60_000).toInt()
        val inBed = (screen.sumOf { overlap(it, s, e) } / 60_000).toInt()
        // lights out: the end of the last screen use in the first 3 hours of the night (else the night's start)
        val lo = screen.filter { it.to > s && it.from < s + 3 * 3_600_000L }.maxOfOrNull { min(it.to, e) } ?: s
        NightUse(d, before, after, hour, n.deep, inBed, lo, s)
    }

    /** 6.0 C-112: nights the screen-and-deep-sleep link needs before it is tested. */
    const val LINK_NIGHTS = 20

    /**
     * 6.0 C-112: the phone holds about 8 days of screen events, so each night's hour before bed and deep sleep is kept
     * ("date:minutes:deep;..." in the phone's prefs) for 60 days; the nights just worked out replace kept ones.
     */
    fun keepNights(old: String?, fresh: List<NightUse>, today: LocalDate): Map<LocalDate, Pair<Int, Int>> {
        val m = java.util.TreeMap<LocalDate, Pair<Int, Int>>()
        old?.split(';')?.forEach { e ->
            val f = e.split(':')
            if (f.size == 3) runCatching { m[LocalDate.parse(f[0])] = f[1].toInt() to f[2].toInt() }
        }
        fresh.forEach { n -> n.deep?.let { m[n.date] = n.hourBefore to it } }
        return m.filterKeys { !it.isBefore(today.minusDays(60)) && !it.isAfter(today) }
    }

    fun nightsText(m: Map<LocalDate, Pair<Int, Int>>): String = m.entries.joinToString(";") { "${it.key}:${it.value.first}:${it.value.second}" }

    /**
     * 6.0 C-112: screen minutes in the hour before bed against deep sleep: Pearson r and its two-sided p (t-test of r on
     * n - 2 degrees of freedom); null under [LINK_NIGHTS] nights or with no spread.
     */
    fun deepLink(nights: Collection<Pair<Int, Int>>): Pair<Double, Double>? {
        if (nights.size < LINK_NIGHTS) return null
        val r = pearson(nights.map { it.first.toDouble() }, nights.map { it.second.toDouble() })?.coerceIn(-1.0, 1.0) ?: return null
        val n = nights.size
        val p = if (abs(r) >= 1.0) 0.0 else Chance.tTwoSided(r * sqrt((n - 2) / (1 - r * r)), (n - 2).toDouble())
        return r to p
    }

    /** E3: the band's heart rate (synced minutes) while each app was in front; apps with 10+ minutes of readings. */
    fun byApp(spans: List<Span>, hrAt: (Long) -> Int?): List<AppHeart> = spans.groupBy { it.what }.mapNotNull { (app, ss) ->
        var sum = 0L
        var n = 0
        for (s in ss) {
            var t = s.from - s.from % 60_000
            while (t < s.to) { hrAt(t)?.let { sum += it; n++ }; t += 60_000 }
        }
        if (n >= 10) AppHeart(app, n, (sum / n).toInt()) else null
    }.sortedByDescending { it.bpm }

    /** E15: unlocks per hour today, the median gap, and bursts (4+ unlocks inside 10 minutes) with the heart rate then. */
    fun pickups(unlocks: List<Long>, dayStart: Long, hrAt: (Long) -> Int?): Pickups {
        val today = unlocks.filter { it >= dayStart && it < dayStart + 86_400_000L }.sorted()
        val per = IntArray(24)
        today.forEach { per[((it - dayStart) / 3_600_000).toInt().coerceIn(0, 23)]++ }
        val gaps = today.zipWithNext { a, b -> ((b - a) / 60_000).toInt() }.sorted()
        val bursts = ArrayList<Pair<Long, Int?>>()
        var i = 0
        while (i < today.size) {
            var j = i
            while (j + 1 < today.size && today[j + 1] - today[i] <= 10 * 60_000L) j++
            if (j - i + 1 >= 4) { bursts += today[i] to hrAt(today[i]); i = j + 1 } else i++
        }
        val dayHr = (0 until 1440).mapNotNull { hrAt(dayStart + it * 60_000L) }
        return Pickups(per, today.size, gaps.takeIf { it.isNotEmpty() }?.get(gaps.size / 2), bursts, dayHr.takeIf { it.size >= 30 }?.average()?.roundToInt())
    }

    fun avgHr(from: Long, to: Long, hrAt: (Long) -> Int?): Int? {
        val v = ArrayList<Int>()
        var t = from - from % 60_000
        while (t < to) { hrAt(t)?.let { v += it }; t += 60_000 }
        return if (v.size >= max(1, ((to - from) / 60_000 / 2).toInt().coerceAtMost(5))) v.average().roundToInt() else null
    }

    /** E5: calls from the phone state changes (OFFHOOK starts, IDLE ends). */
    fun calls(states: List<Pair<Long, String>>): List<Span> {
        val out = ArrayList<Span>()
        var on: Long? = null
        for ((t, s) in states.sortedBy { it.first }) {
            if (s == "OFFHOOK" && on == null) on = t
            if (s == "IDLE" && on != null) { out += Span(on, t); on = null }
        }
        return out.filter { it.to - it.from in 5_000..(6 * 3_600_000L) }
    }

    /** E6: notifications per hour of the day (a count only) over the days logged. */
    fun perHour(ts: List<Long>, zone: ZoneId): DoubleArray {
        val days = ts.map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.toSet().size.coerceAtLeast(1)
        val c = DoubleArray(24)
        ts.forEach { c[Instant.ofEpochMilli(it).atZone(zone).hour]++ }
        return DoubleArray(24) { c[it] / days }
    }

    /** E13, E14: heart rate with a state on against off ([changes]: time and on or off), over minutes with a reading. */
    fun onOff(changes: List<Pair<Long, Boolean>>, from: Long, to: Long, hrAt: (Long) -> Int?): OnOff? {
        val ch = changes.sortedBy { it.first }
        var on = 0L
        var onS = 0L
        var onN = 0
        var offS = 0L
        var offN = 0
        var t = from - from % 60_000
        var k = 0
        var state = ch.lastOrNull { it.first <= t }?.second ?: false
        while (t < to) {
            while (k < ch.size && ch[k].first <= t) { state = ch[k].second; k++ }
            if (state) on += 60_000
            hrAt(t)?.let { if (state) { onS += it; onN++ } else { offS += it; offN++ } }
            t += 60_000
        }
        if (ch.isEmpty()) return null
        return OnOff((on / 60_000).toInt(), if (onN >= 10) (onS / onN).toInt() else null, if (offN >= 10) (offS / offN).toInt() else null)
    }

    /** E7: the song playing (changed within 10 minutes before) at each of the highest heart-rate minutes. */
    fun powerSongs(songs: List<Pair<Long, String>>, peaks: List<Pair<Long, Int>>): List<Song> {
        val s = songs.sortedBy { it.first }
        val hits = peaks.mapNotNull { (t, b) -> s.lastOrNull { it.first <= t && t - it.first <= 10 * 60_000L }?.let { it.second to b } }
        return hits.groupBy { it.first }.map { (title, h) -> Song(title, h.size, h.map { it.second }.average().roundToInt()) }.sortedByDescending { it.peaks }
    }

    /** E10: charging stretches from battery samples (level, plugged); one plugged in between 20:00 and 3:00 marks bedtime. */
    fun charges(samples: List<Triple<Long, Int, Boolean>>, zone: ZoneId): List<Charge> {
        val out = ArrayList<Charge>()
        var start: Triple<Long, Int, Boolean>? = null
        for (x in samples.sortedBy { it.first }) {
            if (x.third && start == null) start = x
            if (!x.third && start != null) { out += Charge(start.first, x.first, start.second, night(start.first, zone)); start = null }
        }
        start?.let { out += Charge(it.first, null, it.second, night(it.first, zone)) }
        return out
    }

    private fun night(t: Long, zone: ZoneId) = Instant.ofEpochMilli(t).atZone(zone).hour.let { it >= 20 || it < 3 }

    /** E8: a loudness number from 16-bit samples: dB against full scale plus 90, a rough stand-in for dB SPL (uncalibrated). */
    fun db(samples: ShortArray, n: Int): Float {
        if (n <= 0) return 0f
        var s = 0.0
        for (i in 0 until n) { val v = samples[i] / 32768.0; s += v * v }
        val rms = sqrt(s / n).coerceAtLeast(1e-6)
        return (20 * log10(rms) + 90).toFloat().coerceIn(0f, 120f)
    }

    /** E12: a sleep's bed and wake times on the old clock and the new one. */
    fun bothClocks(n: Sleep, from: ZoneId, to: ZoneId): Pair<String, String> {
        fun f(z: ZoneId) = "%s-%s".format(java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(z).format(n.start), java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(z).format(n.end))
        return f(from) to f(to)
    }

    /** E16: what a habit tap is called on screen. */
    val HABITS = listOf("coffee" to "Coffee", "water" to "Water", "alcohol" to "Alcohol", "late meal" to "Late meal", "nap" to "Nap")

    fun prettyApp(pkg: String): String = pkg.split('.').lastOrNull { it !in setOf("android", "app", "apps", "com", "org", "mobile", "client") }?.replaceFirstChar { it.uppercase() } ?: pkg
}

// ---------------------------------------------------------------- E18 the calm before a meeting

object MeetCalm {
    fun on(ctx: Context) = ctx.getSharedPreferences("phone", Context.MODE_PRIVATE).getBoolean("calm", false) &&
        ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Meetings (not all-day) between [from] and [to]: start, end, title. Titles stay on the phone. */
    fun events(ctx: Context, from: Long, to: Long): List<Meeting> {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val out = ArrayList<Meeting>()
        try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { android.content.ContentUris.appendId(it, from); android.content.ContentUris.appendId(it, to) }.build()
            ctx.contentResolver.query(uri, arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.TITLE, CalendarContract.Instances.ALL_DAY), null, null, CalendarContract.Instances.BEGIN)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(3) == 1) continue
                    val b = c.getLong(0)
                    val e = c.getLong(1)
                    if (e - b in 5 * 60_000L..8 * 3_600_000L) out += Meeting(b, e, c.getString(2) ?: "Event", null)
                }
            }
        } catch (_: Exception) {}
        return out
    }

    /** E18: two minutes before the next meeting (epoch ms), when switched on. */
    fun nextReminder(ctx: Context, now: Long): Long? {
        if (!on(ctx)) return null
        return events(ctx, now, now + 2 * 86_400_000L).map { it.start - 2 * 60_000L }.filter { it > now }.minOrNull()
    }

    fun remind(ctx: Context, t: Long) {
        val m = events(ctx, t, t + 10 * 60_000L).firstOrNull() ?: return
        val bpm = Engine.peek()?.freshBpm()
        Nudges.nudge(ctx, "In 2 minutes: ${m.title}", (bpm?.let { "Heart now $it bpm. " } ?: "") + "Tap for a one-minute breathing orb.", open = Nudges.OPEN_CALM)
    }
}

// ---------------------------------------------------------------- receivers (manifest: all three broadcasts may wake a closed app)

/** E5: a call is on or off. Only the state is read, never the number. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val st = i.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val s = when (st) { TelephonyManager.EXTRA_STATE_OFFHOOK -> "OFFHOOK"; TelephonyManager.EXTRA_STATE_IDLE -> "IDLE"; TelephonyManager.EXTRA_STATE_RINGING -> "RINGING"; else -> return }
        PhoneLog.add(c.applicationContext, "calls", "${System.currentTimeMillis()},$s")
    }
}

/** E12: the time zone changed (travel). */
class ZoneReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_TIMEZONE_CHANGED) return
        val p = c.getSharedPreferences("phone", Context.MODE_PRIVATE)
        val to = i.getStringExtra("time-zone") ?: ZoneId.systemDefault().id
        val from = p.getString("zone", null)
        if (from != null && from != to) PhoneLog.add(c.applicationContext, "zones", "${System.currentTimeMillis()},$from,$to")
        p.edit().putString("zone", to).apply()
    }
}

/** E14: Bluetooth headphones connected or not (wired ones are checked while the app runs). */
class HeadsetReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED" &&
            i.action != "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED") return
        val st = i.getIntExtra("android.bluetooth.profile.extra.STATE", -1)
        val on = when (st) { 2 -> true; 0 -> false; else -> return } // STATE_CONNECTED, STATE_DISCONNECTED
        PhoneLog.add(c.applicationContext, "phones", "${System.currentTimeMillis()},${if (on) 1 else 0}")
    }
}

/** Build switches. */
object Flags {
    /**
     * E6 notification counts and E7 the song playing need a notification listener. Off since 4.0: Play Protect blocks a
     * sideloaded APK that declares one. Turning it on also needs the NotifListener service entry back in the manifest.
     */
    const val NOTIFICATION_ACCESS = false

    /**
     * 4.15 (sent before the critic loop is flushed: only finished features): V11 Hindi, Telugu or Urdu is not finished
     * (about half the screen words, no sentences built around numbers), so the language choice is hidden and the app draws
     * English whatever a kept choice says. The code and the tables stay; 4.16 turns this back on.
     */
    const val LANGUAGES = false

    /**
     * 4.15: V10 your day ends when you say was not finished (the heart graph, today's minutes and the fat-loss day stayed on
     * midnight), so the "Your day ends at" setting was hidden and every day ran midnight to midnight whatever a kept choice
     * said. 5.2 (rows 13 to 15: B10 to B12) moved them to the day's end, so it is on again: Settings > Your body and goals.
     */
    const val DAY_END = true
}

/** E13 without notification access: the system's current Do Not Disturb filter, noted when it differs from the last one noted. */
object DndLog {
    /** The value to log, or null when it is the same as the last one (unknown filters are not logged). */
    fun change(last: Int, now: Int): Int? = if (now == NotificationManager.INTERRUPTION_FILTER_UNKNOWN || now == last) null else now

    /** Called when the filter changes while the app runs, when PHONE opens, from the nudges' alarm and after a restart. */
    fun sample(ctx: Context) {
        try {
            val f = (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).currentInterruptionFilter
            val p = ctx.getSharedPreferences("phone", Context.MODE_PRIVATE)
            val v = change(p.getInt("dndLast", -1), f) ?: return
            PhoneLog.add(ctx.applicationContext, "dnd", "${System.currentTimeMillis()},$v")
            p.edit().putInt("dndLast", v).apply()
        } catch (_: Exception) {}
    }
}

/**
 * E6, E7, E13: counts notifications (never their text), notes the song playing and Do Not Disturb. Needs notification
 * access. Not in the manifest since 4.0 ([Flags.NOTIFICATION_ACCESS]); kept for builds that are not sideloaded.
 */
class NotifListener : NotificationListenerService() {
    private var ms: MediaSessionManager? = null
    private val ctrls = HashMap<MediaController, MediaController.Callback>()
    private var lastSong = ""

    override fun onListenerConnected() {
        PhoneLog.add(this, "dnd", "${System.currentTimeMillis()},${currentInterruptionFilter}")
        try {
            val m = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            ms = m
            val cn = ComponentName(this, NotifListener::class.java)
            watch(m.getActiveSessions(cn))
            m.addOnActiveSessionsChangedListener({ watch(it.orEmpty()) }, cn)
        } catch (_: Exception) {}
    }

    private fun watch(list: List<MediaController>) {
        ctrls.forEach { (c, cb) -> try { c.unregisterCallback(cb) } catch (_: Exception) {} }
        ctrls.clear()
        for (c in list) {
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(md: MediaMetadata?) { song(md) }
            }
            try { c.registerCallback(cb); ctrls[c] = cb; song(c.metadata) } catch (_: Exception) {}
        }
    }

    private fun song(md: MediaMetadata?) {
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val s = (if (artist.isNullOrBlank()) title else "$title · $artist").replace(",", " ").take(80)
        if (s == lastSong) return
        lastSong = s
        PhoneLog.add(this, "songs", "${System.currentTimeMillis()},$s")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        if (n.isOngoing || n.packageName == packageName) return
        if (n.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        PhoneLog.add(this, "notifs", "${System.currentTimeMillis()}")
    }

    override fun onInterruptionFilterChanged(f: Int) { PhoneLog.add(this, "dnd", "${System.currentTimeMillis()},$f") }

    override fun onListenerDisconnected() {
        ctrls.forEach { (c, cb) -> try { c.unregisterCallback(cb) } catch (_: Exception) {} }
        ctrls.clear()
    }
}

/**
 * E9: the bedroom check. Started with a tap at bedtime (Android does not let the microphone start by itself in the
 * background): every 30 s the light level and a loudness number, never sound. Ends at 10:00, on Stop, or on unplugging
 * after 5:00.
 */
class BedroomService : Service(), SensorEventListener {
    private val main = Handler(Looper.getMainLooper())
    private var lux: Float? = null
    private var rec: AudioRecord? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked first
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stop(); return START_NOT_STICKY }
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW).setName("Bedroom check").setDescription("Light and loudness numbers through the night").build(),
        )
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // critic C-1: the microphone was taken back between the tap and the start. Before Android 14 a foreground
            // start with no type is allowed, so go foreground first (stopping before it ends the app); on 14+ the
            // microphone type itself needs the permission, so the tap checks it first (PhoneCmd.Bedroom)
            if (Build.VERSION.SDK_INT < 34) try { ServiceCompat.startForeground(this, ID, NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_still).setSilent(true).build(), 0) } catch (_: Exception) {}
            stop()
            return START_NOT_STICKY
        }
        val stopPi = PendingIntent.getService(this, 41, Intent(this, BedroomService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_still).setContentTitle("Bedroom check on")
            .setContentText("Light and loudness numbers only; no sound is kept").setOngoing(true).setSilent(true).addAction(0, "Stop", stopPi).build()
        try {
            ServiceCompat.startForeground(this, ID, n, if (Build.VERSION.SDK_INT >= 30) 128 else 0) // FOREGROUND_SERVICE_TYPE_MICROPHONE
        } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (!running) Pwr.on(this, PwrPart.FGS_BEDROOM)
        running = true
        (getSystemService(SENSOR_SERVICE) as SensorManager).let { sm -> sm.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) } }
        main.removeCallbacks(sample)
        main.post(sample)
        return START_NOT_STICKY
    }

    private val sample = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            val now = System.currentTimeMillis()
            val z = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
            val plugged = (registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            if (z.hour == 10 || (!plugged && z.hour in 5..9)) { stop(); return }
            var db: Float? = null
            try {
                val sr = 8_000
                val buf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4_000)
                val r = rec ?: AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf).also { rec = it }
                val s = ShortArray(4_000)
                r.startRecording()
                var n = 0
                while (n < s.size) { val k = r.read(s, n, s.size - n); if (k <= 0) break; n += k }
                r.stop()
                db = PhoneMath.db(s, n)
            } catch (_: Exception) {}
            PhoneLog.add(this@BedroomService, "bedroom", "$now,${lux?.let { String.format(Locale.US, "%.1f", it) } ?: ""},${db?.let { String.format(Locale.US, "%.1f", it) } ?: ""}")
            main.postDelayed(this, 30_000)
        }
    }

    override fun onSensorChanged(e: SensorEvent) { lux = e.values[0] }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun stop() {
        main.removeCallbacks(sample)
        try { (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(this) } catch (_: Exception) {}
        try { rec?.release() } catch (_: Exception) {}
        rec = null
        if (running) Pwr.off(this, PwrPart.FGS_BEDROOM)
        running = false
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
    }

    override fun onDestroy() { main.removeCallbacks(sample); try { rec?.release() } catch (_: Exception) {}; if (running) Pwr.off(this, PwrPart.FGS_BEDROOM); running = false; super.onDestroy() }

    companion object {
        const val ID = 3205
        const val CHANNEL = "bedroom"
        const val STOP = "app.small.airlive.BED_STOP"
        @Volatile var running = false
    }
}

// ---------------------------------------------------------------- what the PHONE page shows

data class PhoneUi(
    val usage: Boolean = false,
    val listener: Boolean = false,
    val calendar: Boolean = false,
    val phoneState: Boolean = false,
    val mic: Boolean = false,
    val nights: List<NightUse> = emptyList(),
    /** 6.0 C-112: (minutes on the phone in the hour before bed, deep sleep) for each kept night of the last 60 days. */
    val deepNights: List<Pair<Int, Int>> = emptyList(),
    val apps: List<AppHeart> = emptyList(),
    val pickups: Pickups? = null,
    val meetings: List<Meeting> = emptyList(),
    val nextMeeting: Meeting? = null,
    val calmOn: Boolean = false,
    val calls: List<Pair<Span, Int?>> = emptyList(),
    val callDayBpm: Int? = null,
    val notifHour: DoubleArray? = null,
    val notifHr: Double? = null,
    val songs: List<Song> = emptyList(),
    val noiseOn: Boolean = false,
    val noiseNow: Float? = null,
    val noiseDays: List<Pair<Long, Float>> = emptyList(),
    val noiseR: Double? = null,
    val bedroom: Boolean = false,
    val bedLog: List<BedLog> = emptyList(),
    val battery: Int? = null,
    val charging: Boolean = false,
    val charges: List<Charge> = emptyList(),
    val bandBattery: Int? = null,
    val zones: List<ZoneHop> = emptyList(),
    val jetNights: List<Triple<LocalDate, String, String>> = emptyList(),
    val dnd: OnOff? = null,
    val phones: OnOff? = null,
    val habits: List<Pair<Long, String>> = emptyList(),
    val crowdOn: Boolean = false,
    val crowdNow: Int? = null,
    val crowd: List<Pair<Long, Int>> = emptyList(),
    val crowdR: Double? = null,
    val breathing: Long = 0,
)

sealed interface PhoneCmd {
    data object Breathe : PhoneCmd
    data object AskUsage : PhoneCmd
    data object AskListener : PhoneCmd
    data object AskCalendar : PhoneCmd
    data object AskPhoneState : PhoneCmd
    data class Calm(val on: Boolean) : PhoneCmd
    data class Noise(val on: Boolean) : PhoneCmd
    data class Bedroom(val on: Boolean) : PhoneCmd
    data class Crowd(val on: Boolean) : PhoneCmd
    data class Habit(val kind: String) : PhoneCmd
    data object UndoHabit : PhoneCmd
}

class PhoneCtl(private val app: Context, private val host: Engine) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = app.getSharedPreferences("phone", Context.MODE_PRIVATE)
    private var visible = false
    private var tick = 0L
    private var busy = false
    private var again = false
    private var noise: AudioRecord? = null
    private var noiseBuf = ArrayList<Float>()
    private var scan: ScanCallback? = null
    private val seen = HashSet<String>()

    private var p: PhoneUi
        get() = host.ui.phone
        set(v) = host.setPhone(v)

    fun load(): PhoneUi {
        if (prefs.getString("zone", null) == null) prefs.edit().putString("zone", ZoneId.systemDefault().id).apply()
        return access(PhoneUi(calmOn = prefs.getBoolean("calm", false), noiseOn = prefs.getBoolean("noise", false), crowdOn = prefs.getBoolean("crowd", false), habits = habits()))
    }

    private fun access(u: PhoneUi) = u.copy(
        usage = usageAccess(app), listener = Flags.NOTIFICATION_ACCESS && listenerAllowed(), calendar = has(Manifest.permission.READ_CALENDAR), phoneState = has(Manifest.permission.READ_PHONE_STATE),
        mic = has(Manifest.permission.RECORD_AUDIO), bedroom = BedroomService.running,
    )

    private fun has(perm: String) = app.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    private fun listenerAllowed(): Boolean = NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName)

    /** 6.0 C-140: Delete all emptied phone/: the Quick log and the logged figures leave the screens now (the live ones stay). */
    fun cleared() {
        val o = p
        p = load().copy(battery = o.battery, charging = o.charging, bandBattery = o.bandBattery, noiseNow = o.noiseNow, crowdNow = o.crowdNow, breathing = o.breathing, meetings = o.meetings, nextMeeting = o.nextMeeting)
        host.again()
    }

    fun habits(): List<Pair<Long, String>> = PhoneLog.read(app, "habits", 90).mapNotNull { r -> r.getOrNull(0)?.toLongOrNull()?.let { it to r.getOrElse(1) { "" } } }

    fun onVisible(v: Boolean) {
        visible = v
        if (v) {
            DndLog.sample(app)
            p = access(p)
            recompute()
        } else {
            stopNoise()
            stopScan()
        }
    }

    fun cmd(c: PhoneCmd) {
        when (c) {
            PhoneCmd.Breathe -> p = p.copy(breathing = System.currentTimeMillis())
            PhoneCmd.AskUsage -> host.hostOpen(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            PhoneCmd.AskListener -> if (Flags.NOTIFICATION_ACCESS) host.hostOpen(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))
            PhoneCmd.AskCalendar -> host.hostAskPerms(arrayOf(Manifest.permission.READ_CALENDAR))
            PhoneCmd.AskPhoneState -> host.hostAskPerms(arrayOf(Manifest.permission.READ_PHONE_STATE))
            is PhoneCmd.Calm -> {
                if (c.on && !has(Manifest.permission.READ_CALENDAR)) host.hostAskPerms(arrayOf(Manifest.permission.READ_CALENDAR))
                prefs.edit().putBoolean("calm", c.on).apply()
                p = p.copy(calmOn = c.on)
                Nudges.arm(app)
            }
            is PhoneCmd.Noise -> {
                if (c.on && !has(Manifest.permission.RECORD_AUDIO)) host.hostAskPerms(arrayOf(Manifest.permission.RECORD_AUDIO))
                prefs.edit().putBoolean("noise", c.on).apply()
                p = p.copy(noiseOn = c.on, noiseNow = null)
                if (!c.on) stopNoise()
            }
            is PhoneCmd.Bedroom -> {
                if (c.on && !has(Manifest.permission.RECORD_AUDIO)) { host.hostAskPerms(arrayOf(Manifest.permission.RECORD_AUDIO)); return }
                try {
                    if (c.on) androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, BedroomService::class.java))
                    else app.startService(Intent(app, BedroomService::class.java).setAction(BedroomService.STOP))
                } catch (_: Exception) {}
                scope.launch { kotlinx.coroutines.delay(800); p = p.copy(bedroom = BedroomService.running) }
            }
            is PhoneCmd.Crowd -> {
                if (c.on && Build.VERSION.SDK_INT >= 31 && !has(Manifest.permission.BLUETOOTH_SCAN)) host.hostAskPerms(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
                prefs.edit().putBoolean("crowd", c.on).apply()
                p = p.copy(crowdOn = c.on, crowdNow = null)
                if (!c.on) stopScan()
            }
            is PhoneCmd.Habit -> { PhoneLog.add(app, "habits", "${System.currentTimeMillis()},${c.kind}"); p = p.copy(habits = habits()); host.again() }
            PhoneCmd.UndoHabit -> {
                // 6.0 C-138: only today's last tap goes; with none today nothing is rewritten
                val zone = ZoneId.systemDefault()
                val h = PhoneMath.undoToday(habits(), DayClock.dayOfMs(System.currentTimeMillis(), zone), zone) ?: return
                try { PhoneLog.file(app, "habits").zWrite(h.joinToString("") { "${it.first},${it.second}\n" }) } catch (_: Exception) {}
                p = p.copy(habits = h)
                host.again()
            }
        }
    }

    // ------------------------------------------------------------ every second (from the engine's tick)

    fun second(nowMs: Long) {
        tick++
        if (tick % 300 == 5L) battery(nowMs)
        if (tick % 120 == 7L) wired(nowMs)
        if (!visible) return
        if (p.breathing > 0 && nowMs - p.breathing > 75_000) p = p.copy(breathing = 0)
        if (p.noiseOn && p.mic) noiseSecond(nowMs)
        if (p.crowdOn && tick % 120 == 3L) crowdScan(nowMs)
    }

    private fun battery(now: Long) {
        val i = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pl = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        PhoneLog.add(app, "battery", "$now,$lvl,${if (pl) 1 else 0}")
        val band = host.ui.batteryPct
        if (band != null && band <= 15 && prefs.getLong("bandLowAt", 0) < now - 12 * 3_600_000L) {
            prefs.edit().putLong("bandLowAt", now).apply()
            Nudges.nudge(app, "Charge the band", "It reports $band % left.", open = Nudges.OPEN_PHONE)
        }
        p = p.copy(battery = lvl, charging = pl, bandBattery = band)
    }

    private fun wired(now: Long) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val on = try { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) } } catch (_: Exception) { return }
        if (prefs.getBoolean("phonesOn", false) != on) {
            prefs.edit().putBoolean("phonesOn", on).apply()
            PhoneLog.add(app, "phones", "$now,${if (on) 1 else 0}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun noiseSecond(now: Long) {
        try {
            val sr = 8_000
            val r = noise ?: AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4_000)).also { it.startRecording(); noise = it }
            val s = ShortArray(2_000)
            val n = r.read(s, 0, s.size, AudioRecord.READ_NON_BLOCKING)
            if (n > 0) {
                val db = PhoneMath.db(s, n)
                noiseBuf += db
                p = p.copy(noiseNow = db)
                if (noiseBuf.size >= 60) { PhoneLog.add(app, "noise", "$now,${String.format(Locale.US, "%.1f", noiseBuf.average())}"); noiseBuf.clear() }
            }
        } catch (_: Exception) { stopNoise() }
    }

    private fun stopNoise() {
        try { noise?.stop(); noise?.release() } catch (_: Exception) {}
        noise = null
        noiseBuf.clear()
    }

    @SuppressLint("MissingPermission")
    private fun crowdScan(now: Long) {
        if (Build.VERSION.SDK_INT >= 31 && !has(Manifest.permission.BLUETOOTH_SCAN)) return
        val sc = try { (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner } catch (_: Exception) { null } ?: return
        stopScan()
        seen.clear()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) { seen += r.device.address }
        }
        try {
            sc.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), cb)
            Pwr.on(app, PwrPart.SCAN_CROWD) // once it started (stopScan logs the off)
            scan = cb
            scope.launch {
                kotlinx.coroutines.delay(10_000)
                if (scan === cb) {
                    stopScan()
                    val n = seen.size
                    seen.clear() // only the count is kept
                    PhoneLog.add(app, "crowd", "$now,$n")
                    p = p.copy(crowdNow = n)
                }
            }
        } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        val cb = scan ?: return
        scan = null
        Pwr.off(app, PwrPart.SCAN_CROWD)
        try { (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) {}
    }

    // ------------------------------------------------------------ the cards

    fun recompute() {
        if (busy) { again = true; return }
        busy = true
        scope.launch {
            do {
                again = false
                val r = try { withContext(Dispatchers.Default) { work(p) } } catch (_: Exception) { null }
                if (r != null) p = r.copy(breathing = p.breathing, noiseNow = p.noiseNow, crowdNow = p.crowdNow, battery = p.battery ?: r.battery, charging = p.charging)
            } while (again)
            busy = false
        }
    }

    private fun usageEvents(from: Long, to: Long): List<UseEv> {
        if (!usageAccess(app)) return emptyList()
        val out = ArrayList<UseEv>()
        try {
            val ev = (app.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(from, to)
            val e = UsageEvents.Event()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                if (e.eventType in setOf(1, 2, 15, 16, 18)) out += UseEv(e.timeStamp, e.eventType, e.packageName ?: "")
            }
        } catch (_: Exception) {}
        return out
    }

    private fun label(pkg: String): String = try {
        app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { PhoneMath.prettyApp(pkg) }

    private fun work(u0: PhoneUi): PhoneUi {
        val u = access(u0)
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val mins = host.minutesRange(today.minusDays(30), today)
        val recs = host.dayRecs()
        // C-50 f: the minute's slot in its day (minutes since midnight), right on a clock-change day too
        fun hrAt(t: Long): Int? { val (d, i) = WallClock.slot(t, zone); return mins[d]?.hr?.getOrNull(i)?.takeIf { it > 0 } }
        // 4.13 V10: today's pick-ups count from the start of the day you are living (DayClock; midnight unless the day ends later)
        val dayStart = DayClock.startOf(DayClock.dayOfMs(now, zone), zone).toEpochMilli()
        // E1, E2, E3, E15
        val ev = usageEvents(now - 8 * 86_400_000L, now)
        val screen = PhoneMath.screenOn(ev, now)
        val nights = PhoneMath.nights(recs.filter { it.night != null && !it.date.isBefore(today.minusDays(7)) }.map { it.date to it.night!! }, screen)
        // 6.0 C-112: each night's hour before bed and deep sleep, kept 60 days so the link can be tested on 20+ nights
        val kept = PhoneMath.keepNights(prefs.getString("nightUse", null), nights, today)
        prefs.edit().putString("nightUse", PhoneMath.nightsText(kept)).apply()
        val apps = PhoneMath.byApp(PhoneMath.appSpans(ev).filter { it.what != app.packageName && it.what.isNotEmpty() }, ::hrAt).take(8).map { it.copy(app = label(it.app)) }
        val unlocks = ev.filter { it.type == 18 }.map { it.t }.ifEmpty { ev.filter { it.type == 15 }.map { it.t } }
        val pick = if (ev.isEmpty()) null else PhoneMath.pickups(unlocks, dayStart, ::hrAt)
        // E4, E18
        val meetings = MeetCalm.events(app, now - 14 * 86_400_000L, now).map { it.copy(bpm = PhoneMath.avgHr(it.start, it.end, ::hrAt)) }
        val next = MeetCalm.events(app, now, now + 86_400_000L).firstOrNull()
        // E5
        val calls = PhoneMath.calls(PhoneLog.read(app, "calls", 30).mapNotNull { r -> r[0].toLongOrNull()?.let { it to r.getOrElse(1) { "" } } }).map { it to PhoneMath.avgHr(it.from, it.to, ::hrAt) }
        val allHr = mins.values.flatMap { m -> m.hr.filter { it > 0 } }
        // E6
        val notifs = PhoneLog.read(app, "notifs", 30).mapNotNull { it[0].toLongOrNull() }
        val perHour = if (notifs.isEmpty()) null else PhoneMath.perHour(notifs, zone)
        val hourHr = (0 until 24).map { h -> mins.values.flatMap { m -> (h * 60 until h * 60 + 60).mapNotNull { m.hr.getOrNull(it)?.takeIf { v -> v > 0 } } }.takeIf { it.size >= 30 }?.average() }
        val notifR = perHour?.let { ph -> val idx = (0 until 24).filter { hourHr[it] != null }; pearson(idx.map { ph[it] }, idx.map { hourHr[it]!! }) }
        // E7: the top 2 % of the band's minutes
        val songs = PhoneLog.read(app, "songs", 60).mapNotNull { r -> r[0].toLongOrNull()?.let { it to r.drop(1).joinToString(",") } }
        val cut = allHr.sorted().let { if (it.size < 100) null else it[(it.size * 0.98).toInt()] }
        val peaks = if (cut == null) emptyList() else mins.flatMap { (d, m) -> val s0 = d.atStartOfDay(zone).toInstant().toEpochMilli(); m.hr.indices.filter { m.hr[it] >= cut }.map { s0 + it * 60_000L to m.hr[it] } }
        // E8, E17
        val noise = PhoneLog.read(app, "noise", 30).mapNotNull { r -> r[0].toLongOrNull()?.let { t -> r.getOrNull(1)?.toFloatOrNull()?.let { t to it } } }
        val noiseHr = noise.mapNotNull { (t, v) -> hrAt(t)?.let { v.toDouble() to it.toDouble() } }
        val crowd = PhoneLog.read(app, "crowd", 30).mapNotNull { r -> r[0].toLongOrNull()?.let { t -> r.getOrNull(1)?.toIntOrNull()?.let { t to it } } }
        val crowdHr = crowd.mapNotNull { (t, v) -> hrAt(t)?.let { v.toDouble() to it.toDouble() } }
        // E9: last night's log
        val bed = PhoneLog.read(app, "bedroom", 3).mapNotNull { r -> r[0].toLongOrNull()?.let { BedLog(it, r.getOrNull(1)?.toFloatOrNull(), r.getOrNull(2)?.toFloatOrNull()) } }.filter { it.t > now - 20 * 3_600_000L }.let { PhoneMath.lastRun(it) }
        // E10
        val batt = PhoneLog.read(app, "battery", 14).mapNotNull { r -> r[0].toLongOrNull()?.let { t -> r.getOrNull(1)?.toIntOrNull()?.let { Triple(t, it, r.getOrNull(2) == "1") } } }
        // E12
        val hops = PhoneLog.read(app, "zones", 30).mapNotNull { r -> if (r.size >= 3) r[0].toLongOrNull()?.let { ZoneHop(it, r[1], r[2]) } else null }
        val jet = hops.lastOrNull()?.let { h ->
            val from = runCatching { ZoneId.of(h.from) }.getOrNull()
            val to = runCatching { ZoneId.of(h.to) }.getOrNull()
            if (from == null || to == null) emptyList() else recs.filter { it.night != null && it.night.end.toEpochMilli() > h.t }.sortedBy { it.date }.take(5).map { r -> PhoneMath.bothClocks(r.night!!, from, to).let { Triple(r.date, it.first, it.second) } }
        }.orEmpty()
        // E13, E14
        val from = now - 14 * 86_400_000L
        val dnd = PhoneLog.read(app, "dnd", 14).mapNotNull { r -> r[0].toLongOrNull()?.let { t -> r.getOrNull(1)?.toIntOrNull()?.let { t to (it != NotificationManager.INTERRUPTION_FILTER_ALL && it != 0) } } }
        val phones = PhoneLog.read(app, "phones", 14).mapNotNull { r -> r[0].toLongOrNull()?.let { it to (r.getOrNull(1) == "1") } }
        return u.copy(
            nights = nights, deepNights = kept.values.toList(), apps = apps, pickups = pick, meetings = meetings.filter { it.bpm != null }.takeLast(20), nextMeeting = next,
            calls = calls.takeLast(10), callDayBpm = allHr.takeIf { it.size > 100 }?.average()?.roundToInt(), notifHour = perHour, notifHr = notifR,
            songs = PhoneMath.powerSongs(songs, peaks).take(5), noiseDays = noise.takeLast(240),
            noiseR = pearson(noiseHr.map { it.first }, noiseHr.map { it.second }), bedLog = bed, charges = PhoneMath.charges(batt, zone).takeLast(10),
            battery = batt.lastOrNull()?.second, zones = hops, jetNights = jet, dnd = PhoneMath.onOff(dnd, from, now, ::hrAt), phones = PhoneMath.onOff(phones, from, now, ::hrAt),
            habits = habits(), crowd = crowd.takeLast(60), crowdR = pearson(crowdHr.map { it.first }, crowdHr.map { it.second }),
        )
    }
}

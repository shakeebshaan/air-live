package app.small.airlive

import android.Manifest
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin

/*
 * Air Live 4.4 games, the Android side: the [Games] part of the outside hub (K3 weekly challenges worked out from the
 * band's days, K5 tilt guard reading the app in front through usage access), K2's drone made in code ([DroneSynth]),
 * the tilt notification and the list of apps to choose from. Everything stays on the phone (app-private files, the
 * "outside" settings); usage access is read only while the tilt guard is on.
 */

/** The 4.4 games part of the [Out] hub (K3 weekly challenges, K5 tilt guard). */
object Games : OutPart {
    /** The tilt notification's tap: the 2-minute breathing coach. */
    const val TILT = "app.small.airlive.action.TILT"
    private const val CH = "tilt"
    private const val ID_TILT = 4401
    /** K3 is worked out again at most this often (and when Your week opens). */
    private const val K3_EVERY_MS = 15 * 60_000L
    private const val K5_EVERY_MS = 10_000L
    private const val KEEP_SESSIONS = 50

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io by lazy { Executors.newSingleThreadExecutor() }
    private var app: Context? = null
    private val guard = TiltGuard()
    private var fg: String? = null
    private var lastQuery = 0L
    private var lastK5 = 0L
    private var lastK3 = 0L
    /** 5.1.3: the screen was off at the last K5 check (the stretch was already ended for it). */
    private var dark = false
    private var k3Busy = false
    /** Zone 2+ minutes of past days (they do not change), keyed by the day and the zones they were counted with. */
    private val zoneCache = HashMap<Pair<LocalDate, Zones>, Int?>()

    override fun init(app: Context) {
        this.app = app
        GameAudio.drone = { c -> DroneSynth.set(c) }
        val sessions = readSessions(app)
        val usage = usageAccess(app)
        Out.set { it.copy(games = it.games.copy(
            sessions = sessions, tiltApps = TiltApps.parse(it.pref("k5.apps")),
            badges = WeekBadge.list(it.pref("k3.badges")), usage = usage,
        )) }
    }

    private fun armed(s: UiState): Boolean = s.out.on("k5.on") && s.out.games.usage && s.out.games.tiltApps.isNotEmpty()

    override fun holds(s: UiState): String? = if (armed(s)) "Tilt guard" else null

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        if (now - lastK3 >= K3_EVERY_MS) k3(a)
        if (now - lastK5 < K5_EVERY_MS) return
        lastK5 = now
        if (!s.out.on("k5.on")) return
        // 5.1.3 (heat hotfix): with the screen off no app can be in front, so the usage-stats query every
        // 10 s all night only cost wake-ups. On the first check after the screen goes off, end the open
        // stretch (as the old SCREEN_OFF event did); then skip until the screen is on again. lastQuery is
        // kept, so the first query after that reads the whole dark span and misses nothing.
        if (!SurfAndroid.screenOn(a)) {
            if (!dark) {
                dark = true
                fg = null
                guard.flush()?.let { saveSession(a, it) }
                Out.set { it.copy(games = it.games.copy(tilt = it.games.tilt?.copy(app = null, aboveS = 0))) }
            }
            return
        }
        dark = false
        val usage = usageAccess(a)
        if (usage != s.out.games.usage) Out.set { it.copy(games = it.games.copy(usage = usage)) }
        if (usage && s.out.games.tiltApps.isNotEmpty()) tilt(a, now, s)
    }

    override fun cmd(c: OutCmd) {
        val a = app ?: return
        when (c) {
            is OutCmd.Switch -> if (c.key == "k5.on") {
                if (c.on) { lastQuery = 0L; lastK5 = 0L; Out.set { it.copy(games = it.games.copy(usage = usageAccess(a))) } }
                else { guard.flush()?.let { saveSession(a, it) }; Out.set { it.copy(games = it.games.copy(tilt = null)) } }
            }
            is OutCmd.Game -> when (val g = c.c) {
                GameCmd.Refresh -> { Out.set { it.copy(games = it.games.copy(usage = usageAccess(a))) }; k3(a) }
                GameCmd.LoadApps -> io.execute {
                    val list = try { loadApps(a) } catch (_: Exception) { emptyList() }
                    Out.set { it.copy(games = it.games.copy(appChoices = list)) }
                }
                is GameCmd.ToggleApp -> {
                    val cur = TiltApps.parse(Out.pref("k5.apps"))
                    val next = if (cur.any { it.pkg == g.app.pkg }) cur.filterNot { it.pkg == g.app.pkg } else cur + g.app
                    Out.setPref("k5.apps", TiltApps.join(next))
                    Out.set { it.copy(games = it.games.copy(tiltApps = next)) }
                }
                GameCmd.ClearSessions -> {
                    try { File(a.filesDir, "games/tilt.csv").delete() } catch (_: Exception) {}
                    Out.set { it.copy(games = it.games.copy(sessions = emptyList())) }
                }
            }
            else -> {}
        }
    }

    override fun stopHolds() {
        // the notification's Stop: the guard goes off (the switch with it)
        if (Out.on("k5.on")) Out.cmd(OutCmd.Switch("k5.on", false))
    }

    override fun open(app: Context, action: String?, data: Uri?): Boolean {
        if (action != TILT) return false
        val e = Engine.get(app)
        try { NotificationManagerCompat.from(app).cancel(ID_TILT) } catch (_: Exception) {}
        if (!e.ui.lab.running && e.ui.connected) e.lab(LabCmd.Start("breathe"))
        e.goScreen(1, "test:breathe")
        return true
    }

    // ---------------------------------------------------------------- K3

    private fun k3(a: Context) {
        if (k3Busy) return
        k3Busy = true
        lastK3 = System.currentTimeMillis()
        io.execute {
            try {
                val e = Engine.get(a)
                val s = e.ui
                val zone = ZoneId.systemDefault()
                val today = LocalDate.now(zone)
                val from = Challenges.monday(today).minusDays(28)
                val recs = e.dayRecs().associateBy { it.date }
                val z = s.zones
                val breath = s.lab.results.filter { it.key == "lab.breath" }.map { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }.toSet()
                val days = (0..ChronoUnit.DAYS.between(from, today)).map { from.plusDays(it) }.map { d ->
                    val r = recs[d]
                    GameDay(d, r?.steps, zoneMin(e, d, z, today), r?.night?.let { Challenges.bedMin(it.start, zone) }, d in breath)
                }
                val (plan, badges, n) = Challenges.roll(today, WeekPlan.parse(Out.pref("k3.plan")), WeekBadge.list(Out.pref("k3.badges")), days)
                main.post {
                    Out.setPref("k3.plan", plan?.let { p -> p.copy(goals = p.goals.map { it.copy(done = 0, how = "") }).code() })
                    Out.setPref("k3.badges", WeekBadge.join(badges).ifBlank { null })
                    Out.set { it.copy(games = it.games.copy(week = plan, badges = badges, dataDays = n, ready = true)) }
                }
            } catch (_: Exception) {
            } finally { k3Busy = false }
        }
    }

    /** Zone 2+ minutes of [d] from the band's heart rate minute by minute; null without zones or under 6 hours of readings. */
    private fun zoneMin(e: Engine, d: LocalDate, z: Zones?, today: LocalDate): Int? {
        if (z == null) return null
        val key = d to z
        if (d.isBefore(today)) zoneCache[key]?.let { return it }
        val pm = try { e.heartDays.day(d)?.perMinute() } catch (_: Exception) { null }
        val v = pm?.takeIf { l -> l.count { it != null } >= 360 }?.let { l -> Zones.minutes(l, z).drop(2).sum() }
        if (d.isBefore(today)) zoneCache[key] = v
        return v
    }

    // ---------------------------------------------------------------- K5

    private fun tilt(a: Context, now: Long, s: UiState) {
        val ev = usageEvents(a, if (lastQuery == 0L) now - 6 * 3_600_000L else lastQuery - 2_000, now)
        lastQuery = now
        fg = Foreground.of(ev, fg)
        val chosen = s.out.games.tiltApps.associate { it.pkg to it.label }
        val bpm = s.bpm?.takeIf { s.connected && s.hrStaleS < 10 }
        val hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
        val u = TiltGuard.usual(s.ins?.usualAll?.getOrNull(hour), s.zones?.rest ?: s.history?.restingHr)
        val f = guard.feed(now, fg, chosen, bpm, u?.first)
        f.ended?.let { saveSession(a, it) }
        if (f.alert && bpm != null && u != null) notifyTilt(a, bpm, u.first, u.second)
        Out.set { it.copy(games = it.games.copy(
            tilt = TiltNow(fg?.let { p -> chosen[p] }, bpm, u?.first, u?.second, f.aboveS), lastAlert = guard.alertAt,
        )) }
    }

    private fun usageEvents(a: Context, from: Long, to: Long): List<UseEv> {
        val out = ArrayList<UseEv>()
        try {
            val ev = (a.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(from, to)
            val e = UsageEvents.Event()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                if (e.eventType in setOf(Foreground.RESUMED, Foreground.PAUSED, Foreground.SCREEN_OFF)) out += UseEv(e.timeStamp, e.eventType, e.packageName ?: "")
            }
        } catch (_: Exception) {}
        return out
    }

    private fun notifyTilt(a: Context, bpm: Int, usual: Int, from: String) {
        try {
            val nm = NotificationManagerCompat.from(a)
            nm.createNotificationChannel(NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName("Tilt guard").setDescription("Your heart well above your usual for 3 minutes while a chosen app is open").build())
            if (!nm.areNotificationsEnabled()) return
            if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val pi = PendingIntent.getActivity(a, ID_TILT,
                OutGate.mark(a, Intent(a, MainActivity::class.java).setAction(TILT).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(a, CH).setSmallIcon(R.drawable.ic_still).setColor(0xFFECE4D4.toInt())
                .setContentTitle("Heart well above usual for 3 minutes")
                .setContentText("$bpm bpm against $usual ($from). Tap for a 2-minute breathing round.")
                .setStyle(NotificationCompat.BigTextStyle().bigText("$bpm bpm against $usual ($from), from your band. Tap for a 2-minute breathing round."))
                .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pi).setAutoCancel(true).build()
            // 4.5 U10: one notification a day
            if (OneADay.held(a, n.channelId)) return
            if (Demo.holds(n.channelId)) return // 4.14 W5
            nm.notify(ID_TILT, n)
        } catch (_: SecurityException) {
        } catch (_: Exception) {}
    }

    /** The phone's apps to choose from: launcher apps and apps used in the last 7 days, most used first. */
    private fun loadApps(a: Context): List<TiltApp> {
        val pm = a.packageManager
        val launch = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val labels = HashMap<String, String>()
        for (r in launch) labels[r.activityInfo.packageName] = r.loadLabel(pm).toString()
        val now = System.currentTimeMillis()
        val used = HashMap<String, Long>()
        if (usageAccess(a)) try {
            val stats = (a.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 7 * 86_400_000L, now)
            for (st in stats) used[st.packageName] = (used[st.packageName] ?: 0L) + st.totalTimeInForeground
        } catch (_: Exception) {}
        val pkgs = (labels.keys + used.filterValues { it >= 60_000 }.keys).filter { it != a.packageName }
        return pkgs.map { p ->
            TiltApp(p, labels[p] ?: try { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() } catch (_: Exception) { PhoneMath.prettyApp(p) })
        }.sortedWith(compareByDescending<TiltApp> { used[it.pkg] ?: 0L }.thenBy { it.label.lowercase() }).take(60)
    }

    // ---------------------------------------------------------------- kept stretches

    private fun file(a: Context) = File(a.filesDir, "games/tilt.csv")

    private fun readSessions(a: Context): List<TiltSession> =
        try { file(a).takeIf { it.exists() }?.zLines()?.mapNotNull(TiltSession::parse).orEmpty().sortedByDescending { it.start } } catch (_: Exception) { emptyList() }

    private fun saveSession(a: Context, s: TiltSession) {
        val all = (listOf(s) + readSessions(a)).sortedByDescending { it.start }.take(KEEP_SESSIONS)
        try {
            val f = file(a)
            f.parentFile?.mkdirs()
            f.zWrite(all.joinToString("") { it.line() + "\n" })
        } catch (_: Exception) {}
        Out.set { it.copy(games = it.games.copy(sessions = all)) }
    }
}

/**
 * K2's drone, made in code: a low tone with a fifth above it that grows louder, higher and throbs faster as the marker
 * closes in ([DroneMath]). Streams through the media volume on its own thread; nothing loops once the run ends.
 */
object DroneSynth {
    private const val RATE = 22_050
    @Volatile private var level = -1f
    @Volatile private var thread: Thread? = null

    fun set(c: Float?) {
        if (c == null) { level = -1f; thread = null; return }
        level = c
        if (thread == null) {
            val t = Thread({ play() }, "air-drone").apply { isDaemon = true }
            thread = t
            t.start()
        }
    }

    private fun play() {
        val me = Thread.currentThread()
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(2048)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(min * 2).setTransferMode(AudioTrack.MODE_STREAM).build()
        } catch (_: Exception) { thread = null; return }
        val buf = ShortArray(1024)
        var p1 = 0.0; var p2 = 0.0; var lfo = 0.0; var vol = 0.0
        try {
            track.play()
            while (true) {
                val alive = thread === me && level >= 0f
                val tone = DroneMath.tone(level.coerceAtLeast(0f))
                val goal = if (alive) tone.amp else 0.0
                for (i in buf.indices) {
                    vol += (goal - vol) * 0.0005 // smooth: no clicks when the level moves or the drone stops
                    val throb = 0.75 + 0.25 * sin(lfo)
                    val v = (0.7 * sin(p1) + 0.3 * sin(p2)) * vol * throb * 0.55
                    buf[i] = (v * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
                    p1 += 2 * PI * tone.hz / RATE
                    p2 += 2 * PI * tone.hz * 1.5 / RATE
                    lfo += 2 * PI * tone.throbHz / RATE
                    if (p1 > 2 * PI) p1 -= 2 * PI
                    if (p2 > 2 * PI) p2 -= 2 * PI
                    if (lfo > 2 * PI) lfo -= 2 * PI
                }
                track.write(buf, 0, buf.size)
                if (!alive && vol < 0.002) break
            }
        } catch (_: Exception) {
        } finally {
            try { track.stop() } catch (_: Exception) {}
            track.release()
            if (thread === me) thread = null
        }
    }
}

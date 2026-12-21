package app.small.airlive

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import java.util.Locale

/**
 * 3.0 H1: recording with the screen off. A foreground service (types connectedDevice + location) that keeps the
 * process, the band link, GPS and the recording alive while Record is on, with the live heart rate in its
 * notification and a Stop action. Started only from the app on screen (the Record tap), so "while using the app"
 * location is enough; no background location is asked for. The link, GPS and the files stay in [Engine].
 */
class RecordService : Service() {
    private var loggedStart: Long? = null
    private val main = Handler(Looper.getMainLooper())
    private var lock: PowerManager.WakeLock? = null
    private var shown = ""

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission") // notify() is skipped when notifications are not allowed
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = Engine.get(this)
        if (intent?.action == STOP) {
            // 4.3: with no recording and no test, Stop ends what holds it outside the app (TV page, lights, sounds ...)
            if (engine.ui.recording) engine.stopRecord() else if (Lab.keepAlive) Lab.cmd(LabCmd.Stop) else Out.cmd(OutCmd.StopHolds)
            return START_NOT_STICKY
        }
        // 4.1: a screen-off heart test holds the service too (GPS only when the test needs it)
        if (!engine.ui.recording && !Lab.keepAlive && !Out.keepAlive) return bail(engine.ui)
        // 4.3 H16: while sleep sounds play the service also says it plays media
        val types = RecordPlan.types(Build.VERSION.SDK_INT, engine.btConnectAllowed(), engine.locationAllowed() && (engine.ui.recording || Lab.needsFix), Pings.playing)
        try {
            ServiceCompat.startForeground(this, ID, build(engine.ui), types)
        } catch (e: Exception) {
            // 4.6 Y2: restarted by Android with the app in the background (a session picked up), a while-in-use location
            // type is refused: keep the band link and the rows without it
            val noLoc = types and RecordPlan.LOCATION.inv()
            val ok = noLoc != 0 && noLoc != types && try { ServiceCompat.startForeground(this, ID, build(engine.ui), noLoc); true } catch (_: Exception) { false }
            if (ok && engine.ui.recording) RecLogFile.add(this, RecEv.REFUSED, "gps:" + e.javaClass.simpleName)
            if (!ok) {
                // Android refused a foreground service (for example a missing permission): keep recording on screen only
                engine.screenOffUnavailable(e.javaClass.simpleName)
                return bail(engine.ui)
            }
        }
        // 5.1.2 C: each recording's start once (the service may already be up for a test or the sleep sounds)
        if (engine.ui.recording && engine.ui.trackStart != loggedStart) { loggedStart = engine.ui.trackStart; RecLogFile.add(this, RecEv.STARTED, "record") }
        up = true
        why(engine.ui)
        cpu(engine.ui)
        main.removeCallbacks(refresh)
        main.postDelayed(refresh, 1_000)
        // 4.6 Y2: while recording, Android may start the service again after stopping the app; the Engine then picks the
        // session up from its checkpoint
        return if (engine.ui.recording) START_STICKY else START_NOT_STICKY
    }

    private val refresh = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            val s = Engine.get(this@RecordService).ui
            if (!s.recording && !Lab.keepAlive && !Out.keepAlive) { stopSelf(); return }
            why(s)
            cpu(s)
            // 5.1.2 part 2: with the screen off nobody sees the line, so it is posted at most every 30 s (once a second on screen)
            val now = android.os.SystemClock.elapsedRealtime()
            // 5.1.3: with no Air Live screen open (screen off, or another app on it), at most once a minute
            val dark = try { pm?.isInteractive == false } catch (_: Exception) { false } || Engine.peek()?.isVisible() != true
            if (RecordPlan.noteDue(dark, now - notedAt)) {
                val n = build(s)
                val key = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString() + n.extras.getCharSequence(Notification.EXTRA_TEXT) + PingDroid.noteKey(s)
                val nm = NotificationManagerCompat.from(this@RecordService)
                if (key != shown && nm.areNotificationsEnabled()) {
                    shown = key
                    notedAt = now
                    try { nm.notify(ID, n) } catch (_: SecurityException) {}
                }
            }
            main.postDelayed(this, 1_000)
        }
    }

    /**
     * Critic C-1: a service started with startForegroundService must call startForeground before it stops, or Android
     * ends the app ("did not then call Service.startForeground()"). Nothing to hold (Record then Stop within a second,
     * a hold switched off at once) or every type refused: go foreground with the type that is always allowed
     * (connectedDevice: the install-time NFC permission satisfies it on 14+), then leave the foreground and stop.
     */
    private fun bail(s: UiState): Int {
        if (!up) try { ServiceCompat.startForeground(this, ID, build(s), RecordPlan.CONNECTED_DEVICE) } catch (_: Exception) {}
        try { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        stopSelf()
        return START_NOT_STICKY
    }

    private var lockAt = 0L
    private var notedAt = 0L
    private val pm: PowerManager? by lazy { getSystemService(POWER_SERVICE) as? PowerManager }
    /** 5.1.2 part 2: the power log's name for this run of the service ("fgs.record/<what started it>"). */
    private var fgsPart: String? = null

    /** What holds the service now (you, Record by itself, a heart test, bed motion, another hold), logged when it changes. */
    private fun why(s: UiState) {
        val w = RecordPlan.why(s.recording, AutoRec.byItself(s.trackStart), Lab.keepAlive, Out.state.sense.bed.on)
        val part = "${PwrPart.FGS_RECORD}/$w"
        if (part == fgsPart) return
        fgsPart?.let { Pwr.off(this, it) }
        Pwr.on(this, part)
        fgsPart = part
    }

    /**
     * Critic C-11: the CPU lock only while one-second rows need it (a recording, a screen-off heart test, bed motion
     * overnight), 10 minutes at a time and renewed from the 1 s tick, so a recording of any length keeps it and a passive
     * hold (Stand-ups, the lights, the TV page, sleep sounds) never keeps the CPU awake.
     */
    private fun cpu(s: UiState) {
        // 5.1.2 part 2: bed motion batched by a wake-up accelerometer (SenseDroid.bedBatched) needs no CPU lock all night
        // 5.1.3: a recording no longer holds it (CpuRule): its rows come with each band packet and each batch of fixes
        if (!CpuRule.needs(Lab.keepAlive, Out.state.sense.bed.on && !SenseDroid.bedBatched)) {
            try { lock?.takeIf { it.isHeld }?.let { Pwr.off(this, PwrPart.WAKE_RECORD); it.release() } } catch (_: Exception) {}
            return
        }
        val l = lock ?: (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AirLive:record")
            .apply { setReferenceCounted(false) }.also { lock = it }
        val now = android.os.SystemClock.elapsedRealtime()
        if (!l.isHeld || now - lockAt >= RecordPlan.LOCK_RENEW_MS) {
            if (!l.isHeld) Pwr.on(this, PwrPart.WAKE_RECORD)
            try { l.acquire(RecordPlan.LOCK_MS) } catch (_: Exception) {}
            lockAt = now
        }
    }

    private fun build(s: UiState): Notification {
        channel(this)
        val fresh = s.connected && s.bpm != null && s.hrStaleS < 5
        val (title, text) = if (Demo.active) System.currentTimeMillis().let { t -> Demo.NOTE_TITLE to Demo.noteText(DemoSurf.now(t), t) } // 5.2 W5: the sample, said so
            else if (!s.recording && Lab.keepAlive) RecordPlan.labText(s.bpm, fresh, Lab.holdName)
            else if (!s.recording) RecordPlan.outText(s.bpm, fresh, Out.holdWords(s) ?: "Air Live")
            else RecordPlan.text(s.bpm, fresh, s.connected || s.device != null, s.trackStats?.distanceM, s.recordS, AutoRec.byItself(s.trackStart))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecordService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val base = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_rec)
            .setContentTitle(title)
            .setContentText(text)
            .setColor(0xFFAC101C.toInt())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
        // 4.3 H4 (status bar chip on Android 16) and H21 (the interval trainer's rounds as a progress bar)
        return if (Demo.active) base else PingDroid.decorate(this, base, s)
    }

    override fun onDestroy() {
        up = false
        main.removeCallbacks(refresh)
        try { lock?.takeIf { it.isHeld }?.let { Pwr.off(this, PwrPart.WAKE_RECORD); it.release() } } catch (_: Exception) {}
        lock = null
        fgsPart?.let { Pwr.off(this, it) }
        fgsPart = null
        super.onDestroy()
    }

    companion object {
        const val ID = 3001
        const val CHANNEL = "recording"
        const val STOP = "app.small.airlive.STOP"

        /** 4.6 Y1: the service runs in the foreground now (the screen-off test checks it each second). */
        @Volatile var up: Boolean = false

        /**
         * Critic C-1: end the service from the app. Once it is in the foreground a stopService is safe; before that (a
         * Stop within a second of Record) a stopService would end the app, so the service is left to see that nothing
         * holds it and stop itself after going foreground (its onStartCommand and its 1 s tick both check).
         */
        fun stop(ctx: Context) {
            if (up) try { ctx.stopService(Intent(ctx, RecordService::class.java)) } catch (_: Exception) {}
        }

        fun channel(ctx: Context) {
            NotificationManagerCompat.from(ctx).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName("Recording").setDescription("Live heart rate while Air Live records with the screen off").setShowBadge(false).build(),
            )
        }
    }
}

/** 3.0 H1: the service's decisions, kept pure so they are tested off the phone. */
object RecordPlan {
    const val CONNECTED_DEVICE = 16 // ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
    const val LOCATION = 8 // ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
    const val MEDIA_PLAYBACK = 2 // ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK

    /** Critic C-11: the CPU lock lasts 10 minutes and is renewed every 5 from the service's 1 s tick. */
    const val LOCK_MS = 10 * 60_000L
    const val LOCK_RENEW_MS = 5 * 60_000L

    /**
     * The foreground service types to start with. Android 14+ refuses a type whose permission is missing:
     * location needs Location. connectedDevice is always allowed: on 14+ the install-time NFC permission satisfies it
     * (critic C-1: never none, a service that cannot go foreground ends the app).
     */
    fun types(sdk: Int, btConnect: Boolean, location: Boolean, media: Boolean = false): Int {
        var t = 0
        if (sdk < 31 || btConnect) t = t or CONNECTED_DEVICE
        if (location) t = t or LOCATION
        // 4.3 H16: sleep sounds playing (its permission is a normal one, granted at install)
        if (media) t = t or MEDIA_PLAYBACK
        return if (t == 0) CONNECTED_DEVICE else t
    }

    /** Critic C-11: the CPU stays awake only for one-second rows: a recording, a screen-off heart test, bed motion. */
    fun needsCpu(recording: Boolean, labTest: Boolean, bedMotion: Boolean): Boolean = recording || labTest || bedMotion

    /** 5.1.2 part 2: the notification's line with the screen off is posted at most this often (once a second on screen). */
    const val NOTE_DARK_MS = 60_000L

    /** 5.1.2 part 2: post the notification now? On screen every second; with the screen off every [NOTE_DARK_MS]. */
    fun noteDue(dark: Boolean, sinceLastMs: Long): Boolean = !dark || sinceLastMs >= NOTE_DARK_MS

    /** 5.1.2 part 2: what holds the record service, for the power log: you, Record by itself, a heart test, bed motion, a hold. */
    fun why(recording: Boolean, byItself: Boolean, labTest: Boolean, bed: Boolean): String = when {
        recording -> if (byItself) PwrPart.WHY_SELF else PwrPart.WHY_YOU
        labTest -> PwrPart.WHY_TEST
        bed -> PwrPart.WHY_BED
        else -> PwrPart.WHY_HOLD
    }

    /** 4.1: a heart test running with the screen off: its name and the live bpm. */
    fun labText(bpm: Int?, fresh: Boolean, name: String): Pair<String, String> =
        (if (fresh && bpm != null) "$bpm bpm · $name" else "$name · waiting for the band's beat") to "Tap Stop to end the test"

    /** 4.3: held by a part outside the app (the TV page, the lights, the wake window, sleep sounds): what holds it. */
    fun outText(bpm: Int?, fresh: Boolean, what: String): Pair<String, String> =
        (if (fresh && bpm != null) "$bpm bpm · $what" else "$what · waiting for the band's beat") to "Tap Stop to end"

    /** Notification title and line: the live bpm, or why there is none, and how far and long; [byItself] = 4.15.2, a walk,
     *  run or ride started it (Record by itself), said first on the line. */
    fun text(bpm: Int?, fresh: Boolean, linked: Boolean, distanceM: Double?, secs: Long, byItself: Boolean = false): Pair<String, String> {
        val title = when {
            fresh && bpm != null -> "$bpm bpm · recording"
            linked -> "Recording · waiting for the band's beat"
            else -> "Recording · band lost, reconnecting"
        }
        val parts = buildList {
            if (byItself) add("Started by itself")
            add(TrackMath.clock(secs))
            if (distanceM != null && distanceM >= 10) add(String.format(Locale.US, "%.2f km", distanceM / 1000))
            add("tap Stop to end")
        }
        return title to parts.joinToString("  ·  ")
    }
}

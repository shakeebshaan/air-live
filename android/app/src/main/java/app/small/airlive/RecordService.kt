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
    private val main = Handler(Looper.getMainLooper())
    private var lock: PowerManager.WakeLock? = null
    private var shown = ""

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission") // notify() is skipped when notifications are not allowed
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = Engine.get(this)
        if (intent?.action == STOP) {
            engine.stopRecord()
            return START_NOT_STICKY
        }
        if (!engine.ui.recording) {
            stopSelf()
            return START_NOT_STICKY
        }
        val types = RecordPlan.types(Build.VERSION.SDK_INT, engine.btConnectAllowed(), engine.locationAllowed())
        if (types == null) {
            engine.screenOffUnavailable("allow Nearby devices or Location for Air Live")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(this, ID, build(engine.ui), types)
        } catch (e: Exception) {
            // Android refused a foreground service (for example a missing permission): keep recording on screen only
            engine.screenOffUnavailable(e.javaClass.simpleName)
            stopSelf()
            return START_NOT_STICKY
        }
        if (lock == null) {
            // the CPU stays awake for the 1-second rows while the screen is off; released on Stop (6 h at most)
            lock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AirLive:record").apply {
                setReferenceCounted(false)
                acquire(6 * 3600_000L)
            }
        }
        main.removeCallbacks(refresh)
        main.postDelayed(refresh, 1_000)
        return START_NOT_STICKY
    }

    private val refresh = object : Runnable {
        @SuppressLint("MissingPermission")
        override fun run() {
            val s = Engine.get(this@RecordService).ui
            if (!s.recording) { stopSelf(); return }
            val n = build(s)
            val key = n.extras.getCharSequence(Notification.EXTRA_TITLE).toString() + n.extras.getCharSequence(Notification.EXTRA_TEXT)
            val nm = NotificationManagerCompat.from(this@RecordService)
            if (key != shown && nm.areNotificationsEnabled()) {
                shown = key
                try { nm.notify(ID, n) } catch (_: SecurityException) {}
            }
            main.postDelayed(this, 1_000)
        }
    }

    private fun build(s: UiState): Notification {
        channel(this)
        val (title, text) = RecordPlan.text(s.bpm, s.connected && s.bpm != null && s.hrStaleS < 5, s.connected || s.device != null, s.trackStats?.distanceM, s.recordS)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecordService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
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
    }

    override fun onDestroy() {
        main.removeCallbacks(refresh)
        try { lock?.takeIf { it.isHeld }?.release() } catch (_: Exception) {}
        lock = null
        super.onDestroy()
    }

    companion object {
        const val ID = 3001
        const val CHANNEL = "recording"
        const val STOP = "app.small.airlive.STOP"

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

    /**
     * The foreground service types to start with. Android 14+ refuses a type whose permission is missing:
     * connectedDevice needs Nearby devices (Bluetooth connect), location needs Location. Null = none allowed on 14+
     * (recording then runs only while the app is on screen). Before 14 a type needs no permission.
     */
    fun types(sdk: Int, btConnect: Boolean, location: Boolean): Int? {
        var t = 0
        if (sdk < 31 || btConnect) t = t or CONNECTED_DEVICE
        if (location) t = t or LOCATION
        if (t == 0) return if (sdk >= 34) null else CONNECTED_DEVICE
        return t
    }

    /** Notification title and line: the live bpm, or why there is none, and how far and long. */
    fun text(bpm: Int?, fresh: Boolean, linked: Boolean, distanceM: Double?, secs: Long): Pair<String, String> {
        val title = when {
            fresh && bpm != null -> "$bpm bpm · recording"
            linked -> "Recording · waiting for the band's beat"
            else -> "Recording · band lost, reconnecting"
        }
        val parts = buildList {
            add(TrackMath.clock(secs))
            if (distanceM != null && distanceM >= 10) add(String.format(Locale.US, "%.2f km", distanceM / 1000))
            add("tap Stop to end")
        }
        return title to parts.joinToString("  ·  ")
    }
}

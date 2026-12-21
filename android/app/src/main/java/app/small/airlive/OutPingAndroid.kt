package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/* Air Live 4.3, fork PINGS: what only the phone can do (notifications, alarms, the voice, sound, the motion sensor). */

object PingDroid {
    val sdk: Int = Build.VERSION.SDK_INT

    const val CH_BRIEF = "brief"
    const val CH_REMIND = "remind"
    const val CH_WAKE = "wake"
    private const val ID_AM = 3401
    private const val ID_PM = 3402
    private const val ID_BED = 3403
    private const val ID_CHARGE = 3404
    private const val ID_WRIST = 3405
    const val ID_WAKE = 3410

    const val BRIEF_AM = "app.small.airlive.ping.AM"
    const val BRIEF_PM = "app.small.airlive.ping.PM"
    const val BEDCHECK = "app.small.airlive.ping.BEDCHECK"
    const val BED = "app.small.airlive.ping.BED"
    const val WAKE_START = "app.small.airlive.ping.WAKE_START"
    const val WAKE_END = "app.small.airlive.ping.WAKE_END"
    const val WAKE_SNOOZE = "app.small.airlive.ping.WAKE_SNOOZE"
    const val TAP_STOP = "app.small.airlive.ping.TAP_STOP"
    const val TAP_SNOOZE = "app.small.airlive.ping.TAP_SNOOZE"
    /** The bedtime plan is worked out again each day at 18:00 (for the bedtime reminder with the app closed). */
    private const val BEDCHECK_AT = 18 * 60

    fun init(app: Context) { try { channels(app) } catch (_: Exception) {} }

    fun channels(ctx: Context) {
        val nm = NotificationManagerCompat.from(ctx)
        nm.createNotificationChannel(NotificationChannelCompat.Builder(CH_BRIEF, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName("Morning brief and evening nudge").setDescription("Readiness, last night and one insight in the morning; the bedtime that clears your sleep debt in the evening").build())
        nm.createNotificationChannel(NotificationChannelCompat.Builder(CH_REMIND, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName("Smart reminders").setDescription("Charge the band, band not on your wrist, time for bed").build())
        nm.createNotificationChannel(NotificationChannelCompat.Builder(CH_WAKE, NotificationManagerCompat.IMPORTANCE_HIGH)
            .setName("Wake window alarm").setDescription("The smart wake window's alarm (its own rising tone)").setSound(null, null).setVibrationEnabled(false).build())
    }

    // ---------------------------------------------------------------- what this phone allows

    fun canExact(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 || try { (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms() } catch (_: Exception) { false }

    fun canFullScreen(ctx: Context): Boolean = Build.VERSION.SDK_INT < 34 || try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).canUseFullScreenIntent() } catch (_: Exception) { false }

    @SuppressLint("NewApi") // guarded by sdk
    fun canPromote(ctx: Context): Boolean = sdk < 36 || try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).canPostPromotedNotifications() } catch (_: Exception) { false }

    fun dnd(ctx: Context): Boolean = try { Nudges.dnd(ctx) } catch (_: Exception) { false }

    private fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
        (sdk < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(ctx: Context, id: Int, n: Notification) {
        if (!canPost(ctx)) return
        // 4.5 U10: one notification a day (the wake alarm and other exempt channels pass)
        if (OneADay.held(ctx, n.channelId) || Demo.holds(n.channelId)) return // 4.14 W5: held back in demo mode (not the wake alarm)
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }

    private fun openApp(ctx: Context, code: Int, action: String) = PendingIntent.getActivity(ctx, code,
        OutGate.mark(ctx, Intent(ctx, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)), PendingIntent.FLAG_IMMUTABLE)

    private fun bcast(ctx: Context, code: Int, action: String) = PendingIntent.getBroadcast(ctx, code,
        Intent(ctx, PingReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Android's own page for a switch this fork needs: "exact" alarms, the "fullscreen" alarm screen, "promote" Live Updates. */
    fun allow(ctx: Context, what: String) {
        val pkg = Uri.parse("package:${ctx.packageName}")
        val tries = when (what) {
            "exact" -> listOf(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg), Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
            "fullscreen" -> listOf(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg), Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
            "promote" -> listOf(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName),
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            else -> listOf(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
        val eng = Engine.peek()
        for (i in tries) {
            if (eng != null) { if (eng.hostTryOpen(i)) return }
            else try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
        }
    }

    // ---------------------------------------------------------------- H4 / H21 on the record service's notification

    private fun roundsOf(s: UiState): Rounds? {
        if (!PingKeys.flag(s.out.prefs, PingKeys.H21, false) || s.recording || !s.lab.running) return null
        return (s.lab.run as? IntervalRun)?.let { RoundsNote.of(it) }
    }

    /** What changes the decorated notification (the record service re-posts when it changes). */
    fun noteKey(s: UiState): String = roundsOf(s)?.let { "${it.progress}/${it.max}/${it.chip}/${it.text}" } ?: ""

    /**
     * H4: on Android 16 a recording or a heart test the wearer started asks to be promoted (a Live Update: the status bar
     * chip with the live bpm). H21: the interval trainer's rounds as a segmented progress bar (Android 16) or a plain
     * progress bar (older phones), the current round in the chip. Anything else: the notification as it was.
     */
    @SuppressLint("NewApi") // every SDK 36 call is behind sdk >= 36
    fun decorate(ctx: Context, base: Notification, s: UiState): Notification {
        val rounds = roundsOf(s)
        val userStarted = s.recording || (s.lab.running && Lab.keepAlive)
        val promote = sdk >= 36 && userStarted && (rounds != null || PingKeys.flag(s.out.prefs, PingKeys.H4, false))
        if (rounds == null && !promote) return base
        return try {
            val b = Notification.Builder.recoverBuilder(ctx, base)
            if (rounds != null) {
                b.setContentTitle(rounds.title).setContentText(rounds.text)
                if (sdk >= 36) {
                    val st = Notification.ProgressStyle().setStyledByProgress(true).setProgress(rounds.progress)
                    rounds.segs.forEach { sg -> st.addProgressSegment(Notification.ProgressStyle.Segment(sg.secs).setColor(if (sg.work) WORK else REST)) }
                    rounds.points.forEach { p -> st.addProgressPoint(Notification.ProgressStyle.Point(p).setColor(POINT)) }
                    b.setStyle(st)
                } else b.setProgress(rounds.max, rounds.progress, false)
            }
            if (promote) {
                val fresh = s.connected && s.bpm != null && s.hrStaleS < 5
                (rounds?.chip ?: LiveNote.chip(s.bpm, fresh))?.let { b.setShortCriticalText(it) }
                b.addExtras(Bundle().apply { putBoolean(LiveNote.PROMOTE_EXTRA, true) })
            }
            b.build()
        } catch (_: Exception) { base }
    }

    private const val WORK = 0xFFC4302B.toInt()
    private const val REST = 0xFF2F86BF.toInt()
    private const val POINT = 0xFF5B6575.toInt()

    // ---------------------------------------------------------------- H9 the voice

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var waiting: String? = null
    private var focus: AudioFocusRequest? = null

    private val speech: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    /** Speak one line with the phone's own voice; music ducks while it speaks. */
    fun say(ctx: Context, line: String) {
        if (Demo.active) return // 4.14 W5: the voice says no real number in demo mode
        val t = tts
        if (t == null) {
            waiting = line
            tts = TextToSpeech(ctx.applicationContext) { st ->
                ttsReady = st == TextToSpeech.SUCCESS
                val e = tts ?: return@TextToSpeech
                if (!ttsReady) { Out.set { it.copy(ping = it.ping.copy(voiceOk = false)) }; return@TextToSpeech }
                val ok = try { e.setLanguage(Locale.getDefault()) >= TextToSpeech.LANG_AVAILABLE } catch (_: Exception) { false }
                if (!ok) e.language = Locale.UK
                e.setAudioAttributes(speech)
                e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) = release(ctx)
                    @Deprecated("Deprecated in Java") override fun onError(id: String?) = release(ctx)
                })
                waiting?.let { w -> waiting = null; speakNow(ctx, e, w) }
            }
            return
        }
        if (ttsReady) speakNow(ctx, t, line) else waiting = line
    }

    private fun speakNow(ctx: Context, t: TextToSpeech, line: String) {
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(speech).build()
            focus = r
            am.requestAudioFocus(r)
        } catch (_: Exception) {}
        t.speak(line, TextToSpeech.QUEUE_FLUSH, null, "coach")
    }

    private fun release(ctx: Context) {
        val r = focus ?: return
        focus = null
        try { (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(r) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- H10 / H13 notifications

    fun remind(ctx: Context, r: Remind) {
        channels(ctx)
        val n = NotificationCompat.Builder(ctx, CH_REMIND).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle(r.title).setContentText(r.text).setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openApp(ctx, 51, PingActions.TODAY)).build()
        post(ctx, if (r.kind == RemindKind.CHARGE) ID_CHARGE else ID_WRIST, n)
    }

    private fun postBrief(ctx: Context, id: Int, b: BriefText, open: String, ch: String = CH_BRIEF) {
        channels(ctx)
        val n = NotificationCompat.Builder(ctx, ch).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle(b.title).setContentText(b.text).setStyle(NotificationCompat.BigTextStyle().bigText(b.text))
            .setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(openApp(ctx, 50 + id % 10, open)).build()
        post(ctx, id, n)
    }

    /** Post the morning brief or the evening nudge from the app's state now (the alarms and the screens' "Show one now"). */
    fun brief(ctx: Context, morning: Boolean, s: UiState) {
        val zone = ZoneId.systemDefault()
        val today = DayClock.today(java.time.Clock.system(zone)) // 6.0 C-61: the day the screens show, by the day's end
        val ins = s.insight
        if (morning) {
            // round 7 P-110: while the morning ratings are due, the brief holds the readiness score back
            val rate = Brief.rateFirst(s.out, ins?.readiness, System.currentTimeMillis(), zone, ins?.year) // round 8 C-176
            val b = Brief.morning(ins, ins?.let { Brief.lastNight(it.year, today) }, zone, rate)
                ?: BriefText("Morning brief", "Readiness needs 7 nights of your band's HRV or resting heart rate; last night shows once Google Health syncs it.")
            postBrief(ctx, ID_AM, b, PingActions.TODAY)
        } else {
            val ns = ins?.let { Brief.planNights(it.year, today, s.out.tags.tags.keys) }.orEmpty() // 6.0 C-76
            // round 5 C-114: tonight's one plan (the alarm when due within 20 h), as Tonight and Sleep debt show it
            val plan = Brief.tonight(s, today, System.currentTimeMillis(), zone)
            postBrief(ctx, ID_PM, Brief.evening(plan, ns.size), PingActions.DEBT)
        }
    }

    /** The alarms' work with the app maybe closed: start the engine, wait (8 s at most) for the insights from the kept
     *  days, then post. */
    suspend fun fromAlarm(ctx: Context, action: String) {
        val eng = withContext(Dispatchers.Main) { Engine.get(ctx) }
        withTimeoutOrNull(8_000) { while (eng.ui.ins == null) delay(250) }
        withContext(Dispatchers.Main) {
            val s = eng.ui
            val zone = ZoneId.systemDefault()
            val ins = s.insight
            // round 5 C-61 / C-114: the app's day (by the day's end) and tonight's one plan
            val today = DayClock.today(java.time.Clock.system(zone))
            val ns = ins?.let { Brief.planNights(it.year, today, s.out.tags.tags.keys) }.orEmpty() // 6.0 C-76
            val plan = Brief.tonight(s, today, System.currentTimeMillis(), zone)
            when (action) {
                BRIEF_AM -> {
                    // round 7 C-148: an alarm armed for a later time (a new phone alarm moved the brief) after today's
                    // brief went out sends nothing: one morning brief a day
                    val day = java.time.LocalDate.now(zone)
                    val sentOn = Out.state.prefs[PingKeys.H10_AM_SENT]?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
                    if (Brief.amDue(sentOn, day)) {
                        // round 6 C-148: today's morning brief is done (posted or not), so the re-arm below waits for tomorrow's
                        Out.setPref(PingKeys.H10_AM_SENT, day.toString())
                        // round 7 P-110: while the morning ratings are due, the brief holds the readiness score back
                        val rate = Brief.rateFirst(s.out, ins?.readiness, System.currentTimeMillis(), zone, ins?.year) // round 8 C-176
                        Brief.morning(ins, ins?.let { Brief.lastNight(it.year, DayClock.today(java.time.Clock.system(zone))) }, zone, rate)?.let { postBrief(ctx, ID_AM, it, PingActions.TODAY) }
                    }
                }
                BRIEF_PM -> postBrief(ctx, ID_PM, Brief.evening(plan, ns.size), PingActions.DEBT)
                BED -> plan?.let { postBrief(ctx, ID_BED, Brief.bedNudge(it), PingActions.DEBT, CH_REMIND) }
            }
            if (plan != null) Out.set { it.copy(ping = it.ping.copy(bed = plan, bedNights = ns.size)) }
            armDaily(ctx, Out.state.prefs, plan)
        }
    }

    /** H10 / H13: the morning brief, the evening nudge, the bedtime reminder and its daily re-plan, each an inexact alarm
     *  (it may come a few minutes late while the phone dozes; no exact-alarm permission). */
    fun armDaily(ctx: Context, p: Map<String, String>, plan: BedPlan?) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        // round 6 C-148: today's morning brief, not out yet, is never pushed to tomorrow by a re-arm
        val amSent = p[PingKeys.H10_AM_SENT]?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        fun set(code: Int, action: String, on: Boolean, at: Int?) {
            val pi = bcast(ctx, code, action)
            try {
                val t = at?.let { if (action == BRIEF_AM) Brief.amNext(now, it, zone, amSent) else Brief.nextAt(now, it, zone) }
                if (!on || t == null) am.cancel(pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            } catch (_: Exception) {}
        }
        set(41, BRIEF_AM, PingKeys.flag(p, PingKeys.H10_AM, false), PingKeys.amAt(p, plan)) // round 5 C-61: after your usual wake
        set(42, BRIEF_PM, PingKeys.flag(p, PingKeys.H10_PM, false), PingKeys.int(p, PingKeys.H10_PM_AT, PingKeys.PM_DEFAULT))
        val bed = PingKeys.flag(p, PingKeys.H13_BED, false)
        set(43, BEDCHECK, bed, BEDCHECK_AT)
        set(44, BED, bed && plan != null, plan?.let { it.bedMin - 15 })
    }

    // ---------------------------------------------------------------- H15 the wake window

    fun armWake(ctx: Context, start: Long, end: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(end, openApp(ctx, 48, PingActions.DEBT)), bcast(ctx, 46, WAKE_END))
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, start, bcast(ctx, 45, WAKE_START))
        } catch (_: SecurityException) {
            Out.set { it.copy(ping = it.ping.copy(exact = false)) }
        }
    }

    fun snoozeTo(ctx: Context, to: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try { am.setAlarmClock(AlarmManager.AlarmClockInfo(to, openApp(ctx, 48, PingActions.DEBT)), bcast(ctx, 47, WAKE_SNOOZE)) } catch (_: SecurityException) {}
    }

    fun disarmWake(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        listOf(45 to WAKE_START, 46 to WAKE_END, 47 to WAKE_SNOOZE).forEach { (c, a) -> try { am.cancel(bcast(ctx, c, a)) } catch (_: Exception) {} }
        try { NotificationManagerCompat.from(ctx).cancel(ID_WAKE) } catch (_: Exception) {}
    }

    /** The alarm: a full-screen notification (the alarm screen over the lock screen where Android allows it), the rising
     *  tone made in code at the alarm volume, and a slow vibration. */
    fun ring(ctx: Context, why: WakeWhy, at: Long) {
        notifyRing(ctx, why, at)
        startTone(ctx)
        if (Engine.peek()?.isVisible() == true) try { ctx.startActivity(Intent(ctx, WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    /** The alarm's notification. 4.9 P16: while a wake mission holds Stop back, it has no Stop action, only the screen. */
    private fun notifyRing(ctx: Context, why: WakeWhy, at: Long) {
        channels(ctx)
        val title = when (why) {
            WakeWhy.LIGHT -> "Light moment at ${hm(at)}"
            WakeWhy.END -> "Your wake window ends now"
            WakeWhy.SNOOZE -> "Snooze over"
            WakeWhy.PROOF -> "Still near your overnight middle"
        }
        val pending = BedsideAlarm.pendingWords()
        val screen = PendingIntent.getActivity(ctx, 49, Intent(ctx, WakeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(ctx, CH_WAKE).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle(title).setContentText(pending ?: "Stop, or snooze 9 minutes").setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX).setOngoing(true).setContentIntent(screen).setOnlyAlertOnce(true)
        if (pending == null) b.addAction(0, "Stop", bcast(ctx, 52, TAP_STOP))
        b.addAction(0, "Snooze 9 min", bcast(ctx, 53, TAP_SNOOZE))
        if (canFullScreen(ctx)) b.setFullScreenIntent(screen, true)
        post(ctx, ID_WAKE, b.build())
    }

    /** 4.9 P16: the ringing alarm's notification again (the 10-minute plain Stop puts its Stop action back). */
    fun repostRing(ctx: Context) {
        val w = Out.state.ping.wake ?: return
        val why = w.ringing ?: return
        notifyRing(ctx, why, w.lightAt ?: System.currentTimeMillis())
    }

    /** Stop the tone, the vibration and the alarm notification. */
    fun silence(ctx: Context) {
        tone?.stopIt(); tone = null
        try { Buzz.vibrator(ctx).cancel() } catch (_: Exception) {}
        try { NotificationManagerCompat.from(ctx).cancel(ID_WAKE) } catch (_: Exception) {}
    }

    private var tone: Loop? = null

    @Suppress("DEPRECATION") // vibrate(effect, attributes) keeps the alarm's vibration through Do Not Disturb's alarm rule
    private fun startTone(ctx: Context) {
        if (tone != null) return
        val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        tone = Loop(alarm, AlarmSynth.RATE, { AlarmSynth.phrase() }, { ms -> AlarmSynth.ramp(ms) }).also { it.start() }
        try { Buzz.vibrator(ctx).vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 1500), 0), alarm) } catch (_: Exception) {}
    }

    private fun hm(t: Long): String { val z = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()); return String.format(Locale.US, "%02d:%02d", z.hour, z.minute) }

    // ---------------------------------------------------------------- H15 phone motion

    private var sensing = false
    private var lastA: Float? = null
    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val a = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
            val prev = lastA
            lastA = a
            if (prev != null && abs(a - prev) > WakeDetector.MOVE_MS2) Pings.moved(System.currentTimeMillis())
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    /** The accelerometer at its slow rate while the wake window is armed. */
    fun motion(ctx: Context, on: Boolean) {
        if (on == sensing) return
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        if (on) {
            val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            sensing = sm.registerListener(listener, acc, SensorManager.SENSOR_DELAY_NORMAL)
        } else {
            try { sm.unregisterListener(listener) } catch (_: Exception) {}
            sensing = false
            lastA = null
        }
    }

    // ---------------------------------------------------------------- H16 the sleep sounds

    private var player: Loop? = null
    private var focusSounds: AudioFocusRequest? = null

    fun play(ctx: Context, kind: SleepSound) {
        stopPlay()
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(media)
                .setOnAudioFocusChangeListener { ch -> if (ch == AudioManager.AUDIOFOCUS_LOSS) Out.cmd(OutCmd.Ping(PingCmd.SoundsStop)) }.build()
            focusSounds = r
            am.requestAudioFocus(r)
        } catch (_: Exception) {}
        val synth = SleepSynth(kind, seed = System.nanoTime())
        val block = ShortArray(SleepSynth.RATE / 10)
        player = Loop(media, SleepSynth.RATE, { synth.fill(block); block }, { ms -> (ms / 3000f).coerceIn(0f, 1f) }).also { it.start() }
        appCtx = ctx.applicationContext
    }

    private var appCtx: Context? = null

    fun volume(v: Float) { player?.gain = v }

    fun stopPlay() {
        player?.stopIt(); player = null
        val r = focusSounds ?: return
        focusSounds = null
        try { (appCtx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.abandonAudioFocusRequest(r) } catch (_: Exception) {}
    }

    /** Start the record service again so it takes the media playback type while the sounds play. */
    fun refreshService(ctx: Context) {
        if (!Out.keepAlive && Engine.peek()?.ui?.recording != true) return
        try { ContextCompat.startForegroundService(ctx, Intent(ctx, RecordService::class.java)) } catch (_: Exception) {}
    }

    /** A sound streamed on its own thread: [next] gives each block, [ramp] the volume by milliseconds since start, times [gain]. */
    private class Loop(private val attrs: AudioAttributes, private val rate: Int, private val next: () -> ShortArray, private val ramp: (Long) -> Float) : Thread("airlive-sound") {
        @Volatile private var run = true
        @Volatile var gain = 1f

        fun stopIt() { run = false; interrupt() }

        override fun run() {
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val track = try {
                AudioTrack.Builder().setAudioAttributes(attrs)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(min, rate / 2)).build()
            } catch (_: Exception) { return }
            try {
                track.setVolume(0f)
                track.play()
                val t0 = SystemClock.elapsedRealtime()
                while (run) {
                    track.setVolume((ramp(SystemClock.elapsedRealtime() - t0) * gain).coerceIn(0f, 1f))
                    val b = next()
                    if (track.write(b, 0, b.size) < 0) break
                }
            } catch (_: Exception) {
            } finally {
                try { track.pause(); track.flush(); track.release() } catch (_: Exception) {}
            }
        }
    }
}

/** H10, H13, H15: the briefs', reminders' and wake window's alarms, and the alarm notification's Stop and Snooze. */
class PingReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val ctx = c.applicationContext
        Pwr.ran(ctx, PwrPart.RCV_PING, 0)
        when (val a = i.action) {
            PingDroid.BRIEF_AM, PingDroid.BRIEF_PM, PingDroid.BED, PingDroid.BEDCHECK -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try { PingDroid.fromAlarm(ctx, a) } catch (_: Exception) {} finally { pending.finish() }
                }
            }
            PingDroid.WAKE_START -> {
                // the window opens: the engine (and with it the hold and the band link) comes back if Android had stopped it
                val eng = Engine.get(ctx)
                if (Out.state.ping.wake != null) { eng.linkNow(user = true); Out.recheck() }
            }
            PingDroid.WAKE_END, PingDroid.WAKE_SNOOZE -> {
                Engine.get(ctx)
                Pings.ring(if (a == PingDroid.WAKE_END) WakeWhy.END else WakeWhy.SNOOZE, System.currentTimeMillis())
            }
            PingDroid.TAP_STOP -> { Engine.get(ctx); Out.cmd(OutCmd.Ping(PingCmd.WakeOff)) }
            PingDroid.TAP_SNOOZE -> { Engine.get(ctx); Out.cmd(OutCmd.Ping(PingCmd.WakeSnooze)) }
        }
    }
}

/** H15: the alarm screen over the lock screen: the time, why it rings, Stop and Snooze 9 minutes. */
class WakeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        val eng = Engine.get(this)
        setContent {
            // 5.0: the app's stored look here too (the type and shape tokens are one for the whole process)
            AirTheme(true, sun = Sunlight.on(eng.ui.out), look = eng.ui.settings.look) { // round 6 C-110
                val w = eng.ui.out.ping.wake
                if (w == null) LaunchedEffect(Unit) { finish() }
                AlarmScreen(w, System.currentTimeMillis(), onStop = { Out.cmd(OutCmd.Ping(PingCmd.WakeOff)); finish() },
                    onSnooze = { Out.cmd(OutCmd.Ping(PingCmd.WakeSnooze)); finish() }, mission = eng.ui.out.bedside.mission)
            }
        }
    }
}

/** The alarm screen's face (also rendered in the tests). */
@Composable
fun AlarmScreen(w: WakeUi?, now: Long, onStop: () -> Unit, onSnooze: () -> Unit, live: Boolean = true, mission: MissionUi? = null) {
    var t by remember { mutableLongStateOf(now) }
    // 5.1.3: the clock ticks only while the alarm screen is on show (it went on after the screen went off)
    val started = if (live) rememberStarted() else false
    if (live) LaunchedEffect(started) { t = System.currentTimeMillis(); if (started) while (true) { delay(1000); t = System.currentTimeMillis() } }
    val z = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())
    Box(Modifier.fillMaxSize().background(air.bg).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            T(String.format(Locale.US, "%02d:%02d", z.hour, z.minute), AirType.hero, align = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            val why = when (w?.ringing) {
                WakeWhy.LIGHT -> "Light moment at " + w.lightAt?.let { l -> Instant.ofEpochMilli(l).atZone(ZoneId.systemDefault()).let { String.format(Locale.US, "%02d:%02d", it.hour, it.minute) } }
                WakeWhy.END -> "Your wake window ends now"
                WakeWhy.SNOOZE -> "Snooze over"
                WakeWhy.PROOF -> "Wake proof"
                null -> "Wake window"
            }
            T(why, AirType.titleM, align = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Note(when (w?.ringing) {
                WakeWhy.LIGHT -> "Your heart rose above its overnight low with the phone moving."
                WakeWhy.PROOF -> "Since you stopped the alarm, your heart has stayed near its overnight middle and the phone has not moved for ${ProofWatch.STILL_MS / 60_000} minutes."
                else -> "The window's last minute: the alarm rings whatever the band saw."
            })
            Spacer(Modifier.height(32.dp))
            // 4.9 P16: while a wake mission runs, its progress stands where Stop was
            if (mission != null && !mission.canStop) MissionBlock(mission)
            else {
                mission?.let { m -> Missions.stopNote(m)?.let { Note(it); Spacer(Modifier.height(12.dp)) } }
                FilledButton("Stop", modifier = Modifier.fillMaxWidth(), onClick = onStop)
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton("Snooze 9 min", modifier = Modifier.fillMaxWidth(), onClick = onSnooze)
        }
    }
}

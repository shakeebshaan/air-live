package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.ZoneId

/*
 * Air Live 3.2: the nudges that reach the wearer with Air Live closed: L1 still alert, L3 the circuit hour, L8 the
 * walk after a meal, L9 the eating window, E18 the calm before a meeting. One inexact alarm that may fire in Doze
 * (setAndAllowWhileIdle: no exact-alarm permission) wakes [NudgeReceiver] at the earliest due one; it checks, posts
 * and sets the next. Activity Recognition's "still" and "moving" arrive through DoingReceiver and move the still
 * alert's time. Nothing leaves the phone.
 */

/**
 * L2's hook. The still alert asks the band to buzz too (BandBuzzer, off by default, with its own switch and safety
 * rules). The phone's own buzz always carries the alert.
 */
interface BandBuzz {
    fun buzz(ctx: Context): Boolean
}

object NoBandBuzz : BandBuzz {
    override fun buzz(ctx: Context) = false
}

/** The phone's vibration for each alert: each has its own feel, so it can be told apart in a pocket. */
object Buzz {
    /** L1: two taps and a long one ("get up"). */
    val STILL = longArrayOf(0, 90, 110, 90, 110, 420)
    /** L7: three quick taps = above the fat-burn band, ease off. */
    val ABOVE = longArrayOf(0, 60, 80, 60, 80, 60)
    /** L7: one long = below it, pick it up. */
    val BELOW = longArrayOf(0, 380)
    /** A8: three firm pulses. */
    val HEART = longArrayOf(0, 220, 120, 220, 120, 220)
    /** L3: end of a set. */
    val SET = longArrayOf(0, 120, 90, 260)
    /** L3, L8, L9, E18: a gentle double tap. */
    val NUDGE = longArrayOf(0, 140, 100, 140)
    /** 6.0.2: three long ones: the Safety check-in. */
    val SAFE = longArrayOf(0, 420, 160, 420, 160, 420)

    fun play(ctx: Context, pattern: LongArray) {
        try { vibrator(ctx).vibrate(VibrationEffect.createWaveform(pattern, -1)) } catch (_: Exception) {}
    }

    /** 4.2 G18: a pattern with its own strengths where the phone can set them (else the plain on / off pattern). */
    fun play(ctx: Context, pattern: LongArray, amps: IntArray?) {
        try {
            val v = vibrator(ctx)
            if (amps != null && amps.size == pattern.size && v.hasAmplitudeControl()) v.vibrate(VibrationEffect.createWaveform(pattern, amps, -1))
            else v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) {}
    }

    fun vibrator(ctx: Context): Vibrator = if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
}

/** What the nudges keep in the app's private storage (settings in preferences, logs as small CSV files). */
class NudgeStore(private val ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("airlive", Context.MODE_PRIVATE)
    val dir = File(ctx.filesDir, "burn").apply { mkdirs() }

    var still: StillCfg
        get() = StillCfg.parse(prefs.getString("still", null))
        set(v) = prefs.edit().putString("still", v.line()).apply()
    var plan: Plan
        get() = Plan.parse(prefs.getString("plan", null)) ?: Plan.DEFAULT
        set(v) = prefs.edit().putString("plan", v.line()).apply()
    var meals: MealCfg
        get() = MealCfg.parse(prefs.getString("meals", null))
        set(v) = prefs.edit().putString("meals", v.line()).apply()
    var fast: FastCfg
        get() = FastCfg.parse(prefs.getString("fast", null))
        set(v) = prefs.edit().putString("fast", v.line()).apply()
    var alerts: AlertCfg
        get() = AlertCfg.parse(prefs.getString("alerts", null))
        set(v) = prefs.edit().putString("alerts", v.line()).apply()
    var band: BurnBand
        get() = BurnBand.parse(prefs.getString("burnBand", null))
        set(v) = prefs.edit().putString("burnBand", v.line()).apply()
    var coach: Boolean
        get() = prefs.getBoolean("coach", false)
        set(v) = prefs.edit().putBoolean("coach", v).apply()
    var target: Double?
        get() = prefs.getFloat("target", 0f).takeIf { it > 0f }?.toDouble()
        set(v) = prefs.edit().putFloat("target", v?.toFloat() ?: 0f).apply()
    /** When the still stretch started again after steps were seen (0 = not since the last activity change). */
    var stillRestart: Long
        get() = prefs.getLong("stillRestart", 0)
        set(v) = prefs.edit().putLong("stillRestart", v).apply()
    var lastStillAlert: Long
        get() = prefs.getLong("lastStillAlert", 0)
        set(v) = prefs.edit().putLong("lastStillAlert", v).apply()
    /** 5.1.3: the last still check's "look again at" ([stillNextAt]) and the stretch it was for ([stillNextFor], its start). */
    var stillNextAt: Long
        get() = prefs.getLong("stillNextAt", 0)
        set(v) = prefs.edit().putLong("stillNextAt", v).apply()
    var stillNextFor: Long
        get() = prefs.getLong("stillNextFor", 0)
        set(v) = prefs.edit().putLong("stillNextFor", v).apply()
    /** The band's Health Connect source (saved by the app on each read), for the background step check. */
    var bandSource: String?
        get() = prefs.getString("bandSource", null)
        set(v) = prefs.edit().putString("bandSource", v).apply()
    /** Each source's last handled nudge time, so a late alarm never posts one twice. */
    fun handled(key: String): Long = prefs.getLong("done_$key", 0)
    fun setHandled(key: String, t: Long) = prefs.edit().putLong("done_$key", t).apply()

    private fun f(name: String) = File(dir, name)

    @Synchronized
    fun append(name: String, line: String) {
        try { f(name).zAppend(line + "\n") } catch (_: Exception) {}
    }

    @Synchronized
    fun lines(name: String): List<String> = try { f(name).takeIf { it.exists() }?.zLines().orEmpty() } catch (_: Exception) { emptyList() }

    fun runs() = lines("circuits.csv").mapNotNull(CircuitRun::parse)
    fun nudged() = lines("nudged.csv").mapNotNull(Nudged::parse)
    fun mealTaps() = lines("meals.csv").mapNotNull { it.trim().toLongOrNull() }
    fun fasts() = lines("fasting.csv").mapNotNull(FastMark::parse)
    fun food() = lines("food.csv").mapNotNull { l -> l.split(',').takeIf { it.size >= 2 }?.let { p -> p[0].toLongOrNull()?.let { t -> p[1].toIntOrNull()?.let { t to it } } } }
    fun weighs() = lines("weights.csv").mapNotNull { l -> l.split(',').takeIf { it.size >= 2 }?.let { p -> p[0].toLongOrNull()?.let { t -> p[1].toDoubleOrNull()?.let { t to it } } } }
}

object Nudges {
    const val CH_STILL = "still"
    const val CH_HEART = "heart"
    const val CH_NUDGE = "nudges"
    const val CH_SAFETY = "safety"
    const val ID_STILL = 3201
    const val ID_HEART = 3202
    const val ID_NUDGE = 3203
    /** 6.0.2: every Safety note's own id, so no other nudge takes the question's place (3204 to 3206: the trail's). */
    const val ID_SAFETY = 3207
    const val CHECK = "app.small.airlive.CHECK"
    const val SNOOZE = "app.small.airlive.SNOOZE"
    const val SAFE_OK = "app.small.airlive.SAFE_OK"
    const val OPEN_CIRCUIT = "app.small.airlive.CIRCUIT"
    const val OPEN_BURN = "app.small.airlive.BURN"
    const val OPEN_CALM = "app.small.airlive.CALM"
    const val OPEN_PHONE = "app.small.airlive.PHONE"
    const val OPEN_MAP = "app.small.airlive.MAP"

    /** L2: the band's buzz (off until switched on under Move reminder). */
    var band: BandBuzz = BandBuzzer

    /** Each kind on its own channel, so the wearer (or an app that forwards notifications) can treat it apart. */
    fun channels(ctx: Context) {
        val nm = NotificationManagerCompat.from(ctx)
        val sound = Uri.parse("android.resource://${ctx.packageName}/${R.raw.nudge}")
        val aa = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CH_STILL, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Still alert")
                .setDescription("Still too long: get up for a circuit or a short walk").setVibrationEnabled(true).setVibrationPattern(Buzz.STILL)
                .setSound(sound, aa).build(),
        )
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CH_HEART, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Heart alerts")
                .setDescription("The band's heart rate high while still, under your floor, or out of your zone").setVibrationEnabled(true)
                .setVibrationPattern(Buzz.HEART).setSound(sound, aa).build(),
        )
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CH_NUDGE, NotificationManagerCompat.IMPORTANCE_DEFAULT).setName("Move nudges")
                .setDescription("Circuit hour, walk after a meal, eating window, calm before a meeting").setVibrationEnabled(true)
                .setVibrationPattern(Buzz.NUDGE).setSound(sound, aa).build(),
        )
        nm.createNotificationChannel(
            NotificationChannelCompat.Builder(CH_SAFETY, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Safety check-in")
                .setDescription("Asks if you are OK when you stop during a recording. Switched off, it cannot ask and no text goes").setVibrationEnabled(true)
                .setVibrationPattern(Buzz.SAFE).setSound(sound, aa).build(),
        )
    }

    fun dnd(ctx: Context): Boolean {
        val f = (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).currentInterruptionFilter
        return f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    private fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    private fun activity(ctx: Context, code: Int, action: String) = PendingIntent.getActivity(
        ctx, code, OutGate.mark(ctx, Intent(ctx, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)), PendingIntent.FLAG_IMMUTABLE,
    )

    /** Posts [b]; true = really posted. */
    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(ctx: Context, id: Int, b: NotificationCompat.Builder): Boolean {
        if (!canPost(ctx)) return false
        // 4.5 U10: one notification a day (heart alerts pass: OneADay exempts their channel)
        val n = b.build()
        if (OneADay.held(ctx, n.channelId) || Demo.holds(n.channelId)) return false // 4.14 W5: held back in demo mode
        return try { NotificationManagerCompat.from(ctx).notify(id, n); true } catch (_: SecurityException) { false }
    }

    /** L1: the still alert: its own channel, buzz and sound; Snooze 15 min and Start circuit. */
    fun stillAlert(ctx: Context, mins: Int) {
        channels(ctx)
        val snooze = PendingIntent.getBroadcast(ctx, 11, Intent(ctx, NudgeReceiver::class.java).setAction(SNOOZE), PendingIntent.FLAG_IMMUTABLE)
        post(
            ctx, ID_STILL,
            NotificationCompat.Builder(ctx, CH_STILL).setSmallIcon(R.drawable.ic_still).setColor(0xFFECE4D4.toInt())
                .setContentTitle("Still for $mins minutes").setContentText("Get up: a circuit or 2 minutes of walking")
                .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
                .setVibrate(Buzz.STILL).setContentIntent(activity(ctx, 12, OPEN_BURN))
                .addAction(0, "Snooze 15 min", snooze).addAction(0, "Start circuit", activity(ctx, 13, OPEN_CIRCUIT)),
        )
        try { band.buzz(ctx.applicationContext) } catch (_: Exception) {}
    }

    fun cancelStill(ctx: Context) = try { NotificationManagerCompat.from(ctx).cancel(ID_STILL) } catch (_: Exception) {}

    /**
     * A8: a heart alert (only while the band's live link runs: Air Live open or recording). Round 7 C-164: its only buzz is
     * the heart channel's own vibration ([channels]), so Do Not Disturb silences the buzz with the sound; nothing vibrates
     * the phone directly for it.
     */
    fun heartAlert(ctx: Context, title: String, text: String) {
        channels(ctx)
        post(
            ctx, ID_HEART,
            NotificationCompat.Builder(ctx, CH_HEART).setSmallIcon(R.drawable.ic_rec).setColor(0xFFAC101C.toInt()).setContentTitle(title).setContentText(text)
                .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
                .setVibrate(Buzz.HEART).setContentIntent(activity(ctx, 14, Intent.ACTION_MAIN)),
        )
    }

    /** L3 / L8 / L9 / E18: a gentle nudge, with one action. */
    fun nudge(ctx: Context, title: String, text: String, action: String? = null, actionText: String? = null, open: String = OPEN_BURN) {
        channels(ctx)
        val b = NotificationCompat.Builder(ctx, CH_NUDGE).setSmallIcon(R.drawable.ic_still).setColor(0xFFECE4D4.toInt()).setContentTitle(title).setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setAutoCancel(true).setVibrate(Buzz.NUDGE).setContentIntent(activity(ctx, 15, open))
        if (action != null && actionText != null) b.addAction(0, actionText, activity(ctx, 16, action))
        post(ctx, ID_NUDGE, b)
    }

    // ------------------------------------------------------------ 6.0.2: the Safety check-in (D21)

    /**
     * A note of the Safety check-in; a tap opens the Record page. The [question] has an I'm OK button that works from the lock
     * screen and stays until it is answered, dropped or replaced by what came of the text. True = really shown.
     */
    fun safety(ctx: Context, title: String, text: String, question: Boolean = false): Boolean {
        val shown = try {
            channels(ctx)
            val b = NotificationCompat.Builder(ctx, CH_SAFETY).setSmallIcon(R.drawable.ic_still).setColor(0xFFECE4D4.toInt()).setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(!question).setVibrate(Buzz.SAFE).setContentIntent(activity(ctx, 17, OPEN_MAP))
            if (question) b.setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(0, "I'm OK", PendingIntent.getBroadcast(ctx, 18, Intent(ctx, NudgeReceiver::class.java).setAction(SAFE_OK), PendingIntent.FLAG_IMMUTABLE))
            canSafety(ctx) && post(ctx, ID_SAFETY, b)
        } catch (_: Exception) { false }
        if (!shown) dropQuestion(ctx)
        return shown
    }

    /** Can a Safety note be shown now? */
    fun canSafety(ctx: Context): Boolean = try {
        canShow(canPost(ctx), NotificationManagerCompat.from(ctx).getNotificationChannel(CH_SAFETY)?.importance)
    } catch (_: Exception) { false }

    /** Notifications [allowed], and the channel not switched off ([importance] null = not made yet: it starts high). */
    fun canShow(allowed: Boolean, importance: Int?): Boolean = allowed && importance != NotificationManagerCompat.IMPORTANCE_NONE

    /** Takes the question away; a note without its button (what came of a text, waiting for GPS) stays. */
    fun dropQuestion(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val there = try { nm.activeNotifications.firstOrNull { it.id == ID_SAFETY } } catch (_: Exception) { null } // not known = it goes
        if (there == null || !there.notification.actions.isNullOrEmpty()) try { nm.cancel(ID_SAFETY) } catch (_: Exception) {}
    }

    /** The question's button: the page's own I'm OK ([trail] = the live engine; none = the app was ended), and the note goes. */
    fun safeOk(trail: ((TrailCmd) -> Unit)?, drop: () -> Unit) {
        trail?.invoke(TrailCmd.SafeOk)
        drop()
    }

    /** Activity Recognition (or the app's own guess) saw a change: move the still alert's time and set the alarm again. */
    fun onDoing(ctx: Context, marks: List<DoingMark>) {
        val last = marks.maxByOrNull { it.t } ?: return
        val st = NudgeStore(ctx)
        st.stillRestart = 0
        if (last.what != Doing.STILL) cancelStill(ctx)
        arm(ctx)
    }

    /** The next due time of every nudge source, earliest first (epoch ms); null when none is due. */
    fun next(ctx: Context, now: Long = System.currentTimeMillis()): Long? = due(ctx, now).values.filter { it > now }.minOrNull()

    /** Each source's next time. */
    fun due(ctx: Context, now: Long): Map<String, Long> {
        val st = NudgeStore(ctx)
        val zone = ZoneId.systemDefault()
        val out = HashMap<String, Long>()
        stillDue(ctx, st, now)?.let { out["still"] = it }
        val plan = st.plan
        if (plan.hourly) nextHour(now, plan.fromH, plan.toH, zone)?.let { out["circuit"] = it }
        BurnMath.nextMealNudge(st.mealTaps(), st.meals, now, zone)?.let { out["meal"] = it }
        BurnMath.nextWindowNudge(st.fast, now, zone)?.let { out["window"] = it.first }
        MeetCalm.nextReminder(ctx, now)?.let { out["calm"] = it }
        return out
    }

    /** The still alert's next check: from the newest activity change (still) plus the chosen minutes, or the snooze's end. */
    private fun stillDue(ctx: Context, st: NudgeStore, now: Long): Long? {
        val cfg = st.still
        if (!cfg.on) return null
        val last = Doings.load(ctx).lastOrNull() ?: return null
        if (last.what != Doing.STILL) return null
        val since = maxOf(last.t, st.stillRestart)
        val start = maxOf(since, st.lastStillAlert)
        // 5.1.3: a held-back check's own "look again" for this stretch (not every minute)
        val held = st.stillNextAt.takeIf { it > 0 && st.stillNextFor == since }
        return StillMath.nextCheck(start, cfg.minutes, cfg.snoozeUntil, held, now)
    }

    /** L3: the top of the next hour inside [fromH, toH). */
    fun nextHour(now: Long, fromH: Int, toH: Int, zone: ZoneId): Long? {
        var t = Instant.ofEpochMilli(now).atZone(zone).withMinute(0).withSecond(0).withNano(0).plusHours(1)
        repeat(48) {
            if (t.hour in fromH until toH) return t.toInstant().toEpochMilli()
            t = t.plusHours(1)
        }
        return null
    }

    /** Sets the one alarm at the earliest due nudge (inexact, may fire while the phone dozes; no exact-alarm permission). */
    fun arm(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(ctx, 10, Intent(ctx, NudgeReceiver::class.java).setAction(CHECK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val t = try { next(ctx) } catch (_: Exception) { null }
        try {
            if (t == null) am.cancel(pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        } catch (_: Exception) {}
    }
}

/** The alarm's receiver: checks every source that is due, posts what is due, and sets the next alarm. */
class NudgeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val ctx = c.applicationContext
        if (i.action == Nudges.SAFE_OK) Nudges.safeOk(Engine.peek()?.let { e -> e::trail }) { Nudges.dropQuestion(ctx) }
        Pwr.ran(ctx, PwrPart.RCV_NUDGE, 0)
        DndLog.sample(ctx) // 4.0 E13: Do Not Disturb noted with the app closed too
        when (i.action) {
            Nudges.SNOOZE -> {
                val st = NudgeStore(ctx)
                st.still = st.still.copy(snoozeUntil = System.currentTimeMillis() + 15 * 60_000L)
                st.append("nudged.csv", Nudged(System.currentTimeMillis(), "snooze").line())
                Nudges.cancelStill(ctx)
                Nudges.arm(ctx)
                Engine.peek()?.onNudgeSettings()
            }
            Nudges.CHECK -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        withTimeoutOrNull(8_000) { check(ctx) }
                        BandBuzzer.awaitIdle(40_000) // a band buzz started by the alert finishes (or hands the channel back) first
                    } catch (_: Exception) {
                    } finally {
                        Nudges.arm(ctx)
                        pending.finish()
                    }
                }
            }
        }
    }

    private suspend fun check(ctx: Context) {
        val st = NudgeStore(ctx)
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val minOfDay = Instant.ofEpochMilli(now).atZone(zone).let { it.hour * 60 + it.minute }
        val eng = Engine.peek()
        val recording = eng?.ui?.recording == true
        val circuit = eng?.ui?.burn?.live != null
        val dnd = Nudges.dnd(ctx)
        val cfg = st.still
        val quietHours = StillMath.offHours(minOfDay, cfg.offFrom, cfg.offTo)
        // L1
        val marks = Doings.load(ctx)
        val last = marks.lastOrNull()
        if (cfg.on && last?.what == Doing.STILL) {
            val since = maxOf(last.t, st.stillRestart)
            val phone = PhoneSteps.since(Engine.loadCounter(ctx), since)?.steps
            val band = st.bandSource?.let { src -> HealthReader(ctx).bandStepsInBackground(src, since, now) }
            Out.ensure(ctx) // 4.4 C18: the still alert reads the phone-on-a-desk state from the outside prefs
            val d = StillMath.decide(cfg, now, minOfDay, since, last.what, phone, band, recording, circuit, dnd, false, st.lastStillAlert)
            if (d.restart) st.stillRestart = now
            // 5.1.3: when to look again, for this stretch (the alarm used to come back every minute while held back)
            st.stillNextFor = if (d.restart) now else since
            st.stillNextAt = d.nextAt ?: 0L
            if (d.alert) {
                st.lastStillAlert = now
                st.append("nudged.csv", Nudged(now, "still").line())
                Nudges.stillAlert(ctx, d.stillMin)
            }
            eng?.onNudgeSettings()
        }
        val due = Nudges.due(ctx, now - 10 * 60_000L)
        fun ready(key: String): Long? = due[key]?.takeIf { it <= now + 60_000L && it > st.handled(key) }
        // L3: the circuit hour (quiet in the off hours, in Do Not Disturb, while recording, or after a circuit this hour)
        ready("circuit")?.let { t ->
            st.setHandled("circuit", t)
            val recent = st.runs().any { now - it.end < 45 * 60_000L }
            if (!quietHours && !dnd && !recording && !circuit && !recent) {
                Nudges.nudge(ctx, "Circuit hour", st.plan.summary(), Nudges.OPEN_CIRCUIT, "Start circuit", Nudges.OPEN_CIRCUIT)
                st.append("nudged.csv", Nudged(now, "hour").line())
            }
        }
        // L8: the walk after a meal
        ready("meal")?.let { t ->
            st.setHandled("meal", t)
            if (!dnd) Nudges.nudge(ctx, "Walk for 10 minutes", "A short walk now lowers the rise in blood sugar after a meal.")
        }
        // L9: the eating window opens or closes
        ready("window")?.let { t ->
            st.setHandled("window", t)
            val opens = BurnMath.nextWindowNudge(st.fast, t - 1, zone)?.second == true
            if (!dnd) Nudges.nudge(ctx, if (opens) "Eating window open" else "Eating window closed", if (opens) "Your planned window starts now." else "Your planned window ends now: tap Last bite when you finish.")
        }
        // E18: the calm two minutes before a meeting
        ready("calm")?.let { t ->
            st.setHandled("calm", t)
            if (!dnd) MeetCalm.remind(ctx, t)
        }
    }
}

/** Re-arms the nudges and Activity Recognition after a restart or an update (Android drops both then). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val ctx = c.applicationContext
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        DndLog.sample(ctx)
        // 5.1.2: the 15-minute check comes back (and starts after an update); the first reading of the new boot is kept
        if (i.action == Intent.ACTION_BOOT_COMPLETED) { RecLogFile.add(ctx, RecEv.BOOT); Pwr.boot(ctx) }
        RecCheckJob.schedule(ctx)
        if (Doings.allowed(ctx) && Doings.playServices(ctx)) Doings.start(ctx) {}
        Nudges.arm(ctx)
        Trails.onBoot(ctx)
        // round 4 C-100: Play services drops the still-fix request at a restart: armed again unless the phone was on the move
        if (StayMath.rearmAtBoot(Doings.load(ctx).lastOrNull(), System.currentTimeMillis())) StayFix.arm(ctx)
        // 5.2 B4 (E11): Android drops the Wi-Fi network callback at a restart (the 15-minute job is kept)
        WifiLog.arm(ctx)
        // 5.1 A1: the one-time switch-on also after an update with Air Live not opened since
        StayFix.migrate(ctx)
        // 4.3 H10 / H13 / H15: the briefs, the bedtime reminder and an armed wake window come back after a restart
        Out.ensure(ctx)
        PingDroid.armDaily(ctx, Out.state.prefs, null)
        Out.state.ping.wake?.let { w -> if (w.endAt > System.currentTimeMillis()) PingDroid.armWake(ctx, w.startAt, w.endAt) }
        val pr = goAsync()
        val who = if (i.action == Intent.ACTION_BOOT_COMPLETED) "boot" else "update"
        Thread { try { RecCheck.run(ctx, who) } catch (_: Exception) {} finally { try { pr.finish() } catch (_: Exception) {} } }.start()
    }
}

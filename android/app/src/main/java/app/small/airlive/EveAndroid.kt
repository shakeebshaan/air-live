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
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/*
 * Air Live 4.5, fork E: the Android side of the evening and the band. It reads the phone's next alarm (no permission),
 * keeps the alarm times and the stage each alarm rang into (filesDir/eve, private, no backup), tracks the band link for
 * the Share heart rate guard, keeps the band's last battery reading, works out each morning's minutes to out of bed from
 * the band's steps, and posts the evening notification (P1 lights out, P17 the one thing to fix) through [OneADay].
 */
object EveBand : OutPart {
    const val EVENING = "app.small.airlive.d45.e.EVENING"
    const val CH = "eve"
    private const val ID_P1 = 4501
    private const val ID_P17 = 4502
    private const val CODE = 4501
    private const val WORK_EVERY_MS = 30_000L
    private const val UP_EVERY_MS = 10 * 60_000L
    private const val BATT_EVERY_MS = 10 * 60_000L
    private const val BAND_PKG = "com.fitbit.FitbitMobile"
    private const val HC_PKG = "com.google.android.apps.healthdata"

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io by lazy { Executors.newSingleThreadExecutor() }
    private var app: Context? = null
    private var wasConnected = false
    private var lastWork = 0L
    private var lastUp = 0L
    private var upBusy = false

    override fun init(app: Context) {
        this.app = app
        try { channel(app) } catch (_: Exception) {}
        io.execute {
            val alarms = try { file(app, "alarms.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(AlarmRead::parse).orEmpty() } catch (_: Exception) { emptyList() }
            val stages = try { readStages(app) } catch (_: Exception) { emptyMap() }
            val batt = Out.pref(EveKeys.BATT)?.split(',')
            main.post {
                Out.set { it.copy(eve = it.eve.copy(
                    ready = true, alarms = alarms, stages = stages,
                    battery = batt?.getOrNull(0)?.toIntOrNull(), batteryAt = batt?.getOrNull(1)?.toLongOrNull() ?: 0L,
                )) }
                readAlarm(app)
                arm(app)
            }
        }
    }

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        // Y5: when the link began and the packets counted before it
        if (s.connected != wasConnected) {
            wasConnected = s.connected
            Out.set { it.copy(eve = it.eve.copy(linkSince = if (s.connected) now else null, pktsAtLink = s.hrPackets)) }
        }
        // P17 / W8: the band's battery as last read (the live reading, else the phone's)
        val b = if (s.connected) s.batteryPct ?: s.phone.bandBattery else s.phone.bandBattery
        val e = s.out.eve
        if (b != null && (b != e.battery || now - e.batteryAt > BATT_EVERY_MS)) {
            Out.set { it.copy(eve = it.eve.copy(battery = b, batteryAt = now)) }
            if (b != e.battery || now - e.batteryAt > 6 * BATT_EVERY_MS) Out.setPref(EveKeys.BATT, "$b,$now")
        }
        if (now - lastWork < WORK_EVERY_MS) return
        lastWork = now
        readAlarm(a)
        keepPlan(s)
        keepStage(a, s)
        arm(a)
        if (now - lastUp > UP_EVERY_MS) upTimes(s)
    }

    override fun cmd(c: OutCmd) {
        val a = app ?: return
        when (c) {
            is OutCmd.Switch -> if (c.key == EveKeys.P1_NOTE || c.key == EveKeys.P17_NOTE) arm(a)
            is OutCmd.Eve -> when (c.c) {
                EveCmd.Refresh -> { readAlarm(a); lastUp = 0L; Engine.peek()?.ui?.let { upTimes(it) }; arm(a) }
                EveCmd.Cleared -> {
                    Out.set { it.copy(eve = EveUi(ready = true, battery = it.eve.battery, batteryAt = it.eve.batteryAt, linkSince = it.eve.linkSince, pktsAtLink = it.eve.pktsAtLink)) }
                    Out.setPref(EveKeys.SENT, null)
                    readAlarm(a)
                }
                EveCmd.OpenBandApp -> openBandApp(a)
            }
            else -> {}
        }
    }

    override fun alarm(app: Context, i: Intent): Boolean = when (i.action) {
        AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> { readAlarm(app); arm(app); true }
        EVENING -> { try { evening(app) } catch (_: Exception) {}; true }
        else -> false
    }

    // ---------------------------------------------------------------- P1 / P2: the phone's next alarm

    private fun nextAlarm(ctx: Context): Long? = try {
        (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).nextAlarmClock?.triggerTime
    } catch (_: Exception) { null }

    /** Read the next alarm now; keep it when it changed (the times feed P2's mornings). */
    private fun readAlarm(ctx: Context) {
        val now = System.currentTimeMillis()
        val next = nextAlarm(ctx)
        val cur = Out.state.eve
        if (!cur.ready) return
        val kept = Eve.keep(cur.alarms, next, now)
        Out.set { it.copy(eve = it.eve.copy(nextAlarm = next, alarmReadAt = now, alarms = kept)) }
        if (kept != cur.alarms) io.execute {
            try { file(ctx, "alarms.csv").zWrite(kept.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
        }
        // round 7 C-159: a new, moved or cancelled alarm moves the morning brief (and the bed nudge) with it, the app closed
        // too; the alarm ringing now leaves the brief where that alarm put it
        if (Eve.alarmMoved(cur.nextAlarm, next, now)) replan(ctx, next, now)
    }

    /** Round 7 C-159: re-arm the brief, the evening nudge and the bed nudge for tonight's plan from the kept values and the
     *  new alarm (the plan Brief.tonight gives while the app runs). No new alarm: the same ones are replaced. */
    private fun replan(ctx: Context, next: Long?, now: Long) {
        val p = Out.state.prefs
        val kept = p[EveKeys.PLAN] ?: return
        // round 7 C-171: under 3 nights the alarm's own plan (Tonight's), so a new alarm arms the bed nudge and a cancelled
        // one takes it off again (null: no plan, as Brief.tonight gives then); the screens' plan follows
        val plan = Eve.keptTonight(kept, next, now, ZoneId.systemDefault())
        Out.set { it.copy(ping = it.ping.copy(bed = plan)) }
        try { PingDroid.armDaily(ctx, p, plan) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- P2: the stage the alarm rang into

    private fun readStages(ctx: Context): Map<LocalDate, String> =
        file(ctx, "stages.csv").takeIf { it.exists() }?.zLines()?.mapNotNull { l ->
            val p = l.trim().split(',')
            if (p.size < 2) null else runCatching { LocalDate.parse(p[0]) to p[1] }.getOrNull()
        }?.toMap().orEmpty()

    /** Keep the band's stage at each night's alarm minute: the newest night from the latest Health Connect read, and (5.2
     *  B2) every older night from the stage runs the Sleep cycles part read for the last 60 days. */
    private fun keepStage(ctx: Context, s: UiState) {
        val e = s.out.eve
        var next = e.stages
        val h = s.history
        val start = h?.sleepStart
        val end = h?.sleepEnd
        if (h != null && start != null && end != null && h.stages.isNotEmpty()) {
            val date = end.atZone(ZoneId.systemDefault()).toLocalDate()
            if (!next.containsKey(date)) Eve.nightAlarm(Sleep(start, end, 0), e.alarms)?.let { a ->
                val stage = if (a >= end.toEpochMilli()) "awake" else Eve.stageAt(h.stages, a)
                if (stage != null) next = (next + (date to stage)).toList().sortedBy { it.first }.takeLast(200).toMap()
            }
        }
        next = Eve.fillStages(next, s.out.cycles.nights, e.alarms)
        if (next == e.stages) return
        val kept = next
        Out.set { it.copy(eve = it.eve.copy(stages = kept)) }
        io.execute { try { file(ctx, "stages.csv").zWrite(kept.entries.joinToString("") { "${it.key},${it.value}\n" }) } catch (_: Exception) {} }
    }

    // ---------------------------------------------------------------- P12: minutes from waking to the first 20 steps

    private fun upTimes(s: UiState) {
        if (upBusy) return
        val eng = Engine.peek() ?: return
        val days = s.ins?.year ?: return
        lastUp = System.currentTimeMillis()
        upBusy = true
        val todayMin = s.history?.todayMin
        io.execute {
            try {
                val zone = ZoneId.systemDefault()
                val today = DayClock.today(java.time.Clock.system(zone)) // round 6 C-114
                val nights = days.filter { it.night != null && !it.date.isAfter(today) && it.date.isAfter(today.minusDays(Eve.NIGHTS + 1L)) }
                val mins = try { eng.minutesRange(today.minusDays(Eve.NIGHTS.toLong()), today) } catch (_: Exception) { emptyMap() }
                val out = HashMap<LocalDate, Int>()
                for (d in nights) {
                    val steps = (mins[d.date] ?: todayMin?.takeIf { it.date == d.date })?.steps ?: continue
                    Eve.outOfBed(d.night!!.end, d.date.atStartOfDay(zone).toInstant(), steps)?.let { out[d.date] = it }
                }
                main.post { Out.set { it.copy(eve = it.eve.copy(outOfBed = out)) } }
            } catch (_: Exception) {
            } finally { main.post { upBusy = false } }
        }
    }

    // ---------------------------------------------------------------- the evening notification (P1, P17)

    /** What the closed-app path needs, kept from the app's last tick: need, fall, a19, usual wake, nights. */
    private fun keepPlan(s: UiState) {
        val zone = ZoneId.systemDefault()
        val today = DayClock.today(java.time.Clock.system(zone)) // round 6 C-114: the brief's day, by the day's end
        val ins = s.insight
        // round 5 C-114: the brief's plan (the same nights, time to fall asleep and debt)
        val ns = ins?.let { Brief.planNights(it.year, today, s.out.tags.tags.keys) }.orEmpty() // 6.0 C-76
        val fall = Brief.fall(s.lab.results, ns)
        val plan = Brief.bedPlan(ns, s.sleepNeed, ins?.debt?.owed, zone, fall)
        val v = listOf(s.sleepNeed, fall?.min ?: "", if (fall?.a19 == true) 1 else 0, fall?.n ?: 0, plan?.wakeMin ?: "", plan?.nights ?: ns.size /* round 7 C-171: the nights so far */, plan?.extra ?: 0, plan?.owed ?: 0).joinToString(",")
        if (Out.pref(EveKeys.PLAN) != v) Out.setPref(EveKeys.PLAN, v)
    }

    /** Tonight's plan from the kept values and the phone's next alarm now. */
    private fun planNow(ctx: Context, now: Long): Opportunity? {
        val p = Out.pref(EveKeys.PLAN)?.split(',') ?: return null
        val need = p.getOrNull(0)?.toIntOrNull() ?: return null
        val fall = p.getOrNull(1)?.toIntOrNull()?.let { Fall(it, p.getOrNull(2) == "1", p.getOrNull(3)?.toIntOrNull() ?: 0) }
        return Eve.opportunity(nextAlarm(ctx), need, fall, p.getOrNull(4)?.toIntOrNull(), p.getOrNull(5)?.toIntOrNull() ?: 0, now, ZoneId.systemDefault(),
            p.getOrNull(6)?.toIntOrNull() ?: 0, p.getOrNull(7)?.toIntOrNull() ?: 0)
    }

    private fun pi(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(ctx, CODE, Daily.intent(ctx, EVENING), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** 30 min before tonight's lights out (inexact: it may come a few minutes late while the phone dozes); after it was
     *  sent, a quiet re-plan an hour after the wake time so the next evening is armed with the app closed. */
    private fun arm(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val on = Out.on(EveKeys.P1_NOTE) || Out.on(EveKeys.P17_NOTE)
        try {
            if (!on) { am.cancel(pi(ctx)); return }
            val now = System.currentTimeMillis()
            val o = planNow(ctx, now) ?: run { am.cancel(pi(ctx)); return }
            val at = o.lightsOut - 30 * 60_000L
            val sent = Out.pref(EveKeys.SENT)?.toLongOrNull()
            val t = when {
                sent == o.lightsOut || now >= o.lightsOut -> o.wakeAt + 3_600_000L
                at > now -> at
                else -> now + 60_000L
            }
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi(ctx))
        } catch (_: Exception) {}
    }

    private fun evening(ctx: Context) {
        val now = System.currentTimeMillis()
        val o = planNow(ctx, now)
        val sent = Out.pref(EveKeys.SENT)?.toLongOrNull()
        if (o != null && sent != o.lightsOut && now >= o.lightsOut - 35 * 60_000L && now < o.lightsOut + 60 * 60_000L) {
            val zone = ZoneId.systemDefault()
            if (Out.on(EveKeys.P1_NOTE)) post(ctx, ID_P1, "Lights out by ${Eve.clock(o.lightsOut, zone)}", Eve.sentence(o, now, zone))
            if (Out.on(EveKeys.P17_NOTE)) nightFix(now)?.let { post(ctx, ID_P17, "Tonight's data: one thing to fix", it) }
            Out.setPref(EveKeys.SENT, o.lightsOut.toString())
        }
        arm(ctx)
    }

    /** P17 for the notification: only what is known now (a Health Connect read older than 30 min says nothing of the sync,
     *  an unlinked band nothing of the wrist or the sharing), so it never warns on stale facts. */
    private fun nightFix(now: Long): String? {
        val s = Engine.peek()?.ui
        if (s != null) {
            val c = eveCheck(s, now)
            val fresh = s.history?.readAt?.let { now - it.toEpochMilli() <= 30 * 60_000L } == true
            return c.lines.firstOrNull { it.state == CheckState.FIX && (it.item != CheckItem.SYNC || fresh) }?.say
        }
        val e = Out.state.eve
        val b = e.battery ?: return null
        return if (now - e.batteryAt <= Eve.BATTERY_FRESH_MS && b < Eve.LOW_BATTERY) "Battery ${Fmt.pct(b)}: charge the band before bed" else null
    }

    private fun channel(ctx: Context) {
        NotificationManagerCompat.from(ctx).createNotificationChannel(
            NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName("Tonight's sleep and data check")
                .setDescription("Lights out for your next alarm, and the one thing to fix so tonight's data is complete").build(),
        )
    }

    private fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(ctx: Context, id: Int, title: String, text: String) {
        if (!canPost(ctx) || OneADay.held(ctx, CH) || Demo.holds(CH)) return
        val open = PendingIntent.getActivity(ctx, id,
            Intent(ctx, MainActivity::class.java).setAction(OutActions.SCREEN).setData(Uri.parse(SurfOpen.screenUri(0, Daily.ROUTE + "tonight")))
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(open).build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }

    // ---------------------------------------------------------------- W8 / Y5: open the band's app

    private fun openBandApp(ctx: Context) {
        val eng = Engine.get(ctx)
        val launch = try { ctx.packageManager.getLaunchIntentForPackage(BAND_PKG) } catch (_: Exception) { null }
        val tries = listOfNotNull(
            launch?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            if (Build.VERSION.SDK_INT >= 34) Intent("android.health.connect.action.HEALTH_HOME_SETTINGS") else null,
            Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS").setPackage(HC_PKG),
        )
        val opened = tries.any { eng.hostTryOpen(it) }
        Out.set { it.copy(eve = it.eve.copy(openNote = when {
            launch != null && opened -> null
            opened -> "Google Health is not on this phone, so Health Connect's settings opened instead."
            else -> "Google Health did not open on this phone. Open it yourself: Fitbit Air, then pull down to sync."
        })) }
    }

    private fun file(ctx: Context, name: String) = File(ctx.filesDir, "eve/$name").also { it.parentFile?.mkdirs() }

}

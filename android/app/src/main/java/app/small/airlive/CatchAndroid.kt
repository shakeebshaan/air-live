package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 4.14b fork C, the Android side of [CatchPart]: the background read (the band's minutes and day lines the app
 * keeps, today's band day, the phone's steps since the band's last sync, today's heart rate minute by minute, the circuit
 * log, the band's calories by the hour that Close today's gap reads) on one low-priority thread at most once a minute, and
 * X14's catch-up nudge: one inexact alarm a day at the time you pick (no exact-alarm permission, no foreground service),
 * through U10's one-notification-a-day gate, quiet hours and demo mode, the band's buzz only with the L2 switch on. Its only
 * files: filesDir/catch (sent.csv, checked.txt, last.txt), written whole through a temporary file.
 */
@SuppressLint("StaticFieldLeak") // holds the application context only (init), never a screen
object CatchDroid {
    const val ALARM = "app.small.airlive.x414b.catch.check"
    const val OPEN = "app.small.airlive.x414b.catch.open"
    private const val CH = "catch"
    private const val ID = 41421
    private const val RC_ALARM = 41422
    private const val RC_OPEN = 41423

    private var app: Context? = null
    private var dir: File? = null
    @Volatile private var busy = false
    @Volatile private var again = false
    @Volatile private var againLate = false
    private var lastTick = 0L
    private var lastRead = 0L
    private var lastKey: Any? = null
    /** X14: the day whose check ran (once a day). */
    @Volatile private var checkedDay: LocalDate? = null

    /** Each past day's minute numbers and running totals, worked out once per heart-zone setting (the minutes do not change). */
    private val cache = HashMap<LocalDate, DayMins>()
    private val curveCache = HashMap<LocalDate, Map<CatchKind, IntArray>?>()
    private val none = HashSet<LocalDate>()
    private var sig: String? = null

    // ------------------------------------------------------------ files

    private fun read(name: String): String = try { dir?.let { File(it, name) }?.takeIf { it.exists() }?.zText() ?: "" } catch (_: Exception) { "" }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------ the part

    fun init(a: Context) {
        app = a.applicationContext
        dir = File(a.filesDir, "catch")
        val last = read("last.txt").trim().ifEmpty { null }
        checkedDay = read("checked.txt").trim().let { t -> try { LocalDate.parse(t) } catch (_: Exception) { null } }
        Out.set { it.copy(catchUp = it.catchUp.copy(last = last)) }
        arm(a)
    }

    /** At most once a minute: work it out again when the day, the band's data, the zones, the tags or the circuits changed, or 5 minutes on. */
    fun onSecond(now: Long, s: UiState) {
        if (now - lastTick < 60_000L) return
        lastTick = now
        val today = DayClock.dayOfMs(now, ZoneId.systemDefault())
        val key = listOf(today, s.ins, s.history?.readAt, s.zones, s.out.tags.tags.size, s.burn.runs.size, s.out.price.burns.lastOrNull(), s.heartStamp)
        if (key != lastKey || now - lastRead >= 5 * 60_000L) {
            lastKey = key
            lastRead = now
            refresh(late = true)
        }
    }

    fun cmd(c: OutCmd) {
        when (c) {
            is OutCmd.Switch -> if (c.key.startsWith("x14.")) app?.let { arm(it) }
            is OutCmd.Pref -> if (c.key.startsWith("x14.")) app?.let { arm(it) }
            is OutCmd.Catch -> when (c.c) {
                CatchCmd.Cleared -> {
                    synchronized(cache) { cache.clear(); curveCache.clear(); none.clear(); sig = null }
                    checkedDay = null
                    lastKey = null
                    Out.set { it.copy(catchUp = CatchUi()) }
                    refresh(late = false)
                }
            }
            else -> {}
        }
    }

    fun alarm(a: Context, i: Intent): Boolean {
        if (i.action != ALARM) return false
        arm(a) // tomorrow's
        if (!Out.on(CatchNudge.ON)) return true
        try { Engine.get(a) } catch (_: Exception) {}
        val t = Thread {
            try {
                val u = workNow() ?: return@Thread
                Out.set { st -> st.copy(catchUp = u.copy(last = st.catchUp.last)) }
                check(a, u, System.currentTimeMillis())
            } catch (_: Exception) {}
        }
        t.isDaemon = true
        t.start()
        return true
    }

    fun open(a: Context, action: String?): Boolean {
        if (action != OPEN) return false
        try { NotificationManagerCompat.from(a).cancel(ID) } catch (_: Exception) {}
        Engine.get(a).goScreen(0, X414b.ROUTE + "catch")
        return true
    }

    // ------------------------------------------------------------ the background read

    private fun refresh(late: Boolean) {
        if (late) againLate = true
        if (busy) { again = true; return }
        busy = true
        val t = Thread {
            try {
                do {
                    again = false
                    val l = againLate
                    againLate = false
                    val u = workNow() ?: break
                    Out.set { st -> st.copy(catchUp = u.copy(last = st.catchUp.last)) }
                    if (l) lateCheck(u)
                } while (again)
            } catch (_: Exception) {
            } finally {
                busy = false
            }
        }
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    /** X11-X16 worked out now (call off the main thread); null without the engine. */
    fun workNow(): CatchUi? {
        val e = Engine.peek() ?: return null
        return CatchMath.work(input(e, Out.ui(), System.currentTimeMillis()))
    }

    private fun input(e: Engine, s: UiState, now: Long): CatchIn {
        val zone = ZoneId.systemDefault()
        // 5.2 V10 (B11): the day you lived, its minutes from the date's midnight (DayClock.padded: a minute index reads as its
        // clock time and runs on past 24:00 to the day's end), so today's curve and the usual's line up from the day's end
        val end = DayClock.endMin
        val today = DayClock.dayOfMs(now, zone, end)
        val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val nowMin = ((now - start) / 60_000L).toInt()
        fun minuteOf(t: Instant?): Int? = t?.let { ((it.toEpochMilli() - start) / 60_000L).toInt() }?.takeIf { it in 0..nowMin }
        val stored: (LocalDate) -> Minutes? = { c -> try { e.minutesRange(c, c)[c] } catch (_: Exception) { null } }
        val z = s.zones
        val zs = (z?.let { "${it.age}:${it.rest}:${it.realMax}:${it.threshold}" } ?: "-") + "@$end"
        val runs = s.burn.runs
        val dm = HashMap<LocalDate, DayMins>()
        val curves = HashMap<CatchKind, HashMap<LocalDate, IntArray>>()
        // the last 2 days may still be syncing: read again each time
        val recent = today.minusDays(2)
        synchronized(cache) {
            if (zs != sig) { cache.clear(); curveCache.clear(); none.clear(); sig = zs }
            var d = today.minusDays((CatchMath.LOOK + CatchMath.STREAK_DAYS).toLong())
            while (d.isBefore(today)) {
                val keep = d.isBefore(recent)
                val c = if (keep) cache[d] else null
                if (c != null) dm[d] = c
                else if (!(keep && d in none)) {
                    val m = DayClock.padded(d, zone, stored, end)
                    if (m == null) none += d else {
                        val st = d.atStartOfDay(zone).toInstant().toEpochMilli()
                        val from = DayClock.startMs(d, zone, end)
                        val to = DayClock.startMs(d.plusDays(1), zone, end)
                        val x = CatchMath.dayMins(m, z, st, runs.filter { it.start in from until to }.map { it.start to it.end })
                        dm[d] = x
                        cache[d] = x
                        none -= d
                    }
                }
                d = d.plusDays(1)
            }
            for (w in Usual8.sameWeekdays(today)) {
                val keep = w.isBefore(recent)
                val cv = if (keep && curveCache.containsKey(w)) curveCache[w] else {
                    val m = DayClock.padded(w, zone, stored, end)
                    val x = m?.let { CatchMath.curves(it, z) }
                    if (keep) curveCache[w] = x
                    x
                }
                cv?.forEach { (k, c) -> curves.getOrPut(k) { HashMap() }[w] = c }
            }
            // keep the caches to the days still used
            val oldest = today.minusDays((CatchMath.LOOK + CatchMath.STREAK_DAYS).toLong())
            cache.keys.removeAll { it.isBefore(oldest) }
            none.removeAll { it.isBefore(oldest) }
            curveCache.keys.removeAll { it.isBefore(today.minusWeeks(Usual8.WEEKS.toLong())) }
        }
        // today: the band's day (read today), its minutes, the phone's steps since the band's newest, the merged heart minutes
        val h = s.history?.takeIf { DayClock.dayOf(it.readAt, zone, end) == today }
        val tm = DayClock.padded(today, zone, { c -> s.history?.todayMin?.takeIf { it.date == c } ?: stored(c) }, end)
        val phone = if (s.hasStepSensor && s.stepsAllowed) s.phoneGap?.steps?.toInt() else null
        // the Steps card's number (Health Connect's total counts from the day's start, as the curves now do)
        val bandSteps = h?.steps?.toInt()
        // the merged heart day runs from the day's end: moved to the minutes from the date's midnight
        val heart = s.heartToday?.takeIf { it.date == today }
        val bpm = heart?.let { hd -> DayClock.padInts(IntArray(hd.minutes) { if (it < hd.upTo) hd.bpm[it] else 0 }, today, zone, end) } ?: tm?.hr
        val t = CatchToday(
            today, nowMin, tm?.steps, minuteOf(h?.stepsNewest), bandSteps, phone, bpm,
            s.out.price.burns.firstOrNull { it.date == today },
            h?.distanceM?.div(1000), minuteOf(h?.stepsNewest ?: h?.newest), h?.elevationM, minuteOf(h?.newest),
        )
        // round 7 C-157: the week and streak totals count each day's steps as MOVE and WEEK count them (the phone's included,
        // a phone-only day too), today's as MOVE shows it; the race above stays on the band's steps
        val lived = DayClock.today(Clock.system(zone))
        val (days, stepsToday) = CatchMath.stepsOf(s, e.dayRecs(), lived, zone)
        return CatchIn(
            t, lived, days, dm, curves, z, DayTags.now.keys, DayTags.now,
            s.out.price.burns, now,
            if (end == 0) 1440 else DayClock.paddedMinutes(today, zone, end),
            stepsToday,
        )
    }

    // ------------------------------------------------------------ X14

    /** The next nudge time while the nudge is on (inexact: Android may move it by a few minutes); cancelled when off. */
    private fun arm(a: Context) {
        val am = a.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(a, RC_ALARM, Daily.intent(a, ALARM), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            if (!Out.on(CatchNudge.ON)) { am.cancel(pi); return }
            val t = OneADayRules.nextAt(System.currentTimeMillis(), CatchNudge.at(Out.pref(CatchNudge.AT)), ZoneId.systemDefault())
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        } catch (_: Exception) {}
    }

    /** The app ticking within [CatchNudge.LATE_MIN] after the time with today's check not run (the alarm came while the numbers were not ready). */
    private fun lateCheck(u: CatchUi) {
        val a = app ?: return
        if (!Out.on(CatchNudge.ON)) return
        val now = System.currentTimeMillis()
        val z = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        val m = z.hour * 60 + z.minute
        val at = CatchNudge.at(Out.pref(CatchNudge.AT))
        if (m < at || m > at + CatchNudge.LATE_MIN || checkedDay == z.toLocalDate()) return
        check(a, u, now)
    }

    /** X14's check: once a day, outside quiet hours; posts one notification for the numbers behind by more than the margin. */
    private fun check(a: Context, u: CatchUi, now: Long) {
        val z = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        val today = z.toLocalDate()
        // today's numbers not worked out yet: leave the check to the late check while the app runs
        if (u.day != today || u.row(CatchKind.STEPS)?.now == null) {
            say("${Fmt.date(today, today)} ${Fmt.clock(z.hour * 60 + z.minute)}: today's numbers were not read yet; checked again when Air Live runs before ${Fmt.clock(CatchNudge.at(Out.pref(CatchNudge.AT)) + CatchNudge.LATE_MIN)}")
            return
        }
        synchronized(this) {
            if (checkedDay == today) return
            checkedDay = today
        }
        write("checked.txt", today.toString())
        val m = z.hour * 60 + z.minute
        val head = "${Fmt.date(today, today)} ${Fmt.clock(m)}: "
        val still = try { NudgeStore(a).still } catch (_: Exception) { StillCfg() }
        if (CatchNudge.quiet(m, still.offFrom, still.offTo)) { say(head + "inside your quiet hours, nothing sent"); return }
        val sentMap = CatchNudge.parseSent(read("sent.csv"))
        val sent = sentMap[today].orEmpty()
        val picked = CatchNudge.picked(Out.pref(CatchNudge.NUMS))
        val rows = CatchNudge.behind(u.rows, picked, CatchNudge.margin(Out.pref(CatchNudge.MARGIN)), sent)
        if (rows.isEmpty()) { say(head + "nothing behind your usual by more than your margin, nothing sent"); return }
        val (title, text) = CatchNudge.text(rows, u.plans, today)
        val held = post(a, title, text)
        if (held != null) { say(head + rows.joinToString(", ") { it.kind.lower } + " behind; $held"); return }
        write("sent.csv", CatchNudge.sentText(sentMap + (today to (sent + rows.map { it.kind.key })), today))
        val band = Out.on(CatchNudge.BAND) && try { BandBuzzer.buzz(a) } catch (_: Exception) { false }
        say(head + "nudged about " + rows.joinToString(", ") { it.kind.lower } + if (band) ", the band buzzed" else "")
    }

    private fun say(words: String) {
        write("last.txt", words)
        Out.set { it.copy(catchUp = it.catchUp.copy(last = words)) }
    }

    private fun canPost(a: Context) = NotificationManagerCompat.from(a).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /** Posts the nudge; null = posted, else why it was held. */
    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(a: Context, title: String, text: String): String? {
        if (!canPost(a)) return "notifications are off for Air Live, nothing sent"
        if (Demo.holds(CH)) return "held: demo mode is on"
        if (OneADay.held(a, CH)) return "held: one notification a day is on"
        NotificationManagerCompat.from(a).createNotificationChannel(
            NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_DEFAULT).setName("Catch-up nudge")
                .setDescription("Once a day at the time you pick, when you are behind your usual by more than your margin")
                .setVibrationEnabled(true).setVibrationPattern(Buzz.NUDGE).build(),
        )
        val pi = PendingIntent.getActivity(a, RC_OPEN,
            Intent(a, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(a, CH).setSmallIcon(R.drawable.ic_still).setColor(0xFFECE4D4.toInt())
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setVibrate(Buzz.NUDGE).setContentIntent(pi).setAutoCancel(true).build()
        return try { NotificationManagerCompat.from(a).notify(ID, n); null } catch (_: SecurityException) { "notifications are off for Air Live, nothing sent" }
    }
}

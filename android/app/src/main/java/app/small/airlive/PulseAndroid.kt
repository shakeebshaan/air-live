package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.10 fork A, the Android side: reads the band's minutes of the last 15 days (and of the day shown with the 14 before it),
 * today's merged minutes (the band's live readings and synced minutes), the band's sleeps and workouts (the 30 days Health
 * Connect gives plus the ones the heart graph kept per day), the app's recordings, the phone's activity changes and the
 * calendar's busy times (start and end only), and works O2, O3, O4, O15 and T2 out on one background thread. It posts the
 * O15 nudge when its switch is on. Nothing leaves the phone.
 */
object PulseWork {
    private const val MIN_MS = Pulse.MIN_MS
    private const val CAL_EVERY = 15 * MIN_MS
    /** The notification channel of the O15 nudge (held by 4.5 U10's one-a-day mode like the others). */
    const val CH = "reset"
    const val NUDGE_KEY = "o15.nudge"

    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "pulse-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)
    @Volatile private var calAt = 0L
    @Volatile private var cal: List<MeetEv>? = null

    fun start(s: UiState) {
        if (!busy.compareAndSet(false, true)) { again.set(true); return }
        pool.execute {
            try {
                var st = s
                do {
                    again.set(false)
                    run(st)
                    st = Out.ui()
                } while (again.get())
            } catch (_: Exception) {
            } finally {
                busy.set(false)
            }
        }
    }

    private fun run(s: UiState) {
        val eng = Engine.peek() ?: return
        val app = Out.app() ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val skip = DayTags.now.keys
        val shown = s.hist.past?.date
        val dates = ((0..Pulse.USUAL_SPAN).map { today.minusDays(it.toLong()) } +
            (shown?.let { d -> (0..Pulse.USUAL_SPAN).map { d.minusDays(it.toLong()) } } ?: emptyList())).distinct()
        val first = dates.min()
        val mins = try { eng.minutesRange(first, today) } catch (_: Exception) { emptyMap() }
        val recs = try { eng.dayRecs() } catch (_: Exception) { s.ins?.year.orEmpty() }
        val recMap = recs.associateBy { it.date }
        val h = s.history
        val sleeps = (recs.filter { !it.date.isBefore(first.minusDays(1)) }.flatMap { listOfNotNull(it.night) + it.naps } + h?.sleeps.orEmpty())
            .distinctBy { it.start }
        val lanes = LaneStore(File(app.filesDir, "history/lanes"))
        val bandWork = h?.workouts.orEmpty().map { it.start.toEpochMilli() to it.end.toEpochMilli() }
        val recWork = s.sessions.map { it.start to it.end }
        val marks = (try { Doings.load(app) } catch (_: Exception) { emptyList() } + s.marks +
            dates.flatMap { try { Trails.modes(app, it) } catch (_: Exception) { emptyList() } }).distinctBy { it.t to it.what }.sortedBy { it.t }
        val restUsual = Stats.median(recs.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(30)) }.mapNotNull { it.rest })
        val todayRest = h?.takeIf { it.readAt.atZone(zone).toLocalDate() == today }?.restingHr?.toDouble()

        var todayStress: BooleanArray? = null
        val out = HashMap<LocalDate, PulseDay>()
        for (d in dates) {
            val stamp = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val size = ((d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - stamp) / MIN_MS).toInt()
            var m = mins[d]
            if (d == today) {
                // today: the merged minutes (live readings over synced) where they have a reading
                val hd = s.heartToday?.takeIf { it.date == today }
                val hr = IntArray(size)
                val steps = IntArray(size)
                m?.let { a -> for (i in 0 until minOf(size, a.size)) { hr[i] = a.hr[i]; steps[i] = a.steps[i] } }
                if (m == null) h?.todayMin?.takeIf { it.date == today }?.let { a -> for (i in 0 until minOf(size, a.size)) { hr[i] = a.hr[i]; steps[i] = a.steps[i] } }
                hd?.let { x -> for (i in 0 until minOf(size, x.bpm.size)) if (x.bpm[i] > 0) hr[i] = x.bpm[i] }
                m = Minutes(d, hr, steps)
            }
            if (m == null || m.worn() == 0) continue
            val upTo = if (d == today) ((now - stamp) / MIN_MS).toInt().coerceIn(0, m.size) + 1 else m.size
            val asleep = DayMath.asleepMask(m, zone, sleeps)
            val kept = try { lanes.get(d)?.workouts.orEmpty().map { it.first to it.second } } catch (_: Exception) { emptyList() }
            val work = Pulse.mask(stamp, m.size, bandWork + kept + recWork)
            val doing = Pulse.doings(stamp, m.size, marks.filter { it.t < stamp + m.size * MIN_MS && it.t >= stamp - Pulse.MARK_MAX_MS })
            val blocks = Pulse.blocks(m.hr, m.steps, asleep, work, doing, upTo)
            val dayRest = recMap[d]?.rest ?: if (d == today) todayRest else null
            val rest = dayRest ?: restUsual
            val calm = rest?.let { Pulse.calm(m, it, if (dayRest != null) RestFrom.DAY else RestFrom.USUAL, asleep, upTo) }
            if (d == today && rest != null) todayStress = DayMath.stressMask(m, rest, asleep, upTo)
            out[d] = PulseDay(d, Pulse.counts(m.hr, upTo), m.hr.take(upTo).count { it > 0 }, upTo, stamp, blocks, calm, d in skip)
        }

        // O15: the pile-up check, and each tap's change from the band's minutes
        val nowMin = ((now - today.atStartOfDay(zone).toInstant().toEpochMilli()) / MIN_MS).toInt()
        val pile = Pulse.pile(todayStress, nowMin, s.out.plans.spikes.map { it.t }, now)
        val takes = s.out.pulse.taken.filter { it.t >= now - 90 * 86_400_000L }
        val tMins = HashMap<LocalDate, Minutes?>()
        fun hrAt(t: Long): Int {
            val d = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
            val mm = mins[d] ?: if (tMins.containsKey(d)) tMins[d] else (try { eng.minutesRange(d, d)[d] } catch (_: Exception) { null }).also { tMins[d] = it }
            val hd = s.heartToday?.takeIf { it.date == d }
            val stamp = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val i = ((t - stamp) / MIN_MS).toInt()
            hd?.bpm?.getOrNull(i)?.takeIf { it > 0 }?.let { return it }
            return mm?.hr?.getOrNull(i) ?: 0
        }
        val withChange = takes.map { tk ->
            if (now - tk.t < 12 * MIN_MS) tk.copy(before = null, after = null)
            else Pulse.change(tk.t, ::hrAt).let { (b, a) -> tk.copy(before = b, after = a) }
        }

        // T2: the calendar's busy times of the last 30 days, read again every 15 minutes
        val calOk = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        if (calOk && (cal == null || now - calAt >= CAL_EVERY)) {
            calAt = now
            cal = events(app, today.minusDays(Pulse.MEET_DAYS.toLong()).atStartOfDay(zone).toInstant().toEpochMilli(), now)
        }
        val meet = if (!calOk) null else cal?.let { evs ->
            val need = s.sleepNeed
            val year = s.ins?.year ?: recs
            Pulse.meetLoad(Pulse.meetDays(evs, zone), recMap, { d -> Insights.readiness(year, d, need, skip)?.score },
                today.minusDays(Pulse.MEET_DAYS.toLong()), today.minusDays(1), skip)
        }

        Out.set { it.copy(pulse = it.pulse.copy(ready = true, at = now, days = out, taken = mergeTakes(it.pulse.taken, withChange), pile = pile, meet = meet)) }
        if (pile.on) nudge(app, now, zone)
    }

    /** The taps now in the state (a tap made while this run worked stays) with the changes worked out. */
    private fun mergeTakes(cur: List<ResetTake>, done: List<ResetTake>): List<ResetTake> {
        val by = done.associateBy { it.t to it.action }
        return cur.map { by[it.t to it.action] ?: it }
    }

    /**
     * T2: calendar events between [from] and [to]: not all day, shown as busy (not free), not declined by you, 5 minutes to
     * 8 hours long. Start and end only: titles are not read.
     */
    private fun events(ctx: Context, from: Long, to: Long): List<MeetEv> {
        val out = ArrayList<MeetEv>()
        try {
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { android.content.ContentUris.appendId(it, from); android.content.ContentUris.appendId(it, to) }.build()
            val cols = arrayOf(
                CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.AVAILABILITY, CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            )
            ctx.contentResolver.query(uri, cols, null, null, CalendarContract.Instances.BEGIN)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(2) == 1) continue
                    if (c.getInt(3) == CalendarContract.Events.AVAILABILITY_FREE) continue
                    if (c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val b = c.getLong(0)
                    val e = c.getLong(1)
                    if (e - b in 5 * MIN_MS..8 * 3_600_000L) out += MeetEv(b, e)
                }
            }
        } catch (_: Exception) {}
        return out
    }

    // ---------------------------------------------------------------- O15 nudge

    private fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    @SuppressLint("MissingPermission") // canPost() checks it
    private fun nudge(ctx: Context, now: Long, zone: ZoneId) {
        if (!Out.on(NUDGE_KEY) || !canPost(ctx) || OneADay.held(ctx, CH)) return
        val f = File(ctx.filesDir, "pulse/nudge.txt")
        val last = try { f.takeIf { it.exists() }?.zText()?.trim()?.toLongOrNull() ?: 0L } catch (_: Exception) { 0L }
        if (!Pulse.mayNudge(now, last, zone)) return
        Pulse.atomic(f, "$now")
        try {
            NotificationManagerCompat.from(ctx).createNotificationChannel(
                NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName("Reset menu")
                    .setDescription("When stressed minutes pile up: one of your own reset actions").build(),
            )
        } catch (_: Exception) {}
        val acts = Pulse.offer(Out.state.pulse.resets, Out.state.pulse.taken).map { it.action }
        val text = if (acts.isEmpty()) "Your heart has been up while you were still. Add a short action of your own to your reset menu."
        else "Your heart has been up while you were still. Try one of yours: ${acts.joinToString(", ")}."
        val open = PendingIntent.getActivity(ctx, 4101,
            Intent(ctx, MainActivity::class.java).setAction(OutActions.SCREEN).setData(Uri.parse(SurfOpen.screenUri(1, "stress")))
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle("Time for a reset").setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(open).build()
        try { NotificationManagerCompat.from(ctx).notify(4101, n) } catch (_: SecurityException) {}
    }
}

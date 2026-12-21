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
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/*
 * 4.8 fork W, the Android side: reads the band's kept days, the app's own logs (typed weigh-ins and food, first and last
 * bites, meal taps) and Health Connect's weigh-ins, body fat, height and food from any app (read only, every 15 minutes),
 * works R1, R2, R3, R4, R9 and R10 out on one background thread and hands the result to the hub. The two nudges (R10 weigh
 * after waking, R3 the weekly tape) are inexact alarms through DailyReceiver, each off until switched on. Nothing leaves the
 * phone.
 */
object ScaleWork {
    /** Health Connect is read over this many days (older days keep the band app's daily weigh-ins). */
    const val HC_DAYS = 120L
    private const val HC_EVERY = 15 * 60_000L

    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "scale-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)
    @Volatile private var hcAt = 0L
    @Volatile private var hc: ScaleFoodRows? = null
    @Volatile private var oldHeight: TimedVal? = null
    @Volatile private var heightTried = false

    /** True when Health Connect is due a fresh read. */
    fun due(now: Long): Boolean = now - hcAt >= HC_EVERY

    /** Start a run unless one is going (then one more run follows it). */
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

    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** [v] with its app's name on this phone in place of the package name (a short form of the package when hidden). */
    private fun named(v: TimedVal): TimedVal = v.copy(origin = names.getOrPut(v.origin) {
        try {
            val pm = Out.app()?.packageManager ?: return@getOrPut PhoneMath.prettyApp(v.origin)
            pm.getApplicationLabel(pm.getApplicationInfo(v.origin, 0)).toString()
        } catch (_: Exception) { PhoneMath.prettyApp(v.origin) }
    })

    private fun run(s: UiState) {
        val eng = Engine.peek() ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = DayClock.dayOfMs(System.currentTimeMillis(), zone)
        val nowI = Instant.ofEpochMilli(now)
        if (due(now) || hc == null) {
            hcAt = now
            runBlocking { withTimeoutOrNull(60_000L) { eng.scaleFood(nowI.minus(Duration.ofDays(HC_DAYS)), nowI) } }?.let { hc = it }
        }
        // the saving app's name (not its package) on every weigh-in, body fat and height shown
        val rows = hc?.let { r -> r.copy(weights = r.weights?.map(::named), fats = r.fats?.map(::named), heights = r.heights?.map(::named)) }
        // the height changes rarely: when the recent read has none, look back 3 years once per process
        if (!heightTried && rows?.heights != null && rows.heights.isEmpty()) {
            heightTried = true
            oldHeight = runBlocking { withTimeoutOrNull(60_000L) { eng.scaleFood(nowI.minus(Duration.ofDays(3 * 365L)), nowI.minus(Duration.ofDays(HC_DAYS))) } }
                ?.heights?.maxByOrNull { it.t }?.let(::named)
        }
        val st = eng.burn.store
        val typedW = try { st.weighs() } catch (_: Exception) { emptyList() }
        val typedF = try { st.food() } catch (_: Exception) { emptyList() }
        val marks = try { st.fasts() } catch (_: Exception) { emptyList() }
        val meals = try { st.mealTaps() } catch (_: Exception) { emptyList() }
        val days = try { eng.dayRecs() } catch (_: Exception) { s.ins?.year.orEmpty() }
        val u = Out.state.scale

        val hcW = rows?.weights?.let { ScaleWeighs(today.minusDays(HC_DAYS), it) }
        val ins = ScaleMath.weighIns(typedW, rows?.weights.orEmpty())
        val routine = ScaleMath.routine(ins, u.include, days.mapNotNull { it.night }, zone)
        val skip = ScaleMath.withCopies(routine.skip, ins, rows?.weights.orEmpty())
        val legacy = s.history?.trends?.get(Kind.WEIGHT).orEmpty().map { Weigh(it.date, it.value, false) } +
            days.mapNotNull { d -> d.weight?.let { Weigh(d.date, it, false) } }
        val kept = BurnMath.weighsFrom(hcW, legacy, typedW, skip, zone)
        val trend = BurnMath.weight(kept, today, s.burn.target)?.trend.orEmpty()
        val hcFood = rows?.foodKcal?.let { ScaleMath.hcFoodByDay(it, zone) }
        val eaten = ScaleMath.eaten(typedF, hcFood.orEmpty(), days, zone)
        val band = days.mapNotNull { d -> d.kcal?.takeIf { it > 0 }?.let { d.date to it } }.toMap()
        val fats = rows?.fats.orEmpty().filter { !DayClock.dayOf(it.t, zone).isBefore(today.minusDays(ScaleMath.SPLIT_DAYS)) }
        val origin = fats.groupingBy { it.origin }.eachCount().maxByOrNull { it.value }?.key
        val res = ScaleRes(
            burn = ScaleMath.realBurn(trend, kept, eaten, band, today),
            plateau = ScaleMath.plateau(trend, kept, days, eaten, today),
            waist = ScaleMath.waist(u.waists, rows?.heights?.maxByOrNull { it.t } ?: oldHeight, Out.pref(ScaleKeys.R3_HEIGHT)?.toDoubleOrNull()),
            split = ScaleMath.split(ScaleMath.fatPairs(ins.filter { it.t !in skip }, fats, zone), today, origin),
            fats = fats.size,
            leak = ScaleMath.leak(days, eaten, ScaleMath.windows(marks, meals + typedF.map { it.first }, zone), ScaleMath.dayWeights(kept), today),
            routine = routine,
        )
        val trendChanged = hcW?.rows != u.hcWeighs?.rows || skip != u.skip || hcFood != u.hcFood
        Out.set { it.copy(scale = it.scale.copy(res = res, hcWeighs = hcW, hcFood = hcFood, skip = skip, weighIns = ins, hcAllowed = rows?.weights != null)) }
        // the L11 trend and the L10 gap read the weigh-ins and the food through BurnIn: work them out again when they changed
        if (trendChanged) Out.again()
        // the morning nudge needs the wake time with the app closed: keep it, and move the alarm when it moved
        val at = routine.nudgeAt?.toString()
        if (at != Out.pref(ScaleNudge.AT)) { Out.setPref(ScaleNudge.AT, at); ScaleNudge.arm() }
    }
}

/** R10 the morning weigh-in nudge and R3 the weekly tape nudge: inexact alarms, each off until its switch is on. */
object ScaleNudge {
    const val WEIGH = "app.small.airlive.d48.w.WEIGH"
    const val WAIST = "app.small.airlive.d48.w.WAIST"
    const val CH = "weigh"
    /** The morning nudge's minute of the day (usual wake time + 15 min), kept for when the app is closed. */
    const val AT = "r10.at"
    private const val ID_WEIGH = 4801
    private const val ID_WAIST = 4802
    private const val WAIST_AT = 9 * 60
    private val io by lazy { Executors.newSingleThreadExecutor() }
    private var app: Context? = null

    fun init(app: Context) {
        this.app = app
        try { channel(app) } catch (_: Exception) {}
        arm()
    }

    private fun pi(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(ctx, code, Daily.intent(ctx, action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Arms (or cancels) both alarms from the switches and the kept times. */
    fun arm() {
        val ctx = app ?: return
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        try {
            val at = Out.pref(AT)?.toIntOrNull()
            if (Out.on(ScaleKeys.R10_NUDGE) && at != null) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, OneADayRules.nextAt(now, at, zone), pi(ctx, WEIGH, ID_WEIGH))
            else am.cancel(pi(ctx, WEIGH, ID_WEIGH))
            if (Out.on(ScaleKeys.R3_NUDGE)) {
                val dow = Out.state.scale.waists.lastOrNull()?.first?.dayOfWeek ?: DayOfWeek.MONDAY
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ScaleMath.nextWeekly(now, dow, at ?: WAIST_AT, zone), pi(ctx, WAIST, ID_WAIST))
            } else am.cancel(pi(ctx, WAIST, ID_WAIST))
        } catch (_: Exception) {}
    }

    fun alarm(app: Context, i: Intent): Boolean = when (i.action) {
        WEIGH -> { io.execute { try { weigh(app) } catch (_: Exception) {}; arm() }; true }
        WAIST -> { io.execute { try { if (Out.on(ScaleKeys.R3_NUDGE)) waist(app) } catch (_: Exception) {}; arm() }; true }
        else -> false
    }

    /** Skipped on a day already weighed (typed here, or the newest Health Connect read). */
    private fun weigh(ctx: Context) {
        if (!Out.on(ScaleKeys.R10_NUDGE)) return
        val zone = ZoneId.systemDefault()
        val today = DayClock.dayOfMs(System.currentTimeMillis(), zone)
        val typed = try { NudgeStore(ctx).weighs() } catch (_: Exception) { emptyList() }
        val all = ScaleMath.weighIns(typed, emptyList()) + Out.state.scale.weighIns
        if (ScaleMath.weighedOn(all, today, zone)) return
        val wake = Out.state.scale.res?.routine?.wake
        post(ctx, ID_WEIGH, "Weigh in now",
            "Step on the scale before you eat or drink: the same time each day keeps the trend honest." +
                (wake?.let { " Set from your band's usual wake time, ${Fmt.clock(it)}." } ?: ""))
    }

    private fun waist(ctx: Context) {
        post(ctx, ID_WAIST, "Your waist this week", "A tape round your waist at the navel, breathing out, then type it on Weight. The waist often moves when the scale stalls.")
    }

    private fun channel(ctx: Context) {
        NotificationManagerCompat.from(ctx).createNotificationChannel(
            NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName("Weigh-in and waist")
                .setDescription("A nudge to weigh after waking, and the weekly tape, each only when switched on").build(),
        )
    }

    private fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(ctx: Context, id: Int, title: String, text: String) {
        if (!canPost(ctx) || OneADay.held(ctx, CH) || Demo.holds(CH)) return
        val open = PendingIntent.getActivity(ctx, id,
            Intent(ctx, MainActivity::class.java).setAction(OutActions.SCREEN).setData(Uri.parse(SurfOpen.screenUri(2, "weight")))
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER).setContentIntent(open).build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }
}

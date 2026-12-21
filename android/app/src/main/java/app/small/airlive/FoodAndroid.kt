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
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.8 fork F, the Android side: the food part's three files (filesDir/food: cravings.csv, meds.csv, doses.csv, written
 * atomically), the reads behind R5-R7 on one background thread (Health Connect's nutrition and hydration from any app,
 * Eating and fasting's taps, the band's days and minutes, all read only), and R12's reminders: one inexact alarm for the
 * next planned time of an item whose reminder is on, a notification with Taken and Skip. Nothing leaves the phone.
 */
object FoodPart : OutPart {
    const val ALARM = "app.small.airlive.d48.food.remind"
    const val ACT = "app.small.airlive.d48.food.dose"
    private const val CH = "meds"
    private const val CODE = 4801
    /** R5: Health Connect is read again at most this often (and on Read). */
    private const val HC_EVERY = 30 * 60_000L

    private var dir: File? = null
    private var lastKey: Any? = null
    private var lastAt = 0L
    @Volatile internal var hcAt = 0L

    override fun init(app: Context) {
        val d = File(app.filesDir, "food")
        dir = d
        fun read(n: String) = try { File(d, n).takeIf { it.exists() }?.zText().orEmpty() } catch (_: Exception) { "" }
        val cravings = FoodMath.parseCravings(read("cravings.csv"))
        val items = MedMath.parseItems(read("meds.csv"))
        val doses = MedMath.parseDoses(read("doses.csv"))
        Out.set { it.copy(food = it.food.copy(ready = true, cravings = cravings, items = items, doses = doses)) }
        arm(app, items, doses)
    }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    /** Works R5-R7 out again (off the main thread) once a minute at most, when the inputs changed or Health Connect is due. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        lastAt = now
        val f = s.out.food
        if (!f.ready) return
        val hc = now - hcAt >= HC_EVERY
        val key = listOf(s.ins?.today, s.ins?.year?.size, s.ins?.year?.lastOrNull(), f.cravings.size, f.cravings.lastOrNull(),
            s.burn.ins?.fasting?.since, s.burn.ins?.fasting?.windowToday, s.burn.ins?.food?.today, LocalDate.now())
        if (!hc && key == lastKey && f.crave != null) return
        lastKey = key
        FoodWork.start(s, hc)
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Food) return
        val u = Out.state.food
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        when (val x = c.c) {
            FoodCmd.Crave -> cravings(u.cravings + now)
            FoodCmd.UndoCrave -> cravings(FoodMath.undo(u.cravings))
            is FoodCmd.DeleteCrave -> cravings(u.cravings - x.t)
            // round 10 P-130: when its reminder runs from (the item's add, the switch on); the reach (REACH) stays where it is,
            // so another item's held-back dose is never skipped by an edit
            is FoodCmd.AddItem -> MedMath.add(u.items, now, x.name, x.kind, x.times, x.days, x.left)?.let {
                Out.setPref(MedMath.fromKey(it.id), now.toString())
                items(u.items + it, u.doses)
            }
            is FoodCmd.RemoveItem -> {
                Out.setPref(MedMath.fromKey(x.id), null)
                items(u.items.filter { it.id != x.id }, u.doses.filter { it.item != x.id }); doses(u.doses.filter { it.item != x.id })
            }
            is FoodCmd.Remind -> {
                if (x.on) Out.setPref(MedMath.fromKey(x.id), now.toString())
                items(u.items.map { if (it.id == x.id) it.copy(remind = x.on) else it }, u.doses)
            }
            is FoodCmd.SetLeft -> items(u.items.map { if (it.id == x.id) it.copy(left = x.left?.coerceIn(0, 9999)) else it }, u.doses)
            is FoodCmd.Log -> log(x.item, x.taken, x.due, now, zone)
            is FoodCmd.DeleteDose -> {
                val d = u.doses.firstOrNull { it.t == x.t } ?: return
                val left = MedMath.countDose(u.items, d.item, d.taken, +1)
                val l = u.doses.filter { it.t != x.t }
                doses(l)
                items(left, l)
            }
            FoodCmd.Read -> { hcAt = 0L; FoodWork.start(Out.ui(), true) }
            FoodCmd.Cleared -> {
                lastKey = null
                hcAt = 0L
                Out.set { it.copy(food = FoodUi(true)) }
                Out.app()?.let { arm(it, emptyList(), emptyList()) }
            }
        }
    }

    /** A dose of [item] now: for [due], else the next one still to take today, else an extra; one log per planned time. */
    private fun log(item: Long, taken: Boolean, due0: Long?, now: Long, zone: ZoneId) {
        val u = Out.state.food
        val it0 = u.items.firstOrNull { it.id == item } ?: return
        val due = due0 ?: MedMath.nextFor(it0, u.doses, now, zone)
        val old = if (due != null) u.doses.firstOrNull { it.item == item && it.due == due } else null
        var items = u.items
        if (old != null) items = MedMath.countDose(items, item, old.taken, +1)
        items = MedMath.countDose(items, item, taken, -1)
        val l = (u.doses.filter { it !== old } + MedDose(now, item, taken, due)).sortedBy { it.t }
        doses(l)
        items(items, l)
    }

    private fun cravings(l: List<Long>) {
        write("cravings.csv", FoodMath.cravingsText(l))
        Out.set { it.copy(food = it.food.copy(cravings = l)) }
    }

    private fun items(l: List<MedItem>, doses: List<MedDose>) {
        write("meds.csv", MedMath.itemsText(l))
        Out.set { it.copy(food = it.food.copy(items = l)) }
        Out.app()?.let { arm(it, l, doses) }
    }

    private fun doses(l: List<MedDose>) {
        write("doses.csv", MedMath.dosesText(l))
        Out.set { it.copy(food = it.food.copy(doses = l)) }
    }

    // ---------------------------------------------------------------- R12 reminders

    override fun alarm(app: Context, i: Intent): Boolean = when (i.action) {
        ALARM -> { try { remind(app) } catch (_: Exception) {}; true }
        ACT -> {
            val item = i.getLongExtra("item", -1L)
            val due = i.getLongExtra("due", -1L).takeIf { it > 0 }
            if (item > 0) cmd(OutCmd.Food(FoodCmd.Log(item, i.getBooleanExtra("taken", true), due)))
            try { NotificationManagerCompat.from(app).cancel(noteId(item, due)) } catch (_: Exception) {}
            true
        }
        else -> false
    }

    private fun pi(ctx: Context): PendingIntent =
        PendingIntent.getBroadcast(ctx, CODE, Daily.intent(ctx, ALARM), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The next planned time of an item with its reminder on (inexact: it may come a few minutes late while the phone dozes). */
    private fun arm(ctx: Context, items: List<MedItem>, doses: List<MedDose>) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            val t = MedMath.nextReminder(items, doses, System.currentTimeMillis(), ZoneId.systemDefault())
            if (t == null) am.cancel(pi(ctx)) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi(ctx))
        } catch (_: Exception) {}
    }

    /** Round 8 C-177: the last reminder run's reach (MedMath.reach), so a late alarm shows what it held back and nothing twice. */
    private const val REACH = "food.remindReach"

    private fun remind(ctx: Context) {
        val u = Out.state.food
        val now = System.currentTimeMillis()
        val since = Out.pref(REACH)?.toLongOrNull()?.takeIf { it <= MedMath.reach(now) }
        val zone = ZoneId.systemDefault()
        // round 10 P-130: each item's reminder start (kept at its add / switch on), so no dose from before it is named
        val on = u.items.mapNotNull { i -> Out.pref(MedMath.fromKey(i.id))?.toLongOrNull()?.let { i.id to it } }.toMap()
        for (d in MedMath.dueNow(u.items, u.doses, now, zone, since, on)) post(ctx, d, now)
        // round 9 C-179: the doses held back over 2 h since the last run: one line, never dropped without a word; round 10
        // C-181: in their language
        MedMath.missedText(MedMath.missed(u.items, u.doses, now, zone, since, on), now, zone, Lang.words(Out.state))
            ?.let { (title, text) -> postMissed(ctx, title, text) }
        Out.setPref(REACH, MedMath.reach(now).toString())
        arm(ctx, u.items, u.doses)
    }

    /** Round 9 C-179: the one line for doses no reminder reached in time (its own id; a tap opens Medicines to log them). */
    private const val MISSED_ID = CODE * 1000 + 999

    @SuppressLint("MissingPermission") // canPost() checks it
    private fun postMissed(ctx: Context, title: String, text: String) {
        if (!canPost(ctx)) return
        val nm = NotificationManagerCompat.from(ctx)
        channel(nm)
        val open = PendingIntent.getActivity(ctx, MISSED_ID,
            Intent(ctx, MainActivity::class.java).setAction(OutActions.SCREEN).setData(Uri.parse(SurfOpen.screenUri(0, X48.ROUTE + "food/meds")))
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pub = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_still).setContentTitle("Air Live reminder").build()
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(pub).setContentIntent(open).build()
        try { nm.notify(MISSED_ID, n) } catch (_: SecurityException) {}
    }

    private fun channel(nm: NotificationManagerCompat) = nm.createNotificationChannel(
        NotificationChannelCompat.Builder(CH, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName("Medicine and supplement reminders")
            .setDescription("At the times you set for an item whose reminder is on").build(),
    )

    private fun noteId(item: Long, due: Long?): Int = (CODE * 1000 + ((item xor (due ?: 0L) / 60_000L) % 997)).toInt()

    private fun canPost(ctx: Context) = NotificationManagerCompat.from(ctx).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /** A reminder you set: never held by one notification a day. The lock screen shows only "Air Live reminder". */
    @SuppressLint("MissingPermission") // canPost() checks it
    private fun post(ctx: Context, d: MedDue, now: Long) {
        if (!canPost(ctx)) return
        val nm = NotificationManagerCompat.from(ctx)
        channel(nm)
        val id = noteId(d.item.id, d.due)
        fun act(taken: Boolean): PendingIntent = PendingIntent.getBroadcast(
            ctx, id * 2 + (if (taken) 1 else 0),
            Daily.intent(ctx, ACT).putExtra("item", d.item.id).putExtra("due", d.due).putExtra("taken", taken),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(ctx, id,
            Intent(ctx, MainActivity::class.java).setAction(OutActions.SCREEN).setData(Uri.parse(SurfOpen.screenUri(0, X48.ROUTE + "food/meds")))
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = "${d.item.name}, ${Fmt.clock(Instant.ofEpochMilli(d.due).atZone(ZoneId.systemDefault()).toLocalTime())}"
        val text = MedMath.remindText(d.due, now) // round 8 C-177: says how late when Android held the alarm back
        val pub = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_still).setContentTitle("Air Live reminder").build()
        val n = NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_still).setColor(0xFF1F5AD1.toInt())
            .setContentTitle(title).setContentText(text).setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(pub)
            .setContentIntent(open).addAction(0, "Taken", act(true)).addAction(0, "Skip", act(false)).build()
        try { nm.notify(id, n) } catch (_: SecurityException) {}
    }
}

/** R5-R7 worked out on one background thread from the reads (Health Connect at most every 30 minutes). */
object FoodWork {
    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "food-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)
    @Volatile private var againHc = false

    fun start(s: UiState, hc: Boolean) {
        if (hc) againHc = true
        if (!busy.compareAndSet(false, true)) { again.set(true); return }
        pool.execute {
            try {
                var st = s
                do {
                    again.set(false)
                    val h = againHc
                    againHc = false
                    run(st, h)
                    st = Out.ui()
                } while (again.get())
            } catch (_: Exception) {
            } finally {
                busy.set(false)
            }
        }
    }

    private fun run(s: UiState, hc: Boolean) {
        val eng = Engine.peek() ?: return
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = LocalDate.now(zone)
        val store = eng.burn.store
        val marks = try { store.fasts() } catch (_: Exception) { emptyList() }
        val meals = try { store.mealTaps() } catch (_: Exception) { emptyList() }
        val typed = try { store.food().map { it.first } } catch (_: Exception) { emptyList() }
        val days = try { eng.dayRecs() } catch (_: Exception) { s.ins?.year.orEmpty() }.filter { !it.date.isBefore(today.minusDays(FoodMath.CRAVE_DAYS + 10L)) }
        val nights = days.mapNotNull { it.night }.map { it.start.toEpochMilli() to it.end.toEpochMilli() }
        val mins = try { eng.minutesRange(today.minusDays(FoodMath.CRAVE_DAYS.toLong()), today) } catch (_: Exception) { emptyMap() }

        // R5: Health Connect's nutrition and hydration, any app
        var intake = Out.state.food.intake
        if (hc) {
            FoodPart.hcAt = now
            val from = today.minusDays(FoodMath.INTAKE_DAYS - 1L).atStartOfDay(zone).toInstant()
            val r = try { kotlinx.coroutines.runBlocking { eng.scaleFood(from, Instant.ofEpochMilli(now)) } } catch (_: Exception) { null }
            if (r != null) intake = FoodMath.intake(r.water, r.protein, DayClock.dayOfMs(now, zone), zone) { label(it) }
        }

        // R6: the meal clock and the 7-day strip
        val eat = FoodMath.eatDays(marks, meals, zone, today.minusDays(FoodMath.CLOCK_DAYS - 1L), today)
        val clock = FoodMath.clock(eat, today, { d -> FoodMath.sleepStartOn(d, nights, zone) }, zone)
        val strip = FoodMath.strip(marks, meals, nights, mins, today, zone)

        // R7: what the cravings follow
        val byDate = days.associateBy { it.date }
        val asleep = days.mapNotNull { r -> r.night?.let { r.date to it.asleep } }.toMap()
        val masks = HashMap<LocalDate, BooleanArray?>()
        fun mask(d: LocalDate): BooleanArray? = masks.getOrPut(d) {
            val m = mins[d] ?: return@getOrPut null
            val rest = (0L..7L).firstNotNullOfOrNull { byDate[d.minusDays(it)]?.rest } ?: return@getOrPut null
            val sleeps = listOfNotNull(byDate[d]?.night, byDate[d.plusDays(1)]?.night) + byDate[d]?.naps.orEmpty()
            DayMath.stressMask(m, rest, DayMath.asleepMask(m, zone, sleeps))
        }
        val stressIn = { t: Long ->
            var worn = 0
            var stressed = 0
            var any = false
            for (k in 1..60) {
                val (d, i) = WallClock.slot(t - k * 60_000L, zone) // C-50 f: minutes since midnight, not the wall clock
                val m = mins[d] ?: continue
                if (i >= m.size) continue
                any = true
                if (m.hr[i] > 0) worn++
                if (mask(d)?.getOrNull(i) == true) stressed++
            }
            if (any) stressed to worn else null
        }
        val crave = FoodMath.cravings(Out.state.food.cravings, now, zone, asleep, marks.map { it.t } + meals + typed, stressIn)
        Out.set { it.copy(food = it.food.copy(intake = intake, clock = clock, strip = strip, crave = crave)) }
    }

    /** An app's name on this phone (its package name when it has none). */
    private fun label(pkg: String): String = try {
        val ctx = Out.app() ?: return pkg
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }
}

package app.small.airlive

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

/*
 * Air Live 4.7, fork X: the experiments' Android side ([ExpPart], a part of the outside hub). It keeps every experiment in
 * filesDir/exp/experiments.json (private, no backup), ticks each day from the data the app already holds (N3) once a minute
 * and whenever the insights change, stores a result when a plan is over, and works out each experiment's days and result
 * for the screens, all on one background thread. The phone's night use is read only while a phone-out-of-the-bedroom
 * experiment runs.
 */
object ExpPart : OutPart {
    private const val CHECK_MS = 60_000L

    private val io by lazy { Executors.newSingleThreadExecutor() }
    private var app: Context? = null
    private var lastCheck = 0L
    private var lastIns: Ins? = null
    /** The experiments; read and written on [io] only. */
    private var list: List<Experiment> = emptyList()

    private fun file(a: Context) = File(File(a.filesDir, "exp"), "experiments.json")

    override fun init(app: Context) {
        this.app = app
        io.execute {
            list = try { file(app).takeIf { it.exists() }?.zText()?.let(ExpStore::parse) } catch (_: Exception) { null }.orEmpty()
            Out.set { it.copy(exp = it.exp.copy(ready = true, list = list)) }
            refresh(app)
        }
    }

    override fun onSecond(now: Long, s: UiState) {
        val a = app ?: return
        if (now - lastCheck < CHECK_MS && s.ins === lastIns) return
        lastCheck = now
        lastIns = s.ins
        io.execute { refresh(a) }
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Exp) return
        val a = app
        when (val x = c.c) {
            ExpCmd.Cleared -> io.execute { list = emptyList(); Out.set { it.copy(exp = ExpUi(true)) } }
            else -> io.execute {
                val days = dayMap()
                val today = DayClock.today(java.time.Clock.systemDefaultZone()) // round 5 C-117: the app's day, by the day's end
                val tags = DayTags.now.keys
                list = when (x) {
                    is ExpCmd.Start -> if (list.any { it.running }) list
                        else list + Experiment(System.currentTimeMillis(), x.habit, x.outcome, x.plan, today)
                    is ExpCmd.Stop -> list.map { if (it.id == x.id) ExpMath.stop(it, days, tags, today) else it }
                    is ExpCmd.Delete -> list.filter { it.id != x.id }
                    is ExpCmd.Tap -> list.map { e ->
                        if (e.id != x.id || !e.inPlan(x.date)) e
                        else e.copy(ticks = java.util.TreeMap(e.ticks).also { t ->
                            when (x.kept) {
                                true -> t[x.date] = Tick(Kept.KEPT, "your tap")
                                false -> t[x.date] = Tick(Kept.NOT, "your tap: not kept")
                                null -> t.remove(x.date)
                            }
                        })
                    }
                    ExpCmd.Cleared -> list
                }
                a?.let { save(it) }
                if (a != null) refresh(a) else publish(days, today, tags, emptyMap())
            }
        }
    }

    private fun dayMap(): Map<LocalDate, DayRec> {
        val d = try { Engine.peek()?.dayRecs() } catch (_: Exception) { null } ?: Out.ui().ins?.year.orEmpty()
        return d.associateBy { it.date }
    }

    /** N3 ticks, finished plans, the views and P8's sleep scores; on [io]. */
    private fun refresh(a: Context) {
        val s = Out.ui()
        val zone = ZoneId.systemDefault()
        val today = DayClock.today(java.time.Clock.system(zone)) // round 5 C-117
        val days = dayMap()
        val tags = DayTags.now.keys
        val eng = Engine.peek()
        var changed = false
        list = list.map { e0 ->
            if (!e0.running) return@map e0
            val k = e0.habit.kind
            val needMin = k == HabitKind.WALK || k == HabitKind.WALK_HOUR || k == HabitKind.NO_LATE_MOVE
            val mins = if (needMin) try { eng?.minutesRange(e0.start, today.minusDays(1)) } catch (_: Exception) { null }.orEmpty() else emptyMap()
            val meals = if (k == HabitKind.WALK || k == HabitKind.NO_LATE_MEAL) try { eng?.burn?.store?.mealTaps() } catch (_: Exception) { null }.orEmpty() else emptyList()
            // a failed read of the phone's use counts as no access (never as a night without the phone)
            val nights = if (k == HabitKind.PHONE && usageAccess(a)) phoneNights(a, days, today, zone) else null
            val usage = nights != null
            val taps = e0.ticks.filterValues { it.src.startsWith("your tap") }.mapValues { it.value.kept == Kept.KEPT }
            val ci = ExpCheckIn(zone, today, days, s.phone.habits, meals, mins, usage, nights.orEmpty(), today.minusDays(7), taps,
                doses = if (k == HabitKind.DOSE) FoodMath.doseTimes(s.out.food) else emptyMap())
            val e = ExpMath.finishIfDue(ExpMath.tick(e0, ci), days, tags, today)
            if (e != e0) changed = true
            e
        }
        if (changed) save(a)
        val scores = try {
            eng?.hist?.scoreMap()?.filterKeys { !it.isBefore(today.minusDays(WorstNight.WEEKS * 7L)) }?.mapNotNull { (d, m) -> m["sleepScore"]?.let { d to it } }?.toMap()
        } catch (_: Exception) { null }.orEmpty()
        publish(days, today, tags, scores)
    }

    private fun publish(days: Map<LocalDate, DayRec>, today: LocalDate, tags: Set<LocalDate>, scores: Map<LocalDate, Double>) {
        val views = list.associate { it.id to ExpMath.view(it, days, tags, today) }
        val l = list
        Out.set { it.copy(exp = it.exp.copy(ready = true, list = l, views = views, scores = scores.ifEmpty { it.exp.scores }, today = today)) }
    }

    /** The phone's use around the band's nights of the last week (the same reading as the PHONE page's, E1). */
    private fun phoneNights(a: Context, days: Map<LocalDate, DayRec>, today: LocalDate, zone: ZoneId): List<NightUse>? {
        val now = System.currentTimeMillis()
        val ev = ArrayList<UseEv>()
        try {
            val q = (a.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(now - 8 * 86_400_000L, now)
            val e = UsageEvents.Event()
            while (q.hasNextEvent()) {
                q.getNextEvent(e)
                if (e.eventType == 15 || e.eventType == 16) ev += UseEv(e.timeStamp, e.eventType, "")
            }
        } catch (_: Exception) {
            return null
        }
        val screen = PhoneMath.screenOn(ev, now)
        val nights = days.values.filter { it.night != null && !it.date.isBefore(today.minusDays(7)) }.map { it.date to it.night!! }
        return PhoneMath.nights(nights, screen)
    }

    private fun save(a: Context) {
        try {
            val f = file(a)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, (ExpStore.toJson(list)).toByteArray(), tmp)
        } catch (_: Exception) {}
    }
}

package app.small.airlive

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import java.time.Instant
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 3.2: what the BURN page shows and sets. Settings live in the app's private preferences; logs in its private files. */
data class BurnUi(
    val still: StillCfg = StillCfg(),
    val stillNow: StillNow? = null,
    val plan: Plan = Plan.DEFAULT,
    val live: CircuitLive? = null,
    val coachOn: Boolean = false,
    val band: BurnBand = BurnBand(),
    val alerts: AlertCfg = AlertCfg(),
    val meals: MealCfg = MealCfg(),
    val fastCfg: FastCfg = FastCfg(),
    val target: Double? = null,
    val runs: List<CircuitRun> = emptyList(),
    val ins: BurnIns? = null,
    /** L1: null = this phone cannot read the band's steps with Air Live closed; else whether that is allowed. */
    val bgBand: Boolean? = null,
    val hasProximity: Boolean = true,
    /** L7 / A8: the newest live cue and when (epoch ms). */
    val cue: Pair<Cue, Long>? = null,
)

/** L3: a circuit in progress. [left]: rest or plank seconds left; COOL = the minute after, for the heart's drop (L5). */
data class CircuitLive(
    val plan: Plan, val index: Int, val reps: List<Int>, val phase: Phase, val left: Int, val startedAt: Long,
    val restHr: Int? = null, val peak: Int? = null, val near: Boolean = false, val coolLeft: Int = 0, val endedAt: Long? = null,
    /** CIRCUIT-05: the minutes sat still when it started (15 or more, outside quiet hours), else null. */
    val stillMin: Int? = null,
) {
    enum class Phase { WORK, REST, COOL }

    val current: Exercise? get() = plan.items.getOrNull(index)
    val next: Exercise? get() = plan.items.getOrNull(index + 1)
}

/** What the BURN page asks for. */
sealed interface BurnCmd {
    data class SetStill(val cfg: StillCfg) : BurnCmd
    data class SetPlan(val plan: Plan) : BurnCmd
    data class SetCoach(val on: Boolean, val band: BurnBand) : BurnCmd
    data class SetAlerts(val cfg: AlertCfg) : BurnCmd
    data class SetMeals(val cfg: MealCfg) : BurnCmd
    data class SetFast(val cfg: FastCfg) : BurnCmd
    data class Fast(val first: Boolean) : BurnCmd
    data class Food(val kcal: Int) : BurnCmd
    data class Weight(val kg: Double) : BurnCmd
    data class Target(val kg: Double?) : BurnCmd
    data object Ate : BurnCmd
    data object Start : BurnCmd
    data object Plus : BurnCmd
    data object Minus : BurnCmd
    data object Done : BurnCmd
    data object SkipRest : BurnCmd
    data object Stop : BurnCmd
    data object AllowBandBackground : BurnCmd
    data object AllowWeight : BurnCmd
    data object ApplyLevel : BurnCmd
}

/**
 * 3.2 L1-L14 on the phone: the settings, the circuit with its sensors, counts and sounds, and the live heart cues (L7,
 * A8) from the band's live heart rate. Runs inside [Engine]; holds the application context only.
 */
class BurnCtl(
    private val app: Context,
    private val get: () -> UiState,
    private val set: (BurnUi) -> Unit,
    private val snd: () -> Sounds?,
    private val changed: () -> Unit,
) {
    val store = NudgeStore(app)
    private val sm = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val coach = ZoneCoach(0, 0)
    private val watch = HeartWatch()
    private val motionReps = MotionReps()
    private val jumpReps = JumpReps()
    private val nearReps = NearReps()
    private var sensing: Counting? = null
    private var proxMax = 5f
    private val hr = ArrayList<Pair<Long, Int>>()
    private var secN = 0L

    fun load(): BurnUi = BurnUi(
        still = store.still, plan = store.plan, coachOn = store.coach, band = store.band, alerts = store.alerts, meals = store.meals,
        fastCfg = store.fast, target = store.target, runs = store.runs(), hasProximity = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null,
    )

    private val b: BurnUi get() = get().burn

    fun cmd(c: BurnCmd, askHealth: (Set<String>) -> Unit) {
        val now = System.currentTimeMillis()
        when (c) {
            is BurnCmd.SetStill -> { store.still = c.cfg; set(b.copy(still = c.cfg)); Nudges.arm(app) }
            is BurnCmd.SetPlan -> { store.plan = c.plan; set(b.copy(plan = c.plan)); Nudges.arm(app); changed() }
            is BurnCmd.SetCoach -> { store.coach = c.on; store.band = c.band; coach.reset(); set(b.copy(coachOn = c.on, band = c.band)); changed() }
            is BurnCmd.SetAlerts -> { store.alerts = c.cfg; set(b.copy(alerts = c.cfg)) }
            is BurnCmd.SetMeals -> { store.meals = c.cfg; set(b.copy(meals = c.cfg)); Nudges.arm(app); changed() }
            is BurnCmd.SetFast -> { store.fast = c.cfg; set(b.copy(fastCfg = c.cfg)); Nudges.arm(app) }
            is BurnCmd.Fast -> { store.append("fasting.csv", FastMark(now, c.first).line()); changed() }
            is BurnCmd.Food -> { if (c.kcal in 1..5000) store.append("food.csv", "$now,${c.kcal}"); changed() }
            is BurnCmd.Weight -> { if (c.kg in 20.0..400.0) store.append("weights.csv", String.format(java.util.Locale.US, "%d,%.2f", now, c.kg)); changed() }
            is BurnCmd.Target -> { store.target = c.kg; set(b.copy(target = c.kg)); changed() }
            BurnCmd.Ate -> { store.append("meals.csv", "$now"); Nudges.arm(app); changed() }
            BurnCmd.Start -> start()
            BurnCmd.Plus -> addRep(1, sound = false)
            BurnCmd.Minus -> b.live?.let { l -> set(b.copy(live = l.copy(reps = l.reps.mapIndexed { k, v -> if (k == l.index) max(0, v - 1) else v }))) }
            BurnCmd.Done -> setDone()
            BurnCmd.SkipRest -> b.live?.takeIf { it.phase == CircuitLive.Phase.REST }?.let { next(it) }
            BurnCmd.Stop -> stop()
            BurnCmd.AllowBandBackground -> askHealth(setOf(HealthReader.BACKGROUND))
            BurnCmd.AllowWeight -> askHealth(setOf(HealthReader.WEIGHT))
            BurnCmd.ApplyLevel -> b.ins?.level?.takeIf { it.changes.isNotEmpty() }?.let { lv ->
                val map = lv.changes.toMap()
                val plan = b.plan.copy(items = b.plan.items.map { map[it] ?: it })
                cmd(BurnCmd.SetPlan(plan), askHealth)
            }
        }
    }

    // ------------------------------------------------------------ L3 the circuit

    private fun fresh(s: UiState): Int? = if (s.connected && s.bpm != null && s.hrStaleS < 3) s.bpm else null

    private fun start() {
        val s = get()
        if (b.live != null) return
        val plan = b.plan
        val now = System.currentTimeMillis()
        // the heart at the start: the lowest live reading of the minute before (only with the band live)
        val rest = if (fresh(s) != null) s.hrHistory.takeLast(60).minOrNull() else null
        val still = b.stillNow?.takeIf { it.quiet == null && it.stillMin >= 15 }?.stillMin
        hr.clear()
        store.append("nudged.csv", Nudged(now, "circuit").line())
        Nudges.cancelStill(app)
        resetCounters()
        set(b.copy(live = CircuitLive(plan, 0, List(plan.items.size) { 0 }, CircuitLive.Phase.WORK, workLeft(plan.items.first()), now, restHr = rest, stillMin = still)))
        sensors(true)
        try { snd()?.chirp() } catch (_: Exception) {}
    }

    private fun workLeft(e: Exercise) = if (e.timed) e.reps else 0

    private fun resetCounters() { motionReps.reset(); jumpReps.reset(); nearReps.reset() }

    private fun addRep(n: Int, sound: Boolean = true) {
        val l = b.live ?: return
        if (l.phase != CircuitLive.Phase.WORK || n <= 0) return
        val reps = l.reps.mapIndexed { k, v -> if (k == l.index) v + n else v }
        set(b.copy(live = l.copy(reps = reps)))
        if (sound) try { snd()?.tick() } catch (_: Exception) {}
        val e = l.current ?: return
        if (!e.timed && reps[l.index] >= e.reps) setDone()
    }

    /** The current exercise is over (target reached, the clock ran out, or Done): a sound and a buzz, then rest or the end. */
    private fun setDone() {
        val l = b.live ?: return
        if (l.phase != CircuitLive.Phase.WORK) return
        try { snd()?.chime() } catch (_: Exception) {}
        Buzz.play(app, Buzz.SET)
        if (l.index >= l.plan.items.size - 1) return finish(l)
        if (l.plan.restS <= 0) return next(l)
        set(b.copy(live = l.copy(phase = CircuitLive.Phase.REST, left = l.plan.restS)))
        sensors(false)
    }

    private fun next(l: CircuitLive) {
        val i = l.index + 1
        val e = l.plan.items.getOrNull(i) ?: return finish(l)
        resetCounters()
        set(b.copy(live = l.copy(index = i, phase = CircuitLive.Phase.WORK, left = workLeft(e))))
        sensors(true)
        try { snd()?.chirp() } catch (_: Exception) {}
    }

    private fun finish(l: CircuitLive) {
        sensors(false)
        val now = System.currentTimeMillis()
        if (hr.isNotEmpty()) set(b.copy(live = l.copy(phase = CircuitLive.Phase.COOL, coolLeft = 60, endedAt = now)))
        else save(l.copy(endedAt = now), null)
    }

    private fun stop() {
        val l = b.live ?: return
        if (l.phase == CircuitLive.Phase.COOL) return save(l, null)
        if (l.reps.sum() > 0) finish(l) else { sensors(false); set(b.copy(live = null)) }
    }

    private fun save(l: CircuitLive, drop: Int?) {
        val end = l.endedAt ?: System.currentTimeMillis()
        val run = CircuitRun(l.startedAt, end, l.plan.items.map { it.name }, l.reps, l.plan.items.map { it.reps }, l.restHr, l.peak, drop)
        store.append("circuits.csv", run.line())
        set(b.copy(live = null, runs = b.runs + run))
        sensors(false)
        Nudges.arm(app)
        changed()
    }

    /** Once a second from the engine: the circuit's clocks and heart, the live cues, the still alert's status line. */
    fun second(nowMs: Long, s: UiState) {
        secN++
        val f = fresh(s)
        val l = b.live
        if (l != null) {
            nearReps.tick(SystemClock.elapsedRealtime()).let { if (it > 0) addRep(it) }
            val cur = b.live ?: return
            if (f != null) hr += nowMs to f
            val peak = if (f != null && cur.phase != CircuitLive.Phase.COOL) max(cur.peak ?: 0, f) else cur.peak
            when (cur.phase) {
                CircuitLive.Phase.WORK -> {
                    val e = cur.current
                    if (e != null && e.timed) {
                        val reps = cur.reps.mapIndexed { k, v -> if (k == cur.index) v + 1 else v }
                        set(b.copy(live = cur.copy(reps = reps, left = max(0, e.reps - reps[cur.index]), peak = peak)))
                        if (reps[cur.index] >= e.reps) setDone()
                    } else if (peak != cur.peak) set(b.copy(live = cur.copy(peak = peak)))
                }
                CircuitLive.Phase.REST -> {
                    val left = cur.left - 1
                    if (left <= 0) next(cur.copy(peak = peak)) else set(b.copy(live = cur.copy(left = left, peak = peak)))
                    if (left == 3) try { snd()?.tick() } catch (_: Exception) {}
                }
                CircuitLive.Phase.COOL -> {
                    val left = cur.coolLeft - 1
                    if (left > 0) set(b.copy(live = cur.copy(coolLeft = left)))
                    else {
                        val end = cur.endedAt ?: nowMs
                        val atEnd = hr.filter { it.first in (end - 15_000)..end }.maxOfOrNull { it.second }
                        val after = hr.filter { it.first in (end + 57_000)..(end + 63_000) }.map { it.second }
                        val drop = if (atEnd != null && after.isNotEmpty()) atEnd - after.average().roundToInt() else null
                        save(cur, drop)
                        try { snd()?.chime() } catch (_: Exception) {}
                    }
                }
            }
        }
        cues(nowMs, s, f)
        if (secN % 30 == 1L) stillStatus(nowMs, s)
    }

    /** L7 coach and A8 alerts from the band's live heart rate (only while the live link runs). */
    private fun cues(nowMs: Long, s: UiState, f: Int?) {
        val sec = nowMs / 1000
        val age = s.age
        if (b.coachOn && age != null) {
            coach.lo = b.band.lo(age)
            coach.hi = b.band.hi(age)
            coach.feed(sec, f)?.let { c ->
                Buzz.play(app, if (c == Cue.ABOVE) Buzz.ABOVE else Buzz.BELOW)
                set(b.copy(cue = c to nowMs))
            }
        }
        val moving = s.recording || s.spm != null || s.doing in setOf(Doing.WALK, Doing.RUN, Doing.BIKE) || b.live != null
        watch.feed(sec, f, moving, s.zones, b.alerts)?.let { c ->
            Buzz.play(app, Buzz.HEART)
            val bpm = f ?: 0
            when (c) {
                Cue.HIGH_STILL -> Nudges.heartAlert(app, "Heart $bpm bpm while still", "Over ${b.alerts.highStill} for 2 minutes without moving · the band's live heart rate")
                Cue.LOW -> Nudges.heartAlert(app, "Heart $bpm bpm", "At or under your floor of ${b.alerts.floor} for a minute · the band's live heart rate")
                else -> Nudges.heartAlert(app, "Out of zone ${b.alerts.zone}: $bpm bpm", "Outside the zone you picked for 30 seconds")
            }
            set(b.copy(cue = c to nowMs))
        }
    }

    /** L1's status line on the card, worked out the same way the alarm does (the phone's steps only). */
    private fun stillStatus(nowMs: Long, s: UiState) {
        val last = s.marks.lastOrNull()
        val since = if (last?.what == Doing.STILL) maxOf(last.t, store.stillRestart) else null
        val z = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault())
        val d = StillMath.decide(
            store.still, nowMs, z.hour * 60 + z.minute, since, last?.what, null, null, s.recording, b.live != null, Nudges.dnd(app), false, store.lastStillAlert,
        )
        if (d != b.stillNow || store.still != b.still) set(b.copy(stillNow = d, still = store.still))
    }

    fun reloadSettings() = set(b.copy(still = store.still))

    // ------------------------------------------------------------ L4 counting sensors (only while a circuit's set runs on screen)

    private var visible = false

    fun onVisible(v: Boolean) {
        visible = v
        sensors(b.live?.phase == CircuitLive.Phase.WORK)
    }

    private fun sensors(on: Boolean) {
        val want = if (on && visible) b.live?.current?.count?.takeIf { it == Counting.NEAR || it == Counting.MOTION || it == Counting.JUMP } else null
        if (want == sensing) return
        sm.unregisterListener(listener)
        sensing = want
        when (want) {
            Counting.NEAR -> sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { proxMax = it.maximumRange; sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
            Counting.MOTION, Counting.JUMP -> sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(listener, it, 20_000) }
            else -> {}
        }
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val t = e.timestamp / 1_000_000
            when (e.sensor.type) {
                Sensor.TYPE_PROXIMITY -> {
                    val near = e.values[0] < proxMax && e.values[0] < 5f
                    val n = nearReps.feed(SystemClock.elapsedRealtime(), near)
                    b.live?.let { if (it.near != near) set(b.copy(live = it.copy(near = near))) }
                    if (n > 0) addRep(n)
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / 9.80665f
                    val rep = if (sensing == Counting.JUMP) jumpReps.feed(t, g) else motionReps.feed(t, g)
                    if (rep) addRep(1)
                }
            }
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    fun close() = sm.unregisterListener(listener)
}

package app.small.airlive

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import kotlin.math.sqrt

/*
 * 4.9 fork B, the Android side: [BedsidePart] on the outside hub and [BedsideAlarm], which the 4.3 wake window's alarm
 * (Pings, OutPing.kt) calls as it rings, snoozes and stops. P16: while the alarm rings, a mission counts the phone's steps
 * (step detector) or squats (the C7 rep counter on the accelerometer) and stops the alarm when done; a plain Stop appears
 * after 10 minutes. P18: after a stop, the band's live heart rate and the wake window's motion listener watch for 20 minutes
 * and ring the alarm again (at most 3 times a morning). The logs sit in filesDir/bedside; nothing leaves the phone.
 */

object BedsidePart : OutPart {
    override fun init(app: Context) = BedsideAlarm.init(app)

    override fun onBpm(now: Long, bpm: Int, rrMs: List<Int>) = BedsideAlarm.beat(now, bpm)

    override fun onSecond(now: Long, s: UiState) = BedsideAlarm.tick(now, s)

    override fun holds(s: UiState): String? = if (s.out.bedside.proof != null) "Wake proof" else null

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Switch && c.key == BedsideKeys.PROOF && !c.on) { BedsideAlarm.endProof(); return }
        if (c !is OutCmd.Bedside) return
        when (c.c) {
            BedsideCmd.Cleared -> BedsideAlarm.cleared()
            BedsideCmd.EndProof -> BedsideAlarm.endProof()
        }
    }

    override fun stopHolds() = BedsideAlarm.endProof()
}

object BedsideAlarm {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val io by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "bedside-io").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private var app: Context? = null
    private var dir: File? = null
    private var sm: SensorManager? = null
    private var run: MissionRun? = null
    private var watch: ProofWatch? = null
    private var middle: LiveMiddle? = null
    /** The armed window (its end, epoch ms) the live middle belongs to. */
    private var middleFor: Long? = null
    private var rings = 0
    private var ringsDay: LocalDate? = null
    private var listening = false

    fun init(a: Context) {
        app = a
        dir = File(a.filesDir, "bedside")
        sm = a.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        io.execute {
            val now = System.currentTimeMillis()
            val m = BedsideLogs.keep(BedsideLogs.parseMissions(read("missions.csv")), { it.t }, now)
            val p = BedsideLogs.keep(BedsideLogs.parseProofs(read("proofs.csv")), { it.t }, now)
            Out.set { it.copy(bedside = it.bedside.copy(ready = true, missions = m, proofs = p)) }
        }
    }

    private fun read(name: String): String = try { dir?.let { File(it, name) }?.takeIf { it.exists() }?.zText().orEmpty() } catch (_: Exception) { "" }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        io.execute {
            try {
                d.mkdirs()
                val f = File(d, name)
                val tmp = File(d, "$name.tmp")
                SafeIo.writeAtomic(f, text.toByteArray(), tmp)
            } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- feeds

    /** Each live beat: the night's middle while the window is armed, and the proof while it watches. */
    fun beat(now: Long, bpm: Int) {
        val w = Out.state.ping.wake
        if (w != null && w.ringing == null && w.snoozeTo == null && w.lightAt == null && now < w.endAt) {
            if (middleFor != w.endAt) { middle = LiveMiddle(); middleFor = w.endAt }
            middle?.add(bpm)
        }
        watch?.beat(now, bpm)
    }

    /** A motion second from the wake window's motion listener (Pings.moved). */
    fun moved(t: Long) { watch?.moved(t) }

    fun tick(now: Long, s: UiState) {
        run?.let { r ->
            val u = r.ui(now)
            val old = s.out.bedside.mission
            if (u != old) {
                Out.set { it.copy(bedside = it.bedside.copy(mission = u)) }
                // the 10-minute plain Stop: the alarm notification gets its Stop back
                if (u.plainStop && old?.plainStop != true) app?.let { PingDroid.repostRing(it) }
            }
        }
        val w = watch ?: return
        val p = s.out.bedside.proof ?: return
        when (val st = w.check(now)) {
            ProofState.RING -> {
                watch = null
                rings++
                val log = ProofLog(now, w.middle, ((now - w.stopAt) / 1000).toInt())
                val all = s.out.bedside.proofs + log
                write("proofs.csv", all.joinToString("") { it.line() + "\n" })
                Out.set { it.copy(bedside = it.bedside.copy(proof = null, proofs = all)) }
                Pings.proofRing(now)
            }
            ProofState.OVER -> endProof()
            else -> {
                val u = p.copy(state = st, avg = w.avg, stillSince = w.stillSince, rings = rings)
                if (u != p) Out.set { it.copy(bedside = it.bedside.copy(proof = u)) }
            }
        }
    }

    // ---------------------------------------------------------------- the alarm (called by Pings on the main thread)

    /** The alarm starts ringing: a new mission for this ring (a ring also ends any proof watch). */
    fun ringing(ctx: Context, why: WakeWhy, at: Long) {
        stopWatch()
        sensors(null)
        val now = System.currentTimeMillis()
        val m = Mission.of(Out.pref(BedsideKeys.MISSION))
        val fb = Missions.fallback(
            m, sm?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null, Doings.allowed(ctx), sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
        )
        val r = MissionRun(m, now, fb)
        run = r
        if (m != Mission.TAP && fb == null) sensors(m)
        Out.set { it.copy(bedside = it.bedside.copy(mission = r.ui(now), proofNote = null)) }
    }

    /** False while a mission still holds Stop back. */
    fun stopAllowed(now: Long): Boolean = run?.canStop(now) ?: true

    /** The alarm notification's line while Stop waits for the mission (null = Stop is on). */
    fun pendingWords(): String? = run?.takeIf { !it.canStop(System.currentTimeMillis()) }?.let { "Stop needs ${it.mission.label.lowercase()}: open the alarm screen" }

    /** Snoozed: the mission comes back with the next ring. */
    fun snoozed() {
        run = null
        sensors(null)
        Out.set { it.copy(bedside = it.bedside.copy(mission = null)) }
    }

    /** The alarm (or the armed window) was turned off; [wasRinging] = it was ringing, so P18 may watch. */
    fun stopped(ctx: Context, now: Long, wasRinging: Boolean) {
        val r = run
        run = null
        sensors(null)
        if (r != null && r.mission != Mission.TAP) {
            val log = MissionLog(r.ringAt, r.mission, ((now - r.ringAt) / 1000).toInt().coerceAtLeast(0), r.how(now))
            val all = Out.state.bedside.missions + log
            write("missions.csv", all.joinToString("") { it.line() + "\n" })
            Out.set { it.copy(bedside = it.bedside.copy(missions = all)) }
        }
        Out.set { it.copy(bedside = it.bedside.copy(mission = null)) }
        if (!wasRinging || !Out.on(BedsideKeys.PROOF)) return
        val day = LocalDate.now(ZoneId.systemDefault())
        if (ringsDay != day) { ringsDay = day; rings = 0 }
        if (rings >= ProofWatch.MAX_RINGS) {
            note("The alarm rang again ${ProofWatch.MAX_RINGS} times this morning: the wake proof rests until tomorrow.")
            return
        }
        val mid = Proof.middle(middle, AsleepTest.bandRest(Out.ui()))
        if (mid == null) {
            note("No sleeping level (no live heart rate overnight and no resting heart rate from the band), so the wake proof did not start.")
            return
        }
        watch = ProofWatch(now, mid.first)
        PingDroid.motion(ctx, true)
        Out.set { it.copy(bedside = it.bedside.copy(proof = ProofUi(now, mid.first, mid.second, rings = rings), proofNote = null)) }
    }

    private fun note(t: String) = Out.set { it.copy(bedside = it.bedside.copy(proofNote = t)) }

    private fun stopWatch() {
        if (watch == null && Out.state.bedside.proof == null) return
        watch = null
        Out.set { it.copy(bedside = it.bedside.copy(proof = null)) }
    }

    /** "I'm up", the switch off, the window's end or the record service's Stop. */
    fun endProof() {
        if (watch == null && Out.state.bedside.proof == null) return
        stopWatch()
        val a = app
        if (a != null && Out.state.ping.wake == null) PingDroid.motion(a, false)
        main.post { Out.recheck() }
    }

    fun cleared() {
        Out.set { it.copy(bedside = it.bedside.copy(missions = emptyList(), proofs = emptyList(), proofNote = null)) }
    }

    // ---------------------------------------------------------------- the mission's sensors

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val r = run ?: return
            val now = System.currentTimeMillis()
            val n = e.values.firstOrNull()?.toInt()?.coerceIn(1, 5) ?: 1
            var done = false
            repeat(n) { if (r.step(now)) done = true }
            progress(r, now, done)
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private val accelListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val r = run ?: return
            if (e.values.size < 3) return
            val v = e.values
            val g = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) / SensorManager.GRAVITY_EARTH
            val now = System.currentTimeMillis()
            val before = r.count
            val done = r.accel(now, g)
            if (done || r.count != before) progress(r, now, done)
        }
        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun progress(r: MissionRun, now: Long, done: Boolean) {
        Out.set { it.copy(bedside = it.bedside.copy(mission = r.ui(now))) }
        if (done) main.post { Out.cmd(OutCmd.Ping(PingCmd.WakeOff)) }
    }

    /** The mission's sensor on ([m] = steps or squats) or every one off (null). */
    private fun sensors(m: Mission?) {
        val s = sm ?: return
        if (listening) {
            try { s.unregisterListener(stepListener); s.unregisterListener(accelListener) } catch (_: Exception) {}
            listening = false
        }
        when (m) {
            Mission.STEPS -> s.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let { listening = s.registerListener(stepListener, it, SensorManager.SENSOR_DELAY_FASTEST) }
            Mission.SQUATS -> s.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { listening = s.registerListener(accelListener, it, SensorManager.SENSOR_DELAY_GAME) }
            else -> {}
        }
    }
}

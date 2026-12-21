package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.sqrt

/*
 * Air Live 4.4 the phone sensing part's Android side: the sensors (each only while something needs it), the click track,
 * the GPS of the stride walk and the bed-motion nights file (app-private, never uploaded). Every call on the main thread
 * except the click track's own thread.
 */
@SuppressLint("StaticFieldLeak")
internal object SenseDroid : SenseHooks {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var app: Context? = null
    private val sm: SensorManager? get() = app?.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val nightsFile: File? get() = app?.let { File(it.filesDir, "sense/bed.csv") }

    override fun stopAll() {
        metro(false)
        bed(false)
        calibrate(false)
        indoor(false)
        app?.let { keyHold(it, false) }
    }

    fun init(ctx: Context) {
        if (app != null) return
        app = ctx
        SenseTests.beat = { b -> main.post { testClicks?.stop(); testClicks = b?.let { Clicker(it).also { c -> c.start() } } } }
        val m = sm
        val missing = listOfNotNull(
            if (m?.getDefaultSensor(Sensor.TYPE_LIGHT) == null) "light" else null,
            if (m?.getDefaultSensor(Sensor.TYPE_PROXIMITY) == null) "proximity" else null,
        )
        val nights = try { nightsFile?.takeIf { it.exists() }?.zLines()?.mapNotNull(BedNight::parse).orEmpty() } catch (_: Exception) { emptyList() }
        PhoneSense.set {
            it.copy(
                placeMissing = missing,
                metro = it.metro.copy(target = target(), runs = MetroRun.list(Out.pref(SenseKeys.METRO_RUNS))),
                bed = it.bed.copy(nights = nights.sortedBy { n -> n.start }),
                pace = stride(it.pace),
            )
        }
    }

    // ------------------------------------------------------------ the second

    override fun second(now: Long, s: UiState) {
        val a = app ?: return
        val x = s.out.sense
        placeSensors(needPlace(a, s))
        shakeSensor(needShake(a, s), Engine.get(a).isVisible())
        keyHold(a, VolumeMark.hold(Out.on(SenseKeys.VOLUME_OFF), s.recording, screenOn(a), Lab.running))
        keepDesk(now)
        if (x.metro.on) metroSecond(now, s)
        if (x.bed.on) bedSecond(now)
        if (x.pace.calibrating || x.pace.indoor) paceSecond(now, x.pace)
        val st = stride(x.pace)
        if (st.strideM != x.pace.strideM || st.strideFrom != x.pace.strideFrom) PhoneSense.set { it.copy(pace = stride(it.pace)) }
        val m = x.mark
        if (m.today > 0 && m.lastAt != null && day(m.lastAt) != day(now)) PhoneSense.set { it.copy(mark = it.mark.copy(today = 0)) }
    }

    private fun day(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

    override fun cmd(c: SenseCmd) {
        when (c) {
            is SenseCmd.Metro -> metro(c.on)
            is SenseCmd.MetroTarget -> {
                val v = c.spm.coerceIn(SenseMath.METRO_MIN, SenseMath.METRO_MAX)
                Out.setPref(SenseKeys.METRO_TARGET, v.toString())
                PhoneSense.set { it.copy(metro = it.metro.copy(target = v)) }
                if (metroClicks != null) { metroClicks?.stop(); metroClicks = Clicker(v).also { it.start() }; metroSecs.clear() }
            }
            SenseCmd.MetroForget -> { Out.setPref(SenseKeys.METRO_RUNS, null); PhoneSense.set { it.copy(metro = it.metro.copy(runs = emptyList())) } }
            is SenseCmd.Bed -> bed(c.on)
            is SenseCmd.DeleteNight -> {
                val left = Out.state.sense.bed.nights.filter { it.start != c.start }
                saveNights(left)
                PhoneSense.set { it.copy(bed = it.bed.copy(nights = left)) }
            }
            is SenseCmd.Calibrate -> calibrate(c.on)
            is SenseCmd.Indoor -> indoor(c.on)
            SenseCmd.ForgetStride -> {
                Out.setPref(SenseKeys.STRIDE, null)
                Out.setPref(SenseKeys.STRIDE_AT, null)
                PhoneSense.set { it.copy(pace = stride(it.pace)) }
            }
            SenseCmd.Mark -> mark("button")
            is SenseCmd.NameMark -> {
                val a = app ?: return
                Engine.get(a).note(NoteCmd.Put(HrNote(c.at, c.kind, if (c.kind == NoteKind.CUSTOM) "Marker" else "")))
                PhoneSense.set { it.copy(mark = it.mark.copy(how = c.kind.label)) }
            }
        }
    }

    // ------------------------------------------------------------ C18 where is the phone

    private var placeOn = false
    private val tracker = PlaceTracker()
    private val mags = FloatArray(20)
    private var magN = 0
    private var magI = 0
    private var gx = 0f
    private var gy = 0f
    private var gz = 0f
    private var gSeen = false
    private var lux: Float? = null
    private var near: Boolean? = null
    private var proxMax = 5f
    private var lastClass = 0L

    // 5.1.3: a live circuit keeps them only while Air Live is on screen or a recording runs. Before, after the app went quiet
    // the circuit's last state (only the tick updates it) left the accelerometer, light and proximity sensors on for good.
    private fun needPlace(a: Context, s: UiState): Boolean =
        Engine.get(a).isVisible() || (Lab.running && Lab.ui.run?.kind == "gait") || (s.burn.live != null && s.recording)

    private val placeCheck = object : Runnable {
        override fun run() {
            val a = app ?: return
            if (!placeOn) return
            placeSensors(needPlace(a, Out.ui()))
            if (placeOn) main.postDelayed(this, 5_000)
        }
    }

    private fun placeSensors(on: Boolean) {
        val m = sm ?: return
        if (on == placeOn) return
        placeOn = on
        if (on) {
            magN = 0; magI = 0; gSeen = false; lux = null; near = null
            m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { m.registerListener(placeListener, it, 100_000) }
            m.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { m.registerListener(placeListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
            m.getDefaultSensor(Sensor.TYPE_PROXIMITY)?.let { proxMax = it.maximumRange; m.registerListener(placeListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
            main.removeCallbacks(placeCheck)
            main.postDelayed(placeCheck, 5_000)
        } else {
            m.unregisterListener(placeListener)
            main.removeCallbacks(placeCheck)
        }
    }

    private val placeListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            when (e.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> {
                    val v = e.values
                    if (v.size < 3) return
                    if (!gSeen) { gx = v[0]; gy = v[1]; gz = v[2]; gSeen = true }
                    else { gx += (v[0] - gx) * 0.2f; gy += (v[1] - gy) * 0.2f; gz += (v[2] - gz) * 0.2f }
                    mags[magI] = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                    magI = (magI + 1) % mags.size
                    magN = minOf(magN + 1, mags.size)
                    val now = System.currentTimeMillis()
                    if (now - lastClass >= 1_000 && magN >= 10) {
                        lastClass = now
                        val p = PlaceRules.classify(PlaceIn(gx, gy, gz, Jitter.mg(mags, magN), lux, near))
                        val changed = tracker.feed(p)
                        PhonePlace.put(tracker.place, now)
                        if (changed) PhoneSense.set { it.copy(place = tracker.place, placeAt = now) }
                    }
                }
                Sensor.TYPE_LIGHT -> lux = e.values.firstOrNull()
                Sensor.TYPE_PROXIMITY -> near = e.values.firstOrNull()?.let { it < proxMax && it < 5f }
            }
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private var deskWritten = 0L

    /** Keep the desk sighting for the still alert (at most once a minute); drop it once the phone is seen elsewhere. */
    private fun keepDesk(now: Long) {
        val line = PhonePlace.deskLine(now)
        if (line != null) {
            if (now - deskWritten >= 60_000) { deskWritten = now; Out.setPref(SenseKeys.DESK, line) }
        } else if (PhonePlace.now(now) != null && Out.pref(SenseKeys.DESK) != null) {
            deskWritten = 0
            Out.setPref(SenseKeys.DESK, null)
        }
    }

    // ------------------------------------------------------------ steps (C15, C19): the phone's own step detector

    private val steps = ArrayList<Long>()
    private var stepsOn = false
    private var stepCount = 0

    private fun stepsAllowed(): Boolean = app?.let { Doings.allowed(it) } == true

    private fun stepSensor() {
        val x = Out.state.sense
        val want = x.metro.on || x.pace.calibrating || x.pace.indoor
        val m = sm ?: return
        if (want == stepsOn) return
        stepsOn = want
        if (want) {
            steps.clear()
            m.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let { m.registerListener(stepListener, it, SensorManager.SENSOR_DELAY_FASTEST) }
        } else m.unregisterListener(stepListener)
    }

    private val stepListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val now = System.currentTimeMillis()
            steps.add(now)
            while (steps.isNotEmpty() && now - steps.first() > 30_000) steps.removeAt(0)
            stepCount++
            if (calOn && firstFix) calSteps++
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun noStepSensor(): Boolean = sm?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) == null

    // ------------------------------------------------------------ C15 step metronome

    private var metroClicks: Clicker? = null
    private var testClicks: Clicker? = null
    private var metroStart = 0L
    private var metroSteps0 = 0
    private val metroSecs = ArrayList<Pair<Int, Int>>()

    private fun target(): Int = Out.pref(SenseKeys.METRO_TARGET)?.toIntOrNull()?.coerceIn(SenseMath.METRO_MIN, SenseMath.METRO_MAX) ?: SenseMath.METRO_DEFAULT

    private fun metro(on: Boolean) {
        val cur = Out.state.sense.metro
        if (on == cur.on) return
        if (on) {
            val why = when {
                !stepsAllowed() -> "Needs Physical activity to count your steps: the clicks play without it."
                noStepSensor() -> "This phone has no step detector: the clicks play, your rhythm cannot be counted."
                else -> null
            }
            val t = target()
            metroStart = System.currentTimeMillis()
            metroSteps0 = stepCount
            metroSecs.clear()
            metroClicks?.stop()
            metroClicks = Clicker(t).also { it.start() }
            PhoneSense.set { it.copy(metro = it.metro.copy(on = true, target = t, since = metroStart, cadence = null, beatsPerStep = null, steps = 0, why = why)) }
        } else {
            metroClicks?.stop()
            metroClicks = null
            val run = SenseMath.summary(metroStart, cur.target, metroSecs)
            val runs = run?.let { SenseMath.keepRun(cur.runs, it) } ?: cur.runs
            if (run != null) Out.setPref(SenseKeys.METRO_RUNS, MetroRun.join(runs))
            metroSecs.clear()
            PhoneSense.set { it.copy(metro = it.metro.copy(on = false, since = null, cadence = null, beatsPerStep = null, runs = runs)) }
        }
        stepSensor()
    }

    private fun metroSecond(now: Long, s: UiState) {
        val cad = SenseMath.cadence(steps, now)
        val bpm = s.bpm?.takeIf { s.connected && s.hrStaleS < 5 }
        val bps = SenseMath.beatsPerStep(bpm, cad)
        if (cad != null && bpm != null) metroSecs.add(cad to bpm) else metroSecs.add(0 to 0)
        PhoneSense.set { it.copy(metro = it.metro.copy(cadence = cad, beatsPerStep = bps, steps = stepCount - metroSteps0)) }
    }

    // ------------------------------------------------------------ C16 bed motion

    private var tosses: TossCounter? = null
    private var bedSaved = 0L

    /** 5.1.2 part 2: bed motion reads the wake-up accelerometer in batches (the record service needs no CPU lock for it). */
    @Volatile var bedBatched = false
        private set

    private fun bed(on: Boolean) {
        val cur = Out.state.sense.bed
        if (on == cur.on) return
        val m = sm ?: return
        if (on) {
            val acc = m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (acc == null) { PhoneSense.set { it.copy(bed = it.bed.copy(why = "This phone has no motion sensor.")) }; return }
            val now = System.currentTimeMillis()
            tosses = TossCounter(now)
            bedSaved = now
            Pwr.on(app ?: return, PwrPart.SENS_BED)
            // 5.1.2 part 2: the wake-up accelerometer batched for a minute wakes the phone itself to hand its readings over, so
            // the record service lets the CPU sleep through the night (every reading kept, with its own time); a phone
            // without one keeps the plain accelerometer and the CPU lock, as before
            // (review: only one whose queue holds a minute of readings, BedBatch.fits; a smaller one would wake the phone often)
            val wake = m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)?.takeIf { BedBatch.fits(it.fifoMaxEventCount) }
            bedBatched = wake != null && try { m.registerListener(bedListener, wake, BedBatch.RATE_US, BedBatch.LATENCY_US) } catch (_: Exception) { false }
            if (!bedBatched) m.registerListener(bedListener, acc, 200_000)
            PhoneSense.set { it.copy(bed = it.bed.copy(on = true, since = now, tosses = 0, why = null)) }
        } else {
            m.unregisterListener(bedListener)
            bedBatched = false
            app?.let { Pwr.off(it, PwrPart.SENS_BED) }
            val night = tosses?.night(System.currentTimeMillis())
            tosses = null
            val nights = if (night != null && night.counts.size >= 30) BedMath.keep(cur.nights, night) else cur.nights.filter { it.start != night?.start }
            saveNights(nights)
            PhoneSense.set { it.copy(bed = it.bed.copy(on = false, since = null, nights = nights)) }
        }
    }

    private val bedListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values
            if (v.size < 3) return
            // the reading's own time (batched readings arrive up to a minute late)
            tosses?.feed(SensorTime.wall(e.timestamp), v[0], v[1], v[2])
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun bedSecond(now: Long) {
        val t = tosses ?: return
        val cur = Out.state.sense.bed
        if (cur.since != null && BedMath.ends(cur.since, now, zone)) { bed(false); return }
        if (t.total != cur.tosses) PhoneSense.set { it.copy(bed = it.bed.copy(tosses = t.total)) }
        if (now - bedSaved >= 5 * 60_000L) {
            bedSaved = now
            // the night so far, so a closed app keeps what it counted
            saveNights(BedMath.keep(cur.nights, t.night(now)))
        }
    }

    private fun saveNights(l: List<BedNight>) {
        val f = nightsFile ?: return
        val text = l.joinToString("") { it.line() + "\n" }
        Thread {
            try { f.parentFile?.mkdirs(); SafeIo.writeAtomic(f, text.toByteArray()) } catch (_: Exception) {}
        }.start()
    }

    // ------------------------------------------------------------ C19 indoor pace

    private var calOn = false
    private var firstFix = false
    private var walk = GpsWalk()
    private var calSteps = 0
    private var indoorSteps0 = 0
    private var lastAcc: Float? = null

    private fun stride(p: PaceUi): PaceUi {
        val own = Out.pref(SenseKeys.STRIDE)?.toDoubleOrNull()
        if (own != null) return p.copy(strideM = own, strideFrom = "calibrated", strideAt = Out.pref(SenseKeys.STRIDE_AT)?.toLongOrNull())
        val prof = try { CloudAccount.walkStrideM() } catch (_: Exception) { null }
        return if (prof != null && prof in 0.3..1.8) p.copy(strideM = prof, strideFrom = "profile", strideAt = null) else p.copy(strideM = null, strideFrom = null, strideAt = null)
    }

    private val fixes = object : LocationListener {
        override fun onLocationChanged(l: Location) {
            if (!calOn) return
            val f = LabFix(System.currentTimeMillis(), l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy else null, null, null)
            lastAcc = f.accM
            if (walk.feed(f) && !firstFix) { firstFix = true; calSteps = 0 }
        }

        @Deprecated("old Android") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }

    @SuppressLint("MissingPermission")
    private fun calibrate(on: Boolean) {
        val a = app ?: return
        val cur = Out.state.sense.pace
        if (on == cur.calibrating) return
        val lm = a.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (on) {
            val fine = ContextCompat.checkSelfPermission(a, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val why = when {
                !fine -> "Needs Location for the walk outdoors."
                !stepsAllowed() -> "Needs Physical activity to count your steps."
                noStepSensor() -> "This phone has no step detector, so it cannot learn your stride."
                lm == null || !lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> "Turn on the phone's location (GPS) first."
                else -> null
            }
            if (why != null) { PhoneSense.set { it.copy(pace = it.pace.copy(why = why)) }; return }
            walk = GpsWalk(); firstFix = false; calSteps = 0; lastAcc = null
            calOn = true
            app?.let { Pwr.on(it, PwrPart.GPS_STRIDE) }
            try { lm!!.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, fixes, Looper.getMainLooper()) } catch (_: Exception) {}
            PhoneSense.set { it.copy(pace = it.pace.copy(calibrating = true, calM = 0.0, calSteps = 0, calAcc = null, why = null)) }
        } else {
            calOn = false
            app?.let { Pwr.off(it, PwrPart.GPS_STRIDE) }
            try { lm?.removeUpdates(fixes) } catch (_: Exception) {}
            PhoneSense.set { it.copy(pace = it.pace.copy(calibrating = false)) }
        }
        stepSensor()
    }

    private fun indoor(on: Boolean) {
        val cur = Out.state.sense.pace
        if (on == cur.indoor) return
        if (on) {
            val why = when {
                cur.strideM == null -> "Walk 400 m outdoors once first, so the app knows your stride."
                !stepsAllowed() -> "Needs Physical activity to count your steps."
                noStepSensor() -> "This phone has no step detector."
                else -> null
            }
            if (why != null) { PhoneSense.set { it.copy(pace = it.pace.copy(why = why)) }; return }
            indoorSteps0 = stepCount
            PhoneSense.set { it.copy(pace = it.pace.copy(indoor = true, since = System.currentTimeMillis(), steps = 0, cadence = null, why = null)) }
        } else PhoneSense.set { it.copy(pace = it.pace.copy(indoor = false)) }
        stepSensor()
    }

    private fun paceSecond(now: Long, p: PaceUi) {
        if (p.calibrating) {
            val m = walk.metres
            if (m >= SenseMath.CAL_M) {
                val st = SenseMath.stride(m, calSteps)
                calibrate(false)
                if (st == null) PhoneSense.set { it.copy(pace = it.pace.copy(why = "${m.toInt()} m in $calSteps steps does not fit a walk: try again on an open path, phone in a pocket or hand.")) }
                else {
                    Out.setPref(SenseKeys.STRIDE, "%.3f".format(java.util.Locale.US, st))
                    Out.setPref(SenseKeys.STRIDE_AT, now.toString())
                    PhoneSense.set { it.copy(pace = stride(it.pace).copy(why = null)) }
                }
                return
            }
            PhoneSense.set { it.copy(pace = it.pace.copy(calM = m, calSteps = calSteps, calAcc = lastAcc)) }
        }
        if (p.indoor) PhoneSense.set { it.copy(pace = it.pace.copy(steps = stepCount - indoorSteps0, cadence = SenseMath.cadence(steps, now))) }
    }

    // ------------------------------------------------------------ C20 shake to mark

    private var shakeOn = false
    private val shake = ShakeDetector()

    private fun needShake(a: Context, s: UiState): Boolean =
        Out.on(SenseKeys.SHAKE) && (Engine.get(a).isVisible() || s.recording) && !Lab.running

    /** 5.1.3: the rate the shake listener runs at now (null = off). */
    private var shakeRate: Int? = null

    /**
     * 5.1.3: on screen at the game rate (50 a second) as before; with no Air Live screen open (a recording with the screen off)
     * at the UI rate (about 16 a second): a shake's 2.5 g peak lasts about 100 ms, so it still gets a reading or two, and
     * the dip between the two shakes of a double shake (a few hundred ms) is still seen. At 5 a second a peak can fall
     * between two readings, so not slower.
     */
    private fun shakeSensor(on: Boolean, onScreen: Boolean) {
        val m = sm ?: return
        val rate = if (!on) null else if (onScreen) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_UI
        if (on == shakeOn && rate == shakeRate) return
        if (shakeOn) m.unregisterListener(shakeListener)
        shakeOn = on
        shakeRate = rate
        if (rate != null) m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { m.registerListener(shakeListener, it, rate) }
    }

    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val v = e.values
            if (v.size < 3) return
            val g = (sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) / GRAV).toFloat()
            // 5.1.3: the reading's own time (with the CPU asleep between band packets readings can come a little late)
            val t = SensorTime.wall(e.timestamp)
            if (shake.feed(t, g)) mark("shake", t)
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    // ------------------------------------------------------------ C20 volume down with the screen off (5.2 B6)

    private var keySession: MediaSession? = null
    private var presses = VolumeMark.Presses()

    private fun screenOn(a: Context): Boolean = (a.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false

    /** Holds the volume keys through a remote-volume media session only while [VolumeMark.hold]; a new hold each time the
     *  screen goes dark (its PLAYING state puts it first in Android's list again, before a music app's session). */
    private fun keyHold(a: Context, on: Boolean) {
        if (on == (keySession != null)) return
        if (!on) {
            val m = keySession ?: return
            keySession = null
            try { m.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0L, 0f).build()); m.isActive = false } catch (_: Exception) {}
            try { m.release() } catch (_: Exception) {}
            return
        }
        try {
            val m = MediaSession(a, "AirLiveMark")
            presses = VolumeMark.Presses()
            m.setPlaybackToRemote(object : VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE, 100, 50) {
                override fun onAdjustVolume(direction: Int) {
                    when {
                        direction < 0 -> if (presses.press(System.currentTimeMillis())) mark("volume key, screen off")
                        direction > 0 -> try {
                            (a.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                        } catch (_: Exception) {}
                    }
                }
            })
            m.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0L, 1f).build())
            m.isActive = true
            keySession = m
        } catch (_: Exception) {}
    }

    override fun key(code: Int, down: Boolean, repeat: Int): Boolean {
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN || !Out.on(SenseKeys.VOLUME)) return false
        if (down && repeat == 0) mark("volume key")
        return true
    }

    private fun mark(how: String, at: Long = System.currentTimeMillis()) {
        val a = app ?: return
        val now = at
        Engine.get(a).note(NoteCmd.Put(HrNote(now, NoteKind.CUSTOM, "Marker")))
        if (Out.ui().settings.haptics) Buzz.play(a, longArrayOf(0, 70))
        PhoneSense.set {
            val m = it.mark
            val today = if (m.lastAt != null && day(m.lastAt) == day(now)) m.today + 1 else 1
            it.copy(mark = MarkUi(now, today, how))
        }
    }
}

/** The click track: a tick at the start of each beat, written sample-exact on its own thread (media volume). */
internal class Clicker(private val bpm: Int) {
    @Volatile private var running = true

    fun start() {
        Thread({
            val rate = 44_100
            val track = try {
                val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(max(min, rate / 5 * 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (_: Exception) { return@Thread }
            val tick = SenseMath.tick(rate)
            val chunk = ShortArray(rate / 20)
            var pos = 0L
            try {
                track.play()
                while (running) {
                    SenseMath.fill(chunk, pos, bpm, rate, tick)
                    if (track.write(chunk, 0, chunk.size) < 0) break
                    pos += chunk.size
                }
            } catch (_: Exception) {
            } finally {
                try { track.stop() } catch (_: Exception) {}
                track.release()
            }
        }, "air-clicks").start()
    }

    fun stop() { running = false }
}

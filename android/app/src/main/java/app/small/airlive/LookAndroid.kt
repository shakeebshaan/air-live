package app.small.airlive

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Air Live 4.13 V12, the Android glue: the phone's light sensor, read only while the app is on screen (MainActivity's
 * onStart / onStop call [visible]) and only with sunlight mode on Automatic, at SENSOR_DELAY_NORMAL. Nothing samples in the
 * background, so there is no battery cost of its own to measure. Each reading feeds the pure [SunSwitch]; a change waiting
 * for its 3 or 10 seconds is checked again every half second until it lands or the light goes back.
 */
object LookSensor : SensorEventListener {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var app: Context? = null
    private var shown = false
    private var listening = false
    private val sw = SunSwitch()

    private val check = object : Runnable {
        override fun run() {
            if (!listening) return
            land(sw.tick(SystemClock.elapsedRealtime(), Sunlight.lux(Out.state)))
            if (sw.pending) main.postDelayed(this, 500)
        }
    }

    /** The app came on screen ([on]) or left it. */
    fun visible(ctx: Context, on: Boolean) {
        app = ctx.applicationContext ?: ctx
        shown = on
        LookPart.onChange = { main.post { apply() } }
        apply()
    }

    /** Start or stop listening for the mode now; the first call notes whether the phone has a light sensor at all. */
    private fun apply() {
        val a = app ?: return
        val sm = a.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val light = sm?.getDefaultSensor(Sensor.TYPE_LIGHT)
        if (Out.state.look.hasSensor != (light != null)) Out.set { it.copy(look = it.look.copy(hasSensor = light != null)) }
        val want = shown && light != null && SunMode.of(Out.state.pref(Sunlight.MODE)) == SunMode.AUTO
        if (want && !listening) {
            listening = sm?.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL) == true
        } else if (!want && listening) {
            sm?.unregisterListener(this)
            listening = false
            main.removeCallbacks(check)
            LookLive.lux = null
            // off screen the palette stays as it was until the next readings; another mode forgets the switch
            if (SunMode.of(Out.state.pref(Sunlight.MODE)) != SunMode.AUTO) { sw.reset(false); land(false) } else sw.reset()
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (!listening || e.values.isEmpty()) return
        val lux = e.values[0]
        LookLive.lux = lux
        land(sw.feed(SystemClock.elapsedRealtime(), lux, Sunlight.lux(Out.state)))
        main.removeCallbacks(check)
        if (sw.pending) main.postDelayed(check, 500)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun land(on: Boolean) {
        if (Out.state.look.autoOn != on) Out.set { it.copy(look = it.look.copy(autoOn = on)) }
    }
}

/** The language and sunlight for a screen that opens without the app's engine (PrivacyActivity), from Out's prefs file. */
object LookFirst {
    class Pick(val words: Words?, val sun: Boolean)

    fun read(ctx: Context): Pick {
        val p = try { ctx.getSharedPreferences("outside", Context.MODE_PRIVATE) } catch (_: Exception) { null }
        val lang = Lang.chosen(p?.getString(Lang.PREF, null))
        val mode = SunMode.of(p?.getString(Sunlight.MODE, null))
        // Automatic follows the main screen's switch while the app runs; with nothing read yet it starts off
        val sun = mode == SunMode.ON || (mode == SunMode.AUTO && Out.state.look.autoOn)
        return Pick(Lang.words(lang), sun)
    }
}

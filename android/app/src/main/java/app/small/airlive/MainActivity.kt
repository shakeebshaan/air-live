package app.small.airlive

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.health.connect.client.PermissionController
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * The screen. Since 3.0 the band link, GPS, sensors and recording live in [Engine] (so Record keeps going with the
 * screen off); this activity shows the engine's state, asks for permissions and reads the phone's tilt for the look.
 */
class MainActivity : ComponentActivity(), Engine.Host {

    private val engine by lazy { Engine.get(this) }

    // 2.0: the phone's tilt leans the 3D parts of the screen; 3.0: gravity's direction tips the liquid in the rings.
    // The look only: never recorded or logged.
    private val tilt = mutableStateOf(Offset.Zero)
    private val gravity = mutableFloatStateOf(0f)
    private val lite = mutableStateOf(false)
    private var restX = Float.NaN
    private var restY = 0f

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { engine.onPerms() }
    private val askHealth = registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { engine.onHealthAnswer() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        engine.host = this
        lite.value = (getSystemService(POWER_SERVICE) as PowerManager).isPowerSaveMode // battery saver: the 2.0 background
        setContent {
            CompositionLocalProvider(
                LocalTilt provides tilt, LocalGravity provides gravity, LocalTiles provides engine.tiles, LocalMotion provides engine.motion,
                LocalLiteStart provides lite.value,
            ) { AirApp(engine.ui, engine) }
        }
        val missing = engine.neededPerms().filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) askPerms.launch(missing.toTypedArray())
    }

    override fun onStart() {
        super.onStart()
        engine.host = this
        engine.onVisible()
        startTilt()
    }

    override fun onStop() {
        super.onStop()
        (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(tiltListener)
        engine.onHidden()
    }

    override fun onDestroy() {
        if (engine.host === this) engine.host = null
        if (!isChangingConfigurations) engine.closeIfIdle()
        super.onDestroy()
    }

    override fun askPerms(perms: Array<String>) = askPerms.launch(perms)
    override fun askHealth(perms: Set<String>) = askHealth.launch(perms)
    override fun open(i: Intent) = startActivity(i)

    private fun startTilt() {
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        val g = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        restX = Float.NaN
        sm.registerListener(tiltListener, g, SensorManager.SENSOR_DELAY_GAME)
    }

    /** Gravity against a slowly following resting pose, so the screen leans when the phone moves and settles when it stops. */
    private val tiltListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val gx = e.values[0] / 9.81f
            val gy = e.values[1] / 9.81f
            if (restX.isNaN()) { restX = gx; restY = gy }
            restX += (gx - restX) * 0.015f
            restY += (gy - restY) * 0.015f
            val t = Offset(((restX - gx) * 45f).coerceIn(-14f, 14f), ((gy - restY) * 45f).coerceIn(-14f, 14f))
            val old = tilt.value
            tilt.value = Offset(old.x + (t.x - old.x) * 0.25f, old.y + (t.y - old.y) * 0.25f)
            // 3.0 G4: which way is down on the screen (0 = straight down); flat on a table keeps the last angle
            if (sqrt(gx * gx + gy * gy) > 0.25f) gravity.floatValue = atan2(-gx, gy)
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }
}

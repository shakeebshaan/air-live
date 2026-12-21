package app.small.airlive

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/*
 * Air Live 4.13 fork E: V11 Hindi, Telugu or Urdu (Lang.kt, the tables in LangHi.kt / LangTe.kt / LangUr.kt) and V12
 * sunlight mode (a high-contrast light palette, ClearTheme.kt SunAir, by hand or by the light sensor above a brightness
 * you set). Both are settings kept in Out's prefs ("v11.lang", "v12.mode", "v12.lux"), loaded with the hub before the
 * first frame. The light sensor is read only while the app is on screen (LookAndroid.kt, MainActivity onStart / onStop).
 * Pure logic here: the modes, the brightness steps and the switch's hysteresis (no android.* in the logic).
 */

/** What this part draws (OutUi.look): whether the phone has a light sensor (null = not looked yet) and the automatic switch now. */
data class LookUi(val ready: Boolean = false, val hasSensor: Boolean? = null, val autoOn: Boolean = false)

sealed interface LookCmd {
    /** Delete all data (Settings > Band and data) removed this part's folder: drop the live state too. */
    data object Cleared : LookCmd
}

/** V12: Off, On, or Automatic (the light sensor, while the app is on screen). */
enum class SunMode(val code: String, val label: String) {
    OFF("off", "Off"), ON("on", "On"), AUTO("auto", "Automatic");

    companion object {
        fun of(code: String?): SunMode = entries.firstOrNull { it.code == code } ?: OFF
    }
}

/** V12 sunlight mode: the settings and the rule for the theme. */
object Sunlight {
    const val MODE = "v12.mode"
    const val LUX = "v12.lux"
    /** The brightness to switch at (lux), the stepper's four steps. */
    val STEPS = listOf(5_000, 10_000, 20_000, 40_000)
    const val DEF_LUX = 10_000
    /** On after this long above the set brightness. */
    const val ON_AFTER_MS = 3_000L
    /** Off after this long below [OFF_SHARE] of it. */
    const val OFF_AFTER_MS = 10_000L
    const val OFF_SHARE = 0.7

    fun mode(o: OutUi): SunMode = SunMode.of(o.pref(MODE)).let { if (it == SunMode.AUTO && o.look.hasSensor == false) SunMode.OFF else it }
    fun lux(o: OutUi): Int = o.pref(LUX)?.toIntOrNull()?.takeIf { it in STEPS } ?: DEF_LUX

    /** The next step up or down from [cur] (stays at the ends). */
    fun step(cur: Int, up: Boolean): Int {
        val i = STEPS.indexOf(cur).takeIf { it >= 0 } ?: STEPS.indexOf(DEF_LUX)
        return STEPS[(if (up) i + 1 else i - 1).coerceIn(0, STEPS.lastIndex)]
    }

    /** The sunlight palette now: On, or Automatic with the sensor's switch on. It beats the dark theme and the skins. */
    fun on(o: OutUi): Boolean = when (mode(o)) {
        SunMode.OFF -> false
        SunMode.ON -> true
        SunMode.AUTO -> o.look.autoOn
    }

    /** "12,300 lux". */
    fun luxWords(v: Number): String = Fmt.count(v) + " lux"
}

/**
 * V12 the automatic switch, pure: on after [Sunlight.ON_AFTER_MS] above the set brightness, off after
 * [Sunlight.OFF_AFTER_MS] below [Sunlight.OFF_SHARE] of it; anything in between keeps it as it is (no flicker at the edge).
 * [feed] each reading; [tick] re-checks with the last reading (the sensor reports only on a change).
 */
class SunSwitch(on: Boolean = false) {
    var on: Boolean = on
        private set
    private var since: Long? = null
    private var last: Float? = null

    /** A change is waiting for its time to pass (the glue checks again shortly). */
    val pending: Boolean get() = since != null

    fun feed(now: Long, lux: Float, at: Int): Boolean {
        last = lux
        return tick(now, at)
    }

    fun tick(now: Long, at: Int): Boolean {
        val l = last ?: return on
        val crossing = if (on) l < at * Sunlight.OFF_SHARE else l > at
        if (!crossing) { since = null; return on }
        val s = since ?: now.also { since = it }
        if (now - s >= if (on) Sunlight.OFF_AFTER_MS else Sunlight.ON_AFTER_MS) { on = !on; since = null }
        return on
    }

    /** The sensor stopped (the app left the screen, or the mode changed): forget the waiting change and the reading. */
    fun reset(on: Boolean = this.on) {
        this.on = on
        since = null
        last = null
    }
}

/** The live light reading for the settings row (read only there, so a reading never redraws the whole app). */
object LookLive {
    /** The last light reading (lux) while the sensor runs; null = none yet. */
    var lux: Float? by mutableStateOf(null)
}

object LookText {
    /** One privacy paragraph (5.2 row 16: the language choice is named only while it is in the app, Flags.LANGUAGES). */
    val PRIVACY = if (Flags.LANGUAGES) "Language and sunlight mode (4.13): your choices (the language, Off / On / Automatic and the brightness to " +
        "switch at) are kept in the app's private storage on this phone until you change them or uninstall Air Live; Delete all history " +
        "leaves them as set. The words of each language are tables inside the app: nothing is translated online and nothing leaves " +
        "the phone. Automatic reads the phone's light sensor only while Air Live is on screen; the readings are used at once and " +
        "never kept or sent."
    else "Sunlight mode (4.13): your choice (Off / On / Automatic and the brightness to switch at) is kept in the app's private " +
        "storage on this phone until you change it or uninstall Air Live; Delete all history leaves it as set. Automatic reads the " +
        "phone's light sensor only while Air Live is on screen; the readings are used at once and never kept, and nothing leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = emptyMap()
    val NUMS: List<Num> = emptyList()
}

object LookPart : OutPart {
    /** The Android glue (LookAndroid.kt) re-checks the sensor when the mode or the brightness changes. */
    @Volatile var onChange: () -> Unit = {}

    override fun init(app: Context) {
        Out.set { it.copy(look = it.look.copy(ready = true)) }
    }

    override fun cmd(c: OutCmd) {
        when (c) {
            is OutCmd.Pref -> if (c.key == Sunlight.MODE || c.key == Sunlight.LUX) onChange()
            is OutCmd.Look -> when (c.c) {
                LookCmd.Cleared -> { LookLive.lux = null; Out.set { it.copy(look = it.look.copy(autoOn = false)) }; onChange() }
            }
            else -> {}
        }
    }
}

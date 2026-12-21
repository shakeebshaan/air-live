package app.small.airlive

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// Air Live 4.13 fork E: V11 Hindi, Telugu or Urdu (words only), V12 sunlight mode. Settings > Appearance (LookSettings, in
// the Appearance panel after Heart graph style) and "x413:look" (both settings in full, with each language's coverage).

/** Settings > Appearance panel (ClearSettings.kt SettingsHome), after Heart graph style: language and sunlight mode. */
@Composable
fun LookSettings(s: UiState) {
    val nav = LocalNav.current
    Spacer(Modifier.height(16.dp))
    // 4.15: the language choice is hidden (Flags.LANGUAGES); sunlight mode is all there, so its in-full screen adds nothing
    if (Flags.LANGUAGES) {
        LangPick(s)
        Spacer(Modifier.height(16.dp))
    }
    SunPick(s)
    if (Flags.LANGUAGES) TextButton("Language and sunlight in full") { nav.open(X413.ROUTE + "look") }
}

/** "x413:look...": both settings in full, the coverage of each language and how sunlight mode switches. */
@Composable
fun AppLookScreen(id: String, s: UiState) {
    DetailScreen("Language and sunlight", null) {
        Section("Language") {
            Panel { LangPick(s, label = false) }
            Spacer(Modifier.height(12.dp))
            Note("Words on screens, cards, buttons and Settings, by language:")
            Spacer(Modifier.height(8.dp))
            RowGroup {
                AppLang.entries.filter { it != AppLang.EN }.forEachIndexed { i, l ->
                    if (i > 0) Divider()
                    ListRow(l.chip, "${Fmt.count(Lang.COVERED[l] ?: 0)} of ${Fmt.count(Lang.SCANNED)}")
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Sentences built around your numbers stay English, and so does anything a table does not hold yet.")
            Spacer(Modifier.height(4.dp))
            Note("Urdu reads right to left inside each line. The screens keep their left-to-right layout, so every chart, time axis and number reads the same as in English.")
            Spacer(Modifier.height(4.dp))
            Note("The words come from tables inside the app, written for Air Live. Nothing is translated online.")
        }
        Section("Sunlight mode") {
            Panel { SunPick(s, label = false) }
        }
    }
}

/** The language chips (each name in its own script, then in English) and the honest coverage line. */
@Composable
private fun LangPick(s: UiState, label: Boolean = true) {
    val a = LocalActs.current
    val lang = Lang.lang(s.out)
    if (label) T("Language", AirType.label, color = air.text2)
    ChoiceChips(AppLang.entries.map { it.chip }, lang.ordinal) { i ->
        a.out(OutCmd.Pref(Lang.PREF, AppLang.entries[i].takeIf { it != AppLang.EN }?.code))
    }
    Lang.coverageOwn(lang)?.let { Note(it); Spacer(Modifier.height(4.dp)) }
    Note(Lang.coverage(lang))
}

/** Off / On / Automatic; on Automatic the brightness to switch at and the light now. */
@Composable
private fun SunPick(s: UiState, label: Boolean = true) {
    val a = LocalActs.current
    val o = s.out
    val none = o.look.hasSensor == false
    val modes = if (none) listOf(SunMode.OFF, SunMode.ON) else SunMode.entries
    val mode = Sunlight.mode(o)
    if (label) T("Sunlight mode", AirType.label, color = air.text2)
    Segmented(modes.map { it.label }, modes.indexOf(mode).coerceAtLeast(0)) { i ->
        a.out(OutCmd.Pref(Sunlight.MODE, modes[i].takeIf { it != SunMode.OFF }?.code))
    }
    if (mode == SunMode.AUTO) {
        val at = Sunlight.lux(o)
        Spacer(Modifier.height(8.dp))
        SunStepper(Sunlight.luxWords(at),
            { a.out(OutCmd.Pref(Sunlight.LUX, Sunlight.step(at, false).toString())) },
            { a.out(OutCmd.Pref(Sunlight.LUX, Sunlight.step(at, true).toString())) })
        Note(sunNow(o))
    }
    Spacer(Modifier.height(8.dp))
    // 6.0 P-51: in REDLINE it draws the same pages in high-contrast colours (never the 5.x pages)
    if (LookNow.redline) Note("High-contrast colours for reading outdoors: the same pages on a pure black ground, white words and brighter lines.")
    else Note("A high-contrast light palette for reading outdoors: black text, darker colours, stronger lines. While on it beats the dark theme and the skins.")
    if (none) { Spacer(Modifier.height(4.dp)); Note("This phone has no light sensor, so Automatic is not offered.") }
    else if (mode == SunMode.AUTO) {
        Spacer(Modifier.height(4.dp))
        Note("Automatic reads the light sensor only while Air Live is on screen, never in the background, so it has no battery cost of its own. On after 3 seconds above the brightness you set, off after 10 seconds below 70 % of it.")
    }
}

/** The light now (live while the screen is open) and whether the palette is on. */
@Composable
private fun sunNow(o: OutUi): String {
    val lux = LookLive.lux
    val state = if (o.look.autoOn) "sunlight on" else "sunlight off"
    return if (lux == null) "Light now: no reading yet · $state" else "Light now: ${Sunlight.luxWords(lux)} · $state"
}

/** The brightness stepper: the label, then − value + (at large text the label takes its own line). */
@Composable
private fun SunStepper(value: String, minus: () -> Unit, plus: () -> Unit) {
    val big = LocalDensity.current.fontScale > 1.5f
    val steps: @Composable () -> Unit = {
        IconTarget(Icons.Rounded.Remove, "Less", air.accent, minus)
        T(value, AirType.bodyStrong, Modifier.widthIn(min = 88.dp), align = TextAlign.Center)
        IconTarget(Icons.Rounded.Add, "More", air.accent, plus)
    }
    if (big) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.LightMode, null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(12.dp))
            T("Switch on above", AirType.body)
        }
        Row(verticalAlignment = Alignment.CenterVertically) { steps() }
    } else {
        Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.LightMode, null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(12.dp))
            T("Switch on above", AirType.body, Modifier.weight(1f))
            steps()
        }
    }
}

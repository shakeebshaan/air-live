package app.small.airlive

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Cake
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Settings and its pages (IA.md `settings`); Band and data and Screen speed are in ClearData.kt. */
val SETTINGS_IDS = setOf("settings", "permissions", "settings-body", "settings-alerts", "settings-privacy", "settings-data", "settings-speed")

@Composable
fun SettingsScreen(id: String, s: UiState) {
    when (id) {
        "permissions" -> PermissionsScreen(s)
        "settings-body" -> BodyScreen(s)
        "settings-alerts" -> AlertsListScreen(s)
        "settings-privacy" -> PrivacyScreen()
        "settings-data" -> DataScreen(s)
        "settings-speed" -> SpeedScreen(s)
        else -> SettingsHome(s)
    }
}

@Composable
private fun SettingsHome(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val st = s.settings
    val (on, of) = PermLogic.summary(s.setup.snap)
    DetailScreen("Settings", null) {
        Column {
            Label("Appearance")
            Panel {
                Segmented(Appearance.entries.map { it.label }, st.appearance.ordinal) { a.setting(SettingCmd.SetAppearance(Appearance.entries[it])) }
                Spacer(Modifier.height(8.dp))
                Note("System follows your phone's dark theme.")
            }
            Label("Sound and haptics")
            RowGroup {
                SwitchRow("Sounds", "Rep ticks, km chime, recovery result, alert tones. Off by default.", st.sounds, Icons.Rounded.VolumeUp) { a.setting(SettingCmd.Sounds(it)) }
                if (st.sounds) {
                    Divider(56.dp)
                    SwitchRow("Heartbeat sound on Heart now", "A soft beat on each beat your band reports", st.heartSound, Icons.Rounded.Favorite) { a.setting(SettingCmd.HeartSound(it)) }
                }
                Divider(56.dp)
                SwitchRow("Vibrate on real events", "Alerts, reps, goals reached", st.haptics, Icons.Rounded.Vibration) { a.setting(SettingCmd.Haptics(it)) }
            }
            Label("More")
            RowGroup {
                ListRow("Permissions", "$on of $of on", Icons.Rounded.Lock, chevron = true) { nav.open("permissions") }
                Divider(56.dp)
                ListRow("Your body and goals", listOfNotNull(s.age?.let { "Age $it" }, "sleep ${Fmt.dur(s.sleepNeed)}", "steps ${Fmt.count(10_000)}").joinToString(" · "), Icons.Rounded.Person, chevron = true) { nav.open("settings-body") }
                Divider(56.dp)
                ListRow("Alerts and reminders", "Move reminder, heart alerts, check-in", Icons.Rounded.Notifications, chevron = true) { nav.open("settings-alerts") }
                Divider(56.dp)
                ListRow("Band and data", s.hist.store.first?.let { "History back to ${Fmt.date(it)}" } ?: "Where your numbers come from", Icons.Rounded.Watch, chevron = true) { nav.open("settings-data") }
                Divider(56.dp)
                ListRow("Screen speed", s.hist.meter.topHz?.let { "Up to ${it.toInt()} Hz" } ?: "Refresh rate and frame meter", Icons.Rounded.Speed, chevron = true) { nav.open("settings-speed") }
                Divider(56.dp)
                ListRow("Privacy and licences", "What stays on this phone and what goes online",Icons.Rounded.Info, chevron = true) { nav.open("settings-privacy") }
            }
            Spacer(Modifier.height(16.dp))
            val ctx = LocalContext.current
            Note("Air Live " + (runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""))
        }
    }
}

@Composable
private fun Label(text: String) = T(text, AirType.titleS, Modifier.padding(top = 20.dp, bottom = 8.dp).semantics { heading() }, air.text2)

// ---------------------------------------------------------------- your body and goals

@Composable
private fun BodyScreen(s: UiState) {
    val a = LocalActs.current
    DetailScreen("Your body and goals", null) {
        Section("For your heart zones") {
            RowGroup {
                Stepper("Age", s.age?.let { "$it" } ?: "Not set", Icons.Rounded.Cake,
                    { a.setZones(((s.age ?: 36) - 1).coerceIn(10, 100), s.restTyped) }, { a.setZones(((s.age ?: 34) + 1).coerceIn(10, 100), s.restTyped) })
                Divider(56.dp)
                Stepper("Resting heart rate you typed", s.restTyped?.let { Fmt.bpm(it) } ?: "Not set", Icons.Rounded.MonitorHeart,
                    { a.setZones(s.age, ((s.restTyped ?: 61) - 1).coerceIn(30, 110)) }, { a.setZones(s.age, ((s.restTyped ?: 59) + 1).coerceIn(30, 110)) })
            }
            Spacer(Modifier.height(8.dp))
            Note(s.history?.restingHr?.let { "Zones use your band's resting heart rate (${Fmt.bpm(it)}); the typed one is used only on days the band has none." }
                ?: "Zones need your age and a resting heart rate: the band's when it has one, else the one you type.")
            s.zones?.let { z ->
                Spacer(Modifier.height(8.dp))
                Note("Your zones now: " + (1..5).joinToString(" · ") { "Zone $it ${z.rangeOf(it).let { r -> Fmt.range(r.first, r.last) }}" } + " bpm.")
            }
        }
        Section("Sleep") {
            RowGroup {
                Stepper("Sleep you need a night", Fmt.dur(s.sleepNeed), Icons.Rounded.Bedtime,
                    { a.setSleepNeed((s.sleepNeed - 15).coerceIn(300, 660)) }, { a.setSleepNeed((s.sleepNeed + 15).coerceIn(300, 660)) })
            }
            Spacer(Modifier.height(8.dp))
            Note("Sleep debt and the Sleep tab measure against this.")
        }
        Section("Goals") {
            RowGroup { ListRow("Steps a day", null, Icons.AutoMirrored.Rounded.DirectionsRun, value = Fmt.count(10_000)) }
        }
    }
}

@Composable
private fun Stepper(title: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, minus: () -> Unit, plus: () -> Unit) {
    ListRow(title, null, icon, trailing = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "Less", air.accent, minus)
            T(value, AirType.bodyStrong, Modifier.widthIn(min = 64.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "More", air.accent, plus)
        }
    })
}

// ---------------------------------------------------------------- alerts and reminders: every switch has one home

@Composable
private fun AlertsListScreen(s: UiState) {
    val nav = LocalNav.current
    val snap = s.setup.snap
    DetailScreen("Alerts and reminders", null) {
        if (!PermLogic.on(Perm.NOTIFY, snap)) NeedsBlock(Perm.NOTIFY)
        RowGroup {
            ListRow("Move reminder", "Still alert, quiet hours, snooze", Icons.AutoMirrored.Rounded.DirectionsRun, chevron = true) { nav.open("move") }
            Divider(56.dp)
            ListRow("Heart alerts", "High while still, below a floor, out of zone", Icons.Rounded.Favorite, chevron = true) { nav.open("alerts") }
            Divider(56.dp)
            ListRow("Zone coach", "A sound when you leave your fat-burn band", Icons.Rounded.MonitorHeart, chevron = true) { nav.open("alerts") }
            Divider(56.dp)
            ListRow("Safety check-in", "A text to one number after an unanswered OK?", Icons.Rounded.Sms, chevron = true) { nav.open("record") }
        }
        Note("Heart alerts work only while the band is connected to this phone.")
    }
}

// ---------------------------------------------------------------- privacy and licences

/** What Air Live keeps and where it goes: the same words here and on the screen Health Connect opens. */
object PrivacyText {
    val paragraphs = listOf(
        "Air Live reads what your Fitbit Air recorded (steps, distance, calories, heart rate, sleep, SpO2, HRV, breathing, skin " +
            "temperature, exercise) and what you log in Google Health (weight, body measures, water, food, mindfulness) from Health " +
            "Connect, only to show it on this phone's screen. It never writes to Health Connect, has no account and sends none of it anywhere.",
        "In its own private storage on this phone only (not backed up, never uploaded) it keeps: one line a day of your numbers for " +
            "as long as you want, the band's heart rate and steps minute by minute, your recordings with their GPS track, your age, " +
            "sleep need and typed resting heart rate, recovery tests, circuits, meal, fasting and weight taps, each day's trail and the " +
            "places you name, and the counts and times from the phone you allow card by card (app and screen times, calendar event times " +
            "and titles, that a call is on but never the number, Do Not Disturb read from the phone's own setting, a loudness number but " +
            "never sound, how many Bluetooth devices are around).",
        "Network use: map tiles from OpenStreetMap while a street map is on screen (its server sees the map area you look at; " +
            "turn Street map off under Activity > Record a route for none). Each only after you switch it on: Open-Meteo for the weather card (your place rounded to about 1 km, at most once an hour); Android's place look-up when you tap " +
            "Look up towns. The safety check-in sends one text to the one number you type, only after an unanswered \"OK?\" on a " +
            "recorded outing. A GPX file or a log leaves the phone only when you share it.",
    )
}

@Composable
private fun PrivacyScreen() {
    val ctx = LocalContext.current
    DetailScreen("Privacy and licences", null) {
        Section("How Air Live uses your data") {
            for (p in PrivacyText.paragraphs) { T(p, AirType.body); Spacer(Modifier.height(12.dp)) }
        }
        Section("Fonts and licences") {
            T("Words and numbers are set in Inter (SIL Open Font License 1.1, below). Icons: Material Symbols (Apache License 2.0). Map tiles © OpenStreetMap contributors (ODbL).", AirType.body)
            Spacer(Modifier.height(12.dp))
            val ofl = androidx.compose.runtime.remember { ctx.resources.openRawResource(R.raw.ofl_inter).bufferedReader().use { it.readText() } }
            Panel { T(ofl, AirType.secondary, color = air.text2) }
        }
    }
}


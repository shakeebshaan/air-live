package app.small.airlive

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.SpaceDashboard
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.WbTwilight
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.AutoAwesomeMosaic
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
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
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Settings and its pages (IA.md `settings`); Band and data and Screen speed are in ClearData.kt. */
val SETTINGS_IDS = setOf("settings", "permissions", "settings-body", "settings-alerts", "settings-privacy", "settings-data", "settings-speed", "settings-outside", "settings-account")

@Composable
fun SettingsScreen(id: String, s: UiState) {
    when (id) {
        "permissions" -> PermissionsScreen(s)
        "settings-body" -> BodyScreen(s)
        "settings-alerts" -> AlertsListScreen(s)
        "settings-privacy" -> PrivacyScreen(s)
        "settings-data" -> DataScreen(s)
        "settings-speed" -> SpeedScreen(s)
        "settings-outside" -> OutsideScreen(s)
        "settings-account" -> AccountScreen(s)
        else -> SettingsHome(s)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SettingsHome(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val st = s.settings
    val (on, of) = PermLogic.summary(s.setup.snap)
    DetailScreen("Settings", null) {
        // 6.0 row 4: TOOLS under the gear in REDLINE (the NOW moments, the 24-hour strip and the places that left the tabs)
        if (LookNow.redline) {
            RowGroup { ListRow("Tools", "Now, the 24-hour strip, heart tests, sensors, Show and games", Icons.Rounded.Build, chevron = true) { nav.open(RL_TOOLS_ROUTE) } }
            Spacer(Modifier.height(16.dp))
        }
        Column {
            Label("Appearance")
            Panel {
                // 5.0: the style first. 6.0 P-51: REDLINE is the one look (Clear left the pick); sunlight mode draws it in
                // high-contrast colours
                StylePick(LookNow.look, StepsNow.steps(s, heartToday(s), LocalClock.current.zone)) { a.setting(SettingCmd.SetLook(it)) }
                Spacer(Modifier.height(16.dp))
                if (LookNow.redline) {
                    Note("Air Live has one look, REDLINE. Sunlight mode below draws it in high-contrast colours for bright light.")
                    Spacer(Modifier.height(16.dp))
                } else {
                Segmented(Appearance.entries.map { it.label }, st.appearance.ordinal) { a.setting(SettingCmd.SetAppearance(Appearance.entries[it])) }
                Spacer(Modifier.height(8.dp))
                Note(when {
                    st.skin == Skin.BLACK -> "Black saver keeps the screen dark."
                    st.appearance == Appearance.SKY -> SkyNow.place(s)?.let { _ -> SkyNow.of(s, LocalClock.current.millis(), LocalClock.current.zone)?.let { "Sky: ${it.words} where you are now. Light from sunrise to sunset, dark after; rain shows on screen while the weather card says it rains outside." } ?: "Sky: the sun does not rise or set here today, so it follows your phone's dark theme." }
                        ?: "Sky needs a rough place: it follows your phone's dark theme until the phone has a location fix or has linked your band somewhere."
                    else -> "System follows your phone's dark theme. Sky follows sunrise and sunset where you are."
                })
                Spacer(Modifier.height(16.dp))
                T("Skin", AirType.label, color = air.text2)
                ChoiceChips(Skin.entries.map { it.label }, st.skin.ordinal) { a.setting(SettingCmd.SetSkin(Skin.entries[it])) }
                Note(st.skin.line + ". Only the accent changes: grounds, text, zones, sleep stages and status colours stay the same in every skin.")
                Spacer(Modifier.height(16.dp))
                }
                T("Heart graph style", AirType.label, color = air.text2)
                ChoiceChips(HeartStyle.entries.map { it.label }, st.heartStyle.ordinal) { a.setting(SettingCmd.SetHeartStyle(HeartStyle.entries[it])) }
                Note(st.heartStyle.line + ". The same readings, ranges, scrub and Overlay days in every style; the chip on the graph moves to the next one.")
                // 4.13 V11 language, V12 sunlight mode
                LookSettings(s)
            }
            Spacer(Modifier.height(8.dp))
            RowGroup {
                // 5.2 G15: its own switch, off by default (Sky alone still only picks light or dark)
                if (!LookNow.redline && st.appearance == Appearance.SKY) {
                    SwitchRow("Sky colours and moving rain", "Sunrise, daylight and sunset tint the top bar and the background, and the rain falls while it rains outside", st.skyTint, Icons.Rounded.WbTwilight) { a.setting(SettingCmd.SkyTint(it)) }
                    Divider(56.dp)
                }
                SwitchRow("Rolling numbers", "Numbers roll like an odometer and charts draw themselves in", st.rolling, Icons.Rounded.Numbers) { a.setting(SettingCmd.Rolling(it)) }
                Divider(56.dp)
                SwitchRow("Lite when slow", "Show stops moving by itself if this phone runs slow, and with battery saver on", st.liteWhenSlow, Icons.Rounded.Speed) { a.setting(SettingCmd.LiteWhenSlow(it)) }
                Divider(56.dp)
                // 6.0.1: the floating bug button on every page (off = gone everywhere)
                SwitchRow("Bug button", "A small button on every page: tap it to send a picture of the page and a note through the share sheet. Hold it, then drag it anywhere. Push it flat against a side edge to dock it there as a thin tab; hold the tab and drag it in to bring the button back.", BugNow.on, Icons.Rounded.BugReport) { BugNow.setOn(it) }
            }
            Label("Sound and haptics")
            RowGroup {
                SwitchRow("Sounds", "Rep ticks, km chime, recovery result, alert tones. Off by default.", st.sounds, Icons.Rounded.VolumeUp) { a.setting(SettingCmd.Sounds(it)) }
                if (st.sounds) {
                    Divider(56.dp)
                    SwitchRow("Heartbeat sound on Live heart", "A soft beat on each beat your band reports", st.heartSound, Icons.Rounded.Favorite) { a.setting(SettingCmd.HeartSound(it)) }
                }
                Divider(56.dp)
                SwitchRow("Vibrate on real events", "Alerts, reps, goals reached", st.haptics, Icons.Rounded.Vibration) { a.setting(SettingCmd.Haptics(it)) }
                if (st.haptics) {
                    Divider(56.dp)
                    SwitchRow("Buzz language", "Its own feel for zone up, zone down and goal reached, so you know without looking", st.buzzLang, Icons.Rounded.Waves) { a.setting(SettingCmd.BuzzLang(it)) }
                }
            }
            if (st.haptics) {
                Spacer(Modifier.height(8.dp))
                T("Feel each one", AirType.label, color = air.text2)
                androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BuzzKind.entries.forEach { k -> Chip(k.label, false) { a.setting(SettingCmd.TryBuzz(k)) } }
                }
                Note("Zone up rises, zone down falls, a goal is three quick and a long, an alert is three firm pulses. Zone buzzes need the band connected.")
            }
            Label("Accessibility")
            RowGroup {
                SwitchRow("Feel the chart", "Drag along a chart: the phone vibrates harder where the value is higher", st.feelChart, Icons.Rounded.TouchApp) { a.setting(SettingCmd.FeelChart(it)) }
                Divider(56.dp)
                SwitchRow("Hear the chart", "A play button under each chart reads it out as a rising and falling tone", st.hearChart, Icons.Rounded.GraphicEq) { a.setting(SettingCmd.HearChart(it)) }
            }
            Spacer(Modifier.height(8.dp))
            Note("Phones that cannot set the vibration's strength tick at each step instead.")
            Label("More")
            RowGroup {
                // 6.0 P-43: Show and Games live in TOOLS only; the everything dashboard is out of the navigation
                ListRow("Permissions", "$on of $of on", Icons.Rounded.Lock, chevron = true) { nav.open("permissions") }
                Divider(56.dp)
                ListRow("Your body and goals", listOfNotNull(s.age?.let { "Age $it" }, "sleep ${Fmt.dur(s.sleepNeed)}", "steps ${Fmt.count(stepGoal(s))}").joinToString(" · "), Icons.Rounded.Person, chevron = true) { nav.open("settings-body") }
                Divider(56.dp)
                ListRow("Alerts and reminders", "Move reminder, heart alerts, check-in", Icons.Rounded.Notifications, chevron = true) { nav.open("settings-alerts") }
                Divider(56.dp)
                // 5.1 C: rooms at home, a Wi-Fi guess of where the phone is (teach, re-teach, delete, off)
                ListRow("Rooms at home", roomsLine(s), Icons.Rounded.MeetingRoom, chevron = true) { nav.open("rooms") }
                Divider(56.dp)
                ListRow("Band and data", s.hist.store.first?.let { "History back to ${Fmt.date(it)}" } ?: "Where your numbers come from", Icons.Rounded.Watch, chevron = true) { nav.open("settings-data") }
                Divider(56.dp)
                ListRow("Outside the app", "Widgets, tile, wallpaper, screen saver, TV, lights, share cards", Icons.Rounded.Widgets, chevron = true) { nav.open("settings-outside") }
                Divider(56.dp)
                ListRow("Google account", accountLine(s), Icons.Rounded.Cloud, chevron = true) { nav.open("settings-account") }
                Divider(56.dp)
                ListRow("Screen speed", s.hist.meter.topHz?.let { "Up to ${it.toInt()} Hz" } ?: "Refresh rate and frame meter", Icons.Rounded.Speed, chevron = true) { nav.open("settings-speed") }
                Divider(56.dp)
                // 5.1.2 part 2: where Air Live's power went, measured on this phone
                ListRow("Battery use", powerLine(s), Icons.Rounded.BatteryFull, chevron = true) { nav.open(BATTERY_USE_ROUTE) }
                Divider(56.dp)
                ListRow("AI insights", if (s.ai.on) "On · ${s.ai.modelShown}" else "Off · with your own free Groq key", Icons.Rounded.AutoAwesome, chevron = true) { nav.open("settings-ai") }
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
            // 4.11 O10: zones from your threshold heart rate (the test's or your hardest steady 20 minutes)
            ThresholdZonesRow(s)
        }
        Section("Sleep") {
            RowGroup {
                Stepper("Sleep you need a night", Fmt.dur(s.sleepNeed), Icons.Rounded.Bedtime,
                    { a.setSleepNeed(SleepNeed.clamp(s.sleepNeed - SleepNeed.STEP)) }, { a.setSleepNeed(SleepNeed.clamp(s.sleepNeed + SleepNeed.STEP)) })
            }
            Spacer(Modifier.height(8.dp))
            Note("Sleep debt and the Sleep tab measure against this.")
        }
        // 4.13 V10: the hour your day ends (hidden in 4.15: Flags.DAY_END)
        if (Flags.DAY_END) DayEndSection(s)
        // 4.8 U6: goals that move with you (steps and active minutes, pin, floor, why it moved)
        Section("Goals") { MovingGoalsSettings(s) }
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
        // 4.3 H10 morning brief and evening nudge, H13 smart reminders
        PingAlertSection(s)
        // 4.5: tonight's sleep opportunity and data check (P1, P17); one notification a day (U10)
        EveAlertsSection(s)
        OneADaySection(s)
        // 4.8 R12: medicine and supplement reminders
        MedicineAlertsSection(s)
        // 4.14b X14: the catch-up nudge (fork C)
        CatchNudgeSection(s)
    }
}

// ---------------------------------------------------------------- privacy and licences

/** L2's open-source parts and their licence texts (shipped in res/raw, shown in full on tap). */
object BuzzLicences {
    const val INTRO = "The band buzz follows the open-source fitbit_air package (MIT License) and runs on Golden Gate " +
        "(Copyright Fitbit, Inc., Apache License 2.0), whose library includes Mbed TLS (Apache License 2.0) and lwIP " +
        "(BSD 3-clause License)."
    val texts = listOf(
        "fitbit_air: MIT License" to R.raw.license_fitbit_air,
        "Golden Gate: notice" to R.raw.notice_golden_gate,
        "Apache License 2.0 (Golden Gate, Mbed TLS)" to R.raw.license_apache_2_0,
        "Mbed TLS: licence note" to R.raw.license_mbedtls,
        "lwIP: BSD 3-clause License" to R.raw.license_lwip,
    )
}

/** What Air Live keeps and where it goes: the same words here and on the screen Health Connect opens. */
object PrivacyText {
    val paragraphs = listOf(
        "Air Live reads what your Fitbit Air recorded (steps, distance, calories, heart rate, sleep, SpO2, HRV, breathing, skin " +
            "temperature, exercise) and what you log in Google Health (weight, body measures, water, food, mindfulness) from Health " +
            "Connect, only to show it on this phone's screen. It writes to Health Connect only if you switch on Write sessions to Health " +
            "Connect (Settings > Band and data) and allow it: then your recorded GPS workouts (times, type, route) and breathing coach " +
            "rounds go in as Air Live's own records, which other apps you allow in Health Connect can read; it never changes Google " +
            "Health's records, and Remove deletes only what Air Live wrote. It has no account of its own and sends none of it anywhere " +
            "(the exceptions, each off until you switch it on, are below).",
        "In its own private storage on this phone only (not backed up, never uploaded) it keeps: one line a day of your numbers for " +
            "as long as you want, the band's heart rate and steps minute by minute, your recordings with their GPS track, your age, " +
            "sleep need and typed resting heart rate, recovery tests, circuits, meal, fasting and weight taps, each day's trail and the " +
            "places you name, and the counts and times from the phone you allow card by card (app and screen times, calendar event times " +
            "and titles, that a call is on but never the number, Do Not Disturb read from the phone's own setting, a loudness number but " +
            "never sound, how many Bluetooth devices are around).",
        "Network use: map tiles from OpenStreetMap while a street map is on screen (its server sees the map area you look at; " +
            "turn Street map off under WORKOUTS > Record a route for none). The band buzz (off until you switch it on) talks only to your band, over Bluetooth. Each only after you switch it on: Open-Meteo for the weather card (your place rounded to about 1 km, at most once an hour) and, with that weather on, once a day per place for the past hourly temperatures of a walk or run with none kept (What heat costs you); the Mapsforge download mirror (ftp-stud.hs-esslingen.de, else download.mapsforge.org) for the offline map, only when you open its region list or download one region; Android's place look-up when you tap " +
            "Look up towns. The safety check-in sends one text to the one number you type, only after an unanswered \"OK?\" on a " +
            "recorded outing. A GPX file or a log leaves the phone only when you share it. Camera view (Tools > Show) asks for the camera " +
            "only when you tap Start camera; the picture is shown under your readings and never saved or sent.",
        "Outside the app (Settings > Outside the app), each off until you switch it on: widgets, the tile, the wallpaper, the screen " +
            "saver and the floating window show your numbers on this phone's own screens, and the last values are kept in private " +
            "storage so a widget can show them with their time. The voice coach uses the phone's own voice and sleep sounds are made in " +
            "the app: nothing leaves the phone. " + NetPrivacy.TEXT + " Export everything writes a zip of your Air Live data into " +
            "Downloads > Air Live on this phone, on your tap or once a night while charging (Downloads is shared storage: apps you " +
            "have given file access can read it; Android 9 and older give apps no Downloads folder, so there a tap opens the share " +
            "sheet to save it to Files or Drive, and there is no nightly export); the Groq key and other keys are never in it. A share card or clip is made on this phone and leaves it only through Android's share sheet when you tap Share. An " +
            "NFC tag you write holds only an Air Live link (airlive://do/...), no health data.",
        "AI insights (off by default): only after you save your own free Groq key, read What is sent and switch them on, Air Live " +
            "sends Groq (api.groq.com) rounded daily and weekly summaries of your band's numbers, the app's scores with your usual " +
            "ranges and workout types, lengths and heart rates, with days as offsets (\"day -1\"), never dates, names, places, ids or " +
            "minute-by-minute readings. It sends on your tap, plus one daily read if you switch that on; Settings > AI insights > What " +
            "is sent shows the next request and the last 20. " + AiText.GROQ_DATA,
        "Games and the phone's own sensing (4.4), each off until you start or switch it on: the games, the step test, flip to " +
            "start, the step metronome, bed motion, where the phone is, indoor pace and shake to mark use the band's heart rate and " +
            "this phone's own sensors, and keep their results in private storage: nothing leaves the phone. The stride walk uses this " +
            "phone's GPS only. Tilt guard reads usage access only while it is on: which app is in front, by name, never what is on " +
            "screen; its sessions stay on this phone.",
        CloudText.PRIVACY,
        // 4.5: the evening and the band, the Today board, the day's plans (empty = nothing to add)
        EveText.PRIVACY, BoardText.PRIVACY, PlansText.PRIVACY,
        GuardText.PRIVACY, RelyText.PRIVACY, TagsText.PRIVACY, TrustText.PRIVACY,
        ExpText.PRIVACY, ReadText.PRIVACY, AfterText.PRIVACY,
        ScaleText.PRIVACY, FoodText.PRIVACY, PriceText.PRIVACY,
        CyclesText.PRIVACY, HabitsText.PRIVACY, BedsideText.PRIVACY,
        PulseText.PRIVACY, WaysText.PRIVACY, GaugesText.PRIVACY, MapPackText.PRIVACY,
        ChecksText.PRIVACY, EffortText.PRIVACY, RecordsText.PRIVACY, StrapText.PRIVACY,
        StrengthText.PRIVACY, TrainingText.PRIVACY, MeasureText.PRIVACY, OutingText.PRIVACY,
        LanesText.PRIVACY, ViewsText.PRIVACY, RanksText.PRIVACY, NotesText.PRIVACY, LookText.PRIVACY,
        SafeText.PRIVACY, LedgerText.PRIVACY, PushText.PRIVACY, FormatsText.PRIVACY,
        DoorsText.PRIVACY, ChargeText.PRIVACY, LockText.PRIVACY, DemoText.PRIVACY,
        ArcadeText.PRIVACY, DayGamesText.PRIVACY, CatchText.PRIVACY, PatternsText.PRIVACY, CaptureText.PRIVACY, DashText.PRIVACY,
    ).filter { it.isNotEmpty() }
}

/** 5.1 A3: what the day's trails keep on this phone (they are kept until you delete them). */
@Composable
private fun TrailsKept(s: UiState) {
    val nav = LocalNav.current
    val t = s.trail
    Section("Trails kept on this phone") {
        ValueRows(listOf(
            Triple("Space used", "Every day's places and lines, on this phone only", String.format(java.util.Locale.US, "%.1f MB", t.bytes / 1_048_576.0)),
            Triple("Kept since", "Until you delete them", t.first?.let { heartDate(it) } ?: "Nothing yet"),
        ))
        Spacer(Modifier.height(8.dp))
        TextButton("Delete a day, week or month on Trails") { nav.open("places") }
    }
}

@Composable
private fun PrivacyScreen(s: UiState) {
    val ctx = LocalContext.current
    DetailScreen("Privacy and licences", null) {
        // 4.14 Z2 app lock and hidden previews, Z1 history encrypted, Z4 the request ledger with Z3 / Z5 (this build's network
        // and checking the download), W5 demo mode
        LockSettings(s)
        SafeSettings(s)
        LedgerSection(s)
        DemoSection(s)
        // 5.1 A3: the trails are kept for good, so their size is said here (deleted by day, week or month on TRAILS)
        TrailsKept(s)
        Section("How Air Live uses your data") {
            for (p in PrivacyText.paragraphs) { T(p, AirType.body); Spacer(Modifier.height(12.dp)) }
        }
        Section("Fonts and licences") {
            T("Words and numbers are set in Inter (SIL Open Font License 1.1, below); the REDLINE style in Saira and Saira Stencil One (SIL Open Font License 1.1, under it). Icons: Material Symbols (Apache License 2.0). Map tiles © OpenStreetMap contributors (ODbL).", AirType.body)
            Spacer(Modifier.height(12.dp))
            val ofl = androidx.compose.runtime.remember { ctx.resources.openRawResource(R.raw.ofl_inter).bufferedReader().use { it.readText() } }
            Panel { T(ofl, AirType.secondary, color = air.text2) }
            Spacer(Modifier.height(12.dp))
            var fontOpen by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Int?>(null) }
            RowGroup {
                listOf("Saira: SIL Open Font License 1.1" to R.raw.ofl_saira, "Saira Stencil One: SIL Open Font License 1.1" to R.raw.ofl_saira_stencil).forEachIndexed { i, (title, res) ->
                    if (i > 0) Divider()
                    ListRow(title, if (fontOpen == i) "Tap to close" else "Tap to read", chevron = fontOpen != i) { fontOpen = if (fontOpen == i) null else i }
                    if (fontOpen == i) {
                        val text = androidx.compose.runtime.remember(res) { ctx.resources.openRawResource(res).bufferedReader().use { it.readText() } }
                        Panel { T(text, AirType.secondary, color = air.text2) }
                    }
                }
            }
        }
        Section("Band buzz licences") {
            T(BuzzLicences.INTRO, AirType.body)
            Spacer(Modifier.height(12.dp))
            var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Int?>(null) }
            RowGroup {
                BuzzLicences.texts.forEachIndexed { i, (title, res) ->
                    if (i > 0) Divider()
                    ListRow(title, if (open == i) "Tap to close" else "Tap to read", chevron = open != i) { open = if (open == i) null else i }
                    if (open == i) {
                        val text = androidx.compose.runtime.remember(res) { ctx.resources.openRawResource(res).bufferedReader().use { it.readText() } }
                        Panel { T(text, AirType.secondary, color = air.text2) }
                    }
                }
            }
        }
    }
}

/** Settings > Battery use's line: the measured 24 h total, else what it does. */
private fun powerLine(s: UiState): String = s.out.power.report?.totalMah?.let { "${PwrWords.mah(it)} measured in the last 24 h" }
    ?: "Where Air Live's battery use goes, measured"

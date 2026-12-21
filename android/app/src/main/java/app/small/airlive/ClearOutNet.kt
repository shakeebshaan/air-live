package app.small.airlive

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SettingsInputAntenna
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Webhook
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlin.math.ceil
import kotlin.math.floor

/*
 * Air Live 4.3, fork DEVICES: the section on Settings > Outside the app and the six screens (out:net/tv, two, lights,
 * repeater, wake, hooks). CLEAR: Inter, the air tokens, flat surfaces, 48 dp targets, words beside every colour.
 */

/** Settings > Outside the app: H7, H14, I6, H20, H22, H18. */
@Composable
fun NetSection(s: UiState) {
    val nav = LocalNav.current
    val n = s.out.net
    Column(Modifier.padding(top = 24.dp)) {
        Section("Devices and other apps") {
            RowGroup {
                ListRow("TV or laptop screen", n.tv.url?.let { "On · $it" } ?: "Your heart rate on a screen on your Wi-Fi, behind a PIN", Icons.Rounded.Tv,
                    pill = if (s.out.on(NetKeys.TV)) Tone.NEUTRAL to "On" else null, chevron = true) { nav.open("out:net/tv") }
                Divider(56.dp)
                ListRow("Two hearts", twoLine(n.two, s), Icons.Rounded.People,
                    pill = if (n.two.state == StrapState.LINKED) Tone.NEUTRAL to "Linked" else null, chevron = true) { nav.open("out:net/two") }
                Divider(56.dp)
                ListRow("Room lights follow your zone", lightsLine(s), Icons.Rounded.Lightbulb,
                    pill = if (s.out.on(NetKeys.LIGHTS)) Tone.NEUTRAL to "On" else null, chevron = true) { nav.open("out:net/lights") }
                Divider(56.dp)
                ListRow("Heart rate repeater", if (s.out.on(NetKeys.REP)) repLine(n.rep) else "The phone shares your band's heart rate as a standard Bluetooth sensor",
                    Icons.Rounded.SettingsInputAntenna, pill = if (s.out.on(NetKeys.REP)) Tone.NEUTRAL to "On" else null, chevron = true) { nav.open("out:net/repeater") }
                Divider(56.dp)
                ListRow("When the band appears", n.wake.paired?.let { "Paired: $it · Android starts Air Live when it comes into range" } ?: "Pair once; Air Live links by itself when the band is near",
                    Icons.AutoMirrored.Rounded.BluetoothSearching, chevron = true) { nav.open("out:net/wake") }
                Divider(56.dp)
                ListRow("Hooks for automation apps", if (s.out.on(NetKeys.HOOKS)) "On · zone changes, above ${s.out.int(NetKeys.HOOK_ABOVE, HookDetector.DEFAULT_ABOVE)} bpm, recordings" else "Phone-only broadcasts another app can react to",
                    Icons.Rounded.Webhook, pill = if (s.out.on(NetKeys.HOOKS)) Tone.NEUTRAL to "On" else null, chevron = true) { nav.open("out:net/hooks") }
            }
        }
    }
}

private fun twoLine(t: TwoUi, s: UiState): String = when (t.state) {
    StrapState.LINKED -> "${Duel.label(s.out.pref(NetKeys.TWO_LABEL), t.name)}: ${t.bpm?.let { "$it bpm" } ?: "waiting"} beside yours"
    StrapState.CONNECTING -> "Linking ${t.name ?: "the second heart"}…"
    StrapState.LOST -> "${t.name ?: "Second heart"} out of range; trying again"
    else -> "A second band or chest strap, side by side with yours"
}

private fun lightsLine(s: UiState): String {
    val l = s.out.net.lights
    val n = l.bulbs.size
    return when {
        s.out.on(NetKeys.LIGHTS) -> "$n bulb${if (n == 1) "" else "s"} · " + (lightMode(s).label.lowercase())
        n > 0 -> "$n bulb${if (n == 1) "" else "s"} on this Wi-Fi · off"
        else -> "A bulb on your Wi-Fi changes colour with your heart zone"
    }
}

private fun repLine(r: RepUi): String = when {
    r.why != null -> r.why
    r.subscribed > 0 -> "Sending to ${r.subscribed} device${if (r.subscribed == 1) "" else "s"}"
    r.advertising -> "Showing itself as a heart rate sensor"
    else -> "Starting…"
}

private fun lightMode(s: UiState): LightMode = LightMode.entries.firstOrNull { it.name == s.out.pref(NetKeys.LIGHTS_MODE) } ?: LightMode.ZONE

/** "out:net/<name>". */
@Composable
fun NetScreen(name: String, s: UiState) = when (name) {
    "tv" -> TvScreen(s)
    "two" -> TwoScreen(s)
    "lights" -> LightsScreen(s)
    "repeater" -> RepeaterScreen(s)
    "wake" -> WakeScreen(s)
    "hooks" -> HooksScreen(s)
    else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
}

// ---------------------------------------------------------------- small pieces

@Composable private fun NGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable
private fun nClock(t: Long): String = Fmt.clock(Instant.ofEpochMilli(t).atZone(LocalClock.current.zone).toLocalTime())

/** A one-line text field in the CLEAR look. */
@Composable
private fun NField(value: String, onChange: (String) -> Unit, label: String, number: Boolean = false, hint: String? = null, modifier: Modifier = Modifier) {
    val c = air
    Column(modifier) {
        T(label, AirType.secondary, color = c.text2)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = label },
            textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
            decorationBox = { inner -> Box { if (value.isEmpty() && hint != null) T(hint, AirType.body, color = c.text2, maxLines = 1); inner() } },
        )
    }
}

/** − value + in a row. */
@Composable
private fun NStep(title: String, value: String, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        T(title, AirType.body, Modifier.weight(1f))
        IconTarget(Icons.Rounded.Remove, "Less: $title", air.accent, minus)
        T(value, AirType.bodyStrong, Modifier.widthIn(min = 72.dp), align = TextAlign.Center)
        IconTarget(Icons.Rounded.Add, "More: $title", air.accent, plus)
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

// ---------------------------------------------------------------- H7 TV or laptop screen

@Composable
private fun TvScreen(s: UiState) {
    val a = LocalActs.current
    val tv = s.out.net.tv
    val on = s.out.on(NetKeys.TV)
    val info = InfoText(
        what = "A page with your heart rate, zone, resting heart rate and the last 10 minutes, served by this phone to a TV or laptop on the same Wi-Fi.",
        how = "The phone answers only on its Wi-Fi address and only callers on the home network; the page asks for the PIN once, then reads the numbers once a second. A new PIN is made each time it starts.",
        from = "Heart rate: your band, live over Bluetooth. Resting: your band through Health Connect.",
        good = "Five wrong PINs in a minute lock that screen out for a minute. The page stops when you switch it off, tap Stop on the notification, or the phone leaves the Wi-Fi.",
    )
    DetailScreen("TV or laptop screen", info) {
        RowGroup {
            SwitchRow("Show on a TV or laptop", "On your home Wi-Fi only, behind a PIN", on, Icons.Rounded.Tv) { a.out(OutCmd.Switch(NetKeys.TV, it)) }
        }
        if (on) {
            tv.why?.let { ToneLine(it, Tone.WATCH) }
            if (tv.url != null && tv.pin != null) {
                Panel {
                    T("Open this address in the TV's or laptop's browser", AirType.secondary, color = air.text2)
                    NGap(4)
                    T(tv.url, AirType.titleL)
                    NGap(16)
                    T("PIN", AirType.secondary, color = air.text2)
                    T(tv.pin.chunked(3).joinToString(" "), AirType.numL, Modifier.semantics { contentDescription = "PIN " + tv.pin.toList().joinToString(" ") })
                    NGap(12)
                    T(if (tv.watching == 0) "No screen is watching yet" else "${tv.watching} screen${if (tv.watching == 1) "" else "s"} watching now", AirType.body)
                    NGap(12)
                    OutlinedButton("New PIN") { a.out(OutCmd.Net(NetCmd.TvNewPin)) }
                }
                Note("A new PIN signs out every screen that used the old one.")
            }
        }
        Section("Good to know") {
            Note("Nothing leaves your Wi-Fi: the page comes from this phone, not from the internet, and the TV gets only the numbers on the page.")
            NGap(8)
            Note("While it is on, Air Live keeps the band linked with the screen off. Its notification says so, with Stop.")
        }
    }
}

// ---------------------------------------------------------------- H14 two hearts

@Composable
private fun TwoScreen(s: UiState) {
    val a = LocalActs.current
    val t = s.out.net.two
    val label = Duel.label(s.out.pref(NetKeys.TWO_LABEL), t.name)
    val age = s.out.int(NetKeys.TWO_AGE, 0).takeIf { it > 0 }
    val info = InfoText(
        what = "A second heart rate sensor (another band, a chest strap, a watch sharing heart rate) shown beside yours.",
        how = "Air Live links to any device that shares heart rate as the standard Bluetooth Heart Rate service. Zone 2+ minutes count each second at zone 2 or above since linking. The second heart's zones need its wearer's age; its resting value is its lowest 60-second average so far.",
        from = "Your heart rate: your band. The second: that device, live over Bluetooth. Both stay on this phone.",
        good = "Two different sensors can read a little differently; compare how each moves more than the exact numbers.",
    )
    DetailScreen("Two hearts", info) {
        val linked = t.state == StrapState.LINKED || t.state == StrapState.CONNECTING || t.state == StrapState.LOST
        if (!linked) {
            FilledButton(if (t.state == StrapState.SCANNING) "Looking for 10 seconds…" else "Find a second heart", Icons.AutoMirrored.Rounded.BluetoothSearching, Modifier.fillMaxWidth()) {
                if (t.state != StrapState.SCANNING) a.out(OutCmd.Net(NetCmd.TwoScan))
            }
            t.why?.let { ToneLine(it, Tone.WATCH) }
            if (t.found.isNotEmpty()) {
                Section("Found") {
                    RowGroup {
                        t.found.forEachIndexed { i, f ->
                            if (i > 0) Divider()
                            ListRow(f.name, "Signal ${f.rssi} dBm · tap to link", chevron = true) { a.out(OutCmd.Net(NetCmd.TwoLink(f))) }
                        }
                    }
                }
            }
            Note("Put the other device in its heart rate sharing mode first (a chest strap shares as soon as it is worn). Your own band is left out of the list.")
            return@DetailScreen
        }
        t.why?.let { ToneLine(it, if (t.state == StrapState.LOST) Tone.WATCH else null) }
        val mine = freshBpm(s).takeIf { it > 0 }
        val z2 = Duel.zones(age, t.low)
        Panel {
            Row(Modifier.fillMaxWidth()) {
                DuelSide("You", mine, s.zones, Modifier.weight(1f))
                Spacer(Modifier.width(16.dp))
                DuelSide(label, t.bpm, z2, Modifier.weight(1f))
            }
            NGap(12)
            T(Duel.words(mine, t.bpm, label), AirType.bodyStrong)
            NGap(16)
            DuelLines(t.mine, t.theirs, label)
        }
        Section("Since linking" + (t.since?.let { " at ${nClock(it)}" } ?: "")) {
            ValueRows(listOf(
                Triple("You, zone 2+", null, Fmt.durS(t.z2Mine.toLong())),
                Triple("$label, zone 2+", if (z2 == null) "type the wearer's age below for zones" else null, if (z2 == null) "–" else Fmt.durS(t.z2Theirs.toLong())),
                Triple("$label, lowest minute", "worked out: the lowest 60-second average so far", t.low?.let { Fmt.bpm(it) } ?: "–"),
            ))
        }
        Section("The second heart") {
            var text by remember { mutableStateOf(s.out.pref(NetKeys.TWO_LABEL) ?: "") }
            NField(text, { v -> text = v.take(24); a.out(OutCmd.Pref(NetKeys.TWO_LABEL, text.trim().ifEmpty { null })) }, "Name on this screen (kept on this phone)", hint = t.name ?: "Second heart")
            NGap()
            RowGroup {
                NStep("Wearer's age, for zones", age?.toString() ?: "Not set",
                    { a.out(OutCmd.Pref(NetKeys.TWO_AGE, ((age ?: 36) - 1).coerceIn(10, 100).toString())) },
                    { a.out(OutCmd.Pref(NetKeys.TWO_AGE, ((age ?: 34) + 1).coerceIn(10, 100).toString())) })
            }
            NGap(8)
            Note(if (z2 != null) "Second zones: 220 − ${age} and ${Fmt.bpm(z2.rest)} as resting; worked out on this phone." else "With an age set, the second heart gets zones from 220 − age and its lowest minute as resting.")
            NGap()
            OutlinedButton("Unlink", Icons.Rounded.Close, Modifier.fillMaxWidth()) { a.out(OutCmd.Net(NetCmd.TwoUnlink)) }
        }
        Note("While linked, Air Live keeps both links with the screen off; its notification says so, with Stop.")
    }
}

@Composable
private fun DuelSide(who: String, bpm: Int?, z: Zones?, modifier: Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        T(who, AirType.label, color = air.text2, maxLines = 1)
        val unit = AirType.unit.toSpanStyle().copy(color = air.text2)
        Text(buildAnnotatedString { append(bpm?.toString() ?: "–"); withStyle(unit) { append(" bpm") } }, color = air.text, style = AirType.numXL)
        NGap(8)
        val zn = if (bpm != null && z != null) z.zoneOf(bpm) else null
        if (zn != null) ZoneChip(zn, ZONE_WORDS[zn]) else T(if (bpm == null) "No reading" else "No zones", AirType.secondary, color = air.text2)
    }
}

/** The last 10 minutes of both, one point a second: yours solid, theirs dashed (a key under it says which). */
@Composable
private fun DuelLines(mine: IntArray?, theirs: IntArray?, label: String) {
    val c = air
    val all = (mine?.toList().orEmpty() + theirs?.toList().orEmpty()).filter { it > 0 }
    if (all.isEmpty()) { Note("The last 10 minutes draw here once readings come in."); return }
    val lo = (floor((all.min() - 3) / 10.0) * 10).toFloat()
    val hi = (ceil((all.max() + 3) / 10.0) * 10).toFloat()
    val tm = rememberTextMeasurer()
    val mark = AirType.secondary.copy(color = c.text2)
    Canvas(Modifier.fillMaxWidth().height(140.dp).semantics { contentDescription = "Last 10 minutes: yours solid, $label dashed, from ${all.min()} to ${all.max()} bpm" }) {
        val marks = listOf(hi, (hi + lo) / 2, lo).map { tm.measure(it.toInt().toString(), mark) }
        val w = size.width - marks.maxOf { it.size.width } - 8.dp.toPx()
        marks.forEachIndexed { k, m ->
            val y = size.height * k / 2f
            drawLine(c.grid, Offset(0f, y), Offset(w, y), 1f)
            drawText(m, topLeft = Offset(size.width - m.size.width, (y - m.size.height / 2f).coerceIn(0f, size.height - m.size.height)))
        }
        fun path(l: IntArray): Path {
            val p = Path(); var pen = false
            l.forEachIndexed { i, v ->
                if (v <= 0) { pen = false; return@forEachIndexed }
                val x = w * i / (l.size - 1).coerceAtLeast(1)
                val y = size.height * (1f - (v - lo) / (hi - lo))
                if (pen) p.lineTo(x, y) else p.moveTo(x, y)
                pen = true
            }
            return p
        }
        mine?.let { drawPath(path(it), c.series, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round)) }
        theirs?.let { drawPath(path(it), c.seriesPrev, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))) }
    }
    NGap(8)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        KeyLine("You", c.series, false)
        KeyLine(label, c.seriesPrev, true)
        T("10 min ago → now", AirType.secondary, color = c.text2)
    }
}

@Composable
private fun KeyLine(text: String, color: Color, dashed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.width(24.dp).height(12.dp)) {
            drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2.dp.toPx(),
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6f, 5f)) else null)
        }
        Spacer(Modifier.width(6.dp))
        T(text, AirType.secondary, color = air.text2, maxLines = 1)
    }
}

// ---------------------------------------------------------------- I6 room lights

@Composable
private fun LightsScreen(s: UiState) {
    val a = LocalActs.current
    val l = s.out.net.lights
    val on = s.out.on(NetKeys.LIGHTS)
    val mode = lightMode(s)
    val info = InfoText(
        what = "A smart bulb on your home Wi-Fi shows your heart zone's colour, or at night dims as your heart settles.",
        how = "Zone colours: a new zone held 10 seconds sends its colour (the app's zone colours; warm white below zone 1). Night: warm white at 1 % at your resting heart rate, 3 % more for each bpm above it, up to 60 %. At most one command every 2 seconds, only when the colour or brightness changes.",
        from = "Heart rate: your band, live. Zones and resting: your age and your band's resting heart rate.",
        good = "Only a colour and a brightness go to the bulb, on your local network: no account, no cloud. The bulb needs its local control on.",
    )
    DetailScreen("Room lights", info) {
        RowGroup {
            SwitchRow("Lights follow my heart", if (mode == LightMode.NIGHT) "Warm white that dims as your heart settles" else "Each zone's colour on your bulbs", on, Icons.Rounded.Lightbulb) {
                a.out(OutCmd.Switch(NetKeys.LIGHTS, it))
            }
        }
        Segmented(LightMode.entries.map { it.label }, mode.ordinal) { a.out(OutCmd.Pref(NetKeys.LIGHTS_MODE, LightMode.entries[it].name)) }
        l.why?.let { ToneLine(it, Tone.WATCH) }
        if (on && s.zones == null && mode == LightMode.ZONE) ToneLine("Zone colours need your zones: set your age under Settings > Your body and goals.", Tone.WATCH)
        l.last?.let { Note("Last sent" + (l.lastAt?.let { t -> " ${nClock(t)}" } ?: "") + " · $it") }
        Section("Bulbs on this Wi-Fi") {
            if (l.bulbs.isEmpty()) EmptyBlock(if (l.finding) "Looking for bulbs…" else "No bulbs yet. Find them on this Wi-Fi, or type a bulb's address below.")
            else RowGroup {
                l.bulbs.forEachIndexed { i, b ->
                    if (i > 0) Divider()
                    ListRow(b.name, "${b.kind.label} · ${b.ip}", trailing = { IconTarget(Icons.Rounded.Close, "Remove ${b.name}", air.text2) { a.out(OutCmd.Net(NetCmd.LightsRemove(b.ip))) } })
                }
            }
            NGap()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TonalButton(if (l.finding) "Looking for 3 seconds…" else "Find bulbs", modifier = Modifier.weight(1f)) { a.out(OutCmd.Net(NetCmd.LightsFind)) }
                if (l.bulbs.isNotEmpty()) OutlinedButton("Test", modifier = Modifier.weight(1f)) { a.out(OutCmd.Net(NetCmd.LightsTest)) }
            }
            l.found?.let { NGap(8); Note(if (it == 0) "No bulb answered. Check that it is on this Wi-Fi and its local control is on, or add it by address." else "$it bulb${if (it == 1) "" else "s"} answered.") }
        }
        Section("Add a bulb by address") {
            var kind by remember { mutableStateOf(BulbKind.WIZ) }
            var ip by remember { mutableStateOf("") }
            ChoiceChips(BulbKind.entries.map { it.label }, kind.ordinal) { kind = BulbKind.entries[it] }
            NGap(8)
            NField(ip, { v -> ip = v.filter { it.isDigit() || it == '.' }.take(15) }, "Its address on your Wi-Fi (the bulb's app shows it)", number = true, hint = "For example 192.168.1.20")
            NGap(8)
            val ok = Lights.ipOk(ip)
            OutlinedButton("Add", Icons.Rounded.Add, Modifier.fillMaxWidth()) { if (ok) { a.out(OutCmd.Net(NetCmd.LightsAdd(Bulb(kind, ip.trim(), "${kind.label} bulb")))); ip = "" } }
            if (ip.isNotEmpty() && !ok) { NGap(8); Note("An address on a home network looks like 192.168.1.20.") }
        }
        Section("Good to know") {
            Note("Works with bulbs that have local control: WiZ, Yeelight (switch on LAN control in its app) and Govee (switch on LAN control in Govee Home). Bulbs are bought by you; the app side is free.")
            NGap(8)
            Note("While the lights follow, Air Live keeps the band linked with the screen off; its notification says so, with Stop.")
        }
    }
}

// ---------------------------------------------------------------- H20 heart rate repeater

@Composable
private fun RepeaterScreen(s: UiState) {
    val a = LocalActs.current
    val r = s.out.net.rep
    val on = s.out.on(NetKeys.REP)
    val info = InfoText(
        what = "This phone shows itself as a standard Bluetooth heart rate sensor, so a gym bike, a watch or another app can use your band's heart rate while Air Live holds the band.",
        how = "It sends the band's newest bpm once a second (and the beat gaps when the band gives them) to each device that asks for it. A second with no fresh reading sends nothing.",
        from = "Your band, live over Bluetooth.",
        good = "The other device sees the same bpm Air Live shows. Some phones cannot act as a sensor; the screen says so.",
    )
    DetailScreen("Heart rate repeater", info) {
        RowGroup {
            SwitchRow("Share my heart rate as a sensor", "A device you let connect gets the bpm", on, Icons.Rounded.SettingsInputAntenna) { a.out(OutCmd.Switch(NetKeys.REP, it)) }
            Divider(56.dp)
            SwitchRow("Show this phone's Bluetooth name", "Off: devices list a heart rate sensor without a name", s.out.on(NetKeys.REP_NAME)) { a.out(OutCmd.Switch(NetKeys.REP_NAME, it)) }
        }
        if (on) {
            r.why?.let { ToneLine(it, Tone.WATCH) }
            if (r.why == null) Panel {
                T(if (r.advertising) "Showing itself as a heart rate sensor" else "Starting…", AirType.bodyStrong)
                NGap(8)
                if (r.clients.isEmpty()) Note("No device connected. On the bike, watch or app, look for a Bluetooth heart rate sensor.")
                else r.clients.forEach { T(it, AirType.body) }
                if (r.subscribed > 0) { NGap(8); Note("Sending to ${r.subscribed} device${if (r.subscribed == 1) "" else "s"}, once a second.") }
            }
        }
        Section("Good to know") {
            Note("What leaves the phone: the bpm number (and beat gaps), to a device you let connect, only while this is on.")
            NGap(8)
            Note("It asks for Nearby devices (show itself) the first time. While it is on, Air Live keeps the band linked with the screen off; its notification says so, with Stop.")
        }
    }
}

// ---------------------------------------------------------------- H22 wakes when the band appears

@Composable
private fun WakeScreen(s: UiState) {
    val a = LocalActs.current
    val w = s.out.net.wake
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { a.out(OutCmd.Net(NetCmd.WakeCheck)) }
    val info = InfoText(
        what = "Pair the band to Air Live through Android's companion device feature: when the band comes into range and shares heart rate, Android starts Air Live and it links by itself.",
        how = "Android watches for the band itself, with no Air Live code running. When it appears, Air Live links to it (and starts a recording if you switch that on).",
        from = "Android's companion device pairing and your band's Bluetooth signal.",
        good = "Needs Android 12 or newer. Android shows its own pairing sheet once; you can remove the pairing here at any time.",
    )
    DetailScreen("When the band appears", info) {
        if (w.paired != null) {
            RowGroup {
                ListRow("Paired: ${w.paired}", "Android watches for it", Icons.AutoMirrored.Rounded.BluetoothSearching)
                Divider(56.dp)
                SwitchRow("Start recording when it appears", "A recording with your route, as if you tapped Record", s.out.on(NetKeys.WAKE_REC)) { a.out(OutCmd.Switch(NetKeys.WAKE_REC, it)) }
            }
            val times = listOfNotNull(w.appearedAt?.let { "Last appeared ${nClock(it)}" }, w.goneAt?.let { "left ${nClock(it)}" })
            if (times.isNotEmpty()) Note(times.joinToString(" · "))
            w.why?.let { ToneLine(it, Tone.WATCH) }
            OutlinedButton("Remove the pairing", Icons.Rounded.Close, Modifier.fillMaxWidth()) { a.out(OutCmd.Net(NetCmd.WakeUnpair)) }
        } else {
            w.why?.let { ToneLine(it, Tone.WATCH) }
            if (Build.VERSION.SDK_INT >= 31) FilledButton("Pair the band", Icons.AutoMirrored.Rounded.BluetoothSearching, Modifier.fillMaxWidth()) { ctx.activity()?.let { BandWake.pair(it) } }
            Note("Keep the band near the phone with Share heart rate on. Android lists it in its own sheet; tap it once.")
        }
        Section("Good to know") {
            Note("A recording started this way records your route only if Location is allowed all the time; otherwise Android may keep it to the band's heart rate until you open the app.")
        }
    }
}

// ---------------------------------------------------------------- H18 hooks for automation apps

@Composable
private fun HooksScreen(s: UiState) {
    val a = LocalActs.current
    val h = s.out.net.hooks
    val on = s.out.on(NetKeys.HOOKS)
    val above = s.out.int(NetKeys.HOOK_ABOVE, HookDetector.DEFAULT_ABOVE)
    val ctx = LocalContext.current
    val info = InfoText(
        what = "Air Live announces heart events as broadcasts on this phone, so a free automation app on the same phone can dim lights, mute notifications or start a song.",
        how = "Zone changed: a new zone held 20 seconds. Heart rate above: the first reading over your number, armed again once you are 5 bpm below it. Session started and ended: a recording starting and stopping.",
        from = "Your band's live heart rate and your zones.",
        good = "Nothing leaves the phone unless that other app sends it. Any app on this phone can listen while this is on.",
    )
    DetailScreen("Hooks for automation apps", info) {
        RowGroup {
            SwitchRow("Announce heart events", "While the band is linked to this phone", on, Icons.Rounded.Webhook) { a.out(OutCmd.Switch(NetKeys.HOOKS, it)) }
            Divider(56.dp)
            NStep("Heart rate above", Fmt.bpm(above),
                { a.out(OutCmd.Pref(NetKeys.HOOK_ABOVE, (above - 5).coerceIn(60, 220).toString())) },
                { a.out(OutCmd.Pref(NetKeys.HOOK_ABOVE, (above + 5).coerceIn(60, 220).toString())) })
        }
        if (on) Note(if (h.sent == 0) "Nothing sent yet." else "Sent ${h.sent}; the last: ${h.last?.let { HookDetector.label(it) }}" + (h.lastAt?.let { " at ${nClock(it)}" } ?: "") + ".")
        Section("For the automation app") {
            Panel {
                HookDetector.ACTIONS.forEachIndexed { i, act ->
                    if (i > 0) NGap(8)
                    T(HookDetector.label(act), AirType.label, color = air.text2)
                    T(act, AirType.body)
                }
                NGap(12)
                T("Extras", AirType.label, color = air.text2)
                T(HookDetector.EXTRAS, AirType.body)
            }
            NGap(8)
            TonalButton("Copy the names", Icons.Rounded.ContentCopy, Modifier.fillMaxWidth()) {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)?.setPrimaryClip(
                    android.content.ClipData.newPlainText("Air Live hooks", HookDetector.ACTIONS.joinToString("\n") + "\nExtras: " + HookDetector.EXTRAS),
                )
            }
            NGap(8)
            Note("In the automation app, add a trigger for an Android broadcast (often called Intent received) with one of these actions.")
        }
        Section("Good to know") {
            Note("Any app on this phone can read these announcements while this is on. Each carries only the bpm, the zone and the time; nothing leaves the phone unless an app you set up sends it.")
        }
    }
}

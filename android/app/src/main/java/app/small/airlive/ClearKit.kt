package app.small.airlive

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Report
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Today
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.withFrameNanos
import kotlin.math.min
import kotlin.math.pow

// ---------------------------------------------------------------- what every screen can reach

/** "How it is worked out" (DESIGN.md 4.12): What it is, How (words, then today's numbers), From, Good to know. */
data class InfoText(val what: String, val how: String, val from: String, val good: String? = null, val title: String = "How it is worked out")

/**
 * Moving around the app (ClearApp provides it). [open] takes an IA.md screen id ("readiness", "places"...), a number's
 * history ("number:rest") or a Settings page ("settings", "settings-data", "permissions" ...).
 */
class Nav(
    val open: (String) -> Unit,
    val back: () -> Unit,
    val tab: (Int) -> Unit,
    val info: (InfoText) -> Unit,
    val band: () -> Unit,
)

val LocalNav = staticCompositionLocalOf { Nav({}, {}, {}, {}, {}) }
val LocalActs = staticCompositionLocalOf<Actions> { object : Actions {
    override fun scan() {}
    override fun connect(f: Found) {}
    override fun disconnect() {}
    override fun toggleRecord() {}
    override fun share() {}
    override fun openMap() {}
    override fun allowHistory() {}
    override fun refreshHistory() {}
} }

/** True when the system's "Remove animations" is on (or a still render): every change is instant, the heart does not pulse. */
val LocalStill = staticCompositionLocalOf { false }

/** Where screens read "now" ("40 min ago", in 20 min, today's date): the phone's clock; renders and the demo fix it to the made-up sample's time. */
val LocalClock = staticCompositionLocalOf<java.time.Clock> { java.time.Clock.systemDefaultZone() }

/** The tab icons and words (DESIGN.md 1.8). */
val TABS = listOf("Today", "Heart", "Activity", "Sleep", "Trends")

/** The permission row icons (DESIGN.md 1.8). */
fun permIcon(p: Perm): ImageVector = when (p) {
    Perm.NEARBY -> Icons.Rounded.Bluetooth
    Perm.HEALTH -> Icons.Rounded.MonitorHeart
    Perm.ACTIVITY -> Icons.Rounded.DirectionsWalk
    Perm.LOCATION, Perm.LOCATION_ALWAYS -> Icons.Rounded.LocationOn
    Perm.BATTERY -> Icons.Rounded.BatteryFull
    Perm.CALENDAR -> Icons.Rounded.CalendarMonth
    Perm.CALLS -> Icons.Rounded.Call
    Perm.MIC -> Icons.Rounded.Mic
    Perm.USAGE -> Icons.Rounded.DataUsage
    Perm.NOTIFY -> Icons.Rounded.Notifications
    Perm.SMS -> Icons.Rounded.Sms
}

/** The first permission an IA.md screen still needs on this phone (null = it has everything). */
fun needs(id: String, s: UiState): Perm? = PermNeeds.missing(id, s.setup.snap)

// ---------------------------------------------------------------- text

@Composable
fun T(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = air.text, maxLines: Int = Int.MAX_VALUE, align: TextAlign? = null) {
    Text(text, modifier, color = color, style = style, maxLines = maxLines, overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis, textAlign = align)
}

/** A whole number that counts from its old value to the new one in 300 ms (instant with animations off). */
@Composable
fun CountText(value: Int, style: TextStyle, modifier: Modifier = Modifier, color: Color = air.text, fmt: (Int) -> String = { Fmt.count(it) }) {
    val still = LocalStill.current
    val v by animateIntAsState(value, if (still) tween(0) else tween(Motion.COUNT, easing = Motion.standard), label = "count")
    T(fmt(v), style, modifier, color)
}

/** A big number and its unit, baseline-aligned (the unit in text2). */
@Composable
fun ValueUnit(value: String, unit: String, style: TextStyle = AirType.numL, modifier: Modifier = Modifier, color: Color = air.text) {
    Row(modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Bottom) {
        T(value, style, Modifier.alignByBaseline(), color)
        if (unit.isNotEmpty()) {
            Spacer(Modifier.width(4.dp))
            T(unit, AirType.unit, Modifier.alignByBaseline(), air.text2)
        }
    }
}

// ---------------------------------------------------------------- bars (DESIGN.md 4.1 - 4.3)

@Composable
fun TabTopBar(title: String, s: UiState, scrolled: Boolean = false) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth().background(air.surface)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = Space.side, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            T(title, AirType.titleL, Modifier.weight(1f).semantics { heading() })
            BandChip(s) { nav.band() }
            IconTarget(Icons.Rounded.Settings, "Settings") { nav.open("settings") }
        }
        if (scrolled) Box(Modifier.fillMaxWidth().height(1.dp).background(air.divider))
    }
}

@Composable
fun DetailTopBar(title: String, info: InfoText? = null, scrolled: Boolean = false) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth().background(air.surface)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.AutoMirrored.Rounded.ArrowBack, "Back") { nav.back() }
            T(title, AirType.titleL, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() })
            if (info != null) IconTarget(Icons.Rounded.Info, "How it is worked out") { nav.info(info) }
        }
        if (scrolled) Box(Modifier.fillMaxWidth().height(1.dp).background(air.divider))
    }
}

/** A 24 dp icon on a 48 dp target. */
@Composable
fun IconTarget(icon: ImageVector, label: String, tint: Color = air.text2, onClick: () -> Unit) {
    Box(Modifier.size(Space.target).clip(CircleShape).clickable(onClickLabel = label, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(24.dp), tint = tint)
    }
}

/** Five labelled tabs; labels capped at 1.3x the font scale so all five fit (DESIGN.md 1.3). */
@Composable
fun AirBottomBar(selected: Int, onSelect: (Int) -> Unit) {
    val on = listOf(Icons.Rounded.Today, Icons.Rounded.Favorite, Icons.Rounded.DirectionsWalk, Icons.Rounded.Bedtime, Icons.Rounded.Insights)
    val off = listOf(Icons.Outlined.Today, Icons.Outlined.FavoriteBorder, Icons.Rounded.DirectionsWalk, Icons.Outlined.Bedtime, Icons.Outlined.Insights)
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(air.divider))
        NavigationBar(containerColor = air.surface, tonalElevation = 0.dp) {
            TABS.forEachIndexed { i, name ->
                val sel = i == selected
                NavigationBarItem(
                    selected = sel, onClick = { onSelect(i) },
                    icon = { Icon(if (sel) on[i] else off[i], null, Modifier.size(24.dp)) },
                    label = { CappedScale(1.3f) { T(name, if (sel) AirType.nav.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) else AirType.nav, color = if (sel) air.text else air.text2, maxLines = 1) } },
                    alwaysShowLabel = true,
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = air.onAccentC, indicatorColor = air.accentC, unselectedIconColor = air.text2,
                        selectedTextColor = air.text, unselectedTextColor = air.text2,
                    ),
                )
            }
        }
    }
}

/** Text inside grows at most [cap] times its size however large the system font is (bottom-bar labels, chart axes). */
@Composable
fun CappedScale(cap: Float, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    if (d.fontScale <= cap) content()
    else CompositionLocalProvider(LocalDensity provides Density(d.density, cap), content = content)
}

/** DESIGN.md 4.3: "Air · 71 %", searching, off, low battery. Tap: the Band sheet. */
@Composable
fun BandChip(s: UiState, onClick: () -> Unit) {
    val low = s.connected && (s.batteryPct ?: 100) < 15
    val text = when {
        s.connected -> "Air · " + (s.batteryPct?.let { Fmt.pct(it) } ?: "on")
        s.scanning -> "Air · searching"
        else -> "Air · off"
    }
    val color = if (low) air.watch else if (s.connected || s.scanning) air.text else air.text2
    Box(Modifier.heightIn(min = Space.target).clickable(onClickLabel = "Band", role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier.heightIn(min = 36.dp).border(1.dp, air.outline, Radius.full).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (low) Icons.Rounded.Warning else Icons.Rounded.Watch, null, Modifier.size(18.dp), tint = color)
            Spacer(Modifier.width(6.dp))
            CappedScale(1.3f) { T(text, AirType.label, color = color, maxLines = 1) }
            if (s.scanning && !s.connected) {
                Spacer(Modifier.width(6.dp))
                CircularProgressIndicator(Modifier.size(16.dp), color = air.text2, strokeWidth = 2.dp)
            } else if (s.connected && s.bpm != null) {
                Spacer(Modifier.width(6.dp))
                Box(Modifier.size(8.dp).background(air.live, CircleShape))
            }
        }
    }
}

// ---------------------------------------------------------------- screen blocks (DESIGN.md 3)

/** The one headline sentence of a screen and its date / basis line. */
@Composable
fun Headline(text: String, sub: String? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp)) {
        T(text, AirType.headline, Modifier.semantics { heading() })
        if (sub != null) { Spacer(Modifier.height(4.dp)); T(sub, AirType.secondary, color = air.text2) }
    }
}

/** A section label between groups of cards on a tab. */
@Composable
fun SectionLabel(text: String) {
    T(text, AirType.titleS, Modifier.padding(top = 24.dp - Space.cardGap, bottom = 8.dp - Space.cardGap).semantics { heading() }, air.text2)
}

/** A section of a detail screen: its title, 12 dp, its content; sections sit 32 dp apart (the column adds the gap). */
@Composable
fun Section(title: String, info: InfoText? = null, content: @Composable ColumnScope.() -> Unit) {
    val nav = LocalNav.current
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(title, AirType.titleM, Modifier.weight(1f).semantics { heading() })
            if (info != null) IconTarget(Icons.Rounded.Info, "How it is worked out") { nav.info(info) }
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

/** A card surface for detail content (charts, lists). */
@Composable
fun Panel(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(16.dp), content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(Radius.card).background(air.surface).padding(padding), content = content)
}

/** A body paragraph in text2 (helper text, "how" lines). */
@Composable
fun Note(text: String, modifier: Modifier = Modifier) = T(text, AirType.secondary, modifier, air.text2)

// ---------------------------------------------------------------- status (DESIGN.md 4.5)

fun toneIcon(t: Tone): ImageVector? = when (t) {
    Tone.GOOD -> Icons.Rounded.CheckCircle
    Tone.WATCH -> Icons.Rounded.Warning
    Tone.LOW -> Icons.Rounded.Report
    Tone.NEUTRAL -> null
}

@Composable
fun toneColors(t: Tone): Pair<Color, Color> = when (t) {
    Tone.GOOD -> air.good to air.goodC
    Tone.WATCH -> air.watch to air.watchC
    Tone.LOW -> air.low to air.lowC
    Tone.NEUTRAL -> air.text2 to air.surface2
}

@Composable
fun StatusPill(tone: Tone, word: String) {
    val (fg, bg) = toneColors(tone)
    Row(Modifier.heightIn(min = 28.dp).clip(Radius.full).background(bg).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        toneIcon(tone)?.let { Icon(it, null, Modifier.size(16.dp), tint = fg); Spacer(Modifier.width(4.dp)) }
        T(word, AirType.label, color = fg, maxLines = 1)
    }
}

/** A line led by its status icon (the vs-usual line). */
@Composable
fun ToneLine(text: String, tone: Tone?, style: TextStyle = AirType.body) {
    Row(verticalAlignment = Alignment.Top) {
        if (tone != null) toneIcon(tone)?.let {
            Icon(it, null, Modifier.padding(top = 2.dp).size(20.dp), tint = toneColors(tone).first)
            Spacer(Modifier.width(6.dp))
        }
        T(text, style, color = air.text2)
    }
}

// ---------------------------------------------------------------- the summary card (DESIGN.md 4.4)

sealed interface CardState {
    data object Normal : CardState
    data object Loading : CardState
    /** Live cards: the band is not connected. */
    data object NoReading : CardState
    /** First days: says exactly when it fills. */
    data class Empty(val text: String) : CardState
    data class Needs(val perm: Perm) : CardState
    data class Error(val text: String = "Couldn't read Health Connect") : CardState
    /** A feature switched off. */
    data class Off(val text: String = "Off") : CardState
}

data class CardAction(val label: String, val filled: Boolean = false, val onClick: () -> Unit)

@Composable
fun SummaryCard(
    icon: ImageVector,
    title: String,
    value: String?,
    unit: String = "",
    status: Pair<Tone, String>? = null,
    line: String? = null,
    lineTone: Tone? = null,
    spark: List<Double?>? = null,
    progress: Float? = null,
    progressDone: Boolean = false,
    source: String? = null,
    action: CardAction? = null,
    state: CardState = CardState.Normal,
    onClick: (() -> Unit)? = null,
) {
    val a = LocalActs.current
    val big = LocalDensity.current.fontScale > 1.5f
    val desc = buildString {
        append(title); append(". ")
        when (state) {
            CardState.Loading -> append("Loading…")
            CardState.NoReading -> append("No reading, band not connected.")
            is CardState.Empty -> append(state.text)
            is CardState.Needs -> append(PermNeeds.line(state.perm))
            is CardState.Error -> append(state.text)
            is CardState.Off -> append(state.text)
            CardState.Normal -> {
                value?.let { append(it); if (unit.isNotEmpty()) append(" $unit"); append(". ") }
                status?.let { append(it.second); append(". ") }
                line?.let { append(it) }
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().heightIn(min = 112.dp).clip(Radius.card).background(air.surface)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "Open $title", role = Role.Button, onClick = onClick) else Modifier)
            .padding(16.dp),
    ) {
        // the card is one TalkBack node; its button a second one
        Column(Modifier.clearAndSetSemantics { contentDescription = desc }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.size(24.dp), tint = air.text2)
                Spacer(Modifier.width(8.dp))
                T(title, AirType.titleS, Modifier.weight(1f))
                if (state == CardState.Normal && status != null && !big) { Spacer(Modifier.width(8.dp)); StatusPill(status.first, status.second) }
                if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
            }
            // large text: the pill gets its own line under the title, so the title never breaks mid-word
            if (big && state == CardState.Normal && status != null) { Spacer(Modifier.height(8.dp)); StatusPill(status.first, status.second) }
            Spacer(Modifier.height(8.dp))
            when (state) {
                CardState.Loading -> {
                    Skeleton(120.dp, 36.dp); Spacer(Modifier.height(8.dp)); Skeleton(200.dp, 16.dp)
                }
                CardState.NoReading -> {
                    T("–", AirType.numL, color = air.text2)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Bluetooth, null, Modifier.size(20.dp), tint = air.text2)
                        Spacer(Modifier.width(6.dp))
                        T("No reading · band not connected", AirType.body, color = air.text2)
                    }
                }
                is CardState.Empty -> {
                    T("–", AirType.numL, color = air.text2)
                    T(state.text, AirType.body, color = air.text2)
                }
                is CardState.Needs -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(permIcon(state.perm), null, Modifier.size(24.dp), tint = air.text2)
                    Spacer(Modifier.width(8.dp))
                    T(PermNeeds.line(state.perm) + " to " + state.perm.line.replaceFirstChar { it.lowercase() }, AirType.body, color = air.text2)
                }
                is CardState.Error -> T(state.text, AirType.body, color = air.text2)
                is CardState.Off -> T(state.text, AirType.body, color = air.text2)
                CardState.Normal -> {
                    if (value != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                        ValueUnit(value, unit, modifier = Modifier.weight(1f))
                        if (spark != null && !big && spark.count { it != null } >= 2) Sparkline(spark, Modifier.size(96.dp, 40.dp))
                    }
                    if (line != null) { Spacer(Modifier.height(4.dp)); ToneLine(line, lineTone) }
                    if (progress != null) { Spacer(Modifier.height(12.dp)); ProgressBar(progress, progressDone) }
                    if (source != null) { Spacer(Modifier.height(8.dp)); Note(source) }
                }
            }
        }
        when (state) {
            CardState.NoReading -> { Spacer(Modifier.height(12.dp)); TonalButton("Connect", Icons.Rounded.Bluetooth) { a.scan() } }
            is CardState.Needs -> { Spacer(Modifier.height(12.dp)); TonalButton("Turn on") { a.setup(SetupCmd.TurnOn(state.perm)) } }
            is CardState.Error -> TextButton("Try again") { a.refreshHistory() }
            is CardState.Off -> action?.let { TextButton(it.label, onClick = it.onClick) }
            CardState.Normal -> action?.let { Spacer(Modifier.height(12.dp)); if (it.filled) FilledButton(it.label, onClick = it.onClick) else TonalButton(it.label, onClick = it.onClick) }
            else -> {}
        }
    }
}

@Composable
fun Skeleton(w: Dp, h: Dp) = Box(Modifier.size(w, h).clip(Radius.sm).background(air.surface2))

/** 8 high, radius full; reached = good colour with a tick. */
@Composable
fun ProgressBar(fraction: Float, done: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(8.dp).clip(Radius.full).background(air.surface2)) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(8.dp).clip(Radius.full).background(if (done) air.good else air.accent))
        }
        if (done) { Spacer(Modifier.width(6.dp)); Icon(Icons.Rounded.CheckCircle, "Goal reached", Modifier.size(20.dp), tint = air.good) }
    }
}

// ---------------------------------------------------------------- buttons, chips, switches (DESIGN.md 4.10, 4.11)

@Composable
private fun Btn(text: String, icon: ImageVector?, bg: Color, fg: Color, border: Color?, modifier: Modifier, onClick: () -> Unit) {
    val m = modifier.heightIn(min = 48.dp).clip(Radius.full).background(bg)
        .then(if (border != null) Modifier.border(1.dp, border, Radius.full) else Modifier)
        .clickable(role = Role.Button, onClick = onClick)
        .padding(horizontal = if (icon != null) 16.dp else 24.dp)
    Row(m, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp), tint = fg); Spacer(Modifier.width(8.dp)) }
        T(text, AirType.bodyStrong, color = fg, align = TextAlign.Center)
    }
}

@Composable fun FilledButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit) = Btn(text, icon, air.accent, air.onAccent, null, modifier, onClick)
@Composable fun TonalButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit) = Btn(text, icon, air.accentC, air.onAccentC, null, modifier, onClick)
@Composable fun OutlinedButton(text: String, icon: ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit) = Btn(text, icon, Color.Transparent, air.accent, air.outline, modifier, onClick)

@Composable
fun TextButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clip(Radius.full).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        T(text, AirType.bodyStrong, color = air.accent)
    }
}

/** A filter / range chip: unselected outline, selected accentC with a check. */
@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (selected) air.accentC else Color.Transparent, tween(Motion.SHORT, easing = Motion.standard), label = "chip")
    Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Checkbox, onClickLabel = text, onClick = onClick).semantics { contentDescription = text + if (selected) ", selected" else "" },
        contentAlignment = Alignment.Center) {
        Row(
            Modifier.heightIn(min = 40.dp).clip(Radius.full).background(bg)
                .then(if (selected) Modifier else Modifier.border(1.dp, air.outline, Radius.full)).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) { Icon(Icons.Rounded.Check, null, Modifier.size(18.dp), tint = air.onAccentC); Spacer(Modifier.width(6.dp)) }
            T(text, AirType.label, color = if (selected) air.onAccentC else air.text, maxLines = 1)
        }
    }
}

/** Chips that wrap; [selected] = the chosen index (single choice). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChoiceChips(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, o -> Chip(o, i == selected) { onSelect(i) } }
    }
}

/** A segmented choice (Appearance; alert minutes). Above 1.5x text it becomes one radio row per option (never truncated). */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    if (LocalDensity.current.fontScale > 1.5f) {
        Column {
            options.forEachIndexed { i, o ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { onSelect(i) }
                        .semantics(mergeDescendants = true) { contentDescription = o + if (i == selected) ", selected" else "" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (i == selected) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null,
                        Modifier.size(24.dp), tint = if (i == selected) air.accent else air.text2)
                    Spacer(Modifier.width(16.dp))
                    T(o, AirType.body)
                }
            }
        }
        return
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, o ->
            SegmentedButton(
                selected = i == selected, onClick = { onSelect(i) }, shape = SegmentedButtonDefaults.itemShape(i, options.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = air.accentC, activeContentColor = air.onAccentC, inactiveContainerColor = air.surface,
                    inactiveContentColor = air.text, activeBorderColor = air.outline, inactiveBorderColor = air.outline,
                ),
                label = { T(o, AirType.label, color = if (i == selected) air.onAccentC else air.text, maxLines = 1) },
            )
        }
    }
}

@Composable
fun AirSwitch(on: Boolean, onChange: ((Boolean) -> Unit)?) {
    Switch(
        checked = on, onCheckedChange = onChange,
        thumbContent = if (on) { { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = air.accent) } } else null,
        colors = SwitchDefaults.colors(
            checkedTrackColor = air.accent, checkedThumbColor = air.onAccent, uncheckedTrackColor = air.surface2,
            uncheckedBorderColor = air.outline, uncheckedThumbColor = air.outline,
        ),
    )
}

// ---------------------------------------------------------------- rows (DESIGN.md 4.9, 4.14)

@Composable
fun ListRow(
    title: String,
    sub: String? = null,
    icon: ImageVector? = null,
    value: String? = null,
    pill: Pair<Tone, String>? = null,
    chevron: Boolean = false,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (sub == null) 56.dp else 72.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(24.dp), tint = air.text2); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            T(title, AirType.body)
            if (sub != null) T(sub, AirType.secondary, color = air.text2)
        }
        if (value != null) { Spacer(Modifier.width(12.dp)); T(value, AirType.bodyStrong, Modifier.widthIn(max = 200.dp), align = TextAlign.End) }
        if (pill != null) { Spacer(Modifier.width(12.dp)); StatusPill(pill.first, pill.second) }
        trailing?.let { Spacer(Modifier.width(12.dp)); it() }
        if (chevron) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
    }
}

/** A row whose whole width toggles its switch. */
@Composable
fun SwitchRow(title: String, sub: String? = null, on: Boolean, icon: ImageVector? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (sub == null) 56.dp else 72.dp)
            .clickable(role = Role.Switch, onClickLabel = title) { onChange(!on) }.padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { role = Role.Switch },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, Modifier.size(24.dp), tint = air.text2); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            T(title, AirType.body)
            if (sub != null) T(sub, AirType.secondary, color = air.text2)
        }
        Spacer(Modifier.width(12.dp))
        AirSwitch(on, null)
    }
}

/** Rows inside a surface, with dividers inset. */
@Composable
fun RowGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface), content = content)
}

@Composable
fun Divider(inset: Dp = 16.dp) = Box(Modifier.padding(start = inset).fillMaxWidth().height(1.dp).background(air.divider))

/** Label left, value right (summary rows: Average, Best day ...). */
@Composable
fun ValueRows(rows: List<Triple<String, String?, String>>) {
    RowGroup {
        rows.forEachIndexed { i, (label, sub, value) ->
            if (i > 0) Divider()
            ListRow(label, sub, value = value)
        }
    }
}

/** DESIGN.md 4.14: a permission row with its live status and Turn on. */
@Composable
fun PermRow(p: Perm, snap: PermSnapshot, onTurnOn: () -> Unit) {
    val st = PermLogic.status(p, snap)
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(air.surface2, CircleShape), contentAlignment = Alignment.Center) {
            Icon(permIcon(p), null, Modifier.size(24.dp), tint = air.text)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            T(p.title, AirType.bodyStrong)
            T(p.line, AirType.secondary, color = air.text2)
        }
        Spacer(Modifier.width(8.dp))
        when (st) {
            PermStatus.ON, PermStatus.NOT_NEEDED -> StatusPill(Tone.GOOD, "On")
            PermStatus.OFF, PermStatus.PARTLY -> if (p.grant == Grant.DIALOG || p.grant == Grant.HEALTH_SHEET) TextButton("Turn on", onClick = onTurnOn)
                else Box(Modifier.clickable(role = Role.Button, onClick = onTurnOn)) { StatusPill(Tone.WATCH, "Needs a step") }
            PermStatus.BLOCKED, PermStatus.NO_APP -> Box(Modifier.clickable(role = Role.Button, onClick = onTurnOn)) { StatusPill(Tone.WATCH, "Needs a step") }
        }
    }
}

/** A detail-level "Needs ..." block with Turn on (DESIGN.md 4.16). */
@Composable
fun NeedsBlock(p: Perm) {
    val a = LocalActs.current
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(permIcon(p), null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T(PermNeeds.line(p), AirType.bodyStrong)
        }
        Spacer(Modifier.height(4.dp))
        Note(p.line + ".")
        Spacer(Modifier.height(12.dp))
        TonalButton("Turn on") { a.setup(SetupCmd.TurnOn(p)) }
    }
}

/** The words for an empty chart or section (DESIGN.md 4.16): never a blank chart. */
@Composable
fun EmptyBlock(text: String, action: CardAction? = null) {
    Panel {
        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                T(text, AirType.body, color = air.text2, align = TextAlign.Center)
                action?.let { Spacer(Modifier.height(12.dp)); TonalButton(it.label, onClick = it.onClick) }
            }
        }
    }
}

// ---------------------------------------------------------------- the (i) sheet, the past-day banner (DESIGN.md 4.12, 4.13)

@Composable
fun InfoSheetContent(info: InfoText, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
        T(info.title, AirType.titleL, Modifier.semantics { heading() })
        Spacer(Modifier.height(16.dp))
        listOf("What it is" to info.what, "How" to info.how, "From" to info.from).forEach { (h, b) ->
            T(h, AirType.titleS); Spacer(Modifier.height(4.dp)); T(b, AirType.body); Spacer(Modifier.height(16.dp))
        }
        info.good?.let { T("Good to know", AirType.titleS); Spacer(Modifier.height(4.dp)); T(it, AirType.body); Spacer(Modifier.height(16.dp)) }
        FilledButton("Close", modifier = Modifier.fillMaxWidth(), onClick = onClose)
    }
}

@Composable
fun PastDayBanner(text: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(air.accentC).padding(start = 16.dp, end = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        T(text, AirType.body, Modifier.weight(1f), air.onAccentC)
        Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onBack).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            T("Back to today", AirType.bodyStrong, color = air.onAccentC)
        }
    }
}

// ---------------------------------------------------------------- the live heart (DESIGN.md 1.6, 4.7)

/**
 * The heart icon on Heart now: one pulse per beat the band reported (scale 1 -> 1.15 over the first 30 %, back over the
 * rest; one pulse lasts min(0.4 RR, 300 ms)). No reading: an outlined heart. Animations off: a still filled heart.
 * [beats] gives the newest beat's age and its RR (seconds); the frame loop runs only while the band is live.
 */
@Composable
fun PulseHeart(live: Boolean, beats: BeatFeed?, size: Dp = 32.dp) {
    val still = LocalStill.current
    val at = LocalPulseAt.current
    val scale = remember { mutableFloatStateOf(1f) }
    if (at != null && live && beats != null) scale.floatValue = pulseScale(beats, at)
    else if (live && !still && beats != null) LaunchedEffect(beats) {
        val t0 = System.nanoTime()
        if (beats === Band.feed) Band.clockStartNanos = t0
        while (true) withFrameNanos { now -> scale.floatValue = pulseScale(beats, (now - t0) / 1e9f) }
    }
    Icon(
        if (live) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder, null,
        Modifier.size(size).graphicsLayer { val k = scale.floatValue; scaleX = k; scaleY = k },
        tint = if (live) air.live else air.text2,
    )
}

/** A fixed moment on the beat feed's clock (the demo clip's frames); null = the real clock. */
val LocalPulseAt = staticCompositionLocalOf<Float?> { null }

/** One pulse per beat: 1 -> 1.15 over the first 30 % (decelerate), back over the rest; a pulse lasts min(0.4 RR, 300 ms). */
fun pulseScale(beats: BeatFeed, t: Float): Float {
    val ages = FloatArray(1)
    if (beats.ages(t, ages) < 1) return 1f
    val age = ages[0]
    val rr = beats.rr(t).takeIf { it > 0f } ?: 1f
    val len = min(0.4f * rr, 0.3f)
    if (age !in 0f..len) return 1f
    val p = age / len
    return if (p < 0.3f) 1f + 0.15f * (1f - (1f - p / 0.3f).let { it * it }) else 1.15f - 0.15f * ((p - 0.3f) / 0.7f)
}

/** Zone chip: the zone's colour dot and "Zone 2 · Easy". */
@Composable
fun ZoneChip(zone: Int, word: String) {
    Row(Modifier.heightIn(min = 32.dp).clip(Radius.full).background(air.surface2).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (zone in 1..5) { Box(Modifier.size(12.dp).background(air.z[zone - 1], CircleShape)); Spacer(Modifier.width(8.dp)) }
        T(if (zone in 1..5) "Zone $zone · $word" else word, AirType.label)
    }
}

val ZONE_WORDS = listOf("Below zones", "Warm-up", "Easy", "Aerobic", "Threshold", "Max")

/** The bpm of zone [z] (1-5): from its lower bound to just under the next (zone 5 up to the maximum). */
fun Zones.rangeOf(z: Int): IntRange = bounds[z - 1]..(if (z < 5) bounds[z] - 1 else max)

/** "112–130" for each zone (index 0 unused), for ZoneBars. */
fun Zones.words(): List<String> = listOf("") + (1..5).map { Fmt.range(rangeOf(it).first, rangeOf(it).last) + " bpm" }

/** The trail's colour index for a bpm: zone 0-5 (air.z[zone - 1] for 1-5), or a plain band without zones; -1 = no heart rate. */
internal fun trailIndex(z: Zones?, bpm: Int?): Int = when {
    bpm == null -> -1
    z != null -> z.zoneOf(bpm)
    bpm < 70 -> 1
    bpm < 100 -> 2
    bpm < 130 -> 3
    bpm < 155 -> 4
    else -> 5
}

/** A map scale bar's length: 1, 2 or 5 times a power of ten metres, at most [m]. */
internal fun niceMetres(m: Double): Double {
    if (m <= 1) return 1.0
    val p = 10.0.pow(kotlin.math.floor(kotlin.math.log10(m)))
    return listOf(5.0, 2.0, 1.0).map { it * p }.first { it <= m }
}

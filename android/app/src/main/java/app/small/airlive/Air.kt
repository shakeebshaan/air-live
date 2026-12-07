package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/*
 * Air Live 2.0: five pages you swipe between over a living background.
 * LIVE is the heart now; DAY, SLEEP and TRENDS chart what Google Health synced; DATA keeps every 1.x card and note.
 */

/* 3.0: MOVE (the phone's motion) and MAP (the heart trail) join the five 2.0 pages. */
private val TITLES = listOf("LIVE", "MOVE", "MAP", "DAY", "SLEEP", "TRENDS", "DATA")

private fun f0(v: Double) = String.format(Locale.US, "%,d", v.roundToLong())
private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
private fun dur(min: Double) = min.roundToInt().let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" }
private fun secs(n: Int) = if (n < 60) "${n}s" else "${n / 60} min ${n % 60}s"

@Composable
fun AirApp(s: UiState, a: Actions, startPage: Int = 0) {
    var slow by remember { mutableStateOf(false) }
    val clock = fxClock { slow = true }
    val live = s.connected && s.bpm != null && s.hrStaleS < 5
    val searching = !s.connected && (s.scanning || s.device != null)
    val look = heartLook(s.zones, if (live) s.bpm else null)
    CompositionLocalProvider(LocalClock provides clock, LocalLite provides (slow || LocalLiteStart.current)) {
        Box(Modifier.fillMaxSize().background(P.Bg)) {
            Backdrop(if (live) look.color else if (searching) P.Cyan else P.Violet, if (live) s.bpm else null, Modifier.fillMaxSize())
            val pager = rememberPagerState(startPage) { TITLES.size }
            val scope = rememberCoroutineScope()
            LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { a.onPage(it) } }
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                TopBar(s, live, searching, Modifier.padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 12.dp)) {
                    if (!s.connected && s.device == null) a.scan()
                }
                Tabs(pager, Modifier.padding(horizontal = 16.dp)) { scope.launch { pager.animateScrollToPage(it) } }
                HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { page ->
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        when (page) {
                            0 -> LivePage(s, a, live, searching)
                            1 -> MovePage(s, a, if (live) look.color else P.Cyan)
                            2 -> MapPage(s, a)
                            3 -> DayPage(s, a)
                            4 -> SleepPage(s, a)
                            5 -> TrendsPage(s, a)
                            else -> DataPage(s, a)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(s: UiState, live: Boolean, searching: Boolean, modifier: Modifier, onLink: () -> Unit) {
    val clock = LocalClock.current
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column {
            BasicText("AIR LIVE", style = txt(17.sp, P.Ink, FontWeight.Black, spacing = 6.sp))
            BasicText(s.device ?: "Fitbit Air", style = txt(10.sp, P.Dim, spacing = 1.sp))
        }
        Spacer(Modifier.weight(1f))
        if (s.recording) {
            Row(
                Modifier.glass(18.dp, P.Heart).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Canvas(Modifier.size(9.dp)) { drawCircle(P.Heart.copy(alpha = 0.45f + 0.55f * (0.5f + 0.5f * sin(clock.value * 4f))), size.minDimension / 2) }
                Spacer(Modifier.width(6.dp))
                BasicText("REC " + TrackMath.clock(s.recordS), style = txt(11.sp, P.Ink, FontWeight.Black, mono = true))
            }
            Spacer(Modifier.width(8.dp))
        }
        val (text, col) = when {
            live -> "LIVE" to P.Calm
            s.connected -> "LINKED" to P.Lime
            searching -> "SEARCHING" to P.Cyan
            else -> "OFFLINE" to P.Dim
        }
        Row(
            Modifier.glass(18.dp).clickable(onClick = onLink).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(Modifier.size(12.dp)) {
                val t = clock.value
                val p = when {
                    live -> beat(t, s.bpm)
                    searching || s.connected -> 0.5f + 0.5f * sin(t * 5f)
                    else -> 0f
                }
                drawCircle(col.copy(alpha = 0.4f * p), size.minDimension / 2)
                drawCircle(col, size.minDimension / 4)
            }
            Spacer(Modifier.width(7.dp))
            BasicText(text, style = txt(11.sp, col, FontWeight.Black, spacing = 2.sp))
            s.batteryPct?.let {
                Spacer(Modifier.width(10.dp))
                BasicText("$it%", style = txt(11.sp, P.Dim, mono = true))
            }
        }
    }
}

@Composable
private fun Tabs(pager: PagerState, modifier: Modifier, onTap: (Int) -> Unit) {
    Box(modifier.fillMaxWidth().height(42.dp).glass(21.dp)) {
        Canvas(Modifier.matchParentSize()) {
            val cw = size.width / TITLES.size
            val x = cw * (pager.currentPage + pager.currentPageOffsetFraction)
            val inset = 4.dp.toPx()
            val r = CornerRadius((size.height - 2 * inset) / 2)
            drawRoundRect(Brush.horizontalGradient(listOf(P.Heart.copy(alpha = 0.35f), P.Violet.copy(alpha = 0.35f)), x, x + cw), Offset(x, 0f), Size(cw, size.height), CornerRadius(size.height / 2))
            drawRoundRect(Brush.horizontalGradient(listOf(P.Heart, P.Violet), x, x + cw), Offset(x + inset, inset), Size(cw - 2 * inset, size.height - 2 * inset), r)
        }
        Row(Modifier.matchParentSize()) {
            TITLES.forEachIndexed { i, t ->
                Box(Modifier.weight(1f).fillMaxHeight().clickable { onTap(i) }, contentAlignment = Alignment.Center) {
                    BasicText(t, style = txt(10.sp, if (pager.currentPage == i) P.Ink else P.Dim, FontWeight.Black, spacing = 0.6.sp), maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun Toggle(title: String, sub: String, on: Boolean, accent: Color, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.glass(18.dp, if (on) accent else Color.White).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(if (on) accent else accent.copy(alpha = 0.4f), CircleShape))
            Spacer(Modifier.width(8.dp))
            BasicText(title, style = txt(12.sp, P.Ink, FontWeight.Black, spacing = 1.5.sp))
        }
        Spacer(Modifier.height(3.dp))
        BasicText(sub, style = txt(10.sp, P.Dim))
    }
}

@Composable
private fun StatText(label: String, text: String?, unit: String, accent: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        BasicText(label, style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            BasicText(text ?: "-", style = txt(21.sp, if (text == null) P.Faint else P.Ink, FontWeight.Bold, mono = true))
            if (text != null && unit.isNotEmpty()) {
                Spacer(Modifier.width(3.dp))
                BasicText(unit, Modifier.padding(bottom = 3.dp), style = txt(11.sp, accent, FontWeight.SemiBold))
            }
        }
    }
}

@Composable
internal fun Key(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(5.dp))
        BasicText(text, style = txt(10.sp, P.Dim))
    }
}

private fun synced(h: BandDay): String {
    val m = h.newest?.let { Duration.between(it, h.readAt).toMinutes() } ?: return "nothing synced yet"
    val ago = when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        else -> "${m / 60} h ${m % 60} min ago"
    }
    return "newest band record $ago  ·  checks every minute"
}

@Composable
private fun NoHistory(s: UiState, a: Actions) {
    Deck("BAND HISTORY", "steps, sleep and trends", P.Violet) { HistoryHint(s, a) }
}

// ---------------------------------------------------------------- LIVE

@Composable
private fun LivePage(s: UiState, a: Actions, live: Boolean, searching: Boolean) {
    val zone = heartLook(s.zones, if (live) s.bpm else null)
    val accent = if (live) zone.color else P.Heart
    Reactor(s.bpm, live, searching, Modifier.fillMaxWidth().aspectRatio(1.1f), s.zones)
    BasicText(s.status, Modifier.fillMaxWidth().padding(horizontal = 8.dp), style = txt(13.sp, P.Dim).copy(textAlign = TextAlign.Center, lineHeight = 18.sp))
    if (!s.connected && s.device == null && s.found.isNotEmpty()) {
        Deck("BANDS NEARBY", "tap to connect", P.Cyan) {
            s.found.forEach { f ->
                Row(Modifier.fillMaxWidth().clickable { a.connect(f) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        BasicText(f.name, style = txt(16.sp, P.Ink, FontWeight.SemiBold))
                        BasicText(
                            when {
                                f.rssi != 0 && f.heartRate -> "sharing heart rate · ${f.rssi} dBm"
                                f.rssi != 0 -> "Fitbit device · ${f.rssi} dBm"
                                else -> "paired with this phone · not seen yet"
                            },
                            style = txt(11.sp, P.Dim),
                        )
                    }
                    BasicText("CONNECT ›", style = txt(11.sp, P.Cyan, FontWeight.Black, spacing = 1.5.sp))
                }
            }
        }
    }
    val hh = s.hrHistory
    Deck("PULSE", if (hh.isEmpty()) "live over Bluetooth" else "live over Bluetooth · last ${secs(hh.size)}", accent) {
        Scope(hh, s.history?.restingHr, accent, live, s.bpm, Modifier.fillMaxWidth().height(150.dp))
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth()) {
            Stat("LOW", hh.minOrNull()?.toDouble(), ::f0, "bpm", P.Ice, Modifier.weight(1f))
            Stat("AVERAGE", hh.takeIf { it.isNotEmpty() }?.average(), ::f0, "bpm", P.Calm, Modifier.weight(1f), 100)
            Stat("HIGH", hh.maxOrNull()?.toDouble(), ::f0, "bpm", P.Heart, Modifier.weight(1f), 200)
            Stat("READINGS", s.hrPackets.takeIf { it > 0 }?.toDouble(), ::f0, "", P.Dim, Modifier.weight(1f), 300)
        }
    }
    if (s.screenOff != null && s.recording) BasicText(s.screenOff, Modifier.fillMaxWidth().padding(horizontal = 8.dp), style = txt(11.sp, P.Amber).copy(textAlign = TextAlign.Center))
    ZonesDeck(s, a, live)
    RecoveryDeck(s, a)
    val h = s.history
    if (h?.source != null) {
        Deck("TODAY SO FAR", "synced from the band", P.Lime) {
            Row(Modifier.fillMaxWidth()) {
                Stat("STEPS", h.steps?.toDouble(), ::f0, "", P.Lime, Modifier.weight(1f))
                Stat("BURNED", h.totalKcal, ::f0, "kcal", P.Amber, Modifier.weight(1f), 100)
                Stat("SLEPT", h.sleepMin?.toDouble(), ::dur, "", P.Violet, Modifier.weight(1f), 200)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Toggle(if (s.feel) "FEELING IT" else "FEEL IT", "buzz + thump on each beat", s.feel, P.Heart, Modifier.weight(1f)) { a.toggleFeel() }
        Toggle(if (s.recording) "STOP · ${s.rows}" else "RECORD", "heart rate + location log", s.recording, P.Amber, Modifier.weight(1f)) { a.toggleRecord() }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Toggle("SHARE LOG", "send the log files", false, P.Cyan, Modifier.weight(1f)) { a.share() }
        if (s.connected || s.device != null) Toggle("DISCONNECT", "stays off until you connect", false, P.Dim, Modifier.weight(1f)) { a.disconnect() }
        else Toggle(if (s.scanning) "SEARCHING…" else "CONNECT", "find the band now", s.scanning, P.Calm, Modifier.weight(1f)) { a.scan() }
    }
}

// ---------------------------------------------------------------- DAY

@Composable
private fun RingLegend(label: String, value: Double?, goal: Double, fmt: (Double) -> String, unit: String, color: Color, delayMs: Int) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Spacer(Modifier.width(6.dp))
            BasicText(label, style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
        }
        Row(verticalAlignment = Alignment.Bottom) {
            Count(value, fmt, txt(20.sp, P.Ink, FontWeight.Bold, mono = true), delayMs)
            if (value != null) {
                BasicText(
                    (if (unit.isEmpty()) "" else " $unit") + "  ${(value / goal * 100).roundToInt()}%",
                    Modifier.padding(bottom = 3.dp),
                    style = txt(11.sp, color, FontWeight.SemiBold),
                )
            }
        }
    }
}

@Composable
private fun DayPage(s: UiState, a: Actions) {
    val h = s.history
    if (h?.source == null) return NoHistory(s, a)
    Deck("TODAY", "goals: 10,000 steps · 2,500 kcal · 8 km", P.Lime) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LiquidRings(
                listOf(
                    Ring((h.steps ?: 0L) / 10_000f, P.Lime),
                    Ring(((h.totalKcal ?: 0.0) / 2_500.0).toFloat(), P.Amber),
                    Ring(((h.distanceM ?: 0.0) / 8_000.0).toFloat(), P.Cyan),
                ),
                Modifier.size(156.dp),
            )
            Spacer(Modifier.width(18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RingLegend("STEPS", h.steps?.toDouble(), 10_000.0, ::f0, "", P.Lime, 0)
                RingLegend("BURNED", h.totalKcal, 2_500.0, ::f0, "kcal", P.Amber, 120)
                RingLegend("DISTANCE", h.distanceM?.div(1000), 8.0, ::f1, "km", P.Cyan, 240)
            }
        }
    }
    Deck("24 HOURS", "tap, or hold and drag", P.Heart) {
        DayRibbon(h, Modifier.fillMaxWidth().height(190.dp))
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Key(P.Lime, "steps per 10 min")
            Key(P.Heart, "heart rate")
            Key(P.Violet, "sleep")
        }
        val bins = h.stepBins
        if (bins.any { it > 0 }) {
            val peak = bins.indices.maxBy { bins[it] }
            val zone = ZoneId.systemDefault()
            val from = h.readAt.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().plusSeconds(peak * BandHistory.BIN_MIN * 60L)
            Spacer(Modifier.height(6.dp))
            BasicText(
                "busiest 10 min: ${f0(bins[peak].toDouble())} steps from ${DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(zone).format(from)}",
                style = txt(11.sp, P.Dim),
            )
        }
    }
    Deck("MOVEMENT", "today", P.Amber) {
        Row(Modifier.fillMaxWidth()) {
            Stat("ACTIVE", h.activeKcal, ::f0, "kcal", P.Amber, Modifier.weight(1f))
            Stat("EXERCISE", h.exerciseMin?.toDouble(), ::f0, "min", P.Amber, Modifier.weight(1f), 100)
            Stat("PEAK PACE", h.cadencePeak?.toDouble(), ::f0, "steps/min", P.Lime, Modifier.weight(1f), 200)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth()) {
            Stat("FLOORS", h.floors, ::f0, "", P.Cyan, Modifier.weight(1f), 300)
            Stat("CLIMBED", h.elevationM, ::f0, "m", P.Cyan, Modifier.weight(1f), 400)
            StatText("HEART", if (h.hrLow != null && h.hrHigh != null) "${h.hrLow}-${h.hrHigh}" else null, "bpm", P.Heart, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        BasicText(synced(h), style = txt(11.sp, P.Dim))
    }
}

// ---------------------------------------------------------------- SLEEP

@Composable
private fun SleepPage(s: UiState, a: Actions) {
    val h = s.history
    if (h?.source == null) return NoHistory(s, a)
    val start = h.sleepStart
    val end = h.sleepEnd
    val asleep = h.sleepMin
    if (asleep == null || start == null || end == null) {
        Deck("SLEEP", null, P.Violet) { BasicText("No sleep from the band in the last 48 hours yet.", style = txt(13.sp, P.Dim)) }
        return
    }
    val hm = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
    val parts = listOf(
        Triple("DEEP", P.Deep, h.deepMin), Triple("LIGHT", P.Violet, h.lightMin), Triple("REM", P.Cyan, h.remMin), Triple("AWAKE", P.Heart, h.awakeMin),
    ).filter { (it.third ?: 0) > 0 }
    val total = parts.sumOf { it.third ?: 0 }.coerceAtLeast(1)
    Deck("LAST NIGHT", "${hm.format(start)} → ${hm.format(end)}", P.Violet) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                StageDonut(
                    if (parts.isEmpty()) listOf(P.Violet to asleep.toFloat()) else parts.map { it.second to (it.third ?: 0).toFloat() },
                    Modifier.fillMaxSize(),
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Count(asleep.toDouble(), ::dur, txt(22.sp, P.Ink, FontWeight.Black, mono = true))
                    BasicText("ASLEEP", style = txt(9.sp, P.Dim, FontWeight.Bold, spacing = 2.sp))
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (parts.isEmpty()) BasicText("Google Health shared this night without stages.", style = txt(12.sp, P.Dim))
                parts.forEachIndexed { i, (name, col, min) ->
                    val m = min ?: 0
                    Row(verticalAlignment = Alignment.Bottom) {
                        BasicText(name, Modifier.width(52.dp), style = txt(10.sp, col, FontWeight.Black, spacing = 1.sp))
                        BasicText(dur(m.toDouble()), Modifier.weight(1f), style = txt(13.sp, P.Ink, FontWeight.Bold, mono = true))
                        BasicText("${m * 100 / total}%", style = txt(11.sp, P.Dim, mono = true))
                    }
                    Meter(m.toFloat() / total, col, Modifier.fillMaxWidth().height(5.dp), 150 + i * 120)
                }
            }
        }
    }
    if (h.stages.isNotEmpty()) {
        Deck("STAGES", "tap, or hold and drag", P.Cyan) {
            Hypnogram(h.stages, start, end, Modifier.fillMaxWidth().height(170.dp))
        }
    }
    Deck("NIGHT VITALS", "from the band", P.Pink) {
        Row(Modifier.fillMaxWidth()) {
            Stat("RESTING HR", h.restingHr?.toDouble(), ::f0, "bpm", P.Heart, Modifier.weight(1f))
            Stat("HRV", h.hrvMs, ::f0, "ms", P.Calm, Modifier.weight(1f), 100)
            Stat("BREATHING", h.breathing, ::f1, "/min", P.Ice, Modifier.weight(1f), 200)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth()) {
            Stat("SpO2", h.spo2, ::f1, "%", P.Cyan, Modifier.weight(1f), 300)
            StatText("SKIN TEMP", h.skinTempDeltaC?.let { String.format(Locale.US, "%+.1f", it) }, "°C", P.Amber, Modifier.weight(1f))
            Stat("IN BED", Duration.between(start, end).toMinutes().toDouble(), ::dur, "", P.Violet, Modifier.weight(1f), 400)
        }
        if (h.skinTempDeltaC != null) {
            Spacer(Modifier.height(8.dp))
            BasicText("skin temperature: last night against your usual", style = txt(11.sp, P.Dim))
        }
    }
}

// ---------------------------------------------------------------- TRENDS

private fun trendColor(k: Kind) = when (k) {
    Kind.STEPS -> P.Lime; Kind.SLEEP -> P.Violet; Kind.RESTING_HR -> P.Heart; Kind.HRV -> P.Calm; Kind.SPO2 -> P.Cyan
    Kind.BREATHING -> P.Ice; Kind.SKIN_TEMP -> P.Amber; Kind.TOTAL_KCAL -> P.Amber; Kind.DISTANCE -> P.Cyan; Kind.VO2MAX -> P.Pink
    else -> P.Dim
}

private fun trendName(k: Kind) = when (k) {
    Kind.RESTING_HR -> "RESTING HR"; Kind.HRV -> "HRV"; Kind.SPO2 -> "SpO2"; Kind.SKIN_TEMP -> "SKIN TEMP"; Kind.TOTAL_KCAL -> "CALORIES"
    Kind.VO2MAX -> "VO2 MAX"; else -> k.label.uppercase()
}

private fun trendText(k: Kind, v: Double) = when (k) {
    Kind.STEPS -> f0(v); Kind.SLEEP -> dur(v); Kind.RESTING_HR -> "${v.roundToInt()} bpm"; Kind.HRV -> "${v.roundToInt()} ms"
    Kind.SPO2 -> "${f1(v)}%"; Kind.BREATHING -> "${f1(v)}/min"; Kind.SKIN_TEMP -> String.format(Locale.US, "%+.1f°C", v)
    Kind.TOTAL_KCAL -> "${f0(v)} kcal"; Kind.DISTANCE -> "${f1(v / 1000)} km"; Kind.WEIGHT -> "${f1(v)} kg"; else -> f1(v)
}

private val runningTotals = setOf(Kind.STEPS, Kind.TOTAL_KCAL, Kind.DISTANCE)

@Composable
private fun TrendTile(k: Kind, pts: List<DayPoint>, la: Pair<DayPoint, Double?>, first: LocalDate, today: LocalDate, modifier: Modifier) {
    val color = trendColor(k)
    val (last, avg) = la
    Column(modifier.glass(20.dp).padding(14.dp)) {
        BasicText(trendName(k), style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
        Spacer(Modifier.height(2.dp))
        BasicText(trendText(k, last.value), style = txt(18.sp, P.Ink, FontWeight.Bold, mono = true), maxLines = 1)
        val sub = when {
            avg == null -> "first day" to P.Dim
            k in runningTotals && last.date == today -> "so far  ·  avg ${trendText(k, avg)}" to P.Dim
            k == Kind.SKIN_TEMP || avg == 0.0 -> "avg ${trendText(k, avg)}" to P.Dim
            else -> {
                val pct = ((last.value - avg) / abs(avg) * 100).roundToInt()
                (if (pct >= 0) "▲ $pct% vs avg" else "▼ ${-pct}% vs avg") to (if (pct >= 0) color else P.Dim)
            }
        }
        BasicText(sub.first, style = txt(10.sp, sub.second, FontWeight.SemiBold), maxLines = 1)
        Spacer(Modifier.height(8.dp))
        AreaSpark(pts, first, avg, color, Modifier.fillMaxWidth().height(50.dp))
    }
}

@Composable
private fun TrendsPage(s: UiState, a: Actions) {
    val h = s.history
    if (h?.source == null) return NoHistory(s, a)
    val rows = BandHistory.TREND_KINDS.mapNotNull { k -> h.trends[k]?.let { pts -> BandHistory.latestAndAverage(pts)?.let { Triple(k, pts, it) } } }
    if (rows.isEmpty()) {
        Deck("30 DAYS", null, P.Pink) {
            BasicText(h.slowError?.let { "Could not read the last 30 days: $it" } ?: "Reading the last 30 days from Health Connect…", style = txt(13.sp, P.Dim))
        }
        return
    }
    val radar = listOf(Kind.SLEEP to "SLEEP", Kind.HRV to "HRV", Kind.RESTING_HR to "RESTING", Kind.SPO2 to "SpO2", Kind.BREATHING to "BREATH", Kind.VO2MAX to "VO2")
    val axes = radar.mapNotNull { (k, n) ->
        val la = rows.firstOrNull { it.first == k }?.third ?: return@mapNotNull null
        val avg = la.second?.takeIf { it > 0 } ?: return@mapNotNull null
        n to (la.first.value / avg).toFloat()
    }
    if (axes.size >= 3) {
        Deck("VS YOUR USUAL", "newest day against the days before", P.Pink) {
            Radar(axes, P.Pink, Modifier.fillMaxWidth().aspectRatio(1.08f))
            BasicText("dashed ring = your own average  ·  outward = higher than usual", style = txt(11.sp, P.Dim))
        }
    }
    val today = h.readAt.atZone(ZoneId.systemDefault()).toLocalDate()
    val first = today.minusDays(29)
    rows.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            pair.forEach { (k, pts, la) -> TrendTile(k, pts, la, first, today, Modifier.weight(1f)) }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    if (h.workouts.isNotEmpty()) {
        val d = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.US).withZone(ZoneId.systemDefault())
        Deck("WORKOUTS", "last 7 days", P.Amber) {
            h.workouts.forEachIndexed { i, w ->
                if (i > 0) Spacer(Modifier.height(14.dp))
                val trail = s.workoutTracks[w.start.toEpochMilli()]
                Row(verticalAlignment = Alignment.Bottom) {
                    BasicText((w.title ?: w.type).replaceFirstChar { it.uppercase() }, Modifier.weight(1f), style = txt(15.sp, P.Ink, FontWeight.Bold))
                    BasicText(dur(Duration.between(w.start, w.end).toMinutes().toDouble()), style = txt(12.sp, P.Amber, FontWeight.Bold, mono = true))
                }
                BasicText(
                    (listOf(d.format(w.start)) + listOfNotNull(
                        w.steps?.takeIf { it > 0 }?.let { "${f0(it.toDouble())} steps" },
                        w.distanceM?.takeIf { it > 0 }?.let { "${f1(it / 1000)} km" },
                        w.kcal?.takeIf { it > 0 }?.let { "${f0(it)} kcal" },
                        if (w.route) "GPS route" else null,
                    )).joinToString("  ·  "),
                    style = txt(11.sp, P.Dim),
                )
                if (trail != null) {
                    // 3.0 D10: the phone's track for the same minutes (read only; nothing is written to Health Connect)
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MiniTrail(trail, s.zones, Modifier.size(96.dp, 72.dp).glass(12.dp))
                        Spacer(Modifier.width(12.dp))
                        val st = TrackMath.stats(trail)
                        Column {
                            BasicText("PHONE TRACK", style = txt(10.sp, P.Cyan, FontWeight.Black, spacing = 1.5.sp))
                            BasicText(String.format(Locale.US, "%.2f km · climb %d m", st.distanceM / 1000, st.climbM.roundToInt()), style = txt(12.sp, P.Ink, FontWeight.SemiBold, mono = true))
                            BasicText("recorded by Air Live in these minutes", style = txt(10.sp, P.Dim))
                        }
                    }
                }
                listOfNotNull(w.avgHr?.let { "avg $it" to (it to P.Heart) }, w.maxHr?.let { "max $it" to (it to P.Amber) }).forEachIndexed { j, (lbl, v) ->
                    Spacer(Modifier.height(5.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BasicText(lbl, Modifier.width(62.dp), style = txt(10.sp, v.second, FontWeight.Bold, mono = true))
                        Meter(v.first / 200f, v.second, Modifier.weight(1f).height(6.dp), 200 + i * 150 + j * 80)
                    }
                }
            }
        }
    }
}

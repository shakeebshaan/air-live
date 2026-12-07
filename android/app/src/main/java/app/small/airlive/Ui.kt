package app.small.airlive

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.max

/** rssi 0 = not seen in this scan (listed from the phone's paired or connected devices). */
data class Found(val name: String, val address: String, val rssi: Int, val heartRate: Boolean, val paired: Boolean = false)

data class UiState(
    val status: String = "Finding your Air. Keep Share heart rate on in Google Health > Fitbit Air.",
    val scanning: Boolean = false,
    val found: List<Found> = emptyList(),
    val device: String? = null,
    val connected: Boolean = false,
    val bpm: Int? = null,
    val contact: Boolean? = null,
    val energyKj: Int? = null,
    val rrMs: Int? = null,
    val hrHistory: List<Int> = emptyList(),
    val hrPackets: Int = 0,
    val hrStaleS: Int = 0,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyM: Float? = null,
    val speedMps: Float? = null,
    val fixAgeS: Int? = null,
    val locationSource: String? = null,
    val band: List<BandService> = emptyList(),
    val batteryPct: Int? = null,
    val rsc: Gatt.Rsc? = null,
    val hc: HcState = HcState.UNKNOWN,
    val history: BandDay? = null,
    val hcError: String? = null,
    val recording: Boolean = false,
    val rows: Int = 0,
    val logName: String? = null,
    /** 2.0: buzz and thump on each beat. */
    val feel: Boolean = false,
    // 3.0 "Motion + Map": kept in the app's private storage only, never uploaded
    val altM: Double? = null,
    /** A1: the wearer's age and a typed resting heart rate (used when the band has none); asked once. */
    val age: Int? = null,
    val restTyped: Int? = null,
    val zonesAsked: Boolean = false,
    /** A1: seconds in each zone (0 = below zone 1) since [sessionFrom] (the last Record, or since the app started). */
    val zoneSecs: List<Int> = List(6) { 0 },
    val sessionFrom: Long? = null,
    /** A2: a recovery test running now, and the results kept on the phone. */
    val recov: RecoveryView? = null,
    val recoveries: List<RecoveryResult> = emptyList(),
    /** D1-D4: the track on the MAP page (live while recording, else a saved one) and its numbers. */
    val track: List<Pt> = emptyList(),
    val trackStats: TrackStats? = null,
    val trackStart: Long? = null,
    val recordS: Long = 0,
    val sessions: List<SessionMeta> = emptyList(),
    val shownSession: Long? = null,
    /** D10: the phone's track for each band workout (key: the workout's start, epoch ms). */
    val workoutTracks: Map<Long, List<Pt>> = emptyMap(),
    val noMap: Boolean = false,
    /** H1: why recording with the screen off is not available (null = it is). */
    val screenOff: String? = null,
    /** C1-C4: the phone's motion, steps and what the wearer is doing. */
    val motionHz: Int? = null,
    val hasGyro: Boolean = true,
    val spm: Int? = null,
    val spmHistory: List<Int> = emptyList(),
    val phoneGap: PhoneGap? = null,
    val stepsAllowed: Boolean = true,
    val hasStepSensor: Boolean = true,
    val marks: List<DoingMark> = emptyList(),
    val doingSrc: Char? = null,
    val doingNote: String? = null,
) {
    /** A1: zones once the wearer's age and a resting heart rate (the band's, else typed) are known. */
    val zones: Zones? get() = Zones.of(age, history?.restingHr ?: restTyped)
    val doing: Doing? get() = marks.lastOrNull()?.what
}

/** A2: a recovery test in progress: seconds since the effort ended, the peak, how far it has fallen now and at 60 s. */
data class RecoveryView(val secs: Int, val peak: Int, val dropNow: Int?, val drop60: Int?, val auto: Boolean)

interface Actions {
    fun scan()
    fun connect(f: Found)
    fun disconnect()
    fun toggleRecord()
    fun share()
    fun openMap()
    fun allowHistory()
    fun refreshHistory()
    fun toggleFeel() {}
    // 3.0
    fun setZones(age: Int?, rest: Int?) {}
    fun recoveryTest() {}
    fun pickSession(start: Long?) {}
    fun toggleMap() {}
    fun allowMotion() {}
    fun onPage(page: Int) {}
}

enum class HcState { UNKNOWN, MISSING, UPDATE, ASK, READING, READY, ERROR }

private val Bg = Color(0xFF07090D)
private val Card = Color(0xFF10141B)
private val Line = Color(0xFF1E2530)
private val Ink = Color(0xFFE9EEF5)
private val Dim = Color(0xFF7D8896)
private val Heart = Color(0xFFFF4D5E)
private val Geo = Color(0xFF3DDCFF)
private val Move = Color(0xFFB6F35C)
private val Night = Color(0xFFA98BFF)
private val Temp = Color(0xFFFFB547)
private val Calm = Color(0xFF4FE3B0)
private val Pink = Color(0xFFFF8AD8)

private fun style(size: TextUnit, color: Color = Ink, weight: FontWeight = FontWeight.Normal, mono: Boolean = false) =
    TextStyle(color = color, fontSize = size, fontWeight = weight, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)

@Composable
fun LiveScreen(s: UiState, a: Actions) {
    Column(
        Modifier.fillMaxSize().background(Bg).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText("AIR LIVE", style = style(13.sp, Dim, FontWeight.Bold).copy(letterSpacing = 4.sp))
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(8.dp).background(if (s.connected) Move else if (s.scanning) Geo else Line, CircleShape))
            Spacer(Modifier.width(6.dp))
            BasicText(s.device ?: "no band", style = style(13.sp, Dim))
        }
        HeartPanel(s)
        BasicText(s.status, style = style(14.sp, Dim))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (s.connected || s.device != null) Pill("Disconnect", Line, Modifier.weight(1f)) { a.disconnect() }
            else Pill(if (s.scanning) "Scanning…" else "Scan", Heart, Modifier.weight(1f)) { a.scan() }
            Pill(if (s.recording) "Stop · ${s.rows}" else "Record", if (s.recording) Heart else Line, Modifier.weight(1f)) { a.toggleRecord() }
            Pill("Share log", Line, Modifier.weight(1f)) { a.share() }
        }
        if (!s.connected && s.found.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().background(Card, RoundedCornerShape(18.dp)).padding(6.dp)) {
                s.found.forEach { f ->
                    Row(
                        Modifier.fillMaxWidth().clickable { a.connect(f) }.padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            BasicText(f.name, style = style(17.sp, Ink, FontWeight.SemiBold))
                            BasicText(
                                when {
                                    f.rssi != 0 && f.heartRate -> "sharing heart rate · signal ${f.rssi} dBm"
                                    f.rssi != 0 -> "Fitbit device · signal ${f.rssi} dBm"
                                    else -> "paired with this phone · not seen in the scan yet"
                                },
                                style = style(12.sp, Dim),
                            )
                        }
                        BasicText("Connect ›", style = style(14.sp, Heart, FontWeight.SemiBold))
                    }
                }
            }
        }
        DataPage(s, a)
    }
}

/** 2.0: the DATA page: every 1.x card, number and note, unchanged. */
@Composable
fun DataPage(s: UiState, a: Actions) {
    MovementCard(s, a)
    MotionCard(s, a)
    BodyCard(s, a)
    SensorsCard(s, a)
    TrendsCard(s, a)
    MoreCard(s, a)
    BandCard(s)
    LocationCard(s, a)
    BasicText(
        "Everything above the location card comes from your Fitbit Air. Heart rate arrives live over Bluetooth; " +
            "steps, sleep, SpO2, skin temperature, workouts and the rest arrive each time Google Health syncs the band into Health Connect on " +
            "this phone. Weight, water and food on the More card are what you log in Google Health, not the band. " +
            "The band has no GPS, so location is the phone's. Nothing leaves the phone unless you tap Share log.",
        style = style(12.sp, Dim).copy(lineHeight = 17.sp),
    )
}

/** 2.0: what the new pages show while band history is not readable yet, with the one tap that fixes it. */
@Composable
internal fun HistoryHint(s: UiState, a: Actions) = HistoryState(s, a, "steps, sleep, heart history and more", button = true)

@Composable
private fun HeartPanel(s: UiState) {
    Column(
        Modifier.fillMaxWidth().background(Card, RoundedCornerShape(24.dp)).border(1.dp, Line, RoundedCornerShape(24.dp)).padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val bpm = s.bpm
            val pulse = if (bpm != null && bpm in 25..240 && s.hrStaleS < 5) {
                key(bpm / 4) {
                    val period = 60_000 / bpm
                    rememberInfiniteTransition(label = "beat").animateFloat(
                        initialValue = 1f, targetValue = 1f,
                        animationSpec = infiniteRepeatable(
                            keyframes {
                                durationMillis = period
                                1.22f at (period * 0.12f).toInt() using LinearEasing
                                0.96f at (period * 0.30f).toInt() using LinearEasing
                                1.08f at (period * 0.42f).toInt() using LinearEasing
                                1f at (period * 0.65f).toInt() using LinearEasing
                            },
                            RepeatMode.Restart,
                        ),
                        label = "scale",
                    ).value
                }
            } else 1f
            HeartIcon(if (bpm != null && s.hrStaleS < 5) Heart else Line, Modifier.size(54.dp).scale(pulse))
            Spacer(Modifier.width(16.dp))
            BasicText(bpm?.toString() ?: "--", style = style(88.sp, Ink, FontWeight.Black))
            Spacer(Modifier.width(8.dp))
            Column {
                BasicText("bpm", style = style(18.sp, Dim, FontWeight.SemiBold))
                if (s.hrStaleS >= 5 && bpm != null) BasicText("${s.hrStaleS}s old", style = style(12.sp, Heart))
            }
        }
        Spacer(Modifier.height(4.dp))
        val bits = buildList {
            s.rrMs?.let { add("beat gap $it ms") }
            s.energyKj?.let { add("$it kJ") }
            when (s.contact) { true -> add("on skin"); false -> add("not on skin"); null -> {} }
            if (s.hrPackets > 0) add("${s.hrPackets} readings")
        }
        BasicText(if (bits.isEmpty()) "waiting for the band" else bits.joinToString("  ·  "), style = style(13.sp, Dim))
        Spacer(Modifier.height(14.dp))
        Spark(s.hrHistory, Modifier.fillMaxWidth().height(84.dp))
        if (s.hrHistory.size > 1) {
            Row {
                BasicText("last ${s.hrHistory.size}s", style = style(11.sp, Dim))
                Spacer(Modifier.weight(1f))
                BasicText("low ${s.hrHistory.min()}  ·  high ${s.hrHistory.max()}", style = style(11.sp, Dim))
            }
        }
    }
}

@Composable
private fun HeartIcon(color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(0.5f * w, 0.92f * h)
            cubicTo(0.1f * w, 0.64f * h, 0f, 0.44f * h, 0f, 0.29f * h)
            cubicTo(0f, 0.12f * h, 0.13f * w, 0.03f * h, 0.28f * w, 0.03f * h)
            cubicTo(0.38f * w, 0.03f * h, 0.46f * w, 0.09f * h, 0.5f * w, 0.18f * h)
            cubicTo(0.54f * w, 0.09f * h, 0.62f * w, 0.03f * h, 0.72f * w, 0.03f * h)
            cubicTo(0.87f * w, 0.03f * h, w, 0.12f * h, w, 0.29f * h)
            cubicTo(w, 0.44f * h, 0.9f * w, 0.64f * h, 0.5f * w, 0.92f * h)
            close()
        }
        drawPath(p, color)
    }
}

@Composable
private fun Spark(values: List<Int>, modifier: Modifier) {
    Canvas(modifier) {
        for (i in 1..3) drawLine(Line, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4), 1f)
        if (values.size < 2) return@Canvas
        val lo = values.min() - 4
        val hi = values.max() + 4
        val span = max(1, hi - lo).toFloat()
        val step = size.width / (max(values.size, 60) - 1)
        val x0 = size.width - step * (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = x0 + i * step
            val y = size.height - (v - lo) / span * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Brush.horizontalGradient(listOf(Heart.copy(alpha = 0.25f), Heart)), style = Stroke(5f, cap = StrokeCap.Round))
    }
}

@Composable
private fun LocationCard(s: UiState, a: Actions) {
    Panel("LOCATION", "phone ${s.locationSource ?: "GPS"} · the band has none", Geo) {
        if (s.lat == null || s.lon == null) {
            BasicText("waiting for a fix (allow location, step outside for GPS)", style = style(14.sp, Dim))
        } else {
            BasicText(String.format(Locale.US, "%.5f, %.5f", s.lat, s.lon), style = style(24.sp, Ink, FontWeight.Bold, mono = true))
            Spacer(Modifier.height(6.dp))
            val parts = buildList {
                s.accuracyM?.let { add("± ${it.toInt()} m") }
                s.speedMps?.let { add(String.format(Locale.US, "%.1f km/h", it * 3.6f)) }
                s.fixAgeS?.let { add(if (it <= 1) "now" else "${it}s ago") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(parts.joinToString("  ·  "), style = style(13.sp, Dim))
                Spacer(Modifier.weight(1f))
                BasicText("Open in Maps ›", Modifier.clickable { a.openMap() }.padding(4.dp), style = style(14.sp, Geo, FontWeight.SemiBold))
            }
        }
    }
}

private fun ago(t: Instant?, now: Instant): String {
    if (t == null) return "-"
    val m = Duration.between(t, now).toMinutes()
    return when {
        m < 1 -> "just now"
        m < 60 -> "$m min ago"
        m < 48 * 60 -> "${m / 60} h ${m % 60} min ago"
        else -> "${m / 1440} days ago"
    }
}

private fun n0(v: Number) = String.format(Locale.US, "%,d", v.toLong())
private fun n1(v: Double) = String.format(Locale.US, "%.1f", v)

/** Movement from the band: live cadence if the band shares it, otherwise what Google Health synced. Never the phone. */
@Composable
private fun MovementCard(s: UiState, a: Actions) {
    val h = s.history
    Panel("MOVEMENT", "from the band", Move) {
        val r = s.rsc
        if (r != null) {
            Row(verticalAlignment = Alignment.Bottom) {
                BasicText("${r.cadenceSpm}", style = style(34.sp, Ink, FontWeight.Bold, mono = true))
                Spacer(Modifier.width(6.dp))
                BasicText("steps/min live", Modifier.padding(bottom = 6.dp), style = style(14.sp, Dim))
                Spacer(Modifier.weight(1f))
                BasicText(if (r.running) "running" else "walking", Modifier.padding(bottom = 6.dp), style = style(15.sp, Move, FontWeight.SemiBold))
            }
            Spacer(Modifier.height(10.dp))
        }
        if (h?.source == null) {
            HistoryState(s, a, "steps, distance and calories", button = true)
            return@Panel
        }
        if (h.steps == null && h.distanceM == null && h.activeKcal == null && h.totalKcal == null && h.exerciseMin == null) {
            BasicText("Google Health has not put any steps, distance or calories from today into Health Connect yet.", style = style(14.sp, Dim))
            return@Panel
        }
        Tiles(
            listOf(
                Triple("steps today", h.steps?.let { n0(it) }, ""),
                Triple("distance", h.distanceM?.let { n1(it / 1000) }, "km"),
                Triple("active", h.activeKcal?.let { n0(it) }, "kcal"),
                Triple("burned", h.totalKcal?.let { n0(it) }, "kcal"),
                Triple("exercise", h.exerciseMin?.let { "$it" }, "min"),
                Triple("floors", h.floors?.let { n0(it) }, ""),
            ),
            Move,
        )
        Spacer(Modifier.height(10.dp))
        SyncLine(h)
    }
}

/** Heart, sleep and breathing history from the band (via Google Health and Health Connect). */
@Composable
private fun BodyCard(s: UiState, a: Actions) {
    val h = s.history
    Panel("BODY", "from the band, synced by Google Health", Night) {
        if (h?.source == null) {
            HistoryState(s, a, "sleep, SpO2, HRV and resting heart rate", button = false)
            return@Panel
        }
        val t = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
        Tiles(
            listOf(
                Triple("sleep", h.sleepMin?.let { "${it / 60}h ${it % 60}m" }, ""),
                Triple("resting HR", h.restingHr?.let { "$it" }, "bpm"),
                Triple("HRV", h.hrvMs?.let { "${it.toInt()}" }, "ms"),
                Triple("SpO2", h.spo2?.let { n1(it) }, "%"),
                Triple("breathing", h.breathing?.let { n1(it) }, "/min"),
                Triple("HR today, bpm", if (h.hrLow != null && h.hrHigh != null) "${h.hrLow}-${h.hrHigh}" else null, ""),
            ),
            Night,
        )
        Spacer(Modifier.height(10.dp))
        val notes = buildList {
            h.sleepEnd?.let { add("woke ${t.format(it)}") }
            if (h.hrCount > 0) add("${n0(h.hrCount)} heart readings today")
        }
        if (notes.isNotEmpty()) BasicText(notes.joinToString("  ·  "), style = style(12.sp, Dim))
        val body = h.notAllowed - Kind.SENSORS - Kind.MORE.toSet() - Kind.EXERCISE
        if (body.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            BasicText(
                "Not allowed yet: " + body.map { it.label }.distinct().joinToString(", ") + "  ·  Allow ›",
                Modifier.clickable { a.allowHistory() },
                style = style(12.sp, Night, FontWeight.SemiBold),
            )
        }
    }
}

/**
 * The band's other sensors (1.3): everything else Health Connect can carry from it.
 * "-" = Google Health has not shared that type; the lines below say which, and what stays out of reach.
 */
@Composable
private fun SensorsCard(s: UiState, a: Actions) {
    val h = s.history
    Panel("SENSORS", "the rest of the band, synced by Google Health", Temp) {
        if (h?.source == null) {
            HistoryState(s, a, "skin temperature, VO2 max and sleep stages", button = false)
            return@Panel
        }
        Tiles(
            listOf(
                Triple("skin temp", h.skinTempDeltaC?.let { String.format(Locale.US, "%+.1f", it) }, "°C"),
                Triple("VO2 max", h.vo2max?.let { n1(it) }, ""),
                Triple("peak cadence", h.cadencePeak?.let { "$it" }, "/min"),
                Triple("deep sleep", hm(h.deepMin), ""),
                Triple("REM sleep", hm(h.remMin), ""),
                Triple("light sleep", hm(h.lightMin), ""),
                Triple("awake", hm(h.awakeMin), ""),
                Triple("climbed", h.elevationM?.let { n0(it) }, "m"),
            ),
            Temp,
        )
        Spacer(Modifier.height(10.dp))
        val missing = buildList {
            if (h.skinTempDeltaC == null && Kind.SKIN_TEMP !in h.notAllowed && Kind.SKIN_TEMP !in h.unsupported) add("skin temperature")
            if (h.vo2max == null && Kind.VO2MAX !in h.notAllowed) add("VO2 max")
            if (h.cadencePeak == null && Kind.CADENCE !in h.notAllowed) add("cadence")
            if (h.sleepMin != null && h.deepMin == null && h.remMin == null && h.lightMin == null) add("sleep stages")
            if (h.elevationM == null && Kind.ELEVATION !in h.notAllowed) add("climb")
        }
        val notes = buildList {
            if (h.skinTempDeltaC != null) add("skin temp: last night, against your usual")
            if (h.vo2max != null) add("VO2 max in ml/kg/min")
            if (missing.isNotEmpty()) add("not shared by Google Health yet: ${missing.joinToString()}")
            if (Kind.SKIN_TEMP in h.unsupported) add("skin temperature needs a newer Health Connect on this phone")
        }
        if (notes.isNotEmpty()) BasicText(notes.joinToString("  ·  "), style = style(12.sp, Dim).copy(lineHeight = 17.sp))
        val ask = h.notAllowed.intersect(Kind.SENSORS)
        if (ask.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            BasicText(
                "Not allowed yet: " + ask.map { it.label }.distinct().joinToString(", ") + "  ·  Allow ›",
                Modifier.clickable { a.allowHistory() },
                style = style(12.sp, Temp, FontWeight.SemiBold),
            )
        }
    }
}

private val Deep = Color(0xFF6C4BFF)
private val stageLane = mapOf(Kind.AWAKE to 0, Kind.REM to 1, Kind.LIGHT to 2, Kind.DEEP to 3)
private val stageColor = mapOf(Kind.AWAKE to Heart, Kind.REM to Geo, Kind.LIGHT to Night, Kind.DEEP to Deep)

private fun every(sec: Long) = when {
    sec < 60 -> "$sec s"
    sec < 3600 -> "${sec / 60} min"
    else -> "${sec / 3600} h"
}

/**
 * 1.4: what the band's accelerometer reports, at the finest detail
 * the phone gets: today's steps in 10-minute blocks, last night's stages over time, and how often each sensor reports.
 * Raw x/y/z never leaves the band (not over Bluetooth, not into Health Connect, not in Google's Health API).
 */
@Composable
private fun MotionCard(s: UiState, a: Actions) {
    val h = s.history
    Panel("MOTION", "what the band's accelerometer reports", Move) {
        if (h?.source == null) {
            HistoryState(s, a, "steps through the day and sleep stages", button = false)
            return@Panel
        }
        val t = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
        BasicText("steps today, every ${BandHistory.BIN_MIN} min", style = style(11.sp, Dim))
        Spacer(Modifier.height(6.dp))
        val bins = h.stepBins
        if (bins.none { it > 0 }) {
            BasicText("no band steps today yet", style = style(13.sp, Line))
        } else {
            val slots = max(24 * 60 / BandHistory.BIN_MIN, bins.size)
            val top = bins.max().toFloat()
            Canvas(Modifier.fillMaxWidth().height(72.dp)) {
                for (i in 1..3) drawLine(Line, Offset(size.width * i / 4, 0f), Offset(size.width * i / 4, size.height), 1f)
                val w = size.width / slots
                bins.forEachIndexed { i, v ->
                    if (v > 0) {
                        val bh = max(2f, v / top * size.height)
                        drawRect(Move, Offset(i * w, size.height - bh), androidx.compose.ui.geometry.Size(max(1f, w * 0.8f), bh))
                    }
                }
            }
            Row {
                listOf("00", "06", "12", "18", "24").forEachIndexed { i, l ->
                    if (i > 0) Spacer(Modifier.weight(1f))
                    BasicText(l, style = style(10.sp, Dim, mono = true))
                }
            }
            val peak = bins.indices.maxBy { bins[it] }
            val from = h.readAt.atZone(ZoneId.systemDefault()).toLocalDate().atStartOfDay(ZoneId.systemDefault()).toInstant()
                .plusSeconds(peak * BandHistory.BIN_MIN * 60L)
            Spacer(Modifier.height(4.dp))
            BasicText(
                "busiest ${BandHistory.BIN_MIN} min: ${n0(bins[peak])} steps from ${t.format(from)}  ·  moving in ${bins.count { it > 0 }} of ${bins.size} blocks",
                style = style(12.sp, Dim),
            )
        }
        Spacer(Modifier.height(14.dp))
        BasicText("last night, stage by stage", style = style(11.sp, Dim))
        Spacer(Modifier.height(6.dp))
        val start = h.sleepStart
        val end = h.sleepEnd
        if (h.stages.isEmpty() || start == null || end == null || !end.isAfter(start)) {
            BasicText(if (h.sleepMin == null) "no sleep from the band yet" else "Google Health shared the night without stages", style = style(13.sp, Line))
        } else {
            val span = Duration.between(start, end).seconds.toFloat()
            Canvas(Modifier.fillMaxWidth().height(64.dp)) {
                val lane = size.height / 4
                for (i in 1..3) drawLine(Line, Offset(0f, lane * i), Offset(size.width, lane * i), 1f)
                h.stages.forEach { st ->
                    val l = stageLane[st.kind] ?: return@forEach
                    val x0 = Duration.between(start, st.start).seconds / span * size.width
                    val x1 = Duration.between(start, st.end).seconds / span * size.width
                    drawRect(stageColor.getValue(st.kind), Offset(x0, lane * l + 2f), androidx.compose.ui.geometry.Size(max(1f, x1 - x0), lane - 4f))
                }
            }
            Row {
                BasicText(t.format(start), style = style(10.sp, Dim, mono = true))
                Spacer(Modifier.weight(1f))
                listOf(Kind.AWAKE to "awake", Kind.REM to "REM", Kind.LIGHT to "light", Kind.DEEP to "deep").forEach { (k, l) ->
                    BasicText(l, Modifier.padding(horizontal = 5.dp), style = style(10.sp, stageColor.getValue(k), FontWeight.SemiBold))
                }
                Spacer(Modifier.weight(1f))
                BasicText(t.format(end), style = style(10.sp, Dim, mono = true))
            }
        }
        Spacer(Modifier.height(14.dp))
        val names = mapOf(
            Kind.STEPS to "steps in %s blocks", Kind.CADENCE to "cadence every %s", Kind.HEART_RATE to "heart rate every %s",
            Kind.DISTANCE to "distance in %s blocks", Kind.TOTAL_KCAL to "calories in %s blocks", Kind.SPO2 to "SpO2 every %s",
        )
        val detail = BandHistory.GRAIN_KINDS.mapNotNull { k -> h.grainS[k]?.let { names.getValue(k).format(every(it)) } }
        if (detail.isNotEmpty()) {
            BasicText("finest detail on this phone: " + detail.joinToString("  ·  "), style = style(12.sp, Ink).copy(lineHeight = 17.sp))
            Spacer(Modifier.height(6.dp))
        }
        BasicText(
            "The band turns its raw accelerometer (x/y/z many times a second) and light and temperature sensors into these numbers " +
                "itself. The raw readings never leave it: not over Bluetooth, not into Health Connect, not through Google's Health API. " +
                "Only heart rate is live.",
            style = style(12.sp, Dim).copy(lineHeight = 17.sp),
        )
    }
}

private fun hm(m: Number?) = m?.toInt()?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" }

/** 1.5: one day's value on the 30-day card, with its unit. */
private fun trendValue(k: Kind, v: Double): String = when (k) {
    Kind.STEPS -> n0(v)
    Kind.SLEEP -> hm(v)!!
    Kind.RESTING_HR -> "${v.toInt()} bpm"
    Kind.HRV -> "${v.toInt()} ms"
    Kind.SPO2 -> "${n1(v)}%"
    Kind.BREATHING -> "${n1(v)}/min"
    Kind.SKIN_TEMP -> String.format(Locale.US, "%+.1f°C", v)
    Kind.TOTAL_KCAL -> "${n0(v)} kcal"
    Kind.DISTANCE -> "${n1(v / 1000)} km"
    Kind.WEIGHT -> "${n1(v)} kg"
    else -> n1(v)
}

private fun trendLabel(k: Kind) = when (k) {
    Kind.RESTING_HR -> "resting HR"; Kind.HRV -> "HRV"; Kind.SPO2 -> "SpO2"; Kind.SKIN_TEMP -> "skin temp"
    Kind.TOTAL_KCAL -> "calories"; else -> k.label
}

/**
 * 1.5: the band's last 30 days, one bar a day (oldest left),
 * the newest day's value and the average of the days before it. Health Connect gives an app the 30 days before it was
 * first allowed and everything after.
 */
@Composable
private fun TrendsCard(s: UiState, a: Actions) {
    val h = s.history
    Panel("30 DAYS", "the band, day by day", Pink) {
        if (h?.source == null) {
            HistoryState(s, a, "last 30 days", button = false)
            return@Panel
        }
        val rows = BandHistory.TREND_KINDS.mapNotNull { k -> h.trends[k]?.let { pts -> BandHistory.latestAndAverage(pts)?.let { Triple(k, pts, it) } } }
        if (rows.isEmpty()) {
            BasicText(h.slowError?.let { "Could not read the last 30 days: $it" } ?: "Reading the last 30 days from Health Connect…", style = style(13.sp, Line))
            return@Panel
        }
        val first = h.readAt.atZone(ZoneId.systemDefault()).toLocalDate().minusDays(29)
        rows.forEach { (k, pts, la) ->
            val (last, avg) = la
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(trendLabel(k), Modifier.width(74.dp), style = style(12.sp, Dim))
                val lo = pts.minOf { it.value }
                val hi = pts.maxOf { it.value }
                Canvas(Modifier.weight(1f).height(28.dp)) {
                    drawLine(Line, Offset(0f, size.height), Offset(size.width, size.height), 1f)
                    val w = size.width / 30
                    val floor = lo - (hi - lo) * 0.25 // the lowest day still shows a short bar
                    pts.forEach { p ->
                        val i = ChronoUnit.DAYS.between(first, p.date).toInt()
                        if (i !in 0..29) return@forEach
                        val f = if (hi > floor) ((p.value - floor) / (hi - floor)).toFloat() else 1f
                        val bh = max(2f, f * size.height)
                        drawRect(
                            if (p.date == last.date) Pink else Pink.copy(alpha = 0.4f),
                            Offset(i * w + w * 0.15f, size.height - bh),
                            androidx.compose.ui.geometry.Size(max(1f, w * 0.7f), bh),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.width(96.dp), horizontalAlignment = Alignment.End) {
                    BasicText(trendValue(k, last.value), style = style(14.sp, Ink, FontWeight.Bold, mono = true))
                    BasicText(avg?.let { "avg " + trendValue(k, it) } ?: "first day", style = style(10.sp, Dim, mono = true))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        BasicText(
            "one bar a day, oldest left  ·  big number: the newest day (today so far for steps, calories, distance)  ·  avg: the days before it",
            style = style(11.sp, Dim).copy(lineHeight = 15.sp),
        )
    }
}

private val moreUnit = mapOf(
    Kind.WEIGHT to "kg", Kind.BODY_FAT to "%", Kind.HEIGHT to "cm", Kind.LEAN_MASS to "kg", Kind.BONE_MASS to "kg", Kind.BODY_WATER to "kg",
    Kind.BMR to "kcal/d", Kind.BODY_TEMP to "°C", Kind.BP_SYS to "mmHg", Kind.GLUCOSE to "mmol/L", Kind.WATER to "L", Kind.FOOD_KCAL to "kcal",
    Kind.MINDFUL to "min", Kind.SPEED to "km/h", Kind.POWER to "W",
)
private val moreLabel = mapOf(
    Kind.WEIGHT to "weight", Kind.BODY_FAT to "body fat", Kind.HEIGHT to "height", Kind.LEAN_MASS to "lean mass", Kind.BONE_MASS to "bone mass",
    Kind.BODY_WATER to "body water", Kind.BMR to "BMR", Kind.BODY_TEMP to "body temp", Kind.BP_SYS to "blood pressure", Kind.GLUCOSE to "glucose",
    Kind.WATER to "water today", Kind.FOOD_KCAL to "food today", Kind.MINDFUL to "mindful today", Kind.SPEED to "top speed", Kind.POWER to "top power",
)

/**
 * 1.5: the band's workouts of the week, with what it measured
 * during each, and every other type Google Health can put into Health Connect. Tiles only for what it shared; the lines
 * name the rest, and what only Google's cloud holds.
 */
@Composable
private fun MoreCard(s: UiState, a: Actions) {
    val h = s.history
    Panel("MORE", "workouts and everything else Google Health shares", Calm) {
        if (h?.source == null) {
            HistoryState(s, a, "workouts, weight and logs", button = false)
            return@Panel
        }
        val d = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.US).withZone(ZoneId.systemDefault())
        BasicText("workouts, last 7 days", style = style(11.sp, Dim))
        when {
            Kind.EXERCISE in h.notAllowed -> BasicText("exercise is not allowed yet", Modifier.padding(top = 4.dp), style = style(13.sp, Line))
            h.workouts.isEmpty() -> BasicText("no workouts from the band this week", Modifier.padding(top = 4.dp), style = style(13.sp, Line))
        }
        h.workouts.forEach { w ->
            val extra = listOfNotNull(
                hm(Duration.between(w.start, w.end).toMinutes()),
                w.laps.takeIf { it > 0 }?.let { "$it laps" },
                if (w.route) "GPS route" else null,
            )
            val hr = listOfNotNull(w.avgHr?.let { "avg $it" }, w.maxHr?.let { "max $it" }).joinToString(" · ")
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
                BasicText((w.title ?: w.type).replaceFirstChar { it.uppercase() }, Modifier.weight(1f), style = style(14.sp, Ink, FontWeight.SemiBold))
                if (hr.isNotEmpty()) BasicText("$hr bpm", style = style(12.sp, Heart, mono = true))
            }
            BasicText(
                (listOf(d.format(w.start)) + extra + listOfNotNull(
                    w.steps?.takeIf { it > 0 }?.let { "${n0(it)} steps" },
                    w.distanceM?.takeIf { it > 0 }?.let { "${n1(it / 1000)} km" },
                    w.kcal?.takeIf { it > 0 }?.let { "${n0(it)} kcal" },
                )).joinToString("  ·  "),
                style = style(11.sp, Dim).copy(lineHeight = 15.sp),
            )
        }
        Spacer(Modifier.height(14.dp))
        val tiles = Kind.MORE.filter { it != Kind.BP_DIA && it in h.more }.map { k ->
            val v = h.more.getValue(k)
            val text = when (k) {
                Kind.BP_SYS -> "${v.toInt()}/${h.more[Kind.BP_DIA]?.toInt() ?: "-"}"
                Kind.HEIGHT, Kind.BMR, Kind.FOOD_KCAL, Kind.MINDFUL, Kind.POWER -> n0(v)
                Kind.WATER -> String.format(Locale.US, "%.2f", v)
                else -> n1(v)
            }
            Triple(moreLabel.getValue(k), text, moreUnit.getValue(k))
        }
        if (tiles.isNotEmpty()) {
            Tiles(tiles, Calm)
            Spacer(Modifier.height(10.dp))
        }
        val missing = Kind.MORE.filter { it != Kind.BP_DIA && it !in h.more && it !in h.notAllowed && it !in h.unsupported }
        val notes = buildList {
            if (missing.isNotEmpty()) add("not shared by Google Health yet: " + missing.joinToString { it.label })
            if (Kind.MINDFUL in h.unsupported) add("mindfulness needs a newer Health Connect on this phone")
            add(
                "only in Google's cloud, not on this phone: Active Zone Minutes, heart rate zones, active minutes, sedentary time, " +
                    "stride length, heart rate alerts",
            )
        }
        BasicText(notes.joinToString("  ·  "), style = style(12.sp, Dim).copy(lineHeight = 17.sp))
        val ask = h.notAllowed.filter { it in Kind.MORE || it == Kind.EXERCISE }
        if (ask.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            BasicText(
                "Not allowed yet: " + ask.map { it.label }.distinct().joinToString(", ") + "  ·  Allow ›",
                Modifier.clickable { a.allowHistory() },
                style = style(12.sp, Calm, FontWeight.SemiBold),
            )
        }
    }
}

@Composable
private fun SyncLine(h: BandDay) {
    BasicText(
        "newest band record ${ago(h.newest, h.readAt)}  ·  checks every minute",
        style = style(12.sp, Dim),
    )
}

/** What to show while band history is not readable yet, with the one tap that fixes it. */
@Composable
private fun HistoryState(s: UiState, a: Actions, what: String, button: Boolean) {
    val (text, label) = when (s.hc) {
        HcState.UNKNOWN, HcState.READING -> "Reading the band's history from Health Connect…" to null
        HcState.MISSING -> "This phone has no Health Connect, so the band's $what cannot be read here." to null
        HcState.UPDATE -> "The band's $what come through Health Connect, which needs installing or updating." to "Get Health Connect"
        HcState.ASK -> "The band also records $what. Google Health copies them to Health Connect on this phone." to "Allow band history"
        HcState.ERROR -> "Health Connect failed: ${s.hcError ?: "unknown error"}" to "Try again"
        HcState.READY -> {
            val seen = s.history?.excluded?.keys.orEmpty()
            "Nothing from Google Health in Health Connect yet. In the Google Health app, open its Health Connect setting " +
                "and allow it to share all data." + (if (seen.isEmpty()) "" else " Other apps seen (not the band): ${seen.joinToString()}.") to "Check again"
        }
    }
    BasicText(text, style = style(14.sp, Dim).copy(lineHeight = 19.sp))
    if (button && label != null) {
        Spacer(Modifier.height(10.dp))
        Pill(label, Line, Modifier.fillMaxWidth()) { if (s.hc == HcState.ERROR || s.hc == HcState.READY) a.refreshHistory() else a.allowHistory() }
    }
}

@Composable
private fun Tiles(items: List<Triple<String, String?, String>>, accent: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, value, unit) ->
                    Column(Modifier.weight(1f)) {
                        BasicText(label, style = style(11.sp, Dim))
                        Row(verticalAlignment = Alignment.Bottom) {
                            BasicText(value ?: "-", style = style(22.sp, if (value == null) Line else Ink, FontWeight.Bold, mono = true))
                            if (value != null && unit.isNotEmpty()) {
                                Spacer(Modifier.width(3.dp))
                                BasicText(unit, Modifier.padding(bottom = 3.dp), style = style(11.sp, accent))
                            }
                        }
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Everything the band exposes over Bluetooth on this connection, with the last value of each standard item. */
@Composable
private fun BandCard(s: UiState) {
    Panel("BAND", "everything it shares over Bluetooth", Heart) {
        if (s.band.isEmpty()) {
            BasicText("Connect the band to list everything it shares.", style = style(14.sp, Dim))
            return@Panel
        }
        val all = s.band.flatMap { it.chars }
        fun v(name: String) = all.firstOrNull { it.name == name }?.value
        val top = listOfNotNull(
            s.batteryPct?.let { "battery $it%" },
            v("Worn on")?.let { "worn on $it" },
            v("Model"),
            v("Firmware")?.let { "firmware $it" },
        )
        if (top.isNotEmpty()) {
            BasicText(top.joinToString("  ·  "), style = style(14.sp, Ink, FontWeight.SemiBold))
            Spacer(Modifier.height(10.dp))
        }
        s.band.filter { it.standard && it.name != "Generic access" && it.name != "Generic attribute" }.forEach { svc ->
            BasicText(svc.name, style = style(12.sp, Heart, FontWeight.Bold))
            svc.chars.forEach { c ->
                Row(Modifier.padding(start = 10.dp, top = 3.dp)) {
                    BasicText(c.name, Modifier.weight(0.42f), style = style(12.sp, Dim))
                    BasicText(
                        (c.value ?: if ("read" in c.props || "notify" in c.props || "indicate" in c.props) "…" else c.props) +
                            if (c.updates > 1) "  ×${c.updates}" else "",
                        Modifier.weight(0.58f),
                        style = style(12.sp, Ink, mono = true),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        val priv = s.band.count { !it.standard }
        if (priv > 0) {
            BasicText(
                "$priv private service${if (priv > 1) "s" else ""} (Google Health's own encrypted link to the band): listed in the log, not read.",
                style = style(12.sp, Dim).copy(lineHeight = 17.sp),
            )
        }
    }
}

@Composable
private fun Panel(title: String, sub: String, accent: Color, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(Card.copy(alpha = 0.78f), RoundedCornerShape(20.dp)).padding(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(accent, CircleShape))
            Spacer(Modifier.width(8.dp))
            BasicText(title, style = style(12.sp, accent, FontWeight.Bold).copy(letterSpacing = 3.sp))
            Spacer(Modifier.width(8.dp))
            BasicText(sub, style = style(12.sp, Dim))
        }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

@Composable
private fun Pill(text: String, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(48.dp).background(color, RoundedCornerShape(24.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = style(15.sp, Ink, FontWeight.SemiBold))
    }
}

package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/*
 * Air Live 3.0 "Motion + Map": the MOVE and MAP pages, and the zones and recovery
 * cards on LIVE. Everything here is drawn from the phone's own sensors and the band's live heart rate; it stays on the
 * phone (the map tiles are the only thing fetched).
 */

private fun km(m: Double) = String.format(Locale.US, "%.2f", m / 1000)
private val hmFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneId.systemDefault())
private fun hm(ms: Long) = hmFmt.format(Instant.ofEpochMilli(ms))

@Composable
private fun Chip(text: String, on: Boolean, accent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(14.dp)).background(if (on) accent.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onClick).padding(horizontal = 11.dp, vertical = 7.dp),
    ) {
        BasicText(text, style = txt(10.sp, if (on) P.Ink else P.Dim, FontWeight.Black, spacing = 1.sp))
    }
}

@Composable
private fun Button3(text: String, accent: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(42.dp).glass(21.dp, accent).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = txt(11.sp, accent, FontWeight.Black, spacing = 1.5.sp))
    }
}

/** A number to set by dragging sideways or with - and +. */
@Composable
private fun Stepper(label: String, value: Int, range: IntRange, unit: String, accent: Color, modifier: Modifier, onChange: (Int) -> Unit) {
    var acc by remember { mutableFloatStateOf(0f) }
    Column(modifier) {
        BasicText(label, style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).glass(17.dp).clickable { onChange((value - 1).coerceIn(range)) }, contentAlignment = Alignment.Center) {
                BasicText("−", style = txt(18.sp, P.Ink, FontWeight.Bold))
            }
            Row(
                Modifier.weight(1f).pointerInput(value) {
                    detectHorizontalDragGestures { _, dx ->
                        acc += dx
                        val step = (acc / 14.dp.toPx()).toInt()
                        if (step != 0) { acc -= step * 14.dp.toPx(); onChange((value + step).coerceIn(range)) }
                    }
                },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.Bottom,
            ) {
                BasicText("$value", style = txt(28.sp, P.Ink, FontWeight.Black, mono = true))
                Spacer(Modifier.width(3.dp))
                BasicText(unit, Modifier.padding(bottom = 5.dp), style = txt(11.sp, accent, FontWeight.SemiBold))
            }
            Box(Modifier.size(34.dp).glass(17.dp).clickable { onChange((value + 1).coerceIn(range)) }, contentAlignment = Alignment.Center) {
                BasicText("+", style = txt(18.sp, P.Ink, FontWeight.Bold))
            }
        }
    }
}

// ---------------------------------------------------------------- LIVE: A1 zones, A2 recovery

@Composable
internal fun ZonesDeck(s: UiState, a: Actions, live: Boolean) {
    val z = s.zones
    var editing by remember { mutableIntStateOf(0) }
    if (z == null || editing == 1) {
        var age by remember { mutableIntStateOf(s.age ?: 35) }
        var rest by remember { mutableIntStateOf(s.restTyped ?: s.history?.restingHr ?: 60) }
        val bandRest = s.history?.restingHr
        Deck("YOUR HEART ZONES", "asked once · kept on this phone", P.Pink) {
            BasicText(
                "Your age turns the colours into your own five heart zones (Karvonen: max = 220 − age, zones from 50 to 90 % of the " +
                    "range above resting). Until then the app keeps its plain bpm bands.",
                style = txt(12.sp, P.Dim).copy(lineHeight = 17.sp),
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stepper("AGE", age, 12..95, "yrs", P.Pink, Modifier.weight(1f)) { age = it }
                if (bandRest == null) Stepper("RESTING", rest, 35..100, "bpm", P.Ice, Modifier.weight(1f)) { rest = it }
                else Column(Modifier.weight(1f)) {
                    BasicText("RESTING", style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        BasicText("$bandRest", style = txt(28.sp, P.Ink, FontWeight.Black, mono = true))
                        BasicText(" bpm · band", Modifier.padding(bottom = 5.dp), style = txt(11.sp, P.Ice, FontWeight.SemiBold))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button3("SAVE ZONES", P.Pink, Modifier.weight(1f)) { a.setZones(age, if (bandRest == null) rest else s.restTyped); editing = 0 }
                if (z != null) Button3("CANCEL", P.Dim, Modifier.weight(1f)) { editing = 0 }
            }
        }
        return
    }
    val bpm = if (live) s.bpm else null
    val cur = bpm?.let { z.zoneOf(it) }
    val today = s.history?.hrMin?.takeIf { m -> m.any { it != null } }?.let { Zones.minutes(it, z) }
    Deck("HEART ZONES", "age ${z.age} · resting ${z.rest} · max ${z.max}", cur?.let { zoneColors[it] } ?: P.Pink) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
                ZoneDonut(today, s.zoneSecs, Modifier.matchParentSize())
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val name = cur?.let { Zones.NAMES[it] } ?: "--"
                    BasicText(name, style = txt(if (name.length > 6) 10.sp else 13.sp, cur?.let { zoneColors[it] } ?: P.Dim, FontWeight.Black, spacing = if (name.length > 6) 0.3.sp else 1.sp))
                    BasicText(bpm?.let { "${z.hrr(it)}% HRR" } ?: "no live beat", style = txt(10.sp, P.Dim, mono = true))
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                for (i in 5 downTo 1) {
                    val lo = z.bounds[i - 1]
                    val hi = if (i < 5) z.bounds[i] - 1 else z.max
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(if (cur == i) 10.dp else 7.dp).background(zoneColors[i], CircleShape))
                        Spacer(Modifier.width(6.dp))
                        BasicText(Zones.NAMES[i], Modifier.weight(1f), style = txt(10.sp, if (cur == i) P.Ink else P.Dim, FontWeight.Bold))
                        BasicText("$lo-$hi", Modifier.width(54.dp), style = txt(10.sp, P.Dim, mono = true))
                        BasicText(today?.let { "${it[i]}m" } ?: "", Modifier.width(36.dp), style = txt(10.sp, P.Ink, mono = true).copy(textAlign = TextAlign.End))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val sess = s.zoneSecs.sum()
        BasicText(
            "outer ring: today from the band${if (today == null) " (not synced yet)" else ""}  ·  inner: this session" +
                (if (sess > 0) " (${sess / 60} min since ${s.sessionFrom?.let { hm(it) } ?: "-"})" else "") + "  ·  right: minutes in each zone today",
            style = txt(11.sp, P.Dim).copy(lineHeight = 15.sp),
        )
        Spacer(Modifier.height(4.dp))
        BasicText("Change age or resting ›", Modifier.clickable { editing = 1 }.padding(vertical = 4.dp), style = txt(11.sp, P.Pink, FontWeight.SemiBold))
    }
}

@Composable
internal fun RecoveryDeck(s: UiState, a: Actions) {
    val rv = s.recov
    val last = s.recoveries.lastOrNull()
    Deck("RECOVERY", "how fast the heart settles after an effort", P.Calm) {
        if (rv != null) {
            Row(verticalAlignment = Alignment.Bottom) {
                BasicText(TrackMath.clock(rv.secs.toLong()), style = txt(30.sp, P.Ink, FontWeight.Black, mono = true))
                Spacer(Modifier.width(8.dp))
                BasicText(if (rv.secs < 120) "of 2:00" else "", Modifier.padding(bottom = 5.dp), style = txt(11.sp, P.Dim))
                Spacer(Modifier.weight(1f))
                Column(horizontalAlignment = Alignment.End) {
                    BasicText(rv.dropNow?.let { "−$it bpm" } ?: "-", style = txt(20.sp, P.Calm, FontWeight.Bold, mono = true))
                    BasicText("from ${rv.peak} bpm" + (rv.drop60?.let { " · 60 s: −$it" } ?: ""), style = txt(10.sp, P.Dim, mono = true))
                }
            }
            Spacer(Modifier.height(8.dp))
            Meter(rv.secs / 120f, P.Calm, Modifier.fillMaxWidth().height(5.dp))
            Spacer(Modifier.height(6.dp))
            BasicText(if (rv.auto) "effort ended: measuring the drop at 60 and 120 s. Stay still." else "test started: stay still for 2 minutes.", style = txt(11.sp, P.Dim))
        } else {
            Row(Modifier.fillMaxWidth()) {
                Stat("LAST 60 s", last?.drop60?.toDouble(), { "−${it.roundToInt()}" }, "bpm", P.Calm, Modifier.weight(1f))
                Stat("LAST 120 s", last?.drop120?.toDouble(), { "−${it.roundToInt()}" }, "bpm", P.Calm, Modifier.weight(1f), 100)
                Stat("TESTS", s.recoveries.size.takeIf { it > 0 }?.toDouble(), { "${it.roundToInt()}" }, "", P.Dim, Modifier.weight(0.7f), 200)
            }
            if (s.recoveries.size >= 2) {
                Spacer(Modifier.height(10.dp))
                MiniLine(s.recoveries.takeLast(20).map { it.drop60 }, P.Calm, Modifier.fillMaxWidth().height(46.dp), bars = true)
                Spacer(Modifier.height(4.dp))
                BasicText("drop in the first minute, test by test (newest right; a bigger drop = the heart settled faster)", style = txt(10.sp, P.Dim))
            }
            Spacer(Modifier.height(8.dp))
            BasicText(
                last?.let { "last: ${DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.US).withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(it.at))} from ${it.peak} bpm" + if (it.auto) " (found by itself)" else "" }
                    ?: "Found by itself after 2 minutes of hard effort (zone 3 and up, or 120+ bpm without zones), or tap the button when you stop.",
                style = txt(11.sp, P.Dim).copy(lineHeight = 15.sp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Button3(if (rv != null) "CANCEL TEST" else "START TEST NOW", P.Calm, Modifier.fillMaxWidth()) { a.recoveryTest() }
    }
}

// ---------------------------------------------------------------- MOVE: C1-C4

@Composable
internal fun MovePage(s: UiState, a: Actions, accent: Color) {
    Deck("MOTION", "the phone's own sensors, live" + (s.motionHz?.takeIf { it > 0 }?.let { " · $it a second" } ?: ""), P.Cyan) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ForceBall(Modifier.weight(1.15f).aspectRatio(1f), accent)
            Spacer(Modifier.width(8.dp))
            GMeter(Modifier.weight(0.85f).aspectRatio(0.95f), accent)
        }
        BasicText("the ball: the push of each movement in 3D (gravity removed) · right: total force, peak held 2.5 s", style = txt(10.sp, P.Dim).copy(lineHeight = 14.sp))
        Spacer(Modifier.height(12.dp))
        BasicText("ACCELEROMETER", style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
        MotionScope(false, Modifier.fillMaxWidth().height(118.dp))
        if (s.hasGyro) {
            Spacer(Modifier.height(8.dp))
            BasicText("GYROSCOPE", style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
            MotionScope(true, Modifier.fillMaxWidth().height(84.dp))
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Key(P.Heart, "x  left-right")
            Key(P.Lime, "y  up-down")
            Key(P.Cyan, "z  through the screen")
        }
    }
    val bps = Cadence.beatsPerStep(if (s.connected && s.hrStaleS < 5) s.bpm else null, s.spm)
    Deck("STEPS NOW", "the phone's step sensor", P.Lime) {
        if (!s.hasStepSensor) {
            BasicText("This phone has no step sensor.", style = txt(13.sp, P.Dim))
        } else if (!s.stepsAllowed) {
            BasicText("Steps a minute, phone steps and what you are doing need Physical activity.", style = txt(12.sp, P.Dim))
            Spacer(Modifier.height(8.dp))
            Button3("ALLOW PHYSICAL ACTIVITY", P.Lime, Modifier.fillMaxWidth()) { a.allowMotion() }
        } else {
            Row(Modifier.fillMaxWidth()) {
                Stat("STEPS / MIN", s.spm?.toDouble(), { "${it.roundToInt()}" }, "", P.Lime, Modifier.weight(1f), big = true)
                StatLine("BEATS / STEP", bps?.let { String.format(Locale.US, "%.2f", it) }, "", P.Heart, Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            MiniLine(s.spmHistory, P.Lime, Modifier.fillMaxWidth().height(40.dp))
            BasicText("last 2 minutes  ·  beats per step = the band's live bpm ÷ steps a minute", style = txt(10.sp, P.Dim))
        }
    }
    PhoneStepsDeck(s)
    DoingDeck(s)
}

@Composable
private fun StatLine(label: String, text: String?, unit: String, accent: Color, modifier: Modifier) {
    Column(modifier) {
        BasicText(label, style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            BasicText(text ?: "-", style = txt(30.sp, if (text == null) P.Faint else P.Ink, FontWeight.Bold, mono = true))
            if (text != null && unit.isNotEmpty()) BasicText(" $unit", Modifier.padding(bottom = 5.dp), style = txt(11.sp, accent, FontWeight.SemiBold))
        }
    }
}

/** C4: the band's steps as synced, and the phone's own count since then (labelled phone, never added to the band's total). */
@Composable
private fun PhoneStepsDeck(s: UiState) {
    val h = s.history
    val g = s.phoneGap
    Deck("STEPS BETWEEN SYNCS", "band + phone, kept apart", P.Amber) {
        Row(Modifier.fillMaxWidth()) {
            Stat("BAND TODAY", h?.steps?.toDouble(), { String.format(Locale.US, "%,d", it.roundToInt()) }, "", P.Lime, Modifier.weight(1f))
            Stat("PHONE SINCE", g?.steps?.toDouble(), { "+" + String.format(Locale.US, "%,d", it.roundToInt()) }, "phone", P.Amber, Modifier.weight(1f), 150)
        }
        Spacer(Modifier.height(8.dp))
        BasicText(
            when {
                g == null && s.stepsAllowed -> "Waiting for the phone's step counter."
                g == null -> "Allow Physical activity to count the phone's steps."
                else -> "band synced up to ${hm(g.since)}" + (if (!g.exact) " · phone counting started later, so at least this many" else "") +
                    ". Phone steps are shown apart and never added to the band's total; they drop out when the band's next sync lands."
            },
            style = txt(11.sp, P.Dim).copy(lineHeight = 15.sp),
        )
    }
}

/** C3: what the wearer is doing now and the day as coloured stretches with the band's heart rate on each. */
@Composable
private fun DoingDeck(s: UiState) {
    val zone = ZoneId.systemDefault()
    val now = s.history?.readAt?.toEpochMilli()?.takeIf { s.marks.isEmpty() || it >= s.marks.last().t } ?: System.currentTimeMillis().let { n -> s.marks.lastOrNull()?.t?.let { maxOf(it, n) } ?: n }
    val dayStart = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
    val segs = DoingMath.segments(s.marks, dayStart, now, s.history?.hrMin.orEmpty())
    val d = s.doing
    Deck("DOING NOW", if (s.doingSrc == 'g') "Google Play services activity recognition" else "the phone's guess", P.Violet) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(d?.let { doingColors.getValue(it) } ?: P.Faint, CircleShape))
            Spacer(Modifier.width(10.dp))
            BasicText(d?.label?.uppercase() ?: "NOT KNOWN YET", style = txt(24.sp, P.Ink, FontWeight.Black, spacing = 1.sp))
            Spacer(Modifier.weight(1f))
            s.marks.lastOrNull()?.let { BasicText("since ${hm(it.t)}", style = txt(11.sp, P.Dim, mono = true)) }
        }
        Spacer(Modifier.height(12.dp))
        DayTimeline(segs, dayStart, now, Modifier.fillMaxWidth().height(110.dp))
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Doing.entries.forEach { Key(doingColors.getValue(it), it.label.substringBefore(' ').let { l -> if (it == Doing.VEHICLE) "vehicle" else l }) }
        }
        Spacer(Modifier.height(6.dp))
        BasicText(
            (s.doingNote?.let { "$it  " } ?: "") + "Height = the band's average heart rate in that stretch. Tap or drag to read.",
            style = txt(11.sp, P.Dim).copy(lineHeight = 15.sp),
        )
    }
}

// ---------------------------------------------------------------- MAP: D1-D4

@Composable
internal fun MapPage(s: UiState, a: Actions) {
    val z = s.zones
    val st = s.trackStats
    val pts = s.track
    val live = s.recording
    val here = if (s.lat != null && s.lon != null && (s.fixAgeS ?: 99) < 30) s.lat to s.lon else null
    val sub = when {
        live -> "recording · ${TrackMath.clock(s.recordS)}"
        pts.isNotEmpty() -> s.trackStart?.let { DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.US).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it)) } ?: "saved"
        else -> "tap Record to draw one"
    }
    Deck("HEART TRAIL", sub, if (live) P.Heart else P.Cyan) {
        Box(Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(16.dp))) {
            HeartMap(pts, z, live, here, s.noMap, s.bpm, Modifier.matchParentSize())
            Row(Modifier.align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip("MAP", !s.noMap, P.Cyan) { if (s.noMap) a.toggleMap() }
                Chip("TRAIL ONLY", s.noMap, P.Cyan) { if (!s.noMap) a.toggleMap() }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val names = if (z != null) Zones.NAMES.drop(1) else listOf("calm", "easy", "active", "hard", "max")
            names.forEachIndexed { i, n -> Key(zoneColors[i + 1], n.lowercase()) }
        }
        Spacer(Modifier.height(4.dp))
        BasicText(
            if (s.noMap) "trail only: no map tiles are fetched, works offline" else "pinch to zoom, drag to look around, double tap to fit · tiles: OpenStreetMap (sees only the area shown)",
            style = txt(10.sp, P.Dim).copy(lineHeight = 14.sp),
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button3(if (live) "STOP · ${TrackMath.clock(s.recordS)}" else "RECORD ROUTE", if (live) P.Heart else P.Amber, Modifier.weight(1f)) { a.toggleRecord() }
    }
    if (live) {
        BasicText(
            s.screenOff ?: "Keeps recording with the screen off: the notification shows the live bpm and has Stop.",
            Modifier.fillMaxWidth().padding(horizontal = 6.dp), style = txt(11.sp, if (s.screenOff != null) P.Amber else P.Dim).copy(lineHeight = 15.sp, textAlign = TextAlign.Center),
        )
    }
    if (st != null) {
        Deck(if (live) "NOW" else "THIS RECORDING", "phone GPS + the band's live heart rate", P.Amber) {
            Row(Modifier.fillMaxWidth()) {
                StatLine("SPEED", st.speedMps?.let { String.format(Locale.US, "%.1f", it * 3.6) }, "km/h", P.Amber, Modifier.weight(1f))
                StatLine("PACE", st.speedMps?.takeIf { it > 0.5 }?.let { TrackMath.pace(1000 / it) }, "/km", P.Amber, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                StatText3("DISTANCE", km(st.distanceM), "km", P.Cyan, Modifier.weight(1f))
                StatText3("MOVING", TrackMath.clock(st.movingS), "", P.Dim, Modifier.weight(1f))
                StatText3("CLIMB", st.climbM.roundToInt().toString(), "m", P.Lime, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                StatText3("AVG PACE", if (st.distanceM > 50) TrackMath.pace(st.movingS * 1000.0 / st.distanceM) else null, "/km", P.Amber, Modifier.weight(1f))
                StatText3("AVG HR", st.avgBpm?.toString(), "bpm", P.Heart, Modifier.weight(1f))
                StatText3("MAX HR", st.maxBpm?.toString(), "bpm", P.Heart, Modifier.weight(1f))
            }
        }
        if (st.splits.isNotEmpty()) SplitsDeck(st, z)
        Deck("HEART × HILLS", "every 100 m: grade against heart rate", P.Pink) {
            SlopeScatter(st.slope, st.bpmPerGrade, z, Modifier.fillMaxWidth().height(150.dp))
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth()) {
                StatText3("BEST KM", st.bestKmS?.let { TrackMath.pace(it.toDouble()) }, "", P.Amber, Modifier.weight(1f))
                StatText3("M / BEAT", st.mPerBeat?.let { String.format(Locale.US, "%.2f", it) }, "m", P.Calm, Modifier.weight(1f))
                StatText3("BEATS", if (st.beats > 0) String.format(Locale.US, "%,d", st.beats.roundToInt()) else null, "", P.Heart, Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            BasicText(
                listOfNotNull(
                    TrackMath.gradeNote(st.bpmPerGrade),
                    st.bestKmEnd?.let { String.format(Locale.US, "best km ended at %.1f km", it / 1000) },
                    "metres per heartbeat = distance ÷ beats",
                ).joinToString("  ·  "),
                style = txt(11.sp, P.Dim).copy(lineHeight = 15.sp),
            )
        }
        if (pts.size >= 2) {
            Deck("REPLAY 3D", "height = heart rate · drag to scrub", P.Violet) {
                Ribbon3D(pts, z, Modifier.fillMaxWidth().height(240.dp))
            }
        }
    }
    if (s.sessions.isNotEmpty()) {
        Deck("RECORDINGS", "kept on this phone only", P.Dim) {
            val d = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.US).withZone(ZoneId.systemDefault())
            s.sessions.take(8).forEach { m ->
                val on = m.start == s.shownSession && !live
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (on) Color.White.copy(alpha = 0.06f) else Color.Transparent)
                        .clickable { a.pickSession(m.start) }.padding(horizontal = 8.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(d.format(Instant.ofEpochMilli(m.start)), Modifier.weight(1f), style = txt(13.sp, if (on) P.Ink else P.Dim, FontWeight.SemiBold))
                    BasicText("${km(m.metres)} km · ${TrackMath.clock((m.end - m.start) / 1000)}", style = txt(12.sp, P.Dim, mono = true))
                }
            }
        }
    }
}

@Composable
private fun StatText3(label: String, text: String?, unit: String, accent: Color, modifier: Modifier) {
    Column(modifier) {
        BasicText(label, style = txt(10.sp, P.Dim, FontWeight.Bold, spacing = 1.5.sp))
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            BasicText(text ?: "-", style = txt(19.sp, if (text == null) P.Faint else P.Ink, FontWeight.Bold, mono = true))
            if (text != null && unit.isNotEmpty()) BasicText(" $unit", Modifier.padding(bottom = 3.dp), style = txt(10.sp, accent, FontWeight.SemiBold))
        }
    }
}

/** D2: each kilometre: time, pace and average heart rate; the bar is as long as it was fast, in its heart colour. */
@Composable
private fun SplitsDeck(st: TrackStats, z: Zones?) {
    val fastest = st.splits.filter { !it.partial }.minOfOrNull { it.pace } ?: st.splits.minOf { it.pace }
    Deck("SPLITS", "every kilometre", P.Lime) {
        st.splits.forEachIndexed { i, sp ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(if (sp.partial) String.format(Locale.US, "%.1f", sp.metres / 1000) else "${sp.km}", Modifier.width(30.dp), style = txt(12.sp, P.Dim, FontWeight.Bold, mono = true))
                Box(Modifier.weight(1f)) {
                    Meter((fastest / sp.pace).toFloat(), trailColor(trailIndex(z, sp.avgBpm)), Modifier.fillMaxWidth().height(10.dp), 150 + i * 90)
                }
                Spacer(Modifier.width(10.dp))
                BasicText(TrackMath.pace(sp.pace), Modifier.width(46.dp), style = txt(13.sp, if (sp.pace == fastest) P.Lime else P.Ink, FontWeight.Bold, mono = true).copy(textAlign = TextAlign.End))
                BasicText(sp.avgBpm?.let { "$it" } ?: "-", Modifier.width(40.dp), style = txt(12.sp, P.Heart, mono = true).copy(textAlign = TextAlign.End))
            }
        }
        Spacer(Modifier.height(4.dp))
        BasicText("km · pace /km · avg bpm  ·  green = fastest", style = txt(10.sp, P.Dim))
    }
}

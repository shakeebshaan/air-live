package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 5.1 C: the ROOMS screen (teach, the measured hit rate, settings), the ROOMS strip under TRAILS' DAY card and the
 * hours-per-room bars for WEEK / MONTH. Words say where the PHONE is, never where the person is. REDLINE through the
 * tokens (CLEAR keeps working): slanted segments, the big hit rate as a numeral, yellow when under the 70 % gate.
 */

/** One colour per room, in teach order (the strip, the bars and their legends agree). */
@Composable
internal fun roomInks(): List<Color> = air.let { c -> listOf(c.z[1], c.z[2], c.rem, c.z[3], c.deep, c.z[4], c.awake, c.z[0]) }

@Composable
private fun inkOf(r: RoomsUi, room: String): Color {
    val inks = roomInks()
    val i = r.labels.indexOf(room).takeIf { it >= 0 } ?: (room.hashCode() and 0x7fffffff)
    return inks[i % inks.size]
}

/** A slanted slab: [w] x [h] at ([x], [y]) with its top edge pushed right by [o] px (the same lean at any height). */
private fun slab(x: Float, y: Float, w: Float, h: Float, o: Float): androidx.compose.ui.graphics.Path = androidx.compose.ui.graphics.Path().apply {
    val oo = minOf(o, w / 3f)
    moveTo(x + oo, y); lineTo(x + w, y); lineTo(x + w - oo, y + h); lineTo(x, y + h); close()
}

private fun hhmm(t: Long, zone: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime())

private fun hoursWords(min: Int): String = if (min < 60) "$min min" else if (min % 60 == 0) "${min / 60} h" else "${min / 60} h ${min % 60} min"

/** Settings' line for the Rooms at home row. */
internal fun roomsLine(s: UiState): String {
    val r = s.trail.rooms
    val o = r.overall
    return when {
        !r.on -> "Off"
        r.rooms.isEmpty() -> "Teach your rooms: a Wi-Fi guess of where the phone is at home"
        o == null -> "One room taught; teach another"
        r.good -> "On · told apart right ${o.first} of ${o.second}"
        else -> "Off until ${o.first} of ${o.second} rises to 70 %"
    }
}

/** Route "rooms": teach, re-teach, delete a room, delete all, off; the measured hit rate. */
@Composable
internal fun RoomsScreen(s: UiState) {
    val r = s.trail.rooms
    DetailScreen("Rooms at home", null) {
        val p = Perm.LOCATION.takeIf { PermLogic.applies(it, s.setup.snap.sdk) && !PermLogic.on(it, s.setup.snap) }
        if (p != null) NeedsBlock(p)
        // a teach running (or nothing taught yet): the teach first, its countdown in view
        if (r.teaching != null || r.rooms.isEmpty()) { RoomsTeach(r); RoomsResult(r) } else { RoomsResult(r); RoomsTeach(r) }
        if (r.names.isNotEmpty()) RoomsSettings(r)
    }
}

@Composable
private fun RoomsResult(r: RoomsUi) {
    val a = LocalActs.current
    val c = air
    Section("How well your Wi-Fi tells rooms apart") {
        val o = r.overall
        when {
            r.rooms.isEmpty() -> EmptyBlock("Teach two rooms or more. Air Live measures how often it tells them apart before it shows any.")
            o == null -> Note("One room taught. Teach another: rooms are told apart only from each other.")
            else -> {
                val pct = (o.first * 100.0 / o.second).roundToInt()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (LookNow.redline) Numeral("$pct%", 88.dp, face = if (r.good) Rl.BONE else Rl.YELLOW, talk = "$pct percent")
                    else T("$pct%", AirType.numXL, color = if (r.good) c.text else c.watch)
                    Spacer(Modifier.width(16.dp))
                    Plate(if (r.good) c.good else c.watch) {
                        T(if (r.good && r.on) "Rooms on" else "Rooms off", AirType.titleS, color = if (LookNow.redline) Rl.CARBON else c.surface, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(8.dp))
                T("Rooms told apart right ${o.first} of ${o.second} times in your teach scans.", AirType.body)
                if (!r.good) {
                    Spacer(Modifier.height(8.dp))
                    ToneLine("Under 70 %, rooms stay off: a weaker guess would put the phone in the wrong room too often.", Tone.WATCH)
                    Spacer(Modifier.height(8.dp))
                    val weakest = r.rooms.minByOrNull { if (it.of == 0) 0.0 else it.right.toDouble() / it.of }?.name?.substringBefore(" / ")
                    FilledButton("Teach each room once more", modifier = Modifier.fillMaxWidth()) { weakest?.let { a.trail(TrailCmd.Room(RoomCmd.Teach(it))) } }
                }
                Spacer(Modifier.height(12.dp))
                RowGroup {
                    r.rooms.forEachIndexed { i, rm ->
                        if (i > 0) Divider()
                        val rp = if (rm.of > 0) (rm.right * 100.0 / rm.of).roundToInt() else 0
                        ListRow(rm.name, "Found right ${rm.right} of ${rm.of} · taught ${rm.teaches}×", value = "$rp%")
                    }
                }
                for (m in r.merged) {
                    Spacer(Modifier.height(8.dp))
                    Note("${m.joinToString(" / ")}: Wi-Fi heard these rooms too alike (mixed up in more than 30 % of their scans), so they show as one.")
                }
                Spacer(Modifier.height(8.dp))
                Note("Each teach scan is guessed with its own teach left out, so the number says how a new visit would go.")
                Spacer(Modifier.height(4.dp))
                Note(when (r.rtt) {
                    RoomRtt.NONE -> "Wi-Fi RTT, an exact distance to the router: this phone does not have it, so rooms use signal strength only."
                    RoomRtt.NO_AP -> "Wi-Fi RTT: this phone has it, but no access point here answers it, so rooms use signal strength only."
                    RoomRtt.NO_PERM -> "Wi-Fi RTT: allow Nearby devices when you teach a room to add exact distances."
                    RoomRtt.USED -> "Wi-Fi RTT is on: exact distances to the access points that answer it are added to signal strength."
                })
                if (r.good && r.on && r.atHome) {
                    Spacer(Modifier.height(12.dp))
                    T(r.now?.let { "Where the phone is now: $it" } ?: "Where the phone is now: at home, no room clear enough", AirType.bodyStrong)
                }
            }
        }
    }
}

@Composable
private fun RoomsTeach(r: RoomsUi) {
    val a = LocalActs.current
    val c = air
    Section("Teach a room") {
        val name = r.teaching
        if (name != null) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "Teaching $name: ${r.teachLeft} seconds left, ${r.teachScans} scans so far" },
                verticalAlignment = Alignment.CenterVertically) {
                if (LookNow.redline) Numeral("${r.teachLeft}", 96.dp) else T("${r.teachLeft}", AirType.numXL)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    T(name, AirType.titleS, maxLines = 2)
                    T("${r.teachLeft} s left · ${r.teachScans} scans so far", AirType.secondary, color = c.text2)
                }
            }
            Spacer(Modifier.height(8.dp))
            SegBarOrLine(1f - r.teachLeft / 60f)
            Spacer(Modifier.height(12.dp))
            Note("Walk slowly round the room with the phone in your hand until the count ends.")
            Spacer(Modifier.height(8.dp))
            OutlinedButton("Stop and keep nothing", modifier = Modifier.fillMaxWidth()) { a.trail(TrailCmd.Room(RoomCmd.StopTeach)) }
            return@Section
        }
        var pick by remember { mutableIntStateOf(-1) }
        var typed by remember { mutableStateOf("") }
        ChoiceChips(RoomMath.NAMES, pick) { pick = it; typed = "" }
        Spacer(Modifier.height(8.dp))
        BasicTextField(
            typed, { typed = it.replace('\n', ' ').take(24); if (it.isNotBlank()) pick = -1 },
            Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                .padding(horizontal = 12.dp, vertical = 14.dp).semantics { contentDescription = "Another room name" },
            textStyle = AirType.body.copy(color = c.text), cursorBrush = SolidColor(c.accent), singleLine = true,
            decorationBox = { inner -> Box { if (typed.isEmpty()) T("Or type a name", AirType.body, color = c.text2); inner() } },
        )
        Spacer(Modifier.height(12.dp))
        val chosen = typed.trim().ifEmpty { RoomMath.NAMES.getOrNull(pick).orEmpty() }
        // the kit has no disabled button: the quiet tonal one stands for "pick a room first"
        if (chosen.isEmpty()) TonalButton("Teach this room", modifier = Modifier.fillMaxWidth()) {}
        else FilledButton("Teach this room", modifier = Modifier.fillMaxWidth()) { a.trail(TrailCmd.Room(RoomCmd.Teach(chosen))) }
        if (chosen.isEmpty()) { Spacer(Modifier.height(4.dp)); Note("Pick or type the room you are in first.") }
        if (r.teachFailed) { Spacer(Modifier.height(8.dp)); ToneLine("No Wi-Fi scan came in that minute. Check that Wi-Fi and location are on, then teach again.", Tone.WATCH) }
        if (r.noScans) { Spacer(Modifier.height(8.dp)); Note("Android hands out Wi-Fi scans only with precise location on.") }
        Spacer(Modifier.height(8.dp))
        Note("Teach each room twice, at different times of day: the second teach checks the first.")
        Spacer(Modifier.height(4.dp))
        Note("A teach learns the Wi-Fi signals the phone hears in that room, yours and the neighbours'. Rooms show where the phone is: a phone left on a table stays in that room.")
    }
}

/** The teach's progress: REDLINE's segment bar (no finish flag), a plain line in CLEAR. */
@Composable
private fun SegBarOrLine(frac: Float) {
    if (LookNow.redline) SegBar(frac.coerceIn(0f, 1f), false, segs = 20, height = 14.dp, finish = false)
    else {
        val c = air
        Box(Modifier.fillMaxWidth().height(8.dp).clip(Radius.full).background(c.surface2)) {
            Box(Modifier.fillMaxWidth(frac.coerceIn(0f, 1f)).height(8.dp).background(c.accent))
        }
    }
}

@Composable
private fun RoomsSettings(r: RoomsUi) {
    val a = LocalActs.current
    Section("Rooms settings") {
        RowGroup {
            SwitchRow("Rooms on your trail", if (r.on) "Shown at home while the hit rate is 70 % or better" else "Off: no room is guessed", r.on) { a.trail(TrailCmd.Room(RoomCmd.On(it))) }
        }
        Spacer(Modifier.height(12.dp))
        var sure by remember { mutableStateOf<String?>(null) }
        RowGroup {
            r.names.forEachIndexed { i, n ->
                if (i > 0) Divider()
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 4.dp)) {
                    T(n, AirType.body)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton("Teach again") { a.trail(TrailCmd.Room(RoomCmd.Teach(n))) }
                        Spacer(Modifier.weight(1f))
                        TextButton(if (sure == n) "Tap again to delete" else "Delete") { if (sure == n) { sure = null; a.trail(TrailCmd.Room(RoomCmd.Delete(n))) } else sure = n }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        var all by remember { mutableStateOf(false) }
        TextButton(if (all) "Tap again to delete every room and its days" else "Delete all rooms") { if (all) { all = false; a.trail(TrailCmd.Room(RoomCmd.DeleteAll)) } else all = true }
        Spacer(Modifier.height(4.dp))
        Note("Kept on this phone only. Each access point is stored as a code made with a key of this install, never by its name or address.")
    }
}

// ---------------------------------------------------------------- under TRAILS

/** A chip for TRAILS' glass at home: the room the phone is in now (or Home); tap opens ROOMS. Null-safe to call anywhere. */
@Composable
internal fun RoomsNowChip(r: RoomsUi, onClick: () -> Unit) {
    if (!r.atHome) return
    val c = air
    val word = if (r.good && r.on) (r.now ?: "Home") else "Home"
    Row(
        Modifier.heightIn(min = 40.dp).clip(RlShape.sm).background(c.surface).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp)
            .clearAndSetSemantics { contentDescription = "Rooms: the phone is in $word. Opens Rooms." },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(RlShape.lean).background(if (r.now != null) inkOf(r, word) else c.text2))
        Spacer(Modifier.width(8.dp))
        T("Rooms · $word", AirType.label, maxLines = 1)
    }
}

/** Under TRAILS' DAY card at home: the day's rooms as REDLINE segments with times; tap = the times. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoomsStrip(r: RoomsUi, day: LocalDate) {
    if (!r.good || !r.on) return
    val segs = r.segs[day].orEmpty()
    if (segs.isEmpty()) return
    val c = air
    val zone = LocalClock.current.zone
    val tm = rememberTextMeasurer()
    var sel by remember(day, segs) { mutableStateOf<Int?>(null) }
    val inks = segs.map { inkOf(r, it.room) }
    // the span shown: whole hours around the day's first and last room
    val h0 = Instant.ofEpochMilli(segs.first().from).atZone(zone).let { it.toLocalDate().atStartOfDay(zone).plusHours(it.hour.toLong()) }.toInstant().toEpochMilli()
    val h1 = Instant.ofEpochMilli(segs.last().to).atZone(zone).let { z -> z.toLocalDate().atStartOfDay(zone).plusHours((z.hour + if (z.minute > 0 || z.second > 0) 1 else 0).toLong()) }.toInstant().toEpochMilli()
    val span = max(3_600_000L, h1 - h0)
    val talk = "Rooms, where the phone was: " + segs.joinToString("; ") { "${it.room} ${hhmm(it.from, zone)} to ${hhmm(it.to, zone)}" }
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = talk }) {
        RlTitle("Rooms", "where the phone was")
        Spacer(Modifier.height(8.dp))
        val small = AirType.secondary.copy(color = c.text2)
        Canvas(
            Modifier.fillMaxWidth().height(52.dp).pointerInput(segs) {
                detectTapGestures { p ->
                    val k = segs.indexOfFirst { s -> val x0 = (s.from - h0).toFloat() / span * size.width; val x1 = (s.to - h0).toFloat() / span * size.width; p.x in (x0 - 8f)..(x1 + 8f) }
                    sel = if (k < 0 || k == sel) null else k
                }
            },
        ) {
            val bh = 26.dp.toPx()
            drawPath(lean(0f, 0f, size.width - bh * 0.3f, bh), c.surface2)
            segs.forEachIndexed { i, s ->
                val x0 = (s.from - h0).toFloat() / span * size.width
                val w = max(3.dp.toPx(), (s.to - s.from).toFloat() / span * size.width - 2.dp.toPx())
                val path = lean(x0, 0f, max(1f, w - bh * 0.3f), bh)
                drawPath(path, inks[i])
                if (sel == i) drawPath(path, c.text, style = Stroke(2.5.dp.toPx()))
            }
            // the hour marks under the bar: start, middle, end
            val marks = listOf(h0, h0 + span / 2, h0 + span)
            marks.forEachIndexed { k, t ->
                val l = tm.measure(hhmm(t, zone), small)
                val x = (t - h0).toFloat() / span * size.width
                val lx = when (k) { 0 -> 0f; marks.lastIndex -> size.width - l.size.width; else -> x - l.size.width / 2f }
                drawText(l, topLeft = Offset(lx.coerceIn(0f, size.width - l.size.width), bh + 4.dp.toPx()))
            }
        }
        val si = sel
        if (si != null && si in segs.indices) {
            val s = segs[si]
            Spacer(Modifier.height(4.dp))
            T("${s.room}: ${hhmm(s.from, zone)}–${hhmm(s.to, zone)} · ${hoursWords(((s.to - s.from) / 60_000).toInt())}", AirType.bodyStrong)
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            segs.take(10).forEachIndexed { i, s ->
                Row(Modifier.clickable { sel = if (sel == i) null else i }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 16.dp, height = 12.dp).clip(RlShape.lean).background(inks[i]))
                    Spacer(Modifier.width(6.dp))
                    T("${s.room} ${hhmm(s.from, zone)}–${hhmm(s.to, zone)}", AirType.secondary, maxLines = 1)
                }
            }
        }
        if (segs.size > 10) { Spacer(Modifier.height(4.dp)); Note("${segs.size - 10} more stretches: tap the bar for each one's times.") }
    }
}

/** WEEK / MONTH: hours per room per day as stacked slanted bars, with each room's usual. */
@Composable
internal fun RoomsBars(r: RoomsUi, days: List<LocalDate>) {
    if (!r.good || !r.on || days.isEmpty()) return
    val per = days.map { RoomMath.minutes(r.segs[it].orEmpty()) }
    if (per.all { it.isEmpty() }) return
    val c = air
    val tm = rememberTextMeasurer()
    val labels = r.labels.filter { l -> per.any { (it[l] ?: 0) > 0 } } + per.flatMap { it.keys }.filter { it !in r.labels }.distinct()
    val inks = labels.associateWith { inkOf(r, it) }
    val usual = RoomMath.usual(days.map { r.segs[it].orEmpty() })
    val top = max(60, per.maxOf { m -> m.values.sum() })
    val talk = "Hours per room a day, where the phone was: " + days.zip(per).filter { it.second.isNotEmpty() }.joinToString("; ") { (d, m) ->
        "${Fmt.weekday(d)} ${d.dayOfMonth}: " + m.entries.joinToString(", ") { "${it.key} ${hoursWords(it.value)}" }
    }
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = talk }) {
        RlTitle("Rooms", "hours a day, where the phone was")
        Spacer(Modifier.height(8.dp))
        val small = AirType.secondary.copy(color = c.text2)
        Canvas(Modifier.fillMaxWidth().height(150.dp).clearAndSetSemantics { }) {
            val lab = 22.dp.toPx()
            val h = size.height - lab
            val n = days.size
            val pitch = size.width / n
            val bw = (pitch * 0.62f).coerceAtMost(34.dp.toPx())
            for (k in 0 until n) {
                var y = h
                val x = k * pitch + (pitch - bw) / 2f
                for (l in labels) {
                    val m = per[k][l] ?: continue
                    val bh = m.toFloat() / top * (h - 4.dp.toPx())
                    if (bh < 0.5f) continue
                    drawPath(slab(x, y - bh, bw, bh, 4.dp.toPx()), inks[l] ?: c.text2)
                    y -= bh + 1.5.dp.toPx()
                }
                val every = if (n <= 10) 1 else 5
                if (k % every == 0 || k == n - 1 && n <= 10) {
                    val d = days[k]
                    val t = if (n <= 10) Fmt.weekday(d).take(2) else "${d.dayOfMonth}"
                    val l = tm.measure(t, small)
                    drawText(l, topLeft = Offset(k * pitch + (pitch - l.size.width) / 2f, h + 4.dp.toPx()))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        for (l in labels) Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 16.dp, height = 12.dp).clip(RlShape.lean).background(inks[l] ?: c.text2))
            Spacer(Modifier.width(8.dp))
            T(l, AirType.body, Modifier.weight(1f), maxLines = 1)
            val avg = per.map { it[l] ?: 0 }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
            T(usual[l]?.let { "usual ${hoursWords((it * 60).roundToInt())} a day" } ?: avg?.let { "${hoursWords(it)} a day so far" } ?: "", AirType.secondary, color = c.text2, maxLines = 1)
        }
    }
}

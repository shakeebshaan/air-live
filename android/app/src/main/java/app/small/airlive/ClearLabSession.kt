package app.small.airlive

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hotel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Air Live 4.1 fork B screens: A10 session (with A17's ghost of the last session with the same tag), A11 the Rockport
 * walk test, A19 the fall-asleep timer, A17 yesterday's line on Heart now, A14 heart drift on Workouts and A19's row on
 * Last night. Heart values from the band only; every worked-out number carries its (i).
 */

// ---------------------------------------------------------------- shared

@Composable
private fun SbGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable
private fun SbSub(text: String) = T(text, AirType.titleS, Modifier.padding(top = 16.dp, bottom = 8.dp))

private fun sbCap(s: String) = s.replaceFirstChar { it.uppercase() }

/** Seconds from Start as a chart word ("−2:30", "0:00", "12:10"). */
internal fun sbOffset(s: Int): String = (if (s < 0) "−" else "") + TrackMath.clock(abs(s).toLong())

/** A one-line text field (a tag, a weight). */
@Composable
private fun SbField(value: String, onChange: (String) -> Unit, label: String, number: Boolean, modifier: Modifier = Modifier) {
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
        )
    }
}

/** Earlier results of [key]: every kept one except those this run just kept. */
private fun sbPrior(s: UiState, key: String): List<Double> = s.lab.of(key).filter { r -> s.lab.justKept.none { it == r } }.map { it.value }

/** The tone against your own earlier results: the median of 3 or more, [lowerBetter] says which way is good. */
private fun sbVsUsual(v: Double, past: List<Double>, unit: String, lowerBetter: Boolean, dec: Int = 0): Pair<String, Tone?> {
    val med = sbMedian(past) ?: return "Your usual shows after 3 results (${past.size} so far)." to null
    val d = v - med
    val word = Fmt.num(abs(d), dec)
    if (abs(d) < (if (dec == 0) 0.5 else 0.05)) return "The same as your usual (${Fmt.num(med, dec)} $unit)" to Tone.NEUTRAL
    val better = if (lowerBetter) d < 0 else d > 0
    return "$word $unit ${if (d < 0) "lower" else "higher"} than your usual (${Fmt.num(med, dec)} $unit, the middle of ${past.size})" to
        (if (better) Tone.GOOD else Tone.NEUTRAL)
}

// ---------------------------------------------------------------- A10 session (+ A17 ghost of the last same tag)

private fun sessionInfo(r: SessionRec?, ghost: SessionRec?) = InfoText(
    "Your heart before, during and after anything you tag.",
    "Before = the band's readings in the ${SessionTest.BEFORE_S / 60} minutes before Start. During = Start to End. After = " +
        "the ${SessionTest.AFTER_S / 60} minutes after End. Back to before = seconds after End until the 30-second average is within " +
        "${SessionTest.BACK_BPM} bpm of the before average. The chart shows 10-second averages (1-minute ones for sessions over an hour). " +
        "The ghost line is your last session with the same tag, lined up from its Start." +
        (r?.let { x ->
            " This one: " + listOfNotNull(
                x.before?.let { "before $it bpm" }, "during ${x.during} bpm (top ${x.peak})", x.after?.let { "after $it bpm" },
                x.backS?.let { "back to before in ${sbMinSec(it)}" },
            ).joinToString(", ") + "."
        } ?: "") +
        (if (r != null && ghost != null) " Your last ${ghost.tag}: during ${ghost.during} bpm." else ""),
    "Heart rate: your band, live. The rest: worked out on this phone.",
    "Compare a tag with itself: the same thing at a lower heart rate, or a quicker way back, usually means it got easier for you.",
)

@Composable
fun SessionScreen(s: UiState) {
    val a = LocalActs.current
    val tags = sessionTags(s.lab.prefs)
    var tag by remember { mutableStateOf(s.lab.prefs[SessionTest.PREF_TAG]?.let { SessionTest.clean(it) }?.takeIf { it.isNotEmpty() } ?: tags.first()) }
    var typed by remember { mutableStateOf("") }
    val shown = (s.lab.run as? SessionRun)?.takeIf { it.kind == "session" }
    val sessions = sessionsOf(s.lab.results)
    LabFrame(
        "session", s, sessionInfo(shown?.rec, shown?.ghost),
        startArg = { tag }, startLabel = "Start: $tag",
        intro = {
            SbSub("Tag")
            ChoiceChips(tags.map { sbCap(it) }, tags.indexOfFirst { it.equals(tag, ignoreCase = true) }) {
                tag = tags[it]
                a.lab(LabCmd.Pref(SessionTest.PREF_TAG, tags[it]))
            }
            SbGap(8)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SbField(typed, { typed = it.take(24) }, "Or type your own tag", number = false, modifier = Modifier.weight(1f))
                TonalButton("Use") {
                    val c = SessionTest.clean(typed)
                    if (c.isNotEmpty()) {
                        val own = s.lab.prefs[SessionTest.PREF_TAGS].orEmpty().split('|').filter { it.isNotBlank() }
                        if (own.none { it.equals(c, ignoreCase = true) } && SessionTest.TAGS.none { it.equals(c, ignoreCase = true) })
                            a.lab(LabCmd.Pref(SessionTest.PREF_TAGS, (own + c).takeLast(8).joinToString("|")))
                        a.lab(LabCmd.Pref(SessionTest.PREF_TAG, c))
                        tag = c
                        typed = ""
                    }
                }
            }
            SbGap(8)
            val last = sessions.lastOrNull { it.tag.equals(tag, ignoreCase = true) }
            Note(
                if (last != null) "Your last “$tag” (${labWhen(last.t)}) runs beside this one as a faint ghost line."
                else "Your first “$tag”: the next one gets this one as its ghost line.",
            )
            Note("The ${SessionTest.BEFORE_S / 60} minutes before Start come from the band's last readings. End keeps reading for ${SessionTest.AFTER_S / 60} minutes after; the screen can go off.")
        },
        live = { r -> SessionLive(r as? SessionRun ?: SessionRun()) },
        result = { r -> SessionResult(r as? SessionRun ?: SessionRun()) },
        below = { SessionHistory(sessions, shown?.tag ?: tag, s.out.effort.added) },
    )
}

@Composable
private fun SessionLive(r: SessionRun) {
    val a = LocalActs.current
    if (r.phase == 0) {
        ValueUnit(TrackMath.clock(r.elapsedS.toLong()), "during “${r.tag}”", AirType.numL)
        SbGap(4)
        T(r.bpm?.let { "$it bpm now" } ?: "Waiting for the band…", AirType.bodyStrong)
        r.ghostNow?.let { (m, d) ->
            SbGap(8)
            ToneLine(
                if (d == 0) "The same as your last ${r.tag} at minute $m"
                else "${abs(d)} bpm ${if (d < 0) "lower" else "higher"} than your last ${r.tag} at minute $m",
                if (d < 0) Tone.GOOD else Tone.NEUTRAL,
            )
        }
        SbGap()
        FilledButton("End: read 5 more minutes", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act(SessionTest.END)) }
        SbGap(4)
        Note("End starts the 5 minutes after. Stop ends it all now (no after part).")
    } else {
        ValueUnit(TrackMath.clock((SessionTest.AFTER_S - r.sinceEndS).coerceAtLeast(0).toLong()), "of the after part left", AirType.numL)
        SbGap(8)
        ProgressBar(r.sinceEndS / SessionTest.AFTER_S.toFloat())
        SbGap(8)
        T(r.bpm?.let { "$it bpm now" } ?: "Waiting for the band…", AirType.bodyStrong)
        Note("Stay as you are while your heart comes back.")
    }
    r.rec?.let { SbGap(); SessionChart(it, r.ghost) }
}

@Composable
private fun SessionResult(r: SessionRun) {
    val rec = r.rec
    if (rec == null) {
        ToneLine("No band reading came during the session: nothing kept.", Tone.WATCH)
        return
    }
    if (!r.kept) {
        ToneLine("Under ${SessionTest.MIN_S} s or under 20 band readings during it: nothing kept.", Tone.WATCH)
        SbGap(8)
    }
    ValueUnit("${rec.during}", "bpm during “${rec.tag}”", AirType.numL)
    r.ghost?.let { g ->
        val d = rec.during - g.during
        ToneLine(
            if (d == 0) "The same as your last ${g.tag} (${labWhen(g.t)})" else "${abs(d)} bpm ${if (d < 0) "lower" else "higher"} than your last ${g.tag} (${labWhen(g.t)}, ${g.during} bpm)",
            if (d < 0) Tone.GOOD else Tone.NEUTRAL,
        )
    }
    SbGap()
    ValueRows(
        listOfNotNull(
            Triple("Before", "the ${SessionTest.BEFORE_S / 60} minutes before Start", rec.before?.let { "$it bpm" } ?: "–"),
            Triple("During", sbMinSec(rec.durS), "${rec.during} bpm"),
            Triple("Highest during", null, "${rec.peak} bpm"),
            Triple("After", if (rec.afterS > 0) "the ${sbMinSec(rec.afterS)} after End" else "Stopped: no after part", rec.after?.let { "$it bpm" } ?: "–"),
            Triple("Back to before", "within ${SessionTest.BACK_BPM} bpm of before", rec.backS?.let { sbMinSec(it) } ?: if (rec.before == null) "–" else "Not within the after part"),
        ),
    )
    SbGap()
    SessionChart(rec, r.ghost)
    SbGap(8)
    LabWorkedOut(sessionInfo(rec, r.ghost))
}

@Composable
private fun SessionChart(rec: SessionRec, ghost: SessionRec?) {
    if (rec.curve.size < 2) return
    var sel by remember(rec.t, rec.curve.size) { mutableStateOf<Int?>(null) }
    val n = rec.curve.size
    val offs = (0 until n).map { rec.offsetOf(it) }
    val ghostVals = ghost?.let { g -> offs.map { o -> g.valueAt(o + rec.stepS / 2.0)?.toDouble() } }?.takeIf { v -> v.any { it != null } }
    val words = offs.mapIndexed { k, o ->
        when {
            k < rec.nb -> "${sbOffset(o)} before Start"
            k < rec.nb + rec.nd -> "${sbOffset(o)} from Start"
            else -> "${sbOffset(o - rec.durS)} after End"
        }
    }
    // Start and End always named; the two ends only where they do not crowd them
    val must = listOfNotNull((rec.nb to "Start").takeIf { rec.nb in 1 until n }, (rec.nb + rec.nd to "End").takeIf { rec.na > 0 })
    val ends = listOf(0 to sbOffset(offs[0]), (n - 1) to sbOffset(offs[n - 1] + rec.stepS)).filter { e -> must.none { abs(it.first - e.first) < n / 5 } }
    val ticks = (must + ends).sortedBy { it.first }
    AirChart(
        ChartData(
            ChartKind.LINE, rec.curve.map { it?.toDouble() }, words, ticks, "bpm", { Fmt.bpm(it) },
            "Your heart before, during and after ${rec.tag}: ${rec.before?.let { "$it before, " } ?: ""}${rec.during} during" +
                (rec.after?.let { ", $it after" } ?: "") + " beats per minute." + (ghost?.let { " The ghost line is your last ${it.tag}." } ?: ""),
            prev = ghostVals, shade = if (rec.nd > 0) listOf(rec.nb until rec.nb + rec.nd) else emptyList(),
        ),
        sel, { sel = it }, plot = 180.dp,
    )
    SbGap(8)
    Legend(listOfNotNull(air.series to "This session", ghost?.takeIf { ghostVals != null }?.let { g -> air.seriesPrev to "Last ${g.tag}, ${labWhen(g.t)}" }), dashedLast = ghostVals != null)
    Note("Shaded: during. Before and after are either side.")
}

@Composable
private fun SessionHistory(all: List<SessionRec>, tag: String, added: Set<Long> = emptySet()) {
    Section("Your sessions") {
        if (all.isEmpty()) { EmptyBlock("Your sessions show here after the first one."); return@Section }
        val same = all.filter { it.tag.equals(tag, ignoreCase = true) }
        if (same.size >= 2) {
            T("Every “$tag”", AirType.titleS)
            SbGap(8)
            var sel by remember(tag, same.size) { mutableStateOf<Int?>(null) }
            val today = LocalDate.now(LocalClock.current)
            val dates = same.map { Instant.ofEpochMilli(it.t).atZone(heartZone).toLocalDate() }
            val before = same.map { it.before?.toDouble() }
            AirChart(
                ChartData(
                    ChartKind.LINE, same.map { it.during.toDouble() }, dates.map { Fmt.date(it, today) }, dayTicks(dates, today), "bpm", { Fmt.bpm(it) },
                    "Your heart during each of ${same.size} ${tag} sessions, oldest first; the newest ${same.last().during} beats per minute.",
                    prev = before.takeIf { b -> b.any { it != null } },
                ),
                sel, { sel = it }, plot = 140.dp,
            )
            SbGap(8)
            Legend(listOfNotNull(air.series to "During", (air.seriesPrev to "Before").takeIf { before.any { it != null } }), dashedLast = before.any { it != null })
            SbGap()
        }
        RowGroup {
            all.takeLast(8).reversed().forEachIndexed { i, r ->
                if (i > 0) Divider()
                ListRow(
                    sbCap(r.tag),
                    // 4.11 Y7: a session picked afterwards on the day's heart line says so
                    listOfNotNull(labWhen(r.t), sbMinSec(r.durS), r.before?.let { "from $it bpm" }, r.backS?.let { "back in ${sbMinSec(it)}" }, if (r.t in added) "added afterwards" else null).joinToString(" · "),
                    value = "${r.during} bpm",
                )
            }
        }
    }
}

// ---------------------------------------------------------------- A11 the fitness walk test (Rockport)

private fun walkInfo(r: WalkRun?) = InfoText(
    "An estimate of your VO2 max (how much oxygen your body can use) from one fast walk of 1.6 km.",
    "The Rockport 1-mile walk test (published 1987): VO2 max = 132.853 − 0.0769 × weight in pounds − 0.3877 × age " +
        "+ 6.315 (male) − 3.2649 × minutes for the mile − 0.1565 × heart rate at the end. The mile is timed from this phone's GPS " +
        "(fixes of 20 m or better; none counted across a gap over 10 s) and the end heart rate is the band's average over the last 15 s." +
        (if (r?.vo2 != null && r.finishS != null) " This walk: ${Fmt.num(r.finishS / 60.0, 2)} min, ${r.endBpm} bpm at the end, " +
            "${r.kg?.let { Fmt.kg(it) }}, age ${r.age}, ${if (r.male == true) "male" else "female"} = ${Fmt.num(r.vo2, 1)} ml/kg/min." else "") +
        " The formula's typical error is about ±${WalkTest.SEE.toInt()} ml/kg/min.",
    "Distance and time: this phone's GPS. Heart rate: your band. Weight: your band's newest, else the one you typed.",
    "Walk as fast as you can without running, on flat ground. Compare with your own earlier walks; the band's figure is worked out another way.",
)

@Composable
fun WalkScreen(s: UiState) {
    val a = LocalActs.current
    val band = WalkTest.bandWeight(s)
    val typedPref = s.lab.prefs[WalkTest.PREF_KG]
    var typed by remember { mutableStateOf(typedPref.orEmpty()) }
    val kg = WalkTest.weight(s, typedPref)
    val male = WalkTest.sexOf(s.lab.prefs[WalkTest.PREF_SEX])
    // round 6 C-147: GPS measures the walk: Location allowed (precise) and switched on, said before Start, never after 2 minutes
    val locPerm = PermLogic.status(Perm.LOCATION, s.setup.snap)
    val locAllowed = locPerm == PermStatus.ON || locPerm == PermStatus.NOT_NEEDED
    // a render with no location service (previews, tests) cannot say: not refused here, Start still checks it (Lab.kt)
    val locOn = LocalInspectionMode.current || RoomWifi.locationOnOrNull(androidx.compose.ui.platform.LocalContext.current) ?: true
    val locRefused = LabGate.refusal("walk", false, true, locAllowed, locOn)
    val blocked = when {
        locRefused != null -> locRefused
        s.age == null -> "Set your age first (Settings > Your body and goals): the formula needs it."
        s.age !in 20..69 -> "The formula was built on adults 20 to 69, so it cannot give a result at ${s.age}."
        kg == null -> "Type your weight above to start."
        male == null -> "Choose the formula's sex above to start."
        else -> null
    }
    val shown = (s.lab.run as? WalkRun)
    LabFrame(
        "walk", s, walkInfo(shown), blocked = blocked, startLabel = "Start: wait for GPS",
        intro = {
            if (!locAllowed) { NeedsBlock(Perm.LOCATION); SbGap(12) }
            SbSub("What the formula needs")
            ValueRows(listOf(Triple("Age", "Settings > Your body and goals", s.age?.let { "$it" } ?: "Not set")))
            SbGap(8)
            if (band != null) ValueRows(listOf(Triple("Weight", "From your band" + (band.second?.let { ", ${Fmt.date(it, LocalDate.now(LocalClock.current))}" } ?: ""), Fmt.kg(band.first))))
            else SbField(typed, { v ->
                typed = v.take(6)
                val x = v.replace(',', '.').toDoubleOrNull()?.takeIf { it in 25.0..300.0 }
                a.lab(LabCmd.Pref(WalkTest.PREF_KG, x?.let { String.format(Locale.US, "%.1f", it) }))
            }, "Your weight in kg (your band has none)", number = true)
            SbGap(8)
            T("Sex (the formula has a term for it)", AirType.secondary, color = air.text2)
            SbGap(4)
            ChoiceChips(listOf("Male", "Female"), when (male) { true -> 0; false -> 1; null -> -1 }) {
                a.lab(LabCmd.Pref(WalkTest.PREF_SEX, if (it == 0) "m" else "f"))
            }
            SbGap(8)
            Note("Outside, on flat ground. After Start, wait for “Go”: then walk 1.6 km as fast as you can without running. The phone speaks “Done” at 1.6 km.")
        },
        live = { r -> WalkLive(r as? WalkRun ?: WalkRun()) },
        result = { r -> WalkResult(r as? WalkRun ?: WalkRun(), s) },
    )
}

@Composable
private fun WalkLive(r: WalkRun) {
    if (r.phase == 0) {
        ValueUnit(r.accM?.let { "±${it.roundToInt()}" } ?: "–", "m GPS", AirType.numL)
        SbGap(4)
        ToneLine("Waiting for a GPS fix of ${WalkTest.ACC_M.toInt()} m or better: stand in the open. “Go” comes when it is good.", null)
        return
    }
    val km = String.format(Locale.US, "%.2f", r.metres / 1000)
    ValueUnit(km, "of 1.61 km", AirType.numL)
    SbGap(8)
    ProgressBar((r.metres / WalkTest.MILE_M).toFloat())
    SbGap(8)
    ValueRows(
        listOf(
            Triple("Time", null, TrackMath.clock(r.secs.toLong())),
            Triple("Heart", "your band", r.bpm?.let { "$it bpm" } ?: "–"),
            Triple("GPS", "fixes of ${WalkTest.ACC_M.toInt()} m or better count", r.accM?.let { "±${it.roundToInt()} m" } ?: "–"),
        ),
    )
    if (r.lostNow) { SbGap(8); ToneLine("GPS lost you: this walk can no longer give a result. Stop and try again in the open.", Tone.WATCH) }
}

@Composable
private fun WalkResult(r: WalkRun, s: UiState) {
    val v = r.vo2
    if (v == null) {
        ToneLine(r.why ?: "No result.", Tone.WATCH)
        if (r.finishS != null) { SbGap(8); ValueRows(listOf(Triple("1.6 km in", null, TrackMath.clock(r.finishS.toLong())))) }
        return
    }
    ValueUnit(Fmt.num(v, 1), "ml/kg/min", AirType.numL)
    val (line, tone) = sbVsUsual(v, sbPrior(s, WalkTest.KEY), "ml/kg/min", lowerBetter = false, dec = 1)
    ToneLine(line, tone)
    WalkTest.bandVo2(s)?.let { (b, d) ->
        SbGap(4)
        val diff = v - b
        ToneLine(
            "Your band says ${Fmt.num(b, 1)}" + (d?.let { " (${Fmt.date(it, LocalDate.now(LocalClock.current))})" } ?: "") +
                ": this walk is ${Fmt.num(abs(diff), 1)} ${if (diff < 0) "lower" else "higher"}, " +
                    (if (abs(diff) <= WalkTest.SEE) "within" else "more than") + " the formula's usual error (±${WalkTest.SEE.toInt()}).",
            null,
        )
    }
    SbGap()
    ValueRows(
        listOfNotNull(
            r.finishS?.let { Triple("1.6 km in", null, TrackMath.clock(it.toLong())) },
            r.endBpm?.let { Triple("Heart at the end", "your band, last 15 s", "$it bpm") },
            r.kg?.let { Triple("Weight", null, Fmt.kg(it)) },
            r.age?.let { Triple("Age", null, "$it") },
            Triple("Sex used", null, if (r.male == true) "Male" else "Female"),
        ),
    )
    SbGap(8)
    LabWorkedOut(walkInfo(r))
}

// ---------------------------------------------------------------- A19 the fall-asleep timer

private fun asleepInfo(r: AsleepRun?) = InfoText(
    "How long your heart takes to settle to a sleeping level after you lie down.",
    "The sleeping level is your band's resting heart rate${r?.level?.let { " ($it bpm)" } ?: ""}. Each minute's average of the band's " +
        "readings (20 or more) makes a 5-minute rolling average; the timer stops at the first minute that average is at or below the level " +
        "and then stays within ${AsleepTest.SLACK} bpm above it for ${AsleepTest.HOLD} more minutes." +
        (r?.settled?.takeIf { r.confirmed }?.let { " Tonight: settled at minute $it." } ?: "") +
        " It is a heart number, not a measure of sleep itself.",
    "Heart rate: your band, live (the link stays on, which costs band battery). The timing: worked out on this phone.",
    "Compare night with night: a quicker settle often follows a calm evening; caffeine, alcohol or a late meal can slow it.",
)

@Composable
fun AsleepScreen(s: UiState) {
    val level = AsleepTest.bandRest(s)
    val shown = s.lab.run as? AsleepRun
    LabFrame(
        "asleep", s, asleepInfo(shown), blocked = if (level == null) "Your band has no resting heart rate yet: it is the sleeping level this timer waits for." else null,
        intro = {
            level?.let { SbGap(8); ValueRows(listOf(Triple("Your sleeping level", "your band's resting heart rate", "$it bpm"))) }
            SbGap(8)
            Note("Lie down, press Start and leave the phone on the bed. The band link stays on until your heart settles (at most ${AsleepTest.MAX_MIN + AsleepTest.HOLD} minutes), which costs band battery. Turn the screen off with the power button: the timer goes on.")
        },
        live = { r -> AsleepBody(r as? AsleepRun ?: AsleepRun(), live = true) },
        result = { r -> AsleepBody(r as? AsleepRun ?: AsleepRun(), live = false, prior = sbPrior(s, AsleepTest.KEY)) },
    )
}

@Composable
private fun AsleepBody(r: AsleepRun, live: Boolean, prior: List<Double> = emptyList()) {
    val level = r.level
    if (live) {
        ValueUnit(TrackMath.clock(r.elapsedS.toLong()), "in bed", AirType.numL)
        SbGap(4)
        T(listOfNotNull(r.bpm?.let { "$it bpm now" }, r.roll?.let { "5-minute average $it" }).joinToString(" · ").ifEmpty { "Waiting for the band…" }, AirType.bodyStrong)
        SbGap(4)
        val st = r.settled
        ToneLine(
            when {
                level == null -> "No sleeping level."
                st != null -> "Reached $level bpm at minute $st; holding (${(r.mins.size - st).coerceIn(0, AsleepTest.HOLD)} of ${AsleepTest.HOLD} min)"
                else -> "Waiting for the 5-minute average to reach $level bpm"
            },
            null,
        )
    } else {
        if (!r.confirmed || r.settled == null) {
            ToneLine(r.why ?: "Nothing kept.", Tone.WATCH)
        } else {
            ValueUnit("${r.settled}", "min to settle", AirType.numL)
            val (line, tone) = sbVsUsual(r.settled.toDouble(), prior, "min", lowerBetter = true)
            ToneLine(line, tone)
        }
    }
    if (r.mins.size >= 2 && level != null) {
        SbGap()
        var sel by remember(r.mins.size) { mutableStateOf<Int?>(null) }
        val n = r.mins.size
        val step = maxOf(1, (n + 4) / 5)
        AirChart(
            ChartData(
                ChartKind.LINE, r.mins.map { it?.toDouble() }, (0 until n).map { "minute ${it + 1}" },
                (0 until n step step).map { it to "${it + 1} min" }, "bpm", { Fmt.bpm(it) },
                "Your heart each minute in bed against your sleeping level of $level beats per minute" + (r.settled?.let { "; it reached it at minute $it." } ?: "."),
                goal = level.toDouble(), goalLabel = "$level", marks = listOfNotNull(r.settled?.let { (it - 1).coerceIn(0, n - 1) to "Settled" }),
            ),
            sel, { sel = it }, plot = 160.dp,
        )
        SbGap(4)
        Note("Each minute's average from your band; the line is your sleeping level.")
    }
    if (!live) { SbGap(8); LabWorkedOut(asleepInfo(r)) }
}

/** A19: Last night > Later: the timer's row and its last results. */
@Composable
fun AsleepSection(s: UiState) {
    val nav = LocalNav.current
    val all = s.lab.of(AsleepTest.KEY)
    val last = all.lastOrNull()
    Section("Fall-asleep timer") {
        RowGroup {
            ListRow(
                "Fall-asleep timer",
                last?.let { "${labWhen(it.t)} · how long your heart took to settle" } ?: "How long your heart takes to settle in bed",
                Icons.Rounded.Hotel, value = last?.let { "${it.value.roundToInt()} min" }, chevron = true,
            ) { nav.open("test:asleep") }
        }
        SbGap(8)
        if (all.size >= 2) {
            val mid = sbMedian(all.map { it.value })
            Note("${all.size} nights timed" + (mid?.let { "; your usual ${it.roundToInt()} min" } ?: "") + ". Start it in bed; the band link stays on, which costs band battery.")
        } else Note("Start it when you lie down; the band link stays on until your heart settles, which costs band battery.")
    }
}

// ---------------------------------------------------------------- A17 ghost heart on Heart now

/**
 * Round 6 C-53 (a): the ghost line's hours for [day] from that day's own minutes only ([dayMinutes]: the merged day when it
 * is [day]'s, else the band's read of [day]), put back on the lived day's midnight for [sbHourly]; none = all null.
 */
internal fun ghostHours(s: UiState, day: LocalDate, hour: Int): List<Double?> {
    val m = dayMinutes(s, day)?.first ?: return List(24) { null }
    val off = DayClock.padOff(day, heartZone)
    return sbHourly(if (off > 0) List<Int?>(off) { null } + m else m, hour)
}

/** A17: inside Heart now > Now against your usual, under its chart: yesterday's line, and a running session's ghost. */
@Composable
fun GhostLine(s: UiState) {
    val nav = LocalNav.current
    val ins = s.insight ?: return
    val hour = heartNowAt(s).atZone(heartZone).hour
    // round 6 C-53 (a): the day on view's own minutes (never yesterday's as today's after midnight) against the day before it
    val day = heartToday(s)
    val today = ghostHours(s, day, hour)
    val yest = ins.profiles[day.minusDays(1)]?.hr.orEmpty().let { y -> (0..23).map { y.getOrNull(it) } }
    SbSub(if (s.past) "Against the day before" else "Against yesterday")
    if (yest.none { it != null }) {
        Note(if (s.past) "The day before has no band minutes on this phone." else "Yesterday's line shows once your band's minutes for yesterday are on this phone.")
    } else {
        val gap = ghostGap(today, yest, hour)
        if (gap != null) {
            val (h, d) = gap
            val at = String.format(Locale.US, "%02d:00", h)
            ToneLine(
                if (d == 0) "The same as ${if (s.past) "the day before" else "yesterday"} at $at"
                else "${abs(d)} bpm ${if (d < 0) "lower" else "higher"} than ${if (s.past) "the day before" else "yesterday"} at $at",
                null,
            )
            SbGap(8)
        }
        var sel by remember(hour) { mutableStateOf<Int?>(null) }
        AirChart(
            ChartData(
                ChartKind.LINE, today, (0..23).map { String.format(Locale.US, "%02d:00", it) },
                listOf(0 to "00:00", 6 to "06:00", 12 to "12:00", 18 to "18:00"), "bpm", { Fmt.bpm(it) },
                "Today's heart rate by hour against yesterday's faint line." + (gap?.let { " At ${it.first}:00, ${Fmt.change(it.second.toDouble())} beats per minute." } ?: ""),
                prev = yest,
            ),
            sel, { sel = it }, plot = 120.dp,
        )
        SbGap(8)
        Legend(listOf(air.series to if (s.past) "That day" else "Today", air.seriesPrev to if (s.past) "The day before" else "Yesterday"), dashedLast = true)
    }
    // A17 as its idea has it: a running session plays the last one with the same tag as a ghost
    val run = (s.lab.run as? SessionRun)?.takeIf { s.lab.running && !s.past }
    run?.ghostNow?.let { (m, d) ->
        SbGap(8)
        ToneLine("Session “${run.tag}”: " + if (d == 0) "the same as your last one at minute $m" else "${abs(d)} bpm ${if (d < 0) "lower" else "higher"} than your last one at minute $m", if (d < 0) Tone.GOOD else Tone.NEUTRAL)
        TextButton("Open the session") { nav.open("test:session") }
    }
    SbGap(8)
}

// ---------------------------------------------------------------- A14 heart drift on Workouts

private fun driftInfo(d: DriftResult?) = InfoText(
    "How much your heart rate crept up at the same speed through a steady walk or run.",
    "From a recording with your band linked: the first ${Drift.SKIP} minutes are left out as warm-up, then the longest steady stretch " +
        "(${Drift.MIN_MIN} minutes or more; a band reading most seconds, no stop or GPS gap, the fastest minute at most 20 % faster than the slowest) " +
        "is split in two halves. Drift = heartbeats per metre in the second half against the first. Left out when the halves' speeds differ by over " +
        "5 % or their hills differ by over ${Drift.HILL_M.toInt()} m, since speed or hills would change the heart rate too." +
        (d?.takeIf { it.pct != null && it.a != null && it.b != null }?.let { x ->
            " This one: ${Fmt.num(x.a!!.bpm)} bpm at ${Fmt.pace(1000 / x.a.speed)} then ${Fmt.num(x.b!!.bpm)} bpm at ${Fmt.pace(1000 / x.b.speed)} = ${Fmt.change(x.pct!!, 1)} %."
        } ?: ""),
    "Heart rate: your band during the recording. Distance, speed and hills: this phone's GPS.",
    "Under 5 % is what endurance coaches read as a well-paced, steady effort; a larger creep points to heat, thirst or tiredness.",
)

private class DriftPick(val t: Long, val label: String, val pts: List<Pt>)

@Composable
fun DriftSection(s: UiState) {
    val a = LocalActs.current
    val inspect = LocalInspectionMode.current
    val today = LocalDate.now(LocalClock.current)
    val ws = (s.history?.workouts.orEmpty() + s.day?.workouts.orEmpty()).distinctBy { it.start }
    val picks = remember(s.workoutTracks, s.track, s.shownSession, s.recording, ws) {
        val out = ArrayList<DriftPick>()
        for ((t, pts) in s.workoutTracks) {
            val w = ws.firstOrNull { it.start.toEpochMilli() == t }
            out += DriftPick(t, w?.let { it.title?.takeIf { x -> x.isNotBlank() } ?: sbCap(it.type.lowercase().replace('_', ' ')) } ?: "Workout", pts)
        }
        val shownAt = s.shownSession
        if (!s.recording && shownAt != null && s.track.size >= 2) {
            val end = s.track.last().t
            if (s.workoutTracks.keys.none { it in shownAt..end }) out += DriftPick(shownAt, "Recording", s.track)
        }
        out.sortedByDescending { it.t }
    }
    Section("Heart drift", driftInfo(null)) {
        if (picks.isEmpty()) {
            EmptyBlock("Shows for a walk or run of ${Drift.SKIP + Drift.MIN_MIN} minutes or more recorded under Record a route while your band was linked.")
            return@Section
        }
        var k by remember(picks.size) { mutableStateOf(0) }
        val zone = heartZone
        fun word(p: DriftPick): String {
            val z = Instant.ofEpochMilli(p.t).atZone(zone)
            return "${p.label}, ${Fmt.date(z.toLocalDate(), today)} ${Fmt.clock(z.toLocalTime())}"
        }
        if (picks.size > 1) { ChoiceChips(picks.take(6).map { word(it) }, k) { k = it }; SbGap(8) }
        val p = picks[k.coerceIn(0, picks.lastIndex)]
        if (picks.size == 1) { T(word(p), AirType.bodyStrong); SbGap(8) }
        val d = remember(p.t, p.pts.size) { Drift.of(p.pts) }
        val pct = d.pct
        if (pct != null && !inspect) LaunchedEffect(p.t, pct) { a.lab(LabCmd.Keep(LabResult(p.t, Drift.KEY, pct, d.extra()))) }
        if (pct != null) {
            ValueUnit(Fmt.change(pct, 1), "%", AirType.numL)
            ToneLine(
                when {
                    pct < 5 -> "Steady: your heart rate held at the same speed"
                    pct < 10 -> "Some creep: heat, thirst or tiredness may have played a part"
                    else -> "A large creep: heat, thirst or tiredness likely played a part"
                },
                when { pct < 5 -> Tone.GOOD; pct < 10 -> Tone.NEUTRAL; else -> Tone.WATCH },
            )
        } else ToneLine(d.why ?: "No result.", Tone.WATCH)
        if (d.a != null && d.b != null) {
            SbGap()
            ValueRows(
                listOfNotNull(
                    Triple("Steady stretch", "minutes from the start", "${d.fromMin}–${d.toMin}"),
                    Triple("First half", Fmt.pace(1000 / d.a.speed), "${Fmt.num(d.a.bpm)} bpm"),
                    Triple("Second half", Fmt.pace(1000 / d.b.speed), "${Fmt.num(d.b.bpm)} bpm"),
                    d.mPerBeat?.let { Triple("Metres a heartbeat", "the whole stretch", Fmt.num(it, 2) + " m") },
                ),
            )
        }
        if (d.perMin.size >= 2) {
            SbGap()
            var sel by remember(p.t) { mutableStateOf<Int?>(null) }
            val n = d.perMin.size
            val step = maxOf(1, (n + 4) / 5)
            AirChart(
                ChartData(
                    ChartKind.LINE, d.perMin, (0 until n).map { "minute ${d.fromMin + it + 1}" }, (0 until n step step).map { it to "${d.fromMin + it}" },
                    "beats per 100 m", { Fmt.num(it, 1) },
                    "Heartbeats per 100 metres in each minute of the steady stretch, minutes ${d.fromMin} to ${d.toMin}.",
                ),
                sel, { sel = it }, plot = 140.dp,
            )
            SbGap(4)
            Note("Beats per 100 m each minute: a line that climbs is the drift.")
        }
        SbGap(8)
        WorkedOut(driftInfo(d))
    }
    if (s.lab.of(Drift.KEY).isNotEmpty()) LabHistory(Drift.KEY, s, "Heart drift, every workout")
}

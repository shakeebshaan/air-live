package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.text.drawText
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 4.0 CLEAR, fork A: the Heart details (IA.md 3): readiness, Heart now, HRV, stress, recovery, fitness, heart alerts and
 * your heart in your day. Resting heart rate is the number detail pattern itself (ClearToday.kt dispatches it).
 */

// ---------------------------------------------------------------- shared pieces

/** A chart in a panel that keeps its own scrub (tap or drag reads a slot). */
@Composable
internal fun HeartScrubChart(d: ChartData, plot: Dp = 200.dp) {
    var sel by remember(d.values.size, d.summary) { mutableIntStateOf(-1) }
    Panel { AirChart(d, sel.takeIf { it in d.values.indices }, { sel = it }, plot = plot) }
}

/** Hour ticks every 6 hours over 24 slots. */
private val HOUR_TICKS = listOf(0 to "00:00", 6 to "06:00", 12 to "12:00", 18 to "18:00")
private fun hourWord(h: Int) = String.format(Locale.US, "%02d:00", h)

private fun heartCap(t: String) = t.replaceFirstChar { it.uppercase() }

/** A row with a value between − and +; at a large font scale the stepper sits under the words. */
@Composable
private fun StepRow(title: String, sub: String?, value: String, icon: ImageVector?, minus: () -> Unit, plus: () -> Unit) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    val stepper: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "Less $title", air.accent, minus)
            T(value, AirType.bodyStrong, Modifier.widthIn(min = 72.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "More $title", air.accent, plus)
        }
    }
    if (!stacked) ListRow(title, sub, icon, trailing = { stepper() })
    else Column(Modifier.fillMaxWidth()) {
        ListRow(title, sub, icon)
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) { stepper() }
    }
}

/** "History" over the number detail pattern that follows a screen's own sections (NumberDetail's titled = true). */
@Composable
private fun HistoryLabel() = T("History", AirType.titleM, Modifier.padding(top = 8.dp))

/**
 * Round 7 P-112: "This morning · Worked out on this phone (i)": when a number is from and how it is worked out, one line
 * (each part in the app's language); the (i) opens how.
 */
@Composable
private fun WorkedOutFrom(lead: String, info: InfoText) {
    val nav = LocalNav.current
    val w = LocalWords.current
    fun said(x: String) = w?.get(x) ?: x
    Row(
        Modifier.heightIn(min = Space.target).clickable(onClickLabel = "How it is worked out", role = androidx.compose.ui.semantics.Role.Button) { nav.info(info) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Note(said(lead) + " · " + said("Worked out on this phone"), Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(6.dp))
        androidx.compose.material3.Icon(Icons.Rounded.Info, "How it is worked out", Modifier.size(20.dp), tint = air.text2)
    }
}

private fun rWords(r: Double?, over: String): String? = r?.let {
    when {
        abs(it) < 0.3 -> "No clear link with your heart rate"
        it > 0 -> "More goes with a higher heart rate"
        else -> "More goes with a lower heart rate"
    } + " (r = ${Fmt.num(it, 2)} over $over, worked out on this phone)."
}

// ---------------------------------------------------------------- `readiness` (F1, YOU-01, F26, YOU-02, YOU-03, YOU-04, F6, F30, M3)

private class ReadyRow(val part: String, val title: String, val open: String, val weight: Int)

private val READY_ROWS = listOf(
    ReadyRow("HRV", "Heart rate variability", "number:hrv", 30),
    ReadyRow("RESTING HR", "Resting heart rate", "number:rest", 25),
    ReadyRow("SLEEP", "Sleep", "night", 25),
    ReadyRow("SKIN TEMP", "Skin temperature", "number:skin", 10),
    ReadyRow("BREATHING", "Breathing", "number:breath", 10),
)

@Composable
internal fun ReadinessScreen(s: UiState) {
    // round 6 P-97 (U2 Guess, then see): until this morning is rated, HEART > Ready for today opens on the five 1-5
    // ratings and holds the score back (the card says so); rated or skipped, the score shows with the agreement line
    val ask = guessAsk(s)
    if (ask != null) DetailScreen("Readiness", null) { GuessCard(ask, ask.date) }
    // round 7 P-115: the page says "History" itself (HistoryLabel), so the loading blocks take no title
    else NumberDetail("readiness", s, "Readiness", above = { ReadinessAbove(s) }, titled = true)
}

@Composable
private fun ColumnScope.ReadinessAbove(s: UiState) {
    val nav = LocalNav.current
    val ins = s.insight
    val r = ins?.readiness
    val ad = ins?.advice
    needs("readiness", s)?.let { NeedsBlock(it); return }
    if (r == null) {
        EmptyBlock("Needs 7 nights of HRV or resting heart rate to know your usual · ${ins?.baseNights ?: 0} so far.")
        HistoryLabel()
        return
    }
    val words = readinessWords(ad, r)
    // round 6 P-99 (G26): REDLINE draws this morning's sky across the top of this page when Body weather is on
    if (LookNow.redline) TodaySky(s, Modifier.slamIn(0).padding(bottom = Space.cardGap))
    val info = InfoText(
        what = "How ready your body is for effort today, a score out of 100 each morning.",
        how = "Each part is scored against your own last ${r.nights} days, then weighted: HRV 30 %, resting heart rate 25 %, sleep 25 %, skin temperature 10 %, breathing 10 %. Today: " +
            r.parts.joinToString("; ") { "${partTitle(it.name)} ${it.points} of ${it.max}" } + " = ${r.score}." +
            (ad?.let { " Today's effort: " + heartWords(it.reasons.joinToString(", ")) + "." } ?: ""),
        from = "Your band's night (HRV, resting heart rate, sleep, skin temperature, breathing). Worked out by Air Live.",
        good = "Advice only, never a diagnosis. A part your band did not share is left out and the rest are weighted up. Off-day signs turn the status to Watch only when two nights in a row show them. Days you tagged (sick, injured, travel, festival, band off) are left out of your usual.",
    )
    // the headline: score, status word, today's effort
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ValueUnit("${r.score}", "of 100", AirType.numL, Modifier.weight(1f))
            val (tone, word) = readinessPill(r, ins.offDay != null, ad) // round 6 P-94: the call's word
            StatusPill(tone, word)
        }
        // round 7 P-112: the call is said once, by the pill beside the score; under it only what to do
        if (words != null) { Spacer(Modifier.height(4.dp)); T(words.second, AirType.body) }
        // 6.0 row 3 (P-45): what the score is made of in one line; the effort call's other reasons, never the score itself
        Spacer(Modifier.height(4.dp)); Note("Made of last night's HRV, resting heart rate, sleep, skin temperature and breathing, each against your usual.")
        ad?.let { ReadyWords.reasons(it) }?.takeIf { it.isNotEmpty() }?.let { Note("Today's call also weighs " + heartWords(it.joinToString(", ")) + ".") }
        // round 7 P-112: when it is from joins how it is worked out, one line
        WorkedOutFrom(if (r.date == heartToday(s)) "This morning" else "From ${heartDate(r.date)}", info)
    }
    // round 6 P-97: this morning rated: the feeling against the score, and how often they agree (opens Guess, then see);
    // round 7 P-112: in the page's card style
    if (r.date == heartToday(s) && todayGuess(s) != null) RowGroup { Box(Modifier.padding(vertical = 4.dp)) { GuessAgreeLine(s) } }
    Section("What it is made of") {
        RowGroup {
            READY_ROWS.forEachIndexed { i, row ->
                if (i > 0) Divider()
                val p = r.parts.firstOrNull { it.name == row.part }
                ListRow(
                    row.title, (p?.let { heartCap(heartWords(it.text)) } /* round 5 P-68: Insights words the need */ ?: "Not shared last night") + " · weight ${row.weight} %",
                    value = p?.let { "${it.points} of ${it.max}" } ?: "–", chevron = true,
                ) { nav.open(row.open) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("Each part against your own last ${r.nights} days. Tap one for its history; sleep opens last night.")
        Note(ReadyWords.SCALE)
    }
    val off = ins.offDay
    val first = ins.offFirst
    val back = ins.backNormal
    if (off != null || first != null || back != null) Section("Off-day check") {
        Panel {
            if (off != null) {
                Row(verticalAlignment = Alignment.CenterVertically) { StatusPill(Tone.WATCH, "Watch"); Spacer(Modifier.width(8.dp)); T("Off-day signs, 2 nights in a row", AirType.bodyStrong) }
                Spacer(Modifier.height(8.dp))
                T("Your body may be under strain: " + heartWords(off.signs.joinToString(", ")) + ".", AirType.body)
                Note("A heads-up, not a diagnosis.")
            }
            // 4.6 O14: one odd night stays Normal with "night 1 of 2"
            else OffDayNightOne(s)
            if (back != null) {
                if (off != null || first != null) Spacer(Modifier.height(8.dp))
                T(
                    (if (back.back) "Back in your usual range ${back.days} day${if (back.days == 1) "" else "s"} after the signs of ${heartDate(back.since)}"
                    else if (back.days == 0) "Signs since today: resting heart rate and HRV not back in your usual range yet"
                    else "Day ${back.days} since the signs of ${heartDate(back.since)}: resting heart rate and HRV not back in your usual range yet") +
                        (back.lastDays?.let { " · last time it took $it day${if (it == 1) "" else "s"}" } ?: "") + ".",
                    AirType.body, color = air.text2,
                )
            }
        }
    }
    // 4.7 N8 what a hard day costs the next 3 days, O13 the days before an illness
    AftermathSection(s)
    IllnessLookBackSection(s)
    // 4.10 T13: the past mornings closest to this one
    LookAlikeSection(s)
    HistoryLabel()
}

private fun partTitle(name: String) = READY_ROWS.firstOrNull { it.part == name }?.title?.lowercase()?.replaceFirstChar { it.uppercase() } ?: name.lowercase()

// ---------------------------------------------------------------- `live` Heart now (DESIGN.md 4.7 + IA.md sections)

/**
 * 6.0 C-89: ONE now page. Live heart (REDLINE) draws its rev counter, laps and the day's graph, then these: this stretch
 * (where it comes from, now against your usual), what today's minutes looked like, and a link row each to the subjects
 * that have their own page (round 6 P-100: zone minutes, strain, heartbeats, the live calories). Show and Mark a moment
 * are in Tools; a recording starts on WORKOUTS > Record a route.
 */
@Composable
internal fun HeartNowMore(s: UiState) {
    val a = LocalActs.current
    // the heartbeat sound (Settings) plays only while the now page is on show
    DisposableEffect(a) { a.heartNow(true); onDispose { a.heartNow(false) } }
    // round 5 C-108: one subject per page: PULSE (the last 3 minutes) and the day graph above already show these, so the
    // old "Last 3 minutes" and "Today's heart" blocks are gone from the now page
    if (!s.past) {
        LiveTrustSection(s)
        NowVsUsual(s)
    }
    PulseTodaySections(s)
    RlLiveLinks(s) // round 6 P-100
    if (!s.past) ShareGuardSection(s)
}

/** 6.0 C-89: HEART's Zones row lands on the zones, not fifth on a now page. */
@Composable
internal fun ZonesScreen(s: UiState) = DetailScreen("Zones", null) { ZonesToday(s) }

private fun reserveInfo(z: Zones, bpm: Int) = InfoText(
    "How hard your heart is working: 0 % at rest, 100 % at your maximum.",
    "(now − resting) ÷ (maximum − resting). Now: ($bpm − ${z.rest}) ÷ (${z.max} − ${z.rest}) = ${Fmt.pct(z.hrr(bpm))}. ${heartCap(z.maxFormula())}.",
    "Heart rate: your band, live. The percent and the zones: worked out by Air Live.",
    z.caveatWords(),
)

/** 4.1a: the title follows the data ("Last 12 seconds" until 3 minutes are in). */
internal fun lastWords(secs: Int): String = when {
    secs >= 180 -> "Last 3 minutes"
    secs >= 120 -> "Last 2 minutes"
    else -> "Last $secs seconds"
}

/** 4.1a: the band's resting heart rate, today's or its newest with the day ("58 bpm · yesterday"); "–" only when none exists. */
internal fun restWords(s: UiState, today: java.time.LocalDate): String =
    // 6.0 C-89 / C-66: the one dated resting value (HeartFacts.rest: today's only once read today), never yesterday's as today's
    HeartFacts.rest(s, today, heartZone)?.let { HeartFacts.restWords(it, today) } ?: "–"


/**
 * 4.1a: today's minutes for the zones and the day's low and high: merged (live + synced) today, the synced ones for a past day.
 * Round 5 C-53 (a): only [day]'s own minutes (as HEART's zone stripes, RedlineHeart.kt ZoneStripes): the merged day only when
 * it is [day]'s, and the band's minutes only from [day]'s own read (HcFresh), never yesterday's shown as today's after the
 * day turns, before the first read or after a failed one.
 */
internal fun dayMinutes(s: UiState, day: LocalDate): Pair<List<Int?>, String>? {
    if (!s.past) s.heartToday?.takeIf { it.date == day && it.has() }?.let { h ->
        // round 6 P-100: the minutes up to now (the ones the zones count), as Live heart's stretches and the Heart graph count them
        val n = minOf(h.upTo, h.minutes)
        val live = (0 until n).count { h.srcAt(it) == HrSrc.LIVE }; val synced = (0 until n).count { h.srcAt(it) == HrSrc.SYNCED }
        val from = when {
            synced == 0 -> "From your band's live readings over Bluetooth (Health Connect has none for today yet)"
            live == 0 -> "From your band's synced minutes"
            else -> "From your band: ${Fmt.dur(live)} live, ${Fmt.dur(synced)} synced"
        }
        return h.perMinute() to from
    }
    // 6.0 C-70: the band's minutes are kept from the date's midnight; moved to the day's start (DayClock) like the merged ones
    return HcFresh.day(s, day, heartZone)?.hrMin?.takeIf { m -> m.any { it != null } }?.let { DayCut.fromStart(it, day, heartZone) to "From your band's synced minutes" }
}

@Composable
private fun ZonesToday(s: UiState) {
    val nav = LocalNav.current
    val z = s.zones
    val info = z?.let { zz ->
        InfoText(
            "Five heart zones from your own resting and maximum heart rate.",
            // C-25 (c): how the zones are worked out now (threshold, measured maximum or 220 − age), not always 220 − age
            zz.howWords((1..5).joinToString(", ") { "zone $it ${zz.rangeOf(it).let { r -> Fmt.range(r.first, r.last) }}" }),
            "Resting heart rate: " + (if (s.day?.restingHr != null) "your band's" else "the one you typed") + ". Age: the one you set. Minutes: your band's minutes, live and synced. Worked out by Air Live.",
            zz.caveatWords(),
        )
    }
    Section(if (s.past) "Zones that day" else "Zones today", info) {
        if (z == null) {
            EmptyBlock(HeartFacts.zonesNeed(s.age), CardAction(if (s.age == null) "Set your age" else "Set a resting rate") { nav.open("settings-body") })
            return@Section
        }
        val dm = dayMinutes(s, heartToday(s))
        val mins = dm?.first?.let { Zones.minutes(it, z) }
        if (mins == null) {
            EmptyBlock(
                if (Kind.HEART_RATE in s.history?.notAllowed.orEmpty()) "Health Connect's heart rate is not allowed for Air Live, and the band is not linked live: minutes in each zone show once either is on."
                else "Minutes in each zone show here once the band is linked live or syncs today's heart rate.",
            )
            return@Section
        }
        val cur = if (heartLive(s)) s.bpm?.let { z.zoneOf(it) }?.takeIf { it > 0 } else null
        Panel { ZoneBars(mins.toList(), z.words(), cur) }
        Spacer(Modifier.height(8.dp))
        // round 6 C-150: one live figure (the source line's, the minutes the bars count); the undefined "this session" count,
        // a minute off it, is gone
        Note("${dm.second} · below zone 1: ${Fmt.dur(mins[0])}")
    }
}

@Composable
internal fun NowVsUsual(s: UiState) {
    val ins = s.insight ?: return
    val now = heartNowAt(s).atZone(heartZone)
    val wd = now.dayOfWeek.value - 1
    // 6.0 C-89: off the live link "now" is the band's newest synced minute of today (HcFresh), judged at its own hour and
    // printed with its time; never an older day's minute, never against the current hour
    val fresh = HcFresh.day(s, heartToday(s), heartZone)
    val mins = fresh?.hrMin.orEmpty()
    val lastAt = mins.indexOfLast { it != null }
    val live = heartLive(s)
    val hr = if (live || lastAt < 0) now.hour else (lastAt / 60) % 24
    fun usualAt(h: Int) = ins.usual.getOrNull(wd)?.getOrNull(h) ?: ins.usualAll.getOrNull(h)
    val usual = usualAt(hr)
    val bpm = if (live) s.bpm else mins.getOrNull(lastAt)
    val info = InfoText(
        "Your heart now against what it usually is at this hour.",
        "Your usual for each hour = the middle of your last 30 days' readings at that hour on the same weekday (all days when a weekday has too few)." +
            (if (usual != null && bpm != null) " Now: $bpm bpm against ${usual.roundToInt()} bpm = ${Fmt.change(bpm - usual)} bpm." else ""),
        "Heart rate: your band. The usual: worked out by Air Live from your band's minutes.",
        "Walking, coffee or a warm room lift it; it says how today compares, not why.",
    )
    Section("Now against your usual for this hour") {
        if (usual == null || bpm == null) {
            // round 5 C-122: with no reading today the usual is not what is missing
            EmptyBlock(if (bpm == null) "No heart rate today yet: it shows once your band links or syncs." else "Needs about 2 weeks of your band's minutes for your usual at each hour.")
            return@Section
        }
        val d = (bpm - usual).roundToInt()
        val day = now.dayOfWeek.getDisplayName(DateStyle.FULL, Locale.UK)
        val at = "${day} at ${hourWord(hr)}"
        ValueUnit(Fmt.change(d.toDouble()), "bpm", AirType.numL)
        ToneLine(
            when {
                abs(d) <= 3 -> "right at your usual for a $at (${usual.roundToInt()} bpm)"
                d > 0 -> "above your usual for a $at (${usual.roundToInt()} bpm)"
                else -> "below your usual for a $at (${usual.roundToInt()} bpm)"
            } + if (live) " · live" else " · the band's newest synced minute, ${Fmt.clock(Math.floorMod(lastAt, 1440))}",
            null,
        )
        Spacer(Modifier.height(12.dp))
        // today's hourly average against the usual by hour (dashed); 6.0 C-89: today's read only (HcFresh)
        // 5.2 V10 (B12): the day you lived on the clock's hours (after midnight, 00:00 to now are tonight's), as the ghost line reads it
        val today = sbHourly(mins, hr)
        val prev = (0..23).map { usualAt(it) }
        HeartScrubChart(
            ChartData(
                ChartKind.LINE, today, (0..23).map { hourWord(it) }, HOUR_TICKS, "bpm", { Fmt.bpm(it) },
                "Today's heart rate by hour against your usual for a $day. Now ${bpm} against ${usual.roundToInt()} beats per minute.",
                prev = prev,
            ),
            160.dp,
        )
        Spacer(Modifier.height(8.dp))
        Legend(listOf(air.series to "Today", air.seriesPrev to "Your usual"), dashedLast = true)
        GhostLine(s)
        WorkedOut(info)
    }
}

/**
 * Round 7 P-116: what Strain's live points count from, named. They run from [UiState.sessionFrom]: the start of the last
 * recording (Record; the points start again at 0 then) or, with none since, the moment Air Live opened. Live heart's
 * "since the first live minute" is another start, so Strain says which one it is: "Since the recording started, 18:00".
 */
internal fun liveSince(s: UiState): String {
    val from = s.sessionFrom ?: return "Since the band linked"
    val rec = s.recording || s.trackStart == from || s.sessions.any { it.start == from }
    return (if (rec) "Since the recording started, " else "Since Air Live opened, ") + heartClock(from)
}

@Composable
internal fun StrainToday(s: UiState) {
    val nav = LocalNav.current
    val st = s.insight?.strain
    val z = s.zones
    val session = s.zoneSecs.withIndex().sumOf { (i, v) -> i * v } / 60
    Section(if (s.past) "Strain that day" else "Strain today") {
        when {
            z == null -> EmptyBlock("Strain counts your minutes in each zone. " + HeartFacts.zonesNeed(s.age), CardAction(if (s.age == null) "Set your age" else "Set a resting rate") { nav.open("settings-body") })
            st == null -> EmptyBlock("Strain shows once today's minutes sync from the band.")
            else -> {
                val info = InfoText(
                    "How much effort your heart has put in today.",
                    "Each minute of the band's heart rate counts its zone: zone 1 = 1 point up to zone 5 = 5 points. Today so far: ${st.today}." +
                        (st.usualByNow?.let { " Your usual by this time: $it (the middle of your last 28 days worn)." } ?: "") + (st.usualDay?.let { " A usual whole day: $it." } ?: ""),
                    "Your band's synced minutes and your zones. Worked out by Air Live.",
                    "Counts the band's synced minutes only; a live session counts on its own line until it syncs.",
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    ValueUnit("${st.today}", "points", AirType.numL, Modifier.weight(1f))
                    st.usualByNow?.let { u -> if (u > 0) StatusPill(Tone.NEUTRAL, "${Fmt.pct(st.today * 100.0 / u)} of usual") }
                }
                T(
                    (if (s.past) "that day · " else "today so far · ") +
                        (st.usualByNow?.let { "your usual by this time $it" + (st.usualDay?.let { d -> ", a usual whole day $d" } ?: "") } ?: "your usual needs 5 days worn by the minute"),
                    AirType.body, color = air.text2,
                )
                // round 6 C-150: the live points say since when, never an undefined "session"; round 7 P-116: and what that
                // start is (the recording's, not Live heart's first live minute)
                if (!s.past && session > 0) { Spacer(Modifier.height(8.dp)); Note(liveSince(s) + ": $session points, not synced yet") }
                WorkedOut(info)
            }
        }
    }
}

@Composable
internal fun Heartbeats(s: UiState) {
    val ins = s.insight
    val day = heartToday(s)
    val now = LocalClock.current.millis()
    // round 6 P-100 / C-91: the one heartbeat count, the Heart graph's (the merged minutes to now) once today's day holds them
    val merged = BeatsNow.merged(s, day) != null
    val today = BeatsNow.shown(s, day, now)
    val since = if (merged && today != null) BeatsNow.since(s, today) else ins?.beatsSince
    Section(if (s.past) "Heartbeats that day" else "Heartbeats today and since you started") {
        if (today == null) {
            EmptyBlock("Counted from today's synced minutes: shows once the band syncs.")
            return@Section
        }
        val info = InfoText(
            "Every beat of your heart, counted from your band's heart rate.",
            "Each minute's heart rate is that minute's beats; gaps up to 30 minutes are filled in a straight line, longer gaps count nothing. Today so far: ${Fmt.count(today)}." +
                (since?.let { " Since ${ins?.since?.let { d -> Fmt.date(d) } ?: "you started"}: ${Fmt.count(it)}." } ?: ""),
            if (merged) BeatsNow.FROM else "Your band's synced minutes. Worked out by Air Live.",
            "An estimate: a minute's average stands for all of its beats.",
        )
        // 6.0 C-91: the one heartbeat count, marked as the estimate it is
        ValueUnit(Fmt.count(today), "beats (estimate)", AirType.numL)
        T(if (merged) BeatsNow.TODAY else "About this many " + if (s.past) "that day" else "today, to the newest synced minute", AirType.body, color = air.text2)
        since?.takeIf { !s.past }?.let { n ->
            Spacer(Modifier.height(12.dp))
            // round 6 P-106 (4): the name Big numbers uses, the start date as its sub
            ValueRows(listOf(Triple("Since you started Air Live", ins?.since?.let { "since " + heartDate(it) }, Fmt.count(n))))
        }
        WorkedOut(info)
    }
}

// ---------------------------------------------------------------- `hrv` (F28, YOU-07 + the number detail)

/**
 * Round 8 P-125: the 7-night block's window in words. Its band is "your range" (round 7 C-156: the 30 nights before the 7);
 * "your usual" is the nightly one (P-30), which the history below and every nightly line use. What the old block protected,
 * and still does: the range's own rule (YourUsual over the nights before the 7, none of the 7 in it).
 */
internal const val HRV_RANGE_WINDOW = "Your range for a 7-night average: the 30 nights before these 7. Your usual, below, is for one night: the 30 nights before it."

@Composable
internal fun HrvScreen(s: UiState) = NumberDetail("hrv", s, "Heart rate variability", above = {
    val hs = s.insight?.hrvStatus
    Section("7-night status") {
        if (hs == null) {
            // round 7 C-156: the rule the code keeps (YourUsual.MIN nights in the 30 days before the 7)
            EmptyBlock("Needs 5 of the last 7 nights with HRV, and 7 nights with HRV in the 30 days before them for your range.")
            return@Section
        }
        val (tone, word, line) = hrvStatusWords(hs)
        Row(verticalAlignment = Alignment.CenterVertically) {
            ValueUnit("${hs.avg7.roundToInt()}", "ms", AirType.numL, Modifier.weight(1f))
            StatusPill(tone, word)
        }
        T("7-night average, $line · ${hs.nights} of the 7 nights measured", AirType.body, color = air.text2)
        // round 8 P-125: the block names its range's window, so the nightly "usual" further down is never read as this one
        Note(HRV_RANGE_WINDOW)
        Spacer(Modifier.height(12.dp))
        val pts = hs.rolling
        HeartScrubChart(
            ChartData(
                ChartKind.LINE, pts.map { it.value }, pts.map { heartDate(it.date) }, dayTicks(pts.map { it.date }, heartToday(s)), "ms", { "${it.roundToInt()} ms" },
                "Heart rate variability, 7-night average over the last ${pts.size} days. Your range ${hs.norm.lo.roundToInt()} to ${hs.norm.hi.roundToInt()} milliseconds.",
                usual = hs.norm.lo to hs.norm.hi, usualLabel = "Your range ${Fmt.range(hs.norm.lo, hs.norm.hi)}",
            ),
            160.dp,
        )
        WorkedOut(InfoText(
            "Your heart rate variability over the last 7 nights against your own range.",
            // round 7 C-156: the one rule: the 30 days before the 7 nights, none of the 7 in it, the real minimum
            "The average of the last 7 nights' HRV (${hs.nights} of them had one): ${hs.avg7.roundToInt()} ms. Your range = the middle half of the ${hs.norm.n} nights with HRV in the ${YourUsual.DAYS} days before them (${YourUsual.MIN} at least, tagged days left out): ${Fmt.range(hs.norm.lo, hs.norm.hi)} ms.",
            "Your band's night-time HRV (RMSSD). Worked out by Air Live.",
            "One low night is normal; a 7-night average below your range is worth an easier day.",
        ))
    }
    HistoryLabel()
}, titled = true) // round 7 P-115

// ---------------------------------------------------------------- `stress` (F29, YOU-06, F7, DAY-11 + the number detail)

private val STRESS_PARTS = mapOf("RESPONSIVENESS" to "Your body's response", "EXERTION BALANCE" to "Effort against recovery", "SLEEP PATTERNS" to "Sleep patterns")

@Composable
internal fun StressScreen(s: UiState) = NumberDetail("stressScore", s, "Stress", above = {
    val ins = s.insight
    val ss = ins?.stressScore
    needs("stress", s)?.let { NeedsBlock(it) }
    Section("Stress score and its three parts") {
        if (ss == null) {
            EmptyBlock("Needs 7 days of your band's data to know your usual.")
            return@Section
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ValueUnit("${ss.score}", "", AirType.numL, Modifier.weight(1f))
            stressPill(ss.score).let { StatusPill(it.first, it.second) }
        }
        T("Higher = handling it better", AirType.body, color = air.text2)
        Spacer(Modifier.height(12.dp))
        RowGroup {
            ss.parts.forEachIndexed { i, p ->
                if (i > 0) Divider()
                ListRow(STRESS_PARTS[p.name] ?: p.name.lowercase(), heartCap(heartWords(p.text)), value = "${p.points} of ${p.max}")
            }
        }
        WorkedOut(InfoText(
            "How well your body handled the day's stress, a score out of 100 (higher = better).",
            "Your body's response 30 (resting heart rate and HRV against your normal), effort against recovery 40 (this week's load against your usual), sleep patterns 30 (sleep score and bedtime spread). Today: " +
                ss.parts.joinToString("; ") { "${STRESS_PARTS[it.name] ?: it.name.lowercase()} ${it.points} of ${it.max}" } + " = ${ss.score}.",
            "Your band's days. Our own formula, worked out by Air Live.",
            "In the spirit of a stress management score; not a medical measure.",
        ))
    }
    Section("Stressed minutes by hour") {
        val n = ins?.stressToday
        if (n == null) {
            EmptyBlock("Shows once today's minutes sync from the band.")
            return@Section
        }
        // 5.2 V10 (B11): the day's 24 hours from its end hour (00:00 with midnight); the bins count from the date's midnight
        val h0 = ins.stressFrom / 6
        val hours = (0..23).map { j -> ((h0 + j) * 6 until (h0 + j) * 6 + 6).sumOf { ins.stressBins.getOrElse(it) { 0 } } }
        val clockH = (0..23).map { (h0 + it) % 24 }
        val ticks = if (h0 == 0) HOUR_TICKS else listOf(0, 6, 12, 18).map { it to hourWord((h0 + it) % 24) }
        Row(verticalAlignment = Alignment.Bottom) {
            ValueUnit(Fmt.dur(n), "", AirType.numL, Modifier.weight(1f))
            ins.stressUsual?.let { u -> StatusPill(if (n > u * 1.3) Tone.WATCH else Tone.NEUTRAL, "usual ${Fmt.dur(u)}") }
        }
        T("still, with your heart up, today", AirType.body, color = air.text2)
        val rest = s.day?.restingHr
        if (heartLive(s) && rest != null && s.bpm != null && (s.spm ?: 0) == 0 && s.bpm >= rest + DayMath.STRESS_OVER_REST) {
            Spacer(Modifier.height(4.dp)); ToneLine("Now: still and ${s.bpm - rest} bpm over resting", Tone.WATCH)
        }
        Spacer(Modifier.height(12.dp))
        HeartScrubChart(
            ChartData(
                ChartKind.BARS, hours.map { it.toDouble() }, clockH.map { "${hourWord(it)}–${hourWord((it + 1) % 24)}" }, ticks, "minutes", { Fmt.dur(it.roundToInt()) },
                "Stressed minutes by hour today, $n in all." + (hours.indices.maxByOrNull { hours[it] }?.takeIf { hours[it] > 0 }?.let { " Most at ${hourWord(clockH[it])}: ${hours[it]} minutes." } ?: ""),
            ),
            140.dp,
        )
        Spacer(Modifier.height(8.dp))
        Note("Awake minutes with your heart ${DayMath.STRESS_OVER_REST}+ bpm over resting while nothing moved for 5 minutes. From your band's synced minutes.")
    }
    // 4.5 O5: the unexplained spikes inbox
    SpikesSection(s)
    // 4.10 O4 calm minutes, O15 the reset menu
    PulseStressSections(s)
    HistoryLabel()
}, titled = true) // round 7 P-115

// ---------------------------------------------------------------- `recovery` (A2, LIVE-15, -16, -17)

@Composable
internal fun RecoveryScreen(s: UiState) {
    val a = LocalActs.current
    val rv = s.recov?.takeIf { !s.past }
    val all = heartRecoveries(s)
    val last = all.lastOrNull()
    val tests = all.takeLast(8)
    val info = InfoText(
        "How fast your heart settles after an effort: the drop 1 and 2 minutes after you stop.",
        "From your highest reading at the end of the effort, how far the live heart rate has fallen 60 and 120 seconds later." +
            (last?.let { " Last test: from ${it.peak} bpm, ${Fmt.change(-it.drop60.toDouble())} in 1 minute, ${Fmt.change(-it.drop120.toDouble())} in 2 minutes." } ?: ""),
        "Your band's live heart rate. Measured by Air Live.",
        "Stand or sit still for the 2 minutes. A bigger drop = the heart settled faster; compare with your own tests, not others'.",
    )
    val day = heartToday(s)
    val newest = HeartFacts.recovery(s, day, heartZone)
    DetailScreen("Recovery test", info) {
        // 6.0 C-78: the page the HEART card opens leads with the card's own number: the newest drop, dated, its usual
        // like for like; the recovery tests follow
        newest?.let { r ->
            Section("Newest drop") {
                ValueUnit(Fmt.change(-r.newest.drop2.toDouble()), "bpm", AirType.numXL)
                T(HeartFacts.recoveryWords(r, day, heartZone, s.past), AirType.body, color = air.text2)
                Note(
                    if (r.newest.workout != null) "Your heart in the workout's last minute against two minutes later, from your band's synced minutes. " +
                        "The usual is the middle of your workouts' drops in the 30 days before (3 or more)."
                    else "From a recovery test below. The usual is the middle of your tests' drops in the 30 days before (3 or more).",
                )
            }
        }
        if (rv != null) Section("Measuring now") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ValueUnit(TrackMath.clock(rv.secs.toLong()), "of 2:00", AirType.numL, Modifier.weight(1f))
                StatusPill(Tone.NEUTRAL, "Measuring")
            }
            T((if (rv.auto) "Effort ended: " else "Test started: ") + "stay still for 2 minutes.", AirType.body)
            Spacer(Modifier.height(12.dp))
            ValueRows(listOfNotNull(
                Triple("From your peak", null, Fmt.bpm(rv.peak)),
                rv.dropNow?.let { Triple("Drop so far", null, Fmt.change(-it.toDouble()) + " bpm") },
                rv.drop60?.let { Triple("Drop in 1 minute", null, Fmt.change(-it.toDouble()) + " bpm") },
            ))
            Spacer(Modifier.height(12.dp))
            OutlinedButton("Cancel test", modifier = Modifier.fillMaxWidth()) { a.recoveryTest() }
        }
        Section("Last recovery test") {
            if (last == null) {
                EmptyBlock("No test yet. One is found by itself after 2 minutes of hard effort (zone 3 and up, or 120+ bpm without zones), or start one when you stop.")
                return@Section
            }
            val at = Instant.ofEpochSecond(last.at)
            ValueUnit(Fmt.change(-last.drop120.toDouble()), "bpm", AirType.numXL)
            T("in 2 minutes · ${heartDate(at.atZone(heartZone).toLocalDate())} at ${heartClock(at)}", AirType.body, color = air.text2)
            Note("From your band's live heart rate · " + if (last.auto) "found by itself after an effort" else "started by you")
            Spacer(Modifier.height(12.dp))
            HeartScrubChart(
                ChartData(
                    ChartKind.LINE, listOf(last.peak.toDouble(), (last.peak - last.drop60).toDouble(), (last.peak - last.drop120).toDouble()),
                    listOf("At the peak", "After 1 minute", "After 2 minutes"), listOf(0 to "peak", 1 to "1 min", 2 to "2 min"), "bpm", { Fmt.bpm(it) },
                    "Your heart after the effort: ${last.peak} at the peak, ${last.peak - last.drop60} after 1 minute, ${last.peak - last.drop120} after 2 minutes.",
                ),
                140.dp,
            )
            Spacer(Modifier.height(12.dp))
            ValueRows(listOf(
                Triple("At the peak", null, Fmt.bpm(last.peak)),
                Triple("Drop in 1 minute", null, Fmt.change(-last.drop60.toDouble()) + " bpm"),
                Triple("Drop in 2 minutes", null, Fmt.change(-last.drop120.toDouble()) + " bpm"),
            ))
        }
        if (rv == null && !s.past) Section("Start a test") {
            T("Stop, stay still and start: it measures from your highest reading of the last 10 seconds. A test is also found by itself after a hard effort.", AirType.body)
            Spacer(Modifier.height(12.dp))
            val need = needs("recovery", s)
            when {
                need != null && !s.connected -> TonalButton("Turn on") { a.setup(SetupCmd.TurnOn(need)) }
                !s.connected || s.bpm == null -> { Note("Needs the band's live heart rate."); Spacer(Modifier.height(8.dp)); TonalButton("Connect", Icons.Rounded.Bluetooth) { a.scan() } }
                else -> FilledButton("Start test", modifier = Modifier.fillMaxWidth()) { a.recoveryTest() }
            }
        }
        if (tests.size >= 2) Section("Your last ${tests.size} tests") {
            val dates = tests.map { Instant.ofEpochSecond(it.at).atZone(heartZone).toLocalDate() }
            HeartScrubChart(
                ChartData(
                    ChartKind.BARS, tests.map { it.drop120.toDouble() }, tests.mapIndexed { i, t -> "${heartDate(dates[i])} · from ${t.peak}" }, dayTicks(dates, heartToday(s)), "bpm drop in 2 minutes", { "${Fmt.change(-it)} bpm" },
                    "Your last ${tests.size} recovery tests, the drop in 2 minutes: " + tests.joinToString(", ") { "${it.drop120}" } + " beats per minute.",
                ),
                160.dp,
            )
            Spacer(Modifier.height(8.dp))
            Note("Tap a bar to read a test. Taller = the heart settled faster.")
        }
    }
}

// ---------------------------------------------------------------- `fitness` (F13, YOU-10, DATA-16, F31, TRENDS-12)

@Composable
internal fun FitnessScreen(s: UiState) {
    val nav = LocalNav.current
    val f = s.insight?.fitness
    val vo2 = f?.vo2 ?: s.day?.vo2max
    val fitAgeInfo = InfoText(
        "The age whose average VO2 max matches yours, from published population norms (men and women together).",
        "Fitness age = 25 + (49 − VO2 max) ÷ 0.42, kept between 18 and 90." + (vo2?.let { v -> f?.fitAge?.let { " Today: 25 + (49 − ${Fmt.num(v, 1)}) ÷ 0.42 = $it." } } ?: ""),
        "VO2 max: your band's estimate. Fitness age: worked out by Air Live.",
        "A rough guide, not a test. " + (s.age?.let { "You set your age as $it." } ?: "It needs your age."),
    )
    DetailScreen("Fitness", fitAgeInfo) {
        needs("fitness", s)?.let { NeedsBlock(it) }
        Section("VO2 max") {
            if (vo2 == null) {
                EmptyBlock("Shows once your band shares a VO2 max estimate.")
                return@Section
            }
            ValueUnit(Fmt.num(vo2, 1), "ml/kg/min", AirType.numXL)
            T(f?.vo2Per30?.let { "${Fmt.change(it, 1)} in the last 30 days" + if (abs(it) < 0.5) ", about steady" else if (it > 0) ", rising" else ", falling" } ?: "the 30-day change needs 7 days with a value", AirType.body, color = air.text2)
            Note("From your band")
            Spacer(Modifier.height(12.dp))
            RowGroup {
                ListRow("Fitness age", "Published age norms · a rough guide", value = f?.fitAge?.let { "$it" } ?: if (s.age == null) "Needs your age" else "Needs VO2 max", chevron = true) { nav.open("number:fitAge") }
            }
            WorkedOut(fitAgeInfo)
            Spacer(Modifier.height(8.dp))
            RowGroup {
                ListRow("Resting heart rate", f?.restPer30?.let { "${Fmt.change(it, 1)} bpm in 30 days" } ?: "From your band", value = (f?.rest ?: s.day?.restingHr?.toDouble())?.let { Fmt.bpm(it) } ?: "–", chevron = true) { nav.open("number:rest") }
                Divider()
                ListRow("VO2 max, every day", "History, compare, every year", chevron = true) { nav.open("number:vo2") }
            }
            if (s.age == null) { Spacer(Modifier.height(8.dp)); TextButton("Set your age") { nav.open("settings-body") } }
        }
        Section("Easy-walk efficiency") {
            val w = s.insight?.walk
            if (w == null) {
                EmptyBlock("Needs about an hour of steady walking in a month (5+ minutes at a time).")
                return@Section
            }
            val ms = w.months.takeLast(12)
            val last = ms.last()
            ValueUnit(Fmt.num(last.second, 2), "steps per heartbeat", AirType.numL)
            T(
                "${last.first.month.getDisplayName(DateStyle.FULL, Locale.UK)}" + (w.change?.let {
                    " · ${Fmt.change(it, 1)} % on the month before" + when { it >= 1.0 -> ": more ground per beat"; it <= -1.0 -> ": less ground per beat"; else -> ", about the same" }
                } ?: ""),
                AirType.body, color = air.text2,
            )
            Spacer(Modifier.height(12.dp))
            val step = maxOf(1, (ms.size + 4) / 5)
            HeartScrubChart(
                ChartData(
                    ChartKind.BARS, ms.map { it.second }, ms.map { "${it.first.month.getDisplayName(DateStyle.SHORT, Locale.UK).take(3)} ${it.first.year} · ${Fmt.count(it.third)} steps" },
                    (ms.size - 1 downTo 0 step step).map { it to ms[it].first.month.getDisplayName(DateStyle.SHORT, Locale.UK).take(3) }.reversed(), "steps per heartbeat", { Fmt.num(it, 2) },
                    "Easy-walk efficiency by month, steps per heartbeat: " + ms.joinToString(", ") { "${it.first.month.getDisplayName(DateStyle.SHORT, Locale.UK)} ${Fmt.num(it.second, 2)}" } + ".",
                    yMin = 0.0,
                ),
                140.dp,
            )
            WorkedOut(InfoText(
                "How much ground your heart buys on an easy walk.",
                "Steps ÷ heartbeats in steady walking (5+ minutes in a row at 90–135 steps a minute), by month. ${last.first.month.getDisplayName(DateStyle.FULL, Locale.UK)}: ${Fmt.count(last.third)} steps at ${Fmt.num(last.second, 2)} a beat.",
                "Your band's steps and heart rate by the minute. Worked out by Air Live.",
                "Rising = fitter for the same walk. Heat, hills and a cold change it too.",
            ))
        }
        // 4.10 T5 your usual walking speed, month by month
        WalkSpeedSection(s, full = true)
        // 4.11 S10 the best-effort heart curve
        BestEffortSection(s, full = true)
    }
}

// ---------------------------------------------------------------- `alerts` (A8, L7, BURN-14, BURN-16)

@Composable
internal fun AlertsScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val c = s.burn.alerts
    val b = s.burn
    val z = s.zones
    fun set(n: AlertCfg) = a.burn(BurnCmd.SetAlerts(n))
    DetailScreen("Heart alerts", null) {
        needs("alerts", s)?.let { NeedsBlock(it) }
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusPill(if (heartLive(s)) Tone.GOOD else Tone.NEUTRAL, if (heartLive(s)) "Band live" else "Band not live")
            }
            Spacer(Modifier.height(8.dp))
            T("Alerts work only while the band is linked to this phone (Air Live open or recording). Not a medical alarm.", AirType.body, color = air.text2)
        }
        Section("Alerts") {
            RowGroup {
                SwitchRow("Heart alerts", "A buzz, a sound and a notification", c.on, Icons.Rounded.Favorite) { set(c.copy(on = it)) }
                Divider(56.dp)
                StepRow("High while still", "Most of 2 minutes with no steps, ride or test", Fmt.bpm(c.highStill), null, // round 8 C-174, round 10 C-180
                    { set(c.copy(highStill = (c.highStill - 5).coerceIn(70, 200))) }, { set(c.copy(highStill = (c.highStill + 5).coerceIn(70, 200))) })
                Divider()
                StepRow("Below a floor", "Most of a minute, outside your sleep hours", Fmt.bpm(c.floor), null, // round 10 C-180
                    { set(c.copy(floor = (c.floor - 5).coerceIn(25, 80))) }, { set(c.copy(floor = (c.floor + 5).coerceIn(25, 80))) })
            }
            Spacer(Modifier.height(16.dp))
            T("Out of zone", AirType.titleS)
            Note("A buzz when you leave the zone you picked for 30 seconds.")
            Spacer(Modifier.height(8.dp))
            ChoiceChips(listOf("No zone") + (1..5).map { "Zone $it" }, c.zone) { set(c.copy(zone = it)) }
            if (c.zone in 1..5) {
                Spacer(Modifier.height(4.dp))
                Note(z?.let { "Zone ${c.zone} · ${ZONE_WORDS[c.zone]}: ${it.rangeOf(c.zone).let { r -> Fmt.range(r.first, r.last) }} bpm" } ?: HeartFacts.zonesNeed(s.age))
            }
            Spacer(Modifier.height(12.dp))
            val today = heartToday(s)
            val cue = b.cue?.takeIf { it.first in setOf(Cue.HIGH_STILL, Cue.LOW, Cue.LEFT_ZONE) }
            ToneLine(
                cue?.let { (k, t) ->
                    val d = Instant.ofEpochMilli(t).atZone(heartZone).toLocalDate()
                    "Last alert ${if (d == today) "today" else heartDate(d)} at ${heartClock(t)}: " + when (k) {
                        Cue.HIGH_STILL -> "high while still"; Cue.LOW -> "under the floor"; else -> "left zone ${c.zone}"
                    }
                } ?: "No alert since Air Live started.",
                if (cue != null) Tone.WATCH else null,
            )
            Spacer(Modifier.height(4.dp))
            Note("High while still: not while you walk, ride, record or run a circuit, nor during a heart test or the recovery test, nor in the 10 minutes after one (a walk, run or ride only when it reached zone 3). Your heart rate alone is never moving: record a spin bike or weights session to keep it quiet. Most of 2 minutes (a minute for the floor) means 8 in 10 of the band's readings, so an uneven rhythm or a few seconds with no reading do not start the count over. Below the floor: never in your usual sleep hours, and once until your heart has been over it for 10 minutes. High and out of zone: at most once in 10 minutes each. Do Not Disturb silences the buzz and the sound.") // round 7 C-163 / C-164, round 8 C-174, round 10 C-180
        }
        Section("Zone coach") {
            val age = s.age
            if (age == null) {
                EmptyBlock("The fat-burn band is 60–70 % of 220 minus your age: set your age first.", CardAction("Set your age") { nav.open("settings-body") })
                return@Section
            }
            val band = b.band
            // 6.0 C-58: the maximum actually in use, said as what it is (measured, or 220 − age as an estimate)
            val mx = s.zones?.max
            ValueUnit(Fmt.range(band.lo(age, mx), band.hi(age, mx)), "bpm", AirType.numL)
            T("${band.loPct}–${band.hiPct} % of your maximum (" + (s.zones?.topWords() ?: "estimated max ${220 - age} bpm (220 − age)") + ")", AirType.body, color = air.text2)
            Spacer(Modifier.height(12.dp))
            RowGroup {
                SwitchRow("Buzz outside the band", "Three quick buzzes above it, one long buzz below it", b.coachOn) { a.burn(BurnCmd.SetCoach(it, band)) }
                Divider()
                StepRow("Band", "Share of your maximum", "${band.loPct}–${band.hiPct} %", null,
                    { a.burn(BurnCmd.SetCoach(b.coachOn, BurnBand(maxOf(40, band.loPct - 5), maxOf(45, band.hiPct - 5)))) },
                    { a.burn(BurnCmd.SetCoach(b.coachOn, BurnBand(minOf(85, band.loPct + 5), minOf(95, band.hiPct + 5)))) })
            }
            if (band != BurnBand()) TextButton("Back to 60–70 %") { a.burn(BurnCmd.SetCoach(b.coachOn, BurnBand())) }
            Spacer(Modifier.height(12.dp))
            val bi = b.ins
            ValueRows(listOf(
                Triple("In the band today", null, bi?.burnToday?.let { Fmt.dur(it) } ?: "–"),
                Triple("This week", "Last 7 days", bi?.burnWeek?.let { Fmt.dur(it) } ?: "–"),
            ))
            val days = bi?.burnDays.orEmpty()
            if (days.size >= 2) {
                Spacer(Modifier.height(12.dp))
                val today = heartToday(s)
                val dates = days.indices.map { today.minusDays((days.size - 1 - it).toLong()) }
                HeartScrubChart(
                    ChartData(
                        ChartKind.BARS, days.map { it.toDouble() }, dates.map { heartDate(it) }, dayTicks(dates, today), "minutes", { Fmt.dur(it.roundToInt()) },
                        "Minutes in your fat-burn band, the last ${days.size} days: " + days.joinToString(", ") + ".",
                        yMin = 0.0, yMax = maxOf(4.0, days.max().toDouble()),
                    ),
                    120.dp,
                )
            }
            b.coach?.let { (k, t) ->
                Spacer(Modifier.height(8.dp))
                ToneLine("Last cue at ${heartClock(t)}: " + if (k == Cue.ABOVE) "above the band (three quick buzzes)" else "below it (one long buzz)", null)
            }
            Spacer(Modifier.height(8.dp))
            Note("Minutes = your band's synced minutes inside the band. Burning fat is not measured: this is the heart-rate range often used for it.")
        }
    }
}

// ---------------------------------------------------------------- `context` Your heart in your day (E3-E5, E8, E13-E15, E17, E18, PHONE-01..18)

@Composable
internal fun ContextScreen(s: UiState) {
    val p = s.phone
    DetailScreen("Your heart in your day", InfoText(
        "Your band's heart rate set against your day on the phone: meetings, apps, calls, quiet time, loudness and crowds.",
        "Each section matches the band's synced minutes to the times the phone noted (an event, an app open, a call on). Counts and times only.",
        "Heart rate: your band. Times: this phone, each with its own permission. Worked out by Air Live.",
        "Nothing leaves this phone. Air Live never reads notifications, messages, numbers or sound.",
    )) {
        if (p.breathing > 0 && !s.past) CalmOrb(s)
        // 4.7 N9 your heart after each log button, N10 decisions and your state
        ResponseCurvesSection(s)
        DecisionLogSection(s)
        MeetingsSection(s)
        // 4.10 T2 meeting load
        MeetingLoadSection(s)
        AppsSection(s)
        // 4.8 T7: hours with screen time and no steps
        ScreenStepsSection(s)
        CallsSection(s)
        DndSection(s)
        LoudnessSection(s)
        PickupsSection(s)
        CrowdSection(s)
        // 4.10 T9 air pressure and how you feel
        PressureSection(s)
        // 4.4 K5: tilt guard for chosen apps
        TiltGuardSection(s)
    }
}

/** One minute of calm (PHONE-03): 4 s in, 6 s out; the circle is the breath, nothing else. */
@Composable
private fun CalmOrb(s: UiState) {
    val still = LocalStill.current
    val clock = LocalClock.current
    val started = s.phone.breathing
    var t by remember(started) { mutableFloatStateOf(((clock.millis() - started) / 1000f).coerceAtLeast(0f)) }
    if (!still) LaunchedEffect(started) { while (true) withFrameMillis { t = ((clock.millis() - started) / 1000f).coerceAtLeast(0f) } }
    val phase by remember { derivedStateOf { if (t >= 60f) 2 else if (t % 10f < 4f) 0 else 1 } }
    val left by remember { derivedStateOf { (60 - t.toInt()).coerceAtLeast(0) } }
    Section("One minute of calm") {
        Panel {
            Box(Modifier.fillMaxWidth().height(220.dp).semantics { contentDescription = listOf("Breathe in", "Breathe out", "Done")[phase] }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(180.dp).graphicsLayer {
                    val c = t % 10f
                    val k = if (still) 1f else if (t >= 60f) 0.6f else if (c < 4f) c / 4f else 1f - (c - 4f) / 6f
                    val sc = 0.5f + 0.5f * k
                    scaleX = sc; scaleY = sc
                }.clip(CircleShape).background(air.accentC))
                T(listOf("Breathe in", "Breathe out", "Done")[phase], AirType.titleM, color = air.onAccentC)
            }
            Note("In for 4 seconds, out for 6, for one minute" + if (phase < 2) " · $left s left" else "")
            // 6.0 C-51: the simulated source is never called the band's
            if (heartLive(s)) Note(if (s.out.guard.sim) "Simulated heart rate: ${s.bpm} bpm" else "Heart now ${s.bpm} bpm, from your band")
        }
    }
}

@Composable
private fun MeetingsSection(s: UiState) {
    val a = LocalActs.current
    val p = s.phone
    Section("Meetings") {
        needs("context.meetings", s)?.let { NeedsBlock(it); return@Section }
        val now = heartNowAt(s).toEpochMilli()
        val next = p.nextMeeting?.takeIf { it.end > now }
        val rest = s.day?.restingHr ?: s.restTyped
        RowGroup {
            ListRow(
                next?.let { "Next: ${it.title}" } ?: "Nothing in the next day",
                next?.let { m -> "${heartDate(Instant.ofEpochMilli(m.start).atZone(heartZone).toLocalDate())} · ${heartClock(m.start)}–${heartClock(m.end)}" + (((m.start - now) / 60_000).toInt().takeIf { it > 0 }?.let { " · in ${Fmt.dur(it)}" } ?: "") },
                Icons.Rounded.CalendarMonth,
            )
            if (heartLive(s)) {
                Divider(56.dp)
                ListRow("Heart now", rest?.let { "From your band · resting $it" } ?: "From your band, live", Icons.Rounded.Favorite, value = Fmt.bpm(s.bpm!!))
            }
            Divider(56.dp)
            SwitchRow("Calm before meetings", "Two minutes before an event: a nudge with your heart rate and a one-minute breathing circle", p.calmOn, Icons.Rounded.SelfImprovement) { a.phone(PhoneCmd.Calm(it)) }
        }
        Spacer(Modifier.height(12.dp))
        TonalButton("Breathe for 1 minute", Icons.Rounded.SelfImprovement) { a.phone(PhoneCmd.Breathe) }
        val m = p.meetings
        Spacer(Modifier.height(16.dp))
        if (m.none { it.bpm != null }) {
            Note("Earlier meetings show here with your heart rate once the band's synced minutes cover them.")
            return@Section
        }
        val top = m.filter { it.start > now - 7 * 86_400_000L && it.bpm != null }.maxByOrNull { it.bpm!! }
        top?.let { Spacer(Modifier.height(4.dp)); ToneLine("Highest this week: ${it.title}, ${Fmt.bpm(it.bpm!!)}" + (rest?.let { r -> " (${Fmt.change((it.bpm!! - r).toDouble())} over resting)" } ?: ""), null, AirType.bodyStrong) }
        Spacer(Modifier.height(16.dp))
        T("Earlier meetings", AirType.titleS)
        Spacer(Modifier.height(8.dp))
        ValueRows(m.sortedBy { it.start }.takeLast(5).reversed().map { e ->
            Triple(e.title, "${heartDate(Instant.ofEpochMilli(e.start).atZone(heartZone).toLocalDate())} · ${heartClock(e.start)}", e.bpm?.let { Fmt.bpm(it) } ?: "–")
        })
        Spacer(Modifier.height(8.dp))
        Note("Heart in a meeting = your band's synced minutes during it. Titles stay on this phone.")
    }
}

@Composable
private fun AppsSection(s: UiState) {
    val p = s.phone
    Section("Apps") {
        needs("context.apps", s)?.let { NeedsBlock(it); return@Section }
        if (p.apps.isEmpty()) {
            EmptyBlock("Apps with 10+ minutes of your band's heart rate while open show here.")
            return@Section
        }
        ValueRows(p.apps.sortedByDescending { it.bpm }.take(6).map { Triple(it.app, "${Fmt.dur(it.minutes)} with a heart reading", Fmt.bpm(it.bpm)) })
        Spacer(Modifier.height(8.dp))
        Note("Your band's average heart rate while each app was open, the last 8 days. Counts and times only; nothing from inside the apps.")
    }
}

@Composable
private fun CallsSection(s: UiState) {
    val p = s.phone
    Section("Calls and headphones") {
        val need = needs("context.calls", s)
        if (need != null) NeedsBlock(need)
        else {
            val withHr = p.calls.filter { it.second != null }
            if (withHr.isEmpty()) Note("Calls show here once the band's synced minutes cover one. Only that a call is on is read, never the number or the sound.")
            else {
                val on = withHr.map { it.second!! }.average().roundToInt()
                ValueRows(listOfNotNull(
                    Triple("On calls", "${withHr.size} call${if (withHr.size == 1) "" else "s"} · 30 days", Fmt.bpm(on)),
                    p.callDayBpm?.let { Triple("Your 30-day average", null, Fmt.bpm(it)) },
                ))
                p.callDayBpm?.let { Spacer(Modifier.height(4.dp)); ToneLine("${Fmt.change((on - it).toDouble())} bpm on calls", null) }
            }
        }
        Spacer(Modifier.height(16.dp))
        val ph = p.phones
        if (ph == null) Note("Headphones: time with them on shows once some is noted.")
        else ValueRows(listOfNotNull(
            Triple("With headphones on", "14 days", Fmt.dur(ph.onMin)),
            ph.onBpm?.let { Triple("Heart with them on", null, Fmt.bpm(it)) },
            ph.offBpm?.let { Triple("Heart with them off", null, Fmt.bpm(it)) },
        ))
        // 4.10 T12 loud listening minutes
        LoudListeningRows(s)
    }
}

@Composable
private fun DndSection(s: UiState) {
    val d = s.phone.dnd
    Section("Do Not Disturb") {
        if (d == null) EmptyBlock("Read from the phone's own setting, no access needed: noted when it changes while Air Live runs.")
        else {
            ValueRows(listOfNotNull(
                Triple("On for", "14 days", Fmt.dur(d.onMin)),
                d.onBpm?.let { Triple("Heart with it on", null, Fmt.bpm(it)) },
                d.offBpm?.let { Triple("Heart with it off", null, Fmt.bpm(it)) },
            ))
            Spacer(Modifier.height(8.dp))
            Note("Read from the phone's own setting, no access needed. Do Not Disturb often covers sleep, so its heart rate runs lower for that reason too.")
        }
    }
}

@Composable
private fun LoudnessSection(s: UiState) {
    val a = LocalActs.current
    val p = s.phone
    Section("Room loudness") {
        needs("context.noise", s)?.let { NeedsBlock(it); return@Section }
        RowGroup { SwitchRow("Measure loudness", "A number each second while this screen is open. No sound is ever kept.", p.noiseOn) { a.phone(PhoneCmd.Noise(it)) } }
        p.noiseNow?.let { db ->
            Spacer(Modifier.height(12.dp))
            ValueUnit("${db.roundToInt()}", "dB now", AirType.numL)
            Note("Rough: the microphone is not calibrated")
        }
        val pts = p.noiseDays.takeLast(120)
        if (pts.size >= 2) {
            Spacer(Modifier.height(12.dp))
            val n = pts.size
            HeartScrubChart(
                ChartData(
                    ChartKind.LINE, pts.map { it.second.toDouble() }, pts.map { heartClock(it.first) }, listOf(0, n / 2, n - 1).distinct().map { it to heartClock(pts[it].first) },
                    "dB", { "${it.roundToInt()} dB" },
                    "Room loudness, $n minute averages. Lowest ${pts.minOf { it.second }.roundToInt()}, highest ${pts.maxOf { it.second }.roundToInt()} decibels.",
                ),
                140.dp,
            )
            Spacer(Modifier.height(8.dp))
            Note("Minute averages while this screen was open." + (rWords(p.noiseR, "${pts.size} minutes")?.let { " $it" } ?: ""))
        }
        Spacer(Modifier.height(8.dp))
        Note("The bedroom check at night is in SLEEP > Phone at night.")
    }
}

@Composable
private fun PickupsSection(s: UiState) {
    val p = s.phone
    Section("Phone pick-ups") {
        needs("context.apps", s)?.let { NeedsBlock(it); return@Section }
        val k = p.pickups
        if (k == null) {
            EmptyBlock("Unlocks show here once Usage access has counted some.")
            return@Section
        }
        ValueUnit("${k.today}", "today", AirType.numL)
        k.medianGapMin?.let { T("one every ${Fmt.dur(it)} (the middle gap)", AirType.body, color = air.text2) }
        Spacer(Modifier.height(12.dp))
        HeartScrubChart(
            ChartData(
                ChartKind.BARS, k.perHour.map { it.toDouble() }, (0..23).map { "${hourWord(it)}–${hourWord((it + 1) % 24)}" }, HOUR_TICKS, "unlocks", { "${it.roundToInt()} unlocks" },
                "Phone unlocks by hour today, ${k.today} in all." + (k.perHour.indices.maxByOrNull { k.perHour[it] }?.let { " Most at ${hourWord(it)}: ${k.perHour[it]}." } ?: ""),
            ),
            120.dp,
        )
        Spacer(Modifier.height(8.dp))
        Note(
            if (k.bursts.isEmpty()) "No bursts today (4+ unlocks inside 10 minutes). Counts only."
            else "Bursts (4+ unlocks inside 10 minutes): " + k.bursts.joinToString(", ") { (t, b) -> heartClock(t) + (b?.let { " at $it bpm" } ?: "") } +
                (k.dayBpm?.let { "; your day's average $it bpm" } ?: "") + ". Counts only.",
        )
    }
}

@Composable
private fun CrowdSection(s: UiState) {
    val a = LocalActs.current
    val p = s.phone
    Section("Crowd meter") {
        needs("band", s)?.let { NeedsBlock(it); return@Section }
        RowGroup { SwitchRow("Count devices nearby", "A 10-second Bluetooth listen every 2 minutes while this screen is open. Only the count is kept.", p.crowdOn) { a.phone(PhoneCmd.Crowd(it)) } }
        p.crowdNow?.let { Spacer(Modifier.height(12.dp)); ValueUnit("$it", "devices around", AirType.numL) }
        val c = p.crowd.takeLast(30)
        if (c.size >= 2) {
            Spacer(Modifier.height(12.dp))
            val n = c.size
            HeartScrubChart(
                ChartData(
                    ChartKind.BARS, c.map { it.second.toDouble() }, c.map { heartClock(it.first) }, listOf(0, n / 2, n - 1).distinct().map { it to heartClock(c[it].first) },
                    "devices", { "${it.roundToInt()} devices" },
                    "Bluetooth devices heard, the last $n counts. Most ${c.maxOf { it.second }}, fewest ${c.minOf { it.second }}.",
                ),
                120.dp,
            )
            Spacer(Modifier.height(8.dp))
            Note("A rough crowd size." + (rWords(p.crowdR, "${p.crowd.size} counts")?.let { " $it" } ?: ""))
        }
    }
}

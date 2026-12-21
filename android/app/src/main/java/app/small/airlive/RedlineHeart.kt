package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SelfImprovement
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * 5.0 REDLINE HEART: the rev counter (KIT 4.2) over the 4.15.3 day graph, the heart number tiles and the rows. The rev
 * counter's lights are the share of your heart rate reserve in use (Zones.hrr), the bar the bpm on your zones, the lap
 * chart the band's last 3 minutes second by second, the stripes today's minutes per zone (Zones.minutes). It moves only
 * on a real beat from the band.
 */

@Composable
internal fun rlHeartBar(s: UiState): String = when {
    s.past -> heartDate(heartToday(s))
    // 6.0 row 4 (rule 2): the day, the morning numbers' window and the live state ("Sun 6 Dec · resting and HRV this morning ·
    // live now"); C-51: the simulated source is never called the band's; 6.0 P-62: each number's own window (the HRV
    // tile is the 7 nights' average)
    // round 4 P-60: with Health Connect off the morning numbers are not on show, so the bar does not name them
    // round 5 P-79: the bar names only the morning numbers on show (none before the band's first resting rate or HRV)
    else -> heartToday(s).let { d -> Fmt.date(d, d) } + " · " + listOfNotNull(
        // round 6 C-150: "this morning" only for this morning's value; an older one is named by its own day
        needs("history", s)?.let { null } ?: HeartFacts.rest(s, heartToday(s), heartZone)?.let { r ->
            if (r.date == heartToday(s)) "resting this morning" else "resting " + Fmt.date(r.date, heartToday(s))
        },
        // round 5 P-86: the HRV tile's own window: its 7-night average, else last night's reading before that average exists
        if (needs("history", s) != null) null
        else if (s.insight?.hrvStatus != null) "HRV 7 nights"
        else HeartFacts.hrv(s, heartToday(s))?.takeIf { it.date == heartToday(s) }?.let { "HRV last night" },
    ).joinToString("") { "$it · " } + when {
        heartLive(s) && s.out.guard.sim -> "simulated heart rate"
        heartLive(s) -> "live now"
        else -> RlHeartGone.words(s).first.lowercase()
    }
}

/** 6.0 C-51 / C-52: the heart words when no live reading is on show (pure; R60_1ATest). */
internal object RlHeartGone {
    /** (title, line): why no live heart rate is on show, from the link, the skin contact and the age of the last beat. */
    fun words(s: UiState): Pair<String, String> = when {
        s.connected && !s.out.guard.sim && s.contact == false ->
            "Not on your wrist" to "The band is linked but reads no skin. Wear it snug to read your heart live."
        s.connected && s.bpm != null ->
            "No beat" to "Linked, but no heart rate for ${stale(s.hrStaleS)}. Keep Share heart rate on in Google Health > Fitbit Air."
        // 6.0 C-68: the first seconds of a link wait for its first beat (the engine gives it 12 s) before blaming the setting
        s.connected && s.hrPackets == 0 && s.linkS < LINK_WAIT_S -> "Linked" to "Waiting for the first beat from your band…"
        s.connected -> "No heart rate yet" to "Linked. Turn on Share heart rate in Google Health > Fitbit Air to read your heart live."
        // round 6 C-143: the engine's reason the band does not link (Location off below Android 12, Nearby devices, Bluetooth off)
        else -> why(s.status)
            // 6.0 C-67: one set of band-link words (Linked / Searching / Not linked), the same as the band chip
            ?: if (s.scanning) "Searching" to "Looking for your band. Keep it close and on your wrist."
            else "Not linked" to "Your band is not linked to the app. Wear it, keep it close and tap Connect to read your heart live."
    }

    /** Round 6 C-143: Engine.status words for "Location is off" (a Bluetooth scan below Android 12 finds nothing with it off). */
    const val LOCATION_OFF = "Location is off. Below Android 12 the phone finds no Bluetooth band with it off: turn Location on, then tap Connect."

    /** Round 6 C-143: Engine.status words when Nearby devices is not allowed (also when Android no longer shows its dialog). */
    const val NEARBY_OFF = "Bluetooth permission is off: allow Nearby devices for Air Live in Settings > Apps > Air Live > Permissions, then tap Connect."

    /** Round 7 C-172: Engine.status words below Android 12, where the phone finds Bluetooth bands only with Location allowed. */
    const val LOCATION_PERM_OFF = "Location permission is off: below Android 12 the phone finds Bluetooth bands only with it. Allow Location for Air Live in Settings > Apps > Air Live > Permissions, then tap Connect."

    /** Round 7 C-172: the words for a missing Bluetooth scan permission: Nearby devices from Android 12, Location below it. */
    fun permOff(sdk: Int): String = if (sdk >= 31) NEARBY_OFF else LOCATION_PERM_OFF

    /** Below Android 12 a Bluetooth scan needs the phone's Location on; from 12 BLUETOOTH_SCAN is neverForLocation. */
    fun locationNeeded(sdk: Int): Boolean = sdk < 31

    /** Round 6 C-143: the status a scan starts with: [LOCATION_OFF] below Android 12 with Location off, else the search words. */
    fun scanStatus(sdk: Int, locationOn: Boolean, foundAny: Boolean): String = when {
        locationNeeded(sdk) && !locationOn -> LOCATION_OFF
        foundAny -> "Tap your band to connect. Still looking for it sharing heart rate…"
        else -> "Looking for the band. Keep Share heart rate on in Google Health (\"Waiting to connect\")."
    }

    /** Round 6 C-143: (title, line) for a status that names why the band is not linked; null when it names no reason. */
    fun why(status: String): Pair<String, String>? = when {
        status.startsWith("Location is off") -> "Location is off" to status
        // round 7 C-172: below Android 12 the missing permission is Location (also the engine's older "allow Location" words)
        status.startsWith("Location permission is off") ||
            (status.startsWith("Bluetooth permission is off") && status.contains("allow Location")) -> "Allow Location" to status
        status.startsWith("Bluetooth permission is off") -> "Nearby devices off" to status
        status.startsWith("This phone has no Bluetooth") -> "No Bluetooth" to status
        status.startsWith("Turn Bluetooth on") || status.startsWith("Bluetooth is off") -> "Bluetooth is off" to status
        status.startsWith("No band found") || status.startsWith("The band is paired but not seen") ||
            status.startsWith("Bluetooth scan failed") -> "Not found" to status
        else -> null
    }

    /** Round 6 C-143: the Band sheet's line under Status: the engine's own words while no live reading is on show. */
    fun sheetLine(s: UiState, live: Boolean): String? =
        s.status.takeIf { !live && !s.out.guard.sim && it.isNotBlank() }

    /** 6.0 C-68: as long as the engine waits for a new link's first beat before it says Share heart rate is off. */
    const val LINK_WAIT_S = 12

    /** "40 s", "3 min", "2 h 5 min". */
    fun stale(sec: Int): String = when {
        sec < 60 -> "$sec s"
        sec < 3600 -> "${sec / 60} min"
        else -> "${sec / 3600} h" + (sec % 3600 / 60).let { if (it > 0) " $it min" else "" }
    }

    /** The time of the band's newest real reading: "14:05", with its weekday when it is not [today]; null without one. */
    fun lastAt(s: UiState, today: java.time.LocalDate, zone: java.time.ZoneId): String? {
        if (s.lastHr == null || s.lastHr <= 0) return null
        val at = java.time.Instant.ofEpochMilli(s.lastHrAt ?: return null).atZone(zone)
        val clock = Fmt.clock(at.toLocalTime())
        return if (at.toLocalDate() == today) clock else Fmt.weekday(at.toLocalDate()) + " " + clock
    }
}

/** 6.0 C-52: the PULSE block's seconds (pure; R60_1ATest). */
internal object RlPulse {
    /**
     * The live store's last 180 seconds ending now (0 = no reading that second), only with 10 or more readings in them;
     * null otherwise (the block hides). Never the readings kept since the link came up: those can be hours old.
     */
    fun last3(s: UiState): List<Int>? = s.live3?.toList()?.takeIf { l -> l.count { it > 0 } >= 10 }
}

@Composable
internal fun RlHeartHome(s: UiState) {
    // 6.0 row 4: HEART, one subject (your heart: now, this morning, the week), built like the Sleep page. NOW is the live
    // number with its beat; resting and HRV under it; ONE chart (resting, 7 mornings, against your usual); two questions
    // (recovery, VO2 max). The laps, zone stripes and the day's graph moved to Live heart and Heart graph (deeper pages)
    if (!s.past) RevCounter(s)
    // round 4 P-60: Health Connect off says so here too (the live number comes from the band and stays); its numbers
    // (resting, HRV, the 7 mornings, recovery, VO2 max) are not shown from an older read as if they were current
    val off = needs("history", s)
    if (off != null) {
        val a = LocalActs.current
        Spacer(Modifier.height(8.dp))
        PitNotice("Off", PermNeeds.line(off) + " to see your resting heart, HRV and the week.", CardAction("Turn on") { a.setup(SetupCmd.TurnOn(off)) })
    } else {
        RlHeartHeads(s)
        RlRestWeek(s)
        RlHeartAsks(s)
    }
    RlDeeper(
        listOf(
            RlDeep("Heart graph", "The day, or any range, minute by minute", Icons.AutoMirrored.Rounded.ShowChart, "heartgraph"),
            RlDeep("Live heart", "Your heart now: the beat, the zone and this stretch", Icons.Rounded.MonitorHeart, RL_HEART_NOW_ROUTE), // round 6 P-100
            // 6.0 row 4 (the page map): Zones, minutes in each of your zones today
            RlDeep("Zones", "Your five zones and today's minutes in each", Icons.Rounded.Equalizer, "zones"),
            // round 4 C-57: the readiness on show carries its date and says it is worked out (ReadyWords)
            // round 6 P-97 (U2): until this morning is rated the row asks for the rating and never shows the score
            RlDeep(if (s.past) "Ready that morning" else "Ready for today", /* round 5 P-84 */ if (guessAsk(s) != null) RL_READY_ASK else s.insight?.readiness?.takeIf { needs("readiness", s) == null }?.let { r -> "${r.score} · " + ReadyWords.line(r, s.insight?.offDay != null, heartToday(s), s.insight?.advice) } ?: "Readiness and its five parts", Icons.Rounded.Speed, "readiness"),
            RlDeep("Resting heart rate", "Every morning, against your usual", Icons.Rounded.FavoriteBorder, "history"),
            RlDeep("Heart rate variability", "Every night, against your usual", Icons.AutoMirrored.Rounded.ShowChart, "hrv"),
            RlDeep("Stress", "Stress score (higher = handling it better) and stressed minutes", Icons.Rounded.SelfImprovement, "stress"), // round 6 P-106 (3): the page's name
            // round 7 C-172: the three alerts the page has (the band-off reminder is under Smart reminders)
            RlDeep("Heart alerts", "High while still, below a floor, out of zone", Icons.Rounded.NotificationsActive, "alerts"),
        ),
    )
}

/**
 * HEART's deeper page Live heart (6.0 row 4), one subject (round 6 P-100): the rev counter (the live bpm, the zone now),
 * the laps (the last 3 minutes) and the day's graph, then this stretch and the link rows ([HeartNowMore]). The zone
 * minutes are the Zones page's (HEART's Zones row and a link row here).
 */
@Composable
internal fun RlHeartNowScreen(s: UiState) = DetailScreen("Live heart", null) {
    if (!s.past) {
        // round 5 C-92: one beat loop for the page; the rev counter and the pulse head share it
        val beat = rememberBeatPulse(heartLive(s))
        RevCounter(s, onPage = true, shared = beat)
        LapChart(s, onPage = true, shared = beat)
    }
    HeartGraphPanel(s)
    HeartNowMore(s) // 6.0 C-89: the one now page
}

/** Round 6 C-150: a drop's "usual 20" written with the drop's own sign ("usual −20"), as the drop beside it. */
internal fun signedUsual(words: String): String = words.replace(Regex(" · usual (\\d+)"), " · usual \u2212$1")

/** HEART's other two headline numbers (rule 3): resting this morning and HRV, each dated and against your usual. */
@Composable
private fun RlHeartHeads(s: UiState) {
    val all = heartNums(s).associateBy { it.id }
    val items = listOfNotNull(all["history"], all["hrv"]).filter { it.need == null && it.value != null }.map { n ->
        @Composable { m: Modifier ->
            Readout(n.title, n.value + if (n.unit.isNotEmpty()) " ${n.unit}" else "", m,
                color = when (n.tone) { Tone.WATCH, Tone.LOW -> Rl.RED_TEXT; else -> air.text }, sub = n.words)
        }
    }
    if (items.isEmpty()) {
        // round 5 P-79: a read with neither number yet says so, in MOVE's form (Health Connect off has its own notice)
        if (needs("history", s) == null && s.insight != null && !s.past) {
            Spacer(Modifier.height(4.dp))
            PitNotice("No resting rate yet", "No resting heart rate or HRV yet: wear your band tonight; they show here the morning after it syncs.", null)
        }
        return
    }
    Spacer(Modifier.height(4.dp))
    RlReadouts(items)
}

/** Round 5 P-85: the 7 mornings against the usual in words, the better side first: "4 better than your usual, 1 in it, 2 above". */
internal object RestWeek {
    fun words(better: Int, inside: Int, above: Int): String = listOfNotNull(
        better.takeIf { it > 0 }?.let { "$it better than your usual" },
        inside.takeIf { it > 0 }?.let { if (better > 0) "$it in it" else "$it in your usual" },
        above.takeIf { it > 0 }?.let { if (better + inside > 0) "$it above" else "$it above your usual" },
    ).joinToString(", ")
}

/** HEART's ONE chart (rule 4): resting heart rate, the last 7 mornings, against your usual (its median as the line). */
@Composable
private fun RlRestWeek(s: UiState) {
    val nav = LocalNav.current
    val day = heartToday(s)
    val band = s.insight?.bands?.get(Kind.RESTING_HR)
    val by = s.insight?.year.orEmpty().associateBy { it.date }
    val todayRest = HeartFacts.rest(s, day, heartZone)?.takeIf { it.date == day }?.value?.toDouble()
    val days = (6 downTo 0).map { day.minusDays(it.toLong()) }
    val vals = days.map { d -> if (d == day) todayRest ?: by[d]?.rest else by[d]?.rest }
    val have = vals.filterNotNull()
    if (have.size < 2) return
    // lower is the better morning: the lowest is flagged
    val best = days.indices.filter { vals[it] != null }.minByOrNull { vals[it]!! }
    val avg = Math.round(have.average()).toInt()
    // round 4 C-99: inside the usual as the numbers are shown (whole bpm), the one rule the usual's verdicts use
    // round 5 P-85: under the usual is the better side for a resting rate, so it is named as better, never as missing it
    val sides = band?.let { b -> have.map { YourUsual.side(it, b.lo, b.hi, 1.0) } }
    val head = "average $avg bpm" + (sides?.let { sd -> " · " + RestWeek.words(sd.count { it < 0 }, sd.count { it == 0 }, sd.count { it > 0 }) } ?: "")
    val talk = "Resting heart rate, 7 mornings: " + days.indices.joinToString(", ") { i -> Fmt.weekday(days[i]) + " " + (vals[i]?.let { "${it.roundToInt()} bpm" } ?: "no reading") } +
        ". " + head.replaceFirstChar { it.uppercase() } + (band?.let { ". Your usual ${Fmt.range(it.lo, it.hi)} bpm" } ?: "") + ". Opens Resting heart rate."
    RlBlock(talk, { nav.open("history") }, Modifier.slamIn(90)) {
        // round 5 C-122: the words wrap on their own line under the title, so at 200 % nothing is cut ("IN YOUR USUAL 1 …")
        RlTitle("7 mornings")
        Spacer(Modifier.height(2.dp))
        T(head, AirType.label, color = air.text2, maxLines = 8)
        Spacer(Modifier.height(10.dp))
        LapBoard(
            days.indices.map { i -> Lap(Fmt.weekday(days[i]), vals[i], vals[i]?.let { "${it.roundToInt()}" }, now = days[i] == day, best = i == best) },
            band?.med, band?.let { "Your usual, ${Fmt.range(it.lo, it.hi)} bpm (the band; the line is its median); lower is the better morning, so those bars are bright" },
            lowerBetter = true, usual = band?.let { it.lo to it.hi }, fromLow = true,
        )
    }
}

/** HEART's two questions (rule 5): how fast do you recover, how fit is your heart. */
@Composable
private fun RlHeartAsks(s: UiState) {
    val all = heartNums(s).associateBy { it.id }
    val asks = ArrayList<RlAsk>()
    all["recovery"]?.takeIf { it.value != null }?.let { n ->
        // round 5 C-122: the drop with its sign, as the Recovery page writes it ("−19 bpm")
        // round 6 C-150: the usual drop carries the same sign as the drop ("−19 bpm · usual −20")
        asks += RlAsk("How fast do you recover?", "Recovery", "\u2212${n.value} bpm", n.words?.let { signedUsual(it) } ?: "down in 2 minutes after an effort", "recovery", "Recovery ${n.value} bpm down. ${n.words ?: ""} Opens Recovery.")
    }
    all["fitness"]?.takeIf { it.value != null && it.need == null }?.let { n ->
        asks += RlAsk("How fit is your heart?", "VO2 max", n.value!!, "ml/kg/min, from your band" + (n.words?.let { if (it.startsWith("fitness")) "\n$it" else " · $it" } ?: ""), "fitness", "VO2 max ${n.value} ml/kg/min. ${n.words ?: ""} Opens Fitness.")
    }
    RlAsks(asks)
}

/**
 * The zone's livery: round 6 P-103, the one zone palette ([Rl.zone]: the Zones bars and the heart graph use the same five),
 * so zone 4 is amber here too, never a yellow-black hatch one tap from an orange bar.
 */
private fun DrawScope.livery(z: Int, x: Float, y: Float, w: Float, h: Float, path: Path? = null) {
    val p = path ?: Path().apply { addRect(androidx.compose.ui.geometry.Rect(x, y, x + w, y + h)) }
    drawPath(p, Rl.zone(z))
}

// ---------------------------------------------------------------- the rev counter

@Composable
private fun RevCounter(s: UiState, onPage: Boolean = false, shared: BeatPulse? = null) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val bpm = s.bpm
    val z = s.zones
    val live = heartLive(s) && bpm != null
    val need = needs("live", s)
    val idle = remember { BeatPulse() }
    val pulse = shared?.let { if (live) it else idle } ?: rememberBeatPulse(live)
    val hrr = if (live && z != null) z.hrr(bpm!!) else null
    Column(Modifier.fillMaxWidth()) {
        // 6.0 P-47: the 12 lights say what they count
        // 6.0 C-58 / P-69(6): plain words, and the top says when it is the 220 − age estimate
        T("How much of your heart's range is in use, resting to your " + if (z?.estimated == false) "measured max" else "estimated max", AirType.label, color = air.text2, maxLines = 3)
        Spacer(Modifier.height(4.dp))
        ShiftLights(hrr, pulse)
        Spacer(Modifier.height(10.dp))
        when {
            live -> {
                val zn = z?.zoneOf(bpm!!) ?: 0
                val talk = "Heart now $bpm bpm" + (if (zn > 0) ", zone $zn of 5, ${ZONE_WORDS[zn]}" else "") + (if (hrr != null) ", " + z!!.pctWords(bpm!!) else "") + ". " + (z?.let { activeFromWords(it) + ". " } ?: "") + (if (onPage) "" else "Opens Live heart.") // round 6 C-150: never on Live heart itself
                // round 5 C-108: on the Live heart page itself the number opens nothing (no second copy of the page)
                Column(Modifier.fillMaxWidth().then(if (onPage) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Open Live heart") { nav.open("live") }).clearAndSetSemantics { contentDescription = talk }) {
                    Numeral("$bpm", 300.dp, Modifier.fillMaxWidth().slamIn(0), pulse = pulse)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (zn > 0) {
                            Box(Modifier.size(56.dp).clip(CircleShape).background(Rl.BONE), contentAlignment = Alignment.Center) {
                                CappedScale(1.2f) { T("$zn", AirType.numL.copy(fontSize = 34.sp, lineHeight = 38.sp), color = Rl.CARBON, maxLines = 1) }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                TFit(ZONE_WORDS[zn].uppercase(), TextStyle(fontFamily = Saira.word, fontWeight = FontWeight.Black, fontSize = 40.sp, lineHeight = 44.sp), color = Rl.YELLOW)
                                T("Zone $zn of 5 · ${z!!.rangeOf(zn).let { "${it.first}–${it.last}" }} bpm" + (if (hrr != null) " · " + z.pctShort(bpm!!) else ""), AirType.label, color = air.text2)
                            }
                        } else Column(Modifier.weight(1f)) {
                            T(if (z == null) "No zones yet" else ZONE_WORDS[0], AirType.titleS, color = air.text, maxLines = 2)
                            T(if (z == null) HeartFacts.zonesNeed(s.age) /* round 6 P-106 (5): WORKOUTS' line */ else "under zone 1 (${z.bounds[0]} bpm)", AirType.secondary, color = air.text2, maxLines = 4)
                        }
                        Spacer(Modifier.width(8.dp))
                        T("bpm", AirType.titleL.copy(fontSize = 30.sp, lineHeight = 34.sp), color = air.text, maxLines = 1)
                    }
                    if (z != null) {
                        Spacer(Modifier.height(14.dp)); RevBar(z, bpm!!, pulse)
                        // round 4 P-67: a minute below zone 1 can still be an active one (WORKOUTS counts it): said here too
                        Spacer(Modifier.height(10.dp)); T(activeFromWords(z), AirType.secondary, color = air.text2, maxLines = 3)
                    }
                }
            }
            need != null && !s.connected -> PitNotice("Off", PermNeeds.line(need) + " to read your heart live.", CardAction("Turn on") { a.setup(SetupCmd.TurnOn(need)) })
            else -> {
                // the band's newest real reading, dimmed, no red print (KIT 4.2 no reading), always with its time (6.0 C-52)
                val at = RlHeartGone.lastAt(s, heartToday(s), heartZone)
                val last = s.lastHr
                if (at != null && last != null) {
                    Numeral("$last", 220.dp, face = Rl.DIM, shade = null, stroke = null, talk = "Last reading $last bpm at $at")
                    T("Last reading · $at", AirType.label, color = air.text2)
                    Spacer(Modifier.height(10.dp))
                }
                // 6.0 C-51: linked with no beat or off the skin says so; Connect only when the band is not linked
                val (title, line) = RlHeartGone.words(s)
                PitNotice(title, line, if (s.scanning || s.connected) null else CardAction("Connect") { a.scan(); nav.band() }) // C-67: the scan shows on the Band sheet
            }
        }
    }
}

/**
 * 12 slanted lights (6 BONE, 4 YELLOW, 2 RED) lit by the share of your heart rate reserve in use (12 = 100 %); on each
 * real beat up to 2 more flare and the dark ones flash. Dark without a reading.
 */
@Composable
private fun ShiftLights(hrr: Int?, pulse: BeatPulse) {
    val base = hrr?.let { (it.coerceIn(0, 100) * 12 + 50) / 100 } ?: 0
    // 6.0 C-92: the 12 paths are built once per size (drawWithCache); a beat only changes their colours, in its own layer
    Spacer(Modifier.fillMaxWidth().height(24.dp).clearAndSetSemantics { }.graphicsLayer().drawWithCache {
        val pitch = (size.width - size.height * 0.3f) / 12f
        val bw = pitch * 0.78f
        val paths = List(12) { i -> lean(i * pitch, 0f, bw, size.height, 0.3f) }
        onDrawBehind {
            val e = if (hrr == null) 0f else pulse.e.floatValue
            val ph = pulse.ph.floatValue
            val lit = (base + (2f * e).roundToInt()).coerceAtMost(12)
            val flash = e > 0f && ph < 0.13f
            for (i in 0 until 12) {
                val on = hrr != null && i < lit
                val col = when {
                    i < 6 -> if (on) Rl.BONE else if (flash) Rl.FL_A else Rl.OFF_A
                    i < 10 -> if (on) Rl.YELLOW else if (flash) Rl.FL_B else Rl.OFF_B
                    else -> if (on) Rl.RED else if (flash) Rl.FL_C else Rl.OFF_C
                }
                drawPath(paths[i], col)
            }
        }
    })
}

/**
 * KIT LIVE-05 as a bar: 31 slanted segments from zone 1's start to your maximum, taller to the right, lit to the bpm
 * (zone 5's outlined red); a beat blips up to 3 more. Under it the zones' livery, and under each block its zone named as
 * on every page with where it starts (round 4 P-67: "Zone 4" / "Threshold" / "from 160", each line fitted to its block).
 */
@Composable
private fun RevBar(z: Zones, bpm: Int, pulse: BeatPulse) {
    val lab = AirType.label.copy(fontSize = 13.sp, lineHeight = 16.sp)
    val txt = air.text2
    val from = z.bounds[0]
    val to = max(z.max, from + 31)
    val n = 31
    fun bpmAt(i: Int) = from + (to - from) * i / n.toFloat()
    val litN = (((bpm - from).toFloat() / (to - from)) * n).coerceIn(0f, n.toFloat())
    // 6.0 C-92: the livery and its labels draw once (no state read per frame); the 31 segments' paths are built once per
    // size and only their colours follow the beat, in their own layer
    Column(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
    Box(Modifier.fillMaxWidth().height(56.dp)) {
    Spacer(Modifier.matchParentSize().graphicsLayer().drawWithCache {
        val segH0 = 26f * density
        val barH = segH0 + n * 0.55f * density
        val pitch = (size.width - barH * 0.25f) / n
        val sw = pitch * 0.7f
        val segs = List(n) { i -> val hh = segH0 + i * 0.55f * density; lean(i * pitch, barH - hh, sw, hh, 0.25f) }
        val zoneAt = IntArray(n) { i -> z.zoneOf(bpmAt(i).roundToInt()) }
        val ring = Stroke(2f * density)
        onDrawBehind {
            val e = pulse.e.floatValue
            val shown = (litN + 3f * e).coerceAtMost(n.toFloat())
            for (i in 0 until n) {
                val p = segs[i]
                val on = i < shown
                when {
                    zoneAt[i] >= 5 && on -> drawPath(p, Rl.RED)
                    zoneAt[i] >= 5 -> drawPath(p, Rl.RED, style = ring)
                    on && i >= litN -> drawPath(p, Rl.YELLOW)
                    on -> drawPath(p, Rl.BONE)
                    else -> drawPath(p, Rl.ASPHALT)
                }
            }
        }
    })
    Canvas(Modifier.matchParentSize()) {
        val segH0 = 26f * density
        val strip = 7f * density
        val barH = segH0 + n * 0.55f * density
        // the zones' livery under the bar, each as wide as its bpm span
        val y = barH + 4f * density
        fun xOf(b: Int) = ((b - from).toFloat() / (to - from) * size.width).coerceIn(0f, size.width)
        for (k in 1..5) {
            val x0 = xOf(z.bounds[k - 1])
            val x1 = if (k < 5) xOf(z.bounds[k]) else size.width
            if (x1 <= x0) continue
            livery(k, x0, y, x1 - x0 - 2f * density, strip)
        }
    }
    }
    // round 4 P-67: each block's zone, named as on every page, laid out under it at its own width (wraps nothing). Round 5
    // C-122: every name at ONE size, the smallest any block needs (no line shrunk on its own), so the rows stay in line
    val blocks = (1..5).map { k -> k to (if (k < 5) minOf(z.bounds[k], to) else to) - max(z.bounds[k - 1], from) }.filter { it.second > 0 }
    val names = blocks.map { (k, _) -> listOf("Zone $k", ZONE_WORDS[k], "from ${z.bounds[k - 1]}") }
    val tm = rememberTextMeasurer()
    val words = LocalWords.current
    val dens = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 3.dp)) {
        val total = blocks.sumOf { it.second }.toFloat()
        val scale = remember(names, maxWidth, words, dens.fontScale) {
            var r = 1f
            blocks.forEachIndexed { i, (_, span) ->
                val room = with(dens) { (maxWidth * (span / total) - 6.dp).toPx() }
                for (l in names[i]) {
                    val said = words?.get(l) ?: l
                    val w = tm.measure(if (Caps.on(lab)) Caps.up(said) else said, lab, maxLines = 1, softWrap = false).size.width
                    if (w > 0) r = minOf(r, room / w)
                }
            }
            (if (r < 1f) r * 0.97f else 1f).coerceIn(0.5f, 1f) // a hair under, so rounding never ellipsises a name
        }
        val one = lab.copy(fontSize = lab.fontSize * scale, lineHeight = lab.lineHeight * scale)
        Row(Modifier.fillMaxWidth()) {
            blocks.forEachIndexed { i, (_, span) ->
                Column(Modifier.weight(span.toFloat()).padding(end = 6.dp)) {
                    for (line in names[i]) T(line, one, color = txt, maxLines = 1)
                }
            }
        }
    }
    }
}

// ---------------------------------------------------------------- PULSE: the last 3 minutes

@Composable
private fun LapChart(s: UiState, onPage: Boolean = false, shared: BeatPulse? = null) {
    // 6.0 C-52: only the live store's last 180 seconds (ending now); no fallback to readings from hours ago
    val sec: List<Int> = RlPulse.last3(s) ?: return
    val pts = sec.filter { it > 0 }
    if (pts.size < 10) return
    val hi = pts.max(); val lo = pts.min(); val avg = pts.average().roundToInt()
    // 6.0 row 2 (C-66): only this morning's band resting rate, never a typed or older one, in a panel about now
    val rest = HeartFacts.rest(s, heartToday(s), heartZone)?.takeIf { it.date == heartToday(s) }?.value
    val live = heartLive(s)
    val pulse = shared ?: rememberBeatPulse(live)
    // round 5 C-92: the head's place is worked out once per reading, not every frame
    val head = remember(sec, lo, hi) {
        val (ya, yb) = HomeAxis.range(lo.toFloat(), hi.toFloat())
        val iLast = sec.indexOfLast { it > 0 }
        val n = sec.size
        (if (n <= 1) 0f else iLast.toFloat() / (n - 1)) to (1f - (sec[iLast].toFloat() - ya) / (yb - ya))
    }
    val nav = LocalNav.current
    val talk = "Pulse, last 3 minutes: high $hi, average $avg, low $lo" + (rest?.let { ", resting $it" } ?: "") + " bpm." + (if (onPage) "" else " Opens Live heart.") // round 6 C-150
    Column(
        Modifier.fillMaxWidth().clip(RlShape.card).background(air.surface).speck().then(if (onPage) Modifier else Modifier.clickable(role = Role.Button) { nav.open("live") }) // round 5 C-108
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp).clearAndSetSemantics { contentDescription = talk },
    ) {
        RlTitle("Pulse", "last 3 min")
        Spacer(Modifier.height(8.dp))
        val chart: @Composable (Modifier) -> Unit = { m ->
            Box(m.height(112.dp)) {
            // 6.0 C-92: the trace draws once (no beat read here); only the red head below follows the beat, in its own layer
            Canvas(Modifier.matchParentSize()) {
                val w = size.width; val h = size.height
                val (ya, yb) = HomeAxis.range(lo.toFloat(), hi.toFloat())
                val n = sec.size
                fun x(i: Int) = if (n <= 1) 0f else i.toFloat() / (n - 1) * w
                fun y(v: Number) = h - (v.toFloat() - ya) / (yb - ya) * h
                // area under the trace
                val area = Path(); val line = Path()
                var pen = false; var firstX = 0f; var lastX = 0f
                sec.forEachIndexed { i, v ->
                    if (v <= 0) return@forEachIndexed
                    if (!pen) { line.moveTo(x(i), y(v)); area.moveTo(x(i), h); area.lineTo(x(i), y(v)); firstX = x(i) } else { line.lineTo(x(i), y(v)); area.lineTo(x(i), y(v)) }
                    pen = true; lastX = x(i)
                }
                area.lineTo(lastX, h); area.lineTo(firstX, h); area.close()
                drawPath(area, Rl.TRACE)
                // sectors: one a minute
                for (k in 1..2) drawRect(Rl.CARBON, Offset(w * k / 3f - 1.5f * density, 0f), Size(3f * density, h))
                drawLine(Rl.YELLOW, Offset(0f, y(avg)), Offset(w, y(avg)), 2f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f * density, 7f * density)))
                drawPath(line, Rl.BONE, style = Stroke(3f * density, join = StrokeJoin.Miter))
                val iHi = sec.indexOf(hi); val iLo = sec.indexOf(lo)
                val t = 6f * density
                drawPath(Path().apply { moveTo(x(iHi) - t, y(hi) - t * 2.2f); lineTo(x(iHi) + t, y(hi) - t * 2.2f); lineTo(x(iHi), y(hi) - t * 0.6f); close() }, Rl.YELLOW)
                drawPath(Path().apply { moveTo(x(iLo) - t, y(lo) + t * 2.2f); lineTo(x(iLo) + t, y(lo) + t * 2.2f); lineTo(x(iLo), y(lo) + t * 0.6f); close() }, Rl.BONE)
            }
            // the head: the newest reading, a red square that kicks on each beat
            Spacer(Modifier.matchParentSize().graphicsLayer().drawBehind {
                val hx = head.first * size.width
                val hy = head.second * size.height
                val hs = 12f * density * (1f + 0.5f * pulse.e.floatValue)
                drawRect(Rl.RED, Offset(hx - hs / 2f, hy - hs / 2f), Size(hs, hs))
            })
            }
        }
        val nums: @Composable (Modifier) -> Unit = { m ->
            Column(m, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                LapNum("High", hi, Rl.YELLOW)
                LapNum("Avg", avg, air.text)
                LapNum("Low", lo, air.text)
                rest?.let { LapNum("Rest", it, air.text2) }
            }
        }
        if (LocalDensity.current.fontScale <= 1.3f) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            chart(Modifier.weight(1f).padding(end = 12.dp))
            nums(Modifier.width(104.dp))
        } else { chart(Modifier.fillMaxWidth()); Spacer(Modifier.height(8.dp)); nums(Modifier.fillMaxWidth()) }
        CappedScale(1.5f) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                T("3 min ago", AirType.secondary, Modifier.weight(1f), color = air.text2, maxLines = 1)
                T("now", AirType.secondary, color = air.text2, maxLines = 1)
            }
        }
    }
}

@Composable
private fun LapNum(label: String, v: Int, col: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        T(label, AirType.label, Modifier.weight(1f), color = air.text2, maxLines = 2)
        T("$v", AirType.numL.copy(fontSize = 26.sp, lineHeight = 28.sp), color = col, maxLines = 1)
    }
}


package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 4.15.2 "Record by itself" on Record a route (AutoRec.kt): one switch row just above Auto-pause, in the same style
 * (CLEAR rows and notes), its sub line saying what it does or what it waits for; a missing permission gets one Turn on
 * through the existing Setup flow (SetupCmd.TurnOn, the same as every card's), and its (i) sheet says how it decides.
 */

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

internal val AUTO_REC_INFO = InfoText(
    what = "Air Live records a walk, run or ride by itself, the same recording as tapping Start.",
    how = "Google Play services' activity recognition tells Air Live when you start walking, running or cycling, with Air Live " +
        "closed too. Air Live then starts the same recording as Start: the route from this phone's GPS, your band's heart rate, " +
        "auto-pause, splits and photos, with a notification that says it started by itself and has Stop. In a vehicle it never " +
        "starts, nor in demo mode. It stops 3 minutes after you went still (activity recognition says still or in a vehicle and " +
        "the GPS no longer moves, or auto-pause found you standing), and the route ends where you stopped. A recording you " +
        "started yourself is never stopped for you. If you " +
        "tap Stop on one that started by itself, the next one waits until you have been still 3 minutes and move again. It is " +
        "kept when it lasted 5 minutes or more at 1 m/s (a slow walk) or faster, on foot or by bike, the same rule as the " +
        "trail's saved workouts; a shorter or slower one is deleted and counted on this row.",
    from = "Walking, running, cycling, still: Google Play services on this phone. Route: this phone's GPS. Heart rate: your band, live.",
    good = "Activity recognition notices a walk after a minute or two, so the start of a walk may be missing from the route. " +
        "Starting with Air Live closed needs Physical activity, Location “Allow all the time” and notifications. Under " +
        "${AutoRecRule.LOW_BATTERY} % battery and not charging, or with battery saver on, it rests for the rest of the day; " +
        "while the phone is hot it waits until it cools. While it records with the screen off, GPS takes a fix every 10 s and " +
        "hands them over every 2 minutes, so Air Live stays under 1 % of the battery an hour; the activity changes cost next to nothing.",
)

/** Record a route, just above Auto-pause: 4.15.2 Record by itself (the switch, what it waits for, today's left-out count). */
@Composable
fun AutoRecRow(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val u = s.out.autoRec
    val on = AutoRecRule.on(s.out)
    val missing = if (u.playServices) AutoRecRule.missing(s.setup.snap) else null
    Gap(12)
    RowGroup {
        SwitchRow("Record by itself", AutoRecWords.sub(on, missing, u), on) {
            a.out(OutCmd.Pref(AutoRecRule.KEY, if (it) null else "0"))
            if (it && missing != null) a.setup(SetupCmd.TurnOn(missing))
        }
    }
    if (on && missing != null) { Gap(8); TonalButton("Turn on") { a.setup(SetupCmd.TurnOn(missing)) } }
    val start = u.auto?.takeIf { s.recording && it == s.trackStart }
    if (start != null) {
        Gap(8)
        Note(AutoRecWords.running(Fmt.clock(Instant.ofEpochMilli(start).atZone(ZoneId.systemDefault()).toLocalTime())))
    }
    AutoRecWords.left(u.leftToday)?.let { Gap(8); Note(it) }
    TextButton("How recording by itself works") { nav.info(AUTO_REC_INFO) }
}

// ---------------------------------------------------------------- 5.1.2 C: the AUTO RECORD block on Activity

internal const val AUTO_WHY_ROUTE = "autowhy"

/** What the block shows now. */
internal class ArNow(
    val block: ArBlock, val warn: Why?, val routes: List<SessionMeta>, val trailKm: Double?, val trailOn: Boolean,
    val trailRunning: Boolean, val left: Int, val selfStart: Long?, val missing: Perm?,
)

internal fun arNow(s: UiState, today: LocalDate, zone: ZoneId): ArNow {
    val u = s.out.autoRec
    val on = AutoRecRule.on(s.out)
    val missing = if (u.playServices) AutoRecRule.missing(s.setup.snap) else null
    val b = AutoRecBlock.of(on, s.recording, u.playServices, missing, u.facts, AutoRecRule.lowBattery(u.battery, u.charging), u.rest, u.hot)
    val routes = s.sessions.filter { it.start in u.kept && Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() == today }.sortedBy { it.start }
    val t = s.trail
    val km = t.day?.takeIf { it.date == today }?.movedKm // 6.0 C-71: driving apart
    return ArNow(
        b, if (b.state == ArState.WAITING) AutoRecBlock.warn(u.facts) else null, routes, km, t.cfg.on, t.running, u.leftToday,
        u.auto?.takeIf { s.recording && it == s.trackStart }, missing,
    )
}

/** A fix: Setup's own step where it has one, else the system page (the AutoRec part opens it). */
internal fun recFix(a: Actions, f: RecFix) {
    when (f) {
        RecFix.ALLOW_ALWAYS -> a.setup(SetupCmd.TurnOn(Perm.LOCATION_ALWAYS))
        RecFix.UNRESTRICTED -> a.setup(SetupCmd.TurnOn(Perm.BATTERY))
        RecFix.ALLOW_ACTIVITY -> a.setup(SetupCmd.TurnOn(Perm.ACTIVITY))
        RecFix.OPEN_APP -> {}
        else -> a.out(OutCmd.RecFixOpen(f))
    }
}

/**
 * The AUTO RECORD block near the top of Activity (REDLINE, and CLEAR's card): its state (recording now / on, waiting /
 * off / blocked and why, with the one fix), today's routes that started by themselves (tap = that recording), today's
 * trail km, the short ones left out, and "Why didn't it record?".
 */
@Composable
internal fun AutoRecordBlock(s: UiState) {
    if (s.past) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(LocalClock.current)
    val n = arNow(s, today, zone)
    val rl = LookNow.redline
    val hm = { t: Long -> Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime()) }
    Column(Modifier.fillMaxWidth().clip(Radius.card).background(air.surface).padding(horizontal = 16.dp, vertical = 14.dp)) {
        if (rl) RlTitle("Auto record", null) else T("Auto record", AirType.titleM, color = air.text, maxLines = 1)
        Spacer(Modifier.height(8.dp))
        val st = n.block.state
        val (bg, fg) = when (st) {
            ArState.RECORDING -> (if (rl) Rl.RED_PLATE else air.live) to (if (rl) Rl.BONE else air.onAccent)
            ArState.WAITING -> (if (rl) Rl.BONE else air.accentC) to (if (rl) Rl.CARBON else air.onAccentC)
            ArState.OFF -> air.surface2 to air.text
            ArState.BLOCKED -> (if (rl) Rl.YELLOW else air.watch) to (if (rl) Rl.CARBON else air.onAccent)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clip(Radius.sm).background(bg).padding(horizontal = 10.dp, vertical = 4.dp)) { T(ArWords.state(st), AirType.titleS, color = fg, maxLines = 1) }
            if (st == ArState.RECORDING) { Spacer(Modifier.width(12.dp)); T(TrackMath.clock(s.recordS), AirType.numL, color = air.text, maxLines = 1) }
        }
        Spacer(Modifier.height(8.dp))
        when (st) {
            ArState.RECORDING -> {
                val km = s.trackStats?.distanceM?.let { Fmt.dist(it) }
                T(listOfNotNull(km, n.selfStart?.let { "started by itself at ${hm(it)}" } ?: "started by you").joinToString(" · "), AirType.body, color = air.text)
                Spacer(Modifier.height(8.dp))
                TonalButton("Open the recording") { nav.open("record") }
            }
            ArState.WAITING -> T("Starts by itself when you walk, run or ride, with Air Live closed too. Stops 3 min after you stop.", AirType.body, color = air.text)
            ArState.OFF -> {
                T("A walk is recorded only when you tap Start.", AirType.body, color = air.text)
                Spacer(Modifier.height(8.dp))
                FilledButton("Turn on") {
                    a.out(OutCmd.Pref(AutoRecRule.KEY, null))
                    n.missing?.let { a.setup(SetupCmd.TurnOn(it)) }
                }
            }
            ArState.BLOCKED -> {
                T(n.block.reason ?: "", AirType.body, color = air.text)
                val p = n.block.perm
                val f = n.block.fix
                val word = if (p != null) "Turn on" else f?.let { ArWords.fix(it) }
                if (word != null) {
                    Spacer(Modifier.height(8.dp))
                    FilledButton(word) { if (p != null) a.setup(SetupCmd.TurnOn(p)) else if (f != null) recFix(a, f) }
                }
            }
        }
        n.warn?.let { w ->
            Spacer(Modifier.height(8.dp))
            Note(w.line)
            w.fix?.let { f -> ArWords.fix(f)?.let { word -> Spacer(Modifier.height(6.dp)); TonalButton(word) { recFix(a, f) } } }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(if (rl) 2.dp else 1.dp).background(air.divider))
        Spacer(Modifier.height(6.dp))
        T(ArWords.routes(n.routes.size), AirType.label, color = air.text2, maxLines = 2)
        for (r in n.routes) {
            val mins = ((r.end - r.start) / 60_000).toInt()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { a.pickSession(r.start); nav.open("record") },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T(hm(r.start), AirType.bodyStrong, color = air.text, maxLines = 1)
                Spacer(Modifier.width(12.dp))
                T("${Fmt.dist(r.metres)} · ${Fmt.dur(mins)}", AirType.body, Modifier.weight(1f), air.text2, maxLines = 1)
                T("Open", AirType.label, color = air.accent, maxLines = 1)
            }
        }
        Spacer(Modifier.height(4.dp))
        T(ArWords.trail(n.trailOn, n.trailRunning, n.trailKm), AirType.secondary, color = air.text2, maxLines = 2)
        ArWords.left(n.left)?.let { Spacer(Modifier.height(2.dp)); T(it, AirType.secondary, color = air.text2, maxLines = 2) }
        // 5.1.2 part 2: the battery line (only once the power log has something), a tap opens Battery use
        PowerBlockLine(s)
        // 6.0 P-48: blocked, the reason and its fix are already above: no second "why" link
        if (st != ArState.BLOCKED) { Spacer(Modifier.height(4.dp)); TextButton("Why didn't it record?") { nav.open(AUTO_WHY_ROUTE) } }
    }
}

internal val AUTO_WHY_INFO = InfoText(
    what = "Why a walk was or was not recorded by itself today, from Air Live's recording health log.",
    how = "Air Live keeps a small log on this phone of what decides a recording by itself: the activity changes Google " +
        "Play services sent, each start it tried and whether Android started or refused it, the GPS fixes the trail got " +
        "each hour, the still fixes, the phone's step counter every 15 minutes, and the phone's settings that stop apps in " +
        "the background (battery saver, battery use, location all the time, Android's standby group). This page reads " +
        "today's log in plain words. A walk the step counter saw with no walk reported starts the day's trail by itself.",
    from = "Air Live's own log on this phone (14 days, no places in it; Delete all history removes it).",
    good = "The step counter only counts while the phone is carried. Some phone makers stop background apps unless " +
        "auto-start is allowed for Air Live; then the 15-minute check does not run and the log shows it.",
)

/** "Why didn't it record?": today's log in plain words, each reason with its one fix. */
@Composable
fun AutoWhyScreen(s: UiState) {
    val a = LocalActs.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(LocalClock.current)
    val now = LocalClock.current.millis()
    val u = s.out.autoRec
    val recorded = s.sessions.count { it.start in u.kept && Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() == today }
    val why = RecWhy.of(u.log, today, zone, now, recorded, u.facts, s.trail.cfg.on)
    val d = RecDay.of(u.log, today, zone)
    val hm = { t: Long -> Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime()) }
    DetailScreen("Why didn't it record?", AUTO_WHY_INFO) {
        Section("Today") {
            for ((i, w) in why.withIndex()) {
                if (i > 0) Gap(10)
                T(w.line, AirType.body, color = air.text)
                w.fix?.let { f -> ArWords.fix(f)?.let { word -> Gap(6); TonalButton(word) { recFix(a, f) } } }
            }
        }
        Section("What the log saw today") {
            RowGroup {
                ListRow("Activity changes", "walk, run or ride: ${d.walks}", value = "${d.changes}")
                ListRow("Starts tried", "started ${d.started} · refused ${d.refused}", value = "${d.tried}")
                ListRow("15-minute checks", d.lastCheck?.let { "last at ${hm(it)}" } ?: "none ran today", value = "${d.checks}")
                ListRow("Trail GPS fixes", if (d.triggers > 0) "started from the step count: ${d.triggers}" else null, value = "${d.fixes}")
            }
        }
    }
}

/** Settings > Permissions: 5.1.2 "Allow auto-start" on phones whose maker stops background apps (its own page). */
@Composable
internal fun AutoStartSection(s: UiState) {
    if (!s.out.autoRec.facts.makerPage) return
    val a = LocalActs.current
    Section("Auto-start") {
        Note("Your phone's maker stops background apps unless auto-start is allowed. Allow it for Air Live so walks record with Air Live closed.")
        Gap(8)
        TonalButton("Allow auto-start") { recFix(a, RecFix.AUTO_START) }
    }
}

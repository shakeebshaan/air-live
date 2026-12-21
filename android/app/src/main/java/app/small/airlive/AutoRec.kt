package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max

/*
 * Air Live 4.15.2 "Record by itself" (user ask, 13 Dec 2026, on the Record a route screen: "Automatically record").
 * - Start: Play services' activity recognition (the C3 / D26 registration, DoingReceiver) reports a walk, run or ride
 *   beginning (ENTER of WALKING, RUNNING or ON_BICYCLE): the same recording as a Start tap starts (Engine.recordByItself:
 *   the record service, GPS, the band's heart, auto-pause, splits, photos). In a vehicle it never starts one; nor with the
 *   switch off, another recording running, a permission missing, or the battery under 10 % and not charging.
 * - Stop: only a recording that started by itself, 3 minutes after it went still (activity recognition's STILL or
 *   IN_VEHICLE, or auto-pause's own still test; the earlier one that still holds). The route ends where the stillness
 *   began. A recording you started is never stopped for you. Stop tapped on one that started by itself: none starts again
 *   until you have been still 3 minutes or more and move again.
 * - Keep: D9's rule (AutoWorkout.passes: 5 minutes or more at 1 m/s or more, on foot or by bike); a shorter or slower one
 *   is deleted quietly and counted on the row ("2 short ones left out today"). Kept ones are ordinary recordings, marked
 *   "started by itself" in the list.
 * - D9's after-the-fact save skips a leg that overlaps a saved recording or the one running ([AutoRecMachine.overlaps]).
 * Logic here is pure (JVM tests: AutoRecTest); the phone side (the receiver's decisions, battery, the state file, the
 * engine) is in AutoRecAndroid.kt, the row in ClearAutoRec.kt.
 */

/** The fixed rule and its switch ("ar.on": on unless switched off, "0"; the user asked for it on). */
object AutoRecRule {
    const val KEY = "ar.on"
    /** Still this long ends a recording that started by itself. */
    const val STILL_MS = 3 * 60_000L
    /** Under this battery (%) and not charging, none starts (5.1.3: 20, was 10; and it rests for the rest of the day). */
    const val LOW_BATTERY = BatteryGuard.LOW
    /** A move reported later than this after it happened (a late delivery) starts nothing. */
    const val STALE_MS = 10 * 60_000L
    /** How many kept starts are remembered for the list's "started by itself". */
    const val KEPT_N = 200

    fun on(o: OutUi): Boolean = o.pref(KEY) != "0"

    fun moving(d: Doing): Boolean = d == Doing.WALK || d == Doing.RUN || d == Doing.BIKE

    /** What it needs, in the order the row asks: Physical activity, Location, Location all the time, Notifications. */
    val NEEDS: List<Perm> = listOf(Perm.ACTIVITY, Perm.LOCATION, Perm.LOCATION_ALWAYS, Perm.NOTIFY)

    /** The first permission missing on this phone; "all the time" is not needed while Air Live is on screen. */
    fun missing(s: PermSnapshot, onScreen: Boolean = false): Perm? = NEEDS.firstOrNull { p ->
        PermLogic.applies(p, s.sdk) && !(p == Perm.LOCATION_ALWAYS && onScreen) && !PermLogic.on(p, s)
    }

    fun lowBattery(pct: Int?, charging: Boolean): Boolean = pct != null && pct < LOW_BATTERY && !charging
}

/** What Record by itself remembers between activity changes (its own small preferences file, one line). */
data class AutoRecState(
    /** The start (ms) of the recording running that started by itself; null = none. */
    val auto: Long? = null,
    /** What started it. */
    val mode: Doing? = null,
    /** Still or in a vehicle since (ms), from activity recognition, after the last move; null = moving or not known. */
    val stillSince: Long? = null,
    /** The last move activity recognition reported (ms). */
    val moveAt: Long? = null,
    /** Stop was tapped on one that started by itself: none starts until 3+ minutes still, then a move. */
    val held: Boolean = false,
    /** Starts of the ones kept (the list marks them), the newest [AutoRecRule.KEPT_N]. */
    val kept: List<Long> = emptyList(),
    /** Starts of the short ones left out, the last 2 days (the row counts today's). */
    val left: List<Long> = emptyList(),
    /** 5.1.3: the day Auto record rests and why ("2026-12-15|the battery fell under 20 %"); null = none. */
    val rest: String? = null,
) {
    fun line(): String = listOf(
        auto?.toString().orEmpty(), mode?.name.orEmpty(), stillSince?.toString().orEmpty(), moveAt?.toString().orEmpty(),
        if (held) "1" else "0", kept.joinToString(";"), left.joinToString(";"), rest?.replace(',', ' ').orEmpty(),
    ).joinToString(",")

    /** Why it rests on [today] (a date key, "2026-12-15"), null = it does not. */
    fun restOn(today: String): String? = rest?.takeIf { today.isNotEmpty() && it.substringBefore('|') == today }?.substringAfter('|')

    companion object {
        fun parse(s: String?): AutoRecState {
            val p = s?.split(',') ?: return AutoRecState()
            if (p.size < 7) return AutoRecState()
            fun longs(x: String) = x.split(';').mapNotNull { it.toLongOrNull() }
            return AutoRecState(
                p[0].toLongOrNull(), Doing.of(p[1]), p[2].toLongOrNull(), p[3].toLongOrNull(), p[4] == "1", longs(p[5]), longs(p[6]),
                p.getOrNull(7)?.takeIf { it.contains('|') },
            )
        }
    }
}

/** Why a change of activity started no recording. */
enum class NoStart { NOT_A_MOVE, OUT_OF_ORDER, HELD, OFF, DEMO, RECORDING, STALE, PERMISSION, BATTERY, HOT }

/** The phone when a change comes in. */
data class AutoRecEnv(
    val now: Long,
    val on: Boolean = true,
    /** Demo mode (4.14 W5): nothing real is started from outside the screen (C-24). */
    val demo: Boolean = false,
    /** Any recording running (yours or one that started by itself). */
    val recording: Boolean = false,
    val missing: Perm? = null,
    val battery: Int? = null,
    val charging: Boolean = false,
    /** 5.1.3: battery saver on (Auto record rests for the day). */
    val saver: Boolean = false,
    /** 5.1.3: today's date key ("2026-12-15"; empty = not known, no rest kept). */
    val today: String = "",
    /** 5.1.3: Android says the phone is hot (severe or above): nothing starts until it cools. */
    val hot: Boolean = false,
)

/** One step: the new state, what to start (null = nothing) and why not. */
data class AutoRecStep(val st: AutoRecState, val start: Doing?, val why: NoStart?)

object AutoRecMachine {
    /** One activity change from Play services (feed them in time order). */
    fun mark(st: AutoRecState, m: DoingMark, env: AutoRecEnv): AutoRecStep {
        if (!AutoRecRule.moving(m.what)) {
            // still or in a vehicle: the stillness starts at the first such change after the last move
            if (st.moveAt != null && m.t < st.moveAt) return AutoRecStep(st, null, NoStart.OUT_OF_ORDER)
            return AutoRecStep(st.copy(stillSince = st.stillSince ?: m.t), null, NoStart.NOT_A_MOVE)
        }
        val wasStill = st.stillSince
        if (wasStill != null && m.t < wasStill) return AutoRecStep(st, null, NoStart.OUT_OF_ORDER)
        var n = st.copy(stillSince = null, moveAt = max(st.moveAt ?: m.t, m.t))
        // 5.1.3: under 20 % off the charger or battery saver on: Auto record rests for the rest of the day
        val guard = BatteryGuard.why(env.battery, env.charging, env.saver)
        // (5.1.3 review: only while Record by itself is on, so turning it on later that day does not find an old rest)
        if (env.on && guard != null && env.today.isNotEmpty() && n.restOn(env.today) == null) n = n.copy(rest = env.today + "|" + guard)
        if (n.held) {
            // after Stop on one that started by itself: only a move after 3+ minutes still frees it
            if (wasStill != null && m.t - wasStill >= AutoRecRule.STILL_MS) n = n.copy(held = false)
            else return AutoRecStep(n, null, NoStart.HELD)
        }
        val why = when {
            !env.on -> NoStart.OFF
            env.demo -> NoStart.DEMO
            env.recording -> NoStart.RECORDING
            env.now - m.t > AutoRecRule.STALE_MS -> NoStart.STALE
            env.missing != null -> NoStart.PERMISSION
            env.hot -> NoStart.HOT
            guard != null || n.restOn(env.today) != null -> NoStart.BATTERY
            else -> null
        }
        return AutoRecStep(n, if (why == null) m.what else null, why)
    }

    /**
     * Once a second while a recording runs: where to cut it (ms) when the one that started by itself has been still
     * [AutoRecRule.STILL_MS]; null = carry on (and always null for a recording you started). Still = activity recognition's
     * still or vehicle, counted from the last time GPS still saw you moving after it ([movedAt], [gpsMovedAt]: a ride Play
     * services calls "in a vehicle" goes on while the GPS moves), or auto-pause's open pause ([pausedFrom], unless activity
     * recognition saw a move after it): the earlier of the two.
     */
    fun stopAt(st: AutoRecState, now: Long, recording: Boolean, trackStart: Long?, pausedFrom: Long?, movedAt: Long?): Long? {
        val a = st.auto ?: return null
        if (!recording || trackStart != a) return null
        val ar = st.stillSince?.let { s -> if (movedAt != null && movedAt > s) movedAt else s }
        val gps = pausedFrom?.takeIf { st.moveAt == null || st.moveAt <= it }
        val still = listOfNotNull(ar, gps).minOrNull() ?: return null
        return if (now - still >= AutoRecRule.STILL_MS) max(still, a) else null
    }

    /**
     * The last time (ms) at or after [since] that GPS showed you moving: a fix at 1 m/s or more by its GPS speed with the fix
     * before it too, or (fixes with no GPS speed) 30 m or more from a fix 30 to 60 s before it; null = none.
     */
    fun gpsMovedAt(track: List<Pt>, since: Long): Long? {
        var i = track.lastIndex
        while (i >= 1 && track[i].t >= since) {
            val p = track[i]
            val q = track[i - 1]
            val ps = p.spd
            val qs = q.spd
            val moving = if (ps != null && qs != null) ps >= AutoPauseRule.GO_MPS && qs >= AutoPauseRule.GO_MPS else {
                var j = i - 1
                while (j >= 0 && track[j].t > p.t - 30_000) j--
                j >= 0 && p.t - track[j].t <= 60_000 && p.acc <= TrackMath.MAX_ACC && track[j].acc <= TrackMath.MAX_ACC &&
                    TrackMath.dist(track[j], p) >= 30.0
            }
            if (moving) return p.t
            i--
        }
        return null
    }

    /**
     * A recording that started at [start] stopped ([cut] != null: by itself, or cut off by Android), [secs] long to its last
     * point with [metres] in [movingSecs] of moving time: keep it? One you started: always. One that started by itself:
     * D9's rule, else it is counted as left out; Stop tapped on it holds the next start.
     */
    fun stopped(st: AutoRecState, start: Long, cut: Long?, secs: Long, metres: Double, now: Long, movingSecs: Long = secs): Pair<AutoRecState, Boolean> {
        if (st.auto != start) return st to true
        val keep = AutoWorkout.passes(st.mode ?: Doing.WALK, secs, metres, movingSecs)
        return st.copy(
            auto = null, mode = null, held = st.held || cut == null,
            kept = if (keep) (st.kept + start).takeLast(AutoRecRule.KEPT_N) else st.kept,
            left = if (keep) st.left else st.left.filter { now - it < 2 * 86_400_000L } + start,
        ) to keep
    }

    /** Switched off: the running one becomes an ordinary recording (you stop it), nothing is held. */
    fun off(st: AutoRecState): AutoRecState = st.copy(auto = null, mode = null, held = false, stillSince = null)

    /** Left out on [today]. */
    fun leftOn(st: AutoRecState, today: LocalDate, zone: ZoneId): Int = st.left.count { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today }

    /** D9: a leg from [from] to [to] overlaps a saved recording, or the one running since [running]. */
    fun overlaps(sessions: List<SessionMeta>, from: Long, to: Long, running: Long? = null): Boolean =
        sessions.any { it.start < to && it.end > from } || (running != null && running < to)
}

/** What the row on Record a route draws. */
data class AutoRecUi(
    /** The start of the recording running that started by itself (null = none). */
    val auto: Long? = null,
    val held: Boolean = false,
    /** Starts of kept recordings that started by themselves (the list marks them). */
    val kept: Set<Long> = emptySet(),
    /** Short ones left out today. */
    val leftToday: Int = 0,
    val battery: Int? = null,
    val charging: Boolean = false,
    /** Google Play services' activity recognition on this phone (without it nothing can start by itself). */
    val playServices: Boolean = true,
    /** 5.1.2 C: the phone's state now (battery use, saver, location, standby bucket, the maker's auto-start). */
    val facts: RecFacts = RecFacts(),
    /** 5.1.2 C: today's recording health log (and the state line in force at midnight). */
    val log: List<RecEvent> = emptyList(),
    /** 5.1.3: why Auto record rests today (the battery fell under 20 %, battery saver), null = it does not. */
    val rest: String? = null,
    /** 5.1.3: Android says the phone is hot: nothing starts by itself until it cools. */
    val hot: Boolean = false,
)

/** The row's words (plain English, CLEAR). */
object AutoRecWords {
    fun sub(on: Boolean, missing: Perm?, u: AutoRecUi): String = when {
        !on -> "Off: a recording starts only when you tap Start"
        !u.playServices -> "Needs Google Play services, which this phone does not have"
        missing != null -> "Needs ${missing.short}: tap Turn on below"
        u.hot -> "Paused while the phone is hot: it starts again once the phone cools"
        u.rest != null -> "Paused for today: ${u.rest}. It starts again tomorrow"
        AutoRecRule.lowBattery(u.battery, u.charging) -> "Waiting: the battery is under ${AutoRecRule.LOW_BATTERY} % and not charging"
        u.held -> "Waiting: you stopped the last one, so the next starts after 3 min still, when you move"
        else -> "Starts when you walk, run or ride, stops 3 min after you stop. Keeps walks of 5 min or more."
    }

    fun left(n: Int): String? = when {
        n <= 0 -> null
        n == 1 -> "1 short one left out today: under 5 min, or slower than a walk."
        else -> "$n short ones left out today: under 5 min, or slower than a walk."
    }

    fun running(clock: String): String = "This one started by itself at $clock. It stops 3 min after you stop moving."

    /** Stop tapped on one that started by itself and too short to keep (an automatic stop says nothing). */
    const val TAPPED_LEFT = "Not kept: it started by itself and was under 5 min, or slower than a walk."
}

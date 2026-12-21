package app.small.airlive

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.roundToInt

/*
 * Air Live 6.0, critic round 6: the REDLINE pages and words the round-6 product critic placed.
 * - P-100: Live heart holds one subject (the live bpm, the zone now, this stretch). Strain, heartbeats and the live
 *   calories have their own pages here, each opened by a link row with the figure that page shows; Mark a moment opens
 *   from Tools (Show was there already).
 * - P-98: F35 On this day is WEEK's page; X15 week catch-up is a WEEK row, X11 to X13 (pace, race, plan) a row on
 *   MOVE > Steps today, X16 on-par streaks a row on both catch-up pages.
 * - P-97: U2's agreement line under the readiness score; P-99: the Body weather switch's REDLINE words.
 */

/** The route prefix of these pages ("rl-more:strain"). */
const val RL_MORE_ROUTE = "rl-more:"

/** A page of this file by its id (after [RL_MORE_ROUTE]). */
@Composable
fun RlMoreRoute(id: String, s: UiState) {
    when (id) {
        "strain" -> DetailScreen("Strain", null) { StrainToday(s) }
        "beats" -> DetailScreen("Heartbeats", null) { Heartbeats(s) }
        "calories" -> DetailScreen("Calories, live", null) { CaloriesLiveSection(s) }
        "mark" -> DetailScreen("Markers", null) { ShakeMarkSection(s) }
        "onthisday" -> RlOnThisDayScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---------------------------------------------------------------- P-100: one heartbeat figure, Live heart's link rows

/**
 * Round 6 P-100 / C-91: ONE heartbeat count. Today's is the Heart graph's "Total beats today": the day the graph draws
 * (the merged day of the band's live readings and its synced minutes, [UiState.heartToday]) from the day's start to
 * now, counted by [DayMath.beats] (each minute's value, gaps up to 30 minutes filled). A past day, or no merged day yet
 * (the graph then reads the kept day off the main thread): the band's synced count.
 */
object BeatsNow {
    /** The merged day's beats up to [nowMs] (the Heart graph's count: the same minutes, the same span). */
    fun of(h: HeartDay, nowMs: Long): Long = DayMath.beats(h.bpm, ((nowMs - h.startMs) / 60_000L).toInt().coerceIn(0, h.minutes))

    /** Today's day as the Heart graph draws it, when it is [day]'s and holds a reading (never an older day's as today's). */
    fun merged(s: UiState, day: LocalDate): HeartDay? = if (s.past) null else s.heartToday?.takeIf { it.date == day && it.has() }

    /** The one count every page prints for [day]: the graph's day to now, else the band's synced count. */
    fun shown(s: UiState, day: LocalDate, nowMs: Long): Long? = merged(s, day)?.let { of(it, nowMs) } ?: s.insight?.beatsToday

    /** "Since you started" with today's count swapped for [today] (the days before stay the band's kept counts). */
    fun since(s: UiState, today: Long): Long? {
        val i = s.insight ?: return null
        return i.beatsSince?.let { it - (i.beatsToday ?: 0L) + today }
    }

    const val TODAY = "About this many today: your band's live and synced minutes up to now, as the Heart graph counts them"
    const val FROM = "Your band's minutes, live and synced. Worked out by Air Live."
}

/** Round 6 P-100: Live heart's other subjects, one link row each to its own page, each with the figure that page shows. */
@Composable
internal fun RlLiveLinks(s: UiState) {
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    val day = heartToday(s)
    val z = s.zones
    val inZones = z?.let { zz -> dayMinutes(s, day)?.first?.let { Zones.minutes(it, zz) } }?.let { m -> (1..5).sumOf { m[it] } }
    val strain = s.insight?.strain?.today?.takeIf { z != null }
    val beats = BeatsNow.shown(s, day, now)
    Spacer(Modifier.height(4.dp))
    RowGroup {
        ListRow(
            "Zone minutes", if (s.past) "That day's minutes in each of your five zones" else "Today's minutes in each of your five zones",
            Icons.Rounded.Equalizer, value = inZones?.let { Fmt.dur(it) }, chevron = true,
        ) { nav.open("zones") }
        Divider(56.dp)
        ListRow("Strain", "Effort from your minutes in each zone, against your usual", Icons.Rounded.Bolt, value = strain?.let { "$it points" }, chevron = true) { nav.open(RL_MORE_ROUTE + "strain") }
        Divider(56.dp)
        ListRow(
            "Heartbeats", if (s.past) "That day's count, an estimate" else "Today's count and since you started, an estimate",
            Icons.Rounded.FavoriteBorder, value = beats?.let { Fmt.count(it) }, chevron = true,
        ) { nav.open(RL_MORE_ROUTE + "beats") }
        if (!s.past) {
            Divider(56.dp)
            ListRow("Calories, live", "An estimate from your heart rate, age and weight", Icons.Rounded.LocalFireDepartment, chevron = true) { nav.open(RL_MORE_ROUTE + "calories") }
        }
    }
}

// ---------------------------------------------------------------- P-98: F35 On this day (WEEK), the catch-up rows

/** Round 6 P-98: the words of the catch-up rows (WEEK, MOVE > Steps today) and of WEEK's On this day row. */
object RlCatch {
    const val WEEK_TITLE = "This week so far against your usual"
    const val WEEK_SUB = "What each day left needs, and your on-par streaks"
    const val PACE_TITLE = "Catch up with your usual"
    /** Round 7 P-119: "your usual day", the name its ghost line has in the Steps today chart the row sits under. */
    const val PACE_SUB = "Race your usual day, pace lines and a catch-up plan"
    /**
     * Round 8 P-127 (2): the race's own head on the page [PACE_SUB] opens, in the row's words and its ghost line's ("Your
     * usual"), so one race has one name. What the old head protected, and still does: the race is against the middle of
     * their own same weekdays by this clock time (raceInfo says so), nothing set for them.
     */
    const val RACE_HEAD = "Race your usual day"
    const val DAY_TITLE = "On this day"
    const val DAY_SUB = "The same date a month ago and a year ago"
}

/** F35: one earlier day set beside today ([ago] "A month ago"). */
class ThenDay(val ago: String, val date: LocalDate, val rec: DayRec?)

object OnThisDayWords {
    /** A kept day with something to show: steps, a night or a resting rate. */
    fun has(r: DayRec?): Boolean = r != null && (r.stepsAll != null || r.night != null || r.rest != null)

    /** Nothing kept a month or a year back yet: says from when the app keeps days. */
    fun empty(first: LocalDate?): String =
        "Nothing to set beside today yet: the same date a month ago shows here once Air Live has kept it" + (first?.let { " (days kept since ${Fmt.dayMonth(it)})" } ?: "") + "."

    /** TalkBack's one line for a block. */
    fun talk(t: ThenDay): String {
        val r = t.rec ?: return "${t.ago}, ${Fmt.dayMonth(t.date)}: not kept."
        return "${t.ago}, ${Fmt.dayMonth(t.date)}: " + listOfNotNull(
            r.stepsAll?.let { "${Fmt.count(it)} steps" }, r.night?.let { (if (it.staged) "asleep " else "in bed ") + Fmt.dur(it.asleep) }, r.rest?.let { "resting ${it.roundToInt()} bpm" },
        ).joinToString(", ") + ". Opens that day."
    }
}

/**
 * Round 6 P-98, F35 "On this day": the same date a month ago and a year ago, steps, the night that ended that morning
 * and the resting rate, each with today's beside it (the gap); a block opens that day as it stood that evening.
 */
@Composable
internal fun RlOnThisDayScreen(s: UiState) = DetailScreen(RlCatch.DAY_TITLE, null) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val day = heartToday(s)
    val o = s.insight?.onThisDay
    val now = s.insight?.year?.lastOrNull { it.date == day }
    val stepsNow = StepsNow.steps(s, day, clock.zone)?.toInt() ?: now?.stepsAll
    val restNow = HeartFacts.rest(s, day, clock.zone)?.takeIf { it.date == day }?.value
    val days = listOf(ThenDay("A month ago", day.minusMonths(1), o?.month), ThenDay("A year ago", day.minusYears(1), o?.year)).filter { OnThisDayWords.has(it.rec) }
    if (days.isEmpty()) { PitNotice("Nothing yet", OnThisDayWords.empty(o?.first ?: s.insight?.year?.firstOrNull()?.date), null); return@DetailScreen }
    days.forEachIndexed { i, t ->
        val r = t.rec!!
        if (i > 0) Spacer(Modifier.height(Space.cardGap))
        RlBlock(OnThisDayWords.talk(t), { a.hist(HistCmd.ViewDay(t.date)) }, Modifier.slamIn(90 * (i + 1))) {
            RlTitle(t.ago, Fmt.date(t.date, day))
            Spacer(Modifier.height(10.dp))
            val items = ArrayList<@Composable (Modifier) -> Unit>()
            r.stepsAll?.let { v -> items += { m -> Readout("Steps", Fmt.count(v), m, sub = stepsNow?.let { n -> (if (s.past) "that day " else "today ") + Fmt.count(n) + if (s.past) "" else " so far" }) } }
            // 6.0 C-63: a night with no stages is time in bed, and says so
            r.night?.let { n -> items += { m -> Readout(if (n.staged) "Asleep" else "In bed", Fmt.dur(n.asleep), m, sub = now?.night?.let { l -> (if (s.past) "that night " else "last night ") + (if (l.staged) "" else "in bed ") + Fmt.dur(l.asleep) }) } }
            r.rest?.let { v -> items += { m -> Readout("Resting", "${v.roundToInt()} bpm", m, sub = restNow?.let { (if (s.past) "that morning " else "this morning ") + "$it bpm" }) } }
            RlReadouts(items)
        }
    }
    Spacer(Modifier.height(8.dp))
    Note("Tap a day to see the whole app as it stood that evening.")
}

// ---------------------------------------------------------------- P-97: U2's agreement line; P-99: the switch's words

/** Round 6 P-97: HEART's Ready for today row before this morning is rated (the score waits for the rating). */
const val RL_READY_ASK = "Rate how you feel first: 10 seconds, then your score"

/** Round 6 P-97: the line under the readiness score once this morning is rated (it opens Guess, then see). */
object GuessAgree {
    const val EMPTY = "Rate a morning on HEART > Ready for today, before your readiness shows."

    fun words(st: GuessStats?, rated: Int): String =
        if (st != null) "Your feeling and the score agree on ${st.agree} of ${st.compared} mornings"
        else "How your feeling and the score agree shows from ${GuessMath.MIN} rated mornings · $rated so far"
}

/**
 * Round 6 P-99: G26's switch in REDLINE names the page the sky is drawn on. Round 7 P-111: its words are the picture's
 * rule, the day's call (ReadyWords.word), never the score's height: a READY score under a "Take it easy" call is clouded.
 */
object RlSky {
    const val TITLE = "Body weather on Ready for today"
    const val SUB = "A sky across the top of HEART > Ready for today: clear on a ready day, a few clouds on a steady day, cloud on a take-it-easy day, a storm on an off day. Tap it for the reasons."
}

/** Round 7 P-110: Show > Body weather while this morning's rating is still to give (the score waits, as on Ready for today). */
object RlSkyAsk {
    const val VALUE = "Rate first"
    const val SUB = "this morning · your score shows once you rate how you feel"
}

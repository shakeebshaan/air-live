package app.small.airlive

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

// 4.6 Numbers you can trust, the explanation layer (fork S): W6 thin-data guard, W9 method version on every score,
// W10 source tag on every number, W11 tap a sentence to see its numbers, W12 what this number is not.
// Pure logic here (JVM tests); the screens in ClearExplain.kt.

// ---------------------------------------------------------------- W10 where a number comes from

/** W10: one tag per number. [means] is said in the (i) sheet. */
enum class Src(val word: String, val means: String) {
    LIVE("Band live", "Band live: your band over Bluetooth, about once a second."),
    SYNCED("Band synced", "Band synced: your band through Google Health and Health Connect, usually 10 to 40 minutes late."),
    PHONE("Phone", "Phone: this phone's own sensors and what you log on it."),
    WORKED("Worked out", "Worked out: Air Live computed it on this phone from the readings named above."),
    /** 4.11 I3: a chest strap or arm band you paired yourself (standard Bluetooth Heart Rate service). */
    STRAP("Strap live", "Strap live: a chest strap or arm band you paired, over Bluetooth, about once a second, with the gap between each beat."),
}

object Sources {
    /** Every SummaryCard title in the app and its tag (ExplainTest walks the sources so none is missed). */
    val CARDS: Map<String, Src> = mapOf(
        // Today
        "Readiness" to Src.WORKED, "Heart now" to Src.LIVE, "Steps" to Src.SYNCED, "Last night" to Src.SYNCED,
        "Move reminder" to Src.PHONE, "Next meeting" to Src.PHONE, "Your week" to Src.WORKED, "On this day" to Src.SYNCED,
        "Resting heart rate" to Src.SYNCED, "Heart rate variability" to Src.SYNCED, "Stress" to Src.WORKED,
        "Recovery test" to Src.WORKED, "Fitness" to Src.SYNCED, "Heart alerts" to Src.LIVE, "Your heart in your day" to Src.WORKED,
        "Fact of the day" to Src.WORKED, "Your year" to Src.WORKED, "Workout advice" to Src.WORKED, "Workout result" to Src.WORKED,
        "Your day in one line" to Src.WORKED, "Tonight's sleep" to Src.WORKED, "Tonight's data" to Src.SYNCED,
        "Share heart rate" to Src.LIVE, "Days since" to Src.WORKED, "Going out" to Src.WORKED, "Best slot today" to Src.WORKED,
        "Your floor" to Src.WORKED,
        // Activity
        "Hourly circuit" to Src.WORKED, "Calories burned" to Src.SYNCED, "Workouts" to Src.SYNCED, "Record a route" to Src.PHONE,
        "Today's trail and places" to Src.PHONE, "Eating and fasting" to Src.PHONE, "Weight" to Src.WORKED, "Phone sensors" to Src.PHONE,
        "Heart tests" to Src.WORKED,
        // Sleep
        "Sleep score" to Src.WORKED, "Sleep debt" to Src.WORKED, "Sleep rhythm" to Src.WORKED, "What helps your sleep" to Src.WORKED,
        "Phone at night" to Src.PHONE,
        // Trends
        "Your numbers" to Src.SYNCED, "Records and streaks" to Src.WORKED, "Every day of the year" to Src.SYNCED,
        "Body clock" to Src.WORKED, "Week by hour" to Src.WORKED, "Compare two days" to Src.SYNCED, "Go to a day" to Src.SYNCED,
        "Big numbers" to Src.WORKED,
    ) + X47.cards + X48.cards + X49.cards + X410.cards + X411.cards + X412.cards + X413.cards + X414.cards + X414b.cards

    fun card(title: String): Src? = CARDS[title]

    /** Day series Air Live adds up itself from the band's minutes (the rest are the band's own day values). */
    private val WORKED_DAY = setOf("beats", "wear", "stress", "hrAvg")

    fun series(def: SeriesDef): Src = when {
        def.lab -> if (def.fam == Fam.MOVE) Src.PHONE else Src.WORKED
        def.ofDay == null || def.key in WORKED_DAY -> Src.WORKED
        else -> Src.SYNCED
    }
}

/** W10: the card's source word for TalkBack (Band live, Band synced, Phone, Worked out); null = none. */
fun cardTagWord(title: String): String? = Sources.card(title)?.word

// ---------------------------------------------------------------- W9 method versions

/** One change to a score's formula: [v] from [date] (build [build]). */
class MethodChange(val v: Int, val date: LocalDate, val build: String, val what: String)

/** A worked-out score and its formula's history, newest last. */
class Method(val key: String, val name: String, val log: List<MethodChange>) {
    val v: Int get() = log.last().v
    val now: MethodChange get() = log.last()
}

/** A rework of the back-dated score history: on [date], from methods set [from] to [to] (a missing old set = null). */
data class Rework(val date: LocalDate, val from: Int?, val to: Int) {
    fun line(): String = "$date,${from ?: ""},$to"

    companion object {
        fun parse(s: String): Rework? = try {
            val p = s.split(',')
            Rework(LocalDate.parse(p[0]), p.getOrNull(1)?.toIntOrNull(), p[2].toInt())
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * W9: every score's method and its version, from the project's own history (git log of Insights.kt and Zones.kt):
 * 3.1 (7 Dec 2026) brought the scores; 4.1 (8 Dec 2026) let the zones use a measured maximum (A21), which moves zone
 * minutes and so strain, training load and the stress score's effort part; 4.6 (9 Dec 2026) leaves tagged days (W2)
 * out of the 30-day usual ranges; 6.0 (18 Dec 2026, critic rounds 6 and 7, one build) moves the sleep score's heart dip,
 * fitness age's age, the HRV range's window and the steps of a day (round 7 C-172). [ALG] names the back-dated score
 * history (History.kt ScoreHistory).
 */
object Methods {
    private val D31 = LocalDate.of(2026, 12, 7)
    private val D41 = LocalDate.of(2026, 12, 8)
    private val D46 = LocalDate.of(2026, 12, 9)
    private val D60 = LocalDate.of(2026, 12, 18)
    private const val TAGS = "days you tag (sick, injured, travel, festival, band off) are left out of the 30 days it compares against"
    private const val REAL_MAX = "the zones can use your measured maximum (Heart tests, real maximum) instead of 220 − age when you switch it on"

    val all: List<Method> = listOf(
        Method("readiness", "Readiness", listOf(
            MethodChange(1, D31, "3.1", "HRV 30 %, resting heart rate 25 %, sleep 25 %, skin temperature 10 %, breathing 10 %, each against your own 30 days before"),
            MethodChange(2, D46, "4.6", TAGS),
        )),
        Method("sleepScore", "Sleep score", listOf(
            MethodChange(1, D31, "3.1", "length 40, deep + REM 20, awake 15, regular bedtime 15, heart dip 10"),
            // round 7 C-172: round 6 C-127 (the dip's day), round 7 P-109 / C-127 (that day's own sleep out), C-154 (no night,
            // no score), C-160 (the split nights older than 30 days joined again): one build, one row
            MethodChange(2, D60, "6.0", "the heart dip compares the night with the waking hours (08:00 to 22:00) of the day before the morning you woke, that day's own sleep left out; a day with no night of its own keeps no score; a night broken by a short wake counts as one night on every kept day, not only the last 30"),
        )),
        Method("stressScore", "Stress score", listOf(
            MethodChange(1, D31, "3.1", "your body's response 30, effort against recovery 40, sleep patterns 30"),
            MethodChange(2, D41, "4.1", "$REAL_MAX (it moves the effort part)"),
            MethodChange(3, D46, "4.6", TAGS),
        )),
        Method("debt", "Sleep debt", listOf(
            MethodChange(1, D31, "3.1", "minutes short of your sleep need over the last 14 nights, minus minutes over it, never below 0"),
        )),
        Method("hrv7", "HRV, 7 nights", listOf(
            MethodChange(1, D31, "3.1", "the average of the last 7 nights' HRV, needing 5 of them, against your range from the 60 nights before"),
            MethodChange(2, D46, "4.6", "days you tag (sick, injured, travel, festival, band off) are left out of the 60 nights the range comes from; the average itself is unchanged"),
            // round 7 C-172 for C-156: the range's window
            MethodChange(3, D60, "6.0", "the range is the middle half of the 30 days before the 7 nights, so none of the 7 is in it; it needs 7 nights with HRV there, tagged days left out"),
        )),
        Method("load", "Training load", listOf(
            MethodChange(1, D31, "3.1", "the last 7 days' zone minutes against your average week of the last 28"),
            MethodChange(2, D41, "4.1", REAL_MAX),
        )),
        Method("strain", "Strain", listOf(
            MethodChange(1, D31, "3.1", "the day's minutes, each counted by its zone (1 to 5)"),
            MethodChange(2, D41, "4.1", REAL_MAX),
            MethodChange(3, D46, "4.6", "days you tag (sick, injured, travel, festival, band off) are left out of the 28 days its usual by this hour comes from; today's strain itself is unchanged"),
        )),
        Method("fitAge", "Fitness age", listOf(
            MethodChange(1, D31, "3.1", "the band's VO2 max against published age norms: 25 + (49 − VO2 max) ÷ 0.42 years"),
            // round 7 C-172 for round 6 C-74: the age it reads
            MethodChange(2, D60, "6.0", "it uses the age you set even before a resting heart rate is known (it had waited for the zones, which need both)"),
        )),
        // round 7 C-172 for round 6 C-126 / round 7 C-151 / round 8 P-124: the steps a kept day holds (the steps history, Records, the streak)
        Method("steps", "Steps", listOf(
            MethodChange(1, D31, "3.1", "the band's steps for the day, summed by Health Connect"),
            MethodChange(2, D60, "6.0", "a day keeps the band's count plus this phone's steps after the band's last steps that day (the band flat or charging), never this phone's whole-day count on top; a day the band counted none keeps this phone's count; kept when the day closes"),
        )),
    )

    private val byKey = all.associateBy { it.key }

    fun of(key: String): Method? = byKey[key]

    /** The history's name: grows with every new version (versions only go up), so a change works it all out again. */
    val ALG: Int get() = all.sumOf { it.v }

    /** Where the rework log is kept (filesDir/trust, set by [TrustPart] at start; null in JVM tests until set). */
    @Volatile var logDir: File? = null
    private val pending = ArrayList<Rework>()

    /** The score history was worked out again because the methods changed from [old] to [ALG]: log it. */
    @Synchronized
    fun reworked(dir: File, old: Int?, today: LocalDate = LocalDate.now()) {
        val r = Rework(today, old, ALG)
        val d = logDir
        if (d == null) { pending += r; return }
        append(d, listOf(r))
        TrustPart.onRework()
    }

    /** At start: the log folder is known; write what came before it. */
    @Synchronized
    fun attach(dir: File) {
        logDir = dir
        if (pending.isNotEmpty()) { append(dir, pending.toList()); pending.clear() }
    }

    private fun append(dir: File, rs: List<Rework>) {
        try { dir.mkdirs(); File(dir, LOG).zAppend(rs.joinToString("") { it.line() + "\n" }) } catch (_: Exception) {}
    }

    fun read(dir: File): List<Rework> = try {
        File(dir, LOG).takeIf { it.exists() }?.zLines()?.mapNotNull(Rework::parse).orEmpty()
    } catch (_: Exception) {
        emptyList()
    }

    const val LOG = "methods.log"

    /** The rework that brought [m]'s current version into the history (the first one on or after its date), if any. */
    fun reworkFor(m: Method, reworks: List<Rework>): Rework? = reworks.filter { !it.date.isBefore(m.now.date) && it.to >= ALG }.minByOrNull { it.date }

    /** "Method v2 since 8 Dec 2026 (4.1): what changed." */
    fun line(m: Method): String = "Method v${m.v} since ${dateWords(m.now.date)} (${m.now.build}): ${m.now.what}."

    fun dateWords(d: LocalDate): String = "${d.dayOfMonth} ${d.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.UK)} ${d.year}"
}

// ---------------------------------------------------------------- W12 what a number is not, and which number a sheet is

/**
 * One number the app shows. [whats]: the constant start of its (i) sheets' "What it is"; [keys]: screen titles and
 * history names; [card]: the Today/tab card that shows it (for its sum); [method]: [Methods] key; [basis]: [Bases] id.
 */
class Num(
    val id: String, val src: Src, val whats: List<String>, val not: String, val weak: String,
    val keys: List<String> = emptyList(), val card: String? = null, val method: String? = null, val basis: String? = null,
)

object Explain {
    private const val WRIST = "Wrist readings come from light through the skin: a loose band or a moving arm makes them jump."
    private const val NOT_MEDICAL = "Not a medical test or a diagnosis."
    private const val SYNC_LATE = "Synced readings reach the phone 10 to 40 minutes late, so today's last hour may be missing."

    val NUMS: List<Num> = listOf(
        // ---- Today and Heart
        Num("readiness", Src.WORKED, listOf("How ready your body is", "Readiness, "),
            "Not a training plan and not a medical check: a comparison of last night with your own usual.",
            "It rests on the band's night readings; a night with the band loose or off makes it shaky.",
            keys = listOf("Readiness"), card = "Readiness", method = "readiness", basis = "readiness"),
        Num("heartNow", Src.LIVE, listOf("Your heart rate now, sent by your band"),
            "Not an ECG: one number about once a second, not each beat's shape.", "$WRIST They also lag a few seconds behind a fast change.",
            keys = listOf("Heart now"), card = "Heart now"),
        Num("reserve", Src.WORKED, listOf("How hard your heart is working: 0"),
            "Not effort as you feel it, and not a safe limit.",
            "It rests on the maximum in use: 220 − age can be 10 or more beats off for you, so a measured maximum (Heart tests, once switched on) is closer."),
        Num("zones", Src.WORKED, listOf("Five heart zones from your own resting"),
            "Not training advice: bands on your own heart rate reserve.",
            "The maximum is an estimate unless you measured it; wrist lag smears minutes across a zone's edge."),
        Num("nowVsUsual", Src.WORKED, listOf("Your heart now against what it usually is at"),
            "Not a warning: an hour-by-hour comparison.", "An hour needs several weeks of minutes before its usual is fair; coffee, heat and stairs move it."),
        Num("strain", Src.WORKED, listOf("How much effort your heart has put in today.", "Strain, "),
            "Not calories and not muscle work: minutes counted by their zone.",
            "Only minutes with a reading count; a workout with the band off counts nothing.", method = "strain", basis = "strain"),
        Num("beats", Src.WORKED, listOf("Every beat of your heart, counted", "Heartbeats, "),
            "Not counted beat by beat: each minute's heart rate added up.", "Gaps up to 30 minutes are filled in a straight line; longer gaps count nothing."),
        Num("hrv7", Src.WORKED, listOf("Your heart rate variability over the last 7", "HRV, 7 nights, "),
            "Not a stress or illness test: a 7-night average against your own range.",
            "Night HRV moves with alcohol, a late meal, a hard day and a loose band.",
            keys = listOf("Heart rate variability"), card = "Heart rate variability", method = "hrv7", basis = "hrv7"),
        Num("stressScore", Src.WORKED, listOf("How well your body handled the day's stress", "Stress score, "),
            "Not stress as you feel it: body signals only, never your mood.",
            "A heart rate raised by heat, coffee or illness looks the same as stress.",
            keys = listOf("Stress"), card = "Stress", method = "stressScore", basis = "stressScore"),
        Num("recovery", Src.WORKED, listOf("How fast your heart settles after an effort", "How far your heart rate came down 1 and 2"),
            "Not a fitness test result: one effort's drop.", "Moving or talking during the 2 minutes makes the drop look smaller.",
            keys = listOf("Recovery test"), card = "Recovery test"),
        Num("fitAge", Src.WORKED, listOf("The age whose average VO2 max matches yours", "Fitness age, "),
            "Not your health age: one number set against population averages.",
            "It rests on the band's VO2 max estimate, which is itself a guess from heart rate and pace.",
            keys = listOf("Fitness"), card = "Fitness", method = "fitAge", basis = "fitAge"),
        Num("walkEff", Src.WORKED, listOf("How much ground your heart buys on an easy walk"),
            "Not fitness by itself: distance per beat on easy walks.", "Hills, heat and a heavy bag change it as much as fitness does."),
        Num("context", Src.WORKED, listOf("Your band's heart rate set against your day"),
            "Not proof a meeting or an app raised your heart: things that happened at the same time.",
            "Synced minutes arrive late and short events fall between readings.", keys = listOf("Your heart in your day"), card = "Your heart in your day"),
        Num("dayHeart", Src.SYNCED, listOf("Your heart rate across the day"),
            "Not every beat: one value a minute, live or synced.", "$SYNC_LATE $WRIST"),
        Num("zoneMinutes", Src.WORKED, listOf("Minutes in each heart zone in the range"),
            "Not effort as you feel it.", "Each minute is put in one zone by its average; a minute that crossed a zone's edge counts once."),
        Num("hrDist", Src.WORKED, listOf("How many minutes of the day sat at each heart"),
            "Not a judgement: how the day's minutes spread out.", "Only worn minutes count; a band off for hours leaves them out."),
        Num("rises", Src.WORKED, listOf("A tag at each rise of "),
            "Not an alert and not a cause: a mark where the line rose.", "Synced minutes smooth short rises away."),
        Num("dayHeartNums", Src.WORKED, listOf("The day's heart numbers, each against your u"),
            "Not a check-up: each number against your own middle half.", "Needs 7 earlier days for a usual; a day with long gaps reads low."),
        // ---- Activity
        Num("forecast", Src.WORKED, listOf("Where today's steps are heading if the rest "),
            "Not a target or a promise: the rest of today at your usual pace.",
            "A day unlike your usual makes it wrong; steps reach the phone only when the band syncs.", card = "Steps", basis = "forecast"),
        Num("still", Src.WORKED, listOf("Stretches of the day you sat still."),
            "Not a count of sitting: the band cannot tell sitting from standing still.", "Stretches with the band off look still; steps sync late."),
        Num("circuitHeart", Src.WORKED, listOf("How hard the same circuit works your heart"),
            "Not fitness itself: the heart's work for one circuit.", "Sleep, heat and coffee move it as much as fitness does."),
        Num("workoutEffort", Src.WORKED, listOf("How hard the workout was and how fast your h"),
            "Not calories or muscle work.", "Wrist heart rate lags at the start of a hard effort and misses short spikes."),
        Num("load", Src.WORKED, listOf("How much training the last 7 days held", "Training load, "),
            "Not a measure of fitness or of tiredness.", "Only heart effort counts: strength work and a still wrist count low.",
            method = "load", basis = "load"),
        Num("recoverTime", Src.WORKED, listOf("About how long your body needs after your la"),
            "Not a rule: a rough guide.", "It is built from fixed hours per effort, adjusted by your sleep and tests, not measured in your body."),
        Num("perBeat", Src.WORKED, listOf("How far each heartbeat carried you"),
            "Not the heart's efficiency on its own.", "Phone GPS distance drifts under trees and between buildings."),
        Num("hills", Src.WORKED, listOf("What the hills cost your heart"),
            "Not a measure of leg strength.", "Phone GPS height is rough: a few metres off on each point."),
        Num("outdoorSleep", Src.WORKED, listOf("Whether your days outdoors go with"),
            "Not a cause: a link between two things.", "Outdoor time comes from the phone's location; few nights make a link shaky."),
        Num("energy", Src.WORKED, listOf("Calories eaten set against calories burned."),
            "Not a measured energy balance.", "The band's calorie burn is an estimate and food logs miss things."),
        Num("neat", Src.WORKED, listOf("The movement of an ordinary day"),
            "Not workouts.", "A band on the wrist misses steps while you push a trolley or a pram."),
        Num("weight", Src.WORKED, listOf("Where your weight is heading"),
            "Not your weight today: a smoothed trend of your weigh-ins.",
            "Water, salt and the time of day move one weigh-in by a kilo or more; the band does not weigh you.",
            card = "Weight"),
        Num("beatsPerStep", Src.WORKED, listOf("How many heartbeats each step takes"),
            "Not fitness by itself.", "Phone cadence and wrist heart rate both lag a few seconds behind a change of pace."),
        Num("spikes", Src.WORKED, listOf("Quick rises in your heart rate the phone cou"),
            "Not an alarm and not a diagnosis.", "The phone sees only some causes; stairs climbed with the phone left on a desk look unexplained."),
        Num("daysSince", Src.WORKED, listOf("How many days since a hard effort"),
            "Not advice on when to train.", "A workout the band did not record does not count.", card = "Days since"),
        Num("goingOut", Src.WORKED, listOf("The best one or two windows today"),
            "Not a weather service.", "The forecast is for the area, not your street, and changes through the day.", card = "Going out"),
        Num("floor", Src.WORKED, listOf("Your minimum day: "),
            "Not a goal to beat: the least you want each day.", "A day the band was off can miss its steps.", card = "Your floor"),
        // ---- Sleep
        Num("night", Src.SYNCED, listOf("Your band's main sleep that ended"),
            "Not lab sleep staging.", "Wrist stages can be off by minutes; lying still awake can count as light sleep.",
            keys = listOf("Last night"), card = "Last night"),
        Num("nightHeart", Src.WORKED, listOf("Your heart rate through the night"),
            "Not a sleep test.", "A night with the band loose leaves gaps that make the dip look smaller."),
        Num("sleepScore", Src.WORKED, listOf("Our own sleep score out of 100", "Sleep score, "),
            "Not how rested you feel: five measured parts of the night.",
            "Sleep stages from the wrist can be off by minutes, which moves the deep + REM part.",
            keys = listOf("Sleep score"), card = "Sleep score", method = "sleepScore", basis = "sleepScore"),
        Num("debt", Src.WORKED, listOf("The sleep you owe over the last 14 nights.", "Sleep debt, "),
            "Not a medical measure: minutes against the need you set.", "Naps are not counted; a night the band missed counts as no night.",
            keys = listOf("Sleep debt"), card = "Sleep debt", method = "debt", basis = "debt"),
        Num("rhythm", Src.WORKED, listOf("How regular your bed and wake times are"),
            "Not your body clock itself: how much your bedtime moves.", "A night the band was not worn drops out; naps are not counted.",
            keys = listOf("Sleep rhythm"), card = "Sleep rhythm", basis = "rhythm"),
        Num("daylight", Src.WORKED, listOf("Your minutes outdoors in daylight against"),
            "Not a cause: a link.", "Outdoor time is guessed from the phone's location and the sun's times."),
        Num("helps", Src.WORKED, listOf("What the day before went with"),
            "Not a cause: what went with better nights for you so far.", "Few nights on one side make a link shaky; the chance check (N11) drops most such links.",
            keys = listOf("What helps your sleep"), card = "What helps your sleep", basis = "helps"),
        Num("phoneNight", Src.PHONE, listOf("Your phone use around your band's nights"),
            "Not screen time in general: use around the band's nights.", "The phone cannot see another screen; the band's bedtime can be off by minutes.",
            keys = listOf("Phone at night"), card = "Phone at night"),
        Num("lightsOut", Src.WORKED, listOf("When to put the lights out tonight"),
            "Not a bedtime rule: arithmetic from your alarm and your need.", "An alarm on another device is not seen; your need is the one you set.",
            card = "Tonight's sleep"),
        Num("alarmWake", Src.WORKED, listOf("How each night ended"),
            "Not how rested you are.", "The band's wake time can be off by a few minutes; stages are kept only for the newest night."),
        // ---- Trends
        Num("records", Src.WORKED, listOf("Your best days of all the days kept"),
            "Not all-time records: only the days kept on this phone.", "Days the band was not worn count as empty, which can end a run.",
            keys = listOf("Records and streaks"), card = "Records and streaks", basis = "records"),
        Num("clock", Src.WORKED, listOf("Your heart's daily rhythm"),
            "Not a sleep or body-clock test: a 24-hour wave fitted to your heart rate.", "Late nights, travel and naps pull the wave; it needs 5 days and is steadier from 14.",
            keys = listOf("Body clock"), card = "Body clock", basis = "clock"),
        Num("weekGrid", Src.WORKED, listOf("Your usual week, hour by hour"),
            "Not a plan: averages of your weeks.", "Each weekday has only about 4 days behind it in 28; one odd day moves its hours.",
            keys = listOf("Week by hour"), card = "Week by hour", basis = "weekgrid"),
        Num("big", Src.WORKED, listOf("Your year and your month in big numbers."),
            "Not exact: the band's distance added up.", "Band distance comes from steps and a stride guess unless GPS was on.",
            keys = listOf("Big numbers"), card = "Big numbers"),
        Num("fact", Src.WORKED, listOf("One true line a day"),
            "Not advice: a pattern from your own days.", "Only as complete as the days kept on this phone."),
        Num("year", Src.WORKED, listOf("Your year from the days kept"),
            "Not a full year when fewer days are kept.", "Days the band was not worn count as empty."),
        // ---- Band and data, cloud
        Num("wear", Src.WORKED, listOf("How many hours a day the band recorded", "Time worn, "),
            "Not sleep or activity: hours with a heart reading.", "A minute counts only if the band sent a heart reading for it."),
        Num("cloud", Src.SYNCED, listOf("Readings Google keeps only in its cloud"),
            "Not read from Health Connect: Google's own figures.", "The methods are Google's and not published."),
        Num("smooth", Src.WORKED, listOf("Shows how your band's heart rate steps"),
            "Not the band's accuracy: how often it repeats or jumps.", "A few minutes of readings say little; longer runs say more."),
        // ---- Heart tests (live readings, worked out)
        Num("breathSync", Src.WORKED, listOf("Breathe with the circle", "Breathing sync, "),
            NOT_MEDICAL, "One try's result; posture and talking change it.", keys = listOf("Breathing sync")),
        Num("standUp", Src.WORKED, listOf("How far your heart jumps when you stand up", "Stand-up rise, "),
            NOT_MEDICAL, "Coffee, heat and how long you lay still move it; wrist lag can miss the peak."),
        Num("calm", Src.WORKED, listOf("How long your heart takes to settle after a ", "Time to calm, "),
            NOT_MEDICAL, "Shifts with what came before; a few spikes make a thin average."),
        Num("intervals", Src.WORKED, listOf("Interval recovery, "),
            NOT_MEDICAL, "Depends on the work and rest numbers you chose."),
        Num("poincare", Src.LIVE, listOf("Each second's heart rate against the next"),
            "Not heart rhythm analysis: the band sends one rounded number a second, not beat times.", WRIST),
        Num("realMax", Src.WORKED, listOf("The highest heart rate you held in the last ", "Your real maximum, "),
            "Not your true maximum unless you went all out in the last 90 days.", "A wrist spike held 10 s can still be a glitch."),
        Num("liveKcal", Src.WORKED, listOf("Calories so far today, moving between the ba"),
            "Not measured: the band's figure plus an estimate since its last sync.", "Heart-rate calorie formulas can be 20 % or more off for one person."),
        Num("steady", Src.PHONE, listOf("How still you held the phone", "Steady hand, "),
            NOT_MEDICAL, "Phone sensors differ; compare only tries on this phone."),
        Num("sway", Src.PHONE, listOf("How much your upper body swayed", "Balance, "),
            NOT_MEDICAL, "Where you hold the phone changes it; compare only tries held the same way."),
        Num("jump", Src.PHONE, listOf("How high you jumped", "Jump height, "),
            "Not a lab jump test.", "Bending the knees on landing makes the time in the air, and the height, too long."),
        Num("gait", Src.PHONE, listOf("How even your steps are", "Step evenness, "),
            NOT_MEDICAL, "Needs the phone in a front pocket; a bag or a hand changes it."),
        Num("floors", Src.PHONE, listOf("Floors you climb or go down"),
            "Not the band's floor count: the phone's air pressure.", "Wind, doors and air conditioning move the pressure a little."),
        Num("stepsBoth", Src.PHONE, listOf("Steps per hour from your band and from this "),
            "Not a test of which is right.", "The phone counts only while carried; the band counts only while worn."),
        Num("session", Src.WORKED, listOf("Your heart before, during and after anything"),
            "Not a cause: your heart around what you tagged.", "Short tags fall between synced readings; live readings fill them."),
        Num("walkVo2", Src.WORKED, listOf("An estimate of your VO2 max", "Walk test VO2 max, "),
            "Not a lab VO2 max test.", "The walk-test formula is an estimate for groups; GPS distance errors change it."),
        Num("asleep", Src.WORKED, listOf("How long your heart takes to settle to a sle", "Heart settled in bed, "),
            "Not the time you fell asleep: the time your heart settled.", "Reading in bed or a warm room delays the settle."),
        Num("drift", Src.WORKED, listOf("How much your heart rate crept up", "Heart drift, "),
            NOT_MEDICAL, "Needs a steady pace on flat ground; heat makes it larger."),
        Num("ymca", Src.WORKED, listOf("The YMCA 3-minute step test"),
            "Not a lab fitness test.", "Step height and pace must match the test; a wrist reading after stopping lags."),
        Num("tosses", Src.PHONE, listOf("The phone on your mattress counts"),
            "Not sleep staging.", "A partner or a pet moving the mattress counts too."),
        Num("indoorSpeed", Src.PHONE, listOf("Speed and distance indoors"),
            "Not GPS: steps times your stride.", "Your stride changes with speed; a treadmill's own display may differ."),
        Num("warmup", Src.WORKED, listOf("Warm-up time, "), NOT_MEDICAL, "Depends on how fast you start."),
        Num("cooldown", Src.WORKED, listOf("Cool-down time, "), NOT_MEDICAL, "Moving after the stop makes it longer."),
        Num("repeat", Src.WORKED, listOf("Repeated readings, "),
            "Not the band's accuracy.", "A steady heart can repeat a value for real."),
        // ---- the day series' history screens (numberInfo: "<name>, one number a day.")
        Num("steps", Src.SYNCED, listOf("Steps, "), "Not distance or effort: a count of arm swings the band reads as steps.",
            "Pushing a trolley or a pram hides steps; a bumpy ride can add some.", keys = listOf("Steps")),
        Num("distance", Src.SYNCED, listOf("Distance, "), "Not GPS: the band's steps times its stride guess.",
            "Off by 5 to 10 % when your stride differs from the band's guess.", keys = listOf("Distance")),
        Num("kcal", Src.SYNCED, listOf("Calories burned, "), "Not measured: the band's own estimate.",
            "Heart-rate calorie formulas can be 20 % or more off for one person.", keys = listOf("Calories burned")),
        Num("rest", Src.SYNCED, listOf("Resting heart rate, "), "Not your lowest beat: the band's resting value for the day.",
            "The band's method is its own; a short night or a late meal raises it.", keys = listOf("Resting heart rate"), card = "Resting heart rate", basis = "restUsual"),
        Num("hrv", Src.SYNCED, listOf("HRV, "), "Not a stress or illness test: one night's RMSSD from the band.",
            "Night HRV moves with alcohol, a late meal and a loose band.", keys = listOf("HRV")),
        Num("breath", Src.SYNCED, listOf("Breathing, "), "Not measured at the nose: worked out by the band from heart rhythm.",
            "A restless night gives fewer good minutes to read it from.", keys = listOf("Breathing")),
        Num("spo2", Src.SYNCED, listOf("SpO2, "), "Not a medical oximeter reading.",
            "Wrist oxygen readings are rough; a tight or loose band and cold hands move them.", keys = listOf("SpO2")),
        Num("skin", Src.SYNCED, listOf("Skin temperature, "), "Not body temperature: the skin under the band against its own usual.",
            "A warm room, a blanket or the band's fit move it.", keys = listOf("Skin temperature")),
        Num("vo2", Src.SYNCED, listOf("VO2 max, "), "Not a lab test: the band's estimate from heart rate and pace.",
            "It changes slowly and only after runs or walks the band can use.", keys = listOf("VO2 max")),
        Num("weighIns", Src.SYNCED, listOf("Weight, "), "Not measured by the band: weigh-ins you log in its app.",
            "Water, salt and the time of day move one weigh-in by a kilo or more.", keys = listOf("Weight")),
        Num("hrAvg", Src.WORKED, listOf("Average heart rate, "), "Not your resting or working heart rate: the mean of the day's worn minutes.",
            "A day with the band off for hours leaves those minutes out.", keys = listOf("Average heart rate")),
        Num("stressMin", Src.WORKED, listOf("Stress minutes, "), "Not stress you feel: minutes with the heart up while nothing moved.",
            "Heat, coffee and illness raise the heart the same way.", keys = listOf("Stress minutes"), basis = "stressMin"),
        Num("sleep", Src.SYNCED, listOf("Sleep, "), "Not time in bed: the band's minutes asleep.",
            "Lying still awake can count as asleep.", keys = listOf("Sleep")),
        Num("deep", Src.SYNCED, listOf("Deep sleep, "), "Not lab sleep staging.",
            "Wrist stages can be off by minutes.", keys = listOf("Deep sleep")),
        Num("rem", Src.SYNCED, listOf("REM sleep, "), "Not lab sleep staging.",
            "Wrist stages can be off by minutes.", keys = listOf("REM sleep")),
    ) + X47.nums + X48.nums + X49.nums + X410.nums + X411.nums + X412.nums + X413.nums + X414.nums + X414b.nums

    /** Sheets that explain a feature, a page or a picture, not one number: no "what it is not" lines, with the reason. */
    val FEATURES: Map<String, String> = mapOf(
        "A nudge when you have sat still too long." to "a reminder setting",
        "The order of Today's cards" to "a layout setting",
        "Before the morning scores show, you rate" to "your own ratings, compared with the scores (each score has its own sheet)",
        "Your own Google account" to "an account setting",
        "Where every number in Air Live comes from" to "a page about all numbers",
        "How smoothly Air Live draws on this phone." to "about the app, not your body",
        "Why a walk was or was not recorded by itself today" to "a reading of Air Live's own recording health log, not a number",
        "Hold your heart inside a band" to "a game", "A chase in sound." to "a game", "One minute: tap the panel" to "a game",
        "Two minutes of slow breathing while your" to "a game", "Each Monday, three goals set" to "goals you set",
        "You choose apps" to "a tool you set",
        "Lanes under the graph" to "a chart layout (each lane's number has its own sheet)",
        "Short tests you start yourself." to "a list of tests (each has its own sheet)",
        "Work until your heart reaches one number" to "a timer tool (its result has its own history)",
        "Tells you when your heart has reached workin" to "a cue tool (its times have their own history)",
        "Every sensor this phone has" to "a list of sensors",
        "Which way the phone points" to "a compass",
        "A picture or a 10-second clip" to "sharing", "Stickers that start something" to "shortcuts",
        "A page with your heart rate, zone" to "sharing", "A second heart rate sensor" to "a link to another sensor",
        "A smart bulb on your home Wi-Fi" to "a light", "This phone shows itself as a standard" to "a link to gym kit",
        "Pair the band to Air Live through" to "a pairing setting", "Air Live announces heart events" to "broadcasts for other apps",
        "Each surface outside the app" to "widgets and surfaces", "Air Live on your home screen" to "widgets and surfaces",
        "One promise for tomorrow" to "a plan you make",
        "Lay the phone face down" to "a gesture", "The phone clicks the steps a minute" to "a metronome",
        "Bands of your zone's colour" to "a picture of numbers shown elsewhere", "An aurora in your zone's colour" to "a picture of numbers shown elsewhere", "Sparks born one per heartbeat" to "a picture of numbers shown elsewhere",
        "Ambient music made in code" to "music from numbers shown elsewhere", "Today's numbers as a stack of cards" to "a picture of numbers shown elsewhere",
        "Your live readings floating over" to "a picture of numbers shown elsewhere", "A monitor-style screen" to "a picture of the live heart rate",
        "A drawn heart that beats with the beats" to "a picture of the live heart rate (a drawing, not a scan)",
        "Today round a 24-hour clock face" to "a picture of the day's numbers", "Today from midnight to now, played" to "a replay of the day",
        "A figure of you, each part tinted" to "a picture of numbers shown elsewhere", "Your three daily goals as round vessels" to "a picture of numbers shown elsewhere", "Each night your band shared is a cluster" to "a picture of the nights",
        "Your last 30 days as a range of ridges" to "a picture of the days", "The day as a skyline" to "a picture of the day's steps",
        "Each year your band has been worn is a ring" to "a picture of the years", "Your readiness as weather" to "a picture of readiness (Readiness has its own sheet)",
        "Your week in numbers" to "a page of numbers (each has its own sheet)", "Every number Air Live keeps a history of" to "a list of numbers (each has its own sheet)",
        "Every day of every year for one number" to "a calendar view", "Any two days, hour by hour" to "a comparison view",
        "Any day kept on this phone" to "a way to open a past day", "Your band buzzes once" to "a buzz test",
        "What each number Air Live works out stands on" to "a page about all worked-out numbers (each has its own sheet)",
        "The numbers behind " to "a sum, shown step by step",
        "Your band's heart rate reaches the phone two ways" to "a check of the band's two sources against each other, not a health number",
        "Which source each stretch of today's heart record" to "a map of where today's heart record came from",
        "Which source each stretch of this recording's heart" to "a map of where this recording's heart record came from",
        "What recording with the screen off needs" to "a check of this phone's settings",
        "Which Health Connect types your band writes" to "a count of what the band writes, no values",
        // 5.1.2 part 2
        "Where Air Live's battery use went" to "a measurement of the app's own battery use on this phone, not a health number",
    ) + X47.features + X48.features + X49.features + X410.features + X411.features + X412.features + X413.features + X414.features + X414b.features

    /** Sheets made at run time with a title instead of a fixed start: the title's start. */
    val FEATURE_TITLES: Map<String, String> = mapOf("No band data " to "a gap in the record, explained in its own words")

    /** The number an (i) sheet belongs to: the start of its "What it is" first, then its key (the screen or section). */
    fun num(info: InfoText): Num? =
        NUMS.firstOrNull { n -> n.whats.any { info.what.startsWith(it) } }
            ?: seriesNum(info)
            ?: info.key?.let { k -> NUMS.firstOrNull { k in it.keys } }

    /** A history screen of a test, a game or a sense number not named above: by its name. */
    private fun seriesNum(info: InfoText): Num? {
        val def = Metrics.byKey.values.firstOrNull { d -> info.what.startsWith(d.name + ", ") }
            ?: Metrics.byKey.values.firstOrNull { d -> info.key == d.name && NUMS.none { d.name in it.keys } } ?: return null
        return Num("series:${def.key}", Sources.series(def), listOf(def.name + ", "),
            if (def.lab) NOT_MEDICAL + " One try's result." else "Not a judgement: the band's day value.",
            if (def.lab) "One try moves with posture, coffee, time of day and how still you were." else SYNC_LATE)
    }

    fun feature(info: InfoText): String? =
        FEATURES.entries.firstOrNull { info.what.startsWith(it.key) }?.value ?: FEATURE_TITLES.entries.firstOrNull { info.title.startsWith(it.key) }?.value

    /** The number of a card, for its sum and its basis. */
    fun cardNum(title: String): Num? = NUMS.firstOrNull { it.card == title }

    /** The number of a history screen. */
    fun seriesNum(def: SeriesDef): Num? = NUMS.firstOrNull { n -> n.whats.any { it == def.name + ", " } || def.name in n.keys }
}

// ---------------------------------------------------------------- W6 what a number stands on

enum class Word(val word: String) { SOLID("Solid"), THIN("Thin"), HIDDEN("Not shown") }

/**
 * W6: [have] of [unit] behind the number (out of a [window] when it has one), [gaps] missing in that window, [src] the
 * source; [why] says the limits or the missing input.
 */
data class Basis(val word: Word, val have: Int, val unit: String, val window: Int?, val gaps: Int?, val src: Src, val why: String) {
    fun line(): String = word.word + " · " + facts()

    /** [line] without the word, for beside a pill that already shows it. */
    fun facts(): String = listOfNotNull(
        count(),
        gaps?.takeIf { it > 0 }?.let { "$it missing" },
        src.word,
    ).joinToString(" · ")

    /** How much there is: "21 of the last 30 nights", "2 of 3 parts", "4 VO2 max readings in the last 30 days", "19 hours worn today". */
    fun count(): String = when {
        window == null -> "$have $unit"
        unit == "nights" || unit == "days" -> "$have of the last $window $unit"
        unit == "parts" -> "$have of $window $unit"
        else -> "$have $unit in the last $window days"
    }
}

/** Fixed limits: shown from [show], Solid from [solid]. */
class Limits(val show: Int, val solid: Int, val unit: String, val window: Int? = null)

object Bases {
    /** Every worked-out number with a basis, its name and its limits (BasisSection lists them in this order). */
    val LIMITS: Map<String, Pair<String, Limits>> = linkedMapOf(
        "readiness" to ("Readiness" to Limits(7, 14, "nights", 30)),
        "sleepScore" to ("Sleep score" to Limits(1, 7, "nights", 14)),
        "debt" to ("Sleep debt" to Limits(3, 10, "nights", 14)),
        "rhythm" to ("Sleep rhythm" to Limits(5, 14, "nights", 30)),
        "stressScore" to ("Stress score" to Limits(2, 3, "parts", 3)),
        "stressMin" to ("Stressed minutes today" to Limits(3, 8, "hours worn today")),
        "hrv7" to ("HRV, 7 nights" to Limits(5, 7, "nights", 7)),
        "load" to ("Training load" to Limits(14, 28, "days", 35)),
        "strain" to ("Strain" to Limits(3, 8, "hours worn today")),
        "fitAge" to ("Fitness age" to Limits(1, 1, "VO2 max readings", 30)),
        "forecast" to ("Steps forecast" to Limits(5, 14, "days", 28)),
        "clock" to ("Body clock" to Limits(5, 14, "days", 30)),
        "weekgrid" to ("Week by hour" to Limits(7, 28, "days", Patterns.DAYS)),
        "helps" to ("What helps your sleep" to Limits(10, 30, "nights", 60)),
        "records" to ("Records and streaks" to Limits(3, 30, "days")),
        "restUsual" to ("Usual resting heart rate" to Limits(7, 14, "days")),
        // 5.2 B7 (W6 on every worked-out card): the cards that hid under limits of their own now name them here; shown from
        // the card's own limit, Solid from the second
        "week" to ("Your week" to Limits(4, 7, "days of that week")),
        "pressure" to ("Pressure and how you feel" to Limits(2, 14, "nights")),
        "kinds" to ("Office and home days" to Limits(DayKindMath.MIN_KIND, 10, "days of each kind")),
        // shown from a first comparison's two sides (8 of a weekday, 8 other days), Solid from 16 of each weekday
        "patterns" to ("Patterns in your days" to Limits(2 * Patterns.MIN_N, 16 * 7, "days", Patterns.DAYS)),
        "firstHour" to ("Your first hour" to Limits(1, 14, "mornings")),
        // from the counts only their card's own code holds (Marks.SITE): Bases.of has no state for them
        "after" to ("After effects" to Limits(Aftermath.MIN, 10, "times")),
        "lookalike" to ("Last time you looked like this" to Limits(Pulse.LOOK_NEED, 90, "mornings")),
        "weight" to ("Weight trend" to Limits(1, 3, "weigh-ins")),
        "sweet" to ("Sweet spots" to Limits(10, 30, "days")),
        "two" to ("Any two numbers" to Limits(Reading.MIN_PAIRS, 40, "days with both")),
        "pace" to ("Pace against your usual" to Limits(Usual8.MIN_WEEKS, Usual8.WEEKS, "weeks of this weekday")),
    )

    /** The word for [have] against [l]; [missing] = an input that is not there (Thin at best). */
    fun word(have: Int, l: Limits, missing: String? = null): Word = when {
        have < l.show -> Word.HIDDEN
        have < l.solid || missing != null -> Word.THIN
        else -> Word.SOLID
    }

    fun make(id: String, have: Int, src: Src, missing: String? = null): Basis {
        val l = LIMITS.getValue(id).second
        val w = word(have, l, missing)
        val why = when (w) {
            Word.HIDDEN -> "Not shown: $have of ${l.show} ${l.unit} needed"
            Word.THIN -> missing?.let { "Thin: $it" } ?: "Thin: Solid from ${l.solid} ${l.unit}"
            Word.SOLID -> when {
                l.window == null -> "Solid: ${l.solid}+ ${l.unit}"
                l.unit == "nights" || l.unit == "days" -> "Solid: ${l.solid}+ ${l.unit} of the last ${l.window}"
                l.solid == l.window -> "Solid: all ${l.window} ${l.unit}"
                else -> "Solid: ${l.solid}+ ${l.unit} in the last ${l.window} days"
            }
        }
        return Basis(w, have, l.unit, l.window, l.window?.let { (it - have).coerceAtLeast(0) }?.takeIf { l.unit == "nights" || l.unit == "days" }, src, why)
    }

    /** Band hours worn today so far (the band's minutes with a heart reading), and the hours since midnight synced. */
    fun wornToday(ins: Ins): Pair<Int, Int>? = ins.wear.firstOrNull { it.date == ins.today }?.let { (it.minutes / 60) to (it.size / 60) }

    /** The basis of [id] from what the app holds now; null = nothing to say (no data at all). */
    fun of(id: String, s: UiState): Basis? {
        val ins = s.insight ?: return null
        val today = ins.today
        fun nights(window: Int, f: (DayRec) -> Boolean) = ins.year.count { !it.date.isAfter(today) && !it.date.isBefore(today.minusDays(window - 1L)) && f(it) }
        return when (id) {
            "readiness" -> {
                val r = ins.readiness
                val missing = r?.let { rr -> READY_PARTS.filter { p -> rr.parts.none { it.name == p.first } }.map { it.second } }.orEmpty()
                make(id, r?.nights ?: ins.baseNights, Src.SYNCED, missing.takeIf { it.isNotEmpty() }?.let { "not shared last night: " + it.joinToString(", ") })
            }
            "sleepScore" -> {
                val sc = ins.sleepScore ?: return null
                val prior = ins.year.count { it.night != null && it.date.isBefore(sc.date) && !it.date.isBefore(sc.date.minusDays(14)) }
                val missing = SLEEP_PARTS.filter { p -> sc.parts.none { it.name == p.first } }.map { it.second }
                make(id, prior, Src.SYNCED, missing.takeIf { it.isNotEmpty() }?.let { "left out: " + it.joinToString(", ") })
            }
            "debt" -> make(id, ins.debt?.nights ?: nights(14) { it.night != null }, Src.SYNCED)
            "rhythm" -> make(id, ins.rhythm?.nights?.size ?: nights(30) { it.night != null }, Src.SYNCED)
            "stressScore" -> make(id, ins.stressScore?.parts?.size ?: 0, Src.SYNCED)
            "stressMin" -> wornToday(ins)?.let { (w, _) -> make(id, w, Src.SYNCED) }
            "hrv7" -> make(id, ins.hrvStatus?.nights ?: nights(7) { it.hrv != null }, Src.SYNCED)
            "load" -> ins.load?.let { make(id, it.days, Src.SYNCED) } ?: make(id, 0, Src.SYNCED)
            "strain" -> wornToday(ins)?.let { (w, _) -> make(id, w, Src.SYNCED) }
            "fitAge" -> {
                val v = nights(30) { it.vo2 != null }
                make(id, if (ins.fitness?.fitAge == null) 0 else v, Src.SYNCED, if (s.age == null) "your age is not set" else null)
            }
            "forecast" -> make(id, ins.forecast?.days ?: 0, Src.SYNCED)
            "clock" -> make(id, ins.clock?.days ?: 0, Src.SYNCED)
            "weekgrid" -> make(id, s.out.patterns.maps.firstOrNull { it.num == HourNum.STEPS }?.days ?: 0, Src.SYNCED)
            "helps" -> {
                val h = ins.helps ?: return make(id, 0, Src.SYNCED)
                if (h.links.isEmpty()) make(id, 0, Src.SYNCED).copy(why = "Not shown: no link has passed yet · ${h.nights} nights so far")
                else make(id, h.nights, Src.SYNCED)
            }
            "records" -> make(id, ins.records?.days ?: ins.days, Src.SYNCED)
            "restUsual" -> make(id, ins.bands[Kind.RESTING_HR]?.n ?: 0, Src.SYNCED)
            // the week of Insights.story (Monday to Sunday, the last full one until Sunday): its days with steps, as the card counts
            "week" -> {
                val to = ins.story?.to ?: if (today.dayOfWeek == java.time.DayOfWeek.SUNDAY) today else today.minusDays(today.dayOfWeek.value.toLong())
                make(id, ins.year.count { !it.date.isBefore(to.minusDays(6)) && !it.date.isAfter(to) && it.steps != null }, Src.SYNCED)
            }
            "pressure" -> s.out.gauges.res?.pressure?.let { make(id, it.nights.size, Src.PHONE) }
            "kinds" -> s.out.ways.kinds?.let { make(id, minOf(it.office, it.home), Src.PHONE) }
            "patterns" -> s.out.patterns.found?.let { make(id, it.days, Src.SYNCED) }
            "firstHour" -> s.out.habits.res?.first?.let { make(id, it.mornings.size, Src.SYNCED) }
            else -> null
        }
    }

    /** A basis from a count the card's own code holds (Marks.SITE). */
    fun at(id: String, have: Int, src: Src = Src.SYNCED): Basis = make(id, have, src)

    /** A history screen: the days with a value in the 30 before the newest (the days behind its usual range). */
    fun series(data: SeriesData, def: SeriesDef): Basis? {
        val last = (data.size - 1 downTo 0).firstOrNull { !data.values[it].isNaN() } ?: return null
        val n = (maxOf(0, last - 30) until last).count { !data.values[it].isNaN() }
        val l = Limits(7, 14, "days", 30)
        val w = word(n, l)
        val why = when (w) {
            Word.HIDDEN -> "No usual range yet: $n of 7 days needed"
            Word.THIN -> "Thin: the usual range rests on $n days; Solid from 14"
            Word.SOLID -> "Solid: the usual range rests on $n of the 30 days before"
        }
        return Basis(w, n, "days", 30, 30 - n, Sources.series(def), why)
    }

    val READY_PARTS = listOf("HRV" to "HRV", "RESTING HR" to "resting heart rate", "SLEEP" to "sleep", "SKIN TEMP" to "skin temperature", "BREATHING" to "breathing")
    val SLEEP_PARTS = listOf("LENGTH" to "length", "DEEP + REM" to "deep + REM", "AWAKE" to "awake", "REGULAR" to "regular bedtime", "HEART DIP" to "heart dip")

    /**
     * W6 on a card, the shared hide rule: the reason to hide it, or null. [given] = the basis a Marks.SITE card hands over;
     * else Marks.OF's. Never a band reading. Stress hides its minutes (not its score) on too few worn hours.
     */
    fun hide(title: String, s: UiState, given: Basis? = null): String? {
        val b = given ?: Marks.of(title, s) ?: return null
        if (b.word != Word.HIDDEN) return null
        if (title == "Stress" && b.window == null) return "Not shown: ${b.have} h of band wear today so far; stressed minutes need 3 h"
        return b.why
    }
}

/**
 * 5.2 B7, W6 on the cards: every worked-out card carries Solid or Thin beside its source tag and hides under the shared
 * limits ([Bases.hide]), or is named in [NONE] with why it has no such word (ExplainTest walks every worked-out card).
 */
object Marks {
    /** Cards whose basis [Bases.of] works out from the state, and its id. */
    val OF: Map<String, String> = mapOf(
        "Readiness" to "readiness", "Sleep score" to "sleepScore", "Sleep debt" to "debt", "Sleep rhythm" to "rhythm",
        "Stress" to "stressScore", "What helps your sleep" to "helps", "Records and streaks" to "records", "Body clock" to "clock",
        "Week by hour" to "weekgrid", "Your week" to "week", "Pressure and how you feel" to "pressure",
        "Office and home days" to "kinds", "Patterns in your days" to "patterns", "Your first hour" to "firstHour",
    )

    /** Cards that hand SummaryCard their basis ([Bases.at]) from counts only their own code holds, and its id. */
    val SITE: Map<String, String> = mapOf(
        "After effects" to "after", "After yesterday" to "after", "Last time you looked like this" to "lookalike",
        "Weight" to "weight", "Sweet spots" to "sweet", "Any two numbers" to "two", "Pace against your usual" to "pace",
    )

    /** Worked-out cards with no Solid / Thin word, and why: nothing on them is an estimate that more days would firm up. */
    val NONE: Map<String, String> = mapOf(
        "Recovery test" to "one test's own readings, measured",
        "Your heart in your day" to "one meeting's or app's heart rate minus your resting, each named on its screen",
        "Fact of the day" to "a fact from your days; its days are named in it",
        "Your year" to "a list of facts, each with its own days",
        "Workout advice" to "advice in words; the numbers it uses carry their own word",
        "Workout result" to "the workout's own readings",
        "Your day in one line" to "words; the numbers it names carry their own word",
        "Tonight's sleep" to "a clock time from your alarm or usual wake time, sleep need and time to fall asleep, each named in its line",
        "Days since" to "the days between two dates, counted",
        "Going out" to "the forecast's own numbers",
        "Best slot today" to "a calendar gap and the forecast",
        "Your floor" to "yesterday's counts against the floor you set",
        "Hourly circuit" to "a count of the hours you moved",
        "Heart tests" to "the last test's own result",
        "Big numbers" to "your band's totals added up",
        "Week catch-up" to "its usual week needs ${Usual8.MIN_WEEKS} weeks of every weekday and names the thin weekdays until then",
        "On-par streaks" to "a count of days in a row; a thin usual freezes the run and its screen says which",
        "Best time to charge" to "your own charging times; it waits for enough days and says how many",
        "Check-up day" to "a count of the steps done today",
        "Everything dashboard" to "a tile per number; each number carries its own word",
        "Games" to "game scores, measured",
        "Experiment" to "a day count of your experiment; its answer waits for every planned day",
        "Experiments" to "a list of experiments; each answer waits for every planned day",
        "Close today's gap" to "today's calories against the gap you set",
        "What moved this month" to "a count of numbers whose ranks moved; each names its days on its screen",
        "Before and after" to "a count of the changes you marked; each number needs 10 days on each side and says so",
        "Find days" to "a count of the days your filter matches",
        "Doctor sheet" to "lab results you typed, each with its printed range",
        "Your own numbers" to "your own formulas over your numbers",
    )

    /** The basis of a [OF] card now; null = none (a [SITE] card's comes from its own call). Stress: its score, else its minutes. */
    fun of(title: String, s: UiState): Basis? {
        if (title == "Stress") {
            val ins = s.insight ?: return null
            return when {
                ins.stressScore != null -> Bases.of("stressScore", s)
                ins.stressToday != null && !s.past -> Bases.of("stressMin", s)
                else -> null
            }
        }
        return Bases.of(OF[title] ?: return null, s)
    }

    /** "Thin, 5 of the last 14 nights" for TalkBack; null = no word (or the card is hidden). */
    fun talk(b: Basis?): String? = b?.takeIf { it.word != Word.HIDDEN }?.let { it.word.word + ", " + it.count() }
}

// ---------------------------------------------------------------- W11 the numbers behind a line

/** W11: the readings and the arithmetic behind one line, step by step; [result] is the line's own number. */
data class Sum(val title: String, val lines: List<String>, val result: String)

object Sums {
    /** Card lines with no arithmetic of their own, and why (ExplainTest: every card is in [OF] or here). */
    val NONE: Map<String, String> = mapOf(
        "Move reminder" to "a time since you last moved, measured",
        "Next meeting" to "your calendar's own time",
        "On this day" to "the band's numbers of that day, shown as they were",
        "Heart alerts" to "the time of the last alert",
        "Your heart in your day" to "one meeting's or app's heart rate minus your resting, named on its screen",
        "Fact of the day" to "a fact from your days; its days are named in it",
        "Your year" to "a list of facts, each with its own days",
        "Workout advice" to "advice in words; the numbers it uses have their own sums",
        "Workout result" to "the workout's own readings",
        "Your day in one line" to "words; the numbers it names have their own sums",
        "Tonight's data" to "the age of the newest synced record, measured",
        "Share heart rate" to "the band's link state, measured",
        "Days since" to "the days between two dates named on its screen",
        "Going out" to "the forecast's own numbers, named in the line",
        "Best slot today" to "a calendar gap and the forecast, named in the line",
        "Your floor" to "yesterday's counts against the floor you set",
        "Hourly circuit" to "a count of hours you moved",
        "Calories burned" to "the band's own calorie figures",
        "Workouts" to "the band's own workout minutes",
        "Record a route" to "the route's GPS distance and time, measured",
        "Today's trail and places" to "the day's GPS distance, measured",
        "Eating and fasting" to "the times you logged",
        "Phone sensors" to "the phone's step rate, measured",
        "Heart tests" to "the last test's result; its screen shows how",
        "Phone at night" to "minutes of phone use, measured",
        "Your numbers" to "a list; each number has its own sum",
        "Every day of the year" to "a count of the days kept",
        "Compare two days" to "a view, no number",
        "Go to a day" to "a view, no number",
    ) + X47.noSum + X48.noSum + X49.noSum + X410.noSum + X411.noSum + X412.noSum + X413.noSum + X414.noSum + X414b.noSum

    /** The card titles that have a sum. */
    val OF: Set<String> = setOf(
        "Readiness", "Heart now", "Steps", "Last night", "Your week", "Resting heart rate", "Heart rate variability", "Stress",
        "Recovery test", "Fitness", "Tonight's sleep", "Weight", "Sleep score", "Sleep debt", "Sleep rhythm", "What helps your sleep",
        "Records and streaks", "Body clock", "Week by hour", "Big numbers",
    )

    /** The sum behind [title]'s card on [s]; null = none now (no data, or a card in [NONE]). */
    fun card(title: String, s: UiState, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Sum? {
        val ins = s.insight
        return when (title) {
            "Readiness" -> ins?.readiness?.let { readiness(it) }
            "Heart now" -> s.bpm?.let { b -> s.zones?.let { z -> heartNow(b, z) } }
            // round 6 C-129: the forecast the Steps page shows (the phone's steps after the band's sync in "so far")
            "Steps" -> DayClock.dayOf(now, zone).let { day ->
                StepsNow.forecastOf(s, day, zone)?.let { forecast(it, it.soFar > (ins?.forecast?.soFar ?: it.soFar)) }
            }
            "Last night", "Sleep score" -> ins?.sleepScore?.let { score("Sleep score", it, 0) }
            "Stress" -> ins?.stressScore?.let { score("Stress score", it, 1) }
            "Your week" -> ins?.let { week(it, s, zone) }
            // 5.2 row 16 (P-16): the kept day lines first, as Ins.bands reads them (YourUsual), Health Connect's points after
            "Resting heart rate" -> s.day?.restingHr?.let { r -> restVsUsual(r.toDouble(), (ins?.year.orEmpty().mapNotNull { d -> d.rest?.let { DayPoint(d.date, it) } } + s.history?.trends?.get(Kind.RESTING_HR).orEmpty()).distinctBy { it.date }, ins?.today ?: LocalDate.now(zone), DayTags.now.keys) }
            "Heart rate variability" -> ins?.hrvStatus?.let { hrv7(it, ins) }
            "Recovery test" -> recovery(s)
            "Fitness" -> ins?.fitness?.let { fitness(it) }
            "Tonight's sleep" -> eveOpportunity(s, now.toEpochMilli(), zone)?.let { lightsOut(it, zone) }
            "Weight" -> s.burn.ins?.weight?.let { w -> weight(w, ins?.today ?: LocalDate.now(zone)) }
            "Sleep debt" -> ins?.debt?.let { debt(it, ins) }
            "Sleep rhythm" -> ins?.rhythm?.let { rhythm(it) }
            "What helps your sleep" -> ins?.helps?.let { helps(it) }
            "Records and streaks" -> ins?.records?.let { records(it, ins, s, zone) }
            "Body clock" -> ins?.clock?.let { clock(it) }
            "Week by hour" -> Patterns.busiest(s.out.patterns)?.let { (m, _) -> weekGrid(m) }
            "Big numbers" -> ins?.let { big(it) }
            else -> null
        }
    }

    private fun n0(v: Double) = Fmt.num(v, 0)
    private fun n1(v: Double) = Fmt.num(v, 1)
    private fun hm(minOfDay: Int) = Fmt.clock(((minOfDay % 1440) + 1440) % 1440)

    // -------- scores made of parts

    private val READY_W = mapOf("HRV" to 30, "RESTING HR" to 25, "SLEEP" to 25, "SKIN TEMP" to 10, "BREATHING" to 10)
    private val PART_NAMES = mapOf(
        "HRV" to "Heart rate variability", "RESTING HR" to "Resting heart rate", "SLEEP" to "Sleep", "SKIN TEMP" to "Skin temperature",
        "BREATHING" to "Breathing", "LENGTH" to "Length", "DEEP + REM" to "Deep + REM", "AWAKE" to "Awake", "REGULAR" to "Regular bedtime",
        "HEART DIP" to "Heart dip", "RESPONSIVENESS" to "Your body's response", "EXERTION BALANCE" to "Effort against recovery",
        "SLEEP PATTERNS" to "Sleep patterns",
    )

    /** A part's own words with a no-break space before % and units, so "8 %" never splits across two lines. */
    private fun keep(t: String) = t.replace(" %", "\u00A0%").replace(" ms", "\u00A0ms").replace(" bpm", "\u00A0bpm").replace(" °C", "\u00A0°C")

    private fun partName(n: String) = PART_NAMES[n] ?: n.lowercase().replaceFirstChar { it.uppercase() }

    /** F1: each part's points × its weight, added, ÷ the weights used (Insights.readiness). */
    fun readiness(r: Readiness): Sum {
        val rows = r.parts.mapNotNull { p -> READY_W[p.name]?.let { p to it } }
        val total = rows.sumOf { it.first.points * it.second }
        val w = rows.sumOf { it.second }
        val score = (total.toDouble() / w).roundToInt()
        val lines = rows.map { (p, k) -> "${partName(p.name)}: ${p.points} of ${p.max} (${keep(p.text)}) × weight $k = ${Fmt.count(p.points * k)}" } +
            listOf(
                "Added up: " + rows.joinToString(" + ") { Fmt.count(it.first.points * it.second) } + " = ${Fmt.count(total)}",
                "Divided by the weights used ($w): ${Fmt.count(total)} ÷ $w = ${String.format(Locale.US, "%.1f", total.toDouble() / w)}, rounded $score",
            )
        return Sum("Readiness", lines, "$score")
    }

    /** Sleep score (F2) and stress score (F29): the parts' points added, × 100 ÷ the points the parts can reach. */
    fun score(name: String, sc: SleepScore, min: Int): Sum {
        val pts = sc.parts.sumOf { it.points }
        val max = sc.parts.sumOf { it.max }
        val v = (pts * 100.0 / max).roundToInt().coerceAtLeast(min)
        val lines = sc.parts.map { "${partName(it.name)}: ${it.points} of ${it.max} (${keep(it.text)})" } + listOf(
            "Added up: " + sc.parts.joinToString(" + ") { "${it.points}" } + " = $pts of $max",
            if (max == 100) "Out of 100: $pts" else "Out of 100: $pts × 100 ÷ $max = ${String.format(Locale.US, "%.1f", pts * 100.0 / max)}, rounded $v",
        )
        return Sum(name, lines, "$v")
    }

    // -------- live heart

    /** A1: (now − resting) ÷ reserve, and the zone whose start it has passed (Zones). */
    fun heartNow(bpm: Int, z: Zones): Sum {
        val lines = listOf(
            if (z.realMax != null) "Maximum: your measured ${z.max} bpm" else "Maximum: 220 − your age ${z.age} = ${z.max} bpm",
            "Reserve: maximum ${z.max} − resting ${z.rest} = ${z.reserve} bpm",
            "Now: ($bpm − ${z.rest}) ÷ ${z.reserve} = ${Fmt.pct(z.hrr(bpm))} of the reserve",
            "Zones start at 50, 60, 70, 80 and 90 % of it: " + z.bounds.joinToString(", ") { "$it" } + " bpm",
            "$bpm bpm has passed ${z.zoneOf(bpm)} of those starts: zone ${z.zoneOf(bpm)}",
        )
        return Sum("Heart now", lines, "zone ${z.zoneOf(bpm)} · ${Fmt.pct(z.hrr(bpm))} of reserve")
    }

    /** F12: steps so far plus the usual steps of each hour still to come. */
    fun forecast(f: Forecast, phone: Boolean = false): Sum {
        val rest = f.projected - f.soFar
        val lines = listOfNotNull(
            if (phone) "Steps so far today (your band's, synced, then this phone's since, as MOVE shows them): ${Fmt.count(f.soFar)}"
            else "Steps so far today (the band's, synced): ${Fmt.count(f.soFar)}",
            "The hours still to come, each at its usual steps over your last ${f.days} days of the same kind (weekday or weekend): +${Fmt.count(rest)}",
            "${Fmt.count(f.soFar)} + ${Fmt.count(rest)} = ${Fmt.count(f.projected)}",
            if (f.projected < f.goal) "Goal ${Fmt.count(f.goal)} − ${Fmt.count(f.projected)} = ${Fmt.count(f.goal - f.projected)} short: about ${f.walkMin} minutes of walking at 100 steps a minute" else null,
        )
        return Sum("Steps on pace for", lines, Fmt.count(f.projected))
    }

    // -------- your usual

    /** The pieces of Stats.pctl, said: position p × (n − 1) between two sorted values. */
    fun pctlWords(sorted: List<Double>, p: Double, dec: Int = 0): Pair<String, Double> {
        val v = Stats.pctl(sorted, p)
        if (sorted.size == 1) return "the only value, ${Fmt.num(v, dec)}" to v
        val x = p * (sorted.size - 1)
        val i = kotlin.math.floor(x).toInt().coerceIn(0, sorted.size - 1)
        val j = minOf(i + 1, sorted.size - 1)
        val frac = x - i
        val words = if (frac == 0.0) "value ${i + 1} of ${sorted.size}: ${Fmt.num(sorted[i], dec)}"
        else "between value ${i + 1} and ${j + 1}: ${Fmt.num(sorted[i], dec)} + ${String.format(Locale.US, "%.2f", frac)} × (${Fmt.num(sorted[j], dec)} − ${Fmt.num(sorted[i], dec)}) = ${String.format(Locale.US, "%.1f", v)}"
        return words to v
    }

    /**
     * The resting heart rate card: the middle half of the mornings of the 30 days before (Ins.bands = YourUsual, tagged
     * days left out) and today, judged as the card writes it (whole bpm, 5.2 row 16 C-48 a).
     */
    fun restVsUsual(today: Double, pts: List<DayPoint>, date: LocalDate, skip: Set<LocalDate>): Sum? {
        val prior = pts.filter { YourUsual.inWindow(it.date, date) && it.date !in skip }.map { it.value }.sorted()
        val n = YourUsual.ofValues(prior) ?: return null
        val (lo, _) = pctlWords(prior, 0.25)
        val (hi, _) = pctlWords(prior, 0.75)
        val lines = listOf(
            "Your mornings of the 30 days before, low to high (${prior.size}): " + prior.joinToString(", ") { n0(it) },
            "The usual's low end, the 25th percentile: $lo",
            "Its high end, the 75th percentile: $hi",
            "This morning: ${n0(today)} bpm",
            when (YourUsual.side(today, n.lo, n.hi, 1.0)) {
                1 -> "${n0(today)} − ${Fmt.num(n.hi, 0)} = ${Fmt.num(YourUsual.gap(today, n.lo, n.hi, 1.0), 0)} above the top"
                -1 -> "${Fmt.num(n.lo, 0)} − ${n0(today)} = ${Fmt.num(YourUsual.gap(today, n.lo, n.hi, 1.0), 0)} below the bottom"
                else -> "Inside ${Fmt.range(n.lo, n.hi)}: normal for you"
            },
        )
        return Sum("Resting heart rate", lines, Fmt.vsUsual(today, n.lo, n.hi))
    }

    /**
     * F24: the last 7 nights' HRV averaged, against the range of the 30 days before them (round 7 C-156: Insights.hrvStatus,
     * YourUsual over the 30 days before the first of the 7, 7 nights at least; the 3.1 and 4.6 Method history rows keep
     * the 60 nights those versions used).
     */
    fun hrv7(hs: HrvStatus, ins: Ins): Sum {
        val last = ins.year.filter { it.hrv != null && !it.date.isAfter(ins.today) && !it.date.isBefore(ins.today.minusDays(6)) }.sortedBy { it.date }
        val vals = last.map { it.hrv!! }
        val lines = listOfNotNull(
            "The last 7 nights with HRV (${vals.size}): " + last.joinToString(", ") { "${Fmt.dayMonth(it.date)}: ${n0(it.hrv!!)} ms" },
            if (vals.size == hs.nights) "Average: " + vals.joinToString(" + ") { n0(it) } + " = ${n0(vals.sum())}, ÷ ${vals.size} = ${n1(vals.average())} ms" else null,
            "Your range: the middle half of the ${hs.norm.n} nights with HRV in the ${YourUsual.DAYS} days before them (${YourUsual.MIN} at least): ${Fmt.range(hs.norm.lo, hs.norm.hi)} ms",
            when {
                hs.avg7 < hs.norm.lo -> "${n1(hs.avg7)} is under ${n0(hs.norm.lo)}: below your range"
                hs.avg7 > hs.norm.hi -> "${n1(hs.avg7)} is over ${n0(hs.norm.hi)}: above your range"
                else -> "${n1(hs.avg7)} is inside it: in range"
            },
        )
        return Sum("HRV, 7-night average", lines, "${hs.avg7.roundToInt()} ms")
    }

    // -------- recovery, fitness, weight, tonight

    fun recovery(s: UiState): Sum? {
        val rv = s.recov
        if (rv != null && !s.past) {
            val d = rv.dropNow ?: return null
            return Sum("Recovery test, measuring", listOf("Peak when you stopped: ${rv.peak} bpm", "Now: ${rv.peak - d} bpm", "${rv.peak} − ${rv.peak - d} = $d bpm down so far"), "$d bpm")
        }
        val all = s.recoveries
        val last = all.lastOrNull() ?: return null
        val tests = all.takeLast(8)
        val lines = listOfNotNull(
            "Peak when the effort ended: ${last.peak} bpm",
            "1 minute later: ${last.peak - last.drop60} bpm · ${last.peak} − ${last.peak - last.drop60} = ${last.drop60}",
            "2 minutes later: ${last.peak - last.drop120} bpm · ${last.peak} − ${last.peak - last.drop120} = ${last.drop120}",
            if (tests.size >= 3) "Your last ${tests.size} two-minute drops: " + tests.joinToString(", ") { "${it.drop120}" } + " (lowest ${tests.minOf { it.drop120 }}, highest ${tests.maxOf { it.drop120 }})" else null,
        )
        return Sum("Recovery test", lines, "−${last.drop120} bpm")
    }

    /** F13: fitness age = 25 + (49 − VO2 max) ÷ 0.42, kept between 18 and 90. */
    fun fitness(f: Fitness): Sum? {
        val v = f.vo2 ?: return null
        val raw = 25 + (49 - v) / 0.42
        val age = f.fitAge
        val lines = listOfNotNull(
            "Your band's newest VO2 max: ${n1(v)} ml/kg/min",
            if (age != null) "25 + (49 − ${n1(v)}) ÷ 0.42 = ${n1(raw)}, rounded ${raw.roundToInt()}" + (if (raw.roundToInt() != age) ", kept between 18 and 90: $age" else "") else "Fitness age needs your age (Settings)",
            f.vo2Per30?.let { "Direction: a least-squares line through the last 30 days' readings: ${Fmt.change(it, 1)} per 30 days" },
        )
        return Sum("Fitness", lines, age?.let { "fitness age $it" } ?: n1(v))
    }

    /** Burn.weight: each day's trend moves 10 % toward that day's weigh-in; its least-squares slope × 7. */
    fun weight(w: WeightTrend, today: LocalDate): Sum? {
        val per = w.perWeek ?: return null
        // round 5 C-102: the rate is the straight line through the weigh-ins themselves (ScaleMath.weighSlope, as Plateau)
        val from = today.minusDays(27)
        val slope = ScaleMath.weighSlope(w.weighs, from, today) ?: return null
        val weighs = w.weighs.filter { !it.date.isBefore(from) && !it.date.isAfter(today) }.sortedBy { it.date }
        val lines = listOfNotNull(
            "Weigh-ins in the last 28 days (${weighs.size}): " + weighs.joinToString(", ") { "${Fmt.dayMonth(it.date)} ${Fmt.kg(it.kg)}" },
            w.latest?.let { "Latest: your last weigh-in, ${Fmt.kg(it)}" },
            w.trendKg?.let { "Trend ${Fmt.kg(it)}: each day it moves 10 % of the way to that day's weigh-in, so one heavy morning moves it little" },
            // round 6 C-102: two windows of one method, each named (the page shows 28 days here and 14 in the Plateau check)
            "A least-squares line through those ${weighs.size} weigh-ins: ${String.format(Locale.US, "%+.3f", slope)} kg a day. The Plateau check draws the same line over its last ${ScaleMath.FLAT_DAYS} full days only, so its rate can differ",
            "× 7 = ${Fmt.change(slope * 7, 1, "kg")} a week",
        )
        return Sum("Weight trend", lines, "${Fmt.change(per, 1, "kg")} a week")
    }

    /** P1: wake − sleep need − your usual time to fall asleep. */
    fun lightsOut(o: Opportunity, zone: ZoneId): Sum {
        val fall = o.fall?.min ?: 0
        val lines = listOfNotNull(
            if (o.fromAlarm) "Wake: the phone's next alarm, ${Eve.clock(o.wakeAt, zone)}" else "Wake: your usual wake time over ${o.usualNights} nights, ${Eve.clock(o.wakeAt, zone)} (no alarm set)",
            "Sleep need: ${Fmt.dur(o.need)} (Settings)",
            o.fall?.let { f -> if (f.a19) "Usual time to fall asleep: ${Fmt.dur(f.min)}, the middle of your ${f.n} heart-settled tests" else "Usual minutes awake in bed: ${Fmt.dur(f.min)}, the middle of ${f.n} nights" },
            "${Eve.clock(o.wakeAt, zone)} − ${Fmt.dur(o.need)}" + (if (fall > 0) " − ${Fmt.dur(fall)}" else "") + " = ${Eve.clock(o.lightsOut, zone)}",
        )
        return Sum("Lights out", lines, Eve.clock(o.lightsOut, zone))
    }

    // -------- sleep

    /** F3: night by night, the need minus the minutes asleep, added up and never below 0 (Insights.debt). */
    fun debt(d: Debt, ins: Ins): Sum {
        val nights = ins.year.filter { it.night != null && !it.date.isAfter(ins.today) && !it.date.isBefore(ins.today.minusDays(13)) }.sortedBy { it.date }
        val lines = ArrayList<String>()
        lines += "Your need: ${Fmt.dur(d.need)} a night"
        if (nights.size == d.series.size) nights.forEachIndexed { i, r ->
            val a = r.night!!.asleep
            val diff = d.need - a
            lines += "${Fmt.dayMonth(r.date)}: asleep ${Fmt.dur(a)}, " + (if (diff >= 0) "$diff min short" else "${-diff} min over") + " → owed ${Fmt.dur(d.series[i])}"
        } else lines += "Owed after each of the ${d.nights} nights: " + d.series.joinToString(", ") { Fmt.dur(it) }
        lines += "Never below 0: a long night pays the debt back, it does not bank sleep"
        return Sum("Sleep debt", lines, Fmt.dur(d.owed))
    }

    /** F4: the spread of your bedtimes (the standard deviation) over the nights kept. */
    fun rhythm(r: Rhythm): Sum {
        val beds = r.nights.map { it.first }
        val mean = beds.average()
        val sd = sqrt(beds.sumOf { (it - mean) * (it - mean) } / beds.size).roundToInt()
        val lines = listOf(
            "Bedtimes of the last ${beds.size} nights (minutes from noon, so midnight = 720): " + beds.joinToString(", ") { "$it (${hm(it + 720)})" },
            "Average: ${n1(mean)} = ${hm(mean.roundToInt() + 720)}",
            "Each bedtime's distance from it, squared, added up and ÷ ${beds.size}: ${n1(beds.sumOf { (it - mean) * (it - mean) } / beds.size)}",
            "The square root of that: $sd minutes",
        )
        return Sum("Sleep rhythm", lines, "±$sd min")
    }

    /** F10: nights after a day with the factor against the other nights (Insights.helps): the top link on the card. */
    fun helps(h: Helps): Sum? {
        val l = h.links.maxByOrNull { abs(it.yes - it.no) / maxOf(1.0, abs(it.no)) } ?: return null
        val lines = listOf(
            "Nights after ${l.factor} (${l.nYes}): average ${n1(l.yes)} ${l.unit} of ${l.outcome}",
            "The other nights (${l.nNo}): average ${n1(l.no)} ${l.unit}",
            "${n1(l.yes)} − ${n1(l.no)} = ${Fmt.change(l.yes - l.no, 0, l.unit)}",
            "Out of ${h.nights} nights in the last 60 days; a link, not a cause",
        )
        return Sum("What helps your sleep", lines, Fmt.change(l.yes - l.no, 0, l.unit))
    }

    // -------- trends

    /** The weekly story's week: the days with steps, and those at their goal (round 5 C-77: merged steps, each day's own goal). */
    fun week(ins: Ins, s: UiState, zone: ZoneId): Sum? {
        val st = ins.story ?: return null
        val open = if (s.past) null else ins.today
        val by = GoalDays.steps(s, ins.year, open, zone)
        val goalOf = stepGoalOf(s)
        val days = by.keys.filter { !it.isBefore(st.from) && !it.isAfter(st.to) }.sorted()
        if (days.isEmpty()) return null
        // round 6 C-149: the week story's own count: today (not over yet) counts only once it reaches its goal
        val (over, counted) = GoalDays.count(by, days, ins.today, open, goalOf)
        val lines = days.map { d -> "${d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.UK)} ${d.dayOfMonth}: ${Fmt.count(by.getValue(d))}" +
            (if (GoalDays.met(by[d], goalOf(d))) " · at goal" else if (d == open) " · so far" else "") } +
            "$over of $counted days ${GoalDays.atGoal(days.filter { it != open || GoalDays.met(by[it], goalOf(it)) }.map(goalOf))}"
        return Sum("Your week", lines, "$over of $counted")
    }

    /**
     * The current run of days at the step goal (Insights.records). Round 6 C-149: the run the Records page shows
     * (GoalDays.recordsNow): each day's merged steps, today only once it reaches its goal, tagged days left out.
     */
    fun records(r0: Records, ins: Ins, s: UiState = UiState(ins = ins), zone: ZoneId = ZoneId.systemDefault()): Sum {
        val now = GoalDays.recordsNow(s, ins, zone, r0)
        val r = now?.r ?: r0
        val lines = ArrayList<String>()
        if (r.current > 0) {
            now?.run?.forEach { d -> lines += "${Fmt.dayMonth(d)}: ${Fmt.count(now.by[d] ?: 0)} steps" }
            lines += "${r.current} days in a row " + (if (r.oneGoal) "at ${Fmt.count(r.goal)} or more" else "each at its own week's goal")
        }
        r.streak?.let { lines += "Your longest run: ${it.third} days, ${Fmt.dayMonth(it.first)} to ${Fmt.dayMonth(it.second)}" }
        lines += "From ${r.days} days kept"
        return Sum("Records and streaks", lines, "${if (r.current > 0) r.current else r.streak?.third ?: 0} days")
    }

    /** F7: hourly heart rate averages over the days, and the 24-hour wave fitted to them (least squares, cosinor). */
    fun clock(c: BodyClock): Sum {
        fun h(x: Double) = Fmt.clock(((x * 60).roundToInt() % 1440 + 1440) % 1440)
        val lines = listOf(
            "Your heart by hour over ${c.days} days (average bpm): " + c.profile.mapIndexed { i, v -> "${"%02d".format(i)} ${v?.let { n0(it) } ?: "–"}" }.joinToString(" · "),
            "A 24-hour wave fitted to every hour of those days (least squares): middle ${n0(c.mesor)} bpm, swing ±${n1(c.amp)}",
            "The wave's top: ${h(c.peak)}; its bottom 12 hours later: ${h(c.low)}",
        )
        return Sum("Body clock", lines, h(c.peak))
    }

    /** F8, round 5 C-116: X18's steps map (the one Week by hour page): each cell the median of its weekday's hour; the busiest. */
    fun weekGrid(m: HourMap): Sum? {
        fun wd(i: Int) = java.time.DayOfWeek.of(i + 1).getDisplayName(java.time.format.TextStyle.SHORT, Locale.UK)
        val top = m.top ?: return null
        val cells = (0 until 7).flatMap { d -> (0 until 24).mapNotNull { h -> m.med[d][h]?.let { Triple(d, h, it) } } }.sortedByDescending { it.third }.take(3)
        val lines = listOf("Steps by weekday and hour, each the median of that weekday's hour over ${m.days} days (a cell from ${Patterns.MIN_CELL} days)") +
            cells.mapIndexed { i, (d, h, v) -> "${i + 1}. ${wd(d)} ${Fmt.clock(h * 60)}: median ${Fmt.count(v)} steps" } +
            "The busiest: ${wd(top.first)} ${Fmt.clock(top.second * 60)}"
        return Sum("Week by hour", lines, "${wd(top.first)} ${Fmt.clock(top.second * 60)}")
    }

    /** F20: the band's distance this year, month by month, and its marathons (42.195 km each). */
    fun big(ins: Ins): Sum? {
        val today = ins.today
        val d = ins.year.filter { it.date.year == today.year && !it.date.isAfter(today) }
        val km = d.sumOf { it.distM ?: 0.0 } / 1000
        if (km <= 0) return null
        val months = d.groupBy { it.date.monthValue }.toSortedMap().map { (m, l) -> m to l.sumOf { it.distM ?: 0.0 } / 1000 }
        val lines = months.map { (m, k) -> "${java.time.Month.of(m).getDisplayName(java.time.format.TextStyle.SHORT, Locale.UK)}: ${n1(k)} km" } + listOf(
            "Added up: ${n1(km)} km from ${d.count { it.distM != null }} days",
            "${n1(km)} ÷ 42.195 = ${n1(km / 42.195)} marathons",
        )
        return Sum("Big numbers", lines, "${n1(km)} km")
    }
}

// ---------------------------------------------------------------- the part (rework log) and its words

/** What the explanation layer shows (OutUi.trust). */
data class TrustUi(
    val ready: Boolean = false,
    /** W9: the times the score history was worked out again with new methods, oldest first. */
    val reworks: List<Rework> = emptyList(),
)

sealed interface TrustCmd {
    /** Delete all data (Settings > Band and data) removed this part's files: drop its live state too. */
    data object Cleared : TrustCmd
}

object TrustText {
    /** One privacy paragraph (empty = nothing to add). */
    const val PRIVACY = "Numbers you can trust (4.6): the source tags, the method versions, the step-by-step sums and the " +
        "Solid / Thin words are worked out on this phone from what the app already holds. The only thing kept is a short " +
        "log of the days the score history was worked out again with new methods (dates and method numbers, no readings), " +
        "in the app's private storage, left out of backups; Delete all history removes it."
}

object TrustPart : OutPart {
    private var dir: File? = null

    override fun init(app: android.content.Context) {
        val d = File(app.filesDir, "trust")
        dir = d
        Methods.attach(d)
        Out.set { it.copy(trust = TrustUi(true, Methods.read(d))) }
    }

    /** A rework was logged after start: show it. */
    fun onRework() {
        val d = dir ?: return
        Out.set { it.copy(trust = it.trust.copy(reworks = Methods.read(d))) }
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Trust) return
        when (c.c) {
            TrustCmd.Cleared -> Out.set { it.copy(trust = TrustUi(ready = dir != null)) }
        }
    }
}

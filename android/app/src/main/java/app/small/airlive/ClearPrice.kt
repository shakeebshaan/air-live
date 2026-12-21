package app.small.airlive

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Stairs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// 4.8 fork M on screen: R8 your price list and R11 close today's gap (Calories burned, Today card "closegap"), U6 goals
// that move (Steps, Settings > Your body and goals, "x48:price/goals"), T6 weather, T7 screen time and T8 steps with the
// screen on (Steps, Your heart in your day, "x48:price/screen"), U7 weekly guideline check (Your week, "x48:price/week").

private const val R_SCREEN = X48.ROUTE + "price/screen"
private const val R_GOALS = X48.ROUTE + "price/goals"
private const val R_WEEK = X48.ROUTE + "price/week"

private val PRICE_INFO = InfoText(
    what = "What one stretch of your own movement costs in the band's active calories: a 10-minute walk, a kilometre, one circuit, a flight of stairs.",
    how = "The band's active-calorie blocks (calories above resting) are spread over the minutes they cover, split by time where a block " +
        "crosses a stretch's edge, and matched to your band minutes. A walk = ${PriceMath.WALK_MIN} minutes or more in a row at " +
        "${PriceMath.SPM_LO} to ${PriceMath.SPM_HI} steps a minute, priced for 10 minutes. A kilometre = a walk's calories over its distance " +
        "(its steps times the band's distance per step that day). A circuit = the calories from its start to its end. A flight = the " +
        "calories in the minutes the band counted floors, over the floors; on a day the band wrote no floors, the calories in the " +
        "minutes of each climb up stairs the phone's pressure sensor saw (Lift or stairs), over its height in floors of " +
        "${Fmt.num(ClimbMath.FLOOR_M, 0)} m. Each price is the middle of the last ${PriceMath.DAYS} days' " +
        "stretches, from ${PriceMath.MIN}; a stretch whose minutes the blocks do not all cover is left out.",
    from = "Your band's calories, steps, distance and floors through Health Connect, your circuits, and the stairs climbs from this phone's pressure sensor. Worked out by Air Live.",
    good = "The band's calories are its own estimate from heart rate and movement, not a measure of fat burned.",
)

private val GAP_INFO = InfoText(
    what = "Today's burn so far, where it is heading by midnight, and the walk that closes the daily gap you set.",
    how = "Burned so far = the band's total calories today up to its newest block. On pace = that divided by your usual share of the " +
        "day's burn by the same time (the middle over your newest ${PriceGapMath.DAYS} days with 23 hours of blocks, from ${PriceGapMath.MIN_DAYS}). " +
        "Needed = what you ate today (typed here, else Health Connect) plus the gap you set. The walk = what is short, at your walking " +
        "price from the price list.",
    from = "Your band's calories through Health Connect, what you log on Eating and fasting and your price list. Worked out by Air Live.",
    good = "An estimate: an evening unlike your usual ones moves it, and the band's calories are its own estimate.",
)

private val WX_INFO = InfoText(
    what = "How the weather moves your daily steps: the middle of your steps on rainy, very hot and bad-air days against fine days.",
    how = "Each day the app read the weather (Places, D14) gets its kinds: rainy = ${PriceWxKind.RAIN.rule}; very hot = ${PriceWxKind.HOT.rule}; " +
        "bad air = ${PriceWxKind.AIR.rule}; fine = none of those. Then the middle of the band's steps on each kind of day against fine days. " +
        "A day counts with ${Fmt.count(PriceWxSteps.MIN_STEPS)} band steps or more, tagged days are left out, and a kind shows from ${PriceWxSteps.MIN} days.",
    from = "Your band's steps and the weather readings kept on this phone. Worked out by Air Live.",
    good = "A pattern in your own days, not a cause: rainy days may also be busy days.",
)

private val SCREEN_INFO = InfoText(
    what = "Your screen minutes a day set beside your steps, your longest sitting block and your sleep, and the hours with screen time and no steps.",
    how = "Screen minutes come from Android's screen on and off records (Usage access), one number a day kept since 4.7. The link is " +
        "Spearman's rank correlation of screen minutes and band steps on the same day, from ${PriceScreenSteps.MIN_LINK} days, said only when " +
        "its chance check passes (p under 0.05). An hour with screen time and no steps = ${PriceScreenSteps.IDLE_SCREEN}+ screen minutes, the " +
        "band worn ${PriceScreenSteps.WORN}+ minutes of the hour and no band steps in it, over the last 7 days.",
    from = "This phone's screen records and your band's steps and sleep. Worked out by Air Live. Never which apps.",
    good = "A link, not a cause, with its number of days.",
)

private val LOOK_INFO = InfoText(
    what = "The share of your steps taken while the screen was on and unlocked, and the minutes walked that way.",
    how = "Android's records give when the screen was on and when the lock screen was gone. A minute with the screen on and unlocked for " +
        "half of it or more counts its steps: from the phone's step counter where it has readings for that minute (Air Live was " +
        "listening), else from the band's minute. A walking minute has ${PriceLook.WALK_STEPS} steps or more. The share is set against the " +
        "band's steps for the day. The last 7 days.",
    from = "This phone's screen records and step counter, and your band's steps. Worked out by Air Live.",
)

private val GOALS_INFO = InfoText(
    what = "Your daily steps and active-minutes goals, and why each moved this week.",
    how = "Each Monday a goal is reset to the middle of the last ${PriceGoals.WINDOW} days plus 5 % (from ${PriceGoals.MIN_DAYS} days with band data, " +
        "tagged days left out), moved at most 10 % from last week's goal and never under your floor (Your floor's steps if you set one, " +
        "else ${Fmt.count(PriceGoals.FLOOR_STEPS)} steps and ${PriceGoals.FLOOR_ACTIVE} active minutes). On a day readiness says take it easy, each " +
        "goal is eased by 20 % for that day. A pinned goal never moves. Active minutes follow the active-minutes rule: a minute at 40 to " +
        "59 % of your heart rate reserve counts once, at 60 % or more twice.",
    from = "Your band's steps and heart rate by the minute, your readiness and your floor. Worked out by Air Live.",
    good = "The first goal is ${Fmt.count(PriceGoals.FIRST_STEPS)} steps and ${PriceGoals.FIRST_ACTIVE} active minutes until enough days are in.",
)

private val GUIDE_INFO = InfoText(
    what = "Four ticks a week against public guidelines: active minutes, strength days, sleep and long sitting.",
    how = "The last 7 finished days (today is not over, so it is not in them), as WEEK counts them, and the spans of 7 days before. Active minutes: a minute at 40 to 59 % of your heart rate reserve counts once, at 60 % or more twice " +
        "(WHO 2020: 150 minutes a week). Strength days: a day with a circuit or a band workout named strength or weights (WHO 2020: 2 a " +
        "week). Sleep: the average of the band's nights that ended in those 7 days (adult guidance: 7 hours). Sitting: days with no still " +
        "block over 60 minutes while awake, judged on days with the band worn 8 hours (Air Live's own rule; 5 days). Days still to come " +
        "never count as misses.",
    from = "Your band's heart rate, steps, workouts and sleep, and your circuits. Counted by Air Live.",
    good = "Counts against guidance, not a health check.",
)

/** U6: today's steps goal (the one every steps card and chart draws): the week's moving goal, a pinned one, or eased today. */
fun stepGoal(s: UiState): Int = dayGoal(s).steps

/** 6.0 C-75: the steps goal of the day on screen: a past day keeps its own week's goal, never today's. */
fun shownStepGoal(s: UiState): Int = dayGoal(s, s.hist.past?.date).steps

/** 6.0 C-75: each day's own steps goal (the goal of that day's week, or a pinned one). */
fun stepGoalOf(s: UiState): (LocalDate) -> Int = { d -> dayGoal(s, d).steps }

/** 6.0 C-75: the goal line's words when the days of a board had goals of their own. */
fun goalWords(goal: Int, goals: Collection<Int>, one: String): String =
    if (goals.all { it == goal }) one else "Each day against its own week's goal; the line is today's, ${Fmt.count(goal)}"

/** U6: today's active-minutes goal. */
fun activeGoal(s: UiState): Int? = dayGoal(s).active

private fun price(s: UiState, k: PriceKind): Price? = s.out.price.prices?.firstOrNull { it.kind == k }
private fun zone(): ZoneId = ZoneId.systemDefault()

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

/** A whole-number box (kcal, steps). */
@Composable
private fun NumberBox(value: String, onChange: (String) -> Unit, hint: String, talk: String, modifier: Modifier = Modifier) {
    val c = air
    BasicTextField(
        value, { v -> onChange(v.filter { it.isDigit() }.take(5)) },
        modifier.heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md).padding(horizontal = 12.dp, vertical = 12.dp)
            .semantics { contentDescription = talk },
        textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        decorationBox = { inner -> if (value.isEmpty()) T(hint, AirType.body, color = c.text2); inner() },
    )
}

/** A row with a value and minus / plus. */
@Composable
private fun StepRow(title: String, sub: String?, value: String, minus: () -> Unit, plus: () -> Unit) {
    // Big text: the stepper goes under the words, so the title is not squeezed to a word a line.
    val stacked = LocalDensity.current.fontScale > 1.3f
    val stepper: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "Less $title", air.accent, minus)
            T(value, AirType.bodyStrong, Modifier.widthIn(min = 72.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "More $title", air.accent, plus)
        }
    }
    if (!stacked) ListRow(title, sub, trailing = { stepper() })
    else Column(Modifier.fillMaxWidth()) {
        ListRow(title, sub)
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) { stepper() }
    }
}

// ---------------------------------------------------------------- R8 + R11 on Calories burned

/** Activity > Calories burned: R8 your price list, R11 close today's gap. */
@Composable
fun PriceCaloriesSections(s: UiState) {
    val p = s.out.price
    if (!p.ready) return
    if (!s.past) GapSection(s)
    PriceListSection(s)
}

@Composable
private fun PriceListSection(s: UiState) {
    val p = s.out.price
    Section("Your price list", PRICE_INFO) {
        val prices = p.prices
        if (prices == null) {
            EmptyBlock(if (p.noKcal) "Needs the band's calories from Health Connect: they could not be read yet." else "Working out your prices from the band's calories…")
            return@Section
        }
        ValueRows(prices.map { pr ->
            val sub = if (pr.kind == PriceKind.FLIGHT && !p.floors && !p.climbs && pr.kcal == null) "Needs floors from the band or Lift or stairs" else if (pr.kcal != null) "Middle of ${pr.n} stretches, last ${PriceMath.DAYS} days" else "${pr.n} of ${PriceMath.MIN} stretches so far"
            Triple(pr.kind.title, sub, pr.kcal?.let { Fmt.kcal(it) } ?: "Not yet")
        })
        if (!p.floors) {
            Gap(8)
            Note(when {
                p.climbs -> "Your band writes no floors, so a flight's price comes from the climbs up stairs this phone's pressure sensor saw (Lift or stairs)."
                s.out.gauges.baro == false -> "Your band has written no floors to Health Connect and this phone has no pressure sensor, so a flight of stairs has no price."
                else -> "Your band has written no floors to Health Connect. Switch on Lift or stairs (MOVE > Steps today) and the phone's pressure sensor counts your climbs up stairs instead."
            })
        }
        Gap()
        var kcal by remember { mutableStateOf("250") }
        T("The other way round", AirType.label, color = air.text2)
        Gap(4)
        Row(verticalAlignment = Alignment.CenterVertically) {
            NumberBox(kcal, { kcal = it }, "kcal", "Calories to turn into walking", Modifier.width(120.dp))
            Spacer(Modifier.width(12.dp))
            val walk = price(s, PriceKind.WALK10)
            val n = kcal.toIntOrNull()
            T(
                when {
                    n == null || n <= 0 -> "Type the calories"
                    walk?.kcal == null -> "Needs your walking price first"
                    else -> PriceMath.reverse(n, walk) ?: ""
                },
                AirType.bodyStrong, Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun GapSection(s: UiState) {
    val a = LocalActs.current
    val p = s.out.price
    val today = DayClock.today(LocalClock.current) // round 5 C-123: the day you live
    val target = s.out.int(PriceKeys.R11_GAP, 0).takeIf { it > 0 }
    val zone = LocalClock.current.zone
    Section("Close today's gap", GAP_INFO) {
        RowGroup {
            StepRow("Daily gap you want", "Burn this much more than you eat", target?.let { Fmt.kcal(it) } ?: "Not set",
                { a.out(OutCmd.Pref(PriceKeys.R11_GAP, ((target ?: 0) - 50).takeIf { it > 0 }?.toString())) },
                { a.out(OutCmd.Pref(PriceKeys.R11_GAP, ((target ?: 450) + 50).coerceAtMost(1500).toString())) })
            Divider()
            SwitchRow("Remind me at 18:00", "Only when today's pace falls short of the gap", s.out.on(PriceKeys.R11_NUDGE)) { a.out(OutCmd.Switch(PriceKeys.R11_NUDGE, it)) }
        }
        Gap(8)
        val g = PriceGapMath.now(PriceGapMath.todayBurn(s, today, zone), p.burns, today, s.burn.ins?.food?.today?.eaten, target, price(s, PriceKind.WALK10))
        when {
            g == null -> Note("Waiting for today's calories from the band.")
            else -> {
                ValueRows(listOfNotNull(
                    Triple("Burned so far", "Up to ${Fmt.clock(g.upToMin.coerceAtMost(1439))}", Fmt.kcal(g.soFar)),
                    Triple("On pace for", if (g.onPace != null) "Your usual day over ${g.days} days" else if (g.days == 0) "Needs ${PriceGapMath.MIN_DAYS} full days of the band's calories" else "Too early in the day to say", g.onPace?.let { Fmt.kcal(it) } ?: "Not yet"),
                    Triple("Eaten today", "Typed, else Health Connect", g.eaten?.let { Fmt.kcal(it) } ?: "Not logged"),
                    g.needed?.let { Triple("Needed for your gap", "Eaten + ${Fmt.kcal(g.target ?: 0)}", Fmt.kcal(it)) },
                ))
                Gap(8)
                T(when {
                    target == null -> "Set a daily gap to see the walk that closes it."
                    g.eaten == null -> "Log what you ate today on Eating and fasting to see the walk that closes your gap."
                    else -> PriceGapMath.sentence(g)
                }, AirType.body)
            }
        }
    }
}

/** Today card "closegap": from 18:00 while today's gap is open. */
@Composable
fun CloseGapTodayCard(s: UiState) {
    val nav = LocalNav.current
    val clock = LocalClock.current
    val now = Instant.now(clock).atZone(zone())
    if (now.hour < PriceGapMath.FROM_HOUR) return
    val p = s.out.price
    val target = s.out.int(PriceKeys.R11_GAP, 0).takeIf { it > 0 } ?: return
    val today = DayClock.today(clock) // round 5 C-123 / P-78: the day you live, and the one burned-today number
    val g = PriceGapMath.now(PriceGapMath.todayBurn(s, today, clock.zone), p.burns, today, s.burn.ins?.food?.today?.eaten, target, price(s, PriceKind.WALK10)) ?: return
    val short = g.short?.takeIf { it > 0 } ?: return
    SummaryCard(
        Icons.Rounded.LocalFireDepartment, "Close today's gap", g.walkMin?.toString() ?: Fmt.count(short),
        if (g.walkMin != null) "min walk" else "kcal short",
        line = "Burned ${Fmt.count(g.soFar)} so far, on pace for ${Fmt.count(g.onPace ?: g.soFar)} · your gap needs ${Fmt.count(g.needed ?: 0.0)}",
    ) { nav.open("calories") }
}

// ---------------------------------------------------------------- U6, T6, T7, T8 on Steps

/** Activity > Steps: U6 goals that move, T6 weather and steps, T7 screen against steps, T8 steps with the screen on. */
@Composable
fun PriceStepsSections(s: UiState) {
    if (!s.out.price.ready) return
    GoalsSection(s)
    WeatherSection(s)
    if (!s.past) {
        ScreenSection(s)
        LookSection(s)
    }
}

@Composable
private fun GoalsSection(s: UiState) {
    val nav = LocalNav.current
    val g = dayGoal(s)
    Section("Goals that move with you", GOALS_INFO) {
        ValueRows(listOf(
            Triple("Steps a day", g.stepsWhy, Fmt.count(g.steps)),
            Triple("Active minutes a day", g.activeWhy, "${g.active} min"),
        ))
        Gap(4)
        RowGroup { ListRow("Pin or change, and past weeks", null, Icons.Rounded.PushPin, chevron = true) { nav.open(R_GOALS) } }
    }
}

@Composable
private fun WeatherSection(s: UiState) {
    val nav = LocalNav.current
    val p = s.out.price
    Section("Weather and your steps", WX_INFO) {
        val rows = p.wx
        if (rows == null) { Note("No weather kept yet. Weather is read while Places is on and the phone knows roughly where you are."); return@Section }
        ValueRows(rows.map { r -> Triple(r.kind.title, "${r.days} ${if (r.days == 1) "day" else "days"}" + if (r.median == null) " · needs ${PriceWxSteps.MIN}" else "", r.median?.let { Fmt.count(it) + " steps" } ?: "Not yet") })
        val lines = rows.mapNotNull { PriceWxSteps.line(it) }
        if (lines.isNotEmpty()) { Gap(8); T(lines.joinToString(". ") + ".", AirType.body) }
        val limit = PlanKeys.limits(s.out).rain
        val rain = if (s.past) null else PriceWxSteps.rainAhead(s.out.plans.wx, LocalClock.current.millis(), limit)
        if (rain != null) {
            Gap()
            T("Rain is forecast from ${Fmt.clock(rain.hour * 60)}: an indoor plan", AirType.label, color = air.text2)
            Gap(4)
            val walk = price(s, PriceKind.WALK10)?.kcal
            val flight = price(s, PriceKind.FLIGHT)?.kcal
            RowGroup {
                ListRow("Hourly circuit", s.burn.plan.summary(), Icons.Rounded.FitnessCenter, chevron = true) { nav.open("circuit") }
                Divider(56.dp)
                ListRow("Stairs", if (flight != null && walk != null) "About ${maxOf(1, (walk / flight).toInt())} flights cost what 10 minutes of walking do" else "Up and down, at your own pace", Icons.Rounded.Stairs)
                Divider(56.dp)
                ListRow("Indoor pace", "Walk at home; the phone counts speed and distance", Icons.AutoMirrored.Rounded.DirectionsWalk, chevron = true) { nav.open("sensors") }
            }
        }
    }
}

@Composable
private fun ScreenSection(s: UiState) {
    val nav = LocalNav.current
    val p = s.out.price
    Section("Screen time and your steps", SCREEN_INFO) {
        if (!PermLogic.on(Perm.USAGE, s.setup.snap) || p.idle == null) { NeedsBlock(Perm.USAGE); Gap(8); Note("With it on: screen minutes beside your steps each day, and the hours with screen time and no steps."); return@Section }
        val today = LocalDate.now(LocalClock.current)
        val last = p.screen.takeLast(3).reversed()
        if (last.isEmpty()) Note("Screen minutes are kept one number a day from the day Usage access is on; the first full day shows tomorrow.")
        else ValueRows(last.map { d ->
            Triple(Fmt.date(d.date, today), listOfNotNull(
                d.steps?.let { "${Fmt.count(it)} steps" }, d.sit?.let { "longest sit ${Fmt.dur(it)}" }, d.sleep?.let { "slept ${Fmt.dur(it)}" },
            ).joinToString(" · ").ifEmpty { "No band data" }, Fmt.dur(d.screen))
        })
        Gap(8)
        p.link?.let { T(PriceScreenSteps.linkLine(it), AirType.body) }
        Gap(8)
        Note(idleLine(p.idle))
        Gap(4)
        RowGroup { ListRow("Every day and every hour", null, Icons.Rounded.Smartphone, chevron = true) { nav.open(R_SCREEN) } }
    }
}

private fun idleLine(idle: List<PriceIdleHour>): String {
    if (idle.isEmpty()) return "No hour of the last 7 days had screen time and no steps at all."
    val by = PriceScreenSteps.byHour(idle)
    val top = by.indices.filter { by[it] > 0 }.sortedByDescending { by[it] }.take(3)
    return "${idle.size} ${if (idle.size == 1) "hour" else "hours"} of the last 7 days had screen time and no steps at all; most often " +
        top.joinToString(", ") { "${Fmt.clock(it * 60)} (${by[it]})" } + "."
}

@Composable
internal fun LookSection(s: UiState) {
    val p = s.out.price
    val look = p.look ?: return
    Section("Steps with the screen on", LOOK_INFO) {
        val today = LocalDate.now(LocalClock.current)
        val line = PriceLook.line(look)
        if (line == null) { Note("Needs the band's steps or the phone's step counter for the last 7 days."); return@Section }
        T("$line.", AirType.body)
        Gap(8)
        ValueRows(look.filter { it.share != null }.reversed().map { d ->
            Triple(Fmt.date(d.date, today), "${Fmt.count(d.steps)} steps, ${Fmt.dur(d.walkMin)} walking · counted by the ${d.by}", Fmt.share(d.share!!))
        })
        if (!p.lockSeen) { Gap(8); Note("This phone does not report its lock screen, so every minute with the screen on counts.") }
    }
}

/** Heart > Your heart in your day: T7's hours with screen time and no steps (compact; the full view is one tap away). */
@Composable
fun ScreenStepsSection(s: UiState) {
    val p = s.out.price
    val idle = p.idle ?: return
    if (s.past) return
    val nav = LocalNav.current
    Section("Screen time with no steps", SCREEN_INFO) {
        Note(idleLine(idle))
        Gap(4)
        RowGroup { ListRow("Screen time and your steps", null, Icons.Rounded.Smartphone, chevron = true) { nav.open(R_SCREEN) } }
    }
}

// ---------------------------------------------------------------- U7 on Your week

private fun tickPill(t: PriceTick): Pair<Tone, String> = when (t.state) {
    PriceTickState.MET -> Tone.GOOD to "Met"
    PriceTickState.OPEN -> Tone.NEUTRAL to "Not yet"
    PriceTickState.MISSED -> Tone.WATCH to "Missed"
}

/**
 * Round 5 C-116: the guideline weeks WEEK's chart draws (RlGuideWeeks): Week7's 7 finished days ending before [day] (the
 * day on view; a past day: ending on it), then back 7 days at a time, each counted whole. [k] = 0 the newest, 1 the one
 * before ... One meaning of "the last 7 days" on the tab, this section and its page (no calendar weeks from Monday).
 */
internal fun guideWeek(s: UiState, day: LocalDate, k: Int): PriceGuideWeek {
    val p = s.out.price
    val sleep = s.insight?.year.orEmpty().mapNotNull { r -> r.night?.asleep?.let { r.date to it } }.toMap()
    val w = Week7.days(day.minusDays(7L * k), !s.past)
    return PriceGuide.week(w.first(), w.last().plusDays(1), p.stats.associateBy { it.date }, p.strength, sleep, p.zones)
}

private fun guideNow(s: UiState, day: LocalDate): PriceGuideWeek = guideWeek(s, day, 0)

/** "3 of 4 in the last 7 days" / "… in the 7 days to Fri 27 Nov". */
private fun guideLine(w: PriceGuideWeek, k: Int, today: LocalDate): String =
    "${w.met} of ${w.ticks.size} " + if (k == 0) "in the last 7 days" else "in the 7 days to ${Fmt.date(w.monday.plusDays(6), today)}"

/** Trends > Your week: U7 four ticks against public guidelines. */
@Composable
fun GuidelineWeekSection(s: UiState) {
    if (!s.out.price.ready) return
    val nav = LocalNav.current
    val today = heartToday(s) // round 5 C-116: the day on view (DayClock), as WEEK
    val w = guideNow(s, today)
    Section("Weekly guideline check", GUIDE_INFO) {
        T(guideLine(w, 0, today), AirType.titleS)
        Gap(8)
        GuideRows(w)
        Gap(4)
        RowGroup { ListRow("The ${PriceGuide.WEEKS} spans of 7 days before", null, null, chevron = true) { nav.open(R_WEEK) } }
    }
}

@Composable
private fun GuideRows(w: PriceGuideWeek) {
    RowGroup {
        w.ticks.forEachIndexed { i, t ->
            if (i > 0) Divider()
            ListRow(t.title, t.have, pill = tickPill(t))
        }
    }
}

// ---------------------------------------------------------------- U6 in Settings > Your body and goals

/** Settings > Your body and goals, the Goals section: U6 steps and active minutes, pin, floor, why it moved. */
@Composable
fun MovingGoalsSettings(s: UiState) {
    val a = LocalActs.current
    val g = dayGoal(s)
    // round 6 C-137: a pin keeps the day it was set (PinGoal), so the days before it keep their own goals
    val today = s.ins?.today ?: DayClock.today(LocalClock.current)
    val prefS = s.out.pref(PriceKeys.U6_PIN_STEPS)
    val prefA = s.out.pref(PriceKeys.U6_PIN_ACTIVE)
    val pinS = PinGoal.on(prefS, today)
    val pinA = PinGoal.on(prefA, today)
    fun pinSteps(v: Int?) = a.out(OutCmd.Pref(PriceKeys.U6_PIN_STEPS, PinGoal.set(prefS, v, today)))
    fun pinActive(v: Int?) = a.out(OutCmd.Pref(PriceKeys.U6_PIN_ACTIVE, PinGoal.set(prefA, v, today)))
    fun pinnedWords(pref: String?) = PinGoal.since(pref, today)?.let { "Pinned by you since ${Fmt.dayMonth(it)}" } ?: "Pinned by you"
    RowGroup {
        if (pinS != null) StepRow("Steps a day", pinnedWords(prefS), Fmt.count(pinS),
            { pinSteps((pinS - 500).coerceAtLeast(1000)) },
            { pinSteps((pinS + 500).coerceAtMost(40_000)) })
        else ListRow("Steps a day", g.stepsWhy, null, value = Fmt.count(g.steps))
        Divider()
        SwitchRow("Pin the steps goal", "A pinned goal stays where you set it", pinS != null) { on ->
            pinSteps(if (on) g.steps else null)
        }
        Divider()
        if (pinA != null) StepRow("Active minutes a day", pinnedWords(prefA), "$pinA min",
            { pinActive((pinA - 5).coerceAtLeast(5)) },
            { pinActive((pinA + 5).coerceAtMost(240)) })
        else ListRow("Active minutes a day", g.activeWhy, null, value = "${g.active} min")
        Divider()
        SwitchRow("Pin the active-minutes goal", "A pinned goal stays where you set it", pinA != null) { on ->
            pinActive(if (on) g.active else null)
        }
    }
    Spacer(Modifier.height(8.dp))
    Note("Each Monday a goal that is not pinned moves to the middle of your last ${PriceGoals.WINDOW} days plus 5 %, at most 10 % a week, never under " +
        PriceGoals.floor(s.out.pref(PlanKeys.U4_STEPS)?.toIntOrNull()).words + ".")
}

// ---------------------------------------------------------------- screens

/** A Price screen by its id ("x48:price..."). */
@Composable
fun PriceScreen(id: String, s: UiState) {
    when (id) {
        "price/screen" -> ScreenScreen(s)
        "price/goals" -> GoalsScreen(s)
        "price/week" -> WeekScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

@Composable
private fun ScreenScreen(s: UiState) {
    val p = s.out.price
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("Screen time and your steps", SCREEN_INFO) {
        if (!PermLogic.on(Perm.USAGE, s.setup.snap) || p.idle == null) { NeedsBlock(Perm.USAGE); return@DetailScreen }
        val days = p.screen.takeLast(30)
        Section("Screen minutes by day") {
            if (days.size < 2) { Note("Shows from 2 days of screen minutes; ${days.size} so far."); return@Section }
            var sel by remember { mutableStateOf<Int?>(null) }
            Panel {
                AirChart(ChartData(
                    ChartKind.BARS, days.map { it.screen.toDouble() }, days.map { Fmt.date(it.date, today) }, dayTicks(days.map { it.date }, today),
                    "minutes", { Fmt.dur(it.toInt()) }, "Screen minutes on each of the last ${days.size} days with them.",
                ), sel, { sel = it })
            }
            Gap(8)
            p.link?.let { T(PriceScreenSteps.linkLine(it), AirType.body) }
        }
        Section("Hours with screen time and no steps") {
            val by = PriceScreenSteps.byHour(p.idle)
            var sel by remember { mutableStateOf<Int?>(null) }
            Panel {
                AirChart(ChartData(
                    ChartKind.BARS, by.map { it.toDouble() }, (0..23).map { Fmt.clock(it * 60) }, listOf(0 to "00", 6 to "06", 12 to "12", 18 to "18"),
                    "hours", { "${it.toInt()}" }, "How many of the last 7 days had screen time and no steps in each hour.",
                ), sel, { sel = it })
            }
            Gap(8)
            Note(idleLine(p.idle))
        }
        Section("Every day") {
            if (days.isEmpty()) { Note("No full day kept yet."); return@Section }
            ValueRows(days.reversed().map { d ->
                Triple(Fmt.date(d.date, today), listOfNotNull(
                    d.steps?.let { "${Fmt.count(it)} steps" }, d.sit?.let { "longest sit ${Fmt.dur(it)}" }, d.sleep?.let { "slept ${Fmt.dur(it)}" },
                ).joinToString(" · ").ifEmpty { "No band data" }, Fmt.dur(d.screen))
            })
        }
    }
}

@Composable
private fun GoalsScreen(s: UiState) {
    val today = LocalDate.now(LocalClock.current)
    val weeks = s.out.price.goals
    DetailScreen("Goals that move with you", GOALS_INFO) {
        Section("Today") { MovingGoalsSettings(s) }
        Section("Week by week") {
            if (weeks.isEmpty()) { Note("The first week's goals are set on the next Monday."); return@Section }
            ValueRows(weeks.takeLast(12).reversed().map { w ->
                Triple("Week of ${Fmt.date(w.monday, today)}", w.stepsWhy, "${Fmt.count(w.steps)} · ${w.active} min")
            })
        }
    }
}

@Composable
private fun WeekScreen(s: UiState) {
    val today = heartToday(s) // round 5 C-116: WEEK's 7-day spans (Week7), the day you live
    val past = (PriceGuide.WEEKS downTo 1).map { guideWeek(s, today, it) }
    DetailScreen("Weekly guideline check", GUIDE_INFO) {
        val w = guideNow(s, today)
        Column {
            T(guideLine(w, 0, today), AirType.titleS)
            Gap(8)
            GuideRows(w)
        }
        Section("The ${PriceGuide.WEEKS} spans of 7 days before") {
            var sel by remember { mutableStateOf<Int?>(null) }
            Panel {
                AirChart(ChartData(
                    ChartKind.BARS, past.map { it.met.toDouble() }, past.map { "7 days from ${Fmt.date(it.monday, today)}" },
                    past.indices.filter { it % 2 == 0 }.map { it to Fmt.date(past[it].monday, today) },
                    "of 4", { "${it.toInt()} of 4" }, "Guidelines met in each of the ${past.size} spans of 7 days before these.", yMin = 0.0, yMax = 4.0,
                ), sel, { sel = it })
            }
            Gap(8)
            ValueRows(past.reversed().map { pw ->
                Triple("7 days from ${Fmt.date(pw.monday, today)}", pw.ticks.filter { it.state == PriceTickState.MET }.joinToString(", ") { it.title.lowercase() }.ifEmpty { "None met" }, "${pw.met} of 4")
            })
            Gap(8)
            Note("Active minutes and the sitting days come from the band's minutes kept on this phone; strength workouts from the band's last 30 days.")
        }
    }
}

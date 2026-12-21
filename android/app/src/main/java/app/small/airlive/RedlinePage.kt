package app.small.airlive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Air Live 6.0 row 4: the page map (round-3-product.md section 4). Every REDLINE tab is built like the Sleep page:
 * one subject, the exact window in the header, three numbers with their meaning, ONE 7-day chart against a labelled
 * target, two cards that each answer one question, then a row of deeper pages (each one subject). What left the tabs
 * (the NOW moments, the 24 h strip, tests, sensors, Show, games ...) lives under the gear in TOOLS.
 */

/** The REDLINE tabs by subject (6.0): MOVE, HEART, WORKOUTS, SLEEP, WEEK (CLEAR keeps [TABS]). */
val RL_TABS = listOf("Move", "Heart", "Workouts", "Sleep", "Week")

/** TOOLS under the gear (6.0 row 4): what left the tabs. */
const val RL_TOOLS_ROUTE = "rl-tools"

/** WEEK's deeper page: every number, this week against last (the card stack that used to fill the tab). */
const val RL_WEEK_NUMBERS_ROUTE = "rl-week-numbers"

/** HEART's deeper page: the live heart (rev counter, laps, zone stripes, the day's graph). */
/** Round 5 C-108: one id for the one now page ("live": ScreenUse keeps the screen on and refreshes it fast there). */
const val RL_HEART_NOW_ROUTE = "live"

/** Rule 5: one card, one question: its question, one number and one plain line. */
class RlAsk(
    val question: String,
    val label: String,
    val value: String,
    val line: String,
    val open: String?,
    val talk: String,
    val color: Color? = null,
    /** 6.0 C-71: done before the page opens (Last route: pick the route the card shows, never an older one). */
    val before: (() -> Unit)? = null,
)

/** Rule 5: the page's two question cards side by side (stacked with big text); one alone takes the width. */
@Composable
fun RlAsks(asks: List<RlAsk>) {
    if (asks.isEmpty()) return
    val nav = LocalNav.current
    val big = LocalDensity.current.fontScale > 1.3f
    val tile: @Composable (RlAsk, Modifier) -> Unit = { a, m ->
        RlBlock(a.talk, a.open?.let { r -> { a.before?.invoke(); nav.open(r) } }, m) {
            // 6.0 C-87 / P-52: the question and label wrap, the value fits: never "Are you on a run of good da…"
            T(a.question, AirType.secondary, color = air.text2, maxLines = 4)
            Spacer(Modifier.height(6.dp))
            T(a.label, AirType.label, color = air.text2, maxLines = 2)
            TFit(a.value, AirType.numL.copy(fontSize = 36.sp, lineHeight = 42.sp), color = a.color ?: air.text)
            T(a.line, AirType.secondary, color = air.text2) // 6.0 row 5, round 5 P-82: a whole line, never cut off (no line cap)
        }
    }
    if (!big && asks.size > 1) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.cardGap)) {
        asks.forEach { tile(it, Modifier.weight(1f).fillMaxHeight()) }
    } else Column(verticalArrangement = Arrangement.spacedBy(Space.cardGap)) { asks.forEach { tile(it, Modifier.fillMaxWidth()) } }
}

/** A deeper page under a tab: its one subject, a short line, its route. */
class RlDeep(val title: String, val sub: String, val icon: ImageVector?, val route: String)

/** The row of deeper pages under the two cards. */
@Composable
fun RlDeeper(rows: List<RlDeep>) {
    if (rows.isEmpty()) return
    val nav = LocalNav.current
    Spacer(Modifier.height(4.dp))
    RowGroup {
        rows.forEachIndexed { i, r ->
            if (i > 0) Divider(56.dp)
            ListRow(r.title, r.sub, r.icon, chevron = true) { nav.open(r.route) }
        }
    }
}

/** Rule 3: a row of headline readouts under the hero (stacked with big text). */
@Composable
fun RlReadouts(items: List<@Composable (Modifier) -> Unit>) {
    if (items.isEmpty()) return
    val big = LocalDensity.current.fontScale > 1.3f
    if (!big) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEach { it(Modifier.weight(1f)) }
    } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { items.forEach { it(Modifier.fillMaxWidth()) } }
}

/** TOOLS (6.0 row 4): the NOW moments and the 24 h strip that left MOVE, and the places that left the tabs. */
@Composable
fun RlToolsScreen(s: UiState) = DetailScreen("Tools", null) {
    if (!s.past) {
        // round 5 C-125: the Quick log (coffee, water, a drink, your own buttons, doses, mood) has its REDLINE place here,
        // one card gap under the NOW cards; since P-51 nothing opens the 5.x card list it lived in, and every
        // "Tools > Quick log" line points here
        Column(verticalArrangement = Arrangement.spacedBy(Space.cardGap)) {
            RlNowTools(s)
            TodayCard("quicklog", s)
        }
        Spacer(Modifier.height(4.dp))
    }
    RlDayStrip(s)
    RlDeeper(
        listOf(
            RlDeep("Heart tests", "Recovery, fitness and the other tests", Icons.Rounded.FavoriteBorder, "tests"),
            RlDeep("Your heart in your day", "Meetings, apps, calls and noise against your heart", Icons.Rounded.CalendarMonth, "context"),
            RlDeep("Phone sensors", "What the phone senses now", Icons.Rounded.Sensors, "sensors"),
            // round 6 P-100: Show (monitor mode, the day clock, the day replay) and Mark a moment left Live heart for here
            RlDeep("Show", "Your numbers as a show: monitor mode, day clock, day replay and more", Icons.Rounded.AutoAwesome, "show"),
            RlDeep("Mark a moment", "Shake or press volume down to drop a marker on your heart graph", Icons.Rounded.Vibration, RL_MORE_ROUTE + "mark"),
            RlDeep("Games", "Today's board and the games", Icons.Rounded.SportsEsports, X414b.ROUTE + "games"),
            RlDeep("External strap", "A chest strap or arm band you pair", Icons.AutoMirrored.Rounded.DirectionsRun, X411.ROUTE + "strap"),
            RlDeep("AI insights", "Ask about your numbers", Icons.Rounded.Psychology, "ai"),
            RlDeep("Outside the app", "Widgets, tile, screen saver, TV, lights", Icons.Rounded.Widgets, "settings-outside"),
        ),
    )
}

/** 6.0 C-69: the words of a REDLINE error, each with its next step (never a dead end). */
internal object RlErr {
    /** Insights.compute failed: the band's data is fine, the working out is what failed. */
    const val INSIGHTS = "Air Live couldn't work out your numbers this time. Your band's data is safe in Health Connect: tap Try again."
}

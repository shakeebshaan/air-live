package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * 4.13 fork B renders: V8 saved chart views (the Trends card with none and three kept, a view of two and of three numbers,
 * a scrubbed day, New view, the list) and V9 own numbers (the formula editor reading and with an error, an own number's
 * screen, Your numbers, a shared file refused); light and dark. Made-up values only: 400 days from a seeded random.
 */
internal object VwSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

    private fun noon(d: LocalDate): Instant = d.atTime(12, 0).atZone(zone).toInstant()
    private fun at(d: LocalDate, h: Int, m: Int): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private class Made(
        val days: List<DayRec>, val habits: List<Pair<Long, String>>, val scores: Map<LocalDate, Map<String, Double>>,
        val active: Map<LocalDate, Double>, val runs: List<CircuitRun>,
    )

    /**
     * [n] days before today, slow made-up waves plus a little noise (so lines can be read): steps about 4,000-12,000, resting
     * 54-61 bpm, HRV 34-48 ms moving against it, 6-8 h asleep, more deep sleep after more steps, 0-3 coffees.
     */
    private fun make(n: Int): Made {
        val r = java.util.Random(413)
        val days = ArrayList<DayRec>()
        val habits = ArrayList<Pair<Long, String>>()
        val scores = HashMap<LocalDate, Map<String, Double>>()
        val active = HashMap<LocalDate, Double>()
        val runs = ArrayList<CircuitRun>()
        var ys = 8000
        for (b in n downTo 0) {
            val d = today.minusDays(b.toLong())
            val wave = kotlin.math.sin(b / 9.0)
            val steps = 8000 + (3000 * kotlin.math.sin(b / 6.0)).toInt() + r.nextInt(1500)
            val start = noon(d.minusDays(1)).plus(Duration.ofMinutes(600L + r.nextInt(60)))
            val asleep = 420 + (40 * kotlin.math.sin(b / 11.0)).toInt() + r.nextInt(25)
            val deep = 50 + (ys - 4000) / 400 + r.nextInt(8)
            val rem = 85 + r.nextInt(15)
            val night = if (b % 37 == 5) null else Sleep(start, start.plus(Duration.ofMinutes(asleep + 20L)), asleep, deep = deep, light = asleep - deep - rem, rem = rem, awake = 20)
            days += DayRec(
                d, steps = if (b == 0) 4200 else steps, rest = 57.5 + kotlin.math.round(3 * wave) + r.nextInt(2), hrv = 41.0 - kotlin.math.round(5 * wave) + r.nextInt(3), night = night,
                stress = 20 + r.nextInt(40), breath = 14.0 + r.nextInt(10) / 10.0,
            )
            repeat((1.5 + 1.5 * kotlin.math.sin(b / 20.0)).toInt() + r.nextInt(2)) { j -> habits += noon(d).minus(Duration.ofHours(4)).plus(Duration.ofHours(3L * j)).toEpochMilli() to "coffee" }
            if (b >= 1) scores[d] = mapOf("readiness" to 55.0 + r.nextInt(35), "sleepScore" to 60.0 + r.nextInt(30))
            if (b in 1..60) active[d] = 15.0 + r.nextInt(60)
            if (b in 1..60 && b % 3 == 0) {
                val t = at(d, 18, 0)
                runs += CircuitRun(t, t + 900_000L, listOf("squat", "push-up"), listOf(20, 15), listOf(20, 15), 70, 140, 25)
            }
            ys = steps
        }
        return Made(days, habits, scores, active, runs)
    }

    private val made = make(400)

    val views = listOf(
        SavedView(1, "Heart and sleep", listOf("rest", "sleep"), 90),
        SavedView(2, "Moving and resting", listOf("steps", "hrv", "own:1"), 30),
        SavedView(3, "Coffee and deep sleep", listOf("coffees", "deep"), 365),
    )
    val own = listOf(
        OwnNum(1, "Steps an hour asleep", "steps / sleep", "steps an hour", null),
        OwnNum(2, "Training count", "active minutes x 2 + circuits", "", true),
        OwnNum(3, "Deep share", "deep sleep / (sleep x 60) x 100", "%", true),
    )
    val notes = listOf(
        DayNote(today.minusDays(12), at(today.minusDays(12), 20, 0), "long walk"),
        DayNote(today.minusDays(5), at(today.minusDays(5), 21, 30), "late dinner"),
        DayNote(today.minusDays(40), at(today.minusDays(40), 9, 0), "new pillow"),
    )

    val none = ViewsUi(ready = true, scores = made.scores)
    val full = ViewsUi(true, views, own, made.scores, made.active, null, null)

    fun state(v: ViewsUi = full): UiState {
        val st = CS.ui
        return st.copy(
            out = st.out.copy(
                read = ReadUi(ready = true, days = made.days), views = v, tags = TagUi(true, mapOf(today.minusDays(20) to "sick")),
                dayNotes = NotesUi(true, notes),
            ),
            phone = st.phone.copy(habits = made.habits),
            burn = st.burn.copy(runs = made.runs),
        )
    }
}

/** A card or a section alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.vwAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

/** A whole screen drawn by itself (an editor opened with picks or a formula already in it). */
internal fun Paparazzi.vwScreen(st: UiState, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { body(st) }
            }
        }
    }
}

/** The app with [pick] as the view's touched day (LocalPick: the scrubbed day and its readout). */
internal fun Paparazzi.vwPicked(st: UiState, stack: List<String>, pick: Int, only: Boolean? = null) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalPick provides pick,
            ) {
                ClearApp(st, noop40, 4, stack, null, null)
            }
        }
    }
}

@Composable
internal fun VwCards(s: UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SavedViewsTrendsCard(s)
        OwnNumbersTrendsCard(s)
    }
}

class ClearViewsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun screen(id: String) = listOf(X413.ROUTE + "views" + id)

    // the Trends cards
    @Test fun trendsCardsNone() = paparazzi.vwAlone(VwSamples.state(VwSamples.none), "Trends") { VwCards(it) }
    @Test fun trendsCardsThree() = paparazzi.vwAlone(VwSamples.state(), "Trends") { VwCards(it) }

    // V8
    @Test fun viewTwo() = paparazzi.both(VwSamples.state(), tab = 4, stack = screen("/v/1"))
    @Test fun viewThree() = paparazzi.both(VwSamples.state(), tab = 4, stack = screen("/v/2"))
    @Test fun viewYear() = paparazzi.both(VwSamples.state(), tab = 4, stack = screen("/v/3"))
    /** 90 days: slot 77 is 12 days ago, the day of a note. */
    @Test fun viewScrubbed() = paparazzi.vwPicked(VwSamples.state(), screen("/v/1"), 77)
    @Test fun newView() = paparazzi.both(VwSamples.state(), tab = 4, stack = screen("/new"))
    @Test fun newViewPicked() = paparazzi.vwScreen(VwSamples.state()) { ViewEditScreen(it, null, listOf("rest", "hrv", "own:3")) }
    @Test fun viewList() = paparazzi.both(VwSamples.state(), tab = 4, stack = screen(""))

    // V9
    @Test fun formulaValid() = paparazzi.vwScreen(VwSamples.state()) { OwnEditScreen(it, null, OwnNum(0, "", "steps / sleep", "", null)) }
    @Test fun formulaError() = paparazzi.vwScreen(VwSamples.state()) { OwnEditScreen(it, null, OwnNum(0, "", "steps / sleeep", "", null)) }
    @Test fun ownScreen() = paparazzi.both(VwSamples.state(), tab = 4, stack = screen("/own/3"))
    /** The end of an own number's screen: its formula, Share as a file, Edit, Delete. */
    @Test fun ownShare() = paparazzi.vwAlone(VwSamples.state(), "Deep share") { OwnEnd(VwSamples.own[2], it) }
    @Test fun ownList() = paparazzi.both(VwSamples.state(), tab = 4, stack = screen("/own"))
    @Test fun ownListRefused() = paparazzi.both(
        VwSamples.state(VwSamples.full.copy(msg = "Not added: the formula uses \"zone minutes\", a name this Air Live does not know.")),
        tab = 4, stack = screen("/own"),
    )
    @Test fun ownNumbersSection() = paparazzi.vwAlone(VwSamples.state(), "Numbers") { OwnNumbersSection(it) }
    @Test fun ownNumbersSectionNone() = paparazzi.vwAlone(VwSamples.state(VwSamples.none), "Numbers") { OwnNumbersSection(it) }
}

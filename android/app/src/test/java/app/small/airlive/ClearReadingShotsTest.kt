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
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.7 fork R renders: the four Trends cards (Before and after, Sweet spots, Find days, Any two numbers) with data and
 * with too little, their four screens, Mark a change on Go to a day and the bedtime rule on What helps your sleep.
 * Made-up values only: 150 days from a seeded random, a gym start on 1 Oct and a new mattress 17 days ago.
 */
private val zone: ZoneId = ZoneId.systemDefault()
private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

internal object ReadSamples {
    val gym: LocalDate = LocalDate.of(2026, 10, 1)
    val mattress: LocalDate = today.minusDays(17)

    private class Made(val days: List<DayRec>, val habits: List<Pair<Long, String>>, val bites: List<Long>, val screen: Map<LocalDate, Int>)

    private fun noon(d: LocalDate): Instant = d.atTime(12, 0).atZone(zone).toInstant()

    /** [n] days before today: steps 3,000-14,000 (1,500 more from the gym start), bedtimes 22:00-00:59, deep sleep up after more steps and a 22:30 bedtime, HRV up after 8,000-11,000 steps, both up from the mattress on. */
    private fun make(n: Int): Made {
        val r = java.util.Random(47)
        val steps = HashMap<LocalDate, Int>()
        val bedAt = HashMap<LocalDate, Int>()
        for (b in n downTo 0) {
            val d = today.minusDays(b.toLong())
            steps[d] = 3000 + r.nextInt(11_000) + if (!d.isBefore(gym)) 1500 else 0
            bedAt[d] = 600 + 30 * r.nextInt(5) + r.nextInt(30)
        }
        val days = ArrayList<DayRec>()
        val habits = ArrayList<Pair<Long, String>>()
        val bites = ArrayList<Long>()
        val screen = HashMap<LocalDate, Int>()
        for (b in n downTo 0) {
            val d = today.minusDays(b.toLong())
            val y = d.minusDays(1)
            val ys = steps[y]
            val yb = bedAt[y]
            val after = !d.isBefore(mattress)
            val night = if (ys != null && yb != null) {
                val start = noon(y).plus(Duration.ofMinutes(yb.toLong()))
                val asleep = 330 + r.nextInt(150)
                val deep = 48 + (ys - 3000) / 600 + (if (yb in 630..659) 14 else 0) + r.nextInt(10) + (if (after) 12 else 0)
                val rem = 85 + r.nextInt(25)
                Sleep(start, start.plus(Duration.ofMinutes(asleep + 25L)), asleep, deep = deep, light = asleep - deep - rem, rem = rem, awake = 25)
            } else null
            val hrv = if (ys != null) 38.0 + (if (ys in 8000..11_000) 6 else 0) + r.nextInt(6) + (if (after) 4 else 0) else null
            days += DayRec(
                d, steps = if (b == 0) 4200 else steps[d], rest = 57.0 + r.nextInt(4) - (if (after) 1 else 0), hrv = hrv, night = night,
                stress = 20 + r.nextInt(40), breath = 14.0 + r.nextInt(10) / 10.0,
            )
            repeat(r.nextInt(4)) { j -> habits += noon(d).minus(Duration.ofHours(4)).plus(Duration.ofHours(3L * j)).toEpochMilli() to "coffee" }
            if (r.nextInt(6) == 0) habits += noon(d).plus(Duration.ofHours(8)).toEpochMilli() to "alcohol"
            bites += noon(d).plus(Duration.ofMinutes(420L + r.nextInt(150))).toEpochMilli()
            if (b in 1..60) screen[d] = 120 + r.nextInt(240)
        }
        return Made(days, habits, bites.sorted(), screen)
    }

    private val made = make(150)

    val marks = listOf(Mark(gym, "Started the gym"), Mark(mattress, "New mattress"))
    val rows = listOf(FRow("num", "sleep", Op.UNDER, 6.0), FRow("weekday"))
    val full = ReadUi(true, made.days, marks, rows, made.bites, made.screen)
    val few = ReadUi(true, made.days.takeLast(12), emptyList(), emptyList(), emptyList(), emptyMap())

    fun state(u: ReadUi = full, prefs: Map<String, String> = emptyMap(), viewDay: LocalDate? = null): UiState {
        val st = CS.ui
        return st.copy(
            out = st.out.copy(read = u, prefs = st.out.prefs + prefs, tags = TagUi(true, mapOf(today.minusDays(9) to "sick"))),
            phone = st.phone.copy(habits = made.habits),
            hist = st.hist.copy(viewDay = viewDay),
        )
    }

    val bedDeep = mapOf("n7.cause" to "bed", "n7.result" to "deep")
}

/** Sections or cards alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.readAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

@Composable
internal fun ReadCards(s: UiState) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BeforeAfterCard(s)
        SweetSpotsCard(s)
        FindDaysCard(s)
        TwoNumbersCard(s)
    }
}

class ClearReadingShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun screen(id: String) = listOf(X47.ROUTE + "read/" + id)

    // the Trends cards
    @Test fun trendsCards() = paparazzi.readAlone(ReadSamples.state(), "Trends") { ReadCards(it) }
    @Test fun trendsCardsTooFew() = paparazzi.readAlone(ReadSamples.state(ReadSamples.few), "Trends") { ReadCards(it) }

    // N6
    @Test fun beforeAndAfter() = paparazzi.both(ReadSamples.state(), tab = 4, stack = screen("before"))
    @Test fun beforeAndAfterNoMark() = paparazzi.both(ReadSamples.state(ReadSamples.few), tab = 4, stack = screen("before"))
    @Test fun goToADayMarkChange() = paparazzi.both(ReadSamples.state(viewDay = ReadSamples.mattress), tab = 4, stack = listOf("day"))
    @Test fun markChangeSection() = paparazzi.readAlone(ReadSamples.state(viewDay = ReadSamples.mattress), "Go to a day") { MarkChangeSection(it) }

    // N7
    @Test fun sweetSpots() = paparazzi.both(ReadSamples.state(), tab = 4, stack = screen("sweet"))
    @Test fun sweetSpotsBedtime() = paparazzi.both(ReadSamples.state(prefs = ReadSamples.bedDeep), tab = 4, stack = screen("sweet"))
    @Test fun sweetSpotsTooFew() = paparazzi.both(ReadSamples.state(ReadSamples.few), tab = 4, stack = screen("sweet"))
    @Test fun bedtimeOnWhatHelps() = paparazzi.both(ReadSamples.state(), tab = 3, stack = listOf("helps"))
    @Test fun bedtimeSection() = paparazzi.readAlone(ReadSamples.state(), "What helps your sleep") { BedtimeSweetSpot(it) }
    @Test fun bedtimeSectionTooFew() = paparazzi.readAlone(ReadSamples.state(ReadSamples.few), "What helps your sleep") { BedtimeSweetSpot(it) }

    // V1
    @Test fun findDays() = paparazzi.both(ReadSamples.state(), tab = 4, stack = screen("find"))
    @Test fun findDaysNoRows() = paparazzi.both(ReadSamples.state(ReadSamples.full.copy(rows = emptyList())), tab = 4, stack = screen("find"))

    // V2
    @Test fun anyTwoNumbers() = paparazzi.both(ReadSamples.state(), tab = 4, stack = screen("two"))
    @Test fun anyTwoNumbersTooFew() = paparazzi.both(ReadSamples.state(ReadSamples.few), tab = 4, stack = screen("two"))
}

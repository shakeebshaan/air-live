package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.9 fork H renders: P5 what a late night steals, P11 sleep by place and P9's entry (Sleep rhythm), P7 your real sleep need
 * (Sleep debt), T11 screen in the dark (Phone at night), T15 your first hour (Today card, Trends card, its screen), the P9
 * jet-lag form and plan, and the not-yet states. Made-up values only; standard time zone ids.
 */
private val zone: ZoneId = ZoneId.systemDefault()
private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()

internal object HabitsSamples {
    private fun ms(d: LocalDate, h: Int, m: Int): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    val steal = Steal(
        23 * 60 + 10, 7 * 60 + 5, 58, 2,
        StealSide(9, 8, 392.0, 61.0, 78.0), StealSide(49, 45, 431.0, 84.0, 102.0),
        StealSide(6, 6, 371.0, 80.0, 64.0), StealSide(31, 29, 440.0, 85.0, 104.0),
    )
    val stealFew = Steal(23 * 60 + 10, 7 * 60 + 5, 11, 0, StealSide(2, 2, 400.0, 70.0, 90.0), StealSide(9, 8, 431.0, 84.0, 102.0), null, null)

    private val needNights = (1..12).map { k ->
        NeedNight(today.minusDays(k * 3L), 440 + (k * 17) % 45, if (k % 3 == 0) WakeKind.BEFORE else WakeKind.NONE, (k * 7) % 25)
    }
    // the middle of the 12 nights above: (458 + 463) / 2; 12 + 31 + 13 + 2 = the 58 nights looked at
    val need = RealNeed(needNights, 461, 460, 58, 480, 31, 0, 13, 2, 2)
    val needFew = RealNeed(needNights.take(3), null, null, 22, 480, 12, 4, 2, 1, 0)

    val places = SleepPlaces(
        listOf(
            PlaceRow("Home", true, 44, 437.0, 83.0, 41, 14.0, 40),
            PlaceRow("Place 2", false, 6, 401.0, 66.0, 6, 27.0, 5),
            PlaceRow("Elsewhere", false, 4, 389.0, 71.0, 4, 22.0, 3),
        ),
        1, PlaceRow("First night away", false, 4, 372.0, 58.0, 4, 31.0, 4), PlaceRow("Later nights away", false, 6, 410.0, 74.0, 6, 19.0, 5),
        4, 6, 56, 58, true, 3,
    )
    val placesFew = SleepPlaces(emptyList(), 2, null, null, 0, 0, 4, 9, true, 0)

    private val darkMin = listOf(0, 0, 2, 6, 18, 31, 24, 9, 2, 0, 0, 0)
    private val litMin = listOf(38, 44, 52, 40, 22, 9, 3, 1, 0, 0, 0, 3)
    private val noneMin = listOf(4, 2, 3, 5, 2, 1, 0, 0, 0, 0, 0, 1)
    val dark = DarkRes(
        (0 until 12).map { k -> HourDark((18 + k) % 24, darkMin[k], litMin[k], noneMin[k]) }, 14,
        DarkNight(today, emptyList(), 23, 41, 41, 19, false), DarkLink(24.0, 6, 13.0, 7, 15), 13,
    )
    val darkFew = dark.copy(nights = 3, link = null, linkNights = 3)

    private val mornings = (0 until 14).map { k ->
        val d = today.minusDays(k.toLong())
        val wake = ms(d, 6, 40 + (k * 7) % 20)
        FirstMorning(
            d, wake, if (k == 0) 9 else 4 + (k * 11) % 30, if (k % 4 == 3 || k % 5 == 4) null else 20 + (k * 13) % 50, k % 5 != 4,
            if (k % 3 == 2) null else 25 + (k * 5) % 30, 1 + (k * 3) % 12,
        )
    }
    val first = FirstHour(
        mornings, 12, 26, FirstPair(9150.0, 13, 7420.0, 13), FirstPair(38.0, 13, 52.0, 13), FirstPair(441.0, 12, 428.0, 13),
    )
    /** The light switch off: no daylight times. */
    val firstFew = FirstHour(mornings.take(4).map { it.copy(light = null, lightSampled = false) }, 9, 3, null, null, null)

    val full = HabitsRes(steal, need, places, true, dark, first)
    val few = HabitsRes(stealFew, needFew, placesFew, true, darkFew, firstFew)

    val trip = Trip("Asia/Tokyo", today.plusDays(10))
    val tripWest = Trip("America/New_York", today.plusDays(4), 30)
    /** Far east of most zones: the short way round for the body may be the other way. */
    val tripFar = Trip("Pacific/Auckland", today.plusDays(14))

    fun habits(st: UiState = CS.ui, res: HabitsRes? = full, trip: Trip? = null, t11: Boolean = true): UiState =
        st.copy(out = st.out.copy(
            habits = HabitsUi(true, res, trip),
            prefs = if (t11) st.out.prefs + (HabitsKeys.T11_ON to "1") else st.out.prefs - HabitsKeys.T11_ON,
        ))

    /** 08:10 on the sample's day: the first hour card shows (the first sample morning woke 06:40). */
    val morning: Clock = Clock.fixed(today.atTime(8, 10).atZone(zone).toInstant(), zone)
}

/** A section alone on a detail frame (light then dark, or one when [only] is set), at the sample's clock or [clock]. */
internal fun Paparazzi.habitsAlone(st: UiState, title: String, only: Boolean? = null, clock: Clock = sampleClock, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides clock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearHabitsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val trip = X49.ROUTE + "habits/trip"
    private val firstHour = X49.ROUTE + "habits/firsthour"

    // P5, P11, P9's entry on Sleep rhythm
    @Test fun rhythmSections() = paparazzi.habitsAlone(HabitsSamples.habits(trip = HabitsSamples.trip), "Sleep rhythm") { HabitsRhythmSections(it) }
    @Test fun rhythmSectionsNotYet() = paparazzi.habitsAlone(HabitsSamples.habits(res = HabitsSamples.few), "Sleep rhythm") { HabitsRhythmSections(it) }
    @Test fun rhythmSectionsPlacesOff() = paparazzi.habitsAlone(HabitsSamples.habits(res = HabitsSamples.full.copy(placesOn = false, places = null)), "Sleep rhythm", only = false) { HabitsRhythmSections(it) }

    // P7 on Sleep debt
    @Test fun realNeedSection() = paparazzi.habitsAlone(HabitsSamples.habits(), "Sleep debt") { RealNeedSection(it) }
    @Test fun realNeedNotYet() = paparazzi.habitsAlone(HabitsSamples.habits(res = HabitsSamples.few), "Sleep debt", only = false) { RealNeedSection(it) }

    // T11 on Phone at night
    @Test fun screenDarkSection() = paparazzi.habitsAlone(HabitsSamples.habits(), "Phone at night") { ScreenDarkSection(it) }
    @Test fun screenDarkFewNights() = paparazzi.habitsAlone(HabitsSamples.habits(res = HabitsSamples.few), "Phone at night", only = false) { ScreenDarkSection(it) }
    @Test fun screenDarkSwitchedOff() = paparazzi.habitsAlone(HabitsSamples.habits(res = HabitsSamples.full.copy(dark = null), t11 = false), "Phone at night", only = false) { ScreenDarkSection(it) }

    // T15
    @Test fun firstHourTodayCard() = paparazzi.habitsAlone(HabitsSamples.habits(), "Today", clock = HabitsSamples.morning) { FirstHourTodayCard(it) }
    @Test fun firstHourTrendsCard() = paparazzi.habitsAlone(HabitsSamples.habits(), "Trends") { FirstHourTrendsCard(it) }
    @Test fun firstHourTrendsCardNotYet() = paparazzi.habitsAlone(HabitsSamples.habits(res = HabitsSamples.full.copy(first = FirstHour(emptyList(), null, 0, null, null, null))), "Trends", only = false) { FirstHourTrendsCard(it) }
    @Test fun firstHourScreen() = paparazzi.both(HabitsSamples.habits(), tab = 4, stack = listOf(firstHour))
    @Test fun firstHourScreenFewDays() = paparazzi.both(HabitsSamples.habits(res = HabitsSamples.few, t11 = false), tab = 4, stack = listOf(firstHour))

    // P9
    @Test fun tripForm() = paparazzi.both(HabitsSamples.habits(), tab = 3, stack = listOf("rhythm", trip))
    @Test fun tripPlanEast() = paparazzi.both(HabitsSamples.habits(trip = HabitsSamples.trip), tab = 3, stack = listOf("rhythm", trip))
    @Test fun tripPlanWestHalfHours() = paparazzi.both(HabitsSamples.habits(trip = HabitsSamples.tripWest), tab = 3, stack = listOf("rhythm", trip))
    @Test fun tripPlanFarZone() = paparazzi.clearShot("light", false, HabitsSamples.habits(trip = HabitsSamples.tripFar), 3, listOf("rhythm", trip))
}

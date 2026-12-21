package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.9 fork H at 200 % text: the Sleep rhythm, Sleep debt and Phone at night sections, the first hour card and screen, the jet-lag plan. */
class ClearHabitsBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun rhythmBigText() = paparazzi.habitsAlone(HabitsSamples.habits(trip = HabitsSamples.trip), "Sleep rhythm", only = false) { HabitsRhythmSections(it) }
    @Test fun realNeedBigText() = paparazzi.habitsAlone(HabitsSamples.habits(), "Sleep debt", only = false) { RealNeedSection(it) }
    @Test fun screenDarkBigText() = paparazzi.habitsAlone(HabitsSamples.habits(), "Phone at night", only = false) { ScreenDarkSection(it) }
    @Test fun firstHourCardBigText() = paparazzi.habitsAlone(HabitsSamples.habits(), "Today", only = false, clock = HabitsSamples.morning) { FirstHourTodayCard(it) }
    @Test fun tripPlanBigText() = paparazzi.clearShot("light", false, HabitsSamples.habits(trip = HabitsSamples.trip), 3, listOf("rhythm", X49.ROUTE + "habits/trip"))
    @Test fun tripFormBigText() = paparazzi.clearShot("light", false, HabitsSamples.habits(), 3, listOf("rhythm", X49.ROUTE + "habits/trip"))
    @Test fun firstHourScreenBigText() = paparazzi.clearShot("light", false, HabitsSamples.habits(), 4, listOf(X49.ROUTE + "habits/firsthour"))
}

package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test

/*
 * 4.8 fork F renders: R5 protein and water, R6 meal clock with its 7-day strip, R7 cravings (Eating and fasting, the
 * cravings screen, too few), R7 / R12 chips on Quick log, R12 medicines (the list, one item running low, reminders in
 * Settings > Alerts and reminders), and the nothing-yet states. Made-up values only.
 */
private val zone: ZoneId = ZoneId.systemDefault()
private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
private val nowMs: Long = Sample.now.toEpochMilli()

internal object FoodSamples {
    private fun at(d: LocalDate, h: Int, m: Int = 0): Long = d.atStartOfDay().plusMinutes(h * 60L + m).atZone(zone).toInstant().toEpochMilli()

    val intake = FoodIntake(
        (13 downTo 0).map { k ->
            val d = today.minusDays(k.toLong())
            FoodIntakeDay(d, if (k % 4 == 3) null else 96.0 + (k * 17 % 50), if (k % 5 == 4) null else 1.4 + (k * 3 % 8) / 10.0)
        },
        proteinOk = true, waterOk = true, proteinApps = listOf("Food log app"), waterApps = listOf("Water app"),
    )

    val clock = FoodMealClock(
        days = 24, first = FoodSpread(24, 8 * 60 + 5, 9 * 60 + 10, 8 * 60 + 35), last = FoodSpread(24, 19 * 60 + 40, 21 * 60 + 15, 20 * 60 + 30),
        weekendFirst = 70, weekendLast = 45, weekendDays = 7, weekDays = 17, late = 4, lateOf = 8, fromMeals = 3,
    )

    val strip: List<FoodStripDay> = (6 downTo 0).map { k ->
        val d = today.minusDays(k.toLong())
        val prev = d.minusDays(1)
        val bed = if (k % 3 == 0) at(d, 23, 40) else at(d, 22, 50)
        FoodStripDay(
            d, first = at(d, 8, 10 + k * 7), last = if (k == 0) null else at(d, 19, 30 + k * 6),
            meals = listOfNotNull(at(d, 13, 5 + k * 4), if (k % 2 == 0) at(d, 16, 30) else null),
            nightBefore = at(prev, 23, 10) to at(d, 6, 50 + k * 2),
            nightAfter = if (k == 0) null else bed to at(d.plusDays(1), 6, 45),
            nightHr = if (k == 0) null else 55 + k % 4,
        )
    }

    private val conds = listOf(
        FoodCraveCond("short", "After a night under 6 h", "come after nights under 6 hours", 19, 13, 24, 7, "of your days follow one", 0.002),
        FoodCraveCond("fast", "After 5 h or more without food", "come 5 hours or more after you last ate", 17, 8, 280, 98, "of your waking hours are that far from food", 0.21),
        FoodCraveCond("stress", "In a stressed hour", "come after a stressed hour", 15, 3, 260, 31, "of your waking hours are stressed", 0.33),
    )
    val crave = FoodCravings(21, 2, 5, listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0, 1, 2, 3, 4, 3, 1, 1, 2, 2, 0, 0), conds, 31)
    val cravings: List<Long> = (0 until 21).map { i -> at(today.minusDays((i / 2).toLong()), 14 + i % 7, (i * 13) % 60) }.sorted()

    val vitD = MedItem(11, "Vitamin D", MedKind.SUPP, listOf(8 * 60), left = 60, remind = true)
    val tabA = MedItem(12, "Tablet A", MedKind.MED, listOf(8 * 60, 20 * 60), left = 9)
    val mag = MedItem(13, "Magnesium", MedKind.SUPP, listOf(22 * 60), setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY, DayOfWeek.SUNDAY))
    val items = listOf(vitD, tabA, mag)
    val doses: List<MedDose> = buildList {
        for (k in 6 downTo 1) {
            val d = today.minusDays(k.toLong())
            add(MedDose(at(d, 8, 4), 11, true, at(d, 8)))
            add(MedDose(at(d, 8, 12), 12, true, at(d, 8)))
            if (k != 3) add(MedDose(at(d, if (k == 2) 21 else 20, 25), 12, k != 5, at(d, 20)))
        }
        add(MedDose(at(today, 8, 2), 11, true, at(today, 8)))
        add(MedDose(at(today, 9, 40), 12, true, at(today, 8)))
    }.sortedBy { it.t }

    val full = FoodUi(true, intake, clock, strip, cravings, crave, items, doses)
    val none = FoodUi(true, FoodIntake((13 downTo 0).map { FoodIntakeDay(today.minusDays(it.toLong()), null, null) }, true, true),
        FoodMealClock(3, null, null, null, null, 1, 2, 0, 0, 0), emptyList(), emptyList(), FoodCravings(0, 0, 0, List(24) { 0 }, emptyList(), 0))
    val few = full.copy(crave = crave.copy(total = 6, conds = emptyList()), cravings = cravings.takeLast(6))

    /** With a made-up newest weigh-in (for the protein target) and the targets set. */
    fun food(u: FoodUi = full, st: UiState = CS.ui, targets: Boolean = true): UiState {
        val w = WeightTrend(listOf(Weigh(today.minusDays(1), 80.0, true)), emptyList(), null, 80.0, null, null)
        val prefs = if (targets) st.out.prefs + mapOf(FoodKeys.PER_KG to "1.6", FoodKeys.WATER to "2.0") else st.out.prefs
        return st.copy(out = st.out.copy(food = u, prefs = prefs), burn = st.burn.copy(ins = (st.burn.ins ?: BurnIns()).copy(weight = w)))
    }
}

/** A section alone on a detail frame (light then dark, or one when [only] is set). */
internal fun Paparazzi.foodAlone(st: UiState, title: String, only: Boolean? = null, body: @Composable (UiState) -> Unit) {
    for (dark in only?.let { listOf(it) } ?: listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalState provides st) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearFoodShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // R5, R6, R7 on Eating and fasting
    @Test fun eatingSections() = paparazzi.foodAlone(FoodSamples.food(), "Eating and fasting") { FoodEatingSections(it) }
    @Test fun eatingSectionsNoTargets() = paparazzi.foodAlone(FoodSamples.food(targets = false), "Eating and fasting", only = false) { FoodEatingSections(it) }
    @Test fun eatingSectionsNothingYet() = paparazzi.foodAlone(FoodSamples.food(FoodSamples.none, targets = false), "Eating and fasting") { FoodEatingSections(it) }
    @Test fun eatingScreen() = paparazzi.both(FoodSamples.food(), tab = 2, stack = listOf("eating"))

    // R7
    @Test fun cravingsScreen() = paparazzi.both(FoodSamples.food(), tab = 2, stack = listOf("eating", X48.ROUTE + "food/cravings"))
    @Test fun cravingSection() = paparazzi.foodAlone(FoodSamples.food(), "Eating and fasting") { CravingSection(it) }
    @Test fun cravingsTooFew() = paparazzi.foodAlone(FoodSamples.food(FoodSamples.few), "Eating and fasting", only = false) { CravingSection(it) }

    // R7 / R12 on Quick log
    @Test fun quickLogChips() = paparazzi.foodAlone(FoodSamples.food(), "Quick log") { Panel { FoodLogChips(it) } }
    @Test fun quickLogChipsNoneYet() = paparazzi.foodAlone(FoodSamples.food(FoodSamples.none), "Quick log", only = false) { Panel { FoodLogChips(it) } }

    // R12
    @Test fun medsScreen() = paparazzi.both(FoodSamples.food(), tab = 0, stack = listOf(X48.ROUTE + "food/meds"))
    @Test fun medsScreenEmpty() = paparazzi.both(FoodSamples.food(FoodSamples.none), tab = 0, stack = listOf(X48.ROUTE + "food/meds"))
    @Test fun medItemRunningLow() = paparazzi.both(FoodSamples.food(), tab = 0, stack = listOf(X48.ROUTE + "food/meds", X48.ROUTE + "food/med/12"))
    @Test fun medReminders() = paparazzi.foodAlone(FoodSamples.food(), "Alerts and reminders") { MedicineAlertsSection(it) }
    @Test fun medRemindersNoneYet() = paparazzi.foodAlone(FoodSamples.food(FoodSamples.none), "Alerts and reminders", only = false) { MedicineAlertsSection(it) }
}

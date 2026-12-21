package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/*
 * 4.7 fork H, the Android side: reads every kept day line, the band's minutes of the last [AfterWork.DAYS] days and the
 * meal taps of Eating and fasting through the app's engine (read only), works N8 and N9 out on one background thread, and
 * hands the result to the hub. Nothing is written here and nothing leaves the phone.
 */
object AfterWork {
    /** Band minutes read for hard workout days (N8) and the log-button curves (N9): the quick log keeps 90 days. */
    const val DAYS = 120L

    private val pool by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "after-work").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } } }
    private val busy = AtomicBoolean(false)
    private val again = AtomicBoolean(false)

    /** Start a run unless one is going (then one more run follows it). */
    fun start(s: UiState) {
        if (!busy.compareAndSet(false, true)) { again.set(true); return }
        pool.execute {
            try {
                var st = s
                do {
                    again.set(false)
                    run(st)
                    st = Out.ui()
                } while (again.get())
            } catch (_: Exception) {
            } finally {
                busy.set(false)
            }
        }
    }

    private fun run(s: UiState) {
        val eng = Engine.peek() ?: return
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val days = try { eng.dayRecs() } catch (_: Exception) { s.ins?.year.orEmpty() }
        val mins = try { eng.minutesRange(today.minusDays(DAYS), today) } catch (_: Exception) { emptyMap() }
        val meals = try { eng.burn.store.mealTaps() } catch (_: Exception) { emptyList() }
        val zones = s.zones
        val zone3 = mins.mapValues { (_, m) -> Aftermath.zone3(m, zones) }
        val tags = s.out.tags.tags
        val sets = Aftermath.all(days, today, zone, s.history?.workouts.orEmpty(), zones, zone3, s.phone.habits, tags)
        // 4.8 R12: each medicine or supplement gets its curve from the doses taken
        val doses = FoodMath.doseTimes(s.out.food)
        val curves = Responses.kinds(s.out.after.buttons, doses.keys.toList()).map { (k, title) ->
            Responses.curve(k, title, Responses.tapsOf(k, s.phone.habits, meals, doses), mins, zone)
        }
        Out.set { it.copy(after = it.after.copy(sets = sets, curves = curves, zones = zones != null)) }
    }
}

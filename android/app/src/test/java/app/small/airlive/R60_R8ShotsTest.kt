package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live critic round 8 renders (REDLINE, made-up sample data, still frames), at 360 dp and at 360 dp x 1.3, one for each
 * fix the user can see, and a page-text check of each:
 *  - C-174: the heart alerts page says what "still" means and that the heart rate alone is never moving.
 *  - C-176: a 13:30 waker at 14:00 is asked "How do you feel?" (the clock window never asked them).
 *  - C-149: up at 11:00 with a 13:00 alarm still set, Tonight plans tomorrow, never "lights out 04:05, 6 h 55 m ago".
 *  - P-124: a day the band stopped at 18:00 with 7,000 and the phone counted 5,000 more reads 12,000 on Steps.
 *  - C-175: with a 04:00 day end their 01:00-03:30 + 04:40-11:00 is one night on Last night.
 *  - C-152: 05:00-07:40, back to bed 09:30-10:30, is one 05:00-10:30 night, not "a short sleep so far".
 */
internal object R8Shots {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate get() = RedMoments.today
    private fun at(d: LocalDate, h: Int, m: Int = 0): Instant = d.atTime(h, m).atZone(zone).toInstant()
    private fun clockAt(h: Int, m: Int = 0): Clock = RedMoments.at(h, m)
    private fun s(a: Instant, b: Instant, awake: Int = 0): Sleep {
        val bed = Duration.between(a, b).toMinutes().toInt()
        return Sleep(a, b, bed - awake, bed / 6, bed / 2, bed - awake - bed / 6 - bed / 2, awake)
    }

    /** [st] with today's day line holding [night] and no band day read (Last night then reads the day line). */
    private fun withNight(st: UiState, night: Sleep?): UiState {
        val ins = st.ins!!
        return st.copy(history = null, ins = ins.copy(year = ins.year.map { if (it.date == today) it.copy(night = night, naps = emptyList()) else it }))
    }

    val at14: Clock get() = clockAt(14)
    val at11: Clock get() = clockAt(11)

    /** C-176: 08:10's morning (readiness in, not rated) with last night 05:00-13:30, seen at 14:00. */
    val ask1330: UiState by lazy {
        val m = RedMoments.morning
        val ins = m.ins!!
        m.copy(ins = ins.copy(year = ins.year.map { if (it.date == today) it.copy(night = s(at(today, 5), at(today, 13, 30), 20)) else it }))
    }

    /**
     * C-149: their pattern (every kept night moved to wake about 13:30), up early at 11:00 from a 04:05-11:00 night, the phone's
     * next alarm 13:00 today.
     */
    val upEarly: UiState by lazy {
        val f = RedSample.full
        val ins = f.ins!!
        val wake = ins.year.mapNotNull { it.night?.end?.atZone(zone)?.toLocalTime() }.let { l -> l.getOrNull(l.size / 2) } ?: java.time.LocalTime.of(7, 0)
        val sh = Duration.between(wake, java.time.LocalTime.of(13, 30))
        val year = ins.year.map { r ->
            if (r.date == today) r.copy(night = s(at(today, 4, 5), at(today, 11), 15), naps = emptyList())
            else r.night?.let { n -> r.copy(night = n.copy(start = n.start.plus(sh), end = n.end.plus(sh))) } ?: r
        }
        val e = f.out.eve.copy(ready = true, nextAlarm = at(today, 13).toEpochMilli(), alarmReadAt = at(today, 10, 55).toEpochMilli())
        f.copy(history = null, ins = ins.copy(year = year), out = f.out.copy(eve = e))
    }

    /** P-124: two days ago the band counted 7,000 to 18:00, the phone 5,000 after it; the band has synced since. */
    val bandThenPhone: UiState by lazy {
        val f = RedSample.full
        val ins = f.ins!!
        val x = today.minusDays(2)
        f.copy(ins = ins.copy(year = ins.year.map { if (it.date == x) it.copy(steps = 7_000, merged = 12_000, mergedFrom = 18 * 60) else it }))
    }

    /** C-175: the night DayMath picks for today at a 04:00 day end from their split pieces (the day before has its own night). */
    fun split0400(): UiState = EdgeSample.atDayEnd {
        val own = s(at(today.minusDays(1), 5), at(today.minusDays(1), 13, 30))
        val pieces = listOf(own, s(at(today, 1), at(today, 3, 30)), s(at(today, 4, 40), at(today, 11)))
        withNight(RedSample.full, DayMath.nightAndNaps(today, zone, pieces).first)
    }

    /** C-152: 05:00-07:40, back to bed 09:30-10:30, at 11:00. */
    val backToBed: UiState by lazy {
        val pieces = listOf(s(at(today, 5), at(today, 7, 40), 10), s(at(today, 9, 30), at(today, 10, 30), 5))
        withNight(RedSample.full, DayMath.nightAndNaps(today, zone, pieces, at(today, 11)) { 1_500 }.first)
    }
}

class R60_R8ShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R6Shots.WHOLE), useDeviceResolution = true)

    @Test fun alerts() = paparazzi.redShot("redline", tab = 1, stack = listOf("alerts"))
    @Test fun ask1330() = paparazzi.redShot("redline", R8Shots.ask1330, tab = 1, stack = listOf("readiness"), clock = R8Shots.at14)
    @Test fun tonightUpEarly() = paparazzi.redShot("redline", R8Shots.upEarly, tab = 3, stack = listOf(Daily.ROUTE + "tonight"), clock = R8Shots.at11)
    @Test fun stepsBandThenPhone() = paparazzi.redShot("redline", R8Shots.bandThenPhone, tab = 0, stack = listOf("steps"))
    @Test fun nightSplit0400() = EdgeSample.atDayEnd { paparazzi.redShot("redline", R8Shots.split0400(), tab = 3, stack = listOf("night")) }
    @Test fun nightBackToBed() = paparazzi.redShot("redline", R8Shots.backToBed, tab = 3, stack = listOf("night"), clock = R8Shots.at11)
}

class R60_R8BigShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R6Shots.WHOLE_BIG, 1.3f), useDeviceResolution = true)

    @Test fun alerts() = paparazzi.redShot("redline", tab = 1, stack = listOf("alerts"))
    @Test fun ask1330() = paparazzi.redShot("redline", R8Shots.ask1330, tab = 1, stack = listOf("readiness"), clock = R8Shots.at14)
    @Test fun tonightUpEarly() = paparazzi.redShot("redline", R8Shots.upEarly, tab = 3, stack = listOf(Daily.ROUTE + "tonight"), clock = R8Shots.at11)
    @Test fun stepsBandThenPhone() = paparazzi.redShot("redline", R8Shots.bandThenPhone, tab = 0, stack = listOf("steps"))
    @Test fun nightSplit0400() = EdgeSample.atDayEnd { paparazzi.redShot("redline", R8Shots.split0400(), tab = 3, stack = listOf("night")) }
    @Test fun nightBackToBed() = paparazzi.redShot("redline", R8Shots.backToBed, tab = 3, stack = listOf("night"), clock = R8Shots.at11)
}

/** The same pages' words (LocalShown), so each render is checked as the user would read it. */
class R60_R8PagesTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun has(p: List<String>, want: String, name: String) =
        assertTrue("$name: \"$want\" not in ${p.joinToString(" | ").take(900)}", p.any { it.contains(want) })

    @Test fun c174AlertsPage() {
        val p = paparazzi.shownOf("r8-alerts", RedSample.full, 1, listOf("alerts"))
        has(p, "Most of 2 minutes with no steps, ride or test", "alerts") // round 10 C-180 wording
        has(p, "Your heart rate alone is never moving", "alerts")
    }

    @Test fun c176AskedAt1400() {
        val p = paparazzi.shownOf("r8-ask1330", R8Shots.ask1330, 1, listOf("readiness"), R8Shots.at14)
        assertTrue("readiness at 14:00 asks: ${p.take(3)}", p.any { it.equals("How do you feel?", true) })
    }

    @Test fun c149TonightAfterAnEarlyWake() {
        val p = paparazzi.shownOf("r8-tonight", R8Shots.upEarly, 3, listOf(Daily.ROUTE + "tonight"), R8Shots.at11)
        assertFalse("never lights out hours ago: ${p.joinToString(" | ").take(900)}", p.any { it.contains(" ago") && it.contains("ights out") })
        assertFalse("the 13:00 alarm is not tonight's wake", p.any { it.contains("Alarm 13:00") })
    }

    @Test fun p124StepsReads12000() {
        // the count every steps page reads (the chart's bar, Records, the streak): 12,000, not the band's 7,000
        val st = R8Shots.bandThenPhone
        val by = GoalDays.steps(st, st.ins!!.year, null, ZoneId.systemDefault())
        org.junit.Assert.assertEquals(12_000, by[R8Shots.today.minusDays(2)])
        paparazzi.shownOf("r8-steps", st, 0, listOf("steps"))
    }

    @Test fun c175AndC152LastNight() {
        val a = EdgeSample.atDayEnd { paparazzi.shownOf("r8-split0400", R8Shots.split0400(), 3, listOf("night")) }
        has(a, "01:00", "split night")
        has(a, "11:00", "split night")
        val b = paparazzi.shownOf("r8-backToBed", R8Shots.backToBed, 3, listOf("night"), R8Shots.at11)
        has(b, "05:00", "back to bed")
        has(b, "10:30", "back to bed")
    }
}

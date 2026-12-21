package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 6.0 row 1 fork C renders (made-up sample, the pinned clock): the Trails card whole with its delete row naming the dates it
 * deletes (C-54), and a number's history (steps) with today as "so far", out of the average, best and hardest (C-55).
 */
class R60_1CShotsTest {
    @get:Rule val paparazzi: Paparazzi = clearPaparazzi(tall = true)

    @Test fun trailsWeekDeleteRow() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK), card = TrailCard.FULL)
    @Test fun stepsHistorySoFar() = paparazzi.redShot("redline", CS.hist("steps"), tab = 4, stack = listOf("number:steps"))
}

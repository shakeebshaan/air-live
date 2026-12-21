package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * Critic round 7, fork W phase B2: P-114's catch-up sums (the race gap and the week's sums from the shown parts, today's
 * bar in grey as its caption says) at 360 dp and at 360 dp x 1.3, and P-120's TRAILS numbers (thousands separators, km
 * among km) at 360 dp. Made-up sample data, still frames.
 */
class R60_R7WB2ShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R6Shots.WHOLE), useDeviceResolution = true)

    @Test fun catchUp() = paparazzi.redShot("redline", tab = 0, stack = listOf(X414b.ROUTE + "catch"))
    @Test fun weekSoFar() = paparazzi.redShot("redline", tab = 4, stack = listOf(X414b.ROUTE + "catch/week"))
}

class R60_R7WB2BigShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(R6Shots.WHOLE_BIG, 1.3f), useDeviceResolution = true)

    @Test fun catchUp() = paparazzi.redShot("redline", tab = 0, stack = listOf(X414b.ROUTE + "catch"))
    @Test fun weekSoFar() = paparazzi.redShot("redline", tab = 4, stack = listOf(X414b.ROUTE + "catch/week"))
}

class R60_R7WB2TrailsShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = RedPack.narrow(RedPack.TALL), useDeviceResolution = true)

    @Test fun year() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.YEAR), card = TrailCard.FULL)
    @Test fun day() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.DAY), card = TrailCard.FULL)
}

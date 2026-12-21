package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 5.1 TRAILS renders (REDLINE, the made-up town of TrailTown on its made-up offline map, the pinned sample clock: Sun
 * 6 Dec 19:30): DAY, WEEK, MONTH, YEAR, ALL; the first week; the three colourings; the card half and full; a picked line;
 * the ACTIVITY page's TRAILS block; large text.
 */

/** One REDLINE shot of TRAILS (route "places" over ACTIVITY) with the town's offline pack on. */
internal fun Paparazzi.trailShot(
    name: String, st: UiState, card: TrailCard = TrailCard.HALF, pick: Int? = null, stack: List<String> = listOf("places"), tab: Int = 2,
    fx: FxAt? = null,
) {
    val was = OfflineTiles.pack
    OfflineTiles.pack = TrailTown.Pack()
    try {
        snapshot(name) {
            val store = remember { TileStore(null) }
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(
                    LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides true,
                    LocalTiles provides store, LocalTrailCard provides card, LocalTrailPick provides pick,
                    LocalFxAt provides fx, LocalTrailReplay provides (fx != null),
                ) { ClearApp(st, noop40, tab, stack, null, null) }
            }
        }
    } finally {
        LookNow.look = AirLook.CLEAR
        OfflineTiles.pack = was
    }
}

class TrailsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun day() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.DAY))
    @Test fun week() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK))
    @Test fun month() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.MONTH, ref = TrailTown.today.minusMonths(1)))
    @Test fun monthNow() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.MONTH))
    @Test fun year() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.YEAR))
    @Test fun all() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.ALL))
    @Test fun weekFirstWeek() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK, firstWeek = true))
    @Test fun weekByDay() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK, TrailColour.DAY))
    @Test fun weekByMode() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK, TrailColour.MODE))
    @Test fun weekCardFull() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK), card = TrailCard.FULL)
    @Test fun dayCardFull() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.DAY), card = TrailCard.FULL)
    @Test fun weekPicked() {
        val st = TrailTown.state(TrailRange.WEEK)
        paparazzi.trailShot("trails", st, pick = st.trail.view!!.line.size * 2 / 3)
    }
    @Test fun weekReplayMid() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK), fx = FxAt(6.4f))
}

/** A tall screen with the card pulled up, to see the whole card: DAY at home with rooms on and good (the ROOMS strip). */
class TrailsTallShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun dayWithRooms() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.DAY, rooms = roomsToday()), card = TrailCard.FULL)

    /** The made-up rooms with today's at-home hours filled in to match the town's Sunday (home until 10:05, 11:15-17:40, from 17:59). */
    private fun roomsToday(): RoomsUi {
        val r = RoomSamples.withWeek()
        val d = TrailTown.today
        fun at(h: Int, m: Int) = d.atStartOfDay(TrailTown.zone).toInstant().toEpochMilli() + (h * 60 + m) * 60_000L
        val today = listOf(
            RoomSeg("Bedroom", at(0, 0), at(7, 40)), RoomSeg("Bathroom", at(7, 44), at(8, 5)), RoomSeg("Kitchen", at(8, 10), at(8, 50)),
            RoomSeg("Hall", at(8, 55), at(10, 0)), RoomSeg("Kitchen", at(11, 20), at(12, 10)), RoomSeg("Office", at(12, 20), at(17, 35)),
            RoomSeg("Hall", at(18, 5), at(19, 30)),
        )
        return r.copy(segs = r.segs + (d to today))
    }
    @Test fun weekWholeCard() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK), card = TrailCard.FULL)
}

/** The ACTIVITY page with this week's TRAILS block (the whole page). */
class TrailsActivityShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun activityTrailsBlock() {
        paparazzi.frame(5200)
        paparazzi.trailShot("activity", TrailTown.state(TrailRange.WEEK), stack = emptyList())
    }
}

/** Large text (1.3x) on DAY and WEEK. */
class TrailsBigTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(fontScale = 1.3f)

    @Test fun day() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.DAY))
    @Test fun week() = paparazzi.trailShot("trails", TrailTown.state(TrailRange.WEEK))
}
